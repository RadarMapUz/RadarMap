#!/usr/bin/env python3
"""Тесты check.py на нарисованных здесь же значках: что ловит и что пропускает."""
import io
import json
import os
import tempfile
import unittest

from PIL import Image, ImageDraw

import check

DAY = {"land": "#f2f3f5", "building": "#e4e6ea", "road": "#ffffff"}


def entry(file, **over):
    base = {"file": file, "name": file, "style": "a", "theme": "day", "device": "phone", "scale": 2,
            "size_pt": 22, "factor": 1.0, "bare": False, "halo": None, "noglyph": False, "rim_pt": 0,
            "alert": False, "sym": False, "gate_names": list(DAY), "gate": list(DAY.values()), "info": DAY}
    base.update(over)
    return base


def plate(path, fill, ink, mirror=True, size=48):
    image = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    pen = ImageDraw.Draw(image)
    pen.rounded_rectangle((2, 2, size - 3, size - 3), radius=10, fill=fill)
    pen.rectangle((size // 2 - 3, 12, size // 2 + 2, size - 13), fill=ink)
    pen.rectangle((12, size // 2 - 3, size - 13, size // 2 + 2), fill=ink)
    if not mirror:
        pen.rectangle((size - 14, 6, size - 4, 16), fill=(0, 0, 0, 0))
    image.save(path)


def bare(path, ink, halo, size=48):
    image = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    pen = ImageDraw.Draw(image)
    pen.ellipse((6, 6, size - 7, size - 7), fill=halo)
    pen.ellipse((11, 11, size - 12, size - 12), fill=ink)
    image.save(path)


class CheckTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.root = self.dir.name

    def tearDown(self):
        self.dir.cleanup()

    def errors(self, e):
        return check.check_entry(e, self.root, e["scale"])[0]

    def path(self, name):
        return os.path.join(self.root, name)

    def test_good_plate_passes(self):
        plate(self.path("ok.png"), (45, 111, 214, 255), (255, 255, 255, 255))
        self.assertEqual(self.errors(entry("ok.png", sym=True)), [])

    def test_red_plate_is_caught_unless_alert(self):
        plate(self.path("red.png"), (217, 48, 37, 255), (255, 255, 255, 255))
        self.assertTrue(any("красный" in e for e in self.errors(entry("red.png"))))
        self.assertFalse(any("красный" in e for e in self.errors(entry("red.png", alert=True))))
        self.assertFalse(any("красный" in e for e in self.errors(entry("red.png", red=True))),
                         "камера из базы — красный цвет типа (09.12)")

    def test_stop_sign_brick_red_counts_as_red(self):
        plate(self.path("stop.png"), (163, 59, 56, 255), (255, 255, 255, 255))
        self.assertTrue(any("красный" in e for e in self.errors(entry("stop.png"))))

    def test_amber_is_not_red(self):
        plate(self.path("amber.png"), (176, 116, 0, 255), (20, 24, 29, 255))
        self.assertFalse(any("красный" in e for e in self.errors(entry("amber.png"))))

    def test_weak_glyph_is_caught(self):
        plate(self.path("weak.png"), (107, 116, 128, 255), (150, 158, 168, 255))
        self.assertTrue(any("глиф к плашке" in e for e in self.errors(entry("weak.png"))))

    def test_plate_lost_on_map_is_caught(self):
        plate(self.path("pale.png"), (228, 230, 234, 255), (29, 29, 27, 255))
        found = self.errors(entry("pale.png"))
        self.assertTrue(any("плашка к карте «land»" in e for e in found))

    def test_rim_rescues_pale_plate(self):
        image = Image.new("RGBA", (48, 48), (0, 0, 0, 0))
        pen = ImageDraw.Draw(image)
        pen.rounded_rectangle((2, 2, 45, 45), radius=10, fill=(28, 28, 30, 255))
        pen.rounded_rectangle((6, 6, 41, 41), radius=7, fill=(255, 176, 32, 255))
        pen.rectangle((20, 14, 27, 33), fill=(20, 24, 29, 255))
        image.save(self.path("rim.png"))
        self.assertEqual(self.errors(entry("rim.png", rim_pt=1.5)), [])

    def test_asymmetry_is_caught_only_where_promised(self):
        plate(self.path("lopsided.png"), (45, 111, 214, 255), (255, 255, 255, 255), mirror=False)
        self.assertTrue(any("несимметричен" in e for e in self.errors(entry("lopsided.png", sym=True))))
        self.assertFalse(any("несимметричен" in e for e in self.errors(entry("lopsided.png", sym=False))))

    def test_bare_glyph_against_halo(self):
        bare(self.path("bare_ok.png"), (31, 95, 191, 255), (242, 243, 245, 255))
        bare(self.path("bare_weak.png"), (140, 150, 160, 255), (242, 243, 245, 255))
        args = {"bare": True, "halo": "#f2f3f5", "style": "c"}
        self.assertEqual(self.errors(entry("bare_ok.png", **args)), [])
        self.assertTrue(any("ореолу" in e for e in self.errors(entry("bare_weak.png", **args))))

    def test_small_car_icon_is_caught(self):
        plate(self.path("car.png"), (45, 111, 214, 255), (255, 255, 255, 255))
        found = self.errors(entry("car.png", device="car", size_pt=28, factor=0.5))
        self.assertTrue(any("в машине" in e for e in found))
        self.assertEqual(self.errors(entry("car.png", device="car", size_pt=28, factor=0.5, noglyph=True)), [])

    def test_run_exit_code(self):
        plate(self.path("ok.png"), (45, 111, 214, 255), (255, 255, 255, 255))
        plate(self.path("red.png"), (217, 48, 37, 255), (255, 255, 255, 255))
        good = self.path("good.json")
        bad = self.path("bad.json")
        json.dump([entry("ok.png")], open(good, "w"))
        json.dump([entry("ok.png"), entry("red.png")], open(bad, "w"))
        self.assertEqual(check.run(good, stream=io.StringIO()), 0)
        self.assertEqual(check.run(bad, stream=io.StringIO()), 1)


if __name__ == "__main__":
    unittest.main()
