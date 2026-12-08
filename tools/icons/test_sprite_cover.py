#!/usr/bin/env python3
"""Каждый класс места, у которого был значок «{class}_11» в спрайте выпуска, получил значок набора."""
import json
import os
import re
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
SPRITE = os.path.join(REPO, "server", "omt", "sprite", "base.json")
DICTIONARY = os.path.join(REPO, "RadarMap", "Models", "PoiClassIcons.swift")
# Не классы мест: фигуры и вершины спрайта osm-bright.
NOT_PLACES = {"circle", "circle_stroked", "marker", "star", "triangle", "triangle_stroked", "mountain", "volcano",
              "rocket"}


def dictionary_classes():
    src = open(DICTIONARY, encoding="utf-8").read()
    table = src[src.index("let table"):src.index("var out: [String: String]")]
    # Ветка таблицы: ("значок", ["класс", …]) — классы во втором списке.
    return {kind for _icon, kinds in re.findall(r'\("([a-z\-]+)", \[([^\]]*)\]\)', table, re.S)
            for kind in re.findall(r'"([a-z_]+)"', kinds)}


class SpriteCoverTest(unittest.TestCase):
    def test_every_sprite_class_has_an_icon(self):
        sprite = {k[:-3] for k in json.load(open(SPRITE)) if k.endswith("_11")}
        missing = sorted(sprite - NOT_PLACES - dictionary_classes())
        self.assertEqual(missing, [], "классы со значком спрайта без значка набора")


if __name__ == "__main__":
    unittest.main()
