#!/usr/bin/env python3
"""RadarMap: панель модератора.

Замыкает контур, который до неё был разомкнут: репорты водителей о камерах
приходили в sqlite и умирали там — колонку camera_reports.resolved никто
никогда не писал, а единственным способом модерации был SELECT в ssh-сессии.

Stdlib-only (sqlite3 + http.server), слушает 127.0.0.1:8093. Вход по паролю
(admin_auth.py: scrypt-хэш в /opt/radarmap/admin.conf, сессия в куке), но
наружу панель отдаётся ТОЛЬКО поверх HTTPS: по открытому HTTP пароль ушёл бы
открытым текстом, и `require_secure()` этого не допускает. До покупки домена
работаем через ssh-туннель. Отдельный процесс от api.py намеренно:
падение или перезапуск панели не должны ронять приём репортов от водителей,
а публичный api и приватная панель не должны делить адресное пространство.

Интерфейс — серверный HTML и обычные формы, без JS-фреймворков: модерируют
чаще всего с телефона между делом, и страница, которая грузится за 200 мс и
работает без сборки, здесь единственно верный выбор.

Единственное исключение — /map, экран положения камер. Там нужна настоящая
карта со спутником (положение камеры проверяют по снимку, не по схеме) и
работа без перезагрузок: первая версия водила по списку и отдельной странице
на каждую камеру — семь действий и две перезагрузки ради одной точки, причём
район, в котором работаешь, терялся при каждом переходе. Теперь всё на одной
карте: цвет маркера показывает, где чинить, клик выбирает, перетаскивание
двигает, JSON-ручки (/api/*) сохраняют. Скрипт один, свой, лежит файлом
(static/moderate.js), и CSP послаблена ровно на этой странице.

ВАЖНО: панель ничего не публикует сама. Ключ подписи живёт только на машине
владельца, поэтому решения копятся в таблице overrides, а публикует их одна
локальная команда — server/publish_overrides.sh. Взломанный VPS не может
ни скрыть камеру у пользователей, ни подсунуть свою.

Запуск:
    python3 admin.py                      # сервер на 127.0.0.1:8092
    python3 admin.py --export             # JSON действующих правок (для публикации)
    python3 admin.py --export-route-patches  # правки маршрута для сборки графа (база только чтением)
    python3 admin.py --mark-published 12  # пометить правки опубликованными в версии 12
    python3 admin.py --set-password       # задать пароль входа (спросит дважды)
    python3 admin.py --add-person <имя>   # завести человека (пароль спросит)
    python3 admin.py --drop-person <имя>  # убрать человека
    python3 admin.py --people             # кто может войти
"""
import html
import base64
import json
import re
import math
import os
import sqlite3
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import urllib.error
import urllib.parse
import urllib.request
from urllib.parse import parse_qs, urlparse

import admin_auth
import camera_checks
import lane_ml
import map_edits
import osm_queue

# Пробки (27.E): плотность данных читается из traffic.db сборщика тем же
# правилом публикации, что и now.json. Модули ставят deploy_traffic.sh и
# deploy_bot.sh; без них панель поднимается, а экран «Пробки» говорит, чего
# не хватает, — падение панели из-за чужого модуля хуже пустого экрана.
try:
    import traffic_build
except ImportError:      # pragma: no cover — на сервере без сборщика пробок
    traffic_build = None
try:
    import telegram_publish
except ImportError:      # pragma: no cover
    telegram_publish = None

DB_PATH = os.environ.get("RADARMAP_DB", "/opt/radarmap/api/reports.db")
CAMERAS_PATH = os.environ.get("RADARMAP_CAMERAS", "/opt/radarmap/www/cameras.json")
# «Камеры, которых нет в базе» — файл build_camera_candidates.py. Лежит рядом
# с панелью (review/), на сервер приезжает вместе с ней через deploy_api.sh.
TRAFFIC_DB_PATH = os.environ.get("RADARMAP_TRAFFIC_DB", "/opt/radarmap/api/traffic.db")
CANDIDATES_PATH = os.environ.get(
    "RADARMAP_CANDIDATES",
    os.path.join(os.path.dirname(os.path.abspath(__file__)), "review", "camera_candidates.json"))
# 8092 занят OSRM (docker-proxy), 8091 — публичным api. 8093 свободен.
PORT = int(os.environ.get("RADARMAP_ADMIN_PORT", "8093"))
#: Независимый лайк (алиасы v — votes, r — reports) — та же строка, что
#: api.INDEPENDENT_VOTE_SQL (тест сверяет): голос из бота («tg-…») — свидетель
#: только отметкам бота.
INDEPENDENT_VOTE_SQL = ("v.device != r.device AND v.ip != '' AND v.ip != r.ip "
                        "AND (v.ip NOT LIKE 'tg-%' OR r.ip LIKE 'tg-%')")
DAY = 86400

# --- Порог, при котором панель ПРЕДЛАГАЕТ скрыть камеру ---------------------
# Только предлагает: снимает камеру человек, вторым подтверждающим кликом.
# Автоматизировать это нельзя. Скрытая камера производит молчание там, где
# камера стоит, — худший отказ всей системы, и цена ошибки здесь несимметрична:
# лишняя камера на карте стоит одного лишнего предупреждения, снятая живая —
# штрафа и потерянного доверия ко всему приложению.
SUGGEST_MIN_IPS = 3        # репорты «нет» минимум с трёх РАЗНЫХ адресов
SUGGEST_QUIET_DAYS = 14    # и ни одного «на месте» за две недели
SUGGEST_MIN_AGE_DAYS = 7   # и самому старому репорту хотя бы неделя:
                           # ремонт дороги и чехол на камере проходят быстрее
SNOOZE_DAYS = 30           # «отложить» — вернуть в очередь через месяц

RESOLVED_NEW, RESOLVED_DONE, RESOLVED_REJECTED = 0, 1, 2

# Живые сессии панели и счётчик неудачных попыток. Один объект на процесс.
SESSIONS = admin_auth.Sessions()


# --------------------------------------------------------------------------
# База
# --------------------------------------------------------------------------

def db():
    conn = sqlite3.connect(DB_PATH, timeout=5)
    conn.execute("PRAGMA busy_timeout = 5000")
    conn.row_factory = sqlite3.Row
    return conn


def ensure_api_tables():
    """Таблицы репортов, отзывов и статистики принадлежат api.py, но ЧИТАЕТ их
    панель. Отдельные процессы стартуют в произвольном порядке, и на свежем
    сервере панель падала на каждой странице с «no such table».

    Разбрасывать try/except по всем запросам — лечение симптома. Честнее один
    раз попросить владельца схемы создать её: файл базы у нас общий.
    """
    try:
        import api
        api.init_db()
    except Exception as error:      # api.py не рядом или не импортируется
        print(f"схема api недоступна: {error}", file=sys.stderr)


def edits_tiles_dir():
    """Где лежат ОПУБЛИКОВАННЫЕ тайлы. Магнит липнет к ним, а не к сырому OSM
    и не к подложке Яндекса: в панели надо видеть ровно ту геометрию, которая
    поедет на телефон, вместе со всей генерализацией."""
    return os.environ.get("RADARMAP_TILES", "/opt/radarmap/api/tiles")


def movements_path():
    """Движения на перекрёстках: пишет сборщик пробок (traffic_build.py)."""
    return os.environ.get("RADARMAP_MOVEMENTS_PATH", "/opt/radarmap/api/movements.json")


def density_dir():
    """Плитки плотности проездов z15 (`{x}_{y}.json`): пишет сборщик пробок."""
    return os.environ.get("RADARMAP_DENSITY_DIR", "/opt/radarmap/api/density/")


def density_hints_path():
    return os.environ.get("RADARMAP_DENSITY_HINTS_PATH", "/opt/radarmap/api/density_hints.json")


def init_db():
    """Таблицы, которыми владеет панель. Всё остальное создаёт api.py —
    он же и пишет туда; панель только читает и проставляет статусы."""
    conn = db()
    # Новые камеры, поставленные в конструкторе. В базу (cameras.json) они
    # попадают со следующим выпуском базы — его подписывает владелец, поэтому
    # здесь они только копятся: added → в базе (released, base_id).
    conn.execute("""CREATE TABLE IF NOT EXISTS camera_additions(
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        lat REAL NOT NULL, lon REAL NOT NULL,
        type TEXT NOT NULL,
        dir INTEGER,                      -- куда едут снимаемые машины; NULL = обе стороны
        axis INTEGER, cls TEXT DEFAULT '', lanes INTEGER,
        street TEXT DEFAULT '', speed_limit INTEGER,
        author TEXT DEFAULT '', created REAL NOT NULL, updated REAL NOT NULL,
        status TEXT NOT NULL DEFAULT 'added',   -- added | withdrawn | released
        base_id INTEGER, base_version INTEGER)""")
    # Правки существующих камер: тип, сторона съёмки, лимит. Телефоны через
    # «решения» (overrides) принимают только перенос, скрытие и тип, поэтому
    # эти правки вносятся в саму базу при следующем выпуске (add_cameras.py).
    conn.execute("""CREATE TABLE IF NOT EXISTS camera_edits(
        camera_id INTEGER PRIMARY KEY,
        type TEXT,                         -- r | c | i; NULL — тип не трогаем
        sides TEXT NOT NULL,               -- one | both
        dir INTEGER,                       -- куда едут снимаемые машины, при sides = one
        speed_limit INTEGER,               -- NULL — не трогаем
        author TEXT DEFAULT '', updated REAL NOT NULL,
        status TEXT NOT NULL DEFAULT 'pending',   -- pending | released
        base_version INTEGER)""")
    try:
        conn.execute("ALTER TABLE camera_edits ADD COLUMN clear_limit INTEGER DEFAULT 0")
    except sqlite3.OperationalError:
        pass  # колонка уже есть
    # Вид камеры (этап 3): какие стороны снимает, что фиксирует, зона у бордюра
    # и часы. covers/checks/zone/hours хранятся JSON-текстом; NULL — «не задано»
    # (у правки — «не трогаем»), так старые строки читаются как раньше.
    for table in ("camera_additions", "camera_edits"):
        for column in ("covers TEXT", "checks TEXT", "zone TEXT", "hours TEXT"):
            try:
                conn.execute(f"ALTER TABLE {table} ADD COLUMN {column}")
            except sqlite3.OperationalError:
                pass  # колонка уже есть
    camera_checks.ensure_table(conn)
    # Места треног на месяц (14.12): модератор знает, что здесь ставят треногу
    # в разные дни. К телефонам идут в подписанном hotspots.json как зона
    # «здесь часто ставят треногу» (build_hotspots.py), не как живая метка.
    conn.execute("""CREATE TABLE IF NOT EXISTS tripod_spots(
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        lat REAL NOT NULL, lon REAL NOT NULL,
        street TEXT DEFAULT '', author TEXT DEFAULT '',
        created REAL NOT NULL, updated REAL NOT NULL, expires REAL NOT NULL,
        state TEXT NOT NULL DEFAULT 'active')""")   # active | removed
    # Выпуски к водителям (14.12): что вошло, кто нажал, как идёт. Исполняет
    # служба на маке владельца (release_runner.py) — ключ подписи только там;
    # панель хранит состав, шаги и то, что было до, — для отката.
    conn.execute("""CREATE TABLE IF NOT EXISTS releases(
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        kind TEXT NOT NULL DEFAULT 'release',   -- release | rollback
        of_id INTEGER,                          -- какой выпуск откатываем
        by TEXT DEFAULT '', created REAL NOT NULL, started REAL, finished REAL,
        state TEXT NOT NULL DEFAULT 'queued')""")   # queued|running|done|partial|failed|cancelled
    conn.execute("""CREATE TABLE IF NOT EXISTS release_channels(
        release_id INTEGER NOT NULL, channel TEXT NOT NULL,
        state TEXT NOT NULL DEFAULT 'queued',   -- queued|running|done|failed|skipped|cancelled
        step INTEGER DEFAULT 0, total INTEGER DEFAULT 0,
        message TEXT DEFAULT '', error TEXT DEFAULT '', gate INTEGER DEFAULT 0, waiver TEXT DEFAULT '',
        items TEXT DEFAULT '[]', ids TEXT DEFAULT '[]', before TEXT DEFAULT '{}', after TEXT DEFAULT '{}',
        updated REAL, PRIMARY KEY(release_id, channel))""")
    conn.execute("""CREATE TABLE IF NOT EXISTS release_meta(key TEXT PRIMARY KEY, value TEXT)""")
    conn.execute("""CREATE TABLE IF NOT EXISTS overrides(
        camera_id INTEGER PRIMARY KEY,
        op TEXT NOT NULL,                 -- hide | move | retype
        lat REAL, lon REAL, type TEXT,
        note TEXT DEFAULT '',
        decided_at REAL NOT NULL,
        -- NULL = решение принято, но ещё не опубликовано (ключ подписи не здесь)
        published_at REAL)""")
    # Журнал решений. Модератор один, но «когда и почему мы сняли эту камеру»
    # через полгода не вспомнит никто, а вопрос обязательно возникнет.
    conn.execute("""CREATE TABLE IF NOT EXISTS moderation_log(
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        at REAL NOT NULL, camera_id INTEGER,
        action TEXT NOT NULL, detail TEXT DEFAULT '')""")
    # Правило двух рук (14.12): опасное — скрыть камеру, убрать дорогу — один
    # модератор предлагает, другой подтверждает. Скрытая по ошибке камера —
    # это тишина там, где стоит радар.
    conn.execute("""CREATE TABLE IF NOT EXISTS approvals(
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        kind TEXT NOT NULL,                -- camera_hide | edit_accept
        target TEXT NOT NULL,
        note TEXT DEFAULT '',
        author TEXT DEFAULT '',
        created REAL NOT NULL,
        decision TEXT,                     -- NULL = ждёт; approve | reject
        decided_by TEXT, decided_at REAL)""")
    # Решения по кандидатам «не в базе» (build_camera_candidates.py). Ключ —
    # id кандидата из файла («osm:123», «egov-buxoro:…»): файл пересобирается,
    # а отклонённое в нём не должно всплывать заново. Ничего не публикует —
    # принять кандидата значит добавить камеру в базу руками владельца.
    conn.execute("""CREATE TABLE IF NOT EXISTS candidate_decisions(
        candidate_id TEXT PRIMARY KEY,
        decision TEXT NOT NULL,            -- reject
        note TEXT DEFAULT '',
        decided_at REAL NOT NULL,
        who TEXT DEFAULT '')""")
    # Решения по подсказкам поворотов (89, экран «Повороты»). Ключ — тройка
    # узлов OSM (откуда, через, куда), ровно ключ --turn-penalty-file: ban
    # уходит в turns.csv стенда (traffic_speeds.banned_turns), allow больше не
    # предлагается, later прячет до until. Координаты узлов — для выгрузки в
    # OSM: traffic.db живёт своей жизнью, а решение должно пережить уборку.
    # Ни устройств, ни адресов, ни времени проездов — только решение.
    conn.execute("""CREATE TABLE IF NOT EXISTS turn_decisions(
        u INTEGER NOT NULL, v INTEGER NOT NULL, w INTEGER NOT NULL,
        decision TEXT NOT NULL,            -- ban | allow | later
        until REAL NOT NULL DEFAULT 0,
        kind TEXT NOT NULL DEFAULT '', angle INTEGER,
        lat REAL, lon REAL, from_lat REAL, from_lon REAL, to_lat REAL, to_lon REAL,
        note TEXT DEFAULT '',
        decided_at REAL NOT NULL,
        who TEXT DEFAULT '',
        PRIMARY KEY(u, v, w))""")
    try:
        conn.execute("ALTER TABLE camera_reports ADD COLUMN snooze_until REAL DEFAULT 0")
    except sqlite3.OperationalError:
        pass  # колонка уже есть
    conn.execute("CREATE INDEX IF NOT EXISTS idx_overrides_pub ON overrides(published_at)")
    # Ответы модераторов о стрелках подхода: на них дообучается lane_ml.
    conn.execute("""CREATE TABLE IF NOT EXISTS lane_answers(
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        lon REAL NOT NULL, lat REAL NOT NULL, heading INTEGER NOT NULL,
        item TEXT NOT NULL, lanes TEXT NOT NULL,
        author TEXT DEFAULT '', created REAL NOT NULL)""")
    map_edits.ensure_tables(conn)
    scrub_unblock_log(conn)
    conn.commit()
    conn.close()


def scrubbed_unblock_detail(detail):
    """«ip 10.1.2.3 · имя» → «ip · имя», «device <uuid>» → «device».

    Запись нового вида («ip, отметка 12 · имя») не трогается: после вида
    ключа в ней запятая, а не пробел. Уже вычищенная даёт сама себя."""
    detail = detail or ""
    for kind in ("ip", "device"):
        if detail.startswith(kind + " "):
            who = detail.rsplit(" · ", 1)[1] if " · " in detail else ""
            return f"{kind} · {who}" if who else kind
    return detail


def scrub_unblock_log(conn):
    """До 20.10.2026 снятие бана писало в журнал решений сам адрес или UUID —
    а журнал бессрочный, и адрес жил бы в нём вечно, хотя бан с ним уходит
    через сутки. Оставляем вид ключа и имя модератора. Идемпотентно; строк
    такого вида — единицы, поэтому раз при старте."""
    rows = conn.execute("SELECT id, detail FROM moderation_log "
                        "WHERE action = 'mobile_unblock'").fetchall()
    for row_id, detail in rows:
        scrubbed = scrubbed_unblock_detail(detail)
        if scrubbed != (detail or ""):
            conn.execute("UPDATE moderation_log SET detail = ? WHERE id = ?",
                         (scrubbed, row_id))


def log_action(conn, camera_id, action, detail="", who=""):
    """Запись в журнал решений.

    `who` — кто это сделал. Раньше журнал писал «edit-withdraw #5», и на
    вопрос «кто снял» ответить было нечем: пароль один, значит все действия
    одинаковы и безымянны. Имя дописывается к подробностям, а не отдельной
    колонкой: у таблицы есть читатели постарше этого изменения, и менять её
    форму ради одного поля дороже, чем оно стоит.
    """
    if who:
        detail = f"{detail} · {who}".strip(" ·")
    conn.execute("INSERT INTO moderation_log(at, camera_id, action, detail) VALUES(?,?,?,?)",
                 (time.time(), camera_id, action, detail))


AUTH_LABELS = {"always": "всегда", "whenInUse": "при использовании",
               "denied": "запрещено", "restricted": "ограничено",
               "notDetermined": "не спрошено", "?": "неизвестно"}


def is_simulator(model):
    """Модель из отчёта — симулятор Xcode или эмулятор Android."""
    name = (model or "").lower()
    return (name in ("arm64", "x86_64", "i386") or "simulator" in name
            or "sdk_gphone" in name or "emulator" in name)


FEEDBACK_STATUS = {"new": "новое", "open": "в работе", "answered": "отвечено"}

ACTION_LABELS = {
    "hide": "камера скрыта", "move": "камера перенесена", "restore": "камера возвращена",
    "reject": "жалоба отклонена", "resolve": "жалоба разобрана", "snooze": "отложено на 30 дней",
    "undo": "перенос отменён", "publish": "публикация решений",
    "camera_add": "поставлена новая камера", "camera_edit": "камера изменена (тип, сторона, лимит)", "camera_add_withdraw": "новая камера снята",
    "camera_add_restore": "новая камера возвращена", "camera_add_update": "новая камера изменена",
    "release_start": "выпуск к водителям начат", "release_rollback": "откат выпуска",
    "release_retry": "повтор канала выпуска", "release_cancel": "выпуск отменён",
    "release_request": "запрошена сборка карты", "mobile_place": "метка поставлена из конструктора", "release_approve": "выпуск разрешён",
    "release_cancel": "выпуск отменён",
    "mobile_kill": "метка снята", "mobile_extend": "метка продлена",
    "mobile_block": "источник заблокирован", "mobile_unblock": "источник разблокирован",
    "candidate_reject": "кандидат отклонён",
    "edit-create": "правка карты создана", "edit-save": "правка карты сохранена",
    "edit-withdraw": "правка карты снята",
    "junction-ok": "перекрёсток проверен",
    "approval_request": "заявка на подтверждение", "approval_approve": "подтверждено вторым",
    "approval_reject": "заявка отклонена",
    "turn_undo": "ответ по повороту отменён", "junction_undo": "ответ по перекрёстку отменён",
    "feedback": "обращение",
}


def human_detail(detail):
    """«point_hide #7» → «Скрыта точка #7»: в журнале вид правки словом."""
    text = str(detail or "")
    head = text.split(" ", 1)
    if head and head[0] in map_edits.KIND_NAMES:
        return map_edits.kind_name(head[0]) + (" " + head[1] if len(head) > 1 else "")
    return text


def action_label(action):
    """Решение словами: в журнале стояли «hide», «mobile_kill», «edit-save»."""
    return ACTION_LABELS.get(action, action)


# --------------------------------------------------------------------------
# База камер: нужна, чтобы показывать адрес, а не голый id
# --------------------------------------------------------------------------

_cameras = {}
_cameras_mtime = 0.0


def cameras():
    """id → запись камеры. Перечитывается при смене файла (после deploy_db.sh)."""
    global _cameras, _cameras_mtime
    try:
        mtime = os.path.getmtime(CAMERAS_PATH)
    except OSError:
        return _cameras
    if mtime != _cameras_mtime:
        try:
            with open(CAMERAS_PATH, encoding="utf-8") as f:
                _cameras = {int(c["id"]): c for c in json.load(f)}
            _cameras_mtime = mtime
        except (OSError, ValueError, KeyError):
            pass  # битый файл — живём на прошлом снимке, панель не должна падать
    return _cameras


def camera_title(camera_id):
    camera = cameras().get(camera_id)
    if not camera:
        return f"id {camera_id} (нет в текущей базе)"
    parts = [camera.get("location") or "", camera.get("city") or ""]
    name = ", ".join(p for p in parts if p) or camera.get("region") or ""
    return f"{name} · {camera.get('type', '')}"


def camera_point(camera_id):
    camera = cameras().get(camera_id)
    return (camera["lat"], camera["lon"]) if camera else (None, None)


# --------------------------------------------------------------------------
# HTML
# --------------------------------------------------------------------------

CSS = """
/* Панель модератора — светлая, в цветах приложения днём (палитра А «Синий
   навигатор»): тот же синий акцент, тот же жёлтый на одной главной кнопке,
   та же светлая карта. Тёмная панель поверх светлой карты читалась как два
   разных продукта (владелец, 14.12: «интерфейс непонятный»).

   Правила (аудит 14.12):
   * у карточки одно главное действие — синяя кнопка, остальные — тихие;
     опасное (скрыть, снять) — красным текстом, не заливкой;
   * пространственные очереди (камеры, кандидаты, метки) — список слева,
     карта справа: решение о камере без карты не принимается;
   * никакого текста для разработчика на экране модератора.

   Мобильная вёрстка не украшение: очередь разбирают с телефона. */
:root {
  color-scheme: light;
  --bg:#f2f1ee; --surface:#ffffff; --surface-2:#f6f6f4; --hover:#eef2f8;
  --stroke:#e3e2de; --stroke-2:#d2d1cc;
  --text:#1c1c1e; --text-2:#5b616b; --text-3:#8a9099;
  --accent:#0b62d0; --accent-soft:#e6effb; --action:#ffd43b; --on-action:#1c1c1e;
  --ok:#177a41; --ok-soft:#e5f3ea; --warn:#9a5800; --warn-soft:#fdf1dc;
  --bad:#c62828; --bad-soft:#fbe9e9;
  --r:12px; --shadow:0 1px 2px rgba(20,24,30,.06), 0 4px 14px rgba(20,24,30,.05);
}
* { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
[hidden] { display:none !important; }
body { margin:0; background:var(--bg); color:var(--text);
       font:14px/1.45 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;
       padding-bottom:40px; -webkit-text-size-adjust:100%; }

/* Шапка: шесть разделов сверху, подразделы активного — второй строкой.
   Высота строк фиксирована: карты считают от неё свой отступ (--hdr). */
:root { --hdr:53px; }
body.two { --hdr:95px; }
header { position:sticky; top:0; z-index:5; background:var(--surface);
         border-bottom:1px solid var(--stroke); }
header nav { display:flex; gap:2px; align-items:center; padding:0 12px;
             overflow-x:auto; scrollbar-width:none; }
header nav::-webkit-scrollbar { display:none; }
header nav.sec { height:52px; }
header nav.sub { height:42px; border-top:1px solid var(--stroke); background:var(--surface-2); }
header a { color:var(--text-2); text-decoration:none; padding:7px 11px;
           border-radius:8px; font-size:14px; white-space:nowrap;
           display:inline-flex; align-items:center; gap:6px; }
header nav.sub a { font-size:13px; padding:6px 10px; }
header a:hover { background:var(--hover); color:var(--text); }
header a.on { background:var(--accent-soft); color:var(--accent); font-weight:600; }
header nav.sub a.on { background:transparent; box-shadow:inset 0 -2px 0 var(--accent);
                      border-radius:0; }
header .brand { color:var(--text); font-weight:700; margin-right:8px; padding-left:2px; }
header form.find { margin-left:auto; display:flex; }
header form.find input { width:200px; padding:7px 10px; font-size:13px; }
header a.out { color:var(--text-3); }
/* Счётчик необработанного прямо на вкладке. */
header .n { background:var(--bad); color:#fff; border-radius:999px;
            padding:0 6px; font-size:11px; font-weight:700; line-height:17px; }
header a.on .n { background:var(--accent); }

main { padding:18px; max-width:1100px; margin:0 auto; }
h1 { font-size:20px; margin:18px 0 12px; letter-spacing:-.2px; font-weight:650; }
h1:first-child { margin-top:2px; }
h2 { font-size:15px; margin:18px 0 8px; font-weight:650; }

.card { background:var(--surface); border:1px solid var(--stroke);
        border-radius:var(--r); padding:14px 16px; margin-bottom:10px; }
.card.on { border-color:var(--accent); box-shadow:0 0 0 2px var(--accent-soft); }
.row { display:flex; gap:10px; align-items:baseline; flex-wrap:wrap; }
.muted { color:var(--text-2); font-size:13px; }
.big { font-size:26px; font-weight:650; letter-spacing:-.5px; }

/* Плитки сводки: то, ради чего панель открывают, — сверху и крупно. */
.tiles { display:grid; gap:10px; margin-bottom:14px;
         grid-template-columns:repeat(auto-fill,minmax(190px,1fr)); }
.tile { background:var(--surface); border:1px solid var(--stroke);
        border-radius:var(--r); padding:14px 16px; text-decoration:none;
        color:inherit; display:block; box-shadow:var(--shadow); }
.tile:hover { border-color:var(--stroke-2); }
.tile .k { color:var(--text-2); font-size:12px; font-weight:600; }
.tile .v { font-size:28px; font-weight:700; letter-spacing:-.6px; margin-top:4px; }
.tile .s { color:var(--text-3); font-size:12px; margin-top:2px; }
.tile.idle { opacity:.6; box-shadow:none; }
.tile.idle:hover { opacity:1; }

.tag { display:inline-block; padding:2px 9px; border-radius:999px; font-size:12px;
       font-weight:600; background:var(--surface-2); color:var(--text-2); white-space:nowrap; }
.tag.warn { background:var(--warn-soft); color:var(--warn); }
.tag.bad  { background:var(--bad-soft); color:var(--bad); }
.tag.ok   { background:var(--ok-soft); color:var(--ok); }
.t-warn { color:var(--warn); }
.t-bad  { color:var(--bad); }
.t-ok   { color:var(--ok); }
/* Плашка-предупреждение на странице (не тег). */
div.warn { background:var(--warn-soft); border:1px solid #f1d8a6; border-radius:10px;
           padding:10px 12px; margin:10px 0; font-size:13px; color:#6b4300;
           display:flex; gap:10px; align-items:center; flex-wrap:wrap; }

/* Кнопки. Одна главная (синяя), остальные — тихие, опасное — красным текстом. */
form.inline { display:inline; }
button, .btn { font:inherit; font-size:13px; font-weight:600; padding:8px 14px;
         border-radius:9px; border:1px solid var(--stroke-2); background:var(--surface);
         color:var(--text); cursor:pointer; margin:4px 4px 0 0; min-height:36px;
         text-decoration:none; display:inline-flex; align-items:center; gap:6px; }
button:hover, .btn:hover { background:var(--hover); }
button:active { transform:translateY(1px); }
button.primary, .btn.primary { background:var(--accent); border-color:var(--accent); color:#fff; }
button.primary:hover { background:#0a56b8; }
button.action { background:var(--action); border-color:#e9bf22; color:var(--on-action); }
button.danger { color:var(--bad); border-color:#efc9c9; }
button.danger:hover { background:var(--bad-soft); }
button.ghost { background:transparent; color:var(--text-2); border-color:var(--stroke); }
button:disabled { opacity:.45; cursor:default; }
input, select, textarea { font:inherit; background:var(--surface); color:var(--text);
       border:1px solid var(--stroke-2); border-radius:9px; padding:8px 10px;
       max-width:100%; }
input:focus, textarea:focus, select:focus { outline:none; border-color:var(--accent);
       box-shadow:0 0 0 3px var(--accent-soft); }
a.map { color:var(--accent); font-size:13px; }
a { color:var(--accent); }
.empty { color:var(--text-3); padding:28px 0; text-align:center; }

/* «Ещё» — редкие действия карточки прячутся за одну кнопку. */
details.more { display:inline-block; position:relative; }
details.more > summary { list-style:none; cursor:pointer; font-size:13px; font-weight:600;
        padding:8px 12px; border-radius:9px; border:1px solid var(--stroke);
        color:var(--text-2); margin:4px 4px 0 0; }
details.more > summary::-webkit-details-marker { display:none; }
details.more[open] > div { position:absolute; z-index:6; left:0; top:100%; min-width:220px;
        background:var(--surface); border:1px solid var(--stroke); border-radius:10px;
        box-shadow:var(--shadow); padding:6px; }
details.more[open] > div button, details.more[open] > div .btn { width:100%;
        justify-content:flex-start; border:0; margin:0; }

/* Список слева, карта справа — для очередей, у которых есть место на земле. */
body.split main { max-width:none; padding:0; display:grid;
        grid-template-columns:minmax(360px,440px) 1fr; height:calc(100vh - var(--hdr)); }
body.split .list { overflow:auto; padding:14px 14px 40px; border-right:1px solid var(--stroke); }
body.split .mapcol { position:relative; }
body.split #qmap { position:absolute; inset:0; }
body.split { padding-bottom:0; overflow:hidden; }
.card.pick { cursor:pointer; }
.card.pick:hover { border-color:var(--stroke-2); }

/* Очередь изменений OSM: действия в строке, без перехода на страницу. */
.chg { border:1px solid var(--stroke); border-radius:12px; padding:10px 12px;
       margin:8px 0; display:flex; gap:10px; align-items:center; flex-wrap:wrap;
       background:var(--surface); }
.chg b { font-size:14px; }
.chg .muted { flex-basis:100%; font-size:12px; }
.chg a { margin-left:auto; }
.past { flex-basis:100%; }
.past summary { cursor:pointer; font-size:12px; color:var(--text-2); }
.past .muted { font-size:12px; padding-left:14px; }
.chg .pick { width:16px; height:16px; margin:0 6px 0 0; accent-color:var(--accent); }
.bulk { display:flex; gap:8px; align-items:center; margin:0 0 12px; flex-wrap:wrap; }
.bulk .find { flex:1 1 220px; padding:9px 11px; font-size:14px; }
form.inline button { margin:0; padding:6px 12px; }

@media (max-width:820px) {
  /* На телефоне карта сверху и держится при прокрутке списка: карточку
     выбирают пальцем, и камера тут же видна на карте. */
  body.split main { display:flex; flex-direction:column; height:auto; }
  body.split { overflow:auto; padding-bottom:40px; }
  body.split .mapcol { order:-1; height:38vh; position:sticky; top:var(--hdr); z-index:2;
                       border-bottom:1px solid var(--stroke); }
  body.split .list { border-right:0; }
}
@media (max-width:520px) {
  main { padding:10px; }
  .card { padding:12px; }
  .tile .v { font-size:23px; }
  header form.find input { width:140px; }
}
/* Путь правки до водителя — четыре шага, текущий выделен. */
.pipe{display:flex;gap:4px;margin:10px 0 4px}
.pipe span{flex:1;font-size:11px;text-align:center;padding:5px 2px;border-radius:7px;
  background:var(--surface-2);color:var(--text-3);line-height:1.2}
.pipe span.done{background:var(--ok-soft);color:var(--ok)}
.pipe span.now{background:var(--accent);color:#fff;font-weight:700}
.pipe-note{font-size:12px;color:var(--text-2);margin-bottom:6px}
.pipe-note.bad{color:var(--bad);font-weight:600}
.pipe-link{display:inline-block;font-size:12px;margin-bottom:8px}
code{background:var(--surface-2);padding:2px 6px;border-radius:6px;font-size:12px}
/* Кнопки карты MapLibre — не наши кнопки: общий стиль button (рамка, отступ,
   скругление, минимальная высота) ломал «+/−» (14.12). */
.maplibregl-ctrl-group{border-radius:10px;overflow:hidden;box-shadow:var(--shadow)}
.maplibregl-ctrl button{margin:0;padding:0;min-height:0;border:0;border-radius:0;
  background-color:var(--surface);transform:none}
.maplibregl-ctrl-group button+button{border-top:1px solid var(--stroke)}
.maplibregl-ctrl button:hover{background-color:var(--hover)}
/* «Ещё» в карточке списка открывается влево: справа край колонки его резал. */
.list details.more[open] > div{left:auto;right:0}
/* --- Компоненты панели (14.12): одна библиотека классов на все разделы. --- */
[x-cloak]{display:none!important}
/* Полоса прогресса: .progress > i[style=width]. .live — идёт (блик бежит),
   .ok — готово, .bad — ошибка, .thin — тонкая для строк. */
.progress{height:10px;border-radius:999px;background:var(--surface-2);border:1px solid var(--stroke);
  overflow:hidden;margin:10px 0 6px}
.progress.thin{height:6px;margin:6px 0 2px}
.progress i{display:block;height:100%;background:var(--accent);border-radius:999px;transition:width .6s ease}
.progress.ok i{background:var(--ok)}
.progress.bad i{background:var(--bad)}
.progress.part i{background:#d39a00}
.rel-wait{background:var(--surface);border:1px dashed var(--stroke-2);border-radius:var(--r);padding:14px 16px}
.progress.live i{background-image:linear-gradient(90deg,rgba(255,255,255,0) 0,rgba(255,255,255,.4) 50%,rgba(255,255,255,0) 100%);
  background-size:180px 100%;background-repeat:no-repeat;animation:pshine 1.4s linear infinite}
@keyframes pshine{from{background-position:-180px 0}to{background-position:calc(100% + 180px) 0}}
@media (prefers-reduced-motion:reduce){.progress.live i{animation:none}}
/* Окно подтверждения поверх страницы. */
.dialog{position:fixed;inset:0;z-index:50;background:rgba(20,24,30,.35);display:flex;align-items:center;justify-content:center;padding:16px}
.dialog-box{background:var(--surface);border-radius:14px;box-shadow:0 18px 50px rgba(20,24,30,.25);padding:18px 20px;
  max-width:460px;width:100%;border:1px solid var(--stroke)}
.dialog-box > b{font-size:16px}
.dialog-box p{margin:8px 0 12px;line-height:1.45}
.dialog-acts{display:flex;gap:8px;justify-content:flex-end;margin-top:12px}
.dialog-acts button{margin:0}
button.big{font-size:15px;padding:11px 18px;min-height:44px}
button.small{font-size:12px;padding:4px 10px;min-height:28px;margin:0}
.warnline-card{background:var(--warn-soft);border:1px solid #f1d8a6;border-radius:10px;padding:10px 12px;
  margin:0 0 12px;font-size:13px;color:#6b4300}
/* Выкатка */
.macline{margin:-4px 0 12px;font-size:13px}
.macline::first-letter{color:var(--ok)}
.rel-head{display:flex;gap:10px;align-items:center;flex-wrap:wrap}
.rel-head b{font-size:15px}
.rel-pct{margin-left:auto;font-weight:700;font-variant-numeric:tabular-nums}
.rel-ch{padding:10px 0 4px;border-top:1px solid var(--stroke);margin-top:8px}
.rel-ch-head{display:flex;gap:8px;align-items:baseline;flex-wrap:wrap}
.rel-ch-head .muted{flex:1;min-width:200px}
.rel-ch.failed .rel-ch-head .muted{color:var(--bad)}
.rel-retry,.rel-acts{display:flex;gap:8px;flex-wrap:wrap;align-items:center;margin-top:8px}
.rel-retry input{flex:1;min-width:240px}
.rel-retry button,.rel-acts button{margin:0}
.chans{display:grid;gap:10px;grid-template-columns:repeat(auto-fill,minmax(260px,1fr))}
.chan{display:flex;gap:10px;align-items:flex-start;background:var(--surface);border:1px solid var(--stroke);
  border-radius:var(--r);padding:12px 14px;cursor:pointer}
.chan:has(input:checked){border-color:var(--accent);box-shadow:0 0 0 2px var(--accent-soft)}
.chan.empty{opacity:.6;cursor:default}
.chan input{margin-top:3px;accent-color:var(--accent);width:18px;height:18px}
.chan-body{flex:1;min-width:0}
.chan-head{display:flex;gap:8px;align-items:center}
.chan .count{margin-left:auto;background:var(--accent-soft);color:var(--accent);font-weight:700;border-radius:999px;
  padding:0 8px;font-size:12px}
.chan.empty .count{background:var(--surface-2);color:var(--text-3)}
.chan .when{font-size:12px;margin-top:2px}
.chan details{margin-top:6px}
.chan summary{cursor:pointer;font-size:12px;color:var(--accent)}
.rel-items{margin:6px 0 0 16px;padding:0;font-size:12px;line-height:1.5;max-height:180px;overflow:auto}
.rel-start{display:flex;gap:12px;align-items:center;flex-wrap:wrap;margin:14px 0 6px}
.rel-start button{margin:0}
.rel-start .muted{flex:1;min-width:220px;font-size:12px}
.rel-info{margin:10px 0 0;font-size:12px}
.rel-hist{width:100%;border-collapse:collapse;background:var(--surface);border:1px solid var(--stroke);border-radius:var(--r);overflow:hidden}
.rel-hist td{padding:8px 10px;border-top:1px solid var(--stroke);font-size:13px;vertical-align:middle}
.rel-hist tr:first-child td{border-top:0}
.rel-boxes{display:flex;flex-direction:column;gap:6px;margin:6px 0}
/* Пульт */
.pulse-head b{font-size:15px}
.pulse-bad{border-color:#efc9c9;box-shadow:inset 3px 0 0 var(--bad)}
.pulse-warn{border-color:#f1d8a6;box-shadow:inset 3px 0 0 #d39a00}
.pulse-details{margin:6px 0 0 18px;padding:0;font-size:13px;color:var(--text-2);line-height:1.5}
.pulse-risk{margin-top:8px;background:var(--bad-soft);color:#8a1c1c;border-radius:8px;padding:8px 10px;font-size:13px}
.pulse-more{margin-top:6px}
.pulse-more summary{cursor:pointer;font-size:12px;color:var(--text-3)}
.pulse-strip{display:flex;align-items:center;gap:1px;margin-top:8px}
.pulse-strip i{display:inline-block;width:5px;height:12px;border-radius:1px}
.pulse-strip span{margin-left:8px;font-size:12px;color:var(--text-3)}
"""

# Разделы панели (14.12): шесть дел вместо четырнадцати вкладок. Внутри раздела
# — подразделы; адрес подраздела, а за ним и вложенные страницы (/junctions/…),
# подсвечивают свой раздел. Карта камер, кандидаты и метки — части одной
# работы с камерами; «Здоровье» влито в «Пульт»; пустые «Повороты» — в
# «Перекрёстки»; «Люди» и «Пробки» — не модерация, а аналитика.
SECTIONS = (
    ("Входящие", (("/", "Входящие"), ("/approvals", "На подтверждение"))),
    ("Камеры", (("/cameras", "Камеры"), ("/candidates", "Кандидаты"),
                ("/mobile", "Метки водителей"))),
    ("Карта", (("/editor", "Конструктор"), ("/junctions", "Перекрёстки"),
               ("/changes", "Изменения OSM"))),
    ("Обращения", (("/feedback", "Обращения"),)),
    ("Аналитика", (("/usage", "Люди"), ("/traffic", "Пробки"))),
    ("Выкатка", (("/release", "Выкатка"),)),
    ("Система", (("/status", "Пульт"), ("/journal", "Журнал"))),
)
# Старые адреса, которые живут внутри другого подраздела.
SECTION_ALIASES = {"/turns": "/junctions", "/health": "/status", "/search": "/cameras",
                   "/map": "/cameras", "/publish": "/release"}
# Плоский список — для старых проверок и ссылок по разделам.
TABS = tuple(item for _title, items in SECTIONS for item in items)

# Префикс, под которым панель видна снаружи: "/radarmap/admin" на общем домене
# или пусто при доступе через SSH-туннель. Внутрь запросы приходят уже без
# него (слеш на конце proxy_pass снимает префикс), поэтому маршрутизатор не
# меняется — префикс подставляется только в ССЫЛКИ, которые панель отдаёт
# браузеру. Без этого «Камеры» на общем домене ведут в корень чужого сайта.
BASE = os.environ.get("RADARMAP_ADMIN_BASE", "").rstrip("/")


def u(path):
    """Внешний адрес внутреннего пути."""
    return f"{BASE}{path}" if BASE else path


def cookie_path():
    """Кука сессии — только на адреса панели: на общем домене Path=/ уносил
    её и в публичный /radarmap/api, и на лендинг (14.12)."""
    return f"{BASE}/" if BASE else "/"


def esc(value):
    """Любой пользовательский текст — только через это. Сообщения и контакты
    пишут посторонние люди, и панель не должна становиться их трибуной."""
    return html.escape(str(value if value is not None else ""), quote=True)


def pending_counts(conn):
    """Сколько необработанного за каждой вкладкой. Пустой словарь при любой
    ошибке: счётчик — удобство, и панель обязана открыться без него."""
    now = time.time()
    try:
        return {
            "/cameras": conn.execute(
                "SELECT COUNT(DISTINCT camera_id) FROM camera_reports "
                "WHERE resolved = 0").fetchone()[0],
            "/approvals": conn.execute(
                "SELECT COUNT(*) FROM approvals WHERE decision IS NULL").fetchone()[0],
            "/feedback": conn.execute(
                "SELECT COUNT(*) FROM feedback "
                "WHERE COALESCE(status,'new') = 'new'").fetchone()[0],
            "/mobile": conn.execute(
                "SELECT COUNT(*) FROM reports WHERE active = 1 AND expires > ?",
                (now,)).fetchone()[0],
            # Черновик — это начатая и не законченная работа: он не едет
            # никуда и через неделю о нём никто не вспомнит. Счётчик на
            # вкладке — единственный способ о нём узнать, не заходя внутрь.
            "/editor": conn.execute(
                "SELECT COUNT(*) FROM map_edits WHERE status = ?",
                (map_edits.DRAFT,)).fetchone()[0],
            # Помеченные автоматикой «проверить» ждут человека на странице
            # «Что изменилось». Считаем их дешёвым запросом, а не пересборкой
            # очереди: счётчик рисуется на КАЖДОЙ странице панели.
            "/changes": conn.execute(
                "SELECT COUNT(*) FROM map_edits "
                "WHERE status = ? AND note LIKE '%проверить%'",
                (map_edits.ACCEPTED,)).fetchone()[0],
        }
    except sqlite3.Error:
        return {}


# Счётчики вкладок считаются один раз на запрос и лежат в переменной потока:
# протаскивать их через девять page(...) значило бы девять раз не забыть.
# ThreadingHTTPServer даёт поток на запрос, так что гонки тут нет.
_request = threading.local()


def active_item(active):
    """Подраздел, к которому относится адрес: сам он, старый псевдоним или
    вложенная страница (/junctions/turns → «Перекрёстки»)."""
    active = SECTION_ALIASES.get(active, active)
    paths = [path for _title, items in SECTIONS for path, _name in items]
    if active in paths:
        return active
    nested = [path for path in paths if path != "/" and active.startswith(path + "/")]
    return max(nested, key=len) if nested else active


def nav(active, counts=None):
    """Шапка панели — одна на все страницы, включая карту и конструктор:
    у них была своя копия вкладок, и разделы расходились. Возвращает
    (html, есть ли вторая строка)."""
    counts = counts if counts is not None else getattr(_request, "counts", {})
    current = active_item(active)

    def badge(number):
        return f'<span class="n">{number}</span>' if number else ""

    sections, sub = [], ""
    for title, items in SECTIONS:
        mine = any(path == current for path, _name in items)
        total = sum(counts.get(path) or 0 for path, _name in items)
        sections.append(f'<a href="{esc(u(items[0][0]))}" class="{"on" if mine else ""}">'
                        f'{esc(title)}{badge(total)}</a>')
        if mine and len(items) > 1:
            sub = "".join(f'<a href="{esc(u(path))}" class="{"on" if path == current else ""}">'
                          f'{esc(name)}{badge(counts.get(path) or 0)}</a>'
                          for path, name in items)
    find = (f'<form class="find" method="get" action="{esc(u("/search"))}">'
            '<input name="q" placeholder="Камера: id или адрес" autocomplete="off" '
            'enterkeyhint="search"></form>')
    html_ = (f'<header><nav class="sec"><span class="brand">RadarMap</span>{"".join(sections)}'
             f'{find}<a href="{esc(u("/logout"))}" class="out">Выход</a></nav>'
             + (f'<nav class="sub">{sub}</nav>' if sub else "") + '</header>')
    return html_, bool(sub)


def page(active, title, body, counts=None, head=""):
    header, two = nav(active, counts)
    return f"""<!doctype html><html lang="ru"><head><meta charset="utf-8">{head}
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex, nofollow">
<title>{esc(title)} · RadarMap</title><style>{CSS}</style></head>
<body class="{"two" if two else ""}" data-base="{esc(BASE)}">{header}
<main>{body}</main>
<script src="{esc(static_url("panel.js"))}" defer></script></body></html>"""



# Воскресная пересборка дорог (crontab.txt: 17 4 * * 0), время Ташкента.
# Карту собирает офисный Pi (server/pi, таймер radarmap-pi-roads): воскресенье
# 05:18, около 3 ч 40 мин. Сервер в 04:17 только готовит выгрузку OSM.
ROADS_BUILD_WEEKDAY, ROADS_BUILD_HOUR, ROADS_BUILD_MINUTE = 6, 5, 18
ROADS_BUILD_MINUTES = 240
# --- Выпуск к водителям: служебное ---------------------------------------
PI_DIR = os.environ.get("RADARMAP_PI_DIR", "/opt/radarmap/pi")
CANDIDATE_INDEX = os.environ.get("RADARMAP_ROADS_CANDIDATE_INDEX",
                                 "/opt/radarmap/work/roads_tiles_candidate/index_payload_v2.json")
_SHA = {}


def _file_sha(path, decode_envelope=False):
    """sha256 полезной нагрузки индекса; кэш по времени изменения файла."""
    import hashlib
    try:
        stamp = os.path.getmtime(path)
    except OSError:
        return None
    cached = _SHA.get(path)
    if cached and cached[0] == stamp:
        return cached[1]
    try:
        with open(path, "rb") as handle:
            data = handle.read()
        if decode_envelope:
            data = base64.b64decode(json.loads(data)["payload"])
    except (OSError, ValueError, KeyError):
        return None
    digest = hashlib.sha256(data).hexdigest()[:16]
    _SHA[path] = (stamp, digest)
    return digest


def _read_json(path):
    try:
        with open(path, encoding="utf-8") as handle:
            value = json.load(handle)
        return value if isinstance(value, dict) else None
    except (OSError, ValueError):
        return None


def _write_json(path, value):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as handle:
        json.dump(value, handle, ensure_ascii=False)
    os.replace(tmp, path)


def candidate_sha():
    return _file_sha(CANDIDATE_INDEX)


def live_sha():
    return _file_sha(os.path.join(WEBROOT, "roads_index_v2.json"), decode_envelope=True)


TASHKENT_OFFSET = 5 * 3600


# --- Выкатка: выпуск к водителям одной кнопкой (14.12) ----------------------
#
# Каждое изменение идёт к телефонам своим путём (каналом). Раздел «Выкатка»
# собирает их в один ВЫПУСК: снимок того, что вошло, шаги по каждому каналу,
# проверка раздачи и откат. Исполняет служба на маке владельца
# (server/release_runner.py): ключ подписи только там, панель лишь ставит
# выпуск в очередь и показывает, как он идёт.
RELEASE_CHANNELS = (
    ("cameras", "Решения по камерам", "скрыть, сдвинуть, тип", "минуты · телефоны берут в течение 3 ч"),
    ("camdb", "База камер", "новые камеры; сторона, тип и лимит у существующих",
     "минуты · телефоны берут в течение суток"),
    ("search", "Адреса и места", "адреса домов, места, другие названия улиц в поиске",
     "минуты · телефоны берут в течение суток"),
    ("map", "Карта", "точки, дороги, полосы, перекрёстки",
     "сборка на офисном компьютере ~4 ч · телефоны берут в течение 3 суток"),
    ("hotspots", "Места треног", "где часто ставят треногу — зона на месяц",
     "минуты · телефоны берут в течение суток"),
)
CHANNEL_TITLES = {key: title for key, title, _what, _when in RELEASE_CHANNELS}
RUNNER_STALE = 20 * 60      # мак молчит дольше — «не на связи»


def _json_or(value, default):
    try:
        return json.loads(value) if value else default
    except ValueError:
        return default


def meta_get(conn, key):
    row = conn.execute("SELECT value FROM release_meta WHERE key = ?", (key,)).fetchone()
    return row["value"] if row else None


def meta_set(conn, key, value):
    conn.execute("INSERT OR REPLACE INTO release_meta(key, value) VALUES(?, ?)", (key, str(value)))


def last_channel_done(conn, channel):
    row = conn.execute(
        "SELECT MAX(c.updated) FROM release_channels c JOIN releases r ON r.id = c.release_id "
        "WHERE c.channel = ? AND c.state = 'done' AND r.kind = 'release'", (channel,)).fetchone()
    return row[0] or 0


def camera_card_words(row, type_name=""):
    """«камера на светофоре, обе стороны, зона 25 м» — правка камеры словами для «Выкатки»."""
    covers = row["covers"] or ("one" if row["dir"] is not None else "both")
    covers = {"own": "own", "one": "own"}.get(covers, covers)
    words = camera_checks.describe(camera_checks.loads(row["checks"]), covers, type_name,
                                   camera_checks.loads(row["zone"]), camera_checks.loads(row["hours"]) or None)
    return words.replace("одна сторона", "в одну сторону") or type_name


def ready_items(conn):
    """Что сейчас готово к выкатке, по каналам: [{channel, items: [строки]}]."""
    out = {}
    rows = conn.execute("SELECT * FROM overrides WHERE published_at IS NULL ORDER BY decided_at").fetchall()
    ops = {"hide": "скрыть", "move": "сдвинуть", "retype": "сменить тип"}
    out["cameras"] = [f'{ops.get(row["op"], row["op"])}: #{row["camera_id"]} {camera_title(row["camera_id"])}'
                      for row in rows]
    items = []
    try:
        for row in conn.execute("SELECT * FROM camera_additions WHERE status = 'added' ORDER BY id"):
            items.append("новая: " + camera_card_words(row, NEW_CAMERA_TYPES.get(row["type"], row["type"]))
                         + (f' · {row["street"]}' if row["street"] else ""))
        for row in conn.execute("SELECT * FROM camera_edits WHERE status = 'pending' ORDER BY camera_id"):
            items.append(f'#{row["camera_id"]}: ' + camera_card_words(row, NEW_CAMERA_TYPES.get(row["type"], ""))
                         + (f', лимит {row["speed_limit"]}' if row["speed_limit"] else "")
                         + (", лимит снят" if row["clear_limit"] else ""))
    except sqlite3.OperationalError:
        pass
    out["camdb"] = items
    out["search"] = map_edits.search_patch_pending(conn, published_search_ids(conn))
    since = max(last_channel_done(conn, "map"), release_time_ts(tile_release()) or 0)
    map_edits.ensure_tables(conn)
    rows = conn.execute("SELECT kind, COUNT(*) n FROM map_edits WHERE status = ? AND updated > ? "
                        "AND kind != 'maxspeed' GROUP BY kind ORDER BY n DESC",
                        (map_edits.ACCEPTED, since)).fetchall()
    out["map"] = [f'{map_edits.kind_name(row["kind"])}: {row["n"]}' for row in rows]
    since = last_channel_done(conn, "hotspots")
    out["hotspots"] = [("место треноги: " if row["state"] == "active" else "убрать место: ")
                       + (row["street"] or f'{row["lat"]:.5f}, {row["lon"]:.5f}')
                       for row in conn.execute("SELECT * FROM tripod_spots WHERE updated > ? ORDER BY id",
                                               (since,))]
    return out


def release_time_ts(version):
    """Номер выпуска тайлов ГГММДДЧЧММ → время (Ташкент), или None."""
    try:
        text = str(version)
        moment = time.strptime(text[:10], "%y%m%d%H%M")
        return calendar_timegm(moment) - TASHKENT_OFFSET
    except (ValueError, TypeError):
        return None


def calendar_timegm(moment):
    import calendar
    return calendar.timegm(moment)


def active_release(conn):
    return conn.execute("SELECT * FROM releases WHERE state IN ('queued', 'running') "
                        "ORDER BY id LIMIT 1").fetchone()


def create_release(conn, who, channels, waivers=None, now=None):
    """Поставить выпуск в очередь. Состав замораживается снимком: то, что
    сохранят после нажатия, уйдёт следующим выпуском."""
    if active_release(conn):
        raise ValueError("уже идёт выпуск — дождитесь его конца")
    ready = ready_items(conn)
    wanted = [c for c, *_ in RELEASE_CHANNELS if c in channels and ready.get(c)]
    if not wanted:
        raise ValueError("выкатывать нечего")
    now = now or time.time()
    cur = conn.execute("INSERT INTO releases(kind, by, created, state) VALUES('release', ?, ?, 'queued')",
                       (who, now))
    # Номера камер с решениями — для отката: откат вернёт ровно их.
    camera_ids = [row["camera_id"] for row in
                  conn.execute("SELECT camera_id FROM overrides WHERE published_at IS NULL")]
    for channel in wanted:
        conn.execute("INSERT INTO release_channels(release_id, channel, items, ids, waiver, updated) "
                     "VALUES(?, ?, ?, ?, ?, ?)",
                     (cur.lastrowid, channel, json.dumps(ready[channel], ensure_ascii=False),
                      json.dumps(camera_ids if channel == "cameras" else []),
                      (waivers or {}).get(channel, ""), now))
    log_action(conn, None, "release_start", "выпуск №%d: %s" % (cur.lastrowid, ", ".join(
        CHANNEL_TITLES[c].lower() for c in wanted)), who=who)
    conn.commit()
    return cur.lastrowid


def create_rollback(conn, who, release_id, channels, now=None):
    if active_release(conn):
        raise ValueError("уже идёт выпуск — дождитесь его конца")
    rows = conn.execute("SELECT * FROM release_channels WHERE release_id = ? AND state = 'done'",
                        (release_id,)).fetchall()
    rows = [row for row in rows if row["channel"] in channels]
    if not rows:
        raise ValueError("в этом выпуске нечего откатывать")
    now = now or time.time()
    for row in rows:
        if row["channel"] == "cameras":
            # Решения этого выпуска снимаем — при выкладке снимок уйдёт без них,
            # и камеры вернутся как были. Записываем в журнал каждую.
            for camera_id in _json_or(row["ids"], []):
                conn.execute("DELETE FROM overrides WHERE camera_id = ?", (camera_id,))
                log_action(conn, camera_id, "restore", "откат выпуска №%d" % release_id, who=who)
    cur = conn.execute("INSERT INTO releases(kind, of_id, by, created, state) VALUES('rollback', ?, ?, ?, 'queued')",
                       (release_id, who, now))
    for row in rows:
        conn.execute("INSERT INTO release_channels(release_id, channel, items, before, updated) "
                     "VALUES(?, ?, ?, ?, ?)",
                     (cur.lastrowid, row["channel"], row["items"],
                      json.dumps({"before": _json_or(row["before"], {}), "after": _json_or(row["after"], {})}), now))
    log_action(conn, None, "release_rollback", "откат выпуска №%d" % release_id, who=who)
    conn.commit()
    return cur.lastrowid


def release_next(conn, now=None):
    """Служба мака берёт выпуск в работу."""
    row = conn.execute("SELECT * FROM releases WHERE state = 'queued' ORDER BY id LIMIT 1").fetchone()
    if not row:
        # Выпуск, брошенный посреди работы (мак выключили), подхватываем снова.
        row = conn.execute("SELECT * FROM releases WHERE state = 'running' ORDER BY id LIMIT 1").fetchone()
        if not row:
            return None
    now = now or time.time()
    conn.execute("UPDATE releases SET state = 'running', started = COALESCE(started, ?) WHERE id = ?",
                 (now, row["id"]))
    conn.commit()
    channels = []
    for ch in conn.execute("SELECT * FROM release_channels WHERE release_id = ? ORDER BY rowid", (row["id"],)):
        if ch["state"] in ("done", "skipped"):
            continue
        item = {"channel": ch["channel"], "waiver": ch["waiver"] or ""}
        if row["kind"] == "rollback":
            item["rollback"] = _json_or(ch["before"], {})
        channels.append(item)
    return {"id": row["id"], "kind": row["kind"], "of": row["of_id"], "by": row["by"], "channels": channels}


def ingest_build_report(conn, report, now=None):
    """Отчёт сборки карты → статусы правок. Зовёт `admin.py --ingest-build-report`
    (офисный компьютер везёт edits_report.json вместе с кандидатом)."""
    map_edits.ensure_tables(conn)
    laid, failed, unknown = map_edits.ingest_build_report(conn, report)
    meta_set(conn, "build_report_at", now or time.time())
    log_action(conn, None, "build-report",
               f"отчёт сборки: легло {laid}, не легло {failed}, неизвестных {unknown}", who="сборка")
    conn.commit()
    return {"laid": laid, "failed": failed, "unknown": unknown}


def release_map_built(conn, release_id):
    """Карта опубликована: правкам, вошедшим в эту сборку (по отчёту), —
    PUBLISHED и номер выпуска. Нет отчёта — ничего не ставим и не врём."""
    map_edits.ensure_tables(conn)
    marked = map_edits.mark_published_by_report(conn, release_id)
    failed = [e["id"] for e in map_edits.not_laid(conn)]
    meta_set(conn, f"rel{int(release_id)}_notlaid", json.dumps(failed))
    meta_set(conn, f"rel{int(release_id)}_marked", marked)
    log_action(conn, None, "release-map-built",
               f"выпуск №{int(release_id)}: у водителей {marked} правок, не легло {len(failed)}", who="выкатка")
    conn.commit()
    return {"marked": marked, "notLaid": len(failed)}


FRAME_DEGREES = 0.01      # ≈ 1 км: кусок карты, который хватает на один предпросмотр


def release_frames(conn, limit=12):
    """Участки с правками, которые уйдут в карту: [{lat, lon, count, kinds}].

    Группируются по клеткам ~1 км — на каждую предпросмотр собирается
    отдельно, а переключатель «было / стало» уже есть в конструкторе."""
    since = max(last_channel_done(conn, "map"), release_time_ts(tile_release()) or 0)
    map_edits.ensure_tables(conn)
    cells = {}
    skip = map_edits.ROUTE_KINDS | map_edits.LIMIT_KINDS
    for row in conn.execute("SELECT kind, geom, min_lat, max_lat, min_lon, max_lon FROM map_edits "
                            "WHERE status = ? AND updated > ? AND min_lat IS NOT NULL",
                            (map_edits.ACCEPTED, since)):
        if row["kind"] in skip:
            continue
        lat, lon = (row["min_lat"] + row["max_lat"]) / 2, (row["min_lon"] + row["max_lon"]) / 2
        key = (int(lat // FRAME_DEGREES), int(lon // FRAME_DEGREES))
        cell = cells.setdefault(key, {"n": 0, "lat": 0.0, "lon": 0.0, "kinds": {}})
        cell["n"] += 1
        cell["lat"] += lat
        cell["lon"] += lon
        name = map_edits.kind_name(row["kind"])
        cell["kinds"][name] = cell["kinds"].get(name, 0) + 1
    frames = [{"lat": c["lat"] / c["n"], "lon": c["lon"] / c["n"], "count": c["n"], "kinds": c["kinds"]}
              for c in cells.values()]
    frames.sort(key=lambda f: -f["count"])
    return frames[:limit]


def editor_spot(lat, lon, token="", zoom=18):
    return u("/editor") + f"#{lat:.5f},{lon:.5f},{zoom}" + (f",{token}" if token else "")


def release_edits_html(conn, release_id):
    """Правки карты, вошедшие в выпуск, и «не легли: N» — со ссылками в конструктор."""
    map_edits.ensure_tables(conn)
    edits = map_edits.release_edits(conn, release_id)
    failed_ids = _json_or(meta_get(conn, f"rel{int(release_id)}_notlaid"), [])
    parts = []
    if edits:
        items = []
        for e in edits[:60]:
            point = (e["draw"] or {}).get("point") or [0, 0]
            href = editor_spot(point[1], point[0], "e%d" % e["id"])
            items.append(f'<li><a href="{esc(href)}">#{e["id"]} · {esc(map_edits.kind_name(e["kind"]))}</a></li>')
        rows = "".join(items)
        more = f'<li class="muted">…и ещё {len(edits) - 60}</li>' if len(edits) > 60 else ""
        parts.append(f'<details><summary>Правки карты в выпуске: {len(edits)}</summary>'
                     f'<ul class="rel-items">{rows}{more}</ul></details>')
    if failed_ids:
        parts.append(f'<div class="muted">Не легли на дорогу: <b>{len(failed_ids)}</b> — '
                     f'<a href="{esc(u("/editor"))}">показать в «Что поправить»</a></div>')
    return "".join(parts)


def release_report(conn, body, now=None):
    try:
        release_id = int(body["release"])
        channel = str(body["channel"])
    except (KeyError, TypeError, ValueError):
        raise ValueError("нужны release и channel")
    row = conn.execute("SELECT * FROM release_channels WHERE release_id = ? AND channel = ?",
                       (release_id, channel)).fetchone()
    if not row:
        raise ValueError("нет такого канала в выпуске")
    state = body.get("state") or row["state"]
    if state not in ("running", "done", "failed", "skipped"):
        raise ValueError("неизвестное состояние")
    before = row["before"]
    after = row["after"]
    kind = conn.execute("SELECT kind FROM releases WHERE id = ?", (release_id,)).fetchone()["kind"]
    if body.get("before") and kind == "release":
        before = json.dumps(body["before"], ensure_ascii=False)
    if body.get("after"):
        after = json.dumps(body["after"], ensure_ascii=False)
    conn.execute(
        "UPDATE release_channels SET state = ?, step = ?, total = ?, message = ?, error = ?, gate = ?, "
        "before = ?, after = ?, updated = ? WHERE release_id = ? AND channel = ?",
        (state, int(body.get("step") or row["step"] or 0), int(body.get("total") or row["total"] or 0),
         str(body.get("message") or "")[:300], str(body.get("error") or "")[:800], 1 if body.get("gate") else 0,
         before, after, now or time.time(), release_id, channel))
    conn.commit()
    if channel == "map" and state == "done" and kind == "release" and row["state"] != "done":
        release_map_built(conn, release_id)
    return {"ok": True}


def release_finish(conn, release_id, now=None):
    states = [row["state"] for row in conn.execute(
        "SELECT state FROM release_channels WHERE release_id = ?", (release_id,))]
    good = [s for s in states if s in ("done", "skipped")]
    if states and len(good) == len(states):
        state = "done"
    elif good:
        state = "partial"
    else:
        state = "failed"
    conn.execute("UPDATE releases SET state = ?, finished = ? WHERE id = ?", (state, now or time.time(), release_id))
    conn.commit()
    release_notify(conn, release_id, state)
    return state


def release_notify(conn, release_id, state):
    """Итог выпуска — в Телеграм владельцу. Молча, если канал не настроен."""
    try:
        import notify
        if not notify.is_configured():
            return
        row = conn.execute("SELECT * FROM releases WHERE id = ?", (release_id,)).fetchone()
        lines = []
        for c in conn.execute("SELECT * FROM release_channels WHERE release_id = ? ORDER BY rowid", (release_id,)):
            mark = {"done": "✓", "skipped": "—", "failed": "✗"}.get(c["state"], "·")
            text = c["error"] if c["state"] == "failed" else c["message"]
            lines.append(f'{mark} {CHANNEL_TITLES.get(c["channel"], c["channel"])}: {text or ""}'.rstrip(": "))
        title = ("Откат выпуска №%d" % row["of_id"]) if row["kind"] == "rollback" else ("Выпуск №%d" % release_id)
        verdict = RELEASE_STATE_TAGS.get(state, ("", state))[1]
        # send_now: зовётся из короткого процесса (ssh от службы мака) — фоновый поток умер бы вместе с ним.
        notify.send_now(notify.escape(f"{title}: {verdict}\n" + "\n".join(lines)))
    except Exception as error:  # noqa: BLE001 — уведомление не должно ломать выпуск
        sys.stderr.write(f"release_notify: {error}\n")


def channel_percent(row):
    if row["state"] in ("done", "skipped", "failed", "cancelled"):
        return 100
    if row["state"] == "running" and row["total"]:
        return max(5, min(97, round(100 * row["step"] / row["total"])))
    return 3 if row["state"] == "running" else 0


def runner_seen(conn, now=None):
    value = meta_get(conn, "runner_seen")
    try:
        return (now or time.time()) - float(value)
    except (TypeError, ValueError):
        return None


def _ago(seconds):
    if seconds is None:
        return "ни разу"
    minutes = int(seconds // 60)
    if minutes < 1:
        return "только что"
    if minutes < 60:
        return f"{minutes} мин назад"
    hours = minutes // 60
    return f"{hours} ч назад" if hours < 48 else f"{hours // 24} дн назад"


RELEASE_STATE_TAGS = {
    "queued": ("warn", "в очереди"), "running": ("", "идёт"), "done": ("ok", "выпущено"),
    "partial": ("warn", "выпущено частично"), "failed": ("bad", "не вышло"), "cancelled": ("", "отменён"),
}
CHANNEL_STATE_TAGS = {
    "queued": ("", "ждёт"), "running": ("", "идёт"), "done": ("ok", "готово"),
    "failed": ("bad", "ошибка"), "skipped": ("", "нечего"), "cancelled": ("", "отменён"),
}


def release_card(conn, release, live=True, mac=""):
    channels = conn.execute("SELECT * FROM release_channels WHERE release_id = ? ORDER BY rowid",
                            (release["id"],)).fetchall()
    percent = round(sum(channel_percent(c) for c in channels) / max(1, len(channels)))
    active = release["state"] in ("queued", "running")
    failed = any(c["state"] == "failed" for c in channels)
    tone, label = RELEASE_STATE_TAGS.get(release["state"], ("", release["state"]))
    kind = "Откат выпуска №%d" % release["of_id"] if release["kind"] == "rollback" else "Выпуск №%d" % release["id"]
    head = (f'<div class="rel-head"><b>{esc(kind)}</b><span class="tag {tone}">{esc(label)}</span>'
            f'<span class="muted">{esc(release["by"] or "—")} · {esc(ago(release["created"]))}</span>'
            f'<span class="rel-pct">{percent}%</span></div>')
    bar_cls = {"done": "ok", "partial": "part", "failed": "bad"}.get(release["state"], "")
    bar = (f'<div class="progress {bar_cls}{" live" if active else ""}" role="progressbar" '
           f'aria-valuenow="{percent}" aria-valuemin="0" aria-valuemax="100"><i style="width:{percent}%"></i></div>')
    rows = []
    for c in channels:
        ctone, clabel = CHANNEL_STATE_TAGS.get(c["state"], ("", c["state"]))
        pct = channel_percent(c)
        detail = c["error"] if c["state"] == "failed" else c["message"]
        if c["state"] == "queued" and release["state"] == "queued":
            detail = "ждёт мак владельца"
        steps = f' · шаг {c["step"]} из {c["total"]}' if c["state"] == "running" and c["total"] else ""
        extra = ""
        if c["state"] == "failed" and not active and release["kind"] == "release":
            reason = ('<input name="waiver" required minlength="8" placeholder="Почему выкатываем, хотя ворота '
                      'остановили (уйдёт в журнал)">' if c["gate"] else "")
            extra = (f'<form method="post" action="{esc(u("/release/retry"))}" class="rel-retry">'
                     f'<input type="hidden" name="release" value="{release["id"]}">'
                     f'<input type="hidden" name="channel" value="{esc(c["channel"])}">{reason}'
                     f'<button type="submit" class="{"" if c["gate"] else "primary"}">'
                     f'{"Выкатить, пропустив ворота" if c["gate"] else "Повторить"}</button></form>')
        rows.append(
            f'<div class="rel-ch {esc(c["state"])}"><div class="rel-ch-head"><b>{esc(CHANNEL_TITLES.get(c["channel"], c["channel"]))}</b>'
            f'<span class="tag {ctone}">{esc(clabel)}</span><span class="muted">{esc(detail or "")}{esc(steps)}</span></div>'
            f'<div class="progress thin {"bad" if c["state"] == "failed" else ("ok" if c["state"] == "done" else "")}">'
            f'<i style="width:{pct}%"></i></div>{extra}</div>')
    actions = ""
    if release["state"] == "queued":
        actions = (f'<form method="post" action="{esc(u("/release/cancel"))}" class="rel-acts">'
                   f'<input type="hidden" name="release" value="{release["id"]}">'
                   '<button type="submit" class="ghost">Отменить, пока не начался</button></form>')
    live_attrs = (f' hx-get="{esc(u("/release/live"))}" hx-trigger="every 3s" hx-swap="outerHTML"'
                  if live and active else "")
    return (f'<div id="rel-live"{live_attrs}>{mac}<div class="card rel">{head}{bar}{"".join(rows)}{actions}</div></div>')


def mac_line(conn, now=None):
    seen = runner_seen(conn, now)
    if seen is None or seen > RUNNER_STALE:
        return (f'<div class="warnline-card"><b>Мак владельца не на связи</b> — последний раз {esc(_ago(seen))}. '
                'Выпуск встанет в очередь и начнётся, когда мак проснётся.</div>')
    return f'<div class="muted macline">● Мак владельца на связи — {esc(_ago(seen))}. Подпись и выкладка — на нём.</div>'


def release_live(conn):
    """Кусок страницы с идущим выпуском — его опрашивает htmx раз в 3 с."""
    current = active_release(conn) or conn.execute(
        "SELECT * FROM releases ORDER BY id DESC LIMIT 1").fetchone()
    if not current:
        return f'<div id="rel-live">{mac_line(conn)}</div>'
    return release_card(conn, current, mac=mac_line(conn))


def release_page(conn, who):
    current = active_release(conn)
    last = conn.execute("SELECT * FROM releases ORDER BY id DESC LIMIT 1").fetchone()
    live = (release_card(conn, current or last, mac=mac_line(conn)) if (current or last)
            else f'<div id="rel-live">{mac_line(conn)}</div>')
    ready = ready_items(conn) if not current else {}
    total = sum(len(v) for v in ready.values())
    cards = []
    for key, title, what, when in RELEASE_CHANNELS:
        items = ready.get(key) or []
        disabled = "" if items and not current else " disabled"
        listing = "".join(f"<li>{esc(item)}</li>" for item in items[:40])
        more = f'<li class="muted">…и ещё {len(items) - 40}</li>' if len(items) > 40 else ""
        body = (f'<details><summary>Что входит</summary><ul class="rel-items">{listing}{more}</ul></details>'
                if items else '<div class="muted">Нечего — всё уже у водителей.</div>')
        cards.append(
            f'<label class="chan{" empty" if not items else ""}"><input type="checkbox" name="channel" value="{key}"'
            f'{" checked" if items else ""}{disabled} @change="recount">'
            f'<div class="chan-body"><div class="chan-head"><b>{esc(title)}</b>'
            f'<span class="count">{len(items)}</span></div>'
            f'<div class="muted">{esc(what)}</div><div class="muted when">{esc(when)}</div>{body}</div></label>')
    start = "" if current else (
        f'<div x-data="dialog" @keydown.window="onKey">'
        f'<div class="rel-start"><button type="button" class="primary big" @click="show" :disabled="none">'
        f'<span x-text="label">Выкатить выбранное</span></button>'
        f'<span class="muted">Состав замораживается в момент нажатия: что сохранят после — уйдёт следующим выпуском.</span></div>'
        f'<div class="dialog" x-show="open" x-cloak><div class="dialog-box"><b>Выкатить к водителям?</b>'
        f'<p class="muted">Мак владельца подпишет и выложит выбранное. Карта собирается около 4 часов — '
        f'остальное выйдет раньше, не дожидаясь её. Если ворота остановят карту, она не выйдет, '
        f'а здесь появится причина.</p>'
        f'<div class="dialog-acts"><button type="submit" class="primary">Выкатить</button>'
        f'<button type="button" class="ghost" @click="hide">Отмена</button></div></div></div></div>')
    form = (f'<form method="post" action="{esc(u("/release/start"))}" x-data="picker" @change="recount">'
            f'<div class="chans">{"".join(cards)}</div>{start}</form>')
    if current:
        form = ('<div class="muted rel-wait">Пока идёт выпуск №%d, новые изменения копятся здесь и уйдут '
                'следующим выпуском. Страница обновится сама, когда он закончится.</div>' % current["id"])
    info = ('<div class="muted rel-info">Не входят в выпуск: <b>ограничения скорости</b> — собираются 2-го числа '
            'каждого месяца; <b>запреты для маршрута</b> — со сборкой графа маршрутов (раз в месяц, в первый '
            'понедельник); <b>тренога на сегодня</b> — видна водителям сразу.</div>')
    before_after = ""
    if not current:
        failed_now = map_edits.not_laid(conn)
        if failed_now:
            before_after += (f'<div class="warnline-card"><b>Не легли на дорогу: {len(failed_now)}</b> — '
                             f'сборка не нашла для них места, на карте их не будет. '
                             f'<a href="{esc(u("/editor"))}">Показать в конструкторе</a></div>')
        frames = release_frames(conn)
        if frames:
            rows = "".join(
                f'<li><b>{f["count"]}</b> · {esc(", ".join(f"{k}: {n}" for k, n in f["kinds"].items()))} · '
                f'<a class="btn small" href="{esc(editor_spot(f["lat"], f["lon"], "p", 17))}">Показать было / стало</a></li>'
                for f in frames)
            before_after += (f'<details class="rel-frames"><summary>Что изменится на карте: участков {len(frames)}</summary>'
                             f'<div class="muted">Конструктор соберёт квартал с правками и покажет его так, как увидит водитель; '
                             f'кнопка в панели переключает «было / стало».</div><ul class="rel-items">{rows}</ul></details>')
    history = []
    rolled = {r["of_id"] for r in conn.execute(
        "SELECT of_id FROM releases WHERE kind = 'rollback' AND state IN ('done', 'partial')")}
    for row in conn.execute("SELECT * FROM releases ORDER BY id DESC LIMIT 30"):
        tone, label = RELEASE_STATE_TAGS.get(row["state"], ("", row["state"]))
        if row["id"] in rolled:
            tone, label = "", "откачен"
        chans = conn.execute("SELECT channel, state FROM release_channels WHERE release_id = ? ORDER BY rowid",
                             (row["id"],)).fetchall()
        what = ", ".join(f'{CHANNEL_TITLES.get(c["channel"], c["channel"]).lower()}'
                         f'{" ✓" if c["state"] == "done" else " ✗" if c["state"] == "failed" else ""}' for c in chans)
        kind = f'откат №{row["of_id"]}' if row["kind"] == "rollback" else f'№{row["id"]}'
        can_back = (row["kind"] == "release" and not current and row["id"] not in rolled
                    and any(c["state"] == "done" for c in chans))
        back = ""
        if can_back:
            boxes = "".join(f'<label><input type="checkbox" name="channel" value="{esc(c["channel"])}" checked> '
                            f'{esc(CHANNEL_TITLES.get(c["channel"], c["channel"]))}</label>'
                            for c in chans if c["state"] == "done")
            back = (f'<div x-data="dialog" @keydown.window="onKey"><button type="button" class="ghost small" @click="show">'
                    f'Откатить</button><div class="dialog" x-show="open" x-cloak><form class="dialog-box" method="post" '
                    f'action="{esc(u("/release/rollback"))}"><b>Откатить выпуск №{row["id"]}?</b>'
                    f'<p class="muted">Вернём то, что было до него. Телефоны возьмут прежнее при следующей проверке.</p>'
                    f'<input type="hidden" name="release" value="{row["id"]}"><div class="rel-boxes">{boxes}</div>'
                    f'<div class="dialog-acts"><button type="submit" class="danger">Откатить</button>'
                    f'<button type="button" class="ghost" @click="hide">Отмена</button></div></form></div></div>')
        included = (release_edits_html(conn, row["id"])
                    if row["kind"] == "release" and any(c["channel"] == "map" and c["state"] == "done"
                                                         for c in chans) else "")
        history.append(f'<tr id="rel-{row["id"]}"><td>{esc(kind)}</td><td><span class="tag {tone}">{esc(label)}</span></td>'
                       f'<td>{esc(what)}{included}</td><td class="muted">{esc(row["by"] or "—")}</td>'
                       f'<td class="muted">{esc(ago(row["created"]))}</td><td>{back}</td></tr>')
    hist = ('<h2>Журнал выпусков</h2><table class="rel-hist"><tbody>' + "".join(history) + '</tbody></table>'
            if history else "")
    body = (f'<h1>Выкатка к водителям</h1>{live}'
            f'<h2>Готово к выкатке{" · " + str(total) if not current else ""}</h2>{form}{before_after}{info}{hist}')
    head = (f'<script src="{esc(static_url("vendor/htmx.min.js"))}" defer></script>'
            f'<script src="{esc(static_url("ui.js"))}" defer></script>'
            f'<script src="{esc(static_url("vendor/alpine-csp.min.js"))}" defer></script>')
    return page("/release", "Выкатка", body, head=head)


def next_roads_build(now=None):
    """Когда следующая воскресная сборка дорог — для ответа «когда моя правка
    будет у водителей». Время Ташкента (UTC+5, без перехода на летнее)."""
    now = time.time() if now is None else now
    local = now + TASHKENT_OFFSET
    day = int(local // DAY)
    weekday = (day + 3) % 7          # 1970-01-01 — четверг; 0 = понедельник
    target = (day + (ROADS_BUILD_WEEKDAY - weekday) % 7) * DAY \
        + ROADS_BUILD_HOUR * 3600 + ROADS_BUILD_MINUTE * 60
    if target <= local:
        target += 7 * DAY
    return target - TASHKENT_OFFSET


def release_time(version):
    """Номер выпуска тайлов — это дата и время сборки: ГГММДДЧЧММ."""
    try:
        text = f"{int(version):010d}"
        return f"{text[4:6]}.{text[2:4]}.20{text[0:2]} {text[6:8]}:{text[8:10]}"
    except (TypeError, ValueError):
        return "неизвестно"


def split_page(active, title, listing, data_json="[]", counts=None):
    """Список слева, карта справа (наша, как у водителя) — для очередей, у
    которых есть место на земле: камеры, кандидаты, метки. Решение о камере
    без карты не принимается, а таскать её из списка в другую вкладку —
    потерять место в очереди. Карту и действия ведёт static/moderate.js."""
    header, two = nav(active, counts)
    return f"""<!doctype html><html lang="ru"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex, nofollow">
<title>{esc(title)} · RadarMap</title>
<link rel="stylesheet" href="{static_url("vendor/maplibre-gl.css")}">
<style>{CSS}
.list .tabsrow{{display:flex;flex-wrap:wrap;gap:0 4px;margin:0 0 12px;border-bottom:1px solid var(--stroke)}}
.list .tabsrow a{{padding:8px 10px;text-decoration:none;color:var(--text-2);font-size:13px;font-weight:600;white-space:nowrap}}
.list .tabsrow a.on{{color:var(--accent);box-shadow:inset 0 -2px 0 var(--accent)}}
.list .card{{padding:12px 14px}}
.list .card .head{{display:flex;gap:8px;align-items:flex-start}}
.list .card .head b{{flex:1;font-size:14px;line-height:1.35}}
.list .card .acts{{display:flex;gap:6px;flex-wrap:wrap;margin-top:10px;align-items:center}}
.list .card .acts button,.list .card .acts .btn{{margin:0}}
.list .card.gone{{opacity:.45;pointer-events:none}}
.list .chips{{display:flex;gap:6px;flex-wrap:wrap;margin:0 0 10px}}
.list .chip{{padding:4px 10px;border:1px solid var(--stroke);border-radius:999px;font-size:12px;font-weight:600;color:var(--text-2);text-decoration:none}}
.list .chip.on{{border-color:var(--accent);background:var(--accent-soft);color:var(--accent)}}
.list .groupcap{{font-size:12px;font-weight:700;color:var(--text-2);margin:12px 0 4px}}
.addrow{{display:flex;gap:10px;align-items:center;margin:0 0 12px;flex-wrap:wrap}}
.livecard{{border-color:var(--accent);box-shadow:0 0 0 2px var(--accent-soft)}}
.livecard select{{width:100%}}
.livecard .acts{{display:flex;gap:6px;flex-wrap:wrap;margin-top:10px}}
.livecard .acts button,.livecard > button{{margin:8px 6px 0 0}}
.warnline{{color:var(--warn);font-size:13px;margin:6px 0}}
.fieldcap{{font-size:12px;font-weight:700;color:var(--text-2);margin:12px 0 5px}}
.facing{{font-size:14px;font-weight:700;color:var(--accent);margin:8px 0 4px}}
.facing:empty{{display:none}}
.facing.small{{font-size:12px;font-weight:600;margin:4px 0 0}}
.conehandle{{width:28px;height:28px;border-radius:50%;background:#0b62d0;color:#fff;font-size:16px;font-weight:700;
  display:flex;align-items:center;justify-content:center;border:2px solid #fff;box-shadow:0 2px 8px rgba(0,0,0,.35);cursor:grab}}
.seg{{display:flex;gap:6px;flex-wrap:wrap}}
.seg button{{flex:1 1 0;min-width:0;overflow-wrap:anywhere;margin:0;display:flex;flex-direction:column;
  align-items:flex-start;gap:1px;padding:7px 9px;text-align:left;font-weight:600}}
.seg button span{{font-size:11px;font-weight:400;color:var(--text-2);line-height:1.25}}
.seg button.on{{border-color:var(--accent);background:var(--accent-soft);color:var(--accent);box-shadow:inset 0 0 0 1px var(--accent)}}
.popacts{{display:flex;gap:6px;flex-wrap:wrap;margin-top:8px}}
.popacts button,.popacts .btn{{margin:0;min-height:32px;padding:5px 10px}}
.qmove{{width:34px;height:34px;border-radius:50%;background:center/30px no-repeat;
  box-shadow:0 0 0 3px #0b62d0,0 3px 10px rgba(0,0,0,.35);cursor:grab}}
.addrow .btn{{margin:0}}
.addrow .muted{{font-size:12px;flex:1;min-width:160px}}
.camchip{{display:inline-block;width:10px;height:10px;border-radius:50%;margin-right:6px;vertical-align:middle}}
.maplibregl-popup-content{{border-radius:10px;font-size:13px;box-shadow:var(--shadow)}}
</style></head>
<body class="{"two" if two else ""} split" data-base="{esc(BASE)}">{header}
<main id="qmain" data-items="{esc(data_json)}" data-kind="{esc(active.strip('/'))}">
<section class="list" id="qlist">{listing}</section>
<section class="mapcol"><div id="qmap"></div></section></main>
<script src="{static_url("vendor/maplibre-gl.js")}"></script>
<script src="{static_url("camera_form.js")}"></script>
<script src="{static_url("moderate.js")}"></script>
</body></html>"""


def login_page(message="", secure=True, configured=True):
    """Форма входа. Отдельно от page(): вкладок здесь быть не должно —
    по ним ещё нельзя ходить, а ссылки, ведущие на отказ, только злят."""
    if not secure:
        note = ("Панель открыта по незашифрованному соединению. Пароль ушёл бы "
                "открытым текстом, поэтому вход отключён. Откройте её через "
                "ssh-туннель или настройте HTTPS (server/HTTPS.md).")
        form = f'<div class="empty">{esc(note)}</div>'
    elif not configured:
        note = ("Пароль ещё не задан. На сервере: python3 admin.py --set-password")
        form = f'<div class="empty">{esc(note)}</div>'
    else:
        # Имя необязательно: так входили до появления учётных записей, и
        # пустое поле по-прежнему означает владельца. Требовать его сразу
        # значило бы выкинуть из панели единственного человека при обновлении.
        form = (f'<form method="post" action="{u("/login")}">'
                '<input type="text" name="name" placeholder="Имя (пусто — владелец)" '
                'autocomplete="username">'
                '<input type="password" name="password" placeholder="Пароль" '
                'autofocus autocomplete="current-password" required>'
                '<button type="submit">Войти</button></form>')
    error = f'<div class="err">{esc(message)}</div>' if message else ""
    return f"""<!doctype html><html lang="ru"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex, nofollow">
<title>Вход · RadarMap</title><style>{CSS}
.login{{max-width:320px;margin:15vh auto;text-align:center}}
.login input{{width:100%;padding:12px;margin:8px 0;border-radius:8px;
border:1px solid #2b3038;background:#16191f;color:#e7e9ee;font-size:16px}}
.login button{{width:100%;padding:12px;font-size:16px}}
.err{{color:#ff6b6b;margin:8px 0;font-size:14px}}</style></head>
<body><main><div class="login"><h1>RadarMap</h1>{error}{form}</div></main></body></html>"""


def ago(timestamp):
    if not timestamp:
        return "—"
    seconds = max(0, time.time() - timestamp)
    if seconds < 3600:
        return f"{int(seconds // 60)} мин назад"
    if seconds < DAY:
        return f"{int(seconds // 3600)} ч назад"
    return f"{int(seconds // DAY)} дн назад"


def osm_link(lat, lon, text="на карте"):
    if lat is None or lon is None:
        return ""
    return (f'<a class="map" target="_blank" rel="noopener" '
            f'href="https://www.openstreetmap.org/?mlat={lat}&mlon={lon}#map=18/{lat}/{lon}">'
            f'{esc(text)}</a>')


# --------------------------------------------------------------------------
# Положение камеры: карта и очередь подозрительных
# --------------------------------------------------------------------------

# Классы дорог, на которых камера действительно стоит над потоком машин.
# Тот же список, что в приложении (Camera.hasTrustedRoadProfile): снап части
# камер сел на тротуар, переход или платформу — их положение под вопросом
# в первую очередь, и приложение по такому «профилю» ничего не глушит.
VEHICLE_ROAD_CLASSES = {"motorway", "trunk", "primary", "secondary", "tertiary",
                        "residential", "service", "unclassified", "living_street"}

# Предел переноса — тот же, что в приложении (AppConfig.overrideMaxMoveMeters).
# Держим числом здесь, чтобы панель отказывала СРАЗУ, а не показывала правку,
# которую телефоны молча отвергнут.
MAX_MOVE_METERS = 500


def camera_state(camera_id, camera, reported, overrides):
    """Числовой код состояния для карты. Цвет маркера — это и есть очередь
    работы: отдельный список не нужен, если видно, где чинить.

    Порядок важен: уже принятое решение перекрывает любые признаки, жалоба
    водителя перекрывает догадку алгоритма.
    """
    if camera_id in overrides:
        # Что именно решено — видно на карте сразу, без щелчка (владелец,
        # 14.12: «скрыл, а на карте она как была»).
        op = overrides[camera_id]["op"] if hasattr(overrides[camera_id], "keys") else ""
        return {"hide": STATE_HIDDEN, "move": STATE_MOVED}.get(op, STATE_DECIDED)
    if reported.get(camera_id):
        return STATE_COMPLAINT
    road_class = camera.get("cls") or ""
    if (road_class and road_class not in VEHICLE_ROAD_CLASSES
            and not road_class.endswith("_link")) or not camera.get("road"):
        return STATE_SUSPECT
    return STATE_PLAIN


STATE_PLAIN, STATE_SUSPECT, STATE_COMPLAINT, STATE_DECIDED = 0, 1, 2, 3
STATE_HIDDEN, STATE_MOVED, STATE_EDITED = 4, 5, 6


def wrong_location_reports(conn):
    """id камеры → сколько открытых жалоб «стоит не там»."""
    reported = {}
    try:
        for row in conn.execute(
                "SELECT camera_id, COUNT(*) n FROM camera_reports "
                "WHERE reason = 'wrong_location' AND resolved = 0 GROUP BY camera_id"):
            reported[row["camera_id"]] = row["n"]
    except sqlite3.OperationalError:
        pass   # таблицу создаёт api.py; см. ensure_api_tables
    return reported


def pending_overrides(conn):
    """id → строка правки. Только непубликованные интересуют карту."""
    return {row["camera_id"]: row for row in conn.execute(
        "SELECT camera_id, op, lat, lon FROM overrides")}


CAMERA_TYPE_CODES = {"Стационар радар": "r", "Statsionar radar": "r", "Стационар камера": "c",
                     "Интеллектуал + радар": "i", "Intellektual + radar": "i", "Тренога": "t",
                     "Передвижной радар": "t"}


def cameras_payload(conn, box=None):
    """Компактная выдача для карты: [id, lat, lon, состояние, тип].

    Тип — буква (r радар, c камера, i интеллектуальная, t тренога): по ней
    конструктор рисует значок, как в приложении.

    Массивами, а не объектами: 3467 камер с именами полей — это лишние 200 КБ
    на каждом открытии панели, и через ssh-туннель это заметно.

    box = (юг, запад, север, восток) — только камеры в рамке (по месту с
    учётом переноса): конструктору вблизи не нужна вся страна.
    """
    reported = wrong_location_reports(conn)
    overrides = pending_overrides(conn)
    edits = pending_camera_edits(conn)
    items = []
    for camera_id, camera in cameras().items():
        row = overrides.get(camera_id)
        lat = row["lat"] if row and row["op"] == "move" and row["lat"] else camera["lat"]
        lon = row["lon"] if row and row["op"] == "move" and row["lon"] else camera["lon"]
        if box is not None and not (box[0] <= lat <= box[2] and box[1] <= lon <= box[3]):
            continue
        # Сторона — только когда база её доказывает (как Camera.allowsDirectionGate
        # в приложении: dir есть и стороны поделены). Перенесённая камера
        # профиль теряет — стороны у неё нет.
        moved = bool(row and row["op"] == "move")
        proven = (camera.get("dir") is not None and not moved
                  and (camera.get("twin") is True or camera.get("split") is False))
        state = camera_state(camera_id, camera, reported, overrides)
        if camera_id in edits and state in (STATE_PLAIN, STATE_SUSPECT):
            state = STATE_EDITED
        # Правка, ждущая выпуска базы, видна на самой камере: её тип и сторона.
        edit = edits.get(camera_id)
        kind = (edit or {}).get("type") or CAMERA_TYPE_CODES.get(camera.get("type") or "", "c")
        side = int(camera["dir"]) if proven else None
        covers = camera.get("covers") if camera.get("covers") in camera_checks.COVERS else None
        checks = camera.get("checks")
        if camera.get("covers") in camera_checks.COVERS and camera.get("dir") is not None and not moved:
            side = int(camera["dir"])    # объектив известен и при «обе стороны»
        if edit:
            # «Обе стороны» без направления не стирают то, что база знает про объектив.
            side = edit["dir"] if edit.get("dir") is not None else side
            covers, checks = edit.get("covers"), edit.get("checks") or checks
        entry = [camera_id, round(lat, 6), round(lon, 6), state, kind, side]
        if covers or checks:
            # Хвост — только у камер с видом: у остальных 3 700 строк он не нужен.
            entry += [covers, checks]
        items.append(entry)
    return items


# --- Новая камера из конструктора -------------------------------------------
#
# Тип — строкой базы, как её читает приложение (CameraType). Направление —
# только когда модератор сказал «снимает в одну сторону»: тогда в базу уходят
# dir и twin=true («стороны поделены»), и приложение перестаёт предупреждать
# на встречке. «В обе стороны» — dir нет, приложение предупреждает в обе
# стороны, как и для любой камеры, о которой это неизвестно.
# Лимит, который принимает приложение, — 20–150; панель берёт 20–130, как знаки
# на наших дорогах: всё, что за этим, выбрасывалось бы молча.
LIMIT_MIN, LIMIT_MAX = map_edits.LIMIT_MIN, map_edits.LIMIT_MAX
NEW_CAMERA_TYPES = {"r": "Стационар радар", "c": "Стационар камера", "i": "Интеллектуал + радар"}
OSM_CLASS = {1: "motorway", 2: "trunk", 3: "primary", 4: "secondary", 5: "tertiary",
             6: "residential", 7: "service"}


def camera_addition_problem(body):
    try:
        lat, lon = float(body.get("lat")), float(body.get("lon"))
    except (TypeError, ValueError):
        return "нужны lat и lon"
    if not (37.0 <= lat <= 45.7 and 55.9 <= lon <= 73.2):
        return "точка вне Узбекистана"
    if body.get("type") not in NEW_CAMERA_TYPES:
        return "выберите тип камеры"
    if body.get("dir") is not None:
        try:
            if not 0 <= int(body["dir"]) < 360:
                return "направление 0–359°"
        except (TypeError, ValueError):
            return "направление — число"
    limit = body.get("speedLimit")
    if limit not in (None, ""):
        try:
            limit = int(limit)
        except (TypeError, ValueError):
            return "лимит — число"
        if not (LIMIT_MIN <= limit <= LIMIT_MAX and limit % 5 == 0):
            return f"лимит {LIMIT_MIN}–{LIMIT_MAX}, кратно 5"
    return None


def camera_card_fields(body, point=None, base_checks=None):
    """Вид камеры из тела запроса: covers, dir, checks, zone, hours.

    Возвращает словарь: covers (None | own | both), dir (None | 0–359),
    checks (None — не задано; список — задано, в том числе пустой у правки),
    zone (None — не задано; [] — снять), hours (None — не задано; {} — снять).
    ValueError с человеческой фразой — клиенту, как у остальных проверок.

    base_checks — что уже стоит у камеры базы: зона и часы проверяются по
    итоговому набору, а не только по присланному."""
    try:
        direction = None if body.get("dir") in (None, "") else int(body["dir"]) % 360
    except (TypeError, ValueError):
        raise ValueError("направление — число")
    covers = camera_checks.clean_covers(body.get("covers"))
    if covers == "own" and direction is None:
        raise ValueError("«только эту сторону»: нужно направление — поверните сектор на карте")
    checks = camera_checks.clean_checks(body["checks"]) if "checks" in body else None
    effective = checks if checks is not None else base_checks
    zone = body.get("zone") if "zone" in body else None
    hours = body.get("hours") if "hours" in body else None
    if checks is not None and not any(c in camera_checks.ZONE_CHECKS for c in checks):
        # Вид сменили на «не место» — зона и часы не нужны, не держим мусор.
        if not zone:
            zone = []
        if not hours:
            hours = {}
    zone = camera_checks.clean_zone(zone, effective, point) if zone not in (None, []) else zone
    hours = camera_checks.clean_hours(hours, effective) if hours not in (None, {}) else hours
    if covers is None:
        # Старый клиент не знает «обе стороны с направлением»: dir значил «одна сторона».
        covers = "own" if direction is not None else "both"
    return {"covers": covers, "dir": direction, "checks": checks, "zone": zone, "hours": hours}


def add_camera(conn, who, body, now=None):
    problem = camera_addition_problem(body)
    if problem:
        raise ValueError(problem)
    point = (float(body["lat"]), float(body["lon"]))
    card = camera_card_fields(body, point)
    now = now or time.time()
    direction = card["dir"]
    axis = body.get("axis")
    axis = int(round(float(axis))) % 180 if axis not in (None, "") else (
        direction % 180 if direction is not None else None)
    cls = OSM_CLASS.get(int(body.get("cls") or 0), "") if str(body.get("cls") or "").isdigit() else ""
    limit = body.get("speedLimit")
    checks = card["checks"] or None
    if checks and "speed" not in checks:
        limit = None      # лимит нужен только при «скорости»
    cur = conn.execute(
        "INSERT INTO camera_additions(lat, lon, type, dir, axis, cls, lanes, street, speed_limit, "
        "author, created, updated, covers, checks, zone, hours) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
        (point[0], point[1], body["type"], direction, axis, cls,
         int(body["lanes"]) if str(body.get("lanes") or "").isdigit() else None,
         str(body.get("street") or "")[:120], int(limit) if limit not in (None, "") else None,
         who, now, now, card["covers"], camera_checks.dumps(checks), camera_checks.dumps(card["zone"] or None),
         camera_checks.dumps(card["hours"] or None)))
    what = NEW_CAMERA_TYPES[body["type"]]
    if card["covers"] or checks:
        words = camera_checks.describe(checks, card["covers"], zone=card["zone"], hours=card["hours"])
    else:
        words = f"снимает в одну сторону ({direction}°)" if direction is not None else "в обе стороны"
    log_action(conn, None, "camera_add", f"{what} {point[0]:.5f},{point[1]:.5f}, {words}", who=who)
    record_check_decision(conn, f"add:{cur.lastrowid}", who, point, body["type"], limit, checks, body, now)
    conn.commit()
    return {"id": cur.lastrowid}


def record_check_decision(conn, ref, who, point, kind, limit, checks, body, now=None):
    """Что предложили и что приняли — строка для обучения подсказок (этап 7.2).
    Сбой подсказок не мешает сохранить камеру: это побочная запись."""
    if not checks:
        return
    try:
        facts, _lane = camera_checks.facts_at(conn, edits_tiles_dir(), point[0], point[1], kind, limit)
        shown = camera_checks.suggest(conn, facts)
        camera_checks.record_decision(conn, ref, shown["vector"], shown["probs"], checks,
                                      source=shown["source"], author=who, now=now)
    except Exception as error:  # noqa: BLE001 — запись для обучения не должна ронять сохранение
        print(f"решение по виду камеры не записано: {error}", file=sys.stderr)


def camera_additions(conn, south, west, north, east):
    rows = conn.execute(
        "SELECT * FROM camera_additions WHERE status != 'withdrawn' AND lat BETWEEN ? AND ? "
        "AND lon BETWEEN ? AND ? ORDER BY id", (south, north, west, east)).fetchall()
    return [{"id": r["id"], "point": [r["lon"], r["lat"]], "type": r["type"], "dir": r["dir"], "axis": r["axis"],
             "street": r["street"], "speedLimit": r["speed_limit"], "status": r["status"],
             "covers": r["covers"] or ("own" if r["dir"] is not None else "both"),
             "checks": camera_checks.loads(r["checks"]), "zone": camera_checks.loads(r["zone"]),
             "hours": camera_checks.loads(r["hours"]),
             "baseId": r["base_id"], "baseVersion": r["base_version"], "author": r["author"],
             "updated": r["updated"]} for r in rows]


def card_fields_into_record(record, row):
    """covers / dir / twin / checks / zone / hours → строка базы по контракту.

    covers own  → ещё и twin: true (старая сборка молчит для попутных, как сегодня);
    covers both → twin и split не пишем (старая сборка доказывает стороны по
    twin == true или split == false и заглушила бы вторую — без обоих предупреждает);
    без covers (старые строки панели) — как было: dir значит «одна сторона»."""
    covers = row.get("covers")
    direction = row.get("dir")
    if covers is None:
        if direction is not None:
            record["dir"] = int(direction) % 360
            record["twin"] = True
        else:
            record.pop("dir", None)
            record.pop("twin", None)
            record.pop("split", None)
    else:
        record["covers"] = covers
        if direction is not None:
            record["dir"] = int(direction) % 360
        # Без направления «обе стороны» не стирают то, что база уже знает про объектив.
        if covers == "own":
            record["twin"] = True
        else:
            record.pop("twin", None)
            record.pop("split", None)
    checks = camera_checks.loads(row.get("checks"))
    if checks is not None:
        if checks:
            record["checks"] = [c for c in camera_checks.CHECKS if c in checks]
        else:
            record.pop("checks", None)
    zone = camera_checks.loads(row.get("zone"))
    if zone is not None:
        if zone:
            record["zone"] = zone
        else:
            record.pop("zone", None)
    hours = camera_checks.loads(row.get("hours"))
    if hours is not None:
        if hours:
            record["hours"] = hours
        else:
            record.pop("hours", None)
    return record


def camera_record(row, base_id):
    """Строка базы cameras.json для новой камеры — в формате, который читает
    приложение (Camera.swift). Профиль дороги — из наших тайлов, как его увидел
    магнит конструктора: ось, класс, полосы."""
    row = dict(row)
    record = {"id": base_id, "region": "", "city": "", "location": row["street"] or "",
              "lat": round(row["lat"], 6), "lon": round(row["lon"], 6),
              "type": NEW_CAMERA_TYPES[row["type"]], "source": "panel"}
    if row["axis"] is not None:
        record["axis"] = int(row["axis"]) % 180
    card_fields_into_record(record, row)
    if row["cls"]:
        record["cls"] = row["cls"]
    if row["lanes"]:
        record["lanes"] = int(row["lanes"])
    checks = camera_checks.loads(row.get("checks"))
    if row["speed_limit"] and not (checks and "speed" not in checks):
        record["speedLimit"] = int(row["speed_limit"])
    return record


def export_camera_additions(conn):
    rows = conn.execute("SELECT * FROM camera_additions WHERE status = 'added' ORDER BY id").fetchall()
    return [dict(row) for row in rows]


# --- Метка на сегодня из конструктора ---------------------------------------
#
# Треногу переставляют каждый день, поэтому модератор ставит не камеру в базу,
# а живую метку — ту же, что водитель ставит кнопкой «Радар!». Метка
# модератора сразу подтверждена: к ней пишется голос модератора, и телефоны
# рисуют её как проверенную, а не полупрозрачным «?». Живые метки — данные
# сервера, не базы: подпись им не нужна, снять можно в ту же секунду.
MARK_TYPES = {"tripod": "Тренога", "radar": "Передвижной радар", "post": "Пост ДПС"}
MARK_HOURS = (1, 8)
MARK_MERGE_METERS = 150


def live_marks(conn, south, west, north, east, now=None):
    """Живые метки водителей и модераторов в рамке — для карты конструктора."""
    now = now or time.time()
    rows = conn.execute(
        "SELECT r.id, r.lat, r.lon, r.type, r.expires, r.device, "
        "EXISTS(SELECT 1 FROM votes v WHERE v.report_id = r.id AND v.value = 1 AND v.device != r.device "
        "AND v.ip != '' AND v.ip != r.ip) AS confirmed "
        "FROM reports r WHERE r.active = 1 AND r.expires > ? AND r.type IN ('tripod', 'radar', 'post') "
        "AND r.lat BETWEEN ? AND ? AND r.lon BETWEEN ? AND ?",
        (now, south, north, west, east)).fetchall()
    return [{"id": row["id"], "point": [row["lon"], row["lat"]], "type": row["type"],
             "confirmed": bool(row["confirmed"]), "panel": (row["device"] or "").startswith("panel:"),
             "minutes": max(0, int((row["expires"] - now) // 60))} for row in rows]


SPOT_DAYS = 30
SPOT_MERGE_METERS = 200.0     # build_hotspots.CLUSTER_METERS: ближе — то же место


def spot_rows(conn, now=None):
    now = now or time.time()
    return [{"id": row["id"], "point": [row["lon"], row["lat"]], "street": row["street"],
             "days": max(0, int((row["expires"] - now) // 86400)),
             "published": last_channel_done(conn, "hotspots") >= row["updated"]}
            for row in conn.execute("SELECT * FROM tripod_spots WHERE state = 'active' AND expires > ? "
                                    "ORDER BY id", (now,))]


def place_spot(conn, who, lat, lon, street="", now=None):
    """Место треноги на месяц. Рядом уже есть — продлеваем его, второе место
    на том же участке телефон нарисовал бы двумя зонами."""
    now = now or time.time()
    if not (37.0 <= lat <= 45.7 and 55.9 <= lon <= 73.2):
        raise ValueError("точка вне Узбекистана")
    expires = now + SPOT_DAYS * 86400
    for row in conn.execute("SELECT * FROM tripod_spots WHERE state = 'active' AND expires > ?", (now,)):
        if map_edits.meters_between((row["lon"], row["lat"]), (lon, lat)) <= SPOT_MERGE_METERS:
            conn.execute("UPDATE tripod_spots SET expires = ?, updated = ? WHERE id = ?", (expires, now, row["id"]))
            log_action(conn, None, "spot_extend", f"место треноги №{row['id']} продлено на {SPOT_DAYS} дн.", who=who)
            conn.commit()
            return {"id": row["id"], "merged": True}
    cur = conn.execute("INSERT INTO tripod_spots(lat, lon, street, author, created, updated, expires) "
                       "VALUES(?,?,?,?,?,?,?)", (lat, lon, street[:120], who or "", now, now, expires))
    log_action(conn, None, "spot_place", f"место треноги №{cur.lastrowid} {lat:.5f},{lon:.5f} на {SPOT_DAYS} дн.",
               who=who)
    conn.commit()
    return {"id": cur.lastrowid, "merged": False}


def spot_act(conn, who, spot_id, action, now=None):
    now = now or time.time()
    row = conn.execute("SELECT * FROM tripod_spots WHERE id = ? AND state = 'active'", (spot_id,)).fetchone()
    if not row:
        raise ValueError("места нет — обновите страницу")
    if action == "extend":
        conn.execute("UPDATE tripod_spots SET expires = ?, updated = ? WHERE id = ?",
                     (now + SPOT_DAYS * 86400, now, spot_id))
        log_action(conn, None, "spot_extend", f"место треноги №{spot_id} продлено на {SPOT_DAYS} дн.", who=who)
    elif action == "remove":
        conn.execute("UPDATE tripod_spots SET state = 'removed', updated = ? WHERE id = ?", (now, spot_id))
        log_action(conn, None, "spot_remove", f"место треноги №{spot_id} убрано", who=who)
    else:
        raise ValueError("неизвестное действие")
    conn.commit()
    return {"ok": True}


def place_mark(conn, who, lat, lon, rtype, hours=3, now=None):
    """Поставить метку модератора. Рядом уже есть такая же живая — подтвердить
    и продлить её, а не плодить вторую: два значка на одной треноге водитель
    прочтёт как две треноги."""
    now = now or time.time()
    if rtype not in MARK_TYPES:
        raise ValueError("неизвестный тип метки")
    if not (37.0 <= lat <= 45.7 and 55.9 <= lon <= 73.2):
        raise ValueError("точка вне Узбекистана")
    hours = max(MARK_HOURS[0], min(MARK_HOURS[1], int(hours or 3)))
    expires = now + hours * 3600
    pad = MARK_MERGE_METERS / 111320.0
    near = conn.execute(
        "SELECT id, lat, lon, expires FROM reports WHERE active = 1 AND expires > ? AND type = ? "
        "AND lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?",
        (now, rtype, lat - pad, lat + pad, lon - pad * 1.4, lon + pad * 1.4)).fetchall()
    near = [row for row in near if map_edits.meters_between((row["lon"], row["lat"]), (lon, lat)) <= MARK_MERGE_METERS]
    device = "panel:" + (who or "owner")
    if near:
        report_id = near[0]["id"]
        conn.execute("UPDATE reports SET expires = MAX(expires, ?), last_confirmed = ? WHERE id = ?",
                     (expires, now, report_id))
        merged = True
    else:
        cur = conn.execute(
            "INSERT INTO reports(lat, lon, created, expires, device, type, ip, cls, active, closed, "
            "course, observed, last_confirmed) VALUES(?,?,?,?,?,?,?,?,1,'',-1,0,?)",
            (lat, lon, now, expires, device, rtype, device, "", now))
        report_id = cur.lastrowid
        merged = False
    # Голос модератора — это и есть подтверждение: другое «устройство» и
    # другой «адрес», чем у самой метки, поэтому сервер приложения засчитывает
    # его как независимый.
    conn.execute("INSERT OR REPLACE INTO votes(report_id, device, value, ts, ip, kind) "
                 "VALUES(?, ?, 1, ?, ?, 'moderator')",
                 (report_id, "moderator:" + (who or "owner"), now, "moderator:" + (who or "owner")))
    log_action(conn, None, "mobile_place",
               f"{MARK_TYPES[rtype]} {lat:.5f},{lon:.5f} на {hours} ч" + (" (подтвердил чужую)" if merged else ""),
               who=who)
    conn.commit()
    return {"id": report_id, "merged": merged, "hours": hours}


def proven_dir(camera):
    """Сторона съёмки, которую база доказывает (как Camera.allowsDirectionGate)."""
    if camera.get("dir") is None:
        return None
    if camera.get("covers") == "both":
        return None
    if camera.get("covers") == "own" or camera.get("twin") is True or camera.get("split") is False:
        return int(camera["dir"])
    return None


def effective_covers(camera):
    """Какие стороны снимает камера базы: своё поле, иначе — что доказывают данные."""
    if camera.get("covers") in camera_checks.COVERS:
        return camera["covers"]
    return "own" if proven_dir(camera) is not None else "both"


def lens_dir(camera):
    """Куда смотрит объектив по данным базы — «на ось дороги» тоже считается,
    но доказанным его делает только covers/twin (см. proven_dir)."""
    return int(camera["dir"]) % 360 if camera.get("dir") is not None else None


def same_zone(a, b):
    return [[round(p[0], 5), round(p[1], 5)] for p in (a or [])] == [[round(p[0], 5), round(p[1], 5)] for p in (b or [])]


def edit_camera(conn, who, body, now=None):
    """Правка существующей камеры: тип, стороны, лимит, что фиксирует, зона, часы.
    Копится до выпуска базы."""
    try:
        camera_id = int(body.get("id"))
    except (TypeError, ValueError):
        raise ValueError("нужен номер камеры")
    camera = cameras().get(camera_id)
    if not camera:
        raise ValueError("камеры с таким номером нет")
    kind = body.get("type")
    if kind not in NEW_CAMERA_TYPES:
        raise ValueError("выберите тип камеры")
    card = camera_card_fields(body, (camera["lat"], camera["lon"]), base_checks=camera.get("checks"))
    direction, covers = card["dir"], card["covers"]
    limit = body.get("speedLimit")
    clear_limit = bool(body.get("clearLimit"))
    now_checks = card["checks"] if card["checks"] is not None else camera.get("checks")
    if now_checks and "speed" not in now_checks:
        # Лимит нужен только при «скорости»: у камеры без неё он — число, которого на дороге не ждут.
        limit = None
        clear_limit = camera.get("speedLimit") is not None
    elif clear_limit:
        # «Снять лимит»: поле speedLimit убирается из записи базы при выпуске.
        limit = None
        if camera.get("speedLimit") is None:
            clear_limit = False
    elif limit not in (None, ""):
        limit = int(limit)
        if not (LIMIT_MIN <= limit <= LIMIT_MAX and limit % 5 == 0):
            raise ValueError(f"лимит {LIMIT_MIN}–{LIMIT_MAX}, кратно 5")
    else:
        limit = None
    current_kind = CAMERA_TYPE_CODES.get(camera.get("type") or "", "c")
    now = now or time.time()
    # Смена типа едет быстрым путём — решением retype (телефоны берут за 3 ч),
    # а не выпуском базы (сутки). Решение у камеры одно: если на ней уже
    # скрытие или перенос, тип остаётся в правке базы.
    decision = conn.execute("SELECT op FROM overrides WHERE camera_id = ?", (camera_id,)).fetchone()
    via_decision = False
    if kind != current_kind and (decision is None or decision["op"] == "retype"):
        conn.execute("INSERT OR REPLACE INTO overrides(camera_id, op, lat, lon, type, note, decided_at, published_at) "
                     "VALUES(?, 'retype', NULL, NULL, ?, '', ?, NULL)",
                     (camera_id, NEW_CAMERA_TYPES[kind], now))
        via_decision = True
    elif kind == current_kind and decision is not None and decision["op"] == "retype":
        conn.execute("DELETE FROM overrides WHERE camera_id = ?", (camera_id,))
    same_side = covers == effective_covers(camera) and (
        direction == lens_dir(camera) or (covers == "both" and direction is None))
    same_checks = card["checks"] is None or card["checks"] == (camera.get("checks") or [])
    same_zone_ = card["zone"] is None or same_zone(card["zone"], camera.get("zone"))
    same_hours = card["hours"] is None or (card["hours"] or None) == camera.get("hours")
    same_but_type = (same_side and limit == camera.get("speedLimit") and not clear_limit
                     and same_checks and same_zone_ and same_hours)
    same = kind == current_kind and same_but_type
    if same or (via_decision and same_but_type):
        conn.execute("DELETE FROM camera_edits WHERE camera_id = ? AND status = 'pending'", (camera_id,))
        if via_decision:
            log_action(conn, camera_id, "camera_retype", NEW_CAMERA_TYPES[kind], who=who)
        conn.commit()
        return {"ok": True, "unchanged": same, "viaDecision": via_decision}
    # «Снять» нечего снимать: пустые значения у камеры, у которой их и не было, — просто «не трогаем».
    if card["checks"] == [] and not camera.get("checks"):
        card["checks"] = None
    if card["zone"] == [] and not camera.get("zone"):
        card["zone"] = None
    if card["hours"] == {} and not camera.get("hours"):
        card["hours"] = None
    conn.execute(
        "INSERT OR REPLACE INTO camera_edits(camera_id, type, sides, dir, speed_limit, clear_limit, author, "
        "updated, status, covers, checks, zone, hours) VALUES(?,?,?,?,?,?,?,?, 'pending', ?,?,?,?)",
        (camera_id, kind, "both" if covers == "both" else "one", direction, limit,
         1 if clear_limit else 0, who, now, covers, camera_checks.dumps(card["checks"]),
         camera_checks.dumps(card["zone"]), camera_checks.dumps(card["hours"])))
    log_action(conn, camera_id, "camera_edit",
               camera_checks.describe(card["checks"], covers, NEW_CAMERA_TYPES[kind], card["zone"], card["hours"] or None)
               + (f", лимит {limit}" if limit else "") + (", лимит снят" if clear_limit else ""), who=who)
    record_check_decision(conn, f"cam:{camera_id}", who, (camera["lat"], camera["lon"]), kind, limit,
                          card["checks"], body, now)
    conn.commit()
    return {"ok": True, "viaDecision": via_decision}


def pending_camera_edits(conn):
    try:
        rows = conn.execute("SELECT * FROM camera_edits WHERE status = 'pending'").fetchall()
    except sqlite3.OperationalError:
        return {}
    out = {}
    for row in rows:
        covers = row["covers"] or ("both" if row["sides"] == "both" else "own")
        out[row["camera_id"]] = {"type": row["type"], "dir": row["dir"], "speedLimit": row["speed_limit"],
                                 "clearLimit": bool(row["clear_limit"]), "covers": covers,
                                 "checks": camera_checks.loads(row["checks"]),
                                 "zone": camera_checks.loads(row["zone"]) or None,
                                 "hours": camera_checks.loads(row["hours"]) or None,
                                 "author": row["author"], "updated": row["updated"]}
    return out


def apply_camera_edit(record, edit):
    """Правка модератора поверх строки базы (cameras.json) — для add_cameras.py."""
    out = dict(record)
    if edit.get("type"):
        out["type"] = NEW_CAMERA_TYPES[edit["type"]]
    card_fields_into_record(out, edit)
    if edit.get("speed_limit"):
        out["speedLimit"] = int(edit["speed_limit"])
    elif edit.get("clear_limit"):
        # «Снять лимит»: водитель больше не слышит число, которого на дороге нет.
        out.pop("speedLimit", None)
    return out


def camera_details(conn, camera_id):
    """Подробности выбранной камеры — грузятся по клику, а не пачкой со всеми."""
    camera = cameras().get(camera_id)
    if not camera:
        return None
    row = conn.execute("SELECT op, lat, lon FROM overrides WHERE camera_id = ?",
                       (camera_id,)).fetchone()
    profile = []
    if camera.get("cls"):
        profile.append(f"класс: {camera['cls']}")
    if camera.get("axis") is not None:
        profile.append(f"ось {camera['axis']}°")
    if camera.get("dir") is not None:
        profile.append(f"направление {camera['dir']}°")
    if not camera.get("road"):
        profile.append("куска дороги нет")
    reported = wrong_location_reports(conn).get(camera_id, 0)
    return {
        "id": camera_id,
        "title": camera_title(camera_id),
        "origin": [camera["lat"], camera["lon"]],
        "moved": [row["lat"], row["lon"]] if row and row["op"] == "move" else None,
        "hidden": bool(row and row["op"] == "hide"),
        "profile": " · ".join(profile) or "профиля дороги нет",
        "complaints": reported,
        "maxMeters": MAX_MOVE_METERS,
        "kind": CAMERA_TYPE_CODES.get(camera.get("type") or "", "c"),
        "dir": proven_dir(camera),
        "axis": camera.get("axis"),
        "speedLimit": camera.get("speedLimit"),
        "edit": pending_camera_edits(conn).get(camera_id),
        # Вид камеры (этап 3): какие стороны снимает, куда смотрит объектив
        # (сектор рисуется всегда, когда направление известно), что фиксирует.
        "covers": effective_covers(camera),
        "lens": lens_dir(camera),
        "lensSure": camera.get("covers") in camera_checks.COVERS or proven_dir(camera) is not None,
        "checks": camera.get("checks"),
        "zone": camera.get("zone"),
        "hours": camera.get("hours"),
    }


def load_candidates(path=None):
    """Кандидаты из файла build_camera_candidates.py. Нет файла или он битый —
    пустой список: раздел — подсказка, и панель обязана открыться без него."""
    path = path or CANDIDATES_PATH
    try:
        with open(path, encoding="utf-8") as handle:
            data = json.load(handle)
    except (OSError, ValueError):
        return []
    items = data.get("candidates") if isinstance(data, dict) else data
    out = []
    for item in items or []:
        if not isinstance(item, dict) or not item.get("id"):
            continue
        try:
            lat, lon = float(item["lat"]), float(item["lon"])
        except (KeyError, TypeError, ValueError):
            continue
        out.append({"id": str(item["id"]), "lat": lat, "lon": lon,
                    "type": str(item.get("type") or ""), "source": str(item.get("source") or ""),
                    "note": str(item.get("note") or ""), "maxspeed": item.get("maxspeed"),
                    "direction": item.get("direction"), "nearest_m": item.get("nearest_m"),
                    "also": list(item.get("also") or [])})
    return out


def rejected_candidates(conn):
    """id → строка решения. Таблицу создаёт init_db панели."""
    try:
        return {row["candidate_id"]: row for row in conn.execute(
            "SELECT candidate_id, note, decided_at, who FROM candidate_decisions")}
    except sqlite3.OperationalError:
        return {}


def candidate_queue(conn, path=None):
    """(открытые кандидаты, сколько отклонено). Отклонённые не показываются,
    но и не удаляются из файла: он пересобирается из источников, где точка
    остаётся, и решение должно пережить пересборку."""
    rejected = rejected_candidates(conn)
    items = load_candidates(path)
    open_items = [item for item in items if item["id"] not in rejected]
    return open_items, len(items) - len(open_items)


def search_cameras(query, limit=20):
    """Поиск по id или части адреса — чтобы долететь до камеры, а не искать
    её глазами по стране."""
    query = query.strip().lower()
    if not query:
        return []
    found = []
    if query.isdigit() and int(query) in cameras():
        camera_id = int(query)
        found.append({"id": camera_id, "title": camera_title(camera_id),
                      "point": [cameras()[camera_id]["lat"], cameras()[camera_id]["lon"]]})
    for camera_id, camera in cameras().items():
        if len(found) >= limit:
            break
        haystack = f"{camera.get('location', '')} {camera.get('city', '')}".lower()
        if query in haystack and not any(f["id"] == camera_id for f in found):
            found.append({"id": camera_id, "title": camera_title(camera_id),
                          "point": [camera["lat"], camera["lon"]]})
    return found


# Жалоба старше — очередь «гниёт», и Входящие говорят об этом словами.
ROT_DAYS = 30


def padded(box, degrees):
    south, west, north, east = box
    return (south - degrees, west - degrees, north + degrees, east + degrees)


def junction_pending_count(conn):
    """Сколько перекрёстков ждут ответа — та же мера, что у «Перекрёстков»."""
    try:
        payload = load_junction_cards()
        if payload is None:
            return 0
        map_edits.ensure_tables(conn)
        answers = map_edits.route_checks(conn)
        return sum(1 for card in payload["cards"]
                   if any(move["key"] not in answers for move in card["moves"]))
    except (sqlite3.Error, KeyError, TypeError):
        return 0


def search_page(query):
    """Результаты поиска из шапки: камера по id или части адреса. Раньше
    искать умела только карта, и до камеры из жалобы шли глазами."""
    query = (query or "").strip()
    found = search_cameras(query, limit=50) if query else []
    if not query:
        body = '<div class="empty">Введите номер камеры или часть адреса</div>'
    elif not found:
        body = f'<div class="empty">Ничего не нашлось по «{esc(query)}»</div>'
    else:
        body = "".join(
            f'<div class="card"><div class="row"><b>#{item["id"]}</b>'
            f'<span>{esc(item["title"])}</span>'
            f'<a class="map" href="{esc(u("/map") + "#" + str(item["id"]))}">на карте положения</a>'
            f'<a class="map" href="{esc(u("/journal") + "?q=" + str(item["id"]))}">журнал</a>'
            f'</div></div>' for item in found)
    return page("/search", "Поиск", f'<h1>Поиск: {esc(query)}</h1>{body}')


def pager(path, total, start, size, params=None):
    """«‹ Назад · 31–60 из 198 · Далее ›» — постранично вместо одной
    страницы на 160 КБ и двести форм."""
    if total <= size:
        return ""
    params = {k: v for k, v in (params or {}).items() if v}

    def link(offset, text):
        query = "&".join(f"{k}={urllib.parse.quote(str(v))}" for k, v in
                         {**params, "from": offset}.items())
        return f'<a href="{esc(u(path) + "?" + query)}">{esc(text)}</a>'
    parts = []
    if start > 0:
        parts.append(link(max(0, start - size), "‹ Назад"))
    parts.append(f'<span class="muted">{start + 1}–{min(total, start + size)} из {total}</span>')
    if start + size < total:
        parts.append(link(start + size, "Далее ›"))
    return f'<div class="row" style="justify-content:center;margin:12px 0">{" · ".join(parts)}</div>'


def static_url(name):
    """Адрес скрипта со СЛЕПКОМ его содержимого.

    Без метки версии браузер модератора продолжает выполнять вчерашний файл:
    адрес не изменился, значит можно взять из кэша. Выкатили исправление —
    а панель у человека ведёт себя по-старому, и понять это со стороны нельзя
    вовсе. Метка от времени правки файла: меняется ровно тогда, когда меняется
    сам файл.
    """
    path = os.path.join(os.path.dirname(os.path.abspath(__file__)), "static", name)
    try:
        stamp = int(os.path.getmtime(path))
    except OSError:
        stamp = 0
    return u(f"/static/{name}") + f"?v={stamp}"


def render_moderation_map(api_key, pending, camera_count, candidates=0):
    moderate_js = static_url("moderate.js")
    header, two = nav("/map")
    """Главный экран модерации: одна карта на все камеры.

    Прежний путь «список → страница камеры → перетащить → назад» стоил семи
    действий и двух перезагрузок на одну точку, а район, в котором работаешь,
    терялся при каждом переходе. Здесь всё на одной карте: клик выбирает,
    перетаскивание двигает, сохранение не перезагружает страницу.
    """
    return f"""<!doctype html><html lang="ru"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex, nofollow">
<title>Карта камер · RadarMap</title><style>{CSS}
body{{overflow:hidden}}
#map{{position:absolute;inset:var(--hdr) 0 0 0}}
.side{{position:absolute;top:calc(var(--hdr) + 12px);right:12px;width:320px;max-height:calc(100vh - var(--hdr) - 36px);
overflow:auto;background:#12161d;border:1px solid #232a35;border-radius:14px;
padding:14px;z-index:4;display:none}}
.side.on{{display:block}}
.side h3{{margin:0 0 6px;font-size:15px;line-height:1.3}}
.side .muted{{font-size:12px}}
.row{{display:flex;gap:8px;align-items:center;margin:10px 0}}
.row b{{font-size:20px}}
.warn{{background:#2a2013;border:1px solid #6b5320;border-radius:10px;padding:9px 10px;
margin:10px 0;font-size:12px;color:#e3c07b;line-height:1.45}}
.tools{{position:absolute;top:calc(var(--hdr) + 12px);left:12px;z-index:4;display:flex;gap:8px;
flex-direction:column;width:290px}}
.tools input{{width:100%;padding:9px 11px;border-radius:9px;border:1px solid #2b3038;
background:#12161df2;color:#e7e9ee;font-size:14px}}
.chips{{display:flex;gap:6px;flex-wrap:wrap}}
.chip{{padding:6px 10px;border-radius:999px;border:1px solid #2b3038;background:#12161df2;
color:#8ea0bb;font-size:12px;cursor:pointer;user-select:none}}
.chip.on{{background:#101f2e;color:#3cdcff;border-color:#17384d}}
.found{{background:#12161df2;border:1px solid #232a35;border-radius:10px;overflow:hidden}}
.found div{{padding:8px 10px;font-size:12px;cursor:pointer;border-bottom:1px solid #1b2231}}
.found div:hover{{background:#182029}}
.toast{{position:absolute;left:50%;bottom:22px;transform:translateX(-50%);z-index:6;
background:#12161df2;border:1px solid #2b3038;border-radius:12px;padding:10px 14px;
font-size:13px;display:none;gap:12px;align-items:center}}
.toast.on{{display:flex}}
.toast button{{padding:6px 12px;font-size:13px}}
.far{{color:#ff6b6b}}
.legend{{position:absolute;left:12px;bottom:12px;z-index:4;background:#12161de6;
border:1px solid #232a35;border-radius:10px;padding:8px 10px;font-size:11px;
color:#8ea0bb;line-height:1.7}}
.dot{{display:inline-block;width:9px;height:9px;border-radius:50%;margin-right:6px}}
</style></head>
<body class="{"two" if two else ""}" data-base="{esc(BASE)}">{header}
<div id="map"></div>

<div class="tools">
  <input id="q" placeholder="Поиск: id или адрес" autocomplete="off">
  <div class="found" id="found" style="display:none"></div>
  <div class="chips">
    <span class="chip on" data-filter="all">Все · {camera_count}</span>
    <span class="chip" data-filter="work">Требуют проверки</span>
    <span class="chip" data-filter="done">Правки · {pending}</span>
    <a class="chip" href="{esc(u("/candidates"))}">Кандидаты · {candidates}</a>
  </div>
</div>

<div class="side" id="side">
  <h3 id="s-title">—</h3>
  <div class="muted" id="s-profile"></div>
  <div class="muted" id="s-complaints" style="color:#ff6b6b"></div>
  <div class="row"><span>сдвиг: <b id="s-dist">0</b> м</span>
    <span class="muted" id="s-coords"></span></div>
  <div class="warn">После переноса камера теряет измеренный профиль дороги —
  ось, направление, геометрию проезжей части: снап мерил их в прежней точке.
  Практически это значит, что камера начнёт предупреждать в обе стороны.
  Двигайте, когда точка не на своей дороге, а не ради десятка метров.</div>
  <div class="row">
    <button id="s-save" disabled>Сохранить</button>
    <button id="s-reset">Вернуть</button>
    <button id="s-close">Закрыть</button>
  </div>
</div>

<div class="toast" id="toast"><span id="toast-text"></span>
  <button id="toast-undo">Отменить</button></div>

<div class="legend">
  <span class="dot" style="background:#ff6b6b"></span>жалоба «стоит не там»<br>
  <span class="dot" style="background:#e3c07b"></span>место камеры под вопросом<br>
  <span class="dot" style="background:#3ddc84"></span>перенесена, ждёт публикации<br>
  <span class="dot" style="background:#8ea0bb"></span>обычная
</div>

<script src="https://api-maps.yandex.ru/2.1/?apikey={esc(api_key)}&lang=ru_RU"></script>
<script src="{moderate_js}"></script>
</body></html>"""


# --------------------------------------------------------------------------
# Очередь камер
# --------------------------------------------------------------------------

# Палитра конструктора рисуется, а не подписывается.
#
# Список слов «Проспект / Улица / Жилая / Проезд» требует помнить, чем они
# отличаются, — а отличаются они ШИРИНОЙ И РАЗМЕТКОЙ, то есть ровно тем, что
# видно с одного взгляда. Тона здесь те же, что у полотна на схеме и на
# телефоне: выбранное в палитре и легшее на карту должны совпадать, иначе
# палитра обещает не то, что делает.
ROAD_ICONS = {
    3: """<svg viewBox="0 0 48 28"><rect x="0" y="4" width="48" height="20"
rx="2" fill="#5e5d58"/><path d="M0 11h48M0 17h48" stroke="#7d7c74"
stroke-width="1"/><path d="M0 14h48" stroke="#e0d9b8" stroke-width="1.6"
stroke-dasharray="6 5"/></svg>""",
    4: """<svg viewBox="0 0 48 28"><rect x="0" y="7" width="48" height="14"
rx="2" fill="#525252"/><path d="M0 14h48" stroke="#e0d9b8" stroke-width="1.4"
stroke-dasharray="5 5"/></svg>""",
    6: """<svg viewBox="0 0 48 28"><rect x="0" y="9" width="48" height="10"
rx="2" fill="#464646"/></svg>""",
    7: """<svg viewBox="0 0 48 28"><rect x="0" y="11" width="48" height="6"
rx="2" fill="#3c3c3c"/></svg>""",
}

PROP_ICONS = {
    # Полосы: их считают, поэтому на значке они разделены.
    "lanes": """<svg viewBox="0 0 48 28"><rect x="0" y="5" width="48"
height="18" rx="2" fill="#525252"/><path d="M0 11h48M0 17h48" stroke="#cfcabb"
stroke-width="1" stroke-dasharray="4 4"/></svg>""",
    # Направления: стрелки полос — то самое, что рисуется на асфальте.
    "turn_lanes": """<svg viewBox="0 0 48 28"><rect x="0" y="5" width="48"
height="18" rx="2" fill="#525252"/><g stroke="#e8e8e8" stroke-width="1.5"
fill="none" stroke-linecap="round"><path d="M10 21v-7l-3 3M10 14l3 3"/>
<path d="M24 21v-9"/><path d="M38 21v-6l3 3M38 15l-3 3"/></g></svg>""",
    "u_turn": """<svg viewBox="0 0 48 28"><rect x="0" y="5" width="48"
height="18" rx="2" fill="#525252"/><path d="M18 21v-6a6 6 0 0 1 12 0v6"
stroke="#e8e8e8" stroke-width="1.8" fill="none"/><path d="M27 18l3 4 3-4"
fill="#e8e8e8"/></svg>""",
}

POINT_ICONS = {
    1: """<svg viewBox="0 0 48 28"><rect x="18" y="2" width="12" height="24"
rx="3" fill="#1b1f26" stroke="#3a4250"/><circle cx="24" cy="8" r="3"
fill="#ff4d4f"/><circle cx="24" cy="14" r="3" fill="#ffb020"/>
<circle cx="24" cy="20" r="3" fill="#38e58c"/></svg>""",
    5: """<svg viewBox="0 0 48 28"><rect x="0" y="5" width="48" height="18"
rx="2" fill="#4a4a4a"/><g fill="#f2f2f2"><rect x="6" y="7" width="5"
height="14"/><rect x="16" y="7" width="5" height="14"/><rect x="26" y="7"
width="5" height="14"/><rect x="36" y="7" width="5" height="14"/></g></svg>""",
    3: """<svg viewBox="0 0 48 28"><rect x="0" y="5" width="48" height="18"
rx="2" fill="#4a4a4a"/><rect x="20" y="5" width="6" height="18"
fill="#f2f2f2"/></svg>""",
    4: """<svg viewBox="0 0 48 28"><rect x="0" y="5" width="48" height="18"
rx="2" fill="#4a4a4a"/><path d="M16 22V14a8 8 0 0 1 16 0v8" stroke="#ffb020"
stroke-width="2" fill="none"/><path d="M28 19l4 5 4-5" fill="#ffb020"/></svg>""",
    2: """<svg viewBox="0 0 48 28"><rect x="0" y="5" width="48" height="18"
rx="2" fill="#4a4a4a"/><path d="M12 19a12 8 0 0 1 24 0z" fill="#ffb020"/>
<path d="M12 19h24" stroke="#0d1116" stroke-width="1.5"/></svg>""",
}

AREA_ICONS = {
    # Дом — не заливка, а контур с крышей: он обводится по одному, а не
    # массивом, и на плитке должен читаться как «здание», а не как «зона».
    6: """<svg viewBox="0 0 48 28"><path d="M14 24V12l10-6 10 6v12z"
fill="#212430" stroke="#3a4250" stroke-width="1.5"
stroke-linejoin="round"/></svg>""",
    2: """<svg viewBox="0 0 48 28"><rect x="2" y="3" width="44" height="22"
rx="5" fill="#1d3a24" stroke="#2f6b3c"/></svg>""",
    1: """<svg viewBox="0 0 48 28"><rect x="2" y="3" width="44" height="22"
rx="5" fill="#16324a" stroke="#2b6285"/></svg>""",
    4: """<svg viewBox="0 0 48 28"><rect x="2" y="3" width="44" height="22"
rx="5" fill="#1a1d22" stroke="#343a44"/></svg>""",
    # Островок — зелёный клин с жёлтым бордюром, как на карте.
    9: """<svg viewBox="0 0 48 28"><path d="M6 22L42 6L36 22z" fill="#dfe5d6"
stroke="#f0c93f" stroke-width="1.5" stroke-linejoin="round"/></svg>""",
    # Контур перекрёстка — крест асфальта со скруглёнными углами.
    8: """<svg viewBox="0 0 48 28"><path d="M18 2h12v8q0 2 2 2h14v6H32q-2 0-2 2v8H18v-8q0-2-2-2H2v-6h14q2 0 2-2z"
fill="#4a4e57" stroke="#8b8f96" stroke-width="1.2" stroke-linejoin="round"/></svg>""",
}

LOCK_ICON = """<svg viewBox="0 0 48 28"><circle cx="24" cy="14" r="11"
fill="#ffb02022" stroke="#ffb020" stroke-width="2"
stroke-dasharray="4 3"/></svg>"""


# Правки маршрута (91): что нельзя или можно проехать. Рисунки — знаки ПДД в
# упрощении: перечёркнутая стрелка, кирпич, стрелка одностороннего, барьер.
ROUTE_ICONS = {
    "turn_ban": """<svg viewBox="0 0 48 28"><circle cx="24" cy="14" r="11" fill="#fff"
stroke="#e5484d" stroke-width="3"/><path d="M27 20v-6h-7m3-3l-3 3 3 3" fill="none"
stroke="#0b0e13" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"/>
<path d="M16 6l16 16" stroke="#e5484d" stroke-width="3"/></svg>""",
    "no_entry": """<svg viewBox="0 0 48 28"><circle cx="24" cy="14" r="11" fill="#e5484d"/>
<rect x="16" y="12" width="16" height="4" fill="#fff"/></svg>""",
    "oneway": """<svg viewBox="0 0 48 28"><rect x="10" y="7" width="28" height="14" rx="2"
fill="#1f6feb"/><path d="M14 14h16m-4-4l4 4-4 4" fill="none" stroke="#fff"
stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"/></svg>""",
    "unbarrier": """<svg viewBox="0 0 48 28"><rect x="8" y="11" width="32" height="6" rx="1"
fill="#ffb020" stroke="#0b0e13" stroke-width="1"/><path d="M12 6l24 16" stroke="#38e58c"
stroke-width="3" stroke-linecap="round"/></svg>""",
}


LIMIT_ICON = """<svg viewBox="0 0 48 28"><circle cx="24" cy="14" r="11.5" fill="#fff" stroke="#d90d1a"
stroke-width="3"/><text x="24" y="18" font-size="10" font-weight="700" text-anchor="middle"
font-family="-apple-system,Segoe UI,Roboto,sans-serif" fill="#1c1c1e">60</text></svg>"""
BOX_ICON = """<svg viewBox="0 0 48 28"><rect x="10" y="4" width="28" height="20" rx="2" fill="#e6effb"
stroke="#0b62d0" stroke-width="1.6" stroke-dasharray="4 3"/></svg>"""
GATE_ICON = """<svg viewBox="0 0 48 28"><rect x="7" y="6" width="5" height="18" rx="1.5"
fill="#3a4250"/><rect x="11" y="9" width="32" height="5" rx="2.5" fill="#fff" stroke="#c62828"
stroke-width="1.2"/><path d="M17 9v5M25 9v5M33 9v5" stroke="#c62828" stroke-width="3"/></svg>"""


CAMERA_ADD_ICON = """<svg viewBox="0 0 48 28"><circle cx="24" cy="14" r="11" fill="#D93025" stroke="#fff"
stroke-width="1.6"/><rect x="17.5" y="10" width="10" height="8" rx="1.6" fill="#fff"/>
<path d="M27.5 12.5l4-2.2v7.4l-4-2.2z" fill="#fff"/></svg>"""

TRIPOD_ICON = """<svg viewBox="0 0 48 28"><rect x="16" y="6" width="16" height="16" rx="3"
transform="rotate(45 24 14)" fill="#3D4652" stroke="#fff" stroke-width="1.6"/>
<path d="M24 9.5v4M24 13.5l-3.6 5.5M24 13.5l3.6 5.5M24 13.5v5.5" stroke="#fff" stroke-width="1.6"
stroke-linecap="round"/><rect x="21.6" y="7.6" width="4.8" height="3" rx=".8" fill="#fff"/></svg>"""

ADDRESS_ICON = """<svg viewBox="0 0 48 28"><path d="M13 14l11-9 11 9v9H13z" fill="#fff" stroke="#3a4250"
stroke-width="1.6" stroke-linejoin="round"/><text x="24" y="21" font-size="9" font-weight="700" text-anchor="middle"
font-family="-apple-system,Segoe UI,Roboto,sans-serif" fill="#0b62d0">12</text></svg>"""
VENUE_ICON = """<svg viewBox="0 0 48 28"><path d="M24 3c-5 0-8.5 3.6-8.5 8.2C15.5 17 24 25 24 25s8.5-8 8.5-13.8C32.5 6.6 29 3 24 3z"
fill="#7c3aed" stroke="#fff" stroke-width="1.4"/><circle cx="24" cy="11" r="3.2" fill="#fff"/></svg>"""

SELECT_ICON = """<svg viewBox="0 0 48 28"><path d="M20 5l11 16h-6l-2 5z"
fill="#cfd6e3" stroke="#0b0e13" stroke-width="1.2"
stroke-linejoin="round"/></svg>"""


def tool_button(icon, name, key, attrs, extra=""):
    """Плитка палитры: рисунок, имя, клавиша.

    Клавиша ПОКАЗАНА, а не спрятана в справке снизу. Конструктором работают
    двумя руками — левая на клавиатуре, правая на мыши, — и подсмотреть букву
    надо там же, где выбирают инструмент.
    """
    chip = f'<span class="key">{esc(key)}</span>' if key else ""
    return (f'<button class="tool{extra}" {attrs}><span class="ico">{icon}</span>'
            f'<span class="lbl">{esc(name)}</span>{chip}</button>')


# Поиск и выбор в очереди. Скрипт страницей, а не файлом: он в двадцать строк
# и живёт ровно на одной странице; отдельный файл здесь стоил бы запроса и
# ещё одного места, где можно забыть обновить версию.
# Фильтр, «выбрать все» и счётчик «Изменений» — в static/panel.js: встроенный
# скрипт отключала политика страницы (14.12).
CHANGES_JS = ""


def mvt_stamp():
    """Когда в последний раз менялось дерево MVT. 0 — его ещё нет."""
    root = os.path.join(edits_tiles_dir() or "", "mvt")
    newest = 0
    for folder, _dirs, files in os.walk(root):
        for name in files:
            try:
                newest = max(newest, int(os.path.getmtime(
                    os.path.join(folder, name))))
            except OSError:
                continue
        # Дерево тайлов — тысячи файлов; на метку хватает первой сотни, а
        # обход целиком стоил бы полсекунды на каждое открытие страницы.
        if newest:
            break
    return newest


ROAD_CARD_CSS = """
.segbadge{display:block;width:100%;margin:0 0 8px;padding:5px 10px;text-align:left;font-size:12px;font-weight:600;
  border-radius:8px;border:1px solid var(--stroke);background:var(--surface-2);color:var(--text-2)}
.segbadge.taken{border-color:#6366f1;background:#eef0fe;color:#3f3fb0}
.segbadge.done{border-color:#0d9488;background:#e6f6f4;color:#0f6b62}
.segbadge.changed{border-color:#ea580c;background:#fff0e6;color:#9a3a06}
.cardtabs{display:flex;gap:2px;margin:0 0 10px;border-bottom:1px solid var(--stroke)}
.cardtabs button{margin:0;flex:1 1 0;min-width:0;padding:0 4px;border:0;border-radius:0;background:transparent;min-height:34px;
  color:var(--text-2);font-weight:600;font-size:13px;box-shadow:none}
.cardhead{display:flex;align-items:flex-start;gap:6px}.cardhead h3{flex:1;min-width:0;overflow-wrap:anywhere}
.closex{margin:0;min-height:28px;width:28px;padding:0;font-size:18px;line-height:1;flex:none}
.inspector .cardbar{position:sticky;bottom:-14px;z-index:2;margin:10px -14px -14px;padding:10px 14px;
  background:var(--surface);border-top:1px solid var(--stroke)}
@media (max-width:820px){.inspector .cardbar{position:static;margin:10px 0 0;padding:10px 0 0}}
.facts{margin:4px 0;font-size:12px;color:var(--text-2)}.facts summary{cursor:pointer;font-weight:600}
.facts .muted{margin-top:4px}
.cardtabs button.on{color:var(--accent);box-shadow:inset 0 -2px 0 var(--accent)}
.counters{display:flex;gap:10px;margin:8px 0}
.counter{flex:1;display:flex;align-items:center;gap:6px;border:1px solid var(--stroke);border-radius:9px;padding:4px 8px;font-size:12px;color:var(--text-2)}
.counter span{flex:1}.counter b{min-width:18px;text-align:center;color:var(--text);font-size:14px}
.counter button{margin:0;min-height:26px;width:26px;padding:0;line-height:1}
.lanewrap{border:1px solid var(--stroke);border-radius:10px;background:var(--surface-2);padding:4px}
.lanepic{display:block;max-width:100%}
.lanepic .sidelbl{font-size:10.5px;fill:#5c6370;font-weight:600}.lanepic .sidelbl.faint{fill:#9aa1ad;font-weight:400;font-size:9px}
.lanepic .arrowmark{font-size:20px;fill:#fff;font-weight:700}
.lanepic .busmark{font-size:26px;fill:#fff;font-weight:800}
.lanepic .lanehit{cursor:pointer}.lanepic .lanehit:hover{fill:rgba(60,220,255,.18)}
.lanepic .lanehit.sel{fill:rgba(60,220,255,.25);stroke:#3cdcff;stroke-width:2.5}
.lanepic .linehit{cursor:pointer}.lanepic .linehit:hover{fill:rgba(60,220,255,.35)}
.laneedit{min-height:64px;margin:6px 0 2px}
.chiprow{display:flex;flex-wrap:wrap;gap:5px;margin:4px 0}
.chip{margin:0;min-height:28px;padding:3px 9px;border-radius:999px;font-size:12px;font-weight:600;
  border:1px solid var(--stroke-2);background:var(--surface);color:var(--text)}
.chip.on{border-color:var(--accent);background:var(--accent-soft);color:var(--accent);box-shadow:inset 0 0 0 1px var(--accent)}
.chip.danger{color:var(--bad)}.chip.ghost{color:var(--text-2)}.chip:disabled{opacity:.45;cursor:not-allowed}
.hoursbox .timerow{display:flex;gap:6px;margin:4px 0}.hoursbox input[type=time]{margin-top:0}
.warnline{font-size:12px;color:#8a6200;margin:4px 0}.warnline:empty{display:none}
.spread{margin-top:14px;padding-top:6px;border-top:1px solid var(--stroke)}
.segname{font-weight:700;font-size:14px;margin:2px 0 6px}
.segstate{font-size:13px;margin:0 0 8px}.segstate b{font-weight:700}
.segstate.done b{color:#0f6b62}.segstate.taken b{color:#3f3fb0}.segstate.changed b{color:#9a3a06}
.checklist{display:flex;flex-direction:column;gap:2px;margin:6px 0}
.check{display:flex;align-items:center;gap:8px;padding:6px 4px;border-bottom:1px solid var(--stroke)}
.check .mark{flex:none;width:18px;text-align:center;font-weight:800;color:var(--text-3)}
.check.data .mark{color:#2fb36b}.check.none .mark{color:#8a8f98}
.check .txt{flex:1;min-width:0}.check .txt b{display:block;font-size:13px;font-weight:600}
.check .txt span{display:block;font-size:12px;color:var(--text-2)}
.check .chip{flex:none}
.workprog{margin:0 0 10px;padding:8px 10px;border:1px solid var(--stroke);border-radius:10px;background:var(--surface-2)}
.progline{font-size:13px}.progbar{height:6px;border-radius:3px;background:var(--stroke);margin:6px 0 2px;overflow:hidden}
.progbar span{display:block;height:100%;background:#0d9488}.progcity{margin-top:4px}
.coversum{font-size:11px;margin:0 0 0 24px}.coversum:empty{display:none}
"""


def render_editor_ml(drafts, who=""):
    """Конструктор на MapLibre — на той же карте, что у водителя.

    Устроен вокруг ОБЪЕКТОВ, а не видов правок (владелец, 14.12: «где
    сохранить, нет передвигания и скрытия»): слева узкая колонка инструментов,
    справа — свойства выбранного объекта с «Сдвинуть / Скрыть / Тип», сверху —
    «Сохранить (N)». Правки копятся черновиком и уходят на сервер одним
    нажатием, как в iD и JOSM; рядом видно, сколько ждёт публикации.
    """
    header, two = nav("/editor")

    # Каждый инструмент подписан словами: значок без подписи заставлял
    # угадывать (владелец, 14.12: «не понятно, что это такое»). Подсказка
    # при наведении говорит, ЧТО сделает щелчок по карте.
    def ri(tool, icon, label, key, title, menu=""):
        chip = f'<span class="rk">{esc(key)}</span>' if key else ""
        data = f' data-menu="{menu}"' if menu else f' data-tool="{tool}"'
        more = '<span class="more">›</span>' if menu else ""
        return (f'<button class="ri"{data} title="{esc(title)}">'
                f'<span class="ico">{icon}</span><span class="lbl">{esc(label)}</span>{more}{chip}</button>')

    def rh(text):
        return f'<div class="rh">{esc(text)}</div>'

    rail = "".join([
        ri("select", SELECT_ICON, "Выбрать", "V",
           "Щелчок — открыть объект. Значок можно потянуть мышью, стрелки двигают по 1 м."),
        ri("box", BOX_ICON, "Рамкой", "X", "Выделить много объектов сразу и скрыть, отменить или принять их пачкой."),
        rh("Поставить на дорогу"),
        ri("camera", CAMERA_ADD_ICON, "Камера", "K",
           "Щелчок по дороге — новая камера: тип (радар, камера, интеллектуальная) и в какую сторону снимает."),
        ri("point:1", POINT_ICONS[1], "Светофор", "A", "Щелчок по перекрёстку — поставить светофор."),
        ri("point:5", POINT_ICONS[5], "Переход", "S", "Щелчок по дороге — пешеходный переход (зебра)."),
        ri("point:3", POINT_ICONS[3], "Стоп-линия", "D", "Щелчок перед перекрёстком — стоп-линия."),
        ri("point:2", POINT_ICONS[2], "Лежачий", "G", "Щелчок по дороге — лежачий полицейский."),
        ri("point:4", POINT_ICONS[4], "Разворот", "F", "Щелчок — место, где можно развернуться."),
        ri("point:7", GATE_ICON, "Шлагбаум", "B", "Щелчок по въезду — шлагбаум: навигатор не поведёт сквозь него."),
        ri("maxspeed", LIMIT_ICON, "Знак скорости", "L", "Щелчок по дороге — показать и поменять ограничение скорости."),
        ri("mark:tripod", TRIPOD_ICON, "Тренога на сегодня", "T",
           "Щелчок у дороги — тренога на 3 часа: водители увидят её подтверждённой через 1–2 минуты после сохранения."),
        rh("Полосы"),
        ri("lanes", PROP_ICONS["lanes"], "Полосы и разметка", "1",
           "Щелчок по дороге — карточка дороги: полосы по сторонам, стрелки, автобусная «А», линии, свойства, участок."),
        ri("u_turn", PROP_ICONS["u_turn"], "Разворот в разрыве", "3", "Щелчок по разделителю — здесь можно развернуться."),
        rh("Нарисовать"),
        ri("", ROAD_ICONS[4], "Дорогу", "W", "Новая дорога, которой нет на карте: щелчки по точкам, Enter — готово.", menu="road"),
        ri("area:8", AREA_ICONS[8], "Перекрёсток", "J", "Обвести асфальт перекрёстка, если сборка нарисовала его криво."),
        ri("", AREA_ICONS[6], "Дом и местность", "H", "Обвести дом, газон, воду или квартал.", menu="area"),
        rh("Адреса и места"),
        ri("address", ADDRESS_ICON, "Адрес дома", "N",
           "Щелчок по дому — улица, номер и вход (подъезд, въезд). Работает по любому дому: из OSM или своему."),
        ri("venue", VENUE_ICON, "Место", "M",
           "Щелчок по пустому месту — новое заведение; по значку места — переименовать, сдвинуть, сменить вид, убрать."),
        rh("Для маршрута"),
        ri("", ROUTE_ICONS["turn_ban"], "Запреты", "", "Запрет поворота, «кирпич», одностороннее, убрать барьер.", menu="route"),
        ri("lock", LOCK_ICON, "Не менять автоматически", "Z", "Обвести место, которое автоматическая сборка не должна менять."),
    ])
    menus = {
        "road": [("road:3", ROAD_ICONS[3], "Проспект", "Q"), ("road:4", ROAD_ICONS[4], "Улица", "W"),
                 ("road:6", ROAD_ICONS[6], "Жилая", "E"), ("road:7", ROAD_ICONS[7], "Проезд", "R")],
        "area": [("area:6", AREA_ICONS[6], "Дом", "H"), ("area:9", AREA_ICONS[9], "Островок", "I"),
                 ("area:2", AREA_ICONS[2], "Зелень", ""), ("area:1", AREA_ICONS[1], "Вода", ""),
                 ("area:4", AREA_ICONS[4], "Квартал", "")],
        "route": [("turn_ban", ROUTE_ICONS["turn_ban"], "Запрет поворота", ""),
                  ("no_entry", ROUTE_ICONS["no_entry"], "Кирпич", ""),
                  ("oneway", ROUTE_ICONS["oneway"], "Одностороннее", ""),
                  ("unbarrier", ROUTE_ICONS["unbarrier"], "Убрать барьер", "")],
    }
    menu_html = "".join(
        f'<div class="menu" data-for="{name}" hidden>' + "".join(
            f'<button class="mi" data-tool="{tool}"><span class="ico">{icon}</span>'
            f'<span>{esc(label)}</span>{f"<span class=rk>{key}</span>" if key else ""}</button>'
            for tool, icon, label, key in items) + "</div>"
        for name, items in menus.items())
    return f"""<!doctype html><html lang="ru"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex, nofollow">
<title>Конструктор · RadarMap</title>
<link rel="stylesheet" href="{static_url("vendor/maplibre-gl.css")}">
<style>{CSS}
body{{overflow:hidden;padding:0}}
#map{{position:absolute;inset:var(--hdr) 340px 0 0;background:#e9ebee}}
/* Инструменты — узкой колонкой: карта и есть рабочее место. */
.rail{{position:absolute;left:12px;top:calc(var(--hdr) + 64px);z-index:4;width:214px;
  background:var(--surface);border:1px solid var(--stroke);border-radius:14px;
  box-shadow:var(--shadow);padding:5px;display:flex;flex-direction:column;gap:3px;
  max-height:calc(100vh - var(--hdr) - 84px);overflow:auto;scrollbar-width:none}}
.rail .sep{{height:1px;background:var(--stroke);margin:3px 4px}}
.ri,.mi{{position:relative;margin:0;padding:0;min-height:0;border:0;border-radius:9px;
  background:transparent;width:42px;height:38px;justify-content:center}}
.ri:hover,.mi:hover{{background:var(--hover)}}
.ri.on{{background:var(--accent-soft);box-shadow:inset 0 0 0 1.5px var(--accent)}}
.ri .ico svg{{width:32px;height:19px;display:block}}
.ri{{display:flex;align-items:center;gap:8px;width:100%;padding:2px 6px;height:30px;justify-content:flex-start;
  text-align:left;font-weight:500;font-size:13px;color:var(--text)}}
.ri .ico{{flex:none;width:32px}}
.ri .lbl{{flex:1;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}}
.ri .more{{color:var(--text-3);font-size:15px}}
.ri .rk{{font-size:10px;color:var(--text-3);font-weight:600;min-width:12px;text-align:right}}
.rail .rh{{font-size:11px;font-weight:700;color:var(--text-3);text-transform:none;margin:8px 6px 2px}}
.menu{{position:absolute;z-index:6;left:234px;background:var(--surface);border:1px solid var(--stroke);
  border-radius:12px;box-shadow:var(--shadow);padding:5px;min-width:200px}}
.mi{{width:100%;justify-content:flex-start;gap:10px;padding:6px 8px;height:auto;font-weight:500}}
.mi .ico svg{{width:36px;height:21px;display:block}}
.mi .rk{{margin-left:auto;font-size:11px;color:var(--text-3)}}
/* Верх: поиск, слои, вид — и строка сохранения. */
[hidden]{{display:none!important}}
.topbar{{position:absolute;left:12px;right:352px;top:calc(var(--hdr) + 12px);z-index:5;
  display:flex;gap:8px;align-items:center;pointer-events:none}}
.topbar > *{{pointer-events:auto}}
.topbar .find{{width:250px;padding:9px 12px;border-radius:10px;box-shadow:var(--shadow)}}
.found{{position:absolute;top:44px;left:0;width:280px;background:var(--surface);
  border:1px solid var(--stroke);border-radius:10px;box-shadow:var(--shadow);overflow:hidden}}
.found button{{display:block;width:100%;margin:0;border:0;border-radius:0;text-align:left;
  font-weight:500;border-bottom:1px solid var(--stroke)}}
.chips{{display:flex;gap:6px;background:var(--surface);border:1px solid var(--stroke);
  border-radius:10px;padding:4px;box-shadow:var(--shadow)}}
.chips label{{display:flex;gap:6px;align-items:center;font-size:13px;padding:4px 8px;
  border-radius:7px;cursor:pointer;color:var(--text-2);white-space:nowrap}}
.chips label:hover{{background:var(--hover)}}
.chips input{{margin:0;accent-color:var(--accent)}}
.chips-ttl{{font-size:12px;color:var(--text-3);padding-left:6px;white-space:nowrap}}
.chips label,.chips button{{white-space:nowrap}}
/* Вид карты — отдельной группой в правом углу, чтобы не наезжать на поиск и «Сохранить». */
.topbar{{flex-wrap:wrap}}
.layers{{display:flex;flex-direction:column;gap:2px;margin:6px 0 12px}}
.layers label{{display:flex;gap:8px;align-items:center;font-size:13px;color:var(--text);cursor:pointer}}
.layers input{{margin:0;accent-color:var(--accent)}}
.kindchips{{display:flex;flex-wrap:wrap;gap:4px 10px;margin:2px 0 6px 24px}}
.kindchips label{{font-size:12px;gap:4px}}
.todofilter{{width:100%;margin:0 0 8px;font-size:13px;padding:5px 8px}}
.layers select{{margin:2px 0 4px 24px;font-size:13px;padding:5px 8px;max-width:calc(100% - 24px)}}
.chips button{{margin:0;min-height:0;padding:5px 9px;border:0;font-weight:500;color:var(--text-2)}}
/* Сохранение — наверху правой колонки, всегда на виду. */
.savebar{{position:sticky;top:-14px;z-index:2;margin:-14px -14px 12px;padding:12px 14px 10px;
  display:grid;grid-template-columns:1fr auto;gap:6px 10px;align-items:center;
  background:var(--surface-2);border-bottom:1px solid var(--stroke)}}
.savebar .txt{{font-size:14px;color:var(--text-2)}}
.savebar .txt b{{color:var(--text)}}
.savebar button{{margin:0;min-height:36px}}
.livestate{{grid-column:1 / -1;font-size:12px;line-height:1.45;color:var(--text-2);display:flex;flex-wrap:wrap;gap:2px 8px;align-items:center}}
.livestate::before{{content:"";width:8px;height:8px;border-radius:50%;background:currentColor;flex:none}}
.livestate.busy::before{{background:#3b82f6;animation:livepulse 1s ease-in-out infinite}}
.livestate.ok::before{{background:#2fb36b}}
.livestate.bad{{color:#c62828}}
.livestate .muted{{flex-basis:100%}}
.livestate button.link{{min-height:0;padding:0}}
@keyframes livepulse{{50%{{opacity:.25}}}}
.savebar .links{{grid-column:1 / -1;display:flex;gap:14px;align-items:center;font-size:12px}}
.savebar button.link{{border:0;background:none;padding:0;min-height:0;color:var(--bad);font-size:12px;font-weight:600}}
.savebar.dirty{{background:var(--accent-soft)}}
/* Справа — свойства выбранного или работа рядом. */
.inspector{{position:absolute;right:0;top:var(--hdr);bottom:0;width:340px;z-index:4;
  background:var(--surface);border-left:1px solid var(--stroke);overflow:auto;padding:14px}}
.inspector h3{{margin:0 0 2px;font-size:16px}}
.inspector .sub{{color:var(--text-2);font-size:13px;margin-bottom:10px}}
.inspector label{{display:block;margin:10px 0 0;font-size:12px;color:var(--text-2);font-weight:600}}
.inspector input:not([type=checkbox]),.inspector select{{width:100%;margin-top:4px}}
.inspector .acts{{display:flex;flex-wrap:wrap;gap:6px;margin-top:14px}}
.inspector .acts button{{margin:0}}
.inspector .pick{{display:block;width:100%;margin-top:6px;text-align:left;border-left-width:4px}}
.inspector .keys{{margin-top:14px;padding-top:10px;border-top:1px solid var(--stroke);font-size:12px}}
.tabs{{display:flex;gap:4px;margin:0 0 10px;border-bottom:1px solid var(--stroke)}}
.tabs button{{margin:0;border:0;border-radius:0;background:transparent;min-height:34px;
  color:var(--text-2);box-shadow:none}}
.tabs button.on{{color:var(--accent);box-shadow:inset 0 -2px 0 var(--accent)}}
.todo-row{{display:block;width:100%;text-align:left;margin:0 0 6px;padding:8px 10px;
  border:1px solid var(--stroke);border-radius:9px;background:var(--surface);color:var(--text);
  font-size:13px;font-weight:500;cursor:pointer;line-height:1.35}}
.todo-row:hover{{background:var(--hover)}}
.todo-row.on{{border-color:var(--accent)}}
.todo-show{{display:inline-block;margin-top:4px;font-size:12px;font-weight:700;color:var(--accent)}}
.todo-no{{margin-left:12px;color:var(--text-3)}}.todo-no:hover{{color:var(--bad)}}
.todo-row.hint{{border-left:3px solid #0d9488}}.todo-row.miss{{border-left:3px solid #7c3aed}}
.probe{{font-size:12px;line-height:1.4;margin:2px 0 8px;min-height:16px}}.probe.ok{{color:#2fb36b;font-weight:600}}.probe.bad{{color:#d93025;font-weight:600}}
.hintfoot{{margin-top:12px;padding-top:8px;border-top:1px dashed var(--stroke)}}
.misslist .missplace{{border:1px solid var(--stroke);border-radius:10px;padding:8px 10px;margin:6px 0}}
.aliasbox{{margin-top:16px;padding-top:10px;border-top:1px solid var(--stroke)}}
.aliasrow{{display:flex;justify-content:space-between;align-items:center;gap:8px;font-size:13px;margin:4px 0}}
.netbanner{{position:absolute;left:50%;top:calc(var(--hdr) + 64px);transform:translateX(-50%);z-index:7;
  display:flex;gap:10px;align-items:center;max-width:min(560px,calc(100vw - 24px));background:var(--bad);color:#fff;
  border-radius:10px;padding:8px 8px 8px 14px;font-size:13px;box-shadow:var(--shadow)}}
.netbanner[hidden]{{display:none}}
.netbanner button{{margin:0;min-height:30px;background:transparent;color:#fff;border-color:#ffffff88}}
.todo-row.gone{{opacity:.55;text-decoration:line-through}}
.mine-row{{display:flex;gap:6px;align-items:center}}
.mine-row .todo-row{{flex:1 1 auto}}
.mine-row button.act{{margin:0 0 6px;padding:5px 9px;min-height:0;font-size:12px}}
.legend-line{{font-size:12px;color:var(--text-3);margin-top:12px;line-height:1.5}}
/* Образцы легенды — в колонку шириной 26 px, чтобы подписи стояли ровно. */
.dot{{display:inline-block;flex:none;width:10px;height:10px;border-radius:50%;margin:0 12px 0 4px;box-sizing:border-box}}
.dot.halo{{width:14px;height:14px;margin:0 10px 0 2px;opacity:.5}}
.sw{{display:inline-block;flex:none;width:18px;margin:0 8px 0 0;box-sizing:border-box}}
.sw.line{{border-top:3px solid}}
.sw.dash{{border-top:3px dashed}}
.sw.area{{height:12px;border:2px dashed;border-radius:2px}}
.sw.diamond{{width:9px;height:9px;margin:0 12px 0 5px;transform:rotate(45deg);border-radius:2px}}
.sw.cone{{width:0;height:0;border-left:7px solid transparent;border-right:7px solid transparent;border-bottom:12px solid;
  margin:0 10px 0 2px;opacity:.6}}
.legend-line .lg{{display:flex;align-items:center}}
.legend-line .lg-h{{font-weight:700;color:var(--text-2);margin-top:10px}}
.hintbar{{position:absolute;left:240px;right:352px;bottom:12px;z-index:4;pointer-events:none;
  display:flex;justify-content:center}}
.hintbar span{{background:rgba(28,28,30,.82);color:#fff;font-size:13px;padding:7px 12px;
  border-radius:9px;max-width:720px}}
.hintbar span:empty{{display:none}}
.toast{{position:absolute;left:50%;transform:translateX(-50%);bottom:56px;z-index:6;display:none;
  gap:10px;align-items:center;background:var(--text);color:#fff;border-radius:10px;padding:8px 8px 8px 14px;
  font-size:13px;box-shadow:var(--shadow)}}
.toast.on{{display:flex}}
.toast button{{margin:0;min-height:30px;background:transparent;color:#fff;border-color:#ffffff55}}
/* Меню правой кнопкой: что можно сделать с этим объектом или в этом месте. */
.ctx{{position:absolute;z-index:8;min-width:230px;max-width:300px;background:var(--surface);
  border:1px solid var(--stroke);border-radius:12px;box-shadow:0 8px 28px rgba(20,24,30,.18);padding:6px}}
.ctx .ttl{{font-size:12px;font-weight:700;color:var(--text-2);padding:6px 10px 4px}}
.ctx .sep{{height:1px;background:var(--stroke);margin:5px 4px}}
.ctx button{{display:flex;width:100%;margin:0;border:0;border-radius:8px;justify-content:flex-start;
  gap:8px;font-weight:500;min-height:32px;padding:6px 10px;background:transparent}}
.ctx button:hover{{background:var(--hover)}}
.ctx button.danger{{color:var(--bad)}}
.ctx button .k{{margin-left:auto;font-size:11px;color:var(--text-3)}}
.ctx .sub{{padding-left:14px}}
.movetag{{position:absolute;z-index:7;pointer-events:none;background:#0b62d0;color:#fff;font-size:12px;
  font-weight:600;padding:5px 9px;border-radius:8px;white-space:nowrap;box-shadow:0 4px 14px rgba(0,0,0,.2)}}
.movetag.bad{{background:#d93025}}
.hovertag{{position:absolute;z-index:6;pointer-events:none;background:var(--surface);color:var(--text);
  border:1px solid var(--stroke);border-radius:9px;padding:6px 9px;font-size:12px;line-height:1.35;
  box-shadow:0 4px 14px rgba(20,24,30,.14);max-width:260px}}
.hovertag b{{display:block;font-weight:700}}
.hovertag span{{color:var(--text-2)}}
.todo-lead{{margin-bottom:8px}}
.fieldcap{{font-size:12px;font-weight:700;color:var(--text-2);margin:12px 0 5px}}
.facing{{font-size:14px;font-weight:700;color:var(--accent);margin:8px 0 4px}}
.facing:empty{{display:none}}
.facing.small{{font-size:12px;font-weight:600;margin:4px 0 0}}
.conehandle{{width:28px;height:28px;border-radius:50%;background:#0b62d0;color:#fff;font-size:16px;font-weight:700;
  display:flex;align-items:center;justify-content:center;border:2px solid #fff;box-shadow:0 2px 8px rgba(0,0,0,.35);cursor:grab}}
.seg{{display:flex;gap:6px;flex-wrap:wrap}}
.seg button{{flex:1 1 0;min-width:0;overflow-wrap:anywhere;margin:0;display:flex;flex-direction:column;align-items:flex-start;gap:1px;
  padding:7px 9px;text-align:left;font-weight:600}}
.seg button span{{font-size:11px;font-weight:400;color:var(--text-2);line-height:1.25}}
.seg button.on{{border-color:var(--accent);background:var(--accent-soft);color:var(--accent);box-shadow:inset 0 0 0 1px var(--accent)}}
.todo-group{{margin:0 0 14px}}
.todo-head{{font-weight:700;font-size:13px;margin:2px 0 3px}}
.todo-group .muted{{font-size:12px;margin-bottom:6px;line-height:1.4}}
.todo-row b{{display:block;font-weight:600}}
.todo-row span{{display:block;font-size:12px;color:var(--text-2);font-weight:400;margin-top:1px}}
.legend-line div{{margin-top:4px}}
.ttl-stage{{font-size:12px;font-weight:700;color:var(--text-2);margin:12px 0 4px}}
.stage-tag{{font-size:11px;padding:1px 7px;border-radius:999px;margin-left:6px;white-space:nowrap}}
.boxsel{{position:absolute;z-index:3;border:2px dashed var(--accent);background:rgba(11,98,208,.08);
  pointer-events:none}}
.selrow{{display:flex;align-items:center;gap:8px;padding:8px 0;border-bottom:1px solid var(--stroke)}}
.selrow span{{flex:1}}
.selrow button{{margin:0;min-height:30px;padding:5px 10px}}
.handle{{width:14px;height:14px;border-radius:50%;border:2px solid #fff;background:#ffb020;
  box-shadow:0 0 0 1px #0006;cursor:grab}}
.handle.node{{background:#9b7bff}}
.handle.mid{{width:10px;height:10px;opacity:.65;background:#8a8f98}}
.handle.move{{background:var(--accent);width:16px;height:16px}}
.handle.pin{{background:#e5484d;width:18px;height:18px}}
.handle.on{{box-shadow:0 0 0 3px var(--accent)}}
.maplibregl-popup-content{{border-radius:10px;font-size:13px;box-shadow:var(--shadow)}}
.maplibregl-ctrl-attrib{{font-size:10px}}
@media (max-width:820px){{
  #map{{right:0;bottom:36vh}}
  .inspector{{top:auto;height:36vh;width:auto;left:0;border-left:0;border-top:1px solid var(--stroke)}}
  .rail{{top:auto;bottom:calc(36vh + 8px);left:8px;right:8px;width:auto;flex-direction:row;
    overflow-x:auto;max-height:none}}
  .rail .sep{{width:1px;height:auto;margin:4px 3px}}
  .rail .rh,.ri .lbl,.ri .more,.ri .rk{{display:none}}
  .ri{{width:auto;height:auto;padding:4px}}
  .menu{{left:8px;bottom:calc(36vh + 62px);top:auto!important}}
  .topbar{{right:12px;flex-wrap:wrap}}
  .topbar .find{{width:100%}}
  .chips{{display:none}}
  .hintbar{{left:8px;right:8px;top:calc(var(--hdr) + 60px);bottom:auto}}
  .maplibregl-ctrl-bottom-right{{bottom:56px}}
}}
{ROAD_CARD_CSS}
</style></head>
<body class="{"two" if two else ""}" data-base="{esc(BASE)}">{header}
<div id="map"></div>
<div class="topbar" data-base="{esc(u(''))}" data-who="{esc(who)}" data-drafts="{drafts}" data-next-build="{int(next_roads_build())}">
  <div style="position:relative">
    <input id="find" class="find" placeholder="Адрес, «41.31, 69.28», «#12» или камера"
           autocomplete="off" enterkeyhint="search">
    <div class="found" id="found" hidden></div>
  </div>
  <div class="chips viewbar">
    <button id="viewday" title="Переключить дневную и ночную карту (Y)">Ночная карта</button>
    <button id="viewsat" title="Открыть это место на спутниковом снимке в редакторе iD (\\)">Спутник</button>
  </div>
</div>
<div class="rail" id="rail">{rail}</div>
{menu_html}
<aside class="inspector" id="inspector">
  <div class="savebar" id="savebar">
    <span class="txt" id="pendingtext">Всё сохранено</span>
    <button id="save" class="primary" disabled title="Сохранить (Ctrl+S)">Сохранить</button>
    <div class="links"><button id="discard" class="link" hidden>Отменить всё</button>
      <a id="publink" href="{esc(u("/release"))}" title="Что уже сохранено и когда дойдёт до водителей">Выпуск к водителям →</a></div>
    <div class="livestate" id="livestate" hidden></div>
  </div>
  <div id="card" hidden></div>
  <div id="side">
    <div class="tabs"><button data-tab="work" class="on" id="worksum">Что поправить</button>
      <button data-tab="mine" id="minesum">Мои правки</button></div>
    <div id="progress" class="workprog" hidden></div>
    <select id="todofilter" class="todofilter" title="Какие задачи показывать">
      <option value="all">все задачи</option>
      <option value="arrows">стрелки на подходах</option>
      <option value="segment">участки</option>
      <option value="conflict">полосы спорят со стрелками</option>
      <option value="junction">перекрёстки</option>
      <option value="hint">подсказки по трекам</option>
      <option value="lanes">число полос</option>
      <option value="limit">знаки ограничения</option>
      <option value="miss">адреса</option>
      <option value="failed">не легли на карту</option>
    </select>
    <div id="todo"></div>
    <div id="mine" hidden></div>
    <div class="legend-line"><b>Что показывать на карте</b>
      <div class="layers">
    <label title="Камеры из базы — их можно двигать и скрывать"><input type="checkbox" id="lyr-cams" checked>Камеры</label>
    <select id="camfilter" title="Какие камеры показывать">
      <option value="all">все камеры</option>
      <option value="attention">с жалобами и под вопросом</option>
      <option value="changed">изменённые, ждут выпуска</option>
      <option value="hidden">только скрытые</option>
    </select>
    <label title="Ваши изменения и изменения других модераторов поверх карты"><input type="checkbox" id="lyr-mine" checked>Изменения</label>
    <select id="editfilter" title="Какие правки показывать на карте">
      <option value="all">все правки</option>
      <option value="mine">только мои</option>
      <option value="waiting">ждут выпуска</option>
      <option value="live">уже у водителей</option>
      <option value="failed">не легли на карту</option>
    </select>
    <div class="kindchips" id="kindchips" title="Виды правок на карте">
      <label><input type="checkbox" data-kind="lanes" checked>Полосы</label>
      <label><input type="checkbox" data-kind="points" checked>Точки</label>
      <label><input type="checkbox" data-kind="roads" checked>Дороги</label>
      <label><input type="checkbox" data-kind="areas" checked>Местность</label>
      <label><input type="checkbox" data-kind="route" checked>Запреты и знаки</label>
      <label><input type="checkbox" data-kind="search" checked>Поиск</label>
    </div>
    <label title="Спрятать дома, деревья, заведения и номера домов — видны только дороги и разметка"><input type="checkbox" id="lyr-roadsonly">Только дороги</label>
    <label title="Дома, которые нашла нейросеть по снимкам и которых нет на карте (C)"><input type="checkbox" id="lyr-cand">Дома от нейросети</label>
    <label title="Заведения и номера домов из файлов поиска: щелчок по месту открывает карточку (видно при приближении до домов)"><input type="checkbox" id="lyr-places" checked>Адреса и места</label>
    <label title="Подсказки по трекам водителей: здесь разворачиваются, налево никто не поворачивает, дорога смещена, дороги нет"><input type="checkbox" id="lyr-hints" checked>Подсказки по трекам</label>
    <label title="Где ездят: плотность проездов за 30 дней по анонимным кускам треков (O). Видна при приближении до улиц"><input type="checkbox" id="lyr-dens">Где ездят</label>
    <div class="muted coversum" id="denssum"></div>
    <label title="Кайма по дорогам: какие участки уже проверены (U)"><input type="checkbox" id="lyr-cover">Участки: что проверено</label>
    <div class="muted coversum" id="coversum"></div>
      </div>
      <b>Как читать карту</b>
      <div class="lg-h">Правки</div>
      <div class="lg"><span class="dot" style="background:#3b82f6"></span>ещё не сохранена</div>
      <div class="lg"><span class="dot" style="background:#ffb020"></span>сохранена, ждёт выпуска к водителям</div>
      <div class="lg"><span class="dot" style="background:#2fb36b"></span>уже у водителей</div>
      <div class="lg"><span class="dot" style="background:#8b5cf6"></span>ждёт второго модератора</div>
      <div class="lg"><span class="dot" style="background:#9aa0a6;opacity:.7"></span>правка отменена</div>
      <div class="lg"><span class="sw dash" style="border-color:#e5484d"></span>дорога убрана с карты</div>
      <div class="lg"><span class="dot" style="background:linear-gradient(135deg,#fff 40%,#c62828 40% 60%,#fff 60%);border:2px solid #c62828"></span>перечёркнутый кружок — точка скрыта с карты</div>
      <div class="lg"><span class="sw area" style="border-color:#64748b;background:rgba(100,116,139,.1)"></span>«Не менять автоматически»: здесь сборка ничего не меняет</div>
      <div class="lg"><span class="dot" style="background:linear-gradient(#d93025 38%,#fff 38% 62%,#d93025 62%)"></span>знаки запрета, одностороннего, скорости — влияют на маршруты и лимиты, водитель их не видит</div>
      <div class="lg-h">Камеры</div>
      <div class="lg"><span class="dot" style="background:#d93025"></span>камера или радар из базы</div>
      <div class="lg"><span class="sw diamond" style="background:#3d4652"></span>тренога или передвижной радар; бледная — не подтверждена</div>
      <div class="lg"><span class="dot" style="background:#7a2fb0"></span>пост ДПС на сегодня</div>
      <div class="lg"><span class="dot halo" style="background:#d39a00"></span>ореол: место под вопросом</div>
      <div class="lg"><span class="dot halo" style="background:#e5484d"></span>ореол: жалоба «стоит не там»</div>
      <div class="lg"><span class="dot halo" style="background:#2fb36b"></span>ореол: решение по камере принято</div>
      <div class="lg"><span class="dot halo" style="background:#3b82f6"></span>ореол цвета правки — новая, сдвинутая или изменённая камера</div>
      <div class="lg"><span class="dot" style="background:#9aa0a6;opacity:.8"></span>серая перечёркнутая — скрыта, ждёт выпуска</div>
      <div class="lg"><span class="sw cone" style="border-bottom-color:#6b7280"></span>сектор — куда смотрит камера</div>
      <div class="lg-h">Участки (слой «Участки: что проверено»)</div>
      <div class="lg"><span class="sw line" style="border-color:#0d9488"></span>проверен</div>
      <div class="lg"><span class="sw line" style="border-color:#6366f1"></span>в работе</div>
      <div class="lg"><span class="sw line" style="border-color:#ea580c"></span>изменился после проверки</div>
      <div class="lg-h">Подсказки</div>
      <div class="lg"><span class="dot" style="background:#fff;border:2px solid #7c3aed"></span>«4?» — число полос, как у соседних участков</div>
      <div class="lg"><span class="sw area" style="border-color:#1a9fc0;background:rgba(60,220,255,.18)"></span>дом, найденный нейросетью: щелчок — принять</div>
      <div class="lg"><span class="dot" style="background:#0d9488"></span>по трекам: здесь разворачиваются или налево не поворачивают</div>
      <div class="lg"><span class="dot" style="background:#c026d3"></span>по трекам: дорога смещена, дороги нет или по ней не ездят</div>
      <div class="lg"><span class="dot" style="background:#7c3aed;border:2px solid #fff"></span>место из поиска (слой «Адреса и места»)</div>
      <div class="lg"><span class="sw line" style="border-top-width:6px;border-color:rgba(37,99,235,.7)"></span>где ездят — чем гуще, тем больше проездов</div>
      <div class="muted">Наведите на любой значок — подпись скажет, что это и что с ним можно сделать.
        Правая кнопка мыши — все действия.</div></div>
  </div>
</aside>
<div class="hintbar"><span id="hint"></span></div>
<div class="toast" id="toast"></div>
<div class="netbanner" id="netbanner" role="alert" hidden></div>
<script src="{static_url("vendor/maplibre-gl.js")}"></script>
<script src="{static_url("camera_form.js")}"></script>
<script src="{static_url("editor_gl.js")}"></script>
</body></html>"""


# Стиль карты конструктора — ТОТ ЖЕ шаблон, что вшит в приложение
# (server/omt/make_style.py --app → RadarMap/Resources/MapStyle). Ищем его
# рядом с панелью (выкладка кладёт копию в static/style) и в репо.
WEBROOT = os.environ.get("RADARMAP_WEBROOT", os.path.dirname(CAMERAS_PATH))
STYLE_DIRS = [d for d in (
    os.environ.get("RADARMAP_STYLE_DIR", ""),
    os.path.join(os.path.dirname(os.path.abspath(__file__)), "static", "style"),
    os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "RadarMap",
                 "Resources", "MapStyle")) if d]
_RELEASE = {"mtime": None, "version": None}


def tiles_base():
    """Где лежат тайлы, глифы и спрайт: каталог сайта над панелью
    (/radarmap/admin → /radarmap). Путь без хоста — браузер дополнит своим, и
    политика страницы остаётся «только свой источник». RADARMAP_TILES_BASE —
    для разработки на маке, где выпуска рядом нет."""
    override = os.environ.get("RADARMAP_TILES_BASE", "").rstrip("/")
    if override:
        return override
    return BASE.rsplit("/", 1)[0] if BASE else ""


def tile_release():
    """Номер текущего выпуска тайлов из tiles_root.json. Подпись здесь не
    проверяем: стиль только показывает карту и ничего не применяет молча."""
    path = os.path.join(WEBROOT, "tiles_root.json")
    try:
        mtime = os.path.getmtime(path)
    except OSError:
        return None
    if _RELEASE["mtime"] != mtime:
        try:
            with open(path, encoding="utf-8") as handle:
                envelope = json.load(handle)
            payload = json.loads(base64.b64decode(envelope["payload"]))
            _RELEASE.update(mtime=mtime, version=int(payload["version"]))
        except (OSError, ValueError, KeyError, TypeError):
            return None
    return _RELEASE["version"]


def editor_style(theme):
    """Стиль карты для конструктора, готовый к загрузке, или None."""
    theme = "dark" if theme == "dark" else "light"
    version = tile_release()
    base = tiles_base()
    for folder in STYLE_DIRS:
        path = os.path.join(folder, f"map_style_{theme}.json")
        try:
            with open(path, encoding="utf-8") as handle:
                text = handle.read()
        except OSError:
            continue
        if version is None and "{{TILESET}}" in text:
            return None
        text = text.replace("{{BASE}}", base).replace("{{TILESET}}", str(version))
        try:
            return json.loads(text)
        except ValueError:
            return None
    return None


def editor_panel_css():
    """Палитра, карточка и полоска отмены — одни у обоих конструкторов."""
    return f""".tools{{position:absolute;top:calc(var(--hdr) + 12px);left:12px;z-index:4;display:flex;gap:8px;
flex-direction:column;width:260px;max-height:calc(100vh - var(--hdr) - 36px);overflow:auto}}
.tool{{display:flex;align-items:center;gap:10px;padding:7px 10px;
border-radius:10px;border:1px solid #2b3038;background:#12161df2;color:#8ea0bb;
font-size:13px;cursor:pointer;text-align:left}}
.tool.on{{background:#101f2e;color:#3cdcff;border-color:#17384d}}
.tool:hover{{border-color:#3a4453}}
.ico{{flex:0 0 auto;width:48px;height:28px;border-radius:6px;overflow:hidden;
background:#0b0e13;display:block}}
.ico svg{{display:block;width:48px;height:28px}}
.lbl{{flex:1 1 auto}}
.key{{flex:0 0 auto;font-size:11px;color:#5d6b80;border:1px solid #2b3038;
border-radius:5px;padding:1px 6px}}
.tool.on .key{{color:#3cdcff;border-color:#17384d}}
/* Холст выбирается наверху и одним движением. Своя карта отвечает на вопрос
   «что увидит водитель», спутник — «где объект стоит на самом деле»;
   переключаться приходится ежеминутно, и прятать это в клавишу нельзя. */
.views{{display:flex;gap:6px;background:#12161df2;border:1px solid #232a35;
border-radius:10px;padding:4px}}
.view{{flex:1;padding:8px 10px;border-radius:8px;border:0;background:transparent;
color:#8ea0bb;font-size:13px;cursor:pointer}}
.view.on{{background:#101f2e;color:#3cdcff}}
/* Дневная схема — отдельная кнопка, а не третий вид карты: спутник и своя
   карта исключают друг друга, а день со спутником — нет. */
.view.day{{flex:0 0 auto;padding:8px 12px}}
.legend{{background:#12161de6;border:1px solid #232a35;border-radius:10px;
padding:9px 11px;font-size:12px;color:#8ea0bb;line-height:1.5}}
.card{{position:absolute;top:calc(var(--hdr) + 12px);right:12px;width:300px;z-index:5;
background:#12161d;border:1px solid #232a35;border-radius:14px;padding:14px}}
.card[hidden]{{display:none}}
.card h3{{margin:0 0 4px;font-size:15px}}
.card label{{display:block;margin:10px 0 0;font-size:12px;color:#8ea0bb}}
.card input{{width:100%;margin-top:4px;padding:9px 11px;border-radius:9px;
border:1px solid #2b3038;background:#0d1116;color:#e7e9ee;font-size:14px}}
.card button{{margin-top:12px;margin-right:8px}}
.card button.ghost{{background:#12161d;color:#8ea0bb;border:1px solid #2b3038}}
.card button.pick{{display:block;width:100%;margin-top:8px;text-align:left;
background:#0d1116;color:#e7e9ee;border:1px solid #2b3038;border-left-width:4px}}
.card .keys{{margin-top:12px;padding-top:10px;border-top:1px solid #1b2231;
font-size:11px}}
.hint{{font-size:12px;color:#8ea0bb;line-height:1.5}}
/* Полоска отмены. Не диалог подтверждения: тот тормозит на каждом объекте и
   всё равно проматывается не глядя, а отмена после факта стоит ноль, пока не
   нужна. Ровно так же сделано на карте камер. */
.toast{{position:absolute;left:50%;bottom:22px;transform:translateX(-50%);z-index:6;
background:#12161df2;border:1px solid #2b3038;border-radius:12px;padding:10px 14px;
font-size:13px;display:none;gap:12px;align-items:center}}
.toast.on{{display:flex}}
.toast button{{padding:6px 12px;font-size:13px}}
/* Очередь работы. Панель обязана говорить, что делать дальше: пустой экран
   карты — это вопрос «а где работать?», на который модератор отвечает своей
   памятью, а она кончается на третьем сеансе. */
.find{{width:100%;padding:10px 12px;border-radius:10px;border:1px solid #2b3038;
background:#12161df2;color:#e7e9ee;font-size:14px}}
.found{{background:#12161df2;border:1px solid #232a35;border-radius:10px;
overflow:hidden}}
.found button{{display:block;width:100%;margin:0;text-align:left;padding:9px 11px;
font-size:12px;background:transparent;border:0;border-bottom:1px solid #1b2231;
color:#8ea0bb;border-radius:0}}
.found button:hover{{background:#182029;color:#e7e9ee}}
.toolrow{{display:flex;gap:8px;flex-direction:column}}
.toolrow.draw{{padding:8px}}
.card select{{width:100%;margin-top:4px;padding:9px 11px;border-radius:9px;
border:1px solid #2b3038;background:#0d1116;color:#e7e9ee;font-size:14px}}
.work{{background:#12161de6;border:1px solid #232a35;border-radius:10px}}
.work summary{{padding:9px 11px;font-size:12px;color:#8ea0bb;cursor:pointer;
list-style:none}}
.work summary::-webkit-details-marker{{display:none}}
.work[open] summary{{border-bottom:1px solid #1b2231}}
.todo{{max-height:42vh;overflow:auto;padding:8px}}
.todo-row{{display:block;width:100%;text-align:left;margin-top:4px;padding:6px 8px;
border:1px solid #232a35;border-radius:8px;background:#0d1116;color:#8ea0bb;
font-size:12px;cursor:pointer;line-height:1.35}}
.todo-row:hover{{background:#182029;color:#e7e9ee}}
.todo-row.on{{border-color:#17384d;color:#3cdcff}}
.todo-row.draft{{border-left:3px solid #ffb020}}
.todo-row.done{{border-left:3px solid #2f6b3c;color:#6f8299}}

/* Телефон. Это ОСНОВНОЙ сценарий, а не запасной: очередь разбирают в дороге и
   в перерыве. На столе панель инструментов слева стоит на месте, а на экране
   в четыреста точек она съедает половину карты — и работать становится не
   с чем.

   Поэтому инструменты уезжают вниз одной строкой (большой палец достаёт до
   низа, а не до верха), карточка становится листом снизу вверх, а очередь
   складывается — её открывают, когда ищут работу, а не когда её делают. */
@media (max-width:700px) {{
  /* Потолок высоты обязателен. Без него панель инструментов со всеми
     раскрытыми списками занимает экран целиком и закрывает карту — то есть
     ровно то, ради чего её открыли. */
  .tools{{position:absolute;top:auto;left:8px;right:8px;bottom:8px;width:auto;
          max-height:52vh;overflow:auto;gap:6px}}
  .toolrow{{flex-direction:row;overflow-x:auto;scrollbar-width:none}}
  .toolrow::-webkit-scrollbar{{display:none}}
  .tool{{flex:0 0 auto;font-size:15px;padding:12px 14px}}
  .keyhelp{{display:none}}
  .todo{{max-height:30vh}}
  /* Свёрнутые списки на телефоне — одна строка вместо шести кнопок. */
  .work summary{{padding:11px}}
  #map{{inset:var(--hdr) 0 0 0}}
  .card{{top:auto;left:0;right:0;bottom:0;width:auto;border-radius:16px 16px 0 0;
         max-height:72vh;overflow:auto;padding:16px}}
  .card input{{padding:12px;font-size:16px}}
  .card button{{width:100%;margin:10px 0 0;padding:13px;font-size:16px}}
  .card button.pick{{padding:14px;font-size:15px}}
  .toast{{left:8px;right:8px;bottom:auto;top:60px;transform:none;
          justify-content:space-between}}
}}
"""


def editor_palette(drafts):
    """Плитки инструментов, подсказка и очередь работы — общие у обоих
    конструкторов: модератор переходит между ними и не должен искать
    знакомую плитку заново."""
    return f"""  <div class="toolrow">
    {tool_button(SELECT_ICON, "Выбрать", "V", 'data-kind="select"', " on")}
    {tool_button(PROP_ICONS["lanes"], "Полосы", "1", 'data-kind="lanes"')}
    {tool_button(PROP_ICONS["turn_lanes"], "Направления", "2",
                 'data-kind="turn_lanes"')}
    {tool_button(PROP_ICONS["u_turn"], "Разворот", "3", 'data-kind="u_turn"')}
  </div>
  <details class="work" id="drawbox" open>
    <summary>Нарисовать дорогу</summary>
    <div class="toolrow draw">
      {tool_button(ROAD_ICONS[3], "Проспект", "Q",
                   'data-kind="geometry" data-cls="3"')}
      {tool_button(ROAD_ICONS[4], "Улица", "W",
                   'data-kind="geometry" data-cls="4"')}
      {tool_button(ROAD_ICONS[6], "Жилая", "E",
                   'data-kind="geometry" data-cls="6"')}
      {tool_button(ROAD_ICONS[7], "Проезд", "R",
                   'data-kind="geometry" data-cls="7"')}
    </div>
  </details>
  <details class="work" id="pointbox" open>
    <summary>Поставить обстановку</summary>
    <div class="toolrow draw">
      {tool_button(POINT_ICONS[1], "Светофор", "A",
                   'data-kind="point" data-point="1"')}
      {tool_button(POINT_ICONS[5], "Переход", "S",
                   'data-kind="point" data-point="5"')}
      {tool_button(POINT_ICONS[3], "Стоп-линия", "D",
                   'data-kind="point" data-point="3"')}
      {tool_button(POINT_ICONS[4], "Разворот", "F",
                   'data-kind="point" data-point="4"')}
      {tool_button(POINT_ICONS[2], "Лежачий", "G",
                   'data-kind="point" data-point="2"')}
    </div>
  </details>
  <div class="legend cover" id="cover"></div>
  <details class="work" id="landbox" open>
    <summary>Обвести дом и местность</summary>
    <div class="toolrow draw">
      {tool_button(AREA_ICONS[6], "Дом", "H", 'data-kind="area" data-area="6"')}
      {tool_button(AREA_ICONS[2], "Зелень", "", 'data-kind="area" data-area="2"')}
      {tool_button(AREA_ICONS[1], "Вода", "", 'data-kind="area" data-area="1"')}
      {tool_button(AREA_ICONS[4], "Квартал", "", 'data-kind="area" data-area="4"')}
      {tool_button(AREA_ICONS[9], "Островок", "I", 'data-kind="area" data-area="9"')}
    </div>
  </details>
  <details class="work" id="routebox">
    <summary>Маршрут: что нельзя</summary>
    <div class="toolrow draw">
      {tool_button(ROUTE_ICONS["turn_ban"], "Запрет поворота", "", 'data-kind="turn_ban"')}
      {tool_button(ROUTE_ICONS["no_entry"], "Кирпич", "", 'data-kind="no_entry"')}
      {tool_button(ROUTE_ICONS["oneway"], "Одностороннее", "", 'data-kind="oneway"')}
      {tool_button(ROUTE_ICONS["unbarrier"], "Убрать барьер", "", 'data-kind="unbarrier"')}
    </div>
    <div class="legend">Идёт в маршруты — их пересобирают раз в месяц (первый понедельник), не в тайлы.
      Опору в OSM ищет сборка; не нашла однозначно — правка ждёт проверки.</div>
  </details>
  <details class="work" id="areabox">
    <summary>Отметить своё</summary>
    <div class="toolrow draw">
      {tool_button(LOCK_ICON, "Размечено руками", "Z", 'data-kind="lock"')}
    </div>
    <div class="legend">Внутри размеченной области воскресная пересборка
      смотрит и докладывает, но ничего не двигает сама.</div>
  </details>
  <div class="legend" id="hint">Черновиков: {drafts}. Клик по дороге ставит
    объект, клик по объекту — правит. Панель ничего не публикует.</div>
  <div class="legend keyhelp">V выбрать · 1–3 свойства · Q W E R дорога ·
    Ctrl+D не примыкать · H дом · I островок ·
    A S D F G обстановка · Z разметить область ·
    Enter закончить · Backspace снять вершину ·
    Delete убрать вершину · Esc отменить · Ctrl+Z вернуть ·
    \\ снимок в iD · ] [ по очереди</div>
  <details class="work" id="work">
    <summary id="worksum">Здесь работать</summary>
    <div class="todo" id="todo"></div>
  </details>
"""


def render_editor(api_key, drafts):
    """Страница конструктора.

    Тот же стек и та же форма, что у /map: своя полная страница вместо page(),
    потому что карта обязана занять экран целиком, а не жить внутри <main> с
    полями. Там уже стоит карта со спутником, ключ, послабленная ровно на одной
    странице CSP и свой скрипт файлом без сборки. Второй стек ради второй карты
    означал бы две подложки, два способа авторизации и две вещи, которые
    ломаются порознь.
    """
    header, two = nav("/editor")
    return f"""<!doctype html><html lang="ru"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex, nofollow">
<title>Конструктор · RadarMap</title><style>{CSS}
body{{overflow:hidden}}
#map{{position:absolute;inset:var(--hdr) 0 0 0;background:#0e1013}}
/* Земля своей карты.
   Красить контейнер бесполезно: ymaps кладёт поверх свою панель со СВОЕЙ
   светлой картинкой-фоном (тот самый «в клеточку»), и наша ночная схема
   выходила чёрным по белому. Гасим картинку и задаём цвет там, где он
   действительно виден. Селектор по куску класса, а не по версии: версия
   библиотеки в имени класса и меняется вместе с ней. */
#map ymaps[class*="i-ua_js"], #map ymaps[class$="ground-pane"]
{{background-image:none;background-color:#0e1013}}
{editor_panel_css()}
</style></head>
<body class="{"two" if two else ""}" data-base="{esc(BASE)}">{header}
<div id="map"></div>
<div class="tools" data-base="{esc(u(''))}" data-drafts="{drafts}">
  <input id="find" class="find" placeholder="Место, «41.31, 69.28» или «#12»"
         autocomplete="off" enterkeyhint="search">
  <div class="found" id="found" hidden></div>
  <div class="views">
    <button id="viewschema" class="view on">Своя карта</button>
    <button id="viewsat" class="view" title="Это место в iD по снимкам Bing/Esri — правка в OSM (\\)">Снимок → iD</button>
    <button id="viewday" class="view day" title="Дневная и ночная схема (Y)">День</button>
  </div>
{editor_palette(drafts)}</div>
<aside class="card" id="card" hidden></aside>
<div class="toast" id="toast"></div>
<script src="https://api-maps.yandex.ru/2.1/?apikey={esc(api_key)}&lang=ru_RU"></script>
<script src="{esc(static_url('editor.js'))}"></script>
</body></html>"""


def camera_queue(conn):
    """Нерешённые репорты, сгруппированные по камере, с уже посчитанным сигналом."""
    now = time.time()
    rows = conn.execute("""
        SELECT camera_id, reason, ip, device, received, lat, lon, db_version
        FROM camera_reports
        WHERE resolved = ? AND COALESCE(snooze_until, 0) < ?
        ORDER BY received""", (RESOLVED_NEW, now)).fetchall()

    grouped = {}
    for row in rows:
        item = grouped.setdefault(row["camera_id"], {
            "camera_id": row["camera_id"], "gone_ips": set(), "wrong_ips": set(),
            "here_ips": set(), "counts": {"gone": 0, "wrong_location": 0, "still_here": 0},
            "oldest": row["received"], "newest": row["received"],
            "last_here": 0, "points": [], "db_versions": set(),
        })
        item["counts"][row["reason"]] = item["counts"].get(row["reason"], 0) + 1
        item["oldest"] = min(item["oldest"], row["received"])
        item["newest"] = max(item["newest"], row["received"])
        # Кворум по РАЗНЫМ адресам: device — свежий UUID на каждый запрос, им
        # «пять разных устройств» рисуются с одного телефона за минуту.
        # Старые строки без ip (до миграции) в кворум не идут: лучше не снять
        # исчезнувшую камеру, чем снять стоящую.
        bucket = {"gone": "gone_ips", "wrong_location": "wrong_ips",
                  "still_here": "here_ips"}.get(row["reason"])
        if bucket and row["ip"]:
            item[bucket].add(row["ip"])
        if row["reason"] == "still_here":
            item["last_here"] = max(item["last_here"], row["received"])
        elif row["lat"] and row["lon"]:
            item["points"].append((row["lat"], row["lon"]))
        if row["db_version"]:
            item["db_versions"].add(row["db_version"])

    for item in grouped.values():
        item["suggest_hide"] = suggests_hide(item, now)
        item["disputed"] = item["counts"]["gone"] > 0 and item["counts"]["still_here"] > 0
    # Сначала то, что готово к решению, потом спорное, потом по силе сигнала.
    return sorted(grouped.values(),
                  key=lambda i: (not i["suggest_hide"], not i["disputed"],
                                 -len(i["gone_ips"]), i["oldest"]))


def suggests_hide(item, now):
    """Дозрел ли сигнал до ПРЕДЛОЖЕНИЯ скрыть (не до скрытия — решает человек)."""
    if len(item["gone_ips"]) < SUGGEST_MIN_IPS:
        return False
    if now - item["oldest"] < SUGGEST_MIN_AGE_DAYS * DAY:
        return False
    # Хотя бы одно свежее «камера на месте» отменяет предложение: краудсорс
    # спорит сам с собой, и в этом случае молчать нельзя.
    return not (item["last_here"] and now - item["last_here"] < SUGGEST_QUIET_DAYS * DAY)


def render_camera_item(item, override):
    cameras_act = u("/cameras/act")
    counts = item["counts"]
    tags = []
    if item["suggest_hide"]:
        tags.append('<span class="tag warn">дозрело до решения</span>')
    if item["disputed"]:
        tags.append('<span class="tag bad">спорное</span>')
    if override:
        tags.append(f'<span class="tag ok">уже решено: {esc(override["op"])}</span>')

    camera_id = item["camera_id"]
    lat, lon = camera_point(camera_id)
    reported = ""
    if item["points"]:
        mid_lat = sum(p[0] for p in item["points"]) / len(item["points"])
        mid_lon = sum(p[1] for p in item["points"]) / len(item["points"])
        distance = ""
        if lat is not None:
            metres = haversine(lat, lon, mid_lat, mid_lon)
            distance = f" · {metres:.0f} м от камеры"
        reported = (f'<div class="muted">Где стояли телефоны: '
                    f'{osm_link(mid_lat, mid_lon, "центр отметок")}{esc(distance)}</div>')

    return f"""<div class="card">
  <div class="row"><b>{esc(camera_title(camera_id))}</b> {' '.join(tags)}</div>
  <div class="muted">id {camera_id} · {osm_link(lat, lon)} ·
    база v{esc(', v'.join(str(v) for v in sorted(item['db_versions'])) or '?')}</div>
  <div class="row" style="margin-top:6px">
    <span class="tag bad">нет: {counts['gone']} ({len(item['gone_ips'])} адр.)</span>
    <span class="tag">не там: {counts['wrong_location']} ({len(item['wrong_ips'])} адр.)</span>
    <span class="tag ok">на месте: {counts['still_here']} ({len(item['here_ips'])} адр.)</span>
    <span class="muted">первый {esc(ago(item['oldest']))}, последний {esc(ago(item['newest']))}</span>
  </div>
  {reported}
  <form method="post" action="{cameras_act}">
    <input type="hidden" name="camera_id" value="{camera_id}">
    <button class="danger" name="action" value="hide"
      data-confirm="Скрыть камеру у всех пользователей? Она перестанет предупреждать."
      >Скрыть</button>
    <button name="action" value="reject">Не подтверждаю</button>
    <button name="action" value="snooze">Отложить на 30 дн</button>
    <button name="action" value="resolve">Разобрано</button>
  </form>
  <form method="post" action="{cameras_act}" style="margin-top:6px">
    <input type="hidden" name="camera_id" value="{camera_id}">
    <input name="lat" placeholder="широта" size="10" inputmode="decimal">
    <input name="lon" placeholder="долгота" size="10" inputmode="decimal">
    <button name="action" value="move">Подвинуть</button>
  </form>
</div>"""


def editor_link(camera_id, lat, lon, primary=False):
    """«Подвинуть на карте» — в конструкторе, где камеру тянут ручкой."""
    if lat is None:
        return ""
    href = u("/editor") + f"#{lat:.5f},{lon:.5f},18.5,c{camera_id}"
    return f'<a class="btn{" primary" if primary else ""}" href="{esc(href)}">Подвинуть на карте</a>'


def camera_card(camera_id, tags, extra, actions):
    return (f'<div class="card pick" data-id="{camera_id}"><div class="head">'
            f'<b>{esc(camera_title(camera_id))}</b></div>'
            f'<div class="row" style="margin-top:4px"><span class="muted">#{camera_id}</span> {tags}</div>'
            f'{extra}<div class="acts">{"".join(a for a in actions if a)}</div></div>')


REFINE_PAGE = 40


def unclear_cameras(conn, with_radars=False):
    """Камеры базы без «что фиксирует». Первыми — «Стационар камера»: радару
    вид известен по названию, а камера может снимать что угодно (1 345 штук).
    with_radars добавляет и радары — отдельной кнопкой, чтобы очередь не тонула."""
    edits = pending_camera_edits(conn)
    hidden = {row["camera_id"] for row in conn.execute("SELECT camera_id FROM overrides WHERE op = 'hide'")}
    out = []
    for camera_id, camera in cameras().items():
        if camera.get("checks") or camera_id in hidden:
            continue
        if edits.get(camera_id, {}).get("checks"):
            continue
        if camera.get("type") == "Стационар камера" or with_radars:
            out.append(camera_id)
    return out


def lens_unknown_cameras(conn):
    """Камеры базы «снимает обе стороны» без направления объектива — их сектор
    нечем нарисовать (очередь «Уточнить объектив»)."""
    edits = pending_camera_edits(conn)
    hidden = {row["camera_id"] for row in conn.execute("SELECT camera_id FROM overrides WHERE op = 'hide'")}
    out = []
    for camera_id, camera in cameras().items():
        if camera_id in hidden or effective_covers(camera) != "both" or lens_dir(camera) is not None:
            continue
        edit = edits.get(camera_id)
        if edit and edit.get("dir") is not None:
            continue
        out.append(camera_id)
    return out


def refine_queue(conn, tab, query):
    """Очереди «Тип не уточнён» и «Уточнить объектив» → (html, точки для карты, число).

    По областям, внутри — по районам; в одной странице 40 камер."""
    with_radars = tab == "unclear" and query.get("radars", ["0"])[0] == "1"
    ids = lens_unknown_cameras(conn) if tab == "lens" else unclear_cameras(conn, with_radars)
    by_region = {}
    for camera_id in ids:
        by_region.setdefault(cameras()[camera_id].get("region") or "Без области", []).append(camera_id)
    total = len(ids)
    if not by_region:
        return '<div class="empty">Всё уточнено</div>', [], 0
    ranked = sorted(by_region, key=lambda r: (-len(by_region[r]), r))
    chosen = query.get("region", [ranked[0]])[0]
    if chosen not in by_region:
        chosen = ranked[0]
    try:
        page = max(0, int(query.get("page", ["0"])[0]))
    except ValueError:
        page = 0
    base = f"/cameras?tab={tab}" + ("&radars=1" if with_radars else "")
    chips = "".join(
        f'<a class="chip{" on" if r == chosen else ""}" href="{esc(u(base + "&region=" + urllib.parse.quote(r)))}">'
        f'{esc(r)} · {len(by_region[r])}</a>' for r in ranked)
    group = sorted(by_region[chosen], key=lambda i: ((cameras()[i].get("city") or ""), i))
    shown = group[page * REFINE_PAGE:(page + 1) * REFINE_PAGE]
    intro = {"unclear": ("Камеры, у которых не сказано, что именно они фиксируют: скорость, красный, автобусную полосу, "
                         "остановку. Откройте камеру на карте и отметьте — приложение перестанет говорить про скорость "
                         "там, где её нет."),
             "lens": ("Камеры «снимает обе стороны», у которых не отмечено, куда смотрит объектив. "
                      "Поверните сектор на карте — это ничего не меняет для водителей, но сектор перестаёт быть "
                      "догадкой.")}[tab]
    head = f'<div class="muted" style="margin-bottom:10px">{esc(intro)}</div><div class="chips">{chips}</div>'
    if tab == "unclear":
        extra = ("" if with_radars else
                 f'<div class="muted" style="margin:6px 0"><a href="{esc(u(base + "&radars=1"))}">показать и радары без вида · '
                 f'{len(unclear_cameras(conn, True)) - len(unclear_cameras(conn))}</a></div>')
        head += extra
    cards, items, last_city = [], [], None
    for camera_id in shown:
        camera = cameras()[camera_id]
        city = camera.get("city") or "без района"
        if city != last_city:
            cards.append(f'<div class="groupcap">{esc(city)}</div>')
            last_city = city
        lat, lon = camera_point(camera_id)
        items.append({"id": camera_id, "lat": lat, "lon": lon, "tone": "warn"})
        kind = CAMERA_TYPE_CODES.get(camera.get("type") or "", "c")
        tag = f'<span class="tag warn">{esc(KIND_WORDS.get(kind, ""))}</span>'
        cards.append(camera_card(camera_id, tag, "", ['<button class="primary" data-act="refine">Уточнить</button>',
                                                       editor_link(camera_id, lat, lon)]))
    pager = []
    if page > 0:
        pager.append(f'<a class="btn" href="{esc(u(base + "&region=" + urllib.parse.quote(chosen) + f"&page={page - 1}"))}">← назад</a>')
    if (page + 1) * REFINE_PAGE < len(group):
        pager.append(f'<a class="btn" href="{esc(u(base + "&region=" + urllib.parse.quote(chosen) + f"&page={page + 1}"))}">дальше →</a>')
    pager_html = f'<div class="acts" style="margin-top:10px">{"".join(pager)}</div>' if pager else ""
    return head + "".join(cards) + pager_html, items, total


KIND_WORDS = {"r": "радар", "c": "камера", "i": "радар + камера", "t": "тренога"}


def complaint_card(item, override, lat, lon):
    """Жалоба: одно главное действие по сути сигнала, остальное — «Ещё»."""
    counts = item["counts"]
    camera_id = item["camera_id"]
    tags = []
    if item["suggest_hide"]:
        tags.append('<span class="tag bad">дозрело: скрыть?</span>')
    if item["disputed"]:
        tags.append('<span class="tag warn">спорное</span>')
    if override:
        tags.append('<span class="tag ok">решение уже принято</span>')
    facts = []
    if counts["gone"]:
        facts.append(f'«камеры нет» — {counts["gone"]} ({len(item["gone_ips"])} адр.)')
    if counts["wrong_location"]:
        facts.append(f'«стоит не там» — {counts["wrong_location"]}')
    if counts["still_here"]:
        facts.append(f'«на месте» — {counts["still_here"]}')
    where = ""
    if item["points"] and lat is not None:
        mid_lat = sum(p[0] for p in item["points"]) / len(item["points"])
        mid_lon = sum(p[1] for p in item["points"]) / len(item["points"])
        where = f" · телефоны в {haversine(lat, lon, mid_lat, mid_lon):.0f} м"
    extra = (f'<div class="muted" style="margin-top:4px">{esc(" · ".join(facts))}</div>'
             f'<div class="muted">первая {esc(ago(item["oldest"]))}{esc(where)}</div>')
    hide = ('<button class="danger" data-act="hide" data-confirm="Скрыть камеру у всех водителей? '
            'Она перестанет предупреждать.">Скрыть камеру</button>')
    if item["suggest_hide"]:
        main_actions = [hide, '<button data-act="reject">Камера на месте</button>']
        more = ['<button data-act="snooze">Отложить на 30 дней</button>',
                '<button data-act="resolve">Разобрано</button>']
    elif counts["wrong_location"]:
        main_actions = [editor_link(camera_id, lat, lon, primary=True),
                        '<button data-act="reject">Стоит верно</button>']
        more = ['<button data-act="snooze">Отложить на 30 дней</button>', hide]
    else:
        main_actions = ['<button class="primary" data-act="resolve">Разобрано</button>',
                        '<button data-act="reject">Не подтверждаю</button>']
        more = ['<button data-act="snooze">Отложить на 30 дней</button>',
                editor_link(camera_id, lat, lon), hide]
    actions = main_actions + [f'<details class="more"><summary>Ещё</summary><div>{"".join(m for m in more if m)}</div></details>']
    return camera_card(camera_id, " ".join(tags), extra, actions)


# Слова адреса, которые ничего не говорят об улице: тип улицы, район, «возле».
ADDRESS_NOISE = {"ko'chasi", "kochasi", "ko'cha", "shoh", "ko'chalari", "kochalari", "ulitsa", "ulica",
                 "prospekti", "prospekt", "shossesi", "yo'li", "yoli", "tumani", "shahri", "mfy", "oldi",
                 "oldida", "kesishmasi", "kesishgan", "chorrahasi", "chorraha", "stacionar", "kamera",
                 "radar", "massivi", "mavzesi", "ko‘chasi", "yo‘li", "halqa", "ko'prigi"}
# Улица с тем же именем — дальше этого уже не «та же точка», а другая камера.
SNAP_SUGGEST_METERS = 300.0
# Без совпадения по имени — только совсем рядом: иначе сядет на параллельную.
SNAP_NEAREST_METERS = 60.0


def address_words(text):
    """Значимые слова адреса или имени улицы — основами: «Shaxrisabz» в реестре
    и «Shahrisabz» в OSM одна улица, разница только в латинице (x/h, o'/o)."""
    clean = (str(text or "").lower().replace("ʻ", "'").replace("’", "'").replace("‘", "'")
             .replace("`", "'").replace("ʼ", "'"))
    out = set()
    for word in re.findall(r"[a-zа-яёўқғҳ']+", clean):
        if word in ADDRESS_NOISE or len(word.strip("'")) < 4:
            continue
        stem = word.replace("'", "").replace("x", "h").replace("q", "k")
        out.add(stem[:5])
    return out


def camera_snap_suggestion(camera_id):
    """Куда посадить подозрительную камеру: на ось своей улицы.

    Тот же принцип, что у snap_cameras.py: сначала дорога С ТЕМ ЖЕ ИМЕНЕМ, что в
    адресе камеры (иначе камера уедет на параллельный дублёр), в пределах 300 м;
    имени нет — ближайшая проезжая часть, но не дальше 60 м. Решает человек:
    панель только предлагает точку и показывает её на карте."""
    camera = cameras().get(camera_id)
    if not camera:
        return None
    lat, lon = float(camera["lat"]), float(camera["lon"])
    span = 0.004
    roads = [road for road in map_edits.load_roads(edits_tiles_dir(), lat - span, lon - span,
                                                   lat + span, lon + span)
             if road.get("cls", 9) <= 6]
    words = address_words(camera.get("location"))
    best = None
    for item in map_edits.candidates((lon, lat), roads, SNAP_SUGGEST_METERS):
        name = item["road"].get("name") or ""
        if words and words & address_words(name):
            best = (item, True)
            break
    if best is None:
        near = map_edits.candidates((lon, lat), roads, SNAP_NEAREST_METERS)
        if near:
            best = (near[0], False)
    if best is None:
        return None
    item, by_name = best
    return {"id": camera_id, "point": [round(item["point"][0], 6), round(item["point"][1], 6)],
            "from": [lon, lat], "meters": round(item["distance"]),
            "name": item["road"].get("name") or "", "cls": item["road"].get("cls"),
            "byName": by_name}


# Учётки не людей (помощник по работе с картой): вторым модератором они не
# считаются — подтверждать опасное за человека должен человек.
SERVICE_ACCOUNTS = {"claude"}


# Предпросмотр квартала: правки, собранные в настоящие тайлы до воскресенья.
# Сборка идёт на этом же сервере по вырезке входов (preview_build), одна за раз.
WORK_DIR = os.environ.get("RADARMAP_WORK", "/opt/radarmap/work")
# Набор лимитов, который сейчас у водителей (v2 — с классом дороги).
LIMITS_PATH = os.environ.get("RADARMAP_LIMITS_FILE", os.path.join(os.path.dirname(CAMERAS_PATH),
                                                                  "speed_limits_v2.json"))
PREVIEWS_DIR = os.environ.get("RADARMAP_PREVIEWS", os.path.join(WORK_DIR, "preview"))
_PREVIEW = {"jobs": None}


# Сборщик на ноутбуке владельца: одна строка — команда ssh до него (ключ на
# ноутбуке ограничен preview_remote.py). Нет файла — участки собирает VPS.
PREVIEW_REMOTE_CONF = os.environ.get("RADARMAP_PREVIEW_REMOTE_CONF", "/opt/radarmap/preview_remote.conf")


def preview_remote_builder():
    import preview_build
    import shlex
    try:
        with open(PREVIEW_REMOTE_CONF, encoding="utf-8") as handle:
            line = handle.read().strip()
    except OSError:
        return None
    return preview_build.RemoteBuilder(shlex.split(line)) if line else None


def preview_jobs():
    """Менеджер сборок предпросмотра — один на процесс панели."""
    if _PREVIEW["jobs"] is None:
        import preview_build
        import shutil
        # Под systemd панель ограничена 256 МБ, а сборка куска берёт до 250:
        # сборку уводим в свой scope со своим потолком, чтобы она не уронила
        # панель. Вне systemd (разработка на маке) запускаем как есть.
        wrap = None
        if os.environ.get("INVOCATION_ID") and shutil.which("systemd-run"):
            wrap = ["systemd-run", "--scope", "--quiet", "--collect", "-p", "MemoryMax=800M"]
        _PREVIEW["jobs"] = preview_build.PreviewJobs(PREVIEWS_DIR, wrap=wrap, remote=preview_remote_builder())
    return _PREVIEW["jobs"]


# Сколько несохранённых шагов редактор может прислать в один предпросмотр.
PREVIEW_MAX_DRAFTS = 200


def preview_busy():
    import preview_build
    return preview_build.PreviewBusy


def preview_items(saved, drafts, hidden):
    """Правки для сборки предпросмотра → (items, [{index, error}]).

    `saved` — снимок принятых (export_edits). `drafts` — несохранённые шаги
    редактора: те же поля, что у /api/edit, и та же проверка свойств; в базу
    они не пишутся. Шаг с `id` заменяет сохранённую правку, `hidden` — id
    правок, которые черновик снимает. Маршрутные и лимиты в тайл не идут,
    как и в export_accepted.
    """
    hidden_ids = {value for value in (hidden or []) if isinstance(value, int)}
    out, skipped, replaced = [], [], set()
    drafts = drafts if isinstance(drafts, list) else []
    for index, draft in enumerate(drafts[:PREVIEW_MAX_DRAFTS]):
        if not isinstance(draft, dict):
            skipped.append({"index": index, "error": "не правка"})
            continue
        kind, geom, props = draft.get("kind"), draft.get("geom"), draft.get("props") or {}
        if kind not in map_edits.KINDS or not isinstance(geom, list) or not isinstance(props, dict):
            skipped.append({"index": index, "error": "неизвестный вид или нет геометрии"})
            continue
        if kind in map_edits.ROUTE_KINDS | map_edits.LIMIT_KINDS:
            continue
        problem = map_edits.new_props_problem(kind, props, geom)
        if not problem and kind == "area" and props.get("area") == map_edits.AREA_JUNCTION:
            problem = map_edits.ring_problem(geom)
        if problem:
            skipped.append({"index": index, "error": problem})
            continue
        edit_id = draft.get("id")
        if isinstance(edit_id, int) and edit_id > 0:
            replaced.add(edit_id)
        else:
            edit_id = -(index + 1)
        out.append({"id": edit_id, "kind": kind, "geom": geom, "props": props,
                    "version": draft.get("version") if isinstance(draft.get("version"), int) else 0,
                    "status": map_edits.ACCEPTED})
    kept = [item for item in saved if item["id"] not in hidden_ids | replaced]
    return kept + out, skipped


# --- Стрелки полос по ответам модератора (lane_ml) ---------------------------

LANE_QUEUE_PATH = os.environ.get("RADARMAP_LANE_QUEUE", os.path.join(WORK_DIR, "lane_queue.json"))
_LANE_QUEUE = {"mtime": None, "data": {"labels": [], "queue": []}}
_LANE_MODEL = {"key": None, "model": None, "answers": 0}
# Подход считается разобранным, если ответ или правка полос есть ближе этого.
LANE_DONE_METERS = 30.0


def lane_queue_data():
    try:
        mtime = os.path.getmtime(LANE_QUEUE_PATH)
    except OSError:
        return _LANE_QUEUE["data"]
    if _LANE_QUEUE["mtime"] != mtime:
        try:
            with open(LANE_QUEUE_PATH, encoding="utf-8") as handle:
                _LANE_QUEUE["data"] = json.load(handle)
            _LANE_QUEUE["mtime"] = mtime
        except (OSError, ValueError) as error:
            print(f"lane_queue.json не прочитан: {error}", file=sys.stderr)
    return _LANE_QUEUE["data"]


def lane_model(conn):
    """Модель на примерах OSM и ответах модераторов; переобучается при новом ответе."""
    data = lane_queue_data()
    count = conn.execute("SELECT COUNT(*) FROM lane_answers").fetchone()[0]
    key = (_LANE_QUEUE["mtime"], count)
    if _LANE_MODEL["key"] != key:
        examples = [(row, row["label"]) for row in data.get("labels") or [] if row.get("label")]
        for row in conn.execute("SELECT item, lanes FROM lane_answers"):
            try:
                examples.append((json.loads(row["item"]), json.loads(row["lanes"])))
            except ValueError:
                continue
        _LANE_MODEL.update(key=key, model=lane_ml.LaneModel().fit(examples), answers=count)
    return _LANE_MODEL["model"]


def lane_model_info(conn):
    model = lane_model(conn)
    return {"examples": model.examples, "answers": _LANE_MODEL["answers"]}


def lane_answers_problem(item, answers):
    if not isinstance(item, dict) or not isinstance(answers, dict):
        return "нужны подход и ответы"
    try:
        n = int(answers.get("n"))
        left, right = int(answers.get("left") or 0), int(answers.get("right") or 0)
        float(item["at"][0]), float(item["at"][1])
    except (TypeError, ValueError, KeyError, IndexError):
        return "ответы — числа, у подхода — точка"
    moves = answers.get("moves") or ""
    if not 1 <= n <= 8 or not moves or set(moves) - set(lane_ml.MOVES):
        return "полос от 1 до 8 и хотя бы одно направление"
    if not (0 <= left <= n and 0 <= right <= n):
        return "полос налево и направо — не больше всех полос"
    return None


def lane_queue_in(conn, box, limit=40):
    """Подходы очереди в рамке без ответа и без правки полос рядом."""
    south, west, north, east = box
    rows = [row for row in lane_queue_data().get("queue") or []
            if south <= row["at"][1] <= north and west <= row["at"][0] <= east]
    if not rows:
        return []
    answered = [(r["lon"], r["lat"]) for r in conn.execute(
        "SELECT lon, lat FROM lane_answers WHERE lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?",
        (south - 0.001, north + 0.001, west - 0.001, east + 0.001))]
    edited = [map_edits.edit_point(e) for e in map_edits.in_bbox(conn, south - 0.001, west - 0.001,
                                                                  north + 0.001, east + 0.001)
              if e["kind"] in ("lane_layout", "turn_lanes") and e["status"] != map_edits.WITHDRAWN]
    model = lane_model(conn)
    out = []
    for row in rows:
        spot = tuple(row["at"])
        if any(map_edits.meters_between(spot, p) <= LANE_DONE_METERS for p in answered + edited if p):
            continue
        answers = lane_ml.default_answers(row)
        lanes, sure = model.predict(row, answers)
        out.append(dict(row, answers=answers, layout=lanes, sure=sure))
        if len(out) >= limit:
            break
    return out


def release_tile_path(z, x, y):
    """Тайл текущего выпуска — для клеток вне собранного квартала."""
    version = tile_release()
    if version is None:
        return None
    path = os.path.join(WEBROOT, "v", str(version), "mvt", str(z), str(x), f"{y}.mvt")
    return path if os.path.isfile(path) else None


# Лимит под вопросом: поток устойчиво едет намного быстрее знака. Не
# «водители нарушают» — на это пробки не отвечают, — а «знак в данных, скорее
# всего, не тот»: так выглядит снятое ограничение или лимит соседнего участка.
LIMIT_DOUBT_EXCESS = 25      # км/ч сверх знака
LIMIT_DOUBT_PIECES = 6       # независимых кусков треков на участке, не меньше


def limit_doubts(box, limit=30):
    """Участки в рамке, где свободная скорость потока выше знака на 25+ км/ч.

    Свободная скорость — 85-й процентиль средних по часам недели (час с
    пробкой её не занижает). Только участки, подтверждённые 6+ независимыми
    кусками треков: два проезда — не статистика."""
    import limits_lookup
    path = TRAFFIC_DB_PATH
    if not os.path.exists(path):
        return []
    try:
        segments = limits_lookup.load_segments(LIMITS_PATH)
    except (OSError, ValueError):
        return []
    south, west, north, east = box
    try:
        tconn = sqlite3.connect(f"file:{path}?mode=ro", uri=True, timeout=5)
        nodes = {row[0]: (row[2], row[1]) for row in tconn.execute(
            "SELECT id, lat, lon FROM traffic_nodes WHERE lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?",
            (south, north, west, east))}
        if not nodes:
            return []
        hours = {}
        for u, v, n, total, pieces in tconn.execute(
                "SELECT u, v, n, sum_kmh, pieces FROM traffic_profile WHERE n >= 2"):
            if u in nodes and v in nodes and n:
                hours.setdefault((u, v), []).append((total / n, pieces or 0))
        tconn.close()
    except sqlite3.Error:
        return []
    out = []
    for (u, v), means in hours.items():
        if sum(p for _m, p in means) < LIMIT_DOUBT_PIECES:
            continue
        speeds = sorted(m for m, _p in means)
        free = speeds[min(len(speeds) - 1, int(0.85 * len(speeds)))]
        a, b = nodes[u], nodes[v]
        middle = ((a[0] + b[0]) / 2, (a[1] + b[1]) / 2)
        k = math.cos(math.radians(middle[1]))
        bearing = (math.degrees(math.atan2((b[0] - a[0]) * k, b[1] - a[1])) + 360) % 360
        found = limits_lookup.limit_at(segments, middle[0], middle[1], bearing)
        if not found or not found[0]:
            continue
        if free >= found[0] + LIMIT_DOUBT_EXCESS:
            out.append({"point": [round(middle[0], 6), round(middle[1], 6)], "limit": found[0],
                        "observed": round(free), "bearing": round(bearing)})
    out.sort(key=lambda item: item["limit"] - item["observed"])
    # Соседние ребра одного участка — одной строкой.
    kept = []
    for item in out:
        if all(map_edits.meters_between(item["point"], other["point"]) > 150 for other in kept):
            kept.append(item)
        if len(kept) >= limit:
            break
    return kept


def two_hands():
    """Правило двух рук действует, когда в панели больше одного человека: один
    — некому подтверждать, и правило выродилось бы в «никто не может скрыть»."""
    people = [name for name in admin_auth.accounts() if name not in SERVICE_ACCOUNTS]
    return len(people) >= 2


def request_approval(conn, kind, target, author, note=""):
    """Заявка на опасное действие. Повтор той же заявки не плодит дублей."""
    row = conn.execute("SELECT id FROM approvals WHERE kind = ? AND target = ? AND decision IS NULL",
                       (kind, str(target))).fetchone()
    if row:
        return row["id"]
    cursor = conn.execute("INSERT INTO approvals(kind, target, note, author, created) VALUES(?,?,?,?,?)",
                          (kind, str(target), note, author, time.time()))
    log_action(conn, int(target) if kind == "camera_hide" else None, "approval_request",
               f"{APPROVAL_NAMES.get(kind, kind)} {target}", who=author)
    return cursor.lastrowid


APPROVAL_NAMES = {"camera_hide": "скрыть камеру", "edit_accept": "убрать дорогу"}


def hide_camera_now(conn, camera_id, who):
    conn.execute("INSERT OR REPLACE INTO overrides"
                 "(camera_id, op, lat, lon, type, note, decided_at, published_at) "
                 "VALUES(?,'hide',NULL,NULL,NULL,'',?,NULL)", (camera_id, time.time()))
    log_action(conn, camera_id, "hide", who=who)


def approvals_page(conn, who):
    rows = conn.execute("SELECT * FROM approvals WHERE decision IS NULL ORDER BY created").fetchall()
    done = conn.execute("SELECT * FROM approvals WHERE decision IS NOT NULL "
                        "ORDER BY decided_at DESC LIMIT 15").fetchall()
    act = esc(u("/approvals/act"))
    cards = []
    for row in rows:
        if row["kind"] == "camera_hide":
            camera_id = int(row["target"])
            lat, lon = camera_point(camera_id)
            what = f"Скрыть камеру #{camera_id}: {esc(camera_title(camera_id))}"
            link = editor_link(camera_id, lat, lon) if lat is not None else ""
        else:
            edit = map_edits.by_id(conn, int(row["target"]))
            point = ((edit or {}).get("draw") or {}).get("point")
            what = f"Убрать дорогу · правка #{row['target']}"
            link = (f'<a class="btn" href="{esc(u("/editor"))}#{point[1]:.5f},{point[0]:.5f},18">На карте</a>'
                    if point else "")
        own = row["author"] == who
        buttons = ('<span class="muted">Подтвердить может только другой модератор.</span>' if own else
                   f'<button class="primary" name="decision" value="approve">Подтвердить</button>')
        cards.append(f'<div class="card"><div class="row"><b>{what}</b></div>'
                     f'<div class="muted">предложил {esc(row["author"] or "—")} · {esc(ago(row["created"]))}'
                     f'{(" · " + esc(row["note"])) if row["note"] else ""}</div>'
                     f'<form method="post" action="{act}" class="acts" style="display:flex;gap:6px;margin-top:8px">'
                     f'<input type="hidden" name="id" value="{row["id"]}">{buttons}'
                     f'<button class="ghost" name="decision" value="reject">Отклонить</button>{link}</form></div>')
    history = "".join(
        f'<div class="muted">{esc(APPROVAL_NAMES.get(r["kind"], r["kind"]))} {esc(r["target"])} — '
        f'{"подтверждено" if r["decision"] == "approve" else "отклонено"} ({esc(r["decided_by"] or "")}, '
        f'{esc(ago(r["decided_at"]))})</div>' for r in done)
    intro = ('<div class="muted" style="margin-bottom:10px">Опасное — скрыть камеру и убрать дорогу — '
             'один модератор предлагает, другой подтверждает. '
             + ("Правило включено: в панели несколько человек." if two_hands() else
                "Сейчас в панели один человек, и такие действия применяются сразу.") + '</div>')
    body = (f"<h1>На подтверждение · {len(rows)}</h1>{intro}"
            + ("".join(cards) or '<div class="empty">Ничего не ждёт</div>')
            + (f"<h2>Недавние решения</h2>{history}" if history else ""))
    return page("/approvals", "На подтверждение", body)


def suspect_cameras(overrides):
    """Камеры, чьи данные вызывают сомнение, — бывшая очередь «Карты
    положения»: снап на не-проезжей части, затем без куска дороги."""
    out = []
    for camera_id, camera in cameras().items():
        if camera_id in overrides:
            continue
        cls = camera.get("cls") or ""
        # Съезд (*_link) — проезжая часть: камера на съезде с моста законна.
        if cls and cls not in VEHICLE_ROAD_CLASSES and not cls.endswith("_link"):
            out.append((0, camera_id, f"снап на «{cls}» — не проезжая часть"))
        elif not camera.get("road"):
            out.append((1, camera_id, "нет куска дороги"))
    out.sort()
    return [(camera_id, why) for _rank, camera_id, why in out]


def haversine(lat1, lon1, lat2, lon2):
    import math
    r = 6371000.0
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp, dl = math.radians(lat2 - lat1), math.radians(lon2 - lon1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * r * math.asin(math.sqrt(a))


# --------------------------------------------------------------------------
# Правки: экспорт для публикации
# --------------------------------------------------------------------------

def export_overrides(version):
    """Снимок ДЕЙСТВУЮЩИХ правок — именно снимок, а не приращение: приложение
    читает состояние целиком, и «отменить» значит опубликовать файл без строки."""
    conn = db()
    rows = conn.execute(
        "SELECT camera_id, op, lat, lon, type FROM overrides ORDER BY camera_id").fetchall()
    conn.close()
    items = []
    for row in rows:
        item = {"id": row["camera_id"], "op": row["op"]}
        if row["op"] == "move":
            item["lat"], item["lon"] = row["lat"], row["lon"]
        elif row["op"] == "retype":
            item["type"] = row["type"]
        items.append(item)
    return {"version": version, "updatedAt": time.strftime("%Y-%m-%d"), "items": items}


def published_search_ids(conn):
    """[(id, версия)] правок, которые лежат в опубликованной заплатке поиска."""
    version = meta_get(conn, "search_patch_published")
    if not version:
        return []
    return _json_or(meta_get(conn, f"search_patch_ids:{int(version)}"), [])


def search_patch_published_version(conn):
    try:
        return int(meta_get(conn, "search_patch_published") or 0)
    except ValueError:
        return 0


def export_search_patch(version):
    """Заплатка поиска для подписи на маке: принятые правки адресов, мест и
    названий улиц, ещё не вошедшие в опубликованную карту. Состав запоминается
    под номером версии — по нему «Выкатка» узнает, что уже опубликовано."""
    conn = db()
    try:
        map_edits.ensure_tables(conn)
        conn.execute("CREATE TABLE IF NOT EXISTS release_meta(key TEXT PRIMARY KEY, value TEXT)")
        payload = map_edits.search_patch_payload(conn, version)
        problem = map_edits.search_patch_problem(payload, expect_version=version)
        if problem:
            raise ValueError(problem)
        meta_set(conn, f"search_patch_ids:{int(version)}", json.dumps(map_edits.search_patch_ids(conn)))
        conn.commit()
    finally:
        conn.close()
    return payload


def search_patch_known_version(conn):
    """Наибольшая версия заплатки, которую панель когда-либо выпускала или
    публиковала: версия не переиспользуется, телефон держит индекс по ней."""
    top = search_patch_published_version(conn)
    for row in conn.execute("SELECT key FROM release_meta WHERE key LIKE 'search_patch_ids:%'"):
        try:
            top = max(top, int(row[0].split(":", 1)[1]))
        except ValueError:
            continue
    return top


def mark_search_patch(version, like=None, empty=False):
    """Заплатка версии N лежит на сервере (после публикации или отката).
    like — версия, чей состав она повторяет (откат: прежнее содержимое под
    новой версией)."""
    conn = db()
    try:
        conn.execute("CREATE TABLE IF NOT EXISTS release_meta(key TEXT PRIMARY KEY, value TEXT)")
        if empty:
            meta_set(conn, f"search_patch_ids:{int(version)}", "[]")
        elif like is not None:
            ids = meta_get(conn, f"search_patch_ids:{int(like)}")
            if ids is None:
                raise ValueError(f"состав заплатки v{int(like)} неизвестен")
            meta_set(conn, f"search_patch_ids:{int(version)}", ids)
        if meta_get(conn, f"search_patch_ids:{int(version)}") is None:
            raise ValueError(f"состав заплатки v{int(version)} неизвестен")
        meta_set(conn, "search_patch_published", int(version))
        for stale in range(int(version) - 20):
            conn.execute("DELETE FROM release_meta WHERE key = ?", (f"search_patch_ids:{stale}",))
        log_action(conn, None, "publish", f"заплатка поиска v{int(version)}", who="публикация")
        conn.commit()
    finally:
        conn.close()
    return int(version)


def export_edits():
    """Снимок правок конструктора для запекания в тайлы.

    Тот же приём, что у камер: снимок состояния, а не приращение. Сборка
    накладывает его целиком, и «отменить правку» значит собрать тайлы без этой
    строки — отдельного механизма отмены не нужно.
    """
    conn = db()
    try:
        map_edits.ensure_tables(conn)
        items = map_edits.export_accepted(conn)
    finally:
        conn.close()
    return {"version": 1, "updatedAt": time.strftime("%Y-%m-%d"), "items": items}


def sweep_edits(tiles_dir):
    """Прогнать правки по свежесобранной сети → строка отчёта.

    Зовётся сборкой сразу после кандидата и ДО публикации: если правка
    потеряла опору, узнать об этом надо раньше, чем тайл уедет на телефоны.
    Двигает только то, на что автоматика имеет право; снятие с публикации
    остаётся решением человека и ждёт его на странице «Что изменилось».
    """
    if not os.path.isdir(tiles_dir or ""):
        return "правки не сверялись: тайлов по указанному пути нет"
    conn = db()
    try:
        map_edits.ensure_tables(conn)
        # Вокруг каждой правки, а не по всей земле: сборка запускается на той
        # же машине, где живёт панель, и «дай все дороги» съедало бы её память
        # ровно тогда, когда она нужна сборке.
        decisions = osm_queue.sweep(conn, tiles_dir=tiles_dir)
        moved, queued = osm_queue.apply_sweep(conn, decisions)
        counts = osm_queue.summary(decisions)
        # Правка, которую сверка сдвинула или потеряла, лежит на проверенном
        # участке — значит, участок уже не тот, что смотрели.
        reset = 0
        for decision in decisions:
            # Молчаливая пересадка на метр-другой участок не сбрасывает: сброс
            # нужен там, где OSM изменился настолько, что человеку надо глянуть.
            if decision["verdict"] in (osm_queue.CHECK, osm_queue.LOST, osm_queue.CAUGHT_UP):
                spot = decision.get("point") or map_edits.edit_point(decision["edit"])
                if spot:
                    reset += map_edits.mark_changed_near(
                        conn, spot, "сверка с OSM сдвинула правку на участке")
        log_action(conn, None, "osm-sweep",
                   f"подвинуто {moved}, в очередь {queued}, участков к перепроверке {reset}")
        conn.commit()
    finally:
        conn.close()
    return (f"правок сверено {len(decisions)}: на месте "
            f"{counts.get(osm_queue.KEEP, 0)}, подвинуто {moved}, "
            f"в очередь {queued}")


def mark_published(version):
    conn = db()
    now = time.time()
    count = conn.execute("UPDATE overrides SET published_at = ? WHERE published_at IS NULL",
                         (now,)).rowcount
    # Отметку о публикации ставит НЕ человек в панели, а команда владельца
    # с его машины. Имени вошедшего здесь нет и быть не может.
    log_action(conn, None, "publish", f"версия {version}, новых правок {count}",
               who="публикация")
    conn.commit()
    conn.close()
    return count


# --------------------------------------------------------------------------
# HTTP
# --------------------------------------------------------------------------

# --------------------------------------------------------------------------
# Участки работы (этап 1 плана 14.12)
# --------------------------------------------------------------------------

SEG_PAD_LAT, SEG_PAD_LON = 0.012, 0.016
SEG_MIN_ZOOM_SPAN = 0.1       # кадр шире этого (в градусах) участки не считаем
SEG_LINES_LIMIT = 700


def segment_world(conn, box):
    """Участки вокруг рамки: дороги берём с запасом, чтобы цепочки у края не
    обрезались и ключи не зависели от того, что сейчас в кадре."""
    south, west, north, east = box
    wide = (south - SEG_PAD_LAT, west - SEG_PAD_LON, north + SEG_PAD_LAT, east + SEG_PAD_LON)
    roads = map_edits.load_roads(edits_tiles_dir(), *wide)
    return map_edits.build_segments(roads)


def segment_names(segment):
    """(район, город) участка по подписям карты."""
    places = map_edits.places_around(edits_tiles_dir(), segment["middle"])
    return map_edits.district_of(segment["middle"], places)


def yandex_geocode(text, box=None):
    """Геокодер Яндекса с сервера → (ответ панели, HTTP-код). Ключ остаётся в
    admin.conf и никуда не выводится: ни в ответ, ни в журнал.

    Ключ ОТДЕЛЬНЫЙ. Геокодер у Яндекса — своя услуга со своим ключом: тот, что
    рисует карту, на неё не годится и отвечает 403. Падаем на ключ карты только
    затем, чтобы владельцу, у которого оба ключа один, ничего не пришлось менять.
    Рамка карты сужает поиск: «Навои» есть не в одном городе, а модератор ищет ту
    улицу, над которой сейчас сидит."""
    config = admin_auth.read_config()
    key = config.get("yandex_geocoder_key") or config.get("yandex_key", "")
    if not key:
        return {"error": "в admin.conf нет ключа карты"}, 503
    url = ("https://geocode-maps.yandex.ru/1.x/?format=json&results=6"
           f"&apikey={urllib.parse.quote(key)}"
           f"&geocode={urllib.parse.quote(text)}")
    if box:
        south, west, north, east = box
        url += f"&bbox={west},{south}~{east},{north}&rspn=1"
    try:
        with urllib.request.urlopen(url, timeout=6) as answer:
            payload = json.loads(answer.read().decode())
    except urllib.error.HTTPError as error:
        print(f"геокодер: {error.code}", file=sys.stderr)
        if error.code in (401, 403):
            # Самая частая причина, и «поиск недоступен» её прячет. Владелец
            # должен узнать, ЧТО именно чинить, из панели, а не из логов.
            return {"error": "Геокодеру нужен свой ключ: заведите его в кабинете Яндекса и "
                             "положите в admin.conf строкой yandex_geocoder_key=…"}, 502
        return {"error": "поиск недоступен"}, 502
    except Exception as error:  # сеть, формат — наружу одинаково; адрес с ключом в журнал не пишем
        print(f"геокодер: {type(error).__name__}", file=sys.stderr)
        return {"error": "поиск недоступен"}, 502
    members = (payload.get("response", {}).get("GeoObjectCollection", {}).get("featureMember", []))
    places = []
    for member in members:
        obj = member.get("GeoObject") or {}
        parts = (obj.get("Point") or {}).get("pos", "").split()
        if len(parts) != 2:
            continue
        meta = (obj.get("metaDataProperty") or {}).get("GeocoderMetaData") or {}
        places.append({"title": meta.get("text") or obj.get("name") or text,
                       "lat": float(parts[1]), "lon": float(parts[0])})
    return {"places": places}, 200


def segment_limit_probe():
    try:
        import limits_lookup
        segments = limits_lookup.load_segments(LIMITS_PATH)
    except (OSError, ValueError, ImportError):
        return None

    def probe(point):
        found = limits_lookup.limit_at(segments, point[0], point[1])
        return found[0] if found else None
    return probe


def segment_hint_counts(conn, segment, box, edits):
    """{"open": N, "done": M}: подсказки по трекам у участка — ждут решения и
    уже разобраны (отказ, правка рядом). Нет подсказок — пункта в чек-листе нет."""
    south, west, north, east = box
    try:
        total = (map_edits.movement_hints(movements_path(), {}, (), box)
                 + map_edits.density_hints(density_hints_path(), {}, box))
        decided = map_edits.decided_hints(conn)
        now_open = (map_edits.movement_hints(movements_path(), decided, edits, box)
                    + map_edits.density_hints(density_hints_path(), decided, box, edits))
    except (OSError, ValueError):
        return None
    near_total = map_edits.hints_near_segment(segment, total)
    near_open = {item["key"] for item in map_edits.hints_near_segment(segment, now_open)}
    return {"open": len(near_open), "done": len(near_total) - len(near_open)}


def segment_detail(conn, segment, now, who, houses=True):
    """Участок целиком для карточки: состояние, чек-лист, дома нейросети.

    Дома считаются только при открытии карточки: файл кандидатов тяжёлый, а
    после «взять» и «здесь нет» их число не меняется."""
    pad = 0.0004
    south, west, north, east = segment["box"]
    box = (south - pad, west - pad, north + pad, east + pad)
    tiles = edits_tiles_dir()
    edits = map_edits.in_bbox(conn, *box)
    points = map_edits.load_points(tiles, *box)
    cams = [(c["lat"], c["lon"]) for c in cameras().values()
            if south - pad <= c["lat"] <= north + pad and west - pad <= c["lon"] <= east + pad]
    row = map_edits.segment_rows(conn, [segment["key"]]).get(segment["key"])
    view = map_edits.segment_state_view(segment, row, now)
    checks = map_edits._checks_of(row)
    items = map_edits.segment_checklist(segment, edits, points, cams, segment_limit_probe(), checks,
                                        hints=segment_hint_counts(conn, segment, box, edits))
    district, city = segment_names(segment)
    found = {"houses": map_edits.count_houses(segment, map_edits.load_candidates(tiles, *box))} if houses else {}
    return {**found, "key": segment["key"], "name": segment["name"], "cls": segment["cls"],
            "length": segment["length"], "point": list(segment["middle"]),
            "lines": [[[round(x, 6), round(y, 6)] for x, y in line] for line in segment["lines"]],
            "state": view["state"], "stateName": map_edits.SEG_NAMES[view["state"]],
            "who": view["who"], "takenAt": view["taken_at"], "reason": view["reason"],
            "doneBy": view["done_by"], "doneAt": view["done_at"], "mine": view["who"] == who,
            "items": items, "complete": map_edits.checks_complete(items),
            "district": district, "city": city}


def segment_from_request(conn, field, box_pad=0.002):
    """Участок по точке (и ключу, если он уже известен клиенту)."""
    try:
        lon, lat = float(field["lon"]), float(field["lat"])
    except (KeyError, TypeError, ValueError):
        return None, "нужна точка"
    segments = segment_world(conn, (lat - box_pad, lon - box_pad, lat + box_pad, lon + box_pad))
    wanted = str(field.get("key") or "")
    found = None
    if wanted:
        found = next((s for s in segments if s["key"] == wanted), None)
    if found is None:
        found = map_edits.segment_at(segments, (lon, lat))
    if found is None:
        return None, "здесь нет участка улицы"
    return found, ""


class Handler(BaseHTTPRequestHandler):
    server_version = "RadarMapAdmin/1.0"
    timeout = 15

    def log_message(self, fmt, *args):
        pass

    # HSTS — только когда nginx подтвердил TLS; без includeSubDomains: домен
    # soulmed.uz принадлежит другому проекту.
    HSTS = "max-age=31536000"

    def end_headers(self):
        # Панель не встраивается ни в чью страницу (кликджекинг: невидимая
        # рамка поверх «Скрыть камеру»). frame-ancestors — в каждой CSP ниже,
        # X-Frame-Options — для старых браузеров и ответов без CSP (303, 204).
        self.send_header("X-Frame-Options", "DENY")
        headers = getattr(self, "headers", None)   # нет до разбора запроса (400)
        if headers is not None and (headers.get("X-Forwarded-Proto") or "").lower() == "https":
            self.send_header("Strict-Transport-Security", self.HSTS)
        super().end_headers()

    # Обычная политика: панель серверная, скрипты ей не нужны ни свои, ни чужие.
    # Свои скрипты — только файлами ('self'): подтверждение «Скрыть» и фильтр
    # «Изменений» были встроенными, и эта же политика молча их отключала —
    # камера скрывалась одним кликом без вопроса (14.12). Встроенный код
    # по-прежнему запрещён: внедрить его через данные камеры нельзя.
    CSP_STRICT = ("default-src 'none'; script-src 'self'; style-src 'unsafe-inline'; "
                  "connect-src 'self'; form-action 'self'; frame-ancestors 'none'")
    # Послабление РОВНО для страницы переноса и ровно до доменов Яндекса.
    # Свой скрипт лежит файлом ('self'), поэтому 'unsafe-inline' для скриптов
    # не нужен — внедрить код через данные камеры нельзя.
    # Страница на MapLibre. Чужих источников тут нет вовсе: библиотека лежит
    # своим файлом, тайлы — свои, шрифтов и спутника пока нет.
    #
    # blob: обязателен и не является послаблением «на всякий случай»: MapLibre
    # поднимает свои воркеры из blob-URL, и без worker-src карта не рисует
    # ничего, молча. img-src blob: — по той же причине, там живут текстуры.
    # Спутник — ЕДИНСТВЕННЫЙ чужой источник на странице, и это неизбежно:
    # своих снимков у нас нет и не будет, съёмка города — отдельный бизнес.
    #
    # Спутник Яндекса под MapLibre брать НЕЛЬЗЯ — это их условия, а не наша
    # осторожность. Esri World Imagery правообладатель разрешил использовать
    # для обводки в OSM явно; именно её показывают iD и JOSM. Окончательное
    # решение по лицензии — за владельцем, здесь только техническая часть.
    #
    # Открыт ровно один хост и ровно для картинок: скрипты по-прежнему только
    # свои, потому что на этой странице лежит сессия модератора.
    SATELLITE = "https://server.arcgisonline.com"
    CSP_GL = ("default-src 'none'; form-action 'self'; frame-ancestors 'none'; "
              "script-src 'self'; worker-src blob:; child-src blob:; "
              "style-src 'self' 'unsafe-inline'; "
              "img-src 'self' data: blob:; "
              "connect-src 'self'; "
              "font-src 'self'")

    @classmethod
    def csp_gl(cls):
        """Политика конструктора. Тайлы с другого хоста — только при
        разработке (RADARMAP_TILES_BASE), и тогда этот хост добавляется явно."""
        origin = re.match(r"https?://[^/]+", tiles_base() or "")
        if not origin:
            return cls.CSP_GL
        return (cls.CSP_GL.replace("img-src 'self'", f"img-src 'self' {origin.group(0)}")
                .replace("connect-src 'self'", f"connect-src 'self' {origin.group(0)}"))
    CSP_MAP = ("default-src 'none'; form-action 'self'; frame-ancestors 'none'; "
               # yastatic.net обязателен: api-maps.yandex.ru — только загрузчик,
               # сам код карты лежит там. Без него страница открывается, а карта
               # остаётся пустой с «Failed to bundle "full"» в консоли.
               "script-src 'self' https://api-maps.yandex.ru "
               "https://*.maps.yandex.net https://yastatic.net; "
               "style-src 'unsafe-inline'; "
               "img-src 'self' data: blob: https://*.maps.yandex.net "
               "https://*.yandex.ru https://yastatic.net; "
               # 'self' обязателен: карта берёт камеры и сохраняет правки со
               # СВОЕГО же сервера (/api/*). Без него страница открывалась, но
               # оставалась пустой — запросы молча блокировались политикой, и
               # на стенде без CSP этого было не увидеть.
               "connect-src 'self' https://api-maps.yandex.ru "
               "https://*.maps.yandex.net https://*.yandex.ru https://yastatic.net; "
               "font-src data:; worker-src blob:; child-src blob:")

    def _send(self, code, body, content_type="text/html; charset=utf-8", csp=None,
              extra=None):
        payload = body.encode()
        self.send_response(code)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(payload)))
        for header, value in (extra or {}).items():
            self.send_header(header, value)
        # same-origin, а НЕ no-referrer: при no-referrer браузер шлёт
        # `Origin: null` даже на свою же форму, и проверка источника ниже
        # отвергала собственный вход с 403. Наружу заголовок всё равно не
        # уходит — панель никуда не ссылается.
        self.send_header("Referrer-Policy", "same-origin")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Content-Security-Policy", csp or self.CSP_STRICT)
        if "Cache-Control" not in (extra or {}):
            self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(payload)

    def _redirect(self, path):
        self.send_response(303)
        self.send_header("Location", path)
        self.send_header("Content-Length", "0")
        self.end_headers()


    # --- Вход ---

    def _client_address(self):
        """Адрес НАСТОЯЩЕГО клиента, а не TCP-пира.

        За nginx пир всегда 127.0.0.1, поэтому и троттлинг перебора, и
        петлевое послабление require_secure считались по петле. Первое — прямой
        DoS против модерации: восемь неверных паролей откуда угодно блокировали
        вход СРАЗУ ВСЕМ на пятнадцать минут, и повторять это можно было
        бесконечно. Второе — дыра в самом require_secure: запрос по открытому
        HTTP через nginx проходил как «локальный», хотя пришёл из интернета.

        X-Real-IP верим ТОЛЬКО когда пир — петля, то есть заголовок поставил
        наш же nginx; пришедший снаружи такой заголовок подделал бы клиент.
        SSH-туннель идёт прямо на 8093, без nginx и без заголовка, — там
        остаётся честная петля и послабление работает как раньше.
        """
        peer = self.client_address[0]
        if peer.startswith("127.") or peer == "::1":
            forwarded = (self.headers.get("X-Real-IP") or "").strip()
            if forwarded:
                return forwarded
        return peer

    def _authorized(self):
        """Пропускать ли дальше. Заодно единственное место, где решается
        вопрос «безопасно ли вообще принимать пароль по этому соединению»."""
        if not admin_auth.require_secure(self.headers, self._client_address()):
            return False
        return SESSIONS.valid(admin_auth.cookie_token(self.headers.get("Cookie")))

    def _send_login(self, message="", code=200):
        secure = admin_auth.require_secure(self.headers, self._client_address())
        configured = bool(admin_auth.read_config().get("password_hash"))
        self._send(code, login_page(message, secure=secure, configured=configured))

    def _do_login(self, field):
        address = self._client_address()
        if not admin_auth.require_secure(self.headers, address):
            return self._send_login(code=403)
        # Перебор гасим ДО проверки пароля: иначе scrypt честно считает хэш
        # на каждую попытку и панель ложится сама от собственной защиты.
        if SESSIONS.blocked(address):
            return self._send_login("Слишком много попыток. Подождите 15 минут.", code=429)
        who = admin_auth.who_signs_in(field("name"), field("password"))
        if who:
            SESSIONS.note_success(address)
            token = SESSIONS.issue(name=who)
            self.send_response(303)
            # Внешний адрес панели (u): за nginx она живёт под /radarmap/admin,
            # и «/» уводил после входа на главную сайта (14.12.2026).
            self.send_header("Location", u("/"))
            # SameSite=Lax, а не Strict: со Strict часть браузеров не
            # прикладывает куку к переходу СРАЗУ после входа — человек вводит
            # верный пароль и снова видит форму. Lax блокирует то же, ради чего
            # Strict и ставился, — межсайтовый POST, — но переход по своей же
            # ссылке не ломает.
            # Secure — только когда соединение и правда TLS. Ставить его
            # безусловно нельзя: панель штатно открывают и через SSH-туннель
            # по http://127.0.0.1:8093, а часть браузеров такую куку не
            # сохранит — человек введёт верный пароль и снова увидит форму.
            https = (self.headers.get("X-Forwarded-Proto") or "").lower() == "https"
            self.send_header("Set-Cookie",
                             f"{admin_auth.SESSION_COOKIE}={token}; Path={cookie_path()}; "
                             "HttpOnly; SameSite=Lax"
                             + ("; Secure" if https else "")
                             + f"; Max-Age={admin_auth.SESSION_TTL}")
            self.send_header("Content-Length", "0")
            return self.end_headers()
        SESSIONS.note_failure(address)
        # «Имя или пароль», а не «неверный пароль»: иначе форма отвечает,
        # существует ли такое имя, — и список людей вычитывается перебором.
        self._send_login("Неверное имя или пароль", code=401)

    def who(self):
        """Кто сейчас работает. Пусто не бывает: кука без имени выдана до
        появления учётных записей, и это владелец."""
        token = admin_auth.cookie_token(self.headers.get("Cookie"))
        return SESSIONS.name_of(token) or admin_auth.OWNER

    def _do_logout(self):
        token = admin_auth.cookie_token(self.headers.get("Cookie"))
        # Секрет перевыпускаем ТОЛЬКО по годной куке. Этот путь стоит до
        # _authorized() — без этого выйти было бы нельзя, — а drop() обрывает
        # разом ВСЕ выданные куки. Поэтому анонимный GET /logout (краулер,
        # <img src> на чужой странице, curl в цикле) выкидывал из панели всех
        # модераторов, и повторять это можно было сколько угодно. Куку в
        # браузере всё равно гасим: по просроченной люди тоже нажимают «Выход».
        if SESSIONS.valid(token):
            SESSIONS.drop(token)
        self.send_response(303)
        self.send_header("Location", u("/login"))
        # Гасим и куку старого вида (Path=/, до 14.12), иначе она переживёт выход.
        for path in {cookie_path(), "/"}:
            self.send_header("Set-Cookie",
                             f"{admin_auth.SESSION_COOKIE}=; Path={path}; HttpOnly; "
                             "SameSite=Lax; Max-Age=0")
        self.send_header("Content-Length", "0")
        self.end_headers()

    # --- GET ---

    def do_GET(self):
        path = urlparse(self.path).path.rstrip("/") or "/"
        if path == "/login":
            return self._send_login()
        if path == "/logout":
            return self._do_logout()
        if not self._authorized():
            return self._send_login(code=401)
        conn = db()
        try:
            _request.counts = pending_counts(conn)
            if path == "/":
                return self._send(200, self.dashboard(conn))
            if path == "/cameras":
                return self._send(200, self.cameras_page(conn), csp=self.csp_gl())
            if path == "/mobile":
                return self._send(200, self.mobile_page(conn), csp=self.csp_gl())
            if path == "/feedback":
                return self._send(200, self.feedback_page(conn))
            if path == "/usage":
                return self._send(200, self.usage_page(conn))
            if path == "/health":
                return self._redirect(u("/status"))
            if path == "/search":
                query = parse_qs(urlparse(self.path).query).get("q", [""])[0]
                return self._send(200, search_page(query))
            if path == "/traffic":
                return self._send(200, traffic_page())
            if path == "/turns":
                return self._send(200, turns_page(conn))
            if path == "/turns/osm":
                return self._send(200, turns_osm_page(conn))
            if path == "/turns.geojson":
                return self._send(200, json.dumps(turns_geojson(conn), ensure_ascii=False),
                                  "application/geo+json; charset=utf-8",
                                  extra={"Content-Disposition": 'attachment; filename="radarmap-turns.geojson"'})
            if path == "/status":
                return self._send(200, status_page(extra=self.health_block(conn)))
            if path == "/junctions":
                return self._send(200, junctions_page())
            if path == "/junctions/turns":
                query = {k: v[0] for k, v in parse_qs(urlparse(self.path).query).items()}
                return self._send(200, junction_turns_page(conn, query))
            if path == "/map":
                # «Карта положения» влилась в «Камеры»: список с картой (14.12).
                return self._redirect(u("/cameras?tab=suspect"))
            if path == "/candidates":
                return self._send(200, self.candidates_page(conn), csp=self.csp_gl())
            if path == "/api/cameras":
                # Рамка необязательна: список камер и мобильная страница берут
                # все, конструктор вблизи — только то, что в кадре.
                return self._json({"cameras": cameras_payload(conn, self._bbox())})
            if path == "/api/camera/edits":
                return self._json({"edits": {str(k): v for k, v in pending_camera_edits(conn).items()}})
            if path == "/api/camera/additions":
                q = parse_qs(urlparse(self.path).query)
                try:
                    box = [float(q[k][0]) for k in ("south", "west", "north", "east")]
                except (KeyError, ValueError):
                    return self._json({"error": "нужна рамка"}, 400)
                return self._json({"additions": camera_additions(conn, *box)})
            if path == "/api/spots":
                return self._json({"spots": spot_rows(conn)})
            if path == "/api/marks":
                q = parse_qs(urlparse(self.path).query)
                try:
                    box = [float(q[k][0]) for k in ("south", "west", "north", "east")]
                except (KeyError, ValueError):
                    return self._json({"error": "нужна рамка"}, 400)
                return self._json({"marks": live_marks(conn, *box)})
            if path == "/api/camera/suggest":
                return self.camera_suggest_json(conn, {k: v[0] for k, v in
                                                       parse_qs(urlparse(self.path).query).items()})
            if path.startswith("/api/camera/") and path.endswith("/snap"):
                try:
                    camera_id = int(path.split("/")[3])
                except (IndexError, ValueError):
                    return self._json({"error": "номер не число"}, 400)
                found = camera_snap_suggestion(camera_id)
                return self._json(found or {"error": "дороги рядом не нашлось"}, 200 if found else 404)
            if path.startswith("/api/camera/"):
                return self.camera_json(conn, path)
            if path == "/api/search":
                query = parse_qs(urlparse(self.path).query).get("q", [""])[0]
                return self._json({"found": search_cameras(query)})
            if path == "/editor":
                return self.editor_ml_page(conn)
            if path == "/editor/old":
                return self.editor_page(conn)
            if path == "/api/style":
                return self.style_json()
            if path == "/api/edits":
                return self.edits_json(conn)
            if path == "/api/edits/mine":
                return self._json({"edits": map_edits.recent(conn, self.who())})
            if path == "/api/areas":
                return self.areas_json()
            if path == "/api/places":
                return self.places_json()
            if path == "/api/candidates":
                return self.candidates_json()
            if path == "/api/roads":
                return self.roads_json()
            if path == "/publish":
                return self._redirect(u("/release"))
            if path == "/release":
                return self._send(200, release_page(conn, self.who()))
            if path == "/release/live":
                # Выпуск кончился — страницу целиком заново: журнал, «готово к
                # выкатке» и состояние мака тоже поменялись.
                extra = {"HX-Refresh": "true"} if not active_release(conn) else None
                return self._send(200, release_live(conn), extra=extra)
            if path == "/approvals":
                return self._send(200, approvals_page(conn, self.who()))
            if path == "/journal":
                return self._send(200, self.journal_page(conn))
            if path == "/changes":
                return self._send(200, self.changes_page(conn))
            if path == "/api/todo":
                return self.todo_json(conn)
            if path == "/api/limit":
                return self.limit_json()
            if path.startswith("/api/preview/"):
                token = path.rsplit("/", 1)[1]
                status = preview_jobs().status(token)
                return self._json(status or {"error": "нет такой сборки"}, 200 if status else 404)
            if path.startswith("/preview/") and path.endswith(".mvt"):
                return self.preview_tile(path)
            if path == "/api/segments":
                return self.segments_json(conn)
            if path == "/api/segments/progress":
                return self.segments_progress_json(conn)
            if path == "/api/segment":
                return self.segment_json(conn)
            if path == "/api/lanes/arrows":
                return self.lane_arrows_json(conn)
            if path == "/api/lanes/suggest":
                box = self._bbox()
                if box is None:
                    return self._json({"error": "нужна рамка карты"}, 400)
                roads = map_edits.load_roads(edits_tiles_dir(), *box)
                edits = map_edits.in_bbox(conn, *box)
                return self._json({"suggestions": map_edits.lane_suggestions(roads, edits)})
            if path == "/api/points":
                return self.points_json(conn)
            if path == "/api/geocode":
                return self.geocode_json()
            if path == "/api/address":
                return self.search_json(conn)
            if path == "/api/address/near":
                return self.address_near_json(conn)
            if path == "/api/address/probe":
                return self.address_probe_json(conn)
            if path == "/api/venues":
                return self.venues_json(conn)
            if path == "/api/houses":
                return self.houses_json()
            if path == "/api/hints":
                return self.hints_json(conn)
            if path == "/api/density":
                return self.density_json()
            if path.startswith("/api/edit/") and path.endswith("/osm"):
                return self.edit_osm(conn, path)
            if path.startswith("/api/edit/") and path.endswith("/history"):
                return self.edit_history(conn, path)
            if path in ("/static/moderate.js", "/static/editor.js", "/static/camera_form.js",
                        "/static/editor_gl.js", "/static/panel.js", "/static/ui.js",
                        "/static/vendor/htmx.min.js", "/static/vendor/alpine-csp.min.js"):
                return self.static_file(path[len("/static/"):],
                                        "application/javascript; charset=utf-8")
            if path == "/static/vendor/maplibre-gl.js":
                return self.static_file("vendor/maplibre-gl.js",
                                        "application/javascript; charset=utf-8")
            if path == "/static/vendor/maplibre-gl.css":
                return self.static_file("vendor/maplibre-gl.css",
                                        "text/css; charset=utf-8")
            if path.startswith("/mvt/"):
                return self.mvt_tile(path)
            if path.startswith("/glyphs/"):
                return self.glyph_range(path)
            # Конструктор на MapLibre теперь основной и живёт на /editor.
            if path == "/editor-gl":
                return self._redirect(u("/editor"))
            # Старые адреса ведут на карту: два способа делать одно и то же —
            # это рассинхронизация, а ссылки из очереди жалоб должны работать.
            if path == "/positions":
                return self._redirect(u("/map"))
            if path.startswith("/cameras/") and path.endswith("/map"):
                return self._redirect(u("/map#" + path.split("/")[2]))
        finally:
            conn.close()
        self._send(404, page("/", "Не найдено", '<div class="empty">Такой страницы нет</div>'))

    # --- POST ---

    def do_POST(self):
        # Кука сессии помечена SameSite=Lax, но проверку источника оставляем:
        # два независимых заслона от подделки запроса дешевле одного.
        origin = self.headers.get("Origin") or self.headers.get("Referer") or ""
        # "null" означает «браузер решил источник не раскрывать» — это НЕ чужой
        # источник, и отвергать по нему нельзя: именно так панель отказывала
        # собственной форме входа. Настоящий заслон от подделки — кука
        # SameSite=Lax: к межсайтовому POST браузер её не приложит.
        if origin == "null":
            origin = ""
        host = self.headers.get("Host") or ""
        if origin and host and urlparse(origin).netloc != host:
            return self._send(403, page("/", "Отказано",
                                        '<div class="empty">Запрос с чужой страницы</div>'))

        length = int(self.headers.get("Content-Length", 0) or 0)
        if length <= 0 or length > 65536:
            return self._send(400, page("/", "Плохой запрос",
                                        '<div class="empty">Пустая или слишком большая форма</div>'))
        # Тело читается РОВНО ОДИН раз. Форма и JSON разбираются из одних и тех
        # же байтов: попытка перечитать rfile во втором обработчике вешала
        # запрос намертво — сервер ждал данных, которых уже нет.
        raw = self.rfile.read(length).decode("utf-8", "replace")
        form = parse_qs(raw)
        field = lambda name: (form.get(name) or [""])[0].strip()

        path = urlparse(self.path).path.rstrip("/")
        if path == "/login":
            return self._do_login(field)
        if not self._authorized():
            return self._send_login(code=401)

        conn = db()
        try:
            if path == "/api/move":
                return self.move_json(conn, self._json_body(raw))
            if path == "/api/undo":
                return self.undo_json(conn, self._json_body(raw))
            if path == "/api/snap":
                return self.snap_json(self._json_body(raw))
            if path == "/api/edit":
                return self.edit_save_json(conn, self._json_body(raw))
            if path == "/api/segment/act":
                return self.segment_act_json(conn, self._json_body(raw))
            if path == "/api/edit/layout-spread":
                return self.layout_spread_json(conn, self._json_body(raw))
            if path == "/api/edit/street":
                return self.street_lanes_json(conn, self._json_body(raw))
            if path == "/api/edit/withdraw":
                return self.edit_withdraw_json(conn, self._json_body(raw))
            if path == "/api/candidate/act":
                body = self._json_body(raw)
                values = {"candidate_id": str(body.get("id") or ""), "action": str(body.get("action") or ""),
                          "note": str(body.get("note") or "")}
                if values["action"] != "reject":
                    return self._json({"error": "неизвестное действие"}, 400)
                self.candidate_action(conn, lambda name: values.get(name, ""))
                return self._json({"ok": True})
            if path == "/api/camera/add":
                try:
                    return self._json(add_camera(conn, self.who(), self._json_body(raw)))
                except ValueError as error:
                    return self._json({"error": str(error)}, 400)
            if path == "/api/camera/edit":
                try:
                    return self._json(edit_camera(conn, self.who(), self._json_body(raw)))
                except ValueError as error:
                    return self._json({"error": str(error)}, 400)
            if path == "/api/camera/edit/cancel":
                body = self._json_body(raw)
                conn.execute("DELETE FROM camera_edits WHERE camera_id = ? AND status = 'pending'",
                             (int(body.get("id") or 0),))
                conn.commit()
                return self._json({"ok": True})
            if path == "/api/camera/addition/act":
                body = self._json_body(raw)
                try:
                    add_id = int(body.get("id"))
                except (TypeError, ValueError):
                    return self._json({"error": "нужен id"}, 400)
                action = body.get("action")
                row = conn.execute("SELECT * FROM camera_additions WHERE id = ?", (add_id,)).fetchone()
                if not row or row["status"] == "released":
                    return self._json({"error": "камера уже в базе — правьте её как обычную"}, 409)
                if action == "withdraw":
                    conn.execute("UPDATE camera_additions SET status = 'withdrawn', updated = ? WHERE id = ?",
                                 (time.time(), add_id))
                elif action == "restore":
                    conn.execute("UPDATE camera_additions SET status = 'added', updated = ? WHERE id = ?",
                                 (time.time(), add_id))
                elif action == "update":
                    merged = {"lat": body.get("lat", row["lat"]), "lon": body.get("lon", row["lon"]),
                              "type": body.get("type", row["type"]),
                              "dir": body["dir"] if "dir" in body else row["dir"],
                              "speedLimit": body.get("speedLimit", row["speed_limit"])}
                    for key, column in (("covers", "covers"), ("checks", "checks"), ("zone", "zone"),
                                        ("hours", "hours")):
                        if key in body:
                            merged[key] = body[key]
                        elif row[column] is not None:
                            merged[key] = camera_checks.loads(row[column])
                    problem = camera_addition_problem(merged)
                    if problem:
                        return self._json({"error": problem}, 400)
                    try:
                        card = camera_card_fields(merged, (float(merged["lat"]), float(merged["lon"])))
                    except ValueError as error:
                        return self._json({"error": str(error)}, 400)
                    direction = card["dir"]
                    checks = card["checks"] or None
                    limit = merged["speedLimit"]
                    if checks and "speed" not in checks:
                        limit = None
                    conn.execute(
                        "UPDATE camera_additions SET lat = ?, lon = ?, type = ?, dir = ?, axis = COALESCE(?, axis), "
                        "speed_limit = ?, covers = ?, checks = ?, zone = ?, hours = ?, updated = ? WHERE id = ?",
                        (float(merged["lat"]), float(merged["lon"]), merged["type"], direction,
                         direction % 180 if direction is not None else None,
                         int(limit) if limit not in (None, "") else None,
                         card["covers"], camera_checks.dumps(checks), camera_checks.dumps(card["zone"] or None),
                         camera_checks.dumps(card["hours"] or None), time.time(), add_id))
                    record_check_decision(conn, f"add:{add_id}", self.who(),
                                          (float(merged["lat"]), float(merged["lon"])), merged["type"], limit,
                                          checks, merged)
                else:
                    return self._json({"error": "неизвестное действие"}, 400)
                log_action(conn, None, "camera_add_" + action, f"новая камера №{add_id}", who=self.who())
                conn.commit()
                return self._json({"ok": True})
            if path in ("/api/spot/place", "/api/spot/act"):
                body = self._json_body(raw)
                try:
                    if path == "/api/spot/place":
                        result = place_spot(conn, self.who(), float(body.get("lat")), float(body.get("lon")),
                                            str(body.get("street") or ""))
                    else:
                        result = spot_act(conn, self.who(), int(body.get("id")), str(body.get("action") or ""))
                except (TypeError, ValueError) as error:
                    return self._json({"error": str(error)}, 400)
                return self._json(result)
            if path == "/api/mobile/place":
                body = self._json_body(raw)
                try:
                    result = place_mark(conn, self.who(), float(body.get("lat")), float(body.get("lon")),
                                        str(body.get("type") or "tripod"), body.get("hours") or 3)
                except (TypeError, ValueError) as error:
                    return self._json({"error": str(error)}, 400)
                return self._json(result)
            if path == "/api/mobile/act":
                body = self._json_body(raw)
                values = {"id": str(body.get("id") or "0"), "action": str(body.get("action") or "")}
                if values["action"] not in ("kill", "extend", "block"):
                    return self._json({"error": "неизвестное действие"}, 400)
                self.mobile_action(conn, lambda name: values.get(name, ""))
                return self._json({"ok": True})
            if path == "/api/camera/act":
                return self.camera_act_json(conn, self._json_body(raw))
            if path == "/api/preview":
                return self.preview_start_json(self._json_body(raw))
            if path == "/api/junction/review":
                return self.junction_review_json(conn, self._json_body(raw))
            if path == "/api/lanes/arrows/predict":
                return self.lane_predict_json(conn, self._json_body(raw))
            if path == "/api/lanes/arrows/answer":
                return self.lane_answer_json(conn, self._json_body(raw))
            if path == "/api/hint/decide":
                return self.hint_decide_json(conn, self._json_body(raw))
            if path == "/changes/act":
                return self.changes_action(conn, field, form)
            if path == "/cameras/act":
                self.camera_action(conn, field)
                return self._redirect(u("/cameras"))
            if path == "/approvals/act":
                self.approval_action(conn, field)
                return self._redirect(u("/approvals"))
            if path.startswith("/release/"):
                return self.release_action(conn, path, field, form)
            if path == "/candidates/act":
                self.candidate_action(conn, field)
                return self._redirect(u("/candidates"))
            if path == "/turns/act":
                turn_action(conn, field, self.who())
                return self._redirect(u("/turns"))
            if path == "/junctions/turns/act":
                junction_turn_action(conn, field, self.who())
                return self._redirect(u("/junctions/turns"))
            if path == "/mobile/act":
                self.mobile_action(conn, field)
                return self._redirect(u("/mobile"))
            if path == "/feedback/act":
                self.feedback_action(conn, field)
                return self._redirect(u("/feedback"))
        finally:
            conn.close()
        self._send(404, page("/", "Не найдено", '<div class="empty">Нет такого действия</div>'))

    # --- действия ---

    def camera_action(self, conn, field):
        try:
            camera_id = int(field("camera_id"))
        except ValueError:
            return
        action = field("action")
        now = time.time()

        if action == "hide":
            if two_hands():
                request_approval(conn, "camera_hide", camera_id, self.who())
            else:
                hide_camera_now(conn, camera_id, self.who())
                self.resolve_reports(conn, camera_id, RESOLVED_DONE)

        elif action == "move":
            try:
                lat, lon = float(field("lat")), float(field("lon"))
            except ValueError:
                return
            # Границы Узбекистана — то же условие, что в приложении: правку вне
            # них оно всё равно отвергнет, и лучше узнать об этом здесь.
            if not (37.0 <= lat <= 46.0 and 55.0 <= lon <= 74.0):
                return
            conn.execute("INSERT OR REPLACE INTO overrides"
                         "(camera_id, op, lat, lon, type, note, decided_at, published_at) "
                         "VALUES(?,'move',?,?,NULL,'',?,NULL)", (camera_id, lat, lon, now))
            log_action(conn, camera_id, "move", f"{lat:.6f}, {lon:.6f}", who=self.who())
            self.resolve_reports(conn, camera_id, RESOLVED_DONE)

        elif action == "restore":
            # Откат: правка исчезает из снимка, и после публикации камера
            # возвращается всем. Это и есть страховка от ошибки модератора.
            conn.execute("DELETE FROM overrides WHERE camera_id = ?", (camera_id,))
            log_action(conn, camera_id, "restore", who=self.who())

        elif action == "reject":
            self.resolve_reports(conn, camera_id, RESOLVED_REJECTED)
            log_action(conn, camera_id, "reject", who=self.who())

        elif action == "resolve":
            self.resolve_reports(conn, camera_id, RESOLVED_DONE)
            log_action(conn, camera_id, "resolve", who=self.who())

        elif action == "snooze":
            try:
                conn.execute("UPDATE camera_reports SET snooze_until = ? WHERE camera_id = ?",
                             (now + SNOOZE_DAYS * DAY, camera_id))
            except sqlite3.OperationalError:
                pass   # см. resolve_reports: таблицы может ещё не быть
            log_action(conn, camera_id, "snooze", who=self.who())
        conn.commit()

    def resolve_reports(self, conn, camera_id, status):
        """Закрыть жалобы по камере. Таблицу создаёт api.py — на свежем сервере
        панель может подняться раньше него, и тогда закрывать нечего.

        Раньше её отсутствие роняло весь обработчик, причём ПОСЛЕ записи правки
        и ДО commit: решение модератора терялось молча, а он видел ошибку сети.
        Найдено на локальном стенде с пустой базой."""
        try:
            conn.execute("UPDATE camera_reports SET resolved = ? "
                         "WHERE camera_id = ? AND resolved = ?",
                         (status, camera_id, RESOLVED_NEW))
        except sqlite3.OperationalError:
            pass

    def mobile_action(self, conn, field):
        """Живые отметки правятся мгновенно: это данные сервера, не базы, и
        подписи им не нужно — фейк убирается с карты в ту же секунду."""
        try:
            report_id = int(field("id"))
        except ValueError:
            report_id = 0   # «Снять блокировку» приходит без отметки
        action = field("action")
        if action == "kill":
            conn.execute("UPDATE reports SET active = 0, closed = 'moderator' WHERE id = ?",
                         (report_id,))
            log_action(conn, None, "mobile_kill", f"отметка {report_id}", who=self.who())
        elif action == "extend":
            conn.execute("UPDATE reports SET expires = ? WHERE id = ?",
                         (time.time() + 3 * 3600, report_id))
            log_action(conn, None, "mobile_extend", f"отметка {report_id}", who=self.who())
        elif action == "block":
            # Блокируем оба ключа сразу: адрес переживает ротацию UUID,
            # устройство — смену сети. Сутки, а не навсегда: за адресом в
            # Узбекистане стоит CGNAT, и вечный бан выключил бы вместе со
            # спамером район города. Возврат — кнопкой «Снять».
            row = conn.execute("SELECT device, ip FROM reports WHERE id = ?",
                               (report_id,)).fetchone()
            if row:
                until = time.time() + 86400
                for kind, value in (("device", row["device"]), ("ip", row["ip"])):
                    if not value:
                        continue
                    conn.execute(
                        "INSERT OR REPLACE INTO blocked(kind, value, until, note, created) "
                        "VALUES(?,?,?,?,?)",
                        (kind, value, until, f"отметка {report_id}", time.time()))
                # Живые отметки источника уводим с карты тем же движением:
                # оставить их значит блокировать на будущее и терпеть в
                # настоящем.
                conn.execute(
                    "UPDATE reports SET active = 0, closed = 'blocked' "
                    "WHERE active = 1 AND (device = ? OR (ip != '' AND ip = ?))",
                    (row["device"], row["ip"]))
                log_action(conn, None, "mobile_block", f"источник отметки {report_id}", who=self.who())
        elif action == "unblock":
            kind, value = field("block_kind"), field("block_value")
            if kind in ("ip", "device") and value:
                row = conn.execute("SELECT note FROM blocked WHERE kind = ? AND value = ?",
                                   (kind, value)).fetchone()
                conn.execute("DELETE FROM blocked WHERE kind = ? AND value = ?",
                             (kind, value))
                # Сам адрес или UUID в журнал не пишем: журнал бессрочный, а
                # бан — нет (RETENTION.md). Чей бан сняли, говорит заметка —
                # «отметка 123».
                note = row["note"] if row and row["note"] else ""
                log_action(conn, None, "mobile_unblock",
                           f"{kind}, {note}" if note else kind, who=self.who())
        conn.commit()

    def feedback_action(self, conn, field):
        try:
            feedback_id = int(field("id"))
        except ValueError:
            return
        status = field("status")
        if status not in ("new", "open", "answered"):
            return
        conn.execute("UPDATE feedback SET status = ?, note = ? WHERE id = ?",
                     (status, field("note")[:500], feedback_id))
        # Камеры и метки писались в журнал с именем, обращения — нет (14.12).
        log_action(conn, None, "feedback",
                   f"#{feedback_id}: {FEEDBACK_STATUS.get(status, status)}", who=self.who())
        conn.commit()

    # --- страницы ---

    def dashboard(self, conn):
        now = time.time()
        queue = camera_queue(conn)
        ready = sum(1 for item in queue if item["suggest_hide"])
        disputed = sum(1 for item in queue if item["disputed"])
        new_feedback = conn.execute(
            "SELECT COUNT(*) FROM feedback WHERE COALESCE(status,'new') = 'new'").fetchone()[0]
        live = conn.execute("SELECT COUNT(*) FROM reports WHERE active = 1 AND expires > ?",
                            (now,)).fetchone()[0]
        unpublished = conn.execute(
            "SELECT COUNT(*) FROM overrides WHERE published_at IS NULL").fetchone()[0]
        oldest = conn.execute(
            "SELECT MIN(received) FROM camera_reports WHERE resolved = ?",
            (RESOLVED_NEW,)).fetchone()[0]
        # Своя карта на сводке. Конструктор — половина панели, а сводка о нём
        # не знала вовсе: человек открывал главную, видел ноль камер и уходил,
        # не узнав ни про висящие черновики, ни про правки, которые ждут
        # решения после воскресной сверки.
        #
        # Считаем дешёвыми запросами, а не пересборкой очереди: сводка
        # открывается первой и обязана открываться мгновенно.
        map_work = {"drafts": 0, "check": 0, "accepted": 0, "locks": 0}
        try:
            map_work["drafts"] = conn.execute(
                "SELECT COUNT(*) FROM map_edits WHERE status = ?",
                (map_edits.DRAFT,)).fetchone()[0]
            map_work["check"] = conn.execute(
                "SELECT COUNT(*) FROM map_edits WHERE status != ? AND note LIKE ?",
                (map_edits.WITHDRAWN, f"%{map_edits.CHECK_MARK}%")).fetchone()[0]
            map_work["accepted"] = conn.execute(
                "SELECT COUNT(*) FROM map_edits WHERE status = ?",
                (map_edits.ACCEPTED,)).fetchone()[0]
            map_work["locks"] = conn.execute(
                "SELECT COUNT(*) FROM map_edits "
                "WHERE kind = 'lock' AND status != ?",
                (map_edits.WITHDRAWN,)).fetchone()[0]
        except sqlite3.Error:
            pass

        def tile(value, label, tone=""):
            return (f'<div class="card" style="flex:1 1 130px">'
                    f'<div class="big {tone}">{value}</div>'
                    f'<div class="muted">{esc(label)}</div></div>')

        publish_hint = ""
        if unpublished:
            publish_hint = (f'<div class="card"><b>Решений по камерам ждёт публикации: {unpublished}</b>'
                            '<div class="muted">До публикации они не действуют ни у кого — публикует '
                            f'владелец своим ключом. <a href="{esc(u("/release"))}">Что ждёт публикации →</a>'
                            '</div></div>')
        candidates = len(candidate_queue(conn)[0])
        junctions = junction_pending_count(conn)
        oldest_days = int((now - oldest) // DAY) if oldest else 0

        def inbox(count, title, hint, path, tone=""):
            """Строка входящих: сколько, что это и куда идти. Пустые очереди
            бледнее — глаз сразу находит, где работа."""
            cls = "tile" + ("" if count else " idle")
            return (f'<a class="{cls}" href="{esc(u(path))}"><div class="k">{esc(title)}</div>'
                    f'<div class="v {tone if count else ""}">{count}</div>'
                    f'<div class="s">{esc(hint)}</div></a>')

        rot = ""
        if oldest_days >= ROT_DAYS:
            rot = (f'<div class="warn">Очередь жалоб стоит: самая старая ждёт {oldest_days} дн. '
                   f'Водитель, который пожаловался, давно перестал ждать ответа.'
                   f' <a href="{esc(u("/cameras"))}">Разобрать →</a></div>')
        waiting_second = conn.execute(
            "SELECT COUNT(*) FROM approvals WHERE decision IS NULL").fetchone()[0]
        total = (len(queue) + candidates + junctions + new_feedback + waiting_second
                 + map_work["drafts"] + map_work["check"] + unpublished)
        return page("/", "Входящие", f"""
<h1>Входящие{f" · {total}" if total else ""}</h1>
{rot}
<div class="tiles">
  {inbox(waiting_second, "На подтверждение", "опасное ждёт второго модератора", "/approvals", "t-bad")
   if waiting_second else ""}
  {inbox(len(queue), "Жалобы на камеры",
         f"дозрело {ready}, спорных {disputed}", "/cameras", "t-warn")}
  {inbox(junctions, "Перекрёстки без ответа", "можно ли налево и на разворот",
         "/junctions/turns", "t-warn")}
  {inbox(candidates, "Кандидаты в базу", "точки OSM и портала, которых нет у нас",
         "/candidates")}
  {inbox(new_feedback, "Новые обращения", "от водителей из приложения", "/feedback", "t-warn")}
  {inbox(live, "Метки водителей", "живые сейчас", "/mobile")}
  {inbox(map_work["drafts"] + map_work["check"], "Конструктор",
         f"черновиков {map_work['drafts']}, ждут решения {map_work['check']}", "/editor")}
</div>
{publish_hint}
{'<div class="empty">Пусто — можно закрыть вкладку</div>' if not total else ''}""")


    # --- Положение камеры ---

    def glyph_range(self, path):
        """Кусок шрифта для подписей. Три файла, имена — числами.

        Готовый сервис глифов существует, и подключить его — одна строка. Но
        тогда карта модератора перестаёт работать, когда лежит чужой сервис, а
        CSP приходится открывать на ещё один источник — на странице, где лежит
        его сессия. Триста килобайт своих файлов дешевле обоих последствий.
        """
        name = path.rsplit("/", 1)[1]
        if name not in ("0-255.pbf", "256-511.pbf", "1024-1279.pbf"):
            # Пустой диапазон — это 204, а не 404: у шрифта их 256, и
            # красная строка в консоли на каждый несуществующий кусок
            # означала бы двести пятьдесят строк на одну карту.
            self.send_response(204)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        full = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                            "static", "vendor", "glyphs", name)
        try:
            with open(full, "rb") as handle:
                blob = handle.read()
        except OSError:
            return self._send(404, page("/", "Не найдено", ""))
        self.send_response(200)
        self.send_header("Content-Type", "application/x-protobuf")
        self.send_header("Content-Length", str(len(blob)))
        self.send_header("Cache-Control", "public, max-age=31536000, immutable")
        self.send_header("Content-Security-Policy", self.CSP_STRICT)
        self.end_headers()
        self.wfile.write(blob)

    def mvt_tile(self, path):
        """Тайл MVT. Отдаёт ПАНЕЛЬ, а не вебрут, и это про CSP.

        Тайлы лежат в вебруте и раздаются оттуда боевому клиенту. Панели
        ходить туда значило бы открыть connect-src на другой источник — на той
        самой странице, где лежит сессия модератора. Свой адрес того же
        источника обходится без послабления.
        """
        parts = path[len("/mvt/"):].split("/")
        if len(parts) != 3 or not parts[2].endswith(".mvt"):
            return self._send(404, page("/", "Не найдено", ""))
        zoom, column, row = parts[0], parts[1], parts[2][:-len(".mvt")]
        # Числа, и только числа: имя из URL идёт в путь файла.
        if not all(piece.isdigit() for piece in (zoom, column, row)):
            return self._send(404, page("/", "Не найдено", ""))
        full = os.path.join(edits_tiles_dir() or "", "mvt", zoom, column,
                            f"{row}.mvt")
        try:
            with open(full, "rb") as handle:
                blob = handle.read()
        except OSError:
            # Пустой тайл — это 204, а не 404: у клиента «нет данных здесь» и
            # «адрес неверный» ведут к разному поведению, и путать их значит
            # получать в консоли красные строки на каждом пустом квадрате.
            self.send_response(204)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        self.send_response(200)
        self.send_header("Content-Type", "application/vnd.mapbox-vector-tile")
        self.send_header("Content-Length", str(len(blob)))
        self.send_header("Cache-Control", "public, max-age=600")
        self.send_header("Content-Security-Policy", self.CSP_STRICT)
        self.end_headers()
        self.wfile.write(blob)

    def static_file(self, name, content_type):
        """Один каталог, имена из белого списка. Отдавать файлы по имени из URL
        нельзя: так наружу уезжает /etc/passwd."""
        if name not in ("moderate.js", "editor.js", "camera_form.js", "editor_gl.js", "panel.js", "ui.js",
                        "vendor/maplibre-gl.js", "vendor/maplibre-gl.css",
                        "vendor/htmx.min.js", "vendor/alpine-csp.min.js"):
            return self._send(404, page("/", "Не найдено", ""))
        path = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                            "static", *name.split("/"))
        try:
            with open(path, encoding="utf-8") as handle:
                body = handle.read()
        except OSError:
            return self._send(404, page("/", "Не найдено",
                                        '<div class="empty">Файл карты не найден</div>'))
        # Кэшируется НАДОЛГО и намеренно: адрес несёт метку версии, поэтому
        # новый файл приезжает новым адресом, а старый можно не перепроверять.
        self._send(200, body, content_type,
                   extra={"Cache-Control": "public, max-age=31536000, immutable"})

    def _json(self, payload, code=200):
        self._send(code, json.dumps(payload, ensure_ascii=False),
                   "application/json; charset=utf-8")

    @staticmethod
    def _json_body(raw):
        """Тело запроса как объект. Пустой словарь — не разобралось: обработчик
        тогда честно ответит «плохие поля», а не будет гадать."""
        try:
            parsed = json.loads(raw)
            return parsed if isinstance(parsed, dict) else {}
        except ValueError:
            return {}

    def moderation_map(self, conn):
        api_key = admin_auth.read_config().get("yandex_key", "")
        if not api_key:
            return self._send(200, page("/map", "Нет ключа карты",
                '<div class="empty">В /opt/radarmap/admin.conf нет строки '
                'yandex_key=… — без неё карта не загрузится</div>'))
        pending = conn.execute(
            "SELECT COUNT(*) n FROM overrides WHERE published_at IS NULL").fetchone()["n"]
        open_candidates, _rejected = candidate_queue(conn)
        self._send(200, render_moderation_map(api_key, pending, len(cameras()),
                                              len(open_candidates)),
                   csp=self.CSP_MAP)

    # --- Кандидаты «не в базе» ---

    def candidates_page(self, conn):
        """Раздел экрана «Положение»: точки из OSM и областных наборов портала,
        которых нет в базе. Таблица с координатами, источником и заметкой;
        одна кнопка — «Отклонить». Принять нечем намеренно: камера попадает в
        базу только через снап и подпись владельца (deploy_db.sh)."""
        act = u("/candidates/act")
        items, rejected = candidate_queue(conn)
        intro = (f'<div class="card"><b>Кандидаты (не в базе)</b> — точки дальше 300 м от '
                 f'любой камеры базы: узлы OSM <code>highway=speed_camera</code> и областные '
                 f'наборы портала открытых данных (CC BY-SA 4.0). Отклонённых: {rejected}. '
                 f'Здесь ничего не публикуется: подтверждённую камеру добавляет владелец '
                 f'через snap_cameras.py и deploy_db.sh.</div>')
        intro = (f'<div class="muted" style="margin-bottom:10px">Точки дальше 300 м от любой камеры '
                 f'базы — из OSM и областных наборов портала открытых данных. Отклонено: {rejected}. '
                 f'Здесь ничего не публикуется: подтверждённую камеру добавляет владелец.</div>')
        if not items:
            body = intro + '<div class="empty">Кандидатов нет'
            if not os.path.exists(CANDIDATES_PATH):
                body += ' — сборка кандидатов ещё не запускалась'
            return split_page("/candidates", "Кандидаты", body + "</div>")
        query = {k: v[0] for k, v in parse_qs(urlparse(self.path).query).items()}
        sources = sorted({item["source"] for item in items if item["source"]})
        want = query.get("src", "")
        if want:
            items = [item for item in items if item["source"] == want]
        try:
            start = max(0, int(query.get("from") or 0))
        except ValueError:
            start = 0
        size = 30
        options = "".join(f'<option value="{esc(src)}" {"selected" if src == want else ""}>{esc(src)}</option>'
                          for src in sources)
        filters = (f'<form method="get" action="{esc(u("/candidates"))}" class="bulk">'
                   f'<select name="src"><option value="">все источники</option>{options}</select>'
                   '<button type="submit" class="ghost">Показать</button></form>')
        total = len(items)
        items = items[start:start + size]
        rows, points = [], []
        for item in items:
            points.append({"id": item["id"], "lat": item["lat"], "lon": item["lon"], "tone": "warn"})
            extra = []
            if item.get("maxspeed"):
                extra.append(f'лимит {esc(item["maxspeed"])}')
            if item.get("direction"):
                extra.append(f'направление {esc(item["direction"])}')
            if item.get("nearest_m") is not None:
                extra.append(f'до базы {esc(item["nearest_m"])} м')
            if item.get("also"):
                extra.append("ещё: " + esc(", ".join(item["also"])))
            tail = (" · " + " · ".join(extra)) if extra else ""
            look = u("/editor") + f"#{item['lat']:.5f},{item['lon']:.5f},18"
            rows.append(f"""<div class="card pick" data-id="{esc(item['id'])}">
  <div class="head"><b>{esc(item['type'] or 'камера')}</b><span class="tag">{esc(item['source'])}</span></div>
  <div class="muted" style="margin-top:4px">{esc(item['note'] or 'без заметки')}{tail}</div>
  <div class="acts"><button class="danger" data-act="reject">Отклонить</button>
    <a class="btn" href="{esc(look)}">Посмотреть в конструкторе</a></div></div>""")
        nav_ = pager("/candidates", total, start, size, {"src": want})
        return split_page("/candidates", "Кандидаты",
                          f"<h1>Кандидаты · {total}</h1>{intro}{filters}{''.join(rows)}{nav_}",
                          json.dumps(points))

    def release_action(self, conn, path, field, form):
        who = self.who()
        try:
            if path == "/release/start":
                channels = form.get("channel", []) if isinstance(form, dict) else []
                create_release(conn, who, channels)
            elif path == "/release/cancel":
                release_id = int(field("release"))
                conn.execute("UPDATE releases SET state = 'cancelled', finished = ? WHERE id = ? AND state = 'queued'",
                             (time.time(), release_id))
                conn.execute("UPDATE release_channels SET state = 'cancelled' WHERE release_id = ?", (release_id,))
                log_action(conn, None, "release_cancel", "выпуск №%d отменён" % release_id, who=who)
                conn.commit()
            elif path == "/release/retry":
                release_id, channel = int(field("release")), field("channel")
                waiver = (field("waiver") or "").strip()
                if active_release(conn):
                    raise ValueError("уже идёт выпуск")
                ready = ready_items(conn)
                now = time.time()
                cur = conn.execute("INSERT INTO releases(kind, by, created, state) VALUES('release', ?, ?, 'queued')",
                                   (who, now))
                conn.execute("INSERT INTO release_channels(release_id, channel, items, waiver, updated) "
                             "VALUES(?, ?, ?, ?, ?)",
                             (cur.lastrowid, channel, json.dumps(ready.get(channel) or [], ensure_ascii=False),
                              waiver, now))
                log_action(conn, None, "release_retry",
                           "повтор канала «%s» из №%d" % (CHANNEL_TITLES.get(channel, channel), release_id)
                           + (f", пропуск ворот: {waiver}" if waiver else ""), who=who)
                conn.commit()
            elif path == "/release/rollback":
                channels = form.get("channel", []) if isinstance(form, dict) else []
                create_rollback(conn, who, int(field("release")), channels)
        except (ValueError, TypeError) as error:
            return self._send(409, page("/release", "Выкатка",
                                        f'<div class="warnline-card">{esc(str(error))}</div>'
                                        f'<a class="btn" href="{esc(u("/release"))}">Назад</a>'))
        return self._redirect(u("/release"))

    def candidate_action(self, conn, field):
        candidate_id = field("candidate_id")[:120]
        if not candidate_id or field("action") != "reject":
            return
        # Только то, что есть в файле: чужая строка в таблице решений — мусор.
        if candidate_id not in {item["id"] for item in load_candidates()}:
            return
        note = field("note")[:200]
        conn.execute(
            "INSERT OR REPLACE INTO candidate_decisions"
            "(candidate_id, decision, note, decided_at, who) VALUES(?,'reject',?,?,?)",
            (candidate_id, note, time.time(), self.who()))
        log_action(conn, None, "candidate_reject", f"{candidate_id} {note}".strip(),
                   who=self.who())
        conn.commit()

    # --- Конструктор карты

    def editor_ml_page(self, conn):
        drafts = conn.execute("SELECT COUNT(*) n FROM map_edits WHERE status = ?",
                              (map_edits.DRAFT,)).fetchone()["n"]
        self._send(200, render_editor_ml(drafts, self.who()), csp=self.csp_gl())

    def style_json(self):
        theme = parse_qs(urlparse(self.path).query).get("theme", ["light"])[0]
        style = editor_style(theme)
        if style is None:
            return self._json({"error": "нет стиля или выпуска тайлов на сервере"}, 503)
        self._json(style)

    def editor_page(self, conn):
        api_key = admin_auth.read_config().get("yandex_key", "")
        if not api_key:
            return self._send(200, page("/editor", "Нет ключа карты",
                '<div class="empty">В /opt/radarmap/admin.conf нет строки '
                'yandex_key=… — без неё карта не загрузится</div>'))
        drafts = conn.execute("SELECT COUNT(*) n FROM map_edits WHERE status = ?",
                              (map_edits.DRAFT,)).fetchone()["n"]
        self._send(200, render_editor(api_key, drafts), csp=self.CSP_MAP)

    def lane_arrows_json(self, conn):
        """Подходы без стрелок в рамке: подставленные ответы и готовая раскладка."""
        box = self._bbox()
        if box is None:
            return self._json({"error": "нужна рамка карты"}, 400)
        self._json({"items": lane_queue_in(conn, box), "model": lane_model_info(conn)})

    def lane_predict_json(self, conn, field):
        item, answers = field.get("item"), field.get("answers")
        problem = lane_answers_problem(item, answers)
        if problem:
            return self._json({"error": problem}, 400)
        lanes, sure = lane_model(conn).predict(item, answers)
        self._json({"lanes": lanes, "sure": sure, "osm": lane_ml.to_osm(lanes)})

    def lane_answer_json(self, conn, field):
        """Ответ модератора — пример для модели. Саму стрелку на карту кладёт
        правка lane_layout из черновика; здесь только то, чему учиться."""
        item, answers, lanes = field.get("item"), field.get("answers"), field.get("lanes")
        problem = lane_answers_problem(item, answers)
        if not problem and not (isinstance(lanes, list) and len(lanes) == int(answers["n"])
                                and all(isinstance(x, str) and set(x) <= set(lane_ml.MOVES) for x in lanes)):
            problem = "раскладка не совпадает с числом полос"
        if problem:
            return self._json({"error": problem}, 400)
        keep = {k: item.get(k) for k in ("cls", "oneway", "left_major", "right_major", "signal", "moves", "name")}
        conn.execute("INSERT INTO lane_answers(lon, lat, heading, item, lanes, author, created) "
                     "VALUES(?, ?, ?, ?, ?, ?, ?)",
                     (float(item["at"][0]), float(item["at"][1]), int(item.get("heading") or 0),
                      json.dumps(keep, ensure_ascii=False), json.dumps(lanes), self.who(), time.time()))
        conn.commit()
        _LANE_MODEL["key"] = None
        self._json({"ok": True})

    def _bbox(self):
        """Рамка карты из запроса. Без неё не отвечаем: в тайле Ташкента
        71 595 дорог, и «отдай всё» убило бы панель на первом открытии."""
        query = parse_qs(urlparse(self.path).query)
        try:
            return tuple(float(query[key][0])
                         for key in ("south", "west", "north", "east"))
        except (KeyError, IndexError, ValueError):
            return None

    def edits_json(self, conn):
        # Поиск по номеру идёт мимо рамки: номер называют, когда о правке уже
        # говорили, и искать её глазами по карте — не поиск.
        query = parse_qs(urlparse(self.path).query)
        if query.get("id"):
            try:
                edit_id = int(query["id"][0])
            except ValueError:
                return self._json({"error": "номер не число"}, 400)
            found = map_edits.by_id(conn, edit_id)
            return self._json({"edits": [found] if found else []})
        box = self._bbox()
        if box is None:
            return self._json({"error": "нужна рамка карты"}, 400)
        self._json({"edits": map_edits.in_bbox(conn, *box)})

    def roads_json(self):
        """Геометрия для магнита и для предпросмотра — из опубликованных
        тайлов. В панели видно ровно то, что поедет на телефон."""
        box = self._bbox()
        if box is None:
            return self._json({"error": "нужна рамка карты"}, 400)
        # Потолок ПО ОХВАТУ: на квартале читаем всё, на городе — костяк.
        # Один потолок на все случаи означал «покажи шестую часть города и
        # молчи», и молчал он именно там, где пустой экран неотличим от
        # отсутствия данных.
        # Охват ЭКРАНА приходит отдельно: рамка запроса шире него на запас,
        # и считать потолок по ней значит прятать дороги на ровном месте.
        query = parse_qs(urlparse(self.path).query)
        try:
            span = float(query["span"][0])
        except (KeyError, IndexError, ValueError):
            span = None
        try:
            mpp = float(query["mpp"][0])
        except (KeyError, IndexError, ValueError):
            mpp = None
        limits = map_edits.frame_limits(*box, span=span, mpp=mpp)
        report = {}
        roads = map_edits.load_roads(edits_tiles_dir(), *box,
                                     sets=limits["sets"],
                                     limits=limits, report=report)

        def described(road):
            flags, cls = road.get("flags", 0), road["cls"]
            return {"cls": cls, "name": road.get("name", ""),
                    "points": road["points"],
                    # Ширину считает СЕРВЕР. Панель обязана рисовать то же, что
                    # увидит водитель, а вторая реализация той же формулы в
                    # JavaScript разошлась бы с первой молча — и разошлась бы
                    # именно там, где это стоит дороже всего: на глазах у
                    # человека, который по этой картинке принимает решение.
                    "lanes": map_edits.road_lanes_of(flags, cls),
                    "width": round(map_edits.road_width_meters(flags, cls), 1),
                    "oneWay": bool(flags & map_edits.FLAG_ONEWAY),
                    "level": 1 if flags & map_edits.FLAG_BRIDGE
                             else (-1 if flags & map_edits.FLAG_TUNNEL else 0),
                    "measured": bool(flags & map_edits.FLAG_LANES_TAGGED),
                    # Своё против чужого. Вести свою карту вслепую нельзя: на
                    # третьем сеансе никто не помнит, какие перекрёстки уже
                    # размечены, и работа начинает ходить по кругу.
                    "drawn": bool(flags & map_edits.FLAG_HAND_DRAWN)}

        # Здесь стоял ВТОРОЙ потолок — roads[:2000], молча и поверх первого.
        # Именно он обрезал город: файлов читалось шесть, а до панели доезжали
        # первые две тысячи дорог из них. Два потолка, о которых не знает ни
        # тот, кто смотрит, ни тот, кто их поставил, — это не защита, а
        # необъяснимая пустота на экране.
        report["shown"] = len(roads)
        self._json({"roads": [described(r) for r in roads], "limits": report})

    def areas_json(self):
        """Местность из тайлов: вода, зелень, рельсы, кварталы, тротуары, дома.

        Без неё панель показывает не схему, а чертёж — серые линии на чёрном.
        Ровно так она и выглядела: наборы местности собираются с апреля, а
        читались только дороги.
        """
        box = self._bbox()
        if box is None:
            return self._json({"error": "нужна рамка карты"}, 400)
        query = parse_qs(urlparse(self.path).query)
        try:
            mpp = float(query["mpp"][0])
        except (KeyError, IndexError, ValueError):
            mpp = None
        # Наборы — по масштабу. Полотно дорог на кадре города это 4,8 МБ ради
        # ленты шириной в полтора пикселя, поверх которой и так рисуется сама
        # дорога; тротуар в два метра на девятнадцати метрах в пикселе — это
        # одна десятая пикселя.
        limits = map_edits.frame_limits(*box, mpp=mpp)
        self._json({"areas": map_edits.load_areas(
            edits_tiles_dir(), *box, sets=map_edits.area_sets(mpp),
            budget=limits["bytes"], objects=map_edits.area_objects(mpp),
            keep=(mpp or 0))})

    def places_json(self):
        """Названия населённых пунктов: город, посёлок, кишлак, район.

        Отдельной ручкой, а не вместе с местностью: мест мало, а нужны они
        ровно там, где всё остальное уже не читается — на охвате района и
        области. Ранг решает, с какого масштаба подписывать.
        """
        box = self._bbox()
        if box is None:
            return self._json({"error": "нужна рамка карты"}, 400)
        query = parse_qs(urlparse(self.path).query)
        try:
            mpp = float(query["mpp"][0])
        except (KeyError, IndexError, ValueError):
            mpp = None
        self._json({"places": map_edits.load_places(edits_tiles_dir(), *box,
                                                    mpp=mpp)})

    def candidates_json(self):
        """Кандидаты от нейросети: обводки зданий, которых в OSM ещё нет.

        Обводить руками то, что уже обвели, — самая дорогая ошибка в этой
        работе. Замерено на живой рамке центра: нейросеть находит 4 914
        контуров там, где OSM знает 4 217 домов, и после сверки остаётся 1 090
        действительно новых — остальные 78 % уже нарисованы.

        Ответ ничего не публикует: принятый кандидат становится обычной
        правкой и проходит ту же проверку, что нарисованное мышью.
        """
        box = self._bbox()
        if box is None:
            return self._json({"error": "нужна рамка карты"}, 400)
        self._json({"houses": map_edits.load_candidates(edits_tiles_dir(), *box)})

    # --- Участки работы ---

    def segments_json(self, conn):
        """Участки кадра, у которых есть история: проверенные, в работе,
        изменившиеся. Нетронутых — только счёт: рисовать их незачем."""
        box = self._bbox()
        if box is None:
            return self._json({"error": "нужна рамка карты"}, 400)
        if box[2] - box[0] > SEG_MIN_ZOOM_SPAN:
            return self._json({"error": "приблизьте карту — участки считаются вблизи", "segments": []}, 400)
        map_edits.ensure_tables(conn)
        now = time.time()
        south, west, north, east = box
        states = map_edits.segments_with_state(conn, segment_world(conn, box), now)
        conn.commit()
        counts = {name: 0 for name in map_edits.SEG_NAMES}
        shown = []
        for item in states:
            sw, ww, nw, ew = item["box"]
            if nw < south or sw > north or ew < west or ww > east:
                continue
            counts[item["state"]] += 1
            if item["state"] == map_edits.SEG_NEW and not item["checks"]:
                continue
            shown.append({"key": item["key"], "name": item["name"], "cls": item["cls"],
                          "length": item["length"], "state": item["state"], "who": item["who"],
                          "lines": [[[round(x, 6), round(y, 6)] for x, y in line] for line in item["lines"]]})
        self._json({"segments": shown[:SEG_LINES_LIMIT], "counts": counts})

    def segment_json(self, conn):
        query = parse_qs(urlparse(self.path).query)
        field = {name: (query.get(name) or [""])[0] for name in ("lat", "lon", "key")}
        map_edits.ensure_tables(conn)
        found, problem = segment_from_request(conn, field)
        if found is None:
            return self._json({"error": problem}, 404 if "нет участка" in problem else 400)
        self._json(segment_detail(conn, found, time.time(), self.who()))

    def segments_progress_json(self, conn):
        """«Чиланзар: проверено 34 из 120». Клетки считаются по мере просмотра:
        за один запрос не больше двух, остальное — «ещё считаю»."""
        query = parse_qs(urlparse(self.path).query)
        try:
            lat, lon = float(query["lat"][0]), float(query["lon"][0])
        except (KeyError, IndexError, ValueError):
            return self._json({"error": "нужна точка"}, 400)
        map_edits.ensure_tables(conn)
        tiles = edits_tiles_dir()
        now = time.time()
        places = map_edits.places_around(tiles, (lon, lat))
        district, city = map_edits.district_of((lon, lat), places)
        budget = 0 if query.get("peek") else 2
        _, pending = map_edits.census_window(conn, tiles, (lon, lat), now, budget=budget, places=places)
        conn.commit()
        done, total = map_edits.district_progress(conn, district, city)
        city_done, city_total = (map_edits.district_progress(conn, "", city) if city else (0, 0))
        self._json({"district": district, "city": city, "done": done, "total": total,
                    "cityDone": city_done, "cityTotal": city_total, "pending": pending})

    def segment_act_json(self, conn, field):
        action = str(field.get("action") or "")
        if action not in ("take", "release", "check", "uncheck", "done", "reopen", "sync"):
            return self._json({"error": "неизвестное действие"}, 400)
        map_edits.ensure_tables(conn)
        found, problem = segment_from_request(conn, field)
        if found is None:
            return self._json({"error": problem}, 404 if "нет участка" in problem else 400)
        who, now = self.who(), time.time()
        district, city = segment_names(found)
        names = (district, city)
        before = segment_detail(conn, found, now, who, houses=False)
        ok, why = True, ""
        if action == "take":
            ok, why = map_edits.take_segment(conn, found, who, now, *names)
        elif action == "release":
            ok, why = map_edits.release_segment(conn, found, who, now)
        elif action in ("check", "uncheck"):
            ok, why = map_edits.set_check(conn, found, str(field.get("item") or ""),
                                          action == "check", who, now, *names)
        elif action == "reopen":
            ok, why = map_edits.reopen_segment(conn, found, who, now, *names)
        elif action == "done":
            ok, why = map_edits.finish_segment(conn, found, who, now, before["items"], *names)
        # «sync» ничего не пишет: после сохранения правок клиент берёт свежий
        # чек-лист. «Проверен» ставит человек, а не данные OSM.
        if not ok:
            conn.rollback()
            return self._json({"error": why}, 409)
        log_action(conn, None, "segment-" + action, f"{found['name'] or 'без названия'} · {found['key']}", who=who)
        conn.commit()
        self._json(segment_detail(conn, found, now, who, houses=False))

    def layout_spread_json(self, conn, field):
        """Раскладку полос — на соседние куски: «на всю улицу» или «до
        следующего перекрёстка». Каждый кусок получает СВОЮ правку lane_layout
        (разные опоры и версии), у кусков, нарисованных в обратную сторону,
        стороны меняются местами. Старая раскладка на куске снимается."""
        scope = field.get("scope")
        if scope not in ("street", "segment", "box"):
            return self._json({"error": "распространить можно «на улицу», «до перекрёстка» или «в рамке»"}, 400)
        frame = None
        if scope == "box":
            try:
                frame = (float(field["south"]), float(field["west"]), float(field["north"]), float(field["east"]))
            except (KeyError, TypeError, ValueError):
                return self._json({"error": "нужна рамка"}, 400)
        props = field.get("props") or {}
        problem = map_edits.new_props_problem("lane_layout", props, [[0, 0], [1, 1]])
        if problem:
            return self._json({"error": problem}, 400)
        try:
            lat, lon = float(field["lat"]), float(field["lon"])
        except (KeyError, TypeError, ValueError):
            return self._json({"error": "нужна точка"}, 400)
        map_edits.ensure_tables(conn)
        tiles = edits_tiles_dir()
        span = 0.02
        roads = map_edits.load_roads(tiles, lat - span, lon - span, lat + span, lon + span)
        seed = map_edits.snap((lon, lat), roads)
        if seed.road is None:
            return self._json({"error": "вне дороги"}, 400)
        if scope == "street":
            pieces = map_edits.street_pieces(roads, seed.road)
        elif scope == "box":
            # Та же улица, но только куски внутри рамки: «отсюда до сюда».
            pieces = [road for road in map_edits.street_pieces(roads, seed.road)
                      if road is seed.road or map_edits.inside_frame(road["points"], frame)]
        else:
            segments = map_edits.build_segments(roads)
            owner = map_edits.segment_at(segments, seed.point)
            pieces = owner["pieces"] if owner else [seed.road]
        seed_index = next((i for i, r in enumerate(pieces) if r is seed.road), 0)
        lines = [[tuple(p) for p in r["points"]] for r in pieces]
        existing = [e for e in map_edits.in_bbox(conn, lat - span, lon - span, lat + span, lon + span)
                    if e["kind"] in ("lane_layout", "lanes", "turn_lanes")]
        if field.get("dry"):
            # Пробная раскладка для живого вида: какие правки легли бы и какие
            # прежние снялись бы. В базу ничего не пишется.
            plan, hides = [], []
            for line, flipped in map_edits.oriented_pieces(lines, seed_index):
                middle = map_edits.middle_of(line)
                if middle is None:
                    continue
                plan.append({"kind": "lane_layout", "geom": [list(p) for p in line],
                             "props": map_edits.mirrored_layout(props) if flipped else dict(props)})
                hides += [old["id"] for old in existing
                          if old["status"] != map_edits.WITHDRAWN and old["kind"] == "lane_layout"
                          and map_edits.edit_point(old)
                          and map_edits.meters_between(map_edits.edit_point(old), middle) <= 6.0]
            return self._json({"drafts": plan, "hidden": sorted(set(hides)), "pieces": len(pieces),
                               "name": (seed.road.get("name") or "").strip()})
        made, replaced = [], []
        who = self.who()
        for line, flipped in map_edits.oriented_pieces(lines, seed_index):
            middle = map_edits.middle_of(line)
            if middle is None:
                continue
            piece_props = map_edits.mirrored_layout(props) if flipped else dict(props)
            spot = map_edits.snap((middle[0], middle[1]), roads)
            for old in existing:
                if old["status"] != map_edits.WITHDRAWN and map_edits.edit_point(old) \
                        and map_edits.meters_between(map_edits.edit_point(old), middle) <= 6.0 \
                        and old["kind"] == "lane_layout":
                    if map_edits.withdraw(conn, old["id"], old["version"]):
                        # Достаточно, чтобы «Вернуть» поставило прежнюю раскладку обратно.
                        replaced.append({"id": old["id"], "version": map_edits.by_id(conn, old["id"])["version"],
                                         "edit": {key: old[key] for key in ("kind", "geom", "raw", "anchor",
                                                                            "fingerprint", "props", "note")}})
            new_id = map_edits.create(
                conn, "lane_layout", raw=list(middle), snapped=[list(p) for p in line],
                anchor=spot.anchor, props=piece_props, note=str(field.get("note") or ""), author=who,
                fingerprint_value=map_edits.fingerprint(middle, roads), status=map_edits.ACCEPTED)
            made.append({"id": new_id, "version": 1})
        log_action(conn, None, "edit-layout-spread",
                   f"раскладка на {len(made)} кусках ({'улица' if scope == 'street' else 'до перекрёстка'})", who=who)
        conn.commit()
        self._json({"made": made, "replaced": replaced, "pieces": len(pieces),
                    "name": (seed.road.get("name") or "").strip()})

    def street_lanes_json(self, conn, field):
        """Полосы НА ВСЮ УЛИЦУ, а не на кусок.

        Сборка режет дороги по перекрёсткам, чтобы получился граф, и это верно
        на своём месте. Но полосы — свойство улицы, а не куска: размечать
        проспект пятнадцатью правками значит платить пятнадцать раз за один
        ответ. Замерено на центре Ташкента: сто самых длинных улиц это 808
        правок поштучно и 100 целиком.

        Каждый кусок всё равно получает СВОЮ правку: у них разные опоры и
        разные версии, и слить их в одну запись значило бы потерять
        возможность снять одну, не тронув остальные.
        """
        lanes = field.get("lanes")
        if not isinstance(lanes, int) or not (1 <= lanes <= 15):
            return self._json({"error": "полос от 1 до 15"}, 400)
        try:
            lat, lon = float(field["lat"]), float(field["lon"])
        except (KeyError, TypeError, ValueError):
            return self._json({"error": "нужна точка"}, 400)

        span = 0.02
        roads = map_edits.load_roads(edits_tiles_dir(), lat - span, lon - span,
                                     lat + span, lon + span)
        result = map_edits.snap((lon, lat), roads)
        if result.road is None:
            return self._json({"error": "вне дороги"}, 400)
        pieces = map_edits.street_pieces(roads, result.road)

        made, failed = [], 0
        for piece in pieces:
            middle = map_edits.middle_of(piece["points"])
            if middle is None:
                continue
            spot = map_edits.snap((middle[0], middle[1]), roads)
            if spot.road is None:
                failed += 1
                continue
            new_id = map_edits.create(
                conn, "lanes", raw=list(middle), snapped=list(spot.point),
                anchor=spot.anchor, props={"lanes": lanes},
                note="улица целиком", author=self.who(),
                fingerprint_value=map_edits.fingerprint(
                    (middle[0], middle[1]), roads),
                status=map_edits.ACCEPTED)
            made.append(new_id)
        log_action(conn, None, "edit-street",
                   f"полосы {lanes} на {len(made)} кусках", who=self.who())
        conn.commit()
        # Сколько кусков НЕ получилось — говорим вслух: молчаливая половина
        # работы выглядит как сделанная целиком.
        self._json({"made": len(made), "pieces": len(pieces),
                    "failed": failed,
                    "name": (result.road.get("name") or "").strip()})

    def snap_json(self, field):
        """Магнит. Считает СЕРВЕР, а не браузер, и это не про мощность.

        Пороги посадки — часть контракта с запеканием: тайлы собирает
        build_roads.py теми же числами. Вторая реализация в JavaScript
        разошлась бы с первой молча, и разошлась бы именно там, где дорого, —
        на неоднозначных местах.

        Отдаём СПИСОК кандидатов, а не один ответ. Магнит по-прежнему не
        выбирает за человека, но «приблизьте карту» ответом не является:
        приближение не разводит две проезжие части, они физически в двадцати
        метрах. У каждого кандидата уже посчитана своя посадка — выбор не стоит
        второго запроса.
        """
        try:
            lon, lat = float(field["lon"]), float(field["lat"])
        except (KeyError, TypeError, ValueError):
            return self._json({"error": "нужны lat и lon"}, 400)
        span = 0.002
        # Палец накрывает на экране телефона метров сорок городской улицы.
        # Требовать от него точности курсора — значит требовать невозможного.
        reach = (map_edits.TOUCH_SNAP_METERS if field.get("touch")
                 else map_edits.SNAP_METERS)
        roads = map_edits.load_roads(edits_tiles_dir(), lat - span, lon - span,
                                     lat + span, lon + span)
        found = map_edits.candidates((lon, lat), roads, reach)
        result = map_edits.snap((lon, lat), roads, meters=reach,
                                prefer_node=bool(field.get("preferNode")))

        shown = found[:3]
        pad = 0.0004
        tile_points = []
        if shown:
            xs = [p[0] for item in shown for p in item["road"]["points"]]
            ys = [p[1] for item in shown for p in item["road"]["points"]]
            tile_points = map_edits.load_points(edits_tiles_dir(), min(ys) - pad, min(xs) - pad,
                                                max(ys) + pad, max(xs) + pad)

        def described(item):
            road = item["road"]
            flags = road.get("flags", 0)
            cls = road["cls"]
            # Кандидат несёт ВСЁ о дороге, а не только имя и класс. Стрелкой
            # берут улицу прямо из результата магнита — и карточка обязана
            # сразу сказать, сколько там полос и какой ширины полотно, не
            # ходя за этим вторым запросом.
            return {"cls": cls, "name": road.get("name", ""),
                    "points": road["points"], "point": list(item["point"]),
                    "meters": round(item["distance"], 1),
                    "lanes": map_edits.road_lanes_of(flags, cls),
                    "width": round(map_edits.road_width_meters(flags, cls), 1),
                    "oneWay": bool(flags & map_edits.FLAG_ONEWAY),
                    "level": 1 if flags & map_edits.FLAG_BRIDGE
                             else (-1 if flags & map_edits.FLAG_TUNNEL else 0),
                    "measured": bool(flags & map_edits.FLAG_LANES_TAGGED),
                    "drawn": bool(flags & map_edits.FLAG_HAND_DRAWN),
                    # Что сейчас нарисовано у этого куска: стрелки по сторонам и
                    # «А». Данных нет — пустые списки, и карточка так и скажет.
                    "arrows": map_edits.arrows_on(tile_points, [tuple(p) for p in road["points"]]),
                    "anchor": {"cls": road["cls"], "name": road.get("name", ""),
                               "bearing": round(item["bearing"], 1),
                               "atNode": False}}

        # Опора на id из OSM — ПОДСКАЗКА к якорю, а не замена ему. Кладём её
        # рядом с классом, именем и азимутом: воскресная сверка сначала ищет
        # дорогу по id (мгновенно и точно), и только если id исчез — прежним
        # геометрическим поиском.
        anchor = result.anchor
        if anchor is not None:
            osm_id = map_edits.identity_at(edits_tiles_dir(), (lon, lat),
                                           result.bearing_degrees)
            if osm_id:
                anchor = dict(anchor, osmId=osm_id)

        return self._json({
            "point": list(result.point) if result.road else None,
            "onRoad": result.on_road,
            "atNode": result.at_node,
            "anchor": anchor,
            # Три — потолок не от лени: четыре строки выбора за рулём панели
            # уже не читаются, а четвёртая дорога в радиусе захвата означает,
            # что человек ткнул не туда.
            "candidates": [described(item) for item in found[:3]],
            "ambiguous": len(result.ambiguous) > 0,
            "fingerprint": map_edits.fingerprint((lon, lat), roads)})

    def edit_osm(self, conn, path):
        """Нарисованная дорога файлом для редактора OSM.

        Дорога, отданная в OSM, поддерживается всем миром; наша — только нами.
        Кнопка не украшение, а способ перестать платить за поддержку в одиночку:
        отданная дорога вернётся к нам сама обычной воскресной пересборкой, и
        своя копия снимется по правилу «OSM догнал».
        """
        try:
            edit_id = int(path.split("/")[3])
        except (IndexError, ValueError):
            return self._json({"error": "номер не число"}, 400)
        edit = map_edits.by_id(conn, edit_id)
        if edit is None or edit["kind"] != "geometry":
            return self._json({"error": "это не нарисованная дорога"}, 404)
        body = map_edits.as_osm(edit)
        if not body:
            return self._json({"error": "у правки нет геометрии"}, 400)
        payload = body.encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/xml; charset=utf-8")
        self.send_header("Content-Disposition",
                         f'attachment; filename="radarmap-{edit_id}.osm"')
        self.send_header("Content-Length", str(len(payload)))
        self.send_header("Content-Security-Policy", self.CSP_STRICT)
        self.end_headers()
        self.wfile.write(payload)

    def edit_history(self, conn, path):
        """Как правка выглядела раньше.

        «Кто и когда сдвинул эту улицу» через полгода спросят обязательно, а
        восстановить это неоткуда: ручная работа — единственное в системе, что
        нельзя пересобрать из OSM.
        """
        try:
            edit_id = int(path.split("/")[3])
        except (IndexError, ValueError):
            return self._json({"error": "номер не число"}, 400)
        self._json({"history": map_edits.history(conn, edit_id)})

    def search_json(self, conn=None):
        """Поиск по СВОИМ файлам поиска — адрес `/api/address`: адреса и места.

        Имя не случайное: `/api/search` в панели уже занят поиском КАМЕР, и
        второй обработчик на том же адресе просто никогда не вызвался бы —
        маршрут разбирается сверху вниз.

        Ни ключа, ни чужого сервиса: адреса собраны нами и лежат рядом с
        тайлами. Буквы сводятся теми же правилами, что у телефона
        (map_edits.fold), а принятые правки, ещё не доехавшие до файлов, тоже
        находятся — модератор видит, найдётся ли только что введённое.
        """
        query = parse_qs(urlparse(self.path).query)
        text = (query.get("q") or [""])[0].strip()
        if not text:
            return self._json({"places": [], "venues": []})
        near = None
        try:
            near = (float(query["lat"][0]), float(query["lon"][0]))
        except (KeyError, IndexError, ValueError):
            near = None
        houses, venue_extras = map_edits.accepted_address_extras(conn) if conn is not None else ([], [])
        found = map_edits.search_addresses(edits_tiles_dir(), text, near=near, extra=houses)
        venues = map_edits.search_venues(edits_tiles_dir(), text, near=near)
        for item in venue_extras:
            if map_edits.matches(text, item["name"], *item["alts"], *item["olds"]):
                venues.append(item)
        self._json({"places": [
            {"title": f"{item['street']}, {item['house']}",
             "lat": item["lat"], "lon": item["lon"], "own": bool(item.get("own"))} for item in found],
            "venues": [{"title": item["name"] or item["kindName"], "kind": item["kind"],
                        "kindName": item["kindName"], "lat": item["lat"], "lon": item["lon"],
                        "ref": item["ref"], "by": item.get("by", ""), "own": bool(item.get("own"))}
                       for item in venues[:8]]})

    def venues_json(self, conn):
        """Места файлов поиска в рамке карты — слой «Места» конструктора."""
        box = self._bbox()
        if box is None:
            return self._json({"error": "нужна рамка карты"}, 400)
        self._json({"venues": map_edits.venues_in_box(edits_tiles_dir(), *box),
                    "kinds": {str(k): v for k, v in map_edits.VENUE_KIND_NAMES.items()}})

    def houses_json(self):
        """Номера домов файлов поиска в рамке — подписи для инструмента «Адрес»."""
        box = self._bbox()
        if box is None:
            return self._json({"error": "нужна рамка карты"}, 400)
        self._json({"houses": map_edits.houses_in_box(edits_tiles_dir(), *box, limit=1200)})

    def address_near_json(self, conn):
        """Улицы рядом с точкой и адрес, который у дома уже есть."""
        query = parse_qs(urlparse(self.path).query)
        try:
            lat, lon = float(query["lat"][0]), float(query["lon"][0])
        except (KeyError, IndexError, ValueError):
            return self._json({"error": "нужна точка"}, 400)
        tiles = edits_tiles_dir()
        pad = 25.0 / map_edits.LAT_METERS
        nearby = map_edits.houses_in_box(tiles, lat - pad, lon - pad * 1.4, lat + pad, lon + pad * 1.4, limit=200)
        nearby.sort(key=lambda h: map_edits.meters_between((lon, lat), (h["lon"], h["lat"])))
        existing = None
        if nearby and map_edits.meters_between((lon, lat), (nearby[0]["lon"], nearby[0]["lat"])) <= 18.0:
            existing = nearby[0]
        streets = map_edits.streets_near(tiles, (lon, lat))
        # Название из запроса водителя («Лабзак») — какая из ближних улиц ему отвечает по правилам телефона.
        wanted = (query.get("q") or [""])[0].strip()
        match = next((item["name"] for item in streets if wanted and map_edits.matches(wanted, item["name"])), None)
        self._json({"streets": streets, "existing": existing, "match": match})

    def address_probe_json(self, conn):
        """«Найдётся ли»: ответит ли поиск телефона на запрос адресом улицы и
        номера, которые вводит модератор."""
        query = parse_qs(urlparse(self.path).query)
        text = (query.get("q") or [""])[0].strip()
        street = (query.get("street") or [""])[0].strip()
        number = (query.get("number") or [""])[0].strip()
        point = None
        try:
            point = (float(query["lon"][0]), float(query["lat"][0]))
        except (KeyError, IndexError, ValueError):
            point = None
        if not text or not street:
            return self._json({"error": "нужны запрос и улица"}, 400)
        houses, _venues = map_edits.accepted_address_extras(conn)
        self._json(map_edits.probe_address(edits_tiles_dir(), text, street, number, point, extra=houses))

    def hint_sources(self, conn, box=None):
        """Подсказки по трекам в рамке: (движения, плотность), без решённых."""
        decided = map_edits.decided_hints(conn)
        edits = map_edits.in_bbox(conn, *box) if box else []
        return (map_edits.movement_hints(movements_path(), decided, edits, box),
                map_edits.density_hints(density_hints_path(), decided, box, edits))

    def hint_rows(self, conn, box):
        movements, density = self.hint_sources(conn, box)
        return movements[:60] + density[:60]

    def hints_json(self, conn):
        box = self._bbox()
        if box is None:
            return self._json({"error": "нужна рамка карты"}, 400)
        movements, density = self.hint_sources(conn, box)
        self._json({"movements": movements[:300], "density": density[:300]})

    def density_json(self):
        """Плотность проездов для подложки «Где ездят»."""
        box = self._bbox()
        if box is None:
            return self._json({"error": "нужна рамка карты"}, 400)
        cells, meters, skipped = map_edits.density_cells(density_dir(), *box)
        self._json({"cells": cells, "cellMeters": meters, "skipped": skipped})

    def hint_decide_json(self, conn, field):
        """Решение по подсказке: отказ запоминается, и подсказка не возвращается."""
        try:
            map_edits.decide_hint(conn, field.get("key"), field.get("kind"), field.get("verdict"),
                                  author=self.who(), note=field.get("note") or "")
        except ValueError as problem:
            return self._json({"error": str(problem)}, 400)
        log_action(conn, None, "hint-" + str(field.get("verdict")), str(field.get("key"))[:120], who=self.who())
        conn.commit()
        self._json({"ok": True})

    def geocode_json(self):
        """Поиск адреса — ЧЕРЕЗ СВОЙ сервер, а не из браузера.

        Геокодер Яндекса в JS-API работает через JSONP: он подгружает с чужого
        хоста СКРИПТ, а не данные, и ответ исполняется как код. Разрешить это в
        CSP панели значило бы открыть выполнение чужого кода на странице, где
        лежит сессия модератора, — ради строки поиска. Здесь запрос уходит с
        сервера, обратно приходит JSON, и ключ карты остаётся на сервере.
        """
        query = parse_qs(urlparse(self.path).query)
        text = (query.get("q") or [""])[0].strip()
        if not text:
            return self._json({"places": []})
        answer, code = yandex_geocode(text, self._bbox())
        self._json(answer, code)

    def points_json(self, conn):
        """Обстановка для подложки схемы: из тайлов и своя из правок.

        Панель обязана показывать ТО ЖЕ, что увидит водитель, а без обстановки
        схема — половина картинки: дорога есть, а перекрёсток на ней ничем не
        отличается от прямого участка.

        Своя обстановка идёт РЯДОМ с тайловой и помечена отдельно: модератор
        должен видеть, что из этого уже уехало на телефоны, а что ещё лежит в
        панели и ждёт публикации.
        """
        box = self._bbox()
        if box is None:
            return self._json({"error": "нужна рамка карты"}, 400)
        south, west, north, east = box
        from_tiles = map_edits.load_points(edits_tiles_dir(), *box)
        mine = []
        for edit in map_edits.in_bbox(conn, *box):
            if edit["kind"] != "point":
                continue
            code = (edit["props"] or {}).get("point")
            if code:
                mine.append({"kind": code, "point": edit["geom"],
                             "id": edit["id"], "mine": True})
        self._json({"points": from_tiles[:1500] + mine})

    def todo_segments(self, conn, box, who):
        """Непроверенные участки кадра — от магистралей к мелким улицам."""
        if box[2] - box[0] > SEG_MIN_ZOOM_SPAN:
            return []
        south, west, north, east = box
        states = map_edits.segments_with_state(conn, segment_world(conn, box), time.time())
        conn.commit()
        inside = [s for s in states if s["box"][2] >= south and s["box"][0] <= north
                  and s["box"][3] >= west and s["box"][1] <= east]
        waiting = map_edits.todo_segments(inside, who)
        taken_by_others = sum(1 for s in inside if s["state"] == map_edits.SEG_TAKEN and s["who"] != who)
        return {"items": [{"key": s["key"], "name": s["name"], "cls": s["cls"], "meters": s["length"],
                           "state": s["state"], "point": list(s["middle"]),
                           "heading": map_edits.heading_words(s["lines"][0])} for s in waiting],
                "left": len(waiting), "others": taken_by_others}

    def todo_json(self, conn):
        """Что делать дальше в видимой рамке.

        Панель обязана отвечать на этот вопрос сама. Пустой экран карты — это
        вопрос «а где работать?», на который модератор отвечает своей памятью,
        а она кончается на третьем сеансе.
        """
        box = self._bbox()
        if box is None:
            return self._json({"error": "нужна рамка карты"}, 400)
        roads = map_edits.load_roads(edits_tiles_dir(), *box)
        edits = map_edits.in_bbox(conn, *box)
        map_edits.ensure_tables(conn)
        who = self.who()
        drafts = [e for e in edits if e["status"] == map_edits.DRAFT]
        # Ждущие второго модератора — только чужие: свой черновик «Ваши»,
        # чужой нечего просить «открыть и сохранить» — его подтверждают.
        waiting_ids = {int(row["target"]) for row in conn.execute(
            "SELECT target FROM approvals WHERE kind = 'edit_accept' AND decision IS NULL AND author != ?",
            (who,))}
        mine = [e for e in drafts if e["author"] == who and e["id"] not in waiting_ids]
        waiting = [e for e in drafts if e["id"] in waiting_ids and e["author"] != who]
        drawn = [(sum(p[0] for p in e["geom"]) / len(e["geom"]),
                  sum(p[1] for p in e["geom"]) / len(e["geom"])) for e in edits
                 if e["kind"] == "area" and (e["props"] or {}).get("area") == map_edits.AREA_JUNCTION
                 and e["status"] != map_edits.WITHDRAWN]
        self._json({
            # Что последняя сборка не положила на дорогу — первой строкой: это
            # работа, которая иначе молча пропала бы.
            "failed": [{"id": e["id"], "kind": e["kind"], "reason": e["build_reason"],
                        "point": (e["draw"] or {}).get("point")} for e in map_edits.not_laid(conn)],
            # Узлы — с запасом вокруг кадра: на зуме улиц центр большой развязки
            # часто лежит за краем экрана, а сама клякса — в нём.
            "limits": limit_doubts(padded(box, 0.004)),
            "junctions": map_edits.junction_queue(edits_tiles_dir(), *padded(box, 0.006),
                                                  reviewed=map_edits.junction_reviews(conn),
                                                  drawn=drawn),
            "lanes": map_edits.todo(roads, edits),
            # Подходы без стрелок: пара вопросов — и раскладка готова (lane_ml).
            "arrows": lane_queue_in(conn, box, limit=20),
            # Сборка сама нашла, где число полос спорит со стрелками из OSM.
            "conflicts": map_edits.lane_conflict_queue(edits_tiles_dir(), *box,
                                                       reviewed=map_edits.junction_reviews(conn),
                                                       edits=edits),
            "hints": self.hint_rows(conn, box),
            "misses": map_edits.miss_queue(conn, time.time(), map_edits.decided_hints(conn), box),
            "segments": self.todo_segments(conn, box, who),
            # Черновики — тоже работа: начал и не закончил. Их в очереди
            # ставим первыми, потому что забытый черновик не едет никуда.
            "drafts": [{"id": e["id"], "kind": e["kind"], "point": (e["draw"] or {}).get("point") or e["geom"]}
                       for e in mine],
            "waiting": [{"id": e["id"], "kind": e["kind"], "author": e["author"],
                         "point": (e["draw"] or {}).get("point") or e["geom"]}
                        for e in waiting],
        })

    def edit_save_json(self, conn, field):
        """Создать или поправить. Статус выше «принято» отсюда не ставится:
        публикует владелец со своей машины, и панель этого не умеет."""
        kind = field.get("kind")
        if kind not in map_edits.KINDS:
            return self._json({"error": "неизвестный вид правки"}, 400)
        status = field.get("status", map_edits.DRAFT)
        if status not in (map_edits.DRAFT, map_edits.ACCEPTED):
            return self._json({"error": "панель не публикует"}, 400)
        geom, raw_point = field.get("geom"), field.get("raw")
        if not (isinstance(geom, list) and isinstance(raw_point, list)):
            return self._json({"error": "нужна геометрия"}, 400)
        props = field.get("props") or {}
        problem = (map_edits.route_props_problem(kind, props)
                   or map_edits.limit_props_problem(kind, props)
                   or map_edits.new_props_problem(kind, props, geom))
        if problem:
            return self._json({"error": problem}, 400)
        if kind == "area" and (field.get("props") or {}).get("area") == map_edits.AREA_JUNCTION:
            problem = map_edits.ring_problem(geom)
            if problem:
                return self._json({"error": problem}, 400)

        edit_id, version = field.get("id"), field.get("version")
        needs_second = kind == "remove" and status == map_edits.ACCEPTED and two_hands()
        if needs_second:
            status = map_edits.DRAFT
        if edit_id is None:
            new_id = map_edits.create(
                conn, kind, raw=raw_point, snapped=geom,
                anchor=field.get("anchor"), props=field.get("props") or {},
                note=str(field.get("note") or ""),
                # Автор — ВОШЕДШИЙ, а не то, что прислал браузер. Строка из
                # тела запроса подписывала бы правку любым именем, и журнал
                # врал бы именно там, где на него полагаются.
                author=self.who(),
                fingerprint_value=field.get("fingerprint"), status=status)
            log_action(conn, None, "edit-create", f"{kind} #{new_id}", who=self.who())
            if needs_second:
                request_approval(conn, "edit_accept", new_id, self.who())
            conn.commit()
            return self._json({"id": new_id, "version": 1, "approval": needs_second})
        if not isinstance(version, int):
            return self._json({"error": "нужна версия"}, 409)
        ok = map_edits.update(conn, int(edit_id), version, status=status,
                              geom=geom, raw=raw_point,
                              anchor=field.get("anchor"),
                              props=field.get("props") or {},
                              note=str(field.get("note") or ""))
        if not ok:
            return self._json({"error": "правку изменили в другом окне"}, 409)
        log_action(conn, None, "edit-save", f"{kind} #{edit_id}", who=self.who())
        conn.commit()
        self._json({"id": int(edit_id), "version": version + 1})

    def approval_action(self, conn, field):
        """Второй модератор подтверждает или отклоняет. Автор своё подтвердить
        не может — иначе правило двух рук было бы одной рукой."""
        try:
            approval_id = int(field("id"))
        except ValueError:
            return
        decision = field("decision")
        row = conn.execute("SELECT * FROM approvals WHERE id = ? AND decision IS NULL",
                           (approval_id,)).fetchone()
        if not row or decision not in ("approve", "reject"):
            return
        who = self.who()
        if decision == "approve" and row["author"] == who:
            return
        if decision == "approve":
            if row["kind"] == "camera_hide":
                camera_id = int(row["target"])
                hide_camera_now(conn, camera_id, who)
                self.resolve_reports(conn, camera_id, RESOLVED_DONE)
            elif row["kind"] == "edit_accept":
                edit = map_edits.by_id(conn, int(row["target"]))
                if edit and edit["status"] == map_edits.DRAFT:
                    map_edits.update(conn, edit["id"], edit["version"], status=map_edits.ACCEPTED,
                                     geom=edit["geom"], raw=edit["raw"], anchor=edit["anchor"],
                                     props=edit["props"], note=edit["note"] or "")
        elif row["kind"] == "edit_accept":
            edit = map_edits.by_id(conn, int(row["target"]))
            if edit and edit["status"] == map_edits.DRAFT:
                map_edits.withdraw(conn, edit["id"], edit["version"])
        conn.execute("UPDATE approvals SET decision = ?, decided_by = ?, decided_at = ? WHERE id = ?",
                     (decision, who, time.time(), approval_id))
        log_action(conn, int(row["target"]) if row["kind"] == "camera_hide" else None,
                   "approval_" + decision, f"{APPROVAL_NAMES.get(row['kind'], row['kind'])} {row['target']}",
                   who=who)
        conn.commit()

    def limit_json(self):
        """Какой лимит сейчас у водителей в этой точке — для карточки правки."""
        import limits_lookup
        query = parse_qs(urlparse(self.path).query)
        try:
            lat, lon = float(query["lat"][0]), float(query["lon"][0])
            bearing = float(query["bearing"][0]) if query.get("bearing") else None
        except (KeyError, IndexError, ValueError):
            return self._json({"error": "нужна точка"}, 400)
        try:
            segments = limits_lookup.load_segments(LIMITS_PATH)
        except (OSError, ValueError):
            return self._json({"limit": None, "note": "данных лимитов на сервере нет"})
        found = limits_lookup.limit_at(segments, lon, lat, bearing)
        return self._json({"limit": found[0], "cls": found[1]} if found else {"limit": None})

    def preview_start_json(self, data):
        """Собрать квартал с правками. Рамка — видимая часть карты; потолок
        размера держит модуль (не больше 9 тайлов)."""
        try:
            box = (float(data["south"]), float(data["west"]), float(data["north"]), float(data["east"]))
        except (KeyError, TypeError, ValueError):
            return self._json({"error": "нужна рамка карты"}, 400)
        build_roads_py = os.path.join(WORK_DIR, "build_roads.py")
        if not os.path.isfile(build_roads_py):
            return self._json({"error": "сборки дорог на этом сервере нет"}, 503)
        jobs = preview_jobs()
        jobs.cleanup()
        items, skipped = preview_items(export_edits()["items"], data.get("drafts"),
                                       data.get("hidden"))
        try:
            token = jobs.start(box, items, WORK_DIR, build_roads_py)
        except (ValueError, RuntimeError) as error:
            return self._json({"error": str(error), "busy": isinstance(error, preview_busy())}, 409)
        self._json({"token": token, "skipped": skipped})

    def preview_tile(self, path):
        """Тайл предпросмотра: собранный — из сборки, остальные — из выпуска.
        Токен и числа строго проверяет модуль; путь из URL в файл не идёт."""
        parts = path.split("/")
        try:
            token, z, x, y = parts[2], int(parts[3]), int(parts[4]), int(parts[5][:-len(".mvt")])
        except (IndexError, ValueError):
            return self._send(404, page("/", "Не найдено", ""))
        found = preview_jobs().tile_path(token, z, x, y) or release_tile_path(z, x, y)
        if not found:
            self.send_response(204)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        with open(found, "rb") as handle:
            blob = handle.read()
        self.send_response(200)
        self.send_header("Content-Type", "application/vnd.mapbox-vector-tile")
        self.send_header("Content-Length", str(len(blob)))
        self.send_header("Cache-Control", "private, max-age=600")
        self.end_headers()
        self.wfile.write(blob)

    def camera_act_json(self, conn, data):
        """Решение по камере без перезагрузки страницы — для списка с картой и
        конструктора. Та же логика, что у формы /cameras/act."""
        action = str(data.get("action") or "")
        if action not in ("hide", "restore", "reject", "resolve", "snooze"):
            return self._json({"error": "неизвестное действие"}, 400)
        try:
            camera_id = int(data["id"])
        except (KeyError, TypeError, ValueError):
            return self._json({"error": "нужен номер камеры"}, 400)
        if camera_id not in cameras():
            return self._json({"error": "нет такой камеры"}, 404)
        values = {"camera_id": str(camera_id), "action": action}
        self.camera_action(conn, lambda name: values.get(name, ""))
        self._json({"ok": True, "pending": self.pending_count(conn),
                    "approval": action == "hide" and two_hands()})

    def junction_review_json(self, conn, field):
        """«Перекрёсток нормальный» — узел уходит из очереди кривых."""
        try:
            lon, lat = float(field["lon"]), float(field["lat"])
        except (KeyError, TypeError, ValueError):
            return self._json({"error": "нужна точка"}, 400)
        map_edits.ensure_tables(conn)
        # «Полосы и стрелки — так и есть»: спор из очереди сборки закрыт.
        lanes = field.get("what") == "lanes"
        map_edits.review_junction(conn, lon, lat, "ok", author=self.who(),
                                  key=map_edits.conflict_key(lon, lat) if lanes else None)
        log_action(conn, None, "lanes-ok" if lanes else "junction-ok", f"{lat:.5f},{lon:.5f}", who=self.who())
        conn.commit()
        self._json({"ok": True})

    def edit_withdraw_json(self, conn, field):
        try:
            edit_id, version = int(field["id"]), int(field["version"])
        except (KeyError, TypeError, ValueError):
            return self._json({"error": "нужны id и версия"}, 400)
        if not map_edits.withdraw(conn, edit_id, version):
            return self._json({"error": "правку изменили в другом окне"}, 409)
        log_action(conn, None, "edit-withdraw", f"#{edit_id}", who=self.who())
        conn.commit()
        self._json({"ok": True})

    # --- Что изменилось после пересборки OSM

    def changes_page(self, conn):
        """Очередь изменений: что автоматика сделала сама и о чём спрашивает.

        Порядок разделов — по важности, а не по времени: сверху то, что требует
        решения человека, ниже то, что уже сделано и показано просто чтобы
        видеть. Список, отсортированный по дате, заставлял бы каждый раз искать
        среди сделанного то, что ждёт.
        """
        # Баннер СНАЧАЛА, и это не порядок ради порядка. Он рассказывает, что
        # только что сделано, и держит ссылку «вернуть»; уйди страница в ранний
        # возврат раньше него — действие теряло бы и подтверждение, и отмену, а
        # модератор видел бы «сверять не с чем» и решал, что ничего не вышло.
        done = self.changes_banner()
        tiles = edits_tiles_dir()
        if not os.path.isdir(tiles):
            return page("/changes", "Что изменилось", done +
                        '<div class="empty">Тайлов не видно: RADARMAP_TILES '
                        'указывает не туда, или дороги ещё не публиковались. '
                        'Сверять правки не с чем.</div>')
        # Сверяем ВОКРУГ КАЖДОЙ правки, а не по всей земле. «Дай все дороги»
        # открывало на боевом 210 файлов и упирало панель в MemoryMax — после
        # чего она переставала отвечать вовсе.
        decisions = osm_queue.sweep(conn, tiles_dir=tiles)
        counts = osm_queue.summary(decisions)

        act = esc(u("/changes/act"))

        def button(edit, op, caption, cls=""):
            """Действие одной кнопкой, без диалога подтверждения.

            Подтверждение тормозит на каждой строке и всё равно проматывается
            не глядя. Всё, что здесь делается, обратимо: снятие возвращается,
            метка ставится заново следующей же пересборкой.
            """
            return (f'<form method="post" action="{act}" class="inline">'
                    f'<input type="hidden" name="id" value="{edit["id"]}">'
                    f'<input type="hidden" name="version" value="{edit["version"]}">'
                    f'<input type="hidden" name="op" value="{op}">'
                    f'<button class="{cls}">{esc(caption)}</button></form>')

        def past(edit):
            """Как эта правка выглядела раньше.

            Свёрнуто, а не списком под каждой строкой: очередь читают ради
            решения «принять или снять», и десять прошлых версий над этим
            решением — шум. Но открыть их надо здесь же: модератор, увидевший
            сдвиг, первым делом спрашивает, куда объект стоял до него, а
            восстановить это больше неоткуда — ручную работу не пересобрать
            из OSM.
            """
            rows = map_edits.history(conn, edit["id"])
            if not rows:
                return ""
            lines = []
            for old_row in rows:
                when = time.strftime("%d.%m.%Y %H:%M",
                                     time.localtime(old_row["at"]))
                where = old_row["geom"]
                if where and isinstance(where[0], list):
                    where = where[0]
                try:
                    spot = f"{float(where[1]):.5f}, {float(where[0]):.5f}"
                except (TypeError, ValueError, IndexError):
                    spot = "координат нет"
                who = esc(old_row["author"] or "панель")
                lines.append(f'<div class="muted">в{old_row["version"]} · '
                             f'{esc(when)} · {esc(spot)} · {who}</div>')
            return (f'<details class="past"><summary>Было раньше · '
                    f'{len(rows)}</summary>{"".join(lines)}</details>')

        def row(decision):
            edit = decision["edit"]
            spot = (edit.get("draw") or {}).get("point") or edit["geom"]
            lat, lon = spot[1], spot[0]
            shift = f' · сдвиг {decision["shift"]} м' if decision["shift"] else ""
            place = esc(u("/editor")) + f"#{lat},{lon},19"
            note = esc(edit.get("note") or "")
            # Строка обязана отвечать сама: где это, когда завели, кто и на
            # сколько сдвинулось. Раньше здесь стояло «#5 Своя геометрия», и
            # чтобы понять хоть что-то, надо было уйти на карту и вернуться —
            # на каждой строке очереди.
            where = decision.get("place") or ""
            who = (edit.get("author") or "").strip()
            when = ago(edit.get("updated") or edit.get("created") or 0)
            facts = " · ".join(part for part in (
                esc(where), esc(when), esc(who)) if part)
            actions = button(edit, "withdraw", "Снять", "ghost")
            # «Всё верно» — по МЕТКЕ, а не по вердикту этой сверки. Метку
            # ставит пересадка, и живёт она в заметке: следующая неделя может
            # не найти сдвига вовсе, а метка останется — и снять её будет
            # нечем, то есть счётчик на вкладке не обнулится никогда.
            if (osm_queue.CHECK == decision["verdict"]
                    or map_edits.CHECK_MARK in (edit.get("note") or "")):
                actions = button(edit, "confirm", "Всё верно") + actions
            return (f'<div class="chg">'
                    f'<input type="checkbox" class="pick" form="bulk" '
                    f'name="id" value="{edit["id"]}" '
                    f'data-version="{edit["version"]}" '
                    f'aria-label="выбрать правку {edit["id"]}">'
                    f'<b>#{edit["id"]}</b> '
                    f'{esc(map_edits.kind_name(edit["kind"]))}{shift} '
                    f'<a href="{place}">на карте</a>{actions}'
                    f'<div class="muted">{facts}</div>'
                    f'<div class="muted">{note}</div>{past(edit)}</div>')

        def block(title, verdict, explain):
            rows = [d for d in decisions if d["verdict"] == verdict]
            if not rows:
                return ""
            return (f'<h3>{esc(title)} · {len(rows)}</h3>'
                    f'<div class="muted">{esc(explain)}</div>'
                    + "".join(row(d) for d in rows))

        # Поиск и групповое снятие. Три правки, потерявшие опору, снимались по
        # одной; при двадцати это перестаёт быть работой и становится
        # обязанностью. Поиск — по номеру, виду и месту: очередь читают, ища
        # конкретное, а не подряд.
        tools = (
            f'<form method="post" action="{act}" id="bulk" class="bulk">'
            f'<input type="hidden" name="op" value="withdraw-many">'
            f'<input class="find" id="qfind" placeholder="Номер, вид или улица" '
            f'autocomplete="off">'
            f'<button class="ghost" id="pickall" type="button">Выбрать все</button>'
            f'<button>Снять выбранные</button>'
            f'<span class="muted" id="picked"></span></form>')

        body = (
            block("Размечено руками — решайте сами", osm_queue.LOCKED,
                  "Внутри размеченной области OSM сдвинулся, но автоматика её "
                  "не трогала: здесь разбирались руками, и переставлять эту "
                  "работу она не вправе.")
            + block("OSM догнал нас", osm_queue.CAUGHT_UP,
                    "Рядом с нашей нарисованной дорогой появилась настоящая. "
                    "Дорога, отданная в OSM, поддерживается всем миром, наша — "
                    "только нами.")
            + block("Правки, потерявшие опору", osm_queue.LOST,
                    "Дорога исчезла или уехала далеко. Автоматика вправе двигать "
                    "объект, но не вправе решать, что он больше не нужен.")
            + block("Пересажены, стоит посмотреть", osm_queue.CHECK,
                    "Подвинули сами, но сдвиг такой, что объект мог оказаться "
                    "не на той стороне.")
            + block("Пересажены молча", osm_queue.RESETTLED,
                    "Сдвиг в пределах обочины: ни полоса, ни сторона перекрёстка "
                    "от такого не меняются.")
        )
        if not body:
            return page("/changes", "Что изменилось", done +
                        f'<div class="empty">Все {counts.get(osm_queue.KEEP, 0)} '
                        'правок на месте: вокруг них в OSM ничего не '
                        'изменилось.</div>')
        return page("/changes", "Что изменилось", done + tools + body + CHANGES_JS)

    def changes_bulk(self, conn, form):
        """Снять сразу несколько правок.

        Три правки, потерявшие опору, снимались по одной; при двадцати это
        перестаёт быть работой и становится обязанностью.

        Версию каждой правки читаем ЗДЕСЬ, а не берём из формы: между
        отрисовкой страницы и нажатием кнопки правку могли изменить в другом
        окне, и групповое действие не должно быть способом обойти проверку
        версий, которая для одиночного стоит.
        """
        ids = []
        for raw in form.get("id") or []:
            try:
                ids.append(int(raw))
            except ValueError:
                continue
        done, stale = 0, 0
        for edit_id in ids[:200]:
            edit = map_edits.by_id(conn, edit_id)
            if edit is None:
                stale += 1
                continue
            if map_edits.withdraw(conn, edit_id, edit["version"]):
                log_action(conn, None, "edit-withdraw", f"#{edit_id} · пачкой", who=self.who())
                done += 1
            else:
                stale += 1
        conn.commit()
        # Возврата у пачки НЕТ, и это сказано вслух на баннере: вернуть
        # двадцать правок одной кнопкой значит уметь и снять их одной ошибкой.
        # Поштучный возврат остался — он в строке каждой снятой правки.
        self._redirect(u("/changes") + f"?done=many&n={done}&stale={stale}")

    def changes_banner(self):
        """Что только что сделали и как это отменить.

        Полоски с отменой, как на карте, здесь нет и не нужно: страница
        серверная, без JavaScript, и заводить его ради одной кнопки значило бы
        завести вторую страницу с другими правилами. Ссылка «вернуть» делает то
        же самое и переживает перезагрузку.
        """
        query = parse_qs(urlparse(self.path).query)
        op = (query.get("done") or [""])[0]
        try:
            edit_id = int((query.get("id") or ["0"])[0])
            version = int((query.get("version") or ["0"])[0])
        except ValueError:
            return ""
        if op == "withdraw" and edit_id:
            act = esc(u("/changes/act"))
            return (f'<div class="warn">Снята правка #{edit_id}. '
                    f'<form method="post" action="{act}" class="inline">'
                    f'<input type="hidden" name="id" value="{edit_id}">'
                    f'<input type="hidden" name="version" value="{version}">'
                    f'<input type="hidden" name="op" value="restore">'
                    f'<button>Вернуть</button></form></div>')
        if op == "confirm" and edit_id:
            return f'<div class="warn">Правка #{edit_id} подтверждена.</div>'
        if op == "restore" and edit_id:
            return f'<div class="warn">Правка #{edit_id} возвращена.</div>'
        if op == "many":
            done = query.get("n", ["0"])[0]
            stale = query.get("stale", ["0"])[0]
            tail = (f' Не вышло: {esc(stale)} — их изменили в другом окне.'
                    if stale not in ("0", "") else "")
            return (f'<div class="warn">Снято правок: {esc(done)}.{tail} '
                    'Вернуть можно каждую по отдельности.</div>')
        if op == "stale":
            return ('<div class="warn">Правку изменили в другом окне — '
                    'страница перечитана.</div>')
        return ""

    def changes_action(self, conn, field, form=None):
        """Снять, подтвердить или вернуть — одна строка очереди."""
        if field("op") == "withdraw-many":
            return self.changes_bulk(conn, form or {})
        try:
            edit_id, version = int(field("id")), int(field("version"))
        except ValueError:
            return self._redirect(u("/changes"))
        op = field("op")
        handlers = {"withdraw": map_edits.withdraw,
                    "confirm": map_edits.confirm,
                    "restore": map_edits.restore}
        handler = handlers.get(op)
        if handler is None:
            return self._redirect(u("/changes"))
        if not handler(conn, edit_id, version):
            # Версия устарела: правку изменили в другом окне. Молча
            # перезаписать нельзя — модератор открывает панель и с телефона,
            # и с ноутбука, и второе сохранение затёрло бы первое.
            return self._redirect(u("/changes") + "?done=stale")
        log_action(conn, None, f"changes-{op}", f"#{edit_id}", who=self.who())
        conn.commit()
        self._redirect(u("/changes") +
                       f"?done={op}&id={edit_id}&version={version + 1}")

    def camera_suggest_json(self, conn, query):
        """Подсказка вида камеры по окружению и полоса «А» на куске.

        Подсказка — не данные: ответ ничего не пишет, до базы доходит только
        то, что модератор принял и сохранил."""
        try:
            lat, lon = float(query["lat"]), float(query["lon"])
        except (KeyError, ValueError):
            return self._json({"error": "нужны lat и lon"}, 400)
        kind = query.get("type") if query.get("type") in NEW_CAMERA_TYPES else "c"
        limit = int(query["limit"]) if str(query.get("limit") or "").isdigit() else None
        facts, lane = camera_checks.facts_at(conn, edits_tiles_dir(), lat, lon, kind, limit)
        answer = camera_checks.suggest(conn, facts)
        return self._json({"chips": answer["chips"], "source": answer["source"], "status": answer["status"],
                           "busLane": {"found": lane["found"], "known": lane["known"], "source": lane["source"]},
                           "facts": {k: v for k, v in facts.items() if v is not None}})

    def camera_json(self, conn, path):
        try:
            camera_id = int(path.rsplit("/", 1)[1])
        except (IndexError, ValueError):
            return self._json({"error": "bad id"}, 400)
        details = camera_details(conn, camera_id)
        if not details:
            return self._json({"error": "no camera"}, 404)
        self._json(details)

    def move_json(self, conn, data):
        """Перенос с карты. Проверки те же, что у формы, и они ЗДЕСЬ, а не в
        браузере: клиент подсказывает пользователю, а решает сервер."""
        try:
            camera_id = int(data["id"])
            lat, lon = float(data["lat"]), float(data["lon"])
        except (KeyError, TypeError, ValueError):
            return self._json({"error": "bad fields"}, 400)
        camera = cameras().get(camera_id)
        if not camera:
            return self._json({"error": "no camera"}, 404)
        if not (37.0 <= lat <= 46.0 and 55.0 <= lon <= 74.0):
            return self._json({"error": "вне Узбекистана"}, 400)
        moved = haversine(camera["lat"], camera["lon"], lat, lon)
        if moved > MAX_MOVE_METERS:
            # Приложение такую правку всё равно отвергнет — отказываем сразу.
            return self._json({"error": f"дальше {MAX_MOVE_METERS} м"}, 400)
        now = time.time()
        conn.execute("INSERT OR REPLACE INTO overrides"
                     "(camera_id, op, lat, lon, type, note, decided_at, published_at) "
                     "VALUES(?,'move',?,?,NULL,'',?,NULL)", (camera_id, lat, lon, now))
        log_action(conn, camera_id, "move", f"{lat:.6f}, {lon:.6f}", who=self.who())
        self.resolve_reports(conn, camera_id, RESOLVED_DONE)
        conn.commit()
        self._json({"ok": True, "moved": round(moved), "pending": self.pending_count(conn)})

    def undo_json(self, conn, data):
        """Отмена свежего переноса. Правка исчезает целиком — и это же страховка
        от промаха мышью, без которой работать по сотне точек нельзя."""
        try:
            camera_id = int(data["id"])
        except (KeyError, TypeError, ValueError):
            return self._json({"error": "bad fields"}, 400)
        conn.execute("DELETE FROM overrides WHERE camera_id = ?", (camera_id,))
        log_action(conn, camera_id, "undo", who=self.who())
        conn.commit()
        camera = cameras().get(camera_id) or {}
        self._json({"ok": True, "pending": self.pending_count(conn),
                    "origin": [camera.get("lat"), camera.get("lon")]})

    def pending_count(self, conn):
        return conn.execute("SELECT COUNT(*) n FROM overrides "
                            "WHERE published_at IS NULL").fetchone()["n"]

    def cameras_page(self, conn):
        """Камеры: список слева, карта справа (14.12). Три вкладки — жалобы
        водителей, подозрительные по данным, принятые решения. Действия идут
        без перезагрузки (/api/camera/act), перенос — в конструкторе, где
        камеру тянут по карте."""
        query = parse_qs(urlparse(self.path).query)
        tab = query.get("tab", ["queue"])[0]
        queue = camera_queue(conn)
        overrides = {row["camera_id"]: row for row in conn.execute("SELECT * FROM overrides").fetchall()}
        suspects = suspect_cameras(overrides)
        tabs = (("queue", "Жалобы", len(queue)), ("suspect", "Под вопросом", len(suspects)),
                ("unclear", "Тип не уточнён", len(unclear_cameras(conn))),
                ("lens", "Уточнить объектив", len(lens_unknown_cameras(conn))),
                ("decided", "Решения", len(overrides)))
        tabs_html = '<div class="tabsrow">' + "".join(
            f'<a href="{esc(u("/cameras?tab=" + key))}" class="{"on" if key == tab else ""}">'
            f'{esc(name)} · {count}</a>' for key, name, count in tabs) + "</div>"
        items, cards = [], []
        if tab == "suspect":
            for camera_id, why in suspects[:80]:
                lat, lon = camera_point(camera_id)
                items.append({"id": camera_id, "lat": lat, "lon": lon, "tone": "warn"})
                cards.append(camera_card(camera_id, f'<span class="tag warn">{esc(why)}</span>',
                                         '<div class="muted snapnote" data-snap="1">Подбираю место на дороге…</div>',
                                         [editor_link(camera_id, lat, lon)]))
            intro = ('<div class="muted" style="margin-bottom:10px">Камеры, у которых данные '
                     'вызывают сомнение: снап лёг не на проезжую часть или куска дороги нет. '
                     'Для каждой подбирается место на оси улицы с тем же именем — проверьте '
                     'на карте и нажмите «Посадить». После публикации владелец пересоберёт '
                     'профиль дороги у перенесённых.</div>'
                     '<div class="acts" style="margin-bottom:10px"><button class="primary" id="snapall" '
                     'disabled>Посадить все совпадения по имени</button></div>')
            body = intro + ("".join(cards) or '<div class="empty">Подозрительных нет</div>')
        elif tab in ("unclear", "lens"):
            body, items, _total = refine_queue(conn, tab, query)
        elif tab == "decided":
            for camera_id, row in overrides.items():
                lat, lon = camera_point(camera_id)
                if row["op"] == "move" and row["lat"]:
                    lat, lon = row["lat"], row["lon"]
                items.append({"id": camera_id, "lat": lat, "lon": lon, "tone": "ok"})
                op = {"hide": "скрыта", "move": "перенесена", "retype": "тип изменён"}.get(row["op"], row["op"])
                state = "опубликовано" if row["published_at"] else "ждёт публикации"
                cards.append(camera_card(
                    camera_id, f'<span class="tag ok">{esc(op)}</span>',
                    f'<div class="muted">{esc(ago(row["decided_at"]))} · {state}</div>',
                    ['<button data-act="restore">Вернуть как в базе</button>',
                     editor_link(camera_id, lat, lon)]))
            body = "".join(cards) or '<div class="empty">Решений нет</div>'
        else:
            for item in queue:
                camera_id = item["camera_id"]
                lat, lon = camera_point(camera_id)
                items.append({"id": camera_id, "lat": lat, "lon": lon,
                              "tone": "bad" if item["suggest_hide"] else "warn",
                              "points": [[round(p[1], 6), round(p[0], 6)] for p in item["points"][:30]]})
                cards.append(complaint_card(item, overrides.get(camera_id), lat, lon))
            body = "".join(cards) or '<div class="empty">Нерешённых жалоб нет</div>'
        add = ('<div class="addrow"><a class="btn primary" id="addcamera" href="'
               + esc(u("/editor")) + '#41.31100,69.27900,17.0,add">＋ Поставить камеру</a>'
               '<a class="btn" id="addmark" href="' + esc(u("/editor")) + '">Тренога</a>'
               '<span class="muted">На карте — все камеры базы и живые метки. Щелчок по камере или метке — изменить.</span></div>')
        return split_page("/cameras", "Камеры", add + tabs_html + body, json.dumps(items))

    def mobile_quality(self, conn, now, days=1):
        """Качество краудсорса за окно: сколько отметок дошло до подтверждения
        и сколько было снесено. Без этих двух долей пороги (испытательный срок,
        кворум, штраф за дизлайк) настраиваются вслепую — по ощущению, что
        «вроде работает»."""
        since = now - days * 86400
        total = conn.execute("SELECT COUNT(*) FROM reports WHERE created > ?",
                             (since,)).fetchone()[0]
        if not total:
            return None
        confirmed = conn.execute(
            "SELECT COUNT(*) FROM reports r WHERE r.created > ? AND EXISTS("
            "  SELECT 1 FROM votes v WHERE v.report_id = r.id AND v.value = 1 AND v.stale = 0 "
            "  AND " + INDEPENDENT_VOTE_SQL + ")",
            (since,)).fetchone()[0]
        by_reason = dict(conn.execute(
            "SELECT COALESCE(closed, ''), COUNT(*) FROM reports WHERE created > ? "
            "GROUP BY 1", (since,)).fetchall())
        return {"total": total, "confirmed": confirmed,
                "quorum": by_reason.get("quorum", 0),
                "author": by_reason.get("author", 0),
                "moderator": by_reason.get("moderator", 0),
                "blocked": by_reason.get("blocked", 0)}

    def mobile_page(self, conn):
        mobile_act = u("/mobile/act")
        now = time.time()
        rows = conn.execute("""
            SELECT r.id, r.lat, r.lon, r.type, r.created, r.expires, r.up, r.down, r.ip,
                   r.device, r.cls,
                   (SELECT COUNT(DISTINCT v.ip) FROM votes v
                     WHERE v.report_id = r.id AND v.ip != '') AS vote_ips,
                   (SELECT COUNT(*) FROM votes v
                     WHERE v.report_id = r.id AND v.value = -1 AND v.kind = 'pass')
                     AS pass_no,
                   (SELECT COUNT(*) FROM votes v
                     WHERE v.report_id = r.id AND v.kind = 'misplaced') AS misplaced,
                   (SELECT COUNT(*) FROM reports o
                     WHERE o.ip = r.ip AND r.ip != '' AND o.created > ?) AS from_ip
            FROM reports r WHERE r.active = 1 AND r.expires > ?
            ORDER BY r.created DESC""", (now - 86400, now)).fetchall()

        quality = self.mobile_quality(conn, now)
        summary = ""
        if quality:
            share = round(100 * quality["confirmed"] / quality["total"])
            summary = (f'<div class="card"><b>За сутки:</b> отметок {quality["total"]}'
                       f' · подтверждено независимо {quality["confirmed"]} ({share}%)'
                       f' · снято кворумом {quality["quorum"]}'
                       f' · отозвано авторами {quality["author"]}'
                       f' · убрано вручную {quality["moderator"]}'
                       f' · не опубликовано (бан) {quality["blocked"]}</div>')

        blocks = conn.execute(
            "SELECT kind, value, until, note FROM blocked WHERE until > ? ORDER BY until DESC",
            (now,)).fetchall()
        blocked_html = ""
        if blocks:
            items = "".join(
                f'<div class="row"><span class="tag bad">{esc(b["kind"])}</span>'
                f'<code>{esc(b["value"])}</code>'
                f'<span class="muted">ещё {int((b["until"] - now) // 3600)} ч ·'
                f' {esc(b["note"] or "без причины")}</span>'
                f'<form method="post" action="{mobile_act}">'
                f'<input type="hidden" name="block_kind" value="{esc(b["kind"])}">'
                f'<input type="hidden" name="block_value" value="{esc(b["value"])}">'
                f'<button name="action" value="unblock">Снять</button></form></div>'
                for b in blocks)
            blocked_html = f'<div class="card"><b>Блокировки ({len(blocks)})</b>{items}</div>'

        if not rows:
            return split_page("/mobile", "Метки водителей",
                              f'<h1>Метки водителей</h1>{summary}{blocked_html}'
                              '<div class="empty">Живых отметок нет</div>')
        cards, points = [], []
        for row in rows:
            # Голоса с одного адреса — это один человек, а не кворум. Показываем
            # оба числа рядом: расхождение и есть признак накрутки.
            suspicious = (row["up"] or 0) >= 3 and (row["vote_ips"] or 0) <= 1
            # Дизлайк ПОСЛЕ реального проезда весит больше тапа из карточки:
            # человек был на месте и не увидел радара.
            pass_no = row["pass_no"] or 0
            misplaced = row["misplaced"] or 0
            from_ip = row["from_ip"] or 0
            flags = ""
            if pass_no:
                flags += (f'<span class="tag bad">проехали и не увидели: {pass_no}</span>')
            if misplaced:
                flags += f'<span class="tag bad">стоит не там: {misplaced}</span>'
            if from_ip >= 5:
                flags += f'<span class="tag bad">с этого адреса за сутки: {from_ip}</span>'
            points.append({"id": row["id"], "lat": row["lat"], "lon": row["lon"],
                           "tone": "bad" if (suspicious or pass_no or misplaced) else "warn"})
            cards.append(f"""<div class="card pick" data-id="{row['id']}">
  <div class="row"><b>{esc(row['type'] or 'radar')}</b>
    <span class="tag">+{row['up']} / −{row['down']}</span>
    <span class="tag {'bad' if suspicious else ''}">адресов среди голосов: {row['vote_ips']}</span>
    {'<span class="tag bad">похоже на накрутку</span>' if suspicious else ''}{flags}</div>
  <div class="muted">поставлена {esc(ago(row['created']))} ·
    исчезнет через {int(max(0, row['expires'] - now) // 60)} мин ·
    {esc(row['cls'] or 'класс дороги неизвестен')}</div>
  <div class="acts">
    <button class="danger" data-act="kill">Убрать с карты</button>
    <button data-act="extend">Продлить на 3 ч</button>
    <details class="more"><summary>Ещё</summary><div>
      <button class="danger" data-act="block" data-confirm="Заблокировать источник на сутки? Его живые отметки уйдут с карты.">Заблокировать источник на сутки</button>
    </div></details>
  </div></div>""")
        return split_page("/mobile", "Метки водителей",
                          f"<h1>Живые отметки · {len(rows)}</h1>{summary}{blocked_html}"
                          f"{''.join(cards)}", json.dumps(points))

    def feedback_page(self, conn):
        feedback_act = u("/feedback/act")
        rows = conn.execute("""SELECT id, message, contact, app_version, received,
                               COALESCE(status,'new') AS status, COALESCE(note,'') AS note
                               FROM feedback ORDER BY
                               (COALESCE(status,'new') = 'new') DESC, id DESC
                               LIMIT 200""").fetchall()
        if not rows:
            return page("/feedback", "Обращения", '<div class="empty">Обращений нет</div>')
        tone = {"new": "warn", "open": "", "answered": "ok"}

        cards = []
        for row in rows:
            options = "".join(
                f'<option value="{value}" {"selected" if row["status"] == value else ""}>{esc(label)}</option>'
                for value, label in (("new", "новое"), ("open", "в работе"),
                                     ("answered", "отвечено")))
            cards.append(f"""<div class="card">
  <div class="row">
    <span class="tag {tone.get(row['status'], '')}">{esc(FEEDBACK_STATUS.get(row['status'], row['status']))}</span>
    <span class="muted">{esc(ago(row['received']))} · версия {esc(row['app_version'] or '?')}</span>
  </div>
  <div style="margin:8px 0; white-space:pre-wrap">{esc(row['message'])}</div>
  <div class="muted">Контакт: {esc(row['contact'] or 'не оставлен')}</div>
  <form method="post" action="{feedback_act}" style="margin-top:6px">
    <input type="hidden" name="id" value="{row['id']}">
    <select name="status">{options}</select>
    <input name="note" value="{esc(row['note'])}" placeholder="заметка" size="24">
    <button class="primary" name="action" value="save">Сохранить</button>
  </form></div>""")
        new_count = sum(1 for row in rows if row["status"] == "new")
        return page("/feedback", "Обращения",
                    f"<h1>Обращения ({new_count} новых из {len(rows)})</h1>{''.join(cards)}")

    def usage_page(self, conn):
        """Воронка и активность. Главная цифра здесь — доля «Всегда»: без этого
        разрешения не работают ни фоновые оповещения, ни автостарт поездки,
        то есть половина продукта, и если её выдаёт меньшинство, то экран
        объяснения важнее любой новой функции."""
        now = time.time()
        window = now - 30 * DAY
        rows = conn.execute(
            "SELECT device, day, app, ios, model, location_auth, onboarded, "
            "trips, km, alerts, passes, reports FROM usage_stats WHERE received > ?",
            (window,)).fetchall()
        # Симуляторы и эмуляторы разработчика — не люди: «arm64» и
        # «Google sdk_gphone64_arm64» стояли среди моделей (14.12).
        simulated = sum(1 for row in rows if is_simulator(row["model"]))
        rows = [row for row in rows if not is_simulator(row["model"])]
        if not rows:
            return page("/usage", "Люди", '<div class="empty">Отчётов пока нет. '
                        'Они приходят раз в сутки и только с версий, где включена '
                        'отправка статистики.</div>')

        # По устройству берём ПОСЛЕДНИЙ известный статус: разрешение меняется,
        # и считать по всем строкам значило бы считать один телефон много раз.
        latest, totals = {}, {"trips": 0, "km": 0.0, "alerts": 0,
                              "passes": 0, "reports": 0}
        active_days = {}
        for row in rows:
            latest[row["device"]] = row
            for key in ("trips", "alerts", "passes", "reports"):
                totals[key] += row[key] or 0
            totals["km"] += row["km"] or 0
            active_days[row["device"]] = active_days.get(row["device"], 0) + 1

        devices = len(latest)
        onboarded = sum(1 for r in latest.values() if r["onboarded"])
        auth = {}
        versions = {}
        models = {}
        for row in latest.values():
            label = AUTH_LABELS.get(row["location_auth"] or "?", row["location_auth"])
            auth[label] = auth.get(label, 0) + 1
            versions[row["app"] or "?"] = versions.get(row["app"] or "?", 0) + 1
            models[row["model"] or "?"] = models.get(row["model"] or "?", 0) + 1
        drivers = sum(1 for d, r in latest.items() if (r["trips"] or 0) > 0)
        loyal = sum(1 for count in active_days.values() if count >= 7)

        def share(count):
            return f"{count} · {100 * count / devices:.0f}%" if devices else "0"

        always = auth.get("always", 0)
        always_tone = "t-warn" if devices and always / devices < 0.5 else ""

        def rows_of(mapping, limit=6):
            return " ".join(
                f'<span class="tag">{esc(name)}: {count}</span>'
                for name, count in sorted(mapping.items(), key=lambda kv: -kv[1])[:limit])

        return page("/usage", "Люди", f"""
<h1>Воронка за 30 дней</h1>
<div class="row">
  <div class="card" style="flex:1 1 140px"><div class="big">{devices}</div>
    <div class="muted">устройств прислали отчёт</div></div>
  <div class="card" style="flex:1 1 140px"><div class="big">{esc(share(onboarded))}</div>
    <div class="muted">прошли онбординг</div></div>
  <div class="card" style="flex:1 1 140px">
    <div class="big {always_tone}">{esc(share(always))}</div>
    <div class="muted">дали геолокацию «Всегда»</div></div>
  <div class="card" style="flex:1 1 140px"><div class="big">{esc(share(drivers))}</div>
    <div class="muted">хоть раз поехали</div></div>
  <div class="card" style="flex:1 1 140px"><div class="big">{esc(share(loyal))}</div>
    <div class="muted">пользуются неделю и дольше</div></div>
</div>
<div class="card"><div class="muted">Разрешение геолокации: {rows_of(auth)}</div>
  <div class="muted" style="margin-top:6px">Без «Всегда» не работают фоновые
  оповещения и автостарт поездки — это половина продукта.</div></div>

<h1>Чем пользуются</h1>
<div class="card"><div class="row">
  <span class="tag">поездок: {totals['trips']}</span>
  <span class="tag">километров: {totals['km']:.0f}</span>
  <span class="tag">оповещений: {totals['alerts']}</span>
  <span class="tag">проездов камер: {totals['passes']}</span>
  <span class="tag">отметок и жалоб: {totals['reports']}</span>
</div></div>

<h1>На чём</h1>
<div class="card"><div class="muted">Версии: {rows_of(versions)}</div>
  <div class="muted" style="margin-top:6px">Модели: {rows_of(models, limit=8)}</div></div>
<div class="card"><div class="muted">Ни координат, ни маршрутов, ни времени
событий здесь нет и быть не может — только счётчики за сутки. Идентификатор
ротируется раз в 30 дней.{f" Отчётов с симуляторов и эмуляторов не считали: {simulated}." if simulated else ""}</div></div>""")

    def journal_page(self, conn):
        """Журнал решений: что делали, когда и кто.

        Отдельной страницей, а не хвостом «Здоровья», и с поиском. Двадцать
        последних записей отвечают на «что было только что», а спрашивают
        обычно другое: «кто снял правку #5», «что делали с этой камерой»,
        «что происходило в прошлый вторник». По списку из двадцати строк без
        поиска на такое не ответишь.
        """
        query = parse_qs(urlparse(self.path).query)
        want = (query.get("q") or [""])[0].strip()
        try:
            limit = min(500, max(20, int((query.get("n") or ["200"])[0])))
        except ValueError:
            limit = 200

        sql = ("SELECT at, camera_id, action, detail FROM moderation_log "
               "{where} ORDER BY id DESC LIMIT ?")
        args = []
        where = ""
        if want:
            # По действию и по подробностям: там лежат и номер правки, и имя
            # человека. Поиск по номеру камеры — тем же полем, потому что
            # спрашивают «что было с 1234», а не «поле camera_id равно».
            where = "WHERE action LIKE ? OR detail LIKE ? OR camera_id = ?"
            args = [f"%{want}%", f"%{want}%", want if want.isdigit() else -1]
        rows = conn.execute(sql.format(where=where), args + [limit]).fetchall()

        def row(item):
            place = ""
            if item["camera_id"]:
                link = esc(u("/map")) + f'#{item["camera_id"]}'
                place = (f' · <a href="{link}">камера '
                         f'{esc(camera_title(item["camera_id"]))}</a>')
            elif item["detail"] and "#" in item["detail"]:
                # Ссылка на правку: номер лежит в подробностях как «#5».
                number = item["detail"].split("#", 1)[1].split()[0].strip(" ·,")
                if number.isdigit():
                    link = esc(u("/editor")) + f"?edit={number}"
                    place = f' · <a href="{link}">правка #{esc(number)}</a>'
            when = time.strftime("%d.%m.%Y %H:%M", time.localtime(item["at"]))
            return (f'<div class="chg"><b>{esc(action_label(item["action"]))}</b>'
                    f'<span class="muted">{esc(when)}{place} · '
                    f'{esc(human_detail(item["detail"]))}</span></div>')

        found = "".join(row(item) for item in rows)
        if not found:
            found = ('<div class="empty">Ничего не нашлось. Попробуйте номер '
                     'правки, имя человека или вид действия.</div>')
        act = esc(u("/journal"))
        tools = (f'<form method="get" action="{act}" class="bulk">'
                 f'<input class="find" name="q" value="{esc(want)}" '
                 f'placeholder="Номер правки, имя, действие" autocomplete="off">'
                 f'<button>Искать</button>'
                 f'<span class="muted">записей: {len(rows)}</span></form>')
        return page("/journal", "Журнал", tools + found)

    def health_block(self, conn):
        """Неделя и последние решения — блоком внизу «Пульта»: отдельная
        вкладка «Здоровье» дублировала его (14.12)."""
        now = time.time()

        def count(sql, args=()):
            return conn.execute(sql, args).fetchone()[0]

        crashes = hangs = 0
        for (payload,) in conn.execute(
                "SELECT payload FROM metrics WHERE kind = 'diagnostic' AND received > ?",
                (now - 7 * DAY,)):
            try:
                data = json.loads(payload)
            except ValueError:
                continue
            crashes += len(data.get("crashDiagnostics") or [])
            hangs += len(data.get("hangDiagnostics") or [])

        try:
            db_size = os.path.getsize(DB_PATH) / 1e6
        except OSError:
            db_size = 0
        base = len(cameras())
        traffic_url = esc(u("/traffic"))
        return f"""
<h2>Неделя</h2>
<div class="card"><div class="row">
  <span class="tag {'bad' if crashes else 'ok'}">падений приложения: {crashes}</span>
  <span class="tag {'warn' if hangs else 'ok'}">зависаний: {hangs}</span>
  <span class="tag">устройств с метриками: {count(
      "SELECT COUNT(DISTINCT device) FROM metrics WHERE received > ?", (now - 7 * DAY,))}</span>
  <span class="tag">жалоб на камеры: {count(
      "SELECT COUNT(*) FROM camera_reports WHERE received > ?", (now - 7 * DAY,))}</span>
  <span class="tag">отметок водителей: {count(
      "SELECT COUNT(*) FROM reports WHERE created > ?", (now - 7 * DAY,))}</span>
  <span class="tag">обращений: {count(
      "SELECT COUNT(*) FROM feedback WHERE received > ?", (now - 7 * DAY,))}</span>
</div>
<div class="muted" style="margin-top:8px">База камер на сервере: {base} точек · reports.db {db_size:.1f} МБ ·
  <a href="{traffic_url}">{esc(traffic_summary(now))}</a> ·
  <a href="{esc(u("/release"))}">ждёт выкатки: решений {count("SELECT COUNT(*) FROM overrides WHERE published_at IS NULL")}</a> ·
  <a href="{esc(u("/journal"))}">журнал решений →</a></div></div>"""


# --- Пробки: плотность данных (27.E) ---------------------------------------
#
# Сколько кусков следа и рёбер пришло за последний час по городам и сколько из
# них подтверждено для слоя. Только счётчики: в traffic.db нет ни устройств,
# ни поездок, а панель не показывает ни координат рёбер, ни кусков.

def traffic_area(lat, lon):
    """Город ребра, а дальше CITY_RADIUS_KM от крупного — «трасса · город»:
    километры в имени дробили бы трассу на десятки строк."""
    if telegram_publish is None:
        return f"{lat:.1f}, {lon:.1f}"
    name, km = telegram_publish.nearest_city(lat, lon)
    return name if km <= telegram_publish.CITY_RADIUS_KM else f"трасса · {name}"


def traffic_density(now=None, path=None):
    """(строки плотности, None) или (None, почему нет данных)."""
    if traffic_build is None:
        return None, "сбор пробок на сервере не включён"
    path = path or TRAFFIC_DB_PATH
    if not os.path.exists(path):
        return None, "пробки ещё не собирались"
    now = now or time.time()
    try:
        # Только чтение: сборщик пишет сюда каждые 2 минуты.
        conn = sqlite3.connect(f"file:{path}?mode=ro", uri=True, timeout=5)
        try:
            return traffic_build.density(conn, now, traffic_area), None
        finally:
            conn.close()
    except sqlite3.Error as error:
        return None, f"traffic.db не читается: {error}"


def traffic_summary(now=None):
    """Одна строка для «Здоровья»."""
    rows, problem = traffic_density(now)
    if rows is None:
        return problem
    pieces = sum(r["pieces"] for r in rows)
    published = sum(r["published"] for r in rows)
    ready = sum(1 for r in rows if r["pieces"] >= traffic_build.CITY_READY_PIECES_PER_HOUR)
    return f"пробки за час: кусков {pieces}, рёбер в слое {published}, готовых городов {ready}"


def traffic_page(now=None):
    rows, problem = traffic_density(now)
    if rows is None:
        return page("/traffic", "Пробки", f'<div class="empty">{esc(problem)}</div>')
    tb = traffic_build
    ready_at = tb.CITY_READY_PIECES_PER_HOUR

    def line(r):
        coverage = f"{100 * r['published'] / r['seen']:.0f}%" if r["seen"] else "—"
        tone = "ok" if r["pieces"] >= ready_at else ("warn" if r["pieces"] else "")
        return (f'<div class="card"><div class="row"><b>{esc(r["area"])}</b>'
                f'<span class="tag {tone}">кусков за час: {r["pieces"]} / {ready_at}</span>'
                f'<span class="tag">рёбер видно: {r["seen"]}</span>'
                f'<span class="tag">в слое сейчас: {r["published"]}</span>'
                f'<span class="tag">медленно и пробка: {r["slow"]}</span>'
                f'<span class="tag">«обычно» в этот час: {r["typical"]}</span>'
                f'<span class="tag">покрытие: {coverage}</span></div></div>')

    body = "".join(line(r) for r in rows) or '<div class="empty">За последний час данных нет</div>'
    window = tb.SAMPLE_WINDOW // 60
    return page("/traffic", "Пробки", f"""
<h1>Пробки: данные за последний час</h1>
{body}
<div class="card"><div class="muted">
  <b>В слое</b> — ребро, которое за {window} мин прошли насквозь не меньше
  {tb.MIN_SOURCES} разных источников (now.json, правило сборщика); <b>покрытие</b> —
  его доля среди рёбер, на которые лёг хоть один кусок. <b>«Обычно»</b> —
  рёбра файла текущего часа: не меньше {tb.TYPICAL_MIN_PIECES} эффективных
  кусков и двое водителей одновременно.</div>
  <div class="muted" style="margin-top:6px"><b>Готов</b> — город, где за час
  приходит не меньше {ready_at} кусков (~15 в каждом окне, около трёх машин
  всё время в пути). Ниже порога пустая карта не значит «свободно»: набор
  несёт только медленные рёбра. Порог — для решений (подпись «пробки»,
  маршруты с пробками на MLD), телефоны его не видят: каждое ребро и так
  публикуется только с двумя свидетелями.</div>
  <div class="muted" style="margin-top:6px">Ни устройств, ни поездок, ни
  координат здесь нет — только счётчики по городам.</div></div>""")


# --- Повороты: подсказки «налево нельзя» по следам водителей (89) ----------
#
# В OSM часто нет «налево нельзя»: граф разрешает поворот, а водители его не
# делают. traffic_build.turn_hints находит такие места по счётчикам выходов
# подхода (только счётчики и номер дня — ни устройств, ни адресов, ни времени
# проезда); решает человек. «Запретить» — большой штраф в графе стенда MLD
# (TURN_BAN_PENALTY, traffic_speeds.banned_turns), а не запрет: если другого
# пути нет, маршрут проедет. «Разрешено» — больше не предлагается.
# Подтверждённое выгружается для правки OSM (/turns/osm, /turns.geojson) —
# правят люди.

MANEUVER_TITLE = {"straight": "прямо", "right": "направо", "left": "налево", "uturn": "разворот"}
TURN_OSM_RESTRICTION = {"left": "no_left_turn", "uturn": "no_u_turn"}
TURN_DECISIONS = ("ban", "allow", "later")


def maneuver_title(angle):
    if angle is None or traffic_build is None:
        return "?"
    return MANEUVER_TITLE[traffic_build.maneuver(angle)]


def turn_decided(conn, now):
    """Тройки, которые не предлагать: запрещённые, разрешённые и отложенные до
    срока. Таблицы ещё нет (init_db не запускался) — решений нет."""
    try:
        rows = conn.execute("SELECT u, v, w, decision, until FROM turn_decisions").fetchall()
    except sqlite3.OperationalError:
        return frozenset()
    return frozenset((r[0], r[1], r[2]) for r in rows if r[3] != "later" or r[4] > now)


def turn_queue(conn, now=None, path=None):
    """(подсказки, None) или (None, почему нет данных): traffic.db только
    чтением, без решённых."""
    if traffic_build is None or not hasattr(traffic_build, "turn_hints"):
        return None, "сбор пробок на сервере не включён или устарел"
    path = path or TRAFFIC_DB_PATH
    if not os.path.exists(path):
        return None, "пробки ещё не собирались"
    now = now or time.time()
    try:
        tconn = sqlite3.connect(f"file:{path}?mode=ro", uri=True, timeout=5)
        try:
            return traffic_build.turn_hints(tconn, now, turn_decided(conn, now)), None
        finally:
            tconn.close()
    except sqlite3.Error as error:
        return None, f"traffic.db не читается: {error}"


def _turn_ray(origin, point, length=46.0):
    """Конец луча длиной length от origin в сторону point на схеме (x — восток,
    y — вниз, то есть на юг)."""
    if not origin or not point or None in origin or None in point:
        return None
    x = (point[1] - origin[1]) * 111_320.0 * math.cos(math.radians(origin[0]))
    y = (point[0] - origin[0]) * 111_320.0
    norm = math.hypot(x, y)
    if norm < 0.5:
        return None
    return (round(x / norm * length, 1), round(-y / norm * length, 1))


def _turn_line(ray, colour, label, dashed=False):
    dash = ' stroke-dasharray="6 5"' if dashed else ""
    return (f'<line x1="0" y1="0" x2="{ray[0]}" y2="{ray[1]}" stroke="{colour}" '
            f'stroke-width="4" stroke-linecap="round"{dash}/>'
            f'<text x="{ray[0] * 1.2:.1f}" y="{ray[1] * 1.2 + 4:.1f}" fill="{colour}" '
            f'font-size="11" text-anchor="middle">{label}</text>')


def turn_svg(item):
    """Схема перекрёстка без карты и без чужих источников (CSP панели): серый —
    подход, зелёные — куда уходят (с числом проездов), красный пунктир —
    поворот, которым никто не воспользовался. Север сверху."""
    at = item.get("at")
    parts = []
    came = _turn_ray(at, item.get("came"))
    if came:
        parts.append(f'<line x1="{came[0]}" y1="{came[1]}" x2="0" y2="0" stroke="#8ea0bb" '
                     f'stroke-width="6" stroke-linecap="round"/>')
    for exit_ in item.get("taken") or []:
        ray = _turn_ray(at, exit_.get("to"))
        if ray:
            parts.append(_turn_line(ray, "#38e58c", int(exit_["n"])))
    ray = _turn_ray(at, item.get("to"))
    if ray:
        parts.append(_turn_line(ray, "#ff4560", 0, dashed=True))
    parts.append('<circle cx="0" cy="0" r="5" fill="#e8ecf3"/>')
    return (f'<svg viewBox="-64 -64 128 128" width="128" height="128" role="img" '
            f'aria-label="схема перекрёстка" style="float:right;margin:0 0 6px 10px">'
            f'{"".join(parts)}</svg>')


def turn_bans(conn):
    try:
        return [dict(row) for row in conn.execute(
            "SELECT * FROM turn_decisions WHERE decision = 'ban' ORDER BY decided_at DESC, u, v, w")]
    except sqlite3.OperationalError:
        return []


def turn_ban_usage(bans, path=None):
    """Сколько раз по запрещённому повороту проехали после решения — по тем же
    счётчикам traffic.db. Нет базы или сборщик старый — пусто."""
    path = path or TRAFFIC_DB_PATH
    if not bans or traffic_build is None or not hasattr(traffic_build, "turn_usage") or not os.path.exists(path):
        return {}
    try:
        tconn = sqlite3.connect(f"file:{path}?mode=ro", uri=True, timeout=5)
        try:
            return traffic_build.turn_usage(tconn, [(b["u"], b["v"], b["w"], traffic_build.day_number(b["decided_at"]))
                                                    for b in bans])
        finally:
            tconn.close()
    except sqlite3.Error:
        return {}


def _turn_form(key, buttons, note=True):
    fields = "".join(f'<input type="hidden" name="{name}" value="{value}">'
                     for name, value in zip("uvw", key))
    note_field = ('<input type="text" name="note" placeholder="заметка (необязательно)" maxlength="200">'
                  if note else "")
    return f'<form method="post" action="{esc(u("/turns/act"))}">{fields}{note_field}{buttons}</form>'


def turns_page(conn, now=None):
    now = now or time.time()
    items, problem = turn_queue(conn, now)
    rule = ""
    if traffic_build is not None and hasattr(traffic_build, "turn_hints"):
        tc_ = traffic_build.tc
        rule = (f'Подход к перекрёстку проехали не меньше {tc_.TURN_HINT_MIN_PASSES} раз за '
                f'{tc_.TURN_HINT_MIN_DAYS}+ разных дней из последних {tc_.TURN_HINT_DAYS}, граф '
                f'разрешает поворот, выезд — проезжая дорога (на неё въезжают с других подходов), '
                f'а налево или на разворот отсюда не ушёл никто. ')
    intro = (f'<div class="card"><b>Повороты</b> — где в OSM, похоже, нет «налево нельзя». {rule}'
             f'<b>Запретить</b> — штраф в графе маршрутов (не запрет: без другого пути маршрут '
             f'проедет), <b>Разрешено</b> — больше не предлагать, <b>Отложить</b> — вернуть через '
             f'месяц. Знак проверьте по снимку или панораме, прежде чем решать. '
             f'<a href="{esc(u("/turns/osm"))}">Запрещённые — для правки OSM</a></div>')
    if items is None:
        queue = f'<div class="empty">{esc(problem)}</div>'
        items = []
    else:
        cards = []
        for item in items:
            at = item.get("at") or (None, None)
            key = (item["u"], item["v"], item["w"])
            taken = ", ".join(f'{maneuver_title(e.get("angle"))} {e["n"]}' for e in item["taken"])
            buttons = ('<button class="danger" name="action" value="ban">Запретить</button>'
                       '<button name="action" value="allow">Разрешено</button>'
                       '<button name="action" value="later">Отложить</button>')
            cards.append(f"""<div class="card">{turn_svg(item)}
  <div class="row"><b>{esc(MANEUVER_TITLE.get(item['kind'], item['kind']))}</b>
    <span class="tag bad">0 из {item['passes']}</span>
    <span class="tag">дней {item['days']}</span>
    <span class="tag">угол {item['angle']}°</span>
    {osm_link(at[0], at[1])}
    <a class="map" target="_blank" rel="noopener" href="https://www.openstreetmap.org/node/{item['v']}">узел OSM</a></div>
  <div class="muted">Куда уходят с подхода: {esc(taken or '—')}. На этот выезд с других
    подходов — {item['exit_passes']} проездов за {item['exit_days']} дн.
    Тройка <code>{item['u']},{item['v']},{item['w']}</code>.</div>
  {_turn_form(key, buttons)}<div style="clear:both"></div></div>""")
        queue = "".join(cards) or '<div class="empty">Подозрительных поворотов нет</div>'
    bans = turn_bans(conn)
    usage = turn_ban_usage(bans)

    def used(b):
        n = usage.get((b["u"], b["v"], b["w"])) or 0
        return (f'<span class="tag warn">после запрета повернули {n} раз — проверьте знак</span>'
                if n else "")

    confirmed = "".join(f"""<div class="card"><div class="row">
    <b>{esc(MANEUVER_TITLE.get(b['kind'], b['kind']) or 'поворот')}</b>
    <span class="tag">{esc(time.strftime('%d.%m.%Y', time.localtime(b['decided_at'])))}</span>
    {used(b)}
    {osm_link(b['lat'], b['lon'])}
    <span class="muted">{esc(b['note'] or '')}</span></div>
  {_turn_form((b['u'], b['v'], b['w']), '<button name="action" value="undo">Снять запрет</button>', note=False)}
  </div>""" for b in bans)
    return page("/turns", "Повороты", f"""{intro}
<h1>Ждут решения ({len(items)})</h1>{queue}
<h1>Запрещено ({len(bans)})</h1>{confirmed or '<div class="empty">Пока ничего</div>'}""")


def turn_action(conn, field, who=""):
    """Решение модератора. ban/allow/later — только для тройки, которая сейчас
    в очереди: чужая строка в таблице решений попала бы в граф. undo снимает
    запрет — тройка вернётся в очередь, если подозрение живо."""
    try:
        key = (int(field("u")), int(field("v")), int(field("w")))
    except ValueError:
        return
    action = field("action")
    note = field("note")[:200]
    now = time.time()
    detail = f"{key[0]},{key[1]},{key[2]} {note}".strip()
    if action == "undo":
        conn.execute("DELETE FROM turn_decisions WHERE u = ? AND v = ? AND w = ?", key)
        log_action(conn, None, "turn_undo", detail, who=who)
        conn.commit()
        return
    if action not in TURN_DECISIONS:
        return
    items, _ = turn_queue(conn, now)
    item = next((i for i in items or () if (i["u"], i["v"], i["w"]) == key), None)
    if item is None:
        return
    at = item.get("at") or (None, None)
    came = item.get("came") or (None, None)
    to = item.get("to") or (None, None)
    until = now + traffic_build.tc.TURN_HINT_SNOOZE_DAYS * DAY if action == "later" else 0
    conn.execute(
        """INSERT OR REPLACE INTO turn_decisions(u, v, w, decision, until, kind, angle, lat, lon,
               from_lat, from_lon, to_lat, to_lon, note, decided_at, who)
           VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
        key + (action, until, item["kind"], item["angle"], at[0], at[1], came[0], came[1],
               to[0], to[1], note, now, who))
    log_action(conn, None, f"turn_{action}", detail, who=who)
    conn.commit()


def turns_osm_page(conn):
    """Запрещённые повороты — для правки OSM руками: узел «через», ссылки на
    карту и редактор, какое отношение поставить. Правки в OSM делают люди и
    только после проверки знака."""
    bans = turn_bans(conn)
    rows = []
    for b in bans:
        kind = b["kind"] or "left"
        rows.append(f"""<div class="card"><div class="row">
    <b>{esc(MANEUVER_TITLE.get(kind, kind))}</b>
    <code>type=restriction + restriction={esc(TURN_OSM_RESTRICTION.get(kind, 'no_left_turn'))}</code>
    {osm_link(b['lat'], b['lon'])}
    <a class="map" target="_blank" rel="noopener" href="https://www.openstreetmap.org/node/{b['v']}">узел {b['v']}</a>
    <a class="map" target="_blank" rel="noopener" href="https://www.openstreetmap.org/edit?node={b['v']}">править в iD</a></div>
  <div class="muted">from — путь через узел {b['u']}, via — узел {b['v']}, to — путь через
    узел {b['w']}. {esc(b['note'] or '')}</div></div>""")
    body = "".join(rows) or '<div class="empty">Запрещённых поворотов нет</div>'
    return page("/turns", "Повороты для OSM", f"""<div class="card"><b>Для правки OSM.</b>
Каждый запрет — отношение <code>type=restriction</code>: from — путь подхода, via — узел
перекрёстка, to — путь выезда. Ставьте его после проверки знака (снимок, панорама, выезд
на место); в нашем графе штраф уже стоит. <a href="{esc(u("/turns.geojson"))}">GeoJSON</a> —
линии «откуда → через → куда» для слоя в JOSM.</div>
<h1>Запрещено ({len(bans)})</h1>{body}""")


def turns_geojson(conn):
    """FeatureCollection запрещённых поворотов: линия откуда → через → куда,
    свойства — тройка узлов, вид, отношение OSM, ссылка на узел, заметка."""
    features = []
    for b in turn_bans(conn):
        points = ((b["from_lon"], b["from_lat"]), (b["lon"], b["lat"]), (b["to_lon"], b["to_lat"]))
        coords = [[lon, lat] for lon, lat in points if lon is not None and lat is not None]
        if len(coords) < 2:
            continue
        kind = b["kind"] or "left"
        features.append({"type": "Feature",
                         "geometry": {"type": "LineString", "coordinates": coords},
                         "properties": {"from_node": b["u"], "via_node": b["v"], "to_node": b["w"],
                                        "kind": kind,
                                        "restriction": TURN_OSM_RESTRICTION.get(kind, "no_left_turn"),
                                        "osm": f"https://www.openstreetmap.org/node/{b['v']}",
                                        "note": b["note"] or ""}})
    return {"type": "FeatureCollection", "features": features}


# --- Пульт состояния ------------------------------------------------------
#
# Проверки делает server/status.py по крону; страница только читает его
# отчёт и историю. Сама она в сеть не ходит: пульт, который тормозит или
# падает, когда тормозит сеть, бесполезен ровно тогда, когда нужен.
# Очередь перекрёстков (junction_worklist.py) — пересчитывается воскресной
# сборкой; первая очередь хранится рядом как отсчёт прогресса.
WORKLIST_PATH = os.environ.get("RADARMAP_WORKLIST", "/opt/radarmap/work/junction_worklist.json")
WORKLIST_FIRST_PATH = os.environ.get("RADARMAP_WORKLIST_FIRST",
                                     "/opt/radarmap/work/junction_worklist_first.json")


def _load_worklist(path):
    try:
        with open(path, encoding="utf-8") as handle:
            rows = json.load(handle)
    except (OSError, ValueError):
        return None
    return rows if isinstance(rows, list) else None


def worklist_progress(first, current):
    """(сколько из первой очереди уже не в очереди, сколько было) — по месту, ±60 м."""
    if not first:
        return 0, 0
    def key(row):
        return (round(row["lat"] / 0.0005), round(row["lon"] / 0.0007))
    left = {key(row) for row in current or []}
    done = sum(1 for row in first
               if not any((key(row)[0] + dy, key(row)[1] + dx) in left
                          for dy in (-1, 0, 1) for dx in (-1, 0, 1)))
    return done, len(first)


def junctions_page():
    rows = _load_worklist(WORKLIST_PATH)
    if rows is None:
        return page("/junctions", "Перекрёстки", f"""
<h1>Перекрёстки</h1><div class="card"><a href="{esc(u("/junctions/turns"))}">Перекрёстки без
запретов поворотов</a> — можно ли там налево и на разворот.</div>
<div class="card muted">Очередь ещё не посчитана: её строит
воскресная сборка (<code>update_roads.sh</code> → <code>junction_worklist.py</code>).</div>""")
    done, total = worklist_progress(_load_worklist(WORKLIST_FIRST_PATH), rows)

    def links(row):
        spot = f'{row["lat"]},{row["lon"]},19'
        osm = f'map=19/{row["lat"]}/{row["lon"]}'
        return (f'<a href="{esc(u("/editor"))}#{spot}">конструктор</a> · '
                f'<a href="https://www.openstreetmap.org/edit?editor=id#{osm}" target="_blank" rel="noopener">iD</a> · '
                f'<a href="https://rapideditor.org/edit#{osm}" target="_blank" rel="noopener">RapiD</a>')
    body = "".join(
        f'<div class="card"><div class="row"><b>{i}. {esc(" × ".join(row.get("names", [])[:3]) or "без названий")}</b>'
        f'<span class="tag">вес {esc(row.get("score"))}</span></div>'
        f'<div class="muted">{esc("; ".join(row.get("missing", [])))}</div>'
        f'<div>{links(row)}</div></div>'
        for i, row in enumerate(rows[:100], 1))
    return page("/junctions", "Перекрёстки", f"""
<h1>Перекрёстки: что дорисовать</h1>
<div class="card"><a href="{esc(u("/junctions/turns"))}">Перекрёстки без запретов поворотов</a>
— можно ли там налево и на разворот: ответ уходит в маршруты.</div>
<div class="card"><div class="row">
  <span class="tag">в очереди: {len(rows)}</span>
  <span class="tag {'ok' if done else ''}">из первой очереди готово: {done} из {total}</span>
</div><div class="muted">Сверху — где ездят больше всего и данных меньше всего.
В OSM (iD/RapiD) — только по снимкам Bing или Esri: полосы, <code>turn:lanes</code>,
переходы, островки. Google и Яндекс как источник нельзя. Что не ложится в OSM —
в конструкторе. Правка доезжает до карты воскресной сборкой.</div></div>
{body}""")


# --- Перекрёстки без запретов (91) ------------------------------------------
#
# Аудит 88: у 325 из 415 крупных перекрёстков Ташкента в OSM нет ни одного
# запрета поворота, а наши маршруты ведут там налево. Карточки строит
# route_patches.py cards на маке (выгрузка + маршруты аудита), сюда файл
# привозит владелец. «Нельзя» — правка turn_ban в map_edits: ежемесячная
# сборка графа забирает её чтением и ставит relation в граф. «Можно» — манёвр
# проверен. Сами в OSM ничего не пишем.
JUNCTION_TURNS_PATH = os.environ.get(
    "RADARMAP_JUNCTION_TURNS",
    os.path.join(os.path.dirname(os.path.abspath(__file__)), "review", "junction_turns.json"))
JUNCTION_PAGE = 20
MOVE_WORDS = {"left": "налево", "uturn": "разворот"}
# Откуда едут — по азимуту движения: едут на север — значит с юга.
COMPASS_FROM = ("с юга", "с юго-запада", "с запада", "с северо-запада",
                "с севера", "с северо-востока", "с востока", "с юго-востока")


def load_junction_cards(path=None):
    try:
        with open(path or JUNCTION_TURNS_PATH, encoding="utf-8") as handle:
            payload = json.load(handle)
    except (OSError, ValueError):
        return None
    cards = payload.get("cards") if isinstance(payload, dict) else None
    return payload if isinstance(cards, list) else None


def _ray(bearing, length):
    rad = math.radians(bearing)
    return round(math.sin(rad) * length, 1), round(-math.cos(rad) * length, 1)


def junction_svg(card, move):
    """Схема манёвра без карты: серые — ветви перекрёстка, синий — откуда
    едем, красный пунктир — куда спрашиваем. Север сверху."""
    parts = []
    for arm in card.get("arms") or []:
        x, y = _ray(arm, 40)
        parts.append(f'<line x1="0" y1="0" x2="{x}" y2="{y}" stroke="#3a4558" stroke-width="7" '
                     f'stroke-linecap="round"/>')
    fx, fy = _ray((move["from_bearing"] + 180) % 360, 40)
    parts.append(f'<line x1="{fx}" y1="{fy}" x2="0" y2="0" stroke="#4aa8ff" stroke-width="5" '
                 f'stroke-linecap="round"/>')
    tx, ty = _ray(move["to_bearing"], 40)
    parts.append(f'<line x1="0" y1="0" x2="{tx}" y2="{ty}" stroke="#ff4560" stroke-width="4" '
                 f'stroke-dasharray="6 5" stroke-linecap="round"/>')
    parts.append('<circle cx="0" cy="0" r="4" fill="#e8ecf3"/>')
    return (f'<svg viewBox="-48 -48 96 96" width="76" height="76" role="img" aria-label="схема манёвра" '
            f'style="float:left;margin:0 10px 4px 0">{"".join(parts)}</svg>')


def yandex_links(lat, lon, heading):
    """Внешние ссылки: спутник и панорама Яндекса. Для НАШЕГО графа — можно;
    для правки OSM Яндекс как источник нельзя."""
    sat = f"https://yandex.ru/maps/?ll={lon}%2C{lat}&z=19&l=sat"
    pano = (f"https://yandex.ru/maps/?ll={lon}%2C{lat}&z=18&l=stv%2Csta"
            f"&panorama%5Bpoint%5D={lon}%2C{lat}&panorama%5Bdirection%5D={int(heading) % 360}%2C0")
    return (f'<a class="map" target="_blank" rel="noopener" href="{esc(sat)}">спутник Яндекса</a> · '
            f'<a class="map" target="_blank" rel="noopener" href="{esc(pano)}">панорама</a>')


def _move_form(card, move, answered):
    act = esc(u("/junctions/turns/act"))
    hidden = (f'<input type="hidden" name="junction" value="{esc(card["key"])}">'
              f'<input type="hidden" name="move" value="{esc(move["key"])}">')
    if answered:
        return (f'<form method="post" action="{act}" class="inline">{hidden}'
                f'<button name="answer" value="undo" class="ghost">Отменить ответ</button></form>')
    options = "".join(f'<option value="{esc(k)}">{esc(v)}</option>' for k, v in map_edits.EVIDENCE.items())
    return (f'<form method="post" action="{act}">{hidden}'
            f'<select name="evidence" aria-label="чем проверено">{options}</select> '
            f'<input type="text" name="note" placeholder="заметка" maxlength="200"> '
            f'<button name="answer" value="allowed">Можно</button>'
            f'<button name="answer" value="banned" class="danger">Нельзя</button></form>')


def junction_turns_page(conn, query=None):
    query = query or {}
    payload = load_junction_cards()
    head = ('<h1>Перекрёстки без запретов</h1><div class="card">У большинства крупных '
            'перекрёстков Ташкента в OSM нет ни одного запрета поворота, и маршрут ведёт налево '
            'там, где на деле может стоять знак. Проверьте по спутнику и панораме: можно ли с этого '
            'подхода налево или на разворот. <b>Нельзя</b> — запрет в графе маршрутов со следующей '
            'сборки графа — она идёт раз в месяц (это наша правка, в OSM ничего не уходит). <b>Можно</b> — манёвр '
            'проверен. Сверху — где наши маршруты поворачивают налево.</div>')
    if payload is None:
        return page("/junctions", "Перекрёстки без запретов", head +
                    '<div class="empty">Карточек нет: файл review/junction_turns.json строится на маке '
                    '(route_patches.py cards) и привозится на сервер владельцем.</div>')
    map_edits.ensure_tables(conn)
    answers = map_edits.route_checks(conn)
    cards = payload["cards"]

    def open_moves(card):
        return [m for m in card["moves"] if m["key"] not in answers]
    show_all = query.get("all") == "1"
    pending = [c for c in cards if open_moves(c)]
    shown = cards if show_all else pending
    try:
        start = max(0, int(query.get("from") or 0))
    except ValueError:
        start = 0
    done_moves = sum(1 for c in cards for m in c["moves"] if m["key"] in answers)
    total_moves = sum(len(c["moves"]) for c in cards)
    banned = sum(1 for a in answers.values() if a["answer"] == "banned")
    summary = (f'<div class="card"><div class="row"><span class="tag">перекрёстков: {len(cards)}</span>'
               f'<span class="tag">ждут ответа: {len(pending)}</span>'
               f'<span class="tag {"ok" if done_moves else ""}">манёвров проверено: {done_moves} из {total_moves}</span>'
               f'<span class="tag {"bad" if banned else ""}">запретов: {banned}</span></div>'
               f'<div class="muted">Карточки от {esc(payload.get("built", "?"))} '
               f'{esc(payload.get("source", ""))}. '
               f'<a href="{esc(u("/junctions/turns?all=1" if not show_all else "/junctions/turns"))}">'
               f'{"только ждущие" if show_all else "показать и проверенные"}</a></div></div>')
    blocks = []
    for card in shown[start:start + JUNCTION_PAGE]:
        lat, lon = card["at"]
        tags = []
        if card.get("route_lefts"):
            tags.append(f'<span class="tag warn">наши маршруты здесь налево: {card["route_lefts"]}</span>')
        if card.get("signal"):
            tags.append('<span class="tag">светофор</span>')
        if card.get("divided"):
            tags.append('<span class="tag">разделительная</span>')
        rows = []
        for move in card["moves"]:
            answer = answers.get(move["key"])
            side = COMPASS_FROM[int((move["from_bearing"] % 360 + 22.5) // 45) % 8]
            target = f' на «{esc(move["to_street"])}»' if move.get("to_street") and move["kind"] == "left" else ""
            what = (f'{esc(side)}{" по «" + esc(move["from_street"]) + "»" if move.get("from_street") else ""} — '
                    f'<b>{MOVE_WORDS.get(move["kind"], move["kind"])}</b>{target}')
            routes = f' <span class="tag warn">в маршрутах: {move["routes"]}</span>' if move.get("routes") else ""
            state = ""
            if answer:
                word = "нельзя — запрет в графе" if answer["answer"] == "banned" else "можно"
                cls = "bad" if answer["answer"] == "banned" else "ok"
                state = (f' <span class="tag {cls}">{word}</span> <span class="muted">'
                         f'{esc(map_edits.EVIDENCE.get(answer["evidence"], ""))} · {esc(answer["author"] or "")} · '
                         f'{esc(ago(answer["at"]))}</span>')
            via = move["pts"][1] if len(move.get("pts") or []) > 1 else card["at"]
            rows.append(f'<div class="chg">{junction_svg(card, move)}<div style="flex:1 1 260px">'
                        f'<div>{what}{routes}{state}</div>'
                        f'<div class="muted">{yandex_links(via[0], via[1], move["from_bearing"])}</div>'
                        f'{_move_form(card, move, bool(answer))}</div></div>')
        blocks.append(f'<div class="card"><div class="row"><b>{card.get("rank", "")}. '
                      f'{esc(" × ".join(card.get("streets", [])[:3]) or "без названий")}</b>{"".join(tags)}'
                      f'{osm_link(lat, lon, "OSM")}</div>{"".join(rows)}</div>')
    more = ""
    if start + JUNCTION_PAGE < len(shown):
        nxt = u(f"/junctions/turns?from={start + JUNCTION_PAGE}" + ("&all=1" if show_all else ""))
        more = f'<div class="card"><a href="{esc(nxt)}">Дальше — ещё {len(shown) - start - JUNCTION_PAGE}</a></div>'
    body = "".join(blocks) or '<div class="empty">Все манёвры проверены</div>'
    return page("/junctions", "Перекрёстки без запретов", head + summary + body + more)


def junction_turn_action(conn, field, who=""):
    """Ответ на манёвр. Только для манёвра из файла карточек: путь узлов из
    формы в граф не идёт — правка берёт путь и координаты из карточки."""
    payload = load_junction_cards()
    if payload is None:
        return "карточек нет"
    card = next((c for c in payload["cards"] if c.get("key") == field("junction")), None)
    move = next((m for m in (card or {}).get("moves", []) if m.get("key") == field("move")), None)
    if move is None:
        return "манёвра нет в карточках"
    map_edits.ensure_tables(conn)
    answer = field("answer")
    detail = f"{card['key']} {move['kind']} {move['key']}"
    if answer == "undo":
        map_edits.undo_move(conn, move["key"])
        log_action(conn, None, "junction_undo", detail, who=who)
        conn.commit()
        return None
    try:
        edit_id = map_edits.answer_move(conn, card, move, answer, field("evidence"), field("note")[:200], who)
    except ValueError as error:
        return str(error)
    log_action(conn, None, f"junction_{answer}", detail + (f" → правка #{edit_id}" if edit_id else ""), who=who)
    conn.commit()
    return None


STATUS_JSON = os.environ.get("RADARMAP_STATUS", "/opt/radarmap/api/status.json")
STATUS_DB = os.environ.get("RADARMAP_STATUS_DB", "/opt/radarmap/api/status.db")
STATUS_RANK = {"ok": 0, "idle": 0, "warn": 1, "bad": 2}
STATUS_WORD = {"ok": "работает", "idle": "нет данных", "warn": "внимание", "bad": "сломано"}


def status_history(now, days=7, buckets_per_day=4):
    """check_id → список худших состояний по корзинам (старые слева)."""
    span = DAY // buckets_per_day
    count = days * buckets_per_day
    start = now - count * span
    strips = {}
    if not os.path.exists(STATUS_DB):
        return strips
    conn = sqlite3.connect("file:%s?mode=ro" % STATUS_DB, uri=True, timeout=5)
    try:
        rows = conn.execute("SELECT at, check_id, state FROM history WHERE at >= ?",
                            (start,)).fetchall()
    except sqlite3.Error:
        rows = []
    finally:
        conn.close()
    for at, check_id, state in rows:
        cells = strips.setdefault(check_id, [None] * count)
        slot = min(count - 1, int((at - start) // span))
        if cells[slot] is None or STATUS_RANK.get(state, 0) > STATUS_RANK.get(cells[slot], 0):
            cells[slot] = state
    return strips


LOAD_TITLES = (("api", "API"), ("osrm", "Маршруты"), ("tiles", "Тайлы карты"),
               ("data", "Файлы данных"), ("traffic", "Пробки"))


def load_history(now, hours=24):
    """Группа → почасовые корзины (запросов, сбоев, худший p95 мс) за сутки, старые слева."""
    start = now - hours * 3600
    out = {}
    if not os.path.exists(STATUS_DB):
        return out
    conn = sqlite3.connect("file:%s?mode=ro" % STATUS_DB, uri=True, timeout=5)
    try:
        rows = conn.execute("SELECT at, grp, n, failed, p95_ms FROM load WHERE at >= ? AND grp != ''",
                            (start,)).fetchall()
    except sqlite3.Error:
        rows = []
    finally:
        conn.close()
    for at, grp, n, failed, p95 in rows:
        cells = out.setdefault(grp, [[0, 0, None] for _ in range(hours)])
        cell = cells[min(hours - 1, int((at - start) // 3600))]
        cell[0] += n or 0
        cell[1] += failed or 0
        if p95 is not None:
            cell[2] = max(cell[2] or 0, p95)
    return out


def load_card(now):
    """Нагрузка за сутки: запросы по часам, сбои красным, худшая задержка сервиса."""
    history = load_history(now)
    if not history:
        return ('<div class="card"><b>Нагрузка за сутки</b> <span class="muted">— журнал nginx '
                'radarmap_timing ещё не пишется или пуст</span></div>')
    rows = []
    for grp, title in LOAD_TITLES:
        cells = history.get(grp)
        if not cells:
            continue
        top = max(1, max(c[0] for c in cells))
        bars = "".join(
            f'<span title="{c[0]} запр., сбоев {c[1]}" style="display:inline-block;width:6px;'
            f'height:{2 + int(16 * c[0] / top)}px;margin-right:1px;vertical-align:bottom;border-radius:1px;'
            f'background:{"var(--bad)" if c[1] else "var(--ok)"};opacity:{1 if c[0] else .25}"></span>'
            for c in cells)
        total = sum(c[0] for c in cells)
        failed = sum(c[1] for c in cells)
        worst = max((c[2] for c in cells if c[2] is not None), default=None)
        share = f"{100 * failed / total:.1f} %" if total else "—"
        p95 = f"{worst} мс" if worst is not None else "—"
        rows.append(f'<tr><td>{esc(title)}</td><td>{bars}</td><td>{total}</td>'
                    f'<td class="{"t-bad" if failed else ""}">{failed} ({share})</td><td>{p95}</td></tr>')
    return ('<div class="card"><b>Нагрузка за сутки</b> <span class="muted">— по часам; красное — '
            'были ошибки; задержка — худший p95 сервиса за час (только API и маршруты)</span>'
            '<table><tr><th>Группа</th><th>Запросы по часам</th><th>Всего</th><th>Ошибок</th>'
            f'<th>p95 сервиса</th></tr>{"".join(rows)}</table></div>')


# Пункты пульта по смыслу: сначала то, что прямо касается водителей.
STATUS_GROUPS = (
    ("Для водителей", ("api", "cameras", "osrm", "limits", "overrides", "config", "delivery")),
    ("Карта", ("roads", "mvt", "omt")),
    ("Данные и сервисы", ("traffic", "registry", "search_patch", "hotspots", "weather_alerts", "weather_today", "crowd")),
    ("Сервер", ("load", "capacity", "disk", "backup", "cert")),
)
# Старые названия из status.py, пока он не обновлён на сервере.
STATUS_TITLES = {"roads": "Дороги (поиск, привязка, конструктор)"}


def status_page(now=None, extra=""):
    now = now or time.time()
    try:
        with open(STATUS_JSON) as f:
            report = json.load(f)
    except (OSError, ValueError):
        return page("/status", "Пульт", '''<h1>Пульт</h1>
<div class="empty">Проверка состояния сервера ещё не запускалась —
здесь появятся API, маршруты, база камер и место на диске.</div>''' + extra)
    strips = status_history(now)
    age_min = (now - report.get("at", 0)) / 60
    stale = age_min > 15
    checks = report.get("checks", [])
    by_id = {c.get("id"): c for c in checks}
    problems = [c for c in checks if c.get("state") in ("warn", "bad")]
    overall = "bad" if stale else report.get("overall", "bad")
    if stale:
        verdict = "Пульт не обновляется — проверьте крон status.py на сервере"
    elif not problems:
        verdict = "Всё работает"
    else:
        verdict = "Требует внимания: " + ", ".join(
            STATUS_TITLES.get(c.get("id"), c.get("title", "")).lower() for c in
            sorted(problems, key=lambda c: -STATUS_RANK.get(c.get("state"), 0)))
    head = (f'<h1>Пульт</h1><div class="card pulse-head"><div class="row">'
            f'<span class="tag {esc(overall)}">{esc(STATUS_WORD.get(overall, overall))}</span>'
            f'<b>{esc(verdict)}</b><span class="muted">проверено {int(age_min)} мин назад, тем же путём, что телефон</span>'
            f'</div></div>')

    def strip(check_id):
        cells = strips.get(check_id) or []
        seen = [c for c in cells if c]
        if not seen:
            return ""
        share = 100 * sum(1 for c in seen if STATUS_RANK.get(c, 0) == 0) // len(seen)
        colour = {"ok": "var(--ok)", "idle": "var(--text-3)", "warn": "#d39a00", "bad": "var(--bad)"}
        bars = "".join(f'<i style="background:{colour.get(c, "var(--stroke)")};opacity:{1 if c else .3}"></i>'
                       for c in cells)
        return (f'<div class="pulse-strip" title="последние 7 дней, по 6 часов">{bars}'
                f'<span>{share}% недели в норме</span></div>')

    def card(check):
        state = check.get("state", "bad")
        cid = check.get("id", "")
        title = STATUS_TITLES.get(cid, check.get("title", cid))
        details = "".join(f'<li>{esc(d)}</li>' for d in check.get("details") or [])
        details = f'<ul class="pulse-details">{details}</ul>' if details else ""
        # Пояснение «чем грозит» — только когда сломано. На «внимании» оно
        # читалось как авария, которой нет (владелец, 14.12).
        meaning = check.get("meaning", "")
        if state == "bad" and meaning:
            meaning = f'<div class="pulse-risk"><b>Чем грозит водителям:</b> {esc(meaning)}</div>'
        elif meaning:
            meaning = f'<details class="pulse-more"><summary>Зачем это</summary><div class="muted">{esc(meaning)}</div></details>'
        summary = check.get("summary", "").replace("→ publish_overrides.sh", "→ раздел «Выкатка»")
        return (f'<div class="card pulse pulse-{esc(state)}"><div class="row">'
                f'<span class="tag {esc(state)}">{esc(STATUS_WORD.get(state, state))}</span>'
                f'<b>{esc(title)}</b><span class="muted">{esc(summary)}</span></div>'
                f'{details}{meaning}{strip(cid)}</div>')

    sections = []
    used = set()
    for name, ids in STATUS_GROUPS:
        group = [by_id[i] for i in ids if i in by_id]
        used.update(ids)
        if not group:
            continue
        group.sort(key=lambda c: -STATUS_RANK.get(c.get("state"), 0))
        sections.append(f'<h2>{esc(name)}</h2>' + "".join(card(c) for c in group))
    rest = [c for c in checks if c.get("id") not in used]
    if rest:
        sections.append('<h2>Прочее</h2>' + "".join(card(c) for c in rest))
    return page("/status", "Пульт", head + "".join(sections) + '<h2>Нагрузка за сутки</h2>' + load_card(now) + extra)


def export_route_patches_readonly(path=None):
    """Правки маршрута для сборки графа на маке. База открывается ТОЛЬКО
    чтением (mode=ro) и до init_db: сборка забирает правки по ssh и ничего не
    пишет на сервер. Таблицы ещё нет — правок нет."""
    conn = sqlite3.connect(f"file:{path or DB_PATH}?mode=ro", uri=True, timeout=5)
    conn.row_factory = sqlite3.Row
    try:
        return map_edits.export_route_patches(conn)
    except sqlite3.OperationalError:
        return {"version": 1, "updatedAt": time.strftime("%Y-%m-%d"), "items": []}
    finally:
        conn.close()


def main():
    if "--export-route-patches" in sys.argv:
        print(json.dumps(export_route_patches_readonly(), ensure_ascii=False, separators=(",", ":")))
        return
    init_db()
    ensure_api_tables()
    if "--ingest-build-report" in sys.argv:
        # --ingest-build-report <файл edits_report.json> — отчёт сборки карты
        # про каждую правку: легла или нет и почему.
        index = sys.argv.index("--ingest-build-report")
        if len(sys.argv) <= index + 1:
            print(json.dumps({"error": "нужен путь к edits_report.json"}, ensure_ascii=False))
            raise SystemExit(2)
        conn = db()
        try:
            with open(sys.argv[index + 1], encoding="utf-8") as handle:
                answer = ingest_build_report(conn, json.load(handle))
        except (OSError, ValueError) as error:
            print(json.dumps({"error": f"отчёт не принят: {error}"}, ensure_ascii=False))
            raise SystemExit(1)
        finally:
            conn.close()
        print(json.dumps(answer, ensure_ascii=False))
        return
    if "--export" in sys.argv:
        index = sys.argv.index("--export")
        version = int(sys.argv[index + 1]) if len(sys.argv) > index + 1 else 1
        print(json.dumps(export_overrides(version), ensure_ascii=False, separators=(",", ":")))
        return
    if "--sweep" in sys.argv:
        index = sys.argv.index("--sweep")
        tiles = sys.argv[index + 1] if len(sys.argv) > index + 1 else edits_tiles_dir()
        print(sweep_edits(tiles))
        return
    if "--export-camera-additions" in sys.argv:
        conn = db()
        try:
            init_db()
            items = export_camera_additions(conn)
        finally:
            conn.close()
        print(json.dumps({"version": 1, "items": items}, ensure_ascii=False))
        return
    for flag in ("--release-heartbeat", "--release-next", "--release-report", "--release-finish",
                 "--release-map-built"):
        if flag in sys.argv:
            init_db()
            conn = db()
            try:
                raw = "" if flag in ("--release-heartbeat", "--release-next") else sys.stdin.read()
                body = json.loads(raw) if raw.strip() else {}
                if flag == "--release-heartbeat":
                    meta_set(conn, "runner_seen", time.time())
                    conn.commit()
                    answer = {"ok": True}
                elif flag == "--release-next":
                    meta_set(conn, "runner_seen", time.time())
                    answer = {"release": release_next(conn)}
                elif flag == "--release-report":
                    answer = release_report(conn, body)
                elif flag == "--release-map-built":
                    answer = release_map_built(conn, int(body["release"]))
                else:
                    answer = {"state": release_finish(conn, int(body["release"]))}
            except (ValueError, KeyError, TypeError) as error:
                answer = {"error": str(error)}
            finally:
                conn.close()
            print(json.dumps(answer, ensure_ascii=False))
            return
    if "--export-camera-edits" in sys.argv:
        conn = db()
        try:
            init_db()
            rows = conn.execute("SELECT * FROM camera_edits WHERE status = 'pending' ORDER BY camera_id").fetchall()
            items = [dict(row) for row in rows]
        finally:
            conn.close()
        print(json.dumps({"version": 1, "items": items}, ensure_ascii=False))
        return
    if "--mark-camera-edits" in sys.argv:
        at = sys.argv.index("--mark-camera-edits")
        version = int(sys.argv[at + 1])
        conn = db()
        try:
            for value in sys.argv[at + 2:]:
                conn.execute("UPDATE camera_edits SET status = 'released', base_version = ? "
                             "WHERE camera_id = ? AND status = 'pending'", (version, int(value)))
            conn.commit()
        finally:
            conn.close()
        return
    if "--mark-camera-additions" in sys.argv:
        # --mark-camera-additions <версия базы> <id>:<id в базе> ...
        at = sys.argv.index("--mark-camera-additions")
        version = int(sys.argv[at + 1])
        conn = db()
        try:
            for pair in sys.argv[at + 2:]:
                add_id, base_id = (int(x) for x in pair.split(":"))
                conn.execute("UPDATE camera_additions SET status = 'released', base_id = ?, base_version = ?, "
                             "updated = ? WHERE id = ? AND status = 'added'", (base_id, version, time.time(), add_id))
            conn.commit()
        finally:
            conn.close()
        return
    if "--export-limit-edits" in sys.argv:
        conn = db()
        try:
            map_edits.ensure_tables(conn)
            items = map_edits.export_limit_edits(conn)
        finally:
            conn.close()
        print(json.dumps({"version": 1, "updatedAt": time.strftime("%Y-%m-%d"), "items": items},
                         ensure_ascii=False, separators=(",", ":")))
        return
    if "--export-edits" in sys.argv:
        print(json.dumps(export_edits(), ensure_ascii=False, separators=(",", ":")))
        return
    if "--set-password" in sys.argv:
        print(admin_auth.set_password_interactively())
        return
    if "--add-person" in sys.argv:
        # Пароль спрашиваем, а не берём из аргументов: командная строка видна
        # в списке процессов и остаётся в истории оболочки.
        index = sys.argv.index("--add-person")
        try:
            name = sys.argv[index + 1]
        except IndexError:
            print("нужно имя: --add-person <имя>")
            return
        import getpass
        password = getpass.getpass(f"Пароль для «{name}»: ")
        if len(password) < 12:
            print("слишком короткий пароль: не меньше двенадцати знаков")
            return
        if password != getpass.getpass("Ещё раз: "):
            print("пароли не совпали")
            return
        try:
            print(admin_auth.write_account(name, password))
        except ValueError as error:
            print(error)
        return
    if "--drop-person" in sys.argv:
        index = sys.argv.index("--drop-person")
        try:
            name = sys.argv[index + 1]
        except IndexError:
            print("нужно имя: --drop-person <имя>")
            return
        print("убран" if admin_auth.drop_account(name) else "такого нет")
        return
    if "--people" in sys.argv:
        for name in sorted(admin_auth.accounts()):
            print(name)
        return
    if "--export-search-patch" in sys.argv:
        index = sys.argv.index("--export-search-patch")
        version = int(sys.argv[index + 1]) if len(sys.argv) > index + 1 else 1
        print(map_edits.canonical_patch(export_search_patch(version)))
        return
    if "--mark-search-patch" in sys.argv:
        index = sys.argv.index("--mark-search-patch")
        like = int(sys.argv[sys.argv.index("--like") + 1]) if "--like" in sys.argv else None
        print(json.dumps({"published": mark_search_patch(int(sys.argv[index + 1]), like, "--empty" in sys.argv)}))
        return
    if "--search-patch-known-version" in sys.argv:
        conn = db()
        try:
            conn.execute("CREATE TABLE IF NOT EXISTS release_meta(key TEXT PRIMARY KEY, value TEXT)")
            print(json.dumps({"version": search_patch_known_version(conn)}))
        finally:
            conn.close()
        return
    if "--mark-published" in sys.argv:
        index = sys.argv.index("--mark-published")
        version = int(sys.argv[index + 1])
        print(f"помечено опубликованными: {mark_published(version)}")
        return
    ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()


if __name__ == "__main__":
    main()
