#!/usr/bin/env python3
"""Пробки из кусков следа водителей: OSRM match → скорость на ребре OSM →
traffic/now.json для телефонов.

Запуск — cron раз в 2 минуты на VPS (stdlib, без pip):
    */2 * * * * python3 /opt/radarmap/api/traffic_build.py >> /var/log/radarmap-traffic.log 2>&1

Шаги одного прогона:
  1. Новые куски (POST /api/traffic) сопоставляются с дорогами нашим OSRM
     (`match`, тот же граф, что строит маршруты). Ответ даёт по каждому
     отрезку пару узлов OSM и длину, а время между точками следа — из куска:
     каждому отрезку ребра достаётся его доля времени участка, а стояние
     (участок без пути) — целиком ребру, на котором стоим. Кусок удаляется
     сразу после сопоставления: сырой след живёт минуты, дальше остаются
     только длины и секунды на рёбрах.
  2. Текущая скорость ребра (этап 75). Скорость куска на ребре — путь /
     время (сумма длин его отрезков на ребре / сумма их секунд): очередь у
     светофора — это секунды, а не метры, и вес «в метрах» её терял. Голос
     источника — медиана его кусков (не больше SOURCE_EDGE_PIECES самых
     свежих), скорость ребра — медиана по источникам с весом
     exp(−возраст/LIVE_TAU); при двух равных голосах — середина между ними,
     а не меньший. Возраст — от времени приёма куска (received): абсолютного
     времени телефон не шлёт, а приём — ближайшая к проезду метка, что есть.
     Ребро идёт в выход, только если его насквозь прошли куски
     MAP_MIN_SOURCES разных ИСТОЧНИКОВ и самый свежий не старше
     LIVE_FRESH_AGE. Источник — метка из api.py: усечённый HMAC адреса с
     солью, живущей в памяти api.py не дольше суток (ни адреса, ни
     устройства в базе нет); одна машина, сколько бы кусков ни прислала, —
     один свидетель. Метка лежит в строке куска и в образцах окна
     (SAMPLE_WINDOW, дальше стирается) и не идёт ни в один файл наружу.
     Куски без метки (до выкладки) — один общий источник; метки разных
     солей между собой не сравнимы, и свидетели считаются внутри одной соли.
     «Насквозь» — не ближе PIECE_END_GUARD к концам совпадения: соседние
     куски одной машины стыкуются на одном ребре, и касание — не проезд.
     «Красный» — только если медленно ехали JAM_MIN_SOURCES источников.
  3. Уровень — от отношения текущей скорости к скорости графа (car.lua) на
     этом ребре: свободно / медленно / пробка. Скорость графа есть с первого
     дня, поэтому холодного старта у «свободной скорости» нет; обычная
     скорость по часу недели копится в traffic_profile — для прогноза
     «если выехать в 8:30».
  4. now.json атомарно в webroot: рёбра с координатами узлов, уровнем,
     текущей скоростью и скоростью графа — по последней телефон считает,
     на сколько пробка удлиняет его маршрут:
       {"v": 1, "generated": t, "edges": [[ulat, ulon, vlat, vlon, level, kmh, model_kmh]]}
     Пробки — данные для показа (как отметки водителей), на оповещения о
     камерах не влияют, поэтому файл не подписывается.
  5. Раз в час — «обычно по водителям» (план 19.10, 8.8.16): traffic/typical/
     <класс дня>-<час>.json из traffic_profile, холодный старт «дороги на
     работу», пока у водителя нет трёх своих поездок:
       {"v": 1, "bucket": "wd-08", "generated": t, "edges": [[ulat, ulon, vlat, vlon, kmh, model_kmh]]}
     model_kmh (27.E) — скорость графа на ребре, 0 — неизвестна: шестой
     столбец добавлен к версии 1 (старые телефоны читают первые пять), по
     нему ETA любого маршрута получает обычную пробку часа выезда.
     Класс дня — будни (wd, пн–пт) или выходные (off, сб–вс и праздники
     Узбекистана по ташкентской дате — тот же список, что UzHolidays на
     телефоне: кусок из Навруза во вторник ложится в off, как и запрос
     телефона в этот день), а не 168 часов
     недели: холодный старт — ровно тогда, когда данных мало, и пять будних
     восьми утра, сложенные в один файл, набирают порог впятеро быстрее, а
     дорога во вторник в 8:00 от среды в 8:00 не отличается. Ребро попадает
     в файл, только если его прошли не меньше TYPICAL_MIN_PIECES кусков в этот
     час (эффективных, п. 6) И два источника прошли его вместе (в одном окне
     now.json) за последние SHARED_TTL: один
     человек, каждый будний день едущий в 8:00 по своей улице, набирает пять
     кусков за неделю — но не два одновременно, и его улица публичной не
     становится. Скорость — гармоническое среднее (через время на километр):
     время в пути — это сумма времён, и среднее км/ч по пробке 5 и свободе 50
     дало бы 27 вместо честных 9. Файл переписывается, только если рёбра
     сменились: телефон проверяет его с ETag, и неизменный файл стоит 304.
  6. «Обычно» стареет (план 14.4). Без старения профиль копился бы вечно, и
     перестроенная дорога, новый светофор или открытый мост проступали бы в
     «обычно» месяцами: неделя новых данных сдвигает среднее за год на 2 %.
     Кусок весит 2^(−возраст / PROFILE_HALF_LIFE), полураспад — 5 недель:
     перемена на дороге видна наполовину через 5 недель и на три четверти
     через 10, а холодный старт почти не замечает старения (кусок
     двухнедельной давности весит 0,76).

     Хранение — «прямое затухание» (forward decay), а не умножение всего
     профиля на множитель раз в час или сутки. Такой UPDATE переписывает
     каждую страницу таблицы, раздувает WAL до её размера и держит замок
     записи, пока api.py кладёт новые куски в ту же traffic.db (его
     busy_timeout — 5 с; дольше — POST /api/traffic падает). Вместо этого
     новый кусок пишется сразу с весом 2^((сейчас − метка) / H), метка —
     traffic_meta.profile_epoch, общая для всех строк. Сумма в строке — это
     эффективные куски, умноженные на масштаб decay_scale(метка, сейчас), и
     читается делением на него; в гармоническом среднем масштаб сокращается.
     Цена для cron — одна степень на кусок. Раз в сутки (maintain_profile) —
     DELETE умерших строк (эффективно < PROFILE_DROP: одиночный кусок живёт
     ~5 месяцев) — таблица ограничена тем, что ездили последние месяцы, а не
     всей историей, и не растёт в памяти VPS без конца; раз в
     PROFILE_RENORM_AFTER (~9 месяцев) — один UPDATE, возвращающий числа к
     метке «сейчас», чтобы масштаб не рос без предела. Скользящее окно из
     недельных корзин считало бы куски точно, но умножило бы строки профиля
     на число недель и обрывало бы данные ступенькой.

     Порог TYPICAL_MIN_PIECES — в эффективных кусках. Свежий кусок весит 1,
     старый меньше, поэтому старение делает порог только строже: пять
     эффективных — это не меньше пяти настоящих (обычно 5–6 за последние
     недели), а в установившемся режиме ребро держится в файле, если в этот
     класс дня и час по нему проходит ≳ 0,7 куска в неделю (5 · ln 2 / 5 нед.).

     Отметка «не один человек» (traffic_shared) тоже стареет: ребро идёт в
     файл, только если два источника прошли его вместе за последние SHARED_TTL
     (= полураспад — тот срок, за который набирается половина веса
     публикуемого числа). Вечная отметка вместе со старением профиля
     ослабила бы защиту: улица, по которой когда-то раз проехали двое, а
     теперь ездит один человек, через пару полураспадов публиковала бы
     данные только его — под давним «не один». Теперь, если за SHARED_TTL
     второго водителя на улице не было, она уходит из файлов, хотя
     эффективных кусков у неё может хватать.

Единица — направленное ребро OSM (u, v): ключ постоянен между обновлениями
графа, и это тот же формат, что `--segment-speed-file` у OSRM: по нему
traffic_speeds.py пишет файл скоростей для стенда MLD + customize, где
маршрут сам объезжает пробку (32D, server/osrm/TRAFFIC.md).
"""
import bisect
import datetime
import fcntl
import functools
import gzip
import json
import math
import os
import sqlite3
import sys
import time
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor

import traffic_config as tc

DB_PATH = "/opt/radarmap/api/traffic.db"
OSRM = "http://127.0.0.1:8092"
OUT_PATH = "/opt/radarmap/www/traffic/now.json"

PIECE_TTL = 20 * 60          # кусок, который не удалось сопоставить, не живёт дольше
RUN_BUDGET = 90              # секунд на сопоставление: now.json выходит каждый прогон и при очереди
_CAPACITY = tc.capacity()
MATCH_WORKERS = _CAPACITY["match_workers"]   # запросов к OSRM разом
SATURATE_FROM = _CAPACITY["saturate_from"]   # кусков в очереди: ниже CPU хватает и каждый кусок дороже
CELL_LAT, CELL_LON = 0.003, 0.004   # ячейка насыщения: ~330 м на широте Ташкента
CELL_BUCKET = 180            # секунд: лимит по коротким окнам, чтобы данные шли весь период
CELL_LIMIT = 2               # кусков на ячейку, направление и окно — остальные не идут в OSRM
SEEN_TTL = 30 * 60           # отпечатки повторов: как TRAFFIC_SEEN_TTL в api.py
SAMPLE_WINDOW = 15 * 60      # «текущая» скорость — за последние 15 минут
SAMPLE_KEEP = 60 * 60        # сырые скорости рёбер хранятся час
MIN_SOURCES = tc.MAP_MIN_SOURCES   # разных источников на ребро, чтобы показать его
MIN_PIECES = MIN_SOURCES     # прежнее имя
MIN_CONFIDENCE = 0.1         # совпадение OSRM ниже — кусок не про дорогу
MATCH_RADIUS = 25            # метров: GPS в городе + ширина проспекта
PIECE_END_GUARD = MATCH_RADIUS   # метров у концов совпадения: ребро задето, а не пройдено
MAX_KMH = 150.0
JAM_RATIO = 0.35             # ниже — пробка (красный)
SLOW_RATIO = 0.6             # ниже — медленно (жёлтый)
TASHKENT_UTC_OFFSET = 5 * 3600
OUTPUT_VERSION = 1
CHAIN_VERSION = 2
CHAIN_NAME = "now2.json"

TYPICAL_DIR = "/opt/radarmap/www/traffic/typical"
PROFILE_PATH = "/opt/radarmap/www/traffic/profile.json"   # 33C: профиль часа недели для телефона
TYPICAL_MIN_PIECES = 5       # кусков на ребро в этот класс дня и час
TYPICAL_EVERY = 60 * 60      # «обычно» пересобирается не чаще раза в час
TYPICAL_VERSION = 1
PACE_MIN_KMH = 3.0           # ниже — «стоим»: темп не уходит в бесконечность
DAY_CLASSES = ("wd", "off")  # будни (пн–пт), выходные (сб–вс и праздники)

# Старение «обычно» (14.4, п. 6 шапки).
PROFILE_HALF_LIFE = 35 * 86400           # вес куска падает вдвое за 5 недель
PROFILE_DROP = 0.05                      # эффективно легче — строка удаляется
PROFILE_MAINTAIN_EVERY = 24 * 3600       # уборка профиля — раз в сутки
PROFILE_RENORM_AFTER = 8 * PROFILE_HALF_LIFE   # масштаб 256 — числа обратно к метке «сейчас»
SHARED_TTL = PROFILE_HALF_LIFE           # «не один человек» без подтверждения дольше — не в счёт
LOCK_PATH = DB_PATH + ".lock"            # два прогона cron разом не идут


def schema(conn):
    conn.execute("PRAGMA journal_mode = WAL")
    conn.execute("""CREATE TABLE IF NOT EXISTS traffic_pieces(
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        received REAL NOT NULL,
        points TEXT NOT NULL)""")
    # Метка источника и поколение её соли (п. 2 шапки); пишет api.py. Строки
    # до выкладки — без метки: один общий источник.
    add_column(conn, "traffic_pieces", "src", "TEXT NOT NULL DEFAULT ''")
    add_column(conn, "traffic_pieces", "gen", "INTEGER NOT NULL DEFAULT 0")
    conn.execute("""CREATE TABLE IF NOT EXISTS traffic_cell_load(
        la INTEGER NOT NULL, lo INTEGER NOT NULL, sector INTEGER NOT NULL,
        bucket INTEGER NOT NULL, n INTEGER NOT NULL,
        PRIMARY KEY(la, lo, sector, bucket)) WITHOUT ROWID""")
    conn.execute("""CREATE TABLE IF NOT EXISTS traffic_samples(
        u INTEGER NOT NULL, v INTEGER NOT NULL,
        kmh REAL NOT NULL, weight REAL NOT NULL,
        ts REAL NOT NULL, piece INTEGER NOT NULL,
        passed INTEGER NOT NULL DEFAULT 0)""")
    # passed — кусок прошёл ребро насквозь (п. 2 шапки). Строки до выкладки
    # получают 0: свидетелями не считаются, а живут они час (SAMPLE_KEEP), и
    # now.json первые 15 минут после выкладки строится только из новых.
    add_column(conn, "traffic_samples", "passed", "INTEGER NOT NULL DEFAULT 0")
    # secs — секунды куска на этом отрезке (0 у строк до выкладки: время
    # выводится из kmh и weight); src, gen — метка источника, живёт окно.
    add_column(conn, "traffic_samples", "secs", "REAL NOT NULL DEFAULT 0")
    add_column(conn, "traffic_samples", "src", "TEXT NOT NULL DEFAULT ''")
    add_column(conn, "traffic_samples", "gen", "INTEGER NOT NULL DEFAULT 0")
    conn.execute("CREATE INDEX IF NOT EXISTS traffic_samples_ts ON traffic_samples(ts)")
    conn.execute("""CREATE TABLE IF NOT EXISTS traffic_nodes(
        id INTEGER PRIMARY KEY, lat REAL NOT NULL, lon REAL NOT NULL)""")
    conn.execute("""CREATE TABLE IF NOT EXISTS traffic_edges(
        u INTEGER NOT NULL, v INTEGER NOT NULL, model_kmh REAL NOT NULL,
        PRIMARY KEY(u, v))""")
    conn.execute("""CREATE TABLE IF NOT EXISTS traffic_profile(
        u INTEGER NOT NULL, v INTEGER NOT NULL, how INTEGER NOT NULL,
        n INTEGER NOT NULL, sum_kmh REAL NOT NULL,
        PRIMARY KEY(u, v, how))""")
    # «Обычно по водителям» (8.8.16): кусков, а не отрезков (кусок, чьи две
    # точки следа легли на одно ребро, давал два «наблюдения»), и сумма темпа
    # (с/км) — для гармонического среднего. Старые строки — с нулями: в
    # typical они не идут, «обычно» копится с выкладки.
    # Со старением (14.4) n, sum_kmh, pieces и sum_pace — суммы весов в
    # масштабе метки profile_epoch (п. 6 шапки), а не целые счётчики.
    add_column(conn, "traffic_profile", "pieces", "INTEGER NOT NULL DEFAULT 0")
    add_column(conn, "traffic_profile", "sum_pace", "REAL NOT NULL DEFAULT 0")
    # Рёбра, которые два источника прошли в одном окне now.json — то есть не
    # один человек; seen — когда это было в последний раз (живёт SHARED_TTL).
    # Отметки 8.8.16 без времени получают 0 — просрочены: их возраст
    # неизвестен, а улица с настоящим движением подтвердится в первом же
    # окне, где по ней проедут двое.
    conn.execute("""CREATE TABLE IF NOT EXISTS traffic_shared(
        u INTEGER NOT NULL, v INTEGER NOT NULL, seen REAL NOT NULL DEFAULT 0,
        PRIMARY KEY(u, v))""")
    add_column(conn, "traffic_shared", "seen", "REAL NOT NULL DEFAULT 0")
    conn.execute("""CREATE TABLE IF NOT EXISTS traffic_meta(
        key TEXT PRIMARY KEY, value REAL NOT NULL)""")
    # Профиль часа недели для маршрутизатора (33A, docs/spec_traffic_33.md):
    # одно наблюдение — кусок, прошедший ребро насквозь, — со слотом часа
    # недели и НОМЕРОМ ДНЯ (не временем): медиане нужен список скоростей, а
    # доверию — число разных дней. Ни куска, ни устройства, ни минуты; строка
    # живёт PROFILE_KEEP_DAYS и наружу не уходит.
    conn.execute("""CREATE TABLE IF NOT EXISTS traffic_slot_obs(
        u INTEGER NOT NULL, v INTEGER NOT NULL, slot INTEGER NOT NULL,
        day INTEGER NOT NULL, kmh REAL NOT NULL)""")
    conn.execute("CREATE INDEX IF NOT EXISTS traffic_slot_obs_slot ON traffic_slot_obs(slot, u, v)")
    # Задержки манёвров (33B): одно наблюдение — кусок, прошедший перекрёсток;
    # тройка узлов, слот часа недели, номер дня (для «разных дней»), секунды
    # и угол. Живёт PROFILE_KEEP_DAYS, наружу не уходит.
    conn.execute("""CREATE TABLE IF NOT EXISTS traffic_turn_obs(
        u INTEGER NOT NULL, v INTEGER NOT NULL, w INTEGER NOT NULL, slot INTEGER NOT NULL,
        day INTEGER NOT NULL, delay REAL NOT NULL, angle REAL NOT NULL)""")
    conn.execute("CREATE INDEX IF NOT EXISTS traffic_turn_obs_slot ON traffic_turn_obs(slot, u, v, w)")
    # Подсказки поворотов (89, раздел «Подсказки поворотов»): только счётчики
    # и номер дня, живут TURN_HINT_DAYS, наружу не уходят.
    conn.execute("""CREATE TABLE IF NOT EXISTS traffic_turn_moves(
        u INTEGER NOT NULL, v INTEGER NOT NULL, w INTEGER NOT NULL, day INTEGER NOT NULL,
        bearing INTEGER NOT NULL, n INTEGER NOT NULL,
        PRIMARY KEY(u, v, w, day)) WITHOUT ROWID""")
    conn.execute("CREATE INDEX IF NOT EXISTS traffic_turn_moves_exit ON traffic_turn_moves(v, bearing)")
    # Движения на перекрёстках для панели (этап 7.1 плана панели): суточные
    # корзины «откуда → через узел → куда». Только счётчики и свойства графа
    # (вид манёвра, азимуты рёбер): ни времени куска, ни его геометрии, ни
    # источника. count — проездов, distinct_pieces — кусков (кусок, дважды
    # прошедший узел, — два проезда и один кусок). Живёт MOVEMENTS_KEEP_DAYS.
    conn.execute("""CREATE TABLE IF NOT EXISTS traffic_movements(
        day INTEGER NOT NULL, from_node INTEGER NOT NULL, via_node INTEGER NOT NULL,
        to_node INTEGER NOT NULL, kind TEXT NOT NULL,
        in_bearing INTEGER NOT NULL, out_bearing INTEGER NOT NULL,
        count INTEGER NOT NULL, distinct_pieces INTEGER NOT NULL,
        PRIMARY KEY(day, from_node, via_node, to_node, kind)) WITHOUT ROWID""")
    conn.execute("CREATE INDEX IF NOT EXISTS traffic_movements_via ON traffic_movements(via_node)")
    # Плотность проездов для панели (этап 7.6): сколько кусков прошло через
    # клетку ~2 м за день. Клетка — целые индексы (density_cell), tile — плитка
    # z15 клетки (чтобы читать область, а не всю таблицу). Ни куска, ни
    # времени, ни порядка точек: клетки дня всех кусков свалены вместе.
    conn.execute("""CREATE TABLE IF NOT EXISTS traffic_density(
        tile INTEGER NOT NULL, day INTEGER NOT NULL, iy INTEGER NOT NULL, ix INTEGER NOT NULL,
        count INTEGER NOT NULL, distinct_pieces INTEGER NOT NULL,
        PRIMARY KEY(tile, day, iy, ix)) WITHOUT ROWID""")
    conn.execute("""CREATE TABLE IF NOT EXISTS traffic_turn_exits(
        u INTEGER NOT NULL, v INTEGER NOT NULL, bearing INTEGER NOT NULL,
        angle INTEGER NOT NULL, entry INTEGER NOT NULL, day INTEGER NOT NULL,
        PRIMARY KEY(u, v, bearing)) WITHOUT ROWID""")
    conn.commit()


def add_column(conn, table, column, decl):
    """ALTER TABLE … ADD COLUMN, только если столбца ещё нет: schema() идёт
    каждые 2 минуты, и ALTER, падающий на каждом прогоне, — не миграция."""
    columns = {row[1] for row in conn.execute(f"PRAGMA table_info({table})")}
    if column not in columns:
        conn.execute(f"ALTER TABLE {table} ADD COLUMN {column} {decl}")


# --- Сопоставление ----------------------------------------------------------

def match_url(points, base=OSRM):
    coords = ";".join(f"{lon:.5f},{lat:.5f}" for lat, lon, _, _ in points)
    times = ";".join(str(int(t)) for _, _, t, _ in points)
    radii = ";".join(str(MATCH_RADIUS) for _ in points)
    return (f"{base}/match/v1/driving/{coords}?timestamps={times}&radiuses={radii}"
            "&annotations=nodes,distance,duration&overview=full&geometries=geojson"
            "&tidy=true&gaps=split&steps=true")


def osrm_match(points, base=OSRM, timeout=10):
    with urllib.request.urlopen(match_url(points, base), timeout=timeout) as resp:
        return json.loads(resp.read())


def leg_length(leg):
    """Длина участка по отрезкам его рёбер (то, что идёт в samples)."""
    return sum(d for d in ((leg.get("annotation") or {}).get("distance") or []) if d > 0)


def edges_from_match(response, points):
    """Скорости по рёбрам из ответа OSRM.

    Возвращает (samples, nodes, models):
      samples — [(u, v, kmh, weight_m, passed, secs)], скорость участка между
                соседними точками следа на каждом ребре этого участка, вес —
                длина отрезка ребра внутри участка, passed — отрезок не
                ближе PIECE_END_GUARD к концам совпадения (кусок прошёл это
                ребро, а не начался или кончился на нём), secs — доля
                времени участка на этом отрезке; стояние (участок без пути)
                — отрезок нулевой длины со всем временем участка;
      nodes   — {id: (lat, lon)} узлов, чьё положение видно в геометрии;
      models  — {(u, v): kmh} скорость графа на ребре (длина / время OSRM).

    Геометрия совпадения — склейка участков: отрезок j участка идёт от
    G[o+j] к G[o+j+1], а внутренние точки G[o+1..o+m-1] — это узлы
    nodes[1..m-1] участка (nodes[0] и nodes[m] лежат за точками следа).
    Проверено на ответе прод-OSRM (fixtures/osrm_match_amir_temur.json).
    """
    samples, nodes, models = [], {}, {}
    if response.get("code") != "Ok":
        return samples, nodes, models
    tracepoints = response.get("tracepoints") or []
    for index, matching in enumerate(response.get("matchings") or []):
        if (matching.get("confidence") or 0) < MIN_CONFIDENCE:
            continue
        # Точки следа этого совпадения по порядку — концы его участков.
        ends = sorted((tp["waypoint_index"], i) for i, tp in enumerate(tracepoints)
                      if tp and tp.get("matchings_index") == index)
        legs = matching.get("legs") or []
        if len(ends) != len(legs) + 1:
            continue
        geometry = (matching.get("geometry") or {}).get("coordinates") or []
        # Метры вдоль совпадения: где начинается и кончается каждый отрезок.
        total = sum(leg_length(leg) for leg in legs)
        along = 0.0
        offset = 0
        for k, leg in enumerate(legs):
            annotation = leg.get("annotation") or {}
            ids = annotation.get("nodes") or []
            dist = annotation.get("distance") or []
            dur = annotation.get("duration") or []
            m = len(dist)
            if m == 0 or len(ids) != m + 1:
                offset += m
                along += leg_length(leg)
                continue
            for j in range(1, m):
                if offset + j < len(geometry):
                    lon, lat = geometry[offset + j]
                    nodes[ids[j]] = (lat, lon)
            offset += m
            a, b = ends[k][1], ends[k + 1][1]
            dt = points[b][2] - points[a][2]
            length = leg.get("distance") or 0
            covered = leg_length(leg)
            if dt <= 0:
                along += covered
                continue
            if covered <= 0:
                # Стоим: время есть, пути нет. Свидетелем такой отрезок не
                # считается — только добавляет секунды своему ребру.
                samples.append((ids[0], ids[1], 0.0, 0.0, False, float(dt)))
                continue
            kmh = min(MAX_KMH, length / dt * 3.6)
            for j in range(m):
                if dist[j] <= 0:
                    continue
                start, along = along, along + dist[j]
                passed = start >= PIECE_END_GUARD and along <= total - PIECE_END_GUARD
                edge = (ids[j], ids[j + 1])
                # Не быстрее MAX_KMH: скачок GPS не делает секунды нулевыми.
                secs = max(dt * dist[j] / covered, dist[j] * 3.6 / MAX_KMH)
                samples.append((edge[0], edge[1], kmh, dist[j], passed, secs))
                if j < len(dur) and dur[j] > 0:
                    models[edge] = dist[j] / dur[j] * 3.6
    return samples, nodes, models


# --- Задержки манёвров (33B, docs/spec_traffic_33.md) -------------------------------
#
# Налево у светофора и прямо через тот же узел — разное время, а граф знает
# только «узел со светофором — 8 с» и угол поворота (car_radarmap.lua). Кусок
# следа это время видит: когда машина вошла в последние TURN_APPROACH м ребра
# въезда и когда вышла из первых TURN_EXIT м ребра выезда. Задержка манёвра —
# это время минус время тех же 60 м по скорости графа, в пределах
# 0…TURN_MAX_DELAY.
#
# Узел — перекрёсток из шагов `match` (steps=true): 3+ направления
# (bearings); узел с одной парой рёбер — не манёвр. Окно должно целиком
# лежать внутри совпадения с запасом PIECE_END_GUARD: кусок, оборвавшийся у
# узла, не считается (стоянка у дома — не светофор).
#
# Сверх спецификации — перекрёсток проспекта с разделительной: два узла в
# 15–25 м, и их окна по 30 м перекрываются — одно ожидание у светофора
# писалось бы обоим манёврам. Узлы ближе TURN_CLUSTER — один перекрёсток:
# окно от первого − 30 до последнего + 30, задержка — манёвру с самым крутым
# углом (там решается, налево мы или прямо).
#
# Ключ — тройка узлов OSM (откуда, через, куда), ровно формат
# --turn-penalty-file. Опыт на v26.7.3 (TRAFFIC.md, 33B): значение из файла
# ЗАМЕНЯЕТ штраф профиля и во времени, и в весе — поэтому в файл идёт полная
# медиана задержки, а не прибавка, и только там, где она больше оценки
# штрафа профиля (profile_turn_ceiling) больше чем на TURN_MARGIN.

def bearing(lat1, lon1, lat2, lon2):
    """Азимут, градусы 0–360 (плоское приближение — отрезки короткие)."""
    k = math.cos(math.radians((lat1 + lat2) / 2))
    return math.degrees(math.atan2((lon2 - lon1) * k, lat2 - lat1)) % 360


def turn_angle(prev, via, nxt):
    """Угол манёвра −180…180: плюс — направо, минус — налево (как turn.angle
    в профиле OSRM); prev/via/nxt — (lat, lon)."""
    a = bearing(prev[0], prev[1], via[0], via[1])
    b = bearing(via[0], via[1], nxt[0], nxt[1])
    return (b - a + 180) % 360 - 180


def match_chains(response, points):
    """Совпадения `match` как цепочки для мер у узла: [{chain, marks, segments,
    crossings}] по совпадению с достаточной уверенностью.

      chain     — [(id узла, метры вдоль, (lat, lon))] внутренних узлов
                  участков по порядку (те же узлы, что ключи рёбер);
      marks     — [(метры вдоль, секунды следа)] точек следа;
      segments  — [(от, до, секунд графа)] отрезков рёбер вдоль совпадения;
      crossings — {(lon, lat) с точностью 1e-6} перекрёстков из шагов (3+
                  направления; пусто, если ответ без steps);
      roads     — {(lon, lat): (азимуты, разрешён ли въезд, индекс въезда,
                  индекс выезда)} тех же перекрёстков — `bearings`, `entry`,
                  `in`, `out` шага (89: какие выезды граф разрешает);
      circles   — [(lat, lon)] манёвров шагов «круг» (разворот у них не ищем).
    """
    out = []
    if response.get("code") != "Ok":
        return out
    tracepoints = response.get("tracepoints") or []
    for index, matching in enumerate(response.get("matchings") or []):
        if (matching.get("confidence") or 0) < MIN_CONFIDENCE:
            continue
        ends = sorted((tp["waypoint_index"], i) for i, tp in enumerate(tracepoints)
                      if tp and tp.get("matchings_index") == index)
        legs = matching.get("legs") or []
        if len(ends) != len(legs) + 1:
            continue
        geometry = (matching.get("geometry") or {}).get("coordinates") or []
        chain, marks, segments, crossings, roads, circles = [], [], [], set(), {}, []
        along, offset = 0.0, 0
        for k, leg in enumerate(legs):
            marks.append((along, points[ends[k][1]][2]))
            for step in leg.get("steps") or []:
                maneuver_info = step.get("maneuver") or {}
                if maneuver_info.get("type") in ROUNDABOUT_TYPES and maneuver_info.get("location"):
                    lon, lat = maneuver_info["location"]
                    circles.append((lat, lon))
                for crossing in step.get("intersections") or []:
                    if len(crossing.get("bearings") or []) >= 3 and crossing.get("location"):
                        lon, lat = crossing["location"]
                        crossings.add((round(lon, 6), round(lat, 6)))
                        bearings, entry = crossing.get("bearings"), crossing.get("entry") or []
                        if isinstance(crossing.get("in"), int) and len(entry) == len(bearings):
                            roads[(round(lon, 6), round(lat, 6))] = (bearings, entry, crossing["in"],
                                                                     crossing.get("out"))
            annotation = leg.get("annotation") or {}
            ids = annotation.get("nodes") or []
            dist = annotation.get("distance") or []
            dur = annotation.get("duration") or []
            m = len(dist)
            if m == 0 or len(ids) != m + 1:
                offset += m
                along += leg_length(leg)
                continue
            position = along
            for j in range(m):
                if j >= 1 and offset + j < len(geometry):
                    lon, lat = geometry[offset + j]
                    if not chain or chain[-1][0] != ids[j]:
                        chain.append((ids[j], position, (lat, lon)))
                length = max(0.0, dist[j])
                if length > 0:
                    segments.append((position, position + length, dur[j] if j < len(dur) else 0.0))
                position += length
            offset += m
            along += leg_length(leg)
        marks.append((along, points[ends[-1][1]][2]))
        out.append({"chain": chain, "marks": marks, "segments": segments, "crossings": crossings,
                    "roads": roads, "circles": circles})
    return out


def time_at(marks, x):
    """Секунда следа, когда машина впервые дошла до метра `x` (по точкам
    следа, линейно между ними). Стоянка — несколько точек на одном месте:
    время до неё и после неё разведено, и окно вокруг узла его включает."""
    for (a0, t0), (a1, t1) in zip(marks, marks[1:]):
        if a1 >= x and a1 > a0:
            if x <= a0:
                return t0
            return t0 + (t1 - t0) * (x - a0) / (a1 - a0)
    return marks[-1][1]


def time_after(marks, x):
    """Секунда, когда машина ушла дальше метра `x` (последняя точка на нём или
    до него — конец стоянки)."""
    for (a0, t0), (a1, t1) in zip(marks, marks[1:]):
        if a1 > x and a1 > a0:
            if x <= a0:
                return t0
            return t0 + (t1 - t0) * (x - a0) / (a1 - a0)
    return marks[-1][1]


def graph_time(segments, start, end):
    """Секунд графа на отрезке [start, end] совпадения (доля каждого ребра)."""
    total = 0.0
    for a, b, dur in segments:
        overlap = min(b, end) - max(a, start)
        if overlap > 0 and b > a:
            total += dur * overlap / (b - a)
    return total


def maneuver(angle):
    """Класс манёвра по углу: прямо (|угол| < TURN_STRAIGHT_DEG), направо,
    налево, разворот (|угол| > TURN_UTURN_DEG). Плюс — направо, как turn.angle."""
    if abs(angle) > tc.TURN_UTURN_DEG:
        return "uturn"
    if abs(angle) < tc.TURN_STRAIGHT_DEG:
        return "straight"
    return "right" if angle > 0 else "left"


def turns_from_match(response, points):
    """Задержки у перекрёстков: [(u, v, w, секунд, угол)], один манёвр на
    перекрёсток (шапка раздела)."""
    out = []
    for item in match_chains(response, points):
        chain, marks, segments, crossings = (item["chain"], item["marks"], item["segments"],
                                             item["crossings"])
        if len(chain) < 3 or len(marks) < 2 or not crossings:
            continue
        first, last = marks[0][0], marks[-1][0]
        at_crossing = [i for i in range(1, len(chain) - 1)
                       if (round(chain[i][2][1], 6), round(chain[i][2][0], 6)) in crossings]
        clusters = []
        for i in at_crossing:
            if clusters and chain[i][1] - chain[clusters[-1][-1]][1] < tc.TURN_CLUSTER:
                clusters[-1].append(i)
            else:
                clusters.append([i])
        for cluster in clusters:
            start = chain[cluster[0]][1] - tc.TURN_APPROACH
            end = chain[cluster[-1]][1] + tc.TURN_EXIT
            if start < first + PIECE_END_GUARD or end > last - PIECE_END_GUARD:
                continue
            spent = time_after(marks, end) - time_at(marks, start)
            graph = graph_time(segments, start, end)
            if spent <= 0 or graph <= 0:
                continue
            delay = min(tc.TURN_MAX_DELAY, max(0.0, spent - graph))
            angles = [(abs(turn_angle(chain[i - 1][2], chain[i][2], chain[i + 1][2])), i) for i in cluster]
            _, via = max(angles)
            angle = turn_angle(chain[via - 1][2], chain[via][2], chain[via + 1][2])
            out.append((chain[via - 1][0], chain[via][0], chain[via + 1][0], delay, angle))
    return out


def profile_turn_ceiling(angle):
    """Верхняя оценка штрафа манёвра в car_radarmap.lua (process_turn): угол
    по сигмоиде (до turn_penalty 7,5 с) + светофор 8 с ИЛИ налево с главной без
    светофора 15 с + разворот 20 с. Файл штрафов ЗАМЕНЯЕТ штраф профиля, а
    признака «есть светофор» в ответе match нет — поэтому пишем манёвр, только
    если измерено больше этой оценки: манёвр никогда не становится дешевле, чем
    его считает граф (то же правило, что «не быстрее графа» у рёбер)."""
    turn_penalty, bias = 7.5, 1.075
    if angle >= 0:
        base = turn_penalty / (1 + math.exp(-((13 / bias) * angle / 180 - 6.5 * bias)))
    else:
        base = turn_penalty / (1 + math.exp(-((13 * bias) * -angle / 180 - 6.5 / bias)))
    left = angle < -40            # left_turn_min_degrees профиля
    uturn = maneuver(angle) == "uturn"
    return base + (15.0 if left else 8.0) + (20.0 if uturn else 0.0)


# --- Подсказки поворотов (89, docs/plan_89_turn_hints_2026-11-10.md) -------------
#
# В OSM часто нет «налево нельзя»: граф разрешает поворот, а водители его не
# делают. Найти такое место можно только по тому, куда уходят с подхода, — а
# 33B (traffic_turn_obs) пишет один манёвр на перекрёсток: узлы ближе
# TURN_CLUSTER — один, и манёвр лежит на узле с самым крутым углом. Для
# задержки это верно, для «куда уходят» — нет: разворот через разрыв
# разделительной (налево и ещё раз налево) нередко ложится на второй узел,
# въезд в разрыв с первого подхода в traffic_turn_obs не виден, и поворот,
# которым ездят, выглядел бы никем не сделанным. Поэтому выходы считаются по каждому
# узлу перекрёстка отдельно и только счётчиками:
#   traffic_turn_moves — проездов (u, v, w) за ташкентский день (номер дня,
#                        как в traffic_slot_obs) и азимут выезда w у узла v;
#   traffic_turn_exits — выезды подхода u→v, которые видит граф (`bearings`,
#                        `entry` шага match): азимут, угол, разрешён ли въезд,
#                        день, когда граф показал их последний раз.
# Ни куска, ни источника, ни минуты; живут TURN_HINT_DAYS, наружу не уходят.
# Решает человек: подозрение идёт в очередь панели («Повороты»), в граф —
# только подтверждённое модератором (traffic_speeds.banned_turns).

def exit_angle(bearings, inbound, bearing):
    """Угол выезда по азимутам перекрёстка OSRM: bearings[in] смотрит назад по
    дороге въезда, движение — на 180° от него. −180…180, плюс — направо (как
    turn_angle); разворот — −180."""
    return (bearing - bearings[inbound]) % 360 - 180


def turn_moves_from_match(response, points):
    """Проезды узлов перекрёстков: [(u, v, w, азимут выезда, ((азимут, угол,
    въезд разрешён), …))], по одному на узел и кусок, где окно 33B целиком
    внутри совпадения (кусок прошёл узел, а не начался или кончился у него).
    Выезд, чей азимут не сходится с отрезком v→w следа больше чем на 45°, не
    пишется: такой ответ не даёт уверенно сказать, какая дорога — w."""
    out = []
    for item in match_chains(response, points):
        chain, marks, roads = item["chain"], item["marks"], item["roads"]
        if len(chain) < 3 or len(marks) < 2 or not roads:
            continue
        first, last = marks[0][0], marks[-1][0]
        seen = set()
        for i in range(1, len(chain) - 1):
            road = roads.get((round(chain[i][2][1], 6), round(chain[i][2][0], 6)))
            if road is None:
                continue
            if (chain[i][1] - tc.TURN_APPROACH < first + PIECE_END_GUARD
                    or chain[i][1] + tc.TURN_EXIT > last - PIECE_END_GUARD):
                continue
            bearings, entry, inbound, outbound = road
            if not (isinstance(outbound, int) and 0 <= outbound < len(bearings) and 0 <= inbound < len(bearings)):
                continue
            via, nxt = chain[i][2], chain[i + 1][2]
            if abs((bearing(via[0], via[1], nxt[0], nxt[1]) - bearings[outbound] + 180) % 360 - 180) > 45:
                continue
            key = (chain[i - 1][0], chain[i][0], chain[i + 1][0])
            if key in seen:
                continue
            seen.add(key)
            exits = tuple((int(b), int(round(exit_angle(bearings, inbound, b))), bool(ok))
                          for b, ok in zip(bearings, entry))
            out.append(key + (int(bearings[outbound]), exits))
    return out


# --- Движения на перекрёстках (этап 7.1 плана панели) --------------------------
#
# Тот же ответ match, что кормит задержки и повороты, даёт ещё и «откуда →
# через узел → куда». Узел-перекрёсток — из шагов (3+ направления, как в
# turns_from_match); вид — по углу в узле: прямо / налево / направо.
#
# Разворот нельзя взять по углу в одном узле: его делают через разрыв
# разделительной — два поворота по ~90° в 10–25 м друг от друга, налево и ещё
# раз налево. Поэтому от каждого узла смотрим вперёд по цепочке не дальше
# UTURN_WINDOW метров: если направление выезда из окна противоположно (> 150°,
# TURN_UTURN_DEG) направлению въезда в узел — это разворот, а узлы окна больше
# не считаются обычными поворотами (налево через разрыв — не «налево»).
# Тупик (u, v, u) — тот же случай с окном в один узел. Круг, где за 60 м
# разворачивает на 180°, — не разворот: окна у узлов шагов roundabout/rotary
# пропускаются; петли съездов эвристикой не отличить, их отсекает порог 5
# разворотов в подсказке и глаз модератора — подсказка не данные.
# Что `match` развороты видит плохо (HMM не любит возврат по встречке, у
# части настоящих разворотов хвост куска — «выброс»), а против одностороннего
# не видит вовсе: граф OSRM одностороннее соблюдает, и такой проезд либо не
# сопоставится, либо уйдёт в объезд. Подсказки «едут против одностороннего»
# поэтому нет.

UTURN_WINDOW = 60.0          # м вдоль пути: разворот через разрыв — вся петля короче
ROUNDABOUT_TYPES = {"roundabout", "rotary", "roundabout turn", "exit roundabout", "exit rotary"}
ROUNDABOUT_RADIUS = 40.0     # м: узлы ближе — круг, а не разворот
MOVEMENTS_KEEP_DAYS = 30
MOVEMENTS_MIN_PIECES = 3     # публикуется движение, набравшее столько кусков
UTURN_HINT_MIN = 5           # «разворачиваются здесь»: разворотов за 30 дней
NO_LEFT_MIN_FLOW = 200       # «налево никто»: потоку через подход за 30 дней
MOVEMENTS_PATH = os.environ.get("RADARMAP_MOVEMENTS_PATH", "/opt/radarmap/api/movements.json")
MOVEMENTS_VERSION = 1
MOVEMENTS_EVERY = 60 * 60    # пересборка файла — не чаще раза в час


def _wrap(angle):
    return (angle + 180) % 360 - 180


def movements_from_match(response, points):
    """Движения через узлы: [(u, via, w, вид, азимут въезда, азимут выезда)].
    Вид — through / left / right / uturn. Узел и соседи — по цепочке match;
    движение у конца куска (ближе PIECE_END_GUARD) не считается — кусок
    начался или кончился у узла."""
    out = []
    for item in match_chains(response, points):
        chain, marks, roads = item["chain"], item["marks"], item["roads"]
        if len(chain) < 3 or len(marks) < 2:
            continue
        first, last = marks[0][0], marks[-1][0]
        circles = item["circles"]
        i = 1
        while i < len(chain) - 1:
            if not first + PIECE_END_GUARD <= chain[i][1] <= last - PIECE_END_GUARD:
                i += 1
                continue
            lat, lon = chain[i][2]
            around = any(meters_between((lat, lon), c) < ROUNDABOUT_RADIUS for c in circles)
            at_crossing = (round(lon, 6), round(lat, 6)) in roads
            into = bearing(*chain[i - 1][2], *chain[i][2])
            leave = bearing(*chain[i][2], *chain[i + 1][2])
            if not around and abs(_wrap(leave - into)) >= tc.TURN_STRAIGHT_DEG:
                reach, j = None, i
                while j < len(chain) - 1 and chain[j][1] - chain[i][1] <= UTURN_WINDOW:
                    outward = bearing(*chain[j][2], *chain[j + 1][2])
                    if abs(_wrap(outward - into)) > tc.TURN_UTURN_DEG:
                        reach = (j, outward)
                        break
                    j += 1
                dead_end = chain[i + 1][0] == chain[i - 1][0]
                if reach is not None and (at_crossing or reach[0] > i or dead_end):
                    j, outward = reach
                    if chain[j + 1][1] <= last - PIECE_END_GUARD:
                        out.append((chain[i - 1][0], chain[i][0], chain[j + 1][0], "uturn",
                                    int(round(into)) % 360, int(round(outward)) % 360))
                    i = j + 1
                    continue
            if at_crossing and not around:
                kind = {"straight": "through", "left": "left", "right": "right"}.get(
                    maneuver(turn_angle(chain[i - 1][2], chain[i][2], chain[i + 1][2])))
                if kind:
                    out.append((chain[i - 1][0], chain[i][0], chain[i + 1][0], kind,
                                int(round(into)) % 360, int(round(leave)) % 360))
            i += 1
    return out


def meters_between(a, b):
    k = math.cos(math.radians((a[0] + b[0]) / 2))
    return math.hypot((a[0] - b[0]) * 111320.0, (a[1] - b[1]) * 111320.0 * k)


def road_speed(conn, u, v):
    row = conn.execute("SELECT model_kmh FROM traffic_edges WHERE u = ? AND v = ?", (u, v)).fetchone()
    return row[0] if row else None


def node_point(conn, node):
    row = conn.execute("SELECT lat, lon FROM traffic_nodes WHERE id = ?", (node,)).fetchone()
    return (row[0], row[1]) if row else None


def turn_hints(conn, now, skip=frozenset()):
    """Подозрительные повороты: налево или разворот (TURN_HINT_KINDS), который
    граф разрешает (`entry` на последнем проезде подхода), но из ≥
    TURN_HINT_MIN_PASSES проездов подхода за ≥ TURN_HINT_MIN_DAYS разных дней
    окна к нему не ушёл никто. Плюс: подход прошли два источника вместе
    (traffic_shared за SHARED_TTL — не один человек), въезд и выезд — не дворы
    (скорость графа ≥ TURN_HINT_MIN_ROAD_KMH), на выезд с других подходов
    въезжали в ≥ TURN_HINT_EXIT_MIN_DAYS разных дней — дорога проезжая, и её
    узел w известен. `skip` — тройки с решением модератора.

    [{u, v, w, angle, kind, passes, days, exit_passes, exit_days, at, came,
    to, taken: [{w, n, angle, to}]}], по убыванию проездов подхода."""
    since = day_number(now) - tc.TURN_HINT_DAYS + 1
    approaches = conn.execute("""SELECT u, v, SUM(n), COUNT(DISTINCT day) FROM traffic_turn_moves
                                 WHERE day >= ? GROUP BY u, v
                                 HAVING SUM(n) >= ? AND COUNT(DISTINCT day) >= ?""",
                              (since, tc.TURN_HINT_MIN_PASSES, tc.TURN_HINT_MIN_DAYS)).fetchall()
    out = []
    for u, v, passes, days in approaches:
        if conn.execute("SELECT 1 FROM traffic_shared WHERE u = ? AND v = ? AND seen >= ?",
                        (u, v, now - SHARED_TTL)).fetchone() is None:
            continue
        if (road_speed(conn, u, v) or 0) < tc.TURN_HINT_MIN_ROAD_KMH:
            continue
        exits = conn.execute("SELECT bearing, angle, entry, day FROM traffic_turn_exits WHERE u = ? AND v = ?",
                             (u, v)).fetchall()
        if not exits:
            continue
        latest = max(day for *_, day in exits)
        angles = {b: angle for b, angle, _, day in exits if day == latest}
        taken = conn.execute("""SELECT w, bearing, SUM(n) FROM traffic_turn_moves
                                WHERE u = ? AND v = ? AND day >= ? GROUP BY w, bearing""",
                             (u, v, since)).fetchall()
        taken_w = {w for w, _, _ in taken}
        taken_b = {b for _, b, _ in taken}
        for b, angle, entry, day in sorted(exits):
            if not entry or day != latest or b in taken_b or maneuver(angle) not in tc.TURN_HINT_KINDS:
                continue
            road = conn.execute("""SELECT w, SUM(n), COUNT(DISTINCT day) FROM traffic_turn_moves
                                   WHERE v = ? AND bearing = ? AND u != ? AND day >= ?
                                   GROUP BY w ORDER BY 2 DESC, 1 LIMIT 1""", (v, b, u, since)).fetchone()
            if road is None:
                continue
            w, exit_passes, exit_days = road
            if (w in taken_w or (u, v, w) in skip or exit_days < tc.TURN_HINT_EXIT_MIN_DAYS
                    or (road_speed(conn, v, w) or 0) < tc.TURN_HINT_MIN_ROAD_KMH):
                continue
            out.append({
                "u": u, "v": v, "w": w, "angle": angle, "kind": maneuver(angle),
                "passes": passes, "days": days, "exit_passes": exit_passes, "exit_days": exit_days,
                "at": node_point(conn, v), "came": node_point(conn, u), "to": node_point(conn, w),
                "taken": [{"w": tw, "n": n, "angle": angles.get(tb), "to": node_point(conn, tw)}
                          for tw, tb, n in sorted(taken, key=lambda row: (-row[2], row[0]))],
            })
    out.sort(key=lambda item: (-item["passes"], item["u"], item["v"], item["w"]))
    return out


def turn_usage(conn, bans):
    """{(u, v, w): проездов после дня решения} для запрещённых поворотов
    [(u, v, w, день решения)]: поворачивать начали — знак, может быть, сняли,
    и модератору стоит пересмотреть запрет."""
    out = {}
    for u, v, w, after in bans:
        row = conn.execute("SELECT COALESCE(SUM(n), 0) FROM traffic_turn_moves WHERE u = ? AND v = ? AND w = ? "
                           "AND day > ?", (u, v, w, after)).fetchone()
        out[(u, v, w)] = row[0]
    return out


def hour_of_week(ts):
    """Час недели по Ташкенту: 0 — понедельник 00:00."""
    t = time.gmtime(ts + TASHKENT_UTC_OFFSET)
    return t.tm_wday * 24 + t.tm_hour


# --- Праздники Узбекистана ----------------------------------------------------
# Зеркало RadarMap/Models/UzHolidays.swift (8.8.13): телефон ищет файл
# «обычно» праздничного дня в выходном классе, значит и сервер должен класть
# туда кусок, снятый в праздник — иначе Навруз во вторник портит будничный
# файл, а праздничный выходной его не видит. Списки сверяет тест
# (test_traffic_build.HolidayTest) — правка одного без другого его роняет.

# Постоянные праздники (Трудовой кодекс, ст. 132): (месяц, день).
HOLIDAYS_FIXED = ((1, 1), (3, 8), (3, 21), (5, 9), (9, 1), (10, 1), (12, 8))
# Хайиты и дополнительные нерабочие дни по годам; 2027–2028 — оценка, как
# в UzHolidays.moving (сверять с постановлением года — в обоих местах).
HOLIDAYS_MOVING = {
    2026: ((3, 20), (5, 27), (5, 28), (5, 29)),
    2027: ((3, 9), (5, 16)),
    2028: ((2, 26), (5, 5)),
}
HOLIDAY_SLOT = 168           # how праздника = час недели + 168 (см. profile_slot)


@functools.lru_cache(maxsize=None)
def holidays(year):
    """Нерабочие праздничные дни года как месяц × 100 + день, с переносом:
    праздник в субботу или воскресенье даёт ближайший рабочий день, который
    ещё не праздник и не занят прежним переносом (UzHolidays.days)."""
    listed = HOLIDAYS_FIXED + HOLIDAYS_MOVING.get(year, ())
    result = {month * 100 + day for month, day in listed}
    for month, day in sorted(listed):
        date = datetime.date(year, month, day)
        if date.weekday() < 5:
            continue
        for _ in range(10):
            date += datetime.timedelta(days=1)
            key = date.month * 100 + date.day
            if date.weekday() < 5 and key not in result and date.year == year:
                result.add(key)
                break
    return frozenset(result)


def is_holiday(ts):
    """Праздник по ташкентской дате момента `ts` (часовой пояс сервера не
    участвует: gmtime + UTC+5)."""
    t = time.gmtime(ts + TASHKENT_UTC_OFFSET)
    return t.tm_mon * 100 + t.tm_mday in holidays(t.tm_year)


def profile_slot(ts):
    """Ключ `how` строки профиля: час недели (0–167), а в праздник — тот же
    час + HOLIDAY_SLOT (168–335). Праздник не сливается с субботой: час
    недели остаётся в ключе для будущего прогноза по 168 часам, а в файл
    «обычно» такая строка идёт выходным классом (bucket_name)."""
    how = hour_of_week(ts)
    return how + HOLIDAY_SLOT if is_holiday(ts) else how


def week_slot(ts):
    """Слот профиля маршрутизатора (33A): час недели 0–167 по Ташкенту
    (понедельник 00:00 = 0). Праздник — как воскресенье в тот же час: в
    Навруз дороги как в выходной (то же правило, что у файлов «обычно» и
    UzHolidays на телефоне), а 168 слотов праздников по одному дню в году не
    набрали бы трёх разных дней никогда."""
    hour = hour_of_week(ts) % 24
    return 6 * 24 + hour if is_holiday(ts) else hour_of_week(ts)


def day_number(ts):
    """Номер ташкентского дня (дни от 1970-01-01) — для «разных дней» слота."""
    return int((ts + TASHKENT_UTC_OFFSET) // 86400)


def profile_epoch(conn, now):
    """Метка весов профиля (п. 6 шапки). Нет метки — ставится `now`: строки,
    накопленные до старения (8.8.16), считаются снятыми в первом прогоне
    после выкладки — их возраст неизвестен, а копились они считанные недели."""
    row = conn.execute("SELECT value FROM traffic_meta WHERE key = 'profile_epoch'").fetchone()
    if row is not None:
        return row[0]
    conn.execute("INSERT INTO traffic_meta(key, value) VALUES('profile_epoch', ?)", (now,))
    return now


def decay_scale(epoch, now):
    """Масштаб весов: кусок из `now` весит, как 2^((now − epoch) / H) кусков
    из метки. Эффективное значение строки — хранимое, делённое на масштаб."""
    return 2.0 ** ((now - epoch) / PROFILE_HALF_LIFE)


def store(conn, piece_id, samples, nodes, models, now, turns=(), seen=None, source=("", 0), moves=(), flows=(), cells=None):
    """`seen` — оценка времени проезда (received куска, не позже `now`): по
    ней стареют образцы окна; `source` — (метка, поколение соли) из api.py;
    `moves` — проезды узлов перекрёстков (turn_moves_from_match); `flows` —
    движения для панели (movements_from_match): в базу идут только счётчики
    суточной корзины."""
    seen = now if seen is None else min(seen, now)
    how = profile_slot(now)
    weight = decay_scale(profile_epoch(conn, now), now)
    # 33A: кусок — одно наблюдение слота на каждом ребре, которое прошёл
    # насквозь: темп по всем своим отрезкам на нём, стояние в счёт — та же
    # скорость куска, что в живом слое (live_speeds).
    through = {sample[:2] for sample in samples if sample[4]}
    passed = [sample for sample in samples if sample[:2] in through]
    slot, day = week_slot(now), day_number(now)
    conn.executemany("INSERT INTO traffic_slot_obs(u, v, slot, day, kmh) VALUES(?, ?, ?, ?, ?)",
                     [(u, v, slot, day, min(MAX_KMH, 3600.0 / pace))
                      for (u, v), (_c, _t, pace) in sorted(piece_profile(passed).items())])
    conn.executemany("INSERT INTO traffic_turn_obs(u, v, w, slot, day, delay, angle) VALUES(?, ?, ?, ?, ?, ?, ?)",
                     [(u, v, w, slot, day, delay, angle) for u, v, w, delay, angle in turns])
    conn.executemany("""INSERT INTO traffic_turn_moves(u, v, w, day, bearing, n) VALUES(?, ?, ?, ?, ?, 1)
                        ON CONFLICT(u, v, w, day) DO UPDATE SET n = n + 1, bearing = excluded.bearing""",
                     [(u, v, w, day, out_bearing) for u, v, w, out_bearing, _ in moves])
    conn.executemany("""INSERT INTO traffic_turn_exits(u, v, bearing, angle, entry, day) VALUES(?, ?, ?, ?, ?, ?)
                        ON CONFLICT(u, v, bearing) DO UPDATE SET angle = excluded.angle,
                            entry = excluded.entry, day = MAX(day, excluded.day)""",
                     [(u, v, b, angle, int(ok), day) for u, v, _w, _b, exits in moves for b, angle, ok in exits])
    count_movements(conn, flows, day)
    count_density(conn, cells, day)
    conn.executemany("""INSERT INTO traffic_samples(u, v, kmh, weight, ts, piece, passed, secs, src, gen)
                        VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                     [(u, v, kmh, w, seen, piece_id, int(passed), sample_seconds(kmh, w, *rest), *source)
                      for u, v, kmh, w, passed, *rest in samples])
    conn.executemany("INSERT OR REPLACE INTO traffic_nodes(id, lat, lon) VALUES(?, ?, ?)",
                     [(i, lat, lon) for i, (lat, lon) in nodes.items()])
    conn.executemany("INSERT OR REPLACE INTO traffic_edges(u, v, model_kmh) VALUES(?, ?, ?)",
                     [(u, v, kmh) for (u, v), kmh in models.items()])
    # Кусок — вес `weight` в масштабе метки: и счётчики, и суммы стареют
    # вместе, поэтому средние (sum_kmh / n, sum_pace / pieces) от масштаба не
    # зависят.
    conn.executemany("""INSERT INTO traffic_profile(u, v, how, n, sum_kmh, pieces, sum_pace)
                        VALUES(?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT(u, v, how) DO UPDATE SET n = n + excluded.n,
                            sum_kmh = sum_kmh + excluded.sum_kmh,
                            pieces = pieces + excluded.pieces,
                            sum_pace = sum_pace + excluded.sum_pace""",
                     [(u, v, how, count * weight, total * weight, weight, pace * weight)
                      for (u, v), (count, total, pace) in piece_profile(samples).items()])


def count_movements(conn, flows, day):
    """Один кусок — в суточные корзины: проездов столько, сколько раз он
    прошёл тройку, кусков — один."""
    seen = {}
    for u, via, w, kind, inb, outb in flows:
        entry = seen.setdefault((u, via, w, kind), [0, inb, outb])
        entry[0] += 1
    conn.executemany("""INSERT INTO traffic_movements(day, from_node, via_node, to_node, kind, in_bearing,
                            out_bearing, count, distinct_pieces) VALUES(?, ?, ?, ?, ?, ?, ?, ?, 1)
                        ON CONFLICT(day, from_node, via_node, to_node, kind) DO UPDATE SET
                            count = count + excluded.count, distinct_pieces = distinct_pieces + 1""",
                     [(day, u, via, w, kind, inb, outb, n) for (u, via, w, kind), (n, inb, outb) in seen.items()])


def sample_seconds(kmh, weight, secs=0.0):
    """Секунды отрезка: свои, а у строки без них (до этапа 75) — из скорости
    и длины. Путь есть, а скорости нет — «стоим»: бесконечность."""
    if secs > 0:
        return secs
    if weight <= 0:
        return 0.0
    return weight * 3.6 / kmh if kmh > 0 else math.inf


def pace_kmh(length, secs):
    """Скорость куска на ребре — путь / время, в [PACE_MIN_KMH, MAX_KMH]; одно
    правило для живого слоя и профиля часа. Ни пути, ни времени — None."""
    if secs <= 0:
        return MAX_KMH if length > 0 else None
    return min(MAX_KMH, max(PACE_MIN_KMH, length / secs * 3.6))


def piece_profile(samples):
    """Один кусок — одно наблюдение ребра: {(u, v): (отрезков, сумма км/ч,
    темп с/км)}. Темп — время куска на ребре на его путь (pace_kmh): стояние
    входит секундами, а не метрами."""
    acc = {}
    for u, v, kmh, weight, _passed, *rest in samples:
        entry = acc.setdefault((u, v), [0, 0.0, 0.0, 0.0])
        entry[0] += 1
        entry[1] += kmh
        entry[2] += weight
        entry[3] += sample_seconds(kmh, weight, *rest)
    return {edge: (count, total, 3600.0 / (pace_kmh(length, secs) or PACE_MIN_KMH))
            for edge, (count, total, length, secs) in acc.items()}


def match_or_none(matcher, points):
    try:
        return matcher(points)
    except (urllib.error.URLError, OSError, ValueError) as error:
        print(f"OSRM недоступен: {error}", file=sys.stderr)
        return None


def piece_cell(points, received):
    """Ключ насыщения: ячейка середины куска, сектор направления 45°, окно времени."""
    lat, lon = points[len(points) // 2][:2]
    heading = bearing(points[0][0], points[0][1], points[-1][0], points[-1][1])
    return (math.floor(lat / CELL_LAT), math.floor(lon / CELL_LON),
            int((heading + 22.5) % 360 // 45), int(received // CELL_BUCKET))


def cell_count(conn, key):
    row = conn.execute("SELECT n FROM traffic_cell_load WHERE la = ? AND lo = ? AND sector = ? AND bucket = ?",
                       key).fetchone()
    return row[0] if row else 0


def count_cell(conn, key):
    conn.execute("""INSERT INTO traffic_cell_load(la, lo, sector, bucket, n) VALUES(?, ?, ?, ?, 1)
                    ON CONFLICT(la, lo, sector, bucket) DO UPDATE SET n = n + 1""", key)


def process(conn, now, matcher=osrm_match, budget=RUN_BUDGET, clock=time.monotonic, saturate_from=SATURATE_FROM):
    """Сопоставить ждущие куски, новые первыми, не дольше budget секунд.
    Сопоставленный кусок удаляется сразу; не сопоставленный (OSRM лежит или
    кончилось время) ждёт следующего прогона, но не дольше PIECE_TTL. Запись
    открыта только между запросами к OSRM: иначе POST /api/traffic ждёт весь
    прогон и падает с database is locked. При очереди от saturate_from куски
    из уже закрытых ячеек удаляются без OSRM. Возвращает (кусков, отрезков)."""
    deadline = clock() + budget
    saturating = conn.execute("SELECT COUNT(*) FROM traffic_pieces").fetchone()[0] >= saturate_from
    done = matched = skipped = 0
    with ThreadPoolExecutor(MATCH_WORKERS) as pool:
        while clock() < deadline:
            rows = conn.execute("""SELECT id, received, points, src, gen FROM traffic_pieces
                                   ORDER BY id DESC LIMIT ?""", (MATCH_WORKERS,)).fetchall()
            if not rows:
                break
            batch, planned = [], {}
            for piece_id, received, raw, src, gen in rows:
                points = json.loads(raw)
                key = piece_cell(points, received)
                if saturating and cell_count(conn, key) + planned.get(key, 0) >= CELL_LIMIT:
                    conn.execute("DELETE FROM traffic_pieces WHERE id = ?", (piece_id,))
                    skipped += 1
                else:
                    batch.append((piece_id, points, key, received, (src or "", gen or 0)))
                    planned[key] = planned.get(key, 0) + 1
            conn.commit()
            responses = list(pool.map(lambda item: match_or_none(matcher, item[1]), batch))
            for (piece_id, points, key, received, source), response in zip(batch, responses):
                if response is None:
                    continue
                samples, nodes, models = edges_from_match(response, points)
                store(conn, piece_id, samples, nodes, models, now, turns_from_match(response, points),
                      seen=received, source=source, moves=turn_moves_from_match(response, points),
                      flows=movements_from_match(response, points),
                      cells=density_from_match(response, points))
                conn.execute("DELETE FROM traffic_pieces WHERE id = ?", (piece_id,))
                if saturating:
                    count_cell(conn, key)
                done += 1
                matched += len(samples)
            conn.commit()
            if None in responses:
                break
    left = conn.execute("SELECT COUNT(*) FROM traffic_pieces").fetchone()[0]
    conn.executemany("INSERT OR REPLACE INTO traffic_meta(key, value) VALUES(?, ?)",
                     [("last_left", left), ("last_skipped", skipped)])
    conn.commit()
    if skipped:
        print(f"насыщение: без OSRM пропущено кусков {skipped}")
    return done, matched


def prune(conn, now):
    conn.execute("DELETE FROM traffic_pieces WHERE received < ?", (now - PIECE_TTL,))
    # Отпечатки повторов (api.py) живут полчаса и без новых POST: ночью
    # запросов нет, а cron идёт. Таблицы может ещё не быть (старый api.py).
    try:
        conn.execute("DELETE FROM traffic_seen WHERE received < ?", (now - SEEN_TTL,))
    except sqlite3.OperationalError:
        pass
    conn.execute("DELETE FROM traffic_samples WHERE ts < ?", (now - SAMPLE_KEEP,))
    # Метка источника живёт окно: дальше образец нужен только счётчикам панели.
    conn.execute("UPDATE traffic_samples SET src = '', gen = 0 WHERE ts < ? AND (src != '' OR gen != 0)",
                 (now - SAMPLE_WINDOW,))
    conn.execute("DELETE FROM traffic_cell_load WHERE bucket < ?", (int((now - PIECE_TTL) // CELL_BUCKET),))
    conn.execute("DELETE FROM traffic_movements WHERE day <= ?", (day_number(now) - MOVEMENTS_KEEP_DAYS,))
    prune_density(conn, now)
    conn.commit()


# --- Агрегация и выход --------------------------------------------------------

def weighted_median(pairs):
    """Медиана значений с весами: [(value, weight)]. Ровно половина веса по
    обе стороны (два равных свидетеля) — середина между соседями, а не
    меньший: одно притормозившее такси не делает улицу медленной."""
    pairs = sorted(pair for pair in pairs if pair[1] > 0)
    total = sum(w for _, w in pairs)
    if total <= 0:
        return None
    half, acc = total / 2, 0.0
    for index, (value, weight) in enumerate(pairs):
        acc += weight
        if abs(acc - half) <= 1e-9 * total and index + 1 < len(pairs):
            return (value + pairs[index + 1][0]) / 2
        if acc > half:
            return value
    return pairs[-1][0]


def level(kmh, model_kmh):
    """1 — свободно, 2 — медленно, 3 — пробка."""
    if not model_kmh or model_kmh <= 0:
        return None
    ratio = kmh / model_kmh
    if ratio < JAM_RATIO:
        return 3
    if ratio < SLOW_RATIO:
        return 2
    return 1


def freshness(age):
    """Вес образца по возрасту: exp(−возраст/LIVE_TAU)."""
    return math.exp(-max(0.0, age) / tc.LIVE_TAU)


def live_speeds(conn, now, window=SAMPLE_WINDOW):
    """Живые рёбра окна (п. 2 шапки): {(u, v): (км/ч, источников, возраст
    свежего свидетеля, [голоса источников км/ч])}. Одно правило для
    now.json, пути (traffic_profile) и отметки «не один человек». В счёт
    идут только куски, прошедшие ребро насквозь."""
    rows = conn.execute("""SELECT u, v, src, gen, MAX(ts), SUM(weight), MAX(passed),
                                  SUM(CASE WHEN secs > 0 THEN secs
                                           WHEN kmh > 0 THEN weight * 3.6 / kmh
                                           ELSE weight * ? END)
                           FROM traffic_samples WHERE ts >= ?
                           GROUP BY u, v, piece""", (3.6 / PACE_MIN_KMH, now - window))
    grouped = {}
    for u, v, src, gen, ts, length, passed, secs in rows:
        kmh = pace_kmh(length, secs)
        if passed and kmh is not None:
            grouped.setdefault((u, v), {}).setdefault((gen, src), []).append((ts, kmh))
    out = {}
    for edge, sources in grouped.items():
        votes, fresh, per_salt = [], None, {}
        for (gen, _src), pieces in sources.items():
            kept = sorted(pieces, reverse=True)[:tc.SOURCE_EDGE_PIECES]
            vote = weighted_median([(kmh, freshness(now - ts)) for ts, kmh in kept])
            votes.append((vote, freshness(now - kept[0][0])))
            fresh = kept[0][0] if fresh is None else max(fresh, kept[0][0])
            per_salt[gen] = per_salt.get(gen, 0) + 1
        # Метки разных солей не сравнимы: тот же адрес после смены соли —
        # другая метка. Свидетелей — сколько набралось внутри одной соли.
        out[edge] = (weighted_median(votes), max(per_salt.values()), max(0.0, now - fresh),
                     sorted(vote for vote, _ in votes))
    return out


def jam_level(kmh, votes, model_kmh):
    """Уровень ребра; «красный» — только если медленно (ниже SLOW_RATIO
    графа) ехали JAM_MIN_SOURCES источников, иначе не выше «медленно»."""
    lvl = level(kmh, model_kmh)
    if lvl == 3 and sum(vote < SLOW_RATIO * model_kmh for vote in votes) < tc.JAM_MIN_SOURCES:
        return 2
    return lvl


def live_edges(conn, now):
    """Подтверждённые рёбра окна now.json с id узлов OSM:
    [(u, v, ulat, ulon, vlat, vlon, level, kmh, model_kmh)]. Одно правило для
    now.json, файла скоростей OSRM (traffic_speeds.py) и плотности в панели."""
    known = {(u, v): rest for u, v, *rest in conn.execute(
        """SELECT e.u, e.v, e.model_kmh, a.lat, a.lon, b.lat, b.lon FROM traffic_edges e
           JOIN traffic_nodes a ON a.id = e.u JOIN traffic_nodes b ON b.id = e.v""")}
    out = []
    for edge, (kmh, sources, age, votes) in live_speeds(conn, now).items():
        # Порог карты (33F) — свой, отдельно от порога пути (traffic_profile).
        if edge not in known or sources < tc.MAP_MIN_SOURCES or age > tc.LIVE_FRESH_AGE:
            continue
        model, *coords = known[edge]
        lvl = jam_level(kmh, votes, model)
        if lvl is None:
            continue
        out.append(edge + tuple(coords) + (lvl, kmh, model))
    return sorted(out)


def aggregate(conn, now):
    """Рёбра для выхода: [(ulat, ulon, vlat, vlon, level, kmh, model_kmh)]."""
    return [row[2:] for row in live_edges(conn, now)]


def mark_shared(conn, now):
    """Отметить временем `now` рёбра, которые сейчас прошли два разных
    источника (то же правило, что у now.json). Отметка живёт SHARED_TTL: «здесь
    ездит не один человек» — правда о недавнем, а не навсегда (п. 6 шапки)."""
    conn.executemany("""INSERT INTO traffic_shared(u, v, seen) VALUES(?, ?, ?)
                        ON CONFLICT(u, v) DO UPDATE SET seen = MAX(seen, excluded.seen)""",
                     [(u, v, now) for (u, v), (_kmh, sources, _age, _votes)
                      in sorted(live_speeds(conn, now).items()) if sources >= MIN_SOURCES])
    conn.commit()


# --- Плотность данных (27.E) ----------------------------------------------------
#
# Слой пробок честен ребро за ребром (MIN_SOURCES свидетелей за SAMPLE_WINDOW),
# но «на карте нет красного» значит «свободно» только там, где ездят многие:
# набор несёт одни медленные рёбра, и пустой город неотличим от свободного.
# Панель (admin.py, «Пробки») показывает по городам, сколько данных пришло за
# последний час, — по нему владелец решает, где пробкам уже можно верить
# (подпись, реклама, MLD-маршруты), а где слой пока лишь отдельные отметки.
#
# CITY_READY_PIECES_PER_HOUR — порог «город готов»: 60 кусков по ~1 км в час —
# это ~15 кусков в каждом 15-минутном окне, примерно три машины, всё время
# едущие по городу. Меньше — подтверждённое ребро редкость (два источника на одном
# ребре за 15 минут), и отсутствие пробки ничего не говорит. Порог — для
# людей и решений, телефоны его не видят: слой и ETA по-прежнему решают
# ребро за ребром, и ни одно ребро без двух свидетелей не публикуется.
CITY_READY_PIECES_PER_HOUR = 60


def density(conn, now, area_of):
    """Плотность за последний час по районам: [{area, pieces, seen, published,
    slow, typical}] по убыванию кусков. Только счётчики — ни кусков, ни
    координат, ни времени отдельных проездов наружу не идёт.

      pieces    — разных кусков, задевших район за SAMPLE_KEEP (сырые
                  скорости живут ровно час, дольше не посчитать);
      seen      — разных рёбер, на которые кусок лёг за этот час;
      published — рёбер, которые сейчас в now.json (то же правило — live_edges);
      slow      — из них медленно или пробка;
      typical   — рёбер в файле «обычно» текущего класса дня и часа.

    `area_of(lat, lon)` — имя района (город или «трасса»); ребро относится к
    району своего начального узла, кусок — к каждому району, который задел.
    """
    areas = {}

    def entry(lat, lon):
        name = area_of(lat, lon)
        return areas.setdefault(name, {"area": name, "pieces": set(), "seen": set(),
                                       "published": 0, "slow": 0, "typical": 0})

    for u, v, piece, lat, lon in conn.execute(
            """SELECT s.u, s.v, s.piece, a.lat, a.lon FROM traffic_samples s
               JOIN traffic_nodes a ON a.id = s.u WHERE s.ts >= ?""", (now - SAMPLE_KEEP,)):
        item = entry(lat, lon)
        item["pieces"].add(piece)
        item["seen"].add((u, v))
    for row in live_edges(conn, now):
        item = entry(row[2], row[3])
        item["published"] += 1
        item["slow"] += row[6] >= 2
    current = bucket_name(profile_slot(now))
    for row in typical_rows(conn, now):
        if row[0] == current:
            entry(row[3], row[4])["typical"] += 1
    out = [dict(item, pieces=len(item["pieces"]), seen=len(item["seen"])) for item in areas.values()]
    return sorted(out, key=lambda item: (-item["pieces"], -item["published"], str(item["area"])))


# --- «Обычно по водителям» (8.8.16) -------------------------------------------

def bucket_name(how):
    """Файл строки профиля: «wd-08» — будни в 8:00, «off-08» — выходные или
    праздник (how ≥ HOLIDAY_SLOT, см. profile_slot) в 8:00."""
    how = int(how)
    day, hour = divmod(how % 168, 24)
    off = day >= 5 or how >= HOLIDAY_SLOT
    return f"{DAY_CLASSES[1] if off else DAY_CLASSES[0]}-{hour:02d}"


ALL_BUCKETS = tuple(f"{cls}-{hour:02d}" for cls in DAY_CLASSES for hour in range(24))


def typical_due(conn, now):
    row = conn.execute("SELECT value FROM traffic_meta WHERE key = 'typical_built'").fetchone()
    return row is None or now - row[0] >= TYPICAL_EVERY


def typical_rows(conn, now):
    """Публикуемые строки «обычно» с id узлов: [(файл, u, v, ulat, ulon, vlat,
    vlon, kmh, model_kmh)] — только рёбра с TYPICAL_MIN_PIECES эффективными
    кусками в классе дня и часе и прошедшие проверку «не один человек» за
    последние SHARED_TTL. Сложение и порог — в SQLite: в Python приходят только
    публикуемые рёбра, а не весь профиль. model_kmh — скорость графа (car.lua)
    на ребре, 0 — неизвестна: по ней телефон считает, на сколько обычная
    пробка этого часа удлиняет ЛЮБОЙ маршрут (27.E), а не только свою дорогу."""
    scale = decay_scale(profile_epoch(conn, now), now)
    # Класс дня — тем же bucket_name, что и везде: правило в одном месте.
    conn.create_function("bucket_name", 1, bucket_name)
    # Допуск 1e-9: пять кусков одного момента — пять, а не 4,999… от
    # сложения степеней.
    rows = conn.execute("""SELECT bucket_name(p.how) AS bucket, p.u, p.v, SUM(p.pieces), SUM(p.sum_pace),
                                  a.lat, a.lon, b.lat, b.lon, COALESCE(MAX(e.model_kmh), 0)
                           FROM traffic_profile p
                           JOIN traffic_shared s ON s.u = p.u AND s.v = p.v
                           JOIN traffic_nodes a ON a.id = p.u
                           JOIN traffic_nodes b ON b.id = p.v
                           LEFT JOIN traffic_edges e ON e.u = p.u AND e.v = p.v
                           WHERE p.pieces > 0 AND s.seen >= ?
                           GROUP BY p.u, p.v, bucket
                           HAVING SUM(p.pieces) >= ? AND SUM(p.sum_pace) > 0""",
                        (now - SHARED_TTL, TYPICAL_MIN_PIECES * scale * (1 - 1e-9)))
    out = []
    for name, u, v, pieces, pace, alat, alon, blat, blon, model in rows:
        kmh = min(MAX_KMH, 3600.0 / (pace / pieces))
        out.append((name, u, v, alat, alon, blat, blon, kmh, model or 0.0))
    return sorted(out)


def typical_buckets(conn, now):
    """{имя файла: [(ulat, ulon, vlat, vlon, kmh, model_kmh)]} — строки
    typical_rows по файлам. Отсортировано: одинаковые данные — одинаковый файл."""
    out = {}
    for name, _u, _v, alat, alon, blat, blon, kmh, model in typical_rows(conn, now):
        out.setdefault(name, []).append((alat, alon, blat, blon, kmh, model))
    return {name: sorted(edges) for name, edges in out.items()}


def maintain_profile(conn, now):
    """Уборка профиля не чаще раза в PROFILE_MAINTAIN_EVERY (п. 6 шапки):
    умершие строки, просроченные отметки «не один человек» и, раз в
    PROFILE_RENORM_AFTER, перевод сумм к метке «сейчас». True — уборка была."""
    row = conn.execute("SELECT value FROM traffic_meta WHERE key = 'profile_maintained'").fetchone()
    if row is not None and now - row[0] < PROFILE_MAINTAIN_EVERY:
        return False
    epoch = profile_epoch(conn, now)
    scale = decay_scale(epoch, now)
    # n ≥ pieces у каждой строки (кусок даёт ребру хотя бы один отрезок), а
    # строки до 8.8.16 — с pieces = 0: умирают, когда отстареет и n.
    conn.execute("DELETE FROM traffic_profile WHERE pieces < ? AND n < ?",
                 (PROFILE_DROP * scale, PROFILE_DROP * scale))
    conn.execute("DELETE FROM traffic_shared WHERE seen < ?", (now - SHARED_TTL,))
    conn.execute("DELETE FROM traffic_slot_obs WHERE day < ?", (day_number(now) - tc.PROFILE_KEEP_DAYS,))
    conn.execute("DELETE FROM traffic_turn_obs WHERE day < ?", (day_number(now) - tc.PROFILE_KEEP_DAYS,))
    for table in ("traffic_turn_moves", "traffic_turn_exits"):
        conn.execute(f"DELETE FROM {table} WHERE day <= ?", (day_number(now) - tc.TURN_HINT_DAYS,))
    if now - epoch >= PROFILE_RENORM_AFTER:
        # Одна транзакция с новой меткой: числа и метка меняются разом.
        factor = 1.0 / scale
        conn.execute("""UPDATE traffic_profile SET n = n * ?, sum_kmh = sum_kmh * ?,
                            pieces = pieces * ?, sum_pace = sum_pace * ?""", (factor,) * 4)
        conn.execute("INSERT OR REPLACE INTO traffic_meta(key, value) VALUES('profile_epoch', ?)", (now,))
    conn.execute("INSERT OR REPLACE INTO traffic_meta(key, value) VALUES('profile_maintained', ?)", (now,))
    conn.commit()
    return True


def typical_payload(name, edges, now):
    return {
        "v": TYPICAL_VERSION,
        "bucket": name,
        "generated": int(now),
        "edges": [[round(a, 5), round(b, 5), round(c, 5), round(d, 5), int(round(kmh)),
                   int(round(model))]
                  for a, b, c, d, kmh, model in edges],
    }


def write_typical(conn, now, directory=TYPICAL_DIR):
    """Все 48 файлов (пустой — честное «данных нет», а не 404). Файл
    переписывается, только если сменились рёбра: иначе ETag и 304 у телефона
    теряли бы смысл. Возвращает, сколько файлов записано."""
    buckets = typical_buckets(conn, now)
    written = 0
    for name in ALL_BUCKETS:
        body = typical_payload(name, buckets.get(name, []), now)
        path = os.path.join(directory, f"{name}.json")
        try:
            with open(path, encoding="utf-8") as f:
                current = json.load(f)
            if current.get("v") == body["v"] and current.get("edges") == body["edges"]:
                continue
        except FileNotFoundError:
            pass
        except (OSError, ValueError) as error:
            # Битый файл (обрыв диска) — перезаписываем, не падаем.
            print(f"typical {name}: старый файл не прочитан ({error}) — перезапись", file=sys.stderr)
        write_atomic(path, json.dumps(body, separators=(",", ":")))
        written += 1
    conn.execute("INSERT OR REPLACE INTO traffic_meta(key, value) VALUES('typical_built', ?)", (now,))
    conn.commit()
    return written


def profile_due(conn, now):
    row = conn.execute("SELECT value FROM traffic_meta WHERE key = 'profile_json_built'").fetchone()
    return row is None or now - row[0] >= tc.PROFILE_JSON_EVERY


def write_profile_json(conn, now, path=PROFILE_PATH):
    """profile.json (33C) — раз в PROFILE_JSON_EVERY, переписывается всегда:
    телефон считает файл старше 36 ч «нет данных», и неизменный профиль
    должен получить свежую метку. Возвращает (рёбер, обрезано)."""
    import traffic_profile   # там формулы 33A; он сам импортирует этот модуль
    body, count, trimmed = traffic_profile.profile_body(conn, now)
    write_atomic(path, body)
    conn.execute("INSERT OR REPLACE INTO traffic_meta(key, value) VALUES('profile_json_built', ?)", (now,))
    conn.commit()
    return count, trimmed


def payload(edges, now):
    return {
        "v": OUTPUT_VERSION,
        "generated": int(now),
        "edges": [[round(a, 5), round(b, 5), round(c, 5), round(d, 5), lvl,
                   int(round(kmh)), int(round(model))]
                  for a, b, c, d, lvl, kmh, model in edges],
    }


def chain_payload(edges, now):
    """now2.json: те же рёбра цепочками, gzip вдвое меньше now.json (замер 09.11.2026).
    Координаты — целые в 1e-5°, каждая следующая — разность с предыдущей:
      {"v": 2, "generated": t, "chains": [[lat0, lon0, dlat, dlon, level, kmh, model, …]]}"""
    def grid(value):
        return round(round(value, 5) * 1e5)   # то же округление, что в now.json

    rows = sorted((grid(a), grid(b), grid(c), grid(d), lvl, int(round(kmh)), int(round(model)))
                  for a, b, c, d, lvl, kmh, model in edges)
    leaving = {}
    for index, row in enumerate(rows):
        leaving.setdefault(row[:2], []).append(index)
    arriving = {row[2:4] for row in rows}
    used = [False] * len(rows)
    # Сначала начала цепочек; кольца, у которых начала нет, — остатком.
    order = [i for i, row in enumerate(rows) if row[:2] not in arriving] + list(range(len(rows)))
    chains = []
    for index in order:
        if used[index]:
            continue
        lat, lon = rows[index][:2]
        chain = [lat, lon]
        while index is not None:
            used[index] = True
            _, _, end_lat, end_lon, lvl, kmh, model = rows[index]
            chain += [end_lat - lat, end_lon - lon, lvl, kmh, model]
            lat, lon = end_lat, end_lon
            index = next((i for i in leaving.get((lat, lon), ()) if not used[i]), None)
        chains.append(chain)
    return {"v": CHAIN_VERSION, "generated": int(now), "chains": chains}


def movements_due(conn, now):
    row = conn.execute("SELECT value FROM traffic_meta WHERE key = 'movements_built'").fetchone()
    return row is None or now - row[0] >= MOVEMENTS_EVERY


def movements_payload(conn, now):
    """movements.json для панели. Узел — только если у него есть движение,
    набравшее MOVEMENTS_MIN_PIECES кусков за MOVEMENTS_KEEP_DAYS дней; flow —
    кусков через узел за те же дни, всех видов. Подсказки — для конструктора:
    человек решает, в карту и на телефоны они не идут."""
    since = day_number(now) - MOVEMENTS_KEEP_DAYS + 1
    rows = conn.execute("""SELECT via_node, from_node, to_node, kind, MIN(in_bearing), MIN(out_bearing),
                                  SUM(count), SUM(distinct_pieces)
                           FROM traffic_movements WHERE day >= ?
                           GROUP BY via_node, from_node, to_node, kind
                           ORDER BY via_node, from_node, to_node, kind""", (since,)).fetchall()
    by_node = {}
    for via, u, w, kind, inb, outb, count, pieces in rows:
        by_node.setdefault(via, []).append((u, w, kind, inb, outb, count, pieces))
    nodes = []
    for via in sorted(by_node):
        point = node_point(conn, via)
        moves = by_node[via]
        shown = [{"from": u, "to": w, "kind": kind, "in": inb, "out": outb, "count": count, "pieces": pieces}
                 for u, w, kind, inb, outb, count, pieces in moves if pieces >= MOVEMENTS_MIN_PIECES]
        if point is None or not shown:
            continue
        nodes.append({"node": via, "at": [round(point[0], 6), round(point[1], 6)],
                      "flow": sum(move[6] for move in moves), "moves": shown})
    flow = {}
    for via, u, w, kind, _i, _o, _c, pieces in rows:
        flow[(u, via)] = flow.get((u, via), 0) + pieces
    hints = []
    for node in nodes:
        turned = sum(m["pieces"] for m in node["moves"] if m["kind"] == "uturn")
        if turned >= UTURN_HINT_MIN:
            hints.append({"kind": "uturn", "node": node["node"], "at": node["at"], "count": turned,
                          "flow": node["flow"]})
    left_taken = {(u, via, w) for via, u, w, kind, *_ in rows if kind == "left"}
    for hint in turn_hints(conn, now):
        key = (hint["u"], hint["v"], hint["w"])
        if hint["kind"] != "left" or key in left_taken:
            continue
        through = flow.get((hint["u"], hint["v"]), 0)
        if through >= NO_LEFT_MIN_FLOW and hint["at"]:
            hints.append({"kind": "no_left", "node": hint["v"], "from": hint["u"], "to": hint["w"],
                          "at": [round(hint["at"][0], 6), round(hint["at"][1], 6)], "flow": through})
    hints.sort(key=lambda h: (h["kind"], -h.get("count", h.get("flow", 0)), h["node"]))
    return {"v": MOVEMENTS_VERSION, "generated": int(now), "days": MOVEMENTS_KEEP_DAYS,
            "min_pieces": MOVEMENTS_MIN_PIECES, "nodes": nodes, "hints": hints}


def write_movements(conn, now, path):
    body = json.dumps(movements_payload(conn, now), separators=(",", ":"), ensure_ascii=False)
    write_atomic(path, body)
    conn.execute("INSERT OR REPLACE INTO traffic_meta(key, value) VALUES('movements_built', ?)", (now,))
    conn.commit()


def write_atomic(path, body):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        f.write(body)
    os.replace(tmp, path)


def write_gzip_copy(path, body):
    """Готовый path.gz: nginx с gzip_static не сжимает файл на каждый запрос."""
    tmp = path + ".gz.tmp"
    with open(tmp, "wb") as f:
        f.write(gzip.compress(body.encode("utf-8"), 6, mtime=0))
    os.replace(tmp, path + ".gz")


# Показ пробки для проверки владельцем (27.10): пока файл есть и не истёк,
# его рёбра добавляются в now.json поверх настоящих. Срок вшит в сам файл и
# обязателен, а сверху ограничен DEMO_MAX_SECONDS от записи файла — забытый
# показ гаснет сам, какой бы срок в нём ни стоял; откат раньше — удалить файл. Файл скоростей
# маршрутизатора он не трогает: только показ, ETA и «Впереди пробка».
# --- Плотность проездов и подсказки по оси дороги (этап 7.6 плана панели) ----------
#
# В момент, когда кусок сопоставлен и сейчас будет удалён, его точки — и
# отрезки между ними, растянутые шагом ≤ DENSITY_STEP_M, чтобы редкие точки не
# давали дыр, — прибавляют счётчик в сетке ~2 м. Хранится суточная корзина:
# день, клетка, проездов, кусков. Времени куска, порядка точек и источника в
# таблице нет; клетки куска смешаны с клетками остальных кусков дня.
#
# Клетка: iy = floor(lat / DENSITY_DLAT), ix = floor(lon / DENSITY_DLON), где
# DENSITY_DLAT = 2 м / 111320, DENSITY_DLON = 2 м / (111320 · cos 41.3°).
# Широта привязки одна на страну: клетка 1,9–2,1 м на 37–45° — ровно и без
# швов между строками. Центр клетки: ((iy + 0.5)·DLAT, (ix + 0.5)·DLON).
#
# Объём. Клетка 2 м даёт ~500 клеток на километр следа × ширину разброса GPS
# (3–5 клеток), то есть ~2 000 строк на километр в день уникальной дороги, и
# повтор по тем же клеткам строк не добавляет. Сегодня в день приходит ~100
# кусков → ~150 тыс. строк в сутки, ~4 млн за 30 дней (~80 МБ) — на VPS с 9 ГБ
# диска и 80 % inode это терпимо (одна база, не файлы). Потолок —
# DENSITY_MAX_ROWS: при превышении раз в сутки уходит самый старый день. Клетки
# не отбрасываются на записи: порог «5 кусков» набирается за 30 дней на
# малопроезжей дороге по одному куску в день, и отброс одиночек убил бы её.

DENSITY_KEEP_DAYS = 30
LAT_METERS = 111320.0
DENSITY_CELL_M = 2.0
DENSITY_STEP_M = 2.0                 # шаг растеризации отрезка между точками
DENSITY_MAX_GAP_M = 300.0            # отрезок длиннее — потеря сигнала, не дорога
DENSITY_COS_REF = math.cos(math.radians(41.3))
DENSITY_DLAT = DENSITY_CELL_M / LAT_METERS
DENSITY_DLON = DENSITY_CELL_M / (LAT_METERS * DENSITY_COS_REF)
DENSITY_TILE_Z = 15
DENSITY_PUBLISH_MIN = 5              # клетка уходит в плитку при стольких кусках за 30 дней
DENSITY_TILE_MAX_CELLS = 80000       # потолок клеток плитки (остальное — слабейшие)
DENSITY_MAX_ROWS = 8_000_000         # потолок таблицы: сверху уходит старейший день
DENSITY_EVERY = 6 * 3600             # публикация — не чаще
DENSITY_PRUNE_EVERY = 24 * 3600      # уборка таблицы — раз в сутки (DELETE по дню — полный проход)
DENSITY_BUDGET = 45.0                # секунд на подсказки за один прогон
DENSITY_DIR = os.environ.get("RADARMAP_DENSITY_DIR", "/opt/radarmap/api/density/")
DENSITY_HINTS_PATH = os.environ.get("RADARMAP_DENSITY_HINTS_PATH", "/opt/radarmap/api/density_hints.json")
ROADS_DIR = os.environ.get("RADARMAP_ROADS_DIR", "/opt/radarmap/www/roads")
DENSITY_VERSION = 1

HINT_MIN_PIECES = 8                  # «плотный коридор»: клетки от стольких кусков
HINT_ROAD_NEAR_M = 15.0              # «дорога в 15 м»
HINT_SHIFT_MIN_M = 4.0               # смещение OSM, с которого говорим
HINT_SHIFT_RUN_M = 50.0              # …на участке длиннее
HINT_NO_ROAD_RUN_M = 60.0            # «ездят, а дороги нет»: коридор длиннее
HINT_CORRIDOR_WIDTH_M = 10.0         # коридор уже: площадка, двор, парковка — не дорога
HINT_NO_TRAFFIC_MAX_CLASS = 5        # tertiary и крупнее
HINT_NO_TRAFFIC_RUN_M = 40.0
HINT_NO_TRAFFIC_NEIGHBOUR_M = 60.0   # поток у соседей — не дальше стольких метров
HINT_NO_TRAFFIC_RADIUS_M = 8.0       # «ни одного проезда рядом»
HINT_WINDOW_M = 10.0                 # окно вдоль дороги для поперечного профиля
HINT_STEP_M = 5.0
HINT_LINE_POINTS = 40
HINT_MAX_PER_KIND = 2000
ROAD_SET_DRIVEN = ("s", "y")         # build_roads: улицы класса ≤ 6 и дворовые проезды
ROAD_TILE_DEGREES = 0.05             # TILE_DEGREES_V2 в build_roads.py
ROAD_FLAG_TUNNEL = 4


def density_cell(lat, lon):
    return (int(math.floor(lat / DENSITY_DLAT)), int(math.floor(lon / DENSITY_DLON)))


def cell_center(cell):
    return ((cell[0] + 0.5) * DENSITY_DLAT, (cell[1] + 0.5) * DENSITY_DLON)


def slippy_tile(lat, lon, z=DENSITY_TILE_Z):
    n = 1 << z
    x = int(math.floor((lon + 180.0) / 360.0 * n))
    y = int(math.floor((1.0 - math.asinh(math.tan(math.radians(lat))) / math.pi) / 2.0 * n))
    return min(max(x, 0), n - 1), min(max(y, 0), n - 1)


def tile_id(x, y):
    return y * 65536 + x


def cell_tile(cell):
    return tile_id(*slippy_tile(*cell_center(cell)))


def raster_cells(points):
    """{клетка: заходов} по следу: точки и отрезки между ними с шагом
    ≤ DENSITY_STEP_M. Отрезок длиннее DENSITY_MAX_GAP_M или со скоростью выше
    MAX_KMH (прыжок GPS) не растеризуется — точка после него начинает заново.
    Заход — вход в клетку, отличную от предыдущей: петля через клетку дважды —
    два захода, стояние на месте — один."""
    visits = {}
    last_cell, prev = None, None
    for lat, lon, t, *_ in points:
        cell = density_cell(lat, lon)
        if prev is not None:
            dist = meters_between(prev[:2], (lat, lon))
            dt = t - prev[2]
            jump = dist > DENSITY_MAX_GAP_M or (dt > 0 and dist / dt * 3.6 > MAX_KMH) or (dt <= 0 and dist > 50)
            if jump:
                last_cell = None
            else:
                n = max(1, int(math.ceil(dist / DENSITY_STEP_M)))
                for k in range(1, n):
                    f = k / n
                    mid = density_cell(prev[0] + (lat - prev[0]) * f, prev[1] + (lon - prev[1]) * f)
                    if mid != last_cell:
                        visits[mid] = visits.get(mid, 0) + 1
                        last_cell = mid
        if cell != last_cell:
            visits[cell] = visits.get(cell, 0) + 1
            last_cell = cell
        prev = (lat, lon, t)
    return visits


def density_from_match(response, points):
    """Клетки куска — только если match принял его с нормальной уверенностью
    (хотя бы одно совпадение ≥ MIN_CONFIDENCE). Все точки куска идут в счёт,
    даже вне 25 м от дороги: «ездят, а дороги нет» живёт именно в них."""
    if not isinstance(response, dict) or response.get("code") != "Ok":
        return {}
    if not any((m.get("confidence") or 0) >= MIN_CONFIDENCE for m in response.get("matchings") or []):
        return {}
    return raster_cells(points)


def count_density(conn, cells, day):
    if not cells:
        return
    conn.executemany("""INSERT INTO traffic_density(tile, day, iy, ix, count, distinct_pieces)
                        VALUES(?, ?, ?, ?, ?, 1)
                        ON CONFLICT(tile, day, iy, ix) DO UPDATE SET count = count + excluded.count,
                            distinct_pieces = distinct_pieces + 1""",
                     [(cell_tile(cell), day, cell[0], cell[1], n) for cell, n in cells.items()])


def prune_density(conn, now):
    """Раз в сутки: дни старше 30 и, если таблица за потолком, старейшие дни."""
    row = conn.execute("SELECT value FROM traffic_meta WHERE key = 'density_pruned'").fetchone()
    if row is not None and now - row[0] < DENSITY_PRUNE_EVERY:
        return
    conn.execute("DELETE FROM traffic_density WHERE day <= ?", (day_number(now) - DENSITY_KEEP_DAYS,))
    while conn.execute("SELECT COUNT(*) FROM traffic_density").fetchone()[0] > DENSITY_MAX_ROWS:
        oldest = conn.execute("SELECT MIN(day) FROM traffic_density").fetchone()[0]
        if oldest is None:
            break
        conn.execute("DELETE FROM traffic_density WHERE day = ?", (oldest,))
    conn.execute("INSERT OR REPLACE INTO traffic_meta(key, value) VALUES('density_pruned', ?)", (now,))


def density_since(now):
    return day_number(now) - DENSITY_KEEP_DAYS + 1


def tile_cells(conn, now, tile):
    """{клетка: кусков за 30 дней} плитки z15."""
    rows = conn.execute("""SELECT iy, ix, SUM(distinct_pieces) FROM traffic_density
                           WHERE tile = ? AND day >= ? GROUP BY iy, ix""", (tile, density_since(now)))
    return {(iy, ix): pieces for iy, ix, pieces in rows}


def density_tile_ids(conn, now):
    return [row[0] for row in conn.execute("SELECT DISTINCT tile FROM traffic_density WHERE day >= ? ORDER BY tile",
                                           (density_since(now),))]


def density_tile_payload(x, y, cells, now):
    """JSON плитки для подложки панели: только клетки от DENSITY_PUBLISH_MIN
    кусков. Клетка — [dy, dx, кусков] от базы base = [iy0, ix0]; широта и
    долгота центра: ((iy0+dy+0.5)·dlat, (ix0+dx+0.5)·dlon)."""
    shown = sorted(((w, cell) for cell, w in cells.items() if w >= DENSITY_PUBLISH_MIN), reverse=True)
    trimmed = max(0, len(shown) - DENSITY_TILE_MAX_CELLS)
    shown = shown[:DENSITY_TILE_MAX_CELLS]
    if not shown:
        return None
    iy0 = min(c[0] for _, c in shown)
    ix0 = min(c[1] for _, c in shown)
    rows = sorted([cell[0] - iy0, cell[1] - ix0, w] for w, cell in shown)
    return {"v": DENSITY_VERSION, "z": DENSITY_TILE_Z, "x": x, "y": y, "generated": int(now),
            "days": DENSITY_KEEP_DAYS, "min_pieces": DENSITY_PUBLISH_MIN,
            "cell": {"m": DENSITY_CELL_M, "dlat": DENSITY_DLAT, "dlon": DENSITY_DLON},
            "base": [iy0, ix0], "trimmed": trimmed, "cells": rows}


def _same_tile(path, payload):
    """Плитка не переписывается, если изменилось только generated."""
    try:
        with open(path, encoding="utf-8") as f:
            old = json.load(f)
    except (OSError, ValueError):
        return False
    old["generated"] = payload["generated"]
    return old == payload


def write_density_tiles(conn, now, directory):
    """Плитки `{x}_{y}.json` и `index.json` в directory; плитки без клеток от
    порога и устаревшие файлы удаляются. Возвращает число плиток."""
    os.makedirs(directory, exist_ok=True)
    index, keep = [], {"index.json"}
    for tile in density_tile_ids(conn, now):
        x, y = tile % 65536, tile // 65536
        payload = density_tile_payload(x, y, tile_cells(conn, now, tile), now)
        if payload is None:
            continue
        name = f"{x}_{y}.json"
        keep.add(name)
        path = os.path.join(directory, name)
        if not _same_tile(path, payload):
            write_atomic(path, json.dumps(payload, separators=(",", ":")))
        index.append([x, y, len(payload["cells"]), max(c[2] for c in payload["cells"])])
    write_atomic(os.path.join(directory, "index.json"),
                 json.dumps({"v": DENSITY_VERSION, "z": DENSITY_TILE_Z, "generated": int(now),
                             "days": DENSITY_KEEP_DAYS, "min_pieces": DENSITY_PUBLISH_MIN, "tiles": index},
                            separators=(",", ":")))
    for name in os.listdir(directory):
        if name not in keep and name.endswith((".json", ".tmp")):
            os.unlink(os.path.join(directory, name))
    return len(index)


# --- Дороги для сравнения (файлы road2_{ряд}_{колонка}_{набор}.json, build_roads.py) ---

def road_tile_of(lat, lon):
    return (int(math.floor((lat + 90) / ROAD_TILE_DEGREES)), int(math.floor((lon + 180) / ROAD_TILE_DEGREES)))


def read_road_tile(row, col, directory=None):
    """[(класс, флаги, [(lat, lon)…])] тайла: улицы и дворовые проезды.
    Формат: [cls, flags, [lat, lon, dlat, dlon, …]] в 1e-5°, первая точка
    абсолютная, дальше приращения."""
    directory = directory or ROADS_DIR
    out = []
    for name in ROAD_SET_DRIVEN:
        path = os.path.join(directory, f"road2_{row}_{col}_{name}.json")
        try:
            with open(path, encoding="utf-8") as f:
                data = json.load(f)
        except (OSError, ValueError):
            continue
        for cls, flags, numbers in data.get("roads") or []:
            if len(numbers) < 4:
                continue
            la, lo = numbers[0], numbers[1]
            pts = [(la / 1e5, lo / 1e5)]
            for i in range(2, len(numbers) - 1, 2):
                la += numbers[i]
                lo += numbers[i + 1]
                pts.append((la / 1e5, lo / 1e5))
            out.append((cls, flags, pts))
    return out


def _weighted_median(pairs):
    pairs = sorted(pairs)
    half = sum(w for _, w in pairs) / 2.0
    run = 0.0
    for value, weight in pairs:
        run += weight
        if run >= half:
            return value
    return pairs[-1][0]


def density_hints(cells, roads, known=None, emit=None):
    """Подсказки по плотности. cells — {клетка: кусков за 30 дней} (любой
    вес), roads — [(класс, флаги, [(lat, lon)…])], known — (юг, запад, север,
    восток), где клетки загружены целиком (вне него «нет проездов» не значит
    ничего), emit — рамка, которой принадлежит `at` подсказки (чтобы тайлы не
    дублировали друг друга). Виды подсказок:

    shifted     — «дорога OSM смещена»: плотный коридор вдоль линии дороги
                  держится на |offset_m| ≥ 4 м ≥ 50 м подряд (offset_m > 0 —
                  слева по ходу линии, < 0 — справа);
    no_road     — «здесь ездят, а дороги нет»: вытянутый коридор > 60 м, в 15 м
                  от которого нет дороги;
    no_traffic  — «здесь не ездят»: дорога класса ≤ 5, ≥ 40 м без единого
                  проезда в 8 м, а по обе стороны в 60 м поток.
    """
    hot = {c: w for c, w in cells.items() if w >= HINT_MIN_PIECES}
    if not hot:
        return []
    centers = [cell_center(c) for c in hot]
    lat0 = sum(c[0] for c in centers) / len(centers)
    lon0 = sum(c[1] for c in centers) / len(centers)
    kx = math.cos(math.radians(lat0)) * LAT_METERS

    def to_xy(lat, lon):
        return ((lon - lon0) * kx, (lat - lat0) * LAT_METERS)

    def to_ll(x, y):
        return (lat0 + y / LAT_METERS, lon0 + x / kx)

    # Дороги, у которых есть что сравнивать: ломаная заходит в окрестность
    # плотной клетки. Остальные тысячи улиц не нужны ни в индексе, ни в памяти.
    area = 60.0
    interest = set()
    for lat, lon in centers:
        x, y = to_xy(lat, lon)
        bx, by = int(math.floor(x / area)), int(math.floor(y / area))
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                interest.add((bx + dx, by + dy))

    def touches_interest(xy):
        for i, (x, y) in enumerate(xy):
            if (int(math.floor(x / area)), int(math.floor(y / area))) in interest:
                return True
            if i + 1 < len(xy):
                length = math.hypot(xy[i + 1][0] - x, xy[i + 1][1] - y)
                for k in range(1, int(length // 30) + 1):
                    f = k * 30 / length
                    sx, sy = x + (xy[i + 1][0] - x) * f, y + (xy[i + 1][1] - y) * f
                    if (int(math.floor(sx / area)), int(math.floor(sy / area))) in interest:
                        return True
        return False

    kept = []
    for cls, flags, pts in roads:
        xy = [to_xy(*p) for p in pts]
        if len(xy) >= 2 and touches_interest(xy):
            cum = [0.0]
            for i in range(1, len(xy)):
                cum.append(cum[-1] + math.hypot(xy[i][0] - xy[i - 1][0], xy[i][1] - xy[i - 1][1]))
            kept.append((cls, flags, xy, cum))

    cell_size = 30.0
    grid = {}
    for ri, (_cls, _flags, xy, _cum) in enumerate(kept):
        for i in range(len(xy) - 1):
            (ax, ay), (bx, by) = xy[i], xy[i + 1]
            for gx in range(int(math.floor(min(ax, bx) / cell_size)), int(math.floor(max(ax, bx) / cell_size)) + 1):
                for gy in range(int(math.floor(min(ay, by) / cell_size)),
                                int(math.floor(max(ay, by) / cell_size)) + 1):
                    grid.setdefault((gx, gy), []).append((ri, i))

    def nearest(x, y, limit):
        """(дорога, вдоль, поперёк со знаком: + слева по ходу, расстояние)."""
        best = None
        seen = set()
        gx, gy = int(math.floor(x / cell_size)), int(math.floor(y / cell_size))
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                for ri, i in grid.get((gx + dx, gy + dy), ()):
                    if (ri, i) in seen:
                        continue
                    seen.add((ri, i))
                    xy, cum = kept[ri][2], kept[ri][3]
                    (ax, ay), (bx, by) = xy[i], xy[i + 1]
                    sx, sy = bx - ax, by - ay
                    seg = math.hypot(sx, sy)
                    if seg <= 0:
                        continue
                    t = max(0.0, min(1.0, ((x - ax) * sx + (y - ay) * sy) / (seg * seg)))
                    px, py = ax + sx * t, ay + sy * t
                    dist = math.hypot(x - px, y - py)
                    if dist > limit or (best is not None and dist >= best[3]):
                        continue
                    side = (sx * (y - ay) - sy * (x - ax)) / seg
                    best = (ri, cum[i] + seg * t, math.copysign(dist, side), dist)
        return best

    def point_on(ri, along):
        """(x, y, единичное направление) на дороге ri в along метрах от начала."""
        xy, cum = kept[ri][2], kept[ri][3]
        along = max(0.0, min(cum[-1], along))
        lo, hi = 0, len(cum) - 1
        while hi - lo > 1:
            mid = (lo + hi) // 2
            if cum[mid] <= along:
                lo = mid
            else:
                hi = mid
        seg = (cum[hi] - cum[lo]) or 1.0
        f = (along - cum[lo]) / seg
        (ax, ay), (bx, by) = xy[lo], xy[hi]
        return (ax + (bx - ax) * f, ay + (by - ay) * f, (bx - ax) / seg, (by - ay) / seg)

    def inside(lat, lon, box):
        return box is None or (box[0] <= lat <= box[2] and box[1] <= lon <= box[3])

    hints = []
    per_road, orphans = {}, {}
    for cell, w in hot.items():
        x, y = to_xy(*cell_center(cell))
        found = nearest(x, y, HINT_ROAD_NEAR_M)
        if found is None:
            orphans[cell] = (x, y, w)
        else:
            per_road.setdefault(found[0], []).append((found[1], found[2], w))
    per_cell = HINT_WINDOW_M / DENSITY_CELL_M
    for ri, entries in per_road.items():
        hints += _shifted_runs(ri, sorted(entries), per_cell, kept, point_on, to_ll, emit, inside)
    hints += _corridors_without_road(orphans, to_ll, emit, inside)
    hints += _quiet_roads(cells, kept, to_ll, to_xy, known, emit, inside, point_on)
    seen, out = set(), []
    for hint in hints:
        key = (hint["kind"], round(hint["at"][0], 5), round(hint["at"][1], 5))
        if key not in seen:
            seen.add(key)
            out.append(hint)
    out.sort(key=lambda h: (h["kind"], -h["pieces"], h["at"]))
    counts, final = {}, []
    for hint in out:
        counts[hint["kind"]] = counts.get(hint["kind"], 0) + 1
        if counts[hint["kind"]] <= HINT_MAX_PER_KIND:
            final.append(hint)
    return final


def _shifted_runs(ri, entries, per_cell, kept, point_on, to_ll, emit, inside):
    """Поперечный профиль вдоль дороги окнами по 10 м шагом 5 м; смещение окна
    — среднее положение клеток профиля не слабее 0,3 от пика (на широкой
    дороге с потоками обеих сторон оно около нуля, на коридоре со сдвигом —
    сам сдвиг). Серия окон со сдвигом ≥ 4 м одного знака длиннее 50 м — подсказка."""
    alongs = [e[0] for e in entries]
    windows = []
    a = alongs[0]
    while a <= alongs[-1] + 1e-9:
        lo = bisect.bisect_left(alongs, a - HINT_WINDOW_M / 2)
        hi = bisect.bisect_right(alongs, a + HINT_WINDOW_M / 2)
        profile = {}
        for _along, lateral, w in entries[lo:hi]:
            profile.setdefault(int(round(lateral / DENSITY_CELL_M)), []).append((lateral, w))
        crossing = {b: sum(w for _l, w in v) / per_cell for b, v in profile.items()}
        if crossing:
            peak = max(crossing.values())
            if peak >= HINT_MIN_PIECES:
                core = [(l_, w) for b, v in profile.items() if crossing[b] >= 0.3 * peak for l_, w in v]
                total = sum(w for _l, w in core)
                mean = sum(l_ * w for l_, w in core) / total
                spread = math.sqrt(sum(w * (l_ - mean) ** 2 for l_, w in core) / total)
                if spread <= HINT_CORRIDOR_WIDTH_M / 2:
                    windows.append((a, mean, peak))
        a += HINT_STEP_M
    out = []

    def close(run):
        if len(run) < 2:
            return
        length = run[-1][0] - run[0][0] + HINT_WINDOW_M
        if length < HINT_SHIFT_RUN_M:
            return
        offset = _weighted_median([(o, 1.0) for _a, o, _p in run])
        pieces = int(_weighted_median([(p, 1.0) for _a, _o, p in run]))
        step = max(1, int(math.ceil(len(run) / HINT_LINE_POINTS)))
        line, road_line = [], []
        for a_, o_, _p in run[::step]:
            px, py, dx_, dy_ = point_on(ri, a_)
            road_line.append([round(c, 6) for c in to_ll(px, py)])
            line.append([round(c, 6) for c in to_ll(px - dy_ * o_, py + dx_ * o_)])
        mid = line[len(line) // 2]
        if inside(mid[0], mid[1], emit):
            out.append({"kind": "shifted", "at": mid, "line": line, "road_line": road_line,
                        "offset_m": round(offset * 2) / 2, "length_m": int(round(length)),
                        "pieces": pieces, "road_class": kept[ri][0]})

    run = []
    for window in windows:
        if abs(window[1]) < HINT_SHIFT_MIN_M:
            close(run)
            run = []
            continue
        if run and (window[0] - run[-1][0] > 2 * HINT_STEP_M + 1e-9 or window[1] * run[-1][1] < 0
                    or abs(window[1] - run[-1][1]) > 2.5):
            close(run)
            run = []
        run.append(window)
    close(run)
    return out


def _corridors_without_road(orphans, to_ll, emit, inside):
    """Плотные клетки без дороги в 15 м → вытянутые коридоры длиннее 60 м."""
    if not orphans:
        return []
    reach = 3
    parent = {c: c for c in orphans}

    def find(c):
        while parent[c] != c:
            parent[c] = parent[parent[c]]
            c = parent[c]
        return c

    for (iy, ix) in orphans:
        for dy in range(-reach, reach + 1):
            for dx in range(-reach, reach + 1):
                other = (iy + dy, ix + dx)
                if other in orphans:
                    parent[find(other)] = find((iy, ix))
    groups = {}
    for c in orphans:
        groups.setdefault(find(c), []).append(c)
    out = []
    for members in groups.values():
        if len(members) < HINT_NO_ROAD_RUN_M / DENSITY_CELL_M:
            continue
        pts = [orphans[c] for c in members]
        total = sum(p[2] for p in pts)
        mx = sum(p[0] * p[2] for p in pts) / total
        my = sum(p[1] * p[2] for p in pts) / total
        cxx = sum(p[2] * (p[0] - mx) ** 2 for p in pts) / total
        cyy = sum(p[2] * (p[1] - my) ** 2 for p in pts) / total
        cxy = sum(p[2] * (p[0] - mx) * (p[1] - my) for p in pts) / total
        theta = 0.5 * math.atan2(2 * cxy, cxx - cyy)
        ux, uy = math.cos(theta), math.sin(theta)
        bins = {}
        for x, y, w in pts:
            t = (x - mx) * ux + (y - my) * uy
            s = -(x - mx) * uy + (y - my) * ux
            bins.setdefault(int(math.floor(t / 10.0)), []).append((t, s, w))
        best, run = [], []
        for b in sorted(bins):
            if run and b != run[-1] + 1:
                run = []
            run.append(b)
            if len(run) > len(best):
                best = list(run)
        if len(best) * 10.0 < HINT_NO_ROAD_RUN_M:
            continue
        centroids, crossings, off_axis = [], [], []
        for b in best:
            items = bins[b]
            sw = sum(w for _t, _s, w in items)
            t_ = sum(t * w for t, _s, w in items) / sw
            s_ = sum(s * w for _t, s, w in items) / sw
            centroids.append((t_, s_))
            crossings.append(sw / (10.0 / DENSITY_CELL_M))
            off_axis += [(abs(s - s_), w) for _t, s, w in items]
        if sum(w for d, w in off_axis if d <= HINT_CORRIDOR_WIDTH_M) < 0.9 * sum(w for _d, w in off_axis):
            continue
        step = max(1, int(math.ceil(len(centroids) / HINT_LINE_POINTS)))
        line = [[round(c, 6) for c in to_ll(mx + t * ux - s * uy, my + t * uy + s * ux)]
                for t, s in centroids[::step]]
        length = centroids[-1][0] - centroids[0][0] + 10.0
        mid = line[len(line) // 2]
        if inside(mid[0], mid[1], emit):
            out.append({"kind": "no_road", "at": mid, "line": line, "length_m": int(round(length)),
                        "pieces": int(_weighted_median([(c, 1.0) for c in crossings]))})
    return out


def _quiet_roads(cells, kept, to_ll, to_xy, known, emit, inside, point_on):
    """Дороги класса ≤ 5 без единого проезда на участке ≥ 40 м при потоке по
    обе стороны. Участок вне known — «неизвестно», а не «пусто»."""
    out = []
    step = 10.0
    reach = int(math.ceil(HINT_NO_TRAFFIC_RADIUS_M / DENSITY_CELL_M)) + 1
    for ri, (cls, flags, _xy, cum) in enumerate(kept):
        if cls > HINT_NO_TRAFFIC_MAX_CLASS or flags & ROAD_FLAG_TUNNEL:
            continue
        flows = []
        a = 0.0
        while a <= cum[-1]:
            px, py = point_on(ri, a)[:2]
            lat, lon = to_ll(px, py)
            if not inside(lat, lon, known):
                flows.append(None)
            else:
                iy, ix = density_cell(lat, lon)
                best = 0
                for dy in range(-reach, reach + 1):
                    for dx in range(-reach, reach + 1):
                        w = cells.get((iy + dy, ix + dx))
                        if w:
                            cx, cy = to_xy(*cell_center((iy + dy, ix + dx)))
                            if math.hypot(cx - px, cy - py) <= HINT_NO_TRAFFIC_RADIUS_M + 1.0:
                                best = max(best, w)
                flows.append(best)
            a += step
        near = int(HINT_NO_TRAFFIC_NEIGHBOUR_M / step)
        i = 0
        while i < len(flows):
            if flows[i] != 0:
                i += 1
                continue
            j = i
            while j + 1 < len(flows) and flows[j + 1] == 0:
                j += 1
            length = (j - i + 1) * step
            before = [f for f in flows[max(0, i - near):i] if f is not None]
            after = [f for f in flows[j + 1:j + 1 + near] if f is not None]
            if (length >= HINT_NO_TRAFFIC_RUN_M and before and after
                    and max(before) >= HINT_MIN_PIECES and max(after) >= HINT_MIN_PIECES):
                idx = list(range(i, j + 1))
                pick = idx[::max(1, int(math.ceil(len(idx) / HINT_LINE_POINTS)))]
                line = [[round(c, 6) for c in to_ll(*point_on(ri, k * step)[:2])] for k in pick]
                mid = line[len(line) // 2]
                if inside(mid[0], mid[1], emit):
                    out.append({"kind": "no_traffic", "at": mid, "line": line, "length_m": int(round(length)),
                                "pieces": min(max(before), max(after)), "road_class": cls})
            i = j + 1
    return out


def road_boxes(row, col, margin_m=120.0):
    """(known, own): рамка тайла дорог с запасом margin_m и сама рамка,
    (юг, запад, север, восток)."""
    south, west = row * ROAD_TILE_DEGREES - 90, col * ROAD_TILE_DEGREES - 180
    dlat = margin_m / LAT_METERS
    dlon = margin_m / (LAT_METERS * math.cos(math.radians(south + ROAD_TILE_DEGREES / 2)))
    own = (south, west, south + ROAD_TILE_DEGREES, west + ROAD_TILE_DEGREES)
    return (own[0] - dlat, own[1] - dlon, own[2] + dlat, own[3] + dlon), own


def build_density_hints(conn, now, read_roads=None, budget=DENSITY_BUDGET, clock=time.monotonic):
    """Подсказки по всей плотности: по тайлам дорог, где есть плотные клетки.
    Возвращает (подсказки, полно ли): при исчерпанном budget — то, что успели,
    с complete=False (панель покажет «неполный пересчёт»)."""
    read_roads = read_roads or read_road_tile
    deadline = clock() + budget
    heavy = {}
    for tile in density_tile_ids(conn, now):
        for cell, w in tile_cells(conn, now, tile).items():
            if w >= HINT_MIN_PIECES:
                key = road_tile_of(*cell_center(cell))
                heavy[key] = heavy.get(key, 0) + w
    cache, road_cache = {}, {}

    def cells_in(box):
        south, west, north, east = box
        x0, y1 = slippy_tile(south, west)
        x1, y0 = slippy_tile(north, east)
        merged = {}
        for ty in range(y0, y1 + 1):
            for tx in range(x0, x1 + 1):
                tid = tile_id(tx, ty)
                if tid not in cache:
                    if len(cache) > 80:
                        cache.clear()
                    cache[tid] = tile_cells(conn, now, tid)
                for cell, w in cache[tid].items():
                    lat, lon = cell_center(cell)
                    if south <= lat <= north and west <= lon <= east:
                        merged[cell] = w
        return merged

    def roads_around(row, col):
        out = []
        for r in range(row - 1, row + 2):
            for c in range(col - 1, col + 2):
                if (r, c) not in road_cache:
                    if len(road_cache) > 30:
                        road_cache.clear()
                    road_cache[(r, c)] = read_roads(r, c)
                out += road_cache[(r, c)]
        seen, unique = set(), []
        for road in out:
            key = (road[0], road[2][0], len(road[2]))
            if key not in seen:
                seen.add(key)
                unique.append(road)
        return unique

    hints, complete = [], True
    for (row, col), _weight in sorted(heavy.items(), key=lambda kv: (-kv[1], kv[0])):
        if clock() >= deadline:
            complete = False
            break
        known, own = road_boxes(row, col)
        hints += density_hints(cells_in(known), roads_around(row, col), known=known, emit=own)
    return hints, complete


def density_due(conn, now):
    row = conn.execute("SELECT value FROM traffic_meta WHERE key = 'density_built'").fetchone()
    return row is None or now - row[0] >= DENSITY_EVERY


def write_density(conn, now, directory, hints_path=None, roads_dir=None):
    """Плитки плотности и density_hints.json (если задан путь). Возвращает
    (плиток, подсказок или None)."""
    tiles = write_density_tiles(conn, now, directory)
    count = None
    if hints_path:
        reader = (lambda r, c: read_road_tile(r, c, roads_dir)) if roads_dir else None
        hints, complete = build_density_hints(conn, now, read_roads=reader)
        body = json.dumps({"v": DENSITY_VERSION, "generated": int(now), "days": DENSITY_KEEP_DAYS,
                           "complete": complete, "min_pieces": HINT_MIN_PIECES, "hints": hints},
                          separators=(",", ":"), ensure_ascii=False)
        write_atomic(hints_path, body)
        count = len(hints)
    conn.execute("INSERT OR REPLACE INTO traffic_meta(key, value) VALUES('density_built', ?)", (now,))
    conn.commit()
    return tiles, count


DEMO_PATH = "/opt/radarmap/api/traffic_demo.json"


def demo_edges(now, path=DEMO_PATH):
    """Рёбра показа [(ulat, ulon, vlat, vlon, level, kmh, model_kmh)] или []."""
    try:
        with open(path, encoding="utf-8") as f:
            demo = json.load(f)
        written = os.path.getmtime(path)
    except FileNotFoundError:
        return []
    except (OSError, ValueError) as error:
        print(f"показ пробки: файл не читается — {error}", file=sys.stderr)
        return []
    expires = demo.get("expires") if isinstance(demo, dict) else None
    if isinstance(expires, bool) or not isinstance(expires, (int, float)) or not math.isfinite(expires):
        return []
    if now >= min(expires, written + tc.DEMO_MAX_SECONDS):
        return []
    edges = demo.get("edges")
    out = []
    for e in edges if isinstance(edges, list) else []:
        if (isinstance(e, list) and len(e) == 7 and e[4] in (1, 2, 3)
                and all(isinstance(x, (int, float)) for x in e)):
            out.append(tuple(e))
    return out


def merge_demo(edges, demo):
    """Показ поверх настоящих рёбер: то же ребро (u→v по координатам) — из показа."""
    if not demo:
        return edges
    key = lambda e: (round(e[0], 5), round(e[1], 5), round(e[2], 5), round(e[3], 5))
    taken = {key(e) for e in demo}
    return [e for e in edges if key(e) not in taken] + list(demo)


def run(conn, now, matcher=osrm_match, out_path=OUT_PATH, typical_dir=TYPICAL_DIR, profile_path=PROFILE_PATH,
        demo_path=DEMO_PATH, movements_path=None, density_dir=None, density_hints_path=None, roads_dir=None):
    """Один прогон без замка и печати (main и тесты). Возвращает (кусков,
    отрезков, рёбер в now.json, переписано файлов «обычно» или None)."""
    schema(conn)
    pieces, segments = process(conn, now, matcher=matcher)
    prune(conn, now)
    edges = aggregate(conn, now)
    published = merge_demo(edges, demo_edges(now, demo_path))
    # now.json — для вышедших сборок, now2.json — для новых.
    chain_path = os.path.join(os.path.dirname(out_path), CHAIN_NAME)
    for path, content in ((out_path, payload(published, now)), (chain_path, chain_payload(published, now))):
        body = json.dumps(content, separators=(",", ":"))
        write_atomic(path, body)
        write_gzip_copy(path, body)
    mark_shared(conn, now)
    typical = None
    if typical_due(conn, now):
        maintain_profile(conn, now)
        typical = write_typical(conn, now, directory=typical_dir)
    if profile_due(conn, now):
        count, trimmed = write_profile_json(conn, now, profile_path)
        if trimmed:
            print(f"profile.json: ПОТОЛОК {tc.PROFILE_JSON_MAX_GZIP // 1024} КБ gzip — обрезано рёбер {trimmed}",
                  file=sys.stderr)
    if movements_path and movements_due(conn, now):
        write_movements(conn, now, movements_path)
    if density_dir and density_due(conn, now):
        write_density(conn, now, density_dir, density_hints_path, roads_dir)
    return pieces, segments, len(edges), typical


def main():
    only_density = "--density" in sys.argv[1:]
    # Прогон, затянувшийся дольше 2 минут (OSRM тормозит), не должен
    # встретиться со следующим: второй взял бы те же ждущие куски до их
    # удаления первым и сложил бы их в профиль дважды — порог «пяти кусков»
    # набирался бы вдвое быстрее.
    with open(LOCK_PATH, "w") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            print(f"{time.strftime('%Y-%m-%dT%H:%M:%S')} прошлый прогон ещё идёт — пропуск")
            return
        now = time.time()
        conn = sqlite3.connect(DB_PATH, timeout=5)
        conn.execute("PRAGMA busy_timeout = 5000")
        conn.execute("PRAGMA synchronous = NORMAL")
        try:
            if only_density:
                schema(conn)
                write_density(conn, now, DENSITY_DIR, DENSITY_HINTS_PATH, ROADS_DIR)
                print(f"{time.strftime('%Y-%m-%dT%H:%M:%S')} плотность опубликована")
                return
            pieces, segments, edges, typical = run(conn, now, movements_path=MOVEMENTS_PATH,
                                                   density_dir=DENSITY_DIR,
                                                   density_hints_path=DENSITY_HINTS_PATH, roads_dir=ROADS_DIR)
        finally:
            conn.close()
    note = "" if typical is None else f", «обычно» файлов переписано {typical}"
    print(f"{time.strftime('%Y-%m-%dT%H:%M:%S')} кусков {pieces}, отрезков {segments}, рёбер в выходе {edges}{note}")


if __name__ == "__main__":
    main()
