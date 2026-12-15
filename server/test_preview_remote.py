"""Сборщик на ноутбуке: протокол preview_remote ↔ RemoteBuilder и запасной путь на VPS."""
import gzip
import io
import json
import os
import shutil
import subprocess
import tarfile
import tempfile
import unittest

import preview_build as pb
import preview_remote as pr


def tar_of(files):
    buffer = io.BytesIO()
    with tarfile.open(fileobj=buffer, mode="w:gz") as tar:
        for name, data in files.items():
            info = tarfile.TarInfo(name)
            info.size = len(data)
            tar.addfile(info, io.BytesIO(data))
    return buffer.getvalue()


class Done:
    def __init__(self, code=0, stdout=b"", stderr=b""):
        self.returncode, self.stdout, self.stderr = code, stdout, stderr


class RemoteScriptTests(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)

    def test_code_hash_matches_the_vps_signature(self):
        for name in ("a.py", "b.py", "notes.txt"):
            with open(os.path.join(self.dir, name), "w") as handle:
                handle.write(name)
        self.assertEqual(pr.code_hash(self.dir), pb.code_signature(self.dir))

    def test_install_code_takes_flat_py_only(self):
        pr.install_code(io.BytesIO(tar_of({"build_roads.py": b"x = 1\n"})), self.dir)
        with open(os.path.join(self.dir, "build_roads.py")) as handle:
            self.assertEqual(handle.read(), "x = 1\n")
        for bad in ("../evil.py", "sub/x.py", "run.bat", "Evil.py"):
            with self.assertRaises(ValueError):
                pr.install_code(io.BytesIO(tar_of({bad: b"1"})), self.dir)

    def test_put_input_only_known_names_and_stamps(self):
        data = gzip.compress(b'{"type":"Feature"}\n')
        pr.put_input("roads", io.BytesIO(data), [1, 2], work=self.dir)
        self.assertEqual(pr.read_stamp(self.dir), {"roads": [1, 2]})
        with self.assertRaises(ValueError):
            pr.put_input("../../etc", io.BytesIO(data), [1, 2], work=self.dir)

    def test_build_packs_focus_tiles_report_and_meta(self):
        with open(os.path.join(self.dir, "roads.geojsonl"), "w") as handle:
            handle.write(json.dumps({"type": "Feature", "properties": {"highway": "primary"},
                                     "geometry": {"type": "LineString", "coordinates": [[69.25, 41.3], [69.26, 41.3]]}}) + "\n")
        x, y = 22690, 12248

        def runner(command, cwd, capture_output, timeout, env):
            out = command[command.index("--tiles") + 1]
            folder = os.path.join(out, "mvt", "15", str(x))
            os.makedirs(folder, exist_ok=True)
            with open(os.path.join(folder, f"{y}.mvt"), "wb") as handle:
                handle.write(b"\x1a\x00")
            self.assertIn("--focus-tiles", command)
            return Done(0, b"log\n")

        blob = pr.build({"tiles": [[x, y]], "items": []}, work=self.dir, runner=runner)
        with tarfile.open(fileobj=io.BytesIO(blob), mode="r:gz") as tar:
            names = tar.getnames()
        self.assertIn(f"mvt/15/{x}/{y}.mvt", names)
        self.assertIn("remote.json", names)


class RemoteBuilderTests(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)

    def test_build_unpacks_and_refuses_escapes(self):
        good = tar_of({"mvt/15/1/2.mvt": b"t", "remote.json": b'{"seconds": 9, "cut_reused": true}'})
        builder = pb.RemoteBuilder(["ssh", "x"], run=lambda *a, **k: Done(0, good))
        meta = builder.build({(1, 2)}, [], self.dir)
        self.assertTrue(meta["cut_reused"])
        self.assertTrue(os.path.isfile(os.path.join(self.dir, "mvt", "15", "1", "2.mvt")))
        bad = tar_of({"../../x.mvt": b"t"})
        builder = pb.RemoteBuilder(["ssh", "x"], run=lambda *a, **k: Done(0, bad))
        with self.assertRaises(RuntimeError):
            builder.build({(1, 2)}, [], self.dir)

    def test_silent_laptop_is_not_ready(self):
        def run(*args, **kwargs):
            raise subprocess.TimeoutExpired("ssh", 3)
        builder = pb.RemoteBuilder(["ssh", "x"], run=run)
        self.assertFalse(builder.ready_for(self.dir, self.dir))
        self.assertIn("не ответил", builder.last_error)

    def test_other_code_or_inputs_are_not_ready(self):
        with open(os.path.join(self.dir, "a.py"), "w") as handle:
            handle.write("1")
        with open(os.path.join(self.dir, "roads.geojsonl"), "w") as handle:
            handle.write("\n")
        stamp = pb.inputs_stamp(self.dir)
        same = json.dumps({"code": pb.code_signature(self.dir), "inputs": stamp}).encode()
        builder = pb.RemoteBuilder(["ssh"], run=lambda *a, **k: Done(0, same))
        self.assertTrue(builder.ready_for(self.dir, self.dir))
        other = json.dumps({"code": "0" * 16, "inputs": stamp}).encode()
        builder = pb.RemoteBuilder(["ssh"], run=lambda *a, **k: Done(0, other))
        self.assertFalse(builder.ready_for(self.dir, self.dir))


class JobsWithLaptopTests(unittest.TestCase):
    """Задание идёт на ноутбук, а при сбое — тем же заданием на VPS."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)
        self.work = os.path.join(self.dir, "work")
        os.makedirs(self.work)
        with open(os.path.join(self.work, "roads.geojsonl"), "w") as handle:
            handle.write(json.dumps({"type": "Feature", "properties": {"highway": "primary"},
                                     "geometry": {"type": "LineString", "coordinates": [[69.2547, 41.3005], [69.2550, 41.3005]]}}) + "\n")
        self.build_py = os.path.join(self.work, "build_roads.py")
        with open(self.build_py, "w") as handle:
            handle.write("# сборка\n")
        x, y = 22690, 12248
        south, west, north, east = pb.tile_bounds(x, y)
        self.box = (south + 1e-6, west + 1e-6, north - 1e-6, east - 1e-6)
        self.tile = (x, y)

    def local_runner(self, command, cwd, timeout):
        out = command[command.index("--tiles") + 1]
        folder = os.path.join(out, "mvt", "15", str(self.tile[0]))
        os.makedirs(folder, exist_ok=True)
        with open(os.path.join(folder, f"{self.tile[1]}.mvt"), "wb") as handle:
            handle.write(b"local")
        return 0, "", ""

    def remote(self, build_ok):
        hello = json.dumps({"code": pb.code_signature(self.work), "inputs": pb.inputs_stamp(self.work)}).encode()
        blob = tar_of({f"mvt/15/{self.tile[0]}/{self.tile[1]}.mvt": b"laptop", "remote.json": b"{}"})

        def run(command, input=b"", capture_output=True, timeout=0):
            if command[-1] == "hello":
                return Done(0, hello)
            return Done(0, blob) if build_ok else Done(1, b"", b"RuntimeError: boom")
        return pb.RemoteBuilder(["ssh", "x"], run=run)

    def run_job(self, remote):
        jobs = pb.PreviewJobs(os.path.join(self.dir, "previews"), runner=self.local_runner, remote=remote)
        token = jobs.start(self.box, [], self.work, self.build_py)
        jobs.join(token, 10)
        status = jobs.status(token)
        with open(jobs.tile_path(token, 15, *self.tile), "rb") as handle:
            return status, handle.read()

    def test_laptop_builds_when_ready(self):
        status, data = self.run_job(self.remote(True))
        self.assertEqual((status["state"], status["where"], data), ("ready", "ноутбук", b"laptop"))

    def test_laptop_failure_falls_back_to_the_vps(self):
        status, data = self.run_job(self.remote(False))
        self.assertEqual((status["state"], status["where"], data), ("ready", "VPS", b"local"))

    def test_no_laptop_is_the_old_path(self):
        status, data = self.run_job(None)
        self.assertEqual((status["where"], data), ("VPS", b"local"))
