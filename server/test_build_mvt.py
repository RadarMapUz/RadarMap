import gzip
import json
import math
import os
import shutil
import tempfile
import unittest
from unittest.mock import patch

import build_mvt
import build_roads
import mvt
from test_mvt import parse, shapes_of


class BuildTests(unittest.TestCase):
    """MVT пишется из ТЕХ ЖЕ данных, что наш JSON, — не второй копией карты."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)

    def road(self, points, code=3, flags=0, name="Навои"):
        return (code, flags, points, name)

    def tiles(self):
        root = os.path.join(self.dir, "mvt")
        out = []
        for folder, _dirs, names in os.walk(root):
            for name in names:
                out.append(os.path.join(folder, name))
        return sorted(out)

    def parsed(self, path):
        with open(path, "rb") as handle:
            return parse(handle.read())

    def test_road_becomes_a_line_with_its_properties(self):
        made = build_mvt.build_mvt(
            [self.road([(69.28, 41.311), (69.281, 41.312)], code=3,
                       flags=build_mvt.FLAG_ONEWAY)], self.dir)
        self.assertTrue(made, "ни одного тайла")
        layers = self.parsed(self.tiles()[0])
        self.assertIn(build_mvt.LAYER_ROADS, layers)
        layer = layers[build_mvt.LAYER_ROADS]
        feature = layer["features"][0]
        self.assertEqual(feature["type"], mvt.LINESTRING)
        props = {layer["keys"][feature["tags"][i]]:
                 layer["values"][feature["tags"][i + 1]]
                 for i in range(0, len(feature["tags"]), 2)}
        self.assertEqual(props["cls"], 3)
        self.assertEqual(props["name"], "Навои")
        self.assertTrue(props["oneway"])
        self.assertIn("width", props)

    def test_layers_are_kept_apart(self):
        made = build_mvt.build_mvt(
            [self.road([(69.28, 41.311), (69.281, 41.312)])], self.dir,
            areas=[(build_mvt.AREA_HOUSE, 1,
                    [(69.280, 41.3110), (69.2805, 41.3110),
                     (69.2805, 41.3115), (69.280, 41.3115)]),
                   (1, 1, [(69.2802, 41.3112), (69.2807, 41.3112),
                           (69.2807, 41.3117)])],
            points=[(1, 0, [(69.2801, 41.3111)])])
        names = set()
        for path in self.tiles():
            names.update(self.parsed(path))
        # Разметка — осевая: дорога в фикстуре двусторонняя primary; у её
        # свободных кромок — тротуар.
        self.assertEqual(names, {build_mvt.LAYER_ROADS, build_mvt.LAYER_HOUSES,
                                 build_mvt.LAYER_LAND, build_mvt.LAYER_POINTS,
                                 build_mvt.LAYER_MARKINGS, build_mvt.LAYER_SIDEWALKS})

    def test_surface_carries_its_class(self):
        flags = 1 | (4 << build_mvt.SURFACE_CLASS_SHIFT)
        build_mvt.build_mvt([], self.dir, areas=[(build_mvt.AREA_ROAD, flags,
            [(69.280, 41.3110), (69.2805, 41.3110), (69.2805, 41.3115)])])
        layers = self.parsed(self.tiles()[0])
        layer = layers[build_mvt.LAYER_SURFACE]
        feature = layer["features"][0]
        props = {layer["keys"][feature["tags"][i]]:
                 layer["values"][feature["tags"][i + 1]]
                 for i in range(0, len(feature["tags"]), 2)}
        self.assertEqual(props["cls"], 4)
        self.assertEqual(feature["type"], mvt.POLYGON)

    def test_far_network_goes_to_its_own_zoom(self):
        build_mvt.build_mvt([], self.dir,
                            far=[self.road([(69.28, 41.311), (69.30, 41.32)])])
        paths = self.tiles()
        self.assertTrue(paths)
        for path in paths:
            self.assertIn(f"/mvt/{build_mvt.ZOOM_FAR}/", path)

    def test_road_across_a_border_lands_in_both_tiles(self):
        # Как у нас в JSON: дубль на границе дешевле, чем склейка на клиенте.
        far_apart = [(69.20, 41.30), (69.35, 41.30)]
        made = build_mvt.build_mvt([self.road(far_apart)], self.dir)
        self.assertGreater(len(made), 1, "дорога легла в один тайл")

    def test_long_segment_reaches_every_intermediate_tile(self):
        points = [(69.20, 41.30), (69.35, 41.30)]
        build_mvt.build_mvt([self.road(points)], self.dir)
        x0, y = mvt.tile_of(41.30, 69.20, build_mvt.ZOOM_DETAIL)
        x1, _ = mvt.tile_of(41.30, 69.35, build_mvt.ZOOM_DETAIL)
        for x in range(x0, x1 + 1):
            path = os.path.join(self.dir, "mvt", str(build_mvt.ZOOM_DETAIL),
                                str(x), f"{y}.mvt")
            self.assertTrue(os.path.exists(path), f"missing intermediate tile {x}/{y}")
            self.assertIn(build_mvt.LAYER_ROADS, self.parsed(path))

    def test_polygon_interior_reaches_tiles_without_vertices(self):
        polygon = [(69.20, 41.30), (69.35, 41.30),
                   (69.35, 41.40), (69.20, 41.40)]
        build_mvt.build_mvt([], self.dir, areas=[(1, 1, polygon)])
        x, y = mvt.tile_of(41.35, 69.27, build_mvt.ZOOM_DETAIL)
        path = os.path.join(self.dir, "mvt", str(build_mvt.ZOOM_DETAIL),
                            str(x), f"{y}.mvt")
        self.assertTrue(os.path.exists(path), "polygon interior is missing")
        self.assertIn(build_mvt.LAYER_LAND, self.parsed(path))

    def test_bytes_do_not_change_between_runs(self):
        # Недетерминированная сборка меняет байты каждую неделю, и всё, что
        # кэшируется по хэшу, качается заново.
        roads = [self.road([(69.280, 41.3110), (69.2805, 41.3112)]),
                 self.road([(69.2802, 41.3111), (69.2807, 41.3113)], name="Тест")]
        first = build_mvt.build_mvt(roads, self.dir)
        def read(path):
            with open(path, "rb") as handle:
                return handle.read()

        blobs = {p: read(p) for p in self.tiles()}
        second = build_mvt.build_mvt(list(reversed(roads)), self.dir)
        self.assertEqual(first, second)
        for path, blob in blobs.items():
            self.assertEqual(read(path), blob, path)

    def test_no_working_files_are_left(self):
        build_mvt.build_mvt([self.road([(69.28, 41.311), (69.281, 41.312)])],
                            self.dir)
        self.assertFalse(os.path.exists(os.path.join(self.dir, "_mvt")))

    def test_more_tiles_than_open_files(self):
        roads = [self.road([(69.0 + i * 0.02, 41.3), (69.005 + i * 0.02, 41.3)])
                 for i in range(12)]
        made = build_mvt.build_mvt(roads, self.dir, handles=3)
        self.assertGreater(len(made), 3)

    def test_empty_input_writes_nothing(self):
        self.assertEqual(build_mvt.build_mvt([], self.dir), {})
        self.assertEqual(self.tiles(), [])

    def test_stop_control_is_not_a_painted_line(self):
        flags = build_roads.point_flags(0, 12)
        self.assertEqual(build_mvt.point_properties(3, flags)["kind"], 7)
        self.assertFalse(build_mvt.point_properties(3, flags)["painted"])
        self.assertEqual(list(build_mvt.road_paint(3, flags, (69.28, 41.31))), [])

    def test_stop_paint_never_spans_unproven_two_way_road(self):
        flags = build_roads.point_flags(0, 12) | build_roads.PFLAG_PAINTED
        self.assertEqual(list(build_mvt.road_paint(3, flags, (69.28, 41.31))), [])
        line = list(build_mvt.road_paint(3, flags | build_roads.PFLAG_ONEWAY, (69.28, 41.31)))
        self.assertEqual(len(line), 1)
        self.assertAlmostEqual(line[0][0][1], line[0][1][1])
        self.assertAlmostEqual(build_roads.meters_between(*line[0]), 12, delta=.1)

    def test_crossing_paint_needs_explicit_markings(self):
        flags = build_roads.point_flags(90, 8)
        self.assertEqual(list(build_mvt.road_paint(5, flags, (69.28, 41.31))), [])
        stripes = list(build_mvt.road_paint(5, flags | build_roads.PFLAG_PAINTED, (69.28, 41.31)))
        self.assertEqual(len(stripes), 8)
        for a, b in stripes:
            self.assertAlmostEqual(a[1], b[1])
            self.assertAlmostEqual(build_roads.meters_between(a, b), 3, delta=.1)

    def test_detail_signals_keep_separate_approaches(self):
        road = self.road([(69.28, 41.30), (69.28, 41.32)])
        raw = [(1, 0, [(69.28, 41.3099)]), (1, 0, [(69.28, 41.3101)])]
        snapped, dropped = build_roads.snap_points(raw, [road])
        self.assertEqual(dropped, 0)
        self.assertEqual(len(snapped), 2)
        self.assertNotEqual(snapped[0][2], snapped[1][2])
        build_mvt.build_mvt([road], self.dir, points=snapped)
        features = [f for path in self.tiles()
                    for f in self.parsed(path).get(build_mvt.LAYER_POINTS, {}).get("features", [])]
        self.assertEqual(len(features), 2)

    def test_stop_line_tag_wins_regardless_of_property_order(self):
        self.assertEqual(build_roads.point_kind({"highway": "stop", "road_marking": "stop_line"}), 3)
        self.assertEqual(build_roads.point_kind({"road_marking": "stop_line", "highway": "stop"}), 3)

    def test_explicit_paint_survives_collection_and_snapping(self):
        path = os.path.join(self.dir, "points.geojsonl")
        with open(path, "w") as file:
            for props in [{"highway": "stop"}, {"road_marking": "stop_line"},
                          {"highway": "crossing", "crossing:markings": "zebra"}]:
                file.write(json.dumps({"type": "Feature", "properties": props,
                                       "geometry": {"type": "Point", "coordinates": [69.28, 41.31]}}) + "\n")
        raw = build_roads.collect_points(path)
        road = self.road([(69.28, 41.30), (69.28, 41.32)], flags=build_mvt.FLAG_ONEWAY)
        snapped, _ = build_roads.snap_points(raw, [road])
        self.assertEqual([build_mvt.point_properties(k, f)["kind"] for k, f, _ in snapped], [7, 3, 5])
        self.assertEqual([bool(f & build_roads.PFLAG_PAINTED) for _, f, _ in snapped], [False, True, True])
        self.assertTrue(all(f & build_roads.PFLAG_ONEWAY for _, f, _ in snapped))

    def test_only_confirmed_oneway_lanes_are_marked(self):
        points = [(69.28, 41.311), (69.282, 41.311)]
        tagged = build_mvt.FLAG_LANES_TAGGED | (3 << 4)
        self.assertEqual(list(build_mvt.lane_markings([self.road(points, flags=tagged)])), [])
        # Без данных о полосах младший класс не размечается (ширина — догадка).
        self.assertEqual(list(build_mvt.lane_markings([self.road(points, code=5, flags=build_mvt.FLAG_ONEWAY)])),
                         [])
        lines = list(build_mvt.lane_markings([self.road(points, flags=tagged | build_mvt.FLAG_ONEWAY)]))
        self.assertEqual(len(lines), 2)
        self.assertLess(lines[0][0][1], points[0][1])
        self.assertGreater(lines[1][0][1], points[0][1])

    def test_markings_stop_before_crossing_and_resume_after(self):
        center = (69.28, 41.311)
        flags = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (2 << 4)
        roads = [self.road([(69.278, 41.311), center], flags=flags),
                 self.road([center, (69.282, 41.311)], flags=flags),
                 self.road([(69.28, 41.309), center], name="Рашидов"),
                 self.road([center, (69.28, 41.313)], name="Рашидов")]
        lines = list(build_mvt.lane_markings(roads))
        before = [l for l in lines if max(p[0] for p in l) < center[0]]
        after = [l for l in lines if min(p[0] for p in l) > center[0]]
        self.assertEqual(len(before) + len(after), len(lines), "ничего не лежит в перекрёстке")
        self.assertTrue(before and after)
        self.assertLess(max(p[0] for l in before for p in l), center[0] - .00005)
        self.assertGreater(min(p[0] for l in after for p in l), center[0] + .00005)

    def test_approach_to_a_crossing_turns_solid(self):
        # Подход к перекрёстку улиц: последние 25 м разделителей — сплошная.
        center = (69.28, 41.311)
        flags = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (2 << 4)
        roads = [self.road([(69.276, 41.311), center], flags=flags),
                 self.road([center, (69.284, 41.311)], flags=flags),
                 self.road([(69.28, 41.309), center], name="Рашидов"),
                 self.road([center, (69.28, 41.313)], name="Рашидов")]
        marks = list(build_mvt._markings(roads))
        solid = [l for l, c, s, _b in marks if s and not c]
        self.assertEqual(len(solid), 1, "сплошная — только на подходе, не на выезде")
        kx = 111_320 * math.cos(math.radians(41.311))
        length = sum(math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320)
                     for a, b in zip(solid[0], solid[0][1:]))
        self.assertAlmostEqual(length, build_mvt.APPROACH_SOLID_METERS, delta=0.5)
        self.assertLess(max(p[0] for p in solid[0]), center[0], "на подходе, до узла")

    def test_junction_area_cuts_the_markings(self):
        # Мукими × Бунёдкор: концы сегментов не совпадают с узлом, пунктир шёл
        # сеткой через перекрёсток. Режет площадь узла, а не степень конца.
        flags = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (3 << 4)
        road = self.road([(69.278, 41.311), (69.282, 41.311)], flags=flags)
        box = [(69.2797, 41.3108), (69.2803, 41.3108), (69.2803, 41.3112), (69.2797, 41.3112)]
        mask = build_mvt.JunctionMask([box])
        lines = list(build_mvt.lane_markings([road], mask=mask))
        self.assertEqual(len(lines), 4, "по два разделителя полос с каждой стороны узла")
        for line in lines:
            self.assertFalse(any(mask.covers(p) for p in line))
        bridge = self.road(road[2], flags=flags | build_mvt.FLAG_BRIDGE)
        self.assertEqual(len(list(build_mvt.lane_markings([bridge], mask=mask))), 2,
                         "мост над узлом земли не режется")

    def test_written_median_cuts_ground_markings_but_not_bridge(self):
        flags = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (3 << 4)
        ring = [(69.2797, 41.3108), (69.2803, 41.3108),
                (69.2803, 41.3112), (69.2797, 41.3112)]
        for bridge in (False, True):
            with self.subTest(bridge=bridge):
                road = self.road([(69.278, 41.311), (69.282, 41.311)],
                                 flags=flags | (build_mvt.FLAG_BRIDGE if bridge else 0))
                emitted = []
                original = build_mvt._markings

                def capture(*args):
                    emitted.extend(original(*args))
                    return iter(emitted)

                def areas(_target, name):
                    return [(build_mvt.AREA_MEDIAN, 3, ring)] if name == "d" else []

                with patch.object(build_mvt, "written_areas", side_effect=areas), \
                     patch.object(build_mvt, "_markings", side_effect=capture):
                    build_mvt.build_mvt([road], self.dir)
                lines = [line for line, centre, _solid, _bridge in emitted if not centre]
                self.assertEqual(len(lines), 2 if bridge else 4)
                if not bridge:
                    mask = build_mvt.JunctionMask([ring])
                    self.assertFalse(any(mask.covers(p) for line in lines for p in line))

    def test_adding_median_keeps_existing_crossing_mask(self):
        mask = build_mvt.JunctionMask()
        mask.add_zebras([[(69.28, 41.3109), (69.28, 41.3111)]])
        mask.add_polygons([[(69.29, 41.31), (69.291, 41.31),
                            (69.291, 41.311), (69.29, 41.311)]])
        self.assertTrue(mask.covers((69.28, 41.311)))
        self.assertTrue(mask.covers((69.2905, 41.3105)))

    def test_small_junction_removes_its_median_but_keeps_adjacent_strip(self):
        def ring(x, y, w, h):
            kx = 111_320 * math.cos(math.radians(41.31))
            return [(69.28 + a / kx, 41.31 + b / 111_320)
                    for a, b in ((x, y), (x+w, y), (x+w, y+h), (x, y+h))]
        inside, outside = ring(-3, -8, 6, 16), ring(30, -8, 6, 16)
        figures = [(build_mvt.AREA_JUNCTION, 1, ring(-10, -10, 20, 20)),
                   (build_mvt.AREA_MEDIAN, 3, inside),
                   (build_mvt.AREA_MEDIAN, 3, outside)]
        with patch.object(build_mvt, "written_areas",
                          side_effect=lambda _target, name: figures if name == "d" else []), \
             patch.object(build_mvt, "_put", wraps=build_mvt._put) as put:
            build_mvt.build_mvt([], self.dir)
        medians = [call.args[4] for call in put.call_args_list
                   if call.args[2] == build_mvt.LAYER_SURFACE
                   and call.args[5].get("kind") == build_mvt.AREA_MEDIAN]
        self.assertEqual(medians, [outside])

    def test_dashes_stop_at_a_zebra(self):
        # Зарканар: пунктир шёл сквозь зебру.
        flags = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (3 << 4)
        road = self.road([(69.278, 41.311), (69.282, 41.311)], flags=flags)
        zebra = [(69.28, 41.3109), (69.28, 41.3111)]
        mask = build_mvt.JunctionMask([])
        mask.add_zebras([zebra])
        lines = list(build_mvt.lane_markings([road], mask=mask))
        kx = 111_320 * math.cos(math.radians(41.311))
        for line in lines:
            for p in line:
                self.assertGreater(abs(p[0] - 69.28) * kx, 2.4, "пунктир не заходит на зебру")
        self.assertTrue(lines)

    def test_core_between_two_divided_avenues_has_no_markings(self):
        # Два проспекта с раздельными проезжими: четыре точки пересечения по
        # углам квадрата. Внутри квадрата пунктира быть не должно.
        def m(dx, dy):
            return (69.28 + dx / (111_320 * math.cos(math.radians(41.311))), 41.311 + dy / 111_320)
        flags = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (3 << 4)
        a, b = "Muqimiy ko'chasi", "Bunyodkor shoh ko'chasi"
        roads = []
        for y in (-10, 10):          # проезжие Мукими, разрезаны в точках пересечения
            roads += [(3, flags, [m(-200, y), m(-10, y)], a), (3, flags, [m(-10, y), m(10, y)], a),
                      (3, flags, [m(10, y), m(200, y)], a)]
        for x in (-10, 10):          # проезжие Бунёдкора
            roads += [(3, flags, [m(x, -200), m(x, -10)], b), (3, flags, [m(x, -10), m(x, 10)], b),
                      (3, flags, [m(x, 10), m(x, 200)], b)]
        cores = build_mvt.crossing_cores(roads)
        self.assertEqual(len(cores), 1)
        mask = build_mvt.JunctionMask(cores)
        self.assertTrue(mask.covers(m(0, 0)))
        self.assertFalse(mask.covers(m(0, 30)))
        for line in build_mvt.lane_markings(roads, mask=mask):
            self.assertFalse(any(mask.covers(p) for p in line))

    def test_strip_inside_a_junction_is_dropped(self):
        # Обрывок полосы между лентами поворотов внутри узла — не разделительная.
        def m(dx, dy):
            return (69.28 + dx / (111_320 * math.cos(math.radians(41.311))), 41.311 + dy / 111_320)
        mask = build_mvt.JunctionMask([[m(-30, -30), m(30, -30), m(30, 30), m(-30, 30)]])
        inside = [m(-10, -2), m(10, -2), m(10, 2), m(-10, 2)]
        outside = [m(100, -2), m(200, -2), m(200, 2), m(100, 2)]
        touching = [m(25, -2), m(200, -2), m(200, 2), m(25, 2)]   # нос заходит в узел
        self.assertFalse(build_mvt.strip_outside_junction(inside, mask))
        self.assertTrue(build_mvt.strip_outside_junction(outside, mask))
        self.assertTrue(build_mvt.strip_outside_junction(touching, mask))

    def test_narrow_median_overlap_does_not_depend_on_rotation(self):
        for angle in (0, 5, 15, 30, 45, 60, 85, 90, 135):
            with self.subTest(angle=angle):
                t = math.radians(angle)
                def m(x, y):
                    return (69.28 + (x * math.cos(t) - y * math.sin(t)) /
                            (111_320 * math.cos(math.radians(41.31))),
                            41.31 + (x * math.sin(t) + y * math.cos(t)) / 111_320)
                ring = [m(0, 0), m(100, 0), m(100, 2), m(0, 2)]
                self.assertEqual(len(build_mvt.inside_points(ring, 12)), 144)
                for reach, kept in ((44, False), (30, True)):
                    mask = build_mvt.JunctionMask([[m(-1, -2), m(reach, -2),
                                                   m(reach, 4), m(-1, 4)]])
                    self.assertEqual(build_mvt.strip_outside_junction(ring, mask), kept)

    def test_long_curved_medians_survive_sampling_aliases(self):
        with open(os.path.join(os.path.dirname(__file__), "fixtures", "median_sampling.json")) as handle:
            cases = json.load(handle)["cases"]
        for case in cases:
            with self.subTest(centre=case["centre"]):
                # Независимый замер сеткой 0,5 м: 27% и 11%, оба ниже 40%.
                self.assertLess(case["dense_half_metre_share"], 0.3)
                mask = build_mvt.JunctionMask(case["junctions"])
                self.assertTrue(build_mvt.strip_outside_junction(case["ring"], mask))

    def test_overlapping_strips_keep_the_larger(self):
        # Основной ход и дублёр давали две разделительные друг на друге.
        def m(dx, dy):
            return (69.28 + dx / (111_320 * math.cos(math.radians(41.311))), 41.311 + dy / 111_320)
        big = (9, 3, [m(0, 0), m(300, 0), m(300, 4), m(0, 4)])
        inner = (9, 3, [m(50, 1), m(200, 1), m(200, 3), m(50, 3)])
        apart = (9, 3, [m(500, 0), m(800, 0), m(800, 4), m(500, 4)])
        line = (15, 0, [m(0, 10), m(300, 10)])
        kept = build_mvt.drop_overlapping_strips([inner, big, apart, line])
        self.assertIn(big, kept)
        self.assertIn(apart, kept)
        self.assertIn(line, kept)
        self.assertNotIn(inner, kept)

    def test_crossover_of_one_street_is_not_a_core(self):
        # Разворот через разделительную — безымянная связка той же улицы.
        def m(dx, dy):
            return (69.28 + dx / (111_320 * math.cos(math.radians(41.311))), 41.311 + dy / 111_320)
        a = "Muqimiy ko'chasi"
        roads = [(3, 1, [m(-100, -10), m(0, -10)], a), (3, 1, [m(0, -10), m(100, -10)], a),
                 (3, 1, [m(-100, 10), m(0, 10)], a), (3, 1, [m(0, 10), m(100, 10)], a),
                 (3, 1, [m(0, -10), m(0, 10)], "")]
        self.assertEqual(build_mvt.crossing_cores(roads), [])

    def test_medium_junction_cuts_markings_only_for_distinct_ground_streets(self):
        def m(x, y):
            return (69.28 + x / (111_320 * math.cos(math.radians(41.311))),
                    41.311 + y / 111_320)
        ring = [m(-10, -10), m(10, -10), m(10, 10), m(-10, 10)]
        flags = build_mvt.FLAG_ONEWAY | build_mvt.FLAG_LANES_TAGGED | (3 << 4)
        main = (3, flags, [m(-100, 0), m(100, 0)], "Main")
        for name, other_flags, expected in (("Cross", 0, True),
                                             ("Main", 0, False),
                                             ("Cross", build_mvt.FLAG_BRIDGE, False)):
            with self.subTest(name=name, flags=other_flags):
                other = (3, other_flags, [m(0, -100), m(0, 100)], name)
                selected = build_mvt.marking_junction_areas(
                    [ring], build_mvt.StreetNames([main, other]))
                self.assertEqual(bool(selected), expected)
                mask = build_mvt.JunctionMask(selected)
                lines = list(build_mvt.lane_markings([main], mask=mask))
                self.assertEqual(len(lines), 4 if expected else 2)
                if expected:
                    self.assertFalse(any(mask.covers(p) for line in lines for p in line))

    def test_two_way_road_gets_a_centre_line(self):
        # Двусторонних — 72 % километров tertiary: без осевой они были пустыми.
        points = [(69.278, 41.311), (69.282, 41.311)]
        narrow = self.road(points, code=5)
        lines = list(build_mvt.centre_lines([narrow]))
        self.assertEqual(len(lines), 1)
        line, centre = lines[0]
        self.assertEqual(centre, build_mvt.CENTRE_DASHED)
        self.assertAlmostEqual(line[0][1], points[0][1], places=7, msg="осевая — по оси")
        self.assertEqual(list(build_mvt.lane_markings([narrow])), [], "осевая — не разделитель полос")

    def test_wide_two_way_road_gets_a_solid_centre_and_side_lanes(self):
        flags = build_mvt.FLAG_LANES_TAGGED | (4 << 4)
        road = self.road([(69.278, 41.311), (69.282, 41.311)], flags=flags, code=3)
        (_line, centre), = build_mvt.centre_lines([road])
        self.assertEqual(centre, build_mvt.CENTRE_SOLID)
        self.assertEqual(len(list(build_mvt.lane_markings([road]))), 2, "по разделителю с каждой стороны")

    def test_no_centre_line_on_residential_or_oneway(self):
        points = [(69.278, 41.311), (69.282, 41.311)]
        self.assertEqual(list(build_mvt.centre_lines([self.road(points, code=6)])), [])
        self.assertEqual(list(build_mvt.centre_lines([self.road(points, flags=build_mvt.FLAG_ONEWAY)])), [])

    def test_dashes_do_not_cross_a_merging_ramp(self):
        # Фурката: пунктир пандуса шёл сеткой поверх проспекта.
        flags = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (2 << 4)
        main = self.road([(69.278, 41.311), (69.284, 41.311)], flags=flags)
        ramp = self.road([(69.279, 41.311027), (69.283, 41.311027)], flags=flags, name="")   # 3 м
        lines = list(build_mvt.lane_markings([main, ramp]))
        inside = [p for l in lines for p in l if 69.2792 < p[0] < 69.2828]
        self.assertEqual(inside, [], "в зоне наложения лент пунктира нет")
        self.assertTrue(lines, "вне наложения пунктир основной ленты остаётся")
        apart = self.road([(69.278, 41.3113), (69.284, 41.3113)], flags=flags, name="")
        self.assertEqual(len(list(build_mvt.lane_markings([main, apart]))), 2, "раздельные ленты — у обеих")

    def test_markings_follow_the_fitted_width(self):
        # Три полосы: разделитель в width/6 от оси — сдвиг прямо зависит от ширины.
        flags = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (3 << 4)
        road = self.road([(69.278, 41.311), (69.282, 41.311)], flags=flags)
        wide = list(build_mvt.lane_markings([road]))
        narrow = list(build_mvt.lane_markings([road], {id(road): 7.5}))
        axis = road[2][0][1]
        wide_off = abs(wide[0][0][1] - axis) * 111_320
        narrow_off = abs(narrow[0][0][1] - axis) * 111_320
        self.assertAlmostEqual(narrow_off, 1.25, delta=0.05, msg="полотно сужено до 7,5 м — пунктир в 1,25 м от оси")
        self.assertGreater(wide_off, narrow_off)

    def test_lane_lines_meet_at_a_joint_of_different_lane_counts(self):
        # Навои: кусок в 4 полосы и следующий в 5 при одной ширине ленты —
        # линии рвались ступенькой вбок. Теперь линии одного из кусков (более
        # длинного; при равной длине — по координатам) плавно подходят к
        # линиям соседа, и у стыка каждая начинается там, где кончается линия.
        four = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (4 << 4)
        five = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (5 << 4)
        joint = (69.280, 41.311)
        a = self.road([(69.278, 41.311), joint], flags=four)
        b = self.road([joint, (69.282, 41.311)], flags=five)
        widths = {id(a): 17.5, id(b): 17.5}
        lines = list(build_mvt.lane_markings([a, b], widths))
        ends = [line[-1] for line in lines if abs(line[-1][0] - joint[0]) < 1e-7]
        starts = [line[0] for line in lines if abs(line[0][0] - joint[0]) < 1e-7]
        self.assertEqual((len(ends), len(starts)), (3, 4))
        for start in starts:
            gap = min(abs(start[1] - end[1]) for end in ends) * 111_320
            self.assertLess(gap, 0.05, "линия соседа начинается там, где кончается наша")
        # Вдали от стыка — своё деление: четыре полосы по 4,375 м.
        far = sorted(round((line[0][1] - joint[1]) * 111_320, 2) for line in lines
                     if abs(line[0][0] - 69.278) < 1e-7)
        self.assertEqual(far, [-4.38, 0.0, 4.38])
        import road_metrics
        self.assertEqual(road_metrics.marking_jumps([(line, {}) for line in lines])[0], 0.0)

    def test_avenue_without_lane_data_is_marked_by_its_drawn_width(self):
        # Амира Темура: ни тега lanes, ни угадки — а лента проспекта 11,25 м.
        # Делим нарисованную ширину на полосы не уже 3,25 м (аудит 28.G, №9).
        points = [(69.28, 41.311), (69.282, 41.311)]
        road = self.road(points, code=3, flags=build_mvt.FLAG_ONEWAY)
        self.assertEqual(build_mvt.marked_lanes(3, build_mvt.FLAG_ONEWAY, 11.25), 3)
        self.assertEqual(len(list(build_mvt.lane_markings([road], {id(road): 11.25}))), 2)
        self.assertEqual(build_mvt.marked_lanes(3, build_mvt.FLAG_ONEWAY, 6.0), 0, "уже двух полос — без линий")
        self.assertEqual(build_mvt.marked_lanes(3, 0, 14.0), 0, "двусторонней хватает осевой")
        self.assertEqual(build_mvt.marked_lanes(3, build_mvt.FLAG_ONEWAY | build_roads.FLAG_LINK, 11.0), 0,
                         "съезд не размечаем")

    def test_lanes_squeezed_below_a_lane_are_not_marked(self):
        # Пять полос по тегу в ленте, сжатой до 4,5 м: линии через 0,9 м —
        # штриховка, а не полосы (Ислама Каримова, 23.10.2026).
        flags = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (5 << 4)
        road = self.road([(69.278, 41.311), (69.282, 41.311)], flags=flags)
        self.assertEqual(list(build_mvt.lane_markings([road], {id(road): 4.5})), [])
        self.assertEqual(build_mvt.marked_lanes(3, flags, 4.5), 0)
        self.assertEqual(build_mvt.marked_lanes(3, flags, 17.5), 5)

    def test_tag_that_does_not_fit_the_ribbon_is_marked_by_width(self):
        # Шарафа Рашидова: lanes=5 в ленте 8,6 м (1,7 м на полосу). Линии — по
        # ширине, полосы не уже 3 м; число помечено «по ширине» (40C).
        flags = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (5 << 4)
        self.assertEqual(build_mvt.lane_split(3, flags, 8.6), (2, True))
        self.assertEqual(build_mvt.lane_split(3, flags, 10.5), (3, True))
        self.assertEqual(build_mvt.lane_split(3, flags, 5.9), (0, False), "уже двух полос по 3 м — без линий")
        self.assertEqual(build_mvt.lane_split(3, flags, 17.5), (5, False), "тег помещается — тег")
        two_way = build_mvt.FLAG_LANES_TAGGED | (6 << 4)
        self.assertEqual(build_mvt.lane_split(3, two_way, 10.0), (0, False), "у двусторонней — только осевая")
        road = self.road([(69.278, 41.311), (69.282, 41.311)], flags=flags)
        lines = list(build_mvt.lane_markings([road], {id(road): 8.6}))
        self.assertEqual(len(lines), 1, "две полосы — одна линия посередине")

    def test_row_one_lane_short_of_the_marking_hugs_its_turns(self):
        # Размечено 4 полосы, в turn:lanes — 3 с поворотом налево слева: ряд
        # у левой кромки, правая полоса без стрелки; номера — из turn:lanes.
        flags = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (4 << 4)
        road = (3, flags, [(69.278, 41.311), (69.282, 41.311)], "")
        index = build_mvt.OverlapIndex([road], {id(road): 14.0})
        point = (69.280, 41.311)
        point_flags = lambda turns: build_roads.pack_turns(
            build_roads.point_flags(90, 14) | build_roads.PFLAG_ONEWAY, build_roads.parse_turn_lanes(turns))
        row = list(build_mvt.lane_arrows(build_roads.POINT_LANE_ARROWS, point_flags("left|through|through"), point,
                                         setback=0, carriageway=index.carriageway))
        # Лента на восток: левая кромка — север, +7 м; полосы по 3,5 м.
        offsets = [round((spot[1] - 41.311) * 111_320, 2) for spot, _p in row]
        self.assertEqual(offsets, [5.25, 1.75, -1.75])
        self.assertEqual([(p["li"], p["ln"], p["lw"]) for _s, p in row], [(0, 3, 3.5), (1, 3, 3.5), (2, 3, 3.5)])
        right = list(build_mvt.lane_arrows(build_roads.POINT_LANE_ARROWS, point_flags("through|through|right"),
                                           point, setback=0, carriageway=index.carriageway))
        self.assertEqual([round((spot[1] - 41.311) * 111_320, 2) for spot, _p in right], [1.75, -1.75, -5.25])
        why = []
        both = list(build_mvt.lane_arrows(build_roads.POINT_LANE_ARROWS, point_flags("left|through|right"),
                                          point, setback=0, carriageway=index.carriageway, why=why))
        self.assertEqual(both, [], "повороты в обе стороны — сторона не читается")
        self.assertEqual(why[-1][0], "полос по разметке не столько, сколько в turn:lanes")

    def test_row_one_lane_short_stays_away_from_a_lane_joint(self):
        # Тот же ряд у стыка с куском на три полосы: линии нашей ленты там
        # сходятся к соседу, ряд встал бы мимо полос (Мирзо Улугбек, 40C).
        flags = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (4 << 4)
        three = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (3 << 4)
        joint = (69.280, 41.311)
        ours = (3, flags, [(69.278, 41.311), joint], "")
        theirs = (3, three, [joint, (69.282, 41.311)], "")
        index = build_mvt.OverlapIndex([ours, theirs], {id(ours): 14.0, id(theirs): 14.0})
        point_flags = build_roads.pack_turns(build_roads.point_flags(90, 14) | build_roads.PFLAG_ONEWAY,
                                             build_roads.parse_turn_lanes("left|through|through"))
        near = (69.280 - 10 / 83_600, 41.311)
        self.assertFalse(index.carriageway(near, 90)[6])
        self.assertEqual(list(build_mvt.lane_arrows(build_roads.POINT_LANE_ARROWS, point_flags, near, setback=0,
                                                    carriageway=index.carriageway)), [])
        far = (69.280 - 60 / 83_600, 41.311)
        self.assertTrue(index.carriageway(far, 90)[6])
        self.assertEqual(len(list(build_mvt.lane_arrows(build_roads.POINT_LANE_ARROWS, point_flags, far, setback=0,
                                                        carriageway=index.carriageway))), 3)

    def test_arrows_do_not_take_the_width_count(self):
        # Ряд из трёх стрелок на ленте, размеченной по ширине на две полосы:
        # встал бы на линию. Ряд из двух — встаёт, номера полос из turn:lanes.
        flags = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (5 << 4)
        road = (3, flags, [(69.278, 41.311), (69.282, 41.311)], "")
        index = build_mvt.OverlapIndex([road], {id(road): 8.6})
        point = (69.280, 41.311)
        found = index.carriageway(point, 90)
        self.assertEqual((found[3], found[5]), (2, True))
        point_flags = lambda turns: build_roads.pack_turns(
            build_roads.point_flags(90, 9) | build_roads.PFLAG_ONEWAY, build_roads.parse_turn_lanes(turns))
        why = []
        self.assertEqual(list(build_mvt.lane_arrows(build_roads.POINT_LANE_ARROWS, point_flags("left|through|right"),
                                                    point, setback=0, carriageway=index.carriageway, why=why)), [])
        self.assertEqual(why[-1][0], "разметка по ширине")
        row = list(build_mvt.lane_arrows(build_roads.POINT_LANE_ARROWS, point_flags("through|right"), point,
                                         setback=0, carriageway=index.carriageway))
        self.assertEqual([props["li"] for _spot, props in row], [0, 1])
        self.assertEqual({props["ln"] for _spot, props in row}, {2})

    def test_yard_entrance_does_not_break_the_dashes(self):
        # Беруни: двор через каждые 80 м рвал пунктир проспекта в обрывки.
        center = (69.28, 41.311)
        flags = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (3 << 4)
        roads = [self.road([(69.278, 41.311), center], flags=flags),
                 self.road([center, (69.282, 41.311)], flags=flags),
                 self.road([center, (69.28, 41.312)], code=7, name="")]
        lines = list(build_mvt.lane_markings(roads))
        self.assertAlmostEqual(lines[0][-1][0], center[0], places=8, msg="пунктир доходит до примыкания")

    def test_simple_continuation_has_no_marking_gap(self):
        middle = (69.28, 41.311)
        flags = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (2 << 4)
        lines = list(build_mvt.lane_markings([
            self.road([(69.278, 41.311), middle], flags=flags),
            self.road([middle, (69.282, 41.311)], flags=flags)]))
        self.assertAlmostEqual(lines[0][-1][0], lines[1][0][0], places=8)
        self.assertAlmostEqual(lines[0][-1][1], lines[1][0][1], places=8)

    def test_bridge_does_not_create_a_ground_level_gap(self):
        middle = (69.28, 41.311)
        flags = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (2 << 4)
        roads = [self.road([(69.278, 41.311), middle], flags=flags),
                 self.road([middle, (69.282, 41.311)], flags=flags),
                 self.road([middle, (69.28, 41.313)], flags=build_mvt.FLAG_BRIDGE)]
        lines = list(build_mvt.lane_markings(roads))
        self.assertAlmostEqual(lines[0][-1][0], middle[0], places=8)

    def test_upper_deck_erases_lower_bridge_markings_beneath_it(self):
        # Развязка Гавхар: верхний ярус над нижним мостом; разметка нижнего
        # одним слоем со всеми мостами легла бы поверх настила яруса.
        bridge = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | build_mvt.FLAG_BRIDGE | (3 << 4)
        lower = self.road([(69.278, 41.311), (69.282, 41.311)], flags=bridge)
        upper = self.road([(69.28, 41.309), (69.28, 41.313)], flags=bridge | build_mvt.FLAG_LEVEL_UP)
        def spans(lines, lat):
            return [line for line in lines if all(abs(p[1] - lat) < 1e-4 for p in line)]
        lines = list(build_mvt.lane_markings([lower, upper]))
        low = spans(lines, 41.311)
        self.assertTrue(low)
        for line in low:
            self.assertFalse(min(p[0] for p in line) < 69.28 < max(p[0] for p in line), "разметка под ярусом")
        # Верхний ярус свою разметку не теряет.
        high = [line for line in lines if all(abs(p[0] - 69.28) < 1e-4 for p in line)]
        self.assertTrue(any(min(p[1] for p in l) < 41.311 < max(p[1] for p in l) for l in high))
        props = build_mvt._road_props(upper)
        self.assertEqual((props.get("bridge"), props.get("level")), (True, 2))
        self.assertNotIn("level", build_mvt._road_props(lower))

    def test_tunnel_portal_only_where_tunnel_meets_the_ground(self):
        tunnel = build_mvt.FLAG_TUNNEL | build_mvt.FLAG_ONEWAY
        ramp = self.road([(69.278, 41.311), (69.279, 41.311)], flags=build_mvt.FLAG_ONEWAY)
        first = self.road([(69.279, 41.311), (69.280, 41.311)], flags=tunnel)
        second = self.road([(69.280, 41.311), (69.281, 41.311)], flags=tunnel)
        dead_end = self.road([(69.281, 41.311), (69.2815, 41.311)], flags=tunnel)
        portals = build_mvt.tunnel_portals([ramp, first, second, dead_end])
        self.assertEqual(len(portals), 1, "стык кусков тоннеля и глухой конец — не порталы")
        (a, b), = portals
        kx = 111_320 * math.cos(math.radians(41.311))
        # Поперёк ленты, чуть внутри тоннеля, шире полотна.
        self.assertAlmostEqual(a[0], b[0], places=8)
        self.assertGreater(a[0], 69.279)
        width = abs(a[1] - b[1]) * 111_320
        self.assertAlmostEqual(width, build_roads.road_width_meters(3, 0) + 2 * build_mvt.PORTAL_OVERHANG_METERS,
                               places=1)
        self.assertAlmostEqual((a[0] - 69.279) * kx, build_mvt.PORTAL_INSET_METERS, places=2)

    def test_portal_spans_the_tapered_end_as_drawn(self):
        # Бунёдкор: лента тоннеля 3,6 м сходится к 7 м у портала — черта по нарисованному.
        ramp = self.road([(69.2795, 41.311), (69.279, 41.311)], flags=build_mvt.FLAG_ONEWAY)
        tunnel = self.road([(69.282, 41.311), (69.279, 41.311)], flags=build_mvt.FLAG_TUNNEL | build_mvt.FLAG_ONEWAY)
        drawn = build_mvt.tapered_pieces(tunnel, 4.0, (None, 9.0))[-1][1]
        (a, b), = build_mvt.tunnel_portals([ramp, tunnel], {id(tunnel): 4.0}, {id(tunnel): (None, 9.0)})
        self.assertAlmostEqual(abs(a[1] - b[1]) * 111_320, drawn + 2 * build_mvt.PORTAL_OVERHANG_METERS, places=1)

    def test_pedestrian_tunnel_and_yard_passage_have_no_portal(self):
        street = self.road([(69.278, 41.311), (69.279, 41.311)])
        path = (9, build_mvt.FLAG_TUNNEL, [(69.279, 41.311), (69.280, 41.311)], "")
        passage = (7, build_mvt.FLAG_TUNNEL, [(69.279, 41.311), (69.279, 41.312)], "")
        self.assertEqual(build_mvt.tunnel_portals([street, path, passage]), [])

    def test_markings_are_in_detail_tile_only(self):
        road = self.road([(69.28, 41.311), (69.281, 41.311)],
                         flags=build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (2 << 4))
        build_mvt.build_mvt([road], self.dir, far=[road])
        for path in self.tiles():
            expected = f"/mvt/{build_mvt.ZOOM_DETAIL}/" in path
            self.assertEqual(build_mvt.LAYER_MARKINGS in self.parsed(path), expected)


class FarOverviewTests(unittest.TestCase):
    """Обзорный зум: до 27.09.2026 в нём были одни дороги — сеть линий на
    чёрном без единого ориентира. Теперь туда едут вода, крупная зелень и
    названия мест; мелочь и подробности — нет."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)

    def tiles_at(self, zoom):
        root = os.path.join(self.dir, "mvt", str(zoom))
        out = {}
        for folder, _dirs, names in os.walk(root):
            for name in names:
                with open(os.path.join(folder, name), "rb") as handle:
                    out[os.path.join(folder, name)] = parse(handle.read())
        return out

    def square(self, lon, lat, size):
        return [(lon, lat), (lon + size, lat), (lon + size, lat + size),
                (lon, lat + size), (lon, lat)]

    def test_far_land_goes_to_the_far_zoom_only(self):
        lake = (build_roads.AREA_WATER, build_roads.AREA_FLAG_CLOSED,
                self.square(69.28, 41.31, 0.01))
        build_mvt.build_mvt([], self.dir, far_areas=[lake])
        far = self.tiles_at(build_mvt.ZOOM_FAR)
        self.assertTrue(far)
        for layers in far.values():
            self.assertIn(build_mvt.LAYER_LAND, layers)
            land = layers[build_mvt.LAYER_LAND]
            self.assertTrue(land["features"])
            self.assertIn("kind", land["keys"])
            self.assertIn(build_roads.AREA_WATER, land["values"])
        self.assertFalse(self.tiles_at(build_mvt.ZOOM_DETAIL),
                         "обзорная местность не должна дублироваться в детальный зум")

    def test_place_is_named_and_ranked(self):
        city = (1, 0, [(69.2797, 41.3111)], "Toshkent")
        build_mvt.build_mvt([], self.dir, places=[city])
        for zoom in (build_mvt.ZOOM_DETAIL, build_mvt.ZOOM_FAR):
            tiles = self.tiles_at(zoom)
            self.assertEqual(len(tiles), 1, zoom)
            layer = next(iter(tiles.values()))[build_mvt.LAYER_PLACES]
            self.assertEqual(len(layer["features"]), 1)
            self.assertIn("Toshkent", layer["values"])
            self.assertIn("name", layer["keys"])
            self.assertIn("rank", layer["keys"])

    def test_small_places_stay_off_the_overview(self):
        hamlet = (4, 0, [(69.10, 41.20)], "Qoʻrgʻoncha")
        quarter = (6, 0, [(69.28, 41.31)], "Mavze 5")
        build_mvt.build_mvt([], self.dir, places=[hamlet, quarter])
        self.assertFalse(self.tiles_at(build_mvt.ZOOM_FAR))
        self.assertEqual(len(self.tiles_at(build_mvt.ZOOM_DETAIL)), 2)

    def test_nameless_place_is_dropped(self):
        self.assertIsNone(build_mvt.place_properties((1, 0, [(69.2, 41.3)], "  ")))
        self.assertIsNone(build_mvt.place_properties((1, 0, [], "Toshkent")))
        self.assertIsNone(build_mvt.place_properties((9, 0, [(69.2, 41.3)], "X")))

    def test_overview_bytes_do_not_change_between_runs(self):
        lake = (build_roads.AREA_WATER, build_roads.AREA_FLAG_CLOSED,
                self.square(69.28, 41.31, 0.01))
        places = [(1, 0, [(69.2797, 41.3111)], "Toshkent"), (5, 0, [(69.24, 41.33)], "Olmazor")]
        first = build_mvt.build_mvt([], self.dir, far_areas=[lake], places=places)
        second = build_mvt.build_mvt([], self.dir, far_areas=[lake], places=places)
        self.assertEqual(first, second)


class DraftTests(unittest.TestCase):
    """Черновики тайлов: диск — расплата за память, но соразмерная.

    Несжатые черновики заняли 17 ГБ против 1,7 ГБ готового набора, забили диск
    сервера до нуля и едва не уронили живой api, который пишет базу на тот же
    том. Тесты здесь сторожат обе половины починки.
    """

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)

    def test_drafts_are_written_compressed(self):
        work = os.path.join(self.dir, "_mvt")
        buckets = build_mvt._Buckets(work)
        buckets.sink("14_1_2").write('["roads",2,[[0,0]],{}]\n')
        buckets.close()
        path = os.path.join(work, "14_1_2.jsonl.gz")
        self.assertTrue(os.path.exists(path), "черновик обязан быть .jsonl.gz")
        with open(path, "rb") as handle:
            self.assertEqual(handle.read(2), b"\x1f\x8b", "это должен быть gzip")
        with gzip.open(path, "rt", encoding="utf-8") as handle:
            self.assertEqual(json.loads(handle.read())[0], "roads")

    def test_no_uncompressed_drafts_are_left_behind(self):
        roads = [(3, 0, [(69.2, 41.3), (69.21, 41.3)], "Навои")]
        build_mvt.build_mvt(roads, self.dir)
        stray = []
        for root, _dirs, files in os.walk(self.dir):
            stray += [f for f in files if f.endswith(".jsonl")]
        self.assertEqual(stray, [], "несжатых черновиков быть не должно")
        self.assertFalse(os.path.exists(os.path.join(self.dir, "_mvt")),
                         "рабочий каталог сносится после сборки")


class ClipTests(unittest.TestCase):
    """Полигон режется по своему тайлу, линия — нет.

    Покрытие внутренними тайлами заставило каждое озеро копироваться ЦЕЛИКОМ в
    каждый накрытый тайл: на боевой стране это дало 349 919 тайлов и 9,8 ГБ
    против 118 439 и 1,7. Ровно это уже проходили в дорожных тайлах — там же
    и лекарство, clip_ring.
    """

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)

    def big_square(self):
        """Квадрат примерно 0,2° — заведомо шире одного тайла детального зума."""
        return [(69.10, 41.20), (69.30, 41.20), (69.30, 41.40),
                (69.10, 41.40), (69.10, 41.20)]

    def test_big_polygon_is_not_copied_whole_into_every_tile(self):
        written = build_mvt.build_mvt([], self.dir, areas=[(1, 1, self.big_square())])
        self.assertGreater(len(written), 4, "покрытие внутренними тайлами обязано остаться")
        # Целая копия — это пять вершин исходника В КАЖДОМ тайле; после
        # отсечения внутренний тайл несёт только свой кусок рамки.
        biggest = max(meta["bytes"] for meta in written.values())
        self.assertLess(biggest, 400, "тайл везёт кусок, а не весь полигон")

    def test_polygon_inside_one_tile_survives_intact(self):
        small = [(69.2000, 41.3000), (69.2005, 41.3000),
                 (69.2005, 41.3005), (69.2000, 41.3005), (69.2000, 41.3000)]
        written = build_mvt.build_mvt([], self.dir, areas=[(1, 1, small)])
        self.assertTrue(written, "маленькая площадь обязана попасть в тайл")

    def test_line_is_still_not_clipped(self):
        # Довод про имя и направление улицы на стыке остаётся в силе.
        road = (3, 0, [(69.10, 41.30), (69.30, 41.30)], "Навои")
        written = build_mvt.build_mvt([road], self.dir)
        self.assertGreater(len(written), 1, "длинная улица покрывает несколько тайлов")



class TaperTests(unittest.TestCase):
    """Стык лент разной ширины — клин, а не ступенька."""

    def test_width_change_is_tapered_on_both_sides(self):
        a = (3, build_mvt.FLAG_ONEWAY, [(69.28, 41.31), (69.2812, 41.31)], "X")
        b = (3, build_mvt.FLAG_ONEWAY, [(69.2812, 41.31), (69.2824, 41.31)], "X")
        targets = build_mvt.taper_targets([a, b], {id(a): 17.5, id(b): 11.0})
        widths_a = [w for _p, w in build_mvt.tapered_pieces(a, 17.5, targets[id(a)])]
        widths_b = [w for _p, w in build_mvt.tapered_pieces(b, 11.0, targets[id(b)])]
        steps = [abs(x - y) for x, y in zip(widths_a + widths_b, (widths_a + widths_b)[1:])]
        self.assertLess(max(steps), 1.0)

    def test_junction_is_not_tapered(self):
        a = (3, build_mvt.FLAG_ONEWAY, [(69.28, 41.31), (69.2812, 41.31)], "X")
        b = (3, build_mvt.FLAG_ONEWAY, [(69.2812, 41.31), (69.2824, 41.31)], "X")
        c = (3, build_mvt.FLAG_ONEWAY, [(69.2812, 41.31), (69.2812, 41.312)], "Y")
        self.assertEqual(build_mvt.taper_targets([a, b, c], {}), {})

    def test_slip_link_does_not_block_avenue_taper(self):
        # Прямой проспект меняет ширину на узле, где примыкает 1-полосный съезд:
        # переход обязан остаться плавным клином, а не кирпичной ступенькой.
        a = (3, build_mvt.FLAG_ONEWAY, [(69.28, 41.31), (69.2812, 41.31)], "X")
        b = (3, build_mvt.FLAG_ONEWAY, [(69.2812, 41.31), (69.2824, 41.31)], "X")
        slip = (3, build_mvt.FLAG_ONEWAY | build_mvt.FLAG_LINK,
                [(69.2806, 41.3104), (69.2812, 41.31)], "")
        targets = build_mvt.taper_targets([a, b, slip], {id(a): 15.0, id(b): 11.2, id(slip): 3.8})
        self.assertIn(id(a), targets)
        self.assertIn(id(b), targets)
        self.assertNotIn(id(slip), targets)


class ApproachStopTests(unittest.TestCase):
    """Регулируемый узел: стоп-линия перед зеброй каждого подхода, не на выезде."""

    def setUp(self):
        kx = 111_320 * math.cos(math.radians(41.31))
        self.m = lambda dx, dy: (69.28 + dx / kx, 41.31 + dy / 111_320)

    def test_oneway_approach_gets_a_line_before_the_zebra(self):
        m = self.m
        road = (4, build_mvt.FLAG_ONEWAY, [m(0, -120), m(0, 0)], "A")   # к узлу с юга
        fitter = build_mvt.ZebraFitter([road], {id(road): 12.0})
        zebras = build_mvt.fit_zebras([([m(-8, -15), m(8, -15)], True)], fitter, with_meta=True)
        centres = {(int(69.28 / build_mvt._SIGNAL_CELL), int(41.31 / build_mvt._SIGNAL_CELL)): [m(0, 0)]}
        signal = m(5, 5)
        signals = {(int(signal[0] / build_mvt._SIGNAL_CELL), int(signal[1] / build_mvt._SIGNAL_CELL)):
                   [(signal[0], signal[1], None)]}
        lines = build_mvt.approach_stop_lines(zebras, fitter, signals, centres, build_mvt.StopIndex([]))
        self.assertEqual(len(lines), 1)
        (a, b) = lines[0]
        self.assertLess(max(a[1], b[1]), m(0, -15)[1])     # до зебры, а не за ней

    def test_exit_gets_no_line(self):
        m = self.m
        road = (4, build_mvt.FLAG_ONEWAY, [m(0, 0), m(0, -120)], "A")   # от узла на юг
        fitter = build_mvt.ZebraFitter([road], {id(road): 12.0})
        zebras = build_mvt.fit_zebras([([m(-8, -15), m(8, -15)], True)], fitter, with_meta=True)
        centres = {(int(69.28 / build_mvt._SIGNAL_CELL), int(41.31 / build_mvt._SIGNAL_CELL)): [m(0, 0)]}
        signal = m(5, 5)
        signals = {(int(signal[0] / build_mvt._SIGNAL_CELL), int(signal[1] / build_mvt._SIGNAL_CELL)):
                   [(signal[0], signal[1], None)]}
        self.assertEqual(build_mvt.approach_stop_lines(zebras, fitter, signals, centres,
                                                       build_mvt.StopIndex([])), [])

    def test_unregulated_junction_gets_none(self):
        m = self.m
        road = (4, 0, [m(0, -120), m(0, 0)], "A")
        fitter = build_mvt.ZebraFitter([road], {id(road): 12.0})
        zebras = build_mvt.fit_zebras([([m(-8, -15), m(8, -15)], True)], fitter, with_meta=True)
        centres = {(int(69.28 / build_mvt._SIGNAL_CELL), int(41.31 / build_mvt._SIGNAL_CELL)): [m(0, 0)]}
        self.assertEqual(build_mvt.approach_stop_lines(zebras, fitter, {}, centres,
                                                       build_mvt.StopIndex([])), [])


class JunctionLightTests(unittest.TestCase):
    """Значки светофоров: узел с вытянутой оболочкой тоже регулируемый."""

    def setUp(self):
        self.kx = 111_320 * math.cos(math.radians(41.3219))
        self.m = lambda dx, dy: (69.2428 + dx / self.kx, 41.3219 + dy / 111_320)
        self.box = [self.m(-6, -6), self.m(6, -6), self.m(6, 6), self.m(-6, 6)]

    def facing(self, x, y):
        bearing = math.degrees(math.atan2(-x, -y)) % 360
        return (1, build_roads.point_flags(bearing, 12), [self.m(x, y)])

    def lights(self, signals):
        grid = build_mvt._signal_grid(signals)
        found = build_mvt.junction_light_zone(self.box, grid)
        return None if found is None else build_mvt.approach_lights(*found)

    def test_elongated_signals_along_the_avenue_still_get_lights(self):
        # Навои × Фурката: светофоры вытянуты вдоль проспекта (запад–восток),
        # оболочка не компактна — «вафли» нет, но узел регулируемый.
        spots = ((-50, 3), (-35, -3), (-20, 4), (20, -4), (35, 3), (50, -3))
        signals = [self.facing(x, y) for x, y in spots]
        self.assertIsNone(build_mvt.waffle_zone(self.box, build_mvt._signal_grid(signals)))
        lights = self.lights(signals)
        self.assertIsNotNone(lights)
        self.assertEqual(len(lights), 2, "по значку на подход: запад и восток")
        east = sorted((lon - 69.2428) * self.kx for lon, _lat in lights)
        self.assertLess(east[0], 0)
        self.assertGreater(east[1], 0)
        for lon, lat in lights:
            d = math.hypot((lon - 69.2428) * self.kx, (lat - 41.3219) * 111_320)
            self.assertLessEqual(d, build_mvt.LIGHT_MAX_METERS + 0.5)

    def test_compact_junction_is_unchanged(self):
        signals = [self.facing(x, y) for x, y in ((48, 8), (-48, -8), (8, -48), (-8, 48))]
        grid = build_mvt._signal_grid(signals)
        zone = build_mvt.waffle_zone(self.box, grid)
        self.assertIsNotNone(zone)
        found = build_mvt.junction_light_zone(self.box, grid)
        self.assertEqual(found[0], zone, "компактный узел — прежняя зона")
        self.assertEqual(len(build_mvt.approach_lights(*found)), 4)

    def test_too_few_signals_still_no_lights(self):
        signals = [self.facing(x, y) for x, y in ((-40, 2), (40, -2))]
        self.assertIsNone(self.lights(signals))

    def test_approaches_crossing_north_keep_their_groups_when_rotated(self):
        # До исправления поворот 330° превращал два подхода в три.
        for rotation in range(0, 360, 10):
            with self.subTest(rotation=rotation):
                signals = [self.m(40 * math.sin(math.radians(a + rotation)),
                                  40 * math.cos(math.radians(a + rotation)))
                           for a in (0, 30, 60, 90)]
                lights = build_mvt.approach_lights(self.box, signals)
                self.assertEqual(len(lights), 2)
                self.assertEqual(lights, build_mvt.approach_lights(self.box, signals[::-1]))
                for angle in (15 + rotation, 75 + rotation):
                    expected = self.m(14 * math.sin(math.radians(angle)),
                                      14 * math.cos(math.radians(angle)))
                    self.assertLess(min(math.hypot((lon - expected[0]) * self.kx,
                                                  (lat - expected[1]) * 111_320)
                                        for lon, lat in lights), 0.01)

    def test_icon_stands_before_the_stop_line_of_its_approach(self):
        # Этап 7: значок у стоп-линии своего подхода, а не на 35 % пути
        # посреди перекрёстка. Южный подход двусторонней улицы: линия на
        # правой (восточной) половине в 22 м к югу; северный подход — без
        # стоп-линии, значок по-старому.
        south_stop = [self.m(0.3, -22), self.m(6.5, -22)]
        crossing_stop = [self.m(-25, -2), self.m(-25, -8)]       # другой подход — не наш
        stops = build_mvt.StopIndex([south_stop, crossing_stop])
        lights = build_mvt.approach_lights(self.box, [self.m(x, y) for x, y in ((3, -40), (-3, 40), (40, -3))],
                                           stops)
        self.assertEqual(len(lights), 3)
        local = sorted(((lon - 69.2428) * self.kx, (lat - 41.3219) * 111_320) for lon, lat in lights)
        south = min(local, key=lambda p: p[1])
        self.assertAlmostEqual(south[1], -22 - build_mvt.STOP_LIGHT_BACK_METERS, places=1)
        # У правого бордюра подхода (правый край стоп-линии 6,5 м + вынос), а не посреди полосы.
        self.assertAlmostEqual(south[0], 6.5 + build_mvt.LIGHT_CURB_OFFSET_METERS, places=1)
        north = max(local, key=lambda p: p[1])
        self.assertLessEqual(math.hypot(*north), build_mvt.LIGHT_MAX_METERS + 0.5, "без линии — как раньше")
        east = max(local, key=lambda p: p[0])
        self.assertLessEqual(math.hypot(*east), build_mvt.LIGHT_MAX_METERS + 0.5)

    def test_without_stop_line_icon_stands_where_it_would_be_before_the_zebra(self):
        zebra = build_mvt.StopIndex([[self.m(-6, -20), self.m(6, -20)]])
        lights = build_mvt.approach_lights(self.box, [self.m(0, -40)], build_mvt.StopIndex([]), zebra)
        (lon, lat), = lights
        self.assertAlmostEqual((lat - 41.3219) * 111_320, -20 - build_mvt.ZEBRA_LIGHT_BACK_METERS, places=1)
        self.assertAlmostEqual((lon - 69.2428) * self.kx, 6.0 + build_mvt.LIGHT_CURB_OFFSET_METERS, places=1)

    def test_one_stop_line_gives_one_icon(self):
        # Два подхода в 56° друг от друга видят одну линию в своих секторах.
        stop = build_mvt.StopIndex([[self.m(6.75, -19.0), self.m(12.05, -16.2)]])
        lights = build_mvt.approach_lights(self.box, [self.m(0, -40), self.m(30, -20)], stop)
        self.assertEqual(len(lights), 2)
        self.assertEqual(len(set(lights)), 2, "второй подход — не на той же точке")

    def test_stop_line_along_the_approach_or_too_far_is_ignored(self):
        along = build_mvt.StopIndex([[self.m(1, -10), self.m(1, -20)]])
        far = build_mvt.StopIndex([[self.m(0.3, -60), self.m(6.5, -60)]])
        for stops in (along, far):
            self.assertIsNone(build_mvt.light_at_stop(69.2428, 41.3219, 0.0, -1.0, stops))

    def confirmed(self, x, y):
        kind, flags, spot = self.facing(x, y)
        return (kind, flags | build_roads.PFLAG_CONFIRMED, spot)

    def found(self, signals):
        grid = build_mvt._signal_grid(signals)
        return build_mvt.junction_light_zone(self.box, grid, None, build_mvt.confirmed_signals(signals))

    def test_one_light_seen_by_a_human_makes_the_junction_regulated(self):
        # Видео регистратора: одна поездка — один подход, в OSM светофоров нет.
        found = self.found([self.confirmed(0, -30)])
        self.assertIsNotNone(found)
        lights = build_mvt.approach_lights(*found)
        self.assertEqual(len(lights), 1)
        self.assertLess(lights[0][1], 41.3219, "значок на южном подходе, откуда светофор")

    def test_the_same_single_light_from_osm_is_still_not_enough(self):
        self.assertIsNone(self.found([self.facing(0, -30)]))

    def test_light_in_the_very_centre_belongs_to_the_junction(self):
        # Узел OSM светофором на самом перекрёстке: «на центр» у него нет
        # направления, и улица восток–запад не повод его отбросить.
        centre = (1, build_roads.point_flags(90, 12), [self.m(0, 0)])
        signals = [self.facing(0, -40), self.facing(0, 40), centre]
        self.assertIsNotNone(self.found(signals))

    def test_junction_with_lights_only_in_the_centre_gets_one_icon(self):
        found = self.found([(1, build_roads.point_flags(90, 12) | build_roads.PFLAG_CONFIRMED,
                             [self.m(0, 0)])])
        lights = build_mvt.approach_lights(*found)
        self.assertEqual(len(lights), 1)
        self.assertLess(math.hypot((lights[0][0] - 69.2428) * self.kx, (lights[0][1] - 41.3219) * 111_320), 1)

    def test_confirmed_light_already_at_its_junction_is_not_drawn_twice(self):
        signals = [self.confirmed(0, -30)]
        found = self.found(signals)
        junctions, loose = build_mvt.place_confirmed([found], build_mvt.confirmed_signals(signals))
        self.assertEqual(loose, [])
        self.assertEqual(len(junctions[0][1]), 1)

    def test_confirmed_light_left_out_joins_the_nearest_junction(self):
        # Подход «смотрит» мимо центра (светофор сел на поперечную улицу) —
        # в светофоры узла он не вошёл, но значок встаёт у этого узла.
        signals = [self.facing(x, y) for x, y in ((48, 8), (-48, -8), (8, -48), (-8, 48))]
        found = self.found(signals)
        stray = self.m(30, -30)
        junctions, loose = build_mvt.place_confirmed([found], {stray})
        self.assertEqual(loose, [])
        self.assertIn(stray, junctions[0][1])
        self.assertEqual(len(build_mvt.approach_lights(*junctions[0])), 5)

    def test_mid_block_pair_is_one_icon_and_far_lights_stay_apart(self):
        # Светофоры пешеходного перехода по одному на направление — один значок;
        # переход за 300 м — свой.
        pair = {self.m(0, 200), self.m(0, 220), self.m(0, 520)}
        junctions, loose = build_mvt.place_confirmed([], pair)
        self.assertEqual(junctions, [])
        self.assertEqual(len(loose), 2)
        north = sorted((lat - 41.3219) * 111_320 for _lon, lat in loose)
        self.assertAlmostEqual(north[0], 210, delta=0.5)
        self.assertAlmostEqual(north[1], 520, delta=0.5)

    def test_light_far_from_any_junction_keeps_its_own_icon(self):
        found = self.found([self.facing(x, y) for x, y in ((48, 8), (-48, -8), (8, -48), (-8, 48))])
        far = self.m(0, 150)
        junctions, loose = build_mvt.place_confirmed([found], {far})
        self.assertEqual(loose, [far])
        self.assertNotIn(far, junctions[0][1])

    def test_neighbour_centre_of_the_same_junction_is_a_duplicate(self):
        spots = ((-50, 3), (-35, -3), (-20, 4), (20, -4), (35, 3), (50, -3))
        grid = build_mvt._signal_grid([self.facing(x, y) for x, y in spots])
        twin = [self.m(4, 4), self.m(16, 4), self.m(16, 16), self.m(4, 16)]   # центр в 10 м
        waffles = build_mvt.WaffleSet()
        first = build_mvt.junction_light_zone(self.box, grid)
        second = build_mvt.junction_light_zone(twin, grid)
        self.assertIsNotNone(waffles.add(first[0]))
        self.assertIsNone(waffles.add(second[0]), "второй центр того же узла — дубль")

    def test_clean_junction_area_without_a_box_keeps_its_lights(self):
        # Айбек × Малая кольцевая (41.2913, 69.2843): чистая площадь узла не
        # оставляет середины (вид 10), ядра двух улиц нет — центром становится
        # сама площадь, и светофоры подходов остаются.
        grid = build_mvt._signal_grid([self.facing(x, y) for x, y in ((48, 8), (-48, -8), (8, -48), (-8, 48))])
        area = [self.m(-20, -20), self.m(20, -20), self.m(20, 20), self.m(-20, 20)]
        found = build_mvt.regulated_junctions([], [area], grid)
        self.assertEqual(len(found), 1)
        self.assertEqual(len(build_mvt.approach_lights(*found[0])), 4)

    def test_junction_area_around_a_box_adds_no_second_zone(self):
        grid = build_mvt._signal_grid([self.facing(x, y) for x, y in ((48, 8), (-48, -8), (8, -48), (-8, 48))])
        area = [self.m(-20, -20), self.m(20, -20), self.m(20, 20), self.m(-20, 20)]
        found = build_mvt.regulated_junctions([self.box], [area], grid)
        self.assertEqual(len(found), 1)

    def test_core_and_slip_piece_share_one_centre(self):
        # Айбек: ядро узла и кусок у съезда касаются; по отдельности центр
        # куска отбирал светофор у ядра, и ни один не набирал трёх.
        m = self.m
        core = [m(-10, -10), m(10, -10), m(10, 10), m(-10, 10)]
        slip = [m(10, -5), m(50, -5), m(50, 5), m(10, 5)]
        grid = build_mvt._signal_grid([self.facing(x, y) for x, y in ((-38, 0), (5, 45), (62, 0))])
        self.assertEqual(build_mvt.regulated_junctions([], [core], grid), [], "ядру одному не хватает")
        self.assertEqual(len(build_mvt.regulated_junctions([], [core, slip], grid)), 1)

    def test_area_next_to_a_lit_junction_adds_no_second_zone(self):
        # Карасарай × Самарканд Дарвоза: площадь подхода в 49 м от узла с
        # серединой ставила второй значок рядом с прежним.
        m = self.m

        def towards(x, y, cx, cy):
            bearing = math.degrees(math.atan2(cx - x, cy - y)) % 360
            return (1, build_roads.point_flags(bearing, 12), [m(x, y)])
        signals = [self.facing(x, y) for x, y in ((48, 8), (-48, -8), (8, -48), (-8, 48))]
        signals += [towards(x, y, 50, 0) for x, y in ((95, 0), (50, 45), (50, -45))]
        grid = build_mvt._signal_grid(signals)
        approach = [m(35, -15), m(65, -15), m(65, 15), m(35, 15)]
        self.assertEqual(len(build_mvt.regulated_junctions([self.box], [approach], grid)), 1)

    def test_far_apart_areas_stay_separate_centres(self):
        m = self.m
        one = [m(-15, -15), m(15, -15), m(15, 15), m(-15, 15)]
        two = [m(185, -15), m(215, -15), m(215, 15), m(185, 15)]
        self.assertEqual(len(build_mvt._area_groups([one, two])), 2)

    def test_small_area_is_not_a_light_centre(self):
        grid = build_mvt._signal_grid([self.facing(x, y) for x, y in ((48, 8), (-48, -8), (8, -48), (-8, 48))])
        patch = [self.m(-5, -5), self.m(5, -5), self.m(5, 5), self.m(-5, 5)]
        self.assertEqual(build_mvt.regulated_junctions([], [patch], grid), [])


class PlantedTreeTests(unittest.TestCase):
    """Досаженные в парках кроны (30.A): лёгкий объём и метка planted."""

    def test_planted_tree_is_lighter_and_marked(self):
        root = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, root, True)
        road = (3, 0, [(69.28, 41.311), (69.281, 41.312)], "Навои")
        build_mvt.build_mvt([road], root, trees=[(69.2850, 41.3150)], planted=[(69.2860, 41.3150)])
        trees = []
        for folder, _dirs, names in os.walk(os.path.join(root, "mvt", "15")):
            for name in names:
                with open(os.path.join(folder, name), "rb") as handle:
                    layer = parse(handle.read()).get(build_mvt.LAYER_TREES)
                if layer:
                    for feature in layer["features"]:
                        trees.append((feature["type"], {layer["keys"][feature["tags"][i]]:
                                                        layer["values"][feature["tags"][i + 1]]
                                                        for i in range(0, len(feature["tags"]), 2)}))
        planted_points = [p for kind, p in trees if kind == mvt.POINT and p.get("planted")]
        osm_points = [p for kind, p in trees if kind == mvt.POINT and not p.get("planted")]
        self.assertEqual((len(planted_points), len(osm_points)), (1, 1))
        crowns = [p for kind, p in trees if kind == mvt.POLYGON and not p.get("trunk")]
        # OSM — пять ярусов, досаженное — три, номера по шкале пяти (0, 2, 4).
        self.assertEqual(len(crowns), build_mvt.TREE_TIER_COUNT + build_mvt.PLANTED_TIER_COUNT)
        self.assertEqual(sorted(p["tier"] for p in crowns), [0, 0, 1, 2, 2, 3, 4, 4])

    def test_planted_tiers_follow_the_same_crown(self):
        osm = build_mvt.tree_tiers((69.28, 41.31), 2)
        light = build_mvt.tree_tiers((69.28, 41.31), 2, planted=True)
        self.assertEqual(osm[-1][1]["top"], light[-1][1]["top"], "та же высота дерева")
        self.assertEqual(len(light[1][0]), build_mvt.PLANTED_SIDES + 1)
        self.assertEqual(len(light[0][0]), 5, "ствол четырёхгранный")


class JunctionClassPropsTests(unittest.TestCase):
    def test_junction_props_carry_the_class(self):
        flags = build_roads.with_junction_class(build_roads.AREA_FLAG_CLOSED, 2)
        self.assertEqual(build_mvt._area_props(build_roads.AREA_JUNCTION, flags), {"kind": 8, "cls": 2})
        self.assertEqual(build_mvt._area_props(build_roads.AREA_JUNCTION, build_roads.AREA_FLAG_CLOSED),
                         {"kind": 8}, "старые данные без класса — без свойства")



class KerbMaskTests(unittest.TestCase):
    """Бордюр угла — только по краю асфальта (29.A): кусок внутри чужой
    площади узла режется, свой край фигуры остаётся."""

    kx = 111_320 * math.cos(math.radians(41.34))

    def p(self, x, y):
        return (69.33 + x / self.kx, 41.34 + y / 111_320)

    def test_kerb_across_another_junction_is_cut_and_its_own_edge_stays(self):
        square = [self.p(-20, -20), self.p(20, -20), self.p(20, 20), self.p(-20, 20)]
        mask = build_mvt.KerbMask([square])
        across = mask.clip_kerb([self.p(-40, 0), self.p(40, 0)])
        self.assertEqual(len(across), 2, "по обе стороны чужой площади")
        for piece in across:
            for q in piece:
                self.assertGreater(abs(q[0] - 69.33) * self.kx, 20 - build_mvt.KERB_INSIDE_DEPTH_METERS - 0.6)
        edge = [self.p(-20, -20), self.p(20, -20)]
        kept = mask.clip_kerb(edge)
        self.assertEqual(len(kept), 1)
        self.assertEqual((kept[0][0], kept[0][-1]), (edge[0], edge[-1]))

    def test_kerb_on_the_seam_of_two_areas_is_cut(self):
        # Площади встык после среза нахлёста (40C): бордюр по общему краю лежит
        # на асфальте с обеих сторон — его нет; внешний край остаётся.
        west = [self.p(-20, -20), self.p(0, -20), self.p(0, 20), self.p(-20, 20)]
        east = [self.p(0, -20), self.p(20, -20), self.p(20, 20), self.p(0, 20)]
        mask = build_mvt.KerbMask([west, east])
        self.assertEqual(mask.clip_kerb([self.p(0, -15), self.p(0, 15)]), [])
        outer = [self.p(-15, -20), self.p(15, -20)]
        kept = mask.clip_kerb(outer)
        self.assertEqual(len(kept), 1)
        self.assertEqual((kept[0][0], kept[0][-1]), (outer[0], outer[-1]))

    def test_median_island_stops_at_the_junction_and_the_crossing(self):
        # Навои × Фуркат: остров разделительной шёл через зебру; Навои ×
        # Рашидов: кромка разделительной заходила в площадь узла.
        island = [self.p(-60, -1.5), self.p(0, -1.5), self.p(0, 1.5), self.p(-60, 1.5)]
        junction = [self.p(-10, -20), self.p(20, -20), self.p(20, 20), self.p(-10, 20)]
        zebra = [self.p(-30, 3), self.p(-30, 10)]           # зебра на северной ленте
        cover = build_mvt.JunctionMask([junction, build_mvt.zebra_box(zebra)])
        pieces, shards = build_mvt.clip_strip(island, cover)
        self.assertEqual(shards, [])
        self.assertEqual(len(pieces), 2, "остров рвётся переходом")
        for piece in pieces:
            xs = [(q[0] - 69.33) * self.kx for q in piece]
            self.assertLessEqual(max(xs), -10 + 0.01, "остров зашёл в площадь узла")
            self.assertFalse(any(-32.4 < x < -27.6 for x in xs), "остров на полосе перехода")

    def test_cut_nose_is_rounded_and_shards_become_asphalt(self):
        # Дурмон йули: после реза у перехода оставались светлые клинья, а нос
        # острова был прямым торцом.
        island = [self.p(-60, -2), self.p(0, -2), self.p(0, 2), self.p(-60, 2)]
        cover = build_mvt.JunctionMask([[self.p(-10, -20), self.p(20, -20), self.p(20, 20), self.p(-10, 20)]])
        pieces, shards = build_mvt.clip_strip(island, cover)
        self.assertEqual((len(pieces), shards), (1, []))
        nose = [q for q in pieces[0] if (q[0] - 69.33) * self.kx > -12]
        self.assertGreater(len(nose), 4, "нос не скруглён")
        # Клин наискось у самого узла — осколок, не остров.
        wedge = [self.p(-14, -2), self.p(-9, -2), self.p(-14, 0.5)]
        pieces, shards = build_mvt.clip_strip(wedge, cover)
        self.assertEqual((pieces, len(shards)), ([], 1))


class BridgeChainTests(unittest.TestCase):
    """Мост — одной линией: куски с прямыми торцами давали швы (аудит 28.G, №2)."""

    def road(self, points, code=2, flags=build_roads.FLAG_BRIDGE | build_roads.FLAG_ONEWAY):
        return (code, build_roads.with_lanes(flags, 3), points, "")

    def test_pieces_of_one_bridge_become_one_line(self):
        a = self.road([(69.300, 41.310), (69.301, 41.310)])
        b = self.road([(69.301, 41.310), (69.302, 41.3101)])
        c = self.road([(69.302, 41.3101), (69.303, 41.3102)])
        merged, out = build_mvt.bridge_chains([c, a, b], {})
        self.assertEqual(merged, {id(a), id(b), id(c)})
        self.assertEqual(len(out), 1)
        road, _width = out[0]
        self.assertEqual(road[2][0], (69.300, 41.310))
        self.assertEqual(road[2][-1], (69.303, 41.3102))
        self.assertEqual(len(road[2]), 4)

    def test_different_width_or_ground_road_stays_apart(self):
        a = self.road([(69.300, 41.310), (69.301, 41.310)])
        b = self.road([(69.301, 41.310), (69.302, 41.310)])
        ground = self.road([(69.302, 41.310), (69.303, 41.310)], flags=build_roads.FLAG_ONEWAY)
        merged, out = build_mvt.bridge_chains([a, b, ground], {id(a): 11.0, id(b): 14.0})
        self.assertEqual((merged, out), (set(), []))

    def test_two_way_pieces_join_whatever_their_direction(self):
        a = self.road([(69.300, 41.310), (69.301, 41.310)], flags=build_roads.FLAG_BRIDGE)
        b = self.road([(69.302, 41.310), (69.301, 41.310)], flags=build_roads.FLAG_BRIDGE)
        merged, out = build_mvt.bridge_chains([a, b], {})
        self.assertEqual(len(out), 1)
        self.assertEqual(sorted(out[0][0][2]), [(69.300, 41.310), (69.301, 41.310), (69.302, 41.310)])

    def test_upper_deck_is_not_glued_to_the_lower(self):
        a = self.road([(69.300, 41.310), (69.301, 41.310)])
        b = self.road([(69.301, 41.310), (69.302, 41.310)],
                      flags=build_roads.FLAG_BRIDGE | build_roads.FLAG_ONEWAY | build_roads.FLAG_LEVEL_UP)
        self.assertEqual(build_mvt.bridge_chains([a, b], {})[1], [])

    def test_fork_is_not_glued(self):
        a = self.road([(69.300, 41.310), (69.301, 41.310)])
        b = self.road([(69.301, 41.310), (69.302, 41.310)])
        c = self.road([(69.301, 41.310), (69.302, 41.3103)])
        self.assertEqual(build_mvt.bridge_chains([a, b, c], {})[1], [])


class ZebraStepTests(unittest.TestCase):
    """Переход через проспект — одной прямой, а не ступенькой (аудит 28.G, №8)."""

    lat = 41.311

    def at(self, east, north):
        kx = 111_320 * math.cos(math.radians(self.lat))
        return (69.28 + east / kx, self.lat + north / 111_320)

    def align(self, second_east, names):
        # Проспект на север (азимут 0): западная лента и восточная в 14 м от неё.
        heading = 0.0
        zebras = [("w", self.at(0, 0), heading, 5.0, 1.0, True),
                  ("e", self.at(14, second_east), heading, 5.0, 1.0, True)]
        return build_mvt._align_across_carriageways(zebras, names)

    def test_same_street_crossing_lines_up(self):
        out = self.align(5.0, {"w": "Навои", "e": "Навои"})
        self.assertAlmostEqual((out[1][1][1] - out[0][1][1]) * 111_320, 0.0, delta=0.05)

    def test_other_street_or_far_crossing_stays(self):
        out = self.align(5.0, {"w": "Навои", "e": "Лабзак"})
        self.assertAlmostEqual((out[1][1][1] - out[0][1][1]) * 111_320, 5.0, delta=0.05)
        out = self.align(18.0, {"w": "Навои", "e": "Навои"})
        self.assertAlmostEqual((out[1][1][1] - out[0][1][1]) * 111_320, 18.0, delta=0.05)


class ExitSignTests(unittest.TestCase):
    """Указатель у съезда: куда ведёт, одной точкой на съезд, без повтора имени улицы."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)

    def source(self, *ways):
        path = os.path.join(self.dir, "roads.geojsonl")
        with open(path, "w", encoding="utf-8") as handle:
            for props, coords in ways:
                handle.write("\x1e" + json.dumps({"type": "Feature", "properties": props,
                                                  "geometry": {"type": "LineString", "coordinates": coords}},
                                                 ensure_ascii=False) + "\n")
        return path

    def test_text_puts_the_route_number_first_and_caps_the_lines(self):
        self.assertEqual(build_mvt.sign_text({"destination": "Termiz;Samarqand", "destination:ref": "M39"}),
                         "M39 · Termiz\nSamarqand")
        self.assertEqual(build_mvt.sign_text({"destination": "A;B;C;D"}), "A\nB\nC")
        self.assertEqual(build_mvt.sign_text({"destination:ref": "4Р12"}), "4Р12")
        self.assertIsNone(build_mvt.sign_text({}))

    def test_street_names_are_not_repeated(self):
        props = {"destination": "Bunyodkor shoh ko‘chasi;Chilanzar"}
        self.assertEqual(build_mvt.sign_text(props, ["bunyodkor shoh ko'chasi"]), "Chilanzar")
        self.assertIsNone(build_mvt.sign_text({"destination": "Keles", "name": "Keles"}))
        self.assertEqual(build_mvt.sign_text({"destination": "карвонсарой улица;Karvonsaroy ko‘chasi;Sergeli"}),
                         "Sergeli")
        self.assertEqual(build_mvt.sign_text({"destination": "m39;M 34"}), "M39\nM34")

    def test_one_sign_at_the_start_of_a_split_link(self):
        a, b, c = [69.20, 41.30], [69.2012, 41.3], [69.2018, 41.30]
        path = self.source(
            ({"highway": "trunk_link", "oneway": "yes", "destination": "Keles"}, [a, b]),
            ({"highway": "trunk_link", "oneway": "yes", "destination": "Keles"}, [b, c]),
            ({"highway": "residential", "destination": "Keles"}, [[69.3, 41.3], [69.301, 41.3]]),
            ({"highway": "tertiary", "name": "Keles yo'li"}, [c, [69.202, 41.301]]))
        signs = build_mvt.collect_signs(path)
        self.assertEqual(len(signs), 1, "продолжение и жилая улица — без указателя")
        (lon, lat), props = signs[0]
        self.assertEqual(props, {"text": "Keles"})
        along = (lon - a[0]) * 111_320 * math.cos(math.radians(lat))
        self.assertAlmostEqual(along, build_mvt.SIGN_ALONG_METERS, delta=0.5)

    def test_reversed_oneway_starts_at_its_end(self):
        path = self.source(({"highway": "primary_link", "oneway": "-1", "destination": "Center"},
                            [[69.2, 41.3], [69.21, 41.3]]))
        (lon, _lat), _props = build_mvt.collect_signs(path)[0]
        self.assertGreater(lon, 69.209)

    def test_sign_lands_in_its_own_layer(self):
        build_mvt.build_mvt([(2, build_mvt.FLAG_ONEWAY, [(69.20, 41.30), (69.201, 41.30)], "")], self.dir,
                            signs=[((69.2005, 41.30), {"text": "Keles"})])
        layers = {}
        for folder, _dirs, names in os.walk(os.path.join(self.dir, "mvt")):
            for name in names:
                with open(os.path.join(folder, name), "rb") as handle:
                    layers.update(parse(handle.read()))
        layer = layers[build_mvt.LAYER_SIGNS]
        self.assertEqual(layer["features"][0]["type"], mvt.POINT)
        self.assertIn("Keles", layer["values"])

    def test_sign_text_dedups_destination_ref_and_filters_known_ref(self):
        self.assertEqual(build_mvt.sign_text({"destination": "M39;Samarkand", "destination:ref": "M39"}),
                         "M39 · Samarkand")
        self.assertIsNone(build_mvt.sign_text({"destination:ref": "M39"}, street_names=["M39"]))
        self.assertIsNone(build_mvt.sign_text({"destination:ref": "M39", "ref": "M39"}))

    def test_area_groups_merges_transitively_and_stays_fast(self):
        # Три касающиеся площади в цепочке (10 м каждая): средняя связывает крайние.
        kx = 111_320 * math.cos(math.radians(41.3))
        def sq(xm, ym, size=10.0):
            return [(69.2 + (xm + dx) / kx, 41.3 + (ym + dy) / 111_320)
                    for dx, dy in ((0, 0), (size, 0), (size, size), (0, size))]
        groups = build_mvt._area_groups([sq(0, 0), sq(20, 0), sq(10, 0)])
        self.assertEqual(len(groups), 1)
        # Разрозненные площади далеко друг от друга — быстро через сетку.
        many = [sq(i * 400, 0) for i in range(400)]
        self.assertEqual(len(build_mvt._area_groups(many)), 400)


class Stage2MvtFeaturesTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = self.tmp.name

    def tearDown(self):
        self.tmp.cleanup()

    def _layers(self):
        by_zoom = {}
        for folder, _dirs, names in os.walk(os.path.join(self.dir, "mvt")):
            for name in names:
                if not name.endswith(".mvt"):
                    continue
                rel = os.path.relpath(os.path.join(folder, name), os.path.join(self.dir, "mvt"))
                z = int(rel.split(os.sep)[0])
                with open(os.path.join(folder, name), "rb") as handle:
                    by_zoom.setdefault(z, []).append(parse(handle.read()))
        return by_zoom

    def test_double_solid_pdd_1_3_emits_twin_lines_in_mvt(self):
        flags = build_mvt.FLAG_LANES_TAGGED | (4 << 4)
        road = (3, flags, [(69.278, 41.311), (69.282, 41.311)], "Проспект")
        build_mvt.build_mvt([road], self.dir)
        tiles = self._layers()[build_mvt.ZOOM_DETAIL]
        double_lines = []
        for tile in tiles:
            layer = tile.get(build_mvt.LAYER_MARKINGS)
            if not layer:
                continue
            for ft in layer["features"]:
                props = {layer["keys"][ft["tags"][i]]: layer["values"][ft["tags"][i + 1]]
                         for i in range(0, len(ft["tags"]), 2)}
                if props.get("centre") == build_mvt.CENTRE_SOLID and props.get("double"):
                    double_lines.append(ft)
        self.assertGreaterEqual(len(double_lines), 2, "4+ полосная двусторонняя должна иметь двойную сплошную")

    def test_asymmetric_lanes_forward_backward_shifts_centre_and_arrows(self):
        flags = build_mvt.FLAG_LANES_TAGGED | (3 << 4)
        road = (4, flags, [(69.278, 41.311), (69.282, 41.311)], "Асимметричная")
        road_meta = {id(road): {"fwd": 2, "bwd": 1}}
        offsets, width = build_mvt.marking_offsets(road, {id(road): 10.5}, road_meta)
        centres = [o for o, c in offsets if c]
        lanes = [o for o, c in offsets if not c]
        self.assertEqual(len(centres), 1)
        self.assertAlmostEqual(centres[0], -1.75, places=2, msg="осевая сдвинута к 1 встречной полосе")
        self.assertEqual(len(lanes), 1, "один разделитель между 2 попутными полосами")
        self.assertAlmostEqual(lanes[0], 1.75, places=2)
        # Стрелки на попутной половине (2 полосы) и на встречной (1 полоса) встают ровно по полосам.
        idx = build_mvt.OverlapIndex([road], {id(road): 10.5}, road_meta)
        fwd_flags = build_roads.pack_turns(build_roads.point_flags(90, 10),
                                           build_roads.parse_turn_lanes("left|through"))
        fwd_row = list(build_mvt.lane_arrows(build_roads.POINT_LANE_ARROWS, fwd_flags,
                                             (69.280, 41.311), setback=0, carriageway=idx.carriageway))
        self.assertEqual(len(fwd_row), 2)
        bwd_flags = build_roads.pack_turns(build_roads.point_flags(270, 10),
                                           build_roads.parse_turn_lanes("through"))
        bwd_row = list(build_mvt.lane_arrows(build_roads.POINT_LANE_ARROWS, bwd_flags,
                                             (69.280, 41.311), setback=0, carriageway=idx.carriageway))
        self.assertEqual(len(bwd_row), 1)

    def test_bus_lane_emits_solid_separator_and_bus_a_symbols(self):
        flags = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (3 << 4)
        road = (3, flags, [(69.278, 41.311), (69.280, 41.311)], "Амира Темура")
        road_meta = {id(road): {"bus_fwd": (2,), "bus_fwd_n": 3}}
        marks = list(build_mvt._markings([road], {id(road): 10.5}, None, None, road_meta, True))
        solids = [m for m in marks if m[2] and not m[1]]
        dashed = [m for m in marks if not m[2] and not m[1]]
        self.assertEqual(len(solids), 1, "граница с полосой «А» — сплошная")
        self.assertEqual(len(dashed), 1, "граница между обычными полосами — пунктир")
        build_mvt.build_mvt([road], self.dir, widths={id(road): 10.5}, road_meta=road_meta)
        tiles = self._layers()[build_mvt.ZOOM_DETAIL]
        bus_a = []
        for tile in tiles:
            layer = tile.get(build_mvt.LAYER_ARROWS)
            if not layer:
                continue
            for ft in layer["features"]:
                props = {layer["keys"][ft["tags"][i]]: layer["values"][ft["tags"][i + 1]]
                         for i in range(0, len(ft["tags"]), 2)}
                if props.get("turn") == build_roads.TURN_BUS_A:
                    bus_a.append(props)
        self.assertGreaterEqual(len(bus_a), 2, "вдоль 160 м полосы «А» должны стоять значки А")
        self.assertTrue(all(p.get("bus") is True for p in bus_a))

    def test_change_lanes_and_unpaved_road_behaviour(self):
        flags = build_mvt.FLAG_LANES_TAGGED | build_mvt.FLAG_ONEWAY | (3 << 4)
        road = (3, flags, [(69.278, 41.311), (69.280, 41.311)], "Проспект")
        road_meta = {id(road): {"solid_fwd": (1,), "solid_fwd_n": 3}}
        marks = list(build_mvt._markings([road], {id(road): 10.5}, None, None, road_meta, False))
        self.assertEqual(sum(1 for m in marks if m[2]), 1)
        dirt = (6, build_roads.FLAG_UNPAVED | (2 << 4), [(69.278, 41.312), (69.280, 41.312)], "")
        self.assertEqual(list(build_mvt._markings([dirt])), [])
        self.assertTrue(build_mvt._road_props(dirt).get("unpaved"))

    def test_slim_mvt_omits_legacy_layers_and_far_zoom(self):
        road = (3, build_mvt.FLAG_ONEWAY | (2 << 4), [(69.278, 41.311), (69.280, 41.311)], "Тест")
        park = (2, 1, [(69.278, 41.311), (69.279, 41.311), (69.279, 41.312), (69.278, 41.312)])
        place = (1, 0, [(69.279, 41.311)], "Ташкент")
        bump = (2, build_roads.point_flags(90, 7), [(69.279, 41.311)])
        light = (1, build_roads.point_flags(90, 7), [(69.2795, 41.311)])
        build_mvt.build_mvt([road], self.dir, areas=[park], points=[bump, light],
                            far=[road], far_areas=[park], places=[place], slim=True)
        by_zoom = self._layers()
        self.assertNotIn(build_mvt.ZOOM_FAR, by_zoom)
        all_layers = {}
        for tile in by_zoom[build_mvt.ZOOM_DETAIL]:
            for lname, lval in tile.items():
                all_layers.setdefault(lname, []).extend(lval["features"])
        self.assertIn(build_mvt.LAYER_ROADS, all_layers)
        self.assertNotIn(build_mvt.LAYER_LAND, all_layers)
        self.assertNotIn(build_mvt.LAYER_PLACES, all_layers)
        # В points остаётся только лежачий (kind=2), без светофора (kind=1).
        self.assertEqual(len(all_layers.get(build_mvt.LAYER_POINTS, ())), 1)

    def test_taper_targets_handles_two_way_start_to_start_seam(self):
        joint = (69.280, 41.311)
        a = (3, 0, [joint, (69.278, 41.311)], "Улица")
        b = (3, 0, [joint, (69.282, 41.311)], "Улица")
        tapers = build_mvt.taper_targets([a, b], {id(a): 14.0, id(b): 18.0})
        self.assertEqual(tapers[id(a)], [16.0, None])
        self.assertEqual(tapers[id(b)], [16.0, None])

    def test_mvt_encode_geometry_deduplicates_consecutive_points(self):
        geom = mvt.encode_geometry(mvt.LINESTRING, [[(10, 10), (10, 10), (20, 10), (20, 10), (30, 15)]])
        # MoveTo(1), LineTo(2) — 2 уникальных шага вместо 4.
        self.assertEqual(geom[0], (1 << 3) | 1)
        self.assertEqual(geom[3], (2 << 3) | 2)



class CorridorEndTests(unittest.TestCase):
    """Концы коридора у перекрёстка и разделительная вокруг него (сборка 15.12
    встала на воротах качества: линии в узле, осколок разделительной)."""

    CORE = [(69.2500, 41.3000), (69.2504, 41.3000), (69.2504, 41.3003), (69.2500, 41.3003)]

    def test_open_end_at_a_junction_is_trimmed_joined_end_is_not(self):
        piece = (3, build_mvt.build_roads.FLAG_ONEWAY,
                 [(69.2490, 41.3001), (69.2496, 41.3001), (69.2500, 41.3001)], "")
        before = (3, build_mvt.build_roads.FLAG_ONEWAY, [(69.2480, 41.3001), (69.2490, 41.3001)], "")
        out, trimmed = build_mvt.trim_corridor_ends([before, piece], [self.CORE])
        self.assertEqual(len(trimmed), 1, "обрезан только конец у узла")
        end = out[1][2][-1]
        kx = 111_320 * math.cos(math.radians(41.3001))
        self.assertAlmostEqual((69.2500 - end[0]) * kx, build_mvt.BUS_END_TRIM_METERS, delta=0.5)
        self.assertEqual(out[0][2], before[2])

    def test_no_core_nothing_trimmed(self):
        piece = (3, 0, [(69.2400, 41.3101), (69.2410, 41.3101)], "")
        out, trimmed = build_mvt.trim_corridor_ends([piece], [self.CORE])
        self.assertEqual((out, trimmed), ([piece], []))

    def test_small_or_thin_median_next_to_corridor_is_asphalt(self):
        bus = build_mvt.JunctionMask(build_mvt.busway_ribbons(
            [(3, 0, [(69.2500, 41.3000), (69.2520, 41.3000)], "")], 3.0))
        # Узкая полоса 2 м × 160 м вдоль коридора — зазор, не газон.
        dy = 2.0 / 111_320
        sliver = [(69.2500, 41.30003), (69.2519, 41.30003), (69.2519, 41.30003 + dy), (69.2500, 41.30003 + dy)]
        self.assertTrue(build_mvt.is_corridor_stub(sliver, bus))
        # Широкий газон 12 м далеко от коридора — остров.
        wide = [(69.2500, 41.3010), (69.2519, 41.3010), (69.2519, 41.3011), (69.2500, 41.3011)]
        self.assertFalse(build_mvt.is_corridor_stub(wide, bus))
        self.assertFalse(build_mvt.is_corridor_stub(sliver, None))


class BuswayTests(unittest.TestCase):
    """Автобусный коридор: лента и своя разметка поверх проезжих, остановки."""

    LAT = 41.311
    KY = 111_320.0

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = self.tmp.name
        self.kx = 111_320 * math.cos(math.radians(self.LAT))

    def tearDown(self):
        self.tmp.cleanup()

    def east(self, north_m, lon0=69.278, lon1=69.282, flags=None, lanes=3, cls=3):
        """Лента на восток в north_m метрах севернее LAT."""
        lat = self.LAT + north_m / self.KY
        flags = (build_mvt.FLAG_ONEWAY | build_mvt.FLAG_LANES_TAGGED) if flags is None else flags
        return (cls, build_roads.with_lanes(flags, lanes), [(lon0, lat), (lon1, lat)], "")

    def busway(self, north_m, oneway=True, lanes=1, reverse=False, lon0=69.2785, lon1=69.2815):
        flags = build_roads.with_lanes(build_mvt.FLAG_ONEWAY if oneway else 0, lanes)
        lat = self.LAT + north_m / self.KY
        points = [(lon0, lat), (lon1, lat)]
        return (build_roads.BUSWAY_DRAW_CLASS, flags, points[::-1] if reverse else points, "")

    def features(self, layer_name):
        out = []
        for folder, _dirs, names in os.walk(os.path.join(self.dir, "mvt", str(build_mvt.ZOOM_DETAIL))):
            for name in names:
                with open(os.path.join(folder, name), "rb") as handle:
                    layer = parse(handle.read()).get(layer_name)
                if not layer:
                    continue
                for ft in layer["features"]:
                    props = {layer["keys"][ft["tags"][i]]: layer["values"][ft["tags"][i + 1]]
                             for i in range(0, len(ft["tags"]), 2)}
                    out.append((ft["type"], props))
        return out

    def north_of(self, line):
        return [(p[1] - self.LAT) * self.KY for p in line]

    def test_busway_ribbon_is_plain_asphalt_for_the_old_style(self):
        bus = self.busway(9.0, lanes=2, oneway=False)
        props = build_mvt.busway_props(bus)
        # Старый стиль рисует ленту cls ≤ 7 без tunnel обычным асфальтом.
        self.assertEqual(props["cls"], 3)
        self.assertEqual(props["width"], 7.0)
        self.assertTrue(props["bus"])
        self.assertTrue(props["inner"])
        self.assertNotIn("tunnel", props)
        self.assertNotIn("name", props)
        build_mvt.build_mvt([self.east(0.0)], self.dir, busways=[bus])
        ribbons = [p for _t, p in self.features(build_mvt.LAYER_ROADS) if p.get("bus")]
        self.assertTrue(ribbons)
        self.assertTrue(all(p == props for p in ribbons))

    def test_carriageway_markings_cut_under_corridor_but_corridor_keeps_its_own(self):
        road = self.east(0.0)        # 3 полосы, 11,25 м: линии в 1,875 м к северу и к югу
        bus = self.busway(2.0)       # лента 0,25…3,75 м к северу
        plain = list(build_mvt._markings([road]))
        self.assertEqual(len(plain), 2)
        overlap = build_mvt.OverlapIndex([road])
        overlap.add_busways([bus])
        cut = list(build_mvt._markings([road], overlap=overlap))
        north = [line for line, *_ in cut if self.north_of(line)[0] > 0]
        south = [line for line, *_ in cut if self.north_of(line)[0] < 0]
        self.assertEqual(len(south), 1, "линия вне коридора цела")
        self.assertEqual(len(north), 2, "под коридором — разрыв, по концам линия остаётся")
        for line in north:
            self.assertTrue(all(lon < 69.2785 or lon > 69.2815 for lon, _lat in line))
        own = list(build_mvt.busway_lines([bus]))
        self.assertEqual(len(own), 2, "обе кромки коридора на месте, хоть и лежат на ленте проезжей")
        self.assertTrue(all(props["bus"] and props["solid"] for _line, props in own))

    def test_two_way_busway_has_a_solid_between_directions(self):
        bus = self.busway(0.0, oneway=False, lanes=2)
        lines = list(build_mvt.busway_lines([bus]))
        offsets = sorted(round(self.north_of(line)[0], 1) for line, _props in lines)
        edge = round(3.5 - build_mvt.BUS_EDGE_INSET_METERS, 1)
        self.assertEqual(offsets, [-edge, 0.0, edge])
        self.assertTrue(all(props.get("solid") for _line, props in lines))
        symbols = list(build_mvt.busway_symbols([bus]))
        bearings = {props["bearing"] for _spot, props in symbols}
        self.assertEqual(bearings, {90, 270}, "«А» каждой полосы — по её ходу")

    def test_opposite_oneway_busways_share_one_inner_line(self):
        there = self.busway(0.0)
        back = self.busway(4.3, reverse=True)
        lines = list(build_mvt.busway_lines([there, back]))
        middle = [line for line, _p in lines if 0.5 < self.north_of(line)[0] < 3.8]
        self.assertEqual(len(middle), 1, "между встречными — одна сплошная, не две")
        apart = list(build_mvt.busway_lines([there, self.busway(10.0, reverse=True)]))
        self.assertEqual(len(apart), 4)

    def test_corridor_symbols_along_every_lane(self):
        bus = self.busway(0.0)
        symbols = list(build_mvt.busway_symbols([bus]))
        self.assertGreaterEqual(len(symbols), 3)
        self.assertTrue(all(props["turn"] == build_roads.TURN_BUS_A and props["bus"]
                            for _spot, props in symbols))

    def test_arrows_of_carriageway_do_not_stand_on_corridor(self):
        road = self.east(0.0)
        overlap = build_mvt.OverlapIndex([road])
        axis = (69.280, self.LAT)
        on_bus = (69.280, self.LAT + 2.0 / self.KY)
        self.assertFalse(overlap.crowded(on_bus, axis, 90.0))
        overlap.add_busways([self.busway(2.0)])
        self.assertTrue(overlap.crowded(on_bus, axis, 90.0))
        self.assertFalse(overlap.crowded((69.280, self.LAT - 2.0 / self.KY), axis, 90.0))

    def test_median_under_corridor_is_cut_away(self):
        def at(east_m, north_m):
            return (69.2795 + east_m / self.kx, self.LAT + north_m / self.KY)
        strip = [at(0, -4), at(100, -4), at(100, 4), at(0, 4)]
        bus = self.busway(0.0, lon0=69.2790, lon1=69.2815)
        cover = build_mvt.JunctionMask(build_mvt.busway_ribbons([bus], build_mvt.BUS_MEDIAN_CLEAR_METERS))
        kept, _shards = build_mvt.clip_strip(strip, cover)
        for east_m in range(5, 100, 10):
            point = at(east_m, 0.0)
            self.assertFalse(any(build_mvt._inside(point, piece) for piece in kept), east_m)
        self.assertTrue(any(build_mvt._inside(at(50, -3.0), piece) for piece in kept),
                        "газон вне коридора остаётся")

    def test_slanted_tail_of_corridor_is_dropped_and_cuts_nothing(self):
        road = self.east(0.0, lon0=69.2770, lon1=69.2830)
        lat = lambda north: self.LAT + north / self.KY
        # 170 м вдоль проспекта в 8 м от оси, потом хвост наискосок через его полосы (13°).
        bus = (build_roads.BUSWAY_DRAW_CLASS, build_roads.with_lanes(build_mvt.FLAG_ONEWAY, 1),
               [(69.2780, lat(8.0)), (69.2800, lat(8.0)), (69.2807, lat(-6.0))], "")
        kept, dropped = build_mvt.corridor_parallel([bus], [road])
        self.assertEqual(len(kept), 1)
        self.assertAlmostEqual(kept[0][2][0][0], 69.2780, places=6)
        self.assertLess(max(p[0] for p in kept[0][2]), 69.28005, "хвост не рисуется")
        self.assertTrue(all(abs((p[1] - self.LAT) * self.KY - 8.0) < 0.01 for p in kept[0][2]))
        self.assertEqual(len(dropped), 1)
        self.assertAlmostEqual(dropped[0][1], 60.0, delta=6.0)
        overlap = build_mvt.OverlapIndex([road])
        overlap.add_busways(kept)
        lines = [line for line, *_ in build_mvt._markings([road], overlap=overlap)]
        self.assertEqual(len(lines), 2, "пунктиры проспекта под хвостом целы")
        build_mvt.build_mvt([road], self.dir, busways=[bus])
        ribbons = [p for _t, p in self.features(build_mvt.LAYER_ROADS) if p.get("bus")]
        self.assertTrue(ribbons)

    def test_parallel_corridor_stays_whole(self):
        road = self.east(0.0, lon0=69.2770, lon1=69.2830)
        bus = self.busway(8.0)
        kept, dropped = build_mvt.corridor_parallel([bus], [road])
        self.assertEqual(kept, [bus])
        self.assertEqual(dropped, [])
        far = self.busway(40.0)
        self.assertEqual(build_mvt.corridor_parallel([far], [road])[0], [far], "без проезжих рядом — как есть")

    def test_kerb_and_divider_leave_the_corridor(self):
        overlap = build_mvt.OverlapIndex([])
        overlap.add_busways([self.busway(0.0)])
        lat = lambda north: self.LAT + north / self.KY
        across = [(69.2800, lat(-10.0)), (69.2800, lat(10.0))]
        pieces = build_mvt.off_corridor(across, overlap, 0.5, 1.5)
        self.assertEqual(len(pieces), 2)
        for piece in pieces:
            self.assertTrue(all(abs((p[1] - self.LAT) * self.KY) >= 1.7 for p in piece))
        aside = [(69.2790, lat(5.0)), (69.2810, lat(5.0))]
        self.assertIs(build_mvt.off_corridor(aside, overlap)[0], aside)

    def stop(self, north_m, east_from=69.2798, east_to=69.2800):
        lat = self.LAT + north_m / self.KY
        return ([(east_from, lat), (east_to, lat)], False, "Остановка")

    def test_only_island_stop_of_the_corridor_is_drawn(self):
        road = self.east(-12.0)
        bus = self.busway(0.0)
        island = self.stop(3.0)
        pavement = self.stop(-19.0)
        found = build_mvt.corridor_stops([island, pavement], [bus], [road])
        self.assertEqual(len(found), 1)
        centre, ring, name, sides = found[0]
        self.assertEqual(name, "Остановка")
        self.assertIsNotNone(ring)
        (_road, start, end, side), = sides
        self.assertEqual(side, -1.0, "платформа к северу — слева по ходу")
        self.assertGreater(end - start, 10.0)
        zigzag = build_mvt.stop_zigzag(bus, start, end, side)
        offsets = self.north_of(zigzag)
        self.assertGreater(len(offsets), 10)
        for k, north in enumerate(offsets):
            self.assertAlmostEqual(north, 1.55 if k % 2 == 0 else 0.55, delta=0.05)

    def test_stop_and_zigzag_go_to_their_own_layer(self):
        road = self.east(-12.0)
        bus = self.busway(0.0)
        build_mvt.build_mvt([road], self.dir, busways=[bus], transit_stops=[self.stop(3.0)])
        transit = self.features(build_mvt.LAYER_TRANSIT)
        self.assertEqual({props["kind"] for _t, props in transit}, {"stop", "zigzag"})
        # Старые слои points и markings новых видов не несут — старый стиль их
        # не нарисует чужим значком или белой линией.
        self.assertFalse(any(props.get("kind") in ("stop", "zigzag")
                             for _t, props in self.features(build_mvt.LAYER_POINTS)))
        self.assertFalse(any("kind" in props for _t, props in self.features(build_mvt.LAYER_MARKINGS)))
        islands = [p for t, p in self.features(build_mvt.LAYER_SURFACE)
                   if p.get("kind") == build_roads.AREA_MEDIAN and p.get("island")]
        self.assertEqual(len(islands), 1)
        self.assertTrue(islands[0].get("concrete"))



class BigRingMvtTests(unittest.TestCase):
    """Большая круговая площадь: пунктир по кругу, островки, ядра узлов."""

    def setUp(self):
        from test_build_roads import ring_square
        self.ring_square = ring_square
        self.kx = 111_320 * math.cos(math.radians(41.30))

    def widths(self, roads):
        return {id(piece): street[4] for street, chain in build_roads.street_chains(roads) for piece in chain}

    def test_ring_dashes_run_round_except_mouths(self):
        roads, ring = self.ring_square()
        widths = self.widths(roads)
        lines = [line for line, centre, _solid, _bridge in
                 build_mvt._markings(roads, widths, None, build_mvt.OverlapIndex(roads, widths), {}, True)
                 if not centre]

        def on_ring(p):
            return min(build_mvt._segment_m(p, a, b, self.kx) for r in ring for a, b in zip(r[2], r[2][1:])) < 5.0

        drawn = sum(build_mvt._polyline_m(line) for line in lines if all(on_ring(p) for p in line))
        length = sum(build_mvt._polyline_m(r[2]) for r in ring)
        # Устья: у каждого примыкания — ширина въезда и метр с каждой стороны.
        mouths = 2 * 2 * (7.5 + build_mvt.RING_CUT_MARGIN_METERS) + 4 * 2 * (5.6 + build_mvt.RING_CUT_MARGIN_METERS)
        self.assertGreaterEqual(drawn, 0.8 * 2 * (length - mouths), (drawn, length, mouths))
        # Проспект через центр — со своей разметкой.
        through = [line for line in lines if not all(on_ring(p) for p in line)
                   and all(abs((p[1] - 41.30) * 111_320) < 12 and abs((p[0] - 69.27) * self.kx) < 25 for p in line)]
        self.assertTrue(through)

    def test_middle_with_own_park_or_trees_is_left_to_them(self):
        plain, _ = self.ring_square(through=False)
        widths = self.widths(plain)
        self.assertEqual(len(build_mvt.ring_islands(plain, widths)), 1)
        tree = (69.27 + 3 / self.kx, 41.30 + 4 / 111_320)
        self.assertEqual(build_mvt.ring_islands(plain, widths, keep=[tree]), [], "деревья OSM не прячутся")
        park = [(69.27 + x / self.kx, 41.30 + y / 111_320) for x, y in ((-8, -8), (8, -8), (8, 8), (-8, 8))]
        self.assertEqual(build_mvt.ring_islands(plain, widths, green=[park]), [], "парк OSM не накрывается")
        far = (69.27 + 300 / self.kx, 41.30)
        self.assertEqual(len(build_mvt.ring_islands(plain, widths, keep=[far])), 1)

    def test_ring_lights_stand_at_their_own_stop_lines(self):
        def at(x, y):
            return (69.27 + x / self.kx, 41.30 + y / 111_320)
        north_stop = [at(-6, 45), at(6, 45)]
        inner_stop = [at(-6, 10), at(6, 10)]
        signals = [at(8, 48), at(9, 49), at(40, -40)]
        lights = build_mvt.ring_lights(signals, build_mvt.StopIndex([north_stop, inner_stop]))
        self.assertEqual(len(lights), 2, "свой значок у каждого подхода")
        north = min(lights, key=lambda p: abs(p[1] - 41.30 - 45 / 111_320))
        self.assertAlmostEqual((north[1] - 41.30) * 111_320, 45.0, delta=0.5)
        self.assertGreater((north[0] - 69.27) * self.kx, 6.0, "у края своей стоп-линии, не внутренней")
        lone = max(lights, key=lambda p: -(p[1] - 41.30))
        self.assertAlmostEqual((lone[0] - 69.27) * self.kx, 40.0, delta=0.5)

    def test_ring_nodes_are_not_a_crossing_core(self):
        roads, _ring = self.ring_square()
        self.assertEqual(build_mvt.crossing_cores(roads), [])

    def test_crescents_are_concrete_islands_and_the_middle_is_green(self):
        roads, _ring = self.ring_square()
        islands = build_mvt.ring_islands(roads, self.widths(roads))
        concrete = [shape for shape, is_concrete in islands if is_concrete]
        self.assertEqual(len(concrete), 2, "полумесяцы над и под проспектом")
        for shape in concrete:
            ys = [(p[1] - 41.30) * 111_320 for p in shape]
            self.assertTrue(all(y > 0 for y in ys) or all(y < 0 for y in ys))
        plain, _ = self.ring_square(through=False)
        middle = build_mvt.ring_islands(plain, self.widths(plain))
        self.assertEqual([is_concrete for _shape, is_concrete in middle], [False], "середина круга — газон")


if __name__ == "__main__":
    unittest.main(verbosity=1)


class CornerSidewalkTests(unittest.TestCase):
    """Тротуар вокруг угла: справа от бордюра, мимо асфальта."""

    def test_band_lies_right_of_the_kerb(self):
        kerb = [(69.28, 41.31), (69.2801, 41.31)]              # на восток: справа — юг
        rings = build_mvt.corner_sidewalk(kerb, build_mvt.JunctionMask([]))
        self.assertEqual(len(rings), 1)
        self.assertTrue(all(lat < 41.31 for _lon, lat in rings[0]))

    def test_band_stays_off_asphalt(self):
        kerb = [(69.28, 41.31), (69.2801, 41.31)]
        south = [(69.2799, 41.3099), (69.2802, 41.3099), (69.2802, 41.31), (69.2799, 41.31)]
        self.assertEqual(build_mvt.corner_sidewalk(kerb, build_mvt.JunctionMask([south])), [])
