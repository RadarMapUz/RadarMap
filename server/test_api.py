#!/usr/bin/env python3
"""Тесты RadarMap API: поднимаем настоящий сервер на случайном порту с временной
БД и ходим в него HTTP-клиентом stdlib. Запуск: python3 server/test_api.py
"""
import hashlib
import json
import math
import os
import re
import shutil
import sqlite3
import tempfile
import threading
import time
import unittest
from unittest import mock
import urllib.request
import urllib.error
from http.server import ThreadingHTTPServer

import api
import telegram_bot


def _call(port, method, path, payload=None, ip=None):
    """ip — имитация X-Forwarded-For: в проде его ставит nginx ($remote_addr),
    здесь мы сами играем роль nginx и подставляем «адрес клиента»."""
    url = f"http://127.0.0.1:{port}{path}"
    data = json.dumps(payload).encode() if payload is not None else None
    headers = {"Content-Type": "application/json"}
    if ip:
        headers["X-Forwarded-For"] = ip
    req = urllib.request.Request(url, data=data, method=method, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=5) as resp:
            return resp.status, json.loads(resp.read())
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read())


def _get_raw(port, path, etag=None):
    """GET с заголовками ответа: 304 без тела проверить через _call нельзя."""
    req = urllib.request.Request(f"http://127.0.0.1:{port}{path}", method="GET")
    if etag:
        req.add_header("If-None-Match", etag)
    try:
        with urllib.request.urlopen(req, timeout=5) as resp:
            return resp.status, dict(resp.headers), resp.read()
    except urllib.error.HTTPError as e:
        return e.code, dict(e.headers), e.read()


class ServerTestBase(unittest.TestCase):
    """Настоящий сервер на случайном порту с временными базами."""
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.NamedTemporaryFile(suffix=".db", delete=False)
        api.DB_PATH = cls.tmp.name
        api.init_db()      # схема, миграции и индексы — один раз, как в проде
        cls.traffic_tmp = tempfile.NamedTemporaryFile(suffix=".db", delete=False)
        api.TRAFFIC_DB_PATH = cls.traffic_tmp.name
        api.init_traffic_db()
        # Конфиг бота (имя для подсказки Telegram на странице близкого) —
        # несуществующий файл: тесты не читают ничего из /opt/radarmap.
        api.ETA_BOT_CONFIG = os.path.join(tempfile.gettempdir(), "radarmap-no-bot-%d.conf" % os.getpid())
        api._eta_bot.update(checked=None, username=None)
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), api.Handler)
        cls.port = cls.server.server_address[1]
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()

    def setUp(self):
        # Чистка идёт своим потоком (api.start_maintenance): начатая прошлым
        # тестом не должна удалять строки этого.
        api.wait_maintenance()
        conn = sqlite3.connect(api.DB_PATH)
        for table in ("reports", "votes", "metrics", "camera_reports", "feedback",
                      "usage_stats", "blocked", "cng", "search_misses"):
            conn.execute(f"DELETE FROM {table}")
        conn.commit()
        conn.close()
        conn = sqlite3.connect(api.TRAFFIC_DB_PATH)
        conn.execute("DELETE FROM traffic_pieces")
        conn.execute("DELETE FROM traffic_seen")
        conn.commit()
        conn.close()
        with api._ip_lock:
            api._ip_counters.clear()
        with api._cleanup_lock:
            api._last_cleanup = 0.0
        # Мемо ответа /api/mobile переживает удаление строк напрямую из базы:
        # версию оно бампает только на запись через API.
        with api._mobile_lock:
            api._mobile_cache = None
            api._road_cache = None


class APITest(ServerTestBase):
    # --- дешёвый опрос: ETag и 304 ---

    def test_unchanged_list_answers_304_without_body(self):
        """Ради этого всё и делалось: телефон в поездке спрашивает часто, а
        платит за ответ только когда есть новости."""
        _call(self.port, "POST", "/api/report",
              {"lat": 41.31, "lon": 69.25, "device": "me"})
        status, headers, body = _get_raw(self.port, "/api/mobile")
        self.assertEqual(status, 200)
        etag = headers.get("ETag")
        self.assertTrue(etag, "ответ обязан нести отпечаток")
        again, headers2, body2 = _get_raw(self.port, "/api/mobile", etag=etag)
        self.assertEqual(again, 304, "список не менялся, а сервер прислал тело")
        self.assertEqual(body2, b"")
        self.assertEqual(headers2.get("ETag"), etag)

    def test_new_report_changes_the_etag(self):
        _, _headers, _body = _get_raw(self.port, "/api/mobile")
        first = _headers.get("ETag")
        _call(self.port, "POST", "/api/report",
              {"lat": 41.31, "lon": 69.25, "device": "me"})
        status, headers, _ = _get_raw(self.port, "/api/mobile", etag=first)
        self.assertEqual(status, 200, "появилась отметка, а телефону сказали 304")
        self.assertNotEqual(headers.get("ETag"), first)

    def test_memo_does_not_hide_a_fresh_report(self):
        """Мемо живёт секунду, и без сброса версии отметка, поставленная сразу
        после чужого опроса, ждала бы эту секунду — ровно того водителя, что
        едет следом, она и касается."""
        _get_raw(self.port, "/api/mobile")
        _call(self.port, "POST", "/api/report",
              {"lat": 41.32, "lon": 69.26, "device": "me"})
        _, live = _call(self.port, "GET", "/api/mobile")
        self.assertEqual(len(live["reports"]), 1)

    def test_etag_does_not_drift_while_nothing_changes(self):
        """Отпечаток считается по содержимому, а не по времени сборки: иначе
        304 не случился бы никогда."""
        _call(self.port, "POST", "/api/report",
              {"lat": 41.31, "lon": 69.25, "device": "me"})
        _, first, _ = _get_raw(self.port, "/api/mobile")
        with api._mobile_lock:
            api._mobile_cache = None      # заставляем пересобрать тело заново
        _, second, _ = _get_raw(self.port, "/api/mobile")
        self.assertEqual(first.get("ETag"), second.get("ETag"))

    def test_cache_control_forbids_silent_reuse(self):
        _, headers, _ = _get_raw(self.port, "/api/mobile")
        self.assertEqual(headers.get("Cache-Control"), "no-cache",
                         "max-age дал бы телефону право не спрашивать вовсе")

    # --- передвижные радары ---

    # --- холодный старт: испытательный срок по плотности ---

    def test_new_report_gets_full_life_while_nobody_can_confirm(self):
        """Первые недели подтверждать некому: испытательный срок убивал бы
        честную отметку просто потому, что рядом нет второго водителя."""
        api._probation_cache = (0.0, None)
        _, made = _call(self.port, "POST", "/api/report",
                        {"lat": 41.31, "lon": 69.25, "device": "first", "type": "tripod"})
        conn = sqlite3.connect(api.DB_PATH)
        created, expires = conn.execute(
            "SELECT created, expires FROM reports WHERE id = ?", (made["id"],)).fetchone()
        conn.close()
        self.assertAlmostEqual(expires - created, api.REPORT_TTLS["tripod"], delta=5)

    def test_probation_switches_on_by_itself_once_density_appears(self):
        """Флаг, который однажды поставят и забудут, — не защита. Срок
        включается сам, как только отметки ставят достаточно разных людей."""
        conn = sqlite3.connect(api.DB_PATH)
        now = time.time()
        for index in range(api.PROBATION_MIN_DEVICES):
            conn.execute("INSERT INTO reports(lat, lon, created, expires, device, type, "
                         "active) VALUES(41.0, 69.0, ?, ?, ?, 'radar', 0)",
                         (now - 3600, now - 60, "driver-%d" % index))
        conn.commit()
        conn.close()
        api._probation_cache = (0.0, None)
        _, made = _call(self.port, "POST", "/api/report",
                        {"lat": 41.5, "lon": 69.9, "device": "fresh", "type": "tripod"})
        conn = sqlite3.connect(api.DB_PATH)
        created, expires = conn.execute(
            "SELECT created, expires FROM reports WHERE id = ?", (made["id"],)).fetchone()
        conn.close()
        self.assertAlmostEqual(expires - created, api.PROBATION_TTLS["tripod"], delta=5)

    def test_old_activity_does_not_count_as_density(self):
        """Плотность — это «есть кому подтвердить СЕЙЧАС», а не «когда-то
        было оживлённо»."""
        conn = sqlite3.connect(api.DB_PATH)
        now = time.time()
        for index in range(api.PROBATION_MIN_DEVICES + 5):
            conn.execute("INSERT INTO reports(lat, lon, created, expires, device, type, "
                         "active) VALUES(41.0, 69.0, ?, ?, ?, 'radar', 0)",
                         (now - api.PROBATION_WINDOW - 86400, now - 86400, "old-%d" % index))
        conn.commit()
        conn.close()
        api._probation_cache = (0.0, None)
        _, made = _call(self.port, "POST", "/api/report",
                        {"lat": 41.5, "lon": 69.9, "device": "fresh", "type": "tripod"})
        conn = sqlite3.connect(api.DB_PATH)
        created, expires = conn.execute(
            "SELECT created, expires FROM reports WHERE id = ?", (made["id"],)).fetchone()
        conn.close()
        self.assertAlmostEqual(expires - created, api.REPORT_TTLS["tripod"], delta=5)

    def test_manual_override_wins_over_density(self):
        """Волна фейков — единственный случай, когда владельцу нужно включить
        срок руками, не дожидаясь расчёта."""
        api._probation_cache = (0.0, None)
        original = api.PROBATION_MODE
        api.PROBATION_MODE = "on"
        try:
            _, made = _call(self.port, "POST", "/api/report",
                            {"lat": 41.31, "lon": 69.25, "device": "solo", "type": "tripod"})
            conn = sqlite3.connect(api.DB_PATH)
            created, expires = conn.execute(
                "SELECT created, expires FROM reports WHERE id = ?", (made["id"],)).fetchone()
            conn.close()
            self.assertAlmostEqual(expires - created, api.PROBATION_TTLS["tripod"], delta=5)
        finally:
            api.PROBATION_MODE = original

    # --- отзыв своей отметки ---

    def test_author_cancels_own_fresh_report(self):
        """Промах пальцем должен отзываться, иначе единственный выход —
        голосовать против себя, а в одиночку это и не работает."""
        _, made = _call(self.port, "POST", "/api/report",
                        {"lat": 41.31, "lon": 69.25, "device": "me"})
        status, body = _call(self.port, "POST", "/api/report/cancel",
                             {"id": made["id"], "device": "me"})
        self.assertEqual(status, 200)
        self.assertTrue(body["ok"])
        _, live = _call(self.port, "GET", "/api/mobile")
        self.assertEqual(live["reports"], [], "отозванная отметка осталась на карте")

    def test_cancel_refuses_someone_elses_report(self):
        _, made = _call(self.port, "POST", "/api/report",
                        {"lat": 41.31, "lon": 69.25, "device": "me"})
        status, _body = _call(self.port, "POST", "/api/report/cancel",
                              {"id": made["id"], "device": "stranger"})
        self.assertEqual(status, 403, "чужую отметку снимать нельзя")
        _, live = _call(self.port, "GET", "/api/mobile")
        self.assertEqual(len(live["reports"]), 1)

    def test_cancel_refuses_after_someone_confirmed(self):
        """Право автора кончается там, где начинается чужое доверие: точку,
        которую подтвердил другой водитель, снимает кворум, а не автор."""
        _, made = _call(self.port, "POST", "/api/report",
                        {"lat": 41.31, "lon": 69.25, "device": "me"})
        _call(self.port, "POST", "/api/vote",
              {"id": made["id"], "device": "other", "value": 1}, ip="10.1.1.1")
        status, _body = _call(self.port, "POST", "/api/report/cancel",
                              {"id": made["id"], "device": "me"})
        self.assertEqual(status, 409)

    def test_cancel_is_idempotent_on_already_dead_report(self):
        """Повтор после обрыва сети не должен выглядеть ошибкой: результат
        ровно тот, которого просили."""
        _, made = _call(self.port, "POST", "/api/report",
                        {"lat": 41.31, "lon": 69.25, "device": "me"})
        _call(self.port, "POST", "/api/report/cancel", {"id": made["id"], "device": "me"})
        status, body = _call(self.port, "POST", "/api/report/cancel",
                             {"id": made["id"], "device": "me"})
        self.assertEqual(status, 200)
        self.assertTrue(body.get("already"))

    def test_cancel_refuses_stale_report(self):
        _, made = _call(self.port, "POST", "/api/report",
                        {"lat": 41.31, "lon": 69.25, "device": "me"})
        conn = sqlite3.connect(api.DB_PATH)
        conn.execute("UPDATE reports SET created = ? WHERE id = ?",
                     (time.time() - api.CANCEL_WINDOW - 60, made["id"]))
        conn.commit()
        conn.close()
        status, _body = _call(self.port, "POST", "/api/report/cancel",
                              {"id": made["id"], "device": "me"})
        self.assertEqual(status, 409, "через час это уже не промах пальцем")

    # --- теневой бан ---

    def test_blocked_source_gets_normal_answer_but_empty_map(self):
        """Заблокированный не должен узнать, что он заблокирован: иначе он
        подбирает обход вместо того, чтобы бросить."""
        conn = sqlite3.connect(api.DB_PATH)
        conn.execute("INSERT INTO blocked(kind, value, until, note, created) "
                     "VALUES('ip', '10.9.9.9', ?, 'спам', ?)",
                     (time.time() + 3600, time.time()))
        conn.commit()
        conn.close()
        status, body = _call(self.port, "POST", "/api/report",
                             {"lat": 41.31, "lon": 69.25, "device": "spammer"},
                             ip="10.9.9.9")
        self.assertEqual(status, 200, "ответ обязан быть обычным")
        self.assertIn("id", body)
        _, live = _call(self.port, "GET", "/api/mobile")
        self.assertEqual(live["reports"], [], "отметка заблокированного попала на карту")

    def test_block_by_device_survives_new_network(self):
        conn = sqlite3.connect(api.DB_PATH)
        conn.execute("INSERT INTO blocked(kind, value, until, note, created) "
                     "VALUES('device', 'badguy', ?, '', ?)",
                     (time.time() + 3600, time.time()))
        conn.commit()
        conn.close()
        _call(self.port, "POST", "/api/report",
              {"lat": 41.31, "lon": 69.25, "device": "badguy"}, ip="10.5.5.5")
        _, live = _call(self.port, "GET", "/api/mobile")
        self.assertEqual(live["reports"], [])

    def test_expired_block_lets_reports_through(self):
        conn = sqlite3.connect(api.DB_PATH)
        conn.execute("INSERT INTO blocked(kind, value, until, note, created) "
                     "VALUES('ip', '10.9.9.9', ?, '', ?)",
                     (time.time() - 60, time.time() - 3600))
        conn.commit()
        conn.close()
        _call(self.port, "POST", "/api/report",
              {"lat": 41.31, "lon": 69.25, "device": "reformed"}, ip="10.9.9.9")
        _, live = _call(self.port, "GET", "/api/mobile")
        self.assertEqual(len(live["reports"]), 1, "срок блокировки истёк — отметка должна жить")

    # --- радиус слияния по классу дороги ---

    def test_two_tripods_on_a_highway_stay_two_points(self):
        """250 м на трассе — две разные засады. Раньше вторая молча
        засчитывалась подтверждением первой."""
        _call(self.port, "POST", "/api/report",
              {"lat": 41.0, "lon": 65.0, "device": "a", "type": "tripod",
               "cls": "residential"})
        status, body = _call(self.port, "POST", "/api/report",
                             {"lat": 41.00225, "lon": 65.0, "device": "b",
                              "type": "tripod", "cls": "residential"})
        self.assertFalse(body["merged"], "в квартале 250 м — разные точки")

    def test_same_spot_on_a_highway_still_merges(self):
        """250 м вдоль хода на трассе (курс известен) — та же тренога."""
        _call(self.port, "POST", "/api/report",
              {"lat": 41.0, "lon": 65.0, "device": "a", "type": "tripod",
               "cls": "motorway", "course": 0})
        _, body = _call(self.port, "POST", "/api/report",
                        {"lat": 41.00225, "lon": 65.0, "device": "b",
                         "type": "tripod", "cls": "motorway", "course": 0})
        self.assertTrue(body["merged"], "250 м на трассе — та же тренога")

    def test_without_course_the_circle_is_conservative(self):
        """Без курса не отличить «дальше по ходу» от «соседней улицы»: 250 м —
        две точки, 120 м — одна (82, MERGE_NO_COURSE_METERS)."""
        _call(self.port, "POST", "/api/report",
              {"lat": 41.0, "lon": 65.0, "device": "a"})
        _, far = _call(self.port, "POST", "/api/report",
                       {"lat": 41.00225, "lon": 65.0, "device": "b"})
        self.assertFalse(far["merged"])
        _, near = _call(self.port, "POST", "/api/report",
                        {"lat": 41.00108, "lon": 65.0, "device": "c"})
        self.assertTrue(near["merged"])

    # --- причина закрытия (для метрик качества) ---

    def test_closed_reason_records_who_ended_the_report(self):
        """Без причины «доля подтверждённых» и «доля снесённых» неотличимы:
        в таблице видно только active = 0."""
        _, mine = _call(self.port, "POST", "/api/report",
                        {"lat": 41.31, "lon": 69.25, "device": "me"})
        _call(self.port, "POST", "/api/report/cancel", {"id": mine["id"], "device": "me"})
        _, other = _call(self.port, "POST", "/api/report",
                         {"lat": 41.5, "lon": 69.9, "device": "creator", "type": "post"})
        for i, device in enumerate(("h1", "h2", "h3")):
            _call(self.port, "POST", "/api/vote",
                  {"id": other["id"], "device": device, "value": -1}, ip=f"10.0.0.{i + 1}")
        conn = sqlite3.connect(api.DB_PATH)
        reasons = dict(conn.execute("SELECT id, closed FROM reports").fetchall())
        conn.close()
        self.assertEqual(reasons[mine["id"]], "author")
        self.assertEqual(reasons[other["id"]], "quorum")

    def test_misplaced_vote_is_kept_apart_for_the_moderator(self):
        """«Стоит не там» — не «радара нет»: точка в двухстах метрах всё равно
        предупреждает, гасить её мгновенно нельзя, но модератор обязан видеть
        именно этот сигнал."""
        _, made = _call(self.port, "POST", "/api/report",
                        {"lat": 41.31, "lon": 69.25, "device": "creator"})
        status, body = _call(self.port, "POST", "/api/vote",
                             {"id": made["id"], "device": "driver", "value": -1,
                              "kind": "misplaced"}, ip="10.2.2.2")
        self.assertEqual(status, 200)
        self.assertTrue(body["active"], "один голос не гасит отметку")
        conn = sqlite3.connect(api.DB_PATH)
        kind = conn.execute("SELECT kind FROM votes WHERE report_id = ?",
                            (made["id"],)).fetchone()[0]
        conn.close()
        self.assertEqual(kind, "misplaced")


    def test_report_and_merge_then_vote_keeps_confirmations(self):
        """Главный сценарий: merge-подтверждения должны переживать дизлайк."""
        _, first = _call(self.port, "POST", "/api/report",
                         {"lat": 41.31, "lon": 69.25, "device": "creator"})
        rid = first["id"]
        for device in ("a", "b", "c"):  # три водителя подтверждают той же точкой
            status, body = _call(self.port, "POST", "/api/report",
                                 {"lat": 41.3101, "lon": 69.2501, "device": device})
            self.assertTrue(body["merged"], "300 м — должно слиться")
        status, body = _call(self.port, "POST", "/api/vote",
                             {"id": rid, "device": "hater", "value": -1})
        self.assertEqual(status, 200)
        self.assertEqual(body["up"], 3, "merge-подтверждения потерялись при пересчёте")
        self.assertTrue(body["active"], "3 подтверждения против 1 дизлайка — отметка жива")

    def test_three_dislikes_hide_unconfirmed(self):
        """Кворум скрытия — у поста и прочих; радар и тренога уходят раньше (82)."""
        _, first = _call(self.port, "POST", "/api/report",
                         {"lat": 41.31, "lon": 69.25, "device": "creator", "type": "post"})
        rid = first["id"]
        for i, device in enumerate(("h1", "h2", "h3")):
            status, body = _call(self.port, "POST", "/api/vote",
                                 {"id": rid, "device": device, "value": -1},
                                 ip=f"10.0.0.{i + 1}")
        self.assertFalse(body["active"], "3 дизлайка с разных адресов должны скрыть")

    def test_dislikes_from_one_ip_do_not_hide(self):
        """Три свежих UUID с ОДНОГО адреса — это один недовольный, а не кворум:
        раньше так снималась с карты любая чужая отметка."""
        _, first = _call(self.port, "POST", "/api/report",
                         {"lat": 41.31, "lon": 69.25, "device": "creator"})
        rid = first["id"]
        for device in ("h1", "h2", "h3"):
            status, body = _call(self.port, "POST", "/api/vote",
                                 {"id": rid, "device": device, "value": -1},
                                 ip="10.9.9.9")
        self.assertTrue(body["active"], "ротация UUID с одного IP не должна скрывать")

    def test_vote_ip_daily_cap(self):
        _, first = _call(self.port, "POST", "/api/report",
                         {"lat": 41.31, "lon": 69.25, "device": "creator"})
        rid = first["id"]
        for i in range(api.IP_DAILY_CAPS["vote"]):
            _call(self.port, "POST", "/api/vote",
                  {"id": rid, "device": f"v{i}", "value": 1}, ip="10.1.1.1")
        status, _ = _call(self.port, "POST", "/api/vote",
                          {"id": rid, "device": "extra", "value": 1}, ip="10.1.1.1")
        self.assertEqual(status, 429, "кап голосов по IP не сработал")
        status, _ = _call(self.port, "POST", "/api/vote",
                          {"id": rid, "device": "other", "value": 1}, ip="10.1.1.2")
        self.assertEqual(status, 200, "чужой IP не должен страдать от чужого капа")

    def test_report_types_ttl_and_no_cross_merge(self):
        """ДТП живёт час; пост рядом с радаром не сливается (разные сущности)."""
        import time as t
        now = t.time()
        _, accident = _call(self.port, "POST", "/api/report",
                            {"lat": 41.4, "lon": 69.4, "device": "a", "type": "accident"})
        conn = sqlite3.connect(api.DB_PATH)
        expires, rtype = conn.execute("SELECT expires, type FROM reports WHERE id = ?",
                                      (accident["id"],)).fetchone()
        conn.close()
        self.assertEqual(rtype, "accident")
        self.assertLess(expires - now, 3700, "ДТП должно жить ~час")
        status, post = _call(self.port, "POST", "/api/report",
                             {"lat": 41.4001, "lon": 69.4001, "device": "b", "type": "post"})
        self.assertFalse(post["merged"], "пост не должен сливаться с ДТП рядом")

    def test_queued_report_lives_from_when_it_was_marked(self):
        """Отметка из очереди телефона (не было связи) — срок от момента,
        когда её поставили (S25); вздорный возраст не принимается."""
        import time as t
        now = t.time()
        _, fresh = _call(self.port, "POST", "/api/report",
                         {"lat": 41.45, "lon": 69.45, "device": "q1", "type": "tripod"})
        _, late = _call(self.port, "POST", "/api/report",
                        {"lat": 41.55, "lon": 69.55, "device": "q2", "type": "tripod", "age": 2400})
        _, silly = _call(self.port, "POST", "/api/report",
                         {"lat": 41.65, "lon": 69.65, "device": "q3", "type": "tripod", "age": "много"})
        conn = sqlite3.connect(api.DB_PATH)
        exp = {rid: conn.execute("SELECT expires FROM reports WHERE id = ?", (rid,)).fetchone()[0]
               for rid in (fresh["id"], late["id"], silly["id"])}
        conn.close()
        self.assertAlmostEqual(exp[fresh["id"]] - exp[late["id"]], 2400, delta=5)
        self.assertGreater(exp[late["id"]], now, "но ещё жива")
        self.assertAlmostEqual(exp[silly["id"]], exp[fresh["id"]], delta=5)

    def test_report_bad_type(self):
        status, _ = _call(self.port, "POST", "/api/report",
                          {"lat": 41.4, "lon": 69.4, "device": "x", "type": "ufo"})
        self.assertEqual(status, 400)

    def test_report_out_of_bounds(self):
        status, _ = _call(self.port, "POST", "/api/report",
                          {"lat": 55.75, "lon": 37.61, "device": "moscow"})
        self.assertEqual(status, 400)

    def test_vote_rejects_huge_id(self):
        """1e100 раньше ронял SQLite OverflowError — теперь чистый 400."""
        status, _ = _call(self.port, "POST", "/api/vote",
                          {"id": 10**100, "device": "x", "value": 1})
        self.assertEqual(status, 400)

    def test_report_rate_limit_120s(self):
        _call(self.port, "POST", "/api/report", {"lat": 41.31, "lon": 69.25, "device": "d"})
        status, _ = _call(self.port, "POST", "/api/report",
                          {"lat": 42.0, "lon": 70.0, "device": "d"})
        self.assertEqual(status, 429, "вторая отметка раньше 120 с")

    def test_mobile_purges_orphan_votes(self):
        conn = sqlite3.connect(api.DB_PATH)
        conn.execute("INSERT INTO votes(report_id, device, value, ts) VALUES(999, 'x', 1, 0)")
        conn.commit(); conn.close()
        _call(self.port, "GET", "/api/mobile")
        api.wait_maintenance()
        conn = sqlite3.connect(api.DB_PATH)
        left = conn.execute("SELECT COUNT(*) FROM votes").fetchone()[0]
        conn.close()
        self.assertEqual(left, 0, "голоса-сироты должны чиститься")

    # --- жизненный цикл доверия ---

    def _expires(self, rid):
        conn = sqlite3.connect(api.DB_PATH)
        expires = conn.execute("SELECT expires FROM reports WHERE id = ?",
                               (rid,)).fetchone()[0]
        conn.close()
        return expires

    def _feed_report(self, rid):
        _, feed = _call(self.port, "GET", "/api/mobile")
        return next(r for r in feed["reports"] if r["id"] == rid)

    def _seed_density(self):
        """Плотность, при которой испытательный срок вообще имеет смысл:
        подтверждать отметку должно быть кому (см. probation_active)."""
        conn = sqlite3.connect(api.DB_PATH)
        now = time.time()
        for index in range(api.PROBATION_MIN_DEVICES):
            conn.execute("INSERT INTO reports(lat, lon, created, expires, device, type, "
                         "active) VALUES(41.0, 69.0, ?, ?, ?, 'radar', 0)",
                         (now - 3600, now - 60, "seed-%d" % index))
        conn.commit()
        conn.close()
        api._probation_cache = (0.0, None)

    def test_new_report_lives_probation_not_full_ttl(self):
        """Неподтверждённая отметка живёт испытательный срок: фейк, которого
        никто не подтвердил, умирает сам — без модерации и кворума.

        Плотность засеваем явно: с пустой базой срок не включается вовсе, и
        это отдельное поведение со своим тестом (холодный старт)."""
        self._seed_density()
        now = time.time()
        _, body = _call(self.port, "POST", "/api/report",
                        {"lat": 41.31, "lon": 69.25, "device": "creator"},
                        ip="10.2.0.1")
        life = self._expires(body["id"]) - now
        self.assertAlmostEqual(life, api.PROBATION_TTLS["radar"], delta=30)
        self.assertFalse(self._feed_report(body["id"])["confirmed"])

    def test_same_ip_votes_do_not_confirm_or_extend(self):
        """Ротация UUID с одного адреса не превращает слух в факт: лайки со
        своего же IP не продлевают жизнь и не дают флаг confirmed."""
        _, body = _call(self.port, "POST", "/api/report",
                        {"lat": 41.31, "lon": 69.25, "device": "creator"},
                        ip="10.2.1.1")
        rid = body["id"]
        before = self._expires(rid)
        for fake in ("rot1", "rot2", "rot3"):
            status, _ = _call(self.port, "POST", "/api/vote",
                              {"id": rid, "device": fake, "value": 1}, ip="10.2.1.1")
            self.assertEqual(status, 200)
        self.assertEqual(self._expires(rid), before,
                         "свой адрес продлил собственную отметку")
        self.assertFalse(self._feed_report(rid)["confirmed"])

    def test_independent_confirmation_grants_full_ttl(self):
        """Один голос с другого устройства И адреса — полный срок типа."""
        now = time.time()
        _, body = _call(self.port, "POST", "/api/report",
                        {"lat": 41.31, "lon": 69.25, "device": "creator"},
                        ip="10.2.2.1")
        rid = body["id"]
        _call(self.port, "POST", "/api/vote",
              {"id": rid, "device": "stranger", "value": 1}, ip="10.2.2.2")
        self.assertGreaterEqual(self._expires(rid) - now,
                                api.REPORT_TTLS["radar"] - 30,
                                "подтверждённая точка должна получить полный срок")
        self.assertTrue(self._feed_report(rid)["confirmed"])

    def test_merge_same_ip_keeps_probation_other_ip_confirms(self):
        """Merge-подтверждение подчиняется тому же правилу независимости:
        пассажир на том же Wi-Fi голос даёт, а испытательный срок не снимает."""
        _, body = _call(self.port, "POST", "/api/report",
                        {"lat": 41.31, "lon": 69.25, "device": "creator"},
                        ip="10.2.3.1")
        rid = body["id"]
        before = self._expires(rid)
        _, merged = _call(self.port, "POST", "/api/report",
                          {"lat": 41.3101, "lon": 69.2501, "device": "passenger"},
                          ip="10.2.3.1")
        self.assertTrue(merged["merged"])
        self.assertEqual(self._expires(rid), before,
                         "merge с того же адреса продлил отметку")
        _, merged = _call(self.port, "POST", "/api/report",
                          {"lat": 41.3102, "lon": 69.2502, "device": "driver2"},
                          ip="10.2.3.2")
        self.assertTrue(merged["merged"])
        self.assertTrue(merged["confirmed"], "независимое слияние — это «Стоит»")
        self.assertTrue(self._feed_report(rid)["confirmed"],
                        "независимый merge должен подтверждать")
        self.assertGreaterEqual(self._expires(rid), before)
        self.assertGreater(self._feed_report(rid)["last_confirmed"], 0)

    def test_downvote_from_new_ip_cuts_life_once(self):
        """Дизлайк с нового адреса срезает 30 мин; повторы с того же адреса или
        устройства не режут второй раз — и три дизлайка с ДВУХ адресов точку
        не скрывают (кворум остаётся кворумом). Пост: у радара и треноги два
        независимых «Уже нет» снимают точку (82, свой тест)."""
        _, body = _call(self.port, "POST", "/api/report",
                        {"lat": 41.31, "lon": 69.25, "device": "creator",
                         "type": "post"},
                        ip="10.2.4.1")
        rid = body["id"]
        start = self._expires(rid)
        _call(self.port, "POST", "/api/vote",
              {"id": rid, "device": "h1", "value": -1}, ip="10.2.4.2")
        self.assertAlmostEqual(self._expires(rid), start - api.DOWN_PENALTY, delta=5)
        # тот же адрес, другой UUID — не режет
        _call(self.port, "POST", "/api/vote",
              {"id": rid, "device": "h2", "value": -1}, ip="10.2.4.2")
        self.assertAlmostEqual(self._expires(rid), start - api.DOWN_PENALTY, delta=5)
        # то же устройство повторно — не режет
        _call(self.port, "POST", "/api/vote",
              {"id": rid, "device": "h1", "value": -1}, ip="10.2.4.2")
        self.assertAlmostEqual(self._expires(rid), start - api.DOWN_PENALTY, delta=5)
        # новый адрес — второй срез, но не скрытие (адресов два, кворум — три)
        _, last = _call(self.port, "POST", "/api/vote",
                        {"id": rid, "device": "h3", "value": -1}, ip="10.2.4.3")
        self.assertAlmostEqual(self._expires(rid), start - 2 * api.DOWN_PENALTY,
                               delta=5)
        self.assertTrue(last["active"], "два адреса — не кворум на скрытие")

    def test_amend_retypes_own_report_without_second_point(self):
        """Второй тап с другим типом — уточнение своей отметки, не вторая точка.
        Amend обязан стоять ДО лимита «120 с между отметками», иначе уточнение
        сразу после «Радар!» получало бы 429."""
        _, first = _call(self.port, "POST", "/api/report",
                         {"lat": 41.31, "lon": 69.25, "device": "d"},
                         ip="10.2.5.1")
        status, second = _call(self.port, "POST", "/api/report",
                               {"lat": 41.3101, "lon": 69.2501, "device": "d",
                                "type": "tripod"}, ip="10.2.5.1")
        self.assertEqual(status, 200)
        self.assertTrue(second.get("amended"), "уточнение типа не сработало")
        self.assertEqual(second["id"], first["id"])
        conn = sqlite3.connect(api.DB_PATH)
        count, rtype = conn.execute(
            "SELECT COUNT(*), MAX(type) FROM reports").fetchone()
        conn.close()
        self.assertEqual(count, 1, "amend родил вторую точку")
        self.assertEqual(rtype, "tripod")

    def test_amend_is_only_for_own_device(self):
        """Чужое устройство с другим типом рядом — новая сущность, не retype
        чужой отметки (иначе конкурент перекрашивал бы радары в ДТП)."""
        _call(self.port, "POST", "/api/report",
              {"lat": 41.31, "lon": 69.25, "device": "d1"}, ip="10.2.6.1")
        _, body = _call(self.port, "POST", "/api/report",
                        {"lat": 41.3101, "lon": 69.2501, "device": "d2",
                         "type": "post"}, ip="10.2.6.2")
        self.assertNotIn("amended", body)
        self.assertFalse(body["merged"], "пост не должен сливаться с радаром")
        conn = sqlite3.connect(api.DB_PATH)
        count = conn.execute("SELECT COUNT(*) FROM reports").fetchone()[0]
        conn.close()
        self.assertEqual(count, 2)

    def test_per_ip_active_cap(self):
        """Один адрес не может держать на карте больше MAX_ACTIVE_PER_IP живых
        точек — суточный кап этому не мешал."""
        for i in range(api.MAX_ACTIVE_PER_IP):
            status, _ = _call(self.port, "POST", "/api/report",
                              {"lat": 41.0 + i * 0.01, "lon": 69.25,
                               "device": f"p{i}"}, ip="10.2.7.7")
            self.assertEqual(status, 200, f"точка {i} должна пройти")
        status, _ = _call(self.port, "POST", "/api/report",
                          {"lat": 42.5, "lon": 69.25, "device": "extra"},
                          ip="10.2.7.7")
        self.assertEqual(status, 429, "кап активных точек по адресу не сработал")
        status, _ = _call(self.port, "POST", "/api/report",
                          {"lat": 42.5, "lon": 69.25, "device": "other"},
                          ip="10.2.7.8")
        self.assertEqual(status, 200, "чужой адрес страдает от чужого капа")

    def test_vote_kind_pass_is_stored_garbage_is_not_fatal(self):
        """kind="pass" (голос после реального проезда) сохраняется для админки;
        мусор в поле не должен убивать сам голос."""
        _, body = _call(self.port, "POST", "/api/report",
                        {"lat": 41.31, "lon": 69.25, "device": "creator"},
                        ip="10.2.8.1")
        rid = body["id"]
        status, _ = _call(self.port, "POST", "/api/vote",
                          {"id": rid, "device": "v1", "value": 1, "kind": "pass"},
                          ip="10.2.8.2")
        self.assertEqual(status, 200)
        status, _ = _call(self.port, "POST", "/api/vote",
                          {"id": rid, "device": "v2", "value": 1,
                           "kind": {"a": 1}}, ip="10.2.8.3")
        self.assertEqual(status, 200, "мусорный kind уронил голос")
        conn = sqlite3.connect(api.DB_PATH)
        kinds = dict(conn.execute(
            "SELECT device, kind FROM votes WHERE report_id = ?", (rid,)).fetchall())
        conn.close()
        self.assertEqual(kinds["v1"], "pass")
        self.assertEqual(kinds["v2"], "")

    def test_post_removed_after_pass(self):
        """«Пост убрали» (12.7) — тот же голос после проезда, что «радара
        уже не было»: value=-1, kind="pass". Первый с нового адреса срезает
        срок, три разных адреса снимают пост из /api/mobile. Отдельной
        серверной части для поста не нужно."""
        _, body = _call(self.port, "POST", "/api/report",
                        {"lat": 41.33, "lon": 69.27, "device": "owner", "type": "post"},
                        ip="10.2.9.1")
        rid = body["id"]
        conn = sqlite3.connect(api.DB_PATH)
        start = conn.execute("SELECT expires FROM reports WHERE id = ?", (rid,)).fetchone()[0]
        conn.close()
        status, _ = _call(self.port, "POST", "/api/vote",
                          {"id": rid, "device": "gone1", "value": -1, "kind": "pass"},
                          ip="10.2.9.2")
        self.assertEqual(status, 200)
        conn = sqlite3.connect(api.DB_PATH)
        expires = conn.execute("SELECT expires FROM reports WHERE id = ?", (rid,)).fetchone()[0]
        kind = conn.execute("SELECT kind FROM votes WHERE report_id = ? AND device = 'gone1'",
                            (rid,)).fetchone()[0]
        conn.close()
        self.assertAlmostEqual(expires, start - api.DOWN_PENALTY, delta=5,
                               msg="«убрали» с нового адреса срезает срок поста")
        self.assertEqual(kind, "pass", "модератор видит голос после проезда")
        for index, ip in enumerate(("10.2.9.3", "10.2.9.4")):
            _, voted = _call(self.port, "POST", "/api/vote",
                             {"id": rid, "device": f"gone{index + 2}", "value": -1, "kind": "pass"},
                             ip=ip)
        self.assertFalse(voted["active"], "три разных адреса — пост снят")
        _, live = _call(self.port, "GET", "/api/mobile")
        self.assertNotIn(rid, [r["id"] for r in live["reports"]])

    # --- камеры и фидбек ---

    def test_camera_report_dedup_per_device(self):
        payload = {"camera_id": 7, "reason": "gone", "device": "d1"}
        _, first = _call(self.port, "POST", "/api/camera_report", payload)
        _, second = _call(self.port, "POST", "/api/camera_report", payload)
        self.assertNotIn("duplicate", first)
        self.assertTrue(second.get("duplicate"), "повтор с того же устройства")

    def test_camera_report_huge_db_version_is_400(self):
        """10**100 раньше ронял хендлер OverflowError'ом на INSERT."""
        status, _ = _call(self.port, "POST", "/api/camera_report",
                          {"camera_id": 7, "reason": "gone", "device": "d",
                           "db_version": 10**100})
        self.assertEqual(status, 400)

    def test_camera_report_nan_coords_stored_null(self):
        status, _ = _call(self.port, "POST", "/api/camera_report",
                          {"camera_id": 7, "reason": "gone", "device": "d",
                           "lat": float("nan"), "lon": 200.0})
        self.assertEqual(status, 200)
        conn = sqlite3.connect(api.DB_PATH)
        lat, lon = conn.execute(
            "SELECT lat, lon FROM camera_reports").fetchone()
        conn.close()
        self.assertIsNone(lat, "NaN не должен долетать до БД")
        self.assertIsNone(lon, "координата вне Узбекистана не должна долетать до БД")

    def test_camera_report_bad_reason(self):
        status, _ = _call(self.port, "POST", "/api/camera_report",
                          {"camera_id": 7, "reason": "hacked", "device": "d"})
        self.assertEqual(status, 400)

    def test_feedback_strips_control_chars(self):
        _call(self.port, "POST", "/api/feedback",
              {"message": "привет\x1b[2Jмир", "device": "d"})
        conn = sqlite3.connect(api.DB_PATH)
        message = conn.execute("SELECT message FROM feedback").fetchone()[0]
        conn.close()
        self.assertNotIn("\x1b", message, "ANSI-escape в терминал модератора")

    def test_feedback_app_version_stripped_and_dict_message_rejected(self):
        _call(self.port, "POST", "/api/feedback",
              {"message": "ок", "device": "d", "app_version": "1.0[2J"})
        conn = sqlite3.connect(api.DB_PATH)
        version = conn.execute("SELECT app_version FROM feedback").fetchone()[0]
        conn.close()
        self.assertNotIn("", version, "ANSI в app_version идёт в терминал модератора")
        status, _ = _call(self.port, "POST", "/api/feedback",
                          {"message": {"a": 1}, "device": "d2"})
        self.assertEqual(status, 400, "словарь вместо строки сохранялся Python-repr'ом")

    def test_trailing_slash_and_query_are_same_endpoint(self):
        status, _ = _call(self.port, "GET", "/api/health/")
        self.assertEqual(status, 200)
        status, _ = _call(self.port, "GET", "/api/mobile?x=1")
        self.assertEqual(status, 200)

    def test_metrics_roundtrip_saved(self):
        status, _ = _call(self.port, "POST", "/api/metrics",
                          {"device": "d", "kind": "metric", "payload": {"cpu": 1}})
        self.assertEqual(status, 200)
        conn = sqlite3.connect(api.DB_PATH)
        kind, payload = conn.execute("SELECT kind, payload FROM metrics").fetchone()
        conn.close()
        self.assertEqual(kind, "metric")
        self.assertEqual(json.loads(payload), {"cpu": 1})

    def test_metrics_rejects_oversize_payload(self):
        status, _ = _call(self.port, "POST", "/api/metrics",
                          {"device": "d", "kind": "metric", "payload": "x" * 250000})
        self.assertEqual(status, 400, "раньше payload молча резался в битый JSON")

    def test_metrics_accepts_large_diagnostic(self):
        # Диагностика с деревом стеков бывает за 200 КБ — раньше её отбивало 400.
        status, _ = _call(self.port, "POST", "/api/metrics",
                          {"device": "d", "kind": "diagnostic", "payload": "x" * 600000})
        self.assertEqual(status, 200)

    def test_metrics_diagnostic_still_has_a_ceiling(self):
        status, _ = _call(self.port, "POST", "/api/metrics",
                          {"device": "d", "kind": "diagnostic", "payload": "x" * 2010000})
        self.assertEqual(status, 400)

    # --- обезличенная статистика ---

    def test_stat_roundtrip(self):
        status, _ = _call(self.port, "POST", "/api/stat", {
            "device": "d1", "day": "2026-08-06", "app": "1.0", "ios": "18.5",
            "model": "iPhone14,2", "location_auth": "always", "onboarded": True,
            "trips": 3, "km": 42.5, "alerts": 17, "passes": 9, "reports": 1,
            "screens": {"map": 5, "stats": 2}})
        self.assertEqual(status, 200)
        conn = sqlite3.connect(api.DB_PATH)
        row = conn.execute("SELECT location_auth, trips, km, screens FROM usage_stats").fetchone()
        conn.close()
        self.assertEqual(row[0], "always")
        self.assertEqual(row[1], 3)
        self.assertAlmostEqual(row[2], 42.5)
        self.assertEqual(json.loads(row[3]), {"map": 5, "stats": 2})

    def test_stat_stores_decision_quality_counters(self):
        """Счётчики качества решений обязаны ДОХОДИТЬ до базы.

        Три недели они считались на телефоне и не доезжали: клиент собирал
        payload руками и новые поля в него не дописал, а у сервера не было
        куда их положить. На эти данные был заложен план А4 — и ждал их
        впустую."""
        status, _ = _call(self.port, "POST", "/api/stat", {
            "device": "d1", "day": "2026-08-06", "trips": 1,
            "limitSource": {"tag": 7, "assumed": 2, "none": 1},
            "maneuvers": {"right": 4, "roundabout": 1},
            "tripsDropped": {"short": 1},
            "alertRecall": {"passed": 49, "warned": 47, "silent": 2}})
        self.assertEqual(status, 200)
        conn = sqlite3.connect(api.DB_PATH)
        row = conn.execute("SELECT quality FROM usage_stats").fetchone()
        conn.close()
        quality = json.loads(row[0])
        self.assertEqual(quality["limitSource"], {"tag": 7, "assumed": 2, "none": 1})
        self.assertEqual(quality["alertRecall"]["warned"], 47)
        self.assertEqual(quality["maneuvers"]["right"], 4)

    def test_stat_stores_carplay_session_counters(self):
        """Экран машины: сессии, минуты, фризы. Жалоба «на CarPlay км/ч не
        работает» приходит из машины, где лог не прочесть."""
        _call(self.port, "POST", "/api/stat", {
            "device": "d3", "day": "2026-10-10",
            "carPlay": {"sessions": 1, "minutes": 34, "hitches": 2, "longHitches": 1,
                        "maxHitchMs": 1800}})
        conn = sqlite3.connect(api.DB_PATH)
        row = conn.execute("SELECT quality FROM usage_stats WHERE device='d3'").fetchone()
        conn.close()
        quality = json.loads(row[0])
        self.assertEqual(quality["carPlay"]["minutes"], 34)
        self.assertEqual(quality["carPlay"]["maxHitchMs"], 1800)

    def test_stat_quality_is_counters_and_nothing_else(self):
        """Та же дисциплина, что у screens: значение проходит через clamp_int,
        ключ обрезается. Координате или времени тут не во что попасть."""
        _call(self.port, "POST", "/api/stat", {
            "device": "d2", "day": "2026-08-06",
            "limitSource": {"x" * 80: "41.311,69.279", "ok": 5},
            "alertRecall": "не словарь"})
        conn = sqlite3.connect(api.DB_PATH)
        row = conn.execute("SELECT quality FROM usage_stats WHERE device='d2'").fetchone()
        conn.close()
        quality = json.loads(row[0])
        # Строка с координатами превратилась в ноль, длинный ключ обрезан.
        self.assertEqual(quality["limitSource"]["ok"], 5)
        self.assertEqual(quality["limitSource"]["x" * 24], 0)
        self.assertNotIn("alertRecall", quality)

    def test_stat_stores_data_versions_from_a_closed_list(self):
        """Что дошло до телефона: номера публикаций и ничего больше."""
        _call(self.port, "POST", "/api/stat", {
            "device": "d3", "day": "2026-09-27",
            "dataVersions": {"cameras": 12, "limits": 1790513640, "roads": 0x834f04a,
                             "lat": 41311, "home": "41.311,69.279"}})
        conn = sqlite3.connect(api.DB_PATH)
        row = conn.execute("SELECT quality FROM usage_stats WHERE device='d3'").fetchone()
        conn.close()
        versions = json.loads(row[0])["dataVersions"]
        self.assertEqual(versions, {"cameras": 12, "limits": 1790513640, "roads": 0x834f04a})
        self.assertNotIn("lat", versions, "ключ вне списка не должен доезжать")

    def test_stat_is_one_row_per_device_per_day(self):
        """Сеть могла оборвать подтверждение — повтор не должен раздувать
        «сколько у нас пользователей»."""
        payload = {"device": "d1", "day": "2026-08-06", "trips": 1}
        _call(self.port, "POST", "/api/stat", payload)
        _call(self.port, "POST", "/api/stat", {**payload, "trips": 2})
        conn = sqlite3.connect(api.DB_PATH)
        count, trips = conn.execute("SELECT COUNT(*), MAX(trips) FROM usage_stats").fetchone()
        conn.close()
        self.assertEqual(count, 1)
        self.assertEqual(trips, 2, "повтор перезаписывает, а не добавляет")

    def test_stat_rejects_bad_day_and_auth(self):
        for bad in ({"device": "d", "day": "вчера"},
                    {"device": "d", "day": "2026-08-06", "location_auth": "root"},
                    {"device": "", "day": "2026-08-06"}):
            status, _ = _call(self.port, "POST", "/api/stat", bad)
            self.assertEqual(status, 400, bad)

    def test_stat_sanitizes_absurd_counters(self):
        _call(self.port, "POST", "/api/stat", {
            "device": "d1", "day": "2026-08-06",
            "trips": -5, "alerts": 10**12, "km": 999999, "screens": "не словарь"})
        conn = sqlite3.connect(api.DB_PATH)
        trips, alerts, km, screens = conn.execute(
            "SELECT trips, alerts, km, screens FROM usage_stats").fetchone()
        conn.close()
        self.assertEqual((trips, alerts), (0, 0), "испорченные счётчики не должны искажать сводку")
        self.assertEqual(km, 0.0, "20 000 км за сутки — это не поездка")
        self.assertEqual(json.loads(screens), {})

    def test_stat_ip_cap(self):
        for i in range(api.IP_DAILY_CAPS["stat"]):
            _call(self.port, "POST", "/api/stat",
                  {"device": f"d{i}", "day": "2026-08-06"}, ip="10.7.7.7")
        status, _ = _call(self.port, "POST", "/api/stat",
                          {"device": "extra", "day": "2026-08-06"}, ip="10.7.7.7")
        self.assertEqual(status, 429, "ротация device не должна лить статистику без предела")

    # --- схема и нагрузка ---

    def test_real_ip_header_wins_over_forwarded_for(self):
        """Верить можно только заголовку, который ПЕРЕЗАПИСЫВАЕТ nginx.

        На проде он ставил X-Real-IP, а api.py читал X-Forwarded-For, которого
        nginx не трогал, — то есть его значение приходило от клиента. Проверено
        живым запросом: «X-Forwarded-For: 8.8.8.8» списывался с чужого лимита.
        Так обходились все суточные капы и подделывался кворум «разных
        адресов», по которому снимается отметка с карты.
        """
        url = f"http://127.0.0.1:{self.port}/api/report"
        body = json.dumps({"lat": 41.31, "lon": 69.25, "device": "spoofer"}).encode()
        req = urllib.request.Request(url, data=body, method="POST", headers={
            "Content-Type": "application/json",
            "X-Real-IP": "10.0.0.1",        # то, что поставил бы nginx
            "X-Forwarded-For": "8.8.8.8",   # то, что подсунул бы клиент
        })
        with urllib.request.urlopen(req, timeout=5) as resp:
            self.assertEqual(resp.status, 200)
        conn = sqlite3.connect(api.DB_PATH)
        ip = conn.execute("SELECT ip FROM reports").fetchone()[0]
        conn.close()
        self.assertEqual(ip, "10.0.0.1", "клиентский заголовок не должен побеждать")
        with api._ip_lock:
            keys = {key[2] for key in api._ip_counters}
        self.assertIn("10.0.0.1", keys)
        self.assertNotIn("8.8.8.8", keys, "кап списан с подделанного адреса")

    def test_wal_and_indexes_are_set_up(self):
        """WAL и индексы ставятся один раз в init_db, а не на каждый запрос."""
        conn = sqlite3.connect(api.DB_PATH)
        mode = conn.execute("PRAGMA journal_mode").fetchone()[0]
        names = {r[0] for r in conn.execute(
            "SELECT name FROM sqlite_master WHERE type = 'index'")}
        conn.close()
        self.assertEqual(mode.lower(), "wal",
                         "без WAL писатель блокирует читателей и они получают 500")
        for index in ("idx_reports_live", "idx_camrep_camera", "idx_feedback_received",
                      "idx_metrics_device", "idx_votes_device"):
            self.assertIn(index, names, f"нет индекса {index} — полный скан на каждый кап")

    def test_db_connection_does_not_touch_schema(self):
        """db() обязан быть дешёвым: раньше он гонял всю миграцию на КАЖДЫЙ
        HTTP-запрос — шесть CREATE TABLE и четыре ALTER, все четыре в исключение."""
        conn = api.db()
        try:
            self.assertEqual(conn.execute("PRAGMA busy_timeout").fetchone()[0],
                             api.BUSY_TIMEOUT_MS,
                             "без busy_timeout параллельная запись даёт мгновенный 500")
        finally:
            conn.close()
        # схему db() не создаёт — проверяем на пустом файле
        empty = tempfile.NamedTemporaryFile(suffix=".db", delete=False)
        saved, api.DB_PATH = api.DB_PATH, empty.name
        try:
            conn = api.db()
            tables = conn.execute(
                "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table'").fetchone()[0]
            conn.close()
        finally:
            api.DB_PATH = saved
        self.assertEqual(tables, 0, "db() не должен создавать схему")

    def test_camera_report_stores_ip(self):
        """Кворум на скрытие камеры считается по разным адресам, а не по
        device: UUID ротируется бесплатно, и «5 разных устройств» подделывалось
        одним телефоном. Снятая по фейку живая камера — это молчание там, где
        камера стоит, худший отказ системы."""
        _call(self.port, "POST", "/api/camera_report",
              {"camera_id": 7, "reason": "gone", "device": "d1"}, ip="10.5.5.5")
        conn = sqlite3.connect(api.DB_PATH)
        ip = conn.execute("SELECT ip FROM camera_reports").fetchone()[0]
        conn.close()
        self.assertEqual(ip, "10.5.5.5")

    def test_bounded_server_refuses_over_capacity(self):
        """Сверх потолка потоков — честный 503, а не бесконечная очередь."""
        class FakeSocket:
            def __init__(self): self.sent = b""; self.closed = False
            def sendall(self, data): self.sent += data
            def shutdown(self, how): pass
            def close(self): self.closed = True

        server = api.BoundedHTTPServer(("127.0.0.1", 0), api.Handler, max_workers=1)
        try:
            self.assertTrue(server._slots.acquire(blocking=False))  # занимаем единственный слот
            sock = FakeSocket()
            server.process_request(sock, ("10.0.0.1", 1234))
            self.assertIn(b"503", sock.sent)
            self.assertTrue(sock.closed, "соединение сверх потолка должно закрываться")
        finally:
            server.server_close()


# --- Сроки хранения (15.5) ------------------------------------------------------

DAY = 86400
SERVER_DIR = os.path.dirname(os.path.abspath(__file__))
# Колонки, по которым строку можно связать с телефоном или человеком. «who»
# сюда не входит: в панели это имя модератора (candidate_decisions), а хэш
# человека в bot_limits проверяется отдельно.
DEVICE_COLUMNS = {"device", "ip", "contact"}
_CREATE_TABLE = re.compile(r"CREATE TABLE(?: IF NOT EXISTS)?\s+(\w+)\s*\(")


def retention_doc(path=None):
    """Таблица «Таблицы и файлы» из RETENTION.md: имя → потолок в днях или
    None («—»). Строка — `| \\`имя\\` | … |`, потолок — пятая колонка."""
    path = path or os.path.join(SERVER_DIR, "RETENTION.md")
    with open(path, encoding="utf-8") as handle:
        text = handle.read()
    section = text.split("## Таблицы и файлы", 1)[1].split("\n## ", 1)[0]
    out = {}
    for line in section.splitlines():
        if not line.startswith("| `"):
            continue
        cells = [cell.strip() for cell in line.strip().strip("|").split("|")]
        if len(cells) != 7:
            raise AssertionError(f"RETENTION.md: в строке не 7 колонок: {line}")
        name, ceiling = cells[0].strip("`"), cells[4]
        if ceiling == "—":
            out[name] = None
        elif re.fullmatch(r"\d+", ceiling):
            out[name] = int(ceiling)
        else:
            raise AssertionError(f"RETENTION.md: потолок «{ceiling}» у {name} — не число и не «—»")
    return out


def created_tables(filename):
    with open(os.path.join(SERVER_DIR, filename), encoding="utf-8") as handle:
        return set(_CREATE_TABLE.findall(handle.read()))


class TripodTrustTest(ServerTestBase):
    """Пункт 82: свежесть треноги — срок от последнего независимого «Стоит»,
    доверие 0/1/2, «Уже нет», история для карты частых мест."""

    def report(self, device="author", ip="10.8.0.1", rtype="tripod", lat=41.31, lon=69.25, **extra):
        body = {"lat": lat, "lon": lon, "device": device, "type": rtype}
        body.update(extra)
        return _call(self.port, "POST", "/api/report", body, ip=ip)

    def vote(self, rid, device, value, ip, **extra):
        body = {"id": rid, "device": device, "value": value, "kind": "pass"}
        body.update(extra)
        return _call(self.port, "POST", "/api/vote", body, ip=ip)

    def row(self, rid):
        conn = sqlite3.connect(api.DB_PATH)
        try:
            return conn.execute("SELECT created, expires, last_confirmed, active, closed, lat, lon "
                                "FROM reports WHERE id = ?", (rid,)).fetchone()
        finally:
            conn.close()

    def item(self, rid):
        _, feed = _call(self.port, "GET", "/api/mobile")
        return next((r for r in feed["reports"] if r["id"] == rid), None)

    def seed_density(self):
        conn = sqlite3.connect(api.DB_PATH)
        now = time.time()
        for index in range(api.PROBATION_MIN_DEVICES):
            conn.execute("INSERT INTO reports(lat, lon, created, expires, device, type, active) "
                         "VALUES(40.0, 68.0, ?, ?, ?, 'radar', 0)", (now - 3600, now - 60, f"seed-{index}"))
        conn.commit()
        conn.close()
        api._probation_cache = (0.0, None)

    def tearDown(self):
        api._probation_cache = (0.0, None)

    def test_fresh_report_is_trust_zero_without_confirmation(self):
        _, made = self.report()
        item = self.item(made["id"])
        self.assertEqual(item["trust"], 0)
        self.assertIsNone(item["last_confirmed"])
        self.assertEqual(item["doubted"], 0)

    def test_independent_yes_raises_trust_and_stamps_last_confirmed(self):
        _, made = self.report()
        rid = made["id"]
        before = time.time()
        self.vote(rid, "d2", 1, "10.8.0.2")
        item = self.item(rid)
        self.assertEqual(item["trust"], 1)
        self.assertGreaterEqual(item["last_confirmed"], before - 1)
        self.vote(rid, "d3", 1, "10.8.0.3")
        self.assertEqual(self.item(rid)["trust"], 2, "двое независимых за час — доверие 2")

    def test_unconfirmed_lives_probation(self):
        self.seed_density()
        now = time.time()
        _, made = self.report()
        self.assertAlmostEqual(self.row(made["id"])[1] - now, api.PROBATION_TTLS["tripod"], delta=30)

    def test_each_independent_yes_holds_ninety_minutes_from_itself(self):
        self.seed_density()
        _, made = self.report()
        rid = made["id"]
        now = time.time()
        self.vote(rid, "d2", 1, "10.8.1.2")
        self.assertAlmostEqual(self.row(rid)[1], now + api.SPEED_CONFIRM_TTL, delta=30)
        # наблюдение пятиминутной давности — срок от него, а не от приёма
        self.vote(rid, "d3", 1, "10.8.1.3", age=300)
        self.assertAlmostEqual(self.row(rid)[1], now + api.SPEED_CONFIRM_TTL, delta=30,
                               msg="старое «Стоит» не продлевает дальше свежего")

    def test_ceiling_is_ten_hours_from_creation(self):
        _, made = self.report()
        rid = made["id"]
        now = time.time()
        conn = sqlite3.connect(api.DB_PATH)
        conn.execute("UPDATE reports SET created = ?, expires = ? WHERE id = ?",
                     (now - 9.5 * 3600, now + 600, rid))
        conn.commit()
        conn.close()
        self.vote(rid, "d2", 1, "10.8.2.2")
        self.assertAlmostEqual(self.row(rid)[1], now - 9.5 * 3600 + api.SPEED_MAX_LIFE, delta=5)

    def test_own_or_same_address_yes_neither_extends_nor_freshens(self):
        self.seed_density()
        _, made = self.report(ip="10.8.3.1")
        rid = made["id"]
        expires = self.row(rid)[1]
        self.vote(rid, "author", 1, "10.8.3.9")
        self.vote(rid, "passenger", 1, "10.8.3.1")
        created, after, last, *_ = self.row(rid)
        self.assertEqual(after, expires)
        self.assertEqual(last, 0)
        self.assertEqual(self.item(rid)["trust"], 0)

    def test_stale_yes_counts_but_does_not_freshen(self):
        self.seed_density()
        _, made = self.report()
        rid = made["id"]
        expires = self.row(rid)[1]
        self.vote(rid, "late", 1, "10.8.4.2", age=api.CONFIRM_FRESH_MAX + 60)
        self.assertEqual(self.row(rid)[1], expires)
        self.assertEqual(self.row(rid)[2], 0)

    def test_independent_no_cuts_life_and_lowers_trust(self):
        _, made = self.report()
        rid = made["id"]
        self.vote(rid, "d2", 1, "10.8.5.2")
        expires = self.row(rid)[1]
        _, body = self.vote(rid, "d3", -1, "10.8.5.3")
        self.assertTrue(body["active"])
        self.assertAlmostEqual(self.row(rid)[1], expires - api.DOWN_PENALTY, delta=5)
        item = self.item(rid)
        self.assertEqual(item["doubted"], 1)
        self.assertEqual(item["trust"], 0, "«Уже нет» после «Стоит» — на ступень ниже")

    def test_two_independent_noes_hide_the_tripod(self):
        _, made = self.report()
        rid = made["id"]
        self.vote(rid, "d2", -1, "10.8.6.2")
        _, body = self.vote(rid, "d3", -1, "10.8.6.3")
        self.assertFalse(body["active"])
        self.assertEqual(self.row(rid)[4], "gone")
        self.assertIsNone(self.item(rid))

    def test_noes_from_one_address_do_not_hide(self):
        _, made = self.report()
        rid = made["id"]
        self.vote(rid, "d2", -1, "10.8.7.2")
        _, body = self.vote(rid, "d3", -1, "10.8.7.2")
        self.assertTrue(body["active"])

    def test_fresh_yes_between_noes_keeps_it_alive(self):
        _, made = self.report()
        rid = made["id"]
        self.vote(rid, "d2", -1, "10.8.8.2")
        time.sleep(0.01)
        self.vote(rid, "d3", 1, "10.8.8.3")
        time.sleep(0.01)
        _, body = self.vote(rid, "d4", -1, "10.8.8.4")
        self.assertTrue(body["active"], "после свежего «Стоит» считается только одно «Уже нет»")

    def test_oncoming_no_does_not_hide(self):
        _, made = self.report(course=0)
        rid = made["id"]
        self.vote(rid, "d2", -1, "10.8.9.2", course=180)
        _, body = self.vote(rid, "d3", -1, "10.8.9.3", course=180)
        self.assertTrue(body["active"], "встречный мог не увидеть треногу через разделительную")

    def test_expired_tripod_goes_to_history_without_exact_time(self):
        _, made = self.report(device="a1", ip="10.9.0.1")
        rid = made["id"]
        self.vote(rid, "a2", 1, "10.9.0.2")
        _, cancelled = self.report(device="a3", ip="10.9.0.3", lat=41.5, lon=69.5)
        _call(self.port, "POST", "/api/report/cancel", {"id": cancelled["id"], "device": "a3"})
        now = time.time()
        conn = sqlite3.connect(api.DB_PATH)
        conn.execute("UPDATE reports SET expires = ?", (now - 2 * 86400,))
        conn.commit()
        conn.close()
        api.maintenance(now)
        conn = sqlite3.connect(api.DB_PATH)
        try:
            history = conn.execute("SELECT type, day, quarter, device, kind FROM report_history "
                                   "ORDER BY kind DESC").fetchall()
            columns = {r[1] for r in conn.execute("PRAGMA table_info(report_history)")}
            left = conn.execute("SELECT COUNT(*) FROM reports").fetchone()[0]
        finally:
            conn.close()
        self.assertEqual(left, 0)
        self.assertEqual([(h[3], h[4]) for h in history], [("a1", "report"), ("a2", "confirm")],
                         "отозванная автором отметка в историю не идёт")
        day = int((now + api.HISTORY_TZ_OFFSET) // 86400)
        self.assertIn(history[0][1], (day - 1, day))
        self.assertIn(history[0][2], range(4))
        self.assertFalse(columns & {"created", "ts", "expires"}, "в истории нет точного времени")

    def test_bot_yes_on_an_app_report_stays_out_of_history(self):
        _, made = self.report(device="a1", ip="10.9.1.1")
        rid = made["id"]
        self.vote(rid, "tg-v", 1, "tg-0123456789abcdef")
        self.vote(rid, "a2", 1, "10.9.1.2")
        now = time.time()
        conn = sqlite3.connect(api.DB_PATH)
        conn.execute("UPDATE reports SET expires = ?", (now - 2 * 86400,))
        conn.commit()
        conn.close()
        api.maintenance(now)
        conn = sqlite3.connect(api.DB_PATH)
        try:
            devices = sorted(r[0] for r in conn.execute("SELECT device FROM report_history"))
            conn.execute("DELETE FROM report_history")    # общая база класса — не мешать соседям
            conn.commit()
        finally:
            conn.close()
        self.assertEqual(devices, ["a1", "a2"])

    def test_history_obeys_the_retention_ceiling(self):
        now = time.time()
        today = int((now + api.HISTORY_TZ_OFFSET) // 86400)
        conn = sqlite3.connect(api.DB_PATH)
        conn.execute("DELETE FROM report_history")
        for day in (today - api.LIVE_MAX_DAYS - 1, today - 3):
            conn.execute("INSERT INTO report_history(lat, lon, type, day, quarter, device, ip) "
                         "VALUES(41.3, 69.2, 'tripod', ?, 3, 'd', '1.1.1.1')", (day,))
        conn.commit()
        api.enforce_retention(conn, now)
        days = [r[0] for r in conn.execute("SELECT day FROM report_history")]
        conn.execute("DELETE FROM report_history")
        conn.commit()
        conn.close()
        self.assertEqual(days, [today - 3])


class TripodDuplicateTest(ServerTestBase):
    """Пункт 82, дубли: второе «Тренога» рядом — подтверждение той же метки,
    а не вторая точка; геометрия — вдоль хода больше, поперёк меньше."""

    BASE = (41.3, 69.25)

    def report(self, device, ip, d_north=0.0, d_east=0.0, rtype="tripod", course=0, cls="primary"):
        lat = self.BASE[0] + d_north / 111_320.0
        lon = self.BASE[1] + d_east / (111_320.0 * math.cos(math.radians(self.BASE[0])))
        body = {"lat": lat, "lon": lon, "device": device, "type": rtype, "cls": cls}
        if course is not None:
            body["course"] = course
        return _call(self.port, "POST", "/api/report", body, ip=ip)

    def live(self):
        _, feed = _call(self.port, "GET", "/api/mobile")
        return feed["reports"]

    def test_second_driver_along_the_road_confirms_the_same_mark(self):
        _, first = self.report("a", "10.10.0.1")
        status, second = self.report("b", "10.10.0.2", d_north=120)
        self.assertEqual(status, 200)
        self.assertTrue(second["merged"])
        self.assertEqual(second["id"], first["id"])
        self.assertTrue(second["confirmed"], "независимое второе нажатие — это «Стоит»")
        live = self.live()
        self.assertEqual(len(live), 1)
        self.assertEqual(live[0]["trust"], 1)
        self.assertIsNotNone(live[0]["last_confirmed"])

    def test_parallel_street_sixty_metres_across_is_another_mark(self):
        self.report("a", "10.10.1.1")
        _, second = self.report("b", "10.10.1.2", d_east=60)
        self.assertFalse(second["merged"])
        self.assertEqual(len(self.live()), 2)

    def test_tripod_and_accident_do_not_merge(self):
        self.report("a", "10.10.2.1")
        _, second = self.report("b", "10.10.2.2", d_north=20, rtype="accident")
        self.assertFalse(second["merged"])

    def test_own_second_tap_is_not_a_confirmation(self):
        _, first = self.report("a", "10.10.3.1")
        rid = first["id"]
        conn = sqlite3.connect(api.DB_PATH)
        conn.execute("UPDATE reports SET created = created - 300 WHERE id = ?", (rid,))
        conn.commit()
        before = conn.execute("SELECT expires, up, last_confirmed FROM reports WHERE id = ?",
                              (rid,)).fetchone()
        conn.close()
        _, again = self.report("a", "10.10.3.1", d_north=50)
        self.assertTrue(again["merged"])
        self.assertTrue(again["own"])
        self.assertFalse(again["confirmed"])
        _, passenger = self.report("p", "10.10.3.1", d_north=40)
        self.assertTrue(passenger["merged"])
        self.assertFalse(passenger["confirmed"], "тот же адрес — не независимый водитель")
        conn = sqlite3.connect(api.DB_PATH)
        after = conn.execute("SELECT expires, last_confirmed FROM reports WHERE id = ?",
                             (rid,)).fetchone()
        conn.close()
        self.assertEqual(after, (before[0], before[2]), "себе не продлевают")

    def test_two_simultaneous_reports_leave_one_mark(self):
        barrier = threading.Barrier(2)
        results = []

        def go(device, ip):
            barrier.wait()
            results.append(self.report(device, ip, d_north=10 if device == "y" else 0))

        threads = [threading.Thread(target=go, args=args)
                   for args in (("x", "10.10.4.1"), ("y", "10.10.4.2"))]
        for thread in threads:
            thread.start()
        for thread in threads:
            thread.join()
        self.assertEqual([status for status, _ in results], [200, 200])
        self.assertEqual(len(self.live()), 1, "гонка двух вставок дала две метки")
        self.assertEqual(sorted(body["merged"] for _, body in results), [False, True])

    def test_merged_mark_does_not_wander(self):
        _, first = self.report("a", "10.10.5.1")
        rid = first["id"]
        for index in range(12):
            _, body = self.report(f"d{index}", f"10.10.5.{index + 2}", d_north=150)
            self.assertEqual(body["id"], rid)
        conn = sqlite3.connect(api.DB_PATH)
        lat, lon = conn.execute("SELECT lat, lon FROM reports WHERE id = ?", (rid,)).fetchone()
        conn.close()
        moved = api.haversine(self.BASE[0], self.BASE[1], lat, lon)
        self.assertGreater(moved, 1, "место уточняется")
        self.assertLessEqual(moved, api.MERGE_DRIFT_MAX_METERS + 0.5, "метка уехала за нажатиями")

    def test_one_step_moves_at_most_the_shift_limit(self):
        _, first = self.report("a", "10.10.6.1")
        self.report("b", "10.10.6.2", d_north=200)
        conn = sqlite3.connect(api.DB_PATH)
        lat, lon = conn.execute("SELECT lat, lon FROM reports WHERE id = ?", (first["id"],)).fetchone()
        conn.close()
        self.assertLessEqual(api.haversine(self.BASE[0], self.BASE[1], lat, lon),
                             api.MERGE_SHIFT_MAX_METERS + 0.5)

    def test_without_course_merges_only_close(self):
        self.report("a", "10.10.7.1", course=None)
        _, near = self.report("b", "10.10.7.2", d_north=100, course=None)
        self.assertTrue(near["merged"])
        _, far = self.report("c", "10.10.7.3", d_north=-200, course=None)
        self.assertFalse(far["merged"])

    def test_existing_duplicates_are_merged_keeping_votes(self):
        now = time.time()
        conn = sqlite3.connect(api.DB_PATH)
        ids = []
        for device, ip, d_north, created, confirmed in (("o1", "10.11.0.1", 0, now - 900, now - 600),
                                                         ("o2", "10.11.0.2", 70, now - 300, 0)):
            cur = conn.execute(
                "INSERT INTO reports(lat, lon, created, expires, device, type, ip, course, cls, "
                "last_confirmed) VALUES(?, ?, ?, ?, ?, 'tripod', ?, 0, 'primary', ?)",
                (self.BASE[0] + d_north / 111_320.0, self.BASE[1], created, now + 3600 + d_north,
                 device, ip, confirmed))
            ids.append(cur.lastrowid)
        conn.execute("INSERT INTO votes(report_id, device, value, ts, ip) VALUES(?, 'v1', 1, ?, '10.11.0.8')",
                     (ids[0], now - 600))
        conn.execute("INSERT INTO votes(report_id, device, value, ts, ip) VALUES(?, 'v2', 1, ?, '10.11.0.9')",
                     (ids[1], now - 100))
        conn.commit()
        merged = api.merge_live_duplicates(conn, now)
        conn.commit()
        rows = conn.execute("SELECT id, active, closed, last_confirmed, expires FROM reports "
                            "ORDER BY id").fetchall()
        voters = {r[0] for r in conn.execute("SELECT device FROM votes WHERE report_id = ?", (ids[0],))}
        conn.close()
        self.assertEqual(merged, 1)
        self.assertEqual([(r[1], r[2]) for r in rows], [(1, ""), (0, "merged")])
        self.assertEqual(voters, {"v1", "v2", "o2"}, "голоса и автор дубля переехали")
        self.assertAlmostEqual(rows[0][3], now - 300, delta=1, msg="автор дубля — независимое «Стоит»")
        self.assertAlmostEqual(rows[0][4], now + 3670, delta=1)


class RetentionTest(ServerTestBase):
    """Потолок хранения всего, что привязано к устройству. Проверяется то, что
    должно ИСЧЕЗНУТЬ, и то, что обязано остаться: молча стёртая свежая жалоба
    на камеру — такой же провал, как вечно живущий адрес."""

    def setUp(self):
        super().setUp()
        self.now = time.time()
        self.conn = sqlite3.connect(api.DB_PATH)

    def tearDown(self):
        self.conn.close()

    def sweep(self):
        conn = api.db()
        try:
            return api.enforce_retention(conn, self.now)
        finally:
            conn.close()

    def ago(self, days):
        return self.now - days * DAY

    def count(self, sql, args=()):
        return self.conn.execute(sql, args).fetchone()[0]

    def test_feedback_older_than_ceiling_goes_whole_whatever_its_status(self):
        """В тексте бывают место и время проезда («Не предупредила») и телефон —
        вырезать личное из свободного текста нельзя, поэтому строка уходит
        целиком, и неразобранная тоже."""
        old = api.LIVE_MAX_DAYS + 1
        for message, days, status in (("старое новое", old, "new"),
                                      ("старое отвеченное", old, "answered"),
                                      ("свежее", api.LIVE_MAX_DAYS - 1, "new")):
            self.conn.execute("INSERT INTO feedback(message, contact, app_version, device, "
                              "received, status) VALUES(?, '+998 90 000 00 00', '2.3', 'd1', ?, ?)",
                              (message, self.ago(days), status))
        self.conn.commit()
        self.assertEqual(self.sweep()["feedback"], 2)
        left = [row[0] for row in self.conn.execute("SELECT message FROM feedback")]
        self.assertEqual(left, ["свежее"])

    def test_old_camera_report_resolved_goes_unresolved_loses_device_and_ip(self):
        old, fresh = self.ago(api.LIVE_MAX_DAYS + 5), self.ago(10)
        rows = ((7, "gone", "dev-a", "10.0.0.1", old, 1),            # разобрана
                (7, "gone", "dev-b", "10.0.0.2", old, 2),            # отклонена
                (8, "wrong_location", "dev-c", "10.0.0.3", old, 0),  # ждёт модератора
                (8, "wrong_location", "dev-d", "10.0.0.4", fresh, 0))
        for camera_id, reason, device, ip, received, resolved in rows:
            self.conn.execute("INSERT INTO camera_reports(camera_id, reason, lat, lon, "
                              "db_version, device, received, ip, resolved) "
                              "VALUES(?, ?, 41.3, 69.2, 11, ?, ?, ?, ?)",
                              (camera_id, reason, device, received, ip, resolved))
        self.conn.commit()
        done = self.sweep()
        self.assertEqual((done["camera_reports"], done["camera_reports_stripped"]), (2, 1))
        left = self.conn.execute("SELECT camera_id, reason, device, ip, received, lat, resolved "
                                 "FROM camera_reports ORDER BY received").fetchall()
        self.assertEqual(left, [(8, "wrong_location", "", "", old, 41.3, 0),
                                (8, "wrong_location", "dev-d", "10.0.0.4", fresh, 41.3, 0)],
                         "неразобранная жалоба — сигнал очереди: камера, причина и время остаются")
        self.assertEqual(self.sweep()["camera_reports_stripped"], 0, "повторный проход — без работы")

    def test_usage_stats_and_metrics_have_their_ceilings(self):
        for device, days in (("old", api.LIVE_MAX_DAYS + 1), ("new", api.LIVE_MAX_DAYS - 1)):
            self.conn.execute("INSERT INTO usage_stats(device, day, received) VALUES(?, '2026-08-01', ?)",
                              (device, self.ago(days)))
        for device, days in (("old", api.METRICS_KEEP_DAYS + 1), ("new", api.METRICS_KEEP_DAYS - 1)):
            self.conn.execute("INSERT INTO metrics(device, kind, received, payload) "
                              "VALUES(?, 'metric', ?, '{}')", (device, self.ago(days)))
        self.conn.commit()
        self.sweep()
        self.assertEqual([r[0] for r in self.conn.execute("SELECT device FROM usage_stats")], ["new"])
        self.assertEqual([r[0] for r in self.conn.execute("SELECT device FROM metrics")], ["new"])

    def test_metrics_go_even_when_no_new_metrics_arrive(self):
        """Раньше метрики чистились только в POST /api/metrics: выключи их
        пультом — и строки с UUID жили бы вечно."""
        self.conn.execute("INSERT INTO metrics(device, kind, received, payload) "
                          "VALUES('d', 'metric', ?, '{}')", (self.ago(400),))
        self.conn.commit()
        self.sweep()
        self.assertEqual(self.count("SELECT COUNT(*) FROM metrics"), 0)

    def test_ban_goes_when_expired_and_never_outlives_a_month(self):
        rows = (("ip", "10.1.1.1", self.now - 60, self.ago(1)),          # истёк
                ("device", "live", self.now + 3600, self.now),            # действует
                ("ip", "10.2.2.2", self.now + 365 * DAY, self.ago(api.BAN_MAX_DAYS + 1)))
        for kind, value, until, created in rows:
            self.conn.execute("INSERT INTO blocked(kind, value, until, note, created) "
                              "VALUES(?, ?, ?, '', ?)", (kind, value, until, created))
        self.conn.commit()
        self.sweep()
        self.assertEqual([r[0] for r in self.conn.execute("SELECT value FROM blocked")], ["live"])
        self.assertTrue(api.is_blocked(self.conn, "", "live", self.now), "живой бан обязан работать")

    def test_report_backstop_takes_its_votes(self):
        """Метку, продлённую модератором за все сроки, всё равно снимает
        потолок по created — вместе с голосами (в них тоже UUID и адрес)."""
        for device, created in (("old", self.ago(api.LIVE_MAX_DAYS + 1)), ("new", self.now)):
            cur = self.conn.execute("INSERT INTO reports(lat, lon, created, expires, device, ip) "
                                    "VALUES(41.3, 69.2, ?, ?, ?, '10.0.0.1')",
                                    (created, self.now + 3600, device))
            self.conn.execute("INSERT INTO votes(report_id, device, value, ts, ip) "
                              "VALUES(?, ?, 1, ?, '10.0.0.9')", (cur.lastrowid, device + "-voter", created))
        self.conn.commit()
        self.sweep()
        self.assertEqual([r[0] for r in self.conn.execute("SELECT device FROM reports")], ["new"])
        self.assertEqual([r[0] for r in self.conn.execute("SELECT device FROM votes")], ["new-voter"])

    def test_cng_goes_without_new_cng_posts(self):
        rows = (("a", self.ago(2), self.ago(2) + 3600),                          # погасла позавчера
                ("b", self.ago(api.LIVE_MAX_DAYS + 1), self.now + 3600),         # потолок по created
                ("c", self.now, self.now + 3600))                                # живая
        for device, created, expires in rows:
            self.conn.execute("INSERT INTO cng(station, lat, lon, kind, created, expires, device, ip) "
                              "VALUES('41.3000,69.2000', 41.3, 69.2, 'gas', ?, ?, ?, '10.0.0.1')",
                              (created, expires, device))
        self.conn.commit()
        self.sweep()
        self.assertEqual([r[0] for r in self.conn.execute("SELECT device FROM cng")], ["c"])

    def test_sweep_rides_the_mobile_poll_once_an_hour(self):
        """Проход живёт в той же чистке, что и погасшие метки: не на каждый
        запрос, а раз в RETENTION_SWEEP_SECONDS."""
        insert = ("INSERT INTO feedback(message, device, received) VALUES('старое', 'd', ?)",
                  (self.ago(api.LIVE_MAX_DAYS + 1),))
        self.conn.execute(*insert)
        self.conn.commit()
        with api._cleanup_lock:
            api._last_retention = 0.0
        self.assertEqual(_call(self.port, "GET", "/api/mobile")[0], 200)
        api.wait_maintenance()
        self.assertEqual(self.count("SELECT COUNT(*) FROM feedback"), 0, "первый опрос проходит сроки")
        self.conn.execute(*insert)
        self.conn.commit()
        with api._mobile_lock:
            api._mobile_cache = None
        self.assertEqual(_call(self.port, "GET", "/api/mobile")[0], 200)
        api.wait_maintenance()
        self.assertEqual(self.count("SELECT COUNT(*) FROM feedback"), 1,
                         "второй опрос в пределах часа базу сроков не трогает")


class RetentionDocTest(unittest.TestCase):
    """RETENTION.md — единый источник правды о сроках; эти тесты не дают ему
    разойтись с кодом, со схемой и со сроками резервных копий."""

    def test_every_table_on_the_server_has_a_row(self):
        doc = retention_doc()
        sources = sorted(name for name in os.listdir(SERVER_DIR)
                         if name.endswith(".py") and not name.startswith("test_"))
        missing = {}
        for filename in sources:
            absent = created_tables(filename) - set(doc)
            if absent:
                missing[filename] = sorted(absent)
        self.assertEqual(missing, {}, "новая таблица без строки в RETENTION.md")
        self.assertTrue({"feedback", "camera_reports", "overrides"} <= set(doc), "разбор md сломан")

    def test_every_api_table_has_a_ceiling_in_code_equal_to_the_doc(self):
        doc = retention_doc()
        self.assertEqual(created_tables("api.py"), set(api.RETENTION_DAYS),
                         "таблица api.py без записи в api.RETENTION_DAYS")
        for table, days in api.RETENTION_DAYS.items():
            self.assertEqual(doc[table], days, f"{table}: RETENTION.md и код разошлись")
        self.assertEqual(doc["bot_limits"], telegram_bot.BOT_LIMITS_KEEP_DAYS)

    def test_tables_with_device_columns_have_a_ceiling(self):
        """По живой схеме, а не по списку: колонка ip, добавленная миграцией
        в «бессрочную» таблицу, тоже должна покраснеть."""
        doc = retention_doc()
        saved = api.DB_PATH, api.TRAFFIC_DB_PATH
        work = tempfile.mkdtemp()
        try:
            api.DB_PATH = os.path.join(work, "reports.db")
            api.TRAFFIC_DB_PATH = os.path.join(work, "traffic.db")
            api.init_db()
            api.init_traffic_db()
            for path in (api.DB_PATH, api.TRAFFIC_DB_PATH):
                conn = sqlite3.connect(path)
                try:
                    tables = [r[0] for r in conn.execute(
                        "SELECT name FROM sqlite_master WHERE type = 'table' "
                        "AND name NOT LIKE 'sqlite_%'")]
                    for table in tables:
                        columns = {r[1] for r in conn.execute(f"PRAGMA table_info({table})")}
                        if columns & DEVICE_COLUMNS:
                            self.assertIsInstance(doc.get(table), int,
                                                  f"{table}: поля устройства без срока")
                finally:
                    conn.close()
        finally:
            api.DB_PATH, api.TRAFFIC_DB_PATH = saved
            shutil.rmtree(work, ignore_errors=True)
        bot = telegram_bot.open_db(":memory:")
        try:
            columns = {r[1] for r in bot.execute("PRAGMA table_info(bot_limits)")}
        finally:
            bot.close()
        self.assertIn("who", columns, "хэш человека в bot_limits — псевдоустройство")
        self.assertIsInstance(doc["bot_limits"], int)
        self.assertIsInstance(doc["blocked"], int, "в blocked.value лежат UUID и адреса")

    def test_ceiling_holds_together_with_backups(self):
        """90 дней обещаны вместе с копиями: строка, удалённая из базы,
        ещё лежит в ночной копии на VPS и в копии у владельца."""
        self.assertEqual(api.RETENTION_CEILING_DAYS, 90)
        self.assertLessEqual(api.LIVE_MAX_DAYS + api.BACKUP_MAX_DAYS, api.RETENTION_CEILING_DAYS)
        doc = retention_doc()
        self.assertLessEqual(max(d for d in doc.values() if d is not None), api.LIVE_MAX_DAYS)
        with open(os.path.join(SERVER_DIR, "backup_db.sh"), encoding="utf-8") as handle:
            vps_copies = int(re.search(r"tail -n \+(\d+)", handle.read()).group(1)) - 1
        with open(os.path.join(SERVER_DIR, "pull_backup.sh"), encoding="utf-8") as handle:
            offsite_days = int(re.search(r"^KEEP_DAYS=(\d+)$", handle.read(), re.M).group(1))
        self.assertEqual(vps_copies, 7)
        self.assertLessEqual(vps_copies, api.BACKUP_MAX_DAYS, "ночных копий на VPS больше, чем заложено")
        # +3: mtime — время забора (до суток после снимка), find -mtime +N
        # срабатывает на N+1-е сутки, запуск — раз в сутки.
        self.assertLessEqual(offsite_days + 3, api.BACKUP_MAX_DAYS,
                             "копия у владельца живёт дольше, чем заложено в потолок")

    def test_doc_parser_rejects_a_vague_ceiling(self):
        with tempfile.NamedTemporaryFile("w", suffix=".md", delete=False, encoding="utf-8") as handle:
            handle.write("## Таблицы и файлы\n\n| `x` | a | b | c | пару месяцев | d | e |\n")
        try:
            with self.assertRaises(AssertionError):
                retention_doc(handle.name)
        finally:
            os.unlink(handle.name)


class TrafficTest(ServerTestBase):
    """Куски следа для пробок. Важнее формы — то, чего сервер НЕ должен
    сделать: сохранить устройство, поездку, время или точку за границей."""

    @staticmethod
    def piece(lat=41.3110, lon=69.2790, n=6, step=0.0006, dt=8, extra=None):
        p = {"p": [[lat + i * step, lon, i * dt, 40] for i in range(n)]}
        if extra:
            p.update(extra)
        return p

    def stored(self):
        conn = sqlite3.connect(api.TRAFFIC_DB_PATH)
        rows = conn.execute("SELECT points FROM traffic_pieces").fetchall()
        conn.close()
        return [json.loads(r[0]) for r in rows]

    def test_accepts_clean_piece_and_stores_only_numbers(self):
        status, body = _call(self.port, "POST", "/api/traffic",
                             {"v": 1, "device": "abc", "trip": 7,
                              "pieces": [self.piece(extra={"device": "abc", "ts": 1760000000})]})
        self.assertEqual((status, body.get("accepted")), (200, 1))
        rows = self.stored()
        self.assertEqual(len(rows), 1)
        self.assertTrue(all(len(point) == 4 for point in rows[0]))
        raw = json.dumps(rows)
        for leak in ("device", "abc", "trip", "ts", "1760000000"):
            self.assertNotIn(leak, raw)

    def test_rejects_bad_envelope(self):
        for payload in ({"v": 2, "pieces": []}, {"pieces": []}, {"v": 1, "pieces": "x"}):
            status, _ = _call(self.port, "POST", "/api/traffic", payload)
            self.assertEqual(status, 400)

    def labels(self):
        conn = sqlite3.connect(api.TRAFFIC_DB_PATH)
        rows = conn.execute("SELECT src, gen FROM traffic_pieces ORDER BY id").fetchall()
        conn.close()
        return rows

    def test_piece_carries_a_source_label_and_no_address(self):
        """Метка источника — 8 знаков HMAC: один адрес — одна метка, разные —
        разные; самого адреса в базе нет ни в каком виде."""
        for i, ip in enumerate(("10.7.7.1", "10.7.7.1", "10.7.7.2")):
            _call(self.port, "POST", "/api/traffic", {"v": 1, "pieces": [self.piece(lat=41.40 + i * 0.01)]}, ip=ip)
        (a, gen_a), (b, gen_b), (c, gen_c) = self.labels()
        self.assertRegex(a, r"^[0-9a-f]{8}$")
        self.assertEqual(a, b, "тот же адрес — тот же источник")
        self.assertNotEqual(a, c, "другой адрес — другой источник")
        self.assertEqual(len({gen_a, gen_b, gen_c}), 1)
        self.assertGreater(gen_a, 0)
        self.assertNotEqual(a, hashlib.sha256(b"10.7.7.1").hexdigest()[:8], "без соли метку не подобрать")
        with open(api.TRAFFIC_DB_PATH, "rb") as f:
            raw = f.read()
        for wal in (api.TRAFFIC_DB_PATH + "-wal",):
            if os.path.exists(wal):
                with open(wal, "rb") as f:
                    raw += f.read()
        self.assertNotIn(b"10.7.7.", raw, "адрес не хранится")

    def test_source_salt_lives_in_memory_and_no_longer_than_a_day(self):
        saved = api._traffic_salt
        try:
            api._traffic_salt = None
            first, gen = api.traffic_source("10.7.8.1", 1_000_000.0)
            self.assertEqual(api.traffic_source("10.7.8.1", 1_000_000.0 + api.TRAFFIC_SALT_SECONDS - 1), (first, gen))
            later, gen2 = api.traffic_source("10.7.8.1", 1_000_000.0 + api.TRAFFIC_SALT_SECONDS)
            self.assertNotEqual((first, gen), (later, gen2), "через сутки соль новая — метки не связать")
            api._traffic_salt = None                      # рестарт процесса
            self.assertNotEqual(api.traffic_source("10.7.8.1", 1_000_000.0)[0], first)
            self.assertEqual(api.traffic_source("", 1_000_000.0), ("", 0), "нет адреса — общий источник")
            self.assertLessEqual(api.TRAFFIC_SOURCE_HEX, 8)
        finally:
            api._traffic_salt = saved

    def test_source_columns_are_added_to_an_old_database_once(self):
        saved = api.TRAFFIC_DB_PATH
        work = tempfile.mkdtemp()
        try:
            api.TRAFFIC_DB_PATH = os.path.join(work, "traffic.db")
            conn = sqlite3.connect(api.TRAFFIC_DB_PATH)
            conn.execute("""CREATE TABLE traffic_pieces(id INTEGER PRIMARY KEY AUTOINCREMENT,
                received REAL NOT NULL, points TEXT NOT NULL)""")
            conn.execute("INSERT INTO traffic_pieces(received, points) VALUES(1, '[]')")
            conn.commit()
            conn.close()
            api.init_traffic_db()
            api.init_traffic_db()
            conn = sqlite3.connect(api.TRAFFIC_DB_PATH)
            self.assertEqual(conn.execute("SELECT src, gen FROM traffic_pieces").fetchall(), [("", 0)],
                             "старый кусок — без метки: общий источник")
            conn.close()
        finally:
            api.TRAFFIC_DB_PATH = saved
            shutil.rmtree(work, ignore_errors=True)

    def test_skips_bad_pieces_keeps_good(self):
        outside = self.piece(lat=55.75, lon=37.61)            # Москва
        short = self.piece(n=2)
        late_start = {"p": [[41.31, 69.27, 5, 40], [41.311, 69.27, 10, 40], [41.312, 69.27, 15, 40]]}
        teleport = {"p": [[41.31, 69.27, 0, 40], [41.40, 69.27, 1, 40], [41.41, 69.27, 2, 40]]}
        status, body = _call(self.port, "POST", "/api/traffic",
                             {"v": 1, "pieces": [outside, short, late_start, teleport, self.piece()]})
        self.assertEqual((status, body.get("accepted")), (200, 1))
        self.assertEqual(len(self.stored()), 1)

    def test_ip_quota(self):
        old = api.TRAFFIC_PIECES_PER_IP_DAY
        api.TRAFFIC_PIECES_PER_IP_DAY = 2
        try:
            status, body = _call(self.port, "POST", "/api/traffic",
                                 {"v": 1, "pieces": [self.piece(lat=41.31 + i * 0.01) for i in range(3)]},
                                 ip="10.0.0.9")
            self.assertEqual(body.get("accepted"), 2)
            status, body = _call(self.port, "POST", "/api/traffic",
                                 {"v": 1, "pieces": [self.piece(lat=41.35)]}, ip="10.0.0.10")
            self.assertEqual(body.get("accepted"), 1, "лимит — на адрес, а не на всех")
        finally:
            api.TRAFFIC_PIECES_PER_IP_DAY = old

    def test_repeat_of_a_lost_answer_is_stored_once(self):
        """Ответ потерялся — телефон шлёт ту же пачку снова: одна машина не
        набирает «два независимых куска» сама с собой."""
        batch = {"v": 1, "pieces": [self.piece(), self.piece(lat=41.32)]}
        status, body = _call(self.port, "POST", "/api/traffic", batch)
        self.assertEqual((status, body.get("accepted")), (200, 2))
        status, body = _call(self.port, "POST", "/api/traffic", batch)
        self.assertEqual(status, 200, "повтор — не ошибка: телефон должен снять его с очереди")
        self.assertEqual(body.get("accepted"), 0)
        self.assertEqual(len(self.stored()), 2)
        # Внутри одной пачки — тоже.
        status, body = _call(self.port, "POST", "/api/traffic",
                             {"v": 1, "pieces": [self.piece(lat=41.33)] * 2})
        self.assertEqual(body.get("accepted"), 1)
        self.assertEqual(len(self.stored()), 3)

    def test_repeat_does_not_spend_the_address_quota(self):
        old = api.TRAFFIC_PIECES_PER_IP_DAY
        api.TRAFFIC_PIECES_PER_IP_DAY = 2
        try:
            first = {"v": 1, "pieces": [self.piece(lat=41.36)]}
            _call(self.port, "POST", "/api/traffic", first, ip="10.0.0.21")
            _call(self.port, "POST", "/api/traffic", first, ip="10.0.0.21")
            status, body = _call(self.port, "POST", "/api/traffic",
                                 {"v": 1, "pieces": [self.piece(lat=41.37)]}, ip="10.0.0.21")
            self.assertEqual(body.get("accepted"), 1, "повтор не съел квоту адреса")
        finally:
            api.TRAFFIC_PIECES_PER_IP_DAY = old

    def test_seen_marks_expire(self):
        old = api.TRAFFIC_SEEN_TTL
        api.TRAFFIC_SEEN_TTL = -1
        try:
            batch = {"v": 1, "pieces": [self.piece()]}
            _call(self.port, "POST", "/api/traffic", batch)
            status, body = _call(self.port, "POST", "/api/traffic", batch)
            self.assertEqual(body.get("accepted"), 1, "отпечаток истёк — кусок снова новый")
        finally:
            api.TRAFFIC_SEEN_TTL = old
        conn = sqlite3.connect(api.TRAFFIC_DB_PATH)
        rows = conn.execute("SELECT * FROM traffic_seen").fetchall()
        conn.close()
        self.assertTrue(all(len(row) == 2 for row in rows), "в отпечатке — только хэш и время приёма")

class RoadEventsTest(ServerTestBase):
    """Перекрытия и ремонт (12б.5): свой список, свои сроки, курс отметившего."""

    def report(self, rtype, device="d1", lat=41.31, lon=69.25, **extra):
        body = {"lat": lat, "lon": lon, "device": device, "type": rtype}
        body.update(extra)
        return _call(self.port, "POST", "/api/report", body)

    def test_old_clients_never_see_road_events(self):
        """Старые сборки читают незнакомый тип как «радар» — в /api/mobile
        перекрытию и ремонту не место."""
        self.report("closure")
        self.report("radar", device="d2", lat=41.35)
        _, mobile = _call(self.port, "GET", "/api/mobile")
        self.assertEqual([r["type"] for r in mobile["reports"]], ["radar"])
        _, road = _call(self.port, "GET", "/api/road")
        self.assertEqual([r["type"] for r in road["reports"]], ["closure"])

    def test_course_travels_and_garbage_is_unknown(self):
        self.report("closure", course=93.5)
        self.report("roadwork", device="d2", lat=41.35, course=999)
        _, road = _call(self.port, "GET", "/api/road")
        courses = sorted(r["course"] for r in road["reports"])
        self.assertEqual(courses, [-1, 93.5], "курс вне 0…360 — неизвестен, а не 999")

    def test_lifetimes_probation_and_full(self):
        api._probation_cache = (time.time(), True)     # испытательный срок включён
        try:
            _, made = self.report("roadwork")
            conn = sqlite3.connect(api.DB_PATH)
            created, expires = conn.execute(
                "SELECT created, expires FROM reports WHERE id = ?", (made["id"],)).fetchone()
            conn.close()
            self.assertAlmostEqual(expires - created, 24 * 3600, delta=5, msg="ремонт: сутки на испытании")
            full = api.lifecycle_expires(created, expires, "roadwork", True, created + 3600)
            self.assertAlmostEqual(full - created, 7 * 86400, delta=5,
                                   msg="подтверждённый ремонт — неделя, MAX_LIFE его не режет")
            self.assertAlmostEqual(api.lifecycle_expires(created, created + 3 * 3600, "closure", True,
                                                         created + 600) - created, 12 * 3600, delta=5)
        finally:
            api._probation_cache = (0.0, None)

    def test_road_events_do_not_lock_the_radar_button(self):
        """Ремонт живёт неделю: три своих ремонта не запирают «Радар!»."""
        for index in range(3):
            conn = sqlite3.connect(api.DB_PATH)
            now = time.time()
            conn.execute("INSERT INTO reports(lat, lon, created, expires, device, type, ip, active) "
                         "VALUES(?,?,?,?,?,?,?,1)",
                         (41.30 + index * 0.02, 69.2, now - 600, now + 86400, "me", "roadwork", "1.1.1.1"))
            conn.commit()
            conn.close()
        status, _ = self.report("radar", device="me", lat=41.40)
        self.assertEqual(status, 200)

    def test_refine_moves_point_between_lists(self):
        """«Радар!» → «Что это было?» → «перекрыто»: та же точка уходит из
        списка камер в список дороги — только по явному amend_id."""
        _, made = self.report("radar", device="me")
        status, amended = self.report("closure", device="me", amend_id=made["id"])
        self.assertEqual(status, 200)
        self.assertTrue(amended.get("amended"))
        _, mobile = _call(self.port, "GET", "/api/mobile")
        _, road = _call(self.port, "GET", "/api/road")
        self.assertEqual(mobile["reports"], [])
        self.assertEqual([r["id"] for r in road["reports"]], [made["id"]])


    def test_implicit_amend_never_crosses_camera_road_boundary(self):
        """«Ремонт» рукой в 300 м от своего свежего «Радар!» — новая точка,
        а не переписанный радар: иначе радар пропадал у всех."""
        _, radar = self.report("radar", device="me")
        conn = sqlite3.connect(api.DB_PATH)
        conn.execute("UPDATE reports SET created = created - 200")   # мимо «не чаще 120 с»
        conn.commit()
        conn.close()
        status, road = self.report("roadwork", device="me", lat=41.3125)
        self.assertEqual(status, 200)
        self.assertFalse(road.get("amended"))
        _, mobile = _call(self.port, "GET", "/api/mobile")
        self.assertEqual([r["id"] for r in mobile["reports"]], [radar["id"]], "радар жив")

    def test_crossing_amend_takes_new_type_lifetime(self):
        api._probation_cache = (time.time(), False)     # испытательный срок выключен
        try:
            _, made = self.report("radar", device="me")
            self.report("closure", device="me", amend_id=made["id"])
            conn = sqlite3.connect(api.DB_PATH)
            created, expires = conn.execute(
                "SELECT created, expires FROM reports WHERE id = ?", (made["id"],)).fetchone()
            conn.close()
            self.assertAlmostEqual(expires - created, api.PROBATION_TTLS["closure"], delta=5,
                                   msg="срок перекрытия, а не радара; дороге — всегда испытательный")
        finally:
            api._probation_cache = (0.0, None)

    def test_road_events_have_their_own_ip_cap(self):
        """Дюжина ремонтов за одним адресом не запирает «Радар!» всем за ним."""
        conn = sqlite3.connect(api.DB_PATH)
        now = time.time()
        for index in range(api.MAX_ACTIVE_PER_IP):
            conn.execute("INSERT INTO reports(lat, lon, created, expires, device, type, ip, active) "
                         "VALUES(?,?,?,?,?,?,?,1)",
                         (41.20 + index * 0.01, 69.1, now - 600, now + 86400, f"d{index}", "roadwork",
                          "127.0.0.1"))
        conn.commit()
        conn.close()
        status, _ = self.report("radar", device="fresh", lat=41.45)
        self.assertEqual(status, 200)
        status, _ = self.report("roadwork", device="fresh2", lat=41.46)
        self.assertEqual(status, 429, "свой кап дороги — исчерпан")

    # --- «Ещё перекрыто?» после проезда: голос водителя по событию дороги ---

    def vote(self, rid, device, value, ip, kind="pass"):
        return _call(self.port, "POST", "/api/vote",
                     {"id": rid, "device": device, "value": value, "kind": kind}, ip=ip)

    def road_item(self, rid):
        _, road = _call(self.port, "GET", "/api/road")
        return next((r for r in road["reports"] if r["id"] == rid), None)

    def stored(self, rid):
        conn = sqlite3.connect(api.DB_PATH)
        row = conn.execute("SELECT created, expires, active FROM reports WHERE id = ?",
                           (rid,)).fetchone()
        conn.close()
        return row

    def test_pass_yes_confirms_road_event_by_independent_driver_only(self):
        """«Да» после проезда — тот же лайк, что у радара: свой адрес не
        подтверждает, чужое устройство И адрес — полный срок и confirmed."""
        api._probation_cache = (time.time(), True)
        try:
            _, made = _call(self.port, "POST", "/api/report",
                            {"lat": 41.31, "lon": 69.25, "device": "owner", "type": "roadwork"},
                            ip="10.5.1.1")
            rid = made["id"]
            status, _ = self.vote(rid, "same-wifi", 1, ip="10.5.1.1")
            self.assertEqual(status, 200)
            self.assertFalse(self.road_item(rid)["confirmed"], "свой адрес подтвердил свой ремонт")
            status, _ = self.vote(rid, "stranger", 1, ip="10.5.1.2")
            self.assertEqual(status, 200)
            self.assertTrue(self.road_item(rid)["confirmed"])
            created, expires, _ = self.stored(rid)
            self.assertAlmostEqual(expires - created, api.REPORT_TTLS["roadwork"], delta=60,
                                   msg="подтверждённый ремонт — полный срок")
            conn = sqlite3.connect(api.DB_PATH)
            kind = conn.execute("SELECT kind FROM votes WHERE report_id = ? AND device = 'stranger'",
                                (rid,)).fetchone()[0]
            conn.close()
            self.assertEqual(kind, "pass", "модератор видит голос после проезда")
        finally:
            api._probation_cache = (0.0, None)

    def test_road_list_counts_independent_confirmers_like_the_router(self):
        """/api/road отдаёт ЧИСЛО независимых подтверждений (28.10): телефон
        пускает перекрытие в выбор пути только с двух — как маршрутизатор
        (CLOSURE_MIN_CONFIRMERS). Свой адрес, свой UUID и второй UUID за
        чужим уже посчитанным адресом не в счёт; confirmed — как был."""
        import traffic_speeds
        _, made = _call(self.port, "POST", "/api/report",
                        {"lat": 41.31, "lon": 69.25, "device": "owner", "type": "closure", "course": 90},
                        ip="10.7.0.1")
        rid = made["id"]
        item = self.road_item(rid)
        self.assertEqual(item["confirmers"], 0)
        self.assertFalse(item["confirmed"])
        self.vote(rid, "same-wifi", 1, ip="10.7.0.1")        # свой адрес
        self.assertEqual(self.road_item(rid)["confirmers"], 0)
        self.vote(rid, "stranger", 1, ip="10.7.0.2")
        item = self.road_item(rid)
        self.assertEqual(item["confirmers"], 1)
        self.assertTrue(item["confirmed"], "отметка и голос — с одного независимого, как раньше")
        self.vote(rid, "stranger-rotated", 1, ip="10.7.0.2")  # ротация UUID за тем же адресом
        self.assertEqual(self.road_item(rid)["confirmers"], 1)
        # Маршрутизатор на той же базе с одним подтверждением перекрытие не штрафует.
        self.assertEqual(traffic_speeds.confirmed_events(api.DB_PATH, time.time()), [])
        self.vote(rid, "second", 1, ip="10.7.0.3")
        self.assertEqual(self.road_item(rid)["confirmers"], 2)
        self.assertEqual([e[0] for e in traffic_speeds.confirmed_events(api.DB_PATH, time.time())], [rid],
                         "тот же счёт: с двумя — и в /api/road, и у маршрутизатора")
        # Старые поля на месте, в /api/mobile поле не появилось.
        self.assertTrue({"id", "lat", "lon", "created", "expires", "up", "down", "type",
                         "confirmed", "course"} <= set(item))
        self.report("radar", device="r1", lat=41.40)
        _, mobile = _call(self.port, "GET", "/api/mobile")
        self.assertNotIn("confirmers", mobile["reports"][0])

    def test_phone_closure_threshold_equals_the_router(self):
        """Один порог «2 независимых» везде: AppConfig.roadClosureRouteConfirmers
        на телефоне — то же число, что CLOSURE_MIN_CONFIRMERS маршрутизатора."""
        import traffic_config
        path = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "RadarMap", "Support", "AppConfig.swift")
        with open(path, encoding="utf-8") as f:
            match = re.search(r"static let roadClosureRouteConfirmers\s*=\s*(\d+)", f.read())
        self.assertIsNotNone(match, "константа порога пропала из AppConfig.swift")
        self.assertEqual(int(match.group(1)), traffic_config.CLOSURE_MIN_CONFIRMERS)

    def test_pass_noes_cut_life_and_hide_road_event(self):
        """«Нет» с нового адреса срезает срок, три разных адреса снимают
        событие из /api/road — как у радара."""
        _, made = self.report("closure", device="owner")
        rid = made["id"]
        _, start, _ = self.stored(rid)
        self.vote(rid, "n1", -1, ip="10.5.2.1")
        self.assertAlmostEqual(self.stored(rid)[1], start - api.DOWN_PENALTY, delta=5)
        self.vote(rid, "n2", -1, ip="10.5.2.2")
        self.assertIsNotNone(self.road_item(rid), "два адреса — ещё не кворум")
        status, body = self.vote(rid, "n3", -1, ip="10.5.2.3")
        self.assertEqual(status, 200)
        self.assertFalse(body["active"])
        self.assertIsNone(self.road_item(rid), "открытая дорога ушла из списка")
        status, _ = self.vote(rid, "late", 1, ip="10.5.2.4")
        self.assertEqual(status, 404, "голос за снятое событие не воскрешает его")

    def test_noes_from_one_address_do_not_hide_road_event(self):
        _, made = self.report("roadwork", device="owner")
        rid = made["id"]
        for device in ("r1", "r2", "r3"):
            _, body = self.vote(rid, device, -1, ip="10.5.3.3")
        self.assertTrue(body["active"], "ротация UUID с одного адреса — не кворум")

    def _seed_old_yes(self, rid, count, age):
        conn = sqlite3.connect(api.DB_PATH)
        for index in range(count):
            conn.execute("INSERT INTO votes(report_id, device, value, ts, ip, kind) "
                         "VALUES(?,?,1,?,?,'pass')",
                         (rid, f"old{index}", time.time() - age, f"10.6.0.{index + 1}"))
        conn.execute("UPDATE reports SET up = ? WHERE id = ?", (count, rid))
        conn.commit()
        conn.close()

    def test_old_confirmations_do_not_shield_finished_roadwork(self):
        """Пять «да» понедельника не держат закончившийся в пятницу ремонт:
        кворум дороги меряется по свежему окну."""
        _, made = self.report("roadwork", device="owner")
        rid = made["id"]
        self._seed_old_yes(rid, 5, age=api.ROAD_VOTE_FRESH + 3600)
        for index in range(3):
            _, body = self.vote(rid, f"fri{index}", -1, ip=f"10.6.1.{index + 1}")
        self.assertFalse(body["active"], "старые подтверждения заслонили открытую дорогу")
        self.assertEqual(body["up"], 5, "счётчик голосов — по-прежнему за всё время")

    def test_fresh_confirmations_still_outweigh_noes(self):
        _, made = self.report("roadwork", device="owner")
        rid = made["id"]
        self._seed_old_yes(rid, 4, age=600)
        for index in range(3):
            _, body = self.vote(rid, f"n{index}", -1, ip=f"10.6.2.{index + 1}")
        self.assertTrue(body["active"], "четыре свежих «да» против трёх «нет» — ремонт идёт")

    def test_radar_quorum_still_counts_every_vote(self):
        """Окно — только у дороги: у поста все голоса в счёте, как было (радар
        и тренога с 82 живут по своему правилу «Уже нет»)."""
        _, made = self.report("post", device="owner")
        rid = made["id"]
        self._seed_old_yes(rid, 4, age=api.ROAD_VOTE_FRESH + 3600)
        for index in range(3):
            _, body = self.vote(rid, f"n{index}", -1, ip=f"10.6.3.{index + 1}")
        self.assertTrue(body["active"], "кворум радара изменился")

class CngTest(ServerTestBase):
    """Метан на АГНКС (12б.4): тот же цикл доверия, что у радаров, и ответ
    без устройства, адреса и времени отметки."""

    STATION = {"lat": 41.31234, "lon": 69.25678}

    def post(self, kind, device="d1", **extra):
        body = dict(self.STATION, kind=kind, device=device)
        body.update(extra)
        return _call(self.port, "POST", "/api/cng", body)

    def stations(self):
        _, answer = _call(self.port, "GET", "/api/cng")
        return answer["stations"]

    def test_status_and_queue_per_station(self):
        self.assertEqual(self.post("gas")[0], 200)
        self.assertEqual(self.post("queue30", device="d2")[0], 200)
        [station] = self.stations()
        self.assertEqual(station["status"], "gas")
        self.assertEqual(station["queue"], 30)
        self.assertEqual(station["status_age"], 5, "возраст — ступенью 5 мин, не точным временем")
        self.assertEqual(station["queue_age"], 5)

    def test_answer_has_no_device_ip_or_time(self):
        self.post("nogas", device="secret-device")
        _, _, body = _get_raw(self.port, "/api/cng")
        text = body.decode()
        for leak in ("secret-device", "device", "ip", "127.0.0.1", "created", "expires"):
            self.assertNotIn(leak, text, f"в ответе {leak!r}")

    def test_own_change_of_mind_replaces_not_adds(self):
        self.post("gas")
        self.post("nogas")
        [station] = self.stations()
        self.assertEqual(station["status"], "nogas", "передумал — это не второй голос")
        conn = sqlite3.connect(api.DB_PATH)
        live = conn.execute("SELECT COUNT(*) FROM cng WHERE active = 1").fetchone()[0]
        conn.close()
        self.assertEqual(live, 1)

    def test_probation_and_independent_confirmation(self):
        self.post("gas", device="a")
        conn = sqlite3.connect(api.DB_PATH)
        created, expires = conn.execute("SELECT created, expires FROM cng").fetchone()
        conn.close()
        self.assertAlmostEqual(expires - created, api.CNG_PROBATION_TTL["status"], delta=5)
        self.assertFalse(self.stations()[0]["confirmed"])
        # Второй голос с другого устройства, но того же адреса — не подтверждение.
        self.post("gas", device="b")
        self.assertFalse(self.stations()[0]["confirmed"], "тот же адрес — не независимый")
        conn = sqlite3.connect(api.DB_PATH)
        conn.execute("UPDATE cng SET ip = '10.0.0.9' WHERE device = 'b'")
        conn.commit()
        conn.close()
        self.post("gas", device="c")   # пересчёт: c с 127.0.0.1, b с 10.0.0.9 — независимы
        self.assertTrue(self.stations()[0]["confirmed"])
        conn = sqlite3.connect(api.DB_PATH)
        created, expires = conn.execute("SELECT created, expires FROM cng WHERE device = 'b'").fetchone()
        conn.close()
        self.assertAlmostEqual(expires - created, api.CNG_FULL_TTL["status"], delta=5)

    def test_queue_lives_shorter_than_status(self):
        self.assertLess(api.CNG_FULL_TTL["queue"], api.CNG_FULL_TTL["status"])
        self.post("queue60")
        conn = sqlite3.connect(api.DB_PATH)
        created, expires = conn.execute("SELECT created, expires FROM cng").fetchone()
        conn.close()
        self.assertAlmostEqual(expires - created, api.CNG_PROBATION_TTL["queue"], delta=5)

    def test_bad_input_is_refused(self):
        self.assertEqual(self.post("maybe")[0], 400)
        self.assertEqual(_call(self.port, "POST", "/api/cng",
                               {"lat": 55.7, "lon": 37.6, "kind": "gas", "device": "x"})[0], 400)

    def test_expired_is_not_shown(self):
        self.post("gas")
        conn = sqlite3.connect(api.DB_PATH)
        conn.execute("UPDATE cng SET expires = ?", (time.time() - 1,))
        conn.commit()
        conn.close()
        self.assertEqual(self.stations(), [])

    def test_fresh_queue_does_not_freshen_old_status(self):
        self.post("gas")
        conn = sqlite3.connect(api.DB_PATH)
        conn.execute("UPDATE cng SET created = created - 7000, expires = expires + 3600")
        conn.commit()
        conn.close()
        self.post("queue15", device="d2")
        [station] = self.stations()
        self.assertGreaterEqual(station["status_age"], 115, "статусу почти два часа")
        self.assertEqual(station["queue_age"], 5)

    def test_unconfirmed_rumor_does_not_override_confirmed_status(self):
        conn = sqlite3.connect(api.DB_PATH)
        now = time.time()
        for device, ip in (("a", "10.0.0.1"), ("b", "10.0.0.2")):
            conn.execute("INSERT INTO cng(station, lat, lon, kind, created, expires, device, ip) "
                         "VALUES(?,?,?,?,?,?,?,?)",
                         (api.cng_station_key(**self.STATION), self.STATION["lat"], self.STATION["lon"],
                          "gas", now - 600, now + 3600, device, ip))
        conn.commit()
        conn.close()
        self.post("nogas", device="rumor")
        [station] = self.stations()
        self.assertEqual(station["status"], "gas", "один слух не перекрывает подтверждённый факт")
        self.assertTrue(station["confirmed"])

    def test_blocked_source_posts_nothing_visible(self):
        conn = sqlite3.connect(api.DB_PATH)
        conn.execute("INSERT INTO blocked(kind, value, until, created) VALUES('device', 'bad', ?, ?)",
                     (time.time() + 3600, time.time()))
        conn.commit()
        conn.close()
        self.assertEqual(self.post("nogas", device="bad")[0], 200, "заблокированный не должен узнать о блоке")
        self.assertEqual(self.stations(), [])

    def test_one_device_cannot_mark_every_station(self):
        for index in range(api.CNG_DEVICE_DAILY_STATIONS):
            self.assertEqual(self.post("nogas", lat=41.20 + index * 0.01)[0], 200)
        self.assertEqual(self.post("nogas", lat=41.40)[0], 429)
        self.assertEqual(self.post("gas", lat=41.20)[0], 200, "своя станция — ответ можно поменять")


class EtaShareTest(ServerTestBase):
    """«Поделиться прибытием». Важнее формы — что сервер НЕ хранит: ни точки,
    ни цели, ни устройства; и что ссылка гаснет сама."""

    TOKEN = "Q2xhdWRlU2hhcmVkRVRBdGVzdA"

    def setUp(self):
        super().setUp()
        with api._eta_lock:
            api._eta_links.clear()

    def post(self, **fields):
        payload = {"token": self.TOKEN, "eta": time.time() + 25 * 60, "left_m": 12400, "status": "driving"}
        payload.update(fields)
        return _call(self.port, "POST", "/api/eta", payload)

    def page(self, token=None):
        status, headers, body = _get_raw(self.port, f"/api/eta/{token or self.TOKEN}")
        return status, headers, body.decode()

    def test_driver_update_shows_arrival_page(self):
        self.assertEqual(self.post()[0], 200)
        status, headers, html = self.page()
        self.assertEqual(status, 200)
        self.assertIn("text/html", headers.get("Content-Type", ""))
        self.assertEqual(headers.get("Cache-Control"), "no-store")
        self.assertIn("Будет примерно в", html)
        self.assertIn("через 25 мин", html)
        self.assertIn("12,4 км", html)
        self.assertNotIn("<script", html)

    def test_stores_only_four_numbers(self):
        """Четыре числа, метка «создано ключом или token» (14.12) и первое
        обещанное время поездки (22.2, «задерживается») — и всё. Имя водителя
        для близких (22.1) — отдельным тестом в FamilyPageTest."""
        self.post(lat=41.31, lon=69.28, place="Дом", device="abc", dest="Мустакиллик 5")
        with api._eta_lock:
            stored = dict(api._eta_links)
        self.assertEqual(set(stored[self.TOKEN]), {"eta", "left_m", "status", "updated", "keyed", "first_eta"})
        self.assertFalse(stored[self.TOKEN]["keyed"])
        raw = json.dumps(stored, ensure_ascii=False)
        for leak in ("41.31", "69.28", "Дом", "abc", "Мустакиллик"):
            self.assertNotIn(leak, raw)

    def test_rejects_bad_updates(self):
        for fields in ({"token": "short"}, {"token": "../../etc/passwd" + "x" * 20},
                       {"status": "flying"}, {"eta": time.time() + 10 * 86400},
                       {"eta": "soon"}, {"left_m": -5}, {"eta": True}):
            self.assertEqual(self.post(**fields)[0], 400, fields)

    def test_unknown_or_stale_link_says_so(self):
        status, _, html = self.page("A" * 26)
        self.assertEqual(status, 404)
        self.assertIn("Ссылка устарела", html)
        self.post()
        with api._eta_lock:
            api._eta_links[self.TOKEN]["updated"] -= api.ETA_TTL + 1
        self.assertEqual(self.page()[0], 404, "без обновлений два часа — ссылка гаснет")

    def test_arrival_and_its_short_tail(self):
        self.post(status="arrived", left_m=0)
        status, _, html = self.page()
        self.assertEqual(status, 200)
        self.assertIn("На месте с", html)
        with api._eta_lock:
            api._eta_links[self.TOKEN]["updated"] -= api.ETA_ARRIVED_TTL + 1
        self.assertEqual(self.page()[0], 404)

    def test_last_meters_flag_says_approaching(self):
        """16.12: телефон в последних метрах цели — «подъезжает» между «в пути»
        и «на месте», на ru и uz. Флаг — при «в пути», а не новый статус."""
        self.assertEqual(self.post(approaching=True, left_m=0)[0], 200)
        with api._eta_lock:
            self.assertIs(api._eta_links[self.TOKEN].get("approaching"), True)
        html = self.page()[2]
        self.assertIn("Подъезжает", html)
        self.assertIn("Будет примерно в", html)
        self.assertNotIn("На месте", html, "подъезжает — ещё не приехал")
        req = urllib.request.Request(f"http://127.0.0.1:{self.port}/api/eta/{self.TOKEN}",
                                     headers={"Accept-Language": "uz-UZ"})
        with urllib.request.urlopen(req, timeout=5) as resp:
            self.assertIn("Yetib kelmoqda", resp.read().decode())
        # Ушли из последних метров — снова «в пути».
        self.post(approaching=False)
        self.assertNotIn("Подъезжает", self.page()[2])
        # «На месте» — только статусом телефона; флаг при нём не хранится.
        self.post(status="arrived", left_m=0, approaching=True)
        with api._eta_lock:
            self.assertNotIn("approaching", api._eta_links[self.TOKEN])
        self.assertIn("На месте с", self.page()[2])

    def test_two_minutes_left_says_approaching_without_the_flag(self):
        """Старая сборка флага не шлёт — «подъезжает» за две минуты страница
        решает сама по времени прибытия."""
        self.post(eta=time.time() + api.ETA_APPROACH_SECONDS - 10)
        self.assertIn("Подъезжает", self.page()[2])
        self.post(eta=time.time() + 25 * 60)
        self.assertNotIn("Подъезжает", self.page()[2])

    def test_silent_phone_is_not_approaching(self):
        """Телефон давно молчит — «подъезжает» не выдумываем ни по флагу, ни по времени."""
        now = time.time()
        item = {"eta": now + 60, "left_m": 0, "status": "driving", "approaching": True,
                "updated": now - api.ETA_STALE_SECONDS - 1}
        self.assertFalse(api.eta_approaching(item, now))
        item["updated"] = now
        self.assertTrue(api.eta_approaching(item, now))
        self.assertFalse(api.eta_approaching(None, now))
        self.assertFalse(api.eta_approaching(dict(item, status="arrived"), now))

    def test_uzbek_viewer(self):
        self.post()
        req = urllib.request.Request(f"http://127.0.0.1:{self.port}/api/eta/{self.TOKEN}",
                                     headers={"Accept-Language": "uz-UZ"})
        with urllib.request.urlopen(req, timeout=5) as resp:
            html = resp.read().decode()
        self.assertIn("daqiqadan keyin", html)

    def test_footer_offers_install_on_both_languages(self):
        """28.J: внизу «Отправлено из RadarMap» и «Установить» — на ru и uz, на
        разовой странице и на странице близкого. Подвал — только ссылка:
        страница по-прежнему без скриптов, внешних ресурсов и счётчиков."""
        self.post()
        cases = (("ru", "Отправлено из RadarMap — антирадар и навигатор для Узбекистана", "Установить"),
                 ("uz-UZ", "RadarMap orqali yuborildi — Oʻzbekiston uchun antiradar va navigator",
                  "Oʻrnatish"))
        for path in (f"/api/eta/{self.TOKEN}", f"/api/eta/f/{self.TOKEN}", "/api/eta/" + "A" * 26):
            for lang, line, button in cases:
                req = urllib.request.Request(f"http://127.0.0.1:{self.port}{path}",
                                             headers={"Accept-Language": lang})
                try:
                    with urllib.request.urlopen(req, timeout=5) as resp:
                        html, headers = resp.read().decode(), resp.headers
                except urllib.error.HTTPError as err:      # устаревшая ссылка — 404, подвал тот же
                    html, headers = err.read().decode(), err.headers
                where = f"{path} {lang}"
                self.assertIn(line, html, where)
                self.assertIn(f'href="{api.ETA_INSTALL_URL}"', html, where)
                self.assertIn(f">{button}</a>", html, where)
                self.assertNotIn("<script", html.lower(), where)
                self.assertNotIn("<img", html.lower(), where)
                self.assertNotIn("<iframe", html.lower(), where)
                # Единственный внешний адрес на странице — ссылка «Установить».
                self.assertEqual(re.findall(r'https?://[^"\s<>]+', html), [api.ETA_INSTALL_URL], where)
                self.assertNotIn("‘", html, "узбекский — с ʻ (U+02BB), не с кавычкой")
                self.assertEqual(headers.get("Referrer-Policy"), "no-referrer", where)
                self.assertIn("default-src 'none'", headers.get("Content-Security-Policy", ""), where)
                self.assertEqual(headers.get("Cache-Control"), "no-store", where)
                self.assertEqual(headers.get("X-Robots-Tag"), "noindex", where)
        self.assertTrue(api.ETA_INSTALL_URL.startswith("https://"))

    def test_driver_can_stop_sharing(self):
        self.post()
        self.post(status="ended")
        status, _, html = self.page()
        self.assertEqual(status, 200)
        self.assertIn("больше не отслеживается", html)

    def test_family_link_says_not_on_the_way(self):
        """Семейная ссылка живёт месяц: вне поездки — «сейчас не в пути», 200,
        и страница обновляется сама до следующей поездки домой."""
        status, _, body = _get_raw(self.port, "/api/eta/f/" + self.TOKEN)
        self.assertEqual(status, 200)
        self.assertIn("Сейчас не в пути", body.decode())
        self.assertIn('http-equiv="refresh" content="60"', body.decode())
        _call(self.port, "POST", "/api/eta", {"token": self.TOKEN, "eta": time.time() + 1200,
                                               "left_m": 0, "status": "driving"})
        status, _, body = _get_raw(self.port, "/api/eta/f/" + self.TOKEN)
        self.assertIn("В пути — будет в", body.decode())
        self.assertNotIn("осталось", body.decode(), "без остатка пути: близкому — только время")
        _call(self.port, "POST", "/api/eta", {"token": self.TOKEN, "eta": time.time(),
                                               "left_m": 0, "status": "arrived"})
        self.assertIn("Дома", _get_raw(self.port, "/api/eta/f/" + self.TOKEN)[2].decode())
        _call(self.port, "POST", "/api/eta", {"token": self.TOKEN, "eta": time.time(),
                                               "left_m": 0, "status": "ended"})
        self.assertIn("Сейчас не в пути", _get_raw(self.port, "/api/eta/f/" + self.TOKEN)[2].decode(),
                      "пауза водителя — не «перестал делиться навсегда»")

    def test_family_page_rejects_garbage_token(self):
        status, _, _ = _get_raw(self.port, "/api/eta/f/short")
        self.assertEqual(status, 404)


class EtaWriteKeyTest(ServerTestBase):
    """14.12: ключ записи отдельно от ссылки. У кого ссылка (мама и кому она
    её переслала) — тот видит, но не пишет: ни ложного «дома», ни чужого
    времени. Старые сборки (один token) работают как работали."""

    # Тот же вектор — в EtaShareTests.testAddressMatchesTheServer (Swift):
    # телефон и сервер обязаны получать из ключа один и тот же адрес.
    KEY = "Zq3xV7kP2mN8rT4wY6bH1c"
    ADDRESS = "823EP9H7rh1PuBrW-GnHMvJAZH189cTt_vOc6Giih3A"

    def setUp(self):
        super().setUp()
        with api._eta_lock:
            api._eta_links.clear()

    def post(self, ip=None, **fields):
        payload = {"eta": time.time() + 25 * 60, "left_m": 12400, "status": "driving"}
        payload.update(fields)
        return _call(self.port, "POST", "/api/eta", payload, ip=ip)

    def page(self, address=None, family=False):
        prefix = "/api/eta/f/" if family else "/api/eta/"
        status, headers, body = _get_raw(self.port, prefix + (address or self.ADDRESS))
        return status, headers, body.decode()

    def test_address_is_the_hash_of_the_key(self):
        self.assertEqual(api.eta_address(self.KEY), self.ADDRESS)
        self.assertEqual(len(self.ADDRESS), 43, "полный sha256 в base64url — длиннее token старых сборок")
        self.assertTrue(api._ETA_TOKEN.fullmatch(self.ADDRESS), "адрес проходит проверку страницы")
        self.assertIsNone(api._ETA_LEGACY_TOKEN.fullmatch(self.ADDRESS), "и не проходит как голый token")

    def test_key_creates_updates_and_shows_the_page(self):
        self.assertEqual(self.post(key=self.KEY)[0], 200)
        status, headers, html = self.page()
        self.assertEqual(status, 200)
        self.assertIn("Будет примерно в", html)
        self.assertEqual(headers.get("X-Eta-Version"), "4")
        self.assertEqual(self.post(key=self.KEY, status="arrived", left_m=0)[0], 200)
        self.assertIn("На месте с", self.page()[2])
        with api._eta_lock:
            self.assertTrue(api._eta_links[self.ADDRESS]["keyed"])

    def test_new_phone_sends_key_with_its_address(self):
        """Новый телефон кладёт рядом с ключом сам адрес — для сервера до 14.12.
        Здесь адрес обязан быть адресом этого ключа."""
        self.assertEqual(self.post(key=self.KEY, token=self.ADDRESS)[0], 200)
        self.assertEqual(self.page()[0], 200)
        other = "B" * 43
        self.assertEqual(self.post(key=self.KEY, token=other)[0], 400, "ключ и адрес разошлись")
        self.assertEqual(self.post(key=self.KEY, token=12345)[0], 400)
        with api._eta_lock:
            self.assertNotIn(other, api._eta_links)

    def test_reader_cannot_write_with_the_link(self):
        """Читатель знает адрес из ссылки — и только. Ни как token, ни как ключ,
        ни пока запись живёт, ни когда её нет (семейная ссылка между поездками
        домой, рестарт сервиса)."""
        status, _ = self.post(token=self.ADDRESS, status="arrived", left_m=0)
        self.assertEqual(status, 400, "запись по адресу ключа без ключа — пока записи нет")
        with api._eta_lock:
            self.assertNotIn(self.ADDRESS, api._eta_links)
        self.assertIn("Сейчас не в пути", self.page(family=True)[2])

        self.post(key=self.KEY)
        status, _ = self.post(token=self.ADDRESS, status="arrived", left_m=0)
        self.assertEqual(status, 400, "запись по адресу ключа без ключа — поверх живой")
        self.post(key=self.ADDRESS, status="arrived", left_m=0)   # адрес вместо ключа — пишет в другое место
        self.post(key=self.ADDRESS, token=self.ADDRESS, status="arrived", left_m=0)
        status, _, html = self.page(family=True)
        self.assertEqual(status, 200)
        self.assertIn("В пути — будет в", html, "читатель подменил «в пути» на «дома»")
        self.assertNotIn("Дома", html)

    def test_token_never_overwrites_an_entry_created_by_key(self):
        """Вторая стена: даже если адрес ключа когда-нибудь станет похож на
        token, запись без ключа не ложится поверх записи с ключом."""
        now = time.time()
        self.assertEqual(self.post(key=self.KEY)[0], 200)
        forged = {"eta": now, "left_m": 0, "status": "arrived", "updated": now, "keyed": False}
        self.assertFalse(api.eta_put(self.ADDRESS, forged, now))
        with api._eta_lock:
            self.assertEqual(api._eta_links[self.ADDRESS]["status"], "driving")
        own = dict(forged, keyed=True)
        self.assertTrue(api.eta_put(self.ADDRESS, own, now), "ключ свою запись обновляет")
        legacy = "L" * 22
        self.assertTrue(api.eta_put(legacy, dict(forged), now))
        self.assertTrue(api.eta_put(legacy, dict(own), now),
                        "ключ поверх token — можно: пишет владелец ключа")

    def test_old_builds_keep_their_token_links(self):
        """Старые сборки шлют один token из 22 знаков — он и адрес, и ключ."""
        legacy = "Ab3_xY-9" + "q" * 14
        for status_name, expected in (("driving", "Будет примерно в"), ("arrived", "На месте с")):
            self.assertEqual(self.post(token=legacy, status=status_name, left_m=0)[0], 200)
            self.assertIn(expected, self.page(legacy)[2])
        self.assertEqual(self.post(token=legacy, eta=time.time() + 1200)[0], 200)
        self.assertIn("В пути — будет в", self.page(legacy, family=True)[2])

    def test_rejects_bad_keys(self):
        for key in ("short", "x" * 65, "../../etc/passwd" + "x" * 20, "ключ" * 8, 123, True,
                    ["a" * 22], self.KEY + "\n", ""):
            self.assertEqual(self.post(key=key)[0], 400, repr(key))
        self.assertEqual(self.post(token="T" * 42 + "\n")[0], 400, "перевод строки в конце — не token")
        with api._eta_lock:
            self.assertEqual(api._eta_links, {})

    def test_key_never_leaves_the_server_or_stays_in_it(self):
        """Ключ записи не сохраняется и не возвращается: ни в ответе, ни на
        странице, ни в памяти — только его хэш как адрес."""
        status, body = self.post(key=self.KEY, token=self.ADDRESS)
        self.assertEqual(status, 200)
        self.assertNotIn(self.KEY, json.dumps(body))
        for family in (False, True):
            status, headers, html = self.page(family=family)
            self.assertNotIn(self.KEY, html)
            self.assertNotIn(self.KEY, json.dumps(headers))
        with api._eta_lock:
            self.assertNotIn(self.KEY, json.dumps(api._eta_links))
        status, body = self.post(key=self.KEY, token="C" * 43)
        self.assertEqual(status, 400)
        self.assertNotIn(self.KEY, json.dumps(body), "и в отказе тоже")

    def test_version_header_on_every_page(self):
        """Проверка выкладки снаружи: и страница устаревшей ссылки, и пробник
        телефона («A» × 22) отвечают версией."""
        for path in ("/api/eta/" + "A" * 22, "/api/eta/f/" + "A" * 22, "/api/eta/f/short"):
            _, headers, _ = _get_raw(self.port, path)
            self.assertEqual(headers.get("X-Eta-Version"), "4", path)



class FamilyPageTest(ServerTestBase):
    """Страница близкого (22.2) и что телефон шлёт для неё (22.1): статус и
    время — ни точки, ни маршрута; «задерживается», «почти дома», «дома в»,
    «едет домой» без выдуманного времени, возраст обновления, подсказка
    Telegram — только когда бот настроен. Края 22.4 — здесь же."""

    KEY = "Zq3xV7kP2mN8rT4wY6bH1c"
    ADDRESS = "823EP9H7rh1PuBrW-GnHMvJAZH189cTt_vOc6Giih3A"

    def setUp(self):
        super().setUp()
        with api._eta_lock:
            api._eta_links.clear()
        self.bot_dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.bot_dir, True)
        self.saved_config = api.ETA_BOT_CONFIG
        self.addCleanup(self.restore_bot)

    def restore_bot(self):
        api.ETA_BOT_CONFIG = self.saved_config
        api._eta_bot.update(checked=None, username=None)

    def bot_config(self, text):
        path = os.path.join(self.bot_dir, "telegram_bot.conf")
        with open(path, "w", encoding="utf-8") as handle:
            handle.write(text)
        api.ETA_BOT_CONFIG = path
        api._eta_bot.update(checked=None, username=None)

    def post(self, **fields):
        payload = {"key": self.KEY, "eta": time.time() + 25 * 60, "left_m": 0, "status": "driving"}
        payload.update(fields)
        payload = {k: v for k, v in payload.items() if v is not None}
        return _call(self.port, "POST", "/api/eta", payload)

    def page(self, lang=None):
        req = urllib.request.Request(f"http://127.0.0.1:{self.port}/api/eta/f/{self.ADDRESS}")
        if lang:
            req.add_header("Accept-Language", lang)
        with urllib.request.urlopen(req, timeout=5) as resp:
            return resp.status, dict(resp.headers), resp.read().decode()

    def age(self, seconds):
        with api._eta_lock:
            api._eta_links[self.ADDRESS]["updated"] -= seconds

    @staticmethod
    def clock(ts):
        return time.strftime("%H:%M", time.gmtime(ts + 5 * 3600))

    # --- 22.1: что принимает сервер ---

    def test_driving_without_eta_says_heading_home(self):
        """Маршрута нет, призрак не знает — телефон шлёт «в пути» без eta, и
        близкий видит «едет домой», а не выдуманное время."""
        status, _ = _call(self.port, "POST", "/api/eta", {"key": self.KEY, "left_m": 0, "status": "driving"})
        self.assertEqual(status, 200)
        _, _, html = self.page()
        self.assertIn("Едет домой", html)
        self.assertIn("Время прибытия пока неизвестно", html)
        self.assertNotRegex(html, r"\b\d\d:\d\d\b", "ни одной выдуманной цифры времени")
        self.assertIn("обновлено", html)
        _, _, one_off = _get_raw(self.port, "/api/eta/" + self.ADDRESS)
        self.assertIn("В пути", one_off.decode(), "разовая страница тоже не падает без времени")
        self.assertEqual(self.post(eta=None, status="arrived")[0], 200, "«дома» без времени — сейчас")
        self.assertIn("Дома в", self.page()[2])

    def test_eta_still_validated_when_present(self):
        for eta in ("soon", True, time.time() + 10 * 86400, float("nan")):
            body = {"key": self.KEY, "eta": eta, "left_m": 0, "status": "driving"}
            data = json.dumps(body).replace("NaN", "1e999").encode() if eta != eta else None
            status = (_post_raw(self.port, "/api/eta", data) if data
                      else _call(self.port, "POST", "/api/eta", body)[0])
            self.assertEqual(status, 400, repr(eta))

    def test_driver_name_is_kept_cleaned_and_escaped(self):
        self.assertEqual(self.post(name="  Зафар\n<script>x</script> " + "я" * 40)[0], 200)
        with api._eta_lock:
            name = api._eta_links[self.ADDRESS]["name"]
        self.assertLessEqual(len(name), api.ETA_NAME_MAX)
        self.assertTrue(name.startswith("Зафар <script>"), "перевод строки — пробел, края обрезаны")
        _, headers, html = self.page()
        self.assertNotIn("<script", html)
        self.assertIn("Зафар &lt;script&gt;", html)
        self.assertNotIn("script-src", headers.get("Content-Security-Policy", ""))
        self.assertEqual(self.post(name=12345)[0], 200, "не строка — без имени, но поездка идёт")
        with api._eta_lock:
            self.assertNotIn("name", api._eta_links[self.ADDRESS])
        self.assertEqual(self.post(name="\u200b\n\t")[0], 200)
        with api._eta_lock:
            self.assertNotIn("name", api._eta_links[self.ADDRESS], "пустое имя не хранится")

    def test_revoke_passes_only_with_the_write_key_and_ended(self):
        """«Убрать близкого» / «Сменить ссылку»: revoke доходит до хука Telegram
        (family_notify снимает подписки) только с ключом записи и «не в пути»."""
        now = time.time()
        base = {"key": self.KEY, "eta": now, "left_m": 0, "status": "ended", "revoke": True}
        self.assertTrue(api.clean_eta(base, now)[1].get("revoke"))
        self.assertNotIn("revoke", api.clean_eta(dict(base, status="driving"), now)[1])
        self.assertNotIn("revoke", api.clean_eta(dict(base, revoke=1), now)[1])
        legacy = {"token": "L" * 22, "eta": now, "left_m": 0, "status": "ended", "revoke": True}
        self.assertNotIn("revoke", api.clean_eta(legacy, now)[1], "без ключа — не отзыв")
        self.assertIsNone(api.clean_eta(dict(base, key=None, token=self.ADDRESS), now),
                          "читатель с адресом из ссылки не пишет вовсе")

    def test_name_shown_but_never_a_position(self):
        """Что бы ни прислали рядом (координаты, цель, скорость), на странице
        и в памяти — только статус, время и имя."""
        self.post(name="Зафар", lat=41.31177, lon=69.27911, dest="Чиланзар 9", kmh=87.4321,
                  route=[[41.29133, 69.21177]])
        _, _, html = self.page()
        self.assertIn("Зафар", html)
        with api._eta_lock:
            raw = json.dumps(api._eta_links, ensure_ascii=False)
        # Значения с точкой и редкими цифрами: в отметках времени они не
        # встретятся случайно (голое «63» встречалось).
        for leak in ("41.31177", "69.27911", "Чиланзар", "87.4321", "41.29133", "69.21177"):
            self.assertNotIn(leak, html)
            self.assertNotIn(leak, raw)
        for field in ('"lat"', '"lon"', '"dest"', '"kmh"', '"route"'):
            self.assertNotIn(field, raw)

    # --- 22.2: статусы страницы ---

    def test_on_the_way_then_delayed_after_five_minutes(self):
        first = time.time() + 25 * 60
        self.post(eta=first)
        _, _, html = self.page()
        self.assertIn(f"В пути — будет в {self.clock(first)}", html)
        self.assertIn(f'<p class="big">{self.clock(first)}</p>', html, "время — крупно")
        self.post(eta=first + 4 * 60)
        self.assertIn("В пути — будет в", self.page()[2], "4 минуты — ещё не задержка")
        later = first + 6 * 60
        self.post(eta=later)
        _, _, html = self.page()
        self.assertIn("Задерживается на 6 мин", html, "насколько позже первого обещания")
        self.assertIn(f'<p class="big">{self.clock(later)}</p>', html, "новое время — крупно, один раз")
        self.assertEqual(html.count(self.clock(later)), 1, "время не повторяется в строке статуса")
        self.post(eta=first + 60)
        self.assertIn("В пути — будет в", self.page()[2], "пробка рассосалась — уже не задерживается")

    def test_new_trip_starts_without_old_delay(self):
        first = time.time() + 25 * 60
        self.post(eta=first)
        self.post(eta=first + 20 * 60)
        self.post(status="arrived", eta=None)
        self.post(eta=time.time() + 40 * 60)
        self.assertIn("В пути — будет в", self.page()[2], "задержка прошлой поездки не переходит в новую")

    def test_first_promise_arrives_late(self):
        """Сначала времени не было («едет домой»), потом появилось — первым
        обещанием считается оно, а не «нет времени»."""
        self.post(eta=None)
        eta = time.time() + 30 * 60
        self.post(eta=eta)
        _, _, html = self.page()
        self.assertIn("В пути — будет в", html)
        with api._eta_lock:
            entry = api._eta_links[self.ADDRESS]
            self.assertEqual(entry["first_eta"], entry["eta"])

    def test_almost_home_and_home_at(self):
        self.post(eta=time.time() + 2 * 60)
        self.assertIn("Почти дома", self.page()[2])
        self.post(status="arrived", eta=time.time())
        _, _, html = self.page()
        self.assertIn(f"Дома в {self.clock(time.time())}", html)
        self.assertNotIn("обновлено", html, "дома — возраст обновления не нужен")

    def test_not_a_trip_home(self):
        """«Каждая поездка» (22.1): не домой — «в пути, прибытие около», без
        «будет дома»; без времени — просто «в пути»."""
        self.post(home=False)
        _, _, html = self.page()
        self.assertIn("В пути — прибытие около", html)
        self.assertNotIn("Едет домой", html)
        self.post(home=False, eta=None)
        _, _, html = self.page()
        self.assertIn("<h1 class=\"word\">В пути</h1>", html)
        self.post(home=False, eta=time.time() + 60)
        self.assertIn("Почти на месте", self.page()[2])
        self.post(home=True)
        self.assertIn("В пути — будет в", self.page()[2])

    def test_ended_and_unknown_say_not_on_the_way(self):
        self.assertIn("Сейчас не в пути", self.page()[2])
        self.post()
        self.post(status="ended", eta=None)
        _, _, html = self.page()
        self.assertIn("Сейчас не в пути", html)
        self.assertIn('content="60"', html, "вне поездки страница ждёт следующую сама")

    def test_uzbek_family_page(self):
        self.post(name="Zafar")
        _, _, html = self.page("uz-UZ,uz;q=0.9")
        self.assertIn('lang="uz"', html)
        self.assertIn("Yoʻlda — ", html)
        self.assertIn("soniya oldin yangilandi", html)
        self.post(status="arrived", eta=None)
        self.assertIn("Uyda — ", self.page("uz")[2])
        first = time.time() + 25 * 60
        self.post(eta=first)
        self.post(eta=first + 12 * 60)
        self.assertIn("12 daqiqaga kechikmoqda", self.page("uz")[2])

    # --- 22.4: края ---

    def test_no_network_shows_the_age_not_a_made_up_time(self):
        """Телефон без сети: страница не двигает время сама и честно говорит,
        сколько лет последнему обновлению."""
        self.post()
        self.age(20)
        self.assertRegex(self.page()[2], r"обновлено 2\d с назад")
        self.age(8 * 60)
        _, _, html = self.page()
        self.assertIn("обновлено 8 мин назад", html)
        self.assertNotIn("Давно нет обновлений", html, "8 мин — телефон ещё мог просто ехать ровно")
        self.age(5 * 60)
        _, _, html = self.page()
        self.assertIn("обновлено 13 мин назад", html)
        self.assertIn("Давно нет обновлений — возможно, телефон без сети.", html)

    def test_app_deleted_link_goes_quiet_by_itself(self):
        """Водитель удалил приложение посреди поездки: через 2 часа без
        обновлений — «сейчас не в пути», без «в пути» навсегда."""
        self.post()
        self.age(api.ETA_TTL + 1)
        status, _, html = self.page()
        self.assertEqual(status, 200)
        self.assertIn("Сейчас не в пути", html)

    def test_shop_on_the_way_keeps_the_trip_continuous(self):
        """Магазин по дороге домой (TripMerge): телефон не шлёт «не в пути» на
        стоянке, а после неё — то же «в пути» с более поздним временем.
        Страница не начинает заново: это задержка той же поездки."""
        first = time.time() + 20 * 60
        self.post(eta=first)
        self.age(18 * 60)            # 18 минут в магазине — без обновлений
        self.assertIn("В пути — будет в", self.page()[2])
        self.post(eta=first + 15 * 60)
        self.assertIn("Задерживается на 15 мин", self.page()[2])

    # --- подсказка Telegram, значок, заголовки ---

    def test_telegram_hint_only_when_the_bot_is_configured(self):
        self.post()
        _, headers, html = self.page()
        self.assertNotIn("t.me", html)
        self.assertNotIn("X-Eta-Bot", headers)
        self.bot_config("token=123:SECRET-TOKEN\nsalt=pepper-salt\nusername=@RadarMapUzBot\n")
        _, headers, html = self.page()
        self.assertIn(f'href="https://t.me/RadarMapUzBot?start=f_{self.ADDRESS}"', html)
        self.assertIn("Получать сообщения в Telegram", html)
        self.assertEqual(headers.get("X-Eta-Bot"), "RadarMapUzBot")
        for secret in ("SECRET-TOKEN", "pepper-salt"):
            self.assertNotIn(secret, html)
            self.assertNotIn(secret, json.dumps(headers))
        _, probe_headers, _ = _get_raw(self.port, "/api/eta/" + "A" * 22)
        self.assertEqual(probe_headers.get("X-Eta-Bot"), "RadarMapUzBot", "пробник телефона узнаёт имя бота")
        legacy = "Ab3_xY-9" + "q" * 14
        _call(self.port, "POST", "/api/eta", {"token": legacy, "eta": time.time() + 600, "left_m": 0,
                                               "status": "driving"})
        _, _, legacy_page = _get_raw(self.port, "/api/eta/f/" + legacy)
        self.assertNotIn("t.me", legacy_page.decode(),
                         "ссылка без ключа не подписывается: читатель прислал бы ложное «дома»")
        for bad in ("username=bad name\n", "username=\n", "username=<b>x</b>\n", "token=1\n"):
            self.bot_config(bad)
            _, headers, html = self.page()
            self.assertNotIn("t.me", html, bad)
            self.assertNotIn("X-Eta-Bot", headers, bad)

    def test_home_screen_icon_and_note(self):
        self.post()
        _, headers, html = self.page()
        self.assertIn('rel="apple-touch-icon" href="../icon.png"', html)
        self.assertIn("На экран „Домой“", html)
        self.assertIn("img-src 'self'", headers.get("Content-Security-Policy", ""))
        self.assertNotIn("<script", html)
        status, icon_headers, body = _get_raw(self.port, "/api/eta/icon.png")
        self.assertEqual(status, 200)
        self.assertEqual(icon_headers.get("Content-Type"), "image/png")
        self.assertTrue(body.startswith(b"\x89PNG\r\n\x1a\n"))

    def test_family_state_is_a_pure_decision(self):
        now = 1_800_000_000
        item = {"eta": now + 1500, "first_eta": now + 1500, "status": "driving", "updated": now}
        self.assertEqual(api.family_state(None, now), "idle")
        self.assertEqual(api.family_state(dict(item, status="ended"), now), "idle")
        self.assertEqual(api.family_state(dict(item, status="arrived"), now), "arrived")
        self.assertEqual(api.family_state(dict(item, eta=None), now), "unknown")
        self.assertEqual(api.family_state(item, now), "driving")
        self.assertEqual(api.family_state(dict(item, eta=now + 1500 + 299), now), "driving")
        self.assertEqual(api.family_state(dict(item, eta=now + 1500 + 300), now), "delayed")
        self.assertEqual(api.family_state(dict(item, eta=now + 180), now), "almost")
        self.assertEqual(api.family_state(dict(item, eta=now + 180, first_eta=now), now), "almost",
                         "почти дома важнее задержки")


def _post_raw(port, path, body):
    """POST готовыми байтами: json.dumps не построит тело, которое ломает
    разбор на сервере (вложенность в тысячи скобок)."""
    req = urllib.request.Request(f"http://127.0.0.1:{port}{path}", data=body, method="POST",
                                 headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=5) as resp:
            return resp.status
    except urllib.error.HTTPError as e:
        return e.code


class ServerAuditTest(ServerTestBase):
    """Аудит сервера 14.3 (20.10): каждая проверка — дыра, найденная ревью, и
    до правки падала. Важнее формы — чего сервер НЕ должен позволить."""

    def setUp(self):
        super().setUp()
        with api._eta_lock:
            api._eta_links.clear()

    def report(self, rtype, device, ip, lat=41.31, lon=69.25, **extra):
        body = {"lat": lat, "lon": lon, "device": device, "type": rtype}
        body.update(extra)
        return _call(self.port, "POST", "/api/report", body, ip=ip)

    def lists(self):
        _, mobile = _call(self.port, "GET", "/api/mobile")
        _, road = _call(self.port, "GET", "/api/road")
        return [r["id"] for r in mobile["reports"]], [r["id"] for r in road["reports"]]

    def seed(self, rtype, count, ip):
        conn = sqlite3.connect(api.DB_PATH)
        now = time.time()
        for index in range(count):
            conn.execute("INSERT INTO reports(lat, lon, created, expires, device, type, ip, active) "
                         "VALUES(?,?,?,?,?,?,?,1)",
                         (40.0 + index * 0.01, 71.5, now - 600, now + 86400, f"seed-{ip}-{index}",
                          rtype, ip))
        conn.commit()
        conn.close()

    def lifetime(self, rid):
        conn = sqlite3.connect(api.DB_PATH)
        created, expires = conn.execute("SELECT created, expires FROM reports WHERE id = ?",
                                        (rid,)).fetchone()
        conn.close()
        return expires - created

    # --- уточнение типа через границу камера/дорога ---

    def test_crossing_amend_respects_the_road_cap_of_the_address(self):
        """«Радар» → amend «перекрыто» не обходит кап дороги на адрес: иначе
        один адрес держал бы сколько угодно перекрытий вместо шести."""
        self.seed("roadwork", api.MAX_ACTIVE_ROAD_PER_IP, ip="10.14.1.1")
        status, radar = self.report("radar", "fresh", ip="10.14.1.1")
        self.assertEqual(status, 200)
        status, _ = self.report("closure", "fresh", ip="10.14.1.1", amend_id=radar["id"])
        self.assertEqual(status, 429, "amend через границу обошёл кап дороги на адрес")
        mobile, road = self.lists()
        self.assertIn(radar["id"], mobile, "отказ не трогает сам радар")
        self.assertNotIn(radar["id"], road)

    def test_crossing_amend_respects_the_global_road_cap(self):
        old = api.MAX_ACTIVE_ROAD
        api.MAX_ACTIVE_ROAD = 2
        try:
            self.seed("roadwork", 1, ip="10.14.2.1")
            self.seed("closure", 1, ip="10.14.2.2")
            status, radar = self.report("radar", "fresh", ip="10.14.2.9")
            self.assertEqual(status, 200)
            status, _ = self.report("closure", "fresh", ip="10.14.2.9", amend_id=radar["id"])
            self.assertEqual(status, 429, "amend через границу обошёл общий кап дороги")
            self.assertIn(radar["id"], self.lists()[0])
        finally:
            api.MAX_ACTIVE_ROAD = old

    def test_crossing_amend_respects_the_camera_cap_of_the_address(self):
        """Обратная сторона: «перекрыто» → «радар» не обходит кап камер на адрес."""
        self.seed("radar", api.MAX_ACTIVE_PER_IP, ip="10.14.3.1")
        status, closure = self.report("closure", "fresh", ip="10.14.3.1")
        self.assertEqual(status, 200)
        status, _ = self.report("radar", "fresh", ip="10.14.3.1", amend_id=closure["id"])
        self.assertEqual(status, 429)
        self.assertIn(closure["id"], self.lists()[1])

    def test_author_cannot_move_a_confirmed_radar_off_the_camera_list(self):
        """Отзыв подтверждённой другими отметки запрещён — и amend в «перекрыто»
        (то же исчезновение радара из /api/mobile) запрещён так же."""
        _, radar = self.report("radar", "author", ip="10.14.4.1")
        status, _ = _call(self.port, "POST", "/api/vote",
                          {"id": radar["id"], "device": "witness", "value": 1}, ip="10.14.4.2")
        self.assertEqual(status, 200)
        status, _ = self.report("closure", "author", ip="10.14.4.1", amend_id=radar["id"])
        self.assertEqual(status, 409)
        mobile, road = self.lists()
        self.assertIn(radar["id"], mobile, "подтверждённый другими радар пропал у всех")
        self.assertEqual(road, [])

    def test_same_category_amend_never_keeps_a_longer_lifetime(self):
        """Ремонт (сутки на испытании) → «перекрыто» своей же точкой: срок —
        перекрытия (3 ч), а не ремонта; обратно — не продлевает."""
        api._probation_cache = (time.time(), True)
        try:
            _, made = self.report("roadwork", "me", ip="10.14.5.1")
            status, body = self.report("closure", "me", ip="10.14.5.1")
            self.assertTrue(body.get("amended"))
            self.assertAlmostEqual(self.lifetime(made["id"]), api.PROBATION_TTLS["closure"], delta=5,
                                   msg="неподтверждённое перекрытие живёт сроком ремонта")
            self.report("roadwork", "me", ip="10.14.5.1")
            self.assertAlmostEqual(self.lifetime(made["id"]), api.PROBATION_TTLS["closure"], delta=5,
                                   msg="уточнение типа продлило свою точку")
        finally:
            api._probation_cache = (0.0, None)

    # --- IPv6: адрес — это сеть /64, а не 2^64 адресов ---

    def test_one_ipv6_subnet_cannot_hide_a_report(self):
        """Кворум скрытия — три РАЗНЫХ адреса. Три адреса одной /64 — один
        абонент: иначе один телефон снимал бы с карты любой радар."""
        _, radar = self.report("radar", "owner", ip="10.14.6.1")
        for index, host in enumerate(("a", "b", "c")):
            _, body = _call(self.port, "POST", "/api/vote",
                            {"id": radar["id"], "device": f"v{index}", "value": -1},
                            ip=f"2001:db8:14:6::{host}")
        self.assertTrue(body["active"], "три адреса одной /64 сняли радар")

    def test_one_ipv6_subnet_cannot_confirm_its_own_report(self):
        api._probation_cache = (time.time(), True)
        try:
            _, radar = self.report("radar", "owner", ip="2001:db8:14:7::1")
            _call(self.port, "POST", "/api/vote", {"id": radar["id"], "device": "other", "value": 1},
                  ip="2001:db8:14:7::2")
            _, mobile = _call(self.port, "GET", "/api/mobile")
            self.assertFalse(mobile["reports"][0]["confirmed"], "своя /64 подтвердила свою отметку")
            _call(self.port, "POST", "/api/vote", {"id": radar["id"], "device": "stranger", "value": 1},
                  ip="2001:db8:99:1::1")
            _, mobile = _call(self.port, "GET", "/api/mobile")
            self.assertTrue(mobile["reports"][0]["confirmed"], "чужая сеть — независимое подтверждение")
        finally:
            api._probation_cache = (0.0, None)

    def test_client_key_keeps_ipv4_and_bot_pseudo_addresses(self):
        self.assertEqual(api.client_key("10.0.0.1"), "10.0.0.1")
        self.assertEqual(api.client_key("::ffff:10.0.0.1"), "10.0.0.1")
        self.assertEqual(api.client_key("2001:db8:1:2:3:4:5:6"), "2001:db8:1:2::/64")
        self.assertEqual(api.client_key("tg-0123456789abcdef"), "tg-0123456789abcdef")

    # --- «Поделиться прибытием»: полная таблица не запирает новых ---

    def test_full_link_table_still_takes_a_new_driver(self):
        """Пять тысяч ссылок с трёх адресов запирали «Поделиться прибытием»
        всей стране на два часа (503). Теперь уходит самая давно не
        обновлявшаяся ссылка: живые обновляются раз в минуту и возвращаются."""
        old = api.ETA_MAX_LINKS
        api.ETA_MAX_LINKS = 3
        try:
            now = time.time()
            for index in range(3):
                api.eta_put(f"flood{index}" + "x" * 20,
                            {"eta": now + 600, "left_m": 1, "status": "driving",
                             "updated": now - 60 * (index + 1)}, now)
            token = "R" * 22
            status, _ = _call(self.port, "POST", "/api/eta",
                              {"token": token, "eta": now + 1500, "left_m": 5000, "status": "driving"})
            self.assertEqual(status, 200, "полная таблица отказала новому водителю")
            self.assertEqual(_get_raw(self.port, "/api/eta/" + token)[0], 200)
            with api._eta_lock:
                self.assertLessEqual(len(api._eta_links), 3)
                self.assertNotIn("flood2" + "x" * 20, api._eta_links, "ушла не самая старая")
                self.assertIn("flood0" + "x" * 20, api._eta_links)
        finally:
            api.ETA_MAX_LINKS = old

    # --- числа и вложенность, на которых падал разбор ---

    def test_huge_numbers_answer_400_not_a_dropped_connection(self):
        """Infinity и целое в 400 знаков проходят json.loads, но int()/float()
        бросают OverflowError — обработчик падал без ответа, трейс в журнал."""
        for path, payload in (
                ("/api/vote", {"id": float("inf"), "device": "d", "value": 1}),
                ("/api/report/cancel", {"id": float("inf"), "device": "d"}),
                ("/api/camera_report", {"camera_id": float("inf"), "reason": "gone", "device": "d"}),
                ("/api/report", {"lat": 10 ** 400, "lon": 69.25, "device": "d"}),
                ("/api/cng", {"lat": 10 ** 400, "lon": 69.25, "device": "d", "kind": "gas"}),
                ("/api/eta", {"token": "Z" * 22, "eta": 10 ** 400, "left_m": 0, "status": "driving"})):
            status, _ = _call(self.port, "POST", path, payload)
            self.assertEqual(status, 400, path)

    def test_garbage_numbers_keep_their_documented_defaults(self):
        """Где мусор в поле по контракту — «по умолчанию», он им и остаётся."""
        status, body = self.report("radar", "d1", ip="10.14.8.1", amend_id=float("inf"),
                                   age=10 ** 400)
        self.assertEqual(status, 200, "кривой amend_id или age не роняет отметку")
        self.assertFalse(body["merged"])
        status, _ = _call(self.port, "POST", "/api/stat",
                          {"device": "d", "day": "2026-10-20", "trips": float("inf")})
        self.assertEqual(status, 200, "испорченный счётчик — ноль, а не обрыв")
        good = TrafficTest.piece()
        bad = {"p": [[10 ** 400, 69.27, 0, 40], [41.311, 69.27, 8, 40], [41.312, 69.27, 16, 40]]}
        status, body = _call(self.port, "POST", "/api/traffic", {"v": 1, "pieces": [bad, good]})
        self.assertEqual((status, body.get("accepted")), (200, 1), "плохой кусок роняет пачку")

    def test_deeply_nested_body_is_400(self):
        """На сервере Python 3.10: вложенность в 2000 скобок — RecursionError
        в json.loads, мимо except ValueError (на 3.14 разбор не падает)."""
        depth = 2000
        status = _post_raw(self.port, "/api/report", b"[" * depth + b"]" * depth)
        self.assertEqual(status, 400)
        status = _post_raw(self.port, "/api/metrics", b"[" * depth + b"]" * depth)
        self.assertEqual(status, 400)


class MineTest(ServerTestBase):
    """POST /api/mine — польза своих отметок в «Итогах» (31E): только свои
    отметки, только число независимых подтверждений, ничего о месте и времени."""

    def report(self, device, ip, lat=41.31, lon=69.25, rtype="radar"):
        status, body = _call(self.port, "POST", "/api/report",
                             {"lat": lat, "lon": lon, "device": device, "type": rtype}, ip=ip)
        self.assertEqual(status, 200)
        return body["id"]

    def vote(self, rid, device, ip, value=1):
        status, _ = _call(self.port, "POST", "/api/vote",
                          {"id": rid, "device": device, "value": value}, ip=ip)
        self.assertEqual(status, 200)

    def mine(self, device, ip="10.30.0.9"):
        return _call(self.port, "POST", "/api/mine", {"device": device}, ip=ip)

    def test_counts_independent_confirmations_of_own_reports(self):
        rid = self.report("me", "10.30.1.1")
        self.vote(rid, "a", "10.30.1.2")
        self.vote(rid, "b", "10.30.1.3")
        status, body = self.mine("me")
        self.assertEqual(status, 200)
        self.assertEqual(body["reports"], [{"id": rid, "confirmers": 2}])

    def test_foreign_reports_are_not_visible(self):
        """Чужие отметки не видны: ни по своему UUID, ни перебором чужих."""
        mine_id = self.report("me", "10.30.2.1", lat=41.31)
        other = self.report("someone", "10.30.2.2", lat=41.40)
        self.vote(other, "x", "10.30.2.3")
        _, body = self.mine("me")
        self.assertEqual([item["id"] for item in body["reports"]], [mine_id])
        _, nobody = self.mine("stranger-uuid")
        self.assertEqual(nobody["reports"], [], "незнакомый UUID получил чужие отметки")

    def test_answer_has_no_coordinates_or_times(self):
        rid = self.report("me", "10.30.3.1")
        self.vote(rid, "a", "10.30.3.2")
        _, body = self.mine("me")
        self.assertEqual(set(body), {"reports"})
        for item in body["reports"]:
            self.assertEqual(set(item), {"id", "confirmers"})
        raw = json.dumps(body)
        for word in ("lat", "lon", "created", "expires", "type", "device", "ip", "41.31"):
            self.assertNotIn(word, raw, f"в ответе /api/mine есть {word}")

    def test_same_ip_and_rotated_uuid_do_not_count(self):
        """Ротация UUID с того же адреса и голоса одного адреса — не водители."""
        rid = self.report("me", "10.30.4.1")
        self.vote(rid, "rot1", "10.30.4.1")     # тот же адрес, что у автора
        self.vote(rid, "a", "10.30.4.2")
        self.vote(rid, "b", "10.30.4.2")        # второй UUID того же адреса
        self.vote(rid, "c", "10.30.4.3", value=-1)
        _, body = self.mine("me")
        self.assertEqual(body["reports"][0]["confirmers"], 1)

    def test_merge_by_other_driver_counts(self):
        rid = self.report("me", "10.30.5.1")
        merged = self.report("driver2", "10.30.5.2", lat=41.3101, lon=69.2501)
        self.assertEqual(merged, rid)
        _, body = self.mine("me")
        self.assertEqual(body["reports"][0]["confirmers"], 1)

    def test_bad_requests(self):
        self.assertEqual(_call(self.port, "POST", "/api/mine", {})[0], 400)
        self.assertEqual(_call(self.port, "POST", "/api/mine", {"device": ""})[0], 400)
        self.assertEqual(_call(self.port, "POST", "/api/mine", {"device": ["x"]})[0], 400)

    def test_daily_cap_per_address(self):
        api.IP_DAILY_CAPS["mine"], saved = 2, api.IP_DAILY_CAPS["mine"]
        try:
            self.assertEqual(self.mine("me", ip="10.30.6.1")[0], 200)
            self.assertEqual(self.mine("me", ip="10.30.6.1")[0], 200)
            self.assertEqual(self.mine("me", ip="10.30.6.1")[0], 429)
        finally:
            api.IP_DAILY_CAPS["mine"] = saved


class ReportLimitsTest(ServerTestBase):
    """Разбор 12.10: личные лимиты /api/report стоят ПОСЛЕ слияния, пауза —
    внутри семьи типов, и у каждого 429 — причина в теле."""

    def report(self, device="me", ip="10.60.0.1", rtype="tripod", lat=41.31, lon=69.25, **extra):
        body = {"lat": lat, "lon": lon, "device": device, "type": rtype}
        body.update(extra)
        return _call(self.port, "POST", "/api/report", body, ip=ip)

    def count(self):
        conn = sqlite3.connect(api.DB_PATH)
        try:
            return conn.execute("SELECT COUNT(*) FROM reports").fetchone()[0]
        finally:
            conn.close()

    def assertLimited(self, answer, reason):
        status, body = answer
        self.assertEqual(status, 429)
        body = dict(body)
        wait = body.pop("retry_after", None)
        self.assertEqual(body, {"error": "rate_limited", "reason": reason})
        if reason == api.RATE_TOO_SOON:
            self.assertIsInstance(wait, int, "«рано» говорит, сколько ждать")
            self.assertTrue(0 < wait <= api.REPORT_MIN_INTERVAL, wait)
        else:
            self.assertIsNone(wait, "ждать имеет смысл только «рано»")

    def age_receipts(self, seconds):
        conn = sqlite3.connect(api.DB_PATH)
        conn.execute("UPDATE reports SET created = created - ?", (seconds,))
        conn.commit()
        conn.close()

    def test_too_soon_pause_counts_from_receipt_not_from_age(self):
        """Пауза — по приёму (10.12): повтор из очереди с прежним (старым)
        моментом касания проходит, как только пауза после прошлого ПРИЁМА
        вышла; свежий «age» паузу не обходит."""
        self.assertEqual(self.report(age=900)[0], 200)
        queued = {"lat": 41.9, "lon": 69.9, "age": 60}
        status, body = self.report(**queued)
        self.assertLimited((status, body), api.RATE_TOO_SOON)
        self.assertGreater(body["retry_after"], 100)
        self.age_receipts(130)
        queued["age"] = 190   # тот же момент касания, прошло 130 с
        self.assertEqual(self.report(**queued)[0], 200, "пауза после приёма вышла — повтор принят")

    def test_retry_after_counts_down_from_receipt(self):
        self.report()
        self.age_receipts(30)
        _, body = self.report(lat=41.50)
        self.assertTrue(89 <= body["retry_after"] <= 91, body)

    def test_too_soon_wait_rounds_up_and_ends(self):
        self.assertEqual(api.too_soon_wait([], 1000.0), 0)
        self.assertEqual(api.too_soon_wait([990.0], 1000.0), 110)
        self.assertEqual(api.too_soon_wait([990.0, 900.0], 1000.5), 110)
        self.assertEqual(api.too_soon_wait([880.0], 1000.0), 0)
        self.assertEqual(api.too_soon_wait([879.0], 1000.0), 0)

    def test_tripod_then_post_a_minute_later_both_land(self):
        self.assertEqual(self.report(rtype="tripod")[0], 200)
        status, body = self.report(rtype="post", lat=41.40)
        self.assertEqual(status, 200, "пост через минуту после треноги — другая семья")
        self.assertFalse(body["merged"])
        self.assertEqual(self.count(), 2)

    def test_accident_is_its_own_family(self):
        self.report(rtype="post")
        self.assertEqual(self.report(rtype="accident", lat=41.40)[0], 200)

    def test_radar_and_tripod_share_the_pause(self):
        self.report(rtype="tripod")
        self.assertLimited(self.report(rtype="radar", lat=41.50), api.RATE_TOO_SOON)
        self.assertLimited(self.report(rtype="tripod", lat=41.50), api.RATE_TOO_SOON)

    def test_confirming_a_foreign_tripod_right_after_own_is_counted(self):
        _, theirs = self.report(device="other", ip="10.60.1.2", lat=41.50)
        self.report(device="me", ip="10.60.1.1")
        status, body = self.report(device="me", ip="10.60.1.1", lat=41.5003)
        self.assertEqual(status, 200, "подтверждение чужой треноги упёрлось в 120 с")
        self.assertEqual(body["id"], theirs["id"])
        self.assertTrue(body["merged"])
        self.assertTrue(body["confirmed"])

    def test_own_point_again_is_not_a_rate_limit(self):
        _, made = self.report()
        status, body = self.report(lat=41.3104, age=40)
        self.assertEqual(status, 200)
        self.assertEqual(body["id"], made["id"])
        self.assertTrue(body["own"])

    def test_fourth_report_on_a_long_trip_confirms_a_foreign_point(self):
        for index, age in enumerate((900, 600, 300)):
            self.assertEqual(self.report(lat=41.0 + index * 0.2, age=age)[0], 200)
            self.age_receipts(api.REPORT_MIN_INTERVAL + 5)   # пауза — от приёма
        _, theirs = self.report(device="other", ip="10.60.2.2", lat=42.0)
        status, body = self.report(lat=42.0003)
        self.assertEqual(status, 200, "три своих живых не мешают подтвердить чужую")
        self.assertEqual(body["id"], theirs["id"])
        self.assertLimited(self.report(lat=42.5, rtype="post"), api.RATE_TOO_MANY_ACTIVE)

    def test_merge_has_the_daily_vote_cap_of_a_vote(self):
        _, theirs = self.report(device="other", ip="10.60.3.2", lat=41.50)
        conn = sqlite3.connect(api.DB_PATH)
        now = time.time()
        conn.executemany("INSERT INTO votes(report_id, device, value, ts, ip) VALUES(?, 'me', 1, ?, '10.60.3.1')",
                         [(100000 + i, now - 60) for i in range(api.MAX_VOTES_PER_DAY)])
        conn.commit()
        conn.close()
        self.assertLimited(self.report(ip="10.60.3.1", lat=41.5003), api.RATE_DAILY_CAP)

    def test_merge_and_vote_count_the_daily_cap_alike(self):
        """Одно правило: голоса за сутки, кроме голоса за эту же отметку
        (он заменяет прежний)."""
        _, theirs = self.report(device="other", ip="10.60.6.2", lat=41.50)
        _, fresh = self.report(device="third", ip="10.60.6.3", lat=41.70)
        conn = sqlite3.connect(api.DB_PATH)
        now = time.time()
        conn.executemany("INSERT INTO votes(report_id, device, value, ts, ip) VALUES(?, 'me', 1, ?, '10.60.6.1')",
                         [(theirs["id"], now - 60)] +
                         [(200000 + i, now - 60) for i in range(api.MAX_VOTES_PER_DAY - 1)])
        conn.commit()
        conn.close()
        self.assertEqual(self.report(ip="10.60.6.1", lat=41.5003)[0], 200, "повтор за ту же точку — не новый голос")
        status, _ = _call(self.port, "POST", "/api/vote", {"id": theirs["id"], "device": "me", "value": 1},
                          ip="10.60.6.1")
        self.assertEqual(status, 200, "и у /api/vote так же")
        status, _ = _call(self.port, "POST", "/api/vote", {"id": fresh["id"], "device": "me", "value": 1},
                          ip="10.60.6.1")
        self.assertEqual(status, 429)
        self.assertLimited(self.report(ip="10.60.6.1", lat=41.7003), api.RATE_DAILY_CAP)

    def test_daily_address_cap_has_its_reason(self):
        old = api.IP_DAILY_CAPS["report"]
        api.IP_DAILY_CAPS["report"] = 1
        try:
            self.assertEqual(self.report(ip="10.60.4.1")[0], 200)
            self.assertLimited(self.report(device="second", ip="10.60.4.1", lat=41.5), api.RATE_DAILY_CAP)
        finally:
            api.IP_DAILY_CAPS["report"] = old

    def test_live_points_per_address_have_their_reason(self):
        for index in range(api.MAX_ACTIVE_PER_IP):
            self.assertEqual(self.report(device=f"p{index}", ip="10.60.5.1", lat=41.0 + index * 0.05)[0], 200)
        self.assertLimited(self.report(device="extra", ip="10.60.5.1", lat=42.5), api.RATE_IP_CAP)

    def test_old_client_still_sees_an_error(self):
        """Старая сборка (MobileCameraService, APIClient) смотрит только на код
        ответа; поле error осталось непустой строкой для тех, кто читает тело."""
        self.report()
        status, body = self.report(lat=41.6)
        self.assertEqual(status, 429)
        self.assertIsInstance(body.get("error"), str)
        self.assertTrue(body["error"])


class BotWitnessTest(ServerTestBase):
    """Голос из Telegram-бота (адрес «tg-…») — не независимый свидетель
    отметке приложения: бот сам выдаёт адрес и не видит GPS приложения."""

    def report(self, device, ip, lat=41.31, rtype="tripod"):
        status, body = _call(self.port, "POST", "/api/report",
                             {"lat": lat, "lon": 69.25, "device": device, "type": rtype}, ip=ip)
        self.assertEqual(status, 200)
        return body

    def item(self, rid):
        _, feed = _call(self.port, "GET", "/api/mobile")
        return next(r for r in feed["reports"] if r["id"] == rid)

    def expires(self, rid):
        conn = sqlite3.connect(api.DB_PATH)
        try:
            return conn.execute("SELECT expires FROM reports WHERE id = ?", (rid,)).fetchone()[0]
        finally:
            conn.close()

    def test_bot_merge_does_not_confirm_an_app_report(self):
        rid = self.report("phone", "10.61.0.1")["id"]
        before = self.expires(rid)
        merged = self.report("tg-dev", "tg-aaaaaaaaaaaaaaaa", lat=41.3101)
        self.assertEqual(merged["id"], rid)
        self.assertFalse(merged["confirmed"])
        self.assertFalse(self.item(rid)["confirmed"])
        self.assertEqual(self.expires(rid), before)

    def test_bot_vote_does_not_confirm_an_app_report(self):
        rid = self.report("phone", "10.61.1.1", rtype="post")["id"]
        _call(self.port, "POST", "/api/vote", {"id": rid, "device": "tg-dev", "value": 1, "kind": "pass"},
              ip="tg-bbbbbbbbbbbbbbbb")
        self.assertFalse(self.item(rid)["confirmed"])
        self.assertFalse(api.confirmed_independently(sqlite3.connect(api.DB_PATH), rid, "phone", "10.61.1.1"))

    def test_bot_users_still_confirm_each_other(self):
        rid = self.report("tg-one", "tg-cccccccccccccccc")["id"]
        merged = self.report("tg-two", "tg-dddddddddddddddd", lat=41.3101)
        self.assertTrue(merged["confirmed"])
        self.assertTrue(self.item(rid)["confirmed"])

    def test_app_confirms_a_bot_report(self):
        rid = self.report("tg-one", "tg-eeeeeeeeeeeeeeee")["id"]
        self.assertTrue(self.report("phone", "10.61.2.1", lat=41.3101)["confirmed"])
        self.assertTrue(self.item(rid)["confirmed"])

    def test_mine_does_not_count_the_bot(self):
        rid = self.report("phone", "10.61.3.1")["id"]
        _call(self.port, "POST", "/api/vote", {"id": rid, "device": "tg-dev", "value": 1},
              ip="tg-ffffffffffffffff")
        _, mine = _call(self.port, "POST", "/api/mine", {"device": "phone"}, ip="10.61.3.1")
        self.assertEqual(mine["reports"], [{"id": rid, "confirmers": 0}])

    def test_the_rule_is_one_string_everywhere(self):
        import admin
        import telegram_publish
        import traffic_speeds
        for module in (telegram_publish, traffic_speeds, admin):
            self.assertEqual(module.INDEPENDENT_VOTE_SQL, api.INDEPENDENT_VOTE_SQL, module.__name__)
        for module in (telegram_publish, traffic_speeds):
            self.assertEqual(module.INDEPENDENT_APP_VOTE_SQL, api.INDEPENDENT_APP_VOTE_SQL, module.__name__)

    def test_closure_confirmed_only_by_bots_does_not_route(self):
        """Перекрытие бота, подтверждённое только ботами: на карте подтверждено,
        но ни телефон (confirmers), ни маршрутизатор его в путь не берут."""
        import traffic_speeds
        rid = self.report("tg-author", "tg-1111111111111111", rtype="closure")["id"]
        for index in range(2):
            _call(self.port, "POST", "/api/vote", {"id": rid, "device": f"tg-v{index}", "value": 1},
                  ip=f"tg-{index:016d}")
        _, road = _call(self.port, "GET", "/api/road")
        item = next(r for r in road["reports"] if r["id"] == rid)
        self.assertTrue(item["confirmed"])
        self.assertEqual(item["confirmers"], 0)
        self.assertEqual(traffic_speeds.confirmed_events(api.DB_PATH, time.time()), [])
        _call(self.port, "POST", "/api/vote", {"id": rid, "device": "phone", "value": 1}, ip="10.61.9.1")
        _, road = _call(self.port, "GET", "/api/road")
        self.assertEqual(next(r for r in road["reports"] if r["id"] == rid)["confirmers"], 3)
        self.assertEqual([e[0] for e in traffic_speeds.confirmed_events(api.DB_PATH, time.time())], [rid])

    def test_unit_rule(self):
        self.assertFalse(api.independent_of("phone", "10.0.0.1", "bot", "tg-x"))
        self.assertTrue(api.independent_of("bot1", "tg-a", "bot2", "tg-b"))
        self.assertTrue(api.independent_of("bot1", "tg-a", "phone", "10.0.0.1"))


class GoneNeedsPassTest(ServerTestBase):
    """«Уже нет» снимает радар и треногу только как голос после проезда
    (kind=pass) с двух адресов или с трёх адресов любыми голосами; иначе —
    только срезка срока."""

    def setUp(self):
        super().setUp()
        _, made = _call(self.port, "POST", "/api/report",
                        {"lat": 41.31, "lon": 69.25, "device": "author", "type": "tripod"}, ip="10.62.0.1")
        self.rid = made["id"]

    def vote(self, device, ip, kind=None):
        body = {"id": self.rid, "device": device, "value": -1}
        if kind:
            body["kind"] = kind
        return _call(self.port, "POST", "/api/vote", body, ip=ip)[1]

    def expires(self):
        conn = sqlite3.connect(api.DB_PATH)
        try:
            return conn.execute("SELECT expires FROM reports WHERE id = ?", (self.rid,)).fetchone()[0]
        finally:
            conn.close()

    def test_two_noes_without_a_pass_only_cut_the_life(self):
        start = self.expires()
        self.vote("d1", "10.62.1.1")
        body = self.vote("d2", "10.62.1.2")
        self.assertTrue(body["active"], "два «Уже нет» с дивана сняли треногу")
        self.assertAlmostEqual(self.expires(), max(time.time() + api.DOWN_FLOOR, start - 2 * api.DOWN_PENALTY),
                               delta=5)

    def test_pass_and_couch_do_not_make_two(self):
        self.vote("d1", "10.62.2.1", kind="pass")
        self.assertTrue(self.vote("d2", "10.62.2.2")["active"])

    def test_two_passes_hide(self):
        self.vote("d1", "10.62.3.1", kind="pass")
        self.assertFalse(self.vote("d2", "10.62.3.2", kind="pass")["active"])

    def test_three_addresses_hide_without_a_pass(self):
        self.vote("d1", "10.62.4.1")
        self.vote("d2", "10.62.4.2")
        self.assertFalse(self.vote("d3", "10.62.4.3")["active"])

    def test_three_addresses_hide_even_after_older_yes_votes(self):
        """Кворум «больше нет, чем да» мешал бы, но gone с трёх адресов — нет."""
        for index in range(3):
            _call(self.port, "POST", "/api/vote", {"id": self.rid, "device": f"y{index}", "value": 1},
                  ip=f"10.62.5.{10 + index}")
        conn = sqlite3.connect(api.DB_PATH)
        conn.execute("UPDATE reports SET last_confirmed = ? WHERE id = ?", (time.time() - 5, self.rid))
        conn.execute("UPDATE votes SET ts = ? WHERE report_id = ?", (time.time() - 10, self.rid))
        conn.commit()
        conn.close()
        self.vote("d1", "10.62.5.1")
        self.assertTrue(self.vote("d2", "10.62.5.2")["active"])
        self.assertFalse(self.vote("d3", "10.62.5.3")["active"])


class BotGoneTest(ServerTestBase):
    """«Уже нет» из бота по отметке приложения только срезает срок."""

    def report(self, device, ip):
        return _call(self.port, "POST", "/api/report",
                     {"lat": 41.31, "lon": 69.25, "device": device, "type": "tripod"}, ip=ip)[1]["id"]

    def gone(self, rid, device, ip):
        return _call(self.port, "POST", "/api/vote",
                     {"id": rid, "device": device, "value": -1, "kind": "pass"}, ip=ip)[1]

    def expires(self, rid):
        conn = sqlite3.connect(api.DB_PATH)
        try:
            return conn.execute("SELECT expires FROM reports WHERE id = ?", (rid,)).fetchone()[0]
        finally:
            conn.close()

    def test_two_bot_passes_leave_an_app_report_alive(self):
        rid = self.report("phone", "10.63.0.1")
        start = self.expires(rid)
        self.gone(rid, "tg-a", "tg-aaaaaaaaaaaaaaaa")
        body = self.gone(rid, "tg-b", "tg-bbbbbbbbbbbbbbbb")
        self.assertTrue(body["active"], "два tg-pass сняли отметку приложения")
        self.assertLess(self.expires(rid), start, "но срок срезан")

    def test_three_bot_addresses_do_not_make_a_quorum_on_an_app_report(self):
        rid = self.report("phone", "10.63.1.1")
        for index in range(3):
            body = self.gone(rid, f"tg-{index}", f"tg-{index:016d}")
        self.assertTrue(body["active"])

    def test_bot_passes_hide_a_bot_report(self):
        rid = self.report("tg-author", "tg-cccccccccccccccc")
        self.gone(rid, "tg-a", "tg-aaaaaaaaaaaaaaaa")
        self.assertFalse(self.gone(rid, "tg-b", "tg-bbbbbbbbbbbbbbbb")["active"])

    def test_app_passes_still_hide_an_app_report(self):
        rid = self.report("phone", "10.63.2.1")
        self.gone(rid, "tg-a", "tg-aaaaaaaaaaaaaaaa")
        self.gone(rid, "p2", "10.63.2.2")
        self.assertFalse(self.gone(rid, "p3", "10.63.2.3")["active"])


class HardeningTest(unittest.TestCase):
    """38A (02.11.2026): задержки и заголовки. Свой сервер BoundedHTTPServer —
    тот же класс, что в проде, а не голый ThreadingHTTPServer базы тестов."""

    @classmethod
    def setUpClass(cls):
        cls.saved = (api.DB_PATH, api.TRAFFIC_DB_PATH, api.ETA_BOT_CONFIG)
        api.ETA_BOT_CONFIG = os.path.join(tempfile.gettempdir(), "radarmap-no-bot-%d.conf" % os.getpid())
        cls.tmp = tempfile.NamedTemporaryFile(suffix=".db", delete=False)
        cls.tmp.close()
        api.DB_PATH = cls.tmp.name
        api.init_db()
        cls.server = api.BoundedHTTPServer(("127.0.0.1", 0), api.Handler)
        cls.port = cls.server.server_address[1]
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        api.wait_maintenance()
        api.DB_PATH, api.TRAFFIC_DB_PATH, api.ETA_BOT_CONFIG = cls.saved
        os.unlink(cls.tmp.name)

    def setUp(self):
        api.wait_maintenance()
        with api._mobile_lock:
            api._mobile_cache = None
            api._road_cache = None

    def get(self, path, headers=None):
        req = urllib.request.Request(f"http://127.0.0.1:{self.port}{path}", headers=headers or {})
        try:
            with urllib.request.urlopen(req, timeout=10) as resp:
                return resp.status, dict(resp.headers), resp.read()
        except urllib.error.HTTPError as error:
            return error.code, dict(error.headers), error.read()

    def capture_stderr(self):
        import io
        import sys
        buffer, saved = io.StringIO(), sys.stderr
        sys.stderr = buffer
        self.addCleanup(setattr, sys, "stderr", saved)
        return buffer

    def test_listen_backlog_is_not_the_socketserver_default_of_five(self):
        self.assertGreaterEqual(api.BoundedHTTPServer.request_queue_size, 64)
        self.assertEqual(self.server.request_queue_size, api.LISTEN_BACKLOG)

    def test_hsts_only_when_nginx_confirms_tls(self):
        _, plain, _ = self.get("/api/health")
        self.assertNotIn("Strict-Transport-Security", plain, "HSTS по открытому :8090 — нет")
        _, tls, _ = self.get("/api/health", {"X-Forwarded-Proto": "https"})
        self.assertEqual(tls.get("Strict-Transport-Security"), api.HSTS_VALUE)
        self.assertNotIn("includeSubDomains", api.HSTS_VALUE, "soulmed.uz — чужой домен")
        _, cached, _ = self.get("/api/road", {"X-Forwarded-Proto": "https"})
        self.assertIn("Strict-Transport-Security", cached, "и на ответах с ETag")

    def test_road_list_does_not_wait_for_maintenance(self):
        """Чистка и проход сроков — своим потоком: раньше commit в GET ждал
        блокировку записи до 5 с, family.db — ещё до 2 с, и телефон с ним."""
        release = threading.Event()
        saved = api.enforce_retention

        def slow_retention(conn, now):
            release.wait(5)
            return {}
        api.enforce_retention = slow_retention
        self.addCleanup(setattr, api, "enforce_retention", saved)
        with api._cleanup_lock:
            api._last_cleanup = 0.0
            api._last_retention = 0.0
        started = time.monotonic()
        status, _, body = self.get("/api/road")
        spent = time.monotonic() - started
        release.set()
        api.wait_maintenance()
        self.assertEqual(status, 200)
        self.assertEqual(json.loads(body), {"reports": []})
        self.assertLess(spent, 2.0, "список не ждёт прохода сроков")

    def test_maintenance_still_purges_and_never_raises(self):
        now = time.time()
        conn = sqlite3.connect(api.DB_PATH)
        conn.execute("INSERT INTO reports(lat, lon, created, expires, device, type, ip, active) "
                     "VALUES(41.3, 69.2, ?, ?, 'old', 'radar', '10.0.0.1', 1)",
                     (now - 3 * 86400, now - 2 * 86400))
        conn.execute("INSERT INTO votes(report_id, device, value, ts) VALUES(424242, 'x', 1, 0)")
        conn.commit()
        api.maintenance(now)
        self.assertEqual(conn.execute("SELECT COUNT(*) FROM reports").fetchone()[0], 0)
        self.assertEqual(conn.execute("SELECT COUNT(*) FROM votes").fetchone()[0], 0)
        conn.close()
        saved = api.DB_PATH
        api.DB_PATH = os.path.join(tempfile.mkdtemp(), "нет", "reports.db")
        try:
            log = self.capture_stderr()
            api.maintenance(now)      # не бросает: строка в журнал
            self.assertIn("чистка отметок", log.getvalue())
        finally:
            api.DB_PATH = saved

    def test_slow_request_is_logged_without_address_query_or_token(self):
        log = self.capture_stderr()
        saved = api.SLOW_REQUEST_MS
        api.SLOW_REQUEST_MS = 0
        self.addCleanup(setattr, api, "SLOW_REQUEST_MS", saved)
        self.get("/api/road?lat=41.31&lon=69.25", {"X-Real-IP": "203.0.113.7"})
        self.get("/api/eta/AbCdEfGhIjKlMnOpQrSt12")
        text = log.getvalue()
        self.assertIn("медленный запрос: GET /api/road ", text)
        self.assertIn("ответ 200", text)
        self.assertIn("база ", text)
        self.assertIn("/api/eta/…", text)
        for leak in ("203.0.113.7", "127.0.0.1", "lat=", "41.31", "AbCdEfGh"):
            self.assertNotIn(leak, text)

    def test_fast_request_is_not_logged(self):
        log = self.capture_stderr()
        self.get("/api/health")
        self.assertNotIn("медленный запрос", log.getvalue())

    def test_slow_line_splits_the_time(self):
        line = api.slow_request_line("GET", "/api/road/?x=1", 1.2, queued=0.3, reading=0.01,
                                     db=1.1, commit=1.05, status=200)
        self.assertEqual(line, "медленный запрос: GET /api/road 1500 мс (ожидание потока 300, "
                               "чтение запроса 10, база 1100, из них commit 1050; ответ 200)")
        self.assertIn("(другой путь)", api.slow_request_line("GET", "/wp-login.php?u=admin", 1))
        self.assertIn("/api/eta/f/…", api.slow_request_line("GET", "/api/eta/f/secretaddr", 1))
        self.assertIn(" ? ", api.slow_request_line("DELETE\r\nX", "/api/road", 1))


class SearchMissTest(ServerTestBase):
    """«Адреса нет»: POST /api/search_miss и поле searchEmpty суточной статистики."""

    def miss(self, q="Амир Темур 108", cell="82_138", ip="10.9.0.1"):
        return _call(self.port, "POST", "/api/search_miss", {"q": q, "cell": cell}, ip=ip)

    def rows(self):
        conn = sqlite3.connect(api.DB_PATH)
        try:
            return conn.execute("SELECT q, q_key, cell, day, count FROM search_misses ORDER BY q_key").fetchall()
        finally:
            conn.close()

    def test_roundtrip_stores_normalized_key_cell_and_tashkent_day(self):
        status, body = self.miss("  Амир   ТЕМУР  108 ")
        self.assertEqual((status, body), (200, {"ok": True}))
        (q, key, cell, day, count), = self.rows()
        self.assertEqual((q, key, cell, count), ("Амир ТЕМУР 108", "амир темур 108", "82_138", 1))
        self.assertEqual(day, api.search_miss_day(time.time()))

    def test_repeat_in_the_same_cell_and_day_adds_to_the_counter(self):
        self.miss("Навои 12")
        self.miss("навои   12", ip="10.9.0.2")
        self.miss("Навои 12", cell="83_138")
        rows = self.rows()
        self.assertEqual([(r[1], r[2], r[4]) for r in rows], [("навои 12", "82_138", 2), ("навои 12", "83_138", 1)])

    def test_bad_input_is_refused(self):
        for q, cell in (("ab", "82_138"), ("x" * 61, "82_138"), ("12345", "82_138"), ("12 34/5", "82_138"),
                        ("   ", "82_138"), ("Навои\x00", "82_138"), ("Навои 12", "82-138"),
                        ("Навои 12", "82_138_1"), ("Навои 12", "строка"), ("Навои 12", ""),
                        (None, "82_138"), (123456, "82_138"), ("Навои 12", 82)):
            status, _ = self.miss(q, cell)
            self.assertEqual(status, 400, (q, cell))
        self.assertEqual(self.rows(), [])
        status, _ = _call(self.port, "POST", "/api/search_miss", ["q"])
        self.assertEqual(status, 400)

    def test_phone_card_and_mail_like_queries_are_refused(self):
        for q in ("+998 90 123 45 67", "тел 998901234567", "тел 998-90-123-45-67", "карта 8600 1234 5678 9012",
                  "паспорт AA1234567", "а1234 56", "тел (90) 123-45-67", "иван@mail.ru", "+ улица", "ab 12345 6",
                  "дом 1 2 3 4 5 6"):
            self.assertEqual(self.miss(q)[0], 400, q)
        self.assertEqual(self.rows(), [])

    def test_ordinary_addresses_with_numbers_still_pass(self):
        for q in ("Навои 12А", "Чиланзар 7 квартал 12", "Амир Темур 108", "9-квартал 14 дом", "ул Бунёдкор 4/2"):
            self.assertEqual(self.miss(q)[0], 200, q)

    def test_digits_only_is_not_accepted_but_boundary_lengths_are(self):
        self.assertEqual(self.miss("1234")[0], 400)
        self.assertEqual(self.miss("ул1")[0], 200)
        self.assertEqual(self.miss("я" * 60, cell="1_2")[0], 200)

    def test_no_address_or_device_is_stored(self):
        """Что НЕ должно лежать на диске: IP, устройство, время приёма."""
        _call(self.port, "POST", "/api/search_miss", {"q": "Навои 12", "cell": "1_2", "device": "dev-42"},
              ip="203.0.113.9")
        conn = sqlite3.connect(api.DB_PATH)
        try:
            columns = {r[1] for r in conn.execute("PRAGMA table_info(search_misses)")}
            dump = json.dumps(conn.execute("SELECT * FROM search_misses").fetchall())
        finally:
            conn.close()
        self.assertEqual(columns, {"q", "q_key", "cell", "day", "count"})
        self.assertNotIn("203.0.113.9", dump)
        self.assertNotIn("dev-42", dump)

    def test_daily_cap_per_address_lives_in_memory(self):
        for i in range(api.IP_DAILY_CAPS["search_miss"]):
            self.assertEqual(self.miss(f"Улица номер {i}", ip="10.9.9.9")[0], 200)
        self.assertEqual(self.miss("Ещё одна улица", ip="10.9.9.9")[0], 429)
        self.assertEqual(self.miss("Ещё одна улица", ip="10.9.9.8")[0], 200, "кап — на адрес")

    def test_rows_older_than_90_days_are_deleted(self):
        now = time.time()
        conn = sqlite3.connect(api.DB_PATH)
        try:
            for age, name in ((91, "старая"), (89, "свежая")):
                conn.execute("INSERT INTO search_misses(q, q_key, cell, day, count) VALUES(?, ?, '1_1', ?, 1)",
                             (name, name, api.search_miss_day(now - age * 86400)))
            conn.commit()
            done = api.enforce_retention(conn, now)
            left = [r[0] for r in conn.execute("SELECT q FROM search_misses")]
        finally:
            conn.close()
        self.assertEqual(done["search_misses"], 1)
        self.assertEqual(left, ["свежая"])

    def test_table_is_capped(self):
        with mock.patch.object(api, "MAX_SEARCH_MISS_ROWS", 1):
            self.assertEqual(self.miss("Первая улица")[0], 200)
            self.assertEqual(self.miss("Вторая улица")[0], 429)
            self.assertEqual(self.miss("Первая улица")[0], 200, "известный запрос только прибавляет счётчик")

    def test_stat_accepts_search_empty_with_a_ceiling(self):
        base = {"device": "d1", "day": "2026-12-14"}
        self.assertEqual(_call(self.port, "POST", "/api/stat", {**base, "searchEmpty": 7})[0], 200)
        self.assertEqual(_call(self.port, "POST", "/api/stat", {**base, "device": "d2", "searchEmpty": -3})[0], 200)
        self.assertEqual(_call(self.port, "POST", "/api/stat", {**base, "device": "d3", "searchEmpty": 10**9})[0], 200)
        self.assertEqual(_call(self.port, "POST", "/api/stat", {**base, "device": "d4", "searchEmpty": "много"})[0], 200)
        self.assertEqual(_call(self.port, "POST", "/api/stat", {**base, "device": "d5"})[0], 200)
        conn = sqlite3.connect(api.DB_PATH)
        try:
            got = dict(conn.execute("SELECT device, search_empty FROM usage_stats"))
        finally:
            conn.close()
        self.assertEqual(got, {"d1": 7, "d2": 0, "d3": 0, "d4": 0, "d5": 0})

    def test_stat_stores_failures_by_closed_key_list(self):
        base = {"day": "2026-12-14"}
        payloads = {
            "d1": {"failures": {"tileSha": 3, "routeTimeout": 1, "lat": 41.3, "bannerMinutes": "много"}},
            "d2": {"failures": {}},
            "d3": {"failures": "tileSha"},
            "d4": {},
            "d5": {"failures": {"tileFetch": 4}, "unknownField": {"x": 1}},
        }
        for device, extra in payloads.items():
            self.assertEqual(_call(self.port, "POST", "/api/stat", {**base, "device": device, **extra})[0], 200)
        conn = sqlite3.connect(api.DB_PATH)
        try:
            got = {d: json.loads(q).get("failures") for d, q in conn.execute("SELECT device, quality FROM usage_stats")}
        finally:
            conn.close()
        self.assertEqual(got, {"d1": {"tileSha": 3, "routeTimeout": 1, "bannerMinutes": 0},
                               "d2": {}, "d3": None, "d4": None, "d5": {"tileFetch": 4}})

    def test_search_empty_field_is_a_number_not_a_place_for_text(self):
        _call(self.port, "POST", "/api/stat", {"device": "d1", "day": "2026-12-14", "searchEmpty": "Навои 12"})
        conn = sqlite3.connect(api.DB_PATH)
        try:
            self.assertEqual(conn.execute("SELECT search_empty, quality FROM usage_stats").fetchone(), (0, "{}"))
        finally:
            conn.close()


if __name__ == "__main__":
    unittest.main(verbosity=2)
