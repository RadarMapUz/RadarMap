"""Тайлы MVT рядом с нашим форматом.

Наш JSON остаётся: его читают телефон и панель, и переход идёт параллельно, а
не заменой. MVT пишется из ТЕХ ЖЕ данных одним лишним шагом кодирования — это
не вторая копия карты, а второй вывод одной сборки.

Раскладка потоком, а не списком, и это не запас прочности: сборка страны уже
дважды была убита ядром по памяти, и оба слоя, которые её убивали, теперь
пишут файл сразу. Здесь тот же приём с самого начала.
"""
import gzip
import hashlib
import json
import math
import os
import re
import shutil
from collections import Counter, OrderedDict, defaultdict

import carriageway
import mvt
import build_roads
from build_roads import (AREA_DIVIDER, AREA_KERB, FLAG_LANES_INFERRED, AREA_FILLET, AREA_HOUSE, AREA_JUNCTION, AREA_JUNCTION_BOX, AREA_MEDIAN, AREA_ROAD,
                         clip_line, clip_ring, polygon_difference, polygon_intersection,
                         FLAG_BRIDGE, FLAG_UNPAVED, MVT_SURFACE_SCALE,
                         FLAG_LANES_TAGGED, FLAG_LEVEL_UP, FLAG_LINK, FLAG_ONEWAY, FLAG_TUNNEL,
                         PFLAG_CONFIRMED, PFLAG_PAINTED, PFLAG_ONEWAY, point_azimuth, point_width,
                         SURFACE_CLASS_MASK, SURFACE_CLASS_SHIFT, lanes_of,
                         road_width_meters, POINT_LANE_ARROWS, MAX_ARROW_LANES,
                         unpack_turns, turn_count, junction_class, with_junction_class,
                         TURN_LEFT, TURN_RIGHT, TURN_SLIGHT_LEFT, TURN_SLIGHT_RIGHT, TURN_UTURN,
                         TURN_THROUGH_LEFT, TURN_THROUGH_RIGHT, TURN_LEFT_UTURN, TURN_BUS_A,
                         busway_width, road_contour, surface_pieces)

# Уровень ленты: земля, мост, верхний ярус моста, тоннель. Разметка и ленты
# разных уровней друг друга не режут.
LEVEL_BITS = FLAG_BRIDGE | FLAG_TUNNEL | FLAG_LEVEL_UP
UPPER_DECK = FLAG_BRIDGE | FLAG_LEVEL_UP


# Зумы. Два, а не десять.
#
# Детальный — 15: в нём тайл около полутора километров по широте Ташкента, то
# есть примерно то, что видно на рабочем экране конструктора. Обзорный — 11:
# на нём рисуется костяк района, и подробная сеть там не нужна ни глазу, ни
# каналу. Промежуточные зумы клиент берёт растягиванием — так делают все, и
# писать их значило бы платить местом за то, что и так получается.
ZOOM_DETAIL = 15
ZOOM_FAR = 11

LAYER_ROADS = "roads"
LAYER_SURFACE = "surface"
LAYER_LAND = "land"
LAYER_HOUSES = "houses"
LAYER_POINTS = "points"
LAYER_MARKINGS = "markings"
LAYER_PAINT = "paint"
# Населённые пункты и районы: точка с именем и рангом (build_roads.PLACE_RANKS).
# Контракт с клиентом: слой «places», свойства name (строка) и rank (1 город,
# 2 посёлок, 3 кишлак, 4 хутор, 5 район, 6 квартал).
LAYER_PLACES = "places"
# Деревья из OSM (build_roads.collect_trees): точка на крону, без свойств.
LAYER_TREES = "trees"
# Парковки: площадка (Polygon) и черты мест (LineString), parking.py.
LAYER_PARKING = "parking"
# Тротуар полосой вдоль магистралей (Polygon) — sidewalk_bands.
LAYER_SIDEWALKS = "sidewalks"
# Ограждения мостов и эстакад (Polygon, объём задаёт стиль) — barrier_strips.
LAYER_BARRIERS = "barriers"
# Указатели направлений у съездов (road_signs): точка, свойство text — строки
# через перевод строки, номер трассы в начале первой.
LAYER_SIGNS = "signs"
# Стрелки полос: одна точка на ПОЛОСУ, свойства turn (код build_roads.TURN_*)
# и bearing (куда смотрит стрелка, градусы по часовой от севера).
LAYER_ARROWS = "arrows"
# Стрелку рисуют перед стоп-линией, а не на ней: на сколько метров отступить
# от точки подхода против движения.
ARROW_SETBACK_METERS = 15.0


def point_properties(code, flags):
    """Знак обязательной остановки не доказывает наличие нарисованной линии."""
    return {"kind": 7 if code == 3 and not flags & PFLAG_PAINTED else code,
            "flags": flags, "bearing": point_azimuth(flags), "width": point_width(flags),
            "painted": bool(flags & PFLAG_PAINTED)}


# Стрелки — ВСЕГДА до стоп-линии. Отступ от конца участка с turn:lanes
# (обычно — центр перекрёстка) ставил их МЕЖДУ стоп-линией у светофора и
# зеброй (Каратош × Бешёгоч, 05.10.2026). Если на том же подходе есть
# светофор, стрелки встают на ARROW_BEFORE_STOP метров перед его стоп-линией.
ARROW_SIGNAL_REACH_METERS = 60.0
ARROW_SIGNAL_DEGREES = 30.0
ARROW_BEFORE_STOP_METERS = 11.0


def arrow_setback(flags, point, signals):
    """Сколько метров назад от точки стрелок ставить их ряд (по светофору подхода)."""
    if not signals:
        return ARROW_SETBACK_METERS
    lon, lat = point
    kx = 111_320 * math.cos(math.radians(lat))
    bearing = point_azimuth(flags)
    forward = (math.sin(math.radians(bearing)), math.cos(math.radians(bearing)))
    best = None
    cell = (int(lon / _SIGNAL_CELL), int(lat / _SIGNAL_CELL))
    for gx in range(cell[0] - 1, cell[0] + 2):
        for gy in range(cell[1] - 1, cell[1] + 2):
            for slon, slat, sbearing in signals.get((gx, gy), ()):
                if sbearing is not None:
                    off = abs((sbearing - bearing + 180) % 360 - 180)
                    if min(off, 180 - off) > ARROW_SIGNAL_DEGREES:
                        continue
                dx, dy = (slon - lon) * kx, (slat - lat) * 111_320
                along = dx * forward[0] + dy * forward[1]
                lateral = abs(dx * forward[1] - dy * forward[0])
                if abs(along) > ARROW_SIGNAL_REACH_METERS or lateral > max(point_width(flags), 8.0):
                    continue
                if best is None or abs(along) < abs(best):
                    best = along
    if best is None:
        return ARROW_SETBACK_METERS
    stop_line = best - SIGNAL_STOP_SETBACK         # стоп-линия, м вдоль хода
    return max(ARROW_SETBACK_METERS, -(stop_line - ARROW_BEFORE_STOP_METERS)) \
        if stop_line - ARROW_BEFORE_STOP_METERS < -ARROW_SETBACK_METERS else ARROW_SETBACK_METERS


def lane_arrows(code, flags, point, setback=None, carriageway=None, crowded=None, why=None):
    """Стрелки полос по одной на полосу, поперёк проезжей части.

    turn:lanes в OSM перечисляет полосы слева направо по ходу движения, поэтому
    первая стрелка — у левой кромки. Полос столько, сколько записано до
    последней непустой: хвост «без стрелки» справа ничего не рисует.

    Ряд делит НАРИСОВАННУЮ ленту под собой (`carriageway(центр, азимут)` →
    точка на оси, ширина, односторонняя?), а не ширину из записи полос: по
    записи 4 × 3,5 м ряд выходил шире ленты в 10,6 м, и крайние стрелки
    ложились на бордюр и за кромку (снимок CarPlay 13.10.2026). У двусторонней
    ленты ряд — на правой половине: стрелки нашего направления. `lw` —
    ширина полосы в метрах: по ней стиль подбирает размер значка, чтобы он
    не был шире своей полосы.

    `li` — номер полосы слева направо по ходу (с нуля, как в turn:lanes и в
    `lanes` OSRM), `ln` — полос в ряду. По ним телефон узнаёт «нашу» полосу
    у манёвра (LaneFocus, 28.C) и на них же встанет лента в полосе: место
    полосы на ленте — `li` и `lw` от кромки. Старые тайлы без них
    подсвечиваются по набору поворотов стрелки.
    """
    if code != POINT_LANE_ARROWS:
        return
    width = point_width(flags)
    turns = unpack_turns(flags, MAX_ARROW_LANES)
    used = max((i + 1 for i, turn in enumerate(turns) if turn), default=0)
    if used == 0:
        return
    # Полос в ряду — сколько перечислено в turn:lanes, с полосами «без
    # стрелки» справа: иначе «through|none|none» делил ленту на одну полосу.
    used = max(used, turn_count(flags))
    bearing = point_azimuth(flags)
    angle = math.radians(bearing)
    fx, fy = math.sin(angle), math.cos(angle)     # вперёд по ходу
    rx, ry = math.cos(angle), -math.sin(angle)    # вправо
    lon, lat = point
    kx = 111_320 * math.cos(math.radians(lat))
    along = -(ARROW_SETBACK_METERS if setback is None else setback)
    centre = (lon + fx * along / kx, lat + fy * along / 111_320)
    oneway = bool(flags & PFLAG_ONEWAY)
    # Ряд короче разметки на полосу (pocket_side): сдвиг в полосах от левой
    # кромки и сколько полос делят ленту.
    shift, lanes_total = 0, used
    found = carriageway(centre, bearing) if carriageway else None
    if carriageway and not found:
        # Под рядом нет ленты по ходу: точка села на поперечную улицу или в
        # узел. Стрелки встали бы поперёк чужого полотна — здесь ряда нет.
        if why is not None:
            why.append(("нет ленты по ходу", {}))
        return
    if found:
        centre, width, oneway, marked = found[:4]
        if len(found) > 4:
            # Ряд — поперёк ОСИ ленты под ним, и стрелки смотрят вдоль неё.
            # Азимут точки — с шагом 3° и по отрезку, на который села точка
            # (часто соседний кусок): на Навои × Рашидов ряд стоял повёрнутым
            # к пунктирам на 5° (23.10.2026).
            bearing = found[4]
            angle = math.radians(bearing)
            fx, fy = math.sin(angle), math.cos(angle)
            rx, ry = math.cos(angle), -math.sin(angle)
        # Линии полос на этой ленте делят её на `marked` полос. Ряд другой
        # длины встал бы стрелками на линии (снимок владельца 23.10.2026):
        # здесь ему не место — placed_arrows поищет место дальше по подходу,
        # где число полос совпадает, или не нарисует ряд вовсе.
        fitted = len(found) > 5 and found[5]
        if fitted and marked != used:
            # Линии здесь — по ширине ленты, а не по данным: ряд делится по
            # turn:lanes и встал бы стрелками на линии. Спора в OSM тут нет —
            # в лог правок не идёт.
            if why is not None:
                why.append(("разметка по ширине", {}))
            return
        if marked == used + 1 and (len(found) <= 6 or found[6]):
            # В turn:lanes на одну полосу меньше, чем размечено: ряд прижат к
            # стороне своих поворотов, полоса без записи — с другой стороны.
            # Не у стыка с соседом: там линии сходятся к его делению.
            side = pocket_side(turns[:used])
            if side is not None:
                shift, lanes_total = side, marked
                marked = used
        if marked and marked != used:
            if why is not None:
                why.append(("полос по разметке не столько, сколько в turn:lanes",
                            {"разметка": marked, "turn:lanes": used, "ширина": round(width, 1),
                             "at": (round(centre[1], 5), round(centre[0], 5)),
                             "азимут": round(bearing), "стрелки": list(turns[:used])}))
            return
    if width <= 0:
        return
    if found and len(found) > 7 and found[7] is not None:
        # Асимметричная двусторонняя (lanes:forward ≠ lanes:backward): точная
        # ширина и центр именно нашего направления.
        dir_width, dir_shift = found[7]
        width = dir_width
        centre = (centre[0] + rx * dir_shift / kx, centre[1] + ry * dir_shift / 111_320)
    elif not oneway:
        # Правая половина двусторонней дороги — наше направление.
        width /= 2.0
        centre = (centre[0] + rx * width / 2 / kx, centre[1] + ry * width / 2 / 111_320)
    lane = width / lanes_total
    if found and lane < MIN_MARKED_LANE_METERS:
        if why is not None:
            why.append(("полоса уже 2,2 м", {}))
        return
    axis = centre
    row = []
    for index, turn in enumerate(turns[:used]):
        if not turn:
            continue
        across = -width / 2 + lane * (index + shift + 0.5)
        spot = (centre[0] + rx * across / kx, centre[1] + ry * across / 111_320)
        if crowded and crowded(spot, axis, bearing):
            if why is not None:
                why.append(("на чужой ленте", {}))
            return          # стрелка легла бы на чужую ленту — ищем место дальше
        row.append((spot, {"turn": turn, "bearing": round(bearing) % 360, "lw": round(lane, 1),
                           "li": index, "ln": used}))
    yield from row


LEFTISH_TURNS = frozenset({TURN_LEFT, TURN_SLIGHT_LEFT, TURN_UTURN, TURN_THROUGH_LEFT, TURN_LEFT_UTURN})
RIGHTISH_TURNS = frozenset({TURN_RIGHT, TURN_SLIGHT_RIGHT, TURN_THROUGH_RIGHT})


def pocket_side(turns):
    """Сдвиг ряда в полосах, когда разметка на полосу шире turn:lanes: 0 —
    ряд у левой кромки (крайняя полоса ряда — поворот налево или разворот),
    1 — у правой (крайняя правая — поворот направо); None — сторона не
    читается (повороты в обе стороны или ни одного), ряда здесь нет.

    40C: 34 ряда страны не вставали из-за lanes ≠ turn:lanes; на одну полосу
    меньше — самый частый и самый безопасный случай: номера полос (`li`) и
    их число (`ln`) остаются из turn:lanes."""
    if not turns:
        return None
    left = turns[0] in LEFTISH_TURNS
    right = turns[-1] in RIGHTISH_TURNS
    if left and not right:
        return 0
    if right and not left:
        return 1
    return None


# Ряд стрелок, упавший в площадь перекрёстка или на зебру, отодвигается назад
# по подходу шагами; не нашёл места — не рисуется. Стрелка вне асфальта не
# рисуется никогда: на Шота Руставели (05.10.2026) ширина записи шире полотна,
# и крайние стрелки ложились на газон.
ARROW_PULLBACK_STEP_METERS = 4.0
ARROW_PULLBACK_MAX_METERS = 32.0


ARROW_HALF_LENGTH_METERS = 2.5
# Сколько рядов-конфликтов lanes ≠ turn:lanes печатать в лог сборки.
ARROW_CONFLICTS_LOGGED = 20


def _arrow_body(arrow, bearing):
    """Центр и концы значка стрелки: зебру задевает весь значок, а не центр."""
    lon, lat = arrow
    kx = 111_320 * math.cos(math.radians(lat))
    fx, fy = math.sin(math.radians(bearing)), math.cos(math.radians(bearing))
    return [(lon + fx * d / kx, lat + fy * d / 111_320)
            for d in (-ARROW_HALF_LENGTH_METERS, 0.0, ARROW_HALF_LENGTH_METERS)]


def placed_arrows(code, flags, point, setback, mask=None, asphalt=None, carriageway=None, crowded=None,
                  why=None):
    """Стрелки ряда, поставленные до перекрёстка и только на полотно.

    Сначала ищется место, где ряд целиком на асфальте и не задевает узел.
    Нет такого — ряд на своём месте без стрелок за кромкой (запись шире
    полотна), но только если он не в узле; иначе ряда нет.
    """
    base = ARROW_SETBACK_METERS if setback is None else setback
    bearing = point_azimuth(flags)

    def clear(arrow):
        return mask is None or not any(mask.covers(p) for p in _arrow_body(arrow, bearing))

    def paved(arrow):
        return asphalt is None or asphalt.covers(arrow)

    first = list(lane_arrows(code, flags, point, base, carriageway, crowded, why))
    extra = 0.0
    while extra <= ARROW_PULLBACK_MAX_METERS:
        row = first if extra == 0.0 else list(lane_arrows(code, flags, point, base + extra, carriageway, crowded,
                                                          why))
        # Пустой ряд — число полос под ним не совпало с разметкой: ищем дальше.
        if row and all(clear(arrow) and paved(arrow) for arrow, _props in row):
            return row
        extra += ARROW_PULLBACK_STEP_METERS
    if first and all(clear(arrow) for arrow, _props in first):
        return [(arrow, props) for arrow, props in first if paved(arrow)]
    return []


def arrow_cells(points, cell):
    """Клетки сетки вокруг рядов стрелок — асфальт нужен только там."""
    cells = set()
    for point in points:
        if point[0] != POINT_LANE_ARROWS:
            continue
        lon, lat = point[2][0]
        gx, gy = int(lon / cell), int(lat / cell)
        cells.update((gx + dx, gy + dy) for dx in (-1, 0, 1) for dy in (-1, 0, 1))
    return cells


def near_cells(ring, cells, cell):
    lons = [p[0] for p in ring]
    lats = [p[1] for p in ring]
    return any((gx, gy) in cells
               for gx in range(int(min(lons) / cell), int(max(lons) / cell) + 1)
               for gy in range(int(min(lats) / cell), int(max(lats) / cell) + 1))


# Ряды стрелок на одном подходе. turn:lanes стоит на каждом куске ленты перед
# перекрёстком, и каждый кусок давал свой ряд: на Навои × Рашидов (снимок
# 28.09.2026) — по 2–3 ряда подряд. Рядом стоящие ряды одного направления на
# одной ленте — один подход; остаётся ближний к перекрёстку (самый передний).
ARROW_GROUP_METERS = 40.0
ARROW_SAME_BEARING_DEGREES = 20.0


def arrow_leaders(points):
    """Индексы точек стрелок, которые рисуются: по одной на подход."""
    arrows = [(i, p) for i, p in enumerate(points) if p[0] == POINT_LANE_ARROWS]
    grid = defaultdict(list)
    for i, p in arrows:
        lon, lat = p[2][0]
        grid[(int(lon / _SIGNAL_CELL), int(lat / _SIGNAL_CELL))].append((i, p))
    keep = set()
    for i, p in arrows:
        lon, lat = p[2][0]
        bearing = point_azimuth(p[1])
        half = point_width(p[1]) / 2.0
        kx = 111_320 * math.cos(math.radians(lat))
        forward = (math.sin(math.radians(bearing)), math.cos(math.radians(bearing)))
        behind = False
        cell = (int(lon / _SIGNAL_CELL), int(lat / _SIGNAL_CELL))
        for gx in range(cell[0] - 1, cell[0] + 2):
            for gy in range(cell[1] - 1, cell[1] + 2):
                for j, q in grid.get((gx, gy), ()):
                    if j == i:
                        continue
                    turn = abs((point_azimuth(q[1]) - bearing + 180) % 360 - 180)
                    if turn > ARROW_SAME_BEARING_DEGREES:
                        continue
                    dx = (q[2][0][0] - lon) * kx
                    dy = (q[2][0][1] - lat) * 111_320
                    along = dx * forward[0] + dy * forward[1]
                    lateral = abs(dx * forward[1] - dy * forward[0])
                    # Ряд позади другого на том же подходе — лишний; два ряда в
                    # одном месте (два куска с turn:lanes у одной вершины) — тоже,
                    # остаётся первый (Фурката × Ислама Каримова, 23.10.2026).
                    same_spot = abs(along) <= 1.0 and j < i
                    if ((same_spot or 1.0 < along <= ARROW_GROUP_METERS)
                            and lateral <= max(half, point_width(q[1]) / 2.0)):
                        behind = True
                        break
                if behind:
                    break
            if behind:
                break
        if not behind:
            keep.add(i)
    return keep


# Стоп-линия у светофора на ДВУСТОРОННЕЙ дороге: только на своей, правой
# половине — с какой стороны подъезд, говорит ближайший перекрёсток впереди
# по оси (правостороннее движение). Без перекрёстка в пределах досягаемости
# направление неизвестно — не рисуем.
TWO_WAY_STOP_REACH_METERS = 50.0
TWO_WAY_STOP_AXIS_DEGREES = 35.0


def two_way_stop_line(flags, point, centres):
    """Стоп-линия поперёк правой половины двусторонней дороги или None."""
    width = point_width(flags)
    if width <= 0 or flags & PFLAG_ONEWAY or not centres:
        return None
    lon, lat = point
    kx = 111_320 * math.cos(math.radians(lat))
    bearing = point_azimuth(flags)
    best = None
    cell = (int(lon / _SIGNAL_CELL), int(lat / _SIGNAL_CELL))
    for gx in range(cell[0] - 1, cell[0] + 2):
        for gy in range(cell[1] - 1, cell[1] + 2):
            for cx, cy in centres.get((gx, gy), ()):
                dx, dy = (cx - lon) * kx, (cy - lat) * 111_320
                distance = math.hypot(dx, dy)
                if distance < 3.0 or distance > TWO_WAY_STOP_REACH_METERS:
                    continue
                to_centre = math.degrees(math.atan2(dx, dy)) % 360
                for heading in (bearing, (bearing + 180) % 360):
                    off = abs((to_centre - heading + 180) % 360 - 180)
                    if off <= TWO_WAY_STOP_AXIS_DEGREES and (best is None or distance < best[0]):
                        best = (distance, heading)
    if best is None:
        return None
    angle = math.radians(best[1])
    back = -SIGNAL_STOP_SETBACK

    def at(across):
        return (lon + (math.cos(angle) * across + math.sin(angle) * back) / kx,
                lat + (-math.sin(angle) * across + math.cos(angle) * back) / 111_320)
    # От оси (с зазором под осевую) до правой кромки.
    return [at(0.3), at(width / 2)]


def road_paint(code, flags, point):
    """Краска в географических координатах, только при подтверждённой разметке.

    Стоп-линию поперёк двух направлений не рисуем: в данных нет её длины.
    """
    width = point_width(flags)
    if width <= 0:
        return
    # Стоп-линия у светофора: регулируемый подъезд размечен всегда, но длину
    # линии мы знаем только у односторонней ленты — у проспекта с раздельными
    # направлениями. Там и рисуем, за SIGNAL_STOP_SETBACK до светофора.
    if code == 1:
        if flags & PFLAG_ONEWAY:
            lon, lat = point
            angle = math.radians(point_azimuth(flags))
            back = -SIGNAL_STOP_SETBACK

            def at_signal(across):
                return (lon + (math.cos(angle) * across + math.sin(angle) * back)
                        / (111_320 * math.cos(math.radians(lat))),
                        lat + (-math.sin(angle) * across + math.cos(angle) * back) / 111_320)
            yield [at_signal(-width / 2), at_signal(width / 2)]
        return
    if code not in (3, 5) or not flags & PFLAG_PAINTED:
        return
    if code == 3 and not flags & PFLAG_ONEWAY:
        return
    lon, lat = point
    angle = math.radians(point_azimuth(flags))
    def at(across, along):
        return (lon + (math.cos(angle) * across + math.sin(angle) * along)
                / (111_320 * math.cos(math.radians(lat))),
                lat + (-math.sin(angle) * across + math.cos(angle) * along) / 111_320)
    if code == 3:
        yield [at(-width / 2, 0), at(width / 2, 0)]
    else:
        # Полосы зебры идут вдоль движения, а ряд — поперёк проезжей части.
        for index in range(max(1, int(width))):
            offset = -width / 2 + index + .5
            yield [at(offset, -1.5), at(offset, 1.5)]

# Стоп-линия у светофора — на столько метров раньше точки светофора.
SIGNAL_STOP_SETBACK = 2.0

# Разметка готовится один раз при сборке. Ограничение защищает от испорченного
# тега lanes; двусторонние дороги без lanes:forward/backward не угадываем.
MAX_MARKED_LANES = 8
JUNCTION_MARKING_MARGIN = 4.0
# Разметка большого кольца прерывается у примыкания на полуширину въезда
# (съезда, проезда) и столько ещё — и только там.
RING_CUT_MARGIN_METERS = 1.0


# Шаг проверки линии разметки против узлов и самый короткий кусок, который
# ещё читается пунктиром (штрих 4 + пробел 5 ширин линии — меньше это точка).
MARKING_CLIP_STEP_METERS = 2.0
MARKING_MIN_METERS = 8.0


class JunctionMask:
    """Площади узлов (виды 8 и 10), сквозь которые разметка полос не идёт.

    Обрезки по «степени» конца линии мало: у двойных проезжих, дублёров и
    узлов из нескольких точек OSM конец сегмента не совпадает с узлом, и
    пунктир шёл сеткой через весь перекрёсток (Мукими × Бунёдкор, 28.09.2026).
    Площадь узла — то, что на карте и есть перекрёсток; режем по ней.
    """

    CELL = 0.001   # ~100 м

    def __init__(self, polygons=()):
        self._grid = defaultdict(list)
        self.add_polygons(polygons)

    def add_polygons(self, polygons):
        """Добавить препятствия, сохранив маску переходов и прежних узлов."""
        for ring in polygons:
            if len(ring) < 3:
                continue
            lons = [p[0] for p in ring]
            lats = [p[1] for p in ring]
            box = (min(lons), min(lats), max(lons), max(lats))
            entry = (box, ring)   # один на площадь — см. OverlapIndex
            for gx in range(int(box[0] / self.CELL), int(box[2] / self.CELL) + 1):
                for gy in range(int(box[1] / self.CELL), int(box[3] / self.CELL) + 1):
                    self._grid[(gx, gy)].append(entry)

    ZEBRA_CLEAR_METERS = 2.5

    def add_zebras(self, lines):
        """Полоса ±ZEBRA_CLEAR_METERS вокруг линий переходов — тоже «занято»."""
        self._zebras = defaultdict(list)
        for line in lines:
            for a, b in zip(line, line[1:]):
                for gx in range(int(min(a[0], b[0]) / self.CELL) - 1, int(max(a[0], b[0]) / self.CELL) + 2):
                    for gy in range(int(min(a[1], b[1]) / self.CELL) - 1, int(max(a[1], b[1]) / self.CELL) + 2):
                        self._zebras[(gx, gy)].append((a, b))

    def _on_zebra(self, point):
        zebras = getattr(self, "_zebras", None)
        if not zebras:
            return False
        kx = 111_320 * math.cos(math.radians(point[1]))
        for a, b in zebras.get((int(point[0] / self.CELL), int(point[1] / self.CELL)), ()):
            ax, ay = (a[0] - point[0]) * kx, (a[1] - point[1]) * 111_320
            bx, by = (b[0] - point[0]) * kx, (b[1] - point[1]) * 111_320
            dx, dy = bx - ax, by - ay
            length = dx * dx + dy * dy
            t = 0.0 if length == 0 else max(0.0, min(1.0, -(ax * dx + ay * dy) / length))
            if math.hypot(ax + t * dx, ay + t * dy) <= self.ZEBRA_CLEAR_METERS:
                return True
        return False

    def covers(self, point):
        if self._on_zebra(point):
            return True
        return self._covers_area(point)

    def zebras_only(self):
        """Та же маска без площадей узлов: ряд стрелок перед стоп-линией
        законно лежит на раздутой площади узла, но не на зебре."""
        only = JunctionMask()
        only._zebras = getattr(self, "_zebras", None)
        return only

    def _covers_area(self, point):
        for box, ring in self._grid.get((int(point[0] / self.CELL), int(point[1] / self.CELL)), ()):
            if box[0] <= point[0] <= box[2] and box[1] <= point[1] <= box[3] and _inside(point, ring):
                return True
        return False

    def clip(self, line, step_meters=MARKING_CLIP_STEP_METERS):
        """Куски линии вне узлов; короче MARKING_MIN_METERS — выбрасываются."""
        if (not self._grid and not getattr(self, "_zebras", None)) or len(line) < 2:
            return [line] if len(line) >= 2 else []
        kx = 111_320 * math.cos(math.radians(line[0][1]))
        dense = [line[0]]
        for a, b in zip(line, line[1:]):
            length = math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320)
            parts = max(1, int(length / step_meters))
            dense.extend((a[0] + (b[0] - a[0]) * i / parts, a[1] + (b[1] - a[1]) * i / parts)
                         for i in range(1, parts + 1))
        runs, current = [], []
        for point in dense:
            if self.covers(point):
                runs.append(current)
                current = []
            else:
                current.append(point)
        runs.append(current)
        out = []
        for run in runs:
            if len(run) < 2:
                continue
            length = sum(math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320)
                         for a, b in zip(run, run[1:]))
            if length >= MARKING_MIN_METERS:
                out.append(_simplify_straight(run))
        return out



# Бордюр угла узла — только по внешнему краю асфальта (29.A). Кусок бордюра,
# ушедший вглубь чужой площади узла (соседний кластер, середина перекрёстка,
# перемычка между лентами), — «паутина» по асфальту: на Дурмон йули ×
# Зиёлилар (23.10.2026) бордюры четырёх фигур шли через весь перекрёсток, и
# стиль спрятал их под заливку узла (0ccf731). Свой край фигуры лежит на её
# границе (глубина 0) и остаётся.
KERB_INSIDE_DEPTH_METERS = 0.75
# Шов: площади узла, у которых срезан нахлёст (build_roads.JunctionMerger,
# 40C), лежат встык, и бордюр одной идёт по краю другой на глубине 0 — по
# асфальту. Бордюр — только по внешней границе: асфальт узла по обе стороны
# на этом отступе — шов, и бордюра там нет.
KERB_SEAM_PROBE_METERS = 1.0
KERB_CLIP_STEP_METERS = 0.5
KERB_MIN_METERS = 1.5


class KerbMask(JunctionMask):
    """Площади, внутри которых бордюра быть не может (виды 8 и 10)."""

    def _depth_inside(self, point):
        kx = 111_320 * math.cos(math.radians(point[1]))
        for box, ring in self._grid.get((int(point[0] / self.CELL), int(point[1] / self.CELL)), ()):
            if not (box[0] <= point[0] <= box[2] and box[1] <= point[1] <= box[3]) or not _inside(point, ring):
                continue
            nearest = min(_segment_meters(point, a, b, kx) for a, b in zip(ring, ring[1:] + ring[:1]))
            if nearest > KERB_INSIDE_DEPTH_METERS:
                return True
        return False

    def clip_kerb(self, line):
        """Куски бордюра не глубже KERB_INSIDE_DEPTH_METERS в площадях."""
        if not self._grid or len(line) < 2:
            return [line] if len(line) >= 2 else []
        kx = 111_320 * math.cos(math.radians(line[0][1]))
        dense = [line[0]]
        for a, b in zip(line, line[1:]):
            length = math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320)
            parts = max(1, int(length / KERB_CLIP_STEP_METERS))
            dense.extend((a[0] + (b[0] - a[0]) * i / parts, a[1] + (b[1] - a[1]) * i / parts)
                         for i in range(1, parts + 1))
        runs, current = [], []
        for index, point in enumerate(dense):
            if self._depth_inside(point) or self._on_seam(dense, index, kx):
                runs.append(current)
                current = []
            else:
                current.append(point)
        runs.append(current)
        out = []
        for run in runs:
            if len(run) < 2:
                continue
            length = sum(math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320)
                         for a, b in zip(run, run[1:]))
            if length >= KERB_MIN_METERS:
                out.append(_simplify_straight(run))
        return out

    def _on_seam(self, dense, index, kx):
        """Асфальт узла по обе стороны бордюра — шов двух площадей, а не край."""
        a = dense[max(0, index - 1)]
        b = dense[min(len(dense) - 1, index + 1)]
        dx, dy = (b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320
        length = math.hypot(dx, dy)
        if length == 0:
            return False
        nx, ny = -dy / length * KERB_SEAM_PROBE_METERS, dx / length * KERB_SEAM_PROBE_METERS
        point = dense[index]
        return all(self._covers_area((point[0] + sign * nx / kx, point[1] + sign * ny / 111_320))
                   for sign in (1, -1))


# Разделительная кончается у площади узла и у перехода (29.A, отзыв
# координатора): у Навои × Фуркат остров разделительной шёл через зебру, у
# Навои × Рашидов её кромка заходила внутрь узла. Остров режется по
# площадям узла и по полосе перехода — линии зебры, продлённой на
# STRIP_ZEBRA_EXTEND_METERS за концы (через разделительную между лентами),
# шириной ±STRIP_ZEBRA_CLEAR_METERS.
STRIP_ZEBRA_EXTEND_METERS = 6.0
STRIP_ZEBRA_CLEAR_METERS = 2.5
STRIP_MIN_PIECE_M2 = 6.0


# Обрубок острова короче этого, касающийся полосы перехода, — нос между
# переходом и узлом: разделительная кончается у перехода, дальше асфальт.
STRIP_STUB_METERS = 25.0


# Кончик разделительной, оставшийся между коридором и узлом после выреза
# под коридор, — не остров, а асфальт (осколок у Руставели × Бабура, 15.12).
BUS_MEDIAN_STUB_M2 = 250.0


# Полоса между встречными лентами коридора уже этого (в среднем) — не газон,
# а зазор между ними: её кусок у узла и считался «осколком».
BUS_MEDIAN_SLIVER_METERS = 3.0


def is_corridor_stub(piece, bus_touch):
    """Кусок разделительной у коридора, который на деле асфальт: кончик у узла
    (меньше BUS_MEDIAN_STUB_M2) или узкая полоса между встречными лентами."""
    if bus_touch is None or len(piece) < 3 or not any(bus_touch._covers_area(q) for q in piece):
        return False
    area = abs(build_roads.ring_area_m2(piece))
    if area < BUS_MEDIAN_STUB_M2:
        return True
    kx = 111_320 * math.cos(math.radians(piece[0][1]))
    perimeter = sum(math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320)
                    for a, b in zip(piece, list(piece[1:]) + [piece[0]]))
    return perimeter > 0 and area / (perimeter / 2.0) < BUS_MEDIAN_SLIVER_METERS


def is_crossing_stub(piece, touch_bands):
    kx = 111_320 * math.cos(math.radians(piece[0][1]))
    span = max(math.hypot((a[0] - b[0]) * kx, (a[1] - b[1]) * 111_320) for a in piece for b in piece)
    if span >= STRIP_STUB_METERS:
        return False
    return any(touch_bands._covers_area(q) for q in piece)


# Асфальт на месте острова — с напуском на соседние площади и ленты: края
# общей геометрии в тайле округляются порознь (шаг сетки MVT около 0,3 м), и
# между заплаткой и узлом оставалась светлая волосяная щель (Нурафшон, 29.A).
FILL_OVERLAP_METERS = 0.4


def grown(ring, meters=FILL_OVERLAP_METERS):
    """Кольцо [lon, lat], раздвинутое наружу на meters (вершины по биссектрисе)."""
    if len(ring) < 3:
        return ring
    lon0, lat0 = ring[0]
    kx = 111_320 * math.cos(math.radians(lat0))
    pts = [((p[0] - lon0) * kx, (p[1] - lat0) * 111_320) for p in ring]
    area = sum(pts[i - 1][0] * pts[i][1] - pts[i][0] * pts[i - 1][1] for i in range(len(pts)))
    sign = 1.0 if area >= 0 else -1.0
    n = len(pts)
    out = []
    for i in range(n):
        a, b, c = pts[i - 1], pts[i], pts[(i + 1) % n]
        normals = []
        for p, q in ((a, b), (b, c)):
            dx, dy = q[0] - p[0], q[1] - p[1]
            length = math.hypot(dx, dy)
            normals.append((dy / length * sign, -dx / length * sign) if length else (0.0, 0.0))
        mx, my = normals[0][0] + normals[1][0], normals[0][1] + normals[1][1]
        lm = math.hypot(mx, my)
        if lm < 1e-9:
            out.append(ring[i])
            continue
        cos_half = lm / 2.0
        scale = meters / max(cos_half, 0.35)
        x, y = b[0] + mx / lm * scale, b[1] + my / lm * scale
        out.append((lon0 + x / kx, lat0 + y / 111_320))
    return out


def fill_flags_near(piece, fitter, classes):
    """Флаги асфальта на месте острова — цвета лент, к которым он прилегает по
    краю (большинство вершин): на магистрали абрикосовый, как полотно по
    бокам, у поперечной улицы — её цвет, а не пятно чужого класса."""
    votes = defaultdict(int)
    for q in piece:
        best = None
        for gx in (-1, 0, 1):
            for gy in (-1, 0, 1):
                cell = (int(q[0] / fitter.CELL) + gx, int(q[1] / fitter.CELL) + gy)
                for key, a, b, half in fitter._grid.get(cell, ()):
                    # Самая широкая лента рядом: край пятна читается по ней.
                    if _point_segment_m(q, a, b) - half <= 1.5 and (best is None or half > best[0]):
                        best = (half, classes.get(key, 0))
        if best and best[1]:
            votes[best[1]] += 1
    if not votes:
        return 3
    trunk = sum(v for c, v in votes.items() if c in (1, 2))
    other = sum(v for c, v in votes.items() if c not in (1, 2))
    if trunk > other:
        return with_junction_class(3, min(c for c in votes if c in (1, 2)))
    common = max((v, -c) for c, v in votes.items() if c not in (1, 2))
    return with_junction_class(3, -common[1])


def ribbon_class_near(piece, fitter, classes):
    """Класс ближайшей ленты к куску — цвет асфальта между её направлениями, или 0."""
    centre = _box_centre(piece)
    best = None
    for key, a, b, _half in fitter._grid.get((int(centre[0] / fitter.CELL), int(centre[1] / fitter.CELL)), ()):
        d = _point_segment_m(centre, a, b)
        if best is None or d < best[0]:
            best = (d, classes.get(key, 0))
    return best[1] if best else 0


def zebra_box(line, extend=STRIP_ZEBRA_EXTEND_METERS, clear=STRIP_ZEBRA_CLEAR_METERS):
    """Полоса перехода — прямоугольник вокруг линии зебры, [lon, lat]."""
    a, b = line[0], line[-1]
    kx = 111_320 * math.cos(math.radians(a[1]))
    dx, dy = (b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320
    length = math.hypot(dx, dy)
    if length == 0:
        return []
    ux, uy = dx / length, dy / length
    nx, ny = -uy, ux
    out = []
    for along, side in ((-extend, -clear), (length + extend, -clear), (length + extend, clear), (-extend, clear)):
        x, y = ux * along + nx * side, uy * along + ny * side
        out.append((a[0] + x / kx, a[1] + y / 111_320))
    return out


def strip_remainder(ring, bands, junctions):
    """Часть острова под полосой перехода, вне площадей узла, — [кольцо]: там
    асфальт, а не пустота между лентами (Навои × Рашидов: светлое пятно между
    зеброй и узлом, где раньше лежал остров). Под площадью узла асфальт уже
    есть — туда ничего не кладётся."""
    near_bands = _covers_of(ring, bands)
    if not near_bands:
        return []
    lon0, lat0 = ring[0]
    kx = 111_320 * math.cos(math.radians(lat0))

    def xy(points):
        local = [((p[0] - lon0) * kx, (p[1] - lat0) * 111_320) for p in points]
        area = sum(local[i - 1][0] * local[i][1] - local[i][0] * local[i - 1][1] for i in range(len(local)))
        return local if area >= 0 else local[::-1]

    near = [xy(p) for p in _covers_of(ring, junctions) if len(p) >= 3]
    out = []
    taken = []
    for band in near_bands:
        for part in polygon_intersection(xy(ring), xy(band)):
            # Полосы переходов двух лент перекрываются: асфальт кладётся один
            # раз (двойное зерно асфальта видно светлым пятном).
            blockers = near + taken
            fresh = polygon_difference(part, blockers) if blockers else [part]
            taken.append(part)
            for piece in fresh:
                area = sum(piece[i - 1][0] * piece[i][1] - piece[i][0] * piece[i - 1][1]
                           for i in range(len(piece))) / 2
                perimeter = sum(math.hypot(b[0] - a[0], b[1] - a[1]) for a, b in zip(piece, piece[1:] + piece[:1]))
                # Встык с островом и узлом — даже узкий кусок: иначе на его
                # месте светлая щель.
                if area >= 0.5:
                    out.append([(lon0 + x / kx, lat0 + y / 111_320) for x, y in piece])
    return out


def _covers_of(ring, cover, pad=0.0):
    xs = [p[0] for p in ring]
    ys = [p[1] for p in ring]
    box = (min(xs) - pad, min(ys) - pad, max(xs) + pad, max(ys) + pad)
    found, seen = [], set()
    for gx in range(int(box[0] / cover.CELL), int(box[2] / cover.CELL) + 1):
        for gy in range(int(box[1] / cover.CELL), int(box[3] / cover.CELL) + 1):
            for other_box, other in cover._grid.get((gx, gy), ()):
                if id(other) in seen or other_box[0] > box[2] or other_box[2] < box[0] \
                        or other_box[1] > box[3] or other_box[3] < box[1]:
                    continue
                seen.add(id(other))
                found.append(other)
    return found


def clip_strip(ring, cover):
    """(куски острова разделительной вне площадей cover, осколки).

    Новые углы, которые дал рез площадью узла или переходом, скругляются —
    нос острова, как у настоящего бордюра. Осколок — меньше
    STRIP_MIN_PIECE_M2, уже STRIP_MIN_MEAN_WIDTH_METERS в среднем или с углом
    острее STRIP_TIP_DEGREES: такие не рисуются островом, на их месте асфальт
    (Дурмон йули × Зиёлилар: светлые клинья у переходов, 29.A).
    """
    found = _covers_of(ring, cover)
    if not found:
        return [ring], []
    lon0, lat0 = ring[0]
    kx = 111_320 * math.cos(math.radians(lat0))

    def xy(points):
        local = [((p[0] - lon0) * kx, (p[1] - lat0) * 111_320) for p in points]
        area = sum(local[i - 1][0] * local[i][1] - local[i][0] * local[i - 1][1] for i in range(len(local)))
        return local if area >= 0 else local[::-1]

    def back(piece):
        return [(lon0 + x / kx, lat0 + y / 111_320) for x, y in piece]

    original = xy(ring)
    pieces = polygon_difference(original, [xy(other) for other in found if len(other) >= 3])
    if len(pieces) == 1 and len(pieces[0]) == len(ring) and all(
            abs(a[0] - b[0]) < 1e-6 and abs(a[1] - b[1]) < 1e-6
            for a, b in zip(sorted(pieces[0]), sorted(original))):
        return [ring], []
    keep = {(round(p[0], 4), round(p[1], 4)) for p in original}
    kept, shards = [], []
    for piece in pieces:
        if _is_shard(piece):
            shards.append(back(piece))
            continue
        bits = []
        rounded = _round_nose(_blunt_tips(piece), keep, bits)
        kept.append(StripPiece(back(rounded), back(piece), [back(bit) for bit in bits]))
    return kept, shards


class StripPiece(list):
    """Кусок острова (скруглённый) с исходным контуром и срезанными углами:
    углы и обрубки кладутся асфальтом, встык, без наложения (у наложенных
    площадей зерно асфальта ложится дважды и пятно видно)."""

    def __new__(cls, rounded, raw, bits):
        return super().__new__(cls)

    def __init__(self, rounded, raw, bits):
        super().__init__(rounded)
        self.raw = raw
        self.bits = bits


STRIP_MIN_MEAN_WIDTH_METERS = 1.5
STRIP_NOSE_RADIUS_METERS = 1.5
# Острый угол куска (рез наискось) срезается до торца в метр (_blunt_tips).
STRIP_TIP_DEGREES = 30.0
STRIP_TIP_WIDTH_METERS = 1.0


def _piece_area_perimeter(piece):
    area = sum(piece[i - 1][0] * piece[i][1] - piece[i][0] * piece[i - 1][1] for i in range(len(piece))) / 2
    perimeter = sum(math.hypot(b[0] - a[0], b[1] - a[1]) for a, b in zip(piece, piece[1:] + piece[:1]))
    return area, perimeter


def _sharpest_angle(piece):
    best = math.pi
    n = len(piece)
    for i in range(n):
        a, b, c = piece[i - 1], piece[i], piece[(i + 1) % n]
        u = (a[0] - b[0], a[1] - b[1])
        v = (c[0] - b[0], c[1] - b[1])
        lu, lv = math.hypot(*u), math.hypot(*v)
        if lu > 0.3 and lv > 0.3:
            best = min(best, math.acos(max(-1.0, min(1.0, (u[0] * v[0] + u[1] * v[1]) / (lu * lv)))))
    return best


def _is_shard(piece):
    if len(piece) < 3:
        return True
    area, perimeter = _piece_area_perimeter(piece)
    if area < STRIP_MIN_PIECE_M2 or perimeter <= 0 or 2 * area / perimeter < STRIP_MIN_MEAN_WIDTH_METERS:
        return True
    # Острый клин после реза — осколок, пока он короткий: длинный остров с
    # острым носом у слияния лент — нормальный остров.
    span = max(math.hypot(p[0] - q[0], p[1] - q[1]) for p in piece for q in piece)
    return _sharpest_angle(piece) < math.radians(STRIP_TIP_DEGREES) and span < STRIP_STUB_METERS


def _round_nose(piece, original, bits=None):
    """Скруглить выпуклые углы, которых не было у острова (рез), радиусом до 1,5 м.
    bits (список) получает срезанные уголки — их место занимает асфальт."""
    out = []
    n = len(piece)
    for i in range(n):
        a, b, c = piece[i - 1], piece[i], piece[(i + 1) % n]
        if (round(b[0], 4), round(b[1], 4)) in original:
            out.append(b)
            continue
        u = (a[0] - b[0], a[1] - b[1])
        v = (c[0] - b[0], c[1] - b[1])
        lu, lv = math.hypot(*u), math.hypot(*v)
        cross = (b[0] - a[0]) * (c[1] - b[1]) - (b[1] - a[1]) * (c[0] - b[0])
        if lu < 0.2 or lv < 0.2 or cross <= 0:
            out.append(b)
            continue
        angle = math.acos(max(-1.0, min(1.0, (u[0] * v[0] + u[1] * v[1]) / (lu * lv))))
        if angle > math.radians(170):
            out.append(b)
            continue
        tangent = min(STRIP_NOSE_RADIUS_METERS / math.tan(angle / 2), 0.45 * lu, 0.45 * lv)
        radius = tangent * math.tan(angle / 2)
        uu, vv = (u[0] / lu, u[1] / lu), (v[0] / lv, v[1] / lv)
        p1 = (b[0] + uu[0] * tangent, b[1] + uu[1] * tangent)
        p2 = (b[0] + vv[0] * tangent, b[1] + vv[1] * tangent)
        bis = (uu[0] + vv[0], uu[1] + vv[1])
        lb = math.hypot(*bis)
        if lb == 0 or radius < 0.2:
            out.append(b)
            continue
        dist = radius / math.sin(angle / 2)
        centre = (b[0] + bis[0] / lb * dist, b[1] + bis[1] / lb * dist)
        a0 = math.atan2(p1[1] - centre[1], p1[0] - centre[0])
        a1 = math.atan2(p2[1] - centre[1], p2[0] - centre[0])
        sweep = (a1 - a0 + math.pi) % (2 * math.pi) - math.pi
        arc = [(centre[0] + radius * math.cos(a0 + sweep * k / STRIP_NOSE_STEPS),
                centre[1] + radius * math.sin(a0 + sweep * k / STRIP_NOSE_STEPS))
               for k in range(STRIP_NOSE_STEPS + 1)]
        out.extend(arc)
        if bits is not None:
            bits.append([b] + arc[::-1])
    return out


STRIP_NOSE_STEPS = 4


def _blunt_tips(piece):
    out = []
    n = len(piece)
    for i in range(n):
        a, b, c = piece[i - 1], piece[i], piece[(i + 1) % n]
        u = (a[0] - b[0], a[1] - b[1])
        v = (c[0] - b[0], c[1] - b[1])
        lu, lv = math.hypot(*u), math.hypot(*v)
        if lu > 0 and lv > 0:
            angle = math.acos(max(-1.0, min(1.0, (u[0] * v[0] + u[1] * v[1]) / (lu * lv))))
            if angle < math.radians(STRIP_TIP_DEGREES):
                t = min(0.45 * lu, 0.45 * lv, STRIP_TIP_WIDTH_METERS / (2 * math.tan(angle / 2) + 1e-9))
                out.append((b[0] + u[0] / lu * t, b[1] + u[1] / lu * t))
                out.append((b[0] + v[0] / lv * t, b[1] + v[1] / lv * t))
                continue
        out.append(b)
    return out


def _segment_meters(p, a, b, kx):
    ax, ay = (a[0] - p[0]) * kx, (a[1] - p[1]) * 111_320
    bx, by = (b[0] - p[0]) * kx, (b[1] - p[1]) * 111_320
    dx, dy = bx - ax, by - ay
    length = dx * dx + dy * dy
    t = 0.0 if length == 0 else max(0.0, min(1.0, -(ax * dx + ay * dy) / length))
    return math.hypot(ax + t * dx, ay + t * dy)

# Пунктир прерывается в узле, где сходятся минимум две РАЗНЫЕ улицы этого
# класса и выше (tertiary); дворы и проезды его не рвут.
MARKING_BREAK_MAX_CLASS = 5


# Точки пересечения РАЗНЫХ улиц ближе этого — один перекрёсток (у двух
# проспектов с раздельными проезжими это четыре точки по углам квадрата 20–40 м).
CROSSING_CORE_METERS = 45.0


def crossing_cores(roads):
    """Ядра перекрёстков двух проспектов: оболочка точек, где сходятся улицы
    с разными именами.

    Площадь узла строится у каждой точки отдельно, а квадрат между четырьмя
    проезжими (Мукими × Бунёдкор, 28.09.2026) ничем не закрыт — пунктир шёл
    через него насквозь. Развороты и съезды одной улицы (безымянная связка или
    то же имя) в ядро не входят: иначе оно растянулось бы вдоль проспекта.
    """
    names = defaultdict(set)
    # Узлы большого кольца — не ядро: оболочка его примыканий — весь круг, и
    # пунктир стирался и на кольце, и на сквозном проезде через центр.
    big = build_roads.big_ring_roads(roads)
    on_ring = {(round(p[0], 6), round(p[1], 6)) for road in roads if id(road) in big
               for p in (road[2][0], road[2][-1])}
    for road in roads:
        code, flags, points = road[0], road[1], road[2]
        name = road[3] if len(road) > 3 else ""
        if code > 7 or len(points) < 2 or flags & (FLAG_BRIDGE | FLAG_TUNNEL):
            continue
        for p in (points[0], points[-1]):
            key = (round(p[0], 6), round(p[1], 6))
            names[key].add(name or "")
    spots = [key for key, found in names.items() if len(found - {""}) >= 2 and key not in on_ring]
    if not spots:
        return []
    # Объединение ближних точек (клетки ~100 м, сосед — в своей и соседних).
    parent = list(range(len(spots)))

    def root(i):
        while parent[i] != i:
            parent[i] = parent[parent[i]]
            i = parent[i]
        return i
    cell = 0.001
    grid = defaultdict(list)
    for i, (lon, lat) in enumerate(spots):
        grid[(int(lon / cell), int(lat / cell))].append(i)
    for i, (lon, lat) in enumerate(spots):
        kx = 111_320 * math.cos(math.radians(lat))
        gx, gy = int(lon / cell), int(lat / cell)
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                for j in grid.get((gx + dx, gy + dy), ()):
                    if j > i and math.hypot((spots[j][0] - lon) * kx,
                                            (spots[j][1] - lat) * 111_320) <= CROSSING_CORE_METERS:
                        parent[root(j)] = root(i)
    groups = defaultdict(list)
    for i, spot in enumerate(spots):
        groups[root(i)].append(spot)
    cores = []
    for members in groups.values():
        hull = _convex_hull(members)
        if len(hull) >= 3:
            cores.append(hull)
    return cores


CROSSING_AREA_REACH_METERS = 40.0


class StreetNames:
    """Имена улиц по клеткам: какие улицы проходят через фигуру."""

    CELL = 0.001
    STEP_METERS = 5.0

    def __init__(self, roads):
        self._grid = defaultdict(list)
        for road in roads:
            code, flags, points = road[0], road[1], road[2]
            name = road[3] if len(road) > 3 else ""
            if not name or code > 7 or len(points) < 2 or flags & (FLAG_BRIDGE | FLAG_TUNNEL):
                continue
            # Точки вдоль отрезков, а не одни вершины: прямая улица проходит
            # через узел без единой вершины внутри него.
            kx = 111_320 * math.cos(math.radians(points[0][1]))
            for a, b in zip(points, points[1:]):
                steps = max(1, int(math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320)
                                   / self.STEP_METERS))
                for i in range(steps + 1):
                    p = (a[0] + (b[0] - a[0]) * i / steps, a[1] + (b[1] - a[1]) * i / steps)
                    self._grid[(int(p[0] / self.CELL), int(p[1] / self.CELL))].append((p, name))

    def inside(self, ring):
        lons = [p[0] for p in ring]
        lats = [p[1] for p in ring]
        names = set()
        for gx in range(int(min(lons) / self.CELL), int(max(lons) / self.CELL) + 1):
            for gy in range(int(min(lats) / self.CELL), int(max(lats) / self.CELL) + 1):
                for p, name in self._grid.get((gx, gy), ()):
                    if name not in names and _inside(p, ring):
                        names.add(name)
        return names


# Островки большого кольца (Сапёрная): грани сети у кольца — полумесяцы между
# кольцом и сквозным проездом, треугольники на въездах — за вычетом лент.
# Рисуются бетонным островком с бордюром поверх площади узла: асфальт между
# лентами, который не проезжая, — не асфальт.
RING_ISLAND_REACH_METERS = 45.0
RING_ISLAND_MIN_M2 = 8.0
RING_ISLAND_MAX_M2 = 5000.0
RING_ISLAND_CLEAR_METERS = 0.4


def ring_islands(roads, widths=None, busways=(), keep=(), green=()):
    """[(кольцо lon/lat, бетон?)] островков у больших колец. Середина круга,
    которую обходит одно кольцо, — газон; полумесяцы и треугольники — бетон.

    Середина, где уже есть своя местность — деревья (keep) или зелень OSM
    (green), — не рисуется: островок лёг бы поверх парка Кумарика и спрятал
    его деревья."""
    widths = widths or {}
    rings = build_roads._big_rings(roads)
    if not rings:
        return []
    big = {id(road) for group, _c, _r in rings for road in group}
    cell = 0.002
    wanted = defaultdict(list)
    for index, (_group, centre, radius) in enumerate(rings):
        span = (radius + RING_ISLAND_REACH_METERS) / 111_320 * 1.4
        for gx in range(int((centre[0] - span) / cell), int((centre[0] + span) / cell) + 1):
            for gy in range(int((centre[1] - span) / cell), int((centre[1] + span) / cell) + 1):
                wanted[(gx, gy)].append(index)
    nearby = defaultdict(list)
    for road in roads:
        if road[0] > 7 or len(road[2]) < 2 or road[1] & (FLAG_BRIDGE | FLAG_TUNNEL):
            continue
        hits = {index for p in road[2] for index in wanted.get((int(p[0] / cell), int(p[1] / cell)), ())}
        for index in hits:
            nearby[index].append(road)
    green_by_ring = defaultdict(list)
    ring_boxes = [(c[0] - (r + RING_ISLAND_REACH_METERS) / 111_320 * 1.4, c[1] - (r + RING_ISLAND_REACH_METERS) / 111_320,
                   c[0] + (r + RING_ISLAND_REACH_METERS) / 111_320 * 1.4, c[1] + (r + RING_ISLAND_REACH_METERS) / 111_320)
                  for _g, c, r in rings]
    for shape in green:
        if len(shape) < 3:
            continue
        box = _box_of(shape)
        for index, ring_box in enumerate(ring_boxes):
            if _boxes_touch(box, ring_box, 0.0):
                green_by_ring[index].append(shape)
    keep_by_ring = defaultdict(list)
    for spot in keep:
        for index in wanted.get((int(spot[0] / cell), int(spot[1] / cell)), ()):
            keep_by_ring[index].append(spot)
    out = []
    for index, (_group, centre, radius) in enumerate(rings):
        reach = radius + RING_ISLAND_REACH_METERS
        keep = keep_by_ring[index]
        near = [road for road in nearby[index]
                if any(build_roads.meters_between(p, centre) <= reach for p in road[2])]

        enclosed = []

        def accept(face):
            whole = all(id(road) in big for road in face)
            # Середина круга по составу похожа на разделительную (встречные дуги одного имени).
            if not any(id(road) in big for road in face) or (not whole and build_roads._is_median_face(face)):
                return False
            enclosed.append(whole)
            return True

        faces = build_roads.build_blocks(near, min_area=RING_ISLAND_MIN_M2, max_area=RING_ISLAND_MAX_M2,
                                         kind=AREA_MEDIAN, classes=build_roads.ISLAND_CLASSES, accept=accept)
        lon0, lat0 = centre
        kx = 111_320 * math.cos(math.radians(lat0))
        green_shapes = green_by_ring[index]

        def xy(points):
            local = [((p[0] - lon0) * kx, (p[1] - lat0) * 111_320) for p in points]
            area = sum(local[i - 1][0] * local[i][1] - local[i][0] * local[i - 1][1] for i in range(len(local)))
            return local if area >= 0 else local[::-1]

        ribbons = []
        bus_ids = {id(b) for b in busways}
        for road in list(near) + [b for b in busways if not b[1] & (FLAG_BRIDGE | FLAG_TUNNEL)]:
            width = (busway_width(road) if id(road) in bus_ids else
                     widths.get(id(road)) or road_width_meters(road[0], lanes_of(road[1])))
            box = _box_of(road[2])
            ribbons.append((box, [xy(ring) for ring in surface_pieces(road[2], width + 2 * RING_ISLAND_CLEAR_METERS)
                                  if len(ring) >= 3]))
        for (_kind, _flags, face), middle in zip(faces, enclosed):
            fbox = _box_of(face)
            clips = [ring for box, rings_ in ribbons if _boxes_touch(box, fbox) for ring in rings_]
            for piece in polygon_difference(xy(face), clips):
                if _is_shard(piece):
                    continue
                if (keep or green_shapes) and _has_ground(
                        piece, lambda p: ((p[0] - lon0) * kx, (p[1] - lat0) * 111_320), keep, green_shapes):
                    continue
                out.append(([(lon0 + x / kx, lat0 + y / 111_320) for x, y in _round_nose(_blunt_tips(piece), set())],
                            not middle))
    return out


def _has_ground(piece, local, keep, green):
    """Лежит ли в куске (м, local — перевод точки в те же метры) дерево или часть зелени OSM."""
    if any(_inside(local(p), piece) for p in keep):
        return True
    for shape in green:
        ring = [local(p) for p in shape]
        if any(_inside(p, piece) for p in ring) or any(_inside(p, ring) for p in piece):
            return True
    return False


def _box_of(points):
    return (min(p[0] for p in points), min(p[1] for p in points), max(p[0] for p in points), max(p[1] for p in points))


def _boxes_touch(a, b, pad=0.0002):
    return a[0] - pad <= b[2] and b[0] - pad <= a[2] and a[1] - pad <= b[3] and b[1] - pad <= a[3]


def ring_widths(roads, widths):
    """Ширины лент: кусок, примыкающий к большому кольцу, — по своим полосам,
    а не по самой широкой ленте улицы. Широкая лента улицы (5 полос у
    Руставели) на трёхполосном куске у кольца съедала островки между ним и
    кольцом."""
    rings = build_roads._big_rings(roads)
    if not rings:
        return widths
    big = {id(road) for group, _c, _r in rings for road in group}
    on_ring = {build_roads._node(p) for road in roads if id(road) in big for p in (road[2][0], road[2][-1])}
    out = dict(widths)
    for road in roads:
        if id(road) in big or len(road[2]) < 2 or not lanes_of(road[1]) or id(road) not in widths:
            continue
        if build_roads._node(road[2][0]) in on_ring or build_roads._node(road[2][-1]) in on_ring:
            out[id(road)] = min(widths[id(road)], road_width_meters(road[0], lanes_of(road[1])))
    return out


# Светофоры большого кольца: у каждого подхода свой (въезды, проезды внутри
# круга) — по светофорам OSM, сведённым в RING_LIGHT_GROUP_METERS, значок у
# ближайшей к ним стоп-линии. Лучи из центра узла тут не годятся: из центра
# круга первой попадалась стоп-линия внутреннего проезда, а не въезда.
RING_LIGHT_GROUP_METERS = 15.0
RING_LIGHT_STOP_METERS = 20.0


def ring_lights(signals, stops):
    groups = []
    for spot in signals:
        for group in groups:
            if _metres(spot, group[0]) <= RING_LIGHT_GROUP_METERS:
                group.append(spot)
                break
        else:
            groups.append([spot])
    out = []
    for group in groups:
        mean = (sum(p[0] for p in group) / len(group), sum(p[1] for p in group) / len(group))
        best = None
        cell = (int(mean[0] / _SIGNAL_CELL), int(mean[1] / _SIGNAL_CELL))
        for gx in (cell[0] - 1, cell[0], cell[0] + 1):
            for gy in (cell[1] - 1, cell[1], cell[1] + 1):
                for line in (stops._grid.get((gx, gy), ()) if stops is not None else ()):
                    middle = ((line[0][0] + line[-1][0]) / 2, (line[0][1] + line[-1][1]) / 2)
                    gap = _metres(mean, middle)
                    if gap <= RING_LIGHT_STOP_METERS and (best is None or gap < best[0]):
                        best = (gap, line)
        if best is None:
            out.append(mean)
            continue
        line = best[1]
        end = min((line[0], line[-1]), key=lambda p: _metres(p, mean))
        other = line[-1] if end is line[0] else line[0]
        length = _metres(end, other) or 1.0
        shift = LIGHT_CURB_OFFSET_METERS / length
        out.append((end[0] + (end[0] - other[0]) * shift, end[1] + (end[1] - other[1]) * shift))
    return out


def _metres(a, b):
    kx = 111_320 * math.cos(math.radians(a[1]))
    return math.hypot((a[0] - b[0]) * kx, (a[1] - b[1]) * 111_320)


def off_big_rings(areas, roads):
    """Площади узлов без тех, внутри которых узел большого кольца."""
    big = build_roads.big_ring_roads(roads)
    if not big:
        return list(areas)
    cell = 0.001
    grid = defaultdict(list)
    for road in roads:
        if id(road) in big:
            for p in (road[2][0], road[2][-1]):
                grid[(int(p[0] / cell), int(p[1] / cell))].append(p)
    out = []
    for ring in areas:
        lons, lats = [p[0] for p in ring], [p[1] for p in ring]
        hit = any(_inside(p, ring)
                  for gx in range(int(min(lons) / cell), int(max(lons) / cell) + 1)
                  for gy in range(int(min(lats) / cell), int(max(lats) / cell) + 1)
                  for p in grid.get((gx, gy), ()))
        if not hit:
            out.append(ring)
    return out


def crossing_areas(areas, centres_of):
    """Площади узлов, чей центр рядом с ядром перекрёстка или серединой узла."""
    grid = defaultdict(list)
    for ring in centres_of:
        cx, cy = _box_centre(ring)
        grid[(int(cx / _SIGNAL_CELL), int(cy / _SIGNAL_CELL))].append((cx, cy))
    out = []
    for ring in areas:
        cx, cy = _box_centre(ring)
        kx = 111_320 * math.cos(math.radians(cy))
        cell = (int(cx / _SIGNAL_CELL), int(cy / _SIGNAL_CELL))
        if any(math.hypot((x - cx) * kx, (y - cy) * 111_320) <= CROSSING_AREA_REACH_METERS
               for gx in range(cell[0] - 1, cell[0] + 2) for gy in range(cell[1] - 1, cell[1] + 2)
               for x, y in grid.get((gx, gy), ())):
            out.append(ring)
    return out


def _ring_area(ring):
    kx = 111_320 * math.cos(math.radians(ring[0][1]))
    xy = [(x * kx, y * 111_320) for x, y in ring]
    return abs(sum(a[0] * b[1] - b[0] * a[1] for a, b in zip(xy, xy[1:] + xy[:1]))) / 2


def drop_overlapping_strips(items):
    """Убрать разделительные, чей центр внутри уже оставленной (бо́льшей).

    items — [(вид, флаги, фигура)]; линии (не разделительные) проходят как есть.
    """
    strips = [it for it in items if it[0] == AREA_MEDIAN]
    others = [it for it in items if it[0] != AREA_MEDIAN]
    kept, grid = [], defaultdict(list)
    for item in sorted(strips, key=lambda it: -_ring_area(it[2])):
        ring = item[2]
        cx, cy = _box_centre(ring)
        cell = (int(cx / _SIGNAL_CELL), int(cy / _SIGNAL_CELL))
        covered = any(_inside((cx, cy), other) or _inside(waffle_centre(ring), other)
                      for gx in range(cell[0] - 1, cell[0] + 2)
                      for gy in range(cell[1] - 1, cell[1] + 2)
                      for other in grid.get((gx, gy), ()))
        if covered:
            continue
        kept.append(item)
        grid[cell].append(ring)
    return kept + others


BIG_JUNCTION_M2 = 600.0
# Узел двух разных улиц уже при площади 300 м² достаточно велик, чтобы
# пунктир не шёл через его центр. Порог больших узлов для других слоёв
# не меняется: разворот одной улицы по-прежнему сохраняет полосы.
MARKING_JUNCTION_MIN_M2 = 300.0
STRIP_IN_JUNCTION_SHARE = 0.4


def marking_junction_areas(areas, street_names):
    """Площади пересечений разных улиц, где заканчивается разметка полос."""
    return [ring for ring in areas if _ring_area(ring) >= MARKING_JUNCTION_MIN_M2
            and len(street_names.inside(ring)) >= 2]


def strip_outside_junction(ring, mask):
    """Разделительная проспекта, а не обрывок внутри перекрёстка.

    Выбрасывается, если в узле её центр или больше STRIP_IN_JUNCTION_SHARE её
    площади: обрывок в зоне слияния лент лежал наполовину на площади узла,
    а проверка одного центра его пропускала (метрика medians_on_asphalt).
    """
    if mask.covers(_box_centre(ring)) and mask.covers(waffle_centre(ring)):
        return False
    samples = inside_points(ring, 48)
    share = sum(mask._covers_area(p) for p in samples) / len(samples) if samples else 0.0
    # У порога уточняем: грубая сетка на длинной изогнутой полосе давала
    # 44% вместо 27% и удаляла пригодную разделительную целиком.
    if abs(share - STRIP_IN_JUNCTION_SHARE) <= 0.05:
        samples = inside_points(ring, 96)
        share = sum(mask._covers_area(p) for p in samples) / len(samples) if samples else 0.0
    if share > STRIP_IN_JUNCTION_SHARE:
        return False
    return True


def inside_points(ring, per_side):
    """До per_side² проб в системе координат длинной стороны полосы.

    Сетка по широте/долготе почти не попадает в узкую диагональную полосу:
    оценка перекрытия зависела от её поворота. Вдоль длинной стороны пробы
    покрывают и длину, и ширину при прежнем ограничении количества.
    """
    if len(ring) < 3 or per_side <= 0:
        return []
    lon, lat = ring[0]
    kx = 111_320 * math.cos(math.radians(lat))
    metric = [((p[0] - lon) * kx, (p[1] - lat) * 111_320) for p in ring]
    a, b = max(zip(metric, metric[1:] + metric[:1]), key=lambda pair: math.dist(*pair))
    length = math.dist(a, b)
    if length == 0:
        return []
    ux, uy = (b[0] - a[0]) / length, (b[1] - a[1]) / length
    local = [(x * ux + y * uy, -x * uy + y * ux) for x, y in metric]
    x0, x1 = min(p[0] for p in local), max(p[0] for p in local)
    y0, y1 = min(p[1] for p in local), max(p[1] for p in local)
    out = []
    for i in range(per_side):
        for j in range(per_side):
            p = (x0 + (x1 - x0) * (i + 0.5) / per_side, y0 + (y1 - y0) * (j + 0.5) / per_side)
            if _inside(p, local):
                out.append((lon + (p[0] * ux - p[1] * uy) / kx,
                            lat + (p[0] * uy + p[1] * ux) / 111_320))
    return out


def _simplify_straight(run):
    """Выбросить промежуточные точки уплотнения, лежащие на прямой."""
    if len(run) <= 2:
        return run
    out = [run[0]]
    for prev, here, nxt in zip(run, run[1:], run[2:]):
        cross = (here[0] - prev[0]) * (nxt[1] - here[1]) - (here[1] - prev[1]) * (nxt[0] - here[0])
        if abs(cross) > 1e-14:
            out.append(here)
    out.append(run[-1])
    return out


# Осевая двусторонней дороги. Двусторонняя улица по определению делится на два
# направления, поэтому осевая — не догадка о полосах, а сама суть дороги; у
# Яндекса она есть везде, у нас её не было нигде: пунктир рисовался только на
# односторонних лентах с тегом lanes, а двусторонних — 72 % километров tertiary
# и 95 % жилых улиц Ташкента (замер 28.09.2026). Жилые не размечаем: узкий двор
# с осевой читается проспектом. Сплошная — на дороге с подтверждёнными четырьмя
# полосами и больше: там по ПДД разделяет сплошная; иначе — прерывистая.
CENTRE_MAX_CLASS = 5
CENTRE_MIN_WIDTH_METERS = 6.0
CENTRE_SOLID_WIDTH_METERS = 13.0
CENTRE_DASHED, CENTRE_SOLID, CENTRE_DOUBLE = 1, 2, 3
# Половина расстояния между двумя линиями двойной сплошной 1.3 ПДД (итого 0,40 м).
DOUBLE_SOLID_HALF_METERS = 0.20
# Шаг значков «А» (разметка 1.23.1 ПДД) вдоль выделенной полосы.
BUS_A_SPACING_METERS = 55.0
BUS_A_END_CLEAR_METERS = 22.0
BUS_A_ARROW_CLEAR_METERS = 18.0
BUS_A_PAINT_CLEAR_METERS = 12.0


def _offset_polyline(line, offset_m):
    """Сдвинуть ломаную (lon, lat) вправо по ходу на `offset_m` метров."""
    if len(line) < 2 or abs(offset_m) < 1e-6:
        return list(line)
    origin = line[0]
    sx, sy = 111_320.0 * math.cos(math.radians(origin[1])), 111_320.0
    metric = [((p[0] - origin[0]) * sx, (p[1] - origin[1]) * sy) for p in line]
    out = []
    n = len(metric)
    for i, p in enumerate(metric):
        a, b = metric[max(0, i - 1)], metric[min(n - 1, i + 1)]
        length = math.dist(a, b)
        if length == 0:
            continue
        x = p[0] + (b[1] - a[1]) / length * offset_m
        y = p[1] - (b[0] - a[0]) / length * offset_m
        out.append((origin[0] + x / sx, origin[1] + y / sy))
    return out if len(out) >= 2 else list(line)


def _resolve_lane_set(raw_indices, lane_count, tag_count=0):
    """0-индексы выделенных полос (поддержка -1 = крайняя правая) для `lane_count` полос."""
    if not raw_indices or lane_count < 2:
        return set()
    if tag_count and tag_count != lane_count:
        return set()
    out = set()
    for idx in raw_indices:
        pos = lane_count + idx if idx < 0 else idx
        if 0 <= pos < lane_count:
            out.add(pos)
    return out


def _resolve_divider_set(raw_dividers, lane_count, tag_count=0):
    """Индексы сплошных границ 1..lane_count-1 из change:lanes*."""
    if not raw_dividers or lane_count < 2:
        return set()
    if tag_count and tag_count != lane_count:
        return set()
    return {d for d in raw_dividers if 1 <= d < lane_count}


def marked_lanes(code, flags, width):
    """Сколько полос по ходу размечено линиями на ленте; 0 — линий полос нет.

    Одно правило для линий полос (`_markings`) и для ряда стрелок
    (`OverlapIndex.carriageway` → `lane_arrows`): раньше линии делили ленту по
    тегу lanes, а стрелки — по числу записей turn:lanes, и стрелки ложились на
    линии (снимок владельца 23.10.2026). У односторонней ленты — все её
    полосы; у двусторонней — полосы одной (правой) половины, и только когда
    по сторонам осевой есть линии (чётное подтверждённое lanes ≥ 4).
    """
    return lane_split(code, flags, width)[0]


def lane_split(code, flags, width):
    """(размечено полос, по ширине?) — `marked_lanes` и признак, что число
    выведено из нарисованной ширины (тега нет — `guessed_lanes`, тег не
    помещается — `fitted_lanes`), а не взято из данных о полосах. По такому
    числу ряд стрелок не делится (`li`/`ln` — номера полос из turn:lanes)."""
    if flags & FLAG_UNPAVED:
        return 0, False
    lanes = lanes_of(flags)
    tagged = flags & (FLAG_LANES_TAGGED | FLAG_LANES_INFERRED) and 2 <= lanes <= MAX_MARKED_LANES
    if not tagged:
        guessed = guessed_lanes(code, flags, width)
        return guessed, bool(guessed)
    if width / lanes < MIN_MARKED_LANE_METERS:
        fitted = fitted_lanes(code, flags, width)
        return fitted, bool(fitted)
    if flags & FLAG_ONEWAY:
        return lanes, False
    if code <= CENTRE_MAX_CLASS and width >= CENTRE_MIN_WIDTH_METERS and lanes >= 4 and lanes % 2 == 0:
        return lanes // 2, False
    return 0, False


# Тег lanes не помещается в нарисованную ленту (Шарафа Рашидова: 5 полос в
# 8,6 м, Юзработ: 4 в 6,5 м — 1,6–1,7 м на полосу). Раньше такая лента не
# размечалась вовсе, и проспект шёл «то с линиями, то без» (40C: 11,5 %
# длины проспектов Ташкента без линий). Теперь — по ширине: полосы не уже
# FIT_LANE_METERS (нижняя граница городской полосы по ШНК 2.07.01, 3,0–3,75 м),
# две и больше; лента уже двух таких полос не размечается. Только
# односторонняя лента: у двусторонней остаётся осевая.
FIT_LANE_METERS = 3.0


def fitted_lanes(code, flags, width):
    """Полос по нарисованной ширине у ленты, куда тег lanes не помещается; 0 — не размечаем."""
    if not flags & FLAG_ONEWAY or flags & FLAG_TUNNEL:
        return 0
    count = min(MAX_MARKED_LANES, int(width / FIT_LANE_METERS))
    return count if count >= 2 else 0


# Проспект без данных о полосах (ни тега, ни угадки по соседям) — Амира
# Темура, Мустакиллик: ни одной линии, а у соседней Навои пять (аудит 28.G,
# №9). Яндекс размечает все многополосные. Делим НАРИСОВАННУЮ ленту на полосы
# не уже GUESS_LANE_METERS — только у односторонней ленты проспекта и выше
# (не у съезда): двусторонней хватает осевой, а у младших классов ширина —
# догадка по классу, и линии на ней были бы выдумкой.
GUESS_MAX_CLASS = 3
GUESS_LANE_METERS = 3.25


def guessed_lanes(code, flags, width):
    """Полос по ширине нарисованной ленты, когда данных нет; 0 — не размечаем."""
    if code > GUESS_MAX_CLASS or not flags & FLAG_ONEWAY or flags & (FLAG_LINK | FLAG_TUNNEL):
        return 0
    count = min(MAX_MARKED_LANES, int(width / GUESS_LANE_METERS))
    return count if count >= 2 else 0


# Полоса уже этого на карте — не полоса. Лента, сжатая под разделительную
# (fit_carriageways до 3,5 м), с пятью полосами по тегу давала линии через
# 0,9 м — штриховку, и стрелки в метр шириной (Ислама Каримова, 23.10.2026).
# Такую ленту не размечаем и ряд стрелок на неё не ставим.
MIN_MARKED_LANE_METERS = 2.2


# Лента под рядом стрелок: идёт вдоль хода (cos угла ≥ 0,82 — до 35°), и ряд
# лежит на её полотне с запасом на посадку точки.
CARRIAGEWAY_COS = math.cos(math.radians(35))
CARRIAGEWAY_SLACK_METERS = 1.5


# Чужая лента под стрелкой: параллельная ось дальше этого от своей — другая
# лента, ближе — продолжение своей.
CROWD_PARALLEL_COS = math.cos(math.radians(20))
CROWD_SAME_AXIS_METERS = 1.0


def _segment_m(p, a, b, kx):
    """Расстояние от точки до отрезка, м (kx — метров в градусе долготы)."""
    ax, ay = (a[0] - p[0]) * kx, (a[1] - p[1]) * 111_320
    bx, by = (b[0] - p[0]) * kx, (b[1] - p[1]) * 111_320
    dx, dy = bx - ax, by - ay
    length = dx * dx + dy * dy
    t = 0.0 if length == 0 else max(0.0, min(1.0, -(ax * dx + ay * dy) / length))
    return math.hypot(ax + t * dx, ay + t * dy)


# Ось ленты под рядом стрелок — хордой на столько метров назад и вперёд.
AXIS_CHORD_METERS = 8.0


def _walk_along(points, index, t, metres):
    """Точка ломаной в metres от точки (отрезок index, доля t): вперёд (>0) или назад."""
    a, b = points[index], points[index + 1]
    here = (a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t)
    kx = 111_320 * math.cos(math.radians(here[1]))
    step = 1 if metres > 0 else -1
    left = abs(metres)
    j = index + 1 if step > 0 else index
    while 0 <= j < len(points):
        nxt = points[j]
        d = math.hypot((nxt[0] - here[0]) * kx, (nxt[1] - here[1]) * 111_320)
        if d >= left and d > 0:
            f = left / d
            return (here[0] + (nxt[0] - here[0]) * f, here[1] + (nxt[1] - here[1]) * f)
        left -= d
        here = nxt
        j += step
    return here


# Запас под настилом верхнего яруса: ограждение шире полотна на пару пикселей.
UNDER_DECK_MARGIN_METERS = 1.5
# Разметка проезжей ближе этого к кромке коридора тоже снимается.
BUS_CLEAR_METERS = 0.3


class OverlapIndex:
    """Оси лент по клеткам: лежит ли точка разметки на ЧУЖОЙ ленте того же уровня."""

    CELL = 0.0006   # ~60 м
    MARGIN_METERS = 0.3

    def __init__(self, roads, widths=None, road_meta=None):
        widths = widths or {}
        road_meta = road_meta or {}
        self._grid = defaultdict(list)
        # Концы лент: продолжение той же ленты и перекрёсток сходятся с нашей
        # в общей точке — это не «чужая лента поверх», у узла разметку и так
        # режет его площадь.
        #
        # Но только продолжение (в точке сходятся ДВА конца). Где концов три и
        # больше, это узел, и съезд, вливающийся в проспект под малым углом,
        # клал свой пунктир поверх его полос паутиной (41.290, 69.301;
        # 05.10.2026). Там разметку младшей ленты режет старшая — не наоборот,
        # иначе дырка была бы в пунктире проспекта.
        self._ends = {}
        self._rank = {}
        self._bus = {}
        degree = defaultdict(int)
        for road in roads:
            if len(road[2]) >= 2:
                ends = {(round(p[0], 6), round(p[1], 6)) for p in (road[2][0], road[2][-1])}
                self._ends[id(road)] = ends
                for end in ends:
                    degree[end] += 1
                width = widths.get(id(road)) or road_width_meters(road[0], lanes_of(road[1]))
                self._rank[id(road)] = (road[0], -width)
        self._junction_ends = {end for end, count in degree.items() if count >= 3}
        # Стык ровно двух размеченных кусков — продолжение ленты: там линии
        # другого числа полос сходятся к соседу (LANE_SHIFT_TAPER_METERS,
        # то же правило, что continuation в _markings).
        marked_degree = defaultdict(int)
        for road in roads:
            if road[0] <= 7 and len(road[2]) >= 2 and not road[1] & (FLAG_TUNNEL | FLAG_UNPAVED) \
                    and marking_offsets(road, widths, road_meta)[0]:
                for end in {(round(p[0], 6), round(p[1], 6)) for p in (road[2][0], road[2][-1])}:
                    marked_degree[end] += 1
        self._joint_ends = {end for end, count in marked_degree.items() if count == 2}
        for road in roads:
            code, flags, points = road[0], road[1], road[2]
            if code > 7 or len(points) < 2:
                continue
            half = (widths.get(id(road)) or road_width_meters(code, lanes_of(flags))) / 2.0
            level = flags & LEVEL_BITS
            pad = (half + 2.0) / 111_320
            key = id(road)
            meta = road_meta.get(key) or {}
            asym = None
            if (not flags & (FLAG_ONEWAY | FLAG_TUNNEL | FLAG_UNPAVED)
                    and "fwd" in meta and "bwd" in meta):
                fwd, bwd = meta["fwd"], meta["bwd"]
                total = fwd + bwd
                if total >= 2 and (2.0 * half) / total >= MIN_MARKED_LANE_METERS:
                    asym = (fwd, bwd)
            marked = lane_split(code, flags, 2.0 * half) if code <= 7 and not flags & FLAG_TUNNEL else (0, False)
            for index, (a, b) in enumerate(zip(points, points[1:])):
                x0, x1 = sorted((a[0], b[0]))
                y0, y1 = sorted((a[1], b[1]))
                # Один кортеж на отрезок, в клетки — ссылка на него: копия на
                # каждую клетку держала страну в 30 ГБ (07.10.2026). Ломаная —
                # тоже ссылкой: по ней carriageway берёт ось ленты хордой.
                entry = (key, level, a, b, half, bool(flags & FLAG_ONEWAY), marked, points, index, asym)
                for gx in range(int((x0 - pad * 1.4) / self.CELL), int((x1 + pad * 1.4) / self.CELL) + 1):
                    for gy in range(int((y0 - pad) / self.CELL), int((y1 + pad) / self.CELL) + 1):
                        self._grid[(gx, gy)].append(entry)

    def add_busways(self, busways):
        """Ленты автобусного коридора. Сами в разметку проезжих не входят: только
        режут её (`foreign(..., bus=True)`) и стрелки (`crowded`)."""
        self._bus = defaultdict(list)
        for road in busways:
            points = road[2]
            half = busway_width(road) / 2.0
            level = road[1] & LEVEL_BITS
            pad = (half + BUS_CLEAR_METERS) / 111_320
            for a, b in zip(points, points[1:]):
                entry = (level, a, b, half)
                for gx in range(int((min(a[0], b[0]) - pad * 1.4) / self.CELL),
                                int((max(a[0], b[0]) + pad * 1.4) / self.CELL) + 1):
                    for gy in range(int((min(a[1], b[1]) - pad) / self.CELL),
                                    int((max(a[1], b[1]) + pad) / self.CELL) + 1):
                        self._bus[(gx, gy)].append(entry)

    def on_busway(self, point, level=0, clear=BUS_CLEAR_METERS):
        """Точка на ленте коридора того же уровня (с запасом clear за кромкой)."""
        if not self._bus:
            return False
        kx = 111_320 * math.cos(math.radians(point[1]))
        for lvl, a, b, half in self._bus.get((int(point[0] / self.CELL), int(point[1] / self.CELL)), ()):
            if lvl == level and _segment_m(point, a, b, kx) < half + clear:
                return True
        return False

    def foreign(self, point, road, bus=False):
        level = road[1] & LEVEL_BITS
        if bus and self.on_busway(point, level):
            return True
        own_ends = self._ends.get(id(road), set())
        own_rank = self._rank.get(id(road))
        kx = 111_320 * math.cos(math.radians(point[1]))
        for key, lvl, a, b, half, _oneway, _marked, _points, _index, _asym in self._grid.get(
                (int(point[0] / self.CELL), int(point[1] / self.CELL)), ()):
            if key == id(road) or lvl != level:
                continue
            shared = own_ends & self._ends.get(key, set())
            if shared and not (shared & self._junction_ends and self._rank.get(key) < own_rank):
                continue
            ax, ay = (a[0] - point[0]) * kx, (a[1] - point[1]) * 111_320
            bx, by = (b[0] - point[0]) * kx, (b[1] - point[1]) * 111_320
            dx, dy = bx - ax, by - ay
            length = dx * dx + dy * dy
            t = 0.0 if length == 0 else max(0.0, min(1.0, -(ax * dx + ay * dy) / length))
            if math.hypot(ax + t * dx, ay + t * dy) < half - self.MARGIN_METERS:
                return True
        return False

    def under_deck(self, point):
        """Точка под настилом верхнего яруса (с запасом на его ограждение)."""
        kx = 111_320 * math.cos(math.radians(point[1]))
        for _key, lvl, a, b, half, _oneway, _marked, _points, _index, _asym in self._grid.get(
                (int(point[0] / self.CELL), int(point[1] / self.CELL)), ()):
            if lvl != UPPER_DECK:
                continue
            ax, ay = (a[0] - point[0]) * kx, (a[1] - point[1]) * 111_320
            bx, by = (b[0] - point[0]) * kx, (b[1] - point[1]) * 111_320
            dx, dy = bx - ax, by - ay
            length = dx * dx + dy * dy
            t = 0.0 if length == 0 else max(0.0, min(1.0, -(ax * dx + ay * dy) / length))
            if math.hypot(ax + t * dx, ay + t * dy) < half + UNDER_DECK_MARGIN_METERS:
                return True
        return False

    def carriageway(self, point, bearing):
        """(точка на оси, ширина нарисованной ленты, односторонняя?, размечено полос, азимут оси по ходу,
        число выведено?, вне сужения у стыка?[, (ширина_направления, сдвиг_центра)]) под точкой или None.

        Размечено полос — `marked_lanes` ленты: сколько полос между линиями
        разметки, 0 — линий нет; по ширине — `lane_split`.

        Лента — ближайшая наземная, идущая по ходу `bearing` (односторонняя —
        в ту же сторону, двусторонняя — вдоль), и точка лежит на её полотне.
        Ширина — та, которой лента НАРИСОВАНА (ширина цепочки и сужение под
        разделительную), а не записанная в OSM: по записанной ряд стрелок
        выходил шире асфальта (Нурафшон, снимок CarPlay 13.10.2026).
        """
        kx = 111_320 * math.cos(math.radians(point[1]))
        fx, fy = math.sin(math.radians(bearing)), math.cos(math.radians(bearing))
        best = None
        for _key, level, a, b, half, oneway, marked, points, index, asym in self._grid.get(
                (int(point[0] / self.CELL), int(point[1] / self.CELL)), ()):
            if level:
                continue
            ax, ay = (a[0] - point[0]) * kx, (a[1] - point[1]) * 111_320
            bx, by = (b[0] - point[0]) * kx, (b[1] - point[1]) * 111_320
            dx, dy = bx - ax, by - ay
            length = math.hypot(dx, dy)
            if length == 0:
                continue
            cos = (dx * fx + dy * fy) / length
            if (cos if oneway else abs(cos)) < CARRIAGEWAY_COS:
                continue
            t = max(0.0, min(1.0, -(ax * dx + ay * dy) / (length * length)))
            px, py = ax + t * dx, ay + t * dy
            lateral = math.hypot(px, py)
            if lateral > half + CARRIAGEWAY_SLACK_METERS:
                continue
            if best is None or lateral < best[0]:
                # Ось ленты по ходу — хордой ±AXIS_CHORD_METERS по ломаной, а не
                # одним отрезком: на изломе оси (вершина под рядом) направление
                # отрезка скачет, и ряд встал бы повёрнутым к пунктиру.
                # У двусторонней отрезок может идти навстречу.
                sign = 1.0 if cos >= 0 else -1.0
                back = _walk_along(points, index, t, -AXIS_CHORD_METERS)
                ahead = _walk_along(points, index, t, AXIS_CHORD_METERS)
                cx, cy = (ahead[0] - back[0]) * kx, (ahead[1] - back[1]) * 111_320
                if cx == 0 and cy == 0:
                    cx, cy = dx, dy
                axis = math.degrees(math.atan2(sign * cx, sign * cy)) % 360
                dir_marked, dir_fitted, dir_geom = marked[0], marked[1], None
                if asym is not None:
                    fwd, bwd = asym
                    total = fwd + bwd
                    full_w = 2.0 * half
                    lane_w = full_w / total
                    if sign >= 0:
                        # Вперёд: правые fwd полос, центр относительно оси = (bwd + fwd/2 - total/2) * lane_w = bwd/2 * lane_w
                        dir_marked = fwd
                        dir_fitted = False
                        dir_geom = (fwd * lane_w, (bwd / 2.0) * lane_w)
                    else:
                        # Назад: с точки зрения водителя назад его правые полосы — это левые bwd полосы дороги!
                        dir_marked = bwd
                        dir_fitted = False
                        dir_geom = (bwd * lane_w, (fwd / 2.0) * lane_w)
                best = (lateral, (point[0] + px / kx, point[1] + py / 111_320), 2.0 * half, oneway, dir_marked,
                        axis, dir_fitted, dir_geom, (points, index, t))
        if best is None:
            return None
        points, index, t = best[-1]
        clear = self._clear_of_joints(points, index, t)
        dir_geom = best[7]
        if dir_geom is not None:
            return best[1:7] + (clear, dir_geom)
        return best[1:7] + (clear,)

    def _clear_of_joints(self, points, index, t):
        """Дальше ли точка ленты, чем LANE_SHIFT_TAPER_METERS, от её концов-стыков:
        ближе линии полос сходятся к соседу, и деление ленты там не своё."""
        kx = 111_320 * math.cos(math.radians(points[0][1]))
        lengths = [math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320) for a, b in zip(points, points[1:])]
        before = sum(lengths[:index]) + lengths[index] * t
        after = sum(lengths) - before
        for end, gap in ((points[0], before), (points[-1], after)):
            if gap < LANE_SHIFT_TAPER_METERS and (round(end[0], 6), round(end[1], 6)) in self._joint_ends:
                return False
        return True

    def crowded(self, point, axis, bearing):
        """Лежит ли точка на чужой наземной ленте — не на продолжении своей.

        `axis` — точка на оси своей ленты под рядом стрелок. Продолжение той
        же ленты (соседний кусок цепочки) проходит через неё же и параллельно —
        это не чужая лента. Чужая — встречная, сходящаяся у узла (две ленты
        Нурафшон-айланма накрывали друг друга, и стрелки одной лежали на
        линиях другой) или поперечная улица у устья.
        """
        # Ряд стрелок проезжей не встаёт на коридор (центр стрелки на его ленте).
        if self.on_busway(point, clear=0.0):
            return True
        kx = 111_320 * math.cos(math.radians(point[1]))
        fx, fy = math.sin(math.radians(bearing)), math.cos(math.radians(bearing))
        for _key, level, a, b, half, _oneway, _marked, _points, _index, _asym in self._grid.get(
                (int(point[0] / self.CELL), int(point[1] / self.CELL)), ()):
            if level:
                continue
            if _segment_m(point, a, b, kx) > half - self.MARGIN_METERS:
                continue
            dx, dy = (b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320
            length = math.hypot(dx, dy)
            if length == 0:
                continue
            parallel = abs(dx * fx + dy * fy) / length >= CROWD_PARALLEL_COS
            if parallel and _segment_m(axis, a, b, kx) <= CROWD_SAME_AXIS_METERS:
                continue
            return True
        return False

    def clip(self, line, road, step_meters=MARKING_CLIP_STEP_METERS):
        """Куски линии вне чужих лент; короче MARKING_MIN_METERS — выбрасываются."""
        if len(line) < 2:
            return []
        kx = 111_320 * math.cos(math.radians(line[0][1]))
        dense = [line[0]]
        for a, b in zip(line, line[1:]):
            length = math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320)
            parts = max(1, int(length / step_meters))
            dense.extend((a[0] + (b[0] - a[0]) * i / parts, a[1] + (b[1] - a[1]) * i / parts)
                         for i in range(1, parts + 1))
        # Разметка нижнего моста под верхним ярусом стирается: в стиле ярус
        # лежит выше настила, но разметка всех мостов — одним слоем над ними.
        lower = road[1] & LEVEL_BITS == FLAG_BRIDGE
        flags = [self.foreign(p, road, bus=True) or (lower and self.under_deck(p)) for p in dense]
        if not any(flags):
            return [line]
        runs, current = [], []
        for point, bad in zip(dense, flags):
            if bad:
                runs.append(current)
                current = []
            else:
                current.append(point)
        runs.append(current)
        out = []
        for run in runs:
            if len(run) < 2:
                continue
            length = sum(math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320) for a, b in zip(run, run[1:]))
            if length >= MARKING_MIN_METERS:
                out.append(_simplify_straight(run))
        return out


def _marking_specs(road, widths=None, road_meta=None):
    """[(смещение вправо, м; осевая: 0 / CENTRE_*; всегда сплошная?; двойная сплошная?)] и ширина."""
    code, flags = road[0], road[1]
    width = (widths.get(id(road)) if widths else None) or road_width_meters(code, lanes_of(flags))
    if flags & FLAG_UNPAVED:
        return [], width
    lanes = lanes_of(flags)
    confirmed = bool(flags & FLAG_LANES_TAGGED and 2 <= lanes <= MAX_MARKED_LANES)
    meta = (road_meta or {}).get(id(road)) or {}
    specs = []
    marked = marked_lanes(code, flags, width)
    if flags & FLAG_ONEWAY:
        if marked:
            bus_set = _resolve_lane_set(meta.get("bus_fwd"), marked, meta.get("bus_fwd_n", 0))
            solid_set = _resolve_divider_set(meta.get("solid_fwd"), marked, meta.get("solid_fwd_n", 0))
            for lane in range(1, marked):
                always_solid = (lane in solid_set) or (((lane - 1) in bus_set) != (lane in bus_set))
                specs.append((width * (lane / marked - 0.5), 0, always_solid, False))
    elif (code <= CENTRE_MAX_CLASS and width >= CENTRE_MIN_WIDTH_METERS) or meta.get("hand"):
        # meta["hand"] — полосы заданы модератором (lane_layout): разметка
        # рисуется и там, где автоматика её бы не стала (двор, узкая улица).
        has_asym = ("fwd" in meta and "bwd" in meta
                    and (meta["fwd"] + meta["bwd"]) >= 2
                    and width / (meta["fwd"] + meta["bwd"]) >= MIN_MARKED_LANE_METERS)
        if has_asym:
            fwd, bwd = meta["fwd"], meta["bwd"]
            total = fwd + bwd
            c_off = width * (bwd / total - 0.5)
            wide = total >= 4 and width >= CENTRE_SOLID_WIDTH_METERS
            centre = CENTRE_SOLID if wide else CENTRE_DASHED
            # Осевая от руки: сплошная, прерывистая, двойная или никакой.
            hand_centre = meta.get("centre")
            if hand_centre == "double":
                centre, wide = CENTRE_SOLID, True
            elif hand_centre == "solid":
                centre, wide = CENTRE_SOLID, False
            elif hand_centre == "dashed":
                centre, wide = CENTRE_DASHED, False
            if hand_centre != "none":
                specs.append((c_off, centre, False, wide))
            bus_f = _resolve_lane_set(meta.get("bus_fwd"), fwd, meta.get("bus_fwd_n", 0))
            bus_b = _resolve_lane_set(meta.get("bus_bwd"), bwd, meta.get("bus_bwd_n", 0))
            solid_f = _resolve_divider_set(meta.get("solid_fwd"), fwd, meta.get("solid_fwd_n", 0))
            solid_b = _resolve_divider_set(meta.get("solid_bwd"), bwd, meta.get("solid_bwd_n", 0))
            # Встречная половина (слева от осевой): индекс bi=0 — ближе к осевой, bi=bwd-1 — у левой кромки.
            for bi in range(1, bwd):
                pos = bwd - bi
                always_solid = (bi in solid_b) or (((bi - 1) in bus_b) != (bi in bus_b))
                specs.append((width * (pos / total - 0.5), 0, always_solid, False))
            # Попутная половина (справа от осевой): индекс fi=0 — у осевой, fi=fwd-1 — у правой кромки.
            for fi in range(1, fwd):
                pos = bwd + fi
                always_solid = (fi in solid_f) or (((fi - 1) in bus_f) != (fi in bus_f))
                specs.append((width * (pos / total - 0.5), 0, always_solid, False))
        else:
            wide = confirmed and lanes >= 4 and width >= CENTRE_SOLID_WIDTH_METERS
            centre = CENTRE_SOLID if wide else CENTRE_DASHED
            specs.append((0.0, centre, False, wide))
            if marked:
                bus_f = _resolve_lane_set(meta.get("bus_fwd"), marked, meta.get("bus_fwd_n", 0))
                bus_b = _resolve_lane_set(meta.get("bus_bwd"), marked, meta.get("bus_bwd_n", 0))
                solid_f = _resolve_divider_set(meta.get("solid_fwd"), marked, meta.get("solid_fwd_n", 0))
                solid_b = _resolve_divider_set(meta.get("solid_bwd"), marked, meta.get("solid_bwd_n", 0))
                total = 2 * marked
                for bi in range(1, marked):
                    pos = marked - bi
                    always_solid = (bi in solid_b) or (((bi - 1) in bus_b) != (bi in bus_b))
                    specs.append((width * (pos / total - 0.5), 0, always_solid, False))
                for fi in range(1, marked):
                    pos = marked + fi
                    always_solid = (fi in solid_f) or (((fi - 1) in bus_f) != (fi in bus_f))
                    specs.append((width * (pos / total - 0.5), 0, always_solid, False))
    return specs, width


def marking_offsets(road, widths=None, road_meta=None):
    """[(смещение от оси вправо по ходу, м; осевая: 0 / CENTRE_*)] линий ленты и её ширина."""
    specs, width = _marking_specs(road, widths, road_meta)
    return [(off, centre) for off, centre, _solid, _double in specs], width


# Стык двух кусков одной ленты с разным числом полос (Навои: 4 → 5 полос при
# одной ширине цепочки): линии каждого куска делят ленту по-своему и рвались
# на стыке ступенькой вбок. Теперь переход — плавный и целиком на ДЛИННОМ из
# двух кусков: его линии на этой длине сходятся к линиям соседа, а короткий
# кусок (обычно подход к перекрёстку с рядом стрелок) держит своё деление —
# стрелки остаются посередине своих полос. Лишняя линия широкого куска
# просто начинается у стыка, как настоящая новая полоса.
LANE_SHIFT_TAPER_METERS = 30.0
LANE_SHIFT_STEP_METERS = 3.0
LANE_SHIFT_MAX_TURN_DEGREES = 25.0
LANE_SHIFT_MIN_METERS = 0.05


def joint_offsets(ours, theirs):
    """Куда у стыка сходится каждая из наших линий: к ближайшей линии соседа."""
    if not theirs:
        return [None] * len(ours)
    return [min(theirs, key=lambda other: (abs(other - o), other)) for o in ours]


def _polyline_m(points):
    kx = 111_320 * math.cos(math.radians(points[0][1]))
    return sum(math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320) for a, b in zip(points, points[1:]))


def _markings(roads, widths=None, mask=None, overlap=None, road_meta=None, emit_double=False):
    """(линия, осевая: 0 / CENTRE_DASHED / CENTRE_SOLID / CENTRE_DOUBLE) вне перекрёстков.

    Вход — сеть ПОСЛЕ generalise: общие узлы уже стали концами сегментов.
    Считаем только концы, не заводим второй индекс всех вершин страны.
    Мосты и тоннели не смешиваются с наземными перекрёстками.
    """
    road_meta = road_meta or {}

    def key(point, flags):
        return (round(point[0], 6), round(point[1], 6),
                flags & LEVEL_BITS)

    # Узел: [степень, ширина самой широкой, имена улиц tertiary+, самая широкая не кольца].
    nodes = defaultdict(lambda: [0, 0.0, set(), 0.0])
    big_ring = build_roads.big_ring_roads(roads)
    for road in roads:
        code, flags, points = road[0], road[1], road[2]
        if len(points) < 2 or code > 7:
            continue
        # Ширина, которой лента нарисована: по ней строится и площадь узла.
        # По тегу (уже нарисованной) разметка не доходила до края узла с
        # запасом и заходила в него (dashes_in_junction 18 → 31, 23.10.2026).
        width = (widths.get(id(road)) if widths else None) or road_width_meters(code, lanes_of(flags))
        name = (road[3] if len(road) > 3 else "") or ""
        for p in (points[0], points[-1]):
            node = nodes[key(p, flags)]
            node[0] += 1
            node[1] = max(node[1], width)
            if id(road) not in big_ring:
                node[3] = max(node[3], width)
            if code <= MARKING_BREAK_MAX_CLASS:
                node[2].add(name or id(road))

    def trim(points, distance):
        result = list(points)
        while len(result) > 1 and distance > 0:
            a, b = result[:2]
            length = math.dist(a, b)
            if length > distance:
                t = distance / length
                result[0] = (a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t)
                break
            distance -= length
            result.pop(0)
        return result

    # Сборка передаёт свой индекс: второй такой же по всей стране — гигабайты.
    overlap = overlap or OverlapIndex(roads, widths, road_meta)
    lines_of = {}
    ends_at = defaultdict(list)
    for road in roads:
        code, flags, points = road[0], road[1], road[2]
        if code > 7 or len(points) < 2 or flags & (FLAG_TUNNEL | FLAG_UNPAVED):
            continue
        lines_of[id(road)] = _marking_specs(road, widths, road_meta)
        if lines_of[id(road)][0]:
            ends_at[key(points[0], flags)].append((road, True))
            ends_at[key(points[-1], flags)].append((road, False))

    def heading(a, b):
        kx = math.cos(math.radians(a[1]))
        return math.degrees(math.atan2((b[0] - a[0]) * kx, b[1] - a[1])) % 360

    def continuation(road, at_start):
        """(смещения соседа в НАШЕЙ системе) — продолжение ленты в этом конце или None."""
        points, flags = road[2], road[1]
        node = points[0] if at_start else points[-1]
        # Наш ход у стыка — «из узла внутрь нас» для начала, «в узел» для конца.
        ours = heading(points[0], points[1]) if at_start else heading(points[-2], points[-1])
        best = None
        here = ends_at.get(key(node, flags), ())
        # Только продолжение: в узле ровно два конца размеченных лент. Развилка
        # (лента делится на две) — не смена числа полос, а два направления:
        # сводить линии к одной из ветвей значило бы увести их с подхода, где
        # стоят стрелки (Самарканд Дарвоза, 23.10.2026).
        if len(here) != 2:
            return None
        for other, other_start in here:
            if other is road:
                continue
            if flags & FLAG_ONEWAY and other_start == at_start:
                continue            # односторонние ленты стыкуются конец к началу
            pts = other[2]
            theirs = heading(pts[0], pts[1]) if other_start else heading(pts[-2], pts[-1])
            # Тот же ход, если стык «конец → начало»; встречный, если концы одноимённые.
            same = other_start != at_start
            turn = abs((theirs - ours + (0 if same else 180) + 180) % 360 - 180)
            if turn > LANE_SHIFT_MAX_TURN_DEGREES:
                continue
            if best is None or turn < best[0]:
                best = (turn, other, same)
        if best is None:
            return None
        other = best[1]
        # Переход — на длинном куске ИЛИ на участке с явным placement=transition.
        is_transition = bool((road_meta.get(id(road)) or {}).get("transition"))
        other_transition = bool((road_meta.get(id(other)) or {}).get("transition"))
        mine, theirs_len = _polyline_m(points), _polyline_m(other[2])
        if other_transition and not is_transition:
            return None
        if not is_transition and (mine, tuple(points[0])) <= (theirs_len, tuple(other[2][0])):
            return None
        offsets = [o for o, _c, _s, _d in lines_of[id(other)][0]]
        return offsets if best[2] else [-o for o in offsets]

    for road in roads:
        code, flags, points = road[0], road[1], road[2]
        # В тоннеле и на грунтовке разметку не рисуем.
        if code > 7 or len(points) < 2 or flags & (FLAG_TUNNEL | FLAG_UNPAVED):
            continue
        specs, width = lines_of[id(road)]
        if not specs:
            continue
        origin = points[0]
        sx, sy = 111_320 * math.cos(math.radians(origin[1])), 111_320
        metric = [((p[0] - origin[0]) * sx, (p[1] - origin[1]) * sy) for p in points]
        at_crossing = []
        for endpoint in (points[0], points[-1]):
            degree, node_width, streets, _other = nodes[key(endpoint, flags)]
            crossing = degree >= 3 and len(streets) >= 2
            at_crossing.append(crossing)
            # Кольцо большой площади у узла не обрезается здесь: ниже его
            # разметка прерывается только у примыкания, на полуширину въезда
            # (RING_CUT_MARGIN_METERS). Куски между примыканиями короткие, и с
            # запасом по самой широкой ленте узла разметки по кругу не было.
            if id(road) in big_ring:
                cut = 0.0
            else:
                cut = node_width / 2 + JUNCTION_MARKING_MARGIN
            metric = trim(metric, cut if crossing else 0)
            metric.reverse()
        if len(metric) < 2:
            continue
        joints = []
        for at_start, crossing in ((True, at_crossing[0]), (False, at_crossing[1])):
            theirs = None if crossing else continuation(road, at_start)
            if theirs is None:
                joints.append(None)
                continue
            lane_ours = [o for o, c, _s, _d in specs if not c]
            centre_ours = [o for o, c, _s, _d in specs if c]
            lane_theirs = [o for o in theirs if abs(o) > 1e-9] if centre_ours else theirs
            meet = dict(zip(lane_ours, joint_offsets(lane_ours, lane_theirs)))
            centre_target = min(theirs, key=lambda x: abs(x - centre_ours[0])) if (centre_ours and theirs) else 0.0
            targets = [centre_target if c else meet.get(o) for o, c, _s, _d in specs]
            joints.append(targets if any(t is not None and abs(t - o) > LANE_SHIFT_MIN_METERS
                                         for t, (o, _c, _s, _d) in zip(targets, specs)) else None)
        total = sum(math.dist(a, b) for a, b in zip(metric, metric[1:]))
        reach = min(LANE_SHIFT_TAPER_METERS, total / 2 if all(joints) else total)
        if any(joints) and reach > 0:
            metric = _densify_ends(metric, reach if joints[0] else 0.0, reach if joints[1] else 0.0,
                                   LANE_SHIFT_STEP_METERS)
        travelled = [0.0]
        for a, b in zip(metric, metric[1:]):
            travelled.append(travelled[-1] + math.dist(a, b))
        total = travelled[-1]
        for index, (offset, centre, always_solid, is_double) in enumerate(specs):
            line = []
            for i, p in enumerate(metric):
                a, b = metric[max(0, i - 1)], metric[min(len(metric) - 1, i + 1)]
                length = math.dist(a, b)
                if length == 0:
                    continue
                here = offset
                for joint, distance in ((joints[0], travelled[i]), (joints[1], total - travelled[i])):
                    if joint and joint[index] is not None and reach > 0 and distance < reach:
                        f = 1.0 - distance / reach
                        here += (joint[index] - offset) * f * f * (3.0 - 2.0 * f)
                x, y = p[0] - (b[1] - a[1]) / length * here, p[1] + (b[0] - a[0]) / length * here
                line.append((origin[0] + x / sx, origin[1] + y / sy))
            if len(line) < 2:
                continue
            if always_solid and not centre:
                parts = [(line, True)]
            else:
                ends = ((False, at_crossing[1]) if flags & FLAG_ONEWAY and not centre
                        else (at_crossing[0], at_crossing[1]) if centre
                        else (False, False))
                parts = split_approaches(line, ends)
            for part, solid in parts:
                if centre:
                    if is_double and emit_double:
                        kind = CENTRE_DOUBLE
                    else:
                        kind = CENTRE_SOLID if solid else centre
                else:
                    kind = 0
                if mask is not None and not flags & (FLAG_BRIDGE | FLAG_TUNNEL):
                    pieces = mask.clip(part)
                else:
                    pieces = [part]
                on_bridge = (2 if flags & UPPER_DECK == UPPER_DECK else 1) if flags & FLAG_BRIDGE else 0
                if id(road) in big_ring:
                    cuts = [(end, nodes[key(end, flags)][3] / 2.0 + RING_CUT_MARGIN_METERS)
                            for end in (points[0], points[-1]) if nodes[key(end, flags)][0] >= 3]
                    level = flags & LEVEL_BITS

                    def at_mouth(p, _heading):
                        return (any(_metres(p, end) < radius for end, radius in cuts)
                                or overlap.on_busway(p, level))

                    for piece in pieces:
                        for clean in _kept_runs(piece, at_mouth):
                            yield clean, kind, solid, on_bridge
                    continue
                for piece in pieces:
                    for clean in overlap.clip(piece, road):
                        yield clean, kind, solid, on_bridge


def bus_lane_symbols(roads, widths=None, road_meta=None, mask=None, overlap=None,
                     zebra_lines=None, stops=None, arrow_spots=()):
    """Символы «А» (1.23.1 ПДД) вдоль выделенных полос (строго по явным тегам OSM)."""
    if not road_meta:
        return
    widths = widths or {}
    arrow_grid = defaultdict(list)
    for ax, ay in arrow_spots:
        arrow_grid[(int(ax / _SIGNAL_CELL), int(ay / _SIGNAL_CELL))].append((ax, ay))

    def near_arrow(pt):
        kx = 111_320.0 * math.cos(math.radians(pt[1]))
        cx, cy = int(pt[0] / _SIGNAL_CELL), int(pt[1] / _SIGNAL_CELL)
        for gx in (cx - 1, cx, cx + 1):
            for gy in (cy - 1, cy, cy + 1):
                for ax, ay in arrow_grid.get((gx, gy), ()):
                    if math.hypot((ax - pt[0]) * kx, (ay - pt[1]) * 111_320.0) < BUS_A_ARROW_CLEAR_METERS:
                        return True
        return False

    for road in roads:
        code, flags, points = road[0], road[1], road[2]
        if code > 5 or len(points) < 2 or flags & (FLAG_TUNNEL | FLAG_UNPAVED):
            continue
        meta = road_meta.get(id(road))
        if not meta or ("bus_fwd" not in meta and "bus_bwd" not in meta):
            continue
        width = widths.get(id(road)) or road_width_meters(code, lanes_of(flags))
        oneway = bool(flags & FLAG_ONEWAY)
        # Собираем (offset_right_m, lane_w, reverse_heading?) для каждой выделенной полосы.
        lanes_to_mark = []
        if oneway:
            marked, fitted = lane_split(code, flags, width)
            if not fitted and marked >= 2:
                lane_w = width / marked
                for bi in sorted(_resolve_lane_set(meta.get("bus_fwd"), marked, meta.get("bus_fwd_n", 0))):
                    off = -width / 2.0 + lane_w * (bi + 0.5)
                    lanes_to_mark.append((off, lane_w, False))
        else:
            if "fwd" in meta and "bwd" in meta:
                fwd, bwd = meta["fwd"], meta["bwd"]
            else:
                half_m, fitted = lane_split(code, flags, width)
                fwd, bwd = (0, 0) if fitted else (half_m, half_m)
            total = fwd + bwd
            if total >= 2 and width / total >= MIN_MARKED_LANE_METERS:
                lane_w = width / total
                for fi in sorted(_resolve_lane_set(meta.get("bus_fwd"), fwd, meta.get("bus_fwd_n", 0))):
                    pos = bwd + fi
                    lanes_to_mark.append((-width / 2.0 + lane_w * (pos + 0.5), lane_w, False))
                for bi in sorted(_resolve_lane_set(meta.get("bus_bwd"), bwd, meta.get("bus_bwd_n", 0))):
                    pos = bwd - 1 - bi
                    lanes_to_mark.append((-width / 2.0 + lane_w * (pos + 0.5), lane_w, True))
        if not lanes_to_mark:
            continue
        kx = 111_320.0 * math.cos(math.radians(points[0][1]))
        segs = []
        total_len = 0.0
        for seg_idx, (a, b) in enumerate(zip(points, points[1:])):
            d = math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320.0)
            if d > 0.1:
                segs.append((seg_idx, a, b, d, total_len))
                total_len += d
        if total_len < 30.0:
            continue
        if total_len < 2 * BUS_A_END_CLEAR_METERS + 10.0:
            stations = [total_len / 2.0]
        else:
            stations = []
            s = BUS_A_END_CLEAR_METERS
            while s <= total_len - BUS_A_END_CLEAR_METERS:
                stations.append(s)
                s += BUS_A_SPACING_METERS
        for dist in stations:
            # Найти точку и плавное направление по хорде ±AXIS_CHORD_METERS (как в carriageway).
            for seg_idx, a, b, d, start_d in segs:
                if start_d + d >= dist:
                    t = (dist - start_d) / d
                    px = a[0] + (b[0] - a[0]) * t
                    py = a[1] + (b[1] - a[1]) * t
                    seg_fx = (b[0] - a[0]) * kx / d
                    seg_fy = (b[1] - a[1]) * 111_320.0 / d
                    seg_bearing = math.degrees(math.atan2(seg_fx, seg_fy)) % 360.0
                    back = _walk_along(points, seg_idx, t, -AXIS_CHORD_METERS)
                    ahead = _walk_along(points, seg_idx, t, AXIS_CHORD_METERS)
                    cx, cy = (ahead[0] - back[0]) * kx, (ahead[1] - back[1]) * 111_320.0
                    clen = math.hypot(cx, cy)
                    if clen < 0.5:
                        fx, fy = seg_fx, seg_fy
                        fwd_bearing = seg_bearing
                    else:
                        fx, fy = cx / clen, cy / clen
                        fwd_bearing = math.degrees(math.atan2(fx, fy)) % 360.0
                    rx, ry = fy, -fx   # вправо по ходу дороги
                    # Пропускаем острые изломы и зону сужения/стыка полос (30 м).
                    bend = abs((fwd_bearing - seg_bearing + 180.0) % 360.0 - 180.0)
                    if bend > 1.5:
                        seg_idx = -1
                    elif overlap is not None and not overlap._clear_of_joints(points, seg_idx, t):
                        seg_idx = -1
                    break
            else:
                continue
            if seg_idx < 0:
                continue
            axis_pt = (px, py)
            for off_m, lane_w, rev_dir in lanes_to_mark:
                if lane_w < MIN_MARKED_LANE_METERS:
                    continue
                spot = (px + rx * off_m / kx, py + ry * off_m / 111_320.0)
                if mask is not None and not flags & FLAG_BRIDGE and mask.covers(spot):
                    continue
                bearing = (fwd_bearing + 180.0) % 360.0 if rev_dir else fwd_bearing
                if overlap is not None and (overlap.foreign(spot, road, bus=True)
                                            or overlap.crowded(spot, axis_pt, bearing)):
                    continue
                if stops is not None:
                    ah = stops.ahead(spot, bearing, lane_w)
                    if ah is not None and abs(ah) < BUS_A_PAINT_CLEAR_METERS:
                        continue
                if zebra_lines is not None:
                    zh = zebra_lines.ahead(spot, bearing, lane_w)
                    if zh is not None and abs(zh) < BUS_A_PAINT_CLEAR_METERS:
                        continue
                if near_arrow(spot):
                    continue
                yield spot, {"turn": TURN_BUS_A, "bearing": round(bearing) % 360,
                             "lw": round(lane_w, 1), "bus": True}


# --- Автобусный коридор (build_roads.collect_busways): лента, своя разметка,
# остановки на островке. У коридора приоритет: его разметку проезжие не режут,
# а их разметку под лентой коридора режет OverlapIndex.add_busways.
LAYER_TRANSIT = "transit"
# 0,4, а не 0,2: тайл хранит точки с шагом ~0,3 м, и кромка «впритык»
# после округления выходила за ленту (метрика сборки 15.12, Чиланзар).
BUS_EDGE_INSET_METERS = 0.4
# Медиану под коридором вырезаем чуть шире ленты: кромка коридора не на газоне.
BUS_MEDIAN_CLEAR_METERS = 0.05
BUS_STOP_REACH_METERS = 15.0
BUS_STOP_HALF_METERS = 20.0
BUS_PLATFORM_METERS = 2.5
BUS_ZIGZAG_STEP_METERS = 1.5
BUS_ZIGZAG_NEAR_METERS = 0.2
BUS_ZIGZAG_FAR_METERS = 1.2


class _Axis:
    """Ось ленты в метрах от первой точки: точка и направление по длине."""

    def __init__(self, points):
        self.lon0, self.lat0 = points[0]
        self.kx = 111_320 * math.cos(math.radians(self.lat0))
        self.xy = [((p[0] - self.lon0) * self.kx, (p[1] - self.lat0) * 111_320) for p in points]
        self.at = [0.0]
        for a, b in zip(self.xy, self.xy[1:]):
            self.at.append(self.at[-1] + math.dist(a, b))
        self.length = self.at[-1]

    def frame(self, s):
        """((x, y), (fx, fy)) на расстоянии s от начала."""
        s = max(0.0, min(self.length, s))
        for i in range(1, len(self.xy)):
            if self.at[i] >= s and self.at[i] > self.at[i - 1]:
                a, b = self.xy[i - 1], self.xy[i]
                d = self.at[i] - self.at[i - 1]
                t = (s - self.at[i - 1]) / d
                return (a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t), \
                       ((b[0] - a[0]) / d, (b[1] - a[1]) / d)
        return self.xy[-1], (0.0, 1.0)

    def project(self, point):
        """(расстояние по оси, смещение вправо, м) ближайшей точки оси."""
        px, py = (point[0] - self.lon0) * self.kx, (point[1] - self.lat0) * 111_320
        best = None
        for i, (a, b) in enumerate(zip(self.xy, self.xy[1:])):
            dx, dy = b[0] - a[0], b[1] - a[1]
            d2 = dx * dx + dy * dy
            if d2 == 0:
                continue
            t = max(0.0, min(1.0, ((px - a[0]) * dx + (py - a[1]) * dy) / d2))
            fx, fy = a[0] + dx * t, a[1] + dy * t
            gap = math.hypot(px - fx, py - fy)
            if best is None or gap < best[0]:
                d = math.sqrt(d2)
                right = ((px - fx) * dy - (py - fy) * dx) / d
                best = (gap, self.at[i] + d * t, right)
        return (best[1], best[2]) if best else (0.0, 0.0)

    def lonlat(self, x, y):
        return (self.lon0 + x / self.kx, self.lat0 + y / 111_320)

    def piece(self, start, end):
        """Кусок оси от start до end (м): концы — точки на оси, между ними — вершины."""
        head = self.lonlat(*self.frame(start)[0])
        tail = self.lonlat(*self.frame(end)[0])
        inner = [self.lonlat(*p) for p, at in zip(self.xy, self.at) if start < at < end]
        return [head] + inner + [tail]

    def offset(self, s, right):
        (x, y), (fx, fy) = self.frame(s)
        return self.lonlat(x + fy * right, y - fx * right)


# Переходный участок коридора — автобус уходит из середины улицы к развязке,
# пересекая полосы машин: в жизни там нет ни ленты, ни сплошных. Признак — по
# точкам оси: ближайшая попутная проезжая (в BUS_TRANSIT_REACH_METERS) идёт под
# углом больше BUS_TRANSIT_DEGREES или ось коридора лежит в её полосах глубже
# BUS_TRANSIT_OVERLAP_METERS от кромки. Кромка — по BUS_TRANSIT_LANE_METERS на
# полосу, а не по нарисованной ширине: та у Руставели 17 м, и параллельный
# коридор оказывался «внутри полос». Нет проезжих рядом — коридор остаётся.
BUS_TRANSIT_REACH_METERS = 25.0
BUS_TRANSIT_DEGREES = 10.0
# Попутная — проезжая той же улицы; поперечная улица на перекрёстке не в счёт.
SAME_STREET_COS = math.cos(math.radians(45))
BUS_TRANSIT_OVERLAP_METERS = 1.5
BUS_TRANSIT_LANE_METERS = 3.0
BUS_TRANSIT_STEP_METERS = 2.0
BUS_TRANSIT_GAP_METERS = 6.0
BUS_TRANSIT_MIN_METERS = 20.0


# Открытый конец коридора у перекрёстка: линии и «А» кончаются за столько
# метров до него — как разметка проезжей у стоп-линии. Иначе они заходили в
# узел (Руставели × Бабура, 15.12).
BUS_END_TRIM_METERS = 12.0
BUS_END_REACH_METERS = 30.0


def _trim_line(points, head, tail):
    """Линия без `head` метров в начале и `tail` в конце; короткая — None."""
    kx = 111_320 * math.cos(math.radians(points[0][1]))
    steps = [math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320) for a, b in zip(points, points[1:])]
    total = sum(steps)
    if total - head - tail < 5.0:
        return None

    def at(dist):
        run = 0.0
        for (a, b), step in zip(zip(points, points[1:]), steps):
            if run + step >= dist and step > 0:
                t = (dist - run) / step
                return (a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t)
            run += step
        return tuple(points[-1])

    start, end = head, total - tail
    out, run = [at(start)], 0.0
    for point, step in zip(points[1:], steps):
        run += step
        if start < run < end:
            out.append(tuple(point))
    out.append(at(end))
    return out


def trim_corridor_ends(busways, cores):
    """(коридор, [(точка, метров)] обрезанного): открытые концы — те, что не
    стыкуются с другим куском коридора, — у ядра перекрёстка укорачиваются на
    BUS_END_TRIM_METERS."""
    if not busways or not cores:
        return list(busways), []
    ends = Counter()
    for road in busways:
        if len(road[2]) >= 2:
            ends[(round(road[2][0][0], 6), round(road[2][0][1], 6))] += 1
            ends[(round(road[2][-1][0], 6), round(road[2][-1][1], 6))] += 1

    def near_core(point):
        kx = 111_320 * math.cos(math.radians(point[1]))
        for ring in cores:
            if build_roads._point_in_ring(point, ring):
                return True
            if any(_segment_m(point, a, b, kx) <= BUS_END_REACH_METERS for a, b in zip(ring, ring[1:] + ring[:1])):
                return True
        return False

    out, trimmed = [], []
    for road in busways:
        points = road[2]
        if len(points) < 2 or road[1] & (FLAG_BRIDGE | FLAG_TUNNEL):
            out.append(road)
            continue
        cut = []
        for end in (points[0], points[-1]):
            open_end = ends[(round(end[0], 6), round(end[1], 6))] == 1
            cut.append(BUS_END_TRIM_METERS if open_end and near_core(end) else 0.0)
        if not any(cut):
            out.append(road)
            continue
        line = _trim_line(points, cut[0], cut[1])
        for end, metres in zip((points[0], points[-1]), cut):
            if metres:
                trimmed.append((tuple(end), metres))
        if line is not None:
            out.append(tuple([road[0], road[1], line] + list(road[3:])))
    return out, trimmed


def corridor_parallel(busways, roads, widths=None):
    """(куски коридора вдоль проезжих, выброшенные [(центр, метров)])."""
    widths = widths or {}
    ground = [road for road in busways if not road[1] & (FLAG_BRIDGE | FLAG_TUNNEL) and len(road[2]) >= 2]
    if not ground:
        return list(busways), []
    cell = 0.0005
    wanted = set()
    for road in ground:
        for a, b in zip(road[2], road[2][1:]):
            for gx in range(int(min(a[0], b[0]) / cell) - 1, int(max(a[0], b[0]) / cell) + 2):
                for gy in range(int(min(a[1], b[1]) / cell) - 1, int(max(a[1], b[1]) / cell) + 2):
                    wanted.add((gx, gy))
    grid = defaultdict(list)
    for road in roads:
        code, flags, points = road[0], road[1], road[2]
        if code > 5 or flags & (LEVEL_BITS | FLAG_LINK) or len(points) < 2:
            continue
        half = (widths.get(id(road)) or road_width_meters(code, lanes_of(flags))) / 2.0
        if lanes_of(flags):
            half = min(half, lanes_of(flags) * BUS_TRANSIT_LANE_METERS / 2.0)
        for a, b in zip(points, points[1:]):
            entry = (a, b, half)
            for gx in range(int(min(a[0], b[0]) / cell), int(max(a[0], b[0]) / cell) + 1):
                for gy in range(int(min(a[1], b[1]) / cell), int(max(a[1], b[1]) / cell) + 1):
                    if (gx, gy) in wanted:
                        grid[(gx, gy)].append(entry)
    limit = math.cos(math.radians(BUS_TRANSIT_DEGREES))

    def transit(axis, station, half_bus):
        (x, y), (fx, fy) = axis.frame(station)
        point = axis.lonlat(x, y)
        kx = 111_320 * math.cos(math.radians(point[1]))
        seen, nearest = set(), None
        for gx in (-1, 0, 1):
            for gy in (-1, 0, 1):
                for a, b, half in grid.get((int(point[0] / cell) + gx, int(point[1] / cell) + gy), ()):
                    if (id(a), id(b)) in seen:
                        continue
                    seen.add((id(a), id(b)))
                    gap = _segment_m(point, a, b, kx)
                    if gap > BUS_TRANSIT_REACH_METERS:
                        continue
                    dx, dy = (b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320
                    length = math.hypot(dx, dy)
                    if length < 1.0:
                        continue
                    cos = abs(dx * fx + dy * fy) / length
                    if cos < SAME_STREET_COS:
                        continue
                    if nearest is None or gap < nearest[0]:
                        nearest = (gap, cos, half)
        if nearest is None:
            return False
        gap, cos, half = nearest
        return cos < limit or gap < half - BUS_TRANSIT_OVERLAP_METERS

    kept, dropped = [], []
    checked = {id(road) for road in ground}
    for road in busways:
        if id(road) not in checked:
            kept.append(road)
            continue
        axis = _Axis(road[2])
        if axis.length < BUS_TRANSIT_STEP_METERS:
            kept.append(road)
            continue
        count = max(1, int(axis.length / BUS_TRANSIT_STEP_METERS))
        stations = [axis.length * k / count for k in range(count + 1)]
        bad = [transit(axis, station, busway_width(road) / 2.0) for station in stations]
        runs = []
        for station, flag in zip(stations, bad):
            if runs and runs[-1][0] == flag:
                runs[-1][2] = station
            else:
                runs.append([flag, station, station])
        # Короткий сбой посреди коридора (стык, узкое место) — не переход.
        for k in range(1, len(runs) - 1):
            if runs[k][0] and runs[k][2] - runs[k][1] < BUS_TRANSIT_GAP_METERS:
                runs[k][0] = False
        merged = []
        for flag, start, end in runs:
            if merged and merged[-1][0] == flag:
                merged[-1][2] = end
            else:
                merged.append([flag, start, end])
        for flag, start, end in merged:
            short = end - start < BUS_TRANSIT_MIN_METERS and len(merged) > 1
            if flag or short:
                if end > start:
                    centre = axis.lonlat(*axis.frame((start + end) / 2.0)[0])
                    dropped.append((centre, end - start))
                continue
            whole = start == 0.0 and end == axis.length
            kept.append(road if whole else (road[0], road[1], axis.piece(start, end), road[3]))
    return kept, dropped


def busway_ribbons(busways, extra=0.0):
    """Кольца лент коридора (наземных) — для выреза медианы и масок."""
    out = []
    for road in busways:
        if road[1] & (FLAG_BRIDGE | FLAG_TUNNEL) or len(road[2]) < 2:
            continue
        out.extend(ring for ring in surface_pieces(road[2], busway_width(road) + 2 * extra) if len(ring) >= 3)
    return out


def busway_props(road):
    """Свойства ленты коридора в слое roads. Старый стиль рисует её как
    асфальт проспекта (cls 3), `inner` — без кромки и в стороне от ленты
    поездки; новый узнаёт её по `bus`."""
    props = _road_props(road, busway_width(road))
    props.pop("name", None)
    props["inner"] = True
    props["bus"] = True
    return props


# Две встречные односторонние ленты коридора с зазором меньше этого — одна
# сплошная между ними, а не две в метре друг от друга.
BUS_PAIR_GAP_METERS = 1.5


class _OppositeBusways:
    """Встречные односторонние ленты коридора рядом: чья внутренняя кромка
    рисуется, а чья уступает (по порядку первой точки — устойчиво)."""

    CELL = 0.0005

    def __init__(self, busways):
        self._grid = defaultdict(list)
        for road in busways:
            if not road[1] & FLAG_ONEWAY or len(road[2]) < 2:
                continue
            half = busway_width(road) / 2.0
            rank = tuple(road[2][0])
            for a, b in zip(road[2], road[2][1:]):
                entry = (id(road), rank, road[1] & LEVEL_BITS, a, b, half)
                for gx in range(int(min(a[0], b[0]) / self.CELL) - 1, int(max(a[0], b[0]) / self.CELL) + 2):
                    for gy in range(int(min(a[1], b[1]) / self.CELL) - 1, int(max(a[1], b[1]) / self.CELL) + 2):
                        self._grid[(gx, gy)].append(entry)

    def yields(self, point, heading, road):
        """Кромка `road` в точке уступает встречной ленте с бо́льшим рангом."""
        kx = 111_320 * math.cos(math.radians(point[1]))
        rank, level = tuple(road[2][0]), road[1] & LEVEL_BITS
        for key, other, lvl, a, b, half in self._grid.get((int(point[0] / self.CELL), int(point[1] / self.CELL)), ()):
            if key == id(road) or lvl != level or other <= rank:
                continue
            dx, dy = (b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320
            length = math.hypot(dx, dy)
            if length == 0 or (dx * heading[0] + dy * heading[1]) / length > -0.8:
                continue
            if _segment_m(point, a, b, kx) <= half + BUS_PAIR_GAP_METERS:
                return True
        return False


def _kept_runs(line, bad, step_meters=MARKING_CLIP_STEP_METERS, min_meters=MARKING_MIN_METERS):
    """Куски линии там, где bad(точка, направление) ложно; короче min_meters — вон."""
    kx = 111_320 * math.cos(math.radians(line[0][1]))
    runs, current = [], []
    for a, b in zip(line, line[1:]):
        dx, dy = (b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320
        length = math.hypot(dx, dy)
        if length == 0:
            continue
        heading = (dx / length, dy / length)
        parts = max(1, int(length / step_meters))
        for i in range(0 if not current and not runs else 1, parts + 1):
            point = (a[0] + (b[0] - a[0]) * i / parts, a[1] + (b[1] - a[1]) * i / parts)
            if bad(point, heading):
                runs.append(current)
                current = []
            else:
                current.append(point)
    runs.append(current)
    return [_simplify_straight(run) for run in runs
            if len(run) >= 2 and _polyline_m(run) >= min_meters]


def off_corridor(line, overlap, step_meters=MARKING_CLIP_STEP_METERS, min_meters=MARKING_MIN_METERS):
    """Бордюр или бетонный разделитель без кусков на ленте коридора; линия,
    которая коридора не касается, возвращается как есть."""
    if not overlap._bus or len(line) < 2:
        return [line]
    hit = []

    def on_bus(point, _heading):
        bad = overlap.on_busway(point, clear=0.0)
        hit.append(bad)
        return bad

    kept = _kept_runs(line, on_bus, step_meters, min_meters)
    return kept if any(hit) else [line]


def busway_lines(busways, mask=None, platforms=None):
    """(линия, свойства) разметки коридора: сплошные «автобусные» по кромкам и
    между встречными полосами, пунктир между попутными. Режут только узлы,
    переходы и островки остановок — не ленты проезжих."""
    opposite = _OppositeBusways(busways)
    for road in busways:
        flags, points = road[1], road[2]
        if len(points) < 2 or flags & (FLAG_TUNNEL | FLAG_UNPAVED):
            continue
        width = busway_width(road)
        lanes = max(1, lanes_of(flags))
        half = width / 2.0 - BUS_EDGE_INSET_METERS
        specs = [(-half, True), (half, True)]
        backward = 0 if flags & FLAG_ONEWAY else lanes // 2
        specs += [(width * (k / lanes - 0.5), k == backward) for k in range(1, lanes)]
        on_bridge = (2 if flags & UPPER_DECK == UPPER_DECK else 1) if flags & FLAG_BRIDGE else 0
        for offset, solid in specs:
            pieces = [_offset_polyline(points, offset)]
            if flags & FLAG_ONEWAY and offset < 0:
                pieces = [piece for line in pieces
                          for piece in _kept_runs(line, lambda p, h: opposite.yields(p, h, road))]
            if mask is not None and not flags & FLAG_BRIDGE:
                pieces = [piece for line in pieces for piece in mask.clip(line)]
            if platforms is not None:
                pieces = [piece for line in pieces for piece in platforms.clip(line)]
            props = {"bus": True, "solid": True} if solid else {"bus": True, "verified": True}
            if on_bridge:
                props["bridge"] = True
            if on_bridge == 2:
                props["level"] = 2
            for piece in pieces:
                yield piece, dict(props)


def busway_symbols(busways, mask=None, zebra_lines=None, stops=None, arrow_spots=(), platforms=None):
    """Значки «А» по середине каждой полосы коридора — тот же шаг и те же
    отступы от краски, что у выделенной полосы проезжей (bus_lane_symbols)."""
    arrow_grid = defaultdict(list)
    for ax, ay in arrow_spots:
        arrow_grid[(int(ax / _SIGNAL_CELL), int(ay / _SIGNAL_CELL))].append((ax, ay))

    def near_arrow(pt):
        kx = 111_320.0 * math.cos(math.radians(pt[1]))
        cx, cy = int(pt[0] / _SIGNAL_CELL), int(pt[1] / _SIGNAL_CELL)
        return any(math.hypot((ax - pt[0]) * kx, (ay - pt[1]) * 111_320.0) < BUS_A_ARROW_CLEAR_METERS
                   for gx in (cx - 1, cx, cx + 1) for gy in (cy - 1, cy, cy + 1)
                   for ax, ay in arrow_grid.get((gx, gy), ()))

    for road in busways:
        flags, points = road[1], road[2]
        if len(points) < 2 or flags & (FLAG_TUNNEL | FLAG_UNPAVED):
            continue
        axis = _Axis(points)
        if axis.length < 30.0:
            continue
        width = busway_width(road)
        lanes = max(1, lanes_of(flags))
        lane_w = width / lanes
        backward = 0 if flags & FLAG_ONEWAY else lanes // 2
        if axis.length < 2 * BUS_A_END_CLEAR_METERS + 10.0:
            stations = [axis.length / 2.0]
        else:
            stations = []
            s = BUS_A_END_CLEAR_METERS
            while s <= axis.length - BUS_A_END_CLEAR_METERS:
                stations.append(s)
                s += BUS_A_SPACING_METERS
        for station in stations:
            back = axis.frame(station - AXIS_CHORD_METERS)[0]
            ahead = axis.frame(station + AXIS_CHORD_METERS)[0]
            (_x, _y), (fx, fy) = axis.frame(station)
            cx, cy = ahead[0] - back[0], ahead[1] - back[1]
            if math.hypot(cx, cy) > 0.5:
                chord = math.degrees(math.atan2(cx, cy)) % 360.0
                local = math.degrees(math.atan2(fx, fy)) % 360.0
                if abs((chord - local + 180.0) % 360.0 - 180.0) > 1.5:
                    continue
            forward = math.degrees(math.atan2(fx, fy)) % 360.0
            for lane in range(lanes):
                spot = axis.offset(station, width * ((lane + 0.5) / lanes - 0.5))
                bearing = (forward + 180.0) % 360.0 if lane < backward else forward
                if mask is not None and not flags & FLAG_BRIDGE and mask.covers(spot):
                    continue
                if platforms is not None and platforms.covers(spot):
                    continue
                if stops is not None:
                    gap = stops.ahead(spot, bearing, lane_w)
                    if gap is not None and abs(gap) < BUS_A_PAINT_CLEAR_METERS:
                        continue
                if zebra_lines is not None:
                    gap = zebra_lines.ahead(spot, bearing, lane_w)
                    if gap is not None and abs(gap) < BUS_A_PAINT_CLEAR_METERS:
                        continue
                if near_arrow(spot):
                    continue
                yield spot, {"turn": TURN_BUS_A, "bearing": round(bearing) % 360,
                             "lw": round(lane_w, 1), "bus": True}


def _stop_centre(points, area):
    if area:
        ring = points[:-1] if len(points) > 1 and points[0] == points[-1] else points
        return (sum(p[0] for p in ring) / len(ring), sum(p[1] for p in ring) / len(ring))
    if len(points) == 1:
        return points[0]
    axis = _Axis(points)
    (x, y), _ = axis.frame(axis.length / 2.0)
    return axis.lonlat(x, y)


def corridor_stops(stops, busways, roads):
    """Остановки на островке коридора: [(центр, кольцо платформы или None, имя,
    [(лента, от, до, сторона)])].

    Остановка — коридора, только если до оси коридора не дальше
    BUS_STOP_REACH_METERS и ближе, чем до оси любой проезжей: платформа на
    тротуаре у проезжей — не наша, её значок даёт основа."""
    ground = [road for road in busways if not road[1] & (FLAG_BRIDGE | FLAG_TUNNEL) and len(road[2]) >= 2]
    if not ground or not stops:
        return []
    pad = (BUS_STOP_REACH_METERS + 5.0) / 111_320
    boxes = []
    for road in ground:
        xs, ys = [p[0] for p in road[2]], [p[1] for p in road[2]]
        boxes.append((min(xs) - pad * 1.4, min(ys) - pad, max(xs) + pad * 1.4, max(ys) + pad))
    near = []
    for points, area, name in stops:
        centre = _stop_centre(points, area)
        hits = [road for road, box in zip(ground, boxes)
                if box[0] <= centre[0] <= box[2] and box[1] <= centre[1] <= box[3]]
        if hits:
            near.append((centre, points, area, name, hits))
    if not near:
        return []
    cell = 0.0005
    wanted = {(int(c[0] / cell) + gx, int(c[1] / cell) + gy)
              for c, *_ in near for gx in (-1, 0, 1) for gy in (-1, 0, 1)}
    grid = defaultdict(list)
    for road in roads:
        if road[0] > 7 or road[1] & (FLAG_BRIDGE | FLAG_TUNNEL):
            continue
        for a, b in zip(road[2], road[2][1:]):
            for gx in range(int(min(a[0], b[0]) / cell), int(max(a[0], b[0]) / cell) + 1):
                for gy in range(int(min(a[1], b[1]) / cell), int(max(a[1], b[1]) / cell) + 1):
                    if (gx, gy) in wanted:
                        grid[(gx, gy)].append((a, b))
    out = []
    for centre, points, area, name, hits in near:
        kx = 111_320 * math.cos(math.radians(centre[1]))
        road_gap = min((_segment_m(centre, a, b, kx)
                        for gx in (-1, 0, 1) for gy in (-1, 0, 1)
                        for a, b in grid.get((int(centre[0] / cell) + gx, int(centre[1] / cell) + gy), ())),
                       default=math.inf)
        sides = []
        best = math.inf
        for road in hits:
            axis = _Axis(road[2])
            along, right = axis.project(centre)
            gap = min(_segment_m(centre, a, b, kx) for a, b in zip(road[2], road[2][1:]))
            if gap > BUS_STOP_REACH_METERS:
                continue
            best = min(best, gap)
            if len(points) > 1:
                spans = [axis.project(p)[0] for p in points]
                start, end = min(spans), max(spans)
            else:
                start, end = along - BUS_STOP_HALF_METERS, along + BUS_STOP_HALF_METERS
            start, end = max(0.0, start), min(axis.length, end)
            if end - start >= 2 * BUS_ZIGZAG_STEP_METERS:
                sides.append((road, start, end, 1.0 if right >= 0 else -1.0))
        if not sides or best >= road_gap:
            continue
        ring = None
        if area:
            ring = list(points)
        elif len(points) > 1:
            ring = road_contour(points, BUS_PLATFORM_METERS) or None
        out.append((centre, ring, name, sides))
    return out


def stop_zigzag(road, start, end, side):
    """Жёлтый зигзаг 1.17 у кромки полосы коридора со стороны платформы."""
    axis = _Axis(road[2])
    half = busway_width(road) / 2.0
    count = int((end - start) / BUS_ZIGZAG_STEP_METERS)
    if count < 2:
        return []
    step = (end - start) / count
    line = []
    for k in range(count + 1):
        inset = BUS_ZIGZAG_NEAR_METERS if k % 2 == 0 else BUS_ZIGZAG_FAR_METERS
        line.append(axis.offset(start + k * step, side * (half - inset)))
    return line


def _densify_ends(metric, head, tail, step):
    """Ломаная (м) с вершинами через step у начала (на head м) и у конца (на tail м)."""
    total = sum(math.dist(a, b) for a, b in zip(metric, metric[1:]))
    out = [metric[0]]
    walked = 0.0
    for a, b in zip(metric, metric[1:]):
        length = math.dist(a, b)
        if length > 0:
            near = walked < head or walked + length > total - tail
            parts = max(1, int(math.ceil(length / step))) if near else 1
            out.extend((a[0] + (b[0] - a[0]) * k / parts, a[1] + (b[1] - a[1]) * k / parts)
                       for k in range(1, parts + 1))
        walked += length
    return out


# Сплошная перед перекрёстком: столько метров до края узла.
APPROACH_SOLID_METERS = 25.0


def split_approaches(line, ends):
    """[(кусок, сплошной?)]: от начала/конца, отмеченных в ends, отрезается
    APPROACH_SOLID_METERS сплошной; остальное — как было."""
    if not any(ends) or len(line) < 2:
        return [(line, False)]
    kx = 111_320 * math.cos(math.radians(line[0][1]))
    lengths = [math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320) for a, b in zip(line, line[1:])]
    total = sum(lengths)
    head = APPROACH_SOLID_METERS if ends[0] else 0.0
    tail = APPROACH_SOLID_METERS if ends[1] else 0.0
    if head + tail >= total:
        return [(line, True)]

    def cut(at):
        travelled = 0.0
        for (a, b), piece in zip(zip(line, line[1:]), lengths):
            if piece > 0 and travelled + piece >= at:
                t = (at - travelled) / piece
                return (a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t)
            travelled += piece
        return line[-1]

    def between(start, end):
        out = [cut(start)]
        travelled = 0.0
        for point, piece in zip(line[1:], lengths):
            travelled += piece
            if start < travelled < end:
                out.append(point)
        out.append(cut(end))
        return out

    parts = []
    if head:
        parts.append((between(0.0, head), True))
    parts.append((between(head, total - tail), False))
    if tail:
        parts.append((between(total - tail, total), True))
    return [(p, solid) for p, solid in parts if len(p) >= 2]


def lane_markings(roads, widths=None, mask=None):
    """Разделители полос (без осевых) вне перекрёстков."""
    for line, centre, _solid, _bridge in _markings(roads, widths, mask):
        if not centre:
            yield line


def centre_lines(roads, widths=None, mask=None):
    """Осевые двусторонних дорог: (линия, CENTRE_DASHED | CENTRE_SOLID)."""
    for line, centre, _solid, _bridge in _markings(roads, widths, mask):
        if centre:
            yield line, centre

# Кому какой зум. Слой, невидимый на обзоре, туда и не едет — тот же закон,
# по которому телефон не качает дворовые проезды на охвате района.
#
# Местность и места на обзоре появились 27.09.2026: до того ниже 14.6 карта
# была сетью линий без единого ориентира. Местность туда идёт отдельным,
# огрублённым списком (build_roads.build_far_areas), а не подробными полигонами.
FAR_LAYERS = {LAYER_ROADS, LAYER_LAND, LAYER_PLACES}

# Какие места подписывать на обзоре: города, посёлки, кишлаки и районы
# города. Хутор и квартал на охвате в двадцать километров — шум поверх
# названий, ради которых обзор и смотрят.
FAR_PLACE_RANKS = {1, 2, 3, 5}


STUB_WIDTHS = 1.5


def _length_m(points):
    total = 0.0
    for (lon1, lat1), (lon2, lat2) in zip(points, points[1:]):
        kx = 111_320 * math.cos(math.radians((lat1 + lat2) / 2))
        total += math.hypot((lon2 - lon1) * kx, (lat2 - lat1) * 111_320)
    return total


def _road_props(road, width=None):
    """`width` — ширина всей непрерывной ленты (build_roads.street_chains).

    Своя ширина куска давала на карте ступеньки: соседние куски одной улицы
    бывают с полосами из тега и без, и линия скачет на пару метров ровно на
    стыке. Полотно (набор d) давно считается «одна ширина на ленту» — линии
    теперь по тому же правилу, и край проспекта ровный.
    """
    code, flags = road[0], road[1]
    name = road[3] if len(road) > 3 else ""
    lanes = lanes_of(flags)
    if width is None:
        width = road_width_meters(code, lanes)
    props = {"cls": code, "width": round(width, 1)}
    # Кусок короче полутора своих ширин — скруглённый конец превращает его в
    # «шар» шире соседей (Олмазор у Пахтакора: 17 м между двумя развилками).
    # Такой кусок стиль рисует с прямыми концами.
    if _length_m(road[2]) < STUB_WIDTHS * width:
        props["stub"] = True
    if name:
        props["name"] = name
    if flags & FLAG_ONEWAY:
        props["oneway"] = True
    if flags & FLAG_BRIDGE:
        props["bridge"] = True
        # Верхний ярус (layer ≥ 2) — отдельной группой стиля поверх нижнего.
        if flags & FLAG_LEVEL_UP:
            props["level"] = 2
    if flags & FLAG_TUNNEL:
        props["tunnel"] = True
    if flags & FLAG_UNPAVED:
        props["unpaved"] = True
    if flags & FLAG_LANES_TAGGED:
        props["lanes"] = lanes
        props["measured"] = True
    return props


def place_properties(place):
    """(ранг, биты, [(lon, lat)], имя) из build_roads.collect_places → свойства.

    None — записи не место: без имени подписывать нечем, без точки — негде.
    """
    rank, _flags, spots, name = place[0], place[1], place[2], place[3]
    name = (name or "").strip()
    if not name or not spots or rank not in range(1, 7):
        return None
    return {"name": name, "rank": rank}


# Зебра линией перехода (OSM footway=crossing) — в слое paint, вид 12. Узловую
# зебру (вид 5) ближе этого к линии перехода не рисуем: это тот же переход.
KIND_ZEBRA_WAY = 12
ZEBRA_WAY_NEAR_METERS = 10.0
# Узел перехода «лежит на линии», если совпадает с её вершиной с точностью до
# посадки на ось (точки садятся на нарисованную ось — сдвиг до пары метров).
NODE_ON_WAY_METERS = 4.0


# Зебра — по ПОДХОДУ, а не по линии OSM. Линию перехода в OSM рисуют от
# бордюра до бордюра как придётся: наискось через середину узла, ломаной
# через островок, двумя кусками на одном подходе. Нарисованная как есть, она
# давала «ромб» зебр посреди Чорсу, зебры за кромкой и по две на подход
# (06.10.2026). Теперь линия OSM только говорит, ГДЕ переход: в точке, где она
# пересекает ось проезжей, зебра встаёт строго поперёк этой оси, длиной в
# ширину полотна. Через двойную проезжую — две зебры, с разрывом на
# разделительной, как в жизни.
ZEBRA_EDGE_INSET_METERS = 0.3
ZEBRA_SAME_APPROACH_METERS = 8.0
ZEBRA_REACH_METERS = 1.5        # линия OSM, не дотянутая до оси на столько, всё ещё её пересекает
ZEBRA_ROAD_MAX_CODE = 7


class ZebraFitter:
    """Оси проезжих по клеткам: где линия перехода их пересекает."""

    CELL = 0.0005   # ~50 м

    def __init__(self, roads, widths=None):
        widths = widths or {}
        self._grid = defaultdict(list)
        self.names = {}
        self.oneway = {}
        for road in roads:
            code, flags, points = road[0], road[1], road[2]
            if code > ZEBRA_ROAD_MAX_CODE or len(points) < 2 or flags & (FLAG_BRIDGE | FLAG_TUNNEL):
                continue
            half = (widths.get(id(road)) or road_width_meters(code, lanes_of(flags))) / 2.0
            self.names[id(road)] = road[3] if len(road) > 3 else ""
            self.oneway[id(road)] = bool(flags & FLAG_ONEWAY)
            key = id(road)
            for a, b in zip(points, points[1:]):
                entry = (key, a, b, half)   # один на отрезок — см. OverlapIndex
                for gx in range(int(min(a[0], b[0]) / self.CELL) - 1, int(max(a[0], b[0]) / self.CELL) + 2):
                    for gy in range(int(min(a[1], b[1]) / self.CELL) - 1, int(max(a[1], b[1]) / self.CELL) + 2):
                        self._grid[(gx, gy)].append(entry)

    def hits(self, a, b):
        """[(id дороги, точка пересечения, азимут оси в радианах, полуширина, синус угла)]."""
        lat0 = (a[1] + b[1]) / 2
        kx = 111_320 * math.cos(math.radians(lat0))

        def xy(p):
            return ((p[0] - a[0]) * kx, (p[1] - a[1]) * 111_320)

        bx, by = xy(b)
        length = math.hypot(bx, by)
        if length <= 0:
            return []
        reach = ZEBRA_REACH_METERS / length
        seen, out = set(), []
        cells = {(gx, gy)
                 for gx in range(int(min(a[0], b[0]) / self.CELL), int(max(a[0], b[0]) / self.CELL) + 1)
                 for gy in range(int(min(a[1], b[1]) / self.CELL), int(max(a[1], b[1]) / self.CELL) + 1)}
        for cell in sorted(cells):
            for key, p, q, half in self._grid.get(cell, ()):
                mark = (key, p[0], p[1], q[0], q[1])
                if mark in seen:
                    continue
                seen.add(mark)
                px, py = xy(p)
                qx, qy = xy(q)
                rx, ry = qx - px, qy - py
                denom = bx * ry - by * rx
                if abs(denom) < 1e-9:
                    continue
                t = (px * ry - py * rx) / denom          # вдоль перехода
                u = (px * by - py * bx) / denom          # вдоль оси дороги
                if not (-reach <= t <= 1 + reach and 0.0 <= u <= 1.0):
                    continue
                road_len = math.hypot(rx, ry)
                sine = abs(denom) / (length * road_len)
                point = (a[0] + bx * t / kx, a[1] + by * t / 111_320)
                out.append((key, point, math.atan2(rx, ry), half, sine))
        return out


# Стоп-линия — от той же оси, что и зебра. Светофор в OSM стоит где придётся
# (на тротуаре, на островке, посреди узла), и линия по его азимуту и ширине
# записи выходила косой, через островок и за кромку (Чорсу, 06.10.2026).
# Теперь она строго поперёк своей проезжей, по её полотну, и если впереди по
# ходу есть зебра, — за STOP_BEFORE_ZEBRA_METERS до её ближнего края.
STOP_AXIS_REACH_METERS = 8.0
STOP_AXIS_DEGREES = 40.0
ZEBRA_DEPTH_METERS = 3.0
STOP_BEFORE_ZEBRA_METERS = 1.5
STOP_ZEBRA_BEHIND_METERS = 8.0
STOP_ZEBRA_AHEAD_METERS = 12.0


def _nearest_axis(fitter, point, bearing):
    """(точка на оси, азимут хода в радианах, полуширина) ближайшей попутной оси."""
    kx = 111_320 * math.cos(math.radians(point[1]))
    cell = (int(point[0] / fitter.CELL), int(point[1] / fitter.CELL))
    best = None
    for gx in range(cell[0] - 1, cell[0] + 2):
        for gy in range(cell[1] - 1, cell[1] + 2):
            for _key, a, b, half in fitter._grid.get((gx, gy), ()):
                ax, ay = (a[0] - point[0]) * kx, (a[1] - point[1]) * 111_320
                bx, by = (b[0] - point[0]) * kx, (b[1] - point[1]) * 111_320
                dx, dy = bx - ax, by - ay
                length = dx * dx + dy * dy
                if length == 0:
                    continue
                heading = math.degrees(math.atan2(dx, dy)) % 360
                off = abs((heading - bearing + 180) % 360 - 180)
                if off > 90:
                    heading = (heading + 180) % 360
                    off = 180 - off
                if off > STOP_AXIS_DEGREES:
                    continue
                t = max(0.0, min(1.0, -(ax * dx + ay * dy) / length))
                fx, fy = ax + t * dx, ay + t * dy
                distance = math.hypot(fx, fy)
                # Светофор стоит у кромки или на тротуаре: до оси широкой ленты
                # от него больше полуширины.
                if distance > max(STOP_AXIS_REACH_METERS, half + 3.0) or (best and best[0] <= distance):
                    continue
                best = (distance, (point[0] + fx / kx, point[1] + fy / 111_320),
                        math.radians(heading), half)
    return best[1:] if best else None


def fit_stop_line(line, bearing, fitter, zebra_centres, two_way=False):
    """Стоп-линия поперёк своей оси и перед зеброй; не нашлась ось — None (не рисуем:
    линия по одному азимуту светофора и выходила косой через узел)."""
    centre = ((line[0][0] + line[-1][0]) / 2, (line[0][1] + line[-1][1]) / 2)
    axis = _nearest_axis(fitter, centre, bearing)
    if axis is None:
        return None
    (lon, lat), heading, half = axis
    kx = 111_320 * math.cos(math.radians(lat))
    fx, fy = math.sin(heading), math.cos(heading)          # по ходу
    rx, ry = math.cos(heading), -math.sin(heading)          # вправо
    best = None
    cell = (int(lon / _SIGNAL_CELL), int(lat / _SIGNAL_CELL))
    for gx in range(cell[0] - 1, cell[0] + 2):
        for gy in range(cell[1] - 1, cell[1] + 2):
            for zx, zy in zebra_centres.get((gx, gy), ()):
                dx, dy = (zx - lon) * kx, (zy - lat) * 111_320
                along = dx * fx + dy * fy
                lateral = abs(dx * rx + dy * ry)
                if (-STOP_ZEBRA_BEHIND_METERS < along < STOP_ZEBRA_AHEAD_METERS
                        and lateral <= half + 1.0 and (best is None or along < best)):
                    best = along
    shift = 0.0
    if best is not None:
        shift = best - ZEBRA_DEPTH_METERS / 2 - STOP_BEFORE_ZEBRA_METERS
    reach = max(1.0, half - ZEBRA_EDGE_INSET_METERS)
    start = ZEBRA_EDGE_INSET_METERS if two_way else -reach

    def at(across):
        return (lon + (fx * shift + rx * across) / kx, lat + (fy * shift + ry * across) / 111_320)
    return [at(start), at(reach)]


def _line_bearing(line, flags):
    """Ход у стоп-линии двусторонней дороги: линия идёт от оси вправо по ходу."""
    a, b = line[0], line[-1]
    kx = 111_320 * math.cos(math.radians(a[1]))
    across = math.degrees(math.atan2((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320))
    return (across - 90) % 360


class StopIndex:
    """Стоп-линии по клеткам: где впереди по ходу стоп-линия своего подхода."""

    def __init__(self, lines):
        self._grid = defaultdict(list)
        for line in lines:
            self.add(line)

    def add(self, line):
        cx, cy = (line[0][0] + line[-1][0]) / 2, (line[0][1] + line[-1][1]) / 2
        self._grid[(int(cx / _SIGNAL_CELL), int(cy / _SIGNAL_CELL))].append(line)

    def ahead(self, point, bearing, width):
        """Метров по ходу до стоп-линии своего подхода (отрицательное — позади), или None.

        Точка turn:lanes в OSM обычно стоит в самом узле, уже за стоп-линией
        своего подхода. Поэтому первой ищется ближайшая линия ПОЗАДИ точки, и
        только если её нет — впереди: иначе ловилась стоп-линия встречного
        подхода через перекрёсток, и ряд уезжал в его середину (06.10.2026).
        """
        lon, lat = point
        kx = 111_320 * math.cos(math.radians(lat))
        fx, fy = math.sin(math.radians(bearing)), math.cos(math.radians(bearing))
        behind = ahead = None
        cell = (int(lon / _SIGNAL_CELL), int(lat / _SIGNAL_CELL))
        for gx in range(cell[0] - 1, cell[0] + 2):
            for gy in range(cell[1] - 1, cell[1] + 2):
                for a, b in self._grid.get((gx, gy), ()):
                    ax, ay = (a[0] - lon) * kx, (a[1] - lat) * 111_320
                    bx, by = (b[0] - lon) * kx, (b[1] - lat) * 111_320
                    # Линия поперёк хода: её направление почти перпендикулярно.
                    lx, ly = bx - ax, by - ay
                    length = math.hypot(lx, ly)
                    if length == 0 or abs(lx * fx + ly * fy) / length > 0.5:
                        continue
                    along = ((ax + bx) / 2) * fx + ((ay + by) / 2) * fy
                    if not -ARROW_STOP_BEHIND_METERS <= along <= ARROW_STOP_REACH_METERS:
                        continue
                    # Ось ряда пересекает линию (с запасом на ширину ряда).
                    la = ax * fy - ay * fx
                    lb = bx * fy - by * fx
                    if min(la, lb) > width / 2 + 1.0 or max(la, lb) < -width / 2 - 1.0:
                        continue
                    if along <= ARROW_STOP_SAME_POINT_METERS:
                        if behind is None or along > behind:
                            behind = along
                    elif ahead is None or along < ahead:
                        ahead = along
        return behind if behind is not None else ahead


    def passed(self, point, bearing, width, reach):
        """Позади точки по ходу, ближе `reach` м, лежит линия поперёк ряда."""
        return self._crossing(point, bearing, width, -reach, -ARROW_HALF_LENGTH_METERS)

    def before(self, point, bearing, width, reach):
        """Впереди точки по ходу, ближе `reach` м, лежит линия поперёк ряда."""
        return self._crossing(point, bearing, width, ARROW_HALF_LENGTH_METERS, reach)

    def _crossing(self, point, bearing, width, low, high):
        lon, lat = point
        kx = 111_320 * math.cos(math.radians(lat))
        fx, fy = math.sin(math.radians(bearing)), math.cos(math.radians(bearing))
        cell = (int(lon / _SIGNAL_CELL), int(lat / _SIGNAL_CELL))
        for gx in range(cell[0] - 1, cell[0] + 2):
            for gy in range(cell[1] - 1, cell[1] + 2):
                for a, b in self._grid.get((gx, gy), ()):
                    ax, ay = (a[0] - lon) * kx, (a[1] - lat) * 111_320
                    bx, by = (b[0] - lon) * kx, (b[1] - lat) * 111_320
                    lx, ly = bx - ax, by - ay
                    length = math.hypot(lx, ly)
                    if length == 0 or abs(lx * fx + ly * fy) / length > 0.5:
                        continue
                    along = ((ax + bx) / 2) * fx + ((ay + by) / 2) * fy
                    if not low <= along <= high:
                        continue
                    la = ax * fy - ay * fx
                    lb = bx * fy - by * fx
                    if min(la, lb) > width / 2 or max(la, lb) < -width / 2:
                        continue
                    return True
        return False


ARROW_STOP_REACH_METERS = 60.0
ARROW_STOP_BEHIND_METERS = 40.0
ARROW_STOP_SAME_POINT_METERS = 3.0
# Ряд, за которым (позади по ходу) ближе этого стоит стоп-линия или зебра, а
# впереди своей стоп-линии нет, — стоит уже в перекрёстке: ряд ↑↑↑↑ ложился
# между зеброй и узлом, поверх светофора (снимок CarPlay 13.10.2026).
ARROW_PASSED_REACH_METERS = 30.0


def row_past_stop(row, bearing, stops, crossings):
    """Ряд стоит за стоп-линией или зеброй своего подхода, а не перед ними."""
    if not row:
        return False
    lon = sum(p[0] for p, _props in row) / len(row)
    lat = sum(p[1] for p, _props in row) / len(row)
    kx = 111_320 * math.cos(math.radians(lat))
    first, last = row[0][0], row[-1][0]
    # Ширина ряда — от крайней стрелки до крайней плюс полоса.
    width = (math.hypot((last[0] - first[0]) * kx, (last[1] - first[1]) * 111_320)
             + max(props.get("lw", 3.0) for _p, props in row))
    if stops.before((lon, lat), bearing, width, ARROW_STOP_REACH_METERS):
        return False
    return any(index.passed((lon, lat), bearing, width, ARROW_PASSED_REACH_METERS)
               for index in (stops, crossings))


TREE_SIZES = 4


def tree_size(point):
    """Класс размера кроны 0…3 — от координаты, одинаково при каждой сборке."""
    key = int(round(point[0] * 1e6)) * 73_856_093 ^ int(round(point[1] * 1e6)) * 19_349_663
    return key % TREE_SIZES


def node_zebra_line(flags, point):
    """Поперечная линия зебры-узла — по его азимуту и ширине (как road_paint)."""
    lon, lat = point
    width = point_width(flags)
    angle = math.radians(point_azimuth(flags))
    kx = 111_320 * math.cos(math.radians(lat))
    return [(lon - math.cos(angle) * width / 2 / kx, lat + math.sin(angle) * width / 2 / 111_320),
            (lon + math.cos(angle) * width / 2 / kx, lat - math.sin(angle) * width / 2 / 111_320)]


TREE_CROWN_RADII = (1.9, 2.3, 2.7, 3.1)
TREE_CROWN_SIDES = 16


def tree_crown(point, size, share=1.0, radius=None, sides=TREE_CROWN_SIDES, phase=0.0):
    """Кольцо вокруг точки дерева: радиус кроны по классу размера (× share), метры.

    phase — поворот на долю грани."""
    lon, lat = point
    if radius is None:
        radius = TREE_CROWN_RADII[size % len(TREE_CROWN_RADII)] * share
    kx = 111_320 * math.cos(math.radians(lat))
    ring = [(lon + radius * math.cos(2 * math.pi * (i + phase) / sides) / kx,
             lat + radius * math.sin(2 * math.pi * (i + phase) / sides) / 111_320)
            for i in range(sides)]
    return ring + ring[:1]


TREE_TRUNK_METERS = 2.2
TREE_TRUNK_RADIUS = 0.25
TREE_CROWN_HEIGHTS = (4.5, 5.5, 6.5, 7.5)
# Ярусы кроны по профилю эллипсоида: радиус яруса = R·√(1 − z²), где z — его
# середина от центра кроны. Четыре резких ступени в наклоне читались колючей
# «шишкой» (07.10.2026); шесть по эллипсу — округлой кроной.
TREE_TIER_COUNT = 5
TREE_TIERS = tuple(
    (round(max(0.32, math.sqrt(max(0.0, 1 - ((i + 0.5) / TREE_TIER_COUNT * 2 - 1) ** 2))), 3),
     round(i / TREE_TIER_COUNT, 3), round((i + 1) / TREE_TIER_COUNT, 3))
    for i in range(TREE_TIER_COUNT))


# Досаженное дерево парка (tree_planting, 30.A) — легче дерева OSM: их в
# парке сотни на тайл, а каждая вершина — байты офлайн-региона. Три яруса
# по тому же эллипсу и десять граней вместо пяти и шестнадцати, ствол
# четырёхгранный: в роще из-под крон видно лишь его тень. Номер яруса
# пересчитан в шкалу пяти — тон кроны в стиле тот же.
PLANTED_TIER_COUNT = 3
PLANTED_TIERS = tuple(
    (round(max(0.32, math.sqrt(max(0.0, 1 - ((i + 0.5) / PLANTED_TIER_COUNT * 2 - 1) ** 2))), 3),
     round(i / PLANTED_TIER_COUNT, 3), round((i + 1) / PLANTED_TIER_COUNT, 3))
    for i in range(PLANTED_TIER_COUNT))
PLANTED_SIDES = 10


def tree_tiers(point, size, planted=False):
    """[(кольцо, свойства)] — ствол и ярусы кроны с высотами в метрах."""
    crown = TREE_CROWN_HEIGHTS[size % len(TREE_CROWN_HEIGHTS)]
    tiers, sides = (PLANTED_TIERS, PLANTED_SIDES) if planted else (TREE_TIERS, TREE_CROWN_SIDES)
    out = [(tree_crown(point, size, radius=TREE_TRUNK_RADIUS, sides=4 if planted else 6),
            {"crown": True, "trunk": True, "base": 0.0, "top": TREE_TRUNK_METERS + 0.3})]
    for index, (share, low, high) in enumerate(tiers):
        # Соседние ярусы повёрнуты на полграни: рёбра не встают в одну
        # вертикаль, и крона в наклоне не читается гранёной колонной.
        phase = 0.5 * (index % 2)
        if planted:
            out.append((tree_crown(point, size, share, sides=sides, phase=phase),
                        {"crown": True, "tier": round(index * (TREE_TIER_COUNT - 1) / (len(tiers) - 1)),
                         "base": round(TREE_TRUNK_METERS + low * crown, 2),
                         "top": round(TREE_TRUNK_METERS + high * crown, 2)}))
            continue
        # Низ кроны — в тени, верх — на свету: номер яруса стиль переводит в тон.
        out.append((tree_crown(point, size, share, phase=phase),
                    {"crown": True, "tier": index, "base": round(TREE_TRUNK_METERS + low * crown, 2),
                     "top": round(TREE_TRUNK_METERS + high * crown, 2)}))
    return out


# Плавный стык: где лента продолжается лентой другой ширины (эстакада сходит
# на землю, развилка, смена числа полос), кромка «прыгала» ступенькой поперёк
# проспекта (Бунёдкор, 07.10.2026). Обе ленты у стыка сходятся к средней
# ширине клином длиной TAPER_METERS, ступенями по TAPER_STEPS.
TAPER_METERS = 30.0
# Пять ступеней на 30 м (по 6 м): короче 6 м квантование MVT-сетки (0,3 м)
# наклоняет локальную ось отрезка на 3–4° и кривит стоящие на нём стрелки полос.
TAPER_STEPS = 5
TAPER_MIN_DIFF_METERS = 1.5
TAPER_MAX_DEGREES = 25.0


def taper_targets(roads, widths):
    """{id(ленты): (ширина у начала или None, ширина у конца или None)} — к какой
    ширине сходиться у стыка с продолжением другой ширины."""
    def width_of(road):
        return widths.get(id(road)) or road_width_meters(road[0], lanes_of(road[1]))

    def heading(a, b):
        kx = math.cos(math.radians(a[1]))
        return math.degrees(math.atan2((b[0] - a[0]) * kx, b[1] - a[1])) % 360

    incidents = defaultdict(list)
    for road in roads:
        if road[0] > 5 or len(road[2]) < 2:
            continue
        incidents[(round(road[2][0][0], 6), round(road[2][0][1], 6))].append((road, True))
        incidents[(round(road[2][-1][0], 6), round(road[2][-1][1], 6))].append((road, False))
    out = {}
    for key, here in incidents.items():
        # Обычный стык (2 основных конца) или прямой проспект с примыканием одного
        # узкого съезда (*_link): съезд не должен превращать смену полос в ступеньку.
        main = [(r, at_start) for r, at_start in here if not (r[1] & FLAG_LINK)]
        if len(main) != 2 or len(here) > 3:
            continue
        (a, a_start), (b, b_start) = main
        if a is b:
            continue
        # Односторонние ленты стыкуются строго конец к началу.
        if (a[1] & FLAG_ONEWAY or b[1] & FLAG_ONEWAY) and a_start == b_start:
            continue
        # Векторы наружу из стыка у продолжения смотрят в противоположные стороны (~180°).
        ha = heading(a[2][0], a[2][1]) if a_start else heading(a[2][-1], a[2][-2])
        hb = heading(b[2][0], b[2][1]) if b_start else heading(b[2][-1], b[2][-2])
        straight = abs((hb - ha + 180) % 360 - 180)
        turn = abs(180.0 - straight)
        wa, wb = width_of(a), width_of(b)
        if turn > TAPER_MAX_DEGREES or abs(wa - wb) < TAPER_MIN_DIFF_METERS:
            continue
        middle = round((wa + wb) / 2, 1)
        out.setdefault(id(a), [None, None])[0 if a_start else 1] = middle
        out.setdefault(id(b), [None, None])[0 if b_start else 1] = middle
    return out


def _cut(points, distance):
    """(до distance м, после) — ломаная, разрезанная на расстоянии от начала."""
    kx = 111_320 * math.cos(math.radians(points[0][1]))
    walked = 0.0
    for i, (a, b) in enumerate(zip(points, points[1:])):
        step = math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320)
        if walked + step >= distance and step > 0:
            t = (distance - walked) / step
            mid = (a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t)
            return points[:i + 1] + [mid], [mid] + points[i + 1:]
        walked += step
    return points, [points[-1]]


def _length(points):
    kx = 111_320 * math.cos(math.radians(points[0][1]))
    return sum(math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320)
               for a, b in zip(points, points[1:]))


def tapered_pieces(road, width, target):
    """[(кусок, ширина)]: у концов со стыком — ступени от средней ширины к своей."""
    points = road[2]
    if not target or len(points) < 2:
        return [(points, width)]
    start, end = target
    length = _length(points)
    reach = min(TAPER_METERS, length / (2 if start is not None and end is not None else 1.5))
    if reach < 4.0:
        return [(points, width)]
    step = reach / TAPER_STEPS
    head, tail = [], []
    rest = points
    if start is not None:
        for k in range(TAPER_STEPS):
            piece, rest = _cut(rest, step)
            share = (k + 0.5) / TAPER_STEPS
            head.append((piece, round(start + (width - start) * share, 1)))
    if end is not None:
        remaining = _length(rest)
        body, rest_tail = _cut(rest, max(0.0, remaining - reach))
        rest = body
        for k in range(TAPER_STEPS):
            piece, rest_tail = _cut(rest_tail, step)
            share = (k + 0.5) / TAPER_STEPS
            tail.append((piece, round(width + (end - width) * share, 1)))
    middle = [(rest, width)] if len(rest) >= 2 and _length(rest) > 0.5 else []
    return [(p, w) for p, w in head + middle + tail if len(p) >= 2]


BRIDGE_JOIN_MAX_TURN_DEGREES = 30.0


def bridge_chains(roads, widths, overlap=None):
    """(id склеенных кусков, [(лента-цепочка, ширина)]) — мосты одной линией.

    Мост в OSM режется на куски (опоры, смена числа полос, слияния), и каждый
    кусок был отдельной линией с прямыми торцами: на изломе между кусками
    оставался клин, сквозь который видны тень и ограждение, — поперечные швы
    через весь настил (эстакада Малой кольцевой, мост Урда, 23.10.2026).
    Клеим куски одного моста одного класса, направления и ширины, стыкующиеся
    продолжением (в узле ровно два таких конца, излом не круче 30°). Ленту
    внутри чужого асфальта (inner) не трогаем — у неё свои правила рисования.
    """
    widths = widths or {}

    def key(point):
        return (round(point[0], 6), round(point[1], 6))

    def heading(a, b):
        kx = math.cos(math.radians(a[1]))
        return math.degrees(math.atan2((b[0] - a[0]) * kx, b[1] - a[1])) % 360

    def width_of(road):
        return round(widths.get(id(road)) or road_width_meters(road[0], lanes_of(road[1])), 1)

    candidates = [road for road in roads
                  if road[0] <= 7 and road[1] & FLAG_BRIDGE and len(road[2]) >= 2
                  and not (overlap is not None and inner_share(road, overlap) >= INNER_ROAD_SHARE)]
    ends = defaultdict(list)
    for road in candidates:
        ends[key(road[2][0])].append((road, True))
        ends[key(road[2][-1])].append((road, False))

    def signature(road):
        return (road[0], bool(road[1] & FLAG_ONEWAY), bool(road[1] & FLAG_LEVEL_UP), width_of(road))

    def partner(road, at_start):
        here = ends[key(road[2][0] if at_start else road[2][-1])]
        if len(here) != 2:
            return None
        other, other_start = here[0] if here[1][0] is road else here[1]
        if other is road or signature(other) != signature(road):
            return None
        if road[1] & FLAG_ONEWAY and other_start == at_start:
            return None
        pts = road[2]
        ours = heading(pts[1], pts[0]) if at_start else heading(pts[-2], pts[-1])
        o = other[2]
        theirs = heading(o[0], o[1]) if other_start else heading(o[-1], o[-2])
        if abs((theirs - ours + 180) % 360 - 180) > BRIDGE_JOIN_MAX_TURN_DEGREES:
            return None
        return other, other_start

    merged, out, seen = set(), [], set()
    for road in candidates:
        if id(road) in seen:
            continue
        # Идём назад до начала цепочки, потом вперёд, собирая точки.
        start, at_start, guard = road, True, 0
        while guard < len(candidates):
            found = partner(start, at_start)
            if found is None or id(found[0]) in seen or found[0] is road and guard:
                break
            other, other_start = found
            start, at_start = other, not other_start
            guard += 1
            if start is road:
                break
        chain, points = [], None
        current, forward = start, at_start      # at_start=True — цепочка начинается с начала куска
        while current is not None and id(current) not in seen:
            seen.add(id(current))
            chain.append(current)
            pts = list(current[2]) if forward else list(reversed(current[2]))
            points = pts if points is None else points + pts[1:]
            found = partner(current, not forward)
            if found is None:
                break
            current, other_start = found
            forward = other_start
        if len(chain) < 2:
            continue
        first = chain[0]
        merged.update(id(piece) for piece in chain)
        name = next((piece[3] for piece in chain if len(piece) > 3 and piece[3]), "")
        out.append(((first[0], first[1], points, name), width_of(first)))
    return merged, out


# Портал тоннеля (раздел 6 плана 13.11): короткая тёмная черта поперёк ленты
# там, где автомобильный тоннель стыкуется с наземной дорогой.
KIND_TUNNEL_PORTAL = 17
PORTAL_INSET_METERS = 0.6      # чуть внутрь тоннеля: круглый торец наземной ленты его не закрывает
PORTAL_OVERHANG_METERS = 0.5   # за кромку с каждой стороны — черта читается шире полотна
PORTAL_HEADING_METERS = 6.0    # направление тоннеля — по хорде, а не по первому отрезку
# Портал — у улиц tertiary и старше: в классах 6–7 «тоннели» Ташкента — проезды
# сквозь дом (building_passage), въезды в подземные гаражи и ошибочные culvert;
# 255 тёмных черт по дворам вместо полутора десятков на настоящих тоннелях.
PORTAL_MAX_CLASS = 5


def tunnel_portals(roads, widths=None, tapers=None):
    """[линия поперёк] — порталы автомобильных тоннелей.

    Портал — конец тоннеля, в который упирается наземная дорога и не входит
    другой кусок того же тоннеля (тоннель в OSM режут на куски, их стыки —
    не порталы).
    """
    widths = widths or {}

    def key(point):
        return (round(point[0], 6), round(point[1], 6))

    ground, tunnel_ends = set(), defaultdict(int)
    for road in roads:
        code, flags, points = road[0], road[1], road[2]
        if code > 7 or len(points) < 2:
            continue
        for end in (points[0], points[-1]):
            if flags & FLAG_TUNNEL:
                tunnel_ends[key(end)] += 1
            elif not flags & FLAG_BRIDGE:
                ground.add(key(end))
    out = []
    for road in roads:
        code, flags, points = road[0], road[1], road[2]
        if code > PORTAL_MAX_CLASS or len(points) < 2 or not flags & FLAG_TUNNEL:
            continue
        width = widths.get(id(road)) or road_width_meters(code, lanes_of(flags))
        # Ширина у самого конца — нарисованная: лента сходится к соседу ступенями.
        pieces = tapered_pieces(road, width, (tapers or {}).get(id(road)))
        for run, end_width in ((points, pieces[0][1]), (points[::-1], pieces[-1][1])):
            half = end_width / 2.0
            end = run[0]
            if key(end) not in ground or tunnel_ends[key(end)] != 1:
                continue
            kx = 111_320 * math.cos(math.radians(end[1]))
            inward = _walk_along(run, 0, 0.0, PORTAL_HEADING_METERS)
            dx, dy = (inward[0] - end[0]) * kx, (inward[1] - end[1]) * 111_320
            length = math.hypot(dx, dy)
            if length < 1.0:
                continue
            fx, fy = dx / length, dy / length
            cx, cy = end[0] + fx * PORTAL_INSET_METERS / kx, end[1] + fy * PORTAL_INSET_METERS / 111_320
            reach = half + PORTAL_OVERHANG_METERS
            out.append([(cx - fy * reach / kx, cy + fx * reach / 111_320),
                        (cx + fy * reach / kx, cy - fx * reach / 111_320)])
    return out


INNER_ROAD_SHARE = 0.6
INNER_STEP_METERS = 4.0


def inner_share(road, overlap):
    """Доля точек оси ленты, лежащих на ЧУЖОЙ ленте того же уровня."""
    points = road[2]
    if len(points) < 2:
        return 0.0
    kx = 111_320 * math.cos(math.radians(points[0][1]))
    total = inside = 0
    for a, b in zip(points, points[1:]):
        length = math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320)
        steps = max(1, int(length / INNER_STEP_METERS))
        for i in range(steps):
            p = (a[0] + (b[0] - a[0]) * i / steps, a[1] + (b[1] - a[1]) * i / steps)
            total += 1
            inside += overlap.foreign(p, road)
    return inside / total if total else 0.0


REGULATED_REACH_METERS = 45.0      # светофор от центра узла — узел регулируемый
ZEBRA_CENTRE_REACH_METERS = 45.0   # зебра от центра узла — устье его подхода
STOP_EXISTS_METERS = 18.0


def _regulated(centre, signals):
    lon, lat = centre
    kx = 111_320 * math.cos(math.radians(lat))
    cell = (int(lon / _SIGNAL_CELL), int(lat / _SIGNAL_CELL))
    for gx in range(cell[0] - 1, cell[0] + 2):
        for gy in range(cell[1] - 1, cell[1] + 2):
            for slon, slat, _b in signals.get((gx, gy), ()):
                if math.hypot((slon - lon) * kx, (slat - lat) * 111_320) <= REGULATED_REACH_METERS:
                    return True
    return False


def _nearest_centre(point, centres):
    lon, lat = point
    kx = 111_320 * math.cos(math.radians(lat))
    cell = (int(lon / _SIGNAL_CELL), int(lat / _SIGNAL_CELL))
    best = None
    for gx in range(cell[0] - 1, cell[0] + 2):
        for gy in range(cell[1] - 1, cell[1] + 2):
            for cx, cy in centres.get((gx, gy), ()):
                d = math.hypot((cx - lon) * kx, (cy - lat) * 111_320)
                if best is None or d < best[0]:
                    best = (d, (cx, cy))
    return best


def approach_stop_lines(zebras, fitter, signals, centres, known):
    """Стоп-линии перед зебрами регулируемых узлов, где своей нет.

    Зебра у регулируемого узла — надёжный признак устья подхода: стоп-линия
    встаёт перед ней по ходу К узлу, поперёк своей ленты; у двусторонней —
    на правую половину. Поиск подхода по центру узла ставил линии и на
    выездах (стрелок за стоп-линией 12 → 97 на 1000, 07.10.2026).
    zebras — fit_zebras(..., with_meta=True).
    """
    out = []
    oneway = getattr(fitter, "oneway", {})
    for line, _marked, key, point, heading, half in zebras:
        hit = _nearest_centre(point, centres)
        if not hit or hit[0] > ZEBRA_CENTRE_REACH_METERS or not _regulated(hit[1], signals):
            continue
        kx = 111_320 * math.cos(math.radians(point[1]))
        vx, vy = (hit[1][0] - point[0]) * kx, (hit[1][1] - point[1]) * 111_320
        axis = (math.sin(heading), math.cos(heading))          # ход ленты (ось a→b)
        # Только односторонние ленты: у двусторонней «к узлу» по одной оси не
        # определить надёжно, и линия вставала на выезде (стрелок за
        # стоп-линией 12 → 20 на 1000, 07.10.2026).
        if not oneway.get(key):
            continue
        directions = [1]
        for sign in directions:
            fx, fy = axis[0] * sign, axis[1] * sign
            if vx * fx + vy * fy <= 0:
                continue                                       # от узла — выезд
            back = ZEBRA_DEPTH_METERS / 2 + STOP_BEFORE_ZEBRA_METERS
            spot = (point[0] - fx * back / kx, point[1] - fy * back / 111_320)
            bearing = math.degrees(math.atan2(fx, fy)) % 360
            existing = known.ahead(spot, bearing, half * 2)
            if existing is not None and abs(existing) < STOP_EXISTS_METERS:
                continue
            rx, ry = fy, -fx                                   # вправо по ходу
            reach = max(1.0, half - ZEBRA_EDGE_INSET_METERS)
            start = ZEBRA_EDGE_INSET_METERS if sign and not oneway.get(key) else -reach
            stop = [(spot[0] + rx * start / kx, spot[1] + ry * start / 111_320),
                    (spot[0] + rx * reach / kx, spot[1] + ry * reach / 111_320)]
            out.append(stop)
            known.add(stop)
    return out


SUPERSEDE_METERS = 45.0


def _superseded(line, fresh):
    """Стоп-линия, за которой на том же подходе (до SUPERSEDE_METERS) стоит
    новая — перед зеброй."""
    a, b = line[0], line[-1]
    kx = 111_320 * math.cos(math.radians(a[1]))
    centre = ((a[0] + b[0]) / 2, (a[1] + b[1]) / 2)
    across = math.degrees(math.atan2((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320))
    width = math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320)
    for bearing in ((across - 90) % 360, (across + 90) % 360):
        ahead = fresh.ahead(centre, bearing, width)
        if ahead is not None and 2.0 < ahead <= SUPERSEDE_METERS:
            return True
    return False


# Полоса тротуара выключена по решению владельца (07.10.2026, снова 16.12.2026:
# «тротуары нам не нужны»). Код оставлен — включается этим флагом.
SIDEWALKS_ENABLED = False
SIDEWALK_MIN_CODE, SIDEWALK_MAX_CODE = 2, 5
SIDEWALK_GAP_METERS = 0.35       # от кромки асфальта — бордюр
SIDEWALK_WIDTH_METERS = 2.6
SIDEWALK_CLEAR_METERS = 9.0      # дальше кромки: другая лента ближе — это разделительная
SIDEWALK_STEP_METERS = 4.0
SIDEWALK_MIN_RUN_METERS = 16.0


def sidewalk_bands(road, half, overlap, mask):
    """Кольца полосы тротуара по обе стороны ленты (только свободные участки)."""
    from build_roads import simplify
    points = road[2]
    if len(points) < 2:
        return []
    lat0 = points[0][1]
    kx = 111_320 * math.cos(math.radians(lat0))
    samples = []                       # (точка, единичная нормаль вправо)
    for a, b in zip(points, points[1:]):
        dx, dy = (b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320
        length = math.hypot(dx, dy)
        if length <= 0:
            continue
        nx, ny = dy / length, -dx / length
        steps = max(1, int(length / SIDEWALK_STEP_METERS))
        for k in range(steps + (1 if b is points[-1] else 0)):
            t = k / steps
            samples.append(((a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t), (nx, ny)))
    inner = half + SIDEWALK_GAP_METERS
    outer = inner + SIDEWALK_WIDTH_METERS

    def at(p, n, d, side):
        return (p[0] + n[0] * d * side / kx, p[1] + n[1] * d * side / 111_320)

    rings = []
    for side in (1, -1):
        run = []

        def flush():
            if len(run) >= 2 and len(run) * SIDEWALK_STEP_METERS >= SIDEWALK_MIN_RUN_METERS:
                near = simplify([at(p, n, inner, side) for p, n in run], 0.25 / 111_320)
                far = simplify([at(p, n, outer, side) for p, n in run], 0.25 / 111_320)
                rings.append(near + list(reversed(far)))
        for p, n in samples:
            mid = at(p, n, (inner + outer) / 2, side)
            probe = at(p, n, half + SIDEWALK_CLEAR_METERS, side)
            free = (not mask._covers_area(mid) and not overlap.foreign(mid, road)
                    and not overlap.foreign(probe, road))
            if free:
                run.append((p, n))
            else:
                flush()
                run = []
        flush()
    return rings


CORNER_SIDEWALK_STEP_METERS = 1.5
CORNER_SIDEWALK_MIN_RUN_METERS = 3.0


def corner_sidewalk(line, asphalt):
    """Кольца тротуара справа от бордюра угла (асфальт у бордюра слева)."""
    from build_roads import simplify
    if len(line) < 2:
        return []
    kx = 111_320 * math.cos(math.radians(line[0][1]))
    samples = []
    for a, b in zip(line, line[1:]):
        dx, dy = (b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320
        length = math.hypot(dx, dy)
        if length <= 0:
            continue
        nx, ny = dy / length, -dx / length            # нормаль вправо по ходу
        steps = max(1, int(length / CORNER_SIDEWALK_STEP_METERS))
        for k in range(steps + (1 if b is line[-1] else 0)):
            t = k / steps
            samples.append(((a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t), (nx, ny)))
    inner = SIDEWALK_GAP_METERS
    outer = inner + SIDEWALK_WIDTH_METERS

    def at(p, n, d):
        return (p[0] + n[0] * d / kx, p[1] + n[1] * d / 111_320)

    rings, run = [], []

    def flush():
        if len(run) >= 2 and (len(run) - 1) * CORNER_SIDEWALK_STEP_METERS >= CORNER_SIDEWALK_MIN_RUN_METERS:
            near = simplify([at(p, n, inner) for p, n in run], 0.25 / 111_320)
            far = simplify([at(p, n, outer) for p, n in run], 0.25 / 111_320)
            rings.append(near + list(reversed(far)))
    for p, n in samples:
        if not any(asphalt._covers_area(at(p, n, d)) for d in (inner, (inner + outer) / 2, outer)):
            run.append((p, n))
        else:
            flush()
            run = []
    flush()
    return rings


BARRIER_THICK_METERS = 0.45


def barrier_strips(points, half):
    """Две узкие полосы по кромкам ленты: [кольцо слева, кольцо справа]."""
    lat0 = points[0][1]
    kx = 111_320 * math.cos(math.radians(lat0))
    normals = []
    for i in range(len(points)):
        a = points[max(0, i - 1)]
        b = points[min(len(points) - 1, i + 1)]
        dx, dy = (b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320
        length = math.hypot(dx, dy) or 1.0
        normals.append((dy / length, -dx / length))
    out = []
    for side in (1, -1):
        inner = [(p[0] + n[0] * side * (half - 0.1) / kx, p[1] + n[1] * side * (half - 0.1) / 111_320)
                 for p, n in zip(points, normals)]
        outer = [(p[0] + n[0] * side * (half - 0.1 + BARRIER_THICK_METERS) / kx,
                  p[1] + n[1] * side * (half - 0.1 + BARRIER_THICK_METERS) / 111_320)
                 for p, n in zip(points, normals)]
        out.append(inner + list(reversed(outer)))
    return out


class RoadAxes:
    """Оси дорог по клеткам: близко ли точка к оси (в метрах)."""

    CELL = 0.0005
    # Запас вокруг площадок, в клетках: near() смотрит ±1 клетку от точки, а
    # точки мест лежат в контуре или в паре метров за ним.
    AROUND_PAD = 3

    def __init__(self, roads, around=None):
        """around — контуры, у которых будут спрашивать (парковки).

        Сетка по осям всей страны с клеткой 50 м — гигабайты, а спрашивают её
        только у площадок. С around клетки вдали от них не заводятся; ответы
        в заведённых клетках те же, порядок отрезков тот же (07.10.2026).
        """
        self._grid = defaultdict(list)
        allowed = None
        if around is not None:
            allowed = set()
            pad = self.AROUND_PAD
            for ring in around:
                if not ring:
                    continue
                lons = [p[0] for p in ring]
                lats = [p[1] for p in ring]
                for gx in range(int(min(lons) / self.CELL) - pad, int(max(lons) / self.CELL) + pad + 1):
                    for gy in range(int(min(lats) / self.CELL) - pad, int(max(lats) / self.CELL) + pad + 1):
                        allowed.add((gx, gy))
        for road in roads:
            for a, b in zip(road[2], road[2][1:]):
                entry = (a, b, road[0])   # один на отрезок — см. OverlapIndex
                for gx in range(int(min(a[0], b[0]) / self.CELL), int(max(a[0], b[0]) / self.CELL) + 1):
                    for gy in range(int(min(a[1], b[1]) / self.CELL), int(max(a[1], b[1]) / self.CELL) + 1):
                        if allowed is None or (gx, gy) in allowed:
                            self._grid[(gx, gy)].append(entry)

    def near(self, point, meters):
        cell = (int(point[0] / self.CELL), int(point[1] / self.CELL))
        for gx in range(cell[0] - 1, cell[0] + 2):
            for gy in range(cell[1] - 1, cell[1] + 2):
                for a, b, _code in self._grid.get((gx, gy), ()):
                    if _point_segment_m(point, a, b) <= meters:
                        return True
        return False

    def aisles_in(self, ring):
        """Отрезки проездов (service/жилые) с серединой внутри контура."""
        lons = [p[0] for p in ring]
        lats = [p[1] for p in ring]
        seen, out = set(), []
        for gx in range(int(min(lons) / self.CELL), int(max(lons) / self.CELL) + 1):
            for gy in range(int(min(lats) / self.CELL), int(max(lats) / self.CELL) + 1):
                for a, b, code in self._grid.get((gx, gy), ()):
                    mark = (a[0], a[1], b[0], b[1])
                    if code < 6 or mark in seen:
                        continue
                    seen.add(mark)
                    if _inside(((a[0] + b[0]) / 2, (a[1] + b[1]) / 2), ring):
                        out.append((a, b))
        return out


def zebra_centre_grid(zebras):
    grid = defaultdict(list)
    for line, _marked in zebras:
        cx, cy = (line[0][0] + line[-1][0]) / 2, (line[0][1] + line[-1][1]) / 2
        grid[(int(cx / _SIGNAL_CELL), int(cy / _SIGNAL_CELL))].append((cx, cy))
    return grid


def fit_zebras(crossings, fitter, with_meta=False):
    """Зебры поперёк проезжих: [((точка, точка), размечена ли)]."""
    candidates = []
    for group, (line, marked) in enumerate(crossings):
        found = []
        for a, b in zip(line, line[1:]):
            found.extend(fitter.hits(a, b))
        # Переход в OSM часто кончается на разделительной: у двойной проезжей
        # зебра была только на одной ленте (Навои у Драмтеатра, 07.10.2026).
        # Продлеваем линию за концы — но берём только встречную ленту ТОЙ ЖЕ
        # улицы, не первую попавшуюся дорогу.
        named = {fitter.names.get(hit[0]) for hit in found} - {"", None}
        if named and len(line) >= 2:
            seen = {hit[0] for hit in found}
            for tip, before in ((line[-1], line[-2]), (line[0], line[1])):
                far = _extend(before, tip, ZEBRA_EXTEND_METERS)
                for hit in fitter.hits(tip, far):
                    if hit[0] not in seen and fitter.names.get(hit[0]) in named:
                        found.append(hit)
                        seen.add(hit[0])
        for key, point, heading, half, sine in found:
            candidates.append((key, point, heading, half, sine, bool(marked), group))
    # На одном подходе один переход: размеченный и самый поперечный — первым.
    candidates.sort(key=lambda c: (not c[5], -c[4], c[1][0], c[1][1]))
    # Переход через двойную проезжую — одна полоса зебры: куски одной линии
    # OSM на параллельных лентах выстраиваются поперёк первой. Наискосок
    # проведённая линия давала две зебры со сдвигом, и двойная жёлтая шла
    # между ними насквозь (Беруни у Чорсу, 06.10.2026).
    anchors = {}
    aligned = []
    for key, point, heading, half, sine, marked, group in candidates:
        anchor = anchors.get(group)
        if anchor is None:
            anchors[group] = (point, heading)
        elif abs(math.sin(heading - anchor[1])) < ZEBRA_PARALLEL_SINE:
            kx = 111_320 * math.cos(math.radians(point[1]))
            fx, fy = math.sin(heading), math.cos(heading)
            shift = (anchor[0][0] - point[0]) * kx * fx + (anchor[0][1] - point[1]) * 111_320 * fy
            proposed = (point[0] + fx * shift / kx, point[1] + fy * shift / 111_320)
            # Выравнивание не должно продолжать ось за конец сегмента или
            # выносить зебру за изгиб дороги. Снова пересекаем реальную ось
            # своей ленты; если пересечения нет, сохраняем исходный переход.
            across = _zebra_line(proposed, heading, half + ZEBRA_REACH_METERS)
            matches = [hit for hit in fitter.hits(*across) if hit[0] == key
                       and abs(math.sin(hit[2] - heading)) < ZEBRA_PARALLEL_SINE]
            if matches:
                hit = min(matches, key=lambda h: _point_segment_m(h[1], proposed, proposed))
                _, point, heading, half, _ = hit
        aligned.append((key, point, heading, half, sine, marked))
    aligned = _align_across_carriageways(aligned, fitter.names, fitter)
    kept = []
    for key, point, heading, half, sine, marked in aligned:
        kx = 111_320 * math.cos(math.radians(point[1]))
        if any(other[0] == key and math.hypot((other[1][0] - point[0]) * kx,
                                              (other[1][1] - point[1]) * 111_320) < ZEBRA_SAME_APPROACH_METERS
               for other in kept):
            continue
        # Наложенные ленты (поворотная полоса поверх проспекта, связка внутри
        # узла) пересекаются той же линией в одном месте: зебра, чей центр
        # лежит на теле уже поставленной, — дубль (11 % зебр Ташкента).
        line = _zebra_line(point, heading, half)
        if any(_point_segment_m(point, other[6][0], other[6][1]) < ZEBRA_BODY_CLEAR_METERS
               or _point_segment_m(other[1], line[0], line[1]) < ZEBRA_BODY_CLEAR_METERS
               for other in kept):
            continue
        kept.append((key, point, heading, half, sine, marked, line))
    if with_meta:
        return [(other[6], other[5], other[0], other[1], other[2], other[3]) for other in kept]
    return [(other[6], other[5]) for other in kept]


ZEBRA_BODY_CLEAR_METERS = 3.0
ZEBRA_EXTEND_METERS = 30.0
# Переход через проспект часто нанесён в OSM двумя точками или двумя линиями —
# по одной на каждую ленту, — и зебры вставали ступенькой со сдвигом вдоль
# улицы на 1–10 м (Нурафшон × Фаробий, Навои × Лабзак; аудит 28.G, №8).
# Зебра на ленте той же улицы, параллельная уже поставленной, ближе этого
# вдоль и не дальше ZEBRA_ALIGN_ACROSS_METERS поперёк — тот же переход:
# встаёт на его линию.
ZEBRA_ALIGN_ALONG_METERS = 10.0
# Ленты на изгибе расходятся по азимуту — до 25° это всё ещё один переход.
ZEBRA_ALIGN_PARALLEL_SINE = 0.42
ZEBRA_ALIGN_ACROSS_METERS = 30.0


def _align_across_carriageways(aligned, names, fitter=None):
    """Зебры одного перехода через встречные ленты одной улицы — на одну прямую."""
    anchors = []
    out = []
    for key, point, heading, half, sine, marked in aligned:
        name = names.get(key) or ""
        kx = 111_320 * math.cos(math.radians(point[1]))
        fx, fy = math.sin(heading), math.cos(heading)
        best = None
        if name:
            for a_key, a_point, a_heading, a_name in anchors:
                if a_key == key or a_name != name:
                    continue
                if abs(math.sin(heading - a_heading)) >= ZEBRA_ALIGN_PARALLEL_SINE:
                    continue
                dx, dy = (a_point[0] - point[0]) * kx, (a_point[1] - point[1]) * 111_320
                along = dx * fx + dy * fy
                across = abs(dx * fy - dy * fx)
                if abs(along) > ZEBRA_ALIGN_ALONG_METERS or across > ZEBRA_ALIGN_ACROSS_METERS:
                    continue
                if best is None or abs(along) < abs(best):
                    best = along
        if best is not None and abs(best) > 0.05:
            proposed = (point[0] + fx * best / kx, point[1] + fy * best / 111_320)
            # Сдвиг не выносит зебру за конец или изгиб своей ленты.
            across = _zebra_line(proposed, heading, half + ZEBRA_REACH_METERS)
            if fitter is None or any(hit[0] == key and abs(math.sin(hit[2] - heading)) < ZEBRA_PARALLEL_SINE
                   for hit in fitter.hits(*across)):
                point = proposed
        anchors.append((key, point, heading, name))
        out.append((key, point, heading, half, sine, marked))
    return out


def _extend(a, b, meters):
    """Точка на продолжении отрезка a→b за b на meters метров."""
    kx = 111_320 * math.cos(math.radians(b[1]))
    dx, dy = (b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320
    length = math.hypot(dx, dy)
    if length == 0:
        return b
    return (b[0] + dx / length * meters / kx, b[1] + dy / length * meters / 111_320)
ZEBRA_PARALLEL_SINE = 0.26      # ленты параллельны в пределах 15°


def _zebra_line(point, heading, half):
    """Отрезок поперёк оси (азимут + 90°) длиной в полотно без отступа у кромок."""
    reach = max(1.0, half - ZEBRA_EDGE_INSET_METERS)
    kx = 111_320 * math.cos(math.radians(point[1]))
    dx, dy = math.cos(heading), -math.sin(heading)
    return [(point[0] - dx * reach / kx, point[1] - dy * reach / 111_320),
            (point[0] + dx * reach / kx, point[1] + dy * reach / 111_320)]


def _point_segment_m(p, a, b):
    kx = 111_320 * math.cos(math.radians(p[1]))
    ax, ay = (a[0] - p[0]) * kx, (a[1] - p[1]) * 111_320
    bx, by = (b[0] - p[0]) * kx, (b[1] - p[1]) * 111_320
    dx, dy = bx - ax, by - ay
    length = dx * dx + dy * dy
    t = 0.0 if length == 0 else max(0.0, min(1.0, -(ax * dx + ay * dy) / length))
    return math.hypot(ax + t * dx, ay + t * dy)


def _near_crossing_way(point, grid, reach=ZEBRA_WAY_NEAR_METERS):
    lon, lat = point
    kx = 111_320 * math.cos(math.radians(lat))
    cell = (int(lon / _SIGNAL_CELL), int(lat / _SIGNAL_CELL))
    for dx in (-1, 0, 1):
        for dy in (-1, 0, 1):
            for x, y in grid.get((cell[0] + dx, cell[1] + dy), ()):
                if math.hypot((x - lon) * kx, (y - lat) * 111_320) <= reach:
                    return True
    return False


# «Вафля» регулируемого перекрёстка — как у Яндекса: зона пересечения между
# стоп-линиями. Её очерчивают сами светофоры подходов (в OSM они стоят у
# стоп-линий), поэтому зона — выпуклая оболочка светофоров вокруг центра
# перекрёстка (вид 10), стянутая к центру, чтобы не наезжать на зебры.
KIND_WAFFLE = 11
WAFFLE_SIGNAL_REACH_METERS = 60.0
WAFFLE_MIN_SIGNALS = 3
WAFFLE_SHRINK = 0.75
# Светофор принадлежит перекрёстку, если его подход ведёт В центр: направление
# движения (азимут точки) отличается от направления на центр не больше чем на
# столько. Светофоры эстакады и боковых съездов смотрят мимо — их отсекает
# это, а не радиус (45 м терял настоящие светофоры Навои × Рашидов в 42–52 м).
WAFFLE_FACING_DEGREES = 40.0
# Зона перекрёстка — почти квадрат или ромб. Вытянутый треугольник (Навои ×
# Фурката, 28.09.2026: светофоры эстакады и съездов) — не перекрёсток, а
# случайная выборка светофоров; такой оболочке зоной не быть. Значки подходов
# у такого узла всё равно ставятся — вокруг его центра (junction_light_zone).
WAFFLE_MIN_COMPACTNESS = 0.4
_SIGNAL_CELL = 0.002   # ~200 м
# Ближе этого к центру — светофор стоит в самом узле (см. _faces).
LIGHT_AT_CENTRE_METERS = 2.0


def _signal_grid(points):
    """Светофоры по клеткам: (lon, lat, азимут подхода или None)."""
    grid = defaultdict(list)
    for point in points:
        if point[0] == 1:
            lon, lat = point[2][0]
            bearing = point_azimuth(point[1]) if point_width(point[1]) > 0 else None
            grid[(int(lon / _SIGNAL_CELL), int(lat / _SIGNAL_CELL))].append((lon, lat, bearing))
    return grid


def _faces(lon, lat, bearing, cx, cy):
    """Ведёт ли подход светофора в центр перекрёстка (азимут неизвестен — да)."""
    if bearing is None:
        return True
    kx = 111_320 * math.cos(math.radians(lat))
    dx, dy = (cx - lon) * kx, (cy - lat) * 111_320
    # Светофор в самом центре (узел OSM на перекрёстке, правка, посаженная
    # магнитом в узел) — светофор этого узла. Направления «на центр» у него
    # нет: atan2(0, 0) давал «север», и такой светофор принимался или
    # отбрасывался по тому, как легла улица.
    if math.hypot(dx, dy) < LIGHT_AT_CENTRE_METERS:
        return True
    to_centre = math.degrees(math.atan2(dx, dy)) % 360
    # Ось, а не направление: у двусторонней дороги азимут точки идёт по
    # направлению линии в OSM и может смотреть «от» центра.
    diff = abs((bearing - to_centre + 180) % 360 - 180)
    return min(diff, 180 - diff) <= WAFFLE_FACING_DEGREES


def _convex_hull(points):
    """Выпуклая оболочка (монотонная цепь Эндрю)."""
    pts = sorted(set(points))
    if len(pts) < 3:
        return pts

    def cross(o, a, b):
        return (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])
    lower, upper = [], []
    for p in pts:
        while len(lower) >= 2 and cross(lower[-2], lower[-1], p) <= 0:
            lower.pop()
        lower.append(p)
    for p in reversed(pts):
        while len(upper) >= 2 and cross(upper[-2], upper[-1], p) <= 0:
            upper.pop()
        upper.append(p)
    return lower[:-1] + upper[:-1]


def _box_centre(box):
    return (sum(p[0] for p in box) / len(box), sum(p[1] for p in box) / len(box))


def box_centres(boxes):
    """Центры перекрёстков (вид 10) по клеткам — для «чей это светофор»."""
    grid = defaultdict(list)
    for box in boxes:
        cx, cy = _box_centre(box)
        grid[(int(cx / _SIGNAL_CELL), int(cy / _SIGNAL_CELL))].append((cx, cy))
    return grid


# Светофор чужой, только если другой центр ближе заметно: центры одного узла
# из соседних тайлов стоят в метре друг от друга.
WAFFLE_OWNER_MARGIN_METERS = 3.0


def _owned_by(lon, lat, cx, cy, centres):
    """Светофор принадлежит ближайшему центру перекрёстка.

    Бунёдкор × Сеул (28.09.2026): в 60 м от центра стоят светофоры дублёра и
    соседнего узла за каналом — оболочка по ним легла на воду. Каждый светофор
    отдаётся одному, ближайшему узлу (разбиение Вороного), и чужие зону не тянут.
    Без сетки центров — ничего не отсекаем.
    """
    if not centres:
        return True
    kx = 111_320 * math.cos(math.radians(lat))
    own = math.hypot((cx - lon) * kx, (cy - lat) * 111_320)
    cell = (int(lon / _SIGNAL_CELL), int(lat / _SIGNAL_CELL))
    for gx in range(cell[0] - 1, cell[0] + 2):
        for gy in range(cell[1] - 1, cell[1] + 2):
            for x, y in centres.get((gx, gy), ()):
                # Центр того же перекрёстка (середина узла и ядро пересечения
                # лежат рядом) светофор не отбирает: иначе четыре светофора
                # Беруни × Сакичмон расходились по трём центрам, и ни у одного
                # не набиралось трёх (05.10.2026).
                if math.hypot((x - cx) * kx, (y - cy) * 111_320) <= SAME_JUNCTION_METERS:
                    continue
                if math.hypot((x - lon) * kx, (y - lat) * 111_320) < own - WAFFLE_OWNER_MARGIN_METERS:
                    return False
    return True


# Два центра ближе этого — один перекрёсток (как JUNCTION_CLUSTER_METERS сборки).
SAME_JUNCTION_METERS = 35.0


def _junction_signals(box, grid, centres=None):
    """Светофоры подходов этого перекрёстка: [(lon, lat)]."""
    cx, cy = _box_centre(box)
    kx = 111_320 * math.cos(math.radians(cy))
    reach_lat = WAFFLE_SIGNAL_REACH_METERS / 111_320
    reach_lon = WAFFLE_SIGNAL_REACH_METERS / kx
    near = []
    for gx in range(int((cx - reach_lon) / _SIGNAL_CELL), int((cx + reach_lon) / _SIGNAL_CELL) + 1):
        for gy in range(int((cy - reach_lat) / _SIGNAL_CELL), int((cy + reach_lat) / _SIGNAL_CELL) + 1):
            for lon, lat, bearing in grid.get((gx, gy), ()):
                if math.hypot((lon - cx) * kx, (lat - cy) * 111_320) <= WAFFLE_SIGNAL_REACH_METERS \
                        and _faces(lon, lat, bearing, cx, cy) \
                        and _owned_by(lon, lat, cx, cy, centres):
                    near.append((lon, lat))
    return near


# Светофоры как у Яндекса (снимок владельца 05.10.2026, Беруни × Сакичмон):
# не жёлтая сетка и не один значок, а по светофору на каждый ПОДХОД — ромбом
# вокруг центра перекрёстка, со стороны, откуда этот подход приходит.
# Подходы — светофоры, сгруппированные по направлению из центра; значок —
# на доле расстояния до них, но не дальше LIGHT_MAX_METERS: иначе на широком
# перекрёстке он уезжал бы на зебру.
KIND_APPROACH_LIGHT = 14
LIGHT_APPROACH_DEGREES = 35.0
LIGHT_SHARE = 0.35
LIGHT_MIN_METERS = 5.0
LIGHT_MAX_METERS = 14.0


# Значок подхода — у стоп-линии своего подхода, а не на доле пути до неё
# посреди перекрёстка (этап 7 плана 13.11): чуть до линии по ходу к узлу.
KIND_NODE_LIGHT = 18             # один значок на узел для обзора 16–16,5
STOP_LIGHT_MIN_METERS = 3.0      # ближе к центру — это линия соседнего подхода в самом узле
STOP_LIGHT_MAX_METERS = 45.0     # как REGULATED_REACH: дальше — уже не этот узел
STOP_LIGHT_DEGREES = 40.0        # стоп-линия в секторе подхода (ленты дублёра смещены вбок)
STOP_LIGHT_BACK_METERS = 3.0     # от линии навстречу движению: значок не закрывает краску
# Сдвиг значка светофора к правому бордюру подхода (как столб в правостороннем
# движении): не садится посреди полосы и не перекрывает синюю линию маршрута.
LIGHT_CURB_OFFSET_METERS = 1.2
LIGHT_MAX_HALF_SPAN_METERS = 9.0
# От оси зебры — до места стоп-линии перед ней (approach_stop_lines) и дальше.
ZEBRA_LIGHT_BACK_METERS = ZEBRA_DEPTH_METERS / 2 + STOP_BEFORE_ZEBRA_METERS + STOP_LIGHT_BACK_METERS


def light_at_stop(cx, cy, ux, uy, stops, back=STOP_LIGHT_BACK_METERS, used=None):
    """Точка значка у правого края стоп-линии подхода (единичный вектор u из центра) или None.

    stops — StopIndex стоп-линий или зебр; back — на сколько метров от линии
    навстречу движению; used — id линий, уже занятых другими подходами узла
    (выбранная сюда добавляется): одна линия — один значок.
    """
    if stops is None:
        return None
    kx = 111_320 * math.cos(math.radians(cy))
    best = None
    cos_sector = math.cos(math.radians(STOP_LIGHT_DEGREES))
    reach = STOP_LIGHT_MAX_METERS + 10.0
    cells = range(int((cx - reach / kx) / _SIGNAL_CELL), int((cx + reach / kx) / _SIGNAL_CELL) + 1)
    rows = range(int((cy - reach / 111_320) / _SIGNAL_CELL), int((cy + reach / 111_320) / _SIGNAL_CELL) + 1)
    for gx in cells:
        for gy in rows:
            for line in stops._grid.get((gx, gy), ()):
                if used is not None and id(line) in used:
                    continue
                a, b = line[0], line[-1]
                ax, ay = (a[0] - cx) * kx, (a[1] - cy) * 111_320
                bx, by = (b[0] - cx) * kx, (b[1] - cy) * 111_320
                mx, my = (ax + bx) / 2, (ay + by) / 2
                distance = math.hypot(mx, my)
                along = mx * ux + my * uy
                if not STOP_LIGHT_MIN_METERS <= along <= STOP_LIGHT_MAX_METERS:
                    continue
                if along < distance * cos_sector:
                    continue
                lx, ly = bx - ax, by - ay
                length = math.hypot(lx, ly)
                if length == 0 or abs(lx * ux + ly * uy) / length > 0.5:
                    continue                       # не поперёк подхода
                if best is None or along < best[0]:
                    # Нормаль к линии — от узла: туда стоят машины перед линией.
                    nx, ny = -ly / length, lx / length
                    if nx * mx + ny * my < 0:
                        nx, ny = -nx, -ny
                    # Вдоль линии к правому краю по ходу движения (-nx, -ny):
                    # правый вектор — (-ny, nx).
                    rx, ry = lx / length, ly / length
                    if rx * (-ny) + ry * nx < 0:
                        rx, ry = -rx, -ry
                    lateral = min(length / 2.0, LIGHT_MAX_HALF_SPAN_METERS) + LIGHT_CURB_OFFSET_METERS
                    best = (along, mx + nx * back + rx * lateral, my + ny * back + ry * lateral, id(line))
    if best is None:
        return None
    if used is not None:
        used.add(best[3])
    return (cx + best[1] / kx, cy + best[2] / 111_320)


def approach_lights(zone, signals, stops=None, zebras=None):
    """Точки значков светофоров, по одной на подход: [(lon, lat)].

    stops — StopIndex: значок встаёт у стоп-линии своего подхода; нет её — там,
    где она была бы, перед зеброй подхода (zebras); нет и зебры — на доле
    расстояния до светофоров подхода, как раньше.
    """
    cx, cy = waffle_centre(zone)
    kx = 111_320 * math.cos(math.radians(cy))
    rays = []
    for lon, lat in signals:
        dx, dy = (lon - cx) * kx, (lat - cy) * 111_320
        distance = math.hypot(dx, dy)
        if distance > 1.0:
            rays.append((math.degrees(math.atan2(dx, dy)) % 360, dx / distance, dy / distance, distance))
    # Разрезаем круг по самому большому пустому сектору, а не по северу.
    # Иначе подходы у 0°/360° группировались иначе после поворота всего узла.
    ordered = sorted(rays)
    if len(ordered) > 1:
        cut = max(range(len(ordered)), key=lambda i:
                  (ordered[(i + 1) % len(ordered)][0] - ordered[i][0]) % 360)
        ordered = ordered[cut + 1:] + ordered[:cut + 1]
    groups = []
    for ray in ordered:
        for group in groups:
            mean = math.degrees(math.atan2(sum(r[1] for r in group), sum(r[2] for r in group))) % 360
            if abs((ray[0] - mean + 180) % 360 - 180) <= LIGHT_APPROACH_DEGREES:
                group.append(ray)
                break
        else:
            groups.append([ray])
    if not groups:
        # Все светофоры узла — в самом центре (подтверждённый человеком узел
        # без подходов): подход неизвестен, но узел регулируемый — один значок.
        return [(cx, cy)]
    out = []
    used = set()
    for group in groups:
        ux, uy = sum(r[1] for r in group), sum(r[2] for r in group)
        norm = math.hypot(ux, uy) or 1.0
        at_stop = light_at_stop(cx, cy, ux / norm, uy / norm, stops, used=used)
        if at_stop is None:
            at_stop = light_at_stop(cx, cy, ux / norm, uy / norm, zebras, ZEBRA_LIGHT_BACK_METERS, used)
        if at_stop is not None:
            out.append(at_stop)
            continue
        reach = sum(r[3] for r in group) / len(group) * LIGHT_SHARE
        reach = max(LIGHT_MIN_METERS, min(LIGHT_MAX_METERS, reach))
        out.append((cx + ux / norm * reach / kx, cy + uy / norm * reach / 111_320))
    return out


def waffle_zone(box, grid, centres=None):
    """Зона регулируемого перекрёстка (между светофорами подходов) или None."""
    if not grid:
        return None
    cx, cy = _box_centre(box)
    kx = 111_320 * math.cos(math.radians(cy))
    reach_lat = WAFFLE_SIGNAL_REACH_METERS / 111_320
    reach_lon = WAFFLE_SIGNAL_REACH_METERS / kx
    near = []
    for gx in range(int((cx - reach_lon) / _SIGNAL_CELL), int((cx + reach_lon) / _SIGNAL_CELL) + 1):
        for gy in range(int((cy - reach_lat) / _SIGNAL_CELL), int((cy + reach_lat) / _SIGNAL_CELL) + 1):
            for lon, lat, bearing in grid.get((gx, gy), ()):
                if math.hypot((lon - cx) * kx, (lat - cy) * 111_320) <= WAFFLE_SIGNAL_REACH_METERS \
                        and _faces(lon, lat, bearing, cx, cy) \
                        and _owned_by(lon, lat, cx, cy, centres):
                    near.append((lon, lat))
    if len(near) < WAFFLE_MIN_SIGNALS:
        return None
    hull = _convex_hull(near)
    if len(hull) < 3:
        return None
    metres = [((x - cx) * kx, (y - cy) * 111_320) for x, y in hull]
    area = abs(sum(a[0] * b[1] - b[0] * a[1] for a, b in zip(metres, metres[1:] + metres[:1]))) / 2
    perimeter = sum(math.hypot(b[0] - a[0], b[1] - a[1]) for a, b in zip(metres, metres[1:] + metres[:1]))
    if perimeter <= 0 or 4 * math.pi * area / perimeter ** 2 < WAFFLE_MIN_COMPACTNESS:
        return None
    hx = sum(p[0] for p in hull) / len(hull)
    hy = sum(p[1] for p in hull) / len(hull)
    return [(hx + (x - hx) * WAFFLE_SHRINK, hy + (y - hy) * WAFFLE_SHRINK) for x, y in hull]


# Узел с вытянутой оболочкой светофоров (Навои × Фурката: ~10 светофоров OSM
# вдоль проспекта под эстакадой) «вафлей» не стал — и до 07.10.2026 остался
# совсем без значков, хотя регулируемый. Жёлтую сетку давно не рисуем, зона
# только решает «регулируемый ли узел» и где центр значков, поэтому вместо
# оболочки берём кольцо вокруг центра узла: его радиус — половина «одного
# узла», чтобы WaffleSet погасил дубль соседнего центра того же перекрёстка.
JUNCTION_RING_METERS = SAME_JUNCTION_METERS / 2
JUNCTION_RING_SIDES = 8


def _centre_ring(cx, cy, radius):
    kx = 111_320 * math.cos(math.radians(cy))
    return [(cx + radius * math.sin(2 * math.pi * i / JUNCTION_RING_SIDES) / kx,
             cy + radius * math.cos(2 * math.pi * i / JUNCTION_RING_SIDES) / 111_320)
            for i in range(JUNCTION_RING_SIDES)]


def junction_light_zone(box, grid, centres=None, confirmed=frozenset()):
    """Зона значков светофоров узла и его светофоры: (зона, [(lon, lat)]) или None.

    Компактная оболочка — как раньше (waffle_zone). Не прошла компактность или
    вырождена, но своих, смотрящих в центр светофоров не меньше
    WAFFLE_MIN_SIGNALS, — узел всё равно регулируемый: зона — кольцо вокруг
    центра узла.

    confirmed — светофоры, поставленные человеком (PFLAG_CONFIRMED). Порог в
    три светофора защищает от случайной выборки точек OSM; человек, видевший
    светофор на кадре, — не случайная выборка: одного такого хватает.
    """
    if not grid:
        return None
    signals = _junction_signals(box, grid, centres)
    if len(signals) < WAFFLE_MIN_SIGNALS and not any(s in confirmed for s in signals):
        return None
    zone = waffle_zone(box, grid, centres)
    if zone is None:
        zone = _centre_ring(*_box_centre(box), JUNCTION_RING_METERS)
    return zone, signals


def _waffle_key(ring):
    """Одна зона на перекрёсток: центр перекрёстка бывает в двух соседних тайлах."""
    return tuple(sorted((round(x, 5), round(y, 5)) for x, y in ring))


def waffle_centre(ring):
    """Центр тяжести зоны — точка для значка светофора.

    Значок по самому полигону MapLibre ставит в каждом тайле, куда полигон
    попал целиком (_put кладёт фигуру во все задетые тайлы): на стыке трёх
    тайлов — три светофора в одной «вафле». Точка лежит в одном тайле.
    """
    # От первой вершины: произведения градусов порядка 69 × 41 съедают точность
    # до пары метров.
    ox, oy = ring[0]
    local = [(x - ox, y - oy) for x, y in ring]
    twice = cx = cy = 0.0
    for (x0, y0), (x1, y1) in zip(local, local[1:] + local[:1]):
        cross = x0 * y1 - x1 * y0
        twice += cross
        cx += (x0 + x1) * cross
        cy += (y0 + y1) * cross
    if abs(twice) < 1e-18:
        return _box_centre(ring)
    return (ox + cx / (3 * twice), oy + cy / (3 * twice))


def _inside(point, ring):
    x, y = point
    hit = False
    for (x0, y0), (x1, y1) in zip(ring, ring[1:] + ring[:1]):
        if (y0 > y) != (y1 > y) and x < x0 + (y - y0) * (x1 - x0) / (y1 - y0):
            hit = not hit
    return hit


class WaffleSet:
    """Уже поставленные «вафли».

    Соседние центры одного перекрёстка дают почти ту же оболочку светофоров с
    чуть другим набором вершин — это дубль, а не вторая зона. Новая зона
    отбрасывается, если её центр внутри уже стоящей или центр стоящей — внутри неё.
    """

    def __init__(self):
        self._grid = defaultdict(list)

    def add(self, ring):
        """Центр новой зоны или None, если это дубль уже поставленной."""
        centre = waffle_centre(ring)
        cell = (int(centre[0] / _SIGNAL_CELL), int(centre[1] / _SIGNAL_CELL))
        for gx in range(cell[0] - 1, cell[0] + 2):
            for gy in range(cell[1] - 1, cell[1] + 2):
                for other, other_centre in self._grid.get((gx, gy), ()):
                    if _inside(centre, other) or _inside(other_centre, ring):
                        return None
        self._grid[cell].append((ring, centre))
        return centre


# Площадь узла от этого — запасной кандидат в регулируемые перекрёстки.
LIGHT_AREA_MIN_M2 = 300.0


# Соседние площади одного узла (ядро, куски съездов, куски на стыке тайлов)
# ближе этого друг к другу — один центр, если вместе не шире LIGHT_GROUP_SPAN
# (Айбек × Малая кольцевая с кусками у съездов — 130 м).
LIGHT_GROUP_TOUCH_METERS = 3.0
LIGHT_GROUP_SPAN_METERS = 150.0


def _area_groups(rings):
    """Касающиеся площади узла → по выпуклой оболочке на группу.

    Узел из ядра и кусков у съездов (Айбек × Малая кольцевая) делил свои
    светофоры между центрами кусков: ни один не набирал трёх, и узел оставался
    без значков. Группа не растёт шире LIGHT_GROUP_SPAN_METERS — соседние
    перекрёстки вдоль проспекта не сливаются.
    """
    def metres(a, b):
        kx = 111_320 * math.cos(math.radians(a[1]))
        return math.hypot((a[0] - b[0]) * kx, (a[1] - b[1]) * 111_320)

    def to_edge(p, ring):
        kx = 111_320 * math.cos(math.radians(p[1]))
        best = float("inf")
        for a, b in zip(ring, ring[1:] + ring[:1]):
            ax, ay = (a[0] - p[0]) * kx, (a[1] - p[1]) * 111_320
            bx, by = (b[0] - p[0]) * kx, (b[1] - p[1]) * 111_320
            dx, dy = bx - ax, by - ay
            length = dx * dx + dy * dy
            t = 0.0 if length == 0 else max(0.0, min(1.0, -(ax * dx + ay * dy) / length))
            best = min(best, math.hypot(ax + t * dx, ay + t * dy))
        return best

    def touch(a, b):
        return (any(_inside(p, b) for p in a) or any(_inside(p, a) for p in b)
                or min(to_edge(p, b) for p in a) <= LIGHT_GROUP_TOUCH_METERS
                or min(to_edge(p, a) for p in b) <= LIGHT_GROUP_TOUCH_METERS)

    ordered = sorted(rings, key=lambda r: (-_ring_area(r), tuple(r)))
    bboxes = []
    for ring in ordered:
        xs = [p[0] for p in ring]
        ys = [p[1] for p in ring]
        bboxes.append((min(xs), min(ys), max(xs), max(ys)))

    parent = list(range(len(ordered)))
    group_box = list(bboxes)

    def find(i):
        while parent[i] != i:
            parent[i] = parent[parent[i]]
            i = parent[i]
        return i

    grid = defaultdict(list)
    for i, (ring, (x0, y0, x1, y1)) in enumerate(zip(ordered, bboxes)):
        pad_y = LIGHT_GROUP_TOUCH_METERS / 111_320.0
        pad_x = pad_y / max(0.1, math.cos(math.radians((y0 + y1) / 2.0)))
        seen = set()
        gx0, gx1 = int((x0 - pad_x) / _SIGNAL_CELL), int((x1 + pad_x) / _SIGNAL_CELL)
        gy0, gy1 = int((y0 - pad_y) / _SIGNAL_CELL), int((y1 + pad_y) / _SIGNAL_CELL)
        for gx in range(gx0, gx1 + 1):
            for gy in range(gy0, gy1 + 1):
                for j in grid.get((gx, gy), ()):
                    if j in seen:
                        continue
                    seen.add(j)
                    ox0, oy0, ox1, oy1 = bboxes[j]
                    if ox1 < x0 - pad_x or ox0 > x1 + pad_x or oy1 < y0 - pad_y or oy0 > y1 + pad_y:
                        continue
                    ra, rb = find(i), find(j)
                    if ra == rb:
                        continue
                    ax0, ay0, ax1, ay1 = group_box[ra]
                    bx0, by0, bx1, by1 = group_box[rb]
                    ux0, uy0, ux1, uy1 = min(ax0, bx0), min(ay0, by0), max(ax1, bx1), max(ay1, by1)
                    if metres((ux0, uy0), (ux1, uy1)) > LIGHT_GROUP_SPAN_METERS:
                        continue
                    if touch(ring, ordered[j]):
                        root, child = (rb, ra) if rb < ra else (ra, rb)
                        parent[child] = root
                        group_box[root] = (ux0, uy0, ux1, uy1)
        for gx in range(int(x0 / _SIGNAL_CELL), int(x1 / _SIGNAL_CELL) + 1):
            for gy in range(int(y0 / _SIGNAL_CELL), int(y1 / _SIGNAL_CELL) + 1):
                grid[(gx, gy)].append(i)

    grouped = defaultdict(list)
    for i, ring in enumerate(ordered):
        grouped[find(i)].append(ring)
    return [group[0] if len(group) == 1 else _convex_hull([p for member in group for p in member])
            for _, group in sorted(grouped.items())]


def regulated_junctions(candidates, areas, grid, confirmed=frozenset()):
    """Регулируемые узлы [(зона, светофоры)]: по серединам узла и ядрам
    пересечений (candidates), а затем — по самим площадям узла, внутри которых
    ни одного такого центра нет.

    Середина узла (вид 10) — это остаток островка между лентами, не накрытый
    площадью: у чистого узла его нет. Айбек × Малая кольцевая (41.2913,
    69.2843) держал светофоры только на двух огрызках по 18 м², оставленных
    разорванной площадью; починенный узел их потерял, а ядра двух улиц там
    нет (вокруг — безымянные съезды). Площадь самого узла — тот же центр.
    """
    centres = box_centres(candidates)
    waffles = WaffleSet()
    junctions = []
    for box in candidates:
        found = junction_light_zone(box, grid, centres, confirmed)
        if found and waffles.add(found[0]):
            junctions.append(found)
    lit_grid = defaultdict(list)
    for zone, _lights in junctions:
        x, y = waffle_centre(zone)
        lit_grid[(int(x / _SIGNAL_CELL), int(y / _SIGNAL_CELL))].append((x, y))

    def near_lit(ring):
        cx, cy = _box_centre(ring)
        kx = 111_320 * math.cos(math.radians(cy))
        gx, gy = int(cx / _SIGNAL_CELL), int(cy / _SIGNAL_CELL)
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                if any(math.hypot((x - cx) * kx, (y - cy) * 111_320) <= WAFFLE_SIGNAL_REACH_METERS
                       for x, y in lit_grid.get((gx + dx, gy + dy), ())):
                    return True
        return False

    spare = []
    for ring in areas:
        if len(ring) < 3 or _ring_area(ring) < LIGHT_AREA_MIN_M2:
            continue
        xs = [p[0] for p in ring]
        ys = [p[1] for p in ring]
        inside = False
        for gx in range(int(min(xs) / _SIGNAL_CELL), int(max(xs) / _SIGNAL_CELL) + 1):
            for gy in range(int(min(ys) / _SIGNAL_CELL), int(max(ys) / _SIGNAL_CELL) + 1):
                if any(_inside(c, ring) for c in centres.get((gx, gy), ())):
                    inside = True
        if not inside:
            spare.append(ring)
    # Площадь в досягаемости светофоров уже регулируемого узла — его же кусок
    # (подход, съезд): второй центр ставил лишний значок рядом с прежним
    # (Карасарай × Самарканд Дарвоза, 49 м).
    spare = [ring for ring in _area_groups(spare) if not near_lit(ring)]
    if spare:
        # Ближайший центр — среди всех: светофор соседнего узла с серединой
        # площадь без неё не забирает.
        everything = box_centres(candidates + spare)
        for ring in spare:
            found = junction_light_zone(ring, grid, everything, confirmed)
            if found and waffles.add(found[0]):
                junctions.append(found)
    return junctions


def confirmed_signals(points):
    """Светофоры, поставленные человеком: {(lon, lat)} — те же кортежи, что в
    сетке _signal_grid, поэтому их можно искать среди светофоров узла."""
    return {tuple(point[2][0]) for point in points
            if point[0] == 1 and point[1] & PFLAG_CONFIRMED}


# Подтверждённый светофор посреди квартала (пешеходного перехода) — значок на
# нём самом. Пара светофоров одного перехода (по одному на направление, 10–30 м
# друг от друга, и находки видео дают их парой) — один значок, а не два.
LOOSE_LIGHT_MERGE_METERS = 30.0


def place_confirmed(junctions, confirmed):
    """Подтверждённые человеком светофоры → значки, всегда.

    junctions — регулируемые узлы [(зона, [(lon, lat)])], прошедшие
    junction_light_zone и WaffleSet. До 10.10.2026 значок вставал только у узла
    с тремя светофорами, смотрящими в центр: из 84 светофоров, отмеченных
    владельцем по видео регистратора, значок получили 17 — у остальных в OSM
    светофоров нет вовсе, и одна поездка видит один подход.

    Светофор, вошедший в светофоры узла, уже нарисован его подходом. Не
    вошедший (центр признан дублем соседнего, подход «смотрит» мимо центра)
    отдаётся ближайшему узлу в WAFFLE_SIGNAL_REACH_METERS — значок встаёт на
    его подходе. Узла рядом нет — значок на самом светофоре.

    → (узлы с добавленными светофорами, [(lon, lat)] отдельных значков).
    """
    out = [(zone, list(lights)) for zone, lights in junctions]
    used = {spot for _zone, lights in out for spot in lights}
    grid = defaultdict(list)
    for index, (zone, _lights) in enumerate(out):
        cx, cy = waffle_centre(zone)
        grid[(int(cx / _SIGNAL_CELL), int(cy / _SIGNAL_CELL))].append((index, cx, cy))
    loose = []
    # Порядок — сортировкой: тайлы не должны меняться от порядка строк.
    for lon, lat in sorted(set(confirmed) - used):
        kx = 111_320 * math.cos(math.radians(lat))
        best, best_distance = None, WAFFLE_SIGNAL_REACH_METERS
        cell = (int(lon / _SIGNAL_CELL), int(lat / _SIGNAL_CELL))
        for gx in range(cell[0] - 1, cell[0] + 2):
            for gy in range(cell[1] - 1, cell[1] + 2):
                for index, cx, cy in grid.get((gx, gy), ()):
                    distance = math.hypot((cx - lon) * kx, (cy - lat) * 111_320)
                    if distance <= best_distance:
                        best, best_distance = index, distance
        if best is None:
            loose.append((lon, lat))
        else:
            out[best][1].append((lon, lat))
    groups = []
    for lon, lat in loose:
        kx = 111_320 * math.cos(math.radians(lat))
        for group in groups:
            if math.hypot((group[0][0] - lon) * kx, (group[0][1] - lat) * 111_320) \
                    <= LOOSE_LIGHT_MERGE_METERS:
                group.append((lon, lat))
                break
        else:
            groups.append([(lon, lat)])
    return out, [(sum(p[0] for p in g) / len(g), sum(p[1] for p in g) / len(g)) for g in groups]


def _has_signal(shape, grid):
    """Совместимость: есть ли у центра перекрёстка своя «вафля»."""
    return waffle_zone(shape, grid) is not None


# Бетон, а не газон: узкая разделительная (средняя ширина меньше этого) и
# островок у перекрёстка из OSM — как у Яндекса на Навои. Широкая
# разделительная остаётся зелёной (Чиланзар, Бунёдкор).
CONCRETE_MAX_METERS = 4.0


def is_concrete(flags, ring):
    if flags & 4:                    # островок, нарисованный в OSM
        return True
    if not flags & 2 or len(ring) < 3:
        return False
    kx = 111_320 * math.cos(math.radians(ring[0][1]))
    perimeter = sum(math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320)
                    for a, b in zip(ring, ring[1:] + ring[:1]))
    return perimeter > 0 and 2 * _ring_area(ring) / perimeter < CONCRETE_MAX_METERS


def _area_props(kind, flags):
    props = {"kind": kind}
    if kind in (AREA_FILLET, AREA_KERB):
        props["major"] = bool(flags & 2)
    if kind in (AREA_ROAD, carriageway.AREA_CARRIAGEWAY):
        props["cls"] = (flags >> SURFACE_CLASS_SHIFT) & SURFACE_CLASS_MASK
    if kind == AREA_MEDIAN and flags & 2:
        props["strip"] = True
    if kind == AREA_JUNCTION and flags & 2:
        props["fill"] = True
    if kind == AREA_JUNCTION and junction_class(flags):
        props["cls"] = junction_class(flags)
    if kind == AREA_MEDIAN and flags & 4:
        props["island"] = True
    return props


def _layer_of(kind):
    if kind in (AREA_ROAD, AREA_JUNCTION, AREA_MEDIAN, AREA_JUNCTION_BOX, AREA_FILLET, AREA_DIVIDER,
                AREA_KERB, carriageway.AREA_CARRIAGEWAY):
        return LAYER_SURFACE
    if kind == AREA_HOUSE:
        return LAYER_HOUSES
    return LAYER_LAND


class _Buckets:
    """Черновики тайлов на диске. В памяти — один объект и до `handles` файлов.

    Черновики СЖАТЫ, и это не микрооптимизация. Компромисс здесь изначально
    верный — платить диском вместо памяти, на сервере её два гигабайта, — но
    расплата вышла несоразмерной: JSON-текст черновиков занял 17 ГБ против
    1,7 ГБ готового protobuf, забил диск до нуля и едва не уронил живой api,
    который пишет свою базу на тот же том.

    Gzip уровня 1 возвращает соразмерность: тот же текст ужимается примерно
    вдесятеро, пик диска падает с 17 ГБ до двух, а цена — доли процента
    времени сборки, потому что уровень 1 быстрый, а черновик всё равно
    выбрасывается. Дописывание в gzip создаёт несколько членов в файле, и
    читатель разбирает их прозрачно — поведение не меняется.
    """

    def __init__(self, work, handles=64):
        self.work = work
        self.handles = handles
        self.open = OrderedDict()
        self.keys = set()
        shutil.rmtree(work, ignore_errors=True)
        os.makedirs(work, exist_ok=True)

    def sink(self, key):
        handle = self.open.get(key)
        if handle is not None:
            self.open.move_to_end(key)
            return handle
        while len(self.open) >= self.handles:
            self.open.popitem(last=False)[1].close()
        handle = gzip.open(os.path.join(self.work, key + ".jsonl.gz"), "at",
                           encoding="utf-8", compresslevel=1)
        self.open[key] = handle
        self.keys.add(key)
        return handle

    def close(self):
        for handle in self.open.values():
            handle.close()
        self.open.clear()


# Рамка предпросмотра: писать только эти тайлы детального зума, остальные
# фигуры отбрасывать до проекции. None — обычная сборка.
FOCUS = None


def set_focus(tiles, zoom=None):
    """Ограничить вывод тайлами {(x, y)} детального зума; None снимает рамку."""
    global FOCUS
    if tiles is None:
        FOCUS = None
        return
    zoom = ZOOM_DETAIL if zoom is None else zoom
    tiles = {(int(x), int(y)) for x, y in tiles}
    xs = [x for x, _ in tiles]
    ys = [y for _, y in tiles]
    # Запас в восьмую тайла: буфер линии в _put — 128 из 4096.
    pad = 0.125
    west = _tile_lon(min(xs) - pad, zoom)
    east = _tile_lon(max(xs) + 1 + pad, zoom)
    north = _tile_lat(min(ys) - pad, zoom)
    south = _tile_lat(max(ys) + 1 + pad, zoom)
    FOCUS = {"zoom": zoom, "tiles": tiles, "box": (south, west, north, east)}


def _tile_lon(x, zoom):
    return x / (1 << zoom) * 360.0 - 180.0


def _tile_lat(y, zoom):
    n = math.pi - 2.0 * math.pi * y / (1 << zoom)
    return math.degrees(math.atan(math.sinh(n)))


def _touches_focus(zoom, points):
    """Может ли фигура задеть тайлы рамки: охват точек против рамки с запасом."""
    if zoom != FOCUS["zoom"]:
        return False
    south, west, north, east = FOCUS["box"]
    lons = [lon for lon, _ in points]
    lats = [lat for _, lat in points]
    return not (max(lons) < west or min(lons) > east or max(lats) < south or min(lats) > north)


def _put(buckets, zoom, layer, geom_kind, points, props):
    """Разложить одну фигуру по тайлам зума.

    Фигура, задевшая несколько тайлов, попадает в каждый ЦЕЛИКОМ — как у нас в
    JSON. Резать её по границе было бы правильнее по трафику и опаснее по
    смыслу: обрезанная улица теряет имя и направление на стыке, а координаты
    за пределами тайла спецификация разрешает, и клиент режет их сам.
    """
    if not points:
        return
    if FOCUS is not None and not _touches_focus(zoom, points):
        return
    # Work in projected tile coordinates. Vertex-only assignment drops every
    # intermediate tile of a long segment and the interior of large polygons.
    projected = [mvt.project(lat, lon, zoom, 0, 0) for lon, lat in points]
    seen = set()

    def cover(a, b, buffer=0):
        low_x = max(0, math.floor((min(a[0], b[0]) - buffer) / mvt.EXTENT))
        high_x = min((1 << zoom) - 1,
                     math.floor((max(a[0], b[0]) + buffer) / mvt.EXTENT))
        low_y = max(0, math.floor((min(a[1], b[1]) - buffer) / mvt.EXTENT))
        high_y = min((1 << zoom) - 1,
                     math.floor((max(a[1], b[1]) + buffer) / mvt.EXTENT))
        seen.update((x, y) for x in range(low_x, high_x + 1)
                    for y in range(low_y, high_y + 1))

    if geom_kind == mvt.POLYGON:
        # Include interior tiles even when no polygon vertex lies inside them.
        cover((min(x for x, y in projected), min(y for x, y in projected)),
              (max(x for x, y in projected), max(y for x, y in projected)))
    elif geom_kind == mvt.LINESTRING:
        # A small buffer carries road edges over a tile boundary too. Splitting
        # long diagonals bounds duplication to a corridor, not a huge rectangle.
        buffer = 128
        for a, b in zip(projected, projected[1:]):
            steps = max(1, math.ceil(max(abs(b[0] - a[0]), abs(b[1] - a[1]))
                                     / (mvt.EXTENT / 2)))
            previous = a
            for step in range(1, steps + 1):
                t = step / steps
                current = (a[0] + (b[0] - a[0]) * t,
                           a[1] + (b[1] - a[1]) * t)
                cover(previous, current, buffer)
                previous = current
    else:
        for point in projected:
            cover(point, point)
    clip_long_line = (geom_kind == mvt.LINESTRING
                      and ((layer == LAYER_LAND and len(seen) >= 4)
                           or (layer in (LAYER_ROADS, LAYER_MARKINGS) and len(seen) >= 8
                               and not props.get("bridge"))))
    if FOCUS is not None:
        # Решение о резке выше принято по ВСЕМ тайлам фигуры: в рамке она
        # должна лечь так же, как в полной сборке.
        seen &= FOCUS["tiles"]
    for tile_x, tile_y in sorted(seen):
        shape = [mvt.project(lat, lon, zoom, tile_x, tile_y)
                 for lon, lat in points]
        if geom_kind == mvt.POLYGON:
            shape = clip_ring(shape, (0, 0, mvt.EXTENT, mvt.EXTENT), CLIP_MARGIN)
            if len(shape) < 3:
                continue
            shape = [(int(round(x)), int(round(y))) for x, y in shape]
            row = json.dumps([layer, geom_kind, shape, props], separators=(",", ":"))
            buckets.sink(f"{zoom}_{tile_x}_{tile_y}").write(row + "\n")
        elif clip_long_line:
            # Режем по буферу только протяжённые не-мостовые трассы и реки через 4+ тайла:
            # локальные мосты, зебры и городские улицы остаются целыми без швов на стыках тайлов.
            for piece in clip_line(shape, (0, 0, mvt.EXTENT, mvt.EXTENT), CLIP_MARGIN):
                dedup = []
                for x, y in piece:
                    pt = (int(round(x)), int(round(y)))
                    if not dedup or dedup[-1] != pt:
                        dedup.append(pt)
                if len(dedup) < 2:
                    continue
                row = json.dumps([layer, geom_kind, dedup, props], separators=(",", ":"))
                buckets.sink(f"{zoom}_{tile_x}_{tile_y}").write(row + "\n")
        else:
            row = json.dumps([layer, geom_kind, shape, props], separators=(",", ":"))
            buckets.sink(f"{zoom}_{tile_x}_{tile_y}").write(row + "\n")


SCALE = 1e5   # шаг координат в тайле, тот же что в build_roads

# Запас вокруг тайла при отсечении полигонов, в координатах тайла.
# Нужен, чтобы обводка фигуры не обрывалась ровно по шву: клиент рисует
# толстую линию, и срез впритык виден глазом.
CLIP_MARGIN = 128


def written_areas(target_dir, set_name):
    """Читать обратно то, что уже написано в тайлы: дома и поверхность.

    Оба слоя пишутся ПОТОКОМ, прямо в файлы тайлов, и в списке `areas` их нет
    вовсе — иначе сборка страны не поместилась бы в память. Значит и в MVT их
    неоткуда взять, кроме как перечитав написанное.

    Это не обходной путь, а следствие: слой, который не влезает в память при
    записи, не влезет в неё и при перекодировании. Читаем по одному тайлу.
    """
    if not os.path.isdir(target_dir):
        return
    tail = f"_{set_name}.json"
    for name in sorted(os.listdir(target_dir)):
        if not name.startswith("road2_") or not name.endswith(tail):
            continue
        try:
            with open(os.path.join(target_dir, name), encoding="utf-8") as handle:
                payload = json.load(handle)
        except (OSError, ValueError):
            continue
        for entry in payload.get("roads") or []:
            if len(entry) < 3:
                continue
            kind, flags, flat = entry[0], entry[1], entry[2]
            if len(flat) < 4 or len(flat) % 2:
                continue
            points, lat, lon = [], 0, 0
            for i in range(0, len(flat), 2):
                if i == 0:
                    lat, lon = flat[0], flat[1]
                else:
                    lat += flat[i]
                    lon += flat[i + 1]
                points.append((lon / SCALE, lat / SCALE))
            yield kind, flags, points


def written_hires_areas(path, scale=MVT_SURFACE_SCALE):
    """Читать высокоточный поток полотна (1e-6° ≈ 0,11 м), записанный stream_surface."""
    if not path or not os.path.exists(path):
        return
    opener = gzip.open if path.endswith(".gz") else open
    with opener(path, "rt", encoding="utf-8") as handle:
        for line in handle:
            line = line.strip()
            if not line:
                continue
            try:
                entry = json.loads(line)
            except ValueError:
                continue
            if len(entry) < 3:
                continue
            kind, flags, flat = entry[0], entry[1], entry[2]
            if len(flat) < 4 or len(flat) % 2:
                continue
            points, lat, lon = [], 0, 0
            for i in range(0, len(flat), 2):
                if i == 0:
                    lat, lon = flat[0], flat[1]
                else:
                    lat += flat[i]
                    lon += flat[i + 1]
                points.append((lon / scale, lat / scale))
            yield kind, flags, points


LANE_CONFLICTS_FILE = "lane_conflicts.json"


def write_lane_conflicts(target_dir, conflicts):
    """Где разметка полос спорит со стрелками turn:lanes — очередь панели
    рядом с тайлами, вне индекса: телефону она не нужна."""
    spots = [{"at": list(d["at"]), "marked": d["разметка"], "turns_count": d["turn:lanes"],
              "width": d["ширина"], "bearing": d.get("азимут"), "turns": d.get("стрелки") or []}
             for d in conflicts]
    os.makedirs(target_dir, exist_ok=True)
    path = os.path.join(target_dir, LANE_CONFLICTS_FILE)
    with open(path + ".tmp", "w", encoding="utf-8") as handle:
        json.dump({"version": 1, "spots": spots}, handle, separators=(",", ":"))
    os.replace(path + ".tmp", path)
    return len(spots)


def build_mvt(roads, target_dir, areas=(), points=(), far=(),
              zoom=ZOOM_DETAIL, far_zoom=ZOOM_FAR, handles=64,
              written_sets=("h", "d"), far_areas=(), places=(), widths=None,
              crossings=(), trees=(), parking=(), planted=(), signs=(),
              surface_path=None, slim=False, road_meta=None, busways=(), transit_stops=()):
    """Написать .mvt под target_dir/mvt/<z>/<x>/<y>.mvt. Возвращает {путь: байты}.

    `busways` — автобусный коридор (build_roads.collect_busways): в roads сети
    его нет, он только рисуется. `transit_stops` — build_roads.collect_transit_stops.

    `surface_path` — поток полотна в высоком разрешении (1e-6°), если собран рядом.
    `slim=True` — не писать слои, которые современный клиент берёт из OMT
    (houses, land, places, зум 11, не-лежачие точки points).
    """
    work = os.path.join(target_dir, "_mvt")
    buckets = _Buckets(work, handles)
    try:
        widths = ring_widths(roads, widths or {})
        road_meta = road_meta or {}
        # Лента внутри асфальта другой (карман поворота, полоса разгона): своей
        # жёлтой кромки у неё нет — она рисовала жёлтые клинья посреди
        # проспекта (Навои у Драмтеатра, 07.10.2026).
        overlap = OverlapIndex(roads, widths, road_meta)
        busways, crossing_over = corridor_parallel(busways, roads, widths)
        # Асфальт коридора доходит до узла, как у полос проезжей; кончаются у
        # него только линии и «А».
        bus_marks, ends_trimmed = trim_corridor_ends(busways, crossing_cores(roads))
        if ends_trimmed:
            print(f"        коридор: концов у перекрёстков обрезано {len(ends_trimmed)}")
        if crossing_over:
            print(f"        коридор: переходных участков {len(crossing_over)}, "
                  f"{sum(m for _c, m in crossing_over):.0f} м не рисуются")
            for (lon, lat), metres in sorted(crossing_over, key=lambda item: -item[1])[:20]:
                print(f"          переход {lat:.5f},{lon:.5f}  {metres:.0f} м")
        overlap.add_busways(busways)
        on_corridor = corridor_stops(transit_stops, busways, roads)
        platform_rings = [ring for _c, ring, _n, _s in on_corridor if ring]
        platforms = JunctionMask(platform_rings) if platform_rings else None
        tapers = taper_targets(roads, widths)
        # Мост — одной линией: куски моста с прямыми торцами давали поперечные
        # швы на настиле (аудит 28.G, №2).
        merged, bridges = bridge_chains(roads, widths, overlap)
        for road, width in bridges:
            _put(buckets, zoom, LAYER_ROADS, mvt.LINESTRING, road[2], _road_props(road, width))
        for road in roads:
            if id(road) in merged:
                continue
            props = _road_props(road, widths.get(id(road)))
            # Лента по контуру проезжей части из OSM: бордюр рисует контур.
            if road[0] <= 7 and (id(road) in build_roads.TRACED_ROADS
                                 or inner_share(road, overlap) >= INNER_ROAD_SHARE):
                props["inner"] = True
            if id(road) in build_roads.TRACED_FILL:
                props["traced"] = True
            # Мост не сужается ступенями: каждая ступень — шов на настиле.
            taper = None if road[1] & FLAG_BRIDGE else tapers.get(id(road))
            for piece, width in tapered_pieces(road, props["width"], taper):
                piece_props = dict(props)
                if width != props["width"]:
                    piece_props["width"] = width
                    piece_props.pop("stub", None)
                _put(buckets, zoom, LAYER_ROADS, mvt.LINESTRING, piece, piece_props)
        for road in busways:
            _put(buckets, zoom, LAYER_ROADS, mvt.LINESTRING, road[2], busway_props(road))
        for ring in platform_rings:
            _put(buckets, zoom, LAYER_SURFACE, mvt.POLYGON, ring,
                 {"kind": AREA_MEDIAN, "island": True, "concrete": True, "bus": True})
        for centre, _ring, name, sides in on_corridor:
            _put(buckets, zoom, LAYER_TRANSIT, mvt.POINT, [centre],
                 {"kind": "stop", "name": name} if name else {"kind": "stop"})
            for road, start, end, side in sides:
                line = stop_zigzag(road, start, end, side)
                if line:
                    _put(buckets, zoom, LAYER_TRANSIT, mvt.LINESTRING, line, {"kind": "zigzag"})
        if busways:
            print(f"        коридор: лент {len(busways)}, остановок на островке {len(on_corridor)}, "
                  f"зигзагов {sum(len(item[3]) for item in on_corridor)}")
        for portal in tunnel_portals(roads, widths, tapers):
            _put(buckets, zoom, LAYER_SURFACE, mvt.LINESTRING, portal, {"kind": KIND_TUNNEL_PORTAL})
        if not slim:
            for road in far:
                _put(buckets, far_zoom, LAYER_ROADS, mvt.LINESTRING, road[2],
                     _road_props(road))
            for kind, flags, shape in far_areas:
                _put(buckets, far_zoom, LAYER_LAND, mvt.POLYGON, shape,
                     _area_props(kind, flags))
            for place in places:
                props = place_properties(place)
                if props is None:
                    continue
                spot = list(place[2][:1])
                _put(buckets, zoom, LAYER_PLACES, mvt.POINT, spot, props)
                if props["rank"] in FAR_PLACE_RANKS:
                    _put(buckets, far_zoom, LAYER_PLACES, mvt.POINT, spot, props)
        for spot, props in signs:
            _put(buckets, zoom, LAYER_SIGNS, mvt.POINT, [spot], props)
        def lay(kind, flags, shape, concrete=None):
            layer_name = _layer_of(kind)
            if slim and layer_name in (LAYER_LAND, LAYER_HOUSES):
                return
            props = _area_props(kind, flags)
            if kind == AREA_MEDIAN and flags & 1 and (is_concrete(flags, shape) if concrete is None else concrete):
                props["concrete"] = True
            _put(buckets, zoom, layer_name,
                 mvt.POLYGON if flags & 1 else mvt.LINESTRING, shape, props)

        for kind, flags, shape in areas:
            lay(kind, flags, shape)
        # Дома и поверхность — из уже написанных тайлов (или hires-потока): в памяти их нет.
        signals = _signal_grid(points)
        boxes, junction_areas, strips, drawn_islands = [], [], [], []
        kerb_cover, kerb_lines = [], []
        visible_medians = []
        corner_areas = []
        # Полотно — только у стрелок: вся страна в память не влезет.
        arrow_area = arrow_cells(points, _SIGNAL_CELL)
        tree_area = {(int(t[0] / JunctionMask.CELL), int(t[1] / JunctionMask.CELL))
                     for t in list(trees) + list(planted)}
        asphalt_rings, tree_asphalt = [], []
        active_sets = tuple(s for s in written_sets if not (slim and s == "h"))
        for set_name in active_sets:
            stream = (written_hires_areas(surface_path)
                      if (set_name == "d" and surface_path and os.path.exists(surface_path))
                      else written_areas(target_dir, set_name))
            for kind, flags, shape in stream:
                if kind in (AREA_ROAD, AREA_JUNCTION, AREA_JUNCTION_BOX, AREA_FILLET) and flags & 1:
                    if near_cells(shape, arrow_area, _SIGNAL_CELL):
                        asphalt_rings.append(shape)
                    if tree_area and near_cells(shape, tree_area, JunctionMask.CELL):
                        tree_asphalt.append(shape)
                if kind == AREA_JUNCTION_BOX:
                    boxes.append(shape)
                if kind == AREA_FILLET and flags & 1 and not flags & build_roads.FILLET_GAP:
                    corner_areas.append(shape)
                # Перемычка между двумя направлениями одной улицы (вид 8 с
                # флагом полосы) — не перекрёсток. Попадая в маску больших
                # узлов, она стирала пунктир на 150–200 м магистрали подряд
                # (Малая кольцевая, 06.10.2026), а в центрах узлов — сбивала
                # стоп-линии двусторонних дорог.
                if kind in (AREA_JUNCTION, AREA_JUNCTION_BOX) and flags & 1 and not (
                        kind == AREA_JUNCTION and flags & 2):
                    junction_areas.append(shape)
                if kind in (AREA_JUNCTION, AREA_JUNCTION_BOX) and flags & 1:
                    kerb_cover.append(shape)
                if kind == AREA_KERB:
                    kerb_lines.append((flags, shape))
                    continue
                if kind == AREA_MEDIAN and flags & 4:
                    drawn_islands.append(shape)
                if (kind == AREA_MEDIAN and flags & 2) or kind == AREA_DIVIDER:
                    strips.append((kind, flags, shape))
                    continue
                if kind == AREA_MEDIAN and flags & 1:
                    visible_medians.append(shape)
                lay(kind, flags, shape)
        # Островки большого кольца — бетон с бордюром поверх площади узла.
        for shape, concrete in ring_islands(roads, widths, busways, keep=list(trees) + list(planted),
                                            green=[shape for kind, _f, shape in areas if kind == build_roads.AREA_GREEN]):
            lay(AREA_MEDIAN, 1 | 4, shape, concrete=concrete)
            drawn_islands.append(shape)
        # Бордюр угла — после всех площадей узлов: режется их глубиной.
        kerb_mask = KerbMask(kerb_cover)
        corner_kerbs = []
        for flags, shape in kerb_lines:
            for piece in kerb_mask.clip_kerb(shape):
                for kept in off_corridor(piece, overlap, KERB_CLIP_STEP_METERS, KERB_MIN_METERS):
                    lay(AREA_KERB, flags, kept)
                    corner_kerbs.append(kept)
        del kerb_lines, kerb_mask
        # Разметка — после узлов: режется их площадью.
        # Маска разметки — только настоящие перекрёстки: ядра пересечений
        # улиц, середины узлов и площади узлов рядом с ними. Площадь узла у
        # примыкания двора (46–59 м поперёк проспекта) резала пунктир Беруни
        # через каждые 80 м.
        cores = crossing_cores(roads)
        # Плюс любая БОЛЬШАЯ площадь узла: там, где поворотные полосы начерчены
        # отдельными лентами, их пунктир шёл паутиной через весь перекрёсток
        # (41.281, 69.195; метрика dashes_in_junction — 146 м на 1 км).
        # Заплатки на стыках лент одной улицы меньше BIG_JUNCTION_M2.
        big = [ring for ring in junction_areas if _ring_area(ring) >= BIG_JUNCTION_M2]
        # Островок из OSM — бордюр: пунктир сквозь него не идёт.
        near_cores = crossing_areas(junction_areas, cores + boxes)
        mask = JunctionMask(cores + boxes + big + drawn_islands + near_cores)
        # Брусок разделительной идёт через переход, как у Яндекса: зебра
        # ложится на него сверху, а не рвёт его (Навои у театра, 16.12.2026).
        divider_mask = JunctionMask(cores + boxes + big + drawn_islands + near_cores)
        # Пунктир полос режется только там, где сходятся РАЗНЫЕ улицы. Большая
        # площадь вдоль одной улицы — разворот между её направлениями, слияние
        # съезда — прерывает разделительную, но не полосы: проспект идёт через
        # неё насквозь, а пунктир пропадал на 100–150 м (Малая кольцевая,
        # 06.10.2026). Разделительные, стрелки и двойная — по полной маске.
        street_names = StreetNames(roads)
        # Площади у узлов большого кольца пунктир не режут: кольцо и сквозной
        # проезд обрезаются у поперечной дороги сами (_markings).
        plain_areas = off_big_rings(junction_areas, roads)
        marks_mask = JunctionMask(cores + boxes + drawn_islands
                                  + crossing_areas(plain_areas, cores + boxes)
                                  + marking_junction_areas(plain_areas, street_names))
        # Зебры, которые рисуются, — до разметки: пунктир не идёт сквозь
        # переход (Зарканар, 05.10.2026).
        zebra_nodes = defaultdict(list)
        for point in points:
            if point[0] == 5 and point[1] & PFLAG_PAINTED:
                lon, lat = point[2][0]
                zebra_nodes[(int(lon / _SIGNAL_CELL), int(lat / _SIGNAL_CELL))].append((lon, lat))
        drawn_crossings = [(line, marked) for line, marked in crossings
                           if marked or any(_near_crossing_way(spot, zebra_nodes, NODE_ON_WAY_METERS)
                                            for spot in line)]
        # Зебра-узел (переход в OSM точкой, без линии) — та же подгонка, что
        # у линий: поперёк оси, слияние дублей, выравнивание по лентам. Сама по
        # себе она рисовалась штрихами по своему азимуту, и две точки в 3 м
        # друг от друга давали двойную зебру (Беруни у Чорсу, 06.10.2026).
        drawn_way_spots = defaultdict(list)
        for line, _marked in drawn_crossings:
            for lon, lat in line:
                drawn_way_spots[(int(lon / _SIGNAL_CELL), int(lat / _SIGNAL_CELL))].append((lon, lat))
        drawn_crossings += [(node_zebra_line(point[1], point[2][0]), True) for point in points
                            if point[0] == 5 and point[1] & PFLAG_PAINTED and point_width(point[1]) > 0
                            and not _near_crossing_way(point[2][0], drawn_way_spots)]
        zebra_fitter = ZebraFitter(roads, widths)
        fitted_zebras_meta = fit_zebras(drawn_crossings, zebra_fitter, with_meta=True)
        # Зебры, скрытые модератором (hide_generated): рядом с его точкой.
        fitted_zebras_meta = [item for item in fitted_zebras_meta
                              if not build_roads.paint_hidden("crossing", item[0])]
        fitted_zebras = [(line, marked) for line, marked, *_ in fitted_zebras_meta]
        zebra_centres = zebra_centre_grid(fitted_zebras)
        mask.add_zebras([line for line, _marked in fitted_zebras])
        marks_mask.add_zebras([line for line, _marked in fitted_zebras])
        # Разделительная полоса лежит ПОВЕРХ площади узла (ради носа у
        # перехода), и обрывок полосы между лентами поворотов внутри
        # перекрёстка вылез зелёной кляксой в его середине (28.09.2026).
        # Полоса, чей центр внутри узла, — не разделительная проспекта.
        # Перекрывающиеся разделительные одной улицы (основной ход и дублёр
        # дают несколько пар встречных лент) рисовали поверх друг друга
        # бордюры и носы — жёлтые петли на эстакаде Ахмада Дониша
        # (05.10.2026). Из накрывающих друг друга остаётся бо́льшая.
        strips = drop_overlapping_strips(strips)
        bands = [box for box in (zebra_box(line) for line, _m in fitted_zebras) if box]
        # Запас шире радиуса скругления носа: скруглённый обрубок отходит от
        # полосы перехода до STRIP_NOSE_RADIUS_METERS.
        touch_bands = JunctionMask([box for box in (zebra_box(line, STRIP_ZEBRA_EXTEND_METERS + 2.0,
                                                              STRIP_ZEBRA_CLEAR_METERS + 2.0)
                                                     for line, _m in fitted_zebras) if box])
        # Медиана под коридором — асфальт коридора, а не газон.
        bus_rings = busway_ribbons(busways, BUS_MEDIAN_CLEAR_METERS)
        strip_cover = JunctionMask(kerb_cover + bands + bus_rings)
        bus_touch = JunctionMask(busway_ribbons(busways, 3.0)) if bus_rings else None
        junction_cover = JunctionMask(kerb_cover)
        band_cover = JunctionMask(bands)
        road_classes = {id(road): road[0] for road in roads}
        # Для разделителей важна физическая площадь всех узлов и углов.
        # Маска разметки намеренно пропускает небольшие примыкания одной
        # улицы, но оставлять на их асфальте островок-разделитель нельзя.
        median_mask = JunctionMask(junction_areas + boxes + corner_areas)
        median_mask.add_zebras([line for line, _marked in fitted_zebras])
        del kerb_cover
        for kind, flags, shape in strips:
            if kind == AREA_DIVIDER:
                # Брусок режется площадью перекрёстка, но не переходом.
                for piece in divider_mask.clip(shape):
                    for kept in off_corridor(piece, overlap):
                        lay(kind, flags, kept)
            else:
                # Сначала рез по площадям узла и переходам, потом проверка
                # куска: остров теперь доходит до самого узла (median_stops),
                # и целиком его центр часто внутри площади.
                kept, shards = clip_strip(shape, strip_cover)
                for piece in shards:
                    lay(AREA_JUNCTION, fill_flags_near(piece, zebra_fitter, road_classes), grown(piece))
                # Бетон или газон — по целому острову: обрезок узкого носа
                # не должен менять цвет (Мустакиллик).
                concrete = is_concrete(flags, shape)
                for piece in kept:
                    raw = getattr(piece, "raw", piece)
                    if (piece is not shape and is_crossing_stub(piece, touch_bands)) \
                            or is_corridor_stub(raw, bus_touch):
                        # Обрубок между переходом и узлом — не остров: асфальт.
                        lay(AREA_JUNCTION, fill_flags_near(raw, zebra_fitter, road_classes), grown(raw))
                        continue
                    if strip_outside_junction(piece, median_mask):
                        lay(kind, flags, piece, concrete)
                        visible_medians.append(piece)
                        for bit in getattr(piece, "bits", ()):
                            lay(AREA_JUNCTION, fill_flags_near(bit, zebra_fitter, road_classes), grown(bit))
                    else:
                        lay(AREA_JUNCTION, fill_flags_near(raw, zebra_fitter, road_classes), grown(raw))
                for piece in (strip_remainder(shape, band_cover, junction_cover)
                              if not (len(kept) == 1 and kept[0] is shape) else []):
                    # Асфальт на месте острова — перемычкой (флаг полосы): не
                    # маска узла и не мера контура, цвета соседней площади.
                    lay(AREA_JUNCTION, fill_flags_near(piece, zebra_fitter, road_classes), grown(piece))
        del strip_cover, junction_cover, band_cover, bands, touch_bands, road_classes, median_mask, bus_touch
        # Пунктир не должен проходить по разделительной. Учитываем только
        # оставленные полосы: отброшенная внутри узла полоса не режет дорогу.
        # Мосты по-прежнему обходят наземную маску в _markings.
        marks_mask.add_polygons(visible_medians)
        # Регулируемые перекрёстки — после всех центров: светофор отдаётся
        # ближайшему узлу. Центры — и «середины узла» (вид 10), и ядра
        # перекрёстков двух улиц: середины узла у многих перекрёстков нет вовсе
        # (Беруни × Сакичмон, 05.10.2026), и светофоры там не появлялись.
        confirmed = confirmed_signals(points)
        # Большое кольцо — один регулируемый узел с центром в середине круга:
        # значки встают у стоп-линий въездов, по одному на подход.
        ring_circles = build_roads.big_ring_circles(roads)
        ring_discs = [_centre_ring(lon, lat, radius) for (lon, lat), radius in ring_circles]
        junctions = regulated_junctions(boxes + crossing_cores(roads) + ring_discs, junction_areas, signals,
                                        confirmed)
        # Светофор, поставленный человеком, рисуется всегда: у своего узла или
        # отдельным значком (place_confirmed).
        junctions, loose = place_confirmed(junctions, confirmed)
        # Значки подходов ставятся у стоп-линий — после них (ниже).
        light_junctions = junctions
        if confirmed:
            at_junctions = len({spot for _zone, lights in junctions for spot in lights} & confirmed)
            print(f"MVT светофоры от человека: {len(confirmed)} — у узлов {at_junctions}, "
                  f"остальные {len(confirmed) - at_junctions} — отдельными значками: {len(loose)}")
        # Зебры — подогнанные к подходам (fit_zebras): и линии переходов, и
        # размеченные узлы, одним слоем.
        for line, _marked in fitted_zebras:
            _put(buckets, zoom, LAYER_PAINT, mvt.LINESTRING, line, {"kind": KIND_ZEBRA_WAY})
        # Деревья — после полотна: на проезжей части крону не рисуем (в OSM
        # точку дерева ставят и на кромке, и на осевой). У каждой кроны свой
        # размер — одинаковые круги читались «мячиками» (Чорсу, 06.10.2026).
        on_road = JunctionMask(tree_asphalt + bus_rings)
        del tree_asphalt
        for tree in trees:
            if on_road.covers(tree):
                continue
            size = tree_size(tree)
            _put(buckets, zoom, LAYER_TREES, mvt.POINT, [tree], {"size": size})
            # Объёмное дерево: ствол и крона ярусами (узкий низ, широкая
            # середина, сужающийся верх). Один цилиндр в наклоне читался
            # зелёной банкой (06.10.2026); ярусы дают округлый силуэт.
            for ring, props in tree_tiers(tree, size):
                _put(buckets, zoom, LAYER_TREES, mvt.POLYGON, ring, props)
        # Досаженные в парках (30.A): точка с planted — тень кроны (плоской
        # кроны и блика у них нет: они видны только объёмом, с TREE_3D_FROM).
        for tree in planted:
            if on_road.covers(tree):
                continue
            size = tree_size(tree)
            _put(buckets, zoom, LAYER_TREES, mvt.POINT, [tree], {"size": size, "planted": True})
            for ring, props in tree_tiers(tree, size, planted=True):
                _put(buckets, zoom, LAYER_TREES, mvt.POLYGON, ring, props)
        # Парковки — площадка и разметка мест; места на проездах (оси дорог
        # сети, включая внутренние проезды площадки) не рисуются.
        if parking:
            import parking as parking_rules
            axes = RoadAxes(roads, around=[ring for ring, _kind in parking])
            near_road = axes.near
            for ring, kind in parking:
                _put(buckets, zoom, LAYER_PARKING, mvt.POLYGON, ring, {"kind": "lot"})
                if kind in parking_rules.SKIP_KINDS:
                    continue
                for line in parking_rules.stall_lines(ring, near_road, axes.aisles_in(ring)):
                    _put(buckets, zoom, LAYER_PARKING, mvt.LINESTRING, line, {"kind": "stall"})
        # Тротуар полосой вдоль магистралей: асфальт больше не упирается прямо
        # в газон. Только там, где у кромки нет другой ленты, узла или
        # разделительной: на стороне разделительной и между проспектом и
        # дублёром тротуара нет (07.10.2026).
        # Ограждения по обеим кромкам мостов и эстакад: используем склеенные
        # цепочки мостов (без разрывов на стыках) и передаём level=2 для верхнего яруса.
        for road, width in bridges:
            if road[0] <= 5 and len(road[2]) >= 2:
                b_props = {"kind": "parapet", "level": 2} if road[1] & FLAG_LEVEL_UP else {"kind": "parapet"}
                for ring in barrier_strips(road[2], width / 2.0):
                    _put(buckets, zoom, LAYER_BARRIERS, mvt.POLYGON, ring, b_props)
        for road in roads:
            if id(road) in merged:
                continue
            if road[0] <= 5 and road[1] & FLAG_BRIDGE and len(road[2]) >= 2:
                half = (widths.get(id(road)) or road_width_meters(road[0], lanes_of(road[1]))) / 2.0
                b_props = {"kind": "parapet", "level": 2} if road[1] & FLAG_LEVEL_UP else {"kind": "parapet"}
                for ring in barrier_strips(road[2], half):
                    _put(buckets, zoom, LAYER_BARRIERS, mvt.POLYGON, ring, b_props)
        for road in roads if SIDEWALKS_ENABLED else ():
            if not SIDEWALK_MIN_CODE <= road[0] <= SIDEWALK_MAX_CODE or road[1] & (FLAG_BRIDGE | FLAG_TUNNEL):
                continue
            half = (widths.get(id(road)) or road_width_meters(road[0], lanes_of(road[1]))) / 2.0
            for ring in sidewalk_bands(road, half, overlap, mask):
                _put(buckets, zoom, LAYER_SIDEWALKS, mvt.POLYGON, ring, {"cls": road[0]})
        leaders = arrow_leaders(points)
        asphalt = JunctionMask(asphalt_rings)
        del asphalt_rings
        # Тротуар огибает угол перекрёстка по его бордюру: без этого полосы
        # вдоль улиц обрывались у устья, и угол оставался голым газоном.
        for line in corner_kerbs if SIDEWALKS_ENABLED else ():
            for ring in corner_sidewalk(line, asphalt):
                _put(buckets, zoom, LAYER_SIDEWALKS, mvt.POLYGON, ring, {"cls": 0})
        del corner_kerbs
        junction_centres = defaultdict(list)
        for ring in junction_areas:
            cx, cy = _box_centre(ring)
            junction_centres[(int(cx / _SIGNAL_CELL), int(cy / _SIGNAL_CELL))].append((cx, cy))
        # Стоп-линии — до стрелок: стрелки встают от них.
        stop_lines = {}
        for index, point in enumerate(points):
            code, flags, spot = point[0], point[1], point[2]
            lines = []
            if code == 1 and not flags & PFLAG_ONEWAY:
                line = two_way_stop_line(flags, spot[0], junction_centres)
                if line:
                    lines.append((fit_stop_line(line, _line_bearing(line, flags), zebra_fitter,
                                                zebra_centres, True), 1))
            if code in (1, 3):
                lines.extend((fit_stop_line(line, point_azimuth(flags), zebra_fitter, zebra_centres), code)
                             for line in road_paint(code, flags, spot[0]))
            lines = [(line, kind) for line, kind in lines if line]
            if lines:
                stop_lines[index] = lines
        # Стоп-линии на подходах регулируемого узла, у которых своего
        # светофора в OSM нет: светофоры часто стоят одним узлом на весь
        # перекрёсток, и стоп-линия была на одном подходе из четырёх.
        known = StopIndex(line for lines in stop_lines.values() for line, _code in lines)
        extra = approach_stop_lines(fitted_zebras_meta,
                                    zebra_fitter, signals, junction_centres, known)
        del zebra_fitter, fitted_zebras_meta   # дальше не нужен, а по стране это гигабайты
        if extra:
            # Линия перед зеброй — главная на своём подходе: прежняя, стоящая
            # позади неё (по точке светофора, далеко от узла), уже лишняя —
            # стрелки вставали между двумя стоп-линиями (07.10.2026).
            fresh = StopIndex(extra)
            for index in list(stop_lines):
                kept = [(line, kind) for line, kind in stop_lines[index]
                        if not _superseded(line, fresh)]
                if kept:
                    stop_lines[index] = kept
                else:
                    del stop_lines[index]
            stop_lines[-1] = [(line, 1) for line in extra]
        # Стоп-линии, скрытые модератором (hide_generated).
        for index in list(stop_lines):
            kept = [(line, kind) for line, kind in stop_lines[index]
                    if not build_roads.paint_hidden("stop_line", line)]
            if kept:
                stop_lines[index] = kept
            else:
                del stop_lines[index]
        stops = StopIndex(line for lines in stop_lines.values() for line, _code in lines)
        zebra_lines = StopIndex(line for line, _marked in fitted_zebras)
        for zone, lights in light_junctions:
            # Жёлтой сетки нет (у Яндекса её нет): зона только решает,
            # регулируемый ли перекрёсток и где его центр. Значки подходов —
            # с 16,5 (approach отличает их от значков старых тайлов), на обзоре
            # 16–16,5 — один значок в центре узла.
            centre = waffle_centre(zone)
            on_ring = any(_metres(centre, c) <= r for c, r in ring_circles)
            placed = ring_lights(lights, stops) if on_ring else approach_lights(zone, lights, stops, zebra_lines)
            for light in placed:
                _put(buckets, zoom, LAYER_SURFACE, mvt.POINT, [light],
                     {"kind": KIND_APPROACH_LIGHT, "approach": True})
            _put(buckets, zoom, LAYER_SURFACE, mvt.POINT, [waffle_centre(zone)], {"kind": KIND_NODE_LIGHT})
        for light in loose:
            _put(buckets, zoom, LAYER_SURFACE, mvt.POINT, [light], {"kind": KIND_APPROACH_LIGHT})
        # Разметка — после стоп-линий: полосы и сплошные обрываются у стоп-линии,
        # а не проходят сквозь неё крестом (Кумарик, 07.10.2026).
        marks_mask.add_zebras([line for line, _m in fitted_zebras]
                              + [line for lines in stop_lines.values() for line, _code in lines])
        for line, centre, solid, on_bridge in _markings(roads, widths, marks_mask, overlap,
                                                        road_meta, True):
            if centre == CENTRE_DOUBLE:
                # Двойная сплошная 1.3 ПДД: две параллельные линии ±0,20 м.
                for side in (-DOUBLE_SOLID_HALF_METERS, DOUBLE_SOLID_HALF_METERS):
                    twin = _offset_polyline(line, side)
                    props = {"centre": CENTRE_SOLID, "double": True}
                    if on_bridge:
                        props["bridge"] = True
                    if on_bridge == 2:
                        props["level"] = 2
                    _put(buckets, zoom, LAYER_MARKINGS, mvt.LINESTRING, twin, props)
                continue
            props = {"centre": centre} if centre else {"verified": True}
            if solid and not centre:
                props["solid"] = True
            if on_bridge:
                props["bridge"] = True
            if on_bridge == 2:
                props["level"] = 2
            _put(buckets, zoom, LAYER_MARKINGS, mvt.LINESTRING, line, props)
        for line, props in busway_lines(bus_marks, marks_mask, platforms):
            _put(buckets, zoom, LAYER_MARKINGS, mvt.LINESTRING, line, props)
        # Индекс лент живёт до стрелок: ряд делит нарисованную ленту под собой.
        crossings = zebra_lines
        arrows_past_stop = 0
        # Почему ряд не встал: последняя причина из поисков места по подходу.
        arrows_skipped = Counter()
        # Ряды, не вставшие из-за спора данных (lanes ≠ turn:lanes) — кандидаты
        # на правку OSM: самые заметные (шире лента, больше полос) — в лог.
        conflicts = []
        placed_arrow_spots = []
        for line, kind in stop_lines.get(-1, ()):
            _put(buckets, zoom, LAYER_PAINT, mvt.LINESTRING, line, {"kind": kind})
        for index, point in enumerate(points):
            code, flags, spot = point[0], point[1], point[2]
            for line, kind in stop_lines.get(index, ()):
                _put(buckets, zoom, LAYER_PAINT, mvt.LINESTRING, line, {"kind": kind})
            if code == 5:
                # Краска перехода — в fit_zebras; точка остаётся приложению (если не slim).
                if not slim:
                    _put(buckets, zoom, LAYER_POINTS, mvt.POINT, list(spot),
                         point_properties(code, flags))
                continue
            # Лежачий и шлагбаум — значки на самой карте, их везём и в лёгких тайлах.
            if not slim or code in (2, 7):
                _put(buckets, zoom, LAYER_POINTS, mvt.POINT, list(spot),
                     point_properties(code, flags))
            if code not in (1, 3):
                for line in road_paint(code, flags, spot[0]):
                    _put(buckets, zoom, LAYER_PAINT, mvt.LINESTRING, line, {"kind": code})
            if code == POINT_LANE_ARROWS and index not in leaders:
                continue          # тот же подход, ряд ближе к перекрёстку уже есть
            if code != POINT_LANE_ARROWS:
                continue
            # Ряд — от стоп-линии своего подхода; нет её — по светофору, как раньше.
            ahead = stops.ahead(spot[0], point_azimuth(flags), point_width(flags))
            why = []
            if ahead is not None:
                row = placed_arrows(code, flags, spot[0], ARROW_BEFORE_STOP_METERS - ahead,
                                    mask.zebras_only(), asphalt, overlap.carriageway, overlap.crowded, why)
            else:
                row = placed_arrows(code, flags, spot[0], arrow_setback(flags, spot[0], signals),
                                    mask, asphalt, overlap.carriageway, overlap.crowded, why)
            if not row:
                reason, detail = why[-1] if why else ("в узле или на зебре", {})
                arrows_skipped[reason] += 1
                if detail:
                    conflicts.append(detail)
                continue
            if row_past_stop(row, point_azimuth(flags), stops, crossings):
                arrows_past_stop += 1
                continue
            for arrow, props in row:
                placed_arrow_spots.append(arrow)
                _put(buckets, zoom, LAYER_ARROWS, mvt.POINT, [arrow], props)
        bus_a_count = 0
        for spot, props in bus_lane_symbols(roads, widths, road_meta, marks_mask, overlap,
                                            zebra_lines, stops, placed_arrow_spots):
            _put(buckets, zoom, LAYER_ARROWS, mvt.POINT, [spot], props)
            bus_a_count += 1
        for spot, props in busway_symbols(bus_marks, marks_mask, zebra_lines, stops,
                                          placed_arrow_spots, platforms):
            _put(buckets, zoom, LAYER_ARROWS, mvt.POINT, [spot], props)
            bus_a_count += 1
        del overlap
        if bus_a_count:
            print(f"        значков выделенной полосы «А»: {bus_a_count}")
        if arrows_past_stop:
            print(f"        рядов стрелок за стоп-линией (не рисуются): {arrows_past_stop}")
        for reason, count in sorted(arrows_skipped.items()):
            print(f"        рядов стрелок без места ({reason}): {count}")
        conflicts.sort(key=lambda d: (-d["ширина"], -max(d["разметка"], d["turn:lanes"]), d["at"]))
        write_lane_conflicts(target_dir, conflicts)
        for detail in conflicts[:ARROW_CONFLICTS_LOGGED]:
            lat, lon = detail["at"]
            print(f"          lanes ≠ turn:lanes  {lat},{lon}  разметка {detail['разметка']}, "
                  f"turn:lanes {detail['turn:lanes']}, лента {detail['ширина']} м")
    finally:
        buckets.close()

    written = {}
    root = os.path.join(target_dir, "mvt")
    for key in sorted(buckets.keys):
        zoom_at, tile_x, tile_y = key.split("_")
        layers = OrderedDict()
        draft = os.path.join(work, key + ".jsonl.gz")
        with gzip.open(draft, "rt", encoding="utf-8") as handle:
            rows = [json.loads(line) for line in handle if line.strip()]
        # Черновик больше не нужен — сносим сразу, не дожидаясь конца обхода.
        # Иначе весь набор черновиков доживал бы до последнего тайла, и пик
        # диска складывался бы из них ПЛЮС растущего готового набора.
        os.remove(draft)
        # Порядок внутри тайла УСТОЙЧИВЫЙ: иначе те же данные дают разные
        # байты каждую неделю, и всё, что кэшируется по хэшу, качается заново.
        rows.sort(key=lambda row: (row[0], row[1], row[2][0], len(row[2])))
        for layer_name, geom_kind, shape, props in rows:
            layer = layers.get(layer_name)
            if layer is None:
                layer = layers[layer_name] = mvt.Layer(layer_name)
            layer.add(geom_kind, [[tuple(p) for p in shape]], props)
        blob = mvt.tile_bytes(list(layers.values()))
        if not blob:
            continue
        folder = os.path.join(root, zoom_at, tile_x)
        os.makedirs(folder, exist_ok=True)
        path = os.path.join(folder, f"{tile_y}.mvt")
        with open(path, "wb") as out:
            out.write(blob)
        written[f"{zoom_at}/{tile_x}/{tile_y}"] = {
            "sha256": hashlib.sha256(blob).hexdigest(),
            "bytes": len(blob),
        }
    shutil.rmtree(work, ignore_errors=True)
    # Индекс MVT — рядом с тайлами и по той же форме, что у нашего формата.
    #
    # Раньше дерево MVT ехало без подписи, и это было записано осознанно:
    # «MVT читает панель, а она за входом». В день, когда его начинает читать
    # ТЕЛЕФОН, посылка становится ложной: геометрия дорог у водителя обязана
    # приходить только от владельца ключа, иначе взломанный сервер рисует
    # человеку свои дороги. Правило 19 из ARCHITECTURE.md не смягчается —
    # подпись накрывает все тайлы разом через их sha256.
    payload = json.dumps({"version": 1, "tiles": written},
                         separators=(",", ":")).encode()
    with open(os.path.join(target_dir, "mvt_index_payload.json"), "wb") as handle:
        handle.write(payload)
    return written


# --- Указатели направлений у съездов: destination / destination:ref из OSM.
#
# Точка с текстом встаёт на съезд в SIGN_ALONG_METERS от его начала — там, где
# выбирают ряд. Съезд в OSM разрезан на куски с одним destination: указатель
# ставит только первый. Направление, совпадающее с именем самой дороги или
# улицы, в которую съезд упирается, не повторяется — имя и так подписано.
# Номеров съездов (motorway_junction + ref) в Узбекистане нет: 15 узлов на
# страну, ни одного с ref (выгрузка 29.11.2026).
#
# Классы — магистрали и их съезды: на улицах destination стоит ошибкой
# разметки (Нукус, жилые улицы).
SIGN_CLASSES = {"motorway", "motorway_link", "trunk", "trunk_link", "primary", "primary_link",
                "secondary", "secondary_link"}
SIGN_ALONG_METERS = 40.0
SIGN_MAX_LINES = 3
# Тот же текст ближе этого — тот же указатель (две ленты одного съезда).
SIGN_SAME_METERS = 60.0
SIGN_LINK_HOPS = 3
SIGN_NAME_KEYS = ("name", "name:ru", "name:uz", "name:en", "official_name")
_SIGN_APOSTROPHES = re.compile("[ʻʼ‘’`´]")
# Направление-улица («Karvonsaroy ko'chasi») — это имя улицы, его подписывает
# сама улица; дорога («halqa yo'li», «M39») — направление, остаётся.
SIGN_STREET_WORDS = {"улица", "ул.", "проспект", "кўчаси", "ko'chasi", "kochasi", "prospekti",
                     "street", "avenue", "kóshesi"}
_SIGN_ROUTE = re.compile(r"[a-zа-я]{1,2} ?-?\d+[a-zа-я]?", re.IGNORECASE)


def _sign_norm(text):
    return " ".join(_SIGN_APOSTROPHES.sub("'", str(text)).casefold().split())


def _sign_parts(value):
    out, seen = [], set()
    for part in str(value or "").split(";"):
        part = " ".join(part.split())
        if _SIGN_ROUTE.fullmatch(part):
            part = part.upper().replace(" ", "")
        if part and _sign_norm(part) not in seen:
            seen.add(_sign_norm(part))
            out.append(part)
    return out


def sign_text(properties, street_names=()):
    """Текст указателя: строки направлений, номер трассы — в начале первой.
    None — показывать нечего."""
    names = {_sign_norm(properties[k]) for k in SIGN_NAME_KEYS if properties.get(k)}
    names |= {_sign_norm(r) for r in _sign_parts(properties.get("ref"))}
    names |= {_sign_norm(n) for n in street_names if n}
    refs = [r for r in _sign_parts(properties.get("destination:ref")) if _sign_norm(r) not in names][:2]
    ref_norms = {_sign_norm(r) for r in refs}
    places = [p for p in _sign_parts(properties.get("destination"))
              if _sign_norm(p) not in names and _sign_norm(p) not in ref_norms
              and not SIGN_STREET_WORDS & set(_sign_norm(p).split())]
    if not places and not refs:
        return None
    lines = places[:SIGN_MAX_LINES]
    if refs:
        ref = " · ".join(refs)
        lines = [f"{ref} · {lines[0]}"] + lines[1:] if lines else [ref]
    return "\n".join(lines)


def _sign_metres(a, b):
    kx = 111_320 * math.cos(math.radians((a[1] + b[1]) / 2))
    return math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 111_320)


def sign_point_along(coords, metres):
    """Точка на линии в `metres` от начала (не дальше середины короткой линии)."""
    total = sum(_sign_metres(a, b) for a, b in zip(coords, coords[1:]))
    left = min(metres, total / 2)
    for a, b in zip(coords, coords[1:]):
        step = _sign_metres(a, b)
        if step >= left and step > 0:
            t = left / step
            return (a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t)
        left -= step
    return tuple(coords[-1])


def _sign_ways(path, needle=None):
    with open(path, encoding="utf-8") as handle:
        for line in handle:
            line = line.lstrip("\x1e").strip()
            if not line or (needle and needle not in line):
                continue
            try:
                feature = json.loads(line)
            except ValueError:
                continue
            geometry = feature.get("geometry") or {}
            if geometry.get("type") == "LineString" and len(geometry.get("coordinates") or ()) >= 2:
                yield feature.get("properties") or {}, [tuple(c[:2]) for c in geometry["coordinates"]]


def collect_signs(source_path):
    """Дороги OSM (geojsonl) → [((lon, lat), {"text": …})]."""
    if not source_path or not os.path.exists(source_path):
        return []
    # oneway=-1: линия нарисована против хода, начало съезда — её конец.
    ways, links = [], defaultdict(list)
    for props, coords in _sign_ways(source_path, '"highway'):
        if props.get("oneway") == "-1":
            coords = coords[::-1]
        if str(props.get("highway", "")).endswith("_link"):
            links[coords[0]].append(coords[-1])
        if props.get("highway") in SIGN_CLASSES and (props.get("destination") or props.get("destination:ref")):
            ways.append((props, coords))
    if not ways:
        return []
    # Куда съезд выводит: конец и до SIGN_LINK_HOPS съездов дальше по ходу —
    # там дорога, чьё имя и номер и так подписаны на карте.
    reach = {}
    for _props, coords in ways:
        seen, frontier = {coords[-1]}, [coords[-1]]
        for _hop in range(SIGN_LINK_HOPS):
            frontier = [end for spot in frontier for end in links.get(spot, ()) if end not in seen]
            seen.update(frontier)
        reach[coords[-1]] = seen
    names_at = {spot: set() for spots in reach.values() for spot in spots}
    for props, coords in _sign_ways(source_path, '"highway'):
        names = [props[k] for k in SIGN_NAME_KEYS if props.get(k)]
        names += _sign_parts(props.get("ref"))
        if names:
            for spot in coords:
                if spot in names_at:
                    names_at[spot].update(names)
    del links
    # Детерминированный порядок не зависит от порядка строк в geojsonl.
    ways.sort(key=lambda item: (item[1][0], item[1][-1],
                                str(item[0].get("destination") or ""),
                                str(item[0].get("destination:ref") or "")))
    out = []
    for index, (props, coords) in enumerate(ways):
        streets = set().union(*(names_at[spot] for spot in reach[coords[-1]]))
        text = sign_text(props, streets)
        if text is None:
            continue
        # Продолжение того же съезда; при замкнутом цикле одинаковых кусков
        # остаётся первый в детерминированном порядке, чтобы не потерять все.
        has_prev = any(other is not props and other_coords[-1] == coords[0]
                       and other.get("destination") == props.get("destination")
                       and other.get("destination:ref") == props.get("destination:ref")
                       for other, other_coords in ways)
        if has_prev:
            in_cycle = any(other_idx < index and other_coords[0] == coords[-1]
                           and other_coords[-1] == coords[0]
                           and other.get("destination") == props.get("destination")
                           and other.get("destination:ref") == props.get("destination:ref")
                           for other_idx, (other, other_coords) in enumerate(ways))
            # Пропускаем продолжение, если оно не единственный «первый» элемент цикла.
            first_of_cycle = (not in_cycle) and any(
                other_idx > index and other_coords[0] == coords[-1]
                and other_coords[-1] == coords[0]
                and other.get("destination") == props.get("destination")
                and other.get("destination:ref") == props.get("destination:ref")
                for other_idx, (other, other_coords) in enumerate(ways))
            if not first_of_cycle:
                continue      # продолжение того же съезда
        spot = sign_point_along(coords, SIGN_ALONG_METERS)
        if any(t == text and _sign_metres(s, spot) < SIGN_SAME_METERS for s, t in
               ((s, p["text"]) for s, p in out)):
            continue
        out.append((spot, {"text": text}))
    return out
