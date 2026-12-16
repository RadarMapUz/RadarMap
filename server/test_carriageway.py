import json
import math
import os
import tempfile
import unittest

import carriageway as cw

KX = cw.LAT_METERS * math.cos(math.radians(41.32))


def p(east, north):
    return (69.24 + east / KX, 41.32 + north / cw.LAT_METERS)


def box(x0, y0, x1, y1):
    return [p(x0, y0), p(x1, y0), p(x1, y1), p(x0, y1)]


def north_of(point):
    return (point[1] - 41.32) * cw.LAT_METERS


class CollectTests(unittest.TestCase):
    def test_carriageway_areas_are_read_and_islands_are_not(self):
        rows = [
            {"type": "Feature", "properties": {"area:highway": "primary"},
             "geometry": {"type": "MultiPolygon", "coordinates": [[[list(q) for q in box(0, 0, 100, 10) + box(0, 0, 100, 10)[:1]]]]}},
            {"type": "Feature", "properties": {"area:highway": "traffic_island"},
             "geometry": {"type": "Polygon", "coordinates": [[list(q) for q in box(0, 12, 50, 14) + box(0, 12, 50, 14)[:1]]]}},
        ]
        with tempfile.NamedTemporaryFile("w", suffix=".geojsonl", delete=False) as handle:
            for row in rows:
                handle.write(json.dumps(row) + "\n")
        try:
            found = cw.collect(handle.name)
        finally:
            os.unlink(handle.name)
        self.assertEqual(len(found), 1)
        self.assertEqual(found[0][0], 3)


class FitTests(unittest.TestCase):
    def test_axis_moves_to_the_middle_and_width_is_taken_from_the_contour(self):
        index = cw.Index([(3, box(-20, 0, 220, 12))])
        line, width = cw.fit([p(0, 3), p(200, 3)], index)
        self.assertAlmostEqual(width, 12.0, delta=0.5)
        middle = line[len(line) // 2]
        self.assertAlmostEqual(north_of(middle), 6.0, delta=0.5)
        self.assertEqual(line[0], p(0, 3))
        self.assertEqual(line[-1], p(200, 3))

    def test_pocket_bulge_does_not_pull_the_axis_or_widen_the_ribbon(self):
        # 12 м проезжая, на 80–160 м к ней примыкает карман ещё 4 м.
        ring = [p(-20, 0), p(220, 0), p(220, 12), p(160, 12), p(160, 16), p(80, 16), p(80, 12), p(-20, 12)]
        index = cw.Index([(3, ring)])
        line, width = cw.fit([p(0, 6), p(200, 6)], index)
        self.assertAlmostEqual(width, 12.0, delta=0.5)
        for point in line[1:-1]:
            self.assertAlmostEqual(north_of(point), 6.0, delta=0.6)

    def test_axis_outside_the_contour_is_not_moved(self):
        index = cw.Index([(3, box(0, 0, 100, 12))])
        self.assertIsNone(cw.fit([p(0, 40), p(200, 40)], index))


class KerbTests(unittest.TestCase):
    def test_ends_crossed_by_the_road_have_no_kerb(self):
        ring = box(0, 0, 100, 12)
        axis = [p(-20, 6), p(120, 6)]
        lines = cw.kerb_lines(ring, [axis])
        self.assertEqual(len(lines), 2)
        for line in lines:
            ys = {round(north_of(q), 1) for q in line}
            self.assertEqual(len(ys), 1)          # каждая — вдоль, не поперёк

    def test_side_street_mouth_breaks_the_kerb(self):
        ring = box(0, 0, 100, 12)
        lines = cw.kerb_lines(ring, [[p(-20, 6), p(120, 6)]], [[p(50, 6), p(50, 40)]])
        self.assertEqual(len(lines), 3)
        north = [line for line in lines if north_of(line[0]) > 11]
        self.assertEqual(len(north), 2)

    def test_closed_ring_without_roads_is_one_line(self):
        lines = cw.kerb_lines(box(0, 0, 100, 12), [], [])
        self.assertEqual(len(lines), 1)
        self.assertEqual(lines[0][0], lines[0][-1])

    def test_axis_shift_eases_in_from_the_ends(self):
        index = cw.Index([(3, box(-20, 0, 220, 12))])
        line, _width = cw.fit([p(0, 3), p(200, 3)], index)
        self.assertLess(abs(north_of(line[1]) - 3.0), 1.0)


class ZoneTests(unittest.TestCase):
    def test_guessed_median_beside_the_contour_is_in_the_zone(self):
        index = cw.Index([(3, box(0, 0, 100, 12))])
        self.assertTrue(cw.near_any(index, box(10, 14, 90, 16)))
        self.assertFalse(cw.near_any(index, box(10, 40, 90, 42)))


if __name__ == "__main__":
    unittest.main()
