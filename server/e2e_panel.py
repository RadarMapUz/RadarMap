#!/usr/bin/env python3
"""Сквозная проверка панели: «поставил → сохранил → собрал → увидел».

Поднимает настоящий admin.py (отдельным процессом) на временной базе и идёт
тем же путём, что человек и служба выкатки:

  1. входит по паролю и сохраняет правки ВСЕХ видов через /api/edit;
  2. убеждается, что негодные свойства новых видов отвергаются;
  3. забирает экспорты, которые читают сборки (--export-edits,
     --export-route-patches, --export-limit-edits);
  4. скармливает подставной отчёт сборки (--ingest-build-report) и проверяет,
     что статусы ставятся по факту, а «не легла» попадает в «Что поправить»;
  5. ставит выпуск карты, проводит его как служба мака (--release-*) и
     проверяет, что вошедшие правки стали «У водителей», а не вошедшие — нет.

Запуск как тест:  python3 -m unittest e2e_panel   (из каталога server/)
Перед каждой выкладкой панели — зелёным.
"""
import http.client
import json
import os
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import unittest
import urllib.parse

HERE = os.path.dirname(os.path.abspath(__file__))
PASSWORD = "e2e-пароль-для-стенда-1"
POINT = [69.2500, 41.3000]
LINE = [[69.2500, 41.3000], [69.2510, 41.3000], [69.2520, 41.3002]]

# Вид правки → (геометрия, свойства). Годные примеры всех видов панели.
GOOD = {
    "point": (POINT, {"point": 1}),
    "lanes": (POINT, {"lanes": 4}),
    "turn_lanes": (POINT, {"lanes": 3, "turns": "left|through|right"}),
    "u_turn": (POINT, {"allow": True, "gap_m": 14, "pocket": True}),
    "geometry": (LINE, {"cls": 6, "oneway": False, "bridge": False, "why": "нет в OSM"}),
    "area": ([[69.2, 41.3], [69.201, 41.3], [69.201, 41.301]], {"area": 2}),
    "maxspeed": (POINT, {"limit": 60}),
    "turn_ban": (POINT, {"restriction": "no_left_turn", "from_bearing": 90, "to_bearing": 0}),
    "road_attrs": (LINE, {"cls": 3, "oneway": 1, "name": "Навои"}),
    "lane_layout": (LINE, {"fwd": [{"turns": "left", "bus": False, "line_left": "solid"}, {"bus": True}],
                           "bwd": [{"turns": "through"}], "centre": "double"}),
    "hide_generated": (POINT, {"what": "stop_line"}),
    "area_hide": (POINT, {"what": "building"}),
    "address": (POINT, {"street": "Навои", "number": "12А", "entrance": [41.3, 69.25]}),
    "venue": (POINT, {"op": "add", "kind": 3, "name": "Аптека"}),
    "street_alias": (LINE, {"street": "Навои", "alias": "Навоий", "old": True}),
}

# Негодное: вид, геометрия, свойства — сервер обязан ответить 400.
BAD = [
    ("u_turn", POINT, {"allow": True}),
    ("u_turn", POINT, {"allow": True, "gap_m": 99}),
    ("maxspeed", POINT, {"limit": 10}),
    ("road_attrs", LINE, {}),
    ("lane_layout", LINE, {"fwd": [{"turns": "налево"}]}),
    ("hide_generated", POINT, {"what": "tree"}),
    ("address", POINT, {"street": "Навои", "number": ""}),
    ("venue", POINT, {"op": "rename", "name": "Без ссылки"}),
    ("street_alias", LINE, {"street": "Навои"}),
]


def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


class PanelProcess:
    """admin.py на временной базе: свой процесс, свой пароль, своя папка."""

    def __init__(self):
        self.dir = tempfile.mkdtemp(prefix="e2e_panel_")
        self.db = os.path.join(self.dir, "reports.db")
        self.conf = os.path.join(self.dir, "admin.conf")
        self.cameras = os.path.join(self.dir, "cameras.json")
        os.makedirs(os.path.join(self.dir, "tiles"))
        os.makedirs(os.path.join(self.dir, "www"))
        with open(self.cameras, "w", encoding="utf-8") as handle:
            json.dump([{"id": 7, "lat": 41.31, "lon": 69.25, "type": "Стационар камера"}], handle)
        self.port = free_port()
        self.env = dict(
            os.environ, RADARMAP_DB=self.db, RADARMAP_ADMIN_CONF=self.conf,
            RADARMAP_ADMIN_PORT=str(self.port), RADARMAP_CAMERAS=self.cameras,
            RADARMAP_TRAFFIC_DB=os.path.join(self.dir, "traffic.db"),
            RADARMAP_TILES=os.path.join(self.dir, "tiles"),
            RADARMAP_WEBROOT=os.path.join(self.dir, "www"),
            RADARMAP_STATUS=os.path.join(self.dir, "status.json"),
            RADARMAP_STATUS_DB=os.path.join(self.dir, "status.db"),
            RADARMAP_WORK=os.path.join(self.dir, "work"),
            PYTHONDONTWRITEBYTECODE="1")
        self.process = None
        self.cookie = ""

    def cli(self, *args, stdin=None):
        """Команда admin.py как её зовут сборка и служба выкатки."""
        done = subprocess.run([sys.executable, os.path.join(HERE, "admin.py"), *args], cwd=HERE,
                              env=self.env, input=stdin, capture_output=True, text=True, timeout=60)
        return done

    def start(self):
        setup = ("import sys; sys.path.insert(0, %r); import api, admin, admin_auth; "
                 "api.DB_PATH = admin.DB_PATH = %r; api.init_db(); admin.init_db(); "
                 "admin_auth.write_password(%r, %r)" % (HERE, self.db, PASSWORD, self.conf))
        done = subprocess.run([sys.executable, "-c", setup], env=self.env, capture_output=True, text=True, timeout=60)
        if done.returncode != 0:
            raise RuntimeError("не подготовил базу: " + done.stderr)
        self.process = subprocess.Popen([sys.executable, os.path.join(HERE, "admin.py")], cwd=HERE, env=self.env,
                                        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        deadline = time.time() + 20
        while time.time() < deadline:
            try:
                if self.request("GET", "/login", cookie=False)[0] == 200:
                    break
            except OSError:
                time.sleep(0.2)
        else:
            raise RuntimeError("панель не поднялась")
        data = urllib.parse.urlencode({"password": PASSWORD})
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        conn.request("POST", "/login", data, {"Content-Type": "application/x-www-form-urlencoded"})
        answer = conn.getresponse()
        answer.read()
        header = answer.getheader("Set-Cookie") or ""
        conn.close()
        self.cookie = header.split(";")[0]
        if not self.cookie:
            raise RuntimeError("вход не удался")

    def stop_server(self):
        if self.process:
            self.process.terminate()
            try:
                self.process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                self.process.kill()
            self.process = None

    def start_server(self):
        self.process = subprocess.Popen([sys.executable, os.path.join(HERE, "admin.py")], cwd=HERE, env=self.env,
                                        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        deadline = time.time() + 20
        while time.time() < deadline:
            try:
                if self.request("GET", "/login", cookie=False)[0] == 200:
                    return
            except OSError:
                time.sleep(0.2)
        raise RuntimeError("панель не поднялась")

    def stop(self):
        if self.process:
            self.process.terminate()
            try:
                self.process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                self.process.kill()
        shutil.rmtree(self.dir, ignore_errors=True)

    def request(self, method, path, body=None, form=None, cookie=True):
        headers = {}
        if cookie and self.cookie:
            headers["Cookie"] = self.cookie
        data = None
        if body is not None:
            data = json.dumps(body)
            headers["Content-Type"] = "application/json"
        elif form is not None:
            data = urllib.parse.urlencode(form)
            headers["Content-Type"] = "application/x-www-form-urlencoded"
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=15)
        conn.request(method, path, data, headers)
        answer = conn.getresponse()
        raw = answer.read().decode("utf-8", "replace")
        conn.close()
        return answer.status, raw

    def json(self, method, path, body=None):
        code, raw = self.request(method, path, body=body)
        try:
            return code, json.loads(raw)
        except ValueError:
            return code, raw


class PanelEndToEnd(unittest.TestCase):

    @classmethod
    def setUpClass(cls):
        cls.panel = PanelProcess()
        try:
            cls.panel.start()
        except Exception:
            cls.panel.stop()
            raise

    @classmethod
    def tearDownClass(cls):
        cls.panel.stop()

    saved = {}

    def test_1_every_kind_is_saved_through_the_api(self):
        for kind, (geom, props) in GOOD.items():
            with self.subTest(kind=kind):
                code, body = self.panel.json("POST", "/api/edit", {
                    "kind": kind, "geom": geom, "raw": geom[0] if isinstance(geom[0], list) else geom,
                    "props": props, "status": 1})
                self.assertEqual(code, 200, body)
                self.saved[kind] = body["id"]

    def test_2_bad_properties_are_refused(self):
        for kind, geom, props in BAD:
            with self.subTest(kind=kind, props=props):
                code, body = self.panel.json("POST", "/api/edit", {
                    "kind": kind, "geom": geom, "raw": geom[0] if isinstance(geom[0], list) else geom,
                    "props": props, "status": 1})
                self.assertEqual(code, 400, body)

    def test_3_exports_for_the_builds(self):
        self.assertTrue(self.saved, "сначала должен пройти test_1")
        tiles = self.panel.cli("--export-edits")
        self.assertEqual(tiles.returncode, 0, tiles.stderr)
        exported = json.loads(tiles.stdout.strip().splitlines()[-1])["items"]
        by_id = {item["id"]: item for item in exported}
        # В тайлы идут все виды, кроме правок маршрута и лимитов.
        for kind in GOOD:
            if kind in ("turn_ban", "maxspeed"):
                self.assertNotIn(self.saved[kind], by_id, kind)
            else:
                self.assertIn(self.saved[kind], by_id, kind)
        route = self.panel.cli("--export-route-patches")
        self.assertEqual(route.returncode, 0, route.stderr)
        items = json.loads(route.stdout.strip().splitlines()[-1])["items"]
        ids = {item["id"]: item for item in items}
        self.assertIn(self.saved["turn_ban"], ids)
        turn = ids[self.saved["u_turn"]]
        self.assertEqual((turn["kind"], turn["point"], turn["allow"], turn["gap_m"]), ("u_turn", POINT, True, 14))
        self.assertEqual(turn["version"], 1)
        limits = self.panel.cli("--export-limit-edits")
        self.assertEqual([item["id"] for item in json.loads(limits.stdout.strip().splitlines()[-1])["items"]],
                         [self.saved["maxspeed"]])

    def test_4_build_report_sets_statuses_by_fact(self):
        self.assertTrue(self.saved, "сначала должен пройти test_1")
        laid_kinds = ("point", "lanes", "u_turn", "geometry", "road_attrs", "address")
        report = [{"id": self.saved[kind], "version": 1, "applied": True, "reason": ""} for kind in laid_kinds]
        report.append({"id": self.saved["hide_generated"], "version": 1, "applied": False,
                       "reason": "дальше 25 м от дороги"})
        path = os.path.join(self.panel.dir, "edits_report.json")
        with open(path, "w", encoding="utf-8") as handle:
            json.dump(report, handle)
        done = self.panel.cli("--ingest-build-report", path)
        self.assertEqual(done.returncode, 0, done.stderr)
        self.assertEqual(json.loads(done.stdout.strip().splitlines()[-1]),
                         {"laid": len(laid_kinds), "failed": 1, "unknown": 0})
        _, edits = self.panel.json("GET", "/api/edits?id=%d" % self.saved["point"])
        self.assertIsNotNone(edits["edits"][0]["built_at"])
        _, todo = self.panel.json("GET", "/api/todo?south=41.2&west=69.1&north=41.4&east=69.4")
        self.assertEqual([item["id"] for item in todo["failed"]], [self.saved["hide_generated"]])
        self.assertEqual(todo["failed"][0]["reason"], "дальше 25 м от дороги")

    def test_5_edit_after_the_build_is_not_counted_as_built(self):
        self.assertTrue(self.saved, "сначала должен пройти test_1")
        code, current = self.panel.json("GET", "/api/edits?id=%d" % self.saved["lanes"])
        edit = current["edits"][0]
        code, body = self.panel.json("POST", "/api/edit", {
            "id": edit["id"], "version": edit["version"], "kind": "lanes", "geom": edit["geom"],
            "raw": edit["raw"], "props": {"lanes": 5}, "status": 1})
        self.assertEqual(code, 200, body)

    def test_6_release_marks_only_built_edits_as_published(self):
        self.assertTrue(self.saved, "сначала должен пройти test_1")
        code, _ = self.panel.request("POST", "/release/start", form={"channel": "map"})
        self.assertIn(code, (200, 303))
        nxt = self.panel.cli("--release-next")
        job = json.loads(nxt.stdout.strip().splitlines()[-1])["release"]
        self.assertEqual([c["channel"] for c in job["channels"]], ["map"])
        for state in ("running", "done"):
            done = self.panel.cli("--release-report", stdin=json.dumps(
                {"release": job["id"], "channel": "map", "state": state, "message": "Готово"}))
            self.assertEqual(done.returncode, 0, done.stderr)
        self.panel.cli("--release-finish", stdin=json.dumps({"release": job["id"]}))

        def status(kind):
            return self.panel.json("GET", "/api/edits?id=%d" % self.saved[kind])[1]["edits"][0]

        for kind in ("point", "u_turn", "geometry", "road_attrs", "address"):
            edit = status(kind)
            self.assertEqual((edit["status"], edit["release_id"]), (2, job["id"]), kind)
        # Не легла, изменена после сборки, не была в отчёте — к водителям не ушли.
        for kind in ("hide_generated", "lanes", "lane_layout", "venue"):
            self.assertEqual(status(kind)["status"], 1, kind)
        # Правки маршрута и лимитов едут своими сборками, не картой.
        for kind in ("turn_ban", "maxspeed"):
            self.assertEqual(status(kind)["status"], 1, kind)
        code, page = self.panel.request("GET", "/release")
        self.assertEqual(code, 200)
        self.assertIn("Правки карты в выпуске: 5", page)
        self.assertIn("Не легли на дорогу: <b>1</b>", page)

    def test_7_pipeline_after_publication_has_no_failed_left_for_published(self):
        _, todo = self.panel.json("GET", "/api/todo?south=41.2&west=69.1&north=41.4&east=69.4")
        self.assertEqual([item["id"] for item in todo["failed"]], [self.saved["hide_generated"]])

    # Проспект Навои из четырёх кусков и магистраль Темура: два участка по два куска.
    SEG_ROADS = [
        [3, 0, [4130000, 6925000, 100, 0], "Навои"], [3, 0, [4130100, 6925000, 100, 0], "Навои"],
        [3, 0, [4130200, 6925000, 100, 0], "Навои"], [3, 0, [4130300, 6925000, 100, 0], "Навои"],
        [3, 0, [4130200, 6924900, 0, 100], "Темура"], [3, 0, [4130200, 6925000, 0, 100], "Темура"],
    ]
    SOUTH = {"lat": 41.3005, "lon": 69.2500}

    def put_tiles(self):
        row, column = int((41.30 + 90) / 0.05), int((69.25 + 180) / 0.05)
        path = os.path.join(self.panel.dir, "tiles", "road2_%d_%d_s.json" % (row, column))
        with open(path, "w", encoding="utf-8") as handle:
            json.dump({"version": 2, "roads": self.SEG_ROADS}, handle)

    def act(self, action, **extra):
        return self.panel.json("POST", "/api/segment/act", dict(self.SOUTH, action=action, **extra))

    def test_8_segment_from_take_to_checked_and_back_to_the_queue(self):
        self.put_tiles()
        code, detail = self.panel.json("GET", "/api/segment?lat=41.3005&lon=69.25")
        self.assertEqual((code, detail["state"], detail["name"]), (200, "new", "Навои"))
        code, todo = self.panel.json("GET", "/api/todo?south=41.295&west=69.245&north=41.307&east=69.255")
        self.assertEqual(todo["segments"]["left"], 4)
        self.assertEqual(self.act("take")[1]["state"], "taken")
        self.assertEqual(self.act("done")[0], 409, "чек-лист не закрыт — проверен быть не может")
        for item in ("lanes", "arrows", "bus", "signals", "crossings", "limit", "cameras"):
            code, detail = self.act("check", item=item)
            self.assertEqual(code, 200, detail)
        self.assertTrue(detail["complete"])
        self.assertEqual(self.act("done")[1]["state"], "done")
        _, cover = self.panel.json("GET", "/api/segments?south=41.295&west=69.245&north=41.307&east=69.255")
        self.assertEqual([s["state"] for s in cover["segments"]], ["done"])
        # Проверенный участок из очереди ушёл.
        _, todo = self.panel.json("GET", "/api/todo?south=41.295&west=69.245&north=41.307&east=69.255")
        self.assertEqual(todo["segments"]["left"], 3)
        _, again = self.act("reopen")
        self.assertEqual(again["state"], "taken")

    def test_9_road_card_layout_spread_and_checklist(self):
        self.put_tiles()
        layout = {"fwd": [{"turns": "left"}, {"bus": True}], "bwd": [{"turns": "through"}], "centre": "double"}
        code, spread = self.panel.json("POST", "/api/edit/layout-spread", dict(self.SOUTH, scope="segment", props=layout))
        self.assertEqual(code, 200, spread)
        self.assertEqual(len(spread["made"]), 2)
        _, detail = self.panel.json("GET", "/api/segment?lat=41.3005&lon=69.25")
        status = {item["id"]: item["status"] for item in detail["items"]}
        self.assertEqual((status["lanes"], status["arrows"], status["bus"]), ("data", "data", "data"))
        code, snap = self.panel.json("POST", "/api/snap", self.SOUTH)
        self.assertEqual(code, 200)
        self.assertEqual(snap["candidates"][0]["arrows"], {"fwd": [], "bwd": []})
        code, body = self.panel.json("POST", "/api/edit", {
            "kind": "road_attrs", "geom": [[69.25, 41.3], [69.25, 41.301]], "raw": [69.25, 41.3],
            "props": {"cls": 4, "oneway": 1, "surface": "unpaved"}, "status": 1})
        self.assertEqual(code, 200, body)
        # Раскладка и свойства уходят в выгрузку для сборки карты.
        tiles = self.panel.cli("--export-edits")
        self.assertEqual(tiles.returncode, 0, tiles.stderr)
        exported = json.loads(tiles.stdout.strip().splitlines()[-1])["items"]
        made = {item["id"] for item in exported if item["kind"] == "lane_layout"}
        self.assertTrue({m["id"] for m in spread["made"]} <= made, "обе правки куска ушли в выгрузку")
        self.assertIn("road_attrs", {item["kind"] for item in exported})
        self.assertIn(body["id"], {item["id"] for item in exported})


    def test_10_camera_with_a_zone_from_the_card_to_the_database_record(self):
        """Камера «остановка запрещена» с зоной и часами: карточка → панель → выгрузка → строка базы → «Выкатка»."""
        zone = [[41.3100, 69.2500], [41.3102, 69.2500]]
        hours = {"from": "07:00", "to": "20:00", "days": [1, 2, 3, 4, 5]}
        code, body = self.panel.json("POST", "/api/camera/edit", {
            "id": 7, "type": "c", "covers": "both", "dir": 90, "checks": ["stop"], "zone": zone, "hours": hours,
            "speedLimit": None})
        self.assertEqual(code, 200, body)
        # Негодное отвергается словами: зона вне «места» и без направления «только эту сторону».
        code, body = self.panel.json("POST", "/api/camera/edit", {
            "id": 7, "type": "c", "covers": "both", "dir": 90, "checks": ["red"], "zone": zone})
        self.assertEqual(code, 400)
        self.assertIn("зона", body["error"])
        code, body = self.panel.json("POST", "/api/camera/edit", {"id": 7, "type": "c", "covers": "own"})
        self.assertEqual(code, 400)
        # Подсказка вида отвечает, но ничего не пишет.
        code, answer = self.panel.json("GET", "/api/camera/suggest?lat=41.31&lon=69.25&type=c")
        self.assertEqual((code, answer["source"]), (200, "rules"))
        # «Выкатка» говорит словами.
        code, page = self.panel.request("GET", "/release")
        self.assertEqual(code, 200)
        self.assertIn("#7: остановка запрещена, обе стороны, зона 22 м, 07:00–20:00 по будням", page)
        # Выгрузка для add_cameras.py → строка базы по контракту.
        done = self.panel.cli("--export-camera-edits")
        self.assertEqual(done.returncode, 0, done.stderr)
        exported = json.loads(done.stdout.strip().splitlines()[-1])["items"]
        sys.path.insert(0, HERE)
        import add_cameras
        base = [{"id": 7, "lat": 41.31, "lon": 69.25, "type": "Стационар камера", "dir": 270, "twin": True,
                 "speedLimit": 60}]
        out, done_ids, _ = add_cameras.apply_edits(base, exported)
        record = out[0]
        self.assertEqual(done_ids, [7])
        self.assertEqual(record["type"], "Стационар камера")
        self.assertEqual((record["covers"], record["dir"], record["checks"]), ("both", 90, ["stop"]))
        self.assertNotIn("twin", record, "обе стороны — старая сборка предупреждает обе")
        self.assertEqual(record["zone"], zone)
        self.assertEqual(record["hours"], hours)
        # Старая сборка: лишние поля — просто лишние, тип и обязательные поля на месте.
        self.assertTrue({"id", "lat", "lon", "type"} <= set(record))
        # Новая камера «только эту сторону» — twin для старых сборок.
        code, added = self.panel.json("POST", "/api/camera/add", {
            "lat": 41.3101, "lon": 69.2501, "type": "c", "covers": "own", "dir": 100, "checks": ["red"]})
        self.assertEqual(code, 200, added)
        rows = json.loads(self.panel.cli("--export-camera-additions").stdout.strip().splitlines()[-1])["items"]
        import admin
        fresh = admin.camera_record(rows[-1], 9000)
        self.assertEqual((fresh["covers"], fresh["twin"], fresh["dir"], fresh["checks"]), ("own", True, 100, ["red"]))
        # Отметка «в базе» снимает правку из очереди.
        self.panel.cli("--mark-camera-edits", "99", "7")
        code, details = self.panel.json("GET", "/api/camera/7")
        self.assertIsNone(details["edit"])


    # Имена test_a… и test_b…: unittest идёт по алфавиту, а test_10 стоит раньше test_1_ —
    # эти два зависят от test_1 и test_6 и должны идти после них.
    def patch(self, version):
        done = self.panel.cli("--export-search-patch", str(version))
        self.assertEqual(done.returncode, 0, done.stderr)
        return json.loads(done.stdout.strip().splitlines()[-1])

    def test_a_address_from_the_card_to_the_patch_and_out_of_it(self):
        """Адрес → найдётся в панели → заплатка → «Выкатка» → вошёл в карту → ушёл из заплатки."""
        where = [69.2611, 41.3211]
        code, body = self.panel.json("POST", "/api/edit", {
            "kind": "address", "geom": where, "raw": where, "status": 1,
            "props": {"street": "Бунёдкор", "number": "7Б", "entrance": [41.3212, 69.2612]}})
        self.assertEqual(code, 200, body)
        new_id = body["id"]
        # Поиск панели находит только что введённое, теми же правилами, что телефон.
        code, found = self.panel.json("GET", "/api/address?q=" + urllib.parse.quote("бунедкор 7б"))
        self.assertEqual((code, [p["title"] for p in found["places"]]), (200, ["Бунёдкор, 7Б"]))
        self.assertTrue(found["places"][0]["own"])
        def probe(text):
            code, answer = self.panel.json("GET", "/api/address/probe?q=%s&street=%s&number=%s" % (
                urllib.parse.quote(text), urllib.parse.quote("Бунёдкор"), urllib.parse.quote("7Б")))
            self.assertEqual(code, 200)
            return answer["found"]
        self.assertTrue(probe("Bunyodkor 7b"), "латиницей и без точек над «ё» телефон тоже найдёт")
        self.assertFalse(probe("Bunetkor 7b"), "опечатка в запросе не найдётся — панель говорит об этом заранее")
        # «Выкатка» называет канал и правку.
        code, page = self.panel.request("GET", "/release")
        self.assertIn("Адреса и места", page)
        self.assertIn("адрес: Бунёдкор 7Б", page)
        # Заплатка: новый адрес и место из первого теста, без публикованных и без людей.
        first = self.patch(1)
        self.assertEqual([h["number"] for h in first["houses"]], ["7Б"], "адрес из test_6 уже в карте и не едет")
        self.assertEqual(first["houses"][0]["entrance"], [41.3212, 69.2612])
        self.assertEqual([v["op"] for v in first["venues"]], ["add"])
        self.assertEqual(first["aliases"], [{"street": "Навои", "alias": "Навоий", "old": True}])
        self.assertNotIn("author", json.dumps(first))
        self.assertEqual(self.panel.cli("--mark-search-patch", "1").returncode, 0)
        code, page = self.panel.request("GET", "/release")
        self.assertNotIn("адрес: Бунёдкор 7Б", page, "опубликованное повторно не предлагается")
        # Сборка карты приняла правку и опубликована — правка уходит из заплатки.
        report = os.path.join(self.panel.dir, "edits_report2.json")
        with open(report, "w", encoding="utf-8") as handle:
            json.dump([{"id": new_id, "version": 1, "applied": True, "reason": ""}], handle)
        self.assertEqual(self.panel.cli("--ingest-build-report", report).returncode, 0)
        code, _ = self.panel.request("POST", "/release/start", form={"channel": "map"})
        self.assertIn(code, (200, 303))
        job = json.loads(self.panel.cli("--release-next").stdout.strip().splitlines()[-1])["release"]
        for state in ("running", "done"):
            self.panel.cli("--release-report", stdin=json.dumps(
                {"release": job["id"], "channel": "map", "state": state, "message": "Готово"}))
        self.panel.cli("--release-finish", stdin=json.dumps({"release": job["id"]}))
        code, page = self.panel.request("GET", "/release")
        self.assertIn("убрать из заплатки", page)
        second = self.patch(2)
        self.assertEqual(second["houses"], [])
        self.assertEqual([v["op"] for v in second["venues"]], ["add"], "место ещё не в карте")

    def test_b_hint_decisions_and_the_address_queue(self):
        """Подсказки по трекам и «адреса нет»: видны в «Что поправить», отказ запоминается."""
        movements = os.path.join(self.panel.dir, "movements.json")
        with open(movements, "w", encoding="utf-8") as handle:
            json.dump({"v": 1, "nodes": [], "hints": [
                {"kind": "uturn", "node": 5, "at": [41.3300, 69.2600], "count": 9, "flow": 20}]}, handle)
        # Путь к файлу панель берёт при запуске: свой экземпляр с подсказками.
        self.panel.stop_server()
        self.panel.env["RADARMAP_MOVEMENTS_PATH"] = movements
        self.panel.start_server()
        box = "south=41.32&west=69.25&north=41.34&east=69.27"
        _, todo = self.panel.json("GET", "/api/todo?" + box)
        self.assertEqual([h["kind"] for h in todo["hints"]], ["uturn"])
        key = todo["hints"][0]["key"]
        code, _ = self.panel.json("POST", "/api/hint/decide", {"key": key, "kind": "uturn", "verdict": "rejected"})
        self.assertEqual(code, 200)
        self.assertEqual(self.panel.json("GET", "/api/todo?" + box)[1]["hints"], [])
        # «Адреса нет» из api.py приходят в очередь, сгруппированные по тексту и клетке.
        import sqlite3
        conn = sqlite3.connect(self.panel.db)
        conn.execute("INSERT INTO search_misses VALUES('Бунёдкор 99','бунёдкор 99','262_498',?,4)", (time.strftime("%Y-%m-%d"),))
        conn.commit()
        conn.close()
        _, todo = self.panel.json("GET", "/api/todo?" + box)
        self.assertEqual([(g["street"], g["number"], g["count"]) for g in todo["misses"]], [("Бунёдкор", "99", 4)])


if __name__ == "__main__":
    # Тесты пронумерованы: порядок — это сценарий «поставил → собрал → выпустил».
    unittest.main(verbosity=2)
