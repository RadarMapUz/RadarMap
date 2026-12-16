"""Ширина проезжей части: учим за рубежом (теги width + обведённые area:highway),
экзамен — Узбекистан (теги width), который в обучение не входит.

Папки готовят width_extract.py (выгрузка Geofabrik → roads/houses/hwareas) и
width_labels.py (эталон по полигонам). Узбекистан — экстракт сборки.
    PYTHONPATH=server python server/train_width_abroad.py --abroad kz by ml mz --uz uz --two-way \
        --city-box 41.29,69.22,41.33,69.30 --out server/width_model_weights.py
Веса пишутся модулем .py: на Pi уходит только *.py (pi_vps.code_entries).
"""
import argparse
import json
import math
import os
import sys
from collections import defaultdict
from concurrent.futures import ProcessPoolExecutor

import numpy as np
from sklearn.ensemble import GradientBoostingRegressor
from sklearn.model_selection import GroupKFold

import build_roads
import road_metrics
import train_width_model as twm
import width_model

CELL = 0.02


def read(root):
    labels = {}
    path = os.path.join(root, "area_widths.jsonl")
    if os.path.exists(path):
        for line in open(path, encoding="utf-8"):
            row = json.loads(line)
            labels[row["@id"]] = row["width_area"]
    pieces, roads = [], []
    for raw in open(os.path.join(root, "roads.geojsonl"), encoding="utf-8"):
        raw = raw.lstrip("\x1e").strip()
        if not raw:
            continue
        feature = json.loads(raw)
        props = feature.get("properties") or {}
        geometry = feature.get("geometry") or {}
        code = build_roads.CLASS_CODES.get(props.get("highway"))
        if code is None or geometry.get("type") != "LineString":
            continue
        points = [(float(p[0]), float(p[1])) for p in geometry["coordinates"]]
        if len(points) < 2:
            continue
        props = build_roads.lanes_from_turns(props)
        flags = build_roads.flags_of(props, points, code)
        road = (code, flags, points, props.get("name") or "")
        roads.append(road)
        osm = props.get("@id") or props.get("@osm_id") or props.get("id")
        pieces.append({"id": id(road), "code": code, "oneway": bool(flags & build_roads.FLAG_ONEWAY),
                       "lanes": build_roads.lanes_of(flags) if flags & build_roads.FLAG_LANES_TAGGED else 0,
                       "name": props.get("name") or "", "points": points,
                       "maxspeed": width_model.parse_maxspeed(props.get("maxspeed")),
                       "bridge": bool(flags & build_roads.FLAG_BRIDGE),
                       "width": build_roads.parse_osm_width(props), "road": road,
                       "area_width": labels.get(osm) if osm is not None else None})
    return pieces, roads


def cell(point):
    return int(point[0] / CELL), int(point[1] / CELL)


def near_cells(points_list):
    cells = set()
    for points in points_list:
        cx, cy = cell(points[len(points) // 2])
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                cells.add((cx + dx, cy + dy))
    return cells


def dataset(root, two_way_only):
    pieces, roads = read(root)
    twm.infer_lanes(pieces, roads)
    want = []
    for p in pieces:
        label = p["width"] or p["area_width"]
        if not label or p["code"] > 7 or (two_way_only and p["oneway"]):
            continue
        want.append((p, label, "tag" if p["width"] else "area"))
    cells = near_cells([p["points"] for p, _l, _s in want])
    local = [p for p in pieces if cell(p["points"][len(p["points"]) // 2]) in cells]
    rings = []
    for ring in twm.read_houses(os.path.join(root, "houses.geojsonl")):
        if cell(ring[0]) in cells:
            rings.append(ring)
    clearance = width_model.Clearance(rings)
    hood = width_model.Neighbourhood(local)
    X = [width_model.features(p, clearance, hood) for p, _l, _s in want]
    y = [l for _p, l, _s in want]
    g = [twm.region(p) for p, _l, _s in want]
    src = [s for _p, _l, s in want]
    print(f"{root}: кусков {len(pieces)}, размеченных {len(y)} (тег {src.count('tag')}, "
          f"полигон {src.count('area')}), домов рядом {len(rings)}", flush=True)
    return np.array(X, dtype=float), np.array(y), np.array(g), np.array(src)


def regressor(n=400, depth=4, rate=0.05, leaf=20):
    return GradientBoostingRegressor(loss="absolute_error", n_estimators=n, max_depth=depth, learning_rate=rate,
                                     subsample=0.8, min_samples_leaf=leaf, random_state=7)


def score(args):
    params, X, y, g = args
    errs = []
    for tr, te in GroupKFold(n_splits=5).split(X, y, g):
        fit = regressor(**params).fit(X[tr], y[tr])
        errs.extend(np.abs(fit.predict(X[te]) - y[te]).tolist())
    errs.sort()
    return params, errs[len(errs) // 2], errs[int(0.9 * len(errs))]


def report(name, values, y):
    e = np.sort(np.abs(values - y))
    return {"name": name, "median": round(float(e[len(e) // 2]), 2), "p90": round(float(e[int(0.9 * len(e))]), 2),
            "bias": round(float(np.median(values - y)), 2)}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--abroad", nargs="+", required=True)
    ap.add_argument("--uz", required=True)
    ap.add_argument("--city-box")
    ap.add_argument("--two-way", action="store_true", help="только двусторонние, как сборка сегодня")
    ap.add_argument("--out")
    args = ap.parse_args()

    parts = [dataset(r, args.two_way) for r in args.abroad]
    X = np.vstack([p[0] for p in parts]); y = np.concatenate([p[1] for p in parts])
    g = np.concatenate([p[2] for p in parts])
    Xu, yu, gu, _su = dataset(args.uz, True)

    grid = [dict(n=n, depth=d, rate=r, leaf=l) for n in (300, 600) for d in (3, 4, 5)
            for r in (0.03, 0.06) for l in (10, 30)]
    with ProcessPoolExecutor(max_workers=os.cpu_count()) as pool:
        results = list(pool.map(score, [(p, X, y, g) for p in grid]))
    results.sort(key=lambda t: (t[1], t[2]))
    best = results[0][0]
    print("подбор (за рубежом, по районам):", [(r[0], round(r[1], 2), round(r[2], 2)) for r in results[:4]], flush=True)

    fit = regressor(**best).fit(X, y)
    pred = fit.predict(Xu)
    rule = Xu[:, width_model.FEATURES.index("rule_width")]
    cal = np.array([width_model.calibrated(list(r)) for r in Xu])
    clamped = np.array([width_model.clamp_by_gap(v, r) for v, r in zip(pred, Xu)])
    codes = Xu[:, 0].astype(int)
    print("ЭКЗАМЕН — Узбекистан, в обучении не было:")
    out = {"best": best, "train_n": int(len(y)), "exam_n": int(len(yu)), "exam": {}, "by_code": {}}
    for name, v in (("rule", rule), ("calibrated", cal), ("model", pred), ("model_clamped", clamped)):
        r = report(name, v, yu)
        out["exam"][name] = r
        print("  ", r)
    proven = []
    for c in sorted(set(codes)):
        m = codes == c
        row = {k: report(k, v[m], yu[m]) for k, v in (("rule", rule), ("calibrated", cal), ("model", clamped))}
        row["n"] = int(m.sum())
        out["by_code"][int(c)] = row
        ok = (row["n"] >= twm.MIN_CLASS_LABELS and row["model"]["median"] < min(row["rule"]["median"], row["calibrated"]["median"])
              and row["model"]["p90"] <= min(row["rule"]["p90"], row["calibrated"]["p90"]))
        if ok:
            proven.append(int(c))
        print(f"   класс {c}: n={row['n']} правило {row['rule']['median']}/{row['rule']['p90']} "
              f"поправленное {row['calibrated']['median']}/{row['calibrated']['p90']} "
              f"модель {row['model']['median']}/{row['model']['p90']} {'ДОКАЗАН' if ok else '—'}", flush=True)
    out["proven_codes"] = proven
    out["importance"] = dict(sorted(zip(width_model.FEATURES, [round(float(v), 3) for v in fit.feature_importances_]),
                                    key=lambda kv: -kv[1]))
    print("важность:", out["importance"])

    houses_ok = True
    if args.city_box and proven:
        box = tuple(float(v) for v in args.city_box.split(","))
        city, city_roads = twm.read_pieces(os.path.join(args.uz, "roads.geojsonl"), box)
        twm.infer_lanes(city, city_roads)
        hood = width_model.Neighbourhood(city)
        city = [p for p in city if p["code"] <= 7 and not p["oneway"]]
        houses = [h for h in twm.read_houses(os.path.join(args.uz, "houses.geojsonl"))
                  if box[0] <= h[0][1] <= box[2] and box[1] <= h[0][0] <= box[3]]
        clear = width_model.Clearance(houses)
        rib = {"rule": [], "calibrated": [], "model": []}
        for p in city:
            row = width_model.features(p, clear, hood)
            base = row[width_model.FEATURES.index("rule_width")]
            calv = width_model.calibrated(row)
            m = width_model.clamp_by_gap(float(fit.predict(np.array([row]))[0]), row) if int(p["code"]) in proven else calv
            # Сборка только сужает: шире правила не рисуем.
            m = min(m, base)
            for k, v in (("rule", base), ("calibrated", calv), ("model", m)):
                rib[k] += road_metrics.ribbon_rings(p["points"], p["width"] or v)
        share = {k: round(100 * road_metrics.house_share_under_ribbons(houses, v), 2) for k, v in rib.items()}
        out["houses_under_asphalt_pct"] = share
        houses_ok = share["model"] <= share["calibrated"]
        print("дома под асфальтом, %:", share, flush=True)
    out["enabled"] = bool(proven and houses_ok)
    print("РЕШЕНИЕ:", "модель включаем для классов %s" % proven if out["enabled"] else "модель НЕ включаем", flush=True)
    if args.out and out["enabled"]:
        model = fit
        stages = []
        for est in model.estimators_[:, 0]:
            t = est.tree_
            stages.append({"left": t.children_left.tolist(), "right": t.children_right.tolist(),
                           "feature": t.feature.tolist(), "threshold": [round(v, 6) for v in t.threshold.tolist()],
                           "value": [round(v[0][0], 6) for v in t.value.tolist()]})
        init = float(model.init_.predict(np.zeros((1, len(width_model.FEATURES))))[0])
        err = {str(c): out["by_code"][c]["model"]["median"] for c in proven}
        weights = {"features": list(width_model.FEATURES), "init": round(init, 6), "learning_rate": model.learning_rate,
                   "sidewalk_meters": 3.0, "stages": stages, "error_by_code": err, "proven_codes": proven,
                   "report": {k: out[k] for k in ("best", "train_n", "exam_n", "exam", "houses_under_asphalt_pct", "enabled", "proven_codes")
                              if k in out}}
        text = json.dumps(weights, ensure_ascii=False, separators=(",", ":"), default=str)
        with open(args.out, "w", encoding="utf-8") as fh:
            fh.write('"""Веса модели ширины (train_width_abroad.py). Не править руками."""\n'
                     "import json\n\nMODEL = json.loads(r'''" + text + "''')\n")
        print("записано", args.out)
    with open("width_train_report.json", "w", encoding="utf-8") as fh:
        json.dump(out, fh, ensure_ascii=False, indent=1, default=str)


if __name__ == "__main__":
    main()
