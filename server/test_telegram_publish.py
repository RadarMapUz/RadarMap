#!/usr/bin/env python3
"""Тесты публикации в Telegram: выборка (только подтверждённые независимо),
группировка по городу, формат строки, защита от утечки (ни device, ни ip, ни
секунд), идемпотентность (второй прогон не шлёт), адрес из нашей клетки,
отсутствие конфига. Без сети: отправитель подменён.
Запуск: python3 server/test_telegram_publish.py
"""
import json
import os
import re
import sqlite3
import tempfile
import time
import unittest
import io

import api
import telegram_publish as tg

#: 2026-10-12 09:37:48 UTC = 14:37:48 по Ташкенту → в канале «14:35».
NOW = 1791797868.0
DEVICE = "0f3c7b2e-aaaa-bbbb-cccc-1234567890ab"
IP = "203.0.113.77"
CONFIG = {"token": "123:abc", "chat_id": "@radarmap_uz"}


class Stand(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.reports = os.path.join(self.dir, "reports.db")
        self.journal = os.path.join(self.dir, "telegram.db")
        saved = api.DB_PATH
        api.DB_PATH = self.reports
        try:
            api.init_db()
        finally:
            api.DB_PATH = saved
        self.sent = []
        self.calls = []
        self.call_error = None

    def sender(self, token, chat_id, text):
        self.sent.append((chat_id, text))
        return 100 + len(self.sent)

    def add(self, lat, lon, kind="tripod", created=NOW - 600, active=1,
            device=DEVICE, ip=IP, expires=None):
        conn = sqlite3.connect(self.reports)
        cur = conn.execute(
            "INSERT INTO reports(lat, lon, created, expires, device, ip, type, active) "
            "VALUES(?,?,?,?,?,?,?,?)",
            (lat, lon, created, expires or created + 6 * 3600, device, ip, kind, active))
        conn.commit()
        rid = cur.lastrowid
        conn.close()
        return rid

    def vote(self, rid, device="other-device", ip="198.51.100.5", value=1):
        conn = sqlite3.connect(self.reports)
        conn.execute("INSERT OR REPLACE INTO votes(report_id, device, value, ts, ip, kind) "
                     "VALUES(?,?,?,?,?,'')", (rid, device, value, NOW - 300, ip))
        conn.commit()
        conn.close()

    def confirm(self, rid):
        """Канал публикует от двух независимых подтверждений."""
        self.vote(rid)
        self.vote(rid, device="third-device", ip="198.51.100.6")

    def caller(self, token, method, payload):
        self.calls.append((method, payload))
        if self.call_error is not None:
            raise self.call_error
        return True

    def run_once(self, now=NOW, **kw):
        kw.setdefault("caller", self.caller)
        return tg.run(self.reports, self.journal, CONFIG, now=now, sender=self.sender, **kw)


class SelectionTests(Stand):
    def test_only_independently_confirmed_live_reports_of_our_kinds(self):
        confirmed = self.add(41.3111, 69.2797)
        self.vote(confirmed)
        self_voted = self.add(41.32, 69.28)
        self.vote(self_voted, device="d2", ip=IP)              # тот же адрес — не считается
        same_device = self.add(41.33, 69.28)
        self.vote(same_device, device=DEVICE, ip="198.51.100.9")   # то же устройство
        no_ip = self.add(41.34, 69.28)
        self.vote(no_ip, ip="")                                 # старый голос без ip
        self.add(41.35, 69.28, kind="accident"); self.vote(4 + 1)
        old = self.add(41.36, 69.28, created=NOW - 4 * 3600); self.vote(old)
        dead = self.add(41.37, 69.28, active=0); self.vote(dead)
        downvoted = self.add(41.38, 69.28); self.vote(downvoted, value=-1)

        conn = sqlite3.connect(self.reports)
        rows = tg.select_confirmed(conn, now=NOW)
        conn.close()
        self.assertEqual([r["id"] for r in rows], [confirmed])
        self.assertEqual(rows[0]["confirmations"], 1)
        self.assertNotIn("device", rows[0])
        self.assertNotIn("ip", rows[0])

    def test_confirmations_count_distinct_addresses(self):
        rid = self.add(41.3111, 69.2797)
        self.vote(rid, device="a", ip="198.51.100.1")
        self.vote(rid, device="b", ip="198.51.100.1")   # тот же адрес — один человек
        self.vote(rid, device="c", ip="198.51.100.2")
        conn = sqlite3.connect(self.reports)
        rows = tg.select_confirmed(conn, now=NOW)
        conn.close()
        self.assertEqual(rows[0]["confirmations"], 2)


class TextTests(unittest.TestCase):
    def report(self, lat, lon, kind="tripod", count=2, created=NOW):
        return {"id": 1, "lat": lat, "lon": lon, "type": kind, "created": created,
                "confirmations": count}

    def test_line_format_with_coordinates_and_rounded_time(self):
        line = tg.line_for(self.report(41.311081, 69.279737))
        self.assertEqual(
            line.split("\n")[0],
            "📍 Ташкент · тренога · 41.3111, 69.2797 · подтверждена 2 водителями · 14:35")
        self.assertIn("openstreetmap.org/?mlat=41.3111&mlon=69.2797", line)
        self.assertNotIn("41.311081", line, "шесть знаков — это уже след, а не место")

    def test_address_replaces_coordinates_and_one_driver_declines(self):
        line = tg.line_for(self.report(41.3111, 69.2797, kind="post", count=1),
                           address="Амира Темура, 12")
        self.assertTrue(line.startswith(
            "📍 Ташкент · пост ДПС · Амира Темура, 12 · подтверждена 1 водителем · 14:35"))

    def test_time_is_rounded_down_to_five_minutes(self):
        self.assertEqual(tg.local_time(NOW), "14:35")               # 14:37:48
        self.assertEqual(tg.local_time(NOW - 180), "14:30")         # 14:34:48
        self.assertEqual(tg.local_time(NOW + 133), "14:40")         # 14:40:01

    def test_nearest_city_and_the_highway_label(self):
        self.assertEqual(tg.city_label(39.6542, 66.9597), "Самарканд")
        self.assertEqual(tg.city_label(37.2242, 67.2783), "Термез")
        self.assertEqual(tg.city_label(42.4531, 59.6103), "Нукус")
        # Между Джизаком и Гулистаном, в 40 км от Джизака — трасса.
        label = tg.city_label(40.33, 68.17)
        self.assertRegex(label, r"^(Джизак|Гулистан), \d+ км$")

    def test_grouping_is_one_message_per_city_ordered_by_time(self):
        reports = [
            {"id": 3, "lat": 39.6542, "lon": 66.9597, "type": "radar", "created": NOW - 100, "confirmations": 1},
            {"id": 1, "lat": 41.3111, "lon": 69.2797, "type": "tripod", "created": NOW - 900, "confirmations": 2},
            {"id": 2, "lat": 41.3300, "lon": 69.2500, "type": "post", "created": NOW - 500, "confirmations": 1},
        ]
        out = tg.messages(reports)
        self.assertEqual([ids for _, ids in out], [[1, 2], [3]])
        self.assertEqual(out[0][0].count("📍 Ташкент"), 2)
        self.assertIn("📍 Самарканд · радар", out[1][0])

    def test_long_city_list_is_split(self):
        reports = [{"id": i, "lat": 41.31 + i * 0.001, "lon": 69.28, "type": "tripod",
                    "created": NOW - i, "confirmations": 1} for i in range(1, 21)]
        out = tg.messages(reports, per_message=15)
        self.assertEqual([len(ids) for _, ids in out], [15, 5])


class AddressTests(unittest.TestCase):
    def test_street_and_house_from_our_address_cell(self):
        roads = tempfile.mkdtemp()
        lat, lon = 41.3111, 69.2797
        ilat, ilon = round(lat * 1e5), round(lon * 1e5)
        cell = {"version": 1, "streets": [
            {"n": "Амира Темура", "h": ["12", "14"], "p": [ilat, ilon, 30, 40]},
            {"n": "Далёкая", "h": ["1"], "p": [ilat + 5000, ilon]}]}
        with open(os.path.join(roads, f"road2_{tg.address_key(lat, lon)}_a.json"), "w",
                  encoding="utf-8") as handle:
            json.dump(cell, handle, ensure_ascii=False)
        self.assertEqual(tg.nearest_address(roads, lat, lon), "Амира Темура, 12")
        self.assertEqual(tg.nearest_address(roads, lat + 0.0003, lon + 0.0004), "Амира Темура, 14")
        self.assertIsNone(tg.nearest_address(roads, lat + 0.01, lon), "километр — не адрес")
        self.assertIsNone(tg.nearest_address(roads, 39.65, 66.96), "клетки нет — молча None")
        self.assertIsNone(tg.nearest_address(None, lat, lon))


class RunTests(Stand):
    def test_nothing_private_reaches_the_channel(self):
        rid = self.add(41.311081, 69.279737, created=NOW - 600)
        self.confirm(rid)
        self.assertEqual(self.run_once(), 1)
        chat, text = self.sent[0]
        self.assertEqual(chat, CONFIG["chat_id"])
        for forbidden in (DEVICE, DEVICE[:8], IP, "198.51.100", "device", "ip=",
                          "41.311081", "69.279737", ":48", str(int(NOW - 600))):
            self.assertNotIn(forbidden, text, forbidden)
        self.assertRegex(text, r"· \d\d:[0-5][05]$|· \d\d:[0-5][05]\n")

    def test_second_run_sends_nothing(self):
        rid = self.add(41.3111, 69.2797)
        self.confirm(rid)
        self.assertEqual(self.run_once(), 1)
        self.assertEqual(self.run_once(), 0)
        self.assertEqual(len(self.sent), 1)
        journal = sqlite3.connect(self.journal)
        rows = journal.execute("SELECT report_id, message_id, chat_id FROM telegram_posted").fetchall()
        journal.close()
        self.assertEqual(rows, [(rid, 101, CONFIG["chat_id"])])

    def test_new_confirmation_later_is_sent_once_without_the_old(self):
        first = self.add(41.3111, 69.2797)
        self.confirm(first)
        self.run_once()
        second = self.add(39.6542, 66.9597, kind="radar")
        self.confirm(second)
        self.assertEqual(self.run_once(), 1)
        self.assertIn("Самарканд", self.sent[1][1])
        self.assertNotIn("Ташкент", self.sent[1][1])

    def test_failed_send_is_not_marked_and_is_retried(self):
        rid = self.add(41.3111, 69.2797)
        self.confirm(rid)

        def broken(token, chat_id, text):
            raise tg.urllib.error.URLError("connection refused")
        self.assertEqual(tg.run(self.reports, self.journal, CONFIG, now=NOW, sender=broken,
                                caller=self.caller), 0)
        self.assertEqual(self.run_once(), 1)

    def test_lost_answer_never_makes_a_second_copy(self):
        """Запрос ушёл, ответа нет (или прогон упал до записи): повтор не шлёт."""
        rid = self.add(41.3111, 69.2797)
        self.confirm(rid)

        def silent(token, chat_id, text):
            raise TimeoutError("read timed out")
        self.assertEqual(tg.run(self.reports, self.journal, CONFIG, now=NOW, sender=silent,
                                caller=self.caller), 0)
        self.assertEqual(self.run_once(), 0)
        self.assertEqual(self.sent, [])

    def test_intent_is_written_before_the_send(self):
        rid = self.add(41.3111, 69.2797)
        self.confirm(rid)
        seen = []

        def crashing(token, chat_id, text):
            journal = sqlite3.connect(self.journal)
            seen.extend(journal.execute("SELECT report_id, message_id FROM telegram_posted").fetchall())
            journal.close()
            raise KeyboardInterrupt
        with self.assertRaises(KeyboardInterrupt):
            tg.run(self.reports, self.journal, CONFIG, now=NOW, sender=crashing, caller=self.caller)
        self.assertEqual(seen, [(rid, None)])
        self.assertEqual(self.run_once(), 0, "после падения посреди отправки копии нет")

    def test_dry_run_prints_and_marks_nothing(self):
        rid = self.add(41.3111, 69.2797)
        self.confirm(rid)
        out = io.StringIO()
        self.assertEqual(self.run_once(dry_run=True, out=out), 0)
        self.assertIn("📍 Ташкент · тренога", out.getvalue())
        self.assertEqual(self.sent, [])
        self.assertEqual(self.run_once(), 1, "после сухого прогона настоящий всё ещё шлёт")

    def test_unconfirmed_report_waits_for_its_confirmation(self):
        rid = self.add(41.3111, 69.2797)
        self.assertEqual(self.run_once(), 0)
        self.vote(rid)
        self.assertEqual(self.run_once(), 0, "одного подтверждения каналу мало")
        self.vote(rid, device="third-device", ip="198.51.100.6")
        self.assertEqual(self.run_once(), 1)

    def test_bot_report_confirmed_only_by_bots_stays_out_of_the_channel(self):
        rid = self.add(41.3111, 69.2797, device="tg-author", ip="tg-1111111111111111")
        self.vote(rid, device="tg-a", ip="tg-aaaaaaaaaaaaaaaa")
        self.vote(rid, device="tg-b", ip="tg-bbbbbbbbbbbbbbbb")
        self.assertEqual(self.run_once(), 0, "одни боты — не в канал")
        conn = sqlite3.connect(self.reports)
        rows = tg.select_confirmed(conn, now=NOW)
        conn.close()
        self.assertEqual(rows[0]["confirmations"], 2, "/city бота — как было")
        self.vote(rid, device="phone", ip="198.51.100.7")
        self.assertEqual(self.run_once(), 1, "с голосом приложения — в канал")

    def test_bot_vote_is_no_witness_for_an_app_report(self):
        rid = self.add(41.3111, 69.2797)
        self.vote(rid)
        self.vote(rid, device="tg-dev", ip="tg-0123456789abcdef")
        self.assertEqual(self.run_once(), 0)
        conn = sqlite3.connect(self.reports)
        rows = tg.select_confirmed(conn, now=NOW)
        conn.close()
        self.assertEqual(rows[0]["confirmations"], 1, "/city бота — по одному, бот в счёт не идёт")


class GoneTests(Stand):
    """Отметка погасла — пост правится («уже нет»), погасли все — удаляется;
    каждое действие один раз (telegram.db)."""

    def post_two(self):
        first = self.add(41.3111, 69.2797, created=NOW - 900)
        second = self.add(41.3200, 69.2500, kind="post", created=NOW - 600)
        self.confirm(first)
        self.confirm(second)
        self.assertEqual(self.run_once(), 1)
        self.assertEqual(self.calls, [])
        return first, second

    def set_report(self, rid, **fields):
        conn = sqlite3.connect(self.reports)
        for key, value in fields.items():
            conn.execute(f"UPDATE reports SET {key} = ? WHERE id = ?", (value, rid))
        conn.commit()
        conn.close()

    def test_hidden_report_turns_into_gone_line_once(self):
        first, _ = self.post_two()
        self.set_report(first, active=0, closed="gone")
        self.run_once(now=NOW + 60)
        self.assertEqual([m for m, _ in self.calls], ["editMessageText"])
        payload = self.calls[0][1]
        self.assertEqual((payload["chat_id"], payload["message_id"]), (CONFIG["chat_id"], 101))
        lines = payload["text"].split("\n\n")
        self.assertTrue(lines[0].startswith(tg.GONE_MARK + "Ташкент · тренога"), lines[0])
        self.assertNotIn("openstreetmap", lines[0])
        self.assertTrue(lines[1].startswith("📍 Ташкент · пост ДПС"))
        self.run_once(now=NOW + 120)
        self.assertEqual(len(self.calls), 1, "второй прогон правит то же ещё раз")

    def test_all_gone_deletes_the_post(self):
        first, second = self.post_two()
        self.set_report(first, active=0, closed="quorum")
        self.set_report(second, expires=NOW + 30)
        self.run_once(now=NOW + 60)
        self.assertEqual(self.calls, [("deleteMessage", {"chat_id": CONFIG["chat_id"], "message_id": 101})])
        self.run_once(now=NOW + 120)
        self.assertEqual(len(self.calls), 1)

    def test_undeletable_post_is_edited_instead(self):
        first, second = self.post_two()
        self.set_report(first, active=0)
        self.set_report(second, active=0)
        calls = []

        def caller(token, method, payload):
            calls.append(method)
            if method == "deleteMessage":
                raise tg.TelegramError("Bad Request: message can't be deleted")
            return True
        self.run_once(now=NOW + 60, caller=caller)
        self.assertEqual(calls, ["deleteMessage", "editMessageText"])
        self.run_once(now=NOW + 120, caller=caller)
        self.assertEqual(len(calls), 2)

    def test_network_failure_is_retried(self):
        first, _ = self.post_two()
        self.set_report(first, active=0)
        self.call_error = OSError("timeout")
        self.run_once(now=NOW + 60)
        self.call_error = None
        self.run_once(now=NOW + 120)
        self.assertEqual([m for m, _ in self.calls], ["editMessageText", "editMessageText"])
        self.run_once(now=NOW + 180)
        self.assertEqual(len(self.calls), 2)

    def test_not_modified_counts_as_done(self):
        first, _ = self.post_two()
        self.set_report(first, active=0)
        self.call_error = tg.TelegramError("Bad Request: message is not modified")
        self.run_once(now=NOW + 60)
        self.call_error = None
        self.run_once(now=NOW + 120)
        self.assertEqual(len(self.calls), 1)

    def test_post_already_gone_counts_as_done(self):
        first, second = self.post_two()
        self.set_report(first, active=0)
        self.call_error = tg.TelegramError("Bad Request: message to edit not found")
        self.run_once(now=NOW + 60)
        self.call_error = None
        self.run_once(now=NOW + 120)
        self.assertEqual(len(self.calls), 1)

    def test_chat_not_found_is_a_failure_and_is_retried(self):
        first, _ = self.post_two()
        self.set_report(first, active=0)
        self.call_error = tg.TelegramError("Bad Request: chat not found")
        self.run_once(now=NOW + 60)
        self.call_error = None
        self.run_once(now=NOW + 120)
        self.assertEqual(len(self.calls), 2, "«chat not found» — не «сообщения уже нет»")

    def test_delete_of_a_missing_post_counts_as_done(self):
        first, second = self.post_two()
        self.set_report(first, active=0)
        self.set_report(second, active=0)
        self.call_error = tg.TelegramError("Bad Request: message to delete not found")
        self.run_once(now=NOW + 60)
        self.assertEqual([m for m, _ in self.calls], ["deleteMessage"])
        self.call_error = None
        self.run_once(now=NOW + 120)
        self.assertEqual(len(self.calls), 1)

    def test_merged_line_is_dropped_not_called_gone(self):
        first, _ = self.post_two()
        self.set_report(first, active=0, closed="merged")
        self.run_once(now=NOW + 60)
        text = self.calls[0][1]["text"]
        self.assertNotIn(tg.GONE_MARK, text)
        self.assertEqual(text.count("📍"), 1)

    def test_post_of_merged_reports_only_is_left_alone(self):
        rid = self.add(41.3111, 69.2797)
        self.confirm(rid)
        self.assertEqual(self.run_once(), 1)
        self.set_report(rid, active=0, closed="merged")
        self.run_once(now=NOW + 60)
        self.assertEqual(self.calls, [], "влитая отметка — засада жива, пост не удаляем")
        self.run_once(now=NOW + 120)
        self.assertEqual(self.calls, [])

    def test_old_posts_and_old_rows_are_left_alone(self):
        first, _ = self.post_two()
        journal = sqlite3.connect(self.journal)
        journal.execute("INSERT INTO telegram_posted(report_id, posted_at, chat_id, message_id) "
                        "VALUES(9999, ?, ?, 55)", (NOW, CONFIG["chat_id"]))
        journal.commit()
        journal.close()
        self.set_report(first, active=0)
        self.run_once(now=NOW + (tg.TRACK_HOURS + 1) * 3600)
        self.assertEqual(self.calls, [], "суточный пост и строки без текста не трогаем")

    def test_column_added_by_a_neighbour_run_is_not_an_error(self):
        journal = sqlite3.connect(self.journal)
        tg.ensure_posted_table(journal)
        real = journal.execute

        class Racing:
            """PRAGMA видит старую таблицу, а колонки уже добавил соседний прогон."""
            def execute(self, sql, *args):
                if sql.startswith("PRAGMA"):
                    return iter([(0, "report_id"), (1, "posted_at"), (2, "chat_id"), (3, "message_id")])
                return real(sql, *args)

            def commit(self):
                journal.commit()
        tg.ensure_posted_table(Racing())
        journal.close()

    def test_cron_line_is_locked(self):
        with open(os.path.join(os.path.dirname(os.path.abspath(tg.__file__)), "crontab.txt"),
                  encoding="utf-8") as handle:
            line = next(l for l in handle if "telegram_publish.py" in l and "*/5" in l)
        self.assertIn("flock -n", line, "два прогона разом — двойная отправка и гонка миграции")

    def test_journal_from_an_old_version_is_migrated(self):
        journal = sqlite3.connect(self.journal)
        journal.execute("CREATE TABLE telegram_posted(report_id INTEGER PRIMARY KEY, posted_at REAL NOT NULL, "
                        "chat_id TEXT NOT NULL, message_id INTEGER)")
        journal.commit()
        journal.close()
        self.post_two()
        journal = sqlite3.connect(self.journal)
        lines = journal.execute("SELECT line FROM telegram_posted ORDER BY pos").fetchall()
        journal.close()
        self.assertTrue(all(line and line.startswith("📍") for (line,) in lines))


class ConfigTests(unittest.TestCase):
    def test_missing_or_incomplete_config_is_none(self):
        self.assertIsNone(tg.read_config("/nonexistent/telegram.conf"))
        path = os.path.join(tempfile.mkdtemp(), "telegram.conf")
        with open(path, "w") as handle:
            handle.write("# канал\ntoken=123:abc\n")
        self.assertIsNone(tg.read_config(path))
        with open(path, "a") as handle:
            handle.write("chat_id = @radarmap_uz\n")
        self.assertEqual(tg.read_config(path), {"token": "123:abc", "chat_id": "@radarmap_uz"})

    def test_main_without_config_exits_zero_with_a_message(self):
        import sys
        saved = sys.argv
        sys.argv = ["telegram_publish.py", "--config", "/nonexistent/telegram.conf"]
        out = io.StringIO()
        saved_out, sys.stdout = sys.stdout, out
        try:
            code = tg.main()
        finally:
            sys.stdout = saved_out
            sys.argv = saved
        self.assertEqual(code, 0)
        self.assertIn("не настроен", out.getvalue())


if __name__ == "__main__":
    unittest.main()
