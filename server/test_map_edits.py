#!/usr/bin/env python3
"""Тесты конструктора карты: магнит и хранилище правок.

Здесь сторожатся ЗАПРЕТЫ, потому что цена ошибки в конструкторе выше, чем в
остальной системе: всё прочее восстанавливается пересборкой из OSM, а ручную
работу восстановить неоткуда.

Магнит не имеет права выбирать за человека между двумя дорогами, посаженный
объект не имеет права уезжать от нарисованной линии, а правка не имеет права
исчезать — ни от удаления, ни от второго сохранения с другого устройства.
"""
import contextlib
import io
import json
import re
import os
import shutil
import sqlite3
import tempfile
import unittest

import map_edits


def line(*coords):
    """Ломаная из пар (lat, lon) → внутренний порядок (lon, lat)."""
    return [(lon, lat) for lat, lon in coords]


def road(cls, points, name="", flags=0):
    return {"cls": cls, "flags": flags, "points": points, "name": name}


class MagnetTests(unittest.TestCase):

    def setUp(self):
        # Проспект с севера на юг и дублёр в двадцати метрах от него.
        self.avenue = road(3, line((41.300, 69.2500), (41.310, 69.2500)), "Навои")
        # Дублёр в двадцати метрах: 0.00024° долготы на широте Ташкента.
        self.side = road(6, line((41.300, 69.25024), (41.310, 69.25024)), "Дублёр")

    def test_point_lands_on_the_axis_not_on_a_vertex(self):
        # Между вершинами упрощённой линии бывает сотня метров: посадка на
        # вершину увела бы объект туда же.
        long_road = road(3, line((41.300, 69.250), (41.310, 69.250)))
        result = map_edits.snap((69.25010, 41.3050), [long_road])
        self.assertTrue(result.on_road)
        self.assertAlmostEqual(result.point[1], 41.3050, places=5,
                               msg="объект уехал к вершине вместо проекции")

    def test_finger_reaches_further_than_the_cursor(self):
        # Палец накрывает на экране телефона метров сорок городской улицы.
        # Требовать от него точности курсора — значит требовать невозможного:
        # промах будет не ошибкой модератора, а свойством руки.
        far = (69.25035, 41.3050)   # ~29 м от оси
        self.assertFalse(map_edits.snap(far, [self.avenue]).on_road)
        self.assertTrue(map_edits.snap(far, [self.avenue],
                                       meters=map_edits.TOUCH_SNAP_METERS).on_road)

    def test_bigger_reach_still_does_not_guess(self):
        # Больший радиус даёт больше КАНДИДАТОВ, а не больше догадок: правило
        # «на неоднозначном месте не выбираем за человека» от него не слабеет.
        middle = (69.25012, 41.3050)
        result = map_edits.snap(middle, [self.avenue, self.side],
                                meters=map_edits.TOUCH_SNAP_METERS)
        self.assertFalse(result.on_road)
        self.assertGreaterEqual(len(result.ambiguous), 2)

    def test_far_point_does_not_stick(self):
        result = map_edits.snap((69.2600, 41.3050), [self.avenue])
        self.assertFalse(result.on_road)
        self.assertIsNone(result.road)

    def test_magnet_refuses_to_choose_between_two_roads(self):
        # Проспект с дублёром: угадывание здесь даёт разворот не с той
        # проезжей части.
        middle = (69.25012, 41.3050)
        result = map_edits.snap(middle, [self.avenue, self.side])
        self.assertFalse(result.on_road, "магнит выбрал за человека")
        self.assertEqual(len(result.ambiguous), 2,
                         "обе дороги обязаны быть предъявлены на выбор")

    def test_clear_winner_is_chosen(self):
        result = map_edits.snap((69.25005, 41.3050), [self.avenue, self.side])
        self.assertTrue(result.on_road)
        self.assertEqual(result.road["name"], "Навои")

    def test_node_wins_for_objects_that_live_on_junctions(self):
        # Светофор в полутора метрах от конца линии — это светофор НА
        # перекрёстке, а не рядом с ним.
        near_end = (69.25005, 41.30005)
        loose = map_edits.snap(near_end, [self.avenue])
        pinned = map_edits.snap(near_end, [self.avenue], prefer_node=True)
        self.assertFalse(loose.at_node)
        self.assertTrue(pinned.at_node)
        self.assertEqual(pinned.point, self.avenue["points"][0])

    def test_node_does_not_win_from_far_away(self):
        middle = (69.25005, 41.3050)
        result = map_edits.snap(middle, [self.avenue], prefer_node=True)
        self.assertFalse(result.at_node, "середина улицы — не перекрёсток")

    def test_anchor_never_carries_an_osm_id(self):
        # Id ведёт в OSM и не переживёт воскресной пересборки: у той же улицы
        # назавтра другой way.
        result = map_edits.snap((69.25005, 41.3050), [self.avenue])
        anchor = result.anchor
        self.assertEqual(set(anchor), {"cls", "name", "bearing", "atNode"})
        self.assertNotIn("id", json.dumps(anchor))

    def test_anchor_keeps_the_direction_of_the_road(self):
        result = map_edits.snap((69.25005, 41.3050), [self.avenue])
        self.assertAlmostEqual(result.anchor["bearing"], 0, delta=1)

    def test_fingerprint_ignores_far_away_changes(self):
        far = road(6, line((41.400, 69.300), (41.410, 69.300)))
        point = (69.25005, 41.3050)
        alone = map_edits.fingerprint(point, [self.avenue])
        with_far = map_edits.fingerprint(point, [self.avenue, far])
        self.assertEqual(alone, with_far,
                         "правка держится за место, а не за всю страну")

    def test_fingerprint_notices_the_road_moving(self):
        point = (69.25005, 41.3050)
        before = map_edits.fingerprint(point, [self.avenue])
        moved = road(3, line((41.300, 69.25012), (41.310, 69.25012)), "Навои")
        self.assertNotEqual(before, map_edits.fingerprint(point, [moved]))

    def test_fingerprint_does_not_depend_on_road_order(self):
        # Порядок дорог в тайле задан сортировкой, но полагаться на него
        # нельзя: отпечаток, зависящий от порядка, поднимал бы очередь на
        # проверку каждую неделю на ровном месте.
        point = (69.25012, 41.3050)
        self.assertEqual(map_edits.fingerprint(point, [self.avenue, self.side]),
                         map_edits.fingerprint(point, [self.side, self.avenue]))


class RoutePatchTests(unittest.TestCase):
    """Правки маршрута (91): своя проверка свойств, свой экспорт, мимо тайлов."""

    def setUp(self):
        self.conn = sqlite3.connect(":memory:")
        self.conn.row_factory = sqlite3.Row
        map_edits.ensure_tables(self.conn)

    def tearDown(self):
        self.conn.close()

    def test_props_are_checked(self):
        problem = map_edits.route_props_problem
        self.assertIsNotNone(problem("turn_ban", {"restriction": "no_left_turn"}))
        self.assertIsNotNone(problem("turn_ban", {"restriction": "only_left_turn", "from_bearing": 0,
                                                  "to_bearing": 90}))
        self.assertIsNone(problem("turn_ban", {"restriction": "no_u_turn", "from_bearing": 0, "to_bearing": 180}))
        self.assertIsNotNone(problem("turn_ban", {"restriction": "no_u_turn", "from_bearing": 0,
                                                  "to_bearing": 180, "path": [1, 2]}))
        self.assertIsNotNone(problem("turn_ban", {"restriction": "no_u_turn", "from_bearing": 0,
                                                  "to_bearing": 180, "path": [1, 2, 3], "path_at": [[41, 69]]}))
        self.assertIsNotNone(problem("oneway", {}))
        self.assertIsNotNone(problem("no_entry", {"bearing": True}))
        self.assertIsNone(problem("no_entry", {"bearing": 270}))
        self.assertIsNotNone(problem("unbarrier", {"evidence": "сон"}))
        self.assertIsNone(problem("unbarrier", {"evidence": "survey"}))
        self.assertIsNone(problem("lanes", {"lanes": 4}))

    def test_route_kinds_skip_tiles_and_sweep(self):
        point = [69.25, 41.30]
        map_edits.create(self.conn, "lanes", raw=point, snapped=point, props={"lanes": 4},
                         status=map_edits.ACCEPTED)
        map_edits.create(self.conn, "unbarrier", raw=point, snapped=point, props={},
                         status=map_edits.ACCEPTED)
        map_edits.create(self.conn, "oneway", raw=point, snapped=point, props={"bearing": 10},
                         status=map_edits.DRAFT)
        self.assertEqual([e["kind"] for e in map_edits.export_accepted(self.conn)], ["lanes"])
        exported = map_edits.export_route_patches(self.conn)["items"]
        self.assertEqual([e["kind"] for e in exported], ["unbarrier"])
        import osm_queue
        decisions = osm_queue.sweep(self.conn, roads=[])
        self.assertEqual([d["edit"]["kind"] for d in decisions], ["lanes"])

    def test_answer_move_and_undo(self):
        card = {"key": "j1", "at": [41.3, 69.25], "streets": ["А", "Б"]}
        move = {"key": "1,2,3", "kind": "left", "path": [1, 2, 3], "pts": [[41.3, 69.24], [41.3, 69.25], [41.31, 69.25]],
                "from_bearing": 90, "to_bearing": 0}
        edit_id = map_edits.answer_move(self.conn, card, move, "banned", "imagery", "", "модератор")
        edit = map_edits.by_id(self.conn, edit_id)
        self.assertEqual((edit["kind"], edit["status"]), ("turn_ban", map_edits.ACCEPTED))
        self.assertEqual(edit["props"]["path_at"][0], [41.3, 69.24])
        self.assertIn("налево нельзя", edit["note"])
        with self.assertRaises(ValueError):
            map_edits.answer_move(self.conn, card, move, "maybe")
        self.assertTrue(map_edits.undo_move(self.conn, "1,2,3"))
        self.assertEqual(map_edits.by_id(self.conn, edit_id)["status"], map_edits.WITHDRAWN)
        self.assertFalse(map_edits.undo_move(self.conn, "1,2,3"))


class StorageTests(unittest.TestCase):

    def setUp(self):
        self.conn = sqlite3.connect(":memory:")
        self.conn.row_factory = sqlite3.Row
        map_edits.ensure_tables(self.conn)

    def tearDown(self):
        self.conn.close()

    def make(self, kind="lanes", point=(69.25, 41.30), **kwargs):
        # note передаётся дальше в create — так тестам не нужен второй шаг.
        return map_edits.create(self.conn, kind, raw=list(point),
                                snapped=list(point), **kwargs)

    def test_unknown_kind_is_refused(self):
        # Список видов закрытый: неизвестный не попадёт ни в таблицу, ни в
        # запекание, и молча потеряться ему негде.
        with self.assertRaises(ValueError):
            self.make(kind="выдумка")

    def test_accept_really_accepts(self):
        # Дефект, найденный в браузере: карточка говорила «Принято», а create
        # молча клал черновик, и правка не попадала в экспорт. Модератор
        # нажимал, видел подтверждение и уходил — а на телефоны ничего не ехало.
        edit_id = map_edits.create(self.conn, "lanes", raw=[69.25, 41.3],
                                   snapped=[69.25, 41.3],
                                   status=map_edits.ACCEPTED)
        exported = [item["id"] for item in map_edits.export_accepted(self.conn)]
        self.assertIn(edit_id, exported)

    def test_create_cannot_publish(self):
        # Публикует владелец со своей машины. Панель этого не умеет — и не
        # должна уметь молча.
        with self.assertRaises(ValueError):
            map_edits.create(self.conn, "lanes", raw=[69.25, 41.3],
                             snapped=[69.25, 41.3], status=map_edits.PUBLISHED)

    def test_new_edit_is_a_draft(self):
        edit_id = self.make()
        row = self.conn.execute("SELECT status FROM map_edits WHERE id = ?",
                                (edit_id,)).fetchone()
        self.assertEqual(row["status"], map_edits.DRAFT)

    def test_second_save_of_a_stale_version_is_refused(self):
        # Модератор открыл панель с телефона и с ноутбука. Без версии второе
        # сохранение молча затёрло бы первое.
        edit_id = self.make()
        self.assertTrue(map_edits.update(self.conn, edit_id, 1, note="первый"))
        self.assertFalse(map_edits.update(self.conn, edit_id, 1, note="второй"),
                         "устаревшая версия обязана быть отвергнута")
        row = self.conn.execute("SELECT note FROM map_edits WHERE id = ?",
                                (edit_id,)).fetchone()
        self.assertEqual(row["note"], "первый")

    def test_forbidden_columns_cannot_be_written(self):
        edit_id = self.make()
        with self.assertRaises(ValueError):
            map_edits.update(self.conn, edit_id, 1, author="чужой")

    def test_confirm_clears_only_the_machine_mark(self):
        # «Посмотрел, всё верно» убирает ровно то, что мешает правке уйти из
        # очереди, — и не трогает ни геометрию, ни статус, ни то, что написал
        # человек.
        edit_id = self.make(note="почему: съезд не размечен")
        map_edits.update(self.conn, edit_id, 1,
                         note="почему: съезд не размечен · проверить: сдвиг 8.0 м",
                         status=map_edits.ACCEPTED)
        self.assertTrue(map_edits.confirm(self.conn, edit_id, 2))
        row = self.conn.execute("SELECT note, status FROM map_edits WHERE id = ?",
                                (edit_id,)).fetchone()
        self.assertNotIn("проверить", row["note"])
        self.assertIn("съезд не размечен", row["note"], "стёрто написанное человеком")
        self.assertEqual(row["status"], map_edits.ACCEPTED)

    def test_confirm_is_idempotent(self):
        edit_id = self.make(note="проверить: сдвиг 8.0 м")
        map_edits.confirm(self.conn, edit_id, 1)
        self.assertTrue(map_edits.confirm(self.conn, edit_id, 2))

    def test_confirm_of_a_missing_edit_is_not_an_error(self):
        self.assertFalse(map_edits.confirm(self.conn, 999, 1))

    def test_restore_brings_a_withdrawn_edit_back(self):
        edit_id = self.make()
        map_edits.update(self.conn, edit_id, 1, status=map_edits.ACCEPTED)
        map_edits.withdraw(self.conn, edit_id, 2)
        self.assertEqual(map_edits.in_bbox(self.conn, 41.2, 69.2, 41.4, 69.3), [])
        self.assertTrue(map_edits.restore(self.conn, edit_id, 3))
        self.assertEqual(len(map_edits.in_bbox(self.conn, 41.2, 69.2, 41.4, 69.3)), 1)

    def test_stale_version_cannot_confirm_or_restore(self):
        # Модератор открывает панель и с телефона, и с ноутбука.
        edit_id = self.make()
        map_edits.update(self.conn, edit_id, 1, note="первый")
        self.assertFalse(map_edits.confirm(self.conn, edit_id, 1))
        self.assertFalse(map_edits.restore(self.conn, edit_id, 1))

    def test_withdrawn_edit_is_kept_not_deleted(self):
        # Ручная работа — единственные данные в системе, которые нельзя
        # восстановить пересборкой.
        edit_id = self.make()
        map_edits.withdraw(self.conn, edit_id, 1)
        row = self.conn.execute("SELECT status FROM map_edits WHERE id = ?",
                                (edit_id,)).fetchone()
        self.assertIsNotNone(row)
        self.assertEqual(row["status"], map_edits.WITHDRAWN)

    def test_withdrawn_edit_leaves_the_map(self):
        edit_id = self.make()
        map_edits.withdraw(self.conn, edit_id, 1)
        self.assertEqual(map_edits.in_bbox(self.conn, 41.2, 69.2, 41.4, 69.3), [])

    def test_bbox_keeps_the_panel_alive(self):
        self.make(point=(69.25, 41.30))
        self.make(point=(69.90, 41.90))
        near = map_edits.in_bbox(self.conn, 41.29, 69.24, 41.31, 69.26)
        self.assertEqual(len(near), 1)

    def test_export_takes_accepted_and_published_only(self):
        # Снимок, а не приращение: сборка накладывает состояние целиком.
        draft = self.make()
        accepted = self.make()
        map_edits.update(self.conn, accepted, 1, status=map_edits.ACCEPTED)
        withdrawn = self.make()
        map_edits.withdraw(self.conn, withdrawn, 1)
        exported = [item["id"] for item in map_edits.export_accepted(self.conn)]
        self.assertEqual(exported, [accepted])
        self.assertNotIn(draft, exported, "черновик на телефоны не едет")


class TileSourceTests(unittest.TestCase):
    """Магнит липнет к ОПУБЛИКОВАННЫМ тайлам, а не к сырому OSM."""

    def payload(self, roads):
        return {"version": 2, "roads": roads}

    def v2_key(self, lat, lon):
        """Имя тайла v2 по координате. Сетка мелкая (0.05°), и синтетические
        имена вроде road2_262_498 указывают на другой конец земли — тайл просто
        не попадает в рамку, и тест «ничего не нашлось» проходит по неверной
        причине."""
        step = map_edits.TILE_DEGREES_V2
        return int((lat + 90) / step), int((lon + 180) / step)

    def test_tile_decodes_the_same_way_the_phone_does(self):
        # Первая точка абсолютная, дальше дельты в 1e-5°.
        decoded = map_edits.decode_tile(self.payload(
            [[3, 0, [4_130_000, 6_925_000, 100, 0], "Навои"]]))
        self.assertEqual(len(decoded), 1)
        self.assertEqual(decoded[0]["name"], "Навои")
        self.assertAlmostEqual(decoded[0]["points"][0][1], 41.30, places=6)
        self.assertAlmostEqual(decoded[0]["points"][1][1], 41.301, places=6)

    def test_five_element_record_is_skipped_not_fatal(self):
        # Тот же запрет, что на клиенте: панель не должна падать на записи,
        # которой не понимает.
        decoded = map_edits.decode_tile(self.payload([
            [3, 0, [4_130_000, 6_925_000, 100, 0], "Навои", 6],
            [3, 0, [4_130_000, 6_926_000, 100, 0]],
        ]))
        self.assertEqual(len(decoded), 1)

    def test_backbone_set_is_not_used_for_snapping(self):
        # В костяке раздельные проезжие сведены в одну ось: объект сел бы
        # между ними, то есть на разделительную.
        with tempfile.TemporaryDirectory() as work:
            row, column = self.v2_key(41.30, 69.25)
            for suffix in ("s", "f"):
                with open(os.path.join(work, f"road2_{row}_{column}_{suffix}.json"),
                          "w", encoding="utf-8") as handle:
                    json.dump(self.payload(
                        [[3, 0, [4_130_000, 6_925_000, 100, 0], suffix]]), handle)
            loaded = map_edits.load_roads(work, 41.29, 69.24, 41.31, 69.26)
            self.assertEqual([r["name"] for r in loaded], ["s"])

    def test_v1_tiles_are_used_when_v2_is_not_published_yet(self):
        # Формат v2 собирается параллельно с v1 и уберётся, только когда в
        # проде не останется старых сборок. На сервере сейчас лежит ровно v1, и
        # панель, умеющая липнуть только к v2, там просто не магнитила бы.
        with tempfile.TemporaryDirectory() as work:
            with open(os.path.join(work, "tile_262_498.json"), "w",
                      encoding="utf-8") as handle:
                json.dump({"version": 1, "roads":
                           [[3, 0, [4_130_000, 6_925_000, 100, 0], "Навои"]]}, handle)
            loaded = map_edits.load_roads(work, 41.29, 69.24, 41.31, 69.26)
            self.assertEqual([r["name"] for r in loaded], ["Навои"])

    def test_v1_is_ignored_once_v2_exists(self):
        # Когда оба формата на месте, v1 — дубль тех же дорог одним файлом.
        # Читать оба значило бы удвоить каждую дорогу и получить «две дороги
        # рядом» там, где она одна: магнит перестал бы выбирать вовсе.
        with tempfile.TemporaryDirectory() as work:
            row, column = self.v2_key(41.30, 69.25)
            for name, label in (("tile_262_498.json", "старая"),
                                (f"road2_{row}_{column}_s.json", "новая")):
                with open(os.path.join(work, name), "w", encoding="utf-8") as handle:
                    json.dump({"version": 2, "roads":
                               [[3, 0, [4_130_000, 6_925_000, 100, 0], label]]}, handle)
            loaded = map_edits.load_roads(work, 41.29, 69.24, 41.31, 69.26)
            self.assertEqual([r["name"] for r in loaded], ["новая"])

    def test_only_tiles_touching_the_frame_are_opened(self):
        # Прежняя версия читала весь каталог и разбирала каждый файл, чтобы
        # понять, нужен ли он. На боевом это 210 файлов и десятки миллионов
        # объектов: панель упиралась в MemoryMax и переставала отвечать.
        with tempfile.TemporaryDirectory() as work:
            for name, label in (("tile_262_498.json", "Ташкент"),
                                ("tile_100_100.json", "другой конец земли")):
                with open(os.path.join(work, name), "w", encoding="utf-8") as handle:
                    json.dump({"version": 1, "roads":
                               [[3, 0, [4_130_000, 6_925_000, 100, 0], label]]}, handle)
            loaded = map_edits.load_roads(work, 41.29, 69.24, 41.31, 69.26)
            self.assertEqual([r["name"] for r in loaded], ["Ташкент"])

    def test_cache_does_not_grow_without_bound(self):
        # Ради этого потолка всё и затевалось: разобранный тайл Ташкента —
        # десятки мегабайт, а панель живёт под MemoryMax=256M.
        with tempfile.TemporaryDirectory() as work:
            for row in range(260, 268):
                with open(os.path.join(work, f"tile_{row}_498.json"),
                          "w", encoding="utf-8") as handle:
                    json.dump({"version": 1, "roads":
                               [[3, 0, [4_130_000, 6_925_000, 100, 0]]]}, handle)
                lat = row * 0.5 - 90
                map_edits.load_roads(work, lat, 69.0, lat + 0.4, 69.4)
            self.assertLessEqual(len(map_edits._TILE_CACHE),
                                 map_edits.TILE_CACHE_SIZE)

    def test_world_frame_cannot_read_the_whole_country(self):
        # Рамка во всю землю — ошибка вызова, а не повод грузить всё.
        with tempfile.TemporaryDirectory() as work:
            for row in range(250, 275):
                with open(os.path.join(work, f"tile_{row}_498.json"),
                          "w", encoding="utf-8") as handle:
                    json.dump({"version": 1, "roads":
                               [[3, 0, [4_130_000, 6_925_000, 100, 0]]]}, handle)
            report = {}
            one = os.path.getsize(os.path.join(work, "tile_250_498.json"))
            budget = one * 3 + 1
            map_edits.load_roads(work, -90, -180, 90, 180,
                                 limits={"bytes": budget, "class": 7,
                                         "objects": None},
                                 report=report)
            # Мера — БАЙТЫ на разбор, а не число файлов: двадцать пять тайлов
            # костяка дешевле одного тайла улиц центра, и запрещать их числом
            # значило бы запрещать не то, что стоит денег.
            self.assertLessEqual(report["bytes"], budget)
            self.assertGreater(report["skipped"], 0)

    def test_roads_near_asks_for_a_frame_not_for_the_world(self):
        with tempfile.TemporaryDirectory() as work:
            for name, label in (("tile_262_498.json", "рядом"),
                                ("tile_100_100.json", "далеко")):
                with open(os.path.join(work, name), "w", encoding="utf-8") as handle:
                    json.dump({"version": 1, "roads":
                               [[3, 0, [4_130_000, 6_925_000, 100, 0], label]]}, handle)
            near = map_edits.roads_near(work, (69.25, 41.30))
            self.assertEqual([r["name"] for r in near], ["рядом"])

    def test_missing_tiles_directory_is_not_an_error(self):
        self.assertEqual(map_edits.load_roads("/нет/такого", 0, 0, 1, 1), [])


class WidthContractTests(unittest.TestCase):
    """Панель обязана рисовать ТО ЖЕ, что увидит водитель.

    Таблица ширин существует в трёх местах: build_roads.py (сборка тайлов),
    RoadShape.swift (телефон) и map_edits.py (панель). Первые две порознь
    потому, что сервер и клиент — разные программы; третья потому, что панель
    не может импортировать build_roads: тот живёт на машине владельца, и на VPS
    его может не быть вовсе.

    Разойтись им нельзя. Здесь сверяются две из трёх — те, что на одном языке;
    третью сторожит RoadLaneTests на клиенте.
    """

    def setUp(self):
        try:
            import build_roads
        except ImportError:  # pragma: no cover — на VPS сборки нет
            self.skipTest("build_roads недоступен: панель работает и без него")
        self.build = build_roads

    def test_lane_width_tables_match(self):
        self.assertEqual(map_edits.LANE_METERS, self.build.LANE_METERS)

    def test_default_lane_tables_match(self):
        self.assertEqual(map_edits.DEFAULT_LANES, self.build.DEFAULT_LANES)

    def test_class_ceilings_match(self):
        self.assertEqual(map_edits.MAX_LANES_BY_CLASS, self.build.MAX_LANES_BY_CLASS)

    def test_measured_bit_is_the_same_bit(self):
        self.assertEqual(map_edits.FLAG_LANES_TAGGED, self.build.FLAG_LANES_TAGGED)

    def test_width_comes_out_the_same_for_every_class(self):
        for cls in sorted(self.build.LANE_METERS):
            for lanes in (0, 1, 4, 15):
                flags = self.build.with_lanes(0, lanes)
                panel = map_edits.road_width_meters(flags, cls)
                built = self.build.road_width_meters(
                    cls, min(self.build.lanes_of(flags),
                             self.build.MAX_LANES_BY_CLASS.get(cls, 8))
                    if lanes else 0)
                self.assertAlmostEqual(panel, built, places=6,
                                       msg=f"класс {cls}, полос {lanes}")

    def test_oneway_halves_the_default_in_both(self):
        two_way = map_edits.road_width_meters(0, 3)
        one_way = map_edits.road_width_meters(map_edits.FLAG_ONEWAY, 3)
        self.assertAlmostEqual(two_way, one_way * 2)


class PointRecordTests(unittest.TestCase):
    """Точка в тайле — запись из ДВУХ чисел.

    Разбор требовал не меньше четырёх и отбрасывал всю обстановку целиком.
    Заметить это было неоткуда: на боевом лежит формат v1, где точек нет
    вовсе, и пустой ответ читался как «сервер их ещё не публиковал». На первом
    же тайле с точками панель осталась бы без светофоров и переходов — и
    объяснить это никто бы не смог.
    """

    def payload(self, rows):
        return {"version": 2, "roads": rows}

    def test_single_point_decodes(self):
        decoded = map_edits.decode_tile(self.payload([[1, 518, [4131765, 6927664]]]))
        self.assertEqual(len(decoded), 1)
        self.assertEqual(decoded[0]["cls"], 1)
        self.assertAlmostEqual(decoded[0]["points"][0][1], 41.31765, places=5)

    def test_line_still_decodes(self):
        decoded = map_edits.decode_tile(
            self.payload([[3, 0, [4130000, 6925000, 100, 0]]]))
        self.assertEqual(len(decoded[0]["points"]), 2)

    def test_odd_number_of_coordinates_is_refused(self):
        # Нечётная длина означает потерянное число: половина координат
        # сдвинулась бы, и объекты разъехались бы по карте молча.
        self.assertEqual(map_edits.decode_tile(
            self.payload([[1, 0, [4131765, 6927664, 100]]])), [])

    def test_empty_coordinates_are_refused(self):
        self.assertEqual(map_edits.decode_tile(self.payload([[1, 0, []]])), [])

    def test_point_carries_azimuth_and_width(self):
        # Азимут и ширина проезжей части лежат в битах записи с самой первой
        # сборки точек, и панель их не читала: зебра рисовалась кружком
        # «здесь переход» вместо того, что нарисовано на асфальте.
        work = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, work, True)
        row = int((41.31 + 90) / map_edits.TILE_DEGREES_V2)
        column = int((69.28 + 180) / map_edits.TILE_DEGREES_V2)
        # Азимут 90° это 30 шагов по три градуса; ширина 14 м в старших битах.
        flags = 30 | (14 << map_edits.PFLAG_WIDTH_SHIFT)
        with open(os.path.join(work, f"road2_{row}_{column}_p.json"),
                  "w", encoding="utf-8") as handle:
            json.dump({"version": 2,
                       "roads": [[5, flags, [4131000, 6928000]]]}, handle)
        found = map_edits.load_points(work, 41.30, 69.27, 41.32, 69.29)[0]
        self.assertEqual(found["azimuth"], 90)
        self.assertEqual(found["width"], 14)

    def test_points_are_read_from_their_own_set(self):
        work = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, work, True)
        row = int((41.31 + 90) / map_edits.TILE_DEGREES_V2)
        column = int((69.28 + 180) / map_edits.TILE_DEGREES_V2)
        with open(os.path.join(work, f"road2_{row}_{column}_p.json"),
                  "w", encoding="utf-8") as handle:
            json.dump(self.payload([[1, 518, [4131000, 6928000]]]), handle)
        found = map_edits.load_points(work, 41.30, 69.27, 41.32, 69.29)
        self.assertEqual(len(found), 1)
        self.assertEqual(found[0]["kind"], 1)


class DrawOfTests(unittest.TestCase):
    """Чем правка рисуется на карте.

    Было так: правка любого вида ложилась точкой по `geom[1]` как широте. Для
    линии `geom[1]` — это ВТОРАЯ ВЕРШИНА, и метка уезжала в случайное место, а
    нарисованная дорога не показывалась дорогой вовсе. Со стороны это выглядело
    как «панель ставит что-то сама, а моей работы не видно».
    """

    def test_line_edit_is_a_line(self):
        drawn = map_edits.draw_of({
            "kind": "geometry", "geom": [[69.25, 41.30], [69.26, 41.31]],
            "props": {"cls": 3}})
        self.assertEqual(drawn["shape"], "line")
        self.assertEqual(drawn["point"], [69.25, 41.30],
                         "точка линии — её первая вершина, а не вторая")

    def test_removed_road_is_a_line_too(self):
        # Убранную дорогу надо видеть целиком: решение «убрать» проверяют по
        # тому, ту ли линию убрали.
        self.assertEqual(map_edits.draw_of({
            "kind": "remove", "geom": [[69.25, 41.30], [69.26, 41.31]],
            "props": {}})["shape"], "line")

    def test_area_is_a_ring(self):
        self.assertEqual(map_edits.draw_of({
            "kind": "area", "geom": [[69.25, 41.30], [69.26, 41.31],
                                     [69.26, 41.30]],
            "props": {"area": 2}})["shape"], "ring")

    def test_point_edit_keeps_its_coordinate(self):
        drawn = map_edits.draw_of({"kind": "point", "geom": [69.25, 41.30],
                                   "props": {"point": 1}})
        self.assertEqual((drawn["shape"], drawn["point"]),
                         ("point", [69.25, 41.30]))

    def test_drawn_road_carries_the_width_the_phone_will_draw(self):
        # Своя дорога обязана лечь той же шириной, что соседняя из OSM того же
        # класса: иначе на схеме видно не дорогу, а то, что её рисовали не там.
        drawn = map_edits.draw_of({
            "kind": "geometry", "geom": [[69.25, 41.30], [69.26, 41.31]],
            "props": {"cls": 3, "lanes": 4}})
        self.assertEqual(drawn["lanes"], 4)
        self.assertAlmostEqual(drawn["width"], 4 * map_edits.LANE_METERS[3], 1)

    def test_lanes_are_capped_by_class(self):
        drawn = map_edits.draw_of({
            "kind": "geometry", "geom": [[69.25, 41.30], [69.26, 41.31]],
            "props": {"cls": 7, "lanes": 15}})
        self.assertEqual(drawn["lanes"], map_edits.MAX_LANES_BY_CLASS[7])

    def test_default_lanes_when_none_given(self):
        drawn = map_edits.draw_of({
            "kind": "geometry", "geom": [[69.25, 41.30], [69.26, 41.31]],
            "props": {"cls": 3}})
        self.assertEqual(drawn["lanes"], map_edits.DEFAULT_LANES[3][1])

    def test_oneway_halves_the_default(self):
        drawn = map_edits.draw_of({
            "kind": "geometry", "geom": [[69.25, 41.30], [69.26, 41.31]],
            "props": {"cls": 3, "oneway": True}})
        self.assertEqual(drawn["lanes"], map_edits.DEFAULT_LANES[3][0])

    def test_nonsense_class_does_not_crash(self):
        drawn = map_edits.draw_of({
            "kind": "geometry", "geom": [[69.25, 41.30], [69.26, 41.31]],
            "props": {"cls": "проспект"}})
        self.assertEqual(drawn["cls"], 6)

    def test_empty_geometry_gives_no_point(self):
        self.assertIsNone(map_edits.draw_of({"kind": "point", "geom": [],
                                             "props": {}})["point"])

    def test_every_kind_gets_a_shape(self):
        # Новый вид правки не должен молча стать точкой в неизвестном месте.
        for kind in sorted(map_edits.KINDS):
            geom = ([[69.25, 41.30], [69.26, 41.31], [69.26, 41.30]]
                    if kind in map_edits.LINE_KINDS | map_edits.RING_KINDS
                    else [69.25, 41.30])
            drawn = map_edits.draw_of({"kind": kind, "geom": geom, "props": {}})
            self.assertIn(drawn["shape"], ("point", "line", "ring"), kind)
            self.assertIsNotNone(drawn["point"], kind)


class ClientTablesTests(unittest.TestCase):
    """Таблицы ширины в панели и на сервере — одни и те же числа.

    Пока линию ведут, правки ещё нет, и спросить ширину у сервера не у чего:
    рисовать полотно приходится на клиенте. Значит, таблица продублирована — а
    дублирование, за которым никто не следит, расходится молча и ровно там, где
    это дороже всего: на глазах у человека, который по картинке принимает
    решение. Тот же приём уже стоит между build_roads.py и RoadShape.swift.
    """

    def table(self, name):
        source = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                              "static", "editor.js")
        with open(source, encoding="utf-8") as handle:
            text = handle.read()
        match = re.search(r"const " + name + r" = \{([^}]*)\}", text)
        self.assertIsNotNone(match, f"в editor.js нет таблицы {name}")
        out = {}
        for pair in match.group(1).split(","):
            if ":" not in pair:
                continue
            key, value = pair.split(":")
            out[int(key.strip())] = float(value.strip())
        return out

    def test_lane_meters_match(self):
        self.assertEqual(self.table("LANE_METERS"),
                         {k: float(v) for k, v in map_edits.LANE_METERS.items()})

    def test_default_lanes_match_the_two_way_case(self):
        # На клиенте одно число на класс — для двусторонней дороги: рисуют её
        # чаще, а односторонняя приходит с явным числом полос.
        server = {cls: float(both)
                  for cls, (single, both) in map_edits.DEFAULT_LANES.items()}
        self.assertEqual(self.table("DEFAULT_LANES"), server)

    def test_every_kind_has_a_word_in_the_panel(self):
        # Неназванный вид показывался кодом — «point», «area», — а код на
        # экране читается как недоделка, а не как объект.
        for name in ("editor.js", "editor_gl.js"):
            source = os.path.join(os.path.dirname(os.path.abspath(__file__)), "static", name)
            with open(source, encoding="utf-8") as handle:
                text = handle.read()
            match = re.search(r"const NAMES = \{(.*?)\};", text, re.S)
            self.assertIsNotNone(match, name)
            named = set(re.findall(r"(\w+):", match.group(1)))
            self.assertEqual(named, set(map_edits.KIND_NAMES),
                             f"{name}: виды правок в панели и на сервере разошлись")

    def test_every_class_is_covered(self):
        for cls in map_edits.OSM_HIGHWAY:
            self.assertIn(cls, self.table("LANE_METERS"))
            self.assertIn(cls, self.table("DEFAULT_LANES"))


class TodoWithLinesTests(unittest.TestCase):
    """Очередь работы не должна падать от правки-линии.

    `todo` считала каждую правку точкой и брала `geom[0]` как долготу. У
    нарисованной дороги `geom[0]` — вершина, то есть список, и весь запрос
    отдавал 500. Со стороны это выглядело как пустой конструктор без списка
    «здесь работать»: браузер показывал «Failed to fetch», по которому причину
    не найти.
    """

    def road(self, lat, lon):
        return {"cls": 3, "flags": 0, "name": "",
                "points": [(lon, lat), (lon + 0.002, lat + 0.002)]}

    def test_line_edit_does_not_break_the_queue(self):
        work = map_edits.todo([self.road(41.30, 69.25)], [
            {"kind": "geometry", "geom": [[69.30, 41.35], [69.31, 41.36]],
             "props": {}}])
        self.assertEqual(len(work), 1, "дорога без полос пропала из очереди")

    def test_line_edit_still_marks_its_place_as_done(self):
        # Правка считается сделанной работой там, где стоит её ПЕРВАЯ вершина.
        road = self.road(41.30, 69.25)
        spot = road["points"][len(road["points"]) // 2]
        work = map_edits.todo([road], [
            {"kind": "geometry", "geom": [[spot[0], spot[1]],
                                          [spot[0] + 0.001, spot[1]]],
             "props": {}}])
        self.assertEqual(work, [], "работа рядом с правкой осталась в очереди")

    def test_area_and_point_edits_mix_without_error(self):
        work = map_edits.todo([self.road(41.30, 69.25)], [
            {"kind": "area", "geom": [[69.40, 41.40], [69.41, 41.41],
                                      [69.41, 41.40]], "props": {}},
            {"kind": "point", "geom": [69.40, 41.40], "props": {}},
            {"kind": "lock", "geom": [69.40, 41.40], "props": {}}])
        self.assertEqual(len(work), 1)


class HistoryTests(unittest.TestCase):
    """История геометрии.

    «Кто и когда сдвинул эту улицу» через полгода спросят обязательно, а
    восстановить это неоткуда: ручная работа — единственное в системе, что
    нельзя пересобрать из OSM.
    """

    def setUp(self):
        self.conn = sqlite3.connect(":memory:")
        self.conn.row_factory = sqlite3.Row
        map_edits.ensure_tables(self.conn)
        self.id = map_edits.create(self.conn, "geometry",
                                   raw=[69.25, 41.30],
                                   snapped=[[69.25, 41.30], [69.26, 41.31]],
                                   props={"cls": 4})

    def tearDown(self):
        self.conn.close()

    def test_previous_geometry_is_kept(self):
        map_edits.update(self.conn, self.id, 1,
                         geom=[[69.25, 41.30], [69.27, 41.32]])
        past = map_edits.history(self.conn, self.id)
        self.assertEqual(len(past), 1)
        self.assertEqual(past[0]["geom"], [[69.25, 41.30], [69.26, 41.31]],
                         "в историю попало новое, а не прежнее")

    def test_history_grows_with_each_change(self):
        for i in range(3):
            map_edits.update(self.conn, self.id, i + 1,
                             geom=[[69.25, 41.30], [69.26 + i / 100, 41.31]])
        self.assertEqual(len(map_edits.history(self.conn, self.id)), 3)

    def test_newest_first(self):
        map_edits.update(self.conn, self.id, 1, props={"cls": 3})
        map_edits.update(self.conn, self.id, 2, props={"cls": 6})
        past = map_edits.history(self.conn, self.id)
        self.assertGreater(past[0]["version"], past[1]["version"])

    def test_note_alone_does_not_pollute_history(self):
        # Заметка и статус меняются часто, и версия «поменяли статус» засоряла
        # бы историю тем, о чём никто не спросит.
        map_edits.update(self.conn, self.id, 1, note="посмотрел")
        map_edits.update(self.conn, self.id, 2, status=map_edits.ACCEPTED)
        self.assertEqual(map_edits.history(self.conn, self.id), [])

    def test_history_of_a_missing_edit_is_empty(self):
        self.assertEqual(map_edits.history(self.conn, 999), [])


class GiveToOsmTests(unittest.TestCase):
    """Выгрузка нарисованной дороги в OSM.

    Дорога, отданная в OSM, поддерживается всем миром; наша — только нами.
    Это не украшение, а способ перестать платить за поддержку в одиночку:
    отданная дорога вернётся к нам сама обычной воскресной пересборкой, и своя
    копия снимется по правилу «OSM догнал».
    """

    def road(self, **props):
        return {"kind": "geometry",
                "geom": [[69.250, 41.300], [69.251, 41.301]], "props": props}

    def test_xml_is_what_josm_opens(self):
        xml = map_edits.as_osm(self.road(cls=4))
        self.assertIn('<osm version="0.6"', xml)
        self.assertIn('<way id="-1000">', xml)
        self.assertEqual(xml.count("<node "), 2)
        self.assertEqual(xml.count("<nd "), 2)

    def test_negative_ids_mark_what_osm_does_not_know_yet(self):
        # Соглашение OSM: отрицательные id — это ещё не созданные объекты.
        xml = map_edits.as_osm(self.road(cls=4))
        self.assertIn('id="-1"', xml)
        self.assertIn('id="-2"', xml)

    def test_class_becomes_a_highway_tag(self):
        self.assertIn('k="highway" v="secondary"',
                      map_edits.as_osm(self.road(cls=4)))
        self.assertIn('k="highway" v="primary"',
                      map_edits.as_osm(self.road(cls=3)))

    def test_unknown_class_does_not_lose_the_road(self):
        self.assertIn('k="highway" v="residential"',
                      map_edits.as_osm(self.road(cls=99)))

    def test_flags_travel_with_the_road(self):
        xml = map_edits.as_osm(self.road(cls=4, oneway=True, bridge=True, lanes=2))
        self.assertIn('k="oneway" v="yes"', xml)
        self.assertIn('k="bridge" v="yes"', xml)
        self.assertIn('k="lanes" v="2"', xml)

    def test_name_is_escaped(self):
        # Имя приходит от человека, и кавычка в нём не должна ломать XML.
        xml = map_edits.as_osm(self.road(cls=4, name='улица "Мира" & Ко'))
        self.assertIn("&quot;", xml)
        self.assertIn("&amp;", xml)
        self.assertNotIn('v="улица "', xml)

    def test_a_point_is_not_a_road(self):
        self.assertEqual(map_edits.as_osm({"kind": "point", "geom": [69.25, 41.3]}), "")


class TodoTests(unittest.TestCase):
    """Очередь работы: что панель предлагает делать дальше.

    Она обязана быть КОРОТКОЙ и по делу. Очередь в семьдесят тысяч строк не
    помогает — она подавляет, и её перестают открывать. Поэтому: только по
    видимой рамке, только классы, которые вообще стоит размечать руками, и
    только то, о чём никто ещё ничего не сказал.
    """

    def road(self, cls, points, flags=0, name=""):
        return {"cls": cls, "flags": flags, "points": points, "name": name}

    def straight(self, lon, length=0.01):
        return [(lon, 41.300), (lon, 41.300 + length)]

    def test_measured_road_is_not_offered(self):
        # Дорога с тегом lanes уже размечена — предлагать её значит тратить
        # время модератора на сделанное.
        roads = [self.road(3, self.straight(69.25)),
                 self.road(3, self.straight(69.26),
                           flags=map_edits.FLAG_LANES_TAGGED)]
        self.assertEqual(len(map_edits.todo(roads, [])), 1)

    def test_yards_are_not_offered(self):
        # Дворовых проездов половина всей сети, и они и так нарисованы верно.
        # Попади они в очередь — она стала бы бесконечной, то есть бесполезной.
        roads = [self.road(7, self.straight(69.25)),
                 self.road(6, self.straight(69.26))]
        self.assertEqual(map_edits.todo(roads, []), [])

    def test_road_with_an_edit_nearby_is_done(self):
        roads = [self.road(3, self.straight(69.25))]
        middle = map_edits.todo(roads, [])[0]["point"]
        edits = [{"geom": middle}]
        self.assertEqual(map_edits.todo(roads, edits), [],
                         "правка стоит — работа сделана")

    def test_longest_roads_come_first(self):
        # Улица в километр важнее проулка в тридцать метров: разметив её,
        # закрываешь больше карты за то же время.
        roads = [self.road(3, self.straight(69.25, 0.001)),
                 self.road(3, self.straight(69.26, 0.01))]
        first = map_edits.todo(roads, [])[0]
        self.assertGreater(first["meters"], 500)

    def test_queue_has_a_ceiling(self):
        roads = [self.road(3, self.straight(69.25 + i * 0.001)) for i in range(80)]
        self.assertLessEqual(len(map_edits.todo(roads, [])), 40)

    def test_row_says_where_the_road_goes(self):
        # Опубликованные сейчас тайлы имён улиц не содержат вовсе — все записи
        # в них длиной три. «Без имени · класс 3» не говорит ничего о том, что
        # перед тобой; направление говорит.
        north = map_edits.todo([self.road(3, self.straight(69.25))], [])[0]
        self.assertEqual(north["heading"], "с юга на север")
        east = map_edits.todo(
            [self.road(3, [(69.25, 41.30), (69.26, 41.30)])], [])[0]
        self.assertEqual(east["heading"], "с запада на восток")


if __name__ == "__main__":
    unittest.main()


class SurfaceSetTests(unittest.TestCase):
    """Набор «d» — единственный, где вид берётся из записи, а не из имени."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir)

    def write(self, rows):
        path = os.path.join(self.dir, "road2_2626_4985_d.json")
        with open(path, "w", encoding="utf-8") as handle:
            json.dump({"version": 2, "roads": rows}, handle)

    def test_road_and_junction_come_apart(self):
        square = [4130000, 6925000, 200, 0, 0, 200, -200, 0]
        self.write([[map_edits.AREA_ROAD, 1 | (3 << 1), square],
                    [map_edits.AREA_JUNCTION, 1, square]])
        areas = map_edits.load_areas(self.dir, 41.29, 69.24, 41.31, 69.26)
        kinds = sorted(a["kind"] for a in areas)
        self.assertEqual(kinds, [map_edits.AREA_ROAD, map_edits.AREA_JUNCTION])

    def test_class_travels_in_flags(self):
        square = [4130000, 6925000, 200, 0, 0, 200, -200, 0]
        self.write([[map_edits.AREA_ROAD, 1 | (3 << 1), square]])
        areas = map_edits.load_areas(self.dir, 41.29, 69.24, 41.31, 69.26)
        self.assertEqual(areas[0]["road"], 3)
        self.assertTrue(areas[0]["closed"])


class CandidateReadTests(unittest.TestCase):
    """Панель читает кандидатов из файлов рядом с тайлами."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)

    def write(self, key, rings):
        with open(os.path.join(self.dir, f"cand_{key}.json"), "w",
                  encoding="utf-8") as handle:
            json.dump({"version": 1, "houses": rings}, handle)

    def square(self):
        return [4130000, 6925000, 200, 0, 0, 200, -200, 0]

    def test_candidates_are_read(self):
        self.write("2626_4985", [self.square()])
        found = map_edits.load_candidates(self.dir, 41.29, 69.24, 41.31, 69.26)
        self.assertEqual(len(found), 1)
        self.assertGreaterEqual(len(found[0]["points"]), 4)

    def test_cells_outside_the_frame_are_not_opened(self):
        self.write("2600_4900", [self.square()])
        self.assertEqual(
            map_edits.load_candidates(self.dir, 41.29, 69.24, 41.31, 69.26), [])

    def test_limit_holds(self):
        self.write("2626_4985", [self.square()] * 50)
        found = map_edits.load_candidates(self.dir, 41.29, 69.24, 41.31, 69.26,
                                          limit=10)
        self.assertEqual(len(found), 10, "потолок не сработал")

    def test_tiles_are_not_read_as_candidates(self):
        # Кандидат не тайл: индекс подписан и описывает то, что едет на
        # телефоны, а кандидата ещё никто не смотрел.
        with open(os.path.join(self.dir, "road2_2626_4985_h.json"), "w",
                  encoding="utf-8") as handle:
            json.dump({"version": 2, "roads": [[6, 1, self.square()]]}, handle)
        self.assertEqual(
            map_edits.load_candidates(self.dir, 41.29, 69.24, 41.31, 69.26), [])


class OwnSearchTests(unittest.TestCase):
    """Поиск по своему адресному индексу: без ключа и без чужого сервиса."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)
        path = os.path.join(self.dir, "road2_262_498_a.json")
        with open(path, "w", encoding="utf-8") as handle:
            json.dump({"version": 1, "streets": [
                {"n": "Alisher Mustaqillik shoh ko'chasi", "h": ["5", "7"],
                 "p": [4131000, 6928000, 100, 100]},
                {"n": "Alisher Navoiy ko'chasi", "h": ["1"],
                 "p": [4132000, 6929000]},
            ]}, handle)

    def test_cyrillic_finds_latin(self):
        # 72 % улиц центра записаны латиницей, 28 % кириллицей, и человек
        # ищет как ему привычно. «Мустакиллик» и «Mustaqillik» — одна улица.
        found = map_edits.search_addresses(self.dir, "Мустакиллик")
        self.assertTrue(found)
        self.assertEqual(found[0]["street"], "Alisher Mustaqillik shoh ko'chasi")

    def test_latin_spellings_agree(self):
        for spelling in ("Mustaqillik", "Mustakillik", "mustaqillik"):
            self.assertTrue(map_edits.search_addresses(self.dir, spelling),
                            spelling)

    def test_house_number_narrows(self):
        found = map_edits.search_addresses(self.dir, "Mustaqillik 7")
        self.assertEqual(len(found), 1)
        self.assertEqual(found[0]["house"], "7")

    def test_nearest_comes_first(self):
        near = map_edits.search_addresses(self.dir, "alisher", near=(41.32, 69.29))
        self.assertEqual(near[0]["street"], "Alisher Navoiy ko'chasi")

    def test_uzbek_o_with_apostrophe_is_russian_u(self):
        # «Oʻzbekiston» — «Узбекистан»: «oʻ» по-русски «у», а не «а».
        self.assertEqual(map_edits.fold("O\u02bbzbekiston"), map_edits.fold("Узбекистан"))
        self.assertEqual(map_edits.fold("Ko'kcha"), map_edits.fold("Кукча"))
        self.assertEqual(map_edits.fold("G\u2018afur"), map_edits.fold("Гафур"))

    def test_the_same_address_is_not_listed_twice(self):
        # В OSM адрес висит и точкой, и на контуре дома — в списке из восьми
        # строк два одинаковых адреса это две строки впустую.
        path = os.path.join(self.dir, "road2_262_499_a.json")
        with open(path, "w", encoding="utf-8") as handle:
            json.dump({"version": 1, "streets": [
                {"n": "Alisher Mustaqillik shoh ko'chasi", "h": ["5"],
                 "p": [4131000, 6928000]},
            ]}, handle)
        found = map_edits.search_addresses(self.dir, "Mustaqillik 5")
        self.assertEqual(len(found), 1)

    def test_empty_query_finds_nothing(self):
        self.assertEqual(map_edits.search_addresses(self.dir, "  "), [])

    def test_missing_directory_is_not_an_error(self):
        self.assertEqual(map_edits.search_addresses("/нет", "что-нибудь"), [])


class FrameLimitTests(unittest.TestCase):
    """Потолок по охвату: на квартале всё, на городе — костяк.

    Один потолок на все случаи означал «покажи шестую часть города и молчи»,
    и молчал он именно там, где пустой экран неотличим от отсутствия данных.
    """

    def test_close_view_keeps_everything(self):
        limits = map_edits.frame_limits(41.310, 69.280, 41.315, 69.285)
        self.assertEqual(limits["class"], 7, "на квартале скрыли дворовые")

    def test_city_view_drops_the_small_roads(self):
        limits = map_edits.frame_limits(41.20, 69.10, 41.40, 69.40)
        self.assertLessEqual(limits["class"], 4)

    def test_city_view_reads_the_skeleton_not_the_streets(self):
        # Кадр города на наборе улиц — 134 файла и 3,7 МБ; он же костяком —
        # 0,6 МБ. Костяк для дальнего плана и посчитан.
        far = map_edits.frame_limits(41.0, 68.9, 41.6, 69.7, mpp=19.0)
        self.assertEqual(far["sets"], ("f",))
        self.assertTrue(far["skeleton"])
        near = map_edits.frame_limits(41.310, 69.280, 41.315, 69.285, mpp=0.9)
        self.assertEqual(near["sets"], ("s", "y"))
        self.assertFalse(near["skeleton"])

    def test_wider_view_never_gets_a_smaller_budget(self):
        # Бюджет считаем в БАЙТАХ: файл — плохая мера работы, тайл костяка
        # весит килобайт, а тайл улиц центра — сто тридцать три.
        budget = [map_edits.frame_limits(41.3, 69.2, 41.4, 69.3, mpp=m)["bytes"]
                  for m in (0.5, 2.0, 6.0, 12.0, 40.0)]
        self.assertEqual(budget, sorted(budget), "бюджет не растёт с масштабом")

    def test_object_ceiling_holds_at_every_span(self):
        for span in (0.005, 0.02, 0.08, 0.3, 2.0):
            limits = map_edits.frame_limits(41.3, 69.2, 41.3 + span, 69.2 + span)
            self.assertLessEqual(limits["objects"], 20_000)


class LimitReportTests(unittest.TestCase):
    """Потолок обязан о себе сообщать."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)

    def tile(self, key, roads):
        with open(os.path.join(self.dir, f"road2_{key}_s.json"), "w",
                  encoding="utf-8") as handle:
            json.dump({"version": 2, "roads": roads}, handle)

    def road(self, cls):
        return [cls, 0, [4131000, 6928000, 100, 100]]

    def test_thinned_roads_are_counted(self):
        self.tile("2626_4985", [self.road(3), self.road(7), self.road(7)])
        report = {}
        roads = map_edits.load_roads(self.dir, 41.30, 69.27, 41.32, 69.29,
                                     limits={"files": 9, "class": 4,
                                             "objects": None},
                                     report=report)
        self.assertEqual(len(roads), 1)
        self.assertEqual(report["thinned"], 2)
        self.assertEqual(report["worstClass"], 4)

    def test_skipped_files_are_counted(self):
        for column in range(4985, 4989):
            self.tile(f"2626_{column}", [self.road(3)])
        report = {}
        one = os.path.getsize(os.path.join(self.dir, "road2_2626_4985_s.json"))
        map_edits.load_roads(self.dir, 41.0, 69.0, 42.0, 70.0,
                             limits={"bytes": one * 2 + 1, "class": 7,
                                     "objects": None},
                             report=report)
        self.assertEqual(report["files"], 2)
        self.assertEqual(report["skipped"], 2)
        self.assertLessEqual(report["bytes"], one * 2 + 1)

    def test_the_budget_drops_the_edges_and_keeps_the_middle(self):
        # Прежний потолок брал ПЕРВЫЕ имена, а имена идут с юга на север:
        # у модератора северная половина города просто не приезжала, ровным
        # горизонтальным срезом. Если резать всё же придётся, теряем окраины.
        for row in range(2620, 2633):
            self.tile(f"{row}_4985", [self.road(3)])
        one = os.path.getsize(os.path.join(self.dir, "road2_2620_4985_s.json"))
        middle = {}
        map_edits.load_roads(self.dir, 41.0, 69.2, 41.6, 69.3,
                             limits={"bytes": one * 3 + 1, "class": 7,
                                     "objects": None},
                             report=middle)
        self.assertEqual(middle["files"], 3)
        self.assertGreater(middle["skipped"], 0)
        # Середина кадра — 41.3, то есть ряды 2626 и соседние.
        kept = map_edits.load_roads(self.dir, 41.29, 69.2, 41.31, 69.3,
                                    limits={"bytes": one * 3 + 1, "class": 7,
                                            "objects": None})
        self.assertTrue(kept, "центр кадра остался пустым")

    def test_cut_keeps_the_biggest_roads(self):
        # Обрезать список с конца значило бы выкинуть половину города целиком;
        # так исчезают самые мелкие проезды, и рисунок города остаётся.
        self.tile("2626_4985", [self.road(7), self.road(3), self.road(6)])
        report = {}
        roads = map_edits.load_roads(self.dir, 41.30, 69.27, 41.32, 69.29,
                                     limits={"files": 9, "class": 7,
                                             "objects": 2},
                                     report=report)
        self.assertTrue(report["cut"])
        self.assertEqual(sorted(r["cls"] for r in roads), [3, 6])

    def test_silence_when_nothing_was_hidden(self):
        self.tile("2626_4985", [self.road(3)])
        report = {}
        map_edits.load_roads(self.dir, 41.30, 69.27, 41.32, 69.29,
                             limits={"files": 9, "class": 7, "objects": None},
                             report=report)
        self.assertFalse(report["cut"])
        self.assertEqual(report["skipped"], 0)
        self.assertEqual(report["thinned"], 0)


class ViewportSpanTests(unittest.TestCase):
    """Потолок считается по ЭКРАНУ, а не по рамке запроса.

    Рамку мы просим с запасом в 60 % — чтобы движение туда-сюда не стоило
    запросов. Считать по ней подробность значит перебрасывать вид в более
    грубую полосу: на зуме 17 дворовые проезды пропадали ровно там, где по ним
    и работают.
    """

    def test_margin_does_not_coarsen_the_view(self):
        # Экран 0,01°, рамка с запасом — 0,022°.
        by_box = map_edits.frame_limits(41.300, 69.270, 41.322, 69.292)
        by_screen = map_edits.frame_limits(41.300, 69.270, 41.322, 69.292,
                                           span=0.01)
        self.assertEqual(by_screen["class"], 7, "на экране квартала скрыли дворы")
        self.assertLess(by_box["class"], by_screen["class"],
                        "проверка ничего не ловит: полосы совпали")

    def test_span_of_none_falls_back_to_the_box(self):
        # Рамку берём В СЕРЕДИНЕ полосы, а не на её краю: 41.32 − 41.30 в
        # двоичных дробях равно 0,019999999999996, а 69.29 − 69.27 — уже
        # 0,020000000000010, и одна и та же рамка попадает в разные полосы.
        # Тест, стоящий на границе, проверяет округление, а не правило.
        same = map_edits.frame_limits(41.300, 69.270, 41.305, 69.275)
        explicit = map_edits.frame_limits(41.300, 69.270, 41.305, 69.275,
                                          span=0.005)
        self.assertEqual(same, explicit)


class StreetPiecesTests(unittest.TestCase):
    """Полосы — свойство улицы, а не куска.

    Сборка режет дороги по перекрёсткам, чтобы получился граф. Размечать
    проспект пятнадцатью правками значит платить пятнадцать раз за один
    ответ: сто самых длинных улиц центра — 808 правок поштучно и 100 целиком.
    """

    def road(self, points, name="Навои", cls=3):
        return {"cls": cls, "name": name, "points": points, "flags": 0}

    def test_connected_pieces_come_together(self):
        a = self.road([(69.25, 41.30), (69.26, 41.30)])
        b = self.road([(69.26, 41.30), (69.27, 41.30)])
        c = self.road([(69.27, 41.30), (69.28, 41.30)])
        found = map_edits.street_pieces([a, b, c], a)
        self.assertEqual(len(found), 3)

    def test_same_name_apart_stays_apart(self):
        # «Мустакиллик» есть в каждом районе: совпало имя — мало.
        a = self.road([(69.25, 41.30), (69.26, 41.30)])
        far = self.road([(69.50, 41.40), (69.51, 41.40)])
        self.assertEqual(len(map_edits.street_pieces([a, far], a)), 1)

    def test_another_class_is_another_street(self):
        a = self.road([(69.25, 41.30), (69.26, 41.30)])
        side = self.road([(69.26, 41.30), (69.27, 41.30)], cls=6)
        self.assertEqual(len(map_edits.street_pieces([a, side], a)), 1)

    def test_nameless_road_is_alone(self):
        a = self.road([(69.25, 41.30), (69.26, 41.30)], name="")
        b = self.road([(69.26, 41.30), (69.27, 41.30)], name="")
        self.assertEqual(map_edits.street_pieces([a, b], a), [a])

    def test_limit_holds(self):
        chain = [self.road([(69.25 + i * 0.001, 41.30),
                            (69.251 + i * 0.001, 41.30)]) for i in range(30)]
        self.assertLessEqual(len(map_edits.street_pieces(chain, chain[0],
                                                         limit=5)), 5)

    def test_middle_is_by_length_not_by_vertex(self):
        # У куска из двух точек «средняя вершина» — это его конец, а концы
        # общие у соседей: правка села бы на перекрёсток вместо дороги.
        middle = map_edits.middle_of([(69.25, 41.30), (69.27, 41.30)])
        self.assertAlmostEqual(middle[0], 69.26, places=4)

    def test_middle_of_nothing_is_nothing(self):
        self.assertIsNone(map_edits.middle_of([]))


class NeverEmptyTests(unittest.TestCase):
    """Прореживание не имеет права оставить пустой экран.

    Замерено на живом кадре окраины: 876 дорог в тайлах, все класса 7, и
    потолок охвата скрыл их целиком. На экране чернота и совет «приблизьтесь»
    — то есть мы знали, что показать, и не показали.
    """

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)
        with open(os.path.join(self.dir, "road2_2626_4985_y.json"), "w",
                  encoding="utf-8") as handle:
            json.dump({"version": 2, "roads": [
                [7, 0, [4131000, 6928000, 100, 100]],
                [7, 0, [4131200, 6928200, 100, 100]],
            ]}, handle)

    def test_yards_are_shown_when_nothing_else_is_left(self):
        report = {}
        roads = map_edits.load_roads(self.dir, 41.30, 69.27, 41.32, 69.29,
                                     limits={"files": 9, "class": 4,
                                             "objects": 100},
                                     report=report)
        self.assertEqual(len(roads), 2, "экран остался пустым")
        self.assertEqual(report["thinned"], 0, "о скрытом сказано неправду")

    def test_thinning_still_works_when_something_remains(self):
        with open(os.path.join(self.dir, "road2_2626_4985_s.json"), "w",
                  encoding="utf-8") as handle:
            json.dump({"version": 2, "roads": [
                [3, 0, [4131000, 6928000, 100, 100]],
            ]}, handle)
        report = {}
        roads = map_edits.load_roads(self.dir, 41.30, 69.27, 41.32, 69.29,
                                     limits={"files": 9, "class": 4,
                                             "objects": 100},
                                     report=report)
        self.assertEqual(len(roads), 1)
        self.assertEqual(report["thinned"], 2)


class ScaleLimitTests(unittest.TestCase):
    """Подробность решает МАСШТАБ, а не размер окна.

    Полосы считались по охвату рамки в градусах, и на большом мониторе тот же
    зум давал вдвое больший охват: панель прятала дворовые проезды на
    семнадцатом зуме — там, где по ним и работают.
    """

    def test_same_zoom_gives_same_detail_on_any_screen(self):
        small = map_edits.frame_limits(41.300, 69.270, 41.310, 69.280, mpp=1.0)
        big = map_edits.frame_limits(41.280, 69.250, 41.330, 69.320, mpp=1.0)
        self.assertEqual(small, big)
        self.assertEqual(small["class"], 7, "на рабочем масштабе скрыли дворы")

    def test_zooming_out_thins_the_small_roads(self):
        self.assertEqual(
            map_edits.frame_limits(41.2, 69.1, 41.4, 69.4, mpp=10.0)["class"], 4)

    def test_span_still_works_when_scale_is_unknown(self):
        # Старые вкладки шлют только охват — они обязаны продолжать работать.
        by_span = map_edits.frame_limits(41.300, 69.270, 41.305, 69.275)
        self.assertEqual(by_span["class"], 7)

    def test_scale_beats_span_when_both_are_given(self):
        both = map_edits.frame_limits(41.2, 69.1, 41.4, 69.4, span=0.3, mpp=0.8)
        self.assertEqual(both["class"], 7, "масштаб проиграл охвату")


class PanelShadowTests(unittest.TestCase):
    """Своя переменная не имеет права звать функцию тем же именем.

    `const wide = ...` внутри drawRoads перекрыл функцию `wide()`, которую
    та же drawRoads зовёт двумя строками выше. Это не предупреждение, а
    смерть кадра: ReferenceError на первой строке, отрисовка не начинается,
    карта остаётся чёрной — и никакой разбор файла об этом не скажет,
    `node --check` такой файл принимает.

    Сторожим ровно смертельный случай — затенение В ТОМ ЖЕ теле, которое
    функцию зовёт. Безобидные тёзки в чужих телах не трогаем: запрет,
    требующий переименовывать работающий код, снимут первым.
    """

    def bodies(self):
        source = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                              "static", "editor.js")
        with open(source, encoding="utf-8") as handle:
            lines = handle.read().splitlines()
        names = set()
        for text in lines:
            head = re.match(r"^  (?:async )?function (\w+)\s*\(", text)
            if head:
                names.add(head.group(1))
        out, start, name = [], None, None
        for number, text in enumerate(lines, 1):
            head = re.match(r"^  (?:async )?function (\w+)\s*\(", text)
            if head:
                start, name = number, head.group(1)
            elif text == "  }" and start is not None:
                out.append((name, start, lines[start:number - 1]))
                start = None
        return names, out

    def test_no_local_shadows_a_function_its_own_body_calls(self):
        names, bodies = self.bodies()
        self.assertGreater(len(names), 50, "функции верхнего уровня не нашлись")
        deadly = []
        for owner, start, body in bodies:
            taken = set()
            for text in body:
                own = re.match(r"^\s{3,}(?:const|let|var)\s+(\w+)\s*[=;]", text)
                if own and own.group(1) in names:
                    taken.add(own.group(1))
            for shadow in sorted(taken):
                for offset, text in enumerate(body):
                    call = re.search(r"(?<![.\w])" + shadow + r"\s*\(", text)
                    if call and not re.match(r"^\s*(?:const|let|var)\s+" + shadow, text):
                        deadly.append(f"{owner} (строка {start}): "
                                      f"{shadow} затенён и вызван на "
                                      f"{start + offset}")
                        break
        self.assertEqual(deadly, [], "затенение убьёт кадр: " + "; ".join(deadly))


class TileListingCacheTests(unittest.TestCase):
    """Перечисление имён — тоже работа, и на боевом она была самой дорогой.

    Каждый запрос делал sorted(os.listdir()) по каталогу с 82 496 файлами:
    230 мс ещё до того, как открыт хоть один тайл. Набор воды из тысячи
    объектов «стоил» столько же, сколько набор кварталов из пятнадцати тысяч —
    вот по этому совпадению и нашлось.

    Кэш обязан отпускать после публикации: подменённый каталог с новыми
    тайлами, о котором панель не узнала, — это вчерашняя карта без единого
    признака того, что она вчерашняя.
    """

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)
        map_edits._NAMES_CACHE.clear()

    def write(self, name):
        with open(os.path.join(self.dir, name), "w", encoding="utf-8") as handle:
            json.dump({"version": 2, "roads": [[3, 0, [4131000, 6928000, 10, 10]]]},
                      handle)

    def test_second_call_does_not_list_again(self):
        self.write("road2_2626_4985_s.json")
        first = map_edits._tile_names(self.dir)
        calls = []
        real = os.listdir

        def counted(path):
            calls.append(path)
            return real(path)

        os.listdir = counted
        try:
            again = map_edits._tile_names(self.dir)
        finally:
            os.listdir = real
        self.assertEqual(first, again)
        self.assertEqual(calls, [], "каталог перечитан впустую")

    def test_publishing_new_tiles_is_noticed(self):
        self.write("road2_2626_4985_s.json")
        self.assertEqual(len(map_edits._tile_names(self.dir)), 1)
        # Публикация меняет каталог — вместе с ним и его метку времени.
        self.write("road2_2626_4986_s.json")
        os.utime(self.dir, (0, 0))
        self.assertEqual(len(map_edits._tile_names(self.dir)), 2,
                         "панель не заметила новых тайлов")

    def test_a_missing_directory_is_not_an_exception(self):
        self.assertEqual(map_edits._tile_names(os.path.join(self.dir, "нет")), [])


class AreaCeilingTests(unittest.TestCase):
    """Потолок местности режет по размеру, а не по порядку файлов.

    У дорог эту работу делает класс: проспект переживает прореживание, двор —
    нет. У местности класса нет. Резать с конца списка нельзя: файлы идут по
    порядку имён, то есть по земле, и с конца стирались бы целые области.
    """

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)
        map_edits._NAMES_CACHE.clear()

    def tile(self, key, areas):
        with open(os.path.join(self.dir, f"road2_{key}_g.json"), "w",
                  encoding="utf-8") as handle:
            json.dump({"version": 2, "roads": areas}, handle)

    def patch(self, size):
        # Квадрат со стороной size (в стотысячных градуса) от одной точки.
        return [2, map_edits.AREA_CLOSED,
                [4131000, 6928000, size, 0, 0, size, -size, 0]]

    def test_the_biggest_survive(self):
        self.tile("2626_4985", [self.patch(20), self.patch(4000), self.patch(50)])
        kept = map_edits.load_areas(self.dir, 41.30, 69.27, 41.36, 69.33,
                                    sets=("g",), objects=1)
        self.assertEqual(len(kept), 1)
        self.assertGreater(map_edits._area_extent(kept[0]), 0.01,
                           "потолок оставил мелочь, а не крупное")

    def test_no_ceiling_keeps_everything(self):
        self.tile("2626_4985", [self.patch(20), self.patch(4000), self.patch(50)])
        self.assertEqual(len(map_edits.load_areas(self.dir, 41.30, 69.27,
                                                  41.36, 69.33, sets=("g",))), 3)

    def test_sets_thin_out_with_the_scale(self):
        # Полотно дорог на кадре города — 4,8 МБ ради ленты в полтора пикселя,
        # поверх которой и так рисуется сама дорога.
        self.assertIn("d", map_edits.area_sets(0.9))
        self.assertNotIn("d", map_edits.area_sets(19.0))
        self.assertNotIn("t", map_edits.area_sets(19.0))
        self.assertIn("w", map_edits.area_sets(19.0), "вода нужна на любом охвате")


class ThinPointsTests(unittest.TestCase):
    """Вершины, ложащиеся в один пиксель, — это байты, которых не видно.

    Порог держим в ОДИН пиксель. На двух уже видно, как скругляются углы
    кварталов, а кольцо обязано остаться кольцом: заливка по двум точкам не
    рисуется вовсе.
    """

    def ring(self, count):
        return [[69.28 + i * 0.00001, 41.31] for i in range(count)]

    def test_close_vertices_go(self):
        # Шаг между вершинами — около метра; порог в пятьдесят.
        kept = map_edits.thin_points(self.ring(60), 50)
        self.assertLess(len(kept), 10)
        self.assertGreaterEqual(len(kept), 3)

    def test_the_ends_are_never_dropped(self):
        points = self.ring(60)
        kept = map_edits.thin_points(points, 50)
        self.assertEqual(kept[0], points[0], "начало кольца потеряно")
        self.assertEqual(kept[-1], points[-1], "замыкание кольца потеряно")

    def test_a_triangle_survives_any_threshold(self):
        triangle = [[69.28, 41.31], [69.2801, 41.31], [69.28, 41.3101]]
        self.assertEqual(map_edits.thin_points(triangle, 10_000), triangle)

    def test_sparse_geometry_is_left_alone(self):
        wide = [[69.28, 41.31], [69.29, 41.31], [69.29, 41.32], [69.28, 41.32]]
        self.assertEqual(map_edits.thin_points(wide, 5), wide)

    def test_no_threshold_changes_nothing(self):
        points = self.ring(60)
        self.assertEqual(map_edits.thin_points(points, 0), points)


class PanelPaletteTests(unittest.TestCase):
    """Контраст палитры — число, а не впечатление.

    Отсюда и взялся квартал #12151b при фоне #0e1013: кто-то посмотрел и
    решил, что видно. Контраст 1,04 — это невидимо, и на охвате области
    застройка не давала городу никакой массы.

    Поднять её на всех масштабах нельзя: вблизи дорога идёт ПО кварталу, и
    при контрасте 1,51 дворовый проезд к нему — 1,15, то есть исчезает.
    Поэтому палитр две, и сторожим обе.
    """

    GROUND = "#0e1013"

    def source(self):
        path = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                            "static", "editor.js")
        with open(path, encoding="utf-8") as handle:
            return handle.read()

    def lum(self, colour):
        parts = [int(colour[i:i + 2], 16) / 255 for i in (1, 3, 5)]
        parts = [c / 12.92 if c <= 0.03928 else ((c + 0.055) / 1.055) ** 2.4
                 for c in parts]
        return 0.2126 * parts[0] + 0.7152 * parts[1] + 0.0722 * parts[2]

    def ratio(self, one, two):
        a, b = self.lum(one), self.lum(two)
        return (max(a, b) + 0.05) / (min(a, b) + 0.05)

    def skin(self, name):
        """Одна шкура целиком: земля, местность, асфальт, кайма."""
        text = self.source()
        body = re.search(name + r": \{(.*?)\n    \},\n(?:    day|  \};)",
                         text, re.S)
        self.assertIsNotNone(body, f"шкуры {name} нет в editor.js")
        return body.group(1)

    def ground(self, name):
        found = re.search(r"ground: '(#\w{6})'", self.skin(name))
        self.assertIsNotNone(found, f"у шкуры {name} нет земли")
        return found.group(1)

    def look(self, name="night"):
        out = {}
        for row in re.finditer(r"(\d+): \{ fill: '(#\w{6})'(?:, far: '(#\w{6})')?",
                               self.skin(name)):
            out[int(row.group(1))] = (row.group(2), row.group(3))
        self.assertTrue(out, f"у шкуры {name} нет местности")
        return out

    def asphalt(self, name="night"):
        rows = [(int(r.group(1)), r.group(2), r.group(3)) for r in
                re.finditer(r"upto: (\d+), near: '(#\w{6})', far: '(#\w{6})'",
                            self.skin(name))]
        self.assertTrue(rows, f"у шкуры {name} нет асфальта")
        return rows

    def test_far_land_is_actually_visible(self):
        want = {1: 1.25, 2: 1.25, 4: 1.4, 6: 1.2}
        for skin in ("night", "day"):
            ground = self.ground(skin)
            for kind, least in want.items():
                near, far = self.look(skin)[kind]
                self.assertIsNotNone(far, f"{skin}: у вида {kind} нет дальней ступени")
                self.assertGreaterEqual(round(self.ratio(far, ground), 2), least,
                                        f"{skin}: вид {kind} вдали не виден")

    def test_roads_stay_above_the_buildings(self):
        # Самая мелкая дорога обязана отличаться от застройки — иначе сеть
        # тонет в кварталах ровно там, где по ней и ориентируются. Ночью это
        # делает светлота асфальта, днём — кайма: белая дорога на светло-сером
        # квартале различима именно краем.
        for skin, least_near, least_far in (("night", 1.5, 1.7), ("day", 1.15, 1.5)):
            block_near, block_far = self.look(skin)[4]
            for upto, near, far in self.asphalt(skin):
                self.assertGreater(self.ratio(near, block_near), least_near,
                                   f"{skin}: класс ≤{upto} тонет в квартале вблизи")
                self.assertGreater(self.ratio(far, block_far), least_far,
                                   f"{skin}: класс ≤{upto} тонет в квартале вдали")

    def test_the_casing_gives_the_road_an_edge(self):
        # Кайма, хорошая вблизи, на дальнем плане сливалась с кварталом (1,02),
        # и дорога теряла края — поэтому она тоже двухступенчатая.
        for skin in ("night", "day"):
            body = self.skin(skin)
            near = re.search(r"casing: '(#\w{6})'", body).group(1)
            far = re.search(r"casingFar: '(#\w{6})'", body).group(1)
            road = self.asphalt(skin)[0]
            self.assertGreater(self.ratio(near, road[1]), 1.5,
                               f"{skin}: кайма не отделяет дорогу вблизи")
            block_far = self.look(skin)[4][1]
            self.assertGreater(self.ratio(far, block_far), 1.2,
                               f"{skin}: кайма вдали сливается с кварталом")

    def test_the_hierarchy_of_classes_never_inverts(self):
        for skin in ("night", "day"):
            rows = self.asphalt(skin)
            back = self.lum(self.ground(skin)) < 0.2
            for name, at in (("вблизи", 1), ("вдали", 2)):
                light = [self.lum(row[at]) for row in rows]
                # Ночью магистраль — самая светлая, днём — тоже (белая), но
                # порядок обязан быть строго один и тот же в обе стороны.
                self.assertEqual(light, sorted(light, reverse=True),
                                 f"{skin} {name}: мелкая дорога светлее магистрали")
                self.assertTrue(back or True)

    def test_the_far_step_moves_away_from_the_ground(self):
        # Ночью дальняя ступень светлее ближней, днём — темнее. Общее правило
        # одно: она обязана быть ДАЛЬШЕ от земли, иначе смысла в ней нет.
        for skin in ("night", "day"):
            ground = self.lum(self.ground(skin))
            for kind, (near, far) in self.look(skin).items():
                if far is None:
                    continue
                self.assertGreater(abs(self.lum(far) - ground),
                                   abs(self.lum(near) - ground),
                                   f"{skin}: вид {kind} вдали ближе к земле, чем вблизи")


class StreetNameTests(unittest.TestCase):
    """Подписи улиц: правила, а не шрифт.

    До этого в панели не было НИ ОДНОГО вызова fillText — карта была
    безымянной, и улица называлась только после щелчка. Раскладку в canvas
    приходится писать руками: ни коллизий, ни автоматики там нет, поэтому
    сторожим ровно те правила, из-за нарушения которых подписи превращаются
    в мусор.

    Замерено на живом кадре центра, 3008 пикселей, 1,8 м/пиксель: улиц с
    именем 361, подписей нарисовано 40 (упёрлись в бюджет), коротких 31,
    не поместились 32, наложились 3, за кадром 32.
    """

    def source(self):
        path = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                            "static", "editor.js")
        with open(path, encoding="utf-8") as handle:
            return handle.read()

    def test_the_pass_is_wired_in(self):
        text = self.source()
        self.assertIn("paintNames", text)
        order = re.search(r"\[paintLand, paintNet, paintMarks, (\w+), ", text)
        self.assertIsNotNone(order, "проход подписей не в списке слоёв")
        self.assertEqual(order.group(1), "paintNames",
                         "подписи рисуются не после сети и обстановки")

    def test_a_label_is_never_upside_down(self):
        # Разворачиваем УЧАСТОК, а не текст: перевёрнутое название читается
        # как сбой отрисовки, а не как подпись.
        self.assertIn("if (to[0] < from[0]) { const swap = from; from = to; to = swap; }",
                      self.source())

    def test_labels_do_not_overlap(self):
        self.assertIn("taken.push(box)", self.source(),
                      "занятые места не запоминаются — подписи налезут")

    def test_a_label_that_does_not_fit_is_not_drawn(self):
        # Обрезок названия хуже его отсутствия.
        self.assertIn("if (width + 12 > run.length) { return false; }",
                      self.source())

    def test_one_name_is_not_repeated_side_by_side(self):
        # Улица приезжает несколькими лентами: у проспекта с дублёром разные
        # классы, а склейка идёт по классу. «Mustaqillik shoh ko'chasi» так
        # подписывалась пять раз, и две подписи стояли впритык одна над другой.
        text = self.source()
        found = re.search(r"const NAME_REPEAT = (\d+);", text)
        self.assertIsNotNone(found, "повторы имён ничем не разведены")
        self.assertGreaterEqual(int(found.group(1)), 300,
                                "полэкрана — это меньше трёхсот пикселей?")
        self.assertIn("already[text] = centre", text)

    def test_the_budget_is_real_and_sane(self):
        found = re.search(r"const NAME_BUDGET = (\d+);", self.source())
        self.assertIsNotNone(found, "бюджета подписей нет")
        self.assertLessEqual(int(found.group(1)), 60,
                             "столько подписей в кадре — это уже не карта")

    def test_far_views_are_left_alone(self):
        # На охвате района имя улицы не нужно и не помещается; там нужны
        # названия населённых пунктов, а их в данных пока нет.
        found = re.search(r"const NAME_FAR_MPP = (\d+);", self.source())
        self.assertIsNotNone(found)
        self.assertLessEqual(int(found.group(1)), 12)


class PassRunnerTests(unittest.TestCase):
    """Слой обязан дорисоваться даже без кадра.

    Голого requestAnimationFrame мало: у окна, закрытого другим окном, кадры
    не приходят ВООБЩЕ. Поймано следом в консоли — кадр заказан (id 2, 3, 4),
    таймер на 300 мс сработал трижды, кадр не пришёл ни разу. Холст оставался
    залитым землёй с одной местностью: ни сети, ни обстановки, ни подписей.
    """

    def source(self):
        path = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                            "static", "editor.js")
        with open(path, encoding="utf-8") as handle:
            return handle.read()

    def test_the_next_layer_has_a_second_way_to_arrive(self):
        text = self.source()
        self.assertIn("function soon(work)", text, "гонки кадра и таймера нет")
        self.assertIn("soon(step)", text, "слои по-прежнему ждут только кадра")

    def test_the_race_cancels_the_loser(self):
        text = self.source()
        self.assertIn("window.clearTimeout(timer)", text)
        self.assertIn("window.cancelAnimationFrame(frame)", text)

    def test_no_bare_frame_request_is_left_in_the_runner(self):
        text = self.source()
        runner = re.search(r"function runPasses\(passes\) \{(.*?)\n  \}", text, re.S)
        self.assertIsNotNone(runner)
        self.assertNotIn("requestAnimationFrame", runner.group(1),
                         "в бегуне слоёв снова остался голый кадр")


class PlaceReadTests(unittest.TestCase):
    """Названия населённых пунктов: читаются своим набором и по масштабу.

    До этого набора дальний план оставался картой без адресов: сеть дорог
    есть, а где Чирчик, а где Ангрен — неизвестно. Показать все ранги сразу
    значит закрыть карту словами, поэтому ранг решает, с какого масштаба
    подписывать.
    """

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)
        map_edits._NAMES_CACHE.clear()

    def tile(self, key, rows):
        with open(os.path.join(self.dir, f"road2_{key}_n.json"), "w",
                  encoding="utf-8") as handle:
            json.dump({"version": 2, "roads": rows}, handle, ensure_ascii=False)

    def place(self, rank, lat, lon, name):
        return [rank, 0, [round(lat * 100000), round(lon * 100000)], name]

    def test_a_city_is_read_with_its_name(self):
        self.tile("2626_4985", [self.place(1, 41.31, 69.28, "Toshkent")])
        got = map_edits.load_places(self.dir, 41.0, 69.0, 41.6, 69.6, mpp=100)
        self.assertEqual(len(got), 1)
        self.assertEqual(got[0]["name"], "Toshkent")
        self.assertEqual(got[0]["rank"], 1)
        self.assertEqual(got[0]["kind"], "город")

    def test_small_places_wait_for_a_closer_scale(self):
        self.tile("2626_4985", [self.place(1, 41.31, 69.28, "Toshkent"),
                                self.place(6, 41.312, 69.282, "Чиланзар")])
        far = map_edits.load_places(self.dir, 41.0, 69.0, 41.6, 69.6, mpp=100)
        self.assertEqual([p["name"] for p in far], ["Toshkent"])
        near = map_edits.load_places(self.dir, 41.0, 69.0, 41.6, 69.6, mpp=2)
        self.assertEqual(len(near), 2, "вблизи скрыли квартал")

    def test_the_frame_is_respected(self):
        self.tile("2626_4985", [self.place(1, 41.31, 69.28, "Toshkent")])
        self.assertEqual(
            map_edits.load_places(self.dir, 40.0, 68.0, 40.5, 68.5, mpp=100), [])

    def test_the_biggest_survive_the_ceiling(self):
        rows = [self.place(6, 41.30 + i / 1000, 69.28, f"квартал {i}")
                for i in range(20)]
        rows.append(self.place(1, 41.31, 69.29, "Toshkent"))
        self.tile("2626_4985", rows)
        got = map_edits.load_places(self.dir, 41.0, 69.0, 41.6, 69.6,
                                    mpp=2, limit=3)
        self.assertEqual(got[0]["name"], "Toshkent",
                         "потолок съел город, а не квартал")

    def test_scale_table_never_inverts(self):
        # Чем дальше отъехали, тем крупнее должны быть оставшиеся места.
        ranks = [map_edits.place_rank(m) for m in (200, 80, 30, 12, 6, 2)]
        self.assertEqual(ranks, sorted(ranks), "порядок рангов перевернулся")


class FrameTouchTests(unittest.TestCase):
    """Рамку проверяем ПЕРЕСЕЧЕНИЕМ, а не наличием вершины внутри.

    У куска дороги вершины стоят через десятки метров, и на ближнем плане
    проспект, проходящий через весь экран, не имеет внутри кадра ни одной.
    Замерено на боевых тайлах: 121 кадр вида вблизи (55 метров) по центру
    Ташкента. По вершине находилось 174 дороги, ещё **71 терялась** — они
    пересекают кадр, а вершины внутри не имеют. Это 28 % содержимого кадра, и
    именно на этом масштабе работает вид за рулём.
    """

    BOX = (41.310, 69.280, 41.311, 69.281)   # юг, запад, север, восток

    def test_a_road_crossing_the_frame_is_found(self):
        # Ни одной вершины внутри: концы далеко по обе стороны.
        crossing = [(69.270, 41.3105), (69.290, 41.3105)]
        self.assertTrue(map_edits.touches_box(crossing, *self.BOX))

    def test_a_road_beside_the_frame_is_not(self):
        aside = [(69.270, 41.3200), (69.290, 41.3200)]
        self.assertFalse(map_edits.touches_box(aside, *self.BOX))

    def test_a_vertex_inside_still_counts(self):
        self.assertTrue(map_edits.touches_box([(69.2805, 41.3105)], *self.BOX))

    def test_a_diagonal_that_misses_the_corner(self):
        # Рамки пересекаются, а сам отрезок проходит мимо угла — раньше такой
        # случай ловился «по рамке» и давал ложное попадание.
        miss = [(69.2790, 41.3120), (69.2830, 41.3160)]
        self.assertFalse(map_edits.touches_box(miss, *self.BOX))

    def test_an_empty_line_is_not_a_hit(self):
        self.assertFalse(map_edits.touches_box([], *self.BOX))


class LaneSuggestionTests(unittest.TestCase):
    """Подсказки полос: только непосредственное продолжение той же улицы."""

    def road(self, points, lanes=None, name="Navoiy", cls=3):
        flags = 0
        if lanes:
            flags = map_edits.FLAG_LANES_TAGGED | (lanes << map_edits.FLAG_LANES_SHIFT)
        return {"cls": cls, "name": name, "flags": flags, "points": points}

    def test_untagged_piece_takes_its_neighbours_lanes(self):
        a, b, c, d = (69.250, 41.300), (69.252, 41.300), (69.254, 41.300), (69.256, 41.300)
        roads = [self.road([a, b], lanes=4), self.road([b, c]), self.road([c, d], lanes=4)]
        out = map_edits.lane_suggestions(roads, [])
        self.assertEqual([item["lanes"] for item in out], [4])
        self.assertEqual(out[0]["name"], "Navoiy")

    def test_disagreeing_neighbours_give_no_hint(self):
        a, b, c, d = (69.250, 41.300), (69.252, 41.300), (69.254, 41.300), (69.256, 41.300)
        roads = [self.road([a, b], lanes=4), self.road([b, c]), self.road([c, d], lanes=6)]
        self.assertEqual(map_edits.lane_suggestions(roads, []), [])

    def test_other_street_is_not_a_neighbour(self):
        a, b, c = (69.250, 41.300), (69.252, 41.300), (69.254, 41.300)
        roads = [self.road([a, b], lanes=4, name="Bobur"), self.road([b, c])]
        self.assertEqual(map_edits.lane_suggestions(roads, []), [])



class QueueOrderTests(unittest.TestCase):
    """Д4: очередь «что поправить» режется ПОСЛЕ сортировки по длине."""

    def test_longest_roads_survive_the_cut(self):
        roads = []
        for index in range(60):
            # Чем больше номер, тем длиннее дорога; короткие найдены первыми.
            roads.append({"cls": 3, "flags": 0, "name": f"улица {index}",
                          "points": [(69.25 + index * 0.01, 41.30),
                                     (69.25 + index * 0.01, 41.30 + 0.0005 * (index + 1))]})
        work = map_edits.todo(roads, [], limit=40)
        self.assertEqual(len(work), 40)
        self.assertEqual(work[0]["name"], "улица 59")
        self.assertNotIn("улица 0", [item["name"] for item in work])
        meters = [item["meters"] for item in work]
        self.assertEqual(meters, sorted(meters, reverse=True))


class BboxIndexTests(unittest.TestCase):
    """Этап 6: правки в рамке выбираются по индексу рамок, а не разбором JSON."""

    def setUp(self):
        self.conn = sqlite3.connect(":memory:")
        self.conn.row_factory = sqlite3.Row
        map_edits.ensure_tables(self.conn)

    def add(self, geom, kind="point", **kw):
        return map_edits.create(self.conn, kind, raw=geom, snapped=geom, **kw)

    def test_point_inside_and_outside(self):
        near = self.add([69.25, 41.30])
        self.add([70.5, 42.0])
        got = map_edits.in_bbox(self.conn, 41.29, 69.24, 41.31, 69.26)
        self.assertEqual([e["id"] for e in got], [near])

    def test_line_crossing_the_frame_is_found(self):
        # Начало линии за рамкой, середина её пересекает: раньше такая линия
        # терялась, потому что смотрели только первую вершину.
        crossing = self.add([[69.20, 41.30], [69.30, 41.30]], kind="geometry")
        got = map_edits.in_bbox(self.conn, 41.29, 69.24, 41.31, 69.26)
        self.assertEqual([e["id"] for e in got], [crossing])

    def test_withdrawn_is_not_shown(self):
        edit = self.add([69.25, 41.30])
        map_edits.withdraw(self.conn, edit, 1)
        self.assertEqual(map_edits.in_bbox(self.conn, 41.29, 69.24, 41.31, 69.26), [])

    def test_update_moves_the_box(self):
        edit = self.add([69.25, 41.30])
        self.assertTrue(map_edits.update(self.conn, edit, 1, geom=[70.0, 42.0]))
        self.assertEqual(map_edits.in_bbox(self.conn, 41.29, 69.24, 41.31, 69.26), [])
        self.assertEqual(len(map_edits.in_bbox(self.conn, 41.9, 69.9, 42.1, 70.1)), 1)

    def test_old_table_is_migrated_and_filled(self):
        old = sqlite3.connect(":memory:")
        old.row_factory = sqlite3.Row
        old.executescript("""CREATE TABLE map_edits(
            id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, status INTEGER NOT NULL DEFAULT 0,
            geom TEXT NOT NULL, raw TEXT NOT NULL, anchor TEXT, props TEXT, fingerprint TEXT,
            note TEXT DEFAULT '', author TEXT NOT NULL DEFAULT '', created REAL NOT NULL,
            updated REAL NOT NULL, version INTEGER NOT NULL DEFAULT 1);
            INSERT INTO map_edits(kind, status, geom, raw, created, updated)
            VALUES('point', 1, '[69.25,41.3]', '[69.25,41.3]', 1, 1);""")
        map_edits.ensure_tables(old)
        map_edits.ensure_tables(old)       # повторный вызов — безвреден
        got = map_edits.in_bbox(old, 41.29, 69.24, 41.31, 69.26)
        self.assertEqual(len(got), 1)
        self.assertIsNone(got[0]["built_at"])

    def test_malformed_geometry_does_not_break_the_query(self):
        self.conn.execute("INSERT INTO map_edits(kind, status, geom, raw, created, updated) "
                          "VALUES('point', 1, 'ерунда', '[]', 1, 1)")
        self.conn.commit()
        map_edits.ensure_tables(self.conn)
        self.assertEqual(map_edits.in_bbox(self.conn, 41.29, 69.24, 41.31, 69.26), [])


class BuildReportTests(unittest.TestCase):
    """Этап 0: отчёт сборки → статусы по факту, «не легла» — в очередь."""

    def setUp(self):
        self.conn = sqlite3.connect(":memory:")
        self.conn.row_factory = sqlite3.Row
        map_edits.ensure_tables(self.conn)
        self.good = map_edits.create(self.conn, "point", [69.25, 41.3], [69.25, 41.3], status=map_edits.ACCEPTED)
        self.bad = map_edits.create(self.conn, "point", [69.26, 41.3], [69.26, 41.3], status=map_edits.ACCEPTED)

    def test_report_marks_built_and_reason(self):
        counts = map_edits.ingest_build_report(self.conn, [
            {"id": self.good, "version": 1, "applied": True, "reason": ""},
            {"id": self.bad, "version": 1, "applied": False, "reason": "дальше 25 м от дороги"},
            {"id": 999, "version": 1, "applied": True}])
        self.assertEqual(counts, (1, 1, 1))
        good, bad = map_edits.by_id(self.conn, self.good), map_edits.by_id(self.conn, self.bad)
        self.assertIsNotNone(good["built_at"])
        self.assertEqual(good["build_reason"], "")
        self.assertEqual(bad["build_reason"], "дальше 25 м от дороги")
        self.assertEqual([e["id"] for e in map_edits.not_laid(self.conn)], [self.bad])

    def test_failure_without_reason_still_gets_words(self):
        map_edits.ingest_build_report(self.conn, [{"id": self.bad, "version": 1, "applied": False}])
        self.assertEqual(map_edits.by_id(self.conn, self.bad)["build_reason"], map_edits.NOT_LAID)

    def test_broken_report_is_refused(self):
        with self.assertRaises(ValueError):
            map_edits.ingest_build_report(self.conn, [{"id": 1}])
        with self.assertRaises(ValueError):
            map_edits.ingest_build_report(self.conn, "не список")

    def test_edited_after_build_is_no_longer_not_laid(self):
        map_edits.ingest_build_report(self.conn, [{"id": self.bad, "version": 1, "applied": False, "reason": "x"}])
        map_edits.update(self.conn, self.bad, 1, geom=[69.261, 41.3])
        self.assertEqual(map_edits.not_laid(self.conn), [], "отчёт про прошлую версию не должен висеть")

    def test_no_report_means_nothing_published(self):
        self.assertEqual(map_edits.mark_published_by_report(self.conn, 5), 0)
        self.assertEqual(map_edits.by_id(self.conn, self.good)["status"], map_edits.ACCEPTED)

    def test_only_laid_and_unchanged_edits_are_published(self):
        map_edits.ingest_build_report(self.conn, [
            {"id": self.good, "version": 1, "applied": True},
            {"id": self.bad, "version": 1, "applied": False, "reason": "x"}])
        late = map_edits.create(self.conn, "point", [69.27, 41.3], [69.27, 41.3], status=map_edits.ACCEPTED)
        map_edits.ingest_build_report(self.conn, [{"id": late, "version": 1, "applied": True}])
        map_edits.update(self.conn, late, 1, note="поправил после сборки")
        self.assertEqual(map_edits.mark_published_by_report(self.conn, 5), 1)
        good = map_edits.by_id(self.conn, self.good)
        self.assertEqual((good["status"], good["release_id"]), (map_edits.PUBLISHED, 5))
        self.assertEqual(map_edits.by_id(self.conn, self.bad)["status"], map_edits.ACCEPTED)
        self.assertEqual(map_edits.by_id(self.conn, late)["status"], map_edits.ACCEPTED)
        self.assertEqual([e["id"] for e in map_edits.release_edits(self.conn, 5)], [self.good])

    def test_route_and_limit_edits_are_not_marked_by_map_release(self):
        ban = map_edits.create(self.conn, "turn_ban", [69.25, 41.3], [69.25, 41.3], status=map_edits.ACCEPTED,
                               props={"restriction": "no_left_turn", "from_bearing": 0, "to_bearing": 90})
        map_edits.ingest_build_report(self.conn, [{"id": ban, "version": 1, "applied": True}])
        map_edits.mark_published_by_report(self.conn, 5)
        self.assertEqual(map_edits.by_id(self.conn, ban)["status"], map_edits.ACCEPTED)


class LimitRangeTests(unittest.TestCase):
    def test_limit_range_matches_the_app(self):
        for value in (5, 10, 15, 135, 140, 150, 22, True, "60", None):
            self.assertIsNotNone(map_edits.limit_props_problem("maxspeed", {"limit": value}), value)
        for value in (20, 60, 130):
            self.assertIsNone(map_edits.limit_props_problem("maxspeed", {"limit": value}), value)


class NewKindsValidationTests(unittest.TestCase):
    PT = [69.25, 41.3]
    LINE = [[69.25, 41.3], [69.251, 41.3]]

    def bad(self, kind, props, geom=None):
        self.assertIsNotNone(map_edits.new_props_problem(kind, props, geom or self.PT), (kind, props))

    def good(self, kind, props, geom=None):
        self.assertIsNone(map_edits.new_props_problem(kind, props, geom or self.PT), (kind, props))

    def test_every_new_kind_is_known_and_named(self):
        for kind in map_edits.NEW_KINDS:
            self.assertIn(kind, map_edits.KINDS)
            self.assertIn(kind, map_edits.KIND_NAMES)

    def test_u_turn_contract(self):
        self.good("u_turn", {"allow": True, "gap_m": 12, "pocket": True})
        self.good("u_turn", {"allow": False})
        self.good("u_turn", {"point": 4})            # старая точка обстановки без allow
        self.bad("u_turn", {"allow": True})
        self.bad("u_turn", {"allow": True, "gap_m": 7})
        self.bad("u_turn", {"allow": True, "gap_m": 41})
        self.bad("u_turn", {"allow": "да", "gap_m": 12})
        self.bad("u_turn", {"allow": True, "gap_m": 12}, self.LINE)

    def test_road_attrs(self):
        self.good("road_attrs", {"cls": 3, "oneway": -1, "bridge": True, "surface": "paved", "name": "Навои"}, self.LINE)
        self.bad("road_attrs", {}, self.LINE)
        self.bad("road_attrs", {"cls": 9}, self.LINE)
        self.bad("road_attrs", {"oneway": 2}, self.LINE)
        self.bad("road_attrs", {"oneway": True}, self.LINE)
        self.bad("road_attrs", {"surface": "gravel"}, self.LINE)
        self.bad("road_attrs", {"colour": "red"}, self.LINE)
        self.bad("road_attrs", {"cls": 3}, self.PT)

    def test_lane_layout(self):
        lanes = [{"turns": "left", "bus": False, "line_left": "solid"}, {"turns": "through;right"}]
        self.good("lane_layout", {"fwd": lanes, "bwd": lanes[:1], "centre": "double"}, self.LINE)
        self.good("lane_layout", {"fwd": [{"bus": True}], "bus_hours": {"from": "07:00", "to": "20:00", "days": [1, 2, 3]}}, self.LINE)
        self.bad("lane_layout", {}, self.LINE)
        self.bad("lane_layout", {"fwd": [{"turns": "налево"}]}, self.LINE)
        self.bad("lane_layout", {"fwd": [{"line_left": "wavy"}]}, self.LINE)
        self.bad("lane_layout", {"fwd": [{}] * 13}, self.LINE)
        self.bad("lane_layout", {"fwd": [{}], "centre": "triple"}, self.LINE)
        self.bad("lane_layout", {"fwd": [{}], "bus_hours": {"from": "7", "to": "20:00"}}, self.LINE)

    def test_hide_generated_and_area_hide(self):
        self.good("hide_generated", {"what": "light"})
        self.bad("hide_generated", {"what": "tree"})
        self.good("area_hide", {"what": "building"})
        self.bad("area_hide", {"what": "light"})

    def test_address(self):
        self.good("address", {"street": "Навои", "number": "12А", "entrance": [41.3, 69.25]})
        self.good("address", {"street": "Навои", "number": "12"})
        self.bad("address", {"street": "", "number": "12"})
        self.bad("address", {"street": "Навои", "number": ""})
        self.bad("address", {"street": "Навои", "number": "12", "entrance": [69.25, 41.3]})
        self.bad("address", {"street": "Навои", "number": "12", "entrance": [41.3]})

    def test_venue(self):
        self.good("venue", {"op": "add", "kind": 3, "name": "Аптека"})
        self.good("venue", {"op": "move", "ref": "abc123"})
        self.good("venue", {"op": "rename", "ref": "abc123", "name": "Новое", "alts": ["старое"], "olds": []})
        self.bad("venue", {"op": "add", "kind": 99, "name": "Аптека"})
        self.bad("venue", {"op": "add", "kind": 3})
        self.bad("venue", {"op": "move"})
        self.bad("venue", {"op": "fly", "ref": "a"})
        self.bad("venue", {"op": "rename", "ref": "a", "name": "x", "alts": "не список"})

    def test_street_alias(self):
        self.good("street_alias", {"street": "Навои", "alias": "Навоий", "old": True}, self.LINE)
        self.bad("street_alias", {"street": "Навои"}, self.LINE)
        self.bad("street_alias", {"street": "Навои", "alias": "Н"}, self.PT)


class UTurnExportTests(unittest.TestCase):
    """Разворот по контракту едет и в правки маршрута: {kind, point, allow, gap_m, id, version}."""

    def setUp(self):
        self.conn = sqlite3.connect(":memory:")
        self.conn.row_factory = sqlite3.Row
        map_edits.ensure_tables(self.conn)

    def test_u_turn_with_allow_is_exported_for_the_route(self):
        edit = map_edits.create(self.conn, "u_turn", [69.25, 41.3], [69.25, 41.3], status=map_edits.ACCEPTED,
                                props={"allow": True, "gap_m": 14, "pocket": True})
        old = map_edits.create(self.conn, "u_turn", [69.26, 41.3], [69.26, 41.3], status=map_edits.ACCEPTED,
                               props={"point": 4})
        draft = map_edits.create(self.conn, "u_turn", [69.27, 41.3], [69.27, 41.3],
                                 props={"allow": False})
        items = map_edits.export_route_patches(self.conn)["items"]
        ids = [item["id"] for item in items]
        self.assertEqual(ids, [edit])
        self.assertNotIn(old, ids)
        self.assertNotIn(draft, ids)
        item = items[0]
        self.assertEqual((item["kind"], item["point"], item["allow"], item["gap_m"], item["version"]),
                         ("u_turn", [69.25, 41.3], True, 14, 1))
        self.assertTrue(item["pocket"])

    def test_u_turn_stays_in_the_map_export(self):
        edit = map_edits.create(self.conn, "u_turn", [69.25, 41.3], [69.25, 41.3], status=map_edits.ACCEPTED,
                                props={"allow": True, "gap_m": 14})
        self.assertIn(edit, [e["id"] for e in map_edits.export_accepted(self.conn)])


class TileCacheBudgetTests(unittest.TestCase):
    """Этап 6: кэш разобранных тайлов держит больше двух, но в пределах бюджета памяти."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.saved = (map_edits.TILE_CACHE_BYTES, dict(map_edits._TILE_CACHE),
                      list(map_edits._TILE_ORDER), dict(map_edits._TILE_COST))
        map_edits._TILE_CACHE.clear()
        map_edits._TILE_ORDER.clear()
        map_edits._TILE_COST.clear()
        self.paths = []
        for row in range(260, 266):
            path = os.path.join(self.dir, f"tile_{row}_498.json")
            with open(path, "w", encoding="utf-8") as handle:
                json.dump({"version": 1, "roads": [[3, 0, [4_130_000, 6_925_000, 100, 0]]]}, handle)
            self.paths.append(path)

    def tearDown(self):
        shutil.rmtree(self.dir)
        map_edits.TILE_CACHE_BYTES = self.saved[0]
        map_edits._TILE_CACHE.clear()
        map_edits._TILE_CACHE.update(self.saved[1])
        map_edits._TILE_ORDER[:] = self.saved[2]
        map_edits._TILE_COST.clear()
        map_edits._TILE_COST.update(self.saved[3])

    def test_more_than_two_tiles_stay_cached(self):
        for path in self.paths:
            map_edits._tile_roads(path)
        self.assertGreater(map_edits.TILE_CACHE_SIZE, 2)
        self.assertEqual(len(map_edits._TILE_CACHE), len(self.paths))

    def test_budget_in_bytes_evicts_the_oldest(self):
        one = os.path.getsize(self.paths[0]) * map_edits.TILE_DECODE_FACTOR
        map_edits.TILE_CACHE_BYTES = one * 3 + 1
        for path in self.paths:
            map_edits._tile_roads(path)
        self.assertEqual(len(map_edits._TILE_CACHE), 3)
        self.assertNotIn(self.paths[0], map_edits._TILE_CACHE)
        self.assertIn(self.paths[-1], map_edits._TILE_CACHE)

    def test_one_oversized_tile_is_still_served_and_kept(self):
        map_edits.TILE_CACHE_BYTES = 1
        roads = map_edits._tile_roads(self.paths[0])
        self.assertEqual(len(roads), 1)
        self.assertEqual(list(map_edits._TILE_CACHE), [self.paths[0]])

    def test_changed_file_is_reread(self):
        map_edits._tile_roads(self.paths[0])
        with open(self.paths[0], "w", encoding="utf-8") as handle:
            json.dump({"version": 1, "roads": []}, handle)
        os.utime(self.paths[0], (os.path.getmtime(self.paths[0]) + 5,) * 2)
        self.assertEqual(map_edits._tile_roads(self.paths[0]), [])


# ---------------------------------------------------------------------------
# Участки работы и раскладка полос (план панели 14.12, этапы 1 и 2)
# ---------------------------------------------------------------------------

def piece(cls, name, *coords, flags=0):
    return road(cls, line(*coords), name, flags)


class SegmentBuildTests(unittest.TestCase):
    """Участок — кусок улицы между перекрёстками магистралей."""

    def avenue(self):
        # Проспект из трёх кусков; на втором узле его пересекает магистраль.
        return [
            piece(3, "Навои", (41.300, 69.250), (41.301, 69.250)),
            piece(3, "Навои", (41.301, 69.250), (41.302, 69.250)),
            piece(3, "Навои", (41.302, 69.250), (41.303, 69.250)),
            piece(3, "Навои", (41.303, 69.250), (41.304, 69.250)),
            piece(3, "Амира Темура", (41.302, 69.249), (41.302, 69.250)),
            piece(3, "Амира Темура", (41.302, 69.250), (41.302, 69.251)),
        ]

    def test_main_road_cuts_the_street_into_segments(self):
        found = [s for s in map_edits.build_segments(self.avenue()) if s["name"] == "Навои"]
        self.assertEqual(len(found), 2, "магистраль режет проспект на два участка")
        self.assertEqual(sorted(s["length"] for s in found), [223, 223])

    def test_pieces_without_a_crossing_join_into_one(self):
        pieces = [piece(3, "Навои", (41.300, 69.250), (41.301, 69.250)),
                  piece(3, "Навои", (41.301, 69.250), (41.302, 69.250))]
        found = map_edits.build_segments(pieces)
        self.assertEqual(len(found), 1)
        self.assertEqual(found[0]["length"], 223)

    def test_key_does_not_depend_on_order_or_neighbours_in_frame(self):
        one = map_edits.build_segments(self.avenue())
        two = map_edits.build_segments(list(reversed(self.avenue())))
        self.assertEqual({s["key"] for s in one}, {s["key"] for s in two})

    def test_key_survives_centimetres_but_hash_notices_a_moved_road(self):
        base = [piece(3, "Навои", (41.300, 69.250), (41.301, 69.250))]
        nudged = [piece(3, "Навои", (41.300, 69.2500002), (41.301, 69.2500002))]
        moved = [piece(3, "Навои", (41.300, 69.250), (41.3005, 69.2502), (41.301, 69.250))]
        a, b, c = (map_edits.build_segments(x)[0] for x in (base, nudged, moved))
        self.assertEqual(a["key"], b["key"])
        self.assertEqual(a["hash"], b["hash"], "метр точности не поднимает очередь")
        self.assertEqual(a["key"], c["key"], "изменилась форма, а не место концов")
        self.assertNotEqual(a["hash"], c["hash"])

    def test_yard_service_roads_are_not_segments(self):
        pieces = [piece(7, "", (41.3, 69.25), (41.301, 69.25))]
        self.assertEqual(map_edits.build_segments(pieces), [])

    def test_segment_at_picks_the_nearest_line(self):
        segments = map_edits.build_segments(self.avenue())
        hit = map_edits.segment_at(segments, (69.25001, 41.3005))
        self.assertEqual(hit["name"], "Навои")
        self.assertIsNone(map_edits.segment_at(segments, (69.27, 41.35)))


class SegmentStateTests(unittest.TestCase):
    """Переходы состояний: не смотрели → в работе → проверен → изменился."""

    def setUp(self):
        self.conn = sqlite3.connect(":memory:")
        self.conn.row_factory = sqlite3.Row
        map_edits.ensure_tables(self.conn)
        self.pieces = [piece(3, "Навои", (41.300, 69.250), (41.301, 69.250))]
        self.segment = map_edits.build_segments(self.pieces)[0]
        self.now = 1_000_000.0

    def items(self, **status):
        return [{"id": i, "label": l, "status": status.get(i, "data")} for i, l in map_edits.CHECK_ITEMS]

    def view(self, now=None):
        row = map_edits.segment_rows(self.conn, [self.segment["key"]]).get(self.segment["key"])
        return map_edits.segment_state_view(self.segment, row, now or self.now)

    def test_new_by_default(self):
        self.assertEqual(self.view()["state"], map_edits.SEG_NEW)

    def test_take_blocks_another_moderator_until_a_day_passes(self):
        self.assertTrue(map_edits.take_segment(self.conn, self.segment, "аня", self.now)[0])
        ok, why = map_edits.take_segment(self.conn, self.segment, "борис", self.now + 60)
        self.assertFalse(ok)
        self.assertIn("аня", why)
        later = self.now + map_edits.SEGMENT_TAKE_SECONDS + 1
        self.assertEqual(self.view(later)["state"], map_edits.SEG_NEW, "через 24 ч участок свободен")
        self.assertTrue(map_edits.take_segment(self.conn, self.segment, "борис", later)[0])
        self.assertEqual(self.view(later)["who"], "борис")

    def test_owner_can_retake_and_release_but_not_a_stranger(self):
        map_edits.take_segment(self.conn, self.segment, "аня", self.now)
        self.assertTrue(map_edits.take_segment(self.conn, self.segment, "аня", self.now + 5)[0])
        self.assertFalse(map_edits.release_segment(self.conn, self.segment, "борис", self.now)[0])
        self.assertTrue(map_edits.release_segment(self.conn, self.segment, "аня", self.now)[0])
        self.assertEqual(self.view()["state"], map_edits.SEG_NEW)

    def test_done_needs_every_item_closed(self):
        ok, why = map_edits.finish_segment(self.conn, self.segment, "аня", self.now,
                                           self.items(limit="open", cameras="open"))
        self.assertFalse(ok)
        self.assertIn("лимит скорости", why)
        self.assertEqual(self.view()["state"], map_edits.SEG_NEW)
        self.assertTrue(map_edits.finish_segment(self.conn, self.segment, "аня", self.now, self.items())[0])
        view = self.view()
        self.assertEqual((view["state"], view["done_by"]), (map_edits.SEG_DONE, "аня"))

    def test_changed_geometry_resets_a_checked_segment(self):
        map_edits.finish_segment(self.conn, self.segment, "аня", self.now, self.items())
        self.assertEqual(self.view()["state"], map_edits.SEG_DONE)
        self.pieces[0]["points"] = line((41.300, 69.250), (41.3005, 69.2502), (41.301, 69.250))
        moved = map_edits.build_segments(self.pieces)[0]
        self.assertEqual(moved["key"], self.segment["key"])
        states = map_edits.segments_with_state(self.conn, [moved], self.now + 5)
        self.assertEqual(states[0]["state"], map_edits.SEG_CHANGED)
        self.assertIn("изменилась", states[0]["reason"])
        stored = self.conn.execute("SELECT state FROM work_segments").fetchone()[0]
        self.assertEqual(stored, map_edits.SEG_CHANGED, "сброс запоминается, а не только показывается")

    def test_osm_sweep_marks_checked_segments_near_the_edit(self):
        map_edits.finish_segment(self.conn, self.segment, "аня", self.now, self.items())
        self.assertEqual(map_edits.mark_changed_near(self.conn, (69.25001, 41.3005), "сверка", now=self.now), 1)
        self.assertEqual(self.view()["state"], map_edits.SEG_CHANGED)
        # Дальний участок не трогаем.
        map_edits.reopen_segment(self.conn, self.segment, "аня", self.now)
        map_edits.finish_segment(self.conn, self.segment, "аня", self.now, self.items())
        self.assertEqual(map_edits.mark_changed_near(self.conn, (69.30, 41.40), "сверка"), 0)

    def test_reopen_clears_old_answers(self):
        map_edits.set_check(self.conn, self.segment, "bus", True, "аня", self.now)
        map_edits.finish_segment(self.conn, self.segment, "аня", self.now, self.items())
        map_edits.reopen_segment(self.conn, self.segment, "борис", self.now + 5)
        view = self.view()
        self.assertEqual((view["state"], view["who"]), (map_edits.SEG_TAKEN, "борис"))
        row = map_edits.segment_rows(self.conn, [self.segment["key"]])[self.segment["key"]]
        self.assertEqual(map_edits._checks_of(row), {})

    def test_unknown_check_is_refused(self):
        self.assertFalse(map_edits.set_check(self.conn, self.segment, "взрыв", True, "аня", self.now)[0])

    def test_queue_skips_done_and_strangers_and_goes_main_roads_first(self):
        small = piece(6, "Тупик", (41.31, 69.26), (41.311, 69.26))
        big = piece(3, "Навои", (41.32, 69.27), (41.321, 69.27))
        done = piece(3, "Готово", (41.33, 69.28), (41.331, 69.28))
        theirs = piece(3, "Чужой", (41.34, 69.29), (41.341, 69.29))
        segments = map_edits.build_segments([small, big, done, theirs])
        by_name = {s["name"]: s for s in segments}
        map_edits.finish_segment(self.conn, by_name["Готово"], "аня", self.now, self.items())
        map_edits.take_segment(self.conn, by_name["Чужой"], "борис", self.now)
        states = map_edits.segments_with_state(self.conn, segments, self.now + 1)
        queue = map_edits.todo_segments(states, "аня")
        self.assertEqual([s["name"] for s in queue], ["Навои", "Тупик"])

    def test_progress_counts_done_against_the_census(self):
        for name, number in (("А", 0), ("Б", 1)):
            seg = map_edits.build_segments([piece(3, name, (41.3 + number * .01, 69.25),
                                                  (41.301 + number * .01, 69.25))])[0]
            map_edits.finish_segment(self.conn, seg, "аня", self.now, self.items(), district="Чиланзар", city="Ташкент")
        self.conn.execute("INSERT INTO work_census(tile, stamp, built, total, by_district, by_city) "
                          "VALUES('a','1',1,5,'{\"Чиланзар\": 5}','{\"Ташкент\": 5}')")
        self.assertEqual(map_edits.district_progress(self.conn, "Чиланзар"), (2, 5))
        self.assertEqual(map_edits.district_progress(self.conn, "", "Ташкент"), (2, 5),
                         "город считается по своей колонке, а не по району")
        self.assertEqual(map_edits.district_progress(self.conn, "Юнусабад"), (0, 0))


class SegmentChecklistTests(unittest.TestCase):

    def setUp(self):
        self.segment = map_edits.build_segments(
            [piece(3, "Навои", (41.300, 69.250), (41.301, 69.250))])[0]

    def lookup(self, items):
        return {item["id"]: item for item in items}

    def edit(self, kind, props, geom=None, status=1):
        return {"id": 5, "kind": kind, "status": status, "props": props,
                "geom": geom or [69.25, 41.3005]}

    def test_everything_open_on_an_empty_segment(self):
        items = map_edits.segment_checklist(self.segment, [], [], [], None, {})
        self.assertTrue(all(i["status"] == "open" for i in items))
        self.assertFalse(map_edits.checks_complete(items))

    def test_item_closes_by_data_and_by_checkbox(self):
        edits = [self.edit("lane_layout", {"fwd": [{"turns": "left", "bus": True}], "bwd": []},
                           geom=line((41.300, 69.250), (41.301, 69.250)))]
        items = self.lookup(map_edits.segment_checklist(self.segment, edits, [], [], None, {"cameras": "none"}))
        for closed in ("lanes", "arrows", "bus"):
            self.assertEqual(items[closed]["status"], "data", closed)
        self.assertEqual(items["cameras"]["status"], "none")
        self.assertEqual(items["limit"]["status"], "open")

    def test_withdrawn_edit_does_not_close_an_item(self):
        edits = [self.edit("lanes", {"lanes": 4}, status=map_edits.WITHDRAWN)]
        items = self.lookup(map_edits.segment_checklist(self.segment, edits, [], [], None, {}))
        self.assertEqual(items["lanes"]["status"], "open")

    def test_osm_data_closes_items_without_any_edit(self):
        pieces = [piece(3, "Навои", (41.300, 69.250), (41.301, 69.250), flags=map_edits.FLAG_LANES_TAGGED)]
        segment = map_edits.build_segments(pieces)[0]
        row = map_edits.TURN_BUS_CODE << 13 | 1 << 48
        points = [{"kind": 1, "flags": 0, "point": (69.25, 41.3005), "azimuth": 0, "width": 0},
                  {"kind": 6, "flags": row, "point": (69.25, 41.3009), "azimuth": 0, "width": 0},
                  {"kind": 5, "flags": 0, "point": (69.2501, 41.3002), "azimuth": 0, "width": 0}]
        items = self.lookup(map_edits.segment_checklist(
            segment, [], points, [(41.3005, 69.25005)], lambda p: 60, {}))
        for closed in ("lanes", "arrows", "bus", "signals", "crossings", "limit", "cameras"):
            self.assertEqual(items[closed]["status"], "data", closed)

    def test_far_edit_does_not_count(self):
        edits = [self.edit("maxspeed", {"limit": 60}, geom=[69.26, 41.3005])]
        items = self.lookup(map_edits.segment_checklist(self.segment, edits, [], [], None, {}))
        self.assertEqual(items["limit"]["status"], "open")

    def test_houses_along_the_segment(self):
        near = {"points": [(69.25005, 41.3004), (69.25010, 41.3004), (69.25010, 41.30045)]}
        far = {"points": [(69.26, 41.31), (69.2601, 41.31), (69.2601, 41.3101)]}
        self.assertEqual(map_edits.count_houses(self.segment, [near, far]), 1)


class LaneArrowsTests(unittest.TestCase):

    def test_arrow_row_decodes_codes_left_to_right(self):
        flags = (2 << 13) | (1 << 17) | (8 << 21) | (3 << 48)
        self.assertEqual(map_edits.arrow_row(flags), [("left", False), ("through", False), ("through;right", False)])

    def test_bus_letter_is_a_lane_flag_not_an_arrow(self):
        flags = (11 << 13) | (1 << 17) | (2 << 48)
        self.assertEqual(map_edits.arrow_row(flags), [("", True), ("through", False)])

    def test_rows_are_assigned_to_sides_by_azimuth(self):
        lane = line((41.300, 69.250), (41.302, 69.250))
        north = {"kind": 6, "flags": (1 << 13) | (1 << 48), "point": (69.25, 41.3019), "azimuth": 0}
        south = {"kind": 6, "flags": (2 << 13) | (1 << 48), "point": (69.25, 41.3001), "azimuth": 180}
        far = {"kind": 6, "flags": (3 << 13) | (1 << 48), "point": (69.27, 41.31), "azimuth": 0}
        found = map_edits.arrows_on([north, south, far], lane)
        self.assertEqual(found["fwd"], [{"turns": "through", "bus": False}])
        self.assertEqual(found["bwd"], [{"turns": "left", "bus": False}])

    def test_no_arrows_means_empty_lists_not_a_guess(self):
        self.assertEqual(map_edits.arrows_on([], line((41.3, 69.25), (41.301, 69.25))), {"fwd": [], "bwd": []})


class LayoutSpreadTests(unittest.TestCase):

    def test_neighbour_drawn_the_other_way_gets_sides_swapped(self):
        a = line((41.300, 69.250), (41.301, 69.250))
        b = line((41.302, 69.250), (41.301, 69.250))       # навстречу a
        c = line((41.302, 69.250), (41.303, 69.250))       # продолжает b с конца
        found = dict((tuple(map(tuple, p)), f) for p, f in map_edits.oriented_pieces([a, b, c], 0))
        self.assertFalse(found[tuple(a)])
        self.assertTrue(found[tuple(b)])
        self.assertFalse(found[tuple(c)], "b развёрнут, а c его продолжает: c снова по a")

    def test_mirrored_layout_swaps_forward_and_back(self):
        props = {"fwd": [{"turns": "left"}], "bwd": [{"bus": True}], "centre": "double"}
        mirrored = map_edits.mirrored_layout(props)
        self.assertEqual(mirrored["fwd"], [{"bus": True}])
        self.assertEqual(mirrored["bwd"], [{"turns": "left"}])
        self.assertEqual(mirrored["centre"], "double")

    def test_one_way_layout_keeps_only_one_side(self):
        mirrored = map_edits.mirrored_layout({"fwd": [{"turns": "through"}]})
        self.assertEqual(mirrored, {"bwd": [{"turns": "through"}]})

    def test_legacy_lanes_become_a_layout(self):
        edit = {"props": {"lanes": 5, "turns": "left|through|through|through;right|right"}}
        layout = map_edits.layout_from_legacy(edit)
        self.assertEqual((len(layout["fwd"]), len(layout["bwd"])), (3, 2))
        self.assertEqual(layout["fwd"][0], {"turns": "left"})
        one_way = map_edits.layout_from_legacy({"props": {"lanes": 3}}, oneway=True)
        self.assertEqual((len(one_way["fwd"]), "bwd" in one_way), (3, False))
        self.assertIsNone(map_edits.layout_from_legacy({"props": {}}))

    def test_new_layout_passes_server_validation(self):
        layout = map_edits.layout_from_legacy({"props": {"lanes": 4, "turns": "left|through|through|right"}})
        self.assertIsNone(map_edits.new_props_problem("lane_layout", layout, [[69.25, 41.3], [69.25, 41.301]]))

    def test_new_line_kinds_are_drawn_as_lines(self):
        for kind in ("road_attrs", "lane_layout", "street_alias"):
            drawn = map_edits.draw_of({"kind": kind, "geom": [[69.25, 41.3], [69.251, 41.3]], "props": {}})
            self.assertEqual(drawn["shape"], "line", kind)
            self.assertEqual(drawn["point"], [69.25, 41.3])


class SegmentCensusTests(unittest.TestCase):

    def test_census_counts_segments_by_district_and_recounts_on_new_file(self):
        folder = tempfile.mkdtemp()
        try:
            conn = sqlite3.connect(":memory:")
            conn.row_factory = sqlite3.Row
            map_edits.ensure_tables(conn)
            # Клетка 0,05° в окрестностях Ташкента.
            step = map_edits.TILE_DEGREES_V2
            row, column = int((41.3 + 90) / step), int((69.25 + 180) / step)
            box = (row * step - 90, column * step - 180, (row + 1) * step - 90, (column + 1) * step - 180)
            self.assertEqual(map_edits.census_tile(conn, folder, box, "1", 10.0,
                                                   places=[{"rank": 5, "name": "Район", "point": (69.25, 41.3)}]), 0)
            self.assertEqual(conn.execute("SELECT total FROM work_census").fetchone()[0], 0)
            conn.execute("DELETE FROM work_census")
            conn.execute("INSERT INTO work_census VALUES('x','1',1,0,'{}','{}')")
            done, pending = map_edits.census_window(conn, folder, (69.25, 41.3), 20.0, budget=2)
            self.assertEqual((done, pending), (0, 0), "нет файлов клетки — считать нечего")
        finally:
            shutil.rmtree(folder, ignore_errors=True)

    def test_district_is_the_nearest_named_district_else_the_city(self):
        places = [{"rank": 5, "name": "Чиланзар", "point": (69.20, 41.27)},
                  {"rank": 1, "name": "Ташкент", "point": (69.24, 41.31)}]
        self.assertEqual(map_edits.district_of((69.205, 41.272), places), ("Чиланзар", "Ташкент"))
        self.assertEqual(map_edits.district_of((70.5, 41.4), places), ("", ""),
                         "вдали от всего — без района, а не «ближайший за сто километров»")


# ---------------------------------------------------------------------------
# Этап 4 и 7: правила букв телефона, поиск мест, заплатка, подсказки
# ---------------------------------------------------------------------------

class PhoneFoldTests(unittest.TestCase):
    """fold — перенос AddressBook.fold и SearchIndex.fold: панель обязана
    отвечать «найдётся» ровно тогда, когда найдёт телефон."""

    # (запись, запись) — обязаны свестись к одному виду.
    SAME = [
        ("Oʻzbekiston", "Узбекистан"),          # oʻ — это «у»
        ("O'zbekiston", "Ўзбекистан"),
        ("Ko'kcha", "Кукча"),
        ("Ko‘kcha", "Ко'кча"),                 # «о'» кириллицей без ў
        ("Ulugʻbek", "Улуғбек"),
        ("Ulug'bek", "Улугбек"),
        ("Mustaqillik", "Мустакиллик"),
        ("Mustakillik", "MUSTAQILLIK"),
        ("Navoiy", "Навои"),                     # -iy на конце
        ("Beruniy", "Беруни"),
        ("Olimjon", "Алимджан"),                 # дж = j
        ("Khamza", "Хамза"),                     # kh = h
        ("Chilonzor", "Чиланзар"),               # o → a
        ("Toshkent", "Ташкент"),
        ("Qo‘yliq", "Куйлик"),
        ("Xorazm", "Хоразм"),
        ("Yunusobod", "Юнусабад"),
        ("Shayxontohur", "Шайхантахур"),
    ]

    def test_spellings_fold_to_one_form(self):
        for one, other in self.SAME:
            with self.subTest(one=one, other=other):
                self.assertEqual(map_edits.fold(one), map_edits.fold(other))

    def test_known_values(self):
        for text, expected in (("Oʻzbekiston", "uzbekistan"), ("Мустакиллик", "mustakillik"),
                               ("Navoiy ko'chasi", "navai kuchasi"), ("Алимджан", "alimjan"),
                               ("ёлка", "yalka"), ("12-А/3", "12 a 3"), ("", "")):
            with self.subTest(text=text):
                self.assertEqual(map_edits.fold(text), expected)

    def test_oʻ_without_apostrophe_is_a_second_variant(self):
        # «Kokcha» набрана без апострофа: «о» — это «о», а не «у».
        self.assertEqual(map_edits.fold("Ko'kcha", uzbek_u=False), map_edits.fold("Kokcha"))
        self.assertNotEqual(map_edits.fold("Ko'kcha"), map_edits.fold("Kokcha"))
        self.assertTrue(map_edits.matches("Kokcha", "Ko'kcha"))
        self.assertTrue(map_edits.matches("Кукча", "Ko'kcha"))

    def test_yo_is_found_through_ye(self):
        # «ё» у телефона — «yo» → «ya»; русский пишет «Бунедкор» без точек.
        self.assertTrue(map_edits.matches("Ермат", "Ёрмат"))
        self.assertTrue(map_edits.matches("Ёрмат", "Ёрмат"))

    def test_street_type_words_do_not_decide(self):
        self.assertTrue(map_edits.matches("улица Навои", "Alisher Navoiy ko'chasi"))
        self.assertTrue(map_edits.matches("Navoiy", "улица Навои"))
        self.assertFalse(map_edits.matches("улица", "улица Навои"), "из одних слов типа улицы — не запрос")

    def test_every_query_word_must_start_a_name_word(self):
        self.assertTrue(map_edits.matches("алишер нав", "Alisher Navoiy ko'chasi"))
        self.assertFalse(map_edits.matches("алишер бунёдкор", "Alisher Navoiy ko'chasi"))
        self.assertFalse(map_edits.matches("", "Навои"))

    def test_house_numbers(self):
        self.assertEqual(map_edits.house_key("12А"), map_edits.house_key("12a"))
        self.assertEqual(map_edits.house_key("12/1"), map_edits.house_key("12-1"))
        self.assertNotEqual(map_edits.house_key("12"), map_edits.house_key("12а"))
        self.assertEqual(map_edits.split_query("Навои 12А"), ("Навои", "12a"))
        self.assertEqual(map_edits.split_query("Навои"), ("Навои", ""))


class SearchFilesTests(unittest.TestCase):
    """Файлы клеток `a` и `v`: дома, входы и места в рамке, поиск мест."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)
        with open(os.path.join(self.dir, "road2_262_498_a.json"), "w", encoding="utf-8") as handle:
            json.dump({"version": 1, "streets": [
                {"n": "Alisher Navoiy ko'chasi", "h": ["5", "7А"], "p": [4130000, 6925000, 50, 40],
                 "e": [[1, 4130060, 6925050]]},
                {"n": "Бунёдкор", "h": ["1"], "p": [4131000, 6926000]}]}, handle)
        with open(os.path.join(self.dir, "road2_262_498_v.json"), "w", encoding="utf-8") as handle:
            json.dump({"version": 1, "venues": [
                [8, "Аптека Нур", 4130500, 6925500, ["Nur dorixonasi"], ["Здоровье"]],
                [1, "", 4130600, 6925600],
                [15, "Юнусабад", 4130700, 6925700]]}, handle)

    def test_houses_in_box_carry_the_entrance(self):
        found = map_edits.houses_in_box(self.dir, 41.29, 69.24, 41.32, 69.26)
        self.assertEqual({(h["street"], h["house"]) for h in found},
                         {("Alisher Navoiy ko'chasi", "5"), ("Alisher Navoiy ko'chasi", "7А"), ("Бунёдкор", "1")})
        seven = [h for h in found if h["house"] == "7А"][0]
        self.assertAlmostEqual(seven["entrance"][0], 41.3006, places=4)
        self.assertNotIn("entrance", [h for h in found if h["house"] == "5"][0])

    def test_box_outside_the_cell_finds_nothing(self):
        self.assertEqual(map_edits.houses_in_box(self.dir, 40.0, 66.0, 40.1, 66.1), [])

    def test_venues_in_box_have_a_ref_and_skip_places(self):
        venues = map_edits.venues_in_box(self.dir, 41.29, 69.24, 41.32, 69.26)
        self.assertEqual([v["kind"] for v in venues], [8, 1])
        self.assertEqual(venues[0]["ref"], "8:4130500:6925500")
        self.assertEqual(venues[0]["ref"], map_edits.venue_ref(8, 41.305, 69.255))
        self.assertEqual(venues[0]["kindName"], "Аптека")

    def test_venue_search_by_name_other_and_old_names(self):
        by = {text: map_edits.search_venues(self.dir, text) for text in ("аптека нур", "dorixona", "здоровье", "банкомат")}
        self.assertEqual(by["аптека нур"][0]["by"], "name")
        self.assertEqual(by["dorixona"][0]["by"], "alt")
        self.assertEqual(by["здоровье"][0]["by"], "old")
        self.assertEqual(by["банкомат"], [])

    def test_own_accepted_addresses_are_found_before_the_build(self):
        extra = [{"street": "Новая улица", "house": "3", "lat": 41.3, "lon": 69.25}]
        found = map_edits.search_addresses(self.dir, "новая 3", extra=extra)
        self.assertEqual([(i["street"], i["house"], i.get("own")) for i in found], [("Новая улица", "3", True)])

    def test_probe_says_whether_the_phone_would_find_it(self):
        ok = map_edits.probe_address(self.dir, "Навои 7а", "Alisher Navoiy ko'chasi", "7А")
        self.assertTrue(ok["found"])
        self.assertFalse(map_edits.probe_address(self.dir, "Бунёдкор 7", "Alisher Navoiy ko'chasi", "7А")["found"])
        self.assertFalse(map_edits.probe_address(self.dir, "Навои 9", "Alisher Navoiy ko'chasi", "7А")["found"])

    def test_streets_near_a_point(self):
        roads = [(6, 0, [(69.2500, 41.3000), (69.2500, 41.3010)], "Navoiy")]
        tile = {"version": 2, "roads": [[6, 0, [4130000, 6925000, 1000, 0], "Navoiy"]]}
        with open(os.path.join(self.dir, "road2_2626_4985_s.json"), "w", encoding="utf-8") as handle:
            json.dump(tile, handle)
        names = [item["name"] for item in map_edits.streets_near(self.dir, (69.2500, 41.3005))]
        self.assertEqual(names[0], "Navoiy")
        self.assertIn("Alisher Navoiy ko'chasi", names, "улицы соседних домов тоже предлагаются")
        self.assertEqual(roads[0][3], "Navoiy")


class SearchPatchTests(unittest.TestCase):
    """Заплатка поиска: что входит, что выходит, чего в ней нет никогда."""

    def setUp(self):
        self.conn = sqlite3.connect(":memory:")
        self.conn.row_factory = sqlite3.Row
        map_edits.ensure_tables(self.conn)

    def tearDown(self):
        self.conn.close()

    def add(self, kind, props, geom=(69.25, 41.30), status=map_edits.ACCEPTED, anchor=None, author="модератор"):
        return map_edits.create(self.conn, kind, list(geom), list(geom), anchor=anchor, props=props,
                                note="секретная заметка", author=author, status=status)

    def test_accepted_edits_go_in_and_drafts_do_not(self):
        self.add("address", {"street": "Навои", "number": "12А", "entrance": [41.3001, 69.2501]})
        self.add("address", {"street": "Черновик", "number": "1"}, status=map_edits.DRAFT)
        self.add("venue", {"op": "add", "kind": 8, "name": "Аптека", "alts": ["Dorixona"], "olds": []},
                 geom=(69.26, 41.31))
        self.add("street_alias", {"street": "Навои", "alias": "Алишер Навои", "old": True},
                 geom=[(69.25, 41.30), (69.251, 41.30)])
        payload = map_edits.search_patch_payload(self.conn, 3, now=0)
        self.assertEqual(payload["version"], 3)
        self.assertEqual(payload["houses"], [{"street": "Навои", "number": "12А", "lat": 41.3, "lon": 69.25,
                                              "entrance": [41.3001, 69.2501]}])
        venue = payload["venues"][0]
        self.assertEqual((venue["op"], venue["kind"], venue["name"], venue["alts"]), ("add", 8, "Аптека", ["Dorixona"]))
        self.assertEqual(venue["ref"], map_edits.venue_ref(8, 41.31, 69.26), "ref нового места считается так же, как у сборки")
        self.assertEqual(payload["aliases"], [{"street": "Навои", "alias": "Алишер Навои", "old": True}])
        self.assertIsNone(map_edits.search_patch_problem(payload, expect_version=3))

    def test_published_edits_leave_the_patch(self):
        edit = self.add("address", {"street": "Навои", "number": "1"})
        self.assertEqual(len(map_edits.search_patch_payload(self.conn, 1)["houses"]), 1)
        self.conn.execute("UPDATE map_edits SET status = ? WHERE id = ?", (map_edits.PUBLISHED, edit))
        self.assertEqual(map_edits.search_patch_payload(self.conn, 2)["houses"], [],
                         "правка уже в опубликованной карте — заплатка её не возит")

    def test_withdrawn_edit_leaves_the_patch(self):
        edit = self.add("address", {"street": "Навои", "number": "1"})
        self.assertTrue(map_edits.withdraw(self.conn, edit, 1))
        self.assertEqual(map_edits.search_patch_payload(self.conn, 2)["houses"], [])

    def test_road_rename_becomes_an_alias_of_the_old_name(self):
        self.add("name", {"name": "Новое имя"}, geom=[(69.25, 41.30), (69.251, 41.30)],
                 anchor={"cls": 6, "name": "Старое имя", "bearing": 90})
        self.add("road_attrs", {"name": "Старое имя"}, geom=[(69.25, 41.30), (69.251, 41.30)],
                 anchor={"cls": 6, "name": "Старое имя", "bearing": 90})
        aliases = map_edits.search_patch_payload(self.conn, 1)["aliases"]
        self.assertEqual(aliases, [{"street": "Старое имя", "alias": "Новое имя", "old": False}])

    def test_no_author_note_or_device_leaks_out(self):
        self.add("address", {"street": "Навои", "number": "1"}, author="zafar.povlonboev")
        self.add("venue", {"op": "rename", "ref": "8:1:2", "name": "Х"}, author="zafar.povlonboev")
        text = map_edits.canonical_patch(map_edits.search_patch_payload(self.conn, 1))
        for forbidden in ("zafar", "секретная", "author", "note", "device", "created"):
            self.assertNotIn(forbidden, text)

    def test_problems_before_signing(self):
        base = map_edits.search_patch_payload(self.conn, 2, now=0)
        self.assertIsNone(map_edits.search_patch_problem(base, expect_version=2))
        self.assertIn("ждали 5", map_edits.search_patch_problem(base, expect_version=5))
        bad = dict(base, houses=[{"street": "Х", "number": "1", "lat": 10.0, "lon": 10.0}])
        self.assertIn("вне Узбекистана", map_edits.search_patch_problem(bad))
        leak = dict(base, houses=[{"street": "Х", "number": "1", "lat": 41.3, "lon": 69.2, "author": "я"}])
        self.assertIn("запретное", map_edits.search_patch_problem(leak))
        self.assertIn("лишние", map_edits.search_patch_problem(dict(base, token="x")))
        self.assertIsNotNone(map_edits.search_patch_problem(dict(base, venues=[{"op": "teleport", "lat": 41.3, "lon": 69.2}])))
        self.assertIsNotNone(map_edits.search_patch_problem(dict(base, version=0)))
        many = dict(base, aliases=[{"street": "а", "alias": "б", "old": False}] * 2001)
        self.assertIn("предел", map_edits.search_patch_problem(many))

    def test_pending_lines_show_added_and_gone(self):
        first = self.add("address", {"street": "Навои", "number": "1"})
        self.assertEqual(map_edits.search_patch_pending(self.conn, None), ["адрес: Навои 1"])
        published = map_edits.search_patch_ids(self.conn)
        self.assertEqual(map_edits.search_patch_pending(self.conn, published), [], "всё уже опубликовано")
        self.add("venue", {"op": "remove", "ref": "8:1:2"})
        self.assertEqual(len(map_edits.search_patch_pending(self.conn, published)), 1)
        self.conn.execute("UPDATE map_edits SET status = ? WHERE id = ?", (map_edits.PUBLISHED, first))
        lines = map_edits.search_patch_pending(self.conn, published)
        self.assertTrue(any("убрать из заплатки" in line for line in lines), lines)

    def test_edit_after_publication_is_pending_again(self):
        edit = self.add("address", {"street": "Навои", "number": "1"})
        published = map_edits.search_patch_ids(self.conn)
        map_edits.update(self.conn, edit, 1, status=map_edits.ACCEPTED, geom=[69.25, 41.30], raw=[69.25, 41.30],
                         props={"street": "Навои", "number": "2"}, note="")
        self.assertEqual(map_edits.search_patch_pending(self.conn, published)[0], "адрес: Навои 2")

    def cli(self, *argv):
        with contextlib.redirect_stdout(io.StringIO()):
            return map_edits._patch_cli(["x", *argv])

    def test_check_cli_refuses_a_bad_file_and_writes_canonical(self):
        folder = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, folder, True)
        payload = map_edits.search_patch_payload(self.conn, 4, now=0)
        raw = os.path.join(folder, "raw")
        with open(raw, "w", encoding="utf-8") as handle:
            handle.write("шум от ssh\n" + json.dumps(payload) + "\n")
        out = os.path.join(folder, "out")
        self.assertEqual(self.cli("--check-search-patch", raw, "--expect-version", "4", "--canonical", out), 0)
        with open(out, encoding="utf-8") as handle:
            self.assertEqual(json.loads(handle.read()), payload)
        self.assertEqual(self.cli("--check-search-patch", raw, "--expect-version", "9", "--canonical", out), 1)

    def test_check_cli_wants_a_newer_version_than_published(self):
        import base64
        folder = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, folder, True)
        payload = map_edits.search_patch_payload(self.conn, 4, now=0)
        raw = os.path.join(folder, "raw")
        with open(raw, "w", encoding="utf-8") as handle:
            handle.write(json.dumps(payload))
        prev = os.path.join(folder, "prev")
        with open(prev, "w", encoding="utf-8") as handle:
            json.dump({"payload": base64.b64encode(json.dumps({"version": 4}).encode()).decode(), "sig": "x"}, handle)
        self.assertEqual(self.cli("--check-search-patch", raw, "--expect-version", "4", "--prev", prev), 1)


class HintTests(unittest.TestCase):
    """Подсказки по трекам: движения, плотность, отказы, очередь «адреса нет»."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)
        self.conn = sqlite3.connect(":memory:")
        self.conn.row_factory = sqlite3.Row
        map_edits.ensure_tables(self.conn)
        self.moves = os.path.join(self.dir, "movements.json")
        with open(self.moves, "w", encoding="utf-8") as handle:
            json.dump({"v": 1, "nodes": [{"node": 10, "at": [41.3, 69.25], "flow": 40, "moves": [
                {"from": 1, "to": 2, "kind": "left", "in": 90, "out": 0, "count": 0, "pieces": 0}]}],
                "hints": [{"kind": "uturn", "node": 11, "at": [41.31, 69.26], "count": 12, "flow": 30},
                          {"kind": "no_left", "node": 10, "from": 1, "to": 2, "at": [41.3, 69.25], "flow": 40},
                          {"kind": "mystery", "node": 5, "at": [41.3, 69.2]}]}, handle)
        self.dens = os.path.join(self.dir, "density_hints.json")
        with open(self.dens, "w", encoding="utf-8") as handle:
            json.dump({"hints": [
                {"kind": "shifted", "at": [41.3, 69.25], "line": [[41.3, 69.25], [41.3, 69.2502]], "length_m": 60,
                 "pieces": 20, "offset_m": 5.5, "road_line": [[41.3003, 69.25], [41.3003, 69.2502]], "road_class": 6},
                {"kind": "no_road", "at": [41.32, 69.27], "line": [[41.32, 69.27], [41.32, 69.272]], "length_m": 80, "pieces": 14},
                {"kind": "no_traffic", "at": [41.33, 69.28], "line": [[41.33, 69.28], [41.33, 69.281]], "length_m": 45,
                 "pieces": 9, "road_class": 5}]}, handle)

    def tearDown(self):
        self.conn.close()

    def test_movement_hints_are_read_with_bearings(self):
        found = {item["kind"]: item for item in map_edits.movement_hints(self.moves, {})}
        self.assertEqual(set(found), {"uturn", "no_left"}, "неизвестный вид пропускается")
        self.assertEqual(found["uturn"]["point"], [69.26, 41.31])
        self.assertIn("12 раз", found["uturn"]["text"])
        self.assertEqual((found["no_left"]["from_bearing"], found["no_left"]["to_bearing"]), (90, 0))
        self.assertIn("40", found["no_left"]["text"])

    def test_rejected_hint_never_returns(self):
        map_edits.decide_hint(self.conn, "uturn:11", "uturn", "rejected", author="я")
        decided = map_edits.decided_hints(self.conn)
        kinds = [item["kind"] for item in map_edits.movement_hints(self.moves, decided)]
        self.assertEqual(kinds, ["no_left"])
        map_edits.decide_hint(self.conn, "no_left:10:1:2", "no_left", "rejected")
        self.assertEqual(map_edits.movement_hints(self.moves, map_edits.decided_hints(self.conn)), [])

    def test_hint_disappears_when_an_edit_stands_beside_it(self):
        edit = {"kind": "u_turn", "status": map_edits.ACCEPTED, "geom": [69.26005, 41.31005]}
        kinds = [item["kind"] for item in map_edits.movement_hints(self.moves, {}, [edit])]
        self.assertEqual(kinds, ["no_left"])
        withdrawn = dict(edit, status=map_edits.WITHDRAWN)
        self.assertEqual(len(map_edits.movement_hints(self.moves, {}, [withdrawn])), 2)

    def test_box_filter(self):
        box = (41.305, 69.255, 41.315, 69.265)
        self.assertEqual([i["kind"] for i in map_edits.movement_hints(self.moves, {}, (), box)], ["uturn"])

    def test_decide_validates(self):
        for args in (("x", "ghost", "rejected"), ("x", "uturn", "maybe"), ("", "uturn", "rejected"),
                     ("k" * 201, "uturn", "rejected")):
            with self.assertRaises(ValueError):
                map_edits.decide_hint(self.conn, *args)

    def test_density_hints_and_rejection(self):
        found = {item["kind"]: item for item in map_edits.density_hints(self.dens, {})}
        self.assertEqual(set(found), {"shifted", "no_road", "no_traffic"})
        shifted = found["shifted"]
        self.assertEqual(shifted["line"][0], [69.25, 41.3], "линия отдаётся как [lon, lat]")
        self.assertEqual(shifted["offset_m"], 5.5)
        self.assertIn("5.5", shifted["text"])
        map_edits.decide_hint(self.conn, shifted["key"], "shifted", "rejected")
        left = [i["kind"] for i in map_edits.density_hints(self.dens, map_edits.decided_hints(self.conn))]
        self.assertEqual(left, ["no_road", "no_traffic"])

    def test_missing_or_broken_hint_files_are_empty(self):
        self.assertEqual(map_edits.movement_hints(os.path.join(self.dir, "нет.json"), {}), [])
        with open(os.path.join(self.dir, "bad.json"), "w") as handle:
            handle.write("{не json")
        self.assertEqual(map_edits.density_hints(os.path.join(self.dir, "bad.json"), {}), [])

    def test_density_cells_from_tiles(self):
        x, y = map_edits.slippy_tile(41.3, 69.25)
        folder = os.path.join(self.dir, "density")
        os.makedirs(folder)
        with open(os.path.join(folder, f"{x}_{y}.json"), "w", encoding="utf-8") as handle:
            json.dump({"v": 1, "z": 15, "x": x, "y": y, "cell": {"m": 2, "dlat": 0.00002, "dlon": 0.000024},
                       "base": [2065000, 2885000], "cells": [[0, 0, 12], [1, 0, 7]]}, handle)
        wide = map_edits.density_cells(folder, 41.0, 69.0, 41.6, 69.6)
        self.assertGreater(wide[2], 0, "рамка шире предела плиток: часть пропущена, и об этом сказано")
        cells, meters, skipped = map_edits.density_cells(folder, 41.29, 69.24, 41.31, 69.26)
        self.assertEqual(meters, 2)
        self.assertEqual(skipped, 0)
        self.assertEqual(sorted(c[2] for c in cells), [7, 12])
        self.assertAlmostEqual(cells[0][0], (2065000 + 0.5) * 0.00002, places=5)
        self.assertEqual(map_edits.density_cells(os.path.join(self.dir, "нет"), 41, 69, 42, 70), ([], 0, 0))

    def test_miss_queue_groups_by_normalised_text_and_city(self):
        self.conn.execute("CREATE TABLE search_misses(q TEXT, q_key TEXT, cell TEXT, day TEXT, count INTEGER)")
        today = "2026-12-14"
        rows = [("Навои 12", "навои 12", "262_498", today, 3), ("Navoiy 12", "navoiy 12", "262_498", "2026-12-13", 2),
                ("Навои 12", "навои 12", "260_490", today, 1), ("Хамза", "хамза", "262_498", today, 1),
                ("Старое", "старое", "262_498", "2026-01-01", 9)]
        self.conn.executemany("INSERT INTO search_misses VALUES(?,?,?,?,?)", rows)
        now = 1_797_000_000    # середина декабря 2026
        queue = map_edits.miss_queue(self.conn, now, {})
        self.assertEqual([(g["text"], g["cell"], g["count"], g["days"]) for g in queue],
                         [("Навои 12", "262_498", 5, 2), ("Навои 12", "260_490", 1, 1), ("Хамза", "262_498", 1, 1)])
        self.assertEqual(queue[0]["street"], "Навои")
        self.assertEqual(queue[0]["number"], "12")
        self.assertNotIn("Старое", [g["text"] for g in queue], "старше 90 дней — не показываем")
        self.assertEqual(len([g for g in queue if g["text"] == "Навои 12"]), 2, "две клетки — две группы")
        map_edits.decide_hint(self.conn, queue[0]["key"], "miss", "not_address")
        again = map_edits.miss_queue(self.conn, now, map_edits.decided_hints(self.conn))
        self.assertNotIn(queue[0]["key"], [g["key"] for g in again])
        inside = map_edits.miss_queue(self.conn, now, {}, box=(41.2, 69.1, 41.4, 69.4))
        self.assertTrue(all(g["cell"] == "262_498" for g in inside), "рамка отсекает чужие города")

    def test_miss_queue_without_the_table_is_empty(self):
        self.assertEqual(map_edits.miss_queue(self.conn, 1_797_000_000, {}), [])


class SegmentHintItemTests(unittest.TestCase):
    """Пункт «подсказки по трекам разобраны» в чек-листе участка."""

    SEGMENT = {"lines": [[(69.25, 41.30), (69.252, 41.30)]], "pieces": [], "middle": (69.251, 41.30)}

    def checklist(self, hints):
        return map_edits.segment_checklist(self.SEGMENT, [], [], [], None, {}, hints=hints)

    def test_no_hints_no_item(self):
        self.assertNotIn("hints", [i["id"] for i in self.checklist(None)])
        self.assertNotIn("hints", [i["id"] for i in self.checklist({"open": 0, "done": 0})])

    def test_open_hints_keep_the_item_open(self):
        item = [i for i in self.checklist({"open": 2, "done": 1}) if i["id"] == "hints"][0]
        self.assertEqual(item["status"], "open")
        self.assertIn("2", item["why"])
        self.assertFalse(map_edits.checks_complete(self.checklist({"open": 2, "done": 1})))

    def test_resolved_hints_close_the_item_by_data(self):
        item = [i for i in self.checklist({"open": 0, "done": 3}) if i["id"] == "hints"][0]
        self.assertEqual(item["status"], "data")

    def test_here_nothing_closes_the_open_item(self):
        items = map_edits.segment_checklist(self.SEGMENT, [], [], [], None, {"hints": "none"}, hints={"open": 1, "done": 0})
        self.assertEqual([i for i in items if i["id"] == "hints"][0]["status"], "none")
        self.assertIn("hints", map_edits.CHECK_IDS)

    def test_hints_near_the_segment_only(self):
        near = {"key": "a", "point": [69.251, 41.30003]}
        far = {"key": "b", "point": [69.30, 41.40]}
        self.assertEqual(map_edits.hints_near_segment(self.SEGMENT, [near, far]), [near])


class DensityAnswerTests(unittest.TestCase):
    """Подсказка по плотности гаснет, когда рядом стоит ответная правка модератора."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)
        self.path = os.path.join(self.dir, "density_hints.json")
        with open(self.path, "w", encoding="utf-8") as handle:
            json.dump({"hints": [
                {"kind": "no_road", "at": [41.3238, 69.2658], "line": [[41.3238, 69.2655], [41.3238, 69.2661]], "length_m": 75, "pieces": 14},
                {"kind": "no_traffic", "at": [41.3252, 69.2650], "line": [[41.32515, 69.2650], [41.32525, 69.2650]], "length_m": 45, "pieces": 9},
                {"kind": "shifted", "at": [41.3247, 69.2648], "line": [[41.3246, 69.26485], [41.3248, 69.26485]], "length_m": 22, "pieces": 20, "offset_m": 6}]}, handle)

    def kinds(self, edits):
        return [h["kind"] for h in map_edits.density_hints(self.path, {}, None, edits)]

    def edit(self, kind, geom, props=None, status=map_edits.ACCEPTED):
        return {"kind": kind, "geom": geom, "props": props or {}, "status": status}

    def test_no_answer_keeps_all_three(self):
        self.assertEqual(self.kinds([]), ["no_road", "no_traffic", "shifted"])

    def test_drawn_road_along_the_corridor_answers_no_road(self):
        drawn = self.edit("geometry", [[69.2655, 41.3238], [69.2661, 41.3238]])
        self.assertEqual(self.kinds([drawn]), ["no_traffic", "shifted"])

    def test_redrawn_road_answers_shifted(self):
        redrawn = self.edit("geometry", [[69.26485, 41.3245], [69.26485, 41.3249]])
        self.assertEqual(self.kinds([redrawn]), ["no_road", "no_traffic"])

    def test_removed_road_or_a_barrier_answers_no_traffic(self):
        removed = self.edit("remove", [[69.2650, 41.3251], [69.2650, 41.3253]])
        self.assertEqual(self.kinds([removed]), ["no_road", "shifted"])
        barrier = self.edit("point", [69.2650, 41.3252], {"point": 7})
        self.assertEqual(self.kinds([barrier]), ["no_road", "shifted"])
        light = self.edit("point", [69.2650, 41.3252], {"point": 1})
        self.assertIn("no_traffic", self.kinds([light]), "светофор — не ответ на «проезда нет»")

    def test_withdrawn_answer_brings_the_hint_back(self):
        drawn = self.edit("geometry", [[69.2655, 41.3238], [69.2661, 41.3238]], status=map_edits.WITHDRAWN)
        self.assertEqual(self.kinds([drawn]), ["no_road", "no_traffic", "shifted"])

    def test_far_edit_does_not_answer(self):
        far = self.edit("geometry", [[69.30, 41.40], [69.301, 41.40]])
        self.assertEqual(self.kinds([far]), ["no_road", "no_traffic", "shifted"])


class LaneConflictQueueTests(unittest.TestCase):
    """Споры «разметка ≠ стрелки» из сборки — в очередь с предложением."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)
        with open(os.path.join(self.dir, "lane_conflicts.json"), "w", encoding="utf-8") as handle:
            json.dump({"version": 1, "spots": [
                {"at": [41.31, 69.28], "marked": 3, "turns_count": 5, "width": 16.0, "bearing": 90,
                 "turns": [2, 1, 1, 1, 3]},
                {"at": [41.32, 69.29], "marked": 5, "turns_count": 3, "width": 10.0, "bearing": 0,
                 "turns": [2, 1, 3]},
                {"at": [45.0, 60.0], "marked": 2, "turns_count": 3, "width": 9.0}]}, handle)

    def queue(self, reviewed=None, edits=()):
        return map_edits.lane_conflict_queue(self.dir, 41.0, 69.0, 42.0, 70.0,
                                             reviewed=reviewed or {}, edits=list(edits))

    def test_suggestion_follows_the_drawn_width(self):
        rows = self.queue()
        self.assertEqual([(r["marked"], r["turns_count"], r["suggest"]) for r in rows], [(3, 5, 5), (5, 3, 3)])
        self.assertEqual(rows[0]["turns"], ["налево", "прямо", "прямо", "прямо", "направо"])

    def test_answered_and_already_edited_spots_leave_the_queue(self):
        reviewed = {map_edits.conflict_key(69.28, 41.31): "ok"}
        edit = {"kind": "lane_layout", "status": map_edits.ACCEPTED, "geom": [[69.2901, 41.3201], [69.2903, 41.3201]]}
        self.assertEqual(self.queue(reviewed, [edit]), [])

    def test_no_file_no_queue(self):
        self.assertEqual(map_edits.lane_conflict_queue(os.path.join(self.dir, "нет"), 41, 69, 42, 70, {}, []), [])


class HintStrengthTests(unittest.TestCase):
    """Надёжность подсказки — по её числу; пачкой — только точечные виды."""

    def test_grades(self):
        grade = map_edits.hint_strength
        self.assertEqual(grade({"kind": "uturn", "count": 25}), "strong")
        self.assertEqual(grade({"kind": "uturn", "count": 9}), "medium")
        self.assertEqual(grade({"kind": "no_left", "flow": 50}), "weak")
        self.assertEqual(grade({"kind": "no_traffic", "length_m": 900}), "weak", "убрать дорогу — только глазами")
        self.assertEqual(map_edits.BULK_HINT_KINDS, ("uturn", "no_left"))
