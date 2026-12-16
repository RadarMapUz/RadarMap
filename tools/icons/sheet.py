"""Лист сравнения трёх стилей: каждое семейство на куске карты днём и ночью, телефон и машина.

Карта нарисована цветами стиля 28.A (server/omt/make_style.py, masters/palette.json → map):
земля, дома со стеной, парк, канал, магистраль, проспект, дворы и асфальт с разметкой —
движок MapLibre на маке не стоит, а значкам важны именно эти фоны.
"""
import os

from PIL import Image, ImageDraw, ImageFont

import build as gen

S = 2            # масштаб рендера листа
FINAL = 0.75     # итог — 1,5× точки: значок 22 pt = 33 px
PANEL_W, PANEL_H = 620, 400
MARGIN, LABEL_W, GUTTER = 32, 104, 20
TITLE_H, HEAD_H, BLOCK_GAP = 96, 84, 30
FONT = "/System/Library/Fonts/SFNS.ttf"
INK, MUTED, PAGE = (29, 29, 27), (102, 108, 118), (255, 255, 255)

ROWS = [
    ("Камеры", 46, 44, "phone", ["camera-dot", "camera-calm", "camera-path", "camera-alert", "post-calm", "post-path",
                                  "post-alert", "accident-calm", "accident-path", "accident-alert", "other-calm",
                                  "other-path", "other-alert"]),
    ("Тренога и дорога", 106, 44, "phone", ["tripod-live", "tripod-hotspot", "tripod-alert", "mobile-live",
                                             "mobile-hotspot", "mobile-alert", "report-ghost", None, "traffic-light",
                                             "stop", "roadworks", "closure"]),
    ("Места", 168, 54, "phone", ["fuel", "cng", "lpg", "charging", "car-wash", "car-repair", "tyres", "parking",
                                 "metro", "bus-stop"]),
    ("", 220, 54, "phone", ["food", "bazaar", "supermarket", "mall", "atm", "hotel", "university", "pharmacy",
                            "hospital"]),
    ("Погода и маршрут", 282, 44, "phone", ["weather-ice", "weather-snow", "weather-fog", "weather-wind",
                                            "weather-rain", "weather-dust", "weather-thunder", "weather-heat",
                                            "weather-frost", "weather-sun", "weather-moon", "weather-partly", "weather-partly-night", "weather-thermo", None, "route-flag", "route-waypoint", "route-parked"]),
    ("Машина, 28 pt", 352, 50, "car", ["camera-calm", "camera-path", "camera-alert", "tripod-live", "report-ghost",
                                       "traffic-light", "stop", "closure", "fuel", "parking", "food", "route-flag"]),
]

BLOCKS = {
    "a": ("А. Плоская плашка",
          "Цветная форма и белый глиф. Самая простая картинка; от асфальта и соседей значок отделяет только светлота заливки."),
    "b": ("Б. Плашка с кантом и тенью",
          "Та же форма в тонком светлом канте с мягкой тенью: значок отрывается от карты и не сливается с соседним."),
    "c": ("В. Без плашки",
          "Цветной глиф с ореолом цвета земли. Самая тихая карта, но формы-носителя нет: булавку и ромб различает только цвет."),
}


def font(size, weight="Regular"):
    f = ImageFont.truetype(FONT, int(size * S))
    try:
        f.set_variation_by_name(weight)
    except (OSError, ValueError):
        pass
    return f


def fill(d, colour, **extra):
    return dict({"k": "fill", "d": d, "rgba": gen.rgba(colour)}, **extra)


def line(d, colour, width, **extra):
    return dict({"k": "stroke", "d": d, "rgba": gen.rgba(colour), "w": width}, **extra)


def rect(x, y, w, h, r=0):
    return gen.d_string(gen.parse_d(gen.shape_d({"rect": [x, y, w, h, r]})))


def poly(d):
    return gen.d_string(gen.parse_d(d))


def map_ops(m):
    """Кусок карты в точках панели: что под значками на самом деле."""
    ops = [fill(rect(0, 0, PANEL_W, PANEL_H), m["land"])]
    ops.append(fill(poly("M440 130 L620 124 L620 318 L470 318 C452 300 446 220 440 130 Z"), m["park"]))
    ops.append(line(poly("M-10 300 C60 292 110 252 150 214 C190 176 240 150 300 146"), m["water"], 20))
    blocks = [(12, 126, 60, 30), (84, 128, 58, 24), (12, 170, 40, 36), (60, 166, 82, 18),
              (176, 124, 64, 34), (250, 124, 64, 20), (196, 176, 50, 40), (256, 158, 58, 34), (182, 228, 130, 18),
              (350, 124, 76, 36), (350, 172, 40, 44), (398, 174, 30, 34), (350, 228, 78, 22),
              (18, 318, 120, 0), (176, 262, 60, 20), (250, 262, 62, 22), (350, 262, 80, 24), (490, 262, 0, 0)]
    for x, y, w, h in blocks:
        if w and h:
            ops.append(fill(rect(x, y + 2.5, w, h, 2), m["wall"]))
            ops.append(fill(rect(x, y, w, h, 2), m["building"]))
    # дворы
    for x in (160, 470):
        ops.append(line(f"M {x} 116 L {x} 330", m["minor_edge"], 10.5))
        ops.append(line(f"M {x} 116 L {x} 330", m["road"] if m["land"] == "#f2f3f5" else m["asphalt"], 8))
    ops.append(line("M 0 250 L 440 250", m["minor_edge"], 9.5))
    ops.append(line("M 0 250 L 440 250", m["road"] if m["land"] == "#f2f3f5" else m["asphalt"], 7))
    # проспект: вертикальный и горизонтальный
    for d in ("M 330 0 L 330 400", "M 0 106 L 620 106"):
        ops.append(line(d, m["kerb"], 19))
        ops.append(line(d, m["road"], 16.5))
    # магистраль
    ops.append(line("M 0 46 L 620 46", m["trunk_edge"], 27))
    ops.append(line("M 0 46 L 620 46", m["trunk"], 24))
    # асфальт вблизи с разметкой (масштаб 17+, где стоит машина)
    ops.append(fill(rect(0, 330, PANEL_W, 44), m["kerb"]))
    ops.append(fill(rect(0, 331.5, PANEL_W, 41), m["asphalt"] if m["land"] == "#f2f3f5" else m["road"]))
    paint = "#ffffff" if m["land"] == "#f2f3f5" else "#9aa0aa"
    ops.append(line("M 0 352 L 620 352", paint, 1.4, dash=[10, 8]))
    return ops


def place(canvas, image, cx, cy):
    canvas.alpha_composite(image, (int(round(cx - image.width / 2)), int(round(cy - image.height / 2))))


def build_sheet(glyphs, carriers, palette, icons, out_path):
    by_name = {icon[0]: icon for icon in icons}
    tmp = os.path.join(gen.OUT, ".sheet")
    os.makedirs(tmp, exist_ok=True)
    jobs = []
    for theme in gen.THEMES:
        jobs.append(gen.job(map_ops(palette["map"][theme]), PANEL_W, PANEL_H, S, os.path.join(tmp, f"map-{theme}.png")))
    for style in gen.STYLES:
        for theme in gen.THEMES:
            for _label, _y, _step, device, names in ROWS:
                for name in filter(None, names):
                    ops, w, h, _meta = gen.icon_ops(by_name[name], style, theme, gen.DEVICES[device],
                                                      glyphs, carriers, palette)
                    jobs.append(gen.job(ops, w, h, S, os.path.join(tmp, f"{style}-{theme}-{name}-{device}.png")))
    gen.rasterize(jobs, "sheet")

    width = MARGIN * 2 + LABEL_W + PANEL_W * 2 + GUTTER
    height = TITLE_H + len(gen.STYLES) * (HEAD_H + PANEL_H + BLOCK_GAP) + 10
    page = Image.new("RGBA", (width * S, height * S), PAGE + (255,))
    pen = ImageDraw.Draw(page)
    pen.text((MARGIN * S, 24 * S), "Значки RadarMap: три стиля на одной карте", font=font(26, "Bold"), fill=INK)
    pen.text((MARGIN * S, 62 * S),
             "Один набор мастеров, 55 значков. Телефон 22 pt, внизу каждой карты — машина 28 pt. "
             "Карта нарисована цветами стиля 28.A: земля, дома, парк, канал, магистраль, проспект, асфальт.",
             font=font(13), fill=MUTED)
    maps = {theme: Image.open(os.path.join(tmp, f"map-{theme}.png")).convert("RGBA") for theme in gen.THEMES}
    top = TITLE_H
    for style, (title, about) in BLOCKS.items():
        pen.text((MARGIN * S, (top + 8) * S), title, font=font(19, "Semibold"), fill=INK)
        pen.text((MARGIN * S, (top + 36) * S), about, font=font(13), fill=MUTED)
        for ti, theme in enumerate(gen.THEMES):
            x0 = MARGIN + LABEL_W + ti * (PANEL_W + GUTTER)
            y0 = top + HEAD_H
            panel = maps[theme].copy()
            for _label, y, step, device, names in ROWS:
                x = 34
                for name in names:
                    if name is None:
                        x += step * 0.5
                        continue
                    image = Image.open(os.path.join(tmp, f"{style}-{theme}-{name}-{device}.png")).convert("RGBA")
                    place(panel, image, x * S, y * S)
                    x += step
            page.alpha_composite(panel, (x0 * S, y0 * S))
            pen.text((x0 * S, (y0 - 6) * S), "День" if theme == "day" else "Ночь",
                     font=font(12, "Semibold"), fill=INK, anchor="lb")
        for label, y, _step, _device, _names in ROWS:
            if label:
                pen.text(((MARGIN + LABEL_W - 12) * S, (top + HEAD_H + y) * S), label, font=font(12, "Medium"),
                         fill=INK, anchor="rm")
        top += HEAD_H + PANEL_H + BLOCK_GAP

    final = page.convert("RGB").resize((int(page.width * FINAL), int(page.height * FINAL)), Image.LANCZOS)
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    final.save(out_path, optimize=True)
    if os.path.getsize(out_path) > 2_000_000:
        final.quantize(colors=256, method=Image.Quantize.MEDIANCUT, dither=Image.Dither.NONE).save(out_path, optimize=True)
    return out_path
