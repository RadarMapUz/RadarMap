#!/usr/bin/env python3
"""Что фиксирует камера: допустимые значения и подсказки вида (этап 3 и 7.2).

Подсказка — не данные. Машина предлагает, модератор принимает щелчком, и до
базы доходит только принятое человеком; до телефона догадка не доходит никогда.

Два слоя подсказок:
  1. правила с весами — работают с первого дня, объяснимы, детерминированы;
  2. логистическая регрессия на решениях модераторов (stdlib, без библиотек).
     Включается, когда решений набралось MIN_DECISIONS и только если на
     отложенной части она лучше правил — иначе правила остаются.

Только стандартная библиотека. Среда вокруг камеры (светофор, полоса «А»,
перекрёсток) берётся из тех же тайлов, что и магнит панели.
"""
import json
import math
import os
import re
import time
import zlib

import map_edits

CHECKS = ("speed", "red", "bus", "stop", "oncoming", "belt")
CHECK_NAMES = {"speed": "радар скорости", "red": "камера на светофоре", "bus": "автобусная полоса",
               "stop": "остановка запрещена", "oncoming": "разметка и встречная",
               "belt": "ремень и телефон"}
CHECK_SHORT = {"speed": "скорость", "red": "красный", "bus": "автобусная полоса", "stop": "остановка",
               "oncoming": "разметка", "belt": "ремень"}
# Зона вдоль бордюра и часы — только у тех, кто снимает место, а не поток.
ZONE_CHECKS = ("bus", "stop")
COVERS = ("own", "both")

ZONE_MIN_POINTS, ZONE_MAX_POINTS = 2, 20
ZONE_MIN_METERS, ZONE_MAX_METERS = 3.0, 600.0
# Зона относится к камере: дальше этого от неё — чужая зона.
ZONE_NEAR_METERS = 250.0
UZ_BOX = (37.0, 55.9, 45.7, 73.2)

# Подсказка показывается, когда вероятность не ниже этой, и не больше трёх.
CHIP_MIN_P = 0.30
CHIP_MAX = 3
LIGHT_METERS = 40.0
BUS_STOP_METERS = 30.0
LANE_METERS = 25.0
JUNCTION_METERS = 40.0

MIN_DECISIONS = 200
MIN_HOLDOUT = 30
# Регрессия должна быть лучше правил на отложенной части хотя бы на столько
# (логарифмическая потеря): иначе выигрыш в пределах шума.
LOSS_MARGIN = 0.005


# --- Допустимые значения ---------------------------------------------------

def clean_checks(value):
    """None — «не трогаем / не задано». Список — канонический порядок без повторов."""
    if value is None:
        return None
    if not isinstance(value, (list, tuple)):
        raise ValueError("«что фиксирует» — список")
    out = []
    for item in value:
        if item not in CHECKS:
            raise ValueError("неизвестный вид нарушения: " + str(item)[:20])
        if item not in out:
            out.append(item)
    return [item for item in CHECKS if item in out]


def zone_meters(zone):
    total = 0.0
    for a, b in zip(zone, zone[1:]):
        total += map_edits.meters_between((a[1], a[0]), (b[1], b[0]))
    return total


def clean_zone(value, checks, point=None):
    """Зона [[lat, lon], …] → список пар или None (нет зоны).

    point — (lat, lon) камеры: зона дальше ZONE_NEAR_METERS от неё не принимается."""
    if value in (None, [], ""):
        return None
    if not isinstance(value, (list, tuple)):
        raise ValueError("зона — список точек")
    if not checks or not any(item in ZONE_CHECKS for item in checks):
        raise ValueError("зона нужна только для «остановка запрещена» и «автобусная полоса»")
    if not ZONE_MIN_POINTS <= len(value) <= ZONE_MAX_POINTS:
        raise ValueError(f"в зоне {ZONE_MIN_POINTS}–{ZONE_MAX_POINTS} точек")
    out = []
    for item in value:
        try:
            lat, lon = float(item[0]), float(item[1])
        except (TypeError, ValueError, IndexError, KeyError):
            raise ValueError("точка зоны — [широта, долгота]")
        if not (UZ_BOX[0] <= lat <= UZ_BOX[2] and UZ_BOX[1] <= lon <= UZ_BOX[3]):
            raise ValueError("точка зоны вне Узбекистана")
        out.append([round(lat, 6), round(lon, 6)])
    length = zone_meters(out)
    if length < ZONE_MIN_METERS:
        raise ValueError("зона короче 3 м — растяните её вдоль бордюра")
    if length > ZONE_MAX_METERS:
        raise ValueError(f"зона длиннее {int(ZONE_MAX_METERS)} м")
    if point is not None:
        near = min(map_edits.meters_between((point[1], point[0]), (p[1], p[0])) for p in out)
        if near > ZONE_NEAR_METERS:
            raise ValueError(f"зона дальше {int(ZONE_NEAR_METERS)} м от камеры")
    return out


_TIME = re.compile(r"^([01]\d|2[0-3]):[0-5]\d$")


def clean_hours(value, checks):
    """{from, to, days} → словарь или None (всегда). {} — снять часы."""
    if value in (None, "", False):
        return None
    if value == {}:
        return {}
    if not isinstance(value, dict):
        raise ValueError("часы — {from, to, days}")
    if not checks or not any(item in ZONE_CHECKS for item in checks):
        raise ValueError("часы нужны только для «остановка запрещена» и «автобусная полоса»")
    start, end = str(value.get("from") or ""), str(value.get("to") or "")
    if not _TIME.match(start) or not _TIME.match(end):
        raise ValueError("время — ЧЧ:ММ")
    if start == end:
        raise ValueError("начало и конец часов совпадают")
    days = value.get("days")
    if days in (None, []):
        days = [1, 2, 3, 4, 5, 6, 7]
    if not isinstance(days, (list, tuple)):
        raise ValueError("дни — список")
    try:
        days = sorted({int(d) for d in days})
    except (TypeError, ValueError):
        raise ValueError("дни — числа 1–7")
    if not days or days[0] < 1 or days[-1] > 7:
        raise ValueError("дни — числа 1–7 (1 — понедельник)")
    return {"from": start, "to": end, "days": days}


def clean_covers(value):
    if value in (None, ""):
        return None
    if value not in COVERS:
        raise ValueError("«снимает»: own (эту сторону) или both (обе)")
    return value


def dumps(value):
    return None if value is None else json.dumps(value, ensure_ascii=False, separators=(",", ":"))


def loads(value):
    """Поле строки таблицы или базы → значение (строка JSON разбирается, готовое остаётся)."""
    if value is None or value == "":
        return None
    if isinstance(value, str):
        try:
            return json.loads(value)
        except ValueError:
            return None
    return value


DAY_NAMES = {1: "пн", 2: "вт", 3: "ср", 4: "чт", 5: "пт", 6: "сб", 7: "вс"}


def hours_words(hours):
    if not hours:
        return ""
    days = hours.get("days") or []
    if days == [1, 2, 3, 4, 5]:
        part = "по будням"
    elif days == [1, 2, 3, 4, 5, 6, 7] or not days:
        part = "ежедневно"
    else:
        part = ", ".join(DAY_NAMES[d] for d in days)
    return f'{hours["from"]}–{hours["to"]} {part}'


def describe(checks, covers, type_name="", zone=None, hours=None):
    """Одна строка для «Выкатки»: «камера на светофоре, обе стороны»."""
    parts = []
    if checks:
        parts.append(" + ".join(CHECK_NAMES[c] for c in checks))
    elif type_name:
        parts.append(type_name.lower())
    if covers == "both":
        parts.append("обе стороны")
    elif covers == "own":
        parts.append("одна сторона")
    if zone:
        parts.append(f"зона {int(round(zone_meters(zone)))} м")
    if hours:
        parts.append(hours_words(hours))
    return ", ".join(parts)


# --- Признаки и правила ----------------------------------------------------

FEATURES = ("type_r", "type_c", "type_i", "limit", "bus_lane", "light", "stop_line", "bus_stop",
            "major", "local", "junction", "wide")

# Веса правил: logit = bias + сумма весов признаков. Подобраны по смыслу и по
# реестру (1 706 радаров, 1 348 «камер» без вида): радар и «интеллектуальная
# камера» — скорость; «камера» без лимита у светофора — красный; полоса «А» на
# куске — автобусная; остановка рядом и местная улица — остановка запрещена.
RULES = {
    "speed": {"bias": -0.3, "type_r": 2.6, "type_i": 2.0, "type_c": -0.5, "limit": 1.2, "major": 0.4,
              "light": -0.6, "bus_lane": -0.7, "bus_stop": -0.8},
    "red": {"bias": -2.4, "light": 2.4, "stop_line": 1.2, "junction": 0.7, "type_c": 0.9, "type_i": 0.5,
            "type_r": -1.0, "limit": -0.4},
    "bus": {"bias": -3.4, "bus_lane": 4.8, "type_c": 0.5, "major": 0.2, "type_r": -0.8},
    "stop": {"bias": -3.0, "bus_stop": 2.4, "local": 0.8, "type_c": 0.9, "type_r": -1.2, "limit": -0.8,
             "bus_lane": 0.4},
    "oncoming": {"bias": -3.1, "type_c": 0.7, "junction": 0.5, "wide": 0.6, "type_r": -0.8, "major": 0.3},
    "belt": {"bias": -3.4, "type_c": 0.8, "local": 0.2, "type_r": -0.8, "limit": -0.4},
}


def sigmoid(x):
    if x >= 0:
        return 1.0 / (1.0 + math.exp(-x))
    e = math.exp(x)
    return e / (1.0 + e)


def feature_vector(facts):
    """Факты об окружении → числа 0/1. Неизвестное (None) — 0: не доказано, не засчитано."""
    kind = facts.get("type")
    cls = facts.get("cls")
    lanes = facts.get("lanes") or 0
    return {
        "type_r": 1.0 if kind == "r" else 0.0,
        "type_c": 1.0 if kind == "c" else 0.0,
        "type_i": 1.0 if kind == "i" else 0.0,
        "limit": 1.0 if facts.get("limit") else 0.0,
        "bus_lane": 1.0 if facts.get("bus_lane") else 0.0,
        "light": 1.0 if facts.get("light") else 0.0,
        "stop_line": 1.0 if facts.get("stop_line") else 0.0,
        "bus_stop": 1.0 if facts.get("bus_stop") else 0.0,
        "major": 1.0 if cls is not None and cls <= 3 else 0.0,
        "local": 1.0 if cls is not None and cls >= 5 else 0.0,
        "junction": 1.0 if facts.get("junction") else 0.0,
        "wide": 1.0 if lanes >= 3 else 0.0,
    }


def predict_rules(vec):
    out = {}
    for check, weights in RULES.items():
        z = weights["bias"] + sum(weights.get(name, 0.0) * value for name, value in vec.items())
        out[check] = sigmoid(z)
    return out


# --- Логистическая регрессия ----------------------------------------------

LR_ITERATIONS = 400
LR_RATE = 0.6
LR_L2 = 0.02


def train_logistic(samples):
    """samples: [(vec, accepted_set)] → {check: {"bias", **weights}}.

    Полный градиентный спуск с фиксированным числом шагов и нулевым стартом:
    без случайности, одинаковый ответ на одинаковых решениях."""
    names = list(FEATURES)
    model = {}
    count = float(len(samples)) or 1.0
    for check in CHECKS:
        bias = 0.0
        weights = {name: 0.0 for name in names}
        for _ in range(LR_ITERATIONS):
            grad_bias = 0.0
            grad = {name: 0.0 for name in names}
            for vec, accepted in samples:
                z = bias + sum(weights[name] * vec.get(name, 0.0) for name in names)
                err = sigmoid(z) - (1.0 if check in accepted else 0.0)
                grad_bias += err
                for name in names:
                    if vec.get(name):
                        grad[name] += err * vec[name]
            bias -= LR_RATE * grad_bias / count
            for name in names:
                weights[name] -= LR_RATE * (grad[name] / count + LR_L2 * weights[name])
        model[check] = dict(weights, bias=bias)
    return model


def predict_model(model, vec):
    out = {}
    for check in CHECKS:
        weights = model[check]
        z = weights["bias"] + sum(weights.get(name, 0.0) * value for name, value in vec.items())
        out[check] = sigmoid(z)
    return out


def log_loss(predict, samples):
    total, n = 0.0, 0
    for vec, accepted in samples:
        probs = predict(vec)
        for check in CHECKS:
            p = min(max(probs[check], 1e-6), 1 - 1e-6)
            total -= math.log(p) if check in accepted else math.log(1 - p)
            n += 1
    return total / n if n else float("inf")


# --- Таблица решений -------------------------------------------------------

def ensure_table(conn):
    conn.execute("""CREATE TABLE IF NOT EXISTS camera_check_decisions(
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        ref TEXT NOT NULL UNIQUE,         -- cam:<id> | add:<id> — одна запись на камеру, правка заменяет
        features TEXT NOT NULL,           -- вектор признаков в момент решения
        shown TEXT NOT NULL,              -- что предложили: {вид: вероятность}
        accepted TEXT NOT NULL,           -- что принял модератор: [виды]
        source TEXT NOT NULL DEFAULT 'rules',
        author TEXT DEFAULT '', at REAL NOT NULL)""")


def record_decision(conn, ref, vec, shown, accepted, source="rules", author="", now=None):
    """Одна строка на камеру. Решение «без видов» не пишем: пустая карточка —
    не ответ модератора, а отсутствие ответа."""
    if not accepted:
        return False
    ensure_table(conn)
    conn.execute("INSERT OR REPLACE INTO camera_check_decisions(ref, features, shown, accepted, source, "
                 "author, at) VALUES(?,?,?,?,?,?,?)",
                 (ref, json.dumps(vec, separators=(",", ":")),
                  json.dumps({k: round(v, 3) for k, v in shown.items()}, separators=(",", ":")),
                  json.dumps(list(accepted)), source, author, now or time.time()))
    return True


def decisions(conn):
    ensure_table(conn)
    out = []
    for row in conn.execute("SELECT ref, features, accepted FROM camera_check_decisions ORDER BY id"):
        try:
            out.append((row["ref"], json.loads(row["features"]), set(json.loads(row["accepted"]))))
        except ValueError:
            continue
    return out


def is_holdout(ref):
    """Каждое четвёртое решение — на проверку; по ключу, а не по порядку: решение
    не перескакивает из одной части в другую, когда набирается новое."""
    return zlib.crc32(ref.encode("utf-8")) % 4 == 0


_cache = {}


def model_status(conn):
    """{'decisions', 'enabled', 'reason', 'rulesLoss', 'modelLoss', 'model'}."""
    rows = decisions(conn)
    key = (len(rows), tuple(r[0] for r in rows[-3:]))
    if _cache.get("key") == key:
        return _cache["value"]
    status = {"decisions": len(rows), "enabled": False, "reason": "", "rulesLoss": None,
              "modelLoss": None, "model": None, "need": MIN_DECISIONS}
    if len(rows) < MIN_DECISIONS:
        status["reason"] = f"решений {len(rows)} из {MIN_DECISIONS}"
    else:
        train = [(vec, acc) for ref, vec, acc in rows if not is_holdout(ref)]
        test = [(vec, acc) for ref, vec, acc in rows if is_holdout(ref)]
        if len(test) < MIN_HOLDOUT:
            status["reason"] = f"на проверку отложено {len(test)} из {MIN_HOLDOUT}"
        else:
            model = train_logistic(train)
            rules_loss = log_loss(predict_rules, test)
            model_loss = log_loss(lambda vec: predict_model(model, vec), test)
            status["rulesLoss"], status["modelLoss"] = round(rules_loss, 4), round(model_loss, 4)
            if model_loss < rules_loss - LOSS_MARGIN:
                status["enabled"] = True
                status["model"] = model
                status["reason"] = "обученная модель лучше правил на отложенной части"
            else:
                status["reason"] = "правила не хуже обученной модели — остаются правила"
    _cache["key"], _cache["value"] = key, status
    return status


def suggest(conn, facts):
    """→ {'chips': [{check, p, name}], 'source', 'vector', 'probs', 'status'}."""
    vec = feature_vector(facts)
    status = model_status(conn)
    if status["enabled"]:
        probs, source = predict_model(status["model"], vec), "model"
    else:
        probs, source = predict_rules(vec), "rules"
    ranked = sorted(CHECKS, key=lambda c: (-probs[c], CHECKS.index(c)))
    chips = [{"check": c, "p": round(probs[c], 3), "name": CHECK_SHORT[c]}
             for c in ranked if probs[c] >= CHIP_MIN_P][:CHIP_MAX]
    public = {k: v for k, v in status.items() if k != "model"}
    return {"chips": chips, "source": source, "vector": vec, "probs": probs, "status": public}


# --- Окружение камеры ------------------------------------------------------

def _bus_stops(path=None):
    """Остановки транспорта: файл [[lat, lon], …] — в данных панели их пока нет
    (слой остановок в плане 6.5). Нет файла — неизвестно, и признак молчит."""
    path = path or os.environ.get("RADARMAP_BUS_STOPS", "")
    if not path:
        return None
    try:
        with open(path, encoding="utf-8") as handle:
            data = json.load(handle)
    except (OSError, ValueError):
        return None
    return [(float(p[1]), float(p[0])) for p in data if isinstance(p, (list, tuple)) and len(p) >= 2]


def bus_lane_near(conn, tiles_dir, lat, lon):
    """Есть ли на куске дороги у точки полоса «А»: стрелки в тайлах или правка
    раскладки полос. → {'found': bool, 'source': str, 'known': bool}.

    known False — тайлов нет вовсе: «нет полосы» тогда не доказано."""
    if not tiles_dir or not os.path.isdir(tiles_dir):
        return {"found": False, "source": "", "known": False}
    span = 0.0006
    roads = map_edits.load_roads(tiles_dir, lat - span, lon - span, lat + span, lon + span)
    near = map_edits.candidates((lon, lat), roads, LANE_METERS)
    pad = 0.0004
    if near:
        xs = [p[0] for item in near[:3] for p in item["road"]["points"]]
        ys = [p[1] for item in near[:3] for p in item["road"]["points"]]
        points = map_edits.load_points(tiles_dir, min(ys) - pad, min(xs) - pad, max(ys) + pad, max(xs) + pad)
        for item in near[:3]:
            arrows = map_edits.arrows_on(points, [tuple(p) for p in item["road"]["points"]])
            if any(lane.get("bus") for side in ("fwd", "bwd") for lane in arrows[side]):
                return {"found": True, "source": "«А» нарисована на карте", "known": True}
    try:
        edits = map_edits.in_bbox(conn, lat - span, lon - span, lat + span, lon + span, limit=200)
    except Exception:  # таблицы правок может не быть — это «не знаю», не ошибка
        edits = []
    for edit in edits:
        if edit["kind"] != "lane_layout":
            continue
        props = edit.get("props") or {}
        laid = [lane for side in ("fwd", "bwd") for lane in (props.get(side) or []) if isinstance(lane, dict)]
        if not any(lane.get("bus") for lane in laid):
            continue
        geom = [tuple(p) for p in edit.get("geom") or [] if isinstance(p, (list, tuple)) and len(p) >= 2]
        if len(geom) >= 2 and map_edits.nearest_on((lon, lat), geom)[2] <= LANE_METERS:
            return {"found": True, "source": f"правка #{edit['id']}", "known": True}
    return {"found": False, "source": "", "known": bool(near)}


def facts_at(conn, tiles_dir, lat, lon, kind="c", limit=None, bus_stops=None):
    """Окружение камеры → факты для подсказки и для карточки."""
    facts = {"type": kind, "limit": limit, "bus_lane": None, "light": None, "stop_line": None,
             "bus_stop": None, "cls": None, "junction": None, "lanes": None}
    known = {"tiles": False}
    if tiles_dir and os.path.isdir(tiles_dir):
        span = 0.0006
        roads = map_edits.load_roads(tiles_dir, lat - span, lon - span, lat + span, lon + span)
        near = map_edits.candidates((lon, lat), roads, 30.0)
        if near:
            known["tiles"] = True
            best = near[0]["road"]
            facts["cls"] = best.get("cls")
            facts["lanes"] = map_edits.road_lanes_of(best.get("flags", 0), best.get("cls"))
            facts["junction"] = any(
                map_edits.nearest_node((lon, lat), item["road"]["points"], JUNCTION_METERS) is not None
                for item in near[:3])
        d = 0.0006
        points = map_edits.load_points(tiles_dir, lat - d, lon - d, lat + d, lon + d)
        facts["light"] = any(p["kind"] == map_edits.POINT_LIGHT
                             and map_edits.meters_between((lon, lat), p["point"]) <= LIGHT_METERS
                             for p in points)
        facts["stop_line"] = any(p["kind"] == map_edits.POINT_STOP
                                 and map_edits.meters_between((lon, lat), p["point"]) <= LIGHT_METERS
                                 for p in points)
    lane = bus_lane_near(conn, tiles_dir, lat, lon)
    facts["bus_lane"] = lane["found"] if lane["known"] else None
    stops = bus_stops if bus_stops is not None else _bus_stops()
    if stops is not None:
        facts["bus_stop"] = any(map_edits.meters_between((lon, lat), p) <= BUS_STOP_METERS
                                for p in stops)
    return facts, lane
