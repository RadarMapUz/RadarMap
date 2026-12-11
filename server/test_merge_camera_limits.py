#!/usr/bin/env python3
"""Тесты слияния скоростей камер (merge_camera_limits.py).

Запуск:
    cd server && python3 -m unittest test_merge_camera_limits -v
"""
import unittest

import merge_camera_limits as mcl


def _cam(cid=1, lat=41.3000, lon=69.2500, axis=90, direction=None,
         cls="primary", bridge=None, needs_review=None, speed_limit=None):
    c = {
        "id": cid,
        "region": "Toshkent shahar",
        "city": "Yunusobod tumani",
        "location": "Тестовая улица",
        "lat": lat,
        "lon": lon,
        "type": "Стационар радар",
    }
    if axis is not None:
        c["axis"] = axis
    if direction is not None:
        c["dir"] = direction
    if cls is not None:
        c["cls"] = cls
    if bridge is not None:
        c["bridge"] = bridge
    if needs_review is not None:
        c["needsReview"] = needs_review
    if speed_limit is not None:
        c["speedLimit"] = speed_limit
    return c


def _src_raw(lat, lon, speed, o16=0, az=90):
    return {
        "latitude": lat,
        "longitude": lon,
        "speed_limit_kmh": speed,
        "raw_fields": {"offset_16_u8": o16, "offset_20_u16": az},
    }


def _d_lon(meters_east, lat=41.3):
    import math
    return meters_east / (111320.0 * math.cos(math.radians(lat)))


def _d_lat(meters_north):
    return meters_north / 111320.0


class TestReadSource(unittest.TestCase):
    def test_filters_ambushes_and_illegal_speeds(self):
        doc = {
            "radars": [
                _src_raw(41.30, 69.25, 60, o16=0, az=90),     # ok: стационарный радар
                _src_raw(41.30, 69.25, 70, o16=5, az=270),    # ok: перекрёсток
                _src_raw(41.30, 69.25, 100, o16=12, az=180),  # ok: интеллектуал
                _src_raw(41.30, 69.25, 60, o16=200, az=90),   # мусор: мобильная засада
                _src_raw(41.30, 69.25, 60, o16=7, az=90),     # мусор: пост
                _src_raw(41.30, 69.25, 110, o16=0, az=90),    # мусор: 110 в РУз нет
                _src_raw(41.30, 69.25, 15, o16=0, az=90),     # мусор: ниже 30
                _src_raw(55.75, 37.61, 60, o16=0, az=90),     # вне Узбекистана
            ]
        }
        records, stats = mcl.read_source(doc)
        self.assertEqual(len(records), 3)
        self.assertEqual([r["speed"] for r in records], [60, 70, 100])
        self.assertEqual(stats["dropped_non_stationary"], 2)
        self.assertEqual(stats["dropped_invalid_speed"], 2)
        self.assertEqual(stats["dropped_out_of_bounds"], 1)

    def test_accepts_plain_list_without_raw_fields(self):
        rows = [{"latitude": 41.30, "longitude": 69.25, "speed_limit_kmh": 60}]
        records, stats = mcl.read_source(rows)
        self.assertEqual(len(records), 1)
        self.assertIsNone(records[0]["azimuth"])
        self.assertEqual(stats["accepted"], 1)


class TestCorridorAndDirectionMatching(unittest.TestCase):
    def test_matches_along_road_up_to_75m_and_rejects_parallel_street(self):
        # Дорога строго с запада на восток (axis=90).
        cam = _cam(cid=1, lat=41.3000, lon=69.2500, axis=90)
        # Кандидат в 60 м вдоль дороги, 5 м сбоку — наша дорога.
        along_rec = _src_raw(41.3000 + _d_lat(5), 69.2500 + _d_lon(60), 70, az=90)
        # Кандидат на параллельной улице в 45 м севернее — НЕ наша дорога.
        parallel_rec = _src_raw(41.3000 + _d_lat(45), 69.2500, 60, az=90)

        recs_along, _ = mcl.read_source([along_rec])
        res, _ = mcl.merge_limits([cam], recs_along)
        self.assertEqual(res[0].get("speedLimit"), 70)

        recs_par, _ = mcl.read_source([parallel_rec])
        res_par, _ = mcl.merge_limits([cam], recs_par)
        self.assertNotIn("speedLimit", res_par[0])

    def test_highway_and_bridge_reject_perpendicular_cross_road(self):
        # Трасса на эстакаде (axis=90): под ней в 15 м перпендикулярная улица 60 (az=0).
        highway_cam = _cam(cid=1, axis=90, cls="trunk")
        bridge_cam = _cam(cid=2, axis=90, cls="primary", bridge=True)
        cross = _src_raw(41.3000 + _d_lat(15), 69.2500, 60, o16=5, az=0)
        recs, _ = mcl.read_source([cross])

        res, _ = mcl.merge_limits([highway_cam, bridge_cam], recs)
        self.assertNotIn("speedLimit", res[0])
        self.assertNotIn("speedLimit", res[1])

    def test_city_intersection_fallback_within_30m(self):
        # Обычный городской перекрёсток (не мост и не трасса): поперечный радар в 20 м.
        city_cam = _cam(cid=1, axis=90, cls="secondary")
        cross = _src_raw(41.3000 + _d_lat(20), 69.2500, 60, o16=5, az=0)
        recs, _ = mcl.read_source([cross])

        res, report = mcl.merge_limits([city_cam], recs)
        self.assertEqual(res[0].get("speedLimit"), 60)
        self.assertEqual(report["modes"].get("intersection"), 1)

    def test_direction_resolves_conflict_while_undirected_conflict_is_skipped(self):
        # Граница села: на восток (az=90) 70, на запад (az=270) 60.
        cam_east = _cam(cid=1, axis=90, direction=90)
        cam_undir = _cam(cid=2, axis=90, direction=None)
        recs, _ = mcl.read_source([
            _src_raw(41.3000, 69.2500 + _d_lon(10), 70, az=90),
            _src_raw(41.3000, 69.2500 - _d_lon(10), 60, az=270),
        ])
        res, report = mcl.merge_limits([cam_east, cam_undir], recs)
        self.assertEqual(res[0].get("speedLimit"), 70)
        self.assertNotIn("speedLimit", res[1])
        self.assertEqual(len(report["conflicts"]), 1)

    def test_needs_review_and_footway_do_not_stretch_to_75m(self):
        # Профиль ненадёжный — кандидат в 55 м не должен приклеиваться.
        nr_cam = _cam(cid=1, axis=90, needs_review=True)
        fw_cam = _cam(cid=2, axis=90, cls="footway")
        far = _src_raw(41.3000, 69.2500 + _d_lon(55), 60, az=90)
        recs, _ = mcl.read_source([far])
        res, _ = mcl.merge_limits([nr_cam, fw_cam], recs)
        self.assertNotIn("speedLimit", res[0])
        self.assertNotIn("speedLimit", res[1])

    def test_bridge_tight_lateral_rejects_adjacent_ramp(self):
        bridge_cam = _cam(cid=1, axis=90, bridge=True)
        ramp = _src_raw(41.3000 + _d_lat(25), 69.2500 + _d_lon(10), 60, az=90)
        recs, _ = mcl.read_source([ramp])
        res, _ = mcl.merge_limits([bridge_cam], recs)
        self.assertNotIn("speedLimit", res[0])


class TestSafetyProtectionsAndVerify(unittest.TestCase):
    def test_protects_osm_below_60_school_zones(self):
        cam = _cam(cid=1, lat=41.3000, lon=69.2500, axis=90)
        recs, _ = mcl.read_source([_src_raw(41.3000, 69.2500, 60, az=90)])
        osm = mcl.OsmLimitGrid([[50, 3, [41.3000, 69.2400, 41.3000, 69.2600]]])

        res, report = mcl.merge_limits([cam], recs, osm_grid=osm)
        self.assertNotIn("speedLimit", res[0])
        self.assertEqual(len(report["protected_low"]), 1)

    def test_protects_verified_override_from_higher_speed_but_allows_stricter_village(self):
        cam_high = _cam(cid=1, lat=41.1000, lon=70.3000, axis=90)
        cam_village = _cam(cid=2, lat=41.1000, lon=70.3100, axis=90)
        recs, _ = mcl.read_source([
            _src_raw(41.1000, 70.3000, 100, az=90),
            _src_raw(41.1000, 70.3100, 70, az=90),
        ])
        overrides = mcl.VerifiedOverrides([{
            "id": "a373-km108-131",
            "status": "verified",
            "limit": 80,
            "probes": [[41.1000, 70.2900], [41.1000, 70.3200]],
        }])

        res, report = mcl.merge_limits([cam_high, cam_village], recs, overrides=overrides)
        self.assertNotIn("speedLimit", res[0])
        self.assertEqual(len(report["protected_ovr"]), 1)
        # В селе на участке 80 реальный радар на 70 — строже 80, разрешаем.
        self.assertEqual(res[1].get("speedLimit"), 70)

    def test_verify_enforces_speed_only_invariant(self):
        base = [_cam(cid=1), _cam(cid=2, lat=41.31)]
        good = [dict(base[0], speedLimit=60), dict(base[1])]
        ok, _ = mcl.verify(base, good)
        self.assertTrue(ok)

        # Лишняя камера — отказ.
        ok, _ = mcl.verify(base, good + [_cam(cid=3)])
        self.assertFalse(ok)

        # Сдвинутая координата — отказ.
        moved = [dict(base[0], lat=41.3001, speedLimit=60), dict(base[1])]
        ok, _ = mcl.verify(base, moved)
        self.assertFalse(ok)

        # Невалидная скорость 110 — отказ.
        bad_speed = [dict(base[0], speedLimit=110), dict(base[1])]
        ok, _ = mcl.verify(base, bad_speed)
        self.assertFalse(ok)

        # Булево True вместо int — отказ.
        bool_speed = [dict(base[0], speedLimit=True), dict(base[1])]
        ok, _ = mcl.verify(base, bool_speed)
        self.assertFalse(ok)


if __name__ == "__main__":
    unittest.main()
