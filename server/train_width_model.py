"""Обучение модели ширины проезжей части (width_model.py) — на маке, не на сервере.

    python3 -m venv ~/mlenv && ~/mlenv/bin/pip install scikit-learn numpy
    ~/mlenv/bin/python server/train_width_model.py \\
        --tagged roads_tag.geojsonl --houses houses.geojsonl --city roads_city.geojsonl \\
        --city-box 41.29,69.22,41.33,69.30 [--out server/width_model.json]

--tagged — roads.geojsonl страны целиком (долго) или только тегнутые дороги и их
соседи по кварталу; --houses — houses.geojsonl (достаточно домов рядом с ними и
городской рамки). Данные те же экстракты OSM, что у сборки (update_roads.sh). Эталон — теги
width / width:carriageway двусторонних дорог (--tagged: они и их соседи по
кварталу); признаки — те же, что считает сборка (width_model.features).

Проверка — по РАЙОНАМ: клетки 0,1°, перекрёстная проверка по группам клеток,
чтобы куски одной улицы не попадали и в обучение, и в проверку. Сравнение с
нынешним правилом (полосы × ширина полосы класса) — ошибка ширины в метрах
(медиана, 90-й процентиль) на спрятанных кусках.

Второй критерий — «дома под асфальтом»: на кусках городской рамки (--city)
считаем долю площади домов под полотнами правила и под полотнами модели. Модель
включается (файл весов пишется в --out) только если она лучше по ошибке ширины
И не увеличивает эту долю. Иначе файл не пишется, как у модели полос.
"""
import argparse
import json
import math
import os
import sys

import numpy as np
from sklearn.ensemble import GradientBoostingRegressor
from sklearn.model_selection import GroupKFold

import build_roads
import lane_inference
import road_metrics
import width_model

REGION_DEGREES = 0.1
FOLDS = 5
# Класс дорог доверяем модели, только если на нём хотя бы столько размеченных
# кусков: медиана по десятку точек — не доказательство (класс 3 — 8, класс 2 — 3).
MIN_CLASS_LABELS = 15


def read_pieces(path, box=None):
    """Куски дорог из экстракта OSM → список словарей width_model + кортежи для вывода полос."""
    pieces, roads = [], []
    for raw in open(path, encoding="utf-8"):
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
        mid = points[len(points) // 2]
        if box and not (box[0] <= mid[1] <= box[2] and box[1] <= mid[0] <= box[3]):
            continue
        props = build_roads.lanes_from_turns(props)
        flags = build_roads.flags_of(props, points, code)
        road = (code, flags, points, props.get("name") or "")
        roads.append(road)
        pieces.append({"id": id(road), "code": code, "oneway": bool(flags & build_roads.FLAG_ONEWAY),
                       "lanes": build_roads.lanes_of(flags) if flags & build_roads.FLAG_LANES_TAGGED else 0,
                       "name": props.get("name") or "", "points": points,
                       "maxspeed": width_model.parse_maxspeed(props.get("maxspeed")),
                       "bridge": bool(flags & build_roads.FLAG_BRIDGE),
                       "width": build_roads.parse_osm_width(props), "road": road})
    return pieces, roads


def infer_lanes(pieces, roads):
    """Как сборка: где тега полос нет, берём голосование соседей (apply_lane_inference)."""
    guessed = lane_inference.infer_lanes(
        [r for r in roads if not r[1] & build_roads.FLAG_LINK], build_roads.lanes_of,
        lambda flags: flags & build_roads.FLAG_LANES_TAGGED, lambda flags: flags & build_roads.FLAG_ONEWAY)
    for piece in pieces:
        if not piece["lanes"] and id(piece["road"]) in guessed:
            piece["lanes"] = guessed[id(piece["road"])][0]
    return len(guessed)


def read_houses(path):
    rings = []
    for raw in open(path, encoding="utf-8"):
        raw = raw.lstrip("\x1e").strip()
        if not raw:
            continue
        geometry = (json.loads(raw).get("geometry") or {})
        polygons = ([geometry["coordinates"]] if geometry.get("type") == "Polygon"
                    else geometry["coordinates"] if geometry.get("type") == "MultiPolygon" else [])
        for polygon in polygons:
            ring = [(p[0], p[1]) for p in polygon[0]]
            if len(ring) > 3:
                rings.append(ring[:-1])
    return rings


def region(piece):
    lon, lat = piece["points"][len(piece["points"]) // 2]
    return int(lon / REGION_DEGREES) * 10_000 + int(lat / REGION_DEGREES)


def stats(errors):
    errors = sorted(errors)
    return (round(errors[len(errors) // 2], 2), round(errors[min(len(errors) - 1, int(0.9 * len(errors)))], 2))


def regressor():
    return GradientBoostingRegressor(loss="absolute_error", n_estimators=120, max_depth=3, learning_rate=0.08,
                                     subsample=0.8, min_samples_leaf=5, random_state=7)


def export(model, report):
    stages = []
    for estimator in model.estimators_[:, 0]:
        t = estimator.tree_
        stages.append({"left": t.children_left.tolist(), "right": t.children_right.tolist(),
                       "feature": t.feature.tolist(), "threshold": [round(v, 6) for v in t.threshold.tolist()],
                       "value": [round(v[0][0], 6) for v in t.value.tolist()]})
    init = float(model.init_.predict(np.zeros((1, len(width_model.FEATURES))))[0])
    return {"features": list(width_model.FEATURES), "init": round(init, 6), "learning_rate": model.learning_rate,
            "sidewalk_meters": 3.0, "stages": stages, "error_by_code": report["error_by_code"], "proven_codes": report["proven_codes"],
            "report": report}


def clamp(row, value):
    return width_model.clamp_by_gap(value, row)


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--tagged", required=True)
    parser.add_argument("--houses", required=True)
    parser.add_argument("--city")
    parser.add_argument("--city-box", help="юг,запад,север,восток")
    parser.add_argument("--out")
    args = parser.parse_args()

    pieces, roads = read_pieces(args.tagged)
    infer_lanes(pieces, roads)
    houses = read_houses(args.houses)
    print(f"куски: {len(pieces)}, домов: {len(houses)}")
    clearance = width_model.Clearance(houses)
    hood = width_model.Neighbourhood(pieces)
    labelled = [p for p in pieces if p["width"] and not p["oneway"] and p["code"] <= 7]
    rows = {p["id"]: width_model.features(p, clearance, hood) for p in labelled}
    X = np.array([rows[p["id"]] for p in labelled], dtype=float)
    y = np.array([p["width"] for p in labelled])
    groups = np.array([region(p) for p in labelled])
    rule = np.array([width_model.rule_width(p["code"], p["lanes"]) for p in labelled])
    codes = np.array([p["code"] for p in labelled])
    print(f"размеченных: {len(y)}, районов: {len(set(groups))}, по классам: "
          f"{ {int(c): int((codes == c).sum()) for c in sorted(set(codes))} }")

    predicted = np.zeros(len(y))
    constant = np.zeros(len(y))
    for train, test in GroupKFold(n_splits=min(FOLDS, len(set(groups)))).split(X, y, groups):
        fit = regressor().fit(X[train], y[train])
        predicted[test] = fit.predict(X[test])
        # Константа класса — «просто поправить число в таблице»: если модель её
        # не обгоняет, признаки ничего не дали.
        medians = {c: float(np.median(y[train][codes[train] == c])) for c in set(codes[train])}
        overall = float(np.median(y[train]))
        constant[test] = [medians.get(c, overall) for c in codes[test]]
    clamped_model = np.array([clamp(X[i], predicted[i]) for i in range(len(y))])
    clamped_rule = np.array([clamp(X[i], rule[i]) for i in range(len(y))])
    calibrated = np.array([width_model.calibrated(list(X[i])) for i in range(len(y))])
    report = {"labelled": int(len(y)), "folds": FOLDS}
    for name, values in (("rule", rule), ("rule_clamped", clamped_rule), ("calibrated", calibrated),
                         ("class_constant", constant),
                         ("model", predicted), ("model_clamped", clamped_model)):
        med, p90 = stats(np.abs(values - y).tolist())
        report[name] = {"median": med, "p90": p90, "bias": round(float(np.median(values - y)), 2)}
        print(f"  ширина, ошибка: {name:14} медиана {med:5} м  p90 {p90:5} м  смещение {report[name]['bias']:+.2f}")
    report["by_code"] = {}
    proven = []
    for code in sorted(set(codes)):
        mask = codes == code
        row = {"n": int(mask.sum())}
        for name, values in (("rule", rule), ("calibrated", calibrated), ("class_constant", constant),
                             ("model", clamped_model)):
            row[name] = stats(np.abs(values[mask] - y[mask]).tolist())
        report["by_code"][str(int(code))] = row
        wins = (row["n"] >= MIN_CLASS_LABELS and row["model"][0] < row["rule"][0]
                and row["model"][0] < row["class_constant"][0] and row["model"][1] <= row["rule"][1])
        if wins:
            proven.append(int(code))
        print(f"    класс {int(code)}: n={row['n']:3}  (медиана, p90) правило {row['rule']}  константа класса "
              f"{row['class_constant']}  модель {row['model']}  {'ДОКАЗАН' if wins else 'не доказан'}")
    report["proven_codes"] = proven
    report["error_by_code"] = {str(c): report["by_code"][str(c)]["model"][0] for c in proven}
    fit = regressor().fit(X, y)
    report["importance"] = dict(sorted(zip(width_model.FEATURES, [round(float(v), 3) for v in fit.feature_importances_]),
                                       key=lambda kv: -kv[1]))
    print("  важность:", report["importance"])

    houses_report = None
    if args.city and args.city_box:
        box = tuple(float(v) for v in args.city_box.split(","))
        city, city_roads = read_pieces(args.city, box)
        infer_lanes(city, city_roads)
        hood_city = width_model.Neighbourhood(city)
        city = [p for p in city if p["code"] <= 6]
        in_box = [h for h in houses if box[0] <= h[0][1] <= box[2] and box[1] <= h[0][0] <= box[3]]
        clear_city = width_model.Clearance(in_box)
        print(f"городская рамка: куски {len(city)}, дома {len(in_box)}")
        ribbons = {"rule": [], "rule_clamped": [], "calibrated": [], "model": [], "model_clamped": []}
        widths = {k: [] for k in ribbons}
        touched = []
        for piece in city:
            row = width_model.features(piece, clear_city, hood_city)
            base = row[width_model.FEATURES.index("rule_width")]
            raw = float(fit.predict(np.array([row], dtype=float))[0])
            gap = row[width_model.FEATURES.index("clear_min")]
            proven_here = int(piece["code"]) in proven
            variants = {"rule": base, "rule_clamped": clamp(row, base), "calibrated": width_model.calibrated(row),
                        "model": max(2.5, raw) if proven_here else base,
                        "model_clamped": clamp(row, raw) if proven_here else base}
            if proven_here:
                touched.append((base, clamp(row, raw)))
            for key, value in variants.items():
                # Явный тег ширины в сборке побеждает всё — как в street_width.
                value = piece["width"] or value
                ribbons[key] += road_metrics.ribbon_rings(piece["points"], value)
                widths[key].append(value)
        houses_report = {}
        for key in ribbons:
            share = 100 * road_metrics.house_share_under_ribbons(in_box, ribbons[key])
            houses_report[key] = {"houses_under_asphalt_pct": round(share, 2),
                                  "mean_width_m": round(sum(widths[key]) / len(widths[key]), 2)}
            print(f"  дома под асфальтом, {key:14}: {share:6.2f} %  средняя ширина {houses_report[key]['mean_width_m']} м")
        report["houses"] = houses_report
        report["city_pieces_touched"] = len(touched)
        if touched:
            report["city_touched_mean_width"] = {"rule": round(sum(a for a, _ in touched) / len(touched), 2),
                                                 "model": round(sum(b for _, b in touched) / len(touched), 2)}
        print("  куски городской рамки, где работает модель:", len(touched), "из", len(city),
              report.get("city_touched_mean_width"))

    no_more_houses = (houses_report is None
                      or houses_report["model_clamped"]["houses_under_asphalt_pct"]
                      <= houses_report["rule"]["houses_under_asphalt_pct"])
    # Поправленное правило — не модель и весов не требует: проверяем его теми же двумя
    # критериями (ошибка на размеченных не хуже, дома под асфальтом не больше).
    report["calibrated_ok"] = bool(
        report["calibrated"]["median"] <= report["rule"]["median"]
        and report["calibrated"]["p90"] <= report["rule"]["p90"]
        and (houses_report is None
             or houses_report["calibrated"]["houses_under_asphalt_pct"]
             <= houses_report["rule"]["houses_under_asphalt_pct"]))
    print("  поправленное правило (потолок класса + просвет между домами):",
          "годится" if report["calibrated_ok"] else "НЕ годится")
    report["enabled"] = bool(proven and no_more_houses)
    print(f"  решение: модель {'ВКЛЮЧАЕМ для классов ' + str(proven) if report['enabled'] else 'НЕ включаем'} "
          f"(доказанные классы: {proven}, дома не хуже: {no_more_houses})")
    if args.out and report["enabled"]:
        with open(args.out, "w", encoding="utf-8") as handle:
            json.dump(export(fit, report), handle, separators=(",", ":"))
        print(f"записано: {args.out}")
    print(json.dumps(report, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main()
