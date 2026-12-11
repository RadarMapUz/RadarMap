#!/usr/bin/env python3
"""Дополнительные контуры домов для тайлов основы z14 (OpenMapTiles).

В сёлах и части областных городов Узбекистана (например, Чалыш и пригород
Ургенча в Хорезме) в OpenStreetMap нанесены дороги, но нет контуров домов.
Этот модуль на этапе выгрузки тайлов (export_mbtiles.py) подмешивает в слой
`building` тайлов z14 проверенные внешние контуры (например, GlobalBuildingAtlas
/ Microsoft Global ML Building Footprints) ТОЛЬКО туда, где в OSM дома нет.

Правила безопасности:
- OSM всегда главный: любой внешний контур, пересекающийся с существующим домом
  OSM (по центру, вершине или ребру), отбрасывается — без двойных стен и
  мерцания (z-fighting);
- защита от воды: контур, чей центр попал в полигон слоя `water` того же тайла,
  отбрасывается;
- фильтрация шума: слишком мелкие пятна (< MIN_AREA_UNITS в координатах тайла)
  и вырожденные кольца не добавляются;
- если в тайле слоя `building` не было вовсе (пустое село в OSM), создаётся
  полноценный слой `building` (version=2, extent=4096) с `render_height` и
  `render_min_height`, чтобы `building_use.tag_tile` следом раскрасил школы,
  больницы и мечети по территориям и точкам POI.

Только stdlib (и соседний `building_use`).
"""
from array import array
import gzip
import json
import math
import os

import building_use as bu

ZOOM = bu.ZOOM
EXTENT = 4096
CLIP_MARGIN = 64        # буфер за краем тайла (~29 м на широте 41,6°)
NO_CLIP_LIMIT = 128     # почти все дома целиком внутри и не требуют отсечения
MIN_AREA_UNITS = 50.0   # ~10 м² в координатах z14 — отсекаем мусор и навесы
MAX_TILES_PER_BUILDING = 16
OVERLAP_MARGIN = 2      # ~0,9 м запас рамки для проверки касаний с OSM
DEFAULT_HEIGHT = 4      # средняя высота частного дома в регионах Узбекистана
MIN_HEIGHT = 3
MAX_HEIGHT = 150
GRID_SHIFT = 8          # сетка 16×16 ячеек по 256 единиц на тайл 4096×4096
# 1 единица тайла z14 на широте Узбекистана (~41°) ≈ 0,45 м → площадь ≈ 0,20 м².
UNIT_AREA_M2 = 0.20
# Магистрали и рельсы OpenMapTiles (не тоннели), на которые не ставим внешние контуры:
# нейросети иногда принимают фуры и тени на трассе за здания.
ROAD_CLEARANCE_BY_CLASS = {
    "motorway": 12.0,
    "trunk": 10.0,
    "primary": 8.0,
    "secondary": 6.0,
    "tertiary": 4.0,
    "busway": 6.0,
    "rail": 5.0,
    "transit": 5.0,
}
AEROWAY_BLOCK_CLASSES = {"runway", "taxiway", "apron", "helipad"}
AEROWAY_LINE_CLEARANCE = 12.0


def _sint_value(n):
    """Protobuf Value.sint_value (поле 6, zigzag) — точный формат Planetiler."""
    return bu._put_varint((6 << 3) | 0) + bu._put_varint(bu._zigzag(int(n)))


def _clamp_height(raw, allow_none=False):
    if raw is None or isinstance(raw, bool):
        return None if allow_none else DEFAULT_HEIGHT
    try:
        value = float(raw)
    except (TypeError, ValueError):
        return None if allow_none else DEFAULT_HEIGHT
    if not math.isfinite(value) or value <= 0:
        return None if allow_none else DEFAULT_HEIGHT
    return max(MIN_HEIGHT, min(MAX_HEIGHT, int(round(value))))


def _oriented_aspect(outer):
    """Отношение длины к ширине ориентированного прямоугольника контура."""
    n = len(outer)
    if n < 3:
        return 1.0
    best_d2 = 0.0
    ux, uy = 1.0, 0.0
    for i in range(n):
        a, b = outer[i - 1], outer[i]
        dx, dy = b[0] - a[0], b[1] - a[1]
        d2 = dx * dx + dy * dy
        if d2 > best_d2:
            best_d2 = d2
            ux, uy = dx, dy
    if best_d2 <= 0.0:
        return 1.0
    inv = 1.0 / math.sqrt(best_d2)
    ux *= inv
    uy *= inv
    along = [p[0] * ux + p[1] * uy for p in outer]
    across = [-p[0] * uy + p[1] * ux for p in outer]
    span_a = max(along) - min(along)
    span_b = max(across) - min(across)
    short = min(span_a, span_b)
    if short <= 1e-6:
        return 1.0
    return max(span_a, span_b) / short


def _infer_height(outer, area_units):
    """Оценка высоты здания без тега height по площади и вытянутости контура."""
    area_m2 = area_units * UNIT_AREA_M2
    if area_m2 < 45.0:
        return 3
    if area_m2 <= 350.0:
        return DEFAULT_HEIGHT
    aspect = _oriented_aspect(outer)
    if aspect >= 2.2:
        return 15 if area_m2 > 1100.0 else 12
    return 8 if area_m2 > 1100.0 else 6


def _point_segment_dist2(px, py, ax, ay, bx, by):
    dx, dy = bx - ax, by - ay
    l2 = dx * dx + dy * dy
    if l2 <= 0.0:
        return (px - ax) ** 2 + (py - ay) ** 2
    t = max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / l2))
    qx, qy = ax + t * dx, ay + t * dy
    return (px - qx) ** 2 + (py - qy) ** 2


def _polygon_hits_segment(poly, pbox, ip, a, b, clearance):
    """True, если отрезок дороги/ВПП проходит сквозь здание или вплотную к нему."""
    sxmin, sxmax = (a[0], b[0]) if a[0] <= b[0] else (b[0], a[0])
    symin, symax = (a[1], b[1]) if a[1] <= b[1] else (b[1], a[1])
    if (pbox[2] + clearance < sxmin or sxmax + clearance < pbox[0]
            or pbox[3] + clearance < symin or symax + clearance < pbox[1]):
        return False
    if bu.contains(poly, a[0], a[1]) or bu.contains(poly, b[0], b[1]):
        return True
    if _point_segment_dist2(ip[0], ip[1], a[0], a[1], b[0], b[1]) <= clearance * clearance:
        return True
    outer = poly[0]
    for i in range(len(outer)):
        if _segments_intersect(outer[i - 1], outer[i], a, b):
            return True
    return False


def _clip_edge(pts, inside, intersect):
    if not pts:
        return []
    out = []
    prev = pts[-1]
    prev_in = inside(prev)
    for cur in pts:
        cur_in = inside(cur)
        if cur_in:
            if not prev_in:
                out.append(intersect(prev, cur))
            out.append(cur)
        elif prev_in:
            out.append(intersect(prev, cur))
        prev, prev_in = cur, cur_in
    return out


def _clip_ring(ring, xmin, ymin, xmax, ymax):
    """Отсечение кольца по прямоугольнику (Сазерленд — Ходжман)."""
    def ix_x(x):
        def fn(a, b):
            dx = b[0] - a[0]
            t = (x - a[0]) / dx if dx else 0.0
            return (x, a[1] + t * (b[1] - a[1]))
        return fn

    def ix_y(y):
        def fn(a, b):
            dy = b[1] - a[1]
            t = (y - a[1]) / dy if dy else 0.0
            return (a[0] + t * (b[0] - a[0]), y)
        return fn

    pts = list(ring)
    pts = _clip_edge(pts, lambda p: p[0] >= xmin, ix_x(xmin))
    pts = _clip_edge(pts, lambda p: p[0] <= xmax, ix_x(xmax))
    pts = _clip_edge(pts, lambda p: p[1] >= ymin, ix_y(ymin))
    pts = _clip_edge(pts, lambda p: p[1] <= ymax, ix_y(ymax))
    return pts


def _clean_ring(pts, want_positive=True):
    """Округление в целые координаты тайла, удаление дублей, проверка обхода MVT."""
    ring = []
    for px, py in pts:
        pt = (int(round(px)), int(round(py)))
        if not ring or ring[-1] != pt:
            ring.append(pt)
    if len(ring) > 1 and ring[0] == ring[-1]:
        ring.pop()
    if len(ring) < 3:
        return None
    area = bu.signed_area(ring)
    if abs(area) < 1.0:
        return None
    if (area > 0) != want_positive:
        ring.reverse()
    return ring


def _cross(o, a, b):
    return (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])


def _on_segment(a, b, p):
    return (min(a[0], b[0]) <= p[0] <= max(a[0], b[0])
            and min(a[1], b[1]) <= p[1] <= max(a[1], b[1]))


def _segments_intersect(a, b, c, d):
    if max(a[0], b[0]) < min(c[0], d[0]) or max(c[0], d[0]) < min(a[0], b[0]):
        return False
    if max(a[1], b[1]) < min(c[1], d[1]) or max(c[1], d[1]) < min(a[1], b[1]):
        return False
    d1 = _cross(c, d, a)
    d2 = _cross(c, d, b)
    d3 = _cross(a, b, c)
    d4 = _cross(a, b, d)
    if ((d1 > 0 and d2 < 0) or (d1 < 0 and d2 > 0)) and ((d3 > 0 and d4 < 0) or (d3 < 0 and d4 > 0)):
        return True
    if d1 == 0 and _on_segment(c, d, a):
        return True
    if d2 == 0 and _on_segment(c, d, b):
        return True
    if d3 == 0 and _on_segment(a, b, c):
        return True
    if d4 == 0 and _on_segment(a, b, d):
        return True
    return False


def _polygons_overlap(poly_a, box_a, ip_a, poly_b, box_b, ip_b):
    """True, если два многоугольника пересекаются или вложены друг в друга."""
    if (box_a[2] < box_b[0] or box_b[2] < box_a[0]
            or box_a[3] < box_b[1] or box_b[3] < box_a[1]):
        return False
    if bu.contains(poly_b, ip_a[0], ip_a[1]) or bu.contains(poly_a, ip_b[0], ip_b[1]):
        return True
    outer_a = poly_a[0]
    outer_b = poly_b[0]
    for px, py in outer_a:
        if box_b[0] <= px <= box_b[2] and box_b[1] <= py <= box_b[3] and bu.contains(poly_b, px, py):
            return True
    for px, py in outer_b:
        if box_a[0] <= px <= box_a[2] and box_a[1] <= py <= box_a[3] and bu.contains(poly_a, px, py):
            return True
    na, nb = len(outer_a), len(outer_b)
    for i in range(na):
        a0, a1 = outer_a[i - 1], outer_a[i]
        ax0, ax1 = (a0[0], a1[0]) if a0[0] <= a1[0] else (a1[0], a0[0])
        ay0, ay1 = (a0[1], a1[1]) if a0[1] <= a1[1] else (a1[1], a0[1])
        if ax1 < box_b[0] or ax0 > box_b[2] or ay1 < box_b[1] or ay0 > box_b[3]:
            continue
        for j in range(nb):
            if _segments_intersect(a0, a1, outer_b[j - 1], outer_b[j]):
                return True
    return False


class _Grid:
    """Грубая сетка 16×16 поверх тайла для быстрого отбора кандидатов."""

    def __init__(self):
        self.cells = {}
        self.items = []

    def add(self, item, box, pad=0):
        idx = len(self.items)
        self.items.append(item)
        c0 = max(-1, (int(box[0]) - pad) >> GRID_SHIFT)
        c1 = min(16, (int(box[2]) + pad) >> GRID_SHIFT)
        r0 = max(-1, (int(box[1]) - pad) >> GRID_SHIFT)
        r1 = min(16, (int(box[3]) + pad) >> GRID_SHIFT)
        for cx in range(c0, c1 + 1):
            for cy in range(r0, r1 + 1):
                self.cells.setdefault((cx, cy), []).append(idx)

    def query(self, box, pad=0):
        if not self.items:
            return
        c0 = max(-1, (int(box[0]) - pad) >> GRID_SHIFT)
        c1 = min(16, (int(box[2]) + pad) >> GRID_SHIFT)
        r0 = max(-1, (int(box[1]) - pad) >> GRID_SHIFT)
        r1 = min(16, (int(box[3]) + pad) >> GRID_SHIFT)
        seen = set()
        for cx in range(c0, c1 + 1):
            for cy in range(r0, r1 + 1):
                for idx in self.cells.get((cx, cy), ()):
                    if idx not in seen:
                        seen.add(idx)
                        yield self.items[idx]


def _pack_ring(ring):
    """[(lon, lat), ...] → компактный array('d') для экономии памяти."""
    out = array("d")
    for pt in ring:
        out.append(float(pt[0]))
        out.append(float(pt[1]))
    return out


def _project_packed(arr, x, y, extent):
    n = len(arr)
    out = []
    for i in range(0, n, 2):
        out.append(bu.tile_point(arr[i], arr[i + 1], x, y, extent))
    return out


def _ensure_key(layer, name):
    try:
        return layer.keys.index(name)
    except ValueError:
        idx = len(layer.keys)
        layer.keys.append(name)
        return idx


def _ensure_int_value(layer, number):
    for idx, raw in enumerate(layer.values):
        val = bu._value(raw)
        if type(val) is int and val == number:
            return idx
    idx = len(layer.values)
    layer.values.append(_sint_value(number))
    return idx


class ExtraBuildings:
    """Набор дополнительных контуров зданий, разложенный по тайлам z14."""

    def __init__(self):
        self.by_tile = {}
        self.loaded = 0
        self.tiles_modified = 0
        self.buildings_added = 0
        self.skipped_osm = 0
        self.skipped_water = 0
        self.skipped_road = 0
        self.skipped_aeroway = 0
        self.skipped_small = 0

    def add_polygon(self, outer, holes=(), height=DEFAULT_HEIGHT, tile_filter=None):
        if len(outer) < 3:
            return
        if outer[0] == outer[-1]:
            outer = outer[:-1]
        if len(outer) < 3:
            return
        lons = [p[0] for p in outer]
        lats = [p[1] for p in outer]
        x0, y0 = bu.tile_of(min(lons), max(lats))
        x1, y1 = bu.tile_of(max(lons), min(lats))
        if (x1 - x0 + 1) * (y1 - y0 + 1) > MAX_TILES_PER_BUILDING:
            return
        tiles = []
        for tx in range(x0, x1 + 1):
            for ty in range(y0, y1 + 1):
                if tile_filter is None or (tx, ty) in tile_filter:
                    tiles.append((tx, ty))
        if not tiles:
            return
        packed_outer = _pack_ring(outer)
        packed_holes = []
        for h in holes:
            clean_h = h[:-1] if len(h) > 1 and h[0] == h[-1] else h
            if len(clean_h) >= 3:
                packed_holes.append(_pack_ring(clean_h))
        item = (_clamp_height(height, allow_none=True), packed_outer, tuple(packed_holes))
        for key in tiles:
            self.by_tile.setdefault(key, []).append(item)
        self.loaded += 1

    def _consume_feature(self, feature, tile_filter=None, area=None):
        props = feature.get("properties") or {}
        if props.get("source") == "osm":
            return
        geometry = feature.get("geometry") or {}
        gtype = geometry.get("type")
        coords = geometry.get("coordinates") or []
        if gtype == "Polygon":
            polys = [coords]
        elif gtype == "MultiPolygon":
            polys = coords
        else:
            return
        height = props.get("height")
        if height is None:
            height = props.get("render_height")
        for poly in polys:
            if not poly or not poly[0]:
                continue
            outer = [(float(p[0]), float(p[1])) for p in poly[0]]
            if len(outer) < 3:
                continue
            if area:
                lon0, lat0 = outer[0]
                if not (area[0] <= lon0 <= area[2] and area[1] <= lat0 <= area[3]):
                    continue
            holes = [[(float(p[0]), float(p[1])) for p in ring] for ring in poly[1:]]
            self.add_polygon(outer, holes, height=height, tile_filter=tile_filter)

    def load_file(self, path, tile_filter=None, area=None):
        """Читает .geojsonl / .geojsonl.gz / .geojson в индекс по тайлам z14."""
        if not path or not os.path.exists(path):
            return self
        opener = gzip.open if path.endswith(".gz") else open
        with opener(path, "rt", encoding="utf-8") as handle:
            first = ""
            for line in handle:
                stripped = line.lstrip("\x1e").strip()
                if stripped:
                    first = stripped
                    break
            if not first:
                return self
            # Обычный GeoJSON FeatureCollection (если файл небольшой, целиком).
            if first.startswith("{") and '"FeatureCollection"' in first and not first.endswith("}"):
                data = json.loads(first + handle.read())
                for ft in data.get("features") or ():
                    self._consume_feature(ft, tile_filter=tile_filter, area=area)
                return self
            try:
                obj = json.loads(first)
            except ValueError:
                obj = None
            if isinstance(obj, dict) and obj.get("type") == "FeatureCollection":
                for ft in obj.get("features") or ():
                    self._consume_feature(ft, tile_filter=tile_filter, area=area)
                return self
            if isinstance(obj, dict) and obj.get("type") == "Feature":
                self._consume_feature(obj, tile_filter=tile_filter, area=area)
            for line in handle:
                stripped = line.lstrip("\x1e").strip()
                if not stripped:
                    continue
                try:
                    ft = json.loads(stripped)
                except ValueError:
                    continue
                if isinstance(ft, dict) and ft.get("type") == "Feature":
                    self._consume_feature(ft, tile_filter=tile_filter, area=area)
        return self

    def merge_tile(self, body, x, y):
        """Подмешивает недостающие дома в слой `building` тайла z14.

        Если кандидатов нет или все отсеяны, возвращает `body` байт в байт.
        """
        candidates = self.by_tile.get((x, y))
        if not candidates:
            return body
        try:
            parts = list(bu._fields(body))
            layers = {}
            for field, _wire, value, _raw in parts:
                if field == 3:
                    layer = bu.Layer(value)
                    layers.setdefault(layer.name, layer)
        except (ValueError, IndexError, UnicodeDecodeError):
            return body

        building = layers.get("building")
        extent = building.extent if building is not None else EXTENT
        osm_grid = _Grid()
        if building is not None:
            for ft in building.decoded():
                if ft.type != 3:
                    continue
                for poly in bu.polygons_of(bu.rings(ft.geometry)):
                    pbox = bu.bbox(poly)
                    osm_grid.add((poly, pbox, bu.inner_point(poly)), pbox, pad=OVERLAP_MARGIN)

        water_grid = _Grid()
        water = layers.get("water")
        if water is not None:
            for ft in water.decoded():
                if ft.type != 3:
                    continue
                for wpoly in bu.polygons_of(bu.rings(ft.geometry)):
                    wbox = bu.bbox(wpoly)
                    water_grid.add((wpoly, wbox, bu.inner_point(wpoly)), wbox)

        road_grid = _Grid()
        transport = layers.get("transportation")
        if transport is not None:
            for ft in transport.decoded():
                if ft.type != 2:
                    continue
                props = transport.props(ft)
                if props.get("brunnel") == "tunnel":
                    continue
                clearance = ROAD_CLEARANCE_BY_CLASS.get(props.get("class"))
                if clearance is None:
                    continue
                pad = int(math.ceil(clearance))
                for line in bu.rings(ft.geometry):
                    for a, b in zip(line, line[1:]):
                        sbox = (min(a[0], b[0]), min(a[1], b[1]), max(a[0], b[0]), max(a[1], b[1]))
                        road_grid.add((a, b, clearance), sbox, pad=pad)

        aeroway_poly_grid = _Grid()
        aeroway_line_grid = _Grid()
        aeroway = layers.get("aeroway")
        if aeroway is not None:
            for ft in aeroway.decoded():
                cls = aeroway.props(ft).get("class")
                if cls not in AEROWAY_BLOCK_CLASSES:
                    continue
                if ft.type == 3:
                    for apoly in bu.polygons_of(bu.rings(ft.geometry)):
                        abox = bu.bbox(apoly)
                        aeroway_poly_grid.add((apoly, abox, bu.inner_point(apoly)), abox)
                elif ft.type == 2:
                    pad = int(math.ceil(AEROWAY_LINE_CLEARANCE))
                    for line in bu.rings(ft.geometry):
                        for a, b in zip(line, line[1:]):
                            sbox = (min(a[0], b[0]), min(a[1], b[1]), max(a[0], b[0]), max(a[1], b[1]))
                            aeroway_line_grid.add((a, b, AEROWAY_LINE_CLEARANCE), sbox, pad=pad)

        added_grid = _Grid()
        groups = {}
        clip_min, clip_max = -CLIP_MARGIN, extent + CLIP_MARGIN
        safe_min, safe_max = -NO_CLIP_LIMIT, extent + NO_CLIP_LIMIT

        for height, packed_outer, packed_holes in candidates:
            pts = _project_packed(packed_outer, x, y, extent)
            xs = [p[0] for p in pts]
            ys = [p[1] for p in pts]
            if max(xs) < 0 or min(xs) > extent or max(ys) < 0 or min(ys) > extent:
                continue
            if min(xs) < safe_min or max(xs) > safe_max or min(ys) < safe_min or max(ys) > safe_max:
                pts = _clip_ring(pts, clip_min, clip_min, clip_max, clip_max)
            outer = _clean_ring(pts, want_positive=True)
            outer_area = bu.signed_area(outer) if outer is not None else 0.0
            if outer is None or outer_area < MIN_AREA_UNITS:
                self.skipped_small += 1
                continue
            resolved_height = height if height is not None else _infer_height(outer, outer_area)
            poly = [outer]
            for packed_hole in packed_holes:
                hpts = _project_packed(packed_hole, x, y, extent)
                if (min(p[0] for p in hpts) < safe_min or max(p[0] for p in hpts) > safe_max
                        or min(p[1] for p in hpts) < safe_min or max(p[1] for p in hpts) > safe_max):
                    hpts = _clip_ring(hpts, clip_min, clip_min, clip_max, clip_max)
                hole = _clean_ring(hpts, want_positive=False)
                if hole is not None and abs(bu.signed_area(hole)) >= 4.0:
                    poly.append(hole)
            pbox = bu.bbox(poly)
            if pbox[2] < 0 or pbox[0] > extent or pbox[3] < 0 or pbox[1] > extent:
                continue
            ip = bu.inner_point(poly)

            in_water = False
            for wpoly, wbox, wip in water_grid.query(pbox):
                if _polygons_overlap(poly, pbox, ip, wpoly, wbox, wip):
                    in_water = True
                    break
            if in_water:
                self.skipped_water += 1
                continue

            hits_aeroway = False
            for apoly, abox, aip in aeroway_poly_grid.query(pbox):
                if _polygons_overlap(poly, pbox, ip, apoly, abox, aip):
                    hits_aeroway = True
                    break
            if not hits_aeroway:
                for sa, sb, sc in aeroway_line_grid.query(pbox, pad=int(AEROWAY_LINE_CLEARANCE)):
                    if _polygon_hits_segment(poly, pbox, ip, sa, sb, sc):
                        hits_aeroway = True
                        break
            if hits_aeroway:
                self.skipped_aeroway += 1
                continue

            hits_road = False
            for sa, sb, sc in road_grid.query(pbox, pad=12):
                if _polygon_hits_segment(poly, pbox, ip, sa, sb, sc):
                    hits_road = True
                    break
            if hits_road:
                self.skipped_road += 1
                continue

            hits_osm = False
            for opoly, obox, oip in osm_grid.query(pbox, pad=OVERLAP_MARGIN):
                if _polygons_overlap(poly, pbox, ip, opoly, obox, oip):
                    hits_osm = True
                    break
            if hits_osm:
                self.skipped_osm += 1
                continue

            hits_added = False
            for apoly, abox, aip in added_grid.query(pbox):
                if _polygons_overlap(poly, pbox, ip, apoly, abox, aip):
                    hits_added = True
                    break
            if hits_added:
                continue

            added_grid.add((poly, pbox, ip), pbox)
            groups.setdefault(resolved_height, []).append(poly)
            self.buildings_added += 1

        if not groups:
            return body

        had_building = building is not None
        if not had_building:
            building = bu.Layer(b"")
            building.name = "building"
            building.extent = EXTENT
            building.version = 2
            features = []
        else:
            features = building.decoded()

        rh_key = _ensure_key(building, "render_height")
        rmh_key = _ensure_key(building, "render_min_height")
        rmh_val = _ensure_int_value(building, 0)

        for height, polys in sorted(groups.items()):
            rh_val = _ensure_int_value(building, height)
            feat = bu.Feature(b"")
            feat.type = 3
            feat.tags = [rh_key, rh_val, rmh_key, rmh_val]
            feat.geometry = bu.encode_polygons(polys)
            features.append(feat)

        rebuilt = building.to_bytes(features)
        self.tiles_modified += 1
        if not had_building:
            return body + bu._bytes_field(3, rebuilt)
        pieces, done = [], False
        for field, _wire, value, raw in parts:
            if field == 3 and not done and bu.Layer(value).name == "building":
                pieces.append(bu._bytes_field(3, rebuilt))
                done = True
            else:
                pieces.append(raw)
        return b"".join(pieces)


def load_extra_buildings(paths, tile_filter=None, area=None):
    out = ExtraBuildings()
    for path in paths or ():
        out.load_file(path, tile_filter=tile_filter, area=area)
    return out
