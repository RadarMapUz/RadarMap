import math
import unittest

import surface_close as sc

KX = sc.LAT_METERS * math.cos(math.radians(41.3))


def east(m):
    return m / KX


def north(m):
    return m / sc.LAT_METERS


def ribbon(y0, x0=0.0, x1=60.0):
    return [(69.0 + east(x0), 41.3 + north(y0)), (69.0 + east(x1), 41.3 + north(y0))]


def area_m2(ring):
    a = 0.0
    for (x0, y0), (x1, y1) in zip(ring, ring[1:] + ring[:1]):
        a += (x0 * KX) * (y1 * sc.LAT_METERS) - (x1 * KX) * (y0 * sc.LAT_METERS)
    return abs(a) / 2.0


class CloseTests(unittest.TestCase):
    def grid(self):
        return sc.Grid(69.0 - east(10), 41.3 - north(20), 69.0 + east(70), 41.3 + north(30))

    def test_narrow_gap_between_parallel_ribbons_is_filled(self):
        g = self.grid()
        cells = set()
        sc.rasterize_ribbon(cells, g, ribbon(0), 3.5)
        sc.rasterize_ribbon(cells, g, ribbon(9.0), 3.5)   # кромки: 3.5 и 5.5 — щель 2 м
        rings = sc.added_rings(cells, sc.close(cells, g), g)
        total = sum(area_m2(r) for r in rings)
        self.assertGreater(total, 2.0 * 50)        # почти вся щель вдоль 60 м
        self.assertLess(total, 2.0 * 70)

    def test_wide_median_stays_background(self):
        g = self.grid()
        cells = set()
        sc.rasterize_ribbon(cells, g, ribbon(0), 3.5)
        sc.rasterize_ribbon(cells, g, ribbon(13.0), 3.5)  # щель 6 м
        rings = sc.added_rings(cells, sc.close(cells, g), g)
        self.assertLess(sum(area_m2(r) for r in rings), 10.0)

    def test_wedge_at_split_is_filled(self):
        g = self.grid()
        cells = set()
        sc.rasterize_ribbon(cells, g, ribbon(0), 3.5)
        sc.rasterize_ribbon(cells, g, [(69.0, 41.3), (69.0 + east(60), 41.3 + north(14))], 3.5)
        rings = sc.added_rings(cells, sc.close(cells, g), g)
        self.assertTrue(rings)

    def test_outer_edge_does_not_grow(self):
        g = self.grid()
        cells = set()
        sc.rasterize_ribbon(cells, g, ribbon(0), 3.5)
        rings = sc.added_rings(cells, sc.close(cells, g), g)
        self.assertLess(sum(area_m2(r) for r in rings), 3.0)

    def test_open_drops_the_narrow_neck_keeps_the_wide_body(self):
        g = self.grid()
        wide, neck = set(), set()
        sc.rasterize_ribbon(wide, g, ribbon(0, 0, 20), 3.0)      # 6 м шириной
        sc.rasterize_ribbon(neck, g, ribbon(0, 20, 60), 1.25)    # 2,5 м шириной
        opened = sc.open_(wide | neck, g, 2.0)
        cell = g.cell ** 2
        self.assertGreater(len(opened & wide) * cell, 0.8 * 6 * 20)
        self.assertLess(len(opened & (neck - wide)) * cell, 5.0)

    def test_rings_are_simple(self):
        import surface_check
        g = self.grid()
        cells = set()
        sc.rasterize_ribbon(cells, g, ribbon(0), 3.5)
        sc.rasterize_ribbon(cells, g, [(69.0, 41.3), (69.0 + east(60), 41.3 + north(14))], 3.5)
        sc.rasterize_ribbon(cells, g, ribbon(9.5, 20, 60), 3.0)
        for ring in sc.added_rings(cells, sc.close(cells, g), g):
            self.assertIsNone(surface_check.defect(ring, shape_checks=False))


class SimplifyTests(unittest.TestCase):
    """Упрощение контура: без рекурсии и тем же результатом, что классический алгоритм."""

    @staticmethod
    def reference(points, tolerance):
        if len(points) < 3:
            return points
        a, b = points[0], points[-1]
        dx, dy = b[0] - a[0], b[1] - a[1]
        norm = math.hypot(dx, dy)
        worst, at = -1.0, 0
        for i in range(1, len(points) - 1):
            p = points[i]
            d = (abs(dy * (p[0] - a[0]) - dx * (p[1] - a[1])) / norm) if norm else math.hypot(p[0] - a[0], p[1] - a[1])
            if d > worst:
                worst, at = d, i
        if worst <= tolerance:
            return [a, b]
        return SimplifyTests.reference(points[:at + 1], tolerance)[:-1] + SimplifyTests.reference(points[at:], tolerance)

    def test_matches_reference(self):
        import random
        rnd = random.Random(7)
        for n in (3, 5, 40, 300):
            pts = [(i, rnd.randint(-5, 5)) for i in range(n)]
            for tol in (0.5, 2.0, 4.5):
                self.assertEqual(sc._simplify(pts, tol), self.reference(pts, tol))

    def test_long_staircase_does_not_overflow(self):
        # Ступенька клеток вдоль длинной улицы: каждый угол — новая точка разреза.
        pts = []
        for i in range(6000):
            pts.append((i, i))
            pts.append((i + 1, i))
        simple = sc._simplify(pts, 0.1)
        self.assertEqual(simple[0], pts[0])
        self.assertEqual(simple[-1], pts[-1])


if __name__ == "__main__":
    unittest.main()
