#!/usr/bin/env python3
"""Unit tests for /api/search venue decoding, cell keys, RU/UZ folding, and 429 sync."""
import io
import json
import os
import subprocess
import sys
import tempfile
import unittest

SERVER_DIR = os.path.dirname(os.path.abspath(__file__))
if SERVER_DIR not in sys.path:
    sys.path.insert(0, SERVER_DIR)

import api
import search_names


class _FakeSearchHandler(api.Handler):
    """In-memory Handler harness to invoke _search without binding a TCP socket."""

    def __init__(self, path, headers=None, ip="198.51.100.10"):
        self.path = path
        self.headers = headers or {}
        self._client_ip = ip
        self.status_code = None
        self.response_headers = {}
        self.wfile = io.BytesIO()

    def _ip(self):
        return self._client_ip

    def send_response(self, code, message=None):
        self.status_code = code

    def send_header(self, keyword, value):
        self.response_headers[keyword] = value

    def end_headers(self):
        pass


class SearchApiTest(unittest.TestCase):
    def setUp(self):
        self.tmp_dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp_dir.cleanup)
        self._saved_dir = api.SEARCH_ROADS_DIR
        api.SEARCH_ROADS_DIR = self.tmp_dir.name
        self.addCleanup(setattr, api, "SEARCH_ROADS_DIR", self._saved_dir)
        self._clear_cache()

    def _clear_cache(self):
        with api._search_cache_lock:
            api._search_cache.clear()

    def _write_book(self, filename, venues):
        path = os.path.join(self.tmp_dir.name, filename)
        with open(path, "w", encoding="utf-8") as f:
            json.dump({"version": 1, "venues": venues}, f, ensure_ascii=False)
        self._clear_cache()
        return path

    def test_default_search_roads_dir_and_env_override(self):
        # Without RADARMAP_ROADS_DIR env override, default must be /opt/radarmap/www/roads.
        env_clean = {k: v for k, v in os.environ.items() if k != "RADARMAP_ROADS_DIR"}
        default_out = subprocess.check_output(
            [sys.executable, "-c", "import api; print(api.SEARCH_ROADS_DIR)"],
            cwd=SERVER_DIR,
            env=env_clean,
            text=True,
        ).strip()
        self.assertEqual(default_out, "/opt/radarmap/www/roads")

        env_override = dict(env_clean, RADARMAP_ROADS_DIR="/tmp/custom_roads")
        override_out = subprocess.check_output(
            [sys.executable, "-c", "import api; print(api.SEARCH_ROADS_DIR)"],
            cwd=SERVER_DIR,
            env=env_override,
            text=True,
        ).strip()
        self.assertEqual(override_out, "/tmp/custom_roads")

    def test_cell_key_matches_search_names_and_road_directory(self):
        coords = [
            ("Tashkent", 41.3264, 69.2375, "262_498"),
            ("Urgench", 41.5500, 60.6300, "263_481"),
            ("Samarkand", 39.6542, 66.9597, "259_493"),
            ("Nukus", 42.4600, 59.6166, "264_479"),
        ]
        for label, lat, lon, expected_cell in coords:
            with self.subTest(city=label):
                self.assertEqual(api._search_cell(lat, lon), expected_cell)
                self.assertEqual(api._search_cell(lat, lon), search_names._cell(lat, lon, 0.5))
                files = api._search_files_for(lat, lon)
                self.assertEqual(
                    files,
                    [
                        os.path.join(self.tmp_dir.name, "road2_search_country.json"),
                        os.path.join(self.tmp_dir.name, f"road2_{expected_cell}_v.json"),
                    ],
                )

    def test_coordinate_decoding_not_swapped_for_tashkent_and_urgench(self):
        # Build rows using search_names.payload_row (canonical builder: input lon, lat -> output [code, name, lat*1e5, lon*1e5])
        tashkent_row = search_names.payload_row((14, "Метро Чорсу", 69.23770, 41.32630, ["Chorsu"], []))
        urgench_row = search_names.payload_row((15, "Ургенч", 60.63333, 41.55000, ["Urganch"], []))

        self._write_book("road2_search_country.json", [urgench_row])
        tashkent_cell = search_names._cell(41.32630, 69.23770, 0.5)
        self._write_book(f"road2_{tashkent_cell}_v.json", [tashkent_row])

        tash_res = api.search_directory_query("Chorsu", lat=41.3264, lon=69.2375, limit=5)
        self.assertEqual(len(tash_res), 1)
        self.assertEqual(tash_res[0]["title"], "Метро Чорсу")
        self.assertAlmostEqual(tash_res[0]["lat"], 41.32630, places=4)
        self.assertAlmostEqual(tash_res[0]["lon"], 69.23770, places=4)
        self.assertLess(tash_res[0]["dist_m"], 50)

        urg_res = api.search_directory_query("Urganch", lat=41.5502, lon=60.6330, limit=5)
        self.assertEqual(len(urg_res), 1)
        self.assertEqual(urg_res[0]["title"], "Ургенч")
        self.assertAlmostEqual(urg_res[0]["lat"], 41.55000, places=4)
        self.assertAlmostEqual(urg_res[0]["lon"], 60.63333, places=4)
        self.assertLess(urg_res[0]["dist_m"], 100)

    def test_ru_uz_latin_cyrillic_folding_matches_search_names_and_ranks_correctly(self):
        pairs = [
            ("Новза", "Novza"),
            ("Ўзбекистон", "Oʻzbekiston"),
            ("Ўзбекистон", "O'zbekiston"),
            ("Хамза", "Hamza"),
            ("Самарканд", "Samarqand"),
            ("Ташкент", "Toshkent"),
            ("Қўқон", "Qo'qon"),
            ("Жиззах", "Jizzax"),
        ]
        for left, right in pairs:
            self.assertEqual(api._fold_search(left), search_names.fold(left))
            self.assertEqual(api._fold_search(right), search_names.fold(right))
            self.assertEqual(api._fold_search(left), api._fold_search(right))

        # Verify ranking: exact primary > primary prefix / exact alias > word boundary > substring
        tashkent_cell = api._search_cell(41.31, 69.24)
        self._write_book(
            f"road2_{tashkent_cell}_v.json",
            [
                [14, "Мегановза", round(41.3101 * 1e5), round(69.2401 * 1e5), [], []],          # substring (rank 1)
                [14, "Метро Новза", round(41.3102 * 1e5), round(69.2402 * 1e5), [], []],        # word boundary (rank 2)
                [14, "Новза Сити", round(41.3103 * 1e5), round(69.2403 * 1e5), [], []],         # prefix primary (rank 3)
                [14, "Новза", round(41.3150 * 1e5), round(69.2450 * 1e5), ["Novza"], ["Хамза"]],  # exact primary (rank 4)
            ],
        )

        res_lat = api.search_directory_query("Novza", lat=41.31, lon=69.24, limit=10)
        self.assertEqual(
            [r["title"] for r in res_lat],
            ["Новза", "Новза Сити", "Метро Новза", "Мегановза"],
        )

        # Old name search (former metro name Хамза -> Новза)
        res_old = api.search_directory_query("Hamza", lat=41.31, lon=69.24, limit=5)
        self.assertEqual([r["title"] for r in res_old], ["Новза"])

    def test_empty_and_short_queries_and_distance_sorting(self):
        self.assertEqual(api.search_directory_query(""), [])
        self.assertEqual(api.search_directory_query("   "), [])
        self.assertEqual(api.search_directory_query("a"), [])
        self.assertEqual(api.search_directory_query("ч"), [])

        # In-memory HTTP handler returns 400 on short query and 200 sorted by distance on equal rank
        short_handler = _FakeSearchHandler("/api/search?q=a")
        short_handler._search()
        self.assertEqual(short_handler.status_code, 400)

        tashkent_cell = api._search_cell(41.3264, 69.2375)
        self._write_book(
            f"road2_{tashkent_cell}_v.json",
            [
                [10, "Korzinka Far", round(41.3400 * 1e5), round(69.2375 * 1e5), [], []],
                [10, "Korzinka Near", round(41.3268 * 1e5), round(69.2375 * 1e5), [], []],
                [10, "Korzinka Mid", round(41.3310 * 1e5), round(69.2375 * 1e5), [], []],
            ],
        )

        ok_handler = _FakeSearchHandler("/api/search?q=korzinka&lat=41.3264&lon=69.2375&limit=5")
        ok_handler._search()
        self.assertEqual(ok_handler.status_code, 200)
        payload = json.loads(ok_handler.wfile.getvalue().decode("utf-8"))
        titles = [item["title"] for item in payload["results"]]
        dists = [item["dist_m"] for item in payload["results"]]
        self.assertEqual(titles, ["Korzinka Near", "Korzinka Mid", "Korzinka Far"])
        self.assertEqual(dists, sorted(dists))
        self.assertLess(dists[0], 100)

    def test_rate_limited_helper_and_too_soon_wait_from_main(self):
        self.assertEqual(api.too_soon_wait([], 1000.0), 0)
        self.assertEqual(api.too_soon_wait([950.0], 1000.0, pause=120), 70)
        self.assertEqual(api.too_soon_wait([800.0], 1000.0, pause=120), 0)

        h = _FakeSearchHandler("/api/report")
        h._rate_limited(api.RATE_TOO_SOON, retry_after=45)
        self.assertEqual(h.status_code, 429)
        body = json.loads(h.wfile.getvalue().decode("utf-8"))
        self.assertEqual(body, {"error": "rate_limited", "reason": "too_soon", "retry_after": 45})


if __name__ == "__main__":
    unittest.main(verbosity=2)
