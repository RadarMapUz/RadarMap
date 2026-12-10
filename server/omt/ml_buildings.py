#!/usr/bin/env python3
"""ML-Buildings fallback pipeline for OpenMapTiles z14 tiles (Phase 6).

In rural Uzbekistan (Khorezm villages/mahallas, Karakalpakstan, regional
districts), OpenStreetMap often has zero building footprints while Microsoft
Global ML Building Footprints and Overture Maps cover almost every house.

OSM-First Fallback Principle:
- Existing OSM buildings in a z14 tile's ``building`` layer are NEVER modified,
  shrunk, or duplicated — their feature bytes are preserved verbatim.
- ML candidate polygons are filtered by area (18..25 000 m²) and confidence
  (when available), projected into z14 tile coordinates (extent 4096) with
  MVT 2.1 clockwise exterior winding, and skipped if they overlap ANY existing
  OSM building or already-accepted ML building.
- Accepted ML footprints are appended with ``render_height = 4`` (single-story
  private house height) and ``render_min_height = 0`` so ``building-flat`` and
  ``building-3d`` in ``make_style.py`` render them naturally.
- Rural z14 tiles with NO ``building`` layer at all get a fresh valid MVT v2
  ``building`` layer cleanly.

CLI modes:
    python3 server/omt/ml_buildings.py fetch --bbox 40.9,60.0,42.1,61.6 --out khorezm_ml.geojsonl.gz
    python3 server/omt/ml_buildings.py stats khorezm_ml.geojsonl.gz [--tiles out_dir/omt]
    python3 server/omt/ml_buildings.py tag out_dir/omt --ml khorezm_ml.geojsonl.gz
"""
import argparse
import csv
import gzip
import io
import json
import math
import os
import re
import struct
import sys
import urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import building_use as bu  # noqa: E402

ZOOM = bu.ZOOM
DEFAULT_EXTENT = 4096
DEFAULT_HEIGHT = 4
DEFAULT_MIN_AREA_M2 = 18.0
DEFAULT_MAX_AREA_M2 = 25000.0
DEFAULT_MIN_CONFIDENCE = 0.70

DATASET_LINKS_URL = (
    "https://minedbuildings.z5.web.core.windows.net/global-buildings/dataset-links.csv"
)
KHOREZM_BBOX = (40.9, 60.0, 42.1, 61.6)
UZBEKISTAN_BBOX = (37.1, 55.9, 45.6, 73.2)

_GRID_CELL = 128
_SUPPORTED_EXTS = (
    ".geojsonl",
    ".geojsonl.gz",
    ".geojson",
    ".geojson.gz",
    ".ndjson",
    ".ndjson.gz",
    ".csv",
    ".csv.gz",
    ".json",
    ".json.gz",
)
_MAX_LAT = 85.05112878


# --- geometry & area --------------------------------------------------------

def ring_area_m2(ring):
    """Absolute planar area of a lon/lat ring in square meters (WGS84 local)."""
    n = len(ring)
    if n < 3:
        return 0.0
    lon0 = sum(p[0] for p in ring) / n
    lat0 = sum(p[1] for p in ring) / n
    lat_rad = math.radians(lat0)
    m_lat = (111_132.92
             - 559.82 * math.cos(2.0 * lat_rad)
             + 1.175 * math.cos(4.0 * lat_rad))
    m_lon = (111_412.84 * math.cos(lat_rad)
             - 93.5 * math.cos(3.0 * lat_rad))
    acc = 0.0
    x_prev = (ring[-1][0] - lon0) * m_lon
    y_prev = (ring[-1][1] - lat0) * m_lat
    for lon, lat in ring:
        x_cur = (lon - lon0) * m_lon
        y_cur = (lat - lat0) * m_lat
        acc += x_prev * y_cur - x_cur * y_prev
        x_prev, y_prev = x_cur, y_cur
    return abs(acc) * 0.5


def polygon_area_m2(exterior, holes=()):
    """Area of a lon/lat polygon (exterior minus holes) in square meters."""
    area = ring_area_m2(exterior)
    for hole in holes:
        area -= ring_area_m2(hole)
    return max(0.0, area)


def _clean_tile_ring(pts):
    """Remove consecutive duplicate integer vertices and closing duplicate."""
    out = []
    for pt in pts:
        if not out or pt != out[-1]:
            out.append(pt)
    while len(out) > 1 and out[0] == out[-1]:
        out.pop()
    return out


def _project_ring(ring, x, y, extent, clockwise):
    """Project lon/lat ring to integer tile coordinates with requested winding."""
    pts = []
    for lon, lat in ring:
        px, py = bu.tile_point(lon, lat, x, y, extent, ZOOM)
        pts.append((int(round(px)), int(round(py))))
    cleaned = _clean_tile_ring(pts)
    if len(cleaned) < 3:
        return None
    area = bu.signed_area(cleaned)
    if area == 0.0:
        return None
    if clockwise and area < 0.0:
        cleaned.reverse()
    elif not clockwise and area > 0.0:
        cleaned.reverse()
    return cleaned


def _project_polygon(exterior, holes, x, y, extent):
    """Project lon/lat polygon to MVT 2.1 rings ([cw_outer, *ccw_holes])."""
    outer = _project_ring(exterior, x, y, extent, clockwise=True)
    if outer is None:
        return None
    poly = [outer]
    for hole in holes:
        h = _project_ring(hole, x, y, extent, clockwise=False)
        if h is not None:
            poly.append(h)
    return poly


def _orient(ax, ay, bx, by, cx, cy):
    return (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)


def _point_on_segment(px, py, ax, ay, bx, by):
    cross = (bx - ax) * (py - ay) - (by - ay) * (px - ax)
    if abs(cross) > 1e-9:
        return False
    return (min(ax, bx) - 1e-9 <= px <= max(ax, bx) + 1e-9
            and min(ay, by) - 1e-9 <= py <= max(ay, by) + 1e-9)


def _segments_strictly_cross(ax, ay, bx, by, cx, cy, dx, dy):
    if max(ax, bx) <= min(cx, dx) or max(cx, dx) <= min(ax, bx):
        return False
    if max(ay, by) <= min(cy, dy) or max(cy, dy) <= min(ay, by):
        return False
    o1 = _orient(ax, ay, bx, by, cx, cy)
    o2 = _orient(ax, ay, bx, by, dx, dy)
    if (o1 >= 0 and o2 >= 0) or (o1 <= 0 and o2 <= 0):
        return False
    o3 = _orient(cx, cy, dx, dy, ax, ay)
    o4 = _orient(cx, cy, dx, dy, bx, by)
    if (o3 >= 0 and o4 >= 0) or (o3 <= 0 and o4 <= 0):
        return False
    return True


def _point_strictly_inside(poly, px, py):
    for ring in poly:
        n = len(ring)
        for i in range(n):
            ax, ay = ring[i]
            bx, by = ring[(i + 1) % n]
            if _point_on_segment(px, py, ax, ay, bx, by):
                return False
    return bu.contains(poly, px, py)


def _ring_edges(poly):
    edges = []
    for ring in poly:
        n = len(ring)
        for i in range(n):
            ax, ay = ring[i]
            bx, by = ring[(i + 1) % n]
            edges.append((ax, ay, bx, by))
    return edges


def polygons_overlap(poly_a, box_a, poly_b, box_b):
    """True iff two tile-coordinate polygons have positive-area intersection.

    Adjacent polygons touching only along a shared edge or vertex return False;
    any interior overlap, containment, or crossing returns True.
    """
    if (box_a[2] <= box_b[0] or box_b[2] <= box_a[0]
            or box_a[3] <= box_b[1] or box_b[3] <= box_a[1]):
        return False

    # 1. Strict edge crossings (catches '+' cross shapes without interior vertices).
    edges_a = _ring_edges(poly_a)
    edges_b = _ring_edges(poly_b)
    for ax, ay, bx, by in edges_a:
        for cx, cy, dx, dy in edges_b:
            if _segments_strictly_cross(ax, ay, bx, by, cx, cy, dx, dy):
                return True

    # 2. Any vertex of A strictly inside B (or B strictly inside A).
    for ring in poly_a:
        for px, py in ring:
            if (box_b[0] < px < box_b[2] and box_b[1] < py < box_b[3]
                    and _point_strictly_inside(poly_b, px, py)):
                return True
    for ring in poly_b:
        for px, py in ring:
            if (box_a[0] < px < box_a[2] and box_a[1] < py < box_a[3]
                    and _point_strictly_inside(poly_a, px, py)):
                return True

    # 3. Interior points (catches identical polygons & inscribed polygons).
    ia_x, ia_y = bu.inner_point(poly_a)
    if (box_b[0] <= ia_x <= box_b[2] and box_b[1] <= ia_y <= box_b[3]
            and _point_strictly_inside(poly_b, ia_x, ia_y)):
        return True
    ib_x, ib_y = bu.inner_point(poly_b)
    if (box_a[0] <= ib_x <= box_a[2] and box_a[1] <= ib_y <= box_a[3]
            and _point_strictly_inside(poly_a, ib_x, ib_y)):
        return True

    # 4. Edge midpoints strictly inside the other polygon (chords on boundary).
    for ax, ay, bx, by in edges_a:
        mx, my = (ax + bx) * 0.5, (ay + by) * 0.5
        if (box_b[0] <= mx <= box_b[2] and box_b[1] <= my <= box_b[3]
                and _point_strictly_inside(poly_b, mx, my)):
            return True
    for cx, cy, dx, dy in edges_b:
        mx, my = (cx + dx) * 0.5, (cy + dy) * 0.5
        if (box_a[0] <= mx <= box_a[2] and box_a[1] <= my <= box_a[3]
                and _point_strictly_inside(poly_a, mx, my)):
            return True

    return False


# --- MVT value / layer helpers ----------------------------------------------

def _encode_value(val):
    if isinstance(val, bool):
        return bu._put_varint((7 << 3) | 0) + bu._put_varint(1 if val else 0)
    if isinstance(val, int):
        if val >= 0:
            return bu._put_varint((5 << 3) | 0) + bu._put_varint(val)
        return bu._put_varint((6 << 3) | 0) + bu._put_varint(bu._zigzag(val))
    if isinstance(val, float):
        return bu._put_varint((3 << 3) | 1) + struct.pack("<d", val)
    return bu._bytes_field(1, str(val).encode("utf-8"))


def _ensure_key(layer, key):
    try:
        return layer.keys.index(key)
    except ValueError:
        idx = len(layer.keys)
        layer.keys.append(key)
        return idx


def _ensure_value(layer, val):
    encoded = _encode_value(val)
    for idx, existing in enumerate(layer.values):
        if existing == encoded:
            return idx
        dec = bu._value(existing)
        if type(dec) is type(val) and dec == val:
            return idx
    idx = len(layer.values)
    layer.values.append(encoded)
    return idx


def _layer_to_bytes_raw(layer, raw_features):
    body = bu._bytes_field(1, layer.name.encode("utf-8"))
    for raw_feat in raw_features:
        body += bu._bytes_field(2, raw_feat)
    for key in layer.keys:
        body += bu._bytes_field(3, key.encode("utf-8"))
    for value in layer.values:
        body += bu._bytes_field(4, value)
    body += bu._put_varint(5 << 3) + bu._put_varint(layer.extent)
    body += bu._put_varint(15 << 3) + bu._put_varint(layer.version)
    return body


# --- input parsing (GeoJSONL, Microsoft CSV.GZ, Overture, WKT CSV) ----------

def _is_gzip_file(path):
    with open(path, "rb") as handle:
        return handle.read(2) == b"\x1f\x8b"


def _open_text(path):
    if _is_gzip_file(path):
        return gzip.open(path, "rt", encoding="utf-8", errors="replace")
    return open(path, "rt", encoding="utf-8", errors="replace")


def _normalize_lonlat_ring(coords):
    """Validate and strip closing duplicate from a lon/lat coordinate sequence."""
    ring = []
    for p in coords:
        if not isinstance(p, (list, tuple)) or len(p) < 2:
            return None
        try:
            lon, lat = float(p[0]), float(p[1])
        except (TypeError, ValueError):
            return None
        if not (math.isfinite(lon) and math.isfinite(lat)):
            return None
        if not (-180.0 <= lon <= 180.0 and -_MAX_LAT <= lat <= _MAX_LAT):
            return None
        pt = (lon, lat)
        if not ring or pt != ring[-1]:
            ring.append(pt)
    while len(ring) > 1 and ring[0] == ring[-1]:
        ring.pop()
    if len(ring) < 3:
        return None
    return ring


def _extract_polygons(geometry):
    """Extract [(exterior_ring, holes_tuple), ...] from GeoJSON Polygon/MultiPolygon."""
    if not isinstance(geometry, dict):
        return []
    gtype = geometry.get("type")
    coords = geometry.get("coordinates")
    if not coords:
        return []
    raw_polys = []
    if gtype == "Polygon":
        raw_polys = [coords]
    elif gtype == "MultiPolygon":
        raw_polys = coords
    else:
        return []
    out = []
    for poly_coords in raw_polys:
        if not isinstance(poly_coords, (list, tuple)) or not poly_coords:
            continue
        outer = _normalize_lonlat_ring(poly_coords[0])
        if outer is None:
            continue
        holes = []
        for raw_hole in poly_coords[1:]:
            h = _normalize_lonlat_ring(raw_hole)
            if h is not None:
                holes.append(h)
        out.append((outer, tuple(holes)))
    return out


def _extract_confidence(props):
    """Return confidence float in [0, 1+] if present; None if absent or -1 sentinel."""
    if not isinstance(props, dict):
        return None
    raw = props.get("confidence")
    if raw is not None and not isinstance(raw, bool):
        try:
            val = float(raw)
        except (TypeError, ValueError):
            val = None
        if val is not None and math.isfinite(val):
            # Microsoft Global ML Buildings uses -1.0 when confidence is unavailable.
            return val if val >= 0.0 else None

    sources = props.get("sources")
    if isinstance(sources, str) and sources.lstrip().startswith("["):
        try:
            sources = json.loads(sources)
        except ValueError:
            sources = None
    if isinstance(sources, list):
        found = []
        for src in sources:
            if not isinstance(src, dict):
                continue
            c = src.get("confidence")
            if c is None or isinstance(c, bool):
                continue
            try:
                val = float(c)
            except (TypeError, ValueError):
                continue
            if math.isfinite(val) and val >= 0.0:
                found.append(val)
        if found:
            return max(found)
    return None


_WKT_RING_RE = re.compile(r"\(([^()]+)\)")


def _parse_wkt_geometry(wkt):
    """Parse simple WKT POLYGON / MULTIPOLYGON into a GeoJSON geometry dict."""
    text = wkt.strip()
    upper = text.upper()
    if upper.startswith("POLYGON"):
        rings = []
        for match in _WKT_RING_RE.finditer(text):
            pts = []
            for pair in match.group(1).split(","):
                parts = pair.strip().split()
                if len(parts) >= 2:
                    pts.append([float(parts[0]), float(parts[1])])
            if pts:
                rings.append(pts)
        if rings:
            return {"type": "Polygon", "coordinates": rings}
    elif upper.startswith("MULTIPOLYGON"):
        # Split top-level polygon groups separated by )), ((
        inner = text[text.find("(") + 1:text.rfind(")")]
        polys = []
        for group in re.split(r"\)\s*\)\s*,\s*\(\s*\(", inner):
            rings = []
            for match in _WKT_RING_RE.finditer("(" + group.strip("() ") + ")"):
                pts = []
                for pair in match.group(1).split(","):
                    parts = pair.strip().split()
                    if len(parts) >= 2:
                        pts.append([float(parts[0]), float(parts[1])])
                if pts:
                    rings.append(pts)
            if rings:
                polys.append(rings)
        if polys:
            return {"type": "MultiPolygon", "coordinates": polys}
    return None


def _yield_json_object(obj):
    if not isinstance(obj, dict):
        return
    otype = obj.get("type")
    if otype == "Feature":
        yield obj
    elif otype == "FeatureCollection":
        for feat in obj.get("features") or ():
            if isinstance(feat, dict):
                yield feat
    elif otype in ("Polygon", "MultiPolygon"):
        yield {"type": "Feature", "geometry": obj, "properties": {}}


def _iter_features_from_stream(stream):
    """Yield GeoJSON Feature dicts from GeoJSONL, Microsoft CSV, or WKT CSV stream."""
    header = None
    geom_col = None
    conf_col = None
    for raw_line in stream:
        line = raw_line.lstrip("\x1e\ufeff").strip()
        if not line:
            continue

        # 1. Direct GeoJSON line (GeoJSONL / Microsoft Global ML .csv.gz / Overture)
        if line.startswith("{"):
            try:
                obj = json.loads(line)
            except ValueError:
                continue
            yield from _yield_json_object(obj)
            continue

        # 2. Unquoted CSV prefix before raw GeoJSON (e.g. "id,{\"type\":\"Feature\"...}")
        comma_json = line.find(",{")
        if comma_json >= 0:
            try:
                obj = json.loads(line[comma_json + 1:])
            except ValueError:
                obj = None
            if obj is not None:
                yield from _yield_json_object(obj)
                continue

        # 3. Standard CSV row (quoted GeoJSON or WKT POLYGON/MULTIPOLYGON)
        try:
            row = next(csv.reader([line]))
        except csv.Error:
            continue
        if not row:
            continue

        if header is None and not any(cell.strip().startswith("{") for cell in row):
            lower = [c.strip().lower() for c in row]
            if any(name in lower for name in ("geometry", "geom", "wkt", "geojson", "confidence")):
                header = lower
                for name in ("geometry", "geom", "wkt", "geojson"):
                    if name in header:
                        geom_col = header.index(name)
                        break
                if "confidence" in header:
                    conf_col = header.index("confidence")
                continue

        # Quoted JSON cell in CSV
        json_found = False
        for cell in row:
            c = cell.strip()
            if c.startswith("{"):
                try:
                    obj = json.loads(c)
                except ValueError:
                    continue
                for feat in _yield_json_object(obj):
                    if conf_col is not None and conf_col < len(row):
                        props = dict(feat.get("properties") or {})
                        if "confidence" not in props:
                            props["confidence"] = row[conf_col]
                            feat = dict(feat, properties=props)
                    yield feat
                json_found = True
                break
        if json_found:
            continue

        # WKT geometry cell in CSV (e.g. Google Open Buildings format)
        if geom_col is not None and geom_col < len(row):
            try:
                geom = _parse_wkt_geometry(row[geom_col])
            except ValueError:
                geom = None
            if geom is not None:
                props = {}
                if conf_col is not None and conf_col < len(row) and row[conf_col].strip():
                    props["confidence"] = row[conf_col].strip()
                yield {"type": "Feature", "geometry": geom, "properties": props}


def _collect_input_files(path):
    if not path or not os.path.exists(path):
        return []
    if os.path.isfile(path):
        return [path]
    out = []
    for root, dirs, files in os.walk(path):
        dirs[:] = sorted(d for d in dirs if not d.startswith("."))
        for name in sorted(files):
            if name.startswith("."):
                continue
            low = name.lower()
            if any(low.endswith(ext) for ext in _SUPPORTED_EXTS):
                out.append(os.path.join(root, name))
    return out


# --- MlBuildings index ------------------------------------------------------

class _LoadDescriptor:
    """Allows both ``MlBuildings.load(path, ...)`` and ``inst.load(path, ...)``."""

    def __get__(self, instance, owner=None):
        if instance is None:
            def _class_load(path, bbox=None, min_area_m2=DEFAULT_MIN_AREA_M2,
                            max_area_m2=DEFAULT_MAX_AREA_M2,
                            min_confidence=DEFAULT_MIN_CONFIDENCE):
                idx = owner()
                idx._load(path, bbox=bbox, min_area_m2=min_area_m2,
                          max_area_m2=max_area_m2, min_confidence=min_confidence)
                return idx
            return _class_load

        def _instance_load(path, bbox=None, min_area_m2=DEFAULT_MIN_AREA_M2,
                           max_area_m2=DEFAULT_MAX_AREA_M2,
                           min_confidence=DEFAULT_MIN_CONFIDENCE):
            instance._load(path, bbox=bbox, min_area_m2=min_area_m2,
                           max_area_m2=max_area_m2, min_confidence=min_confidence)
            return instance
        return _instance_load


class MlBuildings:
    """ML-detected building footprints indexed by z14 ``(x, y)`` tile coordinates."""

    load = _LoadDescriptor()

    def __init__(self):
        self.by_tile = {}
        self.count = 0
        self.files_loaded = 0
        self.dropped_area = 0
        self.dropped_confidence = 0
        self.dropped_bbox = 0
        self.dropped_invalid = 0

    def _add_polygon(self, exterior, holes, bbox, min_area_m2, max_area_m2):
        lons = [p[0] for p in exterior]
        lats = [p[1] for p in exterior]
        min_lon, max_lon = min(lons), max(lons)
        min_lat, max_lat = min(lats), max(lats)

        if bbox is not None:
            south, west, north, east = bbox
            if max_lon < west or min_lon > east or max_lat < south or min_lat > north:
                self.dropped_bbox += 1
                return False

        area = polygon_area_m2(exterior, holes)
        if area < min_area_m2 or area > max_area_m2:
            self.dropped_area += 1
            return False

        x0, y0 = bu.tile_of(min_lon, max_lat, ZOOM)
        x1, y1 = bu.tile_of(max_lon, min_lat, ZOOM)
        if (x1 - x0 + 1) * (y1 - y0 + 1) > 16:
            self.dropped_area += 1
            return False

        entry = (exterior, holes)
        for tx in range(x0, x1 + 1):
            for ty in range(y0, y1 + 1):
                self.by_tile.setdefault((tx, ty), []).append(entry)
        self.count += 1
        return True

    def _load_feature(self, feature, bbox, min_area_m2, max_area_m2, min_confidence):
        props = feature.get("properties") or {}
        conf = _extract_confidence(props)
        if conf is not None and conf < min_confidence:
            self.dropped_confidence += 1
            return

        polys = _extract_polygons(feature.get("geometry"))
        if not polys:
            self.dropped_invalid += 1
            return

        for exterior, holes in polys:
            self._add_polygon(exterior, holes, bbox, min_area_m2, max_area_m2)

    def _load(self, path, bbox=None, min_area_m2=DEFAULT_MIN_AREA_M2,
              max_area_m2=DEFAULT_MAX_AREA_M2, min_confidence=DEFAULT_MIN_CONFIDENCE):
        for filepath in _collect_input_files(path):
            with _open_text(filepath) as stream:
                for feature in _iter_features_from_stream(stream):
                    self._load_feature(feature, bbox, min_area_m2, max_area_m2, min_confidence)
            self.files_loaded += 1

    def in_tile(self, x, y, extent=DEFAULT_EXTENT):
        """Project indexed ML buildings for tile ``(x, y)`` into tile coordinates."""
        out = []
        for exterior, holes in self.by_tile.get((x, y), ()):
            poly = _project_polygon(exterior, holes, x, y, extent)
            if poly is not None:
                out.append(poly)
        return out


# --- spatial grid & z14 tile injection --------------------------------------

class _SpatialGrid:
    """Tiny cell grid in tile coordinates for O(1) polygon overlap queries."""

    def __init__(self, cell_size=_GRID_CELL):
        self._cell = cell_size
        self._items = []
        self._cells = {}

    def add(self, poly, poly_box):
        idx = len(self._items)
        self._items.append((poly, poly_box))
        c = self._cell
        gx0, gy0 = int(poly_box[0]) // c, int(poly_box[1]) // c
        gx1, gy1 = int(poly_box[2]) // c, int(poly_box[3]) // c
        for gx in range(gx0, gx1 + 1):
            for gy in range(gy0, gy1 + 1):
                self._cells.setdefault((gx, gy), []).append(idx)

    def overlaps_any(self, poly, poly_box):
        c = self._cell
        gx0, gy0 = int(poly_box[0]) // c, int(poly_box[1]) // c
        gx1, gy1 = int(poly_box[2]) // c, int(poly_box[3]) // c
        seen = set()
        for gx in range(gx0, gx1 + 1):
            for gy in range(gy0, gy1 + 1):
                bucket = self._cells.get((gx, gy))
                if not bucket:
                    continue
                for idx in bucket:
                    if idx in seen:
                        continue
                    seen.add(idx)
                    other_poly, other_box = self._items[idx]
                    if polygons_overlap(poly, poly_box, other_poly, other_box):
                        return True
        return False


def inject_tile(body: bytes, x: int, y: int, ml_index, default_height: int = DEFAULT_HEIGHT):
    """Inject non-overlapping ML buildings into a z14 MVT tile.

    Existing OSM buildings and all other layers are preserved byte-for-byte.
    If the tile has no ``building`` layer yet (rural tile), creates a valid
    MVT v2 ``building`` layer (extent 4096).

    Returns ``(updated_pbf_bytes, added_count)``.
    """
    if ml_index is None:
        return body, 0
    candidates = ml_index.by_tile.get((x, y))
    if not candidates:
        return body, 0

    try:
        parts = list(bu._fields(body))
        layers = {}
        for field, _wire, value, _raw in parts:
            if field == 3:
                layer = bu.Layer(value)
                layers.setdefault(layer.name, layer)
    except (ValueError, IndexError, UnicodeDecodeError, struct.error):
        return body, 0

    building = layers.get("building")
    created_layer = building is None
    if created_layer:
        building = bu.Layer(b"")
        building.name = "building"
        building.extent = DEFAULT_EXTENT
        building.version = 2

    extent = building.extent
    grid = _SpatialGrid()

    if not created_layer:
        for feature in building.decoded():
            if feature.type != 3:
                continue
            for poly in bu.polygons_of(bu.rings(feature.geometry)):
                grid.add(poly, bu.bbox(poly))

    accepted = []
    for exterior, holes in candidates:
        poly = _project_polygon(exterior, holes, x, y, extent)
        if poly is None:
            continue
        pbox = bu.bbox(poly)
        # Skip candidates that fall completely outside this tile's [0, extent] box.
        if pbox[2] <= 0 or pbox[0] >= extent or pbox[3] <= 0 or pbox[1] >= extent:
            continue
        if grid.overlaps_any(poly, pbox):
            continue
        grid.add(poly, pbox)
        accepted.append(poly)

    if not accepted:
        return body, 0

    rh_key = _ensure_key(building, "render_height")
    rmh_key = _ensure_key(building, "render_min_height")
    rh_val = _ensure_value(building, default_height)
    rmh_val = _ensure_value(building, 0)

    new_feature = bu.Feature(b"")
    new_feature.type = 3
    new_feature.tags = [rh_key, rh_val, rmh_key, rmh_val]
    new_feature.geometry = bu.encode_polygons(accepted)

    raw_features = list(building.features) + [new_feature.to_bytes()]
    rebuilt = _layer_to_bytes_raw(building, raw_features)

    if created_layer:
        return body + bu._bytes_field(3, rebuilt), len(accepted)

    pieces = []
    replaced = False
    for field, _wire, value, raw in parts:
        if field == 3 and not replaced and bu.Layer(value).name == "building":
            pieces.append(bu._bytes_field(3, rebuilt))
            replaced = True
        else:
            pieces.append(raw)
    return b"".join(pieces), len(accepted)


def inject_directory(root, ml_index, area=None, default_height=DEFAULT_HEIGHT, dry_run=False):
    """Patch z14 tiles in ``<root>/14/<x>/<y>.pbf`` with ML buildings.

    ``area`` (optional) is ``(south, west, north, east)``.
    Returns ``(seen_tiles, changed_tiles, total_added, bytes_before, bytes_after)``.
    """
    seen = changed = total_added = before = after = 0
    folder = os.path.join(root, str(ZOOM))
    if not os.path.isdir(folder):
        return seen, changed, total_added, before, after

    if area is not None:
        south, west, north, east = area
        x0, y0 = bu.tile_of(west, north, ZOOM)
        x1, y1 = bu.tile_of(east, south, ZOOM)

    for column in sorted(os.listdir(folder)):
        if not column.isdigit():
            continue
        x = int(column)
        if area is not None and not (x0 <= x <= x1):
            continue
        col_dir = os.path.join(folder, column)
        if not os.path.isdir(col_dir):
            continue
        for name in sorted(os.listdir(col_dir)):
            if not name.endswith(".pbf"):
                continue
            stem = name[:-4]
            if not stem.isdigit():
                continue
            y = int(stem)
            if area is not None and not (y0 <= y <= y1):
                continue
            path = os.path.join(col_dir, name)
            with open(path, "rb") as handle:
                body = handle.read()
            updated, added = inject_tile(body, x, y, ml_index, default_height=default_height)
            seen += 1
            before += len(body)
            after += len(updated)
            if added > 0:
                changed += 1
                total_added += added
                if not dry_run:
                    with open(path, "wb") as handle:
                        handle.write(updated)
    return seen, changed, total_added, before, after


# --- Bing QuadKey & Microsoft Global ML Buildings fetcher -------------------

def tile_to_quadkey(x: int, y: int, zoom: int = 9) -> str:
    out = []
    for i in range(zoom, 0, -1):
        digit = 0
        mask = 1 << (i - 1)
        if x & mask:
            digit += 1
        if y & mask:
            digit += 2
        out.append(str(digit))
    return "".join(out)


def quadkey(lat: float, lon: float, zoom: int = 9) -> str:
    n = 1 << zoom
    x, y = bu.tile_of(lon, lat, zoom=zoom)
    x = max(0, min(n - 1, x))
    y = max(0, min(n - 1, y))
    return tile_to_quadkey(x, y, zoom)


def quadkeys_for_bbox(bbox, zoom: int = 9):
    """Return sorted list of ALL Bing QuadKeys at ``zoom`` covering ``(south, west, north, east)``."""
    south, west, north, east = bbox
    n = 1 << zoom
    x0, y0 = bu.tile_of(west, north, zoom=zoom)
    x1, y1 = bu.tile_of(east, south, zoom=zoom)
    x0, x1 = max(0, min(n - 1, x0)), max(0, min(n - 1, x1))
    y0, y1 = max(0, min(n - 1, y0)), max(0, min(n - 1, y1))
    return sorted(
        tile_to_quadkey(tx, ty, zoom)
        for tx in range(x0, x1 + 1)
        for ty in range(y0, y1 + 1)
    )


def matching_dataset_urls(links_rows, bbox, zoom: int = 9):
    """Filter ``dataset-links.csv`` rows matching ``bbox`` QuadKeys (deduplicated)."""
    wanted = set(quadkeys_for_bbox(bbox, zoom=zoom))
    seen_urls = set()
    urls = []
    for row in links_rows:
        qk = (row.get("QuadKey") or "").strip()
        url = (row.get("Url") or "").strip()
        if qk in wanted and url and url not in seen_urls:
            seen_urls.add(url)
            urls.append((qk, url))
    return urls


def fetch_buildings(bbox, out_path, links_csv=None, links_url=DATASET_LINKS_URL,
                    min_area_m2=DEFAULT_MIN_AREA_M2, max_area_m2=DEFAULT_MAX_AREA_M2,
                    min_confidence=DEFAULT_MIN_CONFIDENCE, timeout=300):
    """Download Microsoft Global ML Building Footprints for ``bbox`` into ``out_path``.

    Writes filtered GeoJSONL (gzip-compressed when ``out_path`` ends with ``.gz``).
    Returns dict with summary counts.
    """
    if links_csv:
        with open(links_csv, "rt", encoding="utf-8", errors="replace") as handle:
            rows = list(csv.DictReader(handle))
    else:
        with urllib.request.urlopen(links_url, timeout=timeout) as resp:
            text = io.TextIOWrapper(resp, encoding="utf-8", errors="replace")
            rows = list(csv.DictReader(text))

    matched = matching_dataset_urls(rows, bbox, zoom=9)
    if not matched:
        raise RuntimeError(f"dataset-links.csv has no QuadKeys covering bbox {bbox}")

    parent = os.path.dirname(os.path.abspath(out_path))
    if parent:
        os.makedirs(parent, exist_ok=True)

    south, west, north, east = bbox
    written = skipped = 0
    opener = gzip.open if out_path.endswith(".gz") else open
    with opener(out_path, "wt", encoding="utf-8") as sink:
        for _qk, url in matched:
            with urllib.request.urlopen(url, timeout=max(timeout, 600)) as resp:
                raw = resp.read()
            if raw[:2] == b"\x1f\x8b":
                stream = io.TextIOWrapper(gzip.GzipFile(fileobj=io.BytesIO(raw)),
                                          encoding="utf-8", errors="replace")
            else:
                stream = io.StringIO(raw.decode("utf-8", errors="replace"))
            for feature in _iter_features_from_stream(stream):
                props = feature.get("properties") or {}
                conf = _extract_confidence(props)
                if conf is not None and conf < min_confidence:
                    skipped += 1
                    continue
                polys = _extract_polygons(feature.get("geometry"))
                if not polys:
                    skipped += 1
                    continue
                keep = False
                for exterior, holes in polys:
                    lons = [p[0] for p in exterior]
                    lats = [p[1] for p in exterior]
                    if max(lons) < west or min(lons) > east or max(lats) < south or min(lats) > north:
                        continue
                    area = polygon_area_m2(exterior, holes)
                    if min_area_m2 <= area <= max_area_m2:
                        keep = True
                        break
                if not keep:
                    skipped += 1
                    continue
                sink.write(json.dumps(feature, separators=(",", ":")) + "\n")
                written += 1

    return {
        "quadkeys": len(quadkeys_for_bbox(bbox, zoom=9)),
        "urls": len(matched),
        "written": written,
        "skipped": skipped,
        "bytes": os.path.getsize(out_path),
    }


# --- CLI --------------------------------------------------------------------

def _parse_bbox(raw):
    parts = [float(v.strip()) for v in raw.split(",")]
    if len(parts) != 4:
        raise argparse.ArgumentTypeError("bbox must be south,west,north,east (4 numbers)")
    south, west, north, east = parts
    if south > north or west > east:
        raise argparse.ArgumentTypeError("bbox requires south <= north and west <= east")
    return (south, west, north, east)


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="ML-Buildings fallback pipeline for OpenMapTiles z14 tiles"
    )
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_fetch = sub.add_parser("fetch", help="Download Microsoft ML Buildings for a bbox")
    p_fetch.add_argument("--bbox", type=_parse_bbox, required=True,
                         help="south,west,north,east (e.g. 40.9,60.0,42.1,61.6 for Khorezm)")
    p_fetch.add_argument("--out", required=True, help="Output .geojsonl or .geojsonl.gz path")
    p_fetch.add_argument("--links-csv", default=None, help="Local dataset-links.csv (skip network fetch)")
    p_fetch.add_argument("--min-area", type=float, default=DEFAULT_MIN_AREA_M2)
    p_fetch.add_argument("--max-area", type=float, default=DEFAULT_MAX_AREA_M2)
    p_fetch.add_argument("--min-confidence", type=float, default=DEFAULT_MIN_CONFIDENCE)

    p_stats = sub.add_parser("stats", help="Inspect an ML buildings file/dir (and optional tiles dry-run)")
    p_stats.add_argument("source", help="Path to .geojsonl/.geojsonl.gz/.csv.gz or directory")
    p_stats.add_argument("--bbox", type=_parse_bbox, default=None, help="Optional south,west,north,east")
    p_stats.add_argument("--tiles", default=None, help="Optional omt/ tile directory for dry-run")
    p_stats.add_argument("--min-area", type=float, default=DEFAULT_MIN_AREA_M2)
    p_stats.add_argument("--max-area", type=float, default=DEFAULT_MAX_AREA_M2)
    p_stats.add_argument("--min-confidence", type=float, default=DEFAULT_MIN_CONFIDENCE)

    p_tag = sub.add_parser("tag", help="Inject ML buildings into a directory of z14 OMT tiles in-place")
    p_tag.add_argument("root", help="Path to omt/ directory containing 14/x/y.pbf")
    p_tag.add_argument("--ml", required=True, help="Path to ML buildings file or directory")
    p_tag.add_argument("--bbox", type=_parse_bbox, default=None, help="Optional south,west,north,east")
    p_tag.add_argument("--default-height", type=int, default=DEFAULT_HEIGHT)
    p_tag.add_argument("--min-area", type=float, default=DEFAULT_MIN_AREA_M2)
    p_tag.add_argument("--max-area", type=float, default=DEFAULT_MAX_AREA_M2)
    p_tag.add_argument("--min-confidence", type=float, default=DEFAULT_MIN_CONFIDENCE)

    args = parser.parse_args(argv)

    if args.cmd == "fetch":
        res = fetch_buildings(
            args.bbox, args.out, links_csv=args.links_csv,
            min_area_m2=args.min_area, max_area_m2=args.max_area,
            min_confidence=args.min_confidence,
        )
        print(f"quadkeys={res['quadkeys']} urls={res['urls']} "
              f"written={res['written']} skipped={res['skipped']} "
              f"size={res['bytes'] / 1e6:.2f} MB -> {args.out}")
        return 0

    if args.cmd == "stats":
        ml = MlBuildings.load(
            args.source, bbox=args.bbox, min_area_m2=args.min_area,
            max_area_m2=args.max_area, min_confidence=args.min_confidence,
        )
        print(f"files={ml.files_loaded} buildings={ml.count} z14_tiles={len(ml.by_tile)} "
              f"dropped(area={ml.dropped_area}, conf={ml.dropped_confidence}, "
              f"bbox={ml.dropped_bbox}, invalid={ml.dropped_invalid})")
        if args.tiles:
            seen, changed, added, before, after = inject_directory(
                args.tiles, ml, area=args.bbox, dry_run=True
            )
            print(f"dry-run z{ZOOM}: seen={seen} would_change={changed} would_add={added} "
                  f"{before / 1e6:.2f} -> {after / 1e6:.2f} MB "
                  f"({(after - before) / max(before, 1) * 100:+.2f}%)")
        return 0

    if args.cmd == "tag":
        ml = MlBuildings.load(
            args.ml, bbox=args.bbox, min_area_m2=args.min_area,
            max_area_m2=args.max_area, min_confidence=args.min_confidence,
        )
        seen, changed, added, before, after = inject_directory(
            args.root, ml, area=args.bbox, default_height=args.default_height, dry_run=False
        )
        print(f"ml_buildings={ml.count}; z{ZOOM}: seen={seen} changed={changed} added={added}; "
              f"{before / 1e6:.2f} -> {after / 1e6:.2f} MB "
              f"({(after - before) / max(before, 1) * 100:+.2f}%)")
        return 0

    return 1


if __name__ == "__main__":
    raise SystemExit(main())
