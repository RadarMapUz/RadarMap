#!/usr/bin/env python3
"""Сборки на Pi: шлюз VPS, ящик, приём дорог и графа, сквозной прогон.

Без сети, Docker и osmium: VPS — временный корень, ssh — настоящий шлюз
radarmap-pi-gate, вызванный напрямую, update_roads.sh — заглушка.
Запуск: python3 server/pi/test_pi.py
"""
import datetime
import hashlib
import io
import json
import os
import shutil
import sqlite3
import subprocess
import sys
import tarfile
import tempfile
import unittest
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
SERVER = os.path.dirname(HERE)
GATE = os.path.join(HERE, "radarmap-pi-gate")
LAUNCHER = os.path.join(HERE, "radarmap-pi-build")
sys.path.insert(0, HERE)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def file_sha(path):
    with open(path, "rb") as f:
        return sha(f.read())


FRESH = (datetime.datetime.now().astimezone() - datetime.timedelta(hours=1)).isoformat(timespec="seconds")


def write(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    mode = "wb" if isinstance(text, bytes) else "w"
    with open(path, mode) as f:
        f.write(text)
    return path


def fresh_vps(env):
    """Модуль pi_vps с корнем VPS из окружения (константы читаются при импорте)."""
    with mock.patch.dict(os.environ, env):
        sys.modules.pop("pi_vps", None)
        import pi_vps
    return pi_vps


FAKE_UPDATE_ROADS = r"""#!/bin/bash
# Заглушка update_roads.sh: кандидат за секунду, с теми же файлами отчёта.
set -euo pipefail
cd "$RADARMAP_WORK"
[ -s uzbekistan.osm.pbf ] || { echo "нет выгрузки"; exit 1; }
python3 -c 'import json,sys; json.load(open(sys.argv[1]))["items"]' "$RADARMAP_EDITS"
exec 9>"$RADARMAP_LOCK"; flock -n 9 2>/dev/null || true
C=roads_tiles_candidate; rm -rf $C; mkdir -p $C/mvt/14
echo '{"tiles":{"a":{"sha256":"x","bytes":1}}}' > $C/index_payload.json
echo '{"tiles":{"a":{"sha256":"x","bytes":1}}}' > $C/index_payload_v2.json
echo '{"roads":[]}' > $C/road2_a.json
printf 'mvt' > $C/mvt/14/1.mvt
echo "{\"built_at\": \"$(date -Iseconds)\", \"changed\": 1}" > $C/roads_report.json
echo '[{"id": 1, "version": 1, "applied": true, "reason": ""}, {"id": 2, "version": 3, "applied": false, "reason": "дальше 25 м от дороги"}]' > $C/edits_report.json
echo '{"items":[]}' > junction_worklist.json
echo "=== кандидат готов ==="
"""


class Base(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.tmp)
        self.vps = os.path.join(self.tmp, "vps")
        self.env = {"RADARMAP_BASE": self.vps, "RADARMAP_ROADS_LOCK": os.path.join(self.tmp, "roads.lock"),
                    "RADARMAP_DOCKER": "false"}
        for k in ("RADARMAP_WORK", "RADARMAP_WEBROOT", "RADARMAP_API", "RADARMAP_DB", "RADARMAP_OSRM_MLD"):
            os.environ.pop(k, None)
        os.makedirs(os.path.join(self.vps, "work"))
        self.v = fresh_vps(self.env)
        self.patch = mock.patch.dict(os.environ, self.env)
        self.patch.start()
        self.addCleanup(self.patch.stop)
        self.v.notify = lambda text: None

    def gate(self, command, stdin=b"", tool=None):
        env = dict(os.environ, SSH_ORIGINAL_COMMAND=command, RADARMAP_PYTHON=sys.executable)
        if tool:
            env["RADARMAP_PI_TOOL"] = tool
        else:
            env["RADARMAP_PI_TOOL"] = os.path.join(HERE, "pi_vps.py")
        return subprocess.run(["bash", GATE], input=stdin, capture_output=True, env=env, timeout=60)


class GateTest(Base):
    """Шлюз пропускает только белый список, аргументы — только по шаблону."""

    def setUp(self):
        super().setUp()
        self.echo = write(os.path.join(self.tmp, "echo.py"), "import sys; print('ARGS', *sys.argv[1:])\n")

    def test_allowed_commands_reach_the_tool_as_words(self):
        for cmd, want in (("info", "ARGS info"), ("get-code", "ARGS get-code"), ("cameras-check", "ARGS cameras-check"),
                          ("osrm-manifest mld", "ARGS osrm-manifest mld"),
                          ("get-osrm-live ch", "ARGS get-osrm-live ch"),
                          ("put-candidate roads-2026-12-13T0515.tgz " + "a" * 64 + " 123",
                           "ARGS put-candidate roads-2026-12-13T0515.tgz " + "a" * 64 + " 123")):
            r = self.gate(cmd, tool=self.echo)
            self.assertEqual(r.returncode, 0, (cmd, r.stderr))
            self.assertEqual(r.stdout.decode().strip(), want)

    def test_everything_else_is_denied(self):
        bad = ["", "info; rm -rf /", "info extra", "bash", "osrm-manifest *", "osrm-manifest ../x",
               "get-osrm-live mld ch", "put-candidate ../roads-2026-12-13.tgz " + "a" * 64 + " 1",
               "put-candidate roads-2026-12-13.tgz " + "A" * 64 + " 1",
               "put-candidate roads-2026-12-13.tgz " + "a" * 64 + " -1",
               "put-candidate other-2026-12-13.tgz " + "a" * 64 + " 1",
               "put-candidate roads-2026-12-13.tgz " + "a" * 64 + " 1 2",
               "db-snapshot now", "get-pbf x", "$(id)", "`id`"]
        for cmd in bad:
            r = self.gate(cmd, tool=self.echo)
            self.assertNotEqual(r.returncode, 0, cmd)
            self.assertNotIn(b"ARGS", r.stdout, cmd)
            self.assertIn(b"denied", r.stderr, cmd)

    def test_glob_is_not_expanded(self):
        write(os.path.join(self.tmp, "mld"), "")
        r = subprocess.run(["bash", GATE], capture_output=True, cwd=self.tmp, timeout=30,
                           env=dict(os.environ, SSH_ORIGINAL_COMMAND="osrm-manifest m?d", RADARMAP_PI_TOOL=self.echo))
        self.assertNotEqual(r.returncode, 0)

    def test_old_commands_still_work(self):
        write(os.path.join(self.vps, "osrm", "uzbekistan-latest.osm.pbf"), b"PBF")
        r = self.gate("get-pbf")
        self.assertEqual(r.stdout, b"PBF")


class InboxTest(Base):
    """put-candidate пишет только в ящик, целиком и сверенным."""

    def put(self, name, data, size=None, digest=None):
        return self.gate(f"put-candidate {name} {digest or sha(data)} {len(data) if size is None else size}", data)

    def test_whole_and_verified_archive_lands_in_inbox(self):
        data = os.urandom(5000)
        r = self.put("roads-2026-12-13T0515.tgz", data)
        self.assertEqual(r.returncode, 0, r.stderr)
        with open(os.path.join(self.vps, "pi", "inbox", "roads-2026-12-13T0515.tgz"), "rb") as f:
            self.assertEqual(f.read(), data)
        with open(os.path.join(self.vps, "pi", "status.json")) as f:
            status = json.load(f)
        self.assertEqual(status["roads"]["received_name"], "roads-2026-12-13T0515.tgz")

    def test_short_long_or_wrong_stream_leaves_nothing(self):
        data = os.urandom(1000)
        for kw in ({"size": 2000}, {"size": 500}, {"digest": "b" * 64}):
            r = self.put("osrm-mld-2026-12-14.tgz", data, **kw)
            self.assertEqual(r.returncode, 1, kw)
        inbox = os.path.join(self.vps, "pi", "inbox")
        self.assertEqual(os.listdir(inbox), [])

    def test_one_archive_per_kind(self):
        self.put("roads-2026-12-06T0515.tgz", b"old")
        self.put("osrm-ch-2026-12-07.tgz", b"ch")
        self.put("roads-2026-12-13T0515.tgz", b"new")
        self.assertEqual(sorted(os.listdir(os.path.join(self.vps, "pi", "inbox"))),
                         ["osrm-ch-2026-12-07.tgz", "roads-2026-12-13T0515.tgz"])

    def test_too_big_or_no_room(self):
        r = self.put("roads-2026-12-13.tgz", b"x", size=self.v.MAX_BYTES["roads"] + 1)
        self.assertEqual(r.returncode, 1)
        with mock.patch.object(self.v, "disk", return_value=(1 << 30, 10 ** 7)):
            with mock.patch("sys.stdin", io.TextIOWrapper(io.BytesIO(b"x"))):
                self.assertEqual(self.v.cmd_put_candidate("roads-2026-12-13.tgz", sha(b"x"), "1"), 75)
        with mock.patch.object(self.v, "disk", return_value=(100 << 30, 1000)):
            self.assertEqual(self.v.cmd_put_candidate("roads-2026-12-13.tgz", sha(b"x"), "1"), 75)


class ReadTest(Base):
    """Команды чтения: код сборок, правки только чтением, боевой граф."""

    def test_code_bundle_has_what_vps_would_build_with(self):
        code = os.path.join(self.vps, "pi", "code", "server")
        write(os.path.join(code, "pi", "pi_build.py"), "#")
        write(os.path.join(code, "osrm", "car_radarmap.lua"), "--")
        write(os.path.join(code, "osrm", "__pycache__", "x.pyc"), "")
        write(os.path.join(code, "osrm", "graph_refresh.py.bak-1"), "")
        write(os.path.join(self.vps, "work", "build_roads.py"), "#")
        write(os.path.join(self.vps, "work", "roads.geojsonl"), "{}")
        write(os.path.join(self.vps, "work", "roads_metrics_live.json"), "{}")
        write(os.path.join(self.vps, "work", "poi", "egov_atm.geojsonl"), "{}")
        write(os.path.join(self.vps, "update_roads.sh"), "#!/bin/bash")
        write(os.path.join(self.vps, "www", "roads_index_v2.json"), "{}")
        write(os.path.join(self.vps, "api", "admin.conf"), "tg_token=секрет")
        r = self.gate("get-code")
        self.assertEqual(r.returncode, 0, r.stderr)
        names = sorted(tarfile.open(fileobj=io.BytesIO(r.stdout)).getnames())
        self.assertEqual(names, ["server/osrm/car_radarmap.lua", "server/pi/pi_build.py", "update_roads.sh",
                                 "work/build_roads.py", "work/poi/egov_atm.geojsonl",
                                 "work/roads_metrics_live.json", "www/roads_index_v2.json"])

    def make_db(self):
        sys.path.insert(0, SERVER)
        import map_edits
        api = os.path.join(self.vps, "api")
        os.makedirs(api, exist_ok=True)
        shutil.copy(os.path.join(SERVER, "map_edits.py"), api)
        db = os.path.join(api, "reports.db")
        conn = sqlite3.connect(db)
        map_edits.ensure_tables(conn)
        conn.close()
        return db

    def test_edits_are_read_only_and_missing_db_is_an_error(self):
        r = self.gate("get-edits")
        self.assertNotEqual(r.returncode, 0, "нет базы — не «правок нет»")
        db = self.make_db()
        before = (os.path.getmtime(db), file_sha(db))
        r = self.gate("get-edits")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(json.loads(r.stdout)["items"], [])
        self.assertEqual(before, (os.path.getmtime(db), file_sha(db)))
        self.assertFalse(os.path.exists(db + "-wal"))
        r = self.gate("get-route-patches")
        self.assertEqual(json.loads(r.stdout)["items"], [])

    def test_live_mld_set_is_streamed_with_manifest(self):
        pristine = os.path.join(self.vps, "osrm-mld", "pristine")
        lines = []
        for name, body in (("uzbekistan.osrm.ebg", b"e"), ("uzbekistan.osrm.properties", b"p")):
            write(os.path.join(pristine, name), body)
            lines.append(f"{sha(body)}  {name}")
        write(os.path.join(pristine, "manifest.txt"), "image x\nalgorithm mld\n" + "\n".join(lines) + "\n")
        write(os.path.join(pristine, "speeds.csv"), "секрет слота")
        r = self.gate("get-osrm-live mld")
        self.assertEqual(r.returncode, 0, r.stderr)
        names = sorted(tarfile.open(fileobj=io.BytesIO(r.stdout)).getnames())
        self.assertEqual(names, ["manifest.txt", "uzbekistan.osrm.ebg", "uzbekistan.osrm.properties"])


def roads_archive(path, built_at, files=None, tamper=False, extra_member=None):
    """Архив кандидата дорог так, как его пакует pi_build.py."""
    files = files or {"index_payload.json": b"{}", "index_payload_v2.json": b'{"tiles":{}}',
                      "road2_a.json": b"[]", "mvt/14/1.mvt": b"m",
                      "roads_report.json": json.dumps({"built_at": built_at}).encode()}
    sums = "".join(f"{sha(b)}  {n}\n" for n, b in sorted(files.items()))
    with tarfile.open(path, "w:gz") as tar:
        def add(name, body):
            info = tarfile.TarInfo(name)
            info.size = len(body)
            tar.addfile(info, io.BytesIO(body))
        for n, b in files.items():
            add("candidate/" + n, b + (b"!" if tamper and n == "road2_a.json" else b""))
        add("meta/SHA256SUMS", sums.encode())
        add("meta/build.json", json.dumps({"built_at": built_at, "pbf_md5": "m" * 32}).encode())
        add("meta/junction_worklist.json", b'{"items":[1]}')
        add("meta/lane_queue.json", b'{"version":1,"labels":[],"queue":[2]}')
        if extra_member:
            add(extra_member, b"x")
    return path


class AcceptRoadsTest(Base):
    def setUp(self):
        super().setUp()
        self.inbox = os.path.join(self.vps, "pi", "inbox")
        os.makedirs(self.inbox)
        self.cand = os.path.join(self.vps, "work", "roads_tiles_candidate")
        write(os.path.join(self.cand, "roads_report.json"), json.dumps({"built_at": "2026-12-01T04:30:00+05:00"}))
        write(os.path.join(self.cand, "old.json"), "old")

    def accept(self):
        return self.v.accept_roads(self.v.Args(["accept", "roads", "--now"]))

    def test_good_candidate_replaces_the_old_one(self):
        roads_archive(os.path.join(self.inbox, "roads-2026-12-13T0515.tgz"), FRESH)
        self.assertEqual(self.accept(), 0)
        self.assertTrue(os.path.exists(os.path.join(self.cand, "mvt", "14", "1.mvt")))
        self.assertFalse(os.path.exists(os.path.join(self.cand, "old.json")))
        self.assertEqual(os.listdir(self.inbox), [])
        self.assertEqual(json.load(open(os.path.join(self.vps, "work", "junction_worklist.json")))["items"], [1])
        self.assertEqual(json.load(open(os.path.join(self.vps, "work", "lane_queue.json")))["queue"], [2])
        st = self.v.load_status()["roads"]
        self.assertEqual(st["built_at"], FRESH)
        self.assertIsNone(st["rejected"])
        leftovers = [n for n in os.listdir(os.path.join(self.vps, "work")) if n.startswith("roads_tiles_candidate.")]
        self.assertEqual(leftovers, [])

    def fake_panel(self, rc=0):
        """admin.py панели: пишет в журнал, с чем его позвали, и отвечает кодом rc."""
        self.ingest_log = os.path.join(self.tmp, "ingest.log")
        write(os.path.join(self.vps, "api", "admin.py"),
              "import sys\nopen(%r, 'a').write(' '.join(sys.argv[1:]) + '\\n')\n"
              "if sys.argv[1:2] == ['--ingest-build-report']:\n    print('принято правок: 2')\n"
              "    sys.exit(%d)\n" % (self.ingest_log, rc))

    def test_edits_report_is_handed_to_the_panel_after_accept(self):
        self.fake_panel()
        files = {"index_payload.json": b"{}", "index_payload_v2.json": b'{"tiles":{}}',
                 "road2_a.json": b"[]", "mvt/14/1.mvt": b"m",
                 "roads_report.json": json.dumps({"built_at": FRESH}).encode(),
                 "edits_report.json": b'[{"id": 1, "version": 1, "applied": true, "reason": ""}]'}
        roads_archive(os.path.join(self.inbox, "roads-2026-12-13T0515.tgz"), FRESH, files=files)
        self.assertEqual(self.accept(), 0)
        with open(self.ingest_log) as f:
            calls = [line.split() for line in f if "--ingest-build-report" in line]
        self.assertEqual(calls, [["--ingest-build-report", os.path.join(self.cand, "edits_report.json")]])
        self.assertEqual(self.v.load_status()["roads"]["ingest"], "принято правок: 2")
        self.assertTrue(os.path.exists(os.path.join(self.cand, "edits_report.json")))

    def test_failed_ingest_does_not_break_accept(self):
        self.fake_panel(rc=1)
        files = {"index_payload.json": b"{}", "index_payload_v2.json": b'{"tiles":{}}',
                 "road2_a.json": b"[]", "roads_report.json": json.dumps({"built_at": FRESH}).encode(),
                 "edits_report.json": b"[]"}
        roads_archive(os.path.join(self.inbox, "roads-2026-12-13T0515.tgz"), FRESH, files=files)
        lines = []
        with mock.patch.object(self.v, "log", lambda *a: lines.append(" ".join(map(str, a)))):
            self.assertEqual(self.accept(), 0)
        self.assertEqual(self.v.load_status()["roads"]["ingest"], "не удалась")
        self.assertTrue(any("не передан панели" in line for line in lines), lines)
        self.assertEqual(os.listdir(self.inbox), [])

    def test_candidate_without_a_report_is_accepted_quietly(self):
        self.fake_panel()
        roads_archive(os.path.join(self.inbox, "roads-2026-12-13T0515.tgz"), FRESH)
        self.assertEqual(self.accept(), 0)
        self.assertEqual(self.v.load_status()["roads"]["ingest"], "нет отчёта")
        with open(self.ingest_log) as f:
            self.assertFalse([line for line in f if "--ingest-build-report" in line])

    def test_panel_missing_is_not_an_error(self):
        roads_archive(os.path.join(self.inbox, "roads-2026-12-13T0515.tgz"), FRESH,
                      files={"index_payload.json": b"{}", "index_payload_v2.json": b'{"tiles":{}}',
                             "road2_a.json": b"[]", "roads_report.json": json.dumps({"built_at": FRESH}).encode(),
                             "edits_report.json": b"[]"})
        self.assertEqual(self.accept(), 0)
        self.assertEqual(self.v.load_status()["roads"]["ingest"], "панели нет")

    def test_tampered_or_foreign_archive_keeps_old_candidate(self):
        for kw in ({"tamper": True}, {"extra_member": "../../etc/passwd"}, {"extra_member": "other/x"}):
            roads_archive(os.path.join(self.inbox, "roads-2026-12-13T0515.tgz"), FRESH, **kw)
            self.assertEqual(self.accept(), 1, kw)
            self.assertTrue(os.path.exists(os.path.join(self.cand, "old.json")), kw)
            self.assertEqual(os.listdir(self.inbox), [], kw)
            self.assertIn("roads-2026-12-13T0515.tgz", self.v.load_status()["roads"]["rejected"])

    def test_older_than_vps_candidate_is_refused(self):
        roads_archive(os.path.join(self.inbox, "roads-2026-11-29T0515.tgz"), "2026-11-29T07:00:00+05:00")
        self.assertEqual(self.accept(), 1)
        self.assertTrue(os.path.exists(os.path.join(self.cand, "old.json")))

    def test_waits_for_update_roads_and_for_inodes(self):
        roads_archive(os.path.join(self.inbox, "roads-2026-12-13T0515.tgz"), FRESH)
        fd = self.v.take_lock(self.env["RADARMAP_ROADS_LOCK"])
        try:
            self.assertEqual(self.accept(), 75)
        finally:
            os.close(fd)
        with mock.patch.object(self.v, "disk", return_value=(100 << 30, 1000)):
            self.assertEqual(self.accept(), 75)
        held = os.listdir(os.path.join(self.vps, "pi", "accepting"))
        self.assertEqual(held, ["roads-2026-12-13T0515.tgz"], "архив ждёт следующего часа в приёме")
        self.assertEqual(self.accept(), 0)
        self.assertEqual(os.listdir(os.path.join(self.vps, "pi", "accepting")), [])

    def test_empty_inbox_is_quiet(self):
        self.assertEqual(self.accept(), 0)

    def test_archive_swapped_in_inbox_after_claim_is_not_the_one_unpacked(self):
        """Гонка «проверил — распаковал»: put-candidate пишет только в ящик."""
        good = roads_archive(os.path.join(self.inbox, "roads-2026-12-13T0515.tgz"), FRESH)
        path = self.v.claim("roads")
        roads_archive(good, FRESH, extra_member="../../evil")
        self.assertNotEqual(os.path.dirname(path), self.inbox)
        self.assertTrue(self.v.scan_roads_archive(path))

    def test_broken_gzip_future_clock_and_unlisted_file_are_rejected_not_crashes(self):
        cases = []
        p = os.path.join(self.inbox, "roads-2026-12-13T0515.tgz")
        roads_archive(p, FRESH)
        with open(p, "rb") as f:
            body = f.read()
        write(p, body[: len(body) // 2])
        cases.append(self.accept())
        roads_archive(p, "2099-01-01T00:00:00+05:00")
        cases.append(self.accept())
        roads_archive(p, "not-a-date")
        cases.append(self.accept())
        self.assertEqual(cases, [1, 1, 1])
        self.assertTrue(os.path.exists(os.path.join(self.cand, "old.json")))


def osrm_archive(path, kind, tamper=False):
    files = {"uzbekistan.osrm.properties": b"p", "uzbekistan.osrm.ebg": b"e"}
    manifest = f"image IMG\nalgorithm {kind}\n" + "".join(f"{sha(b)}  {n}\n" for n, b in sorted(files.items()))
    with tarfile.open(path, "w:gz") as tar:
        def add(name, body):
            info = tarfile.TarInfo(name)
            info.size = len(body)
            tar.addfile(info, io.BytesIO(body))
        for n, b in files.items():
            add(n, b + (b"!" if tamper else b""))
        add("manifest.txt", manifest.encode())
        add("SHA256SUMS", "".join(f"{sha(b)}  {n}\n" for n, b in sorted(files.items())).encode())
        add("PI-BUILD.json", b'{"pbf_md5": "m"}')


class AcceptOsrmTest(Base):
    def setUp(self):
        super().setUp()
        self.inbox = os.path.join(self.vps, "pi", "inbox")
        self.mld = os.path.join(self.vps, "osrm-mld")
        for d in ("pristine", "candidate-2026-11-10", "candidate-2026-12-04"):
            os.makedirs(os.path.join(self.mld, d))
        os.makedirs(self.inbox)
        self.v.MLD_ROOT = self.mld
        self.gr = self.v.graph_refresh()
        self.snap = {"hhmm": "03:00", "load1": 0.1, "load5": 0.1, "mem_avail_mb": 1500, "disk_free_mb": 20000,
                     "inodes_free": 10 ** 6, "customize_lock": False, "mounts": []}
        self.v.snapshot = lambda: dict(self.snap, entries=sorted(os.listdir(self.mld)))
        self.v.docker_out = lambda *a: "sha256:same"
        self.v.probe_candidate = lambda path, kind, image: (True, [])

    def test_good_set_becomes_candidate_and_old_ones_are_pruned(self):
        osrm_archive(os.path.join(self.inbox, "osrm-mld-2026-12-14.tgz"), "mld")
        self.assertEqual(self.v.accept_osrm(self.v.Args(["accept", "osrm"])), 0)
        self.assertEqual(sorted(os.listdir(self.mld)), ["candidate-2026-12-14", "pristine"], "на VPS один кандидат")
        self.assertEqual(os.listdir(self.inbox), [])
        self.assertEqual(self.v.load_status()["osrm-mld"]["date"], "2026-12-14")

    def test_bad_sha_wrong_kind_or_image_never_reaches_candidate(self):
        cases = ((dict(tamper=True), None), (dict(), "ch"), (dict(), "image"))
        for kw, twist in cases:
            osrm_archive(os.path.join(self.inbox, "osrm-mld-2026-12-14.tgz"), twist if twist == "ch" else "mld", **kw)
            if twist == "image":
                ids = iter(["sha256:a", "sha256:b"])
                self.v.docker_out = lambda *a: next(ids)
            self.assertEqual(self.v.accept_osrm(self.v.Args([])), 1, (kw, twist))
            self.assertNotIn("candidate-2026-12-14", os.listdir(self.mld))
            self.assertNotIn("candidate-2026-12-14.part", os.listdir(self.mld))
            self.v.docker_out = lambda *a: "sha256:same"

    def test_daytime_or_busy_server_waits(self):
        osrm_archive(os.path.join(self.inbox, "osrm-ch-2026-12-14.tgz"), "ch")
        self.snap["hhmm"] = "14:00"
        self.assertEqual(self.v.accept_osrm(self.v.Args([])), 75)
        self.snap.update(hhmm="03:00", customize_lock=True)
        self.assertEqual(self.v.accept_osrm(self.v.Args([])), 75)
        self.assertEqual(os.listdir(os.path.join(self.vps, "pi", "accepting")), ["osrm-ch-2026-12-14.tgz"])
        self.snap["customize_lock"] = False
        self.assertEqual(self.v.accept_osrm(self.v.Args([])), 0)
        self.assertIn("ch-candidate-2026-12-14", os.listdir(self.mld))

    def test_second_accept_while_first_runs_waits(self):
        osrm_archive(os.path.join(self.inbox, "osrm-mld-2026-12-14.tgz"), "mld")
        fd = self.v.take_lock(os.path.join(self.vps, "pi", "osrm-accept.lock"))
        try:
            self.assertEqual(self.v.accept_osrm(self.v.Args([])), 75)
        finally:
            os.close(fd)
        self.assertEqual(os.listdir(self.inbox), ["osrm-mld-2026-12-14.tgz"])

    def test_dotted_name_and_older_date_are_rejected(self):
        p = os.path.join(self.inbox, "osrm-mld-2026-12-14.tgz")
        with tarfile.open(p, "w:gz") as tar:
            info = tarfile.TarInfo("../manifest.txt")
            tar.addfile(info, io.BytesIO(b""))
        self.assertEqual(self.v.accept_osrm(self.v.Args([])), 1)
        osrm_archive(os.path.join(self.inbox, "osrm-mld-2026-11-30.tgz"), "mld")
        self.assertEqual(self.v.accept_osrm(self.v.Args([])), 1, "на VPS уже candidate-2026-12-04")
        self.assertNotIn("candidate-2026-11-30", os.listdir(self.mld))

    def test_prune_keeps_live_mounted_and_fresh_failed(self):
        entries = ["pristine", "a", "current", "candidate-2026-12-04", "candidate-2026-12-14", "ch-candidate-2026-12-04",
                   "candidate-2026-12-01.part", "candidate-2026-11-01.failed", "candidate-2026-12-10.failed"]
        for e in entries:
            os.makedirs(os.path.join(self.mld, e), exist_ok=True)
        old = os.path.join(self.mld, "candidate-2026-11-01.failed")
        os.utime(old, (0, 0))
        mounted = [os.path.join(self.mld, "candidate-2026-12-04")]
        drop = self.v.prune_candidates(self.gr, entries, "mld", "candidate-2026-12-14", mounted)
        self.assertEqual(drop, ["candidate-2026-11-01.failed", "candidate-2026-12-01.part"])

    def test_failed_probe_rejects(self):
        osrm_archive(os.path.join(self.inbox, "osrm-mld-2026-12-14.tgz"), "mld")
        self.v.probe_candidate = lambda *a: (False, ["кандидат не ответил"])
        self.assertEqual(self.v.accept_osrm(self.v.Args([])), 1)
        self.assertNotIn("candidate-2026-12-14", os.listdir(self.mld))

    def test_autoswitch_is_off_by_default_and_ch_waits_for_mld(self):
        calls = []
        self.v.switch = lambda gr, kind, date: calls.append(kind) or 0
        osrm_archive(os.path.join(self.inbox, "osrm-mld-2026-12-14.tgz"), "mld")
        self.v.accept_osrm(self.v.Args([]))
        self.assertEqual(calls, [])
        del self.v.switch
        self.v = fresh_vps(self.env)
        self.v.notify = lambda t: None
        with mock.patch.object(self.v.subprocess, "run") as run:
            self.assertEqual(self.v.switch(self.gr, "ch", "2026-12-14"), 0)
            run.assert_not_called()


class ProbeAndCheckTest(Base):
    PAIRS = [{"id": f"p{i}"} for i in range(10)]

    @staticmethod
    def route(sec):
        return {"code": "Ok", "routes": [{"duration": sec}]}

    def test_probe_tolerates_one_outlier_not_two_and_no_lost_routes(self):
        ref = {p["id"]: self.route(600) for p in self.PAIRS}
        cand = dict(ref, p0=self.route(1200))
        self.assertTrue(self.v.compare_probe(self.PAIRS, cand, ref)[0])
        cand["p1"] = self.route(100)
        self.assertFalse(self.v.compare_probe(self.PAIRS, cand, ref)[0])
        cand = dict(ref, p2={"code": "NoRoute"})
        self.assertFalse(self.v.compare_probe(self.PAIRS, cand, ref)[0])

    def test_check_names_missing_roads_and_stale_graph(self):
        now = datetime.datetime(2026, 12, 14, 9, tzinfo=datetime.timezone.utc)
        fresh = (now - datetime.timedelta(days=3)).isoformat()
        status = {"roads": {"pbf_md5": "a"}, "osrm-mld": {"accepted": fresh}, "osrm-ch": {"accepted": fresh}}
        self.assertEqual(self.v.check_plan(status, "a", now), [])
        keys = [k for k, _ in self.v.check_plan(status, "b", now)]
        self.assertEqual(keys, ["roads"])
        old = (now - datetime.timedelta(days=60)).isoformat()
        keys = [k for k, _ in self.v.check_plan(dict(status, **{"osrm-ch": {"accepted": old}}), "a", now)]
        self.assertEqual(keys, ["osrm-ch"])


class EndToEndTest(Base):
    """Лаунчер на «Pi» забирает код через шлюз, собирает, сдаёт; VPS принимает."""

    def setUp(self):
        super().setUp()
        v = self.vps
        code = os.path.join(v, "pi", "code", "server")
        shutil.copytree(HERE, os.path.join(code, "pi"), ignore=shutil.ignore_patterns("__pycache__", "test_*"))
        write(os.path.join(v, "work", "build_roads.py"), "# сборщик\n")
        write(os.path.join(v, "work", "uzbekistan.osm.pbf"), b"PBF" * 1000)
        write(os.path.join(v, "update_roads.sh"), FAKE_UPDATE_ROADS)
        write(os.path.join(v, "www", "roads_index_v2.json"), "{}")
        sys.path.insert(0, SERVER)
        import map_edits
        os.makedirs(os.path.join(v, "api"), exist_ok=True)
        shutil.copy(os.path.join(SERVER, "map_edits.py"), os.path.join(v, "api"))
        conn = sqlite3.connect(os.path.join(v, "api", "reports.db"))
        map_edits.ensure_tables(conn)
        conn.close()
        self.pi = os.path.join(self.tmp, "pi")
        self.fake_ssh = write(os.path.join(self.tmp, "gate.sh"),
                              f"#!/bin/bash\nSSH_ORIGINAL_COMMAND=\"$*\" RADARMAP_PYTHON={sys.executable} "
                              f"RADARMAP_PI_TOOL={os.path.join(code, 'pi', 'pi_vps.py')} exec bash {GATE}\n")
        os.chmod(self.fake_ssh, 0o755)

    def launch(self, *args):
        env = dict(os.environ, RADARMAP_PI_ROOT=self.pi, RADARMAP_PI_GATE=self.fake_ssh,
                   RADARMAP_PI_KUMA=os.path.join(self.tmp, "kuma"), RADARMAP_PI_UPLOAD_PAUSE="1")
        return subprocess.run(["sh", LAUNCHER, *args], capture_output=True, text=True, env=env, timeout=300)

    def test_vps_rejection_is_reported_not_resent(self):
        self.assertEqual(self.launch("roads").returncode, 0)
        name = os.listdir(os.path.join(self.vps, "pi", "inbox"))[0]
        self.v.set_status("roads", rejected=f"2026-12-13 {name}: проба")
        r = self.launch("roads")
        self.assertEqual(r.returncode, 1)
        self.assertIn("VPS отверг", r.stdout)

    def test_build_upload_accept_and_no_second_build(self):
        r = self.launch("roads")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertTrue(json.load(open(os.path.join(self.pi, "state.json")))["roads"].get("delivered"))
        inbox = os.listdir(os.path.join(self.vps, "pi", "inbox"))
        self.assertEqual(len(inbox), 1)
        self.assertEqual(len(os.listdir(os.path.join(self.pi, "roads", "out"))), 1, "архив остаётся на Pi")
        work = os.path.join(self.pi, "roads", "work")
        self.assertFalse(os.path.exists(os.path.join(work, "roads_tiles_candidate")), "после сдачи — без промежуточного")
        self.assertFalse(os.path.exists(os.path.join(work, "uzbekistan.osm.pbf")))
        self.assertFalse(os.path.exists(os.path.join(self.pi, "pbf")))
        self.assertEqual(self.v.accept_roads(self.v.Args(["--now"])), 0)
        cand = os.path.join(self.vps, "work", "roads_tiles_candidate")
        self.assertTrue(os.path.exists(os.path.join(cand, "mvt", "14", "1.mvt")))
        self.assertTrue(os.path.exists(os.path.join(self.vps, "work", "junction_worklist.json")))
        r = self.launch("roads")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("уже собрана и сдана", r.stdout)
        r = self.launch("advice")
        self.assertEqual(r.returncode, 0, r.stderr)
        for line in r.stdout.splitlines():
            item = json.loads(line)
            self.assertTrue({"id", "level", "text", "action"} <= set(item))
        self.assertEqual(os.listdir(os.path.join(self.vps, "pi", "inbox")), [])

    def add_edit(self, edit_id_note="правка"):
        import map_edits
        conn = sqlite3.connect(os.path.join(self.vps, "api", "reports.db"))
        conn.row_factory = sqlite3.Row
        map_edits.ensure_tables(conn)
        made = map_edits.create(conn, "lanes", [69.25, 41.3], [69.25, 41.3], None, {"lanes": 3},
                                note=edit_id_note, author="t")
        edit_id = made if isinstance(made, int) else made["id"]
        map_edits.update(conn, edit_id, 1, status=map_edits.ACCEPTED)
        conn.commit()
        conn.close()

    def test_nightly_does_nothing_without_accepted_edits(self):
        r = self.launch("nightly")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("принятых правок нет", r.stdout)
        self.assertFalse(os.path.isdir(os.path.join(self.pi, "roads", "out")))

    def test_nightly_builds_once_per_new_edits(self):
        self.add_edit()
        r = self.launch("nightly")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("правки изменились", r.stdout)
        self.assertEqual(len(os.listdir(os.path.join(self.vps, "pi", "inbox"))), 1)
        r = self.launch("nightly")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("новых правок нет", r.stdout)
        self.assertEqual(len(os.listdir(os.path.join(self.pi, "roads", "out"))), 1, "второй сборки нет")
        self.add_edit("ещё")
        r = self.launch("nightly")
        self.assertIn("правки изменились", r.stdout, r.stdout + r.stderr)

    def test_build_log_names_lost_edits_and_build_json_counts_them(self):
        self.add_edit()
        r = self.launch("roads")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("правка 2 не легла: дальше 25 м от дороги", r.stdout)
        out = os.path.join(self.pi, "roads", "out")
        archive = os.path.join(out, os.listdir(out)[0])
        with tarfile.open(archive) as tar:
            names = tar.getnames()
            build = json.load(tar.extractfile("meta/build.json"))
        self.assertIn("candidate/edits_report.json", names)
        self.assertEqual(build["edits_lost"], 1)

    def test_failed_build_uploads_nothing(self):
        write(os.path.join(self.vps, "update_roads.sh"), "#!/bin/bash\necho СТОП: метрики; exit 1\n")
        r = self.launch("roads")
        self.assertEqual(r.returncode, 1)
        self.assertFalse(os.path.exists(os.path.join(self.vps, "pi", "inbox"))
                         and os.listdir(os.path.join(self.vps, "pi", "inbox")))

    def test_no_upload_builds_and_keeps_archive_on_pi(self):
        r = self.launch("roads", "--no-upload")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertFalse(os.path.isdir(os.path.join(self.vps, "pi", "inbox"))
                         and os.listdir(os.path.join(self.vps, "pi", "inbox")))
        self.assertEqual(len(os.listdir(os.path.join(self.pi, "roads", "out"))), 1)

    def test_vps_refusal_is_retried_then_reported(self):
        import pi_build
        calls = []

        def fake_gate(*words, stdin=None, stdout=None, timeout=0):
            calls.append(words[0])
            return 75, b""
        with mock.patch.object(pi_build, "gate", fake_gate), mock.patch.object(pi_build, "UPLOAD_PAUSE_S", 0), \
                mock.patch.object(pi_build, "UPLOAD_RETRY_S", -1), mock.patch.object(pi_build.time, "sleep"):
            path = write(os.path.join(self.tmp, "a.tgz"), b"x")
            self.assertEqual(pi_build.upload(path, sha(b"x"), 1), 75)
        self.assertGreaterEqual(len(calls), 1)


def open_lines(path):
    with open(path) as f:
        return f.read().split()


class ThermalTest(unittest.TestCase):
    """Горячо — сборка стоит (SIGSTOP), остыло — идёт дальше и доходит до конца."""

    def test_hot_pauses_and_cool_resumes(self):
        import threading
        import time
        import pi_build
        tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, tmp)
        temp = write(os.path.join(tmp, "temp"), "60000")
        marks = os.path.join(tmp, "marks")
        script = f"for i in $(seq 1 40); do echo $i >> {marks}; sleep 0.05; done"
        with mock.patch.multiple(pi_build, TEMP_FILE=temp, TEMP_POLL_S=0.05):
            def heat():
                time.sleep(0.4)
                write(temp, "80000")
                time.sleep(0.6)
                self.frozen = len(open_lines(marks))
                time.sleep(0.4)
                self.still = len(open_lines(marks))
                write(temp, "60000")
            t = threading.Thread(target=heat)
            t.start()
            code, _, _ = pi_build.run_logged(["bash", "-c", script], os.path.join(tmp, "log"))
            t.join()
        self.assertEqual(code, 0)
        self.assertEqual(self.frozen, self.still, "на паузе шаг не двигается")
        with open(marks) as f:
            self.assertEqual(len(f.read().split()), 40, "после остывания дошёл до конца")

    def test_hot_before_step_waits(self):
        import pi_build
        tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, tmp)
        temp = write(os.path.join(tmp, "temp"), "80000")
        calls = []
        with mock.patch.multiple(pi_build, TEMP_FILE=temp, TEMP_POLL_S=0):
            with mock.patch.object(pi_build.time, "sleep", lambda s: calls.append(s) or write(temp, "60000")):
                pi_build.wait_cool("шаг")
        self.assertEqual(len(calls), 1)


class CamerasDiffTest(unittest.TestCase):
    def test_since_last_counts_by_point_and_type(self):
        import pi_vps
        prev = [{"lat": 41.0, "lon": 69.0, "type": "a"}, {"lat": 41.1, "lon": 69.1, "type": "a"}]
        cand = [{"lat": 41.0, "lon": 69.0, "type": "a"}, {"lat": 41.1, "lon": 69.1, "type": "b"},
                {"lat": 41.2, "lon": 69.2, "type": "a"}]
        self.assertEqual(pi_vps.cameras_diff(prev, cand, None)["since_last"], {"added": 2, "removed": 1, "same": 1})


class BotActionsTest(Base):
    """Кнопки бота на Pi: файлы действий и честные ответы."""

    def test_action_files_follow_the_bot_format(self):
        folder = os.path.join(HERE, "bot-actions")
        ids = set()
        for name in sorted(os.listdir(folder)):
            with open(os.path.join(folder, name)) as f:
                a = json.load(f)
            self.assertRegex(a["id"], r"^[a-z0-9-]+$")
            self.assertNotIn(a["id"], ids)
            ids.add(a["id"])
            self.assertEqual(a["command"][0], "/usr/local/sbin/radarmap-pi-build")
            self.assertIn(a["command"][1], ("cameras", "run", "status"))
        self.assertEqual(ids, {"radarmap-cameras", "radarmap-roads", "radarmap-osrm", "radarmap-status"})

    def test_cameras_check_runs_registry_and_reports_both_bases(self):
        api = os.path.join(self.vps, "api")
        write(os.path.join(api, "update_cameras.py"),
              "import json\nopen(%r,'w').write(json.dumps([{'lat':41.3,'lon':69.2001,'type':'a'},"
              "{'lat':40.0,'lon':70.0,'type':'a'},{'lat':40.1,'lon':70.0,'type':'b'}]))\n"
              "print('2026-12-09 15:00:00 CANDIDATE UPDATED: 3 cameras')\n"
              % os.path.join(self.vps, "www", "cameras_candidate.json"))
        write(os.path.join(self.vps, "www", "version.json"), json.dumps({"version": 14, "count": 3745}))
        write(os.path.join(self.vps, "www", "cameras.json"), json.dumps(
            [{"lat": 41.3, "lon": 69.2, "type": "a"}, {"lat": 41.5, "lon": 69.5, "type": "a"}]))
        r = self.gate("cameras-check")
        self.assertEqual(r.returncode, 0, r.stderr)
        out = json.loads(r.stdout)
        self.assertEqual((out["live"]["version"], out["candidate"]["count"]), (14, 3))
        self.assertEqual(out["diff"]["vs_live"], {"live": 2, "new_in_registry": 2, "gone_from_registry": 1})
        import pi_build
        text = "\n".join(pi_build.cameras_report(out))
        self.assertIn("CANDIDATE UPDATED", text)
        self.assertIn("в реестре новых 2, пропало из реестра 1", text)
        self.assertIn("на маке", text)
        self.assertIn("deploy_db.sh", text)

    def test_short_status_fits_the_bot(self):
        import pi_build
        state = {"roads": {"delivered": "2026-12-13T08:00:00+05:00"}, "osrm": {"failed": "2026-12-07 аудит"}}
        vps = {"status": {"roads": {"accepted": "2026-12-13T08:40:00+05:00"},
                          "osrm-mld": {"rejected": "2026-12-08 osrm-mld-2026-12-07.tgz: проба"},
                          "osrm-ch": {"waiting": "не ночь"}},
               "roads_pbf": {"mtime": "2026-12-13T04:19:00+05:00"}, "inodes_free": 1200000}
        lines = pi_build.short_status(state, vps, 61.2)
        self.assertLessEqual(len(lines), 8)
        text = "\n".join(lines)
        for want in ("принят 2026-12-13T08:40", "отказ", "ждёт", "61 °C"):
            self.assertIn(want, text)


class AdviceTest(unittest.TestCase):
    NOW = datetime.datetime(2026, 12, 14, 9, 0, tzinfo=datetime.timezone(datetime.timedelta(hours=5)))

    def ids(self, state, vps, prev=None):
        import pi_build
        items = pi_build.advise(state, vps, self.NOW, prev)
        for a in items:
            self.assertIn(a["level"], ("info", "warn", "crit"))
            self.assertTrue(a["text"])
        return {a["id"]: a for a in items}

    def healthy(self):
        state = {"roads": {"delivered": "2026-12-13T08:00:00+05:00", "delivered_key": {"pbf": "m"}},
                 "osrm": {"delivered": "2026-12-08T03:00:00+05:00"}}
        vps = {"roads_pbf": {"md5": "m", "mtime": "2026-12-13T04:19:00+05:00"},
               "roads_published": "2026-12-13T10:05:00+05:00",
               "status": {"roads": {"accepted": "2026-12-13T08:40:00+05:00", "built_at": "2026-12-13T07:50:00+05:00"}},
               "cameras": {"candidate": 3190, "vs_live": {"new_in_registry": 0, "gone_from_registry": 277}}}
        return state, vps

    def test_healthy_system_gives_no_advice(self):
        self.assertEqual(self.ids(*self.healthy(), {"cameras_candidate": 3190}), {})

    def test_failures_lateness_rejections_and_waits(self):
        state, vps = self.healthy()
        state["roads"]["failed"] = "2026-12-13T09:00:00+05:00 код 1"
        vps["status"]["osrm-mld"] = {"rejected": "2026-12-09T03:00:00+05:00 osrm-mld-2026-12-08.tgz: проба: 3 пары"}
        vps["status"]["roads"]["built_at"] = "2026-12-16T00:00:00+05:00"
        vps["cameras"]["vs_live"]["new_in_registry"] = 5
        vps["cameras"]["candidate_mtime"] = "2026-11-30T05:00:00+05:00"
        got = self.ids(state, vps, {"cameras_candidate": 3190})
        self.assertEqual(got["radarmap-roads-failed"]["action"], "radarmap-roads")
        self.assertIn("проба: 3 пары", got["radarmap-osrm-mld-rejected"]["text"])
        self.assertEqual(got["radarmap-cameras-new"]["level"], "warn", "ждёт больше недели")
        self.assertIn("на маке", got["radarmap-cameras-new"]["text"])
        self.assertIn("publish_roads.sh", got["radarmap-roads-unpublished"]["text"])

    def test_late_builds_drop_and_silent_vps(self):
        state, vps = self.healthy()
        vps["roads_pbf"] = {"md5": "new", "mtime": "2026-12-12T04:19:00+05:00"}
        state["osrm"]["delivered"] = "2026-10-01T03:00:00+05:00"
        vps["cameras"]["candidate"] = 2000
        got = self.ids(state, vps, {"cameras_candidate": 3190})
        self.assertIn("radarmap-roads-late", got)
        self.assertIn("radarmap-osrm-late", got)
        self.assertIn("radarmap-cameras-drop", got)
        self.assertEqual(list(self.ids(state, {})), ["radarmap-vps-silent"])


class ReleaseNowTest(Base):
    """«Выпустить сейчас»: запрос панели, опрос Pi, снятие запроса, этапы."""

    def setUp(self):
        super().setUp()
        self.inbox = os.path.join(self.vps, "pi", "inbox")
        os.makedirs(self.inbox)
        write(os.path.join(self.vps, "work", "roads_tiles_candidate", "roads_report.json"),
              json.dumps({"built_at": "2026-12-01T04:30:00+05:00"}))
        self.sent = []
        self.v.notify = self.sent.append
        self.t0 = (datetime.datetime.now().astimezone() - datetime.timedelta(hours=3)).replace(microsecond=0)

    def accept(self):
        return self.v.accept_roads(self.v.Args(["accept", "roads", "--now"]))

    def at(self, minutes):
        return (self.t0 + datetime.timedelta(minutes=minutes)).isoformat(timespec="seconds")

    def test_request_is_idempotent_and_atomic(self):
        a = self.v.request_roads("zafar", now=self.t0)
        b = self.v.request_roads("other")
        self.assertEqual(a, b)
        self.assertEqual(json.load(open(self.v.WANT_ROADS)), {"at": self.at(0), "by": "zafar"})
        self.assertEqual([n for n in os.listdir(self.v.PI) if ".tmp" in n], [])

    def test_want_roads_gate_command(self):
        r = self.gate("want-roads")
        self.assertEqual(json.loads(r.stdout), {"want": False, "at": None})
        self.v.request_roads("zafar", now=self.t0)
        self.assertEqual(json.loads(self.gate("want-roads").stdout), {"want": True, "at": self.at(0)})
        self.assertNotEqual(self.gate("want-roads x").returncode, 0)

    def test_rejected_request_is_not_polled_and_can_be_renewed(self):
        self.v.request_roads("zafar", now=self.t0)
        self.v.set_status("roads", picked_at=self.at(5), picked_for=self.at(0))
        roads_archive(os.path.join(self.inbox, "roads-2026-12-13T0515.tgz"), self.at(0), tamper=True)
        self.assertEqual(self.accept(), 1)
        self.assertFalse(json.loads(self.gate("want-roads").stdout)["want"])
        self.assertEqual(self.v.roads_progress()["stage"], "rejected")
        self.assertIn("sha", self.v.roads_progress()["error"])
        again = self.v.request_roads("zafar", now=self.t0 + datetime.timedelta(minutes=30))
        self.assertEqual(again["at"], self.at(30))

    def test_get_edits_marks_pickup_once(self):
        self.v.request_roads("zafar", now=self.t0)
        self.v.mark_picked(self.v.read_want())
        first = self.v.load_status()["roads"]["picked_at"]
        self.v.mark_picked(self.v.read_want())
        self.assertEqual(self.v.load_status()["roads"]["picked_at"], first)
        self.assertEqual(self.v.load_status()["roads"]["picked_for"], self.at(0))

    def test_request_cleared_only_by_newer_candidate(self):
        self.v.request_roads("zafar", now=self.t0)
        # сборка началась до запроса и кончилась после: правок запроса в ней нет
        self.v.set_status("roads", picked_at=self.at(-30), picked_for=self.at(-60))
        roads_archive(os.path.join(self.inbox, "roads-2026-12-13T0515.tgz"), self.at(10))
        self.assertEqual(self.accept(), 0)
        self.assertTrue(os.path.exists(self.v.WANT_ROADS))
        self.assertNotIn("панели", self.sent[-1])
        # новая сборка, начатая после запроса
        self.v.set_status("roads", picked_at=self.at(20), picked_for=self.at(0))
        roads_archive(os.path.join(self.inbox, "roads-2026-12-13T0900.tgz"), self.at(200))
        self.assertEqual(self.accept(), 0)
        self.assertFalse(os.path.exists(self.v.WANT_ROADS))
        self.assertIn("Карта собрана с правками панели", self.sent[-1])
        self.assertIn("publish_roads.sh --auto", self.sent[-1])

    def test_satisfied_pure(self):
        want = {"at": self.at(0), "by": "x"}
        self.assertTrue(self.v.request_satisfied(want, self.at(60), self.at(5)))
        self.assertFalse(self.v.request_satisfied(want, self.at(-5), self.at(-9)))
        self.assertFalse(self.v.request_satisfied(want, self.at(60), None))
        self.assertFalse(self.v.request_satisfied(want, self.at(60), self.at(-1)))

    def test_progress_stages(self):
        now = self.t0 + datetime.timedelta(minutes=100)
        self.assertEqual(self.v.roads_progress(now)["stage"], "idle")
        self.v.request_roads("zafar", now=self.t0)
        p = self.v.roads_progress(now)
        self.assertEqual((p["stage"], p["by"], p["requested_at"], p["eta_minutes"]), ("requested", "zafar", self.at(0), 250))
        self.v.set_status("roads", picked_at=self.at(10), picked_for=self.at(0), minutes=200)
        p = self.v.roads_progress(now)
        self.assertEqual((p["stage"], p["started_at"], p["eta_minutes"]), ("building", self.at(10), 110))
        self.v.set_status("roads", received=self.at(95))
        p = self.v.roads_progress(now)
        self.assertEqual((p["stage"], p["received_at"]), ("received", self.at(95)))
        os.remove(self.v.WANT_ROADS)
        self.v.set_status("roads", last_request={"at": self.at(0), "by": "zafar", "picked_at": self.at(10),
                                                 "received_at": self.at(95), "accepted_at": self.at(99)})
        p = self.v.roads_progress(now)
        self.assertEqual((p["stage"], p["accepted_at"]), ("accepted", self.at(99)))
        self.assertEqual(self.v.roads_progress(now + datetime.timedelta(days=4))["stage"], "idle")

    def test_stale_received_before_pickup_is_not_received(self):
        self.v.request_roads("zafar", now=self.t0)
        self.v.set_status("roads", received=self.at(-500), picked_at=self.at(10), picked_for=self.at(0))
        self.assertEqual(self.v.roads_progress(self.t0 + datetime.timedelta(minutes=20))["stage"], "building")


class PollDecisionTest(unittest.TestCase):
    def test_start_only_when_wanted_and_unit_idle(self):
        import pi_build as pb
        want = {"want": True, "at": "2026-12-14T10:00:00+05:00"}
        self.assertTrue(pb.should_start_roads(want, "inactive"))
        self.assertTrue(pb.should_start_roads(want, "failed"))
        for busy in ("active", "activating", "deactivating"):
            self.assertFalse(pb.should_start_roads(want, busy), busy)
        self.assertFalse(pb.should_start_roads(None, "inactive"))
        self.assertFalse(pb.should_start_roads({"want": False, "at": None}, "inactive"))

    def test_poll_calls_systemctl_start_no_block(self):
        import pi_build as pb
        want = {"want": True, "at": "2026-12-14T10:00:00+05:00"}
        with mock.patch.object(pb, "gate_want", return_value=want), mock.patch.object(pb, "unit_state", return_value="inactive"), \
                mock.patch.object(pb.subprocess, "run", return_value=mock.Mock(returncode=0)) as run:
            self.assertEqual(pb.cmd_poll(None), 0)
        run.assert_called_once_with(["systemctl", "start", "--no-block", "radarmap-pi-roads.service"])
        with mock.patch.object(pb, "gate_want", return_value=want), mock.patch.object(pb, "unit_state", return_value="activating"), \
                mock.patch.object(pb.subprocess, "run") as run:
            self.assertEqual(pb.cmd_poll(None), 0)
        run.assert_not_called()

    def test_gate_want_ignores_unreachable_gate(self):
        import pi_build as pb
        with mock.patch.object(pb, "gate", return_value=(255, b"")):
            self.assertIsNone(pb.gate_want())
        with mock.patch.object(pb, "gate", return_value=(0, b'{"want": false, "at": null}')):
            self.assertIsNone(pb.gate_want())
        with mock.patch.object(pb, "gate", return_value=(0, b'{"want": true, "at": "2026-12-14T10:00:00+05:00"}')):
            self.assertTrue(pb.gate_want()["want"])

    def test_old_build_does_not_satisfy_a_request(self):
        import pi_build as pb
        want = {"want": True, "at": "2026-12-14T10:00:00+05:00"}
        self.assertTrue(pb.want_needs_build(want, {"built": "2026-12-14T09:00:00+05:00"}))
        self.assertTrue(pb.want_needs_build(want, {}))
        self.assertFalse(pb.want_needs_build(want, {"built": "2026-12-14T11:00:00+05:00"}))
        self.assertFalse(pb.want_needs_build(None, {}))


    def test_same_failed_build_is_not_repeated(self):
        import pi_build as pb
        key = {"pbf": "a", "edits": "b", "code": "c"}
        want = {"want": True, "at": "2026-12-15T13:51:27+05:00"}
        st = {"failed": "2026-12-16T18:15:03+05:00 код 1", "failed_key": key,
              "built": "2026-12-15T13:21:56+05:00"}
        self.assertTrue(pb.repeat_of_failure(want, st, key))
        self.assertFalse(pb.repeat_of_failure(want, st, dict(key, code="d")))
        self.assertFalse(pb.repeat_of_failure(dict(want, at="2026-12-16T19:00:00+05:00"), st, key))
        self.assertFalse(pb.repeat_of_failure(want, {"failed": st["failed"]}, key))


class PiPureTest(unittest.TestCase):
    def test_edits_hash_ignores_the_daily_date(self):
        import pi_build
        a = {"updatedAt": "2026-12-13", "items": [{"id": 1}]}
        self.assertEqual(pi_build.items_hash(a), pi_build.items_hash(dict(a, updatedAt="2026-12-14")))
        self.assertNotEqual(pi_build.items_hash(a), pi_build.items_hash({"items": []}))

    def test_local_set_found_only_by_matching_manifest(self):
        import pi_build
        tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, tmp)
        line = "a" * 64 + "  uzbekistan.osrm.ebg"
        write(os.path.join(tmp, "x", "manifest.txt"), f"algorithm ch\n{line}\n")
        write(os.path.join(tmp, "y", "manifest.txt"), f"algorithm mld\n{line}\n")
        dirs = [os.path.join(tmp, d) for d in ("x", "y")]
        self.assertEqual(pi_build.find_local_set("mld", [line], dirs), dirs[1])
        self.assertIsNone(pi_build.find_local_set("mld", ["b" * 64 + "  uzbekistan.osrm.ebg"], dirs))


if __name__ == "__main__":
    unittest.main()
