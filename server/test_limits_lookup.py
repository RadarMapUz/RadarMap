#!/usr/bin/env python3
"""Лимит в точке для панели: ответ обязан совпасть с тем, что скажет приложение.

Перекрёсток двух улиц — главный случай: щелчок у пересечения без азимута даёт
любую из них, а с азимутом — только ту, по которой едут.
"""
import json
import os
import tempfile
import unittest

import limits_lookup as ll

LAT, LON = 41.0, 69.0

# Улица на восток (60) и поперёк неё на север (80), пересекаются в (LAT, LON).
EAST = [60, 3, [LAT, LON - 0.002, LAT, LON, LAT, LON + 0.002]]
NORTH = [80, 3, [LAT - 0.002, LON, LAT, LON, LAT + 0.002, LON]]


class LimitAtTest(unittest.TestCase):
    def test_bearing_picks_the_road_we_drive(self):
        segments = [EAST, NORTH]
        self.assertEqual(ll.limit_at(segments, LON + 0.00005, LAT, bearing=90), (60, 3))
        self.assertEqual(ll.limit_at(segments, LON, LAT + 0.00005, bearing=0), (80, 3))

    def test_axis_is_undirected_like_the_app(self):
        # В файле нет oneway: приложение считает дорогу двусторонней.
        self.assertEqual(ll.limit_at([EAST, NORTH], LON + 0.00005, LAT, bearing=270), (60, 3))

    def test_cross_road_is_not_an_answer(self):
        self.assertIsNone(ll.limit_at([NORTH], LON + 0.0001, LAT + 0.0011, bearing=90))

    def test_far_point_is_none(self):
        self.assertIsNone(ll.limit_at([EAST], LON, LAT + 0.001))
        self.assertIsNone(ll.limit_at([EAST], LON, LAT + 0.0003, meters=20))
        self.assertEqual(ll.limit_at([EAST], LON, LAT + 0.0003, meters=40), (60, 3))

    def test_without_bearing_the_nearest_wins(self):
        self.assertEqual(ll.limit_at([EAST, NORTH], LON + 0.00002, LAT + 0.00008), (80, 3))

    def test_avenue_beats_a_slightly_closer_service_road(self):
        # Дублёр вдоль проспекта (Ж2): с курсом приложение доплачивает за класс.
        avenue = [60, 3, [LAT, LON - 0.002, LAT, LON + 0.002]]
        service = [20, 7, [LAT + 0.0001, LON - 0.002, LAT + 0.0001, LON + 0.002]]
        point = LAT + 0.00006   # 6.7 м до проспекта, 4.5 м до дублёра
        self.assertEqual(ll.limit_at([avenue, service], LON, point, bearing=90), (60, 3))
        self.assertEqual(ll.limit_at([avenue, service], LON, point), (20, 7))

    def test_footway_is_skipped_when_driving(self):
        footway = [5, 8, [LAT, LON - 0.002, LAT, LON + 0.002]]
        self.assertIsNone(ll.limit_at([footway], LON, LAT, bearing=90))
        self.assertEqual(ll.limit_at([footway], LON, LAT), (5, 8))

    def test_format_one_has_no_class(self):
        self.assertEqual(ll.limit_at([[70, [LAT, LON - 0.001, LAT, LON + 0.001]]], LON, LAT, bearing=90),
                         (70, None))

    def test_index_gives_the_same_answer_as_the_plain_list(self):
        segments = [EAST, NORTH] + [[50, 6, [LAT + i * 0.01, LON, LAT + i * 0.01, LON + 0.001]]
                                    for i in range(1, 50)]
        indexed = ll.Segments(segments)
        for lon, lat, bearing in ((LON + 0.0001, LAT, 90), (LON, LAT + 0.0001, 0),
                                  (LON + 0.0005, LAT + 0.2, 90), (LON + 1, LAT, None)):
            self.assertEqual(ll.limit_at(indexed, lon, lat, bearing),
                             ll.limit_at(segments, lon, lat, bearing))


class LoadSegmentsTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.path = os.path.join(self.dir, "speed_limits_v2.json")

    def tearDown(self):
        for name in os.listdir(self.dir):
            os.unlink(os.path.join(self.dir, name))
        os.rmdir(self.dir)

    def write(self, segments, mtime):
        with open(self.path, "w", encoding="utf-8") as handle:
            json.dump({"version": 1, "format": 2, "segments": segments}, handle)
        os.utime(self.path, (mtime, mtime))

    def test_file_is_read_once_while_unchanged(self):
        self.write([EAST], 1_000_000)
        first = ll.load_segments(self.path)
        self.assertIs(ll.load_segments(self.path), first)
        self.assertEqual(ll.limit_at(first, LON, LAT, bearing=90), (60, 3))

    def test_rewritten_file_is_read_again(self):
        self.write([EAST], 1_000_000)
        ll.load_segments(self.path)
        self.write([NORTH], 2_000_000)
        fresh = ll.load_segments(self.path)
        self.assertEqual(ll.limit_at(fresh, LON, LAT + 0.0001, bearing=0), (80, 3))
        self.assertIsNone(ll.limit_at(fresh, LON + 0.0001, LAT, bearing=90))

    def test_broken_file_is_an_error(self):
        with open(self.path, "w", encoding="utf-8") as handle:
            json.dump({"version": 1}, handle)
        with self.assertRaises(ValueError):
            ll.load_segments(self.path)

    def test_missing_file_is_an_error(self):
        with self.assertRaises(OSError):
            ll.load_segments(os.path.join(self.dir, "нет.json"))


if __name__ == "__main__":
    unittest.main()
