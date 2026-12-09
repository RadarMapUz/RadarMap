#!/usr/bin/env python3
"""Проверка значков по пикселям, без глаз: читает out/manifest.json и PNG генератора.

    python3 tools/icons/check.py [--style a|b|c|all] [--scales 2,3] [--verbose]

Правила (план 03.12, 5.5):
  * глиф к плашке ≥ 4,5:1 (у стиля без плашки «плашка» — ореол цвета земли);
  * плашка к карте ≥ 3:1 на тех цветах, где семейство живёт (masters/palette.json → gate):
    засчитывается лучшее из заливки и канта — кант для того и нужен;
  * ни один значок не красный (тон 0–15° или 345–360°, насыщенность ≥ 0,45), кроме тревоги и
    значков, чей цвет типа красный (флаг red: камера и ДТП — правило карты 09.12);
  * симметрия альфы по вертикальной оси, где мастер помечен sym;
  * в машине значок с глифом не меньше 20 pt.
Выход 1 при любом нарушении.
"""
import argparse
import colorsys
import json
import math
import os
import sys
from collections import Counter

from PIL import Image, ImageFilter

HERE = os.path.dirname(os.path.abspath(__file__))
GLYPH_MIN, PLATE_MIN, CAR_MIN_PT = 4.5, 3.0, 20
RED_SHARE, SYM_TOLERANCE = 0.03, 0.03
# Доля канта в полосе края: ночной кант 1,25 pt внутри формы — около четверти полосы.
RIM_SHARE = 0.2


def channel(c):
    c /= 255
    return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4


def luminance(rgb):
    r, g, b = rgb
    return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b)


def contrast(a, b):
    la, lb = sorted((luminance(a), luminance(b)))
    return (lb + 0.05) / (la + 0.05)


def hex_rgb(h):
    h = h.lstrip("#")
    return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4))


def dominant(pixels):
    """Самый частый цвет (корзины по 8 уровней на канал), усреднённый внутри корзины."""
    if not pixels:
        return None, 0
    buckets = Counter((r >> 3, g >> 3, b >> 3) for r, g, b in pixels)
    key, count = buckets.most_common(1)[0]
    inside = [p for p in pixels if (p[0] >> 3, p[1] >> 3, p[2] >> 3) == key]
    return tuple(round(sum(c[i] for c in inside) / len(inside)) for i in range(3)), count


def is_red(rgb):
    h, s, v = colorsys.rgb_to_hsv(*(c / 255 for c in rgb))
    h *= 360
    return (h <= 15 or h >= 345) and s >= 0.45 and v >= 0.35


def pixels(image):
    return list(getattr(image, "get_flattened_data", image.getdata)())


def analyse(image, entry, scale):
    """Цвета значка, как их видит глаз: заливка, кант, глиф (или ореол и глиф)."""
    rgba = image.convert("RGBA")
    alpha = rgba.getchannel("A")
    solid = alpha.point(lambda a: 255 if a >= 250 else 0)
    k = math.ceil(max(entry["rim_pt"], 0.5) * scale) + 1
    inner = solid.filter(ImageFilter.MinFilter(2 * k + 1))
    data = pixels(rgba)
    solid_px = [p[:3] for p, m in zip(data, pixels(solid)) if m]
    inner_px = [p[:3] for p, m in zip(data, pixels(inner)) if m]
    band_px = [p[:3] for p, m, n in zip(data, pixels(solid), pixels(inner)) if m and not n]
    out = {"solid": solid_px, "alpha": alpha}
    if entry["bare"]:
        halo = hex_rgb(entry["halo"])
        marks = [p for p in solid_px if contrast(p, halo) >= 1.2]
        out["plate"], _ = halo, 0
        out["glyph"], count = dominant(marks)
        out["glyph_share"] = count / max(len(solid_px), 1)
        out["rim"] = None
        return out
    fill, _ = dominant(inner_px or solid_px)
    out["plate"] = fill
    marks = [p for p in inner_px if contrast(p, fill) >= 1.2]
    out["glyph"], count = dominant(marks)
    out["glyph_share"] = count / max(len(inner_px), 1)
    ring = [p for p in band_px if contrast(p, fill) >= 1.3]
    out["rim"] = dominant(ring)[0] if band_px and len(ring) >= RIM_SHARE * len(band_px) else None
    return out


def check_entry(entry, root, scale):
    """Нарушения и справка по одному PNG."""
    path = os.path.join(root, entry["file"])
    image = Image.open(path)
    found = analyse(image, entry, scale)
    errors, notes = [], []
    if not entry["noglyph"] or entry["bare"]:
        if found["glyph"] is None or found["glyph_share"] < 0.01:
            errors.append("глиф не найден")
        else:
            ratio = contrast(found["glyph"], found["plate"])
            if ratio < GLYPH_MIN:
                errors.append(f"глиф к {'ореолу' if entry['bare'] else 'плашке'} {ratio:.2f}:1 < {GLYPH_MIN}")
    if not entry["bare"]:
        for name, colour in zip(entry["gate_names"], entry["gate"]):
            m = hex_rgb(colour)
            best = max(contrast(found["plate"], m), contrast(found["rim"], m) if found["rim"] else 0)
            if best < PLATE_MIN:
                errors.append(f"плашка к карте «{name}» {best:.2f}:1 < {PLATE_MIN}")
        for name, colour in entry["info"].items():
            if name in entry["gate_names"]:
                continue
            m = hex_rgb(colour)
            best = max(contrast(found["plate"], m), contrast(found["rim"], m) if found["rim"] else 0)
            if best < PLATE_MIN:
                notes.append(f"{name} {best:.1f}")
    reds = sum(1 for p in found["solid"] if is_red(p))
    if not (entry["alert"] or entry.get("red")) and reds > RED_SHARE * max(len(found["solid"]), 1):
        errors.append(f"красный не у тревоги и не у камеры ({100 * reds / len(found['solid']):.0f}% пикселей)")
    if entry["sym"]:
        alpha = found["alpha"]
        mirror = alpha.transpose(Image.FLIP_LEFT_RIGHT)
        diff = sum(abs(a - b) for a, b in zip(pixels(alpha), pixels(mirror))) / (255 * alpha.width * alpha.height)
        if diff > SYM_TOLERANCE:
            errors.append(f"несимметричен ({diff:.3f})")
    if entry["device"] == "car" and not entry["noglyph"] and entry["size_pt"] * entry["factor"] < CAR_MIN_PT:
        errors.append(f"в машине {entry['size_pt'] * entry['factor']:.1f} pt < {CAR_MIN_PT}")
    return errors, notes


def run(manifest_path, style=None, scales=(2, 3), verbose=False, stream=sys.stdout):
    root = os.path.dirname(manifest_path)
    manifest = json.load(open(manifest_path, encoding="utf-8"))
    entries = [e for e in manifest if e["scale"] in scales and (style is None or e["style"] == style)]
    failures, by_style, notes_count = [], Counter(), Counter()
    for entry in entries:
        errors, notes = check_entry(entry, root, entry["scale"])
        tag = f"{entry['style']}/{entry['theme']}/{entry['name']}-{entry['device']}@{entry['scale']}x"
        for error in errors:
            failures.append(f"{tag}: {error}")
            by_style[entry["style"]] += 1
        if notes:
            notes_count[entry["style"]] += 1
            if verbose:
                print(f"  справка {tag}: ниже 3:1 вне своих фонов — {', '.join(notes)}", file=stream)
    for line in failures:
        print("НАРУШЕНИЕ", line, file=stream)
    styles = sorted({e["style"] for e in entries})
    for s in styles:
        total = sum(1 for e in entries if e["style"] == s)
        print(f"стиль {s}: проверено {total}, нарушений {by_style[s]}, "
              f"ниже 3:1 вне своих фонов (справка) {notes_count[s]}", file=stream)
    return 1 if failures else 0


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--manifest", default=os.path.join(HERE, "out", "manifest.json"))
    # Стиль выбран (Б, план 09.12): по умолчанию проверяется он; А ночью у дороги не даёт 3:1 — справкой --style all.
    parser.add_argument("--style", choices=("a", "b", "c", "all"), default="b")
    # @1x не проверяется: у iPhone экраны @2x/@3x, а на 1x линия 1,3 pt — сплошное сглаживание,
    # и «цвет глифа» становится смесью с плашкой. Справкой: --scales 1.
    parser.add_argument("--scales", default="2,3")
    parser.add_argument("--verbose", action="store_true")
    args = parser.parse_args()
    if not os.path.exists(args.manifest):
        sys.exit("нет out/manifest.json — сначала python3 tools/icons/build.py")
    sys.exit(run(args.manifest, None if args.style == "all" else args.style, tuple(int(v) for v in args.scales.split(",")), args.verbose))


if __name__ == "__main__":
    main()
