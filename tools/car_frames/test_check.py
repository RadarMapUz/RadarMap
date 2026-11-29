#!/usr/bin/env python3
"""Тесты check.py на подготовленных строках «КАДР».

    python3 -m unittest discover -s tools/car_frames

GOOD — та же строка, что в RadarMapTests/DriveFrameLineTests.swift: формат
меняется в двух местах сразу.
"""
import io
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import check  # noqa: E402

GOOD = ("КАДР поверхность=плитка сцена=city50 размер=480x400 тема=день скорость=50 курс=1 стоим=0 "
        "развилка=118 камера=140/-4 камера_любая=0 ещё=0 z_цель=17.20 z=17.10 сдвиг=0.0 "
        "meY=0.880 наклон=45.0 впереди=412 тревога=- маршрут=1 линия=1 лента=0 низ=рядом "
        "я=225,334,30,36 плашка.прибор=300,341,170,49 плашка.улица=10,341,190,37")

LOG_PREFIX = "2026-11-29 20:14:03.120 Df RadarMap[4242:1a2b] [uz.radarmap.ios:location] "


def line(**changes):
    """GOOD с заменой значений; None — убрать ключ."""
    tokens = GOOD.split(" ")
    out = [tokens[0]]
    for token in tokens[1:]:
        key, _, value = token.partition("=")
        if key in changes:
            if changes[key] is None:
                continue
            value = changes.pop(key)
        out.append(f"{key}={value}")
    out += [f"{k}={v}" for k, v in changes.items() if v is not None]
    return " ".join(out)


def run(*lines, every=False):
    out = io.StringIO()
    code = check.run(list(lines), every=every, out=out)
    return code, out.getvalue()


class CheckTest(unittest.TestCase):

    def test_good_line_is_green(self):
        code, text = run(GOOD)
        self.assertEqual(code, 0, text)
        self.assertIn("ЗЕЛЁНЫЙ", text)

    def test_parses_line_with_log_prefix(self):
        self.assertEqual(check.parse(LOG_PREFIX + GOOD)["meY"], "0.880")

    def test_phone_line_is_not_a_car_frame(self):
        phone = "КАДР поверхность=телефон стоим=1 развилка=- камера=- ещё=2 z_цель=16.00 z=16.50 сдвиг=-1.0"
        self.assertIsNone(check.parse(phone))
        code, text = run(phone)
        self.assertEqual(code, 2, text)

    def test_no_lines_is_no_data(self):
        code, text = run("что-то другое", "")
        self.assertEqual(code, 2)
        self.assertIn("НЕТ ДАННЫХ", text)

    def test_tile_me_y_back_to_062_is_red(self):
        # Критерий готовности: carPlayDashboardMeY вернули на 0,62.
        code, text = run(line(meY="0.620", я="225,230,30,36"))
        self.assertEqual(code, 1, text)
        self.assertIn("КРАСНЫЙ плитка 480x400 день city50: meY=0.620", text)

    def test_car_screen_me_y_band(self):
        car = line(поверхность="машина", низ=None, meY="0.930")
        code, text = run(car)
        self.assertEqual(code, 1, text)
        self.assertIn("машина", text)
        self.assertEqual(run(line(поверхность="машина", низ=None, meY="0.861"))[0], 0)

    def test_narrow_tile_above_gauge_is_exempt(self):
        narrow = line(размер="320x300", низ="над", meY="0.620", я="145,168,30,36",
                      **{"плашка.прибор": "10,241,300,49", "плашка.улица": None})
        code, text = run(narrow)
        self.assertEqual(code, 0, text)

    def test_unknown_course_is_exempt(self):
        self.assertEqual(run(line(курс="0", meY="0.700", я="225,262,30,36"))[0], 0)
        self.assertEqual(run(line(камера_любая="1", meY="0.700", я="225,262,30,36"))[0], 0)

    def test_me_over_panel_is_red(self):
        code, text = run(line(**{"плашка.прибор": "230,341,170,49"}))
        self.assertEqual(code, 1, text)
        self.assertIn("пересекает прибор", text)

    def test_empty_panel_is_ignored(self):
        self.assertEqual(run(line(**{"плашка.улица": "240,341,0,0"}))[0], 0)

    def test_tile_at_50_needs_400_ahead_and_45_pitch(self):
        free = dict(развилка="-")
        code, text = run(line(впереди="330", **free))
        self.assertEqual(code, 1, text)
        self.assertIn("впереди=330", text)
        code, text = run(line(наклон="35.0", **free))
        self.assertEqual(code, 1, text)
        self.assertIn("наклон=35.0", text)
        # Развилка в окне — кадр ведёт к ней, обзор короче законно.
        self.assertEqual(run(line(впереди="250", развилка="200"))[0], 0)
        # Стоим и 30 км/ч — правило не про них.
        self.assertEqual(run(line(впереди="120", скорость="30", **free))[0], 0)
        self.assertEqual(run(line(впереди="120", стоим="1", **free))[0], 0)

    def test_tile_alert_icon_cap(self):
        self.assertEqual(run(line(тревога="25.9"))[0], 0)
        self.assertEqual(run(line(тревога="27.4"))[0], 0, "ромб треноги 0,72 × 38")
        code, text = run(line(тревога="36.0"))
        self.assertEqual(code, 1, text)
        self.assertIn("36.0 pt", text)
        # На экране машины потолок не действует.
        self.assertEqual(run(line(поверхность="машина", низ=None, тревога="30.6"))[0], 0)

    def test_route_needs_line_or_ribbon(self):
        code, text = run(line(линия="0", лента="0"))
        self.assertEqual(code, 1, text)
        self.assertIn("ни линии, ни ленты", text)
        self.assertEqual(run(line(линия="0", лента="1"))[0], 0)
        self.assertEqual(run(line(маршрут="0", линия="0"))[0], 0)

    def test_last_line_per_frame_wins(self):
        settling = line(meY="0.700", я="225,262,30,36")
        self.assertEqual(run(settling, GOOD)[0], 0)
        self.assertEqual(run(settling, GOOD, every=True)[0], 1)
        # Разные кадры не перекрывают друг друга.
        night = line(тема="ночь", meY="0.700", я="225,262,30,36")
        self.assertEqual(run(night, GOOD)[0], 1)

    def test_main_reads_files(self):
        with tempfile.TemporaryDirectory() as folder:
            path = os.path.join(folder, "frames.log")
            with open(path, "w", encoding="utf-8") as handle:
                handle.write(LOG_PREFIX + GOOD + "\n" + LOG_PREFIX + line(meY="0.620", я="225,230,30,36") + "\n")
            stdout = sys.stdout
            sys.stdout = io.StringIO()
            try:
                self.assertEqual(check.main([path]), 1)
                self.assertEqual(check.main([path, "--all"]), 1)
            finally:
                sys.stdout = stdout


if __name__ == "__main__":
    unittest.main()
