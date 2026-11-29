#!/usr/bin/env python3
"""Тесты shoot.py без симулятора: подставной Runner отвечает вместо simctl.

    python3 -m unittest discover -s tools/car_frames
"""
import datetime
import io
import os
import subprocess
import sys
import tempfile
import unittest
from contextlib import redirect_stdout

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import shoot  # noqa: E402
from test_check import GOOD, LOG_PREFIX, line  # noqa: E402

T0 = datetime.datetime(2026, 11, 29, 20, 0, 0)


class FakeRunner(shoot.Runner):
    """Журнал — строки по кадру; `fail` — подстрока команды, на которой simctl падает."""

    def __init__(self, logs=None, fail=None, timeout_on=None):
        super().__init__("FAKE-UDID", dry=False)
        self.logs = list(logs or [])
        self.fail = fail
        self.timeout_on = timeout_on
        self.commands = []
        self.clock = T0
        self.container = tempfile.mkdtemp()
        os.makedirs(os.path.join(self.container, "Documents"))

    def run(self, command, timeout):
        text = " ".join(command)
        self.commands.append(text)
        if self.timeout_on and self.timeout_on in text:
            raise subprocess.TimeoutExpired(command, timeout)
        if self.fail and self.fail in text:
            return 1, "", "упал"
        if "log show" in text:
            return 0, "\n".join(self.logs.pop(0) if self.logs else []), ""
        if "io FAKE-UDID screenshot" in text:
            from PIL import Image
            Image.new("RGB", (1206, 2622), "black").save(command[-1])
        return 0, "", ""

    def now(self):
        return self.clock

    def wait(self, seconds):
        self.clock += datetime.timedelta(seconds=seconds)


def quiet(fn, *args, **kwargs):
    with redirect_stdout(io.StringIO()):
        return fn(*args, **kwargs)


class ShootTest(unittest.TestCase):

    def setUp(self):
        self.out = tempfile.mkdtemp()
        self.frames = [("tile", "480x400", "day", "city50"), ("tile", "480x400", "night", "city50")]

    def test_lines_come_from_log_show_over_the_frame_window(self):
        runner = FakeRunner(logs=[[LOG_PREFIX + GOOD], [LOG_PREFIX + line(тема="ночь")]])
        lines, silent = quiet(shoot.shoot, runner, self.out, self.frames, settle=25)
        self.assertEqual(len(lines), 2)
        self.assertEqual(silent, [])
        shows = [c for c in runner.commands if "log show" in c]
        self.assertEqual(len(shows), 2)
        # Окно — от запуска (с запасом) до после снимка: хвост не теряется.
        self.assertIn("--start 2026-11-29 19:59:57 --end 2026-11-29 20:00:28", shows[0])
        self.assertFalse(any("log stream" in c for c in runner.commands))
        self.assertEqual(quiet(shoot.verify, lines, self.frames, silent), 0)

    def test_frame_without_lines_is_red(self):
        runner = FakeRunner(logs=[[LOG_PREFIX + GOOD], []])
        lines, silent = quiet(shoot.shoot, runner, self.out, self.frames, settle=25)
        self.assertEqual(silent, ["плитка 480x400 ночь city50"])
        report = io.StringIO()
        self.assertEqual(shoot.verify(lines, self.frames, silent, out=report), 1)
        self.assertIn("КРАСНЫЙ плитка 480x400 ночь city50: строк «КАДР» нет", report.getvalue())
        self.assertIn("Проверено кадров: 1 из 2", report.getvalue())

    def test_lines_of_another_frame_do_not_count(self):
        # Строки есть, но все про день: ночной кадр не проверен.
        report = io.StringIO()
        self.assertEqual(shoot.verify([GOOD], self.frames, out=report), 1)
        self.assertIn("ночь city50: строк «КАДР» нет", report.getvalue())

    def test_lines_with_another_key_stay_out_of_the_frame(self):
        # Ночной кадр: хвост дневного (запас окна) и стартовая строка до темы.
        tail = LOG_PREFIX + GOOD
        early = LOG_PREFIX + line(тема="день", курс="0", meY="0.614")
        night = LOG_PREFIX + line(тема="ночь")
        runner = FakeRunner(logs=[[LOG_PREFIX + GOOD], [tail, early, night]])
        lines, silent = quiet(shoot.shoot, runner, self.out, self.frames, settle=25)
        self.assertEqual(lines, [LOG_PREFIX + GOOD, night])
        self.assertEqual(silent, [])

    def test_app_is_terminated_when_screenshot_fails(self):
        runner = FakeRunner(fail="screenshot")
        with self.assertRaises(SystemExit):
            quiet(shoot.shoot, runner, self.out, self.frames[:1], settle=1)
        self.assertIn("terminate", runner.commands[-1])

    def test_timeout_becomes_a_message(self):
        runner = FakeRunner(timeout_on="launch")
        with self.assertRaises(SystemExit) as caught:
            quiet(shoot.shoot, runner, self.out, self.frames[:1], settle=1)
        self.assertIn("не ответил", str(caught.exception))
        self.assertIn("terminate", runner.commands[-1])

    def test_clean_start_removes_trip_checkpoint_and_history_only(self):
        runner = FakeRunner()
        documents = os.path.join(runner.container, "Documents")
        for name in ("trip_inflight-1764432000-ab12cd34.json", "trips.json", "cameras_remote.json"):
            open(os.path.join(documents, name), "w").close()
        os.makedirs(os.path.join(documents, "trips"))
        open(os.path.join(documents, "trips", "2026-11.json"), "w").close()
        removed = shoot.clean_trips(runner)
        self.assertEqual(sorted(removed), ["trip_inflight-1764432000-ab12cd34.json", "trips", "trips.json"])
        self.assertEqual(os.listdir(documents), ["cameras_remote.json"])

    def test_every_frame_starts_clean(self):
        runner = FakeRunner(logs=[[GOOD], [line(тема="ночь")]])
        documents = os.path.join(runner.container, "Documents")
        original = runner.run

        def run(command, timeout):
            # Каждая сцена оставляет слепок, как убитая поездка.
            if "launch" in command:
                open(os.path.join(documents, "trip_inflight-1-x.json"), "w").close()
            return original(command, timeout)

        runner.run = run
        quiet(shoot.shoot, runner, self.out, self.frames, settle=1)
        # Слепок второй сцены остался, первой — убран перед второй.
        self.assertEqual(os.listdir(documents), ["trip_inflight-1-x.json"])

    def test_onboarding_goes_through_defaults_and_container(self):
        runner = FakeRunner()
        app = tempfile.mkdtemp(suffix=".app")
        original = runner.run

        def run(command, timeout):
            if "get_app_container" in command:
                return 0, runner.container + "\n", ""
            return original(command, timeout)

        runner.run = run
        shoot.prepare(runner, app)
        self.assertTrue(any("spawn FAKE-UDID defaults write uz.radarmap.ios hasCompletedOnboarding -bool true" in c
                            for c in runner.commands))
        import plistlib
        with open(os.path.join(runner.container, "Library", "Preferences", "uz.radarmap.ios.plist"), "rb") as h:
            self.assertIs(plistlib.load(h)["hasCompletedOnboarding"], True)

    def test_dry_run_prints_plan_without_running(self):
        text = io.StringIO()
        with redirect_stdout(text):
            code = shoot.main(["--udid", "FAKE", "--app", "/nope/RadarMap.app", "--surfaces", "tile",
                               "--sizes", "480x400", "--themes", "day", "--scenes", "city50", "--dry-run",
                               "--out", self.out])
        self.assertEqual(code, 0)
        self.assertIn("log show", text.getvalue())
        self.assertIn("чистый старт", text.getvalue())
        self.assertIn("defaults write", text.getvalue())


if __name__ == "__main__":
    unittest.main()
