"""Эталон ширины проезжей части по обведённым полигонам area:highway.

Для каждой дороги: точки через 10 м (без 15 м у концов — там узел), поперечный
луч ±40 м, длина куска луча внутри полигона, где лежит точка. Метка — медиана,
если точек ≥3, покрыто ≥60 % и разброс (IQR) ≤ 1,5 м.

python label_areas.py <dir с roads.geojsonl и hwareas.geojsonl>  → <dir>/area_widths.jsonl
"""
import json
import math
import os
import sys

from shapely.geometry import LineString, Point, shape
from shapely.strtree import STRtree

STEP, EDGE, RAY = 10.0, 15.0, 40.0


def scales(lat):
    return math.cos(math.radians(lat)) * 111320.0, 110540.0


def main():
    root = sys.argv[1]
    polys = []
    for line in open(os.path.join(root, "hwareas.geojsonl"), encoding="utf-8"):
        g = shape(json.loads(line)["geometry"])
        if g.is_valid and not g.is_empty:
            polys.extend(getattr(g, "geoms", [g]))
    tree = STRtree(polys)
    print("полигонов", len(polys), flush=True)
    out = open(os.path.join(root, "area_widths.jsonl"), "w", encoding="utf-8")
    seen = labelled = 0
    for line in open(os.path.join(root, "roads.geojsonl"), encoding="utf-8"):
        f = json.loads(line)
        pts = f["geometry"]["coordinates"]
        line_deg = LineString(pts)
        if not tree.query(line_deg, predicate="intersects").size:
            continue
        seen += 1
        lat0 = pts[len(pts) // 2][1]
        kx, ky = scales(lat0)
        metric = [(x * kx, y * ky) for x, y in pts]
        lm = LineString(metric)
        length = lm.length
        if length < 2 * EDGE + STEP:
            continue
        widths, total = [], 0
        d = EDGE
        while d <= length - EDGE:
            total += 1
            p = lm.interpolate(d)
            q = lm.interpolate(min(length, d + 1.0))
            r = lm.interpolate(max(0.0, d - 1.0))
            dx, dy = q.x - r.x, q.y - r.y
            n = math.hypot(dx, dy) or 1.0
            nx, ny = -dy / n, dx / n
            a = ((p.x + nx * RAY) / kx, (p.y + ny * RAY) / ky)
            b = ((p.x - nx * RAY) / kx, (p.y - ny * RAY) / ky)
            pd = Point(p.x / kx, p.y / ky)
            ray = LineString([a, b])
            for idx in tree.query(pd, predicate="within"):
                cut = ray.intersection(polys[idx])
                for part in getattr(cut, "geoms", [cut]):
                    if part.geom_type == "LineString" and part.distance(pd) < 1e-7:
                        w = math.hypot((part.coords[-1][0] - part.coords[0][0]) * kx,
                                       (part.coords[-1][1] - part.coords[0][1]) * ky)
                        if w < 2 * RAY - 1:
                            widths.append(w)
                break
            d += STEP
        if len(widths) < 3 or len(widths) < 0.6 * total:
            continue
        widths.sort()
        med = widths[len(widths) // 2]
        iqr = widths[(3 * len(widths)) // 4] - widths[len(widths) // 4]
        if iqr > 1.5 or not 3.0 <= med <= 40.0:
            continue
        out.write(json.dumps({"@id": f["properties"]["@id"], "width_area": round(med, 2), "n": len(widths),
                              "iqr": round(iqr, 2)}) + "\n")
        labelled += 1
    out.close()
    print(root, "дорог у полигонов", seen, "размечено", labelled, flush=True)


if __name__ == "__main__":
    main()
