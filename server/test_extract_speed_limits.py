#!/usr/bin/env python3
"""Разбор maxspeed и ворота публикации лимитов.

Тестов у этого файла не было вовсе — он и в репозитории-то не лежал. Здесь
проверяется то, что попадает водителю на экран цифрой лимита и суммой штрафа.
"""
import gzip
import hashlib
import json
import os
import tempfile
import unittest

import extract_speed_limits as sl


class ParseLimitTest(unittest.TestCase):
    def test_plain_number(self):
        self.assertEqual(sl.parse_limit("70"), 70)

    def test_with_units(self):
        self.assertEqual(sl.parse_limit("70 km/h"), 70)

    def test_first_of_a_list(self):
        # "50;30" — сезонное ограничение; берём первое, оно основное.
        self.assertEqual(sl.parse_limit("50;30"), 50)

    def test_miles_are_skipped(self):
        # Мили в Узбекистане не встречаются, но встречаются в чужих правках,
        # и молча превратить 50 mph в 50 км/ч значит занизить лимит на треть.
        self.assertIsNone(sl.parse_limit("50 mph"))

    def test_words_are_skipped(self):
        for word in ("none", "signals", "walk", "RU:urban", ""):
            self.assertIsNone(sl.parse_limit(word), word)

    def test_absurd_values_are_skipped(self):
        # Опечатка в OSM («130» → «1300») не должна отключить превышение на
        # целой дороге.
        self.assertIsNone(sl.parse_limit("1300"))
        self.assertIsNone(sl.parse_limit("3"))
        self.assertEqual(sl.parse_limit("130"), 130)


class GateTest(unittest.TestCase):
    def test_normal_month_passes(self):
        allowed, _why = sl.decide(21558, 21700)
        self.assertTrue(allowed)

    def test_truncated_extract_is_refused(self):
        # Главный сценарий, ради которого ворота и стоят: выгрузка приехала
        # обрезанной, файл собрался успешно и выглядит обычным — просто меньше.
        allowed, why = sl.decide(21558, 9000)
        self.assertFalse(allowed)
        self.assertIn("не бывает", why)

    def test_absurdly_small_is_refused_even_without_history(self):
        allowed, _why = sl.decide(0, 100)
        self.assertFalse(allowed)

    def test_first_build_passes(self):
        allowed, _why = sl.decide(0, 21558)
        self.assertTrue(allowed)

    def test_growth_is_capped_too(self):
        # Удвоение так же неправдоподобно, как и потеря половины: скорее всего
        # сменился фильтр, а не страна.
        allowed, _why = sl.decide(21558, 50000)
        self.assertFalse(allowed)


class PreviousCountTest(unittest.TestCase):
    def test_reads_existing_file(self):
        with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False) as f:
            json.dump({"version": 1, "segments": [[60, [41.0, 69.0, 41.1, 69.1]]]}, f)
            path = f.name
        try:
            self.assertEqual(sl.previous_count(path), 1)
        finally:
            os.unlink(path)

    def test_missing_file_is_zero_not_a_crash(self):
        self.assertEqual(sl.previous_count("/nonexistent/limits.json"), 0)

    def test_broken_file_is_zero_not_a_crash(self):
        with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False) as f:
            f.write("{битый")
            path = f.name
        try:
            self.assertEqual(sl.previous_count(path), 0)
        finally:
            os.unlink(path)


class RoadClassTests(unittest.TestCase):
    """Класс дороги в выгрузке: без него лимит — половина ответа."""

    def test_known_types_map_to_client_codes(self):
        # Контракт с RoadClass в RadarMap/Models/RoadShape.swift.
        self.assertEqual(sl.road_class_code("primary"), 3)
        self.assertEqual(sl.road_class_code("primary_link"), 3)
        self.assertEqual(sl.road_class_code("service"), 7)
        self.assertEqual(sl.road_class_code("living_street"), 6)

    def test_unknown_type_is_zero_not_a_crash(self):
        # Чужой тег не должен ронять месячную сборку лимитов.
        self.assertEqual(sl.road_class_code("raceway"), 0)
        self.assertEqual(sl.road_class_code(None), 0)

    def test_every_code_is_a_class_the_client_knows(self):
        self.assertTrue(set(sl.ROAD_CLASS_CODES.values()) <= set(range(1, 9)))


class PublishedFilesTests(unittest.TestCase):
    """Что раздаёт nginx с gzip_static: .gz обязан совпадать с файлом.

    С 01.09 по 27.09.2026 телефоны получали лимиты от 15 июля: скрипт обновлял
    .json, а nginx отдавал оставшийся рядом старый .gz.
    """

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.out = os.path.join(self.dir, "speed_limits.json")

    def tearDown(self):
        for name in os.listdir(self.dir):
            os.unlink(os.path.join(self.dir, name))
        os.rmdir(self.dir)

    def write_both(self):
        sl.write_published(self.out, '{"v":1}')
        sl.write_published(self.out.replace(".json", "_v2.json"), '{"v":2}')

    def test_gz_is_written_with_the_file_and_matches_it(self):
        sl.write_published(self.out, '{"segments":[]}')
        with open(self.out, "rb") as f, open(self.out + ".gz", "rb") as g:
            self.assertEqual(gzip.decompress(g.read()), f.read())
        self.assertFalse(os.path.exists(self.out + ".tmp"))
        self.assertFalse(os.path.exists(self.out + ".gz.tmp"))

    def test_rewrite_replaces_a_stale_gz(self):
        with open(self.out + ".gz", "wb") as g:
            g.write(gzip.compress(b'{"july":true}'))
        sl.write_published(self.out, '{"september":true}')
        with open(self.out + ".gz", "rb") as g:
            self.assertEqual(gzip.decompress(g.read()), b'{"september":true}')

    def test_fresh_when_everything_matches(self):
        self.write_both()
        self.assertTrue(sl.companions_fresh(self.out))

    def test_stale_gz_is_not_fresh(self):
        # Ровно боевой случай: сегменты те же, хэш тот же, а .gz — июльский.
        self.write_both()
        with open(self.out + ".gz", "wb") as g:
            g.write(gzip.compress(b'{"july":true}'))
        self.assertFalse(sl.companions_fresh(self.out))

    def test_missing_v2_is_not_fresh(self):
        # Второй боевой случай: v2 на проде не выкладывался ни разу (404).
        sl.write_published(self.out, '{"v":1}')
        self.assertFalse(sl.companions_fresh(self.out))

    def test_missing_gz_is_not_fresh(self):
        self.write_both()
        os.unlink(self.out + ".gz")
        self.assertFalse(sl.companions_fresh(self.out))

class MainRoadFloorTests(unittest.TestCase):
    def test_main_roads_below_sixty_are_raised(self):
        # «В городе радары все 60»: 50 на проспекте — это не знак у камеры.
        segments = [[50, 3, []], [40, 5, []], [30, 2, []], [80, 3, []], [60, 4, []]]
        self.assertEqual(sl.floor_main_roads(segments), 3)
        self.assertEqual([s[0] for s in segments], [60, 60, 60, 80, 60])

    def test_yards_and_service_roads_keep_their_signs(self):
        # 20 у школы и 5 на парковке — настоящие знаки, камер там нет.
        segments = [[20, 6, []], [40, 6, []], [5, 7, []], [30, 8, []]]
        self.assertEqual(sl.floor_main_roads(segments), 0)
        self.assertEqual([s[0] for s in segments], [20, 40, 5, 30])



def fake_segments(count=sl.MIN_SEGMENTS, limit=80):
    """Сегменты, проходящие ворота: улицы на восток, по одной на 0.001° широты."""
    out = []
    for i in range(count):
        lat = round(40.0 + i * 0.001, 5)
        out.append([limit, 3, [lat, 69.0, lat, 69.001, lat, 69.002, lat, 69.003, lat, 69.004]])
    return out


def maxspeed_edit(lat, lon=69.002, limit=60, ident=1):
    return {"id": ident, "kind": "maxspeed", "status": 1, "geom": [lon, lat], "raw": [lon, lat],
            "anchor": {"cls": 3, "name": "", "bearing": 90.0, "atNode": False},
            "props": {"limit": limit, "both": False}}


class PanelEditsWiringTests(unittest.TestCase):
    """Правки панели в кроне: без файла всё как раньше, с файлом — отметка рядом с поправками."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.out = os.path.join(self.dir, "speed_limits.json")
        self.saved = (sl.OUT, sl.PANEL_EDITS, sl.OVERRIDES, sl.collect)
        sl.OUT = self.out
        sl.OVERRIDES = os.path.join(self.dir, "нет_поправок.json")
        sl.PANEL_EDITS = os.path.join(self.dir, "limit_edits.json")
        self.calls = []

        def collect(pbf, wanted=frozenset(), near=()):
            self.calls.append((wanted, list(near)))
            return fake_segments(), 0, []
        sl.collect = collect

    def tearDown(self):
        sl.OUT, sl.PANEL_EDITS, sl.OVERRIDES, sl.collect = self.saved
        for name in os.listdir(self.dir):
            os.unlink(os.path.join(self.dir, name))
        os.rmdir(self.dir)

    def read(self, suffix=".json"):
        with open(self.out.replace(".json", suffix), encoding="utf-8") as handle:
            return json.load(handle)

    def write_edits(self, doc):
        with open(sl.PANEL_EDITS, "w", encoding="utf-8") as handle:
            if isinstance(doc, str):
                handle.write(doc)
            else:
                json.dump(doc, handle)

    def test_without_the_file_nothing_changes(self):
        self.assertEqual(sl.main(), 0)
        self.assertEqual(self.calls, [(frozenset(), [])], "без правок сборщик не ищет дороги вокруг")
        for suffix in (".json", "_v2.json"):
            doc = self.read(suffix)
            self.assertNotIn("panel_edits", doc)
            self.assertNotIn("limit_overrides", doc)
        # Прежняя формула хэша: выкладка кода без правок не переписывает файл телефонам.
        with open(self.out + ".hash") as handle:
            stored = handle.read().strip()
        expected = hashlib.sha256(json.dumps([fake_segments(), None], separators=(",", ":"),
                                             sort_keys=True).encode()).hexdigest()
        self.assertEqual(stored, expected)

    def test_second_run_without_edits_is_unchanged(self):
        self.assertEqual(sl.main(), 0)
        version = self.read()["version"]
        self.assertEqual(sl.main(), 0)
        self.assertEqual(self.read()["version"], version)

    def test_edits_are_applied_and_marked_in_both_files(self):
        target = 40.0 + 10 * 0.001
        self.write_edits({"items": [maxspeed_edit(target), maxspeed_edit(41.5, lon=70.5, ident=2),
                                    {"id": 3, "kind": "lanes", "status": 1, "geom": [69.0, 40.0]}]})
        self.assertEqual(sl.main(), 0)
        self.assertEqual(self.calls[0][1], [(round(target, 5), 69.002), (41.5, 70.5)])
        v1, v2 = self.read(), self.read("_v2.json")
        self.assertEqual(v1["panel_edits"], v2["panel_edits"])
        mark = v2["panel_edits"]
        self.assertEqual(sorted(mark), ["applied", "failed", "sha"])
        self.assertEqual(mark["applied"], ["1"])
        self.assertIn("2", mark["failed"], "правка мимо дорог — в отметке, а не потеряна")
        self.assertIn(60, {segment[0] for segment in v2["segments"]})
        self.assertEqual(len(v1["segments"]), len(v2["segments"]))

    def test_removing_the_last_edit_rewrites_the_file(self):
        self.write_edits({"items": [maxspeed_edit(40.0 + 10 * 0.001)]})
        sl.main()
        self.write_edits({"items": []})
        sl.main()
        self.assertNotIn(60, {segment[0] for segment in self.read("_v2.json")["segments"]})
        self.assertEqual(self.read()["panel_edits"]["applied"], [])

    def test_broken_file_cancels_publication(self):
        # Битый файл — не «правок нет»: иначе 40 у школы молча вернулось бы к OSM.
        self.write_edits("{битый")
        self.assertEqual(sl.main(), 1)
        self.assertEqual(self.calls, [])
        self.assertFalse(os.path.exists(self.out))

    def test_panel_goes_after_official_overrides(self):
        segments = fake_segments()
        zone = segments[0]
        calls = []

        def fake_overlay(found, ways, doc, zones=None):
            calls.append("поправки")
            zones[id(zone)] = 80
            return found, {"sha": "x", "applied": ["a"], "failed": {}}

        saved = sl.overlay_overrides
        sl.overlay_overrides = fake_overlay
        try:
            result, mark, panel = sl.assemble(segments, [], {"format": 1, "overrides": []},
                                              [maxspeed_edit(40.0, limit=100)])
        finally:
            sl.overlay_overrides = saved
        self.assertEqual(calls, ["поправки"])
        self.assertEqual(mark["applied"], ["a"])
        self.assertIn("официальной поправки", panel["failed"]["1"])
        self.assertIs(result[0], zone)


if __name__ == "__main__":
    unittest.main(verbosity=1)
