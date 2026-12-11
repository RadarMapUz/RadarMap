#!/usr/bin/env python3
"""Иконки стрелок полос (коды build_roads.TURN_*) → дописываются в спрайт стиля.

Стрелка нарисована «вверх» (на север); стиль поворачивает её по bearing.
Белая, как краска на асфальте, с тонкой тенью — читается и на светлой, и на
тёмной теме. Спрайт пересобирается из osm-bright + стрелок, поэтому повторный
запуск даёт те же байты.

    python3 server/omt/make_arrows.py   # пишет sprite/sprite{,@2x}.{png,json}
"""
import json
import math
import os
from PIL import Image, ImageChops, ImageDraw

HERE = os.path.dirname(os.path.abspath(__file__))
W, H = 18, 30          # размер иконки при pixelRatio 1
NAMES = {1: "through", 2: "left", 3: "right", 4: "slight_left", 5: "slight_right",
         6: "uturn", 7: "through_left", 8: "through_right", 9: "left_right",
         10: "left_uturn", 11: "bus_a"}


def _bend(start, corner, end, steps=10):
    """Плавный изгиб (квадратичная кривая Безье) от start через corner к end."""
    out = []
    for i in range(steps + 1):
        t = i / steps
        out.append(((1 - t) ** 2 * start[0] + 2 * (1 - t) * t * corner[0] + t * t * end[0],
                    (1 - t) ** 2 * start[1] + 2 * (1 - t) * t * corner[1] + t * t * end[1]))
    return out


def strokes(code):
    """Стрелки разметки 1.18 ПДД в долях иконки (x 0..1 слева направо, y 0..1
    сверху вниз): [(ломаная, направление наконечника)].

    Поворотная ветка ПЛАВНО отгибается от ствола, а не торчит под прямым углом:
    в прошлом рисунке «прямо и налево» читалось буквой «Н» (снимок владельца
    05.10.2026)."""
    up = (0, -1)
    base = (0.5, 0.98)
    through = ([base, (0.5, 0.16)], up)
    turn_l = ([base, (0.5, 0.62)] + _bend((0.5, 0.62), (0.5, 0.42), (0.16, 0.42))[1:], (-1, 0))
    turn_r = ([base, (0.5, 0.62)] + _bend((0.5, 0.62), (0.5, 0.42), (0.84, 0.42))[1:], (1, 0))
    branch_l = ([(0.5, 0.72)] + _bend((0.5, 0.72), (0.5, 0.5), (0.16, 0.44))[1:], (-0.98, -0.2))
    branch_r = ([(0.5, 0.72)] + _bend((0.5, 0.72), (0.5, 0.5), (0.84, 0.44))[1:], (0.98, -0.2))
    slight_l = ([base, (0.5, 0.62)] + _bend((0.5, 0.62), (0.5, 0.4), (0.24, 0.18))[1:], (-0.6, -0.8))
    slight_r = ([base, (0.5, 0.62)] + _bend((0.5, 0.62), (0.5, 0.4), (0.76, 0.18))[1:], (0.6, -0.8))
    uturn = ([base, (0.62, 0.42)] + _bend((0.62, 0.42), (0.62, 0.14), (0.4, 0.2))[1:]
             + _bend((0.4, 0.2), (0.3, 0.24), (0.3, 0.46))[1:], (0, 1))
    # Налево + разворот (1.18 ПДД): общий ствол, левая ветка и петля разворота.
    lu_uturn = ([(0.60, 0.98), (0.60, 0.44)]
                + _bend((0.60, 0.44), (0.60, 0.16), (0.42, 0.20))[1:]
                + _bend((0.42, 0.20), (0.32, 0.24), (0.32, 0.50))[1:], (0, 1))
    lu_left = ([(0.60, 0.66)] + _bend((0.60, 0.66), (0.58, 0.44), (0.16, 0.40))[1:], (-1, 0))
    # Буква «А» (разметка 1.23.1 ПДД выделенной полосы маршрутного транспорта).
    bus_a_left = ([(0.20, 0.92), (0.50, 0.08)], None)
    bus_a_right = ([(0.80, 0.92), (0.50, 0.08)], None)
    bus_a_bar = ([(0.31, 0.64), (0.69, 0.64)], None)
    stem = ([base, (0.5, 0.72)], None)
    return {1: [through], 2: [turn_l], 3: [turn_r], 4: [slight_l], 5: [slight_r], 6: [uturn],
            7: [through, branch_l], 8: [through, branch_r], 9: [stem, branch_l, branch_r],
            10: [lu_uturn, lu_left], 11: [bus_a_left, bus_a_right, bus_a_bar]}[code]


def draw(code, ratio):
    w, h = W * ratio, H * ratio
    image = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    pen = ImageDraw.Draw(image)
    shaft = max(3, round(3.0 * ratio))
    head = 6.0 * ratio
    for colour, grow in (((40, 45, 55, 80), 2 * ratio), ((255, 255, 255, 255), 0)):
        for line, direction in strokes(code):
            points = [(x * w, y * h) for x, y in line]
            pen.line(points, fill=colour, width=shaft + grow, joint="curve")
            if direction is None:
                continue
            dx, dy = direction
            norm = (dx * dx + dy * dy) ** 0.5
            dx, dy = dx / norm, dy / norm
            tip = points[-1]
            nx, ny = -dy, dx
            spread = head * 0.8 + grow / 2
            tri = [(tip[0] + dx * (head + grow / 2), tip[1] + dy * (head + grow / 2)),
                   (tip[0] + nx * spread - dx * 1.0, tip[1] + ny * spread - dy * 1.0),
                   (tip[0] - nx * spread - dx * 1.0, tip[1] - ny * spread - dy * 1.0)]
            pen.polygon(tri, fill=colour)
    return image


WAFFLE = 12   # шаг сетки «вафли» при pixelRatio 1


def waffle(ratio):
    """Узор «вафли» регулируемого перекрёстка: жёлтая сетка, как у Яндекса.
    Плитка замыкается сама: линия по левому и верхнему краю."""
    size = WAFFLE * ratio
    image = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    pen = ImageDraw.Draw(image)
    line = max(1, ratio)
    colour = (242, 194, 48, 235)
    pen.rectangle((0, 0, size - 1, line - 1), fill=colour)
    pen.rectangle((0, 0, line - 1, size - 1), fill=colour)
    return image


# Светофор «корпус без стойки» (владелец, 09.12): рамка 14×30 pt (по корпусу с кантом), корпус со
# скруглением и кантом, три огня с козырьками. Те же числа и цвета — в
# приложении (EngineMapView.trafficLightIcon, MapIconColors.signal).
SIGNAL_SIZE = (14, 30)
SIGNAL_HOUSING = (1.0, 1.2, 12.0, 27.6)    # x, y, ширина, высота
SIGNAL_CORNER = 4.0
SIGNAL_RIM = 1.4
SIGNAL_LAMP = 3.0                          # радиус огня
SIGNAL_LAMPS = ((7.0, 6.9, "stop"), (7.0, 15.0, "caution"), (7.0, 23.1, "go"))
SIGNAL_VISOR_GAP, SIGNAL_VISOR_WIDTH = 1.05, 1.3
SIGNAL_COLOURS = {"body": (43, 50, 59), "rim": (255, 255, 255), "visor": (74, 83, 95),
                  "stop": (255, 122, 112), "caution": (255, 176, 32), "go": (76, 194, 122)}
# Рисуем крупнее и уменьшаем: у PIL нет сглаживания, на 1x дуга козырька
# и кант лестницей.
SIGNAL_SUPERSAMPLE = 8


def traffic_light(ratio):
    """Значок светофора: дневной вид (кант белый) — ночью приложение кладёт
    свой значок поверх спрайта выпуска."""
    k = ratio * SIGNAL_SUPERSAMPLE
    w, h = SIGNAL_SIZE[0] * k, SIGNAL_SIZE[1] * k
    image = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    pen = ImageDraw.Draw(image)
    x, y, hw, hh = SIGNAL_HOUSING
    half = SIGNAL_RIM / 2
    # Кант по контуру корпуса: половина снаружи, половина внутри.
    pen.rounded_rectangle(((x - half) * k, (y - half) * k, (x + hw + half) * k, (y + hh + half) * k),
                          radius=(SIGNAL_CORNER + half) * k, fill=SIGNAL_COLOURS["rim"] + (255,))
    pen.rounded_rectangle(((x + half) * k, (y + half) * k, (x + hw - half) * k, (y + hh - half) * k),
                          radius=(SIGNAL_CORNER - half) * k, fill=SIGNAL_COLOURS["body"] + (255,))
    for cx, cy, role in SIGNAL_LAMPS:
        r = SIGNAL_LAMP + SIGNAL_VISOR_GAP
        stroke = SIGNAL_VISOR_WIDTH * k
        box = ((cx - r) * k - stroke / 2, (cy - r) * k - stroke / 2,
               (cx + r) * k + stroke / 2, (cy + r) * k + stroke / 2)
        pen.arc(box, 200, 340, fill=SIGNAL_COLOURS["visor"] + (255,), width=round(stroke))
        for angle in (200, 340):    # скруглённые концы козырька
            ex = cx + r * math.cos(math.radians(angle))
            ey = cy + r * math.sin(math.radians(angle))
            rr = SIGNAL_VISOR_WIDTH / 2
            pen.ellipse(((ex - rr) * k, (ey - rr) * k, (ex + rr) * k, (ey + rr) * k),
                        fill=SIGNAL_COLOURS["visor"] + (255,))
        lr = SIGNAL_LAMP
        pen.ellipse(((cx - lr) * k, (cy - lr) * k, (cx + lr) * k, (cy + lr) * k),
                    fill=SIGNAL_COLOURS[role] + (255,))
    return image.resize((SIGNAL_SIZE[0] * ratio, SIGNAL_SIZE[1] * ratio), Image.BOX)


# Лежачий полицейский — капсула поперёк дороги: графит с косыми янтарными
# полосами и белым кантом, язык светофора. Длинная сторона — поперёк хода:
# стиль поворачивает значок по азимуту дороги. Те же числа и цвета — в
# приложении (EngineMapView.speedBumpIcon, MapIconColors.speedBump).
BUMP_SIZE = (40, 8)
BUMP_RIM = 1.2
BUMP_STRIPE = 4.0                          # ширина янтарной полосы, шаг — вдвое
BUMP_COLOURS = {"body": (43, 50, 59), "stripe": (255, 176, 32), "rim": (255, 255, 255)}


def speed_bump(ratio):
    """Значок лежачего полицейского, дневной вид (ночью приложение кладёт свой)."""
    k = ratio * SIGNAL_SUPERSAMPLE
    w, h = BUMP_SIZE[0] * k, BUMP_SIZE[1] * k
    image = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    pen = ImageDraw.Draw(image)
    pen.rounded_rectangle((0, 0, w - 1, h - 1), radius=h / 2, fill=BUMP_COLOURS["rim"] + (255,))
    inner = (BUMP_RIM * k, BUMP_RIM * k, w - 1 - BUMP_RIM * k, h - 1 - BUMP_RIM * k)
    radius = (BUMP_SIZE[1] / 2 - BUMP_RIM) * k
    pen.rounded_rectangle(inner, radius=radius, fill=BUMP_COLOURS["body"] + (255,))
    stripes = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    ink = ImageDraw.Draw(stripes)
    step, band = 2 * BUMP_STRIPE * k, BUMP_STRIPE * k
    x = -h
    while x < w + h:
        ink.polygon([(x, h), (x + band, h), (x + band + h, 0), (x + h, 0)], fill=BUMP_COLOURS["stripe"] + (255,))
        x += step
    mask = Image.new("L", (w, h), 0)
    ImageDraw.Draw(mask).rounded_rectangle(inner, radius=radius, fill=255)
    image.paste(stripes, (0, 0), ImageChops.multiply(stripes.getchannel("A"), mask))
    return image.resize((BUMP_SIZE[0] * ratio, BUMP_SIZE[1] * ratio), Image.BOX)


# Плашка дорожного указателя: синий щит с белым кантом под белым текстом —
# номер трассы и направление съезда (знаки 6.14.1, 6.10.1). Середина
# растягивается под текст (icon-text-fit), углы — в своём масштабе. Те же
# числа — в приложении (EngineMapView.signBoardIcon, MapIconColors.roadSign).
BOARD_SIZE = 16
BOARD_CORNER = 3.0
BOARD_RIM = 1.2
BOARD_COLOURS = {"fill": (11, 98, 208), "rim": (255, 255, 255)}


def sign_board(ratio):
    k = ratio * SIGNAL_SUPERSAMPLE
    s = BOARD_SIZE * k
    image = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    pen = ImageDraw.Draw(image)
    pen.rounded_rectangle((0, 0, s - 1, s - 1), radius=(BOARD_CORNER + BOARD_RIM / 2) * k,
                          fill=BOARD_COLOURS["rim"] + (255,))
    pen.rounded_rectangle((BOARD_RIM * k, BOARD_RIM * k, s - 1 - BOARD_RIM * k, s - 1 - BOARD_RIM * k),
                          radius=(BOARD_CORNER - BOARD_RIM / 2) * k, fill=BOARD_COLOURS["fill"] + (255,))
    return image.resize((BOARD_SIZE * ratio, BOARD_SIZE * ratio), Image.BOX)


def board_stretch(ratio):
    """Растяжимая середина плашки для спрайта: углы с кантом не тянутся."""
    edge = int(math.ceil(BOARD_CORNER + BOARD_RIM)) * ratio
    middle = [[edge, BOARD_SIZE * ratio - edge]]
    return {"stretchX": middle, "stretchY": middle}


# Деревья в зелени, как у Яндекса (снимок владельца 05.10.2026): кроны
# кружками с тенью и бликом поверх газона, а не однотонная заливка. Плитка
# 64×64 замыкается сама — кроны у края рисуются ещё раз со сдвигом на плитку.
# Положения фиксированы: повторный запуск даёт те же байты.
TREE_TILE = 64
# Реже и бледнее, чем в первой версии: шесть ярких крон на плитку читались
# обоями поверх газона (Чорсу, 06.10.2026) — узор должен быть фактурой.
TREES = ((12, 14, 6.5), (44, 10, 5.0), (52, 40, 6.0), (20, 46, 5.5))
TREE_COLOURS = {
    "trees": {"shadow": (110, 150, 80, 45), "crown": (172, 214, 142, 200), "light": (194, 228, 168, 170)},
    "trees-dark": {"shadow": (0, 0, 0, 110), "crown": (32, 56, 38, 255), "light": (44, 74, 52, 255)},
}


def trees(ratio, palette):
    size = TREE_TILE * ratio
    image = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    pen = ImageDraw.Draw(image)
    colours = TREE_COLOURS[palette]
    for layer in ("shadow", "crown", "light"):
        for x, y, r in TREES:
            for ox in (-TREE_TILE, 0, TREE_TILE):
                for oy in (-TREE_TILE, 0, TREE_TILE):
                    cx, cy, rr = (x + ox) * ratio, (y + oy) * ratio, r * ratio
                    if layer == "shadow":
                        box = (cx - rr + ratio, cy - rr + 2 * ratio, cx + rr + ratio, cy + rr + 2 * ratio)
                    elif layer == "crown":
                        box = (cx - rr, cy - rr, cx + rr, cy + rr)
                    else:
                        small = rr * 0.45
                        box = (cx - rr * 0.35 - small, cy - rr * 0.35 - small,
                               cx - rr * 0.35 + small, cy - rr * 0.35 + small)
                    pen.ellipse(box, fill=colours[layer])
    return image


# Зерно асфальта: мелкие светлые и тёмные крапины на прозрачном фоне —
# накладывается поверх полотна с малой непрозрачностью. Ровный серый цвет
# читался пластиком, а не дорогой (07.10.2026). Зерно задано сидом — повторный
# запуск даёт те же байты.
ASPHALT_TILE = 64
ASPHALT_COLOURS = {
    "asphalt": ((255, 255, 255), (60, 66, 78)),
    "asphalt-dark": ((120, 128, 140), (10, 12, 16)),
}


def asphalt(ratio, palette):
    import random
    rng = random.Random(20261007)
    size = ASPHALT_TILE * ratio
    image = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    pen = ImageDraw.Draw(image)
    light, dark = ASPHALT_COLOURS[palette]
    for _ in range(int(ASPHALT_TILE * ASPHALT_TILE * 0.05)):
        x, y = rng.uniform(0, ASPHALT_TILE), rng.uniform(0, ASPHALT_TILE)
        r = rng.uniform(0.3, 0.6)
        colour = light if rng.random() < 0.5 else dark
        alpha = int(rng.uniform(25, 60))
        pen.ellipse(((x - r) * ratio, (y - r) * ratio, (x + r) * ratio, (y + r) * ratio),
                    fill=colour + (alpha,))
    return image


# Штриховка направляющего островка (разметка 1.16): белые диагонали на
# прозрачном, плитка замыкается сама — как у Яндекса у съездов.
HATCH_TILE = 16


def hatch(ratio):
    size = HATCH_TILE * ratio
    image = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    pen = ImageDraw.Draw(image)
    width = max(1, int(2.2 * ratio))
    for offset in (-size, 0, size):
        pen.line([(offset, size), (offset + size, 0)], fill=(255, 255, 255, 235), width=width)
    return image


def build(ratio):
    suffix = "" if ratio == 1 else f"@{ratio}x"
    base_png = os.path.join(HERE, "sprite", f"base{suffix}.png")
    base_json = os.path.join(HERE, "sprite", f"base{suffix}.json")
    sheet = Image.open(base_png).convert("RGBA")
    index = json.load(open(base_json))
    icons = [(f"lane-{NAMES[code]}", draw(code, ratio)) for code in sorted(NAMES)]
    icons.append(("waffle", waffle(ratio)))
    icons.append(("traffic-light", traffic_light(ratio)))
    icons += [(name, trees(ratio, name)) for name in sorted(TREE_COLOURS)]
    icons += [(name, asphalt(ratio, name)) for name in sorted(ASPHALT_COLOURS)]
    icons.append(("hatch", hatch(ratio)))
    icons.append(("speed-bump", speed_bump(ratio)))
    icons.append(("sign-board", sign_board(ratio)))
    row = max(icon.height for _n, icon in icons)
    out = Image.new("RGBA", (max(sheet.width, sum(i.width + 2 for _n, i in icons)),
                             sheet.height + row + 2), (0, 0, 0, 0))
    out.paste(sheet, (0, 0))
    x = 0
    for name, icon in icons:
        out.paste(icon, (x, sheet.height + 2))
        index[name] = {"x": x, "y": sheet.height + 2, "width": icon.width,
                       "height": icon.height, "pixelRatio": ratio}
        if name == "sign-board":
            index[name].update(board_stretch(ratio))
        x += icon.width + 2
    out.save(os.path.join(HERE, "sprite", f"sprite{suffix}.png"), optimize=True)
    with open(os.path.join(HERE, "sprite", f"sprite{suffix}.json"), "w") as handle:
        json.dump(index, handle, sort_keys=True, separators=(",", ":"))


if __name__ == "__main__":
    for ratio in (1, 2):
        build(ratio)
    print("стрелок:", len(NAMES), "+ узоры: «вафля», деревья; лежачий, плашка указателя")
