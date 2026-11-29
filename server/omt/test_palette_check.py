"""Палитра карты (27.C, с 28.A — «Б — Чистый») — под замером, как PaletteTests приложения.

Палитра обязана пройти правила плана: камеры заметнее всего, линия
маршрута держится на любом асфальте, пробка ≠ маршрут ≠ камера, зелень, вода
и дома тише дорог, подписи читаются, при дейтеранопии ничего не сливается.
Копия цветов приложения в palette_check сверяется с исходниками на Swift.
"""
import os
import re
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import make_style  # noqa: E402
import palette_check  # noqa: E402

ROOT = os.path.join(HERE, "..", "..")


def _swift(path):
    with open(os.path.join(ROOT, path), encoding="utf-8") as handle:
        return handle.read()


class PaletteRules(unittest.TestCase):

    def test_palette_passes_every_rule(self):
        for theme in ("light", "dark"):
            _, failures = palette_check.measure(theme)
            self.assertEqual(failures, [], theme)

    def test_drive_asphalt_passes_every_rule(self):
        # 29.B: тёмное полотно поездки — белая разметка, светлое имя улицы,
        # ночной маршрут, камеры и пробки на нём читаются.
        for theme in ("light", "dark"):
            _, failures = palette_check.measure_drive(theme)
            self.assertEqual(failures, [], theme)

    def test_drive_rules_catch_asphalt_in_the_route_dead_band(self):
        # Асфальт поездки светлее 0,087 — светлое тело ночного маршрута на
        # нём теряет 3:1, а тёмной кайме ещё не хватает светлоты.
        p = dict(make_style.PALETTES["light"], drive_primary="#5b6476")
        _, failures = palette_check.measure_drive("light", p)
        self.assertIn("поездка: линия маршрута < 3:1", failures)

    def test_drive_rules_catch_a_dark_street_name(self):
        # Тёмное имя улицы дневной палитры на тёмном полотне — нарушение.
        p = dict(make_style.PALETTES["light"], drive_street_label=make_style.PALETTES["light"]["street_label"])
        _, failures = palette_check.measure_drive("light", p)
        self.assertIn("поездка: имя улицы на асфальте < 4,5:1", failures)

    def test_car_variants_pass_every_rule(self):
        # 40J: A + N1 и B — имена, маршрут, магистраль, пробки, камера.
        for theme in ("light", "dark"):
            for variant in ("A", "B"):
                _, failures = palette_check.measure_car(theme, variant)
                self.assertEqual(failures, [], (theme, variant))

    def test_drive3d_passes_every_rule(self):
        # 43: разметка на асфальте и на ленте ≥ 3:1 (ночью тоже), лента
        # отличается оттенком, камеры и пробки видны, ночью без засветки.
        for theme in ("light", "dark"):
            _, failures = palette_check.measure_drive3d(theme)
            self.assertEqual(failures, [], theme)

    def test_drive3d_brightness_ladder(self):
        # План 29.11, 5.1: асфальт → улица → дом → земля по ступеням яркости,
        # парк зелёный, вода не парк — днём и ночью.
        for theme in ("light", "dark"):
            p = make_style.drive3d_palette(theme)
            asphalt = [p[k] for k in palette_check.D3_MARKED_KEYS]
            _, failures = palette_check.ladder("3D: ", theme, p["bg"], p["building"], asphalt, p["minor"],
                                               p["park"], p["water"], p["paint"])
            self.assertEqual(failures, [], theme)

    def test_both_day_variants_pass_every_3d_rule(self):
        # Р6: владелец выбирает между A и B — каждый обязан пройти все правила
        # 3D, не только действующий по умолчанию.
        for variant in make_style.D3_DAY:
            p = dict(make_style.PALETTES["light"], **make_style._d3_day(variant))
            _, failures = palette_check.measure_drive3d("light", p)
            self.assertEqual(failures, [], variant)

    def test_car_night_brightness_ladder(self):
        for variant in ("A", "B"):
            _, failures = palette_check.measure_car("dark", variant)
            self.assertEqual(failures, [], variant)

    def test_ladder_catches_white_houses_on_white_ground(self):
        # Палитра 3D до плана 29.11: дом #f7f8fa на фоне #f3f5f8 — 1,03:1, и светлее фона.
        p = dict(make_style.drive3d_palette("light"), building="#f7f8fa", bg="#f3f5f8")
        _, failures = palette_check.measure_drive3d("light", p)
        self.assertIn("3D: дом к земле < 1,10:1", failures)
        self.assertIn("3D: дом днём светлее земли", failures)

    def test_ladder_catches_graphite_on_graphite_at_night(self):
        # Ночь 3D до плана 29.11: двор #272c34 к дому #262b33 — 1,01:1.
        p = dict(make_style.drive3d_palette("dark"), minor="#272c34", building="#262b33")
        _, failures = palette_check.measure_drive3d("dark", p)
        self.assertIn("3D: мелкая улица к дому < 1,25:1", failures)

    def test_ladder_catches_a_grey_park_and_water_like_park(self):
        p = dict(make_style.drive3d_palette("light"), park="#e0e2e0")
        _, failures = palette_check.measure_drive3d("light", p)
        self.assertIn("3D: парк не зелёный", failures)
        p = dict(make_style.drive3d_palette("light"), water=make_style.drive3d_palette("light")["park"])
        _, failures = palette_check.measure_drive3d("light", p)
        self.assertIn("3D: вода похожа на парк", failures)

    def test_drive3d_rules_catch_night_paint_on_the_threshold(self):
        # Вариант C исследования 42: #c3c9d2 на ленте 47 % — 2,99:1.
        p = dict(make_style.drive3d_palette("dark"), paint="#a9afb8")
        _, failures = palette_check.measure_drive3d("dark", p)
        self.assertIn("3D: разметка на ленте < 3:1", failures)

    def test_drive3d_rules_catch_a_ribbon_lost_in_the_asphalt(self):
        ribbon = dict(make_style.D3_RIBBON["light"], fill="#7f8ea3")
        _, failures = palette_check.measure_drive3d("light", ribbon=ribbon)
        self.assertIn("3D: лента не отличается от асфальта оттенком при дейтеранопии", failures)

    def test_drive3d_rules_catch_a_glaring_night_ribbon(self):
        ribbon = dict(make_style.D3_RIBBON["dark"], fill="#66a3ff")
        _, failures = palette_check.measure_drive3d("dark", ribbon=ribbon)
        self.assertIn("3D: лента ночью слепит", failures)

    def test_car_rules_catch_glaring_night_labels(self):
        night = dict(make_style.CAR_PALETTES["A"]["dark"], street_label="#f2f4f7", drive_street_label="#f2f4f7")
        cars = dict(make_style.CAR_PALETTES, A=dict(make_style.CAR_PALETTES["A"], dark=night))
        saved = make_style.CAR_PALETTES
        make_style.CAR_PALETTES = cars
        try:
            _, failures = palette_check.measure_car("dark", "A")
        finally:
            make_style.CAR_PALETTES = saved
        self.assertIn("машина: имя улицы ночью слепит", failures)

    def test_car_rules_catch_a_calm_marker_without_its_rim(self):
        # Графитовый значок без белого канта на тёмном асфальте машины днём.
        saved = palette_check.CALM
        palette_check.CALM = dict(saved, light={"fill": "#3d4652", "ring": "#3d4652"})
        try:
            _, failures = palette_check.measure_car("light", "A")
        finally:
            palette_check.CALM = saved
        self.assertIn("машина: спокойная камера < 3:1", failures)

    def test_car_rules_catch_a_trunk_like_the_avenue(self):
        # Прежняя магистраль поездки днём (#4b4f5a) рядом с проспектом #3f4859 —
        # ΔE 5: на тёмном асфальте класс дороги не читался.
        day = dict(make_style.CAR_PALETTES["A"]["light"], drive_trunk="#4b4f5a")
        saved = make_style.CAR_PALETTES
        make_style.CAR_PALETTES = dict(saved, A=dict(saved["A"], light=day))
        try:
            _, failures = palette_check.measure_car("light", "A")
        finally:
            make_style.CAR_PALETTES = saved
        self.assertIn("машина: магистраль не отличить от проспекта", failures)

    def test_rules_catch_a_road_lost_in_the_ground(self):
        # Двор цвета земли без кромки — нарушение, а не «все правила соблюдены».
        p = dict(make_style.PALETTES["light"], minor=make_style.PALETTES["light"]["bg"],
                 minor_edge=make_style.PALETTES["light"]["bg"])
        _, failures = palette_check.measure("light", p)
        self.assertIn("дом заметнее двора", failures)

    def test_rules_catch_a_label_lost_on_the_trunk(self):
        # Ночью магистраль светлая (0,14): тусклая подпись места на ней
        # падает ниже 4,5:1 — это нарушение, а не «на ореоле прочтут».
        p = dict(make_style.PALETTES["dark"], label="#c9ced6")
        _, failures = palette_check.measure("dark", p)
        self.assertIn("подпись места на асфальте < 4,5:1", failures)

    def test_rules_catch_a_yellow_avenue(self):
        # «Чистый»: тёплая только магистраль. Проспект цвета магистрали —
        # иерархия классов пропала.
        p = dict(make_style.PALETTES["light"], road=make_style.PALETTES["light"]["road_trunk"],
                 far_primary=make_style.PALETTES["light"]["far_trunk"])
        _, failures = palette_check.measure("light", p)
        self.assertIn("магистраль не отличить от проспекта", failures)

    def test_rules_catch_ground_lighter_than_the_street(self):
        p = dict(make_style.PALETTES["light"], building="#ffffff")
        _, failures = palette_check.measure("light", p)
        self.assertIn("земля светлее улицы", failures)

    def test_night_asphalt_keeps_out_of_the_route_dead_band(self):
        # Светлота 0,083–0,133: линия маршрута не держит 3:1 ни телом, ни
        # каймой (#5a606c со схемы владельца — 0,116).
        p = dict(make_style.PALETTES["dark"], road_trunk="#5a606c")
        _, failures = palette_check.measure("dark", p)
        self.assertIn("линия маршрута на асфальте < 3:1", failures)

    def test_rules_catch_grey_paint_on_a_white_street(self):
        # До 28.L: серая краска #c4c9d1 на белом полотне — по яркости 1,66:1,
        # но краска темнее асфальта читалась швом, а не разметкой.
        light = make_style.PALETTES["light"]
        white = {k: "#ffffff" for k in palette_check.MARKED_KEYS}
        p = dict(light, paint="#c4c9d1", zebra_base="#ffffff", **white)
        _, failures = palette_check.measure("light", p)
        self.assertIn("разметка темнее асфальта", failures)

    def test_rules_catch_lane_paint_lost_on_pale_asphalt(self):
        # Тон #dfe2e7 — белая краска 1,30:1, пунктир растворяется.
        p = dict(make_style.PALETTES["light"], near_primary="#dfe2e7")
        _, failures = palette_check.measure("light", p)
        self.assertIn("разметка на асфальте < 1,4:1", failures)

    def test_rules_catch_asphalt_lost_among_houses(self):
        p = dict(make_style.PALETTES["light"], near_tertiary=make_style.PALETTES["light"]["building"])
        _, failures = palette_check.measure("light", p)
        self.assertIn("асфальт вблизи сливается с домами", failures)

    def test_formulas_match_known_values(self):
        # Чёрный на белом — 21:1, одинаковые цвета — 1:1 и ΔE 0.
        self.assertAlmostEqual(palette_check.contrast("#000000", "#ffffff"), 21, places=3)
        self.assertAlmostEqual(palette_check.contrast("#777777", "#777777"), 1)
        self.assertAlmostEqual(palette_check.delta_e("#2a6ff0", "#2a6ff0"), 0)
        # Красный и зелёный при дейтеранопии ближе, чем при обычном зрении.
        self.assertLess(palette_check.delta_e("#d93025", "#2ba84a", True),
                        palette_check.delta_e("#d93025", "#2ba84a"))

    def test_camera_rule_catches_a_camera_lost_on_the_road(self):
        # Жёлтый радар на светло-жёлтой земле: белое кольцо светлую землю не
        # отделяет, цвет тот же — не виден ни яркостью, ни цветом.
        self.assertFalse(palette_check._camera_visible("#f2b200", "#f0c020"))
        self.assertTrue(palette_check._camera_visible("#d93025", "#b4bccb"))


class AppColoursInSync(unittest.TestCase):
    """Копия цветов приложения не расходится с Theme.swift и EngineMapView."""

    def test_route_and_traffic(self):
        theme = _swift("RadarMap/DesignSystem/Theme.swift")
        pairs = dict(re.findall(r"static let (\w+): Pair = \((0x[0-9A-Fa-f]{6}, 0x[0-9A-Fa-f]{6})\)", theme))

        def pair(name):
            day, night = pairs[name].split(", ")
            return {"light": "#" + day[2:].lower(), "dark": "#" + night[2:].lower()}
        for theme_name in ("light", "dark"):
            self.assertEqual(palette_check.ROUTE[theme_name]["body"], pair("body")[theme_name])
            self.assertEqual(palette_check.ROUTE[theme_name]["casing"], pair("casing")[theme_name])
            for name in ("alternative", "alternativeCasing"):
                self.assertEqual(palette_check.ROUTE[theme_name][name], pair(name)[theme_name], name)
        # Пробки — «Сигнал» (TrafficPalette.active).
        active = re.search(r"static let active = Colors\((.*?)\)\s*\n", theme, re.S)
        self.assertIsNotNone(active)
        levels = {k: v for k, v in re.findall(r"(\w+): \((0x[0-9A-Fa-f]{6}, 0x[0-9A-Fa-f]{6})\)", active.group(1))}
        for state in ("free", "slow", "jam", "stand"):
            day, night = levels[state].split(", ")
            self.assertEqual(palette_check.TRAFFIC["light"][state], "#" + day[2:].lower(), state)
            self.assertEqual(palette_check.TRAFFIC["dark"][state], "#" + night[2:].lower(), state)

    def test_camera_types(self):
        # С плана 90 Theme.Types берёт заливку у CameraGlyph (общий файл с
        # виджетами): rgb(CameraGlyph.<тип>.fillRGB) — значение в его switch.
        theme = _swift("RadarMap/DesignSystem/Theme.swift")
        glyph = _swift("Shared/CameraGlyph.swift")
        for name, hex_ in palette_check.CAMERA_TYPES.items():
            found = re.search(rf"static let {name}\s*= Color\(uiColor: rgb\((0x[0-9A-Fa-f]{{6}}|CameraGlyph\.(\w+)\.fillRGB)\)\)",
                              theme)
            self.assertIsNotNone(found, name)
            value = found.group(1)
            if found.group(2):
                case = re.search(rf"case \.{found.group(2)}:\s*return (0x[0-9A-Fa-f]{{6}})", glyph)
                self.assertIsNotNone(case, name)
                value = case.group(1)
            self.assertEqual(hex_, "#" + value[2:].lower(), name)

    def test_asphalt_copy_in_palette_tests(self):
        # PaletteTests.asphalt держит копию полотна по классам и фона.
        tests = _swift("RadarMapTests/PaletteTests.swift")
        found = re.search(r'theme == "днём"\s*\?\s*\[([^\]]+)\]\s*:\s*\[([^\]]+)\]', tests)
        self.assertIsNotNone(found)
        keys = palette_check.ASPHALT_KEYS + ("bg",)
        for theme, group in (("light", 1), ("dark", 2)):
            copy = ["#" + h.strip()[2:].lower() for h in found.group(group).split(",")]
            self.assertEqual(copy, [make_style.PALETTES[theme][k] for k in keys], theme)

    def test_hatch_alpha_matches_the_sprite(self):
        with open(os.path.join(HERE, "make_arrows.py"), encoding="utf-8") as handle:
            source = handle.read()
        hatch = source[source.index("def hatch("):]
        alpha = int(re.search(r"fill=\(255, 255, 255, (\d+)\)", hatch).group(1))
        self.assertAlmostEqual(palette_check.HATCH_ALPHA, alpha / 255)

    def test_camera_label_uses_the_map_label_and_halo(self):
        style = _swift("RadarMap/Features/Map/Engine/EngineModernStyle.swift")
        for name, key in (("labelHex", "label"), ("haloHex", "halo")):
            found = re.search(rf'static let {name} = \(day: "(#[0-9a-f]{{6}})", night: "(#[0-9a-f]{{6}})"\)', style)
            self.assertIsNotNone(found, name)
            self.assertEqual(found.group(1), make_style.PALETTES["light"][key], name)
            self.assertEqual(found.group(2), make_style.PALETTES["dark"][key], name)

    def test_car_camera_label_and_pill_types(self):
        # Подпись камеры днём в машине — на ореоле асфальта поездки (40J).
        config = _swift("RadarMap/Support/AppConfig.swift")
        found = re.search(r"carPlayCameraLabelDay: \(text: UInt32, halo: UInt32\) = \(0x([0-9A-F]{6}), 0x([0-9A-F]{6})\)",
                          config)
        self.assertIsNotNone(found)
        light = make_style.PALETTES["light"]
        self.assertEqual("#" + found.group(1).lower(), light["drive_street_label"])
        self.assertEqual("#" + found.group(2).lower(), light["drive_primary"])
        # Сокращения типа улицы на плашке машины — как у подписи карты.
        pill = _swift("RadarMap/Models/StreetPill.swift")
        pairs = re.findall(r'\("([^"]+)", "([^"]+)"\)', pill[pill.index("mapTypes"):pill.index("static func label")])
        self.assertEqual(tuple(pairs), make_style.STREET_TYPES)

    def test_drive3d_surface_copy_in_palette_tests(self):
        tests = _swift("RadarMapTests/PaletteTests.swift")
        found = re.search(r"daylight \? \(\[0x(\w{6}), 0x(\w{6})\], 0x(\w{6})\) : \(\[0x(\w{6}), 0x(\w{6})\], 0x(\w{6})\)",
                          tests)
        self.assertIsNotNone(found)
        for theme, offset in (("light", 0), ("dark", 3)):
            p = make_style.drive3d_palette(theme)
            copy = ["#" + found.group(offset + k).lower() for k in (1, 2, 3)]
            self.assertEqual(copy, [p["road_trunk"], p["road"], p["paint"]], theme)

    def test_drive3d_ribbon(self):
        # Лента «Вождения 3D» — те же числа, что Drive3D.ribbon в приложении.
        # Заливка — числом или токеном: RouteColors.<имя>.day/.night (Theme)
        # либо WidgetPalette.<имя>.light/.dark (Shared).
        source = _swift("RadarMap/Models/Drive3D.swift")
        theme_swift = _swift("RadarMap/DesignSystem/Theme.swift")
        widget = _swift("Shared/WidgetPalette.swift")

        def resolve(value):
            if value.startswith("0x"):
                return "#" + value[2:].lower()
            kind, name, side = value.split(".")
            if kind == "RouteColors":
                pair = re.search(rf"static let {name}: Pair = \((0x[0-9A-Fa-f]{{6}}), (0x[0-9A-Fa-f]{{6}})\)",
                                 theme_swift)
                self.assertIsNotNone(pair, value)
                return "#" + pair.group(1 if side == "day" else 2)[2:].lower()
            pair = re.search(rf"static let {name} = Pair\(light: (0x[0-9A-Fa-f]{{6}}), dark: (0x[0-9A-Fa-f]{{6}})\)",
                             widget)
            self.assertIsNotNone(pair, value)
            return "#" + pair.group(1 if side == "light" else 2)[2:].lower()

        for theme, name in (("light", "day"), ("dark", "night")):
            found = re.search(rf"static let {name} = Ribbon\(fill: ([\w.]+), edge: ([\w.]+), "
                              rf"edgeOpacity: ([0-9.]+)\)", source)
            self.assertIsNotNone(found, name)
            ribbon = make_style.D3_RIBBON[theme]
            self.assertEqual(resolve(found.group(1)), ribbon["fill"], name)
            self.assertEqual(resolve(found.group(2)), ribbon["edge"], name)
            self.assertAlmostEqual(float(found.group(3)), ribbon["edge_opacity"], msg=name)

    def test_calm_markers(self):
        # С 29.C («Монета») спокойные значки описаны в CameraMarkerLook:
        # заливка и кант — именованные константы, растры ссылаются на них.
        look = _swift("RadarMap/Models/CameraMarkerLook.swift")

        widget = _swift("Shared/WidgetPalette.swift")

        def rgb(name):
            # Константа — числом, ссылкой на WidgetPalette или локальной `let`.
            found = re.search(rf"(?:static )?let {name}: UInt32 = (0x[0-9A-Fa-f]{{6}}|WidgetPalette\.(\w+))", look)
            self.assertIsNotNone(found, name)
            if found.group(2):
                found = re.search(rf"static let {found.group(2)}: UInt32 = (0x[0-9A-Fa-f]{{6}})", widget)
                self.assertIsNotNone(found, name)
            return "#" + found.group(1)[2:].lower()

        for suffix, theme, fill, rim in (("-calm-d", "light", "neutralDayRGB", None),
                                         ("-calm-n", "dark", "neutralNightRGB", "calmNightInkRGB")):
            raster = re.search(rf'Raster\(suffix: "{suffix}"[^)]*?fill: (\w+),[^)]*?rim: (\w+)\)', look)
            self.assertIsNotNone(raster, suffix)
            # С плана 90 заливка — локальная `calmDay`/`calmNight`: у камеры
            # нейтральная, у прочих типов своя. Сверяется ветка камеры.
            local = re.search(rf"let {raster.group(1)} = glyph == \.camera \? (\w+) :", look)
            self.assertEqual(local.group(1) if local else raster.group(1), fill, suffix)
            self.assertEqual(palette_check.CALM[theme]["fill"], rgb(fill), suffix)
            ring = "#ffffff" if raster.group(2) == "0xFFFFFF" else rgb(raster.group(2))
            if rim:
                self.assertEqual(raster.group(2), rim, suffix)
            self.assertEqual(palette_check.CALM[theme]["ring"], ring, suffix)


if __name__ == "__main__":
    unittest.main()
