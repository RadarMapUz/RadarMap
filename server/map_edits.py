#!/usr/bin/env python3
"""Конструктор карты: хранилище правок и магнит.

Отдельный модуль, а не ещё двадцать тысяч строк в admin.py, по той же причине,
по какой отдельно живёт roads_gate.py: здесь считается геометрия, от которой
зависит, что увидит водитель, и такое должно быть чистыми функциями с тестами,
а не обработчиками HTTP, которые нельзя вызвать иначе как запросом.

Три вещи, которые определяют всё остальное.

МАГНИТ ЛИПНЕТ К НАШИМ ЖЕ ТАЙЛАМ, а не к сырому OSM и не к подложке Яндекса.
В панели видно ровно ту геометрию, которая поедет на телефон, — уже разрезанную,
склеенную и упрощённую. Иначе рисуешь по одной карте, а получаешь другую: объект,
идеально посаженный на сырую линию, на схеме окажется в стороне ровно настолько,
насколько её сдвинуло упрощение.

МАГНИТ НЕ РЕШАЕТ ЗА ЧЕЛОВЕКА. Две дороги на равном удалении — обе подсвечиваются,
объект не ставится. Это типичный случай проспекта с дублёром, и угадывание там
даёт разворот не с той проезжей части.

ХРАНИМ ТРИ ГЕОМЕТРИИ, а не одну: куда ткнул человек (raw), куда посадил магнит
(snapped) и описание дороги без её id (anchor). raw нужен, когда OSM обновится:
пересаживать объект надо от исходного намерения человека, а не от прошлой
посадки, иначе он уползает понемногу каждую неделю.
"""
import hashlib
import json
import math
import os
import sqlite3
import time

LAT_METERS = 111_320.0

# --- Пороги магнита. Числа из §8 плана конструктора.

# Дальше этого — это уже не «на дороге».
SNAP_METERS = 25.0
# То же самое для пальца.
#
# Палец накрывает на экране телефона метров сорок городской улицы, и требовать
# от него той же точности, что от курсора, — значит требовать невозможного:
# промах будет не ошибкой модератора, а свойством руки. Радиус увеличен, но
# всё остальное осталось: неоднозначность по-прежнему предъявляется на выбор,
# и именно поэтому больший радиус безопасен — он даёт больше кандидатов, а не
# больше догадок.
TOUCH_SNAP_METERS = 45.0
# Светофоры и стоп-линии стоят на перекрёстках, а не посреди улицы.
NODE_METERS = 15.0
# Две дороги ближе трёх метров друг к другу — не гадаем.
AMBIGUOUS_METERS = 3.0

# Статусы правки. Не удаляем никогда: ручная работа — единственные данные в
# системе, которые нельзя восстановить пересборкой.
DRAFT, ACCEPTED, PUBLISHED, WITHDRAWN = 0, 1, 2, 3

SCHEMA = """
CREATE TABLE IF NOT EXISTS map_edits(
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    kind         TEXT NOT NULL,
    status       INTEGER NOT NULL DEFAULT 0,
    geom         TEXT NOT NULL,
    raw          TEXT NOT NULL,
    anchor       TEXT,
    props        TEXT,
    fingerprint  TEXT,
    note         TEXT DEFAULT '',
    author       TEXT NOT NULL DEFAULT '',
    created      REAL NOT NULL,
    updated      REAL NOT NULL,
    version      INTEGER NOT NULL DEFAULT 1
);
CREATE INDEX IF NOT EXISTS idx_edits_kind ON map_edits(kind, status);

-- Перекрёстки из очереди «кривые узлы», которые модератор посмотрел и счёл
-- нормальными. Ключ — центр с шагом 1e-4° (~10 м): пересборка двигает центр
-- на сантиметры, а ответ должен пережить её.
CREATE TABLE IF NOT EXISTS junction_reviews(
    spot     TEXT PRIMARY KEY,
    verdict  TEXT NOT NULL,
    author   TEXT DEFAULT '',
    at       REAL NOT NULL
);

-- История геометрии. Отдельной таблицей, а не колонкой: у одной правки версий
-- много, и «кто и когда сдвинул эту улицу» через полгода спросят обязательно.
-- Восстановить это неоткуда — ручная работа единственная в системе, которую
-- нельзя пересобрать из OSM.
CREATE TABLE IF NOT EXISTS map_edit_history(
    id       INTEGER PRIMARY KEY AUTOINCREMENT,
    edit_id  INTEGER NOT NULL,
    version  INTEGER NOT NULL,
    geom     TEXT NOT NULL,
    props    TEXT,
    note     TEXT DEFAULT '',
    author   TEXT DEFAULT '',
    at       REAL NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_history_edit ON map_edit_history(edit_id, version);

-- Участки работы (этап 1 плана 14.12): кусок улицы между перекрёстками
-- магистралей, его состояние и ответы чек-листа. Ключ — отпечаток куска, не
-- номер: пересборка карты нумерацию меняет, а кусок остаётся тем же.
CREATE TABLE IF NOT EXISTS work_segments(
    key        TEXT PRIMARY KEY,
    name       TEXT DEFAULT '',
    cls        INTEGER,
    lat        REAL,
    lon        REAL,
    min_lat    REAL, max_lat REAL, min_lon REAL, max_lon REAL,
    length     INTEGER DEFAULT 0,
    district   TEXT DEFAULT '',
    city       TEXT DEFAULT '',
    state      TEXT NOT NULL DEFAULT 'new',
    who        TEXT DEFAULT '',
    taken_at   REAL,
    done_by    TEXT DEFAULT '',
    done_at    REAL,
    geom_hash  TEXT DEFAULT '',
    checks     TEXT DEFAULT '{}',
    reason     TEXT DEFAULT '',
    updated    REAL NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_segments_box ON work_segments(min_lat, max_lat);
CREATE INDEX IF NOT EXISTS idx_segments_district ON work_segments(district, state);

-- Счёт участков по клеткам карты: сколько их в каждом районе и городе. Нужен
-- для «проверено 34 из 120»; считается по мере просмотра и пересчитывается,
-- когда файл клетки изменился.
CREATE TABLE IF NOT EXISTS work_census(
    tile         TEXT PRIMARY KEY,
    stamp        TEXT NOT NULL,
    built        REAL NOT NULL,
    total        INTEGER NOT NULL DEFAULT 0,
    by_district  TEXT NOT NULL DEFAULT '{}',
    by_city      TEXT NOT NULL DEFAULT '{}'
);

-- Ответы на «можно ли отсюда налево/разворот?» экрана «Перекрёстки без
-- запретов» (91). Ключ — путь узлов OSM манёвра: так ответ узнаётся и в
-- пересчитанном списке карточек. «Нельзя» заводит правку turn_ban.
CREATE TABLE IF NOT EXISTS route_checks(
    move      TEXT PRIMARY KEY,
    junction  TEXT NOT NULL,
    answer    TEXT NOT NULL,
    edit_id   INTEGER,
    evidence  TEXT DEFAULT '',
    note      TEXT DEFAULT '',
    author    TEXT DEFAULT '',
    at        REAL NOT NULL
);
"""

# Виды правок. Список закрытый: неизвестный вид не попадает ни в таблицу, ни в
# запекание, и «панель завела новый вид раньше сборки» здесь невозможно —
# в отличие от точек, где такое допускается намеренно.
KINDS = {"lanes", "turn_lanes", "u_turn", "geometry", "point", "remove",
         "lock", "name", "area", "point_hide", "maxspeed"}
# Ограничение скорости едет не в тайлы, а в набор лимитов (extract_speed_limits.py
# читает экспорт admin.py --export-limit-edits): лимит говорит голосом и считает
# штраф, и живёт в своём подписанном наборе.
LIMIT_KINDS = {"maxspeed"}
# Приложение принимает лимит 20–150 и всё остальное выбрасывает молча, поэтому
# панель не пропускает меньше 20; сверху — 130, как знаки на наших дорогах.
LIMIT_MIN, LIMIT_MAX = 20, 130

# Правки маршрута (91). Едут не в тайлы, а в граф OSRM: сборка на маке
# забирает их чтением (admin.py --export-route-patches) и накладывает на
# выгрузку OSM (server/osrm/route_patches.py). Узлов OSM у панели нет —
# правка задаётся местом и азимутами, опору в OSM ищет сборка.
ROUTE_KINDS = {"turn_ban", "no_entry", "oneway", "unbarrier"}
KINDS |= ROUTE_KINDS

# Новые виды контракта 14.12. Панель их уже принимает и проверяет, чтобы
# следующие очереди (разметка, адреса, места) могли сохранять; сборка карты
# и маршрутов читает их по своему графику.
NEW_KINDS = {"road_attrs", "lane_layout", "hide_generated", "area_hide",
             "address", "venue", "street_alias"}
KINDS |= NEW_KINDS

# Названия видов для человека. Код — контракт с сервером и с запеканием, а на
# экране нужно слово: «lanes» в строке очереди читается как недоделка.
KIND_NAMES = {"lanes": "Полосы", "turn_lanes": "Направления полос",
              "u_turn": "Разворот", "geometry": "Своя геометрия",
              "point": "Обстановка", "remove": "Убрана дорога",
              "lock": "Размеченная область", "name": "Название",
              "area": "Местность", "turn_ban": "Запрет поворота",
              "point_hide": "Скрыта точка", "maxspeed": "Ограничение скорости",
              "no_entry": "Кирпич", "oneway": "Одностороннее",
              "unbarrier": "Убран барьер",
              "road_attrs": "Свойства дороги", "lane_layout": "Разметка полос",
              "hide_generated": "Скрыто нарисованное", "area_hide": "Убран контур",
              "address": "Адрес дома", "venue": "Место",
              "street_alias": "Название улицы для поиска"}

ROUTE_RESTRICTIONS = {"no_left_turn": "налево нельзя", "no_right_turn": "направо нельзя",
                      "no_straight_on": "прямо нельзя", "no_u_turn": "разворот нельзя"}
# Чем проверено. Яндекс годится для нашего графа, но не для OSM: такая правка
# в файл для OSM не попадёт (правила OSM о источниках).
EVIDENCE = {"survey": "был на месте", "dashcam": "регистратор", "imagery": "снимок Bing/Esri",
            "mapillary": "Mapillary", "yandex": "панорама Яндекса"}

# Виды местности — те же коды, что у слоёв из OSM: вода, зелень, рельсы,
# квартал. Панель заводит объект ТОГО ЖЕ вида, а не параллельный, поэтому он
# рисуется на телефоне тем же кодом и добавлять там нечего.
AREA_NAMES = {1: "Вода", 2: "Зелень", 3: "Рельсы", 4: "Квартал", 8: "Перекрёсток"}
# Контур перекрёстка — тот же код, что у асфальта узла в наборе «d»
# (build_roads.AREA_JUNCTION): сборка ставит его вместо своего.
AREA_JUNCTION = 8

# Почему дорогу убрали. Закрытым списком по той же причине, что и у своей
# геометрии: свободный текст через полгода превращается в «тест» и «см. выше».
REMOVE_REASONS = {"нет в жизни", "перекрыта", "ошибка OSM"}

# Радиус размеченной области по умолчанию, метры. Перекрёсток с подъездами —
# это примерно столько; меньше не накрывает подходы, больше захватывает соседние
# улицы, за которые никто не отвечал.
LOCK_METERS = 120.0
MAX_LOCK_METERS = 600.0

# Обстановка, которую ставят руками. Коды — те же, что у точек из OSM: панель
# заводит объект того же вида, а не параллельный, поэтому на телефоне он
# рисуется тем же кодом и ничего добавлять не надо.
POINT_NAMES = {1: "Светофор", 2: "Лежачий полицейский", 3: "Стоп-линия",
               4: "Разворот", 5: "Пешеходный переход", 6: "Стрелки полос",
               7: "Шлагбаум"}


def kind_name(kind):
    return KIND_NAMES.get(kind, kind)


# Столбцы, добавленные после первой версии таблицы. Миграция идёт при каждом
# открытии: существующий столбец пропускаем.
MIGRATED_COLUMNS = (
    # Отчёт сборки: версия правки, которую сборка видела, и почему не легла.
    ("built_at", "REAL"), ("built_version", "INTEGER"), ("build_reason", "TEXT"),
    # Выпуск, в который правка вошла (ставит служба выкатки по отчёту сборки).
    ("release_id", "INTEGER"),
    # Рамка правки — для выборки по карте без разбора JSON каждой строки.
    ("min_lat", "REAL"), ("max_lat", "REAL"), ("min_lon", "REAL"), ("max_lon", "REAL"),
)


def geom_bbox(geom):
    """(min_lat, max_lat, min_lon, max_lon) геометрии правки или None.

    Точка — [lon, lat], линия и контур — список таких пар."""
    if isinstance(geom, str):
        try:
            geom = json.loads(geom)
        except ValueError:
            return None
    if not isinstance(geom, (list, tuple)) or not geom:
        return None
    points = geom if isinstance(geom[0], (list, tuple)) else [geom]
    lats, lons = [], []
    for point in points:
        try:
            lons.append(float(point[0]))
            lats.append(float(point[1]))
        except (TypeError, ValueError, IndexError):
            return None
    return (min(lats), max(lats), min(lons), max(lons))


def ensure_tables(conn):
    conn.executescript(SCHEMA)
    have = {row[1] for row in conn.execute("PRAGMA table_info(map_edits)")}
    for name, kind in MIGRATED_COLUMNS:
        if name not in have:
            try:
                conn.execute(f"ALTER TABLE map_edits ADD COLUMN {name} {kind}")
            except sqlite3.OperationalError:
                pass       # другой процесс успел раньше
    conn.execute("CREATE INDEX IF NOT EXISTS idx_edits_bbox ON map_edits(min_lat, max_lat)")
    conn.execute("CREATE INDEX IF NOT EXISTS idx_edits_release ON map_edits(release_id)")
    for row in conn.execute("SELECT id, geom FROM map_edits WHERE min_lat IS NULL").fetchall():
        box = geom_bbox(row[1])
        if box:
            conn.execute("UPDATE map_edits SET min_lat=?, max_lat=?, min_lon=?, max_lon=? WHERE id=?",
                         (*box, row[0]))
    conn.commit()


# --------------------------------------------------------------------------
# Геометрия
# --------------------------------------------------------------------------

def meters_between(a, b):
    """Расстояние между (lon, lat) в метрах."""
    lon_scale = math.cos(math.radians((a[1] + b[1]) / 2))
    return math.hypot((b[1] - a[1]) * LAT_METERS,
                      (b[0] - a[0]) * LAT_METERS * lon_scale)


def bearing(a, b):
    """Азимут от a к b, градусы (0 — на север)."""
    lon_scale = math.cos(math.radians(a[1]))
    angle = math.degrees(math.atan2((b[0] - a[0]) * lon_scale, b[1] - a[1]))
    return angle + 360 if angle < 0 else angle


def nearest_on(point, line):
    """Ближайшая точка на ломаной, её азимут и расстояние.

    Проекция на ОТРЕЗОК, а не ближайшая вершина: между вершинами упрощённой
    линии бывает сотня метров, и посадка на вершину увела бы объект туда же.
    """
    best, best_bearing, best_distance = line[0], 0.0, float("inf")
    for i in range(1, len(line)):
        a, b = line[i - 1], line[i]
        lon_scale = math.cos(math.radians(a[1]))
        bx = (b[0] - a[0]) * LAT_METERS * lon_scale
        by = (b[1] - a[1]) * LAT_METERS
        px = (point[0] - a[0]) * LAT_METERS * lon_scale
        py = (point[1] - a[1]) * LAT_METERS
        norm = bx * bx + by * by
        t = max(0.0, min(1.0, (px * bx + py * by) / norm)) if norm else 0.0
        candidate = (a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t)
        distance = meters_between(point, candidate)
        if distance < best_distance:
            best, best_distance, best_bearing = candidate, distance, bearing(a, b)
    return best, best_bearing, best_distance


def nearest_node(point, line, meters=NODE_METERS):
    """Конец линии в радиусе — узел перекрёстка. None, если далеко.

    Именно КОНЕЦ, а не любая вершина: ways режутся на перекрёстках, поэтому
    перекрёсток — это всегда конец куска, а внутренняя вершина — форма дороги.
    """
    best, best_distance = None, meters
    for candidate in (line[0], line[-1]):
        distance = meters_between(point, candidate)
        if distance < best_distance:
            best, best_distance = candidate, distance
    return best


class Snap:
    """Что вышло у магнита. Отдельный класс, а не кортеж: у результата пять
    полей, и позиционный доступ к ним читался бы шифром."""

    def __init__(self, point, road=None, distance=float("inf"),
                 bearing_degrees=0.0, at_node=False, ambiguous=()):
        self.point = point
        self.road = road
        self.distance = distance
        self.bearing_degrees = bearing_degrees
        self.at_node = at_node
        # Дороги, между которыми магнит не стал выбирать. Пусто — выбор
        # однозначен.
        self.ambiguous = list(ambiguous)

    @property
    def on_road(self):
        return self.road is not None and not self.ambiguous

    @property
    def anchor(self):
        """Описание дороги БЕЗ её id.

        Id ведёт в OSM и не переживёт воскресной пересборки: у той же улицы
        назавтра другой way. Класс, азимут и имя переживают, и по ним объект
        пересаживается на новую геометрию.
        """
        if self.road is None:
            return None
        return {"cls": self.road.get("cls"),
                "name": self.road.get("name", ""),
                "bearing": round(self.bearing_degrees, 1),
                "atNode": self.at_node}


def candidates(point, roads, meters=SNAP_METERS):
    """Все дороги в радиусе захвата, ближняя первой.

    Отдельно от snap() и намеренно: магнит не выбирает за человека, но человеку
    надо чем-то ответить. «Приблизьте карту» ответом не является — приближение
    не разводит две проезжие части, они физически в двадцати метрах друг от
    друга. Список кандидатов, у каждого из которых УЖЕ посчитана своя посадка,
    позволяет выбрать без второго запроса на сервер.
    """
    out = []
    for road in roads:
        line = road.get("points") or []
        if len(line) < 2:
            continue
        candidate, azimuth, distance = nearest_on(point, line)
        if distance > meters:
            continue
        out.append({"road": road, "point": candidate,
                    "bearing": azimuth, "distance": distance})
    out.sort(key=lambda item: item["distance"])
    return out


def snap(point, roads, meters=SNAP_METERS, node_meters=NODE_METERS,
         prefer_node=False):
    """Посадить точку на ось ближайшей дороги.

    prefer_node — для объектов, которые стоят на перекрёстке по своей природе
    (светофор, стоп-линия). Для них узел старше проекции: посаженный на ось
    в полутора метрах от узла светофор на схеме висит рядом с перекрёстком,
    а не на нём.
    """
    found = candidates(point, roads, meters)
    if not found:
        return Snap(point)
    first = found[0]
    road, candidate = first["road"], first["point"]
    distance, azimuth = first["distance"], first["bearing"]

    # Неоднозначность: вторая дорога почти на том же расстоянии. Не выбираем
    # за человека — проспект с дублёром выглядит именно так.
    close = [item["road"] for item in found[1:]
             if item["distance"] - distance <= AMBIGUOUS_METERS]
    if close:
        return Snap(candidate, road, distance, azimuth, False, [road] + close)

    at_node = False
    if prefer_node:
        node = nearest_node(point, road["points"], node_meters)
        if node is not None:
            candidate, at_node = node, True
    return Snap(candidate, road, distance, azimuth, at_node)


def fingerprint(point, roads, radius=40.0):
    """Отпечаток окрестной геометрии OSM.

    Считается от того, что РЯДОМ, а не от одной дороги: правка держится за
    место, а не за линию. Дорога может исчезнуть, а место остаться, и наоборот.
    Сошёлся отпечаток — вокруг ничего не изменилось, правка едет молча.
    """
    parts = []
    for road in roads:
        line = road.get("points") or []
        if len(line) < 2:
            continue
        _, _, distance = nearest_on(point, line)
        if distance > radius:
            continue
        # Округляем до метра: дрожание последнего знака в экспорте OSM не
        # должно поднимать очередь на проверку.
        shape = ";".join(f"{round(x, 5)},{round(y, 5)}" for x, y in line)
        parts.append(f"{road.get('cls')}|{road.get('name', '')}|{shape}")
    parts.sort()
    return hashlib.sha256("\n".join(parts).encode()).hexdigest()[:16]


# --------------------------------------------------------------------------
# Хранилище
# --------------------------------------------------------------------------

def create(conn, kind, raw, snapped, anchor=None, props=None, note="",
           author="", fingerprint_value=None, status=DRAFT):
    if kind not in KINDS:
        raise ValueError(f"неизвестный вид правки: {kind}")
    # Панель не публикует: статус выше «принято» ставит только запекание с
    # машины владельца. Молча понижать до черновика тоже нельзя — модератор
    # нажал «Принять», увидел «Принято» и ушёл, а правка осталась лежать.
    if status not in (DRAFT, ACCEPTED):
        raise ValueError(f"панель не ставит статус {status}")
    now = time.time()
    box = geom_bbox(snapped) or (None, None, None, None)
    cursor = conn.execute(
        """INSERT INTO map_edits(kind, status, geom, raw, anchor, props,
                                 fingerprint, note, author, created, updated, version,
                                 min_lat, max_lat, min_lon, max_lon)
           VALUES(?,?,?,?,?,?,?,?,?,?,?,1,?,?,?,?)""",
        (kind, status, json.dumps(snapped, separators=(",", ":")),
         json.dumps(raw, separators=(",", ":")),
         json.dumps(anchor, separators=(",", ":")) if anchor else None,
         json.dumps(props or {}, separators=(",", ":")),
         fingerprint_value, note, author, now, now, *box))
    conn.commit()
    return cursor.lastrowid


def remember(conn, edit_id):
    """Отложить нынешнюю версию правки в историю.

    Зовётся ПЕРЕД изменением: сохраняем то, что было, а не то, что стало.
    Иначе история — это копия текущего состояния, то есть ничего.
    """
    row = conn.execute("SELECT * FROM map_edits WHERE id = ?",
                       (edit_id,)).fetchone()
    if row is None:
        return False
    conn.execute(
        """INSERT INTO map_edit_history(edit_id, version, geom, props, note,
                                        author, at)
           VALUES(?,?,?,?,?,?,?)""",
        (edit_id, row["version"], row["geom"], row["props"], row["note"],
         row["author"], time.time()))
    return True


def history(conn, edit_id):
    """Как правка выглядела раньше, свежее первым."""
    rows = conn.execute(
        "SELECT version, geom, props, note, author, at FROM map_edit_history "
        "WHERE edit_id = ? ORDER BY version DESC", (edit_id,)).fetchall()
    out = []
    for row in rows:
        out.append({"version": row["version"],
                    "geom": json.loads(row["geom"]),
                    "props": json.loads(row["props"]) if row["props"] else {},
                    "note": row["note"], "author": row["author"],
                    "at": row["at"]})
    return out


def update(conn, edit_id, version, **fields):
    """Правка по оптимистической блокировке.

    Версия обязательна и проверяется в WHERE. Модератор открывает панель с
    телефона и с ноутбука разом; без версии второе сохранение молча затирало бы
    первое, и узнать об этом было бы неоткуда.
    """
    allowed = {"status", "geom", "raw", "anchor", "props", "note"}
    unknown = set(fields) - allowed
    if unknown:
        raise ValueError(f"нельзя менять: {sorted(unknown)}")
    if not fields:
        return False
    sets, values = [], []
    for key, value in sorted(fields.items()):
        sets.append(f"{key} = ?")
        values.append(value if isinstance(value, str) or value is None
                      else json.dumps(value, separators=(",", ":")))
    # Историю пишем ДО изменения и только когда меняется геометрия или
    # свойства: заметка и статус меняются часто, и версия «поменяли статус»
    # засоряла бы историю тем, о чём никто не спросит.
    if "geom" in fields or "props" in fields:
        remember(conn, edit_id)
    if "geom" in fields:
        box = geom_bbox(fields["geom"]) or (None, None, None, None)
        for column, value in zip(("min_lat", "max_lat", "min_lon", "max_lon"), box):
            sets.append(f"{column} = ?")
            values.append(value)
    sets.append("updated = ?")
    values.append(time.time())
    sets.append("version = version + 1")
    values.extend([edit_id, version])
    changed = conn.execute(
        f"UPDATE map_edits SET {', '.join(sets)} WHERE id = ? AND version = ?",
        values).rowcount
    conn.commit()
    return changed == 1


# Метка автоматики «сдвинулось, посмотри». Живёт в заметке, а не отдельной
# колонкой: через полгода «почему эта правка помечена» вспомнит только текст,
# и держать причину рядом с меткой дешевле, чем сводить их запросом.
CHECK_MARK = "проверить"


def confirm(conn, edit_id, version):
    """«Посмотрел, всё верно» — снять метку автоматики.

    Не трогает ни геометрию, ни статус: правка и так опубликована. Убирается
    ровно то, что мешает ей уйти из очереди, — иначе очередь не пустеет
    никогда и её перестают открывать.
    """
    row = conn.execute("SELECT note FROM map_edits WHERE id = ?",
                       (edit_id,)).fetchone()
    if row is None:
        return False
    cleaned = " · ".join(part for part in (row["note"] or "").split(" · ")
                         if CHECK_MARK not in part)
    return update(conn, edit_id, version, note=cleaned)


def restore(conn, edit_id, version):
    """Вернуть снятую правку. Отмена — это возврат предыдущей версии, а не
    отдельный механизм: у нас есть версия, и её достаточно."""
    return update(conn, edit_id, version, status=ACCEPTED)


def withdraw(conn, edit_id, version):
    """Снять с публикации. НЕ удаление: история ручной работы не
    восстанавливается пересборкой, в отличие от всего остального в системе."""
    return update(conn, edit_id, version, status=WITHDRAWN)


def in_bbox(conn, south, west, north, east, limit=2000):
    """Правки в рамке карты.

    По рамке, а не целиком: в тайле Ташкента 71 595 дорог, и попытка показать
    страну убила бы панель на первом открытии. Потолок — чтобы плотный район
    не сделал того же. Выбор — по индексу рамок правок (min/max lat/lon), без
    разбора JSON у тех, что лежат далеко; линия, пересекающая рамку, входит
    даже когда начинается за её краем.
    """
    rows = conn.execute(
        "SELECT * FROM map_edits WHERE status != ? AND max_lat >= ? AND min_lat <= ? "
        "AND max_lon >= ? AND min_lon <= ? ORDER BY id LIMIT ?",
        (WITHDRAWN, south, north, west, east, int(limit))).fetchall()
    return [row_to_dict(row) for row in rows]


def locks(conn):
    """Размеченные области → [(точка, радиус в метрах)].

    Область — это заявление «здесь разбирались руками». Внутри неё автоматика
    смотрит и докладывает, но НИЧЕГО НЕ ДВИГАЕТ: перекрёсток, размеченный
    человеком по спутнику, не должен уезжать за тем, как его в очередной раз
    перерисовал случайный картограф.

    Без этого правила своя карта невозможна: каждая воскресная пересборка
    отчасти обесценивает предыдущую неделю работы, причём молча.
    """
    out = []
    for row in conn.execute("SELECT geom, props FROM map_edits "
                            "WHERE kind = 'lock' AND status IN (?, ?)",
                            (ACCEPTED, PUBLISHED)).fetchall():
        try:
            point = json.loads(row["geom"])
            props = json.loads(row["props"]) if row["props"] else {}
        except (ValueError, TypeError):
            continue
        if not isinstance(point, list) or len(point) < 2:
            continue
        radius = props.get("radius")
        if not isinstance(radius, (int, float)) or radius <= 0:
            radius = LOCK_METERS
        out.append(((float(point[0]), float(point[1])),
                    min(float(radius), MAX_LOCK_METERS)))
    return out


def inside_lock(point, areas):
    """Лежит ли точка в размеченной области."""
    for centre, radius in areas:
        if meters_between(point, centre) <= radius:
            return True
    return False


def by_id(conn, edit_id):
    """Одна правка по номеру — для поиска «#12».

    Снятые тоже находятся: номер называют, когда о правке уже говорили, и
    ответ «нет такой» на снятую правку был бы враньём — она есть, просто не
    едет на телефоны.
    """
    row = conn.execute("SELECT * FROM map_edits WHERE id = ?", (edit_id,)).fetchone()
    return row_to_dict(row) if row else None


def row_to_dict(row):
    edit = {"id": row["id"], "kind": row["kind"], "status": row["status"],
            "geom": json.loads(row["geom"]), "raw": json.loads(row["raw"]),
            "anchor": json.loads(row["anchor"]) if row["anchor"] else None,
            "props": json.loads(row["props"]) if row["props"] else {},
            "fingerprint": row["fingerprint"], "note": row["note"],
            "author": row["author"], "version": row["version"],
            # Когда завели и когда трогали в последний раз. Без этого строка
            # очереди не отвечает на «свежее это или лежит с весны», и решать
            # по ней нельзя: правку месячной давности снимают иначе, чем
            # вчерашнюю.
            "created": row["created"], "updated": row["updated"]}
    # Отчёт сборки и выпуск — по факту, не по календарю.
    keys = row.keys()
    for name in ("built_at", "built_version", "build_reason", "release_id"):
        edit[name] = row[name] if name in keys else None
    edit["draw"] = draw_of(edit)
    return edit


# Какие правки — линии, а какие точки.
#
# Разница не косметическая. Нарисованная дорога — ЛИНИЯ, и показывать её точкой
# значит не показывать сделанную работу вовсе; а взять у линии `geom[1]` как
# широту — это вторая ВЕРШИНА вместо координаты, то есть метка уезжает в
# случайное место. Ровно так и было, и выглядело как «панель ставит что-то
# сама».
LINE_KINDS = {"geometry", "remove", "road_attrs", "lane_layout", "street_alias"}
RING_KINDS = {"area"}


def draw_of(edit):
    """Чем правка рисуется на карте: точкой, линией или замкнутым контуром.

    Считает СЕРВЕР, и по той же причине, что ширину дороги: панель обязана
    рисовать то же, что увидит водитель, а вторая реализация в JavaScript
    разошлась бы с первой молча.
    """
    kind = edit.get("kind")
    geom = edit.get("geom") or []
    shape = "line" if kind in LINE_KINDS else (
        "ring" if kind in RING_KINDS else "point")
    if shape == "point":
        point = list(geom) if len(geom) == 2 and not isinstance(
            geom[0], (list, tuple)) else None
    else:
        point = list(geom[0]) if geom and isinstance(
            geom[0], (list, tuple)) else None
    out = {"shape": shape, "point": point}
    if kind != "geometry":
        return out
    # Ширина нарисованной дороги — та же формула, что у пришедшей из OSM:
    # полосы на метры полосы по классу. Иначе своя дорога на схеме была бы
    # шире или уже соседней при одинаковом классе.
    props = edit.get("props") or {}
    try:
        cls = int(props.get("cls") or 6)
    except (TypeError, ValueError):
        cls = 6
    flags = FLAG_ONEWAY if props.get("oneway") else 0
    lanes = props.get("lanes")
    if isinstance(lanes, int) and 1 <= lanes <= 15:
        flags |= min(lanes, MAX_LANES_BY_CLASS.get(cls, 8)) << FLAG_LANES_SHIFT
    out["cls"] = cls
    out["lanes"] = road_lanes_of(flags, cls)
    out["width"] = round(road_width_meters(flags, cls), 1)
    return out


# Что писать в тегах, отдавая дорогу в OSM. Класс → highway.
OSM_HIGHWAY = {1: "motorway", 2: "trunk", 3: "primary", 4: "secondary",
               5: "tertiary", 6: "residential", 7: "service"}


def as_osm(edit):
    """Нарисованная дорога в формате OSM XML — чтобы отдать её всем.

    Дорога, отданная в OSM, поддерживается всем миром; наша — только нами.
    Поэтому «отправить в OSM» не украшение, а способ перестать платить за
    поддержку в одиночку: отданная дорога вернётся к нам сама обычной
    воскресной пересборкой, и своя копия снимется по правилу «OSM догнал».

    XML, а не GeoJSON: JOSM открывает .osm файлом, и вставлять руками ничего
    не надо. Отрицательные id — соглашение OSM для того, чего ещё нет на
    сервере.
    """
    points = edit.get("geom") or []
    if not points or not isinstance(points[0], (list, tuple)):
        return ""
    props = edit.get("props") or {}
    tags = {"highway": OSM_HIGHWAY.get(props.get("cls"), "residential")}
    if props.get("oneway"):
        tags["oneway"] = "yes"
    if props.get("bridge"):
        tags["bridge"] = "yes"
    if props.get("tunnel"):
        tags["tunnel"] = "yes"
    if isinstance(props.get("lanes"), int):
        tags["lanes"] = str(props["lanes"])
    if props.get("name"):
        tags["name"] = str(props["name"])

    def escaped(value):
        return (str(value).replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace('"', "&quot;"))

    lines = ['<?xml version="1.0" encoding="UTF-8"?>',
             '<osm version="0.6" generator="RadarMap">']
    for index, pair in enumerate(points, start=1):
        lines.append('  <node id="-%d" lat="%.7f" lon="%.7f" />'
                     % (index, float(pair[1]), float(pair[0])))
    lines.append('  <way id="-1000">')
    for index in range(1, len(points) + 1):
        lines.append('    <nd ref="-%d" />' % index)
    for key, value in sorted(tags.items()):
        lines.append('    <tag k="%s" v="%s" />' % (key, escaped(value)))
    lines.append("  </way>")
    lines.append("</osm>")
    return "\n".join(lines) + "\n"


def export_accepted(conn):
    """Снимок правок для запекания в тайлы.

    Снимок, а не приращение: сборка накладывает состояние целиком, и «отменить»
    значит собрать тайлы без этой строки. Тот же приём, что у overrides камер.
    Правки маршрута сюда не входят: тайлам до них дела нет, а сверка по
    тайлам (osm_queue) двигала бы их по чужой геометрии.
    """
    rows = conn.execute(
        "SELECT * FROM map_edits WHERE status IN (?, ?) ORDER BY id",
        (ACCEPTED, PUBLISHED)).fetchall()
    return [row_to_dict(row) for row in rows if row["kind"] not in ROUTE_KINDS | LIMIT_KINDS]


def export_limit_edits(conn):
    """Снимок правок ограничения скорости для ежемесячной сборки лимитов."""
    rows = conn.execute(
        "SELECT * FROM map_edits WHERE status IN (?, ?) AND kind = 'maxspeed' ORDER BY id",
        (ACCEPTED, PUBLISHED)).fetchall()
    return [row_to_dict(row) for row in rows]


def limit_props_problem(kind, props):
    """Что не так с правкой лимита; None — годна. Лимит говорит голосом и
    считает штраф — число вне знаков, которые бывают на дорогах, не пропускаем."""
    if kind not in LIMIT_KINDS:
        return None
    limit = (props or {}).get("limit")
    if (not isinstance(limit, int) or isinstance(limit, bool) or not (LIMIT_MIN <= limit <= LIMIT_MAX)
            or limit % 5):
        return f"ограничение — число от {LIMIT_MIN} до {LIMIT_MAX}, кратное 5"
    return None


def u_turn_item(edit):
    """Разворот в формате маршрута: {kind, point, allow, gap_m, id, version}.

    Это надмножество строки правки: остальные поля (props, geom, draw) на
    месте, чтобы читатель мог брать то, что ему нужно."""
    props = edit.get("props") or {}
    item = dict(edit)
    item.update({"kind": "u_turn", "point": edit["geom"], "allow": bool(props.get("allow", True)),
                 "gap_m": props.get("gap_m"), "id": edit["id"], "version": edit["version"]})
    if "pocket" in props:
        item["pocket"] = props["pocket"]
    return item


def export_route_patches(conn):
    """Снимок правок маршрута для сборки графа — тоже снимок, а не приращение:
    снятая правка просто не попадает в следующий граф.

    Разворот в разрыве (u_turn нового смысла: есть поле allow) едет и сюда:
    карта рисует разрыв, а маршрут должен его знать, иначе картинка и
    маршрут разойдутся. Старые развороты без allow — точки обстановки, их
    маршрут не читал и не читает."""
    marks = ",".join("?" * len(ROUTE_KINDS))
    rows = conn.execute(
        f"SELECT * FROM map_edits WHERE status IN (?, ?) AND kind IN ({marks}) ORDER BY id",
        (ACCEPTED, PUBLISHED, *sorted(ROUTE_KINDS))).fetchall()
    items = [row_to_dict(row) for row in rows]
    turns = conn.execute(
        "SELECT * FROM map_edits WHERE status IN (?, ?) AND kind = 'u_turn' ORDER BY id",
        (ACCEPTED, PUBLISHED)).fetchall()
    for row in turns:
        edit = row_to_dict(row)
        if "allow" in (edit["props"] or {}):
            items.append(u_turn_item(edit))
    return {"version": 1, "updatedAt": time.strftime("%Y-%m-%d"), "items": items}


def _bearing_value(value):
    return isinstance(value, (int, float)) and not isinstance(value, bool) and 0 <= value <= 360


def route_props_problem(kind, props):
    """Что не так со свойствами правки маршрута; None — всё в порядке.

    Проверяет сервер, а не только форма: правка уходит в граф маршрутов, и
    запрет без азимута стал бы на сборке очередью «проверить» без объяснения,
    откуда она взялась."""
    if kind not in ROUTE_KINDS:
        return None
    if not isinstance(props, dict):
        return "нужны свойства правки"
    evidence = props.get("evidence")
    if evidence not in (None, "") and evidence not in EVIDENCE:
        return "неизвестный способ проверки"
    if kind == "turn_ban":
        if props.get("restriction") not in ROUTE_RESTRICTIONS:
            return "какой поворот запрещён: налево, направо, прямо или разворот"
        if not (_bearing_value(props.get("from_bearing")) and _bearing_value(props.get("to_bearing"))):
            return "нужны азимуты подхода и выезда"
        path = props.get("path")
        if path is not None:
            at = props.get("path_at")
            if not (isinstance(path, list) and len(path) >= 3
                    and all(isinstance(n, int) and n > 0 for n in path)):
                return "путь узлов OSM: не меньше трёх id"
            if not (isinstance(at, list) and len(at) == len(path)
                    and all(isinstance(p, list) and len(p) == 2 for p in at)):
                return "у каждого узла пути — координата"
    if kind in ("no_entry", "oneway") and not _bearing_value(props.get("bearing")):
        return "нужно направление (азимут)"
    return None


# --------------------------------------------------------------------------
# Проверка свойств новых видов (контракт 14.12)
# --------------------------------------------------------------------------

LINE_STYLES = {"solid", "dashed", "double"}
SURFACES = {"paved", "unpaved"}
GENERATED_WHAT = {"stop_line", "crossing", "light"}
AREA_HIDE_WHAT = {"island", "building"}
VENUE_OPS = {"add", "move", "rename", "remove", "kind"}
VENUE_KIND_MAX = 23
TURN_TOKENS = {"left", "slight_left", "sharp_left", "through", "right", "slight_right",
               "sharp_right", "reverse", "merge_to_left", "merge_to_right", "none", ""}
MAX_LANES_PER_SIDE = 12
# Граница Узбекистана с запасом — как у приложения.
UZ_LAT, UZ_LON = (36.5, 46.0), (55.5, 74.5)


def _is_number(value):
    return isinstance(value, (int, float)) and not isinstance(value, bool)


def _short_text(value, limit):
    return isinstance(value, str) and 0 < len(value.strip()) <= limit


def _texts(value, count=10, limit=100):
    return (value is None or (isinstance(value, list) and len(value) <= count
                              and all(_short_text(item, limit) for item in value)))


def hours_problem(hours):
    """{from, to, days} — часы действия полосы/зоны; None — годно."""
    if hours is None:
        return None
    if not isinstance(hours, dict):
        return "часы: нужны «с», «до» и дни"
    import re
    for key in ("from", "to"):
        text = hours.get(key)
        if not (isinstance(text, str) and re.fullmatch(r"([01]\d|2[0-3]):[0-5]\d", text)):
            return "часы: время в виде 07:00"
    days = hours.get("days")
    if days is not None and not (isinstance(days, list) and days
                                 and all(isinstance(d, int) and not isinstance(d, bool) and 1 <= d <= 7 for d in days)):
        return "часы: дни недели числами 1–7"
    return None


def _lane_problem(lane):
    if not isinstance(lane, dict):
        return "полоса — объект {turns, bus, line_left}"
    turns = lane.get("turns")
    if turns is not None:
        if not isinstance(turns, str) or any(part.strip() not in TURN_TOKENS for part in turns.split(";")):
            return "направления полосы — слова OSM через «;»: left, through, right…"
    if lane.get("bus") not in (None, True, False):
        return "признак «автобусная» — да или нет"
    if lane.get("line_left") not in (None, *LINE_STYLES):
        return "линия слева: solid, dashed или double"
    return None


def new_props_problem(kind, props, geom=None):
    """Что не так со свойствами нового вида; None — годно. Проверяет сервер, а
    не форма: следующие очереди сохраняют через тот же вход."""
    if kind not in NEW_KINDS and kind != "u_turn":
        return None
    if not isinstance(props, dict):
        return "нужны свойства правки"
    point = isinstance(geom, list) and len(geom) == 2 and all(_is_number(v) for v in geom)
    line = isinstance(geom, list) and len(geom) >= 2 and all(
        isinstance(p, list) and len(p) == 2 for p in geom)
    if kind == "u_turn":
        # Старые развороты (точка обстановки) без allow остаются как есть.
        if "allow" not in props:
            return None
        if not point:
            return "разворот — точка на разделительной"
        if not isinstance(props["allow"], bool):
            return "разворот: есть или нет (allow — да/нет)"
        gap = props.get("gap_m")
        if props["allow"] and gap is None:
            return "ширина разрыва, 8–40 м"
        if gap is not None and not (_is_number(gap) and 8 <= gap <= 40):
            return "ширина разрыва — от 8 до 40 м"
        pocket = props.get("pocket")
        if pocket is not None and not (isinstance(pocket, bool) or (_is_number(pocket) and 0 <= pocket <= 60)):
            return "карман — да/нет или длина до 60 м"
        return None
    if kind == "road_attrs":
        if not line:
            return "нужен кусок дороги (линия)"
        allowed = {"cls", "oneway", "bridge", "tunnel", "surface", "name"}
        unknown = set(props) - allowed - {"evidence"}
        if unknown:
            return "неизвестные свойства дороги: " + ", ".join(sorted(unknown))
        given = {key for key in allowed if key in props}
        if not given:
            return "укажите хотя бы одно свойство дороги"
        cls = props.get("cls")
        if "cls" in props and not (isinstance(cls, int) and not isinstance(cls, bool) and 1 <= cls <= 7):
            return "класс дороги — число от 1 до 7"
        if "oneway" in props and props["oneway"] not in (1, -1, 0) or isinstance(props.get("oneway"), bool):
            return "одностороннее: 1, -1 или 0"
        for key in ("bridge", "tunnel"):
            if key in props and not isinstance(props[key], bool):
                return f"{key}: да или нет"
        if "surface" in props and props["surface"] not in SURFACES:
            return "покрытие: paved или unpaved"
        if "name" in props and not (isinstance(props["name"], str) and len(props["name"]) <= 120):
            return "название — текст до 120 знаков"
        return None
    if kind == "lane_layout":
        if not line:
            return "нужен кусок дороги (линия)"
        sides = [key for key in ("fwd", "bwd") if props.get(key)]
        for key in ("fwd", "bwd"):
            lanes = props.get(key)
            if lanes is None:
                continue
            if not isinstance(lanes, list) or len(lanes) > MAX_LANES_PER_SIDE:
                return f"{key}: список полос, не больше {MAX_LANES_PER_SIDE}"
            for lane in lanes:
                problem = _lane_problem(lane)
                if problem:
                    return problem
        if not sides:
            return "нужна хотя бы одна сторона: fwd или bwd"
        if props.get("centre") not in (None, *LINE_STYLES):
            return "осевая: solid, dashed, double или пусто"
        return hours_problem(props.get("bus_hours"))
    if kind == "hide_generated":
        if not point:
            return "нужна точка"
        if props.get("what") not in GENERATED_WHAT:
            return "что скрыть: stop_line, crossing или light"
        return None
    if kind == "area_hide":
        if not point:
            return "нужна точка внутри контура"
        if props.get("what") not in AREA_HIDE_WHAT:
            return "что убрать: island или building"
        return None
    if kind == "address":
        if not point:
            return "нужна точка на доме"
        if not _short_text(props.get("street"), 80):
            return "нужна улица (до 80 знаков)"
        if not _short_text(props.get("number"), 12):
            return "нужен номер дома (до 12 знаков)"
        entrance = props.get("entrance")
        if entrance is not None:
            if not (isinstance(entrance, list) and len(entrance) == 2 and all(_is_number(v) for v in entrance)
                    and UZ_LAT[0] <= entrance[0] <= UZ_LAT[1] and UZ_LON[0] <= entrance[1] <= UZ_LON[1]):
                return "подъезд: [широта, долгота] внутри Узбекистана"
        return None
    if kind == "venue":
        if not point:
            return "нужна точка"
        op = props.get("op")
        if op not in VENUE_OPS:
            return "действие с местом: add, move, rename, remove или kind"
        if op != "add" and not _short_text(props.get("ref"), 80):
            return "нужен отпечаток места (ref)"
        if op in ("add", "kind"):
            kind_code = props.get("kind")
            if not (isinstance(kind_code, int) and not isinstance(kind_code, bool)
                    and 1 <= kind_code <= VENUE_KIND_MAX):
                return f"вид места — число от 1 до {VENUE_KIND_MAX}"
        if op in ("add", "rename") and not _short_text(props.get("name"), 100):
            return "нужно название места (до 100 знаков)"
        if not _texts(props.get("alts")) or not _texts(props.get("olds")):
            return "другие и прежние названия — списки строк"
        return None
    if kind == "street_alias":
        if not line:
            return "нужен кусок улицы (линия)"
        if not _short_text(props.get("street"), 80) or not _short_text(props.get("alias"), 80):
            return "нужны улица и другое название"
        if props.get("old") not in (None, True, False):
            return "«прежнее название» — да или нет"
        return None
    return None


# --------------------------------------------------------------------------
# Отчёт сборки → статусы правок (этап 0)
# --------------------------------------------------------------------------

NOT_LAID = "не легла"


def ingest_build_report(conn, report):
    """Принять edits_report.json: [{id, version, applied, reason}].

    Ставит правке built_at, built_version и build_reason (пусто — легла).
    Отчёт про устаревшую версию правки (её успели изменить после сборки)
    принимается как есть — built_version покажет, что он про прошлую
    версию, и панель не будет считать правку собранной. → (легло, не легло,
    неизвестных id)."""
    if isinstance(report, dict):
        report = report.get("items", report.get("edits", []))
    if not isinstance(report, list):
        raise ValueError("отчёт — список {id, version, applied, reason}")
    now = time.time()
    laid = failed = unknown = 0
    for item in report:
        try:
            edit_id = int(item["id"])
            version = int(item["version"])
            applied = bool(item["applied"])
        except (KeyError, TypeError, ValueError):
            raise ValueError("в отчёте строка без id, version или applied")
        reason = "" if applied else (str(item.get("reason") or "").strip()[:300] or NOT_LAID)
        changed = conn.execute(
            "UPDATE map_edits SET built_at = ?, built_version = ?, build_reason = ? WHERE id = ?",
            (now, version, reason, edit_id)).rowcount
        if not changed:
            unknown += 1
        elif applied:
            laid += 1
        else:
            failed += 1
    conn.commit()
    return laid, failed, unknown


def not_laid(conn, limit=100):
    """Принятые правки, которые последняя сборка не положила на дорогу —
    только про их нынешнюю версию (изменённая после сборки ждёт новой)."""
    rows = conn.execute(
        "SELECT * FROM map_edits WHERE status = ? AND built_at IS NOT NULL "
        "AND build_reason IS NOT NULL AND build_reason != '' AND built_version = version "
        "ORDER BY built_at DESC, id LIMIT ?", (ACCEPTED, int(limit))).fetchall()
    return [row_to_dict(row) for row in rows]


def mark_published_by_report(conn, release_id):
    """Служба выкатки опубликовала карту: правкам, вошедшим в ЭТУ сборку, —
    PUBLISHED и номер выпуска.

    Вошедшей считается правка с отчётом сборки «легла» про её нынешнюю
    версию. Нет отчёта — не ставим ничего: врать «у водителей» хуже, чем
    молчать. → число помеченных."""
    marks = ",".join("?" * len(ROUTE_KINDS | LIMIT_KINDS))
    changed = conn.execute(
        "UPDATE map_edits SET status = ?, release_id = ? WHERE status = ? AND built_at IS NOT NULL "
        "AND (build_reason IS NULL OR build_reason = '') AND built_version = version "
        f"AND kind NOT IN ({marks})",
        (PUBLISHED, int(release_id), ACCEPTED, *sorted(ROUTE_KINDS | LIMIT_KINDS))).rowcount
    conn.commit()
    return changed


def release_edits(conn, release_id):
    """Правки карты, вошедшие в выпуск, и сколько не легло в его сборку."""
    rows = conn.execute("SELECT * FROM map_edits WHERE release_id = ? ORDER BY id",
                        (int(release_id),)).fetchall()
    return [row_to_dict(row) for row in rows]


def recent(conn, author, limit=40):
    """Последние правки человека, снятые тоже: «вернуть» относится и к ним."""
    rows = conn.execute("SELECT * FROM map_edits WHERE author = ? ORDER BY updated DESC, id DESC "
                        "LIMIT ?", (author, int(limit))).fetchall()
    return [row_to_dict(row) for row in rows]


def ring_problem(ring):
    """Что не так с контуром; None — годен. Самопересечённый контур сборка
    выбросит молча, поэтому говорим об этом при сохранении."""
    if not isinstance(ring, list) or len(ring) < 3:
        return "нужно хотя бы три вершины"
    try:
        points = [(float(p[0]), float(p[1])) for p in ring]
    except (TypeError, ValueError, IndexError):
        return "вершины контура — пары чисел"
    if points[0] == points[-1]:
        points = points[:-1]
    n = len(points)
    if n < 3:
        return "нужно хотя бы три вершины"

    def orient(a, b, c):
        value = (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0])
        return (value > 0) - (value < 0)

    for i in range(n):
        a, b = points[i], points[(i + 1) % n]
        for j in range(i + 1, n):
            if j == i or (j + 1) % n == i or j == (i + 1) % n:
                continue
            c, d = points[j], points[(j + 1) % n]
            if (orient(a, b, c) * orient(a, b, d) < 0
                    and orient(c, d, a) * orient(c, d, b) < 0):
                return "контур пересекает сам себя — переставьте вершины"
    return None


def review_key(lon, lat):
    return f"{round(float(lat), 4):.4f},{round(float(lon), 4):.4f}"


def junction_reviews(conn):
    return {row["spot"]: row["verdict"] for row in
            conn.execute("SELECT spot, verdict FROM junction_reviews")}


def review_junction(conn, lon, lat, verdict, author=""):
    conn.execute("INSERT OR REPLACE INTO junction_reviews(spot, verdict, author, at) "
                 "VALUES(?, ?, ?, ?)", (review_key(lon, lat), verdict, author, time.time()))


def junction_queue(tiles_dir, south, west, north, east, reviewed, drawn, limit=30):
    """Перекрёстки, которые стоит посмотреть глазами.

    Источник — очередь сборки (junction_review.json рядом с тайлами): узлы,
    обведённые оболочкой или рассыпанные по узлам. Пока сборка с ней не
    прошла, — крупные площади узлов из набора «d»: именно там и бывают
    кляксы. Отвеченные «нормальный» и уже обведённые руками — не в очереди."""
    spots = []
    path = os.path.join(tiles_dir or "", "junction_review.json")
    try:
        with open(path, encoding="utf-8") as handle:
            payload = json.load(handle)
        for lon, lat, legs, way in payload.get("spots") or []:
            if south <= lat <= north and west <= lon <= east:
                spots.append({"point": [lon, lat], "legs": legs,
                              "why": "клякса по сборке" if way == "hull" else "узел рассыпался"})
    except (OSError, ValueError, TypeError):
        for area in load_areas(tiles_dir, south, west, north, east, sets=(SURFACE_SET,)):
            if area["kind"] != AREA_JUNCTION or len(area["points"]) < 3:
                continue
            size = abs(_ring_area_m2(area["points"]))
            if size < BIG_JUNCTION_M2:
                continue
            lon = sum(p[0] for p in area["points"]) / len(area["points"])
            lat = sum(p[1] for p in area["points"]) / len(area["points"])
            spots.append({"point": [lon, lat], "area": round(size), "why": "крупный узел"})
        spots.sort(key=lambda spot: -spot.get("area", 0))
    out = []
    for spot in spots:
        lon, lat = spot["point"]
        if review_key(lon, lat) in reviewed:
            continue
        if any(meters_between((lon, lat), centre) <= 40 for centre in drawn):
            continue
        out.append(spot)
        if len(out) >= limit:
            break
    return out


# Площадь узла, с которой он попадает в очередь, пока сборка не прислала свою.
BIG_JUNCTION_M2 = 1200.0


def _ring_area_m2(ring):
    k = LAT_METERS * math.cos(math.radians(ring[0][1]))
    total = 0.0
    for (x1, y1), (x2, y2) in zip(ring, ring[1:] + ring[:1]):
        total += (x1 * k) * (y2 * LAT_METERS) - (x2 * k) * (y1 * LAT_METERS)
    return total / 2.0


def route_checks(conn):
    """Ответы экрана «Перекрёстки без запретов»: путь манёвра → ответ."""
    return {row["move"]: dict(row) for row in conn.execute("SELECT * FROM route_checks")}


def answer_move(conn, card, move, answer, evidence="", note="", author=""):
    """Ответ модератора на манёвр карточки → id правки (для «нельзя») или None.

    «Нельзя» заводит принятую правку turn_ban с путём узлов OSM из карточки —
    сборка сверит его со свежей выгрузкой. «Можно» только помечает манёвр
    проверенным; прежний запрет при этом снимается (не удаляется)."""
    if answer not in ("allowed", "banned"):
        raise ValueError("ответ — allowed или banned")
    if evidence and evidence not in EVIDENCE:
        raise ValueError("неизвестный способ проверки")
    prior = conn.execute("SELECT * FROM route_checks WHERE move = ?", (move["key"],)).fetchone()
    if prior and prior["edit_id"]:
        row = conn.execute("SELECT version, status FROM map_edits WHERE id = ?", (prior["edit_id"],)).fetchone()
        if row and row["status"] != WITHDRAWN:
            withdraw(conn, prior["edit_id"], row["version"])
    edit_id = None
    if answer == "banned":
        lat, lon = card["at"]
        restriction = "no_u_turn" if move["kind"] == "uturn" else "no_left_turn"
        props = {"restriction": restriction, "from_bearing": move["from_bearing"] % 360,
                 "to_bearing": move["to_bearing"] % 360, "path": list(move["path"]),
                 "path_at": [list(p) for p in move["pts"]], "evidence": evidence,
                 "junction": card["key"]}
        problem = route_props_problem("turn_ban", props)
        if problem:
            raise ValueError(problem)
        edit_id = create(conn, "turn_ban", raw=[lon, lat], snapped=[lon, lat], props=props,
                         note=note or f"{' × '.join(card.get('streets', [])[:2])}: {ROUTE_RESTRICTIONS[restriction]}",
                         author=author, status=ACCEPTED)
    conn.execute(
        """INSERT OR REPLACE INTO route_checks(move, junction, answer, edit_id, evidence, note, author, at)
           VALUES(?,?,?,?,?,?,?,?)""",
        (move["key"], card["key"], answer, edit_id, evidence or "", note or "", author, time.time()))
    conn.commit()
    return edit_id


def undo_move(conn, move_key):
    """Отменить ответ: запрет снимается (история остаётся), манёвр снова ждёт."""
    prior = conn.execute("SELECT * FROM route_checks WHERE move = ?", (move_key,)).fetchone()
    if prior is None:
        return False
    if prior["edit_id"]:
        row = conn.execute("SELECT version, status FROM map_edits WHERE id = ?", (prior["edit_id"],)).fetchone()
        if row and row["status"] != WITHDRAWN:
            withdraw(conn, prior["edit_id"], row["version"])
    conn.execute("DELETE FROM route_checks WHERE move = ?", (move_key,))
    conn.commit()
    return True


# --------------------------------------------------------------------------
# Очередь работы
# --------------------------------------------------------------------------

# Дороги каких классов вообще стоит размечать руками. Дворовый проезд с одной
# полосой и так нарисован верно, а их половина всей сети: попади они в очередь,
# она стала бы бесконечной и потому бесполезной.
TODO_MAX_CLASS = 4
# Бит «полосы знаем» из build_roads. Дублируется числом, а не импортом:
# build_roads живёт на машине владельца и на VPS его может не быть вовсе, а
# панель обязана работать и там.
FLAG_LANES_TAGGED = 1 << 8
# Нарисовано руками. Тот же бит, что ставит сборка: телефон его не читает, а
# панели он нужен, чтобы отличать своё от чужого.
FLAG_HAND_DRAWN = 1 << 9
# Биты характера линии — те же, что читает телефон.
FLAG_ONEWAY, FLAG_BRIDGE, FLAG_TUNNEL, FLAG_RING = 1, 2, 4, 8
FLAG_LANES_SHIFT = 4
FLAG_LANES_MASK = 0b1111 << FLAG_LANES_SHIFT

# ТРЕТЬЯ копия таблицы ширин, и это плохо ровно настолько, насколько выглядит.
#
# Первая живёт в build_roads.py, вторая — в RoadShape.swift на телефоне. Их две
# потому, что сервер и клиент физически разные программы; третья появляется
# потому, что панель обязана рисовать то же, что увидит водитель, а импортировать
# build_roads она не может — тот живёт на машине владельца, и на VPS его может
# не быть вовсе.
#
# Расходиться им нельзя, и сторожит это тест: он сверяет числа здесь с числами
# в build_roads, когда тот доступен. Если однажды панель и сборка окажутся на
# одной машине навсегда — таблицу надо свести к одной.
LANE_METERS = {1: 3.75, 2: 3.75, 3: 3.75, 4: 3.5, 5: 3.5, 6: 3.5, 7: 4.5}
DEFAULT_LANES = {1: (3, 6), 2: (3, 6), 3: (3, 6),
                 4: (2, 4), 5: (2, 4), 6: (1, 2), 7: (1, 1)}
MAX_LANES_BY_CLASS = {1: 15, 2: 15, 3: 12, 4: 8, 5: 8, 6: 4, 7: 2}


def road_lanes_of(flags, cls):
    """Полос у дороги: сказанное тайлом, иначе дефолт класса."""
    lanes = (flags & FLAG_LANES_MASK) >> FLAG_LANES_SHIFT
    if not lanes:
        single, both = DEFAULT_LANES.get(cls, (1, 2))
        lanes = single if flags & FLAG_ONEWAY else both
    return min(lanes, MAX_LANES_BY_CLASS.get(cls, 8))


def road_width_meters(flags, cls):
    """Ширина проезжей части в метрах — ровно та, что нарисует телефон."""
    return road_lanes_of(flags, cls) * LANE_METERS.get(cls, 3.5)
# Ближе этого к дороге уже стоит правка — работа сделана.
DONE_METERS = 30.0


# --- Опора на id из OSM -----------------------------------------------------
#
# Правка привязывается к дороге геометрией: класс, имя, азимут, отпечаток. Так
# сделано потому, что id «не переживает» пересборку, — и это верно лишь
# отчасти. Id способа в OSM меняется, когда способ разрезали или удалили, а не
# когда подвинули точку: в большинстве случаев он находит ту же дорогу
# мгновенно и точно, там где геометрический поиск каждую неделю кладёт в
# очередь «посмотрите» то, что не двигалось вовсе.
#
# Поэтому id — ПОДСКАЗКА, а не замена: сначала он, потом прежний геометрический
# поиск, и только потом «правка потеряла опору».

# Ближе этого опора считается той же дорогой. Двадцать метров — половина
# захвата магнита: середина улицы за неделю так далеко не уезжает, а соседняя
# проезжая часть на проспекте дальше.
IDENTITY_METERS = 20.0
# И азимут должен сойтись: на развязке две дороги проходят в метрах друг от
# друга, но под разными углами.
IDENTITY_BEARING = 25.0


def identity_path(tiles_dir, lat, lon):
    row = int(math.floor((lat + 90) / TILE_DEGREES_V1))
    column = int(math.floor((lon + 180) / TILE_DEGREES_V1))
    return os.path.join(tiles_dir, f"ids_{row}_{column}.json")


def load_identities(tiles_dir, lat, lon):
    """Опоры клетки: {id из OSM: (lon, lat, азимут, класс)}.

    Файл лежит рядом с тайлами, но вне индекса: телефон его не просит никогда,
    читает только панель. Нет файла — пустой словарь, и всё работает как
    раньше, геометрией.
    """
    path = identity_path(tiles_dir, lat, lon)
    try:
        with open(path, encoding="utf-8") as handle:
            payload = json.load(handle)
    except (OSError, ValueError):
        return {}
    out = {}
    for row in payload.get("roads") or []:
        try:
            osm_id, ilat, ilon, bearing, cls = row
            out[str(osm_id)] = (float(ilon) / SCALE, float(ilat) / SCALE,
                                float(bearing), int(cls))
        except (TypeError, ValueError):
            continue
    return out


def identity_at(tiles_dir, point, bearing_degrees):
    """Какая дорога OSM стоит в этом месте под этим углом. None — не нашлось.

    Зовётся в момент правки: человек ткнул в дорогу, и мы записываем, ЧТО это
    было по мнению OSM на сегодняшней сборке.
    """
    lon, lat = point
    best, best_distance = None, IDENTITY_METERS
    for osm_id, (ilon, ilat, bearing, _) in load_identities(tiles_dir, lat, lon).items():
        distance = meters_between((lon, lat), (ilon, ilat))
        if distance > best_distance:
            continue
        if _bearing_apart(bearing, bearing_degrees) > IDENTITY_BEARING:
            continue
        best, best_distance = osm_id, distance
    return best


def identity_place(tiles_dir, osm_id, near):
    """Где эта дорога OSM оказалась на СВЕЖЕЙ сборке. None — id исчез.

    Исчез он ровно в двух случаях: способ разрезали или удалили. Оба означают,
    что дальше работает геометрический поиск, а не что правка потеряна.
    """
    if not osm_id:
        return None
    lon, lat = near
    found = load_identities(tiles_dir, lat, lon).get(str(osm_id))
    if found is None:
        return None
    return (found[0], found[1])


def _bearing_apart(one, other):
    gap = abs((one - other) % 360)
    return min(gap, 360 - gap)


def _center(points):
    return points[len(points) // 2]


# Куда идёт дорога, словами. Опубликованные сейчас тайлы имён улиц не содержат
# вовсе — все записи в них длиной три, поле имени появилось позже, — и строка
# «(без имени) · класс 3» ничего не говорит о том, ЧТО перед тобой. Направление
# говорит: по нему дорогу узнают на карте с одного взгляда.
COMPASS = ("с юга на север", "с юго-запада на северо-восток",
           "с запада на восток", "с северо-запада на юго-восток",
           "с севера на юг", "с северо-востока на юго-запад",
           "с востока на запад", "с юго-востока на северо-запад")


def heading_words(points):
    if len(points) < 2:
        return ""
    angle = bearing(points[0], points[-1])
    return COMPASS[int(round(angle / 45.0)) % 8]


def todo(roads, edits, limit=40):
    """Дороги в рамке, о полосах которых никто ничего не сказал.

    Панель обязана говорить, что делать дальше: пустой экран карты — это
    вопрос «а где работать?», на который модератор отвечает своей памятью, а
    она кончается на третьем сеансе.

    Считаем по видимой рамке, а не по городу: очередь в семьдесят тысяч строк
    не помогает, она подавляет. Сколько влезло — столько и работы на сейчас.
    """
    # Через draw_of, а не по geom напрямую. У линии geom — СПИСОК ВЕРШИН, и
    # float(geom[0]) на ней падал: очередь работы отдавала 500, конструктор
    # молча оставался без списка «здесь работать», а в консоли висело
    # «Failed to fetch», по которому причину не найти.
    done = []
    for edit in edits:
        point = (edit.get("draw") or draw_of(edit)).get("point")
        if point:
            done.append((float(point[0]), float(point[1])))
    out = []
    for road in roads:
        if road.get("cls", 99) > TODO_MAX_CLASS:
            continue
        if road.get("flags", 0) & FLAG_LANES_TAGGED:
            continue
        points = road.get("points") or []
        if len(points) < 2:
            continue
        spot = _center(points)
        if any(meters_between(spot, mark) <= DONE_METERS for mark in done):
            continue
        out.append({"what": "lanes", "cls": road["cls"],
                    "name": road.get("name", ""),
                    "heading": heading_words(points),
                    "point": [spot[0], spot[1]],
                    "meters": round(polyline_meters(points))})
    # Длинные дороги первыми: улица в километр важнее проулка в тридцать
    # метров, и разметив её, закрываешь больше карты за то же время.
    # Сортировка ДО обрезки: иначе в очередь попадали первые найденные, а не
    # самые длинные.
    out.sort(key=lambda item: -item["meters"])
    return out[:limit]


def lane_suggestions(roads, edits, limit=200, passes=4):
    """Подсказки полос: кусок улицы без полос получает число полос СОСЕДНИХ
    кусков той же улицы — тех, что примыкают к его концам, — если они
    согласны между собой.

    Не угадывание по ширине: ширина в наших тайлах сама выведена из полос, и
    это был бы круг. И не «как у улицы в среднем»: проспект по длине меняет
    число полос (замер по центру Ташкента: у 180 из 240 неразмеченных кусков
    размеченные куски той же улицы расходятся). Опора — непосредственное
    продолжение: та же улица (имя), то же направление движения, класс не дальше
    одного. Подсказка распространяется по цепочке неразмеченных кусков, но не
    дальше `passes` шагов от размеченного. Модератор принимает пачкой или
    правит по одной.
    """
    done = []
    for edit in edits:
        if edit.get("kind") not in ("lanes", "turn_lanes"):
            continue
        point = (edit.get("draw") or draw_of(edit)).get("point")
        if point:
            done.append((float(point[0]), float(point[1])))

    def end_key(point):
        return (round(point[0], 5), round(point[1], 5))

    def street(road):
        return ((road.get("name") or "").strip(), bool(road.get("flags", 0) & FLAG_ONEWAY))

    known = {}       # индекс дороги → (полос, класс)
    for index, road in enumerate(roads):
        if street(road)[0] and road.get("flags", 0) & FLAG_LANES_TAGGED:
            known[index] = (road_lanes_of(road.get("flags", 0), road["cls"]), road["cls"])
    ends = {}
    for index, road in enumerate(roads):
        points = road.get("points") or []
        if len(points) < 2 or not street(road)[0]:
            continue
        for point in (points[0], points[-1]):
            ends.setdefault((street(road), end_key(point)), []).append(index)

    guessed = {}
    for _step in range(passes):
        fresh = {}
        for index, road in enumerate(roads):
            if index in known or index in guessed or road.get("cls", 99) > TODO_MAX_CLASS:
                continue
            points = road.get("points") or []
            if len(points) < 2 or not street(road)[0]:
                continue
            values = set()
            for point in (points[0], points[-1]):
                for other in ends.get((street(road), end_key(point)), ()):
                    if other == index:
                        continue
                    source = known.get(other) or guessed.get(other)
                    if source and abs(source[1] - road["cls"]) <= 1:
                        values.add(source[0])
            if len(values) == 1:
                fresh[index] = (values.pop(), road["cls"])
        if not fresh:
            break
        guessed.update(fresh)

    out = []
    for index, (lanes, _cls) in guessed.items():
        road = roads[index]
        if road_lanes_of(road.get("flags", 0), road["cls"]) == lanes:
            continue      # по классу и так столько — подсказывать нечего
        points = road["points"]
        spot = middle_of(points)
        if spot is None or any(meters_between(spot, mark) <= DONE_METERS for mark in done):
            continue
        found = snap((spot[0], spot[1]), roads)
        if found.road is None:
            continue
        out.append({"point": list(found.point), "raw": [spot[0], spot[1]], "lanes": lanes,
                    "name": street(road)[0], "cls": road["cls"], "anchor": found.anchor,
                    "fingerprint": fingerprint((spot[0], spot[1]), roads),
                    "meters": round(polyline_meters(points))})
    out.sort(key=lambda item: -item["meters"])
    return out[:limit]


def polyline_meters(points):
    total = 0.0
    for i in range(1, len(points)):
        total += meters_between(points[i - 1], points[i])
    return total


# --------------------------------------------------------------------------
# Дороги для магнита: читаем ОПУБЛИКОВАННЫЕ тайлы
# --------------------------------------------------------------------------

SCALE = 100_000.0


def decode_tile(payload):
    """Разобрать тайл в дороги. Тот же формат, что читает телефон."""
    roads = []
    for entry in payload.get("roads") or []:
        if not (3 <= len(entry) <= 4):
            continue
        cls, flags, flat = entry[0], entry[1], entry[2]
        # ДВА числа — тоже запись: у точечного объекта одна координата.
        #
        # Порог в четыре числа отбрасывал всю обстановку целиком, и заметить
        # это было неоткуда: на боевом лежит формат v1, где точек нет вовсе,
        # поэтому пустой ответ читался как «сервер их ещё не публиковал». На
        # первом же тайле с точками панель осталась без светофоров и переходов.
        if len(flat) < 2 or len(flat) % 2:
            continue
        points, lat, lon = [], 0, 0
        for i in range(0, len(flat), 2):
            if i == 0:
                lat, lon = flat[0], flat[1]
            else:
                lat += flat[i]
                lon += flat[i + 1]
            points.append((lon / SCALE, lat / SCALE))
        roads.append({"cls": cls, "flags": flags, "points": points,
                      "name": entry[3] if len(entry) > 3 else ""})
    return roads


# Шаг сетки тайлов. Формат v1 — один файл на 0.5°, v2 — мелкая сетка по
# наборам. Нужен здесь ровно затем, чтобы по ИМЕНИ файла понять, какой кусок
# земли в нём лежит, и не открывать его, если он не в рамке.
TILE_DEGREES_V1 = 0.5
TILE_DEGREES_V2 = 0.05

# Разобранные тайлы: путь → (mtime, дороги).
#
# Тайл Ташкента — 2.7 МБ и 71 595 дорог; разобранный он занимает десятки
# мегабайт. Кэш ОБЯЗАН быть ограничен: панель живёт под MemoryMax=256M, и
# бесконечный кэш выбирал его за десяток движений карты — сервис упирался в
# потолок и переставал отвечать вовсе. Так и случилось на боевом.
#
# Мера — не число файлов, а оценка памяти: тайл Ташкента съедает как десяток
# мелких. Разобранный тайл в ~12 раз больше файла (замер), поэтому в кэше
# держится столько, сколько влезает в бюджет, но не больше TILE_CACHE_SIZE.
# Так модератор на границе двух кварталов или при проходе по улице не
# перечитывает тайлы на каждый шаг карты, а память не выходит за бюджет.
_TILE_CACHE = {}
_TILE_ORDER = []
TILE_CACHE_SIZE = 12
TILE_DECODE_FACTOR = 12
TILE_CACHE_BYTES = int(float(os.environ.get("RADARMAP_TILE_CACHE_MB", "96")) * 1024 * 1024)
_TILE_COST = {}

# Сколько тайлов вообще можно прочитать за один запрос.
#
# Не «сколько влезет», а именно потолок: запрос с рамкой во всю страну
# («сверь все правки») читал бы все 210 файлов и убивал панель. Рамка шире
# этого — ошибка вызова, а не повод грузить землю целиком.
MAX_TILES_PER_CALL = 6


# Список файлов каталога: считается один раз на публикацию.
#
# Каждый запрос делал sorted(os.listdir()) по каталогу тайлов, а там 82 496
# файлов. Замерено на боевом: 230 мс на КАЖДЫЙ /api/roads и /api/areas ещё до
# того, как открыт хоть один тайл — набор воды из тысячи объектов «стоил»
# столько же, сколько набор кварталов из пятнадцати тысяч. Это была не
# отрисовка и не разбор, это перечисление имён.
#
# Ключ — время правки каталога: публикация подменяет его целиком, и метка
# меняется вместе с содержимым.
_NAMES_CACHE = {}


def _tile_names(tiles_dir):
    """Имена файлов каталога, отсортированные. Кэш живёт до публикации."""
    try:
        stamp = os.stat(tiles_dir).st_mtime_ns
    except OSError:
        return []
    known = _NAMES_CACHE.get(tiles_dir)
    if known and known[0] == stamp:
        return known[1]
    names = sorted(os.listdir(tiles_dir))
    _NAMES_CACHE[tiles_dir] = (stamp, names)
    return names


def touches_box(points, south, west, north, east):
    """Задевает ли ломаная рамку. Не «есть ли вершина внутри».

    Проверка по вершинам теряет то, что кадр ПЕРЕСЕКАЕТ: у куска дороги
    вершины стоят через десятки метров, и на ближнем плане проспект,
    проходящий через весь экран, не имеет внутри кадра ни одной.

    Замерено на боевых тайлах: 121 кадр вида вблизи (55 метров) по центру
    Ташкента. По вершине находилось 174 дороги, ещё 71 терялась — 28 %
    содержимого кадра. Это ровно тот масштаб, на котором работает вид за
    рулём.
    """
    if not points:
        return False
    lons = [point[0] for point in points]
    lats = [point[1] for point in points]
    # Быстрый отбой: рамки не пересекаются вовсе.
    if (min(lats) > north or max(lats) < south
            or min(lons) > east or max(lons) < west):
        return False
    for lon, lat in points:
        if south <= lat <= north and west <= lon <= east:
            return True
    if len(points) < 2:
        return False
    for i in range(1, len(points)):
        if _segment_hits(points[i - 1], points[i], south, west, north, east):
            return True
    return False


def _segment_hits(one, two, south, west, north, east):
    """Пересекает ли отрезок прямоугольник. Отсечение Лианга — Барски."""
    dx = two[0] - one[0]
    dy = two[1] - one[1]
    low, high = 0.0, 1.0
    for edge, delta in ((west - one[0], dx), (one[0] - east, -dx),
                        (south - one[1], dy), (one[1] - north, -dy)):
        if delta == 0:
            if edge > 0:
                return False
            continue
        step = edge / delta
        if delta > 0:
            if step > high:
                return False
            low = max(low, step)
        else:
            if step < low:
                return False
            high = min(high, step)
    return low <= high


def _tile_gap(name, middle):
    """Насколько тайл далёк от середины кадра. Порядок обхода, а не расстояние."""
    box = _tile_box(name)
    if box is None:
        return float("inf")
    lat = (box[0] + box[2]) / 2 - middle[0]
    lon = (box[1] + box[3]) / 2 - middle[1]
    return lat * lat + lon * lon


def _tile_size(path):
    """Вес файла в байтах. Ноль — файла нет: пусть его откроют и промолчат."""
    try:
        return os.path.getsize(path)
    except OSError:
        return 0


def _tile_box(name):
    """Кусок земли, лежащий в файле, по его ИМЕНИ → (юг, запад, север, восток).

    None — имя не наше. Читать файл, чтобы узнать, нужен ли он, значит читать
    все файлы: ровно эта ошибка и положила панель.
    """
    if name.endswith(".json") and name.startswith("tile_"):
        parts, step = name[len("tile_"):-len(".json")].split("_"), TILE_DEGREES_V1
    elif name.endswith(".json") and name.startswith("road2_"):
        body = name[len("road2_"):-len(".json")].rsplit("_", 1)
        if len(body) != 2:
            return None
        parts, step = body[0].split("_"), TILE_DEGREES_V2
    else:
        return None
    if len(parts) != 2:
        return None
    try:
        row, column = int(parts[0]), int(parts[1])
    except ValueError:
        return None
    south = row * step - 90
    west = column * step - 180
    return (south, west, south + step, west + step)


def _tile_roads(path):
    try:
        mtime = os.path.getmtime(path)
    except OSError:
        return []
    cached = _TILE_CACHE.get(path)
    if cached and cached[0] == mtime:
        return cached[1]
    try:
        with open(path, encoding="utf-8") as handle:
            payload = json.load(handle)
    except (OSError, ValueError):
        return []
    roads = decode_tile(payload)
    _TILE_CACHE[path] = (mtime, roads)
    _TILE_COST[path] = _tile_size(path) * TILE_DECODE_FACTOR
    if path in _TILE_ORDER:
        _TILE_ORDER.remove(path)
    _TILE_ORDER.append(path)
    # Самый давний уходит первым; только что разобранный остаётся всегда,
    # даже если один он больше бюджета.
    while len(_TILE_ORDER) > 1 and (
            len(_TILE_ORDER) > TILE_CACHE_SIZE
            or sum(_TILE_COST.get(name, 0) for name in _TILE_ORDER) > TILE_CACHE_BYTES):
        old = _TILE_ORDER.pop(0)
        _TILE_CACHE.pop(old, None)
        _TILE_COST.pop(old, None)
    return roads


# Потолок ПО ОХВАТУ, а не один на все случаи.
#
# Шесть файлов на набор — это цифра ближнего плана, и там она верна: в рамку
# квартала больше и не попадает. На охвате города она означала «покажи шестую
# часть города и молчи»: на схеме оставался лоскут посреди чёрного экрана, и
# понять, что это потолок, а не отсутствие данных, было неоткуда.
#
# Ручек нужно две, и они про разное. Первая — сколько ФАЙЛОВ открыть: она про
# работу сервера. Вторая — какие дороги на этом охвате вообще нужны: на городе
# дворовые проезды и служебные съезды не читаются, их там нет и у чужих карт.
# Одной первой мало: сняв её, мы получили бы миллион объектов в браузере.
FRAME_LIMITS = (
    # (охват в градусах, файлов, класс не хуже, объектов)
    (0.02, 6, 7, 12_000),     # квартал и улица: всё, как есть
    (0.08, 24, 6, 20_000),    # район: без служебных проездов
    (0.50, 96, 4, 20_000),    # город целиком: костяк и главные улицы
    (float("inf"), 96, 3, 20_000),   # область: только магистрали
)


# То же самое, но по МЕТРАМ НА ПИКСЕЛЬ: подробность решает масштаб, а не то,
# сколько земли влезло в окно. На большом мониторе тот же зум даёт вдвое
# больший охват, и панель прятала дворовые проезды на семнадцатом зуме — там,
# где по ним и работают.
# Полосы подробности по МЕТРАМ НА ПИКСЕЛЬ, замеренные на боевых тайлах.
#
# Потолок по числу файлов отсюда убран, и это не послабление, а исправление
# вранья. Файл — плохая мера работы: кадр города это 134 файла набора «s» и
# 3,7 МБ, а тот же кадр костяком — 130 файлов и 0,6 МБ. Потолок в 96 файлов
# резал кадр ГЕОГРАФИЧЕСКИ: файлы отбирались по имени, то есть с юга на
# север, и северная половина города просто не приезжала. Модератор видел
# лоскут посреди черноты и ровным горизонтальным срезом сверху.
#
# Мерим тем, что стоит денег: БАЙТАМИ на разбор. И набор выбираем по
# масштабу, потому что костяк для дальнего плана и посчитан.
#
# Замерено на боевом сервере, окно 3000 пикселей:
#
#   кадр   м/пкс   набор s              набор f (костяк)
#    6 км    2,0    6 ф / 0,7 МБ / 30 мс   6 ф / 0,1 МБ /  4 мс
#   18 км    6,0   15 ф / 1,5 МБ / 59 мс  15 ф / 0,3 МБ /  9 мс
#   33 км   11,0   36 ф / 2,3 МБ / 80 мс  36 ф / 0,4 МБ / 13 мс
#   58 км   19,5  134 ф / 3,7 МБ / 249 мс 130 ф / 0,6 МБ / 51 мс
#
# Дальний план на костяке дешевле улиц в пять раз — и при этом ПОЛНЫЙ.
SCALE_PLAN = (
    # м/пиксель, наборы, класс не хуже, объектов, байт на разбор
    (1.2, ("s", "y"), 7, 12_000, 8 << 20),   # дом и подъезд: всё, как есть
    (4.0, ("s", "y"), 6, 20_000, 8 << 20),   # квартал: без служебных проездов
    (8.0, ("s",), 5, 20_000, 8 << 20),       # район: улицы без дворов
    (float("inf"), ("f",), 4, 40_000, 16 << 20),   # город и область: костяк
)


def frame_limits(south, west, north, east, span=None, mpp=None):
    """Сколько читать и что показывать на этом охвате.

    `span` — охват ЭКРАНА, если он известен; рамка запроса шире экрана на
    запас, и считать по ней значит перебрасывать вид в более грубую полосу.
    Замечено на себе: на зуме 17 запас в шестьдесят процентов делал охват
    «районным», и дворовые проезды пропадали ровно там, где по ним и работают.
    """
    if mpp is not None and mpp > 0:
        for edge, sets, worst_class, objects, budget in SCALE_PLAN:
            if mpp <= edge:
                return {"class": worst_class, "objects": objects,
                        "sets": sets, "bytes": budget,
                        "skeleton": sets == ("f",)}
    if span is None:
        span = max(north - south, east - west)
    for edge, files, worst_class, objects in FRAME_LIMITS:
        if span <= edge:
            return {"class": worst_class, "objects": objects,
                    "sets": ("s", "y"), "bytes": files * (1 << 20),
                    "skeleton": False}
    return {"class": 3, "objects": 20_000, "sets": ("f",),
            "bytes": 16 << 20, "skeleton": True}


def load_roads(tiles_dir, south, west, north, east, sets=("s", "y"),
               limits=None, report=None):
    """Дороги из опубликованных тайлов, попадающие в рамку.

    Читаем ТО ЖЕ, что уедет на телефон: магнит обязан липнуть к нарисованной
    геометрии, а не к сырому OSM. Наборы по умолчанию — улицы и дворы: костяк
    (`f`) для посадки не годится, там раздельные проезжие сведены в одну ось, и
    объект сел бы между ними.

    Открываем только те файлы, чей кусок земли ПЕРЕСЕКАЕТ рамку, и не больше
    MAX_TILES_PER_CALL. Прежняя версия читала весь каталог и разбирала каждый
    файл, чтобы понять, нужен ли он: на боевом это 210 файлов и десятки
    миллионов объектов — панель упиралась в MemoryMax и переставала отвечать.
    """
    if not tiles_dir or not os.path.isdir(tiles_dir):
        return []
    names = _tile_names(tiles_dir)
    has_v2 = any(name.startswith("road2_") for name in names)

    wanted = []
    for name in names:
        if name.startswith("road2_"):
            body = name[len("road2_"):-len(".json")].rsplit("_", 1)
            if len(body) != 2 or body[1] not in sets:
                continue
        elif name.startswith("tile_"):
            # Запасной путь: СТАРЫЙ формат, один файл на всё.
            #
            # Он не наследие ради наследия. Формат v2 собирается параллельно с
            # v1 и уберётся, только когда в проде не останется старых сборок, —
            # а до тех пор на сервере может лежать один v1, и именно так там
            # сейчас и есть. Панель, умеющая липнуть только к v2, на таком
            # сервере просто не магнитила бы, и понять почему было бы неоткуда.
            if has_v2:
                continue
        else:
            continue
        box = _tile_box(name)
        if box is None:
            continue
        if box[0] > north or box[2] < south or box[1] > east or box[3] < west:
            continue
        wanted.append(name)

    limits = limits or {"class": 7, "objects": None,
                        "bytes": MAX_TILES_PER_CALL << 20}
    # Отбираем по БАЙТАМ и от центра кадра наружу.
    #
    # Прежний потолок брал первые N имён, а имена идут с юга на север: кадр
    # резался географически, и северная половина города просто не приезжала —
    # ровным горизонтальным срезом. Если урезать всё же придётся, терять надо
    # ОКРАИНЫ кадра, а не его половину.
    opened, taken = [], 0
    budget = limits.get("bytes") or (MAX_TILES_PER_CALL << 20)
    middle = ((south + north) / 2, (west + east) / 2)
    for name in sorted(wanted, key=lambda name: _tile_gap(name, middle)):
        size = _tile_size(os.path.join(tiles_dir, name))
        if opened and taken + size > budget:
            continue
        opened.append(name)
        taken += size
    roads = []
    thinned = 0
    for name in opened:
        for road in _tile_roads(os.path.join(tiles_dir, name)):
            # Сначала РАМКА, потом класс.
            #
            # В обратном порядке счётчик скрытого считал и дороги за пределами
            # кадра: файл покрывает шесть километров, а в рамке квартал. На
            # окраине это давало «скрыто 876» там, где в кадре не было ни
            # одной дороги вовсе, и я полдня искал беду по этой цифре.
            if not touches_box(road["points"], south, west, north, east):
                continue
            if road.get("cls", 7) > limits["class"]:
                thinned += 1
                continue
            roads.append(road)
    # Прореживание не имеет права оставить ПУСТОЙ экран.
    #
    # Замерено на живом кадре окраины: 876 дорог в тайлах, все класса 7, и
    # потолок охвата скрыл их целиком. На экране чернота и совет
    # «приблизьтесь» — то есть мы знали, что показать, и не показали.
    #
    # Правило простое: мелкие дороги лучше пустоты. Если после прореживания не
    # осталось ничего, показываем что есть — потолок по числу объектов при
    # этом остаётся, он и защищает браузер.
    if not roads and thinned:
        for name in opened:
            for road in _tile_roads(os.path.join(tiles_dir, name)):
                if any(south <= lat <= north and west <= lon <= east
                       for lon, lat in road["points"]):
                    roads.append(road)
        thinned = 0

    cut = False
    if limits["objects"] and len(roads) > limits["objects"]:
        # Режем ХУДШИЕ по классу, а не первые попавшиеся: обрезать список с
        # конца значило бы выкинуть половину города целиком, а так исчезают
        # самые мелкие проезды и рисунок города остаётся.
        roads.sort(key=lambda road: road.get("cls", 7))
        roads = roads[:limits["objects"]]
        cut = True
    if report is not None:
        # Потолок обязан о себе сообщать. Молчащий потолок читается как «здесь
        # нет дорог», и это худшая из возможных подписей под пустым экраном.
        report.update({"files": len(opened), "skipped": len(wanted) - len(opened),
                       "thinned": thinned, "cut": cut,
                       "worstClass": limits["class"],
                       "bytes": taken,
                       "skeleton": bool(limits.get("skeleton"))})
    return roads


# Наборы местности: вода, зелень, рельсы, кварталы, тротуары, дома.
# Биты точечной записи: азимут шагом 3° и ширина проезжей части в метрах.
# Те же числа, что в build_roads.py — контракт формата.
PFLAG_AZIMUTH_STEP = 3
PFLAG_AZIMUTH_MASK = 0x7F
PFLAG_WIDTH_SHIFT = 7
PFLAG_WIDTH_MASK = 0x3F

# Населённые пункты: город, посёлок, кишлак, район города. Ранг — в коде
# записи, как класс у дороги; по нему решается, с какого масштаба подписывать.
PLACE_SET = "n"
PLACE_NAMES = {1: "город", 2: "посёлок", 3: "кишлак", 4: "хутор",
               5: "район", 6: "квартал"}
# С какого масштаба виден какой ранг. Замер простой: подпись должна отвечать
# на вопрос «где я», когда дорог уже не разобрать. Показать все ранги сразу
# значит закрыть карту словами.
PLACE_SCALE = ((80.0, 1), (30.0, 2), (12.0, 3), (6.0, 4), (3.0, 6))


def place_rank(mpp=None):
    """Какие ранги мест имеет смысл показывать на этом масштабе."""
    if mpp is None or mpp <= 0:
        return 6
    for edge, rank in PLACE_SCALE:
        if mpp >= edge:
            return rank
    return 6


def load_places(tiles_dir, south, west, north, east, mpp=None, limit=400):
    """Места из тайлов набора «n» → [{ранг, имя, точка}].

    Отдельным набором и отдельным чтением: мест мало (по стране это тысячи), а
    нужны они ровно там, где всё остальное уже не читается.
    """
    if not tiles_dir or not os.path.isdir(tiles_dir):
        return []
    worst = place_rank(mpp)
    out = []
    for name in _tile_names(tiles_dir):
        if not name.startswith("road2_") or not name.endswith(".json"):
            continue
        body = name[len("road2_"):-len(".json")].rsplit("_", 1)
        if len(body) != 2 or body[1] != PLACE_SET:
            continue
        box = _tile_box(name)
        if box is None:
            continue
        if box[0] > north or box[2] < south or box[1] > east or box[3] < west:
            continue
        for place in _tile_roads(os.path.join(tiles_dir, name)):
            points = place["points"]
            if not points:
                continue
            lon, lat = points[0]
            if not (south <= lat <= north and west <= lon <= east):
                continue
            rank = place.get("cls", 6)
            if rank > worst:
                continue
            out.append({"rank": rank, "name": place.get("name", ""),
                        "point": [lon, lat],
                        "kind": PLACE_NAMES.get(rank, "место")})
    # Крупные вперёд: если упрёмся в потолок, потеряем кварталы, а не города.
    out.sort(key=lambda place: place["rank"])
    return out[:limit]


AREA_SETS = ("w", "g", "r", "b", "t", "h", "d")
AREA_KINDS = {"w": 1, "g": 2, "r": 3, "b": 4, "t": 5, "h": 6}
AREA_CLOSED = 1
# Поверхность дорог: полотно, перекрёстки и фаски, посчитанные СБОРКОЙ. В
# наборе «d» лежат два вида сразу, поэтому здесь — единственное место, где вид
# берётся из самой записи, а не из имени файла.
AREA_ROAD, AREA_JUNCTION, AREA_MEDIAN = 7, 8, 9
SURFACE_SET = "d"
SURFACE_CLASS_SHIFT = 1
SURFACE_CLASS_MASK = 0b1111


# Какая местность имеет смысл на этом масштабе — и сколько она весит.
#
# Замерено на боевом, окно 3000 пикселей. Тяжелее всего полотно дорог: кадр
# города это 4,8 МБ набора «d» — ради ленты шириной в полтора пикселя, поверх
# которой и так рисуется сама дорога. Тротуар шириной два метра на шести
# метрах в пикселе — это треть пикселя.
#
#   кадр   м/пкс   b      d      g     r    t     w
#    6 км    2,0   356 КБ 919 КБ  80    20  212    12
#   18 км    6,0   824 КБ 2,0 МБ 121    36  295    28
#   58 км   19,3   1,4 МБ 4,8 МБ 192    71  345   202
# Потолок у местности СВОЙ, а не общий с дорогами.
#
# Замерено на боевых тайлах: дорога в ответе весит около 190 байт, площадной
# объект — около 320. Общий потолок в 40 000 давал 12,5 МБ местности на кадр
# страны, и это при том, что дорог там на два мегабайта.
AREA_PLAN = (
    # м/пиксель, наборы, объектов
    (1.2, ("w", "g", "r", "b", "t", "h", "d"), 20_000),   # всё, как есть
    (4.0, ("w", "g", "r", "b", "h", "d"), 20_000),        # без тротуаров
    (8.0, ("w", "g", "r", "b", "h"), 16_000),   # без полотна: оно уже линия
    (float("inf"), ("w", "g", "r", "b"), 12_000),   # вода, зелень, кварталы
)


def area_sets(mpp=None):
    """Наборы местности для этого масштаба."""
    if mpp is None or mpp <= 0:
        return AREA_SETS
    for edge, sets, _ in AREA_PLAN:
        if mpp <= edge:
            return sets
    return AREA_PLAN[-1][1]


def area_objects(mpp=None):
    """Сколько площадных объектов имеет смысл слать на этом масштабе."""
    if mpp is None or mpp <= 0:
        return AREA_PLAN[0][2]
    for edge, _, objects in AREA_PLAN:
        if mpp <= edge:
            return objects
    return AREA_PLAN[-1][2]


def load_areas(tiles_dir, south, west, north, east, sets=AREA_SETS,
               budget=None, objects=None, keep=0):
    """Местность из тайлов: вода, зелень, рельсы, кварталы, тротуары, дома.

    Без неё панель показывает не схему, а чертёж: серые линии на чёрном. На
    боевом сейчас лежит формат v1, где этих наборов нет вовсе, и панель
    выглядит пустой — но пусто здесь означает «сервер ещё не публиковал
    местность», а не «местности нет».

    Вид берётся ИЗ ИМЕНИ НАБОРА, а не из записи: у площадных объектов первый
    элемент — код слоя, и он совпадает с набором, но именно имя файла отвечает
    на вопрос «что это», когда запись пришла из будущей сборки.
    """
    if not tiles_dir or not os.path.isdir(tiles_dir):
        return []
    out = []
    # Бюджет — НА КАЖДЫЙ НАБОР, а не на все вместе: общий означал бы, что дома
    # съедают его целиком и на воду с зеленью не остаётся ничего.
    #
    # Считаем в байтах, а не в файлах. Потолок в шесть файлов на набор резал
    # кадр географически — и ровно так же, как у дорог: имена идут с юга на
    # север, и северная часть местности не приезжала вовсе.
    budget = budget or (MAX_TILES_PER_CALL << 20)
    middle = ((south + north) / 2, (west + east) / 2)
    wanted = []
    for name in _tile_names(tiles_dir):
        if not name.startswith("road2_") or not name.endswith(".json"):
            continue
        body = name[len("road2_"):-len(".json")].rsplit("_", 1)
        if len(body) != 2 or body[1] not in sets:
            continue
        box = _tile_box(name)
        if box is None:
            continue
        if box[0] > north or box[2] < south or box[1] > east or box[3] < west:
            continue
        wanted.append((name, body[1]))
    taken = {}
    opened = []
    for name, kind_set in sorted(wanted, key=lambda pair: _tile_gap(pair[0], middle)):
        size = _tile_size(os.path.join(tiles_dir, name))
        if taken.get(kind_set) and taken[kind_set] + size > budget:
            continue
        taken[kind_set] = taken.get(kind_set, 0) + size
        opened.append((name, kind_set))
    for name, set_name in opened:
        body = [None, set_name]
        kind = AREA_KINDS.get(body[1], 0)
        for area in _tile_roads(os.path.join(tiles_dir, name)):
            points = area["points"]
            if not touches_box(points, south, west, north, east):
                continue
            flags = area.get("flags", 0)
            item = {"kind": kind,
                    "closed": bool(flags & AREA_CLOSED),
                    "points": points}
            if body[1] == SURFACE_SET:
                item["kind"] = area.get("cls", AREA_ROAD)
                if item["kind"] == AREA_ROAD:
                    item["road"] = (flags >> SURFACE_CLASS_SHIFT) & SURFACE_CLASS_MASK
            out.append(item)
    # Потолок по числу объектов — по РАЗМЕРУ, самые крупные вперёд.
    #
    # У дорог эту роль играет класс: проспект переживает прореживание, двор —
    # нет. У местности класса нет, и её мера — размах на местности: на охвате
    # страны водохранилище обязано остаться, а двор в тридцать метров всё
    # равно занял бы полпикселя.
    #
    # Замерено: кадр страны это 13 МБ местности и 17 415 объектов. Резать с
    # конца списка значило бы стереть целые области — файлы идут по порядку
    # имён, то есть по земле.
    if objects and len(out) > objects:
        out.sort(key=_area_extent, reverse=True)
        del out[objects:]
    if keep:
        for item in out:
            item["points"] = thin_points(item["points"], keep)
    return out


def thin_points(points, step):
    """Выкинуть вершины ближе `step` метров друг к другу.

    На дальнем плане две соседние вершины ложатся в один пиксель, и разница
    между ними — это байты, которых не видно. Порог держим в ОДИН пиксель:
    больше — уже видно, как скругляются углы кварталов.

    Замерено на кадре страны: 318 тысяч точек и 7,2 МБ превращаются в 235
    тысяч и 5,5 МБ. Три вершины остаются всегда — иначе кольцо перестанет быть
    кольцом и заливка исчезнет.
    """
    if step <= 0 or len(points) <= 3:
        return points
    out = [points[0]]
    for point in points[1:-1]:
        gap_x = (point[0] - out[-1][0]) * 111320 * 0.75
        gap_y = (point[1] - out[-1][1]) * 111320
        if gap_x * gap_x + gap_y * gap_y >= step * step:
            out.append(point)
    out.append(points[-1])
    if len(out) < 3:
        # Осталось два конца — добираем середину, а НЕ первые три точки.
        # points[:3] выбрасывал последнюю вершину, то есть замыкание кольца:
        # заливка после такого прореживания разъезжалась. Поймано тестом.
        return [points[0], points[len(points) // 2], points[-1]]
    return out


def _area_extent(area):
    """Наибольшая сторона объекта в градусах. Мера «видно ли его вообще»."""
    points = area["points"]
    if not points:
        return 0.0
    lons = [point[0] for point in points]
    lats = [point[1] for point in points]
    return max(max(lons) - min(lons), max(lats) - min(lats))


def load_candidates(tiles_dir, south, west, north, east, limit=1200):
    """Кандидаты от нейросети: обводки зданий, которых в OSM ещё нет.

    Лежат своими файлами cand_*.json РЯДОМ с тайлами и в подписанный индекс не
    входят — индекс описывает то, что едет на телефоны, а кандидат ещё никто
    не смотрел. Принятый становится обычной правкой и проходит ту же проверку,
    что нарисованное мышью.

    Потолок нужен: в одной клетке центра их больше тысячи, а разбирают их
    поштучно. Показать двадцать тысяч контуров значит не показать ничего.
    """
    if not tiles_dir or not os.path.isdir(tiles_dir):
        return []
    out = []
    for name in _tile_names(tiles_dir):
        if not name.startswith("cand_") or not name.endswith(".json"):
            continue
        parts = name[len("cand_"):-len(".json")].split("_")
        if len(parts) != 2:
            continue
        try:
            row, column = int(parts[0]), int(parts[1])
        except ValueError:
            continue
        step = TILE_DEGREES_V2
        box = (row * step - 90, column * step - 180,
               (row + 1) * step - 90, (column + 1) * step - 180)
        if box[0] > north or box[2] < south or box[1] > east or box[3] < west:
            continue
        try:
            with open(os.path.join(tiles_dir, name), encoding="utf-8") as handle:
                payload = json.load(handle)
        except (OSError, ValueError):
            continue
        for flat in payload.get("houses") or []:
            if len(flat) < 6 or len(flat) % 2:
                continue
            points, lat, lon = [], 0, 0
            for i in range(0, len(flat), 2):
                if i == 0:
                    lat, lon = flat[0], flat[1]
                else:
                    lat += flat[i]
                    lon += flat[i + 1]
                points.append((lon / SCALE, lat / SCALE))
            if not any(south <= p[1] <= north and west <= p[0] <= east
                       for p in points):
                continue
            out.append({"points": points})
            if len(out) >= limit:
                return out
    return out


# --- Поиск по СВОЕМУ адресному индексу -------------------------------------
#
# Геокодер Яндекса требует отдельного ключа и отвечает 403 без него, а на
# странице модератора он и не нужен: адреса уже собраны нами и лежат рядом с
# тайлами. Свой поиск работает всегда — и когда чужой сервис лежит, и когда за
# него не заплачено.

# Сведение двух алфавитов. Замерено: 72 % улиц центра записаны латиницей, 28 %
# кириллицей, и человек ищет как ему привычно. Приведение слабое и намеренно:
# «Мустакиллик», «Mustaqillik» и «Mustakillik» обязаны находиться одинаково.
_FOLD = {
    "а": "a", "б": "b", "в": "v", "г": "g", "д": "d", "е": "e", "ё": "e",
    "ж": "j", "з": "z", "и": "i", "й": "i", "к": "k", "л": "l", "м": "m",
    "н": "n", "о": "a", "п": "p", "р": "r", "с": "s", "т": "t", "у": "u",
    "ф": "f", "х": "h", "ц": "s", "ч": "ch", "ш": "sh", "щ": "sh", "ъ": "",
    "ы": "i", "ь": "", "э": "e", "ю": "yu", "я": "ya",
    "ў": "u", "қ": "k", "ғ": "g", "ҳ": "h",
}


# Апострофы узбекской латиницы. «oʻ» — отдельная буква, по-русски «у»
# («Oʻzbekiston» — «Узбекистан», «Koʻkcha» — «Кукча»); то же правило в
# приложении (AddressBook.fold). Остальные апострофы просто исчезают.
_APOSTROPHES = "'\u2018\u2019\u02bb\u02bc`\u00b4\u02b9"


def fold(text, uzbek_u=True):
    """Слово к сравнимому виду: кириллица → латиница, q→k, x→h, o→a, zh→j.

    uzbek_u=False — «oʻ» как «о» без апострофа: так пишет тот, кто набирает
    латиницей без апострофа («Kokcha»), и так выглядит слово, пока апостроф ещё
    не набран. Название из данных сравнивается в обоих видах (folds)."""
    out = []
    lowered = (text or "").lower()
    for apostrophe in _APOSTROPHES:
        lowered = lowered.replace("o" + apostrophe, "u" if uzbek_u else "o")
    for char in lowered:
        out.append(_FOLD.get(char, char))
    word = "".join(out)
    for was, now in (("zh", "j"), ("kh", "h"), ("ts", "s"), ("yo", "e"),
                     ("q", "k"), ("x", "h"), ("w", "v"), ("o", "a"),
                     ("y", "i")) + tuple((a, "") for a in _APOSTROPHES):
        word = word.replace(was, now)
    return "".join(ch for ch in word if ch.isalnum())


def folds(text):
    """Оба вида названия: с «oʻ» как «у» и как «о» (см. fold)."""
    return {fold(text), fold(text, uzbek_u=False)}


ADDRESS_DEGREES = 0.5


def search_addresses(tiles_dir, text, near=None, limit=8):
    """Найти адрес в своих файлах. near — (lat, lon), чтобы ближнее было выше.

    «Навои» есть не в одном городе, и модератор ищет ту улицу, над которой
    сейчас сидит: рамка карты решает порядок, а не отсекает результат.
    """
    wanted = fold(text)
    if not wanted or not tiles_dir or not os.path.isdir(tiles_dir):
        return []
    number = ""
    parts = (text or "").split()
    if len(parts) > 1 and any(ch.isdigit() for ch in parts[-1]):
        number = parts[-1].strip().lower()
        wanted = fold(" ".join(parts[:-1]))
    found = []
    for name in _tile_names(tiles_dir):
        if not name.startswith("road2_") or not name.endswith("_a.json"):
            continue
        try:
            with open(os.path.join(tiles_dir, name), encoding="utf-8") as handle:
                payload = json.load(handle)
        except (OSError, ValueError):
            continue
        for street in payload.get("streets") or []:
            if not any(wanted in variant for variant in folds(street.get("n", ""))):
                continue
            numbers = street.get("h") or []
            flat = street.get("p") or []
            lat = lon = 0
            for index, house in enumerate(numbers):
                at = index * 2
                if at + 1 >= len(flat):
                    break
                if index == 0:
                    lat, lon = flat[0], flat[1]
                else:
                    lat += flat[at]
                    lon += flat[at + 1]
                if number and str(house).lower() != number:
                    continue
                found.append({"street": street.get("n", ""), "house": house,
                              "lat": lat / SCALE, "lon": lon / SCALE})
                if not number and len(found) > limit * 40:
                    break
    if near:
        found.sort(key=lambda item: (item["lat"] - near[0]) ** 2
                   + (item["lon"] - near[1]) ** 2)
    # Один адрес приходит ДВАЖДЫ: в OSM он висит и точкой, и на контуре дома.
    # В списке из восьми строк два одинаковых «Шахрисабз, 5» — это две строки,
    # потраченные впустую.
    out, seen = [], set()
    for item in found:
        # Ключ — только улица и номер, без координат.
        #
        # Один адрес приходит и точкой, и контуром дома, а в плотной
        # застройке под одним номером бывает несколько строений. В списке из
        # восьми строк три «Мустакиллик, 10» — это три строки впустую.
        # Список отсортирован по близости, поэтому остаётся ближайший.
        mark = (item["street"], str(item["house"]).lower())
        if mark in seen:
            continue
        seen.add(mark)
        out.append(item)
        if len(out) >= limit:
            break
    return out


# Ближе этого два конца — один узел. Тот же шаг, что у координат в тайле.
PIECE_EPSILON = 1.5e-5


def _same_spot(one, other):
    return (abs(one[0] - other[0]) < PIECE_EPSILON
            and abs(one[1] - other[1]) < PIECE_EPSILON)


def street_pieces(roads, seed, limit=60):
    """Все куски ОДНОЙ улицы, начиная с выбранного.

    Полосы задаются на кусок, а улица приезжает кусками: сборка режет дороги
    по перекрёсткам, чтобы получился граф. Разметить проспект поштучно —
    пятнадцать правок вместо одной. Замерено на центре Ташкента: сто самых
    длинных улиц это 808 правок поштучно и 100 целиком.

    Правило то же, что у склейки в сборке, и не случайно: совпало имя — мало,
    «Мустакиллик» есть в каждом районе, поэтому конец одного куска обязан
    совпадать с началом другого.
    """
    name = (seed.get("name") or "").strip()
    if not name:
        return [seed]
    kin = [road for road in roads
           if (road.get("name") or "").strip() == name
           and road.get("cls") == seed.get("cls")
           and len(road.get("points") or ()) >= 2]
    found = [seed]
    taken = {id(seed)}
    growing = True
    while growing and len(found) < limit:
        growing = False
        for road in kin:
            # Потолок проверяем ЗДЕСЬ, а не только снаружи: один проход по
            # соседям добавляет сразу всех, и внешняя проверка узнаёт об этом
            # уже после. Улица длиной в тридцать кусков проходила потолок в
            # пять целиком.
            if len(found) >= limit:
                break
            if id(road) in taken:
                continue
            for mine in found:
                ends = (mine["points"][0], mine["points"][-1])
                theirs = (road["points"][0], road["points"][-1])
                if any(_same_spot(a, b) for a in ends for b in theirs):
                    found.append(road)
                    taken.add(id(road))
                    growing = True
                    break
    return found


def middle_of(points):
    """Точка посередине ломаной ПО ДЛИНЕ, а не по числу вершин.

    У куска из двух точек «средняя вершина» — это его конец, а концы общие у
    соседей: правка села бы на перекрёсток вместо дороги.
    """
    if not points:
        return None
    total = sum(meters_between(points[i - 1], points[i])
                for i in range(1, len(points)))
    if total <= 0:
        return list(points[0])
    walked = 0.0
    for index in range(1, len(points)):
        before, after = points[index - 1], points[index]
        piece = meters_between(before, after)
        if walked + piece >= total / 2:
            share = (total / 2 - walked) / piece if piece else 0
            return [before[0] + (after[0] - before[0]) * share,
                    before[1] + (after[1] - before[1]) * share]
        walked += piece
    return list(points[-1])


def load_points(tiles_dir, south, west, north, east):
    """Точечные объекты из тайлов: светофоры, переходы, стоп-линии, стрелки.

    Панель обязана показывать ТО ЖЕ, что увидит водитель, а без обстановки
    схема — половина картинки: дорога есть, а перекрёсток на ней ничем не
    отличается от прямого участка.

    Читаем набор `p` — ближний, посаженный на детальную геометрию. Дальний
    (`q`) пересчитан по костяку района и в панели, где всегда крупный масштаб,
    смысла не имеет.

    В опубликованном сейчас формате v1 точек нет вовсе: набор появился только в
    v2. Пусто — не ошибка, а «сервер ещё не публиковал точки»; своя обстановка
    из правок панели показывается независимо от этого.
    """
    if not tiles_dir or not os.path.isdir(tiles_dir):
        return []
    out = []
    for name in _tile_names(tiles_dir):
        if not name.startswith("road2_") or not name.endswith(".json"):
            continue
        body = name[len("road2_"):-len(".json")].rsplit("_", 1)
        if len(body) != 2 or body[1] != "p":
            continue
        box = _tile_box(name)
        if box is None or box[0] > north or box[2] < south \
                or box[1] > east or box[3] < west:
            continue
        for road in _tile_roads(os.path.join(tiles_dir, name)):
            spot = (road.get("points") or [None])[0]
            if spot is None:
                continue
            lon, lat = spot
            if south <= lat <= north and west <= lon <= east:
                flags = road["flags"]
                # Азимут и ширина проезжей части лежат в битах записи с самой
                # первой сборки точек. Без них зебра — кружок «здесь переход»;
                # с ними её можно нарисовать ровно поперёк дороги и ровно во
                # всю её ширину, то есть так, как она лежит на асфальте.
                out.append({"kind": road["cls"], "flags": flags,
                            "azimuth": (flags & PFLAG_AZIMUTH_MASK)
                                       * PFLAG_AZIMUTH_STEP,
                            "width": (flags >> PFLAG_WIDTH_SHIFT)
                                     & PFLAG_WIDTH_MASK,
                            "point": [lon, lat]})
    return out


def roads_near(tiles_dir, point, meters=200.0):
    """Дороги вокруг точки. Рамка считается от радиуса, а не берётся от мира.

    Нужна там, где раньше просили «все дороги»: сверка правок, отпечаток
    окрестности. Правка держится за МЕСТО, и всё, что дальше двухсот метров,
    к ней отношения не имеет — а стоит его чтение всей памяти панели.
    """
    lon, lat = float(point[0]), float(point[1])
    d_lat = meters / LAT_METERS
    d_lon = d_lat / max(0.2, math.cos(math.radians(lat)))
    return load_roads(tiles_dir, lat - d_lat, lon - d_lon, lat + d_lat, lon + d_lon)


# ---------------------------------------------------------------------------
# Участки работы (этап 1 плана 14.12)
# ---------------------------------------------------------------------------
#
# Участок — кусок улицы между перекрёстками с магистралями, то есть то, что
# модератор называет «этот квартал проспекта». Сборка режет дороги на кусочки
# по каждому узлу, и проверять поштучно значит тратить силы на сорок метров
# асфальта; цельная улица в пять километров — наоборот, слишком крупно, чтобы
# сказать «проверил».
#
# Граница участка — узел, где к улице подходит магистраль (класс не хуже
# SEGMENT_MAIN_CLASS) под другим именем, а также каждый третий по отпечатку
# перекрёсток с мелкой улицей: без второго правила безымянная длинная улица
# становилась одним участком в километры. Отпечаток считается от координаты
# узла и потому не зависит от того, какой кусок карты сейчас в кадре.

SEGMENT_MAX_CLASS = 6
SEGMENT_MAIN_CLASS = 4
SEGMENT_CUT_EVERY = 3
SEGMENT_TAKE_SECONDS = 24 * 3600

SEG_NEW, SEG_TAKEN, SEG_DONE, SEG_CHANGED = "new", "taken", "done", "changed"
SEG_NAMES = {SEG_NEW: "не смотрели", SEG_TAKEN: "в работе", SEG_DONE: "проверен",
             SEG_CHANGED: "изменился после проверки"}

CHECK_ITEMS = (("lanes", "Полосы"), ("arrows", "Стрелки"), ("bus", "Автобусная полоса"),
               ("signals", "Светофоры и стоп-линии"), ("crossings", "Переходы"),
               ("limit", "Лимит скорости"), ("cameras", "Камеры"))
CHECK_IDS = {item[0] for item in CHECK_ITEMS}
# Дальше этого от линии участка правка или объект «не здесь».
SEGMENT_NEAR_METERS = 25.0
SEGMENT_CAMERA_METERS = 40.0
SEGMENT_HOUSE_METERS = 60.0
# Точки набора «p»: коды те же, что POINT_* в build_roads.py.
POINT_LIGHT, POINT_STOP, POINT_CROSS, POINT_ARROWS = 1, 3, 5, 6


def _node_key(point):
    return (int(round(point[0] * 50000)), int(round(point[1] * 50000)))


def _name_key(name):
    return " ".join((name or "").lower().split())


def _node_cut(node):
    digest = hashlib.sha1(f"{node[0]},{node[1]}".encode()).digest()
    return digest[0] % SEGMENT_CUT_EVERY == 0


def shape_hash(pieces):
    """Отпечаток формы и свойств куска: геометрия до метра, класс, признаки,
    число полос. Меняется — участок «изменился после проверки»."""
    parts = []
    for road in pieces:
        flags = road.get("flags", 0) & (FLAG_ONEWAY | FLAG_BRIDGE | FLAG_TUNNEL
                                        | FLAG_LANES_MASK | FLAG_LANES_TAGGED)
        shape = ";".join(f"{round(x, 5)},{round(y, 5)}" for x, y in road["points"])
        parts.append(f"{road.get('cls')}|{_name_key(road.get('name'))}|{flags}|{shape}")
    parts.sort()
    return hashlib.sha256("\n".join(parts).encode()).hexdigest()[:16]


def build_segments(roads):
    """Дороги кадра → участки. Чистая функция: порядок дорог не влияет."""
    pieces = [r for r in roads
              if r.get("cls", 99) <= SEGMENT_MAX_CLASS and len(r.get("points") or ()) >= 2]
    pieces.sort(key=lambda r: (_node_key(r["points"][0]), _node_key(r["points"][-1]),
                               r.get("cls", 0), len(r["points"])))
    ident = [(r.get("cls"), _name_key(r.get("name"))) for r in pieces]
    at = {}
    for index, road in enumerate(pieces):
        for end in (road["points"][0], road["points"][-1]):
            at.setdefault(_node_key(end), set()).add(index)

    parent = list(range(len(pieces)))

    def find(i):
        while parent[i] != i:
            parent[i] = parent[parent[i]]
            i = parent[i]
        return i

    for node in sorted(at):
        here = sorted(at[node])
        if len(here) < 2:
            continue
        by_ident = {}
        for i in here:
            by_ident.setdefault(ident[i], []).append(i)
        for key, same in by_ident.items():
            if len(same) != 2:
                continue
            others = [i for i in here if ident[i] != key]
            if key[1]:
                if any(pieces[i].get("cls", 99) <= SEGMENT_MAIN_CLASS for i in others):
                    continue
                if others and _node_cut(node):
                    continue
            elif others:
                continue
            a, b = find(same[0]), find(same[1])
            if a != b:
                parent[b] = a

    groups = {}
    for index in range(len(pieces)):
        groups.setdefault(find(index), []).append(index)

    out = []
    seen = {}
    for members in groups.values():
        group = [pieces[i] for i in members]
        degree = {}
        for road in group:
            for end in (road["points"][0], road["points"][-1]):
                node = _node_key(end)
                degree[node] = degree.get(node, 0) + 1
        ends = sorted(node for node, count in degree.items() if count == 1)
        if len(ends) != 2:
            ends = sorted(degree)[:1] + sorted(degree)[-1:]
        coarse = [(round(n[0] / 5.0), round(n[1] / 5.0)) for n in ends]
        name = max((r.get("name") or "" for r in group), key=len)
        cls = min(r.get("cls", 99) for r in group)
        key = hashlib.sha1(f"{_name_key(name)}|{coarse}".encode()).hexdigest()[:14]
        seen[key] = seen.get(key, 0) + 1
        if seen[key] > 1:
            key = f"{key}{seen[key]}"
        lines = [[tuple(p) for p in r["points"]] for r in group]
        length = sum(polyline_meters(line) for line in lines)
        longest = max(lines, key=polyline_meters)
        middle = middle_of(longest)
        xs = [p[0] for line in lines for p in line]
        ys = [p[1] for line in lines for p in line]
        out.append({"key": key, "name": name, "cls": cls, "length": int(round(length)),
                    "lines": lines, "middle": middle, "pieces": group,
                    "box": (min(ys), min(xs), max(ys), max(xs)),
                    "hash": shape_hash(group)})
    out.sort(key=lambda s: (s["cls"], -s["length"], s["key"]))
    return out


def segment_at(segments, point, meters=SEGMENT_NEAR_METERS):
    """Участок, по линии которого щёлкнули. Ближайший в пределах meters."""
    best, best_distance = None, meters
    for segment in segments:
        south, west, north, east = segment["box"]
        pad = meters / LAT_METERS * 1.6
        if not (south - pad <= point[1] <= north + pad and west - pad <= point[0] <= east + pad):
            continue
        for line in segment["lines"]:
            distance = nearest_on(point, line)[2]
            if distance < best_distance:
                best, best_distance = segment, distance
    return best


def _near_any(point, lines, meters):
    for line in lines:
        if nearest_on(point, line)[2] <= meters:
            return True
    return False


def edit_point(edit):
    """Где правка живёт на карте: точка или середина линии."""
    geom = edit.get("geom") or []
    if geom and isinstance(geom[0], (list, tuple)):
        return middle_of([tuple(p) for p in geom])
    if len(geom) == 2:
        return list(geom)
    return None


TURN_CODE_TOKENS = {0: "none", 1: "through", 2: "left", 3: "right", 4: "slight_left",
                    5: "slight_right", 6: "reverse", 7: "through;left", 8: "through;right",
                    9: "left;right", 10: "left;reverse"}
TURN_BUS_CODE = 11
_TURNS_SHIFT, _TURNS_COUNT_SHIFT = 13, 48


def arrow_row(flags):
    """Строка стрелок из флагов точки: [(токен OSM, автобусная?)] слева направо."""
    count = (int(flags) >> _TURNS_COUNT_SHIFT) & 0xF
    row = []
    for index in range(min(count, 8)):
        code = (int(flags) >> (_TURNS_SHIFT + index * 4)) & 0xF
        if code == TURN_BUS_CODE:
            row.append(("", True))
        else:
            row.append((TURN_CODE_TOKENS.get(code, ""), False))
    return row


def arrows_on(points, line, meters=22.0):
    """Что сейчас нарисовано на карте у этого куска: {fwd, bwd}.

    Ряд стрелок лежит у конца подхода, и его азимут — направление движения.
    Относим ряд к «вперёд», если он смотрит так же, как кусок от первой точки
    к последней. Данных нет — пусто, и карточка так и скажет."""
    if len(line) < 2:
        return {"fwd": [], "bwd": []}
    heading = bearing(line[0], line[-1])
    out = {"fwd": [], "bwd": []}
    for item in points:
        if item.get("kind") != POINT_ARROWS:
            continue
        if nearest_on(item["point"], line)[2] > meters:
            continue
        row = arrow_row(item["flags"])
        if not row:
            continue
        side = "fwd" if _bearing_apart(item["azimuth"], heading) <= 90 else "bwd"
        if not out[side]:
            out[side] = [{"turns": t, "bus": bus} for t, bus in row]
    return out


def district_of(point, places):
    """Район и город по ближайшим подписям карты → (район, город)."""
    district, city = "", ""
    best_d, best_c = 7000.0, 25000.0
    for place in places:
        distance = meters_between(point, place["point"])
        rank = place["rank"]
        if rank == 5 and distance < best_d:
            district, best_d = place["name"], distance
        elif rank <= 2 and distance < best_c:
            city, best_c = place["name"], distance
    return district or city, city


def places_around(tiles_dir, point, meters=30000.0):
    d_lat = meters / LAT_METERS
    d_lon = d_lat / max(0.2, math.cos(math.radians(point[1])))
    found = load_places(tiles_dir, point[1] - d_lat, point[0] - d_lon,
                        point[1] + d_lat, point[0] + d_lon, mpp=None, limit=3000)
    return [p for p in found if p["rank"] <= 5]


def segment_checklist(segment, edits, points, cameras, limit_probe, checks, houses=None):
    """Чек-лист участка: что закрыто данными, что — отметкой «здесь нет»."""
    lines = segment["lines"]
    near_edits = []
    for edit in edits:
        if edit.get("status") == WITHDRAWN:
            continue
        spot = edit_point(edit)
        if spot and _near_any(spot, lines, SEGMENT_NEAR_METERS):
            near_edits.append(edit)

    def first(kinds, test=None):
        for edit in near_edits:
            if edit["kind"] in kinds and (test is None or test(edit.get("props") or {})):
                return edit
        return None

    def near_points(kind):
        return [p for p in points if p.get("kind") == kind and _near_any(p["point"], lines, SEGMENT_NEAR_METERS)]

    def laid(side_list, field_test):
        return any(field_test(lane) for lane in (side_list or []) if isinstance(lane, dict))

    arrows = [p for p in near_points(POINT_ARROWS) if (p["flags"] >> _TURNS_COUNT_SHIFT) & 0xF]
    result = {}
    tagged = [r for r in segment["pieces"] if r.get("flags", 0) & FLAG_LANES_TAGGED]
    edit = first({"lanes", "turn_lanes", "lane_layout"})
    if edit:
        result["lanes"] = f"правка #{edit['id']}"
    elif tagged:
        result["lanes"] = "полосы указаны в OSM"
    edit = first({"turn_lanes", "lane_layout"}, lambda p: (
        p.get("turns") or laid(p.get("fwd"), lambda l: l.get("turns")) or laid(p.get("bwd"), lambda l: l.get("turns"))))
    if edit:
        result["arrows"] = f"правка #{edit['id']}"
    elif arrows:
        result["arrows"] = "стрелки есть на карте"
    edit = first({"lane_layout"}, lambda p: laid(p.get("fwd"), lambda l: l.get("bus"))
                  or laid(p.get("bwd"), lambda l: l.get("bus")))
    if edit:
        result["bus"] = f"правка #{edit['id']}"
    elif any(any(bus for _, bus in arrow_row(p["flags"])) for p in arrows):
        result["bus"] = "«А» есть на карте"
    edit = first({"point", "hide_generated", "point_hide"}, lambda p: p.get("point") in (1, 3)
                 or p.get("what") in ("stop_line", "light"))
    if edit:
        result["signals"] = f"правка #{edit['id']}"
    elif near_points(POINT_LIGHT) or near_points(POINT_STOP):
        result["signals"] = "есть на карте"
    edit = first({"point", "hide_generated", "point_hide"}, lambda p: p.get("point") == 5
                 or p.get("what") == "crossing")
    if edit:
        result["crossings"] = f"правка #{edit['id']}"
    elif near_points(POINT_CROSS):
        result["crossings"] = "есть на карте"
    edit = first({"maxspeed"})
    if edit:
        result["limit"] = f"правка #{edit['id']}"
    elif limit_probe is not None and segment.get("middle"):
        found = limit_probe(segment["middle"])
        if found:
            result["limit"] = f"на карте {found} км/ч"
    for lat, lon in cameras or ():
        if _near_any((lon, lat), lines, SEGMENT_CAMERA_METERS):
            result["cameras"] = "камера в базе"
            break

    items = []
    for item_id, label in CHECK_ITEMS:
        if item_id in result:
            items.append({"id": item_id, "label": label, "status": "data", "why": result[item_id]})
        elif checks.get(item_id) == "none":
            items.append({"id": item_id, "label": label, "status": "none", "why": "здесь этого нет"})
        else:
            items.append({"id": item_id, "label": label, "status": "open", "why": ""})
    return items


def count_houses(segment, houses):
    """Сколько домов от нейросети лежит вдоль участка."""
    count = 0
    for house in houses or ():
        ring = house.get("points") or []
        if ring and _near_any(_center_of(ring), segment["lines"], SEGMENT_HOUSE_METERS):
            count += 1
    return count


def _center_of(points):
    return (sum(p[0] for p in points) / len(points), sum(p[1] for p in points) / len(points))


def checks_complete(items):
    return all(item["status"] != "open" for item in items)


def effective_state(row, now):
    """Состояние для показа: «в работе» без движения сутки — свободен."""
    if row is None:
        return SEG_NEW, "", None
    state = row["state"]
    if state == SEG_TAKEN and row["taken_at"] and now - row["taken_at"] > SEGMENT_TAKE_SECONDS:
        return SEG_NEW, "", None
    if state == SEG_TAKEN:
        return SEG_TAKEN, row["who"] or "", row["taken_at"]
    return state, row["who"] or "", row["taken_at"]


def segment_rows(conn, keys):
    keys = list(keys)
    out = {}
    for start in range(0, len(keys), 400):
        chunk = keys[start:start + 400]
        marks = ",".join("?" * len(chunk))
        for row in conn.execute(f"SELECT * FROM work_segments WHERE key IN ({marks})", chunk):
            out[row["key"]] = row
    return out


def _save_base(conn, segment, district, city, now):
    box = segment["box"]
    conn.execute(
        "INSERT INTO work_segments(key, name, cls, lat, lon, min_lat, max_lat, min_lon, max_lon, length, "
        "district, city, updated) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?) "
        "ON CONFLICT(key) DO UPDATE SET name=excluded.name, cls=excluded.cls, lat=excluded.lat, "
        "lon=excluded.lon, min_lat=excluded.min_lat, max_lat=excluded.max_lat, min_lon=excluded.min_lon, "
        "max_lon=excluded.max_lon, length=excluded.length, district=excluded.district, city=excluded.city",
        (segment["key"], segment["name"], segment["cls"], segment["middle"][1], segment["middle"][0],
         box[0], box[2], box[1], box[3], segment["length"], district, city, now))


def segment_state_view(segment, row, now):
    """Состояние участка для показа. Дорога изменилась после проверки — это
    видно здесь же, по отпечатку, без отдельного прохода."""
    state, who, taken_at = effective_state(row, now)
    reason = ""
    if row is not None and state == SEG_DONE and row["geom_hash"] and row["geom_hash"] != segment["hash"]:
        state, reason = SEG_CHANGED, "дорога участка изменилась после проверки"
    elif row is not None and state == SEG_CHANGED:
        reason = row["reason"] or "изменился после проверки"
    return {"state": state, "who": who, "taken_at": taken_at, "reason": reason,
            "done_by": row["done_by"] if row is not None else "",
            "done_at": row["done_at"] if row is not None else None}


def segments_with_state(conn, segments, now):
    """Участки кадра с их состоянием; изменившиеся после проверки записываются."""
    rows = segment_rows(conn, [s["key"] for s in segments])
    out = []
    for segment in segments:
        row = rows.get(segment["key"])
        view = segment_state_view(segment, row, now)
        if view["state"] == SEG_CHANGED and row is not None and row["state"] == SEG_DONE:
            conn.execute("UPDATE work_segments SET state=?, reason=?, updated=? WHERE key=?",
                         (SEG_CHANGED, view["reason"], now, segment["key"]))
        out.append(dict(segment, **view, checks=_checks_of(row)))
    return out


def _checks_of(row):
    if row is None:
        return {}
    try:
        value = json.loads(row["checks"] or "{}")
    except ValueError:
        return {}
    return value if isinstance(value, dict) else {}


def take_segment(conn, segment, who, now, district="", city=""):
    """Взять участок. (True, '') или (False, почему нельзя)."""
    row = segment_rows(conn, [segment["key"]]).get(segment["key"])
    view = segment_state_view(segment, row, now)
    if view["state"] == SEG_TAKEN and view["who"] != who:
        return False, f"участок в работе у {view['who']}: он освободится, если тот не вернётся за сутки"
    if view["state"] == SEG_DONE:
        return False, "участок уже проверен — чтобы работать снова, откройте его заново"
    _save_base(conn, segment, district, city, now)
    conn.execute("UPDATE work_segments SET state=?, who=?, taken_at=?, updated=? WHERE key=?",
                 (SEG_TAKEN, who, now, now, segment["key"]))
    return True, ""


def release_segment(conn, segment, who, now):
    row = segment_rows(conn, [segment["key"]]).get(segment["key"])
    if row is None or row["state"] != SEG_TAKEN:
        return False, "участок не в работе"
    if row["who"] != who:
        return False, f"участок взял {row['who']}"
    conn.execute("UPDATE work_segments SET state=?, who='', taken_at=NULL, updated=? WHERE key=?",
                 (SEG_NEW, now, segment["key"]))
    return True, ""


def set_check(conn, segment, item, value, who, now, district="", city=""):
    """Галочка «здесь этого нет» (value=True) или её снятие."""
    if item not in CHECK_IDS:
        return False, "неизвестный пункт чек-листа"
    row = segment_rows(conn, [segment["key"]]).get(segment["key"])
    view = segment_state_view(segment, row, now)
    if view["state"] == SEG_TAKEN and view["who"] != who:
        return False, f"участок в работе у {view['who']}"
    checks = _checks_of(row)
    if value:
        checks[item] = "none"
    else:
        checks.pop(item, None)
    _save_base(conn, segment, district, city, now)
    conn.execute("UPDATE work_segments SET checks=?, updated=? WHERE key=?",
                 (json.dumps(checks, ensure_ascii=False), now, segment["key"]))
    return True, ""


def finish_segment(conn, segment, who, now, items, district="", city=""):
    """«Проверен»: только когда закрыты все пункты."""
    if not checks_complete(items):
        left = ", ".join(i["label"].lower() for i in items if i["status"] == "open")
        return False, "не закрыто: " + left
    row = segment_rows(conn, [segment["key"]]).get(segment["key"])
    view = segment_state_view(segment, row, now)
    if view["state"] == SEG_TAKEN and view["who"] != who:
        return False, f"участок в работе у {view['who']}"
    _save_base(conn, segment, district, city, now)
    conn.execute("UPDATE work_segments SET state=?, who='', taken_at=NULL, done_by=?, done_at=?, "
                 "geom_hash=?, reason='', updated=? WHERE key=?",
                 (SEG_DONE, who, now, segment["hash"], now, segment["key"]))
    return True, ""


def reopen_segment(conn, segment, who, now, district="", city=""):
    """Открыть проверенный (или изменившийся) участок заново — в работу."""
    row = segment_rows(conn, [segment["key"]]).get(segment["key"])
    if row is not None:
        view = segment_state_view(segment, row, now)
        if view["state"] == SEG_TAKEN and view["who"] != who:
            return False, f"участок в работе у {view['who']}"
    _save_base(conn, segment, district, city, now)
    conn.execute("UPDATE work_segments SET state=?, who=?, taken_at=?, checks='{}', reason='', updated=? "
                 "WHERE key=?", (SEG_TAKEN, who, now, now, segment["key"]))
    return True, ""


def mark_changed_near(conn, point, reason, meters=60.0, now=None):
    """Проверенные участки у точки → «изменился после проверки». Зовёт сверка с
    OSM, когда сдвинула правку: участок, по которому она прошла, надо глянуть."""
    now = now or time.time()
    pad = meters / LAT_METERS * 1.5
    pad_lon = pad / max(0.2, math.cos(math.radians(point[1])))
    rows = conn.execute(
        "SELECT key FROM work_segments WHERE state = ? AND min_lat <= ? AND max_lat >= ? "
        "AND min_lon <= ? AND max_lon >= ?",
        (SEG_DONE, point[1] + pad, point[1] - pad, point[0] + pad_lon, point[0] - pad_lon)).fetchall()
    for row in rows:
        conn.execute("UPDATE work_segments SET state=?, reason=?, updated=? WHERE key=?",
                     (SEG_CHANGED, reason, now, row["key"]))
    return len(rows)


def todo_segments(states, who, limit=40):
    """Очередь «Что поправить»: непроверенные участки, от главных дорог к
    мелким. Занятые другим не предлагаем — он над ними работает."""
    out = []
    for segment in states:
        if segment["state"] == SEG_DONE:
            continue
        if segment["state"] == SEG_TAKEN and segment["who"] != who:
            continue
        out.append(segment)
    out.sort(key=lambda s: (s["state"] != SEG_TAKEN, s["cls"], -s["length"], s["key"]))
    return out[:limit]


def district_progress(conn, district, city=""):
    """Сколько участков района проверено → (проверено, всего по счёту клеток)."""
    column, value = ("district", district) if district else ("city", city)
    done = conn.execute(f"SELECT COUNT(*) n FROM work_segments WHERE state = ? AND {column} = ?",
                        (SEG_DONE, value)).fetchone()["n"]
    total = 0
    for row in conn.execute("SELECT by_district, by_city FROM work_census"):
        source = row["by_district"] if district else row["by_city"]
        try:
            total += int(json.loads(source or "{}").get(value, 0))
        except ValueError:
            pass
    return done, total


def tile_stamp(tiles_dir, name):
    path = os.path.join(tiles_dir, name)
    try:
        info = os.stat(path)
    except OSError:
        return ""
    return f"{int(info.st_mtime)}:{info.st_size}"


def census_tile(conn, tiles_dir, tile_box, stamp, now, places=None):
    """Посчитать участки клетки 0,05° и записать счёт по районам и городам."""
    south, west, north, east = tile_box
    pad_lat, pad_lon = 0.012, 0.016
    roads = load_roads(tiles_dir, south - pad_lat, west - pad_lon, north + pad_lat, east + pad_lon)
    segments = [s for s in build_segments(roads)
                if south <= s["middle"][1] < north and west <= s["middle"][0] < east]
    if places is None:
        places = places_around(tiles_dir, ((west + east) / 2, (south + north) / 2))
    by_district, by_city = {}, {}
    for segment in segments:
        district, city = district_of(segment["middle"], places)
        if district:
            by_district[district] = by_district.get(district, 0) + 1
        if city:
            by_city[city] = by_city.get(city, 0) + 1
    key = f"{round(south, 3)}_{round(west, 3)}"
    conn.execute("INSERT OR REPLACE INTO work_census(tile, stamp, built, total, by_district, by_city) "
                 "VALUES(?,?,?,?,?,?)",
                 (key, stamp, now, len(segments), json.dumps(by_district, ensure_ascii=False),
                  json.dumps(by_city, ensure_ascii=False)))
    return len(segments)


def census_window(conn, tiles_dir, center, now, budget=2, half=2, places=None):
    """Досчитать клетки вокруг центра. → (посчитано сейчас, осталось)."""
    step = TILE_DEGREES_V2
    row0 = int(math.floor((center[1] + 90) / step))
    col0 = int(math.floor((center[0] + 180) / step))
    wanted = []
    for dr in range(-half, half + 1):
        for dc in range(-half, half + 1):
            row, col = row0 + dr, col0 + dc
            box = (row * step - 90, col * step - 180, (row + 1) * step - 90, (col + 1) * step - 180)
            names = (f"road2_{row}_{col}_s.json", f"road2_{row}_{col}_y.json")
            stamp = "|".join(tile_stamp(tiles_dir, n) for n in names)
            if stamp == "|":
                continue
            wanted.append((abs(dr) + abs(dc), box, stamp))
    wanted.sort(key=lambda w: w[0])
    have = {row["tile"]: row["stamp"] for row in conn.execute("SELECT tile, stamp FROM work_census")}
    todo_tiles = [w for w in wanted if have.get(f"{round(w[1][0], 3)}_{round(w[1][1], 3)}") != w[2]]
    done = 0
    for _, box, stamp in todo_tiles[:budget]:
        census_tile(conn, tiles_dir, box, stamp, now, places)
        done += 1
    return done, max(0, len(todo_tiles) - done)


# --- Размножение раскладки полос --------------------------------------------

def oriented_pieces(pieces, seed_index=0):
    """Куски одной цепочки с признаком «идут навстречу первому»: полосы
    «вперёд/назад» заданы по направлению куска, и у соседа, нарисованного с
    другого конца, стороны меняются местами."""
    count = len(pieces)
    flipped = {seed_index: False}
    queue = [seed_index]
    while queue:
        current = queue.pop(0)
        a = pieces[current]
        a_start, a_end = a[0], a[-1]
        for other in range(count):
            if other in flipped:
                continue
            b = pieces[other]
            b_start, b_end = b[0], b[-1]
            if _same_spot(a_end, b_start) or _same_spot(a_start, b_end):
                flipped[other] = flipped[current]
            elif _same_spot(a_end, b_end) or _same_spot(a_start, b_start):
                flipped[other] = not flipped[current]
            else:
                continue
            queue.append(other)
    return [(pieces[i], flipped.get(i)) for i in range(count) if i in flipped]


def mirrored_layout(props):
    """Раскладка для куска, нарисованного в обратную сторону: стороны меняются
    местами, а линия «слева» остаётся слева от своего направления."""
    out = dict(props)
    out["fwd"], out["bwd"] = props.get("bwd"), props.get("fwd")
    return {k: v for k, v in out.items() if v is not None}


def layout_from_legacy(edit, oneway=False):
    """Старая правка lanes/turn_lanes → раскладка lane_layout.

    Полос «всего» делим по сторонам: одностороннюю отдаём целиком вперёд,
    двустороннюю — поровну (лишняя — вперёд). Стрелки turn_lanes относим к
    движению вперёд: ряд стрелок рисуется у конца подхода."""
    props = edit.get("props") or {}
    total = props.get("lanes")
    if not isinstance(total, int) or total < 1:
        return None
    if oneway:
        fwd_n, bwd_n = total, 0
    else:
        fwd_n = (total + 1) // 2
        bwd_n = total - fwd_n
    turns = (props.get("turns") or "").split("|") if props.get("turns") else []
    fwd = []
    for index in range(fwd_n):
        token = turns[index] if index < len(turns) else None
        lane = {}
        if token and token != "none":
            lane["turns"] = token
        fwd.append(lane)
    layout = {"fwd": fwd}
    if bwd_n:
        layout["bwd"] = [{} for _ in range(bwd_n)]
    return layout
