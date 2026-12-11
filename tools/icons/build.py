#!/usr/bin/env python3
"""Генератор значков RadarMap: мастера → PNG, Swift-контуры и лист сравнения стилей.

    python3 tools/icons/build.py            # out/: PNG всех стилей, IconPaths.swift, manifest.json
    python3 tools/icons/build.py --sheet    # плюс лист docs/icons/sheet_styles_2026-12-04.png

Растеризация — CoreGraphics через render.swift (компилируется один раз в out/.bin);
cairosvg, если стоит, не нужен: CoreGraphics есть на любом маке и рисует так же, как приложение.
"""
import argparse
import hashlib
import json
import math
import os
import re
import shutil
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
MASTERS = os.path.join(HERE, "masters")
OUT = os.path.join(HERE, "out")
REPO = os.path.dirname(os.path.dirname(HERE))
SHEET = os.path.join(REPO, "docs", "icons", "sheet_styles_2026-12-04.png")
# Копия контуров в приложении: EnginePlaceIcons рисует по ним значки мест и дороги стилем Б.
APP_PATHS = os.path.join(REPO, "RadarMap", "DesignSystem", "IconPaths.swift")
ANDROID_PATHS = os.path.join(
    REPO, "android", "core", "designsystem", "src", "main", "kotlin", "uz", "radarmap", "designsystem", "IconPaths.kt"
)
# Семейства, что приложение рисует из набора (камеры и тренога — свои растры CameraMarkerArt).
APP_FAMILIES = ("places", "road", "route")

STYLES = {
    "a": "плоская плашка, белый глиф",
    "b": "плашка с кантом и мягкой тенью",
    "c": "без плашки, цветной глиф с ореолом",
}
THEMES = ("day", "night")
DEVICES = {"phone": 22, "car": 28}
SCALES = (1, 2, 3)

# Тоньше этого линия глифа не бывает (pt): на 22 pt глиф ~14 pt, и линия 2 сетки
# давала бы 1,1 pt — теряется боковым зрением (то же правило, что в CameraGlyph).
MIN_LINE_PT = 1.3
# Глиф без плашки — доля номинала: он сам и есть знак, ему нужна площадь плашки.
BARE_SHARE = 20 / 24
HALO_PT = 2.0
RIM_PT = {"day": 1.5, "night": 1.25}
SHADOW = {"day": (0, 1.0, 2.5, (0, 0, 0, 0.28)), "night": (0, 1.0, 2.5, (0, 0, 0, 0.55))}
# Ночью белый кант во всю силу превращал каждое место в наклейку — полупрозрачный.
RIM_COLOUR = {"day": ("#FFFFFF", 1.0), "night": ("#FFFFFF", 0.42)}
ROLE_RIM_PT = 1.5
# Поле под мягкую тень стиля Б вокруг формы (pt).
PLATE_PAD = 3.5
GHOST_DASH = (2.2, 1.6)


# ---------------------------------------------------------------- геометрия

def mat_mul(a, b):
    """Аффинные матрицы (a, b, c, d, e, f) как в SVG: x' = a x + c y + e."""
    return (a[0] * b[0] + a[2] * b[1], a[1] * b[0] + a[3] * b[1],
            a[0] * b[2] + a[2] * b[3], a[1] * b[2] + a[3] * b[3],
            a[0] * b[4] + a[2] * b[5] + a[4], a[1] * b[4] + a[3] * b[5] + a[5])


IDENTITY = (1, 0, 0, 1, 0, 0)


def translate(x, y):
    return (1, 0, 0, 1, x, y)


def scale(sx, sy=None):
    return (sx, 0, 0, sx if sy is None else sy, 0, 0)


def parse_transform(text):
    m = IDENTITY
    for name, args in re.findall(r"(\w+)\(([^)]*)\)", text or ""):
        v = [float(x) for x in re.split(r"[ ,]+", args.strip()) if x]
        if name == "translate":
            t = translate(v[0], v[1] if len(v) > 1 else 0)
        elif name == "scale":
            t = scale(*v)
        elif name == "rotate":
            a = math.radians(v[0])
            r = (math.cos(a), math.sin(a), -math.sin(a), math.cos(a), 0, 0)
            t = mat_mul(mat_mul(translate(v[1], v[2]), r), translate(-v[1], -v[2])) if len(v) == 3 else r
        else:
            raise ValueError(f"преобразование {name} не поддержано")
        m = mat_mul(m, t)
    return m


def apply(m, p):
    return (m[0] * p[0] + m[2] * p[1] + m[4], m[1] * p[0] + m[3] * p[1] + m[5])


def arc_to_cubics(x1, y1, rx, ry, phi, large, sweep, x2, y2):
    """SVG-дуга → кубические кривые (W3C SVG, приложение F.6)."""
    if rx == 0 or ry == 0:
        return [("L", [(x2, y2)])]
    phi = math.radians(phi)
    cp, sp = math.cos(phi), math.sin(phi)
    dx, dy = (x1 - x2) / 2, (y1 - y2) / 2
    x1p, y1p = cp * dx + sp * dy, -sp * dx + cp * dy
    rx, ry = abs(rx), abs(ry)
    lam = x1p ** 2 / rx ** 2 + y1p ** 2 / ry ** 2
    if lam > 1:
        rx, ry = rx * math.sqrt(lam), ry * math.sqrt(lam)
    num = rx ** 2 * ry ** 2 - rx ** 2 * y1p ** 2 - ry ** 2 * x1p ** 2
    den = rx ** 2 * y1p ** 2 + ry ** 2 * x1p ** 2
    coef = math.sqrt(max(0, num / den)) * (-1 if large == sweep else 1)
    cxp, cyp = coef * rx * y1p / ry, -coef * ry * x1p / rx
    cx = cp * cxp - sp * cyp + (x1 + x2) / 2
    cy = sp * cxp + cp * cyp + (y1 + y2) / 2

    def ang(ux, uy, vx, vy):
        a = math.atan2(ux * vy - uy * vx, ux * vx + uy * vy)
        return a

    t1 = ang(1, 0, (x1p - cxp) / rx, (y1p - cyp) / ry)
    dt = ang((x1p - cxp) / rx, (y1p - cyp) / ry, (-x1p - cxp) / rx, (-y1p - cyp) / ry)
    if not sweep and dt > 0:
        dt -= 2 * math.pi
    elif sweep and dt < 0:
        dt += 2 * math.pi
    n = max(1, math.ceil(abs(dt) / (math.pi / 2)))
    step = dt / n
    k = 4 / 3 * math.tan(step / 4)
    out = []
    for i in range(n):
        a1, a2 = t1 + i * step, t1 + (i + 1) * step

        def pt(a, d=0.0):
            ex, ey = math.cos(a), math.sin(a)
            px, py = rx * (ex - d * ey), ry * (ey + d * ex)
            return (cp * px - sp * py + cx, sp * px + cp * py + cy)

        c1 = pt(a1, k)
        c2x, c2y = rx * (math.cos(a2) + k * math.sin(a2)), ry * (math.sin(a2) - k * math.cos(a2))
        c2 = (cp * c2x - sp * c2y + cx, sp * c2x + cp * c2y + cy)
        out.append(("C", [c1, c2, pt(a2)]))
    return out


TOKEN = re.compile(r"[MmLlHhVvCcSsQqAaZz]|-?(?:\d+\.?\d*|\.\d+)(?:e-?\d+)?")


def parse_d(d):
    """SVG d → список сегментов (M/L/C/Z) в абсолютных координатах."""
    tokens = TOKEN.findall(d)
    segs, i, cmd = [], 0, None
    cur, start, last_c = (0.0, 0.0), (0.0, 0.0), None

    def num():
        nonlocal i
        v = float(tokens[i])
        i += 1
        return v

    while i < len(tokens):
        if tokens[i].isalpha():
            cmd = tokens[i]
            i += 1
            if cmd in "Zz":
                segs.append(("Z", []))
                cur, last_c = start, None
                continue
        rel = cmd.islower()
        c = cmd.upper()
        ox, oy = cur if rel else (0, 0)
        if c == "M":
            cur = (ox + num(), oy + num())
            start = cur
            segs.append(("M", [cur]))
            cmd = "l" if rel else "L"
            last_c = None
        elif c == "L":
            cur = (ox + num(), oy + num())
            segs.append(("L", [cur]))
            last_c = None
        elif c == "H":
            cur = ((ox if rel else 0) + num(), cur[1])
            segs.append(("L", [cur]))
            last_c = None
        elif c == "V":
            cur = (cur[0], (oy if rel else 0) + num())
            segs.append(("L", [cur]))
            last_c = None
        elif c == "C":
            p1 = (ox + num(), oy + num())
            p2 = (ox + num(), oy + num())
            cur = (ox + num(), oy + num())
            segs.append(("C", [p1, p2, cur]))
            last_c = p2
        elif c == "S":
            p1 = (2 * cur[0] - last_c[0], 2 * cur[1] - last_c[1]) if last_c else cur
            p2 = (ox + num(), oy + num())
            end = (ox + num(), oy + num())
            segs.append(("C", [p1, p2, end]))
            cur, last_c = end, p2
        elif c == "Q":
            q = (ox + num(), oy + num())
            end = (ox + num(), oy + num())
            p1 = (cur[0] + 2 / 3 * (q[0] - cur[0]), cur[1] + 2 / 3 * (q[1] - cur[1]))
            p2 = (end[0] + 2 / 3 * (q[0] - end[0]), end[1] + 2 / 3 * (q[1] - end[1]))
            segs.append(("C", [p1, p2, end]))
            cur, last_c = end, None
        elif c == "A":
            rx, ry, phi, large, sweep = num(), num(), num(), num(), num()
            end = (ox + num(), oy + num())
            segs += arc_to_cubics(cur[0], cur[1], rx, ry, phi, int(large), int(sweep), end[0], end[1])
            cur, last_c = end, None
        else:
            raise ValueError(f"команда {cmd} не поддержана")
    return segs


def rounded_poly(pts, r, closed=True):
    """Многоугольник со скруглёнными углами (дуги — квадратичные, как у знаков)."""
    n = len(pts)
    if r <= 0:
        d = "M" + " L".join(f"{x} {y}" for x, y in pts)
        return d + (" Z" if closed else "")
    parts = []
    for k in range(n):
        p0, p1, p2 = pts[k - 1], pts[k], pts[(k + 1) % n]
        v1 = (p0[0] - p1[0], p0[1] - p1[1])
        v2 = (p2[0] - p1[0], p2[1] - p1[1])
        l1, l2 = math.hypot(*v1), math.hypot(*v2)
        cut = min(r, l1 / 2, l2 / 2)
        a = (p1[0] + v1[0] / l1 * cut, p1[1] + v1[1] / l1 * cut)
        b = (p1[0] + v2[0] / l2 * cut, p1[1] + v2[1] / l2 * cut)
        parts.append((a, p1, b))
    d = f"M{parts[0][2][0]} {parts[0][2][1]}"
    for k in range(1, n + 1):
        a, p, b = parts[k % n]
        d += f" L{a[0]} {a[1]} Q{p[0]} {p[1]} {b[0]} {b[1]}"
    return d + " Z"


def shape_d(shape):
    if isinstance(shape, str):
        return shape
    if "circle" in shape:
        cx, cy, r = shape["circle"]
        return (f"M{cx - r} {cy} A{r} {r} 0 1 1 {cx + r} {cy} A{r} {r} 0 1 1 {cx - r} {cy} Z")
    if "rect" in shape:
        x, y, w, h, r = shape["rect"]
        r = min(r, w / 2, h / 2)
        if r <= 0:
            return f"M{x} {y} H{x + w} V{y + h} H{x} Z"
        return (f"M{x + r} {y} H{x + w - r} A{r} {r} 0 0 1 {x + w} {y + r} V{y + h - r} "
                f"A{r} {r} 0 0 1 {x + w - r} {y + h} H{x + r} A{r} {r} 0 0 1 {x} {y + h - r} "
                f"V{y + r} A{r} {r} 0 0 1 {x + r} {y} Z")
    if "poly" in shape:
        v = shape["poly"]
        pts = [(v[i], v[i + 1]) for i in range(0, len(v), 2)]
        return rounded_poly(pts, shape.get("r", 0), shape.get("closed", True))
    if "star" in shape:
        cx, cy, big, small, n = shape["star"]
        pts = []
        for i in range(2 * n):
            rr = big if i % 2 == 0 else small
            a = math.radians(-90 + i * 180 / n)
            pts.append((cx + rr * math.cos(a), cy + rr * math.sin(a)))
        return rounded_poly(pts, 0)
    raise ValueError(f"неизвестная фигура {shape}")


def segs_of(value, m):
    """Значение части (строка, фигура или их список) → сегменты, пересчитанные матрицей m."""
    items = value if isinstance(value, list) else [value]
    out = []
    for item in items:
        for cmd, pts in parse_d(shape_d(item)):
            out.append((cmd, [apply(m, p) for p in pts]))
    return out


def d_string(segs, digits=3):
    f = f"{{:.{digits}f}}"
    words = []
    for cmd, pts in segs:
        words.append(cmd)
        for x, y in pts:
            words += [f.format(x).rstrip("0").rstrip(".") or "0", f.format(y).rstrip("0").rstrip(".") or "0"]
    return " ".join(w if w != "-0" else "0" for w in words)


def bbox(segs):
    xs = [p[0] for _c, pts in segs for p in pts]
    ys = [p[1] for _c, pts in segs for p in pts]
    return min(xs), min(ys), max(xs), max(ys)


# ---------------------------------------------------------------- мастера

def load_masters():
    glyphs, families = {}, {}
    for name in ("cameras", "road", "places", "weather", "route"):
        data = json.load(open(os.path.join(MASTERS, f"{name}.json"), encoding="utf-8"))
        for key, glyph in data["glyphs"].items():
            if key in glyphs:
                raise ValueError(f"глиф {key} задан дважды")
            glyphs[key] = glyph
            families[key] = name
    carriers = json.load(open(os.path.join(MASTERS, "carriers.json"), encoding="utf-8"))["carriers"]
    palette = json.load(open(os.path.join(MASTERS, "palette.json"), encoding="utf-8"))
    icons = json.load(open(os.path.join(MASTERS, "icons.json"), encoding="utf-8"))["icons"]
    return glyphs, families, carriers, palette, icons


def glyph_parts(glyphs, name, m=IDENTITY, depth=0):
    """Части глифа в единицах сетки 24 с раскрытыми ссылками use."""
    if depth > 4:
        raise ValueError(f"зацикленный use в {name}")
    out = []
    for part in glyphs[name]["parts"]:
        pm = mat_mul(m, parse_transform(part.get("transform")))
        if "use" in part:
            out += glyph_parts(glyphs, part["use"], pm, depth + 1)
            continue
        role = "stroke" if "stroke" in part else "fill"
        out.append({"role": role, "segs": segs_of(part[role], pm), "width": part.get("width", 2.0),
                    "evenodd": part.get("evenodd", False), "only": part.get("only")})
    return out


# ---------------------------------------------------------------- цвет

def rgba(hex_colour, alpha=1.0):
    h = hex_colour.lstrip("#")
    return [int(h[0:2], 16) / 255, int(h[2:4], 16) / 255, int(h[4:6], 16) / 255, alpha]


# ---------------------------------------------------------------- сборка одного значка

def canvas(w, h, pad):
    """Холст в целых точках, рисунок ровно посередине: при @1x/2x/3x пиксели
    тоже целые, и симметричный значок остаётся симметричным попиксельно."""
    W, H = math.ceil(w + 2 * pad), math.ceil(h + 2 * pad)
    return W, H, (W - w) / 2, (H - h) / 2


def icon_ops(icon, style, theme, size_pt, glyphs, carriers, palette):
    """Операции рисования значка в точках и размер холста. Возвращает (ops, w_pt, h_pt, meta)."""
    name, family, carrier_name, glyph_name, role_name, factor, flags = icon
    role = palette["roles"][role_name][theme]
    carrier = carriers[carrier_name]
    u = size_pt * factor / 24
    bare = style == "c" or carrier_name == "none"
    ghost = "ghost" in flags
    noglyph = "noglyph" in flags
    pad = 1.0
    if style == "b" and not bare:
        pad = PLATE_PAD
    if bare:
        pad = HALO_PT + 1.0

    ops = []
    halo_ops = []
    halo = palette["map"][theme]["land"]

    if bare:
        side = 24 * u * (1 if carrier_name == "none" else BARE_SHARE)
        w_pt, h_pt, px, py = canvas(side, side, pad)
        gm = mat_mul(translate(px, py), scale(side / 24))
        unit = side / 24
        ink = role["bare"]
        anchor = "center"
    else:
        w_pt, h_pt, px, py = canvas(carrier["w"] * u, carrier["h"] * u, pad)
        cm = mat_mul(translate(px, py), scale(u))
        csegs = segs_of(carrier["shape"], cm)
        cd = d_string(csegs)
        fill = role["fill"]
        if style == "b" and not ghost:
            sx, sy, blur, col = SHADOW[theme]
            ops.append({"k": "fill", "d": cd, "rgba": rgba(fill), "shadow": [sx, sy, blur, *col]})
            ops.append({"k": "stroke", "d": cd, "rgba": rgba(*RIM_COLOUR[theme]), "w": RIM_PT[theme]})
        else:
            ops.append({"k": "fill", "d": cd, "rgba": rgba(fill)})
        if ghost or "rim" in role:
            # Свой кант роли (тренога днём, призрак) — внутри формы, во всех стилях с плашкой.
            inset = mat_mul(translate(px + carrier["w"] * u / 2, py + carrier["h"] * u / 2), mat_mul(
                scale(u * (1 - ROLE_RIM_PT / (carrier["w"] * u))), translate(-carrier["w"] / 2, -carrier["h"] / 2)))
            rim_op = {"k": "stroke", "d": d_string(segs_of(carrier["shape"], inset)), "rgba": rgba(role["rim"]),
                      "w": ROLE_RIM_PT}
            if ghost:
                rim_op["dash"] = list(GHOST_DASH)
            ops.append(rim_op)
        gx, gy, gs = carrier["glyph"]
        gm = mat_mul(cm, mat_mul(translate(gx, gy), scale(gs / 24)))
        unit = u * gs / 24
        ink = role["ink"]
        anchor = carrier["anchor"]

    line_unit = max(unit, MIN_LINE_PT / 2)
    if noglyph:
        if bare:
            side = 24 * u
            w_pt, h_pt, px, py = canvas(side, side, pad)
            dm = mat_mul(translate(px, py), scale(u))
            dd = d_string(segs_of(carriers["disc"]["shape"], dm))
            halo_ops.append({"k": "stroke", "d": dd, "rgba": rgba(halo), "w": 2 * HALO_PT})
            ops.append({"k": "fill", "d": dd, "rgba": rgba(role["bare"])})
    else:
        for part in glyph_parts(glyphs, glyph_name):
            if part["only"] == "bare" and not bare:
                continue
            if part["only"] == "plate" and bare:
                continue
            d = d_string([(c, [apply(gm, p) for p in pts]) for c, pts in part["segs"]])
            if part["role"] == "stroke":
                w = part["width"] * line_unit
                ops.append({"k": "stroke", "d": d, "rgba": rgba(ink), "w": round(w, 3)})
                if bare:
                    halo_ops.append({"k": "stroke", "d": d, "rgba": rgba(halo), "w": round(w + 2 * HALO_PT, 3)})
            else:
                ops.append({"k": "fill", "d": d, "rgba": rgba(ink), "eo": part["evenodd"]})
                if bare:
                    halo_ops.append({"k": "fill", "d": d, "rgba": rgba(halo), "eo": part["evenodd"]})
                    halo_ops.append({"k": "stroke", "d": d, "rgba": rgba(halo), "w": 2 * HALO_PT})
    meta = {"name": name, "family": family, "glyph": glyph_name, "carrier": carrier_name, "style": style,
            "theme": theme, "size_pt": size_pt, "factor": factor, "anchor": anchor, "sym": glyphs[glyph_name].get("sym", False),
            "alert": "alert" in flags, "red": "red" in flags, "ghost": ghost, "noglyph": noglyph, "bare": bare,
            "rim_pt": max(RIM_PT[theme] if style == "b" else 0, ROLE_RIM_PT if (ghost or "rim" in role) else 0) if not bare else 0,
            "halo": halo if bare else None,
            "gate": [palette["map"][theme][k] for k in palette["gate"][family]],
            "gate_names": palette["gate"][family],
            "info": {k: v for k, v in palette["map"][theme].items()
                     if k in ("land", "building", "park", "water", "road", "asphalt")}}
    return halo_ops + ops, w_pt, h_pt, meta


# ---------------------------------------------------------------- растеризатор

def renderer():
    src = os.path.join(HERE, "render.swift")
    digest = hashlib.sha256(open(src, "rb").read()).hexdigest()[:12]
    binary = os.path.join(OUT, ".bin", f"render-{digest}")
    if not os.path.exists(binary):
        if not shutil.which("swiftc"):
            sys.exit("нужен swiftc (Xcode Command Line Tools) — растеризация идёт через CoreGraphics")
        os.makedirs(os.path.dirname(binary), exist_ok=True)
        subprocess.run(["nice", "-n", "15", "swiftc", "-O", src, "-o", binary], check=True)
    return binary


def rasterize(jobs, tag):
    path = os.path.join(OUT, ".bin", f"jobs-{tag}.json")
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w") as handle:
        json.dump(jobs, handle)
    subprocess.run(["nice", "-n", "15", renderer(), path], check=True, stdout=subprocess.DEVNULL)


def job(ops, w_pt, h_pt, scale_, out):
    return {"out": out, "w": int(math.ceil(w_pt * scale_)), "h": int(math.ceil(h_pt * scale_)),
            "scale": scale_, "ops": ops}


# ---------------------------------------------------------------- Swift-контуры

def swift_file(glyphs, carriers, palette=None, icons=()):
    lines = [
        "// Сгенерировано tools/icons/build.py из tools/icons/masters — руками не править.",
        "// Контуры на сетке 24 (носители — в своих единицах): только M/L/C/Z, абсолютные.",
        "import CoreGraphics",
        "",
        "nonisolated enum IconPaths {",
        "    enum Role: Sendable { case stroke, fill }",
        "",
        "    struct Part: Sendable {",
        "        let role: Role",
        "        /// Толщина линии в единицах сетки (у заливки — 0).",
        "        let width: Double",
        "        let evenOdd: Bool",
        "        /// Только в стиле без плашки (контур носителя становится глифом).",
        "        let bareOnly: Bool",
        "        let d: String",
        "    }",
        "",
        "    struct Carrier: Sendable {",
        "        let width: Double",
        "        let height: Double",
        "        /// Квадрат глифа: x, y, сторона.",
        "        let glyph: (Double, Double, Double)",
        "        let anchorBottom: Bool",
        "        let d: String",
        "    }",
        "",
        "    static let glyphs: [String: [Part]] = [",
    ]
    for name in sorted(glyphs):
        lines.append(f'        "{name}": [')
        for part in glyph_parts(glyphs, name):
            width = part["width"] if part["role"] == "stroke" else 0
            lines.append(f'            Part(role: .{part["role"]}, width: {width}, evenOdd: {str(part["evenodd"]).lower()}, '
                         f'bareOnly: {str(part["only"] == "bare").lower()}, d: "{d_string(part["segs"])}"),')
        lines.append("        ],")
    lines += ["    ]", "", "    static let carriers: [String: Carrier] = ["]
    for name in sorted(carriers):
        c = carriers[name]
        if c["shape"] is None:
            continue
        gx, gy, gs = c["glyph"]
        lines.append(f'        "{name}": Carrier(width: {c["w"]}, height: {c["h"]}, glyph: ({gx}, {gy}, {gs}), '
                     f'anchorBottom: {str(c["anchor"] == "bottom").lower()}, d: "{d_string(segs_of(c["shape"], IDENTITY))}"),')
    lines += ["    ]", ""]
    if palette is not None:
        def hx(value):
            return "0x" + value.lstrip("#").upper()
        lines += ["    struct Colours: Sendable {", "        let fill: UInt32", "        let ink: UInt32",
                  "        /// Глиф без плашки, точка места и подпись места.", "        let bare: UInt32", "    }", "",
                  "    /// Цветовые роли набора по теме (masters/palette.json).",
                  "    static let roles: [String: (day: Colours, night: Colours)] = ["]
        for name, role in palette["roles"].items():
            if not all("fill" in role[th] and "ink" in role[th] for th in THEMES):
                continue
            day, night = role["day"], role["night"]
            lines.append(f'        "{name}": (Colours(fill: {hx(day["fill"])}, ink: {hx(day["ink"])}, bare: {hx(day["bare"])}), '
                         f'Colours(fill: {hx(night["fill"])}, ink: {hx(night["ink"])}, bare: {hx(night["bare"])})),')
        lines += ["    ]", "", "    struct Icon: Sendable {", "        let carrier: String", "        let glyph: String",
                  "        let role: String", "        /// Доля номинального размера.", "        let factor: Double", "    }", "",
                  "    /// Значки, что приложение рисует из набора (masters/icons.json).",
                  "    static let icons: [String: Icon] = ["]
        for name, family, carrier, glyph, role, factor, _flags in icons:
            if family in APP_FAMILIES:
                lines.append(f'        "{name}": Icon(carrier: "{carrier}", glyph: "{glyph}", role: "{role}", factor: {factor}),')
        sx, sy_day, blur_day, col_day = SHADOW["day"]
        _sx, sy_night, blur_night, col_night = SHADOW["night"]
        lines += ["    ]", "",
                  "    /// Стиль Б: кант и мягкая тень под формой (pt).",
                  "    enum Plate {",
                  f"        static let rimWidth = (day: {RIM_PT['day']}, night: {RIM_PT['night']})",
                  f"        static let rimAlpha = (day: {RIM_COLOUR['day'][1]}, night: {RIM_COLOUR['night'][1]})",
                  f"        static let shadowOffset = (day: {sy_day}, night: {sy_night})",
                  f"        static let shadowBlur = (day: {blur_day}, night: {blur_night})",
                  f"        static let shadowAlpha = (day: {col_day[3]}, night: {col_night[3]})",
                  "        /// Поле под тень вокруг формы.",
                  f"        static let pad = {PLATE_PAD}",
                  f"        static let minLine = {MIN_LINE_PT}",
                  "    }", ""]
    lines += ["    /// Путь из строки d (M/L/C/Z) в прямоугольнике rect при сетке grid.",
              "    static func path(_ d: String, in rect: CGRect, grid: Double = 24) -> CGPath {",
              "        let path = CGMutablePath()",
              "        let k = rect.width / grid",
              "        var nums: [Double] = []",
              "        var cmd: Character = \" \"",
              "        func point(_ i: Int) -> CGPoint { CGPoint(x: rect.minX + nums[i] * k, y: rect.minY + nums[i + 1] * k) }",
              "        func flush() {",
              "            switch cmd {",
              "            case \"M\": path.move(to: point(0))",
              "            case \"L\": path.addLine(to: point(0))",
              "            case \"C\": path.addCurve(to: point(4), control1: point(0), control2: point(2))",
              "            case \"Z\": path.closeSubpath()",
              "            default: break",
              "            }",
              "            nums = []",
              "        }",
              "        for token in d.split(separator: \" \") {",
              "            if token.count == 1, let c = token.first, \"MLCZ\".contains(c) {",
              "                if cmd != \" \" { flush() }",
              "                cmd = c",
              "            } else if let v = Double(token) {",
              "                nums.append(v)",
              "            }",
              "        }",
              "        if cmd != \" \" { flush() }",
              "        return path",
              "    }",
              "}", ""]
    return "\n".join(lines)


def kotlin_file(glyphs, carriers, palette=None, icons=()):
    lines = [
        "// Сгенерировано tools/icons/build.py из tools/icons/masters — руками не править.",
        "// Контуры на сетке 24 (носители — в своих единицах): только M/L/C/Z, абсолютные.",
        "package uz.radarmap.designsystem",
        "",
        "import android.graphics.Path",
        "import android.graphics.RectF",
        "",
        "object IconPaths {",
        "    enum class Role { STROKE, FILL }",
        "",
        "    data class Part(",
        "        val role: Role,",
        "        /** Толщина линии в единицах сетки (у заливки — 0.0). */",
        "        val width: Double,",
        "        val evenOdd: Boolean,",
        "        /** Только в стиле без плашки (контур носителя становится глифом). */",
        "        val bareOnly: Boolean,",
        "        val d: String,",
        "    )",
        "",
        "    data class Carrier(",
        "        val width: Double,",
        "        val height: Double,",
        "        /** Квадрат глифа: x, y, сторона. */",
        "        val glyphX: Double,",
        "        val glyphY: Double,",
        "        val glyphSize: Double,",
        "        val anchorBottom: Boolean,",
        "        val d: String,",
        "    )",
        "",
        "    val glyphs: Map<String, List<Part>> = mapOf(",
    ]
    for name in sorted(glyphs):
        lines.append(f'        "{name}" to listOf(')
        for part in glyph_parts(glyphs, name):
            width = float(part["width"]) if part["role"] == "stroke" else 0.0
            role_kt = "Role.STROKE" if part["role"] == "stroke" else "Role.FILL"
            lines.append(
                f'            Part(role = {role_kt}, width = {width}, evenOdd = {str(part["evenodd"]).lower()}, '
                f'bareOnly = {str(part["only"] == "bare").lower()}, d = "{d_string(part["segs"])}"),'
            )
        lines.append("        ),")
    lines += ["    )", "", "    val carriers: Map<String, Carrier> = mapOf("]
    for name in sorted(carriers):
        c = carriers[name]
        if c["shape"] is None:
            continue
        gx, gy, gs = c["glyph"]
        lines.append(
            f'        "{name}" to Carrier(width = {float(c["w"])}, height = {float(c["h"])}, '
            f'glyphX = {float(gx)}, glyphY = {float(gy)}, glyphSize = {float(gs)}, '
            f'anchorBottom = {str(c["anchor"] == "bottom").lower()}, d = "{d_string(segs_of(c["shape"], IDENTITY))}"),'
        )
    lines += ["    )", ""]
    if palette is not None:
        def argb(value):
            return "0xFF" + value.lstrip("#").upper() + ".toInt()"

        lines += [
            "    data class Colours(",
            "        val fill: Int,",
            "        val ink: Int,",
            "        /** Глиф без плашки, точка места и подпись места. */",
            "        val bare: Int,",
            "    )",
            "",
            "    data class ThemeColours(val day: Colours, val night: Colours)",
            "",
            "    /** Цветовые роли набора по теме (masters/palette.json). */",
            "    val roles: Map<String, ThemeColours> = mapOf(",
        ]
        for name, role in palette["roles"].items():
            if not all("fill" in role[th] and "ink" in role[th] for th in THEMES):
                continue
            day, night = role["day"], role["night"]
            lines.append(
                f'        "{name}" to ThemeColours('
                f'day = Colours(fill = {argb(day["fill"])}, ink = {argb(day["ink"])}, bare = {argb(day["bare"])}), '
                f'night = Colours(fill = {argb(night["fill"])}, ink = {argb(night["ink"])}, bare = {argb(night["bare"])})),'
            )
        lines += [
            "    )",
            "",
            "    data class Icon(",
            "        val carrier: String,",
            "        val glyph: String,",
            "        val role: String,",
            "        /** Доля номинального размера. */",
            "        val factor: Double,",
            "    )",
            "",
            "    /** Значки, что приложение рисует из набора (masters/icons.json). */",
            "    val icons: Map<String, Icon> = mapOf(",
        ]
        for name, family, carrier, glyph, role, factor, _flags in icons:
            if family in APP_FAMILIES:
                lines.append(
                    f'        "{name}" to Icon(carrier = "{carrier}", glyph = "{glyph}", role = "{role}", factor = {float(factor)}),'
                )
        _sx, sy_day, blur_day, col_day = SHADOW["day"]
        _sx, sy_night, blur_night, col_night = SHADOW["night"]
        lines += [
            "    )",
            "",
            "    /** Стиль Б: кант и мягкая тень под формой (dp). */",
            "    object Plate {",
            f"        const val RIM_WIDTH_DAY = {float(RIM_PT['day'])}",
            f"        const val RIM_WIDTH_NIGHT = {float(RIM_PT['night'])}",
            f"        const val RIM_ALPHA_DAY = {float(RIM_COLOUR['day'][1])}",
            f"        const val RIM_ALPHA_NIGHT = {float(RIM_COLOUR['night'][1])}",
            f"        const val SHADOW_OFFSET_DAY = {float(sy_day)}",
            f"        const val SHADOW_OFFSET_NIGHT = {float(sy_night)}",
            f"        const val SHADOW_BLUR_DAY = {float(blur_day)}",
            f"        const val SHADOW_BLUR_NIGHT = {float(blur_night)}",
            f"        const val SHADOW_ALPHA_DAY = {float(col_day[3])}",
            f"        const val SHADOW_ALPHA_NIGHT = {float(col_night[3])}",
            "        /** Поле под тень вокруг формы. */",
            f"        const val PAD = {float(PLATE_PAD)}",
            f"        const val MIN_LINE = {float(MIN_LINE_PT)}",
            "    }",
            "",
        ]
    lines += [
        "    /** Путь из строки d (M/L/C/Z) в прямоугольнике rect при сетке grid. */",
        "    fun path(d: String, rect: RectF, grid: Double = 24.0): Path {",
        "        val path = Path()",
        "        val k = rect.width() / grid.toFloat()",
        "        val nums = ArrayList<Float>(6)",
        "        var cmd = ' '",
        "        fun x(i: Int) = rect.left + nums[i] * k",
        "        fun y(i: Int) = rect.top + nums[i + 1] * k",
        "        fun flush() {",
        "            when (cmd) {",
        "                'M' -> path.moveTo(x(0), y(0))",
        "                'L' -> path.lineTo(x(0), y(0))",
        "                'C' -> path.cubicTo(x(0), y(0), x(2), y(2), x(4), y(4))",
        "                'Z' -> path.close()",
        "            }",
        "            nums.clear()",
        "        }",
        "        for (token in d.split(' ')) {",
        "            if (token.length == 1 && token[0] in \"MLCZ\") {",
        "                if (cmd != ' ') flush()",
        "                cmd = token[0]",
        "            } else {",
        "                token.toFloatOrNull()?.let { nums.add(it) }",
        "            }",
        "        }",
        "        if (cmd != ' ') flush()",
        "        return path",
        "    }",
        "}",
        "",
    ]
    return "\n".join(lines)


def svg_preview(glyphs, name):
    body = []
    for part in glyph_parts(glyphs, name):
        d = d_string(part["segs"])
        if part["role"] == "stroke":
            body.append(f'<path d="{d}" fill="none" stroke="currentColor" stroke-width="{part["width"]}" '
                        f'stroke-linecap="round" stroke-linejoin="round"/>')
        else:
            rule = ' fill-rule="evenodd"' if part["evenodd"] else ""
            body.append(f'<path d="{d}" fill="currentColor"{rule}/>')
    return ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" width="96" height="96">'
            + "".join(body) + "</svg>\n")


# ---------------------------------------------------------------- главное

def build_all():
    glyphs, _families, carriers, palette, icons = load_masters()
    jobs, manifest = [], []
    for style in STYLES:
        for theme in THEMES:
            for device, size in DEVICES.items():
                for icon in icons:
                    ops, w, h, meta = icon_ops(icon, style, theme, size, glyphs, carriers, palette)
                    for s in SCALES:
                        suffix = "" if s == 1 else f"@{s}x"
                        rel = os.path.join(style, theme, f"{icon[0]}-{device}{suffix}.png")
                        jobs.append(job(ops, w, h, s, os.path.join(OUT, rel)))
                        manifest.append(dict(meta, file=rel, device=device, scale=s))
    rasterize(jobs, "icons")
    with open(os.path.join(OUT, "manifest.json"), "w", encoding="utf-8") as handle:
        json.dump(manifest, handle, ensure_ascii=False, indent=0)
    paths = swift_file(glyphs, carriers, palette, icons)
    for target in (os.path.join(OUT, "IconPaths.swift"), APP_PATHS):
        with open(target, "w", encoding="utf-8") as handle:
            handle.write(paths)
    if os.path.isdir(os.path.join(REPO, "android")):
        write_kotlin(glyphs, carriers, palette, icons)
    os.makedirs(os.path.join(OUT, "svg"), exist_ok=True)
    for name in glyphs:
        with open(os.path.join(OUT, "svg", f"{name}.svg"), "w") as handle:
            handle.write(svg_preview(glyphs, name))
    return glyphs, carriers, palette, icons, len(jobs)


def write_kotlin(glyphs, carriers, palette, icons):
    os.makedirs(os.path.dirname(ANDROID_PATHS), exist_ok=True)
    with open(ANDROID_PATHS, "w", encoding="utf-8") as handle:
        handle.write(kotlin_file(glyphs, carriers, palette, icons))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--sheet", action="store_true", help="собрать лист сравнения стилей в docs/icons")
    parser.add_argument("--kotlin-only", action="store_true", help="только сгенерировать IconPaths.kt для Android")
    args = parser.parse_args()
    if args.kotlin_only:
        glyphs, _families, carriers, palette, icons = load_masters()
        write_kotlin(glyphs, carriers, palette, icons)
        print(f"IconPaths.kt: глифов {len(glyphs)}, носителей {len(carriers)}, значков {len(icons)} → {ANDROID_PATHS}")
        return
    glyphs, carriers, palette, icons, count = build_all()
    print(f"значков: {len(icons)}, PNG: {count}, глифов: {len(glyphs)} → {OUT}")
    if args.sheet:
        import sheet
        path = sheet.build_sheet(glyphs, carriers, palette, icons, SHEET)
        print("лист:", path)


if __name__ == "__main__":
    sys.path.insert(0, HERE)
    main()
