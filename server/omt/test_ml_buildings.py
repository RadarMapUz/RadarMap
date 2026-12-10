import gzip
import hashlib
import json
import math
import os
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import building_use as bu  # noqa: E402
import export_mbtiles  # noqa: E402
import ml_buildings as mlb  # noqa: E402
import test_building_use as tbu  # noqa: E402


# Khorezm (Urgench / rural mahalla area): ~41.55°N, 60.63°E
KHOREZM_LON, KHOREZM_LAT = 60.63, 41.55
KHOREZM_TX, KHOREZM_TY = bu.tile_of(KHOREZM_LON, KHOREZM_LAT, bu.ZOOM)


def tile_to_lonlat(px, py, tx=KHOREZM_TX, ty=KHOREZM_TY, extent=4096, zoom=bu.ZOOM):
    """Inverse Web Mercator from tile pixel (px, py) to (lon, lat)."""
    n = 1 << zoom
    lon = (tx + px / extent) / n * 360.0 - 180.0
    lat = math.degrees(math.atan(math.sinh(math.pi * (1.0 - 2.0 * (ty + py / extent) / n))))
    return lon, lat


def lonlat_rect_meters(lon0, lat0, width_m, height_m, ccw=True):
    """Build a closed lon/lat rectangle of exact width_m x height_m around (lon0, lat0)."""
    lat_rad = math.radians(lat0)
    m_lat = 111_132.92 - 559.82 * math.cos(2.0 * lat_rad) + 1.175 * math.cos(4.0 * lat_rad)
    m_lon = 111_412.84 * math.cos(lat_rad) - 93.5 * math.cos(3.0 * lat_rad)
    dlon = width_m / m_lon
    dlat = height_m / m_lat
    ring = [
        [lon0, lat0],
        [lon0 + dlon, lat0],
        [lon0 + dlon, lat0 + dlat],
        [lon0, lat0 + dlat],
        [lon0, lat0],
    ]
    return ring if ccw else ring[::-1]


def lonlat_from_tile_square(x0, y0, w, h, tx=KHOREZM_TX, ty=KHOREZM_TY, ccw=True):
    """Closed lon/lat rectangle matching tile-coordinate box [x0..x0+w] x [y0..y0+h]."""
    tl = list(tile_to_lonlat(x0, y0, tx, ty))
    tr = list(tile_to_lonlat(x0 + w, y0, tx, ty))
    br = list(tile_to_lonlat(x0 + w, y0 + h, tx, ty))
    bl = list(tile_to_lonlat(x0, y0 + h, tx, ty))
    # CCW in lon/lat: bl -> br -> tr -> tl -> bl
    ring = [bl, br, tr, tl, bl]
    return ring if ccw else ring[::-1]


def geojson_feature(ring, props=None, holes=()):
    coords = [ring] + list(holes)
    return {
        "type": "Feature",
        "geometry": {"type": "Polygon", "coordinates": coords},
        "properties": {} if props is None else props,
    }


def decode_layers(body):
    out = {}
    for field, _w, data, _raw in bu._fields(body):
        if field == 3:
            lay = bu.Layer(data)
            out[lay.name] = lay
    return out


class LoadFormatsTests(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)

    def test_load_geojsonl_plain_and_rfc8142_and_multipolygon(self):
        path = os.path.join(self.dir, "overture.geojsonl")
        house1 = geojson_feature(lonlat_rect_meters(60.630, 41.550, 12, 10), {"confidence": 0.91})
        # 3D coordinates + RFC 8142 record separator + MultiPolygon with 2 houses
        r1 = [[p[0], p[1], 105.0] for p in lonlat_rect_meters(60.632, 41.550, 10, 10)]
        r2 = [[p[0], p[1], 105.0] for p in lonlat_rect_meters(60.634, 41.550, 15, 8)]
        mp = {
            "type": "Feature",
            "geometry": {"type": "MultiPolygon", "coordinates": [[r1], [r2]]},
            "properties": {"sources": [{"dataset": "Microsoft ML Buildings", "confidence": 0.88}]},
        }
        with open(path, "w", encoding="utf-8") as fh:
            fh.write(json.dumps(house1) + "\n")
            fh.write("\x1e" + json.dumps(mp) + "\n")

        ml = mlb.MlBuildings.load(path)
        self.assertEqual(ml.count, 3)
        self.assertEqual(ml.files_loaded, 1)

    def test_load_geojsonl_gz(self):
        path = os.path.join(self.dir, "khorezm.geojsonl.gz")
        f1 = geojson_feature(lonlat_rect_meters(60.630, 41.550, 10, 10), {"confidence": 0.85})
        f2 = geojson_feature(lonlat_rect_meters(60.631, 41.551, 14, 9))
        with gzip.open(path, "wt", encoding="utf-8") as fh:
            fh.write(json.dumps(f1) + "\n")
            fh.write(json.dumps(f2) + "\n")

        ml = mlb.MlBuildings.load(path)
        self.assertEqual(ml.count, 2)

    def test_load_microsoft_csv_gz_variants(self):
        path = os.path.join(self.dir, "ms_buildings.csv.gz")
        # 1) Raw GeoJSON line with Microsoft unscored confidence=-1.0 sentinel
        f1 = geojson_feature(lonlat_rect_meters(60.630, 41.550, 12, 10),
                             {"height": -1.0, "confidence": -1.0})
        # 2) Comma-prefixed GeoJSON line (as supported in ml_candidates.py)
        f2 = geojson_feature(lonlat_rect_meters(60.631, 41.550, 11, 11),
                             {"height": -1.0, "confidence": -1.0})
        # 3) Standard CSV-quoted GeoJSON cell
        f3 = geojson_feature(lonlat_rect_meters(60.632, 41.550, 9, 12),
                             {"confidence": 0.82})
        quoted = '"' + json.dumps(f3).replace('"', '""') + '"'
        with gzip.open(path, "wt", encoding="utf-8") as fh:
            fh.write(json.dumps(f1) + "\n")
            fh.write("1001," + json.dumps(f2) + "\n")
            fh.write("1002," + quoted + "\n")

        ml = mlb.MlBuildings.load(path)
        self.assertEqual(ml.count, 3)
        self.assertEqual(ml.dropped_confidence, 0)

    def test_load_wkt_csv(self):
        path = os.path.join(self.dir, "open_buildings.csv.gz")
        r = lonlat_rect_meters(60.630, 41.550, 10, 10)
        wkt = "POLYGON ((" + ", ".join(f"{lon} {lat}" for lon, lat in r) + "))"
        with gzip.open(path, "wt", encoding="utf-8") as fh:
            fh.write("latitude,longitude,confidence,geometry\n")
            fh.write(f'41.550,60.630,0.84,"{wkt}"\n')
            fh.write(f'41.550,60.630,0.40,"{wkt}"\n')

        ml = mlb.MlBuildings.load(path)
        self.assertEqual(ml.count, 1)
        self.assertEqual(ml.dropped_confidence, 1)

    def test_load_directory_and_instance_method(self):
        sub = os.path.join(self.dir, "ml_dir")
        os.makedirs(sub)
        f1 = geojson_feature(lonlat_rect_meters(60.630, 41.550, 10, 10))
        f2 = geojson_feature(lonlat_rect_meters(60.631, 41.550, 12, 10))
        with open(os.path.join(sub, "a.geojsonl"), "w", encoding="utf-8") as fh:
            fh.write(json.dumps(f1) + "\n")
        with gzip.open(os.path.join(sub, "b.csv.gz"), "wt", encoding="utf-8") as fh:
            fh.write(json.dumps(f2) + "\n")
        with open(os.path.join(sub, ".DS_Store"), "wb") as fh:
            fh.write(b"\x00\x01")

        # Class-level load
        ml_cls = mlb.MlBuildings.load(sub)
        self.assertEqual(ml_cls.count, 2)
        self.assertEqual(ml_cls.files_loaded, 2)

        # Instance-level load
        ml_inst = mlb.MlBuildings()
        returned = ml_inst.load(sub)
        self.assertIs(returned, ml_inst)
        self.assertEqual(ml_inst.count, 2)

        # Non-existent path -> empty cleanly
        empty = mlb.MlBuildings.load(os.path.join(self.dir, "missing.geojsonl"))
        self.assertEqual(empty.count, 0)


class FilteringTests(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)

    def test_area_filtering_drops_tiny_and_huge_keeps_valid_house(self):
        path = os.path.join(self.dir, "areas.geojsonl")
        tiny = geojson_feature(lonlat_rect_meters(60.630, 41.550, 3.0, 4.0))          # 12 m² (< 18)
        valid_small = geojson_feature(lonlat_rect_meters(60.631, 41.550, 5.0, 4.0))   # 20 m² (valid)
        valid_house = geojson_feature(lonlat_rect_meters(60.632, 41.550, 12.0, 10.0)) # 120 m² (valid)
        huge = geojson_feature(lonlat_rect_meters(60.633, 41.550, 200.0, 200.0))      # 40 000 m² (> 25 000)
        with open(path, "w", encoding="utf-8") as fh:
            for f in (tiny, valid_small, valid_house, huge):
                fh.write(json.dumps(f) + "\n")

        ml = mlb.MlBuildings.load(path, min_area_m2=18.0, max_area_m2=25000.0)
        self.assertEqual(ml.count, 2)
        self.assertEqual(ml.dropped_area, 2)

    def test_confidence_filtering_and_sentinel(self):
        path = os.path.join(self.dir, "conf.geojsonl")
        features = [
            geojson_feature(lonlat_rect_meters(60.630, 41.550, 10, 10), {"confidence": 0.45}),  # drop
            geojson_feature(lonlat_rect_meters(60.631, 41.550, 10, 10), {"confidence": 0.69}),  # drop
            geojson_feature(lonlat_rect_meters(60.632, 41.550, 10, 10), {"confidence": 0.70}),  # keep
            geojson_feature(lonlat_rect_meters(60.633, 41.550, 10, 10), {"confidence": 0.95}),  # keep
            geojson_feature(lonlat_rect_meters(60.634, 41.550, 10, 10), {"confidence": -1.0}),  # keep (MS sentinel)
            geojson_feature(lonlat_rect_meters(60.635, 41.550, 10, 10), {}),                    # keep (no conf)
            geojson_feature(lonlat_rect_meters(60.636, 41.550, 10, 10),
                            {"sources": [{"dataset": "MS", "confidence": 0.50}]}),              # drop
            geojson_feature(lonlat_rect_meters(60.637, 41.550, 10, 10),
                            {"sources": [{"dataset": "MS", "confidence": 0.85}]}),              # keep
        ]
        with open(path, "w", encoding="utf-8") as fh:
            for f in features:
                fh.write(json.dumps(f) + "\n")

        ml = mlb.MlBuildings.load(path, min_confidence=0.70)
        self.assertEqual(ml.count, 5)
        self.assertEqual(ml.dropped_confidence, 3)

    def test_bbox_filtering(self):
        path = os.path.join(self.dir, "bbox.geojsonl")
        khorezm = geojson_feature(lonlat_rect_meters(60.630, 41.550, 10, 10))
        tashkent = geojson_feature(lonlat_rect_meters(69.240, 41.310, 10, 10))
        with open(path, "w", encoding="utf-8") as fh:
            fh.write(json.dumps(khorezm) + "\n")
            fh.write(json.dumps(tashkent) + "\n")

        ml = mlb.MlBuildings.load(path, bbox=mlb.KHOREZM_BBOX)
        self.assertEqual(ml.count, 1)
        self.assertEqual(ml.dropped_bbox, 1)


class GeometryAndOverlapTests(unittest.TestCase):
    def test_winding_is_always_clockwise_for_outer_and_ccw_for_hole(self):
        outer_ccw = lonlat_from_tile_square(500, 500, 200, 200, ccw=True)
        outer_cw = lonlat_from_tile_square(500, 500, 200, 200, ccw=False)
        hole_cw = lonlat_from_tile_square(550, 550, 80, 80, ccw=False)

        poly_a = mlb._project_polygon(outer_ccw[:-1], (hole_cw[:-1],), KHOREZM_TX, KHOREZM_TY, 4096)
        poly_b = mlb._project_polygon(outer_cw[:-1], (), KHOREZM_TX, KHOREZM_TY, 4096)
        self.assertIsNotNone(poly_a)
        self.assertIsNotNone(poly_b)
        self.assertGreater(bu.signed_area(poly_a[0]), 0.0, "outer ring must be CW (+area in Y-down)")
        self.assertLess(bu.signed_area(poly_a[1]), 0.0, "hole ring must be CCW (-area in Y-down)")
        self.assertGreater(bu.signed_area(poly_b[0]), 0.0)

    def test_overlap_cases(self):
        sq = [tbu.square(100, 100, 200)]
        sq_box = bu.bbox(sq)

        # Identical
        self.assertTrue(mlb.polygons_overlap(sq, sq_box, sq, sq_box))

        # Partial corner overlap
        corner = [tbu.square(250, 250, 100)]
        self.assertTrue(mlb.polygons_overlap(sq, sq_box, corner, bu.bbox(corner)))

        # Cross ('+' shape: neither has a vertex inside the other)
        horiz = [[(50, 150), (350, 150), (350, 250), (50, 250)]]
        vert = [[(150, 50), (250, 50), (250, 350), (150, 350)]]
        self.assertTrue(mlb.polygons_overlap(horiz, bu.bbox(horiz), vert, bu.bbox(vert)))

        # Containment (small strictly inside large)
        small = [tbu.square(140, 140, 50)]
        self.assertTrue(mlb.polygons_overlap(sq, sq_box, small, bu.bbox(small)))
        self.assertTrue(mlb.polygons_overlap(small, bu.bbox(small), sq, sq_box))

        # Disjoint neighbor
        neighbor = [tbu.square(350, 100, 200)]
        self.assertFalse(mlb.polygons_overlap(sq, sq_box, neighbor, bu.bbox(neighbor)))

        # Adjacent row house sharing wall x=300 (zero interior overlap)
        adjacent = [tbu.square(300, 100, 200)]
        self.assertFalse(mlb.polygons_overlap(sq, sq_box, adjacent, bu.bbox(adjacent)))

        # Diagonal adjacent triangles sharing hypotenuse
        tri1 = [[(0, 0), (100, 0), (0, 100)]]
        tri2 = [[(100, 0), (100, 100), (0, 100)]]
        self.assertFalse(mlb.polygons_overlap(tri1, bu.bbox(tri1), tri2, bu.bbox(tri2)))

        # Building strictly inside courtyard hole of an OSM building -> does NOT overlap solid walls
        courtyard_osm = [tbu.square(2000, 2000, 400), tbu.square(2100, 2100, 200, clockwise=False)]
        pavilion = [tbu.square(2150, 2150, 80)]
        self.assertFalse(mlb.polygons_overlap(courtyard_osm, bu.bbox(courtyard_osm),
                                              pavilion, bu.bbox(pavilion)))


class InjectTileTests(unittest.TestCase):
    def _ml_from_tile_boxes(self, boxes, tx=KHOREZM_TX, ty=KHOREZM_TY):
        """Helper: create MlBuildings from [(x0, y0, w, h), ...] in z14 tile coords."""
        tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, tmp, True)
        path = os.path.join(tmp, "ml.geojsonl")
        with open(path, "w", encoding="utf-8") as fh:
            for x0, y0, w, h in boxes:
                ring = lonlat_from_tile_square(x0, y0, w, h, tx=tx, ty=ty)
                fh.write(json.dumps(geojson_feature(ring)) + "\n")
        return mlb.MlBuildings.load(path)

    def test_osm_priority_skips_overlapping_and_adds_neighbor(self):
        osm_house = tbu.square(400, 400, 200)
        osm_layer = tbu.layer("building", [(3, {"render_height": 15, "render_min_height": 0},
                                            bu.encode_polygons([[osm_house]]))])
        roads_layer = tbu.layer("transportation", [(2, {"class": "minor"}, tbu.points((10, 10), (500, 10)))])
        body = tbu.tile(osm_layer, roads_layer)

        # ML candidate 1 overlaps OSM house (shifted slightly); ML candidate 2 is next door!
        ml = self._ml_from_tile_boxes([
            (450, 450, 180, 180),   # overlaps OSM -> MUST SKIP
            (1000, 400, 120, 100),  # clear neighbor -> MUST ADD
        ])
        updated, added = mlb.inject_tile(body, KHOREZM_TX, KHOREZM_TY, ml)
        self.assertEqual(added, 1)

        # Other layers copied byte-for-byte
        self.assertTrue(updated.endswith(bu._bytes_field(3, roads_layer)))

        layers = decode_layers(updated)
        b_layer = layers["building"]
        # No duplicate keys
        self.assertEqual(len(b_layer.keys), len(set(b_layer.keys)))

        features = b_layer.decoded()
        self.assertEqual(len(features), 2)
        # First feature is untouched OSM building
        self.assertEqual(b_layer.props(features[0])["render_height"], 15)
        self.assertEqual(bu.polygons_of(bu.rings(features[0].geometry)), [[osm_house]])
        # Second feature is newly injected ML building
        ml_props = b_layer.props(features[1])
        self.assertEqual(ml_props["render_height"], 4)
        self.assertEqual(ml_props["render_min_height"], 0)
        ml_polys = bu.polygons_of(bu.rings(features[1].geometry))
        self.assertEqual(len(ml_polys), 1)
        self.assertGreater(bu.signed_area(ml_polys[0][0]), 0.0)
        bx0, by0, bx1, by1 = bu.bbox(ml_polys[0])
        self.assertAlmostEqual(bx0, 1000, delta=2)
        self.assertAlmostEqual(by0, 400, delta=2)
        self.assertAlmostEqual(bx1, 1120, delta=2)
        self.assertAlmostEqual(by1, 500, delta=2)

    def test_rural_tile_with_zero_building_layer_creates_valid_mvt_v2_layer(self):
        roads = tbu.layer("transportation", [(2, {"class": "tertiary"}, tbu.points((0, 2000), (4096, 2000)))])
        body = tbu.tile(roads)
        self.assertNotIn("building", decode_layers(body))

        ml = self._ml_from_tile_boxes([
            (300, 300, 60, 50),
            (600, 700, 80, 60),
            (620, 710, 70, 55),  # overlaps second ML house -> skipped as ML duplicate
        ])
        updated, added = mlb.inject_tile(body, KHOREZM_TX, KHOREZM_TY, ml)
        self.assertEqual(added, 2)
        self.assertTrue(updated.startswith(bu._bytes_field(3, roads)))

        layers = decode_layers(updated)
        self.assertIn("building", layers)
        self.assertIn("transportation", layers)

        b = layers["building"]
        self.assertEqual(b.name, "building")
        self.assertEqual(b.version, 2)
        self.assertEqual(b.extent, 4096)

        feats = b.decoded()
        self.assertEqual(len(feats), 1)
        self.assertEqual(feats[0].type, 3)
        props = b.props(feats[0])
        self.assertEqual(props["render_height"], 4)
        self.assertEqual(props["render_min_height"], 0)

        polys = bu.polygons_of(bu.rings(feats[0].geometry))
        self.assertEqual(len(polys), 2)
        for poly in polys:
            self.assertGreater(bu.signed_area(poly[0]), 0.0, "MVT 2.1 clockwise winding required")

    def test_idempotency_and_corrupt_and_all_overlapping_noop(self):
        # Corrupt non-MVT bytes -> untouched
        ml = self._ml_from_tile_boxes([(300, 300, 60, 50)])
        self.assertEqual(mlb.inject_tile(b"tile", KHOREZM_TX, KHOREZM_TY, ml), (b"tile", 0))

        # Rural injection followed by second call -> idempotent (0 added, byte-identical)
        roads = tbu.layer("transportation", [(2, {"class": "minor"}, tbu.points((0, 0), (100, 100)))])
        rural = tbu.tile(roads)
        once, added1 = mlb.inject_tile(rural, KHOREZM_TX, KHOREZM_TY, ml)
        self.assertEqual(added1, 1)
        twice, added2 = mlb.inject_tile(once, KHOREZM_TX, KHOREZM_TY, ml)
        self.assertEqual(added2, 0)
        self.assertEqual(twice, once)

        # All overlapping existing OSM -> untouched byte-for-byte
        osm = tbu.tile(tbu.layer("building", [(3, {"render_height": 8},
                                               bu.encode_polygons([[tbu.square(250, 250, 200)]]))]))
        same, added3 = mlb.inject_tile(osm, KHOREZM_TX, KHOREZM_TY, ml)
        self.assertEqual(added3, 0)
        self.assertEqual(same, osm)

    def test_empty_tile_custom_height_adjacent_houses_and_degenerate_sliver(self):
        tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, tmp, True)
        path = os.path.join(tmp, "edge.geojsonl")
        # Two adjacent ML houses sharing a wall at x=500 + a 100m x 0.2m sliver (20 m² but 0 px thick!)
        h1 = geojson_feature(lonlat_from_tile_square(400, 400, 100, 100))
        h2 = geojson_feature(lonlat_from_tile_square(500, 400, 100, 100))
        sliver = geojson_feature(lonlat_rect_meters(60.630, 41.550, 100.0, 0.2))
        with open(path, "w", encoding="utf-8") as fh:
            for feat in (h1, h2, sliver):
                fh.write(json.dumps(feat) + "\n")

        ml = mlb.MlBuildings.load(path)
        self.assertEqual(ml.count, 3)

        # Inject into completely empty tile with custom height=6
        updated, added = mlb.inject_tile(b"", KHOREZM_TX, KHOREZM_TY, ml, default_height=6)
        self.assertEqual(added, 2, "both adjacent houses kept, degenerate 0-px sliver skipped")
        b = decode_layers(updated)["building"]
        feats = b.decoded()
        self.assertEqual(len(feats), 1)
        self.assertEqual(b.props(feats[0])["render_height"], 6)
        self.assertEqual(b.props(feats[0])["render_min_height"], 0)
        self.assertEqual(len(bu.polygons_of(bu.rings(feats[0].geometry))), 2)

    def test_ml_buildings_then_building_use_classifies_civic_ml_building(self):
        # Rural Khorezm village tile: NO OSM building layer, only an OSM school POI!
        school_poi = tbu.layer("poi", [(1, {"class": "school", "subclass": "school"},
                                        tbu.points((340, 340)))])
        rural = tbu.tile(school_poi)

        ml = self._ml_from_tile_boxes([
            (300, 300, 100, 100),  # contains school POI -> should become use="education"!
            (900, 900, 80, 60),    # residential house -> should stay use=None
        ])
        with_ml, added = mlb.inject_tile(rural, KHOREZM_TX, KHOREZM_TY, ml)
        self.assertEqual(added, 2)

        tagged = bu.tag_tile(with_ml, KHOREZM_TX, KHOREZM_TY)
        uses, b_layer = tbu.buildings_of(tagged)
        self.assertEqual(len(uses.get("education", [])), 1)
        self.assertEqual(len(uses.get(None, [])), 1)
        for feat in b_layer.decoded():
            self.assertEqual(b_layer.props(feat)["render_height"], 4)
            self.assertEqual(b_layer.props(feat)["render_min_height"], 0)


class QuadKeyAndCliTests(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)

    def test_quadkey_matches_bing_spec_and_uzbekistan_coverage(self):
        # Khorezm center z9 quadkey
        qk_urgench = mlb.quadkey(41.55, 60.63, zoom=9)
        self.assertEqual(len(qk_urgench), 9)
        self.assertTrue(all(ch in "0123" for ch in qk_urgench))

        khorezm_qks = mlb.quadkeys_for_bbox(mlb.KHOREZM_BBOX, zoom=9)
        self.assertIn(qk_urgench, khorezm_qks)
        self.assertGreaterEqual(len(khorezm_qks), 4)

        # Full Uzbekistan bbox must cover the full 2D grid (not just corners/midpoints!)
        uz_qks = set(mlb.quadkeys_for_bbox(mlb.UZBEKISTAN_BBOX, zoom=9))
        self.assertGreater(len(uz_qks), 200)
        for lat, lon in (
            (41.55, 60.63),  # Urgench (Khorezm)
            (42.46, 59.61),  # Nukus (Karakalpakstan)
            (39.65, 66.96),  # Samarkand
            (37.22, 67.28),  # Termez
            (41.31, 69.24),  # Tashkent
            (40.78, 72.34),  # Andijan
        ):
            self.assertIn(mlb.quadkey(lat, lon, zoom=9), uz_qks)

    def test_fetch_offline_via_file_url_and_links_csv(self):
        # Build a local Microsoft-style .csv.gz and dataset-links.csv
        part_path = os.path.join(self.dir, "part.csv.gz")
        in_khorezm = geojson_feature(lonlat_rect_meters(60.630, 41.550, 12, 10),
                                     {"height": -1.0, "confidence": -1.0})
        too_small = geojson_feature(lonlat_rect_meters(60.631, 41.550, 2, 2))
        outside_bbox = geojson_feature(lonlat_rect_meters(69.240, 41.310, 12, 10))
        with gzip.open(part_path, "wt", encoding="utf-8") as fh:
            for feat in (in_khorezm, too_small, outside_bbox):
                fh.write(json.dumps(feat) + "\n")

        qk = mlb.quadkey(41.550, 60.630, zoom=9)
        links_csv = os.path.join(self.dir, "dataset-links.csv")
        with open(links_csv, "w", encoding="utf-8") as fh:
            fh.write("Location,QuadKey,Url,Size,UploadDate\n")
            fh.write(f"Uzbekistan,{qk},file://{part_path},123,2026-01-01\n")
            fh.write(f"Other,000000000,file://{part_path},123,2026-01-01\n")

        out_path = os.path.join(self.dir, "khorezm_ml.geojsonl.gz")
        res = mlb.fetch_buildings(mlb.KHOREZM_BBOX, out_path, links_csv=links_csv)
        self.assertEqual(res["urls"], 1)
        self.assertEqual(res["written"], 1)
        self.assertEqual(res["skipped"], 2)

        loaded = mlb.MlBuildings.load(out_path)
        self.assertEqual(loaded.count, 1)

        # Also exercise CLI `fetch` subcommand
        cli_out = os.path.join(self.dir, "cli_khorezm.geojsonl.gz")
        rc = mlb.main(["fetch", "--bbox", "40.9,60.0,42.1,61.6", "--out", cli_out, "--links-csv", links_csv])
        self.assertEqual(rc, 0)
        self.assertEqual(mlb.MlBuildings.load(cli_out).count, 1)

    def test_cli_stats_and_tag_directory(self):
        ml_path = os.path.join(self.dir, "ml.geojsonl")
        ring = lonlat_from_tile_square(400, 400, 80, 80)
        with open(ml_path, "w", encoding="utf-8") as fh:
            fh.write(json.dumps(geojson_feature(ring)) + "\n")

        omt_dir = os.path.join(self.dir, "omt")
        tile_dir = os.path.join(omt_dir, "14", str(KHOREZM_TX))
        os.makedirs(tile_dir)
        tile_path = os.path.join(tile_dir, f"{KHOREZM_TY}.pbf")
        rural = tbu.tile(tbu.layer("transportation", [(2, {"class": "minor"}, tbu.points((0, 0), (100, 100)))]))
        with open(tile_path, "wb") as fh:
            fh.write(rural)

        # Dry-run stats must not modify the tile
        self.assertEqual(mlb.main(["stats", ml_path, "--tiles", omt_dir]), 0)
        with open(tile_path, "rb") as fh:
            self.assertEqual(fh.read(), rural)

        # Tag patches the tile in-place
        self.assertEqual(mlb.main(["tag", omt_dir, "--ml", ml_path]), 0)
        with open(tile_path, "rb") as fh:
            patched = fh.read()
        self.assertNotEqual(patched, rural)
        self.assertIn("building", decode_layers(patched))


class ExportMbtilesIntegrationTests(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)
        self.db = os.path.join(self.dir, "khorezm.mbtiles")

        # Rural z14 tile: NO building layer, only transportation + school POI
        self.rural_tx, self.rural_ty = KHOREZM_TX, KHOREZM_TY
        self.rural_body = tbu.tile(
            tbu.layer("transportation", [(2, {"class": "minor"}, tbu.points((0, 1000), (4096, 1000)))]),
            tbu.layer("poi", [(1, {"class": "school", "subclass": "school"}, tbu.points((350, 350)))]),
        )

        # Urban z14 tile: existing OSM building at (400, 400, 200)
        self.urban_tx, self.urban_ty = KHOREZM_TX + 1, KHOREZM_TY
        self.osm_house = tbu.square(400, 400, 200)
        self.urban_body = tbu.tile(
            tbu.layer("building", [(3, {"render_height": 12, "render_min_height": 0},
                                    bu.encode_polygons([[self.osm_house]]))]),
        )

        # Lower zoom tile (z12) -> must NOT be modified by z14 ML injection
        self.z12_body = tbu.tile(
            tbu.layer("transportation", [(2, {"class": "primary"}, tbu.points((0, 0), (500, 500)))])
        )

        conn = sqlite3.connect(self.db)
        conn.execute("CREATE TABLE tiles(zoom_level, tile_column, tile_row, tile_data)")
        conn.execute("CREATE TABLE metadata(name, value)")
        conn.executemany("INSERT INTO metadata VALUES (?, ?)", [("minzoom", "0"), ("maxzoom", "14")])
        conn.executemany(
            "INSERT INTO tiles VALUES (?, ?, ?, ?)",
            [
                (14, self.rural_tx, (1 << 14) - 1 - self.rural_ty, gzip.compress(self.rural_body)),
                (14, self.urban_tx, (1 << 14) - 1 - self.urban_ty, gzip.compress(self.urban_body)),
                (12, self.rural_tx >> 2, (1 << 12) - 1 - (self.rural_ty >> 2), gzip.compress(self.z12_body)),
            ],
        )
        conn.commit()
        conn.close()

        # ML buildings file covering both rural and urban tiles
        self.ml_path = os.path.join(self.dir, "ml.geojsonl.gz")
        features = [
            # Rural tile: school footprint + neighboring private house
            geojson_feature(lonlat_from_tile_square(300, 300, 100, 100, self.rural_tx, self.rural_ty)),
            geojson_feature(lonlat_from_tile_square(1000, 1000, 80, 60, self.rural_tx, self.rural_ty)),
            # Urban tile: one overlapping OSM (skip!) + one clear neighbor (add!)
            geojson_feature(lonlat_from_tile_square(440, 440, 180, 180, self.urban_tx, self.urban_ty)),
            geojson_feature(lonlat_from_tile_square(1200, 400, 90, 90, self.urban_tx, self.urban_ty)),
        ]
        with gzip.open(self.ml_path, "wt", encoding="utf-8") as fh:
            for f in features:
                fh.write(json.dumps(f) + "\n")

    def test_export_with_ml_buildings_injects_before_building_use_and_updates_sha(self):
        out_dir = os.path.join(self.dir, "out_ml")
        ml_index = mlb.MlBuildings.load(self.ml_path)
        export_mbtiles.export(self.db, out_dir, ml_buildings=ml_index)

        self.assertEqual(export_mbtiles.export.ml_tiles, 2)
        self.assertEqual(export_mbtiles.export.ml_added, 3)

        with open(os.path.join(out_dir, "omt_index_payload.json"), encoding="utf-8") as fh:
            index = json.load(fh)

        # 1. Rural tile: created building layer, 2 ML houses, school POI classified as "education"!
        rural_pbf = os.path.join(out_dir, "omt", "14", str(self.rural_tx), f"{self.rural_ty}.pbf")
        with open(rural_pbf, "rb") as fh:
            rural_written = fh.read()
        uses, rural_b = tbu.buildings_of(rural_written)
        self.assertIsNotNone(rural_b)
        self.assertEqual(len(uses.get("education", [])), 1)
        self.assertEqual(len(uses.get(None, [])), 1)
        for feat in rural_b.decoded():
            self.assertEqual(rural_b.props(feat)["render_height"], 4)
            self.assertEqual(rural_b.props(feat)["render_min_height"], 0)
        self.assertEqual(
            index["tiles"][f"14/{self.rural_tx}/{self.rural_ty}"]["sha256"],
            hashlib.sha256(rural_written).hexdigest(),
        )

        # 2. Urban tile: OSM house untouched + 1 ML neighbor added (overlapping skipped!)
        urban_pbf = os.path.join(out_dir, "omt", "14", str(self.urban_tx), f"{self.urban_ty}.pbf")
        with open(urban_pbf, "rb") as fh:
            urban_written = fh.read()
        urban_b = decode_layers(urban_written)["building"]
        feats = urban_b.decoded()
        self.assertEqual(len(feats), 2)
        self.assertEqual(urban_b.props(feats[0])["render_height"], 12)
        self.assertEqual(urban_b.props(feats[1])["render_height"], 4)
        self.assertEqual(
            index["tiles"][f"14/{self.urban_tx}/{self.urban_ty}"]["sha256"],
            hashlib.sha256(urban_written).hexdigest(),
        )

        # 3. z12 tile untouched
        z12_pbf = os.path.join(out_dir, "omt", "12", str(self.rural_tx >> 2), f"{self.rural_ty >> 2}.pbf")
        with open(z12_pbf, "rb") as fh:
            self.assertEqual(fh.read(), self.z12_body)

    def test_export_without_ml_buildings_unchanged_and_cli_flag(self):
        out_plain = os.path.join(self.dir, "out_plain")
        export_mbtiles.export(self.db, out_plain)
        rural_plain = os.path.join(out_plain, "omt", "14", str(self.rural_tx), f"{self.rural_ty}.pbf")
        with open(rural_plain, "rb") as fh:
            self.assertEqual(fh.read(), self.rural_body)

        # Passing path string directly to export(..., ml_buildings=path) also works
        out_path_str = os.path.join(self.dir, "out_path_str")
        export_mbtiles.export(self.db, out_path_str, ml_buildings=self.ml_path)
        self.assertEqual(export_mbtiles.export.ml_added, 3)

        # CLI --ml-buildings flag works end-to-end
        out_cli = os.path.join(self.dir, "out_cli")
        script = os.path.join(os.path.dirname(os.path.abspath(__file__)), "export_mbtiles.py")
        proc = subprocess.run(
            [sys.executable, script, self.db, out_cli, "--ml-buildings", self.ml_path],
            capture_output=True, text=True, check=True,
        )
        self.assertIn("ML-дома", proc.stdout)
        rural_cli = os.path.join(out_cli, "omt", "14", str(self.rural_tx), f"{self.rural_ty}.pbf")
        with open(rural_cli, "rb") as fh:
            self.assertIn("building", decode_layers(fh.read()))


if __name__ == "__main__":
    unittest.main()
