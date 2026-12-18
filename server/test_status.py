"""Тесты пульта состояния: каждый класс «тихо умерло» обязан краснеть.

Сеть и подпись подменяются: проверки получают Context с фальшивым fetch.
Единственное исключение — test_real_signature: настоящий боевой overrides.json
проверяется настоящим openssl, чтобы подмена в остальных тестах не скрыла
поломку самой проверки подписи.
"""
import base64
import gzip
import hashlib
import json
import os
import shutil
import sqlite3
import tempfile
import time
import unittest
import urllib.error
from unittest import mock

import status as st

NOW = 1_790_000_000.0
DAY = 86400


def envelope(obj):
    payload = base64.b64encode(json.dumps(obj).encode()).decode()
    return json.dumps({"payload": payload, "sig": "c2ln"}).encode()


def http_date(ts):
    from email.utils import formatdate
    return formatdate(ts, usegmt=True)


class FakeWeb:
    """Сервер в памяти: путь → (тело по gzip, тело по identity, заголовки)."""

    def __init__(self):
        self.files = {}

    def put(self, path, body, plain=None, age_days=0, code=200):
        headers = {"Last-Modified": http_date(NOW - age_days * DAY)}
        self.files[path] = (code, body, body if plain is None else plain, headers)

    def __call__(self, path, gzip_ok=True, timeout=20):
        if path not in self.files:
            return st.Fetched(404)
        code, zipped, plain, headers = self.files[path]
        return st.Fetched(code, zipped if gzip_ok else plain, headers, ms=5)


def sign_limits(web):
    """Подписанный набор поверх текущего speed_limits_v2.json — как его
    выкладывает publish_limits.sh: копия под именем с sha и индекс к ней."""
    body = web.files["speed_limits_v2.json"][1]
    sha = hashlib.sha256(body).hexdigest()
    name = "limits/speed_limits_v2.%s.json" % sha[:16]
    web.put(name, body)
    web.put("speed_limits_index.json", envelope({
        "format": 1, "version": 1, "built": 1,
        "files": [{"format": 2, "name": name, "sha256": sha, "bytes": len(body)}]}))
    return name


def healthy_web():
    web = FakeWeb()
    web.put("api/health", b'{"ok": true}')
    web.put("api/mobile", b'{"reports": [{}, {}]}')
    cams = b'[{"id":1}]'
    web.put("cameras.json", cams)
    web.put("version.json", json.dumps({"version": 12, "count": 1, "updatedAt": "2026-09-01",
                                        "sha256": hashlib.sha256(cams).hexdigest(),
                                        "sig": "c2ln"}).encode())
    web.put("config.json", envelope({}))
    web.put("overrides.json", envelope({"items": []}))
    web.put("hotspots.json", envelope({"spots": [{}, {}]}), age_days=3)
    for path in ("speed_limits.json", "speed_limits_v2.json"):
        web.put(path, json.dumps({"version": NOW - 10 * DAY, "segments": []}).encode())
    sign_limits(web)
    tile = b'{"roads":[]}'
    sha = hashlib.sha256(tile).hexdigest()
    web.put("roads_index_v2.json", envelope({"version": 2, "tiles": {"a": {"sha256": sha}}}), age_days=2)
    web.put("roads/road2_a.json", tile)
    web.put("mvt_index.json", envelope({"version": 1, "tiles": {"1/2/3": {"sha256": sha}}}), age_days=2)
    web.put("mvt/1/2/3.mvt", tile)
    web.put("osrm/route/v1/driving/69.24,41.31;69.28,41.33?overview=false", b'{"code":"Ok"}')
    return web


class Base(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.db = os.path.join(self.dir, "reports.db")
        conn = sqlite3.connect(self.db)
        conn.executescript("""
            CREATE TABLE reports(created REAL);
            CREATE TABLE camera_reports(received REAL, camera_id INTEGER, reason TEXT, resolved INTEGER DEFAULT 0);
            CREATE TABLE feedback(received REAL);
            CREATE TABLE metrics(received REAL, device TEXT);
            CREATE TABLE usage_stats(device TEXT, day TEXT, quality TEXT, received REAL);
            CREATE TABLE overrides(camera_id INTEGER, decided_at REAL, published_at REAL);
        """)
        conn.commit()
        conn.close()
        os.makedirs(os.path.join(self.dir, "backups"))
        self.log = os.path.join(self.dir, "roads.log")
        self.web = healthy_web()

    def tearDown(self):
        shutil.rmtree(self.dir)

    def ctx(self, verify=lambda data, sig: True):
        return st.Context(now=NOW, fetcher=self.web, verify=verify, reports_db=self.db,
                          root=self.dir, roads_log=self.log,
                          osrm_live=lambda: os.path.join(self.dir, "osrm"))

    def sql(self, statement, args=()):
        conn = sqlite3.connect(self.db)
        conn.execute(statement, args)
        conn.commit()
        conn.close()


class HealthyTests(Base):
    def test_everything_green_on_a_healthy_server(self):
        for check in (st.check_api, st.check_cameras, st.check_limits, st.check_roads,
                      st.check_mvt, st.check_overrides, st.check_hotspots, st.check_config,
                      st.check_osrm):
            with self.subTest(check=check.__name__):
                self.assertEqual(check(self.ctx())["state"], st.OK, check(self.ctx()))

    def test_markers_are_counted(self):
        self.assertIn("меток на карте: 2", st.check_api(self.ctx())["summary"])


class RouteGraphAgeTests(Base):
    """Граф маршрутов собирается раз в месяц; старше 45 дней — красный."""

    def graph(self, age_days):
        folder = os.path.join(self.dir, "osrm")
        os.makedirs(folder, exist_ok=True)
        path = os.path.join(folder, "uzbekistan-latest.osrm.hsgr")
        with open(path, "wb") as handle:
            handle.write(b"x")
        stamp = NOW - age_days * st.DAY
        os.utime(path, (stamp, stamp))

    def test_fresh_graph_is_green(self):
        self.graph(10)
        self.assertEqual(st.check_osrm(self.ctx())["state"], st.OK)

    def test_month_old_graph_warns(self):
        self.graph(35)
        self.assertEqual(st.check_osrm(self.ctx())["state"], st.WARN)

    def test_graph_older_than_45_days_is_red(self):
        self.graph(46)
        self.assertEqual(st.check_osrm(self.ctx())["state"], st.BAD)

    def test_151_days_is_red(self):
        self.graph(151)
        got = st.check_osrm(self.ctx())
        self.assertEqual(got["state"], st.BAD)
        self.assertIn("151", got["summary"])

    def test_age_is_read_from_the_mounted_graph(self):
        # 18.12.2026: живой граф в osrm-29e от 12.12, а проверка читала июльский osrm/.
        self.graph(155)
        live = os.path.join(self.dir, "osrm-29e")
        os.makedirs(live)
        path = os.path.join(live, "uzbekistan.osrm.hsgr")
        with open(path, "wb") as handle:
            handle.write(b"x")
        os.utime(path, (NOW - 6 * st.DAY, NOW - 6 * st.DAY))
        ctx = self.ctx()
        ctx.osrm_live = lambda: live
        got = st.check_osrm(ctx)
        self.assertEqual(got["state"], st.OK, got)
        self.assertIn("6", got["summary"])


class SilentDeathTests(Base):
    """Ровно то, что нашёл осмотр 27.09.2026."""

    def test_stale_gz_behind_fresh_json_is_red(self):
        # Лимиты: nginx отдавал июльский .gz, .json был свежий.
        fresh = json.dumps({"version": NOW, "segments": []}).encode()
        july = json.dumps({"version": NOW - 74 * DAY, "segments": []}).encode()
        self.web.put("speed_limits.json", july, plain=fresh)
        result = st.check_limits(self.ctx())
        self.assertEqual(result["state"], st.BAD)
        self.assertIn("старый .gz", result["summary"])

    def test_missing_v2_is_red(self):
        del self.web.files["speed_limits_v2.json"]
        self.assertEqual(st.check_limits(self.ctx())["state"], st.BAD)

    def test_old_limits_warn_then_red(self):
        for age, state in ((50, st.WARN), (80, st.BAD)):
            for path in ("speed_limits.json", "speed_limits_v2.json"):
                self.web.put(path, json.dumps({"version": NOW - age * DAY}).encode())
            self.assertEqual(st.check_limits(self.ctx())["state"], state, age)

    def test_unsigned_limits_ask_the_owner(self):
        # Переход: индекса ещё нет. Не авария (приложение живёт на старом
        # пути), но незаконченный шаг — и пульт обязан назвать команду.
        del self.web.files["speed_limits_index.json"]
        result = st.check_limits(self.ctx())
        self.assertEqual(result["state"], st.WARN)
        self.assertIn("publish_limits.sh", result["summary"])

    def test_signed_set_behind_the_cron_asks_for_a_signature(self):
        # Крон переписал месяц, владелец ещё не подписал: телефоны с подписью
        # держат прошлый набор, и стареть молча он не должен.
        fresh = json.dumps({"version": NOW - DAY, "segments": [[60, [1, 2, 3, 4]]]}).encode()
        self.web.put("speed_limits_v2.json", fresh)
        result = st.check_limits(self.ctx())
        self.assertEqual(result["state"], st.WARN)
        self.assertIn("ждёт подписи", result["summary"])

    def test_signed_file_swapped_on_server_is_red(self):
        name = sign_limits(self.web)
        self.web.put(name, b'{"version":1,"segments":[[20,[1,2,3,4]]]}')
        result = st.check_limits(self.ctx())
        self.assertEqual(result["state"], st.BAD)
        self.assertIn("не сходится с подписью", result["summary"])

    def test_signed_file_missing_is_red(self):
        del self.web.files[sign_limits(self.web)]
        self.assertEqual(st.check_limits(self.ctx())["state"], st.BAD)

    def test_limits_index_with_foreign_signature_is_red(self):
        result = st.check_limits(self.ctx(verify=lambda data, sig: False))
        self.assertEqual(result["state"], st.BAD)
        self.assertIn("подпись", result["summary"])

    def test_never_published_hotspots_are_red(self):
        del self.web.files["hotspots.json"]
        result = st.check_hotspots(self.ctx())
        self.assertEqual(result["state"], st.BAD)
        self.assertIn("404", result["summary"])

    def test_weather_alerts_not_deployed_is_not_an_alarm(self):
        result = st.check_weather_alerts(self.ctx())
        self.assertEqual(result["state"], st.IDLE)
        self.assertIn("не выложен", result["summary"])

    def test_weather_alerts_fresh_file_is_green(self):
        self.web.put("weather/alerts.json", json.dumps({"generated": NOW - 1800, "alerts": [{}, {}]}).encode())
        result = st.check_weather_alerts(self.ctx())
        self.assertEqual(result["state"], st.OK)
        self.assertIn("действующих: 2", result["summary"])

    def test_weather_alerts_lost_feed_is_yellow_not_red(self):
        self.web.put("weather/alerts.json", json.dumps({"generated": NOW - 7 * 3600, "alerts": []}).encode())
        self.assertEqual(st.check_weather_alerts(self.ctx())["state"], st.WARN)
        self.web.put("weather/alerts.json", b"<html>")
        self.assertEqual(st.check_weather_alerts(self.ctx())["state"], st.WARN)

    def test_weather_today_states(self):
        self.assertEqual(st.check_weather_today(self.ctx())["state"], st.IDLE)
        self.web.put("weather/today.json", json.dumps({"gen": NOW - 1800, "points": [{"hazards": [{}]}, {}]}).encode())
        result = st.check_weather_today(self.ctx())
        self.assertEqual(result["state"], st.OK)
        self.assertIn("с явлениями: 1", result["summary"])
        self.web.put("weather/today.json", json.dumps({"gen": NOW - 3 * 3600, "points": []}).encode())
        self.assertEqual(st.check_weather_today(self.ctx())["state"], st.WARN)
        self.web.put("weather/today.json", b"<html>")
        self.assertEqual(st.check_weather_today(self.ctx())["state"], st.WARN)

    def test_failed_roads_build_is_visible_even_while_index_is_fresh(self):
        with open(self.log, "w") as f:
            f.write("=== 2026-09-20T04:17:02+05:00 обновление дорог ===\n--- 2/4\nok\n"
                    "=== 2026-09-27T04:17:01+05:00 обновление дорог ===\n--- 1/4: свежий OSM\n"
                    "uzbekistan-new.osm.pbf: FAILED\n")
        result = st.check_roads(self.ctx())
        self.assertEqual(result["state"], st.WARN)
        self.assertIn("2026-09-27", " ".join(result["details"]))

    def test_successful_rerun_clears_the_failure(self):
        with open(self.log, "w") as f:
            f.write("=== 2026-09-27T04:17:01+05:00 обновление дорог ===\nFAILED\n"
                    "=== 2026-09-27T17:55:16+05:00 обновление дорог ===\nuzbekistan-new.osm.pbf: OK\n")
        self.assertEqual(st.check_roads(self.ctx())["state"], st.OK)

    def test_stale_roads_warn_then_red(self):
        for age, state in ((12, st.WARN), (25, st.BAD)):
            code, body, plain, _ = self.web.files["roads_index_v2.json"]
            self.web.put("roads_index_v2.json", body, age_days=age)
            self.assertEqual(st.check_roads(self.ctx())["state"], state, age)

    def test_unpublished_candidate_is_yellow(self):
        self.web.put("roads_index_v2.json", self.web.files["roads_index_v2.json"][1], age_days=8)
        folder = os.path.join(self.dir, "work", "roads_tiles_candidate")
        os.makedirs(folder)
        path = os.path.join(folder, "index_payload_v2.json")
        open(path, "w").close()
        os.utime(path, (NOW - 4 * DAY, NOW - 4 * DAY))
        result = st.check_roads(self.ctx())
        self.assertEqual(result["state"], st.WARN)
        self.assertIn("не опубликован", " ".join(result["details"]))

    def test_tampered_tile_is_red(self):
        self.web.put("roads/road2_a.json", b'{"roads":["planted"]}')
        self.assertEqual(st.check_roads(self.ctx())["state"], st.BAD)
        self.web.put("mvt/1/2/3.mvt", b"planted")
        self.assertEqual(st.check_mvt(self.ctx())["state"], st.BAD)

    def test_waiting_moderator_decisions_warn_then_red(self):
        self.sql("INSERT INTO overrides VALUES (1, ?, NULL)", (NOW - 5 * DAY,))
        result = st.check_overrides(self.ctx())
        self.assertEqual(result["state"], st.WARN)
        self.assertIn("ждут выкатки 1", result["summary"])
        self.sql("INSERT INTO overrides VALUES (2, ?, NULL)", (NOW - 20 * DAY,))
        self.assertEqual(st.check_overrides(self.ctx())["state"], st.BAD)

    def test_published_decisions_do_not_count(self):
        self.sql("INSERT INTO overrides VALUES (1, ?, ?)", (NOW - 40 * DAY, NOW - 39 * DAY))
        self.assertEqual(st.check_overrides(self.ctx())["state"], st.OK)


class SignatureTests(Base):
    def test_bad_signature_is_red_everywhere(self):
        refuse = lambda data, sig: False  # noqa: E731
        for check in (st.check_cameras, st.check_config, st.check_overrides,
                      st.check_hotspots, st.check_roads, st.check_mvt):
            with self.subTest(check=check.__name__):
                self.assertEqual(check(self.ctx(verify=refuse))["state"], st.BAD)

    def test_no_openssl_is_not_a_forgery(self):
        # None — «нечем проверить»: пульт говорит об этом, но не кричит «подделка».
        result = st.check_config(self.ctx(verify=lambda data, sig: None))
        self.assertEqual(result["state"], st.OK)
        self.assertIn("не проверена", result["summary"])

    def test_camera_db_sha_mismatch_is_red(self):
        self.web.put("cameras.json", b'[{"id":2}]')
        self.assertEqual(st.check_cameras(self.ctx())["state"], st.BAD)

    def test_real_signature(self):
        # Боевой overrides.json от 07.08.2026, подписан ключом владельца.
        payload = base64.b64decode(
            "eyJ2ZXJzaW9uIjoxLCJ1cGRhdGVkQXQiOiIyMDI2LTA4LTA3IiwiaXRlbXMiOltdfQo=")
        sig = ("b363yePZHDC6Zw5DM+E2d+Lcw+dVTHAJe9CDEI5u2kzRNqQXrMQCG/KeXReZht6KLcd7"
               "J5GzA3qBCZTAfxJRDw==")
        verdict = st.verify_ed25519(payload, sig)
        if verdict is None:
            self.skipTest("openssl без Ed25519")
        self.assertTrue(verdict)
        self.assertFalse(st.verify_ed25519(payload + b" ", sig))


class OmtTests(Base):
    def test_unpublished_base_map_is_grey(self):
        self.assertEqual(st.check_omt(self.ctx())["state"], st.IDLE)

    def test_published_base_map_is_checked_like_a_phone(self):
        tile = b"omt-tile"
        sha = hashlib.sha256(tile).hexdigest()
        self.web.put("omt_index.json", envelope({"version": 1, "tiles": {"14/1/2": {"sha256": sha}}}), age_days=2)
        self.web.put("omt/14/1/2.pbf", tile)
        self.web.put("map_style.json", b"{}")
        self.assertEqual(st.check_omt(self.ctx())["state"], st.OK)
        self.web.put("omt/14/1/2.pbf", b"planted")
        self.assertEqual(st.check_omt(self.ctx())["state"], st.BAD)


class LocalTests(Base):
    def test_crowd_without_data_is_grey_not_red(self):
        self.assertEqual(st.check_crowd(self.ctx())["state"], st.IDLE)
        self.sql("INSERT INTO reports VALUES (?)", (NOW - DAY,))
        self.assertEqual(st.check_crowd(self.ctx())["state"], st.OK)

    def test_backup_age(self):
        self.assertEqual(st.check_backup(self.ctx())["state"], st.BAD)
        path = os.path.join(self.dir, "backups", "reports-20260927.db.gz")
        open(path, "w").close()
        os.utime(path, (NOW - 3600, NOW - 3600))
        # Копии только на том же диске — жёлтый: переживут всё, кроме сервера.
        self.assertEqual(st.check_backup(self.ctx())["state"], st.WARN)
        marker = os.path.join(self.dir, "backups", ".offsite")
        open(marker, "w").close()
        os.utime(marker, (NOW - 7200, NOW - 7200))
        result = st.check_backup(self.ctx())
        self.assertEqual(result["state"], st.OK)
        self.assertIn("вне VPS: 2 ч назад", result["summary"])
        os.utime(marker, (NOW - 5 * DAY, NOW - 5 * DAY))
        self.assertEqual(st.check_backup(self.ctx())["state"], st.WARN)
        os.utime(path, (NOW - 3 * DAY, NOW - 3 * DAY))
        self.assertEqual(st.check_backup(self.ctx())["state"], st.BAD)

    def test_cert(self):
        for left, state in ((40, st.OK), (10, st.WARN), (3, st.BAD)):
            self.assertEqual(st.check_cert(self.ctx(), days_left=lambda h, l=left: l)["state"], state)

    def test_a_crashing_check_is_red_not_a_crash(self):
        def boom(ctx):
            raise RuntimeError("сломалось")
        saved = st.CHECKS
        st.CHECKS = (boom,)
        try:
            report = st.run_all(self.ctx())
        finally:
            st.CHECKS = saved
        self.assertEqual(report["overall"], st.BAD)
        self.assertIn("сломалось", report["checks"][0]["summary"])


class CameraPipelineTests(Base):
    def test_quality_counts_follow_the_app_rules(self):
        cams = [
            {"road": [1], "dir": 90, "cls": "trunk", "twin": True},        # стороны доказаны
            {"road": [1], "dir": 90, "cls": "primary", "split": False},    # доказаны
            {"road": [1], "dir": 90, "cls": "primary", "split": True},     # не доказаны
            {"road": [1], "dir": 90, "cls": "footway", "twin": True},      # тротуар — не верим
            {"needsReview": True},
        ]
        line = st.camera_quality(cams)
        self.assertIn("профиль дороги 80%", line)
        self.assertIn("стороны доказаны 2", line)
        self.assertIn("приблизительная 1", line)
        self.assertIn("тротуаре/остановке 1", line)

    def test_unanswered_wrong_location_is_yellow(self):
        self.assertEqual(st.check_cameras(self.ctx())["state"], st.OK)
        self.sql("INSERT INTO camera_reports VALUES (?, 7, 'wrong_location', 0)", (NOW,))
        self.sql("INSERT INTO camera_reports VALUES (?, 7, 'wrong_location', 0)", (NOW,))
        self.sql("INSERT INTO camera_reports VALUES (?, 8, 'gone', 0)", (NOW,))
        result = st.check_cameras(self.ctx())
        self.assertEqual(result["state"], st.WARN)
        self.assertIn("без ответа: 1", " ".join(result["details"]))
        self.sql("UPDATE camera_reports SET resolved = 1")
        self.assertEqual(st.check_cameras(self.ctx())["state"], st.OK)

    def write_log(self, *lines):
        os.makedirs(os.path.join(self.dir, "api"), exist_ok=True)
        with open(os.path.join(self.dir, "api", "update.log"), "w") as f:
            f.write("\n".join(lines) + "\n")

    def stamp(self, days_ago):
        return time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(NOW - days_ago * DAY))

    def test_registry_polled_recently_is_green(self):
        self.write_log(self.stamp(2) + " UNCHANGED: 3480 cameras, hash a582")
        self.assertEqual(st.check_registry(self.ctx())["state"], st.OK)

    def test_registry_not_polled_is_yellow(self):
        # Ровно боевой случай: последний опрос — 3 августа.
        self.write_log(self.stamp(55) + " UNCHANGED: 3480 cameras, hash a582")
        self.assertEqual(st.check_registry(self.ctx())["state"], st.WARN)
        os.unlink(os.path.join(self.dir, "api", "update.log"))
        self.assertEqual(st.check_registry(self.ctx())["state"], st.WARN)

    def test_failed_poll_is_yellow(self):
        self.write_log(self.stamp(1) + " FETCH FAILED: timeout")
        self.assertEqual(st.check_registry(self.ctx())["state"], st.WARN)

    def test_registry_change_is_reported(self):
        self.write_log(self.stamp(9) + " CANDIDATE UPDATED: 3520 cameras, hash b1",
                       self.stamp(2) + " UNCHANGED: 3520 cameras, hash b1")
        result = st.check_registry(self.ctx())
        self.assertIn("CANDIDATE UPDATED", " ".join(result["details"]))


class DeliveryTests(Base):
    def phone(self, device, **versions):
        self.sql("INSERT INTO usage_stats VALUES (?, '2026-09-27', ?, ?)",
                 (device, json.dumps({"dataVersions": versions}), NOW - DAY))

    def run_delivery(self, **ages):
        ctx = self.ctx()
        st.check_cameras(ctx)
        st.check_roads(ctx)
        ctx.published_age.update(ages)
        return st.check_delivery(ctx)

    def test_no_reports_yet_is_grey(self):
        self.assertEqual(self.run_delivery()["state"], st.IDLE)

    def test_phones_on_old_data_warn_once_publication_settled(self):
        ctx = self.ctx()
        st.check_roads(ctx)
        current = ctx.published["roads"]
        self.phone("a", cameras=12, roads=current)
        self.phone("b", cameras=11, roads=current + 1)
        self.phone("c", cameras=11, roads=current + 1)
        fresh = self.run_delivery(cameras=1, roads=1)
        self.assertEqual(fresh["state"], st.OK, "сразу после публикации низкая доля — норма")
        self.assertIn("база камер 33%", fresh["summary"])
        self.assertIn("дороги 33%", fresh["summary"])
        self.assertEqual(self.run_delivery(cameras=10, roads=10)["state"], st.WARN)

    def test_phone_newer_than_server_counts_as_fresh(self):
        self.phone("a", cameras=13)
        self.assertIn("база камер 100%", self.run_delivery(cameras=30)["summary"])

    def test_fingerprint_is_stable(self):
        self.assertEqual(st.index_fingerprint(b"abc"),
                         int(hashlib.sha256(b"abc").hexdigest()[:7], 16))


class PhoneFailuresTests(Base):
    DAY_KEY = time.strftime("%Y-%m-%d", time.gmtime(NOW + 5 * 3600 - DAY))

    def phones(self, count, failing, **failures):
        for number in range(count):
            quality = {"failures": dict(failures) if number < failing else {}}
            self.sql("INSERT INTO usage_stats VALUES (?, ?, ?, ?)",
                     ("p%d" % number, self.DAY_KEY, json.dumps(quality), NOW - 3600))

    def test_few_phones_is_grey(self):
        self.phones(3, 3, tileSha=1)
        self.assertEqual(st.check_phone_failures(self.ctx())["state"], st.IDLE)

    def test_no_phone_with_failures_field_is_grey(self):
        for number in range(12):
            self.sql("INSERT INTO usage_stats VALUES (?, ?, '{}', ?)", ("p%d" % number, self.DAY_KEY, NOW))
        self.assertEqual(st.check_phone_failures(self.ctx())["state"], st.IDLE)

    def test_quiet_day_is_green(self):
        self.phones(40, 1, tileFetch=2)
        result = st.check_phone_failures(self.ctx())
        self.assertEqual(result["state"], st.OK)
        self.assertIn("тайлы 2%", result["summary"])

    def test_share_above_threshold_warns_with_a_sentence(self):
        self.phones(20, 4, tileSha=1)
        result = st.check_phone_failures(self.ctx())
        self.assertEqual(result["state"], st.WARN)
        self.assertIn("вчера у 20% телефонов (4 из 20) не грузились тайлы", result["details"])

    def test_route_failures_are_grouped(self):
        self.phones(10, 2, routeTimeout=3)
        result = st.check_phone_failures(self.ctx())
        self.assertEqual(result["state"], st.WARN)
        self.assertTrue(any("не строился маршрут" in line for line in result["details"]))

    def test_other_days_are_ignored(self):
        self.phones(12, 12, tileSha=1)
        self.sql("UPDATE usage_stats SET day = '2000-01-01'")
        self.assertEqual(st.check_phone_failures(self.ctx())["state"], st.IDLE)


class FakeResponse:
    def __init__(self, body, etag):
        self.body, self.status = body, 200
        self.headers = {"ETag": etag, "Last-Modified": http_date(NOW)}

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False

    def read(self):
        return self.body


class ConditionalFetchTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        patcher = mock.patch.object(st, "CACHE_DIR", self.tmp)
        patcher.start()
        self.addCleanup(patcher.stop)
        self.addCleanup(shutil.rmtree, self.tmp)
        self.big = b"x" * (st.CACHE_MIN_BYTES + 1)
        self.etag = '"a"'
        self.sent = []

    def serve(self, request, timeout=20):
        sent = request.get_header("If-none-match")
        self.sent.append(sent)
        if sent == self.etag:
            raise urllib.error.HTTPError(request.full_url, 304, "Not Modified", {"ETag": self.etag}, None)
        return FakeResponse(self.big, self.etag)

    def get(self, path="big.json", gzip_ok=False):
        with mock.patch.object(st.urllib.request, "urlopen", self.serve):
            return st.fetch(path, gzip_ok=gzip_ok)

    def test_unchanged_file_comes_from_304_with_its_body(self):
        self.get()
        again = self.get()
        self.assertEqual(self.sent, [None, '"a"'])
        self.assertTrue(again.ok)
        self.assertEqual(again.body, self.big, "проверки получают то же тело")
        self.assertIsNotNone(again.age_days(NOW), "возраст берётся из сохранённых заголовков")

    def test_changed_file_replaces_the_copy(self):
        self.get()
        self.etag, self.big = '"b"', b"y" * (st.CACHE_MIN_BYTES + 1)
        self.assertEqual(self.get().body, self.big)
        self.assertEqual(self.get().body, self.big)
        self.assertEqual(self.sent[-1], '"b"')

    def test_small_file_is_always_downloaded(self):
        self.big = b"small"
        self.get()
        self.get()
        self.assertEqual(self.sent, [None, None], "тайлы выборки проверяются настоящим телом")

    def test_full_download_returns_after_the_interval(self):
        with mock.patch.object(st.time, "time", return_value=NOW):
            self.get()
        with mock.patch.object(st.time, "time", return_value=NOW + st.CACHE_FULL_EVERY):
            self.get()
        self.assertEqual(self.sent, [None, None])

    def test_stale_gzip_stays_visible_next_to_fresh_plain(self):
        self.get(gzip_ok=True)
        old = self.big
        self.etag, self.big = '"new"', b"y" * (st.CACHE_MIN_BYTES + 1)
        plain = self.get(gzip_ok=False)
        self.assertNotEqual(plain.body, old, "записи gzip и identity не смешиваются")

    def test_broken_copy_means_a_plain_download(self):
        self.get()
        with open(st.cache_base("big.json", False) + ".meta", "w", encoding="utf-8") as f:
            f.write("{")
        self.get()
        self.assertEqual(self.sent, [None, None])


def interval(**over):
    base = {"mbit": 3.0, "cpu": 20.0, "mem": 1500, "route_ms": 100, "http": 100, "blocked": 0, "left": 0, "skipped": 0}
    base.update(over)
    return base


class CapacityVerdictTests(unittest.TestCase):
    def verdict(self, *items, channel=30):
        return st.capacity_verdict(list(items) or [interval()], channel)

    def test_calm_server_is_green_and_says_why(self):
        state, summary, advice = self.verdict()
        self.assertEqual(state, st.OK)
        self.assertIn("канал 3.0/30", summary)
        self.assertEqual(advice, [])

    def test_no_samples_is_not_a_verdict(self):
        self.assertEqual(st.capacity_verdict([], 30)[0], st.IDLE)

    def test_each_limit_names_what_to_change(self):
        cases = (({"mbit": 20.0}, st.WARN, "каналом"), ({"mbit": 27.0}, st.BAD, "каналом"),
                 ({"cpu": 75.0}, st.WARN, "ядер"), ({"cpu": 95.0}, st.BAD, "ядер"),
                 ({"mem": 400}, st.WARN, "памяти"), ({"mem": 100}, st.BAD, "памяти"),
                 ({"http": 100, "blocked": 5}, st.WARN, "CGNAT"), ({"left": 50}, st.WARN, "очередью"))
        for over, state, word in cases:
            with self.subTest(over=over):
                got, _, advice = self.verdict(interval(**over))
                self.assertEqual(got, state)
                self.assertIn(word, " ".join(advice))

    def test_peak_counts_not_the_average(self):
        calm = [interval() for _ in range(50)]
        self.assertEqual(self.verdict(*calm, interval(cpu=95.0))[0], st.BAD)

    def test_new_tariff_moves_the_channel_limit(self):
        self.assertEqual(self.verdict(interval(mbit=27.0), channel=200)[0], st.OK)

    def test_slow_route_needs_enough_samples(self):
        few = [interval(route_ms=900) for _ in range(st.LIMITS["route_min_samples"] - 1)]
        self.assertEqual(self.verdict(*few)[0], st.OK)
        many = few + [interval(route_ms=900)]
        self.assertIn("реплика", " ".join(self.verdict(*many)[2]))

    def test_saturation_alone_is_a_note_not_an_alarm(self):
        state, _, advice = self.verdict(interval(skipped=40))
        self.assertEqual(state, st.OK, "насыщение — штатная работа")
        self.assertIn("насыщение", " ".join(advice))


class CapacityCheckTests(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir)
        self.proc = os.path.join(self.dir, "proc")
        os.makedirs(os.path.join(self.proc, "net"))
        self.log = os.path.join(self.dir, "access.log")
        self.history = os.path.join(self.dir, "status.db")

    def machine(self, sent, total, idle):
        with open(self.proc + "/net/route", "w") as f:
            f.write("Iface Destination Gateway\nens3 00000000 01000000\n")
        with open(self.proc + "/net/dev", "w") as f:
            f.write("Inter-|\n face |\n    lo: 9 0 0 0 0 0 0 0 999 0\n  ens3: 5 0 0 0 0 0 0 0 %d 0\n" % sent)
        with open(self.proc + "/stat", "w") as f:
            f.write("cpu  %d 0 0 %d 0 0 0 0 0 0\n" % (total - idle, idle))
        with open(self.proc + "/meminfo", "w") as f:
            f.write("MemTotal: 2000000 kB\nMemAvailable: 1048576 kB\n")

    def run_at(self, now):
        ctx = st.Context(now=now, fetcher=None, root=self.dir, history_db=self.history, proc=self.proc, nginx_log=self.log)
        ctx.route_ms = 120
        return st.check_capacity(ctx)

    def test_two_samples_give_channel_and_cpu(self):
        self.machine(0, 1000, 900)
        self.assertEqual(self.run_at(NOW)["state"], st.IDLE, "первый замер — ещё не вывод")
        self.machine(300 * 125000 * 3, 2000, 1500)
        report = self.run_at(NOW + 300)
        self.assertEqual(report["state"], st.OK)
        self.assertIn("канал 3.0/30", report["summary"])
        self.assertIn("CPU 40", report["summary"])

    def test_reboot_resets_counters_without_a_false_peak(self):
        self.machine(10**12, 10**6, 10**5)
        self.run_at(NOW)
        self.machine(1000, 2000, 1000)
        self.assertEqual(self.run_at(NOW + 300)["state"], st.IDLE)

    def test_without_history_there_is_no_verdict(self):
        ctx = st.Context(now=NOW, fetcher=None, root=self.dir)
        self.assertEqual(st.check_capacity(ctx)["state"], st.IDLE)

    def test_http_counts_only_new_phone_requests(self):
        stamp = time.strftime("%d/%b/%Y:%H:%M:%S +0000", time.gmtime(NOW))
        old = time.strftime("%d/%b/%Y:%H:%M:%S +0000", time.gmtime(NOW - 900))
        with open(self.log, "w") as f:
            f.write('1.1.1.1 - - [%s] "GET /radarmap/a HTTP/1.1" 200 5 "-" "RadarMap/1"\n' % stamp)
            f.write('1.1.1.1 - - [%s] "GET /radarmap/a HTTP/1.1" 429 5 "-" "RadarMap/1"\n' % stamp)
            f.write('1.1.1.1 - - [%s] "GET /radarmap/a HTTP/1.1" 429 5 "-" "RadarMap/1"\n' % old)
            f.write('1.1.1.1 - - [%s] "GET /radarmap/a HTTP/1.1" 200 5 "-" "RadarMap-status/1"\n' % stamp)
            f.write('1.1.1.1 - - [%s] "GET /other HTTP/1.1" 429 5 "-" "x"\n' % stamp)
        self.assertEqual(st.count_http(self.log, NOW - 300), (2, 1))

    def test_builder_queue_is_read_from_its_own_database(self):
        os.makedirs(os.path.join(self.dir, "api"))
        conn = sqlite3.connect(os.path.join(self.dir, "api", "traffic.db"))
        conn.execute("CREATE TABLE traffic_meta(key TEXT PRIMARY KEY, value REAL)")
        conn.executemany("INSERT INTO traffic_meta VALUES(?, ?)", [("last_left", 7), ("last_skipped", 3)])
        conn.commit()
        conn.close()
        self.assertEqual(st.traffic_queue(self.dir), (7, 3))


class AlertTests(unittest.TestCase):
    def report(self, **states):
        return {"at": 1, "checks": [{"id": k, "title": k, "state": v, "summary": "s",
                                     "meaning": "что видит водитель"} for k, v in states.items()]}

    def test_first_run_is_silent(self):
        self.assertIsNone(st.changes({}, self.report(api=st.BAD)))

    def test_only_changes_alert(self):
        self.assertIsNone(st.changes({"api": st.BAD}, self.report(api=st.BAD)))
        self.assertIn("🔴", st.changes({"api": st.OK}, self.report(api=st.BAD)))
        self.assertIn("✅", st.changes({"api": st.BAD}, self.report(api=st.OK)))

    def test_message_is_structured_worst_first_with_meaning_and_link(self):
        report = self.report(api=st.BAD, limits=st.WARN, backup=st.OK)
        text = st.changes({"api": st.OK, "limits": st.OK, "backup": st.BAD}, report)
        lines = text.split("\n")
        self.assertEqual(lines[0], "🔴 <b>RadarMap: сбой на сервере</b>")
        self.assertTrue(lines[2].startswith("🔴 <b>"), "сломанное — первым")
        self.assertTrue(lines[3].startswith("<i>"), "под сломанным — что это значит")
        self.assertTrue(lines[4].startswith("🟡 <b>") and lines[5].startswith("✅ <b>"))
        self.assertTrue(lines[-1].startswith("Пульт: ") and lines[-1].endswith("/admin/status"))

    def test_server_text_is_escaped_for_telegram_html(self):
        report = {"checks": [{"id": "api", "title": "API", "state": st.BAD,
                              "summary": "ответ <html>", "meaning": "a & b"}]}
        text = st.changes({"api": st.OK}, report)
        self.assertIn("ответ &lt;html&gt;", text)
        self.assertIn("a &amp; b", text)

    def test_idle_and_ok_are_the_same_for_alerts(self):
        self.assertIsNone(st.changes({"crowd": st.OK}, self.report(crowd=st.IDLE)))

    def test_history_roundtrip_and_pruning(self):
        folder = tempfile.mkdtemp()
        try:
            conn = st.open_history(os.path.join(folder, "s.db"))
            st.record(conn, {"at": 100, "checks": [{"id": "api", "state": st.OK}]})
            st.record(conn, {"at": 100 + 31 * DAY, "checks": [{"id": "api", "state": st.BAD}]})
            self.assertEqual(st.previous_states(conn), {"api": st.BAD})
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM history").fetchone()[0], 1)
            conn.close()
        finally:
            shutil.rmtree(folder)


class TrafficTest(unittest.TestCase):
    """33F: пробки — покрытие, свежесть, стенд."""

    def setUp(self):
        self.root = tempfile.mkdtemp()
        os.makedirs(os.path.join(self.root, "api"))
        os.makedirs(os.path.join(self.root, "www", "traffic"))
        import traffic_build as tb
        conn = sqlite3.connect(os.path.join(self.root, "api", "traffic.db"))
        tb.schema(conn)
        for piece in (1, 2):
            conn.execute("INSERT INTO traffic_samples(u, v, kmh, weight, ts, piece, passed, src, gen) "
                         "VALUES(1, 2, 10, 50, ?, ?, 1, hex(randomblob(4)), 1)", (NOW - 60, piece))
        conn.commit()
        conn.close()
        self.now_json(NOW - 60)

    def tearDown(self):
        shutil.rmtree(self.root)

    def now_json(self, generated):
        with open(os.path.join(self.root, "www", "traffic", "now.json"), "w") as f:
            json.dump({"v": 1, "generated": generated, "edges": []}, f)

    def stand(self, cycle_age, jam_rows=0):
        stand = os.path.join(self.root, "osrm-mld")
        os.makedirs(os.path.join(stand, "pristine"))
        os.makedirs(os.path.join(stand, "b"))
        os.symlink("b", os.path.join(stand, "current"))
        with open(os.path.join(stand, "b", "speeds.csv"), "w") as f:
            f.write("1,2,50.0,2.778\n" * jam_rows)
        for name, age in (("cycle.stamp", cycle_age), ("customize.ok", cycle_age), ("speeds.csv", 3600)):
            path = os.path.join(stand, name)
            open(path, "a").close()
            os.utime(path, (NOW - age, NOW - age))

    def check(self, probe=lambda: (True, 12)):
        return st.check_traffic(st.Context(now=NOW, root=self.root), probe=probe)

    def test_coverage_counts(self):
        got = self.check()
        self.assertEqual(got["state"], st.OK)
        self.assertIn("кусков за час 2", got["summary"])
        self.assertIn("карта 1, путь 1", got["summary"])

    def test_no_database_is_idle(self):
        os.unlink(os.path.join(self.root, "api", "traffic.db"))
        self.assertEqual(self.check()["state"], st.IDLE)

    def test_stale_now_json_warns(self):
        self.now_json(NOW - 11 * 60)
        got = self.check()
        self.assertEqual(got["state"], st.WARN)
        self.assertIn("сборщик стоит", got["summary"])

    def test_speeds_file_older_than_15_minutes_warns(self):
        self.stand(cycle_age=16 * 60, jam_rows=3)
        got = self.check()
        self.assertEqual(got["state"], st.WARN)
        self.assertIn("старше 15 мин — стенд держит прошлую пробку", got["summary"])

    def test_fresh_cycle_and_healthy_stand(self):
        self.stand(cycle_age=4 * 60)
        got = self.check()
        self.assertEqual(got["state"], st.OK)
        self.assertIn("стенд 8094: строит за 12 мс", got["details"])
        self.assertTrue(any("удачный customize" in d for d in got["details"]))

    def test_dead_stand_warns(self):
        self.stand(cycle_age=60)
        self.assertEqual(self.check(probe=lambda: (False, 10000))["state"], st.WARN)

    def test_stand_without_cycle_is_said(self):
        self.stand(cycle_age=60)
        os.unlink(os.path.join(self.root, "osrm-mld", "cycle.stamp"))
        self.assertIn("цикл не включён", self.check()["summary"])


class SearchPatchTests(Base):
    """«Адреса и места в поиске»: принятые правки ждут публикации заплатки."""

    def setUp(self):
        super().setUp()
        self.sql("CREATE TABLE map_edits(id INTEGER, kind TEXT, status INTEGER, version INTEGER, updated REAL)")
        self.sql("CREATE TABLE release_meta(key TEXT PRIMARY KEY, value TEXT)")
        self.web.put("search_patch.json", envelope({"houses": [{}, {}], "venues": [{}], "aliases": []}), age_days=1)

    def edit(self, kind="address", status=1, version=1, age_days=0, edit_id=1):
        self.sql("INSERT INTO map_edits VALUES (?, ?, ?, ?, ?)", (edit_id, kind, status, version, NOW - age_days * st.DAY))

    def test_published_and_nothing_waiting_is_green(self):
        result = st.check_search_patch(self.ctx())
        self.assertEqual(result["state"], st.OK)
        self.assertIn("домов 2, мест 1", result["summary"])

    def test_never_published_without_edits_is_green(self):
        del self.web.files["search_patch.json"]
        self.assertEqual(st.check_search_patch(self.ctx())["state"], st.OK)

    def test_accepted_edits_wait_then_warn_then_red(self):
        self.edit(age_days=1)
        self.assertEqual(st.check_search_patch(self.ctx())["state"], st.OK)
        self.edit(age_days=3, edit_id=2, kind="venue")
        warned = st.check_search_patch(self.ctx())
        self.assertEqual(warned["state"], st.WARN)
        self.assertIn("ждут выкатки 2", warned["summary"])
        self.assertIn("Адреса и места", warned["summary"])
        self.edit(age_days=9, edit_id=3, kind="street_alias")
        self.assertEqual(st.check_search_patch(self.ctx())["state"], st.BAD)

    def test_edits_already_in_the_published_patch_do_not_wait(self):
        self.edit(age_days=9)
        self.sql("INSERT INTO release_meta VALUES ('search_patch_published', '4')")
        self.sql("INSERT INTO release_meta VALUES ('search_patch_ids:4', '[[1, 1]]')")
        self.assertEqual(st.check_search_patch(self.ctx())["state"], st.OK)
        self.sql("UPDATE map_edits SET version = 2")
        self.assertEqual(st.check_search_patch(self.ctx())["state"], st.BAD, "правка изменена после публикации — снова ждёт")

    def test_drafts_published_and_other_kinds_do_not_count(self):
        self.edit(status=0, age_days=30)
        self.edit(status=2, age_days=30, edit_id=2)
        self.edit(kind="lanes", age_days=30, edit_id=3)
        self.assertEqual(st.check_search_patch(self.ctx())["state"], st.OK)

    def test_never_published_with_old_edits_is_red(self):
        del self.web.files["search_patch.json"]
        self.edit(age_days=9)
        result = st.check_search_patch(self.ctx())
        self.assertEqual(result["state"], st.BAD)
        self.assertIn("не публиковалась", result["summary"])

    def test_bad_signature_is_red(self):
        self.assertEqual(st.check_search_patch(self.ctx(verify=lambda data, sig: False))["state"], st.BAD)

    def test_a_database_without_the_editor_tables_is_not_an_error(self):
        self.sql("DROP TABLE map_edits")
        self.assertEqual(st.check_search_patch(self.ctx())["state"], st.OK)


if __name__ == "__main__":
    unittest.main(verbosity=1)


class LoadCheckTests(unittest.TestCase):
    """Нагрузка и ошибки по журналу radarmap_timing (check_load)."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir)
        self.log = os.path.join(self.dir, "radarmap_timing.log")
        self.history = os.path.join(self.dir, "status.db")

    def write(self, lines):
        with open(self.log, "w") as f:
            f.write("\n".join(lines) + "\n")

    def line(self, group, status=200, total=0.05, upstream="-", ago=60, probe=0):
        return "%.3f %s %d %.3f %s %d" % (NOW - ago, group, status, total, upstream, probe)

    def check(self, now=NOW):
        return st.check_load(st.Context(now=now, fetcher=None, root=self.dir, history_db=self.history,
                                        timing_log=self.log))

    def test_without_the_log_there_is_no_verdict(self):
        self.assertEqual(self.check()["state"], st.IDLE)

    def test_quiet_healthy_traffic_is_ok_with_lines_per_group(self):
        self.write([self.line("api", upstream="0.040") for _ in range(30)] + [self.line("tiles")] * 5)
        report = self.check()
        self.assertEqual(report["state"], st.OK)
        self.assertIn("ошибок нет", report["summary"])
        self.assertTrue(any(d.startswith("API: 30 запр.") and "p95 40 мс" in d for d in report["details"]))

    def test_server_errors_over_five_percent_are_bad(self):
        self.write([self.line("api", upstream="0.04") for _ in range(40)]
                   + [self.line("api", status=502, upstream="0.01") for _ in range(4)])
        report = self.check()
        self.assertEqual(report["state"], st.BAD)
        self.assertIn("API: ошибок 9", report["summary"])

    def test_one_error_in_little_traffic_does_not_alarm(self):
        self.write([self.line("osrm", upstream="0.1") for _ in range(10)] + [self.line("osrm", status=500)])
        self.assertEqual(self.check()["state"], st.OK)

    def test_tile_cancels_are_not_errors_but_api_timeouts_are(self):
        self.write([self.line("tiles", status=499) for _ in range(30)] + [self.line("tiles")] * 30)
        self.assertEqual(self.check()["state"], st.OK, "отмена тайла при сдвиге карты — не сбой")
        self.write([self.line("api", status=499, upstream="-") for _ in range(5)] + [self.line("api")] * 30)
        self.assertEqual(self.check()["state"], st.BAD)

    def test_slow_routing_service_warns_then_breaks(self):
        self.write([self.line("osrm", upstream="3.5") for _ in range(25)])
        self.assertEqual(self.check()["state"], st.WARN)
        self.write([self.line("osrm", upstream="9.0") for _ in range(25)])
        report = self.check()
        self.assertEqual(report["state"], st.BAD)
        self.assertIn("Маршруты: отвечает 9000 мс", report["summary"])

    def test_slow_static_download_is_the_phone_not_the_server(self):
        self.write([self.line("data", total=40.0) for _ in range(30)])
        self.assertEqual(self.check()["state"], st.OK)

    def test_probes_and_old_lines_are_ignored(self):
        self.write([self.line("api", status=500, probe=1) for _ in range(30)]
                   + [self.line("api", status=500, ago=3600) for _ in range(30)])
        report = self.check()
        self.assertEqual(report["state"], st.OK)
        self.assertIn("запросов не было", report["summary"])

    def test_history_stores_only_new_requests_per_run(self):
        self.write([self.line("api", upstream="0.05", ago=100) for _ in range(3)])
        self.check()
        self.check(now=NOW + 300)
        conn = sqlite3.connect(self.history)
        rows = conn.execute("SELECT at, grp, n FROM load ORDER BY at").fetchall()
        conn.close()
        self.assertEqual(rows[0][1:], ("api", 3))
        self.assertEqual(rows[1][1:], ("", 0), "второй прогон — новых нет, строка-метка времени")

    def test_upstream_with_several_tries_is_summed(self):
        self.write(["%.3f osrm 200 0.300 0.100, 0.150 0" % (NOW - 10)])
        (at, group, status, total, upstream), = st.read_timing(self.log, NOW - 60)
        self.assertAlmostEqual(upstream, 0.25)
