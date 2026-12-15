#!/usr/bin/env python3
"""Стрелки полос на подходе к перекрёстку: модератор отвечает на пару вопросов,
модель раскладывает стрелки по полосам.

    python3 server/lane_ml.py roads.geojsonl points.geojsonl --out lane_queue.json

Зачем. Стрелок нет на девяти подходах из десяти (Ташкент, 12.2026: 270 из
2820 подходов магистралей и проспектов), а расставлять их по полосе — долго.
По одной геометрии стрелки не угадать (замер 15.12: 53 % полос): «налево и
прямо» или «только прямо» решают местные запреты, которых в данных нет. Но
если модератор ответил, куда можно ехать с подхода и сколько полос налево и
направо, раскладка угадывается в 87 % полос — остальное он поправляет одним
касанием в готовом.

Модель — наивный Байес на частотах, только stdlib: учится за доли секунды на
подходах OSM со стрелками (turn:lanes) и на ответах модераторов. Номера полос
налево и направо задаёт ответ, модель решает остальное: добавить ли к ним
«прямо» и на какой полосе разворот.

Выход — очередь подходов без стрелок (с подстановкой «куда можно» по
геометрии) и примеры для обучения. Только stdlib, вход — экстракты сборки.
"""
import argparse
import collections
import json
import math
import os
import sys

TASHKENT = (41.20, 69.10, 41.42, 69.42)
# Классы — как у сборки (build_roads, карточки редактора): 1 магистраль,
# 2 скоростная, 3 проспект, 4 улица, 5 второстепенная, 6 жилая, 7 проезд.
CLASS = {"motorway": 1, "trunk": 2, "primary": 3, "secondary": 4, "tertiary": 5,
         "motorway_link": 5, "trunk_link": 5, "primary_link": 5, "secondary_link": 5, "tertiary_link": 5,
         "unclassified": 6, "residential": 6, "living_street": 7, "service": 7}
# Перекрёсток — все узлы сети в этом радиусе от конца подхода: на проспекте с
# разделительной налево поворачивают через узел встречной стороны, а не в
# конце своей проезжей (замер 15.12: 83 из 260 «налево» иначе терялись).
CLUSTER_METERS = 45.0
ARM_METERS = 30.0
# Выездом считается улица не мельче жилой (класс 6); проезды (7) — нет.
EXIT_MAX_CLASS = 6
SIGNAL_METERS = 40.0
# В очередь — подходы магистралей, проспектов и улиц с поворотами.
QUEUE_MAX_CLASS = 4
# Подход со стрелками OSM ближе этого (и в ту же сторону) — уже размечен.
LABELLED_NEAR_METERS = 80.0
TOKENS = {"left": "L", "slight_left": "L", "sharp_left": "L", "through": "T",
          "right": "R", "slight_right": "R", "sharp_right": "R", "reverse": "U"}
MOVES = "LTRU"
OSM_TURN = {"L": "left", "T": "through", "R": "right", "U": "reverse"}


def lane_set(value):
    """Значение одной полосы turn:lanes → набор из LTRU («» — без стрелки)."""
    found = {TOKENS[t.strip()] for t in (value or "").split(";") if t.strip() in TOKENS}
    return "".join(ch for ch in MOVES if ch in found)


def parse_turn_lanes(text):
    """«left;through|through|right» → ['LT', 'T', 'R']; полоса без стрелки — «прямо»."""
    lanes = [lane_set(part) or "T" for part in (text or "").split("|")]
    return lanes if text and 1 <= len(lanes) <= 8 else None


def to_osm(lanes):
    """['LT', 'T'] → 'left;through|through' (для правки lane_layout — по полосе)."""
    return "|".join(";".join(OSM_TURN[ch] for ch in lane) for lane in lanes)


def _bearing(a, b):
    kx = math.cos(math.radians(a[1]))
    return math.degrees(math.atan2((b[0] - a[0]) * kx, b[1] - a[1])) % 360


def _move(rel):
    rel = (rel + 540) % 360 - 180
    if abs(rel) <= 30:
        return "T"
    if abs(rel) > 150:
        return "U"
    return "R" if rel > 0 else "L"


def _meters(a, b):
    kx = 111_320 * math.cos(math.radians(a[1]))
    return math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320)


def _oneway(props):
    return props.get("oneway") in ("yes", "1", "true")


def _lanes_dir(props, forward):
    if _oneway(props):
        value = props.get("lanes")
    else:
        value = props.get("lanes:forward" if forward else "lanes:backward")
        if not value and props.get("lanes"):
            try:
                value = str(max(1, int(props["lanes"]) // 2))
            except ValueError:
                value = None
    try:
        return int(str(value).split(";")[0]) if value else None
    except ValueError:
        return None


def read_ways(path, box=TASHKENT):
    ways = []
    south, west, north, east = box
    with open(path, "rb") as handle:
        for line in handle:
            line = line.strip(b"\x1e \r\n")
            if not line:
                continue
            try:
                feature = json.loads(line)
            except ValueError:
                continue
            props = feature.get("properties") or {}
            geom = feature.get("geometry") or {}
            if props.get("highway") not in CLASS or geom.get("type") != "LineString":
                continue
            coords = [(round(x, 7), round(y, 7)) for x, y in geom["coordinates"]]
            if any(south <= y <= north and west <= x <= east for x, y in coords):
                ways.append((props["highway"], props, coords))
    return ways


def read_signals(path, box=TASHKENT):
    out = []
    if not path or not os.path.isfile(path):
        return out
    south, west, north, east = box
    with open(path, "rb") as handle:
        for line in handle:
            if b"traffic_signals" not in line:
                continue
            try:
                feature = json.loads(line.strip(b"\x1e \r\n"))
            except ValueError:
                continue
            geom = feature.get("geometry") or {}
            if geom.get("type") == "Point":
                x, y = geom["coordinates"][:2]
                if south <= y <= north and west <= x <= east:
                    out.append((x, y))
    return out


class _Grid:
    def __init__(self, points, cell=0.0006):
        self.cell = cell
        self.cells = collections.defaultdict(list)
        for point in points:
            self.cells[(int(point[0] / cell), int(point[1] / cell))].append(point)

    def near(self, point, meters):
        gx, gy = int(point[0] / self.cell), int(point[1] / self.cell)
        return [q for dx in (-1, 0, 1) for dy in (-1, 0, 1)
                for q in self.cells.get((gx + dx, gy + dy), ()) if _meters(point, q) <= meters]


def approaches(ways, signals=()):
    """Подходы к перекрёсткам: куда с них можно уехать по геометрии, стрелки (если есть)."""
    use = collections.defaultdict(list)
    for index, (_hw, _props, coords) in enumerate(ways):
        for k, point in enumerate(coords):
            use[point].append((index, k))
    nodes = _Grid([p for p, users in use.items() if len({j for j, _ in users}) >= 2])
    lights = _Grid(signals)
    out = []
    for i, (hw, props, coords) in enumerate(ways):
        oneway = _oneway(props)
        name = (props.get("name") or "").strip()
        for forward in ((True,) if oneway else (True, False)):
            end = coords[-1] if forward else coords[0]
            prev = coords[-2] if forward else coords[1]
            if len({j for j, _ in use[end]}) < 2:
                continue
            heading = _bearing(prev, end)
            cluster = set(nodes.near(end, CLUSTER_METERS))
            arms = {}
            for q in cluster:
                for j, k in use[q]:
                    if j == i:
                        continue
                    hw2, props2, coords2 = ways[j]
                    # Выезд с парковки, двора, сервисный проезд — не перекрёсток:
                    # иначе пешеходный светофор посреди квартала с выездом из
                    # парковки становился «подходом», и стрелки вставали у зебры
                    # (Амира Темура у Юридического университета, 15.12).
                    if CLASS[hw2] > EXIT_MAX_CLASS:
                        continue
                    for step in ((1,) if _oneway(props2) else (1, -1)):
                        if not 0 <= k + step < len(coords2) or coords2[k + step] in cluster:
                            continue
                        m = k
                        while 0 <= m + step < len(coords2):
                            m += step
                            if _meters(q, coords2[m]) >= ARM_METERS:
                                break
                        rel = _bearing(end, coords2[m]) - heading
                        move = _move(rel)
                        if name and (props2.get("name") or "").strip() == name and move == "L" \
                                and abs((rel + 540) % 360 - 180) > 120:
                            move = "U"
                        key = (j, step)
                        if key not in arms or CLASS[hw2] < arms[key][1]:
                            arms[key] = (move, CLASS[hw2])
            moves = collections.Counter(move for move, _cls in arms.values())
            if not arms or set(moves) == {"T"}:
                continue
            key = "turn:lanes" if oneway else ("turn:lanes:forward" if forward else "turn:lanes:backward")
            label = props.get(key)
            if not label and not oneway and forward and not props.get("turn:lanes:backward"):
                label = props.get("turn:lanes")
            side = lambda move: min([cls for mv, cls in arms.values() if mv == move] or [9])
            tail = coords[-4:] if forward else list(reversed(coords[:4]))
            out.append({
                "at": [round(end[0], 6), round(end[1], 6)], "heading": round(heading),
                "line": [[round(x, 6), round(y, 6)] for x, y in tail],
                "cls": CLASS[hw], "oneway": oneway, "lanes": _lanes_dir(props, forward),
                "name": props.get("name") or "",
                "moves": "".join(ch for ch in MOVES if moves[ch]),
                "left_major": side("L") <= 4, "right_major": side("R") <= 4,
                "signal": bool(lights.near(end, SIGNAL_METERS)),
                "label": parse_turn_lanes(label),
            })
    return out


# --- Модель --------------------------------------------------------------------

def answers_of(lanes):
    """Ответы модератора, которые дали бы такую раскладку (для обучения)."""
    return {"n": len(lanes), "moves": "".join(ch for ch in MOVES if any(ch in lane for lane in lanes)),
            "left": sum("L" in lane for lane in lanes), "right": sum("R" in lane for lane in lanes)}


def _features(item, answers, index):
    n = answers["n"]
    pos = "only" if n == 1 else "first" if index == 0 else "last" if index == n - 1 else "mid"
    in_left = index < answers["left"]
    in_right = index >= n - answers["right"]
    return {"pos": pos, "n": str(min(n, 4)), "posn": pos + str(min(n, 4)),
            "inL": in_left, "inR": in_right, "nl": str(answers["left"]), "nr": str(answers["right"]),
            "U": "U" in answers["moves"], "T": "T" in answers["moves"],
            "cls": "a" if item.get("cls", 9) <= 3 else "b" if item.get("cls", 9) <= 5 else "c",
            "Lmaj": bool(item.get("left_major")), "ow": bool(item.get("oneway"))}


class LaneModel:
    """Наивный Байес по двум решениям на полосу: «прямо» и «разворот»."""

    def __init__(self):
        self.counts = {"T": collections.Counter(), "U": collections.Counter()}
        self.table = {"T": collections.defaultdict(collections.Counter),
                      "U": collections.defaultdict(collections.Counter)}
        self.examples = 0

    def fit(self, examples):
        """examples — [(подход, раскладка)]."""
        for item, lanes in examples:
            answers = answers_of(lanes)
            for index, lane in enumerate(lanes):
                features = _features(item, answers, index)
                for target in ("T", "U"):
                    y = target in lane
                    self.counts[target][y] += 1
                    for key, value in features.items():
                        self.table[target][(key, value)][y] += 1
            self.examples += 1
        return self

    def _prob(self, target, features):
        counts = self.counts[target]
        total = sum(counts.values())
        if not total:
            return 0.5
        score = {}
        for y in (True, False):
            s = math.log((counts[y] + 1) / (total + 2))
            for key, value in features.items():
                s += math.log((self.table[target][(key, value)][y] + 0.5) / (counts[y] + 1))
            score[y] = s
        top = max(score.values())
        yes, no = math.exp(score[True] - top), math.exp(score[False] - top)
        return yes / (yes + no)

    def predict(self, item, answers):
        """Ответы {n, moves, left, right} → (раскладка ['LT', 'T', …], уверенность 0–1)."""
        n = max(1, min(8, int(answers["n"])))
        moves = answers.get("moves") or "T"
        left = max(0, min(n, int(answers.get("left") or 0))) if "L" in moves else 0
        right = max(0, min(n, int(answers.get("right") or 0))) if "R" in moves else 0
        if "L" in moves and not left:
            left = 1
        if "R" in moves and not right:
            right = 1
        answers = {"n": n, "moves": moves, "left": left, "right": right}
        lanes, sure = [], 1.0
        for index in range(n):
            features = _features(item, answers, index)
            lane = ""
            if index < left:
                lane += "L"
            # «Прямо»: полоса без поворотов — всегда; с поворотом — по модели.
            turn_lane = index < left or index >= n - right
            if "T" in moves:
                if not turn_lane:
                    lane += "T"
                else:
                    p = self._prob("T", features)
                    sure *= max(p, 1 - p)
                    if p >= 0.5:
                        lane += "T"
            if index >= n - right:
                lane += "R"
            if "U" in moves and index == 0:
                p = self._prob("U", features)
                sure *= max(p, 1 - p)
                if p >= 0.5:
                    lane += "U"
            lanes.append("".join(ch for ch in MOVES if ch in lane) or "T")
        if "U" in moves and not any("U" in lane for lane in lanes):
            lanes[0] = "".join(ch for ch in MOVES if ch in lanes[0] + "U")
        return [drawable(lane, n) for lane in lanes], round(sure, 3)


# Сочетания, для которых у карты есть значок стрелки (build_roads.TURN_SETS).
# Прочие сборка свела бы к «прямо» и потеряла поворот.
DRAWABLE = {"L", "T", "R", "U", "LT", "TR", "LR", "LU"}


def drawable(lane, n):
    """Ближайшее рисуемое сочетание: поворот важнее «прямо», «прямо» — разворота."""
    if lane in DRAWABLE:
        return lane
    if lane == "LTU":
        return "LU" if n > 1 else "LT"
    if lane == "TU":
        return "T"
    if "L" in lane and "R" in lane:
        return "LR"
    return lane.replace("U", "") or "T"


def default_answers(item):
    """Подстановка до ответа: число полос из OSM (или по классу), «куда» — по геометрии."""
    n = item.get("lanes") or {1: 3, 2: 3, 3: 3, 4: 2}.get(item.get("cls"), 2)
    moves = item.get("moves") or "T"
    return {"n": n, "moves": moves, "left": 1 if "L" in moves else 0, "right": 1 if "R" in moves else 0}


def build(roads_path, points_path=None, box=TASHKENT):
    rows = approaches(read_ways(roads_path, box), read_signals(points_path, box))
    labels = [row for row in rows if row["label"]]
    labelled = _Grid([tuple(row["at"]) for row in labels])
    headings = {tuple(row["at"]): row["heading"] for row in labels}

    def has_arrows_nearby(row):
        # Стрелки уже стоят на соседнем куске того же подхода: OSM режет улицу
        # на куски, и кусок без turn:lanes в очереди перезаписал бы хорошие
        # стрелки своими (Навои у Амира Темура, 15.12).
        for spot in labelled.near(tuple(row["at"]), LABELLED_NEAR_METERS):
            if abs((headings[spot] - row["heading"] + 540) % 360 - 180) <= 30:
                return True
        return False

    queue = [row for row in rows if not row["label"] and row["cls"] <= QUEUE_MAX_CLASS
             and ("L" in row["moves"] or "R" in row["moves"]) and not has_arrows_nearby(row)]
    # Сначала магистрали со светофором — там стрелки видит каждый.
    queue.sort(key=lambda row: (row["cls"], not row["signal"], row["at"]))
    for row in queue:
        row.pop("label", None)
    return {"version": 1, "labels": labels, "queue": queue}


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("roads")
    parser.add_argument("points", nargs="?")
    parser.add_argument("--out", required=True)
    args = parser.parse_args()
    payload = build(args.roads, args.points)
    with open(args.out + ".tmp", "w", encoding="utf-8") as handle:
        json.dump(payload, handle, ensure_ascii=False, separators=(",", ":"))
    os.replace(args.out + ".tmp", args.out)
    print(f"стрелки полос: примеров {len(payload['labels'])}, в очереди {len(payload['queue'])} "
          f"(со светофором {sum(1 for r in payload['queue'] if r['signal'])})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
