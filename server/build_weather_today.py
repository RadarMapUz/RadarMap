#!/usr/bin/env python3
"""Погода главного экрана (этап 3 плана 03.12): open-meteo + Узгидромет → weather/today.json.

`build_road_weather.py` смотрит 13 точек трасс на 6 часов вперёд и нужен для
фразы «на перевале туман». Здесь — погода для строки главного экрана: сейчас
(код и °C), мин/макс на ближайшие сутки и явления с часами начала и конца по
областным центрам, районам Ташкента и тем же точкам трасс. Телефон качает весь
файл и сам выбирает ближайшую точку — сервер не узнаёт, где телефон.

Запуск — cron на VPS (stdlib, без pip):
    5,35 * * * * python3 /opt/radarmap/api/build_weather_today.py >> /var/log/radarmap-weather-today.log 2>&1

Один запрос на все точки (latitude/longitude — списки). Open-Meteo считает
каждую точку отдельным вызовом: ~40 точек × 48 прогонов = ~1900 в сутки, вместе
с трассами (624) — в пределах 10 000 бесплатного API (CC BY 4.0, подпись в
«Источниках данных» и server/ATTRIBUTION.md).

Ряды: current — temperature_2m, weather_code; hourly на 24 ч назад и 24 ч вперёд —
temperature_2m, dew_point_2m, precipitation, rain, showers, snowfall,
weather_code, visibility, wind_gusts_10m, surface_temperature и
soil_temperature_0cm (запасная, если поверхности нет). Прошлые сутки нужны
только правилу гололёда.

Явления (пороги — константы ниже, тесты — test_build_weather_today.py):
  * ice — гололёд, если в час выполняется одно из трёх:
      а) код ледяной мороси/дождя (56, 57, 66, 67) — уровень 2;
      б) поверхность (нет — воздух) ≤ 0 °C и за прошлые 6 ч были осадки или
         воздух переходил через 0 сверху вниз после мокрых суток (таяло и
         замёрзло) — уровень 1;
      в) поверхность ≤ 0 °C, воздух ≤ +1 °C и точка росы ближе 1 °C (иней,
         чёрный лёд на мостах) — уровень 1.
     Без «мокрых суток» в б) и поверхности в в) правило на архиве ERA5 зимы
     2025/26 по Ташкенту объявляло гололёд 36 дней; с ними — 15.
  * snow, fog, wind (порывы), rain_heavy, storm, heat (≥ 40), frost (≤ −10);
  * dust — только от Узгидромета: в прогнозе open-meteo пыли нет.
Пропуск значения (null) — не явление: погода — прогноз, и выдуманный «гололёд»
стоит доверия ко всему приложению.

Узгидромет. Если рядом лежит свежий weather/alerts.json (build_weather_alerts.py)
и полигон действующего предупреждения накрывает точку, оно попадает в явления
с `src: "uzhydromet"` и вытесняет расчёт того же вида. Нет файла или он старый —
только расчёт.

Выход — атомарно, только если изменилось (и раз в REWRITE_EVERY для свежести):
    {"v": 1, "gen": t, "points": [
      {"id", "name_ru", "name_uz", "lat", "lon",
       "now": {"code", "t"}, "today": {"tmin", "tmax"},
       "hazards": [{"k", "lvl", "from", "to", "vis"?, "gust"?, "t"?, "src"?}]}]}
Open-meteo не ответил — файл не трогается и стареет сам: телефон считает файл
старше двух часов отсутствием явлений.

Погода — данные для показа и спокойной фразы; на оповещения о камерах не
влияет (ARCHITECTURE.md, правило 20), поэтому файл не подписывается — как
weather/roads.json и traffic/now.json. Рубильник — подписанный пульт
(`features.weatherToday`).
"""
import argparse
import json
import math
import os
import sys
import time
import urllib.parse
import urllib.request

import build_road_weather as road

HERE = os.path.dirname(os.path.abspath(__file__))
POINTS_PATH = os.path.join(HERE, "weather_today_points.json")
OUT_PATH = "/opt/radarmap/www/weather/today.json"
ALERTS_PATH = "/opt/radarmap/www/weather/alerts.json"

API = "https://api.open-meteo.com/v1/forecast"
CURRENT = ("temperature_2m", "weather_code")
HOURLY = ("temperature_2m", "dew_point_2m", "precipitation", "rain", "showers", "snowfall",
          "weather_code", "visibility", "wind_gusts_10m", "surface_temperature", "soil_temperature_0cm")
TIMEOUT = 25
OUTPUT_VERSION = 1
HOUR = 3600
PAST_HOURS = 24              # гололёду нужны сутки назад: было ли чему таять
FORECAST_HOURS = 24
REWRITE_EVERY = 3600
MERGE_GAP = 2 * HOUR          # окна одного вида с разрывом не больше — одно окно: морось через час не дробит «гололёд»
ALERTS_MAX_AGE = 6 * 3600     # как в status.py: старше — ленту считаем пропавшей

# --- Пороги ------------------------------------------------------------------
PRECIP_MM = 0.1               # мм за час — уже мокро
ICE_SURFACE_C = 0.0           # б) поверхность не теплее
ICE_AIR_C = 1.0               # в) воздух не теплее
ICE_DEW_GAP_C = 1.0           # в) до точки росы не дальше
ICE_WET_HOURS = 6             # б) осадки или переход через 0 — за столько часов
ICE_MELT_HOURS = 24           # б) переход через 0 считается, только если за сутки было мокро
SNOW_CM = 0.1                 # см за час — снегопад
SNOW_HEAVY_CM = 1.0           # см за час — сильный (уровень 2)
FOG_VIS_M = 200.0             # видимость ниже — туман
FOG_DENSE_VIS_M = 50.0        # ниже — уровень 2
GUST_MS = 17.0                # порывы от — сильный ветер
GUST_STORM_MS = 25.0          # уровень 2
RAIN_HEAVY_MM = 7.0           # дождь + ливни за час — ливень
RAIN_EXTREME_MM = 15.0        # уровень 2
HEAT_C = 40.0
HEAT_EXTREME_C = 44.0
FROST_C = -10.0
FROST_EXTREME_C = -20.0
FREEZING_CODES = {56, 57, 66, 67}
SNOW_CODES = {71, 73, 75, 77, 85, 86}
SNOW_HEAVY_CODES = {75, 86}
FOG_CODES = {45, 48}
RAIN_HEAVY_CODES = {65, 82}
STORM_CODES = {95, 96, 99}
HAIL_CODES = {96, 99}

#: По важности: телефон берёт первое по уровню, затем по этому порядку.
HAZARDS = ("ice", "snow", "fog", "storm", "dust", "wind", "rain_heavy", "frost", "heat")
#: Вид события Узгидромета → наш вид. Сели, лавины и прочее — не в строке главного экрана.
UZHYDROMET_KINDS = {"ice": "ice", "snow": "snow", "fog": "fog", "wind": "wind", "dust": "dust",
                    "rain": "rain_heavy", "storm": "storm", "heat": "heat", "frost": "frost"}


class FormatError(ValueError):
    """Ответ open-meteo или список точек не того вида — файл не пишем."""


# --- Точки -------------------------------------------------------------------

def load_points(path=POINTS_PATH, road_path=road.POINTS_PATH):
    with open(path, encoding="utf-8") as f:
        body = json.load(f)
    points = validate_points(body)
    seen = {p["id"] for p in points}
    for p in road.load_points(road_path):
        if p["id"] in seen:
            raise FormatError(f"{p['id']}: id и в городах, и на трассах")
        points.append({"id": p["id"], "name": p["name"], "lat": p["lat"], "lon": p["lon"]})
    return points


def validate_points(body):
    if not isinstance(body, dict) or body.get("v") != 1 or not isinstance(body.get("points"), list):
        raise FormatError("weather_today_points.json: ждали {\"v\": 1, \"points\": [...]}")
    points, seen = [], set()
    for raw in body["points"]:
        pid = raw.get("id")
        if not isinstance(pid, str) or not pid or pid in seen:
            raise FormatError(f"точка без id или повтор: {pid!r}")
        seen.add(pid)
        lat, lon = raw.get("lat"), raw.get("lon")
        if not all(isinstance(v, (int, float)) for v in (lat, lon)):
            raise FormatError(f"{pid}: lat/lon не числа")
        if not (road.UZ_BBOX[0] <= lat <= road.UZ_BBOX[1] and road.UZ_BBOX[2] <= lon <= road.UZ_BBOX[3]):
            raise FormatError(f"{pid}: точка вне Узбекистана")
        name = raw.get("name")
        if not isinstance(name, dict) or not all(isinstance(name.get(k), str) and name[k].strip()
                                                 for k in ("ru", "uz")):
            raise FormatError(f"{pid}: name без ru или uz")
        points.append({"id": pid, "name": {"ru": name["ru"], "uz": name["uz"]},
                       "lat": float(lat), "lon": float(lon)})
    if not points:
        raise FormatError("список точек пуст")
    return points


# --- Запрос ------------------------------------------------------------------

def forecast_url(points, base=API):
    query = {
        "latitude": ",".join(f"{p['lat']:.4f}" for p in points),
        "longitude": ",".join(f"{p['lon']:.4f}" for p in points),
        "current": ",".join(CURRENT),
        "hourly": ",".join(HOURLY),
        "wind_speed_unit": "ms",
        "timeformat": "unixtime",
        "timezone": "GMT",
        "past_hours": str(PAST_HOURS),
        "forecast_hours": str(FORECAST_HOURS),
    }
    return base + "?" + urllib.parse.urlencode(query, safe=",")


def fetch(points, base=API, timeout=TIMEOUT):
    request = urllib.request.Request(forecast_url(points, base), headers={"User-Agent": "RadarMap-weather-today/1"})
    with urllib.request.urlopen(request, timeout=timeout) as answer:
        return json.loads(answer.read().decode("utf-8"))


# --- Правила одного часа -----------------------------------------------------

def _num(value):
    return value if isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(value) else None


def _series(hourly, name, size):
    values = hourly.get(name)
    if values is None:
        return [None] * size
    if not isinstance(values, list) or len(values) != size:
        raise FormatError(f"ряд {name}: не той длины")
    return [_num(v) for v in values]


def ice_level(i, air, dew, surface, precip, code):
    """Уровень гололёда в час i (0 — нет) по трём правилам из шапки."""
    if code[i] is not None and int(code[i]) in FREEZING_CODES:
        return 2
    ground = surface[i] if surface[i] is not None else air[i]
    if ground is None or ground > ICE_SURFACE_C:
        return 0
    start = max(0, i - ICE_WET_HOURS)
    if any(p is not None and p >= PRECIP_MM for p in precip[start:i + 1]):
        return 1
    refroze = any(air[j] is not None and air[j + 1] is not None and air[j] > 0 >= air[j + 1]
                  for j in range(start, i))
    if refroze and any(p is not None and p >= PRECIP_MM for p in precip[max(0, i - ICE_MELT_HOURS):i + 1]):
        return 1
    if air[i] is not None and dew[i] is not None and air[i] <= ICE_AIR_C and air[i] - dew[i] <= ICE_DEW_GAP_C:
        return 1
    return 0


def hour_hazards(i, s):
    """{вид: (уровень, доп. поля)} для часа i; s — словарь рядов."""
    found = {}
    code = int(s["code"][i]) if s["code"][i] is not None else None
    level = ice_level(i, s["air"], s["dew"], s["surface"], s["precip"], s["code"])
    if level:
        found["ice"] = (level, {})
    snow = s["snow"][i]
    if (snow is not None and snow >= SNOW_CM) or code in SNOW_CODES:
        found["snow"] = (2 if (snow is not None and snow >= SNOW_HEAVY_CM) or code in SNOW_HEAVY_CODES else 1, {})
    vis = s["vis"][i]
    if (vis is not None and vis < FOG_VIS_M) or (vis is None and code in FOG_CODES):
        found["fog"] = (2 if vis is not None and vis < FOG_DENSE_VIS_M else 1,
                        {"vis": vis} if vis is not None else {})
    gust = s["gust"][i]
    if gust is not None and gust >= GUST_MS:
        found["wind"] = (2 if gust >= GUST_STORM_MS else 1, {"gust": gust})
    wet = sum(v for v in (s["rain"][i], s["showers"][i]) if v is not None) \
        if s["rain"][i] is not None or s["showers"][i] is not None else s["precip"][i]
    if (wet is not None and wet >= RAIN_HEAVY_MM) or code in RAIN_HEAVY_CODES:
        found["rain_heavy"] = (2 if wet is not None and wet >= RAIN_EXTREME_MM else 1, {})
    if code in STORM_CODES:
        found["storm"] = (2 if code in HAIL_CODES else 1, {})
    air = s["air"][i]
    if air is not None and air >= HEAT_C:
        found["heat"] = (2 if air >= HEAT_EXTREME_C else 1, {"t": air})
    if air is not None and air <= FROST_C:
        found["frost"] = (2 if air <= FROST_EXTREME_C else 1, {"t": air})
    return found


def _merge_extra(kind, extra, more):
    """Окно из нескольких часов: худшая видимость, сильнейший порыв, крайняя температура."""
    for key, value in more.items():
        if key not in extra:
            extra[key] = value
        elif key == "vis" or (key == "t" and kind == "frost"):
            extra[key] = min(extra[key], value)
        else:
            extra[key] = max(extra[key], value)


def _rounded(extra):
    out = {}
    if "vis" in extra:
        out["vis"] = int(round(extra["vis"] / 10.0) * 10)
    if "gust" in extra:
        out["gust"] = int(round(extra["gust"]))
    if "t" in extra:
        out["t"] = int(round(extra["t"]))
    return out


# --- Точка -------------------------------------------------------------------

def assess(location, now):
    """Одна точка ответа → (сейчас, сегодня, явления). Окно явления — подряд идущие
    часы одного вида в [текущий час, сейчас + 24 ч]; уровень окна — худший."""
    if not isinstance(location, dict) or not isinstance(location.get("hourly"), dict):
        raise FormatError("точка ответа без hourly")
    hourly, units = location["hourly"], location.get("hourly_units") or {}
    times = hourly.get("time")
    if not isinstance(times, list) or not times or not all(_num(v) is not None for v in times):
        raise FormatError("ряд time пуст или не unixtime")
    if units.get("time", "unixtime") != "unixtime":
        raise FormatError("время не unixtime")
    if units.get("temperature_2m", "°C") != "°C":
        raise FormatError("температура не в °C")
    if units.get("wind_gusts_10m", "m/s") != "m/s":
        raise FormatError("порывы не в м/с")
    size = len(times)
    s = {"air": _series(hourly, "temperature_2m", size), "dew": _series(hourly, "dew_point_2m", size),
         "precip": _series(hourly, "precipitation", size), "rain": _series(hourly, "rain", size),
         "showers": _series(hourly, "showers", size), "snow": _series(hourly, "snowfall", size),
         "code": _series(hourly, "weather_code", size), "vis": _series(hourly, "visibility", size),
         "gust": _series(hourly, "wind_gusts_10m", size)}
    surface = _series(hourly, "surface_temperature", size)
    soil = _series(hourly, "soil_temperature_0cm", size)
    s["surface"] = [a if a is not None else b for a, b in zip(surface, soil)]

    windows = {}
    ahead = []
    current_hour = None
    for i, start in enumerate(times):
        start = int(start)
        if start <= now:
            current_hour = i
        if start + HOUR <= now or start > now + FORECAST_HOURS * HOUR:
            continue
        ahead.append(i)
        for kind, (level, extra) in hour_hazards(i, s).items():
            spans = windows.setdefault(kind, [])
            if spans and start - spans[-1]["to"] <= MERGE_GAP:
                spans[-1]["to"] = start + HOUR
                spans[-1]["lvl"] = max(spans[-1]["lvl"], level)
                _merge_extra(kind, spans[-1]["extra"], extra)
            else:
                spans.append({"from": start, "to": start + HOUR, "lvl": level, "extra": dict(extra)})
    hazards = [dict({"k": kind, "lvl": span["lvl"], "from": span["from"], "to": span["to"]},
                    **_rounded(span["extra"]))
               for kind in HAZARDS for span in windows.get(kind, [])]

    current = location.get("current") if isinstance(location.get("current"), dict) else {}
    t_now = _num(current.get("temperature_2m"))
    code_now = _num(current.get("weather_code"))
    if t_now is None and current_hour is not None:
        t_now = s["air"][current_hour]
    if code_now is None and current_hour is not None:
        code_now = s["code"][current_hour]
    temps = [s["air"][i] for i in ahead if s["air"][i] is not None]
    now_block = {"code": int(code_now) if code_now is not None else None,
                 "t": round(t_now, 1) if t_now is not None else None}
    today = {"tmin": round(min(temps), 1) if temps else None, "tmax": round(max(temps), 1) if temps else None}
    return now_block, today, hazards


# --- Узгидромет --------------------------------------------------------------

def load_alerts(path, now, max_age=ALERTS_MAX_AGE):
    """Действующие предупреждения из alerts.json или [] — их отсутствие не ошибка."""
    try:
        with open(path, encoding="utf-8") as f:
            body = json.load(f)
    except FileNotFoundError:
        return []
    except (OSError, ValueError) as error:
        print(f"alerts.json не прочитан ({error}) — без Узгидромета", file=sys.stderr)
        return []
    if not isinstance(body, dict) or body.get("v") != 1 or not isinstance(body.get("alerts"), list):
        print("alerts.json не того вида — без Узгидромета", file=sys.stderr)
        return []
    generated = _num(body.get("generated"))
    if generated is None or now - generated > max_age:
        return []
    live = []
    for alert in body["alerts"]:
        if not isinstance(alert, dict):
            continue
        kind = UZHYDROMET_KINDS.get(alert.get("kind"))
        expires, onset = _num(alert.get("expires")), _num(alert.get("onset"))
        if kind is None or expires is None or expires <= now:
            continue
        polygons = [p for p in alert.get("polygons") or [] if isinstance(p, list) and len(p) >= 3]
        if not polygons:
            continue
        level = alert.get("level")
        live.append({"k": kind, "lvl": 2 if isinstance(level, int) and level >= 2 else 1,
                     "from": int(onset) if onset is not None else int(now), "to": int(expires),
                     "polygons": polygons})
    return live


def inside(lat, lon, polygon):
    """Точка в многоугольнике [[lat, lon], …] — луч по долготе."""
    hit = False
    for (lat1, lon1), (lat2, lon2) in zip(polygon, polygon[1:] + polygon[:1]):
        if (lat1 > lat) != (lat2 > lat):
            cross = lon1 + (lat - lat1) * (lon2 - lon1) / (lat2 - lat1)
            if lon < cross:
                hit = not hit
    return hit


def with_official(point, hazards, alerts):
    """Предупреждение Узгидромета накрывает точку — вытесняет расчёт того же вида."""
    official = [{"k": a["k"], "lvl": a["lvl"], "from": a["from"], "to": a["to"], "src": "uzhydromet"}
                for a in alerts if any(inside(point["lat"], point["lon"], p) for p in a["polygons"])]
    if not official:
        return hazards
    kinds = {h["k"] for h in official}
    merged = [h for h in hazards if h["k"] not in kinds] + official
    order = {kind: n for n, kind in enumerate(HAZARDS)}
    return sorted(merged, key=lambda h: (order.get(h["k"], len(order)), h["from"]))


# --- Сборка и запись ---------------------------------------------------------

def build(points, response, now, alerts=()):
    locations = response if isinstance(response, list) else [response]
    if len(locations) != len(points):
        raise FormatError(f"точек в ответе {len(locations)}, ждали {len(points)}")
    out = []
    for point, location in zip(points, locations):
        now_block, today, hazards = assess(location, now)
        out.append({"id": point["id"], "name_ru": point["name"]["ru"], "name_uz": point["name"]["uz"],
                    "lat": round(point["lat"], 4), "lon": round(point["lon"], 4),
                    "now": now_block, "today": today, "hazards": with_official(point, hazards, alerts)})
    return {"v": OUTPUT_VERSION, "gen": int(now), "points": out}


def needs_write(path, body, now, rewrite_every=REWRITE_EVERY):
    try:
        with open(path, encoding="utf-8") as f:
            current = json.load(f)
    except FileNotFoundError:
        return True
    except (OSError, ValueError) as error:
        print(f"today.json не прочитан ({error}) — перезапись", file=sys.stderr)
        return True
    if not isinstance(current, dict) or current.get("v") != body["v"] or current.get("points") != body["points"]:
        return True
    generated = current.get("gen")
    return not isinstance(generated, (int, float)) or now - generated >= rewrite_every


def run(points, response, now, out_path=OUT_PATH, alerts_path=ALERTS_PATH):
    """Один прогон без сети (main и тесты). Возвращает (тело, записан ли файл)."""
    body = build(points, response, now, load_alerts(alerts_path, now))
    written = needs_write(out_path, body, now)
    if written:
        road.write_atomic(out_path, json.dumps(body, ensure_ascii=False, separators=(",", ":")))
    return body, written


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--points", default=POINTS_PATH)
    parser.add_argument("--out", default=OUT_PATH)
    parser.add_argument("--alerts", default=ALERTS_PATH)
    parser.add_argument("--response", help="ответ open-meteo из файла вместо запроса (проверка без сети)")
    parser.add_argument("--dry-run", action="store_true", help="напечатать тело, файл не писать")
    args = parser.parse_args(argv)
    stamp = time.strftime("%Y-%m-%dT%H:%M:%S")
    try:
        points = load_points(args.points)
    except (OSError, ValueError) as error:
        print(f"{stamp} список точек не прочитан: {error}", file=sys.stderr)
        return 1
    now = time.time()
    try:
        if args.response:
            with open(args.response, encoding="utf-8") as f:
                response = json.load(f)
        else:
            response = fetch(points)
    except (OSError, ValueError) as error:
        print(f"{stamp} open-meteo не ответил: {error} — файл не тронут", file=sys.stderr)
        return 1
    try:
        if args.dry_run:
            body = build(points, response, now, load_alerts(args.alerts, now))
            print(json.dumps(body, ensure_ascii=False, indent=1))
            return 0
        body, written = run(points, response, now, out_path=args.out, alerts_path=args.alerts)
    except FormatError as error:
        print(f"{stamp} ответ не того вида: {error} — файл не тронут", file=sys.stderr)
        return 1
    risky = [f"{p['id']}:{'+'.join(h['k'] for h in p['hazards'])}" for p in body["points"] if p["hazards"]]
    print(f"{stamp} точек {len(body['points'])}, с явлениями {len(risky)}"
          f"{' (' + ', '.join(risky) + ')' if risky else ''}, файл {'записан' if written else 'без изменений'}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
