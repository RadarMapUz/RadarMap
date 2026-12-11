import gzip
import json
import math
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import building_use as bu  # noqa: E402
import extra_buildings as eb  # noqa: E402
import test_building_use as t  # noqa: E402


def lonlat_ring(tile_ring, x=10954, y=6104):
    """Перевод тестового кольца из координат тайла z14 в (lon, lat)."""
    n = 1 << bu.ZOOM
    out = []
    for px, py in tile_ring:
        lon = (x + px / 4096.0) / n * 360.0 - 180.0
        lat = math.degrees(math.atan(math.sinh(math.pi * (1.0 - 2.0 * (y + py / 4096.0) / n))))
        out.append((lon, lat))
    return out


class ExtraBuildingsTests(unittest.TestCase):
    def test_creates_building_layer_when_tile_has_none(self):
        # Село без единого дома в OSM: слоя building в тайле не было.
        roads = t.tile(
            t.layer("transportation", [(2, {"class": "minor"}, t.points((0, 0), (4096, 4096)))]),
            t.layer("landuse", [(3, {"class": "school"}, bu.encode_polygons([[t.square(0, 0, 1000)]]))]),
        )
        extra = eb.ExtraBuildings()
        extra.add_polygon(lonlat_ring(t.square(200, 200, 120)), height=7.6)
        extra.add_polygon(lonlat_ring(t.square(2000, 2000, 100)), height=4.1)

        merged = extra.merge_tile(roads, 10954, 6104)
        self.assertEqual(extra.tiles_modified, 1)
        self.assertEqual(extra.buildings_added, 2)

        # Следом building_use должен раскрасить дом внутри школьной территории.
        tagged = bu.tag_tile(merged, 10954, 6104)
        uses, lay = t.buildings_of(tagged)
        self.assertEqual(len(uses["education"]), 1)
        self.assertEqual(len(uses[None]), 1)
        heights = sorted(lay.props(f)["render_height"] for f in lay.decoded())
        self.assertEqual(heights, [4, 8])
        for f in lay.decoded():
            self.assertEqual(lay.props(f)["render_min_height"], 0)

    def test_skips_overlap_with_osm_and_keeps_distinct_houses(self):
        # Существующий дом OSM в (100, 100)..(300, 300).
        body = t.tile(t.HOUSES)
        extra = eb.ExtraBuildings()
        # 1) Центр внутри OSM-дома — должен быть отброшен.
        extra.add_polygon(lonlat_ring(t.square(120, 120, 100)), height=4)
        # 2) Частичное пересечение углом с OSM-домом — должен быть отброшен.
        extra.add_polygon(lonlat_ring(t.square(280, 280, 120)), height=4)
        # 3) Пересечение только рёбрами (крест-накрест) — должен быть отброшен.
        extra.add_polygon(lonlat_ring([(150, 50), (250, 50), (250, 350), (150, 350)]), height=4)
        # 4) Свободное место далеко от OSM — должен добавиться.
        extra.add_polygon(lonlat_ring(t.square(3000, 3000, 150)), height=6)

        merged = extra.merge_tile(body, 10954, 6104)
        self.assertEqual(extra.buildings_added, 1)
        self.assertEqual(extra.skipped_osm, 3)

        uses, lay = t.buildings_of(merged)
        # Было 3 дома OSM + 1 добавленный = 4.
        self.assertEqual(len(uses[None]), 4)
        # Существующий дом с двором (дырой) сохранён без изменений.
        holed = [p for p in uses[None] if len(p) == 2]
        self.assertEqual(len(holed), 1)

    def test_skips_building_on_water(self):
        body = t.tile(
            t.layer("water", [(3, {"class": "river"}, bu.encode_polygons([[t.square(0, 0, 2000)]]))]),
        )
        extra = eb.ExtraBuildings()
        extra.add_polygon(lonlat_ring(t.square(500, 500, 100)), height=4)
        merged = extra.merge_tile(body, 10954, 6104)
        self.assertEqual(merged, body, "если все кандидаты отсеяны, тайл не меняется байт в байт")
        self.assertEqual(extra.skipped_water, 1)
        self.assertEqual(extra.buildings_added, 0)

    def test_normalizes_winding_and_filters_specks(self):
        body = t.tile(t.layer("place", []))
        extra = eb.ExtraBuildings()
        # Перевёрнутый обход кольца частного дома (~180 м²) — должен стать по часовой в экранных координатах.
        ccw = lonlat_ring(t.square(1000, 1000, 30, clockwise=False))
        extra.add_polygon(ccw, height=None)
        # Крошечный мусор 4×4 (площадь 16 < MIN_AREA_UNITS) — должен отсеяться.
        extra.add_polygon(lonlat_ring(t.square(2000, 2000, 4)), height=5)

        merged = extra.merge_tile(body, 10954, 6104)
        self.assertEqual(extra.buildings_added, 1)
        self.assertEqual(extra.skipped_small, 1)
        uses, lay = t.buildings_of(merged)
        self.assertEqual(len(uses[None]), 1)
        outer = uses[None][0][0]
        self.assertGreater(bu.signed_area(outer), 0)
        self.assertEqual(lay.props(lay.decoded()[0])["render_height"], eb.DEFAULT_HEIGHT)

    def test_load_geojsonl_gz_skips_osm_source_and_respects_tile_filter(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "gba.geojsonl.gz")
            ring1 = lonlat_ring(t.square(500, 500, 100), 10954, 6104)
            ring2 = lonlat_ring(t.square(1000, 1000, 100), 10954, 6104)
            ring3 = lonlat_ring(t.square(500, 500, 100), 10955, 6104)
            with gzip.open(path, "wt", encoding="utf-8") as handle:
                # source=osm должен быть пропущен
                handle.write(json.dumps({
                    "type": "Feature",
                    "properties": {"source": "osm", "height": 9},
                    "geometry": {"type": "Polygon", "coordinates": [ring1 + [ring1[0]]]},
                }) + "\n")
                # source=ours2 в разрешённом тайле — берём
                handle.write(json.dumps({
                    "type": "Feature",
                    "properties": {"source": "ours2", "height": 5.2},
                    "geometry": {"type": "Polygon", "coordinates": [ring2 + [ring2[0]]]},
                }) + "\n")
                # source=ours2 в другом тайле — отфильтруется tile_filter
                handle.write(json.dumps({
                    "type": "Feature",
                    "properties": {"source": "ours2", "height": 4.0},
                    "geometry": {"type": "Polygon", "coordinates": [ring3 + [ring3[0]]]},
                }) + "\n")
            loaded = eb.load_extra_buildings([path], tile_filter={(10954, 6104)})
            self.assertEqual(loaded.loaded, 1)
            self.assertEqual(list(loaded.by_tile.keys()), [(10954, 6104)])

    def test_clips_huge_building_crossing_tile_edge(self):
        body = t.tile(t.layer("place", []))
        extra = eb.ExtraBuildings()
        # Огромный склад, вылезающий далеко за границу тайла.
        extra.add_polygon(lonlat_ring([(-500, 1000), (600, 1000), (600, 1400), (-500, 1400)]), height=12)
        merged = extra.merge_tile(body, 10954, 6104)
        self.assertEqual(extra.buildings_added, 1)
        uses, _ = t.buildings_of(merged)
        xs = [p[0] for p in uses[None][0][0]]
        self.assertGreaterEqual(min(xs), -eb.CLIP_MARGIN)
        self.assertLessEqual(max(xs), 4096 + eb.CLIP_MARGIN)

    def test_skips_building_on_major_road_runway_and_riverbank(self):
        # Шоссе primary, тоннель метро под домом, ВПП аэропорта и река.
        def line(pts):
            out = [(1 << 3) | 1, bu._zigzag(pts[0][0]), bu._zigzag(pts[0][1]),
                   ((len(pts) - 1) << 3) | 2]
            cx, cy = pts[0]
            for px, py in pts[1:]:
                out += [bu._zigzag(px - cx), bu._zigzag(py - cy)]
                cx, cy = px, py
            return out

        body = t.tile(
            t.layer("transportation", [
                (2, {"class": "primary"}, line([(0, 1000), (4096, 1000)])),
                (2, {"class": "transit", "brunnel": "tunnel"}, line([(0, 2000), (4096, 2000)])),
            ]),
            t.layer("aeroway", [
                (3, {"class": "runway"}, bu.encode_polygons([[t.square(200, 2500, 500)]])),
            ]),
            t.layer("water", [
                (3, {"class": "river"}, bu.encode_polygons([[t.square(2500, 2500, 500)]])),
            ]),
        )
        extra = eb.ExtraBuildings()
        # 1) На проезжей части primary — должен отброситься.
        extra.add_polygon(lonlat_ring(t.square(500, 980, 40)), height=4)
        # 2) Над тоннелем метро — разрешён!
        extra.add_polygon(lonlat_ring(t.square(500, 1980, 40)), height=9)
        # 3) На ВПП — должен отброситься.
        extra.add_polygon(lonlat_ring(t.square(300, 2600, 40)), height=4)
        # 4) Свешивается углом в реку (центр на берегу) — должен отброситься.
        extra.add_polygon(lonlat_ring(t.square(2470, 2600, 50)), height=4)

        merged = extra.merge_tile(body, 10954, 6104)
        self.assertEqual(extra.skipped_road, 1)
        self.assertEqual(extra.skipped_aeroway, 1)
        self.assertEqual(extra.skipped_water, 1)
        self.assertEqual(extra.buildings_added, 1)
        uses, lay = t.buildings_of(merged)
        self.assertEqual(len(uses[None]), 1)
        self.assertEqual(lay.props(lay.decoded()[0])["render_height"], 9)

    def test_infers_height_from_footprint_when_missing(self):
        body = t.tile(t.layer("place", []))
        extra = eb.ExtraBuildings()
        # Гараж (~20 м² = 10×10 ед.) → 3 м
        extra.add_polygon(lonlat_ring(t.square(200, 200, 10)), height=None)
        # Частный дом (~180 м² = 30×30 ед.) → 4 м
        extra.add_polygon(lonlat_ring(t.square(600, 200, 30)), height=None)
        # Вытянутая пятиэтажка (~1440 м² = 240×30 ед., аспект 8) → 15 м
        extra.add_polygon(lonlat_ring([(1000, 200), (1240, 200), (1240, 230), (1000, 230)]), height=None)
        # Крупный склад (~2880 м² = 120×120 ед., аспект 1) → 8 м
        extra.add_polygon(lonlat_ring(t.square(2000, 200, 120)), height=None)

        merged = extra.merge_tile(body, 10954, 6104)
        self.assertEqual(extra.buildings_added, 4)
        _, lay = t.buildings_of(merged)
        heights = sorted(lay.props(f)["render_height"] for f in lay.decoded())
        self.assertEqual(heights, [3, 4, 8, 15])


if __name__ == "__main__":
    unittest.main()
