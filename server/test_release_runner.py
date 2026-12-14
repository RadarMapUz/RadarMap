#!/usr/bin/env python3
"""Служба выпуска: каналы, ворота, откат — ssh и локальные команды подменены."""
import base64
import json
import os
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


if __name__ == "__main__":
    unittest.main()
