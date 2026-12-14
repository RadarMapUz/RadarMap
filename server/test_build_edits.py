#!/usr/bin/env python3
"""Тесты правок панели в сборке: отчёт по каждой правке и новые виды.

Запуск: python3 server/test_build_edits.py

Что сторожим: правка не пропадает молча (у каждой — строка edits_report.json и
причина по-русски), а новые виды — road_attrs, lane_layout, hide_generated,
area_hide, u_turn, address, venue, street_alias — доходят до тайлов и файлов
поиска так же, как данные из OSM.
"""
import io
import json
import os
import shutil
import sys
import tempfile
import unittest
from collections import Counter, defaultdict

import build_mvt
import build_roads
import search_names

LAT1, LAT2 = 41.30000, 41.30025


def tearDownModule():
    """Состояние сборки — модульное; соседним тестам чужие правки не нужны."""
    build_roads.reset_hand_state()
    build_roads.prepare_hides([])
    build_roads.report_start([])


def road(code, coords, name="", flags=0):
    return (code, flags, [(lon, lat) for lat, lon in coords], name)


def edit(kind, geom, props=None, edit_id=1, version=1):
    return {"id": edit_id, "version": version, "kind": kind, "geom": geom,
            "raw": geom, "props": props or {}}


def read_json(path):
    with open(path, encoding="utf-8") as handle:
        return json.load(handle)


def reason_of(edits, which=0):
    return {row["id"]: row for row in build_roads.edits_report()}[edits[which]["id"]]


class ReportTests(unittest.TestCase):
    """Каждая правка снимка получает строку отчёта: легла или нет и почему."""

    def setUp(self):
        build_roads.reset_hand_state()
        self.street = road(4, [(41.300, 69.250), (41.310, 69.250)], "Улица")

    def test_untouched_edit_is_applied_by_default(self):
        edits = [edit("lock", [69.25, 41.3], {}, 5)]
        build_roads.report_start(edits)
        self.assertEqual(build_roads.edits_report(),
                         [{"id": 5, "version": 1, "applied": True, "reason": ""}])

    def test_unknown_kind_is_reported(self):
        edits = [edit("поддельный", [69.25, 41.3], {}, 5)]
        build_roads.report_start(edits)
        row = build_roads.edits_report()[0]
        self.assertFalse(row["applied"])
        self.assertIn("не знает", row["reason"])

    def test_first_loss_reason_wins(self):
        edits = [edit("lock", [69.25, 41.3])]
        build_roads.report_start(edits)
        build_roads.note_edit(edits[0], False, "первая")
        build_roads.note_edit(edits[0], False, "вторая")
        build_roads.note_edit(edits[0], True)
        self.assertEqual(build_roads.edits_report()[0]["reason"], "первая")

    def test_report_is_sorted_by_id_and_carries_version(self):
        edits = [edit("lock", [69.25, 41.3], {}, 9, version=4), edit("lock", [69.25, 41.3], {}, 2)]
        build_roads.report_start(edits)
        rows = build_roads.edits_report()
        self.assertEqual([row["id"] for row in rows], [2, 9])
        self.assertEqual(rows[1]["version"], 4)

    def test_lanes_far_from_any_road_say_how_far(self):
        edits = [edit("lanes", [69.9, 41.9], {"lanes": 4})]
        build_roads.report_start(edits)
        _, applied, missed = build_roads.apply_edits([self.street], edits)
        self.assertEqual((applied, missed), (0, 1))
        self.assertEqual(reason_of(edits)["reason"], "дальше 25 м от дороги")

    def test_lanes_on_the_road_are_applied(self):
        edits = [edit("lanes", [69.2501, 41.305], {"lanes": 4})]
        build_roads.report_start(edits)
        build_roads.apply_edits([self.street], edits)
        self.assertTrue(reason_of(edits)["applied"])

    def test_empty_name_and_missing_lanes_have_reasons(self):
        edits = [edit("name", [69.2501, 41.305], {"name": "  "}, 1),
                 edit("lanes", [69.2501, 41.305], {}, 2)]
        build_roads.report_start(edits)
        build_roads.apply_edits([self.street], edits)
        rows = {row["id"]: row for row in build_roads.edits_report()}
        self.assertEqual(rows[1]["reason"], "название пустое")
        self.assertEqual(rows[2]["reason"], "число полос не задано")

    def test_remove_that_removes_nothing_is_lost(self):
        line = [[69.30, 41.30], [69.31, 41.30]]
        edits = [edit("remove", line, {})]
        build_roads.report_start(edits)
        kept, dropped = build_roads.suppress([self.street], edits)
        self.assertEqual(dropped, 0)
        self.assertIn("убирать нечего", reason_of(edits)["reason"])

    def test_remove_that_hits_a_road_is_applied(self):
        edits = [edit("remove", [[69.250, 41.300], [69.250, 41.310]], {})]
        build_roads.report_start(edits)
        _, dropped = build_roads.suppress([self.street], edits)
        self.assertEqual(dropped, 1)
        self.assertTrue(reason_of(edits)["applied"])

    def test_hide_with_nothing_to_hide_is_lost(self):
        edits = [edit("point_hide", [69.25, 41.3], {"point": build_roads.POINT_TRAFFIC_LIGHT})]
        build_roads.report_start(edits)
        build_roads.hide_points([], edits)
        self.assertIn("нет точки OSM", reason_of(edits)["reason"])

    def test_hide_that_hides_is_applied(self):
        edits = [edit("point_hide", [69.25, 41.3], {"point": build_roads.POINT_TRAFFIC_LIGHT})]
        build_roads.report_start(edits)
        point = (build_roads.POINT_TRAFFIC_LIGHT, 0, [(69.25, 41.3)])
        self.assertEqual(build_roads.hide_points([point], edits), [])
        self.assertTrue(reason_of(edits)["applied"])

    def test_point_far_from_a_street_is_lost_with_distance(self):
        edits = [edit("point", [69.40, 41.40], {"point": build_roads.POINT_TRAFFIC_LIGHT})]
        build_roads.report_start(edits)
        build_roads.drawn_points(edits)
        self.assertEqual(build_roads.check_hand_points([self.street], edits), 1)
        self.assertEqual(reason_of(edits)["reason"], "дальше 25 м от улицы")

    def test_point_on_a_street_is_applied(self):
        edits = [edit("point", [69.25001, 41.305], {"point": build_roads.POINT_TRAFFIC_LIGHT})]
        build_roads.report_start(edits)
        self.assertEqual(build_roads.check_hand_points([self.street], edits), 0)
        self.assertTrue(reason_of(edits)["applied"])

    def test_unknown_point_kind_is_lost(self):
        edits = [edit("point", [69.25, 41.3], {"point": 99})]
        build_roads.report_start(edits)
        build_roads.drawn_points(edits)
        self.assertIn("неизвестный вид", reason_of(edits)["reason"])

    def test_short_dangling_road_that_stubs_drop_is_lost(self):
        short = [[69.2500, 41.3000], [69.25005, 41.3000]]       # ~4 м
        edits = [edit("geometry", short, {"cls": 6})]
        build_roads.report_start(edits)
        hand = build_roads.drawn(edits)
        roads = build_roads.generalise(hand, 3 / 111_320.0)
        build_roads.check_hand_roads(roads, edits)
        row = reason_of(edits)
        self.assertFalse(row["applied"])
        self.assertIn("отсеяна", row["reason"])

    def test_long_enough_hand_road_is_applied(self):
        line = [[69.2500, 41.3000], [69.2510, 41.3000]]
        edits = [edit("geometry", line, {"cls": 6})]
        build_roads.report_start(edits)
        roads = build_roads.generalise(build_roads.drawn(edits), 3 / 111_320.0)
        build_roads.check_hand_roads(roads, edits)
        self.assertTrue(reason_of(edits)["applied"])

    def test_tiny_area_says_the_contour_is_small(self):
        ring = [[69.25, 41.3], [69.25001, 41.3], [69.25001, 41.30001]]
        edits = [edit("area", ring, {"area": build_roads.AREA_GREEN})]
        build_roads.report_start(edits)
        self.assertEqual(build_roads.drawn_areas(edits), [])
        self.assertIn("контур мал", reason_of(edits)["reason"])

    def test_broken_island_names_the_defect(self):
        bowtie = [[69.25, 41.3], [69.2501, 41.3001], [69.2501, 41.3], [69.25, 41.3001]]
        edits = [edit("area", bowtie, {"area": build_roads.AREA_MEDIAN})]
        build_roads.report_start(edits)
        self.assertEqual(build_roads.drawn_islands(edits), [])
        self.assertIn("не годится", reason_of(edits)["reason"])

    def test_unknown_area_kind_is_lost(self):
        ring = [[69.25, 41.3], [69.2505, 41.3], [69.2505, 41.3005]]
        edits = [edit("area", ring, {"area": 77})]
        build_roads.report_start(edits)
        build_roads.drawn_areas(edits)
        self.assertIn("неизвестный вид", reason_of(edits)["reason"])

    def test_turn_lanes_without_turns_are_lost(self):
        edits = [edit("turn_lanes", [69.25, 41.3], {"turns": ""})]
        build_roads.report_start(edits)
        build_roads.drawn_points(edits)
        self.assertIn("направления", reason_of(edits)["reason"])

    def test_report_file_is_written_even_when_empty(self):
        with tempfile.TemporaryDirectory() as folder:
            build_roads.report_start([])
            path = build_roads.write_edits_report(folder)
            self.assertEqual(read_json(path), [])

    def test_report_file_roundtrip(self):
        edits = [edit("lanes", [69.9, 41.9], {"lanes": 4}, 7, version=3)]
        build_roads.report_start(edits)
        build_roads.apply_edits([self.street], edits)
        with tempfile.TemporaryDirectory() as folder:
            path = build_roads.write_edits_report(folder)
            rows = read_json(path)
        self.assertEqual(rows, [{"applied": False, "id": 7, "reason": "дальше 25 м от дороги",
                                 "version": 3}])


class RedrawInheritsTests(unittest.TestCase):
    """Перерисовка дороги OSM не теряет её имя, полосы, мост и тоннель (Д10)."""

    def setUp(self):
        build_roads.report_start([])
        build_roads.REPLACED_BY.clear()
        self.old = (3, build_roads.with_lanes(build_roads.FLAG_BRIDGE | build_roads.FLAG_ONEWAY, 3)
                    | build_roads.FLAG_LANES_TAGGED,
                    [(69.250, 41.300), (69.251, 41.300)], "Навои")

    def redraw(self, props):
        line = [[69.2500, 41.30003], [69.2505, 41.30002], [69.2510, 41.30003]]
        edits = [edit("geometry", line, dict({"replace": True}, **props))]
        build_roads.report_start(edits)
        kept, dropped = build_roads.suppress([self.old], edits)
        self.assertEqual(dropped, 1)
        return build_roads.drawn(edits)

    def test_name_lanes_bridge_and_oneway_come_from_the_replaced_road(self):
        code, flags, _points, name = self.redraw({})[0]
        self.assertEqual((code, name), (3, "Навои"))
        self.assertEqual(build_roads.lanes_of(flags), 3)
        self.assertTrue(flags & build_roads.FLAG_BRIDGE)
        self.assertTrue(flags & build_roads.FLAG_ONEWAY)

    def test_what_the_moderator_set_wins(self):
        code, flags, _points, name = self.redraw({"name": "Другая", "lanes": 2, "cls": 4})[0]
        self.assertEqual((code, name), (4, "Другая"))
        self.assertEqual(build_roads.lanes_of(flags), 2)

    def test_a_road_drawn_on_empty_ground_inherits_nothing(self):
        edits = [edit("geometry", [[69.3, 41.3], [69.301, 41.3]], {"cls": 6})]
        build_roads.report_start(edits)
        build_roads.REPLACED_BY.clear()
        code, flags, _points, name = build_roads.drawn(edits)[0]
        self.assertEqual((code, name), (6, ""))
        self.assertFalse(flags & build_roads.FLAG_BRIDGE)


class RoadAttrsTests(unittest.TestCase):
    def setUp(self):
        build_roads.reset_hand_state()
        self.east = road(4, [(41.300, 69.250), (41.300, 69.252)], "Первая")
        self.west = road(4, [(41.300, 69.252), (41.300, 69.250)], "Вторая")

    def line_over(self, road_):
        return [list(p) for p in road_[2]]

    def apply(self, roads, edits):
        build_roads.report_start(edits)
        return build_roads.apply_edits(roads, edits)[0]

    def test_class_is_changed_by_a_copy_of_the_piece(self):
        patched = self.apply([self.east], [edit("road_attrs", self.line_over(self.east), {"cls": 6})])
        self.assertEqual(patched[0][0], 6)

    def test_bridge_tunnel_and_surface_flags(self):
        edits = [edit("road_attrs", self.line_over(self.east),
                      {"bridge": True, "surface": "unpaved"})]
        flags = self.apply([self.east], edits)[0][1]
        self.assertTrue(flags & build_roads.FLAG_BRIDGE)
        self.assertTrue(flags & build_roads.FLAG_UNPAVED)
        undo = [edit("road_attrs", self.line_over(self.east), {"bridge": False, "surface": "paved"})]
        again = self.apply([(4, flags, self.east[2], "Первая")], undo)[0][1]
        self.assertFalse(again & (build_roads.FLAG_BRIDGE | build_roads.FLAG_UNPAVED))

    def test_oneway_along_the_copy_keeps_direction(self):
        patched = self.apply([self.east], [edit("road_attrs", self.line_over(self.east), {"oneway": 1})])
        self.assertTrue(patched[0][1] & build_roads.FLAG_ONEWAY)
        self.assertEqual(patched[0][2], self.east[2])

    def test_oneway_against_the_copy_reverses_the_road(self):
        patched = self.apply([self.east], [edit("road_attrs", self.line_over(self.east), {"oneway": -1})])
        self.assertTrue(patched[0][1] & build_roads.FLAG_ONEWAY)
        self.assertEqual(patched[0][2], list(reversed(self.east[2])))

    def test_oneway_zero_clears_the_flag(self):
        one_way = (4, build_roads.FLAG_ONEWAY, self.east[2], "Первая")
        patched = self.apply([one_way], [edit("road_attrs", self.line_over(self.east), {"oneway": 0})])
        self.assertFalse(patched[0][1] & build_roads.FLAG_ONEWAY)

    def test_flipped_road_is_matched_against_the_copy(self):
        # Склейка развернула дорогу: «по линии правки» теперь «против» дороги.
        patched = self.apply([self.west], [edit("road_attrs", self.line_over(self.east), {"oneway": 1})])
        self.assertEqual(patched[0][2], list(reversed(self.west[2])))

    def test_name_renames_the_road_and_is_remembered_for_search(self):
        edits = [edit("road_attrs", self.line_over(self.east), {"name": "Новая"})]
        patched = self.apply([self.east], edits)
        self.assertEqual(patched[0][3], "Новая")
        self.assertEqual(build_roads.RENAMES[0]["old"], "Первая")
        self.assertEqual(build_roads.RENAMES[0]["new"], "Новая")

    def test_other_roads_are_left_alone(self):
        far = road(4, [(41.310, 69.250), (41.310, 69.252)], "Далёкая")
        patched = self.apply([self.east, far], [edit("road_attrs", self.line_over(self.east), {"cls": 6})])
        self.assertEqual(patched[1], far)

    def test_bad_properties_have_reasons(self):
        cases = [({"cls": 99}, "класс"), ({"oneway": 7}, "односторонность"),
                 ({"surface": "gold"}, "покрытие"), ({}, "ни одного свойства")]
        for props, word in cases:
            edits = [edit("road_attrs", self.line_over(self.east), props)]
            build_roads.report_start(edits)
            build_roads.apply_edits([self.east], edits)
            row = reason_of(edits)
            self.assertFalse(row["applied"], props)
            self.assertIn(word, row["reason"])

    def test_edit_under_no_road_is_lost(self):
        edits = [edit("road_attrs", [[69.40, 41.40], [69.41, 41.40]], {"cls": 6})]
        build_roads.report_start(edits)
        build_roads.apply_edits([self.east], edits)
        self.assertIn("нет дороги", reason_of(edits)["reason"])

    def test_parallel_carriageway_is_not_touched(self):
        # Встречная проезжая в 28 м от копии — другая дорога, даже вдоль неё.
        other = road(4, [(41.30025, 69.250), (41.30025, 69.252)], "Первая")
        patched = self.apply([self.east, other],
                             [edit("road_attrs", self.line_over(self.east), {"cls": 6})])
        self.assertEqual(patched[0][0], 6)
        self.assertEqual(patched[1][0], 4)

    def test_point_geometry_works_too(self):
        patched = self.apply([self.east], [edit("road_attrs", [69.2510, 41.3001], {"cls": 5})])
        self.assertEqual(patched[0][0], 5)


class LaneLayoutTests(unittest.TestCase):
    def setUp(self):
        build_roads.reset_hand_state()
        self.east = road(3, [(41.300, 69.250), (41.300, 69.252)], "Проспект")
        self.line = [list(p) for p in self.east[2]]

    def lanes(self, *specs):
        return [{"turns": t, "bus": b, "line_left": l} for t, b, l in specs]

    def apply(self, roads, edits):
        build_roads.report_start(edits)
        return build_roads.apply_edits(roads, edits)

    def test_two_way_layout_sets_lanes_meta_and_flags(self):
        props = {"fwd": self.lanes(("left", False, "solid"), ("through", True, "dashed")),
                 "bwd": self.lanes(("through", False, "solid"), ("right", False, "dashed")),
                 "centre": "double"}
        patched, applied, _ = self.apply([self.east], [edit("lane_layout", self.line, props)])
        self.assertEqual(applied, 1)
        self.assertEqual(build_roads.lanes_of(patched[0][1]), 4)
        self.assertTrue(patched[0][1] & build_roads.FLAG_LANES_TAGGED)
        meta = build_roads.HAND_META[0]
        self.assertEqual((meta["fwd"], meta["bwd"]), (2, 2))
        self.assertEqual(meta["bus_fwd"], (1,))
        self.assertEqual(meta["bus_fwd_n"], 2)
        self.assertEqual(meta["centre"], "double")
        self.assertTrue(meta["hand"])
        self.assertNotIn("bus_bwd", meta)

    def test_solid_dividers_come_from_line_left_of_inner_lanes(self):
        props = {"fwd": self.lanes(("", False, None), ("", False, "solid"), ("", False, "double"),
                                   ("", False, "dashed")),
                 "bwd": self.lanes(("", False, None))}
        self.apply([self.east], [edit("lane_layout", self.line, props)])
        self.assertEqual(build_roads.HAND_META[0]["solid_fwd"], (1, 2))

    def test_oneway_layout_has_no_fwd_bwd_counts(self):
        one_way = (3, build_roads.FLAG_ONEWAY, self.east[2], "Проспект")
        props = {"fwd": self.lanes(("through", False, None), ("right", False, "dashed"))}
        patched, applied, _ = self.apply([one_way], [edit("lane_layout", self.line, props)])
        self.assertEqual(applied, 1)
        self.assertEqual(build_roads.lanes_of(patched[0][1]), 2)
        self.assertNotIn("fwd", build_roads.HAND_META[0])

    def test_oneway_road_refuses_oncoming_lanes(self):
        one_way = (3, build_roads.FLAG_ONEWAY, self.east[2], "Проспект")
        props = {"fwd": self.lanes(("", False, None)), "bwd": self.lanes(("", False, None))}
        edits = [edit("lane_layout", self.line, props)]
        _, _, missed = self.apply([one_way], edits)
        self.assertEqual(missed, 1)
        self.assertIn("односторонней", reason_of(edits)["reason"])
        self.assertEqual(build_roads.HAND_META, {})

    def test_too_many_lanes_for_the_class_are_refused(self):
        yard = road(7, [(41.300, 69.250), (41.300, 69.252)])
        props = {"fwd": self.lanes(*[("", False, None)] * 2),
                 "bwd": self.lanes(*[("", False, None)] * 2)}
        edits = [edit("lane_layout", self.line, props)]
        self.apply([yard], edits)
        self.assertIn("не бывает больше", reason_of(edits)["reason"])

    def test_two_way_needs_both_sides(self):
        edits = [edit("lane_layout", self.line, {"fwd": self.lanes(("", False, None))})]
        self.apply([self.east], edits)
        self.assertIn("в обе стороны", reason_of(edits)["reason"])

    def test_unknown_turn_and_line_are_refused(self):
        for lane, word in ((("flying", False, None), "направление"),
                           (("", False, "wavy"), "линия")):
            props = {"fwd": self.lanes(lane), "bwd": self.lanes(("", False, None))}
            edits = [edit("lane_layout", self.line, props)]
            self.apply([self.east], edits)
            self.assertIn(word, reason_of(edits)["reason"])

    def test_flipped_road_swaps_directions(self):
        west = road(3, [(41.300, 69.252), (41.300, 69.250)], "Проспект")
        props = {"fwd": self.lanes(("", True, None)),
                 "bwd": self.lanes(("", False, None), ("", False, "dashed"))}
        self.apply([west], [edit("lane_layout", self.line, props)])
        meta = build_roads.HAND_META[0]
        self.assertEqual((meta["fwd"], meta["bwd"]), (2, 1))
        self.assertEqual(meta["bus_bwd"], (0,))

    def test_turns_become_arrow_rows_at_the_road_end(self):
        props = {"fwd": self.lanes(("left", False, None), ("through;right", False, "dashed")),
                 "bwd": self.lanes(("", False, None))}
        self.apply([self.east], [edit("lane_layout", self.line, props)])
        self.assertEqual(len(build_roads.HAND_ARROWS), 1)
        spot, turns, heading = build_roads.HAND_ARROWS[0]
        self.assertEqual(turns, [build_roads.TURN_LEFT, build_roads.TURN_THROUGH_RIGHT])
        self.assertAlmostEqual(heading, 90.0, places=0)
        self.assertGreater(spot[0], 69.2515)          # у восточного конца

    def test_backward_arrows_stand_at_the_start(self):
        props = {"fwd": self.lanes(("", False, None)),
                 "bwd": self.lanes(("left", False, None))}
        self.apply([self.east], [edit("lane_layout", self.line, props)])
        spot, turns, heading = build_roads.HAND_ARROWS[0]
        self.assertAlmostEqual(heading, 270.0, places=0)
        self.assertLess(spot[0], 69.2505)

    def test_layout_without_turns_draws_no_arrows_and_keeps_osm(self):
        props = {"fwd": self.lanes(("", False, None)), "bwd": self.lanes(("", False, None))}
        self.apply([self.east], [edit("lane_layout", self.line, props)])
        self.assertEqual(build_roads.HAND_ARROWS, [])
        self.assertEqual(build_roads.HAND_ARROW_CLEAR, [])

    def test_hand_arrows_displace_osm_arrows_at_the_same_approach(self):
        props = {"fwd": self.lanes(("left", False, None), ("through", False, None)),
                 "bwd": self.lanes(("", False, None))}
        self.apply([self.east], [edit("lane_layout", self.line, props)])
        end = self.east[2][-1]
        near_same = ((end[0] - 0.0001, end[1]), [build_roads.TURN_THROUGH], 90.0)
        near_other_way = ((end[0] - 0.0001, end[1]), [build_roads.TURN_THROUGH], 270.0)
        far = ((end[0] - 0.01, end[1]), [build_roads.TURN_THROUGH], 90.0)
        kept = build_roads.drop_replaced_arrows([near_same, near_other_way, far])
        self.assertEqual(kept, [near_other_way, far])

    def test_hand_meta_replaces_osm_lane_keys_only(self):
        build_roads.HAND_META.clear()
        build_roads.HAND_META[0] = {"hand": True, "fwd": 2, "bwd": 1}
        roads = [self.east]
        osm = {id(self.east): {"fwd": 3, "bwd": 3, "bus_fwd": (0,), "bus_fwd_n": 3,
                               "width": 14.0, "placement_slot": 1.0}}
        merged = build_roads.merge_hand_meta(roads, osm)[id(self.east)]
        self.assertEqual((merged["fwd"], merged["bwd"]), (2, 1))
        self.assertNotIn("bus_fwd", merged)
        self.assertEqual(merged["width"], 14.0)
        self.assertEqual(merged["placement_slot"], 1.0)

    def test_marking_specs_use_hand_centre_and_buses(self):
        meta = {"hand": True, "fwd": 2, "bwd": 2, "centre": "double", "bus_fwd": (1,), "bus_fwd_n": 2}
        yard = road(6, [(41.300, 69.250), (41.300, 69.252)])
        yard = (6, build_roads.with_lanes(0, 4), yard[2], "")
        specs, width = build_mvt._marking_specs(yard, {id(yard): 14.0}, {id(yard): meta})
        centres = [s for s in specs if s[1]]
        self.assertEqual(len(centres), 1)
        self.assertTrue(centres[0][3], "двойная осевая")
        solid = [s for s in specs if not s[1] and s[2]]
        self.assertEqual(len(solid), 1, "граница автобусной полосы всегда сплошная")

    def test_marking_specs_centre_none_and_dashed(self):
        for centre, want in (("none", 0), ("dashed", 1)):
            meta = {"hand": True, "fwd": 2, "bwd": 2, "centre": centre}
            street = (4, build_roads.with_lanes(0, 4), [(69.25, 41.3), (69.252, 41.3)], "")
            specs, _ = build_mvt._marking_specs(street, {id(street): 14.0}, {id(street): meta})
            centres = [s for s in specs if s[1]]
            self.assertEqual(len(centres), want)
            if want:
                self.assertEqual(centres[0][1], build_mvt.CENTRE_DASHED)
                self.assertFalse(centres[0][3])

    def test_marking_specs_unchanged_without_hand_meta(self):
        meta = {"fwd": 2, "bwd": 2}
        yard = (6, build_roads.with_lanes(0, 4), [(69.25, 41.3), (69.252, 41.3)], "")
        specs, _ = build_mvt._marking_specs(yard, {id(yard): 14.0}, {id(yard): meta})
        self.assertEqual(specs, [])


class HideTests(unittest.TestCase):
    def test_hide_generated_light_hides_the_osm_light(self):
        edits = [edit("hide_generated", [69.25, 41.3], {"what": "light"})]
        build_roads.report_start(edits)
        point = (build_roads.POINT_TRAFFIC_LIGHT, 0, [(69.25001, 41.30001)])
        self.assertEqual(build_roads.hide_points([point], edits), [])
        self.assertTrue(reason_of(edits)["applied"])

    def test_hide_light_far_from_any_light_is_lost(self):
        edits = [edit("hide_generated", [69.25, 41.3], {"what": "light"})]
        build_roads.report_start(edits)
        build_roads.hide_points([(build_roads.POINT_TRAFFIC_LIGHT, 0, [(69.26, 41.31)])], edits)
        self.assertFalse(reason_of(edits)["applied"])

    def test_paint_hides_a_line_near_the_point_only(self):
        edits = [edit("hide_generated", [69.25, 41.3], {"what": "stop_line"})]
        build_roads.report_start(edits)
        build_roads.prepare_hides(edits)
        near = [(69.24995, 41.30001), (69.25005, 41.30001)]
        far = [(69.2600, 41.3100), (69.2601, 41.3100)]
        self.assertFalse(build_roads.paint_hidden("stop_line", far))
        self.assertFalse(build_roads.paint_hidden("crossing", near), "другой вид не скрывается")
        self.assertTrue(build_roads.paint_hidden("stop_line", near))
        build_roads.finish_hides()
        self.assertTrue(reason_of(edits)["applied"])

    def test_paint_hide_without_target_is_lost_at_finish(self):
        edits = [edit("hide_generated", [69.25, 41.3], {"what": "crossing"})]
        build_roads.report_start(edits)
        build_roads.prepare_hides(edits)
        build_roads.finish_hides()
        self.assertIn("нет такой разметки", reason_of(edits)["reason"])

    def test_unknown_what_is_refused(self):
        edits = [edit("hide_generated", [69.25, 41.3], {"what": "sky"}),
                 edit("area_hide", [69.25, 41.3], {"what": "tree"}, 2)]
        build_roads.report_start(edits)
        build_roads.prepare_hides(edits)
        for row in build_roads.edits_report():
            self.assertFalse(row["applied"])

    def test_area_hide_island_by_point_inside(self):
        edits = [edit("area_hide", [69.2500, 41.3000], {"what": "island"})]
        build_roads.report_start(edits)
        build_roads.prepare_hides(edits)
        ring = [(69.2499, 41.2999), (69.2501, 41.2999), (69.2501, 41.3001), (69.2499, 41.3001)]
        elsewhere = [(69.26, 41.31), (69.261, 41.31), (69.261, 41.311)]
        self.assertFalse(build_roads.area_hidden("island", elsewhere))
        self.assertFalse(build_roads.area_hidden("building", ring))
        self.assertTrue(build_roads.area_hidden("island", ring))
        build_roads.finish_hides()
        self.assertTrue(reason_of(edits)["applied"])

    def test_area_hide_that_covers_nothing_is_lost(self):
        edits = [edit("area_hide", [69.25, 41.3], {"what": "building"})]
        build_roads.report_start(edits)
        build_roads.prepare_hides(edits)
        build_roads.finish_hides()
        self.assertIn("нет такого контура", reason_of(edits)["reason"])

    def test_houses_stream_skips_a_hidden_building(self):
        with tempfile.TemporaryDirectory() as folder:
            source = os.path.join(folder, "houses.geojsonl")
            ring = [[69.2500, 41.3000], [69.2504, 41.3000], [69.2504, 41.3004], [69.2500, 41.3004],
                    [69.2500, 41.3000]]
            other = [[69.2600, 41.3000], [69.2604, 41.3000], [69.2604, 41.3004], [69.2600, 41.3004],
                     [69.2600, 41.3000]]
            with open(source, "w", encoding="utf-8") as handle:
                for shape in (ring, other):
                    handle.write(json.dumps({"type": "Feature", "properties": {"building": "yes"},
                                             "geometry": {"type": "Polygon", "coordinates": [shape]}}) + "\n")

            def count(edits):
                build_roads.report_start(edits)
                build_roads.prepare_hides(edits)
                out = os.path.join(folder, "t%d" % len(os.listdir(folder)))
                os.makedirs(out)
                written = build_roads.stream_houses(source, out, 0.05)
                build_roads.finish_hides()
                return sum(meta["bytes"] for meta in written.values())

            edits = [edit("area_hide", [69.2502, 41.3002], {"what": "building"})]
            hidden = count(edits)
            self.assertTrue(reason_of(edits)["applied"])
            self.assertLess(hidden, count([]), "дом скрыт — файл тоньше")


class FullBuildTests(unittest.TestCase):
    """Сборка целиком по правкам: отчёт ложится рядом с тайлами, разметка и
    разворот доходят до MVT."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)
        self.puts = []
        original = build_mvt._put

        def spy(buckets, zoom, layer, kind, shape, props):
            self.puts.append((layer, kind, shape, dict(props)))
            return original(buckets, zoom, layer, kind, shape, props)
        build_mvt._put = spy
        self.addCleanup(setattr, build_mvt, "_put", original)

    def feature(self, coords, props):
        return {"type": "Feature", "properties": props,
                "geometry": {"type": "LineString", "coordinates": coords}}

    def avenue(self, extra=()):
        main = {"highway": "primary", "name": "Навои", "oneway": "yes", "lanes": "3"}
        return [
            self.feature([[69.250, LAT1], [69.2535, LAT1], [69.257, LAT1]], main),
            self.feature([[69.257, LAT2], [69.2535, LAT2], [69.250, LAT2]], main),
            self.feature([[69.250, LAT2], [69.250, LAT1]], {"highway": "secondary", "name": "А", "lanes": "2"}),
            self.feature([[69.257, LAT1], [69.257, LAT2]], {"highway": "secondary", "name": "Б", "lanes": "2"}),
        ] + list(extra)

    def run_build(self, features, edits, extra_args=()):
        roads = os.path.join(self.dir, "roads.geojsonl")
        with open(roads, "w", encoding="utf-8") as handle:
            for item in features:
                handle.write(json.dumps(item) + "\n")
        path = os.path.join(self.dir, "edits.json")
        with open(path, "w", encoding="utf-8") as handle:
            json.dump({"version": 1, "items": edits}, handle, ensure_ascii=False)
        out = os.path.join(self.dir, "out%d" % len(os.listdir(self.dir)))
        argv = ["build_roads.py", "--in", roads, "--edits", path, "--tiles", out] + list(extra_args)
        del self.puts[:]
        saved, sys.argv = sys.argv, argv
        stdout, sys.stdout = sys.stdout, io.StringIO()
        try:
            build_roads.main()
            log = sys.stdout.getvalue()
        finally:
            sys.argv, sys.stdout = saved, stdout
        report = read_json(os.path.join(out, "edits_report.json"))
        return out, {row["id"]: row for row in report}, log

    def strips(self):
        found = []
        for layer, kind, shape, props in self.puts:
            if layer == "surface" and props.get("kind") == build_roads.AREA_MEDIAN:
                xs = [point[0] for point in shape]
                found.append((min(xs), max(xs)))
        return sorted(found)

    def test_report_file_lands_next_to_tiles_and_names_each_edit(self):
        edits = [edit("lanes", [69.9, 41.9], {"lanes": 3}, 11),
                 edit("lanes", [69.2501, LAT1], {"lanes": 3}, 12)]
        out, report, log = self.run_build(self.avenue(), edits)
        self.assertEqual(sorted(report), [11, 12])
        self.assertFalse(report[11]["applied"])
        self.assertEqual(report[11]["reason"], "дальше 25 м от дороги")
        self.assertTrue(report[12]["applied"])
        self.assertIn("отчёт по правкам: 2, не легло 1", log)

    def test_report_is_deterministic_between_builds(self):
        edits = [edit("lanes", [69.9, 41.9], {"lanes": 3}, 11)]
        first = self.run_build(self.avenue(), edits)[0]
        second = self.run_build(self.avenue(), edits)[0]
        self.assertEqual(read_json(os.path.join(first, "edits_report.json")),
                         read_json(os.path.join(second, "edits_report.json")))
        with open(os.path.join(first, "edits_report.json"), "rb") as one, \
                open(os.path.join(second, "edits_report.json"), "rb") as two:
            self.assertEqual(one.read(), two.read())

    def test_build_without_edits_writes_an_empty_report(self):
        out, report, _ = self.run_build(self.avenue(), [])
        self.assertEqual(report, {})

    def test_u_turn_gap_cuts_the_median_and_adds_arrow(self):
        _, base_report, _ = self.run_build(self.avenue(), [], ["--mvt"])
        base = self.strips()
        uturn = edit("u_turn", [69.2535, (LAT1 + LAT2) / 2], {"allow": True, "gap_m": 16}, 31)
        _, report, _ = self.run_build(self.avenue(), [uturn], ["--mvt"])
        self.assertTrue(report[31]["applied"], report[31])
        cut = self.strips()
        self.assertGreater(len(cut), len(base), "разделительная разрезана разрывом")
        left = max(b[1] for b in cut if b[1] <= 69.2535)
        right = min(a[0] for a in cut if a[0] >= 69.2535)
        width = (right - left) * 111_320 * 0.755
        self.assertGreater(width, 10)
        self.assertLess(width, 30)
        arrows = [p for p in self.puts if p[0] == "arrows" and p[3].get("turn") == build_roads.TURN_UTURN]
        self.assertEqual(len(arrows), 1)
        self.assertEqual(arrows[0][3]["li"], 0, "стрелка в левой полосе")

    def test_old_u_turn_edit_with_lanes_is_treated_as_allowed(self):
        old = edit("u_turn", [69.2535, (LAT1 + LAT2) / 2], {"lanes": 2}, 32)
        _, report, _ = self.run_build(self.avenue(), [old], ["--mvt"])
        self.assertTrue(report[32]["applied"])
        self.assertTrue(any(p[0] == "arrows" and p[3].get("turn") == build_roads.TURN_UTURN
                            for p in self.puts))

    def test_u_turn_pocket_adds_a_road_in_the_median(self):
        plain = edit("u_turn", [69.2535, (LAT1 + LAT2) / 2], {"allow": True}, 33)
        self.run_build(self.avenue(), [plain], ["--mvt"])
        without = sum(1 for p in self.puts if p[0] == "roads")
        pocket = edit("u_turn", [69.2535, (LAT1 + LAT2) / 2], {"allow": True, "pocket": True}, 34)
        self.run_build(self.avenue(), [pocket], ["--mvt"])
        self.assertEqual(sum(1 for p in self.puts if p[0] == "roads"), without + 1)

    def test_u_turn_far_from_a_median_is_lost(self):
        far = edit("u_turn", [69.30, 41.40], {"allow": True}, 35)
        _, report, _ = self.run_build(self.avenue(), [far], ["--mvt"])
        self.assertFalse(report[35]["applied"])
        self.assertIn("встречных проезжих", report[35]["reason"])

    def test_u_turn_false_closes_an_osm_crossover(self):
        link = self.feature([[69.2535, LAT1], [69.2535, LAT2]], {"highway": "residential"})
        self.run_build(self.avenue([link]), [], ["--mvt"])
        before = self.strips()
        close = edit("u_turn", [69.2535, (LAT1 + LAT2) / 2], {"allow": False}, 36)
        _, report, _ = self.run_build(self.avenue([link]), [close], ["--mvt"])
        self.assertTrue(report[36]["applied"])
        self.assertLess(len(self.strips()), len(before), "разрыв закрыт: полоса целая")

    def test_lane_layout_reaches_the_markings_and_arrows(self):
        layout = edit("lane_layout", [[69.2505, LAT1], [69.2530, LAT1]], {
            "fwd": [{"turns": "left", "bus": False, "line_left": None},
                    {"turns": "through", "bus": True, "line_left": "dashed"},
                    {"turns": "through;right", "bus": False, "line_left": "solid"}]}, 41)
        _, report, _ = self.run_build(self.avenue(), [layout], ["--mvt"])
        self.assertTrue(report[41]["applied"], report[41])
        turns = sorted(p[3]["turn"] for p in self.puts if p[0] == "arrows" and "bus" not in p[3])
        self.assertEqual(turns, sorted([build_roads.TURN_LEFT, build_roads.TURN_THROUGH,
                                        build_roads.TURN_THROUGH_RIGHT]))
        self.assertTrue(any(p[0] == "arrows" and p[3].get("bus") for p in self.puts),
                        "значок «А» на автобусной полосе")
        self.assertTrue(any(p[0] == "markings" and p[3].get("solid") for p in self.puts),
                        "сплошная граница")

    def test_hide_generated_light_and_stop_line_report(self):
        signal = {"type": "Feature", "properties": {"highway": "traffic_signals"},
                  "geometry": {"type": "Point", "coordinates": [69.250, LAT1]}}
        points = os.path.join(self.dir, "points.geojsonl")
        with open(points, "w", encoding="utf-8") as handle:
            handle.write(json.dumps(signal) + "\n")
        hide = edit("hide_generated", [69.250, LAT1], {"what": "light"}, 51)
        far = edit("hide_generated", [69.40, 41.40], {"what": "stop_line"}, 52)
        _, report, _ = self.run_build(self.avenue(), [hide, far], ["--mvt", "--points", points])
        self.assertTrue(report[51]["applied"])
        self.assertFalse(report[52]["applied"])
        self.assertIn("нет такой разметки", report[52]["reason"])

    def test_road_attrs_name_flows_into_search_streets(self):
        edits = [edit("road_attrs", [[69.2505, LAT1], [69.2530, LAT1]], {"name": "Новая улица"}, 61)]
        out, report, _ = self.run_build(self.avenue(), edits)
        self.assertTrue(report[61]["applied"])
        found = False
        for name in os.listdir(out):
            if name.endswith("_u.json"):
                payload = read_json(os.path.join(out, name))
                found |= any("Новая улица" in [s["n"]] + s.get("a", []) for s in payload["streets"])
        self.assertTrue(found, "новое имя дороги найдётся поиском")

    def test_addresses_venues_aliases_end_to_end(self):
        addresses = os.path.join(self.dir, "addresses.geojsonl")
        with open(addresses, "w", encoding="utf-8") as handle:
            handle.write(json.dumps({"type": "Feature",
                                     "properties": {"addr:street": "Навои", "addr:housenumber": "1"},
                                     "geometry": {"type": "Point", "coordinates": [69.2510, 41.3001]}}) + "\n")
        venues = os.path.join(self.dir, "venues.geojsonl")
        with open(venues, "w", encoding="utf-8") as handle:
            handle.write(json.dumps({"type": "Feature",
                                     "properties": {"amenity": "pharmacy", "name": "Старая аптека"},
                                     "geometry": {"type": "Point", "coordinates": [69.2520, 41.3002]}}) + "\n")
        ref = build_roads.venue_ref(8, 41.3002, 69.2520)
        edits = [
            edit("address", [69.25101, 41.30011], {"street": "Навои", "number": "1А",
                                                   "entrance": [41.30015, 69.25105]}, 71),
            edit("address", [69.2530, 41.3001], {"street": "Навои", "number": "5"}, 72),
            edit("address", [69.2540, 41.3001], {"street": "", "number": "7"}, 73),
            edit("venue", [69.2520, 41.3002], {"op": "rename", "ref": ref, "name": "Новая аптека"}, 74),
            edit("venue", [69.2521, 41.3003], {"op": "add", "kind": 3, "name": "Мойка"}, 75),
            edit("venue", [69.2520, 41.3002], {"op": "remove", "ref": "8:9:9"}, 76),
            edit("street_alias", [[69.2505, LAT1], [69.2530, LAT1]],
                 {"street": "Навои", "alias": "Старый проспект", "old": True}, 77),
            edit("street_alias", [[69.2505, LAT1], [69.2530, LAT1]],
                 {"street": "Несуществующая", "alias": "Х"}, 78),
        ]
        out, report, _ = self.run_build(
            self.avenue(), edits, ["--addresses", addresses, "--venues", venues, "--allow-no-metro"])
        self.assertTrue(report[71]["applied"], report[71])
        self.assertTrue(report[72]["applied"])
        self.assertFalse(report[73]["applied"])
        self.assertEqual(report[73]["reason"], "улица не указана")
        self.assertTrue(report[74]["applied"])
        self.assertTrue(report[75]["applied"])
        self.assertFalse(report[76]["applied"])
        self.assertIn("не найдено", report[76]["reason"])
        self.assertTrue(report[77]["applied"], report[77])
        self.assertFalse(report[78]["applied"])
        files = {}
        for name in os.listdir(out):
            if name.startswith("road2_") and name.endswith(".json") and name[6:-5].rsplit("_", 1)[-1] in "auv":
                files[name] = read_json(os.path.join(out, name))
        addr = [v for n, v in files.items() if n.endswith("_a.json")][0]
        street = [s for s in addr["streets"] if s["n"] == "Навои"][0]
        self.assertEqual(sorted(street["h"]), ["1А", "5"], "адрес OSM заменён, а не дублирован")
        self.assertIn("e", street)
        entry = street["e"][0]
        self.assertEqual(street["h"][entry[0]], "1А")
        self.assertEqual(entry[1:], [round(41.30015 * 1e5), round(69.25105 * 1e5)])
        self.assertIn("Старый проспект", street.get("o", []))
        shops = [v for n, v in files.items() if n.endswith("_v.json")][0]["venues"]
        names = sorted(row[1] for row in shops if row[0] in (3, 8))
        self.assertEqual(names, ["Мойка", "Новая аптека"])
        renamed = [row for row in shops if row[1] == "Новая аптека"][0]
        self.assertEqual(renamed[5], ["Старая аптека"], "прежнее имя — «бывш.»")


class AddressEditTests(unittest.TestCase):
    def rows(self):
        return [("Улица", "1", 69.2500, 41.3000), ("Улица", "3", 69.2510, 41.3000)]

    def test_new_address_replaces_the_nearest_osm_row(self):
        edits = [edit("address", [69.25001, 41.30001], {"street": "Улица", "number": "1Б"})]
        build_roads.report_start(edits)
        out = build_roads.apply_address_edits(self.rows(), edits)
        self.assertEqual(sorted(row[1] for row in out), ["1Б", "3"])

    def test_address_on_an_empty_place_is_added(self):
        edits = [edit("address", [69.2600, 41.3100], {"street": "Новая", "number": "9"})]
        build_roads.report_start(edits)
        out = build_roads.apply_address_edits(self.rows(), edits)
        self.assertEqual(len(out), 3)

    def test_entrance_swapped_axes_are_understood(self):
        # Контракт — [lat, lon]; перепутанные оси узнаются: страна в 37–46° с.ш.
        for entrance in ([41.30005, 69.25003], [69.25003, 41.30005]):
            edits = [edit("address", [69.2500, 41.3000], {"street": "У", "number": "1", "entrance": entrance})]
            build_roads.report_start(edits)
            out = build_roads.apply_address_edits([], edits)
            self.assertAlmostEqual(out[0][4][0], 69.25003, places=6)
            self.assertAlmostEqual(out[0][4][1], 41.30005, places=6)

    def test_far_entrance_is_refused(self):
        edits = [edit("address", [69.2500, 41.3000],
                      {"street": "У", "number": "1", "entrance": [41.31, 69.26]})]
        build_roads.report_start(edits)
        self.assertEqual(build_roads.apply_address_edits([], edits), [])
        self.assertIn("точка входа", reason_of(edits)["reason"])

    def test_missing_number_and_street_have_reasons(self):
        edits = [edit("address", [69.25, 41.3], {"street": "У", "number": ""}, 1),
                 edit("address", [69.25, 41.3], {"street": "", "number": "1"}, 2),
                 edit("address", [], {"street": "У", "number": "1"}, 3)]
        build_roads.report_start(edits)
        build_roads.apply_address_edits([], edits)
        rows = {row["id"]: row["reason"] for row in build_roads.edits_report()}
        self.assertEqual(rows[1], "номер дома не указан")
        self.assertEqual(rows[2], "улица не указана")
        self.assertIn("нет точки", rows[3])

    def test_entrance_goes_to_an_optional_key_old_decoder_skips(self):
        rows = [("Улица", "1", 69.2500, 41.3000, (69.25004, 41.30004)), ("Улица", "2", 69.2501, 41.3000)]
        payload = list(build_roads.addresses_by_cell(rows).values())[0]
        street = payload["streets"][0]
        self.assertEqual(set(street), {"n", "h", "p", "e"})
        self.assertEqual(len(street["p"]), 2 * len(street["h"]), "n/h/p читаются как раньше")
        self.assertEqual(street["e"], [[0, round(41.30004 * 1e5), round(69.25004 * 1e5)]])

    def test_no_entrance_key_without_entrances(self):
        payload = list(build_roads.addresses_by_cell(self.rows()).values())[0]
        self.assertNotIn("e", payload["streets"][0])


class VenueEditTests(unittest.TestCase):
    def rows(self):
        return [(8, "Аптека", 69.2500, 41.3000), (1, "АЗС", 69.2600, 41.3100, ["Gas"], ["Старая АЗС"])]

    def apply(self, edits, rows=None, final=True):
        build_roads.report_start(edits)
        return build_roads.apply_venue_edits(rows if rows is not None else self.rows(), edits, final)

    def test_ref_is_kind_and_integer_coordinates_of_the_v_file(self):
        self.assertEqual(build_roads.venue_ref(8, 41.3, 69.25), "8:4130000:6925000")
        self.assertEqual(build_roads.parse_venue_ref("8:4130000:6925000"), (8, 69.25, 41.3))
        self.assertIsNone(build_roads.parse_venue_ref("мусор"))

    def test_ref_matches_the_row_written_to_the_v_file(self):
        rows = self.rows()
        payload = list(build_roads.venues_by_cell(rows).values())
        written = [r for cell in payload for r in cell["venues"] if r[0] == 8][0]
        self.assertEqual(build_roads.venue_ref(written[0], written[2] / 1e5, written[3] / 1e5),
                         "8:%d:%d" % (written[2], written[3]))

    def test_rename_moves_the_old_name_to_olds(self):
        ref = build_roads.venue_ref(8, 41.3000, 69.2500)
        out, _ = self.apply([edit("venue", [69.25, 41.3], {"op": "rename", "ref": ref, "name": "Аптека 24"})])
        row = [r for r in out if r[0] == 8][0]
        self.assertEqual(row[1], "Аптека 24")
        self.assertEqual(row[5], ["Аптека"])

    def test_move_remove_kind_add(self):
        ref = build_roads.venue_ref(8, 41.3000, 69.2500)
        out, _ = self.apply([edit("venue", [69.2501, 41.3001], {"op": "move", "ref": ref})])
        moved = [r for r in out if r[0] == 8][0]
        self.assertEqual((moved[2], moved[3]), (69.2501, 41.3001))
        out, _ = self.apply([edit("venue", [69.25, 41.3], {"op": "remove", "ref": ref})])
        self.assertEqual([r[0] for r in out], [1])
        out, _ = self.apply([edit("venue", [69.25, 41.3], {"op": "kind", "ref": ref, "kind": 18})])
        self.assertEqual(sorted(r[0] for r in out), [1, 18])
        out, _ = self.apply([edit("venue", [69.27, 41.32], {"op": "add", "kind": 10, "name": "Магазин",
                                                           "alts": ["Shop"]})])
        added = [r for r in out if r[0] == 10][0]
        self.assertEqual(added[4], ["Shop"])

    def test_ref_tolerates_osm_nudging_the_point(self):
        ref = build_roads.venue_ref(8, 41.30002, 69.25002)       # 3 м от записи
        out, _ = self.apply([edit("venue", [69.25, 41.3], {"op": "remove", "ref": ref})])
        self.assertEqual(len(out), 1)

    def test_lost_place_has_a_reason(self):
        ref = build_roads.venue_ref(8, 41.5, 69.5)
        edits = [edit("venue", [69.5, 41.5], {"op": "remove", "ref": ref})]
        self.apply(edits)
        self.assertIn("не найдено", reason_of(edits)["reason"])

    def test_not_found_on_first_pass_is_pending_not_lost(self):
        ref = build_roads.venue_ref(8, 41.5, 69.5)
        edits = [edit("venue", [69.5, 41.5], {"op": "remove", "ref": ref})]
        _, pending = self.apply(edits, final=False)
        self.assertEqual(pending, edits)
        self.assertTrue(reason_of(edits)["applied"])

    def test_bad_input_has_reasons(self):
        ref = build_roads.venue_ref(8, 41.3, 69.25)
        cases = [({"op": "fly"}, "операция"), ({"op": "add", "name": "Х"}, "нет вида"),
                 ({"op": "add", "kind": 3}, "нет названия"), ({"op": "add", "kind": 99, "name": "Х"}, "от 1 до 23"),
                 ({"op": "rename", "ref": ref, "name": ""}, "пустое"), ({"op": "rename", "ref": "мусор"}, "отпечаток"),
                 ({"op": "kind", "ref": ref}, "не задан")]
        for props, word in cases:
            edits = [edit("venue", [69.25, 41.3], props)]
            self.apply(edits)
            row = reason_of(edits)
            self.assertFalse(row["applied"], props)
            self.assertIn(word, row["reason"])

    def test_renamed_mall_goes_to_the_country_directory(self):
        rows = [(16, "Старый ТЦ", 69.2, 41.3), (21, "Вокзал", 69.3, 41.4)]
        ref = build_roads.venue_ref(16, 41.3, 69.2)
        out, _ = self.apply([edit("venue", [69.2, 41.3], {"op": "rename", "ref": ref, "name": "Новый ТЦ"})], rows)
        directory = build_roads.country_directory(None, out)
        names = [row[1] for row in directory["venues"]]
        self.assertIn("Новый ТЦ", names)
        self.assertNotIn("Старый ТЦ", names)
        mall = [row for row in directory["venues"] if row[1] == "Новый ТЦ"][0]
        self.assertEqual(mall[5], ["Старый ТЦ"] if len(mall) > 5 else [], "прежнее имя — «бывш.»")

    def test_nameless_parking_is_allowed(self):
        out, _ = self.apply([edit("venue", [69.27, 41.32], {"op": "add", "kind": 2})])
        self.assertTrue(any(r[0] == 2 for r in out))


class StreetEditTests(unittest.TestCase):
    def setUp(self):
        build_roads.reset_hand_state()
        self.addresses = build_roads.addresses_by_cell(
            [("Навои", "1", 69.2500, 41.3000), ("Навои", "3", 69.2510, 41.3000)])
        key = build_roads.address_key(41.3, 69.25)
        self.streets = {key: {"version": 1, "streets": [{"n": "Беруни", "p": [4130000, 6925000], "c": 4}],
                              "crossings": {"names": [], "at": []}}}

    def row(self, street, alias, old=False, create=False, point=(69.2505, 41.3)):
        edit_ = edit("street_alias", [list(point)], {"street": street, "alias": alias, "old": old})
        return {"edit": edit_, "street": street, "alias": alias, "old": old, "point": point,
                "create": create, "code": 4}

    def test_alias_lands_on_the_address_street_and_on_u_street(self):
        rows = [self.row("Навои", "Алишер Навои"), self.row("Беруни", "Бывшая", old=True)]
        done, lost = search_names.apply_street_edits(self.addresses, self.streets, rows,
                                                     build_roads.address_key)
        self.assertEqual((done, lost), (2, []))
        street = list(self.addresses.values())[0]["streets"][0]
        self.assertEqual(street["a"], ["Алишер Навои"])
        record = list(self.streets.values())[0]["streets"][0]
        self.assertEqual(record["o"], ["Бывшая"])

    def test_missing_street_is_lost_unless_creating(self):
        done, lost = search_names.apply_street_edits(
            self.addresses, self.streets, [self.row("Нет такой", "Х")], build_roads.address_key)
        self.assertEqual((done, len(lost)), (0, 1))
        self.assertIn("рядом нет", lost[0][1])
        done, lost = search_names.apply_street_edits(
            self.addresses, self.streets, [self.row("", "Новая улица", create=True)],
            build_roads.address_key)
        self.assertEqual((done, lost), (1, []))
        names = [s["n"] for s in list(self.streets.values())[0]["streets"]]
        self.assertIn("Новая улица", names)

    def test_street_far_away_does_not_take_the_alias(self):
        row = self.row("Навои", "Х", point=(69.40, 41.40))
        done, lost = search_names.apply_street_edits(self.addresses, self.streets, [row], build_roads.address_key)
        self.assertEqual(done, 0)

    def test_rename_row_from_road_attrs_has_create_flag(self):
        road_ = road(4, [(41.300, 69.250), (41.300, 69.252)], "Старая")
        edits = [edit("name", [69.2510, 41.3001], {"name": "Новая"})]
        build_roads.report_start(edits)
        build_roads.apply_edits([road_], edits)
        rows = build_roads.street_edit_rows(edits)
        self.assertEqual((rows[0]["street"], rows[0]["alias"], rows[0]["create"]),
                         ("Старая", "Новая", True))

    def test_street_alias_needs_street_and_alias(self):
        edits = [edit("street_alias", [[69.25, 41.3], [69.251, 41.3]], {"street": "", "alias": "Х"})]
        build_roads.report_start(edits)
        self.assertEqual(build_roads.street_edit_rows(edits), [])
        self.assertFalse(reason_of(edits)["applied"])


class HandLaneIndexTests(unittest.TestCase):
    """Какие дороги правило ширины обязано оставить модератору."""
    def setUp(self):
        build_roads.reset_hand_state()
        self.east = road(6, [(41.300, 69.250), (41.300, 69.252)], "Улица")
        self.line = [list(p) for p in self.east[2]]

    def test_lanes_and_layout_edits_mark_the_road(self):
        build_roads.report_start([])
        build_roads.apply_edits([self.east], [edit("lanes", self.line, {"lanes": 2})])
        self.assertEqual(build_roads.HAND_LANE_INDEX, {0})

    def test_layout_marks_the_road(self):
        props = {"fwd": [{"turns": "", "bus": False, "line_left": None}],
                 "bwd": [{"turns": "", "bus": False, "line_left": None}]}
        edits = [edit("lane_layout", self.line, props)]
        build_roads.report_start(edits)
        build_roads.apply_edits([self.east], edits)
        self.assertEqual(build_roads.HAND_LANE_INDEX, {0})

    def test_class_edit_alone_does_not_lock_the_width(self):
        edits = [edit("road_attrs", self.line, {"cls": 5})]
        build_roads.report_start(edits)
        build_roads.apply_edits([self.east], edits)
        self.assertEqual(build_roads.HAND_LANE_INDEX, set())

    def test_reset_clears_it(self):
        build_roads.HAND_LANE_INDEX.add(3)
        build_roads.reset_hand_state()
        self.assertEqual(build_roads.HAND_LANE_INDEX, set())


if __name__ == "__main__":
    unittest.main()
