#!/usr/bin/env python3
"""Тесты погоды главного экрана. Запуск: cd server && python3 -m unittest test_build_weather_today

Живой ответ open-meteo на 5 точек (03.12.2026, 23:30 Ташкент, снегопад на
завтра) — fixtures/open_meteo_weather_today.json. Сеть тесты не трогают.
"""
import json
import os
import tempfile
import unittest
import urllib.parse

import build_weather_today as wt

HERE = os.path.dirname(os.path.abspath(__file__))
FIXTURE = json.load(open(os.path.join(HERE, "fixtures", "open_meteo_weather_today.json"), encoding="utf-8"))
HOUR = 3600
LIVE_NOW = 1796322600      # current.time записи
T0 = 1796000400            # синтетический ряд: час 0 = T0, «сейчас» — час 6
NOW = T0 + 6 * HOUR + 600


def pt(pid, lat, lon):
    return {"id": pid, "name": {"ru": f"Точка {pid}", "uz": f"Nuqta {pid}"}, "lat": lat, "lon": lon}


LIVE_POINTS = [pt("tash-chilonzor", 41.2756, 69.2034), pt("bukhara", 39.7747, 64.4286),
               pt("nukus", 42.4619, 59.6003), pt("termez", 37.2242, 67.2783),
               pt("takhtakaracha-pass", 39.29, 66.932)]


def location(size=31, **series):
    """Ряд на 31 час (6 прошлых, текущий, 24 будущих), по умолчанию — сухо и +10."""
    base = {"time": [T0 + i * HOUR for i in range(size)],
            "temperature_2m": [10.0] * size, "dew_point_2m": [2.0] * size,
            "precipitation": [0.0] * size, "rain": [0.0] * size, "showers": [0.0] * size,
            "snowfall": [0.0] * size, "weather_code": [0] * size, "visibility": [20000.0] * size,
            "wind_gusts_10m": [3.0] * size, "surface_temperature": [10.0] * size,
            "soil_temperature_0cm": [10.0] * size}
    for key, value in series.items():
        if callable(value):
            base[key] = [value(i) for i in range(size)]
        else:
            base[key] = value
    return {"hourly_units": {"time": "unixtime", "temperature_2m": "°C", "wind_gusts_10m": "m/s"},
            "hourly": base, "current": {"time": NOW, "temperature_2m": base["temperature_2m"][6],
                                        "weather_code": base["weather_code"][6]}}


def hazards(loc, now=NOW):
    return wt.assess(loc, now)[2]


def kinds(found):
    return [h["k"] for h in found]


class RequestTest(unittest.TestCase):
    def test_one_request_with_lists_and_both_blocks(self):
        url = wt.forecast_url(LIVE_POINTS)
        query = urllib.parse.parse_qs(urllib.parse.urlsplit(url).query)
        self.assertEqual(len(query["latitude"][0].split(",")), len(LIVE_POINTS))
        self.assertEqual(query["current"], ["temperature_2m,weather_code"])
        self.assertIn("surface_temperature", query["hourly"][0])
        self.assertIn("dew_point_2m", query["hourly"][0])
        self.assertEqual(query["past_hours"], ["24"], "правилу гололёда нужны прошлые сутки")
        self.assertEqual(query["forecast_hours"], ["24"])
        self.assertEqual(query["wind_speed_unit"], ["ms"])


class ShippedPointsTest(unittest.TestCase):
    def test_cities_districts_and_road_points(self):
        points = wt.load_points()
        ids = {p["id"] for p in points}
        self.assertGreaterEqual(len(points), 38)
        self.assertLessEqual(len(points), 60, "open-meteo считает каждую точку вызовом")
        self.assertEqual(sum(1 for i in ids if i.startswith("tash-")), 12, "12 районов Ташкента")
        for city in ("nukus", "urgench", "bukhara", "navoi", "samarkand", "karshi", "termez", "jizzakh",
                     "gulistan", "nurafshon", "namangan", "andijan", "fergana"):
            self.assertIn(city, ids)
        self.assertIn("kamchik-north", ids, "точки трасс — из road_weather_points.json")

    def test_point_outside_country_is_refused(self):
        with self.assertRaises(wt.FormatError):
            wt.validate_points({"v": 1, "points": [{"id": "x", "name": {"ru": "А", "uz": "A"},
                                                    "lat": 55.75, "lon": 37.6}]})

    def test_name_needs_both_languages(self):
        with self.assertRaises(wt.FormatError):
            wt.validate_points({"v": 1, "points": [{"id": "x", "name": {"ru": "А"}, "lat": 41.3, "lon": 69.2}]})


class IceRuleTest(unittest.TestCase):
    """Гололёд — три правила, а не «минус и осадки». 12 наборов."""

    def ice(self, **series):
        found = [h for h in hazards(location(**series)) if h["k"] == "ice"]
        return found[0]["lvl"] if found else 0

    def test_1_freezing_rain_code_is_danger(self):
        self.assertEqual(self.ice(weather_code=lambda i: 66 if i == 8 else 0), 2)

    def test_2_freezing_drizzle_code_even_when_warm(self):
        self.assertEqual(self.ice(weather_code=lambda i: 56 if i == 10 else 0), 2)

    def test_3_cold_surface_after_precipitation(self):
        self.assertEqual(self.ice(surface_temperature=lambda i: -1.0 if i >= 8 else 3.0,
                                  temperature_2m=[1.5] * 31, dew_point_2m=[-4.0] * 31,
                                  precipitation=lambda i: 0.4 if i == 5 else 0.0), 1)

    def test_4_cold_surface_dry_is_not_ice(self):
        self.assertEqual(self.ice(surface_temperature=[-3.0] * 31, temperature_2m=[-2.0] * 31,
                                  dew_point_2m=[-9.0] * 31), 0)

    def test_5_precipitation_more_than_six_hours_ago_is_dry(self):
        self.assertEqual(self.ice(surface_temperature=lambda i: -1.0 if i >= 20 else 3.0,
                                  temperature_2m=[2.0] * 31, dew_point_2m=[-5.0] * 31,
                                  precipitation=lambda i: 1.0 if i == 12 else 0.0), 0)

    def test_6_thaw_then_refreeze_after_wet_day(self):
        air = lambda i: 2.0 if i < 12 else -2.0
        self.assertEqual(self.ice(temperature_2m=air, surface_temperature=air, dew_point_2m=[-8.0] * 31,
                                  precipitation=lambda i: 0.5 if i == 1 else 0.0), 1)
        self.assertEqual(self.ice(temperature_2m=air, surface_temperature=air, dew_point_2m=[-8.0] * 31), 0,
                         "сухая ночь с минусом — не гололёд: на архиве это давало вдвое больше дней")

    def test_7_air_used_when_surface_missing(self):
        self.assertEqual(self.ice(surface_temperature=[None] * 31, soil_temperature_0cm=[None] * 31,
                                  temperature_2m=[-1.0] * 31, dew_point_2m=[-6.0] * 31,
                                  precipitation=lambda i: 0.3 if i == 7 else 0.0), 1)

    def test_8_soil_used_when_surface_missing(self):
        self.assertEqual(self.ice(surface_temperature=[None] * 31, soil_temperature_0cm=[-0.5] * 31,
                                  temperature_2m=[1.8] * 31, dew_point_2m=[-6.0] * 31,
                                  precipitation=lambda i: 0.3 if i == 7 else 0.0), 1)

    def test_9_hoarfrost_near_dew_point(self):
        self.assertEqual(self.ice(temperature_2m=[0.5] * 31, dew_point_2m=[0.0] * 31,
                                  surface_temperature=[-0.5] * 31), 1)
        self.assertEqual(self.ice(temperature_2m=[0.5] * 31, dew_point_2m=[0.0] * 31,
                                  surface_temperature=[2.0] * 31), 0, "тёплая поверхность — иней не держится")

    def test_10_cold_but_dry_air_far_from_dew_point(self):
        self.assertEqual(self.ice(temperature_2m=[0.5] * 31, dew_point_2m=[-3.0] * 31,
                                  surface_temperature=[2.0] * 31), 0)

    def test_11_wet_and_warm_is_not_ice(self):
        self.assertEqual(self.ice(temperature_2m=[4.0] * 31, dew_point_2m=[3.5] * 31,
                                  precipitation=[2.0] * 31, rain=[2.0] * 31), 0)

    def test_12_unknown_values_are_silence(self):
        self.assertEqual(self.ice(temperature_2m=[None] * 31, dew_point_2m=[None] * 31,
                                  surface_temperature=[None] * 31, soil_temperature_0cm=[None] * 31,
                                  precipitation=[None] * 31, weather_code=[None] * 31), 0)


class OtherHazardsTest(unittest.TestCase):
    def test_fog_carries_worst_visibility(self):
        found = hazards(location(visibility=lambda i: {8: 180.0, 9: 120.0}.get(i, 20000.0)))
        self.assertEqual(kinds(found), ["fog"])
        self.assertEqual(found[0]["vis"], 120)
        self.assertEqual((found[0]["from"], found[0]["to"]), (T0 + 8 * HOUR, T0 + 10 * HOUR))

    def test_wind_by_gusts_with_max(self):
        found = hazards(location(wind_gusts_10m=lambda i: {10: 18.4, 11: 26.0}.get(i, 5.0)))
        self.assertEqual(kinds(found), ["wind"])
        self.assertEqual((found[0]["gust"], found[0]["lvl"]), (26, 2))

    def test_heavy_rain_heat_frost_storm(self):
        self.assertIn("rain_heavy", kinds(hazards(location(rain=lambda i: 8.0 if i == 9 else 0.0))))
        heat = [h for h in hazards(location(temperature_2m=lambda i: 42.3 if i == 12 else 30.0,
                                            dew_point_2m=[5.0] * 31)) if h["k"] == "heat"]
        self.assertEqual(heat[0]["t"], 42)
        frost = hazards(location(temperature_2m=[-12.0] * 31, dew_point_2m=[-20.0] * 31,
                                 surface_temperature=[-12.0] * 31))
        self.assertEqual(kinds(frost), ["frost"])
        self.assertEqual(kinds(hazards(location(weather_code=lambda i: 96 if i == 7 else 0))), ["storm"])

    def test_past_hours_do_not_make_windows(self):
        self.assertEqual(hazards(location(visibility=lambda i: 100.0 if i < 5 else 20000.0)), [])

    def test_gap_of_one_hour_is_one_window(self):
        found = hazards(location(visibility=lambda i: 150.0 if i in (8, 10) else 20000.0))
        self.assertEqual(len(found), 1)

    def test_snow_heavy_is_level_two(self):
        found = hazards(location(snowfall=lambda i: 1.4 if i == 9 else 0.0))
        self.assertEqual([(h["k"], h["lvl"]) for h in found], [("snow", 2)])

    def test_today_range_only_ahead(self):
        now_block, today, _ = wt.assess(location(temperature_2m=lambda i: -20.0 if i < 6 else 5.0 + i * 0.1), NOW)
        self.assertEqual(today["tmin"], 5.6)
        self.assertEqual(now_block["t"], 5.6)


class LiveFixtureTest(unittest.TestCase):
    def test_tashkent_snowstorm_gives_ice_and_snow(self):
        body = wt.build(LIVE_POINTS, FIXTURE, LIVE_NOW)
        tash = body["points"][0]
        self.assertEqual(tash["id"], "tash-chilonzor")
        self.assertEqual({h["k"] for h in tash["hazards"]}, {"ice", "snow"})
        termez = body["points"][3]
        self.assertEqual(termez["hazards"], [], "в Термезе +9 — тихо")
        self.assertIsNotNone(termez["now"]["t"])

    def test_output_has_only_points_and_hazards(self):
        body = wt.build(LIVE_POINTS, FIXTURE, LIVE_NOW)
        self.assertEqual(set(body), {"v", "gen", "points"})
        for p in body["points"]:
            self.assertEqual(set(p), {"id", "name_ru", "name_uz", "lat", "lon", "now", "today", "hazards"})
            for h in p["hazards"]:
                self.assertLessEqual(set(h), {"k", "lvl", "from", "to", "vis", "gust", "t", "src"})
                self.assertIn(h["k"], wt.HAZARDS)
                self.assertIn(h["lvl"], (1, 2))

    def test_point_count_mismatch_refused(self):
        with self.assertRaises(wt.FormatError):
            wt.build(LIVE_POINTS[:2], FIXTURE, LIVE_NOW)


SQUARE = [[41.0, 69.0], [41.0, 69.5], [41.5, 69.5], [41.5, 69.0]]


def alerts_file(path, alerts, generated):
    with open(path, "w", encoding="utf-8") as f:
        json.dump({"v": 1, "source": "Узгидромет", "generated": generated, "alerts": alerts}, f)


class UzhydrometTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.path = os.path.join(self.dir.name, "alerts.json")

    def tearDown(self):
        self.dir.cleanup()

    def alert(self, kind="fog", level=1, onset=None, expires=None):
        return {"id": "a", "key": "a", "kind": kind, "level": level, "certainty": "Likely",
                "onset": onset if onset is not None else LIVE_NOW, "expires": expires or LIVE_NOW + 6 * HOUR,
                "ru": {"event": "Туман", "area": "Ташкент"}, "polygons": [SQUARE]}

    def test_official_beats_computed_same_kind(self):
        alerts_file(self.path, [self.alert(kind="ice", level=2)], LIVE_NOW - 600)
        body = wt.build(LIVE_POINTS, FIXTURE, LIVE_NOW, wt.load_alerts(self.path, LIVE_NOW))
        ice = [h for h in body["points"][0]["hazards"] if h["k"] == "ice"]
        self.assertEqual(len(ice), 1)
        self.assertEqual((ice[0]["src"], ice[0]["lvl"]), ("uzhydromet", 2))
        self.assertTrue(any(h["k"] == "snow" and "src" not in h for h in body["points"][0]["hazards"]))

    def test_official_only_inside_polygon(self):
        alerts_file(self.path, [self.alert(kind="fog")], LIVE_NOW - 600)
        body = wt.build(LIVE_POINTS, FIXTURE, LIVE_NOW, wt.load_alerts(self.path, LIVE_NOW))
        self.assertIn("fog", kinds(body["points"][0]["hazards"]))
        self.assertNotIn("fog", kinds(body["points"][3]["hazards"]), "Термез вне полигона")

    def test_dust_comes_only_from_uzhydromet(self):
        alerts_file(self.path, [self.alert(kind="dust", level=3)], LIVE_NOW - 600)
        loaded = wt.load_alerts(self.path, LIVE_NOW)
        self.assertEqual([(a["k"], a["lvl"]) for a in loaded], [("dust", 2)])

    def test_stale_expired_missing_or_broken_file_is_ignored(self):
        alerts_file(self.path, [self.alert()], LIVE_NOW - 7 * HOUR)
        self.assertEqual(wt.load_alerts(self.path, LIVE_NOW), [])
        alerts_file(self.path, [self.alert(expires=LIVE_NOW - 1)], LIVE_NOW)
        self.assertEqual(wt.load_alerts(self.path, LIVE_NOW), [])
        self.assertEqual(wt.load_alerts(os.path.join(self.dir.name, "none.json"), LIVE_NOW), [])
        with open(self.path, "w") as f:
            f.write("<html>")
        self.assertEqual(wt.load_alerts(self.path, LIVE_NOW), [])

    def test_mudflow_is_not_a_main_screen_kind(self):
        alerts_file(self.path, [self.alert(kind="mudflow")], LIVE_NOW)
        self.assertEqual(wt.load_alerts(self.path, LIVE_NOW), [])

    def test_inside(self):
        self.assertTrue(wt.inside(41.2, 69.2, SQUARE))
        self.assertFalse(wt.inside(40.9, 69.2, SQUARE))
        self.assertFalse(wt.inside(41.2, 69.6, SQUARE))


class WriteTest(unittest.TestCase):
    def test_atomic_write_and_skip_unchanged(self):
        with tempfile.TemporaryDirectory() as folder:
            out = os.path.join(folder, "weather", "today.json")
            missing = os.path.join(folder, "alerts.json")
            body, written = wt.run(LIVE_POINTS, FIXTURE, LIVE_NOW, out_path=out, alerts_path=missing)
            self.assertTrue(written)
            self.assertEqual(json.load(open(out, encoding="utf-8")), body)
            _, again = wt.run(LIVE_POINTS, FIXTURE, LIVE_NOW + 60, out_path=out, alerts_path=missing)
            self.assertFalse(again)
            _, hourly = wt.run(LIVE_POINTS, FIXTURE, LIVE_NOW + wt.REWRITE_EVERY, out_path=out, alerts_path=missing)
            self.assertTrue(hourly, "раз в час — ради свежести gen")
            self.assertFalse(os.path.exists(out + ".tmp"))

    def test_source_down_leaves_file_untouched(self):
        with tempfile.TemporaryDirectory() as folder:
            out = os.path.join(folder, "today.json")
            with open(out, "w") as f:
                f.write('{"v":1}')
            code = wt.main(["--out", out, "--alerts", os.path.join(folder, "a.json"),
                            "--response", os.path.join(folder, "none.json")])
            self.assertEqual(code, 1)
            self.assertEqual(open(out).read(), '{"v":1}')

    def test_broken_response_leaves_file_untouched(self):
        with tempfile.TemporaryDirectory() as folder:
            out = os.path.join(folder, "today.json")
            bad = os.path.join(folder, "bad.json")
            with open(bad, "w") as f:
                json.dump([{"hourly": {"time": []}}], f)
            self.assertEqual(wt.main(["--out", out, "--response", bad, "--alerts", bad]), 1)
            self.assertFalse(os.path.exists(out))


if __name__ == "__main__":
    unittest.main()
