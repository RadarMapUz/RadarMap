import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import report  # noqa: E402

THEME = "nonisolated static let typeSteps: [CGFloat] = [12, 15, 19, 24, 30, 38, 46]\n"


def project(files):
    root = tempfile.mkdtemp()
    for rel, text in {"RadarMap/DesignSystem/Theme.swift": THEME, **files}.items():
        path = os.path.join(root, rel)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "w", encoding="utf-8") as f:
            f.write(text)
    return root


class SnapTests(unittest.TestCase):
    steps = [12.0, 15.0, 19.0, 24.0, 30.0, 38.0, 46.0]

    def test_tie_goes_to_the_larger_step(self):
        self.assertEqual(report.snap(17, self.steps), 19)
        self.assertEqual(report.snap(13.5, self.steps), 15)

    def test_below_and_above_the_scale_clamp(self):
        self.assertEqual(report.snap(9, self.steps), 12)
        self.assertEqual(report.snap(60, self.steps), 46)

    def test_nearest_step(self):
        self.assertEqual(report.snap(13, self.steps), 12)
        self.assertEqual(report.snap(22, self.steps), 24)


class MeasureTests(unittest.TestCase):
    def test_counts_fonts_by_step_area_and_weight(self):
        root = project({"RadarMap/Features/Fines/A.swift":
                        ".font(.rounded(11)) .font(.dense(13, .semibold))\n"
                        ".font(.denseNumeral(30, .heavy))\n",
                        "RadarMap/CarPlay/B.swift": ".font(.numeral(17, .bold))\n"})
        m = report.measure(root)
        self.assertEqual(m["fonts_total"], 4)
        self.assertEqual(m["sizes"], {12: 2, 19: 1, 30: 1})
        self.assertEqual(m["areas"]["Fines"], {12: 2, 30: 1})
        self.assertEqual(m["areas"]["CarPlay"], {19: 1})
        self.assertEqual(m["weights"]["regular"], 1)
        self.assertEqual(m["shares"]["small_type.total"], 50.0)
        self.assertEqual(m["shares"]["bold_weight.total"], 75.0)

    def test_comment_lines_are_skipped(self):
        root = project({"RadarMap/Features/Map/A.swift":
                        "// .font(.rounded(12)) cornerRadius: 8 .easeOut(duration: 1)\n"
                        "    // .buttonStyle(.plain)\n"})
        m = report.measure(root)
        self.assertEqual(m["fonts_total"], 0)
        self.assertEqual(sum(m["counts"].values()), 0)

    def test_literal_counters(self):
        root = project({"RadarMap/Features/Map/A.swift":
                        "RoundedRectangle(cornerRadius: 8) .cornerRadius(5)\n"
                        "RoundedRectangle(cornerRadius: Theme.cornerSmall)\n"
                        "withMotion(.easeOut(duration: 0.2)) .motionAnimation(.spring(duration: 1), value: x)\n"
                        ".buttonStyle(.plain) .buttonStyle(.borderless) .buttonStyle(PressableStyle())\n"
                        ".font(.system(size: 12)) .font(.caption)\n"})
        counts = report.measure(root)["counts"]
        self.assertEqual(counts["radius_literals"], 2)
        self.assertEqual(counts["raw_curves"], 2)
        self.assertEqual(counts["plain_buttons"], 2)
        self.assertEqual(counts["system_fonts"], 2)

    def test_curves_inside_motion_tokens_do_not_count(self):
        root = project({"RadarMap/DesignSystem/Motion.swift":
                        "static let standard: Animation = .snappy(duration: 0.3)\n"})
        self.assertEqual(report.measure(root)["counts"]["raw_curves"], 0)


class RatchetTests(unittest.TestCase):
    current = {"counts": {"radius_literals": 42, "raw_curves": 41},
               "shares": {"small_type.total": 44.6}}

    def test_same_or_better_passes(self):
        baseline = {"counts": {"radius_literals": 42, "raw_curves": 45},
                    "shares": {"small_type.total": 44.6}}
        self.assertEqual(report.regressions(self.current, baseline), [])

    def test_any_extra_literal_fails(self):
        baseline = {"counts": {"radius_literals": 41, "raw_curves": 41}, "shares": {}}
        self.assertEqual(len(report.regressions(self.current, baseline)), 1)

    def test_share_tolerates_a_point_but_not_more(self):
        self.assertEqual(report.regressions(self.current, {"shares": {"small_type.total": 43.6}}), [])
        self.assertEqual(len(report.regressions(self.current, {"shares": {"small_type.total": 43.5}})), 1)


if __name__ == "__main__":
    unittest.main()
