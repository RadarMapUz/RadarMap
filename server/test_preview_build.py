#!/usr/bin/env python3
"""Тесты предпросмотра квартала. Без сети и без сервера.

Проверяется главным образом то, чего быть НЕ должно: тайл вне рамки или
чужого задания не отдаётся, путь не уходит из каталога предпросмотров, две
сборки не идут разом, парк, накрывший рамку без единой вершины в ней, не
теряется. Последний класс гонит настоящий build_roads.py на трёх дорогах.

    python3 -m unittest test_preview_build
"""
import importlib.util
import json
import os
import shutil
import tempfile
import threading
import time
import unittest

import preview_build as pb

HERE = os.path.dirname(os.path.abspath(__file__))
BUILD_ROADS = os.path.join(HERE, "build_roads.py")

# Ташкент, перекрёсток в центре: тайл z15 (22690, 12248).
LAT, LON = 41.31, 69.28
TILE = (22690, 12248)


def feature(geometry, properties=None, osm_id=None):
    """Строка как в выгрузке osmium: RFC 8142, байт 0x1E в начале."""
    body = {"type": "Feature"}
    if osm_id:
        body["id"] = osm_id
    body["geometry"] = geometry
    body["properties"] = properties or {}
    return "\x1e" + json.dumps(body, ensure_ascii=False, separators=(",", ":")) + "\n"


def line(coords, **props):
    return feature({"type": "LineString", "coordinates": coords}, props)


def point(lon, lat, **props):
    return feature({"type": "Point", "coordinates": [lon, lat]}, props)


def polygon(ring, **props):
    return feature({"type": "MultiPolygon", "coordinates": [[ring]]}, props)


def square(lon, lat, half):
    return [[lon - half, lat - half], [lon + half, lat - half], [lon + half, lat + half],
            [lon - half, lat + half], [lon - half, lat - half]]


class TilesTests(unittest.TestCase):
    def test_tashkent_point(self):
        tiles = pb.tiles_for_box(LAT - 0.0001, LON - 0.0001, LAT + 0.0001, LON + 0.0001)
        self.assertEqual(tiles, {TILE})

    def test_same_scheme_as_the_build(self):
        # Тайл предпросмотра обязан совпасть с тем, что пишет build_mvt.
        import mvt
        for lat, lon in ((41.31, 69.28), (39.65, 66.96), (40.78, 72.34)):
            tiles = pb.tiles_for_box(lat - 1e-5, lon - 1e-5, lat + 1e-5, lon + 1e-5)
            self.assertEqual(tiles, {mvt.tile_of(lat, lon, 15)})

    def test_xyz_rows_grow_southward(self):
        north = pb.tiles_for_box(41.40, 69.28, 41.4001, 69.2801)
        south = pb.tiles_for_box(41.20, 69.28, 41.2001, 69.2801)
        self.assertLess(next(iter(north))[1], next(iter(south))[1])

    def test_exact_tile_bounds_give_one_tile(self):
        south, west, north, east = pb.tile_bounds(*TILE)
        self.assertEqual(pb.tiles_for_box(south, west, north, east), {TILE})

    def test_three_by_three_is_allowed(self):
        x, y = TILE
        south = pb.tile_bounds(x, y + 1)[0]
        west = pb.tile_bounds(x - 1, y)[1]
        north = pb.tile_bounds(x, y - 1)[2]
        east = pb.tile_bounds(x + 1, y)[3]
        tiles = pb.tiles_for_box(south + 1e-6, west + 1e-6, north - 1e-6, east - 1e-6)
        self.assertEqual(len(tiles), 9)

    def test_more_than_nine_is_refused(self):
        with self.assertRaises(ValueError) as caught:
            pb.tiles_for_box(41.28, 69.24, 41.34, 69.32)
        self.assertIn("приблизьте карту", str(caught.exception))

    def test_garbage_box_is_refused(self):
        for box in ((41.32, 69.28, 41.31, 69.29),      # юг севернее севера
                    (41.31, 69.29, 41.32, 69.28),      # запад восточнее востока
                    ("x", 69.28, 41.32, 69.29),
                    (float("nan"), 69.28, 41.32, 69.29),
                    (None, 69.28, 41.32, 69.29),
                    (True, 69.28, 41.32, 69.29)):
            with self.assertRaises(ValueError):
                pb.tiles_for_box(*box)

    def test_margin_is_about_three_hundred_metres(self):
        south, west, north, east = pb.tile_bounds(*TILE)
        b_south, b_west, b_north, b_east = pb.box_with_margin({TILE})
        self.assertAlmostEqual((south - b_south) * 111_320, 300, delta=1)
        self.assertAlmostEqual((north - b_north) * -111_320, 300, delta=1)
        import math
        kx = 111_320 * math.cos(math.radians(north))
        self.assertGreaterEqual((west - b_west) * kx, 299)
        self.assertGreaterEqual((b_east - east) * kx, 299)


class CutTests(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.work = os.path.join(self.dir, "work")
        self.out = os.path.join(self.dir, "cut")
        os.makedirs(self.work)
        # Рамка ±0,01° вокруг центра — около километра.
        self.box = (LAT - 0.01, LON - 0.01, LAT + 0.01, LON + 0.01)

    def tearDown(self):
        shutil.rmtree(self.dir)

    def write(self, name, rows):
        with open(os.path.join(self.work, name + ".geojsonl"), "w", encoding="utf-8") as handle:
            handle.writelines(rows)

    def read(self, name):
        with open(os.path.join(self.out, name + ".geojsonl"), encoding="utf-8") as handle:
            return handle.readlines()

    def test_inside_stays_outside_goes(self):
        inside = line([[LON, LAT], [LON + 0.001, LAT]], highway="primary", name="Ichkari")
        outside = line([[LON + 0.5, LAT], [LON + 0.501, LAT]], highway="primary", name="Tashqari")
        self.write("roads", [inside, outside])
        result = pb.cut_inputs(self.work, self.out, self.box)
        self.assertEqual(result["roads"], (2, 1))
        # Строка переписана байт в байт, разделитель 0x1E на месте.
        self.assertEqual(self.read("roads"), [inside])

    def test_line_crossing_the_box_without_a_vertex_in_it_stays(self):
        # Длинный прямой отрезок через рамку: обе вершины снаружи.
        crossing = line([[LON - 0.05, LAT], [LON + 0.05, LAT]], highway="trunk")
        touching = line([[LON - 0.05, LAT + 0.02], [LON - 0.005, LAT + 0.005],
                         [LON - 0.05, LAT - 0.02]], highway="secondary")
        self.write("roads", [crossing, touching])
        pb.cut_inputs(self.work, self.out, self.box)
        self.assertEqual(self.read("roads"), [crossing, touching])

    def test_park_covering_the_box_stays(self):
        park = polygon(square(LON, LAT, 0.05), leisure="park")
        pond = polygon(square(LON + 0.3, LAT, 0.001), natural="water")
        self.write("areas", [park, pond])
        pb.cut_inputs(self.work, self.out, self.box)
        self.assertEqual(self.read("areas"), [park])

    def test_points_houses_trees_places(self):
        self.write("points", [point(LON, LAT, highway="traffic_signals"),
                              point(LON, LAT + 0.2, highway="traffic_signals")])
        self.write("houses", [polygon(square(LON + 0.002, LAT, 0.0001), building="yes"),
                              polygon(square(LON + 0.2, LAT, 0.0001), building="yes")])
        self.write("trees", [point(LON - 0.001, LAT, natural="tree"),
                             point(LON - 0.1, LAT, natural="tree")])
        self.write("places", [point(LON, LAT, place="quarter", name="Mahalla")])
        result = pb.cut_inputs(self.work, self.out, self.box)
        self.assertEqual(result, {"points": (2, 1), "houses": (2, 1),
                                  "trees": (2, 1), "places": (1, 1)})

    def test_missing_file_is_skipped(self):
        self.write("roads", [line([[LON, LAT], [LON + 0.001, LAT]], highway="primary")])
        result = pb.cut_inputs(self.work, self.out, self.box)
        self.assertEqual(set(result), {"roads"})
        self.assertFalse(os.path.exists(os.path.join(self.out, "houses.geojsonl")))

    def test_wide_box_applies_to_roads_and_points_only(self):
        far = LON + 0.02    # за узкой рамкой, внутри широкой
        self.write("roads", [line([[far, LAT], [far + 0.001, LAT]], highway="primary")])
        self.write("points", [point(far, LAT, highway="stop")])
        self.write("houses", [polygon(square(far, LAT, 0.0001), building="yes")])
        wide = (LAT - 0.03, LON - 0.03, LAT + 0.03, LON + 0.03)
        result = pb.cut_inputs(self.work, self.out, self.box, wide)
        self.assertEqual(result, {"roads": (1, 1), "points": (1, 1), "houses": (1, 0)})

    def test_odd_numbers_and_broken_lines(self):
        # Высота в координатах — медленный путь; битая строка — мимо.
        with_z = feature({"type": "LineString",
                          "coordinates": [[LON, LAT, 400], [LON + 0.001, LAT, 401], [LON, LAT, 0]]},
                         {"highway": "primary"})
        self.write("roads", [with_z, "\x1e{не json\n", "\n",
                             feature({"type": "LineString", "coordinates": []}, {})])
        result = pb.cut_inputs(self.work, self.out, self.box)
        self.assertEqual(result["roads"], (3, 1))
        self.assertEqual(self.read("roads"), [with_z])

    def test_properties_mentioning_coordinates_do_not_confuse(self):
        tricky = feature({"type": "Point", "coordinates": [LON, LAT]},
                         {"note": 'see "coordinates":[[1,2]]'})
        self.write("points", [tricky])
        self.assertEqual(pb.cut_inputs(self.work, self.out, self.box)["points"], (1, 1))


class CommandTests(unittest.TestCase):
    def test_flags_match_the_cron_for_present_inputs(self):
        with tempfile.TemporaryDirectory() as cut:
            for name in ("roads", "points", "houses"):
                open(os.path.join(cut, name + ".geojsonl"), "w").close()
            command = pb.build_command("/srv/build_roads.py", cut, "/srv/edits.json", "/srv/out",
                                       python="python3")
        self.assertEqual(command[:5], ["nice", "-n", "15", "python3", "/srv/build_roads.py"])
        self.assertEqual(command[5:], [
            "--in", os.path.join(cut, "roads.geojsonl"),
            "--points", os.path.join(cut, "points.geojsonl"),
            "--houses", os.path.join(cut, "houses.geojsonl"),
            "--edits", "/srv/edits.json", "--mvt", "--tiles", "/srv/out"])
        for flag in ("--venues", "--addresses", "--localities", "--areas", "--trees"):
            self.assertNotIn(flag, command)

    def test_no_edits_no_flag(self):
        command = pb.build_command("b.py", "/nowhere", None, "/out", python="python3")
        self.assertNotIn("--edits", command)
        self.assertIn("--in", command)


class HumanErrorTests(unittest.TestCase):
    def test_traceback_shows_only_what_failed(self):
        stderr = ("Traceback (most recent call last):\n  File \"build_roads.py\", line 1\n"
                  "    boom()\nMemoryError: не хватило памяти\n")
        self.assertEqual(pb.human_error(1, stderr), "MemoryError: не хватило памяти")

    def test_plain_message_keeps_last_lines(self):
        stderr = "раз\nдва\nтри\nСТОП: в заведениях нет метро\n"
        self.assertEqual(pb.human_error(1, stderr), "два / три / СТОП: в заведениях нет метро")

    def test_timeout_and_silence(self):
        self.assertIn("240", pb.human_error(None, ""))
        self.assertEqual(pb.human_error(-9, ""), "сборка завершилась с кодом -9")

    def test_long_text_is_cut(self):
        self.assertLessEqual(len(pb.human_error(1, "x" * 5000)), pb.ERROR_MAX_CHARS + 1)


class Clock:
    def __init__(self, now=1_800_000_000.0):
        self.now = now

    def __call__(self):
        return self.now


def arg(command, flag):
    return command[command.index(flag) + 1]


class FakeBuild:
    """Вместо build_roads: пишет фиктивные .mvt в те же пути, что настоящая
    сборка, — все тайлы рамки и один лишний за её пределами."""

    def __init__(self, gate=None, code=0, stderr="", skip=(), report=None):
        self.report = report
        self.gate = gate
        self.code = code
        self.stderr = stderr
        self.skip = set(skip)
        self.calls = []
        self.seen_state = None
        self.jobs = None
        self.token = None

    def __call__(self, command, cwd, timeout):
        self.calls.append((command, cwd, timeout))
        if self.jobs is not None and self.token is not None:
            self.seen_state = self.jobs.status(self.token)["state"]
        self.inputs = sorted(name for name in os.listdir(os.path.dirname(arg(command, "--in")))
                             if name.endswith(".geojsonl"))
        self.focus = arg(command, "--focus-tiles") if "--focus-tiles" in command else None
        self.edits = None
        if "--edits" in command:
            with open(arg(command, "--edits"), encoding="utf-8") as handle:
                self.edits = json.load(handle)
        if self.gate is not None:
            self.gate.wait(5)
        out = arg(command, "--tiles")
        x, y = TILE
        if self.report is not None:
            os.makedirs(out, exist_ok=True)
            with open(os.path.join(out, "edits_report.json"), "w", encoding="utf-8") as handle:
                json.dump(self.report, handle, ensure_ascii=False)
        for tx, ty in ((x, y), (x + 1, y), (x + 5, y)):
            if (tx, ty) in self.skip:
                continue
            folder = os.path.join(out, "mvt", "15", str(tx))
            os.makedirs(folder, exist_ok=True)
            with open(os.path.join(folder, f"{ty}.mvt"), "wb") as handle:
                handle.write(b"\x1a\x00")
        return self.code, "журнал сборки\n", self.stderr


class JobsTests(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.root = os.path.join(self.dir, "previews")
        self.work = os.path.join(self.dir, "work")
        os.makedirs(self.work)
        with open(os.path.join(self.work, "roads.geojsonl"), "w", encoding="utf-8") as handle:
            handle.write(line([[LON, LAT], [LON + 0.001, LAT]], highway="primary"))
        with open(os.path.join(self.work, "houses.geojsonl"), "w", encoding="utf-8") as handle:
            handle.write(polygon(square(LON, LAT, 0.0001), building="yes"))
        self.edits = os.path.join(self.dir, "edits.json")
        with open(self.edits, "w", encoding="utf-8") as handle:
            json.dump({"items": [{"op": "probe"}]}, handle)
        # Два тайла: TILE и сосед справа.
        x, y = TILE
        south, west, north, _ = pb.tile_bounds(x, y)
        east = pb.tile_bounds(x + 1, y)[3]
        self.box = (south + 1e-6, west + 1e-6, north - 1e-6, east - 1e-6)
        self.clock = Clock()

    def tearDown(self):
        shutil.rmtree(self.dir)

    def jobs(self, fake):
        jobs = pb.PreviewJobs(self.root, clock=self.clock, runner=fake, python="python3")
        fake.jobs = jobs
        return jobs

    def run_job(self, fake, edits=None):
        jobs = self.jobs(fake)
        token = jobs.start(self.box, self.edits if edits is None else edits, self.work, BUILD_ROADS)
        fake.token = token
        jobs.join(token, 10)
        return jobs, token

    def test_ready_with_only_box_tiles(self):
        fake = FakeBuild()
        jobs, token = self.run_job(fake)
        status = jobs.status(token)
        x, y = TILE
        self.assertEqual(status["state"], "ready")
        self.assertIsNone(status["error"])
        self.assertEqual(status["tiles"], [[15, x, y], [15, x + 1, y]])
        self.assertEqual(status["started"], self.clock.now)
        self.assertEqual(status["finished"], self.clock.now)
        command, _, timeout = fake.calls[0]
        self.assertEqual(timeout, pb.BUILD_TIMEOUT)
        self.assertEqual(command[:3], ["nice", "-n", "15"])
        self.assertEqual(fake.inputs, ["houses.geojsonl", "roads.geojsonl"])
        self.assertEqual(fake.edits, {"items": [{"op": "probe"}]})
        # Сборка считает только тайлы рамки.
        self.assertEqual(fake.focus, f"{x}:{y},{x + 1}:{y}")
        self.assertFalse(status["cut_reused"])
        self.assertTrue(os.path.isfile(os.path.join(self.root, token, "build.log")))

    def test_next_job_nearby_reuses_the_cut(self):
        fake = FakeBuild()
        jobs, first = self.run_job(fake)
        cut_dir = os.path.dirname(arg(fake.calls[0][0], "--in"))
        token = jobs.start(self.box, self.edits, self.work, BUILD_ROADS)
        jobs.join(token, 10)
        self.assertTrue(jobs.status(token)["cut_reused"])
        self.assertEqual(os.path.dirname(arg(fake.calls[1][0], "--in")), cut_dir)

    def test_new_country_extract_makes_a_new_cut(self):
        fake = FakeBuild()
        jobs, _ = self.run_job(fake)
        roads = os.path.join(self.work, "roads.geojsonl")
        with open(roads, "a", encoding="utf-8") as handle:
            handle.write(line([[LON, LAT + 0.001], [LON + 0.001, LAT + 0.001]], highway="primary"))
        token = jobs.start(self.box, self.edits, self.work, BUILD_ROADS)
        jobs.join(token, 10)
        self.assertFalse(jobs.status(token)["cut_reused"])

    def test_old_cut_is_not_used_and_cuts_are_capped(self):
        fake = FakeBuild()
        jobs, _ = self.run_job(fake)
        self.clock.now += pb.CUT_MAX_AGE + 1
        token = jobs.start(self.box, self.edits, self.work, BUILD_ROADS)
        jobs.join(token, 10)
        self.assertFalse(jobs.status(token)["cut_reused"])
        self.assertEqual(len(os.listdir(os.path.join(self.root, pb.CUTS_DIR))), 1)

    def test_far_box_cuts_again(self):
        fake = FakeBuild()
        jobs, _ = self.run_job(fake)
        x, y = TILE
        south, west, north, east = pb.tile_bounds(x + 6, y)
        token = jobs.start((south + 1e-6, west + 1e-6, north - 1e-6, east - 1e-6),
                           self.edits, self.work, BUILD_ROADS)
        jobs.join(token, 10)
        self.assertFalse(jobs.status(token)["cut_reused"])

    def test_report_keeps_only_edits_inside_the_box(self):
        inside = {"id": 1, "version": 2, "kind": "lanes", "geom": [LON, LAT], "props": {}}
        line_inside = {"id": 2, "version": 1, "kind": "road_attrs",
                       "geom": [[LON, LAT], [LON + 0.0005, LAT]], "props": {}}
        outside = {"id": 3, "version": 1, "kind": "lanes", "geom": [LON + 1.0, LAT + 1.0], "props": {}}
        report = [{"id": 1, "version": 2, "applied": True, "reason": ""},
                  {"id": 2, "version": 1, "applied": False, "reason": "под линией правки нет дороги"},
                  {"id": 3, "version": 1, "applied": False, "reason": "дальше 25 м от дороги"}]
        jobs, token = self.run_job(FakeBuild(report=report), [inside, line_inside, outside])
        status = jobs.status(token)
        self.assertEqual([row["id"] for row in status["report"]], [1, 2])
        self.assertEqual(status["report"][1]["reason"], "под линией правки нет дороги")

    def test_search_only_edits_are_not_in_the_preview_report(self):
        venue = {"id": 4, "version": 1, "kind": "venue", "geom": [LON, LAT], "props": {}}
        lanes = {"id": 5, "version": 1, "kind": "lanes", "geom": [LON, LAT], "props": {}}
        report = [{"id": 4, "version": 1, "applied": False, "reason": "место не найдено"},
                  {"id": 5, "version": 1, "applied": True, "reason": ""}]
        jobs, token = self.run_job(FakeBuild(report=report), [venue, lanes])
        self.assertEqual([row["id"] for row in jobs.status(token)["report"]], [5])

    def test_report_works_with_an_edits_file_too(self):
        report = [{"id": 1, "version": 1, "applied": True, "reason": ""}]
        with open(self.edits, "w", encoding="utf-8") as handle:
            json.dump({"items": [{"id": 1, "kind": "lanes", "geom": [LON, LAT]}]}, handle)
        jobs, token = self.run_job(FakeBuild(report=report))
        self.assertEqual(jobs.status(token)["report"], report)

    def test_no_report_file_means_empty_report(self):
        jobs, token = self.run_job(FakeBuild())
        self.assertEqual(jobs.status(token)["report"], [])

    def test_status_passes_through_building(self):
        fake = FakeBuild()
        self.run_job(fake)
        self.assertEqual(fake.seen_state, "building")

    def test_tile_written_outside_box_is_not_listed_or_served(self):
        fake = FakeBuild(skip={(TILE[0] + 1, TILE[1])})
        jobs, token = self.run_job(fake)
        x, y = TILE
        self.assertEqual(jobs.status(token)["tiles"], [[15, x, y]])
        self.assertIsNone(jobs.tile_path(token, 15, x + 5, y))      # файл есть, но не из рамки
        self.assertIsNone(jobs.tile_path(token, 15, x + 1, y))      # из рамки, но не записан

    def test_tile_path_serves_box_tiles(self):
        jobs, token = self.run_job(FakeBuild())
        x, y = TILE
        path = jobs.tile_path(token, 15, x, y)
        self.assertTrue(path.endswith(os.path.join(token, "tiles", "mvt", "15", str(x), f"{y}.mvt")))
        self.assertTrue(os.path.isfile(path))
        # Числа из адреса приходят строками.
        self.assertEqual(jobs.tile_path(token, "15", str(x), str(y)), path)

    def test_tile_path_rejects_bad_input(self):
        jobs, token = self.run_job(FakeBuild())
        x, y = TILE
        other = "0123456789abcdef"
        for args in ((other, 15, x, y),
                     ("../" + token[3:], 15, x, y),
                     (token + "/..", 15, x, y),
                     ("../../etc/passwd", 15, x, y),
                     (token.upper(), 15, x, y),
                     (token + "\n", 15, x, y),
                     (token, 15, x, f"{y}\n"),
                     (None, 15, x, y),
                     (token, 14, x, y),
                     (token, 15, "../" + str(x), y),
                     (token, 15, x, f"{y}/../{y}"),
                     (token, 15, -x, y),
                     (token, 15, x, 1.5),
                     (token, 15, True, y),
                     (token, "15.0", x, y)):
            self.assertIsNone(jobs.tile_path(*args), args)
        self.assertIsNone(jobs.status(other))
        self.assertIsNone(jobs.status("../" + token))

    def test_symlink_out_of_root_is_not_served(self):
        jobs, token = self.run_job(FakeBuild())
        x, y = TILE
        target = os.path.join(self.dir, "secret.mvt")
        with open(target, "wb") as handle:
            handle.write(b"secret")
        path = os.path.join(self.root, token, "tiles", "mvt", "15", str(x), f"{y}.mvt")
        os.remove(path)
        os.symlink(target, path)
        self.assertIsNone(jobs.tile_path(token, 15, x, y))

    def test_second_job_while_first_runs_is_refused(self):
        gate = threading.Event()
        fake = FakeBuild(gate=gate)
        jobs = self.jobs(fake)
        first = jobs.start(self.box, self.edits, self.work, BUILD_ROADS)
        with self.assertRaises(pb.PreviewBusy) as caught:
            jobs.start(self.box, self.edits, self.work, BUILD_ROADS)
        self.assertIn("уже собирается", str(caught.exception))
        gate.set()
        jobs.join(first, 10)
        self.assertEqual(jobs.status(first)["state"], "ready")
        # Первое кончилось — следующее можно.
        second = jobs.start(self.box, self.edits, self.work, BUILD_ROADS)
        jobs.join(second, 10)
        self.assertEqual(jobs.status(second)["state"], "ready")
        self.assertNotEqual(first, second)

    def test_big_box_is_refused_before_anything_starts(self):
        fake = FakeBuild()
        jobs = self.jobs(fake)
        with self.assertRaises(ValueError):
            jobs.start((41.28, 69.24, 41.34, 69.32), self.edits, self.work, BUILD_ROADS)
        self.assertEqual(fake.calls, [])
        self.assertFalse(os.path.exists(self.root))

    def test_edits_given_as_list(self):
        fake = FakeBuild()
        self.run_job(fake, edits=[{"op": "a"}, {"op": "b"}])
        self.assertEqual(fake.edits, {"items": [{"op": "a"}, {"op": "b"}]})

    def test_build_failure_is_human_text(self):
        stderr = "Traceback (most recent call last):\n  File \"x\"\nKeyError: 'cls'\n"
        jobs, token = self.run_job(FakeBuild(code=1, stderr=stderr))
        status = jobs.status(token)
        self.assertEqual(status["state"], "failed")
        self.assertEqual(status["error"], "KeyError: 'cls'")
        self.assertEqual(status["tiles"], [])
        self.assertIsNone(jobs.tile_path(token, 15, *TILE))

    def test_timeout_is_failure(self):
        jobs, token = self.run_job(FakeBuild(code=None))
        status = jobs.status(token)
        self.assertEqual(status["state"], "failed")
        self.assertIn("не уложилась", status["error"])

    def test_no_roads_extract_is_failure(self):
        os.remove(os.path.join(self.work, "roads.geojsonl"))
        fake = FakeBuild()
        jobs, token = self.run_job(fake)
        self.assertEqual(jobs.status(token)["state"], "failed")
        self.assertIn("roads.geojsonl", jobs.status(token)["error"])
        self.assertEqual(fake.calls, [])

    def test_runner_crash_still_ends_in_status(self):
        def broken(command, cwd, timeout):
            raise OSError("nice: not found")
        jobs = pb.PreviewJobs(self.root, clock=self.clock, runner=broken)
        token = jobs.start(self.box, None, self.work, BUILD_ROADS)
        jobs.join(token, 10)
        status = jobs.status(token)
        self.assertEqual(status["state"], "failed")
        self.assertIn("nice: not found", status["error"])
        # Упавшее задание не держит очередь.
        jobs.join(jobs.start(self.box, None, self.work, BUILD_ROADS), 10)

    def test_cleanup_removes_old(self):
        jobs, old = self.run_job(FakeBuild())
        self.clock.now += 3600
        fresh = jobs.start(self.box, self.edits, self.work, BUILD_ROADS)
        jobs.join(fresh, 10)
        # Каталог прошлого запуска панели — его нет в памяти.
        orphan = os.path.join(self.root, "fedcba9876543210")
        os.makedirs(orphan)
        os.utime(orphan, (self.clock.now - 3 * 3600,) * 2)
        stranger = os.path.join(self.root, "not-a-preview")
        os.makedirs(stranger)
        os.utime(stranger, (self.clock.now - 3 * 3600,) * 2)

        self.clock.now += 3600 + 1
        self.assertEqual(jobs.cleanup(), 2)
        self.assertIsNone(jobs.status(old))
        self.assertFalse(os.path.exists(os.path.join(self.root, old)))
        self.assertFalse(os.path.exists(orphan))
        self.assertTrue(os.path.exists(stranger))       # не наш формат имени — не трогаем
        self.assertEqual(jobs.status(fresh)["state"], "ready")
        self.assertIsNotNone(jobs.tile_path(fresh, 15, *TILE))

    def test_cleanup_spares_a_running_job(self):
        gate = threading.Event()
        jobs = self.jobs(FakeBuild(gate=gate))
        token = jobs.start(self.box, self.edits, self.work, BUILD_ROADS)
        self.clock.now += 10 * 3600
        self.assertEqual(jobs.cleanup(), 0)
        self.assertTrue(os.path.isdir(os.path.join(self.root, token)))
        gate.set()
        jobs.join(token, 10)
        self.assertEqual(jobs.status(token)["state"], "ready")


def _build_available():
    if not os.path.isfile(BUILD_ROADS):
        return False
    try:
        for name in ("build_mvt", "search_names", "search_streets", "surface_check", "tree_planting"):
            if importlib.util.find_spec(name) is None:
                return False
    except (ImportError, ValueError):
        return False
    return True


@unittest.skipUnless(_build_available(), "build_roads.py и его модули недоступны")
class RealBuildTests(unittest.TestCase):
    """Настоящий build_roads.py на трёх дорогах вокруг перекрёстка: команда и
    формат вырезанных входов верны, MVT ложится туда, где его ищет панель."""

    def test_crossroads(self):
        with tempfile.TemporaryDirectory() as base:
            work = os.path.join(base, "work")
            os.makedirs(work)
            c_lon, c_lat = LON, LAT
            with open(os.path.join(work, "roads.geojsonl"), "w", encoding="utf-8") as handle:
                handle.write(feature({"type": "LineString", "coordinates": [
                    [c_lon - 0.004, c_lat], [c_lon - 0.002, c_lat], [c_lon, c_lat]]},
                    {"highway": "primary", "name": "Sinov ko'chasi", "lanes": "4"}, "w1"))
                handle.write(feature({"type": "LineString", "coordinates": [
                    [c_lon, c_lat], [c_lon + 0.002, c_lat], [c_lon + 0.004, c_lat]]},
                    {"highway": "primary", "name": "Sinov ko'chasi", "lanes": "4"}, "w2"))
                handle.write(feature({"type": "LineString", "coordinates": [
                    [c_lon, c_lat - 0.003], [c_lon, c_lat], [c_lon, c_lat + 0.003]]},
                    {"highway": "secondary", "name": "Tekshiruv ko'chasi"}, "w3"))
                # Далёкая дорога в выгрузке есть, в кусок попасть не должна.
                handle.write(feature({"type": "LineString", "coordinates": [
                    [64.42, 39.77], [64.43, 39.77]]},
                    {"highway": "primary", "name": "Uzoq ko'chasi"}, "w4"))
            with open(os.path.join(work, "points.geojsonl"), "w", encoding="utf-8") as handle:
                handle.write(point(c_lon, c_lat, highway="traffic_signals"))
            with open(os.path.join(work, "houses.geojsonl"), "w", encoding="utf-8") as handle:
                handle.write(polygon(square(c_lon + 0.001, c_lat + 0.001, 0.0002), building="yes"))
            jobs = pb.PreviewJobs(os.path.join(base, "previews"))
            box = (c_lat - 0.0005, c_lon - 0.0005, c_lat + 0.0005, c_lon + 0.0005)
            started = time.time()
            token = jobs.start(box, None, work, BUILD_ROADS)
            jobs.join(token, pb.BUILD_TIMEOUT + 30)
            elapsed = time.time() - started
            status = jobs.status(token)
            self.assertEqual(status["state"], "ready", status["error"])
            self.assertIn([15, TILE[0], TILE[1]], status["tiles"])
            path = jobs.tile_path(token, 15, *TILE)
            with open(path, "rb") as handle:
                blob = handle.read()
            # Слой MVT — поле 3 сообщения Tile; имя улицы лежит строкой в словаре слоя.
            self.assertEqual(blob[:1], b"\x1a")
            self.assertIn("Sinov ko'chasi".encode(), blob)
            self.assertNotIn(b"Uzoq", blob)
            self.assertLess(elapsed, 60)


if __name__ == "__main__":
    unittest.main()
