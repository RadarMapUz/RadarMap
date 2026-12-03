#!/usr/bin/env python3
"""Тесты эталона на синтетике: координаты возле (0,5; 0,5) — заведомо не Узбекистан."""
import json
import math
import os
import tempfile
import unittest

import analysis as A
import bench
import osrm
import parse_gpx
from geo import PolyIndex, Plane, haversine

M_DEG = 1 / 111195.0  # градус широты ≈ 111,2 км


def line(n, step_m=10.0, dt=1.0, v=None, lat0=0.5, lon0=0.5, t0=1_700_000_000):
    """Едем на север по меридиану: n точек через step_m метров и dt секунд."""
    v = step_m / dt if v is None else v
    return [(t0 + i * dt, lat0 + i * step_m * M_DEG, lon0, v) for i in range(n)]


GPX = """<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1" creator="RadarMap" xmlns="http://www.topografix.com/GPX/1/1">
<wpt lat="0.5" lon="0.5"><time>2026-10-06T04:10:18Z</time><name>камера 1, 33 км/ч</name></wpt>
<trk><name>RadarMap 1</name><trkseg>
<trkpt lat="0.50000" lon="0.5"><time>2026-10-06T04:00:00Z</time><extensions><speed>5.00</speed></extensions></trkpt>
<trkpt lat="0.50005" lon="0.5"><time>2026-10-06T04:00:01Z</time><extensions><speed>5.00</speed></extensions></trkpt>
<trkpt lat="0.50005" lon="0.5"><time>2026-10-06T04:00:01Z</time><extensions><speed>5.00</speed></extensions></trkpt>
<trkpt lat="0.60000" lon="0.5"><time>2026-10-06T04:00:02Z</time><extensions><speed>5.00</speed></extensions></trkpt>
<trkpt lat="0.50010" lon="0.5"><time>2026-10-06T04:00:03Z</time><extensions><speed>5.00</speed></extensions></trkpt>
</trkseg></trk>
</gpx>
"""


class ParseTests(unittest.TestCase):
    def test_parse_and_clean(self):
        with tempfile.NamedTemporaryFile('w', suffix='.gpx', delete=False) as f:
            f.write(GPX)
        try:
            trips, wpts = parse_gpx.load(f.name)
        finally:
            os.unlink(f.name)
        self.assertEqual(len(wpts), 1)
        self.assertEqual(len(trips), 1)
        tr = trips[0]
        self.assertEqual(tr['raw_n'], 5)
        self.assertEqual(tr['clean'], {'dup_time': 1, 'jump': 1})
        self.assertEqual(len(tr['points']), 3)
        self.assertEqual(tr['points'][0][3], 5.0)

    def test_jump_reset_after_long_run(self):
        # первая точка — выброс: после RESET_AFTER отказов принимаем новую опору
        pts = [(0, 0.9, 0.5, 5)] + [(i, 0.5 + i * 5 * M_DEG, 0.5, 5) for i in range(1, 10)]
        out, st = parse_gpx.clean(pts)
        self.assertEqual(st['jump'], 3)
        self.assertEqual(len(out), 1 + 9 - 3)


class TripCoreTests(unittest.TestCase):
    def test_times_and_long_stop(self):
        stand = [(0 + i, 0.5, 0.5, 0.0) for i in range(30)]          # стоим 30 с до старта
        drive = line(100, t0=30)                                     # 100 с по 10 м/с
        last = drive[-1]
        stop = [(last[0] + 1 + i, last[1], last[2], 0.0) for i in range(400)]  # 400 с
        drive2 = line(60, lat0=last[1] + 10 * M_DEG, t0=stop[-1][0] + 1)
        tail = [(drive2[-1][0] + 1 + i, drive2[-1][1], 0.5, 0.0) for i in range(50)]
        c = A.trip_core(stand + drive + stop + drive2 + tail)
        self.assertEqual(c['long_stops'], 1)
        self.assertAlmostEqual(c['t_full'], drive2[-1][0] - 30)
        self.assertAlmostEqual(c['t_drive'], c['t_full'] - 400, delta=1)
        self.assertAlmostEqual(c['length_m'], 1600, delta=15)
        self.assertAlmostEqual(c['t_move'], 160, delta=2)

    def test_day_part_uses_tashkent_time(self):
        t = 1_700_000_000 - (1_700_000_000 % 86400) + 3 * 3600   # 03:00 UTC = 08:00 Ташкент
        self.assertEqual(A.day_part(t), 'утро')
        self.assertEqual(A.local_hour(t), 8)

    def test_thin_and_chunks(self):
        pts = line(300)
        pts += [(pts[-1][0] + i, pts[-1][1], 0.5, 0.0) for i in range(1, 120)]
        th = A.thin(pts, 0, len(pts) - 1)
        dts = [b[0] - a[0] for a, b in zip(th, th[1:])]
        self.assertTrue(all(d >= 5 for d in dts[:-1]))
        self.assertIs(th[-1], pts[-1])
        standing = [p for p in th if p[3] == 0.0]
        self.assertLessEqual(len(standing), 5)
        ch = A.chunks(list(range(250)), 100)
        self.assertEqual([len(c) for c in ch], [100, 100, 52])
        self.assertEqual(ch[0][-1], ch[1][0])


class GeometryTests(unittest.TestCase):
    def test_signed_lateral(self):
        plane = Plane(0.5, 0.5)
        ix = PolyIndex(plane, [(0.5, 0.5), (0.51, 0.5)])
        d, s, seg, _ = ix.nearest(0.505, 0.5 + 8 * M_DEG, 50)   # 8 м к востоку = справа
        self.assertAlmostEqual(d, 8, delta=0.1)
        self.assertEqual(s, 1)
        self.assertIsNone(ix.nearest(0.505, 0.5 + 80 * M_DEG, 50))
        self.assertAlmostEqual(ix.seg_bearing(0), 0, delta=0.01)

    def test_coverage_and_divergence(self):
        route = [(0.5, 0.5), (0.5 + 3000 * M_DEG, 0.5)]
        # проехали то же, но с 1200 по 1600 м — по параллельной улице в 60 м
        driven = [[(0.5, 0.5), (0.5 + 1200 * M_DEG, 0.5)],
                  [(0.5 + 1200 * M_DEG, 0.5 + 60 * M_DEG), (0.5 + 1600 * M_DEG, 0.5 + 60 * M_DEG)],
                  [(0.5 + 1600 * M_DEG, 0.5), (0.5 + 3000 * M_DEG, 0.5)]]
        samp = A.coverage(route, driven)
        self.assertAlmostEqual(A.share(samp), 1 - 400 / 3000, delta=0.02)
        div = A.divergences(samp)
        self.assertEqual(len(div), 1)
        self.assertAlmostEqual(div[0][0], 1230, delta=15)
        self.assertAlmostEqual(div[0][1] - div[0][0], 345, delta=20)
        # расхождение у самого начала отбрасывается вместе с первыми 500 м
        early = [[(0.5 + 400 * M_DEG, 0.5), (0.5 + 3000 * M_DEG, 0.5)]]
        self.assertEqual(A.divergences(A.coverage(route, early)), [])


class NoiseTests(unittest.TestCase):
    def test_noise_samples(self):
        poly = [(0.5, 0.5), (0.5 + 2000 * M_DEG, 0.5)]
        pts = [(t, lat, 0.5 + (4 if i % 2 else -4) * M_DEG, 10.0)
               for i, (t, lat, _, _) in enumerate(line(100))]
        smp, far = A.noise_samples(pts, poly)
        self.assertEqual(far, 0)
        self.assertEqual(len(smp), 100)
        self.assertTrue(all(abs(abs(d) - 4) < 0.1 for _, d, _ in smp))
        self.assertAlmostEqual(sum(d for _, d, _ in smp), 0, delta=1)
        courses = [c for _, _, c in smp if c is not None]
        self.assertTrue(courses)
        self.assertTrue(all(abs(c) < 1 for c in courses))
        self.assertEqual(A.bucket_name(36.0), '30-60')
        self.assertEqual(A.bucket_name(95.0), '60+')

    def test_histogram_and_quantile(self):
        self.assertEqual(A.histogram([0, 1, 5, 100], [0, 2, 10]), [2, 1, 1])
        self.assertAlmostEqual(A.quantile([1, 2, 3, 4], 0.5), 2.5)


class ArrivalTests(unittest.TestCase):
    def test_stop_near_end_counts(self):
        a = line(100)                                               # 1 км
        p = a[-1]
        jam = [(p[0] + 1 + i, p[1], 0.5, 0.0) for i in range(120)]  # 120 с стоим
        b = line(20, lat0=p[1] + 10 * M_DEG, t0=jam[-1][0] + 1)     # ещё 200 м
        q = b[-1]
        park = [(q[0] + 1 + i, q[1], 0.5, 0.0) for i in range(45)]
        r = A.arrival(a + jam + b + park)
        self.assertAlmostEqual(r['tail_s'], 45, delta=1)
        self.assertLess(r['tail_m'], 1)
        self.assertEqual(len(r['near_stops'][90]), 1)
        self.assertEqual(r['near_stops'][180], [])
        s = r['near_stops'][90][0]
        self.assertAlmostEqual(s['dist_m'], 200, delta=12)
        self.assertAlmostEqual(s['path_left_m'], 200, delta=12)

    def test_far_stop_ignored(self):
        a = line(100)
        p = a[-1]
        jam = [(p[0] + 1 + i, p[1], 0.5, 0.0) for i in range(120)]
        b = line(60, lat0=p[1] + 10 * M_DEG, t0=jam[-1][0] + 1)      # 600 м после стоянки
        self.assertEqual(A.arrival(a + jam + b)['near_stops'][90], [])


class WaldTests(unittest.TestCase):
    def test_bounds(self):
        Ab, Bb = A.wald_bounds(0.01, 0.05)
        self.assertAlmostEqual(Ab, math.log(0.95 / 0.01))
        self.assertAlmostEqual(Bb, math.log(0.05 / 0.99))

    def test_sprt_decides(self):
        Ab, Bb = A.wald_bounds(0.01, 0.05)
        on = [A.llr_shift(d, 8, 30, 3) for d in [2, -5, 7, 1, -3] * 20]
        alarms, accepts = A.run_sprt(on, Ab, Bb)
        self.assertEqual(alarms, [])
        self.assertGreater(accepts, 0)
        off = [A.llr_shift(30 + d, 8, 30, 3) for d in [2, -5, 7, 1, -3]]
        self.assertEqual(A.first_alarm(off, Ab, Bb), 2)    # обрезка 3: не меньше двух фиксов
        n0, n1 = A.expected_n(-2.0, 2.0, 0.01, 0.05)
        self.assertGreater(n0, 0)
        self.assertGreater(n1, 0)


class ClientTests(unittest.TestCase):
    def test_cache_and_budget(self):
        calls = []

        def fake(url):
            calls.append(url)
            return {'code': 'Ok', 'routes': []}

        with tempfile.TemporaryDirectory() as d:
            c = osrm.Client(d, max_requests=1, fetch=fake, sleep=lambda s: None)
            c.route((0.5, 0.5), (0.6, 0.6))
            c.route((0.5, 0.5), (0.6, 0.6))
            self.assertEqual(len(calls), 1)
            with self.assertRaises(osrm.Budget):
                c.route((0.5, 0.5), (0.7, 0.7))
            self.assertIn('0.500000,0.500000;0.600000,0.600000', calls[0])


class MatchingsTests(unittest.TestCase):
    def test_legs_follow_tracepoints(self):
        chunk = line(4, dt=5)
        resp = {'code': 'Ok', 'tracepoints': [
            {'matchings_index': 0, 'waypoint_index': 0}, None,
            {'matchings_index': 0, 'waypoint_index': 1},
            {'matchings_index': 0, 'waypoint_index': 2}],
            'matchings': [{'confidence': 0.9, 'geometry': {'coordinates': [[0.5, 0.5], [0.5, 0.6]]},
                           'legs': [{'distance': 1, 'duration': 2}, {'distance': 3, 'duration': 4}]}]}
        ms = bench.matchings(resp, chunk)
        self.assertEqual(len(ms), 1)
        geom, legs, conf = ms[0]
        self.assertEqual(geom[1], (0.6, 0.5))
        self.assertEqual([(a - chunk[0][0], b - chunk[0][0]) for a, b, _ in legs], [(0, 10), (10, 15)])


class ClassifyTests(unittest.TestCase):
    def setUp(self):
        self.coords = [(0.5 + i * 100 * M_DEG, 0.5) for i in range(30)]
        self.nodes = list(range(1000, 1030))
        self.ann = {'distance': [100.0] * 29}
        self.osm = {'pairs': {f'{1000 + i}-{1001 + i}': 'primary' for i in range(29)},
                    'node_classes': {str(1000 + i): ['primary'] for i in range(30)},
                    '_signals': {1012}}

    def step(self, i, typ, mod):
        lat, lon = self.coords[i]
        return {'maneuver': {'location': [lon, lat], 'type': typ, 'modifier': mod}}

    def test_left_without_signal_and_uturn(self):
        steps = [self.step(10, 'turn', 'left'), self.step(12, 'turn', 'left')]
        t, f = bench.classify(self.coords, steps, self.nodes, self.ann, 9, 14, self.osm)
        self.assertEqual(t, 'левый через главную без светофора')
        self.assertIn('левый поворот', f)            # 12-й узел — со светофором
        steps.append(self.step(13, 'continue', 'uturn'))
        t, _ = bench.classify(self.coords, steps, self.nodes, self.ann, 9, 14, self.osm)
        self.assertEqual(t, 'разворот')
        t, _ = bench.classify(self.coords, [], self.nodes, self.ann, 9, 14, self.osm)
        self.assertEqual(t, 'выбор коридора')

    def test_minor_share(self):
        for i in range(9, 14):
            self.osm['pairs'][f'{1000 + i}-{1001 + i}'] = 'residential'
        t, _ = bench.classify(self.coords, [], self.nodes, self.ann, 9, 20, self.osm)
        self.assertEqual(t, 'дворовый срез')

    def test_rate_count_splits_by_hit(self):
        samp = A.coverage(self.coords, [self.coords[:15]])
        rates = {'km': {True: 0.0, False: 0.0}, 'uturn': {True: 0, False: 0},
                 'left_major_nosignal': {True: 0, False: 0}}
        steps = [self.step(8, 'continue', 'uturn'), self.step(20, 'continue', 'uturn'),
                 self.step(22, 'turn', 'left')]
        bench.rate_count(self.coords, steps, self.nodes, samp, self.osm, rates)
        self.assertEqual(rates['uturn'], {True: 1, False: 1})
        self.assertEqual(rates['left_major_nosignal'], {True: 0, False: 1})
        self.assertGreater(rates['km'][False], 0.5)


class SprtOnSequencesTests(unittest.TestCase):
    def test_wald_and_legacy(self):
        seq = [(40.0, (3 if i % 2 else -3)) for i in range(400)]
        w = bench.wald([seq], configs=((6, 40, 2.0, 10),), offsets=(30,))
        row = w['configs'][0]
        self.assertEqual(row['false_alarms'], 0)
        self.assertEqual(row['detect']['30']['median_fixes'], 3.0)
        lr = bench.legacy_rule([seq + [(40.0, 60)] * 4], 50, 4)
        self.assertEqual(lr['false_alarms'], 1)


class SignalStopsTests(unittest.TestCase):
    def test_stop_attributed_to_signal(self):
        a = line(50)                                   # 500 м, стоим у светофора на 500 м
        p = a[-1]
        wait = [(p[0] + 1 + i, p[1], 0.5, 0.0) for i in range(30)]
        b = line(50, lat0=p[1] + 10 * M_DEG, t0=wait[-1][0] + 1)
        q_ = b[-1]
        jam = [(q_[0] + 1 + i, q_[1], 0.5, 0.0) for i in range(20)]   # пробка без светофора
        c = line(30, lat0=q_[1] + 10 * M_DEG, t0=jam[-1][0] + 1)
        pts = a + wait + b + jam + c
        plan = [{'core': A.trip_core(pts), 'points': pts, 'match': [None]}]
        osm = {'signal_coords': {'1': (p[1] + 20 * M_DEG, 0.5)}}
        r = bench.stops_at_signals(plan, osm, signal_passes=1)
        self.assertAlmostEqual(r['stood_at_signals_share'], 31 / 52, delta=0.03)
        self.assertAlmostEqual(r['wait_per_signal_pass_s'], 31, delta=1)


if __name__ == '__main__':
    unittest.main()
