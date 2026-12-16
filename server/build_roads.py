#!/usr/bin/env python3
"""Сборка дорожных тайлов для схемы на приборке.

Зачем. Приложение чертит окрестные дороги само, без карты и без сети: приборка
это режим «телефон в держателе», и она обязана быть самым дешёвым экраном, а
не самым дорогим. Первым источником служил индекс лимитов скорости — он уже на
телефоне и несёт настоящую геометрию, но НЕ ЗНАЕТ ни класса дороги, ни моста,
ни односторонности, ни дворов. Всё это есть в OSM, и этот скрипт достаёт
именно их.

Вход:  roads.geojsonl — выгрузка OSM в формате GeoJSON Text Sequence
       (RFC 8142: каждая запись начинается с байта 0x1E — обычный json.loads
       по строке на нём падает, и это первое, обо что тут спотыкаешься).
Выход: каталог тайлов по 0.5° (~55 км) + index_payload.json.

Тайлы, а не один файл: вся страна — десятки мегабайт, а телефону нужна
окрестность. Дорога, задевшая несколько тайлов, кладётся в КАЖДЫЙ из них
целиком — дубль на границе стоит килобайты, а склейка по границам стоила бы
клиенту кода и ошибок.

Целостность: index_payload.json несёт sha256 каждого тайла. Владелец
подписывает ЕГО (publish_roads.sh, Ed25519-ключ живёт только у владельца) —
и подпись индекса накрывает все тайлы разом: подменённый на сервере или по
дороге тайл не сойдётся по хэшу и будет отброшен телефоном.

Формат тайла (экономия важнее читаемости — файл едет на телефоны):

    {"version": 1, "roads": [[cls, flags, [lat, lon, dlat, dlon, …]], …]}

    cls    — код класса дороги (см. CLASS_CODES)
    flags  — биты: 1 = одностороннее, 2 = мост, 4 = тоннель
    коорды — первая точка абсолютная в 1e-5°, дальше ДЕЛЬТЫ в тех же единицах.
             1e-5° ≈ 1,1 м: мельче для схемы бессмысленно, а дельты в целых
             жмутся gzip в разы лучше, чем полные числа с плавающей точкой.

Индекс по сетке строит уже приложение при загрузке — так же, как для лимитов.
Дублировать его в файле значило бы возить одно и то же дважды.

Запуск на VPS (обычно через publish_roads.sh с локальной машины владельца):
    python3 build_roads.py --in /opt/radarmap/work/roads.geojsonl \\
                          --tiles /opt/radarmap/work/roads_tiles
"""
import argparse
import gzip
import hashlib
import json
import math
import os
import re
import shutil
import sys
import time
from collections import Counter, OrderedDict, defaultdict

import search_names
import search_streets
import carriageway
import surface_check
import tree_planting

# Что рисуем. Пешеходное, тропы и велодорожки не берём: схема про то, где
# едет машина, а лишние линии превращают её в паутину.
CLASS_CODES = {
    "motorway": 1, "motorway_link": 1,
    "trunk": 2, "trunk_link": 2,
    "primary": 3, "primary_link": 3,
    "secondary": 4, "secondary_link": 4,
    "tertiary": 5, "tertiary_link": 5,
    "residential": 6, "unclassified": 6, "living_street": 6,
    "service": 7,
}

FLAG_ONEWAY, FLAG_BRIDGE, FLAG_TUNNEL = 1, 2, 4
# Замкнутая дорога: кольцевая развязка или круговой проезд. Клиент замыкает
# контур и не рисует на ней шевроны — стрелки по кругу читаются как ошибка.
FLAG_RING = 8

# --- Полосы: СТАРШИЕ БИТЫ ТОГО ЖЕ ПОЛЯ, а не пятый элемент записи.
#
# Пятый элемент выглядит очевидным решением и уронил бы разбор ЦЕЛОГО тайла у
# каждой установленной сборки: RoadTiles.swift принимает записи длиной 3 или 4
# и на пятом возвращает nil на весь квадрат — телефон потерял бы не одну
# дорогу, а весь регион. Старших битов старый клиент не видит вовсе: он читает
# flags масками (& 1, & 2, & 4, & 8), и лишние единицы для него ничто.
FLAG_LANES_SHIFT = 4
FLAG_LANES_MASK = 0b1111 << FLAG_LANES_SHIFT
MAX_LANES = 15
# Полосы ЗНАЕМ, а не предположили по классу.
#
# Без этого бита по тайлу нельзя отличить измеренное от подставленного: у
# дороги без тега lanes стоит дефолт класса, и выглядит он ровно так же, как
# настоящее число. Панели это нужно, чтобы показать, ГДЕ работать: очередь
# конструктора — это как раз дороги, о полосах которых OSM молчит.
#
# Телефон бит не читает и читать не должен: ему всё равно, откуда взялась
# ширина, — он рисует то, что приехало. Ровно поэтому бит и можно завести, не
# трогая формат: старшие биты установленная сборка не видит.
FLAG_LANES_TAGGED = 1 << 8
# Нарисовано руками, а не приехало из OSM.
#
# Телефону этот бит не нужен и он его не читает: ему всё равно, откуда взялась
# дорога, он рисует то, что приехало. Нужен он панели — отличать своё от чужого
# в очереди изменений: только у своей геометрии есть срок пересмотра и только
# её надо снимать, когда OSM догонит.
FLAG_HAND_DRAWN = 1 << 9
# Полосы УГАДАНЫ по соседям той же улицы (lane_inference.py), а не из тега.
#
# Отдельный бит, а не FLAG_LANES_TAGGED: очередь панели — «где OSM молчит», и
# угаданное туда должно попадать по-прежнему. Ширина полотна и разметка берут
# угаданное (точность 97,5 % на спрятанных размеченных участках Ташкента,
# 05.10.2026); сплошная осевая и всё, что про ПДД, — только подтверждённое.
# Телефон бит не читает, как и TAGGED.
FLAG_LANES_INFERRED = 1 << 10
# Съезд (*_link в OSM). Класс у него — класс магистрали, к которой он ведёт, и
# без этого бита он «угадывал» её полосы: съезд к Малой кольцевой у Чиланзара
# получал 6 полос и 22,5 м, и асфальт заливал островки между съездом и
# проспектом (06.10.2026). Съезд без тега — 1 полоса (двусторонний — 2), в
# голосовании полос не участвует. Телефон бит не читает.
FLAG_LINK = 1 << 11
# Мост второго уровня и выше (OSM layer ≥ 2): верхний ярус развязки кладётся
# поверх нижнего вместе с разметкой. Только у мостов — уровень +1 и так любой
# мост. Телефон по формату дорог бит не читает (маски & 1…& 8 и полосы).
FLAG_LEVEL_UP = 1 << 12
# Грунтовая / гравийная / неасфальтированная дорога (OSM surface=unpaved/ground/gravel…).
# Телефон по формату v1/v2 бит не читает; стиль MVT рисует тёплый оттенок и без разметки.
FLAG_UNPAVED = 1 << 13
UNPAVED_SURFACES = frozenset({
    "unpaved", "ground", "dirt", "gravel", "fine_gravel", "sand", "earth",
    "compacted", "mud", "grass", "pebblestone", "rock", "clay", "woodchips",
})

# Своя дорога короче этого — не дорога, а дрожь мыши.
MIN_DRAWN_METERS = 20.0
# Вершин больше этого в одной линии не бывает: столько щелчков подряд человек
# не делает, а вот зажатая кнопка делает.
MAX_DRAWN_VERTICES = 200
# Отрезок длиннее этого — почти наверняка промах через полгорода: щёлкнули,
# отвлеклись, щёлкнули снова.
MAX_DRAWN_SEGMENT_METERS = 2000.0
# Биты ХАРАКТЕРА линии. Только они участвуют в склейке и сведении проезжих:
# две половины одной улицы, у которых в OSM разное число полос, — по-прежнему
# одна улица, а съезд (*_link) и грунтовка от основного асфальта отделены.
FLAG_TOPO_MASK = (FLAG_ONEWAY | FLAG_BRIDGE | FLAG_TUNNEL | FLAG_RING
                  | FLAG_LEVEL_UP | FLAG_LINK | FLAG_UNPAVED)

# Сколько полос считать, когда OSM молчит (а он молчит у 91 % дорог центра
# Ташкента: 769 тегов lanes на 8 455 дорог). Числа ПОЛНЫЕ, как в самом теге:
# у двусторонней дороги это сумма обоих направлений.
DEFAULT_LANES = {1: (3, 6), 2: (3, 6), 3: (3, 6),
                 4: (2, 4), 5: (2, 4), 6: (1, 2), 7: (1, 1)}
# Ширина полосы по классу. Проспект шире улицы не только числом полос, но и
# самой полосой. Дворовый проезд считается одной полосой, но 3.5 м для него
# мало: разъезд в кармане — это те же 4.5, что и в натуре.
LANE_METERS = {1: 3.75, 2: 3.75, 3: 3.75, 4: 3.5, 5: 3.5, 6: 3.5, 7: 4.5}
# Потолок полос по классу. Не косметика: без него дворовый проезд с ошибочным
# lanes=15 рисовался бы асфальтом в 67 м — шире, чем ворота вообще пускают, —
# и одна опечатка в OSM залила бы квартал серым. Класс знает свой предел:
# восьмиполосных дворов не бывает, как не бывает двухполосных магистралей,
# у которых восемь полос указаны ошибкой.
MAX_LANES_BY_CLASS = {1: 15, 2: 15, 3: 12, 4: 8, 5: 8, 6: 4, 7: 2}
# Шире этого проезжей части не бывает: восемь полос по 3.75 — 30 м, запас
# вдвое. Всё, что толще, — опечатка в теге lanes, и её ловят ворота.
MAX_WIDTH_METERS = 60.0


def clamp_lanes(code, lanes):
    """Полосы в пределах, отпущенных классу и четырьмя битами."""
    return max(0, min(int(lanes), MAX_LANES_BY_CLASS.get(code, 8), MAX_LANES))


def lanes_of(flags):
    """Число полос, зашитое в старшие биты. 0 — «OSM молчал»."""
    return (flags & FLAG_LANES_MASK) >> FLAG_LANES_SHIFT


def with_lanes(flags, lanes):
    """Поставить число полос, не тронув биты характера."""
    lanes = max(0, min(MAX_LANES, int(lanes)))
    return (flags & ~FLAG_LANES_MASK) | (lanes << FLAG_LANES_SHIFT)


def topo(flags):
    """Только биты характера: по ним склеивают и сводят."""
    return flags & FLAG_TOPO_MASK


def _parse_positive_int(raw):
    if raw is None:
        return None
    try:
        value = int(float(str(raw).split(";")[0].strip()))
    except (TypeError, ValueError):
        return None
    return value if 1 <= value <= MAX_LANES else None


def is_oneway(properties):
    """Односторонняя ли дорога по OSM: явный тег или подразумевается классом.

    По спецификации OSM junction=roundabout/circular и highway=motorway
    односторонние по умолчанию, если явно не указано oneway=no.
    """
    oneway = properties.get("oneway")
    if oneway in ("yes", "1", "true", "-1"):
        return True
    if oneway in ("no", "0", "false"):
        return False
    return (properties.get("junction") in ("roundabout", "circular")
            or properties.get("highway") == "motorway")


def _lanes_from_directions(properties, oneway):
    """Число полос из lanes:forward / lanes:backward, если общего тега lanes нет."""
    fwd = _parse_positive_int(properties.get("lanes:forward"))
    bwd = _parse_positive_int(properties.get("lanes:backward"))
    if oneway:
        if properties.get("oneway") == "-1":
            return bwd or fwd
        return fwd or bwd
    if fwd is not None and bwd is not None and 1 <= fwd + bwd <= MAX_LANES:
        return fwd + bwd
    return None


def tagged_lanes(properties):
    """Сказал ли OSM про полосы что-то правдоподобное.

    Мусор в теге — то же, что молчание, и здесь тоже: «99» не делает дорогу
    измеренной, он делает её ошибочно размеченной. Панель обязана предложить
    такую дорогу к правке наравне с молчащей.
    """
    if _parse_positive_int(properties.get("lanes")) is not None:
        return True
    return _lanes_from_directions(properties, is_oneway(properties)) is not None


def lanes_from_turns(properties):
    """Свойства с `lanes` из turn:lanes, если тега lanes нет, а лента односторонняя.

    turn:lanes перечисляет КАЖДУЮ полосу по ходу, и их число — это и есть
    число полос. Без этого полосы ленты брались по классу или угадывались по
    соседям (lane_inference), а ряд стрелок — по turn:lanes: на снимке
    владельца (23.10.2026) три линии делили ленту на четыре полосы, а стрелок
    было две-три, и они ложились на линии. У двусторонней ленты берём сумму
    turn:lanes:forward + turn:lanes:backward, только если заданы ОБА направления.
    """
    if properties.get("lanes") is not None:
        return properties
    if is_oneway(properties):
        if properties.get("oneway") == "-1":
            raw = properties.get("turn:lanes") or properties.get("turn:lanes:backward")
        else:
            raw = properties.get("turn:lanes") or properties.get("turn:lanes:forward")
        if not raw:
            return properties
        count = len(str(raw).split("|"))
        if not 1 <= count <= MAX_LANES:
            return properties
        return dict(properties, lanes=str(count))
    raw_fwd = properties.get("turn:lanes:forward")
    raw_bwd = properties.get("turn:lanes:backward")
    if raw_fwd and raw_bwd and properties.get("lanes:forward") is None and properties.get("lanes:backward") is None:
        cf = len(str(raw_fwd).split("|"))
        cb = len(str(raw_bwd).split("|"))
        if 1 <= cf <= MAX_LANES and 1 <= cb <= MAX_LANES and cf + cb <= MAX_LANES:
            return dict(properties, **{"lanes": str(cf + cb), "lanes:forward": str(cf), "lanes:backward": str(cb)})
    return properties


def road_lanes(properties, code, oneway):
    """Полосы дороги: из тега, если он есть и правдоподобен, иначе по классу.

    Тег бывает списком через точку с запятой («2;3» на участке с карманом) —
    берём первое число, а не падаем: дорога важнее точности на полполосы.
    """
    value = _parse_positive_int(properties.get("lanes"))
    if value is None:
        value = _lanes_from_directions(properties, oneway)
    if value is not None:
        return clamp_lanes(code, value)
    single, both = DEFAULT_LANES.get(code, (1, 2))
    return clamp_lanes(code, single if oneway else both)


def road_width_meters(code, lanes):
    """Ширина проезжей части в метрах. Ровно эту формулу считает клиент —
    сервер не возит ширину, он возит полосы (§5.1 плана конструктора)."""
    if not lanes:
        lanes = DEFAULT_LANES.get(code, (1, 2))[1]
    return lanes * LANE_METERS.get(code, 3.5)

# Острее этого угла склейка не идёт: улица не разворачивается на себя в узле.
MAX_MERGE_TURN = 150.0


def _turn_degrees(before, at, after):
    """Угол поворота в вершине, градусы. 0 — прямо, 180 — разворот."""
    lon_scale = math.cos(math.radians(at[1]))
    ax = (at[0] - before[0]) * lon_scale
    ay = at[1] - before[1]
    bx = (after[0] - at[0]) * lon_scale
    by = after[1] - at[1]
    na, nb = math.hypot(ax, ay), math.hypot(bx, by)
    if na == 0 or nb == 0:
        return 0.0
    cos = max(-1.0, min(1.0, (ax * bx + ay * by) / (na * nb)))
    return math.degrees(math.acos(cos))


# У кого возим имя. Ниже tertiary имя либо отсутствует, либо не нужно ни для
# подписи под курсором, ни для схлопывания раздельных проезжих.
NAMED_MAX_CLASS = 5

# Упрощение: 4 м — на схеме шириной в пару сотен метров разницы не видно,
# а точек становится в разы меньше.
# Допуск упрощения для ПОДРОБНЫХ наборов.
#
# Было четыре метра, и это ломало дороги ровно там, где на них смотрят. Замер
# на 400 улицах центра: при четырёх метрах отклонение от настоящей оси —
# медиана 2,4 м, худшее 4,0 м. На виде вблизи (100 метров на высоту экрана
# телефона) метр это восемь пунктов, то есть кривая уезжала от дороги на
# двадцать пунктов, а в худшем случае на тридцать четыре — при ширине полотна
# около шестидесяти. Отсюда «ломаные дороги»: прямая улица шла зигзагом, а
# полотно, построенное по этой же оси, повторяло зигзаг краями.
#
# Один метр даёт медиану 0,65 м — меньше шести пунктов, то есть меньше
# толщины разметки. Замерено и по весу: тайлы прибавляют 8 %, а не 40, как
# я боялся — лишние вершины на прямой кодируются дельтами почти в ноль.
SIMPLIFY_METERS = 1.0
SCALE = 1e5   # 1e-5° ≈ 1,1 м (контракт JSON v1/v2)
MVT_SURFACE_SCALE = 1_000_000   # 1e-6° ≈ 0,11 м (высокая точность полотна для MVT z15)

# Тайл 0.2° ≈ 22 км. Было 0.5° (55 км), и это оказалось главной статьёй
# расхода на телефоне: схема показывает МАКСИМУМ 700 метров, а чтобы нарисовать
# их, телефон скачивал, разбирал и держал в памяти тайл Ташкента на 2,74 МБ —
# и так девять штук покрытия 3×3, около 4,6 МБ на въезде в город.
# Несоразмерность в восемьдесят раз. При 0.2° тот же Ташкент раскладывается на
# файлы в сотни килобайт, а индекс растёт с 210 записей до ~840 — он приезжает
# раз в неделю и остаётся мелким.
TILE_DEGREES = 0.5
# Сетка НОВОГО формата. 0.05° ≈ 6 км. Замер на живом тайле Ташкента
# (71 595 дорог, 2,74 МБ) объясняет, почему так мелко:
#
#   сетка   макс тайл   худшее окно 3×3   индекс страны
#   0.5°     2.54 МБ        2.56 МБ           20 КБ
#   0.2°     1.38 МБ        2.60 МБ           43 КБ   ← город целиком в ячейке
#   0.1°     0.47 МБ        1.96 МБ          114 КБ
#   0.05°    0.15 МБ        0.98 МБ          356 КБ
#
# 0.2° почти ничего не дало: Ташкент шириной около двадцати километров
# укладывается в одну ячейку в двадцать два. Выигрыш начинается там, где
# ячейка меньше города. Индекс в 356 КБ приезжает раз в неделю — это цена,
# которую платят один раз, а разбор тайла телефон платит на каждом въезде.
TILE_DEGREES_V2 = 0.05

# --- Генерализация -----------------------------------------------------------
#
# Всё, что ниже, раньше считал ТЕЛЕФОН на каждой пересборке растра — то есть
# каждые несколько сотен метров, у каждого пользователя, заново. Здесь это
# считается один раз на всю страну.
#
# Порядок шагов не переставляется: склейка обязана идти до отсева обрубков
# (цепочка из пяти двадцатиметровых кусков — это стометровая улица), а
# сглаживание — после упрощения (иначе оно вдвое дороже при том же результате).

# Обрубок короче этого — не дорога, а хвост геометрии. Меряется ПОСЛЕ склейки.
STUB_METERS = 20.0
# Дальний набор: костяк района, где раздельные проезжие сведены в одну ось.
FAR_MIN_CLASS = 5          # до tertiary включительно
FAR_STUB_METERS = 70.0
FAR_SIMPLIFY_METERS = 12.0
FAR_COLLAPSE_METERS = 45.0

LAT_METERS = 111_320.0


def _node(point):
    """Узел в тех же целых 1e-5°, в которых дорога поедет на телефон: ways в
    OSM делят общие вершины, и после квантования они обязаны совпасть точно."""
    lon, lat = point
    return (round(lat * SCALE), round(lon * SCALE))


def meters_between(a, b):
    """Расстояние между точками [lon, lat] в метрах."""
    lon_scale = math.cos(math.radians((a[1] + b[1]) / 2))
    return math.hypot((b[1] - a[1]) * LAT_METERS,
                      (b[0] - a[0]) * LAT_METERS * lon_scale)


def polyline_meters(points):
    return sum(meters_between(points[i - 1], points[i]) for i in range(1, len(points)))


def split_at_junctions(roads):
    """Разрезать ways по общим вершинам — построить настоящий граф.

    Зачем. В OSM топология УЗЛОВАЯ, а не концевая: проспект проходит СКВОЗЬ
    перекрёсток одной линией, а боковая улица в него упирается. Общий узел при
    этом — внутренняя вершина одной линии и конец другой. `osmium export`
    отдаёт ways как есть, и на выходе получается не граф, а пучок отрезков.

    Замер на живом тайле Ташкента (71 595 дорог) до этой функции:
        вершин уникальных            175 228
        общих для двух и более линий  33 112   ← настоящие узлы
        видны как стык КОНЦОВ         21 283
        концов внутри чужой линии     12 158   ← треть узлов невидима
        узлов степени 1 по концам     90 036 (81%)

    Из-за этого склейка находила лишь пятую часть стыков, заглушки узлов
    закрывали две трети, а грани графа (кварталы) не считались вовсе: формула
    Эйлера на таком «графе» даёт отрицательное число.

    Память: словарь на все уникальные вершины страны, порядка полутора
    миллионов записей. Это единственное место в сборке, где счёт идёт на сотни
    мегабайт, и оно того стоит — без графа не работает ничего дальше.
    """
    # Два множества вместо счётчика: нам нужен факт «вершина встречается у
    # двух и более линий», а не число. На стране это разница между словарём на
    # миллионы записей и одним множеством, которое сразу после разрезки
    # выбрасывается.
    #
    # Внутри одной линии вершина может повторяться (кольцо, разворот) — без
    # дедупликации такая петля объявила бы сама себя перекрёстком.
    seen, junctions = set(), set()
    for road in roads:
        points = road[2]
        for node in {_node(point) for point in points}:
            if node in seen:
                junctions.add(node)
            else:
                seen.add(node)
    del seen

    out = []
    for code, flags, points, name in roads:
        start = 0
        for index in range(1, len(points) - 1):
            if _node(points[index]) in junctions:
                piece = points[start:index + 1]
                if len(piece) >= 2:
                    out.append((code, flags, piece, name))
                start = index
        tail = points[start:]
        if len(tail) >= 2:
            out.append((code, flags, tail, name))
    return out


def merge_ways(roads):
    """Сшить ways с общим концом в непрерывные улицы.

    roads: список (code, flags, points). Сшиваются только линии одного
    характера — класс и флаги (уровень и односторонность сидят во флагах).
    Односторонние не разворачиваются: у них есть направление, и перевёрнутый
    кусок пустил бы стрелки против движения.

    Узел степени ровно два — стык двух кусков одной улицы. Всё остальное
    перекрёсток, и сшивать через него нельзя: получилась бы «улица», идущая
    из одной ветки развилки в другую мимо главной. Степень считается заранее
    по всем линиям, иначе правило зависело бы от порядка входа.
    """
    degree = Counter()
    starts, ends = defaultdict(list), defaultdict(list)
    for index, road in enumerate(roads):
        points = road[2]
        first, last = _node(points[0]), _node(points[-1])
        degree[first] += 1
        degree[last] += 1
        starts[first].append(index)
        ends[last].append(index)

    used = [False] * len(roads)
    out = []
    for index, (code, flags, points, name) in enumerate(roads):
        if used[index]:
            continue
        used[index] = True
        chain = list(points)
        # Раздельно отслеживаем подтверждённые (FLAG_LANES_TAGGED) и дефолтные полосы:
        # 1) Два куска с РАЗНЫМИ явными тегами lanes (напр. 3 → 4 карман поворота) НЕ
        #    сливаются, чтобы не стирать поворотные карманы и не ломать turn:lanes.
        # 2) Явный тег на одном куске побеждает дефолт класса на соседнем независимо от
        #    порядка сегментов (не фабрикует «6 TAGGED» из «4 TAGGED + 6 default»).
        tagged_lanes_val = lanes_of(flags) if (flags & FLAG_LANES_TAGGED) else 0
        untagged_max = lanes_of(flags) if not (flags & FLAG_LANES_TAGGED) else 0
        chain_flags = flags
        one_way = bool(flags & FLAG_ONEWAY)

        def step(node, forward):
            if degree[node] != 2:
                return None
            # Имя — часть характера линии. Две улицы, сходящиеся в узле
            # степени два, склеивать нельзя: получилась бы «улица», у которой
            # два названия, и подпись под курсором врала бы на половине пути.
            # Сравниваем биты характера, плюс не склеиваем два разных явных тега lanes.
            def suits(j):
                if (used[j] or roads[j][0] != code
                        or topo(roads[j][1]) != topo(flags)
                        or roads[j][3] != name):
                    return False
                other_flags = roads[j][1]
                if tagged_lanes_val and (other_flags & FLAG_LANES_TAGGED):
                    if lanes_of(other_flags) != tagged_lanes_val:
                        return False
                return True
            same = [j for j in (starts if forward else ends)[node] if suits(j)]
            back = [] if one_way else [
                j for j in (ends if forward else starts)[node] if suits(j)]
            if len(same) + len(back) != 1:
                return None
            found = (same[0], False) if same else (back[0], True)

            # Шпильку не сшиваем. Улица не разворачивается на себя в узле: если
            # продолжение уходит почти туда же, откуда мы пришли, это не одна
            # улица с поворотом, а две, встретившиеся в тупике. Склеенная
            # шпилька рисуется штрихом, идущим туда и обратно, — на экране это
            # шип, торчащий из дороги, и именно он приехал в симулятор.
            # Кусок, оканчивающийся в узле, наружу от узла идёт развёрнутым.
            tail = roads[found[0]][2]
            outgoing = list(reversed(tail)) if found[1] == forward else tail
            here = chain[-1] if forward else chain[0]
            incoming = chain[-2] if forward else chain[1]
            if _turn_degrees(incoming, here, outgoing[1]) > MAX_MERGE_TURN:
                return None
            return found

        def absorb(other_flags):
            nonlocal tagged_lanes_val, untagged_max, chain_flags
            if other_flags & FLAG_LANES_TAGGED:
                tagged_lanes_val = max(tagged_lanes_val, lanes_of(other_flags))
                chain_flags |= FLAG_LANES_TAGGED
            else:
                untagged_max = max(untagged_max, lanes_of(other_flags))
            if other_flags & FLAG_HAND_DRAWN:
                chain_flags |= FLAG_HAND_DRAWN

        while True:
            found = step(_node(chain[-1]), True)
            if not found:
                break
            j, reverse = found
            used[j] = True
            absorb(roads[j][1])
            tail = list(reversed(roads[j][2])) if reverse else roads[j][2]
            chain.extend(tail[1:])
        while not one_way:
            found = step(_node(chain[0]), False)
            if not found:
                break
            j, reverse = found
            used[j] = True
            absorb(roads[j][1])
            head = list(reversed(roads[j][2])) if reverse else roads[j][2]
            chain = head[:-1] + chain
        final_lanes = tagged_lanes_val if tagged_lanes_val else untagged_max
        out.append((code, with_lanes(chain_flags, final_lanes), chain, name))
    return out


def drop_stubs(roads, meters):
    """Убрать ХВОСТЫ короче порога — но не перемычки.

    Обрубок — это кусок, у которого хотя бы один конец ни к чему не примыкает:
    остаток геометрии после разреза, подъездной аппендикс, дрожь мыши. Кусок,
    у которого ОБА конца лежат в узлах сети, — это перемычка, и короткая она по
    делу: кусок проспекта между двумя примыканиями, съезд с развязки, вставка
    между разделёнными проезжими.

    Пока правило было «короче двадцати метров — вон», такие перемычки
    удалялись, и на их месте оставалась ДЫРА ПОСРЕДИ УЛИЦЫ. Именно она и
    читалась как «дороги сломанные» — на любой отрисовке, потому что чинить
    рисование бессмысленно, когда куска нет в данных.

    Замерено на боевых тайлах в круге 600 метров вокруг перекрёстка Фурката и
    Ислама Каримова: 16 разрывов на улицах класса «проспект» и «жилая»,
    величина 3,7–47 метров, медиана 15,2 — то есть ровно под порогом. Среди
    порванных: Фурката (дважды), Ислама Каримова, Бунёдкор, Ќоратош.
    """
    degree = Counter()
    for road in roads:
        points = road[2]
        degree[_node(points[0])] += 1
        degree[_node(points[-1])] += 1
    kept = []
    for road in roads:
        if polyline_meters(road[2]) >= meters:
            kept.append(road)
            continue
        first, last = _node(road[2][0]), _node(road[2][-1])
        # Оба конца делятся с кем-то ещё — перемычка. Удалить её значит
        # разорвать улицу, а не убрать обрубок.
        if degree[first] > 1 and degree[last] > 1:
            kept.append(road)
    return kept


def chaikin(points, passes=1):
    """Срезать каждый угол на четверть с обеих сторон.

    После упрощения дорога состоит из палок, и повороты у неё угловатые — в
    жизни у дороги есть радиус, и глаз это знает. Концы держим на месте: они
    лежат в узлах, общих с соседними улицами, и сдвинуть их значило бы
    расцепить перекрёсток.
    """
    if len(points) < 3 or passes <= 0:
        return points
    current = points
    for _ in range(passes):
        nxt = [current[0]]
        for i in range(len(current) - 1):
            a, b = current[i], current[i + 1]
            nxt.append((a[0] * 0.75 + b[0] * 0.25, a[1] * 0.75 + b[1] * 0.25))
            nxt.append((a[0] * 0.25 + b[0] * 0.75, a[1] * 0.25 + b[1] * 0.75))
        nxt.append(current[-1])
        current = nxt
    return current


def _midpoint(points):
    """Середина линии ПО ДЛИНЕ, а не по номеру вершины.

    Разница не косметическая: у линии из двух точек «вершина посередине» — это
    её конец, а концы у дорог на перекрёстке общие. Опора, поставленная в
    общий конец, указывала бы сразу на несколько дорог.
    """
    if len(points) < 2:
        return points[0] if points else None
    spans = []
    total = 0.0
    for i in range(1, len(points)):
        a, b = points[i - 1], points[i]
        lon_scale = math.cos(math.radians(a[1]))
        step = math.hypot((b[0] - a[0]) * lon_scale, b[1] - a[1])
        spans.append(step)
        total += step
    if total <= 0:
        return points[0]
    walked = 0.0
    half = total / 2
    for i, step in enumerate(spans):
        if walked + step >= half and step > 0:
            share = (half - walked) / step
            a, b = points[i], points[i + 1]
            return (a[0] + (b[0] - a[0]) * share, a[1] + (b[1] - a[1]) * share)
        walked += step
    return points[-1]


def _bearing(points):
    first, last = points[0], points[-1]
    lon_scale = math.cos(math.radians(first[1]))
    angle = math.degrees(math.atan2((last[0] - first[0]) * lon_scale,
                                    last[1] - first[1]))
    return angle + 360 if angle < 0 else angle


def _point_to_polyline(point, line):
    best = float("inf")
    for i in range(1, len(line)):
        a, b = line[i - 1], line[i]
        lon_scale = math.cos(math.radians(a[1]))
        ax, ay = 0.0, 0.0
        bx, by = (b[0] - a[0]) * LAT_METERS * lon_scale, (b[1] - a[1]) * LAT_METERS
        px, py = (point[0] - a[0]) * LAT_METERS * lon_scale, (point[1] - a[1]) * LAT_METERS
        norm = bx * bx + by * by
        t = max(0.0, min(1.0, (px * bx + py * by) / norm)) if norm else 0.0
        best = min(best, math.hypot(px - bx * t, py - by * t))
    return best


def collapse_dual(roads, max_separation):
    """Свести раздельные проезжие в одну ось.

    В данных проспект честно две проезжие части, и на охвате района две
    параллельные полосы со встречными стрелками читаются ошибкой рендера.
    Так же поступает любая настоящая карта при отдалении.

    Кандидаты ищутся по сетке, а не перебором пар: на костяке страны пар
    сотни тысяч, и квадрат от них не считается ни за какое время.
    """
    if max_separation <= 0 or len(roads) < 2:
        return roads
    cell = max(max_separation * 4 / LAT_METERS, 1e-4)
    grid = defaultdict(list)
    meta = []
    for index, road in enumerate(roads):
        points = road[2]
        meta.append((_bearing(points), polyline_meters(points)))
        seen = set()
        for lon, lat in points:
            key = (int(lat / cell), int(lon / cell))
            if key not in seen:
                seen.add(key)
                grid[key].append(index)

    used = [False] * len(roads)
    order = sorted(range(len(roads)), key=lambda i: -meta[i][1])
    out = []
    for index in order:
        if used[index]:
            continue
        code, flags, points, name = roads[index]
        used[index] = True
        if flags & FLAG_RING or not (flags & FLAG_ONEWAY) or meta[index][1] < 45:
            out.append(roads[index])
            continue

        nearby = set()
        for lon, lat in points:
            base = (int(lat / cell), int(lon / cell))
            for dy in (-1, 0, 1):
                for dx in (-1, 0, 1):
                    nearby.update(grid.get((base[0] + dy, base[1] + dx), ()))
        partners = []
        for other in nearby:
            if other == index or used[other]:
                continue
            ocode, oflags, opoints, oname = roads[other]
            # Опять только характер: у двух проезжих одного проспекта число
            # полос часто разное (справа карман под правый поворот), и парой
            # они от этого быть не перестают.
            if (ocode != code or topo(oflags) != topo(flags)
                    or meta[other][1] < 22):
                continue
            # Имя надёжнее любой геометрии: две проезжие части одного проспекта
            # называются одинаково, а съезд вдоль него — иначе. Когда имена
            # известны обе и разные — это разные дороги, и точка.
            if name and oname and name != oname:
                continue
            delta = abs((meta[index][0] - meta[other][0]) % 360)
            delta = 360 - delta if delta > 180 else delta
            if abs(delta - 180) > 25:
                continue
            step = max(1, len(opoints) // 5)
            if any(_point_to_polyline(opoints[i], points) > max_separation
                   for i in range(0, len(opoints), step)):
                continue
            partners.append(other)
            used[other] = True
        if not partners:
            out.append(roads[index])
            continue

        axis = collapsed_axis(points, [roads[i][2] for i in partners], max_separation)
        # Полос у сведённой оси — СУММА проезжих. Костяк рисуется той же
        # толщиной в метрах, что и детальная сеть, и взять полосы одной
        # половины значило бы нарисовать проспект вдвое уже, чем он есть,
        # ровно на том охвате, где он и должен читаться проспектом.
        axis_lanes = clamp_lanes(
            code, lanes_of(flags) + sum(lanes_of(roads[i][1]) for i in partners))
        out.append((code, with_lanes(flags & ~FLAG_ONEWAY, axis_lanes), axis, name))
    return out


# Насколько плавно сдвиг оси сходит на нет там, где встречная проезжая часть
# кончилась. Ниже двадцати метров переход виден изломом.
AXIS_TAPER_METERS = 28.0


def collapsed_axis(points, partners, max_separation):
    """Ось между проезжими частями, сходящая на нет за их пределами.

    Прямолинейное «есть пара — середина, нет пары — своё место» даёт на экране
    ШАГ ВБОК ровно там, где встречная часть кончилась: дорога прыгает на
    половину разноса и обратно. В жизни так не бывает, и глаз читает это
    изломом асфальта, а не концом данных.

    Поэтому сдвиг считается отдельно от точек и затухает вдоль дороги: на
    участке с парой он полный, дальше линейно сходит к нулю за
    AXIS_TAPER_METERS. Плюс сглаживание по трём соседям — оно снимает дрожь
    там, где пара то находится, то теряется на соседних вершинах.

    Ровно то же самое делает RoadGeneralise.collapsedAxis на клиенте. Две
    реализации одного правила — цена переноса генерализации на сервер, и
    расходиться им нельзя: клиент считает по запасному источнику там, где
    тайлов нет.
    """
    if len(points) < 2 or not partners:
        return points

    # 1. Сдвиг там, где пара есть.
    shift = []
    for point in points:
        best, best_distance = None, max_separation * 1.5
        for partner in partners:
            near = _nearest_on(point, partner)
            distance = meters_between(point, near)
            if distance < best_distance:
                best, best_distance = near, distance
        shift.append(None if best is None
                     else ((best[0] - point[0]) / 2, (best[1] - point[1]) / 2))

    # 2. Расстояние вдоль дороги — по нему и затухаем.
    along = [0.0]
    for index in range(1, len(points)):
        along.append(along[-1] + meters_between(points[index - 1], points[index]))

    known = [i for i, value in enumerate(shift) if value is not None]
    if not known:
        return points

    # 3. Пропуски: ближайший известный сдвиг, погашенный по расстоянию до него.
    for index in range(len(shift)):
        if shift[index] is not None:
            continue
        nearest = min(known, key=lambda k: abs(along[k] - along[index]))
        gap = abs(along[nearest] - along[index])
        if gap >= AXIS_TAPER_METERS:
            shift[index] = (0.0, 0.0)
        else:
            fade = 1 - gap / AXIS_TAPER_METERS
            source = shift[nearest]
            shift[index] = (source[0] * fade, source[1] * fade)

    # 4. Сглаживание по трём соседям.
    axis = []
    for index, point in enumerate(points):
        previous = shift[max(0, index - 1)]
        current = shift[index]
        following = shift[min(len(shift) - 1, index + 1)]
        dx = (previous[0] + current[0] * 2 + following[0]) / 4
        dy = (previous[1] + current[1] * 2 + following[1]) / 4
        axis.append((point[0] + dx, point[1] + dy))
    return axis


def _nearest_on(point, line):
    """Ближайшая точка на ломаной. Совместимость: возвращает только точку."""
    return _nearest_segment_on(point, line)[0]


def _nearest_segment_on(point, line):
    """Ближайшая точка на ломаной И азимут ТОГО САМОГО сегмента.

    Азимут берётся у сегмента, а не у линии целиком (_bearing по концам):
    улица после склейки бывает длиной в километр с поворотами, и её общее
    направление к месту, где стоит зебра, отношения не имеет.
    """
    best, best_distance, best_bearing = line[0], float("inf"), 0.0
    for i in range(1, len(line)):
        a, b = line[i - 1], line[i]
        lon_scale = math.cos(math.radians(a[1]))
        bx, by = (b[0] - a[0]) * LAT_METERS * lon_scale, (b[1] - a[1]) * LAT_METERS
        px, py = (point[0] - a[0]) * LAT_METERS * lon_scale, (point[1] - a[1]) * LAT_METERS
        norm = bx * bx + by * by
        t = max(0.0, min(1.0, (px * bx + py * by) / norm)) if norm else 0.0
        candidate = (a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t)
        distance = meters_between(point, candidate)
        if distance < best_distance:
            best, best_distance = candidate, distance
            best_bearing = _bearing_from(a, b)
    return best, best_bearing


def tile_key(lat, lon, degrees=TILE_DEGREES):
    """Ключ тайла: смещаем в положительные, чтобы не спорить об округлении
    отрицательных (и клиент делает ровно то же самое)."""
    return f"{int(math.floor((lat + 90) / degrees))}_{int(math.floor((lon + 180) / degrees))}"


def tile_keys_of(points, degrees=TILE_DEGREES):
    """Все тайлы, которых касается дорога (GeoJSON: [lon, lat])."""
    return {tile_key(lat, lon, degrees) for lon, lat in points}


def tile_box_of(key, degrees=TILE_DEGREES):
    """Кусок земли тайла по его ключу → (юг, запад, север, восток)."""
    row, column = (int(part) for part in key.split("_"))
    south = row * degrees - 90
    west = column * degrees - 180
    return (south, west, south + degrees, west + degrees)


def clip_ring(points, box, margin):
    """Обрезать замкнутое кольцо по прямоугольнику тайла. Сазерленд — Ходжман.

    Раньше объект, задевший несколько тайлов, попадал в каждый ЦЕЛИКОМ: «дубль
    на границе дешевле, чем склейка на клиенте». Для улицы это верно — у неё
    десяток вершин. Для озера это неверно на два порядка.

    Замерено на боевом экстракте: озеро Хайдаркуль после упрощения — 12 734
    вершины и 103 тайла, то есть 1,3 миллиона копий вершин ради одного
    объекта. Все крупные кольца страны вместе дают 2,4 миллиона копий: тайл у
    берега вёз 180 КБ контура, которого на нём не видно.

    Отсечение выпуклым прямоугольником — ровно тот случай, где Сазерленд —
    Ходжман точен и не требует ничего сверх четырёх проходов.
    """
    south, west, north, east = box
    south -= margin; west -= margin; north += margin; east += margin
    edges = (
        lambda p: p[0] >= west,   # слева
        lambda p: p[0] <= east,
        lambda p: p[1] >= south,
        lambda p: p[1] <= north,
    )
    cuts = (
        lambda a, bb: _cross_x(a, bb, west),
        lambda a, bb: _cross_x(a, bb, east),
        lambda a, bb: _cross_y(a, bb, south),
        lambda a, bb: _cross_y(a, bb, north),
    )
    out = list(points)
    if out and out[0] == out[-1]:
        out = out[:-1]
    for inside, cut in zip(edges, cuts):
        if not out:
            return []
        clipped = []
        for i, point in enumerate(out):
            before = out[i - 1]
            if inside(point):
                if not inside(before):
                    clipped.append(cut(before, point))
                clipped.append(point)
            elif inside(before):
                clipped.append(cut(before, point))
        out = clipped
    if len(out) < 3:
        return []
    out.append(out[0])
    return out


def clip_line(points, box, margin):
    """Обрезать НЕЗАМКНУТУЮ ломаную по тайлу → список кусков.

    Кусков может быть несколько: река входит в тайл, выходит и возвращается.
    Склеивать их обратно нельзя — получилась бы хорда через чужую землю.
    """
    south, west, north, east = box
    south -= margin; west -= margin; north += margin; east += margin
    inside = lambda p: west <= p[0] <= east and south <= p[1] <= north
    out, piece = [], []
    for i in range(1, len(points)):
        part = _clip_segment(points[i - 1], points[i], south, west, north, east)
        if part is None:
            if len(piece) > 1:
                out.append(piece)
            piece = []
            continue
        start, end = part
        if not piece:
            piece = [start, end]
        elif piece[-1] == start:
            piece.append(end)
        else:
            if len(piece) > 1:
                out.append(piece)
            piece = [start, end]
    if len(piece) > 1:
        out.append(piece)
    return out


def _cross_x(one, two, x):
    share = (x - one[0]) / (two[0] - one[0]) if two[0] != one[0] else 0.0
    return (x, one[1] + (two[1] - one[1]) * share)


def _cross_y(one, two, y):
    share = (y - one[1]) / (two[1] - one[1]) if two[1] != one[1] else 0.0
    return (one[0] + (two[0] - one[0]) * share, y)


def _clip_segment(one, two, south, west, north, east):
    """Отрезок внутри рамки → (начало, конец). None — не задевает."""
    dx, dy = two[0] - one[0], two[1] - one[1]
    low, high = 0.0, 1.0
    for edge, delta in ((west - one[0], dx), (one[0] - east, -dx),
                        (south - one[1], dy), (one[1] - north, -dy)):
        if delta == 0:
            if edge > 0:
                return None
            continue
        step = edge / delta
        if delta > 0:
            if step > high:
                return None
            low = max(low, step)
        else:
            if step < low:
                return None
            high = min(high, step)
    if low > high:
        return None
    return ((one[0] + dx * low, one[1] + dy * low),
            (one[0] + dx * high, one[1] + dy * high))


def perpendicular_distance(point, start, end):
    """Расстояние от точки до отрезка в градусах, с поправкой на широту."""
    lat_scale = math.cos(math.radians(point[1]))
    px, py = (point[0] - start[0]) * lat_scale, point[1] - start[1]
    ex, ey = (end[0] - start[0]) * lat_scale, end[1] - start[1]
    norm = ex * ex + ey * ey
    if norm == 0:
        return math.hypot(px, py)
    t = max(0.0, min(1.0, (px * ex + py * ey) / norm))
    return math.hypot(px - ex * t, py - ey * t)


def simplify(points, tolerance_deg):
    """Дуглас-Пекер, итеративно (рекурсия на длинных трассах упирается в лимит)."""
    if len(points) < 3:
        return points
    keep = [False] * len(points)
    keep[0] = keep[-1] = True
    stack = [(0, len(points) - 1)]
    while stack:
        lo, hi = stack.pop()
        worst, worst_index = 0.0, -1
        for i in range(lo + 1, hi):
            d = perpendicular_distance(points[i], points[lo], points[hi])
            if d > worst:
                worst, worst_index = d, i
        if worst > tolerance_deg and worst_index > 0:
            keep[worst_index] = True
            stack.append((lo, worst_index))
            stack.append((worst_index, hi))
    return [p for p, k in zip(points, keep) if k]


def encode(points, scale=SCALE):
    """Первая точка абсолютная, дальше дельты — в целых единицах `scale` (по умолчанию 1e-5°)."""
    out = []
    previous_lat = previous_lon = None
    for lon, lat in points:   # GeoJSON: [lon, lat]
        ilat, ilon = round(lat * scale), round(lon * scale)
        if previous_lat is None:
            out.extend((ilat, ilon))
        else:
            # Нулевые дельты выбрасываем: после квантования соседние точки
            # часто совпадают, и это чистый мусор в файле.
            if ilat == previous_lat and ilon == previous_lon:
                continue
            out.extend((ilat - previous_lat, ilon - previous_lon))
        previous_lat, previous_lon = ilat, ilon
    return out


def osm_layer(properties):
    """Тег layer числом; нет его или мусор — 0."""
    try:
        return int(str(properties.get("layer", "0")).strip().split(";")[0])
    except ValueError:
        return 0


def flags_of(properties, points=None, code=None):
    """Биты записи. code передаётся, когда класс уже известен: без него полосы
    считать не из чего, и старшие биты остаются нулём — «не задано»."""
    flags = 0
    # Кольцо распознаём и по тегу, и по геометрии: в OSM встречается и то, и
    # другое, а рисуются они одинаково.
    if properties.get("junction") in ("roundabout", "circular"):
        flags |= FLAG_RING
    elif points and len(points) > 3 and points[0] == points[-1]:
        flags |= FLAG_RING
    if is_oneway(properties):
        flags |= FLAG_ONEWAY
    if properties.get("bridge") not in (None, "no"):
        flags |= FLAG_BRIDGE
        if osm_layer(properties) >= 2:
            flags |= FLAG_LEVEL_UP
    if properties.get("tunnel") not in (None, "no"):
        flags |= FLAG_TUNNEL
    if str(properties.get("highway", "")).endswith("_link"):
        flags |= FLAG_LINK
    surface = str(properties.get("surface", "")).strip().lower()
    if surface in UNPAVED_SURFACES:
        flags |= FLAG_UNPAVED
    if code is not None:
        lanes = road_lanes(properties, code, bool(flags & FLAG_ONEWAY))
        if flags & FLAG_LINK and not tagged_lanes(properties):
            lanes = clamp_lanes(code, 1 if flags & FLAG_ONEWAY else 2)
        flags = with_lanes(flags, lanes)
        if tagged_lanes(properties):
            flags |= FLAG_LANES_TAGGED
    return flags


def oriented(points, properties):
    """Геометрия по ходу движения. oneway=-1 в OSM значит «односторонняя
    ПРОТИВ порядка точек» — разворачиваем здесь, чтобы телефон рисовал
    стрелки направления по порядку точек и никогда не думал об этом сам:
    стрелка в обратную сторону хуже, чем никакой."""
    if properties.get("oneway") == "-1":
        return list(reversed(points))
    return points


def area_kind(properties):
    """Вид местности по тегам. None — не наш слой."""
    for key, value in properties.items():
        if (key, value) in WATER_TAGS:
            return AREA_WATER
        if (key, value) in GREEN_TAGS:
            return AREA_GREEN
        if (key, value) in RAIL_TAGS:
            return AREA_RAIL
    return None


def collect_areas(source_path, tolerance_deg):
    """Прочитать geojsonl местности → список (kind, flags, points).

    Полигоны и линии в одном списке: река бывает и лентой, и линией, и рельсы
    — всегда линия. Различает их бит AREA_FLAG_CLOSED, а рисуются они одним
    слоем, потому что отвечают на один вопрос: что здесь, кроме дорог.

    Упрощаем сразу и грубее дорог: контур пруда не несёт геометрии, по которой
    принимают решения за рулём, — он несёт факт «здесь вода».
    """
    areas = []
    rings = set()        # подписи колец из многоугольников
    orphans = []         # замкнутые линии: решим в конце, есть ли у них двойник
    if not source_path or not os.path.exists(source_path):
        return areas
    with open(source_path, encoding="utf-8") as handle:
        for line in handle:
            line = line.lstrip("\x1e").strip()
            if not line:
                continue
            try:
                feature = json.loads(line)
            except ValueError:
                continue
            properties = feature.get("properties") or {}
            kind = area_kind(properties)
            if kind is None:
                continue
            geometry = feature.get("geometry") or {}
            # Замкнутая линия — обычно второе тело площади, и её мы отбрасываем
            # (иначе площадь легла бы в тайл дважды). Но «обычно» это не
            # «всегда»: у одной-двух записей из тридцати восьми тысяч
            # многоугольника-двойника нет вовсе, и такая линия — единственное
            # тело объекта. Ворота публикации поймали ровно этот случай: из
            # тайла 2615_4994 пропал пруд, у которого был только линейный вид.
            #
            # Поэтому замкнутые линии откладываем и в конце добавляем те, чьей
            # подписи нет среди колец.
            for closed, points in _shapes_of(geometry):
                if closed:
                    rings.add(_ring_signature(points))
                out = _kept_area(kind, closed, points, tolerance_deg)
                if out is not None:
                    areas.append(out)
            if geometry.get("type") == "LineString":
                coordinates = geometry.get("coordinates") or []
                if len(coordinates) > 2 and coordinates[0] == coordinates[-1]:
                    orphans.append((kind, [tuple(p[:2]) for p in coordinates]))

    for kind, points in orphans:
        if _ring_signature(points) in rings:
            continue
        out = _kept_area(kind, True, points, tolerance_deg)
        if out is not None:
            areas.append(out)
    return areas


def collect_islands(source_path, tolerance_deg):
    """Островки из OSM (area:highway=traffic_island) → [(вид 9, флаги, кольцо)].

    Едут в том же экстракте местности: свой файл ради сорока контуров на город
    не нужен. Кольцо, не прошедшее проверку поверхности, отбрасываем — лучше
    угаданный островок из грани, чем игла поперёк перекрёстка.
    """
    islands = []
    if not source_path or not os.path.exists(source_path):
        return islands
    with open(source_path, encoding="utf-8") as handle:
        for line in handle:
            line = line.lstrip("\x1e").strip()
            if not line or "traffic_island" not in line:
                continue
            try:
                feature = json.loads(line)
            except ValueError:
                continue
            properties = feature.get("properties") or {}
            if properties.get(ISLAND_TAG[0]) != ISLAND_TAG[1]:
                continue
            for closed, points in _shapes_of(feature.get("geometry") or {}):
                if not closed:
                    continue
                ring = [tuple(p[:2]) for p in points]
                if len(ring) > 3 and ring[0] == ring[-1]:
                    ring = ring[:-1]
                ring = simplify(ring, tolerance_deg)
                if len(ring) < 3 or surface_check.defect(ring) is not None:
                    continue
                islands.append((AREA_MEDIAN, AREA_FLAG_CLOSED | AREA_FLAG_DRAWN, ring))
    return islands


def _hand_ring(edit):
    """Кольцо правки-контура или (None, причина)."""
    ring = []
    for pair in edit.get("geom") or []:
        try:
            ring.append((float(pair[0]), float(pair[1])))
        except (TypeError, ValueError, IndexError):
            return None, "в контуре есть битая точка"
    if len(ring) > 3 and ring[0] == ring[-1]:
        ring = ring[:-1]
    if len(ring) < 3:
        return None, "в контуре меньше трёх точек"
    defect = surface_check.defect(ring)
    if defect is not None:
        return None, f"контур не годится: {defect}"
    return ring, None


def drawn_islands(edits):
    """Островки, обведённые в конструкторе, — как из OSM: поверх асфальта с бордюром."""
    out = []
    for edit in edits:
        if edit.get("kind") != "area" or (edit.get("props") or {}).get("area") != AREA_MEDIAN:
            continue
        ring, why = _hand_ring(edit)
        if ring is None:
            note_edit(edit, False, why)
            continue
        out.append((AREA_MEDIAN, AREA_FLAG_CLOSED | AREA_FLAG_DRAWN, ring))
    return out


def drawn_junctions(edits):
    """Контуры перекрёстков, обведённые в конструкторе (area = AREA_JUNCTION).

    Большие развязки сборка не всегда умеет обвести по устьям, и тогда узел
    заливается оболочкой — кляксой поверх тротуаров (Мустакиллик, 14.12.2026).
    Ручной контур ставится ВМЕСТО автоматического у всех кластеров, чьи узлы
    лежат внутри него (iter_junctions)."""
    out = []
    del HAND_JUNCTION_EDITS[:]
    HAND_JUNCTIONS_USED.clear()
    for edit in edits:
        if edit.get("kind") != "area" or (edit.get("props") or {}).get("area") != AREA_JUNCTION:
            continue
        ring, why = _hand_ring(edit)
        if ring is None:
            note_edit(edit, False, why)
            continue
        out.append(ring)
        HAND_JUNCTION_EDITS.append(edit)
    return out


# Ручные контуры текущей сборки (main кладёт их сюда до записи тайлов) и узлы,
# которые сборка обвела только оболочкой или по узлам, — очередь конструктора.
HAND_JUNCTIONS = []
HAND_JUNCTION_EDITS = []   # правка каждого ручного контура, по номеру в HAND_JUNCTIONS
HAND_JUNCTIONS_USED = set()
JUNCTION_REVIEW = []
JUNCTION_REVIEW_FILE = "junction_review.json"


def _hand_ring_of(legs, hand):
    """Номер ручного контура, внутри которого лежит узел кластера, или None."""
    for index, ring in enumerate(hand):
        if any(_point_in_ring(leg[0], ring) for leg in legs):
            return index
    return None


def _note_review(legs, way):
    """Запомнить узел, обведённый вслепую: его стоит посмотреть глазами."""
    lon = sum(leg[0][0] for leg in legs) / len(legs)
    lat = sum(leg[0][1] for leg in legs) / len(legs)
    JUNCTION_REVIEW.append([round(lon, 6), round(lat, 6), len(legs), way])


def write_junction_review(target_dir):
    """Очередь кривых узлов рядом с тайлами, вне индекса: читает её только
    панель, телефону она не нужна."""
    path = os.path.join(target_dir, JUNCTION_REVIEW_FILE)
    with open(path + ".tmp", "w", encoding="utf-8") as handle:
        json.dump({"version": 1, "spots": JUNCTION_REVIEW}, handle, separators=(",", ":"))
    os.replace(path + ".tmp", path)
    return len(JUNCTION_REVIEW)


def _covered_by_drawn(ring, drawn):
    """Угаданный островок, который уже нарисован человеком, — дубль."""
    centre = _centroid(ring)
    for _kind, _flags, other in drawn:
        if _point_in_ring(centre, other) or _point_in_ring(_centroid(other), ring):
            return True
    return False


def _kept_area(kind, closed, points, tolerance_deg):
    """Упростить и отсеять мелочь. None — объект не доехал."""
    if len(points) < (3 if closed else 2):
        return None
    points = simplify(points, tolerance_deg)
    if len(points) < (3 if closed else 2):
        return None
    if extent_meters(points) < MIN_AREA_METERS:
        return None
    return (kind, AREA_FLAG_CLOSED if closed else 0, points)


def _ring_signature(points):
    """Подпись кольца: рамка и число вершин.

    Замерено на боевом экстракте: 38 703 различных кольца и 37 759 замкнутых
    линий, и по этой подписи они сходятся все, кроме двух. Считается по СЫРЫМ
    координатам — упрощение у двойников одно и то же, но сравнивать надёжнее
    до него.
    """
    lons = [point[0] for point in points]
    lats = [point[1] for point in points]
    return (round(min(lons), 6), round(min(lats), 6),
            round(max(lons), 6), round(max(lats), 6), len(points))


def _shapes_of(geometry):
    """Геометрия osmium → список (замкнуто, точки).

    Osmium НЕ пишет «Polygon». Площадь у него всегда MultiPolygon, даже когда
    контур один: внутри его модели площадь — это мультиполигон по определению.
    Разбор искал «Polygon», не находил и уходил в `continue` — то есть каждая
    площадь молча выбрасывалась.

    Уцелевало от неё второе тело: то же замкнутое кольцо osmium пишет ЕЩЁ РАЗ
    как LineString, геометрией самой линии. Его мы и клали в тайл — без бита
    замыкания. Парки и пруды приезжали на панель контуром вместо заливки, и
    это было не «старые тайлы», а потеря на разборе.

    Замерено на боевом экстракте (300 тысяч записей):

        колец из многоугольников   38 755, различных 38 703
        замкнутых линий            37 761, различных 37 759
        линий без кольца-двойника  2
        колец без линии-двойника   946   ← это и терялось целиком

    Отсюда правило: площадь берём из многоугольника, линию — только НЕЗАМКНУТУЮ.
    Оно теряет две записи из тридцати восьми тысяч и возвращает 946 площадей,
    которых на карте не было вовсе: это площади-отношения — большие парки и
    озёра с островами, у которых своей линии нет.

    Дырки (внутренние кольца) пропускаем: в записи тайла лежит ОДНО кольцо, и
    пруд внутри парка рисуется своим объектом набора воды поверх зелени.
    """
    shape = geometry.get("type")
    coordinates = geometry.get("coordinates") or []
    if shape == "MultiPolygon":
        return [(True, polygon[0]) for polygon in coordinates
                if polygon and polygon[0]]
    if shape == "Polygon":
        return [(True, coordinates[0])] if coordinates and coordinates[0] else []
    if shape == "LineString":
        if len(coordinates) > 2 and coordinates[0] == coordinates[-1]:
            # Второе тело площади. Кольцо приедет многоугольником.
            return []
        return [(False, coordinates)]
    return []


def collect_houses(source_path, tolerance_deg, floor=None):
    """Прочитать geojsonl зданий → тот же список (kind, flags, points).

    Отдельной функцией от местности, и не ради порядка: у домов другая цена.
    В одном кадре центра их 54 094 против семисот дорог, то есть слой домов
    один весит больше, чем вся остальная схема. Поэтому здесь свой порог
    размера и своё, более грубое упрощение — замерено: при упрощении в четыре
    метра и пороге в десять центр Ташкента укладывается в 3 МБ вместо 4,2.

    Дом за рулём отвечает на один вопрос — «мне вот сюда сворачивать?», — и
    на него отвечает пятно нужного размера в нужном месте, а не точный контур
    крыльца. Но упрощать его дорожным допуском нельзя: дорога длиной в
    километр не замечает двенадцати метров сглаживания, а дом сам шириной в
    десять — см. HOUSE_SIMPLIFY_METERS.
    """
    houses = []
    if floor is None:
        floor = MIN_HOUSE_METERS
    if not source_path or not os.path.exists(source_path):
        return houses
    with open(source_path, encoding="utf-8") as handle:
        for line in handle:
            line = line.lstrip("\x1e").strip()
            if not line:
                continue
            try:
                feature = json.loads(line)
            except ValueError:
                continue
            geometry = feature.get("geometry") or {}
            # Osmium пишет площадь как MultiPolygon — см. _shapes_of. Третье
            # место с этой же проверкой; первые два молча теряли всю зелень и
            # все дома страны.
            shapes = [pts for closed, pts in _shapes_of(geometry) if closed]
            if not shapes:
                continue
            points = shapes[0]
            if len(points) < 4:
                continue
            points = simplify(points, tolerance_deg)
            # После упрощения контур обязан остаться контуром: три точки и
            # замыкание — минимум, ниже которого это уже не пятно.
            if len(points) < 4:
                continue
            if extent_meters(points) < floor:
                continue
            houses.append((AREA_HOUSE, AREA_FLAG_CLOSED, points))
    return houses


# --- Адреса -----------------------------------------------------------------
#
# Отдельным файлом на город, а НЕ тайлом, и это не прихоть раскладки. Поиск
# адреса идёт по всему городу сразу: человек ищет то место, куда ещё не
# приехал, — тайловая окрестность отвечала бы только про то, где он уже стоит.
#
# Зачем это вообще, если поиск в приложении и так работает: он работает по
# сети, через Apple. В роуминге, в подвале парковки, в тоннеле и на краю
# покрытия «Куда» просто перестаёт существовать. Свой индекс работает всегда.
#
# Потолок назван честно и замерен: в кадре центра Ташкента 18 755 объектов с
# адресом при 54 094 домах. Треть. Остальное так и останется за Apple, и
# порядок источников это учитывает.
SET_ADDRESSES = "a"

# Сетка адресов — КРУПНАЯ, 0.5°, та же, что у старого формата тайлов. Полградуса
# это полсотни километров: город целиком в одной клетке, и поиск по нему не
# требует собирать десяток файлов.
ADDRESS_DEGREES = TILE_DEGREES


def address_key(lat, lon):
    return tile_key(lat, lon, ADDRESS_DEGREES)


def collect_addresses(source_path):
    """Прочитать geojsonl с адресами → [(улица, номер, lon, lat)].

    Берём и точки, и контуры: в OSM адрес живёт и тем, и другим — в кадре
    центра Ташкента 17 153 контура против 1 517 точек. У контура берём
    середину рамки: подъезд нам неизвестен, а середина дома — честный ответ на
    «куда ехать».

    Без улицы адрес бесполезен: «дом 12» без названия не найти и не показать.
    """
    out = []
    if not source_path or not os.path.exists(source_path):
        return out
    with open(source_path, encoding="utf-8") as handle:
        for line in handle:
            line = line.lstrip("\x1e").strip()
            if not line:
                continue
            try:
                feature = json.loads(line)
            except ValueError:
                continue
            properties = feature.get("properties") or {}
            street = (properties.get("addr:street") or "").strip()
            number = (properties.get("addr:housenumber") or "").strip()
            if not street or not number:
                continue
            spot = feature_center(feature.get("geometry") or {})
            if spot is None:
                continue
            out.append((street, number, spot[0], spot[1]))
    return out


def feature_center(geometry):
    """Середина рамки объекта. None — геометрии нет или она не наша."""
    shape = geometry.get("type")
    coords = geometry.get("coordinates")
    if shape == "Point" and isinstance(coords, (list, tuple)) and len(coords) >= 2:
        try:
            return float(coords[0]), float(coords[1])
        except (TypeError, ValueError):
            return None
    if shape == "MultiPolygon":
        # Адрес чаще всего висит на КОНТУРЕ здания, а контур приезжает
        # многоугольником. Без этой ветки адресный индекс терял ровно те
        # объекты, ради которых он и заводился.
        points = []
        for polygon in coords or []:
            if polygon and polygon[0]:
                points.extend(polygon[0])
    elif shape == "Polygon":
        rings = coords or []
        points = rings[0] if rings else []
    elif shape == "LineString":
        points = coords or []
    else:
        return None
    good = [p for p in points
            if isinstance(p, (list, tuple)) and len(p) >= 2]
    if not good:
        return None
    try:
        lons = [float(p[0]) for p in good]
        lats = [float(p[1]) for p in good]
    except (TypeError, ValueError):
        return None
    return (min(lons) + max(lons)) / 2, (min(lats) + max(lats)) / 2


# --- Заведения для поиска: АЗС, парковки, мойки ---------------------------
#
# «АЗС рядом» — первый вопрос водителя к поиску, и Apple в Узбекистане на него
# почти не отвечает. Свой индекс — тот же приём, что у адресов: подписанная
# клетка 0,5° (набор «v»), лежит на телефоне и работает без сети.
#
# Коды — контракт с клиентом (Venue.Kind). Значения не переставляются.
SET_VENUES = "v"
# Улицы и перекрёстки поиска — набор «u» (search_streets).
SET_SEARCH_STREETS = search_streets.SET_STREETS
VENUE_KINDS = (
    (1, "amenity", {"fuel"}),
    (2, "amenity", {"parking"}),
    (3, "amenity", {"car_wash"}),
    (4, "shop", {"car_repair"}),
    (5, "shop", {"tyres"}),
    (6, "amenity", {"charging_station"}),
    (7, "amenity", {"restaurant", "cafe", "fast_food"}),
    (8, "amenity", {"pharmacy"}),
    (9, "amenity", {"atm", "bank"}),
    (10, "shop", {"supermarket"}),
    # Гостиницы — для междугородних. Код 11 клиент до поддержки Venue.Kind
    # .hotel просто пропускает (guard let kind = Kind(rawValue:)).
    (11, "tourism", {"hotel", "motel", "guest_house", "hostel"}),
    # Крупные ориентиры поиска (7.3): клиент без этих видов их пропускает.
    (16, "shop", {"mall"}),
    (17, "amenity", {"marketplace"}),
    (18, "amenity", {"hospital", "clinic"}),
    (19, "amenity", {"university", "college"}),
    (20, "office", {"government"}),
    (20, "amenity", {"townhall"}),
    (21, "amenity", {"bus_station"}),
    # Мечети и храмы (код 23): старые сборки без Venue.Kind.mosque пропускают.
    (23, "amenity", {"place_of_worship"}),
)
VENUE_MALL, VENUE_STATION, VENUE_AIRPORT, VENUE_MOSQUE = 16, 21, 22, 23
# Пассажирская ж/д станция: не метро, не товарная.
NOT_PASSENGER_STATIONS = {"subway", "light_rail", "monorail", "funicular", "miniature"}
# Метан (12) и пропан (13) — отдельно от бензина: большинство машин на газу,
# а «АЗС» в поиске отвечала всеми заправками подряд. Вид решает venue_kind:
# у amenity=fuel смотрим fuel:cng / fuel:lpg, а без меток — название
# («АГНКС», «метан», «пропан»): половина газовых заправок в OSM размечена
# только именем (разбор 12.10: 381 с меткой + ~200 по названию).
VENUE_CNG, VENUE_LPG = 12, 13
CNG_WORDS = ("метан", "metan", "агнкс", "agnks", "cng", "компрессор")
LPG_WORDS = ("пропан", "propan", "агзс", "agzs", "lpg", "суюлтирилган", "suyultirilgan")


def fuel_kind(properties):
    """Код газовой заправки или None — обычная АЗС."""
    if properties.get("fuel:cng") == "yes":
        return VENUE_CNG
    if properties.get("fuel:lpg") == "yes":
        return VENUE_LPG
    text = " ".join(str(properties.get(k) or "") for k in ("name", "name:ru", "name:uz", "brand", "operator")).lower()
    if any(w in text for w in CNG_WORDS):
        return VENUE_CNG
    if any(w in text for w in LPG_WORDS):
        return VENUE_LPG
    return None
# Одно заведение точкой и контуром в паре метров — одна запись.
VENUE_DUPLICATE_METERS = 30.0


# Станции метро (14) — отдельным видом с явным словом «метро»: «метро
# хамза» ищут именно станцию. Вид решает search_names.is_metro.
VENUE_METRO = search_names.VENUE_METRO
# Населённые пункты и районы города (15) — из places.geojsonl, тем же файлом
# клетки: «Чорсу», «Юнусабад», «Тошкент шахри».
VENUE_PLACE = search_names.VENUE_PLACE
# Точка и контур одной станции стоят дальше 30 м друг от друга (Новза —
# 240 м). Одноимённые места дальше 600 м — разные (Дустлик в 3,9 км от
# Дустлика): контур города с его узлом сводит collect_venues, а не расстояние.
VENUE_DUPLICATE_METERS_BY_KIND = {VENUE_METRO: 600.0, VENUE_PLACE: 600.0}
# Узел и контур одного ТЦ, больницы, вуза, вокзала, аэропорта: середина рамки
# большого контура стоит далеко от узла (аэропорт — километры).
VENUE_DUPLICATE_METERS_BY_KIND.update({16: 300.0, 17: 300.0, 18: 300.0, 19: 300.0,
                                       20: 100.0, 21: 600.0, 22: 3000.0, 23: 150.0})


def venue_kind(properties):
    """Код вида заведения или None — не наше."""
    for code, key, values in VENUE_KINDS:
        if properties.get(key) in values:
            if code == 1:
                return fuel_kind(properties) or code
            return code
    if search_names.is_metro(properties):
        return VENUE_METRO
    if (properties.get("railway") == "station"
            and properties.get("station") not in NOT_PASSENGER_STATIONS
            and properties.get("usage") != "freight"
            and properties.get("railway:traffic_mode") != "freight"):
        return VENUE_STATION
    # Аэродром — только с кодом IATA: у остальных (аэроклубы, поля) рейсов нет.
    if properties.get("aeroway") == "aerodrome" and (properties.get("iata") or "").strip():
        return VENUE_AIRPORT
    return None


def collect_venues(source_path, places=False, only=None):
    """geojsonl заведений → [(код, имя, lon, lat[, другие имена, старые])].

    Имя — по-русски, иначе как есть, иначе бренд; без имени (парковки чаще
    всего безымянны) — пустое: клиент подпишет видом. Контур — серединой рамки.
    Остальные имена (языки, alt_name, old_name) — для поиска, search_names.

    `places=True` — файл населённых пунктов (places.geojsonl) или местностей
    (localities.geojsonl: массивы, махалли, районы): вид 15, без имени запись
    не нужна. Бренд — в другие имена заведений. `only(properties)` — фильтр
    (справочник страны).
    """
    out = []
    outlines = []   # рамка контура места или None у узла (places=True)
    # Несколько файлов мест — одним вызовом: узел из places и контур той же
    # махалли из localities сводит drop_outlines_with_node.
    paths = [source_path] if isinstance(source_path, str) or source_path is None else list(source_path)
    for line in _lines_of(paths):
        try:
            feature = json.loads(line)
        except ValueError:
            continue
        properties = feature.get("properties") or {}
        if only is not None and not only(properties):
            continue
        if places:
            code = VENUE_PLACE if search_names.is_locality(properties) else None
        else:
            code = venue_kind(properties)
        if code is None:
            continue
        spot = feature_center(feature.get("geometry") or {})
        if spot is None:
            continue
        if code == VENUE_METRO:
            name = search_names.metro_display(properties)
        else:
            name = (properties.get("name:ru") or properties.get("name")
                    or properties.get("brand") or "").strip()
        if code in (VENUE_METRO, VENUE_PLACE) and not name:
            continue
        alts, olds = search_names.names_from(properties, name,
                                             parenthetical=code == VENUE_METRO,
                                             brands=not places, inside_current=places)
        out.append(search_names.venue_row(code, name, spot[0], spot[1], alts, olds))
        if places:
            outlines.append(feature_bbox(feature.get("geometry") or {}))
    if places:
        out = drop_outlines_with_node(out, outlines)
    return out


def _lines_of(paths):
    for path in paths:
        if not path or not os.path.exists(path):
            continue
        with open(path, encoding="utf-8") as handle:
            for line in handle:
                line = line.lstrip("\x1e").strip()
                if line:
                    yield line


def feature_bbox(geometry):
    """Рамка контура (min_lon, min_lat, max_lon, max_lat); у точки — None."""
    shape = geometry.get("type")
    if shape not in ("Polygon", "MultiPolygon"):
        return None
    rings = geometry.get("coordinates") or []
    if shape == "MultiPolygon":
        rings = [ring for polygon in rings for ring in polygon[:1]]
    else:
        rings = rings[:1]
    points = [p for ring in rings for p in ring if isinstance(p, (list, tuple)) and len(p) >= 2]
    if not points:
        return None
    return (min(p[0] for p in points), min(p[1] for p in points),
            max(p[0] for p in points), max(p[1] for p in points))


def drop_outlines_with_node(rows, outlines):
    """Место узлом и контуром — одно, и точка у него — УЗЕЛ: у Ташкента
    середина рамки границы в 4,5 км к юго-востоку от центра, и «Ташкент» вёл
    туда (ревью 03.11). Контур выбрасывается, если в его рамке стоит узел с
    тем же именем; имена контура достаются узлу. Без узла контур остаётся."""
    nodes = defaultdict(list)
    for index, row in enumerate(rows):
        if outlines[index] is None:
            nodes[row[1]].append(index)
    merged = {index: (list(row[4]) if len(row) > 4 else [], list(row[5]) if len(row) > 5 else [])
              for index, row in enumerate(rows)}
    dropped = set()
    for index, row in enumerate(rows):
        box = outlines[index]
        if box is None:
            continue
        inside = [n for n in nodes.get(row[1], ())
                  if box[0] <= rows[n][2] <= box[2] and box[1] <= rows[n][3] <= box[3]]
        if not inside:
            continue
        dropped.add(index)
        alts, olds = merged[inside[0]]
        alts += merged[index][0]
        olds += merged[index][1]
    out = []
    for index, row in enumerate(rows):
        if index in dropped:
            continue
        alts, olds = search_names.dedup(*merged[index], row[1])
        out.append(search_names.venue_row(row[0], row[1], row[2], row[3], alts, olds))
    return out


def merge_venues(primary, extra, meters=VENUE_DUPLICATE_METERS):
    """Слить заведения двух источников: OSM (`primary`) + реестры портала
    (`extra`, import_poi_egov.py).

    Правило одно — расстояние: точка реестра того же вида ближе `meters` к
    точке OSM считается той же самой и выбрасывается. OSM побеждает намеренно:
    там имя, под которым место знают люди (name:ru), а реестр ценен тем, чего в
    OSM нет вовсе — семью тысячами банкоматов за пределами карты. Названия не
    сравниваются: «Kapitalbank» и «Капиталбанк» — одна точка, а два банкомата
    разных банков в одном фойе всё равно различимы по виду только расстоянием.
    """
    if not extra:
        return list(primary)
    # Сетка ~100 м: 9 тысяч точек реестра против полутора тысяч OSM, и попарно
    # это 14 миллионов расстояний на каждый вид.
    step = 0.001
    index = defaultdict(list)
    for code, _name, lon, lat in (r[:4] for r in primary):
        index[(code, int(lat // step), int(lon // step))].append((lon, lat))
    merged = list(primary)
    for record in extra:
        code, _name, lon, lat = record[:4]
        row, column = int(lat // step), int(lon // step)
        taken = any(
            meters_between((lon, lat), other) < meters
            for dr in (-1, 0, 1) for dc in (-1, 0, 1)
            for other in index.get((code, row + dr, column + dc), ()))
        if not taken:
            merged.append(record)
    return merged


def venues_by_cell(rows):
    """Заведения → {ключ клетки: полезная нагрузка файла}.

    Запись — [код, имя, lat, lon] целыми 1e-5°, с другими и старыми именами —
    ещё два списка (search_names.payload_row; старый клиент их не читает).
    Порядок — сортировкой, а не порядком строк экстракта: иначе sha256 файла
    менялся бы от перестановки, и телефоны перекачивали бы то, в чём не
    изменилось ничего.
    """
    cells = {}
    kept = defaultdict(list)   # (код, имя) → уже взятые точки
    for record in sorted(rows, key=lambda r: (r[0], r[1], r[3], r[2], json.dumps(r[4:], ensure_ascii=False))):
        code, name, lon, lat = record[:4]
        # Расстоянием, а не округлением в ячейку: два конца одного здания по
        # разные стороны границы ячейки остались бы двумя АЗС.
        limit = VENUE_DUPLICATE_METERS_BY_KIND.get(code, VENUE_DUPLICATE_METERS)
        if any(meters_between((lon, lat), other) < limit
               for other in kept[(code, name)]):
            continue
        kept[(code, name)].append((lon, lat))
        cells.setdefault(address_key(lat, lon), []).append(
            search_names.payload_row(record, SCALE))
    return {key: {"version": 1, "venues": rows} for key, rows in cells.items()}


# --- Справочник страны (7.4) ----------------------------------------------
#
# Клетка 0,5° знает свой город; «Самарканд» из Ташкента находил только Apple,
# то есть без сети — никто. Один лёгкий файл на страну: города, посёлки,
# крупные кишлаки, аэропорты, вокзалы, ТЦ. Формат — как у файла заведений
# клетки (VenueBook.decode читает его без правок), ключ индекса — не клетка,
# поэтому ни окрестность, ни панель его не просят.
COUNTRY_KEY = "search_country"
COUNTRY_MAX_BYTES = 300_000
COUNTRY_MAX_ALIASES = 3
COUNTRY_MAX_OLD = 2


def country_directory(places_path, venue_rows, max_bytes=COUNTRY_MAX_BYTES):
    """Места и крупные объекты страны → полезная нагрузка файла справочника.

    Порядок записей — приоритет (город, аэропорт, вокзал, посёлок, ТЦ,
    кишлак), внутри — по имени: не влезло в `max_bytes` — режется хвост, и
    режется детерминированно."""
    def place_kind(kind):
        return lambda properties: (properties.get("place") == kind
                                   and search_names.is_country_place(properties))
    groups = [collect_venues(places_path, places=True, only=place_kind("city")),
              [r for r in venue_rows if r[0] == VENUE_AIRPORT],
              [r for r in venue_rows if r[0] == VENUE_STATION and r[1]],
              collect_venues(places_path, places=True, only=place_kind("town")),
              [r for r in venue_rows if r[0] == VENUE_MALL and r[1]],
              collect_venues(places_path, places=True, only=place_kind("village"))]
    rows, kept = [], defaultdict(list)
    for group in groups:
        for record in sorted(group, key=lambda r: (r[1], r[3], r[2])):
            code, name, lon, lat = record[:4]
            limit = VENUE_DUPLICATE_METERS_BY_KIND.get(code, VENUE_DUPLICATE_METERS)
            if any(meters_between((lon, lat), other) < limit for other in kept[(code, name)]):
                continue
            kept[(code, name)].append((lon, lat))
            alts = list(record[4])[:COUNTRY_MAX_ALIASES] if len(record) > 4 else []
            olds = list(record[5])[:COUNTRY_MAX_OLD] if len(record) > 5 else []
            rows.append(search_names.payload_row(search_names.venue_row(code, name, lon, lat, alts, olds), SCALE))
    payload = {"version": 1, "venues": rows}
    while rows and len(json.dumps(payload, separators=(",", ":"), ensure_ascii=False).encode()) > max_bytes:
        del rows[-max(1, len(rows) // 50):]
    return payload


# Клетка Ташкента: метро есть только здесь, и без станций в ней экстракт
# заведений старый (до фильтра station=subway в update_roads.sh).
METRO_CELL = "262_498"


def check_metro(venue_rows, allow_missing=False):
    """«метро: N» в журнал; ноль станций при заведениях Ташкента — отказ.

    Сборка страны на маке берёт venues.geojsonl, который лежит рядом, и со
    старым экстрактом молча вышла бы без вида 14 — поиск «метро хамза» снова
    пустой, а заметить это можно только на телефоне (ревью 03.11)."""
    metro = sum(1 for row in venue_rows if row[0] == VENUE_METRO)
    print(f"метро: {metro} станций")
    tashkent = any(address_key(row[3], row[2]) == METRO_CELL for row in venue_rows)
    if metro == 0 and tashkent and not allow_missing:
        raise SystemExit("СТОП: в заведениях Ташкента нет ни одной станции метро — venues.geojsonl "
                         "из старого экстракта (нужен фильтр nwa/station=subway, update_roads.sh). "
                         "Собрать без метро осознанно — флаг --allow-no-metro.")
    return metro


def alias_paths(given):
    """Реестры старых имён: заданные флагом, иначе все server/poi/aliases_*.tsv
    рядом со сборкой — чтобы команда сборки страны не менялась."""
    if given:
        return list(given)
    folder = os.path.join(os.path.dirname(os.path.abspath(__file__)), "poi")
    if not os.path.isdir(folder):
        return []
    return [os.path.join(folder, name) for name in sorted(os.listdir(folder))
            if name.startswith("aliases_") and name.endswith(".tsv")]


def addresses_by_cell(rows):
    """Адреса → {ключ клетки: полезная нагрузка файла}.

    Внутри клетки группируем ПО УЛИЦЕ: название улицы повторяется у каждого
    дома, а улиц в городе тысячи против десятков тысяч домов. Координаты —
    целыми 1e-5° и дельтами вдоль улицы, ровно как в тайлах: второй способ
    паковать координаты в одном проекте — это второй способ ошибиться.

    Пятый элемент строки (вход) необязателен: точка входа дома из правок
    панели. Он едет разреженным списком `"e": [[номер дома в h, lat, lon], …]`
    рядом с `n/h/p` — старый клиент читает только эти три ключа и лишнего не
    видит (AddressBook.decode берёт n, h, p, a, o), новый подставит вход
    вместо середины крыши.
    """
    cells = {}
    for row in rows:
        street, number, lon, lat = row[:4]
        entrance = row[4] if len(row) > 4 else None
        key = address_key(lat, lon)
        cells.setdefault(key, {}).setdefault(street, []).append((number, lon, lat, entrance))
    out = {}
    for key, streets in cells.items():
        packed = []
        for street in sorted(streets):
            houses = sorted(streets[street], key=lambda h: (h[2], h[1], h[0]))
            numbers, points, entrances = [], [], []
            previous_lat = previous_lon = None
            for index, (number, lon, lat, entrance) in enumerate(houses):
                ilat, ilon = round(lat * SCALE), round(lon * SCALE)
                if previous_lat is None:
                    points.extend((ilat, ilon))
                else:
                    points.extend((ilat - previous_lat, ilon - previous_lon))
                previous_lat, previous_lon = ilat, ilon
                numbers.append(number)
                if entrance:
                    entrances.append([index, round(entrance[1] * SCALE), round(entrance[0] * SCALE)])
            record = {"n": street, "h": numbers, "p": points}
            if entrances:
                record["e"] = entrances
            packed.append(record)
        out[key] = {"version": 1, "streets": packed}
    return out


def stream_houses(source_path, target_dir, degrees, tolerance_deg=None,
                  floor=None, handles=64):
    """Разложить дома по тайлам ПОТОКОМ, не держа их в памяти.

    Дома — единственный слой, который в память не влезает. Замерено: в одном
    кадре центра Ташкента их 54 094 при семистах дорогах; по стране это
    миллионы контуров, а на сервере 2 ГБ памяти, из которых свободен один, и
    рядом работают API и панель. Собранный списком слой убил бы их обоих.

    Поэтому дом проходит путь «прочитал — упростил — дописал в файл своего
    тайла» и больше нигде не задерживается. В памяти одновременно живут один
    контур и до `handles` открытых файлов.

    Открытых файлов немного и это не жадность: экстракт идёт примерно по
    порядку обхода земли, поэтому соседние дома попадают в те же тайлы, и
    вытеснение по редкому использованию почти не срабатывает.

    Возвращает {ключ тайла: записи} — уже посчитанные строки индекса, чтобы
    write_tiles не пересобирал их заново.
    """
    if tolerance_deg is None:
        tolerance_deg = HOUSE_SIMPLIFY_METERS / 111_320.0
    if floor is None:
        floor = MIN_HOUSE_METERS
    if not source_path or not os.path.exists(source_path):
        return {}

    work = os.path.join(target_dir, "_houses")
    shutil.rmtree(work, ignore_errors=True)
    os.makedirs(work, exist_ok=True)
    open_files = OrderedDict()
    keys = set()

    def sink(key):
        handle = open_files.get(key)
        if handle is not None:
            open_files.move_to_end(key)
            return handle
        while len(open_files) >= handles:
            open_files.popitem(last=False)[1].close()
        handle = open(os.path.join(work, key + ".jsonl"), "a", encoding="utf-8")
        open_files[key] = handle
        keys.add(key)
        return handle

    try:
        with open(source_path, encoding="utf-8") as source:
            for line in source:
                line = line.lstrip("\x1e").strip()
                if not line:
                    continue
                try:
                    feature = json.loads(line)
                except ValueError:
                    continue
                # Osmium НЕ пишет «Polygon». Здесь стояла ровно та же
                # проверка, что и в collect_areas, и с тем же исходом:
                # на боевом экстракте 100 % домов — MultiPolygon, то есть
                # ВСЕ 1 653 195 домов страны выбрасывались молча. В отчёте
                # сборки строки «дома:» просто не было, и понять, что слой
                # потерян, можно было только по её отсутствию.
                geometry = feature.get("geometry") or {}
                levels = house_levels(feature.get("properties") or {})
                flags = AREA_FLAG_CLOSED | (levels << HOUSE_LEVELS_SHIFT)
                for closed, points in _shapes_of(geometry):
                    # Дом — площадь. Незамкнутая линия здесь — это забор или
                    # второе тело того же контура; ни то, ни другое не дом.
                    if not closed or len(points) < 4:
                        continue
                    points = simplify(points, tolerance_deg)
                    if len(points) < 4 or extent_meters(points) < floor:
                        continue
                    if area_hidden("building", points):
                        continue
                    record = [AREA_HOUSE, flags, encode(points)]
                    row = json.dumps(record, separators=(",", ":"))
                    for key in tile_keys_of(points, degrees):
                        sink(key).write(row + "\n")
    finally:
        for handle in open_files.values():
            handle.close()

    written = flush_streamed(work, keys, target_dir, SET_HOUSES)
    shutil.rmtree(work, ignore_errors=True)
    return written


def flush_streamed(work, keys, target_dir, set_name):
    """Дописать разложенное по временным файлам в готовые тайлы.

    Возвращает ТОЛЬКО записи индекса, а не строки. Разница не косметическая:
    раньше здесь собирался словарь «ключ → все строки тайла», то есть слой
    целиком всё-таки оказывался в памяти — потоковой раскладка была лишь до
    этого места. На стране это 1 653 195 домов, и сборку убило ядро (Killed на
    шаге 3/4 при 604 522 дорогах и полутора гигабайтах свободных).

    Теперь тайл пишется на диск сразу, и в памяти одновременно живут строки
    ОДНОГО тайла.
    """
    index = {}
    for key in sorted(keys):
        path = os.path.join(work, key + ".jsonl")
        rows = []
        with open(path, encoding="utf-8") as handle:
            for line in handle:
                line = line.strip()
                if line:
                    rows.append(json.loads(line))
        if not rows:
            continue
        # Порядок внутри тайла УСТОЙЧИВЫЙ. Недетерминированная сборка меняет
        # sha256 всех тайлов каждую неделю, и каждый телефон перекачивает свои
        # файлы впустую — при том что в данных не изменилось ничего.
        rows.sort(key=lambda row: (row[0], row[1], row[2][0], row[2][1],
                                   len(row[2])))
        blob = json.dumps({"version": 2, "roads": rows},
                          separators=(",", ":")).encode()
        composite = f"{key}_{set_name}"
        with open(os.path.join(target_dir, f"road2_{composite}.json"), "wb") as out:
            out.write(blob)
        index[composite] = {"sha256": hashlib.sha256(blob).hexdigest(),
                            "bytes": len(blob)}
        rows.clear()
    return index


def extent_meters(points):
    """Наибольший размер по рамке — им и отсеиваем мелочь."""
    lons = [p[0] for p in points]
    lats = [p[1] for p in points]
    lon_scale = math.cos(math.radians(lats[0]))
    return max((max(lats) - min(lats)) * LAT_METERS,
               (max(lons) - min(lons)) * LAT_METERS * lon_scale)


def collect(source_path):
    """Прочитать geojsonl → список (code, flags, encoded, tile_keys)."""
    roads = []
    classes, flag_counts = Counter(), Counter()
    # Сколько дорог принесли полосы тегом, а не получили их по классу. Число
    # честное и неприятное — в центре Ташкента это 9 %, — и печатать его надо
    # каждую сборку: как только оно начнёт расти, приближение по классу можно
    # будет ужимать.
    lanes_tagged = 0
    sidewalks = []
    arrows = []
    # Опора для панели: id дороги в OSM и место, где она была на этой сборке.
    #
    # Собирается ИЗ СЫРОГО экстракта, до склейки и упрощения, и только здесь
    # это возможно: после склейки «дорога» — несколько способов OSM, сведённых
    # в одну линию, и одного id у неё уже нет.
    identities = []
    read = skipped = 0

    with open(source_path, encoding="utf-8") as handle:
        for line in handle:
            # RFC 8142: запись начинается с разделителя 0x1E.
            line = line.lstrip("\x1e").strip()
            if not line:
                continue
            try:
                feature = json.loads(line)
            except ValueError:
                skipped += 1
                continue
            read += 1
            properties = feature.get("properties") or {}
            code = CLASS_CODES.get(properties.get("highway"))
            geometry = feature.get("geometry") or {}
            if geometry.get("type") != "LineString":
                continue
            points = geometry.get("coordinates") or []
            if len(points) < 2:
                continue
            # Тротуары лежат в ТОМ ЖЕ файле: фильтр osmium берёт w/highway
            # целиком, а отсеивает их уже CLASS_CODES. Читать экстракт второй
            # раз ради них незачем — забираем попутно.
            if code is None:
                if properties.get("highway") in SIDEWALK_HIGHWAYS:
                    sidewalks.append([(float(x), float(y)) for x, y in points])
                continue

            # БЕЗ упрощения. Оно здесь и стояло, и именно оно ломало топологию:
            # Дуглас—Пекер держит концы, но выбрасывает внутренние вершины — в
            # том числе узлы перекрёстков. Замер на живом тайле: 20% концов
            # лежали на ОТРЕЗКЕ чужой линии, а не на её вершине, то есть узел
            # был стёрт раньше, чем из него успели построить граф.
            # Упрощение теперь в generalise(), после разрезки и склейки.
            points = oriented(points, properties)
            if len(points) < 2:
                continue
            # Имя — только у крупных классов. У дворового проезда его либо нет,
            # либо оно не нужно ни для подписи под курсором, ни для склейки, а
            # весит столько же, сколько у проспекта.
            name = properties.get("name", "") if code <= NAMED_MAX_CLASS else ""
            if tagged_lanes(properties):
                lanes_tagged += 1
            properties = lanes_from_turns(properties)
            oneway = is_oneway(properties)
            if oneway:
                if properties.get("oneway") == "-1":
                    raw_turns = properties.get("turn:lanes") or properties.get("turn:lanes:backward")
                else:
                    raw_turns = properties.get("turn:lanes") or properties.get("turn:lanes:forward")
                turns = parse_turn_lanes(raw_turns)
                if turns:
                    spot = _step_back(points, ARROW_SETBACK_METERS)
                    if spot is not None:
                        arrows.append((spot, turns, _approach_heading(points)))
            else:
                fwd_turns = parse_turn_lanes(properties.get("turn:lanes:forward"))
                bwd_turns = parse_turn_lanes(properties.get("turn:lanes:backward"))
                if not fwd_turns and not bwd_turns:
                    fwd_turns = parse_turn_lanes(properties.get("turn:lanes"))
                if fwd_turns:
                    spot = _step_back(points, ARROW_SETBACK_METERS)
                    if spot is not None:
                        arrows.append((spot, fwd_turns, _approach_heading(points)))
                if bwd_turns:
                    rev = list(reversed(points))
                    spot = _step_back(rev, ARROW_SETBACK_METERS)
                    if spot is not None:
                        arrows.append((spot, bwd_turns, _approach_heading(rev)))
            roads.append((code, flags_of(properties, points, code), points, name))
            osm_id = feature.get("id")
            if isinstance(osm_id, str) and osm_id:
                middle = _midpoint(points)
                identities.append((osm_id, float(middle[0]), float(middle[1]),
                                   round(_bearing(points), 1), code))
            classes[properties["highway"]] += 1
            flag_counts[roads[-1][1]] += 1

    return (roads, classes, flag_counts, read, skipped, lanes_tagged,
            sidewalks, arrows, identities)


# --- Автобусный коридор (highway=busway): только картинка MVT.
#
# В JSON-тайлы, граф склейки, узлы, подписи, полосы и поиск он не идёт: это
# контракт с приложением и сеть машины, а по коридору машина не ездит.
# Класс для рисования — проспект: старый стиль рисует его обычным асфальтом.
BUSWAY_DRAW_CLASS = 3
BUSWAY_LANE_METERS = 3.5
BUSWAY_MAX_LANES = 4


def busway_lanes(properties, oneway):
    """Полосы коридора: тег, иначе 1 у односторонней и 2 у двусторонней."""
    value = _parse_positive_int(properties.get("lanes"))
    if value is None:
        value = _lanes_from_directions(properties, oneway)
    if value is None:
        value = 1 if oneway else 2
    return max(1, min(BUSWAY_MAX_LANES, value))


def busway_width(road):
    return max(1, lanes_of(road[1])) * BUSWAY_LANE_METERS


def collect_busways(source_path):
    """Пути highway=busway → [(класс, флаги, точки, "")] по ходу движения."""
    out = []
    if not source_path or not os.path.exists(source_path):
        return out
    with open(source_path, encoding="utf-8") as handle:
        for line in handle:
            if '"busway"' not in line:
                continue
            line = line.lstrip("\x1e").strip()
            try:
                feature = json.loads(line)
            except ValueError:
                continue
            properties = feature.get("properties") or {}
            geometry = feature.get("geometry") or {}
            if properties.get("highway") != "busway" or geometry.get("type") != "LineString":
                continue
            points = oriented([(float(x), float(y)) for x, y in geometry.get("coordinates") or []],
                              properties)
            if len(points) < 2:
                continue
            flags = flags_of(properties, points) & ~(FLAG_RING | FLAG_LINK)
            oneway = bool(flags & FLAG_ONEWAY)
            flags = with_lanes(flags, busway_lanes(properties, oneway))
            if tagged_lanes(properties):
                flags |= FLAG_LANES_TAGGED
            out.append((BUSWAY_DRAW_CLASS, flags, points, ""))
    return out


def busway_network(busways, tolerance_deg):
    """Разрезка по общим узлам, отсев хвостов, упрощение — как generalise, но без
    склейки: merge_ways переворачивает двусторонний кусок, пристёгнутый к
    началу цепочки, а у коридора склеивать нечего — OSM и так тянет его длинными путями."""
    return [(code, flags, simplify(points, tolerance_deg), name)
            for code, flags, points, name in drop_stubs(split_at_junctions(busways), STUB_METERS)]


TRANSIT_STOP_HIGHWAYS = frozenset({"bus_stop", "platform"})


def collect_transit_stops(paths):
    """Остановки и платформы автобуса → [(точки, площадь?, имя)].

    Точка — одна вершина; платформа линией — её линия; площадью — внешнее
    кольцо (тогда второй элемент True). Платформы поездов и метро не берём.
    """
    out, seen = [], set()
    for path in paths:
        if not path or not os.path.exists(path):
            continue
        with open(path, encoding="utf-8") as handle:
            for line in handle:
                if "bus_stop" not in line and "platform" not in line:
                    continue
                line = line.lstrip("\x1e").strip()
                try:
                    feature = json.loads(line)
                except ValueError:
                    continue
                properties = feature.get("properties") or {}
                if properties.get("railway") or properties.get("train") == "yes":
                    continue
                if not (properties.get("highway") in TRANSIT_STOP_HIGHWAYS
                        or (properties.get("public_transport") == "platform"
                            and properties.get("bus") == "yes")):
                    continue
                geometry = feature.get("geometry") or {}
                kind, coordinates = geometry.get("type"), geometry.get("coordinates") or []
                if kind == "Point" and len(coordinates) >= 2:
                    points, area = [(float(coordinates[0]), float(coordinates[1]))], False
                elif kind == "LineString" and len(coordinates) >= 2:
                    points = [(float(x), float(y)) for x, y, *_ in coordinates]
                    area = len(points) >= 4 and points[0] == points[-1]
                elif kind == "Polygon" and coordinates and len(coordinates[0]) >= 4:
                    points, area = [(float(x), float(y)) for x, y, *_ in coordinates[0]], True
                else:
                    continue
                key = tuple((round(x, 6), round(y, 6)) for x, y in points)
                if key in seen:
                    continue
                seen.add(key)
                out.append((points, area, properties.get("name") or ""))
    return out


def write_identities(identities, target_dir):
    """Опора правок: id дороги в OSM → где она была на этой сборке.

    Файлы кладутся РЯДОМ с тайлами, но НЕ в индекс — и это разница по
    существу. Индекс подписывает владелец, и подпись накрывает то, что едет на
    телефоны; сюда телефон не ходит никогда, потому что ключа в индексе нет, а
    окрестность просит только известные наборы. Читает эти файлы одна панель.

    Плата названа прямо: файл вне индекса — значит вне подписи. Тот, кто может
    его переписать, может сбить привязку правок, но не подсунуть телефонам
    геометрию. Это ровно та граница, ради которой ключ подписи лежит у
    владельца.
    """
    cells = {}
    for osm_id, lon, lat, bearing, code in identities:
        cells.setdefault(address_key(lat, lon), []).append(
            [osm_id, round(lat * SCALE), round(lon * SCALE), bearing, code])
    for key, rows in sorted(cells.items()):
        rows.sort()
        path = os.path.join(target_dir, f"ids_{key}.json")
        with open(path, "w", encoding="utf-8") as handle:
            json.dump({"version": 1, "roads": rows}, handle,
                      separators=(",", ":"), ensure_ascii=False)
    return len(cells)


# --- Поверхность дороги -----------------------------------------------------
#
# Сеть остаётся сетью. Куски, разрезанные по перекрёсткам, — это ГРАФ: по нему
# работают магнит, привязка правок, поиск ближайшей дороги и весь конструктор.
# Их никто не трогает.
#
# Поверхность — ОТДЕЛЬНЫЙ, производный слой: контур полотна, площадь
# перекрёстка, фаска подхода. Он считается из той же сети раз в неделю и
# кладётся в тайл готовой геометрией, потому что это ГЕОМЕТРИЯ, а не
# отрисовка: она не зависит от зума и не меняется, пока не пересобраны тайлы.
#
# Считать её в браузере на каждое движение карты неверно в любом движке — и в
# canvas, и в WebGL. Здесь она считается один раз.


def _approach_heading(points):
    """Азимут подхода в конце ломаной (градусы по часовой от севера)."""
    if len(points) < 2:
        return 0.0
    end = points[-1]
    for prev in reversed(points[:-1]):
        if meters_between(prev, end) >= 1.0:
            scale = math.cos(math.radians(end[1])) or 1.0
            return math.degrees(math.atan2((end[0] - prev[0]) * scale, end[1] - prev[1])) % 360.0
    prev = points[-2]
    scale = math.cos(math.radians(end[1])) or 1.0
    return math.degrees(math.atan2((end[0] - prev[0]) * scale, end[1] - prev[1])) % 360.0


def street_key(road):
    """Что делает два куска одной улицей.

    Имя и класс — мало: «Мустакиллик» есть в каждом районе. Ключ только
    группирует кандидатов; решает совпадение концов (см. merge_streets).

    Характер тоже в ключе: односторонняя и встречная ей — РАЗНЫЕ улицы,
    верхний ярус моста и нижний — разные, а съезд (*_link) не сливается с
    основным ходом.
    """
    code, flags = road[0], road[1]
    name = road[3] if len(road) > 3 else ""
    return (code, name,
            bool(flags & FLAG_ONEWAY),
            bool(flags & FLAG_BRIDGE),
            bool(flags & FLAG_TUNNEL),
            bool(flags & FLAG_LEVEL_UP),
            bool(flags & FLAG_LINK))


# Поправленное правило ширины проезжей части (width_model.calibrated): ширина
# не больше 2 × просвет до домов − 3 м, у жилой улицы класса 6 — не больше 5,5 м.
# Выключатель одной строкой: False — ширина считается как раньше, по классу и
# полосам. Консольный `--no-width-rule` делает то же на один прогон.
WIDTH_RULE_ENABLED = True
# id(дорога) → ширина по правилу, только у кусков, где правило даёт уже, чем
# прежняя формула. Явный тег width и разметка полос модератором сюда не попадают.
RULE_WIDTHS = {}
# Индексы дорог, где полосы поставил модератор (lanes и lane_layout).
HAND_LANE_INDEX = set()
WIDTH_RULE_MIN_LANE_METERS = 2.75   # пол правила на полосу
WIDTH_RULE_BLOCK_DEGREES = 0.1
# Дом дальше этого от блока на просвет блока не влияет (45 м просвета + запас).
WIDTH_RULE_HOUSE_MARGIN = 0.0007
# Соседи для явной ширины и встречной ленты — в пределах 150 м.
WIDTH_RULE_PIECE_MARGIN = 0.002


def street_width(pieces, explicit_widths=None):
    """Одна ширина на улицу.

    Явный тег ширины (`width`) побеждает тег полос, тег полос — вывод по
    соседям, а тот — классовую оценку. Внутри выбранного источника берётся
    НАИБОЛЬШАЯ ширина: проспект не сужается на треть посреди квартала.
    """
    if explicit_widths:
        measured = [explicit_widths[id(p)] for p in pieces if id(p) in explicit_widths]
        if measured:
            return min(MAX_WIDTH_METERS, max(measured))
    tagged = [p for p in pieces if p[1] & FLAG_LANES_TAGGED and lanes_of(p[1])]
    inferred = [p for p in pieces if p[1] & FLAG_LANES_INFERRED and lanes_of(p[1])]
    source = tagged or inferred or pieces
    # Поправка правила ширины (width_model.calibrated) — только у кусков, где
    # она сработала; остальные идут по прежней формуле, поэтому улица по-прежнему
    # берёт наибольшую ширину из своих кусков.
    return max(RULE_WIDTHS.get(id(p)) or road_width_meters(p[0], lanes_of(p[1])) for p in source)


SHORT_LINK_METERS = 150.0
# Короче этого безымянная односторонняя без тега — связка: полосы от соседей.
SHORT_ONEWAY_LINK_METERS = 40.0


# Кусок без имени между двумя кусками одной улицы — та же улица, у которой в
# OSM потеряли имя на этом отрезке. Без имени он не встаёт в ленту улицы и
# держит свою ширину: у Малой кольцевой это 22,5 м против 17,6 м ленты —
# клякса асфальта на каждом таком стыке (06.10.2026).
HEAL_NAME_DEGREES = 35.0
HEAL_NAME_MAX_METERS = 200.0


def heal_gap_names(roads):
    """Безымянные односторонние куски, зажатые продолжениями одной улицы, → её имя."""
    ends = defaultdict(list)
    for road in roads:
        if len(road[2]) >= 2:
            ends[(round(road[2][0][0], 6), round(road[2][0][1], 6))].append(("start", road))
            ends[(round(road[2][-1][0], 6), round(road[2][-1][1], 6))].append(("end", road))
    out, healed = [], 0
    for road in roads:
        code, flags, points = road[0], road[1], road[2]
        name = road[3] if len(road) > 3 else ""
        if (name or not flags & FLAG_ONEWAY or flags & FLAG_LINK or code > 5 or len(points) < 2
                or sum(meters_between(a, b) for a, b in zip(points, points[1:])) > HEAL_NAME_MAX_METERS):
            out.append(road)
            continue
        head_in = _heading(points[0], points[1])
        head_out = _heading(points[-2], points[-1])
        before = {other[3] for side, other in ends[(round(points[0][0], 6), round(points[0][1], 6))]
                  if side == "end" and other is not road and len(other) > 3 and other[3]
                  and other[1] & FLAG_ONEWAY and other[0] == code
                  and _angle_between(_heading(other[2][-2], other[2][-1]), head_in) <= HEAL_NAME_DEGREES}
        after = {other[3] for side, other in ends[(round(points[-1][0], 6), round(points[-1][1], 6))]
                 if side == "start" and other is not road and len(other) > 3 and other[3]
                 and other[1] & FLAG_ONEWAY and other[0] == code
                 and _angle_between(_heading(other[2][0], other[2][1]), head_out) <= HEAL_NAME_DEGREES}
        same = before & after
        if len(same) == 1:
            out.append((code, flags, points, same.pop()) + tuple(road[4:]))
            healed += 1
        else:
            out.append(road)
    return out, healed


def _width_block(point):
    step = WIDTH_RULE_BLOCK_DEGREES
    return int(math.floor(point[0] / step)), int(math.floor(point[1] / step))


def _blocks_around(box, margin, wanted):
    """Блоки из wanted, которых касается рамка (x0, y0, x1, y1) с запасом margin."""
    step = WIDTH_RULE_BLOCK_DEGREES
    for gx in range(int(math.floor((box[0] - margin) / step)), int(math.floor((box[2] + margin) / step)) + 1):
        for gy in range(int(math.floor((box[1] - margin) / step)), int(math.floor((box[3] + margin) / step)) + 1):
            if (gx, gy) in wanted:
                yield (gx, gy)


def apply_width_rule(roads, explicit_widths, houses_path, work_dir, locked=(), road_meta=None, handles=64):
    """Поправленное правило ширины: заполняет RULE_WIDTHS, возвращает {счётчики}.

    Куски без тега ширины считаются по признакам из графа и домов
    (width_model.features → width_for; обученная модель — только для классов,
    где она обогнала правило на экзамене по Узбекистану) и попадают в
    RULE_WIDTHS, только если ответ УЖЕ прежней формулы. Не трогаем: явный
    тег width, нарисованное руками, мосты и тоннели (над ними дома — не просвет),
    дороги, где полосы поставил модератор (`locked` — id(дорога)): человек видел
    спутник, и потолок класса с просветом его не режут.

    Память не растёт со страной: дороги и дома раскладываются по блокам 0.1°
    (≈ 11 км), в памяти живёт один блок. Дома идут потоком в временные файлы
    блоков (с запасом на просвет через границу), как stream_houses.
    """
    import width_model
    RULE_WIDTHS.clear()
    model = width_model.load_model()
    stats = {"evaluated": 0, "narrowed": 0, "by_model": 0, "houses": 0, "blocks": 0,
             "model_codes": list(model["proven_codes"]) if model else []}
    if not houses_path or not os.path.exists(houses_path):
        return stats
    meta = road_meta or {}
    skip_flags = FLAG_HAND_DRAWN | FLAG_BRIDGE | FLAG_TUNNEL
    by_block = defaultdict(list)
    for index, road in enumerate(roads):
        if (len(road[2]) < 2 or road[1] & skip_flags or id(road) in locked
                or id(road) in explicit_widths):
            continue
        by_block[_width_block(_midpoint(road[2]))].append(index)
    if not by_block:
        return stats
    wanted = set(by_block)

    work = os.path.join(work_dir, "_width_rule")
    shutil.rmtree(work, ignore_errors=True)
    os.makedirs(work, exist_ok=True)
    open_files = OrderedDict()
    seen = set()

    def sink(key):
        handle = open_files.get(key)
        if handle is not None:
            open_files.move_to_end(key)
            return handle
        while len(open_files) >= handles:
            open_files.popitem(last=False)[1].close()
        handle = open(os.path.join(work, "%d_%d.jsonl" % key), "a", encoding="utf-8")
        open_files[key] = handle
        seen.add(key)
        return handle

    try:
        with open(houses_path, encoding="utf-8") as source:
            for line in source:
                line = line.lstrip("\x1e").strip()
                if not line:
                    continue
                try:
                    geometry = (json.loads(line).get("geometry") or {})
                except ValueError:
                    continue
                kind = geometry.get("type")
                polygons = ([geometry["coordinates"]] if kind == "Polygon"
                            else geometry["coordinates"] if kind == "MultiPolygon" else [])
                for polygon in polygons:
                    ring = [(round(p[0], 6), round(p[1], 6)) for p in polygon[0]]
                    if len(ring) < 4:
                        continue
                    xs = [p[0] for p in ring]
                    ys = [p[1] for p in ring]
                    row = json.dumps(ring, separators=(",", ":"))
                    stats["houses"] += 1
                    for key in _blocks_around((min(xs), min(ys), max(xs), max(ys)),
                                              WIDTH_RULE_HOUSE_MARGIN, wanted):
                        sink(key).write(row + "\n")
    finally:
        for handle in open_files.values():
            handle.close()

    # Куски-соседи для явной ширины и встречной ленты: по блокам, где есть работа.
    margin = WIDTH_RULE_PIECE_MARGIN
    ctx_blocks = defaultdict(list)
    for index, road in enumerate(roads):
        if len(road[2]) < 2:
            continue
        mid = _midpoint(road[2])
        for key in _blocks_around((mid[0], mid[1], mid[0], mid[1]), margin, wanted):
            ctx_blocks[key].append(index)

    for key in sorted(wanted):
        rings = []
        path = os.path.join(work, "%d_%d.jsonl" % key)
        if key in seen:
            with open(path, encoding="utf-8") as handle:
                rings = [[tuple(p) for p in json.loads(row)] for row in handle]
        pieces = []
        for index in ctx_blocks[key]:
            road = roads[index]
            code, flags, points = road[0], road[1], road[2]
            pieces.append({"id": id(road), "code": code, "oneway": bool(flags & FLAG_ONEWAY),
                           "lanes": lanes_of(flags), "name": road[3] if len(road) > 3 else "",
                           "points": points, "bridge": bool(flags & FLAG_BRIDGE),
                           "maxspeed": width_model.parse_maxspeed((meta.get(id(road)) or {}).get("maxspeed")),
                           "width": explicit_widths.get(id(road))})
        by_id = {piece["id"]: piece for piece in pieces}
        clearance = width_model.Clearance(rings)
        hood = width_model.Neighbourhood(pieces)
        for index in by_block[key]:
            road = roads[index]
            piece = by_id[id(road)]
            row = width_model.features(piece, clearance, hood)
            value, _confidence = width_model.width_for(row, model)
            # Пол: полосы из OSM должны поместиться, иначе разметка сожмётся в
            # нитку; и никакая улица не уже одной полосы.
            floor = WIDTH_RULE_MIN_LANE_METERS * (piece["lanes"] if road[1] & FLAG_LANES_TAGGED else 1)
            value = max(value, floor)
            stats["evaluated"] += 1
            if value < row[width_model.FEATURES.index("rule_width")] - 0.01:
                RULE_WIDTHS[id(road)] = value
                stats["narrowed"] += 1
                if model and piece["code"] in model["proven_codes"]:
                    stats["by_model"] += 1
        stats["blocks"] += 1
        if key in seen:
            os.remove(path)
    shutil.rmtree(work, ignore_errors=True)
    return stats


def apply_lane_inference(roads, explicit_widths=None):
    """Дороги с угаданными полосами там, где тега нет. (дороги, сколько угадано).

    Нарисованное руками не трогаем: у своей геометрии полосы ставит человек.
    Явно измеренные в OSM ширины (`width`) передаются в lane_inference, чтобы
    не угадывать полосы, которые физически не помещаются в дорогу.
    """
    import lane_inference
    guessed = lane_inference.infer_lanes(
        [road for road in roads if not road[1] & FLAG_LINK], lanes_of,
        lambda flags: flags & FLAG_LANES_TAGGED,
        lambda flags: flags & FLAG_ONEWAY,
        widths=explicit_widths)
    # Короткая безымянная двусторонняя связка без тега (перемычка у
    # перекрёстка) по классу получала полосы проспекта — 6 полос, 22,5 м —
    # и площадь узла расползалась кляксой (Каратош × Бешёгоч, 05.10.2026).
    # У связки в жизни две полосы.
    for road in roads:
        # Главнее голосования соседей: безымянные дороги того же класса
        # «голосовали» за полосы проспекта и для связки.
        if (road[0] in lane_inference.INFER_CLASSES
                and not road[1] & (FLAG_LANES_TAGGED | FLAG_ONEWAY)
                and not (road[3] if len(road) > 3 else "")
                and sum(meters_between(a, b) for a, b in zip(road[2], road[2][1:])) < SHORT_LINK_METERS):
            guessed[id(road)] = (2, 1.0)
    # Короткая безымянная ОДНОСТОРОННЯЯ связка без тега (стык дублёра с
    # проспектом, кусок поворотной ленты) по классу получала полосы проспекта:
    # 7 м длины и 11,2 м ширины — клякса асфальта на стыке с двухполосным
    # дублёром (Беруни у Чорсу, 06.10.2026). Полос у неё столько, сколько у
    # меньшего из тех, с кем она стыкуется.
    ends = defaultdict(list)
    for road in roads:
        if len(road[2]) >= 2:
            for point in (road[2][0], road[2][-1]):
                ends[(round(point[0], 6), round(point[1], 6))].append(road)
    for road in roads:
        if (road[0] in lane_inference.INFER_CLASSES
                and road[1] & FLAG_ONEWAY and not road[1] & FLAG_LANES_TAGGED
                and id(road) not in guessed
                and not (road[3] if len(road) > 3 else "")
                and sum(meters_between(a, b) for a, b in zip(road[2], road[2][1:])) < SHORT_ONEWAY_LINK_METERS):
            # Только знающие соседи: тег или уже угаданное число. Класс по
            # умолчанию — это и есть то, чему здесь не верим.
            neighbours = []
            for point in (road[2][0], road[2][-1]):
                for other in ends[(round(point[0], 6), round(point[1], 6))]:
                    if other is road:
                        continue
                    if other[1] & FLAG_LANES_TAGGED:
                        neighbours.append(lanes_of(other[1]))
                    elif id(other) in guessed:
                        neighbours.append(guessed[id(other)][0])
            if neighbours:
                lanes = min(neighbours)
                if lanes < lanes_of(road[1]):
                    guessed[id(road)] = (lanes, 1.0)
    if not guessed:
        return roads, 0
    out = []
    count = 0
    for road in roads:
        hit = guessed.get(id(road))
        if hit and not road[1] & FLAG_HAND_DRAWN:
            flags = with_lanes(road[1], clamp_lanes(road[0], hit[0])) | FLAG_LANES_INFERRED
            road = (road[0], flags) + tuple(road[2:])
            count += 1
        out.append(road)
    return out, count


def merge_streets(roads):
    """Куски → улицы. [(код, биты, точки, имя, ширина, измерена)]"""
    return [street for street, _chain in street_chains(roads)]


# Насколько лента может развернуться от направления своего первого куска.
# Больше — это уже встречная проезжая или петля, а не та же лента.
MAX_CHAIN_SWING = 100.0


def _heading(a, b):
    scale = math.cos(math.radians(a[1])) or 1.0
    return math.degrees(math.atan2((b[0] - a[0]) * scale, b[1] - a[1])) % 360


def _angle_between(a, b):
    return abs((a - b + 180) % 360 - 180)


def street_chains(roads, explicit_widths=None):
    """То же самое, но вместе с кусками, из которых улица собрана.

    Куски нужны перекрёсткам: узел сети живёт на СТЫКЕ кусков, а не на концах
    улицы, — улица через перекрёсток проходит насквозь. Сеть остаётся сетью.

    Склеиваем только те, у которых КОНЕЦ одного совпадает с началом другого:
    совпавшего имени мало. Порядок обхода устойчив — от него зависит sha256
    тайлов, а недетерминированная сборка заставляет каждый телефон
    перекачивать свои файлы впустую.
    """
    groups = {}
    for road in roads:
        groups.setdefault(street_key(road), []).append(road)

    streets = []
    for key in sorted(groups):
        pieces = sorted(groups[key], key=sort_key)
        used = [False] * len(pieces)
        # Кто где кончается — СЛОВАРЁМ, а не перебором.
        #
        # Перебор всех кусков группы на каждый шаг ленты квадратичен, и
        # замерено это до выката, а не после: 1000 дорог — 0,04 с, 8000 — 3,1 с,
        # то есть удвоение данных стоит вчетверо времени. Самая большая группа
        # склейки — 4295 безымянных кусков; на стране такая сборка не кончилась
        # бы за ночь и повесила бы еженедельную пересборку.
        at_spot = defaultdict(list)
        for other, piece in enumerate(pieces):
            line = piece[2]
            for end in (line[0], line[-1]):
                at_spot[_spot_bucket(end)].append(other)
        for index, first in enumerate(pieces):
            if used[index]:
                continue
            used[index] = True
            points = list(first[2])
            chain = [first]
            heading = _heading(points[0], points[-1])
            grew = True
            while grew:
                grew = False
                # На конце улицы может сойтись НЕСКОЛЬКО её же кусков: ответвление
                # с тем же именем, встречная петля, съезд. Брать первый
                # попавшийся нельзя — лента уходила бы в отросток и обрывалась,
                # а прямое продолжение оставалось отдельной лентой.
                #
                # Берём самое ПРЯМОЕ продолжение и отказываемся от поворота
                # круче MAX_MERGE_TURN: улица не разворачивается на себя в узле.
                for at_tail in (True, False):
                    best, best_turn, best_line = None, None, None
                    edge = points[-1] if at_tail else points[0]
                    inner = points[-2] if at_tail else points[1]
                    for other in _near_spot(at_spot, edge):
                        if used[other]:
                            continue
                        line = pieces[other][2]
                        if _same_spot(edge, line[0]):
                            forward = list(line)
                        elif _same_spot(edge, line[-1]):
                            forward = list(reversed(line))
                        else:
                            continue
                        if len(forward) < 2:
                            continue
                        turn = _turn_between(inner, edge, forward[1])
                        if turn > MAX_MERGE_TURN:
                            continue
                        # Общий разворот ленты. На каждом стыке поворот мал,
                        # но несколько коротких кусков в конце проспекта
                        # сворачивали ленту на 180°: обе проезжие Беруни
                        # склеились в одну петлю из 57 кусков (05.10.2026), и
                        # пары встречных лент — разделительной, сужения —
                        # у проспекта не стало. Направление нового куска
                        # сверяется с направлением первого.
                        piece_heading = (_heading(edge, forward[-1]) if at_tail
                                         else _heading(forward[-1], edge))
                        if _angle_between(piece_heading, heading) > MAX_CHAIN_SWING:
                            continue
                        if best_turn is None or turn < best_turn:
                            best, best_turn, best_line = other, turn, forward
                    if best is None:
                        continue
                    if at_tail:
                        points.extend(best_line[1:])
                    else:
                        points = list(reversed(best_line))[:-1] + points
                    used[best] = True
                    chain.append(pieces[best])
                    grew = True
            width = street_width(chain, explicit_widths=explicit_widths)
            streets.append(((key[0], first[1], points, key[1],
                             round(width, 1),
                             any(p[1] & FLAG_LANES_TAGGED for p in chain)),
                            chain))
    return fit_carriageways(streets)


# Встречные ленты проспекта обязаны оставлять между кромками разделительную.
#
# Ширину ленты мы чаще всего УГАДЫВАЕМ по классу (полосы тегом — у 1,4 %
# дорог страны), и у проспекта две угаданные ленты по 10–14 м накрывали
# расстояние между своими осями: вместо двух проезжих с разделительной на
# карте была одна сплошная серая лента (Навои × Рашидов, 27.09.2026). Оси в
# OSM рисуют по середине проезжих, и расстояние между ними — измерение, а
# ширина по классу — догадка; при споре правее измерение.
CARRIAGEWAY_MIN_GAP_METERS = 1.5
CARRIAGEWAY_GAP_QUANTILE = 10         # 10-й процентиль: узкие места, но не выбросы
CARRIAGEWAY_MIN_WIDTH_METERS = 3.5
CARRIAGEWAY_MIN_SAMPLES = 3


def carriageway_gap(one, other):
    """Расстояние между осями встречных лент — 10-й процентиль по шагам, или None.

    Не медиана: улица собирается в одну ленту на километры, и зазор вдоль неё
    гуляет (Навои — 15 м у Абая и 30+ м дальше). По медиане лента не сужалась
    там, где оси близко, направления налезали друг на друга, и пунктир двух
    направлений шёл вперемешку (06.10.2026). По 10-му процентилю лента
    подгоняется под типичное узкое место; на широких участках разделительная
    просто шире.
    """
    gaps = []
    for spot, _segment in _walk(one, MEDIAN_STEP_METERS):
        near, gap, _along = _nearest_along(spot, other)
        if near is not None and 2.0 <= gap <= MEDIAN_MAX_METERS:
            gaps.append(gap)
    if len(gaps) < CARRIAGEWAY_MIN_SAMPLES:
        return None
    gaps.sort()
    return gaps[len(gaps) // CARRIAGEWAY_GAP_QUANTILE]


def fit_carriageways(streets):
    """Сузить встречные ленты одной улицы так, чтобы разделительная была видна."""
    groups = {}
    # Противоположные дуги большого кольца — не две проезжие одной улицы: у
    # Сапёрной кольцо в 3 полосы сужалось до 5 м по сходу дуг у примыканий.
    big = big_ring_roads([piece for _street, chain in streets for piece in chain])
    for index, (street, chain) in enumerate(streets):
        ring = sum(polyline_meters(piece[2]) for piece in chain if id(piece) in big)
        if ring and ring >= 0.5 * sum(polyline_meters(piece[2]) for piece in chain):
            continue
        if street[3] and street[1] & FLAG_ONEWAY and len(street[2]) >= 2:
            groups.setdefault((street[0], street[3]), []).append(index)
    caps = {}
    for key in sorted(groups):
        members = groups[key]
        for i in range(len(members)):
            for j in range(i + 1, len(members)):
                a, b = streets[members[i]][0], streets[members[j]][0]
                if not _near_boxes(a[2], b[2], MEDIAN_MAX_METERS):
                    continue
                if not _opposite(a[2], b[2]):
                    continue
                gap = carriageway_gap(a[2], b[2])
                if gap is None:
                    continue
                room = gap - CARRIAGEWAY_MIN_GAP_METERS
                need = (a[4] + b[4]) / 2.0
                if need <= room or need <= 0:
                    continue
                factor = max(room, 0.0) / need
                for member, street in ((members[i], a), (members[j], b)):
                    fitted = max(CARRIAGEWAY_MIN_WIDTH_METERS, street[4] * factor)
                    caps[member] = min(caps.get(member, street[4]), fitted)
    if not caps:
        return streets
    out = []
    for index, (street, chain) in enumerate(streets):
        if index in caps:
            street = street[:4] + (round(caps[index], 1),) + street[5:]
        out.append((street, chain))
    return out


# Почему ширина считается ПО ЛЕНТЕ, а не по улице целиком.
#
# Первым решением было «одна ширина на всю улицу с этим именем»: замер
# показывал, что у 44 улиц из 74 в кадре по две-три разные ширины, и это
# читалось как «несколько дорог склеили». Оказалось — читалось неверно.
#
# Данные по «Amir Temur shoh ko'chasi»: 67 кусков КЛАССА 3 (проспект, 3–5
# полос) и 30 кусков КЛАССА 4 (дублёр с тем же именем, 2–3 полосы). Дублёр
# действительно уже проспекта, а сам проспект действительно шире у
# перекрёстков — там добавляются полосы поворота. Разная ширина здесь ПРАВДА.
#
# Сведение их к одной ширине было бы враньём в сторону красивой картинки:
# дублёр стал бы проспектом, а трёхполосный участок — пятиполосным. Поэтому
# ширина одна на непрерывную ленту — там, где улица физически одна и та же, —
# и разная между лентами, где она разная в жизни.
#
# Настоящей причиной «сосисок» был не разброс ширин между улицами, а СТУПЕНЬ
# ВНУТРИ одной непрерывной ленты: пятнадцать кусков подряд рисовались каждый
# своей шириной. Это склейка и чинит.


# Ближе этого две вершины — одна и та же: шаг координат в тайле 1e-5°, это
# чуть больше метра, и после генерализации сошедшиеся концы отличаются в
# последнем знаке.
SPOT_EPSILON = 1.5e-5


def _turn_between(before, node, after):
    """Насколько лента поворачивает в узле, градусы. 0 — идёт прямо."""
    scale = math.cos(math.radians(node[1]))
    ax, ay = (node[0] - before[0]) * scale, node[1] - before[1]
    bx, by = (after[0] - node[0]) * scale, after[1] - node[1]
    if (ax == 0 and ay == 0) or (bx == 0 and by == 0):
        return 0.0
    angle = math.degrees(math.atan2(ax * by - ay * bx, ax * bx + ay * by))
    return abs(angle)


def _spot_bucket(point):
    return (int(point[0] // SPOT_EPSILON), int(point[1] // SPOT_EPSILON))


def _near_spot(index, point):
    """Куски, кончающиеся рядом с точкой. Соседние клетки обходим тоже: две
    точки ближе эпсилона могут лечь в разные, и половина стыков потерялась бы.

    Порядок устойчив — от него зависит sha256 тайлов.
    """
    x, y = _spot_bucket(point)
    found = set()
    for dx in (-1, 0, 1):
        for dy in (-1, 0, 1):
            found.update(index.get((x + dx, y + dy), ()))
    return sorted(found)


def _same_spot(one, other):
    return (abs(one[0] - other[0]) < SPOT_EPSILON
            and abs(one[1] - other[1]) < SPOT_EPSILON)


def sort_key(road):
    """Устойчивый порядок. Не ради красоты: недетерминированная сборка меняет
    sha256 ВСЕХ тайлов каждую неделю, и каждый телефон перекачивает свои
    девять штук на ровном месте — при том что в дорогах не изменилось ничего.
    """
    code, flags, points = road[0], road[1], road[2]
    name = road[3] if len(road) > 3 else ""
    return (code, flags, round(points[0][1] * SCALE), round(points[0][0] * SCALE),
            len(points), name)


def generalise(roads, tolerance_deg):
    """Глобальный проход: граф, склейка, отсев обрубков, упрощение.

    Порядок не переставляется, и каждый шаг стоит на предыдущем:

      разрезка   — без неё нет узлов, а значит нет и графа;
      склейка    — работает по узлам, поэтому только после разрезки;
      отсев      — только после склейки: цепочка из пяти двадцатиметровых
                   кусков это стометровая улица, и отсев по длине КУСКА убил
                   бы её целиком;
      упрощение  — последним. Раньше оно стояло ПЕРВЫМ, на сырых ways, и
                   стирало узлы перекрёстков до того, как из них строился
                   граф. Теперь узлы уже стали концами линий, а концы Дуглас—
                   Пекер не трогает по определению.

    Всё глобально: улица не обязана лежать внутри одного тайла.
    """
    solid = drop_stubs(merge_ways(split_at_junctions(roads)), STUB_METERS)
    out = []
    for code, flags, points, name in solid:
        # Петля — до упрощения: Дуглас—Пекер оставляет от дуги одну-две
        # точки, и петля сливается с подходом к ней.
        if flags & FLAG_LINK:
            points = straighten_hairpins(points)
        out.append((code, flags, simplify(points, tolerance_deg), name))
    return out


# Петля разворота в конце съезда: в OSM её рисуют дугой радиусом 3–5 м, а
# полотно шириной 7,5 м на такой дуге выворачивается, и между съездом и
# встречной проезжей остаётся щель фона (Навои у «Театра драмы», 16.12.2026).
# Поворот на HAIRPIN_TURN_DEGREES и больше на пути не длиннее HAIRPIN_PATH_METERS
# (радиус меньше полуширины ленты; дугу разворота радиусом 10 м не трогаем)
# заменяется прямым поперечным отрезком: разрыв разделительной тогда заливает
# правило разворота (RoadIndex.crossing), а островок кончается носом.
HAIRPIN_TURN_DEGREES = 120.0
HAIRPIN_PATH_METERS = 12.0
HAIRPIN_MIN_CHORD_METERS = 1.0
HAIRPIN_START_DEGREES = 15.0


def straighten_hairpins(points):
    """Тугие петли разворота → хорда между точками до и после петли.
    Концы ломаной (узлы сети) не трогаются никогда."""
    if len(points) < 4:
        return points

    def heading(a, b):
        kx = math.cos(math.radians(a[1]))
        return math.degrees(math.atan2((b[0] - a[0]) * kx, b[1] - a[1]))

    def turn_at(i):
        delta = heading(points[i], points[i + 1]) - heading(points[i - 1], points[i])
        return (delta + 180.0) % 360.0 - 180.0

    out = [points[0]]
    i = 1
    last = len(points) - 1
    while i < last:
        best = None
        total, path = 0.0, 0.0
        # Петля начинается там, где ломаная правда сворачивает: окно от почти
        # прямой точки съело бы и длинный подход к петле.
        span = range(i, last) if abs(turn_at(i)) >= HAIRPIN_START_DEGREES else ()
        for e in span:
            if e > i:
                path += meters_between(points[e - 1], points[e])
            if path > HAIRPIN_PATH_METERS:
                break
            total += turn_at(e)
            if abs(total) >= HAIRPIN_TURN_DEGREES:
                best = e
        chord = meters_between(out[-1], points[best + 1]) if best is not None else 0.0
        if best is not None and HAIRPIN_MIN_CHORD_METERS <= chord <= HAIRPIN_PATH_METERS:
            i = best + 1
            continue
        out.append(points[i])
        i += 1
    out.append(points[last])
    return out


# --- Отчёт сборки по правкам панели ----------------------------------------
#
# Правка, которая не легла на карту, раньше пропадала молча: об этом знал
# только лог сборки. Теперь у КАЖДОЙ правки из снимка есть строка отчёта —
# `edits_report.json` рядом с тайлами: {id, version, applied, reason}. Панель
# при приёме кандидата ставит правкам статусы по этому файлу. Причина — одна
# короткая фраза по-русски, её читает модератор.
#
# Правка по умолчанию «легла»; каждое место сборки, которое её теряет, зовёт
# note_edit(..., False, причина). Первая причина остаётся: позднее «легла»
# первую потерю не отменяет.
EDITS_REPORT_FILE = "edits_report.json"
EDITS_REPORT = {}
# Виды, которые сборка умеет: всё остальное в снимке — устаревший или чужой вид.
KNOWN_EDIT_KINDS = frozenset({
    "lanes", "turn_lanes", "u_turn", "geometry", "point", "remove", "lock", "name",
    "area", "point_hide", "road_attrs", "lane_layout", "hide_generated", "area_hide",
    "address", "venue", "street_alias"})


def report_start(edits):
    """Начать отчёт нового прогона: по строке на каждую правку снимка."""
    EDITS_REPORT.clear()
    for edit in edits:
        row = [edit, True, ""]
        if edit.get("kind") not in KNOWN_EDIT_KINDS:
            row[1], row[2] = False, "сборка не знает такого вида правки"
        EDITS_REPORT[id(edit)] = row


def note_edit(edit, applied, reason=""):
    """Записать исход правки. Потеря фиксируется один раз — первая причина."""
    row = EDITS_REPORT.get(id(edit))
    if row is None or applied or not row[1]:
        return
    row[1], row[2] = False, reason


def edits_report():
    """Отчёт → [{id, version, applied, reason}], порядок по id."""
    out = [{"id": edit.get("id"), "version": edit.get("version"),
            "applied": bool(applied), "reason": "" if applied else reason}
           for edit, applied, reason in EDITS_REPORT.values()]
    out.sort(key=lambda row: (not isinstance(row["id"], int),
                              row["id"] if isinstance(row["id"], int) else 0, str(row["id"])))
    return out


def write_edits_report(target_dir):
    """edits_report.json рядом с тайлами. Пишется всегда, даже пустой: панель
    отличает «правок не было» от «файла нет — сборка старая»."""
    path = os.path.join(target_dir, EDITS_REPORT_FILE)
    with open(path, "w", encoding="utf-8") as handle:
        json.dump(edits_report(), handle, ensure_ascii=False, indent=1, sort_keys=True)
        handle.write("\n")
    return path


def _report_counts():
    rows = edits_report()
    return len(rows), sum(1 for row in rows if not row["applied"])


# --- Правки свойств дороги и разметки полос ---------------------------------
#
# road_attrs и lane_layout задаются копией куска дороги (линия) или точкой на
# ней. Копия снята с тайла, а тайл после generalise другой (куски склеены и
# упрощены), поэтому дорога ищется не по id и не по одной точке, а по
# отпечатку: под правкой лежат те куски, чьи точки в пределах HAND_MATCH_METERS
# от линии и идут вдоль неё.
HAND_MATCH_METERS = 8.0
HAND_MATCH_SHARE = 0.6          # доля линии правки, лежащая на дороге
HAND_ROAD_SHARE = 0.5           # или доля дороги, лежащая под линией правки
HAND_MATCH_TURN = 30.0          # градусов: вдоль, а не поперёк
HAND_MAX_ROADS = 60

# Что из разметки OSM рука стирает целиком, когда задаёт полосы сама.
OSM_LANE_META_KEYS = ("fwd", "bwd", "bus_fwd", "bus_fwd_n", "bus_bwd", "bus_bwd_n",
                      "solid_fwd", "solid_fwd_n", "solid_bwd", "solid_bwd_n", "centre")
TURN_TOKENS = frozenset({"through", "left", "right", "slight_left", "slight_right",
                         "reverse", "merge_to_left", "merge_to_right", "none"})
LINE_WORDS = ("solid", "dashed", "double")
# Радиус, в котором ряд стрелок руки вытесняет стрелки OSM того же подхода.
HAND_ARROW_CLEAR_METERS = 25.0
HAND_ARROW_CLEAR_DEGREES = 45.0

# Состояние текущего прогона: apply_edits пишет, main и сборка читают.
HAND_META = {}          # индекс дороги → разметка полос от руки
HAND_ARROWS = []        # (точка, [коды направлений], азимут) — ряды стрелок руки
HAND_ARROW_CLEAR = []   # (точка, азимут) — где стрелки OSM заменены рукой
RENAMES = []            # {edit, old, new, point} — переименования для поиска


def _road_cells(roads):
    """Дороги по ячейкам сетки точек: поиск рядом с точкой без обхода всей сети."""
    cells = defaultdict(list)
    for index, road in enumerate(roads):
        for key in _cells_of(road[2], POINT_GRID_DEGREES):
            cells[key].append(index)
    return cells


def _near_indexes(cells, spot):
    found = set()
    for key in _neighbourhood(spot, POINT_GRID_DEGREES):
        found.update(cells.get(key, ()))
    return sorted(found)


def reset_hand_state():
    del HAND_GAPS[:]
    HAND_META.clear()
    HAND_LANE_INDEX.clear()
    del HAND_ARROWS[:]
    del HAND_ARROW_CLEAR[:]
    del RENAMES[:]


def _geom_points(edit):
    """Геометрия правки → ([(lon, lat), …], это_точка). Пусто — геометрии нет."""
    geom = edit.get("geom") or []
    if len(geom) >= 2 and not isinstance(geom[0], (list, tuple)):
        try:
            return [(float(geom[0]), float(geom[1]))], True
        except (TypeError, ValueError):
            return [], True
    line = []
    for pair in geom:
        try:
            line.append((float(pair[0]), float(pair[1])))
        except (TypeError, ValueError, IndexError):
            return [], False
    return line, False


def _samples(points, step=10.0, limit=48):
    """Равномерные точки вдоль ломаной (концы включены)."""
    if len(points) < 2:
        return list(points)
    total = polyline_meters(points)
    if total <= 0:
        return [points[0]]
    count = max(2, min(limit, int(total // step) + 1))
    return [_point_along(points, total * k / (count - 1)) for k in range(count)]


def roads_under(line, roads, cells):
    """Дороги, лежащие под линией правки → [(индекс, развёрнута ли против линии)].

    Развёрнута — потому что склейка кусков (merge_ways) могла перевернуть
    двустороннюю дорогу, и «вперёд» правки стало «назад» дороги.
    """
    samples = _samples(line)
    if not samples:
        return []
    near = set()
    for spot in samples:
        for key in _neighbourhood(spot, POINT_GRID_DEGREES):
            near.update(cells.get(key, ()))
    tangents = []
    for i in range(len(samples)):
        before, after = samples[max(i - 1, 0)], samples[min(i + 1, len(samples) - 1)]
        tangents.append(_heading(before, after) if before != after else None)
    found = []
    for index in sorted(near):
        points = roads[index][2]
        if len(points) < 2:
            continue
        aligned = flips = 0
        for spot, tangent in zip(samples, tangents):
            candidate, bearing = _nearest_segment_on(spot, points)
            if meters_between(spot, candidate) > HAND_MATCH_METERS:
                continue
            if tangent is not None:
                diff = _angle_between(bearing, tangent)
                if min(diff, 180.0 - diff) > HAND_MATCH_TURN:
                    continue
                flips += diff > 90.0
            aligned += 1
        if not aligned:
            continue
        road_samples = _samples(points)
        under = sum(1 for spot in road_samples
                    if _point_to_polyline(spot, line) <= HAND_MATCH_METERS)
        if (aligned / len(samples) >= HAND_MATCH_SHARE
                or under / len(road_samples) >= HAND_ROAD_SHARE):
            found.append((index, flips * 2 > aligned))
    return found[:HAND_MAX_ROADS]


def _int_oneway(value):
    """oneway из props → 1 / -1 / 0 или None, если значение не наше."""
    if isinstance(value, bool):
        return 1 if value else 0
    if isinstance(value, (int, float)) and int(value) == value and int(value) in (1, -1, 0):
        return int(value)
    if isinstance(value, str) and value.strip() in ("1", "-1", "0", "yes", "no", "true", "false"):
        return {"1": 1, "-1": -1, "0": 0, "yes": 1, "true": 1, "no": 0, "false": 0}[value.strip()]
    return None


def attrs_problem(props):
    """Что не так со свойствами road_attrs; None — годны."""
    if not isinstance(props, dict):
        return "свойства правки не заданы"
    given = False
    if "cls" in props:
        given = True
        if props["cls"] not in set(CLASS_CODES.values()):
            return "класс дороги не из списка 1–7"
    if "oneway" in props:
        given = True
        if _int_oneway(props["oneway"]) is None:
            return "односторонность: 1, -1 или 0"
    for key in ("bridge", "tunnel"):
        if key in props:
            given = True
            if not isinstance(props[key], (bool, int)) and props[key] is not None:
                return f"{key}: да или нет"
    if "surface" in props:
        given = True
        if props["surface"] not in ("paved", "unpaved"):
            return "покрытие: paved или unpaved"
    if "name" in props:
        given = True
        if not isinstance(props["name"], str):
            return "название — текст"
    return None if given else "в правке нет ни одного свойства дороги"


def _apply_attrs(code, flags, points, name, props, flipped):
    """Свойства road_attrs на одну дорогу → (код, флаги, точки, имя, развернули_ли)."""
    reversed_now = False
    if "cls" in props:
        code = props["cls"]
    if "oneway" in props:
        value = _int_oneway(props["oneway"])
        if value in (1, -1):
            flags |= FLAG_ONEWAY
            # 1 — по линии правки, -1 — против; линия правки — копия куска.
            if (value == 1 and flipped) or (value == -1 and not flipped):
                points = list(reversed(points))
                reversed_now = True
        elif value == 0:
            flags &= ~FLAG_ONEWAY
    for key, flag in (("bridge", FLAG_BRIDGE), ("tunnel", FLAG_TUNNEL)):
        if key in props:
            flags = (flags | flag) if props[key] else (flags & ~flag)
    if "surface" in props:
        flags = (flags | FLAG_UNPAVED) if props["surface"] == "unpaved" else (flags & ~FLAG_UNPAVED)
    if isinstance(props.get("name"), str):
        name = props["name"].strip()
    return code, flags, points, name, reversed_now


def _lane_list(value, label):
    if value is None:
        return []
    if not isinstance(value, list):
        raise ValueError(f"{label}: ожидается список полос")
    lanes = []
    for item in value:
        if not isinstance(item, dict):
            raise ValueError(f"{label}: полоса — не объект")
        turns = item.get("turns") or ""
        if not isinstance(turns, str):
            raise ValueError(f"{label}: направления полосы — текст")
        for token in (t.strip() for t in turns.split(";")):
            if token and token not in TURN_TOKENS:
                raise ValueError(f"неизвестное направление полосы «{token}»")
        line = item.get("line_left") or None
        if line is not None and line not in LINE_WORDS:
            raise ValueError(f"неизвестная линия слева «{line}»")
        lanes.append({"turns": turns, "bus": bool(item.get("bus")), "line": line})
    return lanes


def layout_meta(props, code, oneway, flipped):
    """lane_layout → (разметка, число полос, направления вперёд, назад).

    Разметка — в том же виде, в каком её читает build_mvt от OSM (fwd/bwd,
    bus_*, solid_*, centre): ручная правка идёт тем же путём, что теги, и
    побеждает их, потому что стирает OSM-ключи целиком (merge_hand_meta).
    ValueError с причиной — правка не принимается.
    """
    fwd = _lane_list(props.get("fwd"), "вперёд")
    bwd = _lane_list(props.get("bwd"), "назад")
    if oneway:
        if bwd:
            raise ValueError("у односторонней дороги нет встречных полос")
    else:
        if not fwd or not bwd:
            raise ValueError("у двусторонней дороги полосы нужны в обе стороны")
        if flipped:
            fwd, bwd = bwd, fwd
    total = len(fwd) + len(bwd)
    if total == 0:
        raise ValueError("в правке нет ни одной полосы")
    ceiling = MAX_LANES_BY_CLASS.get(code, 8)
    if total > ceiling:
        raise ValueError(f"у дороги такого класса не бывает больше {ceiling} полос")
    meta = {"hand": True}
    if not oneway:
        meta["fwd"], meta["bwd"] = len(fwd), len(bwd)
    for tag, lanes in (("fwd", fwd), ("bwd", bwd)):
        if not lanes:
            continue
        bus = tuple(i for i, lane in enumerate(lanes) if lane["bus"])
        if bus:
            meta[f"bus_{tag}"], meta[f"bus_{tag}_n"] = bus, len(lanes)
        solid = tuple(i for i, lane in enumerate(lanes)
                      if i >= 1 and lane["line"] in ("solid", "double"))
        if solid:
            meta[f"solid_{tag}"], meta[f"solid_{tag}_n"] = solid, len(lanes)
    if not oneway:
        if "centre" in props:
            centre = props["centre"]
            if centre is None:
                meta["centre"] = "none"
            elif centre in LINE_WORDS:
                meta["centre"] = centre
            else:
                raise ValueError(f"неизвестная осевая «{centre}»")
        else:
            first = [fwd[0]["line"], bwd[0]["line"]]
            if "double" in first or first == ["solid", "solid"]:
                meta["centre"] = "double"
            elif "solid" in first:
                meta["centre"] = "solid"
            elif "dashed" in first:
                meta["centre"] = "dashed"
    if props.get("bus_hours") is not None:
        meta["bus_hours"] = props["bus_hours"]

    def arrows(lanes):
        if not any(lane["turns"] for lane in lanes):
            return None
        return [turn_code(lane["turns"]) for lane in lanes][:MAX_ARROW_LANES]
    return meta, total, arrows(fwd), arrows(bwd)


def _hand_arrow_rows(points, fwd_turns, bwd_turns):
    """Ряды стрелок руки для дороги: вперёд — у её конца, назад — у начала."""
    for turns, line in ((fwd_turns, points), (bwd_turns, list(reversed(points)))):
        if not turns:
            continue
        spot = _step_back(line, ARROW_SETBACK_METERS)
        if spot is None:
            continue
        heading = _approach_heading(line)
        HAND_ARROWS.append((spot, turns, heading))
        HAND_ARROW_CLEAR.append((line[-1], heading))


def drop_replaced_arrows(arrows):
    """Стрелки OSM минус те, что на подходе заменены рядом из lane_layout."""
    if not HAND_ARROW_CLEAR or not arrows:
        return arrows
    kept = []
    for item in arrows:
        spot, heading = item[0], item[2] if len(item) > 2 and item[2] is not None else None
        gone = False
        for at, want in HAND_ARROW_CLEAR:
            if meters_between(spot, at) > HAND_ARROW_CLEAR_METERS:
                continue
            if heading is None or _angle_between(heading, want) <= HAND_ARROW_CLEAR_DEGREES:
                gone = True
                break
        if not gone:
            kept.append(item)
    return kept


def merge_hand_meta(roads, road_meta):
    """Разметка от руки поверх разметки OSM; рука стирает OSM-ключи полос."""
    for index, meta in HAND_META.items():
        if not 0 <= index < len(roads):
            continue
        base = {k: v for k, v in (road_meta.get(id(roads[index])) or {}).items()
                if k not in OSM_LANE_META_KEYS}
        base.update(meta)
        road_meta[id(roads[index])] = base
    return road_meta


def apply_edits(roads, edits, meters=25.0):
    """Наложить правки панели на сеть → (сеть, наложено, промахнулось).

    Запекаем В ТАЙЛЫ, а не возим отдельным файлом. Отдельный edits.json
    пришлось бы качать, разбирать и СЛИВАТЬ С ДОРОГАМИ НА ТЕЛЕФОНЕ — то есть
    вернуть туда работу, которую только что убрали. Запечённая правка не стоит
    телефону ничего: он получает готовый тайл.

    Правка ищет свою дорогу по МЕСТУ, а не по id: id ведёт в OSM и не переживает
    воскресной пересборки — у той же улицы назавтра другой way.

    Промахи возвращаются, а не глотаются: счётчик — в лог, а причина каждой
    потерянной правки — в отчёт (note_edit), который видит модератор.

    Виды: lanes и name — по точке; road_attrs и lane_layout — по копии куска
    дороги (или точке). Порядок применения к одной дороге: свойства → полосы →
    раскладка полос → имя.
    """
    reset_hand_state()
    if not edits:
        return roads, 0, 0
    cells = None

    lanes_by_index = {}
    names_by_index = {}
    attrs_by_index = defaultdict(list)       # индекс → [(свойства, развёрнута)]
    layouts_by_index = {}                    # индекс → (правка, свойства, развёрнута)
    missed = []

    def lose(edit, reason):
        missed.append(edit)
        note_edit(edit, False, reason)

    for edit in edits:
        kind = edit.get("kind")
        if kind not in ("lanes", "name", "road_attrs", "lane_layout"):
            continue
        if cells is None:
            cells = _road_cells(roads)
        props = edit.get("props") or {}
        points, is_point = _geom_points(edit)
        if not points:
            lose(edit, "у правки нет места на карте")
            continue
        if kind == "lanes" and not isinstance(props.get("lanes"), int):
            lose(edit, "число полос не задано")
            continue
        if kind == "name" and not (isinstance(props.get("name"), str) and props["name"].strip()):
            lose(edit, "название пустое")
            continue
        if kind == "road_attrs":
            problem = attrs_problem(props)
            if problem:
                lose(edit, problem)
                continue
        if kind == "lane_layout" and not isinstance(props, dict):
            lose(edit, "раскладка полос не задана")
            continue
        if is_point or len(points) < 2 or kind in ("lanes", "name"):
            origin = points[0] if (is_point or len(points) < 2) else \
                _point_along(points, polyline_meters(points) / 2.0)
            best, best_distance, seen = None, meters, set()
            for key in _neighbourhood(origin, POINT_GRID_DEGREES):
                for index in cells.get(key, ()):
                    if index in seen:
                        continue
                    seen.add(index)
                    distance = meters_between(origin, _nearest_on(origin, roads[index][2]))
                    if distance < best_distance:
                        best, best_distance = index, distance
            if best is None:
                lose(edit, f"дальше {meters:g} м от дороги")
                continue
            hits = [(best, False)]
        else:
            hits = roads_under(points, roads, cells)
            if not hits:
                lose(edit, f"под линией правки нет дороги (дальше {HAND_MATCH_METERS:g} м)")
                continue
        for index, flipped in hits:
            if kind == "lanes":
                # Рука старше автоматики — но не старше физики: потолок класса
                # стоит и здесь. Опечатка модератора не должна залить квартал
                # асфальтом.
                lanes_by_index[index] = clamp_lanes(roads[index][0], props["lanes"])
                HAND_LANE_INDEX.add(index)
            elif kind == "name":
                names_by_index[index] = props["name"].strip()
            elif kind == "road_attrs":
                attrs_by_index[index].append((edit, props, flipped))
            else:
                layouts_by_index[index] = (edit, props, flipped)
        if kind in ("name", "road_attrs") and (kind == "name" or "name" in props):
            title = (props.get("name") or "").strip()
            first = hits[0][0]
            if title and roads[first][3] != title:
                RENAMES.append({"edit": edit, "old": roads[first][3] or "", "new": title,
                                "point": _midpoint(roads[first][2]), "code": roads[first][0]})

    touched = (set(lanes_by_index) | set(names_by_index) | set(attrs_by_index)
               | set(layouts_by_index))
    if not touched:
        return roads, 0, len(missed)
    patched = list(roads)
    for index in sorted(touched):
        code, flags, points, name = patched[index][:4]
        extra = tuple(patched[index][4:])
        turned = False
        for edit, props, flipped in attrs_by_index.get(index, ()):
            code, flags, points, name, flip = _apply_attrs(
                code, flags, points, name, props, flipped ^ turned)
            turned ^= flip
        if index in lanes_by_index:
            # Правка делает дорогу ИЗМЕРЕННОЙ: модератор смотрел на спутник, и в
            # очереди конструктора ей больше делать нечего.
            flags = with_lanes(flags, lanes_by_index[index]) | FLAG_LANES_TAGGED
        if index in layouts_by_index:
            edit, props, flipped = layouts_by_index[index]
            try:
                meta, total, fwd_turns, bwd_turns = layout_meta(
                    props, code, bool(flags & FLAG_ONEWAY), flipped ^ turned)
            except ValueError as problem:
                lose(edit, str(problem))
            else:
                flags = with_lanes(flags, total) | FLAG_LANES_TAGGED
                HAND_META[index] = meta
                HAND_LANE_INDEX.add(index)
                _hand_arrow_rows(points, fwd_turns, bwd_turns)
        if index in names_by_index:
            # Название — единственное, что человек знает лучше OSM всегда: он
            # там был. Поэтому оно перекрывает пришедшее из экстракта, а не
            # дополняет его.
            name = names_by_index[index]
        patched[index] = (code, flags, points, name) + extra
    return patched, len(touched), len(missed)


# --- Скрыть сгенерированное и убрать лишний контур --------------------------
#
# Стоп-линии, зебры-линии и значки светофоров сборка рисует сама — по
# светофорам, переходам, подходам узла; в OSM их как объектов нет. hide_generated
# скрывает такую вещь рядом с точкой (светофор — через hide_points: это тот же
# светофор из точек). area_hide убирает контур OSM, в который попала точка.
PAINT_HIDE_METERS = 12.0
PAINT_HIDES = {"stop_line": [], "crossing": []}   # вид → [[точка, правка, сработала]]
AREA_HIDES = {"island": [], "building": []}       # вид → [[точка, правка, сработала]]
HIDE_PAINT_WORDS = {"stop_line": "стоп-линии", "crossing": "зебры", "light": "светофора"}


def _edit_spot(edit):
    points, is_point = _geom_points(edit)
    return points[0] if points and is_point else None


def prepare_hides(edits):
    """Собрать точки hide_generated (стоп-линия, зебра) и area_hide до тайлов."""
    for rows in list(PAINT_HIDES.values()) + list(AREA_HIDES.values()):
        del rows[:]
    for edit in edits:
        kind = edit.get("kind")
        if kind not in ("hide_generated", "area_hide"):
            continue
        what = (edit.get("props") or {}).get("what")
        allowed = (("stop_line", "crossing", "light") if kind == "hide_generated"
                   else ("island", "building"))
        if what not in allowed:
            note_edit(edit, False, "неизвестно, что скрывать")
            continue
        spot = _edit_spot(edit)
        if spot is None:
            note_edit(edit, False, "у правки нет точки")
            continue
        if what == "light":
            continue            # светофор скрывает hide_points
        (PAINT_HIDES if kind == "hide_generated" else AREA_HIDES)[what].append([spot, edit, False])


def paint_hidden(what, line):
    """Скрыта ли сгенерированная черта: линия рядом с точкой hide_generated."""
    rows = PAINT_HIDES.get(what)
    if not rows or len(line) < 1:
        return False
    hidden = False
    for row in rows:
        spot = row[0]
        near = (_point_to_polyline(spot, line) if len(line) >= 2
                else meters_between(spot, line[0]))
        if near <= PAINT_HIDE_METERS:
            row[2] = True
            hidden = True
    return hidden


def area_hidden(what, ring):
    """Накрывает ли контур точку area_hide."""
    rows = AREA_HIDES.get(what)
    if not rows or len(ring) < 3:
        return False
    hidden = False
    for row in rows:
        if _point_in_ring(row[0], ring):
            row[2] = True
            hidden = True
    return hidden


def finish_hides(paint=True, areas=True):
    """После сборки: правка, ничего не скрывшая, — потерянная."""
    for kind, groups, on in (("рядом нет такой разметки", PAINT_HIDES, paint),
                             ("в этой точке нет такого контура", AREA_HIDES, areas)):
        if not on:
            continue
        for rows in groups.values():
            for _spot, edit, hit in rows:
                if not hit:
                    note_edit(edit, False, kind)


# --- Разворот в разрыве разделительной ---------------------------------------
#
# u_turn: точка на разделительной между двумя встречными проезжими частями.
# allow=true — разрыв: сборка заливает разделительную асфальтом на gap_m вдоль
# дороги (то же, что она делает у разрывов из OSM — через median_stops), ставит
# стрелку разворота в левой полосе перед разрывом и, если указан pocket, рисует
# полосу-карман вдоль разделительной. allow=false — закрыть разрыв OSM на
# картинке (убрать поперечную связку). Старая правка u_turn (props: lanes, без
# allow) — это allow=true с шириной по умолчанию.
UTURN_GAP_DEFAULT = 14.0
UTURN_GAP_MIN = 8.0
UTURN_GAP_MAX = 40.0
UTURN_FIND_METERS = 30.0         # дальше этого от точки проезжих нет
UTURN_ARROW_AHEAD_METERS = 8.0   # стрелка — за столько до начала разрыва
UTURN_POCKET_LENGTH = 45.0
UTURN_POCKET_WIDTH = 3.0
UTURN_POCKET_TAPER = 10.0
UTURN_GAP_SLACK = 0.5            # запас радиуса на дрожь осей, м
UTURN_CLOSE_END_METERS = 4.0     # концы связки лежат на проезжих не дальше этого
HAND_GAPS = []                   # [(центр, радиус)] — разрывы, которые рисуем


def uturn_props(edit):
    """(allow, gap_m, pocket) правки; старые правки — allow=true."""
    props = edit.get("props") or {}
    allow = props.get("allow")
    allow = True if allow is None else bool(allow)
    try:
        gap = float(props.get("gap_m", UTURN_GAP_DEFAULT))
    except (TypeError, ValueError):
        gap = UTURN_GAP_DEFAULT
    gap = max(UTURN_GAP_MIN, min(UTURN_GAP_MAX, gap))
    return allow, gap, bool(props.get("pocket"))


def _along(points, point):
    """Путь вдоль ломаной до ближайшей к `point` её точки, метры."""
    best, best_along, travelled = float("inf"), 0.0, 0.0
    for before, after in zip(points, points[1:]):
        piece = meters_between(before, after)
        if piece > 0:
            near, _bearing_here = _nearest_segment_on(point, [before, after])
            distance = meters_between(point, near)
            if distance < best:
                best, best_along = distance, travelled + meters_between(before, near)
        travelled += piece
    return best_along


def _sub_polyline(points, start, end, step=4.0):
    """Кусок ломаной между путями start и end (метры от начала), с шагом."""
    total = polyline_meters(points)
    start, end = max(0.0, start), min(total, end)
    if end - start < 1.0:
        return []
    count = max(2, int((end - start) // step) + 1)
    return [_point_along(points, start + (end - start) * k / (count - 1)) for k in range(count)]


def carriageway_pair(roads, spot, cells=None):
    """Две встречные односторонние проезжие вокруг точки на разделительной →
    (индекс A, точка на A, азимут A, индекс B, точка на B) или None.

    A — та, что ближе; B идёт ей навстречу и лежит по другую сторону точки.
    `cells` — сетка дорог (_road_cells): без неё обходится вся сеть.
    """
    cells_found = []
    for index in (_near_indexes(cells, spot) if cells is not None else range(len(roads))):
        road = roads[index]
        code, flags, points = road[0], road[1], road[2]
        if code > SURFACE_MAX_CLASS or not flags & FLAG_ONEWAY or len(points) < 2:
            continue
        if flags & (FLAG_BRIDGE | FLAG_TUNNEL):
            continue
        near, bearing = _nearest_segment_on(spot, points)
        distance = meters_between(spot, near)
        if distance <= UTURN_FIND_METERS:
            cells_found.append((distance, index, near, bearing))
    cells_found.sort()
    best = None
    for da, ia, qa, ba in cells_found:
        for db, ib, qb, bb in cells_found:
            if ib == ia or _angle_between(ba, bb) < 150.0:
                continue
            across = meters_between(qa, qb)
            if not MEDIAN_MIN_METERS <= across <= MEDIAN_MAX_METERS:
                continue
            scale = math.cos(math.radians(spot[1])) or 1.0
            ax, ay = (qa[0] - spot[0]) * scale, qa[1] - spot[1]
            bx, by = (qb[0] - spot[0]) * scale, qb[1] - spot[1]
            if ax * bx + ay * by >= 0:
                continue        # обе по одну сторону от точки
            score = da + db
            if best is None or score < best[0]:
                best = (score, ia, qa, ba, ib, qb)
    if best is None:
        return None
    _score, ia, qa, ba, ib, qb = best
    return ia, qa, ba, ib, qb


def closed_crossovers(raw, edits):
    """allow=false: поперечные связки OSM у точки → синтетические «убрать».

    Связка — короткая дорога между двумя встречными проезжими: оба её конца на
    разных проезжих, середина рядом с точкой. Убираем её до generalise, и
    разделительная идёт сплошной.
    """
    out = []
    cells = None
    for edit in edits:
        if edit.get("kind") != "u_turn":
            continue
        allow, _gap, _pocket = uturn_props(edit)
        if allow:
            continue
        spot = _edit_spot(edit)
        if spot is None:
            note_edit(edit, False, "у правки нет точки")
            continue
        if cells is None:
            cells = _road_cells(raw)
        pair = carriageway_pair(raw, spot, cells)
        if pair is None:
            note_edit(edit, False, "рядом нет двух встречных проезжих частей")
            continue
        ia, _qa, _ba, ib, _qb = pair
        one, other = raw[ia][2], raw[ib][2]
        for index in _near_indexes(cells, spot):
            road = raw[index]
            points = road[2]
            if index in (ia, ib) or len(points) < 2:
                continue
            if polyline_meters(points) > MEDIAN_CROSSOVER_MAX_METERS:
                continue
            if meters_between(spot, _midpoint(points)) > UTURN_FIND_METERS:
                continue
            ends = (points[0], points[-1])
            on_one = [_point_to_polyline(e, one) <= UTURN_CLOSE_END_METERS for e in ends]
            on_other = [_point_to_polyline(e, other) <= UTURN_CLOSE_END_METERS for e in ends]
            if (on_one[0] and on_other[1]) or (on_one[1] and on_other[0]):
                out.append({"kind": "remove", "geom": [list(p) for p in points],
                            "synthetic": True, "props": {}})
    return out


def _offset_line(points, meters):
    """Ломаная, сдвинутая влево по ходу на `meters` (вправо — отрицательные)."""
    out = []
    for i, point in enumerate(points):
        before, after = points[max(i - 1, 0)], points[min(i + 1, len(points) - 1)]
        heading = math.radians(_heading(before, after))
        left = (-math.cos(heading), math.sin(heading))        # (восток, север)
        lat_scale = LAT_METERS
        lon_scale = LAT_METERS * (math.cos(math.radians(point[1])) or 1.0)
        out.append((point[0] + left[0] * meters / lon_scale,
                    point[1] + left[1] * meters / lat_scale))
    return out


def prepare_uturns(roads, edits):
    """allow=true: разрыв, стрелка, карман → [дороги-карманы] (добавить в сеть).

    Работает по итоговой сети (после generalise), потому что разрыв и карман
    привязаны к геометрии, которая поедет на телефон.
    """
    del HAND_GAPS[:]
    pockets = []
    cells = None
    for edit in edits:
        if edit.get("kind") != "u_turn":
            continue
        allow, gap, pocket = uturn_props(edit)
        if not allow:
            continue
        spot = _edit_spot(edit)
        if spot is None:
            note_edit(edit, False, "у правки нет точки")
            continue
        if cells is None:
            cells = _road_cells(roads)
        pair = carriageway_pair(roads, spot, cells)
        if pair is None:
            note_edit(edit, False, "рядом нет двух встречных проезжих частей")
            continue
        ia, qa, bearing_a, _ib, qb = pair
        centre = ((qa[0] + qb[0]) / 2.0, (qa[1] + qb[1]) / 2.0)
        across = meters_between(qa, qb)
        # Оба края разрыва ловятся одним узлом: нужен радиус, в котором лежат
        # и точка на A, и точка на B на краю разрыва (+ запас на упрощение).
        radius = math.hypot(across / 2.0, gap / 2.0) + UTURN_GAP_SLACK
        HAND_GAPS.append((centre, radius))
        code, flags, points = roads[ia][0], roads[ia][1], roads[ia][2]
        lanes = max(1, min(lanes_of(flags) or 1, MAX_ARROW_LANES))
        reach = max(0.0, gap / 2.0 + UTURN_ARROW_AHEAD_METERS - ARROW_SETBACK_METERS)
        here = _along(points, qa)
        arrow_spot = _point_along(points, max(0.0, here - reach))
        HAND_ARROWS.append((arrow_spot, [TURN_UTURN] + [TURN_NONE] * (lanes - 1), bearing_a))
        if pocket:
            half = road_width_meters(code, lanes_of(flags)) / 2.0
            tail = here - (gap / 2.0 + 2.0)
            run = _sub_polyline(points, tail - UTURN_POCKET_LENGTH, tail)
            if len(run) >= 4:
                offset = half + UTURN_POCKET_WIDTH / 2.0 + 0.4
                body = _offset_line(run, offset)
                # Съезд с проезжей и заезд в карман — клином: начало на оси, потом
                # на полный отступ за UTURN_POCKET_TAPER метров.
                taper = max(1, min(len(body) - 2, int(UTURN_POCKET_TAPER // 4)))
                shaped = [run[0]]
                for k in range(1, taper + 1):
                    share = k / (taper + 1)
                    shaped.append((run[k][0] + (body[k][0] - run[k][0]) * share,
                                   run[k][1] + (body[k][1] - run[k][1]) * share))
                shaped += body[taper + 1:]
                link_flags = (FLAG_LINK | FLAG_ONEWAY | FLAG_HAND_DRAWN | FLAG_LANES_TAGGED
                              | (1 << FLAG_LANES_SHIFT))
                pockets.append((SURFACE_MAX_CLASS, link_flags, shaped, ""))
    return pockets



# Карман в разделительной (владелец, 16.12.2026: «смотри, там кармашек для
# разворота», как у OSM и Яндекса). В OSM съезд разворота часто нарисован
# диагональю через всю разделительную — с одной проезжей на встречную.
# Лентой реальной ширины такая диагональ ложилась внахлёст на обе проезжие,
# и карман не читался. Здесь съезд
# прижимается к своей проезжей сразу за её кромкой (въезд клином), а в конце
# заходит на встречную дугой разворота; концы остаются в своих узлах.
POCKET_SHAPE_MIN_METERS = 25.0
POCKET_SHAPE_MAX_METERS = 400.0
POCKET_SHAPE_STEP_METERS = 4.0
POCKET_SHAPE_TAPER_METERS = 15.0
POCKET_SHAPE_SNAP_METERS = 1.5
POCKET_SHAPE_TURN_MIN_METERS = 3.0
POCKET_SHAPE_KERB_METERS = 0.3
# Карман разворота отделён от своей проезжей бордюром этой ширины (у Яндекса
# это нижний брусок у театра на Навои): без него карман сливался с проезжей.
POCKET_SHAPE_BAR_METERS = 1.6
POCKET_SHAPE_OVERLAP_METERS = 0.6
POCKET_KERBS = []   # [[точка, …]] бордюры карманов разворота → build_closing
POCKET_ARROW_BACK_METERS = 12.0   # стрелка разворота — за столько до начала дуги


def _carriageways_at(roads, cells, point, skip):
    """[(дорога, ближайшая точка, азимут)] односторонних не-съездов через точку."""
    out = []
    for index in _near_indexes(cells, point):
        road = roads[index]
        if index == skip or not road[1] & FLAG_ONEWAY or road[1] & (FLAG_LINK | FLAG_BRIDGE | FLAG_TUNNEL):
            continue
        if len(road) < 4 or not road[3] or road[0] > SURFACE_MAX_CLASS:
            continue
        near, bearing = _nearest_segment_on(point, road[2])
        if meters_between(point, near) <= POCKET_SHAPE_SNAP_METERS:
            out.append((road, near, bearing))
    return out


def _street_line_near(roads, cells, name, bearing, point, widths=None):
    """Ближайшая к точке проезжая с этим именем и почти этим азимутом:
    (точка, азимут, ширина) или None. `widths` — id(кусок) → итоговая ширина."""
    best = None
    for index in _near_indexes(cells, point):
        road = roads[index]
        if len(road) < 4 or road[3] != name or road[1] & FLAG_LINK or not road[1] & FLAG_ONEWAY:
            continue
        near, here = _nearest_segment_on(point, road[2])
        if _angle_between(here, bearing) > 30.0:
            continue
        distance = meters_between(point, near)
        if best is None or distance < best[0]:
            width = ((widths or {}).get(id(road)) or RULE_WIDTHS.get(id(road))
                     or road_width_meters(road[0], lanes_of(road[1])))
            best = (distance, near, here, width)
    return None if best is None else best[1:]


def _step_toward(point, bearing, meters):
    """Точка, сдвинутая на `meters` по азимуту (градусы от севера по часовой)."""
    rad = math.radians(bearing)
    return (point[0] + math.sin(rad) * meters / (LAT_METERS * (math.cos(math.radians(point[1])) or 1.0)),
            point[1] + math.cos(rad) * meters / LAT_METERS)


def _cubic(p0, p1, p2, p3, steps=8):
    out = []
    for k in range(1, steps + 1):
        t = k / steps
        a, b, c, d = (1 - t) ** 3, 3 * (1 - t) ** 2 * t, 3 * (1 - t) * t * t, t ** 3
        out.append((a * p0[0] + b * p1[0] + c * p2[0] + d * p3[0],
                    a * p0[1] + b * p1[1] + c * p2[1] + d * p3[1]))
    return out


def shape_median_pockets(roads, explicit_widths=None):
    """Съезды разворота в разделительной → карманы вдоль своей проезжей. Возвращает
    (дороги, число карманов, [(id старой дороги, новая дорога)])."""
    del POCKET_KERBS[:]
    cells = _road_cells(roads)
    # Ширины — итоговые, после подгонки встречных лент (fit_carriageways):
    # по ширине «по полосам» карман уезжал от своей проезжей на метр.
    widths = {id(piece): street[4]
              for street, chain in street_chains(roads, explicit_widths=explicit_widths)
              for piece in chain}
    out = list(roads)
    renamed = []
    dropped = set()
    shaped = 0

    def is_link(road):
        return (road[1] & FLAG_LINK and road[1] & FLAG_ONEWAY and len(road[2]) >= 2
                and not road[1] & (FLAG_BRIDGE | FLAG_TUNNEL | FLAG_HAND_DRAWN))

    starts = defaultdict(list)
    for index, road in enumerate(roads):
        if is_link(road):
            starts[(round(road[2][0][0], 7), round(road[2][0][1], 7))].append(index)
    for index, road in enumerate(roads):
        if not is_link(road) or index in dropped:
            continue
        code, flags = road[0], road[1]
        start = road[2][0]
        sources = _carriageways_at(roads, cells, start, index)
        names = {(t[0][3]) for t in sources}
        if len(names) != 1:
            continue
        source, _foot, source_bearing = sources[0]
        name = source[3]
        # Съезд в OSM бывает разрезан на куски посреди разделительной: идём по
        # кускам, пока конец не ляжет на проезжую или ветка не раздвоится.
        chain, points = [index], list(road[2])
        while len(chain) < 6 and not _carriageways_at(roads, cells, points[-1], -1):
            following = [k for k in starts.get((round(points[-1][0], 7), round(points[-1][1], 7)), ())
                         if k not in chain]
            if len(following) != 1:
                break
            chain.append(following[0])
            points += roads[following[0]][2][1:]
        length = polyline_meters(points)
        if not POCKET_SHAPE_MIN_METERS <= length <= POCKET_SHAPE_MAX_METERS:
            continue
        end = points[-1]
        # Только карман разворота — конец на встречной: у кармана поворота к
        # перекрёстку на исходной линии стоят стрелки полос, его не двигаем.
        if not any(t[0][3] == name and _angle_between(t[2], source_bearing) >= 150.0
                   for t in _carriageways_at(roads, cells, end, index)):
            continue
        middle = _point_along(points, length / 2.0)
        mid_source = _street_line_near(roads, cells, name, source_bearing, middle, widths)
        mid_other = _street_line_near(roads, cells, name, (source_bearing + 180.0) % 360.0, middle, widths)
        if mid_source is None or mid_other is None:
            continue
        across = meters_between(mid_source[0], mid_other[0])
        if not MEDIAN_MIN_METERS <= across <= MEDIAN_MAX_METERS:
            continue
        # Съезд обязан лежать между проезжими: дальше от каждой, чем ширина
        # между ними, он уже не в разделительной.
        if (meters_between(middle, mid_source[0]) > across or meters_between(middle, mid_other[0]) > across):
            continue
        # Сторона кармана — к встречной.
        side_bearing = _heading(mid_source[0], mid_other[0])
        # Карман разворота — одна полоса, как в жизни и у Яндекса: «2» из OSM
        # лентой в 7,5 м съедали всю разделительную.
        flags = (flags & ~FLAG_LANES_MASK) | FLAG_LANES_TAGGED | (1 << FLAG_LANES_SHIFT)
        half_link = road_width_meters(code, lanes_of(flags)) / 2.0
        foot_end = _street_line_near(roads, cells, name, source_bearing, end, widths)
        if foot_end is None:
            continue
        gap = meters_between(end, foot_end[0])
        steps = max(2, int(length / POCKET_SHAPE_STEP_METERS))
        samples = [_point_along(points, length * k / steps) for k in range(steps + 1)]
        body = []
        for k, spot in enumerate(samples):
            along = length * k / steps
            foot = _street_line_near(roads, cells, name, source_bearing, spot, widths)
            if foot is None:
                body = None
                break
            bar = POCKET_SHAPE_BAR_METERS
            offset = foot[2] / 2.0 + bar + half_link + POCKET_SHAPE_KERB_METERS
            # Не помещается — карман наезжает на встречную ленту наверняка, а
            # не встаёт впритык: в щели в сантиметры видны кромки обеих лент.
            other = _street_line_near(roads, cells, name, (source_bearing + 180.0) % 360.0, spot, widths)
            if other is not None:
                room = meters_between(foot[0], other[0]) - other[2] / 2.0 - half_link
                if offset > room - POCKET_SHAPE_OVERLAP_METERS:
                    offset = min(offset, room + POCKET_SHAPE_OVERLAP_METERS)
            share = min(1.0, along / POCKET_SHAPE_TAPER_METERS)
            here_side = (foot[1] + 90.0) % 360.0
            if _angle_between(here_side, side_bearing) > 90.0:
                here_side = (foot[1] - 90.0) % 360.0
            body.append((along, _step_toward(foot[0], here_side, offset * share), foot[1], offset,
                         _step_toward(foot[0], here_side, foot[2] / 2.0 + bar / 2.0) if share >= 1.0 else None))
        if not body:
            continue
        radius = max(POCKET_SHAPE_TURN_MIN_METERS, (gap - body[-1][3]) / 2.0)
        kept = [b for b in body if b[0] <= length - radius * 1.2]
        if len(kept) < 2:
            continue
        last = kept[-1]
        reach = radius * 1.33
        tail = _cubic(last[1], _step_toward(last[1], last[2], reach), _step_toward(end, last[2], reach), end)
        new_points = [start] + [b[1] for b in kept[1:]] + tail
        kerb = [b[4] for b in kept if b[4] is not None]
        if len(kerb) >= 2:
            POCKET_KERBS.append(kerb)
        # Стрелка разворота в кармане, как у Яндекса: по ней карман и читается.
        ahead = [b for b in kept if b[0] <= last[0] - POCKET_ARROW_BACK_METERS] or kept
        HAND_ARROWS.append((ahead[-1][1], [TURN_UTURN], ahead[-1][2]))
        out[index] = (code, flags, new_points) + tuple(road[3:])
        renamed.append((id(road), out[index]))
        dropped.update(chain[1:])
        shaped += 1
    return [road for k, road in enumerate(out) if k not in dropped], shaped, renamed

# --- Адреса и места из правок панели ----------------------------------------
#
# address, venue и street_alias — правки поиска, а не тайлов: они попадают в
# файлы клеток `a` (адреса), `v` (места), `u` (улицы) и справочник страны. Всё
# это идёт тем же путём, что данные из OSM: телефон не знает, откуда взялась
# запись.

# Своя запись адреса вытесняет адрес OSM того же дома: ближайшую строку OSM в
# этом радиусе. Середина рамки дома и точка модератора на нём — в пределах
# нескольких метров, поэтому радиус небольшой: соседний дом вытеснять нельзя.
ADDRESS_REPLACE_METERS = 15.0
ADDRESS_MAX_STREET_CHARS = 80
ADDRESS_MAX_NUMBER_CHARS = 20
# Точка входа дальше этого от дома — ошибка, а не вход.
ENTRANCE_MAX_METERS = 150.0

VENUE_EDIT_OPS = ("add", "move", "rename", "remove", "kind")
VENUE_EDIT_KINDS = frozenset(range(1, 24))
# Отпечаток места (ref) находит запись по виду и месту: ref стоит от точки,
# которую видели панель или телефон, а выгрузка с тех пор могла сдвинуть её.
VENUE_REF_METERS = 40.0
VENUES_WITHOUT_NAME = frozenset({2})      # парковки чаще всего безымянны


def venue_ref(code, lat, lon):
    """Отпечаток места: «вид:широта:долгота» целыми 1e-5° — ровно те числа,
    что лежат в файле `v` клетки ([код, имя, lat, lon]). Панель и приложение
    считают его так же: round(lat * 1e5), round(lon * 1e5)."""
    return f"{int(code)}:{round(lat * SCALE)}:{round(lon * SCALE)}"


def parse_venue_ref(ref):
    """«вид:lat:lon» → (вид, lon, lat) в градусах или None."""
    try:
        code, lat, lon = str(ref).split(":")
        return int(code), int(lon) / SCALE, int(lat) / SCALE
    except (TypeError, ValueError):
        return None


def _entrance_of(value, house):
    """entrance из props → (lon, lat) или None. Порядок осей не угадываем по
    контракту ([lat, lon]), но страна лежит в 37–46° с.ш. и 55–74° в.д., и
    перепутанные оси узнаются сразу."""
    if not (isinstance(value, (list, tuple)) and len(value) == 2):
        return None
    try:
        one, two = float(value[0]), float(value[1])
    except (TypeError, ValueError):
        return None
    lat, lon = (one, two) if abs(one) <= abs(two) else (two, one)
    if not (-90 <= lat <= 90 and -180 <= lon <= 180):
        return None
    if meters_between((lon, lat), house) > ENTRANCE_MAX_METERS:
        return None
    return (lon, lat)


def apply_address_edits(rows, edits):
    """Адреса OSM + правки `address` → строки (улица, номер, lon, lat[, вход]).

    Правка ставит адрес дому в точке (street, number, entrance): строка OSM того
    же дома (ближайшая в ADDRESS_REPLACE_METERS) заменяется, а не дублируется.
    Дом нарисованный руками (area с адресом) приходит в `rows` уже готовой строкой.
    """
    mine = [edit for edit in edits if edit.get("kind") == "address"]
    if not mine:
        return rows
    out = list(rows)
    grid = defaultdict(list)
    for index, row in enumerate(out):
        grid[(int(row[3] / 0.0005), int(row[2] / 0.0005))].append(index)
    gone = set()
    for edit in mine:
        props = edit.get("props") or {}
        street = str(props.get("street") or "").strip()
        number = str(props.get("number") or "").strip()
        spot = _edit_spot(edit)
        if spot is None:
            note_edit(edit, False, "у правки нет точки на доме")
            continue
        if not street:
            note_edit(edit, False, "улица не указана")
            continue
        if not number:
            note_edit(edit, False, "номер дома не указан")
            continue
        if len(street) > ADDRESS_MAX_STREET_CHARS or len(number) > ADDRESS_MAX_NUMBER_CHARS:
            note_edit(edit, False, "улица или номер слишком длинные")
            continue
        entrance = None
        if props.get("entrance") is not None:
            entrance = _entrance_of(props["entrance"], spot)
            if entrance is None:
                note_edit(edit, False, f"точка входа дальше {ENTRANCE_MAX_METERS:g} м от дома или не координата")
                continue
        best, best_distance = None, ADDRESS_REPLACE_METERS
        gy, gx = int(spot[1] / 0.0005), int(spot[0] / 0.0005)
        for dy in (-1, 0, 1):
            for dx in (-1, 0, 1):
                for index in grid.get((gy + dy, gx + dx), ()):
                    if index in gone:
                        continue
                    distance = meters_between(spot, (out[index][2], out[index][3]))
                    if distance < best_distance:
                        best, best_distance = index, distance
        if best is not None:
            gone.add(best)
        row = (street, number, spot[0], spot[1]) + ((entrance,) if entrance else ())
        out.append(row)
        grid[(gy, gx)].append(len(out) - 1)
    return [row for index, row in enumerate(out) if index not in gone]


def _venue_index(rows):
    grid = defaultdict(list)
    for index, row in enumerate(rows):
        grid[(row[0], int(row[3] / 0.001), int(row[2] / 0.001))].append(index)
    return grid


def _find_by_ref(rows, grid, ref):
    parsed = parse_venue_ref(ref)
    if parsed is None:
        return None, "отпечаток места не разобран (ждём «вид:широта:долгота»)"
    code, lon, lat = parsed
    best, best_distance = None, VENUE_REF_METERS
    gy, gx = int(lat / 0.001), int(lon / 0.001)
    for dy in (-1, 0, 1):
        for dx in (-1, 0, 1):
            for index in grid.get((code, gy + dy, gx + dx), ()):
                row = rows[index]
                if row is None:
                    continue
                distance = meters_between((lon, lat), (row[2], row[3]))
                if distance < best_distance:
                    best, best_distance = index, distance
    if best is None:
        return None, "место с таким отпечатком не найдено — возможно, выгрузка OSM обновилась"
    return best, None


def _clean_names(value):
    if not isinstance(value, list):
        return []
    return [str(item).strip() for item in value if isinstance(item, (str, int)) and str(item).strip()]


def apply_venue_edits(rows, edits, final=True):
    """Места из выгрузки + правки `venue` → (строки, отложенные правки).

    Операции: add — новое место; move — сдвинуть; rename — имя (прежнее уходит в
    «бывш.»); remove — убрать; kind — другой вид. Место находится по ref
    (venue_ref). `final=False` — не «потерял», а «не нашёл здесь»: отложенные
    правки пробуют на другом наборе (например, на местах-населённых пунктах).
    """
    mine = [edit for edit in edits if edit.get("kind") == "venue"]
    if not mine:
        return rows, []
    work = list(rows)
    grid = _venue_index(work)
    pending = []
    for edit in mine:
        props = edit.get("props") or {}
        op = props.get("op")
        if op not in VENUE_EDIT_OPS:
            note_edit(edit, False, "неизвестная операция с местом")
            continue
        kind = props.get("kind")
        if kind is not None and kind not in VENUE_EDIT_KINDS:
            note_edit(edit, False, "вид места — число от 1 до 23")
            continue
        spot = _edit_spot(edit)
        name = props.get("name")
        name = name.strip() if isinstance(name, str) else None
        alts, olds = _clean_names(props.get("alts")), _clean_names(props.get("olds"))
        if op == "add":
            if spot is None:
                note_edit(edit, False, "у правки нет точки")
            elif kind is None:
                note_edit(edit, False, "у нового места нет вида")
            elif not name and kind not in VENUES_WITHOUT_NAME:
                note_edit(edit, False, "у нового места нет названия")
            else:
                alts, olds = search_names.dedup(alts, olds, name or "")
                work.append(search_names.venue_row(kind, name or "", spot[0], spot[1], alts, olds))
                grid[(kind, int(spot[1] / 0.001), int(spot[0] / 0.001))].append(len(work) - 1)
            continue
        index, why = _find_by_ref(work, grid, props.get("ref"))
        if index is None:
            if final or why.startswith("отпечаток места не разобран"):
                note_edit(edit, False, why)
            else:
                pending.append(edit)
            continue
        code, old_name, lon, lat = work[index][:4]
        old_alts = list(work[index][4]) if len(work[index]) > 4 else []
        old_olds = list(work[index][5]) if len(work[index]) > 5 else []
        if op == "remove":
            work[index] = None
            continue
        if op == "move":
            if spot is None:
                note_edit(edit, False, "у правки нет новой точки")
                continue
            lon, lat = spot
        elif op == "kind":
            if kind is None:
                note_edit(edit, False, "новый вид не задан")
                continue
            code = kind
        else:
            if not name:
                note_edit(edit, False, "новое название пустое")
                continue
            if old_name and search_names.fold(old_name) != search_names.fold(name):
                old_olds = old_olds + [old_name]
            old_name = name
        if props.get("alts") is not None:
            old_alts = alts
        if props.get("olds") is not None:
            old_olds = olds
        old_alts, old_olds = search_names.dedup(old_alts, old_olds, old_name)
        work[index] = search_names.venue_row(code, old_name, lon, lat, old_alts, old_olds)
        grid[(code, int(lat / 0.001), int(lon / 0.001))].append(index)
    return [row for row in work if row is not None], pending


def street_edit_rows(edits):
    """street_alias и переименования дорог → строки для search_names.apply_street_edits."""
    rows = []
    for edit in edits:
        if edit.get("kind") != "street_alias":
            continue
        props = edit.get("props") or {}
        street = str(props.get("street") or "").strip()
        alias = str(props.get("alias") or "").strip()
        points, _is_point = _geom_points(edit)
        if not street or not alias:
            note_edit(edit, False, "нужны улица и другое название")
            continue
        if not points:
            note_edit(edit, False, "у правки нет места на улице")
            continue
        point = _midpoint(points) if len(points) >= 2 else points[0]
        rows.append({"edit": edit, "street": street, "alias": alias,
                     "old": bool(props.get("old")), "point": point, "create": False})
    for rename in RENAMES:
        rows.append({"edit": rename["edit"], "street": rename["old"], "alias": rename["new"],
                     "old": False, "point": rename["point"], "create": True,
                     "code": rename.get("code", 6)})
    return rows


def drawn(edits):
    """Нарисованные руками дороги → записи сети, как из OSM.

    ДОБАВЛЯЮТСЯ в сеть, а не накладываются на неё, и делается это ДО
    генерализации: своя дорога должна пройти ту же разрезку на узлах, склейку и
    упрощение, что и всё остальное. Иначе она ляжет поверх сети, а не внутрь
    неё, и узлов на стыках не появится — маршрут по такой дороге не пройдёт, а
    на схеме она будет тупиком рядом с настоящей улицей.

    Отбрасываем молча только то, что нарисовать нельзя вовсе (нет двух точек).
    Всё остальное — дело ворот: они умеют объяснить, а здесь объяснять некому.
    """
    out = []
    for edit in edits:
        if edit.get("kind") != "geometry":
            continue
        line = edit.get("geom") or []
        if len(line) < 2 or not isinstance(line[0], (list, tuple)):
            note_edit(edit, False, "линия короче двух точек")
            continue
        points = []
        for pair in line:
            try:
                points.append((float(pair[0]), float(pair[1])))
            except (TypeError, ValueError, IndexError):
                points = []
                break
        if len(points) < 2:
            note_edit(edit, False, "в линии есть битая точка")
            continue
        # Перерисовка ничего не стирает из знаний о дороге: чего модератор не
        # задал, то остаётся от заменённой линии OSM.
        props = dict(inherited_props(edit), **(edit.get("props") or {}))
        code = props.get("cls")
        if code not in CLASS_CODES.values():
            code = 6
        flags = FLAG_HAND_DRAWN
        if props.get("oneway"):
            flags |= FLAG_ONEWAY
        if props.get("bridge"):
            flags |= FLAG_BRIDGE
        if props.get("tunnel"):
            flags |= FLAG_TUNNEL
        lanes = props.get("lanes")
        if isinstance(lanes, int) and lanes >= 1:
            flags = with_lanes(flags, clamp_lanes(code, lanes)) | FLAG_LANES_TAGGED
        else:
            flags = with_lanes(flags, road_lanes({}, code, bool(flags & FLAG_ONEWAY)))
        out.append((code, flags, points, str(props.get("name") or "")))
    return out


# Насколько близко конец нарисованной дороги должен подойти к чужой оси, чтобы
# считаться примкнувшим. Полтора метра: магнит панели сажает конец НА ось, и
# расхождение может дать только округление координат в тайле (1e-5° ≈ 1.1 м).
GRAFT_METERS = 1.5

# Насколько близко чужая дорога должна лежать к нарисованной, чтобы считаться
# заменённой ею. Восемь метров — половина обычной улицы: ближе этого две линии
# на схеме сливаются в одну толстую, и держать обе бессмысленно.
REPLACE_METERS = 8.0
# И какая её доля должна попасть в эту полосу. Половина, а не вся: у чужой
# дороги может быть хвост за пределами перерисованного куска, и требовать
# совпадения целиком значило бы не заменить почти ничего.
REPLACE_SHARE = 0.5


def graft(roads, hand):
    """Врезать концы нарисованных дорог в чужие линии → новая сеть.

    Без этого нарисованное — декорация. Разрезка на перекрёстках работает по
    общим ВЕРШИНАМ, а конец своей дороги упирается в чужую линию посреди
    отрезка, где вершины нет: узел не образуется, маршрут по такой дороге не
    пройдёт, и на схеме она останется тупиком в полуметре от настоящей улицы.

    Поэтому в чужую линию вставляется вершина ровно там, куда пришёл конец.
    Геометрия от этого не меняется — точка и так лежит на отрезке, — меняется
    только топология, ради которой всё и делается.
    """
    if not hand:
        return roads
    ends = []
    for _, _, points, _ in hand:
        ends.append(points[0])
        ends.append(points[-1])

    out = []
    for road in roads:
        code, flags, points, name = road
        patched = list(points)
        for end in ends:
            best_index, best_distance = None, GRAFT_METERS
            for i in range(1, len(patched)):
                a, b = patched[i - 1], patched[i]
                if meters_between(end, a) <= GRAFT_METERS or \
                        meters_between(end, b) <= GRAFT_METERS:
                    best_index = None
                    break  # вершина уже есть — врезать нечего
                candidate = _nearest_on(end, [a, b])
                distance = meters_between(end, candidate)
                if distance < best_distance:
                    best_index, best_distance = i, distance
            if best_index is not None:
                patched.insert(best_index, end)
        out.append((code, flags, patched, name) if len(patched) != len(points) else road)
    return out


# Какие дороги OSM заменила каждая перерисовка: id(правки) → [дороги]. Нужно,
# чтобы нарисованная заново улица не потеряла имя и число полос заменённой (Д10).
REPLACED_BY = {}


def inherited_props(edit):
    """Свойства заменённой дороги, которых нет в правке: имя, класс, полосы,
    одностороннее, мост, тоннель. Берётся самая длинная заменённая дорога."""
    roads = REPLACED_BY.get(id(edit))
    if not roads:
        return {}
    road = max(roads, key=lambda r: polyline_meters(r[2]))
    code, flags, name = road[0], road[1], (road[3] if len(road) > 3 else "")
    out = {"cls": code}
    if name:
        out["name"] = name
    if flags & FLAG_LANES_TAGGED and lanes_of(flags):
        out["lanes"] = lanes_of(flags)
    for key, flag in (("oneway", FLAG_ONEWAY), ("bridge", FLAG_BRIDGE), ("tunnel", FLAG_TUNNEL)):
        if flags & flag:
            out[key] = True
    return out


def suppress(roads, hand_edits):
    """Убрать чужие дороги, которые перерисовали руками → (сеть, сколько убрано).

    Модератор, поправивший геометрию существующей улицы, ждёт, что на схеме
    останется ОДНА дорога — его. Без этого их будет две: старая из OSM и новая
    поверх неё, в нескольких метрах друг от друга, и водитель увидит на месте
    улицы двойную линию.

    Ищем по МЕСТУ, а не по id: id ведёт в OSM и не переживает воскресной
    пересборки. Заменённой считается дорога, которая больше чем наполовину
    лежит в полосе вокруг нарисованной.
    """
    # Дорогу убирают двумя способами, и оба сводятся к одному действию.
    #
    # «Перерисовал» — своя линия помечена заменой. «Убрал» — своей линии нет
    # вовсе: улицу перекрыли, снесли, застроили, и рисовать ради этого
    # фиктивную дорогу нелепо. У правки «убрать» в геометрии лежит копия той
    # самой чужой линии, снятая в момент щелчка, — по ней и ищем.
    lines = [e for e in hand_edits
             if (e.get("kind") == "geometry"
                 and (e.get("props") or {}).get("replace"))
             or e.get("kind") == "remove"]
    if not lines:
        return roads, 0
    shapes = []
    for edit in lines:
        points = []
        for pair in edit.get("geom") or []:
            try:
                points.append((float(pair[0]), float(pair[1])))
            except (TypeError, ValueError, IndexError):
                points = []
                break
        if len(points) >= 2:
            shapes.append((edit, points))
        else:
            note_edit(edit, False, "линия короче двух точек")
    if not shapes:
        return roads, 0

    kept, dropped = [], 0
    hit = set()
    REPLACED_BY.clear()
    for road in roads:
        points = road[2]
        if not points:
            kept.append(road)
            continue
        replaced = False
        for edit, shape in shapes:
            near = sum(1 for point in points
                       if _point_to_polyline(point, shape) <= REPLACE_METERS)
            if near >= max(2, len(points) * REPLACE_SHARE):
                replaced = True
                hit.add(id(edit))
                REPLACED_BY.setdefault(id(edit), []).append(road)
                break
        if replaced:
            dropped += 1
        else:
            kept.append(road)
    for edit, _shape in shapes:
        # Перерисовка (replace) может лечь на пустое место — это новая дорога;
        # а «убрать» ничего не убравшая — потерянная правка.
        if edit.get("kind") == "remove" and id(edit) not in hit:
            note_edit(edit, False, "под линией нет дороги, убирать нечего")
    return kept, dropped


def load_edits(path):
    """Снимок правок панели. Нет файла — нет правок, и это не ошибка: сборка
    обязана работать на машине, где панели никогда не было."""
    if not path or not os.path.exists(path):
        return []
    with open(path, encoding="utf-8") as handle:
        payload = json.load(handle)
    return payload.get("items") or []


def build_sidewalks(lines, tolerance_deg):
    """Тротуары как открытые ленты местности.

    Упрощаются грубее дорог и отсеиваются по длине: тротуар объясняет, где
    кончается асфальт, а не где именно повернуть, и лишняя вершина в нём —
    это байты без ответа на вопрос.
    """
    out = []
    for points in lines:
        simplified = simplify(points, tolerance_deg)
        if len(simplified) < 2:
            continue
        if polyline_meters(simplified) < MIN_SIDEWALK_METERS:
            continue
        out.append((AREA_SIDEWALK, 0, simplified))
    return out


def build_far(roads):
    """Костяк района: только крупные классы, раздельные проезжие сведены в одну
    ось, упрощение грубее. Отдельным набором, а не подмножеством ближнего:
    схлопывание даёт ДРУГУЮ геометрию, а не выборку из той же.
    """
    backbone = [r for r in roads if r[0] <= FAR_MIN_CLASS]
    collapsed = collapse_dual(backbone, FAR_COLLAPSE_METERS)
    coarse = [(code, flags, simplify(points, FAR_SIMPLIFY_METERS / LAT_METERS), name)
              for code, flags, points, name in collapsed]
    return drop_stubs(coarse, FAR_STUB_METERS)


SET_FAR, SET_STREETS, SET_YARDS = "f", "s", "y"
# Слои местности. Живут своими файлами по тому же закону, что дворовые
# проезды: слой, невидимый на текущем охвате, не качается и не разбирается.
SET_WATER, SET_GREEN, SET_RAIL, SET_BLOCKS = "w", "g", "r", "b"
# Тротуары. Своим набором по тому же закону, что вода и зелень: слой,
# невидимый на текущем охвате, не качается и не разбирается. В центре Ташкента
# их 3 439 — больше, чем всех улиц вместе, и возить их в общем файле значило
# бы удвоить трафик ради слоя, который виден только вблизи.
SET_SIDEWALK = "t"
SET_HOUSES = "h"
# Поверхность дорог. Только ближний охват: на охвате района полотно вырождается
# в линию, и возить контуры туда — платить за то, чего не видно.
SET_SURFACE = "d"
# Точки. Их ДВА набора, и это не дубль.
#
# Дальше 340 м схема рисует не улицы, а костяк района: раздельные проезжие
# сведены в одну ось, мелочи нет вовсе. Точка, посаженная на детальную
# геометрию, на костяке уехала бы от нарисованной линии на полширины
# проспекта, а перекрёсток, который на костяке один, там дал бы четыре
# пиктограммы — по одной на каждый узел исходной сети.
#
# Поэтому дальний набор считается ЗАНОВО по костяку: свои узлы, своё сведение,
# своя посадка. Ровно тем же приёмом, каким дальняя сеть не является выборкой
# из ближней, а строится отдельно.
SET_POINTS, SET_POINTS_FAR = "p", "q"

# Населённые пункты: город, посёлок, кишлак, район города.
#
# Своим набором, а не вместе с обстановкой: обстановка живёт на ближнем плане
# и посажена на дорогу, а название города нужно ровно там, где дорог уже не
# видно. Один файл на тайл, запись — точка с именем.
#
# Ранг в коде записи, как класс у дороги: по нему клиент решает, с какого
# охвата подписывать. Город виден с охвата области, кишлак — с районного;
# показать всё сразу значит закрыть карту словами.
# Крупным считается кольцо, которое НЕ влезает в тайл целиком по числу
# вершин. Мелочь режется впустую: она и так лежит в одном-двух тайлах, а
# отсечение стоило бы дороже переноса.
BIG_AREA_POINTS = 64

SET_PLACES = "n"
PLACE_RANKS = {"city": 1, "town": 2, "village": 3, "hamlet": 4,
               "suburb": 5, "neighbourhood": 6}

# Коды видов местности — контракт с клиентом (SketchArea.Kind).
AREA_WATER, AREA_GREEN, AREA_RAIL, AREA_BLOCK = 1, 2, 3, 4
# Тротуар — тоже «местность», и это не натяжка, а экономия. Он открытая лента,
# как рельсы, и проходит теми же тайлами, той же распаковкой дельт и тем же
# бюджетом. Отдельный конвейер ради ленты, которая ничем не отличается от уже
# работающей, стоил бы больше, чем экономит.
AREA_SIDEWALK = 5
# Дома. Последний слой по важности за рулём и первый по числу объектов: в
# одном центре Ташкента их 54 094 против семисот дорог. Поэтому у них свой
# набор, свой порог площади и своё, более грубое упрощение — и показываются
# они только на ближнем охвате, где водитель уже ищет подъезд, а не поворот.
AREA_HOUSE = 6
# Поверхность дороги — ГОТОВАЯ ГЕОМЕТРИЯ, посчитанная здесь, а не в браузере.
#
# Сегодня клиент на каждую перерисовку строит из осевых линий полотно,
# перекрёстки и фаски заново. Это геометрия, а не отрисовка: она одинакова для
# всех, не зависит от зума и не меняется, пока не пересобраны тайлы. Считать её
# на каждое движение карты неверно в любом движке — и в canvas, и в WebGL.
#
# Осевые при этом НЕ выбрасываются: по ним работает магнит, привязка правок и
# весь конструктор. Сеть остаётся сетью, поверхность — отдельный слой поверх.
AREA_ROAD = 7
AREA_JUNCTION = 8
# Разделительная — ПОЛОСА ЗЕМЛИ между встречными проезжими, а не краска.
#
# На проспекте потоки разделены физически: газон, отбойник, бордюр. Рисовать
# там пунктир значит утверждать, что это разметка, — и водитель, поймавший
# враньё, перестанет верить и правде.
#
# Знаем мы это не из тегов, а из геометрии: сборка склеила две ОДНОСТОРОННИЕ
# ленты одной улицы, идущие навстречу в нескольких метрах друг от друга.
# Полоса между их внутренними кромками и есть разделительная.
AREA_MEDIAN = 9
# Центр перекрёстка: грань между лентами двух проспектов (квадрат асфальта,
# который раньше выдавал себя за островок и давал «шахматку»). Это асфальт, а
# у регулируемого перекрёстка — место жёлтой «вафли», как у Яндекса.
# Приложение незнакомый вид пропускает (RoadTiles: guard … else continue).
AREA_JUNCTION_BOX = 10
# Галтель: скруглённый угол квартала между двумя подходами к перекрёстку —
# асфальт между точкой встречи кромок и дугой бордюра. Бит FLAG_FILLET_MAJOR —
# обе дороги магистральные (красится цветом проспекта, иначе — проезда).
AREA_FILLET = 13
# Двойная разделительная ЛИНИЯ между встречными лентами, когда места под
# полосу нет (зазор между кромками уже MEDIAN_LINE_BELOW_METERS). Как у
# Яндекса на Беруни (05.10.2026). Линия, а не многоугольник; приложение вид 15
# не знает и пропускает.
AREA_DIVIDER = 15
# Бордюр угла перекрёстка — ЛИНИЯ от устья подхода по дуге к устью соседа
# (контур по устьям, mouth_outline): кромка полотна под площадью узла не
# видна, и без этой линии жёлтый бордюр проспекта обрывался, не дойдя до
# угла (18.10.2026). Бит FILLET_MAJOR — оба подхода магистральные. Асфальт по
# ходу линии слева. Приложение вид 16 не знает и пропускает.
AREA_KERB = 16
MEDIAN_LINE_BELOW_METERS = 2.5
# Линия, у которой зазор где-то раздаётся до этого, получает там полосу.
MEDIAN_SPLIT_WIDE_METERS = 3.5
# Торец полосы, повёрнутый к соседнему поперечнику сильнее этого, — кривой.
MEDIAN_ROW_SKEW_DEGREES = 20.0
# Уже этого между кромками — конец клина разделительной обрезается.
MEDIAN_EDGE_MIN_METERS = 1.5
FILLET_MAJOR = 2
# Заливка щели между лентами (build_closing), не скругление угла: tile-писатель
# не кладёт её в маску углов, иначе разделительная на ней выбрасывалась целиком.
FILLET_GAP = 8
AREA_FLAG_CLOSED = 1
# Разделительная ПОЛОСА между встречными лентами (build_medians), в отличие от
# островка из грани графа. Полоса построена по тем же ширинам, что и полотно,
# и рисуется поверх асфальта; островок ширин не знает и лежит под ним.
# Приложение у вида 9 читает только бит «замкнут» — этот бит оно не видит.
AREA_FLAG_STRIP = 2
# Островок, нарисованный в OSM людьми (area:highway=traffic_island), а не
# угаданный из грани графа. Контур точный — он рисуется ПОВЕРХ асфальта с
# бордюром: под асфальтом его съедали ленты (метрика islands_under_asphalt —
# 28,6 % площади островков Ташкента под полотном, 05.10.2026).
AREA_FLAG_DRAWN = 4
ISLAND_TAG = ("area:highway", "traffic_island")
# Класс площади узла (вид 8) — у узла одного класса, в битах 3–6. Без
# него стиль красил каждый узел цветом проспекта, и на магистрали у торцов
# эстакад лежали белые днём и тёмные ночью заплатки (аудит 28.G, №3).
JUNCTION_CLASS_SHIFT = 3
JUNCTION_CLASS_MASK = 0xF


def with_junction_class(flags, code):
    """Флаги площади узла с классом старшей дороги (меньший код — старше)."""
    if not code:
        return flags
    return flags | (min(int(code), JUNCTION_CLASS_MASK) << JUNCTION_CLASS_SHIFT)


# Перемычка между лентами ближе этого к узлу кластера — часть этого узла.
JUNCTION_COLOUR_REACH_METERS = 40.0
# Узел цвета класса ближе этого к смешанному узлу — часть того же перекрёстка.
JUNCTION_NEIGHBOUR_METERS = 35.0


def junction_colour_code(legs):
    """Класс, которым красить площадь узла, или None — нейтральный цвет проспекта.

    Классом — только узел одного класса: все его сквозные (не съезды) ноги
    одного цвета асфальта. Узел съездов и смешанный узел красился цветом
    самой широкой ноги и ложился неровным пятном цвета магистрали на белый
    перекрёсток (перемычки съездов «2-я Паркентская» у эстакады Малой
    кольцевой, 23.10.2026) — им прежний нейтральный цвет.
    """
    through = [leg for leg in legs if getattr(leg, "code", None) and not getattr(leg, "link", False)]
    if not through:
        return None
    groups = {colour_group(leg.code) for leg in through}
    if len(groups) != 1:
        return None
    return min(leg.code for leg in through)


def colour_group(code):
    """Группа цвета асфальта класса — как make_style.class_asphalt."""
    if code in (1, 2):
        return 1
    return code if code in (3, 4, 5) else 6


def junction_class(flags):
    """Класс площади узла из флагов; 0 — не записан (старые тайлы, тесты)."""
    return (flags >> JUNCTION_CLASS_SHIFT) & JUNCTION_CLASS_MASK


# Местность обзора: вода и крупная зелень, только площади.
#
# До 27.09.2026 обзорный зум MVT нёс одни дороги: ниже 14.6 карта была сетью
# линий на чёрном — ни реки, ни парка, ни водохранилища, то есть ничего, по
# чему глаз узнаёт место. Стиль телефона слой land-far уже рисует (заливка
# полигонов по kind), ему просто нечего было дать.
#
# Порог площади — от пикселя: на z11 у широты Ташкента пиксель около 57 м, и
# 10 га — это пятно примерно 5×5 пикселей. Мельче — точка шума, которая стоит
# байтов и не узнаётся. Упрощение 30 м — полпикселя того же зума.
FAR_AREA_KINDS = (AREA_WATER, AREA_GREEN)
FAR_AREA_MIN_M2 = 100_000.0
FAR_AREA_SIMPLIFY_METERS = 30.0


def ring_area_m2(points):
    """Площадь кольца [(lon, lat)] в квадратных метрах (равновеликая аппроксимация
    по широте середины — для отбора по порогу точнее не нужно)."""
    if len(points) < 3:
        return 0.0
    mid_lat = sum(lat for _lon, lat in points) / len(points)
    kx = LAT_METERS * math.cos(math.radians(mid_lat))
    ring = list(points)
    if ring[0] != ring[-1]:
        ring.append(ring[0])
    twice = 0.0
    for (lon1, lat1), (lon2, lat2) in zip(ring, ring[1:]):
        twice += (lon1 * kx) * (lat2 * LAT_METERS) - (lon2 * kx) * (lat1 * LAT_METERS)
    return abs(twice) / 2.0


def build_far_areas(areas):
    """Местность для обзорного зума: крупная вода и зелень, огрублённая.

    Линии (каналы, ручьи) сюда не идут: слой land-far в стиле телефона — это
    заливка полигонов, линию он не нарисует, а байты она стоила бы.
    """
    out = []
    tolerance = FAR_AREA_SIMPLIFY_METERS / LAT_METERS
    for kind, flags, points in areas:
        if kind not in FAR_AREA_KINDS or not flags & AREA_FLAG_CLOSED:
            continue
        if ring_area_m2(points) < FAR_AREA_MIN_M2:
            continue
        coarse = simplify(list(points), tolerance)
        if len(coarse) < 3:
            continue
        out.append((kind, flags, coarse))
    return out


# Класс дороги — В БИТАХ записи, как этажность у дома. Клиент красит полотно по
# классу, а не гадает по ширине. Пятый элемент записи невозможен:
# RoadTiles.decodeEntries принимает длину 3 или 4 и на пятом возвращает nil на
# ВЕСЬ тайл — потерялась бы не дорога, а регион.
SURFACE_CLASS_SHIFT = 1
SURFACE_CLASS_MASK = 0b1111
# Дворовым проездам полотна не полагается: их больше половины сети, рисуются
# они тонкой лентой, и контур для них — чистая трата места.
SURFACE_MAX_CLASS = 6
# Скруглённый стык: шаг дуги на внешнем углу поворота. Двадцать градусов —
# по дну: мельче не видно даже на ближнем охвате, а вершины считаются.
SURFACE_ARC_STEP = 20.0

# Что считаем водой, зеленью и рельсами. Списки нарочно короткие: на приборке
# нужны ориентиры, а не полнота справочника. Вода — единственный не-серый цвет
# на тёмной схеме, и именно она отличает местность от чертежа.
WATER_TAGS = {("natural", "water"), ("landuse", "reservoir"),
              ("waterway", "riverbank"), ("waterway", "river"),
              ("waterway", "canal")}
GREEN_TAGS = {("leisure", "park"), ("landuse", "forest"), ("landuse", "grass"),
              ("landuse", "cemetery"), ("natural", "wood")}
RAIL_TAGS = {("railway", "rail")}

# Что считаем тротуаром. Не весь пешеходный highway: steps — лестница, а не
# путь вдоль дороги, и на схеме она была бы обрубком; path — тропа, которая
# может уходить куда угодно. Нужен ровно тот тротуар, что идёт вдоль проезжей
# части и объясняет, где кончается асфальт.
SIDEWALK_HIGHWAYS = {"footway", "pedestrian"}
# Короче этого тротуар — обрубок между двумя перекрёстками, шум на схеме.
MIN_SIDEWALK_METERS = 25.0

# Мелочь на охвате схемы неразличима, а весит столько же, сколько крупное.
MIN_AREA_METERS = 60.0
# Дом мельче этого — сарай, гараж или навес. За рулём они не помогают найти
# подъезд, а по числу их больше, чем самих домов: в замере центра Ташкента
# порог в десять метров убирает треть объектов и четверть веса.
MIN_HOUSE_METERS = 10.0
# Упрощение домов — СВОЁ и мелкое, а не кратное дорожному.
#
# Допуск обязан быть соразмерен объекту. Дорога длиной в километр не замечает
# двенадцати метров сглаживания; типовой дом сам шириной в десять, и такой
# допуск стирает его целиком — замерено: при кратном дорожному в тайлы
# доезжала треть домов, остальные схлопывались в точку и отбрасывались.
#
# Полтора метра — по дну: координата в тайле лежит с шагом 1e-5°, это 1,1 м, и
# сглаживать мельче нечего.
HOUSE_SIMPLIFY_METERS = 1.5
# Этажность дома — В БИТАХ записи, старше бита «замкнут».
#
# Пятый элемент записи невозможен: RoadTiles.decodeEntries принимает длину 3
# или 4, и пятый отправил бы в nil ВЕСЬ тайл у сборок, которые о нём не знают.
# Биты же старая сборка просто не видит — она читает флаги масками.
#
# Замерено: этажность есть у 39 % домов центра в OSM и у 0 % контуров ML.
# Значит объём получит меньше половины домов, и это правильнее, чем выдумать
# высоту остальным: одинаковые коробки по всему городу читаются как макет.
HOUSE_LEVELS_SHIFT = 1
HOUSE_LEVELS_MASK = 0x3F


def house_levels(properties):
    """Этажей у дома. 0 — не сказано, и выдумывать нельзя."""
    raw = properties.get("building:levels")
    if raw is None:
        # Высота в метрах — тоже ответ: делим на три метра на этаж.
        metres = properties.get("height")
        try:
            return max(0, min(HOUSE_LEVELS_MASK, int(round(float(metres) / 3))))
        except (TypeError, ValueError):
            return 0
    try:
        return max(0, min(HOUSE_LEVELS_MASK, int(round(float(raw)))))
    except (TypeError, ValueError):
        return 0


# Виды местности, которые можно обвести руками. Те же коды, что у слоёв из
# OSM: панель заводит объект ТОГО ЖЕ вида, а не параллельный, поэтому телефон
# рисует его тем же кодом и добавлять там нечего.
DRAWN_AREA_KINDS = {AREA_WATER, AREA_GREEN, AREA_RAIL, AREA_BLOCK, AREA_HOUSE}
# Меньше этого контур на охвате схемы неразличим, а весит столько же.
MIN_DRAWN_AREA_METERS = 30.0
# У дома порог свой и мелкий: типовой дом в периметре — сорок метров, и общий
# порог местности выбросил бы половину нарисованных руками домов.
MIN_DRAWN_HOUSE_METERS = 12.0


def drawn_areas(edits):
    """Обведённая руками местность → записи слоя, как из OSM."""
    out = []
    for edit in edits:
        if edit.get("kind") != "area":
            continue
        props = edit.get("props") or {}
        kind = props.get("area")
        if kind not in DRAWN_AREA_KINDS:
            # Островки и контуры перекрёстков идут своими путями ниже.
            if kind not in (AREA_MEDIAN, AREA_JUNCTION):
                note_edit(edit, False, "неизвестный вид местности")
            continue
        ring = edit.get("geom") or []
        if len(ring) < 3 or not isinstance(ring[0], (list, tuple)):
            note_edit(edit, False, "в контуре меньше трёх точек")
            continue
        points = []
        for pair in ring:
            try:
                points.append((float(pair[0]), float(pair[1])))
            except (TypeError, ValueError, IndexError):
                points = []
                break
        if len(points) < 3:
            note_edit(edit, False, "в контуре есть битая точка")
            continue
        floor = (MIN_DRAWN_HOUSE_METERS if kind == AREA_HOUSE
                 else MIN_DRAWN_AREA_METERS)
        if polyline_meters(points) < floor:
            note_edit(edit, False, f"контур мал: периметр меньше {floor:g} м")
            continue
        # Замкнутый контур заливается, разомкнутый — лента. Обведённое руками
        # всегда полигон: ленты (рельсы вдоль насыпи) в панели не рисуют.
        out.append((kind, AREA_FLAG_CLOSED, points))
    return out


def drawn_addresses(edits):
    """Адреса домов, обведённых руками → строки для адресного файла.

    Дом, нарисованный в панели, обязан находиться поиском ровно так же, как
    пришедший из OSM: телефон не знает и не должен знать, откуда взялся дом.

    Адрес необязателен: контур без адреса — всё равно застройка на схеме, и
    заставлять человека придумывать номер ради того, чтобы обвести дом, значит
    получить выдуманные номера.
    """
    out = []
    for edit in edits:
        if edit.get("kind") != "area":
            continue
        props = edit.get("props") or {}
        if props.get("area") != AREA_HOUSE:
            continue
        street = str(props.get("street") or "").strip()
        number = str(props.get("house") or "").strip()
        if not street or not number:
            continue
        ring = edit.get("geom") or []
        if len(ring) < 3 or not isinstance(ring[0], (list, tuple)):
            continue
        spot = feature_center({"type": "Polygon", "coordinates": [ring]})
        if spot is None:
            continue
        out.append((street, number, spot[0], spot[1]))
    return out


def split_sets(roads, far):
    """Разложить дороги по файлам, которые телефон качает ПОРОЗНЬ.

    Дворовые проезды — половина всех дорог (в Ташкенте 29 224 из 59 148), а
    видны они только на ближнем плане, когда мы сами во дворе. Возить их в
    одном файле с улицами значит заставлять телефон скачивать и разбирать
    вдвое больше данных всю дорогу ради случая, который наступает под конец
    поездки. В отдельном файле они просто не качаются, пока не понадобятся:
    обычная езда по городу — 0.43 МБ на окно 3×3 вместо 2.56 МБ сегодня.
    """
    return {SET_FAR: far,
            SET_STREETS: [r for r in roads if r[0] <= 6],
            SET_YARDS: [r for r in roads if r[0] == 7]}


# --- Кварталы: грани планарного графа --------------------------------------

# Меньше этого квартал на схеме — пятно, больше — уже не квартал, а внешняя
# область за пределами сети (или дыра в данных, которую нельзя выдавать за
# застройку).
BLOCK_MIN_AREA = 400.0        # м², примерно один двор
BLOCK_MAX_AREA = 500_000.0    # м², половина квадратного километра


# Насколько стрелки отступают от конца пути. Двенадцать метров — стоп-линия
# плюс запас: стрелка, нарисованная в самом узле, окажется на перекрёстке, где
# её уже поздно читать.
ARROW_SETBACK_METERS = 12.0


def _step_back(points, meters):
    """Точка на ломаной в стольких метрах от её КОНЦА. None — путь короче."""
    remaining = meters
    for i in range(len(points) - 1, 0, -1):
        a, b = points[i - 1], points[i]
        length = meters_between(a, b)
        if length <= 0:
            continue
        if length >= remaining:
            t = remaining / length
            return (b[0] + (a[0] - b[0]) * t, b[1] + (a[1] - b[1]) * t)
        remaining -= length
    return None


def _bearing_from(node_point, next_point):
    lon_scale = math.cos(math.radians(node_point[1]))
    angle = math.degrees(math.atan2((next_point[0] - node_point[0]) * lon_scale,
                                    next_point[1] - node_point[1]))
    return angle + 360 if angle < 0 else angle


def signed_area_meters(points):
    """Площадь по формуле шнурков, в метрах. Знак говорит об обходе."""
    if len(points) < 3:
        return 0.0
    lat0 = sum(p[1] for p in points) / len(points)
    lon_scale = math.cos(math.radians(lat0)) * LAT_METERS
    total = 0.0
    for i in range(len(points)):
        x1, y1 = points[i][0] * lon_scale, points[i][1] * LAT_METERS
        x2, y2 = points[(i + 1) % len(points)][0] * lon_scale, \
                 points[(i + 1) % len(points)][1] * LAT_METERS
        total += x1 * y2 - x2 * y1
    return total / 2


def build_blocks(roads, min_area=BLOCK_MIN_AREA, max_area=BLOCK_MAX_AREA,
                 kind=AREA_BLOCK, classes=None, accept=None):
    """Кварталы как замкнутые грани дорожного графа.

    Контур квартала СЛЕДУЕТ из измеренных дорог — он не берётся ниоткуда и не
    дорисовывается. Это то же правило, по которому живёт вся схема: чертим
    только измеренное. Зато чёрные пустоты между улицами перестают быть
    пустотами, и картинка становится картой, не требуя ни контуров домов, ни
    единого нового байта данных.

    Работает ТОЛЬКО после split_at_junctions: обход граней идёт по узлам, а до
    разрезки узлов нет — есть висящие концы, и формула Эйлера на таком графе
    даёт отрицательное число.

    Алгоритм классический: в каждом узле полурёбра сортируются по азимуту, и
    обход всё время сворачивает в «следующее по часовой» — так замыкается
    ровно одна грань. Внешняя грань отличается знаком площади, вырожденные
    заезды по тупику дают почти нулевую площадь и отсеиваются порогом.

    `accept(дороги грани)` — последнее слово о грани по её составу: площадь
    не отличает островок от середины перекрёстка, состав — отличает.
    """
    # Полурёбра: каждая линия даёт два направленных ребра.
    half = []            # (from_node, to_node, points)
    half_road = []       # дорога, из которой полуребро
    for road in roads:
        points = road[2]
        if len(points) < 2:
            continue
        if classes is not None and road[0] not in classes:
            continue
        half.append((_node(points[0]), _node(points[-1]), points))
        half.append((_node(points[-1]), _node(points[0]), list(reversed(points))))
        half_road.extend((road, road))

    outgoing = defaultdict(list)
    for index, (start, _, points) in enumerate(half):
        outgoing[start].append((_bearing_from(points[0], points[1]), index))
    for node in outgoing:
        outgoing[node].sort()

    # Индекс полуребра, обратного данному: они идут парами.
    def twin(index):
        return index ^ 1

    def next_in_face(index):
        """Следующее полуребро грани: в узле прибытия берём соседнее ПЕРЕД
        обратным по часовой стрелке. Это и замыкает грань."""
        _, end, points = half[index]
        back = _bearing_from(points[-1], points[-2])
        edges = outgoing[end]
        if not edges:
            return None
        # Ближайшее строго меньшее по азимуту, иначе последнее (обход круга).
        chosen = edges[-1]
        for bearing, candidate in edges:
            if bearing < back:
                chosen = (bearing, candidate)
            else:
                break
        return chosen[1]

    visited = [False] * len(half)
    blocks = []
    for start in range(len(half)):
        if visited[start]:
            continue
        cycle, index, guard = [], start, 0
        while not visited[index] and guard <= len(half):
            visited[index] = True
            cycle.append(index)
            nxt = next_in_face(index)
            if nxt is None:
                break
            index = nxt
            guard += 1
            if index == start:
                break
        if index != start or len(cycle) < 3:
            continue
        ring = []
        for edge in cycle:
            ring.extend(half[edge][2][:-1])
        if len(ring) < 3:
            continue
        area = signed_area_meters(ring)
        # Внешняя грань обходится в другую сторону — её знак противоположен.
        if area >= 0:
            continue
        if not (min_area <= -area <= max_area):
            continue
        if accept is not None and not accept([half_road[edge] for edge in cycle]):
            continue
        blocks.append((kind, AREA_FLAG_CLOSED, ring))
    return blocks


# Островок на съезде: грань дорожного графа, слишком маленькая для квартала.
#
# Считать его отдельно не надо — он УЖЕ находится там же, где кварталы, и
# отбрасывается порогом площади. Треугольник между съездом, основным ходом и
# поперечной улицей — это грань в двадцать-тысячу квадратных метров; квартал
# начинается с четырёхсот, и в этом окне они пересекаются, поэтому границу
# островка ведём по СОСТАВУ дорог, а не только по площади.
ISLAND_MIN_AREA = 20.0
ISLAND_MAX_AREA = 1200.0
# Островок окружён магистральной сетью. Дворовая петля той же площади — это
# двор, а не островок, и красить её асфальтовым бордюром было бы враньём.
ISLAND_CLASSES = frozenset({1, 2, 3, 4, 5})


# Доля обвода островка, которую обязан дать съезд (безымянная лента).
# У настоящего островка на съезде съезд — одна из трёх сторон; у середины
# перекрёстка безымянным бывает только коротенький кусок-связка в пару метров.
ISLAND_MIN_UNNAMED_SHARE = 0.2


def _length_of(points):
    return sum(meters_between(a, b) for a, b in zip(points, points[1:]))


# Встречные ленты одной улицы: направления расходятся не меньше чем на столько.
MEDIAN_FACE_OPPOSITE_DEGREES = 150.0


def _overall_bearing(points):
    """Направление линии от первой точки к последней, градусы."""
    (x0, y0), (x1, y1) = points[0], points[-1]
    return math.degrees(math.atan2(y1 - y0, (x1 - x0) * math.cos(math.radians(y0))))


def _is_median_face(face_roads):
    """Грань между двумя встречными лентами ОДНОЙ улицы — разделительная.

    Её рисует полоса с бордюром (build_medians) или двойная линия; островок
    по грани лежал под асфальтом и вылезал там, где полоса кончается: светлой
    щелью поперёк разворота и клином у носа разделительной (Нурафшон,
    18.10.2026). Короткие связки разворотов безымянны, поэтому раньше такая
    грань проходила как «островок одной улицы».
    """
    named = [road for road in face_roads if len(road) > 3 and road[3]]
    if not named or len({road[3] for road in named}) != 1:
        return False
    oneway = [road for road in named if road[1] & FLAG_ONEWAY and len(road[2]) >= 2]
    bearings = [_overall_bearing(road[2]) for road in oneway]
    return any(abs((a - b + 180.0) % 360.0 - 180.0) >= MEDIAN_FACE_OPPOSITE_DEGREES
               for i, a in enumerate(bearings) for b in bearings[i + 1:])


def is_island_face(face_roads):
    """Грань — островок, а не середина перекрёстка.

    Где пересекаются два проспекта с раздельными направлениями, четыре ленты
    замыкают между собой квадрат асфальта в пару сотен метров — по площади
    ровно островок. Закрашенный тёмным, он давал «шахматку» посреди
    перекрёстка (Навои у Анхора, Навои × Рашидов; 27.09.2026). Отличает его
    состав: такую грань обходят именованные ленты двух и более улиц, а
    безымянного в обводе — от силы короткая связка. У настоящего островка
    безымянный съезд — заметная часть обвода.
    """
    if _is_median_face(face_roads):
        return False
    names = {road[3] for road in face_roads if len(road) > 3 and road[3]}
    if len(names) < 2:
        return True
    total = unnamed = 0.0
    for road in face_roads:
        length = _length_of(road[2]) if len(road) > 2 else 0.0
        total += length
        if len(road) <= 3 or not road[3]:
            unnamed += length
    return total > 0 and unnamed / total >= ISLAND_MIN_UNNAMED_SHARE


def build_islands(roads):
    """Островки на съездах. Тот же обход граней, другое окно площади.

    Грань между почти параллельными линиями проходит порог площади, будучи
    шириной в метр, — на карте это игла поперёк асфальта. Такие отсекает
    surface_check (лезвие, игла, самопересечение): островок не выдумываем.
    """
    return [island for island in build_blocks(
                roads, min_area=ISLAND_MIN_AREA, max_area=ISLAND_MAX_AREA,
                kind=AREA_MEDIAN, classes=ISLAND_CLASSES, accept=is_island_face)
            if surface_check.defect(island[2]) is None]


# --- Точки: светофоры, лежачие полицейские, стоп-линии ----------------------

# Коды — контракт с клиентом (SketchPoint.Kind). Значения не переставляются:
# установленная сборка читает их как есть, а незнакомый код молча пропускает.
POINT_TRAFFIC_LIGHT, POINT_SPEED_BUMP, POINT_STOP_LINE, POINT_U_TURN = 1, 2, 3, 4
# Пешеходный переход. В OSM их 809 узлами только в центре Ташкента — рисовать
# такое руками было бы повторением ошибки со светофорами (закон 4 плана).
POINT_CROSSING = 5

# Шлагбаум (barrier=lift_gate). Ставится и в конструкторе: въезд во двор,
# на парковку, на территорию — то, что навигатор обязан знать о тупике.
POINT_GATE = 7

POINT_TAGS = {("highway", "traffic_signals"): POINT_TRAFFIC_LIGHT,
              ("highway", "stop"): POINT_STOP_LINE,
              ("highway", "crossing"): POINT_CROSSING,
              ("barrier", "lift_gate"): POINT_GATE}

# --- Азимут и ширина в битах записи точки.
#
# Зебра и стоп-линия — это не значок, а ПОПЕРЕЧНАЯ ЧЕРТА. Без азимута она
# ляжет вдоль дороги вместо поперёк, без ширины — не дотянется до кромки или
# вылезет на газон. Оба числа известны в момент посадки точки на ось: дорогу
# мы там и нашли. Возить их отдельными полями записи нельзя по той же причине,
# по какой не поехали пятым элементом полосы, — формат записи фиксирован.
#
# Шаг азимута 3°: поперечная черта ошибки в полтора градуса не показывает, а
# 120 значений влезают в семь бит. Ширина — целыми метрами: на двадцатиметровом
# проспекте это полпроцента, и шесть бит покрывают всё, что вообще бывает.
PFLAG_AZIMUTH_STEP = 3
PFLAG_AZIMUTH_MASK = 0x7F
PFLAG_WIDTH_SHIFT = 7
PFLAG_WIDTH_MASK = 0x3F
# Выше восьми стрелок полос: совместимо со старым JSON и точностью double.
PFLAG_PAINTED = 1 << 45
PFLAG_ONEWAY = 1 << 46
# Объект поставил человек — правка панели (туда же идут находки видео
# регистратора, принятые владельцем). Ему сборка верит больше, чем выводу из
# OSM: подтверждённый светофор рисуется всегда, без правила «три светофора у
# узла» (build_mvt.place_confirmed). Телефон бит не читает.
PFLAG_CONFIRMED = 1 << 47


def point_flags(azimuth_degrees, width_meters):
    """Упаковать азимут дороги и ширину проезжей части в биты записи точки."""
    steps = int(round((azimuth_degrees % 360) / PFLAG_AZIMUTH_STEP)) % (360 // PFLAG_AZIMUTH_STEP)
    width = max(0, min(PFLAG_WIDTH_MASK, int(round(width_meters))))
    return (steps & PFLAG_AZIMUTH_MASK) | (width << PFLAG_WIDTH_SHIFT)


def point_azimuth(flags):
    """Азимут дороги под точкой, градусы."""
    return (flags & PFLAG_AZIMUTH_MASK) * PFLAG_AZIMUTH_STEP


def point_width(flags):
    """Ширина проезжей части под точкой, метры. 0 — не измерена."""
    return (flags >> PFLAG_WIDTH_SHIFT) & PFLAG_WIDTH_MASK


# --- Стрелки полос.
#
# Единственный слой образца, который на 98 % придётся вводить руками: turn:lanes
# стоит у 163 дорог из 8 455 в центре Ташкента. Поэтому он и последний по
# очереди, а не первый — сначала берём то, что уже лежит в OSM.
POINT_LANE_ARROWS = 6

# Куда можно с полосы. Коды — контракт с клиентом (SketchPoint.LaneTurn / LaneFocus).
TURN_NONE, TURN_THROUGH, TURN_LEFT, TURN_RIGHT = 0, 1, 2, 3
TURN_SLIGHT_LEFT, TURN_SLIGHT_RIGHT, TURN_UTURN = 4, 5, 6
TURN_THROUGH_LEFT, TURN_THROUGH_RIGHT, TURN_LEFT_RIGHT = 7, 8, 9
TURN_LEFT_UTURN = 10
# Разметка 1.23.1 ПДД «А» (выделенная полоса маршрутного транспорта).
TURN_BUS_A = 11

# Разбор одной полосы из turn:lanes. Значение бывает составным («through;left»),
# и порядок в нём не гарантирован — сравниваем множествами.
TURN_SETS = (
    (frozenset({"left", "reverse"}), TURN_LEFT_UTURN),
    (frozenset({"through", "left"}), TURN_THROUGH_LEFT),
    (frozenset({"through", "right"}), TURN_THROUGH_RIGHT),
    (frozenset({"left", "right"}), TURN_LEFT_RIGHT),
    (frozenset({"through"}), TURN_THROUGH),
    (frozenset({"left"}), TURN_LEFT),
    (frozenset({"right"}), TURN_RIGHT),
    (frozenset({"slight_left"}), TURN_SLIGHT_LEFT),
    (frozenset({"slight_right"}), TURN_SLIGHT_RIGHT),
    (frozenset({"reverse"}), TURN_UTURN),
    (frozenset({"merge_to_left"}), TURN_SLIGHT_LEFT),
    (frozenset({"merge_to_right"}), TURN_SLIGHT_RIGHT),
)

# Биты направлений идут ВЫШЕ азимута и ширины — по четыре на полосу.
#
# Восемь полос, а не пятнадцать: девять стрелок в ряд на экране схемы уже не
# читаются, а место в записи не бесплатно. Итого 13 + 32 = 45 бит — влезает в
# число JSON без потери точности (у double их 53).
PFLAG_TURNS_SHIFT = 13
TURN_BITS = 4
MAX_ARROW_LANES = 8


# Виды, которые НЕ сводятся в один объект.
#
# Светофоры перекрёстка — один объект: их четыре по подъездам, и четыре значка
# в одном пятне это каша. С переходами и стрелками наоборот: их тоже по одному
# на подъезд, но каждый лежит на своей проезжей части и чертится поперёк неё.
# Сведи их — и вместо четырёх зебр выйдет одна посреди перекрёстка.
POINT_NO_CLUSTER = {POINT_CROSSING, POINT_LANE_ARROWS}


def turn_code(value):
    """Код направления одной полосы. Неизвестное — TURN_NONE, а не отказ:
    в turn:lanes встречается что угодно, и терять из-за этого всю дорогу нельзя."""
    parts = frozenset(p.strip() for p in str(value).split(";") if p.strip())
    if not parts:
        return TURN_NONE
    for wanted, code in TURN_SETS:
        if parts == wanted:
            return code
    # Составное значение, которого нет в списке: берём главное направление.
    for single, code in (("through", TURN_THROUGH), ("left", TURN_LEFT),
                         ("right", TURN_RIGHT), ("reverse", TURN_UTURN)):
        if single in parts:
            return code
    return TURN_NONE


def parse_turn_lanes(value):
    """«left|through|through;right» → [2, 1, 8]. Пусто — тега нет или он пуст."""
    if not value:
        return []
    lanes = [turn_code(part) for part in str(value).split("|")]
    return lanes[:MAX_ARROW_LANES]


# Сколько полос перечислено в turn:lanes — отдельно от направлений. Полоса
# «без стрелки» (none, пусто) кодируется нулём, и хвост таких полос справа в
# направлениях неотличим от «полос нет»: «through|none|none» читался как ОДНА
# полоса, и единственная стрелка вставала посередине всей ленты — ровно на
# линию разметки между полосами, а значок растягивался на три полосы (снимок
# владельца 23.10.2026). Число полос ряда — выше флага «подтверждено»: биты
# 48–51, всё ещё в 53 битах double.
PFLAG_TURN_COUNT_SHIFT = 48
PFLAG_TURN_COUNT_MASK = 0xF
# Временный внутренний бит: точка стрелок несёт известный азимут подхода
# (turn:lanes:forward/backward или lanes.csv). Сбрасывается после snap_points.
PFLAG_BEARING_HINT = 1 << 52


def pack_turns(flags, lanes):
    """Уложить направления полос и их число в старшие биты записи точки."""
    for index, code in enumerate(lanes[:MAX_ARROW_LANES]):
        flags |= (code & 0xF) << (PFLAG_TURNS_SHIFT + index * TURN_BITS)
    count = min(len(lanes), MAX_ARROW_LANES)
    flags &= ~(PFLAG_TURN_COUNT_MASK << PFLAG_TURN_COUNT_SHIFT)
    return flags | (count << PFLAG_TURN_COUNT_SHIFT)


def turn_count(flags):
    """Сколько полос в ряду стрелок (с полосами «без стрелки»); 0 — не записано."""
    return (flags >> PFLAG_TURN_COUNT_SHIFT) & PFLAG_TURN_COUNT_MASK


def unpack_turns(flags, count):
    """Достать направления обратно. count — сколько полос ожидаем."""
    out = []
    for index in range(min(count, MAX_ARROW_LANES)):
        out.append((flags >> (PFLAG_TURNS_SHIFT + index * TURN_BITS)) & 0xF)
    return out
# Что считаем лежачим полицейским. Не весь traffic_calming: «chicane» и
# «choker» это сужение проезжей части, а не то, из-за чего сбрасывают скорость
# в конкретной точке.
CALMING_KINDS = {"bump", "hump", "table", "cushion"}

# Дальше этого от оси — объект не на той дороге, которую мы рисуем.
POINT_SNAP_METERS = 25.0
# Перекрёсток в OSM размечен ПОДЪЕЗДАМИ: с каждой стороны стоит свой светофор.
# На схеме это несколько пиктограмм в одном пятне, то есть каша вместо
# ориентира. Водителю нужен факт «этот перекрёсток со светофором», а не число
# столбов, — поэтому подъезды сводятся в узел графа, а не друг к другу.
#
# Замер по центру Ташкента (4,5 × 5 км, 318 светофоров): расстояние от
# светофора до ближайшего узла со степенью ≥ 3 — 0–10 м у 39, 10–20 у 69,
# 20–30 у 86 (пик — обычный вынос стоп-линии), 30–40 у 33, 40–50 у 25, дальше
# хвост. Излом на пятидесяти: что дальше — это пешеходный переход посреди
# квартала, и он заслуживает СВОЕЙ пиктограммы, а не переезда на перекрёсток.
POINT_JUNCTION_METERS = 50.0
# После привязки остаётся сблизить сами узлы: раздельная проезжая часть даёт
# на одном перекрёстке два узла в десятке метров.
POINT_CLUSTER_METERS = 20.0
# На костяке района сведение работает ИНАЧЕ, и узлы там ни при чём: замер по
# центру Ташкента — у костяка 8 узлов степени ≥ 3 на весь район против 2 498 у
# детальной сети. Костяк не разрезается по перекрёсткам заново, пересечения
# улиц там просто не являются узлами, и привязываться не к чему.
#
# Поэтому дальний набор сводится по расстоянию, и порог — размер настоящего
# городского перекрёстка: 70 м. Всё, что ближе, — один перекрёсток; квартал в
# центре 150–400 м, так что соседние в одну кучу не слипнутся. Замер: 318
# светофоров → 87 значков, в самом плотном кадре на 700 м — 10 штук.
POINT_FAR_CLUSTER_METERS = 70.0
# Виды, которые стоят НА перекрёстке. Лежачий полицейский в этот список не
# входит намеренно: он лежит посреди квартала, и притянуть его к ближайшему
# перекрёстку значило бы соврать ровно о том, ради чего он нарисован.
POINT_AT_JUNCTION = {POINT_TRAFFIC_LIGHT, POINT_STOP_LINE}
# Ячейка поискового индекса, ~1,1 км. Перебор 1 899 точек по 79 000 дорог —
# 150 миллионов расстояний; по сетке это тысячи.
POINT_GRID_DEGREES = 0.01
# Светофор стоит на улице, а не на выезде из двора: класс 7 (service) из
# кандидатов исключён — иначе точка садится на парковочный проезд в паре
# метров от настоящего перекрёстка.
POINT_MAX_CLASS = 6


# Какие переходы размечены зеброй — по смыслу тегов OSM, а не по одному тегу.
#
# До 28.09.2026 зебра рисовалась только при crossing=zebra или
# crossing:markings=yes|zebra — это ~350 переходов Ташкента из 4 600, и карта
# рядом с Яндексом выглядела голой. По вики OSM размечены и marked (нынешний
# стандарт), и uncontrolled (старое «зебра без светофора»), и traffic_signals —
# регулируемый переход размечен, если явно не сказано crossing:markings=no.
# Не рисуем unmarked/no и переходы вовсе без тега crossing: о них мы не знаем.
MARKED_CROSSINGS = {"zebra", "marked", "uncontrolled", "traffic_signals"}


def crossing_is_marked(properties):
    markings = properties.get("crossing:markings")
    if markings == "no":
        return False
    if markings and markings != "no":
        return True
    kinds = set(str(properties.get("crossing") or "").split(";"))
    return bool(kinds & MARKED_CROSSINGS)


CROSSING_WAY_HIGHWAYS = {"footway", "path", "cycleway"}


def collect_crossings(source_path):
    """Линии пешеходных переходов → [([(lon, lat), …], размечен_ли_тегом)].

    Зебра по УЗЛУ перехода рисовалась на каждую ленту отдельно, каждая со своим
    азимутом, — поперёк проспекта выходила «ступенька» из трёх кусков
    (Пахтакор, снимок 28.09.2026). В OSM переход — это линия footway=crossing
    от кромки до кромки: по ней зебра ложится одним куском и под правильным
    углом. Разметку берём по тому же смыслу тегов, что и у узлов; линия без
    тега тоже едет — её разметку может подтвердить размеченный узел перехода
    на ней (build_mvt решает, у него есть точки).
    """
    out = []
    if not source_path or not os.path.exists(source_path):
        return out
    with open(source_path, encoding="utf-8") as handle:
        for line in handle:
            line = line.lstrip("\x1e").strip()
            if not line or '"crossing' not in line:
                continue
            try:
                feature = json.loads(line)
            except ValueError:
                continue
            properties = feature.get("properties") or {}
            if properties.get("highway") not in CROSSING_WAY_HIGHWAYS:
                continue
            if properties.get("footway") != "crossing" and not properties.get("crossing"):
                continue
            if properties.get("crossing:markings") == "no" or \
                    properties.get("crossing") in ("unmarked", "no", "informal"):
                continue
            geometry = feature.get("geometry") or {}
            points = geometry.get("coordinates") or []
            if geometry.get("type") == "LineString" and len(points) >= 2:
                out.append(([(float(x), float(y)) for x, y in points],
                            crossing_is_marked(properties)))
    return out


def point_kind(properties):
    """Вид точечного объекта по тегам. None — не наш слой."""
    if properties.get("road_marking") == "stop_line":
        return POINT_STOP_LINE
    for key, value in properties.items():
        code = POINT_TAGS.get((key, value))
        if code is not None:
            return code
    if properties.get("traffic_calming") in CALMING_KINDS:
        return POINT_SPEED_BUMP
    return None


# Обстановка, которую ставят руками. Виды те же, что приезжают из OSM: панель
# заводит объект ТОГО ЖЕ вида, а не параллельный, поэтому дальше он идёт общим
# конвейером — привязка к узлу, сведение, посадка на ось с расчётом азимута и
# ширины. На телефоне не меняется ничего.
DRAWN_POINT_KINDS = {POINT_TRAFFIC_LIGHT, POINT_SPEED_BUMP, POINT_STOP_LINE,
                     POINT_U_TURN, POINT_CROSSING, POINT_LANE_ARROWS, POINT_GATE}

# Скрытая в конструкторе точка из OSM: всё того же вида ближе этого к месту,
# где её взяли, не едет в тайлы. 20 м — светофоры одного узла уже собраны в
# кластер этого размера, и «скрыть светофор» значит скрыть его целиком.
HIDE_POINT_METERS = 20.0


def hide_points(points, edits):
    """Точки из OSM минус скрытые в конструкторе (правка point_hide).

    Сдвиг точки — это две правки разом: скрыть на старом месте и поставить на
    новом; новая приходит через drawn_points и сюда не попадает."""
    hidden = []
    for edit in edits:
        kind = edit.get("kind")
        if kind == "hide_generated" and (edit.get("props") or {}).get("what") == "light":
            # Значок светофора — тот же светофор из точек: скрыть его значит
            # убрать точку, и подходы перекрёстка пересчитаются сами.
            want = POINT_TRAFFIC_LIGHT
        elif kind == "point_hide":
            want = (edit.get("props") or {}).get("point")
            want = want if isinstance(want, int) else None
        else:
            continue
        geom = edit.get("geom") or []
        try:
            spot = (float(geom[0]), float(geom[1]))
        except (TypeError, ValueError, IndexError):
            note_edit(edit, False, "у правки нет точки")
            continue
        hidden.append((spot, want, edit))
    if not hidden:
        return points
    kept = []
    seen = set()
    for point in points:
        code, spot = point[0], point[2][0]
        gone = False
        for at, want, edit in hidden:
            if (want is None or want == code) and meters_between(spot, at) <= HIDE_POINT_METERS:
                seen.add(id(edit))
                gone = True
        if not gone:
            kept.append(point)
    for _at, _want, edit in hidden:
        if id(edit) not in seen:
            note_edit(edit, False, "в этом месте нет точки OSM, которую можно скрыть")
    return kept


def drawn_points(edits):
    """Обстановка из правок панели → точки, как из OSM, с пометкой
    PFLAG_CONFIRMED: всё, что пришло из правок, поставил человек."""
    out = []
    for edit in edits:
        # Направления полос из конструктора — ряд стрелок, как turn:lanes OSM:
        # посадка на ось даст азимут и ширину.
        if edit.get("kind") == "turn_lanes":
            turns = parse_turn_lanes((edit.get("props") or {}).get("turns"))
            geom = edit.get("geom") or []
            if not (turns and any(turns)):
                note_edit(edit, False, "направления полос не заданы")
                continue
            if len(geom) < 2 or isinstance(geom[0], (list, tuple)):
                note_edit(edit, False, "у правки нет точки")
                continue
            try:
                spot = (float(geom[0]), float(geom[1]))
            except (TypeError, ValueError):
                note_edit(edit, False, "у правки нет точки")
                continue
            out.append((POINT_LANE_ARROWS, pack_turns(0, turns) | PFLAG_CONFIRMED, [spot]))
            continue
        if edit.get("kind") != "point":
            continue
        props = edit.get("props") or {}
        kind = props.get("point")
        if kind not in DRAWN_POINT_KINDS:
            note_edit(edit, False, "неизвестный вид обстановки")
            continue
        geom = edit.get("geom") or []
        if len(geom) < 2 or isinstance(geom[0], (list, tuple)):
            note_edit(edit, False, "у правки нет точки")
            continue
        try:
            spot = (float(geom[0]), float(geom[1]))
        except (TypeError, ValueError):
            note_edit(edit, False, "у правки нет точки")
            continue
        # В ручном редакторе эти виды означают именно нарисованную разметку.
        flags = PFLAG_PAINTED if kind in (POINT_STOP_LINE, POINT_CROSSING) else 0
        turns = props.get("turns")
        if kind == POINT_LANE_ARROWS and isinstance(turns, list):
            flags = pack_turns(0, [t for t in turns if isinstance(t, int)])
        out.append((kind, flags | PFLAG_CONFIRMED, [spot]))
    return out


def check_hand_points(roads, edits):
    """Точки правок, которым не нашлось улицы: snap_points их отбросит молча.

    Тот же критерий, что у snap_points (улица класса не выше POINT_MAX_CLASS в
    POINT_SNAP_METERS), но по каждой правке отдельно — чтобы причина дошла до
    модератора, а не растворилась в счётчике «вне дорог».
    """
    wanted = [edit for edit in edits
              if edit.get("kind") in ("point", "turn_lanes")
              and EDITS_REPORT.get(id(edit), (None, False))[1]]
    if not wanted:
        return 0
    streets = [road for road in roads if road[0] <= POINT_MAX_CLASS]
    cells = defaultdict(list)
    for road in streets:
        for key in _cells_of(road[2], POINT_GRID_DEGREES):
            cells[key].append(road)
    lost = 0
    for edit in wanted:
        points, is_point = _geom_points(edit)
        if not points or not is_point:
            continue
        origin = points[0]
        near = False
        for key in _neighbourhood(origin, POINT_GRID_DEGREES):
            for road in cells.get(key, ()):
                if meters_between(origin, _nearest_on(origin, road[2])) < POINT_SNAP_METERS:
                    near = True
                    break
            if near:
                break
        if not near:
            note_edit(edit, False, f"дальше {POINT_SNAP_METERS:g} м от улицы")
            lost += 1
    return lost


def check_hand_roads(roads, edits):
    """Нарисованные руками дороги, не дожившие до сети после generalise.

    drop_stubs убирает обрубок короче STUB_METERS, у которого конец ни к чему не
    примыкает; упрощение и склейка могут растворить и более длинную линию.
    Свою дорогу ищем по отпечатку: её точки лежат на дорогах сети.
    """
    lines = [edit for edit in edits if edit.get("kind") == "geometry"
             and EDITS_REPORT.get(id(edit), (None, False))[1]]
    if not lines:
        return 0
    cells = defaultdict(list)
    for index, road in enumerate(roads):
        for key in _cells_of(road[2], POINT_GRID_DEGREES):
            cells[key].append(index)
    lost = 0
    for edit in lines:
        points, _is_point = _geom_points(edit)
        if len(points) < 2:
            continue
        samples = _samples(points, step=6.0)
        present = 0
        for spot in samples:
            if any(meters_between(spot, _nearest_on(spot, roads[i][2])) <= HAND_PRESENT_METERS
                   for key in _neighbourhood(spot, POINT_GRID_DEGREES) for i in cells.get(key, ())):
                present += 1
        if present / len(samples) >= 0.5:
            continue
        if polyline_meters(points) < STUB_METERS:
            note_edit(edit, False, f"короче {STUB_METERS:g} м и ни к чему не примыкает — отсеяна")
        else:
            note_edit(edit, False, "после склейки и упрощения линия не сохранилась")
        lost += 1
    return lost


HAND_PRESENT_METERS = 3.0


def collect_places(source_path):
    """Прочитать geojsonl мест → [(ранг, биты, [(lon, lat)], имя)].

    Берём и точки, и площади: город в OSM бывает и узлом, и границей. У
    площади — середина рамки: центр города нам неизвестен, а середина —
    честный ответ на «где примерно».

    Без имени место бесполезно: подписывать нечем, а рисовать точку без
    подписи незачем — на схеме и так есть дороги.
    """
    out = []
    if not source_path or not os.path.exists(source_path):
        return out
    with open(source_path, encoding="utf-8") as handle:
        for line in handle:
            line = line.lstrip("\x1e").strip()
            if not line:
                continue
            try:
                feature = json.loads(line)
            except ValueError:
                continue
            properties = feature.get("properties") or {}
            rank = PLACE_RANKS.get((properties.get("place") or "").strip())
            name = (properties.get("name") or "").strip()
            if rank is None or not name:
                continue
            spot = _middle_of(feature.get("geometry") or {})
            if spot is None:
                continue
            out.append((rank, 0, [spot], name))
    return out


def _middle_of(geometry):
    """Середина рамки любой геометрии → (lon, lat). None — не разобрали."""
    shape = geometry.get("type")
    coords = geometry.get("coordinates")
    if shape == "Point" and coords and len(coords) >= 2:
        return (round(coords[0], 5), round(coords[1], 5))
    points = []
    def walk(node):
        if isinstance(node, (list, tuple)):
            if node and isinstance(node[0], (int, float)) and len(node) >= 2:
                points.append(node)
            else:
                for item in node:
                    walk(item)
    walk(coords)
    if not points:
        return None
    lons = [p[0] for p in points]
    lats = [p[1] for p in points]
    return (round((min(lons) + max(lons)) / 2, 5),
            round((min(lats) + max(lats)) / 2, 5))


# Деревья из OSM: отдельные (natural=tree) и ряды (natural=tree_row). Ряд
# раскладывается на кроны через TREE_ROW_STEP_METERS — так аллея вдоль улицы
# рисуется, как у Яндекса, кружками, а не линией. Лицензия OSM (ODbL) это
# разрешает, в отличие от закрытых реестров. Выход — [(lon, lat)].
TREE_ROW_STEP_METERS = 7.0


def collect_parking_areas(source_path):
    """Парковки из экстракта местности — только для MVT (приложению не нужны)."""
    import parking
    return parking.collect_parking(source_path)


def collect_trees(source_path):
    trees = []
    if not source_path or not os.path.exists(source_path):
        return trees
    with open(source_path, encoding="utf-8") as handle:
        for line in handle:
            line = line.lstrip("\x1e").strip()
            if not line:
                continue
            feature = json.loads(line)
            if feature.get("properties", {}).get("natural") not in ("tree", "tree_row"):
                continue
            geometry = feature.get("geometry") or {}
            if geometry.get("type") == "Point":
                lon, lat = geometry["coordinates"][:2]
                trees.append((round(lon, 6), round(lat, 6)))
            elif geometry.get("type") == "LineString":
                for spot, _segment in _walk([tuple(p[:2]) for p in geometry["coordinates"]],
                                            TREE_ROW_STEP_METERS):
                    trees.append((round(spot[0], 6), round(spot[1], 6)))
    trees.sort()
    return trees


def collect_points(source_path):
    """Прочитать geojsonl узлов → список (kind, flags, [(lon, lat)]).

    Геометрия списком из одной точки, а не голой парой: дальше она проходит
    через те же tile_keys_of, encode и sort_key, что и дороги. Отдельная ветка
    ради одной координаты стоила бы больше, чем лишние скобки.
    """
    points = []
    if not source_path or not os.path.exists(source_path):
        return points
    with open(source_path, encoding="utf-8") as handle:
        for line in handle:
            line = line.lstrip("\x1e").strip()
            if not line:
                continue
            try:
                feature = json.loads(line)
            except ValueError:
                continue
            kind = point_kind(feature.get("properties") or {})
            if kind is None:
                continue
            geometry = feature.get("geometry") or {}
            if geometry.get("type") != "Point":
                continue
            coordinates = geometry.get("coordinates") or []
            if len(coordinates) < 2:
                continue
            properties = feature.get("properties") or {}
            painted = properties.get("road_marking") == "stop_line" or (
                kind == POINT_CROSSING and crossing_is_marked(properties))
            points.append((kind, PFLAG_PAINTED if painted else 0,
                           [(float(coordinates[0]), float(coordinates[1]))]))
    return points


def _cells_of(points, degrees):
    """Ячейки, которых касается ломаная, — вместе с промежуточными.

    Одних вершин мало: на прямом участке трассы соседние вершины отстоят на
    километры, и ячейки между ними остались бы пустыми. Точка, попавшая в
    такую ячейку, не нашла бы дорогу, лежащую прямо под ней.
    """
    keys = set()
    previous = None
    for lon, lat in points:
        keys.add(tile_key(lat, lon, degrees))
        if previous is not None:
            span = max(abs(lat - previous[1]), abs(lon - previous[0]))
            steps = int(span / (degrees / 2))
            for step in range(1, steps + 1):
                t = step / (steps + 1)
                keys.add(tile_key(previous[1] + (lat - previous[1]) * t,
                                  previous[0] + (lon - previous[0]) * t, degrees))
        previous = (lon, lat)
    return keys


def _neighbourhood(point, degrees):
    """Девять ячеек вокруг точки. Ключи те же, что у tile_key."""
    lon, lat = point
    row = int(math.floor((lat + 90) / degrees))
    column = int(math.floor((lon + 180) / degrees))
    return [f"{row + dr}_{column + dc}" for dr in (-1, 0, 1) for dc in (-1, 0, 1)]


def junction_nodes(roads):
    """Узлы графа, где сходятся три линии и больше.

    Считается по КОНЦАМ уже склеенных дорог: после merge_ways проходной узел
    исчез вместе со швом, а остались ровно перекрёстки и тупики. Тупик (одна
    линия) перекрёстком не считается.
    """
    degree = Counter()
    for road in roads:
        degree[_node(road[2][0])] += 1
        degree[_node(road[2][-1])] += 1
    return [(node[1] / SCALE, node[0] / SCALE)
            for node, count in degree.items() if count >= 3]


def attach_to_junctions(points, nodes, meters=POINT_JUNCTION_METERS):
    """Пересадить приперекрёстные точки в узел, к которому они относятся.

    Именно это, а не сведение соседей по радиусу, отвечает на вопрос «сколько
    светофоров рисовать»: четыре подъезда одного перекрёстка сходятся в один
    узел независимо от того, на сколько метров они разнесены, а два соседних
    перекрёстка остаются двумя, как бы близко они ни стояли.

    Побочная выгода: узел лежит РОВНО на пересечении нарисованных линий, то
    есть пиктограмма садится в перекрёсток без всякого магнита.
    """
    cells = defaultdict(list)
    for node in nodes:
        cells[tile_key(node[1], node[0], POINT_GRID_DEGREES)].append(node)

    attached, loose = {}, []
    for kind, flags, geometry in points:
        origin = geometry[0]
        if kind not in POINT_AT_JUNCTION:
            loose.append((kind, flags, geometry))
            continue
        best, best_distance = None, meters
        for key in _neighbourhood(origin, POINT_GRID_DEGREES):
            for node in cells.get(key, ()):
                distance = meters_between(origin, node)
                if distance < best_distance:
                    best, best_distance = node, distance
        if best is None:
            loose.append((kind, flags, geometry))
            continue
        attached[(kind, best)] = (kind, flags, [best])
    return list(attached.values()) + loose


def snap_points(points, roads, meters=POINT_SNAP_METERS):
    """Посадить точки на ось ближайшей улицы → (посаженные, отброшено).

    Садим на ТУ САМУЮ геометрию, которая поедет на телефон, — уже разрезанную,
    склеенную и упрощённую. Светофор, честно снятый с сырого OSM, на схеме
    оказался бы в стороне от нарисованной линии ровно настолько, насколько её
    сдвинуло упрощение, — и висел бы в воздухе рядом с дорогой.

    Не нашедший дороги в радиусе отбрасывается. Это не потеря: такой объект
    стоит у дороги, которую мы не рисуем (тропа, выезд с завода), и на схеме
    он был бы точкой в пустоте.
    """
    streets = [road for road in roads if road[0] <= POINT_MAX_CLASS]
    cells = defaultdict(list)
    for road in streets:
        for key in _cells_of(road[2], POINT_GRID_DEGREES):
            cells[key].append(road)

    snapped, dropped = [], 0
    for kind, flags, geometry in points:
        origin = geometry[0]
        has_hint = bool(kind == POINT_LANE_ARROWS and (flags & PFLAG_BEARING_HINT))
        hint_bearing = point_azimuth(flags) if has_hint else None
        best, best_distance, seen = None, meters, set()
        best_bearing, best_width, best_oneway = 0.0, 0.0, False
        for key in _neighbourhood(origin, POINT_GRID_DEGREES):
            for road in cells.get(key, ()):
                if id(road) in seen:
                    continue
                seen.add(id(road))
                candidate, bearing = _nearest_segment_on(origin, road[2])
                distance = meters_between(origin, candidate)
                if distance >= best_distance:
                    continue
                oneway = bool(road[1] & FLAG_ONEWAY)
                if has_hint:
                    diff = _angle_between(bearing, hint_bearing)
                    if oneway:
                        if diff > 45.0:
                            continue
                    else:
                        if min(diff, 180.0 - diff) > 45.0:
                            continue
                        if diff > 90.0:
                            bearing = (bearing + 180.0) % 360.0
                best, best_distance = candidate, distance
                best_bearing = bearing
                best_width = road_width_meters(road[0], lanes_of(road[1]))
                best_oneway = oneway
        if best is None:
            dropped += 1
            continue
        # Азимут и ширину знаем ровно здесь — дорогу мы только что нашли.
        # Дальше по конвейеру она уже не понадобится, и второй раз её никто
        # искать не будет.
        # Азимут и ширину ставим здесь, а всё, что лежит ВЫШЕ них, оставляем
        # как приехало: у стрелок полос там направления, и пересчёт посадки не
        # имеет права их стереть. Временный бит PFLAG_BEARING_HINT сбрасываем.
        above = (flags & ~((1 << PFLAG_TURNS_SHIFT) - 1)) & ~PFLAG_BEARING_HINT
        above = (above & ~PFLAG_ONEWAY) | (PFLAG_ONEWAY if best_oneway else 0)
        snapped.append((kind, point_flags(best_bearing, best_width) | above, [best]))
    return snapped, dropped


def cluster_points(points, meters=POINT_CLUSTER_METERS):
    """Свести соседей одного вида в один объект, стоящий в центре скопления.

    Не «первый победил»: на четырёхстороннем перекрёстке противоположные
    светофоры отстоят метров на двадцать пять и в пару не попадают, зато
    каждый попадает в пару с боковым. Правильный ответ — связная компонента:
    всё, что цепляется друг за друга, это один перекрёсток.

    Пиктограмма ставится в ЦЕНТР компоненты, а не на один из подъездов. Центр
    четырёх светофоров — середина перекрёстка, то есть ровно там, где водитель
    их и видит; любой отдельный подъезд сместил бы значок к одной стороне.

    Порядок обхода задан сортировкой, а не порядком строк в экстракте: иначе
    sha256 тайла менялся бы от перестановки строк, и телефоны перекачивали бы
    файл, в котором не изменилось ничего.
    """
    ordered = sorted(points, key=lambda item: (item[0],
                                               round(item[2][0][1] * SCALE),
                                               round(item[2][0][0] * SCALE)))
    cells = defaultdict(list)
    for index, (kind, _, geometry) in enumerate(ordered):
        origin = geometry[0]
        cells[tile_key(origin[1], origin[0], POINT_GRID_DEGREES)].append(index)

    parent = list(range(len(ordered)))

    def root(index):
        while parent[index] != index:
            parent[index] = parent[parent[index]]
            index = parent[index]
        return index

    for index, (kind, _, geometry) in enumerate(ordered):
        origin = geometry[0]
        for key in _neighbourhood(origin, POINT_GRID_DEGREES):
            if kind in POINT_NO_CLUSTER:
                continue
            for other in cells.get(key, ()):
                if other <= index or ordered[other][0] != kind:
                    continue
                if meters_between(origin, ordered[other][2][0]) <= meters:
                    a, b = root(index), root(other)
                    if a != b:
                        parent[max(a, b)] = min(a, b)

    groups = defaultdict(list)
    for index in range(len(ordered)):
        groups[root(index)].append(index)

    kept = []
    for head in sorted(groups):
        members = groups[head]
        kind, flags = ordered[head][0], ordered[head][1]
        lons = sorted(ordered[i][2][0][0] for i in members)
        lats = sorted(ordered[i][2][0][1] for i in members)
        centre = (sum(lons) / len(lons), sum(lats) / len(lats))
        kept.append((kind, flags, [centre]))
    return kept


# --- Поверхность дороги: контур полотна ------------------------------------


def _unit(dx, dy):
    length = math.hypot(dx, dy)
    return (0.0, 0.0) if length == 0 else (dx / length, dy / length)


def _lon_scale(points):
    return math.cos(math.radians(sum(p[1] for p in points) / len(points)))


def _shift(point, normal, half, scale):
    return (point[0] + normal[0] * half / scale, point[1] + normal[1] * half)


def _arc(point, first, second, half, scale, turn):
    """Дуга скругления на внешнем углу поворота.

    Только на ВНЕШНЕМ: на внутреннем дуга даёт петлю с обратным обходом, и
    заливка по чётности выест из полотна дырку ровно в месте поворота.
    """
    start = math.atan2(first[1], first[0])
    end = math.atan2(second[1], second[0])
    span = (end - start + math.pi) % (2 * math.pi) - math.pi
    if turn * span <= 0:
        return []
    steps = max(1, int(abs(math.degrees(span)) / SURFACE_ARC_STEP))
    out = []
    for step in range(1, steps):
        angle = start + span * step / steps
        out.append(_shift(point, (math.cos(angle), math.sin(angle)), half, scale))
    return out


def _line_cross(a, b, c, d):
    """Точка пересечения отрезков ab и cd и доли вдоль каждого, или None.
    Координаты — (lon, lat); для пересечения масштаб не важен: он одинаков
    по обеим осям для обеих прямых и на долю вдоль отрезка не влияет."""
    rx, ry = b[0] - a[0], b[1] - a[1]
    sx, sy = d[0] - c[0], d[1] - c[1]
    denominator = rx * sy - ry * sx
    if denominator == 0:
        return None
    qx, qy = c[0] - a[0], c[1] - a[1]
    t = (qx * sy - qy * sx) / denominator
    u = (qx * ry - qy * rx) / denominator
    return (a[0] + rx * t, a[1] + ry * t), t, u


def _side(points, half, scale):
    """Одна кромка полотна: осевая, отодвинутая влево на половину ширины.

    Внешний угол поворота скругляется дугой. Внутренний — СРЕЗАЕТСЯ в точке,
    где сходятся две сдвинутые кромки: иначе конец одной заходит за начало
    другой, кромка петляет, и заливка выедает из асфальта дыру. Так было у
    26 % контуров полотна Ташкента (замер 27.09.2026). Если кромки на коротких
    отрезках так и не сходятся в пределах своих отрезков, угол остаётся как
    был — такой контур потом режет surface_pieces.
    """
    segments = []
    for index in range(len(points) - 1):
        here, ahead = points[index], points[index + 1]
        along = _unit((ahead[0] - here[0]) * scale, ahead[1] - here[1])
        if along == (0.0, 0.0):
            continue
        normal = (-along[1], along[0])
        segments.append((here, normal, _shift(here, normal, half, scale),
                         _shift(ahead, normal, half, scale)))
    edge = []
    for position, (here, normal, start, end) in enumerate(segments):
        if position == 0:
            edge.append(start)
        else:
            previous_normal = segments[position - 1][1]
            turn = previous_normal[0] * normal[1] - previous_normal[1] * normal[0]
            # Левая кромка снаружи поворота, когда путь сворачивает ВПРАВО
            # (turn < 0). Прежнее условие в _arc — «turn * span <= 0» — не
            # отличало одно от другого: turn и span меряют один и тот же
            # поворот и всегда одного знака, так что дуга вставала и на
            # внутренний угол, где она и давала петлю.
            if turn < 0:
                edge.extend(_arc(here, previous_normal, normal, half, scale, turn))
                edge.append(start)
            else:
                crossing = _line_cross(segments[position - 1][2], edge[-1], start, end)
                if crossing and 0.0 <= crossing[1] <= 1.0 and 0.0 <= crossing[2] <= 1.0:
                    edge[-1] = crossing[0]
                else:
                    edge.append(start)
        edge.append(end)
    return edge


def road_contour(points, width):
    """Замкнутый контур проезжей части: осевая, раздутая на ширину.

    Торцы срезаны, а не скруглены, и это не упрощение: там, где улица упирается
    в перекрёсток, шов закрывает площадь узла (AREA_JUNCTION), а не заглушка.
    """
    if len(points) < 2 or width <= 0:
        return []
    scale = _lon_scale(points) or 1.0
    half = width / 2.0 / LAT_METERS
    left = _side(points, half, scale)
    right = _side(list(reversed(points)), half, scale)
    if not left or not right:
        return []
    return left + right


# Круг, которым закрывается стык двух кусков полотна: столько сторон, чтобы
# на ближнем зуме граней не было видно, и не больше — это вершины в тайле.
JOIN_DISC_SIDES = 16


def join_disc(point, width):
    """Круг радиусом в полширины вокруг вершины осевой — скругление стыка,
    ровно то, что делает line-join: round у линии той же ширины."""
    scale = _lon_scale([point]) or 1.0
    half = width / 2.0 / LAT_METERS
    return [_shift(point, (math.cos(2 * math.pi * i / JOIN_DISC_SIDES),
                           math.sin(2 * math.pi * i / JOIN_DISC_SIDES)), half, scale)
            for i in range(JOIN_DISC_SIDES)]


def surface_pieces(points, width):
    """Полотно улицы кусками, каждый из которых — честный многоугольник.

    Контур «осевая, раздутая на ширину» на внутренней стороне крутого изгиба
    перехлёстывает сам себя: сдвинутые отрезки пересекаются, и заливка такой
    фигуры выедает из асфальта дыру. Замерено 27.09.2026 по Ташкенту: так
    было у 26 % контуров полотна — это и были «пропуски» на снимке владельца.

    Поэтому: целиком, если контур чистый; иначе — самые длинные куски с
    чистым контуром (граница ищется делением пополам: удлинение куска
    перехлёст не убирает), а стык закрывается кругом в полширины.
    """
    if len(points) < 2 or width <= 0:
        return
    whole = road_contour(points, width)
    if len(whole) >= 3 and surface_check.defect(whole, shape_checks=False) is None:
        yield whole
        return
    last = len(points) - 1
    start = 0
    while start < last:
        lo, hi = start + 1, last
        best_end, best = start + 1, road_contour(points[start:start + 2], width)
        while lo <= hi:
            middle = (lo + hi) // 2
            trial = road_contour(points[start:middle + 1], width)
            if len(trial) >= 3 and surface_check.defect(trial, shape_checks=False) is None:
                best_end, best = middle, trial
                lo = middle + 1
            else:
                hi = middle - 1
        if len(best) >= 3 and surface_check.defect(best, shape_checks=False) is None:
            yield best
        if best_end < last:
            yield join_disc(points[best_end], width)
        start = best_end


def iter_surface(streets):
    """Полотно для каждой улицы. Вход — склеенные улицы merge_streets.

    Выдаёт ПО ОДНОЙ фигуре, а не списком: список всех контуров страны в память
    не влезает, и первый боевой прогон это доказал — ядро убило сборку.
    """
    for code, _flags, points, _name, width, _measured in streets:
        if code > SURFACE_MAX_CLASS:
            continue
        flags = AREA_FLAG_CLOSED | (min(code, SURFACE_CLASS_MASK)
                                    << SURFACE_CLASS_SHIFT)
        for ring in _surface_rings(points, width):
            yield (AREA_ROAD, flags, ring)


# Кольцо и петля съезда — замкнутая или почти замкнутая лента: её контур
# пересекает сам себя, ворота выбрасывают кусок, и на карте дыра на месте
# кольца (41.3584, 69.2145 — снимок 28.09.2026; 29 кусков в Ташкенте, 460 по
# стране). Брак не выбрасывается сразу: лента делится пополам по оси, и
# половины строятся заново — у половины кольца самопересечения нет.
SURFACE_SPLIT_DEPTH = 3


def _surface_rings(points, width, depth=0):
    rings = list(surface_pieces(points, width))
    if depth >= SURFACE_SPLIT_DEPTH or len(points) < 3:
        return rings
    if all(surface_check.defect(quantized(ring), shape_checks=False) is None for ring in rings):
        return rings
    middle = len(points) // 2
    return (_surface_rings(points[:middle + 1], width, depth + 1)
            + _surface_rings(points[middle:], width, depth + 1))


def build_surface(streets):
    return list(iter_surface(streets))


def surface_class(flags):
    return (flags >> SURFACE_CLASS_SHIFT) & SURFACE_CLASS_MASK


# --- Перекрёсток: площадь между кромками, а не круг -------------------------

# Проверено и отвергнуто: круг самой широкой дороги клинья между кромками не
# закрывает, и круглые торцы вместо срезанных тоже — 31 дырка против 30, в
# пределах шума. Дело не в торцах: площадь между кромками сходящихся дорог не
# принадлежит НИ ОДНОЙ из осевых, и накрыть её может только своя фигура.
MIN_JUNCTION_ARMS = 3
# Фаска подхода: на последних метрах перед узлом полотно расширяется.
FLARE_METERS = 8.0
FLARE_WIDEN_METERS = 1.5


def convex_hull(points):
    """Оболочка по Эндрю. Точки в градусах; долгота сжата по широте, иначе на
    сорок первой параллели оболочка выходит перекошенной на четверть."""
    unique = sorted(set(points))
    if len(unique) < 3:
        return list(unique)
    scale = _lon_scale(unique) or 1.0

    def cross(o, a, b):
        return (((a[0] - o[0]) * scale) * (b[1] - o[1])
                - (a[1] - o[1]) * ((b[0] - o[0]) * scale))

    def half(source):
        out = []
        for point in source:
            while len(out) > 1 and cross(out[-2], out[-1], point) <= 0:
                out.pop()
            out.append(point)
        return out[:-1]

    return half(unique) + half(list(reversed(unique)))


def _node_key(point):
    return (round(point[0] / SPOT_EPSILON), round(point[1] / SPOT_EPSILON))


class Leg(tuple):
    """Нога узла: (точка, направление наружу, ширина) и класс дороги атрибутом.

    Распаковывается в три поля, как раньше, — все прежние места чтения не
    меняются; класс нужен только бордюру угла (жёлтый у магистралей, как
    кромка их полотна). Нога из простого кортежа (тесты) класса не знает.
    """

    def __new__(cls, node, neighbour, width, code=None, link=False, bridge=False, far=None, length=None,
                piece=None, forward=True, name="", ring=False, tunnel=False, level_up=False):
        leg = super().__new__(cls, (node, neighbour, width))
        leg.code = code
        leg.link = link
        leg.bridge = bridge
        leg.tunnel = tunnel
        leg.level_up = level_up
        leg.ring = ring
        # Кусок большого кольца площади (mark_big_rings); None — не размечено.
        leg.big_ring = None
        # Другой конец куска (ключ узла) и длина куска, м: перемычку между
        # узлами одного перекрёстка видно по ним (cluster_junctions).
        leg.far = far
        leg.length = length
        leg.far_arms = 0
        # Ось куска (ссылка, не копия) и с какого конца нога: по ней бордюр
        # узла проверяется на полотно подхода (kerb_off_ribbons).
        leg.piece = piece
        leg.forward = forward
        leg.name = name
        return leg

    def path(self):
        """Ось куска от узла ноги к дальнему концу или None."""
        if self.piece is None or len(self.piece) < 2:
            return None
        return list(self.piece) if self.forward else list(reversed(self.piece))


# На каком расстоянии вдоль оси куска берём направление подхода перекрёстка:
# в OSM поворотные ленты часто подходят к узлу серией 1,5–2-метровых отрезков
# под углом 30–50° к проспекту (Навои × Лабзак). Направление по points[1]
# выстреливало «рогами» асфальта в тротуар; хорда на 12 м следует самой улице.
LEG_DIRECTION_METERS = 8.0
LEG_RING_DIRECTION_METERS = 6.0
LEG_CORNER_STOP_DEGREES = 55.0


def _leg_neighbour(points, forward, is_ring=False):
    """Точка вдоль оси куска на расстоянии до ~12 м для направления подхода."""
    seq = points if forward else list(reversed(points))
    if len(seq) < 2:
        return seq[0]
    reach = LEG_RING_DIRECTION_METERS if is_ring else LEG_DIRECTION_METERS
    if len(seq) == 2 or meters_between(seq[0], seq[1]) >= reach:
        return seq[1]
    walked = 0.0
    for i in range(1, len(seq)):
        a, b = seq[i - 1], seq[i]
        seg = meters_between(a, b)
        if walked + seg >= reach and seg > 0:
            t = (reach - walked) / seg
            return [a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t]
        walked += seg
        if i + 1 < len(seq) and walked >= 4.0 and _turn_degrees(a, b, seq[i + 1]) >= LEG_CORNER_STOP_DEGREES:
            return b
    return seq[-1]


def junction_arms(chains):
    """Что сходится в каждом узле сети: (точка, направление наружу, ширина)."""
    arms = defaultdict(list)
    for street, chain in chains:
        width = street[4]
        if street[0] > SURFACE_MAX_CLASS:
            continue
        is_ring = bool(street[1] & FLAG_RING)
        for piece in chain:
            points = piece[2]
            length = sum(meters_between(a, b) for a, b in zip(points, points[1:]))
            for node, neighbour, far, forward in (
                (points[0], _leg_neighbour(points, True, is_ring), points[-1], True),
                (points[-1], _leg_neighbour(points, False, is_ring), points[0], False),
            ):
                arms[_node_key(node)].append(Leg(node, neighbour, width, street[0],
                                                 bool(street[1] & FLAG_LINK),
                                                 bool(street[1] & FLAG_BRIDGE),
                                                 _node_key(far), length, points, forward, street[3] or "",
                                                 ring=is_ring,
                                                 tunnel=bool(street[1] & FLAG_TUNNEL),
                                                 level_up=bool(street[1] & FLAG_LEVEL_UP)))
    # Сколько ног у дальнего конца: подход к соседнему узлу не заходит за
    # середину куска, иначе площади двух узлов ложатся внахлёст (union_outline).
    for legs in arms.values():
        for leg in legs:
            leg.far_arms = len(arms.get(leg.far, ()))
    return arms


def _edge_points(node, neighbour, width, scale, back=0.0):
    """Две кромки дороги в узле: центр ± половина ширины поперёк направления."""
    along = _unit((neighbour[0] - node[0]) * scale, neighbour[1] - node[1])
    if along == (0.0, 0.0):
        return []
    across = (-along[1], along[0])
    half = width / 2.0 / LAT_METERS
    step = back / LAT_METERS
    base = (node[0] + along[0] * step / scale, node[1] + along[1] * step)
    return [_shift(base, across, half, scale),
            _shift(base, (-across[0], -across[1]), half, scale)]


# Ближе этого два узла принадлежат ОДНОМУ перекрёстку.
#
# Пересечение двух проспектов с раздельными проезжими — это не один узел, а
# четыре и больше: у каждой проезжей свой конец. Оболочка, построенная по
# каждому узлу отдельно, накрывает четыре пятачка, а середина между ними не
# принадлежит ни одному — и остаётся чёрной дырой ровно в центре перекрёстка.
#
# Тридцать пять метров — по замеру: между проезжими проспекта 8–40 метров
# (тот же порог, что у разделительной), а до соседнего перекрёстка в городской
# сетке заметно дальше.
JUNCTION_CLUSTER_METERS = 35.0
# Шире этого (диагональ рамки узлов) перекрёсток не бывает: крупнейшие
# перекрёстки Ташкента — 60–80 м между стоп-линиями.
JUNCTION_CLUSTER_MAX_SPAN = 90.0


def _is_major_node(legs):
    """В узле сходятся хотя бы две магистральные ленты (шире JUNCTION_MIN_WIDEST)."""
    return sum(1 for leg in legs if leg[2] >= JUNCTION_MIN_WIDEST_METERS) >= 2


# Узлы-близнецы одного перекрёстка: связаны прямым куском не длиннее этого, и в
# каждом сходятся три и больше улиц не ниже третьего класса. Пересечение двух
# проспектов с лентами по 7–8 м (Дурмон йули × Зиёлилар, Муминова, 23.10.2026)
# — четыре узла в 13–15 м друг от друга, но магистральным (две ленты шире 9 м)
# был один: узлы не сводились, и на месте перекрёстка лежали четыре фигуры
# внахлёст — рваный край, а бордюр каждой шёл по асфальту соседней.
# Двор в 22 м от перекрёстка (Каратош × Бешёгоч) сюда не попадает: у узла
# двора старших ног две.
JUNCTION_TWIN_METERS = 25.0
JUNCTION_TWIN_MAX_CLASS = 5


def _is_crossing_node(legs):
    # Вливание съезда в улицу — не узел-близнец: стянутые к перекрёстку, такие
    # узлы в 25 м по каждой улице давали объединение лент со срезанными
    # хордой углами поверх островков (Нурафшон × Карасарай, 41.3417, 69.2420).
    return sum(1 for leg in legs
               if getattr(leg, "code", None) is not None and leg.code <= JUNCTION_TWIN_MAX_CLASS) >= 3 \
        and not _is_slip_merge(legs)


# Съезд вливается в улицу под углом до этого; поперечная улица — под 60–120°.
SLIP_MERGE_MAX_DEGREES = 50.0


def _is_slip_merge(legs):
    """Улица насквозь и только узкие съезды, вливающиеся в неё острым углом —
    при любой ширине улицы (у _joins_cluster — только магистральной)."""
    if len(legs) < 3:
        return False
    headings = [_leg_heading(leg) for leg in legs]
    for i in range(len(legs)):
        for j in range(i + 1, len(legs)):
            if _angle_between(headings[i], headings[j]) < 180.0 - THROUGH_MAX_TURN_DEGREES:
                continue
            narrow = min(legs[i][2], legs[j][2])
            rest = [k for k in range(len(legs)) if k not in (i, j)]
            # Съезды — по одну сторону кривой сквозной улицы (i, j): косая
            # поперечная улица уходит от узла в оба сектора, и это перекрёсток.
            span = (headings[j] - headings[i]) % 360.0
            sides = {((headings[k] - headings[i]) % 360.0) < span for k in rest}
            if len(sides) == 1 and all(
                    legs[k][2] < narrow and min(_angle_between(headings[k], headings[i]),
                                                _angle_between(headings[k], headings[j])) < SLIP_MERGE_MAX_DEGREES
                    for k in rest):
                return True
    return False


def _twin_links(spots):
    """Пары индексов spots, связанных коротким куском между узлами-перекрёстками."""
    index = {key: i for i, (key, _legs) in enumerate(spots)}
    pairs = set()
    for i, (key, legs) in enumerate(spots):
        if not _is_crossing_node(legs):
            continue
        for leg in legs:
            far = getattr(leg, "far", None)
            length = getattr(leg, "length", None)
            if far is None or far == key or length is None or length > JUNCTION_TWIN_METERS:
                continue
            if leg.code is None or leg.code > JUNCTION_TWIN_MAX_CLASS:
                continue
            j = index.get(far)
            if j is not None and _is_crossing_node(spots[j][1]):
                pairs.add((min(i, j), max(i, j)))
    return sorted(pairs)


# Примыкание съезда острым углом (лента насквозь плюс узкий отросток уже
# этого угла к ней) — не ядро перекрёстка, хоть лента и магистральная. Чорсу
# (07.10.2026): узлы съездов в 25–50 м от центра сводились в кластер, контур
# по устьям выходил «крыльями» и отбраковывался, узел рассыпался на пятачки,
# асфальт вылезал за зебры. Где контур кластера не вышел, такие узлы
# отделяются (_junction_figures).
SLIP_MAX_DEGREES = 35.0
THROUGH_MAX_TURN_DEGREES = 30.0


def _leg_heading(leg):
    node, neighbour, _width = leg
    scale = math.cos(math.radians(node[1]))
    return math.degrees(math.atan2(neighbour[1] - node[1], (neighbour[0] - node[0]) * scale))


def _angle_between(a, b):
    return abs((a - b + 180.0) % 360.0 - 180.0)


def _joins_cluster(legs):
    """Ядро ли это перекрёстка (а не примыкание съезда к ленте)."""
    if not _is_major_node(legs):
        return False
    # Шов из двух концов — не съезд. Отделять швы пробовали: площадь
    # перекрёстка распадалась на заплатки, и их центры сбивали стоп-линии
    # (Навои, 07.10.2026: линия перед узлом уезжала к переходу за 45 м до него).
    if len(legs) < 3:
        return True
    headings = [_leg_heading(leg) for leg in legs]
    wide = [i for i, leg in enumerate(legs) if leg[2] >= JUNCTION_MIN_WIDEST_METERS]
    for i in wide:
        for j in wide:
            if j <= i or _angle_between(headings[i], headings[j]) < 180.0 - THROUGH_MAX_TURN_DEGREES:
                continue
            rest = [k for k in range(len(legs)) if k not in (i, j)]
            if all(legs[k][2] < JUNCTION_MIN_WIDEST_METERS
                   and min(_angle_between(headings[k], headings[i]),
                           _angle_between(headings[k], headings[j])) < SLIP_MAX_DEGREES
                   for k in rest):
                return False
    return True


def _node_level(legs):
    """Уровень узла: «тоннель» / «земля» / «мост» / «ярус2», None — стык уровней."""
    def _lvl(leg):
        if getattr(leg, "tunnel", False):
            return "тоннель"
        if getattr(leg, "bridge", False):
            return "ярус2" if getattr(leg, "level_up", False) else "мост"
        return "земля"
    levels = {_lvl(leg) for leg in legs}
    return next(iter(levels)) if len(levels) == 1 else None


def _other_levels(one, other):
    """Узел на эстакаде и узел на земле под ней — разные уровни: сведённые по
    расстоянию, они давали ложный перекрёсток с площадью под эстакадой
    (Бабура над Малой кольцевой, 41.26922, 69.26110)."""
    a, b = _node_level(one), _node_level(other)
    return a is not None and b is not None and a != b


def _seam_ends(legs):
    """Ключи дальних концов ног стыка двух лент или None: не стык или концы
    неизвестны (ноги без far — тогда стык сводится по близости, как раньше)."""
    if len(legs) != 2:
        return None
    ends = [getattr(leg, "far", None) for leg in legs]
    return None if None in ends else ends


def _seam_walk(spots, index, seams, start, leg):
    """От стыка start по ноге leg через стыки подряд: (индекс узла-не-стыка
    или None, пройденные стыки, метров)."""
    prev, far = spots[start][0], leg.far
    walked, travelled = [], getattr(leg, "length", None) or 0.0
    while True:
        j = index.get(far)
        if j is None or j == start or j in walked:
            return None, walked, travelled
        if j not in seams:
            return j, walked, travelled
        onward = [other for other in spots[j][1] if other.far != prev]
        if len(onward) != 1:
            return None, walked, travelled
        walked.append(j)
        prev, far = spots[j][0], onward[0].far
        travelled += getattr(onward[0], "length", None) or 0.0


def _attach_seams(spots, seams, root, unite):
    """Стык входит в перекрёсток только по связи с его узлами.

    Простой стык (без заплатки) — если он лежит на куске между двумя узлами
    одного перекрёстка: тогда он часть его площади. Стык со сменой ширины или
    изломом — ещё и если соседний по ленте узел перекрёстка ближе порога
    сведения: заплатка на нём — край площади узла. Стык, не связанный с
    перекрёстком (дорога под ним, лента за ним), остаётся своим узлом.
    """
    index = {key: i for i, (key, _legs) in enumerate(spots)}
    for i in sorted(seams):
        legs = spots[i][1]
        if not _is_major_node(legs):
            continue
        walks = [_seam_walk(spots, index, seams, i, leg) for leg in legs]
        ends = [end for end, _walked, _metres in walks]
        if None not in ends and root(ends[0]) == root(ends[1]) \
                and sum(metres for _e, _w, metres in walks) <= JUNCTION_CLUSTER_MAX_SPAN:
            for j in [i] + walks[0][1] + walks[1][1]:
                unite(ends[0], j)
            continue
        if not _seam_needs_patch(legs):
            continue
        near = sorted((meters_between(legs[0][0], spots[end][1][0][0]), end) for end, walked, _m in walks
                      if end is not None and not walked)
        for metres, end in near:
            if metres <= JUNCTION_CLUSTER_METERS and _is_major_node(spots[end][1]) \
                    and not _other_levels(legs, spots[end][1]):
                unite(end, i)
                break


def cluster_junctions(arms):
    """Свести узлы одного перекрёстка вместе. Возвращает список списков ног."""
    # Берём и узлы с ДВУМЯ концами, а не только перекрёстки.
    #
    # Там, где две ленты одной улицы стыкуются, у контуров срезанные торцы, и
    # если ленты подходят под разными углами или разной ширины — между
    # торцами остаётся клин пустоты. Это не перекрёсток, заливать его целиком
    # незачем, но и оставлять дырой нельзя: замерено, таких стыков в центре
    # были сотни.
    spots = [(key, arms[key]) for key in sorted(arms)
             if len(arms[key]) >= 2]
    parent = list(range(len(spots)))

    def root(i):
        while parent[i] != i:
            parent[i] = parent[parent[i]]
            i = parent[i]
        return i

    # Рамка каждого кластера: сведение транзитивно, и цепочка узлов в 25 м
    # друг от друга (разворот между направлениями, съезды) склеивалась в
    # «перекрёсток» длиной 160 м поперёк обоих направлений Малой кольцевой
    # (06.10.2026). Кластер не растёт шире JUNCTION_CLUSTER_MAX_SPAN.
    boxes = [(legs[0][0][0], legs[0][0][1], legs[0][0][0], legs[0][0][1]) for _key, legs in spots]

    def span(box):
        return meters_between((box[0], box[1]), (box[2], box[3]))

    def unite(a, b):
        ra, rb = root(a), root(b)
        if ra != rb:
            one, two = boxes[ra], boxes[rb]
            merged = (min(one[0], two[0]), min(one[1], two[1]), max(one[2], two[2]), max(one[3], two[3]))
            if span(merged) > JUNCTION_CLUSTER_MAX_SPAN:
                return
            keep, drop = min(ra, rb), max(ra, rb)
            parent[drop] = keep
            boxes[keep] = merged

    # Сетка по клеткам размером с порог: перебор всех пар квадратичен, а узлов
    # в стране сотни тысяч.
    cell = JUNCTION_CLUSTER_METERS / LAT_METERS
    buckets = defaultdict(list)
    for index, (_key, legs) in enumerate(spots):
        node = legs[0][0]
        buckets[(int(node[0] / cell), int(node[1] / cell))].append(index)
    seams = {index for index, (_key, legs) in enumerate(spots) if _seam_ends(legs) is not None}
    for (bx, by), here in buckets.items():
        neighbours = []
        for dx in (0, 1):
            for dy in (-1, 0, 1):
                if dx == 0 and dy < 0:
                    continue
                neighbours.extend(buckets.get((bx + dx, by + dy), ()))
        for one in here:
            for other in neighbours:
                # Порядок индексов — только внутри своей клетки: у соседней
                # клетки сверху узел западнее имеет меньший индекс, и пара
                # прежним «one >= other» не проверялась вовсе.
                if one == other or (one > other and other in here):
                    continue
                # Стык лент сводится не по близости, а по связи (ниже): рядом
                # с перекрёстком проходит и чужая дорога — улица в тоннеле под
                # ним (Айбек над Малой кольцевой, 41.2913, 69.2843), и стык
                # той же ленты за перекрёстком, тянувший площадь узла вдоль
                # проспекта (ТКАД у Охангарабо, 41.2454, 69.3439).
                if one in seams or other in seams:
                    continue
                if meters_between(spots[one][1][0][0],
                                  spots[other][1][0][0]) > JUNCTION_CLUSTER_METERS:
                    continue
                # Сводим только узлы магистралей. Дворовое примыкание в 22 м от
                # перекрёстка затягивалось в его кластер, и площадь узла
                # растягивалась треугольником вдоль жилой улицы (Каратош ×
                # Бешёгоч, 05.10.2026). Двор остаётся своим маленьким узлом.
                if _is_major_node(spots[one][1]) and _is_major_node(spots[other][1]) \
                        and not _other_levels(spots[one][1], spots[other][1]):
                    unite(one, other)
    for one, other in _twin_links(spots):
        unite(one, other)
    _attach_seams(spots, seams, root, unite)

    groups = {}
    for index, (_key, legs) in enumerate(spots):
        groups.setdefault(root(index), []).extend(legs)
    return [groups[key] for key in sorted(groups)]


# Ленты сходятся ровно — заливать нечего. Метр разницы в ширине и пятнадцать
# градусов поворота: ниже этого торцы совпадают, и клина не видно.
SEAM_WIDTH_METERS = 1.0
SEAM_TURN_DEGREES = 15.0


def _seam_needs_patch(legs):
    """Нужна ли заплатка на стыке двух лент."""
    if len(legs) != 2:
        return False
    (node_a, ahead_a, width_a), (node_b, ahead_b, width_b) = legs
    if abs(width_a - width_b) >= SEAM_WIDTH_METERS:
        return True
    # НОЛЬ — ленты идут насквозь, торцы совпадают; угол и есть излом.
    #
    # Первая версия сравнивала со 180° и объявляла изломом каждый прямой
    # стык: обе соседние вершины смотрят НАРУЖУ от узла, и у сквозной ленты
    # угол между ними равен нулю, а не развёрнутому.
    return _turn_between(ahead_a, node_a, ahead_b) >= SEAM_TURN_DEGREES


# Насколько оболочка заходит вглубь подхода, в ширинах дороги.
#
# Подобрано ЗАМЕРОМ, а не на глаз. Дыры — непокрытые точки, окружённые
# асфальтом с трёх сторон:
#
#   заход ×1,0 — 15 % перекрёстков с дырами, площадь вдвое больше ожидаемой
#   заход ×1,5 — 10 %, площадь втрое
#   заход ×2,0 —  8 %, площадь впятеро
#   заход ×3,0 —  7 %, площадь всемеро
#
# Полтора — там, где кривая ломается: дальше платим площадью втрое дороже за
# каждый следующий процент, а лишняя площадь это асфальт на тротуаре.
JUNCTION_REACH = 1.5

# Потолок площади оболочки, в квадратах самой широкой дороги.
#
# Замер нашёл кластеры, где оболочка в 55 раз больше ожидаемой: узлы свелись
# через полквартала, и выпуклая оболочка залила асфальтом двор целиком. Такой
# кластер разбираем обратно на отдельные узлы — лучше шов, чем двор под
# асфальтом.
JUNCTION_MAX_AREA = 12.0
# Площадь сама по себе клин не ловит: у правильного креста 25 м оболочка по
# замыслу заходит на подходы и тянет на семь квадратов ширины, а клин Навои ×
# Лабзак (27.09.2026, 5 309 м², улица входит под острым углом) — на восемь с
# половиной. Отличает их ДОЛЯ оболочки, которую не покрывают сами дороги: у
# креста это скруглённые углы, у клина — земля между улицами.
JUNCTION_MAX_UNCOVERED = 0.35
# Дальше этого от центра перекрёстка (в ширинах самой широкой дороги, плюс
# разброс сведённых узлов) асфальт — уже подход, и его рисует линия дороги.
# Оболочка обрезается кругом: клин земли между сходящимися улицами (Навои ×
# Лабзак) остаётся землёй, а подходы — по-прежнему заходят в узел.
JUNCTION_REACH_WIDTHS = 1.2
JUNCTION_DISC_SIDES = 32
# Шаг сетки, по которой меряется непокрытая доля, и запас к полуширине дороги.
JUNCTION_COVER_STEP_METERS = 3.0
JUNCTION_COVER_SLACK_METERS = 1.0
#
# Узел пишется только там, где сходится хоть одна дорога шире этого. Стиль
# телефона красит площадь узла цветом проспекта, и на перекрёстке дворовых
# проездов она читалась серым ромбом поверх тёмных улиц. Там стык закрывает
# сама линия со скруглённым концом — MapLibre рисует каймы и полотна в два
# прохода, шва не бывает.
JUNCTION_MIN_WIDEST_METERS = 9.0


def _hull_of(legs):
    """Оболочка кромок группы ног. Пустой список — фигуры нет."""
    scale = _lon_scale([legs[0][0]]) or 1.0
    edges = []
    for node, neighbour, width in legs:
        edges.extend(_edge_points(node, neighbour, width, scale))
        reach = min(width * JUNCTION_REACH,
                    meters_between(node, neighbour) * 0.9)
        if reach > 1.0:
            edges.extend(_edge_points(node, neighbour, width, scale, back=reach))
    ring = convex_hull(edges)
    return ring if len(ring) >= 3 else []


# Скругление въезда в перекрёсток.
#
# Оболочка кромок даёт ПРАВИЛЬНУЮ площадь, но с острыми углами: в жизни угол
# между двумя улицами скруглён бордюром, и именно это отличает нарисованный
# перекрёсток от настоящего сильнее всего остального.
#
# Радиус не выдумываем: он не имеет права съесть проезжую часть, поэтому берём
# половину ширины САМОЙ УЗКОЙ ноги узла и ограничиваем сверху. Двор к проспекту
# получит маленький радиус, два проспекта — большой, и оба останутся честными.
KERB_RADIUS_MIN = 2.0
KERB_RADIUS_MAX = 10.0
# Дуга приближается квадратичной кривой Безье через сам угол. Это парабола, а
# не окружность, но отклонение на наших радиусах меньше допуска упрощения
# (4 м): проверено тестом, а не на глаз.
#
# Точек на угол — ОДНА, и это замер, а не экономия из принципа. На 5 987
# настоящих перекрёстках центра Ташкента:
#
#   одна точка  — вершин ×3,1, набор «d» тяжелее на 26 %
#   две точки   — вершин ×4,0, тяжелее на 38 %
#   три точки   — вершин ×4,9, тяжелее на 51 %
#
# Разницу между одной и двумя на экране телефона (55 метров на высоту) видно
# только рядом с вершинами, и она не стоит двенадцати процентов веса.
KERB_ARC_STEPS = 1
# Почти прямой угол скруглять нечего: там нет угла.
KERB_STRAIGHT_DEGREES = 12.0


def round_corners(ring, radius, scale, steps=KERB_ARC_STEPS):
    """Скруглить углы кольца бордюрным радиусом. Кольцо → кольцо.

    Срез считается по касательным: t = R / tan(θ/2), но не больше половины
    каждой из соседних сторон — иначе соседние скругления съедят друг друга и
    кольцо вывернется.
    """
    if radius <= 0 or len(ring) < 4:
        return ring
    points = ring[:-1] if ring[0] == ring[-1] else list(ring)
    if len(points) < 3:
        return ring
    straight = math.radians(180.0 - KERB_STRAIGHT_DEGREES)
    out = []
    for i, point in enumerate(points):
        before = points[i - 1]
        after = points[(i + 1) % len(points)]
        one = ((before[0] - point[0]) * scale, before[1] - point[1])
        two = ((after[0] - point[0]) * scale, after[1] - point[1])
        len_one = math.hypot(*one)
        len_two = math.hypot(*two)
        if len_one <= 0 or len_two <= 0:
            out.append(point)
            continue
        one = (one[0] / len_one, one[1] / len_one)
        two = (two[0] / len_two, two[1] / len_two)
        cosine = max(-1.0, min(1.0, one[0] * two[0] + one[1] * two[1]))
        angle = math.acos(cosine)
        if angle >= straight or angle <= 1e-6:
            out.append(point)
            continue
        # ВСЁ В МЕТРАХ, и только в конце — обратно в градусы.
        #
        # Длины сторон здесь в градусах (с поправкой на долготу), радиус — в
        # метрах. Смешать их значит получить срез в доли миллиметра: угол
        # «скруглится» на 0,2 мм, и все проверки, кроме числовой, это
        # пропустят. Ровно так и вышло с первого раза.
        cut = min(radius / math.tan(angle / 2),
                  len_one * 111_320.0 / 2, len_two * 111_320.0 / 2) / 111_320.0
        if cut <= 0:
            out.append(point)
            continue
        start = (point[0] + one[0] * cut / scale, point[1] + one[1] * cut)
        end = (point[0] + two[0] * cut / scale, point[1] + two[1] * cut)
        out.append(start)
        for step in range(1, steps + 1):
            t = step / (steps + 1)
            back = (1 - t) * (1 - t)
            mid = 2 * (1 - t) * t
            fore = t * t
            out.append((back * start[0] + mid * point[0] + fore * end[0],
                        back * start[1] + mid * point[1] + fore * end[1]))
        out.append(end)
    out.append(out[0])
    return out


def kerb_radius(legs):
    """Радиус бордюра узла: половина ширины самой узкой ноги, в пределах."""
    if not legs:
        return 0.0
    narrow = min(leg[2] for leg in legs)
    return max(KERB_RADIUS_MIN, min(KERB_RADIUS_MAX, narrow / 2))


# Радиус угла в контуре по устьям — по ДВУМ дорогам этого угла, а не по самой
# узкой ноге всего узла. Узкой ногой узла бывает внутренняя связка между
# лентами (4,6 м у Нурафшон × Фаробий), и по ней все четыре угла двух
# проспектов скруглялись на 2,3 м — острые углы со ступенькой (18.10.2026).
# Дуга контура по устьям — галтель: она ДОБАВЛЯЕТ асфальт в угол квартала и
# полотна не съедает, поэтому радиус может быть больше половины ширины.
# Доля — по замеру у проспектов Ташкента (скругление 8–12 м при лентах 9–12 м).
KERB_CORNER_SHARE = 0.75
# Магистраль (trunk…secondary): бордюр угла жёлтый, как кромка её полотна.
KERB_MAJOR_MAX_CLASS = 4


def corner_radius(width_a, width_b):
    """Радиус бордюра угла между двумя подходами, м."""
    return max(KERB_RADIUS_MIN, min(KERB_RADIUS_MAX, KERB_CORNER_SHARE * min(width_a, width_b)))


def _hull_fits(legs, ring):
    want = max(leg[2] for leg in legs) ** 2
    if want > 0 and abs(signed_area_meters(ring)) > want * JUNCTION_MAX_AREA:
        return False
    return uncovered_share(legs, ring) <= JUNCTION_MAX_UNCOVERED


def clip_to_reach(legs, ring):
    """Оболочка узла ∩ круг досягаемости перекрёстка (Сазерленд — Ходжмен:
    круг выпуклый, а для выпуклого отсекателя форма субъекта не важна)."""
    if len(ring) < 3 or not legs:
        return ring
    nodes = [leg[0] for leg in legs]
    centre = (sum(p[0] for p in nodes) / len(nodes), sum(p[1] for p in nodes) / len(nodes))
    kx = LAT_METERS * math.cos(math.radians(centre[1]))
    spread = max(math.hypot((p[0] - centre[0]) * kx, (p[1] - centre[1]) * LAT_METERS)
                 for p in nodes)
    radius = JUNCTION_REACH_WIDTHS * max(leg[2] for leg in legs) + spread
    clipper = [(centre[0] + radius * math.cos(2 * math.pi * i / JUNCTION_DISC_SIDES) / kx,
                centre[1] + radius * math.sin(2 * math.pi * i / JUNCTION_DISC_SIDES) / LAT_METERS)
               for i in range(JUNCTION_DISC_SIDES)]
    subject = list(ring)
    if len(subject) > 1 and subject[0] == subject[-1]:
        subject.pop()
    # Обход отсекателя — против часовой (как построен круг); «внутри» — слева.
    for i in range(len(clipper)):
        a, b = clipper[i], clipper[(i + 1) % len(clipper)]

        def left(p):
            return (b[0] - a[0]) * (p[1] - a[1]) - (b[1] - a[1]) * (p[0] - a[0]) >= 0

        def cut(p, q):
            crossing = _line_cross(p, q, a, b)
            return crossing[0] if crossing else q

        out = []
        for j in range(len(subject)):
            here, ahead = subject[j], subject[(j + 1) % len(subject)]
            if left(ahead):
                if not left(here):
                    out.append(cut(here, ahead))
                out.append(ahead)
            elif left(here):
                out.append(cut(here, ahead))
        subject = out
        if len(subject) < 3:
            return []
    return subject


def uncovered_share(legs, ring):
    """Какая доля оболочки узла лежит вне полотна его дорог.

    Сетка с шагом JUNCTION_COVER_STEP_METERS по рамке оболочки; точка внутри
    оболочки считается покрытой, если она не дальше полуширины (плюс запас) от
    оси хоть одной ноги. Нога — отрезок от узла к соседней вершине.
    """
    if len(ring) < 3 or not legs:
        return 0.0
    lat0 = legs[0][0][1]
    kx = LAT_METERS * math.cos(math.radians(lat0))
    origin = legs[0][0]

    def local(point):
        return ((point[0] - origin[0]) * kx, (point[1] - origin[1]) * LAT_METERS)

    shape = [local(p) for p in ring]
    segments = []
    for leg in legs:
        node, neighbour, width = leg
        reach = width / 2.0 + JUNCTION_COVER_SLACK_METERS
        path = leg.path() if hasattr(leg, "path") else None
        if path and len(path) >= 2:
            walked = 0.0
            for a, b in zip(path, path[1:]):
                seg = meters_between(a, b)
                if walked >= UNION_MOUTH_MAX_METERS:
                    break
                if walked + seg > UNION_MOUTH_MAX_METERS and seg > 0:
                    t = (UNION_MOUTH_MAX_METERS - walked) / seg
                    b = (a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t)
                segments.append((local(a), local(b), reach))
                walked += seg
        else:
            segments.append((local(node), local(neighbour), reach))
    xs = [p[0] for p in shape]
    ys = [p[1] for p in shape]
    inside = covered = 0
    step = JUNCTION_COVER_STEP_METERS
    y = min(ys) + step / 2
    while y < max(ys):
        x = min(xs) + step / 2
        while x < max(xs):
            if _point_in_ring((x, y), shape):
                inside += 1
                for a, b, reach in segments:
                    if _distance_to_segment((x, y), a, b) <= reach:
                        covered += 1
                        break
            x += step
        y += step
    return 0.0 if inside == 0 else 1.0 - covered / inside


def _point_in_ring(point, ring):
    x, y = point
    inside = False
    j = len(ring) - 1
    for i in range(len(ring)):
        xi, yi = ring[i]
        xj, yj = ring[j]
        if (yi > y) != (yj > y) and x < (xj - xi) * (y - yi) / (yj - yi) + xi:
            inside = not inside
        j = i
    return inside


def _distance_to_segment(p, a, b):
    ax, ay = b[0] - a[0], b[1] - a[1]
    length = ax * ax + ay * ay
    if length == 0:
        return math.hypot(p[0] - a[0], p[1] - a[1])
    t = max(0.0, min(1.0, ((p[0] - a[0]) * ax + (p[1] - a[1]) * ay) / length))
    return math.hypot(p[0] - a[0] - ax * t, p[1] - a[1] - ay * t)


# Контур узла по подходам (а не выпуклая оболочка).
#
# Оболочка между двумя дорогами срезает угол прямой хордой и заливает
# асфальтом то, что в жизни тротуар, — узел читается кляксой (Навои ×
# Фуркат, 06.10.2026). Настоящий перекрёсток: у каждого подхода устье
# (поперёк дороги), между соседними подходами — кромки дорог и ВОГНУТАЯ
# дуга бордюра. Подходы почти параллельны (две ленты одного проспекта) —
# устья соединяются прямо, разделительная ложится поверх.
MOUTH_MIN_METERS = 2.0
MOUTH_PARALLEL_DEGREES = 20.0
MOUTH_ARC_STEP_DEGREES = 15.0
MOUTH_MAX_TANGENT_METERS = 30.0
# Насколько узлы лент одной группы могут стоять вразбег вдоль улицы: дальше
# общее устье залило бы ближнюю ленту на полквартала — контур не годится.
MOUTH_GROUP_STAGGER_METERS = 20.0


def mouth_outline(legs, kerbs=None, uniform=False):
    """Кольцо узла по устьям подходов с дугами бордюра или None (не вышло).

    kerbs (список) — сюда кладутся бордюры углов: (магистральный?, линия от
    устья через дугу к устью соседа), асфальт по ходу линии слева. Только
    если контур вышел; вызывающий берёт их, лишь когда контур принят.
    uniform — один радиус на все углы (kerb_radius узла), как до 18.10.2026:
    запасной ход, когда с радиусами по углам контур не вышел.
    """
    nodes = {}
    for node, _neighbour, _width in legs:
        nodes[_node_key(node)] = node
    centre = (sum(p[0] for p in nodes.values()) / len(nodes),
              sum(p[1] for p in nodes.values()) / len(nodes))
    kx = LAT_METERS * math.cos(math.radians(centre[1]))

    def xy(p):
        return ((p[0] - centre[0]) * kx, (p[1] - centre[1]) * LAT_METERS)

    def back(p):
        return (centre[0] + p[0] / kx, centre[1] + p[1] / LAT_METERS)

    span = max((math.hypot(*xy(p)) for p in nodes.values()), default=0.0) * 2
    others = [xy(p) for p in nodes.values()]
    approaches = []
    seen = set()
    for leg in legs:
        node, neighbour, width = leg
        n, q = xy(node), xy(neighbour)
        d = _unit(q[0] - n[0], q[1] - n[1])
        if d == (0.0, 0.0):
            continue
        # Внутренний кусок кластера (к другому его узлу) — не подход.
        internal = False
        for m in others:
            vx, vy = m[0] - n[0], m[1] - n[1]
            dist = math.hypot(vx, vy)
            if 0.5 < dist <= span + 5 and (vx * d[0] + vy * d[1]) / dist > math.cos(math.radians(15)):
                internal = True
                break
        # Ведёт к центру узла — связка внутри перекрёстка, а не подход.
        if math.hypot(*n) > 3.0 and (n[0] * d[0] + n[1] * d[1]) / math.hypot(*n) < -0.3:
            internal = True
        key = (round(n[0], 1), round(n[1], 1), round(d[0], 2), round(d[1], 2))
        if internal or key in seen:
            continue
        seen.add(key)
        # Порядок вокруг узла — по месту устья, а не по направлению: в
        # кластере подходы выходят из разных точек.
        probe = (n[0] + d[0] * (span / 2 + 15), n[1] + d[1] * (span / 2 + 15))
        approaches.append({"n": n, "d": d, "half": width / 2.0,
                           "angle": math.atan2(probe[1], probe[0]),
                           "heading": math.atan2(d[1], d[0]),
                           "code": getattr(leg, "code", None)})
    if len(approaches) < 2:
        return None
    approaches.sort(key=lambda a: a["angle"])

    def edge(a, side):
        # side +1 — левая кромка (против часовой от хода наружу), −1 — правая.
        nx, ny = -a["d"][1] * side, a["d"][0] * side
        return (a["n"][0] + nx * a["half"], a["n"][1] + ny * a["half"])

    # Почти параллельные соседи (раздвоение ленты, две ленты проспекта) —
    # один подход с общим устьем: их отдельные устья перекрывались, и контур
    # перекручивался (Навои × Фуркат, 06.10.2026).
    groups = [[approaches[0]]]
    for a in approaches[1:]:
        if abs((a["heading"] - groups[-1][-1]["heading"] + math.pi) % (2 * math.pi) - math.pi) < math.radians(MOUTH_PARALLEL_DEGREES):
            groups[-1].append(a)
        else:
            groups.append([a])
    if len(groups) > 1 and abs((groups[0][0]["heading"] - groups[-1][-1]["heading"] + math.pi) % (2 * math.pi) - math.pi) < math.radians(MOUTH_PARALLEL_DEGREES):
        groups[0] = groups.pop() + groups[0]
    if len(groups) < 2:
        return None
    # Подход группы: справа — первый, слева — последний (против часовой).
    approaches = [{"first": g[0], "last": g[-1], "angle": g[-1]["angle"]} for g in groups]

    # Для каждой пары соседей (A, затем B против часовой): кромка A слева и
    # кромка B справа, дуга между ними; запоминаем, на сколько дуга уходит
    # вдоль каждого подхода, — оттуда начинается устье.
    corners = []
    # Вылет устья отдельно у правой (первой) и левой (последней) ленты группы:
    # у двух лент проспекта узлы стоят вразбег вдоль улицы.
    reach_right = [MOUTH_MIN_METERS] * len(approaches)
    reach_left = [MOUTH_MIN_METERS] * len(approaches)
    for i, group in enumerate(approaches):
        a = group["last"]
        b = approaches[(i + 1) % len(approaches)]["first"]
        pa, pb = edge(a, 1), edge(b, -1)
        turn = (b["heading"] - a["heading"]) % (2 * math.pi)
        if turn < math.radians(MOUTH_PARALLEL_DEGREES) or turn > math.radians(180 - 5):
            corners.append(None)
            continue
        # Пересечение кромок: pa + s·dA = pb + t·dB.
        det = a["d"][0] * (-b["d"][1]) - a["d"][1] * (-b["d"][0])
        if abs(det) < 1e-9:
            corners.append(None)
            continue
        rx, ry = pb[0] - pa[0], pb[1] - pa[1]
        s = (rx * (-b["d"][1]) - ry * (-b["d"][0])) / det
        t = (a["d"][0] * ry - a["d"][1] * rx) / det
        corner = (pa[0] + a["d"][0] * s, pa[1] + a["d"][1] * s)
        radius = kerb_radius(legs) if uniform else corner_radius(a["half"] * 2, b["half"] * 2)
        # Широкий подход оставляет меньше места для скругления. Уменьшаем
        # радиус до доступного, иначе весь угол исчезал и контур заменялся
        # выпуклой оболочкой. Предел вылета устья остаётся прежним.
        available = MOUTH_MAX_TANGENT_METERS - max(s, t)
        radius = min(radius, available * math.tan(turn / 2))
        if radius < KERB_RADIUS_MIN:
            corners.append(None)
            continue
        tangent = radius / math.tan(turn / 2)
        ta, tb = s + tangent, t + tangent
        if ta > MOUTH_MAX_TANGENT_METERS + 1e-9 or tb > MOUTH_MAX_TANGENT_METERS + 1e-9:
            corners.append(None)
            continue
        start = (corner[0] + a["d"][0] * tangent, corner[1] + a["d"][1] * tangent)
        end = (corner[0] + b["d"][0] * tangent, corner[1] + b["d"][1] * tangent)
        # Центр дуги — по биссектрисе наружу от угла кромок.
        bis = _unit(a["d"][0] + b["d"][0], a["d"][1] + b["d"][1])
        dist = radius / math.sin(turn / 2)
        centre_arc = (corner[0] + bis[0] * dist, corner[1] + bis[1] * dist)
        a0 = math.atan2(start[1] - centre_arc[1], start[0] - centre_arc[0])
        a1 = math.atan2(end[1] - centre_arc[1], end[0] - centre_arc[0])
        sweep = (a1 - a0 + math.pi) % (2 * math.pi) - math.pi
        # Точки дуги — по длине, как у галтелей (FILLET_ARC_SPACING): шаг по
        # углу давал на радиусе 7–10 м точки через 1,5–2 м, а квантование
        # тайла (1e-5°, ≈1 м) делало из дуги пилу (18.10.2026).
        steps = max(2, min(int(abs(math.degrees(sweep)) / MOUTH_ARC_STEP_DEGREES),
                           int(radius * abs(sweep) / FILLET_ARC_SPACING)))
        arc = [(centre_arc[0] + radius * math.cos(a0 + sweep * k / steps),
                centre_arc[1] + radius * math.sin(a0 + sweep * k / steps)) for k in range(steps + 1)]
        corners.append(arc)
        reach_left[i] = max(reach_left[i], ta + 1.0)
        reach_right[(i + 1) % len(approaches)] = max(reach_right[(i + 1) % len(approaches)], tb + 1.0)

    mouths = []
    for i, group in enumerate(approaches):
        first, last = group["first"], group["last"]
        right = edge(first, -1)
        left = edge(last, 1)
        m_right, m_left = reach_right[i], reach_left[i]
        if first is last:
            m_right = m_left = max(m_right, m_left)
        else:
            # Устье группы — поперёк улицы, на вылете дальней из лент: устья,
            # отложенные каждое от своего узла, давали косую кромку через обе
            # ленты и разделительную (Навои × Рашидов, ТКАД у Охангарабо).
            u = _unit(first["d"][0] + last["d"][0], first["d"][1] + last["d"][1])
            cos_r = first["d"][0] * u[0] + first["d"][1] * u[1]
            cos_l = last["d"][0] * u[0] + last["d"][1] * u[1]
            if u != (0.0, 0.0) and cos_r > 0.5 and cos_l > 0.5:
                s_right = right[0] * u[0] + right[1] * u[1]
                s_left = left[0] * u[0] + left[1] * u[1]
                line = max(s_right + m_right * cos_r, s_left + m_left * cos_l)
                m_right = (line - s_right) / cos_r
                m_left = (line - s_left) / cos_l
                if max(m_right, m_left) > MOUTH_MAX_TANGENT_METERS + MOUTH_GROUP_STAGGER_METERS:
                    return None
            else:
                m_right = m_left = max(m_right, m_left)
        mouths.append(((right[0] + first["d"][0] * m_right, right[1] + first["d"][1] * m_right),
                       (left[0] + last["d"][0] * m_left, left[1] + last["d"][1] * m_left)))

    ring = []
    chains = []
    for i, (right, left) in enumerate(mouths):
        ring.append(right)
        ring.append(left)
        if corners[i]:
            ring.extend(corners[i])
            # Бордюр угла: от устья вдоль кромки, по дуге, к устью соседа.
            # Кромка полотна (жёлтая у магистралей) доходит ровно до устья —
            # дальше её накрывает площадь узла, и без этой линии бордюр
            # обрывался, не дойдя до угла.
            a = approaches[i]["last"]
            b = approaches[(i + 1) % len(approaches)]["first"]
            major = all(x["code"] is not None and x["code"] <= KERB_MAJOR_MAX_CLASS for x in (a, b))
            chains.append((major, [left] + corners[i] + [mouths[(i + 1) % len(mouths)][0]]))
    if len(ring) < 3:
        return None
    out = [back(p) for p in ring]
    reverse = signed_area_meters(out) < 0
    if reverse:
        out.reverse()
    # И в том виде, в каком ляжет в тайл: после округления до 1e-5° малый
    # контур с дугами бывает перекручен, и ворота выбрасывали узел целиком —
    # дыра в перекрёстке хуже прежнего острого угла.
    if surface_check.defect(out) is not None or surface_check.defect(quantized(out)) is not None:
        return None
    # Звезда: острый угол контура — устье узкого примыкания вылезло лучом
    # (Чиланзар, 07.10.2026). Такой контур не годится — прежняя оболочка.
    if _sharpest_degrees(ring) < MOUTH_MIN_CORNER_DEGREES:
        return None
    if kerbs is not None:
        for major, chain in chains:
            line = [back(p) for p in chain]
            kerbs.append((major, line[::-1] if reverse else line))
    return out


MOUTH_MIN_CORNER_DEGREES = 40.0


def _sharpest_degrees(ring):
    """Самый острый внутренний угол кольца (в метрах, xy), рёбра длиннее 0,5 м."""
    best = 180.0
    n = len(ring)
    for i in range(n):
        a, b, c = ring[i - 1], ring[i], ring[(i + 1) % n]
        u = (a[0] - b[0], a[1] - b[1])
        v = (c[0] - b[0], c[1] - b[1])
        lu, lv = math.hypot(*u), math.hypot(*v)
        if lu < 0.5 or lv < 0.5:
            continue
        cos = max(-1.0, min(1.0, (u[0] * v[0] + u[1] * v[1]) / (lu * lv)))
        best = min(best, math.degrees(math.acos(cos)))
    return best


# Потолок площади в квадратах самой широкой ноги придуман для выпуклой
# оболочки (двор под асфальтом). Контур по устьям идёт по кромкам и дугам
# бордюра, а перекрёсток двух проспектов с раздельными лентами по площади —
# это три-четыре ленты поперёк, а не одна: Бунёдкор × Катартал (Чиланзар,
# 07.10.2026) — 13 квадратов ширины при ровном прямоугольнике, и узел
# рассыпался на пятачки с выгрызами между ними. Сверх обычного потолка
# контур принимаем, если он компактен (не полоса вдоль улицы) и почти весь
# лежит на полотне своих дорог.
JUNCTION_MOUTH_MAX_AREA = 15.0
JUNCTION_MOUTH_MIN_COMPACTNESS = 0.6


def _compactness(ring):
    """4πS/P² кольца в градусах: круг — 1, полоса — к нулю."""
    if len(ring) < 3:
        return 0.0
    kx = LAT_METERS * math.cos(math.radians(ring[0][1]))
    pts = [((p[0] - ring[0][0]) * kx, (p[1] - ring[0][1]) * LAT_METERS) for p in ring]
    perimeter = sum(math.hypot(b[0] - a[0], b[1] - a[1]) for a, b in zip(pts, pts[1:] + pts[:1]))
    if perimeter <= 0:
        return 0.0
    return 4 * math.pi * abs(signed_area_meters(ring)) / perimeter ** 2


def _mouth_fits(legs, outline):
    """Годится ли контур по устьям по площади и доле пустого тротуара."""
    want = max(leg[2] for leg in legs) ** 2
    area = abs(signed_area_meters(outline))
    if uncovered_share(legs, outline) > JUNCTION_MAX_UNCOVERED:
        return False
    if area <= want * JUNCTION_MAX_AREA:
        return True
    return (area <= want * JUNCTION_MOUTH_MAX_AREA
            and _compactness(outline) >= JUNCTION_MOUTH_MIN_COMPACTNESS)


def iter_junctions(arms, outlined=None, colours=None, hand=None):
    """Асфальт перекрёстка — по устьям подходов с дугами бордюра; где так не
    вышло — прежняя оболочка кромок всех его дорог. outlined (множество) —
    сюда пишутся узлы, построенные по устьям. colours (JunctionColours) —
    сюда пишется цвет каждого узла: перемычки между лентами внутри узла
    (build_medians) красятся так же, как сам узел."""
    clusters = [(legs, junction_colour_code(legs)) for legs in cluster_junctions(arms)]
    # Узел цвета класса рядом со смешанным (нейтральным) узлом на той же земле
    # — часть одного перекрёстка: съезды магистрали у узла проспекта, края
    # подхода магистрали у перекрёстка с улицей. Покрашенные порознь, они
    # ложились абрикосовыми пятнами на серый узел (Малая кольцевая × Беруни,
    # «2-я Паркентская», 23.10.2026). Узел с ногами моста — на другом уровне.
    # Соседом считается только узел, у которого есть площадь: узел одних
    # узких съездов (перемычка разворота, 3,8 м) фигуры не даёт, а серыми
    # делал соседние узлы магистрали — серые заплатки на абрикосовой ТКАД у
    # каждого разворота (D001, 41.24111, 69.16677; аудит 28.G, §5).
    neutral = JunctionColours()
    for legs, colour in clusters:
        if colour is None and _makes_figure(legs) and not any(getattr(leg, "bridge", False) for leg in legs):
            neutral.add(legs, None)
    hand = HAND_JUNCTIONS if hand is None else hand
    used = set()
    merger = JunctionMerger()
    for cluster, (legs, colour) in enumerate(clusters):
        if colour is not None and not any(getattr(leg, "bridge", False) for leg in legs):
            if any(neutral.near(leg[0], JUNCTION_NEIGHBOUR_METERS)[0] for leg in legs):
                colour = None
        if colours is not None:
            colours.add(legs, colour)
        # Кластеры идут по возрастанию долготы своего западного узла: всё,
        # что восточнее окна, с этим кластером уже не пересечётся.
        yield from merger.flush(min(leg[0][0] for leg in legs) - JUNCTION_MERGE_WINDOW_DEGREES)
        mine = _hand_ring_of(legs, hand) if hand else None
        if mine is not None:
            # Узел обведён руками: автоматики здесь нет вовсе — ни контура, ни
            # бордюра, — иначе клякса легла бы под ручной контур и торчала из него.
            if outlined is not None:
                outlined.update(_node_key(leg[0]) for leg in legs)
            if mine not in used:
                used.add(mine)
                HAND_JUNCTIONS_USED.add(mine)
                ring = list(hand[mine])
                merger.add((AREA_JUNCTION, with_junction_class(AREA_FLAG_CLOSED, colour), ring),
                           _names_inside(ring, legs), cluster)
            continue
        ribbons = None
        for figure in _junction_figures(legs, outlined, colour=colour):
            if figure[0] == AREA_KERB:
                if ribbons is None:
                    ribbons = _leg_ribbons(legs)
                for line in kerb_off_ribbons(figure[2], ribbons):
                    merger.add((AREA_KERB, figure[1], line))
                continue
            if JunctionMerger._mergeable(figure):
                figure = (figure[0], figure[1], notchless_ring(figure[2]))
            merger.add(figure, _names_inside(figure[2], legs) if JunctionMerger._mergeable(figure) else frozenset(),
                       cluster)
    yield from merger.flush(None)
    # Контур, внутри которого не оказалось ни одного узла сети, — всё равно
    # асфальт: человек обвёл его, глядя на место.
    for index, ring in enumerate(hand):
        if index not in used:
            yield (AREA_JUNCTION, AREA_FLAG_CLOSED, list(ring))


NAMES_STEP_METERS = 5.0
# Площадь узла от этого и с двумя улицами внутри режет линии полос (маска
# разметки build_mvt, BIG_JUNCTION_M2): слияние, которое переводит площадь
# через этот порог, стёрло бы полосы там, где их раньше было видно.
JUNCTION_MARKING_M2 = 600.0


def _cuts_lanes(ring, names):
    return len(names) >= 2 and ring_area_m2(ring) >= JUNCTION_MARKING_M2


def _names_inside(ring, legs):
    """Имена улиц ног узла, чья ось проходит через площадь (как StreetNames
    маски разметки build_mvt, но только по своим ногам)."""
    lons = [p[0] for p in ring]
    lats = [p[1] for p in ring]
    box = (min(lons), min(lats), max(lons), max(lats))
    found = set()
    for leg in legs:
        name = getattr(leg, "name", "")
        if not name or name in found:
            continue
        path = (leg.path() if hasattr(leg, "path") else None) or [leg[0], leg[1]]
        travelled = 0.0
        for a, b in zip(path, path[1:]):
            length = meters_between(a, b)
            steps = max(1, int(length / NAMES_STEP_METERS))
            if any(box[0] <= q[0] <= box[2] and box[1] <= q[1] <= box[3] and _point_in_ring(q, ring)
                   for q in ((a[0] + (b[0] - a[0]) * k / steps, a[1] + (b[1] - a[1]) * k / steps)
                             for k in range(steps + 1))):
                found.add(name)
                break
            travelled += length
            if travelled > KERB_RIBBON_REACH_METERS:
                break
    return frozenset(found)


# Бордюр глубже этого внутри ленты своего же подхода — по асфальту: край узла
# прошёл по полотну (прямой подход у съезда-дуги — Навои × Рашидов,
# юго-запад, 32C), и линия бордюра легла поперёк ленты изломом. Такой кусок
# не рисуется; build_mvt так же режет бордюр по площадям узла.
KERB_RIBBON_DEPTH_METERS = 0.75
KERB_RIBBON_REACH_METERS = 80.0
KERB_SAMPLE_METERS = 0.5


def _leg_ribbons(legs):
    """Оси лент подходов узла у самого узла: [(ломаная lon/lat, полуширина)]."""
    out = []
    for leg in legs:
        path = leg.path() if hasattr(leg, "path") else None
        if not path:
            path = [leg[0], leg[1]]
        cut, travelled = [path[0]], 0.0
        for a, b in zip(path, path[1:]):
            cut.append(b)
            travelled += meters_between(a, b)
            if travelled > KERB_RIBBON_REACH_METERS:
                break
        out.append((cut, leg[2] / 2.0))
    return out


def kerb_off_ribbons(line, ribbons):
    """Куски линии бордюра вне лент ribbons (глубже KERB_RIBBON_DEPTH_METERS)."""
    if len(line) < 2 or not ribbons:
        return [line] if len(line) >= 2 else []
    origin = line[0]
    kx = LAT_METERS * math.cos(math.radians(origin[1]))

    def xy(p):
        return ((p[0] - origin[0]) * kx, (p[1] - origin[1]) * LAT_METERS)

    own = [xy(p) for p in line]
    lo_x, hi_x = min(p[0] for p in own), max(p[0] for p in own)
    lo_y, hi_y = min(p[1] for p in own), max(p[1] for p in own)
    # Лента — с плоскими торцами (road_contour): отрезок оси с поперечником
    # reach, а в изломе — круг (стык кусков полотна).
    segments, joints = [], []
    for path, half in ribbons:
        reach = half - KERB_RIBBON_DEPTH_METERS
        if reach <= 0:
            continue
        pts = [xy(p) for p in path]
        for k, (a, b) in enumerate(zip(pts, pts[1:])):
            if min(a[0], b[0]) - reach <= hi_x and max(a[0], b[0]) + reach >= lo_x \
                    and min(a[1], b[1]) - reach <= hi_y and max(a[1], b[1]) + reach >= lo_y:
                segments.append((a, b, reach))
                if k > 0:
                    joints.append((a, reach))
    if not segments:
        return [line]

    def paved(q):
        for a, b, reach in segments:
            dx, dy = b[0] - a[0], b[1] - a[1]
            length = dx * dx + dy * dy
            if length == 0:
                continue
            t = ((q[0] - a[0]) * dx + (q[1] - a[1]) * dy) / length
            if 0.0 <= t <= 1.0 and abs((q[0] - a[0]) * dy - (q[1] - a[1]) * dx) / math.sqrt(length) < reach:
                return True
        return any(math.hypot(q[0] - c[0], q[1] - c[1]) < reach for c, reach in joints)

    samples = []
    for a, b in zip(line, line[1:]):
        pa, pb = xy(a), xy(b)
        steps = max(1, int(math.hypot(pb[0] - pa[0], pb[1] - pa[1]) / KERB_SAMPLE_METERS))
        for k in range(steps):
            t = k / steps
            samples.append(((a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t),
                            (pa[0] + (pb[0] - pa[0]) * t, pa[1] + (pb[1] - pa[1]) * t)))
    samples.append((line[-1], xy(line[-1])))
    flags = [paved(q) for _p, q in samples]
    if not any(flags):
        return [line]
    # Кусок — первый и последний отсчёт своего пробега и вершины линии между
    # ними: промежуточные отсчёты прямых рёбер не нужны.
    vertices = {tuple(p) for p in line}
    pieces, current, last = [], [], None
    for (p, _q), on in zip(samples, flags):
        if on:
            if current and last is not None and current[-1] != last:
                current.append(last)
            if len(current) >= 2:
                pieces.append(current)
            current, last = [], None
            continue
        if not current or tuple(p) in vertices:
            current.append(p)
        last = p
    if current and last is not None and current[-1] != last:
        current.append(last)
    if len(current) >= 2:
        pieces.append(current)
    return [piece for piece in pieces if polyline_meters(piece) >= 1.0]


# Площади узла одного цвета, лежащие внахлёст (соседние кластеры, фигуры по
# узлам), сливаются в одну (32C): внахлёст зерно асфальта ложится дважды —
# пятно, а край из двух контуров — рваный, с зубцами. Слияние — только если
# объединение одно кольцо без пустот; иначе фигуры остаются как были.
JUNCTION_MERGE_MIN_M2 = 1.0
# Слитая площадь не больше этого: крупнейшие настоящие узлы — около 60 × 60 м
# (мера junction_bloat, road_metrics); больше — две площади вдоль улицы.
JUNCTION_MERGE_MAX_M2 = 3500.0
JUNCTION_MERGE_CELL = 0.002
# Окно по долготе (≈ 400 м): фигура кластера не уходит от его западного узла
# дальше — размах кластера 90 м плюс устья до 40 м.
JUNCTION_MERGE_WINDOW_DEGREES = 0.005


class JunctionMerger:
    """Буфер площадей узла: внахлёст — сливаются, остальное проходит как есть."""

    def __init__(self):
        self._items = {}
        self._grid = defaultdict(set)
        self._order = 0

    @staticmethod
    def _mergeable(figure):
        return figure[0] == AREA_JUNCTION and not figure[1] & AREA_FLAG_STRIP and len(figure[2]) >= 3

    def _cells(self, box):
        c = JUNCTION_MERGE_CELL
        return [(x, y) for x in range(int(math.floor(box[0] / c)), int(math.floor(box[2] / c)) + 1)
                for y in range(int(math.floor(box[1] / c)), int(math.floor(box[3] / c)) + 1)]

    def _remove(self, key):
        figure, box, _order, _names, _cluster = self._items.pop(key)
        if self._mergeable(figure):
            for cell in self._cells(box):
                self._grid[cell].discard(key)

    def _insert(self, figure, order, names=frozenset(), cluster=None):
        ring = figure[2]
        box = (min(p[0] for p in ring), min(p[1] for p in ring), max(p[0] for p in ring), max(p[1] for p in ring))
        key = self._order
        self._order += 1
        self._items[key] = (figure, box, order, names, cluster)
        if self._mergeable(figure):
            for cell in self._cells(box):
                self._grid[cell].add(key)
        return key

    def add(self, figure, names=frozenset(), cluster=None):
        """Положить фигуру в буфер; выходят они через flush в исходном порядке
        (слитая — на месте первой из слитых). names — улицы её узла: площадь
        перекрёстка (две улицы и больше) с площадью вдоль одной улицы не
        сливается — маска разметки build_mvt режет линии полос только у
        перекрёстков, и слитая стёрла бы их вдоль проспекта у разворота.
        Куски одного кластера (cluster) сливаются всегда: это один узел."""
        if not self._mergeable(figure):
            if figure[2]:
                self._insert(figure, self._order, names, cluster)
            return
        order = self._order
        trims = 0
        while True:
            ring = figure[2]
            box = (min(p[0] for p in ring), min(p[1] for p in ring), max(p[0] for p in ring), max(p[1] for p in ring))
            near = sorted({key for cell in self._cells(box) for key in self._grid.get(cell, ())})
            merged = None
            trimmed = False
            for key in near:
                other, obox, oorder, onames, ocluster = self._items[key]
                if obox[0] > box[2] or box[0] > obox[2] or obox[1] > box[3] or box[1] > obox[3]:
                    continue
                alien = cluster is None or ocluster != cluster
                # Другой цвет или перекрёсток рядом с площадью вдоль одной
                # улицы — не сливаются, но и внахлёст не остаются: нахлёст
                # снимается срезом ниже (40C: 53 крупных узла Ташкента с
                # рваным краем, у Беруни × Фаробий разворот лежал на узле).
                apart = other[1] != figure[1] or alien and (len(onames) >= 2) != (len(names) >= 2)
                ring_union = None if apart else merge_junction_rings(other[2], ring, close=not alien)
                cuts = (_cuts_lanes(other[2], onames), _cuts_lanes(ring, names),
                        None if ring_union is None else _cuts_lanes(ring_union, names | onames))
                if ring_union is not None:
                    if alien and not cuts[0] == cuts[1] == cuts[2]:
                        ring_union = None
                    # Свой кластер: кусок вдоль одной улицы (разворот у
                    # перекрёстка), который в слитой площади начал бы резать
                    # линии полос, — отдельно.
                    elif cuts[2] and ((len(onames) < 2 and not cuts[0]) or (len(names) < 2 and not cuts[1])):
                        ring_union = None
                # Не слились (в том числе объединение не вышло одним кольцом
                # или больше JUNCTION_MERGE_MAX_M2) — нахлёст снимается с того
                # куска, что линий полос не режет, у разных цветов — с
                # цветного (цвет класса у нейтрального узла и так уступает
                # ему, iter_junctions), иначе с меньшего: маска разметки не
                # растёт, двойного асфальта нет.
                if ring_union is None and trims < JUNCTION_TRIM_MAX:
                    if cuts[0] != cuts[1]:
                        mine = not cuts[1]
                    elif junction_class(figure[1]) != junction_class(other[1]) \
                            and 0 in (junction_class(figure[1]), junction_class(other[1])):
                        mine = junction_class(figure[1]) != 0
                    else:
                        mine = ring_area_m2(ring) <= ring_area_m2(other[2])
                    rest = trim_junction_ring(ring if mine else other[2], other[2] if mine else ring)
                    if rest is None and cuts[0] == cuts[1]:
                        # Срез не прошёл ворота поверхности (кусок
                        # самопересёкся на сетке тайла) — пробуем с другого.
                        mine = not mine
                        rest = trim_junction_ring(ring if mine else other[2], other[2] if mine else ring)
                    if rest is not None:
                        trims += 1
                        if mine:
                            for extra in rest[1:]:
                                self._insert((figure[0], figure[1], extra), order, names, cluster)
                            if not rest:
                                # Фигура целиком лежит на соседней — её нет.
                                return
                            figure = (figure[0], figure[1], rest[0])
                        else:
                            self._remove(key)
                            for extra in rest:
                                self._insert((other[0], other[1], extra), oorder, onames, ocluster)
                        trimmed = True
                        break
                if ring_union is not None:
                    self._remove(key)
                    merged = (figure[0], figure[1], ring_union)
                    order = min(order, oorder)
                    names = names | onames
                    break
            if trimmed:
                continue
            if merged is None:
                break
            figure = merged
        self._insert(figure, order, names, cluster)

    def flush(self, west):
        keep = [(order, key) for key, (_f, box, order, _n, _c) in self._items.items() if west is None or box[2] < west]
        for _order, key in sorted(keep):
            figure = self._items[key][0]
            self._remove(key)
            yield figure


JUNCTION_TRIM_MAX = 8


# Мелкая выемка края площади узла — ступенька или клин глубиной не больше
# своего устья (до 8 м) — закрывается прямой (40C: 4,6 % крупных узлов
# Ташкента с выемкой на краю, порог 2 %). Глубокая щель между лентами
# остаётся: там островок, и на нём стоят стрелки (_settle_once).
JUNCTION_NOTCH_FILL_M2 = 150.0


def notchless_ring(ring):
    """Кольцо lon/lat без мелких выемок края, или исходное.

    Выемка ищется на кольце, каким оно ляжет в тайл: клин между
    расходящимися лентами с поворотом края около 150° проходит порог
    выемки только после округления до сетки — на исходнике его не видно."""
    grid = quantized(ring)
    if len(grid) < 4:
        return ring
    origin = grid[0]
    kx = LAT_METERS * math.cos(math.radians(origin[1]))
    pts = [((p[0] - origin[0]) * kx, (p[1] - origin[1]) * LAT_METERS) for p in grid]
    if len(pts) > 1 and pts[0] == pts[-1]:
        pts = pts[:-1]
    if _ring_area(pts) < 0:
        pts = pts[::-1]
    closed = _close_notches([(q, ("side", 0)) for q in pts], JUNCTION_NOTCH_FILL_M2, shallow=True)
    if abs(_ring_area([q for q, _l in closed])) - abs(_ring_area(pts)) < NOTCH_SCORE_M2:
        return ring
    out = [(origin[0] + q[0] / kx, origin[1] + q[1] / LAT_METERS) for q, _l in _tidy_ring(closed)]
    if len(out) < 3 or surface_check.defect(out) is not None or surface_check.defect(quantized(out)) is not None:
        return ring
    return out


class JunctionRings:
    """Площади узла по клеткам: середина перекрёстка (вид 10) срезается по
    ним. Она лежала на площади узла внахлёст и выступала за её край — 17 из
    53 рваных краёв крупных узлов Ташкента (40C)."""

    def __init__(self):
        self._grid = defaultdict(list)

    def add(self, ring):
        box = _box_of(ring)
        entry = (box, ring)
        c = JUNCTION_MERGE_CELL
        for x in range(int(math.floor(box[0] / c)), int(math.floor(box[2] / c)) + 1):
            for y in range(int(math.floor(box[1] / c)), int(math.floor(box[3] / c)) + 1):
                self._grid[(x, y)].append(entry)

    def outside(self, ring):
        """Куски ring вне площадей узла; срез не вышел — кусок как есть."""
        box = _box_of(ring)
        c = JUNCTION_MERGE_CELL
        near, seen = [], set()
        for x in range(int(math.floor(box[0] / c)), int(math.floor(box[2] / c)) + 1):
            for y in range(int(math.floor(box[1] / c)), int(math.floor(box[3] / c)) + 1):
                for obox, other in self._grid.get((x, y), ()):
                    if id(other) in seen or obox[0] > box[2] or box[0] > obox[2] \
                            or obox[1] > box[3] or box[1] > obox[3]:
                        continue
                    seen.add(id(other))
                    near.append(other)
        pieces = [ring]
        for other in near:
            cut = []
            for piece in pieces:
                rest = trim_junction_ring(piece, other)
                cut.extend([piece] if rest is None else rest)
            pieces = cut
        return pieces


def trim_junction_ring(subject, clip):
    """Куски площади subject (lon/lat) вне clip; [] — subject целиком в clip;
    None — разбор не вышел или нахлёста нет. Осколок меньше
    JUNCTION_TRIM_DROP_M2, не прошедший ворота поверхности, выбрасывается, а
    не отменяет весь срез."""
    origin = clip[0]
    kx = LAT_METERS * math.cos(math.radians(origin[1]))

    def xy(ring):
        pts = [((p[0] - origin[0]) * kx, (p[1] - origin[1]) * LAT_METERS) for p in ring]
        if len(pts) > 1 and pts[0] == pts[-1]:
            pts = pts[:-1]
        return pts if _ring_area(pts) > 0 else pts[::-1]

    a, b = xy(subject), xy(clip)
    if len(a) < 3 or len(b) < 3:
        return None
    if sum(abs(_ring_area(piece)) for piece in polygon_intersection(a, b)) < JUNCTION_MERGE_MIN_M2:
        return None
    pieces = [piece for piece in polygon_difference(a, [b]) if abs(_ring_area(piece)) >= JUNCTION_TRIM_MIN_M2]
    if not pieces:
        return []
    if len(pieces) == 1 and abs(_ring_area(pieces[0])) >= abs(_ring_area(a)) - 0.5:
        return None
    out = []
    for piece in pieces:
        ring = [p for p, _l in _blunt_teeth([(q, ("side", 0)) for q in piece])]
        geo = [(origin[0] + p[0] / kx, origin[1] + p[1] / LAT_METERS) for p in ring]
        if len(geo) < 3 or surface_check.defect(geo) is not None or surface_check.defect(quantized(geo)) is not None:
            if abs(_ring_area(piece)) < JUNCTION_TRIM_DROP_M2:
                continue
            return None
        out.append(geo)
    return out


JUNCTION_TRIM_MIN_M2 = 2.0
JUNCTION_TRIM_DROP_M2 = 12.0


def merge_junction_rings(one, two, close=True):
    """Одно кольцо (lon/lat) из двух площадей внахлёст или None: не
    пересекаются, объединение не одно кольцо или с пустотой."""
    origin = one[0]
    kx = LAT_METERS * math.cos(math.radians(origin[1]))

    def xy(ring):
        pts = [((p[0] - origin[0]) * kx, (p[1] - origin[1]) * LAT_METERS) for p in ring]
        if len(pts) > 1 and pts[0] == pts[-1]:
            pts = pts[:-1]
        return pts if _ring_area(pts) > 0 else pts[::-1]

    a, b = xy(one), xy(two)
    if len(a) < 3 or len(b) < 3:
        return None
    common = polygon_intersection(a, b)
    if sum(abs(_ring_area(piece)) for piece in common) < JUNCTION_MERGE_MIN_M2:
        return None
    outer, holes = polygon_union_outline([(a, [("side", 0)] * len(a)), (b, [("side", 1)] * len(b))])
    outer = [r for r in outer if _ring_area([p for p, _l in r]) > 0.5]
    if len(outer) != 1 or any(-_ring_area([p for p, _l in h]) > 0.5 for h in holes):
        return None
    if _ring_area([p for p, _l in outer[0]]) > JUNCTION_MERGE_MAX_M2:
        return None
    # Там, где два контура пересеклись, край уходит выемкой — закрывается,
    # как у контура объединением лент.
    # У площадей разных кластеров выемка на стыке — полоса между узлами, не
    # заливается: там линии полос.
    ring = _tidy_ring(outer[0])
    if close:
        ring = _tidy_ring(_close_notches(ring))
    ring = _blunt_teeth(_smooth_steps(ring))
    out = [(origin[0] + p[0] / kx, origin[1] + p[1] / LAT_METERS) for p, _l in ring]
    if len(out) < 3 or surface_check.defect(out) is not None or surface_check.defect(quantized(out)) is not None:
        return None
    return settled_ring(out)


class JunctionColours:
    """Цвет узла по месту: перемычка между лентами внутри узла — цвета узла.

    Узел, разобранный на несколько фигур (по узлам кластера, перемычки между
    встречными лентами), красился по кускам: середина нейтральная, а края и
    перемычки — цветом магистрали, и на белом перекрёстке лежали абрикосовые
    пятна (эстакада Малой кольцевой, ТКАД, 23.10.2026). Цвет решается один
    раз на весь кластер.
    """

    CELL = 0.0005

    def __init__(self):
        self._grid = defaultdict(list)

    def add(self, legs, colour):
        for leg in legs:
            node = leg[0]
            self._grid[(int(node[0] / self.CELL), int(node[1] / self.CELL))].append((node, colour))

    def near(self, point, metres=JUNCTION_COLOUR_REACH_METERS):
        """(найден?, цвет) ближайшего узла в пределах metres."""
        best = None
        cell = (int(point[0] / self.CELL), int(point[1] / self.CELL))
        for gx in (-1, 0, 1):
            for gy in (-1, 0, 1):
                for node, colour in self._grid.get((cell[0] + gx, cell[1] + gy), ()):
                    d = meters_between(point, node)
                    if d <= metres and (best is None or d < best[0]):
                        best = (d, colour)
        return (False, None) if best is None else (True, best[1])


def _mouth_figure(legs, kerbs=None):
    """Контур узла по устьям, если он вышел и годится по площади, иначе None.
    kerbs (список) получает бордюры углов — только у принятого контура."""
    if len(legs) < MIN_JUNCTION_ARMS:
        return None
    for uniform in (False, True):
        found = []
        outline = mouth_outline(legs, found, uniform)
        if outline and len(outline) >= 3 and _mouth_fits(legs, outline):
            if kerbs is not None:
                kerbs.extend(found)
            return outline
    return None


# --- Контур узла объединением лент (29.A) ----------------------------------
#
# Контур по устьям (mouth_outline) обходит подходы по углу вокруг центра
# кластера. У растянутого кластера (Бунёдкор × Фуркат, Беруни × Малая
# кольцевая, 41 нога на 90 м) порядок по углу не совпадает с порядком по
# краю: контур перекручивается, и узел уходил в выпуклую оболочку — прямые
# хорды через тротуар, острые срезанные углы, без бордюра (аудит 28.G, №1).
#
# Здесь порядок не нужен вовсе: площадь узла — объединение самих лент
# кластера (внутренние куски целиком, подходы — до устья), пятачков в узлах
# и перемычек между параллельными лентами одной улицы; внутренние пустоты
# заливаются. Вогнутые углы внешнего края скругляются бордюрным радиусом по
# двум дорогам угла (corner_radius), и бордюр — это ровно внешний край без
# устьев: по асфальту узла он не идёт по построению.
UNION_DISC_SIDES = 12
UNION_EPS = 1e-7
# Подход заходит в узел до угла с соседом, плюс касательная дуги и метр.
UNION_MOUTH_MAX_METERS = 40.0
UNION_TANGENT_RADII = 2.0
# До края прежней оболочки подход тянется не дальше стольких метров за угол:
# иначе узел растягивался вдоль проспекта и съедал нос разделительной
# (Мустакиллик).
UNION_ENVELOPE_EXTRA_METERS = 8.0
# Перемычка между лентами одной улицы — только у узлов, разошедшихся вдоль
# неё не больше чем на столько.
UNION_BRIDGE_ALONG_METERS = 15.0
# Угол с соседней лентой ищется не дальше стольких суммарных полуширин.
UNION_CORNER_WIDTHS = 3.0
# Насколько больше земли (доля площади вне полотна) должен залить контур по
# устьям кластера, чтобы вместо него взять объединение лент.
UNION_PREFER_UNCOVERED = 0.08
# Если контур по устьям даже у одного узла заливает больше этой доли пустоты,
# пробуем объединение лент — оно точнее облегает кривые съезды и перекрёстки.
UNION_TRY_UNCOVERED = 0.18
# Клин между лентами, расходящимися из одной точки, уже этого — закрывается.
UNION_WEDGE_DEGREES = 35.0
# Пустота внутри кластера больше этой — квартал, а не середина перекрёстка
# (середина между четырьмя лентами двух проспектов — до 30 × 30 м):
# заливать её асфальтом нельзя, контура нет.
UNION_HOLE_MAX_M2 = 900.0
# Кольцевую развязку нельзя заливать целиком асфальтом: даже малый остров > 50 м²
# должен остаться открытым, а узел строится по своим примыканиям.
UNION_ROUNDABOUT_HOLE_MAX_M2 = 50.0
CURVED_LEG_REACH_METERS = 25.0
CURVED_LEG_MIN_DEGREES = 15.0
# Пустота длиннее этого и уже UNION_HOLE_THIN_METERS в среднем —
# разделительная между лентами, запертая разворотом в полусотне метров от
# узла (Каратош у Бунёдкора): залитая, она стирала газон разделительной на
# всю длину. Тогда узел строится по своим узлам.
UNION_HOLE_MAX_SPAN_METERS = 25.0
UNION_HOLE_THIN_METERS = 8.0
# Щель уже этого между почти касающимися лентами — не газон: заливается.
UNION_HOLE_SLIT_METERS = 2.5
# Вершины ближе этого сливаются, излом меньше этого — прямая.
UNION_MIN_EDGE_METERS = 1.0
UNION_STRAIGHT_DEGREES = 1.0


def _seg_cross(p, q, a, b):
    """Пересечение отрезков pq и ab внутри обоих: (точка, t вдоль pq, u вдоль ab)."""
    rx, ry = q[0] - p[0], q[1] - p[1]
    sx, sy = b[0] - a[0], b[1] - a[1]
    den = rx * sy - ry * sx
    if abs(den) < 1e-12:
        return None
    qx, qy = a[0] - p[0], a[1] - p[1]
    t = (qx * sy - qy * sx) / den
    u = (qx * ry - qy * rx) / den
    if -UNION_EPS <= t <= 1 + UNION_EPS and -UNION_EPS <= u <= 1 + UNION_EPS:
        return (p[0] + rx * t, p[1] + ry * t), t, u
    return None


def _on_segment(p, a, b, eps=1e-6):
    """Доля вдоль ab для точки p, лежащей на отрезке (в пределах eps), иначе None."""
    ax, ay = b[0] - a[0], b[1] - a[1]
    length = ax * ax + ay * ay
    if length == 0:
        return None
    t = ((p[0] - a[0]) * ax + (p[1] - a[1]) * ay) / length
    if t < -1e-9 or t > 1 + 1e-9:
        return None
    if math.hypot(p[0] - a[0] - ax * t, p[1] - a[1] - ay * t) > eps:
        return None
    return t


def polygon_union_outline(polygons):
    """Внешние контуры объединения простых многоугольников против часовой.

    polygons — [(кольцо xy против часовой, [метка ребра i]...)]. Возвращает
    (внешние кольца, пустоты): кольцо — [(точка, метка ребра от неё)],
    внешние — против часовой, пустоты — по часовой. Ребро остаётся, если его
    кусок не лежит внутри другого многоугольника; общий участок двух рёбер
    в одну сторону остаётся один раз, встречный — пропадает (стык двух фигур).
    """
    edges = []
    for pi, (ring, labels) in enumerate(polygons):
        for i in range(len(ring)):
            a, b = ring[i], ring[(i + 1) % len(ring)]
            if a != b:
                edges.append((pi, a, b, labels[i],
                              (min(a[0], b[0]), min(a[1], b[1]), max(a[0], b[0]), max(a[1], b[1]))))
    cuts = [[(0.0, e[1]), (1.0, e[2])] for e in edges]
    for i in range(len(edges)):
        pi, p, q, _l, bi = edges[i]
        for j in range(i + 1, len(edges)):
            pj, a, b, _m, bj = edges[j]
            if pi == pj or bi[0] > bj[2] + 1e-6 or bj[0] > bi[2] + 1e-6 \
                    or bi[1] > bj[3] + 1e-6 or bj[1] > bi[3] + 1e-6:
                continue
            hit = _seg_cross(p, q, a, b)
            if hit is not None:
                point, t, u = hit
                cuts[i].append((t, point))
                cuts[j].append((u, point))
                continue
            # Параллельные: концы одного на другом — точки разреза.
            for point, mine, other in ((a, i, None), (b, i, None), (p, j, None), (q, j, None)):
                host = edges[mine]
                t = _on_segment(point, host[1], host[2])
                if t is not None:
                    cuts[mine].append((t, point))
    pieces = []
    rings = [poly[0] for poly in polygons]
    boxes = [(min(x for x, _ in r), min(y for _, y in r), max(x for x, _ in r), max(y for _, y in r))
             for r in rings]
    for i, (pi, p, q, label, _box) in enumerate(edges):
        stops = sorted(cuts[i], key=lambda c: c[0])
        for (t0, s), (t1, e) in zip(stops, stops[1:]):
            if t1 - t0 < 1e-9 or s == e:
                continue
            mid = ((s[0] + e[0]) / 2, (s[1] + e[1]) / 2)
            keep = True
            for k, ring in enumerate(rings):
                if k == pi:
                    continue
                box = boxes[k]
                if not (box[0] - 1e-6 <= mid[0] <= box[2] + 1e-6 and box[1] - 1e-6 <= mid[1] <= box[3] + 1e-6):
                    continue
                on = None
                for m in range(len(ring)):
                    a, b = ring[m], ring[(m + 1) % len(ring)]
                    if _on_segment(mid, a, b) is not None:
                        on = (a, b)
                        break
                if on is not None:
                    same = (e[0] - s[0]) * (on[1][0] - on[0][0]) + (e[1] - s[1]) * (on[1][1] - on[0][1]) > 0
                    if not same or k < pi:
                        keep = False
                        break
                    continue
                if _point_in_ring(mid, ring):
                    keep = False
                    break
            if keep:
                pieces.append((s, e, label))
    # Сцепка кусков в кольца: из каждой точки — самый правый поворот (внешний
    # край обходится плотно, касание двух фигур в точке не склеивает кольца).
    outgoing = defaultdict(list)
    for index, (s, e, _label) in enumerate(pieces):
        outgoing[_union_key(s)].append(index)
    used = [False] * len(pieces)
    outer, holes = [], []
    for start in range(len(pieces)):
        if used[start]:
            continue
        ring = []
        index = start
        while index is not None and not used[index]:
            used[index] = True
            s, e, label = pieces[index]
            ring.append((s, label))
            heading = math.atan2(e[1] - s[1], e[0] - s[0])
            best, best_turn = None, None
            for other in outgoing.get(_union_key(e), ()):
                if used[other] and other != start:
                    continue
                s2, e2, _l2 = pieces[other]
                turn = (math.atan2(e2[1] - s2[1], e2[0] - s2[0]) - heading + math.pi) % (2 * math.pi) - math.pi
                if best is None or turn < best_turn:
                    best, best_turn = other, turn
            if best == start or best is None:
                break
            index = best
        if len(ring) < 3:
            continue
        area = _ring_area([p for p, _l in ring])
        if area > 0:
            outer.append(ring)
        elif area < 0:
            holes.append(ring)
    return outer, holes


def _cut_edges(rings):
    """Рёбра колец, разрезанные во всех точках пересечения: [(кольцо, начало, конец)]."""
    edges = []
    for ri, ring in enumerate(rings):
        for i in range(len(ring)):
            a, b = ring[i], ring[(i + 1) % len(ring)]
            if a != b:
                edges.append((ri, a, b, (min(a[0], b[0]), min(a[1], b[1]), max(a[0], b[0]), max(a[1], b[1]))))
    cuts = [[(0.0, e[1]), (1.0, e[2])] for e in edges]
    for i in range(len(edges)):
        ri, p, q, bi = edges[i]
        for j in range(i + 1, len(edges)):
            rj, a, b, bj = edges[j]
            if ri == rj or bi[0] > bj[2] + 1e-6 or bj[0] > bi[2] + 1e-6 \
                    or bi[1] > bj[3] + 1e-6 or bj[1] > bi[3] + 1e-6:
                continue
            hit = _seg_cross(p, q, a, b)
            if hit is not None:
                cuts[i].append((hit[1], hit[0]))
                cuts[j].append((hit[2], hit[0]))
    out = []
    for i, (ri, _p, _q, _box) in enumerate(edges):
        stops = sorted(cuts[i], key=lambda c: c[0])
        for (t0, s0), (t1, e0) in zip(stops, stops[1:]):
            if t1 - t0 >= 1e-9 and s0 != e0:
                out.append((ri, s0, e0))
    return out


def _chain_rings(pieces):
    """Сцепить куски [(начало, конец)] в кольца: (против часовой, по часовой)."""
    outgoing = defaultdict(list)
    for index, (s0, _e0) in enumerate(pieces):
        outgoing[_union_key(s0)].append(index)
    used = [False] * len(pieces)
    outer, holes = [], []
    for start in range(len(pieces)):
        if used[start]:
            continue
        ring, index = [], start
        while index is not None and not used[index]:
            used[index] = True
            s0, e0 = pieces[index]
            ring.append(s0)
            heading = math.atan2(e0[1] - s0[1], e0[0] - s0[0])
            best, best_turn = None, None
            for other in outgoing.get(_union_key(e0), ()):
                if used[other] and other != start:
                    continue
                s2, e2 = pieces[other]
                turn = (math.atan2(e2[1] - s2[1], e2[0] - s2[0]) - heading + math.pi) % (2 * math.pi) - math.pi
                if best is None or turn < best_turn:
                    best, best_turn = other, turn
            if best == start or best is None:
                break
            index = best
        if len(ring) >= 3:
            (outer if _ring_area(ring) > 0 else holes).append(ring)
    return outer, holes


def polygon_difference(subject, clips):
    """Куски простого многоугольника subject (xy, против часовой) вне clips.

    clips — [кольцо xy против часовой]. Тот же разбор рёбер, что у
    polygon_union_outline: кромка subject остаётся вне всех вырезов, кромка
    выреза — внутри subject и вне других вырезов (обратным ходом). Пустоту
    (вырез целиком внутри) кольцом без дыр не выразить — тогда subject как есть.
    Общие (наложенные) кромки subject и выреза не разбираются: вырез должен
    пересекать subject, а не делить с ним край.
    """
    rings = [list(subject)] + [list(c) for c in clips]
    pieces, touched = [], False
    for ri, s0, e0 in _cut_edges(rings):
        mid = ((s0[0] + e0[0]) / 2, (s0[1] + e0[1]) / 2)
        in_clip = any(_point_in_ring(mid, rings[k]) for k in range(1, len(rings)) if k != ri)
        if ri == 0:
            if in_clip:
                touched = True
            else:
                pieces.append((s0, e0))
        elif _point_in_ring(mid, rings[0]) and not in_clip:
            touched = True
            pieces.append((e0, s0))
    if not touched:
        return [list(subject)]
    outer, holes = _chain_rings(pieces)
    if holes and not outer:
        return [list(subject)]
    return outer


def polygon_intersection(subject, clip):
    """Общие куски двух простых многоугольников (xy, против часовой)."""
    rings = [list(subject), list(clip)]
    pieces = []
    for ri, s0, e0 in _cut_edges(rings):
        mid = ((s0[0] + e0[0]) / 2, (s0[1] + e0[1]) / 2)
        if _point_in_ring(mid, rings[1 - ri]):
            pieces.append((s0, e0))
    outer, _holes = _chain_rings(pieces)
    return outer


def _union_key(point):
    return (round(point[0] * 1e5), round(point[1] * 1e5))


def _ring_area(points):
    return sum(points[i - 1][0] * points[i][1] - points[i][0] * points[i - 1][1]
               for i in range(len(points))) / 2.0


def _tidy_ring(ring):
    """Слить близкие вершины и прямые изломы. ring — [(точка, метка ребра от неё)]."""
    ring = list(ring)
    changed = True
    while changed and len(ring) > 3:
        changed = False
        i = 0
        while i < len(ring) and len(ring) > 3:
            n = len(ring)
            p, _label = ring[i]
            q, next_label = ring[(i + 1) % n]
            if math.hypot(q[0] - p[0], q[1] - p[1]) < UNION_MIN_EDGE_METERS:
                # Короткое ребро: его конец уходит, ребро берёт метку следующего.
                ring[i] = (p, next_label)
                del ring[(i + 1) % n]
                if (i + 1) % n == 0:
                    i -= 1
                changed = True
                continue
            i += 1
        i = 0
        while i < len(ring) and len(ring) > 3:
            n = len(ring)
            a, b, c = ring[i - 1][0], ring[i][0], ring[(i + 1) % n][0]
            u = (b[0] - a[0], b[1] - a[1])
            v = (c[0] - b[0], c[1] - b[1])
            turn = math.degrees(abs(math.atan2(u[0] * v[1] - u[1] * v[0], u[0] * v[0] + u[1] * v[1])))
            if turn < UNION_STRAIGHT_DEGREES and _is_kerbish(ring[i - 1][1]) == _is_kerbish(ring[i][1]) \
                    and (ring[i - 1][1][0] == "arc") == (ring[i][1][0] == "arc"):
                del ring[i]
                changed = True
                continue
            i += 1
    return ring


# Выемки внешнего края, закрываемые прямой (29.A, отзыв координатора по
# Навои × Рашидов): щель разделительной между лентами, заходящая в площадь
# узла, клин между расходящимися лентами и ступенька на прямом краю. Внутри
# площади их видно светлыми полосами и зубцами; в main оболочка их заливала.
# Выемка — карман, который обход огибает с поворотом больше
# UNION_NOTCH_TURN_DEGREES (угол квартала — 90°, его не трогаем), с устьем не
# шире UNION_NOTCH_MAX_METERS и площадью не больше UNION_NOTCH_MAX_M2.
UNION_NOTCH_MAX_METERS = 8.0
UNION_NOTCH_MAX_M2 = 600.0
UNION_NOTCH_TURN_DEGREES = 150.0
UNION_NOTCH_STEP_METERS = 2.0
# Поиск выемки целиком для shallow (_close_notches): щель между лентами
# длиннее UNION_NOTCH_MAX_M2 тоже должна найтись целиком и защититься.
UNION_NOTCH_SEARCH_M2 = 6000.0


# Ступенька края («Z»): вогнутый и выпуклый излом подряд через короткое
# ребро, а края до и после почти параллельны (Навои × Рашидов, юго-запад:
# кромка кармана и ленты стыкуются уступом). Вогнутая вершина убирается —
# край идёт наискось, без зубца.
UNION_STEP_EDGE_METERS = 3.0
UNION_STEP_PARALLEL_DEGREES = 30.0


def _smooth_steps(ring):
    changed = True
    while changed and len(ring) > 4:
        changed = False
        pts = [p for p, _l in ring]
        n = len(pts)
        for i in range(n):
            a, b, c, d = pts[i - 1], pts[i], pts[(i + 1) % n], pts[(i + 2) % n]
            e1 = (b[0] - a[0], b[1] - a[1])
            e2 = (c[0] - b[0], c[1] - b[1])
            e3 = (d[0] - c[0], d[1] - c[1])
            l1, l2, l3 = math.hypot(*e1), math.hypot(*e2), math.hypot(*e3)
            if l2 >= UNION_STEP_EDGE_METERS or min(l1, l3) < l2 or l1 == 0 or l3 == 0:
                continue
            turn_b = e1[0] * e2[1] - e1[1] * e2[0]
            turn_c = e2[0] * e3[1] - e2[1] * e3[0]
            if (turn_b < 0) == (turn_c < 0):
                continue
            cos = (e1[0] * e3[0] + e1[1] * e3[1]) / (l1 * l3)
            if cos < math.cos(math.radians(UNION_STEP_PARALLEL_DEGREES)):
                continue
            # Вогнутая из двух уходит: край срезается в сторону асфальта.
            # Ребро от предыдущей вершины сохраняет её метку.
            drop = i if turn_b < 0 else (i + 1) % n
            ring = [ring[m] for m in range(n) if m != drop]
            changed = True
            break
    return ring


# Зубец — вершина острее этого (мера junction_teeth, road_metrics): игла
# асфальта наружу или игла земли внутрь площади (две ленты врозь острым
# клином). Срезается торцом в метр, как нос острова (build_mvt._blunt_tips), 32C.
UNION_TOOTH_DEGREES = 40.0
UNION_TOOTH_WIDTH_METERS = 1.0
# Вогнутая вершина острее этого — щель нулевой ширины внутрь, не угол.
UNION_SLIT_DEGREES = 15.0


def _blunt_teeth(ring, width=UNION_TOOTH_WIDTH_METERS):
    """Срезать острые вершины кольца (против часовой) торцом шириной width.
    ring — [(точка, метка ребра от неё)]; торец берёт метку входящего ребра."""
    n = len(ring)
    if n < 4:
        return ring
    out = []
    for i in range(n):
        (a, label_a), (b, label_b), (c, _l) = ring[i - 1], ring[i], ring[(i + 1) % n]
        u = (a[0] - b[0], a[1] - b[1])
        v = (c[0] - b[0], c[1] - b[1])
        lu, lv = math.hypot(*u), math.hypot(*v)
        cross = (b[0] - a[0]) * (c[1] - b[1]) - (b[1] - a[1]) * (c[0] - b[0])
        if lu < 0.05 or lv < 0.05:
            out.append(ring[i])
            continue
        angle = math.acos(max(-1.0, min(1.0, (u[0] * v[0] + u[1] * v[1]) / (lu * lv))))
        if cross < 0 and angle < math.radians(UNION_SLIT_DEGREES):
            # Щель нулевой ширины внутрь: вершина уходит.
            continue
        if lu < 0.5 or lv < 0.5 or cross == 0:
            out.append(ring[i])
            continue
        if angle >= math.radians(UNION_TOOTH_DEGREES):
            out.append(ring[i])
            continue
        t = min(0.45 * lu, 0.45 * lv, width / (2 * math.tan(angle / 2) + 1e-9))
        out.append(((b[0] + u[0] / lu * t, b[1] + u[1] / lu * t), label_a))
        out.append(((b[0] + v[0] / lv * t, b[1] + v[1] / lv * t), label_b))
    return out


# Контур в тайле — на сетке 1e-5° (≈ 1 м): карман с поворотом чуть меньше
# порога или срезанный торец после округления становятся выемкой и зубцом,
# которых в исходнике не было (32C, замер по вырезке Ташкента: из 11 новых
# выемок 9 — только после округления). Поэтому последняя чистка — по кольцу,
# каким оно ляжет в тайл.
# Торец зубца на сетке — шире её шага, иначе округление сведёт его в точку.
SETTLE_TOOTH_WIDTH_METERS = 1.5
# Чистка по сетке закрывает только мелкие выемки: карман побольше —
# островок между лентами, и стрелки у него остаются (32C).
SETTLE_NOTCH_MAX_M2 = 30.0
# …и только узкие: выемка от округления — щель в пару шагов сетки, а устье
# шире — нос островка или разделительной.
SETTLE_NOTCH_MAX_CHORD_METERS = 4.0
# Выемка, которую видит мера junction_notches (road_metrics), — от 3 м².
NOTCH_SCORE_M2 = 3.0
SETTLE_PASSES = 3


def settled_ring(ring):
    """Кольцо lon/lat на сетке тайла без выемок и зубцов, или исходное, если
    чистка его портит. Торец зубца после округления может снова дать
    выемку — проходов несколько, до неподвижной точки."""
    for _ in range(SETTLE_PASSES):
        done = _settle_once(ring)
        if done == ring:
            break
        ring = done
    return ring


def _settle_once(ring):
    grid = quantized(ring)
    if len(grid) < 4:
        return ring
    origin = grid[0]
    kx = LAT_METERS * math.cos(math.radians(origin[1]))
    pts = [((p[0] - origin[0]) * kx, (p[1] - origin[1]) * LAT_METERS) for p in grid]
    if _ring_area(pts) < 0:
        pts = pts[::-1]
    labelled = [(p, ("side", 0)) for p in pts]
    # Закрывается только выемка, которую дало округление: карман, который
    # был и в исходнике, — настоящий островок между лентами, у него стрелки.
    raw = [((p[0] - origin[0]) * kx, (p[1] - origin[1]) * LAT_METERS) for p in ring]
    if _ring_area(raw) < 0:
        raw = raw[::-1]
    raw_gain = abs(_ring_area([p for p, _l in _close_notches([(p, ("side", 0)) for p in raw])])) - abs(_ring_area(raw))
    closed = labelled if raw_gain >= NOTCH_SCORE_M2 else _tidy_ring(
        _close_notches(labelled, SETTLE_NOTCH_MAX_M2, SETTLE_NOTCH_MAX_CHORD_METERS))
    blunt = _blunt_teeth(closed, SETTLE_TOOTH_WIDTH_METERS)
    if blunt == labelled:
        return ring
    out = quantized([(origin[0] + p[0] / kx, origin[1] + p[1] / LAT_METERS) for p, _l in blunt])
    if len(out) < 3 or surface_check.defect(out) is not None:
        return ring
    return out


def _densify_ring(ring, step):
    out = []
    n = len(ring)
    for i in range(n):
        (a, label), b = ring[i], ring[(i + 1) % n][0]
        parts = max(1, int(math.hypot(b[0] - a[0], b[1] - a[1]) / step))
        out.extend(((a[0] + (b[0] - a[0]) * t / parts, a[1] + (b[1] - a[1]) * t / parts), label)
                   for t in range(parts))
    return out


def _close_notches(ring, max_m2=None, max_chord=None, shallow=False):
    """Закрыть выемки внешнего края прямой. ring — [(точка, метка ребра от неё)].

    Края уплотняются: устье щели между двумя лентами лежит посреди их длинных
    кромок, а не в вершинах. shallow — только мелкие (глубина не больше
    устья, площадь до max_m2): ступенька и клин, но не щель между лентами.
    Выемка ищется целиком (самая большая сначала): глубокая или крупная
    защищается вся, иначе её дно закрывалось бы по кускам."""
    limit = -math.radians(UNION_NOTCH_TURN_DEGREES)
    ring = _densify_ring(ring, UNION_NOTCH_STEP_METERS)
    fill_m2 = UNION_NOTCH_MAX_M2 if max_m2 is None else max_m2
    if shallow:
        max_m2 = UNION_NOTCH_SEARCH_M2
    protected = set()
    while len(ring) > 4:
        pts = [p for p, _l in ring]
        n = len(pts)
        turns = []
        for i in range(n):
            a, b, c = pts[i - 1], pts[i], pts[(i + 1) % n]
            u = (b[0] - a[0], b[1] - a[1])
            v = (c[0] - b[0], c[1] - b[1])
            turns.append(math.atan2(u[0] * v[1] - u[1] * v[0], u[0] * v[0] + u[1] * v[1]))
        cross = [pts[i][0] * pts[(i + 1) % n][1] - pts[(i + 1) % n][0] * pts[i][1] for i in range(n)]
        turn_sum = [0.0]
        cross_sum = [0.0]
        for t in range(2 * n):
            turn_sum.append(turn_sum[-1] + turns[t % n])
            cross_sum.append(cross_sum[-1] + cross[t % n])
        cell = UNION_NOTCH_MAX_METERS if max_chord is None else max_chord
        grid = defaultdict(list)
        for m, q in enumerate(pts):
            grid[(int(q[0] // cell), int(q[1] // cell))].append(m)
        best = None
        for i in range(n):
            a = pts[i]
            gx, gy = int(a[0] // cell), int(a[1] // cell)
            near = [m for dx in (-1, 0, 1) for dy in (-1, 0, 1) for m in grid.get((gx + dx, gy + dy), ())]
            for j in near:
                k = (j - i) % n
                if k < 2 or k > n - 2:
                    continue
                b = pts[j]
                chord = math.hypot(b[0] - a[0], b[1] - a[1])
                if chord > cell or chord < 0.05:
                    continue
                if turn_sum[i + k] - turn_sum[i + 1] > limit:
                    continue
                area = (cross_sum[i + k] - cross_sum[i] + b[0] * a[1] - a[0] * b[1]) / 2.0
                if area >= 0 or -area > (UNION_NOTCH_MAX_M2 if max_m2 is None else max_m2):
                    continue
                if best is not None and -area <= best[0]:
                    continue
                mid = ((a[0] + b[0]) / 2, (a[1] + b[1]) / 2)
                if _point_in_ring(mid, pts):
                    continue
                if any(_seg_cross(a, b, pts[m], pts[(m + 1) % n]) is not None
                       for m in range(n) if m not in (i, (j - 1) % n, (i - 1) % n, j)
                       and pts[m] not in (a, b) and pts[(m + 1) % n] not in (a, b)):
                    continue
                if protected and any(pts[(i + t) % n] in protected for t in range(1, k)):
                    continue
                best = (-area, i, k, chord)
        if best is None:
            return ring
        _area, i, k, chord = best
        a, b = pts[i], pts[(i + k) % n]
        depth = max(_distance_to_segment(pts[(i + t) % n], a, b) for t in range(1, k))
        if shallow and (depth > chord or _area > fill_m2):
            protected.update(pts[(i + t) % n] for t in range(1, k))
            continue
        # Глубокая щель (разделительная) — устье без бордюра; ступенька на
        # краю — продолжение того же бордюра.
        label = ("bridge",) if depth > chord else ring[i][1]
        # Новое кольцо: от pts[i + k] по обходу до pts[i]; ребро pts[i] →
        # pts[i + k] — хорда.
        ring = [ring[(i + k + t) % n] for t in range(n - k + 1)]
        ring[-1] = (ring[-1][0], label)
    return ring


def _is_kerbish(label):
    return label[0] in ("side", "disc", "arc")


def _rect(n, d, half, start, end):
    """Лента от start до end вдоль d, против часовой: правая кромка, торец, левая, начало."""
    ax, ay = -d[1] * half, d[0] * half
    p0 = (n[0] + d[0] * start - ax, n[1] + d[1] * start - ay)
    p1 = (n[0] + d[0] * end - ax, n[1] + d[1] * end - ay)
    p2 = (n[0] + d[0] * end + ax, n[1] + d[1] * end + ay)
    p3 = (n[0] + d[0] * start + ax, n[1] + d[1] * start + ay)
    return [p0, p1, p2, p3]


def _ccw(ring, labels):
    if _ring_area(ring) >= 0:
        return ring, labels
    n = len(ring)
    return ring[::-1], [labels[(n - 2 - j) % n] for j in range(n)]


UNION_GAP_FILL_METERS = 8.0
UNION_GAP_PARALLEL_DEGREES = 15.0


def _parallel_gap(a, b):
    """Четырёхугольник щели между двумя параллельными лентами (xy) или None."""
    cos = a["d"][0] * b["d"][0] + a["d"][1] * b["d"][1]
    if abs(cos) < math.cos(math.radians(UNION_GAP_PARALLEL_DEGREES)):
        return None
    ux, uy = a["d"]
    nx, ny = -uy, ux
    end_a = a["length"] if a["internal"] else a["mouth"]
    end_b = b["length"] if b["internal"] else b["mouth"]
    b0 = b["n"]
    b1 = (b0[0] + b["d"][0] * end_b, b0[1] + b["d"][1] * end_b)
    sb = sorted(((q[0] - a["n"][0]) * ux + (q[1] - a["n"][1]) * uy) for q in (b0, b1))
    s0, s1 = max(0.0, sb[0]), min(end_a, sb[1])
    if s1 - s0 < 1.0:
        return None
    offset = ((b0[0] - a["n"][0]) * nx + (b0[1] - a["n"][1]) * ny)
    gap = abs(offset) - a["half"] - b["half"]
    if gap <= 0.05 or gap > UNION_GAP_FILL_METERS:
        return None
    side = 1.0 if offset > 0 else -1.0
    inner_a = a["half"] * side
    inner_b = offset - b["half"] * side
    corners = [(a["n"][0] + ux * s + nx * t, a["n"][1] + uy * s + ny * t)
               for s, t in ((s0, inner_a), (s1, inner_a), (s1, inner_b), (s0, inner_b))]
    return _hull_xy(corners)


def _hull_xy(points):
    """Выпуклая оболочка точек в метрах, против часовой."""
    unique = sorted(set(points))
    if len(unique) < 3:
        return unique

    def cross(o, a, b):
        return (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])

    def half(source):
        out = []
        for point in source:
            while len(out) > 1 and cross(out[-2], out[-1], point) <= 1e-9:
                out.pop()
            out.append(point)
        return out[:-1]

    return half(unique) + half(unique[::-1])


def _line_hit(p, d, a, e):
    """Пересечение прямых p + d·s и a + e·u: (s, u) или None."""
    den = d[0] * e[1] - d[1] * e[0]
    if abs(den) < 1e-9:
        return None
    qx, qy = a[0] - p[0], a[1] - p[1]
    return (qx * e[1] - qy * e[0]) / den, (qx * d[1] - qy * d[0]) / den


def _truncate_xy(pts, end):
    """Усечь ломаную в метрах на расстоянии `end` от начала."""
    if len(pts) < 2 or end <= 0:
        return pts[:1]
    out = [pts[0]]
    walked = 0.0
    for b in pts[1:]:
        a = out[-1]
        seg = math.hypot(b[0] - a[0], b[1] - a[1])
        if seg < 1e-4:
            continue
        if walked + seg >= end:
            t = (end - walked) / seg
            out.append((a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t))
            return out
        out.append(b)
        walked += seg
    return out


def _ring_has_self_cross(ring):
    n = len(ring)
    if n < 4:
        return False
    for i in range(n):
        a, b = ring[i], ring[(i + 1) % n]
        for j in range(i + 2, n):
            if i == 0 and j == n - 1:
                continue
            if _seg_cross(a, b, ring[j], ring[(j + 1) % n]) is not None:
                return True
    return False


def _curved_arm_polygon(path_xy, half, end, index, cap_label):
    """Кривая лента подхода по реальной оси `path_xy` длиной `end` или None (прямая/вырождена).

    Вместо жёсткого прямоугольника, торчащего рогом в тротуар на изогнутом
    подходе (Навои × Лабзак), контур идёт точно по кривой оси дороги, а его
    устье стыкуется с продолжением дороги без ступеньки и клиньев.
    """
    sub = _truncate_xy(path_xy, end)
    if len(sub) < 3:
        return None
    clean = [sub[0]]
    tangs = []
    for b in sub[1:]:
        u = _unit(b[0] - clean[-1][0], b[1] - clean[-1][1])
        if u != (0.0, 0.0):
            tangs.append(u)
            clean.append(b)
    if len(clean) < 3:
        return None
    left_pts, right_pts = [], []
    m = len(clean)
    for i in range(m):
        if i == 0:
            tx, ty = tangs[0]
            nx, ny, scale = -ty, tx, half
        elif i == m - 1:
            tx, ty = tangs[-1]
            nx, ny, scale = -ty, tx, half
        else:
            t0, t1 = tangs[i - 1], tangs[i]
            n0, n1 = (-t0[1], t0[0]), (-t1[1], t1[0])
            bx, by = n0[0] + n1[0], n0[1] + n1[1]
            bl = math.hypot(bx, by)
            if bl < 1e-6:
                nx, ny, scale = n0[0], n0[1], half
            else:
                nx, ny = bx / bl, by / bl
                dot = nx * n0[0] + ny * n0[1]
                scale = half / max(0.65, dot)
        p = clean[i]
        left_pts.append((p[0] + nx * scale, p[1] + ny * scale))
        right_pts.append((p[0] - nx * scale, p[1] - ny * scale))
    ring = right_pts + list(reversed(left_pts))
    labels = ([("side", index)] * (m - 1)
              + [cap_label]
              + [("side", index)] * (m - 1)
              + [("back", index)])
    if abs(_ring_area(ring)) < 0.5 or _ring_has_self_cross(ring):
        return None
    ring, labels = _ccw(ring, labels)
    return ring, labels, clean[-1], tangs[-1]


def _has_curved_leg(legs):
    """Есть ли у узла широкий внешний подход с изгибом ≥ 15° в пределах устья."""
    keys = {_node_key(leg[0]) for leg in legs}
    for leg in legs:
        if getattr(leg, "far", None) in keys or leg[2] < 6.0:
            continue
        path = leg.path() if hasattr(leg, "path") else None
        if not path or len(path) < 3:
            continue
        kx = LAT_METERS * math.cos(math.radians(path[0][1]))
        pxy = [((p[0] - path[0][0]) * kx, (p[1] - path[0][1]) * LAT_METERS) for p in path]
        sub = _truncate_xy(pxy, CURVED_LEG_REACH_METERS)
        if len(sub) < 3:
            continue
        d0 = _unit(sub[1][0] - sub[0][0], sub[1][1] - sub[0][1])
        d1 = _unit(sub[-1][0] - sub[-2][0], sub[-1][1] - sub[-2][1])
        if d0 == (0.0, 0.0) or d1 == (0.0, 0.0):
            continue
        cos = max(-1.0, min(1.0, d0[0] * d1[0] + d0[1] * d1[1]))
        if math.degrees(math.acos(cos)) >= CURVED_LEG_MIN_DEGREES:
            return True
    return False


def union_outline(legs, kerbs=None, report=None):
    """Кольцо узла объединением лент кластера с бордюрными дугами или None.

    kerbs (список) — сюда кладутся бордюры (магистральный?, линия), асфальт
    слева: внешний край фигуры без устьев. Только если контур вышел.
    report (словарь) получает «hole», если контур не вышел из-за пустоты,
    которую заливать нельзя (квартал, разделительная).
    """
    nodes = {}
    for leg in legs:
        nodes.setdefault(_node_key(leg[0]), leg[0])
    centre = (sum(p[0] for p in nodes.values()) / len(nodes),
              sum(p[1] for p in nodes.values()) / len(nodes))
    kx = LAT_METERS * math.cos(math.radians(centre[1]))

    def xy(p):
        return ((p[0] - centre[0]) * kx, (p[1] - centre[1]) * LAT_METERS)

    def back(p):
        return (centre[0] + p[0] / kx, centre[1] + p[1] / LAT_METERS)

    arms, seen = [], set()
    widest_at = defaultdict(float)
    is_roundabout = any(getattr(leg, "ring", False) for leg in legs)
    for leg in legs:
        node, neighbour, width = leg
        key = _node_key(node)
        n, q = xy(node), xy(neighbour)
        d = _unit(q[0] - n[0], q[1] - n[1])
        if d == (0.0, 0.0) or width <= 0:
            continue
        widest_at[key] = max(widest_at[key], width / 2.0)
        far = getattr(leg, "far", None)
        internal = far is not None and far != key and far in nodes
        length = 0.0
        piece = getattr(leg, "length", None)
        if internal:
            if (far, key) in seen or (key, far) in seen:
                continue
            seen.add((key, far))
            target = xy(nodes[far])
            length = math.hypot(target[0] - n[0], target[1] - n[1])
            if length > 0.5:
                d = _unit(target[0] - n[0], target[1] - n[1])
            if piece is not None and length > 1.0 and piece > 18.0 and piece > length * 1.12:
                is_roundabout = True
        # Подход к соседнему узлу (другому перекрёстку): устье не дальше
        # середины куска — там начинается площадь соседа.
        shared = (None if internal or piece is None or getattr(leg, "far_arms", 0) < MIN_JUNCTION_ARMS
                  else max(MOUTH_MIN_METERS, piece / 2.0))
        path = leg.path() if hasattr(leg, "path") else None
        path_xy = [xy(p) for p in path] if path and len(path) >= 2 else None
        arms.append({"n": n, "d": d, "half": width / 2.0, "width": width, "internal": internal,
                     "length": length, "code": getattr(leg, "code", None), "key": key, "shared": shared,
                     "path_xy": path_xy})
    if is_roundabout and len(nodes) >= 3:
        # Кольцевую развязку на 3+ узлах не сливаем в один сплошной блин:
        # её центральный остров обязан остаться открытым (Зульфияхоним).
        if report is not None:
            report["hole"] = True
        return None
    outside = [a for a in arms if not a["internal"]]
    if len(outside) < 2:
        return None
    # Подход идёт в площадь не короче, чем до края прежней оболочки узла
    # (_hull_of, обрезанной кругом досягаемости): асфальт, который в main
    # лежал под площадью узла, и сейчас под ней — кромки лент и щели внутри
    # узла не видны (Навои × Рашидов, отзыв координатора). Углы при этом
    # остаются вогнутыми, со скруглением, а не хордой через тротуар.
    envelope = [xy(p) for p in clip_to_reach(legs, _hull_of(legs))] if len(legs) >= MIN_JUNCTION_ARMS else []
    for a in outside:
        a["inside"] = 0.0
        if len(envelope) < 3:
            continue
        far = (a["n"][0] + a["d"][0] * UNION_MOUTH_MAX_METERS, a["n"][1] + a["d"][1] * UNION_MOUTH_MAX_METERS)
        for k in range(len(envelope)):
            hit = _seg_cross(a["n"], far, envelope[k], envelope[(k + 1) % len(envelope)])
            if hit is not None:
                a["inside"] = max(a["inside"], hit[1] * UNION_MOUTH_MAX_METERS)
    # Устье подхода — за последним углом с соседней лентой, плюс касательная
    # дуги бордюра и метр (как у mouth_outline).
    for a in outside:
        reach = MOUTH_MIN_METERS
        for b in arms:
            if b is a:
                continue
            cos = a["d"][0] * b["d"][0] + a["d"][1] * b["d"][1]
            phi = math.acos(max(-1.0, min(1.0, cos)))
            if phi < math.radians(MOUTH_PARALLEL_DEGREES) or phi > math.radians(180 - 5):
                continue
            radius = corner_radius(a["width"], b["width"])
            # Касательная острого угла длинная, но дугу там всё равно
            # ограничит место (_fillet_ring): устье не тянется вдоль улицы.
            tangent = min(UNION_TANGENT_RADII * radius, radius / math.tan(phi / 2))
            # Угол — только с соседкой рядом: кромка, встретившая чужую ленту
            # в тридцати метрах вдоль обеих, тянула устье на всю улицу, а
            # перемычка заливала разделительную до него (Бунёдкор × Фуркат).
            near = UNION_CORNER_WIDTHS * (a["half"] + b["half"])
            limit_b = b["length"] if b["internal"] else min(MOUTH_MAX_TANGENT_METERS, near)
            limit_a = min(MOUTH_MAX_TANGENT_METERS,
                          near + math.hypot(b["n"][0] - a["n"][0], b["n"][1] - a["n"][1]))
            for sa in (1, -1):
                pa = (a["n"][0] - a["d"][1] * a["half"] * sa, a["n"][1] + a["d"][0] * a["half"] * sa)
                for sb in (1, -1):
                    pb = (b["n"][0] - b["d"][1] * b["half"] * sb, b["n"][1] + b["d"][0] * b["half"] * sb)
                    hit = _line_hit(pa, a["d"], pb, b["d"])
                    if hit is None:
                        continue
                    s, u = hit
                    if 0 <= s <= limit_a and -b["half"] <= u <= limit_b:
                        reach = max(reach, s + tangent + 1.0)
        reach = max(reach, widest_at[a["key"]] + 1.0)
        a["mouth"] = min(UNION_MOUTH_MAX_METERS, max(reach, min(a["inside"], reach + UNION_ENVELOPE_EXTRA_METERS)))
        if a["shared"] is not None:
            a["mouth"] = min(a["mouth"], a["shared"])
    # Подход, рядом с которым в щели до 8 м идёт другая лента узла (карман
    # поворота, лента разворота), тянется вдоль неё до её конца: иначе между
    # ними внутри узла остаётся светлая щель (Навои × Рашидов).
    for a in outside:
        for b in arms:
            if b is a or a["shared"] is not None:
                continue
            cos = a["d"][0] * b["d"][0] + a["d"][1] * b["d"][1]
            if abs(cos) < math.cos(math.radians(UNION_GAP_PARALLEL_DEGREES)):
                continue
            ux, uy = a["d"]
            offset = (b["n"][0] - a["n"][0]) * -uy + (b["n"][1] - a["n"][1]) * ux
            gap = abs(offset) - a["half"] - b["half"]
            if gap > UNION_GAP_FILL_METERS:
                continue
            end_b = b["length"] if b["internal"] else b["mouth"]
            far = max(((q[0] - a["n"][0]) * ux + (q[1] - a["n"][1]) * uy)
                      for q in (b["n"], (b["n"][0] + b["d"][0] * end_b, b["n"][1] + b["d"][1] * end_b)))
            near = min(((q[0] - a["n"][0]) * ux + (q[1] - a["n"][1]) * uy)
                       for q in (b["n"], (b["n"][0] + b["d"][0] * end_b, b["n"][1] + b["d"][1] * end_b)))
            if near <= a["mouth"] and far > a["mouth"]:
                a["mouth"] = min(UNION_MOUTH_MAX_METERS, far)
    polygons = []
    for index, a in enumerate(arms):
        end = a["length"] if a["internal"] else a["mouth"]
        cap = ("back", index) if a["internal"] else ("cap", index)
        curved = (None if a["internal"] or not a["path_xy"]
                  else _curved_arm_polygon(a["path_xy"], a["half"], end, index, cap))
        if curved is not None:
            ring, labels, end_pt, end_d = curved
            a["end_pt"], a["end_d"] = end_pt, end_d
            polygons.append((ring, labels))
        else:
            a["end_pt"] = (a["n"][0] + a["d"][0] * end, a["n"][1] + a["d"][1] * end)
            a["end_d"] = a["d"]
            ring = _rect(a["n"], a["d"], a["half"], 0.0, end)
            polygons.append((ring, [("side", index), cap, ("side", index), ("back", index)]))
    for key, node in nodes.items():
        half = widest_at.get(key, 0.0)
        if half <= 0:
            continue
        c = xy(node)
        radius = half / math.cos(math.pi / UNION_DISC_SIDES) * 1.01
        ring = [(c[0] + radius * math.cos(2 * math.pi * (k + 0.5) / UNION_DISC_SIDES),
                 c[1] + radius * math.sin(2 * math.pi * (k + 0.5) / UNION_DISC_SIDES))
                for k in range(UNION_DISC_SIDES)]
        polygons.append((ring, [("disc", key)] * UNION_DISC_SIDES))
    # Две ленты одной улицы бок о бок (разделительная) — общее устье: полоса
    # между внутренними кромками до устьев закрывается, иначе в край узла
    # врезается узкая щель разделительной, а дуги на её дне сходятся.
    for i, a in enumerate(outside):
        for b in outside[i + 1:]:
            cos = a["d"][0] * b["d"][0] + a["d"][1] * b["d"][1]
            if cos < math.cos(math.radians(UNION_WEDGE_DEGREES)):
                continue
            vx, vy = b["n"][0] - a["n"][0], b["n"][1] - a["n"][1]
            side = a["d"][0] * vy - a["d"][1] * vx
            gap = abs(side) - a["half"] - b["half"]
            # Ленты, расходящиеся из одной точки острым клином (gap ≤ 0), —
            # тоже: дно клина не скруглить, и в край узла врезался зубец.
            if gap > MEDIAN_MAX_METERS or (gap > 0 and cos < math.cos(math.radians(MOUTH_PARALLEL_DEGREES))):
                continue
            # Узлы далеко друг от друга вдоль улицы — не одно устье: перемычка
            # залила бы разделительную на всю длину между ними (Каратош).
            if abs(a["d"][0] * vx + a["d"][1] * vy) > UNION_BRIDGE_ALONG_METERS:
                continue
            if abs(side) < 1e-6:
                side = 1e-6
            between = False
            for c in outside:
                if c is a or c is b:
                    continue
                if c["d"][0] * a["d"][0] + c["d"][1] * a["d"][1] < math.cos(math.radians(MOUTH_PARALLEL_DEGREES)):
                    continue
                cs = a["d"][0] * (c["n"][1] - a["n"][1]) - a["d"][1] * (c["n"][0] - a["n"][0])
                if 0 < cs / side < 1:
                    between = True
                    break
            if between:
                continue
            sa = 1 if side > 0 else -1
            ia = (a["n"][0] - a["d"][1] * a["half"] * sa, a["n"][1] + a["d"][0] * a["half"] * sa)
            ia_end = (a["end_pt"][0] - a["end_d"][1] * a["half"] * sa, a["end_pt"][1] + a["end_d"][0] * a["half"] * sa)
            ib = (b["n"][0] + b["d"][1] * b["half"] * sa, b["n"][1] - b["d"][0] * b["half"] * sa)
            ib_end = (b["end_pt"][0] + b["end_d"][1] * b["half"] * sa, b["end_pt"][1] - b["end_d"][0] * b["half"] * sa)
            ring = _hull_xy([ia, ia_end, ib_end, ib])
            if len(ring) < 3 or abs(_ring_area(ring)) < 0.5:
                continue
            # Своя метка: пустота за перемычкой устья — нос разделительной
            # (ниже), а не полоса, запертая разворотом.
            polygons.append((ring, [("mouth-bridge",)] * len(ring)))
    # Щель между параллельными лентами одной улицы (разделительная уже 8 м,
    # карман поворота у ленты) внутри прежней оболочки узла — асфальт узла:
    # иначе внутри площади видны светлые полосы и кромки лент (Навои ×
    # Рашидов, отзыв координатора). Широкая разделительная остаётся: у неё
    # свой остров, обрезанный по площади узла.
    if len(envelope) >= 3:
        hull_env = _hull_xy(envelope)
        for i, a in enumerate(arms):
            for b in arms[i + 1:]:
                # Две внутренние ленты — разделительная между узлами кластера
                # (до разворота): её не заливаем (Каратош у Бунёдкора).
                if a["internal"] and b["internal"]:
                    continue
                gap = _parallel_gap(a, b)
                if gap is None:
                    continue
                # Щель между двумя подходами — у устья, как перемычка выше;
                # с внутренней лентой — внутри узла, там нос не узнаётся.
                label = ("bridge",) if a["internal"] or b["internal"] else ("mouth-bridge",)
                for piece in polygon_intersection(gap, hull_env):
                    if abs(_ring_area(piece)) >= 0.5:
                        polygons.append((piece, [label] * len(piece)))
    outer, holes = polygon_union_outline(polygons)
    outer = [r for r in outer if _ring_area([p for p, _l in r]) > 1.0]
    if not outer:
        return None
    max_hole = UNION_ROUNDABOUT_HOLE_MAX_M2 if is_roundabout else UNION_HOLE_MAX_M2
    for hole in holes:
        points = [p for p, _l in hole]
        span = max(math.hypot(a[0] - b[0], a[1] - b[1]) for a in points for b in points)
        area = -_ring_area(points)
        thin = (not _median_nose(hole, arms) and span > UNION_HOLE_MAX_SPAN_METERS
                and UNION_HOLE_SLIT_METERS <= area / span < UNION_HOLE_THIN_METERS)
        if area > max_hole or thin:
            if report is not None:
                report["hole"] = True
            return None
    parts = []
    for part in outer:
        ring = _tidy_ring(_fillet_ring(_smooth_steps(_tidy_ring(_close_notches(_tidy_ring(part)))), arms))
        if len(ring) < 3:
            return None
        out = [back(p) for p, _l in ring]
        if surface_check.defect(out) is not None or surface_check.defect(quantized(out)) is not None:
            return None
        # Зубцы срезаются уже у принятого контура: срез не должен менять,
        # каким путём строится узел (иначе контур, раньше отбракованный, лёг
        # бы на обе ленты проспекта у разворота и стёр линии полос).
        blunt = _blunt_teeth(ring)
        if blunt != ring:
            trimmed = [back(p) for p, _l in blunt]
            if surface_check.defect(trimmed) is None and surface_check.defect(quantized(trimmed)) is None:
                ring, out = blunt, trimmed
        parts.append((out, _outline_kerbs(ring, arms, back)))
    if len(parts) > 1:
        # Кластер распался на куски, не связанные лентами (узлы свела близость,
        # а не общий кусок): каждый кусок — своя площадь.
        if report is not None:
            report["parts"] = parts
        return None
    if kerbs is not None:
        kerbs.extend(parts[0][1])
    return parts[0][0]


# Лента поперёк пустоты (к её оси под углом больше этого) — разворот,
# запирающий разделительную.
NOSE_TRANSVERSE_DEGREES = 45.0


def _median_nose(hole, arms):
    """Пустота объединения — нос разделительной у устья, а не полоса,
    запертая разворотом.

    Нос на дальнем от центра конце закрыт заливкой (перемычкой устья или щели
    между лентами), у запертой полосы там лента разворота поперёк. Без этого различия носы считались запертыми
    полосами, узел рассыпался по узлам, и между кусками светились щели
    (Мирзо Улугбек × Паркент, 41.3169, 69.3164); а одна метка заливки на
    обе роли пропустила бы и саму запертую полосу (Каратош).
    """
    if not any(label[0] in ("bridge", "mouth-bridge") for _p, label in hole):
        return False
    points = [p for p, _l in hole]
    a, b = max(((p, q) for p in points for q in points),
               key=lambda pq: math.hypot(pq[0][0] - pq[1][0], pq[0][1] - pq[1][1]))
    axis = _unit(b[0] - a[0], b[1] - a[1])
    if axis == (0.0, 0.0):
        return False
    # Дальний от центра узла конец полосы: у носа там заливка устья, у
    # запертой полосы — разворот поперёк (ближний конец у обоих упирается в
    # поперечную улицу самого перекрёстка).
    far, near = (a, b) if math.hypot(*a) > math.hypot(*b) else (b, a)

    def at_far(p):
        return math.hypot(p[0] - far[0], p[1] - far[1]) < math.hypot(p[0] - near[0], p[1] - near[1])

    limit = math.cos(math.radians(NOSE_TRANSVERSE_DEGREES))
    filled = False
    for index, (p, label) in enumerate(hole):
        q = hole[(index + 1) % len(hole)][0]
        if not at_far(((p[0] + q[0]) / 2.0, (p[1] + q[1]) / 2.0)):
            continue
        if label[0] in ("bridge", "mouth-bridge"):
            filled = True
        elif label[0] in ("side", "back", "cap") and label[1] < len(arms):
            d = arms[label[1]]["d"]
            if abs(d[0] * axis[0] + d[1] * axis[1]) < limit:
                return False
    return filled


def _arm_width(label, arms):
    if label[0] in ("side", "back", "cap") and label[1] < len(arms):
        return arms[label[1]]["width"]
    if label[0] == "arc":
        return label[2]
    return None


def _fillet_ring(ring, arms):
    """Скруглить вогнутые углы внешнего края (угол квартала) бордюрной дугой."""
    n = len(ring)
    out = []
    for i in range(n):
        a, b, c = ring[i - 1][0], ring[i][0], ring[(i + 1) % n][0]
        before, after = ring[i - 1][1], ring[i][1]
        u = (b[0] - a[0], b[1] - a[1])
        v = (c[0] - b[0], c[1] - b[1])
        lu, lv = math.hypot(*u), math.hypot(*v)
        cross = u[0] * v[1] - u[1] * v[0]
        turn = math.atan2(cross, u[0] * v[0] + u[1] * v[1])
        kerbish = _is_kerbish(before) and _is_kerbish(after)
        if turn >= -math.radians(KERB_STRAIGHT_DEGREES) or not kerbish or lu < 0.5 or lv < 0.5:
            out.append(ring[i])
            continue
        widths = [w for w in (_arm_width(before, arms), _arm_width(after, arms)) if w]
        radius = corner_radius(min(widths), min(widths)) if widths else KERB_RADIUS_MIN
        if len(widths) == 2:
            radius = corner_radius(widths[0], widths[1])
        half = abs(turn) / 2
        tangent = radius * math.tan(half)
        room = 0.45 * min(lu, lv)
        if tangent > room:
            tangent = room
            radius = tangent / math.tan(half)
        if radius < 1.0:
            out.append(ring[i])
            continue
        du, dv = (u[0] / lu, u[1] / lu), (v[0] / lv, v[1] / lv)
        p1 = (b[0] - du[0] * tangent, b[1] - du[1] * tangent)
        p2 = (b[0] + dv[0] * tangent, b[1] + dv[1] * tangent)
        # Центр — снаружи фигуры: справа от хода против часовой.
        centre = (p1[0] + du[1] * radius, p1[1] - du[0] * radius)
        a0 = math.atan2(p1[1] - centre[1], p1[0] - centre[0])
        a1 = math.atan2(p2[1] - centre[1], p2[0] - centre[0])
        sweep = (a1 - a0 + math.pi) % (2 * math.pi) - math.pi
        steps = max(2, min(int(abs(math.degrees(sweep)) / MOUTH_ARC_STEP_DEGREES) + 1,
                           int(radius * abs(sweep) / FILLET_ARC_SPACING) + 1))
        width = min(widths) if widths else 2 * KERB_RADIUS_MIN
        arc_label = ("arc", None, width,
                     before[1] if before[0] == "side" else None, after[1] if after[0] == "side" else None)
        out.append((p1, arc_label))
        for k in range(1, steps):
            ang = a0 + sweep * k / steps
            out.append(((centre[0] + radius * math.cos(ang), centre[1] + radius * math.sin(ang)), arc_label))
        out.append((p2, after))
    return out


def _outline_kerbs(ring, arms, back):
    """Бордюр — внешний край без устьев и перемычек: [(магистральный?, линия)]."""
    n = len(ring)
    start = next((i for i in range(n) if not _is_kerbish(ring[i][1])), None)
    if start is None:
        return []
    chains, current, touched = [], [], set()
    for k in range(1, n + 1):
        i = (start + k) % n
        point, label = ring[i]
        if _is_kerbish(label):
            if not current:
                current = [point]
            current.append(ring[(i + 1) % n][0])
            if label[0] == "side":
                touched.add(label[1])
            elif label[0] == "arc":
                touched.update(x for x in label[3:] if x is not None)
        elif current:
            chains.append((current, touched))
            current, touched = [], set()
    if current:
        chains.append((current, touched))
    result = []
    for line, legs_touched in chains:
        length = sum(math.hypot(b[0] - a[0], b[1] - a[1]) for a, b in zip(line, line[1:]))
        if length < 2.0 or len(line) < 2:
            continue
        codes = [arms[i]["code"] for i in legs_touched if i < len(arms)]
        major = bool(codes) and all(c is not None and c <= KERB_MAJOR_MAX_CLASS for c in codes)
        result.append((major, [back(p) for p in line]))
    return result


def _slip_nodes(legs):
    """Ключи узлов кластера, где к ленте острым углом примыкает съезд."""
    by_node = {}
    for leg in legs:
        by_node.setdefault(_node_key(leg[0]), []).append(leg)
    return {key for key, alone in by_node.items()
            if _is_major_node(alone) and not _joins_cluster(alone)}


_UNSET = object()


def _level_colour(legs, colour):
    """Цвет куска разобранного узла: кусок у моста — своего уровня.

    Узел у торца эстакады попадает в один кластер с наземным перекрёстком
    под ней (в 20–30 м) и красился его нейтральным цветом — серые заплатки
    на магистрали у торцов эстакад (аудит 28.G, №3). Кусок, у которого есть
    ноги моста, решает цвет по своим ногам.
    """
    if any(getattr(leg, "bridge", False) for leg in legs):
        return junction_colour_code(legs)
    return colour


# Чем построен каждый перекрёсток (три ноги и больше): по устьям, объединением
# лент или прежней оболочкой — доля оболочки печатается в отчёте сборки.
JUNCTION_OUTLINES = Counter()
# Узел «по узлам» из стольких точек сети и больше — это развязка, рассыпанная
# на пятачки; меньше — обычная цепочка, ей очередь не нужна.
REVIEW_NODES_MIN_KEYS = 4


# Цепочка: три и больше узлов кластера в полосе не шире этого поперёк их
# общей оси и растянутые вдоль неё больше чем на JUNCTION_CHAIN_WIDTHS самой
# широкой ноги. Это ряд примыканий вдоль одной улицы, а не один перекрёсток:
# площадь объединением легла бы на всю улицу между ними и стёрла бы пунктир.
JUNCTION_CHAIN_BAND_METERS = 6.0
JUNCTION_CHAIN_WIDTHS = 2.5


def _is_chain(legs):
    nodes = list({_node_key(leg[0]): leg[0] for leg in legs}.values())
    if len(nodes) < 3:
        return False
    cx = sum(p[0] for p in nodes) / len(nodes)
    cy = sum(p[1] for p in nodes) / len(nodes)
    kx = LAT_METERS * math.cos(math.radians(cy))
    pts = [((p[0] - cx) * kx, (p[1] - cy) * LAT_METERS) for p in nodes]
    sxx = sum(x * x for x, _ in pts)
    syy = sum(y * y for _, y in pts)
    sxy = sum(x * y for x, y in pts)
    angle = 0.5 * math.atan2(2 * sxy, sxx - syy)
    ux, uy = math.cos(angle), math.sin(angle)
    along = [x * ux + y * uy for x, y in pts]
    across = [-x * uy + y * ux for x, y in pts]
    widest = max(leg[2] for leg in legs)
    return (max(across) - min(across) <= JUNCTION_CHAIN_BAND_METERS
            and max(along) - min(along) >= JUNCTION_CHAIN_WIDTHS * widest)


def _union_figure(legs, kerbs, report=None):
    """Контур объединением лент, если вышел и не заливает лишнего; kerbs
    получает его бордюры."""
    found = []
    outline = union_outline(legs, found, report)
    if not outline or uncovered_share(legs, outline) > JUNCTION_MAX_UNCOVERED:
        return None
    kerbs.extend(found)
    return outline


def _makes_figure(legs):
    """Даст ли кластер площадь узла (_junction_figures)."""
    if len(legs) < MIN_JUNCTION_ARMS and not _seam_needs_patch(legs):
        return False
    # Площадь узла лежит на земле, под мостами: у узла, все ноги которого на
    # эстакаде, она заливала асфальтом зазор между её настилами.
    if all(getattr(leg, "bridge", False) for leg in legs):
        return False
    return max(leg[2] for leg in legs) >= JUNCTION_MIN_WIDEST_METERS


def _junction_figures(legs, outlined, retry=True, colour=_UNSET):
    if not _makes_figure(legs):
        return
    keys = {_node_key(leg[0]) for leg in legs}
    # Примыкание съезда к ленте (_joins_cluster) само по себе — асфальт, но не
    # перекрёсток: с битом полосы, как перемычка между направлениями. Его
    # центр иначе притягивал стоп-линию к переходу за узлом (Навои,
    # 07.10.2026), а маска узла резала бы пунктир ленты.
    # Съезд, отделённый от своего перекрёстка (retry=False), остаётся узлом:
    # его площадь и раньше была частью перекрёстка и резала разметку.
    flags = AREA_FLAG_CLOSED
    if retry and len(keys) == 1 and _slip_nodes(legs):
        flags |= AREA_FLAG_STRIP
    # Цвет — один на весь кластер: куски разобранного узла не красятся порознь.
    if colour is _UNSET:
        colour = junction_colour_code(legs)
    flags = with_junction_class(flags, colour)
    if retry and _big_ring(legs):
        yield from _ring_figures(legs, outlined, flags, colour)
        return
    kerbs = []
    report = {}
    outline = _mouth_figure(legs, kerbs)
    way = "mouth"
    mouth_uncovered = uncovered_share(legs, outline) if outline else 1.0
    curved = _has_curved_leg(legs)
    try_union = (len(legs) >= MIN_JUNCTION_ARMS and not _is_chain(legs)
                 and (len(keys) > 1 or not outline or curved or mouth_uncovered > UNION_TRY_UNCOVERED))
    if try_union:
        found = []
        candidate = _union_figure(legs, found, report)
        # Контур по устьям строит подходы прямыми лучами и на кривых дорогах
        # выстреливает рогом в тротуар (Навои × Лабзак). Объединение лент идёт
        # по кривой оси и берётся при изогнутых подходах или меньшей пустоте.
        cand_uncovered = uncovered_share(legs, candidate) if candidate else 1.0
        prefer = (not outline
                  or (curved and cand_uncovered <= mouth_uncovered + UNION_PREFER_UNCOVERED)
                  or mouth_uncovered > cand_uncovered + UNION_PREFER_UNCOVERED)
        if candidate and prefer:
            outline = candidate
            kerbs[:] = found
            way = "union"
    # Пустота, которую объединение не заливает (разделительная, квартал), —
    # её зальёт и контур по устьям, и оболочка: узел строится по узлам.
    if report.get("hole") and len(keys) > 1:
        outline = None
        way = "nodes"
    # Цепочка без контура по устьям — тоже по узлам: её оболочка и есть та
    # полоса вдоль улицы, ради которой цепочку не строят объединением.
    if not outline and len(keys) > 1 and _is_chain(legs):
        way = "nodes"
    if not outline and way != "nodes" and report.get("parts"):
        parts = [(ring, found) for ring, found in report["parts"]
                 if uncovered_share(legs, ring) <= JUNCTION_MAX_UNCOVERED]
        if len(parts) == len(report["parts"]):
            if retry:
                JUNCTION_OUTLINES["union"] += 1
            if outlined is not None:
                outlined.update(keys)
            for ring, found in parts:
                yield (AREA_JUNCTION, flags, settled_ring(ring))
                for major, line in found:
                    yield (AREA_KERB, FILLET_MAJOR if major else 0, line)
            return
    if retry and len(legs) >= MIN_JUNCTION_ARMS:
        JUNCTION_OUTLINES[way if outline or way == "nodes" else "hull"] += 1
        if not outline and (way != "nodes" or len(keys) >= REVIEW_NODES_MIN_KEYS):
            _note_review(legs, "hull" if way != "nodes" else "nodes")
    if outline:
        if outlined is not None:
            outlined.update(keys)
        # Чистка по сетке — у готового контура объединением, после выбора
        # пути: иначе она меняла бы сравнение с контуром по устьям.
        yield (AREA_JUNCTION, flags, settled_ring(outline) if way == "union" else outline)
        for major, line in kerbs:
            yield (AREA_KERB, FILLET_MAJOR if major else 0, line)
        return
    # Ядро, оставшееся без съездов, — только контуром по устьям: оболочка
    # такого ядра тянулась бы вдоль проспекта на сотню метров через
    # разделительную (Шота Руставели, 07.10.2026). Не вышел контур — по узлам.
    ring = _hull_of(legs) if (retry or len(keys) == 1) and way != "nodes" else []
    if retry and not ring and way != "nodes":
        return
    if ring and _hull_fits(legs, ring):
        scale = _lon_scale([legs[0][0]]) or 1.0
        shaped = clip_to_reach(legs, round_corners(ring, kerb_radius(legs), scale))
        if len(shaped) >= 3:
            yield (AREA_JUNCTION, flags, shaped)
            yield _hull_kerb(legs, shaped)
        return
    # Ни контур по устьям, ни оболочка не вышли, а в кластере есть узлы
    # съездов в 25–50 м от центра — пробуем без них. Чорсу (07.10.2026): с
    # ними контур выходил «крыльями» и отбраковывался, узел рассыпался на
    # пятачки с выгрызами между ними.
    # Только когда иначе узел рассыпался бы: где вышла оболочка, съезд в ней
    # остаётся — без неё на Навои × Рашидов открылись стрелки, стоявшие за
    # стоп-линией и на выезде (их прятала площадь узла).
    slips = _slip_nodes(legs) if retry and len(keys) > 1 else set()
    if slips and slips != keys:
        core = defaultdict(list)
        for leg in legs:
            if _node_key(leg[0]) not in slips:
                core[_node_key(leg[0])].append(leg)
        for group in cluster_junctions(core):
            yield from _junction_figures(group, outlined, retry=False, colour=_level_colour(group, colour))
        for key in sorted(slips):
            alone = [leg for leg in legs if _node_key(leg[0]) == key]
            yield from _junction_figures(alone, outlined, retry=False, colour=_level_colour(alone, colour))
        return
    # Кластер растянулся — разбираем обратно по узлам. Лучше шов, чем
    # двор, залитый асфальтом.
    by_node = {}
    for leg in legs:
        by_node.setdefault(_node_key(leg[0]), []).append(leg)
    for key in sorted(by_node):
        alone = by_node[key]
        if len(alone) < MIN_JUNCTION_ARMS and not _seam_needs_patch(alone):
            continue
        # Узел цепочки — своим контуром: подход к соседнему узлу кончается на
        # середине куска (union_outline), и фигуры встают встык, а не внахлёст.
        piece_flags = with_junction_class(flags & ~(JUNCTION_CLASS_MASK << JUNCTION_CLASS_SHIFT),
                                          _level_colour(alone, colour))
        found = []
        own = _union_figure(alone, found) if len(alone) >= MIN_JUNCTION_ARMS else None
        if own:
            if outlined is not None:
                outlined.add(key)
            yield (AREA_JUNCTION, piece_flags, settled_ring(own))
            for major, line in found:
                yield (AREA_KERB, FILLET_MAJOR if major else 0, line)
            continue
        small = _hull_of(alone)
        # Оболочка одного узла тоже бывает клином: острый угол входа даёт
        # её и без сведения узлов. Не влезла — стык закроет линия.
        if small and _hull_fits(alone, small):
            small = clip_to_reach(alone, small)
            if len(small) >= 3:
                yield (AREA_JUNCTION, with_junction_class(flags & ~(JUNCTION_CLASS_MASK << JUNCTION_CLASS_SHIFT),
                                                          _level_colour(alone, colour)), small)
                yield _hull_kerb(alone, small)


# Большая круговая площадь (Сапёрная): кольцо — лентами с разметкой по кругу,
# площадь узла — только у каждого примыкания по устьям. Кластером узлы кольца
# заливались целиком, вместе с островками и полосами. Малые круги (радиус до
# RING_BIG_RADIUS_METERS) строятся по-прежнему — одним узлом с островом.
RING_BIG_RADIUS_METERS = 22.0
RING_MAX_RADIUS_METERS = 80.0
RING_MAX_CLASS = 5
RING_MIN_TURN_RADIANS = 0.15


def ring_radius(legs):
    """Радиус кольца по изгибу его кусков в кластере, м; None — не понять."""
    radii = []
    for leg in legs:
        if not getattr(leg, "ring", False):
            continue
        path = leg.path() if hasattr(leg, "path") else None
        if not path or len(path) < 3:
            continue
        turn = sum(math.radians(_turn_degrees(a, b, c)) for a, b, c in zip(path, path[1:], path[2:]))
        if turn >= RING_MIN_TURN_RADIANS:
            radii.append(polyline_meters(path) / turn)
    if not radii:
        return None
    radii.sort()
    return radii[len(radii) // 2]


def big_ring_roads(roads):
    """id кусков колец радиусом от RING_BIG_RADIUS_METERS."""
    return {id(road) for group, _centre, _radius in _big_rings(roads) for road in group}


def big_ring_circles(roads):
    """[(центр, радиус)] больших колец."""
    return [(centre, radius) for _group, centre, radius in _big_rings(roads)]


def _big_rings(roads):
    """[(куски, центр, радиус)] колец площадей: круговое движение магистралей
    (класс до tertiary) радиусом RING_BIG_RADIUS_METERS…RING_MAX_RADIUS_METERS.
    Замкнутые дворовые петли и сквер-кольцо Амира Темура сюда не попадают."""
    rings = [road for road in roads if road[1] & FLAG_RING and len(road[2]) >= 2]
    parent = list(range(len(rings)))

    def root(i):
        while parent[i] != i:
            parent[i] = parent[parent[i]]
            i = parent[i]
        return i

    by_end = defaultdict(list)
    for index, road in enumerate(rings):
        for end in (road[2][0], road[2][-1]):
            by_end[_node(end)].append(index)
    for members in by_end.values():
        for other in members[1:]:
            parent[root(other)] = root(members[0])
    groups = defaultdict(list)
    for index, road in enumerate(rings):
        groups[root(index)].append(road)
    big = []
    for group in groups.values():
        if any(road[0] > RING_MAX_CLASS for road in group):
            continue
        points = [p for road in group for p in road[2]]
        centre = (sum(p[0] for p in points) / len(points), sum(p[1] for p in points) / len(points))
        radius = sum(meters_between(p, centre) for p in points) / len(points)
        if RING_BIG_RADIUS_METERS <= radius <= RING_MAX_RADIUS_METERS:
            big.append((group, centre, radius))
    return big


def mark_big_rings(chains, arms):
    """Пометить ноги на кусках больших колец сети (leg.big_ring): узлы решают
    по тем же кольцам, что разметка и островки, а не по изгибу своих ног."""
    pieces = [piece for _street, chain in chains for piece in chain]
    # Кольца страны считаются один раз: в цикле по кускам это был квадрат —
    # сборка страны (1,2 млн кусков) не кончалась никогда (Pi, 15.12).
    ring_ids = big_ring_roads(pieces)
    big = {id(piece[2]) for piece in pieces if id(piece) in ring_ids}
    for legs in arms.values():
        for leg in legs:
            leg.big_ring = id(leg.piece) in big


def _big_ring(legs):
    ring_legs = [leg for leg in legs if getattr(leg, "ring", False)]
    if not ring_legs:
        return False
    marked = [getattr(leg, "big_ring", None) for leg in ring_legs]
    if any(flag is not None for flag in marked):
        return any(marked)
    if any((getattr(leg, "code", None) or 0) > RING_MAX_CLASS for leg in ring_legs):
        return False
    radius = ring_radius(legs)
    return radius is not None and RING_BIG_RADIUS_METERS <= radius <= RING_MAX_RADIUS_METERS


def _ring_figures(legs, outlined, flags, colour):
    """Узлы большого кольца — каждый своим контуром по устьям; не вышел —
    оболочкой, обрезанной кругом досягаемости."""
    JUNCTION_OUTLINES["ring"] += 1
    by_node = defaultdict(list)
    for leg in legs:
        by_node[_node_key(leg[0])].append(leg)
    for key in sorted(by_node):
        alone = by_node[key]
        if len(alone) < MIN_JUNCTION_ARMS and not _seam_needs_patch(alone):
            continue
        piece_flags = with_junction_class(flags & ~(JUNCTION_CLASS_MASK << JUNCTION_CLASS_SHIFT),
                                          _level_colour(alone, colour))
        kerbs = []
        outline = _mouth_figure(alone, kerbs)
        if outline:
            if outlined is not None:
                outlined.add(key)
            yield (AREA_JUNCTION, piece_flags, outline)
            for major, line in kerbs:
                yield (AREA_KERB, FILLET_MAJOR if major else 0, line)
            continue
        small = _hull_of(alone)
        if small and _hull_fits(alone, small):
            small = clip_to_reach(alone, small)
            if len(small) >= 3:
                yield (AREA_JUNCTION, piece_flags, small)
                yield _hull_kerb(alone, small)


def _hull_kerb(legs, ring):
    """Бордюр запасной оболочки — весь её край; куски на лентах подходов
    (устья) срежет kerb_off_ribbons в iter_junctions. Раньше оболочка шла без
    бордюра вовсе: асфальт обрывался в землю голым краем (32C)."""
    codes = [getattr(leg, "code", None) for leg in legs]
    major = bool(codes) and all(c is not None and c <= KERB_MAJOR_MAX_CLASS for c in codes)
    return (AREA_KERB, FILLET_MAJOR if major else 0, list(ring) + [ring[0]])


# Галтели: радиус бордюра — доля ширины узкой из двух дорог, в пределах.
# Замер по Яндексу у проспектов Ташкента: скругление 8–12 м, у дворов 3–4.
FILLET_WIDTH_SHARE = 0.6
# Меньше 5 м скругление после квантования тайла (1e-5° ≈ 1,1 м) вырождается
# или перекручивается — замер по Ташкенту: из 44 тыс. галтелей с минимумом
# 3 м половина не прошла ворота.
FILLET_RADIUS_MIN = 5.0
FILLET_RADIUS_MAX = 12.0
# Угол между подходами: уже этого — съезд вдоль дороги, шире — почти прямая.
#
# Было 25°: на остром угле касательные уходили на 20+ м вдоль кромок, и
# галтель становилась длинным асфальтовым клином МЕЖДУ дорогами — зубцами
# вдоль правой кромки Беруни у вливающихся съездов (05.10.2026). На таком угле
# в жизни не асфальт, а «нос» островка; асфальтом скругляем только
# настоящие углы перекрёстка.
FILLET_MIN_ANGLE = 60.0
FILLET_MAX_ANGLE = 165.0
# Дальше этого от узла точка касания — дуга ушла бы за соседний перекрёсток
# (и на остром угле давала бы клин).
FILLET_MAX_TANGENT = 15.0
# Метров между точками дуги. 3 м давали на радиусе 7,5 м три отрезка — угол
# читался фаской; 1,2 м ломали 66 галтелей центра самопересечением после
# округления до 1e-5° (15.12.2026), 2 м — отказов не больше, чем при 3.
FILLET_ARC_SPACING = 2.0
FILLET_MAJOR_WIDTH = 9.0


def fillet_between(node, leg_a, leg_b):
    """Галтель между подходами a и b (b — следующий против часовой) или None.

    Кромка a, обращённая к b, — левая (по ходу от узла), кромка b — правая.
    Они сходятся в P; дуга радиуса R касается обеих в T1 и T2; галтель —
    P, T1, дуга, T2. Всё в метрах вокруг узла.
    """
    lat0 = node[1]
    kx = LAT_METERS * math.cos(math.radians(lat0))

    def local(p):
        return ((p[0] - node[0]) * kx, (p[1] - node[1]) * LAT_METERS)

    def world(p):
        return (node[0] + p[0] / kx, node[1] + p[1] / LAT_METERS)

    (ax, ay), (bx, by) = local(leg_a[1]), local(leg_b[1])
    la, lb = math.hypot(ax, ay), math.hypot(bx, by)
    if la == 0 or lb == 0:
        return None
    ua, ub = (ax / la, ay / la), (bx / lb, by / lb)
    between = math.degrees((math.atan2(ub[1], ub[0]) - math.atan2(ua[1], ua[0])) % (2 * math.pi))
    if not FILLET_MIN_ANGLE <= between <= FILLET_MAX_ANGLE:
        return None
    na = (-ua[1], ua[0])            # левая нормаль a — к b
    nb = (ub[1], -ub[0])            # правая нормаль b — к a
    pa = (na[0] * leg_a[2] / 2, na[1] * leg_a[2] / 2)
    pb = (nb[0] * leg_b[2] / 2, nb[1] * leg_b[2] / 2)
    # pa + t·ua = pb + s·ub
    det = ua[0] * (-ub[1]) - ua[1] * (-ub[0])
    if abs(det) < 1e-9:
        return None
    rx, ry = pb[0] - pa[0], pb[1] - pa[1]
    t = (rx * (-ub[1]) - ry * (-ub[0])) / det
    s = (ua[0] * ry - ua[1] * rx) / det
    if t < -1.0 or s < -1.0:
        return None
    corner = (pa[0] + ua[0] * t, pa[1] + ua[1] * t)
    radius = max(FILLET_RADIUS_MIN, min(FILLET_RADIUS_MAX,
                                        FILLET_WIDTH_SHARE * min(leg_a[2], leg_b[2])))
    half = math.radians(between) / 2
    tangent = radius / math.tan(half)
    if tangent > FILLET_MAX_TANGENT or t + tangent > la + 30 or s + tangent > lb + 30:
        return None
    t1 = (corner[0] + ua[0] * tangent, corner[1] + ua[1] * tangent)
    t2 = (corner[0] + ub[0] * tangent, corner[1] + ub[1] * tangent)
    bis = (ua[0] + ub[0], ua[1] + ub[1])
    norm = math.hypot(*bis)
    if norm == 0:
        return None
    centre_dist = radius / math.sin(half)
    centre = (corner[0] + bis[0] / norm * centre_dist, corner[1] + bis[1] / norm * centre_dist)
    start = math.atan2(t1[1] - centre[1], t1[0] - centre[0])
    end = math.atan2(t2[1] - centre[1], t2[0] - centre[0])
    sweep = (end - start + math.pi) % (2 * math.pi) - math.pi     # короткая дуга, к углу
    # Точки дуги — по длине, а не по углу: при шаге 1,5 м квантование тайла
    # (≈1,1 м) превращало маленькую дугу в пилу, задевающую саму себя.
    steps = max(3, int(radius * abs(sweep) / FILLET_ARC_SPACING))
    arc = [(centre[0] + radius * math.cos(start + sweep * k / steps),
            centre[1] + radius * math.sin(start + sweep * k / steps)) for k in range(steps + 1)]
    # Без точек касания: у них «носик» нулевого угла, и квантование тайла
    # перекручивало его сам с собой. Хорда от угла к соседней точке дуги
    # срезает носик на доли метра — глазом не видно.
    ring = [corner] + arc[1:-1]
    if len(ring) < 3:
        return None
    flags = AREA_FLAG_CLOSED | (FILLET_MAJOR if min(leg_a[2], leg_b[2]) >= FILLET_MAJOR_WIDTH else 0)
    return (AREA_FILLET, flags, [world(p) for p in ring])


def iter_fillets(arms, skip=()):
    """Галтели на углах каждого перекрёстка: между соседними по углу подходами.

    skip — узлы, чей перекрёсток уже построен по устьям с дугами бордюра:
    там галтель лишняя и торчала серым клином у примыкания (07.10.2026).
    """
    for key in sorted(arms):
        legs = arms[key]
        if len(legs) < MIN_JUNCTION_ARMS or key in skip:
            continue
        node = legs[0][0]
        kx = LAT_METERS * math.cos(math.radians(node[1]))
        ordered = sorted(legs, key=lambda leg: math.atan2((leg[1][1] - node[1]) * LAT_METERS,
                                                          (leg[1][0] - node[0]) * kx))
        for index, leg in enumerate(ordered):
            fillet = fillet_between(node, leg, ordered[(index + 1) % len(ordered)])
            if fillet:
                yield fillet


def build_junctions(arms):
    return list(iter_junctions(arms))


FLARES_ENABLED = False


def iter_flares(arms):
    """Фаска подхода: полотно расширяется на последних метрах перед узлом.

    Расширение ограничено четвертью ширины и шириной самого узла — иначе
    дворовый проезд, упирающийся в проспект, раздувается вдвое и читается как
    ещё один проспект.
    """
    for key in sorted(arms):
        legs = arms[key]
        if len(legs) < MIN_JUNCTION_ARMS:
            continue
        node = legs[0][0]
        scale = _lon_scale([node]) or 1.0
        widest = max(leg[2] for leg in legs)
        for _node, neighbour, width in legs:
            widen = min(FLARE_WIDEN_METERS, width / 4.0,
                        max(0.0, (widest - width) / 2.0))
            if widen <= 0:
                continue
            far = _edge_points(node, neighbour, width, scale, FLARE_METERS)
            near = _edge_points(node, neighbour, width + 2 * widen, scale)
            if not far or not near:
                continue
            yield (AREA_ROAD, AREA_FLAG_CLOSED,
                   [far[0], near[0], near[1], far[1]])


def build_flares(arms):
    return list(iter_flares(arms))

# Что ворота поверхности не пустили в тайл: (вид, причина) → число. Печатается
# в отчёте сборки: рост этих чисел между прогонами — регрессия генерации.
SURFACE_REJECTED = Counter()


def quantized(ring):
    """Кольцо таким, каким оно ляжет в тайл: шаг 1e-5°, без повторов подряд.

    Проверять надо ЭТО, а не исходник: узкая фигура после округления до метра
    бывает иглой, которой до округления не было.
    """
    out = []
    for lon, lat in ring:
        point = (round(lon * SCALE) / SCALE, round(lat * SCALE) / SCALE)
        if not out or out[-1] != point:
            out.append(point)
    if len(out) > 1 and out[0] == out[-1]:
        out.pop()
    return out


def surface_gate(figure):
    """Пропустить фигуру поверхности в тайл или отказать (и сосчитать отказ)."""
    kind, flags, ring = figure
    if not flags & AREA_FLAG_CLOSED:
        return len(quantized(ring)) >= 2      # линия: проверять площадь нечего
    reason = surface_check.defect_of_kind(kind, quantized(ring), flags)
    if reason:
        SURFACE_REJECTED[(kind, reason)] += 1
        return False
    return True


# Контуры проезжей части из OSM текущей сборки и ленты, посаженные по ним
# (id дороги): у таких лент нет своей кромки — бордюр рисует контур.
CARRIAGEWAYS = []
TRACED_ROADS = set()
TRACED_FILL = set()    # куски внутри контура: асфальт у них рисует контур


def _carry_renamed(renamed, explicit_widths, road_meta):
    """Ширина, метаданные и метка контура переходят к пересобранной дороге."""
    for old_id, new_road in renamed:
        new_id = id(new_road)
        if old_id in RULE_WIDTHS:
            RULE_WIDTHS[new_id] = RULE_WIDTHS.pop(old_id)
        if road_meta and old_id in road_meta:
            road_meta[new_id] = road_meta.pop(old_id)
        if old_id in explicit_widths and new_id not in explicit_widths:
            explicit_widths[new_id] = explicit_widths.pop(old_id)
        if old_id in TRACED_ROADS:
            TRACED_ROADS.discard(old_id)
            TRACED_ROADS.add(new_id)


def fit_roads_to_carriageways(roads, explicit_widths):
    """Ленты внутри контура проезжей части → ось по его середине, ширина по
    нему. Возвращает (дороги, сколько посажено, [(id старой, новая)])."""
    TRACED_ROADS.clear()
    TRACED_FILL.clear()
    if not CARRIAGEWAYS:
        return roads, 0, []
    index = carriageway.Index(CARRIAGEWAYS)
    out, renamed = [], []
    for road in roads:
        code, flags, points = road[0], road[1], road[2]
        if code > SURFACE_MAX_CLASS or flags & (FLAG_BRIDGE | FLAG_TUNNEL) or len(points) < 2:
            out.append(road)
            continue
        if flags & FLAG_LINK:
            # Съезд и карман внутри контура стоят где нарисованы; только без
            # своей кромки — бордюр у контура.
            if carriageway.inside_share(points, index) >= carriageway.INSIDE_SHARE:
                TRACED_ROADS.add(id(road))
            out.append(road)
            continue
        fitted = carriageway.fit(points, index)
        if fitted is None:
            out.append(road)
            continue
        line, width = fitted
        explicit_widths.pop(id(road), None)
        # Внутри контура асфальт рисует контур, а не лента: лента там только
        # несёт разметку. Снаружи (у торцов) — обычная лента.
        for run, inside in _runs_by_contour(line, index):
            piece = (code, flags, simplify(run, 0.3 / LAT_METERS)) + tuple(road[3:])
            explicit_widths[id(piece)] = width
            if inside:
                TRACED_ROADS.add(id(piece))
                TRACED_FILL.add(id(piece))
            renamed.append((id(road), piece))
            out.append(piece)
    return out, len(TRACED_ROADS), renamed


CONTOUR_RUN_MIN_METERS = 6.0


def _runs_by_contour(line, index):
    """[(кусок, внутри ли контура)] — ломаная, разрезанная по краю контура.
    Куски короче CONTOUR_RUN_MIN_METERS прилипают к соседу."""
    flags = [index.containing(point) is not None for point in line]
    runs = []
    for point, inside in zip(line, flags):
        if runs and runs[-1][1] == inside:
            runs[-1][0].append(point)
        elif runs:
            runs.append(([runs[-1][0][-1], point], inside))
        else:
            runs.append(([point], inside))
    merged = []
    for run, inside in runs:
        if merged and (polyline_meters(run) < CONTOUR_RUN_MIN_METERS or merged[-1][1] == inside):
            merged[-1] = (merged[-1][0] + run[1:], merged[-1][1])
        else:
            merged.append((run, inside))
    if len(merged) > 1 and polyline_meters(merged[0][0]) < CONTOUR_RUN_MIN_METERS:
        merged[1] = (merged[0][0] + merged[1][0][1:], merged[1][1])
        merged.pop(0)
    return [(run, inside) for run, inside in merged if len(run) >= 2]


def carriageway_kerbs(roads):
    """Бордюры контуров проезжей части: (AREA_KERB, флаги, линия)."""
    for code, ring in CARRIAGEWAYS:
        xs, ys = [p[0] for p in ring], [p[1] for p in ring]
        box = (min(xs), min(ys), max(xs), max(ys))
        index = carriageway.Index([(code, ring)])
        through, side = [], []
        for road in roads:
            if road[0] > 7 or road[1] & (FLAG_BRIDGE | FLAG_TUNNEL):
                continue
            if not any(box[0] <= p[0] <= box[2] and box[1] <= p[1] <= box[3] for p in road[2]):
                continue
            inside = carriageway.inside_share(road[2], index)
            (through if inside >= 0.5 else side).append(road[2])
        for line in carriageway.kerb_lines(ring, through, side):
            yield (AREA_KERB, FILLET_MAJOR if code <= 4 else 0, line)


def _untraced(figures, index):
    """Угаданное у контура проезжей части не строится: там правда из OSM.
    Асфальт узлов и галтели остаются — они под контуром не видны."""
    for figure in figures:
        if index is not None and figure[0] in (AREA_MEDIAN, AREA_DIVIDER, AREA_KERB) \
                and carriageway.near_any(index, figure[2]):
            continue
        yield figure


def stream_surface(roads, target_dir, degrees, handles=64, islands=(),
                   hires_path=None, explicit_widths=None):
    """Поверхность — на диск потоком, по тому же закону, что дома.

    Контур улицы примерно втрое тяжелее её осевой по вершинам, и держать слой
    списком нельзя: замерено 433 байта на дорогу, а дорог в стране 604 522.
    Склейка при этом всё равно идёт по всей сети — иначе улица разорвётся на
    границе тайла, — но наружу отдаётся только индекс.

    Если задан `hires_path`, параллельно пишется поток полотна с точностью
    MVT_SURFACE_SCALE (1e-6° ≈ 0,11 м) для MVT z15 — без огрубления до 1,1 м.
    """
    work = os.path.join(target_dir, "_surface")
    shutil.rmtree(work, ignore_errors=True)
    os.makedirs(work, exist_ok=True)
    open_files = OrderedDict()
    keys = set()
    hires_handle = gzip.open(hires_path, "wt", encoding="utf-8") if hires_path else None

    def sink(key):
        handle = open_files.get(key)
        if handle is not None:
            open_files.move_to_end(key)
            return handle
        while len(open_files) >= handles:
            open_files.popitem(last=False)[1].close()
        handle = open(os.path.join(work, key + ".jsonl"), "a", encoding="utf-8")
        open_files[key] = handle
        keys.add(key)
        return handle

    try:
        chains = street_chains(roads, explicit_widths=explicit_widths)
        arms = junction_arms(chains)
        mark_big_rings(chains, arms)

        def put(figure):
            if not surface_gate(figure):
                return
            kind, flags, ring = figure
            row = json.dumps([kind, flags, encode(ring)], separators=(",", ":"))
            for key in tile_keys_of(ring, degrees):
                sink(key).write(row + "\n")
            if hires_handle is not None:
                hires_flat = encode(ring, MVT_SURFACE_SCALE)
                if len(hires_flat) >= 4:
                    hires_handle.write(json.dumps([kind, flags, hires_flat], separators=(",", ":")) + "\n")

        for figure in iter_surface(street for street, _chain in chains):
            put(figure)
        outlined = set()
        colours = JunctionColours()
        placed = JunctionRings()
        traced = carriageway.Index(CARRIAGEWAYS) if CARRIAGEWAYS else None
        for figure in _untraced(iter_junctions(arms, outlined, colours), traced):
            if figure[0] == AREA_JUNCTION and figure[1] & AREA_FLAG_CLOSED and len(figure[2]) >= 3:
                placed.add(figure[2])
            put(figure)
        # Фаски подходов больше не нужны: узел строится по устьям с дугами
        # бордюра, а фаска поверх него торчала серым клином у каждого
        # примыкания (Кумарик, Олмазор, 07.10.2026).
        if FLARES_ENABLED:
            for figure in iter_flares(arms):
                put(figure)
        for figure in iter_fillets(arms, outlined):
            put(figure)
        spots = junction_spots(arms)
        stops_index = junction_index(median_stops(arms, chains, outlined))
        medians = list(_untraced(build_medians(chains, stops_index, colours), traced))
        for figure in medians:
            put(figure)
        for figure in _untraced(build_closing(chains, stops_index, medians), traced):
            put(figure)
        del chains
        # Середина перекрёстка — не островок и не разделительная: у Навои ×
        # Рашидов (28.09.2026) квадрат асфальта между четырьмя лентами проходил
        # и порог площади, и правило состава. Отличает его место: центр такой
        # фигуры лежит в пределах досягаемости узлов перекрёстка.
        inner = junction_index([(node, radius * JUNCTION_CORE_REACH) for node, radius in spots])
        for figure in islands:
            put(figure)
        for figure in _untraced(build_islands(roads), traced):
            if islands and _covered_by_drawn(figure[2], islands):
                continue
            if area_hidden("island", figure[2]):
                continue
            if _at_junction(_centroid(figure[2]), inner):
                for piece in placed.outside(figure[2]):
                    put((AREA_JUNCTION_BOX, figure[1], piece))
                continue
            put(figure)
    finally:
        for handle in open_files.values():
            handle.close()
        if hires_handle is not None:
            hires_handle.close()

    written = flush_streamed(work, keys, target_dir, SET_SURFACE)
    shutil.rmtree(work, ignore_errors=True)
    return written


# Ближе этого две встречные проезжие — одна дорога с разметкой, а не проспект
# с островком: восемь метров это ширина двух полос, разделять там нечего.
MEDIAN_MIN_METERS = 8.0
# Дальше этого это уже две разные улицы, а не проспект.
MEDIAN_MAX_METERS = 40.0
# Насколько встречные обязаны быть параллельны. Тридцать градусов — запас на
# генерализацию и на плавные повороты; больше уже перекрёсток.
MEDIAN_MAX_TURN = 30.0
# Реже этого шага полосу не разбиваем: она обязана повторять изгиб проспекта.
MEDIAN_STEP_METERS = 25.0
# Проекция на встречную ленту идёт в одну сторону. Шаг назад больше этого —
# встречная свернула (мост, съезд, слияние), и ближайшая точка прыгнула на
# другой её участок: дальше кромка пошла бы вспять и вывернула полосу
# «бабочкой». Ровно это было на мосту Навои через Анхор (снимок 27.09.2026).
MEDIAN_BACKTRACK_METERS = 3.0
# Ширина полосы между соседними шагами меняется плавно. Скачок больше этого
# на шаге в 25 м — не расхождение проспекта, а прыжок ближайшей точки.
MEDIAN_MAX_GAP_JUMP_METERS = 6.0


def _box_of(points):
    lons = [p[0] for p in points]
    lats = [p[1] for p in points]
    return min(lons), min(lats), max(lons), max(lats)


def _near_boxes(one, other, meters):
    """Сходятся ли рамки двух лент ближе, чем на столько метров."""
    a, b = _box_of(one), _box_of(other)
    slack = meters / LAT_METERS
    scale = math.cos(math.radians((a[1] + a[3]) / 2)) or 1.0
    return not (a[0] - slack / scale > b[2] or b[0] - slack / scale > a[2]
                or a[1] - slack > b[3] or b[1] - slack > a[3])


def _opposite(one, other):
    """Идут ли ленты навстречу друг другу."""
    turn = abs(_bearing(one) - _bearing(other))
    turn = min(turn, 360 - turn)
    return abs(turn - 180) <= MEDIAN_MAX_TURN


def _walk(points, step_meters):
    """Точки вдоль ломаной с шагом в метрах, вместе с направлением."""
    out = []
    travelled = 0.0
    target = 0.0
    for index in range(1, len(points)):
        before, after = points[index - 1], points[index]
        piece = meters_between(before, after)
        if piece <= 0:
            continue
        while target <= travelled + piece:
            share = (target - travelled) / piece
            out.append(((before[0] + (after[0] - before[0]) * share,
                         before[1] + (after[1] - before[1]) * share),
                        (before, after)))
            target += step_meters
        travelled += piece
    return out


class RoadIndex:
    """Оси лент по клеткам: «лежит ли точка на какой-то дороге»."""

    CELL_METERS = 60.0

    def __init__(self, streets):
        self._grid = defaultdict(list)
        cell = self.CELL_METERS / LAT_METERS
        for street in streets:
            half = street[4] / 2.0
            for a, b in zip(street[2], street[2][1:]):
                pad = (half + 2.0) / LAT_METERS
                scale = math.cos(math.radians(a[1])) or 1.0
                x0, x1 = sorted((a[0], b[0]))
                y0, y1 = sorted((a[1], b[1]))
                for gx in range(int((x0 - pad / scale) / cell), int((x1 + pad / scale) / cell) + 1):
                    for gy in range(int((y0 - pad) / cell), int((y1 + pad) / cell) + 1):
                        self._grid[(gx, gy)].append((id(street), a, b, half,
                                                     street[1] & (FLAG_BRIDGE | FLAG_TUNNEL),
                                                     bool(street[1] & FLAG_LINK and not street[3])))

    def blocker(self, *exclude):
        """Функция (кромка, кромка) → True, если поперечник пересекает чужую ленту.

        Только ленту ТОГО ЖЕ уровня: тоннель Фурката под Навои стирал
        разделительную наверху на 250 м (06.10.2026)."""
        skip = {id(street) for street in exclude}
        level = (exclude[0][1] & (FLAG_BRIDGE | FLAG_TUNNEL)) if exclude else 0
        cell = self.CELL_METERS / LAT_METERS

        def blocked(left, right):
            # От края до края поперечника: три точки в середине пропускали
            # чужую ленту, заходящую на полосу краем (метрика
            # medians_on_asphalt — 5,7 % разделительных на асфальте).
            for share in (0.1, 0.3, 0.5, 0.7, 0.9):
                point = (left[0] + (right[0] - left[0]) * share, left[1] + (right[1] - left[1]) * share)
                for key, a, b, half, lvl, _link in self._grid.get((int(point[0] / cell), int(point[1] / cell)), ()):
                    if key in skip or lvl != level:
                        continue
                    if _point_segment_meters(point, a, b) < half:
                        return True
            return False
        return blocked

    def crossing(self, *exclude):
        """Функция (кромка, кромка) → True, если поперечник пересекает чужая
        лента того же уровня, идущая ПОПЕРЁК (не вдоль) — связка разворота
        или улица перекрёстка. Место между кромками там — асфальт проезда, а
        не карман поворота вдоль разделительной (тот остаётся `pocket`)."""
        skip = {id(street) for street in exclude}
        level = (exclude[0][1] & (FLAG_BRIDGE | FLAG_TUNNEL)) if exclude else 0
        cell = self.CELL_METERS / LAT_METERS

        def crossed(left, right):
            across = _heading(left, right)
            for share in (0.1, 0.3, 0.5, 0.7, 0.9):
                point = (left[0] + (right[0] - left[0]) * share, left[1] + (right[1] - left[1]) * share)
                for key, a, b, half, lvl, _link in self._grid.get((int(point[0] / cell), int(point[1] / cell)), ()):
                    if key in skip or lvl != level or a == b:
                        continue
                    if _point_segment_meters(point, a, b) >= half:
                        continue
                    off = _angle_between(_heading(a, b), across)
                    # Вдоль улицы — это поперёк поперечника (около 90°).
                    if min(off, 180 - off) < 90 - POCKET_DEGREES:
                        return True
            return False
        return crossed

    def pocket(self, *exclude):
        """Функция (кромка, кромка, курс) → True, если поперечник занят ТОЛЬКО
        безымянным съездом, идущим вдоль, — карманом поворота в разделительной."""
        skip = {id(street) for street in exclude}
        cell = self.CELL_METERS / LAT_METERS
        level = (exclude[0][1] & (FLAG_BRIDGE | FLAG_TUNNEL)) if exclude else 0

        def is_pocket(left, right, course):
            found = False
            for share in (0.1, 0.3, 0.5, 0.7, 0.9):
                point = (left[0] + (right[0] - left[0]) * share, left[1] + (right[1] - left[1]) * share)
                for key, a, b, half, lvl, link in self._grid.get((int(point[0] / cell), int(point[1] / cell)), ()):
                    if key in skip or lvl != level or a == b:
                        continue
                    if _point_segment_meters(point, a, b) >= half:
                        continue
                    off = _angle_between(_heading(a, b), course)
                    if not link or min(off, 180 - off) > POCKET_DEGREES:
                        return False
                    found = True
            return found
        return is_pocket


def _point_segment_meters(p, a, b):
    scale = math.cos(math.radians(p[1])) or 1.0
    ax, ay = (a[0] - p[0]) * scale * LAT_METERS, (a[1] - p[1]) * LAT_METERS
    bx, by = (b[0] - p[0]) * scale * LAT_METERS, (b[1] - p[1]) * LAT_METERS
    dx, dy = bx - ax, by - ay
    length = dx * dx + dy * dy
    t = 0.0 if length == 0 else max(0.0, min(1.0, -(ax * dx + ay * dy) / length))
    return math.hypot(ax + t * dx, ay + t * dy)


# Одно полотно улицы (как у Яндекса): щели и клинья между параллельными
# лентами уже двух радиусов замыкания заливаются асфальтом (surface_close).
# Окна — только там, где ленты правда сходятся ближе CLOSE_REACH_METERS, и не
# в перекрёстке: площадь узла строит свой контур с бордюром.
CLOSE_MAX_CLASS = 5
CLOSE_REACH_METERS = 4.0
CLOSE_PROBE_METERS = 4.0
CLOSE_PARALLEL_DEGREES = 35.0
CLOSE_CELL_METERS = 40.0
CLOSE_MARGIN_METERS = 8.0
CLOSE_CLUSTER_CELLS = 5
# Щель уже 2·CLOSE_ASPHALT_RADIUS_METERS заливается асфальтом; если она шире
# CLOSE_LINE_FROM_METERS, по середине идёт разделительная линией с бордюром
# (вид 15, как узкие медианы build_medians): в жизни там бордюр (владелец,
# 16.12.2026: «в середине бордюр есть»). Шире — островок по форме щели.
CLOSE_ASPHALT_RADIUS_METERS = 1.25
CLOSE_ISLAND_MIN_WIDTH_METERS = 1.5
# Разделительная уже CLOSE_BAR_MAX_METERS — ровная полоса с бордюром по
# середине щели, как у Яндекса: короткий островок в 3–4 м, переходящий в линию,
# давал на Навои у театра клин с выемкой и обрыв полосы, а у Амира Темура —
# цепочку «сосисок». Длинный ровный островок (бетонная разделительная
# Афрасиаба) остаётся островком, и линия через него не идёт. Перешеек уже
# CLOSE_BAR_NECK_METERS отрезается от островка и тоже становится полосой.
CLOSE_BAR_MAX_METERS = 4.0
# Ленты, почти касающиеся кромками, оставляли щель в сантиметры: её не
# заливает ничто, и в ней видны кромки обеих лент — жёлтые волоски по асфальту
# у карманов. Для заливки ленты сужаются на столько: касание становится щелью,
# и заливка ложится на обе кромки.
CLOSE_SHRINK_METERS = 0.3
CLOSE_BAR_NECK_METERS = 2.5
CLOSE_BAR_ISLAND_MIN_LENGTH_METERS = 40.0
CLOSE_LINE_FROM_METERS = 1.0
CLOSE_LINE_MIN_METERS = 12.0
CLOSE_LINES = True


def _closest_on_segment(p, a, b):
    scale = math.cos(math.radians(p[1])) or 1.0
    ax, ay = (b[0] - a[0]) * scale, b[1] - a[1]
    length = ax * ax + ay * ay
    if length == 0:
        return a
    share = max(0.0, min(1.0, (((p[0] - a[0]) * scale) * ax + (p[1] - a[1]) * ay) / length))
    return (a[0] + (b[0] - a[0]) * share, a[1] + (b[1] - a[1]) * share)


def build_closing(chains, junctions=(), medians=()):
    """Заливки щелей между лентами — фигуры AREA_FILLET (рисуются цветом асфальта
    над лентами и под разделительной), и островки в щелях пошире — AREA_MEDIAN.
    `medians` — уже построенные разделительные: их место не трогаем."""
    import surface_close
    streets = [street for street, _chain in chains
               if street[0] <= CLOSE_MAX_CLASS and len(street[2]) >= 2
               and not street[1] & (FLAG_TUNNEL | FLAG_BRIDGE)]
    probe_cell = 20.0 / LAT_METERS
    probe = defaultdict(set)
    segments = defaultdict(list)
    for index, street in enumerate(streets):
        for spot, _segment in _walk(street[2], 10.0) + [(street[2][-1], None)]:
            probe[(int(spot[0] / probe_cell), int(spot[1] / probe_cell))].add(index)
        for a, b in zip(street[2], street[2][1:]):
            keys = {(int(p[0] / probe_cell), int(p[1] / probe_cell)) for p, _s in _walk([a, b], 10.0)}
            keys.add((int(b[0] / probe_cell), int(b[1] / probe_cell)))
            heading = _heading(a, b)
            for key in keys:
                segments[key].append((index, a, b, heading))
    median_cell = 50.0 / LAT_METERS
    median_grid = defaultdict(list)
    for kind, _flags, ring in medians:
        if kind != AREA_MEDIAN or len(ring) < 3:
            continue
        keys = {(int(p[0] / median_cell), int(p[1] / median_cell)) for p in ring}
        for key in keys:
            median_grid[key].append(ring)
    cell = CLOSE_CELL_METERS / LAT_METERS
    wanted = set()
    out = []
    for index, one in enumerate(streets):
        half_one = one[4] / 2.0
        line, line_other = [], None
        for spot, segment in _walk(one[2], CLOSE_PROBE_METERS):
            key = (int(spot[0] / cell), int(spot[1] / cell))
            px, py = int(spot[0] / probe_cell), int(spot[1] / probe_cell)
            heading = _heading(segment[0], segment[1])
            best = None
            for dx in (-1, 0, 1):
                for dy in (-1, 0, 1):
                    for other_index, a, b, other_heading in segments.get((px + dx, py + dy), ()):
                        if other_index == index:
                            continue
                        distance = _point_segment_meters(spot, a, b)
                        edge = distance - half_one - streets[other_index][4] / 2.0
                        if not -CLOSE_SHRINK_METERS < edge <= CLOSE_REACH_METERS:
                            continue
                        turn = _angle_between(heading, other_heading)
                        if min(turn, 180 - turn) > CLOSE_PARALLEL_DEGREES:
                            continue
                        if best is None or edge < best[0]:
                            best = (edge, other_index, a, b, distance)
            at_junction = junctions and _at_junction(spot, junctions)
            if best is not None and not at_junction:
                wanted.add(key)
            # Линия разделительной — по середине залитой щели, если щель была шире
            # CLOSE_LINE_FROM_METERS: иначе два направления сливаются в одно.
            middle = None
            if (CLOSE_LINES and best is not None and not at_junction and index < best[1]
                    and CLOSE_LINE_FROM_METERS <= best[0] < CLOSE_BAR_MAX_METERS):
                edge, other_index, a, b, distance = best
                near = _closest_on_segment(spot, a, b)
                share = (half_one + edge / 2.0) / max(distance, 0.1)
                middle = (spot[0] + (near[0] - spot[0]) * share, spot[1] + (near[1] - spot[1]) * share)
            if middle is not None and (line_other in (None, best[1])):
                line.append(middle)
                line_other = best[1]
                continue
            if len(line) >= 2 and sum(meters_between(a, b) for a, b in zip(line, line[1:])) >= CLOSE_LINE_MIN_METERS:
                out.append((AREA_DIVIDER, 0, line))
            line, line_other = ([middle], best[1]) if middle is not None else ([], None)
        if len(line) >= 2 and sum(meters_between(a, b) for a, b in zip(line, line[1:])) >= CLOSE_LINE_MIN_METERS:
            out.append((AREA_DIVIDER, 0, line))
    left = set(wanted)
    while left:
        seed = left.pop()
        cluster, stack = {seed}, [seed]
        while stack:
            cx, cy = stack.pop()
            for dx in (-1, 0, 1):
                for dy in (-1, 0, 1):
                    k = (cx + dx, cy + dy)
                    if k in left and abs(k[0] - seed[0]) < CLOSE_CLUSTER_CELLS and abs(k[1] - seed[1]) < CLOSE_CLUSTER_CELLS:
                        left.remove(k)
                        cluster.add(k)
                        stack.append(k)
        out.extend(_close_cluster(cluster, cell, streets, probe, probe_cell, junctions, surface_close,
                                  median_grid, median_cell))
    islands = [ring for kind, flags, ring in out if kind == AREA_MEDIAN]
    lines = [ring for kind, flags, ring in out if kind == AREA_DIVIDER] + list(POCKET_KERBS)
    rest = [shape for shape in out if shape[0] != AREA_DIVIDER]
    return rest + [(AREA_DIVIDER, 0, line) for line in _lines_outside(lines, islands, CLOSE_LINE_MIN_METERS)]


def _close_cluster(cluster, cell, streets, probe, probe_cell, junctions, surface_close,
                   median_grid=None, median_cell=1.0):
    xs = [k[0] for k in cluster]
    ys = [k[1] for k in cluster]
    lat = (min(ys) + 0.5) * cell
    margin_lat = CLOSE_MARGIN_METERS / LAT_METERS
    margin_lon = margin_lat / (math.cos(math.radians(lat)) or 1.0)
    west, east = min(xs) * cell - margin_lon, (max(xs) + 1) * cell + margin_lon
    south, north = min(ys) * cell - margin_lat, (max(ys) + 1) * cell + margin_lat
    grid = surface_close.Grid(west, south, east, north)
    inside = set()
    for px in range(int(west / probe_cell) - 1, int(east / probe_cell) + 2):
        for py in range(int(south / probe_cell) - 1, int(north / probe_cell) + 2):
            inside |= probe.get((px, py), set())
    cells = set()
    for index in inside:
        street = streets[index]
        surface_close.rasterize_ribbon(cells, grid, street[2], street[4] / 2.0 - CLOSE_SHRINK_METERS)
    if not cells:
        return []

    def keep(ix, iy):
        point = grid.to_lonlat((ix + 0.5) * grid.cell, (iy + 0.5) * grid.cell)
        if (int(point[0] / cell), int(point[1] / cell)) not in cluster:
            return False
        return not (junctions and _at_junction(point, junctions))

    out = []
    taken = set()
    seen = set()
    for mx in range(int(west / median_cell) - 1, int(east / median_cell) + 2):
        for my in range(int(south / median_cell) - 1, int(north / median_cell) + 2):
            for ring in (median_grid or {}).get((mx, my), ()):
                if id(ring) not in seen:
                    seen.add(id(ring))
                    surface_close.rasterize_polygon(taken, grid, ring)
    # Бордюр кармана разворота — тоже занятое место: островок под ним не нужен.
    for kerb in POCKET_KERBS:
        if any(west <= p[0] <= east and south <= p[1] <= north for p in kerb):
            surface_close.rasterize_ribbon(taken, grid, kerb, POCKET_SHAPE_BAR_METERS / 2.0)
    # Под готовой разделительной асфальт щели не нужен: она и так поверх.
    small = surface_close.close(cells, grid, CLOSE_ASPHALT_RADIUS_METERS)
    for ring in surface_close.added_rings(cells | taken, small | taken, grid, keep):
        if surface_check.defect(ring, shape_checks=False) is None:
            out.append((AREA_FILLET, AREA_FLAG_CLOSED | FILLET_MAJOR | FILLET_GAP, ring))
    big = surface_close.close(cells | taken, grid, surface_close.ISLAND_RADIUS_METERS)
    base = small | taken
    island = (big - taken) - base
    thin = island - surface_close.open_(island, grid, CLOSE_BAR_NECK_METERS / 2.0)
    for ring in surface_close.added_rings(base, base | thin, grid, keep):
        if surface_check.defect(ring, shape_checks=False) is None:
            out.append((AREA_FILLET, AREA_FLAG_CLOSED | FILLET_MAJOR | FILLET_GAP, ring))
    base |= thin
    for ring in surface_close.added_rings(base, base | island, grid, keep,
                                          surface_close.ISLAND_SIMPLIFY_METERS):
        # Тонкий край (средняя ширина меньше CLOSE_ISLAND_MIN_WIDTH_METERS) —
        # не островок, а та же щель: асфальтом, иначе на карте клин-игла.
        # Короткий узкий — тоже асфальт: по нему пройдёт полоса.
        if _mean_width_meters(ring) < CLOSE_ISLAND_MIN_WIDTH_METERS or _is_bar_island(ring):
            if surface_check.defect(ring, shape_checks=False) is None:
                out.append((AREA_FILLET, AREA_FLAG_CLOSED | FILLET_MAJOR | FILLET_GAP, ring))
        elif _strip_defect(ring) is None:
            out.append((AREA_MEDIAN, AREA_FLAG_CLOSED | AREA_FLAG_STRIP, ring))
    return out


def _is_bar_island(ring):
    """Островок, который рисуется полосой: уже CLOSE_BAR_MAX_METERS и короче
    CLOSE_BAR_ISLAND_MIN_LENGTH_METERS."""
    width = _mean_width_meters(ring)
    if width >= CLOSE_BAR_MAX_METERS:
        return False
    scale = _lon_scale(ring) or 1.0
    perimeter = sum(math.hypot((b[0] - a[0]) * scale * LAT_METERS, (b[1] - a[1]) * LAT_METERS)
                    for a, b in zip(ring, ring[1:] + ring[:1]))
    return perimeter / 2.0 - width < CLOSE_BAR_ISLAND_MIN_LENGTH_METERS


def _lines_outside(lines, islands, min_meters):
    """Линии разделительной без кусков внутри островков: через островок полоса не идёт."""
    if not islands:
        return lines
    boxes = [(min(p[0] for p in r), min(p[1] for p in r), max(p[0] for p in r), max(p[1] for p in r), r)
             for r in islands]

    def covered(point):
        return any(x0 <= point[0] <= x1 and y0 <= point[1] <= y1 and _point_in_ring(point, ring)
                   for x0, y0, x1, y1, ring in boxes)

    out = []
    for line in lines:
        run = []
        for spot, _segment in _walk(line, 1.0) + [(line[-1], None)]:
            if covered(spot):
                if len(run) >= 2 and sum(meters_between(a, b) for a, b in zip(run, run[1:])) >= min_meters:
                    out.append(simplify(run, 0.2 / LAT_METERS))
                run = []
            else:
                run.append(spot)
        if len(run) >= 2 and sum(meters_between(a, b) for a, b in zip(run, run[1:])) >= min_meters:
            out.append(simplify(run, 0.2 / LAT_METERS))
    return out


def _mean_width_meters(ring):
    scale = _lon_scale(ring) or 1.0
    xy = [(p[0] * scale * LAT_METERS, p[1] * LAT_METERS) for p in ring]
    area = abs(sum(a[0] * b[1] - b[0] * a[1] for a, b in zip(xy, xy[1:] + xy[:1]))) / 2.0
    perimeter = sum(math.hypot(b[0] - a[0], b[1] - a[1]) for a, b in zip(xy, xy[1:] + xy[:1]))
    return 2.0 * area / perimeter if perimeter else 0.0


def build_medians(chains, junctions=(), colours=None):
    """Полосы земли между встречными проезжими одной улицы.

    `junctions` — узлы, через которые полоса идти НЕ ИМЕЕТ ПРАВА. На
    перекрёстке встречная проезжая никуда не девается и держится на том же
    расстоянии, поэтому по одному расстоянию полоса продолжается прямо через
    узел и закрашивает асфальт тёмным. На карте это чёрная клякса поперёк
    перекрёстка — ровно то, от чего мы уходили, убирая швы.

    Только там, где они ЕСТЬ: обе ленты односторонние, у обеих одно имя, идут
    навстречу и держатся друг от друга на расстоянии проспекта. Ни одного
    островка там, где его нет в жизни.
    """
    named = [street for street, _chain in chains
             if street[3] and street[1] & FLAG_ONEWAY and len(street[2]) >= 2]
    by_name = {}
    for street in named:
        by_name.setdefault((street[0], street[3]), []).append(street)

    roads_index = RoadIndex(street for street, _chain in chains if street[0] <= SURFACE_MAX_CLASS)
    out = []
    for key in sorted(by_name):
        group = by_name[key]
        for first in range(len(group)):
            for second in range(first + 1, len(group)):
                one, other = group[first], group[second]
                # Дешёвая отсечка по рамкам ДО всего остального.
                #
                # Пар внутри группы квадратично много — у «Abdulla Qodiriy»
                # 38 лент, то есть 703 пары, — а по стране группы крупнее.
                # Сравнение четырёх чисел отсекает почти все, и до дорогого
                # обхода доходят только соседи.
                if not _near_boxes(one[2], other[2], MEDIAN_MAX_METERS):
                    continue
                if not _opposite(one[2], other[2]):
                    continue
                # Пара — только на одном уровне: лента эстакады над наземной
                # не делит с ней разделительную (Фурката, 05.10.2026).
                if (one[1] ^ other[1]) & (FLAG_BRIDGE | FLAG_TUNNEL):
                    continue
                # Тоннель — под землёй и нарисован полупрозрачной полосой;
                # его разделительная ложилась поверх НАЗЕМНОГО перекрёстка
                # (Навои × Фурката, 07.10.2026: серая линия через узел).
                if one[1] & FLAG_TUNNEL:
                    continue
                fills, dividers = [], []
                blocked = roads_index.blocker(one, other)
                crossing = roads_index.crossing(one, other)
                for strip in _median_strips(one, other, junctions, fills, dividers, blocked, crossing):
                    out.append((AREA_MEDIAN, AREA_FLAG_CLOSED | AREA_FLAG_STRIP, strip))
                for line in dividers:
                    out.append((AREA_DIVIDER, 0, line))
                for line in pocket_dividers(one, other, junctions, roads_index.pocket(one, other)):
                    out.append((AREA_DIVIDER, 0, line))
                # Промежуток между лентами внутри узла — асфальт перекрёстка.
                for fill in fills:
                    # Перемычка между лентами одной улицы — её цвета; между
                    # съездами или лентами разных классов — нейтральная.
                    same = (colour_group(one[0]) == colour_group(other[0])
                            and not (one[1] | other[1]) & FLAG_LINK)
                    code = min(one[0], other[0]) if same else None
                    if colours is not None and code is not None:
                        found, at_junction = colours.near(_centroid(fill))
                        if found:
                            code = at_junction
                    out.append((AREA_JUNCTION, with_junction_class(AREA_FLAG_CLOSED | AREA_FLAG_STRIP, code),
                                fill))
    return out


# Карман левого поворота в разделительной: в OSM — безымянный съезд вдоль
# проспекта, и асфальт кармана занимает место полосы. Разделительная там у
# образца есть — тонкая бетонная полоса у кромки встречного направления;
# у нас было пусто на 250 м (Навои к востоку от Фурката, 06.10.2026).
POCKET_DEGREES = 25.0
POCKET_STEP_METERS = 5.0
POCKET_MIN_RUN_METERS = 20.0
POCKET_OFFSET_METERS = 0.8       # полоса — на столько от кромки встречной ленты
POCKET_SMOOTH = 7
# Разрыв короче этого между кусками одного бруска кармана — заполняется: у
# перехода и там, где съезд разворота клином отходит от проезжей, брусок
# рвался на 20 м, а у Яндекса он идёт сплошь.
POCKET_BRIDGE_METERS = 35.0


def pocket_dividers(one, other, junctions, is_pocket):
    """Тонкие разделительные вдоль карманов: [[точка, …]] для AREA_DIVIDER."""
    runs, current = [], []
    for spot, segment in _walk(one[2], POCKET_STEP_METERS):
        near, gap, _along = _nearest_along(spot, other[2])
        ok = near is not None and MEDIAN_MIN_METERS <= gap <= MEDIAN_MAX_METERS
        if ok and _at_junction(spot, junctions):
            ok = False
        if ok:
            course = _heading(segment[0], segment[1])
            if not is_pocket(spot, near, course):
                ok = False
        if ok:
            # Точка у кромки встречной ленты: от её оси к нашей на полширины + запас.
            share = (other[4] / 2.0 + POCKET_OFFSET_METERS) / max(gap, 0.1)
            current.append((near[0] + (spot[0] - near[0]) * share, near[1] + (spot[1] - near[1]) * share))
            continue
        if len(current) >= 2:
            runs.append(current)
        current = []
    if len(current) >= 2:
        runs.append(current)
    bridged = []
    for run in runs:
        # Через перекрёсток брусок не тянется: там разрыв настоящий.
        if (bridged and meters_between(bridged[-1][-1], run[0]) <= POCKET_BRIDGE_METERS
                and not any(_at_junction(spot, junctions)
                            for spot, _segment in _walk([bridged[-1][-1], run[0]], POCKET_STEP_METERS))):
            bridged[-1] = bridged[-1] + run
        else:
            bridged.append(run)
    runs = bridged
    out = []
    for run in runs:
        if sum(meters_between(a, b) for a, b in zip(run, run[1:])) < POCKET_MIN_RUN_METERS:
            continue
        # Ось встречной ленты в OSM дрожит на метр — полоса шла волной.
        # Скользящее среднее по POCKET_SMOOTH точкам, концы на месте.
        k = POCKET_SMOOTH // 2
        smooth = [run[0]] + [
            (sum(p[0] for p in run[max(0, i - k):i + k + 1]) / len(run[max(0, i - k):i + k + 1]),
             sum(p[1] for p in run[max(0, i - k):i + k + 1]) / len(run[max(0, i - k):i + k + 1]))
            for i in range(1, len(run) - 1)] + [run[-1]]
        out.append(simplify(smooth, 0.3 / LAT_METERS))
    return out


def _nearest_along(point, line):
    """Ближайшая точка ломаной, расстояние до неё и путь вдоль ломаной до неё
    (в метрах от начала) — по пути проверяется, что проекция не пятится."""
    best, gap, along = None, float("inf"), 0.0
    travelled = 0.0
    for index in range(1, len(line)):
        before, after = line[index - 1], line[index]
        piece = meters_between(before, after)
        scale = math.cos(math.radians(point[1]))
        ax = (after[0] - before[0]) * scale
        ay = after[1] - before[1]
        length = ax * ax + ay * ay
        if length == 0:
            continue
        share = (((point[0] - before[0]) * scale) * ax
                 + (point[1] - before[1]) * ay) / length
        share = max(0.0, min(1.0, share))
        spot = (before[0] + (after[0] - before[0]) * share,
                before[1] + (after[1] - before[1]) * share)
        here = meters_between(point, spot)
        if here < gap:
            best, gap, along = spot, here, travelled + piece * share
        travelled += piece
    return best, gap, along


def _median_strip(one, other, junctions=()):
    """Первая полоса между встречными (для старых вызовов и тестов)."""
    strips = _median_strips(one, other, junctions)
    return strips[0] if strips else []


def _median_strips(one, other, junctions=(), fills=None, dividers=None, blocked=None, crossing=None):
    """Многоугольники между внутренними кромками двух встречных проезжих.

    Три условия продолжения, кроме расстояния: не перекрёсток; проекция на
    встречную идёт в ту же сторону, что и шла; ширина не прыгает. Нарушение
    любого — конец текущей полосы, и за разрывом начинается следующая: раньше
    первый же перекрёсток обрывал разделительную на всю оставшуюся длину
    проспекта (Мукими у «Новзы», 28.09.2026 — за узлом её не было вовсе).
    Каждая полоса проходит surface_check: кривая на карту не едет.

    `fills` — если передан список, в него уходит промежуток между теми же
    кромками ВНУТРИ узла. Там в жизни проезжая часть пересекающей улицы, а у
    нас был белый клин фона между лентами от перехода до центра перекрёстка;
    его заливают асфальтом (вид узла).

    `crossing` — функция (кромка, кромка): поперечник пересекает дорога,
    идущая поперёк, — связка разворота. Разрыв полосы там тоже заливается:
    связка наискосок (Нурафшон, 18.10.2026) не попадала узлами на обе кромки
    сразу, и между носами разделительной оставалась щель фона.
    """
    strips = []

    def edges_at(distance):
        spot = _point_along(one[2], distance)
        near, gap, _along = _nearest_along(spot, other[2])
        if near is None or not (MEDIAN_MIN_METERS <= gap <= MEDIAN_MAX_METERS):
            return None
        return edges_for(spot, near)
    half_one = one[4] / 2.0 / LAT_METERS
    half_two = other[4] / 2.0 / LAT_METERS

    def edges_for(spot, near):
        scale = _lon_scale([spot]) or 1.0
        toward = _unit((near[0] - spot[0]) * scale, near[1] - spot[1])
        if toward == (0.0, 0.0):
            return None
        return (_shift(spot, toward, half_one, scale),
                _shift(near, (-toward[0], -toward[1]), half_two, scale))

    def probe(distance):
        """(годна ли, кромки) в точке `distance` метров вдоль `one`."""
        spot = _point_along(one[2], distance)
        near, gap, _along = _nearest_along(spot, other[2])
        if near is None or not (MEDIAN_MIN_METERS <= gap <= MEDIAN_MAX_METERS):
            return False, None
        edges = edges_for(spot, near)
        inside = _at_junction(spot, junctions) and _at_junction(near, junctions)
        if edges and blocked is not None and blocked(edges[0], edges[1]):
            return False, None
        return not inside, edges

    def boundary(good, bad):
        """Последние годные кромки между годной и негодной точкой (пополам).

        Шаг полосы — 25 м, и без уточнения она кончалась на последнем
        «хорошем» шаге: за 10–30 м до перехода оставался белый клин фона.
        """
        found = None
        for _ in range(MEDIAN_REFINE_STEPS):
            middle = (good + bad) / 2.0
            ok, edges = probe(middle)
            if ok and edges:
                good, found = middle, edges
            else:
                bad = middle
        return found

    def to_axes(row):
        """Кромки поперечника → оси лент: заливка разрыва — от оси до оси.

        Лента у разворота бывает уже ширины своей улицы (карман кончился:
        12 м → 9,6 м у Нурафшон, 18.10.2026), и заливка от кромки широкой
        ленты оставляла клин фона до кромки узкой. От оси до оси ленты сами
        ложатся поверх, нос разделительной — выше заливки."""
        left, right, refined = row
        scale = _lon_scale([left]) or 1.0
        toward = _unit((right[0] - left[0]) * scale, right[1] - left[1])
        if toward == (0.0, 0.0):
            return row
        return (_shift(left, (-toward[0], -toward[1]), half_one, scale),
                _shift(right, toward, half_two, scale), refined)

    def straighten(row, ref):
        """Торец, легший наискосок, — параллельно соседнему поперечнику.

        Уточнённый конец ищет ближайшую точку встречной ленты, и у разворота
        она уезжает за изгиб: торец ложился на 15 м вдоль, нос выходил
        плоским со ступенькой (Нурафшон, 18.10.2026). Левая точка остаётся,
        правая — со сдвигом соседнего поперечника."""
        if row is None or ref is None:
            return row
        left, right = row[0], row[1]
        scale = _lon_scale([left]) or 1.0
        here = math.degrees(math.atan2(right[1] - left[1], (right[0] - left[0]) * scale))
        there = math.degrees(math.atan2(ref[1][1] - ref[0][1], (ref[1][0] - ref[0][0]) * scale))
        if _angle_between(here, there) <= MEDIAN_ROW_SKEW_DEGREES:
            return row
        return (left, (left[0] + ref[1][0] - ref[0][0], left[1] + ref[1][1] - ref[0][1])) + tuple(row[2:])

    def emit_fill(rows):
        if fills is not None:
            emit([to_axes(row) for row in rows], fills, _strip_defect)

    def widened_strips(rows, gaps, sink, check):
        """Полосы там, где зазор раздаётся шире линии; ряды с краёв — общие
        с линией. Линия остаётся целой под ними (стиль рисует полосу поверх
        линии): разрезанная на куски, она меняла вес тайлов вдоль всей трассы,
        и ворота публикации видели «похудевший» тайл."""
        n = len(rows)
        start = 0
        while start < n:
            wide = gaps[start] >= MEDIAN_LINE_BELOW_METERS
            end = start
            while end + 1 < n and (gaps[end + 1] >= MEDIAN_LINE_BELOW_METERS) == wide:
                end += 1
            if wide and max(gaps[start:end + 1]) >= MEDIAN_SPLIT_WIDE_METERS:
                emit(rows[max(0, start - 1):min(n - 1, end + 1) + 1], sink, check, noses=True, whole=False)
            start = end + 1

    def emit(rows, sink, check, noses=False, whole=True):
        """rows — [(левая, правая, уточнённая?)]; сначала с уточнёнными концами
        и скруглёнными носами, а если такая фигура бракуется — проще, вплоть
        до той, что была до уточнения.

        Разделительная (noses) уже MEDIAN_LINE_BELOW_METERS — не полоса, а
        двойная линия по середине: полосу в метр-полтора на изгибе
        выворачивало, ворота её бросали, и между встречными лентами не
        оставалось ничего. Тем же путём уходит полоса, не прошедшая ворота."""
        if noses:
            # Хвост клина, где кромки сходятся почти в точку, рисовался одними
            # бордюрами — жёлтая нить по асфальту (Зарканар, 05.10.2026).
            while len(rows) >= 2 and meters_between(rows[0][0], rows[0][1]) < MEDIAN_EDGE_MIN_METERS:
                rows = rows[1:]
            while len(rows) >= 2 and meters_between(rows[-1][0], rows[-1][1]) < MEDIAN_EDGE_MIN_METERS:
                rows = rows[:-1]
        if noses and dividers is not None and whole and len(rows) >= 2:
            gaps = [meters_between(r[0], r[1]) for r in rows]
            if sum(gaps) / len(gaps) < MEDIAN_LINE_BELOW_METERS:
                # Узкая в среднем, но где-то (обычно у узла) раздаётся шире
                # линии: там — полоса, остальное — линия. Целиком линией
                # раздавшийся конец оставался щелью фона по бокам линии и за
                # её носом (Муминова у Дормона, кромки врозь на 3–6 м, 32C).
                # Мост — нет: полоса между настилами легла бы на землю под ним.
                dividers.append([((r[0][0] + r[1][0]) / 2, (r[0][1] + r[1][1]) / 2) for r in rows])
                if any(g >= MEDIAN_SPLIT_WIDE_METERS for g in gaps) and not one[1] & FLAG_BRIDGE:
                    widened_strips(rows, gaps, sink, check)
                return
        for keep_refined, with_noses in ((True, noses), (True, False), (False, False)):
            kept = [r for r in rows if keep_refined or not r[2]]
            if len(kept) < 2:
                continue
            left = [r[0] for r in kept]
            right = [r[1] for r in kept]
            if with_noses:
                ring = (left + _nose(left[-1], right[-1], left[-2], right[-2])
                        + list(reversed(right)) + _nose(right[0], left[0], right[1], left[1]))
            else:
                ring = left + list(reversed(right))
            if check(ring) is None:
                sink.append(ring)
                return
        # Полоса поверх линии (whole=False) ворот не прошла — линия под ней уже есть.
        if noses and dividers is not None and whole and len(rows) >= 2:
            dividers.append([((r[0][0] + r[1][0]) / 2, (r[0][1] + r[1][1]) / 2) for r in rows])

    rows, fill_rows = [], []
    direction = 0
    previous_along = previous_gap = None
    previous_distance, previous_good = None, False
    for index, (spot, _segment) in enumerate(_walk(one[2], MEDIAN_STEP_METERS)):
        distance = index * MEDIAN_STEP_METERS
        near, gap, along = _nearest_along(spot, other[2])
        in_range = near is not None and MEDIAN_MIN_METERS <= gap <= MEDIAN_MAX_METERS
        # Разделительную рвёт только дорога, соединяющая ОБЕ проезжие, —
        # перекрёсток или разворот: у него узлы с обеих сторон. Съезд или
        # выезд со двора справа даёт узел на одной ленте и полосу не пересекает;
        # раньше каждый такой узел обрывал её (Мукими у «Новзы»: шесть кусков
        # вместо одной полосы и белая щель между лентами).
        at_node = in_range and _at_junction(spot, junctions) and _at_junction(near, junctions)
        jumped = False
        if in_range and not at_node and previous_along is not None:
            step = along - previous_along
            if direction == 0 and abs(step) > MEDIAN_BACKTRACK_METERS:
                direction = 1 if step > 0 else -1
            if direction and step * direction < -MEDIAN_BACKTRACK_METERS:
                jumped = True
            elif abs(gap - previous_gap) > MEDIAN_MAX_GAP_JUMP_METERS:
                jumped = True
        good = in_range and not at_node and not jumped
        edges = edges_for(spot, near) if in_range else None
        # Между кромками проходит ДРУГАЯ дорога (пандус эстакады, средняя
        # лента) — здесь не разделительная: полоса легла бы на полосы движения.
        crossed = False
        if good and edges and blocked is not None and blocked(edges[0], edges[1]):
            crossed = crossing is not None and crossing(edges[0], edges[1])
            good = False
            if not crossed:
                edges = None
        # Разрыв, где между кромками в жизни асфальт: узел или связка поперёк.
        opening = at_node or crossed
        if not good:
            # Разрыв — конец полосы: проспект расходится или идёт узел.
            # У узла и у расхождения конец уточняется до метра; у прыжка
            # проекции — нет: там между шагами неизвестно, что годно.
            if previous_good and rows and not jumped:
                refined = straighten(boundary(previous_distance, distance), rows[-1])
                if refined:
                    rows.append((refined[0], refined[1], True))
                    if opening:
                        fill_rows.append((refined[0], refined[1], True))
            emit(rows, strips, _strip_defect, noses=True)
            rows = []
            direction = 0
            previous_along = previous_gap = None
            if opening and edges:
                fill_rows.append((edges[0], edges[1], False))
            else:
                emit_fill(fill_rows)
                fill_rows = []
            previous_distance, previous_good = distance, False
            continue
        previous_along, previous_gap = along, gap
        if edges is None:
            continue
        if not rows and previous_distance is not None and not previous_good:
            # Начало после разрыва — тоже с точностью до метра.
            refined = straighten(boundary(distance, previous_distance), edges)
            if refined:
                rows.append((refined[0], refined[1], True))
                if fill_rows:
                    fill_rows.append((refined[0], refined[1], True))
        if fill_rows:
            emit_fill(fill_rows)
        fill_rows = []
        # Проезд через разделительную (перемычка в 15 м) целиком умещается
        # между шагами в 25 м, и его никто не видел — полоса шла через
        # перекрёсток Каратош × Бешёгоч (05.10.2026). Между двумя годными
        # шагами просматриваем каждые MEDIAN_SCAN_METERS; нашёлся проезд —
        # полоса закрывается перед ним и начинается после него.
        if rows and previous_good and blocked is not None:
            probe_at = previous_distance + MEDIAN_SCAN_METERS
            first_bad = last_bad = None
            while probe_at < distance - 0.5:
                ok, _e = probe(probe_at)
                if not ok:
                    first_bad = probe_at if first_bad is None else first_bad
                    last_bad = probe_at
                probe_at += MEDIAN_SCAN_METERS
            if first_bad is not None:
                closed = straighten(boundary(previous_distance, first_bad), rows[-1])
                if closed:
                    rows.append((closed[0], closed[1], True))
                emit(rows, strips, _strip_defect, noses=True)
                rows = []
                refined = straighten(boundary(distance, last_bad), edges)
                if refined:
                    rows.append((refined[0], refined[1], True))
                # Проезд поперёк (разворот) — разрыв между носами асфальтом.
                cut = edges_at(first_bad)
                if (fills is not None and crossing is not None and closed and refined
                        and cut and crossing(cut[0], cut[1])):
                    emit_fill([(closed[0], closed[1], True), (refined[0], refined[1], True)])
        rows.append((edges[0], edges[1], False))
        previous_distance, previous_good = distance, True
    emit(rows, strips, _strip_defect, noses=True)
    return strips


# Шаг поиска проезда между шагами разделительной.
MEDIAN_SCAN_METERS = 5.0


# Нос разделительной — полукруг наружу от торца, как у Яндекса: плоский торец
# у перехода читался обрубком. Глубина — половина ширины полосы, но не больше
# MEDIAN_NOSE_MAX_METERS: у широкого газона нос — пологая дуга, а не купол.
MEDIAN_NOSE_MAX_METERS = 3.0
MEDIAN_NOSE_STEPS = 6
# Между точками носа не ближе этого: мельче квантование тайла даёт лесенку.
MEDIAN_NOSE_SPACING_METERS = 1.8


def _nose(a, b, a_prev, b_prev):
    """Точки дуги между торцевыми вершинами a → b, выпуклой наружу.

    Направление «наружу» — от предыдущего поперечника к торцу. Концы дуги
    (сами a и b) не возвращаются: они уже есть в кольце.
    """
    scale = _lon_scale([a]) or 1.0
    to_m = lambda p, o: ((p[0] - o[0]) * scale * LAT_METERS, (p[1] - o[1]) * LAT_METERS)
    centre = ((a[0] + b[0]) / 2.0, (a[1] + b[1]) / 2.0)
    before = ((a_prev[0] + b_prev[0]) / 2.0, (a_prev[1] + b_prev[1]) / 2.0)
    ox, oy = to_m(centre, before)
    length = math.hypot(ox, oy)
    ax, ay = to_m(a, centre)
    half = math.hypot(ax, ay)
    if length == 0 or half == 0:
        return []
    ox, oy = ox / length, oy / length
    depth = min(half, MEDIAN_NOSE_MAX_METERS)
    ux, uy = ax / half, ay / half
    # Точек — по длине дуги: на узкой бетонной полосе (2,5 м) полукруг из
    # MEDIAN_NOSE_STEPS точек квантование тайла (≈1 м) складывало лесенкой
    # со ступенькой у носа (Нурафшон у разворота, 18.10.2026).
    arc = math.pi * (half + depth) / 2
    steps = max(2, min(MEDIAN_NOSE_STEPS, int(arc / MEDIAN_NOSE_SPACING_METERS)))
    points = []
    for step in range(1, steps):
        angle = math.pi * step / steps
        x = ux * half * math.cos(angle) + ox * depth * math.sin(angle)
        y = uy * half * math.cos(angle) + oy * depth * math.sin(angle)
        points.append((centre[0] + x / (scale * LAT_METERS), centre[1] + y / LAT_METERS))
    return points


def _strip_defect(ring):
    """Та же проверка, что у ворот тайлов для полосы между лентами."""
    return surface_check.defect_of_kind(AREA_MEDIAN, ring, AREA_FLAG_STRIP)


# Уточнение конца разделительной делением пополам: шаг 25 м / 2⁵ < 1 м.
MEDIAN_REFINE_STEPS = 5


def _point_along(points, distance):
    """Точка ломаной в `distance` метрах от начала (за концом — конец)."""
    travelled = 0.0
    for before, after in zip(points, points[1:]):
        piece = meters_between(before, after)
        if piece > 0 and travelled + piece >= distance:
            share = (distance - travelled) / piece
            return (before[0] + (after[0] - before[0]) * share,
                    before[1] + (after[1] - before[1]) * share)
        travelled += piece
    return points[-1]


# Клетка поиска перекрёстка. Больше любого радиуса узла: половина самой
# широкой дороги страны (56 м) плюс запас — это 32 метра, и шестьдесят четыре
# с проверкой соседних клеток накрывают их с двойным запасом.
JUNCTION_CELL_METERS = 64.0


def junction_index(spots):
    """Узлы, разложенные по клеткам. Тот же приём, что спас склейку.

    Проверка «стоим ли в перекрёстке» шла ЛИНЕЙНО по всем узлам страны, и
    звалась она на каждый двадцатипятиметровый шаг каждой разделительной
    полосы. Замерено профайлером на живой сборке: процесс просидел в
    `_at_junction` четыре часа сорок шесть минут при ста процентах ЦП и НУЛЕ
    записей на диск — арифметика сходится, узлов сотни тысяч, шагов десятки
    тысяч, произведение — десятки миллиардов расстояний.
    """
    cell = JUNCTION_CELL_METERS / LAT_METERS
    index = defaultdict(list)
    for node, radius in spots:
        index[(int(node[0] / cell), int(node[1] / cell))].append((node, radius))
    return index


def _at_junction(point, junctions):
    """Стоим ли мы в перекрёстке. Радиус — по самой широкой из его дорог.

    Принимает и разложенный по клеткам индекс, и простой список: вызовы из
    тестов и старого кода обязаны продолжать работать, а список из десятка
    узлов перебрать дешевле, чем разложить.
    """
    if isinstance(junctions, dict):
        cell = JUNCTION_CELL_METERS / LAT_METERS
        x, y = int(point[0] / cell), int(point[1] / cell)
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                for node, radius in junctions.get((x + dx, y + dy), ()):
                    if meters_between(point, node) <= radius:
                        return True
        return False
    for node, radius in junctions:
        if meters_between(point, node) <= radius:
            return True
    return False


# Во сколько радиусов узла (половина самой широкой дороги + 4 м) лежит
# «середина перекрёстка»: островок с центром ближе — это асфальт между лентами.
JUNCTION_CORE_REACH = 1.5


def _centroid(ring):
    return (sum(p[0] for p in ring) / len(ring), sum(p[1] for p in ring) / len(ring))


def junction_spots(arms):
    """Узлы с их радиусами: где полоса обязана прерваться."""
    out = []
    for key in sorted(arms):
        legs = arms[key]
        if len(legs) < MIN_JUNCTION_ARMS:
            continue
        widest = max(leg[2] for leg in legs)
        # Половина самой широкой плюс запас: полоса должна кончиться ДО
        # кромки перекрёстка, а не на ней.
        out.append((legs[0][0], widest / 2.0 + 4.0))
    return out


# Разрыв разделительной у РАЗВОРОТА — по ширине самой связки, а не по самой
# широкой из сходящихся дорог. Узел разворота на Мукими (28.09.2026): сходятся
# две ленты проспекта по 17,5 м и связка в 7 м, и радиус «по самой широкой»
# рвал разделительную на 12,75 м в каждую сторону — проём в 25 м там, где в
# жизни метров десять.
#
# Разворот распознаётся строго, а не по числу плеч: первая попытка («узел из
# трёх плеч — узкий радиус») задела узлы на подходах к большому перекрёстку,
# где лента расходится на повороты, и пустила полосу в середину узла
# (зелёная клякса). Связка — короткая лента, оба конца которой лежат на лентах
# ОДНОЙ улицы (имя одно и то же, у связки оно пустое или то же), по три плеча
# в каждом конце. Всем остальным узлам — прежний радиус junction_spots.
MEDIAN_CROSSOVER_MAX_METERS = 60.0
MEDIAN_STOP_MARGIN_METERS = 3.0


# У узла с контуром (по устьям или объединением) разделительная доходит до
# самого узла: build_mvt режет её по площади узла и по переходу. С прежним
# радиусом она кончалась, не дойдя до кромки площади, и между её носом и
# узлом оставалась светлая щель (Дурмон йули × Зиёлилар, 29.A).
MEDIAN_OUTLINED_STOP_METERS = 2.0


def median_stops(arms, chains=(), outlined=None):
    """Узлы с радиусом, в котором разделительная обязана прерваться."""
    names = defaultdict(set)
    for street, chain in chains:
        for piece in chain:
            for end in (piece[2][0], piece[2][-1]):
                names[_node_key(end)].add(street[3] or "")
    # Разрыв — только где сходятся две РАЗНЫЕ улицы. Безымянный двор или
    # проезд, примкнувший к одному направлению, разделительную не рвёт: на
    # Навои она шла кусками через каждые 50–100 м, а в жизни и у Яндекса —
    # сплошная до перекрёстка (06.10.2026). Развороты ищутся ниже отдельно.
    spots = {}
    for node, radius in junction_spots(arms):
        key = _node_key(node)
        if not chains or len(names[key] - {""}) >= 2:
            if outlined is not None and key in outlined:
                radius = MEDIAN_OUTLINED_STOP_METERS
            spots[key] = (node, radius)
    for street, chain in chains:
        points = street[2]
        if len(points) < 2 or street[0] > SURFACE_MAX_CLASS:
            continue
        length = sum(meters_between(a, b) for a, b in zip(points, points[1:]))
        if length > MEDIAN_CROSSOVER_MAX_METERS:
            continue
        ends = [_node_key(points[0]), _node_key(points[-1])]
        if ends[0] == ends[1] or any(len(arms.get(k, ())) != 3 for k in ends):
            continue
        own = street[3] or ""
        sides = [names[k] - {own, ""} for k in ends]
        if own:
            # Связка с именем — разворот, только если имя то же, что у улицы.
            sides = [names[k] - {""} for k in ends]
        if len(sides[0]) != 1 or sides[0] != sides[1] or own not in ("", *sides[0]):
            continue
        # Связка шире самой улицы — это не разворот, а часть перекрёстка.
        radius = street[4] / 2.0 + MEDIAN_STOP_MARGIN_METERS
        for key, point in zip(ends, (points[0], points[-1])):
            if key not in spots or radius < spots[key][1]:
                spots[key] = (spots[key][0] if key in spots else point, radius)
    # Разрывы, нарисованные рукой (u_turn): разделительная в них прерывается,
    # и промежуток между лентами заливается асфальтом, как у разрывов из OSM.
    return [spots[key] for key in sorted(spots)] + list(HAND_GAPS)


def _nearest_with_gap(point, line):
    """Ближайшая точка ломаной И расстояние до неё в метрах.

    Имя не `_nearest_on`: такая функция в файле уже есть и отдаёт только
    точку. Второе определение молча перекрыло первое, и сведение раздельных
    проезжих начало получать кортеж вместо координаты — пятнадцать тестов
    упали разом, ни один из них не про разделительные.
    """
    best, gap = None, float("inf")
    for index in range(1, len(line)):
        before, after = line[index - 1], line[index]
        scale = math.cos(math.radians(point[1]))
        ax = (after[0] - before[0]) * scale
        ay = after[1] - before[1]
        length = ax * ax + ay * ay
        if length == 0:
            continue
        share = (((point[0] - before[0]) * scale) * ax
                 + (point[1] - before[1]) * ay) / length
        share = max(0.0, min(1.0, share))
        spot = (before[0] + (after[0] - before[0]) * share,
                before[1] + (after[1] - before[1]) * share)
        here = meters_between(point, spot)
        if here < gap:
            best, gap = spot, here
    return best, gap


def build_road_surface(roads):
    """Весь слой поверхности: полотно улиц, перекрёстки, скругления.

    Осевые остаются нетронутыми — по ним работает магнит, привязка правок и
    конструктор. Это ДОПОЛНИТЕЛЬНЫЙ слой для картинки, а не замена сети.
    Порядок и правила — те же, что у stream_surface.
    """
    chains = street_chains(roads)
    arms = junction_arms(chains)
    mark_big_rings(chains, arms)
    outlined = set()
    colours = JunctionColours()
    junctions = list(iter_junctions(arms, outlined, colours))
    flares = list(iter_flares(arms)) if FLARES_ENABLED else []
    traced = carriageway.Index(CARRIAGEWAYS) if CARRIAGEWAYS else None
    junctions = list(_untraced(junctions, traced))
    medians = list(_untraced(build_medians(chains, median_stops(arms, chains, outlined), colours), traced))
    return (list(iter_surface(street for street, _chain in chains))
            + junctions + flares + list(iter_fillets(arms, outlined))
            + medians
            + list(_untraced(build_closing(chains, junction_index(median_stops(arms, chains, outlined)),
                                           medians), traced))
            + list(_untraced(build_islands(roads), traced)))


def write_tiles(roads, target_dir, degrees=TILE_DEGREES_V2, areas=(), points=(),
                far_points=(), far=None, addresses=None, houses=None,
                surface=True, places=(), islands=(), venues=None,
                streets=None, country=None, hires_surface_path=None,
                explicit_widths=None):
    """Разложить дороги по тайлам и собрать индексы v1 и v2.

    Дорога, задевшая несколько тайлов, попадает в каждый целиком: дубль на
    границе дешевле, чем склейка на клиенте.

    Пишем ОБА формата. Клиент отбрасывает индекс чужой версии обеими точками
    загрузки, то есть выкатить только v2 значило бы оставить все установленные
    сборки без дорог совсем. v1 убирается, когда в проде не останется старых.
    """
    os.makedirs(target_dir, exist_ok=True)
    if far is None:
        far = build_far(roads)

    def encoded(items, min_numbers=2):
        """Запись тайла: код, биты, дельты — и имя четвёртым, если оно есть.

        `min_numbers` — сколько чисел нужно записи: линии — две точки (4),
        точки (светофоры, места) — одна (2).

        Четвёртый элемент необязателен намеренно: имя есть у одной дороги из
        семи, и писать пустую строку каждой остальной значило бы платить за
        неё местом у всех.
        """
        out = []
        for item in sorted(items, key=sort_key):
            flat = encode(item[2])
            # Дорога-огрызок короче метра: после квантования нулевые дельты
            # ушли, и осталась одна точка. Нарисовать нечего, а клиенты до
            # 20.10 отбрасывали из-за такой записи ВЕСЬ тайл (3 658 улиц
            # центра Ташкента терялись из-за пяти огрызков).
            if len(flat) < min_numbers:
                continue
            entry = [item[0], item[1], flat]
            if len(item) > 3 and item[3]:
                entry.append(item[3])
            out.append(entry)
        return out

    def tile(items, step, clip=False):
        by_key = defaultdict(list)
        for road in items:
            for key in tile_keys_of(road[2], step):
                by_key[key].append(road)
        if not clip:
            return by_key
        # Крупную местность режем ПО ТАЙЛУ, а не возим целиком.
        #
        # Правило «дубль на границе дешевле склейки» верно для улицы с
        # десятком вершин и неверно для озера с двенадцатью тысячами: замерено
        # на боевом экстракте — 2,4 миллиона копий вершин у крупных колец, из
        # них 1,3 миллиона у одного Хайдаркуля.
        #
        # Запас в пол-тайла: объект, обрезанный ровно по краю, на клиенте
        # обнажает шов, а лишние полкилометра ничего не стоят.
        margin = step / 2
        for key, rows in by_key.items():
            box = tile_box_of(key, step)
            cut = []
            for row in rows:
                if len(row[2]) < BIG_AREA_POINTS:
                    cut.append(row)
                    continue
                closed = bool(row[1] & AREA_FLAG_CLOSED)
                if closed:
                    ring = clip_ring(row[2], box, margin)
                    if len(ring) >= 4:
                        cut.append((row[0], row[1], ring) + tuple(row[3:]))
                else:
                    for piece in clip_line(row[2], box, margin):
                        cut.append((row[0], row[1], piece) + tuple(row[3:]))
            by_key[key] = cut
        return by_key

    # --- Старый формат: та же сетка 0.5°, один файл, всё вместе.
    # Клиент отбрасывает индекс чужой версии обеими точками загрузки, то есть
    # выкатить только v2 значило бы оставить все установленные сборки без
    # дорог совсем. Убирается, когда в проде не останется старых.
    index_v1 = {}
    for key, items in sorted(tile(roads, TILE_DEGREES).items()):
        blob = json.dumps({"version": 1, "roads": encoded(items, 4)},
                          separators=(",", ":")).encode()
        with open(os.path.join(target_dir, f"tile_{key}.json"), "wb") as handle:
            handle.write(blob)
        index_v1[key] = {"sha256": hashlib.sha256(blob).hexdigest(),
                         "bytes": len(blob)}

    # --- Слои местности: вода, зелень, рельсы. Каждый своим файлом.
    area_sets = {SET_WATER: [], SET_GREEN: [], SET_RAIL: [], SET_BLOCKS: [],
                 SET_SIDEWALK: [], SET_HOUSES: []}
    by_code = {AREA_WATER: SET_WATER, AREA_GREEN: SET_GREEN,
               AREA_RAIL: SET_RAIL, AREA_BLOCK: SET_BLOCKS,
               AREA_SIDEWALK: SET_SIDEWALK, AREA_HOUSE: SET_HOUSES}
    by_code[AREA_MEDIAN] = SET_SURFACE
    for kind, flags, shape in areas:
        if kind in (carriageway.AREA_CARRIAGEWAY, AREA_KERB):
            continue        # только в MVT: JSON-тайлы их не знают
        area_sets[by_code[kind]].append((kind, flags, shape))
    # Кварталы считаются из САМОЙ сети, а не приходят из OSM.
    area_sets[SET_BLOCKS].extend(build_blocks(roads))
    # Поверхность считается ЗДЕСЬ, раз в неделю, а не в браузере на каждый
    # кадр. Клиенту остаётся залить присланные многоугольники.


    # --- Новый формат: мелкая сетка, файлы по наборам.
    # Ключ индекса — СОСТАВНОЙ: «тайл_набор». Не вложенный словарь, и это
    # ради клиента: у него уже есть разобранный и проверенный индекс вида
    # «ключ → sha256», и плоские ключи ложатся в него без единой правки
    # структуры. Телефон просто просит на три ключа больше.
    sets = split_sets(roads, far)
    line_sets = set(sets)
    sets.update(area_sets)
    # Точки в v1 не попадают намеренно: старый формат один файл на всё, и
    # установленная сборка, не знающая о них, читала бы их как дороги.
    if points:
        sets[SET_POINTS] = list(points)
    if far_points:
        sets[SET_POINTS_FAR] = list(far_points)
    if places:
        sets[SET_PLACES] = list(places)
    land = set(area_sets)
    tiled = {name: tile(items, degrees, clip=name in land)
             for name, items in sets.items()}
    index_v2 = {}
    # Дома и поверхность СВОИ ФАЙЛЫ УЖЕ НАПИСАЛИ и отдают только записи
    # индекса. Оба слоя в память не влезают: домов в стране 1 653 195, а
    # контур улицы втрое тяжелее её осевой по вершинам.
    if houses:
        index_v2.update(houses)
    if surface:
        index_v2.update(stream_surface(roads, target_dir, degrees, islands=islands,
                                       hires_path=hires_surface_path,
                                       explicit_widths=explicit_widths))
    for name, by_key in sorted(tiled.items()):
        for key, items in sorted(by_key.items()):
            if not items:
                continue
            rows = encoded(items, 4 if name in line_sets else 2)
            if not rows:
                continue
            blob = json.dumps({"version": 2, "roads": rows},
                              separators=(",", ":")).encode()
            composite = f"{key}_{name}"
            path = os.path.join(target_dir, f"road2_{composite}.json")
            with open(path, "wb") as handle:
                handle.write(blob)
            index_v2[composite] = {"sha256": hashlib.sha256(blob).hexdigest(),
                                   "bytes": len(blob)}

    # Адреса — своими файлами и В ТОМ ЖЕ ИНДЕКСЕ. Не отдельный подписанный
    # список: индекс уже подписывается владельцем и уже накрывает файлы через
    # sha256, а второй такой же механизм — это второе место, где подпись может
    # разойтись с данными.
    #
    # Ключ на крупной сетке (0.5°) и с буквой набора на конце, как у тайлов:
    # клиент разбирает ключ одним и тем же кодом, а окрестность их не просит —
    # адреса запрашиваются по месту, а не по рамке.
    for key, payload in sorted((addresses or {}).items()):
        blob = json.dumps(payload, separators=(",", ":"),
                          ensure_ascii=False).encode()
        composite = f"{key}_{SET_ADDRESSES}"
        with open(os.path.join(target_dir, f"road2_{composite}.json"), "wb") as handle:
            handle.write(blob)
        index_v2[composite] = {"sha256": hashlib.sha256(blob).hexdigest(),
                               "bytes": len(blob)}
    # Заведения — тем же путём, что адреса: клетка 0,5°, тот же подписанный индекс.
    for key, payload in sorted((venues or {}).items()):
        blob = json.dumps(payload, separators=(",", ":"),
                          ensure_ascii=False).encode()
        composite = f"{key}_{SET_VENUES}"
        with open(os.path.join(target_dir, f"road2_{composite}.json"), "wb") as handle:
            handle.write(blob)
        index_v2[composite] = {"sha256": hashlib.sha256(blob).hexdigest(),
                               "bytes": len(blob)}

    # Улицы и перекрёстки поиска (набор «u») и справочник страны — новые
    # ключи того же индекса: старые сборки их не просят, формат индекса тот же.
    search_files = [(f"{key}_{SET_SEARCH_STREETS}", payload) for key, payload in sorted((streets or {}).items())]
    if country and country.get("venues"):
        search_files.append((COUNTRY_KEY, country))
    for composite, payload in search_files:
        blob = json.dumps(payload, separators=(",", ":"), ensure_ascii=False).encode()
        with open(os.path.join(target_dir, f"road2_{composite}.json"), "wb") as handle:
            handle.write(blob)
        index_v2[composite] = {"sha256": hashlib.sha256(blob).hexdigest(),
                               "bytes": len(blob)}

    # Байты индекса подписывает владелец (publish_roads.sh): подпись индекса
    # накрывает все тайлы разом через их sha256.
    for version, index, step, name in (
            (1, index_v1, TILE_DEGREES, "index_payload.json"),
            (2, index_v2, degrees, "index_payload_v2.json")):
        payload = json.dumps({"version": version, "tileDegrees": step,
                              "tiles": index},
                             separators=(",", ":")).encode()
        with open(os.path.join(target_dir, name), "wb") as handle:
            handle.write(payload)
    return index_v1, index_v2


_OSM_WIDTH_RE = re.compile(r"^\s*(\d+(?:[.,]\d+)?)\s*(?:m|м)?\s*$", re.IGNORECASE)
_OSM_PLACEMENT_RE = re.compile(r"^(left_of|right_of|middle_of):(\d+)$", re.IGNORECASE)
OSM_WIDTH_MIN_METERS = 2.5
OSM_WIDTH_MAX_METERS = 45.0
BUS_LANE_DESIGNATED = frozenset({"designated", "only", "official"})


def parse_osm_width(properties):
    """Ширина проезжей части из явных тегов width:carriageway / width (м) или None."""
    for key in ("width:carriageway", "width"):
        raw = properties.get(key)
        if raw is None:
            continue
        match = _OSM_WIDTH_RE.match(str(raw).split(";")[0])
        if not match:
            continue
        value = float(match.group(1).replace(",", "."))
        if OSM_WIDTH_MIN_METERS <= value <= OSM_WIDTH_MAX_METERS:
            return round(value, 2)
    return None


def _bus_indices_from_lanes(bus_raw, access_raw=None):
    """(кортеж 0-индексов полос «А», всего полос в теге) из bus:lanes / psv:lanes."""
    if not bus_raw:
        return (), 0
    parts = [p.strip().lower() for p in str(bus_raw).split("|")]
    access_parts = ([p.strip().lower() for p in str(access_raw).split("|")]
                    if access_raw else [])
    out = []
    for idx, part in enumerate(parts):
        tokens = {t.strip() for t in part.split(";") if t.strip()}
        if tokens & BUS_LANE_DESIGNATED:
            out.append(idx)
        elif (idx < len(access_parts) and access_parts[idx] == "no"
              and ("yes" in tokens or "designated" in tokens)):
            out.append(idx)
    return tuple(out), len(parts)


def parse_bus_lanes(properties, oneway):
    """Явные полосы «А» из OSM (никогда не угадываются!).

    Возвращает словарь с ключами из:
      bus_fwd / bus_bwd     — кортежи 0-индексов слева направо (или -1 для крайней правой)
      bus_fwd_n / bus_bwd_n — число полос в исходном теге (если задано по полосам)
    """
    out = {}
    rev = oneway and properties.get("oneway") == "-1"

    def extract_dir(suffix):
        if suffix:
            bus_raw = (properties.get(f"bus:lanes:{suffix}")
                       or properties.get(f"psv:lanes:{suffix}"))
            acc_raw = (properties.get(f"access:lanes:{suffix}")
                       or properties.get(f"motor_vehicle:lanes:{suffix}"))
        else:
            bus_raw = properties.get("bus:lanes") or properties.get("psv:lanes")
            acc_raw = properties.get("access:lanes") or properties.get("motor_vehicle:lanes")
        idxs, count = _bus_indices_from_lanes(bus_raw, acc_raw)
        if idxs:
            return idxs, count
        count_key = f"lanes:bus:{suffix}" if suffix else "lanes:bus"
        cnt = _parse_positive_int(properties.get(count_key))
        if cnt:
            return tuple(-k for k in range(1, cnt + 1)), 0
        return (), 0

    if oneway:
        suffix = "backward" if rev else "forward"
        idxs, n = extract_dir("")
        if not idxs:
            idxs, n = extract_dir(suffix)
        if not idxs:
            bw = str(properties.get("busway") or "").strip().lower()
            bwr = str(properties.get("busway:right") or "").strip().lower()
            bwl = str(properties.get("busway:left") or "").strip().lower()
            if bw == "lane" or bwr == "lane":
                idxs = (-1,)
            elif bwl == "lane":
                idxs = (0,)
        if idxs:
            out["bus_fwd"] = idxs
            if n:
                out["bus_fwd_n"] = n
    else:
        f_idxs, f_n = extract_dir("forward")
        b_idxs, b_n = extract_dir("backward")
        bwb = str(properties.get("busway:both") or properties.get("busway") or "").strip().lower()
        bwr = str(properties.get("busway:right") or "").strip().lower()
        bwl = str(properties.get("busway:left") or "").strip().lower()
        if not f_idxs and (bwb == "lane" or bwr == "lane"):
            f_idxs = (-1,)
        if not b_idxs and (bwb == "lane" or bwl == "lane"):
            b_idxs = (-1,)
        if f_idxs:
            out["bus_fwd"] = f_idxs
            if f_n:
                out["bus_fwd_n"] = f_n
        if b_idxs:
            out["bus_bwd"] = b_idxs
            if b_n:
                out["bus_bwd_n"] = b_n
    return out


def _solid_dividers_from_change(raw):
    """Индексы запрещённых для пересечения границ 1..n-1 из change:lanes*."""
    if not raw:
        return (), 0
    parts = [p.strip().lower() for p in str(raw).split("|")]
    if len(parts) < 2:
        return (), len(parts)
    solids = []
    for d in range(1, len(parts)):
        left_val, right_val = parts[d - 1], parts[d]
        if left_val in ("no", "not_right") or right_val in ("no", "not_left"):
            solids.append(d)
    return tuple(solids), len(parts)


def parse_change_lanes(properties, oneway):
    """Сплошные разделители полос из явного тега change:lanes*."""
    out = {}
    if oneway:
        rev = properties.get("oneway") == "-1"
        raw = properties.get("change:lanes") or properties.get(
            "change:lanes:backward" if rev else "change:lanes:forward")
        solids, n = _solid_dividers_from_change(raw)
        if solids:
            out["solid_fwd"] = solids
            out["solid_fwd_n"] = n
    else:
        sf, fn = _solid_dividers_from_change(properties.get("change:lanes:forward"))
        sb, bn = _solid_dividers_from_change(properties.get("change:lanes:backward"))
        if sf:
            out["solid_fwd"] = sf
            out["solid_fwd_n"] = fn
        if sb:
            out["solid_bwd"] = sb
            out["solid_bwd_n"] = bn
    return out


def parse_placement(properties, oneway):
    """Сдвиг оси проезжей части из placement=transition / left_of:N / right_of:N / middle_of:N."""
    raw = properties.get("placement")
    if not raw and oneway:
        raw = properties.get("placement:backward" if properties.get("oneway") == "-1" else "placement:forward")
    if not raw:
        return {}
    text = str(raw).strip().lower()
    if text == "transition":
        return {"transition": True}
    match = _OSM_PLACEMENT_RE.match(text)
    if not match:
        return {}
    kind, num = match.group(1), int(match.group(2))
    if not 1 <= num <= MAX_LANES:
        return {}
    if kind == "left_of":
        slot = float(num - 1)
    elif kind == "right_of":
        slot = float(num)
    else:
        slot = num - 0.5
    return {"placement_slot": slot}


def extract_road_meta(properties):
    """Собрать все доп. свойства разметки/геометрии OSM-дороги или None, если их нет."""
    oneway = is_oneway(properties)
    meta = {}
    width = parse_osm_width(properties)
    if width is not None:
        meta["width"] = width
    if not oneway:
        fwd = _parse_positive_int(properties.get("lanes:forward"))
        bwd = _parse_positive_int(properties.get("lanes:backward"))
        if fwd is not None and bwd is not None and 1 <= fwd + bwd <= MAX_LANES:
            meta["fwd"] = fwd
            meta["bwd"] = bwd
    meta.update(parse_bus_lanes(properties, oneway))
    meta.update(parse_change_lanes(properties, oneway))
    meta.update(parse_placement(properties, oneway))
    return meta or None


def collect_road_meta(source_path):
    """Прочитать доп. теги дорог из geojsonl → [(code, flags, points, meta)]."""
    if not source_path or not os.path.exists(source_path):
        return []
    out = []
    with open(source_path, encoding="utf-8") as handle:
        for line in handle:
            line = line.lstrip("\x1e").strip()
            if not line:
                continue
            try:
                feature = json.loads(line)
            except ValueError:
                continue
            properties = feature.get("properties") or {}
            code = CLASS_CODES.get(properties.get("highway"))
            if code is None:
                continue
            meta = extract_road_meta(properties)
            if not meta:
                continue
            geometry = feature.get("geometry") or {}
            if geometry.get("type") != "LineString":
                continue
            points = geometry.get("coordinates") or []
            if len(points) < 2:
                continue
            points = oriented([(float(p[0]), float(p[1])) for p in points], properties)
            out.append((code, flags_of(properties, points, code), points, meta))
    return out


def match_road_meta(roads, raw_meta):
    """Привязать доп. теги сырых ways к кускам после generalise → {id(road): meta}."""
    if not raw_meta or not roads:
        return {}
    cell = 0.001  # ~100 м
    grid = defaultdict(list)
    for idx, (code, flags, points, meta) in enumerate(raw_meta):
        level = flags & (FLAG_BRIDGE | FLAG_TUNNEL | FLAG_LEVEL_UP)
        oneway = bool(flags & FLAG_ONEWAY)
        for a, b in zip(points, points[1:]):
            bearing = _heading(a, b)
            entry = (idx, code, level, oneway, a, b, bearing, meta)
            x0, x1 = sorted((a[0], b[0]))
            y0, y1 = sorted((a[1], b[1]))
            for gx in range(int(x0 / cell), int(x1 / cell) + 1):
                for gy in range(int(y0 / cell), int(y1 / cell) + 1):
                    grid[(gx, gy)].append(entry)
    matched = {}
    for road in roads:
        code, flags, points = road[0], road[1], road[2]
        if len(points) < 2:
            continue
        mid = _midpoint(points)
        level = flags & (FLAG_BRIDGE | FLAG_TUNNEL | FLAG_LEVEL_UP)
        oneway = bool(flags & FLAG_ONEWAY)
        # Локальное направление куска в середине
        _, r_bearing = _nearest_segment_on(mid, points)
        cx, cy = int(mid[0] / cell), int(mid[1] / cell)
        best = None
        for gx in (cx - 1, cx, cx + 1):
            for gy in (cy - 1, cy, cy + 1):
                for _idx, mcode, mlevel, mow, a, b, mbearing, meta in grid.get((gx, gy), ()):
                    if mcode != code or mlevel != level or mow != oneway:
                        continue
                    diff = _angle_between(r_bearing, mbearing)
                    if oneway:
                        if diff > 25.0:
                            continue
                        flipped = False
                    else:
                        if min(diff, 180.0 - diff) > 25.0:
                            continue
                        flipped = diff > 90.0
                    cand, _ = _nearest_segment_on(mid, [a, b])
                    dist = meters_between(mid, cand)
                    if dist <= 6.0 and (best is None or dist < best[0]):
                        best = (dist, meta, flipped)
        if best is not None:
            meta = dict(best[1])
            if best[2] and not oneway:
                # Если merge_ways развернул двустороннюю дорогу, меняем forward/backward местами!
                swapped = dict(meta)
                if "fwd" in meta or "bwd" in meta:
                    swapped["fwd"], swapped["bwd"] = meta.get("bwd"), meta.get("fwd")
                for base in ("bus", "solid"):
                    f_key, b_key = f"{base}_fwd", f"{base}_bwd"
                    fn_key, bn_key = f"{base}_fwd_n", f"{base}_bwd_n"
                    swapped.pop(f_key, None); swapped.pop(b_key, None)
                    swapped.pop(fn_key, None); swapped.pop(bn_key, None)
                    if b_key in meta:
                        swapped[f_key] = meta[b_key]
                    if bn_key in meta:
                        swapped[fn_key] = meta[bn_key]
                    if f_key in meta:
                        swapped[b_key] = meta[f_key]
                    if fn_key in meta:
                        swapped[bn_key] = meta[fn_key]
                meta = swapped
            matched[id(road)] = meta
    return matched


_OVERLAY_TO_OSM = {
    "straight": "through",
    "uturn": "reverse",
    "slight left": "slight_left",
    "slight right": "slight_right",
    "sharp left": "left",
    "sharp right": "right",
    "merge to left": "merge_to_left",
    "merge to right": "merge_to_right",
}


def collect_lane_overlay(paths):
    """Проверенные ряды полос из lanes.csv / lanes.json (build_lane_overlay) → [(spot, turns, bearing)]."""
    if not paths:
        return []
    import datetime
    import build_lane_overlay as blo
    today = datetime.date.today()
    out = []
    for path in paths:
        if not path or not os.path.exists(path):
            continue
        raw_rows = blo.read_input(path)
        for _lineno, raw in raw_rows:
            try:
                rec = blo.validate_row(raw, today)
            except blo.Rejected:
                continue
            osm_lanes = []
            for lane in rec["lanes"]:
                parts = [_OVERLAY_TO_OSM.get(tok, tok) for tok in lane.split(";")]
                osm_lanes.append(";".join(parts))
            turns = parse_turn_lanes("|".join(osm_lanes))
            if turns and any(turns):
                out.append(((rec["lon"], rec["lat"]), turns, float(rec["bearing"])))
    return out


def merge_overlay_arrows(osm_arrows, overlay_arrows):
    """Объединить стрелки OSM и ручного слоя lanes.csv: ручной побеждает в 15 м и 20°."""
    if not overlay_arrows:
        return list(osm_arrows)
    kept = []
    for item in osm_arrows:
        spot = item[0]
        heading = item[2] if len(item) > 2 else None
        dup = False
        for ospot, _oturns, obearing in overlay_arrows:
            if meters_between(spot, ospot) <= 15.0:
                if heading is None or _angle_between(heading, obearing) <= 20.0:
                    dup = True
                    break
        if not dup:
            kept.append(item)
    return kept + list(overlay_arrows)


# Предпросмотр рамки: насколько дальше её тайлов ещё считаются дороги и точки.
# Подобрано сравнением с полной сборкой куска (test_build_roads, FocusTests).
FOCUS_MARGIN_METERS = 800.0


def focus_lonlat_box(tiles, margin_meters, zoom=15):
    """Тайлы {(x, y)} → (south, west, north, east) с запасом в метрах."""
    xs = [x for x, _ in tiles]
    ys = [y for _, y in tiles]
    n = float(1 << zoom)
    west = min(xs) / n * 360.0 - 180.0
    east = (max(xs) + 1) / n * 360.0 - 180.0
    north = math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * min(ys) / n))))
    south = math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * (max(ys) + 1) / n))))
    dlat = margin_meters / LAT_METERS
    dlon = margin_meters / (LAT_METERS * math.cos(math.radians((south + north) / 2)))
    return (south - dlat, west - dlon, north + dlat, east + dlon)


def _touches_box(points, box):
    """Задевает ли охват точек (lon, lat) рамку (south, west, north, east)."""
    south, west, north, east = box
    lons = [pt[0] for pt in points]
    lats = [pt[1] for pt in points]
    return bool(lons) and not (max(lons) < west or min(lons) > east
                               or max(lats) < south or min(lats) > north)


def parse_focus_tiles(text):
    """«x:y,x:y» → {(x, y)}; пусто — None."""
    if not text:
        return None
    tiles = set()
    for pair in text.split(","):
        x, _, y = pair.partition(":")
        tiles.add((int(x), int(y)))
    return tiles or None


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--in", dest="source", required=True)
    parser.add_argument("--tiles", dest="tiles_dir", required=True,
                        help="каталог, куда положить tile_*.json и index_payload.json")
    parser.add_argument("--tolerance", type=float, default=SIMPLIFY_METERS)
    parser.add_argument("--grid", type=float, default=TILE_DEGREES_V2,
                        help="шаг сетки тайлов в градусах")
    parser.add_argument("--areas", dest="areas", default=None,
                        help="geojsonl с водой, зеленью и рельсами (необязателен)")
    parser.add_argument("--points", dest="points", default=None,
                        help="geojsonl узлов: светофоры, лежачие (необязателен)")
    parser.add_argument("--houses", dest="houses", default=None,
                        help="geojsonl зданий (необязателен)")
    parser.add_argument("--addresses", dest="addresses", default=None,
                        help="geojsonl объектов с addr:street (необязателен)")
    parser.add_argument("--venues", dest="venues", default=None,
                        help="geojsonl заведений: АЗС, парковки, мойки (необязателен)")
    parser.add_argument("--venues-extra", dest="venues_extra", action="append",
                        default=[],
                        help="ещё geojsonl заведений (реестры портала, import_poi_egov.py); "
                             "точка ближе 30 м к OSM того же вида не дублируется")
    parser.add_argument("--allow-no-metro", dest="allow_no_metro", action="store_true", default=False,
                        help="собрать, даже если в заведениях Ташкента нет станций метро")
    parser.add_argument("--aliases", dest="aliases", action="append", default=[],
                        help="TSV старых имён (kind, name_now, name_old, lang, osm_id, lat, lon, "
                             "source, source_date); без флага — server/poi/aliases_*.tsv")
    parser.add_argument("--places", dest="places", default=None,
                        help="geojsonl населённых пунктов (необязателен)")
    parser.add_argument("--localities", dest="localities", default=None,
                        help="geojsonl местностей для поиска: landuse=residential, "
                             "boundary=administrative (необязателен)")
    parser.add_argument("--trees", dest="trees", default=None,
                        help="geojsonl деревьев natural=tree/tree_row (необязателен)")
    # Поверхность считается по ВСЕЙ переданной сети, и на боевом с гигабайтом
    # памяти это не то, что включают молча. Ключом — как дома и адреса.
    parser.add_argument("--no-surface", dest="surface", action="store_false",
                        default=True,
                        help="не считать поверхность дорог (набор d)")
    # MVT — РЯДОМ с нашим форматом, а не вместо.
    #
    # Наш JSON читают телефон и панель, и он остаётся: переход идёт
    # параллельно. MVT пишется из тех же данных одним лишним шагом кодирования
    # — это второй вывод одной сборки, а не вторая копия карты.
    parser.add_argument("--mvt", dest="mvt", action="store_true", default=False,
                        help="написать ещё и тайлы MVT (mvt/<z>/<x>/<y>.mvt)")
    parser.add_argument("--slim-mvt", dest="slim_mvt", action="store_true", default=False,
                        help="не писать в MVT слои, которые современный клиент берёт из OMT "
                             "(houses, land, places, зум 11)")
    parser.add_argument("--lane-overlay", dest="lane_overlay", action="append", default=[],
                        help="доп. ряды полос из проверенных lanes.csv / lanes.json "
                             "(формат build_lane_overlay.py)")
    parser.add_argument("--no-width-rule", dest="no_width_rule", action="store_true", default=False,
                        help="не применять правило ширины по просвету между домами")
    parser.add_argument("--focus-tiles", dest="focus_tiles", default=None,
                        help="предпросмотр: писать MVT только этих тайлов z15, «x:y,x:y»; "
                             "дороги и точки дальше FOCUS_MARGIN_METERS от них не считаются")
    parser.add_argument("--edits", dest="edits", default=None,
                        help="снимок правок панели (необязателен)")
    args = parser.parse_args()

    # Модуль MVT проверяем ПЕРВЫМ делом, а не после сборки.
    #
    # Он импортировался там, где используется, — то есть после часа работы:
    # закачки страны, шести экстрактов и всей раскладки тайлов. Отсутствие
    # файла на сервере валило прогон на последнем шаге, уже потратив всё.
    # Проверка, которая может пройти в первую секунду, обязана проходить в
    # первую секунду.
    if args.mvt:
        import build_mvt
    focus_tiles = parse_focus_tiles(args.focus_tiles)
    if focus_tiles and args.mvt:
        build_mvt.set_focus(focus_tiles)

    (raw, classes, flag_counts, read, skipped,
     lanes_tagged, raw_sidewalks, raw_arrows, identities) = collect(args.source)
    edits = load_edits(args.edits)
    # У каждой правки снимка будет строка в edits_report.json: легла или нет и
    # почему. Начинаем отчёт до всего остального.
    report_start(edits)
    prepare_hides(edits)
    # Нарисованное руками добавляется ДО генерализации: своя дорога обязана
    # пройти ту же разрезку на узлах и склейку, что и всё остальное, иначе она
    # ляжет поверх сети, а не внутрь неё, и узлов на стыках не появится.
    # Сначала убираем то, что перерисовали руками: иначе на схеме останутся две
    # дороги — старая из OSM и новая поверх неё в нескольких метрах. Туда же —
    # поперечные связки в разделительной, которые модератор закрыл (u_turn).
    raw, replaced = suppress(raw, list(edits) + closed_crossovers(raw, edits))
    # После suppress: нарисованная заново дорога наследует имя и полосы заменённой.
    hand = drawn(edits)
    # Врезаем концы своих дорог в чужие линии ДО генерализации: разрезка на
    # перекрёстках работает по общим вершинам, а без врезки её там нет.
    roads = generalise(graft(raw, hand) + hand, args.tolerance / 111_320.0)
    check_hand_roads(roads, edits)
    check_hand_points(roads, edits)
    # А правки СВОЙСТВ накладываются ПОСЛЕ: они посажены на ту геометрию,
    # которая поедет на телефон, а не на сырую.
    roads, edits_applied, edits_missed = apply_edits(roads, edits)
    # Развороты в разрыве: карманы — новыми дорогами в конец списка, чтобы
    # индексы правок раскладки полос не сдвинулись.
    roads = roads + prepare_uturns(roads, edits)
    # Полосы там, где OSM молчит, — по соседям той же улицы. До ширины полотна
    # и разметки: и то и другое должно видеть одно и то же число полос.
    roads, healed_names = heal_gap_names(roads)
    raw_road_meta = collect_road_meta(args.source)
    road_meta = match_road_meta(roads, raw_road_meta)
    del raw_road_meta
    explicit_widths = {rid: m["width"] for rid, m in road_meta.items() if "width" in m}
    old_ids = [id(r) for r in roads]
    roads, inferred_count = apply_lane_inference(roads, explicit_widths=explicit_widths)
    if road_meta:
        road_meta = {id(new_r): road_meta[old_id]
                     for old_id, new_r in zip(old_ids, roads) if old_id in road_meta}
        explicit_widths = {rid: m["width"] for rid, m in road_meta.items() if "width" in m}
    del old_ids
    # Раскладка полос от руки — поверх разметки OSM, уже по итоговым дорогам.
    if HAND_META:
        road_meta = merge_hand_meta(roads, road_meta)
    # Дороги с полосами от руки правило ширины не режет. Номера — по полному
    # списку, поэтому собираем их до обрезки рамкой.
    hand_locked = {id(roads[i]) for i in HAND_LANE_INDEX if i < len(roads)}
    # Предпросмотр: полосы угаданы по широкому кругу, дальше считаем только
    # окрестность рамки — дальние дороги на её тайлы уже не влияют.
    focus_box = focus_lonlat_box(focus_tiles, FOCUS_MARGIN_METERS) if focus_tiles else None
    if focus_box:
        # Ширина улицы считается по всей её цепочке кусков: обрезанная
        # посередине улица стала бы в рамке другой ширины. Цепочку берём
        # целиком, если хоть один её кусок у рамки.
        near = {id(r) for r in roads if _touches_box(r[2], focus_box)}
        for _street, chain in street_chains(roads, explicit_widths=explicit_widths):
            if any(id(piece) in near for piece in chain):
                near.update(id(piece) for piece in chain)
        kept = [r for r in roads if id(r) in near]
        print(f"рамка предпросмотра: дорог {len(kept)} из {len(roads)}")
        roads = kept
    # Ширина полотна по просвету между домами — после правок модератора:
    # дороги с его полосами правило не режет.
    if WIDTH_RULE_ENABLED and not args.no_width_rule:
        locked = hand_locked
        began = time.monotonic()
        width_stats = apply_width_rule(roads, explicit_widths, args.houses, args.tiles_dir,
                                       locked=locked, road_meta=road_meta)
        print(f"ширина по просвету между домами: проверено {width_stats['evaluated']} кусков, "
              f"уже прежней формулы {width_stats['narrowed']} (из них моделью {width_stats['by_model']}, "
              f"классы {width_stats['model_codes']}), домов {width_stats['houses']}, "
              f"блоков {width_stats['blocks']}, {time.monotonic() - began:.1f} с")
    else:
        RULE_WIDTHS.clear()
    # Контуры проезжей части из OSM — после ширины: где контур есть, ось и
    # ширина ленты берутся по нему, а не по правилу.
    CARRIAGEWAYS[:] = carriageway.collect(args.areas)
    roads, fitted, renamed = fit_roads_to_carriageways(roads, explicit_widths)
    _carry_renamed(renamed, explicit_widths, road_meta)
    if CARRIAGEWAYS:
        print(f"контуров проезжей части из OSM: {len(CARRIAGEWAYS)}, лент по ним: {fitted}")
    # Карманы — после ширины и контуров: встают за кромку проезжей той ширины,
    # что поедет на телефон, иначе между карманом и проезжей оставалась щель.
    roads, pockets_shaped, renamed = shape_median_pockets(roads, explicit_widths)
    _carry_renamed(renamed, explicit_widths, road_meta)
    print(f"карманы в разделительной: {pockets_shaped}")
    print(f"имена улиц восстановлены у кусков: {healed_names}")
    print(f"полосы угаданы по соседям: {inferred_count} кусков")
    # Сырьё дальше не нужно, и держать его — не мелочь.
    #
    # Замерено: сырые дороги стоят 1056 байт на штуку, то есть 0,64 ГБ на
    # 604 522 дороги страны, и жили они до самого конца сборки рядом с
    # обобщёнными. На машине с двумя гигабайтами это и решало исход: первый
    # боевой прогон дважды убило ядро на шаге сборки. Для отчёта нужен один
    # счётчик, а не список.
    raw_count, hand_count = len(raw), len(hand)
    del raw, hand
    # Местность упрощаем грубее дорог: контур пруда не несёт геометрии, по
    # которой принимают решения за рулём.
    areas = collect_areas(args.areas, args.tolerance * 3 / 111_320.0)
    # Тротуары — тоже «местность», и упрощаются так же грубо: их дело —
    # показать, где кончается асфальт, а не где повернуть.
    areas = areas + build_sidewalks(raw_sidewalks, args.tolerance * 3 / 111_320.0)
    del raw_sidewalks
    # Обведённое руками — тем же слоем, что и пришедшее из OSM: телефон не
    # знает и не должен знать, откуда взялся газон.
    areas = areas + drawn_areas(edits)
    # Контур проезжей части из OSM — асфальтом поверх лент, бордюр — по его
    # кромкам без торцов и устьев (вид 16, как бордюр угла перекрёстка).
    areas = areas + [(carriageway.AREA_CARRIAGEWAY,
                      AREA_FLAG_CLOSED | (min(code, SURFACE_CLASS_MASK) << SURFACE_CLASS_SHIFT), ring)
                     for code, ring in CARRIAGEWAYS]
    areas = areas + list(carriageway_kerbs(roads))
    # Дома — последними и своим порогом. Их больше, чем всего остального
    # вместе взятого, и упрощаются они грубее: за рулём дом отвечает на
    # вопрос «мне вот сюда сворачивать», а не «где именно у него угол».
    # Дома НЕ в общем списке местности: их миллионы, и список убил бы память
    # сервера вместе с работающим рядом API. Раскладываются потоком, прямо в
    # файлы тайлов.
    houses = stream_houses(args.houses, args.tiles_dir, args.grid)
    # Точки садим ПОСЛЕ генерализации: сажать надо на ту геометрию, которая
    # поедет на телефон, а не на сырую.
    # Обзорный зум предпросмотру не нужен: его тайлы рамка не пишет.
    far = [] if focus_box else build_far(roads)
    raw_points = hide_points(collect_points(args.points), edits)
    if focus_box:
        raw_points = [p for p in raw_points if _touches_box(p[2], focus_box)]
    # Стрелки полос — такой же точечный объект, и идут они тем же путём: снап
    # посадит их на нарисованную ось и посчитает азимут с шириной. Направления
    # приезжают в старших битах и посадкой не стираются.
    overlay_arrows = collect_lane_overlay(args.lane_overlay)
    if overlay_arrows:
        print(f"ряды полос из --lane-overlay: {len(overlay_arrows)}")
    all_arrows = list(drop_replaced_arrows(merge_overlay_arrows(raw_arrows, overlay_arrows)))
    all_arrows += HAND_ARROWS
    raw_points = raw_points + [
        (POINT_LANE_ARROWS,
         pack_turns((point_flags(item[2], 0) | PFLAG_BEARING_HINT)
                    if len(item) > 2 and item[2] is not None else 0,
                    item[1]),
         [item[0]])
        for item in all_arrows] + drawn_points(edits)
    del raw_arrows, all_arrows, overlay_arrows
    at_junctions = attach_to_junctions(raw_points, junction_nodes(roads))
    clustered = cluster_points(at_junctions)
    # Предпросмотру нужны только точки MVT: JSON-тайлы рамки никто не читает.
    points, dropped = ([], 0) if focus_box else snap_points(clustered, roads)
    raw_points_count = len(raw_points)
    # Детальная карта сохраняет каждый подъезд; обзорная схема по-прежнему
    # получает один ориентир на перекрёсток. Не теряем данные до кодирования.
    mvt_points, _ = snap_points(raw_points, roads) if args.mvt else ([], 0)
    # Подтверждённый светофор, не нашедший улицы в POINT_SNAP_METERS, на карту
    # не попадёт ни по какому правилу — об этом надо сказать, а не молчать.
    confirmed_lights = sum(1 for p in raw_points
                           if p[0] == POINT_TRAFFIC_LIGHT and p[1] & PFLAG_CONFIRMED)
    confirmed_snapped = sum(1 for p in mvt_points
                            if p[0] == POINT_TRAFFIC_LIGHT and p[1] & PFLAG_CONFIRMED)
    junction_count, clustered_count = len(at_junctions), len(clustered)
    del at_junctions, clustered
    # Дальний набор: только светофоры. Стоп-знак и лежачий на охвате района —
    # шум: решение по ним принимают, когда они уже видны глазами.
    lights = [p for p in raw_points if p[0] == POINT_TRAFFIC_LIGHT]
    far_points, far_dropped = ([], 0) if focus_box else snap_points(
        cluster_points(lights, POINT_FAR_CLUSTER_METERS), far)
    del lights, raw_points
    address_rows = apply_address_edits(
        collect_addresses(args.addresses) + drawn_addresses(edits), edits)
    addresses = addresses_by_cell(address_rows)
    # Все имена улицы — с самих дорог (name:ru, old_name…): адрес знает улицу
    # одной строкой addr:street.
    named = search_names.attach_street_names(
        addresses, search_names.street_names(args.source, ADDRESS_DEGREES))
    print(f"адреса: улиц с другими именами {named}")
    # Улицы целиком и перекрёстки — с самих дорог (7.1): адресный файл знает
    # только улицы с домами.
    search_streets_cells, street_stats = search_streets.build(args.source, addresses, address_key)
    print(f"улицы поиска: {street_stats['streets']}, уже в адресах {street_stats['covered']}, "
          f"записано {street_stats['written']}, перекрёстков {street_stats['crossings']}")
    # Другие названия улиц из правок: после attach_street_names, который
    # переписывает `a`/`o`, иначе правка потерялась бы под ним.
    street_rows = street_edit_rows(edits)
    if street_rows:
        done, lost = search_names.apply_street_edits(addresses, search_streets_cells,
                                                     street_rows, address_key)
        for row, why in lost:
            note_edit(row["edit"], False, why)
        print(f"названия улиц из правок: приклеено {done}, не легло {len(lost)}")
    address_count = len(address_rows)
    address_streets = len({row[0] for row in address_rows})
    del address_rows
    # Опора правок пишется ДО тайлов, а не после: это 604 522 записи, и после
    # записи файла они памяти уже не занимают.
    if identities:
        identity_count = len(identities)
        identity_cells = write_identities(identities, args.tiles_dir)
    else:
        identity_count = identity_cells = 0
    del identities
    places = collect_places(args.places)
    # Островки — точнее дорожного допуска не упрощаем: в них 5–10 м.
    islands = collect_islands(args.areas, args.tolerance / 111_320.0) + drawn_islands(edits)
    islands = [island for island in islands if not area_hidden("island", island[2])]
    HAND_JUNCTIONS[:] = drawn_junctions(edits)
    if HAND_JUNCTIONS:
        print(f"контуров перекрёстков из конструктора: {len(HAND_JUNCTIONS)}")
    del JUNCTION_REVIEW[:]
    if islands:
        print(f"островков из OSM: {len(islands)}")
    venue_rows = collect_venues(args.venues)
    for extra_path in args.venues_extra:
        extra_rows = collect_venues(extra_path)
        before = len(venue_rows)
        venue_rows = merge_venues(venue_rows, extra_rows)
        print(f"заведения из {os.path.basename(extra_path)}: {len(extra_rows)}, "
              f"новых {len(venue_rows) - before}")
    check_metro(venue_rows, args.allow_no_metro)
    # Правки мест — до справочника страны: аэропорт, вокзал и ТЦ едут в него.
    venue_rows, venue_pending = apply_venue_edits(venue_rows, edits, final=False)
    place_rows = collect_venues([args.places, args.localities], places=True)
    place_rows, _unfound = apply_venue_edits(place_rows, venue_pending, final=True)
    country = country_directory(args.places, venue_rows)
    print(f"справочник страны: {len(country['venues'])} записей")
    venue_rows += place_rows
    venues = venues_by_cell(venue_rows)
    alias_rows = [row for path in alias_paths(args.aliases)
                  for row in search_names.read_aliases(path)]
    if alias_rows:
        applied, missed = search_names.apply_aliases(addresses, venues, alias_rows,
                                                     ADDRESS_DEGREES, SCALE)
        print(f"старые имена из реестров: {len(alias_rows)}, приклеено {applied}, "
              f"не нашли записи {len(missed)}")
        for row in missed[:20]:
            print(f"        не легло: {row.get('kind')} «{row['name_now']}» ← «{row['name_old']}»")
    hires_surface_path = (os.path.join(args.tiles_dir, "_surface_hires.jsonl.gz")
                          if (args.mvt and args.surface) else None)
    index, index_v2 = write_tiles(roads, args.tiles_dir, args.grid, areas, points,
                                  far_points, far, addresses, houses,
                                  args.surface, places, islands, venues,
                                  search_streets_cells, country,
                                  hires_surface_path=hires_surface_path,
                                  explicit_widths=explicit_widths)
    if args.surface:
        print(f"узлов на проверку в конструкторе: {write_junction_review(args.tiles_dir)}")
    if venue_rows:
        kinds = Counter(row[0] for row in venue_rows)
        print(f"заведения: {len(venue_rows)} (по видам {dict(sorted(kinds.items()))}), "
              f"клеток {len(venues)}")

    if places:
        ranks = Counter(place[0] for place in places)
        named = ", ".join(f"{name} {ranks[rank]}" for name, rank in
                          (("городов", 1), ("посёлков", 2), ("кишлаков", 3),
                           ("хуторов", 4), ("районов", 5), ("кварталов", 6))
                          if ranks.get(rank))
        print(f"места: {len(places)} — {named}")

    if JUNCTION_OUTLINES:
        total = sum(JUNCTION_OUTLINES.values())
        print(f"контур перекрёстков: по устьям {JUNCTION_OUTLINES['mouth']}, "
              f"больших колец по примыканиям {JUNCTION_OUTLINES['ring']}, "
              f"объединением лент {JUNCTION_OUTLINES['union']}, по узлам {JUNCTION_OUTLINES['nodes']}, "
              f"оболочкой {JUNCTION_OUTLINES['hull']} "
              f"({100.0 * JUNCTION_OUTLINES['hull'] / total:.1f} %)")
    if SURFACE_REJECTED:
        names = {AREA_ROAD: "полотно", AREA_JUNCTION: "узел", AREA_MEDIAN: "разделительная"}
        print("поверхность, не пущено воротами: " + ", ".join(
            f"{names.get(kind, kind)} — {reason} {count}"
            for (kind, reason), count in sorted(SURFACE_REJECTED.items())))

    if houses:
        weight = sum(meta["bytes"] for meta in houses.values())
        print(f"дома: {len(houses)} тайлов, {weight / 1e6:.1f} МБ (потоком)")

    if args.mvt:
        try:
            far_areas = build_far_areas(areas)
            crossings = collect_crossings(args.source)
            # Ширина линии — по ленте, как у полотна: без этого край улицы
            # ступенчатый на стыках кусков с полосами из тега и без.
            widths = {id(piece): street[4]
                      for street, chain in street_chains(roads, explicit_widths=explicit_widths)
                      for piece in chain}
            # Деревья OSM и досаженные в парках и скверах (tree_planting, 30.A).
            osm_trees = collect_trees(args.trees)
            planted = tree_planting.plant_from_files(args.areas, args.source, args.houses, osm_trees)
            print(f"деревья: OSM {len(osm_trees)}, досажено в парках {len(planted)}")
            signs = build_mvt.collect_signs(args.source)
            print(f"указатели у съездов: {len(signs)}")
            busways = busway_network(collect_busways(args.source), args.tolerance / 111_320.0)
            transit_stops = (collect_transit_stops([args.source, args.points, args.places, args.venues])
                             if busways else [])
            print(f"автобусный коридор: {len(busways)} кусков, "
                  f"{sum(polyline_meters(r[2]) for r in busways) / 1000:.1f} км; "
                  f"остановок и платформ в выгрузке {len(transit_stops)}")
            made = build_mvt.build_mvt(roads, args.tiles_dir, areas=areas,
                                       points=mvt_points, far=far,
                                       far_areas=far_areas, places=places,
                                       trees=osm_trees, planted=planted,
                                       parking=collect_parking_areas(args.areas),
                                       widths=widths, crossings=crossings, signs=signs,
                                       surface_path=hires_surface_path,
                                       slim=args.slim_mvt,
                                       road_meta=road_meta,
                                       busways=busways, transit_stops=transit_stops)
            del widths, busways, transit_stops
            print(f"MVT обзор: местности {len(far_areas)} площадей, мест {len(places)}; "
                  f"переходов линиями {len(crossings)}")
            weight = sum(meta["bytes"] for meta in made.values())
            print(f"MVT: {len(made)} тайлов, {weight / 1e6:.1f} МБ "
                  f"(зумы {build_mvt.ZOOM_DETAIL}"
                  + (")" if args.slim_mvt else f" и {build_mvt.ZOOM_FAR})"))
        finally:
            if hires_surface_path and os.path.exists(hires_surface_path):
                os.remove(hires_surface_path)

    # Контур перекрёстка, у которого не нашлось узла, рисовать было нечему.
    for index, edit in enumerate(HAND_JUNCTION_EDITS):
        if index not in HAND_JUNCTIONS_USED:
            note_edit(edit, False, "внутри контура нет узла перекрёстка")
    finish_hides(paint=args.mvt)
    write_edits_report(args.tiles_dir)
    total_edits, lost_edits = _report_counts()
    if total_edits:
        print(f"отчёт по правкам: {total_edits}, не легло {lost_edits} ({EDITS_REPORT_FILE})")
        for row in edits_report():
            if not row["applied"]:
                print(f"        не легла: правка {row['id']} — {row['reason']}")

    if identity_count:
        print(f"опора правок: {identity_count} дорог с id из OSM, "
              f"клеток {identity_cells}")
    else:
        print("опора правок: id из OSM в экстракте нет — привязка только "
              "геометрией (экстракт без -u type_id)")

    if address_count:
        print(f"адреса: {address_count} на {address_streets} улицах, "
              f"клеток {len(addresses)}")

    points_total = sum(len(r[2]) for r in roads)
    print(f"склейка и отсев: {raw_count} → {len(roads)} дорог")
    total_bytes = sum(meta["bytes"] for meta in index.values())
    biggest = max(index.items(), key=lambda kv: kv[1]["bytes"], default=None)
    print(f"прочитано объектов: {read} (не разобрано: {skipped})")
    print(f"дорог: {len(roads)}, точек: {points_total}, тайлов: {len(index)}")
    print(f"суммарно: {total_bytes / 1e6:.1f} МБ (в gzip будет в разы меньше)")
    if biggest:
        print(f"самый тяжёлый тайл: {biggest[0]} — {biggest[1]['bytes'] / 1e6:.1f} МБ")
    v2_bytes = sum(meta["bytes"] for meta in index_v2.values())
    print(f"формат v2: файлов {len(index_v2)}, суммарно {v2_bytes / 1e6:.1f} МБ, сетка {args.grid}°")
    if areas:
        counts = Counter(kind for kind, _, _ in areas)
        print(f"местность: вода {counts[AREA_WATER]}, зелень {counts[AREA_GREEN]}, "
              f"рельсы {counts[AREA_RAIL]}, тротуары {counts[AREA_SIDEWALK]}")
    if raw_points_count:
        kinds = Counter(kind for kind, _, _ in points)
        print(f"точки: прочитано {raw_points_count}, на перекрёстках "
              f"{junction_count}, после сведения узлов {clustered_count}, "
              f"вне дорог {dropped}, в тайлах {len(points)}")
        print(f"        стрелок полос {kinds[POINT_LANE_ARROWS]}")
        print(f"        светофоров {kinds[POINT_TRAFFIC_LIGHT]}, "
              f"лежачих {kinds[POINT_SPEED_BUMP]}, стоп-линий {kinds[POINT_STOP_LINE]}, "
              f"переходов {kinds[POINT_CROSSING]}")
        # Разметка без ширины ляжет чертой в ноль метров, то есть не ляжет
        # вовсе. Молчать об этом нельзя: на схеме это выглядит как «зебры не
        # приехали», а причина — в снапе.
        painted = [p for p in points if p[0] in (POINT_CROSSING, POINT_STOP_LINE)]
        widthless = sum(1 for p in painted if point_width(p[1]) == 0)
        if painted:
            print(f"        разметка: {len(painted)} черт, без ширины {widthless}")
        print(f"        на костяке района: {len(far_points)} светофоров "
              f"(вне костяка {far_dropped})")
        if confirmed_lights and args.mvt:
            print(f"        светофоров от человека: {confirmed_lights}, на улице "
                  f"{confirmed_snapped}, дальше {POINT_SNAP_METERS:g} м от улицы "
                  f"{confirmed_lights - confirmed_snapped}")
    print("классы:", classes.most_common(10))
    bridges = sum(n for f, n in flag_counts.items() if f & FLAG_BRIDGE)
    tunnels = sum(n for f, n in flag_counts.items() if f & FLAG_TUNNEL)
    oneways = sum(n for f, n in flag_counts.items() if f & FLAG_ONEWAY)
    print(f"односторонних: {oneways}, мостов: {bridges}, тоннелей: {tunnels}")
    for label, group in (("сеть", roads), ("костяк", far)):
        if not group:
            continue
        widths = sorted(road_width_meters(r[0], lanes_of(r[1])) for r in group)
        widest = max(group, key=lambda r: road_width_meters(r[0], lanes_of(r[1])))
        print(f"{label}: полос от {lanes_of(min(group, key=lambda r: lanes_of(r[1]))[1])} "
              f"до {lanes_of(widest[1])}, ширина проезжей части "
              f"{widths[0]:.1f}–{widths[-1]:.1f} м "
              f"(медиана {widths[len(widths) // 2]:.1f})")
    if edits_applied or edits_missed or hand_count:
        print(f"правки панели: наложено {edits_applied}, "
              f"не нашли дороги {edits_missed}, нарисовано руками {hand_count}, "
              f"заменено чужих {replaced}")
    share = 100.0 * lanes_tagged / read if read else 0.0
    print(f"полосы: тегом {lanes_tagged} из {read} ({share:.1f} %), "
          f"остальным по классу")
    return 0


if __name__ == "__main__":
    sys.exit(main())
