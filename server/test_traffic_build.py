#!/usr/bin/env python3
"""Тесты сборщика пробок. Запуск: python3 server/test_traffic_build.py

Ответ OSRM — настоящий, снятый с прод-сервера на условном следе по Амира
Темура (fixtures/osrm_match_amir_temur.json): в середине следа «пробка» —
три шага по 40 с вместо 8.
"""
import calendar
import gzip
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

import traffic_build as tb
import traffic_config as tc

HERE = os.path.dirname(os.path.abspath(__file__))
FIXTURE = json.load(open(os.path.join(HERE, "fixtures", "osrm_match_amir_temur.json"), encoding="utf-8"))


def meters(a, b):
    lat = math.radians((a[0] + b[0]) / 2)
    return math.hypot((a[0] - b[0]) * 111_320, (a[1] - b[1]) * 111_320 * math.cos(lat))


class EdgesFromMatchTest(unittest.TestCase):
    def setUp(self):
        self.points = FIXTURE["points"]
        self.samples, self.nodes, self.models = tb.edges_from_match(FIXTURE["response"], self.points)

    def test_samples_are_osm_edges_with_sane_speeds(self):
        self.assertGreater(len(self.samples), 10)
        for u, v, kmh, weight, passed, secs in self.samples:
            self.assertIsInstance(u, int)
            self.assertIsInstance(v, int)
            self.assertNotEqual(u, v)
            self.assertTrue(0 <= kmh <= tb.MAX_KMH)
            self.assertGreater(weight, 0)
            self.assertIsInstance(passed, bool)

    def test_jam_part_of_the_trace_is_slower(self):
        speeds = sorted({round(kmh) for _, _, kmh, *_ in self.samples})
        self.assertLess(speeds[0], 15, "шаги по 40 с — это ползком")
        self.assertGreater(speeds[-1], 30, "шаги по 8 с — это ход")

    def test_node_coordinates_lie_on_the_trace(self):
        """Выравнивание геометрии: узел обязан быть рядом со следом, иначе
        участки дороги на карте окажутся не там."""
        self.assertGreater(len(self.nodes), 5)
        for lat, lon in self.nodes.values():
            nearest = min(meters((lat, lon), (p[0], p[1])) for p in self.points)
            self.assertLess(nearest, 120)

    def test_graph_speed_is_known_for_edges(self):
        self.assertTrue(self.models)
        for kmh in self.models.values():
            self.assertTrue(5 < kmh < 130)

    def test_piece_ends_are_touched_not_passed(self):
        """Первое и последнее рёбра совпадения кусок задел, а не прошёл; в
        свидетели идут только отрезки не ближе PIECE_END_GUARD к концам."""
        self.assertEqual(self.samples[0][:2], (1164782806, 1564859142))
        self.assertFalse(self.samples[0][4])
        self.assertEqual(self.samples[-1][:2], (4467322436, 13438299814))
        self.assertFalse(self.samples[-1][4])
        total = sum(s[3] for s in self.samples)
        along, passed = 0.0, 0
        for _, _, _, weight, through, _ in self.samples:
            start, along = along, along + weight
            self.assertEqual(through, start >= tb.PIECE_END_GUARD and along <= total - tb.PIECE_END_GUARD)
            passed += through
        self.assertGreater(passed, 10)

    def test_low_confidence_and_errors_give_nothing(self):
        self.assertEqual(tb.edges_from_match({"code": "NoMatch"}, self.points), ([], {}, {}))
        weak = json.loads(json.dumps(FIXTURE["response"]))
        weak["matchings"][0]["confidence"] = 0.01
        self.assertEqual(tb.edges_from_match(weak, self.points)[0], [])


def split_fixture(at):
    """Две соседние части следа фикстуры — как два куска одной машины:
    первый кончается на точке `at`, второй с неё начинается (тот же ответ
    OSRM, разрезанный по участкам)."""
    matching = FIXTURE["response"]["matchings"][0]
    legs = matching["legs"]
    coords = matching["geometry"]["coordinates"]
    cut = sum(len(leg["annotation"]["distance"]) for leg in legs[:at])

    def part(lo, hi, geometry):
        points = FIXTURE["points"][lo:hi + 1]
        t0 = points[0][2]
        points = [[lat, lon, t - t0, kmh] for lat, lon, t, kmh in points]
        response = {"code": "Ok",
                    "tracepoints": [{"waypoint_index": i, "matchings_index": 0} for i in range(hi - lo + 1)],
                    "matchings": [{"confidence": matching["confidence"],
                                   "geometry": {"coordinates": geometry}, "legs": legs[lo:hi]}]}
        return points, response

    return part(0, at, coords[:cut + 1]), part(at, len(legs), coords[cut:])


def chain_edges(data):
    """Разбор now2.json так же, как в TrafficSnapshot.decode на телефоне."""
    out = []
    for row in data["chains"]:
        lat, lon = row[0], row[1]
        for i in range(2, len(row), 5):
            end_lat, end_lon = lat + row[i], lon + row[i + 1]
            out.append([lat / 1e5, lon / 1e5, end_lat / 1e5, end_lon / 1e5, row[i + 2], row[i + 3], row[i + 4]])
            lat, lon = end_lat, end_lon
    return out


class ChainPayloadTest(unittest.TestCase):
    A, B, C, D = (41.3, 69.28), (41.301, 69.28), (41.302, 69.281), (41.303, 69.28)

    def edge(self, start, end, level=2, kmh=30, model=60):
        return start + end + (level, kmh, model)

    def rows(self, edges):
        return tb.chain_payload(edges, 1_760_000_000)["chains"]

    def test_connected_edges_become_one_chain_with_deltas(self):
        rows = self.rows([self.edge(self.B, self.C, 3, 9), self.edge(self.A, self.B, 1, 50)])
        self.assertEqual(rows, [[4130000, 6928000, 100, 0, 1, 50, 60, 100, 100, 3, 9, 60]])

    def test_every_edge_survives_a_fork(self):
        edges = [self.edge(self.A, self.B), self.edge(self.B, self.C), self.edge(self.B, self.D)]
        decoded = chain_edges({"chains": self.rows(edges)})
        self.assertEqual(len(decoded), 3)
        self.assertEqual({tuple(e[:4]) for e in decoded}, {e[:4] for e in edges})

    def test_ring_is_not_lost(self):
        ring = [self.edge(self.A, self.B), self.edge(self.B, self.C), self.edge(self.C, self.A)]
        self.assertEqual(len(chain_edges({"chains": self.rows(ring)})), 3)

    def test_both_directions_stay_separate_edges(self):
        rows = [self.edge(self.A, self.B, 3, 9), self.edge(self.B, self.A, 1, 50)]
        decoded = chain_edges({"chains": self.rows(rows)})
        self.assertEqual(sorted((e[4], e[5]) for e in decoded), [(1, 50), (3, 9)])

    def test_order_of_input_does_not_change_the_file(self):
        edges = [self.edge(self.A, self.B), self.edge(self.B, self.C), self.edge(self.B, self.D)]
        self.assertEqual(self.rows(edges), self.rows(list(reversed(edges))))

    def test_empty_set_is_a_valid_file(self):
        self.assertEqual(tb.chain_payload([], 5), {"v": 2, "generated": 5, "chains": []})


class CapacityPlanTest(unittest.TestCase):
    def test_current_tariff_keeps_the_values_proven_on_prod(self):
        self.assertEqual(tc.capacity_plan(2, 1963), {"match_workers": 2, "saturate_from": 300,
                                                     "customize_cpus": 1, "customize_memory_mb": 900})

    def test_bigger_tariff_uses_the_new_cores_and_memory(self):
        self.assertEqual(tc.capacity_plan(4, 8192), {"match_workers": 3, "saturate_from": 450,
                                                     "customize_cpus": 2, "customize_memory_mb": 2048})

    def test_one_core_still_works(self):
        plan = tc.capacity_plan(1, 1024)
        self.assertEqual((plan["match_workers"], plan["customize_cpus"], plan["customize_memory_mb"]), (2, 1, 900))

    def test_environment_overrides_the_plan_only_with_a_valid_number(self):
        env = {"RADARMAP_MATCH_WORKERS": "9", "RADARMAP_SATURATE_FROM": "abc", "RADARMAP_CUSTOMIZE_CPUS": "0"}
        plan = tc.capacity(environ=env, cores=2, mem_mb=1963)
        self.assertEqual((plan["match_workers"], plan["saturate_from"], plan["customize_cpus"]), (9, 300, 1))


class PipelineTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.NamedTemporaryFile(suffix=".db", delete=False)
        self.conn = sqlite3.connect(self.tmp.name)
        tb.schema(self.conn)
        self.now = 1_760_000_000.0

    def tearDown(self):
        self.conn.close()
        os.unlink(self.tmp.name)

    def add_piece(self, received=None):
        self.conn.execute("INSERT INTO traffic_pieces(received, points, src, gen) VALUES(?, ?, hex(randomblob(4)), 1)",
                          (received or self.now, json.dumps(FIXTURE["points"])))
        self.conn.commit()

    def test_matched_piece_is_deleted_at_once(self):
        self.add_piece()
        done, segments = tb.process(self.conn, self.now, matcher=lambda pts: FIXTURE["response"])
        self.assertEqual(done, 1)
        self.assertGreater(segments, 0)
        left = self.conn.execute("SELECT COUNT(*) FROM traffic_pieces").fetchone()[0]
        self.assertEqual(left, 0, "сырой след не хранится после сопоставления")

    def test_match_keeps_the_database_open_for_writers(self):
        for _ in range(4):
            self.add_piece()
        other = sqlite3.connect(self.tmp.name, timeout=0, check_same_thread=False)
        other.execute("CREATE TABLE probe(x)")
        other.commit()
        lock = threading.Lock()

        def matcher(points):
            with lock:
                other.execute("INSERT INTO probe VALUES(1)")
                other.commit()
            return FIXTURE["response"]

        done, _ = tb.process(self.conn, self.now, matcher=matcher)
        other.close()
        self.assertEqual(done, 4, "приём кусков не ждёт конца прогона")

    def counting_matcher(self, calls):
        def matcher(points):
            calls.append(points)
            return {"code": "Ok", "matchings": [], "tracepoints": []}
        return matcher

    def pending_count(self):
        return self.conn.execute("SELECT COUNT(*) FROM traffic_pieces").fetchone()[0]

    def test_full_cell_skips_osrm_and_drops_the_piece(self):
        for _ in range(5):
            self.add_piece()
        calls = []
        done, _ = tb.process(self.conn, self.now, matcher=self.counting_matcher(calls), saturate_from=1)
        self.assertEqual((done, len(calls)), (tb.CELL_LIMIT, tb.CELL_LIMIT))
        self.assertEqual(self.pending_count(), 0, "лишний кусок не копится в очереди")

    def test_short_queue_keeps_every_piece(self):
        for _ in range(5):
            self.add_piece()
        calls = []
        done, _ = tb.process(self.conn, self.now, matcher=self.counting_matcher(calls))
        self.assertEqual((done, len(calls)), (5, 5), "без очереди каждый кусок идёт в OSRM")

    def test_osrm_failure_does_not_spend_the_cell(self):
        for _ in range(3):
            self.add_piece()

        def down(points):
            raise OSError("connection refused")

        with mock.patch.object(tb, "MATCH_WORKERS", 2):
            tb.process(self.conn, self.now, matcher=down, saturate_from=1)
        self.assertEqual(self.pending_count(), 3)
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM traffic_cell_load").fetchone()[0], 0)

    def test_opposite_direction_has_its_own_limit(self):
        for _ in range(5):
            self.add_piece()
        back = [[lat, lon, i, kmh] for i, (lat, lon, _, kmh) in enumerate(reversed(FIXTURE["points"]))]
        self.conn.execute("INSERT INTO traffic_pieces(received, points, src, gen) VALUES(?, ?, hex(randomblob(4)), 1)", (self.now, json.dumps(back)))
        self.conn.commit()
        for _ in range(3):
            self.add_piece()
        calls = []
        tb.process(self.conn, self.now, matcher=self.counting_matcher(calls), saturate_from=1)
        self.assertIn(back, calls, "встречное направление не гасится чужим потоком")

    def test_cell_is_counted_per_time_bucket(self):
        for _ in range(3):
            self.add_piece(received=self.now - tb.CELL_BUCKET)
        for _ in range(3):
            self.add_piece()
        calls = []
        tb.process(self.conn, self.now, matcher=self.counting_matcher(calls), saturate_from=1)
        self.assertGreater(len(calls), tb.CELL_LIMIT, "новое окно открывает ячейку заново")

    def test_cell_counters_are_pruned(self):
        self.add_piece()
        tb.process(self.conn, self.now, matcher=self.counting_matcher([]), saturate_from=1)
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM traffic_cell_load").fetchone()[0], 1)
        tb.prune(self.conn, self.now + tb.PIECE_TTL + 2 * tb.CELL_BUCKET)
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM traffic_cell_load").fetchone()[0], 0)

    def test_batch_cannot_overfill_a_cell(self):
        for _ in range(5):
            self.add_piece()
        calls = []
        with mock.patch.object(tb, "MATCH_WORKERS", 4):
            done, _ = tb.process(self.conn, self.now, matcher=self.counting_matcher(calls), saturate_from=1)
        self.assertEqual((done, len(calls)), (tb.CELL_LIMIT, tb.CELL_LIMIT), "на большом сервере лимит тот же")

    def test_budget_leaves_the_oldest_pieces_waiting(self):
        for _ in range(5):
            self.add_piece()
        ticks = iter([0, 0, tb.RUN_BUDGET + 1])
        with mock.patch.object(tb, "MATCH_WORKERS", 2):
            done, _ = tb.process(self.conn, self.now, matcher=lambda pts: FIXTURE["response"],
                                 clock=lambda: next(ticks))
        self.assertEqual(done, 2)
        left = [r[0] for r in self.conn.execute("SELECT id FROM traffic_pieces ORDER BY id")]
        self.assertEqual(left, [1, 2, 3], "при очереди важнее свежие куски")
        meta = dict(self.conn.execute("SELECT key, value FROM traffic_meta WHERE key LIKE 'last_%'"))
        self.assertEqual(meta, {"last_left": 3, "last_skipped": 0}, "монитор видит хвост очереди")

    def test_unmatched_piece_waits_but_not_forever(self):
        self.add_piece()

        def down(points):
            raise OSError("connection refused")

        tb.process(self.conn, self.now, matcher=down)
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM traffic_pieces").fetchone()[0], 1)
        tb.prune(self.conn, self.now + tb.PIECE_TTL + 1)
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM traffic_pieces").fetchone()[0], 0)

    def test_one_piece_is_not_enough_to_publish(self):
        self.add_piece()
        tb.process(self.conn, self.now, matcher=lambda pts: FIXTURE["response"])
        self.assertEqual(tb.aggregate(self.conn, self.now), [],
                         "один водитель у обочины пробку не рисует")

    def test_two_pieces_publish_edges_with_levels(self):
        for _ in range(2):
            self.add_piece()
        tb.process(self.conn, self.now, matcher=lambda pts: FIXTURE["response"])
        edges = tb.aggregate(self.conn, self.now)
        self.assertTrue(edges)
        self.assertEqual({e[4] for e in edges} - {1, 2, 3}, set())
        self.assertIn(3, {e[4] for e in edges}, "ползком на проспекте — пробка")

    def test_neighbour_pieces_of_one_car_vouch_for_nothing(self):
        """Соседние куски одной машины стыкуются на одном ребре: по касанию
        это были бы «два куска» — пробка в now.json и «не один человек» для
        «обычно» от одного водителя."""
        (pa, ra), (pb, rb) = split_fixture(5)
        edges_a = {s[:2] for s in tb.edges_from_match(ra, pa)[0]}
        edges_b = {s[:2] for s in tb.edges_from_match(rb, pb)[0]}
        self.assertTrue(edges_a & edges_b, "стык — общее ребро")
        for points in (pa, pb):
            self.conn.execute("INSERT INTO traffic_pieces(received, points, src, gen) VALUES(?, ?, hex(randomblob(4)), 1)",
                              (self.now, json.dumps(points)))
        self.conn.commit()
        tb.process(self.conn, self.now, matcher=lambda pts: ra if pts == pa else rb)
        self.assertEqual(self.conn.execute("SELECT COUNT(DISTINCT piece) FROM traffic_samples").fetchone()[0], 2)
        self.assertEqual(tb.aggregate(self.conn, self.now), [])
        tb.mark_shared(self.conn, self.now)
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM traffic_shared").fetchone()[0], 0)

    def test_standing_car_paints_no_jam(self):
        """Машина стоит: кусок закрывается по времени, и все его точки — на
        одном ребре. Два таких куска подряд — всё ещё одна машина."""
        points = [[41.3, 69.28, 0, 0], [41.30001, 69.28, 250, 0], [41.30002, 69.28, 500, 0]]
        leg = {"distance": 1.1, "annotation": {"nodes": [10, 11], "distance": [1.1], "duration": [0.1]}}
        response = {"code": "Ok",
                    "tracepoints": [{"waypoint_index": i, "matchings_index": 0} for i in range(3)],
                    "matchings": [{"confidence": 0.9, "legs": [leg, leg],
                                   "geometry": {"coordinates": [[69.28, 41.3], [69.28, 41.30001],
                                                                [69.28, 41.30002]]}}]}
        self.conn.executemany("INSERT INTO traffic_nodes VALUES(?, ?, ?)", [(10, 41.3, 69.28), (11, 41.3001, 69.28)])
        for start in (self.now - 500, self.now):
            self.conn.execute("INSERT INTO traffic_pieces(received, points, src, gen) VALUES(?, ?, hex(randomblob(4)), 1)",
                              (start, json.dumps(points)))
        self.conn.commit()
        tb.process(self.conn, self.now, matcher=lambda pts: response)
        self.assertEqual(self.conn.execute("SELECT COUNT(DISTINCT piece) FROM traffic_samples").fetchone()[0], 2)
        self.assertEqual(tb.aggregate(self.conn, self.now), [], "одна стоящая машина — не пробка")

    def test_prune_clears_old_repeat_marks(self):
        # Таблицу создаёт api.py; старого api.py без неё cron не роняет.
        tb.prune(self.conn, self.now)
        self.conn.execute("CREATE TABLE traffic_seen(hash TEXT PRIMARY KEY, received REAL NOT NULL)")
        self.conn.execute("INSERT INTO traffic_seen VALUES('old', ?), ('new', ?)",
                          (self.now - tb.SEEN_TTL - 1, self.now))
        tb.prune(self.conn, self.now)
        left = [r[0] for r in self.conn.execute("SELECT hash FROM traffic_seen")]
        self.assertEqual(left, ["new"])

    def test_old_samples_leave_the_window(self):
        for _ in range(2):
            self.add_piece()
        tb.process(self.conn, self.now, matcher=lambda pts: FIXTURE["response"])
        self.assertEqual(tb.aggregate(self.conn, self.now + tb.SAMPLE_WINDOW + 1), [])
        tb.prune(self.conn, self.now + tb.SAMPLE_KEEP + 1)
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM traffic_samples").fetchone()[0], 0)

    def test_profile_accumulates_by_hour_of_week(self):
        for _ in range(2):
            self.add_piece()
        tb.process(self.conn, self.now, matcher=lambda pts: FIXTURE["response"])
        hows = {row[0] for row in self.conn.execute("SELECT DISTINCT how FROM traffic_profile")}
        self.assertEqual(hows, {tb.hour_of_week(self.now)})

    def test_payload_carries_nothing_but_edges(self):
        for _ in range(2):
            self.add_piece()
        tb.process(self.conn, self.now, matcher=lambda pts: FIXTURE["response"])
        body = tb.payload(tb.aggregate(self.conn, self.now), self.now)
        self.assertEqual(set(body), {"v", "generated", "edges"})
        for edge in body["edges"]:
            self.assertEqual(len(edge), 7)
            self.assertTrue(all(isinstance(x, (int, float)) for x in edge))


class ProfileFixture:
    """База, каталог выхода и куски по фикстуре для тестов профиля."""

    def setUp(self):
        self.tmp = tempfile.NamedTemporaryFile(suffix=".db", delete=False)
        self.conn = sqlite3.connect(self.tmp.name)
        tb.schema(self.conn)
        self.now = 1_760_000_000.0
        self.out = tempfile.mkdtemp()

    def tearDown(self):
        self.conn.close()
        os.unlink(self.tmp.name)
        for name in os.listdir(self.out):
            os.unlink(os.path.join(self.out, name))
        os.rmdir(self.out)

    def pieces(self, count, at=None, shared=True, slower=1):
        """`count` кусков по фикстуре; shared — проверка «не один человек»
        (два куска в одном окне) пройдена; slower — время следа × N."""
        at = at or self.now
        points = [[lat, lon, t * slower, kmh] for lat, lon, t, kmh in FIXTURE["points"]]
        for _ in range(count):
            self.conn.execute("INSERT INTO traffic_pieces(received, points, src, gen) VALUES(?, ?, hex(randomblob(4)), 1)",
                              (at, json.dumps(points)))
        self.conn.commit()
        tb.process(self.conn, at, matcher=lambda pts: FIXTURE["response"])
        if shared:
            tb.mark_shared(self.conn, at)

    def bucket(self):
        return tb.bucket_name(tb.hour_of_week(self.now))

    def read(self, name):
        with open(os.path.join(self.out, f"{name}.json"), encoding="utf-8") as f:
            return json.load(f)

    def effective(self, now):
        """{(u, v, how): эффективные куски} — хранимое, делённое на масштаб."""
        scale = tb.decay_scale(tb.profile_epoch(self.conn, now), now)
        return {(u, v, how): pieces / scale for u, v, how, pieces in
                self.conn.execute("SELECT u, v, how, pieces FROM traffic_profile")}


class TypicalTest(ProfileFixture, unittest.TestCase):
    """«Обычно по водителям» (8.8.16): traffic/typical/<класс>-<час>.json."""

    def test_bucket_names_split_weekdays_and_days_off(self):
        self.assertEqual(tb.bucket_name(0), "wd-00")
        self.assertEqual(tb.bucket_name(4 * 24 + 23), "wd-23", "пятница 23:00 — будни")
        self.assertEqual(tb.bucket_name(5 * 24 + 8), "off-08", "суббота 8:00 — выходные")
        self.assertEqual(tb.bucket_name(6 * 24 + 18), "off-18")
        self.assertEqual(len(tb.ALL_BUCKETS), 48)
        self.assertEqual(len(set(tb.ALL_BUCKETS)), 48)

    def test_profile_counts_pieces_not_segments(self):
        self.pieces(2)
        for n, pieces in self.conn.execute("SELECT n, pieces FROM traffic_profile"):
            self.assertEqual(pieces, 2, "кусок — одно наблюдение ребра")
            self.assertGreaterEqual(n, pieces)

    def test_harmonic_speed(self):
        """Пробка 5 и свобода 50 — это время, а не среднее км/ч: 9, не 27,5."""
        profile = tb.piece_profile([(1, 2, 50.0, 100.0, True), (1, 2, 5.0, 100.0, True)])
        count, total, pace = profile[(1, 2)]
        self.assertEqual(count, 2)
        self.assertAlmostEqual(total, 55.0)
        self.assertAlmostEqual(3600 / pace, 9.09, places=2)
        # Стоянка не делает темп бесконечным.
        self.assertAlmostEqual(tb.piece_profile([(1, 2, 0.0, 10.0, True)])[(1, 2)][2], 3600 / tb.PACE_MIN_KMH)

    def test_too_few_pieces_publish_nothing(self):
        self.pieces(tb.TYPICAL_MIN_PIECES - 1)
        self.assertEqual(tb.typical_buckets(self.conn, self.now), {})

    def test_one_driver_never_becomes_typical(self):
        """Пять кусков по одному — пять дней одного человека: без двух
        кусков в одном окне ребро в «обычно» не попадает."""
        for day in range(tb.TYPICAL_MIN_PIECES):
            self.pieces(1, at=self.now + day * 7 * 86400, shared=False)
            tb.mark_shared(self.conn, self.now + day * 7 * 86400)
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM traffic_shared").fetchone()[0], 0)
        self.assertEqual(tb.typical_buckets(self.conn, self.now + 28 * 86400), {})

    def test_enough_shared_pieces_publish_in_their_hour(self):
        self.pieces(tb.TYPICAL_MIN_PIECES)
        buckets = tb.typical_buckets(self.conn, self.now)
        self.assertEqual(set(buckets), {self.bucket()})
        edges = buckets[self.bucket()]
        self.assertGreater(len(edges), 5)
        for edge in edges:
            self.assertEqual(len(edge), 6)
            self.assertTrue(tb.PACE_MIN_KMH <= edge[4] <= tb.MAX_KMH)
            # 27.E: скорость графа рядом с обычной — по ней телефон считает
            # обычную пробку часа на любом маршруте.
            self.assertTrue(5 < edge[5] < 130, edge)

    def test_weekdays_add_up_in_one_file(self):
        """Понедельник и среда в один час — один файл, порог по сумме
        (эффективных кусков: двухдневные весят 0,96)."""
        monday_like = self.now
        self.pieces(3, at=monday_like)
        other = monday_like + 2 * 86400 if tb.hour_of_week(monday_like) // 24 < 3 else monday_like - 2 * 86400
        self.assertEqual(tb.bucket_name(tb.hour_of_week(other)), self.bucket())
        self.assertEqual(tb.typical_buckets(self.conn, max(monday_like, other)), {}, "одного дня мало")
        self.pieces(3, at=other)
        self.assertIn(self.bucket(), tb.typical_buckets(self.conn, max(monday_like, other)))

    def test_files_carry_nothing_but_edges(self):
        self.pieces(tb.TYPICAL_MIN_PIECES)
        written = tb.write_typical(self.conn, self.now, directory=self.out)
        self.assertEqual(written, 48, "пустой час — файл с пустыми рёбрами, а не 404")
        body = self.read(self.bucket())
        self.assertEqual(set(body), {"v", "bucket", "generated", "edges"})
        self.assertEqual(body["bucket"], self.bucket())
        self.assertTrue(body["edges"])
        for edge in body["edges"]:
            self.assertEqual(len(edge), 6, "ulat, ulon, vlat, vlon, kmh, model_kmh")
            self.assertTrue(all(isinstance(x, (int, float)) for x in edge))
        self.assertEqual(self.read("off-03" if self.bucket() != "off-03" else "wd-03")["edges"], [])
        raw = open(os.path.join(self.out, f"{self.bucket()}.json"), encoding="utf-8").read()
        for word in ("piece", "device", "trip", "ts"):
            self.assertNotIn(word, raw)

    def test_unchanged_files_are_not_rewritten(self):
        # С запасом над порогом: за пару часов пять кусков отстареют до 4,99.
        self.pieces(tb.TYPICAL_MIN_PIECES + 1)
        tb.write_typical(self.conn, self.now, directory=self.out)
        generated = self.read(self.bucket())["generated"]
        self.assertEqual(tb.write_typical(self.conn, self.now + 3600, directory=self.out), 0)
        self.assertEqual(self.read(self.bucket())["generated"], generated, "тот же файл — тот же ETag")
        self.pieces(1)   # такой же кусок — скорости те же, файл тот же
        self.assertEqual(tb.write_typical(self.conn, self.now + 5400, directory=self.out), 0)
        self.pieces(1, slower=3)
        self.assertGreaterEqual(tb.write_typical(self.conn, self.now + 7200, directory=self.out), 1)

    def test_corrupt_file_is_replaced(self):
        self.pieces(tb.TYPICAL_MIN_PIECES)
        with open(os.path.join(self.out, f"{self.bucket()}.json"), "w", encoding="utf-8") as f:
            f.write("{обрыв")
        tb.write_typical(self.conn, self.now, directory=self.out)
        self.assertTrue(self.read(self.bucket())["edges"])

    def test_rebuild_at_most_hourly(self):
        self.assertTrue(tb.typical_due(self.conn, self.now))
        tb.write_typical(self.conn, self.now, directory=self.out)
        self.assertFalse(tb.typical_due(self.conn, self.now + 120))
        self.assertTrue(tb.typical_due(self.conn, self.now + tb.TYPICAL_EVERY))

    def test_old_profile_table_is_migrated(self):
        conn = sqlite3.connect(":memory:")
        conn.execute("""CREATE TABLE traffic_profile(u INTEGER NOT NULL, v INTEGER NOT NULL,
                        how INTEGER NOT NULL, n INTEGER NOT NULL, sum_kmh REAL NOT NULL,
                        PRIMARY KEY(u, v, how))""")
        conn.execute("INSERT INTO traffic_profile VALUES(1, 2, 8, 7, 280.0)")
        tb.schema(conn)
        tb.schema(conn)   # повторный запуск cron — без ошибок
        self.assertEqual(conn.execute("SELECT n, pieces, sum_pace FROM traffic_profile").fetchone(), (7, 0, 0.0),
                         "старые строки в «обычно» не идут: у них нет кусков")
        conn.close()


H = tb.PROFILE_HALF_LIFE


class SlotObservationTest(ProfileFixture, unittest.TestCase):
    """33A: наблюдения слота часа недели для маршрутизатора."""

    def test_piece_is_one_observation_per_passed_edge(self):
        self.pieces(2)
        rows = self.conn.execute("SELECT u, v, slot, day, kmh FROM traffic_slot_obs").fetchall()
        self.assertTrue(rows)
        passed = {(u, v) for u, v in self.conn.execute(
            "SELECT DISTINCT u, v FROM traffic_samples WHERE passed = 1")}
        self.assertEqual({(u, v) for u, v, *_ in rows}, passed, "только рёбра, пройденные насквозь")
        self.assertEqual(len(rows), 2 * len(passed), "кусок — одно наблюдение ребра")
        for _u, _v, slot, day, kmh in rows:
            self.assertEqual(slot, tb.week_slot(self.now))
            self.assertEqual(day, tb.day_number(self.now))
            self.assertGreater(kmh, 0)

    def test_week_slot_is_tashkent_and_holiday_is_sunday(self):
        monday = 1_792_954_800      # понедельник 26.10.2026 00:00 Ташкент
        self.assertEqual(tb.week_slot(monday), 0)
        self.assertEqual(tb.week_slot(monday + 6 * 86400 + 23 * 3600), 167)
        navruz = 1_774_033_200 + 8 * 3600   # суббота 21.03.2026 08:00 — праздник в выходной
        self.assertEqual(tb.week_slot(navruz), 6 * 24 + 8)
        tuesday_holiday = 1_788_202_800 + 9 * 3600   # вторник 01.09.2026 09:00 — День независимости
        self.assertEqual(tb.week_slot(tuesday_holiday), 6 * 24 + 9, "праздник — как воскресенье")

    def test_old_observations_are_dropped_by_maintenance(self):
        self.pieces(1)
        later = self.now + (tc.PROFILE_KEEP_DAYS + 2) * 86400
        tb.maintain_profile(self.conn, later)
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM traffic_slot_obs").fetchone()[0], 0)


class TypicalModelTest(ProfileFixture, unittest.TestCase):
    """27.E: шестой столбец «обычно» — скорость графа; старое ребро без неё — 0."""

    def test_slow_hour_is_slower_than_the_graph(self):
        self.pieces(tb.TYPICAL_MIN_PIECES, slower=4)
        edges = tb.typical_buckets(self.conn, self.now)[self.bucket()]
        slow = [e for e in edges if e[4] < e[5] * tb.SLOW_RATIO]
        self.assertTrue(slow, "след вчетверо медленнее — обычная пробка часа видна против графа")

    def test_unknown_graph_speed_is_zero_not_a_guess(self):
        self.pieces(tb.TYPICAL_MIN_PIECES)
        self.conn.execute("DELETE FROM traffic_edges")
        self.conn.commit()
        edges = tb.typical_buckets(self.conn, self.now)[self.bucket()]
        self.assertTrue(edges)
        self.assertEqual({e[5] for e in edges}, {0.0})
        body = tb.typical_payload(self.bucket(), edges, self.now)
        self.assertEqual({row[5] for row in body["edges"]}, {0})

    def test_rows_carry_osm_ids_for_the_speed_file(self):
        self.pieces(tb.TYPICAL_MIN_PIECES)
        rows = tb.typical_rows(self.conn, self.now)
        self.assertTrue(rows)
        for name, u, v, *_ in rows:
            self.assertEqual(name, self.bucket())
            self.assertIsInstance(u, int)
            self.assertIsInstance(v, int)


class DensityTest(ProfileFixture, unittest.TestCase):
    """27.E: плотность по районам — только счётчики, то же правило публикации."""

    def area(self, lat, lon):
        return "Ташкент"

    def test_empty_database_has_no_areas(self):
        self.assertEqual(tb.density(self.conn, self.now, self.area), [])

    def test_one_piece_is_seen_but_not_published(self):
        self.pieces(1, shared=False)
        [row] = tb.density(self.conn, self.now, self.area)
        self.assertEqual(row["area"], "Ташкент")
        self.assertEqual(row["pieces"], 1)
        self.assertGreater(row["seen"], 5)
        self.assertEqual(row["published"], 0, "один кусок — не подтверждение")

    def test_published_matches_now_json(self):
        self.pieces(2, slower=4)
        [row] = tb.density(self.conn, self.now, self.area)
        self.assertEqual(row["pieces"], 2)
        self.assertEqual(row["published"], len(tb.aggregate(self.conn, self.now)))
        self.assertGreater(row["slow"], 0)
        self.assertLessEqual(row["published"], row["seen"])

    def test_hour_window_and_typical_count(self):
        self.pieces(tb.TYPICAL_MIN_PIECES)
        [row] = tb.density(self.conn, self.now, self.area)
        self.assertEqual(row["typical"], len(tb.typical_buckets(self.conn, self.now)[self.bucket()]))
        later = self.now + tb.SAMPLE_KEEP + 1
        tb.prune(self.conn, later)
        rows = tb.density(self.conn, later, self.area)
        self.assertTrue(all(r["pieces"] == 0 and r["published"] == 0 for r in rows),
                        "сырые скорости живут час — старше не считаются")

    def test_areas_are_split_and_carry_only_counts(self):
        self.pieces(2)
        rows = tb.density(self.conn, self.now, lambda lat, lon: "север" if lat > 41.32 else "юг")
        self.assertEqual({r["area"] for r in rows} <= {"север", "юг"}, True)
        for row in rows:
            self.assertEqual(set(row), {"area", "pieces", "seen", "published", "slow", "typical"})
            for key in ("pieces", "seen", "published", "slow", "typical"):
                self.assertIsInstance(row[key], int)


class AgingTest(ProfileFixture, unittest.TestCase):
    """«Обычно» стареет (14.4): полураспад, порог в эффективных кусках,
    уборка, перевод к новой метке и срок отметки «не один человек».
    self.now + k·H — тот же час недели (H = 5 недель)."""

    def test_scale_doubles_every_half_life(self):
        self.assertEqual(tb.decay_scale(self.now, self.now), 1.0)
        self.assertAlmostEqual(tb.decay_scale(self.now, self.now + H), 2.0)
        self.assertAlmostEqual(tb.decay_scale(self.now, self.now + 3 * H), 8.0)
        self.assertAlmostEqual(tb.decay_scale(self.now, self.now - H), 0.5, msg="часы назад — не авария")
        self.assertEqual(tb.hour_of_week(self.now + 8 * H), tb.hour_of_week(self.now))

    def test_piece_weighs_half_after_a_half_life(self):
        self.pieces(4)
        for value in self.effective(self.now).values():
            self.assertAlmostEqual(value, 4.0)
        for value in self.effective(self.now + H).values():
            self.assertAlmostEqual(value, 2.0)
        for value in self.effective(self.now + 2 * H).values():
            self.assertAlmostEqual(value, 1.0)

    def test_threshold_counts_effective_pieces(self):
        """Пять кусков пять недель назад — 2,5 эффективных: в файле их нет,
        хотя настоящих пять. Три свежих добирают до 5,5."""
        self.pieces(tb.TYPICAL_MIN_PIECES)
        self.assertIn(self.bucket(), tb.typical_buckets(self.conn, self.now))
        self.assertEqual(tb.typical_buckets(self.conn, self.now + H), {})
        self.pieces(3, at=self.now + H)
        self.assertIn(self.bucket(), tb.typical_buckets(self.conn, self.now + H))
        for value in self.effective(self.now + H).values():
            self.assertAlmostEqual(value, 5.5)

    def test_effective_never_exceeds_real_pieces(self):
        """Вес куска ≤ 1, поэтому старение порог только ужесточает."""
        moments = [self.now, self.now + 3 * 86400, self.now + 7 * 86400, self.now + 40 * 86400]
        for at in moments:
            self.pieces(1, at=at, shared=False)
        for (_, _, how), value in self.effective(moments[-1]).items():
            real = sum(1 for at in moments if tb.profile_slot(at) == how)
            self.assertLessEqual(value, real + 1e-9)

    def test_rebuilt_road_shows_through(self):
        """Дорогу перестроили: шесть медленных кусков два полураспада назад
        весят вчетверо меньше шести новых — «обычно» тянется к новой
        скорости, а не стоит на среднем за всю историю."""
        self.pieces(6, slower=3)
        later = self.now + 2 * H
        self.pieces(6, at=later)
        slow_points = [[lat, lon, t * 3, kmh] for lat, lon, t, kmh in FIXTURE["points"]]
        slow = tb.piece_profile(tb.edges_from_match(FIXTURE["response"], slow_points)[0])
        fast = tb.piece_profile(tb.edges_from_match(FIXTURE["response"], FIXTURE["points"])[0])
        nodes = dict(tb.edges_from_match(FIXTURE["response"], FIXTURE["points"])[1])
        published = {(round(e[0], 6), round(e[1], 6), round(e[2], 6), round(e[3], 6)): e[4]
                     for e in tb.typical_buckets(self.conn, later)[self.bucket()]}
        checked = 0
        for (u, v), (_, _, pace_fast) in fast.items():
            if u not in nodes or v not in nodes:
                continue
            key = tuple(round(x, 6) for x in (*nodes[u], *nodes[v]))
            if key not in published:
                continue
            pace_slow = slow[(u, v)][2]
            aged = 3600 / ((0.25 * pace_slow + pace_fast) / 1.25)
            flat = 3600 / ((pace_slow + pace_fast) / 2)
            self.assertAlmostEqual(published[key], min(tb.MAX_KMH, aged), places=6)
            if pace_slow > pace_fast:
                self.assertGreater(aged, flat, "новые данные перевешивают старые")
            checked += 1
        self.assertGreater(checked, 5)

    def test_maintenance_drops_dead_rows_and_keeps_live(self):
        tb.profile_epoch(self.conn, self.now)
        self.conn.executemany("INSERT INTO traffic_profile(u, v, how, n, sum_kmh, pieces, sum_pace) "
                              "VALUES(?, ?, ?, ?, ?, ?, ?)",
                              [(1, 2, 8, 1, 40.0, 1, 90.0),     # один кусок: 1/32 < 0,05
                               (1, 2, 9, 3, 120.0, 3, 270.0),   # три: 3/32 — ещё живая
                               (3, 4, 8, 7, 280.0, 0, 0.0)])    # строка до 8.8.16: n = 7
        self.conn.executemany("INSERT INTO traffic_shared(u, v, seen) VALUES(?, ?, ?)",
                              [(5, 6, self.now), (7, 8, self.now + 5 * H - 86400)])
        self.conn.commit()
        self.assertTrue(tb.maintain_profile(self.conn, self.now))
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM traffic_profile").fetchone()[0], 3)
        self.assertFalse(tb.maintain_profile(self.conn, self.now + 3600), "уборка — раз в сутки")
        self.assertTrue(tb.maintain_profile(self.conn, self.now + 5 * H))
        left = {row for row in self.conn.execute("SELECT u, v, how FROM traffic_profile")}
        self.assertEqual(left, {(1, 2, 9), (3, 4, 8)})
        shared = [row for row in self.conn.execute("SELECT u, v FROM traffic_shared")]
        self.assertEqual(shared, [(7, 8)])
        self.assertTrue(tb.maintain_profile(self.conn, self.now + 7 * H))
        self.assertEqual([row for row in self.conn.execute("SELECT u, v, how FROM traffic_profile")],
                         [(3, 4, 8)], "строка до 8.8.16 живёт, пока не отстареет её n (7/128)")
        self.assertTrue(tb.maintain_profile(self.conn, self.now + 8 * H))
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM traffic_profile").fetchone()[0], 0,
                         "7/256 < 0,05 — и её нет")

    def test_renormalization_changes_nothing_visible(self):
        """Раз в PROFILE_RENORM_AFTER суммы переводятся к метке «сейчас»: те
        же рёбра, та же скорость, а числа в базе — снова около настоящих."""
        self.pieces(6)
        later = self.now + tb.PROFILE_RENORM_AFTER
        self.pieces(6, at=later)
        before = tb.typical_buckets(self.conn, later)
        self.assertTrue(before)
        self.assertTrue(tb.maintain_profile(self.conn, later))
        self.assertEqual(tb.profile_epoch(self.conn, later), later)
        after = tb.typical_buckets(self.conn, later)
        self.assertEqual(set(after), set(before))
        for name in before:
            self.assertEqual(len(after[name]), len(before[name]))
            for a, b in zip(after[name], before[name]):
                self.assertEqual(a[:4], b[:4])
                self.assertAlmostEqual(a[4], b[4], places=6)
        stored = [row[0] for row in self.conn.execute("SELECT pieces FROM traffic_profile")]
        for value in stored:
            self.assertAlmostEqual(value, 6 + 6 / 256)

    def test_shared_mark_expires(self):
        """Двое проехали улицу однажды, дальше ездит один: пока отметка
        свежая — улица в файле, через SHARED_TTL без второго водителя — нет,
        хотя кусков у неё хватает. Снова проехали двое — снова в файле."""
        self.pieces(2)                                         # двое в одном окне
        lone = self.now + tb.SHARED_TTL - 2 * 3600
        self.pieces(8, at=lone, shared=False)                  # дальше — один человек
        self.assertTrue(tb.typical_buckets(self.conn, self.now + tb.SHARED_TTL - 3600))
        self.assertEqual(tb.typical_buckets(self.conn, self.now + tb.SHARED_TTL + 3600), {},
                         "давнее «не один» не прикрывает данные одного человека")
        again = self.now + tb.SHARED_TTL + 3600
        self.pieces(2, at=again)
        self.assertTrue(tb.typical_buckets(self.conn, again))
        seen = {row[0] for row in self.conn.execute("SELECT seen FROM traffic_shared")}
        self.assertEqual(seen, {again}, "отметка обновилась")


# Схема traffic.db, как её оставляет 8.8.16 (cbbe5e1) — то, что лежит на VPS.
SCHEMA_8_8_16 = (
    """CREATE TABLE traffic_pieces(id INTEGER PRIMARY KEY AUTOINCREMENT,
        received REAL NOT NULL, points TEXT NOT NULL)""",
    """CREATE TABLE traffic_samples(u INTEGER NOT NULL, v INTEGER NOT NULL,
        kmh REAL NOT NULL, weight REAL NOT NULL, ts REAL NOT NULL, piece INTEGER NOT NULL)""",
    "CREATE INDEX traffic_samples_ts ON traffic_samples(ts)",
    "CREATE TABLE traffic_nodes(id INTEGER PRIMARY KEY, lat REAL NOT NULL, lon REAL NOT NULL)",
    """CREATE TABLE traffic_edges(u INTEGER NOT NULL, v INTEGER NOT NULL, model_kmh REAL NOT NULL,
        PRIMARY KEY(u, v))""",
    """CREATE TABLE traffic_profile(u INTEGER NOT NULL, v INTEGER NOT NULL, how INTEGER NOT NULL,
        n INTEGER NOT NULL, sum_kmh REAL NOT NULL, pieces INTEGER NOT NULL DEFAULT 0,
        sum_pace REAL NOT NULL DEFAULT 0, PRIMARY KEY(u, v, how))""",
    "CREATE TABLE traffic_shared(u INTEGER NOT NULL, v INTEGER NOT NULL, PRIMARY KEY(u, v))",
    "CREATE TABLE traffic_meta(key TEXT PRIMARY KEY, value REAL NOT NULL)",
)


class MigrationTest(unittest.TestCase):
    """Первый прогон нового сборщика на базе, которую оставил 8.8.16."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.db = os.path.join(self.dir, "traffic.db")
        self.out = os.path.join(self.dir, "www", "now.json")
        self.typical = os.path.join(self.dir, "www", "typical")
        self.now = 1_760_000_000.0
        conn = sqlite3.connect(self.db)
        for statement in SCHEMA_8_8_16:
            conn.execute(statement)
        # Профиль 8.8.16: по 6 кусков на рёбрах фикстуры в этот час, их
        # узлы, вечные отметки «не один» и вчерашняя пересборка «обычно».
        samples, nodes, models = tb.edges_from_match(FIXTURE["response"], FIXTURE["points"])
        self.profile = tb.piece_profile(samples)
        how = tb.profile_slot(self.now)
        conn.executemany("INSERT INTO traffic_profile VALUES(?, ?, ?, ?, ?, ?, ?)",
                         [(u, v, how, 6 * count, 6 * total, 6, 6 * pace)
                          for (u, v), (count, total, pace) in self.profile.items()])
        conn.executemany("INSERT INTO traffic_shared VALUES(?, ?)", list(self.profile))
        conn.executemany("INSERT INTO traffic_nodes VALUES(?, ?, ?)",
                         [(i, lat, lon) for i, (lat, lon) in nodes.items()])
        conn.executemany("INSERT INTO traffic_edges VALUES(?, ?, ?)",
                         [(u, v, kmh) for (u, v), kmh in models.items()])
        conn.executemany("INSERT INTO traffic_samples VALUES(?, ?, ?, ?, ?, ?)",
                         [(u, v, kmh, w, self.now - 60, 900) for u, v, kmh, w, *_ in samples[:5]])
        conn.execute("INSERT INTO traffic_meta VALUES('typical_built', ?)", (self.now - 86400,))
        conn.commit()
        conn.close()

    def tearDown(self):
        for root, dirs, files in os.walk(self.dir, topdown=False):
            for name in files:
                os.unlink(os.path.join(root, name))
            for name in dirs:
                os.rmdir(os.path.join(root, name))
        os.rmdir(self.dir)

    def run_builder(self, now, pending=0):
        conn = sqlite3.connect(self.db)
        try:
            if pending:
                tb.schema(conn)              # столбцы метки источника — до вставки
            for _ in range(pending):
                conn.execute("INSERT INTO traffic_pieces(received, points, src, gen) VALUES(?, ?, hex(randomblob(4)), 1)",
                             (now, json.dumps(FIXTURE["points"])))
            conn.commit()
            return tb.run(conn, now, matcher=lambda pts: FIXTURE["response"],
                          out_path=self.out, typical_dir=self.typical,
                          profile_path=os.path.join(self.typical, "profile.json"))
        finally:
            conn.close()

    def typical_edges(self, now):
        name = tb.bucket_name(tb.profile_slot(now))
        with open(os.path.join(self.typical, f"{name}.json"), encoding="utf-8") as f:
            return json.load(f)["edges"]

    def test_now2_carries_the_same_edges_as_now(self):
        self.run_builder(self.now, pending=2)
        with open(self.out, encoding="utf-8") as f:
            old = json.load(f)
        chain_path = os.path.join(os.path.dirname(self.out), tb.CHAIN_NAME)
        with open(chain_path, "rb") as plain, gzip.open(chain_path + ".gz", "rb") as packed:
            raw = plain.read()
            self.assertEqual(raw, packed.read())
        self.assertGreater(len(old["edges"]), 0)
        self.assertEqual(sorted(chain_edges(json.loads(raw))), sorted(old["edges"]))

    def test_now_json_gets_a_gzip_copy_of_the_same_body(self):
        self.run_builder(self.now)
        with open(self.out, "rb") as plain, gzip.open(self.out + ".gz", "rb") as packed:
            self.assertEqual(plain.read(), packed.read())

    def test_first_run_on_the_8_8_16_database(self):
        result = self.run_builder(self.now)
        self.assertEqual(result[3], 48, "первый прогон пишет все 48 файлов")
        self.run_builder(self.now + 120)                       # и второй — без ошибок схемы
        conn = sqlite3.connect(self.db)
        try:
            columns = {row[1] for row in conn.execute("PRAGMA table_info(traffic_shared)")}
            self.assertIn("seen", columns)
            columns = {row[1] for row in conn.execute("PRAGMA table_info(traffic_samples)")}
            self.assertIn("passed", columns)
            self.assertEqual(conn.execute("SELECT DISTINCT passed FROM traffic_samples WHERE piece = 900")
                             .fetchall(), [(0,)], "сэмплы до выкладки — не свидетели")
            self.assertEqual(tb.profile_epoch(conn, self.now + 120), self.now,
                             "метка — первый прогон после выкладки")
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM traffic_shared").fetchone()[0], 0,
                             "отметки без времени не в счёт и убраны")
            pieces = {row[0] for row in conn.execute("SELECT pieces FROM traffic_profile")}
            self.assertEqual(pieces, {6}, "накопленный профиль сохранён как есть")
        finally:
            conn.close()
        self.assertTrue(os.path.getsize(self.out) > 0)
        self.assertEqual(self.typical_edges(self.now), [],
                         "до нового подтверждения «не один» старые рёбра не публикуются")

    def test_old_profile_comes_back_once_two_drivers_confirm(self):
        self.run_builder(self.now)
        self.run_builder(self.now + 120, pending=2)            # двое в одном окне
        self.run_builder(self.now + tb.TYPICAL_EVERY + 120)
        edges = self.typical_edges(self.now)
        self.assertTrue(edges)
        # Скорость — старые 6 и новые 2 куска одной скорости: та же, что у
        # фикстуры (масштаб сокращается).
        nodes = tb.edges_from_match(FIXTURE["response"], FIXTURE["points"])[1]
        expected = {}
        for (u, v), (_, _, pace) in self.profile.items():
            if u in nodes and v in nodes:
                expected[tuple(round(x, 5) for x in (*nodes[u], *nodes[v]))] = int(round(3600 / pace))
        for edge in edges:
            self.assertEqual(edge[4], expected[tuple(edge[:4])])


SWIFT_HOLIDAYS = os.path.join(HERE, "..", "RadarMap", "Models", "UzHolidays.swift")


def tashkent_ts(year, month, day, hour, minute=0):
    """Момент по ташкентским часам (UTC+5) как unix-время."""
    return calendar.timegm((year, month, day, hour, minute, 0)) - tb.TASHKENT_UTC_OFFSET


def swift_holiday_lists():
    """(fixed, moving) из UzHolidays.swift: телефон и сервер обязаны делить
    один список — иначе файл «обычно» праздника собран не из тех дней,
    которые телефон в нём ищет."""
    source = open(SWIFT_HOLIDAYS, encoding="utf-8").read()
    source = re.sub(r"//[^\n]*", "", source)
    pair = re.compile(r"\((\d+),\s*(\d+)\)")
    fixed_block = re.search(r"static let fixed[^=]*=\s*\[(.*?)\]\s*\n", source, re.S).group(1)
    fixed = tuple((int(m), int(d)) for m, d in pair.findall(fixed_block))
    moving_block = re.search(r"static let moving[^=]*=\s*\[(.*?)\n\s*\]", source, re.S).group(1)
    moving = {int(year): tuple((int(m), int(d)) for m, d in pair.findall(days))
              for year, days in re.findall(r"(\d{4}):\s*\[([^\]]*)\]", moving_block)}
    return fixed, moving


class HolidayTest(unittest.TestCase):
    """Праздник — выходной класс «обычно», как у телефона (UzHolidays)."""

    def test_lists_match_the_phone(self):
        if not os.path.exists(SWIFT_HOLIDAYS):
            self.skipTest("нет исходника телефона рядом (запуск вне репозитория)")
        fixed, moving = swift_holiday_lists()
        self.assertEqual(len(fixed), 7, "разбор UzHolidays.fixed")
        self.assertEqual(fixed, tb.HOLIDAYS_FIXED)
        self.assertEqual(moving, tb.HOLIDAYS_MOVING)

    def test_days_match_the_phone_tests(self):
        """Те же даты, что UzHolidaysTests: перенос с выходного на ближайший
        рабочий день, один перенос на праздник, год вне списка."""
        def holiday(year, month, day):
            return month * 100 + day in tb.holidays(year)

        for m, d in [(1, 1), (3, 8), (3, 9), (3, 20), (3, 21), (3, 23), (5, 9), (5, 11),
                     (5, 27), (5, 28), (5, 29), (9, 1), (10, 1), (12, 8)]:
            self.assertTrue(holiday(2026, m, d), f"2026-{m}-{d}")
        for m, d in [(3, 24), (5, 26), (6, 1), (9, 2), (10, 20)]:
            self.assertFalse(holiday(2026, m, d), f"будний 2026-{m}-{d}")
        for m, d in [(1, 1), (3, 8), (3, 9), (3, 21), (3, 22), (5, 9), (5, 10), (5, 16), (5, 17),
                     (9, 1), (10, 1), (12, 8)]:
            self.assertTrue(holiday(2027, m, d), f"2027-{m}-{d}")
        self.assertFalse(holiday(2027, 3, 10))
        self.assertFalse(holiday(2027, 5, 18))
        for m, d in [(1, 1), (1, 3), (2, 26), (2, 28), (3, 8), (3, 21), (5, 5), (5, 9), (9, 1),
                     (10, 1), (12, 8)]:
            self.assertTrue(holiday(2028, m, d), f"2028-{m}-{d}")
        self.assertFalse(holiday(2028, 2, 29), "один перенос на один праздник")
        self.assertTrue(holiday(2030, 1, 1))
        self.assertTrue(holiday(2030, 3, 21))
        self.assertFalse(holiday(2030, 3, 20))

    def test_date_is_tashkent_whatever_the_server_zone(self):
        """23.03.2026 (перенос Навруза, понедельник) начинается в Ташкенте в
        19:00 UTC воскресенья; часовой пояс сервера роли не играет."""
        saved = os.environ.get("TZ")
        try:
            os.environ["TZ"] = "America/New_York"
            if hasattr(time, "tzset"):
                time.tzset()
            self.assertTrue(tb.is_holiday(tashkent_ts(2026, 3, 23, 0, 30)))
            self.assertFalse(tb.is_holiday(tashkent_ts(2026, 3, 22, 23, 30)),
                             "воскресенье 22-го — не праздник: перенос лёг на понедельник")
            self.assertFalse(tb.is_holiday(tashkent_ts(2026, 3, 24, 0, 30)), "вторник 24-го — будни")
            self.assertTrue(tb.is_holiday(tashkent_ts(2026, 5, 28, 8, 30)))
        finally:
            if saved is None:
                os.environ.pop("TZ", None)
            else:
                os.environ["TZ"] = saved
            if hasattr(time, "tzset"):
                time.tzset()

    def test_slots_and_buckets(self):
        thursday = tashkent_ts(2026, 5, 28, 8, 30)       # Курбан хайит, доп. нерабочий день
        self.assertEqual(tb.hour_of_week(thursday), 3 * 24 + 8)
        self.assertEqual(tb.profile_slot(thursday), tb.HOLIDAY_SLOT + 3 * 24 + 8)
        self.assertEqual(tb.bucket_name(tb.profile_slot(thursday)), "off-08")
        workday = tashkent_ts(2026, 10, 20, 8, 30)       # обычный вторник
        self.assertEqual(tb.profile_slot(workday), tb.hour_of_week(workday))
        self.assertEqual(tb.bucket_name(tb.profile_slot(workday)), "wd-08")
        for how in range(2 * tb.HOLIDAY_SLOT):
            self.assertIn(tb.bucket_name(how), tb.ALL_BUCKETS)

    def test_holiday_piece_goes_to_days_off(self):
        tmp = tempfile.NamedTemporaryFile(suffix=".db", delete=False)
        conn = sqlite3.connect(tmp.name)
        try:
            tb.schema(conn)
            at = tashkent_ts(2026, 5, 28, 8, 30)
            for _ in range(tb.TYPICAL_MIN_PIECES):
                conn.execute("INSERT INTO traffic_pieces(received, points, src, gen) VALUES(?, ?, hex(randomblob(4)), 1)",
                             (at, json.dumps(FIXTURE["points"])))
            conn.commit()
            tb.process(conn, at, matcher=lambda pts: FIXTURE["response"])
            tb.mark_shared(conn, at)
            buckets = tb.typical_buckets(conn, at)
            self.assertEqual(set(buckets), {"off-08"}, "праздничный четверг — не будни")
        finally:
            conn.close()
            os.unlink(tmp.name)


class PureTest(unittest.TestCase):
    def test_levels(self):
        self.assertEqual(tb.level(10, 60), 3)
        self.assertEqual(tb.level(30, 60), 2)
        self.assertEqual(tb.level(50, 60), 1)
        self.assertIsNone(tb.level(50, 0))

    def test_weighted_median(self):
        self.assertEqual(tb.weighted_median([(10, 1), (50, 1), (60, 5)]), 60)
        self.assertEqual(tb.weighted_median([(10, 3), (50, 1)]), 10)
        self.assertEqual(tb.weighted_median([(10, 1), (50, 1)]), 30, "два равных свидетеля — середина, а не меньший")
        self.assertEqual(tb.weighted_median([(10, 1), (20, 1), (40, 1), (50, 1)]), 30)
        self.assertEqual(tb.weighted_median([(10, 0.2), (50, 1)]), 50, "свежий перевешивает старого")
        self.assertIsNone(tb.weighted_median([]))

    def test_hour_of_week_is_tashkent_local(self):
        # 2026-10-12 03:30 UTC — понедельник 08:30 в Ташкенте.
        self.assertEqual(tb.hour_of_week(1_791_775_800), 8)



class SourceTrustTest(unittest.TestCase):
    """Этап 75: свидетели ребра — разные источники, скорость — путь / время,
    свежее перевешивает старое. Ребро 1→2, граф — 50 км/ч."""

    MODEL = 50.0

    def setUp(self):
        self.tmp = tempfile.NamedTemporaryFile(suffix=".db", delete=False)
        self.conn = sqlite3.connect(self.tmp.name)
        tb.schema(self.conn)
        self.now = 1_760_000_000.0
        self.conn.executemany("INSERT INTO traffic_nodes VALUES(?, ?, ?)", [(1, 41.3, 69.28), (2, 41.301, 69.28)])
        self.conn.execute("INSERT INTO traffic_edges VALUES(1, 2, ?)", (self.MODEL,))
        self.piece_id = 0

    def tearDown(self):
        self.conn.close()
        os.unlink(self.tmp.name)

    def passage(self, src, kmh, age=0, gen=1, meters=100.0):
        """Один кусок источника `src`, прошедший ребро со скоростью `kmh`."""
        self.piece_id += 1
        self.conn.execute("""INSERT INTO traffic_samples(u, v, kmh, weight, ts, piece, passed, secs, src, gen)
                             VALUES(1, 2, ?, ?, ?, ?, 1, ?, ?, ?)""",
                          (kmh, meters, self.now - age, self.piece_id, meters * 3.6 / kmh, src, gen))
        self.conn.commit()

    def edge(self):
        rows = tb.live_edges(self.conn, self.now)
        return rows[0] if rows else None

    def test_one_address_cannot_paint_a_jam(self):
        for age in range(0, 600, 60):
            self.passage("0000aaaa", 4, age=age)
        self.assertIsNone(self.edge(), "десять кусков одного источника — один свидетель")
        tb.mark_shared(self.conn, self.now)
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM traffic_shared").fetchone()[0], 0)
        import traffic_profile
        self.assertEqual(traffic_profile.live_observations(self.conn, self.now)[(1, 2)][1], 1)
        self.assertEqual(traffic_profile.live_weight(1, 0), 0.0, "и в путь он не идёт")

    def test_pieces_without_a_label_are_one_source(self):
        for _ in range(4):
            self.passage("", 4, gen=0)
        self.assertIsNone(self.edge(), "строки до выкладки — общий источник")
        self.passage("0000bbbb", 4)
        self.assertIsNone(self.edge(), "метки разных солей не складываются")
        self.passage("0000cccc", 4)
        self.assertIsNotNone(self.edge())

    def test_labels_of_different_salts_are_not_compared(self):
        self.passage("0000aaaa", 4, gen=1)
        self.passage("0000bbbb", 4, gen=2)
        self.assertIsNone(self.edge(), "тот же адрес после смены соли — другая метка")

    def test_two_sources_publish_and_disagreement_meets_in_the_middle(self):
        self.passage("0000aaaa", 5)
        self.passage("0000bbbb", 50)
        _u, _v, *_coords, lvl, kmh, model = self.edge()
        self.assertAlmostEqual(kmh, 27.5, msg="два равных свидетеля — середина, а не меньший")
        self.assertEqual((lvl, model), (2, self.MODEL), "вставшее такси и свободная машина — не пробка")

    def test_red_needs_two_slow_sources(self):
        self.passage("0000aaaa", 3)
        self.passage("0000bbbb", 30)             # 0,6 графа — уже не «медленно»
        self.assertEqual(tb.level(16.5, self.MODEL), 3)
        self.assertEqual(self.edge()[6], 2, "красный по одному медленному источнику не ставится")
        self.passage("0000cccc", 6)
        self.assertEqual(self.edge()[6], 3, "двое медленных — пробка")

    def test_fresh_passage_outweighs_the_old_one(self):
        self.passage("0000aaaa", 5, age=12 * 60)
        self.passage("0000bbbb", 45, age=30)
        self.assertAlmostEqual(self.edge()[7], 45.0, msg="пробка рассосалась — свежий проезд сильнее")

    def test_unconfirmed_jam_fades_before_the_window_ends(self):
        self.passage("0000aaaa", 5, age=tc.LIVE_FRESH_AGE + 30)
        self.passage("0000bbbb", 5, age=tc.LIVE_FRESH_AGE + 60)
        self.assertLess(tc.LIVE_FRESH_AGE + 60, tb.SAMPLE_WINDOW)
        self.assertIsNone(self.edge(), "свежего свидетеля нет — ребро гаснет раньше 15 минут")

    def test_source_votes_with_its_freshest_pieces_only(self):
        for age in (700, 650, 600, 550):
            self.passage("0000aaaa", 5, age=age)
        for age in (120, 60, 0):
            self.passage("0000aaaa", 40, age=age)
        self.passage("0000bbbb", 40)
        votes = tb.live_speeds(self.conn, self.now)[(1, 2)][3]
        self.assertEqual(votes, [40.0, 40.0], f"не больше {tc.SOURCE_EDGE_PIECES} свежих кусков на источник")

    def stop_and_go(self):
        """140 м одного ребра: 70 м ходом, минута у светофора, 70 м ходом."""
        steps = [(30.0, 3), (40.0, 4), (0.0, 60), (40.0, 4), (30.0, 3)]
        points, t = [[41.3, 69.28, 0, 30]], 0
        for _, dt in steps:
            t += dt
            points.append([41.3, 69.28, t, 30])
        legs = [{"distance": d, "annotation": {"nodes": [1, 2], "distance": [d], "duration": [d / 14]}}
                for d, _ in steps]
        response = {"code": "Ok",
                    "tracepoints": [{"waypoint_index": i, "matchings_index": 0} for i in range(len(points))],
                    "matchings": [{"confidence": 0.9, "legs": legs, "geometry": {"coordinates": []}}]}
        return points, response

    def test_queue_at_the_lights_counts_in_seconds(self):
        points, response = self.stop_and_go()
        samples = tb.edges_from_match(response, points)[0]
        self.assertEqual(sum(s[3] for s in samples), 140.0)
        self.assertAlmostEqual(sum(s[5] for s in samples), 74.0)
        self.assertAlmostEqual(3600 / tb.piece_profile(samples)[(1, 2)][2], 140 / 74 * 3.6, places=3)
        for label in ("0000aaaa", "0000bbbb"):
            self.conn.execute("INSERT INTO traffic_pieces(received, points, src, gen) VALUES(?, ?, ?, 1)",
                              (self.now, json.dumps(points), label))
        self.conn.commit()
        tb.process(self.conn, self.now, matcher=lambda pts: response)
        self.assertAlmostEqual(self.edge()[7], 140 / 74 * 3.6, places=3,
                               msg="старт-стоп — 6,8 км/ч, а не 36 по метрам хода")
        slot = self.conn.execute("SELECT DISTINCT kmh FROM traffic_slot_obs").fetchall()
        self.assertAlmostEqual(slot[0][0], 140 / 74 * 3.6, places=3, msg="профиль часа — тем же темпом")

    def test_sample_age_is_the_time_of_receipt(self):
        points, response = self.stop_and_go()
        self.conn.execute("INSERT INTO traffic_pieces(received, points, src, gen) VALUES(?, ?, 'feedf00d', 7)",
                          (self.now - 300, json.dumps(points)))
        self.conn.commit()
        tb.process(self.conn, self.now, matcher=lambda pts: response)
        self.assertEqual(self.conn.execute("SELECT DISTINCT ts, src, gen FROM traffic_samples").fetchall(),
                         [(self.now - 300, "feedf00d", 7)])

    def test_label_is_erased_after_the_window(self):
        self.passage("0000aaaa", 5, age=tb.SAMPLE_WINDOW + 1)
        self.passage("0000bbbb", 5)
        tb.prune(self.conn, self.now)
        self.assertEqual(self.conn.execute("SELECT src, gen FROM traffic_samples ORDER BY ts").fetchall(),
                         [("", 0), ("0000bbbb", 1)])


class SourceLeakTest(ProfileFixture, unittest.TestCase):
    """Метка источника не выходит ни в один публикуемый файл."""

    LABELS = ("5eedface", "0ddba11c")

    def test_no_published_file_carries_the_label(self):
        import traffic_profile
        import traffic_speeds
        points = [[lat, lon, t * 4, kmh] for lat, lon, t, kmh in FIXTURE["points"]]
        for _ in range(tb.TYPICAL_MIN_PIECES):
            for label in self.LABELS:
                self.conn.execute("INSERT INTO traffic_pieces(received, points, src, gen) VALUES(?, ?, ?, 1)",
                                  (self.now, json.dumps(points), label))
        self.conn.commit()
        result = tb.run(self.conn, self.now, matcher=lambda pts: FIXTURE["response"],
                        out_path=os.path.join(self.out, "now.json"), typical_dir=self.out,
                        profile_path=os.path.join(self.out, "profile.json"),
                        demo_path=os.path.join(self.out, "нет.json"))
        self.assertGreater(result[2], 0, "рёбра в выходе есть — проверка не пустая")
        self.assertEqual({row[0] for row in self.conn.execute("SELECT DISTINCT src FROM traffic_samples")},
                         set(self.LABELS))
        live = traffic_speeds.speeds(self.conn, self.now, "now")
        self.assertTrue(live)
        route, _graph, _stats = traffic_profile.route_edges(self.conn, self.now, model={})
        for name, edges in (("speeds.csv", live), ("route.csv", {e: (kmh, 50.0) for e, kmh in route.items()})):
            with open(os.path.join(self.out, name), "w", encoding="utf-8") as f:
                f.write(traffic_speeds.csv_body(edges, "duration"))
        names = os.listdir(self.out)
        for expected in ("now.json", "now.json.gz", "now2.json", "now2.json.gz", "profile.json", "speeds.csv"):
            self.assertIn(expected, names)
        self.assertGreaterEqual(len(names), 48 + 6)
        for name in names:
            with open(os.path.join(self.out, name), "rb") as f:
                raw = f.read()
            if name.endswith(".gz"):
                raw = gzip.decompress(raw)
            text = raw.decode("utf-8").lower()
            for leak in self.LABELS + ("src", "gen\"", "source"):
                self.assertNotIn(leak, text, f"{name}: метка источника в публикуемом файле")


class DemoJamTest(unittest.TestCase):
    """Показ пробки владельцу: живёт до срока, поверх настоящих рёбер, кривой файл — пусто."""

    def write(self, body):
        f = tempfile.NamedTemporaryFile("w", suffix=".json", delete=False)
        f.write(body if isinstance(body, str) else json.dumps(body))
        f.close()
        self.addCleanup(os.unlink, f.name)
        return f.name

    def test_expiry_and_validation(self):
        edge = [41.3, 69.28, 41.301, 69.281, 3, 8, 50]
        path = self.write({"expires": 1000, "edges": [edge, [1, 2], [0, 0, 0, 0, 9, 1, 1]]})
        self.assertEqual(tb.demo_edges(999, path), [tuple(edge)])
        self.assertEqual(tb.demo_edges(1000, path), [])          # срок вышел — показа нет
        self.assertEqual(tb.demo_edges(0, "/нет/такого/файла.json"), [])
        self.assertEqual(tb.demo_edges(0, self.write("{не json")), [])

    def test_expiry_is_required_and_capped_at_a_day(self):
        edge = [41.3, 69.28, 41.301, 69.281, 3, 8, 50]
        now = time.time()
        for expires in (None, "завтра", True, float("inf")):
            body = {"edges": [edge]} if expires is None else {"expires": expires, "edges": [edge]}
            path = self.write(json.dumps(body).replace("Infinity", "1e999"))
            self.assertEqual(tb.demo_edges(now, path), [], f"срок {expires!r} — показа нет")
        self.assertEqual(tb.demo_edges(now, self.write([edge])), [])
        self.assertEqual(tb.demo_edges(now, self.write({"expires": now + 60, "edges": "x"})), [])
        forgotten = self.write({"expires": now + 365 * 86400, "edges": [edge]})
        self.assertEqual(tb.demo_edges(now, forgotten), [tuple(edge)])
        self.assertEqual(tb.demo_edges(now + tc.DEMO_MAX_SECONDS - 60, forgotten), [tuple(edge)])
        self.assertEqual(tb.demo_edges(now + tc.DEMO_MAX_SECONDS + 60, forgotten), [],
                         "срок на год — показ всё равно гаснет через сутки после записи файла")

    def test_demo_overrides_same_edge(self):
        real = [(41.3, 69.28, 41.301, 69.281, 1, 45, 50), (41.31, 69.29, 41.311, 69.291, 2, 20, 50)]
        demo = [(41.3, 69.28, 41.301, 69.281, 3, 8, 50)]
        merged = tb.merge_demo(real, demo)
        self.assertEqual(len(merged), 2)
        self.assertIn(demo[0], merged)
        self.assertNotIn(real[0], merged)
        self.assertEqual(tb.merge_demo(real, []), real)


def load_fixture(name):
    with open(os.path.join(HERE, "fixtures", name), encoding="utf-8") as handle:
        return json.load(handle)


UTURN = load_fixture("osrm_match_uturn.json")
LEFT_TURN = load_fixture("osrm_match_left_turn.json")
UTURN_NODE = 1217283597          # узел разворота в фикстуре (Амир Темур, разрыв разделительной)


def clone(data):
    return json.loads(json.dumps(data))


class MovementsFromMatchTest(unittest.TestCase):
    """7.1: движения «откуда → через узел → куда» из ответа match."""

    def moves(self, fixture, response=None):
        return tb.movements_from_match(response or fixture["response"], fixture["points"])

    def test_uturn_through_median_gap_is_one_uturn_not_two_lefts(self):
        moves = self.moves(UTURN)
        turns = [m for m in moves if m[3] != "through"]
        self.assertEqual(len(turns), 1, "два поворота по 90° через разрыв — один разворот")
        u, via, w, kind, inb, outb = turns[0]
        self.assertEqual((via, kind), (UTURN_NODE, "uturn"))
        self.assertEqual(w, 1564799678)
        self.assertLess(abs((outb - inb) % 360 - 180), 20, "выезд — навстречу въезду")

    def test_left_turn_is_left_and_not_uturn(self):
        kinds = {m[:3]: m[3] for m in self.moves(LEFT_TURN)}
        self.assertEqual(kinds[(4545270448, 4568983062, 7851505433)], "left")
        self.assertNotIn("uturn", kinds.values())

    def test_straight_road_has_no_movements(self):
        self.assertEqual(tb.movements_from_match(FIXTURE["response"], FIXTURE["points"]), [])

    def test_roundabout_is_not_a_uturn(self):
        response = clone(UTURN["response"])
        lon, lat = tb.match_chains(response, UTURN["points"])[0]["chain"][3][2][::-1]
        step = response["matchings"][0]["legs"][0]["steps"][0]
        step["maneuver"] = {"type": "roundabout", "location": [lon, lat], "modifier": "right"}
        self.assertEqual([m for m in self.moves(UTURN, response) if m[3] == "uturn"], [])

    def test_piece_that_ends_in_the_loop_is_not_counted(self):
        response = clone(UTURN["response"])
        annotation = response["matchings"][0]["legs"][0]["annotation"]
        for key in ("nodes", "distance", "duration"):
            annotation[key] = annotation[key][:6 if key == "nodes" else 5]
        self.assertEqual([m for m in self.moves(UTURN, response) if m[3] == "uturn"], [])

    def test_dead_end_return_is_a_uturn(self):
        response = clone(UTURN["response"])
        leg = response["matchings"][0]["legs"][0]
        leg["annotation"]["nodes"] = [1, 2, 3, 4, 3, 2, 1, 5]
        leg["annotation"]["distance"] = [100.0] * 7
        leg["annotation"]["duration"] = [10.0] * 7
        leg["steps"] = []
        line = [[69.30, 41.30], [69.30, 41.3009], [69.30, 41.3018], [69.30, 41.3027],
                [69.30, 41.3018], [69.30, 41.3009], [69.30, 41.30], [69.30, 41.2991]]
        response["matchings"][0]["geometry"]["coordinates"] = line
        response["matchings"][0]["legs"] = [leg]
        points = [UTURN["points"][0], UTURN["points"][1]]
        response["tracepoints"] = response["tracepoints"][:2]
        # без шагов узлы — не «перекрёстки», но возврат по тому же ребру — тупик
        moves = tb.movements_from_match(response, points)
        self.assertEqual([m[3] for m in moves], ["uturn"])
        self.assertEqual(moves[0][1], 4)


class MovementsStoreTest(unittest.TestCase):

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.path = os.path.join(self.dir, "traffic.db")
        self.conn = sqlite3.connect(self.path)
        tb.schema(self.conn)
        self.now = 1_794_300_000.0

    def tearDown(self):
        self.conn.close()
        for name in os.listdir(self.dir):
            os.unlink(os.path.join(self.dir, name))
        os.rmdir(self.dir)

    def piece(self, fixture=UTURN, now=None):
        self.conn.execute("INSERT INTO traffic_pieces(received, points, src, gen) VALUES(?, ?, 'abcd1234', 1)",
                          (now or self.now, json.dumps(fixture["points"])))
        self.conn.commit()

    def rows(self):
        return self.conn.execute("""SELECT day, from_node, via_node, to_node, kind, count, distinct_pieces
                                    FROM traffic_movements ORDER BY via_node, kind""").fetchall()

    def test_matched_pieces_become_daily_counters_and_raw_piece_is_gone(self):
        for _ in range(3):
            self.piece()
        tb.process(self.conn, self.now, matcher=lambda points: UTURN["response"])
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM traffic_pieces").fetchone()[0], 0)
        row = [r for r in self.rows() if r[4] == "uturn"]
        self.assertEqual(row, [(tb.day_number(self.now), 13637994379, UTURN_NODE, 1564799678, "uturn", 3, 3)])

    def test_piece_passing_a_triple_twice_is_two_moves_one_piece(self):
        flow = (1, 2, 3, "left", 10, 100)
        tb.count_movements(self.conn, [flow, flow], 7)
        tb.count_movements(self.conn, [flow], 7)
        self.assertEqual(self.conn.execute("SELECT count, distinct_pieces FROM traffic_movements").fetchall(),
                         [(3, 2)])

    def test_table_keeps_no_time_geometry_or_source(self):
        """Что НЕ должно лежать в таблице: время куска, его точки, источник."""
        self.piece()
        tb.process(self.conn, self.now, matcher=lambda points: UTURN["response"])
        columns = {row[1] for row in self.conn.execute("PRAGMA table_info(traffic_movements)")}
        self.assertEqual(columns, {"day", "from_node", "via_node", "to_node", "kind", "in_bearing",
                                   "out_bearing", "count", "distinct_pieces"})
        dump = json.dumps(self.conn.execute("SELECT * FROM traffic_movements").fetchall())
        for number in (self.now, int(self.now), UTURN["points"][0][0], UTURN["points"][0][1]):
            self.assertNotIn(str(number), dump)
        self.assertNotIn("abcd1234", dump)
        for row in self.rows():
            self.assertLess(row[0], 100000, "день, а не метка времени")

    def test_buckets_older_than_30_days_are_deleted(self):
        today = tb.day_number(self.now)
        for day in (today - 31, today - tb.MOVEMENTS_KEEP_DAYS, today - 29, today):
            tb.count_movements(self.conn, [(1, 2, 3, "through", 0, 0)], day)
        tb.prune(self.conn, self.now)
        days = sorted(row[0] for row in self.conn.execute("SELECT day FROM traffic_movements"))
        self.assertEqual(days, [today - 29, today])


class MovementsPayloadTest(unittest.TestCase):

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.conn = sqlite3.connect(os.path.join(self.dir, "traffic.db"))
        tb.schema(self.conn)
        self.now = 1_794_300_000.0
        self.today = tb.day_number(self.now)
        self.conn.executemany("INSERT INTO traffic_nodes(id, lat, lon) VALUES(?, ?, ?)",
                              [(2, 41.30, 69.28), (5, 41.31, 69.29)])

    def tearDown(self):
        self.conn.close()
        shutil.rmtree(self.dir, ignore_errors=True)

    def add(self, via, kind, pieces, days=1, u=1, w=3):
        for d in range(days):
            self.conn.execute("INSERT OR REPLACE INTO traffic_movements VALUES(?, ?, ?, ?, ?, 0, 90, ?, ?)",
                              (self.today - d, u, via, w, kind, pieces, pieces))
        self.conn.commit()

    def test_move_needs_three_pieces_and_node_carries_total_flow(self):
        self.add(2, "through", 10)
        self.add(2, "left", 2, w=4)
        payload = tb.movements_payload(self.conn, self.now)
        node = payload["nodes"][0]
        self.assertEqual([m["kind"] for m in node["moves"]], ["through"])
        self.assertEqual(node["flow"], 12)
        self.assertEqual(node["at"], [41.3, 69.28])
        self.add(5, "left", 2)
        self.assertEqual([n["node"] for n in tb.movements_payload(self.conn, self.now)["nodes"]], [2],
                         "узел без движения от 3 кусков не публикуется")

    def test_old_buckets_do_not_count(self):
        self.add(2, "through", 10)
        self.conn.execute("INSERT INTO traffic_movements VALUES(?, 1, 2, 9, 'right', 0, 0, 50, 50)",
                          (self.today - 40,))
        node = tb.movements_payload(self.conn, self.now)["nodes"][0]
        self.assertEqual(node["flow"], 10)

    def test_uturn_hint_from_five(self):
        self.add(2, "uturn", 4)
        self.add(5, "uturn", 5, days=1)
        hints = tb.movements_payload(self.conn, self.now)["hints"]
        self.assertEqual([(h["kind"], h["node"], h["count"]) for h in hints], [("uturn", 5, 5)])

    def test_payload_has_no_time_or_piece_fields(self):
        self.add(2, "through", 10)
        text = json.dumps(tb.movements_payload(self.conn, self.now))
        for word in ("received", "src", "device", "points", "track"):
            self.assertNotIn(word, text)

    def test_written_atomically_and_only_hourly(self):
        self.add(2, "through", 10)
        path = os.path.join(self.dir, "out", "movements.json")
        self.assertTrue(tb.movements_due(self.conn, self.now))
        tb.write_movements(self.conn, self.now, path)
        self.assertEqual(json.load(open(path, encoding="utf-8"))["v"], tb.MOVEMENTS_VERSION)
        self.assertFalse(tb.movements_due(self.conn, self.now + 600))
        self.assertTrue(tb.movements_due(self.conn, self.now + tb.MOVEMENTS_EVERY))

    def test_run_writes_the_file_only_when_a_path_is_given(self):
        path = os.path.join(self.dir, "m.json")
        out = os.path.join(self.dir, "now.json")
        kwargs = dict(matcher=lambda pts: FIXTURE["response"], out_path=out, typical_dir=self.dir,
                      profile_path=os.path.join(self.dir, "p.json"), demo_path=os.path.join(self.dir, "none"))
        tb.run(self.conn, self.now, **kwargs)
        self.assertFalse(os.path.exists(path))
        tb.run(self.conn, self.now, movements_path=path, **kwargs)
        self.assertTrue(os.path.exists(path))


class NoLeftHintTest(unittest.TestCase):
    """«Налево никто не поворачивает» — только где граф налево разрешает
    (запись выездов подхода) и поток от 200; «нет ветки» подсказки не даёт."""

    def setUp(self):
        from test_turn_hints import Crossing, NOW
        self.now = NOW
        self.dir = tempfile.mkdtemp()
        self.crossing = Crossing(os.path.join(self.dir, "traffic.db"))
        self.conn = self.crossing.conn

    def tearDown(self):
        self.conn.close()
        shutil.rmtree(self.dir, ignore_errors=True)

    def flow(self, days, per_day, kind="through", w=3):
        for d in range(days):
            for _ in range(per_day):
                tb.count_movements(self.conn, [(1, 2, w, kind, 0, 0)], tb.day_number(self.now - d * 86400))
        self.conn.commit()

    def no_left(self):
        return [h for h in tb.movements_payload(self.conn, self.now)["hints"] if h["kind"] == "no_left"]

    def test_hint_when_graph_allows_left_and_flow_is_big(self):
        self.crossing.straight(days=14, per_day=15)
        self.crossing.other_side()
        self.flow(14, 15)
        hints = self.no_left()
        self.assertEqual([(h["node"], h["from"], h["to"], h["flow"]) for h in hints], [(2, 1, 5, 210)])

    def test_no_hint_on_small_flow(self):
        self.crossing.straight(days=14, per_day=15)
        self.crossing.other_side()
        self.flow(14, 10)
        self.assertEqual(self.no_left(), [])

    def test_no_hint_when_someone_turns_left(self):
        self.crossing.straight(days=14, per_day=15)
        self.crossing.other_side()
        self.flow(14, 15)
        self.flow(2, 1, kind="left", w=5)
        self.assertEqual(self.no_left(), [])

    def test_no_hint_when_graph_has_no_left_branch(self):
        """Ветки нет (въезд налево граф не разрешает) — «никто не едет» не про это."""
        from test_turn_hints import EXITS
        closed = tuple((b, a, False) if a == -90 else (b, a, ok) for b, a, ok in EXITS)
        self.crossing.straight(days=14, per_day=15, exits=closed)
        self.crossing.other_side()
        self.flow(14, 15)
        self.assertEqual(self.no_left(), [])


# --- Плотность проездов и подсказки по оси дороги (этап 7.6) ------------------------

LAT0, LON0 = 41.3, 69.2
KX = 111320.0 * math.cos(math.radians(LAT0))


def ll(x, y):
    """Метры от точки отсчёта → (lat, lon)."""
    return (LAT0 + y / 111320.0, LON0 + x / KX)


def track(x0, x1, y=0.0, step=12.0, t0=0.0):
    """Кусок: точки вдоль оси x с шагом step метров, скорость 12 м/с."""
    step = abs(step) if x1 >= x0 else -abs(step)
    n = int(abs(x1 - x0) // abs(step))
    return [[*ll(x0 + i * step, y), t0 + i * abs(step) / 12.0, 40] for i in range(n + 1)]


OK_MATCH = {"code": "Ok", "matchings": [{"confidence": 0.9, "legs": [], "geometry": {"coordinates": []}}],
            "tracepoints": []}


def corridor(x0, x1, y, weight, half=2.0):
    cells, x = {}, x0
    while x <= x1 + 1e-9:
        yy = y - half
        while yy <= y + half + 1e-9:
            cells[tb.density_cell(*ll(x, yy))] = weight
            yy += 1.0
        x += 1.0
    return cells


def kinds(hints, kind):
    return [h for h in hints if h["kind"] == kind]


class RasterTest(unittest.TestCase):
    def connected(self, cells):
        cells = set(cells)
        start = next(iter(cells))
        seen, todo = {start}, [start]
        while todo:
            iy, ix = todo.pop()
            for dy in (-1, 0, 1):
                for dx in (-1, 0, 1):
                    n = (iy + dy, ix + dx)
                    if n in cells and n not in seen:
                        seen.add(n)
                        todo.append(n)
        return seen == cells

    def test_sparse_points_leave_no_holes(self):
        for points in (track(0, 600, step=60), [[*ll(i * 40, i * 40), i * 6, 60] for i in range(12)]):
            cells = tb.raster_cells(points)
            self.assertTrue(self.connected(cells), "между редкими точками клетки идут сплошной цепочкой")
        self.assertGreaterEqual(len(tb.raster_cells(track(0, 600, step=60))), 600 / 2.2)

    def test_cell_formula_is_about_two_metres(self):
        a, b = tb.density_cell(*ll(0, 0)), tb.density_cell(*ll(2.0, 0))
        self.assertEqual((b[0] - a[0], abs(b[1] - a[1])), (0, 1))
        lat, lon = tb.cell_center(tb.density_cell(41.31234, 69.27654))
        self.assertLess(abs(lat - 41.31234), tb.DENSITY_DLAT)
        self.assertLess(abs(lon - 69.27654), tb.DENSITY_DLON)

    def test_gps_jump_and_signal_loss_are_not_drawn(self):
        points = track(0, 120, step=12) + track(5000, 5120, step=12, t0=12)
        cells = tb.raster_cells(points)
        self.assertLess(len(cells), 2 * 120 / 2 + 10, "5 км прыжка в клетки не превращается")
        self.assertTrue(all(tb.density_cell(*ll(x, 0))[1] != c[1] for c in [(0, 0)] for x in (2500,)))

    def test_standing_is_one_entry_a_loop_is_two(self):
        stand = [[*ll(0, 0), t, 0] for t in range(30)]
        self.assertEqual(sorted(tb.raster_cells(stand).values()), [1])
        loop = track(0, 60, step=6) + track(60, 0, step=-6, t0=20)
        counts = tb.raster_cells(loop)
        self.assertEqual(max(counts.values()), 2)


class DensityStorageTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.conn = sqlite3.connect(os.path.join(self.dir, "traffic.db"))
        tb.schema(self.conn)
        self.now = 1_800_000_000.0

    def tearDown(self):
        self.conn.close()
        shutil.rmtree(self.dir, ignore_errors=True)

    def piece(self, points, now=None):
        self.conn.execute("INSERT INTO traffic_pieces(received, points, src, gen) VALUES(?, ?, 'abcd1234', 1)",
                          (now or self.now, json.dumps(points)))
        self.conn.commit()

    def run_process(self, response=OK_MATCH):
        tb.process(self.conn, self.now, matcher=lambda pts: response)

    def test_matched_pieces_add_cells_per_day_and_raw_piece_is_gone(self):
        for _ in range(3):
            self.piece(track(0, 300))
        self.run_process()
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM traffic_pieces").fetchone()[0], 0)
        rows = self.conn.execute("SELECT day, count, distinct_pieces FROM traffic_density").fetchall()
        self.assertGreater(len(rows), 120)
        self.assertEqual({r[0] for r in rows}, {tb.day_number(self.now)})
        self.assertEqual({r[2] for r in rows}, {3})

    def test_low_confidence_or_no_match_adds_nothing(self):
        self.piece(track(0, 300))
        self.run_process({"code": "Ok", "matchings": [{"confidence": 0.02}], "tracepoints": []})
        self.piece(track(0, 300))
        self.run_process({"code": "NoMatch", "matchings": []})
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM traffic_density").fetchone()[0], 0)

    def test_table_has_no_time_order_or_source(self):
        self.piece(track(0, 300))
        self.run_process()
        columns = [row[1] for row in self.conn.execute("PRAGMA table_info(traffic_density)")]
        self.assertEqual(set(columns), {"tile", "day", "iy", "ix", "count", "distinct_pieces"})
        dump = json.dumps(self.conn.execute("SELECT * FROM traffic_density").fetchall())
        self.assertNotIn(str(int(self.now)), dump)
        self.assertNotIn("abcd1234", dump)
        # порядка нет: ключ строки — клетка, и ничто не говорит, что за чем шло
        rows = self.conn.execute("SELECT iy, ix FROM traffic_density").fetchall()
        self.assertEqual(len(rows), len(set(rows)))

    def test_old_days_are_pruned_once_a_day(self):
        today = tb.day_number(self.now)
        for day in (today - 31, today - tb.DENSITY_KEEP_DAYS, today - 29, today):
            tb.count_density(self.conn, {(100, 100): 1}, day)
        tb.prune(self.conn, self.now)
        days = sorted(r[0] for r in self.conn.execute("SELECT day FROM traffic_density"))
        self.assertEqual(days, [today - 29, today])
        tb.count_density(self.conn, {(100, 100): 1}, today - 40)
        tb.prune(self.conn, self.now + 600)
        self.assertEqual(self.conn.execute("SELECT COUNT(*) FROM traffic_density").fetchone()[0], 3,
                         "уборка раз в сутки, не на каждом прогоне")
        tb.prune(self.conn, self.now + tb.DENSITY_PRUNE_EVERY)
        self.assertEqual([r[0] for r in self.conn.execute("SELECT day FROM traffic_density")], [today],
                         "через сутки граница сдвинулась: остался только сегодняшний день")

    def test_row_ceiling_drops_the_oldest_day(self):
        today = tb.day_number(self.now)
        for day in (today - 2, today - 1, today):
            tb.count_density(self.conn, {(i, 5): 1 for i in range(10)}, day)
        with mock.patch.object(tb, "DENSITY_MAX_ROWS", 25):
            tb.prune(self.conn, self.now)
        self.assertEqual(sorted({r[0] for r in self.conn.execute("SELECT day FROM traffic_density")}),
                         [today - 1, today])

    def test_tiles_publish_only_cells_with_five_pieces(self):
        for n in range(6):
            self.piece(track(0, 120), now=self.now)
        for n in range(3):
            self.piece(track(0, 120, y=200))
        self.run_process()
        out = os.path.join(self.dir, "density")
        self.assertGreaterEqual(tb.write_density_tiles(self.conn, self.now, out), 1)
        index = json.load(open(os.path.join(out, "index.json"), encoding="utf-8"))
        total = 0
        for x, y, n, top in index["tiles"]:
            tile = json.load(open(os.path.join(out, f"{x}_{y}.json"), encoding="utf-8"))
            self.assertEqual((tile["z"], tile["min_pieces"]), (15, 5))
            iy0, ix0 = tile["base"]
            for dy, dx, w in tile["cells"]:
                self.assertGreaterEqual(w, 5)
                lat, lon = (iy0 + dy + 0.5) * tile["cell"]["dlat"], (ix0 + dx + 0.5) * tile["cell"]["dlon"]
                self.assertEqual(tb.slippy_tile(lat, lon), (x, y))
                self.assertLess(abs(lat - LAT0), 0.001)
            total += n
        self.assertGreater(total, 40)
        # семь километров к северу: три куска — ниже порога, плитки нет
        self.assertTrue(all(abs(tile[1] - index["tiles"][0][1]) < 3 for tile in index["tiles"]))

    def test_unchanged_tile_is_not_rewritten_and_stale_files_go(self):
        for _ in range(6):
            self.piece(track(0, 120))
        self.run_process()
        out = os.path.join(self.dir, "density")
        tb.write_density_tiles(self.conn, self.now, out)
        x, y = json.load(open(os.path.join(out, "index.json")))["tiles"][0][:2]
        path = os.path.join(out, f"{x}_{y}.json")
        before = os.stat(path).st_mtime_ns
        open(os.path.join(out, "9_9.json"), "w").write("{}")
        tb.write_density_tiles(self.conn, self.now + 60, out)
        self.assertEqual(os.stat(path).st_mtime_ns, before)
        self.assertFalse(os.path.exists(os.path.join(out, "9_9.json")))


class DensityHintsTest(unittest.TestCase):
    ROAD = [(4, 0, [ll(0, 0), ll(300, 0)])]

    def test_road_shifted_by_six_metres_is_found(self):
        hints = tb.density_hints(corridor(0, 300, 6, 20), self.ROAD)
        shifted = kinds(hints, "shifted")
        self.assertEqual(len(shifted), 1)
        hint = shifted[0]
        self.assertAlmostEqual(abs(hint["offset_m"]), 6, delta=1.0)
        self.assertGreater(hint["offset_m"], 0, "коридор слева по ходу линии")
        self.assertGreaterEqual(hint["length_m"], 250)
        self.assertEqual(hint["pieces"], 20)
        for lat, lon in hint["line"]:
            self.assertAlmostEqual((lat - LAT0) * 111320.0, 6, delta=1.5)
        self.assertEqual(kinds(hints, "no_road"), [], "дорога в 6 м — это смещение, а не «дороги нет»")

    def test_shift_to_the_right_has_negative_offset(self):
        shifted = kinds(tb.density_hints(corridor(0, 300, -5, 20), self.ROAD), "shifted")
        self.assertLess(shifted[0]["offset_m"], 0)

    def test_straight_aligned_road_gives_no_hints(self):
        self.assertEqual(tb.density_hints(corridor(0, 300, 0, 20), self.ROAD), [])

    def test_small_shift_and_short_stretch_are_not_hints(self):
        self.assertEqual(kinds(tb.density_hints(corridor(0, 300, 3, 20), self.ROAD), "shifted"), [])
        self.assertEqual(kinds(tb.density_hints(corridor(0, 40, 6, 20), self.ROAD), "shifted"), [])

    def test_wide_road_with_both_directions_is_not_shifted(self):
        cells = {**corridor(0, 300, 5, 20), **corridor(0, 300, -5, 20)}
        self.assertEqual(kinds(tb.density_hints(cells, self.ROAD), "shifted"), [])

    def test_divided_carriageways_each_keep_their_own_traffic(self):
        roads = [(3, 0, [ll(0, 0), ll(300, 0)]), (3, 0, [ll(300, 12), ll(0, 12)])]
        cells = {**corridor(0, 300, 0, 20), **corridor(0, 300, 12, 20)}
        self.assertEqual(tb.density_hints(cells, roads), [])

    def test_corridor_without_a_road_is_found(self):
        roads = [(4, 0, [ll(0, 100), ll(300, 100)])]
        hints = tb.density_hints(corridor(0, 200, 0, 15, half=0), roads)
        self.assertEqual([h["kind"] for h in hints], ["no_road"])
        hint = hints[0]
        self.assertGreaterEqual(hint["length_m"], 180)
        self.assertEqual(hint["pieces"], 15)
        self.assertAlmostEqual(hint["at"][1], ll(100, 0)[1], delta=0.0003)
        self.assertGreater(len(hint["line"]), 5)

    def test_short_corridor_or_blob_without_a_road_is_not_a_hint(self):
        roads = [(4, 0, [ll(0, 100), ll(300, 100)])]
        self.assertEqual(tb.density_hints(corridor(0, 40, 0, 15), roads), [], "короче 60 м")
        blob = {}
        for y in range(0, 60, 2):
            blob.update(corridor(0, 120, y, 15, half=0.5))
        self.assertEqual(tb.density_hints(blob, roads), [], "площадка, а не коридор")

    def test_road_within_fifteen_metres_closes_the_no_road_hint(self):
        roads = [(4, 0, [ll(0, 12), ll(300, 12)])]
        self.assertEqual(kinds(tb.density_hints(corridor(0, 200, 0, 15), roads), "no_road"), [])

    LONG = [(4, 0, [ll(0, 0), ll(1000, 0)])]

    def flow(self, *spans, weight=20):
        cells = {}
        for a, b in spans:
            cells.update(corridor(a, b, 0, weight))
        return cells

    def test_quiet_stretch_between_busy_neighbours_is_found(self):
        hints = tb.density_hints(self.flow((0, 300), (700, 1000)), self.LONG)
        quiet = kinds(hints, "no_traffic")
        self.assertEqual(len(quiet), 1)
        self.assertTrue(350 <= quiet[0]["length_m"] <= 420)
        self.assertEqual(quiet[0]["pieces"], 20)
        self.assertEqual(quiet[0]["road_class"], 4)
        self.assertAlmostEqual(quiet[0]["at"][1], ll(500, 0)[1], delta=0.0006)

    def test_dead_end_minor_class_tunnel_and_unknown_are_not_quiet(self):
        busy_one_side = self.flow((0, 300))
        self.assertEqual(kinds(tb.density_hints(busy_one_side, self.LONG), "no_traffic"), [], "конец дороги")
        both = self.flow((0, 300), (700, 1000))
        residential = [(6, 0, self.LONG[0][2])]
        self.assertEqual(kinds(tb.density_hints(both, residential), "no_traffic"), [], "класс 6")
        tunnel = [(4, 4, self.LONG[0][2])]
        self.assertEqual(kinds(tb.density_hints(both, tunnel), "no_traffic"), [], "тоннель: GPS нет")
        cut = (LAT0 - 1, LON0 - 1, LAT0 + 1, ll(500, 0)[1])
        self.assertEqual(kinds(tb.density_hints(both, self.LONG, known=cut), "no_traffic"), [],
                         "за краем загруженной области «пусто» не значит ничего")

    def test_thin_traffic_in_the_gap_is_not_silence(self):
        cells = self.flow((0, 300), (700, 1000))
        cells.update(corridor(480, 520, 0, 1))
        self.assertEqual(kinds(tb.density_hints(cells, self.LONG), "no_traffic"), [])

    def test_emit_box_keeps_hints_of_neighbouring_tiles_apart(self):
        cells = corridor(0, 300, 6, 20)
        away = (LAT0 + 1, LON0, LAT0 + 2, LON0 + 1)
        self.assertEqual(tb.density_hints(cells, self.ROAD, emit=away), [])


def road2_numbers(points):
    la, lo = round(points[0][0] * 1e5), round(points[0][1] * 1e5)
    out = [la, lo]
    for lat, lon in points[1:]:
        nla, nlo = round(lat * 1e5), round(lon * 1e5)
        out += [nla - la, nlo - lo]
        la, lo = nla, nlo
    return out


class DensityPublishTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.conn = sqlite3.connect(os.path.join(self.dir, "traffic.db"))
        tb.schema(self.conn)
        self.now = 1_800_000_000.0

    def tearDown(self):
        self.conn.close()
        shutil.rmtree(self.dir, ignore_errors=True)

    def fill(self, y, pieces, x1=300):
        day = tb.day_number(self.now)
        for _ in range(pieces):
            tb.count_density(self.conn, tb.raster_cells(track(0, x1, y=y, step=8)), day)
        self.conn.commit()

    def roads(self, points):
        row, col = tb.road_tile_of(*points[0])
        os.makedirs(os.path.join(self.dir, "roads"), exist_ok=True)
        with open(os.path.join(self.dir, "roads", f"road2_{row}_{col}_s.json"), "w") as f:
            json.dump({"version": 2, "roads": [[4, 0, road2_numbers(points)]]}, f)
        return os.path.join(self.dir, "roads")

    def test_road2_reader_decodes_delta_format(self):
        pts = [ll(0, 0), ll(150, 20), ll(300, 20)]
        directory = self.roads(pts)
        row, col = tb.road_tile_of(*pts[0])
        (cls, flags, got), = tb.read_road_tile(row, col, directory)
        self.assertEqual((cls, flags, len(got)), (4, 0, 3))
        for a, b in zip(pts, got):
            self.assertLess(meters(a, b), 1.0)

    def test_density_files_end_to_end(self):
        self.fill(y=6.0, pieces=10)
        directory = self.roads([ll(0, 0), ll(300, 0)])
        out, hints = os.path.join(self.dir, "density"), os.path.join(self.dir, "density_hints.json")
        tiles, count = tb.write_density(self.conn, self.now, out, hints, directory)
        self.assertGreaterEqual(tiles, 1)
        data = json.load(open(hints, encoding="utf-8"))
        self.assertTrue(data["complete"])
        self.assertEqual(count, len(data["hints"]))
        shifted = kinds(data["hints"], "shifted")
        self.assertEqual(len(shifted), 1)
        self.assertAlmostEqual(abs(shifted[0]["offset_m"]), 6, delta=1.5)
        text = json.dumps(data)
        for word in ("received", "src", "device", "points", "track", "piece_id"):
            self.assertNotIn(word, text)
        self.assertFalse(tb.density_due(self.conn, self.now + 60))
        self.assertTrue(tb.density_due(self.conn, self.now + tb.DENSITY_EVERY))

    def test_run_writes_density_only_when_a_directory_is_given(self):
        self.fill(y=0.0, pieces=6)
        out = os.path.join(self.dir, "density")
        kwargs = dict(matcher=lambda pts: FIXTURE["response"], out_path=os.path.join(self.dir, "now.json"),
                      typical_dir=self.dir, profile_path=os.path.join(self.dir, "p.json"),
                      demo_path=os.path.join(self.dir, "none"))
        tb.run(self.conn, self.now, **kwargs)
        self.assertFalse(os.path.exists(out))
        tb.run(self.conn, self.now, density_dir=out, density_hints_path=os.path.join(self.dir, "h.json"),
               roads_dir=os.path.join(self.dir, "no_roads"), **kwargs)
        self.assertTrue(os.path.exists(os.path.join(out, "index.json")))
        self.assertTrue(os.path.exists(os.path.join(self.dir, "h.json")))

    def test_budget_exhaustion_marks_hints_incomplete(self):
        self.fill(y=6.0, pieces=10)
        ticks = iter(range(0, 1000, 100))
        hints, complete = tb.build_density_hints(self.conn, self.now, read_roads=lambda r, c: [],
                                                 budget=50, clock=lambda: next(ticks))
        self.assertFalse(complete)
        self.assertEqual(hints, [])

    def test_paths_default_to_the_documented_places(self):
        self.assertTrue(tb.DENSITY_DIR.endswith("/density/") or "RADARMAP_DENSITY_DIR" in os.environ)


if __name__ == "__main__":
    unittest.main()
