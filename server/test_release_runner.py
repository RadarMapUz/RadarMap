#!/usr/bin/env python3
"""Служба выпуска: каналы, ворота, откат — ssh и локальные команды подменены."""
import base64
import json
import os
import shutil
import subprocess
import tempfile
import unittest

import release_runner as rr


def done(stdout="", code=0, stderr=""):
    return subprocess.CompletedProcess([], code, stdout, stderr)


def envelope(version):
    payload = json.dumps({"version": version}).encode()
    return json.dumps({"payload": base64.b64encode(payload).decode(), "sig": "x"})


def hotspots_file(spots):
    payload = json.dumps({"version": 1, "spots": spots}).encode()
    return json.dumps({"payload": base64.b64encode(payload).decode(), "sig": "x"})


class World(unittest.TestCase):
    """Фальшивый сервер и мак: всё, что уходит наружу, записывается."""

    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.saved = {name: getattr(rr, name) for name in
                      ("ssh", "run", "upload", "sleep", "CAMERAS", "ARCHIVE_DIR", "LOCK", "HOME", "OVERRIDES_LAST", "POLL_SECONDS")}
        rr.CAMERAS = os.path.join(self.tmp, "cameras.json")
        rr.ARCHIVE_DIR = os.path.join(self.tmp, "releases")
        rr.HOME = self.tmp
        rr.LOCK = os.path.join(self.tmp, "lock")
        rr.OVERRIDES_LAST = os.path.join(self.tmp, "overrides_last.json")
        rr.sleep = lambda s: None
        with open(rr.CAMERAS, "w") as f:
            f.write('[{"id":1}]')
        self.reports, self.calls, self.finished, self.heartbeats = [], [], [], 0
        self.release = None
        self.overrides_version, self.db_version = 4, 10
        self.live_sha, self.candidate_sha = "old", "new"
        self.progress = [{"stage": "building", "eta_minutes": 130}, {"stage": "accepted"}]
        self.run_fail = {}            # подстрока команды → (код, строки)
        self.add_output = ["вписано новых 1", "дальше: bash server/deploy_db.sh 11"]
        self.hotspots = hotspots_file([{"lat": 41.3, "lon": 69.2}])
        self.uploaded = []
        rr.ssh, rr.run = self.fake_ssh, self.fake_run
        rr.upload = self.fake_upload

    def fake_upload(self, local, remote):
        with open(local) as f:
            self.uploaded.append((remote, f.read()))
        if remote.endswith("hotspots.json"):
            self.hotspots = self.uploaded[-1][1]
        return ""

    def tearDown(self):
        for name, value in self.saved.items():
            setattr(rr, name, value)

    def fake_ssh(self, command, data=None, timeout=120):
        if command.endswith("--release-heartbeat"):
            self.heartbeats += 1
            return done('{"ok": true}\n')
        if command.endswith("--release-next"):
            return done(json.dumps({"release": self.release}) + "\n")
        if command.endswith("--release-report"):
            self.reports.append(json.loads(data))
            return done('{"ok": true}\n')
        if command.endswith("--release-finish"):
            self.finished.append(json.loads(data))
            return done('{"ok": true}\n')
        if command.endswith("hotspots.json"):
            return done(self.hotspots) if self.hotspots else done("", 1)
        if command.endswith("overrides.json"):
            return done(envelope(self.overrides_version))
        if command.endswith("version.json"):
            return done(json.dumps({"version": self.db_version}))
        if command == "python3 -":
            if "request_roads" in data:
                self.calls.append(("request_roads", data))
                return done('{"at": "t"}\n')
            if "roads_progress" in data:
                return done(json.dumps(self.progress.pop(0) if len(self.progress) > 1 else self.progress[0]) + "\n")
            return done(json.dumps({"live": self.live_sha, "candidate": self.candidate_sha}) + "\n")
        raise AssertionError("неожиданный ssh: " + command)

    def fake_run(self, cmd, env=None, cwd=None, on_line=None):
        self.calls.append((cmd, env))
        text = " ".join(map(str, cmd))
        for needle, (code, lines) in self.run_fail.items():
            if needle in text:
                return code, lines
        lines = []
        if "add_cameras" in text:
            lines = self.add_output
        if "publish_overrides" in text:
            self.overrides_version = int(cmd[2])
            with open(rr.OVERRIDES_LAST, "w") as f:
                f.write(envelope(self.overrides_version))
            self.published_file = envelope(self.overrides_version)
        if "publish_hotspots" in text:
            self.hotspots = hotspots_file([{"lat": 41.3, "lon": 69.2}, {"lat": 41.4, "lon": 69.3, "mod": 1}])
        if "deploy_db" in text:
            self.db_version = int(cmd[2])
        if "publish_roads" in text:
            lines = ["=== 1/4: кандидат", "=== 3б/4: MVT", "=== 4/4: индексы"]
            for line in lines:
                if on_line:
                    on_line(line)
            self.live_sha = self.candidate_sha
        if "rollback_roads" in text:
            self.live_sha = self.rolled_to
        return 0, lines

    def cmds(self, needle):
        return [c for c in self.calls if isinstance(c[0], list) and needle in " ".join(map(str, c[0]))]

    def states(self, channel):
        return [r["state"] for r in self.reports if r["channel"] == channel]

    def last(self, channel):
        return [r for r in self.reports if r["channel"] == channel][-1]

    def make(self, kind="release", channels=("cameras", "camdb", "map"), **extra):
        self.release = {"id": 7, "kind": kind, "of": None, "by": "admin",
                        "channels": [dict({"channel": c, "waiver": ""}, **extra.get(c, {})) for c in channels]}


class ReleaseTests(World):

    def test_nothing_to_do_is_quiet_but_heartbeat_called(self):
        self.assertEqual(rr.main(), 0)
        self.assertEqual(self.heartbeats, 1)
        self.assertEqual(self.reports, [])
        self.assertEqual(self.finished, [])

    def test_all_channels_pass(self):
        self.make()
        # publish_overrides пишет файл, который потом читает сервер
        self.assertEqual(rr.main(), 0)
        for channel in ("cameras", "camdb", "map"):
            self.assertEqual(self.last(channel)["state"], "done", channel)
        self.assertEqual(self.last("cameras")["before"]["version"], 4)
        self.assertEqual(self.last("cameras")["after"]["version"], 5)
        self.assertEqual(self.last("camdb")["after"], {"version": 11})
        self.assertEqual(self.last("camdb")["before"]["version"], 10)
        self.assertTrue(os.path.exists(self.last("camdb")["before"]["archive"]))
        self.assertEqual(self.last("map")["before"], {"index_sha": "old"})
        self.assertEqual(self.last("map")["after"], {"index_sha": "new"})
        self.assertEqual(self.finished, [{"release": 7}])
        self.assertEqual(self.cmds("publish_overrides")[0][0][2:], ["5", "--yes"])

    def test_map_waits_and_reports_eta(self):
        self.make(channels=("map",))
        rr.main()
        messages = [r.get("message", "") for r in self.reports if r["state"] == "running"]
        self.assertTrue(any("2 ч 10 мин" in m for m in messages), messages)
        self.assertGreaterEqual(self.heartbeats, 2)

    def test_map_gate_is_failed_with_gate_flag(self):
        self.make(channels=("map",), map={"waiver": ""})
        self.run_fail["publish_roads"] = (1, ["=== 1/4", "СТОП: тайлов исчезло: 2"])
        rr.main()
        last = self.last("map")
        self.assertEqual(last["state"], "failed")
        self.assertTrue(last["gate"])
        self.assertIn("тайлов исчезло", last["error"])
        self.assertNotIn("RADARMAP_ALLOW_BIG", self.cmds("publish_roads")[0][1])

    def test_map_waiver_goes_to_env(self):
        self.make(channels=("map",), map={"waiver": "дома поехали"})
        rr.main()
        self.assertEqual(self.cmds("publish_roads")[0][1]["RADARMAP_ALLOW_BIG"], "дома поехали")

    def test_map_rejected_build_fails(self):
        self.make(channels=("map",))
        self.progress = [{"stage": "rejected", "error": "мало дорог"}]
        rr.main()
        self.assertEqual(self.last("map")["state"], "failed")
        self.assertIn("мало дорог", self.last("map")["error"])
        self.assertEqual(self.cmds("publish_roads"), [])

    def test_map_wrong_live_after_publish_fails(self):
        self.make(channels=("map",))
        orig = self.fake_run

        def run(cmd, env=None, cwd=None, on_line=None):
            result = orig(cmd, env, cwd, on_line)
            self.live_sha = "other"
            return result
        rr.run = run
        rr.main()
        self.assertEqual(self.last("map")["state"], "failed")

    def test_add_cameras_no_changes_is_skipped(self):
        self.make(channels=("camdb",))
        self.add_output = ["новых и изменённых камер из панели нет"]
        rr.main()
        self.assertEqual(self.last("camdb")["state"], "skipped")
        self.assertEqual(self.cmds("deploy_db"), [])

    def test_camdb_verification_fails_on_wrong_version(self):
        self.make(channels=("camdb",))
        orig = self.fake_run

        def run(cmd, env=None, cwd=None, on_line=None):
            result = orig(cmd, env, cwd, on_line)
            self.db_version = 10
            return result
        rr.run = run
        rr.main()
        self.assertEqual(self.last("camdb")["state"], "failed")

    def test_cameras_failure_does_not_stop_camdb(self):
        self.make(channels=("cameras", "camdb"))
        self.run_fail["publish_overrides"] = (1, ["не подписываю: исправьте решения"])
        rr.main()
        self.assertEqual(self.last("cameras")["state"], "failed")
        self.assertIn("не подписываю", self.last("cameras")["error"])
        self.assertEqual(self.last("camdb")["state"], "done")
        self.assertEqual(self.finished, [{"release": 7}])

    def test_exception_in_channel_is_reported(self):
        self.make(channels=("cameras", "camdb"))

        def broken(ctx):
            raise ValueError("сломалось")
        rr.RELEASE["cameras"] = broken
        try:
            rr.main()
        finally:
            rr.RELEASE["cameras"] = rr.release_cameras
        self.assertEqual(self.last("cameras")["state"], "failed")
        self.assertIn("сломалось", self.last("cameras")["error"])
        self.assertEqual(self.last("camdb")["state"], "done")

    def test_ssh_down_exits_75(self):
        def down(*a, **k):
            raise rr.SshDown("нет связи")
        rr.ssh = down
        self.assertEqual(rr.main(), 75)


class HotspotsTests(World):
    def test_release_archives_publishes_and_reports_counts(self):
        old = self.hotspots
        self.make(channels=("hotspots",))
        rr.main()
        self.assertEqual(len(self.cmds("publish_hotspots")), 1)
        last = self.last("hotspots")
        self.assertEqual(last["state"], "done")
        self.assertIn("модератором: 1", last["message"])
        with open(last["before"]["archive"]) as f:
            self.assertEqual(f.read(), old, "прежний файл сохранён для отката")

    def test_publish_failure_is_reported(self):
        self.run_fail["publish_hotspots"] = (1, ["точка вне Узбекистана"])
        self.make(channels=("hotspots",))
        rr.main()
        self.assertEqual(self.last("hotspots")["state"], "failed")
        self.assertIn("вне Узбекистана", self.last("hotspots")["error"])

    def test_hotspots_go_before_the_long_map_build(self):
        self.make(channels=("map", "hotspots"))
        rr.main()
        order = [r["channel"] for r in self.reports if r["state"] == "running"]
        self.assertLess(order.index("hotspots"), order.index("map"))

    def test_rollback_uploads_archive_and_checks_it(self):
        archive = os.path.join(self.tmp, "hotspots-old.json")
        with open(archive, "w") as f:
            f.write(hotspots_file([]))
        self.make(kind="rollback", channels=("hotspots",),
                  hotspots={"rollback": {"before": {"archive": archive}}})
        rr.main()
        self.assertEqual(self.uploaded[-1][0], rr.WEBROOT + "/hotspots.json")
        self.assertEqual(self.last("hotspots")["state"], "done")

    def test_rollback_without_archive_fails(self):
        self.make(kind="rollback", channels=("hotspots",), hotspots={"rollback": {"before": {}}})
        rr.main()
        self.assertEqual(self.last("hotspots")["state"], "failed")


class RollbackTests(World):

    def test_map_rollback_runs_script_and_checks_index(self):
        self.make(kind="rollback", channels=("map",),
                  map={"rollback": {"before": {"index_sha": "prev"}, "after": {"index_sha": "new"}}})
        self.rolled_to = "prev"
        self.live_sha = "new"
        rr.main()
        self.assertEqual(len(self.cmds("rollback_roads")), 1)
        self.assertEqual(self.last("map")["state"], "done")
        self.assertEqual(self.last("map")["after"], {"index_sha": "prev"})

    def test_map_rollback_wrong_index_fails(self):
        self.make(kind="rollback", channels=("map",), map={"rollback": {"before": {"index_sha": "prev"}}})
        self.rolled_to = "something"
        rr.main()
        self.assertEqual(self.last("map")["state"], "failed")

    def test_camdb_rollback_restores_old_content_as_next_version(self):
        archive = os.path.join(self.tmp, "camdb-v9.json")
        with open(archive, "w") as f:
            json.dump({"version": 9, "cameras": '[{"id":99}]', "version_json": "{}"}, f)
        self.make(kind="rollback", channels=("camdb",),
                  camdb={"rollback": {"before": {"version": 9, "archive": archive}, "after": {"version": 10}}})
        rr.main()
        self.assertEqual(self.cmds("deploy_db")[0][0][2], "11")
        with open(rr.CAMERAS) as f:
            self.assertEqual(f.read(), '[{"id":99}]')
        self.assertEqual(self.last("camdb")["state"], "done")
        self.assertEqual(self.last("camdb")["after"]["version"], 11)

    def test_camdb_rollback_without_archive_fails(self):
        self.make(kind="rollback", channels=("camdb",), camdb={"rollback": {"before": {"archive": "/нет/такого"}}})
        rr.main()
        self.assertEqual(self.last("camdb")["state"], "failed")
        self.assertEqual(self.cmds("deploy_db"), [])

    def test_cameras_rollback_republishes_current_snapshot(self):
        # Панель уже сняла решения откатываемого выпуска; служба выпускает
        # текущий снимок новой версией — тем же скриптом, что и обычно.
        self.make(kind="rollback", channels=("cameras",), cameras={"rollback": {}})
        rr.main()
        self.assertEqual(len(self.cmds("publish_overrides")), 1)


class SearchPatchTests(World):
    """Канал «Адреса и места»: архив прежнего файла, публикация, проверка, откат."""

    def setUp(self):
        super().setUp()
        self.saved_last = rr.SEARCH_LAST
        rr.SEARCH_LAST = os.path.join(self.tmp, "search_last.json")
        self.search_file = envelope(3)
        self.marked = []
        self.known_version = 0
        self.published_args = []
        self.key = os.path.join(self.tmp, "ota.pem")
        made = subprocess.run(["openssl", "genpkey", "-algorithm", "ed25519", "-out", self.key], capture_output=True)
        if made.returncode != 0:
            self.skipTest("нет openssl с Ed25519")
        os.environ["RADARMAP_OTA_KEY"] = self.key
        self.addCleanup(os.environ.pop, "RADARMAP_OTA_KEY", None)
        self.base_ssh, self.base_run = rr.ssh, rr.run

        def ssh(command, data=None, timeout=120):
            if command.endswith("search_patch.json"):
                return done(self.search_file) if self.search_file else done("", 1)
            if command.endswith("--search-patch-known-version"):
                return done('{"version": %d}\n' % self.known_version)
            if "--mark-search-patch" in command:
                self.marked.append(command.split("--mark-search-patch ", 1)[1])
                return done('{"published": 1}\n')
            return self.base_ssh(command, data, timeout)

        def run(cmd, env=None, cwd=None, on_line=None):
            text = " ".join(map(str, cmd))
            if "publish_search_patch" in text:
                self.calls.append((cmd, env))
                for needle, (code, lines) in self.run_fail.items():
                    if needle in text:
                        return code, lines
                self.published_args.append(cmd[2:])
                self.search_file = envelope(int(cmd[2]))
                with open(rr.SEARCH_LAST, "w") as handle:
                    handle.write(self.search_file)
                return 0, ["опубликовано"]
            return self.base_run(cmd, env, cwd, on_line)
        rr.ssh, rr.run = ssh, run

    def tearDown(self):
        rr.SEARCH_LAST = self.saved_last
        super().tearDown()

    def test_channel_archives_old_file_publishes_next_version_and_checks(self):
        old = self.search_file
        self.make(channels=("search",))
        rr.main()
        last = self.last("search")
        self.assertEqual(last["state"], "done", last)
        self.assertEqual(self.published_args, [["4", "--yes"]])
        self.assertEqual((last["before"]["version"], last["after"]["version"]), (3, 4))
        with open(last["before"]["archive"]) as handle:
            self.assertEqual(handle.read(), old, "прежняя заплатка сохранена для отката")

    def test_first_publication_has_no_archive(self):
        self.search_file = None
        self.make(channels=("search",))
        rr.main()
        self.assertEqual(self.last("search")["state"], "done")
        self.assertEqual(self.published_args, [["1", "--yes"]])
        self.assertNotIn("archive", self.last("search")["before"])

    def test_publish_failure_is_reported_with_the_reason(self):
        self.run_fail["publish_search_patch"] = (1, ["не подписываю: дом вне Узбекистана"])
        self.make(channels=("search",))
        rr.main()
        self.assertEqual(self.last("search")["state"], "failed")
        self.assertIn("вне Узбекистана", self.last("search")["error"])

    def test_server_serving_another_version_fails_the_check(self):
        orig = rr.run

        def run(cmd, env=None, cwd=None, on_line=None):
            result = orig(cmd, env, cwd, on_line)
            self.search_file = envelope(3)
            return result
        rr.run = run
        self.make(channels=("search",))
        rr.main()
        self.assertEqual(self.last("search")["state"], "failed")
        self.assertIn("ждали 4", self.last("search")["error"])

    def test_channel_goes_before_the_map_and_after_cameras(self):
        self.make(channels=("map", "search", "cameras"))
        rr.main()
        order = [r["channel"] for r in self.reports if r["state"] == "running"]
        first = {c: order.index(c) for c in ("cameras", "search", "map")}
        self.assertLess(first["cameras"], first["search"])
        self.assertLess(first["search"], first["map"])

    def uploading(self):
        def upload(local, remote):
            result = self.fake_upload(local, remote)
            if remote.endswith("search_patch.json"):
                self.search_file = self.uploaded[-1][1]
            return result
        rr.upload = upload

    def archive_of(self, version, houses=()):
        payload = {"version": version, "generated": "2026-12-01", "venues": [], "aliases": [],
                   "houses": [{"street": "Навои", "number": "1", "lat": 41.3, "lon": 69.2} for _ in houses]}
        path = os.path.join(self.tmp, "search_patch-v%d.json" % version)
        with open(path, "w") as handle:
            handle.write(json.dumps({"payload": base64.b64encode(json.dumps(payload).encode()).decode(), "sig": "x"}))
        return path

    def payload_on_server(self):
        return json.loads(base64.b64decode(json.loads(self.search_file)["payload"]))

    def test_rollback_publishes_the_old_content_under_a_new_signed_version(self):
        archive = self.archive_of(3, houses=(1,))
        self.search_file = envelope(4)
        self.uploading()
        self.make(kind="rollback", channels=("search",),
                  search={"rollback": {"before": {"version": 3, "archive": archive}, "after": {"version": 4}}})
        rr.main()
        self.assertEqual(self.uploaded[-1][0], rr.WEBROOT + "/search_patch.json")
        self.assertEqual(self.last("search")["state"], "done", self.last("search"))
        now = self.payload_on_server()
        self.assertEqual(now["version"], 5, "версия растёт: 4 уже лежала на телефонах")
        self.assertEqual(len(now["houses"]), 1)
        self.assertEqual(self.marked, ["5 --like 3"], "панель узнаёт новую версию и чей это состав")
        self.assertEqual(rr.local_envelope_version(rr.SEARCH_LAST), 5, "точка отсчёта следующего выпуска обновлена")
        envelope_now = json.loads(self.search_file)
        pub, payload_file, sig_file = (os.path.join(self.tmp, n) for n in ("pub.pem", "p.bin", "s.bin"))
        subprocess.run(["openssl", "pkey", "-in", self.key, "-pubout", "-out", pub], check=True)
        with open(payload_file, "wb") as handle:
            handle.write(base64.b64decode(envelope_now["payload"]))
        with open(sig_file, "wb") as handle:
            handle.write(base64.b64decode(envelope_now["sig"]))
        ok = subprocess.run(["openssl", "pkeyutl", "-verify", "-pubin", "-inkey", pub, "-rawin",
                             "-in", payload_file, "-sigfile", sig_file], capture_output=True)
        self.assertEqual(ok.returncode, 0, "подпись откатной заплатки сходится")

    def test_next_release_after_rollback_goes_above_everything_seen(self):
        archive = self.archive_of(3)
        self.search_file = envelope(4)
        self.uploading()
        self.make(kind="rollback", channels=("search",),
                  search={"rollback": {"before": {"version": 3, "archive": archive}}})
        rr.main()
        self.assertEqual(rr.local_envelope_version(rr.SEARCH_LAST), 5)
        self.make(channels=("search",))
        rr.main()
        self.assertEqual(self.published_args[-1], ["6", "--yes"])

    def test_version_never_reuses_a_number_known_to_the_panel_or_archives(self):
        self.known_version = 9
        self.make(channels=("search",))
        rr.main()
        self.assertEqual(self.published_args, [["10", "--yes"]])
        os.makedirs(rr.ARCHIVE_DIR, exist_ok=True)
        with open(os.path.join(rr.ARCHIVE_DIR, "search_patch-v14.json"), "w") as handle:
            handle.write(envelope(14))
        self.assertEqual(rr.next_version(3, os.path.join(self.tmp, "none.json"), "search_patch-"), 15)

    def test_rollback_of_the_first_publication_publishes_an_empty_patch(self):
        self.search_file = envelope(1)
        self.uploading()
        self.make(kind="rollback", channels=("search",),
                  search={"rollback": {"before": {"version": 0, "sha256": None}, "after": {"version": 1}}})
        rr.main()
        self.assertEqual(self.last("search")["state"], "done", self.last("search"))
        now = self.payload_on_server()
        self.assertEqual((now["version"], now["houses"], now["venues"], now["aliases"]), (2, [], [], []))
        self.assertEqual(self.marked, ["2 --empty"])

    def test_rollback_without_archive_fails(self):
        self.make(kind="rollback", channels=("search",), search={"rollback": {"before": {}}})
        rr.main()
        self.assertEqual(self.last("search")["state"], "failed")
        self.assertEqual(self.uploaded, [])


class PublishScriptTests(unittest.TestCase):
    """publish_search_patch.sh целиком: ssh и scp подменены скриптами, ключ —
    настоящий Ed25519 из openssl, подпись проверяется тем же openssl."""

    HERE = os.path.dirname(os.path.abspath(__file__))

    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.tmp, True)
        self.bin = os.path.join(self.tmp, "bin")
        self.www = os.path.join(self.tmp, "www")
        os.makedirs(self.bin)
        os.makedirs(self.www)
        self.key = os.path.join(self.tmp, "ota.pem")
        made = subprocess.run(["openssl", "genpkey", "-algorithm", "ed25519", "-out", self.key],
                              capture_output=True)
        if made.returncode != 0:
            self.skipTest("нет openssl с Ed25519")
        self.patch = {"version": 4, "generated": "2026-12-14",
                      "houses": [{"street": "Навои", "number": "12А", "lat": 41.3, "lon": 69.25}],
                      "venues": [], "aliases": []}
        self.admin = os.path.join(self.tmp, "fake_admin.py")
        self.marks = os.path.join(self.tmp, "marks.log")
        self.write_admin()
        # ssh хост команда → выполняем команду здесь; scp [-q] из в, где «h:» — просто метка.
        self.script("ssh", 'shift; exec sh -c "$1"')
        self.script("scp", 'args=(); for a in "$@"; do [ "$a" = "-q" ] && continue; args+=("${a#h:}"); done; '
                           'exec cp "${args[0]}" "${args[1]}"')
        self.env = dict(os.environ, PATH=self.bin + os.pathsep + os.environ["PATH"], RADARMAP_HOST="h",
                        RADARMAP_WEBROOT=self.www, RADARMAP_ADMIN=self.admin, RADARMAP_OTA_KEY=self.key,
                        RADARMAP_SEARCH_PATCH_LAST=os.path.join(self.tmp, "last.json"), HOME=self.tmp)

    def script(self, name, body):
        path = os.path.join(self.bin, name)
        with open(path, "w") as handle:
            handle.write("#!/bin/bash\n" + body + "\n")
        os.chmod(path, 0o755)

    def write_admin(self):
        with open(self.admin, "w") as handle:
            handle.write("import sys, json\n"
                         "if '--export-search-patch' in sys.argv:\n"
                         "    print('шум от панели')\n"
                         "    print(json.dumps(%r, ensure_ascii=False))\n"
                         "elif '--mark-search-patch' in sys.argv:\n"
                         "    open(%r, 'a').write(sys.argv[-1] + '\\n')\n" % (self.patch, self.marks))

    def run_script(self, *args):
        return subprocess.run(["bash", os.path.join(self.HERE, "publish_search_patch.sh"), *args],
                              env=self.env, capture_output=True, text=True, timeout=60)

    def test_publishes_a_signed_file_the_key_verifies(self):
        done_ = self.run_script("4", "--yes")
        self.assertEqual(done_.returncode, 0, done_.stdout + done_.stderr)
        with open(os.path.join(self.www, "search_patch.json")) as handle:
            envelope_ = json.load(handle)
        payload = base64.b64decode(envelope_["payload"])
        self.assertEqual(json.loads(payload)["houses"][0]["number"], "12А")
        pub = subprocess.run(["openssl", "pkey", "-in", self.key, "-pubout"], capture_output=True, text=True).stdout
        pub_path = os.path.join(self.tmp, "pub.pem")
        sig_path = os.path.join(self.tmp, "sig")
        payload_path = os.path.join(self.tmp, "payload")
        with open(pub_path, "w") as handle:
            handle.write(pub)
        with open(sig_path, "wb") as handle:
            handle.write(base64.b64decode(envelope_["sig"]))
        with open(payload_path, "wb") as handle:
            handle.write(payload)
        verified = subprocess.run(["openssl", "pkeyutl", "-verify", "-pubin", "-inkey", pub_path, "-rawin",
                                   "-in", payload_path, "-sigfile", sig_path], capture_output=True)
        self.assertEqual(verified.returncode, 0, verified.stderr)
        with open(self.marks) as handle:
            self.assertEqual(handle.read().split(), ["4"], "панель узнала, какая версия опубликована")
        self.assertTrue(os.path.exists(os.path.join(self.tmp, "last.json")))
        self.assertFalse(os.path.exists(os.path.join(self.www, "search_patch.json.tmp")), "файл ложится атомарно")

    def test_dry_run_signs_nothing_on_the_server(self):
        done_ = self.run_script("4", "--dry-run")
        self.assertEqual(done_.returncode, 0, done_.stdout + done_.stderr)
        self.assertFalse(os.path.exists(os.path.join(self.www, "search_patch.json")))
        self.assertIn("не заливаю", done_.stdout)
        self.assertIn("домов: 1", done_.stdout)

    def test_refuses_a_patch_that_is_not_valid(self):
        self.patch["houses"][0]["lat"] = 10.0
        self.write_admin()
        done_ = self.run_script("4", "--yes")
        self.assertNotEqual(done_.returncode, 0)
        self.assertIn("вне Узбекистана", done_.stdout)
        self.assertFalse(os.path.exists(os.path.join(self.www, "search_patch.json")))

    def test_refuses_a_stale_version_and_a_version_that_is_not_a_number(self):
        self.write_admin()
        self.assertEqual(self.run_script("4", "--yes").returncode, 0)
        again = self.run_script("4", "--yes")
        self.assertNotEqual(again.returncode, 0, "та же версия второй раз не подписывается")
        shell = self.run_script("4; touch /tmp/pwned", "--yes")
        self.assertNotEqual(shell.returncode, 0)
        self.assertIn("только цифры", shell.stdout)

    def test_asks_for_a_yes_without_a_terminal(self):
        done_ = self.run_script("4")
        self.assertNotEqual(done_.returncode, 0)
        self.assertIn("нет терминала", done_.stdout)


if __name__ == "__main__":
    unittest.main()
