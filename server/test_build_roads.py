#!/usr/bin/env python3
"""Тесты сборки дорожных тайлов. Запуск: python3 server/test_build_roads.py

Главное, что здесь сторожится, — контракт с телефоном: формат дельт,
раскладка по тайлам (дорога на границе — в обоих) и то, что sha256 в индексе
считан от РОВНО тех байтов, которые лежат в файле тайла: подпись владельца
накрывает тайлы именно через эти хэши.
"""
import hashlib
import json
import os
import shutil
import tempfile
import io
import itertools
import math
import sys
import unittest
from collections import defaultdict

import build_roads
import build_mvt


def decode(encoded):
    """Эталонный декодер дельт — то же самое делает телефон (RoadTiles)."""
    points = []
    lat, lon = encoded[0], encoded[1]
    points.append((lat / build_roads.SCALE, lon / build_roads.SCALE))
    for i in range(2, len(encoded), 2):
        lat += encoded[i]
        lon += encoded[i + 1]
        points.append((lat / build_roads.SCALE, lon / build_roads.SCALE))
    return points


class EncodeTests(unittest.TestCase):
    def test_round_trip(self):
        # GeoJSON: [lon, lat]; декодер обязан вернуть те же точки в 1e-5°.
        source = [(69.25, 41.31), (69.251, 41.311), (69.253, 41.311)]
        encoded = build_roads.encode(source)
        decoded = decode(encoded)
        self.assertEqual(len(decoded), 3)
        for (lat, lon), (src_lon, src_lat) in zip(decoded, source):
            self.assertAlmostEqual(lat, src_lat, places=5)
            self.assertAlmostEqual(lon, src_lon, places=5)

    def test_duplicate_points_dropped(self):
        # После квантования соседние точки часто совпадают — чистый мусор.
        encoded = build_roads.encode([(69.25, 41.31), (69.25, 41.31),
                                      (69.251, 41.31)])
        self.assertEqual(len(encoded), 4, "дубль обязан быть выброшен")


class OrientationTests(unittest.TestCase):
    def test_upper_bridge_level_bit_only_for_layer_two_and_up(self):
        up = build_roads.FLAG_LEVEL_UP
        self.assertFalse(build_roads.flags_of({"bridge": "yes", "layer": "1"}) & up)
        self.assertFalse(build_roads.flags_of({"bridge": "yes"}) & up)
        self.assertTrue(build_roads.flags_of({"bridge": "yes", "layer": "2"}) & up)
        self.assertTrue(build_roads.flags_of({"bridge": "viaduct", "layer": "3"}) & up)
        self.assertFalse(build_roads.flags_of({"layer": "2"}) & up, "только у мостов")
        self.assertFalse(build_roads.flags_of({"bridge": "yes", "layer": "чушь"}) & up)
        # Бит выше всех, что читает клиент (маски 1…8 и полосы 4–7).
        self.assertGreater(up, build_roads.FLAG_LANES_MASK | build_roads.FLAG_RING)
        self.assertTrue(build_roads.topo(up), "ярус — характер: с нижним не склеивается")

    def test_reverse_oneway_is_flipped(self):
        # oneway=-1: односторонняя ПРОТИВ порядка точек. Телефон рисует
        # стрелки по порядку точек, поэтому геометрия разворачивается здесь.
        points = [(69.25, 41.31), (69.26, 41.31)]
        flipped = build_roads.oriented(points, {"oneway": "-1"})
        self.assertEqual(flipped[0], (69.26, 41.31))
        self.assertEqual(build_roads.flags_of({"oneway": "-1"}),
                         build_roads.FLAG_ONEWAY)

    def test_normal_oneway_is_untouched(self):
        points = [(69.25, 41.31), (69.26, 41.31)]
        self.assertEqual(build_roads.oriented(points, {"oneway": "yes"}), points)
        self.assertEqual(build_roads.oriented(points, {}), points)


class TileTests(unittest.TestCase):
    def test_border_road_lands_in_both_tiles(self):
        # Дорога через границу тайлов 0.5°: обязана лежать в обоих целиком.
        keys = build_roads.tile_keys_of([(69.49, 41.31), (69.51, 41.31)])
        self.assertEqual(len(keys), 2)

    def test_key_matches_client_formula(self):
        # (41.31 + 90) / 0.5 = 262.62 → 262; (69.25 + 180) / 0.5 = 498.5 → 498.
        self.assertEqual(build_roads.tile_key(41.31, 69.25), "262_498")

    def test_index_sha_matches_file_bytes(self):
        roads = [(3, 0, [(69.25, 41.31), (69.251, 41.311)], "")]
        with tempfile.TemporaryDirectory() as work:
            index, _ = build_roads.write_tiles(roads, work)
            self.assertIn("262_498", index)
            blob = open(os.path.join(work, "tile_262_498.json"), "rb").read()
            self.assertEqual(index["262_498"]["sha256"],
                             hashlib.sha256(blob).hexdigest(),
                             "подпись индекса накрывает тайл через этот sha")
            self.assertEqual(index["262_498"]["bytes"], len(blob))
            # И сам индексный payload лежит рядом и разбирается.
            payload = json.load(open(os.path.join(work, "index_payload.json")))
            self.assertEqual(payload["version"], 1)
            self.assertEqual(payload["tileDegrees"], build_roads.TILE_DEGREES)
            self.assertEqual(payload["tiles"]["262_498"]["sha256"],
                             index["262_498"]["sha256"])

    def test_tile_format_is_what_phone_expects(self):
        roads = [(1, 3, [(69.25, 41.31), (69.251, 41.311)], "")]
        with tempfile.TemporaryDirectory() as work:
            build_roads.write_tiles(roads, work)
            tile = json.load(open(os.path.join(work, "tile_262_498.json")))
            self.assertEqual(tile["version"], 1)
            code, flags, encoded = tile["roads"][0]
            self.assertEqual(code, 1)
            self.assertEqual(flags, 3)   # oneway | bridge
            self.assertEqual(decode(encoded)[0], (41.31, 69.25))


class GeneraliseTests(unittest.TestCase):
    """Генерализация: то, что раньше считал телефон на каждом квартале.

    Тесты здесь про ЗАПРЕТЫ. Дорожная сеть едет на телефоны молча и рисуется
    водителю за рулём — значит выдумать дорогу нельзя, развернуть
    одностороннюю нельзя, сшить магистраль с двором нельзя.
    """

    def road(self, code, flags, coords, name=""):
        return (code, flags, [(lon, lat) for lat, lon in coords], name)

    def line_north(self, code, flags, lon, lat0, lat1, steps=4, name=""):
        step = (lat1 - lat0) / steps
        return self.road(code, flags,
                         [(lat0 + step * i, lon) for i in range(steps + 1)], name)

    def test_side_road_ending_mid_way_becomes_a_node(self):
        # Главный случай, ради которого написана разрезка. В OSM топология
        # УЗЛОВАЯ: проспект проходит СКВОЗЬ перекрёсток одной линией, а боковая
        # улица в него упирается. Общий узел — внутренняя вершина одной линии
        # и конец другой, и склейка по концам его не видит вовсе.
        avenue = self.road(3, 0, [(41.300, 69.25), (41.301, 69.25), (41.302, 69.25)])
        side = self.road(3, 0, [(41.301, 69.25), (41.301, 69.252)])
        split = build_roads.split_at_junctions([avenue, side])
        self.assertEqual(len(split), 3, "проспект обязан разрезаться на узле")
        ends = {(round(r[2][0][1], 5), round(r[2][0][0], 5)) for r in split}
        ends |= {(round(r[2][-1][1], 5), round(r[2][-1][0], 5)) for r in split}
        self.assertIn((41.301, 69.25), ends)

    def test_split_does_not_cut_at_shape_vertices(self):
        # Вершина, через которую проходит одна линия, — это форма дороги, а не
        # перекрёсток. Резать по ней значило бы рассыпать сеть на отрезки.
        lonely = self.road(3, 0, [(41.300, 69.25), (41.301, 69.251), (41.302, 69.25)])
        self.assertEqual(len(build_roads.split_at_junctions([lonely])), 1)

    def test_loop_does_not_declare_itself_a_junction(self):
        # Кольцо возвращается в свою же вершину. Без дедупликации внутри линии
        # оно объявило бы себя перекрёстком и развалилось на куски.
        ring = self.road(3, 0, [(41.300, 69.250), (41.301, 69.251),
                                (41.300, 69.252), (41.300, 69.250)])
        self.assertEqual(len(build_roads.split_at_junctions([ring])), 1)

    def test_simplification_runs_after_the_graph_is_built(self):
        # Дуглас—Пекер держит концы, но выбрасывает внутренние вершины. Пока
        # он стоял ПЕРВЫМ, он стирал узлы перекрёстков раньше, чем из них
        # строился граф: на живом тайле Ташкента 20% концов оказались лежащими
        # на ОТРЕЗКЕ чужой линии, а не на её вершине.
        #
        # Узел здесь почти на прямой — ровно тот случай, который упрощение
        # съедает первым.
        avenue = self.road(3, 0, [(41.3000, 69.2500), (41.3010, 69.25001),
                                  (41.3020, 69.2500)])
        side = self.road(3, 0, [(41.3010, 69.25001), (41.3010, 69.2520)])
        tolerance = 4.0 / build_roads.LAT_METERS
        result = build_roads.generalise([avenue, side], tolerance)
        joints = [p for r in result for p in (r[2][0], r[2][-1])]
        self.assertTrue(any(abs(lat - 41.3010) < 1e-6 and abs(lon - 69.25001) < 1e-6
                            for lon, lat in joints),
                        "узел перекрёстка обязан пережить упрощение")

    def test_chain_of_ways_becomes_one_street(self):
        a = self.line_north(3, 0, 69.25, 41.300, 41.301)
        b = self.line_north(3, 0, 69.25, 41.301, 41.302)
        merged = build_roads.merge_ways([a, b])
        self.assertEqual(len(merged), 1, "два куска одной улицы — одна ломаная")
        self.assertEqual(merged[0][2][0], a[2][0])
        self.assertEqual(merged[0][2][-1], b[2][-1])

    def test_two_way_street_merges_the_same_in_any_order(self):
        # Склейка назад разворачивала кусок не в ту сторону: терялась первая
        # точка улицы, а точка стыка повторялась.
        a = self.road(3, 0, [(41.300, 69.25), (41.301, 69.25)])
        b = self.road(3, 0, [(41.301, 69.25), (41.302, 69.25)])
        c = self.road(3, 0, [(41.302, 69.25), (41.303, 69.25)])
        line = [(69.25, lat) for lat in (41.300, 41.301, 41.302, 41.303)]
        flip = lambda r: (r[0], r[1], list(reversed(r[2])), r[3])
        for order in itertools.permutations([a, b, c]):
            for mask in range(8):
                pieces = [flip(r) if mask >> i & 1 else r for i, r in enumerate(order)]
                merged = build_roads.merge_ways(pieces)
                self.assertEqual(len(merged), 1)
                self.assertIn(merged[0][2], (line, line[::-1]), pieces)

    def test_backward_hairpin_is_not_merged(self):
        # Шпилька в начале цепочки: проверка угла должна смотреть на точку
        # куска рядом с узлом, а не на его дальний конец.
        b = self.road(3, 0, [(41.301, 69.25), (41.302, 69.25)])
        h = self.road(3, 0, [(41.3019, 69.25005), (41.301, 69.25)])
        for order in ([b, h], [h, b], [b, (3, 0, h[2][::-1], "")]):
            merged = build_roads.merge_ways(order)
            self.assertEqual(sorted(r[2] for r in merged),
                             sorted(r[2] for r in order))

    def test_one_way_glues_only_forward(self):
        # Одностороннюю цепочку назад не наращиваем: порядок входа решает,
        # склеится ли улица, но точки не теряются и не повторяются.
        one = build_roads.FLAG_ONEWAY
        a = self.road(3, one, [(41.300, 69.25), (41.301, 69.25)])
        b = self.road(3, one, [(41.301, 69.25), (41.302, 69.25)])
        self.assertEqual([r[2] for r in build_roads.merge_ways([a, b])],
                         [a[2] + b[2][1:]])
        self.assertEqual([r[2] for r in build_roads.merge_ways([b, a])],
                         [b[2], a[2]])

    def test_different_classes_never_merge(self):
        big = self.line_north(3, 0, 69.25, 41.300, 41.301)
        yard = self.line_north(7, 0, 69.25, 41.301, 41.302)
        self.assertEqual(len(build_roads.merge_ways([big, yard])), 2)

    def test_hairpin_is_not_merged(self):
        # Улица не разворачивается на себя в узле: склеенная шпилька рисуется
        # штрихом туда и обратно, и на экране это шип, торчащий из дороги.
        a = self.road(3, 0, [(41.300, 69.2500), (41.302, 69.2500)])
        b = self.road(3, 0, [(41.300, 69.2501), (41.302, 69.2501)])
        self.assertEqual(len(build_roads.merge_ways([a, b])), 2)

    def test_turn_degrees_measures_the_bend(self):
        straight = build_roads._turn_degrees((69.25, 41.30), (69.25, 41.31),
                                             (69.25, 41.32))
        self.assertAlmostEqual(straight, 0, places=3)
        back = build_roads._turn_degrees((69.25, 41.30), (69.25, 41.31),
                                         (69.25, 41.30))
        self.assertAlmostEqual(back, 180, places=3)

    def test_fork_stops_the_chain(self):
        # В узле три конца: продолжение неоднозначно, и выбирать наугад
        # нельзя — улица честно обрывается на перекрёстке.
        trunk = self.line_north(3, 0, 69.25, 41.300, 41.301)
        left = self.road(3, 0, [(41.301, 69.25), (41.302, 69.249)])
        right = self.road(3, 0, [(41.301, 69.25), (41.302, 69.251)])
        self.assertEqual(len(build_roads.merge_ways([trunk, left, right])), 3)

    def test_one_way_is_never_reversed(self):
        # Обе идут К общей точке. Развернуть одну, чтобы сшить, значило бы
        # пустить стрелки направления против движения.
        a = self.line_north(3, build_roads.FLAG_ONEWAY, 69.25, 41.300, 41.301)
        b = self.road(3, build_roads.FLAG_ONEWAY,
                      [(41.302, 69.25), (41.301, 69.25)])
        self.assertEqual(len(build_roads.merge_ways([a, b])), 2)

    def test_stubs_go_after_merging(self):
        # Пять кусков по двадцать метров — стометровая улица. Отсев по длине
        # КУСКА убил бы её целиком.
        step = 20 / build_roads.LAT_METERS
        pieces = [self.road(6, 0, [(41.3 + step * i, 69.25),
                                   (41.3 + step * (i + 1), 69.25)])
                  for i in range(5)]
        self.assertEqual(len(build_roads.generalise(pieces, 0)), 1)

    def test_lone_stub_is_dropped(self):
        short = self.road(7, 0, [(41.3, 69.25),
                                 (41.3 + 10 / build_roads.LAT_METERS, 69.25)])
        self.assertEqual(build_roads.generalise([short], 0), [])

    def test_short_link_between_junctions_survives(self):
        """Перемычка короче порога — НЕ обрубок.

        Это причина жалобы «дороги сломанные», которую три раза подряд чинили
        отрисовкой. Кусок улицы между двумя примыканиями бывает короче
        двадцати метров сплошь и рядом, а правило «короче порога — вон»
        удаляло его вместе с хвостами. На его месте оставалась дыра ПОСРЕДИ
        улицы, и никакой рендер её закрыть не мог.

        Замерено на боевых тайлах вокруг перекрёстка Фурката и Ислама
        Каримова: 16 разрывов в круге 600 метров, медиана 15,2 м.
        """
        step = 30 / build_roads.LAT_METERS
        link = 12 / build_roads.LAT_METERS
        west = self.road(3, 0, [(41.3, 69.25), (41.3, 69.25 + step)])
        # перемычка: оба конца — в узлах, где стоят соседи
        middle = self.road(3, 0, [(41.3, 69.25 + step),
                                  (41.3, 69.25 + step + link)])
        east = self.road(4, 0, [(41.3, 69.25 + step + link),
                                (41.3, 69.25 + step + link + step)])
        kept = build_roads.drop_stubs([west, middle, east],
                                      build_roads.STUB_METERS)
        self.assertEqual(len(kept), 3, "перемычку выбросили — улица порвана")

    def test_short_tail_at_a_free_end_still_goes(self):
        # А вот хвост, у которого один конец висит, по-прежнему обрубок.
        step = 30 / build_roads.LAT_METERS
        tail = 12 / build_roads.LAT_METERS
        street = self.road(3, 0, [(41.3, 69.25), (41.3, 69.25 + step)])
        stub = self.road(7, 0, [(41.3, 69.25 + step),
                                (41.3, 69.25 + step + tail)])
        kept = build_roads.drop_stubs([street, stub], build_roads.STUB_METERS)
        self.assertEqual(len(kept), 1)

    def test_chaikin_keeps_ends_and_rounds_corner(self):
        corner = [(0.0, 0.0), (0.0, 1.0), (1.0, 1.0)]
        smoothed = build_roads.chaikin(corner)
        self.assertEqual(smoothed[0], corner[0])
        self.assertEqual(smoothed[-1], corner[-1])
        self.assertNotIn((0.0, 1.0), smoothed, "острый угол обязан исчезнуть")

    def test_opposite_carriageways_collapse(self):
        forward = self.line_north(3, build_roads.FLAG_ONEWAY, 69.2500,
                                  41.300, 41.303, steps=6)
        back = self.road(3, build_roads.FLAG_ONEWAY,
                         [(41.303 - 0.0005 * i, 69.2502) for i in range(7)])
        collapsed = build_roads.collapse_dual([forward, back], 45)
        self.assertEqual(len(collapsed), 1)
        self.assertFalse(collapsed[0][1] & build_roads.FLAG_ONEWAY,
                         "схлопнутая дорога двусторонняя: стрелки на ней были бы ложью")

    def test_axis_fades_instead_of_stepping_sideways(self):
        # Встречная проезжая часть покрывает только верх оси. Без затухания ось
        # прыгает вбок на половину разноса ровно там, где пара кончилась, — на
        # экране это излом асфальта, а не конец данных. Ровно этот излом и
        # приехал в симулятор, когда правило было починено на клиенте и забыто
        # на сервере.
        main = [(69.25, 41.300 + 0.00025 * i) for i in range(13)]
        back = [(69.2502, 41.303), (69.2502, 41.3015)]
        axis = build_roads.collapsed_axis(main, [back], 40)
        self.assertEqual(len(axis), len(main))
        self.assertAlmostEqual(axis[-1][0], 69.2501, places=4)
        self.assertAlmostEqual(axis[0][0], 69.25, places=5)
        steps = [abs(axis[i][0] - axis[i - 1][0]) for i in range(1, len(axis))]
        self.assertLess(max(steps) * build_roads.LAT_METERS, 6,
                        "ось обязана сходить плавно, а не шагом")

    def test_same_direction_roads_are_not_collapsed(self):
        # Дублёр в ту же сторону — вторая дорога, а не вторая проезжая часть.
        a = self.line_north(3, build_roads.FLAG_ONEWAY, 69.2500, 41.300, 41.303, steps=6)
        b = self.line_north(3, build_roads.FLAG_ONEWAY, 69.2502, 41.300, 41.303, steps=6)
        self.assertEqual(len(build_roads.collapse_dual([a, b], 45)), 2)

    def test_build_is_deterministic(self):
        # Недетерминированная сборка меняет sha256 всех тайлов каждую неделю,
        # и телефоны перекачивают их впустую.
        roads = [self.line_north(3, 0, 69.25, 41.300, 41.301),
                 self.line_north(6, 0, 69.251, 41.300, 41.302)]
        with tempfile.TemporaryDirectory() as a, tempfile.TemporaryDirectory() as b:
            build_roads.write_tiles(list(roads), a)
            build_roads.write_tiles(list(reversed(roads)), b)
            for name in sorted(os.listdir(a)):
                self.assertEqual(open(os.path.join(a, name), "rb").read(),
                                 open(os.path.join(b, name), "rb").read(),
                                 f"{name} зависит от порядка входа")

    def test_sub_metre_stub_is_not_written(self):
        # Огрызок короче метра после квантования — одна точка; клиенты до
        # 20.10 отбрасывали из-за такой записи весь тайл.
        street = self.line_north(6, 0, 69.25, 41.300, 41.302)
        stub = self.road(6, 0, [(41.3010000, 69.2510000), (41.3010001, 69.2510001)])
        with tempfile.TemporaryDirectory() as work:
            build_roads.write_tiles([street, stub], work)
            for name in os.listdir(work):
                if not name.startswith("road2_"):
                    continue
                with open(os.path.join(work, name)) as handle:
                    tile = json.load(handle)
                for entry in tile.get("roads", []):
                    self.assertGreaterEqual(len(entry[2]), 4, f"{name}: огрызок из одной точки")

    def test_yards_live_in_their_own_file(self):
        # Дворовые проезды — половина всех дорог, а видны только вблизи.
        # В общем файле телефон возил бы их всю дорогу впустую.
        avenue = self.line_north(3, 0, 69.249, 41.300, 41.302)
        street = self.line_north(6, 0, 69.25, 41.300, 41.302)
        yard = self.line_north(7, 0, 69.251, 41.300, 41.302)
        with tempfile.TemporaryDirectory() as work:
            build_roads.write_tiles([avenue, street, yard], work)
            names = os.listdir(work)
            self.assertTrue(any(n.endswith("_s.json") for n in names))
            self.assertTrue(any(n.endswith("_y.json") for n in names))
            yards = [n for n in names if n.endswith("_y.json")]
            with open(os.path.join(work, yards[0])) as handle:
                tile = json.load(handle)
            self.assertEqual({r[0] for r in tile["roads"]}, {7})
            # Ключ индекса составной: «тайл_набор» — клиент кладёт его в свой
            # плоский словарь без правки структуры.
            with open(os.path.join(work, "index_payload_v2.json")) as handle:
                payload = json.load(handle)
            self.assertEqual(payload["version"], 2)
            self.assertTrue(any(k.endswith("_y") for k in payload["tiles"]))
            self.assertTrue(any(k.endswith("_f") for k in payload["tiles"]),
                            "костяк района — свой набор, только крупные классы")


class BlockTests(unittest.TestCase):
    """Кварталы как грани дорожного графа.

    Контур квартала СЛЕДУЕТ из измеренных дорог — он не берётся ниоткуда.
    Поэтому тесты здесь про то, чтобы не выдумать: не назвать кварталом
    внешнюю область, не превратить тупик в двор, не посчитать грани там, где
    графа ещё нет.
    """

    def grid(self, cells=2, step=0.002):
        """Сетка улиц cells+1 на cells+1 — из неё выходит cells² кварталов."""
        lines = []
        for i in range(cells + 1):
            lat = 41.30 + step * i
            lines.append((3, 0, [(69.25 + step * j, lat) for j in range(cells + 1)], ""))
            lon = 69.25 + step * i
            lines.append((3, 0, [(lon, 41.30 + step * j) for j in range(cells + 1)], ""))
        return lines

    def test_grid_of_streets_yields_its_blocks(self):
        blocks = build_roads.build_blocks(
            build_roads.split_at_junctions(self.grid(cells=2)))
        self.assertEqual(len(blocks), 4)
        for _, flags, ring in blocks:
            self.assertEqual(flags, build_roads.AREA_FLAG_CLOSED)
            self.assertGreater(len(ring), 2)

    def test_outer_region_is_not_a_block(self):
        # Внешняя грань обходится в другую сторону и по площади больше всей
        # сетки. Назвать её кварталом значило бы залить полэкрана застройкой,
        # которой нет.
        blocks = build_roads.build_blocks(
            build_roads.split_at_junctions(self.grid(cells=2)))
        total = sum(abs(build_roads.signed_area_meters(r)) for _, _, r in blocks)
        whole = abs(build_roads.signed_area_meters(
            [(69.25, 41.30), (69.254, 41.30), (69.254, 41.304), (69.25, 41.304)]))
        self.assertLess(total, whole * 1.05)

    def test_dead_end_is_not_a_block(self):
        # Тупик даёт вырожденный обход «туда и обратно» с нулевой площадью.
        spur = [(3, 0, [(69.25, 41.30), (69.25, 41.302)], "")]
        self.assertEqual(build_roads.build_blocks(spur), [])

    def test_oversized_face_is_refused(self):
        # Грань больше полуквадратного километра — это не квартал, а дыра в
        # данных, и выдавать её за застройку нельзя.
        blocks = build_roads.build_blocks(
            build_roads.split_at_junctions(self.grid(cells=2, step=0.02)))
        self.assertEqual(blocks, [])

    def test_blocks_need_the_graph_first(self):
        # Без разрезки перекрёстки внутри линий не существуют: сетка из шести
        # улиц видится обходу одним контуром по внешним углам, и вместо
        # четырёх кварталов получается один — весь квадрат целиком.
        raw = self.grid(cells=2)
        self.assertEqual(len(build_roads.build_blocks(raw)), 1)
        self.assertEqual(len(build_roads.build_blocks(
            build_roads.split_at_junctions(raw))), 4,
            "грани считаются по узлам, а до разрезки их нет")


class NameTests(unittest.TestCase):
    """Имя улицы: подпись под курсором и надёжное схлопывание."""

    def road(self, code, flags, coords, name=""):
        return (code, flags, [(lon, lat) for lat, lon in coords], name)

    def line(self, lon, lat0, lat1, name, flags=0, code=3):
        return self.road(code, flags, [(lat0, lon), ((lat0 + lat1) / 2, lon),
                                       (lat1, lon)], name)

    def test_streets_with_different_names_are_not_merged(self):
        # Узел степени два, но улицы разные. Склеить их значило бы получить
        # «улицу» с двумя названиями, и подпись врала бы на половине пути.
        a = self.line(69.25, 41.300, 41.301, "Амира Темура")
        b = self.line(69.25, 41.301, 41.302, "Шота Руставели")
        self.assertEqual(len(build_roads.merge_ways([a, b])), 2)

    def test_same_name_merges(self):
        a = self.line(69.25, 41.300, 41.301, "Амира Темура")
        b = self.line(69.25, 41.301, 41.302, "Амира Темура")
        self.assertEqual(len(build_roads.merge_ways([a, b])), 1)

    def test_collapse_refuses_different_names(self):
        # Имя надёжнее геометрии: съезд идёт вдоль проспекта и навстречу, но
        # называется иначе — это разные дороги.
        one = build_roads.FLAG_ONEWAY
        avenue = self.road(3, one, [(41.300 + 0.0005 * i, 69.2500) for i in range(7)],
                           "Амира Темура")
        ramp = self.road(3, one, [(41.303 - 0.0005 * i, 69.2502) for i in range(7)],
                         "Съезд")
        self.assertEqual(len(build_roads.collapse_dual([avenue, ramp], 45)), 2)

    def test_name_reaches_the_tile_only_when_present(self):
        named = self.line(69.25, 41.300, 41.302, "Амира Темура")
        plain = self.line(69.251, 41.300, 41.302, "")
        with tempfile.TemporaryDirectory() as work:
            build_roads.write_tiles([named, plain], work)
            path = [n for n in os.listdir(work) if n.endswith("_s.json")][0]
            with open(os.path.join(work, path)) as handle:
                entries = json.load(handle)["roads"]
            lengths = sorted(len(entry) for entry in entries)
            self.assertEqual(lengths, [3, 4],
                             "имя четвёртым и только там, где оно есть")
            named_entry = [entry for entry in entries if len(entry) == 4][0]
            self.assertEqual(named_entry[3], "Амира Темура")


class AreaTests(unittest.TestCase):
    """Слои местности: вода, зелень, рельсы.

    Данные для них ПРИЕЗЖАЮТ НА VPS каждое воскресенье внутри того же .pbf,
    который качается ради дорог, — и до сих пор выбрасывались фильтром по
    highway. На тёмной схеме вода единственный не-серый цвет, и именно она
    отличает местность от чертежа.
    """

    def feature(self, props, coords, shape="Polygon"):
        # «Polygon» здесь — вымысел, удобный для теста. ЖИВОЙ osmium пишет
        # площадь как MultiPolygon всегда, даже когда кольцо одно. Разбор
        # искал «Polygon», не находил и молча выбрасывал КАЖДУЮ площадь —
        # а тесты этого не видели, потому что кормили его геометрией,
        # которой в природе нет. Оба вида поддержаны и оба проверены.
        if shape == "Polygon":
            body = [coords]
        elif shape == "MultiPolygon":
            body = [[coords]]
        else:
            body = coords
        return json.dumps({"type": "Feature", "properties": props,
                           "geometry": {"type": shape, "coordinates": body}})

    def write(self, lines):
        handle = tempfile.NamedTemporaryFile("w", suffix=".geojsonl",
                                             delete=False, encoding="utf-8")
        handle.write("\n".join(lines))
        handle.close()
        return handle.name

    def square(self, lat, lon, size_deg):
        return [(lon, lat), (lon + size_deg, lat), (lon + size_deg, lat + size_deg),
                (lon, lat + size_deg), (lon, lat)]

    def test_kinds_are_recognised(self):
        self.assertEqual(build_roads.area_kind({"natural": "water"}),
                         build_roads.AREA_WATER)
        self.assertEqual(build_roads.area_kind({"leisure": "park"}),
                         build_roads.AREA_GREEN)
        self.assertEqual(build_roads.area_kind({"railway": "rail"}),
                         build_roads.AREA_RAIL)
        self.assertIsNone(build_roads.area_kind({"highway": "primary"}),
                          "дороги идут своим путём, а не сюда")

    def test_polygon_is_closed_and_line_is_not(self):
        path = self.write([
            self.feature({"natural": "water"}, self.square(41.3, 69.25, 0.003)),
            self.feature({"railway": "rail"},
                         [(69.25, 41.3), (69.26, 41.31)], shape="LineString"),
        ])
        areas = build_roads.collect_areas(path, 0)
        os.unlink(path)
        kinds = {kind: flags for kind, flags, _ in areas}
        self.assertEqual(kinds[build_roads.AREA_WATER], build_roads.AREA_FLAG_CLOSED)
        self.assertEqual(kinds[build_roads.AREA_RAIL], 0)

    def test_tiny_areas_are_dropped(self):
        # Пруд в двадцать метров на охвате схемы неразличим, а весит столько
        # же, сколько озеро.
        path = self.write([self.feature({"natural": "water"},
                                        self.square(41.3, 69.25, 0.0002))])
        self.assertEqual(build_roads.collect_areas(path, 0), [])
        os.unlink(path)

    def test_areas_get_their_own_files(self):
        road = (3, 0, [(69.25, 41.300), (69.25, 41.302)], "")
        areas = [(build_roads.AREA_WATER, build_roads.AREA_FLAG_CLOSED,
                  self.square(41.300, 69.251, 0.002))]
        with tempfile.TemporaryDirectory() as work:
            build_roads.write_tiles([road], work, areas=areas)
            names = os.listdir(work)
            self.assertTrue(any(n.endswith("_w.json") for n in names),
                            "вода едет своим файлом и не качается без надобности")
            water = [n for n in names if n.endswith("_w.json")][0]
            with open(os.path.join(work, water)) as handle:
                tile = json.load(handle)
            self.assertEqual(tile["roads"][0][0], build_roads.AREA_WATER)
            self.assertEqual(tile["roads"][0][1], build_roads.AREA_FLAG_CLOSED)

    def test_missing_areas_file_is_not_an_error(self):
        # Слой местности необязателен: старый экстракт его не содержит, и
        # сборка обязана пройти без него.
        self.assertEqual(build_roads.collect_areas(None, 0), [])
        self.assertEqual(build_roads.collect_areas("/нет/такого", 0), [])


class PointTests(unittest.TestCase):
    """Светофоры и лежачие: единственный слой, который садится НА дороги."""

    @staticmethod
    def street(lon0, lat0, lon1, lat1, code=3):
        return (code, 0, [(lon0, lat0), (lon1, lat1)], "")

    @staticmethod
    def point(kind, lon, lat):
        return (kind, 0, [(lon, lat)])

    def test_tags_map_to_client_codes(self):
        self.assertEqual(build_roads.point_kind({"highway": "traffic_signals"}),
                         build_roads.POINT_TRAFFIC_LIGHT)
        self.assertEqual(build_roads.point_kind({"traffic_calming": "hump"}),
                         build_roads.POINT_SPEED_BUMP)
        self.assertEqual(build_roads.point_kind({"highway": "stop"}),
                         build_roads.POINT_STOP_LINE)

    def test_narrowing_of_a_carriageway_is_not_a_speed_bump(self):
        # chicane и choker — сужение проезжей части, а не точка, в которой
        # сбрасывают скорость. Пиктограмма лежачего на них соврала бы.
        self.assertIsNone(build_roads.point_kind({"traffic_calming": "chicane"}))
        self.assertIsNone(build_roads.point_kind({"highway": "residential"}))

    def test_point_lands_on_the_axis_not_where_it_stood(self):
        # Светофор в OSM стоит у края проезжей части. На схеме он обязан быть
        # на нарисованной линии, иначе висит рядом с дорогой в воздухе.
        road = self.street(69.20, 41.30, 69.21, 41.30)
        aside = self.point(build_roads.POINT_TRAFFIC_LIGHT, 69.205, 41.30008)
        snapped, dropped = build_roads.snap_points([aside], [road])

        self.assertEqual(dropped, 0)
        self.assertAlmostEqual(snapped[0][2][0][1], 41.30, places=6)

    def test_point_far_from_every_road_is_dropped(self):
        road = self.street(69.20, 41.30, 69.21, 41.30)
        far = self.point(build_roads.POINT_TRAFFIC_LIGHT, 69.205, 41.3020)
        snapped, dropped = build_roads.snap_points([far], [road])

        self.assertEqual(snapped, [])
        self.assertEqual(dropped, 1)

    def test_a_yard_driveway_does_not_steal_the_light(self):
        # Класс 7 из кандидатов исключён: иначе светофор перекрёстка садится на
        # парковочный проезд, оказавшийся на пару метров ближе.
        avenue = self.street(69.20, 41.30, 69.21, 41.30, code=3)
        driveway = self.street(69.2050, 41.30005, 69.2052, 41.30005, code=7)
        light = self.point(build_roads.POINT_TRAFFIC_LIGHT, 69.2051, 41.300055)
        snapped, _ = build_roads.snap_points([light], [avenue, driveway])

        self.assertAlmostEqual(snapped[0][2][0][1], 41.30, places=6)

    def test_four_lights_of_one_junction_become_one(self):
        # Так перекрёсток и размечен в OSM — по светофору на подъезд.
        step = 12.0 / build_roads.LAT_METERS
        junction = [self.point(build_roads.POINT_TRAFFIC_LIGHT, 69.20 + dx, 41.30 + dy)
                    for dx, dy in ((step, 0), (-step, 0), (0, step), (0, -step))]

        self.assertEqual(len(build_roads.cluster_points(junction)), 1)

    def test_two_junctions_stay_two(self):
        apart = 60.0 / build_roads.LAT_METERS
        pair = [self.point(build_roads.POINT_TRAFFIC_LIGHT, 69.20, 41.30),
                self.point(build_roads.POINT_TRAFFIC_LIGHT, 69.20, 41.30 + apart)]

        self.assertEqual(len(build_roads.cluster_points(pair)), 2)

    def test_a_bump_next_to_a_light_survives(self):
        # Сводятся только соседи ОДНОГО вида: лежачий перед светофором — это
        # два разных факта, и водителю нужны оба.
        step = 8.0 / build_roads.LAT_METERS
        mixed = [self.point(build_roads.POINT_TRAFFIC_LIGHT, 69.20, 41.30),
                 self.point(build_roads.POINT_SPEED_BUMP, 69.20, 41.30 + step)]

        self.assertEqual(len(build_roads.cluster_points(mixed)), 2)

    def test_a_cluster_stands_in_the_middle_of_the_junction(self):
        # Значок обязан стоять в центре перекрёстка, а не на одном подъезде.
        step = 12.0 / build_roads.LAT_METERS
        junction = [self.point(build_roads.POINT_TRAFFIC_LIGHT, 69.20 + dx, 41.30 + dy)
                    for dx, dy in ((step, 0), (-step, 0), (0, step), (0, -step))]
        centre = build_roads.cluster_points(junction)[0][2][0]

        self.assertAlmostEqual(centre[0], 69.20, places=7)
        self.assertAlmostEqual(centre[1], 41.30, places=7)

    def test_junction_node_needs_three_lines(self):
        # Тупик — не перекрёсток: светофору там не к чему привязываться.
        cross = [self.street(69.20, 41.30, 69.21, 41.30),
                 self.street(69.21, 41.30, 69.22, 41.30),
                 self.street(69.21, 41.30, 69.21, 41.31)]
        dead_end = [self.street(69.20, 41.30, 69.21, 41.30),
                    self.street(69.21, 41.30, 69.22, 41.30)]

        self.assertEqual(len(build_roads.junction_nodes(cross)), 1)
        self.assertEqual(build_roads.junction_nodes(dead_end), [])

    def test_four_approaches_meet_in_the_node_however_far_apart(self):
        # Так перекрёсток и размечен в OSM — по светофору на подъезд. На
        # проспекте они разнесены метров на сорок, и радиус между ними их не
        # соберёт; узел собирает.
        node = (69.21, 41.30)
        cross = [self.street(69.20, 41.30, 69.21, 41.30),
                 self.street(69.21, 41.30, 69.22, 41.30),
                 self.street(69.21, 41.30, 69.21, 41.31)]
        step = 22.0 / build_roads.LAT_METERS
        approaches = [self.point(build_roads.POINT_TRAFFIC_LIGHT,
                                 node[0] + dx, node[1] + dy)
                      for dx, dy in ((step, 0), (-step, 0), (0, step), (0, -step))]

        attached = build_roads.attach_to_junctions(approaches,
                                                   build_roads.junction_nodes(cross))
        self.assertEqual(len(attached), 1)
        self.assertAlmostEqual(attached[0][2][0][0], node[0], places=7)

    def test_two_junctions_are_not_merged_however_close(self):
        # Обратная половина того же правила.
        cross = [self.street(69.2000, 41.30, 69.2002, 41.30),
                 self.street(69.2002, 41.30, 69.2004, 41.30),
                 self.street(69.2002, 41.30, 69.2002, 41.3010),
                 self.street(69.2004, 41.30, 69.2006, 41.30),
                 self.street(69.2004, 41.30, 69.2004, 41.3010)]
        lights = [self.point(build_roads.POINT_TRAFFIC_LIGHT, 69.20021, 41.30),
                  self.point(build_roads.POINT_TRAFFIC_LIGHT, 69.20039, 41.30)]

        attached = build_roads.attach_to_junctions(lights,
                                                   build_roads.junction_nodes(cross))
        self.assertEqual(len(attached), 2)

    def test_a_bump_is_never_pulled_onto_a_crossing(self):
        # Лежачий лежит посреди квартала. Притянуть его к перекрёстку значило
        # бы соврать ровно о том, ради чего он нарисован.
        cross = [self.street(69.20, 41.30, 69.21, 41.30),
                 self.street(69.21, 41.30, 69.22, 41.30),
                 self.street(69.21, 41.30, 69.21, 41.31)]
        aside = 69.21 - 30.0 / build_roads.LAT_METERS
        bump = self.point(build_roads.POINT_SPEED_BUMP, aside, 41.30)

        attached = build_roads.attach_to_junctions([bump],
                                                   build_roads.junction_nodes(cross))
        self.assertAlmostEqual(attached[0][2][0][0], aside, places=7)

    def test_a_crossing_far_from_any_junction_keeps_its_own_icon(self):
        # Пешеходный переход посреди квартала — отдельный светофор, а не
        # подъезд к ближайшему перекрёстку.
        cross = [self.street(69.20, 41.30, 69.21, 41.30),
                 self.street(69.21, 41.30, 69.22, 41.30),
                 self.street(69.21, 41.30, 69.21, 41.31)]
        far = 69.21 - 90.0 / build_roads.LAT_METERS
        light = self.point(build_roads.POINT_TRAFFIC_LIGHT, far, 41.30)

        attached = build_roads.attach_to_junctions([light],
                                                   build_roads.junction_nodes(cross))
        self.assertAlmostEqual(attached[0][2][0][0], far, places=7)

    def test_clustering_does_not_depend_on_reading_order(self):
        # Иначе sha256 тайла меняется от перестановки строк в экстракте, и
        # телефоны перекачивают файл, в котором не изменилось ничего.
        step = 10.0 / build_roads.LAT_METERS
        crowd = [self.point(build_roads.POINT_TRAFFIC_LIGHT, 69.20, 41.30),
                 self.point(build_roads.POINT_TRAFFIC_LIGHT, 69.20 + step, 41.30),
                 self.point(build_roads.POINT_TRAFFIC_LIGHT, 69.20, 41.30 + step)]

        self.assertEqual(build_roads.cluster_points(crowd),
                         build_roads.cluster_points(list(reversed(crowd))))

    def test_point_rides_its_own_set_and_carries_one_coordinate(self):
        road = self.street(69.20, 41.30, 69.21, 41.30)
        light = self.point(build_roads.POINT_TRAFFIC_LIGHT, 69.205, 41.30)
        with tempfile.TemporaryDirectory() as target:
            _, index_v2 = build_roads.write_tiles([road], target, points=[light])
            key = next(k for k in index_v2 if k.endswith("_" + build_roads.SET_POINTS))
            with open(os.path.join(target, f"road2_{key}.json"), encoding="utf-8") as handle:
                tile = json.load(handle)

        entry = tile["roads"][0]
        self.assertEqual(entry[0], build_roads.POINT_TRAFFIC_LIGHT)
        self.assertEqual(len(entry[2]), 2)

    def test_points_never_reach_the_old_format(self):
        # v1 — один файл на всё. Установленная сборка, не знающая о точках,
        # прочитала бы их как дороги с одной вершиной.
        road = self.street(69.20, 41.30, 69.21, 41.30)
        light = self.point(build_roads.POINT_TRAFFIC_LIGHT, 69.205, 41.30)
        with tempfile.TemporaryDirectory() as target:
            index_v1, _ = build_roads.write_tiles([road], target, points=[light])
            key = next(iter(index_v1))
            with open(os.path.join(target, f"tile_{key}.json"), encoding="utf-8") as handle:
                tile = json.load(handle)

        self.assertTrue(all(len(entry[2]) >= 4 for entry in tile["roads"]))

    def test_missing_points_file_is_not_an_error(self):
        self.assertEqual(build_roads.collect_points(None), [])
        self.assertEqual(build_roads.collect_points("/нет/такого"), [])


class LaneTests(unittest.TestCase):
    """Полосы: старшие биты того же поля flags.

    Здесь сторожатся две разные вещи. Первая — контракт с УЖЕ УСТАНОВЛЕННЫМИ
    сборками: запись тайла обязана остаться длиной 3 или 4, потому что
    RoadTiles.swift на пятом элементе возвращает nil на весь квадрат, и
    телефон теряет не дорогу, а регион. Вторая — что новое поле не разорвало
    склейку: улица, у которой в OSM на одном участке проставлен lanes, а на
    соседнем нет, обязана остаться одной улицей.
    """

    def road(self, code, flags, coords, name=""):
        return (code, flags, [(lon, lat) for lat, lon in coords], name)

    def line_north(self, code, flags, lon, lat0, lat1, steps=4, name=""):
        step = (lat1 - lat0) / steps
        return self.road(code, flags,
                         [(lat0 + step * i, lon) for i in range(steps + 1)], name)

    # --- Упаковка

    def test_lanes_survive_the_round_trip(self):
        for lanes in range(build_roads.MAX_LANES + 1):
            self.assertEqual(build_roads.lanes_of(build_roads.with_lanes(0, lanes)),
                             lanes)

    def test_lanes_do_not_disturb_the_character_bits(self):
        flags = (build_roads.FLAG_ONEWAY | build_roads.FLAG_BRIDGE
                 | build_roads.FLAG_TUNNEL | build_roads.FLAG_RING)
        packed = build_roads.with_lanes(flags, 6)
        self.assertEqual(build_roads.topo(packed), flags,
                         "полосы не имеют права шевелить характер линии")
        self.assertEqual(build_roads.lanes_of(packed), 6)

    def test_lanes_are_clamped_into_their_four_bits(self):
        # 16 полос в четыре бита не влезают и молча стали бы нулём, то есть
        # «не задано», — а ноль рисуется дефолтом класса, и дорога вышла бы уже.
        self.assertEqual(build_roads.lanes_of(build_roads.with_lanes(0, 99)),
                         build_roads.MAX_LANES)
        self.assertEqual(build_roads.lanes_of(build_roads.with_lanes(0, -3)), 0)

    def test_old_client_masks_still_read_the_same_bits(self):
        # Ровно то, что делает RoadTiles.swift:223. Установленная сборка не
        # знает о полосах и обязана прочитать характер линии как раньше.
        flags = build_roads.with_lanes(build_roads.FLAG_ONEWAY, 15)
        self.assertTrue(flags & 1)
        self.assertFalse(flags & 2)
        self.assertFalse(flags & 4)
        self.assertFalse(flags & 8)

    # --- Откуда берутся полосы

    def test_lanes_come_from_the_tag(self):
        self.assertEqual(build_roads.road_lanes({"lanes": "4"}, 3, False), 4)
        self.assertEqual(build_roads.road_lanes({"lanes": 2}, 6, True), 2)

    def test_lanes_fall_back_to_the_class(self):
        # OSM молчит у 91 % дорог центра — это основной путь, а не запасной.
        self.assertEqual(build_roads.road_lanes({}, 3, False), 6)
        self.assertEqual(build_roads.road_lanes({}, 3, True), 3)
        self.assertEqual(build_roads.road_lanes({}, 6, False), 2)
        self.assertEqual(build_roads.road_lanes({}, 7, False), 1)

    def test_nonsense_tag_is_ignored_rather_than_fatal(self):
        for value in ("абра", "", "0", "99", "-2", None):
            lanes = build_roads.road_lanes({"lanes": value}, 4, False)
            self.assertEqual(lanes, 4, f"на теге {value!r} ждём дефолт класса")

    def test_list_tag_takes_the_first_number(self):
        # «2;3» на участке с карманом. Падать из-за этого нельзя: дорога
        # важнее полполосы.
        self.assertEqual(build_roads.road_lanes({"lanes": "2;3"}, 4, False), 2)

    def test_flags_carry_lanes_only_when_the_class_is_known(self):
        props = {"lanes": "4"}
        self.assertEqual(build_roads.lanes_of(build_roads.flags_of(props)), 0)
        self.assertEqual(build_roads.lanes_of(build_roads.flags_of(props, None, 3)), 4)

    # --- Ширина

    # --- «Полосы знаем» против «предположили по классу»

    def test_tag_marks_the_road_as_measured(self):
        # Без этого бита по тайлу нельзя отличить измеренное от подставленного:
        # дефолт класса выглядит ровно так же, как настоящее число.
        tagged = build_roads.flags_of({"lanes": "4"}, None, 3)
        guessed = build_roads.flags_of({}, None, 3)
        self.assertTrue(tagged & build_roads.FLAG_LANES_TAGGED)
        self.assertFalse(guessed & build_roads.FLAG_LANES_TAGGED)
        self.assertEqual(build_roads.lanes_of(guessed), 6, "полосы всё равно есть")

    def test_nonsense_tag_does_not_count_as_measured(self):
        # «99» не делает дорогу измеренной, он делает её ошибочно размеченной.
        # Панель обязана предложить такую наравне с молчащей.
        self.assertFalse(build_roads.flags_of({"lanes": "99"}, None, 3)
                         & build_roads.FLAG_LANES_TAGGED)
        self.assertFalse(build_roads.flags_of({"lanes": "чушь"}, None, 3)
                         & build_roads.FLAG_LANES_TAGGED)

    def test_measured_bit_does_not_disturb_anything_else(self):
        flags = build_roads.flags_of({"lanes": "4", "oneway": "yes",
                                      "bridge": "yes"}, None, 3)
        self.assertTrue(flags & build_roads.FLAG_ONEWAY)
        self.assertTrue(flags & build_roads.FLAG_BRIDGE)
        self.assertEqual(build_roads.lanes_of(flags), 4)

    def test_merge_ignores_the_measured_bit(self):
        # Улица, у которой тег проставлен кусками, — по-прежнему одна улица.
        a = self.road(3, build_roads.flags_of({"lanes": "4"}, None, 3),
                      [(41.300, 69.25), (41.301, 69.25)])
        b = self.road(3, build_roads.flags_of({}, None, 3),
                      [(41.301, 69.25), (41.302, 69.25)])
        self.assertEqual(len(build_roads.merge_ways([a, b])), 1)

    def test_width_follows_class_and_lanes(self):
        self.assertAlmostEqual(build_roads.road_width_meters(3, 6), 22.5)
        self.assertAlmostEqual(build_roads.road_width_meters(6, 2), 7.0)
        self.assertAlmostEqual(build_roads.road_width_meters(7, 1), 4.5)

    def test_unset_lanes_still_give_a_width(self):
        # Ноль означает «не задано», а не «дороги нет»: рисовать её всё равно
        # надо, и ширина берётся дефолтом класса.
        self.assertAlmostEqual(build_roads.road_width_meters(4, 0),
                               build_roads.road_width_meters(4, 4))

    def test_width_can_never_reach_the_gate(self):
        # Ворота стоят на 60 м. Четыре бита физически не дают их достичь —
        # то есть опечатка в теге не может уехать на телефоны в принципе.
        widest = max(build_roads.road_width_meters(code, ceiling)
                     for code, ceiling in build_roads.MAX_LANES_BY_CLASS.items())
        self.assertLess(widest, build_roads.MAX_WIDTH_METERS)

    def test_class_ceiling_survives_a_typo(self):
        # lanes=15 у дворового проезда — опечатка, и без потолка она заливала
        # бы квартал асфальтом в 67 м.
        self.assertEqual(build_roads.road_lanes({"lanes": "15"}, 7, False), 2)
        self.assertEqual(build_roads.road_lanes({"lanes": "15"}, 6, False), 4)
        self.assertEqual(build_roads.road_lanes({"lanes": "15"}, 1, False), 15)

    def test_plausible_tag_above_the_ceiling_is_trimmed_not_dropped(self):
        # Десять полос у secondary — не мусор, а скорее ошибка класса в OSM.
        # Подрезаем до потолка класса; это по-прежнему широкая дорога.
        self.assertEqual(build_roads.road_lanes({"lanes": "10"}, 4, False), 8)

    # --- Склейка и сведение

    def test_street_still_merges_when_only_lanes_differ(self):
        # Регрессия, ради которой в склейке стоит маска. В OSM тег lanes
        # проставлен кусками; сравнение всего поля flags разорвало бы улицу
        # ровно там, где кто-то был аккуратен.
        a = self.line_north(3, build_roads.with_lanes(0, 4), 69.25, 41.300, 41.301)
        b = self.line_north(3, build_roads.with_lanes(0, 2), 69.25, 41.301, 41.302)
        merged = build_roads.merge_ways([a, b])
        self.assertEqual(len(merged), 1, "разное число полос — всё ещё одна улица")

    def test_merged_street_keeps_the_widest_count(self):
        # Ширина рисуется одна на всю линию. Занизить её значит провести
        # асфальт уже перекрёстка, к которому улица расширялась.
        a = self.line_north(3, build_roads.with_lanes(0, 4), 69.25, 41.300, 41.301)
        b = self.line_north(3, build_roads.with_lanes(0, 6), 69.25, 41.301, 41.302)
        merged = build_roads.merge_ways([a, b])
        self.assertEqual(build_roads.lanes_of(merged[0][1]), 6)

    def test_character_bits_still_keep_streets_apart(self):
        # Маска не должна стать дырой: мост и земля остаются разными линиями.
        a = self.line_north(3, build_roads.with_lanes(0, 4), 69.25, 41.300, 41.301)
        b = self.line_north(3, build_roads.with_lanes(build_roads.FLAG_BRIDGE, 4),
                            69.25, 41.301, 41.302)
        self.assertEqual(len(build_roads.merge_ways([a, b])), 2)

    def test_collapsed_axis_sums_the_carriageways(self):
        # Костяк рисуется той же толщиной в метрах, что и детальная сеть.
        # Взять полосы одной половины значило бы нарисовать проспект вдвое
        # уже, чем он есть, — на том самом охвате, где он и читается проспектом.
        forward = self.line_north(3, build_roads.with_lanes(build_roads.FLAG_ONEWAY, 3),
                                  69.2500, 41.300, 41.303, steps=6)
        back = self.road(3, build_roads.with_lanes(build_roads.FLAG_ONEWAY, 3),
                         [(41.303 - 0.0005 * i, 69.2502) for i in range(7)])
        collapsed = build_roads.collapse_dual([forward, back], 45)
        self.assertEqual(len(collapsed), 1)
        self.assertEqual(build_roads.lanes_of(collapsed[0][1]), 6)

    def test_carriageways_with_different_lanes_still_pair(self):
        # Справа карман под правый поворот — обычное дело, парой они быть не
        # перестают.
        forward = self.line_north(3, build_roads.with_lanes(build_roads.FLAG_ONEWAY, 4),
                                  69.2500, 41.300, 41.303, steps=6)
        back = self.road(3, build_roads.with_lanes(build_roads.FLAG_ONEWAY, 3),
                         [(41.303 - 0.0005 * i, 69.2502) for i in range(7)])
        self.assertEqual(len(build_roads.collapse_dual([forward, back], 45)), 1)

    # --- Контракт формата

    def test_record_never_grows_a_fifth_element(self):
        # Тот самый запрет. Пятый элемент не расширяет формат, а роняет разбор
        # ВСЕГО тайла у установленных сборок (RoadTiles.swift:193).
        with tempfile.TemporaryDirectory() as work:
            roads = [self.road(3, build_roads.with_lanes(build_roads.FLAG_ONEWAY, 6),
                               [(41.300, 69.25), (41.302, 69.25)], "Навои")]
            build_roads.write_tiles(roads, work, 0.05, [], [], [], roads)
            for name in os.listdir(work):
                if not name.startswith(("tile_", "road2_")):
                    continue
                with open(os.path.join(work, name), encoding="utf-8") as handle:
                    payload = json.load(handle)
                for entry in payload["roads"]:
                    self.assertIn(len(entry), (3, 4),
                                  f"{name}: запись длиной {len(entry)} убьёт тайл целиком")

    def test_lanes_reach_the_tile(self):
        with tempfile.TemporaryDirectory() as work:
            roads = [self.road(3, build_roads.with_lanes(0, 6),
                               [(41.300, 69.25), (41.302, 69.25)])]
            build_roads.write_tiles(roads, work, 0.05, [], [], [], [])
            with open(os.path.join(work, "tile_262_498.json"), encoding="utf-8") as handle:
                tile = json.load(handle)
            self.assertEqual(build_roads.lanes_of(tile["roads"][0][1]), 6)


class MarkingTests(unittest.TestCase):
    """Разметка: зебры и стоп-линии.

    Разметка — не значок, а ПОПЕРЕЧНАЯ ЧЕРТА, и держится она на двух числах,
    которых у точки раньше не было: азимут дороги под ней и ширина проезжей
    части. Без первого черта ляжет вдоль дороги вместо поперёк, без второго —
    не дотянется до кромки. Оба числа известны ровно в момент посадки на ось и
    больше нигде: дальше по конвейеру дороги уже нет.

    Отдельно сторожится то, что переходы НЕ сводятся в один объект. Светофоры
    перекрёстка сводить надо — их четыре по подъездам, и четыре значка в одном
    пятне это каша. Переходов тоже четыре, но каждый лежит на своём подъезде и
    чертится поперёк своей проезжей части; сведи их — вместо четырёх зебр
    получится одна посреди перекрёстка.
    """

    def road(self, code, flags, coords, name=""):
        return (code, flags, [(lon, lat) for lat, lon in coords], name)

    # --- Упаковка

    def test_azimuth_survives_the_round_trip(self):
        for degrees in range(0, 360, build_roads.PFLAG_AZIMUTH_STEP):
            flags = build_roads.point_flags(degrees, 0)
            self.assertEqual(build_roads.point_azimuth(flags), degrees)

    def test_azimuth_is_rounded_to_its_step(self):
        # Полтора градуса поперечная черта не показывает.
        self.assertEqual(build_roads.point_azimuth(build_roads.point_flags(91, 0)), 90)
        self.assertEqual(build_roads.point_azimuth(build_roads.point_flags(359, 0)), 0)

    def test_width_survives_the_round_trip(self):
        for meters in (0, 7, 22, 45, 63):
            flags = build_roads.point_flags(0, meters)
            self.assertEqual(build_roads.point_width(flags), meters)

    def test_azimuth_and_width_do_not_collide(self):
        flags = build_roads.point_flags(273, 22)
        self.assertEqual(build_roads.point_azimuth(flags), 273)
        self.assertEqual(build_roads.point_width(flags), 22)

    def test_absurd_width_is_clamped_not_wrapped(self):
        # Шесть бит переполняются молча, и ширина 64 стала бы нулём — то есть
        # черта не нарисовалась бы вовсе там, где дорога шире всего.
        self.assertEqual(build_roads.point_width(build_roads.point_flags(0, 999)),
                         build_roads.PFLAG_WIDTH_MASK)

    # --- Азимут берётся у сегмента, а не у линии

    def test_azimuth_comes_from_the_nearest_segment(self):
        # Улица после склейки бывает длиной в километр с поворотом. Общее
        # направление её концов к месту, где стоит зебра, отношения не имеет.
        corner = self.road(3, 0, [(41.300, 69.250), (41.310, 69.250),
                                  (41.310, 69.270)])
        # Точка у ВЕРХНЕГО, широтного плеча: там дорога идёт на восток.
        crossing = (build_roads.POINT_CROSSING, 0, [(69.260, 41.310)])
        snapped, dropped = build_roads.snap_points([crossing], [corner])
        self.assertEqual(dropped, 0)
        azimuth = build_roads.point_azimuth(snapped[0][1])
        self.assertAlmostEqual(azimuth, 90, delta=build_roads.PFLAG_AZIMUTH_STEP,
                               msg="азимут взят у линии целиком, а не у сегмента")

    def test_width_comes_from_the_road_underneath(self):
        avenue = self.road(3, build_roads.with_lanes(0, 6),
                           [(41.300, 69.250), (41.310, 69.250)])
        crossing = (build_roads.POINT_CROSSING, 0, [(69.2501, 41.305)])
        snapped, _ = build_roads.snap_points([crossing], [avenue])
        self.assertEqual(build_roads.point_width(snapped[0][1]),
                         round(build_roads.road_width_meters(3, 6)))

    def test_stop_line_gets_the_same_two_numbers(self):
        # Стоп-линия была точкой без азимута и ширины, то есть нарисовать её
        # было нечем.
        street = self.road(4, build_roads.with_lanes(0, 4),
                           [(41.300, 69.250), (41.310, 69.250)])
        stop = (build_roads.POINT_STOP_LINE, 0, [(69.2501, 41.305)])
        snapped, _ = build_roads.snap_points([stop], [street])
        self.assertGreater(build_roads.point_width(snapped[0][1]), 0)
        self.assertAlmostEqual(build_roads.point_azimuth(snapped[0][1]), 0,
                               delta=build_roads.PFLAG_AZIMUTH_STEP)

    # --- Сведение

    def test_crossings_of_one_junction_stay_four(self):
        # Четыре подъезда перекрёстка — четыре зебры, каждая на своей проезжей.
        near = [(69.2500, 41.3001), (69.2500, 41.2999),
                (69.2501, 41.3000), (69.2499, 41.3000)]
        points = [(build_roads.POINT_CROSSING, 0, [p]) for p in near]
        self.assertEqual(len(build_roads.cluster_points(points)), 4)

    def test_traffic_lights_of_one_junction_still_become_one(self):
        # Правило для переходов не должно отменить правило для светофоров.
        near = [(69.2500, 41.3001), (69.2500, 41.2999),
                (69.2501, 41.3000), (69.2499, 41.3000)]
        points = [(build_roads.POINT_TRAFFIC_LIGHT, 0, [p]) for p in near]
        self.assertEqual(len(build_roads.cluster_points(points)), 1)

    # --- Стрелки полос

    def test_turn_lanes_are_parsed_in_order(self):
        self.assertEqual(build_roads.parse_turn_lanes("left|through|through;right"),
                         [build_roads.TURN_LEFT, build_roads.TURN_THROUGH,
                          build_roads.TURN_THROUGH_RIGHT])

    def test_turn_order_inside_a_lane_does_not_matter(self):
        self.assertEqual(build_roads.turn_code("left;through"),
                         build_roads.turn_code("through;left"))

    def test_nonsense_turn_does_not_lose_the_road(self):
        self.assertEqual(build_roads.parse_turn_lanes("чушь|left"),
                         [build_roads.TURN_NONE, build_roads.TURN_LEFT])

    def test_turns_do_not_collide_with_azimuth_and_width(self):
        flags = build_roads.pack_turns(build_roads.point_flags(273, 22),
                                       [build_roads.TURN_LEFT, build_roads.TURN_THROUGH])
        self.assertEqual(build_roads.point_azimuth(flags), 273)
        self.assertEqual(build_roads.point_width(flags), 22)
        self.assertEqual(build_roads.unpack_turns(flags, 2),
                         [build_roads.TURN_LEFT, build_roads.TURN_THROUGH])

    def test_snap_keeps_the_turns_it_did_not_compute(self):
        street = self.road(4, build_roads.with_lanes(0, 4),
                           [(41.300, 69.250), (41.310, 69.250)])
        arrows = (build_roads.POINT_LANE_ARROWS,
                  build_roads.pack_turns(0, [build_roads.TURN_LEFT,
                                             build_roads.TURN_THROUGH]),
                  [(69.2501, 41.305)])
        snapped, _ = build_roads.snap_points([arrows], [street])
        self.assertEqual(build_roads.unpack_turns(snapped[0][1], 2),
                         [build_roads.TURN_LEFT, build_roads.TURN_THROUGH])
        self.assertGreater(build_roads.point_width(snapped[0][1]), 0)

    def test_arrows_stand_before_the_junction(self):
        way = [(69.250, 41.300), (69.250, 41.310)]
        spot = build_roads._step_back(way, build_roads.ARROW_SETBACK_METERS)
        self.assertIsNotNone(spot)
        back = build_roads.meters_between(spot, way[-1])
        self.assertAlmostEqual(back, build_roads.ARROW_SETBACK_METERS, delta=0.5)

    def test_short_way_gets_no_arrows(self):
        self.assertIsNone(build_roads._step_back(
            [(69.250, 41.3000), (69.250, 41.30005)], 12.0))

    # --- Контракт с клиентом

    def test_crossing_is_read_from_the_tag(self):
        self.assertEqual(build_roads.point_kind({"highway": "crossing"}),
                         build_roads.POINT_CROSSING)

    def test_marking_reaches_the_tile_with_its_numbers(self):
        with tempfile.TemporaryDirectory() as work:
            roads = [self.road(3, build_roads.with_lanes(0, 6),
                               [(41.300, 69.25), (41.310, 69.25)])]
            crossing = (build_roads.POINT_CROSSING,
                        build_roads.point_flags(0, 22), [(69.25, 41.305)])
            build_roads.write_tiles(roads, work, 0.05, [], [crossing], [], roads)
            name = [n for n in os.listdir(work) if n.endswith("_p.json")][0]
            with open(os.path.join(work, name), encoding="utf-8") as handle:
                tile = json.load(handle)
            entry = tile["roads"][0]
            self.assertEqual(entry[0], build_roads.POINT_CROSSING)
            self.assertEqual(build_roads.point_azimuth(entry[1]), 0)
            self.assertEqual(build_roads.point_width(entry[1]), 22)


class DrawnRoadTests(unittest.TestCase):
    """Дороги, нарисованные руками в конструкторе.

    Главное здесь — они добавляются в сеть ДО генерализации. Своя дорога
    обязана пройти ту же разрезку на узлах и склейку, что и всё остальное:
    иначе она ляжет ПОВЕРХ сети, а не внутрь неё, узлов на стыках не появится,
    маршрут по ней не пройдёт, а на схеме она будет тупиком рядом с настоящей
    улицей.
    """

    def edit(self, points, **props):
        return {"kind": "geometry",
                "geom": [[lon, lat] for lat, lon in points],
                "props": props}

    def test_drawn_road_becomes_a_road(self):
        built = build_roads.drawn([self.edit([(41.300, 69.250), (41.302, 69.250)],
                                             cls=3)])
        self.assertEqual(len(built), 1)
        code, flags, points, _ = built[0]
        self.assertEqual(code, 3)
        self.assertEqual(len(points), 2)
        self.assertTrue(flags & build_roads.FLAG_HAND_DRAWN)

    def test_hand_drawn_bit_is_invisible_to_the_phone(self):
        # Телефон читает характер линии масками; старший бит он не видит и
        # видеть не должен — ему всё равно, откуда взялась дорога.
        built = build_roads.drawn([self.edit([(41.300, 69.250), (41.302, 69.250)],
                                             cls=3, oneway=True)])
        flags = built[0][1]
        self.assertTrue(flags & build_roads.FLAG_ONEWAY)
        self.assertEqual(build_roads.topo(flags), build_roads.FLAG_ONEWAY)

    def test_unknown_class_falls_back_to_a_living_street(self):
        built = build_roads.drawn([self.edit([(41.300, 69.250), (41.302, 69.250)],
                                             cls=99)])
        self.assertEqual(built[0][0], 6)

    def test_lanes_by_hand_mark_the_road_as_measured(self):
        built = build_roads.drawn([self.edit([(41.300, 69.250), (41.302, 69.250)],
                                             cls=3, lanes=4)])
        flags = built[0][1]
        self.assertEqual(build_roads.lanes_of(flags), 4)
        self.assertTrue(flags & build_roads.FLAG_LANES_TAGGED,
                        "нарисовал и указал полосы — это измерено, а не догадка")

    def test_lanes_without_a_hand_come_from_the_class(self):
        built = build_roads.drawn([self.edit([(41.300, 69.250), (41.302, 69.250)],
                                             cls=3)])
        flags = built[0][1]
        self.assertEqual(build_roads.lanes_of(flags), 6)
        self.assertFalse(flags & build_roads.FLAG_LANES_TAGGED)

    def test_other_kinds_are_not_roads(self):
        self.assertEqual(build_roads.drawn([{"kind": "lanes", "geom": [69.25, 41.3]}]), [])

    def test_broken_geometry_is_skipped_not_fatal(self):
        for geom in ([], [[69.25, 41.3]], [["чушь", 1], [2, 3]], [69.25, 41.30]):
            self.assertEqual(
                build_roads.drawn([{"kind": "geometry", "geom": geom, "props": {}}]), [])

    def test_drawn_road_joins_the_network_at_its_node(self):
        # Ради этого нарисованное и добавляется ДО генерализации: конец своей
        # дороги, упёршийся в проспект, обязан разрезать его на узле.
        #
        # Само по себе это не работает: разрезка идёт по общим ВЕРШИНАМ, а
        # конец приходит в середину отрезка, где вершины нет. Врезает её graft.
        avenue = (3, 0, [(69.250, 41.300), (69.250, 41.302)], "")
        mine = build_roads.drawn(
            [self.edit([(41.301, 69.250), (41.301, 69.252)], cls=6)])[0]
        grafted = build_roads.graft([avenue], [mine])
        self.assertEqual(len(grafted[0][2]), 3, "вершина в чужую линию не врезана")
        split = build_roads.split_at_junctions(grafted + [mine])
        self.assertEqual(len(split), 3, "проспект обязан разрезаться на узле")

    def test_graft_does_not_move_the_road_it_touches(self):
        # Врезка меняет топологию, а не геометрию: точка и так лежит на отрезке.
        avenue = (3, 0, [(69.250, 41.300), (69.250, 41.302)], "")
        mine = build_roads.drawn(
            [self.edit([(41.301, 69.250), (41.301, 69.252)], cls=6)])[0]
        grafted = build_roads.graft([avenue], [mine])[0]
        self.assertEqual(grafted[2][0], avenue[2][0])
        self.assertEqual(grafted[2][-1], avenue[2][-1])
        self.assertAlmostEqual(grafted[2][1][0], 69.250, places=6)

    def test_graft_does_not_double_an_existing_vertex(self):
        # Конец пришёл ровно в вершину — врезать нечего.
        avenue = (3, 0, [(69.250, 41.300), (69.250, 41.301), (69.250, 41.302)], "")
        mine = build_roads.drawn(
            [self.edit([(41.301, 69.250), (41.301, 69.252)], cls=6)])[0]
        grafted = build_roads.graft([avenue], [mine])[0]
        self.assertEqual(len(grafted[2]), 3)

    def test_graft_leaves_far_away_roads_alone(self):
        far = (3, 0, [(69.300, 41.300), (69.300, 41.302)], "")
        mine = build_roads.drawn(
            [self.edit([(41.301, 69.250), (41.301, 69.252)], cls=6)])[0]
        self.assertIs(build_roads.graft([far], [mine])[0], far)


class IdentityTests(unittest.TestCase):
    """Опора правок на id из OSM.

    Правка привязана к дороге геометрией: класс, имя, азимут, отпечаток. Так
    сделано потому, что id «не переживает» пересборку, — и это верно лишь
    отчасти. Id способа в OSM меняется, когда способ разрезали или удалили, а
    не когда подвинули точку: в большинстве случаев он находит ту же дорогу
    мгновенно и точно, там где геометрический поиск каждую неделю кладёт в
    очередь «посмотрите» то, что не двигалось.

    Проверено на боевом сервере: osmium 1.14 с -u type_id кладёт
    идентификатор в КОРЕНЬ объекта («"id":"w8151512"»), а не в properties.
    """

    def write(self, rows):
        handle = tempfile.NamedTemporaryFile("w", suffix=".geojsonl",
                                             delete=False, encoding="utf-8")
        for row in rows:
            json.dump(row, handle, ensure_ascii=False)
            handle.write("\n")
        handle.close()
        self.addCleanup(os.unlink, handle.name)
        return handle.name

    def road(self, osm_id=None, lat=41.30, lon=69.25):
        row = {"type": "Feature",
               "properties": {"highway": "primary", "name": "Навои"},
               "geometry": {"type": "LineString",
                            "coordinates": [[lon, lat], [lon, lat + 0.002]]}}
        if osm_id:
            row["id"] = osm_id
        return row

    def test_id_is_taken_from_the_root(self):
        result = build_roads.collect(self.write([self.road("w123")]))
        identities = result[8]
        self.assertEqual(len(identities), 1)
        self.assertEqual(identities[0][0], "w123")

    def test_extract_without_ids_still_builds(self):
        # Экстракт без -u type_id обязан собираться как прежде: привязка
        # останется геометрической, но сборка не должна падать.
        result = build_roads.collect(self.write([self.road()]))
        self.assertEqual(result[8], [])
        self.assertEqual(len(result[0]), 1)

    def test_identity_sits_in_the_middle_not_at_the_end(self):
        # У линии из двух точек «вершина посередине» — это её конец, а концы
        # у дорог на перекрёстке общие: опора указывала бы сразу на несколько.
        identities = build_roads.collect(self.write([self.road("w123")]))[8]
        _, _, lat, _, _ = identities[0]
        self.assertAlmostEqual(lat, 41.301, places=4)

    def test_identity_carries_place_and_bearing(self):
        identities = build_roads.collect(self.write([self.road("w123")]))[8]
        osm_id, lon, lat, bearing, code = identities[0]
        self.assertAlmostEqual(lat, 41.301, places=4)
        self.assertAlmostEqual(lon, 69.25, places=3)
        # Линия идёт на север.
        self.assertAlmostEqual(bearing, 0.0, places=1)
        self.assertEqual(code, build_roads.CLASS_CODES["primary"])

    def test_identities_are_written_beside_tiles_but_not_into_the_index(self):
        work = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, work, True)
        cells = build_roads.write_identities(
            [("w1", 69.25, 41.30, 12.0, 3), ("w2", 66.95, 39.65, 90.0, 4)], work)
        self.assertEqual(cells, 2)
        names = sorted(os.listdir(work))
        self.assertTrue(all(n.startswith("ids_") for n in names), names)
        # Телефон просит только известные наборы и чистит по «нет в индексе»:
        # файл без ключа в индексе он не запросит никогда.
        self.assertFalse(any(n.startswith("road2_") for n in names))

    def test_identity_file_is_readable_and_scaled_like_tiles(self):
        work = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, work, True)
        build_roads.write_identities([("w1", 69.25, 41.30, 12.0, 3)], work)
        name = os.listdir(work)[0]
        with open(os.path.join(work, name), encoding="utf-8") as handle:
            payload = json.load(handle)
        osm_id, ilat, ilon, bearing, code = payload["roads"][0]
        self.assertEqual(osm_id, "w1")
        self.assertEqual(ilat, round(41.30 * build_roads.SCALE))
        self.assertEqual(ilon, round(69.25 * build_roads.SCALE))

    def test_identity_cell_matches_the_address_grid(self):
        # Та же сетка, что у адресов: два способа делить страну на клетки —
        # это два способа промахнуться мимо файла.
        work = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, work, True)
        build_roads.write_identities([("w1", 69.28, 41.31, 0.0, 3)], work)
        self.assertEqual(os.listdir(work),
                         ["ids_" + build_roads.address_key(41.31, 69.28) + ".json"])


class AddressTests(unittest.TestCase):
    """Адреса и поиск без сети.

    Поиск в приложении и так работает — через Apple и только по сети. В
    роуминге, в тоннеле и на краю покрытия «Куда» перестаёт существовать;
    ради этого случая и заводится свой индекс. Потолок назван честно и
    замерен: в кадре центра Ташкента 18 755 объектов с адресом при 54 094
    домах, то есть треть.

    Раскладка здесь НЕ тайловая, и это главное правило слоя: адрес ищут там,
    куда ещё не приехали, а окрестность отвечает только про то, где стоишь.
    """

    def write(self, rows):
        handle = tempfile.NamedTemporaryFile("w", suffix=".geojsonl",
                                             delete=False, encoding="utf-8")
        for tags, geometry in rows:
            json.dump({"type": "Feature", "properties": tags,
                       "geometry": geometry}, handle, ensure_ascii=False)
            handle.write("\n")
        handle.close()
        self.addCleanup(os.unlink, handle.name)
        return handle.name

    def point(self, lon, lat):
        return {"type": "Point", "coordinates": [lon, lat]}

    def square(self, lat, lon, meters=20):
        step = meters / 111_320.0
        return {"type": "Polygon", "coordinates": [[
            [lon, lat], [lon + step, lat], [lon + step, lat + step],
            [lon, lat + step], [lon, lat]]]}

    def test_point_address_is_taken(self):
        rows = build_roads.collect_addresses(self.write([
            ({"addr:street": "Навои", "addr:housenumber": "12"},
             self.point(69.25, 41.30))]))
        self.assertEqual(rows, [("Навои", "12", 69.25, 41.30)])

    def test_building_address_lands_in_the_middle(self):
        # Подъезд нам неизвестен, а середина дома — честный ответ на «куда
        # ехать». В OSM адрес чаще контур, чем точка: 17 153 против 1 517.
        rows = build_roads.collect_addresses(self.write([
            ({"addr:street": "Навои", "addr:housenumber": "12"},
             self.square(41.30, 69.25))]))
        self.assertEqual(len(rows), 1)
        _, _, lon, lat = rows[0]
        self.assertGreater(lat, 41.30)
        self.assertLess(lat, 41.3002)

    def test_address_without_street_is_useless(self):
        # «Дом 12» без улицы не найти и не показать.
        self.assertEqual(build_roads.collect_addresses(self.write([
            ({"addr:housenumber": "12"}, self.point(69.25, 41.30))])), [])

    def test_address_without_number_is_useless(self):
        self.assertEqual(build_roads.collect_addresses(self.write([
            ({"addr:street": "Навои"}, self.point(69.25, 41.30))])), [])

    def test_broken_line_is_skipped_not_fatal(self):
        handle = tempfile.NamedTemporaryFile("w", suffix=".geojsonl",
                                             delete=False, encoding="utf-8")
        handle.write("{не json\n")
        json.dump({"type": "Feature",
                   "properties": {"addr:street": "Навои",
                                  "addr:housenumber": "1"},
                   "geometry": {"type": "Point", "coordinates": [69.25, 41.30]}},
                  handle, ensure_ascii=False)
        handle.write("\n")
        handle.close()
        self.addCleanup(os.unlink, handle.name)
        self.assertEqual(len(build_roads.collect_addresses(handle.name)), 1)

    def test_missing_file_is_not_an_error(self):
        self.assertEqual(build_roads.collect_addresses("/нет/такого"), [])

    # --- Раскладка

    def test_city_lands_in_one_cell(self):
        # Полградуса — полсотни километров: город целиком в одной клетке, и
        # поиск по нему не требует собирать десяток файлов.
        cells = build_roads.addresses_by_cell([
            ("Навои", "1", 69.20, 41.28),
            ("Амира Темура", "5", 69.33, 41.34)])
        self.assertEqual(len(cells), 1)

    def test_street_name_is_written_once(self):
        # Улиц в городе тысячи против десятков тысяч домов: повторять название
        # у каждого дома значит платить за него всем.
        cells = build_roads.addresses_by_cell(
            [("Навои", str(i), 69.25 + i / 10000, 41.30) for i in range(50)])
        payload = list(cells.values())[0]
        self.assertEqual(len(payload["streets"]), 1)
        self.assertEqual(len(payload["streets"][0]["h"]), 50)

    def test_coordinates_are_deltas_like_in_tiles(self):
        # Второй способ паковать координаты в одном проекте — это второй
        # способ ошибиться. Первый дом абсолютный, дальше дельты.
        cells = build_roads.addresses_by_cell([
            ("Навои", "1", 69.25, 41.30),
            ("Навои", "3", 69.25, 41.301)])
        points = list(cells.values())[0]["streets"][0]["p"]
        self.assertEqual(points[0], round(41.30 * build_roads.SCALE))
        self.assertEqual(points[1], round(69.25 * build_roads.SCALE))
        self.assertEqual(len(points), 4)
        self.assertEqual(points[2], 100, "дельта широты посчитана неверно")

    def test_numbers_stay_parallel_to_points(self):
        cells = build_roads.addresses_by_cell([
            ("Навои", "1", 69.25, 41.300),
            ("Навои", "2", 69.25, 41.301),
            ("Навои", "3", 69.25, 41.302)])
        street = list(cells.values())[0]["streets"][0]
        self.assertEqual(len(street["h"]) * 2, len(street["p"]),
                         "номеров и координат разное число — адреса разъедутся")

    def test_two_cities_are_two_files(self):
        cells = build_roads.addresses_by_cell([
            ("Навои", "1", 69.25, 41.30),
            ("Мустакиллик", "2", 66.95, 39.65)])
        self.assertEqual(len(cells), 2)

    def test_empty_input_writes_nothing(self):
        self.assertEqual(build_roads.addresses_by_cell([]), {})


class StreetMergeTests(unittest.TestCase):
    """Куски → улицы, и одна ширина на улицу.

    Сеть при этом ОСТАЁТСЯ сетью: куски, разрезанные по перекрёсткам, — это
    граф, по которому работают магнит, привязка правок и весь конструктор.
    Склейка нужна поверхности — производному слою для картинки.

    Замерено на живом кадре центра: 413 кусков это восемь улиц, по пятнадцать
    кусков на улицу, и у всех восьми в одном кадре две-три разные ширины.
    Отсюда «сосиски»: круглые торцы посреди проезжей части и ступени по
    ширине.
    """

    def road(self, points, code=3, lanes=0, name="Навои", tagged=False,
             oneway=False):
        flags = build_roads.with_lanes(0, lanes)
        if tagged:
            flags |= build_roads.FLAG_LANES_TAGGED
        if oneway:
            flags |= build_roads.FLAG_ONEWAY
        return (code, flags, [tuple(p) for p in points], name)

    def test_pieces_become_one_street(self):
        streets = build_roads.merge_streets([
            self.road([(69.25, 41.30), (69.26, 41.30)]),
            self.road([(69.26, 41.30), (69.27, 41.30)]),
            self.road([(69.27, 41.30), (69.28, 41.30)]),
        ])
        self.assertEqual(len(streets), 1)
        self.assertEqual(len(streets[0][2]), 4, "вершины продублировались")

    def test_pieces_join_whichever_way_they_are_written(self):
        # В экстракте кусок может лежать в обратную сторону; склейка обязана
        # его развернуть, а не начать вторую улицу.
        streets = build_roads.merge_streets([
            self.road([(69.25, 41.30), (69.26, 41.30)]),
            self.road([(69.27, 41.30), (69.26, 41.30)]),
        ])
        self.assertEqual(len(streets), 1)
        self.assertEqual(len(streets[0][2]), 3)

    def test_same_name_apart_stays_two_streets(self):
        # «Мустакиллик» есть в каждом районе: совпавшего имени мало.
        streets = build_roads.merge_streets([
            self.road([(69.25, 41.30), (69.26, 41.30)]),
            self.road([(69.40, 41.35), (69.41, 41.35)]),
        ])
        self.assertEqual(len(streets), 2)

    def test_oneway_is_not_merged_with_its_opposite(self):
        # Односторонняя и встречная ей — две проезжие части, и склеить их в
        # одну ленту значило бы нарисовать одну дорогу там, где их две.
        streets = build_roads.merge_streets([
            self.road([(69.25, 41.30), (69.26, 41.30)], oneway=True),
            self.road([(69.26, 41.30), (69.27, 41.30)], oneway=False),
        ])
        self.assertEqual(len(streets), 2)

    def test_bridge_is_not_merged_with_the_ground(self):
        piece = self.road([(69.26, 41.30), (69.27, 41.30)])
        bridge = (piece[0], piece[1] | build_roads.FLAG_BRIDGE, piece[2], piece[3])
        streets = build_roads.merge_streets([
            self.road([(69.25, 41.30), (69.26, 41.30)]), bridge])
        self.assertEqual(len(streets), 2)

    def test_different_class_stays_apart(self):
        streets = build_roads.merge_streets([
            self.road([(69.25, 41.30), (69.26, 41.30)], code=3),
            self.road([(69.26, 41.30), (69.27, 41.30)], code=6),
        ])
        self.assertEqual(len(streets), 2)

    # --- Ширина

    def test_street_gets_one_width(self):
        streets = build_roads.merge_streets([
            self.road([(69.25, 41.30), (69.26, 41.30)], lanes=6, tagged=True),
            self.road([(69.26, 41.30), (69.27, 41.30)], lanes=3, tagged=True),
        ])
        self.assertEqual(len(streets), 1)
        self.assertAlmostEqual(streets[0][4],
                               build_roads.road_width_meters(3, 6), places=1)

    def test_measured_beats_guessed(self):
        # У куска без тега ширина посчитана по классу; она не должна побеждать
        # измеренную только потому, что оказалась больше.
        streets = build_roads.merge_streets([
            self.road([(69.25, 41.30), (69.26, 41.30)], lanes=2, tagged=True),
            self.road([(69.26, 41.30), (69.27, 41.30)]),
        ])
        self.assertAlmostEqual(streets[0][4],
                               build_roads.road_width_meters(3, 2), places=1)
        self.assertTrue(streets[0][5], "улица не помечена измеренной")

    def test_street_without_measurements_falls_back_to_class(self):
        streets = build_roads.merge_streets([
            self.road([(69.25, 41.30), (69.26, 41.30)])])
        self.assertAlmostEqual(streets[0][4],
                               build_roads.road_width_meters(3, 0), places=1)
        self.assertFalse(streets[0][5])

    def inferred(self, points, lanes, **kwargs):
        road = self.road(points, lanes=lanes, **kwargs)
        return (road[0], road[1] | build_roads.FLAG_LANES_INFERRED) + road[2:]

    def test_tagged_lanes_beat_wider_inference_in_any_order(self):
        tagged = self.road([(69.25, 41.30), (69.26, 41.30)], lanes=2, tagged=True)
        inferred = self.inferred([(69.26, 41.30), (69.27, 41.30)], lanes=4)
        for pieces in ([tagged, inferred], [inferred, tagged]):
            with self.subTest(first=pieces[0] is tagged):
                streets = build_roads.merge_streets(pieces)
                self.assertEqual(len(streets), 1)
                self.assertAlmostEqual(streets[0][4], build_roads.road_width_meters(3, 2))
                self.assertTrue(streets[0][5])

    def test_widest_is_taken_within_tagged_only(self):
        pieces = [self.road([(69.25, 41.30), (69.26, 41.30)], lanes=2, tagged=True),
                  self.road([(69.26, 41.30), (69.27, 41.30)], lanes=3, tagged=True),
                  self.inferred([(69.27, 41.30), (69.28, 41.30)], lanes=5)]
        for order in (pieces, pieces[::-1]):
            self.assertAlmostEqual(build_roads.street_width(order),
                                   build_roads.road_width_meters(3, 3))

    def test_inferred_lanes_still_beat_class_default(self):
        inferred = self.inferred([(69.25, 41.30), (69.26, 41.30)], lanes=2)
        fallback = self.road([(69.26, 41.30), (69.27, 41.30)])
        for order in ([inferred, fallback], [fallback, inferred]):
            self.assertAlmostEqual(build_roads.street_width(order),
                                   build_roads.road_width_meters(3, 2))

    def test_short_inferred_link_does_not_widen_tagged_continuation(self):
        # Безымянный съезд у (41.3062589, 69.2999883): кусок 13,2 м с
        # выведенными 4 полосами расширял продолжение 205,3 м с явными 2 до 15 м.
        start = (69.2999883, 41.3062589)
        kx = 111_320 * math.cos(math.radians(start[1]))
        bearing = math.radians(17.0)

        def along(metres):
            return (round(start[0] + math.sin(bearing) * metres / kx, 7),
                    round(start[1] + math.cos(bearing) * metres / 111_320, 7))

        short = self.inferred([along(0), along(13.2)], lanes=4, name="", oneway=True)
        rest = self.road([along(13.2), along(218.5)], lanes=2, name="", tagged=True,
                         oneway=True)
        for pieces in ([short, rest], [rest, short]):
            with self.subTest(first=pieces[0] is short):
                streets = build_roads.merge_streets(pieces)
                self.assertEqual(len(streets), 1)
                self.assertAlmostEqual(streets[0][4], 7.5)

    # --- Устойчивость

    def test_width_is_per_ribbon_not_per_name(self):
        """Ширина считается по непрерывной ленте, а не по имени улицы.

        Разбор данных: у «Amir Temur shoh ko'chasi» 67 кусков класса 3
        (проспект, 3–5 полос) и 30 кусков класса 4 (дублёр с тем же именем,
        2–3 полосы). Дублёр действительно уже проспекта. Свести их к одной
        ширине значило бы соврать в сторону красивой картинки.
        """
        streets = build_roads.merge_streets([
            self.road([(69.25, 41.30), (69.26, 41.30)], code=3, lanes=6,
                      tagged=True),
            self.road([(69.40, 41.35), (69.41, 41.35)], code=4, lanes=2,
                      tagged=True),
        ])
        widths = sorted(s[4] for s in streets)
        self.assertEqual(len(set(widths)), 2, "дублёр стал проспектом")

    def test_step_inside_one_ribbon_disappears(self):
        # Настоящая причина «сосисок»: пятнадцать кусков подряд, каждый своей
        # шириной. Внутри одной ленты ширина обязана быть одна.
        streets = build_roads.merge_streets([
            self.road([(69.25, 41.30), (69.26, 41.30)], lanes=6, tagged=True),
            self.road([(69.26, 41.30), (69.27, 41.30)], lanes=3, tagged=True),
            self.road([(69.27, 41.30), (69.28, 41.30)], lanes=4, tagged=True),
        ])
        self.assertEqual(len(streets), 1)
        self.assertEqual(len({streets[0][4]}), 1)

    def test_pieces_joined_across_a_bucket_edge(self):
        """Стык на границе клетки индекса — тот же стык.

        Склейка ищет продолжение словарём по концам, а не перебором: перебор
        квадратичен и на стране не кончился бы за ночь. Цена приёма — две
        точки ближе эпсилона могут лечь в РАЗНЫЕ клетки; поэтому соседние
        обходятся тоже. Без этого терялась бы часть стыков, и терялась бы
        молча: улица просто оставалась бы двумя лентами.
        """
        step = 1e-8
        just_before = edge = None
        x = 69.25
        while x < 69.2501:
            if (build_roads._spot_bucket((x, 41.30))
                    != build_roads._spot_bucket((x + step, 41.30))):
                just_before, edge = x, x + step
                break
            x += step
        self.assertIsNotNone(edge, "границы клетки не нашлось")
        self.assertNotEqual(build_roads._spot_bucket((edge, 41.30)),
                            build_roads._spot_bucket((just_before, 41.30)),
                            "точки легли в одну клетку — проверка ничего не ловит")
        self.assertTrue(build_roads._same_spot((edge, 41.30),
                                               (just_before, 41.30)))
        streets = build_roads.merge_streets([
            self.road([(69.24, 41.30), (edge, 41.30)]),
            self.road([(just_before, 41.30), (69.26, 41.30)]),
        ])
        self.assertEqual(len(streets), 1, "стык на границе клетки потерян")

    def test_order_does_not_depend_on_input_order(self):
        # Недетерминированная сборка меняет sha256 всех тайлов, и каждый
        # телефон перекачивает свои файлы впустую.
        pieces = [self.road([(69.25, 41.30), (69.26, 41.30)]),
                  self.road([(69.26, 41.30), (69.27, 41.30)]),
                  self.road([(69.40, 41.35), (69.41, 41.35)], name="Другая")]
        first = build_roads.merge_streets(pieces)
        second = build_roads.merge_streets(list(reversed(pieces)))
        self.assertEqual(first, second)

    def test_network_itself_is_not_touched(self):
        # Сеть остаётся сетью: склейка ничего не должна менять в переданном.
        pieces = [self.road([(69.25, 41.30), (69.26, 41.30)]),
                  self.road([(69.26, 41.30), (69.27, 41.30)])]
        copy = [(p[0], p[1], list(p[2]), p[3]) for p in pieces]
        build_roads.merge_streets(pieces)
        self.assertEqual([(p[0], p[1], list(p[2]), p[3]) for p in pieces], copy)

    def test_empty_input(self):
        self.assertEqual(build_roads.merge_streets([]), [])


class StreamedHouseTests(unittest.TestCase):
    """Дома раскладываются ПОТОКОМ, а не списком.

    Это единственный слой, который в память не влезает: в одном кадре центра
    Ташкента 54 094 дома при семистах дорогах, по стране — миллионы контуров.
    На сервере 2 ГБ памяти, свободен один, и рядом работают API и панель;
    собранный списком слой убил бы их обоих.
    """

    def setUp(self):
        self.work = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.work, True)

    def write(self, squares):
        handle = tempfile.NamedTemporaryFile("w", suffix=".geojsonl",
                                             delete=False, encoding="utf-8")
        for lat, lon, meters in squares:
            step = meters / 111_320.0
            ring = [[lon, lat], [lon + step, lat], [lon + step, lat + step],
                    [lon, lat + step], [lon, lat]]
            json.dump({"type": "Feature", "properties": {"building": "yes"},
                       "geometry": {"type": "Polygon", "coordinates": [ring]}},
                      handle)
            handle.write("\n")
        handle.close()
        self.addCleanup(os.unlink, handle.name)
        return handle.name

    def rows_of(self, composite):
        path = os.path.join(self.work, f"road2_{composite}.json")
        with open(path, encoding="utf-8") as handle:
            return json.load(handle)["roads"]

    def test_houses_land_in_their_tiles(self):
        source = self.write([(41.30, 69.25, 40), (41.36, 69.25, 40)])
        laid = build_roads.stream_houses(source, self.work, 0.05)
        self.assertEqual(len(laid), 2, "дома не разошлись по тайлам")
        self.assertEqual(sum(len(self.rows_of(k)) for k in laid), 2)
        for composite, meta in laid.items():
            self.assertTrue(composite.endswith("_h"))
            self.assertGreater(meta["bytes"], 0)
            self.assertEqual(len(meta["sha256"]), 64)

    def test_records_are_ready_for_the_tile(self):
        laid = build_roads.stream_houses(
            self.write([(41.30, 69.25, 40)]), self.work, 0.05)
        record = self.rows_of(list(laid)[0])[0]
        self.assertEqual(record[0], build_roads.AREA_HOUSE)
        self.assertTrue(record[1] & build_roads.AREA_FLAG_CLOSED)
        self.assertGreaterEqual(len(record[2]), 8, "контур короче четырёх точек")

    def test_order_inside_a_tile_is_stable(self):
        # Недетерминированная сборка меняет sha256 всех тайлов каждую неделю,
        # и каждый телефон перекачивает свои файлы впустую.
        source = self.write([(41.302, 69.252, 40), (41.301, 69.251, 40),
                             (41.303, 69.253, 40)])
        first = build_roads.stream_houses(source, self.work, 0.05)
        second = build_roads.stream_houses(source, self.work, 0.05)
        self.assertEqual(first, second)

    def test_shed_is_dropped_in_the_stream_too(self):
        laid = build_roads.stream_houses(
            self.write([(41.30, 69.25, 3)]), self.work, 0.05)
        self.assertEqual(laid, {})

    def test_missing_file_is_not_an_error(self):
        self.assertEqual(build_roads.stream_houses("/нет/такого", self.work, 0.05), {})

    def test_temporary_files_do_not_stay(self):
        # Каталог тайлов — то, что уедет на телефоны. Рабочие файлы в нём
        # означали бы мусор в публикации.
        laid = build_roads.stream_houses(self.write([(41.30, 69.25, 40)]),
                                         self.work, 0.05)
        left = sorted(os.listdir(self.work))
        self.assertEqual(left, sorted(f"road2_{k}.json" for k in laid),
                         "в каталоге публикации остался рабочий файл")

    def test_more_tiles_than_open_files(self):
        # Ради этого потоковая раскладка и заводилась: число тайлов не должно
        # упираться в число одновременно открытых файлов.
        squares = [(41.30 + i * 0.06, 69.25, 40) for i in range(12)]
        laid = build_roads.stream_houses(self.write(squares), self.work, 0.05,
                                         handles=3)
        self.assertGreater(len(laid), 3, "тайлов меньше, чем открытых файлов")
        self.assertGreaterEqual(sum(len(self.rows_of(k)) for k in laid), 12)
        # Дом на границе попадает в оба тайла — как дорога, задевшая два: на
        # телефоне тайлы приходят порознь, и объект, лежащий только в одном,
        # исчезал бы на краю соседнего.


class DrawnHouseTests(unittest.TestCase):
    """Дом, обведённый руками.

    Правило то же, что у всего остального в конструкторе: панель заводит
    объект ТОГО ЖЕ вида, что приезжает из OSM. Поэтому нарисованный дом едет
    тем же слоем, а его адрес — тем же адресным файлом, и телефон не знает и
    не должен знать, откуда взялся дом.
    """

    def ring(self, lat, lon, meters=20, **props):
        step = meters / 111_320.0
        return {"kind": "area",
                "geom": [[lon, lat], [lon + step, lat], [lon + step, lat + step],
                         [lon, lat + step], [lon, lat]],
                "props": dict(props, area=build_roads.AREA_HOUSE)}

    def test_drawn_house_becomes_a_house(self):
        built = build_roads.drawn_areas([self.ring(41.30, 69.25)])
        self.assertEqual(len(built), 1)
        self.assertEqual(built[0][0], build_roads.AREA_HOUSE)
        self.assertTrue(built[0][1] & build_roads.AREA_FLAG_CLOSED)

    def test_house_has_its_own_size_floor(self):
        # Типовой дом в периметре — сорок метров; общий порог местности в
        # тридцать выбросил бы половину нарисованных руками домов.
        self.assertLess(build_roads.MIN_DRAWN_HOUSE_METERS,
                        build_roads.MIN_DRAWN_AREA_METERS)
        self.assertEqual(len(build_roads.drawn_areas([self.ring(41.30, 69.25, 8)])), 1)

    def test_tiny_scribble_is_still_noise(self):
        self.assertEqual(build_roads.drawn_areas([self.ring(41.30, 69.25, 1)]), [])

    def test_address_of_a_drawn_house_reaches_the_search(self):
        rows = build_roads.drawn_addresses(
            [self.ring(41.30, 69.25, street="Навои", house="12")])
        self.assertEqual(len(rows), 1)
        street, number, lon, lat = rows[0]
        self.assertEqual((street, number), ("Навои", "12"))
        self.assertAlmostEqual(lat, 41.3001, places=3)

    def test_house_without_address_is_still_drawn(self):
        # Требовать номер ради обводки — значит получить выдуманные номера.
        one = self.ring(41.30, 69.25)
        self.assertEqual(build_roads.drawn_addresses([one]), [])
        self.assertEqual(len(build_roads.drawn_areas([one])), 1)

    def test_half_an_address_is_not_an_address(self):
        self.assertEqual(build_roads.drawn_addresses(
            [self.ring(41.30, 69.25, street="Навои")]), [])
        self.assertEqual(build_roads.drawn_addresses(
            [self.ring(41.30, 69.25, house="12")]), [])

    def test_other_areas_bring_no_addresses(self):
        green = {"kind": "area", "props": {"area": build_roads.AREA_GREEN,
                                           "street": "Навои", "house": "1"},
                 "geom": [[69.25, 41.30], [69.26, 41.30], [69.26, 41.31]]}
        self.assertEqual(build_roads.drawn_addresses([green]), [])


class HouseTests(unittest.TestCase):
    """Дома.

    Самый большой слой по числу объектов и самый спорный за рулём: водитель
    едет по дороге, а не по подъездам. Замерено на живых данных — в одном
    кадре центра Ташкента 54 094 дома из OSM против семисот дорог, — поэтому
    у слоя свой порог размера и своё, более грубое упрощение. Всё остальное в
    нём должно быть таким же, как у воды и зелени: тот же список, та же
    запись, та же отрисовка на телефоне.
    """

    def write(self, rows):
        handle = tempfile.NamedTemporaryFile("w", suffix=".geojsonl",
                                             delete=False, encoding="utf-8")
        for ring in rows:
            json.dump({"type": "Feature", "properties": {"building": "yes"},
                       "geometry": {"type": "Polygon", "coordinates": [ring]}},
                      handle)
            handle.write("\n")
        handle.close()
        self.addCleanup(os.unlink, handle.name)
        return handle.name

    def square(self, lat, lon, meters):
        step = meters / 111_320.0
        return [[lon, lat], [lon + step, lat], [lon + step, lat + step],
                [lon, lat + step], [lon, lat]]

    def test_house_becomes_a_closed_area(self):
        built = build_roads.collect_houses(
            self.write([self.square(41.30, 69.25, 40)]), 0.0)
        self.assertEqual(len(built), 1)
        kind, flags, points = built[0]
        self.assertEqual(kind, build_roads.AREA_HOUSE)
        self.assertTrue(flags & build_roads.AREA_FLAG_CLOSED)
        self.assertEqual(points[0], points[-1], "контур не замкнут")

    def test_typical_house_survives_the_pipeline_tolerance(self):
        # Сторож против ошибки, которая уже случилась: допуск домов был задан
        # кратным дорожному, и шестнадцать метров сглаживания стирали типовой
        # дом целиком — в тайлы доезжала треть. Допуск обязан быть соразмерен
        # ОБЪЕКТУ, а не соседнему слою.
        source = self.write([self.square(41.30, 69.25, 10)])
        built = build_roads.collect_houses(
            source, build_roads.HOUSE_SIMPLIFY_METERS / 111_320.0)
        self.assertEqual(len(built), 1, "типовой дом схлопнулся при упрощении")

    def test_house_tolerance_is_smaller_than_the_house_floor(self):
        # Правило, из которого следует предыдущий тест: сглаживать сильнее,
        # чем сам порог размера, — значит гарантированно терять пограничные
        # дома.
        self.assertLess(build_roads.HOUSE_SIMPLIFY_METERS,
                        build_roads.MIN_HOUSE_METERS)

    def test_shed_is_dropped(self):
        # Гараж и навес за рулём не помогают найти подъезд, а по числу их
        # больше, чем домов: порог убирает треть объектов.
        self.assertEqual(build_roads.collect_houses(
            self.write([self.square(41.30, 69.25, 4)]), 0.0), [])

    def test_line_is_not_a_house(self):
        handle = tempfile.NamedTemporaryFile("w", suffix=".geojsonl",
                                             delete=False, encoding="utf-8")
        json.dump({"type": "Feature", "properties": {"building": "yes"},
                   "geometry": {"type": "LineString",
                                "coordinates": [[69.25, 41.30], [69.26, 41.31]]}},
                  handle)
        handle.write("\n")
        handle.close()
        self.addCleanup(os.unlink, handle.name)
        self.assertEqual(build_roads.collect_houses(handle.name, 0.0), [])

    def test_broken_line_is_skipped_not_fatal(self):
        handle = tempfile.NamedTemporaryFile("w", suffix=".geojsonl",
                                             delete=False, encoding="utf-8")
        handle.write("{не json\n")
        json.dump({"type": "Feature", "properties": {},
                   "geometry": {"type": "Polygon",
                                "coordinates": [self.square(41.30, 69.25, 40)]}},
                  handle)
        handle.write("\n")
        handle.close()
        self.addCleanup(os.unlink, handle.name)
        self.assertEqual(len(build_roads.collect_houses(handle.name, 0.0)), 1)

    def test_missing_file_is_not_an_error(self):
        # Ключ необязателен: сборка без зданий должна работать так же, как до
        # того, как слой появился.
        self.assertEqual(build_roads.collect_houses("/нет/такого", 0.0), [])

    def test_houses_ride_in_their_own_set(self):
        # Слой, невидимый на текущем охвате, не качается и не разбирается —
        # тот же закон, что у воды и зелени. Дома с их числом объектов это
        # правило и оправдывает.
        self.assertIn(build_roads.AREA_HOUSE, {build_roads.AREA_WATER: 0,
                                               build_roads.AREA_GREEN: 0,
                                               build_roads.AREA_RAIL: 0,
                                               build_roads.AREA_BLOCK: 0,
                                               build_roads.AREA_SIDEWALK: 0,
                                               build_roads.AREA_HOUSE: 0})
        self.assertEqual(build_roads.SET_HOUSES, "h")
        self.assertNotIn(build_roads.SET_HOUSES,
                         {build_roads.SET_WATER, build_roads.SET_GREEN,
                          build_roads.SET_RAIL, build_roads.SET_BLOCKS,
                          build_roads.SET_SIDEWALK, build_roads.SET_FAR,
                          build_roads.SET_STREETS, build_roads.SET_YARDS,
                          build_roads.SET_POINTS, build_roads.SET_POINTS_FAR})

    def test_area_code_does_not_collide(self):
        codes = [build_roads.AREA_WATER, build_roads.AREA_GREEN,
                 build_roads.AREA_RAIL, build_roads.AREA_BLOCK,
                 build_roads.AREA_SIDEWALK, build_roads.AREA_HOUSE]
        self.assertEqual(len(codes), len(set(codes)))


class NameAndLandTests(unittest.TestCase):
    """Название дороги и обведённая руками местность.

    Оба — про то же правило, что и всё остальное в конструкторе: панель заводит
    объект ТОГО ЖЕ вида, что приезжает из OSM, а не параллельный. Поэтому
    телефон рисует их тем же кодом, и добавлять там нечего.
    """

    def road(self, code, coords, name=""):
        return (code, 0, [(lon, lat) for lat, lon in coords], name)

    def naming(self, lat, lon, text):
        return {"kind": "name", "geom": [lon, lat], "props": {"name": text}}

    def ring(self, code, *coords):
        return {"kind": "area", "geom": [[lon, lat] for lat, lon in coords],
                "props": {"area": code}}

    # --- Название

    def test_hand_name_overrides_osm(self):
        # Название — единственное, что человек знает лучше OSM всегда: он там
        # был.
        street = self.road(4, [(41.300, 69.250), (41.310, 69.250)], "Старое")
        patched, applied, _ = build_roads.apply_edits(
            [street], [self.naming(41.305, 69.2501, "Новое")])
        self.assertEqual(applied, 1)
        self.assertEqual(patched[0][3], "Новое")

    def test_empty_name_is_refused(self):
        street = self.road(4, [(41.300, 69.250), (41.310, 69.250)], "Старое")
        patched, applied, missed = build_roads.apply_edits(
            [street], [self.naming(41.305, 69.2501, "   ")])
        self.assertEqual((applied, missed), (0, 1))
        self.assertEqual(patched[0][3], "Старое")

    def test_name_does_not_touch_lanes(self):
        street = self.road(4, [(41.300, 69.250), (41.310, 69.250)])
        before = street[1]
        patched, _, _ = build_roads.apply_edits(
            [street], [self.naming(41.305, 69.2501, "Новое")])
        self.assertEqual(patched[0][1], before)

    # --- Местность

    def test_drawn_area_becomes_a_layer_object(self):
        built = build_roads.drawn_areas([self.ring(
            build_roads.AREA_GREEN, (41.300, 69.250), (41.301, 69.250),
            (41.301, 69.251))])
        self.assertEqual(len(built), 1)
        kind, flags, points = built[0]
        self.assertEqual(kind, build_roads.AREA_GREEN)
        self.assertTrue(flags & build_roads.AREA_FLAG_CLOSED,
                        "обведённое руками — полигон, а не лента")

    def test_unknown_area_kind_is_refused(self):
        self.assertEqual(build_roads.drawn_areas([self.ring(
            99, (41.300, 69.250), (41.301, 69.250), (41.301, 69.251))]), [])

    def test_two_points_are_not_a_contour(self):
        self.assertEqual(build_roads.drawn_areas([self.ring(
            build_roads.AREA_GREEN, (41.300, 69.250), (41.301, 69.250))]), [])

    def test_tiny_contour_is_noise(self):
        self.assertEqual(build_roads.drawn_areas([self.ring(
            build_roads.AREA_GREEN, (41.30000, 69.25000), (41.30001, 69.25000),
            (41.30001, 69.25001))]), [])

    def test_broken_contour_is_skipped_not_fatal(self):
        self.assertEqual(build_roads.drawn_areas(
            [{"kind": "area", "geom": [["чушь", 1], [2, 3], [4, 5]],
              "props": {"area": 2}}]), [])


class ReplaceRoadTests(unittest.TestCase):
    """Перерисованная дорога заменяет старую, а не ложится рядом.

    Модератор, поправивший геометрию улицы, ждёт, что на схеме останется ОДНА
    дорога — его. Без замены их будет две: старая из OSM и новая поверх неё в
    нескольких метрах, и водитель увидит на месте улицы двойную линию.
    """

    def road(self, coords):
        return (4, 0, [(lon, lat) for lat, lon in coords], "")

    def redraw(self, coords, replace=True):
        return {"kind": "geometry",
                "geom": [[lon, lat] for lat, lon in coords],
                "props": {"cls": 4, "replace": replace}}

    def test_redrawn_road_removes_the_old_one(self):
        old = self.road([(41.300, 69.250), (41.302, 69.250)])
        mine = self.redraw([(41.300, 69.25002), (41.302, 69.25002)])
        kept, dropped = build_roads.suppress([old], [mine])
        self.assertEqual((len(kept), dropped), (0, 1))

    def test_road_further_than_the_band_survives(self):
        far = self.road([(41.300, 69.2510), (41.302, 69.2510)])
        mine = self.redraw([(41.300, 69.250), (41.302, 69.250)])
        kept, dropped = build_roads.suppress([far], [mine])
        self.assertEqual((len(kept), dropped), (1, 0))

    def test_drawing_without_replace_removes_nothing(self):
        # Новая дорога рядом с существующей — законный случай: дублёр, съезд.
        old = self.road([(41.300, 69.250), (41.302, 69.250)])
        mine = self.redraw([(41.300, 69.25002), (41.302, 69.25002)], replace=False)
        kept, dropped = build_roads.suppress([old], [mine])
        self.assertEqual((len(kept), dropped), (1, 0))

    def test_road_only_partly_covered_survives(self):
        # У чужой дороги может быть длинный хвост за перерисованным куском —
        # выбрасывать её целиком нельзя.
        long_road = self.road([(41.300, 69.250), (41.302, 69.250),
                               (41.310, 69.250), (41.320, 69.250),
                               (41.330, 69.250)])
        mine = self.redraw([(41.300, 69.25002), (41.302, 69.25002)])
        kept, dropped = build_roads.suppress([long_road], [mine])
        self.assertEqual((len(kept), dropped), (1, 0))

    def test_broken_geometry_suppresses_nothing(self):
        old = self.road([(41.300, 69.250), (41.302, 69.250)])
        broken = {"kind": "geometry", "geom": [["чушь", 1]], "props": {"replace": True}}
        kept, dropped = build_roads.suppress([old], [broken])
        self.assertEqual((len(kept), dropped), (1, 0))


class DrawnPointTests(unittest.TestCase):
    """Обстановка, поставленная руками.

    Виды те же, что приезжают из OSM, и это решение, а не совпадение: панель
    заводит объект ТОГО ЖЕ вида, а не параллельный. Поэтому он идёт общим
    конвейером — привязка к узлу, сведение, посадка на ось с расчётом азимута и
    ширины, — и на телефоне не меняется ничего.
    """

    def mark(self, code, lat=41.305, lon=69.2501, **props):
        props["point"] = code
        return {"kind": "point", "geom": [lon, lat], "props": props}

    def test_hand_placed_light_becomes_a_point(self):
        pts = build_roads.drawn_points([self.mark(build_roads.POINT_TRAFFIC_LIGHT)])
        self.assertEqual(len(pts), 1)
        self.assertEqual(pts[0][0], build_roads.POINT_TRAFFIC_LIGHT)

    def test_hand_placed_light_is_confirmed_and_keeps_it_on_the_road(self):
        # Пометка «поставил человек» доживает до тайлов: посадка на ось
        # пересчитывает азимут и ширину, но не стирает старшие биты.
        pts = build_roads.drawn_points([self.mark(build_roads.POINT_TRAFFIC_LIGHT)])
        self.assertTrue(pts[0][1] & build_roads.PFLAG_CONFIRMED)
        street = (4, build_roads.with_lanes(0, 4), [(69.250, 41.300), (69.250, 41.310)], "")
        snapped, _dropped = build_roads.snap_points(pts, [street])
        self.assertTrue(snapped[0][1] & build_roads.PFLAG_CONFIRMED)
        self.assertLess(build_roads.PFLAG_CONFIRMED, 1 << 53, "число JSON без потери точности")

    def test_unknown_kind_is_refused(self):
        self.assertEqual(build_roads.drawn_points([self.mark(99)]), [])

    def test_turn_lanes_from_the_editor_become_an_arrow_row(self):
        edit = {"kind": "turn_lanes", "geom": [69.2501, 41.305],
                "props": {"lanes": 3, "turns": "left|through|through;right"}}
        pts = build_roads.drawn_points([edit])
        self.assertEqual(len(pts), 1)
        kind, flags, _spot = pts[0]
        self.assertEqual(kind, build_roads.POINT_LANE_ARROWS)
        self.assertEqual(build_roads.unpack_turns(flags, 3),
                         build_roads.parse_turn_lanes("left|through|through;right"))

    def test_turn_lanes_without_directions_draw_nothing(self):
        edit = {"kind": "turn_lanes", "geom": [69.2501, 41.305], "props": {"lanes": 3}}
        self.assertEqual(build_roads.drawn_points([edit]), [])

    def test_hand_drawn_island_lies_on_top_of_asphalt(self):
        ring = [[69.2500, 41.3050], [69.2502, 41.3050], [69.2501, 41.3052], [69.2500, 41.3050]]
        edit = {"kind": "area", "geom": ring, "props": {"area": build_roads.AREA_MEDIAN}}
        islands = build_roads.drawn_islands([edit])
        self.assertEqual(len(islands), 1)
        self.assertTrue(islands[0][1] & build_roads.AREA_FLAG_DRAWN)
        self.assertEqual(build_roads.drawn_areas([edit]), [])     # не в слой местности

    def test_a_road_is_not_a_point(self):
        self.assertEqual(build_roads.drawn_points(
            [{"kind": "geometry", "geom": [[69.25, 41.3], [69.26, 41.3]]}]), [])

    def test_broken_geometry_is_skipped(self):
        for geom in ([], [69.25], [[69.25, 41.3]], ["чушь", 1]):
            self.assertEqual(build_roads.drawn_points(
                [{"kind": "point", "geom": geom, "props": {"point": 1}}]), [])

    def test_hand_placed_mark_gets_azimuth_and_width_from_the_road(self):
        # Азимут и ширину считает не человек: он их не знает и знать не должен.
        street = (4, build_roads.with_lanes(0, 4),
                  [(69.250, 41.300), (69.250, 41.310)], "")
        pts = build_roads.drawn_points([self.mark(build_roads.POINT_CROSSING)])
        snapped, dropped = build_roads.snap_points(pts, [street])
        self.assertEqual(dropped, 0)
        self.assertGreater(build_roads.point_width(snapped[0][1]), 0)

    def test_hand_placed_arrows_keep_their_turns(self):
        pts = build_roads.drawn_points([self.mark(
            build_roads.POINT_LANE_ARROWS,
            turns=[build_roads.TURN_LEFT, build_roads.TURN_THROUGH])])
        self.assertEqual(build_roads.unpack_turns(pts[0][1], 2),
                         [build_roads.TURN_LEFT, build_roads.TURN_THROUGH])


class SidewalkTests(unittest.TestCase):
    """Тротуары: свой набор тайла, своя полоса охвата.

    Их больше, чем всех улиц вместе — 3 439 против 8 455 дорог в одном центре
    Ташкента. Слой такого размера обязан жить отдельным файлом, иначе он
    удваивает трафик всю дорогу ради вида, который наступает только вблизи.
    """

    def line(self, coords):
        return [(lon, lat) for lat, lon in coords]

    def test_sidewalk_is_read_from_the_same_file_as_roads(self):
        # Фильтр osmium берёт w/highway целиком, тротуары отсеивает уже
        # CLASS_CODES. Читать экстракт второй раз ради них незачем.
        source = ('{"type":"Feature","properties":{"highway":"footway"},'
                  '"geometry":{"type":"LineString","coordinates":'
                  '[[69.25,41.30],[69.25,41.302]]}}\n'
                  '{"type":"Feature","properties":{"highway":"primary"},'
                  '"geometry":{"type":"LineString","coordinates":'
                  '[[69.26,41.30],[69.26,41.302]]}}\n')
        with tempfile.NamedTemporaryFile("w", suffix=".geojsonl",
                                         delete=False, encoding="utf-8") as handle:
            handle.write(source)
            path = handle.name
        try:
            roads, _, _, _, _, _, sidewalks, _, _ = build_roads.collect(path)
        finally:
            os.unlink(path)
        self.assertEqual(len(roads), 1, "тротуар не должен попасть в дороги")
        self.assertEqual(len(sidewalks), 1, "тротуар обязан приехать отдельно")

    def test_stairs_and_paths_are_not_sidewalks(self):
        # Лестница — не путь вдоль дороги, на схеме она обрубок; тропа может
        # уходить куда угодно.
        self.assertNotIn("steps", build_roads.SIDEWALK_HIGHWAYS)
        self.assertNotIn("path", build_roads.SIDEWALK_HIGHWAYS)
        self.assertIn("footway", build_roads.SIDEWALK_HIGHWAYS)

    def test_stubs_are_dropped(self):
        short = self.line([(41.3000, 69.2500), (41.30005, 69.2500)])
        long = self.line([(41.3000, 69.2500), (41.3010, 69.2500)])
        built = build_roads.build_sidewalks([short, long], 0)
        self.assertEqual(len(built), 1, "обрубок короче порога — шум на схеме")

    def test_sidewalk_is_an_open_ribbon(self):
        built = build_roads.build_sidewalks(
            [self.line([(41.300, 69.250), (41.302, 69.250)])], 0)
        kind, flags, _ = built[0]
        self.assertEqual(kind, build_roads.AREA_SIDEWALK)
        self.assertFalse(flags & build_roads.AREA_FLAG_CLOSED,
                         "тротуар — лента, а не полигон: замкнутый залился бы")

    def test_sidewalks_go_to_their_own_tile_set(self):
        with tempfile.TemporaryDirectory() as work:
            road = (3, 0, self.line([(41.300, 69.25), (41.302, 69.25)]), "")
            walk = build_roads.build_sidewalks(
                [self.line([(41.300, 69.2502), (41.302, 69.2502)])], 0)
            build_roads.write_tiles([road], work, 0.05, walk, [], [], [road])
            names = os.listdir(work)
            self.assertTrue(any(n.endswith("_t.json") for n in names),
                            f"набора тротуаров нет среди {sorted(names)}")
            # И их нет в наборе улиц: иначе слой качался бы всегда.
            street = [n for n in names if n.endswith("_s.json")][0]
            with open(os.path.join(work, street), encoding="utf-8") as handle:
                tile = json.load(handle)
            self.assertTrue(all(entry[0] != build_roads.AREA_SIDEWALK
                                for entry in tile["roads"]))


class EditBakingTests(unittest.TestCase):
    """Запекание правок панели в тайлы.

    Запекаем, а не возим отдельным файлом: иначе телефону пришлось бы качать
    его, разбирать и СЛИВАТЬ С ДОРОГАМИ — то есть делать работу, которую с него
    только что сняли. Запечённая правка не стоит ему ничего.

    Правка ищет свою дорогу по МЕСТУ. По id нельзя: id ведёт в OSM и не
    переживает воскресной пересборки — у той же улицы назавтра другой way.
    """

    def road(self, code, flags, coords, name=""):
        return (code, flags, [(lon, lat) for lat, lon in coords], name)

    def edit(self, lat, lon, lanes, kind="lanes"):
        return {"kind": kind, "geom": [lon, lat], "props": {"lanes": lanes}}

    def test_edit_overrides_the_class_default(self):
        street = self.road(4, 0, [(41.300, 69.250), (41.310, 69.250)])
        patched, applied, missed = build_roads.apply_edits(
            [street], [self.edit(41.305, 69.2501, 6)])
        self.assertEqual((applied, missed), (1, 0))
        self.assertEqual(build_roads.lanes_of(patched[0][1]), 6)

    def test_edit_beats_the_osm_tag(self):
        # Рука модератора старше автоматики: он смотрел на спутник.
        street = self.road(4, build_roads.with_lanes(0, 2),
                           [(41.300, 69.250), (41.310, 69.250)])
        patched, _, _ = build_roads.apply_edits(
            [street], [self.edit(41.305, 69.2501, 6)])
        self.assertEqual(build_roads.lanes_of(patched[0][1]), 6)

    def test_edit_does_not_beat_the_class_ceiling(self):
        # …но не старше физики: опечатка модератора не должна залить квартал.
        yard = self.road(7, 0, [(41.300, 69.250), (41.310, 69.250)])
        patched, _, _ = build_roads.apply_edits(
            [yard], [self.edit(41.305, 69.2501, 15)])
        self.assertEqual(build_roads.lanes_of(patched[0][1]),
                         build_roads.MAX_LANES_BY_CLASS[7])

    def test_edit_that_lost_its_road_is_reported_not_swallowed(self):
        # Промах — сигнал для очереди изменений, а не мелочь для лога.
        street = self.road(4, 0, [(41.300, 69.250), (41.310, 69.250)])
        _, applied, missed = build_roads.apply_edits(
            [street], [self.edit(41.900, 69.900, 6)])
        self.assertEqual((applied, missed), (0, 1))

    def test_edit_takes_the_road_off_the_queue(self):
        # Модератор смотрел на спутник — дороге в очереди конструктора больше
        # делать нечего.
        street = self.road(4, 0, [(41.300, 69.250), (41.310, 69.250)])
        patched, _, _ = build_roads.apply_edits(
            [street], [self.edit(41.305, 69.2501, 6)])
        self.assertTrue(patched[0][1] & build_roads.FLAG_LANES_TAGGED)

    def test_edit_does_not_disturb_other_roads(self):
        target = self.road(4, 0, [(41.300, 69.250), (41.310, 69.250)])
        other = self.road(4, 0, [(41.300, 69.260), (41.310, 69.260)])
        patched, _, _ = build_roads.apply_edits(
            [target, other], [self.edit(41.305, 69.2501, 6)])
        self.assertEqual(build_roads.lanes_of(patched[1][1]), 0)

    def test_other_kinds_are_left_for_their_own_stage(self):
        # turn_lanes и своя геометрия запекаются иначе; молча применять их как
        # полосы нельзя.
        street = self.road(4, 0, [(41.300, 69.250), (41.310, 69.250)])
        patched, applied, _ = build_roads.apply_edits(
            [street], [self.edit(41.305, 69.2501, 6, kind="turn_lanes")])
        self.assertEqual(applied, 0)
        self.assertEqual(build_roads.lanes_of(patched[0][1]), 0)

    def test_build_works_where_the_panel_never_existed(self):
        self.assertEqual(build_roads.load_edits(None), [])
        self.assertEqual(build_roads.load_edits("/нет/такого"), [])
        self.assertEqual(build_roads.apply_edits([], []), ([], 0, 0))


class FarAreasTests(unittest.TestCase):
    """Местность для обзорного зума: крупная вода и зелень, огрублённая."""

    def square(self, lon, lat, metres):
        dlat = metres / build_roads.LAT_METERS
        dlon = metres / (build_roads.LAT_METERS * math.cos(math.radians(lat)))
        return [(lon, lat), (lon + dlon, lat), (lon + dlon, lat + dlat),
                (lon, lat + dlat), (lon, lat)]

    def test_area_of_a_square_kilometre(self):
        self.assertAlmostEqual(build_roads.ring_area_m2(self.square(69.28, 41.31, 1000)) / 1e6, 1.0, places=2)
        # Незамкнутое кольцо считается так же — замыкание подразумевается.
        self.assertAlmostEqual(build_roads.ring_area_m2(self.square(69.28, 41.31, 1000)[:-1]) / 1e6, 1.0, places=2)

    def test_only_big_water_and_green_polygons_survive(self):
        closed = build_roads.AREA_FLAG_CLOSED
        big = self.square(69.28, 41.31, 500)        # 25 га
        small = self.square(69.29, 41.31, 200)      # 4 га — меньше порога
        areas = [
            (build_roads.AREA_WATER, closed, big),
            (build_roads.AREA_GREEN, closed, big),
            (build_roads.AREA_WATER, closed, small),
            (build_roads.AREA_BLOCK, closed, big),            # квартал — не ориентир обзора
            (build_roads.AREA_HOUSE, closed, big),
            (build_roads.AREA_WATER, 0, big),                 # канал линией: land-far его не нарисует
        ]
        kept = build_roads.build_far_areas(areas)
        self.assertEqual(sorted(k for k, _f, _p in kept), [build_roads.AREA_WATER, build_roads.AREA_GREEN])

    def test_far_areas_are_coarser(self):
        lat, lon = 41.31, 69.28
        wiggly = [(lon + 0.01 * i / 200, lat + (0.00005 if i % 2 else 0)) for i in range(200)]
        ring = wiggly + [(lon + 0.01, lat + 0.01), (lon, lat + 0.01), wiggly[0]]
        kept = build_roads.build_far_areas([(build_roads.AREA_GREEN, build_roads.AREA_FLAG_CLOSED, ring)])
        self.assertEqual(len(kept), 1)
        self.assertLess(len(kept[0][2]), 20, "зубцы в 5 м на обзоре не нужны")



class ShortOnewayLinkTests(unittest.TestCase):
    """Короткая безымянная односторонняя связка берёт полосы соседей, а не класса."""

    def test_stub_between_two_lane_roads_is_two_lanes(self):
        a, b, c = (69.2800, 41.3100), (69.2801, 41.3100), (69.2805, 41.3100)
        tagged = build_roads.with_lanes(build_roads.FLAG_ONEWAY, 2) | build_roads.FLAG_LANES_TAGGED
        stub = (3, build_roads.FLAG_ONEWAY | build_roads.with_lanes(0, 3), [a, b], "")
        after = (6, tagged, [b, c], "")
        before = (6, tagged, [(69.2795, 41.3100), a], "")
        roads, _ = build_roads.apply_lane_inference([before, stub, after])
        self.assertEqual(build_roads.lanes_of(roads[1][1]), 2)

    def test_named_stub_is_left_alone(self):
        a, b = (69.2800, 41.3100), (69.2801, 41.3100)
        stub = (3, build_roads.FLAG_ONEWAY | build_roads.with_lanes(0, 3), [a, b], "Беруни")
        roads, _ = build_roads.apply_lane_inference([stub])
        self.assertEqual(build_roads.lanes_of(roads[0][1]), 3)



class HealGapNameTests(unittest.TestCase):
    """Безымянный кусок между двумя кусками одной улицы — та же улица."""

    def piece(self, a, b, name=""):
        return (2, build_roads.FLAG_ONEWAY, [a, b], name)

    def test_gap_between_same_street_takes_its_name(self):
        a, b, c, d = (69.280, 41.31), (69.281, 41.31), (69.2815, 41.31), (69.283, 41.31)
        roads = [self.piece(a, b, "Kichik Halqa"), self.piece(b, c), self.piece(c, d, "Kichik Halqa")]
        healed, count = build_roads.heal_gap_names(roads)
        self.assertEqual(count, 1)
        self.assertEqual(healed[1][3], "Kichik Halqa")

    def test_ramp_turning_off_keeps_no_name(self):
        a, b, c = (69.280, 41.31), (69.281, 41.31), (69.281, 41.312)
        roads = [self.piece(a, b, "Kichik Halqa"), self.piece(b, c), self.piece(c, (69.281, 41.314), "Kichik Halqa")]
        _healed, count = build_roads.heal_gap_names(roads)
        self.assertEqual(count, 0)


class JunctionClusterSpanTests(unittest.TestCase):
    """Цепочка узлов вдоль дороги не склеивается в один длинный «перекрёсток»."""

    def test_chain_of_nodes_is_split(self):
        kx = 111_320 * math.cos(math.radians(41.31))
        arms = {}
        for i in range(8):                       # узлы каждые 30 м, 210 м в сумме
            node = (69.28 + i * 30 / kx, 41.31)
            legs = [(node, (node[0] + 0.0002, node[1]), 15.0), (node, (node[0], node[1] + 0.0002), 15.0)]
            arms[(round(node[0], 6), round(node[1], 6))] = legs
        groups = build_roads.cluster_junctions(arms)
        for legs in groups:
            xs = [leg[0][0] for leg in legs]
            self.assertLessEqual((max(xs) - min(xs)) * kx, build_roads.JUNCTION_CLUSTER_MAX_SPAN + 1)
        self.assertGreater(len(groups), 1)


class LinkLaneTests(unittest.TestCase):
    """Съезд не наследует полосы магистрали."""

    def test_untagged_link_is_one_lane(self):
        flags = build_roads.flags_of({"highway": "trunk_link", "oneway": "yes"}, None, 2)
        self.assertTrue(flags & build_roads.FLAG_LINK)
        self.assertEqual(build_roads.lanes_of(flags), 1)

    def test_tagged_link_keeps_its_tag(self):
        flags = build_roads.flags_of({"highway": "trunk_link", "oneway": "yes", "lanes": "2"}, None, 2)
        self.assertEqual(build_roads.lanes_of(flags), 2)

    def test_link_is_not_inferred_from_the_trunk(self):
        a, b, c = (69.2800, 41.3100), (69.2810, 41.3100), (69.2820, 41.3100)
        trunk = build_roads.with_lanes(build_roads.FLAG_ONEWAY, 6) | build_roads.FLAG_LANES_TAGGED
        link = build_roads.flags_of({"highway": "trunk_link", "oneway": "yes"}, None, 2)
        roads, _ = build_roads.apply_lane_inference(
            [(2, trunk, [a, b], "Kichik Halqa"), (2, link, [b, c], "")])
        self.assertEqual(build_roads.lanes_of(roads[1][1]), 1)


class SlipNodeTests(unittest.TestCase):
    """Примыкание съезда к ленте — не ядро перекрёстка (Чорсу, 07.10.2026)."""

    def setUp(self):
        self.kx = 111_320 * math.cos(math.radians(41.31))
        self.node = (69.28, 41.31)

    def leg(self, degrees, width, length=40.0):
        dx = math.cos(math.radians(degrees)) * length
        dy = math.sin(math.radians(degrees)) * length
        return (self.node, (self.node[0] + dx / self.kx, self.node[1] + dy / 111_320), width)

    def test_narrow_acute_branch_of_a_through_carriageway_is_a_slip(self):
        legs = [self.leg(0, 11.5), self.leg(180, 11.5), self.leg(20, 7.0)]
        self.assertFalse(build_roads._joins_cluster(legs))
        self.assertEqual(build_roads._slip_nodes(legs), {build_roads._node_key(self.node)})

    def test_crossing_and_seam_stay_junction_nodes(self):
        cross = [self.leg(0, 11.5), self.leg(180, 11.5), self.leg(90, 7.0), self.leg(270, 7.0)]
        self.assertTrue(build_roads._joins_cluster(cross))
        side_street = [self.leg(0, 11.5), self.leg(180, 11.5), self.leg(70, 7.0)]
        self.assertTrue(build_roads._joins_cluster(side_street), "примыкание улицы, а не съезда")
        fork = [self.leg(0, 11.5), self.leg(180, 11.5), self.leg(20, 10.5)]
        self.assertTrue(build_roads._joins_cluster(fork), "развилка магистралей — перекрёсток")
        seam = [self.leg(0, 11.5), self.leg(180, 10.0)]
        self.assertTrue(build_roads._joins_cluster(seam))

    def test_lone_slip_patch_is_asphalt_not_a_junction(self):
        legs = [self.leg(0, 11.5), self.leg(180, 11.5), self.leg(20, 7.0)]
        made = [f for f in build_roads.build_junctions({build_roads._node_key(self.node): legs})
                if f[0] != build_roads.AREA_KERB]
        self.assertTrue(made)
        for _kind, flags, _ring in made:
            self.assertTrue(flags & build_roads.AREA_FLAG_STRIP, "бит полосы — не центр для стоп-линий")


class MouthAreaTests(unittest.TestCase):
    """Контур по устьям: компактный крест двух проспектов — сверх потолка площади."""

    def ring(self, w, h):
        kx = 111_320 * math.cos(math.radians(41.31))
        return [(69.28 + x / kx, 41.31 + y / 111_320) for x, y in ((0, 0), (w, 0), (w, h), (0, h))]

    def legs(self, width):
        kx = 111_320 * math.cos(math.radians(41.31))
        c = (69.28 + 20 / kx, 41.31 + 17 / 111_320)
        out = []
        for dx, dy in ((60, 0), (-60, 0), (0, 60), (0, -60)):
            for shift in (-8, 8):
                n = (c[0] + (shift if dx == 0 else 0) / kx, c[1] + (shift if dy == 0 else 0) / 111_320)
                out.append((n, (n[0] + dx / kx, n[1] + dy / 111_320), width))
        return out

    def test_compact_outline_above_the_old_cap_is_kept(self):
        legs = self.legs(11.0)                    # потолок 11² × 12 = 1452 м²
        ring = self.ring(42, 38)                  # 1596 м², как Бунёдкор × Катартал
        self.assertGreater(abs(build_roads.signed_area_meters(ring)), 11.0 ** 2 * build_roads.JUNCTION_MAX_AREA)
        self.assertTrue(build_roads._mouth_fits(legs, ring))

    def test_strip_along_the_avenue_is_still_rejected(self):
        legs = self.legs(11.0)
        strip = self.ring(110, 15)                # 1650 м², полоса вдоль проспекта
        self.assertFalse(build_roads._mouth_fits(legs, strip))


class SurfaceTests(unittest.TestCase):
    """Контур полотна считается в сборке, а не в браузере на каждый кадр."""

    def street(self, points, code=4, width=14.0):
        return (code, 0, points, "", width, True)

    def test_contour_is_closed_and_wraps_both_sides(self):
        points = [(69.25, 41.30), (69.26, 41.30)]
        ring = build_roads.road_contour(points, 14.0)
        self.assertGreaterEqual(len(ring), 4)
        above = [p for p in ring if p[1] > 41.30]
        below = [p for p in ring if p[1] < 41.30]
        self.assertTrue(above and below, "контур обошёл осевую с одной стороны")

    def test_area_matches_length_by_width(self):
        points = [(69.25, 41.30), (69.26, 41.30)]
        width = 14.0
        ring = build_roads.road_contour(points, width)
        got = abs(build_roads.signed_area_meters(ring))
        want = build_roads.polyline_meters(points) * width
        self.assertLess(abs(got - want) / want, 0.10,
                        f"площадь {got:.0f} м² против ожидаемых {want:.0f} м²")

    def test_turn_does_not_grow_a_beak(self):
        # Острый угол без скругления даёт «клюв» длиной в несколько ширин:
        # площадь взлетает, и это видно на карте как шип поперёк квартала.
        straight = [(69.25, 41.30), (69.26, 41.30)]
        bent = [(69.25, 41.30), (69.26, 41.30), (69.26, 41.31)]
        turned = abs(build_roads.signed_area_meters(
            build_roads.road_contour(bent, 14.0)))
        line = abs(build_roads.signed_area_meters(
            build_roads.road_contour(straight, 14.0)))
        self.assertLess(turned, line * 2.6, "на повороте вырос клюв")

    def test_yards_get_no_surface(self):
        made = build_roads.build_surface([self.street(
            [(69.25, 41.30), (69.26, 41.30)], code=7)])
        self.assertEqual(made, [], "дворовый проезд получил полотно")

    def test_class_travels_in_flags(self):
        made = build_roads.build_surface([self.street(
            [(69.25, 41.30), (69.26, 41.30)], code=3)])
        self.assertEqual(len(made), 1)
        kind, flags, _ring = made[0]
        self.assertEqual(kind, build_roads.AREA_ROAD)
        self.assertTrue(flags & build_roads.AREA_FLAG_CLOSED)
        self.assertEqual(build_roads.surface_class(flags), 3)

    def test_record_stays_three_long(self):
        # Пятый элемент возвращает nil на ВЕСЬ тайл у установленных сборок.
        for record in build_roads.build_surface([self.street(
                [(69.25, 41.30), (69.26, 41.30)])]):
            self.assertEqual(len(record), 3)

    def test_degenerate_input_gives_nothing(self):
        self.assertEqual(build_roads.road_contour([(69.25, 41.30)], 14.0), [])
        self.assertEqual(build_roads.road_contour(
            [(69.25, 41.30), (69.25, 41.30)], 14.0), [])
        self.assertEqual(build_roads.road_contour(
            [(69.25, 41.30), (69.26, 41.30)], 0), [])


class HiddenPointsTests(unittest.TestCase):
    """Скрыть и сдвинуть точку из OSM в конструкторе (14.12.2026)."""

    def points(self):
        light = (build_roads.POINT_TRAFFIC_LIGHT, 0, [(69.2500, 41.3000)])
        bump = (build_roads.POINT_SPEED_BUMP, 0, [(69.2501, 41.3000)])
        far_light = (build_roads.POINT_TRAFFIC_LIGHT, 0, [(69.2600, 41.3000)])
        return [light, bump, far_light]

    def test_hide_takes_only_that_kind_nearby(self):
        edits = [{"kind": "point_hide", "geom": [69.25005, 41.30001],
                  "props": {"point": build_roads.POINT_TRAFFIC_LIGHT}}]
        kept = build_roads.hide_points(self.points(), edits)
        self.assertEqual([p[0] for p in kept],
                         [build_roads.POINT_SPEED_BUMP, build_roads.POINT_TRAFFIC_LIGHT])
        self.assertEqual(kept[1][2], [(69.2600, 41.3000)], "дальний светофор не тронут")

    def test_no_hides_keep_everything(self):
        points = self.points()
        self.assertIs(build_roads.hide_points(points, [{"kind": "point", "geom": [69.25, 41.3]}]), points)

    def test_gate_from_the_constructor_is_a_point(self):
        made = build_roads.drawn_points([{"kind": "point", "geom": [69.25, 41.3],
                                          "props": {"point": build_roads.POINT_GATE}}])
        self.assertEqual(made[0][0], build_roads.POINT_GATE)
        self.assertEqual(made[0][2], [(69.25, 41.3)])


class JunctionTests(unittest.TestCase):
    """Перекрёсток — площадь между кромками, а не круг и не заглушка."""

    def cross(self):
        node = (69.25, 41.30)
        arms = [[(node, (69.26, 41.30), 14.0)],
                [(node, (69.24, 41.30), 14.0)],
                [(node, (69.25, 41.31), 10.0)]]
        return {build_roads._node_key(node): [a[0] for a in arms]}

    def test_three_arms_give_a_polygon(self):
        made = [f for f in build_roads.build_junctions(self.cross()) if f[0] != build_roads.AREA_KERB]
        self.assertEqual(len(made), 1)
        kind, flags, ring = made[0]
        self.assertEqual(kind, build_roads.AREA_JUNCTION)
        self.assertTrue(flags & build_roads.AREA_FLAG_CLOSED)
        self.assertGreaterEqual(len(ring), 3)

    def test_two_arms_give_nothing(self):
        node = (69.25, 41.30)
        arms = {build_roads._node_key(node): [
            (node, (69.26, 41.30), 14.0), (node, (69.24, 41.30), 14.0)]}
        self.assertEqual(build_roads.build_junctions(arms), [],
                         "стык двух кусков выдан за перекрёсток")

    def test_hull_covers_the_node(self):
        _kind, _flags, ring = build_roads.build_junctions(self.cross())[0]
        lons = [p[0] for p in ring]
        lats = [p[1] for p in ring]
        self.assertLess(min(lons), 69.25)
        self.assertGreater(max(lons), 69.25)
        self.assertLess(min(lats), 41.30)
        self.assertGreater(max(lats), 41.30)

    def hand_ring(self):
        # Квадрат 40 × 40 м вокруг узла (69.25, 41.30).
        d_lat, d_lon = 20 / 111_320.0, 20 / (111_320.0 * 0.7547)
        return [(69.25 - d_lon, 41.30 - d_lat), (69.25 + d_lon, 41.30 - d_lat),
                (69.25 + d_lon, 41.30 + d_lat), (69.25 - d_lon, 41.30 + d_lat)]

    def test_hand_contour_replaces_the_generated_one(self):
        """Обведённый в конструкторе контур встаёт ВМЕСТО автоматики: ни
        второго контура, ни бордюра от неё под ним (14.12.2026)."""
        ring = self.hand_ring()
        made = list(build_roads.iter_junctions(self.cross(), set(), None, hand=[ring]))
        self.assertEqual([f[0] for f in made], [build_roads.AREA_JUNCTION])
        self.assertEqual([tuple(p) for p in made[0][2]], ring)
        self.assertTrue(made[0][1] & build_roads.AREA_FLAG_CLOSED)

    def test_hand_contour_marks_the_node_outlined(self):
        outlined = set()
        list(build_roads.iter_junctions(self.cross(), outlined, None, hand=[self.hand_ring()]))
        self.assertIn(build_roads._node_key((69.25, 41.30)), outlined)

    def test_hand_contour_away_from_the_node_leaves_it_alone(self):
        far = [(p[0] + 0.01, p[1]) for p in self.hand_ring()]
        made = list(build_roads.iter_junctions(self.cross(), set(), None, hand=[far]))
        rings = [f for f in made if f[0] == build_roads.AREA_JUNCTION]
        self.assertEqual(len(rings), 2, "свой узел построен, обведённое пусто место — тоже асфальт")
        self.assertIn([tuple(p) for p in far], [[tuple(p) for p in f[2]] for f in rings])

    def test_drawn_junctions_take_only_junction_areas_and_sound_rings(self):
        ring = [list(p) for p in self.hand_ring()]
        bow = [ring[0], ring[2], ring[1], ring[3]]          # «бабочка»
        edits = [{"kind": "area", "geom": ring, "props": {"area": build_roads.AREA_JUNCTION}},
                 {"kind": "area", "geom": ring, "props": {"area": build_roads.AREA_GREEN}},
                 {"kind": "area", "geom": bow, "props": {"area": build_roads.AREA_JUNCTION}}]
        self.assertEqual(build_roads.drawn_junctions(edits), [self.hand_ring()])

    def test_blind_outlines_go_to_the_review_queue(self):
        """Узел, обведённый оболочкой, попадает в очередь конструктора с
        центром и числом ног; файл лежит рядом с тайлами."""
        del build_roads.JUNCTION_REVIEW[:]
        build_roads._note_review(self.cross()[build_roads._node_key((69.25, 41.30))], "hull")
        folder = tempfile.mkdtemp()
        self.assertEqual(build_roads.write_junction_review(folder), 1)
        with open(os.path.join(folder, build_roads.JUNCTION_REVIEW_FILE), encoding="utf-8") as handle:
            spot = json.load(handle)["spots"][0]
        self.assertEqual(spot[2:], [3, "hull"])
        self.assertAlmostEqual(spot[1], 41.30, places=4)
        del build_roads.JUNCTION_REVIEW[:]

    def test_flare_is_not_wider_than_a_quarter_nor_than_the_node(self):
        node = (69.25, 41.30)
        arms = {build_roads._node_key(node): [
            (node, (69.26, 41.30), 20.0),
            (node, (69.24, 41.30), 20.0),
            (node, (69.25, 41.31), 4.0)]}
        made = build_roads.build_flares(arms)
        self.assertTrue(made, "фаска не построена")
        for _kind, _flags, ring in made:
            width = build_roads.meters_between(ring[1], ring[2])
            self.assertLessEqual(width, 20.0 + 0.01, "фаска шире узла")
            self.assertLessEqual(width, 4.0 * 1.5 + 0.01,
                                 "фаска шире четверти на сторону")

    def test_records_stay_three_long(self):
        for record in (build_roads.build_junctions(self.cross())
                       + build_roads.build_flares(self.cross())):
            self.assertEqual(len(record), 3)


class SurfaceFlagTests(unittest.TestCase):
    """Слой считается по ВСЕЙ сети — включать его на боевом молча нельзя."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir)
        self.roads = [(4, 0, [(69.25, 41.30), (69.26, 41.30)], ""),
                      (4, 0, [(69.26, 41.30), (69.26, 41.31)], "")]

    def files(self):
        return [f for f in os.listdir(self.dir) if f.endswith("_d.json")]

    def test_surface_is_written_by_default(self):
        build_roads.write_tiles(self.roads, self.dir)
        self.assertTrue(self.files(), "набор d не написан")

    def test_surface_can_be_switched_off(self):
        build_roads.write_tiles(self.roads, self.dir, surface=False)
        self.assertEqual(self.files(), [], "набор d написан вопреки ключу")


class StreamedSurfaceTests(unittest.TestCase):
    """Поверхность — на диск потоком, как дома.

    Списком её держать нельзя: 433 байта на дорогу при 604 522 дорогах в
    стране. Первый боевой прогон это и доказал — ядро убило сборку на шаге
    3/4, при полутора гигабайтах свободной памяти.
    """

    def setUp(self):
        self.work = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.work, True)
        # Нарочно ВНУТРИ одного тайла: фигура, задевшая два, пишется в оба —
        # как дорога, — и сравнивать её с плоским списком было бы сравнением
        # разного. Раздвоение на границе стережёт тест домов.
        self.roads = [(4, 0, [(69.262, 41.312), (69.270, 41.312)], "Первая"),
                      (4, 0, [(69.270, 41.312), (69.270, 41.318)], "Первая"),
                      (4, 0, [(69.270, 41.312), (69.276, 41.316)], "Вторая")]

    def rows_of(self, composite):
        with open(os.path.join(self.work, f"road2_{composite}.json"),
                  encoding="utf-8") as handle:
            return json.load(handle)["roads"]

    def test_writes_files_and_returns_only_the_index(self):
        laid = build_roads.stream_surface(self.roads, self.work, 0.05)
        self.assertTrue(laid, "поверхность не написана")
        for composite, meta in laid.items():
            self.assertTrue(composite.endswith("_d"))
            self.assertEqual(len(meta["sha256"]), 64)
            self.assertGreater(meta["bytes"], 0)
            self.assertTrue(os.path.exists(
                os.path.join(self.work, f"road2_{composite}.json")))

    def test_same_shapes_as_the_in_memory_build(self):
        laid = build_roads.stream_surface(self.roads, self.work, 0.05)
        streamed = sum(len(self.rows_of(k)) for k in laid)
        self.assertEqual(streamed, len(build_roads.build_road_surface(self.roads)),
                         "поток и список дали разное число фигур")

    def test_records_stay_three_long(self):
        laid = build_roads.stream_surface(self.roads, self.work, 0.05)
        for composite in laid:
            for record in self.rows_of(composite):
                self.assertEqual(len(record), 3)

    def test_temporary_files_do_not_stay(self):
        laid = build_roads.stream_surface(self.roads, self.work, 0.05)
        self.assertEqual(sorted(os.listdir(self.work)),
                         sorted(f"road2_{k}.json" for k in laid),
                         "в каталоге публикации остался рабочий файл")

    def test_order_is_stable(self):
        first = build_roads.stream_surface(self.roads, self.work, 0.05)
        second = build_roads.stream_surface(self.roads, self.work, 0.05)
        self.assertEqual(first, second)


class MainSmokeTests(unittest.TestCase):
    """Сборка проходит целиком, со всеми слоями и с отчётом.

    Ни один из остальных тестов не запускает main(), и это однажды стоило
    прогона: освобождение сырья `del raw, hand` сломало печать отчёта в самом
    конце — `hand` там ещё читался. Все тесты остались зелёными, а боевая
    сборка падала на последней строке, уже написав тайлы.
    """

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)

    def geojsonl(self, name, features):
        path = os.path.join(self.dir, name)
        with open(path, "w", encoding="utf-8") as handle:
            for feature in features:
                json.dump(feature, handle)
                handle.write("\n")
        return path

    def line(self, points, tags):
        return {"type": "Feature", "properties": tags,
                "geometry": {"type": "LineString", "coordinates": points}}

    def polygon(self, points, tags):
        return {"type": "Feature", "properties": tags,
                "geometry": {"type": "Polygon", "coordinates": [points + [points[0]]]}}

    def test_whole_build_runs_and_reports(self):
        roads = self.geojsonl("roads.geojsonl", [
            self.line([[69.25, 41.30], [69.26, 41.30]],
                      {"highway": "primary", "name": "Первая", "lanes": "4"}),
            self.line([[69.26, 41.30], [69.26, 41.31]],
                      {"highway": "residential", "name": "Вторая"}),
        ])
        areas = self.geojsonl("areas.geojsonl", [
            self.polygon([[69.255, 41.305], [69.256, 41.305], [69.256, 41.306]],
                         {"natural": "water"}),
        ])
        points = self.geojsonl("points.geojsonl", [
            {"type": "Feature", "properties": {"highway": "traffic_signals"},
             "geometry": {"type": "Point", "coordinates": [69.26, 41.30]}},
        ])
        houses = self.geojsonl("houses.geojsonl", [
            self.polygon([[69.2540, 41.3040], [69.2545, 41.3040],
                          [69.2545, 41.3045], [69.2540, 41.3045]],
                         {"building": "yes", "building:levels": "9"}),
        ])
        addresses = self.geojsonl("addresses.geojsonl", [
            {"type": "Feature",
             "properties": {"addr:street": "Первая", "addr:housenumber": "1"},
             "geometry": {"type": "Point", "coordinates": [69.2541, 41.3041]}},
        ])
        out = os.path.join(self.dir, "tiles")
        argv = ["build_roads.py", "--in", roads, "--areas", areas,
                "--points", points, "--houses", houses,
                "--addresses", addresses, "--tiles", out]
        saved, sys.argv = sys.argv, argv
        stdout, sys.stdout = sys.stdout, io.StringIO()
        try:
            build_roads.main()
            report = sys.stdout.getvalue()
        finally:
            sys.argv, sys.stdout = saved, stdout
        self.assertIn("дорог:", report)
        self.assertTrue(os.path.exists(os.path.join(out, "index_payload_v2.json")))
        written = os.listdir(out)
        for suffix in ("_s.json", "_h.json", "_d.json", "_p.json"):
            self.assertTrue(any(name.endswith(suffix) for name in written),
                            f"набор {suffix} не написан")

    def test_two_builds_with_mvt_agree_byte_for_byte(self):
        """Это ровно то, что проверяет конвейер, и на чём он останавливается.

        Недетерминированная сборка меняет байты всех тайлов каждую неделю, и
        каждый телефон перекачивает свои файлы впустую. С появлением дерева
        MVT проверка стала сравнивать ещё и его — а сортировка там своя.
        """
        roads = self.geojsonl("roads.geojsonl", [
            self.line([[69.25, 41.30], [69.26, 41.30]],
                      {"highway": "primary", "name": "Первая", "lanes": "4"}),
            self.line([[69.26, 41.30], [69.26, 41.31]],
                      {"highway": "residential", "name": "Вторая"}),
            self.line([[69.26, 41.30], [69.27, 41.29]],
                      {"highway": "secondary", "name": "Третья"}),
        ])
        houses = self.geojsonl("houses.geojsonl", [
            self.polygon([[69.2540, 41.3040], [69.2545, 41.3040],
                          [69.2545, 41.3045], [69.2540, 41.3045]],
                         {"building": "yes"}),
        ])

        def build(into):
            saved, sys.argv = sys.argv, [
                "build_roads.py", "--in", roads, "--houses", houses,
                "--mvt", "--tiles", into]
            stdout, sys.stdout = sys.stdout, io.StringIO()
            try:
                build_roads.main()
            finally:
                sys.argv, sys.stdout = saved, stdout

        first, second = os.path.join(self.dir, "a"), os.path.join(self.dir, "b")
        build(first)
        build(second)

        def snapshot(root):
            out = {}
            for folder, _dirs, names in os.walk(root):
                for name in names:
                    path = os.path.join(folder, name)
                    with open(path, "rb") as handle:
                        out[os.path.relpath(path, root)] = handle.read()
            return out

        made = snapshot(first)
        self.assertTrue(any(name.endswith(".mvt") for name in made),
                        "дерево MVT не написано")
        self.assertEqual(made, snapshot(second),
                         "две сборки одного экстракта разошлись")

    def test_build_runs_without_the_optional_layers(self):
        # Сборка обязана работать на машине, где половины экстрактов нет.
        roads = self.geojsonl("roads.geojsonl", [
            self.line([[69.25, 41.30], [69.26, 41.30]], {"highway": "primary"}),
        ])
        out = os.path.join(self.dir, "bare")
        saved, sys.argv = sys.argv, ["build_roads.py", "--in", roads,
                                     "--tiles", out, "--no-surface"]
        stdout, sys.stdout = sys.stdout, io.StringIO()
        try:
            build_roads.main()
        finally:
            sys.argv, sys.stdout = saved, stdout
        self.assertTrue(os.path.exists(os.path.join(out, "index_payload_v2.json")))
        self.assertFalse([n for n in os.listdir(out) if n.endswith("_d.json")])

    def test_busway_reaches_mvt_only(self):
        """Коридор — только картинка: JSON-тайлы (контракт RoadTiles.swift,
        поиск, привязка отметок) с ним и без него байт в байт одинаковы."""
        street = [self.line([[69.25, 41.30], [69.26, 41.30]],
                            {"highway": "primary", "name": "Первая", "lanes": "3", "oneway": "yes"}),
                  self.line([[69.26, 41.3001], [69.25, 41.3001]],
                            {"highway": "primary", "name": "Первая", "lanes": "3", "oneway": "yes"})]
        corridor = [self.line([[69.251, 41.30005], [69.259, 41.30005]],
                              {"highway": "busway", "lanes": "2", "lanes:forward": "1",
                               "lanes:backward": "1"}),
                    self.line([[69.2549, 41.30009], [69.2551, 41.30009]],
                              {"highway": "platform", "public_transport": "platform", "name": "Остановка"})]

        def build(name, features):
            roads = self.geojsonl(name + ".geojsonl", features)
            into = os.path.join(self.dir, name)
            saved, sys.argv = sys.argv, ["build_roads.py", "--in", roads, "--mvt", "--tiles", into]
            stdout, sys.stdout = sys.stdout, io.StringIO()
            try:
                build_roads.main()
                report = sys.stdout.getvalue()
            finally:
                sys.argv, sys.stdout = saved, stdout
            files = {}
            for folder, _dirs, names in os.walk(into):
                for file_name in names:
                    path = os.path.join(folder, file_name)
                    with open(path, "rb") as handle:
                        files[os.path.relpath(path, into)] = handle.read()
            return files, report

        without, _ = build("without", street)
        with_bus, report = build("with", street + corridor)
        self.assertIn("автобусный коридор: 1 кусков", report)
        json_only = lambda files: {k: v for k, v in files.items()
                                   if not k.startswith("mvt" + os.sep) and k != "mvt_index_payload.json"}
        self.assertEqual(json_only(without), json_only(with_bus))
        self.assertNotEqual(without.get("mvt_index_payload.json"), with_bus.get("mvt_index_payload.json"))


class FocusTests(unittest.TestCase):
    """Предпросмотр рамки (--focus-tiles): тайлы рамки — те же байты, что у
    полной сборки того же входа, а за рамкой ничего не пишется."""

    setUp = MainSmokeTests.setUp
    geojsonl = MainSmokeTests.geojsonl
    line = MainSmokeTests.line

    def build(self, name, features, extra=()):
        roads = self.geojsonl(name + ".geojsonl", features)
        into = os.path.join(self.dir, name)
        saved, sys.argv = sys.argv, ["build_roads.py", "--in", roads, "--mvt", "--tiles", into,
                                     *extra]
        stdout, sys.stdout = sys.stdout, io.StringIO()
        try:
            build_roads.main()
        finally:
            sys.argv, sys.stdout = saved, stdout
            build_mvt.set_focus(None)
        tiles = {}
        root = os.path.join(into, "mvt", "15")
        for folder, _dirs, names in os.walk(root):
            for file_name in names:
                x = int(os.path.basename(folder))
                with open(os.path.join(folder, file_name), "rb") as handle:
                    tiles[(x, int(file_name[:-len(".mvt")]))] = handle.read()
        return tiles

    def test_focus_tile_is_byte_identical_and_alone(self):
        # Длинная улица через несколько тайлов, перекрёсток и дальняя улица.
        features = [
            self.line([[69.240, 41.300], [69.255, 41.300], [69.270, 41.300]],
                      {"highway": "primary", "name": "Длинная", "lanes": "4"}),
            self.line([[69.255, 41.295], [69.255, 41.305]],
                      {"highway": "secondary", "name": "Поперечная", "lanes": "2"}),
            self.line([[69.300, 41.330], [69.310, 41.330]],
                      {"highway": "residential", "name": "Дальняя"}),
        ]
        full = self.build("full", features)
        x, y = build_mvt.mvt.tile_of(41.300, 69.255, 15)
        self.assertIn((x, y), full)
        focus = self.build("focus", features, ["--focus-tiles", f"{x}:{y}"])
        self.assertEqual(set(focus), {(x, y)})
        self.assertEqual(focus[(x, y)], full[(x, y)])

    def test_focus_with_a_hand_lane_edit_is_byte_identical(self):
        """Полосы от руки запирают дорогу от правила ширины по номеру в полном
        списке — рамка не должна сдвинуть номера."""
        features = [
            self.line([[69.240, 41.300], [69.255, 41.300], [69.270, 41.300]],
                      {"highway": "primary", "name": "Длинная", "lanes": "4"}),
            self.line([[69.255, 41.295], [69.255, 41.305]],
                      {"highway": "secondary", "name": "Поперечная", "lanes": "2"}),
        ] + [self.line([[69.20 + i * 0.002, 41.32], [69.201 + i * 0.002, 41.32]],
                       {"highway": "residential", "name": f"Дальняя {i}"}) for i in range(20)]
        edits = os.path.join(self.dir, "edits.json")
        with open(edits, "w", encoding="utf-8") as handle:
            json.dump({"items": [{"id": 1, "version": 1, "status": 1, "kind": "lane_layout",
                                  "geom": [[69.2505, 41.300], [69.2545, 41.300]],
                                  "props": {"fwd": [{}, {}, {}, {}, {}]}}]}, handle)
        full = self.build("full", features, ["--edits", edits])
        x, y = build_mvt.mvt.tile_of(41.300, 69.252, 15)
        focus = self.build("focus", features, ["--edits", edits, "--focus-tiles", f"{x}:{y}"])
        self.assertEqual(focus[(x, y)], full[(x, y)])

    def test_parse_and_box(self):
        self.assertIsNone(build_roads.parse_focus_tiles(""))
        self.assertEqual(build_roads.parse_focus_tiles("1:2,3:4"), {(1, 2), (3, 4)})
        x, y = build_mvt.mvt.tile_of(41.3, 69.25, 15)
        south, west, north, east = build_roads.focus_lonlat_box({(x, y)}, 0)
        self.assertTrue(south <= 41.3 <= north and west <= 69.25 <= east)
        wide = build_roads.focus_lonlat_box({(x, y)}, 1000)
        self.assertAlmostEqual((wide[2] - north) * build_roads.LAT_METERS, 1000, delta=1)
        self.assertTrue(build_roads._touches_box([(69.25, 41.3)], wide))
        self.assertFalse(build_roads._touches_box([(69.40, 41.3)], wide))
        # Линия, проходящая через рамку без вершин внутри, — задевает.
        self.assertTrue(build_roads._touches_box([(west - 1, 41.3), (east + 1, 41.3)], wide))


class BuswayTests(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)

    def write(self, features):
        path = os.path.join(self.dir, "roads.geojsonl")
        with open(path, "w", encoding="utf-8") as handle:
            for feature in features:
                handle.write("\x1e" + json.dumps(feature) + "\n")
        return path

    def feature(self, kind, coordinates, tags):
        return {"type": "Feature", "properties": tags,
                "geometry": {"type": kind, "coordinates": coordinates}}

    def test_busway_is_read_apart_from_the_network(self):
        path = self.write([
            self.feature("LineString", [[69.25, 41.30], [69.26, 41.30]], {"highway": "busway", "oneway": "yes"}),
            self.feature("LineString", [[69.26, 41.31], [69.25, 41.31]],
                         {"highway": "busway", "lanes": "3", "lanes:forward": "2", "lanes:backward": "1"}),
            self.feature("LineString", [[69.25, 41.32], [69.26, 41.32]], {"highway": "busway", "oneway": "-1"}),
            self.feature("LineString", [[69.25, 41.33], [69.26, 41.33]], {"highway": "primary", "busway": "lane"}),
        ])
        busways = build_roads.collect_busways(path)
        self.assertEqual(len(busways), 3)
        one, three, back = busways
        self.assertEqual(one[0], build_roads.BUSWAY_DRAW_CLASS)
        self.assertEqual(build_roads.lanes_of(one[1]), 1)
        self.assertEqual(build_roads.busway_width(one), 3.5)
        self.assertEqual(build_roads.lanes_of(three[1]), 3)
        self.assertFalse(three[1] & build_roads.FLAG_ONEWAY)
        self.assertEqual(back[2][0], (69.26, 41.32), "oneway=-1 — по ходу движения")
        # В сеть машины коридор не попадает.
        roads = build_roads.collect(path)[0]
        self.assertEqual(len(roads), 1)

    def test_busway_network_keeps_two_way_pieces_whole(self):
        a = (3, build_roads.with_lanes(0, 2), [(69.25, 41.30), (69.255, 41.30)], "")
        b = (3, build_roads.with_lanes(0, 2), [(69.255, 41.30), (69.26, 41.30)], "")
        pieces = build_roads.busway_network([b, a], 1 / 111_320.0)
        covered = sorted(p for road in pieces for p in road[2])
        self.assertEqual(covered[0], (69.25, 41.30))
        self.assertEqual(covered[-1], (69.26, 41.30))

    def test_transit_stops_skip_trains(self):
        path = self.write([
            self.feature("Point", [69.25, 41.30], {"highway": "bus_stop", "name": "А"}),
            self.feature("LineString", [[69.25, 41.31], [69.2501, 41.31]], {"highway": "platform"}),
            self.feature("LineString", [[69.25, 41.32], [69.2501, 41.32]],
                         {"public_transport": "platform", "railway": "platform", "train": "yes"}),
            self.feature("Polygon", [[[69.25, 41.33], [69.2501, 41.33], [69.2501, 41.3301], [69.25, 41.33]]],
                         {"highway": "platform", "area": "yes"}),
        ])
        stops = build_roads.collect_transit_stops([path, path])
        self.assertEqual(len(stops), 3, "поездная платформа и повтор того же файла — не остановки")
        self.assertEqual(stops[0], ([(69.25, 41.30)], False, "А"))
        self.assertTrue(stops[2][1])


class MedianTests(unittest.TestCase):
    """Разделительная — полоса земли, и только там, где она есть.

    На проспекте потоки разделены физически: газон, отбойник, бордюр. Рисовать
    там пунктир значит утверждать, что это разметка. Знаем мы это не из тегов,
    а из геометрии: две ОДНОСТОРОННИЕ ленты одной улицы навстречу друг другу.
    """

    def street(self, points, name="Проспект", oneway=True, width=11.0):
        flags = build_roads.FLAG_ONEWAY if oneway else 0
        return ((3, flags, points, name, width, True), [])

    def pair(self, gap_degrees, name="Проспект", oneway=True):
        south = [(69.25 + i * 0.002, 41.30) for i in range(6)]
        north = [(69.25 + (5 - i) * 0.002, 41.30 + gap_degrees) for i in range(6)]
        return [self.street(south, name, oneway),
                self.street(north, name, oneway)]

    def test_dual_carriageway_gets_a_median(self):
        made = build_roads.build_medians(self.pair(20 / 111_320.0))
        self.assertEqual(len(made), 1)
        kind, flags, ring = made[0]
        self.assertEqual(kind, build_roads.AREA_MEDIAN)
        self.assertTrue(flags & build_roads.AREA_FLAG_CLOSED)
        self.assertGreaterEqual(len(ring), 4)

    def test_tunnel_pair_gets_no_median(self):
        # Тоннель под землёй: его разделительная легла бы поверх наземного
        # перекрёстка (Навои × Фурката, 07.10.2026).
        south, north = self.pair(20 / 111_320.0)
        tunnel = build_roads.FLAG_ONEWAY | build_roads.FLAG_TUNNEL
        under = [((s[0], tunnel) + s[2:], chain) for s, chain in (south, north)]
        self.assertEqual(build_roads.build_medians(under), [])

    def test_two_way_street_gets_nothing(self):
        # Одна проезжая — разделять нечего, там честная разметка.
        self.assertEqual(build_roads.build_medians(
            self.pair(20 / 111_320.0, oneway=False)), [])

    def test_lanes_too_close_are_one_road(self):
        # Восемь метров — ширина двух полос: это разметка, а не островок.
        self.assertEqual(build_roads.build_medians(
            self.pair(4 / 111_320.0)), [])

    def test_streets_too_far_are_two_streets(self):
        self.assertEqual(build_roads.build_medians(
            self.pair(120 / 111_320.0)), [])

    def test_same_direction_is_not_a_pair(self):
        # Две попутные односторонние — это дублёр, а не встречные потоки.
        line = [(69.25 + i * 0.002, 41.30) for i in range(6)]
        beside = [(69.25 + i * 0.002, 41.30 + 20 / 111_320.0) for i in range(6)]
        self.assertEqual(build_roads.build_medians(
            [self.street(line), self.street(beside)]), [])

    def test_different_names_are_not_a_pair(self):
        pair = self.pair(20 / 111_320.0)
        other = list(pair[1][0])
        other[3] = "Другая"
        self.assertEqual(build_roads.build_medians(
            [pair[0], (tuple(other), [])]), [])

    def test_nameless_ribbons_are_skipped(self):
        pair = self.pair(20 / 111_320.0, name="")
        self.assertEqual(build_roads.build_medians(pair), [])

    def test_strip_stops_at_a_junction(self):
        """Полоса не имеет права идти сквозь перекрёсток.

        На перекрёстке встречная проезжая никуда не девается и держится на том
        же расстоянии, поэтому по одному расстоянию полоса продолжается прямо
        через узел и закрашивает асфальт тёмным. На карте это чёрная клякса
        поперёк перекрёстка — ровно то, от чего уходили, убирая швы.
        """
        pair = self.pair(20 / 111_320.0)
        middle = (69.25 + 0.004, 41.30 + 10 / 111_320.0)
        made = build_roads.build_medians(pair, junctions=[(middle, 25.0)])
        joined = build_roads.build_medians(pair)
        self.assertTrue(joined, "проверка ничего не ловит: полосы и так нет")
        for kind, _flags, ring in made:
            if kind != build_roads.AREA_MEDIAN:
                # Промежуток между лентами внутри узла — асфальт, не земля.
                self.assertEqual(kind, build_roads.AREA_JUNCTION)
                continue
            for point in ring:
                self.assertGreater(
                    build_roads.meters_between(point, middle), 20.0,
                    "полоса зашла в перекрёсток")
        self.assertTrue(any(kind == build_roads.AREA_JUNCTION for kind, _f, _r in made),
                        "между лентами внутри узла — асфальт, а не белый клин фона")

    def test_junction_spots_take_the_widest_arm(self):
        node = (69.25, 41.30)
        arms = {build_roads._node_key(node): [
            (node, (69.26, 41.30), 20.0),
            (node, (69.24, 41.30), 8.0),
            (node, (69.25, 41.31), 8.0)]}
        spots = build_roads.junction_spots(arms)
        self.assertEqual(len(spots), 1)
        self.assertGreaterEqual(spots[0][1], 10.0, "радиус уже самой дороги")

    def test_a_plain_joint_is_not_a_junction(self):
        node = (69.25, 41.30)
        arms = {build_roads._node_key(node): [
            (node, (69.26, 41.30), 8.0), (node, (69.24, 41.30), 8.0)]}
        self.assertEqual(build_roads.junction_spots(arms), [])

    def test_record_stays_three_long(self):
        for record in build_roads.build_medians(self.pair(20 / 111_320.0)):
            self.assertEqual(len(record), 3)


class JunctionKerbTests(unittest.TestCase):
    """Углы перекрёстка: радиус по двум дорогам угла и бордюр по дуге (18.10.2026).

    У Нурафшон × Фаробий узкой ногой узла была внутренняя связка 4,6 м, и по
    ней все углы двух проспектов скруглялись на 2,3 м — острые углы со
    ступенькой; жёлтая кромка лент под площадью узла обрывалась до угла.
    """

    node = (69.25, 41.30)

    def leg(self, degrees, width, code=3):
        kx = 111_320 * math.cos(math.radians(self.node[1]))
        dx, dy = 60 * math.cos(math.radians(degrees)), 60 * math.sin(math.radians(degrees))
        return build_roads.Leg(self.node, (self.node[0] + dx / kx, self.node[1] + dy / 111_320), width, code)

    def metric(self, points):
        kx = 111_320 * math.cos(math.radians(self.node[1]))
        return [((p[0] - self.node[0]) * kx, (p[1] - self.node[1]) * 111_320) for p in points]

    def made(self, legs):
        return build_roads.build_junctions({build_roads._node_key(self.node): legs})

    def test_leg_unpacks_into_three_and_keeps_its_class(self):
        leg = self.leg(0, 12.0, code=2)
        node, neighbour, width = leg
        self.assertEqual((node, width, leg.code), (self.node, 12.0, 2))
        self.assertEqual(leg[2], 12.0)

    def test_corner_radius_follows_the_two_roads_of_the_corner(self):
        self.assertEqual(build_roads.corner_radius(12.0, 12.0), 9.0)
        self.assertEqual(build_roads.corner_radius(40.0, 40.0), build_roads.KERB_RADIUS_MAX)
        self.assertEqual(build_roads.corner_radius(12.0, 2.0), build_roads.KERB_RADIUS_MIN)

    def test_wide_junction_keeps_curved_corners_within_reach(self):
        for width in (44.0, 50.0):
            with self.subTest(width=width):
                legs = [self.leg(a, width) for a in (0, 90, 180, 270)]
                made = self.made(legs)
                kerbs = [f for f in made if f[0] == build_roads.AREA_KERB]
                self.assertEqual(len(kerbs), 4)
                ring = next(f for f in made if f[0] == build_roads.AREA_JUNCTION)
                self.assertTrue(build_roads.surface_gate(ring))
                for _kind, _flags, line in kerbs:
                    points = self.metric(line)
                    self.assertGreaterEqual(len(points), 5)
                    self.assertLessEqual(max(abs(v) for p in points for v in p),
                                         build_roads.MOUTH_MAX_TANGENT_METERS + 1.01)
                    # Дуга касается кромок обеих дорог и сохраняет квартал
                    # снаружи: середина дуги дальше от узла, чем угол лент.
                    middle = points[len(points) // 2]
                    self.assertTrue(all(abs(v) > width / 2 for v in middle))

    def test_corner_is_not_forced_when_no_radius_fits(self):
        legs = [self.leg(a, 60.0) for a in (0, 90, 180, 270)]
        kerbs = []
        build_roads.mouth_outline(legs, kerbs)
        self.assertEqual(kerbs, [])

    def test_oblique_and_unequal_approaches_survive_tile_quantization(self):
        for width in (6, 10, 14, 20, 28, 36, 44, 50):
            for other in (6, 10, 14, 20, 28, 36, 44, 50):
                for angle in (45, 60, 75, 90, 105, 120, 135):
                    with self.subTest(width=width, other=other, angle=angle):
                        legs = [self.leg(a, w) for a, w in
                                ((0, width), (angle, other),
                                 (180, width), (180 + angle, other))]
                        ring = build_roads.mouth_outline(legs)
                        if ring is not None:
                            self.assertTrue(build_roads.surface_gate(
                                (build_roads.AREA_JUNCTION, build_roads.AREA_FLAG_CLOSED, ring)))

    def test_a_narrow_arm_does_not_sharpen_the_avenue_corners(self):
        legs = [self.leg(0, 12.0), self.leg(90, 12.0), self.leg(180, 12.0), self.leg(270, 12.0),
                self.leg(225, 4.6)]
        kerbs = [f for f in self.made(legs) if f[0] == build_roads.AREA_KERB]
        def length(line):
            pts = self.metric(line)
            return sum(math.dist(a, b) for a, b in zip(pts, pts[1:]))
        # Угол между двумя проспектами (0° и 90°): дуга радиуса 9 м, а не 2,3.
        wide = max(kerbs, key=lambda f: length(f[2]))
        self.assertGreater(length(wide[2]), 12.0, "угол проспектов скруглён по узкой ноге")

    def test_every_corner_gets_a_kerb_line_with_asphalt_on_the_left(self):
        legs = [self.leg(0, 12.0), self.leg(90, 10.0), self.leg(180, 12.0), self.leg(270, 10.0)]
        made = self.made(legs)
        rings = [f for f in made if f[0] == build_roads.AREA_JUNCTION]
        kerbs = [f for f in made if f[0] == build_roads.AREA_KERB]
        self.assertEqual(len(rings), 1)
        self.assertEqual(len(kerbs), 4)
        ring = rings[0][2]
        for kind, flags, line in kerbs:
            self.assertFalse(flags & build_roads.AREA_FLAG_CLOSED, "бордюр — линия, не площадь")
            self.assertTrue(flags & build_roads.FILLET_MAJOR, "у магистралей бордюр жёлтый")
            # Концы бордюра лежат на контуре узла — кромка лент не рвётся.
            for end in (line[0], line[-1]):
                self.assertLess(min(build_roads.meters_between(end, p) for p in ring), 0.01)
            # Асфальт (центр узла) — слева по ходу линии.
            (ax, ay), (bx, by) = self.metric([line[0], line[-1]])
            self.assertGreater((bx - ax) * (0 - ay) - (by - ay) * (0 - ax), 0)

    def test_corner_with_a_minor_road_gets_a_neutral_kerb(self):
        # Проспект и дворовая улица: у двора кромка не жёлтая — и угол тоже.
        legs = [self.leg(0, 12.0), self.leg(180, 12.0), self.leg(90, 8.0, code=6), self.leg(270, 8.0, code=6)]
        kerbs = [f for f in self.made(legs) if f[0] == build_roads.AREA_KERB]
        self.assertTrue(kerbs)
        self.assertTrue(all(not flags & build_roads.FILLET_MAJOR for _k, flags, _l in kerbs))

    def test_junction_of_one_class_carries_it_mixed_or_ramps_stay_neutral(self):
        # Узел магистрали (торец эстакады) — цвета магистрали (аудит 28.G, №3).
        legs = [self.leg(0, 14.0, code=2), self.leg(180, 14.0, code=2), self.leg(60, 7.0, code=1)]
        rings = [f for f in self.made(legs) if f[0] == build_roads.AREA_JUNCTION]
        self.assertTrue(rings and all(build_roads.junction_class(flags) == 1 for _k, flags, _r in rings))
        self.assertTrue(all(not flags & build_roads.AREA_FLAG_STRIP for _k, flags, _r in rings))
        self.assertTrue(all(build_roads.surface_gate(f) for f in rings))
        # Магистраль с улицей — смешанный: нейтральный, без класса.
        legs = [self.leg(0, 14.0, code=2), self.leg(180, 14.0, code=2), self.leg(90, 8.0, code=6),
                self.leg(270, 8.0, code=6)]
        rings = [f for f in self.made(legs) if f[0] == build_roads.AREA_JUNCTION]
        self.assertTrue(rings and all(build_roads.junction_class(flags) == 0 for _k, flags, _r in rings))
        # Проспект со съездом магистрали: съезд не в счёт — цвета проспекта.
        kx = 111_320 * math.cos(math.radians(self.node[1]))
        ramp = build_roads.Leg(self.node, (self.node[0] + 60 / kx, self.node[1] + 30 / 111_320), 9.0, 2, True)
        legs = [self.leg(0, 7.0, code=4), self.leg(180, 7.0, code=4), self.leg(90, 7.0, code=4), ramp]
        rings = [f for f in self.made(legs) if f[0] == build_roads.AREA_JUNCTION]
        self.assertTrue(rings and all(build_roads.junction_class(flags) == 4 for _k, flags, _r in rings))
        # Узел одних съездов — нейтральный (пятна «2-я Паркентская»).
        self.assertIsNone(build_roads.junction_colour_code([ramp, ramp]))

    def test_cluster_colour_is_shared_and_remembered_for_its_gaps(self):
        # Смешанный узел (магистраль × улица): нейтральный целиком, и
        # перемычка между лентами рядом с ним тоже узнаёт «нейтральный».
        legs = [self.leg(0, 14.0, code=2), self.leg(180, 14.0, code=2), self.leg(90, 8.0, code=4),
                self.leg(270, 8.0, code=4)]
        colours = build_roads.JunctionColours()
        figures = list(build_roads.iter_junctions({build_roads._node_key(self.node): legs}, set(), colours))
        rings = [f for f in figures if f[0] == build_roads.AREA_JUNCTION]
        self.assertTrue(rings and all(build_roads.junction_class(flags) == 0 for _k, flags, _r in rings))
        kx = 111_320 * math.cos(math.radians(self.node[1]))
        self.assertEqual(colours.near((self.node[0] + 10 / kx, self.node[1])), (True, None))
        self.assertEqual(colours.near((self.node[0] + 200 / kx, self.node[1])), (False, None))

    def test_coloured_cluster_next_to_a_mixed_one_turns_neutral(self):
        # Узел одних магистральных лент в 20 м от смешанного узла (магистраль ×
        # улица) — часть того же перекрёстка: нейтральный, без пятна.
        kx = 111_320 * math.cos(math.radians(self.node[1]))
        mixed = [self.leg(0, 14.0, code=2), self.leg(180, 14.0, code=2), self.leg(90, 8.0, code=4),
                 self.leg(270, 8.0, code=4)]
        near = (self.node[0] + 60 / kx, self.node[1])
        trunk = [build_roads.Leg(near, (near[0] + 60 / kx, near[1] + d / 111_320), 12.0, 2)
                 for d in (-20, 0, 20)]
        arms = {build_roads._node_key(self.node): mixed, build_roads._node_key(near): trunk}
        build_roads_near = build_roads.JUNCTION_NEIGHBOUR_METERS
        try:
            build_roads.JUNCTION_NEIGHBOUR_METERS = 70.0
            figures = list(build_roads.iter_junctions(arms, set()))
        finally:
            build_roads.JUNCTION_NEIGHBOUR_METERS = build_roads_near
        rings = [f for f in figures if f[0] == build_roads.AREA_JUNCTION]
        self.assertTrue(rings and all(build_roads.junction_class(flags) == 0 for _k, flags, _r in rings))

    def test_junction_class_round_trip(self):
        flags = build_roads.with_junction_class(build_roads.AREA_FLAG_CLOSED | build_roads.AREA_FLAG_STRIP, 4)
        self.assertEqual(build_roads.junction_class(flags), 4)
        self.assertTrue(flags & build_roads.AREA_FLAG_STRIP)
        self.assertEqual(build_roads.junction_class(build_roads.with_junction_class(1, None)), 0)

    def test_outline_never_dies_at_the_tile_gate(self):
        # Малый контур с дугами после округления до 1e-5° бывал перекручен, и
        # ворота выбрасывали узел целиком — дыра в перекрёстке (18.10.2026).
        # Узел, что построен, обязан пройти ворота.
        for widths in ((4.0, 9.5, 4.0), (6.0, 10.0, 6.0, 10.0), (3.5, 12.0, 3.5, 9.0)):
            for turn in (60, 75, 90, 120):
                legs = [self.leg(i * turn, w) for i, w in enumerate(widths)]
                for figure in self.made(legs):
                    if figure[0] == build_roads.AREA_JUNCTION:
                        self.assertTrue(build_roads.surface_gate(figure), (widths, turn))

    def test_plain_tuples_still_work(self):
        legs = [(self.node, l[1], l[2]) for l in (self.leg(a, 12.0) for a in (0, 90, 180, 270))]
        made = self.made(legs)
        self.assertEqual(sum(1 for f in made if f[0] == build_roads.AREA_JUNCTION), 1)
        self.assertTrue(all(not f[1] & build_roads.FILLET_MAJOR for f in made if f[0] == build_roads.AREA_KERB))



class JunctionOutlineTests(unittest.TestCase):
    """Контур крупного перекрёстка (29.A): одна фигура, без оболочки, бордюр по краю.

    Дурмон йули × Зиёлилар (23.10.2026): две улицы с лентами по 7,8 м — четыре
    узла в 14 м друг от друга, но магистральным был один, и на перекрёстке
    лежали четыре фигуры внахлёст, а бордюр каждой шёл по асфальту соседней.
    """

    centre = (69.3359, 41.3404)

    def p(self, x, y):
        kx = 111_320 * math.cos(math.radians(self.centre[1]))
        return (self.centre[0] + x / kx, self.centre[1] + y / 111_320)

    def xy(self, point):
        kx = 111_320 * math.cos(math.radians(self.centre[1]))
        return ((point[0] - self.centre[0]) * kx, (point[1] - self.centre[1]) * 111_320)

    def crossing(self, half=7.0, width=7.8, code=3, reach=60.0):
        """Две улицы с раздельными лентами: узлы в (±half, ±half)."""
        corners = [(-half, half), (half, half), (half, -half), (-half, -half)]
        arms = {}
        for x, y in corners:
            node = self.p(x, y)
            legs = []
            for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                other = (x + dx * 2 * half, y + dy * 2 * half)
                if other in corners:
                    far, length = build_roads._node_key(self.p(*other)), 2 * half
                else:
                    far, length = build_roads._node_key(self.p(x + dx * reach, y + dy * reach)), reach
                legs.append(build_roads.Leg(node, self.p(x + dx * 5, y + dy * 5), width, code,
                                            far=far, length=length))
            arms[build_roads._node_key(node)] = legs
        for legs in arms.values():
            for leg in legs:
                leg.far_arms = len(arms.get(leg.far, ()))
        return arms

    def test_narrow_divided_crossing_is_one_cluster(self):
        groups = build_roads.cluster_junctions(self.crossing())
        self.assertEqual(len(groups), 1)
        self.assertEqual(len(groups[0]), 16)

    def test_a_yard_next_to_the_crossing_stays_apart(self):
        arms = self.crossing()
        yard = self.p(7.0 + 20.0, -7.0)
        arms[build_roads._node_key(yard)] = [
            build_roads.Leg(yard, self.p(40, -7), 7.8, 3, far=build_roads._node_key(self.p(90, -7)), length=60),
            build_roads.Leg(yard, self.p(20, -7), 7.8, 3, far=build_roads._node_key(self.p(7, -7)), length=20),
            build_roads.Leg(yard, self.p(27, -20), 4.0, 6, far=build_roads._node_key(self.p(27, -60)), length=50)]
        groups = build_roads.cluster_junctions(arms)
        self.assertTrue(any(len(g) == 3 for g in groups), "двор затянуло в перекрёсток")

    def test_union_outline_is_one_ring_with_kerbs_on_its_edge(self):
        legs = build_roads.cluster_junctions(self.crossing())[0]
        kerbs = []
        ring = build_roads.union_outline(legs, kerbs)
        self.assertIsNotNone(ring)
        self.assertIsNone(build_roads.surface_check.defect(build_roads.quantized(ring)))
        self.assertEqual(len(kerbs), 4, "бордюр — по одному на угол квартала")
        shape = [self.xy(q) for q in ring]
        for _major, line in kerbs:
            for q in line:
                x, y = self.xy(q)
                edge = min(build_roads._distance_to_segment((x, y), a, b)
                           for a, b in zip(shape, shape[1:] + shape[:1]))
                self.assertLess(edge, 0.05, "бордюр ушёл с края на асфальт узла")
        # Середина перекрёстка — асфальт (пустота между лентами залита).
        self.assertTrue(build_roads._point_in_ring((0.0, 0.0), shape))
        # Середина и подходы: площадь больше квадрата между внешними кромками.
        self.assertGreater(abs(build_roads._ring_area(shape)), (14 + 7.8) ** 2)

    def test_union_of_overlapping_and_touching_squares(self):
        def sq(x0, y0, x1, y1):
            return ([(x0, y0), (x1, y0), (x1, y1), (x0, y1)], [("side", 0)] * 4)
        outer, holes = build_roads.polygon_union_outline([sq(0, 0, 10, 10), sq(5, 5, 15, 15)])
        self.assertEqual(len(outer), 1)
        self.assertAlmostEqual(build_roads._ring_area([p for p, _l in outer[0]]), 175.0, places=6)
        outer, _ = build_roads.polygon_union_outline([sq(0, 0, 10, 10), sq(10, 0, 20, 10)])
        self.assertEqual(len(outer), 1, "встык — одна фигура")
        self.assertAlmostEqual(build_roads._ring_area([p for p, _l in outer[0]]), 200.0, places=6)
        outer, _ = build_roads.polygon_union_outline([sq(0, 0, 10, 10), sq(2, 2, 4, 4)])
        self.assertAlmostEqual(build_roads._ring_area([p for p, _l in outer[0]]), 100.0, places=6)
        # Кольцо из четырёх лент: пустота в середине — дыра, внешний край один.
        ring = [sq(0, 0, 30, 5), sq(25, 0, 30, 30), sq(0, 25, 30, 30), sq(0, 0, 5, 30)]
        outer, holes = build_roads.polygon_union_outline(ring)
        self.assertEqual((len(outer), len(holes)), (1, 1))
        self.assertAlmostEqual(-build_roads._ring_area([p for p, _l in holes[0]]), 400.0, places=6)

    def chain_arms(self):
        """Четыре примыкания к улице в 10 м через 25 м — цепочка узлов."""
        arms = {}
        keys = [build_roads._node_key(self.p(x, 0)) for x in (0, 25, 50, 75)]
        for i, x in enumerate((0, 25, 50, 75)):
            node = self.p(x, 0)
            east = keys[i + 1] if i < 3 else build_roads._node_key(self.p(200, 0))
            west = keys[i - 1] if i > 0 else build_roads._node_key(self.p(-200, 0))
            arms[keys[i]] = [
                build_roads.Leg(node, self.p(x + 5, 0), 10.0, 3, far=east, length=25 if i < 3 else 125),
                build_roads.Leg(node, self.p(x - 5, 0), 10.0, 3, far=west, length=25 if i > 0 else 200),
                build_roads.Leg(node, self.p(x, 5), 7.0, 4, far=build_roads._node_key(self.p(x, 80)), length=80)]
        for legs in arms.values():
            for leg in legs:
                leg.far_arms = len(arms.get(leg.far, ()))
        return arms

    def test_chain_of_nodes_along_a_street_is_not_one_area(self):
        # Ряд примыканий вдоль улицы — не один перекрёсток: объединением такой
        # кластер не строится (площадь легла бы на всю улицу), а контуры его
        # узлов по отдельности встают встык по середине кусков, не внахлёст.
        arms = self.chain_arms()
        chain = [leg for legs in arms.values() for leg in legs]
        self.assertTrue(build_roads._is_chain(chain))
        self.assertFalse(build_roads._is_chain(build_roads.cluster_junctions(self.crossing())[0]))
        shapes = []
        for legs in arms.values():
            ring = build_roads.union_outline(legs)
            self.assertIsNotNone(ring)
            shapes.append([self.xy(q) for q in ring])
        for i, one in enumerate(shapes):
            for j, other in enumerate(shapes):
                if i == j:
                    continue
                for q in one:
                    if build_roads._point_in_ring(q, other):
                        edge = min(build_roads._distance_to_segment(q, a, b)
                                   for a, b in zip(other, other[1:] + other[:1]))
                        self.assertLess(edge, 0.5, "площади соседних узлов внахлёст")

    def test_chain_without_mouth_outline_is_built_node_by_node(self):
        # Цепочка, у которой не вышел контур по устьям, уходила в оболочку —
        # асфальтовую полосу на всю улицу между узлами без примыканий и
        # бордюров (Х. Джураева, 41.24249, 69.25594; разворот на Абдуллы
        # Кадыри, 41.32157, 69.28098). Теперь — фигура на каждый узел.
        arms = self.chain_arms()
        chain = [leg for legs in arms.values() for leg in legs]
        self.assertIsNone(build_roads._mouth_figure(chain))
        areas = [ring for kind, _flags, ring in build_roads._junction_figures(chain, set())
                 if kind == build_roads.AREA_JUNCTION]
        self.assertEqual(len(areas), len(arms))
        for ring in areas:
            xs = [self.xy(q)[0] for q in ring]
            self.assertLess(max(xs) - min(xs), 25.0, "фигура тянется вдоль улицы через соседний узел")
            self.assertGreater(max(self.xy(q)[1] for q in ring), 6.0, "примыкание не вошло в фигуру")

    def overpass_over_street(self, upper_bridge):
        """Улица 14 м по оси x на земле и узел съезда на эстакаде над ней в 10 м:
        upper_bridge — ноги верхнего узла на мосту (False — торец моста)."""
        key = build_roads._node_key
        low, high = self.p(0, 0), self.p(2, 10)
        arms = {
            key(low): [
                build_roads.Leg(low, self.p(5, 0), 14.0, 3, far=key(self.p(150, 0)), length=150),
                build_roads.Leg(low, self.p(-5, 0), 14.0, 3, far=key(self.p(-150, 0)), length=150),
                build_roads.Leg(low, self.p(0, -5), 7.0, 4, far=key(self.p(0, -90)), length=90)],
            key(high): [
                build_roads.Leg(high, self.p(2, 15), 11.0, 3, bridge=upper_bridge, far=key(self.p(2, 150)), length=140),
                build_roads.Leg(high, self.p(2, 5), 11.0, 3, bridge=upper_bridge, far=key(self.p(2, -150)), length=160),
                build_roads.Leg(high, self.p(7, 12), 4.0, 2, bridge=True, far=key(self.p(80, 40)), length=80)],
        }
        for legs in arms.values():
            for leg in legs:
                leg.far_arms = len(arms.get(leg.far, ()))
        return arms

    def test_overpass_node_is_not_one_junction_with_the_street_below(self):
        # Узел эстакады над перекрёстком на земле в 10 м сводился с ним по
        # расстоянию: площадь узла ложилась поверх моста и резала его
        # (Бабура над Малой кольцевой, 41.26922, 69.26110).
        groups = build_roads.cluster_junctions(self.overpass_over_street(True))
        self.assertEqual(sorted(len(g) for g in groups), [3, 3])

    def test_node_on_the_overpass_puts_no_area_on_the_ground(self):
        # Площадь узла рисуется на земле, под мостами: узел развязки целиком
        # на эстакаде заливал зазор между её настилами (Бабура, 41.26933,
        # 69.26101 — клякса цвета проспекта над Малой кольцевой).
        groups = build_roads.cluster_junctions(self.overpass_over_street(True))
        upper = next(g for g in groups if all(leg.bridge for leg in g))
        self.assertEqual(list(build_roads._junction_figures(upper, set())), [])
        lower = next(g for g in groups if not any(leg.bridge for leg in g))
        self.assertTrue(list(build_roads._junction_figures(lower, set())))

    def test_bridge_end_still_joins_the_junction_on_the_ground(self):
        # Торец моста (ноги и на мосту, и на земле) — на уровне земли.
        arms = self.overpass_over_street(False)
        groups = build_roads.cluster_junctions(arms)
        self.assertEqual([len(g) for g in groups], [6])

    def seam_arms(self, seams):
        """Т-примыкание улицы к проспекту 14 м в (0, 0) плюс стыки (две ноги):
        seams — [(x, y, (дальний x, y), (дальний x, y), ширины)]."""
        key = build_roads._node_key
        node = self.p(0, 0)
        arms = {key(node): [
            build_roads.Leg(node, self.p(5, 0), 14.0, 3, far=key(self.p(150, 0)), length=150),
            build_roads.Leg(node, self.p(-5, 0), 14.0, 3, far=key(self.p(-150, 0)), length=150),
            build_roads.Leg(node, self.p(0, 5), 7.0, 4, far=key(self.p(0, 90)), length=90)]}
        for x, y, one, two, widths in seams:
            at = self.p(x, y)
            arms[key(at)] = [
                build_roads.Leg(at, self.p(x + (one[0] - x) / 10, y + (one[1] - y) / 10), widths[0], 2,
                                far=key(self.p(*one)), length=math.dist((x, y), one)),
                build_roads.Leg(at, self.p(x + (two[0] - x) / 10, y + (two[1] - y) / 10), widths[1], 2,
                                far=key(self.p(*two)), length=math.dist((x, y), two))]
        for legs in arms.values():
            for leg in legs:
                leg.far_arms = len(arms.get(leg.far, ()))
        return arms

    def test_seam_of_a_road_passing_under_stays_out_of_the_junction(self):
        # Стык ленты в тоннеле под перекрёстком (в 12 м, со сменой ширины)
        # сводился с ним по близости, и площадь узла ложилась на тоннель
        # (Айбек над Малой кольцевой, 41.2913, 69.2843).
        arms = self.seam_arms([(3, 12, (-200, -80), (200, 100), (16.0, 11.0))])
        self.assertEqual(sorted(len(g) for g in build_roads.cluster_junctions(arms)), [2, 3])

    def test_plain_seam_on_the_avenue_does_not_stretch_the_junction(self):
        # Стык ленты проспекта в 25 м за перекрёстком без смены ширины тянул
        # площадь узла вдоль проспекта до себя (ТКАД у Охангарабо, 41.2454, 69.3439).
        arms = self.seam_arms([(25, -1, (0, 0), (150, 0), (14.0, 14.0))])
        groups = build_roads.cluster_junctions(arms)
        self.assertEqual(sorted(len(g) for g in groups), [2, 3])

    def test_seam_between_two_nodes_of_the_junction_belongs_to_it(self):
        # Стык на куске между двумя узлами одного перекрёстка — его часть.
        key = build_roads._node_key
        arms = self.crossing(half=12.0, width=10.0)
        a, b = self.p(-12, 12), self.p(12, 12)
        mid = self.p(0, 12)
        for at, other in ((a, b), (b, a)):
            for leg in arms[key(at)]:
                if leg.far == key(other):
                    leg.far, leg.length = key(mid), 12.0
        arms[key(mid)] = [build_roads.Leg(mid, self.p(5, 12), 10.0, 3, far=key(b), length=12.0),
                          build_roads.Leg(mid, self.p(-5, 12), 10.0, 3, far=key(a), length=12.0)]
        groups = build_roads.cluster_junctions(arms)
        self.assertEqual([len(g) for g in groups], [18])

    def test_nodes_in_cells_one_above_the_other_are_compared(self):
        # Узел в клетке сетки над соседом и западнее его не сравнивался с ним
        # вовсе (порядок индексов), и половины одного перекрёстка ложились
        # двумя фигурами внахлёст.
        cell = build_roads.JUNCTION_CLUSTER_METERS / build_roads.LAT_METERS
        lat = (int(41.3404 / cell) + 1) * cell
        lon = (int(69.336 / cell) + 0.5) * cell
        low = (lon + 3e-5, lat - 2e-5)
        high = (lon - 3e-5, lat + 1.5e-4)
        key = build_roads._node_key

        def legs(at, other):
            return [build_roads.Leg(at, (at[0] + 1e-4, at[1]), 12.0, 3, far=key((at[0] + 2e-3, at[1])), length=160),
                    build_roads.Leg(at, (at[0] - 1e-4, at[1]), 12.0, 3, far=key((at[0] - 2e-3, at[1])), length=160),
                    build_roads.Leg(at, other, 8.0, 3, far=key(other), length=30)]
        arms = {key(low): legs(low, high), key(high): legs(high, low)}
        self.assertLess(build_roads.meters_between(low, high), build_roads.JUNCTION_CLUSTER_METERS)
        self.assertEqual([len(g) for g in build_roads.cluster_junctions(arms)], [6])

    def oblique_node(self, at, extra):
        """Узел на проспекте 14 м (запад–восток) и узкие ноги extra: [(курс°, ширина)]."""
        legs = [build_roads.Leg(at, (at[0] + 1e-4, at[1]), 14.0, 3),
                build_roads.Leg(at, (at[0] - 1e-4, at[1]), 14.0, 3)]
        for heading, width in extra:
            rad = math.radians(heading)
            legs.append(build_roads.Leg(at, (at[0] + 1e-4 * math.cos(rad) / math.cos(math.radians(at[1])),
                                             at[1] + 1e-4 * math.sin(rad)), width, 4))
        return legs

    def test_oblique_narrow_cross_street_is_a_crossing_not_a_slip(self):
        # Улица 7 м под 40° к проспекту уходит от узла в обе стороны: обе её
        # ноги острым углом к проспекту и уже его, но это перекрёсток — его
        # узлы-близнецы должны сводиться (23.10.2026, четыре фигуры внахлёст).
        crossing = self.oblique_node(self.p(0, 0), [(40, 7.0), (220, 7.0)])
        self.assertFalse(build_roads._is_slip_merge(crossing))
        self.assertTrue(build_roads._is_crossing_node(crossing))
        slip = self.oblique_node(self.p(0, 0), [(30, 4.0)])
        self.assertTrue(build_roads._is_slip_merge(slip))
        self.assertFalse(build_roads._is_crossing_node(slip))

    def test_oblique_crossing_twins_are_linked(self):
        # Две ленты проспекта в 10 м друг от друга, косая улица соединяет их
        # куском 15 м — узлы одного перекрёстка.
        key = build_roads._node_key
        rad = math.radians(40)
        a, b = self.p(0, 0), self.p(15 * math.cos(rad), 15 * math.sin(rad))
        one = self.oblique_node(a, [(40, 7.0), (220, 7.0)])
        two = self.oblique_node(b, [(40, 7.0), (220, 7.0)])
        for leg in one + two:
            leg.far, leg.length = key((leg[1][0] * 2 - leg[0][0], leg[1][1] * 2 - leg[0][1])), 150
        one[2].far, one[2].length = key(b), 15
        two[3].far, two[3].length = key(a), 15
        spots = [(key(a), one), (key(b), two)]
        self.assertEqual(build_roads._twin_links(spots), [(0, 1)])

    def nose_hole(self, far_label, near_label=("side", 2)):
        """Пустота-полоса 5 × 30 м вдоль x от 10 до 40 м от центра узла: края —
        стороны лент 0 и 1 вдоль неё, концы — метки far_label и near_label."""
        arms = [{"d": (1.0, 0.0)}, {"d": (1.0, 0.0)}, {"d": (0.0, 1.0)}, {"d": (0.0, 1.0)}]
        hole = [((10, 2.5), ("side", 0)), ((25, 2.5), ("side", 0)), ((40, 2.5), far_label),
                ((40, -2.5), ("side", 1)), ((25, -2.5), ("side", 1)), ((10, -2.5), near_label)]
        return hole, arms

    def test_median_nose_is_closed_by_a_fill_at_its_far_end(self):
        for fill in (("mouth-bridge",), ("bridge",)):
            hole, arms = self.nose_hole(fill)
            self.assertTrue(build_roads._median_nose(hole, arms))

    def test_strip_locked_by_a_u_turn_is_not_a_nose(self):
        # Каратош: на дальнем конце полосы — лента разворота поперёк. Заливка
        # щели у ближнего конца не делает её носом.
        hole, arms = self.nose_hole(("side", 3), near_label=("bridge",))
        self.assertFalse(build_roads._median_nose(hole, arms))
        hole, arms = self.nose_hole(("side", 3), near_label=("mouth-bridge",))
        self.assertFalse(build_roads._median_nose(hole, arms))

    def test_mouth_of_staggered_carriageways_runs_across_the_street(self):
        # Узлы двух лент проспекта вразбег вдоль улицы (на 8 м): устье,
        # отложенное от каждого узла, шло косо через обе ленты и
        # разделительную (Навои × Рашидов, 41.3188, 69.2712).
        key = build_roads._node_key
        north, south = self.p(0, 15), self.p(8, -15)

        def leg(at, dx, dy, width, code=3):
            return build_roads.Leg(at, (at[0] + dx * 1e-4, at[1] + dy * 1e-4), width, code,
                                   far=key((at[0] + dx * 2e-3, at[1] + dy * 2e-3)), length=150)
        legs = [leg(north, 1, 0, 8.0), leg(north, -1, 0, 8.0), leg(north, 0, 1, 9.0),
                leg(south, 1, 0, 8.0), leg(south, -1, 0, 8.0), leg(south, 0, -1, 9.0)]
        ring = build_roads.mouth_outline(legs)
        self.assertIsNotNone(ring)
        pts = [self.xy(q) for q in ring]
        # Восточное устье: вершины восточнее обоих узлов лежат на одной вертикали.
        east = sorted(x for x, _y in pts if x > 10.0)
        self.assertTrue(east)
        tip = [x for x in east if x > east[-1] - 0.5]
        self.assertGreaterEqual(len(tip), 2, "устье лент разной длины — косая кромка")

    def median_locked_by_a_u_turn(self, apart):
        """Две ленты проспекта (оси в apart м) от перекрёстка с улицей до
        разворота в 50 м западнее: разделительная между ними заперта."""
        nodes = {(x, y): self.p(x, y) for x in (0, -50) for y in (apart / 2, -apart / 2)}
        key = {xy: build_roads._node_key(p) for xy, p in nodes.items()}
        arms = defaultdict(list)

        def leg(at, towards, width, far_xy=None, code=3):
            x, y = at
            tx, ty = towards
            length = math.hypot(tx - x, ty - y)
            far = key.get(far_xy) if far_xy else build_roads._node_key(self.p(tx, ty))
            step = 5 / max(length, 1e-9)
            arms[key[at]].append(build_roads.Leg(nodes[at], self.p(x + (tx - x) * step, y + (ty - y) * step),
                                                 width, code, far=far, length=length))

        for y in (apart / 2, -apart / 2):
            leg((0, y), (-50, y), 7.0, (-50, y))
            leg((-50, y), (0, y), 7.0, (0, y))
            leg((0, y), (80, y), 7.0)
            leg((-50, y), (-130, y), 7.0)
        leg((0, apart / 2), (0, -apart / 2), 7.0, (0, -apart / 2), code=4)
        leg((0, -apart / 2), (0, apart / 2), 7.0, (0, apart / 2), code=4)
        leg((0, apart / 2), (0, 80), 7.0, code=4)
        leg((0, -apart / 2), (0, -80), 7.0, code=4)
        leg((-50, apart / 2), (-50, -apart / 2), 4.0, (-50, -apart / 2), code=4)
        leg((-50, -apart / 2), (-50, apart / 2), 4.0, (-50, apart / 2), code=4)
        return [l for legs in arms.values() for l in legs]

    def test_median_locked_by_a_u_turn_is_not_paved(self):
        # Каратош у Бунёдкора: разделительная между лентами, запертая
        # разворотом, заливалась асфальтом на всю длину.
        report = {}
        self.assertIsNone(build_roads.union_outline(self.median_locked_by_a_u_turn(11.0), [], report))
        self.assertTrue(report.get("hole"))
        # Щель в полметра между почти касающимися лентами — не газон.
        self.assertIsNotNone(build_roads.union_outline(self.median_locked_by_a_u_turn(7.5), []))

    def test_notch_is_closed_and_block_corner_kept(self):
        # Щель разделительной 3 × 30 м, заходящая в площадь, закрывается
        # прямой; угол квартала (L) остаётся углом.
        # Обход против часовой; щель шириной 3 м врезается сверху на 28 м.
        notched = [(0, 0), (40, 0), (40, 40), (21.5, 40), (21.5, 12), (18.5, 12), (18.5, 40), (0, 40)]
        closed = build_roads._close_notches([(q, ("side", 0)) for q in notched])
        area = abs(build_roads._ring_area([q for q, _l in closed]))
        self.assertAlmostEqual(area, 1600.0, delta=1.0)
        corner = [(0, 0), (40, 0), (40, 10), (10, 10), (10, 40), (0, 40)]
        kept = build_roads._close_notches([(q, ("side", 0)) for q in corner])
        self.assertAlmostEqual(abs(build_roads._ring_area([q for q, _l in kept])),
                               abs(build_roads._ring_area(corner)), delta=0.01)

    def test_step_on_a_straight_edge_is_smoothed(self):
        # Уступ 1,5 м на прямом краю (Навои × Рашидов, юго-запад) — край
        # идёт наискось; угол квартала остаётся.
        stepped = [(0, 0), (40, 0), (40, 20), (22, 20), (22, 21.5), (0, 21.5)]
        smooth = build_roads._smooth_steps([(q, ("side", 0)) for q in stepped])
        self.assertEqual(len(smooth), 5)
        corner = [(0, 0), (40, 0), (40, 10), (10, 10), (10, 40), (0, 40)]
        self.assertEqual(len(build_roads._smooth_steps([(q, ("side", 0)) for q in corner])), 6)

    def test_polygon_difference_cuts_a_strip(self):
        strip = [(0, 0), (30, 0), (30, 4), (0, 4)]
        cut = build_roads.polygon_difference(strip, [[(10, -5), (15, -5), (15, 10), (10, 10)]])
        self.assertEqual(sorted(round(build_roads._ring_area(r)) for r in cut), [40, 60])
        self.assertEqual(build_roads.polygon_difference(strip, [[(-1, -1), (31, -1), (31, 5), (-1, 5)]]), [])
        self.assertEqual(build_roads.polygon_difference(strip, [[(40, 0), (50, 0), (50, 4), (40, 4)]]), [strip])

    def test_ramp_only_node_does_not_grey_the_trunk(self):
        # Перемычка разворота (одни узкие съезды) фигуры не даёт — и не красит
        # соседний узел магистрали в серый (D001, 41.24111, 69.16677).
        trunk = self.p(0, 0)
        ramp = self.p(0, 20)
        arms = {
            build_roads._node_key(trunk): [
                build_roads.Leg(trunk, self.p(30, 0), 11.1, 2), build_roads.Leg(trunk, self.p(-30, 0), 11.1, 2),
                build_roads.Leg(trunk, self.p(0, 10), 3.8, 2, True)],
            build_roads._node_key(ramp): [
                build_roads.Leg(ramp, self.p(0, 10), 3.8, 2, True), build_roads.Leg(ramp, self.p(10, 30), 3.8, 2, True),
                build_roads.Leg(ramp, self.p(-10, 30), 3.8, 2, True)]}
        rings = [f for f in build_roads.iter_junctions(arms, set()) if f[0] == build_roads.AREA_JUNCTION]
        self.assertTrue(rings)
        self.assertTrue(all(build_roads.junction_class(flags) == 2 for _k, flags, _r in rings))


class MedianOpeningTests(unittest.TestCase):
    """Разрыв разделительной на развороте — асфальт от оси до оси (18.10.2026).

    Связка разворота наискосок не попадала узлами на обе кромки сразу, и между
    носами разделительной оставалась щель фона; лента у разворота бывает уже
    своей улицы, и заливка по кромке широкой оставляла клин.
    """

    gap = 20 / 111_320.0

    def street(self, points, name="Проспект", oneway=True, width=11.0, code=3):
        flags = build_roads.FLAG_ONEWAY if oneway else 0
        return ((code, flags, points, name, width, True), [])

    def pair(self):
        south = [(69.25 + i * 0.002, 41.30) for i in range(6)]
        north = [(69.25 + (5 - i) * 0.002, 41.30 + self.gap) for i in range(6)]
        return [self.street(south), self.street(north)]

    def test_u_turn_link_opens_the_median_with_asphalt(self):
        link = self.street([(69.255, 41.30), (69.2552, 41.30 + self.gap)], name="", oneway=False, width=4.0)
        made = build_roads.build_medians(self.pair() + [link])
        fills = [r for k, f, r in made if k == build_roads.AREA_JUNCTION]
        self.assertTrue(fills, "разрыв разделительной без асфальта — щель фона")
        lats = [p[1] for ring in fills for p in ring]
        # От оси до оси: заливка дотягивается до осей обеих лент.
        self.assertLess(min(lats), 41.30 + 0.5 / 111_320)
        self.assertGreater(max(lats), 41.30 + self.gap - 0.5 / 111_320)
        lons = [p[0] for ring in fills for p in ring]
        self.assertTrue(min(lons) < 69.2551 < max(lons), "заливка мимо разворота")

    def test_narrow_strip_gets_a_nose_without_a_staircase(self):
        # Полукруг из шести точек на 2,5 м квантование тайла (≈1 м) складывало
        # лесенкой; на узкой полосе точек носа меньше, на широкой — полный.
        def nose(width):
            k = 111_320 * math.cos(math.radians(41.30))
            a, b = (69.25, 41.30), (69.25, 41.30 + width / 111_320)
            back = 25 / k
            return build_roads._nose(a, b, (a[0] - back, a[1]), (b[0] - back, b[1]))
        self.assertLessEqual(len(nose(2.5)), 2)
        self.assertEqual(len(nose(12.0)), build_roads.MEDIAN_NOSE_STEPS - 1)

    def test_turn_pocket_along_the_median_is_not_filled(self):
        # Карман поворота идёт ВДОЛЬ разделительной: там тонкая разделительная,
        # а не асфальт поперёк.
        mid = 41.30 + self.gap / 2
        pocket = self.street([(69.253, mid), (69.257, mid)], name="", oneway=True, width=3.5)
        made = build_roads.build_medians(self.pair() + [pocket])
        self.assertFalse([r for k, f, r in made if k == build_roads.AREA_JUNCTION])


class IslandTests(unittest.TestCase):
    """Островок на съезде — грань графа, слишком маленькая для квартала.

    Считать его отдельно не надо: он уже находится там же, где кварталы, и
    отбрасывается порогом площади. Граница ведётся по СОСТАВУ дорог, а не
    только по площади: дворовая петля той же площади — это двор.
    """

    def triangle(self, side_meters, cls=3):
        step = side_meters / 111_320.0
        a = (69.25, 41.30)
        b = (69.25 + step, 41.30)
        c = (69.25 + step / 2, 41.30 + step)
        return [(cls, 0, [a, b], ""), (cls, 0, [b, c], ""), (cls, 0, [c, a], "")]

    def test_small_gore_becomes_an_island(self):
        made = build_roads.build_islands(self.triangle(30))
        self.assertEqual(len(made), 1)
        self.assertEqual(made[0][0], build_roads.AREA_MEDIAN)
        self.assertTrue(made[0][1] & build_roads.AREA_FLAG_CLOSED)

    def test_a_city_block_is_not_an_island(self):
        # Квартал начинается там, где островок кончается.
        self.assertEqual(build_roads.build_islands(self.triangle(200)), [])

    def test_a_yard_loop_is_not_an_island(self):
        # Та же площадь, но дворовые проезды: это двор, и красить его
        # асфальтовым бордюром было бы враньём.
        self.assertEqual(build_roads.build_islands(self.triangle(30, cls=7)), [])

    def test_dust_is_not_an_island(self):
        self.assertEqual(build_roads.build_islands(self.triangle(3)), [])

    def test_blocks_still_come_out_as_blocks(self):
        made = build_roads.build_blocks(self.triangle(200))
        self.assertTrue(made)
        self.assertEqual(made[0][0], build_roads.AREA_BLOCK)

    def test_record_stays_three_long(self):
        for record in build_roads.build_islands(self.triangle(30)):
            self.assertEqual(len(record), 3)


class JunctionShapeTests(unittest.TestCase):
    """Перекрёсток закрыт целиком, но не заливает двор.

    Обе беды измерены, а не оценены на глаз. Дыра — непокрытая точка,
    окружённая асфальтом с трёх сторон: их было у 32 % перекрёстков, стало у
    13 %. Разлив — площадь оболочки против квадрата самой широкой дороги:
    находились кластеры в 55 раз больше ожидаемого.
    """

    def arms(self, spec):
        node = (69.25, 41.30)
        return {build_roads._node_key(node): [(node, towards, width)
                                              for towards, width in spec]}

    def test_hull_reaches_into_the_approaches(self):
        # Оболочка выпуклая, её рёбра — прямые хорды. Построенная по кромкам
        # ровно в узле, она срезает углы внутрь полотна.
        arms = self.arms([((69.26, 41.30), 14.0), ((69.24, 41.30), 14.0),
                          ((69.25, 41.31), 14.0)])
        ring = build_roads.build_junctions(arms)[0][2]
        span = max(build_roads.meters_between((69.25, 41.30), p) for p in ring)
        self.assertGreater(span, 14.0, "оболочка не зашла на подходы")

    def test_oversized_cluster_falls_apart(self):
        # Лучше шов, чем двор, залитый асфальтом.
        far = {}
        for step in range(4):
            node = (69.25 + step * 0.0003, 41.30)
            far[build_roads._node_key(node)] = [
                (node, (node[0] + 0.02, node[1]), 10.0),
                (node, (node[0] - 0.02, node[1]), 10.0),
                (node, (node[0], node[1] + 0.02), 10.0)]
        made = build_roads.build_junctions(far)
        self.assertTrue(made)
        for _kind, _flags, ring in made:
            area = abs(build_roads.signed_area_meters(ring))
            self.assertLessEqual(area, 10.0 ** 2 * build_roads.JUNCTION_MAX_AREA,
                                 "оболочка залила больше, чем перекрёсток")

    def test_straight_joint_needs_no_patch(self):
        # Обе соседние вершины смотрят НАРУЖУ от узла: у сквозной ленты угол
        # между ними ноль, а не развёрнутый. Первая версия сравнивала со 180°
        # и объявляла изломом каждый прямой стык.
        node = (69.25, 41.30)
        self.assertFalse(build_roads._seam_needs_patch(
            [(node, (69.26, 41.30), 14.0), (node, (69.24, 41.30), 14.0)]))

    def test_bent_joint_gets_a_patch(self):
        node = (69.25, 41.30)
        self.assertTrue(build_roads._seam_needs_patch(
            [(node, (69.26, 41.30), 14.0), (node, (69.25, 41.31), 14.0)]))

    def test_step_in_width_gets_a_patch(self):
        node = (69.25, 41.30)
        self.assertTrue(build_roads._seam_needs_patch(
            [(node, (69.26, 41.30), 20.0), (node, (69.24, 41.30), 7.0)]))


class OsmiumGeometryTests(unittest.TestCase):
    """Разбор обязан понимать то, что пишет НАСТОЯЩИЙ osmium.

    Замерено на боевом экстракте, 300 тысяч записей: колец из многоугольников
    38 755, замкнутых линий 37 761, линий без кольца-двойника — 2, колец без
    линии-двойника — 946. Последние и терялись целиком: это площади-отношения,
    большие парки и озёра с островами, у которых своей линии нет.

    Замкнутое кольцо приезжает ДВАЖДЫ: многоугольником и линией с совпавшими
    концами. Класть в тайл надо одно.
    """

    def feature(self, props, geometry):
        return json.dumps({"type": "Feature", "properties": props,
                           "geometry": geometry})

    def ring(self, lat, lon, size):
        return [[lon, lat], [lon + size, lat], [lon + size, lat + size],
                [lon, lat + size], [lon, lat]]

    def write(self, lines):
        handle = tempfile.NamedTemporaryFile("w", suffix=".geojsonl",
                                             delete=False, encoding="utf-8")
        handle.write("\n".join(lines))
        handle.close()
        self.addCleanup(os.unlink, handle.name)
        return handle.name

    def test_multipolygon_is_a_closed_area(self):
        path = self.write([self.feature(
            {"leisure": "park"},
            {"type": "MultiPolygon", "coordinates": [[self.ring(41.3, 69.25, 0.003)]]})])
        areas = build_roads.collect_areas(path, 0)
        self.assertEqual(len(areas), 1, "площадь osmium потерялась при разборе")
        self.assertEqual(areas[0][0], build_roads.AREA_GREEN)
        self.assertEqual(areas[0][1], build_roads.AREA_FLAG_CLOSED,
                         "парк приехал контуром вместо заливки")

    def test_the_line_twin_of_an_area_is_dropped(self):
        # То же кольцо, что и выше, но вторым телом — линией.
        path = self.write([
            self.feature({"leisure": "park"},
                         {"type": "MultiPolygon",
                          "coordinates": [[self.ring(41.3, 69.25, 0.003)]]}),
            self.feature({"leisure": "park"},
                         {"type": "LineString",
                          "coordinates": self.ring(41.3, 69.25, 0.003)}),
        ])
        self.assertEqual(len(build_roads.collect_areas(path, 0)), 1,
                         "площадь легла в тайл дважды")

    def test_an_open_line_still_travels(self):
        # Арык и рельсы — настоящие линии, у них двойника нет.
        path = self.write([self.feature(
            {"waterway": "canal"},
            {"type": "LineString", "coordinates": [[69.25, 41.30], [69.26, 41.31]]})])
        areas = build_roads.collect_areas(path, 0)
        self.assertEqual(len(areas), 1)
        self.assertEqual(areas[0][1], 0, "линия приехала замкнутой")

    def test_every_ring_of_a_multipolygon_arrives(self):
        path = self.write([self.feature(
            {"natural": "water"},
            {"type": "MultiPolygon",
             "coordinates": [[self.ring(41.30, 69.25, 0.003)],
                             [self.ring(41.32, 69.28, 0.003)]]})])
        self.assertEqual(len(build_roads.collect_areas(path, 0)), 2)

    def test_a_hole_does_not_become_an_area(self):
        # Пруд внутри парка рисуется своим объектом набора воды поверх зелени;
        # в записи тайла лежит ОДНО кольцо.
        outer = self.ring(41.30, 69.25, 0.01)
        inner = self.ring(41.303, 69.253, 0.002)
        path = self.write([self.feature(
            {"leisure": "park"},
            {"type": "MultiPolygon", "coordinates": [[outer, inner]]})])
        areas = build_roads.collect_areas(path, 0)
        self.assertEqual(len(areas), 1, "дырка приехала отдельной площадью")


class PlaceSetTests(unittest.TestCase):
    """Названия населённых пунктов — свой набор, а не обстановка.

    Обстановка живёт на ближнем плане и посажена на дорогу; название города
    нужно ровно там, где дорог уже не видно. До этого набора дальний план
    оставался картой без адресов: сеть есть, а где Чирчик и где Ангрен —
    неизвестно.
    """

    def feature(self, props, geometry):
        return json.dumps({"type": "Feature", "properties": props,
                           "geometry": geometry})

    def write(self, lines):
        handle = tempfile.NamedTemporaryFile("w", suffix=".geojsonl",
                                             delete=False, encoding="utf-8")
        handle.write("\n".join(lines))
        handle.close()
        self.addCleanup(os.unlink, handle.name)
        return handle.name

    def test_a_city_node_becomes_a_record_with_a_name(self):
        path = self.write([self.feature(
            {"place": "city", "name": "Toshkent"},
            {"type": "Point", "coordinates": [69.24, 41.31]})])
        places = build_roads.collect_places(path)
        self.assertEqual(len(places), 1)
        rank, flags, points, name = places[0]
        self.assertEqual(rank, 1)
        self.assertEqual(name, "Toshkent")
        self.assertEqual(points, [(69.24, 41.31)])

    def test_a_place_drawn_as_a_boundary_gets_its_middle(self):
        # Город в OSM бывает и узлом, и границей. Центр нам неизвестен,
        # середина рамки — честный ответ на «где примерно».
        ring = [[69.2, 41.3], [69.4, 41.3], [69.4, 41.4], [69.2, 41.4], [69.2, 41.3]]
        path = self.write([self.feature(
            {"place": "town", "name": "Chirchiq"},
            {"type": "MultiPolygon", "coordinates": [[ring]]})])
        places = build_roads.collect_places(path)
        self.assertEqual(len(places), 1)
        self.assertEqual(places[0][2], [(69.3, 41.35)])

    def test_a_place_without_a_name_is_not_a_place(self):
        # Подписывать нечем, а точка без подписи на схеме не нужна: там и так
        # есть дороги.
        path = self.write([self.feature(
            {"place": "village"},
            {"type": "Point", "coordinates": [69.24, 41.31]})])
        self.assertEqual(build_roads.collect_places(path), [])

    def test_unknown_kinds_are_skipped(self):
        path = self.write([self.feature(
            {"place": "ocean", "name": "Аральское"},
            {"type": "Point", "coordinates": [59.0, 45.0]})])
        self.assertEqual(build_roads.collect_places(path), [])

    def test_places_travel_in_their_own_set(self):
        road = (3, 0, [(69.25, 41.300), (69.25, 41.302)], "")
        places = [(1, 0, [(69.251, 41.301)], "Toshkent")]
        with tempfile.TemporaryDirectory() as work:
            build_roads.write_tiles([road], work, places=places)
            names = os.listdir(work)
            own = [n for n in names if n.endswith("_n.json")]
            self.assertTrue(own, "набор мест не написан")
            with open(os.path.join(work, own[0]), encoding="utf-8") as handle:
                rows = json.load(handle)["roads"]
            self.assertEqual(len(rows), 1)
            self.assertEqual(rows[0][0], 1, "ранг не доехал")
            self.assertEqual(rows[0][3], "Toshkent", "имя не доехало")
            self.assertLessEqual(len(rows[0]), 4,
                                 "пятый элемент убивает тайл у старых сборок")

    def test_no_places_no_file(self):
        road = (3, 0, [(69.25, 41.300), (69.25, 41.302)], "")
        with tempfile.TemporaryDirectory() as work:
            build_roads.write_tiles([road], work)
            self.assertFalse([n for n in os.listdir(work) if n.endswith("_n.json")])


class ClipToTileTests(unittest.TestCase):
    """Крупная местность режется ПО ТАЙЛУ, а не возится целиком.

    Правило «дубль на границе дешевле склейки на клиенте» верно для улицы с
    десятком вершин и неверно для озера с двенадцатью тысячами. Замерено на
    боевом экстракте: 2,4 миллиона копий вершин у крупных колец страны, из них
    1,3 миллиона — у одного Хайдаркуля (12 734 вершины × 103 тайла). Тайл у
    берега вёз 180 КБ контура, которого на нём не видно.
    """

    BOX = (41.30, 69.25, 41.35, 69.30)      # юг, запад, север, восток

    def ring(self, south, west, north, east, step=0.001):
        """Прямоугольное кольцо с частыми вершинами — «крупный» объект."""
        out = []
        lon = west
        while lon < east:
            out.append((lon, south)); lon += step
        lat = south
        while lat < north:
            out.append((east, lat)); lat += step
        lon = east
        while lon > west:
            out.append((lon, north)); lon -= step
        lat = north
        while lat > south:
            out.append((west, lat)); lat -= step
        out.append(out[0])
        return out

    def test_a_lake_bigger_than_the_tile_is_cut_down(self):
        huge = self.ring(41.0, 69.0, 41.6, 69.6)
        cut = build_roads.clip_ring(huge, self.BOX, 0.025)
        self.assertTrue(cut, "кольцо исчезло целиком")
        self.assertLess(len(cut), len(huge) // 4,
                        "обрезка не уменьшила кольцо")
        for lon, lat in cut:
            self.assertGreaterEqual(lat, self.BOX[0] - 0.026)
            self.assertLessEqual(lat, self.BOX[2] + 0.026)
            self.assertGreaterEqual(lon, self.BOX[1] - 0.026)
            self.assertLessEqual(lon, self.BOX[3] + 0.026)

    def test_the_ring_stays_closed(self):
        cut = build_roads.clip_ring(self.ring(41.0, 69.0, 41.6, 69.6),
                                    self.BOX, 0.025)
        self.assertEqual(cut[0], cut[-1], "кольцо перестало быть кольцом")

    def test_a_small_pond_survives_untouched(self):
        pond = [(69.27, 41.31), (69.272, 41.31), (69.272, 41.312),
                (69.27, 41.312), (69.27, 41.31)]
        self.assertEqual(build_roads.clip_ring(pond, self.BOX, 0.025), pond)

    def test_a_ring_outside_the_tile_disappears(self):
        far = [(60.0, 30.0), (60.1, 30.0), (60.1, 30.1), (60.0, 30.0)]
        self.assertEqual(build_roads.clip_ring(far, self.BOX, 0.025), [])

    def test_a_river_returns_in_pieces(self):
        # Река входит в тайл, выходит и возвращается — склеивать куски нельзя,
        # получилась бы хорда через чужую землю.
        river = [(69.20, 41.32), (69.28, 41.32), (69.40, 41.32),
                 (69.40, 41.33), (69.28, 41.33), (69.20, 41.33)]
        pieces = build_roads.clip_line(river, self.BOX, 0.0)
        self.assertEqual(len(pieces), 2, "река склеилась в одну ломаную")
        for piece in pieces:
            for lon, lat in piece:
                self.assertLessEqual(lon, self.BOX[3] + 1e-9)
                self.assertGreaterEqual(lon, self.BOX[1] - 1e-9)

    def test_tiles_get_only_their_own_share(self):
        lake = (build_roads.AREA_WATER, build_roads.AREA_FLAG_CLOSED,
                self.ring(41.0, 69.0, 41.6, 69.6))
        road = (3, 0, [(69.25, 41.300), (69.25, 41.302)], "")
        with tempfile.TemporaryDirectory() as work:
            build_roads.write_tiles([road], work, areas=[lake])
            water = [n for n in os.listdir(work) if n.endswith("_w.json")]
            self.assertGreater(len(water), 4, "озеро легло в один тайл?")
            whole = len(lake[2])
            for name in water:
                with open(os.path.join(work, name), encoding="utf-8") as handle:
                    rows = json.load(handle)["roads"]
                points = sum(len(row[2]) // 2 for row in rows)
                self.assertLess(points, whole // 3,
                                f"{name} везёт почти всё озеро целиком")


class KerbRoundingTests(unittest.TestCase):
    """Въезд в перекрёсток скруглён бордюром, а не срезан углом.

    Оболочка кромок даёт правильную площадь, но с острыми углами. В жизни угол
    между двумя улицами скруглён, и именно это отличает нарисованный
    перекрёсток от настоящего сильнее всего остального.

    Радиус не выдуман: половина ширины самой узкой ноги узла, в пределах от
    двух до десяти метров. Больше — скругление съело бы проезжую часть.
    """

    def square(self, half=0.0002, lat=41.31, lon=69.28):
        return [(lon - half, lat - half), (lon + half, lat - half),
                (lon + half, lat + half), (lon - half, lat + half),
                (lon - half, lat - half)]

    def scale(self):
        return math.cos(math.radians(41.31))

    def test_corners_lose_their_points(self):
        sharp = self.square()
        soft = build_roads.round_corners(sharp, 6.0, self.scale())
        self.assertGreater(len(soft), len(sharp), "вершин не прибавилось")
        for corner in sharp[:-1]:
            self.assertNotIn(corner, soft, "угол остался острым")

    def test_the_shape_stays_inside_the_hull(self):
        sharp = self.square()
        soft = build_roads.round_corners(sharp, 6.0, self.scale())
        lons = [p[0] for p in sharp]
        lats = [p[1] for p in sharp]
        for lon, lat in soft:
            self.assertGreaterEqual(lon, min(lons) - 1e-9)
            self.assertLessEqual(lon, max(lons) + 1e-9)
            self.assertGreaterEqual(lat, min(lats) - 1e-9)
            self.assertLessEqual(lat, max(lats) + 1e-9)

    def test_the_middle_is_still_covered(self):
        # Перекрёсток обязан остаться перекрёстком: скругление режет углы, а не
        # площадь под узлом.
        soft = build_roads.round_corners(self.square(), 6.0, self.scale())
        area = abs(build_roads.signed_area_meters(soft))
        whole = abs(build_roads.signed_area_meters(self.square()))
        self.assertGreater(area, whole * 0.7, "скругление съело перекрёсток")

    def test_a_straight_corner_is_left_alone(self):
        # Почти прямая линия углом не является — скруглять там нечего.
        line = [(69.28, 41.31), (69.281, 41.3100005), (69.282, 41.31),
                (69.281, 41.315), (69.28, 41.31)]
        soft = build_roads.round_corners(line, 6.0, self.scale())
        self.assertIn((69.281, 41.3100005), soft,
                      "прямой участок разрезали на дугу")

    def test_the_ring_stays_closed(self):
        soft = build_roads.round_corners(self.square(), 6.0, self.scale())
        self.assertEqual(soft[0], soft[-1])

    def test_the_radius_never_eats_the_carriageway(self):
        # Половина ширины самой узкой ноги, в пределах.
        node = (69.28, 41.31)
        legs_wide = [(node, (69.29, 41.31), 20.0), (node, (69.27, 41.31), 20.0)]
        legs_yard = [(node, (69.29, 41.31), 20.0), (node, (69.28, 41.32), 4.0)]
        self.assertEqual(build_roads.kerb_radius(legs_wide),
                         build_roads.KERB_RADIUS_MAX)
        self.assertEqual(build_roads.kerb_radius(legs_yard), 2.0)

    def test_the_curve_is_close_enough_to_a_real_arc(self):
        # Дуга приближается параболой. Проверяем ЧИСЛОМ, что отклонение
        # меньше допуска упрощения (4 м), а не «на глаз».
        radius = build_roads.KERB_RADIUS_MAX
        corner = (69.28, 41.31)
        scale = self.scale()
        step = 0.0004
        ring = [corner,
                (corner[0] + step / scale, corner[1]),
                (corner[0] + step / scale, corner[1] + step),
                (corner[0], corner[1] + step),
                corner]
        soft = build_roads.round_corners(ring, radius, scale)
        # Прямой угол: центр дуги смещён от угла на R*(√2−1)+R по биссектрисе.
        centre = (corner[0] + radius / 111_320.0 / scale,
                  corner[1] + radius / 111_320.0)
        worst = 0.0
        for lon, lat in soft:
            gap = math.hypot((lon - centre[0]) * scale * 111_320.0,
                             (lat - centre[1]) * 111_320.0)
            if gap < radius * 2:
                worst = max(worst, abs(gap - radius))
        self.assertLess(worst, 4.0,
                        f"парабола отошла от дуги на {worst:.2f} м")


class HouseGeometryTests(unittest.TestCase):
    """Дома тоже приезжают MultiPolygon — и тоже терялись целиком.

    Проверка `type != "Polygon"` стояла в двух местах: в collect_areas и в
    stream_houses. Первую починили, вторая осталась, и на боевом экстракте
    100 % домов — MultiPolygon: все 1 653 195 домов страны выбрасывались
    молча. В отчёте сборки строки «дома:» просто не было.
    """

    def house(self, lat, lon, size=0.0003, shape="MultiPolygon", levels=None):
        ring = [[lon, lat], [lon + size, lat], [lon + size, lat + size],
                [lon, lat + size], [lon, lat]]
        body = [[ring]] if shape == "MultiPolygon" else [ring]
        props = {"building": "yes"}
        if levels is not None:
            props["building:levels"] = str(levels)
        return json.dumps({"type": "Feature", "properties": props,
                           "geometry": {"type": shape, "coordinates": body}})

    def write(self, lines):
        handle = tempfile.NamedTemporaryFile("w", suffix=".geojsonl",
                                             delete=False, encoding="utf-8")
        handle.write("\n".join(lines))
        handle.close()
        self.addCleanup(os.unlink, handle.name)
        return handle.name

    def test_a_multipolygon_house_reaches_the_tile(self):
        path = self.write([self.house(41.31, 69.28)])
        with tempfile.TemporaryDirectory() as work:
            index = build_roads.stream_houses(path, work, 0.05)
            self.assertTrue(index, "дом потерялся при разборе")
            names = [n for n in os.listdir(work) if n.endswith("_h.json")]
            self.assertTrue(names, "файла набора домов нет")

    def test_a_plain_polygon_still_works(self):
        # Старый вид геометрии никуда не делся: экспорт могут поменять.
        path = self.write([self.house(41.31, 69.28, shape="Polygon")])
        with tempfile.TemporaryDirectory() as work:
            self.assertTrue(build_roads.stream_houses(path, work, 0.05))

    def test_levels_survive_the_new_path(self):
        path = self.write([self.house(41.31, 69.28, levels=9)])
        with tempfile.TemporaryDirectory() as work:
            build_roads.stream_houses(path, work, 0.05)
            name = [n for n in os.listdir(work) if n.endswith("_h.json")][0]
            with open(os.path.join(work, name), encoding="utf-8") as handle:
                rows = json.load(handle)["roads"]
            flags = rows[0][1]
            levels = (flags >> build_roads.HOUSE_LEVELS_SHIFT)
            self.assertEqual(levels, 9, "этажность потерялась")

    def test_a_line_is_not_a_house(self):
        # Забор и второе тело того же контура — не дом.
        line = json.dumps({"type": "Feature", "properties": {"building": "yes"},
                           "geometry": {"type": "LineString",
                                        "coordinates": [[69.28, 41.31],
                                                        [69.281, 41.311]]}})
        path = self.write([line])
        with tempfile.TemporaryDirectory() as work:
            self.assertEqual(build_roads.stream_houses(path, work, 0.05), {})


class JunctionIndexTests(unittest.TestCase):
    """Проверка «стоим ли в перекрёстке» шла линейно по всем узлам страны.

    Звалась она на каждый двадцатипятиметровый шаг каждой разделительной
    полосы. Замерено профайлером на живой сборке: процесс просидел в
    `_at_junction` четыре часа сорок шесть минут при ста процентах ЦП и НУЛЕ
    записей на диск. Арифметика сходится: узлов сотни тысяч, шагов десятки
    тысяч, произведение — десятки миллиардов расстояний.

    Тот же приём, что когда-то спас склейку кусков: клетки вместо перебора.
    """

    def spots(self, count, radius=20.0):
        return [((69.20 + i * 0.002, 41.30 + (i % 17) * 0.002), radius)
                for i in range(count)]

    def test_the_answer_is_the_same_as_the_plain_scan(self):
        spots = self.spots(400)
        index = build_roads.junction_index(spots)
        # Пробуем и попадания, и промахи, и края клеток.
        probes = [(69.20, 41.30), (69.2001, 41.3001), (69.5, 41.5),
                  (69.26, 41.31), (69.2 + 0.002 * 33, 41.30 + 0.002 * 16)]
        for point in probes:
            self.assertEqual(build_roads._at_junction(point, index),
                             build_roads._at_junction(point, spots),
                             f"клетки разошлись со сплошным перебором на {point}")

    def test_a_node_just_outside_the_radius_is_not_a_junction(self):
        node = (69.20, 41.30)
        index = build_roads.junction_index([(node, 20.0)])
        far = (69.20 + 30.0 / (111_320 * 0.75), 41.30)
        self.assertFalse(build_roads._at_junction(far, index))

    def test_a_node_in_the_next_cell_is_still_found(self):
        # Узел за границей клетки, но в пределах радиуса: соседние клетки
        # обходим именно ради этого случая.
        cell = build_roads.JUNCTION_CELL_METERS / build_roads.LAT_METERS
        node = (69.20 + cell * 0.999, 41.30)
        index = build_roads.junction_index([(node, 30.0)])
        point = (69.20 + cell * 1.0001, 41.30)
        self.assertTrue(build_roads._at_junction(point, index),
                        "узел за границей клетки потерялся")

    def test_the_index_is_much_cheaper(self):
        import time
        spots = self.spots(20_000)
        index = build_roads.junction_index(spots)
        probes = [(69.20 + i * 0.001, 41.31) for i in range(200)]
        start = time.time()
        for point in probes:
            build_roads._at_junction(point, index)
        fast = time.time() - start
        start = time.time()
        for point in probes[:20]:
            build_roads._at_junction(point, spots)
        slow = (time.time() - start) * 10
        self.assertLess(fast * 5, slow,
                        f"клетки не дали выигрыша: {fast:.3f} против {slow:.3f}")


class OrphanRingTests(unittest.TestCase):
    """Замкнутая линия без многоугольника-двойника — единственное тело объекта.

    Осторожность «замкнутая линия это второе тело площади» верна для 37 757
    записей из 37 759 — и неверна для двух. Ворота публикации поймали ровно
    этот случай: из тайла 2615_4994 пропал пруд, у которого был только
    линейный вид. Гейт сработал как задумано, а правило пришлось уточнить.
    """

    def feature(self, props, geometry):
        return json.dumps({"type": "Feature", "properties": props,
                           "geometry": geometry})

    def write(self, lines):
        handle = tempfile.NamedTemporaryFile("w", suffix=".geojsonl",
                                             delete=False, encoding="utf-8")
        handle.write("\n".join(lines))
        handle.close()
        self.addCleanup(os.unlink, handle.name)
        return handle.name

    def ring(self, lat=41.31, lon=69.28, size=0.003):
        return [[lon, lat], [lon + size, lat], [lon + size, lat + size],
                [lon, lat + size], [lon, lat]]

    def test_a_closed_line_without_a_twin_survives(self):
        path = self.write([self.feature(
            {"natural": "water"},
            {"type": "LineString", "coordinates": self.ring()})])
        areas = build_roads.collect_areas(path, 0)
        self.assertEqual(len(areas), 1, "объект без двойника потерялся")
        self.assertEqual(areas[0][1], build_roads.AREA_FLAG_CLOSED,
                         "одинокая замкнутая линия приехала незамкнутой")

    def test_a_twin_is_still_dropped(self):
        ring = self.ring()
        path = self.write([
            self.feature({"natural": "water"},
                         {"type": "MultiPolygon", "coordinates": [[ring]]}),
            self.feature({"natural": "water"},
                         {"type": "LineString", "coordinates": ring}),
        ])
        self.assertEqual(len(build_roads.collect_areas(path, 0)), 1,
                         "площадь легла в тайл дважды")

    def test_the_signature_tells_twins_from_strangers(self):
        one = self.ring()
        other = self.ring(lat=41.40)
        self.assertEqual(build_roads._ring_signature(one),
                         build_roads._ring_signature(list(one)))
        self.assertNotEqual(build_roads._ring_signature(one),
                            build_roads._ring_signature(other))

    def test_an_open_line_is_untouched(self):
        path = self.write([self.feature(
            {"waterway": "canal"},
            {"type": "LineString", "coordinates": [[69.25, 41.30], [69.26, 41.31]]})])
        areas = build_roads.collect_areas(path, 0)
        self.assertEqual(len(areas), 1)
        self.assertEqual(areas[0][1], 0, "арык приехал замкнутым")


class SimplifyToleranceTests(unittest.TestCase):
    """Допуск упрощения виден на экране, поэтому у него есть потолок.

    Замерено на 400 улицах центра: при четырёх метрах отклонение от настоящей
    оси — медиана 2,4 м, худшее 4,0. На виде вблизи (100 метров на высоту
    экрана) метр это восемь пунктов: улица уезжала на двадцать пунктов при
    ширине полотна около шестидесяти, и полотно, построенное по этой же оси,
    повторяло зигзаг краями. Это и есть «ломаные дороги».
    """

    def test_the_tolerance_stays_under_a_metre_and_a_half(self):
        self.assertLessEqual(build_roads.SIMPLIFY_METERS, 1.5,
                             "подробный допуск снова огрубили — дороги сломаются")

    def test_the_far_network_stays_coarse(self):
        # Костяк района — другое дело: там метр не виден, а вес виден.
        self.assertGreater(build_roads.FAR_SIMPLIFY_METERS,
                           build_roads.SIMPLIFY_METERS * 4,
                           "костяк стал не грубее подробной сети — он и не нужен")

    def test_a_straight_street_keeps_its_shape(self):
        # Прямая с мелкой рябью обязана остаться прямой.
        line = [(69.28 + i * 0.0001, 41.31 + (0.000004 if i % 2 else 0))
                for i in range(40)]
        kept = build_roads.simplify(line, build_roads.SIMPLIFY_METERS / 111_320.0)
        self.assertLess(len(kept), 8, "рябь не убралась")

    def test_a_real_curve_survives(self):
        # Дуга поворота: её вершины несут форму, и терять их нельзя.
        import math
        arc = [(69.28 + 0.0006 * math.cos(t / 12), 41.31 + 0.0006 * math.sin(t / 12))
               for t in range(20)]
        kept = build_roads.simplify(arc, build_roads.SIMPLIFY_METERS / 111_320.0)
        self.assertGreaterEqual(len(kept), 6, "поворот срезали в хорду")


class VenueTests(unittest.TestCase):
    """Заведения для поиска: АЗС, парковки, мойки — своя клетка «v»."""

    def write(self, features):
        handle = tempfile.NamedTemporaryFile("w", suffix=".geojsonl", delete=False, encoding="utf-8")
        for feature in features:
            handle.write("\x1e" + json.dumps(feature, ensure_ascii=False) + "\n")
        handle.close()
        self.addCleanup(os.remove, handle.name)
        return handle.name

    @staticmethod
    def point(lon, lat, **tags):
        return {"type": "Feature", "geometry": {"type": "Point", "coordinates": [lon, lat]},
                "properties": tags}

    def test_kinds_are_a_contract(self):
        self.assertEqual(build_roads.venue_kind({"amenity": "fuel"}), 1)
        self.assertEqual(build_roads.venue_kind({"amenity": "parking"}), 2)
        self.assertEqual(build_roads.venue_kind({"shop": "tyres"}), 5)
        self.assertEqual(build_roads.venue_kind({"amenity": "cafe"}), 7)
        self.assertIsNone(build_roads.venue_kind({"amenity": "bench"}))

    def test_gas_stations_are_their_own_kinds(self):
        # Метан и пропан — отдельно от бензина: по метке и по названию.
        self.assertEqual(build_roads.venue_kind({"amenity": "fuel", "fuel:cng": "yes"}), build_roads.VENUE_CNG)
        self.assertEqual(build_roads.venue_kind({"amenity": "fuel", "fuel:lpg": "yes"}), build_roads.VENUE_LPG)
        self.assertEqual(build_roads.venue_kind({"amenity": "fuel", "name": "АГНКС Метан"}), build_roads.VENUE_CNG)
        self.assertEqual(build_roads.venue_kind({"amenity": "fuel", "name:uz": "Propan gaz"}), build_roads.VENUE_LPG)
        # Бензин с метаном на одной станции — метан: его ищут отдельно.
        self.assertEqual(build_roads.venue_kind({"amenity": "fuel", "fuel:cng": "yes", "fuel:octane_95": "yes"}),
                         build_roads.VENUE_CNG)
        self.assertEqual(build_roads.venue_kind({"amenity": "fuel", "name": "Uzbekneftegaz"}), 1)
        # Коды не пересекаются: 1–13 заведения, 14 метро, 15 место, 16–23 ориентиры (7.3 + мечети).
        codes = {c for c, _, _ in build_roads.VENUE_KINDS} | {build_roads.VENUE_CNG, build_roads.VENUE_LPG,
                                                               build_roads.VENUE_METRO, build_roads.VENUE_PLACE,
                                                               build_roads.VENUE_STATION, build_roads.VENUE_AIRPORT}
        self.assertEqual(sorted(codes), list(range(1, 24)))

    def test_russian_name_first_then_name_then_brand(self):
        path = self.write([
            self.point(69.25, 41.30, amenity="fuel", name="Uzbekneftegaz", **{"name:ru": "Узбекнефтегаз"}),
            self.point(69.26, 41.30, amenity="fuel", brand="Lukoil"),
            self.point(69.27, 41.30, amenity="parking"),
            self.point(69.28, 41.30, amenity="bench", name="лавка"),
        ])
        rows = build_roads.collect_venues(path)
        self.assertEqual([(r[0], r[1]) for r in rows],
                         [(1, "Узбекнефтегаз"), (1, "Lukoil"), (2, "")])

    def test_point_and_outline_of_one_station_are_one_record(self):
        rows = [(1, "Lukoil", 69.25, 41.30), (1, "Lukoil", 69.25005, 41.30002), (1, "Lukoil", 69.30, 41.30)]
        cells = build_roads.venues_by_cell(rows)
        self.assertEqual(sum(len(c["venues"]) for c in cells.values()), 2)

    def test_cells_are_deterministic_and_keyed_like_addresses(self):
        rows = [(2, "", 69.27, 41.31), (1, "A", 69.25, 41.30)]
        a = build_roads.venues_by_cell(rows)
        b = build_roads.venues_by_cell(list(reversed(rows)))
        self.assertEqual(json.dumps(a, sort_keys=True), json.dumps(b, sort_keys=True))
        self.assertEqual(list(a), [build_roads.address_key(41.30, 69.25)])
        self.assertEqual(a[build_roads.address_key(41.30, 69.25)]["venues"][0], [1, "A", 4130000, 6925000])

    def test_written_and_signed_by_the_same_index(self):
        work = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, work)
        road = (4, 0, [(69.25, 41.30), (69.26, 41.30)], "")
        venues = build_roads.venues_by_cell([(1, "A", 69.25, 41.30)])
        _index, index_v2 = build_roads.write_tiles([road], work, venues=venues)
        key = build_roads.address_key(41.30, 69.25) + "_v"
        self.assertIn(key, index_v2)
        with open(os.path.join(work, f"road2_{key}.json"), "rb") as handle:
            blob = handle.read()
        self.assertEqual(index_v2[key]["sha256"], hashlib.sha256(blob).hexdigest())


class LargeJunctionContourTests(unittest.TestCase):
    """32C: контуры крупных узлов на вырезках настоящих перекрёстков
    (fixtures/junctions_32c.json — дороги OSM после generalise и правок
    вокруг Дормона, Муминова, Навои × Рашидов и узла в 19 ног). Меры —
    те же, что у road_metrics: внахлёст глубже метра, зубец острее 40° на
    рёбрах от 2 м, выемка от 3 м², бордюр по асфальту подхода."""

    @classmethod
    def setUpClass(cls):
        path = os.path.join(os.path.dirname(os.path.abspath(__file__)), "fixtures", "junctions_32c.json")
        with open(path, encoding="utf-8") as handle:
            cls.fixture = json.load(handle)["spots"]
        cls.built = {}

    def build(self, name):
        if name not in self.built:
            spot = self.fixture[name]
            roads = [(r[0], r[1], [tuple(p) for p in r[2]], r[3]) for r in spot["roads"]]
            chains = build_roads.street_chains(roads)
            arms = build_roads.junction_arms(chains)
            figures = list(build_roads.iter_junctions(arms))
            self.built[name] = (spot["centre"], chains, arms, figures)
        return self.built[name]

    @staticmethod
    def local(ring, origin):
        kx = build_roads.LAT_METERS * math.cos(math.radians(origin[1]))
        return [((p[0] - origin[0]) * kx, (p[1] - origin[1]) * build_roads.LAT_METERS) for p in ring]

    def areas_near(self, name, metres=60.0):
        (lat, lon), _chains, _arms, figures = self.build(name)
        return [f[2] for f in figures if f[0] == build_roads.AREA_JUNCTION and not f[1] & build_roads.AREA_FLAG_STRIP
                and any(build_roads.meters_between(p, (lon, lat)) < metres for p in f[2])]

    def test_giant_node_is_not_a_pile_of_overlapping_pieces(self):
        # Узел в 19 ног (Ташкент, 41.3261, 69.19355): пустота разделительной
        # не даёт контура объединением, и узел строился фигурами по узлам —
        # пять кусков внахлёст, рваный край. Слитые — без нахлёста.
        rings = self.areas_near("giant_19")
        self.assertLessEqual(len(rings), 3)
        origin = rings[0][0]
        shapes = [self.local(r, origin) for r in rings]
        for i, ring in enumerate(shapes):
            for j, other in enumerate(shapes):
                if i == j:
                    continue
                deep = [q for q in ring if build_roads._point_in_ring(q, other)
                        and min(build_roads._distance_to_segment(q, a, b)
                                for a, b in zip(other, other[1:] + other[:1])) > 1.0]
                self.assertEqual(deep, [], f"фигура {i} лежит на фигуре {j} внахлёст")

    def test_outlines_have_no_teeth_and_no_notches_on_the_tile_grid(self):
        # Выемки — у площадей объединением и слитых; у контура по устьям
        # (Дормон, Муминова) карман между подходами — настоящий угол
        # квартала, его мера тоже считает, но заливать его нельзя.
        notched = ("navoi_rashidov", "giant_19")
        for name in ("dormon", "muminova", "navoi_rashidov", "giant_19"):
            for ring in self.areas_near(name):
                grid = build_roads.quantized(ring)
                pts = self.local(grid, grid[0])
                if build_roads._ring_area(pts) < 0:
                    pts = pts[::-1]
                n = len(pts)
                for k in range(n):
                    a, b, c = pts[k - 1], pts[k], pts[(k + 1) % n]
                    u = (a[0] - b[0], a[1] - b[1])
                    v = (c[0] - b[0], c[1] - b[1])
                    lu, lv = math.hypot(*u), math.hypot(*v)
                    if lu < 2.0 or lv < 2.0:
                        continue
                    angle = math.degrees(math.acos(max(-1.0, min(1.0, (u[0] * v[0] + u[1] * v[1]) / (lu * lv)))))
                    self.assertGreaterEqual(angle, 40.0, f"{name}: зубец {angle:.0f}° у {grid[k]}")
                if name not in notched:
                    continue
                closed = build_roads._close_notches([(q, ("side", 0)) for q in pts])
                gain = abs(build_roads._ring_area([q for q, _l in closed])) - abs(build_roads._ring_area(pts))
                self.assertLess(gain, 3.0, f"{name}: выемка {gain:.1f} м² на краю")

    def test_large_areas_carry_a_kerb(self):
        for name in ("dormon", "muminova", "navoi_rashidov", "giant_19"):
            _centre, _chains, _arms, figures = self.build(name)
            kerbs = [f[2] for f in figures if f[0] == build_roads.AREA_KERB]
            for ring in self.areas_near(name):
                pts = self.local(ring, ring[0])
                if abs(build_roads._ring_area(pts)) < 300:
                    continue
                near = any(min(build_roads._distance_to_segment(q, a, b)
                               for line in kerbs for a, b in zip(self.local(line, ring[0]),
                                                                 self.local(line, ring[0])[1:])) < 2.0
                           for q in pts)
                self.assertTrue(near, f"{name}: крупная площадь без бордюра")

    def test_kerb_never_runs_over_the_asphalt_of_an_approach(self):
        # Навои × Рашидов, юго-запад: съезд-дуга к Рашидова заходит в узел
        # прямым подходом, край узла шёл по его полотну, и бордюр ложился
        # поперёк ленты изломом; у северной ленты Навои — вдоль по асфальту.
        (lat, lon), _chains, arms, figures = self.build("navoi_rashidov")
        legs = [leg for key, found in arms.items() for leg in found
                if build_roads.meters_between(found[0][0], (lon, lat)) < 80]
        ribbons = build_roads._leg_ribbons(legs)
        kerbs = [f[2] for f in figures if f[0] == build_roads.AREA_KERB
                 and any(build_roads.meters_between(p, (lon, lat)) < 80 for p in f[2])]
        self.assertTrue(kerbs)
        for line in kerbs:
            self.assertEqual(build_roads.kerb_off_ribbons(line, ribbons), [line],
                             "кусок бордюра лежит на полотне подхода")

    def test_median_widening_at_the_junction_is_an_island_not_a_line(self):
        # Муминова у Дормона: зазор между лентами в среднем уже 2,5 м, но у
        # узла раздаётся до 3–6 м. Целиком линией — по бокам линии и за её
        # носом щель фона до самого узла. Теперь там полоса (остров).
        (lat, lon), chains, arms, _figures = self.build("dormon")
        outlined = set()
        list(build_roads.iter_junctions(arms, outlined))
        stops = build_roads.junction_index(build_roads.median_stops(arms, chains, outlined))
        made = build_roads.build_medians(chains, stops)
        muminov = (41.3407, 69.3363)   # лат, лон: у северо-восточного устья
        strips = [ring for kind, _f, ring in made if kind == build_roads.AREA_MEDIAN
                  and any(build_roads.meters_between(p, (muminov[1], muminov[0])) < 15 for p in ring)]
        self.assertTrue(strips, "у узла раздавшийся зазор остался линией")
        lines = [line for kind, _f, line in made if kind == build_roads.AREA_DIVIDER]
        self.assertTrue(lines, "узкая часть дальше от узла — по-прежнему линия")

    def test_tunnel_seams_stay_out_of_the_junction_above(self):
        # Стыки Малой кольцевой в тоннеле под Айбеком (41.2913, 69.2843)
        # сводились с перекрёстком над ними: площадь узла ложилась на тоннель,
        # а разобранный узел сыпал осколками и зебрами посреди площади.
        _centre, _chains, arms, _figures = self.build("oybek_tunnel")
        for legs in build_roads.cluster_junctions(arms):
            names = {getattr(leg, "name", "") for leg in legs}
            self.assertFalse(len(legs) >= 3 and {"Oybek ko'chasi", "Kichik Halqa yo'li"} <= names,
                             "узел над тоннелем свёлся со стыком в тоннеле")

    def test_junction_does_not_run_along_the_ring_road_to_a_seam(self):
        # ТКАД у Охангарабо (41.2454, 69.3439): стык ленты в 20–25 м за
        # перекрёстком тянул площадь узла вдоль кольцевой через разделительную.
        (lat, lon), _chains, _arms, figures = self.build("tkad_oxangrabo")
        kx = build_roads.LAT_METERS * math.cos(math.radians(lat))
        ux, uy = math.cos(math.radians(20)), math.sin(math.radians(20))
        rings = [f[2] for f in figures if f[0] == build_roads.AREA_JUNCTION
                 and build_roads._point_in_ring((lon, lat), f[2])]
        self.assertTrue(rings)
        for ring in rings:
            along = [(p[0] - lon) * kx * ux + (p[1] - lat) * build_roads.LAT_METERS * uy for p in ring]
            self.assertLess(max(along), 12.0, "площадь узла дотянулась до стыка за перекрёстком")

    def test_slip_merges_are_not_twins_of_the_crossing(self):
        # Нурафшон × Карасарай (41.3417, 69.2420): узлы вливания правоповоротных
        # съездов в Карасарай в 25–30 м от центра сводились с перекрёстком как
        # «близнецы», и площадь узла тянулась вдоль Карасарая, срезая хордой
        # островки между съездами и перекрёстком.
        (lat, lon), _chains, _arms, figures = self.build("nurafshon_qorasaroy")
        rings = [f[2] for f in figures if f[0] == build_roads.AREA_JUNCTION
                 and build_roads._point_in_ring((lon, lat), f[2])]
        self.assertEqual(len(rings), 1)
        north = [(p[1] - lat) * build_roads.LAT_METERS for p in rings[0]]
        self.assertLess(max(map(abs, north)), 26.0, "площадь узла ушла вдоль Карасарая к съездам")

    def test_median_noses_do_not_break_up_a_large_junction(self):
        # Мирзо Улугбек × Паркент (41.3169, 69.3164): носы разделительных
        # между лентами подходов, закрытые общим устьем, считались запертой
        # полосой — объединение лент отказывало, и узел строился кусками по
        # узлам со щелями между ними.
        _centre, _chains, arms, _figures = self.build("ulugbek_parkent")
        big = max(build_roads.cluster_junctions(arms), key=len)
        report = {}
        self.assertIsNotNone(build_roads.union_outline(big, [], report))
        self.assertNotIn("hole", report)


class JunctionMergeTests(unittest.TestCase):
    """Слияние площадей узла внахлёст (32C)."""

    @staticmethod
    def square(x0, y0, size):
        lat0, kx = 41.3, build_roads.LAT_METERS * math.cos(math.radians(41.3))
        pts = [(x0, y0), (x0 + size, y0), (x0 + size, y0 + size), (x0, y0 + size)]
        return [(69.25 + x / kx, lat0 + y / build_roads.LAT_METERS) for x, y in pts]

    def test_overlapping_areas_become_one_ring(self):
        merged = build_roads.merge_junction_rings(self.square(0, 0, 20), self.square(15, 5, 20))
        self.assertIsNotNone(merged)
        lat0 = 41.3
        kx = build_roads.LAT_METERS * math.cos(math.radians(lat0))
        area = abs(build_roads._ring_area([((p[0] - 69.25) * kx, (p[1] - lat0) * build_roads.LAT_METERS)
                                           for p in merged]))
        self.assertGreater(area, 700)          # 400 + 400 − 75 общих
        self.assertLess(area, 800)

    def test_touching_or_apart_areas_stay_apart(self):
        self.assertIsNone(build_roads.merge_junction_rings(self.square(0, 0, 20), self.square(30, 0, 20)))

    def test_ring_around_land_is_not_merged(self):
        # Две площади, вместе обнимающие квартал, — пустота: слияния нет.
        u = [self.square(0, 0, 40)[0], self.square(0, 0, 40)[1]]
        c_shape = [(0, 0), (40, 0), (40, 10), (10, 10), (10, 30), (40, 30), (40, 40), (0, 40)]
        back = [(30, 5), (50, 5), (50, 35), (30, 35), (30, 32), (45, 32), (45, 8), (30, 8)]
        lat0, kx = 41.3, build_roads.LAT_METERS * math.cos(math.radians(41.3))

        def geo(pts):
            return [(69.25 + x / kx, lat0 + y / build_roads.LAT_METERS) for x, y in pts]
        self.assertTrue(u)
        self.assertIsNone(build_roads.merge_junction_rings(geo(c_shape), geo(back)))

    def test_merger_keeps_colours_apart_and_order(self):
        merger = build_roads.JunctionMerger()
        closed = build_roads.AREA_FLAG_CLOSED
        coloured = build_roads.with_junction_class(closed, 2)
        merger.add((build_roads.AREA_JUNCTION, closed, self.square(0, 0, 20)))
        merger.add((build_roads.AREA_KERB, 0, self.square(0, 0, 20)[:2]))
        merger.add((build_roads.AREA_JUNCTION, closed, self.square(15, 5, 20)))
        merger.add((build_roads.AREA_JUNCTION, coloured, self.square(10, 10, 20)))
        out = list(merger.flush(None))
        kinds = [(f[0], f[1]) for f in out]
        self.assertEqual(kinds, [(build_roads.AREA_JUNCTION, closed), (build_roads.AREA_KERB, 0),
                                 (build_roads.AREA_JUNCTION, coloured)])

    def area(self, ring):
        kx = build_roads.LAT_METERS * math.cos(math.radians(41.3))
        return abs(build_roads._ring_area([((p[0] - 69.25) * kx, (p[1] - 41.3) * build_roads.LAT_METERS)
                                           for p in ring]))

    def common(self, one, two):
        kx = build_roads.LAT_METERS * math.cos(math.radians(41.3))

        def xy(ring):
            pts = [((p[0] - 69.25) * kx, (p[1] - 41.3) * build_roads.LAT_METERS) for p in ring]
            return pts if build_roads._ring_area(pts) > 0 else pts[::-1]
        return sum(abs(build_roads._ring_area(piece)) for piece in build_roads.polygon_intersection(xy(one), xy(two)))

    def test_different_colours_lie_edge_to_edge(self):
        # 40C: цветной узел у нейтрального лежал внахлёст — не сливался из-за
        # цвета и не срезался. Теперь нахлёст снимается с цветного.
        merger = build_roads.JunctionMerger()
        closed = build_roads.AREA_FLAG_CLOSED
        coloured = build_roads.with_junction_class(closed, 3)
        merger.add((build_roads.AREA_JUNCTION, closed, self.square(0, 0, 20)), cluster=1)
        merger.add((build_roads.AREA_JUNCTION, coloured, self.square(10, 3, 20)), cluster=2)
        out = list(merger.flush(None))
        self.assertEqual([f[1] for f in out], [closed, coloured])
        self.assertAlmostEqual(self.area(out[0][2]), 400, delta=1)
        self.assertAlmostEqual(self.area(out[1][2]), 400 - 170, delta=8)
        self.assertLess(self.common(out[0][2], out[1][2]), 1.0)

    def test_crossroads_and_one_street_area_do_not_overlap(self):
        # Беруни × Фаробий (40C): разворот вдоль одной улицы лежал на
        # перекрёстке — правило имён не давало ни слить, ни срезать.
        merger = build_roads.JunctionMerger()
        closed = build_roads.AREA_FLAG_CLOSED
        merger.add((build_roads.AREA_JUNCTION, closed, self.square(0, 0, 30)), frozenset({"a", "b"}), cluster=1)
        merger.add((build_roads.AREA_JUNCTION, closed, self.square(25, 5, 20)), frozenset({"a"}), cluster=2)
        out = list(merger.flush(None))
        self.assertEqual(len(out), 2)
        self.assertAlmostEqual(self.area(out[0][2]), 900, delta=1, msg="перекрёсток не тронут")
        self.assertLess(self.common(out[0][2], out[1][2]), 1.0)

    def test_area_inside_another_is_dropped(self):
        self.assertEqual(build_roads.trim_junction_ring(self.square(5, 5, 5), self.square(0, 0, 20)), [])
        merger = build_roads.JunctionMerger()
        coloured = build_roads.with_junction_class(build_roads.AREA_FLAG_CLOSED, 3)
        merger.add((build_roads.AREA_JUNCTION, build_roads.AREA_FLAG_CLOSED, self.square(0, 0, 20)), cluster=1)
        merger.add((build_roads.AREA_JUNCTION, coloured, self.square(5, 5, 5)), cluster=2)
        self.assertEqual(len(list(merger.flush(None))), 1)

    def test_shallow_notch_is_closed_and_deep_slit_kept(self):
        kx = build_roads.LAT_METERS * math.cos(math.radians(41.3))

        def geo(pts):
            return [(69.25 + x / kx, 41.3 + y / build_roads.LAT_METERS) for x, y in pts]
        # Ступенька 6 м шириной и 4 м глубиной на нижнем краю квадрата 40 м.
        step = geo([(0, 0), (17, 0), (17, 4), (23, 4), (23, 0), (40, 0), (40, 40), (0, 40)])
        closed = build_roads.notchless_ring(step)
        # Кольцо — на сетке тайла (1e-5°): площадь плавает на доли метра по краю.
        self.assertAlmostEqual(self.area(step), 1576, delta=1)
        self.assertAlmostEqual(self.area(closed), 1600, delta=15)
        self.assertGreater(self.area(closed) - self.area(step), 20)
        # Щель 6 м шириной и 25 м глубиной — островок между лентами: остаётся.
        slit = geo([(0, 0), (17, 0), (17, 25), (23, 25), (23, 0), (40, 0), (40, 40), (0, 40)])
        self.assertIs(build_roads.notchless_ring(slit), slit)

    def test_junction_core_is_cut_by_the_junction_area(self):
        rings = build_roads.JunctionRings()
        rings.add(self.square(0, 0, 20))
        pieces = rings.outside(self.square(15, 0, 10))
        self.assertEqual(len(pieces), 1)
        self.assertAlmostEqual(self.area(pieces[0]), 50, delta=3)
        apart = self.square(40, 0, 10)
        self.assertEqual(rings.outside(apart), [apart])

    def test_blunt_teeth_cuts_a_needle(self):
        ring = [((0.0, 0.0), ("side", 0)), ((30.0, 0.0), ("side", 0)), ((30.0, 30.0), ("side", 0)),
                ((15.0, 30.0), ("side", 0)), ((0.0, 60.0), ("side", 0)), ((5.0, 30.0), ("side", 0)),
                ((0.0, 30.0), ("side", 0))]
        out = build_roads._blunt_teeth(ring)
        self.assertNotIn((0.0, 60.0), [p for p, _l in out])
        self.assertEqual(len(out), len(ring) + 1)

    def test_hull_fallback_gets_a_kerb_off_the_approaches(self):
        node = (69.25, 41.30)
        legs = [build_roads.Leg(node, (69.26, 41.30), 10.0, 3), build_roads.Leg(node, (69.24, 41.30), 10.0, 3),
                build_roads.Leg(node, (69.25, 41.31), 10.0, 3)]
        kx = build_roads.LAT_METERS * math.cos(math.radians(41.30))
        ring = [(node[0] + x / kx, node[1] + y / build_roads.LAT_METERS)
                for x, y in ((-12, -8), (12, -8), (12, 8), (-12, 8))]
        kind, _flags, line = build_roads._hull_kerb(legs, ring)
        self.assertEqual(kind, build_roads.AREA_KERB)
        pieces = build_roads.kerb_off_ribbons(line, build_roads._leg_ribbons(legs))
        self.assertTrue(pieces)
        # Южная кромка (по земле) остаётся целиком, устья на лентах — нет.
        south = [(round((p[0] - node[0]) * kx), round((p[1] - node[1]) * build_roads.LAT_METERS))
                 for piece in pieces for p in piece]
        self.assertIn((-12, -8), south)
        self.assertIn((12, -8), south)
        for piece in pieces:
            for p in piece:
                y = (p[1] - node[1]) * build_roads.LAT_METERS
                x = (p[0] - node[0]) * kx
                self.assertFalse(abs(y) < 5.0 - 0.8 and abs(x) > 0.5, "бордюр поперёк устья подхода")

    def test_oblique_crossing_on_curved_street_is_not_slip_merge(self):
        # Сквозная улица с плавным изгибом 25° (0° и 155°) и косая поперечная (20° и 175°):
        # лучи поперечной лежат в разных секторах сквозной — это перекрёсток, не вливание съезда.
        node = (69.25, 41.30)
        kx = build_roads.LAT_METERS * math.cos(math.radians(41.30))
        def leg(deg, width):
            rad = math.radians(deg)
            return build_roads.Leg(node, (node[0] + math.sin(rad) * 30 / kx,
                                          node[1] + math.cos(rad) * 30 / build_roads.LAT_METERS), width, 3)
        legs = [leg(0, 12.0), leg(155, 12.0), leg(20, 7.0), leg(175, 7.0)]
        self.assertFalse(build_roads._is_slip_merge(legs))

    def test_leg_neighbour_smooths_micro_hook_but_stops_at_sharp_corner(self):
        # Плавный 2-метровый микро-загиб на узле OSM (как Навои × Лабзак):
        # направление подхода должно идти по 12-метровой хорде вдоль проспекта,
        # а не стрелять под 45° в тротуар.
        kx = build_roads.LAT_METERS * math.cos(math.radians(41.32))
        pt = lambda x, y: (69.26 + x / kx, 41.32 + y / build_roads.LAT_METERS)
        hook = [pt(0, 0), pt(1.4, -1.4), pt(3.2, -2.2), pt(6.0, -2.5), pt(14.0, -2.5), pt(50.0, -2.5)]
        nb = build_roads._leg_neighbour(hook, True)
        dx = (nb[0] - hook[0][0]) * kx
        dy = (nb[1] - hook[0][1]) * build_roads.LAT_METERS
        angle = abs(math.degrees(math.atan2(dy, dx)))
        self.assertLess(angle, 22.0, "хорда 8 м следует проспекту, а не 45°-загибу")

        # Настоящий резкий поворот 90° через 6 м: не перескакиваем угол.
        l_turn = [pt(0, 0), pt(6.0, 0), pt(6.0, 30.0)]
        nb_turn = build_roads._leg_neighbour(l_turn, True)
        self.assertAlmostEqual((nb_turn[0] - l_turn[1][0]) * kx, 0.0, delta=0.1)
        self.assertAlmostEqual((nb_turn[1] - l_turn[1][1]) * build_roads.LAT_METERS, 0.0, delta=0.1)

    def test_curved_arm_polygon_follows_bent_road_without_horn(self):
        # Изогнутая на 35° широкая лента: полигон _curved_arm_polygon обязан
        # идти вдоль реальной оси, а не выстреливать прямым прямоугольником.
        pts = [(0.0, 0.0), (5.0, -3.5), (12.0, -4.5), (30.0, -4.5)]
        made = build_roads._curved_arm_polygon(pts, half=6.0, end=20.0, index=0, cap_label=("cap", 0))
        self.assertIsNotNone(made)
        ring, labels, end_pt, end_d = made
        self.assertEqual(len(ring), len(labels))
        self.assertAlmostEqual(end_pt[1], -4.5, delta=0.1)
        self.assertAlmostEqual(end_d[0], 1.0, delta=0.05)
        # Край полигона не вылетает дальше полуширины от реальной оси y = -4,5.
        self.assertGreater(min(y for _x, y in ring), -11.0)

    def test_roundabout_cluster_never_fills_center_island(self):
        # 4 узла кольца радиусом 18 м с флагом FLAG_RING: union_outline обязан
        # вернуть None с report["hole"]=True, чтобы центр кольца не залился серым.
        kx = build_roads.LAT_METERS * math.cos(math.radians(41.33))
        pt = lambda x, y: (69.25 + x / kx, 41.33 + y / build_roads.LAT_METERS)
        nodes = [pt(18, 0), pt(0, 18), pt(-18, 0), pt(0, -18)]
        legs = []
        for i in range(4):
            a, b = nodes[i], nodes[(i + 1) % 4]
            out = pt((a[0] - 69.25) * kx * 2.5, (a[1] - 41.33) * build_roads.LAT_METERS * 2.5)
            legs.append(build_roads.Leg(a, b, 10.0, 3, far=build_roads._node_key(b), length=28.3, ring=True))
            legs.append(build_roads.Leg(b, a, 10.0, 3, far=build_roads._node_key(a), length=28.3, ring=True))
            legs.append(build_roads.Leg(a, out, 8.0, 3, length=30.0))
        rep = {}
        self.assertIsNone(build_roads.union_outline(legs, [], rep))
        self.assertTrue(rep.get("hole"))

    def test_mouth_fits_rejects_horned_outline_with_empty_sidewalk(self):
        # Даже при малой площади контур, в котором больше 35 % пустого тротуара,
        # не должен проходить _mouth_fits.
        kx = build_roads.LAT_METERS * math.cos(math.radians(41.32))
        pt = lambda x, y: (69.26 + x / kx, 41.32 + y / build_roads.LAT_METERS)
        legs = [
            build_roads.Leg(pt(0, 0), pt(30, 0), 10.0, 3),
            build_roads.Leg(pt(0, 0), pt(-30, 0), 10.0, 3),
            build_roads.Leg(pt(0, 0), pt(0, 30), 8.0, 4),
        ]
        # Огромный «рог» на юг, где вообще нет дороги.
        horned = [pt(-12, 6), pt(12, 6), pt(12, -26), pt(-12, -26)]
        self.assertFalse(build_roads._mouth_fits(legs, horned))


class Stage2GeometryAndTagTests(unittest.TestCase):
    def test_merge_ways_preserves_tagged_lanes_and_turn_pockets(self):
        # 1) tagged 4 + untagged 6 (дефолт primary) → 4 TAGGED в ЛЮБОМ порядке.
        a = (3, build_roads.flags_of({"lanes": "4"}, None, 3), [(69.25, 41.300), (69.25, 41.301)], "Навои")
        b = (3, build_roads.flags_of({}, None, 3), [(69.25, 41.301), (69.25, 41.302)], "Навои")
        for order in ([a, b], [b, a]):
            merged = build_roads.merge_ways(order)
            self.assertEqual(len(merged), 1)
            self.assertEqual(build_roads.lanes_of(merged[0][1]), 4)
            self.assertTrue(merged[0][1] & build_roads.FLAG_LANES_TAGGED)
        # 2) Два разных явных тега (карман 3 → 4) НЕ склеиваются.
        p3 = (3, build_roads.flags_of({"lanes": "3", "oneway": "yes"}, None, 3),
              [(69.25, 41.300), (69.25, 41.301)], "Навои")
        p4 = (3, build_roads.flags_of({"lanes": "4", "oneway": "yes"}, None, 3),
              [(69.25, 41.301), (69.25, 41.302)], "Навои")
        self.assertEqual(len(build_roads.merge_ways([p3, p4])), 2)
        # 3) Съезд (FLAG_LINK) и грунтовка (FLAG_UNPAVED) отделены от обычной дороги.
        main = (3, build_roads.flags_of({"oneway": "yes"}, None, 3), [(69.25, 41.300), (69.25, 41.301)], "")
        link = (3, build_roads.flags_of({"highway": "primary_link", "oneway": "yes"}, None, 3),
                [(69.25, 41.301), (69.25, 41.302)], "")
        self.assertEqual(len(build_roads.merge_ways([main, link])), 2)
        paved = (6, build_roads.flags_of({"surface": "asphalt"}, None, 6), [(69.25, 41.300), (69.25, 41.301)], "")
        dirt = (6, build_roads.flags_of({"surface": "gravel"}, None, 6), [(69.25, 41.301), (69.25, 41.302)], "")
        self.assertEqual(len(build_roads.merge_ways([paved, dirt])), 2)

    def test_implied_oneway_on_roundabout_and_motorway(self):
        rb = build_roads.flags_of({"highway": "primary", "junction": "roundabout"}, None, 3)
        self.assertTrue(rb & build_roads.FLAG_ONEWAY)
        self.assertTrue(rb & build_roads.FLAG_RING)
        mw = build_roads.flags_of({"highway": "motorway"}, None, 1)
        self.assertTrue(mw & build_roads.FLAG_ONEWAY)
        mw_two = build_roads.flags_of({"highway": "motorway", "oneway": "no"}, None, 1)
        self.assertFalse(mw_two & build_roads.FLAG_ONEWAY)
        # lanes_from_turns работает на кольце без явного oneway=yes.
        props = build_roads.lanes_from_turns({"highway": "primary", "junction": "roundabout",
                                              "turn:lanes": "left|through|right"})
        self.assertEqual(props.get("lanes"), "3")

    def test_lanes_forward_backward_unpaved_and_left_uturn(self):
        props = {"highway": "primary", "lanes:forward": "3", "lanes:backward": "2"}
        self.assertTrue(build_roads.tagged_lanes(props))
        fl = build_roads.flags_of(props, None, 3)
        self.assertEqual(build_roads.lanes_of(fl), 5)
        self.assertTrue(fl & build_roads.FLAG_LANES_TAGGED)
        dirt_fl = build_roads.flags_of({"highway": "residential", "surface": "unpaved"}, None, 6)
        self.assertTrue(dirt_fl & build_roads.FLAG_UNPAVED)
        self.assertEqual(build_roads.parse_turn_lanes("left;reverse|through|right"),
                         [build_roads.TURN_LEFT_UTURN, build_roads.TURN_THROUGH, build_roads.TURN_RIGHT])

    def test_two_way_turn_lanes_forward_and_backward_keep_opposite_bearings(self):
        with tempfile.TemporaryDirectory() as work:
            src = os.path.join(work, "roads.geojsonl")
            feat = {
                "type": "Feature",
                "properties": {
                    "highway": "primary", "name": "Тестовая",
                    "lanes:forward": "2", "lanes:backward": "2",
                    "turn:lanes:forward": "left|through",
                    "turn:lanes:backward": "left|through;right",
                },
                "geometry": {"type": "LineString", "coordinates": [[69.250, 41.300], [69.250, 41.302]]},
            }
            with open(src, "w", encoding="utf-8") as handle:
                handle.write("\x1e" + json.dumps(feat) + "\n")
            roads, *_rest, raw_arrows, _ids = build_roads.collect(src)
            self.assertEqual(len(raw_arrows), 2)
            pts = [
                (build_roads.POINT_LANE_ARROWS,
                 build_roads.pack_turns(build_roads.point_flags(h, 0) | build_roads.PFLAG_BEARING_HINT, t),
                 [spot])
                for spot, t, h in raw_arrows
            ]
            snapped, dropped = build_roads.snap_points(pts, roads)
            self.assertEqual(dropped, 0)
            bearings = sorted(build_roads.point_azimuth(p[1]) for p in snapped)
            self.assertEqual(bearings, [0, 180])
            self.assertTrue(all(not (p[1] & build_roads.PFLAG_BEARING_HINT) for p in snapped))

    def test_node_level_distinguishes_tunnel_ground_bridge_and_upper_deck(self):
        pt = (69.25, 41.31)
        nb = (69.251, 41.31)
        self.assertEqual(build_roads._node_level([build_roads.Leg(pt, nb, 10, tunnel=True)]), "тоннель")
        self.assertEqual(build_roads._node_level([build_roads.Leg(pt, nb, 10)]), "земля")
        self.assertEqual(build_roads._node_level([build_roads.Leg(pt, nb, 10, bridge=True)]), "мост")
        self.assertEqual(build_roads._node_level([build_roads.Leg(pt, nb, 10, bridge=True, level_up=True)]), "ярус2")
        self.assertTrue(build_roads._other_levels(
            [build_roads.Leg(pt, nb, 10, bridge=True)],
            [build_roads.Leg(pt, nb, 10, bridge=True, level_up=True)]))

    def test_extract_road_meta_parses_width_bus_change_and_placement(self):
        meta = build_roads.extract_road_meta({
            "highway": "primary", "oneway": "yes", "width": "14,5 m",
            "bus:lanes": "yes|yes|designated",
            "change:lanes": "yes|not_right|no",
            "placement": "right_of:1",
        })
        self.assertEqual(meta["width"], 14.5)
        self.assertEqual(meta["bus_fwd"], (2,))
        self.assertEqual(meta["solid_fwd"], (2,))
        self.assertEqual(meta["placement_slot"], 1.0)
        tr = build_roads.extract_road_meta({"highway": "primary", "placement": "transition"})
        self.assertTrue(tr["transition"])

    def test_hires_surface_stream_keeps_submeter_precision(self):
        with tempfile.TemporaryDirectory() as work:
            road = (3, build_roads.flags_of({"lanes": "3", "oneway": "yes"}, None, 3),
                    [(69.250004, 41.300004), (69.251004, 41.300004)], "Проспект")
            hires = os.path.join(work, "hires.jsonl.gz")
            build_roads.stream_surface([road], work, 0.05, hires_path=hires)
            self.assertTrue(os.path.exists(hires))
            import gzip as gz
            with gz.open(hires, "rt", encoding="utf-8") as h:
                rows = [json.loads(line) for line in h if line.strip()]
            self.assertTrue(rows)
            # Первая координата закодирована в 1e6 (~41_300_000), а не 1e5 (~4_130_000).
            self.assertGreater(rows[0][2][0], 40_000_000)


class WidthRuleTests(unittest.TestCase):
    """Поправленное правило ширины: просвет до домов и потолок жилой улицы."""
    LAT, LON = 41.3, 69.25
    KX = 111_320 * math.cos(math.radians(41.3))

    def setUp(self):
        self.work = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.work, ignore_errors=True)
        build_roads.RULE_WIDTHS.clear()
        self.addCleanup(build_roads.RULE_WIDTHS.clear)

    def at(self, dx, dy):
        return (self.LON + dx / self.KX, self.LAT + dy / 111_320)

    def houses_file(self, gap):
        """Два дома вдоль дороги, по сторонам на расстоянии gap (None — домов нет)."""
        path = os.path.join(self.work, "houses.geojsonl")
        with open(path, "w", encoding="utf-8") as out:
            for sign in ((-1, 1) if gap else ()):
                for x in (-60, 0, 60):
                    y0, y1 = (gap, gap + 10) if sign > 0 else (-gap - 10, -gap)
                    ring = [self.at(x - 20, y0), self.at(x + 20, y0), self.at(x + 20, y1),
                            self.at(x - 20, y1), self.at(x - 20, y0)]
                    out.write(json.dumps({"type": "Feature", "properties": {"building": "yes"},
                                          "geometry": {"type": "Polygon", "coordinates": [ring]}}) + "\n")
        return path

    def make_road(self, code=3, lanes_tag=0, extra_flags=0):
        flags = build_roads.with_lanes(extra_flags, lanes_tag) | (build_roads.FLAG_LANES_TAGGED if lanes_tag else 0)
        return (code, flags, [self.at(-100, 0), self.at(100, 0)], "Улица")

    def run_rule(self, road, gap, explicit=None, locked=()):
        return build_roads.apply_width_rule([road], explicit or {}, self.houses_file(gap), self.work, locked=locked)

    def test_clearance_cuts_the_class_width(self):
        road = self.make_road(code=3)
        self.run_rule(road, gap=5.5)
        self.assertEqual(build_roads.RULE_WIDTHS[id(road)], 9.0)

    def test_no_houses_leaves_the_old_width(self):
        road = self.make_road(code=3)
        self.run_rule(road, gap=None)
        self.assertNotIn(id(road), build_roads.RULE_WIDTHS)

    def test_residential_class_is_capped(self):
        road = self.make_road(code=6)
        self.run_rule(road, gap=30)
        self.assertEqual(build_roads.RULE_WIDTHS[id(road)], 5.5)

    def test_explicit_width_tag_wins_and_is_not_touched(self):
        road = self.make_road(code=6)
        stats = self.run_rule(road, gap=6, explicit={id(road): 9.0})
        self.assertEqual(stats["evaluated"], 0)
        self.assertNotIn(id(road), build_roads.RULE_WIDTHS)
        self.assertEqual(build_roads.street_width([road], explicit_widths={id(road): 9.0}), 9.0)

    def test_tagged_lanes_always_fit(self):
        road = self.make_road(code=3, lanes_tag=3)
        self.run_rule(road, gap=2.5)
        self.assertGreaterEqual(build_roads.RULE_WIDTHS.get(id(road), 99), 3 * build_roads.WIDTH_RULE_MIN_LANE_METERS,
                                "три полосы OSM не сжимаются тесным просветом в нитку")

    def test_any_street_is_at_least_one_lane(self):
        road = self.make_road(code=3)
        self.run_rule(road, gap=1.0)
        self.assertGreaterEqual(build_roads.RULE_WIDTHS.get(id(road), 99), build_roads.WIDTH_RULE_MIN_LANE_METERS)

    def test_moderator_lanes_are_not_cut(self):
        road = self.make_road(code=6, lanes_tag=2)
        stats = self.run_rule(road, gap=6, locked={id(road)})
        self.assertEqual(stats["evaluated"], 0)
        self.assertEqual(build_roads.street_width([road]), 7.0)

    def test_bridge_and_hand_drawn_are_skipped(self):
        bridge = self.make_road(code=3, extra_flags=build_roads.FLAG_BRIDGE)
        hand = self.make_road(code=3, extra_flags=build_roads.FLAG_HAND_DRAWN)
        stats = build_roads.apply_width_rule([bridge, hand], {}, self.houses_file(6), self.work)
        self.assertEqual(stats["evaluated"], 0)

    def test_street_width_takes_the_widest_piece(self):
        narrow, wide = self.make_road(code=3), self.make_road(code=3)
        build_roads.RULE_WIDTHS[id(narrow)] = 9.0
        self.assertEqual(build_roads.street_width([narrow, wide]), 22.5)
        self.assertEqual(build_roads.street_width([narrow]), 9.0)

    def test_switch_off_leaves_the_old_formula(self):
        road = self.make_road(code=6)
        build_roads.RULE_WIDTHS[id(road)] = 5.5
        self.assertEqual(build_roads.street_width([road]), 5.5)
        build_roads.RULE_WIDTHS.clear()
        self.assertEqual(build_roads.street_width([road]), 7.0)
        self.assertTrue(build_roads.WIDTH_RULE_ENABLED)



def ring_square(through=True, radius=32.0, centre=(69.27, 41.30)):
    """Синтетическая круговая площадь: кольцо в 3 полосы против часовой, въезды
    с севера и юга и сквозной проспект двумя лентами в 6 м от центра (through)
    или въезд с востока.
    Куски уже разрезаны по узлам. Возвращает (дороги, куски кольца)."""
    kx = build_roads.LAT_METERS * math.cos(math.radians(centre[1]))

    def pt(x, y):
        return (round(centre[0] + x / kx, 9), round(centre[1] + y / build_roads.LAT_METERS, 9))

    def on_ring(angle):
        return pt(radius * math.cos(math.radians(angle)), radius * math.sin(math.radians(angle)))

    side = math.degrees(math.asin(6.0 / radius))
    nodes = [90.0, 270.0] + ([side, 180 - side, 180 + side, 360 - side] if through else [0.0])
    nodes.sort()
    ring_flags = (build_roads.FLAG_ONEWAY | build_roads.FLAG_RING | build_roads.FLAG_LANES_TAGGED
                  | (3 << build_roads.FLAG_LANES_SHIFT))
    ring = []
    for i, a0 in enumerate(nodes):
        a1 = nodes[(i + 1) % len(nodes)] + (360.0 if i + 1 == len(nodes) else 0.0)
        steps = max(2, int((a1 - a0) / 5))
        ring.append((3, ring_flags, [on_ring(a0 + (a1 - a0) * k / steps) for k in range(steps + 1)], "Кольцо"))
    roads = list(ring)
    two_way = build_roads.FLAG_LANES_TAGGED | (4 << build_roads.FLAG_LANES_SHIFT)
    roads.append((3, two_way, [on_ring(90.0), pt(0, 90)], "Северная"))
    roads.append((3, two_way, [on_ring(270.0), pt(0, -90)], "Южная"))
    if not through:
        roads.append((3, two_way, [on_ring(0.0), pt(90, 0)], "Восточная"))
    if through:
        oneway = build_roads.FLAG_ONEWAY | build_roads.FLAG_LANES_TAGGED | (3 << build_roads.FLAG_LANES_SHIFT)
        x = radius * math.cos(math.radians(side))
        east = [pt(-90, 6), on_ring(180 - side), on_ring(side), pt(90, 6)]
        west = [pt(90, -6), on_ring(360 - side), on_ring(180 + side), pt(-90, -6)]
        for line in (east, west):
            for a, b in zip(line, line[1:]):
                roads.append((3, oneway, [a, b], "Проспект"))
    return roads, ring


class BigRingTests(unittest.TestCase):
    def test_marking_rings_counts_the_country_once(self):
        """Кольца страны считаются один раз, а не на каждый кусок: квадрат
        на 1,2 млн кусков не давал сборке страны закончиться (15.12)."""
        calls = []
        real = build_roads._big_rings

        def counted(roads):
            calls.append(len(roads))
            return real(roads)

        chains = [(None, [(4, 0, [(69.25 + i * 0.001, 41.3), (69.251 + i * 0.001, 41.3)], "")])
                  for i in range(200)]
        build_roads._big_rings = counted
        try:
            build_roads.mark_big_rings(chains, {})
        finally:
            build_roads._big_rings = real
        self.assertEqual(calls, [200])

    """Большая круговая площадь (Сапёрная): кольцо лентами, узлы — устьями."""

    def test_big_ring_is_recognised_by_size_and_class(self):
        roads, ring = ring_square()
        self.assertEqual(build_roads.big_ring_roads(roads), {id(r) for r in ring})
        (_centre, radius), = build_roads.big_ring_circles(roads)
        self.assertAlmostEqual(radius, 32.0, delta=1.0)
        small, _ = ring_square(through=False, radius=12.0)
        self.assertEqual(build_roads.big_ring_roads(small), set())
        yard = [(7, r[1], r[2], "") for r in ring_square(through=False)[1]]
        self.assertEqual(build_roads.big_ring_roads(yard), set(), "дворовая петля — не площадь")

    def test_ring_is_not_narrowed_as_two_carriageways(self):
        roads, ring = ring_square()
        widths = {id(piece): street[4] for street, chain in build_roads.street_chains(roads) for piece in chain}
        for piece in ring:
            self.assertAlmostEqual(widths[id(piece)], build_roads.road_width_meters(3, 3), delta=0.1)

    def test_ring_nodes_get_small_mouths_not_a_hull(self):
        roads, ring = ring_square()
        build_roads.JUNCTION_OUTLINES.clear()
        figures = build_roads.build_road_surface(roads)
        self.assertEqual(build_roads.JUNCTION_OUTLINES["hull"], 0)
        self.assertGreater(build_roads.JUNCTION_OUTLINES["ring"], 0)
        areas = [shape for kind, flags, shape in figures
                 if kind == build_roads.AREA_JUNCTION and flags & 1 and not flags & 2]
        self.assertTrue(areas)
        widths = {id(piece): street[4] for street, chain in build_roads.street_chains(roads) for piece in chain}
        kx = build_roads.LAT_METERS * math.cos(math.radians(41.30))

        def on_ribbon(p):
            for road in roads:
                for a, b in zip(road[2], road[2][1:]):
                    ax, ay = (a[0] - p[0]) * kx, (a[1] - p[1]) * build_roads.LAT_METERS
                    bx, by = (b[0] - p[0]) * kx, (b[1] - p[1]) * build_roads.LAT_METERS
                    dx, dy = bx - ax, by - ay
                    t = max(0.0, min(1.0, -(ax * dx + ay * dy) / (dx * dx + dy * dy)))
                    if math.hypot(ax + t * dx, ay + t * dy) <= widths[id(road)] / 2 + 0.01:
                        return True
            return False

        # Площадь узла кольца — устье: почти вся на лентах, вне их только скругления.
        for shape in areas:
            xs, ys = [p[0] for p in shape], [p[1] for p in shape]
            inside = outside = 0
            for i in range(40):
                for j in range(40):
                    p = (min(xs) + (max(xs) - min(xs)) * (i + 0.5) / 40,
                         min(ys) + (max(ys) - min(ys)) * (j + 0.5) / 40)
                    if build_roads._point_in_ring(p, shape):
                        inside += 1
                        outside += not on_ribbon(p)
            self.assertLess(outside / inside, 0.2)
        # Середины длинных дуг (север—запад, юг—восток) — не площадь узла.
        for piece in ring:
            if build_roads.polyline_meters(piece[2]) > 40:
                middle = piece[2][len(piece[2]) // 2]
                self.assertFalse(any(build_roads._point_in_ring(middle, shape) for shape in areas))


class MedianBarTests(unittest.TestCase):
    """Узкая разделительная — полосой, длинный ровный островок — островком."""

    @staticmethod
    def box(length, width, x0=0.0):
        kx = build_roads.LAT_METERS * math.cos(math.radians(41.32))
        e = lambda m: 69.24 + (x0 + m) / kx
        n = lambda m: 41.32 + m / build_roads.LAT_METERS
        return [(e(0), n(0)), (e(length), n(0)), (e(length), n(width)), (e(0), n(width))]

    def test_short_narrow_island_is_a_bar(self):
        self.assertTrue(build_roads._is_bar_island(self.box(25, 3.6)))

    def test_long_narrow_island_stays(self):
        self.assertFalse(build_roads._is_bar_island(self.box(120, 3.5)))

    def test_wide_short_island_stays(self):
        self.assertFalse(build_roads._is_bar_island(self.box(25, 6)))

    def test_line_does_not_run_through_a_kept_island(self):
        island = self.box(40, 3.5, x0=30)
        kx = build_roads.LAT_METERS * math.cos(math.radians(41.32))
        line = [(69.24, 41.32 + 1.75 / build_roads.LAT_METERS),
                (69.24 + 100 / kx, 41.32 + 1.75 / build_roads.LAT_METERS)]
        pieces = build_roads._lines_outside([line], [island], 12.0)
        self.assertEqual(len(pieces), 2)
        for piece in pieces:
            for point in piece:
                self.assertFalse(build_roads._point_in_ring(point, island))


if __name__ == "__main__":
    unittest.main()


class HairpinTests(unittest.TestCase):
    LOOP = [(69.244589, 41.321813), (69.244966, 41.32185), (69.246009, 41.321794), (69.246036, 41.321794),
            (69.246061, 41.321803), (69.246076, 41.321816), (69.246085, 41.321834), (69.246082, 41.321858),
            (69.246069, 41.321874), (69.246047, 41.321886)]

    def test_tight_uturn_loop_becomes_a_chord(self):
        out = build_roads.straighten_hairpins(self.LOOP)
        self.assertEqual(out[:3], self.LOOP[:3])
        self.assertLessEqual(len(out), 5)

    def test_ends_and_long_approach_stay(self):
        out = build_roads.straighten_hairpins(self.LOOP)
        self.assertEqual(out[0], self.LOOP[0])
        self.assertEqual(out[-1], self.LOOP[-1])
        self.assertIn(self.LOOP[2], out)

    def test_gentle_turns_are_left_alone(self):
        # Поворот на 90° по дуге ~30 м — обычный съезд, не петля.
        import math
        arc = [(69.25 + 20 / 84_000 * math.sin(math.radians(a)), 41.3 + 20 / 111_320 * (1 - math.cos(math.radians(a))))
               for a in range(0, 91, 10)]
        self.assertEqual(build_roads.straighten_hairpins(arc), arc)

    def test_generalise_straightens_only_links(self):
        flags_link = build_roads.FLAG_ONEWAY | build_roads.FLAG_LINK
        apart = [(lon, lat + 0.01) for lon, lat in self.LOOP]
        roads = [(3, flags_link, list(self.LOOP), ""), (3, build_roads.FLAG_ONEWAY, apart, "Navoiy")]
        out = build_roads.generalise(roads, 0.0)
        by_link = {bool(f & build_roads.FLAG_LINK): p for _c, f, p, _n in out}
        self.assertLess(len(by_link[True]), len(self.LOOP))
        self.assertEqual(len(by_link[False]), len(self.LOOP))


class HairpinChordTests(unittest.TestCase):
    def test_simplified_loop_with_long_approach_is_not_cut_diagonally(self):
        # Петля, уже упрощённая до трёх точек, с подходом 87 м: хорда стала бы
        # стометровой диагональю — так нельзя.
        pts = [(69.244589, 41.321813), (69.244967, 41.321849), (69.246035, 41.321795),
               (69.246075, 41.321815), (69.246081, 41.321858), (69.246016, 41.32189)]
        out = build_roads.straighten_hairpins(pts)
        for a, b in zip(out, out[1:]):
            if (a, b) not in zip(pts, pts[1:]):
                self.assertLessEqual(build_roads.meters_between(a, b), build_roads.HAIRPIN_PATH_METERS)


class HairpinArcTests(unittest.TestCase):
    def test_uturn_arch_of_ten_metres_stays(self):
        import math
        arc = [(69.27 + 10 / 83_700 * math.sin(math.radians(a)), 41.3 + 10 / 111_320 * math.cos(math.radians(a)))
               for a in range(-90, 91, 15)]
        self.assertEqual(build_roads.straighten_hairpins(arc), arc)


class CarriagewayFitTests(unittest.TestCase):
    """Лента в контуре проезжей части из OSM: ось по середине, съезд на месте."""

    def setUp(self):
        import carriageway
        kx = build_roads.LAT_METERS * math.cos(math.radians(41.32))
        self.p = lambda e, n: (69.24 + e / kx, 41.32 + n / build_roads.LAT_METERS)
        build_roads.CARRIAGEWAYS[:] = [(3, [self.p(-20, 0), self.p(220, 0), self.p(220, 12), self.p(-20, 12)])]
        self.carriageway = carriageway

    def tearDown(self):
        build_roads.CARRIAGEWAYS[:] = []
        build_roads.TRACED_ROADS.clear()

    def test_main_road_is_fitted_and_link_stays(self):
        b = build_roads
        main = (3, b.FLAG_ONEWAY, [self.p(0, 3), self.p(200, 3)], "Navoiy")
        link = (3, b.FLAG_ONEWAY | b.FLAG_LINK, [self.p(20, 9), self.p(120, 10)], "")
        widths = {}
        roads, count, renamed = b.fit_roads_to_carriageways([main, link], widths)
        self.assertEqual(count, 2)
        self.assertIs(roads[1], link)
        self.assertIn(id(roads[0]), b.TRACED_ROADS)
        self.assertIn(id(link), b.TRACED_ROADS)
        self.assertAlmostEqual(widths[id(roads[0])], 12.0, delta=0.5)
        self.assertEqual(renamed[0][0], id(main))

    def test_guessed_median_by_the_contour_is_not_built(self):
        b = build_roads
        index = self.carriageway.Index(b.CARRIAGEWAYS)
        near = (b.AREA_MEDIAN, b.AREA_FLAG_CLOSED, [self.p(10, 13), self.p(90, 13), self.p(90, 15), self.p(10, 15)])
        far = (b.AREA_MEDIAN, b.AREA_FLAG_CLOSED, [self.p(10, 60), self.p(90, 60), self.p(90, 62), self.p(10, 62)])
        junction = (b.AREA_JUNCTION, b.AREA_FLAG_CLOSED, [self.p(10, 13), self.p(30, 13), self.p(30, 20)])
        kept = list(b._untraced([near, far, junction], index))
        self.assertEqual(kept, [far, junction])


class UturnPocketTests(unittest.TestCase):
    """Съезд разворота диагональю через разделительную → карман вдоль своей проезжей."""
    KX = build_roads.LAT_METERS * math.cos(math.radians(41.32))

    def point(self, east, north):
        return (69.24 + east / self.KX, 41.32 + north / build_roads.LAT_METERS)

    def roads(self):
        b = build_roads
        lanes4 = b.FLAG_ONEWAY | b.FLAG_LANES_TAGGED | (4 << b.FLAG_LANES_SHIFT)
        south = (3, lanes4, [self.point(0, 0), self.point(60, 0), self.point(300, 0)], "Navoiy")
        north = (3, lanes4, [self.point(300, 20), self.point(200, 20), self.point(0, 20)], "Navoiy")
        link_flags = b.FLAG_ONEWAY | b.FLAG_LINK | b.FLAG_LANES_TAGGED | (2 << b.FLAG_LANES_SHIFT)
        diagonal = (3, link_flags, [self.point(60, 0), self.point(130, 10), self.point(200, 20)], "")
        return [south, north, diagonal]

    def test_diagonal_becomes_pocket_along_its_carriageway(self):
        b = build_roads
        b.RULE_WIDTHS.clear()
        del b.HAND_ARROWS[:]
        shaped, count, renamed = b.shape_median_pockets(self.roads())
        self.assertEqual(count, 1)
        pocket = shaped[2]
        self.assertEqual(pocket[2][0], self.point(60, 0))
        self.assertEqual(pocket[2][-1], self.point(200, 20))
        self.assertEqual(b.lanes_of(pocket[1]), 1)
        # Посередине карман идёт вдоль южной проезжей, а не посреди разделительной.
        middle = b._point_along(pocket[2], b.polyline_meters(pocket[2]) / 2.0)
        north_of_south = (middle[1] - 41.32) * b.LAT_METERS
        half_south = b.road_width_meters(3, 4) / 2.0
        self.assertGreater(north_of_south, half_south)
        self.assertLess(north_of_south, half_south + b.POCKET_SHAPE_BAR_METERS + 3.0)
        self.assertEqual(len(b.POCKET_KERBS), 1)
        self.assertEqual(renamed[0][1], pocket)
        spot, turns, _bearing = b.HAND_ARROWS[-1]
        self.assertEqual(turns, [b.TURN_UTURN])
        self.assertLess(min(b.meters_between(spot, p) for p in pocket[2]), 4.5)

    def test_link_ending_at_a_junction_is_not_moved(self):
        b = build_roads
        roads = self.roads()
        cross = (3, b.FLAG_LANES_TAGGED | (2 << b.FLAG_LANES_SHIFT),
                 [self.point(200, -30), self.point(200, 40)], "Furqat")
        link = roads[2]
        roads[2] = (link[0], link[1], [self.point(60, 0), self.point(130, 10), self.point(200, 10)], "")
        shaped, count, _renamed = b.shape_median_pockets(roads + [cross])
        self.assertEqual(count, 0)
        self.assertEqual(shaped[2], roads[2])


class PocketBarBridgeTests(unittest.TestCase):
    """Брусок вдоль кармана не рвётся у перехода и на въезде в карман."""

    def test_short_gap_is_bridged_and_junction_gap_is_not(self):
        b = build_roads
        kx = b.LAT_METERS * math.cos(math.radians(41.32))
        p = lambda e, n: (69.24 + e / kx, 41.32 + n / b.LAT_METERS)
        one = (3, b.FLAG_ONEWAY, [p(0, 0), p(200, 0)], "X", 7.0)
        other = (3, b.FLAG_ONEWAY, [p(200, 20), p(0, 20)], "X", 7.0)
        hole = lambda spot, course: not (90 <= (spot[0] - 69.24) * kx <= 110)
        lines = b.pocket_dividers(one, other, [], lambda spot, near, course: hole(spot, course))
        self.assertEqual(len(lines), 1)
        lines = b.pocket_dividers(one, other, [(p(100, 10), 12.0)], lambda spot, near, course: hole(spot, course))
        self.assertEqual(len(lines), 2)
