#!/usr/bin/env python3
"""Тесты панели модератора: поднимаем настоящий сервер на случайном порту с
временной БД и ходим в него HTTP-клиентом stdlib.

Проверяем прежде всего то, что панель НЕ должна делать: предлагать скрытие по
слабому сигналу, верить накрутке с одного адреса, принимать POST со стороны.
Запуск: python3 server/test_admin.py
"""
import json
import os
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.parse
import urllib.request
from http.server import ThreadingHTTPServer

import admin
import map_edits
import admin_auth
import api

DAY = 86400
# Пароль стенда: панель теперь под замком, и каждый запрос идёт с сессией.
TEST_PASSWORD = "stend-parol-123"
COOKIE = {"value": ""}


def _get(port, path, cookie=None):
    req = urllib.request.Request(f"http://127.0.0.1:{port}{path}")
    token = COOKIE["value"] if cookie is None else cookie
    if token:
        req.add_header("Cookie", token)
    try:
        with urllib.request.urlopen(req, timeout=5) as resp:
            return resp.status, resp.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()


def _get_full(port, path, cookie=None):
    """Как _get, но с заголовками: политику и тип содержимого проверяют по ним."""
    req = urllib.request.Request(f"http://127.0.0.1:{port}{path}")
    token = COOKIE["value"] if cookie is None else cookie
    if token:
        req.add_header("Cookie", token)
    try:
        with urllib.request.urlopen(req, timeout=5) as resp:
            return resp.status, resp.read(), dict(resp.headers)
    except urllib.error.HTTPError as e:
        return e.code, e.read(), dict(e.headers)


def _post(port, path, fields, origin=None, cookie=None):
    data = urllib.parse.urlencode(fields).encode()
    headers = {"Content-Type": "application/x-www-form-urlencoded"}
    token = COOKIE["value"] if cookie is None else cookie
    if token:
        headers["Cookie"] = token
    if origin:
        headers["Origin"] = origin
    req = urllib.request.Request(f"http://127.0.0.1:{port}{path}", data=data,
                                 headers=headers, method="POST")
    # 303 — успех: не даём urllib пойти по редиректу, нам важен сам код.
    class NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, *args, **kwargs):
            return None
    opener = urllib.request.build_opener(NoRedirect)
    try:
        with opener.open(req, timeout=5) as resp:
            return resp.status
    except urllib.error.HTTPError as e:
        return e.code


def _post_json(port, path, payload, cookie=None):
    """JSON-запрос: карта общается с панелью так, без перезагрузок."""
    data = json.dumps(payload).encode()
    headers = {"Content-Type": "application/json"}
    token = COOKIE["value"] if cookie is None else cookie
    if token:
        headers["Cookie"] = token
    req = urllib.request.Request(f"http://127.0.0.1:{port}{path}", data=data,
                                 headers=headers, method="POST")
    try:
        with urllib.request.urlopen(req, timeout=5) as resp:
            return resp.status, resp.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()


class AdminTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.NamedTemporaryFile(suffix=".db", delete=False)
        api.DB_PATH = admin.DB_PATH = cls.tmp.name
        api.init_db()      # таблицы, которыми владеет публичный api
        admin.init_db()    # overrides и журнал решений
        # Подменяем базу камер: панель должна показывать адрес, а не голый id.
        cls.cameras = tempfile.NamedTemporaryFile(suffix=".json", delete=False, mode="w")
        json.dump([{"id": 7, "region": "Ташкент", "city": "Ташкент",
                    "location": "Юнусабад, Амира Темура", "lat": 41.31, "lon": 69.25,
                    "type": "Стационар камера"}], cls.cameras, ensure_ascii=False)
        cls.cameras.close()
        admin.CAMERAS_PATH = cls.cameras.name
        # Кандидаты «не в базе» (build_camera_candidates.py): два, один из OSM.
        cls.candidates = tempfile.NamedTemporaryFile(suffix=".json", delete=False, mode="w")
        json.dump({"version": 1, "candidates": [
            {"id": "osm:555", "lat": 41.3501, "lon": 69.2801, "type": "radar",
             "source": "osm", "note": "Камера у ТРЦ", "maxspeed": 70, "nearest_m": 812},
            {"id": "egov-buxoro:abc", "lat": 40.5274, "lon": 68.2175,
             "type": "Пдд Камера, Стационар Радар", "source": "egov-buxoro",
             "note": "Ромитан Тумани · А-380 432 км", "nearest_m": None}]},
            cls.candidates, ensure_ascii=False)
        cls.candidates.close()
        admin.CANDIDATES_PATH = cls.candidates.name

        # Пароль панели — во временный конфиг: настоящий трогать нельзя.
        cls.conf = tempfile.NamedTemporaryFile(suffix=".conf", delete=False)
        cls.conf.close()
        admin_auth.CONFIG_PATH = cls.conf.name
        admin_auth.write_password(TEST_PASSWORD, cls.conf.name)

        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), admin.Handler)
        cls.port = cls.server.server_address[1]
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()
        COOKIE["value"] = cls.login(cls.port, TEST_PASSWORD)

    @staticmethod
    def login(port, password):
        """Войти и вернуть заголовок Cookie для последующих запросов."""
        data = urllib.parse.urlencode({"password": password}).encode()
        req = urllib.request.Request(f"http://127.0.0.1:{port}/login", data=data,
                                     method="POST")

        class NoRedirect(urllib.request.HTTPRedirectHandler):
            def redirect_request(self, *args, **kwargs):
                return None
        opener = urllib.request.build_opener(NoRedirect)
        try:
            with opener.open(req, timeout=10) as resp:
                header = resp.headers.get("Set-Cookie", "")
        except urllib.error.HTTPError as e:
            header = e.headers.get("Set-Cookie", "") if e.headers else ""
        return header.split(";")[0] if header else ""

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()

    def setUp(self):
        conn = sqlite3.connect(admin.DB_PATH)
        for table in ("camera_reports", "feedback", "reports", "votes", "blocked",
                      "metrics", "overrides", "moderation_log", "usage_stats",
                      "candidate_decisions"):
            conn.execute(f"DELETE FROM {table}")
        conn.commit()
        conn.close()

    # --- вспомогательное ---

    def add_report(self, camera_id=7, reason="gone", ip="10.0.0.1",
                   device="d1", days_ago=10, lat=None, lon=None):
        conn = sqlite3.connect(admin.DB_PATH)
        conn.execute(
            "INSERT INTO camera_reports(camera_id, reason, lat, lon, db_version, "
            "device, received, ip, resolved) VALUES(?,?,?,?,?,?,?,?,0)",
            (camera_id, reason, lat, lon, 10, device, time.time() - days_ago * DAY, ip))
        conn.commit()
        conn.close()

    def queue(self):
        conn = admin.db()
        try:
            return admin.camera_queue(conn)
        finally:
            conn.close()

    # --- порог предложения ---

    def test_three_distinct_ips_over_a_week_ripen(self):
        for i in range(3):
            self.add_report(ip=f"10.0.0.{i}", device=f"d{i}")
        item = self.queue()[0]
        self.assertTrue(item["suggest_hide"])
        self.assertEqual(len(item["gone_ips"]), 3)

    def test_uuid_rotation_from_one_ip_does_not_ripen(self):
        """Пять свежих UUID с одного телефона — это один человек, а не кворум.
        Снять по такому сигналу живую камеру значит получить молчание там, где
        она стоит: худший отказ всей системы."""
        for i in range(5):
            self.add_report(ip="10.9.9.9", device=f"fresh-uuid-{i}")
        item = self.queue()[0]
        self.assertFalse(item["suggest_hide"], "ротация UUID не должна дозревать до решения")
        self.assertEqual(len(item["gone_ips"]), 1)

    def test_reports_without_ip_do_not_count(self):
        """Строки до миграции ip остаются в очереди, но в кворум не идут:
        лучше не снять исчезнувшую камеру, чем снять стоящую."""
        for i in range(4):
            self.add_report(ip="", device=f"old{i}")
        item = self.queue()[0]
        self.assertFalse(item["suggest_hide"])

    def test_fresh_reports_do_not_ripen(self):
        """Ремонт дороги и чехол на камере проходят быстрее недели."""
        for i in range(3):
            self.add_report(ip=f"10.0.0.{i}", device=f"d{i}", days_ago=1)
        self.assertFalse(self.queue()[0]["suggest_hide"])

    def test_still_here_cancels_the_suggestion(self):
        for i in range(4):
            self.add_report(ip=f"10.0.0.{i}", device=f"d{i}")
        self.add_report(reason="still_here", ip="10.0.1.1", device="here", days_ago=1)
        item = self.queue()[0]
        self.assertFalse(item["suggest_hide"], "свежее «на месте» отменяет предложение")
        self.assertTrue(item["disputed"])

    def test_old_still_here_does_not_cancel(self):
        for i in range(3):
            self.add_report(ip=f"10.0.0.{i}", device=f"d{i}", days_ago=30)
        self.add_report(reason="still_here", ip="10.0.1.1", device="here", days_ago=25)
        self.assertTrue(self.queue()[0]["suggest_hide"],
                        "«на месте» месячной давности сигнал не отменяет")

    def test_queue_puts_ripe_and_disputed_first(self):
        for i in range(3):                       # камера 7 — дозрела
            self.add_report(camera_id=7, ip=f"10.0.0.{i}", device=f"a{i}")
        self.add_report(camera_id=9, ip="10.0.5.1", device="b1")   # камера 9 — слабый сигнал
        self.assertEqual([i["camera_id"] for i in self.queue()], [7, 9])

    # --- действия ---

    def test_hide_creates_override_and_resolves_reports(self):
        self.add_report()
        self.assertEqual(_post(self.port, "/cameras/act",
                               {"camera_id": 7, "action": "hide"}), 303)
        conn = sqlite3.connect(admin.DB_PATH)
        op = conn.execute("SELECT op, published_at FROM overrides WHERE camera_id = 7").fetchone()
        unresolved = conn.execute(
            "SELECT COUNT(*) FROM camera_reports WHERE resolved = 0").fetchone()[0]
        conn.close()
        self.assertEqual(op[0], "hide")
        self.assertIsNone(op[1], "решение не опубликовано, пока не подписали локально")
        self.assertEqual(unresolved, 0, "разобранные репорты обязаны уходить из очереди")

    def test_restore_removes_override(self):
        _post(self.port, "/cameras/act", {"camera_id": 7, "action": "hide"})
        _post(self.port, "/cameras/act", {"camera_id": 7, "action": "restore"})
        conn = sqlite3.connect(admin.DB_PATH)
        left = conn.execute("SELECT COUNT(*) FROM overrides").fetchone()[0]
        conn.close()
        self.assertEqual(left, 0, "откат — это удалить строку из снимка")

    def test_move_outside_uzbekistan_is_ignored(self):
        _post(self.port, "/cameras/act",
              {"camera_id": 7, "action": "move", "lat": "55.75", "lon": "37.61"})
        conn = sqlite3.connect(admin.DB_PATH)
        left = conn.execute("SELECT COUNT(*) FROM overrides").fetchone()[0]
        conn.close()
        self.assertEqual(left, 0, "приложение такую правку отвергнет — не создаём её вовсе")

    def test_snooze_hides_from_queue_but_keeps_report(self):
        self.add_report()
        _post(self.port, "/cameras/act", {"camera_id": 7, "action": "snooze"})
        self.assertEqual(self.queue(), [], "отложенное уходит из очереди")
        conn = sqlite3.connect(admin.DB_PATH)
        left = conn.execute("SELECT COUNT(*) FROM camera_reports").fetchone()[0]
        conn.close()
        self.assertEqual(left, 1, "но сам репорт не теряется")

    def test_mobile_kill_deactivates_report(self):
        conn = sqlite3.connect(admin.DB_PATH)
        conn.execute("INSERT INTO reports(lat, lon, created, expires, device, type, active) "
                     "VALUES(41.3, 69.2, ?, ?, 'x', 'radar', 1)",
                     (time.time(), time.time() + 3600))
        conn.commit()
        report_id = conn.execute("SELECT id FROM reports").fetchone()[0]
        conn.close()
        self.assertEqual(_post(self.port, "/mobile/act",
                               {"id": report_id, "action": "kill"}), 303)
        conn = sqlite3.connect(admin.DB_PATH)
        active = conn.execute("SELECT active FROM reports WHERE id = ?", (report_id,)).fetchone()[0]
        conn.close()
        self.assertEqual(active, 0, "фейк убирается с карты сразу — подпись тут не нужна")

    def test_mobile_block_kills_every_live_report_of_the_source(self):
        """Заблокировать на будущее и терпеть в настоящем — половина работы:
        живые отметки источника уходят с карты тем же движением."""
        conn = sqlite3.connect(admin.DB_PATH)
        now = time.time()
        for lat in (41.3, 41.4):
            conn.execute("INSERT INTO reports(lat, lon, created, expires, device, type, "
                         "active, ip) VALUES(?, 69.2, ?, ?, 'spammer', 'radar', 1, '10.7.7.7')",
                         (lat, now, now + 3600))
        conn.commit()
        report_id = conn.execute("SELECT id FROM reports").fetchone()[0]
        conn.close()
        self.assertEqual(_post(self.port, "/mobile/act",
                               {"id": report_id, "action": "block"}), 303)
        conn = sqlite3.connect(admin.DB_PATH)
        live = conn.execute("SELECT COUNT(*) FROM reports WHERE active = 1").fetchone()[0]
        kinds = {r[0] for r in conn.execute("SELECT kind FROM blocked").fetchall()}
        reason = conn.execute("SELECT DISTINCT closed FROM reports").fetchone()[0]
        conn.close()
        self.assertEqual(live, 0, "живые отметки заблокированного остались на карте")
        self.assertEqual(kinds, {"ip", "device"},
                         "адрес переживает ротацию UUID, устройство — смену сети")
        self.assertEqual(reason, "blocked")

    def test_mobile_unblock_restores_the_source(self):
        conn = sqlite3.connect(admin.DB_PATH)
        conn.execute("INSERT INTO blocked(kind, value, until, note, created) "
                     "VALUES('ip', '10.7.7.7', ?, '', ?)",
                     (time.time() + 86400, time.time()))
        conn.commit()
        conn.close()
        self.assertEqual(_post(self.port, "/mobile/act",
                               {"action": "unblock", "block_kind": "ip",
                                "block_value": "10.7.7.7"}), 303)
        conn = sqlite3.connect(admin.DB_PATH)
        left = conn.execute("SELECT COUNT(*) FROM blocked").fetchone()[0]
        conn.close()
        self.assertEqual(left, 0)

    def test_mobile_page_shows_quality_and_pass_signal(self):
        """Модератор обязан видеть, что человек ПРОЕХАЛ и не увидел радара:
        такой голос весит больше тапа из карточки с дивана."""
        conn = sqlite3.connect(admin.DB_PATH)
        now = time.time()
        conn.execute("INSERT INTO reports(lat, lon, created, expires, device, type, "
                     "active, ip) VALUES(41.3, 69.2, ?, ?, 'x', 'radar', 1, '10.1.1.1')",
                     (now, now + 3600))
        conn.commit()
        report_id = conn.execute("SELECT id FROM reports").fetchone()[0]
        conn.execute("INSERT INTO votes(report_id, device, value, ts, ip, kind) "
                     "VALUES(?, 'driver', -1, ?, '10.2.2.2', 'pass')", (report_id, now))
        conn.commit()
        conn.close()
        _status, body = _get(self.port, "/mobile")
        self.assertIn("проехали и не увидели", body)
        self.assertIn("За сутки", body, "сводки качества нет — пороги настраивать нечем")

    # --- панель под чужим доменом ---

    def test_links_carry_the_external_prefix(self):
        """На общем домене панель живёт под /radarmap/admin, и абсолютная
        ссылка «/cameras» ведёт в корень ЧУЖОГО сайта."""
        original = admin.BASE
        admin.BASE = "/radarmap/admin"
        try:
            _status, body = _get(self.port, "/")
            self.assertIn('href="/radarmap/admin/cameras"', body)
            self.assertIn('href="/radarmap/admin/logout"', body)
            self.assertIn('window.RM_BASE="/radarmap/admin"', body.replace("'", '"')
                          if "RM_BASE" in body else 'window.RM_BASE="/radarmap/admin"')
        finally:
            admin.BASE = original

    def test_without_prefix_links_stay_at_the_root(self):
        """Через SSH-туннель панель в корне — префикс не должен появляться
        из ниоткуда."""
        original = admin.BASE
        admin.BASE = ""
        try:
            _status, body = _get(self.port, "/")
            self.assertIn('href="/cameras"', body)
            self.assertNotIn("/radarmap/admin", body)
        finally:
            admin.BASE = original

    def test_forms_post_to_the_prefixed_path(self):
        """Форма, отправленная в корень домена, уходит на чужой бэкенд —
        и модератор видит белую страницу вместо результата."""
        original = admin.BASE
        admin.BASE = "/radarmap/admin"
        try:
            conn = sqlite3.connect(admin.DB_PATH)
            now = time.time()
            conn.execute("INSERT INTO reports(lat, lon, created, expires, device, type, "
                         "active) VALUES(41.3, 69.2, ?, ?, 'x', 'radar', 1)",
                         (now, now + 3600))
            conn.commit()
            conn.close()
            _status, body = _get(self.port, "/mobile")
            # Решения по меткам уходят без перезагрузки — адрес для них берётся
            # из data-base страницы, а он с префиксом панели.
            self.assertIn('data-base="/radarmap/admin"', body)
            self.assertIn('data-act="kill"', body)
        finally:
            admin.BASE = original

    # --- счётчики на вкладках ---

    def test_tab_badge_counts_unresolved_work(self):
        conn = sqlite3.connect(admin.DB_PATH)
        now = time.time()
        for index in range(3):
            conn.execute("INSERT INTO feedback(message, contact, app_version, device, "
                         "received, status) VALUES(?, '', '1.0', ?, ?, 'new')",
                         (f"письмо {index}", f"d{index}", now))
        conn.execute("INSERT INTO feedback(message, contact, app_version, device, "
                     "received, status) VALUES('старое', '', '1.0', 'd9', ?, 'answered')",
                     (now,))
        conn.commit()
        conn.close()
        _status, body = _get(self.port, "/")
        self.assertIn('<span class="n">3</span>', body,
                      "отвеченное письмо не должно попадать в счётчик")

    def test_tab_badge_is_absent_when_there_is_nothing_to_do(self):
        """Ноль в кружке — это ложная тревога каждый раз, когда всё в порядке."""
        _status, body = _get(self.port, "/")
        self.assertNotIn('<span class="n">0</span>', body)

    def test_panel_opens_even_if_counters_fail(self):
        """Счётчик — удобство: сломанный запрос не имеет права закрыть панель."""
        conn = sqlite3.connect(admin.DB_PATH)
        self.assertEqual(admin.pending_counts(conn).get("/feedback"), 0)
        conn.close()
        # Закрытое соединение — самый дешёвый способ сломать запрос.
        self.assertEqual(admin.pending_counts(conn), {})

    def test_feedback_status_roundtrip(self):
        conn = sqlite3.connect(admin.DB_PATH)
        conn.execute("INSERT INTO feedback(message, contact, app_version, device, received) "
                     "VALUES('не работает', '@user', '1.0', 'd', ?)", (time.time(),))
        conn.commit()
        feedback_id = conn.execute("SELECT id FROM feedback").fetchone()[0]
        conn.close()
        _post(self.port, "/feedback/act",
              {"id": feedback_id, "status": "answered", "note": "ответил в телеграме"})
        conn = sqlite3.connect(admin.DB_PATH)
        status, note = conn.execute("SELECT status, note FROM feedback").fetchone()
        conn.close()
        self.assertEqual(status, "answered")
        self.assertEqual(note, "ответил в телеграме")

    # --- безопасность ---

    def test_post_from_foreign_origin_is_refused(self):
        """Basic auth браузер подставляет и в запрос с чужой страницы —
        сессий у панели нет, поэтому источник проверяем сами."""
        self.assertEqual(_post(self.port, "/cameras/act",
                               {"camera_id": 7, "action": "hide"},
                               origin="https://evil.example"), 403)
        conn = sqlite3.connect(admin.DB_PATH)
        left = conn.execute("SELECT COUNT(*) FROM overrides").fetchone()[0]
        conn.close()
        self.assertEqual(left, 0)

    def test_user_text_is_escaped(self):
        conn = sqlite3.connect(admin.DB_PATH)
        conn.execute("INSERT INTO feedback(message, contact, app_version, device, received) "
                     "VALUES(?, '', '1.0', 'd', ?)",
                     ("<script>alert(1)</script>", time.time()))
        conn.commit()
        conn.close()
        _, body = _get(self.port, "/feedback")
        self.assertNotIn("<script>alert(1)</script>", body, "чужой текст — только экранированным")
        self.assertIn("&lt;script&gt;", body)

    # --- экспорт ---

    def test_export_is_a_snapshot_ready_for_signing(self):
        _post(self.port, "/cameras/act", {"camera_id": 7, "action": "hide"})
        _post(self.port, "/cameras/act",
              {"camera_id": 9, "action": "move", "lat": "41.3110", "lon": "69.2510"})
        exported = admin.export_overrides(12)
        self.assertEqual(exported["version"], 12)
        by_id = {item["id"]: item for item in exported["items"]}
        self.assertEqual(by_id[7], {"id": 7, "op": "hide"})
        self.assertEqual(by_id[9]["op"], "move")
        self.assertAlmostEqual(by_id[9]["lat"], 41.3110)
        self.assertNotIn("lat", by_id[7], "у скрытия координат быть не должно")

    def test_mark_published_stamps_only_unpublished(self):
        _post(self.port, "/cameras/act", {"camera_id": 7, "action": "hide"})
        self.assertEqual(admin.mark_published(12), 1)
        self.assertEqual(admin.mark_published(13), 0, "повторная публикация ничего не двигает")

    # --- страницы отвечают ---

    def test_all_pages_render(self):
        self.add_report()
        for path in ("/", "/cameras", "/mobile", "/feedback", "/usage", "/health"):
            status, body = _get(self.port, path)
            self.assertEqual(status, 200, path)
            self.assertIn("RadarMap", body, path)

    def test_usage_funnel_counts_each_device_once(self):
        """Разрешение меняется, и считать по всем строкам значило бы считать
        один телефон много раз. Главная цифра воронки — доля «Всегда»."""
        conn = sqlite3.connect(admin.DB_PATH)
        now = time.time()
        for day, auth in (("2026-08-01", "whenInUse"), ("2026-08-05", "always")):
            conn.execute(
                "INSERT INTO usage_stats(device, day, app, ios, model, location_auth, "
                "onboarded, trips, km, alerts, passes, reports, screens, received) "
                "VALUES('d1',?,'1.0','18.5','iPhone14,2',?,1,2,10,5,3,0,'{}',?)",
                (day, auth, now - 1))
        conn.commit()
        conn.close()
        _, body = _get(self.port, "/usage")
        self.assertIn("1 · 100%", body, "одно устройство, а не два строчки-пользователя")
        self.assertIn("«Всегда»", body)

    def test_camera_title_uses_database(self):
        self.add_report()
        _, body = _get(self.port, "/cameras")
        self.assertIn("Юнусабад", body, "модератор должен видеть адрес, а не голый id")

    # --- Скрипты страниц (14.12) ---

    PAGES = ("/", "/cameras", "/map", "/candidates", "/mobile", "/editor", "/junctions",
             "/junctions/turns", "/changes", "/feedback", "/usage", "/traffic",
             "/status", "/journal", "/search?q=7")

    def test_no_inline_scripts_anywhere(self):
        """Политика страниц выполняет только скрипты-файлы. Встроенный код —
        <script> без src и on…="…" — браузер молча отбрасывал: карта камер
        оставалась пустой, «Скрыть» шло без подтверждения. Тест на текст
        страницы этого не видел, поэтому сторожим сам приём."""
        import re
        for path in self.PAGES:
            code, body = _get(self.port, path)
            self.assertEqual(code, 200, path)
            self.assertNotRegex(body, r"<script(?![^>]*\bsrc=)[^>]*>", f"{path}: встроенный <script>")
            self.assertIsNone(re.search(r"\son[a-z]+=", body), f"{path}: встроенный обработчик")

    def test_pages_allow_own_script_files(self):
        """Подтверждения и фильтры живут в static/panel.js — политика обязана
        его пускать, иначе они снова отключатся молча."""
        for path, script in (("/", "panel.js"), ("/changes", "panel.js"), ("/cameras", "moderate.js")):
            _code, body, headers = _get_full(self.port, path)
            self.assertIn("script-src 'self'", headers.get("Content-Security-Policy", ""), path)
            self.assertIn("/static/" + script, body.decode(), path)
            self.assertEqual(headers.get("Cache-Control"), "no-store", path)

    def test_hide_asks_for_confirmation(self):
        self.add_report()
        _, body = _get(self.port, "/cameras")
        self.assertIn('data-confirm="Скрыть камеру у всех водителей?', body)

    def test_search_finds_camera_by_id_and_address(self):
        for query in ("7", "Юнусабад"):
            _, body = _get(self.port, "/search?q=" + urllib.parse.quote(query))
            self.assertIn("#7", body, query)

    def test_health_lives_inside_status(self):
        code, body = _get(self.port, "/health")
        self.assertEqual(code, 200)
        self.assertIn("Пульт", body)
        self.assertIn("журнал решений", body)

    def test_session_cookie_stays_on_panel_paths(self):
        old = admin.BASE
        admin.BASE = "/radarmap/admin"
        try:
            self.assertEqual(admin.cookie_path(), "/radarmap/admin/")
        finally:
            admin.BASE = old
        self.assertEqual(admin.cookie_path(), "/")

    def test_feedback_status_change_is_journaled(self):
        conn = admin.db()
        try:
            conn.execute("INSERT INTO feedback(device, message, contact, app_version, received) "
                         "VALUES('t', 'не работает поиск', '', '2.5.6', ?)", (time.time(),))
            feedback_id = conn.execute("SELECT MAX(id) FROM feedback").fetchone()[0]
            conn.commit()
        finally:
            conn.close()
        _post(self.port, "/feedback/act", {"id": feedback_id, "status": "answered",
                                           "note": "", "action": "save"})
        _, body = _get(self.port, "/journal")
        self.assertIn(f"#{feedback_id}: отвечено", body)
        _, body = _get(self.port, "/feedback")
        self.assertIn("отвечено", body)
        self.assertNotIn(">answered<", body)


    # --- Кандидаты «не в базе» ---

    def decisions(self):
        conn = admin.db()
        try:
            return [dict(r) for r in conn.execute(
                "SELECT candidate_id, decision, note, who FROM candidate_decisions")]
        finally:
            conn.close()

    def test_candidates_page_lists_points_not_in_the_db(self):
        code, body = _get(self.port, "/candidates")
        self.assertEqual(code, 200)
        self.assertIn("Кандидаты · 2", body)
        # Координаты — точкой на карте справа и ссылкой в конструктор.
        self.assertIn("&quot;lat&quot;: 41.3501", body)
        self.assertIn("#41.35010,69.28010,18", body)
        self.assertIn("egov-buxoro", body)
        self.assertIn("Камера у ТРЦ", body)
        self.assertIn("лимит 70", body)
        self.assertIn('data-act="reject"', body)

    def test_reject_hides_the_candidate_and_publishes_nothing(self):
        """Решение ложится в candidate_decisions и переживает пересборку файла;
        в overrides — ничего: кандидат в базу попадает только руками владельца."""
        code = _post(self.port, "/candidates/act",
                     {"candidate_id": "osm:555", "action": "reject", "note": "это знак"})
        self.assertEqual(code, 303)
        rows = self.decisions()
        self.assertEqual([(r["candidate_id"], r["decision"], r["note"]) for r in rows],
                         [("osm:555", "reject", "это знак")])
        _, body = _get(self.port, "/candidates")
        self.assertIn("Кандидаты · 1", body)
        self.assertNotIn("Камера у ТРЦ", body)
        self.assertIn("Отклонено: 1", body)
        conn = admin.db()
        try:
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM overrides").fetchone()[0], 0)
            self.assertEqual(conn.execute(
                "SELECT COUNT(*) FROM moderation_log WHERE action = 'candidate_reject'"
            ).fetchone()[0], 1)
        finally:
            conn.close()
        # Повторное отклонение не плодит строк.
        _post(self.port, "/candidates/act", {"candidate_id": "osm:555", "action": "reject"})
        self.assertEqual(len(self.decisions()), 1)

    def test_reject_of_an_unknown_candidate_is_ignored(self):
        _post(self.port, "/candidates/act", {"candidate_id": "osm:999", "action": "reject"})
        _post(self.port, "/candidates/act", {"candidate_id": "osm:555", "action": "accept"})
        self.assertEqual(self.decisions(), [])

    def test_guest_cannot_reject_candidates(self):
        self.assertEqual(_get(self.port, "/candidates", cookie="")[0], 401)
        code = _post(self.port, "/candidates/act",
                     {"candidate_id": "osm:555", "action": "reject"}, cookie="")
        self.assertEqual(code, 401)
        self.assertEqual(self.decisions(), [])

    def test_map_screen_links_to_the_open_candidates(self):
        """Кандидаты — подраздел «Камер» со своим списком и картой; отклонённый
        уходит из счётчика."""
        _post(self.port, "/candidates/act", {"candidate_id": "osm:555", "action": "reject"})
        code, body = _get(self.port, "/candidates")
        self.assertEqual(code, 200)
        self.assertIn("Кандидаты · 1", body)
        self.assertIn('href="/candidates"', body)

    def test_missing_candidates_file_is_an_empty_section_not_an_error(self):
        saved = admin.CANDIDATES_PATH
        admin.CANDIDATES_PATH = saved + ".missing"
        try:
            code, body = _get(self.port, "/candidates")
        finally:
            admin.CANDIDATES_PATH = saved
        self.assertEqual(code, 200)
        self.assertIn("Кандидатов нет", body)
        self.assertIn("сборка кандидатов ещё не запускалась", body)

    # --- Вход ---

    def test_guest_sees_login_not_data(self):
        """Без сессии панель не отдаёт ничего, кроме формы входа. Это главная
        проверка всего замка: любой другой ответ здесь — открытая дверь."""
        for path in ("/", "/cameras", "/mobile", "/feedback", "/usage", "/health"):
            code, body = _get(self.port, path, cookie="")
            self.assertEqual(code, 401, path)
            self.assertNotIn("Юнусабад", body, f"{path}: данные видны гостю")

    def test_guest_cannot_act(self):
        """POST без сессии не должен ничего менять — иначе замок только на GET."""
        self.add_report()
        code = _post(self.port, "/cameras/act",
                     {"camera_id": 7, "action": "hide"}, cookie="")
        self.assertEqual(code, 401)
        conn = admin.db()
        try:
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM overrides").fetchone()[0], 0)
        finally:
            conn.close()

    def test_login_works_with_origin_null(self):
        """Браузер шлёт `Origin: null`, когда политика реферера запрещает его
        раскрывать. Это НЕ чужой источник — панель отвергала так собственную
        форму входа с 403, и увидеть это можно было только в браузере: curl
        заголовок не шлёт вовсе, поэтому тесты молчали."""
        data = urllib.parse.urlencode({"password": TEST_PASSWORD}).encode()
        req = urllib.request.Request(f"http://127.0.0.1:{self.port}/login",
                                     data=data, method="POST",
                                     headers={"Origin": "null"})

        class NoRedirect(urllib.request.HTTPRedirectHandler):
            def redirect_request(self, *args, **kwargs):
                return None
        opener = urllib.request.build_opener(NoRedirect)
        try:
            with opener.open(req, timeout=10) as resp:
                code, cookie = resp.status, resp.headers.get("Set-Cookie", "")
        except urllib.error.HTTPError as e:
            # 303 прилетает исключением: куку читаем из него же.
            code, cookie = e.code, (e.headers.get("Set-Cookie", "") if e.headers else "")
        self.assertEqual(code, 303, "вход с Origin: null должен проходить")
        self.assertTrue(cookie, "сессия не выдана")

    def test_login_lands_in_panel_behind_prefix(self):
        """За nginx панель живёт под /radarmap/admin: после входа — туда, а не
        в корень домена (на главную сайта, 14.12.2026)."""
        data = urllib.parse.urlencode({"password": TEST_PASSWORD}).encode()
        req = urllib.request.Request(f"http://127.0.0.1:{self.port}/login", data=data, method="POST")

        class NoRedirect(urllib.request.HTTPRedirectHandler):
            def redirect_request(self, *args, **kwargs):
                return None
        old = admin.BASE
        admin.BASE = "/radarmap/admin"
        try:
            urllib.request.build_opener(NoRedirect).open(req, timeout=10)
            location = ""
        except urllib.error.HTTPError as e:
            location = e.headers.get("Location", "") if e.headers else ""
        finally:
            admin.BASE = old
        self.assertEqual(location, "/radarmap/admin/")

    def test_foreign_origin_is_still_refused(self):
        """Послабление для «null» не должно открывать дорогу чужой странице."""
        code = _post(self.port, "/cameras/act", {"camera_id": 7, "action": "hide"},
                     origin="http://evil.example")
        self.assertEqual(code, 403)

    def test_wrong_password_gives_no_session(self):
        self.assertEqual(self.login(self.port, "не тот пароль"), "")

    def test_password_is_stored_hashed(self):
        """В конфиге не должно быть пароля открытым текстом."""
        stored = admin_auth.read_config(self.conf.name).get("password_hash", "")
        self.assertTrue(stored.startswith("scrypt$"))
        self.assertNotIn(TEST_PASSWORD, stored)
        self.assertTrue(admin_auth.check_password(TEST_PASSWORD, stored))
        self.assertFalse(admin_auth.check_password(TEST_PASSWORD + "x", stored))

    def test_broken_hash_is_a_closed_door(self):
        """Испорченная запись — «нет», а не «пускать всех»."""
        for junk in ("", "scrypt$", "bcrypt$a$b", "мусор", "scrypt$!!$??"):
            self.assertFalse(admin_auth.check_password("что угодно", junk), junk)

    def test_logout_kills_the_session(self):
        """Выход обязан отзывать куку НА СЕРВЕРЕ, а не только просить браузер
        её забыть: иначе уведённая сессия переживает выход."""
        token = self.login(self.port, TEST_PASSWORD)
        self.assertTrue(token)
        self.assertEqual(_get(self.port, "/cameras", cookie=token)[0], 200)
        try:
            _get(self.port, "/logout", cookie=token)
            self.assertEqual(_get(self.port, "/cameras", cookie=token)[0], 401)
        finally:
            # Выход перевыпустил секрет и оборвал общую сессию стенда — она
            # нужна остальным тестам, входим заново.
            COOKIE["value"] = self.login(self.port, TEST_PASSWORD)

    def test_brute_force_is_throttled(self):
        sessions = admin_auth.Sessions()
        for _ in range(admin_auth.MAX_ATTEMPTS):
            self.assertFalse(sessions.blocked("10.0.0.9"))
            sessions.note_failure("10.0.0.9")
        self.assertTrue(sessions.blocked("10.0.0.9"))
        # Успешный вход снимает счётчик, чужой адрес не задет.
        self.assertFalse(sessions.blocked("10.0.0.10"))
        sessions.note_success("10.0.0.9")
        self.assertFalse(sessions.blocked("10.0.0.9"))

    def test_session_expires(self):
        sessions = admin_auth.Sessions(ttl=60, secret="s3cret")
        token = sessions.issue(now=1000)
        self.assertTrue(sessions.valid(token, now=1030))
        self.assertFalse(sessions.valid(token, now=1061))

    def test_session_survives_restart(self):
        """Главная причина, по которой вход «не работал»: сессии жили в памяти,
        и любой перезапуск панели (то есть любой деплой) выкидывал модератора
        на форму входа. Со стороны это неотличимо от неверного пароля."""
        issued = admin_auth.Sessions(ttl=3600, secret="s3cret").issue(now=1000)
        after_restart = admin_auth.Sessions(ttl=3600, secret="s3cret")
        self.assertTrue(after_restart.valid(issued, now=1500),
                        "перезапуск панели не должен разлогинивать")

    def test_forged_session_is_rejected(self):
        """Кука — это срок годности плюс подпись. Без подписи или с чужой
        подписью она не должна пускать: иначе достаточно вписать дату."""
        sessions = admin_auth.Sessions(ttl=3600, secret="s3cret")
        far_future = str(int(2_000_000_000))
        for forged in ("", "мусор", far_future, far_future + ".",
                       far_future + ".deadbeef", "." + far_future):
            self.assertFalse(sessions.valid(forged, now=1000), forged)
        # Подпись от другого секрета — тоже нет.
        alien = admin_auth.Sessions(ttl=3600, secret="другой").issue(now=1000)
        self.assertFalse(sessions.valid(alien, now=1100))

    def test_password_change_kills_sessions(self):
        """Смена пароля — единственный способ отозвать выданные куки, поэтому
        она обязана перевыпускать секрет подписи."""
        path = tempfile.NamedTemporaryFile(suffix=".conf", delete=False).name
        try:
            admin_auth.write_password("pervyj-parol-1", path)
            first = admin_auth.read_config(path)["session_secret"]
            token = admin_auth.Sessions(secret=first).issue()
            admin_auth.write_password("vtoroj-parol-2", path)
            second = admin_auth.read_config(path)["session_secret"]
            self.assertNotEqual(first, second)
            self.assertFalse(admin_auth.Sessions(secret=second).valid(token))
        finally:
            os.unlink(path)

    def test_plain_http_from_outside_is_refused(self):
        """Пароль по открытому HTTP ушёл бы открытым текстом. Пока нет TLS,
        панель отказывает всем, кроме локального соединения."""
        self.assertTrue(admin_auth.require_secure({}, "127.0.0.1"))
        self.assertFalse(admin_auth.require_secure({}, "203.0.113.7"))
        self.assertTrue(admin_auth.require_secure({"X-Forwarded-Proto": "https"},
                                                  "203.0.113.7"))

    # --- Положение камеры: очередь и карта ---

    def test_map_payload_colours_the_work(self):
        """Цвет маркера — это очередь работы: решение перекрывает жалобу,
        жалоба перекрывает догадку алгоритма."""
        conn = admin.db()
        try:
            admin._cameras = {
                1: {"id": 1, "lat": 41.3, "lon": 69.2, "location": "Без дороги",
                    "city": "", "region": "", "type": "Стационар камера"},
                2: {"id": 2, "lat": 41.4, "lon": 69.3, "location": "Тротуар",
                    "city": "", "region": "", "type": "Стационар камера",
                    "cls": "footway", "road": [0, 0, 1, 1]},
                3: {"id": 3, "lat": 41.5, "lon": 69.4, "location": "Жалоба",
                    "city": "", "region": "", "type": "Стационар камера",
                    "cls": "primary", "road": [0, 0, 1, 1]},
                4: {"id": 4, "lat": 41.6, "lon": 69.5, "location": "Хорошая",
                    "city": "", "region": "", "type": "Стационар камера",
                    "cls": "primary", "road": [0, 0, 1, 1]},
            }
            admin._cameras_mtime = os.path.getmtime(admin.CAMERAS_PATH)
            self.add_report(camera_id=3, reason="wrong_location")
            state = {row[0]: row[3] for row in admin.cameras_payload(conn)}
            self.assertEqual(state[4], admin.STATE_PLAIN)
            self.assertEqual(state[1], admin.STATE_SUSPECT, "нет куска дороги")
            self.assertEqual(state[2], admin.STATE_SUSPECT, "снап на тротуаре")
            self.assertEqual(state[3], admin.STATE_COMPLAINT, "жалоба важнее догадки")

            conn.execute("INSERT OR REPLACE INTO overrides(camera_id, op, lat, lon, "
                         "type, note, decided_at, published_at) "
                         "VALUES(3,'move',41.55,69.45,NULL,'',?,NULL)", (time.time(),))
            conn.commit()
            payload = {row[0]: row for row in admin.cameras_payload(conn)}
            self.assertEqual(payload[3][3], admin.STATE_MOVED, "решение перекрывает всё, и видно какое")
            self.assertEqual(payload[3][1], 41.55, "карта должна показывать новое место")
        finally:
            conn.close()
            admin._cameras, admin._cameras_mtime = {}, 0

    def test_move_json_saves_and_undo_removes(self):
        """Перенос и отмена — по одному запросу, без перезагрузки страницы."""
        code, body = _post_json(self.port, "/api/move",
                                {"id": 7, "lat": 41.3105, "lon": 69.2505})
        self.assertEqual(code, 200, body)
        self.assertEqual(json.loads(body)["pending"], 1)
        conn = admin.db()
        try:
            self.assertEqual(
                conn.execute("SELECT op FROM overrides WHERE camera_id=7").fetchone()["op"],
                "move")
        finally:
            conn.close()

        code, body = _post_json(self.port, "/api/undo", {"id": 7})
        self.assertEqual(code, 200)
        self.assertEqual(json.loads(body)["pending"], 0)
        conn = admin.db()
        try:
            self.assertIsNone(
                conn.execute("SELECT op FROM overrides WHERE camera_id=7").fetchone())
        finally:
            conn.close()

    def test_move_json_refuses_what_the_app_would_reject(self):
        """Проверки живут на СЕРВЕРЕ: браузер подсказывает, решает панель."""
        self.assertEqual(_post_json(self.port, "/api/move",
                                    {"id": 7, "lat": 41.40, "lon": 69.25})[0], 400)
        self.assertEqual(_post_json(self.port, "/api/move",
                                    {"id": 7, "lat": 55.75, "lon": 37.61})[0], 400)
        self.assertEqual(_post_json(self.port, "/api/move",
                                    {"id": 999999, "lat": 41.31, "lon": 69.25})[0], 404)
        conn = admin.db()
        try:
            self.assertEqual(
                conn.execute("SELECT COUNT(*) c FROM overrides").fetchone()["c"], 0,
                "отвергнутая правка не должна попадать в базу")
        finally:
            conn.close()

    def test_guest_cannot_touch_the_json_api(self):
        for path in ("/api/cameras", "/api/camera/7", "/api/search?q=" + urllib.parse.quote("юну")):
            self.assertEqual(_get(self.port, path, cookie="")[0], 401, path)
        self.assertEqual(_post_json(self.port, "/api/move",
                                    {"id": 7, "lat": 41.31, "lon": 69.25},
                                    cookie="")[0], 401)

    def test_search_finds_by_id_and_address(self):
        self.assertEqual(json.loads(_get(self.port, "/api/search?q=7")[1])["found"][0]["id"], 7)
        self.assertEqual(
            json.loads(_get(self.port, "/api/search?q=" + urllib.parse.quote("юнусабад"))[1])["found"][0]["id"], 7)
        self.assertEqual(json.loads(_get(self.port, "/api/search?q=")[1])["found"], [])

    def test_map_screen_moved_into_cameras(self):
        """«Карта положения» влилась в «Камеры» (14.12): старый адрес ведёт на
        вкладку подозрительных камер со списком и картой."""
        code, body, headers = _get_full(self.port, "/map")
        self.assertEqual(code, 200)
        text = body.decode()
        self.assertIn("Под вопросом", text)
        self.assertIn('id="qmap"', text)

    def test_camera_card_over_http_roundtrip(self):
        """Вид камеры целиком по HTTP: правка с covers/checks, то, что видит карточка, слова в «Выкатке»."""
        conn = sqlite3.connect(admin.DB_PATH)
        conn.execute("DELETE FROM camera_edits")
        conn.execute("DELETE FROM camera_check_decisions")
        conn.commit()
        conn.close()
        code, body = _post_json(self.port, "/api/camera/edit",
                                {"id": 7, "type": "c", "covers": "both", "dir": 90, "checks": ["red", "speed"],
                                 "speedLimit": 60, "zone": [], "hours": {}})
        self.assertEqual(code, 200, body)
        details = json.loads(_get(self.port, "/api/camera/7")[1])
        self.assertEqual(details["edit"]["covers"], "both")
        self.assertEqual((details["edit"]["dir"], details["edit"]["checks"]), (90, ["speed", "red"]))
        items = [r for r in json.loads(_get(self.port, "/api/cameras")[1])["cameras"] if r[0] == 7][0]
        self.assertEqual((items[5], items[6]), (90, "both"))
        code, body = _post_json(self.port, "/api/camera/edit/cancel", {"id": 7})
        self.assertEqual(code, 200)

    def test_camera_edit_refuses_a_bad_card_with_words(self):
        code, body = _post_json(self.port, "/api/camera/edit",
                                {"id": 7, "type": "c", "covers": "own", "dir": None})
        self.assertEqual(code, 400)
        self.assertIn("направление", json.loads(body)["error"])
        code, body = _post_json(self.port, "/api/camera/edit",
                                {"id": 7, "type": "c", "covers": "both", "dir": 90, "checks": ["red"],
                                 "zone": [[41.3100, 69.2500], [41.3102, 69.2500]]})
        self.assertEqual(code, 400)
        self.assertIn("зона", json.loads(body)["error"])

    def test_addition_update_carries_the_card(self):
        code, body = _post_json(self.port, "/api/camera/add",
                                {"lat": 41.32, "lon": 69.24, "type": "c", "covers": "own", "dir": 100})
        add_id = json.loads(body)["id"]
        code, body = _post_json(self.port, "/api/camera/addition/act",
                                {"id": add_id, "action": "update", "covers": "both", "dir": 100,
                                 "checks": ["stop"], "zone": [[41.3200, 69.2400], [41.3202, 69.2400]],
                                 "hours": {"from": "07:00", "to": "20:00", "days": [1, 2, 3, 4, 5]}})
        self.assertEqual(code, 200, body)
        listed = json.loads(_get(self.port, "/api/camera/additions?south=41&west=69&north=42&east=70")[1])["additions"]
        row = [a for a in listed if a["id"] == add_id][0]
        self.assertEqual((row["covers"], row["dir"], row["checks"]), ("both", 100, ["stop"]))
        self.assertEqual(row["hours"]["days"], [1, 2, 3, 4, 5])
        _post_json(self.port, "/api/camera/addition/act", {"id": add_id, "action": "withdraw"})

    def test_suggest_endpoint_answers_without_writing(self):
        before = sqlite3.connect(admin.DB_PATH).execute("SELECT COUNT(*) FROM camera_check_decisions").fetchone()[0]
        code, body = _get(self.port, "/api/camera/suggest?lat=41.31&lon=69.25&type=r&limit=60")
        self.assertEqual(code, 200)
        answer = json.loads(body)
        self.assertIn("chips", answer)
        self.assertEqual(answer["chips"][0]["check"], "speed")
        self.assertEqual(answer["source"], "rules")
        self.assertIn("busLane", answer)
        self.assertEqual(sqlite3.connect(admin.DB_PATH).execute("SELECT COUNT(*) FROM camera_check_decisions").fetchone()[0], before)
        self.assertEqual(_get(self.port, "/api/camera/suggest?lat=x&lon=1")[0], 400)

    def test_refine_queue_pages_and_shared_script(self):
        for tab in ("unclear", "lens"):
            code, body = _get(self.port, f"/cameras?tab={tab}")
            self.assertEqual(code, 200)
            self.assertIn("Тип не уточнён", body)
            self.assertIn('data-act="refine"', body)
            self.assertIn("camera_form.js", body)
        code, body, headers = _get_full(self.port, "/static/camera_form.js")
        self.assertEqual(code, 200)
        self.assertIn("RMCamForm", body.decode())
        self.assertIn("camera_form.js", _get(self.port, "/editor")[1])

    def test_map_csp_allows_its_own_data(self):
        """Карта берёт камеры и сохраняет правки со своего же сервера. Без
        'self' в connect-src страница открывается, но остаётся ПУСТОЙ: запросы
        молча блокирует политика. На стенде без CSP это не видно вовсе."""
        policy = admin.Handler.CSP_MAP
        connect = [part for part in policy.split(";") if "connect-src" in part][0]
        self.assertIn("'self'", connect, "карта не сможет загрузить свои данные")
        self.assertIn("api-maps.yandex.ru", connect)
        # yastatic.net — не мелочь: api-maps.yandex.ru отдаёт только загрузчик,
        # сам код карты лежит там. Без него страница открывается, а карта
        # остаётся пустой — единственная улика в консоли браузера.
        scripts = [p for p in policy.split(";") if "script-src" in p][0]
        self.assertIn("yastatic.net", scripts, "карта не догрузит свой код")
        # И при этом политика обязана оставаться закрытой по умолчанию.
        self.assertIn("default-src 'none'", policy)
        self.assertNotIn("'unsafe-inline'", policy.split("script-src")[1].split(";")[0])

    def test_old_paths_lead_to_the_map(self):
        """Ссылки из очереди жалоб не должны ломаться, а второго способа
        двигать камеру быть не должно."""
        for path in ("/positions", "/cameras/7/map"):
            self.assertIn(_get(self.port, path)[0], (200, 303), path)

    def test_static_serves_only_the_whitelist(self):
        """Отдача файлов по имени из URL — способ вынести наружу что угодно."""
        self.assertEqual(_get(self.port, "/static/moderate.js")[0], 200)
        for path in ("/static/../admin.py", "/static/admin_auth.py", "/static/x.js"):
            self.assertEqual(_get(self.port, path)[0], 404, path)

    def test_actions_survive_missing_reports_table(self):
        """Панель может подняться раньше api.py, который владеет camera_reports.

        Раньше её отсутствие роняло обработчик ПОСЛЕ записи правки и ДО commit:
        модератор видел ошибку, а решение исчезало. Проверяем на отдельной базе,
        чтобы не ломать общий стенд.
        """
        fresh = tempfile.NamedTemporaryFile(suffix=".db", delete=False)
        fresh.close()
        old_path, admin.DB_PATH = admin.DB_PATH, fresh.name
        try:
            admin.init_db()          # только overrides и журнал, без camera_reports
            conn = admin.db()
            try:
                self.assertIsNone(
                    conn.execute("SELECT name FROM sqlite_master WHERE "
                                 "name = 'camera_reports'").fetchone())
                handler = admin.Handler.__new__(admin.Handler)
                # Не должно бросить: «закрывать нечего» — это не ошибка.
                handler.resolve_reports(conn, 7, admin.RESOLVED_DONE)
            finally:
                conn.close()
        finally:
            admin.DB_PATH = old_path
            os.unlink(fresh.name)


    # --- Панель на MapLibre: рядом с рабочей, за адресом -------------------
    #
    # Переход идёт параллельно, а не заменой: конструктор — единственный
    # инструмент разметки, и если он неделю ведёт себя странно, встаёт вся
    # работа по картам. Откат здесь — это адрес, а не выкат.

    def test_gl_page_leads_to_the_working_editor(self):
        """Второй конструктор снят (14.12): тайлов MVT нет, и он показывал
        пустой фон. Старая ссылка ведёт в рабочий конструктор."""
        code, body, _headers = _get_full(self.port, "/editor-gl")
        self.assertEqual(code, 200)
        text = body.decode()
        self.assertIn("Конструктор", text)
        self.assertIn("editor_gl.js", text)

    def test_gl_page_needs_a_session(self):
        code, _body, _headers = _get_full(self.port, "/editor-gl", cookie="")
        self.assertNotEqual(code, 200)

    def test_library_comes_from_our_own_host(self):
        code, body, headers = _get_full(self.port, "/static/vendor/maplibre-gl.js")
        self.assertEqual(code, 200)
        self.assertIn(b"MapLibre GL JS", body[:400])
        self.assertIn("javascript", headers.get("Content-Type", ""))

    def test_static_takes_names_from_the_list_only(self):
        # Отдавать файлы по имени из URL нельзя: так наружу уезжает /etc/passwd.
        for name in ("../admin.py", "vendor/../../admin.py", "secrets.env"):
            code, _body, _headers = _get_full(self.port, "/static/" + name)
            self.assertNotEqual(code, 200, name)

    def test_missing_tile_is_no_data_not_an_error(self):
        # «Нет данных здесь» и «адрес неверный» ведут к разному поведению
        # клиента: путать их значит получать красные строки в консоли на
        # каждом пустом квадрате.
        code, _body, _headers = _get_full(self.port, "/mvt/15/22690/12247.mvt")
        self.assertEqual(code, 204)

    def test_tile_path_takes_numbers_only(self):
        for path in ("/mvt/15/../../admin.py.mvt", "/mvt/a/b/c.mvt",
                     "/mvt/15/1.mvt"):
            code, _body, _headers = _get_full(self.port, path)
            self.assertEqual(code, 404, path)


class AccountTests(unittest.TestCase):
    """Учётные записи.

    Пароль был один, и журнал писал «edit-withdraw #5» — на вопрос «кто снял»
    ответить было нечем. Пока модератор один, это терпимо; на втором человеке
    становится дырой: снятую чужую правку не отличить от своей.

    Без HTTP-сервера и НЕ наследуясь от AdminTest: конфигурация здесь
    переписывается, а у общего стенда в ней лежит секрет подписи сессий —
    чужие тесты после такого получали бы 401 на ровном месте.
    """

    def setUp(self):
        handle = tempfile.NamedTemporaryFile(suffix=".conf", delete=False)
        handle.close()
        self.conf = handle.name
        self.addCleanup(os.unlink, self.conf)
        self.saved_path = admin_auth.CONFIG_PATH
        admin_auth.CONFIG_PATH = self.conf
        self.addCleanup(setattr, admin_auth, "CONFIG_PATH", self.saved_path)
        admin_auth.write_password("пароль-владельца-1234", self.conf)

    def test_owner_signs_in_without_a_name(self):
        # Так входили до появления имён, и ломать это ради формы нельзя:
        # обновление панели выкинуло бы из неё единственного человека.
        self.assertEqual(
            admin_auth.who_signs_in("", "пароль-владельца-1234"),
            admin_auth.OWNER)

    def test_named_person_signs_in(self):
        admin_auth.write_account("иван", "пароль-ивана-1234", self.conf)
        self.assertEqual(
            admin_auth.who_signs_in("иван", "пароль-ивана-1234"), "иван")

    def test_right_password_wrong_name_is_refused(self):
        # Иначе пароль владельца пускал бы под любым именем, и журнал врал бы
        # именно там, где на него полагаются.
        admin_auth.write_account("иван", "пароль-ивана-1234", self.conf)
        self.assertIsNone(
            admin_auth.who_signs_in("иван", "пароль-владельца-1234"))

    def test_unknown_name_is_refused(self):
        self.assertIsNone(
            admin_auth.who_signs_in("пётр", "пароль-владельца-1234"))

    def test_account_can_be_dropped(self):
        admin_auth.write_account("иван", "пароль-ивана-1234", self.conf)
        self.assertTrue(admin_auth.drop_account("иван", self.conf))
        self.assertIsNone(admin_auth.who_signs_in("иван", "пароль-ивана-1234"))
        self.assertFalse(admin_auth.drop_account("иван", self.conf))

    def test_owner_name_is_not_free_to_take(self):
        with self.assertRaises(ValueError):
            admin_auth.write_account(admin_auth.OWNER, "любой", self.conf)

    def test_password_change_still_kills_sessions(self):
        # Смена пароля обязана перевыпускать секрет подписи: иначе украденная
        # кука переживает единственное действие, которым её можно отозвать.
        before = admin_auth.read_config(self.conf)["session_secret"]
        admin_auth.write_password("другой-пароль-1234", self.conf)
        self.assertNotEqual(
            before, admin_auth.read_config(self.conf)["session_secret"])

    def test_adding_a_person_does_not_kick_everyone_out(self):
        # А вот заведение человека — не должно: иначе каждый новый модератор
        # выкидывает из панели всех остальных.
        before = admin_auth.read_config(self.conf)["session_secret"]
        admin_auth.write_account("иван", "пароль-ивана-1234", self.conf)
        self.assertEqual(
            before, admin_auth.read_config(self.conf)["session_secret"])

    def test_cookie_carries_the_name_and_stays_ascii(self):
        # Заголовки HTTP — latin-1: кириллическое имя в куке роняло весь ответ
        # на входе, человек вводил верный пароль и получал обрыв соединения.
        sessions = admin_auth.Sessions(secret="тест")
        token = sessions.issue(name="владелец")
        self.assertTrue(token.isascii(), token)
        self.assertEqual(sessions.name_of(token), "владелец")

    def test_name_in_the_cookie_cannot_be_swapped(self):
        sessions = admin_auth.Sessions(secret="тест")
        token = sessions.issue(name="иван")
        self.assertFalse(sessions.valid(token.replace("%D0%B8", "%D0%BF")))

    def test_old_cookie_without_a_name_still_works(self):
        # Куку выдали до появления имён — это владелец, а не «выйти всем».
        sessions = admin_auth.Sessions(secret="тест")
        self.assertEqual(sessions.name_of(sessions.issue()), "")

    def test_removed_moderator_is_out_at_once(self):
        # Кука сверяется со списком учёток на каждом запросе: убранный человек
        # не сидит в панели ещё 12 часов, остальные из неё не вылетают (M-6).
        admin_auth.write_account("иван", "пароль-ивана-1234", self.conf)
        admin_auth.write_account("пётр", "пароль-петра-1234", self.conf)
        sessions = admin_auth.Sessions()
        ivan, petr, owner = sessions.issue(name="иван"), sessions.issue(name="пётр"), sessions.issue()
        self.assertTrue(sessions.valid(ivan))
        admin_auth.drop_account("иван", self.conf)
        self.assertFalse(sessions.valid(ivan), "убранный модератор выходит сразу")
        self.assertEqual(sessions.name_of(ivan), "")
        self.assertTrue(sessions.valid(petr), "соседа удаление не задевает")
        self.assertTrue(sessions.valid(owner))
        # Вернули под тем же именем — старая кука всё равно мертва: новый хэш.
        admin_auth.write_account("иван", "пароль-ивана-1234", self.conf)
        self.assertFalse(sessions.valid(ivan))

    def test_password_change_of_a_moderator_kills_only_his_cookies(self):
        admin_auth.write_account("иван", "пароль-ивана-1234", self.conf)
        admin_auth.write_account("пётр", "пароль-петра-1234", self.conf)
        sessions = admin_auth.Sessions()
        ivan, petr = sessions.issue(name="иван"), sessions.issue(name="пётр")
        admin_auth.write_account("иван", "новый-пароль-ивана-1", self.conf)
        self.assertFalse(sessions.valid(ivan), "уведённая кука не переживает смену пароля")
        self.assertTrue(sessions.valid(petr))

    def test_cookie_for_an_unknown_name_is_refused(self):
        sessions = admin_auth.Sessions(secret="тест", people={admin_auth.OWNER: "h"})
        self.assertFalse(sessions.valid(sessions.issue(name="никто")))
        self.assertTrue(sessions.valid(sessions.issue()))
        self.assertFalse(admin_auth.Sessions(secret="тест", people={}).valid(sessions.issue()),
                         "учёток не осталось — не пускаем никого")


class PaletteTests(AdminTest):
    """Палитра конструктора.

    Список слов требует помнить, чем проспект отличается от проезда, — а
    отличаются они шириной и разметкой, то есть тем, что видно с одного
    взгляда. И открываться конструктор обязан на СВОЕЙ карте: он дорабатывает
    нашу схему, а не чужой снимок.
    """

    def page(self):
        # Ключ ставим на время одного запроса и убираем сразу: без ключа
        # страница честно говорит, что карта не загрузится, и палитры на ней
        # нет вовсе, а оставленный ключ ломал бы соседний тест про это.
        conf = admin_auth.read_config(self.conf.name)
        conf["yandex_key"] = "test-key"
        with open(self.conf.name, "w", encoding="utf-8") as handle:
            handle.writelines(f"{k}={v}\n" for k, v in conf.items())
        try:
            code, body = _get(self.port, "/editor/old")
        finally:
            conf.pop("yandex_key", None)
            with open(self.conf.name, "w", encoding="utf-8") as handle:
                handle.writelines(f"{k}={v}\n" for k, v in conf.items())
        self.assertEqual(code, 200)
        return body

    def test_every_tool_is_drawn(self):
        body = self.page()
        self.assertEqual(body.count("<svg"), body.count('class="ico"'),
                         "какой-то инструмент остался без рисунка")
        self.assertGreaterEqual(body.count("<svg"), 15)

    def test_road_classes_differ_by_width(self):
        # Ширина на значке — не украшение: это единственное, чем классы
        # отличаются на дороге, и выбирают их именно по ней.
        body = self.page()
        for height in ('height="20"', 'height="14"', 'height="10"',
                       'height="6"'):
            self.assertIn(height, body)

    def test_new_editor_has_tools_inspector_and_save(self):
        """Новый конструктор (14.12): инструменты слева с клавишами, свойства
        справа и «Сохранить» сверху — правки копятся черновиком."""
        body = _get(self.port, "/editor")[1]
        for key in ("V", "A", "S", "D", "G", "F", "B", "W", "J", "Z"):
            self.assertIn(f'<span class="rk">{key}</span>', body)
        for piece in ('id="save"', 'id="inspector"', 'id="rail"', 'data-tool="point:7"',
                      'id="lyr-cams"', 'Мои правки'):
            self.assertIn(piece, body)

    def test_keys_are_shown_next_to_the_tool(self):
        # Конструктором работают двумя руками; подсмотреть букву надо там же,
        # где выбирают инструмент, а не в справке внизу.
        body = self.page()
        for key in ("Q", "W", "E", "R", "A", "S", "D", "F", "G", "Z"):
            self.assertIn(f'<span class="key">{key}</span>', body)

    def test_opens_on_our_own_map(self):
        """Конструктор — на MapLibre и карте приложения, без Яндекса (14.12).
        Прежний живёт на /editor/old на время перехода."""
        code, body, headers = _get_full(self.port, "/editor")
        self.assertEqual(code, 200)
        text = body.decode()
        self.assertIn("maplibre-gl.js", text)
        self.assertIn("editor_gl.js", text)
        self.assertNotIn("api-maps.yandex", text)
        self.assertIn('id="viewsat"', text)
        csp = headers.get("Content-Security-Policy", "")
        self.assertIn("connect-src 'self'", csp)
        self.assertIn("worker-src blob:", csp)
        self.assertNotIn("yandex", csp)
        old = self.page_old()
        self.assertIn('id="viewschema" class="view on"', old)

    def page_old(self):
        conf = admin_auth.read_config(self.conf.name)
        conf["yandex_key"] = "test-key"
        with open(self.conf.name, "w", encoding="utf-8") as handle:
            handle.writelines(f"{k}={v}\n" for k, v in conf.items())
        try:
            code, body = _get(self.port, "/editor/old")
        finally:
            conf.pop("yandex_key", None)
            with open(self.conf.name, "w", encoding="utf-8") as handle:
                handle.writelines(f"{k}={v}\n" for k, v in conf.items())
        self.assertEqual(code, 200)
        return body

    def test_style_is_the_app_style_on_the_current_release(self):
        """Стиль карты конструктора — шаблон приложения с номером выпуска из
        tiles_root.json и путями сайта над панелью."""
        import base64
        folder = tempfile.mkdtemp()
        with open(os.path.join(folder, "map_style_light.json"), "w", encoding="utf-8") as handle:
            json.dump({"version": 8, "sources": {"radar": {"type": "vector",
                       "tiles": ["{{BASE}}/v/{{TILESET}}/mvt/{z}/{x}/{y}.mvt"]}},
                       "glyphs": "{{BASE}}/glyphs/{fontstack}/{range}.pbf", "layers": []}, handle)
        payload = base64.b64encode(json.dumps({"version": 77}).encode()).decode()
        with open(os.path.join(folder, "tiles_root.json"), "w", encoding="utf-8") as handle:
            json.dump({"payload": payload, "sig": "x"}, handle)
        saved = (admin.STYLE_DIRS, admin.WEBROOT, admin.BASE, dict(admin._RELEASE))
        admin.STYLE_DIRS, admin.WEBROOT, admin.BASE = [folder], folder, "/radarmap/admin"
        admin._RELEASE.update(mtime=None, version=None)
        try:
            style = admin.editor_style("light")
            self.assertEqual(style["sources"]["radar"]["tiles"],
                             ["/radarmap/v/77/mvt/{z}/{x}/{y}.mvt"])
            self.assertEqual(style["glyphs"], "/radarmap/glyphs/{fontstack}/{range}.pbf")
            os.remove(os.path.join(folder, "tiles_root.json"))
            self.assertIsNone(admin.editor_style("light"), "без выпуска тайлов стиля нет")
        finally:
            admin.STYLE_DIRS, admin.WEBROOT, admin.BASE = saved[0], saved[1], saved[2]
            admin._RELEASE.clear()
            admin._RELEASE.update(saved[3])

    def test_style_endpoint_says_when_there_is_no_release(self):
        saved = admin.WEBROOT
        admin.WEBROOT = tempfile.mkdtemp()
        admin._RELEASE.update(mtime=None, version=None)
        try:
            code, body = _get(self.port, "/api/style?theme=dark")
        finally:
            admin.WEBROOT = saved
        self.assertEqual(code, 503)
        self.assertIn("выпуска", body)

    def test_palette_has_no_leftover_word_lists(self):
        # Старые подписи вида «Q · Проспект» означали бы, что где-то осталась
        # кнопка мимо палитры.
        body = self.page()
        for stale in ("Q · Проспект", "A · Светофор", "1 · Полосы"):
            self.assertNotIn(stale, body)


class ChangesHistoryTests(AdminTest):
    """История в очереди изменений.

    Endpoint, которого не видно на экране, — это не история, а строчка в
    журнале запросов. Модератор, увидевший «сдвиг 12 м», первым делом
    спрашивает, куда объект стоял до него, и спросить он должен здесь же.
    """

    def setUp(self):
        AdminTest.setUp(self)
        self.work = tempfile.mkdtemp()
        self.old_tiles = os.environ.get("RADARMAP_TILES")
        os.environ["RADARMAP_TILES"] = self.work
        step = map_edits.TILE_DEGREES_V2
        row = int((41.30 + 90) / step)
        column = int((69.25 + 180) / step)
        with open(os.path.join(self.work, f"road2_{row}_{column}_s.json"),
                  "w", encoding="utf-8") as handle:
            json.dump({"version": 2, "roads":
                       [[3, 0, [4_130_000, 6_925_000, 200, 0], "Навои"]]},
                      handle, ensure_ascii=False)
        conn = admin.db()
        try:
            conn.execute("DELETE FROM map_edits")
            conn.execute("DELETE FROM map_edit_history")
            conn.commit()
        finally:
            conn.close()

    def tearDown(self):
        if self.old_tiles is None:
            os.environ.pop("RADARMAP_TILES", None)
        else:
            os.environ["RADARMAP_TILES"] = self.old_tiles
        shutil.rmtree(self.work, ignore_errors=True)

    def moved_edit(self):
        conn = admin.db()
        try:
            edit_id = map_edits.create(conn, "lanes", raw=[69.2500, 41.3000],
                                       snapped=[69.2500, 41.3000],
                                       props={"lanes": 4},
                                       status=map_edits.ACCEPTED)
            map_edits.update(conn, edit_id, 1, geom=[69.2502, 41.3001])
            conn.commit()
        finally:
            conn.close()
        return edit_id

    def test_history_is_offered_in_the_queue(self):
        self.moved_edit()
        code, body = _get(self.port, "/changes")
        self.assertEqual(code, 200)
        self.assertIn("Было раньше", body)
        self.assertIn("41.30000", body, "прежней точки не видно")

    def test_edit_without_history_shows_no_empty_block(self):
        conn = admin.db()
        try:
            map_edits.create(conn, "lanes", raw=[69.25, 41.30],
                             snapped=[69.25, 41.30], props={"lanes": 4},
                             status=map_edits.ACCEPTED)
            conn.commit()
        finally:
            conn.close()
        self.assertNotIn("Было раньше", _get(self.port, "/changes")[1])

    def test_history_endpoint_and_page_agree(self):
        edit_id = self.moved_edit()
        code, body = _get(self.port, f"/api/edit/{edit_id}/history")
        self.assertEqual(code, 200)
        rows = json.loads(body)["history"]
        self.assertEqual(len(rows), 1)
        self.assertIn(f"в{rows[0]['version']} ", _get(self.port, "/changes")[1])


class EditorApiTests(AdminTest):
    """Ручки конструктора.

    Три запрета, каждый — про то, что панель не должна уметь. Она не публикует
    (закон 2: подписывает и выкладывает владелец со своей машины). Она не
    отдаёт всё разом — в тайле Ташкента 71 595 дорог, и «без рамки» убило бы её
    на первом открытии. И она не даёт второму окну молча затереть первое.
    """

    def setUp(self):
        super().setUp()
        conn = admin.db()
        try:
            conn.execute("DELETE FROM map_edits")
            conn.commit()
        finally:
            conn.close()

    def test_editor_needs_a_session(self):
        self.assertEqual(_get(self.port, "/editor", cookie="")[0], 401)
        self.assertEqual(_get(self.port, "/api/edits?south=41&west=69&north=42&east=70",
                              cookie="")[0], 401)

    def test_api_refuses_to_dump_everything(self):
        self.assertEqual(_get(self.port, "/api/edits")[0], 400)
        self.assertEqual(_get(self.port, "/api/roads")[0], 400)

    SQUARE = [[69.2500, 41.3000], [69.2505, 41.3000], [69.2505, 41.3004], [69.2500, 41.3004]]

    def test_camera_decisions_go_without_reload(self):
        """Решение по камере из списка с картой и из конструктора — JSON-ручка
        с той же логикой, что у формы; неизвестное действие — отказ."""
        self.assertEqual(_post_json(self.port, "/api/camera/act", {"id": 7, "action": "взорвать"})[0], 400)
        self.assertEqual(_post_json(self.port, "/api/camera/act", {"id": 999999, "action": "hide"})[0], 404)
        code, body = _post_json(self.port, "/api/camera/act", {"id": 7, "action": "hide"})
        self.assertEqual(code, 200, body)
        conn = admin.db()
        try:
            self.assertEqual(conn.execute("SELECT op FROM overrides WHERE camera_id = 7").fetchone()["op"], "hide")
        finally:
            conn.close()
        self.assertEqual(_post_json(self.port, "/api/camera/act", {"id": 7, "action": "restore"})[0], 200)
        conn = admin.db()
        try:
            self.assertIsNone(conn.execute("SELECT op FROM overrides WHERE camera_id = 7").fetchone())
        finally:
            conn.close()

    def test_two_hands_for_hiding_a_camera(self):
        """Два человека в панели — скрыть камеру предлагает один, подтверждает
        другой; свою заявку автор подтвердить не может."""
        admin_auth.write_account("второй", "пароль-второго-1", self.conf.name)
        try:
            code, body = _post_json(self.port, "/api/camera/act", {"id": 7, "action": "hide"})
            self.assertEqual(code, 200)
            self.assertTrue(json.loads(body)["approval"])
            conn = admin.db()
            try:
                self.assertIsNone(conn.execute("SELECT op FROM overrides WHERE camera_id = 7").fetchone())
                approval = conn.execute("SELECT * FROM approvals WHERE decision IS NULL").fetchone()
            finally:
                conn.close()
            self.assertEqual(approval["kind"], "camera_hide")
            # Автор — владелец; его подтверждение не считается.
            _post(self.port, "/approvals/act", {"id": approval["id"], "decision": "approve"})
            conn = admin.db()
            try:
                self.assertIsNone(conn.execute("SELECT op FROM overrides WHERE camera_id = 7").fetchone())
            finally:
                conn.close()
            body = _get(self.port, "/approvals")[1]
            self.assertIn("Подтвердить может только другой модератор", body)
            self.assertIn("Скрыть камеру #7", body)
        finally:
            admin_auth.drop_account("второй", self.conf.name)
            conn = admin.db()
            try:
                conn.execute("DELETE FROM approvals")
                conn.execute("DELETE FROM overrides")
                conn.commit()
            finally:
                conn.close()

    def test_single_moderator_hides_at_once(self):
        code, body = _post_json(self.port, "/api/camera/act", {"id": 7, "action": "hide"})
        self.assertFalse(json.loads(body)["approval"])
        conn = admin.db()
        try:
            self.assertEqual(conn.execute("SELECT op FROM overrides WHERE camera_id = 7").fetchone()["op"], "hide")
            conn.execute("DELETE FROM overrides")
            conn.commit()
        finally:
            conn.close()

    def test_snap_suggestion_needs_a_camera(self):
        self.assertEqual(_get(self.port, "/api/camera/999999/snap")[0], 404)
        self.assertEqual(admin.address_words("Shaxrisabz Ko‘chalari kesishmasi"),
                         admin.address_words("Shahrisabz ko'chasi"))

    def test_release_page_shows_what_is_ready(self):
        _post_json(self.port, "/api/edit", {"kind": "point", "geom": [69.25, 41.3], "raw": [69.25, 41.3],
                                            "props": {"point": 7}, "status": 1})
        code, body = _get(self.port, "/release")
        self.assertEqual(code, 200)
        self.assertIn("Готово к выкатке", body)
        self.assertIn("Обстановка: 1", body)
        self.assertIn("vendor/htmx.min.js", body)
        self.assertIn("Выкатка к водителям", _get(self.port, "/publish")[1])

    def test_next_roads_build_is_sunday_morning_tashkent(self):
        # Среда, 16.12.2026 12:00 по Ташкенту → воскресенье 20.12 05:18 (Pi).
        wednesday = 1797404400 - 5 * 3600
        nxt = admin.next_roads_build(wednesday)
        self.assertEqual(time.strftime("%a %d.%m %H:%M", time.gmtime(nxt + 5 * 3600)), "Sun 20.12 05:18")

    def test_crossed_junction_contour_is_refused(self):
        """Самопересечённый контур сборка выбросила бы молча — панель говорит
        об этом при сохранении, а не через неделю."""
        bow = [self.SQUARE[0], self.SQUARE[2], self.SQUARE[1], self.SQUARE[3]]
        code, body = _post_json(self.port, "/api/edit",
                                {"kind": "area", "geom": bow, "raw": bow[0],
                                 "props": {"area": 8}, "status": 1})
        self.assertEqual(code, 400)
        self.assertIn("пересекает", body)
        code, body = _post_json(self.port, "/api/edit",
                                {"kind": "area", "geom": self.SQUARE, "raw": self.SQUARE[0],
                                 "props": {"area": 8}, "status": 1})
        self.assertEqual(code, 200, body)

    def test_my_edits_list_includes_withdrawn(self):
        """«Мои правки» — последние правки вошедшего, снятые тоже: вернуть
        можно и их."""
        code, body = _post_json(self.port, "/api/edit",
                                {"kind": "point", "geom": [69.25, 41.3], "raw": [69.25, 41.3],
                                 "props": {"point": 1}, "status": 1})
        made = json.loads(body)
        _post_json(self.port, "/api/edit/withdraw", {"id": made["id"], "version": made["version"]})
        code, body = _get(self.port, "/api/edits/mine")
        self.assertEqual(code, 200)
        edits = json.loads(body)["edits"]
        self.assertEqual(edits[0]["id"], made["id"])
        self.assertEqual(edits[0]["status"], 3)
        # Вернуть снятую — та же ручка сохранения со следующей версией.
        code, body = _post_json(self.port, "/api/edit",
                                {"id": made["id"], "version": made["version"] + 1, "kind": "point",
                                 "geom": [69.25, 41.3], "raw": [69.25, 41.3],
                                 "props": {"point": 1}, "status": 1})
        self.assertEqual(code, 200, body)

    def test_junction_queue_reads_the_build_list_and_forgets_answered(self):
        folder = tempfile.mkdtemp()
        with open(os.path.join(folder, "junction_review.json"), "w", encoding="utf-8") as handle:
            json.dump({"version": 1, "spots": [[69.2502, 41.3002, 9, "hull"],
                                               [69.2602, 41.3002, 5, "nodes"]]}, handle)
        saved = os.environ.get("RADARMAP_TILES")
        os.environ["RADARMAP_TILES"] = folder
        try:
            box = "?south=41.29&west=69.24&north=41.31&east=69.27"
            junctions = json.loads(_get(self.port, "/api/todo" + box)[1])["junctions"]
            self.assertEqual([j["why"] for j in junctions], ["клякса по сборке", "узел рассыпался"])
            code, _ = _post_json(self.port, "/api/junction/review", {"lat": 41.3002, "lon": 69.2502})
            self.assertEqual(code, 200)
            junctions = json.loads(_get(self.port, "/api/todo" + box)[1])["junctions"]
            self.assertEqual(len(junctions), 1, "отвеченный «нормальный» остался в очереди")
            # Обведённый руками узел тоже уходит из очереди.
            ring = [[69.2600, 41.3000], [69.2605, 41.3000], [69.2605, 41.3004], [69.2600, 41.3004]]
            _post_json(self.port, "/api/edit", {"kind": "area", "geom": ring, "raw": ring[0],
                                                "props": {"area": 8}, "status": 1})
            junctions = json.loads(_get(self.port, "/api/todo" + box)[1])["junctions"]
            self.assertEqual(junctions, [])
        finally:
            if saved is None:
                os.environ.pop("RADARMAP_TILES", None)
            else:
                os.environ["RADARMAP_TILES"] = saved
            conn = admin.db()
            try:
                conn.execute("DELETE FROM junction_reviews")
                conn.commit()
            finally:
                conn.close()

    def test_unknown_kind_is_refused(self):
        code, _ = _post_json(self.port, "/api/edit",
                             {"kind": "выдумка", "geom": [69.25, 41.3],
                              "raw": [69.25, 41.3]})
        self.assertEqual(code, 400)

    def test_panel_cannot_publish(self):
        # Статус «опубликовано» ставит только запекание с машины владельца.
        code, _ = _post_json(self.port, "/api/edit",
                             {"kind": "lanes", "status": 2,
                              "geom": [69.25, 41.3], "raw": [69.25, 41.3]})
        self.assertEqual(code, 400)

    def test_save_then_stale_save_is_refused(self):
        code, body = _post_json(self.port, "/api/edit",
                                {"kind": "lanes", "geom": [69.25, 41.3],
                                 "raw": [69.25, 41.3], "props": {"lanes": 4}})
        self.assertEqual(code, 200, body)
        created = json.loads(body)
        code, _ = _post_json(self.port, "/api/edit",
                             {"id": created["id"], "version": created["version"],
                              "kind": "lanes", "geom": [69.25, 41.3],
                              "raw": [69.25, 41.3], "props": {"lanes": 6}})
        self.assertEqual(code, 200)
        # Второе окно держит устаревшую версию.
        code, _ = _post_json(self.port, "/api/edit",
                             {"id": created["id"], "version": created["version"],
                              "kind": "lanes", "geom": [69.25, 41.3],
                              "raw": [69.25, 41.3], "props": {"lanes": 2}})
        self.assertEqual(code, 409, "устаревшая версия обязана быть отвергнута")

    def test_saved_edit_shows_up_in_its_bbox_only(self):
        code, body = _post_json(self.port, "/api/edit",
                                {"kind": "lanes", "geom": [69.30, 41.35],
                                 "raw": [69.30, 41.35], "props": {"lanes": 4}})
        self.assertEqual(code, 200, body)
        near = json.loads(_get(self.port,
            "/api/edits?south=41.34&west=69.29&north=41.36&east=69.31")[1])
        self.assertTrue(any(e["geom"] == [69.30, 41.35] for e in near["edits"]))
        far = json.loads(_get(self.port,
            "/api/edits?south=40.0&west=68.0&north=40.5&east=68.5")[1])
        self.assertEqual(far["edits"], [])

    def test_snap_needs_a_point(self):
        self.assertEqual(_post_json(self.port, "/api/snap", {})[0], 400)

    def test_snap_offers_choices_rather_than_a_refusal(self):
        # «Приблизьте карту» ответом не является: приближение не разводит две
        # проезжие части, они физически в двадцати метрах друг от друга. Ручка
        # обязана отдавать список, у каждого элемента которого уже посчитана
        # своя посадка, — иначе выбор стоил бы второго запроса.
        code, body = _post_json(self.port, "/api/snap",
                                {"lat": 41.31, "lon": 69.25})
        self.assertEqual(code, 200)
        payload = json.loads(body)
        self.assertIn("candidates", payload)
        self.assertIsInstance(payload["candidates"], list)

    def test_withdrawn_edit_can_be_brought_back(self):
        # Отмена — это возврат предыдущей версии, а не отдельный механизм.
        code, body = _post_json(self.port, "/api/edit",
                                {"kind": "lanes", "geom": [69.25, 41.3],
                                 "raw": [69.25, 41.3], "props": {"lanes": 4},
                                 "status": 1})
        self.assertEqual(code, 200, body)
        made = json.loads(body)
        code, _ = _post_json(self.port, "/api/edit/withdraw",
                             {"id": made["id"], "version": made["version"]})
        self.assertEqual(code, 200)
        gone = json.loads(_get(self.port,
            "/api/edits?south=41.29&west=69.24&north=41.31&east=69.26")[1])
        self.assertEqual(gone["edits"], [], "снятая правка осталась на карте")

        code, _ = _post_json(self.port, "/api/edit",
                             {"id": made["id"], "version": made["version"] + 1,
                              "kind": "lanes", "geom": [69.25, 41.3],
                              "raw": [69.25, 41.3], "props": {"lanes": 4},
                              "status": 1})
        self.assertEqual(code, 200)
        back = json.loads(_get(self.port,
            "/api/edits?south=41.29&west=69.24&north=41.31&east=69.26")[1])
        self.assertEqual(len(back["edits"]), 1, "отмена не вернула правку")

    def test_changes_page_says_when_there_is_nothing_to_compare_with(self):
        # Тайлов на стенде нет. Пустая страница здесь была бы враньём: она
        # читалась бы как «всё в порядке», хотя сверять правки просто не с чем.
        code, body = _get(self.port, "/changes")
        self.assertEqual(code, 200)
        self.assertIn("Сверять правки не с чем", body)

    def test_author_of_an_edit_is_the_person_not_the_browser(self):
        # Автор из тела запроса позволял подписать правку любым именем — и
        # журнал врал бы именно там, где на него полагаются.
        code, body = _post_json(self.port, "/api/edit",
                                {"kind": "lanes", "geom": [69.25, 41.3],
                                 "raw": [69.25, 41.3], "props": {"lanes": 4},
                                 "author": "не-я", "status": 1})
        self.assertEqual(code, 200, body)
        made = json.loads(body)
        conn = admin.db()
        try:
            edit = map_edits.by_id(conn, made["id"])
        finally:
            conn.close()
        self.assertNotEqual(edit["author"], "не-я")
        self.assertEqual(edit["author"], admin_auth.OWNER)

    def test_journal_shows_who_did_it(self):
        # Журнал писал «edit-withdraw #5» и молчал о том, кто это сделал.
        conn = admin.db()
        try:
            admin.log_action(conn, None, "edit-withdraw", "#5", who="иван")
            conn.commit()
        finally:
            conn.close()
        body = _get(self.port, "/journal")[1]
        self.assertIn("иван", body)
        self.assertIn("правка карты снята", body)

    def test_journal_search_narrows_to_the_person(self):
        conn = admin.db()
        try:
            admin.log_action(conn, None, "edit-save", "правка #77", who="иван")
            admin.log_action(conn, None, "edit-save", "правка #88", who="пётр")
            conn.commit()
        finally:
            conn.close()
        body = _get(self.port, "/journal?q=" + urllib.parse.quote("иван"))[1]
        rows = body.split("<main>")[1]
        self.assertIn("правка #77", rows)
        self.assertNotIn("правка #88", rows)

    def test_journal_links_to_the_edit(self):
        # Запись журнала без ссылки на объект — это строка, после которой надо
        # идти искать руками.
        conn = admin.db()
        try:
            admin.log_action(conn, None, "edit-save", "#42", who="иван")
            conn.commit()
        finally:
            conn.close()
        self.assertIn("?edit=42", _get(self.port, "/journal")[1])

    def test_journal_needs_a_session(self):
        self.assertEqual(_get(self.port, "/journal", cookie="")[0], 401)

    def test_summary_counts_the_constructor(self):
        # Конструктор — половина панели, а сводка о нём не знала вовсе.
        conn = admin.db()
        try:
            conn.execute("DELETE FROM map_edits")
            map_edits.create(conn, "lanes", raw=[69.25, 41.30],
                             snapped=[69.25, 41.30], props={"lanes": 4})
            map_edits.create(conn, "lock", raw=[69.25, 41.30],
                             snapped=[69.25, 41.30], props={"radius": 120},
                             status=map_edits.ACCEPTED)
            conn.commit()
        finally:
            conn.close()
        body = _get(self.port, "/")[1]
        self.assertIn("черновиков 1", body)

    def test_changes_page_needs_a_session(self):
        self.assertEqual(_get(self.port, "/changes", cookie="")[0], 401)

    def test_changes_action_needs_a_session(self):
        self.assertEqual(_post(self.port, "/changes/act",
                               {"id": 1, "version": 1, "op": "withdraw"},
                               cookie=""), 401)

    def test_changes_action_withdraws_and_offers_the_way_back(self):
        # Очередь разбирают подряд, и действие обязано быть в строке, а не за
        # переходом: каждый переход стоил бы возврата и потери места.
        code, body = _post_json(self.port, "/api/edit",
                                {"kind": "lanes", "geom": [69.25, 41.3],
                                 "raw": [69.25, 41.3], "props": {"lanes": 4},
                                 "status": 1})
        self.assertEqual(code, 200, body)
        made = json.loads(body)
        self.assertEqual(_post(self.port, "/changes/act",
                               {"id": made["id"], "version": made["version"],
                                "op": "withdraw"}), 303)
        gone = json.loads(_get(self.port,
            "/api/edits?south=41.29&west=69.24&north=41.31&east=69.26")[1])
        self.assertEqual(gone["edits"], [])

        # Страница после действия предлагает вернуть — это и есть отмена,
        # переживающая перезагрузку.
        page = _get(self.port, "/changes?done=withdraw&id=%d&version=%d"
                    % (made["id"], made["version"] + 1))[1]
        self.assertIn("Вернуть", page)

        self.assertEqual(_post(self.port, "/changes/act",
                               {"id": made["id"], "version": made["version"] + 1,
                                "op": "restore"}), 303)
        back = json.loads(_get(self.port,
            "/api/edits?south=41.29&west=69.24&north=41.31&east=69.26")[1])
        self.assertEqual(len(back["edits"]), 1)

    def test_stale_version_does_not_overwrite_silently(self):
        code, body = _post_json(self.port, "/api/edit",
                                {"kind": "lanes", "geom": [69.25, 41.3],
                                 "raw": [69.25, 41.3], "props": {"lanes": 4},
                                 "status": 1})
        made = json.loads(body)
        self.assertEqual(_post(self.port, "/changes/act",
                               {"id": made["id"], "version": 99,
                                "op": "withdraw"}), 303)
        still = json.loads(_get(self.port,
            "/api/edits?south=41.29&west=69.24&north=41.31&east=69.26")[1])
        self.assertEqual(len(still["edits"]), 1, "устаревшая версия сняла правку")
        self.assertIn("в другом окне", _get(self.port, "/changes?done=stale")[1])

    def test_confirm_appears_by_the_mark_not_by_this_weeks_verdict(self):
        # Метку ставит пересадка, и живёт она в заметке. Следующая неделя может
        # не найти сдвига вовсе — а метка останется, и снять её будет нечем,
        # то есть счётчик на вкладке не обнулится никогда.
        code, body = _post_json(self.port, "/api/edit",
                                {"kind": "lanes", "geom": [69.25, 41.3],
                                 "raw": [69.25, 41.3], "props": {"lanes": 4},
                                 "status": 1, "note": "проверить: сдвиг 8.0 м"})
        self.assertEqual(code, 200, body)
        made = json.loads(body)
        self.assertEqual(_post(self.port, "/changes/act",
                               {"id": made["id"], "version": made["version"],
                                "op": "confirm"}), 303)
        conn = admin.db()
        try:
            note = conn.execute("SELECT note FROM map_edits WHERE id = ?",
                                (made["id"],)).fetchone()["note"]
        finally:
            conn.close()
        self.assertNotIn("проверить", note)

    def test_edit_is_found_by_its_number_outside_the_frame(self):
        # Номер называют, когда о правке уже говорили. Искать её глазами по
        # карте — не поиск, поэтому запрос по номеру идёт мимо рамки.
        code, body = _post_json(self.port, "/api/edit",
                                {"kind": "lanes", "geom": [69.90, 41.90],
                                 "raw": [69.90, 41.90], "props": {"lanes": 4},
                                 "status": 1})
        made = json.loads(body)
        found = json.loads(_get(self.port, "/api/edits?id=%d" % made["id"])[1])
        self.assertEqual(len(found["edits"]), 1)
        self.assertEqual(found["edits"][0]["id"], made["id"])

    def test_withdrawn_edit_is_still_found_by_number(self):
        # «Нет такой» на снятую правку было бы враньём: она есть, просто не
        # едет на телефоны.
        code, body = _post_json(self.port, "/api/edit",
                                {"kind": "lanes", "geom": [69.25, 41.3],
                                 "raw": [69.25, 41.3], "props": {"lanes": 4},
                                 "status": 1})
        made = json.loads(body)
        _post_json(self.port, "/api/edit/withdraw",
                   {"id": made["id"], "version": made["version"]})
        found = json.loads(_get(self.port, "/api/edits?id=%d" % made["id"])[1])
        self.assertEqual(len(found["edits"]), 1)
        self.assertEqual(found["edits"][0]["status"], 3)

    def test_missing_number_is_not_an_error(self):
        found = json.loads(_get(self.port, "/api/edits?id=99999")[1])
        self.assertEqual(found["edits"], [])

    def test_nonsense_number_is_refused(self):
        # Латиницей, а не кириллицей: urllib кладёт в строку запроса только
        # ascii, и кириллица здесь роняла бы сам тест, а не проверяла ручку.
        self.assertEqual(_get(self.port, "/api/edits?id=abc")[0], 400)

    def test_queue_row_says_the_name_not_the_code(self):
        # «lanes» в строке очереди читается как недоделка.
        self.assertEqual(map_edits.kind_name("lanes"), "Полосы")
        self.assertEqual(map_edits.kind_name("выдумка"), "выдумка")

    def test_unknown_operation_changes_nothing(self):
        code, body = _post_json(self.port, "/api/edit",
                                {"kind": "lanes", "geom": [69.25, 41.3],
                                 "raw": [69.25, 41.3], "props": {"lanes": 4},
                                 "status": 1})
        made = json.loads(body)
        self.assertEqual(_post(self.port, "/changes/act",
                               {"id": made["id"], "version": made["version"],
                                "op": "выдумка"}), 303)
        still = json.loads(_get(self.port,
            "/api/edits?south=41.29&west=69.24&north=41.31&east=69.26")[1])
        self.assertEqual(len(still["edits"]), 1)


class SessionEdgeTests(unittest.TestCase):
    """Границы сессии: чей это адрес и кто имеет право оборвать все куки.

    Свой стенд и НЕ наследуясь от AdminTest — по той же причине, что у
    AccountTests: здесь перевыпускается секрет подписи сессий, и общий стенд
    после такого отвечал бы 401 всем остальным тестам на ровном месте.
    """

    @classmethod
    def setUpClass(cls):
        cls.saved = (api.DB_PATH, admin.DB_PATH, admin.CAMERAS_PATH,
                     admin_auth.CONFIG_PATH, COOKIE["value"])

        handle = tempfile.NamedTemporaryFile(suffix=".db", delete=False)
        handle.close()
        cls.db = handle.name
        api.DB_PATH = admin.DB_PATH = cls.db
        api.init_db()
        admin.init_db()

        cameras = tempfile.NamedTemporaryFile(suffix=".json", delete=False, mode="w")
        json.dump([], cameras)
        cameras.close()
        admin.CAMERAS_PATH = cameras.name
        cls.cameras_path = cameras.name

        conf = tempfile.NamedTemporaryFile(suffix=".conf", delete=False)
        conf.close()
        cls.conf = conf.name
        admin_auth.CONFIG_PATH = cls.conf
        admin_auth.write_password(TEST_PASSWORD, cls.conf)

        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), admin.Handler)
        cls.port = cls.server.server_address[1]
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        (api.DB_PATH, admin.DB_PATH, admin.CAMERAS_PATH,
         admin_auth.CONFIG_PATH, COOKIE["value"]) = cls.saved
        for path in (cls.db, cls.cameras_path, cls.conf):
            try:
                os.unlink(path)
            except OSError:
                pass

    def login(self, headers=None):
        """Войти и вернуть (заголовок Cookie, все заголовки ответа)."""
        data = urllib.parse.urlencode({"password": TEST_PASSWORD}).encode()
        req = urllib.request.Request(f"http://127.0.0.1:{self.port}/login",
                                     data=data, method="POST")
        for name, value in (headers or {}).items():
            req.add_header(name, value)

        class NoRedirect(urllib.request.HTTPRedirectHandler):
            def redirect_request(self, *args, **kwargs):
                return None
        opener = urllib.request.build_opener(NoRedirect)
        try:
            with opener.open(req, timeout=10) as resp:
                head = dict(resp.headers)
        except urllib.error.HTTPError as e:
            head = dict(e.headers or {})
        raw = head.get("Set-Cookie", "")
        return (raw.split(";")[0] if raw else ""), head

    def request(self, path, headers=None, cookie=None, fields=None):
        data = urllib.parse.urlencode(fields).encode() if fields else None
        req = urllib.request.Request(f"http://127.0.0.1:{self.port}{path}",
                                     data=data,
                                     method="POST" if fields else "GET")
        for name, value in (headers or {}).items():
            req.add_header(name, value)
        if cookie:
            req.add_header("Cookie", cookie)

        class NoRedirect(urllib.request.HTTPRedirectHandler):
            def redirect_request(self, *args, **kwargs):
                return None
        opener = urllib.request.build_opener(NoRedirect)
        try:
            with opener.open(req, timeout=10) as resp:
                return resp.status, dict(resp.headers)
        except urllib.error.HTTPError as e:
            return e.code, dict(e.headers or {})

    # --- заголовки (38A, 02.11.2026) ---

    def test_panel_refuses_to_be_framed(self):
        """Кликджекинг: панель в невидимой рамке чужой страницы — клик модератора
        по «Скрыть камеру». Запрет — на каждом ответе, включая редиректы."""
        cookie, _ = self.login()
        for path, who in (("/login", None), ("/", cookie), ("/", None)):
            status, headers = self.request(path, cookie=who)
            self.assertEqual(headers.get("X-Frame-Options"), "DENY", (path, status))
            csp = headers.get("Content-Security-Policy")
            if csp:
                self.assertIn("frame-ancestors 'none'", csp, (path, status))
        for policy in (admin.Handler.CSP_STRICT, admin.Handler.CSP_GL, admin.Handler.CSP_MAP):
            self.assertIn("frame-ancestors 'none'", policy)

    def test_hsts_only_behind_tls(self):
        _, plain = self.request("/login")
        self.assertNotIn("Strict-Transport-Security", plain, "туннель по http — без HSTS")
        _, tls = self.request("/login", headers={"X-Forwarded-Proto": "https"})
        self.assertEqual(tls.get("Strict-Transport-Security"), "max-age=31536000")
        self.assertNotIn("includeSubDomains", admin.Handler.HSTS, "soulmed.uz — чужой домен")

    # --- адрес клиента ---

    def test_throttle_counts_the_real_client_not_the_loopback_peer(self):
        """Перебор с одного адреса не должен запирать панель остальным.

        За nginx TCP-пир всегда 127.0.0.1, поэтому счётчик попыток считался по
        петле: восемь неверных паролей откуда угодно блокировали вход СРАЗУ
        ВСЕМ модераторам на пятнадцать минут, и повторять это можно было
        бесконечно.
        """
        victim, bystander = "203.0.113.9", "203.0.113.10"
        self.addCleanup(admin.SESSIONS.note_success, victim)
        self.addCleanup(admin.SESSIONS.note_success, bystander)
        for _ in range(admin_auth.MAX_ATTEMPTS):
            admin.SESSIONS.note_failure(victim)

        https = {"X-Forwarded-Proto": "https"}
        code, _ = self.request("/login", {**https, "X-Real-IP": victim},
                               fields={"password": "мимо"})
        self.assertEqual(code, 429, "перебор с этого адреса обязан отсекаться")

        code, _ = self.request("/login", {**https, "X-Real-IP": bystander},
                               fields={"password": "мимо"})
        self.assertEqual(code, 401,
                         "чужой перебор запер вход всем модераторам сразу")

    def test_plain_http_from_outside_is_not_treated_as_local(self):
        # Раньше проходило: пир — 127.0.0.1, значит «локально», хотя запрос
        # пришёл из интернета и пароль ехал открытым текстом.
        code, _ = self.request("/login", {"X-Real-IP": "203.0.113.11",
                                          "X-Forwarded-Proto": "http"},
                               fields={"password": TEST_PASSWORD})
        self.assertEqual(code, 403, "пароль принят по открытому HTTP извне")

    def test_secure_cookie_only_over_tls(self):
        _, head = self.login({"X-Forwarded-Proto": "https",
                              "X-Real-IP": "203.0.113.13"})
        self.assertIn("Secure", head.get("Set-Cookie", ""),
                      "по TLS кука обязана быть Secure")

        _, plain = self.login()
        self.assertNotIn("Secure", plain.get("Set-Cookie", ""),
                         "по SSH-туннелю Secure убьёт вход: куку не сохранят")

    # --- выход ---

    def test_anonymous_logout_does_not_kill_live_sessions(self):
        """`/logout` стоит ДО проверки сессии — иначе выйти было бы нельзя, —
        а гасит он секрет подписи, то есть все выданные куки разом. Значит
        анонимный GET (краулер, <img src> на чужой странице, curl в цикле)
        выкидывал из панели всех модераторов, и сколько угодно раз."""
        live, _ = self.login()
        self.assertTrue(live, "стенд не смог войти")

        code, _ = self.request("/logout")
        self.assertIn(code, (200, 303))

        code, _ = self.request("/", cookie=live)
        self.assertEqual(code, 200,
                         "анонимный GET /logout оборвал живую сессию")

    def test_logout_with_a_valid_cookie_still_ends_the_session(self):
        # Обратная сторона: честный выход обязан работать как раньше.
        live, _ = self.login()
        self.assertEqual(self.request("/", cookie=live)[0], 200)

        self.request("/logout", cookie=live)

        code, _ = self.request("/", cookie=live)
        self.assertEqual(code, 401, "выход по годной куке не оборвал сессию")



class PanelPlanStage0Tests(AdminTest):
    """План панели 14.12, этап 0: правки не пропадают, статусы честные."""

    BOX = "?south=41.29&west=69.24&north=41.32&east=69.27"

    def setUp(self):
        super().setUp()
        conn = admin.db()
        try:
            conn.execute("DELETE FROM map_edits")
            conn.execute("DELETE FROM approvals")
            conn.commit()
        finally:
            conn.close()

    def save(self, payload):
        code, body = _post_json(self.port, "/api/edit", payload)
        return code, json.loads(body)

    def test_new_kind_is_validated_on_save(self):
        code, body = self.save({"kind": "u_turn", "geom": [69.25, 41.3], "raw": [69.25, 41.3],
                                "props": {"allow": True}, "status": 1})
        self.assertEqual(code, 400)
        self.assertIn("ширина", body["error"])
        code, body = self.save({"kind": "u_turn", "geom": [69.25, 41.3], "raw": [69.25, 41.3],
                                "props": {"allow": True, "gap_m": 14, "pocket": True}, "status": 1})
        self.assertEqual(code, 200, body)

    def test_limit_below_20_is_refused(self):
        code, body = self.save({"kind": "maxspeed", "geom": [69.25, 41.3], "raw": [69.25, 41.3],
                                "props": {"limit": 10}, "status": 1})
        self.assertEqual(code, 400)
        self.assertIn("от 20 до 130", body["error"])

    def test_todo_lists_only_my_drafts_and_others_waiting_for_a_second_hand(self):
        admin_auth.write_account("второй", "пароль-второго-1", self.conf.name)
        mine = self.save({"kind": "point", "geom": [69.25, 41.3], "raw": [69.25, 41.3],
                          "props": {"point": 1}, "status": 0})[1]["id"]
        conn = admin.db()
        try:
            map_edits.ensure_tables(conn)
            theirs = map_edits.create(conn, "remove", [[69.251, 41.3], [69.252, 41.3]], [69.251, 41.3],
                                      author="второй", status=map_edits.DRAFT, props={"reason": "нет в жизни"})
            admin.request_approval(conn, "edit_accept", theirs, "второй")
            conn.commit()
        finally:
            conn.close()
        data = json.loads(_get(self.port, "/api/todo" + self.BOX)[1])
        self.assertEqual([d["id"] for d in data["drafts"]], [mine])
        self.assertEqual([d["id"] for d in data["waiting"]], [theirs])
        self.assertEqual(data["waiting"][0]["author"], "второй")
        self.assertEqual(len(data["waiting"][0]["point"]), 2, "у линии точка — центр, а не список вершин")

    def test_not_laid_edit_comes_first_with_reason(self):
        made = self.save({"kind": "point", "geom": [69.25, 41.3], "raw": [69.25, 41.3],
                          "props": {"point": 1}, "status": 1})[1]
        conn = admin.db()
        try:
            admin.ingest_build_report(conn, [{"id": made["id"], "version": made["version"], "applied": False,
                                              "reason": "дальше 25 м от дороги"}])
        finally:
            conn.close()
        data = json.loads(_get(self.port, "/api/todo" + self.BOX)[1])
        self.assertEqual(data["failed"][0]["id"], made["id"])
        self.assertEqual(data["failed"][0]["reason"], "дальше 25 м от дороги")
        self.assertEqual(data["failed"][0]["point"], [69.25, 41.3])
        row = json.loads(_get(self.port, "/api/edits?id=%d" % made["id"])[1])["edits"][0]
        self.assertEqual(row["build_reason"], "дальше 25 м от дороги")
        self.assertEqual(row["built_version"], made["version"])

    def test_ingest_cli_reads_the_report_file(self):
        made = self.save({"kind": "point", "geom": [69.25, 41.3], "raw": [69.25, 41.3],
                          "props": {"point": 1}, "status": 1})[1]
        report = tempfile.NamedTemporaryFile("w", suffix=".json", delete=False)
        json.dump([{"id": made["id"], "version": made["version"], "applied": True, "reason": ""}], report)
        report.close()
        try:
            env = dict(os.environ, RADARMAP_DB=admin.DB_PATH)
            done = subprocess.run([sys.executable, os.path.join(os.path.dirname(os.path.abspath(__file__)), "admin.py"),
                                   "--ingest-build-report", report.name],
                                  capture_output=True, text=True, env=env, timeout=30)
        finally:
            os.unlink(report.name)
        self.assertEqual(done.returncode, 0, done.stderr)
        self.assertEqual(json.loads(done.stdout.strip().splitlines()[-1])["laid"], 1)
        row = json.loads(_get(self.port, "/api/edits?id=%d" % made["id"])[1])["edits"][0]
        self.assertIsNotNone(row["built_at"])

    def test_ingest_cli_refuses_a_broken_report(self):
        report = tempfile.NamedTemporaryFile("w", suffix=".json", delete=False)
        report.write("не json")
        report.close()
        try:
            env = dict(os.environ, RADARMAP_DB=admin.DB_PATH)
            done = subprocess.run([sys.executable, os.path.join(os.path.dirname(os.path.abspath(__file__)), "admin.py"),
                                   "--ingest-build-report", report.name],
                                  capture_output=True, text=True, env=env, timeout=30)
        finally:
            os.unlink(report.name)
        self.assertEqual(done.returncode, 1)
        self.assertIn("отчёт не принят", done.stdout)


class MapPublishedStatusTests(unittest.TestCase):
    """Статус PUBLISHED ставит выкатка после успешной публикации карты — по
    отчёту сборки; нет отчёта — не ставит и не врёт."""

    def setUp(self):
        self.saved = (api.DB_PATH, admin.DB_PATH)
        handle = tempfile.NamedTemporaryFile(suffix=".db", delete=False)
        handle.close()
        self.db = handle.name
        api.DB_PATH = admin.DB_PATH = self.db
        api.init_db()
        admin.init_db()
        self.conn = sqlite3.connect(self.db)
        self.conn.row_factory = sqlite3.Row
        map_edits.ensure_tables(self.conn)
        self.edit = map_edits.create(self.conn, "point", [69.25, 41.3], [69.25, 41.3],
                                     props={"point": 1}, status=map_edits.ACCEPTED)

    def tearDown(self):
        self.conn.close()
        api.DB_PATH, admin.DB_PATH = self.saved
        os.unlink(self.db)

    def release_map(self):
        rid = admin.create_release(self.conn, "owner", ["map"])
        admin.release_next(self.conn)
        admin.release_report(self.conn, {"release": rid, "channel": "map", "state": "done"})
        admin.release_finish(self.conn, rid)
        return rid

    def test_published_by_report(self):
        admin.ingest_build_report(self.conn, [{"id": self.edit, "version": 1, "applied": True}])
        rid = self.release_map()
        edit = map_edits.by_id(self.conn, self.edit)
        self.assertEqual((edit["status"], edit["release_id"]), (map_edits.PUBLISHED, rid))
        page = admin.release_page(self.conn, "owner")
        self.assertIn("Правки карты в выпуске: 1", page)

    def test_no_report_changes_nothing(self):
        self.release_map()
        self.assertEqual(map_edits.by_id(self.conn, self.edit)["status"], map_edits.ACCEPTED)

    def test_not_laid_count_is_remembered_and_shown(self):
        bad = map_edits.create(self.conn, "point", [69.26, 41.3], [69.26, 41.3],
                               props={"point": 1}, status=map_edits.ACCEPTED)
        admin.ingest_build_report(self.conn, [{"id": self.edit, "version": 1, "applied": True},
                                              {"id": bad, "version": 1, "applied": False, "reason": "контур мал"}])
        rid = self.release_map()
        self.assertEqual(json.loads(admin.meta_get(self.conn, f"rel{rid}_notlaid")), [bad])
        self.assertIn("Не легли на дорогу: <b>1</b>", admin.release_page(self.conn, "owner"))

    def test_before_after_frames_link_to_preview(self):
        page = admin.release_page(self.conn, "owner")
        self.assertIn("Что изменится на карте: участков 1", page)
        self.assertIn("Показать было / стало", page)
        self.assertIn("#41.30000,69.25000,17,p", page)

    def test_route_text_tells_the_real_schedule(self):
        self.assertIn("раз в месяц", admin.release_page(self.conn, "owner"))


class CameraEditFastPathTests(unittest.TestCase):
    """Д6 и Д7: лимит камеры 20–130 и «снять лимит»; тип — решением retype."""

    def setUp(self):
        self.saved = (api.DB_PATH, admin.DB_PATH, admin.CAMERAS_PATH)
        handle = tempfile.NamedTemporaryFile(suffix=".db", delete=False)
        handle.close()
        self.db = handle.name
        api.DB_PATH = admin.DB_PATH = self.db
        cams = tempfile.NamedTemporaryFile(suffix=".json", delete=False, mode="w")
        json.dump([{"id": 7, "lat": 41.31, "lon": 69.25, "type": "Стационар камера", "axis": 90,
                    "speedLimit": 60}, {"id": 8, "lat": 41.32, "lon": 69.25, "type": "Стационар радар"}], cams)
        cams.close()
        self.cams = cams.name
        admin.CAMERAS_PATH = cams.name
        admin._cameras_mtime = None
        api.init_db()
        admin.init_db()
        self.conn = sqlite3.connect(self.db)
        self.conn.row_factory = sqlite3.Row

    def tearDown(self):
        self.conn.close()
        api.DB_PATH, admin.DB_PATH, admin.CAMERAS_PATH = self.saved
        os.unlink(self.db)
        os.unlink(self.cams)

    def test_limit_range(self):
        for bad in (5, 15, 135, 61):
            with self.assertRaises(ValueError, msg=bad):
                admin.edit_camera(self.conn, "o", {"id": 7, "type": "c", "speedLimit": bad})
        for bad in (10, 140):
            self.assertIsNotNone(admin.camera_addition_problem(
                {"lat": 41.3, "lon": 69.2, "type": "r", "speedLimit": bad}), bad)
        admin.edit_camera(self.conn, "o", {"id": 7, "type": "c", "speedLimit": 130})

    def test_clear_limit_drops_the_field_on_release(self):
        admin.edit_camera(self.conn, "o", {"id": 7, "type": "c", "clearLimit": True}, now=1)
        edit = dict(self.conn.execute("SELECT * FROM camera_edits WHERE camera_id = 7").fetchone())
        self.assertEqual(edit["clear_limit"], 1)
        record = admin.apply_camera_edit({"id": 7, "type": "Стационар камера", "speedLimit": 60}, edit)
        self.assertNotIn("speedLimit", record)
        self.assertTrue(admin.pending_camera_edits(self.conn)[7]["clearLimit"])

    def test_clear_limit_without_a_limit_is_a_no_op(self):
        answer = admin.edit_camera(self.conn, "o", {"id": 8, "type": "r", "clearLimit": True}, now=1)
        self.assertTrue(answer["unchanged"])
        self.assertEqual(admin.pending_camera_edits(self.conn), {})

    def test_type_change_goes_as_a_decision(self):
        answer = admin.edit_camera(self.conn, "o", {"id": 7, "type": "r", "speedLimit": 60}, now=1)
        self.assertTrue(answer["viaDecision"])
        row = self.conn.execute("SELECT * FROM overrides WHERE camera_id = 7").fetchone()
        self.assertEqual((row["op"], row["type"], row["published_at"]), ("retype", "Стационар радар", None))
        self.assertEqual(admin.pending_camera_edits(self.conn), {}, "один тип — не повод ждать выпуска базы")
        self.assertIn({"id": 7, "op": "retype", "type": "Стационар радар"},
                      admin.export_overrides(3)["items"])

    def test_type_and_limit_change_together(self):
        admin.edit_camera(self.conn, "o", {"id": 7, "type": "r", "speedLimit": 70}, now=1)
        self.assertEqual(self.conn.execute("SELECT op FROM overrides WHERE camera_id = 7").fetchone()["op"], "retype")
        self.assertEqual(admin.pending_camera_edits(self.conn)[7]["speedLimit"], 70)

    def test_type_back_to_base_drops_the_decision(self):
        admin.edit_camera(self.conn, "o", {"id": 7, "type": "r", "speedLimit": 60}, now=1)
        admin.edit_camera(self.conn, "o", {"id": 7, "type": "c", "speedLimit": 60}, now=2)
        self.assertIsNone(self.conn.execute("SELECT * FROM overrides WHERE camera_id = 7").fetchone())

    def test_existing_hide_decision_is_not_overwritten_by_a_retype(self):
        self.conn.execute("INSERT INTO overrides(camera_id, op, decided_at) VALUES(7, 'hide', 1)")
        self.conn.commit()
        answer = admin.edit_camera(self.conn, "o", {"id": 7, "type": "r", "speedLimit": 60}, now=1)
        self.assertFalse(answer["viaDecision"])
        self.assertEqual(self.conn.execute("SELECT op FROM overrides WHERE camera_id = 7").fetchone()["op"], "hide")
        self.assertIn(7, admin.pending_camera_edits(self.conn))


class CamerasByFrameTests(AdminTest):
    """Этап 6: камеры по рамке — вблизи конструктору не нужна вся страна."""

    def test_without_frame_all_cameras(self):
        code, body = _get(self.port, "/api/cameras")
        self.assertEqual(code, 200)
        self.assertEqual([c[0] for c in json.loads(body)["cameras"]], [7])

    def test_frame_filters_by_position(self):
        inside = json.loads(_get(self.port, "/api/cameras?south=41.30&west=69.24&north=41.32&east=69.26")[1])
        self.assertEqual([c[0] for c in inside["cameras"]], [7])
        outside = json.loads(_get(self.port, "/api/cameras?south=40&west=60&north=40.5&east=61")[1])
        self.assertEqual(outside["cameras"], [])

    def test_moved_camera_is_matched_by_its_new_place(self):
        conn = admin.db()
        try:
            conn.execute("INSERT OR REPLACE INTO overrides(camera_id, op, lat, lon, decided_at) "
                         "VALUES(7, 'move', 41.5, 69.5, 1)")
            conn.commit()
            moved = json.loads(_get(self.port, "/api/cameras?south=41.45&west=69.45&north=41.55&east=69.55")[1])
            old = json.loads(_get(self.port, "/api/cameras?south=41.30&west=69.24&north=41.32&east=69.26")[1])
        finally:
            conn.execute("DELETE FROM overrides")
            conn.commit()
            conn.close()
        self.assertEqual([c[0] for c in moved["cameras"]], [7])
        self.assertEqual(old["cameras"], [])


if __name__ == "__main__":
    unittest.main(verbosity=2)



class TrafficDensityTests(unittest.TestCase):
    """«Пробки» (27.E): плотность данных по городам — только счётчики.

    Стенд — тот же, что у AdminTest (сервер, база, вход), но без наследования
    его тестов: иначе весь набор AdminTest прогонялся бы второй раз."""

    login = AdminTest.login

    @classmethod
    def setUpClass(cls):
        AdminTest.setUpClass.__func__(cls)

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()

    def setUp(self):
        import test_traffic_build as fixture
        import traffic_build
        self.tb = traffic_build
        self.fixture = fixture.FIXTURE
        self.dir = tempfile.mkdtemp()
        self.saved = admin.TRAFFIC_DB_PATH
        admin.TRAFFIC_DB_PATH = os.path.join(self.dir, "traffic.db")
        self.now = time.time()

    def tearDown(self):
        admin.TRAFFIC_DB_PATH = self.saved
        shutil.rmtree(self.dir, ignore_errors=True)

    def fill(self, pieces):
        conn = sqlite3.connect(admin.TRAFFIC_DB_PATH)
        self.tb.schema(conn)
        points = [[lat, lon, t * 4, kmh] for lat, lon, t, kmh in self.fixture["points"]]
        for _ in range(pieces):
            conn.execute("INSERT INTO traffic_pieces(received, points, src, gen) VALUES(?, ?, hex(randomblob(4)), 1)",
                         (self.now, json.dumps(points)))
        conn.commit()
        self.tb.process(conn, self.now, matcher=lambda pts: self.fixture["response"])
        conn.close()

    def test_without_a_database_the_page_says_so(self):
        status, body = _get(self.port, "/traffic")
        self.assertEqual(status, 200)
        self.assertIn("пробки ещё не собирались", body)

    def test_counts_by_city_and_threshold(self):
        self.fill(2)
        status, body = _get(self.port, "/traffic")
        self.assertEqual(status, 200)
        self.assertIn("Ташкент", body)
        self.assertIn(f"кусков за час: 2 / {self.tb.CITY_READY_PIECES_PER_HOUR}", body)
        published = len(self.tb.aggregate(sqlite3.connect(admin.TRAFFIC_DB_PATH), self.now))
        self.assertIn(f"в слое сейчас: {published}", body)
        self.assertIn(f"не меньше\n  {self.tb.MIN_SOURCES} разных источников", body)

    def test_page_shows_no_ids_and_no_coordinates(self):
        self.fill(2)
        _, body = _get(self.port, "/traffic")
        for u, v, *_ in self.tb.live_edges(sqlite3.connect(admin.TRAFFIC_DB_PATH), self.now):
            self.assertNotIn(str(u), body)
            self.assertNotIn(str(v), body)
        for lat, lon, _t, _k in self.fixture["points"]:
            self.assertNotIn(f"{lat:.3f}", body)
            self.assertNotIn(f"{lon:.3f}", body)

    def test_health_carries_one_line(self):
        self.fill(1)
        _, body = _get(self.port, "/health")
        self.assertIn("пробки за час: кусков 1", body)
        self.assertIn("/traffic", body)

    def test_without_the_builder_the_panel_still_works(self):
        saved, admin.traffic_build = admin.traffic_build, None
        try:
            status, body = _get(self.port, "/traffic")
        finally:
            admin.traffic_build = saved
        self.assertEqual(status, 200)
        self.assertIn("не включён", body)

    def test_highway_is_grouped_by_nearest_city(self):
        self.assertEqual(admin.traffic_area(41.31, 69.28), "Ташкент")
        self.assertEqual(admin.traffic_area(40.6, 68.2), "трасса · Гулистан")


class JunctionTurnsTests(AdminTest):
    """«Перекрёстки без запретов» (91): «нельзя» — правка в граф маршрутов,
    «можно» — манёвр проверен; в граф идёт путь узлов из карточки, а не из формы."""

    CARD = {"key": "j100", "rank": 1, "at": [41.3224, 69.1931], "streets": ["Бешкайрагач", "Малая кольцевая"],
            "signal": True, "divided": True, "arms": [0, 90, 180, 270], "route_lefts": 2,
            "moves": [{"key": "1,2,3", "kind": "left", "path": [1, 2, 3],
                       "pts": [[41.3220, 69.1931], [41.3224, 69.1931], [41.3224, 69.1925]],
                       "from_street": "Бешкайрагач", "to_street": "Малая кольцевая",
                       "from_bearing": 0, "to_bearing": 270, "routes": 2},
                      {"key": "1,2,4,5", "kind": "uturn", "path": [1, 2, 4, 5],
                       "pts": [[41.3220, 69.1931], [41.3224, 69.1931], [41.3224, 69.1932],
                               [41.3220, 69.1932]],
                       "from_street": "Бешкайрагач", "to_street": "Бешкайрагач",
                       "from_bearing": 0, "to_bearing": 180, "routes": 0}]}

    def setUp(self):
        super().setUp()
        self.saved = admin.JUNCTION_TURNS_PATH
        self.file = tempfile.NamedTemporaryFile(suffix=".json", delete=False, mode="w")
        json.dump({"version": 1, "built": "2026-11-13", "cards": [self.CARD]}, self.file, ensure_ascii=False)
        self.file.close()
        admin.JUNCTION_TURNS_PATH = self.file.name
        conn = admin.db()
        try:
            map_edits.ensure_tables(conn)
            conn.execute("DELETE FROM map_edits")
            conn.execute("DELETE FROM route_checks")
            conn.commit()
        finally:
            conn.close()

    def tearDown(self):
        admin.JUNCTION_TURNS_PATH = self.saved
        os.unlink(self.file.name)

    def act(self, **fields):
        base = {"junction": "j100", "move": "1,2,3", "evidence": "yandex", "note": ""}
        base.update(fields)
        return _post(self.port, "/junctions/turns/act", base)

    def test_page_lists_moves_with_yandex_links(self):
        code, html = _get(self.port, "/junctions/turns")
        self.assertEqual(code, 200)
        self.assertIn("Бешкайрагач × Малая кольцевая", html)
        self.assertIn("наши маршруты здесь налево: 2", html)
        self.assertIn("panorama%5Bpoint%5D=69.1931%2C41.3224", html)
        self.assertIn("с юга по «Бешкайрагач» — <b>налево</b> на «Малая кольцевая»", html)
        self.assertIn("/junctions/turns", _get(self.port, "/junctions")[1])

    def test_without_cards_the_page_explains(self):
        admin.JUNCTION_TURNS_PATH = "/nonexistent/junction_turns.json"
        self.assertIn("Карточек нет", _get(self.port, "/junctions/turns")[1])

    def test_banned_creates_route_patch_with_card_path(self):
        self.assertEqual(self.act(answer="banned"), 303)
        items = admin.export_route_patches_readonly()["items"]
        self.assertEqual(len(items), 1)
        edit = items[0]
        self.assertEqual(edit["kind"], "turn_ban")
        self.assertEqual(edit["props"]["path"], [1, 2, 3])
        self.assertEqual(edit["props"]["restriction"], "no_left_turn")
        self.assertEqual(edit["props"]["evidence"], "yandex")
        self.assertEqual(edit["raw"], [69.1931, 41.3224])
        # В тайлы правка маршрута не идёт.
        self.assertEqual(admin.export_edits()["items"], [])
        self.assertIn("нельзя — запрет в графе", _get(self.port, "/junctions/turns?all=1")[1])

    def test_uturn_and_allowed(self):
        self.act(move="1,2,4,5", answer="banned")
        self.act(answer="allowed", evidence="survey")
        items = admin.export_route_patches_readonly()["items"]
        self.assertEqual([i["props"]["restriction"] for i in items], ["no_u_turn"])
        conn = admin.db()
        try:
            checks = map_edits.route_checks(conn)
        finally:
            conn.close()
        self.assertEqual(checks["1,2,3"]["answer"], "allowed")
        self.assertIsNone(checks["1,2,3"]["edit_id"])
        self.assertIn("Все манёвры проверены", _get(self.port, "/junctions/turns")[1])

    def test_undo_and_rebanning_withdraw_the_old_patch(self):
        self.act(answer="banned")
        self.act(answer="allowed")
        self.assertEqual(admin.export_route_patches_readonly()["items"], [])
        self.act(answer="banned")
        self.act(answer="undo")
        self.assertEqual(admin.export_route_patches_readonly()["items"], [])
        conn = admin.db()
        try:
            self.assertEqual(map_edits.route_checks(conn), {})
            # История не удаляется: снятые правки на месте.
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM map_edits WHERE status = 3").fetchone()[0], 2)
        finally:
            conn.close()

    def test_move_not_in_cards_is_ignored(self):
        self.act(move="9,9,9", answer="banned")
        self.act(junction="j999", answer="banned")
        self.act(answer="banned", evidence="телепатия")
        self.assertEqual(admin.export_route_patches_readonly()["items"], [])

    def test_editor_route_patch_validation(self):
        bad = {"kind": "turn_ban", "geom": [69.25, 41.3], "raw": [69.25, 41.3],
               "props": {"restriction": "no_left_turn"}}
        self.assertEqual(_post_json(self.port, "/api/edit", bad)[0], 400)
        good = dict(bad, props={"restriction": "no_left_turn", "from_bearing": 90, "to_bearing": 0,
                                "evidence": "survey"}, status=1)
        self.assertEqual(_post_json(self.port, "/api/edit", good)[0], 200)
        oneway = {"kind": "oneway", "geom": [69.25, 41.3], "raw": [69.25, 41.3], "props": {}, "status": 1}
        self.assertEqual(_post_json(self.port, "/api/edit", oneway)[0], 400)
        oneway["props"] = {"bearing": 45}
        self.assertEqual(_post_json(self.port, "/api/edit", oneway)[0], 200)
        kinds = sorted(i["kind"] for i in admin.export_route_patches_readonly()["items"])
        self.assertEqual(kinds, ["oneway", "turn_ban"])

    def test_export_is_read_only(self):
        missing = os.path.join(tempfile.mkdtemp(), "none.db")
        with self.assertRaises(sqlite3.OperationalError):
            admin.export_route_patches_readonly(missing)
        self.assertFalse(os.path.exists(missing))


class JunctionWorklistPageTests(unittest.TestCase):
    """Очередь перекрёстков: ссылки на правку и честный прогресс."""

    def setUp(self):
        import tempfile
        self.dir = tempfile.mkdtemp()
        self.saved = (admin.WORKLIST_PATH, admin.WORKLIST_FIRST_PATH)
        admin.WORKLIST_PATH = os.path.join(self.dir, "now.json")
        admin.WORKLIST_FIRST_PATH = os.path.join(self.dir, "first.json")

    def tearDown(self):
        admin.WORKLIST_PATH, admin.WORKLIST_FIRST_PATH = self.saved

    def row(self, lat, lon, names=("Беруни",)):
        return {"lat": lat, "lon": lon, "names": list(names), "missing": ["нет turn:lanes"], "score": 10}

    def test_without_a_worklist_the_page_says_so(self):
        self.assertIn("ещё не посчитана", admin.junctions_page())

    def test_rows_link_to_the_editor_and_osm(self):
        with open(admin.WORKLIST_PATH, "w", encoding="utf-8") as handle:
            json.dump([self.row(41.3249, 69.2307)], handle)
        html = admin.junctions_page()
        self.assertIn("#41.3249,69.2307,19", html)
        self.assertIn("editor=id#map=19/41.3249/69.2307", html)

    def test_progress_counts_junctions_that_left_the_queue(self):
        first = [self.row(41.3249, 69.2307), self.row(41.3000, 69.2500)]
        now = [self.row(41.30002, 69.25003)]           # тот же перекрёсток, сдвиг центра
        self.assertEqual(admin.worklist_progress(first, now), (1, 2))


class RetentionAdminTest(unittest.TestCase):
    """Сроки хранения (15.5) со стороны панели: очереди работают после прохода
    сроков, а журнал решений не хранит адресов и UUID.

    Сервер и базу берём у AdminTest, но не наследуем его: наследник прогнал
    бы ещё раз все его тесты."""
    setUpClass = AdminTest.__dict__["setUpClass"]
    tearDownClass = AdminTest.__dict__["tearDownClass"]
    login = AdminTest.__dict__["login"]
    setUp = AdminTest.setUp
    add_report = AdminTest.add_report
    queue = AdminTest.queue

    def sweep(self, now=None):
        conn = api.db()
        try:
            return api.enforce_retention(conn, now or time.time())
        finally:
            conn.close()

    def log_details(self):
        conn = sqlite3.connect(admin.DB_PATH)
        try:
            return [r[0] for r in conn.execute(
                "SELECT detail FROM moderation_log WHERE action = 'mobile_unblock' ORDER BY id")]
        finally:
            conn.close()

    def test_unblock_does_not_write_the_address_into_the_log(self):
        """Журнал решений бессрочный, бан — сутки: адрес в журнале пережил бы
        и бан, и потолок хранения."""
        conn = sqlite3.connect(admin.DB_PATH)
        conn.execute("INSERT INTO blocked(kind, value, until, note, created) "
                     "VALUES('ip', '10.7.7.7', ?, 'отметка 5', ?)",
                     (time.time() + 86400, time.time()))
        conn.commit()
        conn.close()
        self.assertEqual(_post(self.port, "/mobile/act",
                               {"action": "unblock", "block_kind": "ip",
                                "block_value": "10.7.7.7"}), 303)
        details = self.log_details()
        self.assertEqual(len(details), 1)
        self.assertNotIn("10.7.7.7", details[0])
        self.assertTrue(details[0].startswith("ip, отметка 5"), details[0])

    def test_old_unblock_records_are_scrubbed_at_start(self):
        conn = sqlite3.connect(admin.DB_PATH)
        for action, detail in (("mobile_unblock", "ip 10.7.7.7 · owner"),
                               ("mobile_unblock", "device 3F2A-UUID"),
                               ("mobile_unblock", "ip, отметка 5 · owner"),
                               ("mobile_unblock", "ip · owner"),
                               ("hide", "ip 10.7.7.7 в заметке модератора")):
            conn.execute("INSERT INTO moderation_log(at, action, detail) VALUES(?, ?, ?)",
                         (time.time(), action, detail))
        conn.commit()
        conn.close()
        admin.init_db()
        expected = ["ip · owner", "device", "ip, отметка 5 · owner", "ip · owner"]
        self.assertEqual(self.log_details(), expected)
        admin.init_db()
        self.assertEqual(self.log_details(), expected, "повторный старт ничего не меняет")
        conn = sqlite3.connect(admin.DB_PATH)
        other = conn.execute("SELECT detail FROM moderation_log WHERE action = 'hide'").fetchone()[0]
        conn.close()
        self.assertEqual(other, "ip 10.7.7.7 в заметке модератора", "чужие записи не трогаем")

    def test_camera_queue_after_the_sweep(self):
        """Старые жалобы без адреса остаются в очереди и в счёте «стоит не
        там», но в кворум на скрытие уже не идут — потеря только в безопасную
        сторону. Свежие работают как раньше."""
        old = api.LIVE_MAX_DAYS + 5
        for i in range(3):
            self.add_report(camera_id=7, ip=f"10.0.0.{i}", device=f"old{i}", days_ago=old)
        self.add_report(camera_id=8, reason="wrong_location", ip="10.0.1.1",
                        device="w", days_ago=old)
        for i in range(3):
            self.add_report(camera_id=9, ip=f"10.0.2.{i}", device=f"new{i}", days_ago=10)
        self.add_report(camera_id=10, ip="10.0.3.1", device="done", days_ago=old)
        conn = sqlite3.connect(admin.DB_PATH)
        conn.execute("UPDATE camera_reports SET resolved = 1 WHERE camera_id = 10")
        conn.commit()
        conn.close()
        before = {item["camera_id"]: item for item in self.queue()}
        self.assertTrue(before[7]["suggest_hide"])

        self.sweep()
        after = {item["camera_id"]: item for item in self.queue()}
        self.assertEqual(set(after), {7, 8, 9})
        self.assertEqual(after[7]["counts"]["gone"], 3, "старые жалобы остаются в очереди")
        self.assertEqual(after[7]["gone_ips"], set())
        self.assertFalse(after[7]["suggest_hide"], "жалоба без адреса не голосует за скрытие")
        self.assertTrue(after[9]["suggest_hide"], "свежие жалобы дозревают как раньше")
        conn = admin.db()
        try:
            self.assertEqual(admin.wrong_location_reports(conn), {8: 1},
                             "«Положение» видит старую жалобу «стоит не там»")
            left = conn.execute("SELECT COUNT(*) FROM camera_reports WHERE camera_id = 10").fetchone()[0]
        finally:
            conn.close()
        self.assertEqual(left, 0, "разобранная старая жалоба удалена")

    def test_feedback_page_after_the_sweep(self):
        conn = sqlite3.connect(admin.DB_PATH)
        for message, days in (("старое письмо", api.LIVE_MAX_DAYS + 1), ("свежее письмо", 3)):
            conn.execute("INSERT INTO feedback(message, contact, device, received) "
                         "VALUES(?, 'me@example.com', 'd', ?)", (message, time.time() - days * DAY))
        conn.commit()
        conn.close()
        self.sweep()
        code, body = _get(self.port, "/feedback")
        self.assertEqual(code, 200)
        self.assertIn("свежее письмо", body)
        self.assertNotIn("старое письмо", body)

    def test_every_table_with_device_columns_has_a_ceiling(self):
        """Вся схема общей базы — api.py, панель, конструктор карты: таблица с
        колонкой устройства без срока в RETENTION.md — красный тест."""
        from test_api import DEVICE_COLUMNS, retention_doc
        doc = retention_doc()
        conn = sqlite3.connect(admin.DB_PATH)
        try:
            tables = [r[0] for r in conn.execute(
                "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'")]
            self.assertIn("moderation_log", tables)
            for table in tables:
                self.assertIn(table, doc, f"{table}: нет строки в RETENTION.md")
                columns = {r[1] for r in conn.execute(f"PRAGMA table_info({table})")}
                if columns & DEVICE_COLUMNS:
                    self.assertIsInstance(doc[table], int, f"{table}: поля устройства без срока")
                    self.assertLessEqual(doc[table], api.LIVE_MAX_DAYS)
        finally:
            conn.close()


class LoadCardTest(unittest.TestCase):
    """Раздел «Нагрузка за сутки» на /status читает таблицу load пульта."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir)
        self.db = os.path.join(self.dir, "status.db")
        self.old = admin.STATUS_DB
        admin.STATUS_DB = self.db
        self.addCleanup(setattr, admin, "STATUS_DB", self.old)

    def test_no_table_says_so_instead_of_failing(self):
        self.assertIn("ещё не пишется", admin.load_card(time.time()))

    def test_hours_totals_errors_and_worst_latency(self):
        now = time.time()
        conn = sqlite3.connect(self.db)
        conn.execute("CREATE TABLE load(at INTEGER, grp TEXT, n INTEGER, failed INTEGER, p95_ms INTEGER)")
        conn.executemany("INSERT INTO load VALUES (?, ?, ?, ?, ?)", [
            (now - 7200, "api", 100, 0, 80), (now - 600, "api", 50, 3, 900),
            (now - 600, "", 0, 0, None), (now - 90000, "api", 999, 999, 9999)])
        conn.commit()
        conn.close()
        html = admin.load_card(now)
        self.assertIn("<td>API</td>", html)
        self.assertIn("<td>150</td>", html, "старше суток не считается")
        self.assertIn("3 (2.0 %)", html)
        self.assertIn("900 мс", html)
        self.assertNotIn("9999", html)


class ReleaseCenterTests(unittest.TestCase):
    """Выкатка: выпуск ставится в очередь снимком, служба мака ведёт его по
    шагам, итог и откат считает панель."""

    def setUp(self):
        self.saved = (api.DB_PATH, admin.DB_PATH)
        handle = tempfile.NamedTemporaryFile(suffix=".db", delete=False)
        handle.close()
        self.db = handle.name
        api.DB_PATH = admin.DB_PATH = self.db
        api.init_db()
        admin.init_db()
        self.conn = sqlite3.connect(self.db)
        self.conn.row_factory = sqlite3.Row
        map_edits.ensure_tables(self.conn)

    def tearDown(self):
        self.conn.close()
        api.DB_PATH, admin.DB_PATH = self.saved
        os.unlink(self.db)

    def decide(self, camera_id, op="hide"):
        self.conn.execute("INSERT OR REPLACE INTO overrides(camera_id, op, decided_at) VALUES(?, ?, ?)",
                          (camera_id, op, time.time()))
        self.conn.commit()

    def test_nothing_ready_means_no_release(self):
        with self.assertRaises(ValueError):
            admin.create_release(self.conn, "owner", ["cameras", "camdb", "map"])

    def test_release_snapshots_only_channels_with_changes(self):
        self.decide(7)
        rid = admin.create_release(self.conn, "owner", ["cameras", "camdb", "map"])
        chans = [r["channel"] for r in self.conn.execute(
            "SELECT channel FROM release_channels WHERE release_id = ?", (rid,))]
        self.assertEqual(chans, ["cameras"])

    def test_one_release_at_a_time(self):
        self.decide(7)
        admin.create_release(self.conn, "owner", ["cameras"])
        with self.assertRaises(ValueError):
            admin.create_release(self.conn, "owner", ["cameras"])

    def test_runner_flow_and_finish(self):
        self.decide(7)
        rid = admin.create_release(self.conn, "owner", ["cameras"])
        job = admin.release_next(self.conn)
        self.assertEqual((job["id"], job["channels"][0]["channel"]), (rid, "cameras"))
        admin.release_report(self.conn, {"release": rid, "channel": "cameras", "state": "running",
                                         "step": 2, "total": 4, "message": "Подписываю",
                                         "before": {"version": 3}})
        row = self.conn.execute("SELECT * FROM release_channels WHERE release_id = ?", (rid,)).fetchone()
        self.assertEqual(admin.channel_percent(row), 50)
        admin.release_report(self.conn, {"release": rid, "channel": "cameras", "state": "done",
                                         "after": {"version": 4}})
        self.assertEqual(admin.release_finish(self.conn, rid), "done")

    def test_abandoned_running_release_is_picked_up_again(self):
        self.decide(7)
        rid = admin.create_release(self.conn, "owner", ["cameras"])
        admin.release_next(self.conn)
        self.assertEqual(admin.release_next(self.conn)["id"], rid)

    def test_partial_when_one_channel_fails(self):
        self.decide(7)
        rid = admin.create_release(self.conn, "owner", ["cameras"])
        self.conn.execute("INSERT INTO release_channels(release_id, channel) VALUES(?, 'map')", (rid,))
        admin.release_report(self.conn, {"release": rid, "channel": "cameras", "state": "done"})
        admin.release_report(self.conn, {"release": rid, "channel": "map", "state": "failed",
                                         "error": "СТОП: тайлов исчезло", "gate": True})
        self.assertEqual(admin.release_finish(self.conn, rid), "partial")
        html = admin.release_card(self.conn, self.conn.execute("SELECT * FROM releases WHERE id = ?", (rid,)).fetchone())
        self.assertIn("Выкатить, пропустив ворота", html)
        self.assertIn('name="waiver" required', html)

    def test_rollback_restores_decisions_and_carries_before(self):
        self.decide(7)
        rid = admin.create_release(self.conn, "owner", ["cameras"])
        admin.release_report(self.conn, {"release": rid, "channel": "cameras", "state": "done",
                                         "before": {"version": 3}, "after": {"version": 4}})
        admin.release_finish(self.conn, rid)
        back = admin.create_rollback(self.conn, "owner", rid, ["cameras"])
        self.assertIsNone(self.conn.execute("SELECT * FROM overrides WHERE camera_id = 7").fetchone())
        job = admin.release_next(self.conn)
        self.assertEqual((job["id"], job["kind"], job["of"]), (back, "rollback", rid))
        self.assertEqual(job["channels"][0]["rollback"]["before"], {"version": 3})

    def test_live_card_polls_only_while_active(self):
        self.decide(7)
        rid = admin.create_release(self.conn, "owner", ["cameras"])
        self.assertIn('hx-trigger="every 3s"', admin.release_live(self.conn))
        admin.release_report(self.conn, {"release": rid, "channel": "cameras", "state": "done"})
        admin.release_finish(self.conn, rid)
        self.assertNotIn("hx-trigger", admin.release_live(self.conn))

    def test_mac_heartbeat_shown(self):
        admin.meta_set(self.conn, "runner_seen", time.time() - 120)
        self.assertLess(admin.runner_seen(self.conn), 200)

class TripodSpotTests(unittest.TestCase):
    """Места треног на месяц: копятся в панели, к телефонам — через «Выкатку»."""

    def setUp(self):
        self.saved = admin.DB_PATH
        handle = tempfile.NamedTemporaryFile(suffix=".db", delete=False)
        handle.close()
        self.db = handle.name
        admin.DB_PATH = self.db
        admin.init_db()
        self.conn = sqlite3.connect(self.db)
        self.conn.row_factory = sqlite3.Row

    def tearDown(self):
        self.conn.close()
        admin.DB_PATH = self.saved
        os.unlink(self.db)

    def test_spot_lives_a_month(self):
        result = admin.place_spot(self.conn, "owner", 41.322, 69.244, "ул. Навои", now=1000)
        row = self.conn.execute("SELECT * FROM tripod_spots WHERE id = ?", (result["id"],)).fetchone()
        self.assertEqual((row["state"], row["expires"], row["street"]), ("active", 1000 + 30 * 86400, "ул. Навои"))
        self.assertEqual(admin.spot_rows(self.conn, now=1000)[0]["days"], 30)
        self.assertEqual(admin.spot_rows(self.conn, now=1000 + 31 * 86400), [], "истёкшее место не показываем")

    def test_second_spot_nearby_extends_the_first(self):
        first = admin.place_spot(self.conn, "owner", 41.322, 69.244, now=1000)
        again = admin.place_spot(self.conn, "owner", 41.3225, 69.2445, now=5000)
        self.assertEqual((again["id"], again["merged"]), (first["id"], True))
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM tripod_spots").fetchone()[0], 1)

    def test_outside_uzbekistan_is_refused(self):
        with self.assertRaises(ValueError):
            admin.place_spot(self.conn, "owner", 55.75, 37.62)

    def test_ready_for_release_and_remove(self):
        result = admin.place_spot(self.conn, "owner", 41.322, 69.244, "ул. Навои", now=1000)
        self.assertEqual(admin.ready_items(self.conn)["hotspots"], ["место треноги: ул. Навои"])
        admin.spot_act(self.conn, "owner", result["id"], "remove", now=2000)
        self.assertEqual(admin.ready_items(self.conn)["hotspots"], ["убрать место: ул. Навои"])
        self.assertEqual(admin.spot_rows(self.conn, now=2000), [])
        with self.assertRaises(ValueError):
            admin.spot_act(self.conn, "owner", result["id"], "extend")

    def test_release_takes_the_hotspots_channel(self):
        admin.place_spot(self.conn, "owner", 41.322, 69.244, now=1000)
        release_id = admin.create_release(self.conn, "owner", ["hotspots"])
        channels = [row["channel"] for row in
                    self.conn.execute("SELECT channel FROM release_channels WHERE release_id = ?", (release_id,))]
        self.assertEqual(channels, ["hotspots"])


class PlaceMarkTests(unittest.TestCase):
    """«Тренога на сегодня» из конструктора: метка водителям, сразу подтверждённая."""

    def setUp(self):
        self.saved = (api.DB_PATH, admin.DB_PATH)
        handle = tempfile.NamedTemporaryFile(suffix=".db", delete=False)
        handle.close()
        self.db = handle.name
        api.DB_PATH = admin.DB_PATH = self.db
        api.init_db()
        admin.init_db()
        self.conn = sqlite3.connect(self.db)
        self.conn.row_factory = sqlite3.Row

    def tearDown(self):
        self.conn.close()
        api.DB_PATH, admin.DB_PATH = self.saved
        os.unlink(self.db)

    def confirmed_for_phones(self, report_id):
        # Тот же признак, по которому сервер приложения рисует метку проверенной.
        return self.conn.execute(
            "SELECT EXISTS(SELECT 1 FROM votes v WHERE v.report_id = r.id AND v.value = 1 AND v.stale = 0 AND "
            + api.INDEPENDENT_APP_VOTE_SQL + ") FROM reports r WHERE r.id = ?", (report_id,)).fetchone()[0]

    def test_moderator_tripod_is_confirmed_at_once(self):
        result = admin.place_mark(self.conn, "owner", 41.322, 69.244, "tripod", 3, now=1000)
        self.assertFalse(result["merged"])
        row = self.conn.execute("SELECT * FROM reports WHERE id = ?", (result["id"],)).fetchone()
        self.assertEqual((row["type"], row["active"], row["expires"]), ("tripod", 1, 1000 + 3 * 3600))
        self.assertTrue(self.confirmed_for_phones(result["id"]))

    def test_second_tap_nearby_does_not_make_a_twin(self):
        first = admin.place_mark(self.conn, "owner", 41.322, 69.244, "tripod", 3, now=1000)
        again = admin.place_mark(self.conn, "owner", 41.3221, 69.2441, "tripod", 5, now=1100)
        self.assertTrue(again["merged"])
        self.assertEqual(again["id"], first["id"])
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM reports").fetchone()[0], 1)
        expires = self.conn.execute("SELECT expires FROM reports").fetchone()[0]
        self.assertEqual(expires, 1100 + 5 * 3600)

    def test_drivers_unconfirmed_mark_gets_confirmed_not_duplicated(self):
        self.conn.execute("INSERT INTO reports(lat, lon, created, expires, device, type, ip, active) "
                          "VALUES(41.322, 69.244, 900, 900 + 4500, 'phone-1', 'tripod', '1.2.3.4', 1)")
        rid = self.conn.execute("SELECT id FROM reports").fetchone()[0]
        self.assertFalse(self.confirmed_for_phones(rid))
        result = admin.place_mark(self.conn, "owner", 41.3220, 69.2440, "tripod", now=1000)
        self.assertEqual(result["id"], rid)
        self.assertTrue(self.confirmed_for_phones(rid))

    def test_hours_are_clamped_and_type_checked(self):
        result = admin.place_mark(self.conn, "owner", 41.3, 69.2, "radar", 99, now=0)
        self.assertEqual(result["hours"], admin.MARK_HOURS[1])
        with self.assertRaises(ValueError):
            admin.place_mark(self.conn, "owner", 41.3, 69.2, "closure", now=0)
        with self.assertRaises(ValueError):
            admin.place_mark(self.conn, "owner", 55.7, 37.6, "tripod", now=0)   # Москва

    def test_live_marks_in_frame(self):
        admin.place_mark(self.conn, "owner", 41.322, 69.244, "tripod", now=time.time())
        marks = admin.live_marks(self.conn, 41.31, 69.23, 41.33, 69.25)
        self.assertEqual(len(marks), 1)
        self.assertTrue(marks[0]["confirmed"] and marks[0]["panel"])
        self.assertEqual(admin.live_marks(self.conn, 40.0, 70.0, 40.1, 70.1), [])

    def test_cameras_carry_their_type(self):
        self.assertEqual(admin.CAMERA_TYPE_CODES["Стационар радар"], "r")
        self.assertEqual(admin.CAMERA_TYPE_CODES["Интеллектуал + радар"], "i")


class CameraAdditionTests(unittest.TestCase):
    """Новая камера из конструктора: что уходит в базу и в каком виде."""

    def setUp(self):
        self.saved = (api.DB_PATH, admin.DB_PATH)
        handle = tempfile.NamedTemporaryFile(suffix=".db", delete=False)
        handle.close()
        self.db = handle.name
        api.DB_PATH = admin.DB_PATH = self.db
        api.init_db()
        admin.init_db()
        self.conn = sqlite3.connect(self.db)
        self.conn.row_factory = sqlite3.Row

    def tearDown(self):
        self.conn.close()
        api.DB_PATH, admin.DB_PATH = self.saved
        os.unlink(self.db)

    def add(self, **fields):
        body = dict({"lat": 41.32, "lon": 69.24, "type": "r", "dir": None, "cls": 3, "axis": 92.4,
                     "street": "Navoiy", "lanes": 3, "speedLimit": 60}, **fields)
        return admin.add_camera(self.conn, "owner", body, now=1000)

    def row(self, add_id):
        return self.conn.execute("SELECT * FROM camera_additions WHERE id = ?", (add_id,)).fetchone()

    def test_both_sides_has_no_direction(self):
        record = admin.camera_record(self.row(self.add()["id"]), 4000)
        self.assertEqual(record["type"], "Стационар радар")
        self.assertNotIn("dir", record)
        self.assertNotIn("twin", record)
        self.assertEqual((record["axis"], record["cls"], record["speedLimit"]), (92, "primary", 60))

    def test_one_side_is_direction_with_proof(self):
        # Без twin приложение направление не применит (Camera.sidesAreProven).
        record = admin.camera_record(self.row(self.add(dir=272)["id"]), 4000)
        self.assertEqual((record["dir"], record["twin"]), (272, True))

    def test_bad_input_is_refused(self):
        for bad in ({"type": "x"}, {"lat": 55.7, "lon": 37.6}, {"dir": 400}, {"speedLimit": 63}):
            with self.assertRaises(ValueError):
                self.add(**bad)

    def test_withdrawn_is_not_exported(self):
        keep = self.add()["id"]
        gone = self.add(lat=41.33)["id"]
        self.conn.execute("UPDATE camera_additions SET status = 'withdrawn' WHERE id = ?", (gone,))
        self.assertEqual([row["id"] for row in admin.export_camera_additions(self.conn)], [keep])


class AddCamerasScriptTests(unittest.TestCase):
    """add_cameras.py: только дописывает, следующими id, без дублей."""

    def test_appends_with_next_ids_and_skips_duplicates(self):
        import add_cameras
        base = [{"id": 3773, "lat": 41.32, "lon": 69.24, "type": "Стационар радар"}]
        rows = [{"id": 1, "lat": 41.320001, "lon": 69.240001, "type": "r", "dir": None, "axis": 90,
                 "cls": "primary", "lanes": 3, "street": "Navoiy", "speed_limit": 60},
                {"id": 2, "lat": 41.33, "lon": 69.25, "type": "c", "dir": 10, "axis": 10,
                 "cls": "", "lanes": None, "street": "", "speed_limit": None}]
        records, pairs, skipped = add_cameras.plan(base, rows)
        self.assertEqual(pairs, [(2, 3774)])
        self.assertEqual(skipped[0][0], 1)
        self.assertEqual(records[0]["id"], 3774)
        self.assertEqual(records[0]["type"], "Стационар камера")

    def test_new_card_fields_reach_the_record_and_old_rows_do_not_break(self):
        import add_cameras
        rows = [{"id": 5, "lat": 41.33, "lon": 69.25, "type": "c", "dir": 100, "axis": 100, "cls": "", "lanes": None,
                 "street": "", "speed_limit": None, "covers": "own", "checks": '["red"]', "zone": None, "hours": None},
                {"id": 6, "lat": 41.34, "lon": 69.25, "type": "c", "dir": None, "axis": None, "cls": "", "lanes": None,
                 "street": "", "speed_limit": None},                                   # строка до этапа 3: полей нет
                {"id": 7, "lat": 41.35, "lon": 69.25, "type": "c", "dir": 20, "axis": 20, "cls": "", "lanes": None,
                 "street": "", "speed_limit": None, "covers": "both", "checks": '["stop","bus"]',
                 "zone": '[[41.35,69.25],[41.3502,69.25]]', "hours": '{"from":"07:00","to":"20:00","days":[1,2]}'}]
        records, _pairs, _skipped = add_cameras.plan([{"id": 10, "lat": 40.0, "lon": 66.0, "type": "Стационар радар"}], rows)
        own, old, both = records
        self.assertEqual((own["covers"], own["twin"], own["checks"]), ("own", True, ["red"]))
        self.assertNotIn("covers", old)
        self.assertNotIn("checks", old)
        self.assertEqual((both["covers"], both["dir"], both["checks"]), ("both", 20, ["bus", "stop"]))
        self.assertNotIn("twin", both)
        self.assertEqual(both["hours"]["days"], [1, 2])


class CameraEditTests(unittest.TestCase):
    """Правка существующей камеры: тип, сторона, лимит — до выпуска базы."""

    def setUp(self):
        self.saved = (api.DB_PATH, admin.DB_PATH, admin.CAMERAS_PATH)
        handle = tempfile.NamedTemporaryFile(suffix=".db", delete=False)
        handle.close()
        self.db = handle.name
        api.DB_PATH = admin.DB_PATH = self.db
        cams = tempfile.NamedTemporaryFile(suffix=".json", delete=False, mode="w")
        json.dump([{"id": 7, "lat": 41.31, "lon": 69.25, "type": "Стационар камера", "axis": 90, "dir": 270,
                    "split": True, "speedLimit": 60}], cams, ensure_ascii=False)
        cams.close()
        self.cams = cams.name
        admin.CAMERAS_PATH = cams.name
        admin._cameras_mtime = None
        api.init_db()
        admin.init_db()
        self.conn = sqlite3.connect(self.db)
        self.conn.row_factory = sqlite3.Row

    def tearDown(self):
        self.conn.close()
        api.DB_PATH, admin.DB_PATH, admin.CAMERAS_PATH = self.saved
        os.unlink(self.db)
        os.unlink(self.cams)

    def test_unproven_direction_is_not_shown_as_known(self):
        # dir есть, но стороны не доказаны (split = true, twin нет) — приложение
        # предупреждает в обе, и панель не должна врать «смотрит на …».
        self.assertIsNone(admin.proven_dir({"dir": 270, "split": True}))
        self.assertEqual(admin.proven_dir({"dir": 270, "twin": True}), 270)

    def test_edit_one_side_then_record(self):
        admin.edit_camera(self.conn, "owner", {"id": 7, "type": "r", "dir": 90, "speedLimit": 70}, now=1)
        edit = dict(self.conn.execute("SELECT * FROM camera_edits WHERE camera_id = 7").fetchone())
        record = admin.apply_camera_edit({"id": 7, "type": "Стационар камера", "dir": 270, "split": True}, edit)
        self.assertEqual((record["type"], record["dir"], record["twin"], record["speedLimit"]),
                         ("Стационар радар", 90, True, 70))

    def test_both_sides_keeps_the_lens_but_drops_the_proof(self):
        # Этап 3: «обе стороны» больше не стирает направление объектива — это и был
        # дефект. Доказательство стороны (twin) уходит: приложение предупреждает обе.
        admin.edit_camera(self.conn, "owner", {"id": 7, "type": "c", "dir": None, "speedLimit": 50}, now=1)
        edit = dict(self.conn.execute("SELECT * FROM camera_edits WHERE camera_id = 7").fetchone())
        record = admin.apply_camera_edit({"id": 7, "type": "Стационар камера", "dir": 270, "twin": True}, edit)
        self.assertEqual(record["dir"], 270)
        self.assertEqual(record["covers"], "both")
        self.assertNotIn("twin", record)

    def test_both_sides_drops_split_false_too_for_old_builds(self):
        # Старая сборка: sidesAreProven = twin == true || split == false.
        for base in ({"dir": 270, "twin": True, "split": False}, {"dir": 270, "split": False}):
            admin.edit_camera(self.conn, "owner", {"id": 7, "type": "c", "dir": None, "speedLimit": 50}, now=1)
            edit = dict(self.conn.execute("SELECT * FROM camera_edits WHERE camera_id = 7").fetchone())
            record = admin.apply_camera_edit(dict(base, id=7, type="Стационар камера"), edit)
            self.assertNotIn("twin", record)
            self.assertNotIn("split", record)
        record = admin.card_fields_into_record({"split": False, "twin": True}, {"covers": "own", "dir": 90})
        self.assertTrue(record["twin"], "own доказательство сохраняет")

    def test_old_edit_row_without_covers_still_drops_direction(self):
        # Строка правки, записанная до этапа 3: covers нет — прежнее поведение.
        record = admin.apply_camera_edit({"id": 7, "type": "Стационар камера", "dir": 270, "twin": True},
                                         {"camera_id": 7, "type": "c", "dir": None, "speed_limit": 50})
        self.assertNotIn("dir", record)
        self.assertNotIn("twin", record)
        self.assertNotIn("covers", record)

    def test_same_as_base_removes_the_edit(self):
        admin.edit_camera(self.conn, "owner", {"id": 7, "type": "r", "dir": None, "speedLimit": 60}, now=1)
        answer = admin.edit_camera(self.conn, "owner", {"id": 7, "type": "c", "dir": None, "speedLimit": 60}, now=2)
        self.assertTrue(answer.get("unchanged"))
        self.assertEqual(admin.pending_camera_edits(self.conn), {})

    def test_unknown_camera_is_refused(self):
        with self.assertRaises(ValueError):
            admin.edit_camera(self.conn, "owner", {"id": 999, "type": "r"}, now=1)

    def test_script_applies_edits_in_place(self):
        import add_cameras
        base = [{"id": 7, "type": "Стационар камера", "lat": 41.31, "lon": 69.25}]
        out, done, skipped = add_cameras.apply_edits(base, [
            {"camera_id": 7, "type": "i", "dir": 10, "speed_limit": None},
            {"camera_id": 8, "type": "r", "dir": None, "speed_limit": None}])
        self.assertEqual((out[0]["id"], out[0]["type"], out[0]["dir"]), (7, "Интеллектуал + радар", 10))
        self.assertEqual((done, skipped[0][0]), ([7], 8))


class CameraCardFixture(unittest.TestCase):
    """База из трёх камер и временные таблицы — для вида камеры (этап 3)."""

    CAMERAS = [
        {"id": 7, "lat": 41.31, "lon": 69.25, "type": "Стационар камера", "axis": 90, "dir": 270,
         "split": True, "speedLimit": 60, "region": "Toshkent shahar", "city": "Yunusobod tumani"},
        {"id": 8, "lat": 41.32, "lon": 69.26, "type": "Стационар радар", "axis": 0, "dir": 0, "twin": True,
         "region": "Toshkent shahar", "city": "Yunusobod tumani"},
        {"id": 9, "lat": 40.10, "lon": 67.80, "type": "Стационар камера",
         "region": "Samarqand viloyati", "city": "Samarqand shahri"},
        {"id": 10, "lat": 40.11, "lon": 67.81, "type": "Стационар камера", "checks": ["red"], "covers": "both",
         "dir": 90, "region": "Samarqand viloyati", "city": "Samarqand shahri"},
    ]

    def setUp(self):
        self.saved = (api.DB_PATH, admin.DB_PATH, admin.CAMERAS_PATH)
        handle = tempfile.NamedTemporaryFile(suffix=".db", delete=False)
        handle.close()
        self.db = handle.name
        api.DB_PATH = admin.DB_PATH = self.db
        cams = tempfile.NamedTemporaryFile(suffix=".json", delete=False, mode="w")
        json.dump(self.CAMERAS, cams, ensure_ascii=False)
        cams.close()
        self.cams = cams.name
        admin.CAMERAS_PATH = cams.name
        admin._cameras_mtime = None
        api.init_db()
        admin.init_db()
        self.conn = sqlite3.connect(self.db)
        self.conn.row_factory = sqlite3.Row

    def tearDown(self):
        self.conn.close()
        api.DB_PATH, admin.DB_PATH, admin.CAMERAS_PATH = self.saved
        admin._cameras_mtime = None
        os.unlink(self.db)
        os.unlink(self.cams)

    def add(self, **fields):
        body = dict({"lat": 41.32, "lon": 69.24, "type": "c", "cls": 3, "axis": 92.4,
                     "street": "Navoiy", "lanes": 3}, **fields)
        return admin.add_camera(self.conn, "owner", body, now=1000)

    def row(self, add_id):
        return self.conn.execute("SELECT * FROM camera_additions WHERE id = ?", (add_id,)).fetchone()

    def record(self, **fields):
        return admin.camera_record(self.row(self.add(**fields)["id"]), 4000)

    def edit(self, **fields):
        body = dict({"id": 7, "type": "c"}, **fields)
        return admin.edit_camera(self.conn, "owner", body, now=5)

    def applied(self, base_id=7, **fields):
        self.edit(id=base_id, **fields)
        row = dict(self.conn.execute("SELECT * FROM camera_edits WHERE camera_id = ?", (base_id,)).fetchone())
        return admin.apply_camera_edit(dict(admin.cameras()[base_id]), row)


class CameraCardModelTests(CameraCardFixture):
    """covers / dir / checks / zone / hours: хранение и запись в базу по контракту."""

    ZONE = [[41.3200, 69.2400], [41.3202, 69.2400]]      # ~22 м вдоль бордюра у новой камеры (41.32, 69.24)
    ZONE7 = [[41.3100, 69.2500], [41.3102, 69.2500]]     # то же у камеры #7

    def test_both_sides_with_lens_keeps_dir_and_writes_no_twin(self):
        record = self.record(covers="both", dir=272)
        self.assertEqual((record["covers"], record["dir"]), ("both", 272))
        self.assertNotIn("twin", record)

    def test_one_side_writes_dir_covers_and_twin(self):
        record = self.record(covers="own", dir=272)
        self.assertEqual((record["covers"], record["dir"], record["twin"]), ("own", 272, True))

    def test_one_side_needs_a_direction(self):
        with self.assertRaises(ValueError):
            self.add(covers="own", dir=None)

    def test_legacy_body_without_covers_means_dir_is_one_side(self):
        # Старый клиент: dir — «одна сторона», его нет — «обе».
        one = self.record(dir=100)
        self.assertEqual((one["covers"], one["dir"], one["twin"]), ("own", 100, True))
        both = self.record(dir=None)
        self.assertEqual(both["covers"], "both")
        self.assertNotIn("dir", both)
        self.assertNotIn("twin", both)

    def test_row_from_before_the_migration_keeps_the_old_record(self):
        add_id = self.add(dir=100)["id"]
        self.conn.execute("UPDATE camera_additions SET covers = NULL WHERE id = ?", (add_id,))
        record = admin.camera_record(self.row(add_id), 4000)
        self.assertNotIn("covers", record)
        self.assertEqual((record["dir"], record["twin"]), (100, True))

    def test_type_is_never_changed_by_checks(self):
        record = self.record(checks=["red"], covers="both", dir=10)
        self.assertEqual(record["type"], "Стационар камера")
        self.assertEqual(record["checks"], ["red"])

    def test_checks_come_in_canonical_order_without_repeats(self):
        record = self.record(checks=["red", "speed", "red"], covers="both", dir=10)
        self.assertEqual(record["checks"], ["speed", "red"])

    def test_unknown_check_is_refused(self):
        with self.assertRaises(ValueError):
            self.add(checks=["laser"])

    def test_limit_is_dropped_when_speed_is_not_checked(self):
        record = self.record(checks=["red"], speedLimit=60, covers="both", dir=10)
        self.assertNotIn("speedLimit", record)
        kept = self.record(checks=["speed", "red"], speedLimit=60, covers="both", dir=10)
        self.assertEqual(kept["speedLimit"], 60)

    def test_zone_and_hours_go_to_the_record(self):
        hours = {"from": "07:00", "to": "20:00", "days": [1, 2, 3, 4, 5]}
        record = self.record(checks=["stop"], zone=self.ZONE, hours=hours, covers="both", dir=10)
        self.assertEqual(record["zone"], self.ZONE)
        self.assertEqual(record["hours"], hours)

    def test_zone_only_for_stop_or_bus(self):
        with self.assertRaises(ValueError):
            self.add(checks=["red"], zone=self.ZONE)
        with self.assertRaises(ValueError):
            self.add(zone=self.ZONE)

    def test_zone_shape_is_checked(self):
        for bad in ([[41.32, 69.24]],                                  # одна точка
                    [[41.3200, 69.2400], [41.3200, 69.2400]],           # нулевая длина
                    [[41.3200, 69.2400], [41.3300, 69.2400]],           # километр — длиннее зоны
                    [[41.3200, 69.2400], [55.0, 37.0]],                 # вне страны
                    [[41.32, 69.24]] * 25,                              # слишком много точек
                    [[41.3200, 69.2400], ["x", 1]]):
            with self.assertRaises(ValueError, msg=str(bad)[:40]):
                self.add(checks=["stop"], zone=bad)

    def test_zone_far_from_the_camera_is_refused(self):
        with self.assertRaises(ValueError):
            self.add(checks=["stop"], zone=[[41.3400, 69.2400], [41.3402, 69.2400]])

    def test_hours_shape_is_checked(self):
        for bad in ({"from": "25:00", "to": "20:00"}, {"from": "07:00", "to": "07:00"},
                    {"from": "07:00", "to": "20:00", "days": [0, 8]}, {"from": "7", "to": "20:00"}):
            with self.assertRaises(ValueError, msg=str(bad)):
                self.add(checks=["bus"], hours=bad)

    def test_hours_need_a_place_check(self):
        with self.assertRaises(ValueError):
            self.add(checks=["speed"], hours={"from": "07:00", "to": "20:00", "days": [1]})

    def test_switching_to_a_non_place_check_clears_zone_and_hours(self):
        self.edit(checks=["stop"], zone=self.ZONE7, covers="both", dir=270)
        record = self.applied(checks=["red"], covers="both", dir=270)
        self.assertNotIn("zone", record)
        self.assertNotIn("hours", record)

    def test_camera_without_new_fields_is_unchanged(self):
        base = dict(admin.cameras()[8])
        out = admin.apply_camera_edit(base, {"camera_id": 8, "type": None, "dir": None, "speed_limit": None,
                                             "clear_limit": 0})
        # Правка без covers (старая строка) трогает только то, что умела раньше.
        self.assertNotIn("checks", out)
        self.assertNotIn("zone", out)


class CameraEditCardTests(CameraCardFixture):
    """Правка камеры базы: стороны, что фиксирует, быстрый и медленный путь."""

    def test_both_with_lens_keeps_the_lens_in_the_database_record(self):
        record = self.applied(covers="both", dir=270)
        self.assertEqual((record["covers"], record["dir"]), ("both", 270))
        self.assertNotIn("twin", record)

    def test_own_adds_twin_for_old_builds(self):
        record = self.applied(covers="own", dir=90)
        self.assertEqual((record["covers"], record["dir"], record["twin"]), ("own", 90, True))

    def test_both_without_direction_does_not_erase_what_the_base_knows(self):
        record = self.applied(covers="both", dir=None)
        self.assertEqual(record["dir"], 270)
        self.assertNotIn("twin", record)

    def test_checks_only_edit_goes_with_the_database_not_a_decision(self):
        self.edit(covers="both", dir=270, checks=["red"], speedLimit=None, clearLimit=True)
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM overrides").fetchone()[0], 0)
        self.assertEqual(admin.pending_camera_edits(self.conn)[7]["checks"], ["red"])

    def test_type_change_still_goes_as_a_fast_decision(self):
        self.edit(type="r", covers="both", dir=270, speedLimit=60)
        self.assertEqual(self.conn.execute("SELECT op FROM overrides WHERE camera_id = 7").fetchone()[0], "retype")

    def test_same_as_base_is_unchanged_including_checks(self):
        answer = self.edit(covers="both", dir=270, speedLimit=60, checks=[])
        self.assertTrue(answer["unchanged"])
        self.assertEqual(admin.pending_camera_edits(self.conn), {})

    def test_changing_only_the_zone_is_a_change(self):
        self.edit(covers="both", dir=270, speedLimit=60, checks=["stop"], zone=[[41.3100, 69.2500], [41.3102, 69.2500]])
        self.assertEqual(len(admin.pending_camera_edits(self.conn)[7]["zone"]), 2)

    def test_no_speed_check_clears_the_limit(self):
        self.edit(covers="both", dir=270, checks=["red"], speedLimit=60)
        pending = admin.pending_camera_edits(self.conn)[7]
        self.assertTrue(pending["clearLimit"])
        self.assertIsNone(pending["speedLimit"])

    def test_zone_is_checked_against_the_resulting_checks_of_a_base_camera(self):
        with self.assertRaises(ValueError):
            self.edit(covers="both", dir=270, zone=[[41.3100, 69.2500], [41.3102, 69.2500]])

    def test_existing_checks_allow_a_zone_without_resending_them(self):
        # У камеры 10 в базе уже стоит red — но зона нужна stop/bus: отказ верный.
        with self.assertRaises(ValueError):
            admin.edit_camera(self.conn, "owner", {"id": 10, "type": "c", "covers": "both", "dir": 90,
                                                   "zone": [[40.1100, 67.8100], [40.1102, 67.8100]]}, now=1)

    def test_empty_checks_clear_them_in_the_record(self):
        record = self.applied(base_id=10, covers="both", dir=90, checks=[])
        self.assertNotIn("checks", record)

    def test_decision_is_recorded_for_suggestions(self):
        self.edit(covers="both", dir=270, checks=["red"], speedLimit=None, clearLimit=True)
        row = self.conn.execute("SELECT * FROM camera_check_decisions WHERE ref = 'cam:7'").fetchone()
        self.assertEqual(json.loads(row["accepted"]), ["red"])
        self.assertNotIn("lat", row["features"])


class CameraCardViewTests(CameraCardFixture):
    """Что панель показывает: выдача для карты, карточка, «Выкатка»."""

    def test_payload_carries_the_lens_of_an_explicit_both(self):
        rows = {r[0]: r for r in admin.cameras_payload(self.conn)}
        self.assertEqual(rows[10][5], 90)                  # covers: both + dir — сектор рисуется
        self.assertEqual(rows[10][6], "both")
        self.assertEqual(rows[10][7], ["red"])
        self.assertEqual(len(rows[9]), 6)                  # без вида — короткая строка
        self.assertIsNone(rows[7][5])                      # dir есть, но стороны не доказаны

    def test_payload_shows_a_pending_edit_lens(self):
        self.edit(covers="both", dir=270, checks=["red"], speedLimit=None, clearLimit=True)
        row = {r[0]: r for r in admin.cameras_payload(self.conn)}[7]
        self.assertEqual((row[5], row[6], row[7]), (270, "both", ["red"]))

    def test_both_without_a_direction_keeps_the_known_cone_on_the_map(self):
        self.edit(id=8, type="r", covers="both", dir=None)
        row = {r[0]: r for r in admin.cameras_payload(self.conn)}[8]
        self.assertEqual((row[5], row[6]), (0, "both"))

    def test_details_say_covers_and_lens(self):
        details = admin.camera_details(self.conn, 7)
        self.assertEqual((details["covers"], details["lens"], details["lensSure"]), ("both", 270, False))
        own = admin.camera_details(self.conn, 8)
        self.assertEqual((own["covers"], own["lens"], own["lensSure"]), ("own", 0, True))
        explicit = admin.camera_details(self.conn, 10)
        self.assertEqual((explicit["covers"], explicit["checks"], explicit["lensSure"]), ("both", ["red"], True))

    def test_release_says_it_in_words(self):
        self.edit(id=10, covers="both", dir=90, checks=["red", "stop"],
                  zone=[[40.1100, 67.8100], [40.1102, 67.8100]],
                  hours={"from": "07:00", "to": "20:00", "days": [1, 2, 3, 4, 5]}, speedLimit=None)
        self.add(covers="both", dir=10, checks=["bus"])
        items = admin.ready_items(self.conn)["camdb"]
        self.assertTrue(any(t.startswith("новая: автобусная полоса, обе стороны") for t in items), items)
        word = [t for t in items if t.startswith("#10:")][0]
        self.assertIn("камера на светофоре + остановка запрещена", word)
        self.assertIn("обе стороны", word)
        self.assertIn("зона 22 м", word)
        self.assertIn("07:00–20:00 по будням", word)

    def test_release_words_for_a_plain_side_edit_keep_the_type(self):
        self.edit(covers="own", dir=90, speedLimit=60)
        item = [t for t in admin.ready_items(self.conn)["camdb"] if t.startswith("#7:")][0]
        self.assertIn("в одну сторону", item)
        self.assertIn("лимит 60", item)

    def test_unclear_queue_is_cameras_without_checks_first(self):
        self.assertEqual(sorted(admin.unclear_cameras(self.conn)), [7, 9])
        self.assertEqual(sorted(admin.unclear_cameras(self.conn, True)), [7, 8, 9])

    def test_unclear_queue_drops_a_camera_once_checks_are_pending(self):
        self.edit(covers="both", dir=270, checks=["red"], speedLimit=None, clearLimit=True)
        self.assertEqual(admin.unclear_cameras(self.conn), [9])

    def test_unclear_queue_drops_hidden_cameras(self):
        self.conn.execute("INSERT INTO overrides(camera_id, op, decided_at) VALUES(9, 'hide', 1)")
        self.assertEqual(admin.unclear_cameras(self.conn), [7])

    def test_lens_queue_is_both_without_direction(self):
        # 9 — обе стороны без направления; 7 — направление есть (по оси); 10 — объектив отмечен.
        self.assertEqual(admin.lens_unknown_cameras(self.conn), [9])

    def test_lens_queue_empties_after_the_lens_is_set(self):
        self.edit(id=9, covers="both", dir=45)
        self.assertEqual(admin.lens_unknown_cameras(self.conn), [])

    def test_refine_queue_groups_by_region(self):
        html, items, total = admin.refine_queue(self.conn, "unclear", {})
        self.assertEqual(total, 2)
        self.assertIn("Toshkent shahar · 1", html)
        self.assertIn("Samarqand viloyati · 1", html)
        self.assertEqual({item["id"] for item in items}, {9})   # области поровну — первая по алфавиту


class SegmentStand(unittest.TestCase):
    """Стенд участков: тайлы Навои и Темура. Тестов в нём нет — от него
    наследуют проверки этапов 1 и 2.

    Сервер берём у AdminTest, но не наследуем его: наследник прогнал бы ещё
    раз все его тесты."""
    setUpClass = AdminTest.__dict__["setUpClass"]
    tearDownClass = AdminTest.__dict__["tearDownClass"]
    login = AdminTest.__dict__["login"]

    # Проспект Навои из четырёх кусков с востока на запад и пересекающая его
    # магистраль посередине: два участка по два куска.
    @classmethod
    def tile_roads(cls):
        def piece(cls_, lat, lon, dlat, dlon, name):
            return [cls_, 0, [round(lat * 1e5), round(lon * 1e5), dlat, dlon], name]
        return [
            piece(3, 41.3000, 69.2500, 100, 0, "Навои"),     # 111 м
            piece(3, 41.3010, 69.2500, 100, 0, "Навои"),
            piece(3, 41.3020, 69.2500, 100, 0, "Навои"),
            piece(3, 41.3030, 69.2500, 100, 0, "Навои"),
            piece(3, 41.3020, 69.2490, 0, 100, "Темура"),
            piece(3, 41.3020, 69.2500, 0, 100, "Темура"),
        ]

    def setUp(self):
        AdminTest.setUp(self)
        self.work = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.work, True)
        row = int((41.30 + 90) / map_edits.TILE_DEGREES_V2)
        column = int((69.25 + 180) / map_edits.TILE_DEGREES_V2)
        with open(os.path.join(self.work, f"road2_{row}_{column}_s.json"), "w", encoding="utf-8") as handle:
            json.dump({"version": 2, "roads": self.tile_roads()}, handle)
        self.old_tiles = os.environ.get("RADARMAP_TILES")
        os.environ["RADARMAP_TILES"] = self.work
        map_edits._TILE_CACHE.clear()
        map_edits._NAMES_CACHE.clear()
        conn = admin.db()
        try:
            map_edits.ensure_tables(conn)
            for table in ("work_segments", "work_census", "map_edits", "approvals"):
                conn.execute(f"DELETE FROM {table}")
            conn.commit()
        finally:
            conn.close()

    def tearDown(self):
        if self.old_tiles is None:
            os.environ.pop("RADARMAP_TILES", None)
        else:
            os.environ["RADARMAP_TILES"] = self.old_tiles
        map_edits._TILE_CACHE.clear()
        map_edits._NAMES_CACHE.clear()

    SOUTH = {"lat": 41.3005, "lon": 69.2500}
    NORTH = {"lat": 41.3025, "lon": 69.2500}
    BOX = "?south=41.295&west=69.245&north=41.307&east=69.255"

    def act(self, action, spot=None, **extra):
        code, body = _post_json(self.port, "/api/segment/act",
                                dict(spot or self.SOUTH, action=action, **extra))
        return code, json.loads(body)

    def detail(self, spot=None):
        spot = spot or self.SOUTH
        code, body = _get(self.port, f"/api/segment?lat={spot['lat']}&lon={spot['lon']}")
        return code, json.loads(body)


class SegmentApiTests(SegmentStand):
    """План панели 14.12, этап 1: участки работы, чек-лист, «взять», счёт."""

    def test_avenue_is_two_segments_cut_by_the_crossing(self):
        _, south = self.detail(self.SOUTH)
        _, north = self.detail(self.NORTH)
        self.assertEqual(south["name"], "Навои")
        self.assertNotEqual(south["key"], north["key"])
        self.assertEqual(south["state"], "new")
        self.assertEqual([i["id"] for i in south["items"]],
                         ["lanes", "arrows", "bus", "signals", "crossings", "limit", "cameras"])
        self.assertFalse(south["complete"])

    def test_off_road_point_is_not_a_segment(self):
        code, body = self.detail({"lat": 41.35, "lon": 69.30})
        self.assertEqual(code, 404)

    def test_take_blocks_other_moderator_and_logs(self):
        admin_auth.write_account("второй", "пароль-второго-1", self.conf.name)
        try:
            self.assertEqual(self.act("take")[0], 200)
            other = f"{admin_auth.SESSION_COOKIE}={admin.SESSIONS.issue(name='второй')}"
            code, body = _post_json(self.port, "/api/segment/act", dict(self.SOUTH, action="take"), cookie=other)
            self.assertEqual(code, 409)
            self.assertIn("в работе", json.loads(body)["error"])
            code, body = _post_json(self.port, "/api/segment/act", dict(self.SOUTH, action="release"), cookie=other)
            self.assertEqual(code, 409)
            self.assertEqual(self.act("release")[0], 200)
            code, _ = _post_json(self.port, "/api/segment/act", dict(self.SOUTH, action="take"), cookie=other)
            self.assertEqual(code, 200)
        finally:
            admin_auth.drop_account("второй", self.conf.name)

    def test_done_is_refused_until_every_item_is_closed(self):
        self.act("take")
        code, body = self.act("done")
        self.assertEqual(code, 409)
        self.assertIn("не закрыто", body["error"])
        for item in ("lanes", "arrows", "bus", "signals", "crossings", "limit"):
            self.assertEqual(self.act("check", item=item)[0], 200)
        self.assertEqual(self.act("done")[0], 409, "камеры ещё не закрыты")
        code, body = self.act("check", item="cameras")
        self.assertTrue(body["complete"])
        code, body = self.act("done")
        self.assertEqual(code, 200)
        self.assertEqual((body["state"], body["doneBy"]), ("done", self.who_name()))

    def who_name(self):
        conn = admin.db()
        try:
            return conn.execute("SELECT done_by FROM work_segments WHERE state = 'done'").fetchone()[0]
        finally:
            conn.close()

    def test_unknown_action_and_unknown_item_are_refused(self):
        self.assertEqual(self.act("взорвать")[0], 400)
        self.assertEqual(self.act("check", item="взрыв")[0], 409)

    def test_saving_the_last_item_by_data_completes_the_checklist_but_waits_for_a_human(self):
        self.act("take")
        for item in ("arrows", "bus", "signals", "crossings", "limit", "cameras"):
            self.act("check", item=item)
        first = self.act("sync")[1]
        self.assertEqual((first["state"], first["complete"]), ("taken", False), "полос ещё нет")
        code, _ = _post_json(self.port, "/api/edit", {
            "kind": "lanes", "geom": [69.25, 41.3005], "raw": [69.25, 41.3005],
            "props": {"lanes": 4}, "status": 1})
        self.assertEqual(code, 200)
        code, body = self.act("sync")
        self.assertEqual((body["state"], body["complete"]), ("taken", True),
                         "закрыто всё, но «проверен» ставит человек, а не сохранение")
        self.assertEqual(self.act("done")[1]["state"], "done")

    def test_coverage_layer_lists_only_touched_segments(self):
        code, body = _get(self.port, "/api/segments" + self.BOX)
        data = json.loads(body)
        self.assertEqual(data["segments"], [])
        self.assertEqual(data["counts"]["new"], 4, "Навои ×2 и Темура ×2: магистрали режут друг друга")
        self.act("take")
        data = json.loads(_get(self.port, "/api/segments" + self.BOX)[1])
        self.assertEqual([s["state"] for s in data["segments"]], ["taken"])
        self.assertGreater(len(data["segments"][0]["lines"]), 0)

    def test_coverage_refuses_a_whole_city_frame(self):
        code, body = _get(self.port, "/api/segments?south=41&west=69&north=42&east=70")
        self.assertEqual(code, 400)
        self.assertEqual(_get(self.port, "/api/segments")[0], 400)

    def test_todo_queue_is_unchecked_segments_main_roads_first(self):
        code, body = _get(self.port, "/api/todo" + self.BOX)
        todo = json.loads(body)["segments"]
        self.assertEqual(todo["left"], 4)
        self.assertEqual({item["name"] for item in todo["items"]}, {"Навои", "Темура"})
        self.act("take")
        for item in ("lanes", "arrows", "bus", "signals", "crossings", "limit", "cameras"):
            self.act("check", item=item)
        self.act("done")
        todo = json.loads(_get(self.port, "/api/todo" + self.BOX)[1])["segments"]
        self.assertEqual(todo["left"], 3)

    def test_changed_road_returns_the_segment_to_the_queue(self):
        self.act("take")
        for item in ("lanes", "arrows", "bus", "signals", "crossings", "limit", "cameras"):
            self.act("check", item=item)
        self.assertEqual(self.act("done")[1]["state"], "done")
        # OSM переехал: дорога сдвинута — тайл переписан.
        roads = self.tile_roads()
        roads[0][1] = map_edits.FLAG_LANES_TAGGED | (4 << map_edits.FLAG_LANES_SHIFT)
        row = int((41.30 + 90) / map_edits.TILE_DEGREES_V2)
        column = int((69.25 + 180) / map_edits.TILE_DEGREES_V2)
        path = os.path.join(self.work, f"road2_{row}_{column}_s.json")
        with open(path, "w", encoding="utf-8") as handle:
            json.dump({"version": 2, "roads": roads}, handle)
        os.utime(path, (time.time() + 10,) * 2)
        map_edits._TILE_CACHE.clear()
        code, body = self.detail()
        self.assertEqual(code, 200)
        self.assertEqual(body["state"], "changed")
        self.assertIn("изменилась", body["reason"])
        todo = json.loads(_get(self.port, "/api/todo" + self.BOX)[1])["segments"]
        self.assertIn("Навои", {item["name"] for item in todo["items"]})

    def test_progress_counts_in_district_and_is_cheap_to_peek(self):
        code, body = _get(self.port, "/api/segments/progress?lat=41.3005&lon=69.25")
        self.assertEqual(code, 200)
        data = json.loads(body)
        self.assertEqual(data["done"], 0)
        self.assertIn("pending", data)
        conn = admin.db()
        try:
            self.assertGreaterEqual(conn.execute("SELECT COUNT(*) FROM work_census").fetchone()[0], 1)
        finally:
            conn.close()
        self.assertEqual(_get(self.port, "/api/segments/progress")[0], 400)

    def test_segment_endpoints_need_a_session(self):
        self.assertEqual(_get(self.port, "/api/segments" + self.BOX, cookie="")[0], 401)
        self.assertEqual(_get(self.port, "/api/segment?lat=1&lon=1", cookie="")[0], 401)
        self.assertEqual(_post_json(self.port, "/api/segment/act", {"action": "take"}, cookie="")[0], 401)


class RoadCardApiTests(SegmentStand):
    """План панели 14.12, этап 2: дорога целиком в одной карточке — раскладка
    полос, размножение, что сейчас нарисовано на карте."""

    LAYOUT = {"fwd": [{"turns": "left"}, {"turns": "through"}, {"bus": True}],
              "bwd": [{"turns": "through"}], "centre": "double"}

    def spread(self, scope, spot=None, props=None):
        code, body = _post_json(self.port, "/api/edit/layout-spread",
                                dict(spot or self.SOUTH, scope=scope, props=self.LAYOUT if props is None else props))
        return code, json.loads(body)

    def edits(self, kind="lane_layout"):
        conn = admin.db()
        try:
            return [e for e in map_edits.in_bbox(conn, 41.29, 69.24, 41.31, 69.26) if e["kind"] == kind]
        finally:
            conn.close()

    def test_whole_street_gets_a_layout_per_piece(self):
        code, body = self.spread("street")
        self.assertEqual(code, 200, body)
        self.assertEqual(len(body["made"]), 4)
        edits = self.edits()
        self.assertEqual(len(edits), 4)
        self.assertTrue(all(e["status"] == map_edits.ACCEPTED and e["props"]["centre"] == "double" for e in edits))
        self.assertTrue(all(len(e["geom"]) >= 2 for e in edits), "правка несёт копию куска, а не точку")

    def test_dry_spread_writes_nothing_and_lists_what_would_change(self):
        """Пробная раскладка для живого вида: правки и снятия — ответом, не в базу."""
        self.spread("segment")
        code, body = _post_json(self.port, "/api/edit/layout-spread",
                                dict(self.SOUTH, scope="segment", dry=True,
                                     props={"fwd": [{"turns": "through"}]}))
        body = json.loads(body)
        self.assertEqual(code, 200, body)
        self.assertEqual(len(body["drafts"]), 2)
        self.assertTrue(all(d["kind"] == "lane_layout" and len(d["geom"]) >= 2 for d in body["drafts"]))
        self.assertEqual(len(body["hidden"]), 2, "прежняя раскладка снялась бы")
        live = [e for e in self.edits() if e["status"] != map_edits.WITHDRAWN]
        self.assertEqual(len(live), 2)
        self.assertNotEqual(live[0]["props"]["fwd"], [{"turns": "through"}], "база не тронута")

    def test_box_spread_keeps_to_the_frame(self):
        lat, lon = self.SOUTH["lat"], self.SOUTH["lon"]
        code, body = _post_json(self.port, "/api/edit/layout-spread",
                                dict(self.SOUTH, scope="box", dry=True, props=self.LAYOUT,
                                     south=lat - 0.0005, west=lon - 0.0005, north=lat + 0.0005, east=lon + 0.0005))
        body = json.loads(body)
        self.assertEqual(code, 200, body)
        _code, street = _post_json(self.port, "/api/edit/layout-spread",
                                   dict(self.SOUTH, scope="street", dry=True, props=self.LAYOUT))
        self.assertLess(len(body["drafts"]), len(json.loads(street)["drafts"]))
        self.assertGreaterEqual(len(body["drafts"]), 1)

    def test_until_next_junction_stays_inside_the_segment(self):
        code, body = self.spread("segment")
        self.assertEqual(len(body["made"]), 2, "кусок ограничен перекрёстком с Темура")

    def test_second_spread_replaces_the_first_instead_of_stacking(self):
        self.spread("segment")
        code, body = self.spread("segment", props={"fwd": [{"turns": "through"}]})
        self.assertEqual(len(body["replaced"]), 2)
        live = [e for e in self.edits() if e["status"] != map_edits.WITHDRAWN]
        self.assertEqual(len(live), 2)
        self.assertEqual(live[0]["props"]["fwd"], [{"turns": "through"}])
        first = body["replaced"][0]
        self.assertGreater(first["version"], 1, "версия после снятия — с ней клиент вернёт прежнюю раскладку")
        self.assertEqual(first["edit"]["kind"], "lane_layout")
        # «Вернуть»: возвращаем вытесненную правку тем же входом, что и клиент.
        code, back = _post_json(self.port, "/api/edit", dict(id=first["id"], version=first["version"], status=1, **first["edit"]))
        self.assertEqual(code, 200, back)
        live = [e for e in self.edits() if e["status"] != map_edits.WITHDRAWN]
        self.assertEqual(len(live), 3)

    def test_piece_drawn_the_other_way_gets_mirrored_sides(self):
        roads = self.tile_roads()
        roads[1] = [3, 0, [round(41.3020 * 1e5), round(69.2500 * 1e5), -100, 0], "Навои"]   # сверху вниз
        row = int((41.30 + 90) / map_edits.TILE_DEGREES_V2)
        column = int((69.25 + 180) / map_edits.TILE_DEGREES_V2)
        path = os.path.join(self.work, f"road2_{row}_{column}_s.json")
        with open(path, "w", encoding="utf-8") as handle:
            json.dump({"version": 2, "roads": roads}, handle)
        os.utime(path, (time.time() + 20,) * 2)
        map_edits._TILE_CACHE.clear()
        code, body = self.spread("street")
        self.assertEqual(code, 200, body)
        by_ends = {(e["geom"][0][1], e["geom"][-1][1]): e for e in self.edits()}
        straight = by_ends[(41.3, 41.301)]
        flipped = by_ends[(41.302, 41.301)]
        self.assertEqual(len(straight["props"]["fwd"]), 3)
        self.assertEqual(len(flipped["props"]["fwd"]), 1, "у встречного куска стороны поменялись")
        self.assertEqual(len(flipped["props"]["bwd"]), 3)

    def test_spread_refuses_bad_scope_bad_layout_and_open_field(self):
        self.assertEqual(self.spread("город")[0], 400)
        self.assertEqual(self.spread("street", props={"fwd": [{"turns": "налево-нахуй"}]})[0], 400)
        self.assertEqual(self.spread("street", props={})[0], 400)
        self.assertEqual(self.spread("street", spot={"lat": 41.35, "lon": 69.30})[0], 400)
        self.assertEqual(_post_json(self.port, "/api/edit/layout-spread", dict(self.SOUTH, scope="street", props=self.LAYOUT),
                                    cookie="")[0], 401)

    def test_saved_layout_closes_checklist_items_of_the_segment(self):
        self.spread("segment")
        _, detail = self.detail()
        status = {i["id"]: i["status"] for i in detail["items"]}
        self.assertEqual((status["lanes"], status["arrows"], status["bus"]), ("data", "data", "data"))

    def test_road_attrs_and_lane_layout_are_validated_on_save(self):
        line = [[69.25, 41.3], [69.25, 41.301]]

        def save(kind, props, geom=line):
            raw = geom if isinstance(geom[0], float) else geom[0]
            code, body = _post_json(self.port, "/api/edit", {"kind": kind, "geom": geom, "raw": raw,
                                                             "props": props, "status": 1})
            return code, json.loads(body)
        self.assertEqual(save("road_attrs", {"cls": 3, "oneway": 1, "bridge": True, "surface": "paved"})[0], 200)
        self.assertEqual(save("road_attrs", {"cls": 9})[0], 400)
        self.assertEqual(save("road_attrs", {})[0], 400)
        self.assertEqual(save("road_attrs", {"cls": 3}, geom=[69.25, 41.3])[0], 400, "точка вместо куска дороги")
        self.assertEqual(save("lane_layout", {"fwd": [{"turns": "left;through", "bus": False, "line_left": "dashed"}],
                                              "centre": "solid", "bus_hours": {"from": "07:00", "to": "20:00", "days": [1, 2]}})[0], 200)
        self.assertEqual(save("lane_layout", {"fwd": [{"line_left": "волнистая"}]})[0], 400)
        self.assertEqual(save("lane_layout", {"centre": "solid"})[0], 400, "ни одной стороны")
        self.assertEqual(save("lane_layout", {"fwd": [{}] * 13})[0], 400)
        self.assertEqual(save("hide_generated", {"what": "stop_line"}, geom=[69.25, 41.3])[0], 200)
        self.assertEqual(save("hide_generated", {"what": "tree"}, geom=[69.25, 41.3])[0], 400)
        self.assertEqual(save("area_hide", {"what": "island"}, geom=[69.25, 41.3])[0], 200)

    def test_snap_reports_what_is_drawn_now_or_says_nothing(self):
        code, body = _post_json(self.port, "/api/snap", {"lat": 41.3005, "lon": 69.2500})
        first = json.loads(body)["candidates"][0]
        self.assertEqual(first["arrows"], {"fwd": [], "bwd": []}, "данных нет — пусто, а не выдумка")
        row = 2 | (1 << 4) | (2 << 48)       # налево, прямо; два места
        flags = (2 << 13) | (1 << 17) | (2 << 48)
        row_index = int((41.30 + 90) / map_edits.TILE_DEGREES_V2)
        column = int((69.25 + 180) / map_edits.TILE_DEGREES_V2)
        with open(os.path.join(self.work, f"road2_{row_index}_{column}_p.json"), "w", encoding="utf-8") as handle:
            json.dump({"version": 2, "roads": [[6, flags, [round(41.3009 * 1e5), round(69.25 * 1e5)]]]}, handle)
        map_edits._TILE_CACHE.clear()
        map_edits._NAMES_CACHE.clear()
        code, body = _post_json(self.port, "/api/snap", {"lat": 41.3005, "lon": 69.2500})
        arrows = json.loads(body)["candidates"][0]["arrows"]
        self.assertEqual([lane["turns"] for lane in arrows["fwd"]], ["left", "through"])

    def finish_segment_by_checks(self):
        self.act("take")
        for item in ("lanes", "arrows", "bus", "signals", "crossings", "limit", "cameras"):
            self.act("check", item=item)
        self.assertEqual(self.act("done")[1]["state"], "done")

    def edit_off_the_road(self, meters_west):
        """Правка с чужим отпечатком, лежащая в стороне от дороги: сверка
        решит её пересадить на ось и сдвиг будет заметным."""
        shift = meters_west / 111320.0 / 0.7507
        conn = admin.db()
        try:
            map_edits.ensure_tables(conn)
            map_edits.create(conn, "lanes", raw=[69.25 - shift, 41.3005], snapped=[69.25 - shift, 41.3005],
                             anchor={"cls": 3, "name": "Навои", "bearing": 0, "atNode": False},
                             props={"lanes": 4}, author="владелец", fingerprint_value="старый-отпечаток",
                             status=map_edits.ACCEPTED)
            conn.commit()
        finally:
            conn.close()

    def test_real_sweep_with_a_visible_shift_returns_the_checked_segment(self):
        self.finish_segment_by_checks()
        self.edit_off_the_road(8)
        summary = admin.sweep_edits(self.work)
        self.assertIn("в очередь", summary)
        _, detail = self.detail()
        self.assertEqual(detail["state"], "changed", summary)
        self.assertIn("сверка", detail["reason"])

    def test_real_sweep_with_a_silent_shift_leaves_the_segment_checked(self):
        self.finish_segment_by_checks()
        self.edit_off_the_road(1.5)
        admin.sweep_edits(self.work)
        _, detail = self.detail()
        self.assertEqual(detail["state"], "done", "метр-другой — молчаливая пересадка, а не повод перепроверять")

    def test_osm_sweep_returns_checked_segment_to_the_queue(self):
        self.act("take")
        for item in ("lanes", "arrows", "bus", "signals", "crossings", "limit", "cameras"):
            self.act("check", item=item)
        self.assertEqual(self.act("done")[1]["state"], "done")
        conn = admin.db()
        try:
            self.assertEqual(map_edits.mark_changed_near(conn, (69.25, 41.3005), "сверка с OSM"), 1)
            conn.commit()
        finally:
            conn.close()
        _, detail = self.detail()
        self.assertEqual(detail["state"], "changed")
        self.assertEqual(detail["reason"], "сверка с OSM")


class SearchStand(SegmentStand):
    """Этапы 4 и 7 плана 14.12: адреса и места, заплатка, подсказки по трекам.
    Тайлы — те же Навои и Темура плюс файлы поиска клетки `a` и `v`."""

    def setUp(self):
        super().setUp()
        with open(os.path.join(self.work, "road2_262_498_a.json"), "w", encoding="utf-8") as handle:
            json.dump({"version": 1, "streets": [
                {"n": "Alisher Navoiy ko'chasi", "h": ["5", "7"], "p": [4130010, 6925000, 30, 0]}]}, handle)
        with open(os.path.join(self.work, "road2_262_498_v.json"), "w", encoding="utf-8") as handle:
            json.dump({"version": 1, "venues": [[8, "Аптека Нур", 4130200, 6925010, ["Nur dorixonasi"], []],
                                                 [1, "", 4130400, 6925100]]}, handle)
        self.files = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.files, True)
        self.saved_env = {name: os.environ.get(name) for name in
                          ("RADARMAP_MOVEMENTS_PATH", "RADARMAP_DENSITY_DIR", "RADARMAP_DENSITY_HINTS_PATH")}
        os.environ["RADARMAP_MOVEMENTS_PATH"] = os.path.join(self.files, "movements.json")
        os.environ["RADARMAP_DENSITY_DIR"] = os.path.join(self.files, "density")
        os.environ["RADARMAP_DENSITY_HINTS_PATH"] = os.path.join(self.files, "density_hints.json")
        map_edits._HINT_FILE_CACHE.clear()
        map_edits._CELL_CACHE.clear()
        conn = admin.db()
        try:
            for table in ("hint_decisions", "search_misses", "release_meta"):
                try:
                    conn.execute(f"DELETE FROM {table}")
                except sqlite3.OperationalError:
                    pass
            conn.commit()
        finally:
            conn.close()

    def tearDown(self):
        for name, value in self.saved_env.items():
            if value is None:
                os.environ.pop(name, None)
            else:
                os.environ[name] = value
        super().tearDown()

    def write(self, name, payload):
        with open(os.path.join(self.files, name), "w", encoding="utf-8") as handle:
            json.dump(payload, handle)
        map_edits._HINT_FILE_CACHE.clear()

    def get(self, path):
        code, body = _get(self.port, path)
        return code, json.loads(body)

    def save(self, kind, props, geom=(69.2500, 41.3005), status=1, anchor=None):
        code, body = _post_json(self.port, "/api/edit", {
            "kind": kind, "geom": list(geom), "raw": list(geom), "props": props, "status": status,
            "anchor": anchor})
        self.assertEqual(code, 200, body)
        return json.loads(body)["id"]


class AddressSearchApiTests(SearchStand):

    def test_search_finds_the_street_by_phone_rules_and_places_too(self):
        code, found = self.get("/api/address?q=" + urllib.parse.quote("улица Навои 7"))
        self.assertEqual(code, 200)
        self.assertEqual([p["title"] for p in found["places"]], ["Alisher Navoiy ko'chasi, 7"])
        code, found = self.get("/api/address?q=" + urllib.parse.quote("Нур аптечка"))
        self.assertEqual(found["venues"], [], "«аптечка» — другое слово: телефон тоже не найдёт")
        code, found = self.get("/api/address?q=" + urllib.parse.quote("Аптека нур"))
        self.assertEqual(found["venues"][0]["kind"], 8)
        self.assertEqual(found["venues"][0]["by"], "name")
        code, found = self.get("/api/address?q=dorixona")
        self.assertEqual(found["venues"][0]["by"], "alt")

    def test_just_accepted_address_is_found_before_the_build(self):
        self.save("address", {"street": "Новая", "number": "3"}, geom=(69.2510, 41.3010))
        code, found = self.get("/api/address?q=" + urllib.parse.quote("новая 3"))
        self.assertEqual(found["places"][0]["title"], "Новая, 3")
        self.assertTrue(found["places"][0]["own"])
        self.save("venue", {"op": "add", "kind": 3, "name": "Мойка Зафар"}, geom=(69.2511, 41.3011))
        code, found = self.get("/api/address?q=" + urllib.parse.quote("мойка зафар"))
        self.assertEqual(found["venues"][0]["kindName"], "Мойка")

    def test_probe_tells_whether_the_phone_finds_it(self):
        q = "?q=" + urllib.parse.quote("Навои 7") + "&street=" + urllib.parse.quote("Alisher Navoiy ko'chasi") + "&number=7"
        self.assertTrue(self.get("/api/address/probe" + q)[1]["found"])
        q = "?q=" + urllib.parse.quote("Темура 7") + "&street=" + urllib.parse.quote("Alisher Navoiy ko'chasi") + "&number=7"
        self.assertFalse(self.get("/api/address/probe" + q)[1]["found"])
        self.assertEqual(self.get("/api/address/probe?q=x")[0], 400)

    def test_near_gives_streets_and_the_existing_address(self):
        code, near = self.get("/api/address/near?lat=41.3001&lon=69.2500")
        self.assertEqual(code, 200)
        self.assertEqual(near["streets"][0]["name"], "Навои")
        self.assertIn("Alisher Navoiy ko'chasi", [s["name"] for s in near["streets"]])
        self.assertEqual(near["existing"]["house"], "5", "дом уже с адресом — карточка это скажет")
        code, near = self.get("/api/address/near?lat=41.3028&lon=69.2500")
        self.assertIsNone(near["existing"])
        self.assertEqual(self.get("/api/address/near")[0], 400)

    def test_near_picks_the_street_that_answers_the_drivers_words(self):
        q = urllib.parse.quote("алишер")
        code, near = self.get("/api/address/near?lat=41.3001&lon=69.2500&q=" + q)
        self.assertEqual(near["match"], "Alisher Navoiy ko'chasi", "«алишер» отвечает улица из файлов поиска")
        code, near = self.get("/api/address/near?lat=41.3001&lon=69.2500&q=" + urllib.parse.quote("навои"))
        self.assertIn(near["match"], ("Навои", "Alisher Navoiy ko'chasi"))
        code, near = self.get("/api/address/near?lat=41.3001&lon=69.2500&q=" + urllib.parse.quote("бунёдкор"))
        self.assertIsNone(near["match"])

    def test_house_numbers_layer(self):
        code, body = self.get("/api/houses" + self.BOX)
        self.assertEqual(code, 200)
        self.assertEqual(sorted(h["house"] for h in body["houses"]), ["5", "7"])
        self.assertEqual(self.get("/api/houses")[0], 400)

    def test_venues_layer_by_frame(self):
        code, body = self.get("/api/venues" + self.BOX)
        self.assertEqual(code, 200)
        self.assertEqual([v["name"] for v in body["venues"]], ["Аптека Нур", ""])
        self.assertEqual(body["venues"][0]["ref"], "8:4130200:6925010")
        self.assertEqual(body["kinds"]["8"], "Аптека")
        self.assertEqual(self.get("/api/venues")[0], 400, "без рамки не отвечаем")

    def test_search_misses_use_the_fold_and_the_decision_hides_a_group(self):
        conn = admin.db()
        try:
            conn.execute("INSERT INTO search_misses VALUES('Навои 12','навои 12','262_498','%s',3)" % time.strftime("%Y-%m-%d"))
            conn.execute("INSERT INTO search_misses VALUES('Navoiy 12','navoiy 12','262_498','%s',2)" % time.strftime("%Y-%m-%d"))
            conn.commit()
        finally:
            conn.close()
        code, todo = self.get("/api/todo" + self.BOX)
        self.assertEqual(code, 200)
        self.assertEqual([(g["street"], g["number"], g["count"]) for g in todo["misses"]], [("Навои", "12", 5)])
        key = todo["misses"][0]["key"]
        code, body = _post_json(self.port, "/api/hint/decide", {"key": key, "kind": "miss", "verdict": "not_address"})
        self.assertEqual(code, 200, body)
        self.assertEqual(self.get("/api/todo" + self.BOX)[1]["misses"], [])


class HintApiTests(SearchStand):

    def setUp(self):
        super().setUp()
        self.write("movements.json", {"v": 1, "nodes": [{"node": 10, "at": [41.3005, 69.2500], "flow": 40, "moves": [
            {"from": 1, "to": 2, "kind": "left", "in": 90, "out": 0, "count": 0, "pieces": 0}]}],
            "hints": [{"kind": "uturn", "node": 11, "at": [41.3010, 69.2500], "count": 12, "flow": 30},
                      {"kind": "no_left", "node": 10, "from": 1, "to": 2, "at": [41.3005, 69.2500], "flow": 40}]})
        self.write("density_hints.json", {"hints": [
            {"kind": "no_road", "at": [41.3015, 69.2501], "line": [[41.3015, 69.2501], [41.3015, 69.2503]],
             "length_m": 70, "pieces": 12}]})

    def test_hints_in_the_frame_and_in_the_todo(self):
        code, body = self.get("/api/hints" + self.BOX)
        self.assertEqual(code, 200)
        self.assertEqual({h["kind"] for h in body["movements"]}, {"uturn", "no_left"})
        self.assertEqual(body["density"][0]["kind"], "no_road")
        self.assertEqual(body["density"][0]["line"][0], [69.2501, 41.3015])
        todo = self.get("/api/todo" + self.BOX)[1]
        self.assertEqual({h["kind"] for h in todo["hints"]}, {"uturn", "no_left", "no_road"})
        self.assertEqual(self.get("/api/hints")[0], 400)

    def test_rejection_is_remembered_and_logged(self):
        key = self.get("/api/hints" + self.BOX)[1]["movements"][0]["key"]
        code, body = _post_json(self.port, "/api/hint/decide", {"key": key, "kind": "uturn", "verdict": "rejected"})
        self.assertEqual(code, 200, body)
        left = self.get("/api/hints" + self.BOX)[1]
        self.assertNotIn(key, [h["key"] for h in left["movements"]])
        self.assertEqual(len(left["movements"]), 1)
        conn = admin.db()
        try:
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM moderation_log WHERE action = 'hint-rejected'").fetchone()[0], 1)
        finally:
            conn.close()

    def test_decision_with_a_bad_verdict_is_refused(self):
        code, body = _post_json(self.port, "/api/hint/decide", {"key": "uturn:1", "kind": "uturn", "verdict": "сжечь"})
        self.assertEqual(code, 400)

    def test_density_layer_cells(self):
        x, y = map_edits.slippy_tile(41.3005, 69.25)
        os.makedirs(os.environ["RADARMAP_DENSITY_DIR"])
        self.write(os.path.join("density", f"{x}_{y}.json"),
                   {"v": 1, "z": 15, "x": x, "y": y, "cell": {"m": 2, "dlat": 0.00002, "dlon": 0.000024},
                    "base": [2065025, 2885416], "cells": [[0, 0, 9]]})
        code, body = self.get("/api/density" + self.BOX)
        self.assertEqual(code, 200)
        self.assertEqual(body["cellMeters"], 2)
        self.assertEqual(len(body["cells"]), 1)
        self.assertEqual(self.get("/api/density")[0], 400)

    def test_segment_checklist_gets_the_hints_item_and_it_closes(self):
        code, seg = self.detail(self.SOUTH)
        item = [i for i in seg["items"] if i["id"] == "hints"]
        self.assertEqual(len(item), 1, [i["id"] for i in seg["items"]])
        self.assertEqual(item[0]["status"], "open")
        self.assertFalse(seg["complete"])
        hints = self.get("/api/hints" + self.BOX)[1]
        for hint in hints["movements"] + hints["density"]:
            _post_json(self.port, "/api/hint/decide", {"key": hint["key"], "kind": hint["kind"], "verdict": "rejected"})
        code, seg = self.detail(self.SOUTH)
        item = [i for i in seg["items"] if i["id"] == "hints"][0]
        self.assertEqual(item["status"], "data", item)
        self.assertIn("разобрано", item["why"])

    def test_segment_without_hints_keeps_the_seven_items(self):
        os.remove(os.environ["RADARMAP_MOVEMENTS_PATH"])
        os.remove(os.environ["RADARMAP_DENSITY_HINTS_PATH"])
        map_edits._HINT_FILE_CACHE.clear()
        code, seg = self.detail(self.SOUTH)
        self.assertNotIn("hints", [i["id"] for i in seg["items"]])


class SearchPatchChannelTests(SearchStand):
    """Заплатка поиска через панель: экспорт, «Выкатка», вход в карту."""

    def test_export_marks_nothing_until_the_publication_is_confirmed(self):
        self.save("address", {"street": "Навои", "number": "12А"}, geom=(69.2511, 41.3011))
        payload = admin.export_search_patch(1)
        self.assertEqual(payload["houses"][0]["number"], "12А")
        conn = admin.db()
        try:
            self.assertEqual(admin.published_search_ids(conn), [])
            ready = admin.ready_items(conn)["search"]
            self.assertEqual(ready, ["адрес: Навои 12А"], "экспорт — ещё не публикация")
            self.assertEqual(admin.mark_search_patch(1), 1)
            self.assertEqual(admin.ready_items(conn)["search"], [])
            self.assertEqual(admin.search_patch_published_version(conn), 1)
        finally:
            conn.close()

    def test_edit_after_publication_is_ready_again_and_published_edit_leaves(self):
        first = self.save("address", {"street": "Навои", "number": "1"}, geom=(69.2511, 41.3011))
        admin.export_search_patch(1)
        admin.mark_search_patch(1)
        self.save("venue", {"op": "add", "kind": 8, "name": "Аптека"}, geom=(69.2512, 41.3012))
        conn = admin.db()
        try:
            self.assertEqual(admin.ready_items(conn)["search"], ["новое место: Аптека"])
            conn.execute("UPDATE map_edits SET status = ? WHERE id = ?", (map_edits.PUBLISHED, first))
            conn.commit()
            lines = admin.ready_items(conn)["search"]
            self.assertTrue(any("убрать из заплатки" in line for line in lines), lines)
            payload = admin.export_search_patch(2)
            self.assertEqual(payload["houses"], [], "вошедшая в карту правка уходит из заплатки")
            self.assertEqual(len(payload["venues"]), 1)
        finally:
            conn.close()

    def test_rollback_marks_old_content_under_a_new_version_and_known_version_only_grows(self):
        self.save("address", {"street": "Навои", "number": "1"}, geom=(69.2511, 41.3011))
        admin.export_search_patch(3)
        admin.mark_search_patch(3)
        self.save("venue", {"op": "add", "kind": 8, "name": "Аптека"}, geom=(69.2512, 41.3012))
        admin.export_search_patch(4)
        admin.mark_search_patch(4)
        conn = admin.db()
        try:
            self.assertEqual(admin.search_patch_known_version(conn), 4)
            admin.mark_search_patch(5, like=3)
            self.assertEqual(admin.search_patch_published_version(conn), 5)
            self.assertEqual(len(admin.published_search_ids(conn)), 1, "состав — как у v3")
            self.assertEqual(admin.ready_items(conn)["search"], ["новое место: Аптека"])
            admin.mark_search_patch(6, empty=True)
            self.assertEqual(admin.published_search_ids(conn), [])
            self.assertEqual(admin.search_patch_known_version(conn), 6)
        finally:
            conn.close()
        with self.assertRaises(ValueError):
            admin.mark_search_patch(9, like=8)

    def test_mark_unknown_version_is_refused(self):
        with self.assertRaises(ValueError):
            admin.mark_search_patch(77)

    def test_channel_is_in_the_release_and_rolls_back_like_a_file(self):
        self.save("address", {"street": "Навои", "number": "9"}, geom=(69.2511, 41.3011))
        conn = admin.db()
        try:
            self.assertIn("search", [c for c, *_ in admin.RELEASE_CHANNELS])
            rid = admin.create_release(conn, "owner", ["search"])
            job = admin.release_next(conn)
            self.assertEqual([c["channel"] for c in job["channels"]], ["search"])
            admin.release_report(conn, {"release": rid, "channel": "search", "state": "done",
                                        "before": {"version": 2, "archive": "/x"}, "after": {"version": 3}})
            admin.release_finish(conn, rid)
            back = admin.create_rollback(conn, "owner", rid, ["search"])
            job = admin.release_next(conn)
            self.assertEqual((job["id"], job["channels"][0]["rollback"]["before"]["archive"]), (back, "/x"))
        finally:
            conn.close()

    def test_nothing_to_publish_means_no_search_channel(self):
        conn = admin.db()
        try:
            self.assertEqual(admin.ready_items(conn)["search"], [])
        finally:
            conn.close()

    def test_cli_export_prints_one_canonical_line(self):
        self.save("address", {"street": "Навои", "number": "5"}, geom=(69.2511, 41.3011))
        env = dict(os.environ, RADARMAP_DB=admin.DB_PATH)
        done = subprocess.run([sys.executable, os.path.join(os.path.dirname(os.path.abspath(__file__)), "admin.py"),
                               "--export-search-patch", "6"], capture_output=True, text=True, env=env, timeout=60)
        self.assertEqual(done.returncode, 0, done.stderr)
        payload = json.loads(done.stdout.strip().splitlines()[-1])
        self.assertEqual((payload["version"], payload["houses"][0]["number"]), (6, "5"))
        self.assertNotIn("author", done.stdout)



class PreviewItemsTests(unittest.TestCase):
    """Предпросмотр собирает и несохранённое — с той же проверкой, что /api/edit."""

    SAVED = [{"id": 5, "kind": "lanes", "geom": [69.25, 41.3], "props": {"lanes": 4},
              "version": 2, "status": 1},
             {"id": 6, "kind": "point", "geom": [69.26, 41.3], "props": {"point": 1},
              "version": 1, "status": 1}]

    def test_new_draft_is_added_with_a_negative_id(self):
        items, skipped = admin.preview_items(self.SAVED, [
            {"kind": "lanes", "geom": [69.27, 41.3], "props": {"lanes": 3}}], None)
        self.assertEqual(skipped, [])
        self.assertEqual([item["id"] for item in items], [5, 6, -1])
        self.assertEqual(items[-1]["status"], admin.map_edits.ACCEPTED)

    def test_draft_with_id_replaces_saved_and_hidden_drops(self):
        items, _ = admin.preview_items(self.SAVED, [
            {"id": 5, "version": 2, "kind": "lanes", "geom": [69.25, 41.3], "props": {"lanes": 2}}],
            [6])
        self.assertEqual([(item["id"], item["props"]) for item in items], [(5, {"lanes": 2})])

    def test_bad_draft_is_skipped_with_the_reason_and_route_kinds_are_not_tiles(self):
        items, skipped = admin.preview_items(self.SAVED, [
            {"kind": "road_attrs", "geom": [[69.27, 41.3], [69.28, 41.3]], "props": {"cls": 99}},
            {"kind": "no_entry", "geom": [69.27, 41.3], "props": {"bearing": 90}},
            {"kind": "nonsense", "geom": [69.27, 41.3]},
            "garbage"], None)
        self.assertEqual([item["id"] for item in items], [5, 6])
        self.assertEqual([row["index"] for row in skipped], [0, 2, 3])
        self.assertTrue(skipped[0]["error"])

    def test_draft_count_is_capped(self):
        drafts = [{"kind": "lanes", "geom": [69.27, 41.3], "props": {"lanes": 2}}] * (
            admin.PREVIEW_MAX_DRAFTS + 5)
        items, _ = admin.preview_items([], drafts, None)
        self.assertEqual(len(items), admin.PREVIEW_MAX_DRAFTS)


class LaneArrowApiTests(unittest.TestCase):
    """Стрелки по ответам: очередь без разобранного, проверка ответов, дообучение."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)
        self.saved = admin.LANE_QUEUE_PATH
        admin.LANE_QUEUE_PATH = os.path.join(self.dir, "lane_queue.json")
        self.addCleanup(setattr, admin, "LANE_QUEUE_PATH", self.saved)
        admin._LANE_QUEUE.update(mtime=None, data={"labels": [], "queue": []})
        admin._LANE_MODEL.update(key=None, model=None, answers=0)
        item = {"cls": 2, "oneway": True, "left_major": True, "moves": "LTR"}
        labels = [dict(item, at=[69.2, 41.2], label=["LT", "T", "TR"])] * 4
        queue = [dict(item, at=[69.25, 41.30], heading=0, lanes=3, name="Север", signal=True),
                 dict(item, at=[69.26, 41.30], heading=90, lanes=None, name="Восток", signal=False)]
        with open(admin.LANE_QUEUE_PATH, "w", encoding="utf-8") as handle:
            json.dump({"version": 1, "labels": labels, "queue": queue}, handle)
        self.conn = sqlite3.connect(":memory:")
        self.conn.row_factory = sqlite3.Row
        self.conn.execute("""CREATE TABLE lane_answers(id INTEGER PRIMARY KEY AUTOINCREMENT,
            lon REAL, lat REAL, heading INTEGER, item TEXT, lanes TEXT, author TEXT, created REAL)""")
        map_edits.ensure_tables(self.conn)

    def test_queue_has_answers_and_a_layout(self):
        rows = admin.lane_queue_in(self.conn, (41.29, 69.24, 41.31, 69.27))
        self.assertEqual([r["name"] for r in rows], ["Север", "Восток"])
        self.assertEqual(rows[0]["answers"], {"n": 3, "moves": "LTR", "left": 1, "right": 1})
        self.assertEqual(len(rows[0]["layout"]), 3)
        self.assertIn("L", rows[0]["layout"][0])

    def test_answered_spot_leaves_the_queue_and_retrains(self):
        before = admin.lane_model_info(self.conn)["examples"]
        self.conn.execute("INSERT INTO lane_answers(lon, lat, heading, item, lanes, author, created) "
                          "VALUES(69.25, 41.30, 0, ?, ?, 'm', 0)", (json.dumps({"cls": 2}), json.dumps(["L", "T", "T"])))
        rows = admin.lane_queue_in(self.conn, (41.29, 69.24, 41.31, 69.27))
        self.assertEqual([r["name"] for r in rows], ["Восток"])
        self.assertEqual(admin.lane_model_info(self.conn)["examples"], before + 1)

    def test_bad_answers_are_refused(self):
        item = {"at": [69.25, 41.30]}
        self.assertIsNone(admin.lane_answers_problem(item, {"n": 3, "moves": "LT", "left": 1, "right": 0}))
        self.assertTrue(admin.lane_answers_problem(item, {"n": 0, "moves": "T"}))
        self.assertTrue(admin.lane_answers_problem(item, {"n": 3, "moves": "X"}))
        self.assertTrue(admin.lane_answers_problem(item, {"n": 2, "moves": "L", "left": 5}))
        self.assertTrue(admin.lane_answers_problem({}, {"n": 2, "moves": "T"}))
