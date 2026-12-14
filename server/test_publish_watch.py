#!/usr/bin/env python3
"""Служба выпуска на маке: выпускает только то, что разрешили, и только того
кандидата, которого видели при разрешении."""
import unittest

import publish_watch as pw


class DecideTests(unittest.TestCase):

    def test_nothing_approved_waits(self):
        self.assertEqual(pw.decide({"approved": None, "candidate": "a", "live": "b"}), ("wait", None))

    def test_approved_candidate_is_published(self):
        approval = {"candidate": "a", "by": "owner"}
        self.assertEqual(pw.decide({"approved": approval, "candidate": "a", "live": "b"}),
                         ("publish", approval))

    def test_changed_candidate_is_not_published(self):
        # Разрешали одного кандидата, а на сервере уже другой: не выпускать.
        action, why = pw.decide({"approved": {"candidate": "a"}, "candidate": "c", "live": "b"})
        self.assertEqual(action, "stale")
        self.assertIn("сменился", why)

    def test_already_live_is_not_published_twice(self):
        action, _ = pw.decide({"approved": {"candidate": "a"}, "candidate": "a", "live": "a"})
        self.assertEqual(action, "stale")

    def test_missing_candidate_is_stale(self):
        action, _ = pw.decide({"approved": {"candidate": "a"}, "candidate": None, "live": "b"})
        self.assertEqual(action, "stale")


class OutputTests(unittest.TestCase):

    def test_steps_are_read_from_script_output(self):
        steps = [m.group(1) for line in ("=== 1/4: кандидат", "=== 3б/4: MVT рядом", "=== 4/4: индексы",
                                         "=== ворота публикации ===")
                 for m in [pw.STEP.match(line)] if m]
        self.assertEqual(steps, ["1", "3", "4"])

    def test_gate_stops_are_the_reason(self):
        lines = ["тайлов 10 (было 9)", "СТОП: тайлов исчезло: 2 (a, b)", "  СТОП: похудело 1"]
        self.assertEqual(pw.gate_failure(lines), ["СТОП: тайлов исчезло: 2 (a, b)", "СТОП: похудело 1"])
        self.assertEqual(pw.gate_failure(["ssh: connect timed out"]), [])


if __name__ == "__main__":
    unittest.main()
