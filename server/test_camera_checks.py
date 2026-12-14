#!/usr/bin/env python3
"""Тесты camera_checks.py: допустимые значения, правила подсказок, регрессия на
решениях модераторов и её порог. Запуск: python3 -m unittest test_camera_checks."""
import json
import os
import shutil
import sqlite3
import tempfile
import unittest

import camera_checks as cc
import map_edits

LIGHT_FACTS = {"type": "c", "light": True, "stop_line": True, "junction": True, "cls": 3, "lanes": 3}
RADAR_FACTS = {"type": "r", "limit": 60, "cls": 3, "lanes": 3}
BUS_FACTS = {"type": "c", "bus_lane": True, "cls": 3, "lanes": 3}


def memory():
    conn = sqlite3.connect(":memory:")
    conn.row_factory = sqlite3.Row
    cc.ensure_table(conn)
    cc._cache.clear()
    return conn


class ValueTests(unittest.TestCase):
    def test_checks(self):
        self.assertIsNone(cc.clean_checks(None))
        self.assertEqual(cc.clean_checks([]), [])
        self.assertEqual(cc.clean_checks(["belt", "speed", "belt"]), ["speed", "belt"])
        with self.assertRaises(ValueError):
            cc.clean_checks(["x"])
        with self.assertRaises(ValueError):
            cc.clean_checks("speed")

    def test_covers(self):
        self.assertEqual(cc.clean_covers("both"), "both")
        self.assertIsNone(cc.clean_covers(None))
        with self.assertRaises(ValueError):
            cc.clean_covers("left")

    def test_zone(self):
        zone = [[41.3200, 69.2400], [41.3202, 69.2400]]
        self.assertEqual(cc.clean_zone(zone, ["stop"], (41.32, 69.24)), zone)
        self.assertIsNone(cc.clean_zone([], ["stop"]))
        with self.assertRaises(ValueError):
            cc.clean_zone(zone, ["speed"])
        with self.assertRaises(ValueError):
            cc.clean_zone(zone, None)
        with self.assertRaises(ValueError):
            cc.clean_zone(zone, ["stop"], (41.40, 69.24))

    def test_hours(self):
        self.assertEqual(cc.clean_hours({"from": "07:00", "to": "20:00"}, ["bus"]),
                         {"from": "07:00", "to": "20:00", "days": [1, 2, 3, 4, 5, 6, 7]})
        self.assertEqual(cc.clean_hours({}, ["bus"]), {})
        self.assertIsNone(cc.clean_hours(None, ["bus"]))
        with self.assertRaises(ValueError):
            cc.clean_hours({"from": "07:00", "to": "20:00"}, ["speed"])

    def test_words(self):
        self.assertEqual(cc.describe(["red"], "both"), "камера на светофоре, обе стороны")
        self.assertEqual(cc.describe(None, "own", "Стационар радар"), "стационар радар, одна сторона")
        self.assertEqual(cc.hours_words({"from": "07:00", "to": "20:00", "days": [1, 2, 3, 4, 5]}),
                         "07:00–20:00 по будням")
        self.assertEqual(cc.hours_words({"from": "22:00", "to": "06:00", "days": [6, 7]}), "22:00–06:00 сб, вс")


class RuleTests(unittest.TestCase):
    def test_a_traffic_light_camera_is_probably_red(self):
        probs = cc.predict_rules(cc.feature_vector(LIGHT_FACTS))
        self.assertGreater(probs["red"], 0.6)
        self.assertGreater(probs["red"], probs["bus"])

    def test_a_radar_with_a_limit_is_speed_and_not_red(self):
        probs = cc.predict_rules(cc.feature_vector(RADAR_FACTS))
        self.assertGreater(probs["speed"], 0.8)
        self.assertLess(probs["red"], 0.1)

    def test_a_bus_lane_makes_bus_likely(self):
        probs = cc.predict_rules(cc.feature_vector(BUS_FACTS))
        self.assertGreater(probs["bus"], 0.6)

    def test_unknown_is_not_counted_as_a_proof(self):
        known = cc.feature_vector({"type": "c", "bus_lane": False})
        unknown = cc.feature_vector({"type": "c", "bus_lane": None})
        self.assertEqual(known, unknown)

    def test_rules_are_deterministic(self):
        vec = cc.feature_vector(LIGHT_FACTS)
        self.assertEqual(cc.predict_rules(vec), cc.predict_rules(dict(vec)))

    def test_chips_are_capped_sorted_and_above_the_floor(self):
        answer = cc.suggest(memory(), LIGHT_FACTS)
        probs = [chip["p"] for chip in answer["chips"]]
        self.assertLessEqual(len(probs), cc.CHIP_MAX)
        self.assertEqual(probs, sorted(probs, reverse=True))
        self.assertTrue(all(p >= cc.CHIP_MIN_P for p in probs))
        self.assertEqual(answer["chips"][0]["check"], "red")
        self.assertEqual(answer["source"], "rules")


def decisions_for(conn, count, label):
    """count решений: окружения чередуются, принятое задаёт label(facts)."""
    sets = [LIGHT_FACTS, RADAR_FACTS, BUS_FACTS, {"type": "c", "cls": 6}, {"type": "i", "limit": 60, "cls": 2}]
    for i in range(count):
        facts = sets[i % len(sets)]
        vec = cc.feature_vector(facts)
        cc.record_decision(conn, f"cam:{i}", vec, cc.predict_rules(vec), label(facts), author="t", now=i)
    conn.commit()


class RegressionTests(unittest.TestCase):
    def test_not_enabled_below_the_threshold(self):
        conn = memory()
        decisions_for(conn, cc.MIN_DECISIONS - 1, lambda f: ["red"])
        status = cc.model_status(conn)
        self.assertFalse(status["enabled"])
        self.assertEqual(status["decisions"], cc.MIN_DECISIONS - 1)
        self.assertEqual(cc.suggest(conn, LIGHT_FACTS)["source"], "rules")

    def test_enabled_when_it_beats_the_rules_on_the_holdout(self):
        # Модераторы стабильно отмечают не то, что думают правила: учёба должна выиграть.
        conn = memory()
        decisions_for(conn, 260, lambda f: ["belt"] if f["type"] == "c" else ["oncoming"])
        status = cc.model_status(conn)
        self.assertTrue(status["enabled"], status)
        self.assertLess(status["modelLoss"], status["rulesLoss"])
        answer = cc.suggest(conn, {"type": "c", "cls": 6})
        self.assertEqual(answer["source"], "model")
        self.assertEqual(answer["chips"][0]["check"], "belt")

    def test_not_enabled_when_it_is_not_better_than_the_rules(self):
        conn = memory()
        decisions_for(conn, 220, lambda f: ["red"] if f.get("light") else ["speed"])
        real = cc.train_logistic
        # Модель, сломанная нарочно: на отложенной части она хуже правил.
        cc.train_logistic = lambda samples: {c: {"bias": 6.0} for c in cc.CHECKS}
        try:
            cc._cache.clear()
            status = cc.model_status(conn)
            source = cc.suggest(conn, LIGHT_FACTS)["source"]
        finally:
            cc.train_logistic = real
            cc._cache.clear()
        self.assertFalse(status["enabled"])
        self.assertIn("правила", status["reason"])
        self.assertEqual(source, "rules")

    def test_training_is_deterministic(self):
        conn = memory()
        decisions_for(conn, 220, lambda f: ["red"] if f.get("light") else ["speed"])
        samples = [(vec, acc) for ref, vec, acc in cc.decisions(conn)]
        self.assertEqual(cc.train_logistic(samples), cc.train_logistic(list(samples)))

    def test_holdout_split_is_stable_and_about_a_quarter(self):
        refs = [f"cam:{i}" for i in range(1000)]
        marked = [cc.is_holdout(r) for r in refs]
        self.assertEqual(marked, [cc.is_holdout(r) for r in refs])
        self.assertTrue(200 < sum(marked) < 300, sum(marked))

    def test_one_row_per_camera_and_empty_answers_are_not_recorded(self):
        conn = memory()
        vec = cc.feature_vector(LIGHT_FACTS)
        self.assertFalse(cc.record_decision(conn, "cam:1", vec, {}, []))
        cc.record_decision(conn, "cam:1", vec, {"red": 0.7}, ["red"])
        cc.record_decision(conn, "cam:1", vec, {"red": 0.7}, ["red", "speed"])
        rows = conn.execute("SELECT accepted FROM camera_check_decisions").fetchall()
        self.assertEqual([json.loads(r[0]) for r in rows], [["red", "speed"]])

    def test_a_decision_row_holds_numbers_not_places(self):
        conn = memory()
        vec = cc.feature_vector(LIGHT_FACTS)
        cc.record_decision(conn, "cam:1", vec, {"red": 0.7}, ["red"], author="владелец")
        columns = {r[1] for r in conn.execute("PRAGMA table_info(camera_check_decisions)")}
        self.assertFalse(columns & {"lat", "lon", "device", "ip", "point"})


class EnvironmentTests(unittest.TestCase):
    """facts_at на синтетических тайлах и правках раскладки."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)
        row = int((41.30 + 90) / map_edits.TILE_DEGREES_V2)
        column = int((69.25 + 180) / map_edits.TILE_DEGREES_V2)
        piece = [3, 0, [round(41.3000 * 1e5), round(69.2500 * 1e5), 200, 0], "Навои"]
        with open(os.path.join(self.dir, f"road2_{row}_{column}_s.json"), "w", encoding="utf-8") as handle:
            json.dump({"version": 2, "roads": [piece]}, handle)
        map_edits._TILE_CACHE.clear()
        map_edits._NAMES_CACHE.clear()
        self.conn = memory()
        map_edits.ensure_tables(self.conn)

    def test_road_class_and_lanes_come_from_tiles(self):
        facts, lane = cc.facts_at(self.conn, self.dir, 41.3010, 69.2500, "c", 60)
        self.assertEqual(facts["cls"], 3)
        self.assertTrue(facts["lanes"] >= 2)
        self.assertEqual(facts["limit"], 60)
        self.assertTrue(lane["known"])
        self.assertFalse(lane["found"])
        self.assertIsNone(facts["bus_stop"])     # остановок в данных нет — неизвестно, не «нет»

    def test_no_tiles_means_unknown_not_absent(self):
        facts, lane = cc.facts_at(self.conn, os.path.join(self.dir, "nope"), 41.3, 69.25, "c")
        self.assertIsNone(facts["cls"])
        self.assertFalse(lane["known"])
        self.assertIsNone(facts["bus_lane"])

    def test_bus_lane_is_found_in_a_layout_edit(self):
        line = [[69.2500, 41.3000], [69.2500, 41.3020]]
        map_edits.create(self.conn, "lane_layout", line, line,
                         props={"fwd": [{"turns": "", "bus": True}], "bwd": []})
        facts, lane = cc.facts_at(self.conn, self.dir, 41.3010, 69.2500, "c")
        self.assertTrue(lane["found"])
        self.assertTrue(facts["bus_lane"])
        self.assertIn("правка", lane["source"])

    def test_bus_stops_from_a_file(self):
        stops = [(69.2500, 41.30101)]       # ~1 м от камеры
        facts, _ = cc.facts_at(self.conn, self.dir, 41.3010, 69.2500, "c", bus_stops=stops)
        self.assertTrue(facts["bus_stop"])
        far, _ = cc.facts_at(self.conn, self.dir, 41.3010, 69.2500, "c", bus_stops=[(69.26, 41.31)])
        self.assertFalse(far["bus_stop"])


if __name__ == "__main__":
    unittest.main()
