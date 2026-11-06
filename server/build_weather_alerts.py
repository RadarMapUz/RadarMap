#!/usr/bin/env python3
"""Официальные погодные предупреждения Узгидромета → weather/alerts.json.

`build_road_weather.py` рядом сам выводит опасность из прогноза Open-Meteo по
13 точкам; здесь — то, что объявило ведомство: гололёд, туман, пыль, ветер,
сели, лавины, с областью (полигоном), началом, концом и уровнем 1–3.

Запуск — cron на VPS (stdlib, без pip):
    11,41 * * * * python3 /opt/radarmap/api/build_weather_alerts.py >> /var/log/radarmap-weather-alerts.log 2>&1

Источник: CAP-лента Узгидромета из реестра WMO Alerting Authorities — Atom со
ссылками на CAP 1.2 XML. В самой ленте `<rights>public domain</rights>`;
«Узгидромет» называем как источник. Лента физически лежит на
meteoalert.meteoinfo.ru (сервер Росгидромета) — это внешняя зависимость, и она
может пропасть; своя карта alert.meteo.uz с января 2026 не обновляется.

Что делает: читает Atom, берёт ссылки на CAP только с хоста и каталога ленты,
разбирает каждое предупреждение (ru и uz, если есть), относит событие к нашему
виду (ice/snow/fog/wind/dust/rain/mudflow/avalanche/heat/frost/storm/other),
прореживает полигоны, выбрасывает истёкшие, снятые и заменённые и пишет один
файл. Узгидромет снимает предупреждение через Update с `expires` в прошлом (так
в ленте 06.11.2026): из семи записей «Дождь» действовала одна.

Если лента пропала. Сеть, 5xx, таймаут, HTML вместо Atom, ни одного разобранного
CAP — файл НЕ трогается и стареет сам; телефон считает файл старше 6 часов
отсутствием данных, а каждое предупреждение и в свежем файле живёт только до
своего `expires` CAP. Таймаут на отдельном CAP отменяет весь прогон: пропущенный
Cancel вернул бы снятое предупреждение. Битый документ или 404 на одном CAP —
пропускается с записью в журнал, иначе один испорченный файл в ленте заглушил
бы все остальные. Успешно пустая лента — честное «предупреждений нет».

Файл не подписан, как weather/roads.json и traffic/now.json. Ключ подписи живёт
только у владельца (ARCHITECTURE.md, правило 19), а этот файл обновляется раз в
полчаса без рук. Он допустим неподписанным, потому что не применяется молча к
чему-либо, от чего зависит безопасность: это подсказка с источником и сроком,
камеры он не трогает никак (правило 20), голос телефон собирает из своих слов
по виду события, а не из текста файла. Рубильник — подписанный пульт
(`features.weatherWarnings`).

Выход — атомарно в webroot, только если что-то изменилось (и раз в REWRITE_EVERY,
чтобы `generated` не устарел):
    {"v": 1, "source": "Узгидромет", "license": …, "generated": t, "alerts": [
      {"id", "key", "kind", "level", "certainty", "onset": t | null, "expires": t,
       "ru": {"event", "area"}, "uz": {"event", "area"} (если есть в CAP),
       "polygons": [[[lat, lon], …], …]}]}
`key` — первое сообщение цепочки Update: одно и то же предупреждение после
уточнения не должно звучать второй раз. Отбор «касается ли водителя» — на
телефоне: где он едет, сервер не узнаёт.

    python3 build_weather_alerts.py --dry-run
Тесты (без сети, на выгрузках из server/fixtures/):
    python3 -m unittest test_build_weather_alerts
"""
import argparse
import datetime
import json
import math
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ElementTree

FEED_URL = "https://meteoalert.meteoinfo.ru/uzbekistan/cap-feed/ru/atom.xml"
OUT_PATH = "/opt/radarmap/www/weather/alerts.json"
SOURCE = "Узгидромет"
LICENSE = "public domain (CAP-лента Узгидромета, реестр WMO)"
USER_AGENT = "RadarMap-weather-alerts/1"
TIMEOUT = 20                  # секунд на ответ: таймаут отменяет прогон, cron придёт снова
MAX_BYTES = 2_000_000
#: Сколько CAP читать за один проход: лента — снимок, обычно 0–10, в большой
#: снегопад — до нескольких десятков (14 областей плюс уточнения).
MAX_ALERTS = 120
#: Срок дальше этого — опечатка в ленте, а не прогноз: предупреждение не висит вечно.
MAX_HORIZON = 10 * 24 * 3600
REWRITE_EVERY = 3600          # неизменный файл всё равно обновляется раз в час (телефону — свежесть)
OUTPUT_VERSION = 1
ATOM = "{http://www.w3.org/2005/Atom}"
CAP = "{urn:oasis:names:tc:emergency:cap:1.2}"
UZ_BBOX = (37.15, 45.6, 55.95, 73.2)
MAX_POLYGON_POINTS = 200
MAX_EVENT_CHARS = 80
MAX_AREA_CHARS = 160
#: Отправитель в ленте бывал `uzhymet@meteo.uz` и `uzhymet.int@gmail.com`:
#: чужой CAP нельзя подписывать «Узгидромет» перед водителем.
SENDER_PREFIX = "uzhymet"

LEVELS = {"Minor": 1, "Moderate": 1, "Severe": 2, "Extreme": 3}
#: Вид события по заголовку (ru/uz/en). Порядок важен: «сели и паводки» —
#: mudflow, а не rain; «гололёд» — ice раньше «снега». Границы слов — не
#: украшение: без них «угроза» — гроза, «градус» — град, «пожар» — жара.
KINDS = (
    ("ice", r"гололе|гололё|скольз|изморос|\bice\b|\bicy\b|slipper|muzla|yaxmalak"),
    ("avalanche", r"лавин|avalanche|ko.chki"),
    ("mudflow", r"\bсел(ь\b|и\b|ей\b|я\b|е-|ев)|паводк|mudflow|flood|\bsel\b|\bsel-|toshqin"),
    ("fog", r"туман|\bfog\b|\btuman\b"),
    ("dust", r"\bпыл|\bdust|\bchang\b|\bchangli\b"),
    ("snow", r"снег|метел|\bsnow|blizzard|\bqor\b|\bqorli\b"),
    ("wind", r"ветер|ветр|\bwind|shamol"),
    ("storm", r"\bгроз|\bград(?!ус)|thunder|\bhail|momaqaldiroq|\bdo.l\b"),
    ("rain", r"дожд|ливн|\brain|yomg"),
    ("heat", r"\bжар|\bзно|\bheat|issiq"),
    ("frost", r"замороз|мороз|холод|frost|\bcold|sovuq"),
)


class FeedError(ValueError):
    """Лента или CAP не того вида."""


def safe_xml(data):
    """Разбор недоверенного XML: без DOCTYPE/ENTITY (защита от раздувания
    сущностями) и не больше MAX_BYTES."""
    if len(data) > MAX_BYTES:
        raise FeedError("документ больше предела")
    if b"<!DOCTYPE" in data or b"<!ENTITY" in data:
        raise FeedError("DOCTYPE/ENTITY в ленте")
    return ElementTree.fromstring(data)


def cap_links(atom_bytes, feed_url=FEED_URL):
    """Atom → ссылки на CAP, только с того же хоста и каталога, что и лента.
    Записи есть, а ссылок нет — формат сменился: это ошибка, а не «всё спокойно»."""
    root = safe_xml(atom_bytes)
    if root.tag != ATOM + "feed":
        raise FeedError("не Atom")
    feed = urllib.parse.urlsplit(feed_url)
    folder = feed.path.rsplit("/", 1)[0] + "/"
    entries = root.findall(ATOM + "entry")
    links = set()
    for entry in entries:
        for link in entry.findall(ATOM + "link"):
            href = urllib.parse.urlsplit(link.get("href") or "")
            if link.get("type") == "application/cap+xml" and href.scheme == feed.scheme \
                    and href.netloc == feed.netloc and href.path.startswith(folder):
                links.add(href.geturl())
    if entries and not links:
        raise FeedError("в записях ленты нет своих ссылок на CAP")
    # Имя начинается с времени выпуска: при переполнении теряются самые старые.
    return sorted(links)[-MAX_ALERTS:]


def event_kind(*texts):
    text = " ".join(t for t in texts if t).lower()
    for kind, pattern in KINDS:
        if re.search(pattern, text):
            return kind
    return "other"


def parse_time(text):
    if not text:
        return None
    try:
        moment = datetime.datetime.fromisoformat(text.strip().replace("Z", "+00:00"))
    except ValueError:
        return None
    if moment.tzinfo is None:
        return None
    return moment.astimezone(datetime.timezone.utc)


def parse_polygon(text):
    points = []
    for pair in (text or "").split():
        try:
            lat, lon = (float(value) for value in pair.split(","))
        except ValueError:
            continue
        if math.isfinite(lat) and math.isfinite(lon) and abs(lat) <= 90 and abs(lon) <= 180:
            points.append((lat, lon))
    if len(points) > MAX_POLYGON_POINTS:
        step = -(-len(points) // MAX_POLYGON_POINTS)
        points = points[::step] + [points[-1]]
    return [[round(lat, 3), round(lon, 3)] for lat, lon in points]


def in_uzbekistan(polygon):
    south, north, west, east = UZ_BBOX
    return any(south <= lat <= north and west <= lon <= east for lat, lon in polygon)


def clean(text, limit):
    """Текст ленты для экрана: одна строка, без управляющих символов, с пределом."""
    return " ".join("".join(ch if ch.isprintable() else " " for ch in (text or "")).split())[:limit].strip()


def info_text(info):
    areas = [clean(area.findtext(CAP + "areaDesc"), MAX_AREA_CHARS) for area in info.findall(CAP + "area")]
    return {"event": clean(info.findtext(CAP + "event"), MAX_EVENT_CHARS),
            "area": clean(", ".join(a for a in areas if a), MAX_AREA_CHARS)}


def language_block(infos, language):
    return next((i for i in infos if (i.findtext(CAP + "language") or "").lower().startswith(language)), None)


def parse_cap(cap_bytes):
    """CAP 1.2 → запись или None (тест, учения, не для всех, прошлое, вне страны).

    Cancel и Update без срока возвращаются обрывком с `references`: сами они не
    предупреждение, но снимают то, на что ссылаются. В CAP у Cancel вовсе может
    не быть `info` — без этого снятое предупреждение жило бы до своего срока."""
    root = safe_xml(cap_bytes)
    if root.tag != CAP + "alert":
        raise FeedError("не CAP 1.2")
    if root.findtext(CAP + "status") != "Actual" or root.findtext(CAP + "scope") not in (None, "Public"):
        return None
    msg = root.findtext(CAP + "msgType") or "Alert"
    if msg not in ("Alert", "Update", "Cancel"):
        return None
    if not (root.findtext(CAP + "sender") or "").lower().startswith(SENDER_PREFIX):
        raise FeedError("отправитель не Узгидромет")
    identifier = (root.findtext(CAP + "identifier") or "").strip()
    if not identifier:
        raise FeedError("CAP без identifier")
    references = [part.split(",")[1] for part in (root.findtext(CAP + "references") or "").split()
                  if part.count(",") >= 2]
    stub = {"id": identifier, "msg": msg, "references": references}
    if msg == "Cancel":
        return stub
    infos = root.findall(CAP + "info")
    ru, uz, en = (language_block(infos, code) for code in ("ru", "uz", "en"))
    main = ru if ru is not None else uz
    if main is None:
        return stub if msg == "Update" else None
    expires = parse_time(main.findtext(CAP + "expires"))
    if expires is None:
        return stub if msg == "Update" else None
    # Прошлое и маловероятное водителю не нужны — по определениям CAP.
    if main.findtext(CAP + "urgency") == "Past" or main.findtext(CAP + "certainty") == "Unlikely":
        return stub if msg == "Update" else None
    polygons = []
    for area in main.findall(CAP + "area"):
        for polygon in area.findall(CAP + "polygon"):
            points = parse_polygon(polygon.text)
            if len(points) >= 3:
                polygons.append(points)
    if not polygons:
        # Без места телефон не решит, на пути ли оно: для цепочки это снятие,
        # для нового предупреждения — сменился формат, пусть видно в журнале.
        if msg == "Update":
            return stub
        raise FeedError("CAP без полигона")
    if not any(in_uzbekistan(p) for p in polygons):
        return stub if msg == "Update" else None
    onset = parse_time(main.findtext(CAP + "onset")) or parse_time(main.findtext(CAP + "effective"))
    texts = {"ru": info_text(ru) if ru is not None else None, "uz": info_text(uz) if uz is not None else None}
    if not (texts["ru"] or texts["uz"])["event"]:
        raise FeedError("CAP без названия события")
    return dict(stub, **{
        "kind": event_kind(*(block.findtext(CAP + "event") for block in (ru, uz, en) if block is not None)),
        "level": LEVELS.get(main.findtext(CAP + "severity") or "", 1),
        "certainty": main.findtext(CAP + "certainty") or "Unknown",
        "onset": int(onset.timestamp()) if onset else None,
        "expires": int(expires.timestamp()),
        "texts": texts,
        "polygons": polygons,
    })


def chain_roots(alerts):
    """Сообщение → первое сообщение его цепочки уточнений."""
    parent = {alert["id"]: alert["references"][0] for alert in alerts
              if alert["msg"] == "Update" and alert["references"]}
    roots = {}
    for alert in alerts:
        node, seen = alert["id"], set()
        while node in parent and node not in seen:
            seen.add(node)
            node = parent[node]
        roots[alert["id"]] = node
    return roots


def assemble(alerts, now):
    """Снятые и заменённые — вон, истёкшие — вон, срок дальше предела — вон,
    остальное по началу. `now` — секунды Unix."""
    replaced = {ref for alert in alerts if alert["msg"] in ("Cancel", "Update") for ref in alert["references"]}
    roots = chain_roots(alerts)
    live = []
    for alert in alerts:
        expires = alert.get("expires")
        if alert["msg"] == "Cancel" or alert["id"] in replaced or expires is None:
            continue
        onset = alert["onset"]
        if expires <= now or expires > now + MAX_HORIZON or (onset is not None and expires <= onset):
            continue
        item = {"id": alert["id"], "key": roots[alert["id"]], "kind": alert["kind"], "level": alert["level"],
                "certainty": alert["certainty"], "onset": onset, "expires": expires}
        for language, text in alert["texts"].items():
            if text:
                item[language] = text
        item["polygons"] = alert["polygons"]
        live.append(item)
    live.sort(key=lambda a: (a["onset"] or 0, -a["level"], a["id"]))
    return {"v": OUTPUT_VERSION, "source": SOURCE, "license": LICENSE, "generated": int(now), "alerts": live}


def http_get(url):
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(request, timeout=TIMEOUT) as response:
        # Переадресация на чужой хост — уже не лента Узгидромета.
        if urllib.parse.urlsplit(response.geturl()).netloc != urllib.parse.urlsplit(url).netloc:
            raise FeedError("переадресация на чужой хост")
        data = response.read(MAX_BYTES + 1)
    if len(data) > MAX_BYTES:
        raise FeedError("ответ больше предела")
    return data


def collect(feed_url=FEED_URL, now=None, fetch=http_get):
    """Один проход. Исключение — лента недоступна или не того вида: файл не трогать."""
    now = time.time() if now is None else now
    links = cap_links(fetch(feed_url), feed_url)
    alerts, errors = [], []
    for link in links:
        try:
            alert = parse_cap(fetch(link))
        except urllib.error.HTTPError as error:
            if error.code >= 500:
                raise
            errors.append(f"{link}: HTTP {error.code}")
            continue
        except (FeedError, ElementTree.ParseError) as error:
            errors.append(f"{link}: {error}")
            continue
        if alert:
            alerts.append(alert)
    if links and len(errors) == len(links):
        raise FeedError(f"ни один из {len(links)} CAP не разобран: {errors[0]}")
    return assemble(alerts, now), errors


def needs_write(path, body, now, rewrite_every=REWRITE_EVERY):
    """Писать ли: предупреждения изменились, файла нет или он битый, или
    прошлой записи больше `rewrite_every` (иначе телефон счёл бы его устаревшим)."""
    try:
        with open(path, encoding="utf-8") as f:
            current = json.load(f)
    except FileNotFoundError:
        return True
    except (OSError, ValueError) as error:
        print(f"alerts.json не прочитан ({error}) — перезапись", file=sys.stderr)
        return True
    if not isinstance(current, dict) or current.get("v") != body["v"] or current.get("alerts") != body["alerts"]:
        return True
    generated = current.get("generated")
    return not isinstance(generated, (int, float)) or now - generated >= rewrite_every


def write_atomic(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        f.write(text)
    os.replace(tmp, path)


def run(out_path=OUT_PATH, feed_url=FEED_URL, now=None, fetch=http_get):
    """Один прогон (main и тесты). Возвращает (тело, ошибки, записан ли файл)."""
    now = time.time() if now is None else now
    body, errors = collect(feed_url, now, fetch)
    written = needs_write(out_path, body, now)
    if written:
        write_atomic(out_path, json.dumps(body, ensure_ascii=False, separators=(",", ":")))
    return body, errors, written


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--feed", default=FEED_URL)
    parser.add_argument("--out", default=OUT_PATH)
    parser.add_argument("--dry-run", action="store_true", help="напечатать тело, файл не писать")
    args = parser.parse_args(argv)
    stamp = time.strftime("%Y-%m-%dT%H:%M:%S")
    try:
        if args.dry_run:
            print(json.dumps(collect(args.feed)[0], ensure_ascii=False, indent=1))
            return 0
        body, errors, written = run(out_path=args.out, feed_url=args.feed)
    except (OSError, ValueError, ElementTree.ParseError) as error:
        # Файл не трогаем: он сам состарится, и телефон замолчит через 6 часов.
        print(f"{stamp} лента не ответила или не того вида: {error} — файл не тронут", file=sys.stderr)
        return 1
    for error in errors:
        print(f"{stamp}   ! {error}", file=sys.stderr)
    print(f"{stamp} действующих {len(body['alerts'])}, ошибок {len(errors)}, "
          f"файл {'записан' if written else 'без изменений'}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
