#!/usr/bin/env python3
"""Тесты ленты Узгидромета: Atom → CAP → weather/alerts.json. Без сети — на
выгрузке 06.11.2026 целиком (7 записей, из них действует одна), выгрузке
02.11.2026 (два «Дождя») и трёхъязычном CAP января 2026 (сильный ветер,
Бухарская обл.) из server/fixtures/.
Запуск: python3 -m unittest test_build_weather_alerts
"""
import datetime
import json
import os
import tempfile
import unittest
import urllib.error

import build_weather_alerts as weather

HERE = os.path.dirname(os.path.abspath(__file__))
UTC = datetime.timezone.utc
LIVE = "uzhydromet_20261106"
BASE = "https://meteoalert.meteoinfo.ru/uzbekistan/cap-feed/ru/"


def fixture(name):
    with open(os.path.join(HERE, "fixtures", name), "rb") as handle:
        return handle.read()


def stamp(*parts):
    return datetime.datetime(*parts, tzinfo=UTC).timestamp()


def live_feed():
    """Лента 06.11.2026 как словарь «адрес → байты»."""
    folder = os.path.join(HERE, "fixtures", LIVE)
    files = {weather.FEED_URL: fixture(os.path.join(LIVE, "atom_ru.xml"))}
    for name in os.listdir(folder):
        if name != "atom_ru.xml":
            files[BASE + name] = fixture(os.path.join(LIVE, name))
    return files


class FeedTests(unittest.TestCase):
    def test_atom_gives_cap_links_from_its_own_host_only(self):
        links = weather.cap_links(fixture("uzhydromet_atom_ru.xml"))
        self.assertEqual(len(links), 2)
        self.assertTrue(all(link.startswith("https://meteoalert.meteoinfo.ru/uzbekistan/") for link in links))
        foreign = fixture("uzhydromet_atom_ru.xml").replace(
            b'type="application/cap+xml" href="https://meteoalert.meteoinfo.ru',
            b'type="application/cap+xml" href="https://evil.example')
        with self.assertRaises(weather.FeedError):
            weather.cap_links(foreign)

    def test_another_country_on_the_same_host_is_not_ours(self):
        foreign = fixture("uzhydromet_atom_ru.xml").replace(b"/uzbekistan/cap-feed/ru/2026", b"/russia/cap-feed/ru/2026")
        with self.assertRaises(weather.FeedError):
            weather.cap_links(foreign)

    def test_empty_feed_is_a_calm_answer_not_an_error(self):
        empty = b'<feed xmlns="http://www.w3.org/2005/Atom"><title>x</title></feed>'
        self.assertEqual(weather.cap_links(empty), [])

    def test_html_error_page_is_an_error_not_a_calm_answer(self):
        with self.assertRaises(weather.FeedError):
            weather.cap_links(b"<html><body>502 Bad Gateway</body></html>")

    def test_entity_tricks_are_refused(self):
        bomb = b'<?xml version="1.0"?><!DOCTYPE a [<!ENTITY x "x">]><a>&x;</a>'
        with self.assertRaises(weather.FeedError):
            weather.cap_links(bomb)
        padded = b"<!-- " + b" " * 8192 + b' --><!DOCTYPE a [<!ENTITY x "x">]><a>&x;</a>'
        with self.assertRaises(weather.FeedError):
            weather.safe_xml(padded)

    def test_oversized_document_is_refused(self):
        with self.assertRaises(weather.FeedError):
            weather.safe_xml(b"x" * (weather.MAX_BYTES + 1))

    def test_overflow_keeps_the_newest_links(self):
        entries = "".join(
            f'<entry><link type="application/cap+xml" href="{BASE}2026{i:04}.xml"/></entry>'
            for i in range(weather.MAX_ALERTS + 5))
        links = weather.cap_links(f'<feed xmlns="http://www.w3.org/2005/Atom">{entries}</feed>'.encode())
        self.assertEqual(len(links), weather.MAX_ALERTS)
        self.assertTrue(links[-1].endswith(f"2026{weather.MAX_ALERTS + 4:04}.xml"))
        self.assertFalse(any(link.endswith("20260000.xml") for link in links))


class CapTests(unittest.TestCase):
    def test_rain_alert_keeps_place_time_and_level(self):
        alert = weather.parse_cap(fixture("uzhydromet_cap_rain.xml"))
        self.assertEqual(alert["kind"], "rain")
        self.assertEqual(alert["level"], 1)
        self.assertEqual(alert["certainty"], "Likely")
        self.assertEqual(alert["texts"]["ru"]["area"], "Республика Каракалпакстан")
        self.assertEqual(alert["texts"]["ru"]["event"], "Дождь")
        self.assertIsNone(alert["texts"]["uz"], "узбекского в CAP нет — и мы его не придумываем")
        self.assertEqual(alert["onset"], stamp(2026, 11, 5, 6))
        self.assertEqual(alert["expires"], stamp(2026, 11, 6, 7))
        self.assertEqual(len(alert["polygons"]), 1)
        self.assertGreaterEqual(len(alert["polygons"][0]), 3)

    def test_three_language_cap_keeps_russian_and_uzbek_and_thins_polygons(self):
        alert = weather.parse_cap(fixture("uzhydromet_cap_wind_3lang.xml"))
        self.assertEqual(alert["kind"], "wind")
        self.assertEqual(alert["level"], 2)
        self.assertIn("ветр", alert["texts"]["ru"]["event"])
        self.assertEqual(alert["texts"]["uz"]["event"], "Kuchli shamol haqida ogohlantirish")
        self.assertEqual(alert["texts"]["uz"]["area"], "Buxoro viloyati")
        self.assertTrue(all(len(p) <= weather.MAX_POLYGON_POINTS + 1 for p in alert["polygons"]))

    def test_event_words_map_to_road_kinds(self):
        for text, kind in (("Гололёд", "ice"), ("Гололед на дорогах", "ice"), ("Скользкие дороги", "ice"),
                           ("Предупреждение о селе-паводковых явлениях", "mudflow"), ("Селевые потоки", "mudflow"),
                           ("Туман", "fog"), ("Пыльная буря", "dust"), ("Лавиноопасность", "avalanche"),
                           ("Сильный дождь", "rain"), ("Дождь со снегом", "snow"), ("Метель", "snow"),
                           ("Гроза", "storm"), ("Крупный град", "storm"), ("Сильная жара", "heat"),
                           ("Заморозки", "frost"), ("Солнечное затмение", "other")):
            self.assertEqual(weather.event_kind(text), kind, text)

    def test_words_that_only_look_like_an_event(self):
        self.assertEqual(weather.event_kind("Угроза засухи"), "other", "«угроза» — не гроза")
        self.assertEqual(weather.event_kind("Понижение на 10 градусов"), "other", "«градус» — не град")
        self.assertEqual(weather.event_kind("Пожарная опасность"), "other", "«пожар» — не жара")
        self.assertEqual(weather.event_kind("Сельское хозяйство"), "other", "«сельское» — не сель")
        self.assertEqual(weather.event_kind("Climate change"), "other", "change — не chang")

    def test_exercise_or_test_message_is_not_an_alert(self):
        test = fixture("uzhydromet_cap_rain.xml").replace(b"<status>Actual</status>", b"<status>Test</status>")
        self.assertIsNone(weather.parse_cap(test))

    def test_restricted_scope_is_not_an_alert(self):
        data = fixture("uzhydromet_cap_rain.xml").replace(b"<scope>Public</scope>", b"<scope>Restricted</scope>")
        self.assertIsNone(weather.parse_cap(data))

    def test_ack_and_error_messages_are_not_alerts(self):
        for kind in (b"Ack", b"Error"):
            data = fixture("uzhydromet_cap_rain.xml").replace(b"<msgType>Alert</msgType>",
                                                              b"<msgType>" + kind + b"</msgType>")
            self.assertIsNone(weather.parse_cap(data), kind)

    def test_foreign_sender_is_not_called_uzhydromet(self):
        data = fixture("uzhydromet_cap_rain.xml").replace(b"uzhymet@meteo.uz", b"someone@example.org")
        with self.assertRaises(weather.FeedError):
            weather.parse_cap(data)

    def test_alert_without_expiry_is_not_published(self):
        data = fixture("uzhydromet_cap_rain.xml")
        start = data.index(b"<expires>")
        end = data.index(b"</expires>") + len(b"</expires>")
        self.assertIsNone(weather.parse_cap(data[:start] + data[end:]))

    def test_past_and_unlikely_are_not_published(self):
        base = fixture("uzhydromet_cap_rain.xml")
        self.assertIsNone(weather.parse_cap(base.replace(b"<urgency>Immediate<", b"<urgency>Past<")))
        self.assertIsNone(weather.parse_cap(base.replace(b"<certainty>Likely<", b"<certainty>Unlikely<")))

    def test_alert_outside_the_country_is_not_published(self):
        data = fixture("uzhydromet_cap_rain.xml")
        start = data.index(b"<polygon>")
        end = data.index(b"</polygon>")
        far = data[:start] + b"<polygon>10,10 11,10 11,11 10,10" + data[end:]
        self.assertIsNone(weather.parse_cap(far))

    def test_alert_without_a_place_is_a_format_change_not_silence(self):
        data = fixture("uzhydromet_cap_rain.xml")
        start = data.index(b"<polygon>")
        end = data.index(b"</polygon>") + len(b"</polygon>")
        with self.assertRaises(weather.FeedError):
            weather.parse_cap(data[:start] + data[end:])

    def test_bad_coordinates_never_reach_the_file(self):
        points = weather.parse_polygon("41,69 nan,69 95,69 41,500 oops 42,70 43,71")
        self.assertEqual(points, [[41, 69], [42, 70], [43, 71]])

    def test_feed_text_is_one_bounded_line(self):
        self.assertEqual(weather.clean("Гололёд\n\t на\x00 дорогах‮", 80), "Гололёд на дорогах")
        self.assertEqual(len(weather.clean("а" * 500, weather.MAX_EVENT_CHARS)), weather.MAX_EVENT_CHARS)

    def test_cancel_without_info_still_cancels(self):
        cancel = (b'<alert xmlns="urn:oasis:names:tc:emergency:cap:1.2"><identifier>c-1</identifier>'
                  b"<sender>uzhymet@meteo.uz</sender><status>Actual</status><msgType>Cancel</msgType>"
                  b"<scope>Public</scope><references>uzhymet@meteo.uz,a-1,2026-11-02T06:54:41-00:00"
                  b"</references></alert>")
        self.assertEqual(weather.parse_cap(cancel), {"id": "c-1", "msg": "Cancel", "references": ["a-1"]})


class AssembleTests(unittest.TestCase):
    def setUp(self):
        self.rain = weather.parse_cap(fixture("uzhydromet_cap_rain.xml"))
        self.rain2 = weather.parse_cap(fixture("uzhydromet_cap_rain2.xml"))
        self.before = stamp(2026, 11, 3)

    def test_expired_alerts_drop_out(self):
        self.assertEqual(len(weather.assemble([self.rain, self.rain2], self.before)["alerts"]), 2)
        self.assertEqual(weather.assemble([self.rain, self.rain2], stamp(2026, 11, 7))["alerts"], [])

    def test_cancel_removes_the_referenced_alert(self):
        cancel = {"id": "cancel-1", "msg": "Cancel", "references": [self.rain["id"]]}
        payload = weather.assemble([self.rain, self.rain2, cancel], self.before)
        self.assertEqual([a["id"] for a in payload["alerts"]], [self.rain2["id"]])
        self.assertEqual(payload["source"], "Узгидромет")

    def test_expiry_beyond_the_horizon_is_a_typo_and_does_not_hang(self):
        typo = dict(self.rain, expires=int(self.before) + weather.MAX_HORIZON + 1)
        self.assertEqual(weather.assemble([typo], self.before)["alerts"], [])

    def test_expiry_before_onset_is_refused(self):
        broken = dict(self.rain, onset=self.rain["expires"] + 60)
        self.assertEqual(weather.assemble([broken], self.before)["alerts"], [])

    def test_update_keeps_the_key_of_its_first_message(self):
        one = dict(self.rain, id="a", msg="Alert", references=[])
        two = dict(self.rain, id="b", msg="Update", references=["a"])
        three = dict(self.rain, id="c", msg="Update", references=["b"])
        alerts = weather.assemble([one, two, three], self.before)["alerts"]
        self.assertEqual([(a["id"], a["key"]) for a in alerts], [("c", "a")],
                         "уточнённое предупреждение не должно зазвучать второй раз")

    def test_uzbek_text_appears_only_when_the_cap_has_it(self):
        ru_only = weather.assemble([self.rain], self.before)["alerts"][0]
        self.assertNotIn("uz", ru_only)
        self.assertEqual(ru_only["ru"]["event"], "Дождь")


class LiveFeedTests(unittest.TestCase):
    def test_seven_entries_hold_one_real_warning(self):
        # Три записи «Update» с expires = времени выпуска снимают три «Alert».
        payload, errors = weather.collect(now=stamp(2026, 11, 6, 4, 30), fetch=live_feed().__getitem__)
        self.assertEqual(errors, [])
        self.assertEqual([a["ru"]["area"] for a in payload["alerts"]], ["Республика Каракалпакстан"])
        self.assertEqual(payload["alerts"][0]["key"], payload["alerts"][0]["id"])
        self.assertEqual(payload["generated"], int(stamp(2026, 11, 6, 4, 30)))

    def test_a_week_later_nothing_is_left(self):
        payload, _ = weather.collect(now=stamp(2026, 11, 13), fetch=live_feed().__getitem__)
        self.assertEqual(payload["alerts"], [])

    def test_collect_runs_end_to_end_on_the_earlier_feed(self):
        files = {weather.FEED_URL: fixture("uzhydromet_atom_ru.xml")}
        files[BASE + "20261102065441-0034887.xml"] = fixture("uzhydromet_cap_rain.xml")
        files[BASE + "20261102065218-0034885.xml"] = fixture("uzhydromet_cap_rain2.xml")
        payload, errors = weather.collect(now=stamp(2026, 11, 3), fetch=files.__getitem__)
        self.assertEqual(errors, [])
        self.assertEqual({a["ru"]["area"] for a in payload["alerts"]},
                         {"Республика Каракалпакстан", "Наманганская область"})


class OutageTests(unittest.TestCase):
    """Лента — внешняя зависимость: пропажа не должна ни уронить сборщик, ни
    оставить неправду в файле."""

    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        self.out = os.path.join(self.dir.name, "weather", "alerts.json")
        self.now = stamp(2026, 11, 6, 4, 30)

    def read(self):
        with open(self.out, encoding="utf-8") as f:
            return json.load(f)

    def first_run(self):
        weather.run(out_path=self.out, now=self.now, fetch=live_feed().__getitem__)
        return os.path.getmtime(self.out), self.read()

    def test_good_run_writes_a_file_the_phone_can_read(self):
        _, body = self.first_run()
        self.assertEqual(body["v"], 1)
        self.assertEqual(len(body["alerts"]), 1)
        for field in ("id", "key", "kind", "level", "certainty", "expires", "ru", "polygons"):
            self.assertIn(field, body["alerts"][0])

    def test_no_network_leaves_the_file_alone(self):
        _, before = self.first_run()

        def down(url):
            raise OSError("нет сети")
        with self.assertRaises(OSError):
            weather.run(out_path=self.out, now=self.now + 7200, fetch=down)
        self.assertEqual(self.read(), before, "файл стареет сам — его generated и есть признак")

    def test_timeout_on_one_cap_cancels_the_run(self):
        # Пропущенный Cancel вернул бы снятое: лучше старый файл, чем неверный.
        _, before = self.first_run()
        files = live_feed()

        def flaky(url):
            if url.endswith("20261104032239-0034906.xml"):
                raise TimeoutError("таймаут")
            return files[url]
        with self.assertRaises(OSError):
            weather.run(out_path=self.out, now=self.now + 7200, fetch=flaky)
        self.assertEqual(self.read(), before)

    def test_5xx_on_one_cap_cancels_the_run_and_404_skips_it(self):
        files = live_feed()

        def broken(code):
            def fetch(url):
                if url.endswith("20261104032017-0034898.xml"):
                    raise urllib.error.HTTPError(url, code, "x", {}, None)
                return files[url]
            return fetch
        with self.assertRaises(OSError):
            weather.collect(now=self.now, fetch=broken(502))
        payload, errors = weather.collect(now=self.now, fetch=broken(404))
        self.assertEqual(len(errors), 1)
        self.assertEqual(len(payload["alerts"]), 1)

    def test_one_broken_document_does_not_silence_the_rest(self):
        files = live_feed()
        files[BASE + "20261104032017-0034898.xml"] = b"<not-closed"
        payload, errors = weather.collect(now=self.now, fetch=files.__getitem__)
        self.assertEqual(len(errors), 1)
        self.assertEqual(len(payload["alerts"]), 1)

    def test_all_documents_broken_means_the_format_changed(self):
        files = {url: (body if url == weather.FEED_URL else b"<html/>") for url, body in live_feed().items()}
        with self.assertRaises(weather.FeedError):
            weather.collect(now=self.now, fetch=files.__getitem__)

    def test_html_instead_of_the_feed_leaves_the_file_alone(self):
        _, before = self.first_run()
        with self.assertRaises(weather.FeedError):
            weather.run(out_path=self.out, now=self.now + 7200, fetch=lambda url: b"<html>maintenance</html>")
        self.assertEqual(self.read(), before)

    def test_main_reports_the_outage_and_keeps_running(self):
        files_dir = os.path.join(self.dir.name, "no-such-host")
        code = weather.main(["--feed", "file://" + files_dir, "--out", self.out])
        self.assertEqual(code, 1)
        self.assertFalse(os.path.exists(self.out))

    def test_unchanged_alerts_rewrite_hourly_only(self):
        self.first_run()
        files = live_feed()
        _, _, written = weather.run(out_path=self.out, now=self.now + 1800, fetch=files.__getitem__)
        self.assertFalse(written, "ничего не изменилось — ETag у телефона держится")
        _, _, written = weather.run(out_path=self.out, now=self.now + weather.REWRITE_EVERY, fetch=files.__getitem__)
        self.assertTrue(written, "иначе телефон счёл бы файл устаревшим")

    def test_change_is_written_at_once(self):
        self.first_run()
        files = live_feed()
        files.pop(BASE + "20261102065441-0034887.xml")
        files[weather.FEED_URL] = files[weather.FEED_URL].replace(b"20261102065441-0034887", b"20261104032239-0034906")
        _, _, written = weather.run(out_path=self.out, now=self.now + 60, fetch=files.__getitem__)
        self.assertTrue(written)
        self.assertEqual(self.read()["alerts"], [])


if __name__ == "__main__":
    unittest.main()
