"""Ширина проезжей части куска: признаки из графа и домов и применение обученных деревьев.

Зачем. Сегодня ширина полотна — `road_width_meters(класс, полосы)`: полосы
(тег, голосование соседей или класс по умолчанию) на ширину полосы класса.
У 91 % дорог центра Ташкента тега полос нет, и ширина берётся «по классу» —
отсюда полотно шире жизни (дома под асфальтом). Явный тег `width` уже побеждает
(`street_width`), но он есть у считанных единиц дорог.

Модель видит то, чего правило не видит: просвет между домами по обе стороны
оси, встречную ленту рядом, ширину тегнутых продолжений и соседей, лимит.

Обучение — на маке (train_width_abroad.py), веса — модуль width_model_weights.py,
ТОЛЬКО если модель обгоняет правило (docs/plan_ml_roads.md §3). Здесь — признаки
и проход по деревьям: чистый stdlib, как lane_model.py. Признаки считает ОДНА
функция и при обучении, и при применении.

Куда встраивать: см. width_for() — одна функция, (ширина, уверенность).
Правка модератора (lane_layout, road_attrs) и явный тег width сильнее модели —
это решает вызывающий, функция о них не знает.
"""
import json
import math
import os
from collections import defaultdict

import road_metrics

LAT_M = road_metrics.LAT_M

# Классы кода build_roads.CLASS_CODES: 1 motorway … 7 service.
DEFAULT_LANES = {1: (3, 6), 2: (3, 6), 3: (3, 6), 4: (2, 4), 5: (2, 4), 6: (1, 2), 7: (1, 1)}
LANE_METERS = {1: 3.75, 2: 3.75, 3: 3.75, 4: 3.5, 5: 3.5, 6: 3.5, 7: 4.5}

# Просвет считаем от оси до первого дома, дальше этого — «домов нет».
CLEARANCE_REACH_METERS = 45.0
CLEARANCE_STEP_METERS = 1.0
# Сколько проб вдоль куска (медиана по ним) и шаг между ними.
CLEARANCE_SAMPLES = 5
CLEARANCE_SAMPLE_GAP_METERS = 12.0
# Встречная лента: соседний односторонний кусок против хода в этих пределах.
TWIN_REACH_METERS = 45.0
TWIN_BEARING_SLACK_DEGREES = 30.0
NEIGHBOUR_REACH_METERS = 150.0

FEATURES = ("code", "oneway", "lanes", "rule_width", "maxspeed", "length", "sinuosity",
            "named", "bridge", "twin_gap", "clear_left", "clear_right", "clear_min",
            "clear_sum", "nb_width", "nb_count", "nb_lanes")

# Нижняя и верхняя границы ширины, которые вообще имеет смысл возвращать.
MIN_WIDTH_METERS = 2.5
MAX_WIDTH_METERS = 45.0
# Тротуар и отступ до дома с каждой стороны: полотно не шире 2 × просвет − 2 × 1,5 м.
SIDEWALK_METERS = 3.0
# Потолок ширины по классу, где правило систематически шире жизни. Двусторонняя
# жилая улица считается двумя полосами по 3,5 м = 7 м, а у 109 размеченных
# (38 районов) медиана тега width — 4 м, 75-й процентиль — 5,75 (даже при
# теге lanes=2 — 4 м: у домов полоса занята парковкой). 5,5 м — потолок, не
# норма: узкую улицу он не расширяет. Откалибровано на малой выборке, смотри
# train_width_model.py: пересчитать, когда размеченных станет больше.
CLASS_CAP_METERS = {6: 5.5}


def rule_width(code, lanes):
    """Нынешнее правило, копия build_roads.road_width_meters (тест сверяет их)."""
    if not lanes:
        lanes = DEFAULT_LANES.get(code, (1, 2))[1]
    return lanes * LANE_METERS.get(code, 3.5)


def parse_maxspeed(value):
    """Лимит км/ч из тега maxspeed или 0, если нет/не число."""
    if value is None:
        return 0
    digits = "".join(ch for ch in str(value).split(";")[0] if ch.isdigit())
    if not digits:
        return 0
    speed = int(digits)
    return speed if 5 <= speed <= 140 else 0


def _metric(points):
    """Точки (lon, lat) → метры от первой."""
    lon0, lat0 = points[0][0], points[0][1]
    kx = LAT_M * math.cos(math.radians(lat0))
    return [((p[0] - lon0) * kx, (p[1] - lat0) * LAT_M) for p in points], kx


def piece_length(points):
    xy, _ = _metric(points)
    return sum(math.hypot(b[0] - a[0], b[1] - a[1]) for a, b in zip(xy, xy[1:]))


def _along(points, metres):
    """Точка и азимут (рад, от севера по часовой) на расстоянии metres от начала."""
    xy, kx = _metric(points)
    lon0, lat0 = points[0][0], points[0][1]
    run = 0.0
    for a, b in zip(xy, xy[1:]):
        step = math.hypot(b[0] - a[0], b[1] - a[1])
        if step > 0 and run + step >= metres:
            t = (metres - run) / step
            x, y = a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t
            return (lon0 + x / kx, lat0 + y / LAT_M), math.atan2(b[0] - a[0], b[1] - a[1])
        run += step
    a, b = xy[-2], xy[-1]
    return points[-1], math.atan2(b[0] - a[0], b[1] - a[1])


def _bearing(points):
    xy, _ = _metric(points)
    return math.atan2(xy[-1][0] - xy[0][0], xy[-1][1] - xy[0][1])


class Clearance:
    """Просвет от оси до ближайшего дома по обе стороны — «между домами»."""

    def __init__(self, house_rings):
        self.index = road_metrics.PolygonIndex(house_rings)

    def side(self, point, bearing, sign):
        """Метры от точки до первого дома по нормали (sign ±1), иначе REACH."""
        kx = LAT_M * math.cos(math.radians(point[1]))
        nx, ny = math.cos(bearing) * sign, -math.sin(bearing) * sign
        distance = CLEARANCE_STEP_METERS
        while distance <= CLEARANCE_REACH_METERS:
            probe = (point[0] + nx * distance / kx, point[1] + ny * distance / LAT_M)
            if self.index.covers(probe):
                return distance
            distance += CLEARANCE_STEP_METERS
        return CLEARANCE_REACH_METERS

    def of(self, points):
        """(слева, справа) — медианы по нескольким пробам вдоль куска."""
        length = piece_length(points)
        count = max(1, min(CLEARANCE_SAMPLES, int(length / CLEARANCE_SAMPLE_GAP_METERS)))
        left, right = [], []
        for i in range(count):
            at = length * (i + 0.5) / count
            point, bearing = _along(points, at)
            left.append(self.side(point, bearing, -1))
            right.append(self.side(point, bearing, 1))
        left.sort()
        right.sort()
        return left[len(left) // 2], right[len(right) // 2]


class Neighbourhood:
    """Соседи куска: встречная лента рядом, ширина и полосы продолжений и улицы.

    pieces — список словарей {"id", "code", "oneway", "lanes", "name", "points",
    "width"} (width — явный тег или None). Сетка — ячейки ~150 м по середине куска.
    """
    CELL = 0.0015

    def __init__(self, pieces):
        self.pieces = pieces
        self._mid = {}
        self._grid = defaultdict(list)
        for piece in pieces:
            mid, bearing = _along(piece["points"], piece_length(piece["points"]) / 2)
            self._mid[piece["id"]] = (mid, bearing)
            self._grid[(int(mid[0] / self.CELL), int(mid[1] / self.CELL))].append(piece)

    def _near(self, piece, reach):
        mid, _ = self._mid[piece["id"]]
        kx = LAT_M * math.cos(math.radians(mid[1]))
        span = int(reach / (self.CELL * LAT_M)) + 1
        cx, cy = int(mid[0] / self.CELL), int(mid[1] / self.CELL)
        for dx in range(-span, span + 1):
            for dy in range(-span, span + 1):
                for other in self._grid.get((cx + dx, cy + dy), ()):
                    if other is piece:
                        continue
                    omid, _ = self._mid[other["id"]]
                    distance = math.hypot((omid[0] - mid[0]) * kx, (omid[1] - mid[1]) * LAT_M)
                    if distance <= reach:
                        yield other, distance

    def twin_gap(self, piece):
        """Расстояние до оси встречной ленты (одностороннего куска против хода), иначе 0."""
        if not piece["oneway"]:
            return 0.0
        _, bearing = self._mid[piece["id"]]
        best = 0.0
        for other, distance in self._near(piece, TWIN_REACH_METERS):
            if not other["oneway"] or other["code"] > 5:
                continue
            _, other_bearing = self._mid[other["id"]]
            turn = abs(math.degrees(other_bearing - bearing) % 360.0 - 180.0)
            if turn <= TWIN_BEARING_SLACK_DEGREES and distance >= 4.0 and (best == 0.0 or distance < best):
                best = distance
        return best

    def street(self, piece):
        """(медиана явной ширины, сколько таких, средние полосы) среди кусков той же улицы и класса."""
        if not piece.get("name"):
            return 0.0, 0, 0.0
        widths, lanes = [], []
        for other, _distance in self._near(piece, NEIGHBOUR_REACH_METERS):
            if other.get("name") != piece["name"] or other["code"] != piece["code"]:
                continue
            if other.get("width"):
                widths.append(other["width"])
            if other.get("lanes"):
                lanes.append(other["lanes"])
        widths.sort()
        return (widths[len(widths) // 2] if widths else 0.0, len(widths),
                round(sum(lanes) / len(lanes), 2) if lanes else 0.0)


def features(piece, clearance, neighbourhood):
    """Строка признаков куска (порядок FEATURES). Одна для обучения и сборки.

    piece — словарь как у Neighbourhood плюс "maxspeed" (км/ч или 0) и "bridge".
    clearance — Clearance по домам, neighbourhood — Neighbourhood по кускам.
    """
    points = piece["points"]
    length = piece_length(points)
    xy, _ = _metric(points)
    chord = math.hypot(xy[-1][0] - xy[0][0], xy[-1][1] - xy[0][1])
    left, right = clearance.of(points)
    nb_width, nb_count, nb_lanes = neighbourhood.street(piece)
    lanes = piece.get("lanes") or 0
    return [piece["code"], int(bool(piece["oneway"])), lanes, rule_width(piece["code"], lanes),
            piece.get("maxspeed") or 0, round(length, 1), round(length / max(1.0, chord), 3),
            int(bool(piece.get("name"))), int(bool(piece.get("bridge"))),
            round(neighbourhood.twin_gap(piece), 1), left, right, min(left, right), left + right,
            nb_width, nb_count, nb_lanes]


# --- применение деревьев ------------------------------------------------------

def load_model(path=None):
    """Модель из файла (path) или из width_model_weights.py; None — работает правило.
    Веса — модуль .py, потому что на Pi уходит только *.py (pi_vps.code_entries)."""
    if path is None:
        try:
            import width_model_weights
        except (ImportError, ValueError):
            return None
        model = width_model_weights.MODEL
    else:
        try:
            with open(path, encoding="utf-8") as handle:
                model = json.load(handle)
        except (OSError, ValueError):
            return None
    if not isinstance(model, dict) or model.get("features") != list(FEATURES):
        return None
    return model


def _tree_value(tree, row):
    node = 0
    left, right = tree["left"], tree["right"]
    while left[node] != -1:
        node = left[node] if row[tree["feature"][node]] <= tree["threshold"][node] else right[node]
    return tree["value"][node]


def predict(model, row):
    """Ширина в метрах по строке признаков (регрессия: init + шаг × сумма деревьев)."""
    total = model["init"]
    rate = model["learning_rate"]
    for tree in model["stages"]:
        total += rate * _tree_value(tree, row)
    return total


def clamp_by_gap(value, row, sidewalk=SIDEWALK_METERS):
    """Не шире просвета между домами минус тротуары; просвета нет (>REACH) — как есть."""
    gap = row[FEATURES.index("clear_min")]
    if gap < CLEARANCE_REACH_METERS:
        return max(MIN_WIDTH_METERS, min(value, 2.0 * gap - sidewalk))
    return value


def calibrated(row):
    """Правило с двумя поправками: потолок класса и просвет между домами. Без весов."""
    value = min(row[FEATURES.index("rule_width")], CLASS_CAP_METERS.get(int(row[0]), MAX_WIDTH_METERS))
    return clamp_by_gap(value, row)


def width_for(row, model=None):
    """(ширина, м; уверенность 0…1) куска по строке признаков (features()).

    Без модели — правило с поправками (calibrated). Уверенность 0 — ответ
    совпал с правилом, ничего нового; 0,5 — поправка сработала (потолок класса
    или просвет между домами): это геометрическое ограничение, проверенное на
    размеченных дорогах без роста ошибки, но не оценка модели.

    С моделью (файл весов есть, только если она обогнала правило — иначе
    load_model() вернёт None) — её ответ, подрезанный просветом, и только для
    классов из model["proven_codes"]; уверенность 1 − ошибка_класса / ширина.
    """
    ruled = row[FEATURES.index("rule_width")]
    code = int(row[0])
    if model is None or code not in model.get("proven_codes", ()):
        value = calibrated(row)
        return round(value, 2), (0.5 if value < ruled - 0.01 else 0.0)
    value = max(MIN_WIDTH_METERS, min(MAX_WIDTH_METERS,
                                      clamp_by_gap(predict(model, row), row, model.get("sidewalk_meters", SIDEWALK_METERS))))
    error = (model.get("error_by_code") or {}).get(str(code))
    confidence = 0.0 if error is None else max(0.0, min(1.0, 1.0 - error / max(value, 1.0)))
    return round(value, 2), round(confidence, 2)
