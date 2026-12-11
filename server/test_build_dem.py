"""Рельеф: сетка рамки, terrarium, PNG и сборка на маленькой синтетической горе."""

import hashlib
import json
import math
import os
import shutil
import struct
import sys
import tempfile
import unittest
import zlib

import build_dem as bd
import tile_buckets as tb

# Чимган с окрестностями: три тайла z5–z7, достаточно для всей сборки.
TINY = (69.9, 41.4, 70.2, 41.6)
PEAK = (70.03, 41.5, 3309.0)


def lonlat(z, x, y, px, py):
    n = 1 << z
    lon = (x + (px + 0.5) / bd.TILE_SIZE) / n * 360.0 - 180.0
    merc = math.pi * (1 - 2 * (y + (py + 0.5) / bd.TILE_SIZE) / n)
    return lon, math.degrees(math.atan(math.sinh(merc)))


def mountain(lon, lat):
    distance = math.hypot((lon - PEAK[0]) * math.cos(math.radians(lat)), lat - PEAK[1])
    return 600.0 + (PEAK[2] - 600.0) * math.exp(-(distance / 0.15) ** 2)


def mapbox_encode(metres):
    value = int((metres + 10000) / 0.1)
    return value >> 16, (value >> 8) & 0xFF, value & 0xFF


def synthetic_tile(z, x, y, height=mountain, encode=bd.terrarium_encode):
    rgb = bytearray()
    for py in range(bd.TILE_SIZE):
        for px in range(bd.TILE_SIZE):
            rgb += bytes(encode(height(*lonlat(z, x, y, px, py))))
    return bd.png_encode(bd.TILE_SIZE, bd.TILE_SIZE, bytes(rgb))


def write_source(root, bbox=TINY, zooms=(5, 7), height=mountain, skip=(), encode=bd.terrarium_encode):
    for z, x, y in bd.tiles_in(bbox, *zooms):
        if (z, x, y) in skip:
            continue
        folder = os.path.join(root, str(z), str(x))
        os.makedirs(folder, exist_ok=True)
        with open(os.path.join(folder, f"{y}.png"), "wb") as handle:
            handle.write(synthetic_tile(z, x, y, height, encode))


def filtered_png(width, height, rgb, filters):
    """PNG RGB, где строки идут разными фильтрами — проверка декодера."""
    stride, bpp = width * 3, 3
    raw = bytearray()
    prev = bytes(stride)
    for row in range(height):
        line = rgb[row * stride:(row + 1) * stride]
        kind = filters[row % len(filters)]
        out = bytearray()
        for i in range(stride):
            a = line[i - bpp] if i >= bpp else 0
            b = prev[i]
            c = prev[i - bpp] if i >= bpp else 0
            if kind == 0:
                pred = 0
            elif kind == 1:
                pred = a
            elif kind == 2:
                pred = b
            elif kind == 3:
                pred = (a + b) >> 1
            else:
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                pred = a if pa <= pb and pa <= pc else (b if pb <= pc else c)
            out.append((line[i] - pred) & 0xFF)
        raw += bytes([kind]) + out
        prev = line
    return (bd.PNG_SIGNATURE + bd._chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
            + bd._chunk(b"IDAT", zlib.compress(bytes(raw))) + bd._chunk(b"IEND", b""))


class GridTests(unittest.TestCase):
    def test_default_frame_counts(self):
        # Числа из docs/plan_relief_2026-12-11.md.
        counts = {z: len(bd.tiles_in(bd.BBOX, z, z)) for z in range(5, 11)}
        self.assertEqual(counts, {5: 6, 6: 15, 7: 40, 8: 126, 9: 486, 10: 1802})
        self.assertEqual(len(bd.tiles_in(bd.BBOX, bd.MIN_ZOOM, bd.MAX_ZOOM)), 2475)

    def test_frame_covers_the_mountains(self):
        # Чимган, Камчик, Алай у Оша, Гиссар у Денау — внутри рамки.
        for lon, lat in ((70.03, 41.5), (70.5, 41.05), (72.8, 40.5), (67.9, 38.3), (73.1, 39.5)):
            x, y = bd.tile_xy(lon, lat, 10)
            x0, x1, y0, y1 = bd.tile_range(bd.BBOX, 10)
            self.assertTrue(x0 <= x <= x1 and y0 <= y <= y1, (lon, lat))

    def test_relief_buckets_stay_few(self):
        # Свой зум корзины: z10 не раскидывается по корзине на тайл.
        keys = {f"{z}/{x}/{y}": "00" * 32 for z, x, y in bd.tiles_in(bd.BBOX, bd.MIN_ZOOM, bd.MAX_ZOOM)}
        buckets = tb.buckets_for(keys, 1, bd.BUCKET_ZOOM)
        self.assertLessEqual(len(buckets), 41)
        self.assertLess(max(len(blob) for blob in buckets.values()), 4096)


class TerrariumTests(unittest.TestCase):
    def test_round_trip_to_a_256th_of_a_metre(self):
        for metres in (-28.0, 0.0, 455.5, 3309.0, 7134.25):
            self.assertAlmostEqual(bd.terrarium_decode(*bd.terrarium_encode(metres)), metres, delta=1 / 256)

    def test_mapbox_encoding_is_out_of_range(self):
        # 0 м в кодировке mapbox, прочитанные как terrarium, — далеко за низом.
        self.assertLess(bd.terrarium_decode(*mapbox_encode(0)), bd.ELEVATION_RANGE[0])


class PngTests(unittest.TestCase):
    def test_every_filter_decodes(self):
        rgb = bytes((i * 37 + j * 11) & 0xFF for i in range(9) for j in range(12))
        png = filtered_png(4, 9, rgb, [0, 1, 2, 3, 4])
        self.assertEqual(bd.png_rgb(png), (4, 9, rgb))

    def test_header_and_damage(self):
        png = bd.png_encode(2, 1, b"\x01\x02\x03\x04\x05\x06")
        self.assertEqual(bd.png_header(png), (2, 1, 8, 2, 0))
        with self.assertRaises(ValueError):
            bd.png_header(b"GIF89a" + png[6:])
        with self.assertRaises(ValueError):
            bd.png_rgb(png[:-20])

    def test_tile_shape_is_checked(self):
        with self.assertRaises(ValueError):
            bd.check_tile(bd.png_encode(2, 1, bytes(6)))


class PlanTests(unittest.TestCase):
    def test_plan_lists_each_tile_once_and_skips_downloaded(self):
        with tempfile.TemporaryDirectory() as dest:
            text = bd.plan(dest, TINY, 5, 7)
            wanted = bd.tiles_in(TINY, 5, 7)
            self.assertEqual(text.count("url = "), len(wanted))
            self.assertIn('url = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/5/22/11.png"', text)
            z, x, y = wanted[0]
            os.makedirs(os.path.join(dest, str(z), str(x)))
            with open(os.path.join(dest, str(z), str(x), f"{y}.png"), "wb") as handle:
                handle.write(b"x")
            self.assertEqual(bd.plan(dest, TINY, 5, 7).count("url = "), len(wanted) - 1)


class BuildTests(unittest.TestCase):
    def test_synthetic_mountain_builds_a_signed_ready_index(self):
        with tempfile.TemporaryDirectory() as src, tempfile.TemporaryDirectory() as out:
            write_source(src)
            payload, total, missing = bd.build(src, out, 7, TINY, 5, 7)
            self.assertEqual(missing, 0)
            self.assertEqual(payload["encoding"], "terrarium")
            self.assertEqual((payload["minzoom"], payload["maxzoom"], payload["ext"]), (5, 7, "png"))
            self.assertEqual(len(payload["tiles"]), len(bd.tiles_in(TINY, 5, 7)))
            low, high = payload["elevation"]
            self.assertGreater(high, 2500)
            self.assertLess(low, 1000)
            written = 0
            for key, meta in payload["tiles"].items():
                with open(os.path.join(out, "dem", key + ".png"), "rb") as handle:
                    data = handle.read()
                self.assertEqual(hashlib.sha256(data).hexdigest(), meta["sha256"])
                self.assertEqual(len(data), meta["bytes"])
                written += len(data)
            self.assertEqual(written, total)
            with open(os.path.join(out, "dem_index_payload.json"), encoding="utf-8") as handle:
                self.assertEqual(json.load(handle), payload)
            # Индекс годится корзинам выпуска как есть.
            self.assertEqual(len(tb.tiles_from_payload(payload)), len(payload["tiles"]))

    @unittest.skipUnless(shutil.which("cwebp"), "нет cwebp")
    def test_webp_variant_indexes_the_webp_bytes(self):
        with tempfile.TemporaryDirectory() as src, tempfile.TemporaryDirectory() as out:
            write_source(src)
            payload, _, _ = bd.build(src, out, 7, TINY, 5, 7, webp=True)
            self.assertEqual(payload["ext"], "webp")
            key, meta = next(iter(sorted(payload["tiles"].items())))
            with open(os.path.join(out, "dem", key + ".webp"), "rb") as handle:
                data = handle.read()
            self.assertEqual(data[:4] + data[8:12], b"RIFFWEBP")
            self.assertEqual(hashlib.sha256(data).hexdigest(), meta["sha256"])

    def test_build_is_deterministic(self):
        with tempfile.TemporaryDirectory() as src, tempfile.TemporaryDirectory() as a, \
                tempfile.TemporaryDirectory() as b:
            write_source(src)
            bd.build(src, a, 7, TINY, 5, 7)
            bd.build(src, b, 7, TINY, 5, 7)
            with open(os.path.join(a, "dem_index_payload.json"), "rb") as one, \
                    open(os.path.join(b, "dem_index_payload.json"), "rb") as two:
                self.assertEqual(one.read(), two.read())

    def test_missing_tiles_stop_the_build_unless_allowed(self):
        with tempfile.TemporaryDirectory() as src, tempfile.TemporaryDirectory() as out:
            gap = bd.tiles_in(TINY, 7, 7)[0]
            write_source(src, skip={gap})
            with self.assertRaises(SystemExit):
                bd.build(src, out, 7, TINY, 5, 7)
            payload, _, missing = bd.build(src, out, 7, TINY, 5, 7, allow_missing=True)
            self.assertEqual(missing, 1)
            self.assertNotIn("/".join(map(str, gap)), payload["tiles"])

    def test_wrong_encoding_is_refused(self):
        # Тайлы mapbox-кодировки: заголовок тот же, высоты — бессмыслица.
        with tempfile.TemporaryDirectory() as src, tempfile.TemporaryDirectory() as out:
            write_source(src, encode=mapbox_encode)
            with self.assertRaises(SystemExit):
                bd.build(src, out, 7, TINY, 5, 7)

    def test_deep_bathymetry_and_void_spikes_pass(self):
        # Дно Каспия в тайлах z5–z6 и провалы-пустоты SRTM до −2690 м — в реальных данных (замер 11.12).
        def deep(lon, lat):
            return -2600.0 if abs(lon - 70.0) < 0.05 and abs(lat - 41.45) < 0.05 else mountain(lon, lat)
        with tempfile.TemporaryDirectory() as src, tempfile.TemporaryDirectory() as out:
            write_source(src, height=deep)
            payload, _, _ = bd.build(src, out, 7, TINY, 5, 7)
            self.assertLess(payload["elevation"][0], -500)

    def test_index_must_match_the_app_style(self):
        sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "omt"))
        import make_style
        source = make_style.relief_source("")
        full = {"minzoom": bd.MIN_ZOOM, "maxzoom": bd.MAX_ZOOM, "bounds": list(bd.BBOX),
                "encoding": bd.ENCODING, "tileSize": bd.TILE_SIZE}
        self.assertEqual(bd.style_mismatch(full, source), [])
        with tempfile.TemporaryDirectory() as src, tempfile.TemporaryDirectory() as out:
            write_source(src)
            payload, _, _ = bd.build(src, out, 7, TINY, 5, 7)
        diff = bd.style_mismatch(payload, source)
        self.assertTrue(any(d.startswith("maxzoom") for d in diff), diff)
        self.assertTrue(any(d.startswith("bounds") for d in diff), diff)
        self.assertTrue(bd.style_mismatch(dict(full, encoding="mapbox"), source))

    def test_flat_source_is_refused(self):
        with tempfile.TemporaryDirectory() as src, tempfile.TemporaryDirectory() as out:
            write_source(src, height=lambda lon, lat: 400.0)
            with self.assertRaises(SystemExit):
                bd.build(src, out, 7, TINY, 5, 7)

    def test_terrarium_encode_carries_across_byte_boundary(self):
        # 0.999 округляется к 1.000 м (перенос из B в G), а не сбрасывается в 0.000.
        r, g, b = bd.terrarium_encode(0.999)
        self.assertAlmostEqual(bd.terrarium_decode(r, g, b), 1.0, places=2)

    def test_truncated_crc_and_missing_palette_are_rejected(self):
        png = bd.png_encode(2, 2, bytes([128, 0, 0] * 4))
        with self.assertRaises(ValueError):
            bd.png_rgb(png[:-2])
        # Индексный PNG без чанка PLTE обязан падать ValueError, а не молча пропускать пиксели.
        ihdr = struct.pack(">IIBBBBB", 2, 2, 8, 3, 0, 0, 0)
        idat = zlib.compress(b"\x00\x00\x00\x00\x00\x00")
        bad_indexed = bd.PNG_SIGNATURE + bd._chunk(b"IHDR", ihdr) + bd._chunk(b"IDAT", idat) + bd._chunk(b"IEND", b"")
        with self.assertRaises(ValueError):
            bd.png_rgb(bad_indexed)


if __name__ == "__main__":
    unittest.main()
