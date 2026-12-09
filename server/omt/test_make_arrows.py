"""Значок светофора в спрайте — тот же рисунок, что в приложении.

Приложение кладёт свой значок поверх спрайта выпуска (EngineMapView.
trafficLightIcon); спрайт нужен старым сборкам и просмотрщику. Числа и цвета
сверяются с исходниками на Swift, огни — по пикселям.
"""
import os
import re
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import make_arrows  # noqa: E402

ROOT = os.path.join(HERE, "..", "..")


def _swift(path):
    with open(os.path.join(ROOT, path), encoding="utf-8") as handle:
        return handle.read()


def _hex(rgb):
    return "%02X%02X%02X" % rgb


class TrafficLight(unittest.TestCase):
    def test_geometry_matches_the_app(self):
        view = _swift("RadarMap/Features/Map/Engine/EngineMapView.swift")

        def number(name):
            found = re.search(rf"static let {name}: CGFloat = ([0-9.]+)", view)
            self.assertIsNotNone(found, name)
            return float(found.group(1))

        def numbers(pattern, name):
            found = re.search(pattern, view)
            self.assertIsNotNone(found, name)
            return tuple(float(v) for v in found.groups())

        self.assertEqual(numbers(r"trafficLightSize = CGSize\(width: ([0-9.]+), height: ([0-9.]+)\)", "size"),
                         make_arrows.SIGNAL_SIZE)
        self.assertEqual(numbers(r"trafficLightHousing = CGRect\(x: ([0-9.]+), y: ([0-9.]+), "
                                 r"width: ([0-9.]+), height: ([0-9.]+)\)", "housing"),
                         make_arrows.SIGNAL_HOUSING)
        self.assertEqual(number("trafficLightCorner"), make_arrows.SIGNAL_CORNER)
        self.assertEqual(number("trafficLightRim"), make_arrows.SIGNAL_RIM)
        self.assertEqual(number("trafficLightLamp") / 2, make_arrows.SIGNAL_LAMP)
        self.assertEqual(number("trafficLightVisorGap"), make_arrows.SIGNAL_VISOR_GAP)
        self.assertEqual(number("trafficLightVisorWidth"), make_arrows.SIGNAL_VISOR_WIDTH)
        for (cx, cy, role), name in zip(make_arrows.SIGNAL_LAMPS, ("Stop", "Caution", "Go")):
            self.assertEqual(numbers(rf"trafficLight{name}Center = CGPoint\(x: ([0-9.]+), y: ([0-9.]+)\)", name),
                             (cx, cy), role)

    def test_colours_match_the_app(self):
        theme = _swift("RadarMap/DesignSystem/Theme.swift")
        palette = _swift("Shared/WidgetPalette.swift")
        glyph = _swift("Shared/CameraGlyph.swift")

        def pair_dark(name):
            found = re.search(rf"static let {name} = Pair\(light: 0x[0-9A-F]{{6}}, dark: 0x([0-9A-F]{{6}})\)", palette)
            self.assertIsNotNone(found, name)
            return found.group(1)

        colours = make_arrows.SIGNAL_COLOURS
        self.assertEqual(_hex(colours["stop"]), pair_dark("danger"))
        self.assertEqual(_hex(colours["caution"]), pair_dark("warning"))
        self.assertEqual(_hex(colours["go"]), pair_dark("success"))
        visor = re.search(r"static let signalVisor: UInt32 = 0x([0-9A-F]{6})", theme)
        self.assertEqual(_hex(colours["visor"]), visor.group(1))
        body = re.search(r"static let graphiteNight: UInt32 = 0x([0-9A-F]{6})", glyph)
        self.assertIn("signalBody: UInt32 = CameraEmblem.graphiteNight", theme)
        self.assertEqual(_hex(colours["body"]), body.group(1))
        # Спрайт — дневной вид: кант белый, как днём в приложении.
        self.assertEqual(colours["rim"], (255, 255, 255))

    def test_lamps_visors_and_housing_by_pixels(self):
        for ratio in (1, 2):
            image = make_arrows.traffic_light(ratio)
            self.assertEqual(image.size, (make_arrows.SIGNAL_SIZE[0] * ratio, make_arrows.SIGNAL_SIZE[1] * ratio))

            def at(x, y):
                return image.getpixel((int(x * ratio), int(y * ratio)))

            for cx, cy, role in make_arrows.SIGNAL_LAMPS:
                pixel = at(cx, cy)
                self.assertEqual(pixel[3], 255, role)
                for got, want in zip(pixel[:3], make_arrows.SIGNAL_COLOURS[role]):
                    self.assertLessEqual(abs(got - want), 8, f"{role} @{ratio}x")
            x, y, _w, _h = make_arrows.SIGNAL_HOUSING
            body = at(x + 2.4, make_arrows.SIGNAL_LAMPS[1][1])
            for got, want in zip(body[:3], make_arrows.SIGNAL_COLOURS["body"]):
                self.assertLessEqual(abs(got - want), 8, f"корпус @{ratio}x")
            self.assertEqual(image.getpixel((0, 0))[3], 0, "угол корпуса пуст")
            # Козырёк над красным огнём — не корпус и не огонь.
            if ratio == 2:
                cx, cy, _ = make_arrows.SIGNAL_LAMPS[0]
                visor = at(cx, cy - make_arrows.SIGNAL_LAMP - make_arrows.SIGNAL_VISOR_GAP)
                for got, want in zip(visor[:3], make_arrows.SIGNAL_COLOURS["visor"]):
                    self.assertLessEqual(abs(got - want), 12, "козырёк")

    def test_repeat_run_gives_the_same_bytes(self):
        self.assertEqual(make_arrows.traffic_light(2).tobytes(), make_arrows.traffic_light(2).tobytes())


if __name__ == "__main__":
    unittest.main()
