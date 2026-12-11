#!/usr/bin/env python3
"""Рельеф для обзора карты: тайлы высот raster-dem (terrarium) и их индекс.

Источник — Terrain Tiles на AWS Open Data (Mapzen/Tilezen): уже нарезанные
PNG 256×256 в кодировке terrarium, высота = R·256 + G + B/256 − 32768 м. Ни
GDAL, ни перепроекции: нужные тайлы скачиваются как есть, а здесь только
проверяются, складываются в каталог публикации и попадают в индекс с sha256 —
дальше их ведёт тот же путь доверия, что тайлы карты (publish_dem.sh →
publish_tileset.sh → корень выпуска → корзина → sha тайла в EngineTileGuard).

    python3 server/build_dem.py plan --dest ~/RadarMapBuild/dem/src > dem_fetch.curl
    curl --parallel --parallel-max 8 --create-dirs --fail --retry 3 -K dem_fetch.curl
    python3 server/build_dem.py build ~/RadarMapBuild/dem/src ~/RadarMapBuild/dem/publish [--webp]

Выход: <выход>/dem/<z>/<x>/<y>.<ext> и <выход>/dem_index_payload.json — его
подписывает владелец (publish_dem.sh), как индекс основы карты.

Проверка содержимого — не формальность: тайлы mapbox-кодировки или «normal»
тех же размеров прошли бы проверку заголовка, а на карте дали бы горы там, где
степь. Поэтому каждый тайл раскодируется целиком и высоты обязаны лечь в
ELEVATION_RANGE. Чужая кодировка, прочитанная как terrarium, даёт около
−32 000 м — от границ это далеко.

Только stdlib (cwebp — по желанию, для --webp). Детерминированно.
"""

import argparse
import hashlib
import json
import math
import os
import shutil
import struct
import subprocess
import sys
import time
import zlib

DEFAULT_SOURCE = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png"
# Узбекистан (55,99–73,14 в. д., 37,18–45,59 с. ш.) с горами по краям: Чаткал и
# Таласский Алатау за Чимганом, Алай и Туркестанский хребет вокруг Ферганы,
# Гиссар на юге. Та же рамка — `bounds` источника в стиле (make_style.RELIEF_BOUNDS):
# за ней движок тайлов рельефа не спрашивает вовсе.
BBOX = (55.8, 36.9, 74.0, 45.8)
MIN_ZOOM = 5
# z10 — 115 м на пиксель на широте Ташкента, как сам SRTM 3″ (90 м): выше
# данные только растягиваются, а на городском зуме рельеф уже погашен.
MAX_ZOOM = 10
# Клетка корзины индекса рельефа (tile_buckets: свой зум набора).
BUCKET_ZOOM = 7
TILE_SIZE = 256
ENCODING = "terrarium"
# Замер по всем 2 475 тайлам 11.12: −2686…7550 м. Низ — дно Каспия (ETOPO1, до
# −1000 м) в тайлах z5–z6 у западного края и одиночные провалы-пустоты SRTM до
# −2690 м в тайлах Тянь-Шаня (4–7 пикселей); верх — пик Ленина.
ELEVATION_RANGE = (-3000.0, 9000.0)

PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"


# --- Сетка тайлов -------------------------------------------------------------

def tile_xy(lon, lat, z):
    n = 1 << z
    x = int((lon + 180.0) / 360.0 * n)
    rad = math.radians(lat)
    y = int((1.0 - math.log(math.tan(rad) + 1.0 / math.cos(rad)) / math.pi) / 2.0 * n)
    return min(max(x, 0), n - 1), min(max(y, 0), n - 1)


def tile_range(bbox, z):
    """(x0, x1, y0, y1) включительно — тайлы, задевающие рамку."""
    west, south, east, north = bbox
    x0, y0 = tile_xy(west, north, z)
    x1, y1 = tile_xy(east, south, z)
    return x0, x1, y0, y1


def tiles_in(bbox, min_zoom, max_zoom):
    out = []
    for z in range(min_zoom, max_zoom + 1):
        x0, x1, y0, y1 = tile_range(bbox, z)
        out += [(z, x, y) for x in range(x0, x1 + 1) for y in range(y0, y1 + 1)]
    return out


# --- Terrarium ----------------------------------------------------------------

def terrarium_encode(metres):
    ticks = max(0, min((1 << 24) - 1, int(round((metres + 32768.0) * 256.0))))
    return (ticks >> 16) & 0xFF, (ticks >> 8) & 0xFF, ticks & 0xFF


def terrarium_decode(r, g, b):
    return r * 256.0 + g + b / 256.0 - 32768.0


# --- PNG (stdlib) -------------------------------------------------------------

def _chunk(kind, data):
    return (struct.pack(">I", len(data)) + kind + data
            + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF))


def png_encode(width, height, rgb):
    """RGB 8 бит без фильтров — для синтетики в тестах."""
    if len(rgb) != width * height * 3:
        raise ValueError("размер не сходится")
    stride = width * 3
    raw = b"".join(b"\x00" + rgb[row * stride:(row + 1) * stride] for row in range(height))
    return (PNG_SIGNATURE + _chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
            + _chunk(b"IDAT", zlib.compress(raw, 6)) + _chunk(b"IEND", b""))


def _chunks(data):
    if data[:8] != PNG_SIGNATURE:
        raise ValueError("не PNG")
    at = 8
    while at + 8 <= len(data):
        length, kind = struct.unpack_from(">I4s", data, at)
        if at + 12 + length > len(data):
            raise ValueError("PNG обрезан")
        body = data[at + 8:at + 8 + length]
        expected_crc, = struct.unpack_from(">I", data, at + 8 + length)
        if (zlib.crc32(kind + body) & 0xFFFFFFFF) != expected_crc:
            raise ValueError("PNG повреждён (CRC)")
        yield kind, body
        at += 12 + length
        if kind == b"IEND":
            return
    raise ValueError("PNG без IEND")


def png_header(data):
    """(ширина, высота, глубина, тип цвета, чересстрочность) из IHDR."""
    for kind, body in _chunks(data):
        if kind != b"IHDR" or len(body) != 13:
            raise ValueError("PNG без IHDR")
        width, height, depth, colour, _, _, interlace = struct.unpack(">IIBBBBB", body)
        return width, height, depth, colour, interlace
    raise ValueError("PNG без IHDR")


def png_rgb(data):
    """Пиксели RGB 8 бит (тип 2, 3 или 6, без чересстрочности) → (w, h, bytes)."""
    width, height, depth, colour, interlace = png_header(data)
    if depth != 8 or interlace or colour not in (2, 3, 6):
        raise ValueError(f"PNG вне формата terrarium: глубина {depth}, тип {colour}, чересстрочность {interlace}")
    palette = b""
    idat = bytearray()
    for kind, body in _chunks(data):
        if kind == b"PLTE":
            palette = body
        elif kind == b"IDAT":
            idat += body
    if colour == 3 and (not palette or len(palette) % 3 != 0):
        raise ValueError("PNG без корректной палитры PLTE")
    palette_len = len(palette) // 3
    raw = zlib.decompress(bytes(idat))
    bpp = {2: 3, 3: 1, 6: 4}[colour]
    stride = width * bpp
    if len(raw) != height * (stride + 1):
        raise ValueError("длина данных PNG не сходится")
    out = bytearray()
    prev = bytearray(stride)
    for row in range(height):
        start = row * (stride + 1)
        kind = raw[start]
        line = bytearray(raw[start + 1:start + 1 + stride])
        if kind == 1:
            for i in range(bpp, stride):
                line[i] = (line[i] + line[i - bpp]) & 0xFF
        elif kind == 2:
            for i in range(stride):
                line[i] = (line[i] + prev[i]) & 0xFF
        elif kind == 3:
            for i in range(stride):
                left = line[i - bpp] if i >= bpp else 0
                line[i] = (line[i] + ((left + prev[i]) >> 1)) & 0xFF
        elif kind == 4:
            for i in range(stride):
                a = line[i - bpp] if i >= bpp else 0
                b = prev[i]
                c = prev[i - bpp] if i >= bpp else 0
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                pred = a if pa <= pb and pa <= pc else (b if pb <= pc else c)
                line[i] = (line[i] + pred) & 0xFF
        elif kind != 0:
            raise ValueError(f"фильтр PNG {kind}")
        prev = line
        if colour == 2:
            out += line
        elif colour == 6:
            for i in range(0, stride, 4):
                out += line[i:i + 3]
        else:
            for index in line:
                if index >= palette_len:
                    raise ValueError(f"индекс палитры PNG вне диапазона: {index}")
                out += palette[index * 3:index * 3 + 3]
    return width, height, bytes(out)


def elevation_range(data):
    """(мин, макс) высоты тайла terrarium, метры."""
    _, _, rgb = png_rgb(data)
    low = high = None
    for i in range(0, len(rgb), 3):
        value = terrarium_decode(rgb[i], rgb[i + 1], rgb[i + 2])
        if low is None or value < low:
            low = value
        if high is None or value > high:
            high = value
    return low, high


# --- План скачивания ----------------------------------------------------------

def plan(dest, bbox=BBOX, min_zoom=MIN_ZOOM, max_zoom=MAX_ZOOM, source=DEFAULT_SOURCE):
    """Конфиг curl (-K): по паре url/output на тайл, уже скачанные пропущены."""
    lines = []
    for z, x, y in tiles_in(bbox, min_zoom, max_zoom):
        target = os.path.join(dest, str(z), str(x), f"{y}.png")
        if os.path.exists(target) and os.path.getsize(target) > 0:
            continue
        lines.append(f'url = "{source.format(z=z, x=x, y=y)}"')
        lines.append(f'output = "{target}"')
    return "\n".join(lines) + ("\n" if lines else "")


# --- Сборка -------------------------------------------------------------------

def check_tile(data):
    """Тайл годится: PNG 256×256 8 бит без чересстрочности. Иначе ValueError."""
    width, height, depth, colour, interlace = png_header(data)
    if (width, height) != (TILE_SIZE, TILE_SIZE):
        raise ValueError(f"размер {width}×{height}, нужен {TILE_SIZE}×{TILE_SIZE}")
    if depth != 8 or interlace or colour not in (2, 3, 6):
        raise ValueError(f"глубина {depth}, тип {colour}, чересстрочность {interlace}")


def to_webp(png_path, webp_path):
    subprocess.run(["cwebp", "-quiet", "-lossless", "-exact", "-z", "9", png_path, "-o", webp_path],
                   check=True)


def build(src, out, version, bbox=BBOX, min_zoom=MIN_ZOOM, max_zoom=MAX_ZOOM,
          webp=False, allow_missing=False):
    """Проверить скачанное и разложить для публикации; вернуть полезную
    нагрузку индекса. Нехватка тайлов — отказ (кроме allow_missing): дырка в
    рельефе на карте — пустое место, а не ошибка, но молча её не выпускаем."""
    wanted = tiles_in(bbox, min_zoom, max_zoom)
    missing = [t for t in wanted if not os.path.exists(os.path.join(src, str(t[0]), str(t[1]), f"{t[2]}.png"))]
    if missing and not allow_missing:
        head = ", ".join("/".join(map(str, t)) for t in missing[:5])
        raise SystemExit(f"не скачано {len(missing)} из {len(wanted)} тайлов (например {head}) — "
                         f"повторите curl по новому плану или --allow-missing")
    gaps = set(missing)
    present = [t for t in wanted if t not in gaps]
    if not present:
        raise SystemExit("в источнике нет ни одного тайла рамки")

    # Каждый тайл раскодируется целиком: ~0,05 с на тайл, пара минут на страну.
    low, high, relief = None, None, False
    for t in present:
        with open(os.path.join(src, str(t[0]), str(t[1]), f"{t[2]}.png"), "rb") as handle:
            data = handle.read()
        try:
            check_tile(data)
            a, b = elevation_range(data)
        except (ValueError, zlib.error) as error:
            raise SystemExit(f"тайл {'/'.join(map(str, t))} не годится: {error}")
        if a < ELEVATION_RANGE[0] or b > ELEVATION_RANGE[1]:
            raise SystemExit(f"тайл {'/'.join(map(str, t))}: высоты {a:.0f}…{b:.0f} м вне "
                             f"{ELEVATION_RANGE} — это не terrarium (mapbox? normal?)")
        low = a if low is None else min(low, a)
        high = b if high is None else max(high, b)
        relief = relief or b - a > 1.0
    if not relief:
        raise SystemExit("все тайлы плоские — источник не похож на рельеф")

    ext = "webp" if webp else "png"
    target_root = os.path.join(out, "dem")
    if os.path.exists(target_root):
        shutil.rmtree(target_root)
    tiles = {}
    total = 0
    for z, x, y in present:
        source = os.path.join(src, str(z), str(x), f"{y}.png")
        folder = os.path.join(target_root, str(z), str(x))
        os.makedirs(folder, exist_ok=True)
        target = os.path.join(folder, f"{y}.{ext}")
        if webp:
            to_webp(source, target)
        else:
            shutil.copyfile(source, target)
        with open(target, "rb") as handle:
            data = handle.read()
        tiles[f"{z}/{x}/{y}"] = {"sha256": hashlib.sha256(data).hexdigest(), "bytes": len(data)}
        total += len(data)

    payload = {"version": version, "encoding": ENCODING, "ext": ext, "tileSize": TILE_SIZE,
               "minzoom": min_zoom, "maxzoom": max_zoom, "bounds": list(bbox),
               "bucketZoom": BUCKET_ZOOM, "elevation": [round(low, 1), round(high, 1)],
               "tiles": tiles}
    with open(os.path.join(out, "dem_index_payload.json"), "w", encoding="utf-8") as handle:
        json.dump(payload, handle, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
    return payload, total, len(missing)


def style_mismatch(payload, source):
    """Чем индекс сборки расходится с источником рельефа в стиле приложения
    (make_style.relief_source). Приложение берёт зумы, рамку и кодировку из
    вшитого стиля, а не из индекса: сборка с другими --zooms/--bbox дала бы
    дыры или лишние тайлы, которые никто не запросит."""
    wanted = {"minzoom": source["minzoom"], "maxzoom": source["maxzoom"], "bounds": list(source["bounds"]),
              "encoding": source["encoding"], "tileSize": source["tileSize"]}
    return [f"{key}: в индексе {payload.get(key)!r}, в стиле {value!r}"
            for key, value in wanted.items() if payload.get(key) != value]


def _bbox(text):
    parts = tuple(float(v) for v in text.split(","))
    if len(parts) != 4 or not (parts[0] < parts[2] and parts[1] < parts[3]):
        raise argparse.ArgumentTypeError("рамка: запад,юг,восток,север")
    return parts


def _zooms(text):
    a, b = (int(v) for v in text.split("-"))
    if not 0 <= a <= b <= 15:
        raise argparse.ArgumentTypeError("зумы: 5-10")
    return a, b


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    sub = parser.add_subparsers(dest="cmd", required=True)
    for name in ("plan", "build", "count"):
        command = sub.add_parser(name)
        command.add_argument("--bbox", type=_bbox, default=BBOX)
        command.add_argument("--zooms", type=_zooms, default=(MIN_ZOOM, MAX_ZOOM))
        if name == "plan":
            command.add_argument("--dest", required=True, help="куда curl положит тайлы")
            command.add_argument("--source", default=DEFAULT_SOURCE)
        if name == "build":
            command.add_argument("src")
            command.add_argument("out")
            command.add_argument("--version", type=int, default=int(time.strftime("%y%m%d%H%M", time.gmtime())))
            command.add_argument("--webp", action="store_true", help="lossless WebP через cwebp")
            command.add_argument("--allow-missing", action="store_true")
    args = parser.parse_args(argv[1:])
    (min_zoom, max_zoom) = args.zooms
    if args.cmd == "count":
        for z in range(min_zoom, max_zoom + 1):
            x0, x1, y0, y1 = tile_range(args.bbox, z)
            print(f"z{z}: {(x1 - x0 + 1) * (y1 - y0 + 1)}")
        print(f"всего: {len(tiles_in(args.bbox, min_zoom, max_zoom))}")
        return 0
    if args.cmd == "plan":
        text = plan(os.path.expanduser(args.dest), args.bbox, min_zoom, max_zoom, args.source)
        sys.stdout.write(text)
        print(f"тайлов к скачиванию: {text.count('url = ')}", file=sys.stderr)
        return 0
    if args.webp and shutil.which("cwebp") is None:
        raise SystemExit("--webp: нет cwebp (brew install webp)")
    out_dir = os.path.expanduser(args.out)
    os.makedirs(out_dir, exist_ok=True)
    payload, total, missing = build(os.path.expanduser(args.src), out_dir, args.version,
                                    args.bbox, min_zoom, max_zoom, args.webp, args.allow_missing)
    low, high = payload["elevation"]
    print(f"рельеф v{payload['version']}: тайлов {len(payload['tiles'])} (нет {missing}), "
          f"{total / 1048576:.1f} МБ {payload['ext']}, высоты {low:.0f}…{high:.0f} м")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
