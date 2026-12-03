#!/usr/bin/env python3
"""Улицы целиком и перекрёстки для поиска на телефоне (7.1).

Адресный файл клетки (`_a`) знает улицу, только если у неё есть дом с
`addr:street` + `addr:housenumber` — а это треть домов: улица без домов с
адресом в своём поиске не существовала вовсе. Здесь улица берётся с самих
дорог: каждая именованная улица — одна запись с точкой посередине, плюс
перекрёстки двух разноимённых улиц («Навои × Абая»).

Файл клетки — новый набор `u` (`road2_<клетка>_u.json`), старые сборки его не
просят:

    {"version": 1,
     "streets":   [{"n": имя, "p": [lat, lon], "c": класс, "a": [...], "o": [...]}],
     "crossings": {"names": [[короткое имя, русское?], …],
                   "at":    [[номер имени A, номер имени B, lat, lon], …]}}

Телефон собирает «A × B» сам (AddressBook): таблица имён в разы легче,
чем строка на каждый перекрёсток.

Улица, которая уже есть в адресном файле (то же имя и дом рядом), сюда не
пишется: у неё точка — ближайший к машине дом, и второй строки ей не нужно.
"""
import json
import math
import os
from array import array
from collections import Counter, defaultdict
from difflib import SequenceMatcher

import search_names

SET_STREETS = "u"

# Дороги, которые называют улицами. Съезды (`*_link`) — нет: их имя — имя
# главной дороги, а узлы съездов дали бы ложные перекрёстки.
STREET_CLASSES = {
    "motorway": 1, "trunk": 2, "primary": 3, "secondary": 4, "tertiary": 5,
    "residential": 6, "unclassified": 6, "living_street": 6, "pedestrian": 6, "road": 6,
}
# Перекрёстки — только улиц tertiary и выше или с домами: иначе каждый
# переулок махалли дал бы десяток «перекрёстков», которые никто не ищет.
CROSSING_MAX_CLASS = 5
CROSSING_MIN_HOUSES = 3
# Куски одной улицы, разорванные в OSM (нет отрезка, другой класс посреди),
# — одна улица, если концы ближе этого.
JOIN_METERS = 200.0
# Одна пара улиц пересекается в нескольких узлах (две проезжие части) — один
# перекрёсток, если узлы ближе этого.
CROSSING_DEDUP_METERS = 150.0
# Улица из адресного файла с тем же именем считается той же, если её дом
# ближе этого к линии.
COVER_METERS = 300.0
# Два написания одного имени («Sog'uniy» и «Saguniy») похожи сильнее этого.
KIN_RATIO = 0.8
CROSS = " × "
SCALE = 1e5
_GRID = 0.002   # ~200 м: ведро для склейки концов
LAT_METERS = 111_320.0


def _meters(lon1, lat1, lon2, lat2):
    scale = math.cos(math.radians((lat1 + lat2) / 2))
    return math.hypot((lat2 - lat1) * LAT_METERS, (lon2 - lon1) * LAT_METERS * scale)


def _vertex(lon, lat):
    return round(lon * 1e7), round(lat * 1e7)


class Way:
    __slots__ = ("key", "name", "ru", "current", "old", "code", "coords")

    def __init__(self, key, name, ru, current, old, code, coords):
        self.key, self.name, self.ru = key, name, ru
        self.current, self.old, self.code = current, old, code
        self.coords = coords   # array('d'): lon, lat, lon, lat…

    def points(self):
        c = self.coords
        return [(c[i], c[i + 1]) for i in range(0, len(c) - 1, 2)]


def read_ways(roads_path):
    """roads.geojsonl → [Way] именованных улиц. Потоком: держим только
    именованные улицы, координаты — плоским массивом."""
    ways = []
    for line in _features(roads_path):
        if '"name' not in line:
            continue
        try:
            feature = json.loads(line)
        except ValueError:
            continue
        properties = feature.get("properties") or {}
        code = STREET_CLASSES.get(properties.get("highway"))
        name = (properties.get("name") or "").strip()
        if code is None or not name:
            continue
        geometry = feature.get("geometry") or {}
        if geometry.get("type") != "LineString":
            continue
        points = [p for p in geometry.get("coordinates") or []
                  if isinstance(p, (list, tuple)) and len(p) >= 2]
        if len(points) < 2:
            continue
        key = search_names.fold(name)
        if not key:
            continue
        current = [v for k in search_names._keys_of(properties, search_names.CURRENT_FAMILIES,
                                                    search_names.CURRENT_KEYS)
                   for v in search_names.split_values(properties.get(k))]
        old = [v for k in search_names._keys_of(properties, search_names.OLD_FAMILIES, ("old_name",))
               for v in search_names.split_values(properties.get(k))]
        coords = array("d")
        for p in points:
            coords.append(float(p[0]))
            coords.append(float(p[1]))
        ways.append(Way(key, name, (properties.get("name:ru") or "").strip(),
                        tuple(current), tuple(old), code, coords))
    return ways


def _features(path):
    if not path or not os.path.exists(path):
        return
    with open(path, encoding="utf-8") as handle:
        for line in handle:
            line = line.lstrip("\x1e").strip()
            if line:
                yield line


class _Union:
    def __init__(self, count):
        self.parent = list(range(count))

    def find(self, item):
        while self.parent[item] != item:
            self.parent[item] = self.parent[self.parent[item]]
            item = self.parent[item]
        return item

    def join(self, a, b):
        a, b = self.find(a), self.find(b)
        if a != b:
            self.parent[max(a, b)] = min(a, b)


class Street:
    """Одна улица: куски с одним именем, связанные узлами или разрывом
    короче JOIN_METERS."""
    __slots__ = ("ways", "name", "ru", "alts", "olds", "code", "point", "houses", "covered")

    def __init__(self, ways):
        self.ways = ways
        self.code = min(w.code for w in ways)
        self.name = _top(Counter(w.name for w in ways))
        self.ru = _top(Counter(w.ru for w in ways if w.ru))
        current, old = Counter(), Counter()
        for way in ways:
            current.update(way.current)
            old.update(way.old)
        self.alts, self.olds = search_names.dedup(search_names._ranked(current),
                                                  search_names._ranked(old), self.name)
        self.point = _middle(ways)
        self.houses = 0
        self.covered = False


def _top(counter):
    if not counter:
        return ""
    return sorted(counter.items(), key=lambda kv: (-kv[1], kv[0]))[0][0]


def _length(points):
    return sum(_meters(a[0], a[1], b[0], b[1]) for a, b in zip(points, points[1:]))


def _middle(ways):
    """Середина самой длинной связной цепочки: центр масс её отрезков,
    посаженный на ближайшую точку самой линии (у изогнутой улицы центр масс
    лежит в стороне)."""
    parts = _connected(ways)
    best = max(parts, key=lambda part: (sum(_length(w.points()) for w in part),
                                        -min(w.coords[1] for w in part)))
    total = sx = sy = 0.0
    segments = []
    for way in best:
        points = way.points()
        for a, b in zip(points, points[1:]):
            length = _meters(a[0], a[1], b[0], b[1])
            total += length
            sx += (a[0] + b[0]) / 2 * length
            sy += (a[1] + b[1]) / 2 * length
            segments.append((a, b))
    if total <= 0 or not segments:
        first = best[0].points()[0]
        return first
    cx, cy = sx / total, sy / total
    best_point, best_distance = None, math.inf
    scale = math.cos(math.radians(cy))
    for a, b in segments:
        ax, ay = (a[0] - cx) * scale, a[1] - cy
        bx, by = (b[0] - cx) * scale, b[1] - cy
        dx, dy = bx - ax, by - ay
        span = dx * dx + dy * dy
        t = 0.0 if span == 0 else max(0.0, min(1.0, -(ax * dx + ay * dy) / span))
        px, py = ax + t * dx, ay + t * dy
        distance = px * px + py * py
        if distance < best_distance:
            best_distance = distance
            best_point = (cx + px / scale, cy + py)
    return best_point


def _connected(ways):
    """Куски, связанные общим узлом (без склейки через разрыв)."""
    union = _Union(len(ways))
    owner = {}
    for index, way in enumerate(ways):
        for lon, lat in way.points():
            vertex = _vertex(lon, lat)
            if vertex in owner:
                union.join(owner[vertex], index)
            else:
                owner[vertex] = index
    groups = defaultdict(list)
    for index, way in enumerate(ways):
        groups[union.find(index)].append(way)
    return [groups[key] for key in sorted(groups)]


def group_streets(ways):
    """Куски → улицы. Имя (fold основного) группирует кандидатов; одну улицу
    делают общий узел или концы ближе JOIN_METERS — одноимённые улицы разных
    районов остаются разными."""
    by_key = defaultdict(list)
    for way in ways:
        by_key[way.key].append(way)
    streets = []
    for key in sorted(by_key):
        group = by_key[key]
        union = _Union(len(group))
        owner = {}
        for index, way in enumerate(group):
            for lon, lat in way.points():
                vertex = _vertex(lon, lat)
                if vertex in owner:
                    union.join(owner[vertex], index)
                else:
                    owner[vertex] = index
        buckets = defaultdict(list)
        for index, way in enumerate(group):
            c = way.coords
            for lon, lat in ((c[0], c[1]), (c[-2], c[-1])):
                buckets[(int(lat // _GRID), int(lon // _GRID))].append((index, lon, lat))
        for (row, column), items in buckets.items():
            near = [other for dr in (-1, 0, 1) for dc in (-1, 0, 1)
                    for other in buckets.get((row + dr, column + dc), ())]
            for index, lon, lat in items:
                for other, olon, olat in near:
                    if other != index and union.find(other) != union.find(index) \
                            and _meters(lon, lat, olon, olat) <= JOIN_METERS:
                        union.join(index, other)
        parts = defaultdict(list)
        for index, way in enumerate(group):
            parts[union.find(index)].append(way)
        for root in sorted(parts):
            streets.append(Street(parts[root]))
    return streets


def _core_tokens(text):
    return set(search_names.fold(text).split()) - search_names.STREET_TYPE_WORDS


def _same_name(one, other):
    """Одна ли это улица по имени: равные слова без типа улицы или одно
    подмножество другого («Navoiy» в «Alisher Navoiy») — если в меньшем есть
    слово из трёх букв, а не одни цифры («1-tor» не равен «1-berk»)."""
    if not one or not other:
        return False
    if one == other:
        return True
    small, big = (one, other) if len(one) <= len(other) else (other, one)
    return small <= big and any(len(t) >= 3 and not t.isdigit() for t in small)


def _address_streets(addresses):
    """Адресные клетки → {клетка: [(наборы слов имён, точки домов)]}."""
    out = defaultdict(list)
    for cell, payload in addresses.items():
        for street in payload.get("streets") or []:
            names = [street.get("n", "")] + list(street.get("a") or [])
            tokens = [t for t in (_core_tokens(n) for n in names) if t]
            houses = list(search_names._street_points(street, SCALE))
            if tokens and houses:
                out[cell].append((tokens, houses))
    return out


def mark_covered(streets, addresses, cell_of):
    """Улица, у которой есть тёзка в адресном файле с домом рядом, — уже в
    поиске: `covered`, и её дома считаются (`houses`) для перекрёстков."""
    by_cell = _address_streets(addresses)
    for street in streets:
        names = [street.name] + list(street.alts)
        tokens = [t for t in (_core_tokens(n) for n in names) if t]
        if not tokens:
            continue
        vertices = [p for way in street.ways for p in way.points()]
        cells = {cell_of(lat, lon) for lon, lat in
                 [street.point] + [vertices[0], vertices[-1]]}
        for cell in sorted(cells):
            for address_tokens, houses in by_cell.get(cell, ()):
                if not any(_same_name(a, b) for a in address_tokens for b in tokens):
                    continue
                if _near_any(houses, vertices):
                    street.covered = True
                    street.houses += len(houses)


def _near_any(houses, vertices):
    step = COVER_METERS / LAT_METERS
    grid = defaultdict(list)
    for lon, lat in vertices:
        grid[(int(lat // step), int(lon // step))].append((lon, lat))
    for lat, lon in houses:
        row, column = int(lat // step), int(lon // step)
        for dr in (-1, 0, 1):
            for dc in (-1, 0, 1):
                for vlon, vlat in grid.get((row + dr, column + dc), ()):
                    if _meters(lon, lat, vlon, vlat) <= COVER_METERS:
                        return True
    return False


def _crossable(street):
    """Улица tertiary и выше — всегда; меньшая — с домами и не номерной
    проезд («Baraka 2-o'tish × Islomobod 9-o'tish» не ищут)."""
    if street.code <= CROSSING_MAX_CLASS:
        return True
    numbered = any(t[:1].isdigit() for t in _core_tokens(street.name))
    return street.houses >= CROSSING_MIN_HOUSES and not numbered


def _kin(one, two):
    """Не перекрёсток, а улица со своим же проездом («Munis × Munis
    3-o'tish») или с собой же под другим написанием («Alihontura Sog'uniy ×
    Alixon To'ra Saguniy»)."""
    a, b = _core_tokens(one.name), _core_tokens(two.name)
    words = lambda tokens: {t for t in tokens if not t.isdigit() and not t[:1].isdigit()}
    if words(a) and words(b) and (words(a) <= words(b) or words(b) <= words(a)):
        return True
    if one.ru and two.ru and _core_tokens(one.ru) == _core_tokens(two.ru):
        return True
    left, right = "".join(sorted(a)), "".join(sorted(b))
    return SequenceMatcher(None, left, right).ratio() >= KIN_RATIO


def short_name(name):
    """«Amir Temur shoh ko'chasi» → «Amir Temur»: в названии перекрёстка тип
    улицы только удлиняет строку. Ничего не осталось — имя как было."""
    words = [w for w in name.split() if search_names.fold(w) not in search_names.STREET_TYPE_WORDS]
    return " ".join(words) if words else name


def crossings(streets):
    """Узлы, где сходятся две разноимённые улицы → [(имя, lon, lat, другие имена)]."""
    eligible = [index for index, street in enumerate(streets) if _crossable(street)]
    at = defaultdict(set)
    for index in eligible:
        for way in streets[index].ways:
            for lon, lat in way.points():
                at[_vertex(lon, lat)].add(index)
    pairs = defaultdict(list)   # (i, j) → точки
    for vertex in sorted(at):
        owners = sorted(at[vertex])
        if len(owners) < 2:
            continue
        lon, lat = vertex[0] / 1e7, vertex[1] / 1e7
        for x in range(len(owners)):
            for y in range(x + 1, len(owners)):
                one, two = streets[owners[x]], streets[owners[y]]
                if one.ways[0].key == two.ways[0].key or _kin(one, two):
                    continue
                pairs[(owners[x], owners[y])].append((lon, lat))
    out = []
    kept = defaultdict(list)   # пара имён → взятые точки
    for (i, j), points in sorted(pairs.items()):
        one, two = streets[i], streets[j]
        # Главная улица первой, при равенстве — по алфавиту: строка не прыгает.
        if (two.code, two.name) < (one.code, one.name):
            one, two = two, one
        names = tuple(sorted((one.ways[0].key, two.ways[0].key)))
        for lon, lat in points:
            if any(_meters(lon, lat, klon, klat) < CROSSING_DEDUP_METERS for klon, klat in kept[names]):
                continue
            kept[names].append((lon, lat))
            out.append((one, two, lon, lat))
    return out


def crossing_names(street):
    """Имена улицы для перекрёстка: короткое основное и короткое русское,
    если оно другое."""
    main = short_name(street.name)
    ru = short_name(street.ru) if street.ru else ""
    return [main, ru] if ru and search_names.fold(ru) != search_names.fold(main) else [main]


def build(roads_path, addresses, cell_of):
    """roads.geojsonl + адресные клетки → ({клетка: файл набора u}, счётчики)."""
    ways = read_ways(roads_path)
    streets = group_streets(ways)
    del ways
    mark_covered(streets, addresses, cell_of)
    found = crossings(streets)
    cells = defaultdict(lambda: {"streets": [], "crossings": []})
    written = 0
    for street in streets:
        if street.covered:
            continue
        lon, lat = street.point
        record = {"n": street.name, "p": [round(lat * SCALE), round(lon * SCALE)], "c": street.code}
        if street.alts:
            record["a"] = list(street.alts)
        if street.olds:
            record["o"] = list(street.olds)
        cells[cell_of(lat, lon)]["streets"].append(record)
        written += 1
    for one, two, lon, lat in found:
        cells[cell_of(lat, lon)]["crossings"].append(
            (crossing_names(one), crossing_names(two), round(lat * SCALE), round(lon * SCALE)))
    out = {}
    for cell in sorted(cells):
        payload = cells[cell]
        payload["streets"].sort(key=lambda r: (r["n"], r["p"]))
        # Перекрёсток — пара номеров в таблице имён: одна «Навои» на
        # три десятка своих перекрёстков, а не тридцать копий.
        table, at = [], []
        number = {}
        for first, second, lat, lon in sorted(payload["crossings"]):
            pair = []
            for names in (first, second):
                key = tuple(names)
                if key not in number:
                    number[key] = len(table)
                    table.append(names)
                pair.append(number[key])
            at.append([pair[0], pair[1], lat, lon])
        out[cell] = {"version": 1, "streets": payload["streets"],
                     "crossings": {"names": table, "at": at}}
    stats = {"streets": len(streets), "written": written,
             "covered": sum(1 for s in streets if s.covered), "crossings": len(found)}
    return out, stats
