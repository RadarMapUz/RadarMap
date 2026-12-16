#!/usr/bin/env python3
"""Контуры проезжей части из OSM (area:highway=primary и т. п.).

Главные проспекты обводятся людьми в OSM по снимкам (владелец, 16.12.2026:
«ручная геометрия для главных проспектов»). Где контур есть, правда — он:
асфальт и бордюр рисуются по нему, ось дороги переносится на его середину,
ширина берётся по нему, а угаданное рядом (разделительные из зазора, заливки
щелей, бордюры углов) не строится — там стоят островки, обведённые в OSM.

Только stdlib, как весь server/.
"""
import json
import math
from collections import defaultdict

import surface_check

LAT_METERS = 111_320.0
# Вид поверхности: контур проезжей части из OSM. Приложение вид не знает и
# пропускает; рисует его стиль (radar-carriageway).
AREA_CARRIAGEWAY = 19
# Значение area:highway → код класса дороги (build_roads.CLASS_CODES).
TAG_CODES = {
    "motorway": 1, "trunk": 2, "primary": 3, "secondary": 4, "tertiary": 5,
    "residential": 6, "unclassified": 6, "living_street": 6, "service": 7,
}
STEP_METERS = 3.0          # шаг выборки поперечников вдоль оси
REACH_METERS = 30.0        # поперечник ищет кромку не дальше
INSIDE_SHARE = 0.7         # ось лежит в контуре — переносим
WIDTH_PERCENTILE = 0.25    # ширина ленты — нижняя четверть поперечников
WIDTH_MIN_METERS, WIDTH_MAX_METERS = 3.0, 40.0
SMOOTH = 5                 # скользящее среднее сдвига, точек
PLAIN_SECTION = 1.2        # поперечник шире обычного на столько — там карман или устье
ZONE_METERS = 8.0          # угаданное ближе к контуру не строится
CELL_DEGREES = 0.002


def _xy(point, lat0):
    return (point[0] * LAT_METERS * math.cos(math.radians(lat0)), point[1] * LAT_METERS)


def _lonlat(xy, lat0):
    return (xy[0] / (LAT_METERS * math.cos(math.radians(lat0))), xy[1] / LAT_METERS)


def _inside(point, ring):
    x, y = point
    hit = False
    for (x0, y0), (x1, y1) in zip(ring, ring[1:] + ring[:1]):
        if (y0 > y) != (y1 > y) and x < x0 + (y - y0) * (x1 - x0) / (y1 - y0):
            hit = not hit
    return hit


def _rings_of(geometry):
    kind, coords = geometry.get("type"), geometry.get("coordinates") or []
    if kind == "Polygon":
        return [coords[0]] if coords else []
    if kind == "MultiPolygon":
        return [poly[0] for poly in coords if poly]
    if kind == "LineString" and len(coords) > 3 and coords[0] == coords[-1]:
        return [coords]
    return []


def collect(source_path):
    """[(код класса, кольцо)] из экстракта местности."""
    out = []
    try:
        handle = open(source_path, encoding="utf-8")
    except (OSError, TypeError):
        return out
    with handle:
        for line in handle:
            line = line.lstrip("\x1e").strip()
            if not line or "area:highway" not in line:
                continue
            try:
                feature = json.loads(line)
            except ValueError:
                continue
            code = TAG_CODES.get((feature.get("properties") or {}).get("area:highway"))
            if code is None:
                continue
            for ring in _rings_of(feature.get("geometry") or {}):
                ring = [tuple(p[:2]) for p in ring]
                if len(ring) > 3 and ring[0] == ring[-1]:
                    ring = ring[:-1]
                if len(ring) >= 3 and surface_check.defect(ring, shape_checks=False) is None:
                    out.append((code, ring))
    return out


class Index:
    """Контуры по клеткам: какой контур под точкой, далеко ли до ближайшего."""

    def __init__(self, carriageways):
        self.items = list(carriageways)
        self.cells = defaultdict(set)
        for number, (_code, ring) in enumerate(self.items):
            xs, ys = [p[0] for p in ring], [p[1] for p in ring]
            for cx in range(int(min(xs) / CELL_DEGREES) - 1, int(max(xs) / CELL_DEGREES) + 2):
                for cy in range(int(min(ys) / CELL_DEGREES) - 1, int(max(ys) / CELL_DEGREES) + 2):
                    self.cells[(cx, cy)].add(number)

    def near(self, point):
        return self.cells.get((int(point[0] / CELL_DEGREES), int(point[1] / CELL_DEGREES)), ())

    def containing(self, point):
        for number in self.near(point):
            if _inside(point, self.items[number][1]):
                return number
        return None

    def distance(self, point):
        """Метры до ближайшего контура (0 — внутри); бесконечность, если рядом нет."""
        best = float("inf")
        for number in self.near(point):
            ring = self.items[number][1]
            if _inside(point, ring):
                return 0.0
            lat0 = point[1]
            p = _xy(point, lat0)
            for a, b in zip(ring, ring[1:] + ring[:1]):
                best = min(best, _segment_distance(p, _xy(a, lat0), _xy(b, lat0)))
        return best


def _segment_distance(p, a, b):
    dx, dy = b[0] - a[0], b[1] - a[1]
    length = dx * dx + dy * dy
    t = 0.0 if length == 0 else max(0.0, min(1.0, ((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / length))
    return math.hypot(p[0] - a[0] - t * dx, p[1] - a[1] - t * dy)


def _ray_hit(origin, direction, ring, lat0):
    """Расстояние по лучу до первой кромки кольца (метры) или None."""
    o = _xy(origin, lat0)
    best = None
    for a, b in zip(ring, ring[1:] + ring[:1]):
        pa, pb = _xy(a, lat0), _xy(b, lat0)
        ex, ey = pb[0] - pa[0], pb[1] - pa[1]
        det = direction[0] * (-ey) - direction[1] * (-ex)
        if abs(det) < 1e-12:
            continue
        rx, ry = pa[0] - o[0], pa[1] - o[1]
        t = (rx * (-ey) - ry * (-ex)) / det
        u = (direction[0] * ry - direction[1] * rx) / det
        if 0.0 <= u <= 1.0 and 0.0 < t <= REACH_METERS and (best is None or t < best):
            best = t
    return best


def _walk(points, step):
    """[(точка, единичное направление в метрах, путь)] вдоль ломаной."""
    lat0 = points[0][1]
    out, travelled, target = [], 0.0, 0.0
    for a, b in zip(points, points[1:]):
        pa, pb = _xy(a, lat0), _xy(b, lat0)
        piece = math.hypot(pb[0] - pa[0], pb[1] - pa[1])
        if piece <= 0:
            continue
        direction = ((pb[0] - pa[0]) / piece, (pb[1] - pa[1]) / piece)
        while target <= travelled + piece:
            share = (target - travelled) / piece
            out.append(((a[0] + (b[0] - a[0]) * share, a[1] + (b[1] - a[1]) * share), direction, target))
            target += step
        travelled += piece
    return out


def fit(points, index):
    """Ось и ширина ленты по контуру → (новые точки, ширина) или None.

    Концы оси остаются на месте: в них узлы сети. Ширина — нижняя четверть
    поперечников: у кармана и у устья перекрёстка контур раздаётся, и средняя
    ширина вылезла бы за бордюр. Сдвиг к середине берётся только там, где
    поперечник не шире обычного (без кармана), между такими местами —
    плавно: карман внутри контура не утягивает ось к себе."""
    if len(points) < 2:
        return None
    lat0 = points[0][1]
    samples = _walk(points, STEP_METERS)
    if len(samples) < 3:
        return None
    sections = []
    for spot, direction, _along in samples:
        number = index.containing(spot)
        left = (-direction[1], direction[0])
        if number is None:
            sections.append(None)
            continue
        ring = index.items[number][1]
        dl = _ray_hit(spot, left, ring, lat0)
        dr = _ray_hit(spot, (-left[0], -left[1]), ring, lat0)
        sections.append(None if dl is None or dr is None else ((dl - dr) / 2.0, dl + dr))
    good = [s for s in sections if s is not None]
    if len(good) < INSIDE_SHARE * len(sections):
        return None
    widths = sorted(width for _shift, width in good)
    width = widths[int(len(widths) * WIDTH_PERCENTILE)]
    plain = [s[0] if s is not None and s[1] <= PLAIN_SECTION * width else None for s in sections]
    known = [i for i, value in enumerate(plain) if value is not None]
    if not known:
        return None
    shifts = []
    for i in range(len(plain)):
        if plain[i] is not None:
            shifts.append(plain[i])
            continue
        before = max((k for k in known if k < i), default=None)
        after = min((k for k in known if k > i), default=None)
        if before is None or after is None:
            shifts.append(plain[before if after is None else after])
        else:
            share = (i - before) / (after - before)
            shifts.append(plain[before] + (plain[after] - plain[before]) * share)
    half = SMOOTH // 2
    smooth = [sum(shifts[max(0, i - half):i + half + 1]) / len(shifts[max(0, i - half):i + half + 1])
              for i in range(len(shifts))]
    middle = []
    for (spot, direction, _along), shift in list(zip(samples, smooth))[1:]:
        left = (-direction[1], direction[0])
        p = _xy(spot, lat0)
        middle.append(_lonlat((p[0] + left[0] * shift, p[1] + left[1] * shift), lat0))
    end = _xy(points[-1], lat0)
    while middle and math.dist(_xy(middle[-1], lat0), end) < 1.0:
        middle.pop()
    width = max(WIDTH_MIN_METERS, min(WIDTH_MAX_METERS, width))
    return [points[0]] + middle + [points[-1]], round(width, 1)


def inside_share(points, index):
    """Доля оси внутри контуров проезжей части."""
    samples = _walk(points, STEP_METERS) if len(points) >= 2 else []
    if not samples:
        return 0.0
    return sum(index.containing(spot) is not None for spot, _d, _a in samples) / len(samples)


def near_any(index, shape):
    """Фигура рядом с контуром (угаданное там не строится)."""
    if not shape:
        return False
    xs = [p[0] for p in shape]
    ys = [p[1] for p in shape]
    centre = (sum(xs) / len(xs), sum(ys) / len(ys))
    return index.distance(centre) <= ZONE_METERS
