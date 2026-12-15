"""Тесты метрик качества дороги: каждая метрика ловит свой дефект и молчит без него."""
import math
import unittest

import road_metrics as rm

LAT, LON = 41.311, 69.28
KX = 111_320 * math.cos(math.radians(LAT))


def m(dx, dy):
    return (LON + dx / KX, LAT + dy / 111_320)


def square(x0, y0, x1, y1):
    return [m(x0, y0), m(x1, y0), m(x1, y1), m(x0, y1)]


class ShareTests(unittest.TestCase):
    def test_house_half_under_asphalt(self):
        house = square(0, 0, 10, 10)
        asphalt = rm.PolygonIndex([square(-50, -50, 5, 50)])
        self.assertAlmostEqual(rm.share_under([house], asphalt), 0.5, delta=0.1)

    def test_house_clear_of_asphalt(self):
        self.assertEqual(rm.share_under([square(0, 0, 10, 10)], rm.PolygonIndex([square(20, 0, 30, 10)])), 0.0)


class ArrowTests(unittest.TestCase):
    def test_arrow_after_stop_line_is_caught(self):
        # Едем на восток; стоп-линия в 10 м ПОЗАДИ ряда стрелок — брак.
        stop = [m(-10, -5), m(-10, 5)]
        self.assertEqual(rm.arrows_after_stop([(LON, LAT, 90)], [stop]), 1.0)

    def test_arrow_before_stop_line_is_fine(self):
        stop = [m(10, -5), m(10, 5)]
        self.assertEqual(rm.arrows_after_stop([(LON, LAT, 90)], [stop]), 0.0)

    def test_previous_junction_does_not_hide_correct_next_approach(self):
        lines = [[m(-27, -5), m(-27, 5)], [m(11, -5), m(11, 5)]]
        self.assertEqual(rm.arrows_after_stop([(LON, LAT, 90)], lines), 0.0)

    def test_distant_forward_line_does_not_excuse_recently_passed_stop(self):
        lines = [[m(-5, -5), m(-5, 5)], [m(40, -5), m(40, 5)]]
        self.assertEqual(rm.arrows_after_stop([(LON, LAT, 90)], lines), 1.0)

    def test_nearby_parallel_and_oblique_lines_are_not_stops_of_this_lane(self):
        for line in ([m(-20, 1), m(-5, 1)], [m(-20, -2), m(-5, 2)]):
            self.assertEqual(rm.arrows_after_stop([(LON, LAT, 90)], [line]), 0.0)

    def test_line_on_adjacent_lane_and_zero_length_are_ignored(self):
        lines = [[m(-10, 5), m(-10, 10)], [m(-10, 0), m(-10, 0)]]
        self.assertEqual(rm.arrows_after_stop([(LON, LAT, 90)], lines), 0.0)

    def test_empty_arrows(self):
        self.assertEqual(rm.arrows_after_stop([], [[m(-10, -5), m(-10, 5)]]), 0.0)

    def test_transverse_slanted_stop_is_caught_in_either_vertex_order(self):
        stop = [m(-12, -6), m(-8, 6)]
        for line in (stop, list(reversed(stop))):
            self.assertEqual(rm.arrows_after_stop([(LON, LAT, 90)], [line]), 1.0)

    def test_denominator_is_individual_arrows(self):
        arrows = [(LON, LAT, 90), (*m(-20, 0), 90)]
        self.assertEqual(rm.arrows_after_stop(arrows, [[m(-10, -5), m(-10, 5)]]), 0.5)


class DashTests(unittest.TestCase):
    def test_dashes_inside_a_junction_are_measured(self):
        line = [m(0, 0), m(100, 0)]
        junction = rm.PolygonIndex([square(40, -5, 60, 5)])
        per_km, total = rm.dashes_inside([line], junction.covers)
        self.assertAlmostEqual(total, 100, delta=4)
        self.assertAlmostEqual(per_km, 200, delta=40)

    def test_dashes_near_zebra(self):
        line = [m(0, 0), m(100, 0)]
        zebra = rm.SegmentIndex([[m(50, -5), m(50, 5)]])
        per_km, _ = rm.dashes_inside([line], lambda p: zebra.near(p, 2.0))
        self.assertGreater(per_km, 0)
        self.assertLess(per_km, 80)


class MedianTests(unittest.TestCase):
    def test_median_on_asphalt_is_caught(self):
        median = square(0, -1, 50, 1)
        asphalt = rm.PolygonIndex([square(-10, -10, 60, 10)])
        self.assertEqual(rm.medians_on_asphalt([median], asphalt), 1.0)

    def test_median_between_carriageways_is_fine(self):
        median = square(0, -1, 50, 1)
        asphalt = rm.PolygonIndex([square(-10, 1.2, 60, 10), square(-10, -10, 60, -1.2)])
        self.assertEqual(rm.medians_on_asphalt([median], asphalt), 0.0)


class ShapeTests(unittest.TestCase):
    def test_needle_is_a_spike(self):
        needle = [m(0, 0), m(30, 1), m(0, 2)]
        self.assertTrue(rm.spiky(needle))
        self.assertTrue(rm.thin(needle))

    def test_square_island_is_neither(self):
        self.assertFalse(rm.spiky(square(0, 0, 10, 10)))
        self.assertFalse(rm.thin(square(0, 0, 10, 10)))


class LaneArrowTests(unittest.TestCase):
    """Стрелка — посередине своей полосы между линиями разметки (снимок владельца 23.10.2026)."""

    def setUp(self):
        # Односторонняя лента на восток, три полосы по 3,5 м, линии на ±1,75 м.
        road = ([m(-60, 0), m(60, 0)], {"cls": 3, "width": 10.5, "oneway": True})
        lines = [([m(-60, y), m(60, y)], {"verified": True}) for y in (-1.75, 1.75)]
        self.roads, self.lines = rm.lane_index([road], lines)

    def check(self, dy, lw=3.5):
        lon, lat = m(0, dy)
        return rm.arrow_in_lane((lon, lat, 90, lw), self.roads, self.lines)

    def test_arrow_in_lane_middle_is_fine(self):
        self.assertIsNone(self.check(0.0))
        self.assertIsNone(self.check(3.5))     # левая полоса (север — слева по ходу на восток)

    def test_arrow_on_lane_line_is_caught(self):
        self.assertEqual(self.check(1.6)[0], "off_centre")

    def test_arrow_past_kerb_is_caught(self):
        self.assertEqual(self.check(6.5)[0], "off_road")

    def test_icon_wider_than_lane_is_caught(self):
        self.assertEqual(self.check(0.0, lw=5.3)[0], "icon_size")

    def test_arrow_off_any_road(self):
        self.assertEqual(self.check(30.0)[0], "no_road")

    def test_two_way_arrows_live_on_the_right_half(self):
        road = ([m(-60, 0), m(60, 0)], {"cls": 5, "width": 7.0})
        roads, lines = rm.lane_index([road], [([m(-60, 0), m(60, 0)], {"centre": 1})])
        lon, lat = m(0, -1.75)                  # правая половина при езде на восток
        self.assertIsNone(rm.arrow_in_lane((lon, lat, 90, 3.5), roads, lines))
        lon, lat = m(0, 1.75)                   # встречная половина
        self.assertEqual(rm.arrow_in_lane((lon, lat, 90, 3.5), roads, lines)[0], "off_road")

    def test_counts_by_kind(self):
        arrows = [(*m(0, 0), 90, 3.5), (*m(0, 1.6), 90, 3.5)]
        self.assertEqual(rm.lane_arrow_defects(arrows, self.roads, self.lines), {"off_centre": 1})


class MarkingsOffRoadTests(unittest.TestCase):
    def test_line_inside_ribbon_is_fine(self):
        road = ([m(-60, 0), m(60, 0)], {"cls": 3, "width": 10.5, "oneway": True})
        roads, _ = rm.lane_index([road], [])
        self.assertEqual(rm.markings_off_road([([m(-50, 1.75), m(50, 1.75)], {})], roads, None), 0.0)

    def test_line_past_kerb_is_measured(self):
        road = ([m(-60, 0), m(60, 0)], {"cls": 3, "width": 10.5, "oneway": True})
        roads, _ = rm.lane_index([road], [])
        self.assertAlmostEqual(rm.markings_off_road([([m(-50, 6.5), m(50, 6.5)], {})], roads, None),
                               1000.0, delta=30)


class ArrowAngleTests(unittest.TestCase):
    def setUp(self):
        road = ([m(-60, 0), m(60, 0)], {"cls": 3, "width": 10.5, "oneway": True})
        self.roads, _ = rm.lane_index([road], [])

    def test_arrow_along_the_ribbon(self):
        self.assertAlmostEqual(rm.arrow_axis_angle((*m(0, 0), 90), self.roads), 0.0, delta=0.1)

    def test_tilted_arrow_is_measured(self):
        self.assertAlmostEqual(rm.arrow_axis_angle((*m(0, 0), 95), self.roads), 5.0, delta=0.1)

    def test_ceiling_stops_publish_even_if_it_was_as_bad(self):
        self.assertTrue(rm.compare({"arrows_angle_max": 5.0}, {"arrows_angle_max": 5.0}))
        self.assertFalse(rm.compare({"arrows_angle_max": 1.0}, {"arrows_angle_max": 1.5}))


class MarkingJumpTests(unittest.TestCase):
    def test_line_continued_sideways_is_a_jump(self):
        lines = [([m(-50, 1.75), m(0, 1.75)], {}), ([m(0.5, 3.0), m(50, 3.0)], {})]
        rate, worst = rm.marking_jumps(lines)
        self.assertGreater(rate, 0)
        self.assertAlmostEqual(worst, 1.25, delta=0.05)

    def test_straight_continuation_is_not(self):
        lines = [([m(-50, 1.75), m(0, 1.75)], {}), ([m(0.5, 1.75), m(50, 1.75)], {})]
        self.assertEqual(rm.marking_jumps(lines), (0.0, 0.0))

    def test_neighbouring_lanes_side_by_side_are_not(self):
        lines = [([m(-50, 0), m(50, 0)], {}), ([m(-50, 3.5), m(50, 3.5)], {})]
        self.assertEqual(rm.marking_jumps(lines)[0], 0.0)


class JunctionColourTests(unittest.TestCase):
    def setUp(self):
        self.roads = [([m(-80, 0), m(80, 0)], {"cls": 2, "width": 14.0}),
                      ([m(0, -80), m(0, 80)], {"cls": 6, "width": 6.0})]
        self.ring = square(-8, -8, 8, 8)

    def test_trunk_junction_in_trunk_colour_is_fine(self):
        self.assertEqual(rm.junction_colour_mismatch([(self.ring, {"kind": 8, "cls": 2})], self.roads), 0.0)

    def test_unclassed_junction_on_a_trunk_is_a_patch(self):
        trunk_only = [self.roads[0], ([m(0, -80), m(0, 80)], {"cls": 2, "width": 14.0})]
        self.assertEqual(rm.junction_colour_mismatch([(self.ring, {"kind": 8})], trunk_only), 100.0)

    def test_mixed_junction_is_not_judged(self):
        self.assertEqual(rm.junction_colour_mismatch([(self.ring, {"kind": 8})], self.roads), 0.0)

    def test_trunk_coloured_blot_on_white_streets(self):
        white = [([m(-80, 0), m(80, 0)], {"cls": 4, "width": 14.0}),
                 ([m(0, -80), m(0, 80)], {"cls": 4, "width": 14.0})]
        examples = []
        self.assertEqual(rm.junction_colour_blots([(self.ring, {"kind": 8, "cls": 2})], white, examples), 1)
        self.assertEqual(len(examples), 1)
        self.assertEqual(rm.junction_colour_blots([(self.ring, {"kind": 8, "cls": 4})], white), 0)


class BridgeSeamTests(unittest.TestCase):
    def test_two_bridge_pieces_end_to_end_make_a_seam(self):
        roads = [([m(-50, 0), m(0, 0)], {"bridge": True}), ([m(0, 0), m(50, 0)], {"bridge": True})]
        self.assertAlmostEqual(rm.bridge_seams(roads), 10.0, delta=0.5)

    def test_one_line_bridge_has_none(self):
        self.assertEqual(rm.bridge_seams([([m(-50, 0), m(50, 0)], {"bridge": True})]), 0.0)


class UnmarkedAvenueTests(unittest.TestCase):
    def test_avenue_without_lines_is_measured(self):
        road = ([m(-60, 0), m(60, 0)], {"cls": 3, "width": 10.5, "oneway": True})
        roads, lines = rm.lane_index([road], [])
        self.assertEqual(rm.unmarked_avenues([road], lines), 100.0)
        roads, lines = rm.lane_index([road], [([m(-60, 1.75), m(60, 1.75)], {"verified": True})])
        self.assertEqual(rm.unmarked_avenues([road], lines), 0.0)

    def test_bridge_is_checked_against_its_own_lines(self):
        # Линии моста в наземный индекс не идут: без своего индекса настил с
        # разметкой считался голым (40C).
        deck = ([m(-60, 0), m(60, 0)], {"cls": 3, "width": 10.5, "oneway": True, "bridge": True})
        marks = [([m(-60, 1.75), m(60, 1.75)], {"verified": True, "bridge": True})]
        _roads, lines = rm.lane_index([deck], marks)
        self.assertEqual(rm.unmarked_avenues([deck], lines), 100.0, "прежняя мера")
        self.assertEqual(rm.unmarked_avenues([deck], lines, bridge_index=rm.bridge_lines(marks)), 0.0)
        self.assertEqual(rm.unmarked_avenues([deck], lines, bridge_index=rm.bridge_lines([])), 100.0,
                         "голый мост остаётся голым")


class ZebraStepMetricTests(unittest.TestCase):
    def test_side_by_side_zebras_shifted_along_are_a_step(self):
        # Проспект на восток, две ленты: зебры поперёк (по долготе 0 и 5 м).
        zebras = [[m(0, 1), m(0, 8)], [m(5, -8), m(5, -1)]]
        self.assertEqual(rm.zebra_steps(zebras), 100.0)

    def test_aligned_or_consecutive_zebras_are_fine(self):
        self.assertEqual(rm.zebra_steps([[m(0, 1), m(0, 8)], [m(0, -8), m(0, -1)]]), 0.0)
        self.assertEqual(rm.zebra_steps([[m(0, -3), m(0, 3)], [m(8, -3), m(8, 3)]]), 0.0)



class JunctionContourTests(unittest.TestCase):
    """Контур площади узла (29.A): внахлёст, бордюр по асфальту, видимый зубец, без бордюра."""

    def test_kerb_through_the_junction_is_measured_and_on_its_edge_is_not(self):
        ring = square(-20, -20, 20, 20)
        across = [m(-15, 0), m(15, 0)]          # «паутина»: поперёк асфальта узла
        edge = [m(-20, -20), m(20, -20)]        # по краю — так и надо
        self.assertGreater(rm.junction_contour_defects([ring], [across])["kerb_inside"], 900)
        self.assertEqual(rm.junction_contour_defects([ring], [edge])["kerb_inside"], 0.0)

    def test_two_pieces_on_top_of_each_other_are_a_ragged_edge(self):
        one, two = square(-20, -20, 20, 20), square(5, -15, 45, 25)
        result = rm.junction_contour_defects([one, two], [])
        self.assertEqual(result["overlap"], 100.0)
        self.assertEqual(result["kerbless"], 100.0)
        apart = rm.junction_contour_defects([one, square(20, -20, 60, 20)], [])
        self.assertEqual(apart["overlap"], 0.0, "встык — не внахлёст")

    def test_tooth_counts_only_where_no_asphalt_hides_it(self):
        tooth = [m(-20, -20), m(20, -20), m(20, 20), m(0, 60), m(-2, 20), m(-20, 20)]
        self.assertEqual(rm.junction_contour_defects([tooth], [])["teeth"], 100.0)
        road = square(-6, 0, 6, 90)              # зубец лежит на полотне улицы
        self.assertEqual(rm.junction_contour_defects([tooth], [], asphalt=[road])["teeth"], 0.0)

    def test_median_inside_a_junction_and_across_a_crossing_is_measured(self):
        junction = square(-20, -20, 20, 20)
        inside = square(-40, -1.5, 10, 1.5)
        self.assertGreater(rm.medians_in_junctions([inside], [junction]), 100)
        self.assertEqual(rm.medians_in_junctions([square(-60, -1.5, -20, 1.5)], [junction]), 0.0)
        zebra = [m(-30, 2), m(-30, 9)]                      # кончается у разделительной
        self.assertEqual(rm.medians_through_zebras([zebra], [inside]), 1)
        self.assertEqual(rm.medians_through_zebras([zebra], [square(-60, -1.5, -36, 1.5)]), 0)

    def test_notch_on_the_edge_is_measured(self):
        notched = [m(0, 0), m(40, 0), m(40, 40), m(21.5, 40), m(21.5, 12), m(18.5, 12), m(18.5, 40), m(0, 40)]
        self.assertEqual(rm.junction_notches([notched]), 100.0)
        self.assertEqual(rm.junction_notches([square(0, 0, 40, 40)]), 0.0)

    def test_median_shard_at_a_junction_is_counted(self):
        junction = square(-20, -20, 20, 20)
        shard = [m(21, -1), m(23, -1), m(21, 1.5)]          # клин 2 × 2,5 м у края узла
        island = square(22, -2, 80, 2)
        self.assertEqual(rm.median_shards([shard, island], [junction]), 1)
        self.assertEqual(rm.median_shards([[m(200, -1), m(202, -1), m(200, 1.5)]], [junction]), 0)

    def test_small_patches_are_not_judged(self):
        self.assertEqual(rm.junction_contour_defects([square(0, 0, 10, 10)], [])["big"], 0)


class CompareTests(unittest.TestCase):
    def test_worse_metric_stops_publish(self):
        reasons = rm.compare({"dashes_in_junction": 45.0}, {"dashes_in_junction": 80.0})
        self.assertEqual(len(reasons), 1)

    def test_small_noise_does_not(self):
        self.assertEqual(rm.compare({"dashes_on_zebra": 0.0}, {"dashes_on_zebra": 1.5}), [])
        self.assertEqual(rm.compare({"dashes_in_junction": 45.0}, {"dashes_in_junction": 50.0}), [])

    def test_better_is_fine(self):
        self.assertEqual(rm.compare({"medians_on_asphalt": 12.6}, {"medians_on_asphalt": 4.8}), [])


class WidthErrorTests(unittest.TestCase):
    def test_median_p90_and_bias(self):
        pairs = [(8, 7), (9, 7), (7, 7), (12, 7), (7, 8)]
        errors = rm.width_errors(pairs)
        self.assertEqual(errors["n"], 5)
        self.assertEqual(errors["median"], 1.0)
        self.assertEqual(errors["p90"], 5.0)
        self.assertEqual(errors["bias"], 1.0)

    def test_empty_is_none_not_zero(self):
        self.assertIsNone(rm.width_errors([])["median"])
        self.assertIsNone(rm.width_errors([(0, 7)])["median"])


class RibbonTests(unittest.TestCase):
    def test_ribbon_covers_half_width_each_side_only(self):
        line = [m(-50, 0), m(50, 0)]
        cover = rm.PolygonIndex(rm.ribbon_rings(line, 8.0))
        self.assertTrue(cover.covers(m(0, 3.5)))
        self.assertTrue(cover.covers(m(0, -3.5)))
        self.assertFalse(cover.covers(m(0, 4.5)))

    def test_cross_section_recovers_width(self):
        line = [m(-50, 0), m(50, 0)]
        cover = rm.PolygonIndex(rm.ribbon_rings(line, 8.0))
        self.assertAlmostEqual(rm.measured_width(line, cover), 8.0, delta=1.0)

    def test_cross_section_stops_at_covered_median(self):
        asphalt = rm.PolygonIndex([square(-50, -8, 50, 8)])
        median = rm.PolygonIndex([square(-50, -1, 50, 1)])
        visible = rm.Uncovered(asphalt, median)
        self.assertIsNone(rm.cross_section_width(m(0, 0), 0.0, visible))
        self.assertAlmostEqual(rm.cross_section_width(m(0, 4), math.pi / 2, visible), 7.0, delta=1.0)

    def test_point_off_cover_is_none(self):
        cover = rm.PolygonIndex([square(-5, -5, 5, 5)])
        self.assertIsNone(rm.cross_section_width(m(20, 0), 0.0, cover))

    def test_reference_pairs_and_metrics_gate_on_size(self):
        line = [m(-50, 0), m(50, 0)]
        cover = rm.PolygonIndex(rm.ribbon_rings(line, 10.0))
        pairs = rm.reference_width_pairs([(line, 7.0)], cover)
        self.assertEqual(len(pairs), 1)
        self.assertAlmostEqual(pairs[0][0], 10.0, delta=1.0)
        few = rm.width_metrics(([(line, 7.0)], []), cover)
        self.assertIsNone(few["width_error_median"])
        many = rm.width_metrics(([(line, 7.0)] * rm.WIDTH_REF_MIN_PIECES, []), cover)
        self.assertAlmostEqual(many["width_error_median"], 3.0, delta=1.0)
        self.assertGreater(many["_width_bias"], 0)

    def test_no_reference_is_silent(self):
        out = rm.width_metrics(None, rm.PolygonIndex([]))
        self.assertIsNone(out["width_error_median"])
        self.assertIsNone(out["carriageway_miss"])


class CarriagewayIouTests(unittest.TestCase):
    def test_perfect_overlap(self):
        ring = square(-30, -4, 30, 4)
        out = rm.carriageway_iou(rm.PolygonIndex([ring]), [ring])
        self.assertAlmostEqual(out["iou"], 1.0, places=2)

    def test_wider_than_reference_lowers_iou(self):
        ref = square(-30, -4, 30, 4)
        wide = rm.PolygonIndex([square(-30, -8, 30, 8)])
        out = rm.carriageway_iou(wide, [ref])
        self.assertAlmostEqual(out["iou"], 0.5, delta=0.07)

    def test_no_overlap_is_zero_and_empty_is_none(self):
        ref = square(-30, -4, 30, 4)
        away = rm.PolygonIndex([square(-30, 40, 30, 48)])
        self.assertEqual(rm.carriageway_iou(away, [ref])["iou"], 0.0)
        self.assertIsNone(rm.carriageway_iou(away, [])["iou"])

    def test_miss_is_one_minus_iou(self):
        ref = square(-30, -4, 30, 4)
        cover = rm.PolygonIndex([ref])
        out = rm.width_metrics(([], [ref] * rm.WIDTH_REF_MIN_PIECES), cover)
        self.assertLess(out["carriageway_miss"], 2.0)


class HousesUnderRibbonsTests(unittest.TestCase):
    def test_wide_ribbon_eats_house_narrow_does_not(self):
        line = [m(-50, 0), m(50, 0)]
        house = [square(-10, 4, 10, 12)]
        self.assertEqual(rm.house_share_under_ribbons(house, rm.ribbon_rings(line, 6.0)), 0.0)
        self.assertGreater(rm.house_share_under_ribbons(house, rm.ribbon_rings(line, 12.0)), 0.1)


class WidthGateTests(unittest.TestCase):
    def test_width_error_regression_stops_publish(self):
        reasons = rm.compare({"width_error_median": 1.5}, {"width_error_median": 2.5})
        self.assertEqual(len(reasons), 1)

    def test_missing_reference_never_blocks(self):
        self.assertEqual(rm.compare({"width_error_median": None}, {"width_error_median": 9.0}), [])
        self.assertEqual(rm.compare({"width_error_median": 1.5}, {"width_error_median": None}), [])


if __name__ == "__main__":
    unittest.main()


class MarkingSeamTests(unittest.TestCase):
    """Линия на шве двух лент вплотную — на асфальте, хотя каждой ленте она на кромке."""

    def test_seam_line_is_on_road_single_edge_is_not(self):
        lat = 41.3
        dy = 3.5 / rm.LAT_M
        lanes = [([(69.25, lat), (69.252, lat)], {"width": "3.5", "cls": 3}),
                 ([(69.25, lat + dy), (69.252, lat + dy)], {"width": "3.5", "cls": 3})]
        seam = [([(69.2505, lat + dy / 2), (69.2515, lat + dy / 2)], {"bus": True})]
        index, _lines = rm.lane_index(lanes, seam)
        self.assertEqual(rm.markings_off_road(seam, index, None), 0.0)
        alone, _ = rm.lane_index(lanes[:1], seam)
        self.assertGreater(rm.markings_off_road(seam, alone, None), 0.0)
