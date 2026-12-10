#!/usr/bin/env python3
"""telegram_publish.py — подтверждённые треноги и посты в Telegram-канал.

Водители уже сидят в Telegram-чатах «где стоят» и переписывают друг у друга
точки руками. Наш сервер знает их раньше и точнее: отметка, которую
подтвердили ДВА НЕЗАВИСИМЫХ водителя (другое устройство И другой адрес — тот
же критерий, что у api.confirmed_independently, голос из бота отметке
приложения не свидетель), и есть то, что стоит публиковать. Канал —
бесплатный приток туда, где люди уже есть, и честный: только подтверждённое,
ничего из слухов. Погасла отметка (скрыта, «уже нет», истекла) — её строка в
посте становится «уже нет», погасли все — пост удаляется.

ПРИВАТНОСТЬ. В канал уходит: город, тип, адрес (если есть в наших адресных
клетках) или координаты, округлённые до 4 знаков (~10 м), число подтвердивших
и время, округлённое до 5 минут. НИКОГДА: device, ip, точное время с
секундами, кто отметил. Выборка не читает колонок device/ip вовсе — утечка
невозможна по построению, а тест ещё и грепает сообщения.

Идемпотентность: отправленные id лежат в отдельной telegram.db (таблица
telegram_posted); повторный запуск, упавший прогон, крон дважды — ничего не
шлют второй раз. Отметка помечается отправленной только после ответа API.
Там же — строка отметки в посте и gone_at: погасшая убирается из поста один
раз, после ответа Telegram.

Конфиг: /opt/radarmap/telegram.conf, строки `token=…` и `chat_id=…`
(создаёт владелец; в git не лежит). Нет конфига — выход 0 с сообщением:
крон не должен краснеть из-за ещё не созданного канала. Токен может быть
тем же, что у бота владельца (`tg_token` в admin.conf, см. notify.py), но
chat_id здесь — ПУБЛИЧНЫЙ КАНАЛ («@radarmap_uz», бот — его администратор),
а не личный чат владельца: конфиг разведён намеренно, чтобы отметки
водителей не могли уйти не туда из-за одной опечатки.

Запуск:
    python3 telegram_publish.py --dry-run             # печатает, не шлёт
    python3 telegram_publish.py                       # крон, раз в 5 минут
Тесты (без сети):
    python3 test_telegram_publish.py
"""
import argparse
import json
import math
import os
import sqlite3
import sys
import time
import urllib.error
import urllib.request

DEFAULT_CONFIG = "/opt/radarmap/telegram.conf"
DEFAULT_REPORTS_DB = "/opt/radarmap/api/reports.db"
DEFAULT_TELEGRAM_DB = "/opt/radarmap/api/telegram.db"
#: Адресные клетки (road2_<key>_a.json), как их кладёт publish_roads.sh.
DEFAULT_ROADS_DIR = "/opt/radarmap/www/roads"

#: Какие типы публикуются. ДТП — нет: это не то, ради чего канал.
KINDS = {"radar": "радар", "tripod": "тренога", "post": "пост ДПС"}
#: Сколько независимых подтверждений нужно. Одно — порог самого api (так
#: читает /city бота); канал публичный — ему двое (CHANNEL_MIN_CONFIRMATIONS).
MIN_CONFIRMATIONS = 1
CHANNEL_MIN_CONFIRMATIONS = 2
#: Независимый лайк (алиасы v — votes, r — reports) — та же строка, что
#: api.INDEPENDENT_VOTE_SQL (тест сверяет): голос из бота («tg-…») — свидетель
#: только отметкам бота.
INDEPENDENT_VOTE_SQL = ("v.device != r.device AND v.ip != '' AND v.ip != r.ip "
                        "AND (v.ip NOT LIKE 'tg-%' OR r.ip LIKE 'tg-%')")
#: То же без голосов бота: канал и маршрутизатор берут отметку бота,
#: подтверждённую только ботами, лишь с хотя бы одним таким голосом.
INDEPENDENT_APP_VOTE_SQL = INDEPENDENT_VOTE_SQL + " AND v.ip NOT LIKE 'tg-%'"
#: Окно выборки: отметка старше — не новость. Крон ходит каждые 5 минут,
#: подтверждение приходит через полчаса-час после отметки.
LOOKBACK_MINUTES = 180
#: Время в канале — местное (UTC+5) и с точностью до 5 минут.
TZ_OFFSET = 5 * 3600
TIME_STEP = 300
#: Координаты — 4 знака (~10 м): достаточно, чтобы найти, и не точнее, чем
#: нужно, чтобы не превращать канал в журнал чьих-то проездов.
COORD_DIGITS = 4
#: Дальше этого от крупного города — «трасса»: «Джизак, 40 км».
CITY_RADIUS_KM = 25
#: Адрес берём, если дом не дальше этого от точки.
ADDRESS_MAX_METERS = 150.0
#: Отметок в одном сообщении: Telegram режет на 4096 символов.
PER_MESSAGE = 15

#: Крупные города: ближайший даёт заголовок. Координаты центров.
CITIES = (
    ("Ташкент", 41.3111, 69.2797), ("Самарканд", 39.6542, 66.9597),
    ("Бухара", 39.7747, 64.4286), ("Наманган", 40.9983, 71.6726),
    ("Андижан", 40.7821, 72.3442), ("Фергана", 40.3864, 71.7864),
    ("Нукус", 42.4531, 59.6103), ("Карши", 38.8606, 65.7891),
    ("Термез", 37.2242, 67.2783), ("Ургенч", 41.5500, 60.6333),
    ("Джизак", 40.1158, 67.8422), ("Навои", 40.0844, 65.3792),
    ("Гулистан", 40.4897, 68.7842),
)
M_PER_DEG_LAT = 111_320.0
ADDRESS_DEGREES = 0.5
ADDRESS_SCALE = 1e5


def distance(lat1, lon1, lat2, lon2):
    kx = M_PER_DEG_LAT * math.cos(math.radians((lat1 + lat2) / 2))
    return math.hypot((lat2 - lat1) * M_PER_DEG_LAT, (lon2 - lon1) * kx)


# --- конфиг ----------------------------------------------------------------

def read_config(path):
    """{token, chat_id} или None — нет файла или в нём нет обоих полей."""
    try:
        with open(path, encoding="utf-8") as handle:
            lines = handle.read().splitlines()
    except OSError:
        return None
    conf = {}
    for line in lines:
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        conf[key.strip()] = value.strip()
    if not conf.get("token") or not conf.get("chat_id"):
        return None
    return {"token": conf["token"], "chat_id": conf["chat_id"]}


# --- выборка ---------------------------------------------------------------

def select_confirmed(conn, *, now, lookback_minutes=LOOKBACK_MINUTES,
                     min_confirmations=MIN_CONFIRMATIONS, need_app=False):
    """Живые отметки нужных типов за окно, подтверждённые независимо.

    Подтверждение — лайк с ДРУГОГО устройства и ДРУГОГО адреса (ровно как
    api.confirmed_independently); считаем РАЗНЫЕ адреса. Из таблицы не
    берутся ни device, ни ip: их просто нет в результате. need_app (канал) —
    нужен хотя бы один голос не из бота: отметка бота, подтверждённая только
    ботами, на карте подтверждена, но в канал не идёт.
    """
    since = now - lookback_minutes * 60
    placeholders = ",".join("?" for _ in KINDS)
    rows = conn.execute(
        f"""SELECT r.id, r.lat, r.lon, r.type, r.created,
                   (SELECT COUNT(DISTINCT v.ip) FROM votes v
                     WHERE v.report_id = r.id AND v.value = 1 AND v.stale = 0
                       AND {INDEPENDENT_VOTE_SQL})
                   AS confirmations,
                   EXISTS(SELECT 1 FROM votes v
                     WHERE v.report_id = r.id AND v.value = 1 AND v.stale = 0
                       AND {INDEPENDENT_APP_VOTE_SQL}) AS by_app
            FROM reports r
            WHERE r.active = 1 AND r.expires > ? AND r.created >= ? AND r.created <= ?
              AND r.type IN ({placeholders})
            ORDER BY r.created""",
        (now, since, now, *KINDS)).fetchall()
    return [{"id": int(r[0]), "lat": float(r[1]), "lon": float(r[2]), "type": r[3],
             "created": float(r[4]), "confirmations": int(r[5] or 0)}
            for r in rows if int(r[5] or 0) >= min_confirmations and (r[6] or not need_app)]


# --- адреса ----------------------------------------------------------------

def address_key(lat, lon):
    return (f"{int(math.floor((lat + 90) / ADDRESS_DEGREES))}_"
            f"{int(math.floor((lon + 180) / ADDRESS_DEGREES))}")


def nearest_address(roads_dir, lat, lon, max_meters=ADDRESS_MAX_METERS):
    """«улица, дом» из нашей адресной клетки или None. Формат — как пишет
    build_roads.addresses_by_cell: улицы, номера, координаты дельтами 1e-5°."""
    if not roads_dir:
        return None
    path = os.path.join(roads_dir, f"road2_{address_key(lat, lon)}_a.json")
    try:
        with open(path, encoding="utf-8") as handle:
            cell = json.load(handle)
    except (OSError, ValueError):
        return None
    return nearest_in_cell(cell, lat, lon, max_meters)


def nearest_in_cell(cell, lat, lon, max_meters=ADDRESS_MAX_METERS):
    """Тот же поиск по уже прочитанной клетке. Бот (telegram_bot.py) держит
    клетки в памяти: ему адрес нужен на каждую строку «что рядом», а клетка
    Ташкента — мегабайты."""
    if not isinstance(cell, dict):
        return None
    best, best_meters = None, max_meters
    for street in cell.get("streets") or []:
        numbers, packed = street.get("h") or [], street.get("p") or []
        ilat = ilon = 0
        for index, number in enumerate(numbers):
            if 2 * index + 1 >= len(packed):
                break
            ilat += packed[2 * index]
            ilon += packed[2 * index + 1]
            meters = distance(lat, lon, ilat / ADDRESS_SCALE, ilon / ADDRESS_SCALE)
            if meters < best_meters:
                best_meters = meters
                best = f"{street.get('n', '')}, {number}".strip(", ")
    return best or None


# --- текст -----------------------------------------------------------------

def nearest_city(lat, lon):
    """(город, км до центра). Дальше CITY_RADIUS_KM заголовок скажет «Джизак,
    40 км» — трасса, а не город."""
    name, best = None, None
    for city, clat, clon in CITIES:
        km = distance(lat, lon, clat, clon) / 1000
        if best is None or km < best:
            name, best = city, km
    return name, best


def city_label(lat, lon):
    name, km = nearest_city(lat, lon)
    return name if km <= CITY_RADIUS_KM else f"{name}, {int(round(km))} км"


def drivers(count):
    return "водителем" if count == 1 else "водителями"


def local_time(created):
    """ЧЧ:ММ по Ташкенту, округлённое ВНИЗ до 5 минут."""
    rounded = int(created // TIME_STEP) * TIME_STEP
    return time.strftime("%H:%M", time.gmtime(rounded + TZ_OFFSET))


def osm_link(lat, lon):
    return (f"https://www.openstreetmap.org/?mlat={lat:.{COORD_DIGITS}f}"
            f"&mlon={lon:.{COORD_DIGITS}f}#map=17/{lat:.{COORD_DIGITS}f}/{lon:.{COORD_DIGITS}f}")


def line_for(report, address=None):
    """Одна отметка — одна строка. Адрес есть — он; нет — координаты, и
    ссылка на карту в любом случае второй строкой."""
    lat = round(report["lat"], COORD_DIGITS)
    lon = round(report["lon"], COORD_DIGITS)
    where = address or f"{lat:.{COORD_DIGITS}f}, {lon:.{COORD_DIGITS}f}"
    count = report["confirmations"]
    return (f"📍 {city_label(report['lat'], report['lon'])} · {KINDS.get(report['type'], report['type'])}"
            f" · {where} · подтверждена {count} {drivers(count)} · {local_time(report['created'])}"
            f"\n{osm_link(lat, lon)}")


def group_by_city(reports):
    """{город: [отметки]} в порядке первого появления; внутри — по времени."""
    groups = {}
    for report in sorted(reports, key=lambda r: (r["created"], r["id"])):
        groups.setdefault(city_label(report["lat"], report["lon"]), []).append(report)
    return groups


def messages(reports, roads_dir=None, per_message=PER_MESSAGE):
    """[(текст, [id отметок])] — одно сообщение на город (длинный список
    режется на куски по per_message)."""
    out = []
    for _city, items in group_by_city(reports).items():
        for start in range(0, len(items), per_message):
            chunk = items[start:start + per_message]
            lines = [line_for(r, nearest_address(roads_dir, r["lat"], r["lon"])) for r in chunk]
            out.append(("\n\n".join(lines), [r["id"] for r in chunk]))
    return out


# --- отправка и журнал -----------------------------------------------------

#: Сколько часов после отправки следим, не погасли ли отметки поста: радар и
#: тренога живут не дольше 10 ч, пост — 6 ч; удалить своё Telegram даёт 48 ч.
TRACK_HOURS = 24
#: Погасшая отметка в посте — первая строка без ссылки, с этой пометкой.
GONE_MARK = "✖️ уже нет · "


def ensure_posted_table(conn):
    conn.execute("""CREATE TABLE IF NOT EXISTS telegram_posted(
        report_id INTEGER PRIMARY KEY,
        posted_at REAL NOT NULL,
        chat_id TEXT NOT NULL,
        message_id INTEGER)""")
    # line и pos — чтобы пересобрать пост, когда отметка погасла; gone_at —
    # погасшая уже убрана из поста (идемпотентность правок).
    have = {row[1] for row in conn.execute("PRAGMA table_info(telegram_posted)")}
    for column, kind in (("line", "TEXT"), ("pos", "INTEGER"), ("gone_at", "REAL")):
        if column not in have:
            try:
                conn.execute(f"ALTER TABLE telegram_posted ADD COLUMN {column} {kind}")
            except sqlite3.OperationalError as error:
                # Соседний прогон успел добавить колонку между PRAGMA и ALTER.
                if "duplicate column" not in str(error):
                    raise
    conn.commit()


def already_posted(conn):
    return {row[0] for row in conn.execute("SELECT report_id FROM telegram_posted")}


def mark_posted(conn, report_ids, chat_id, message_id, now, lines=None):
    """Строки поста в журнал. message_id = None — намерение: пишется ДО
    отправки, и упавший между отправкой и записью прогон не шлёт пост второй
    раз (лучше потерять пост, чем оставить в канале вечную копию)."""
    lines = lines or [None] * len(report_ids)
    conn.executemany(
        "INSERT OR IGNORE INTO telegram_posted(report_id, posted_at, chat_id, message_id, line, pos) "
        "VALUES(?,?,?,?,?,?)",
        [(rid, now, str(chat_id), message_id, line, pos)
         for pos, (rid, line) in enumerate(zip(report_ids, lines))])
    conn.commit()


def set_message_id(conn, report_ids, message_id):
    conn.executemany("UPDATE telegram_posted SET message_id = ? WHERE report_id = ?",
                     [(message_id, rid) for rid in report_ids])
    conn.commit()


def forget_intent(conn, report_ids):
    conn.executemany("DELETE FROM telegram_posted WHERE report_id = ? AND message_id IS NULL",
                     [(rid,) for rid in report_ids])
    conn.commit()


class TelegramError(RuntimeError):
    """Telegram ответил ok=false; description — его объяснение."""


def telegram_call(token, method, payload, timeout=30):
    """Метод Bot API. Возвращает result; TelegramError — отказ, OSError — сеть."""
    request = urllib.request.Request(f"https://api.telegram.org/bot{token}/{method}",
                                     data=json.dumps(payload).encode(),
                                     headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            answer = json.load(response)
    except urllib.error.HTTPError as error:
        try:
            answer = json.load(error)
        except ValueError:
            raise TelegramError(f"HTTP {error.code}") from None
    if not answer.get("ok"):
        raise TelegramError(str(answer.get("description") or answer))
    return answer.get("result")


def send_message(token, chat_id, text, timeout=30):
    """Bot API sendMessage. Возвращает message_id; исключение — не дошло."""
    result = telegram_call(token, "sendMessage", {"chat_id": chat_id, "text": text,
                                                   "disable_web_page_preview": True}, timeout)
    return int((result or {}).get("message_id") or 0)


def gone_line(line):
    """Строка погасшей отметки: первая строка без значка и ссылки."""
    head = line.split("\n", 1)[0]
    return GONE_MARK + (head[len("📍 "):] if head.startswith("📍 ") else head)


def report_states(conn, report_ids, now):
    """{id: "live" | "gone" | "merged"}: скрытая, истёкшая и стёртая — gone;
    влитая в соседнюю (closed = merged) — merged, её строку просто убираем:
    сама засада никуда не делась."""
    states = {rid: "gone" for rid in report_ids}
    marks = ",".join("?" for _ in report_ids)
    for rid, active, expires, closed in conn.execute(
            f"SELECT id, active, expires, COALESCE(closed, '') FROM reports WHERE id IN ({marks})",
            list(report_ids)):
        if active and expires > now:
            states[rid] = "live"
        elif closed == "merged":
            states[rid] = "merged"
    return states


def _harmless(error, *needles):
    text = str(error).lower()
    return any(needle in text for needle in needles)


def close_gone(reports, journal, config, *, now, caller=telegram_call, dry_run=False, out=sys.stdout):
    """Посты, где отметка погасла: правим (строка «уже нет»), а погасли все —
    удаляем. Сделанное помечается gone_at только после ответа Telegram, так
    что повтор прогона ничего не правит дважды. Возвращает число правок."""
    rows = journal.execute(
        "SELECT chat_id, message_id, report_id, line, gone_at FROM telegram_posted "
        "WHERE posted_at > ? AND message_id > 0 AND line IS NOT NULL ORDER BY chat_id, message_id, pos",
        (now - TRACK_HOURS * 3600,)).fetchall()
    posts = {}
    for chat_id, message_id, rid, line, gone_at in rows:
        posts.setdefault((chat_id, message_id), []).append((rid, line, gone_at))
    done = 0
    for (chat_id, message_id), items in posts.items():
        open_ids = [rid for rid, _, gone_at in items if gone_at is None]
        if not open_ids:
            continue
        states = report_states(reports, [rid for rid, _, _ in items], now)
        fresh = [rid for rid in open_ids if states[rid] != "live"]
        if not fresh:
            continue
        kept = [(rid, line) for rid, line, _ in items if states[rid] != "merged"]
        if dry_run:
            print(f"--- погасли {fresh} в сообщении {message_id}", file=out)
            continue
        try:
            if not kept:
                pass    # все строки влиты в соседние точки: засады живы, пост не трогаем
            elif all(states[rid] != "live" for rid, _ in kept):
                try:
                    caller(config["token"], "deleteMessage", {"chat_id": chat_id, "message_id": message_id})
                except TelegramError as error:
                    if not _harmless(error, "message to delete not found"):
                        # Старше 48 ч или нет права удалять — остаётся правка.
                        _edit(caller, config, chat_id, message_id, kept, states)
            else:
                _edit(caller, config, chat_id, message_id, kept, states)
        except (urllib.error.URLError, OSError, TelegramError, ValueError) as error:
            print(f"пост {message_id} не исправлен: {error}", file=sys.stderr)
            continue
        journal.executemany("UPDATE telegram_posted SET gone_at = ? WHERE report_id = ?",
                            [(now, rid) for rid in fresh])
        journal.commit()
        done += 1
    return done


def _edit(caller, config, chat_id, message_id, kept, states):
    text = "\n\n".join(line if states[rid] == "live" else gone_line(line) for rid, line in kept)
    try:
        caller(config["token"], "editMessageText", {"chat_id": chat_id, "message_id": message_id,
                                                    "text": text, "disable_web_page_preview": True})
    except TelegramError as error:
        if not _harmless(error, "message is not modified", "message to edit not found"):
            raise


def run(reports_db, telegram_db, config, *, now, roads_dir=None, dry_run=False,
        sender=send_message, caller=telegram_call, lookback_minutes=LOOKBACK_MINUTES,
        min_confirmations=CHANNEL_MIN_CONFIRMATIONS, out=sys.stdout):
    """Один прогон: новые подтверждённые — в канал, погасшие — из постов.
    Возвращает число отправленных сообщений."""
    reports = sqlite3.connect(reports_db)
    journal = sqlite3.connect(telegram_db)
    try:
        ensure_posted_table(journal)
        fresh = select_confirmed(reports, now=now, lookback_minutes=lookback_minutes,
                                 min_confirmations=min_confirmations, need_app=True)
        done = already_posted(journal)
        pending = [r for r in fresh if r["id"] not in done]
        sent = 0
        for text, ids in messages(pending, roads_dir):
            if dry_run:
                print(f"--- [{len(ids)} отм.]\n{text}\n", file=out)
                continue
            lines = text.split("\n\n")
            mark_posted(journal, ids, config["chat_id"], None, now,
                        lines if len(lines) == len(ids) else None)
            try:
                message_id = sender(config["token"], config["chat_id"], text)
            except (urllib.error.URLError, RuntimeError, ValueError) as error:
                # Запрос не ушёл (URLError — сбой до ответа на отправку) или
                # Telegram отказал: намерение снимаем, следующий прогон
                # попробует снова. Остальные города тоже ждут.
                forget_intent(journal, ids)
                print(f"не отправлено ({len(ids)} отм.): {error}", file=sys.stderr)
                break
            except OSError as error:
                # Запрос ушёл, ответа нет: пост мог появиться. Повтор дал бы
                # копию — намерение остаётся, пост, возможно, потерян.
                print(f"судьба поста неизвестна ({len(ids)} отм.), повтора не будет: {error}",
                      file=sys.stderr)
                break
            set_message_id(journal, ids, message_id)
            sent += 1
        close_gone(reports, journal, config, now=now, caller=caller, dry_run=dry_run, out=out)
        return sent
    finally:
        reports.close()
        journal.close()


def main():
    ap = argparse.ArgumentParser(description="Подтверждённые треноги и посты — в Telegram-канал")
    ap.add_argument("--config", default=DEFAULT_CONFIG)
    ap.add_argument("--db", default=DEFAULT_REPORTS_DB, help="reports.db (только чтение)")
    ap.add_argument("--journal", default=DEFAULT_TELEGRAM_DB, help="telegram.db (что отправлено)")
    ap.add_argument("--roads", default=DEFAULT_ROADS_DIR, help="каталог адресных клеток")
    ap.add_argument("--lookback-minutes", type=int, default=LOOKBACK_MINUTES)
    ap.add_argument("--min-confirmations", type=int, default=CHANNEL_MIN_CONFIRMATIONS)
    ap.add_argument("--dry-run", action="store_true", help="печатать, не слать и не помечать")
    ap.add_argument("--now", type=float, default=None, help="метка времени для воспроизводимости")
    args = ap.parse_args()

    config = read_config(args.config)
    if config is None and not args.dry_run:
        print(f"Telegram не настроен: нет {args.config} с token= и chat_id= — "
              f"канал ещё не создан, ничего не делаю")
        return 0
    if not os.path.exists(args.db):
        print(f"нет базы отметок {args.db}", file=sys.stderr)
        return 1
    now = args.now if args.now is not None else time.time()
    try:
        sent = run(args.db, args.journal, config or {"token": "", "chat_id": ""}, now=now,
                   roads_dir=args.roads, dry_run=args.dry_run,
                   lookback_minutes=args.lookback_minutes,
                   min_confirmations=args.min_confirmations)
    except sqlite3.Error as error:
        print(f"база не читается: {error}", file=sys.stderr)
        return 1
    if sent:
        print(f"отправлено сообщений: {sent}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
