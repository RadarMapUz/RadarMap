#!/usr/bin/env python3
"""Грамотное слияние ТОЛЬКО лимитов скорости в боевую базу камер.

Зачем отдельный инструмент. Сторонняя база радаров (например, выгрузка
радар-детектора) содержит тысячи лишних точек — мобильные засады, треноги,
дубли по направлениям и неточные координаты. Вливать чужие точки в нашу
базу нельзя: истина по составу, id, координатам, типам и профилям дорог —
только `RadarMap/Resources/cameras.json`.

Этот скрипт переносит ТОЛЬКО поле `speedLimit` на уже существующие камеры:
  * ни одна камера не добавляется, не удаляется и не сдвигается;
  * ни одно существующее поле (`id`, `lat`, `lon`, `axis`, `dir`, `road`, …)
    не меняется — это проверяет жёсткий инвариант `verify()` перед записью;
  * из источника сразу отбрасываются засады/треноги (`offset_16_u8` не из
    стационарных `{0, 1, 5, 12}`) и невозможные для Узбекистана скорости
    (например, 110 км/ч);
  * сопоставление идёт по коридору дороги камеры (`axis`, продольный сдвиг
    до 75 м, поперечный до 28 м; на мостах — до 20 м), чтобы не схватить
    параллельную улицу или перпендикулярную развязку;
  * при разногласии скоростей в коридоре спор разрешается по `dir` камеры,
    а если направление неизвестно или спор не снят — камера пропускается
    (не угадываем лимит наугад);
  * защита слепых пятен источника: если рядом подтверждённый лимит OSM
    ниже 60 (зоны 30/40/50 у школ) или официальное снижение из
    `limit_overrides.json` (80 на Камчике), более высокая скорость из файла
    на такую камеру не записывается.

Запуск:
    python3 server/merge_camera_limits.py \\
        --base RadarMap/Resources/cameras.json \\
        --source ~/Downloads/uzbekistan_radars_60_70_90_100_plus.json \\
        [--osm-limits speed_limits_v2.json] \\
        [--overrides server/limit_overrides.json] \\
        [--apply]

Без `--apply` только печатает подробный отчёт и базу не трогает.
"""
import argparse
import json
import math
import os
import sys
from collections import Counter, defaultdict

# Стационарные типы камер в бинарной базе радар-детектора (`offset_16_u8`).
# Тип 200 — мобильные засады/треноги (совпадение с нашей базой 1.7%),
# типы 6/7/10 — посты и нестационарные отметки — их отбрасываем целиком.
ALLOWED_STATIONARY_TYPES = frozenset({0, 1, 5, 12})

# Законные лимиты скорости легковых машин в Узбекистане (ПДД РУз: потолок 100).
# Значения 110 и мусор ниже 30 отбрасываются до сопоставления.
ALLOWED_SPEEDS = frozenset({30, 40, 50, 60, 70, 80, 90, 100})

# Границы Узбекистана — отсекаем битые координаты.
UZ_LAT = (37.0, 46.0)
UZ_LON = (55.0, 74.0)

# Коридор сопоставления вдоль проверенной оси дороги (`axis`).
# Реестровые координаты и радар-детектор нередко сдвинуты на 30–70 м вдоль
# полотна, но поперёк дороги сходятся в пределах 15–25 м.
CORRIDOR_ALONG_M = 75.0
CORRIDOR_LATERAL_M = 28.0
BRIDGE_LATERAL_M = 20.0
AXIS_MAX_ANGLE_DEG = 35.0
DIR_MAX_ANGLE_DEG = 35.0

# Городской перекрёсток: камера в нашей базе села на одну улицу, а радарная
# запись лежит на поперечной в 15–30 м. На мостах и трассах отключено.
INTERSECTION_RADIUS_M = 30.0

# Камера без оси или с ненадёжным профилем (`needsReview` / пешеходный снап):
# не тянем коридор вдоль сомнительной оси — только тесный круг.
TIGHT_RADIUS_M = 35.0

# Классы, у которых снап оси не описывает проезжую часть (Camera.hasTrustedRoadProfile).
UNTRUSTED_ROAD_CLASSES = frozenset({
    "footway", "pedestrian", "crossing", "platform", "cycleway", "path",
    "steps", "corridor", "track", "bridleway",
})

# Трассы, на которых поперечный фолбэк на перекрёстке запрещён (риск схватить
# локальную улицу под развязкой).
HIGHWAY_CLASSES = frozenset({
    "motorway", "trunk", "motorway_link", "trunk_link",
})

# Пороги защиты слепых пятен источника.
OSM_SEARCH_RADIUS_M = 35.0
OSM_MIN_VALID_SPEED = 20
OVERRIDE_SEARCH_RADIUS_M = 100.0


def meters(lat1, lon1, lat2, lon2):
    """Быстрое плоское расстояние в метрах на малых дистанциях."""
    return math.hypot(
        (lat1 - lat2) * 111320.0,
        (lon1 - lon2) * 111320.0 * math.cos(math.radians(lat1)),
    )


def along_lateral(cam_lat, cam_lon, axis_deg, pt_lat, pt_lon):
    """Разложить смещение к кандидату вдоль оси дороги (0..179°) и поперёк."""
    dx = (pt_lon - cam_lon) * 111320.0 * math.cos(math.radians(cam_lat))
    dy = (pt_lat - cam_lat) * 111320.0
    rad = math.radians(axis_deg)
    # Азимут по компасу: 0° = север (+y), 90° = восток (+x).
    ux, uy = math.sin(rad), math.cos(rad)
    along = abs(dx * ux + dy * uy)
    lateral = abs(dx * uy - dy * ux)
    return along, lateral


def angle_diff_180(a, b):
    """Угол между двумя недирекционными осями (0..90°)."""
    d = abs(a - b) % 180.0
    return min(d, 180.0 - d)


def angle_diff_360(a, b):
    """Угол между двумя направленными курсами (0..180°)."""
    d = abs(a - b) % 360.0
    return min(d, 360.0 - d)


def seg_dist_m(lat, lon, lat1, lon1, lat2, lon2):
    """Расстояние в метрах от точки до отрезка."""
    cos_lat = math.cos(math.radians(lat))
    px = (lon - lon1) * 111320.0 * cos_lat
    py = (lat - lat1) * 111320.0
    dx = (lon2 - lon1) * 111320.0 * cos_lat
    dy = (lat2 - lat1) * 111320.0
    l2 = dx * dx + dy * dy
    if l2 == 0.0:
        return math.hypot(px, py)
    t = max(0.0, min(1.0, (px * dx + py * dy) / l2))
    return math.hypot(px - t * dx, py - t * dy)


def _num(value):
    try:
        return float(value)
    except (TypeError, ValueError):
        return None


def _int_speed(value):
    if isinstance(value, bool):
        return None
    try:
        iv = int(value)
        return iv if float(value) == iv else None
    except (TypeError, ValueError):
        return None


def read_source(doc):
    """Разобрать и очистить записи источника.

    Принимает как полный объект `{"metadata": ..., "radars": [...]}` с
    `raw_fields` (предпочтительно — позволяет отсеять засады и сверять
    азимут), так и плоский список записей.

    Возвращает `(records, stats)`.
    """
    rows = doc["radars"] if isinstance(doc, dict) and "radars" in doc else doc
    if not isinstance(rows, list):
        raise ValueError("источник должен быть списком или объектом с полем 'radars'")

    records = []
    stats = Counter()
    stats["raw_total"] = len(rows)

    for row in rows:
        if not isinstance(row, dict):
            stats["dropped_malformed"] += 1
            continue
        lat = _num(row.get("latitude", row.get("lat")))
        lon = _num(row.get("longitude", row.get("lon")))
        if lat is None or lon is None:
            stats["dropped_malformed"] += 1
            continue
        if not (UZ_LAT[0] <= lat <= UZ_LAT[1] and UZ_LON[0] <= lon <= UZ_LON[1]):
            stats["dropped_out_of_bounds"] += 1
            continue

        speed = _int_speed(row.get("speed_limit_kmh", row.get("speedLimit")))
        if speed not in ALLOWED_SPEEDS:
            stats["dropped_invalid_speed"] += 1
            continue

        raw_fields = row.get("raw_fields")
        cam_type = None
        azimuth = None
        if isinstance(raw_fields, dict):
            cam_type = raw_fields.get("offset_16_u8")
            if cam_type is not None and cam_type not in ALLOWED_STATIONARY_TYPES:
                stats["dropped_non_stationary"] += 1
                continue
            raw_az = raw_fields.get("offset_20_u16")
            if isinstance(raw_az, (int, float)) and not isinstance(raw_az, bool) and 0 <= raw_az < 360:
                azimuth = int(raw_az)

        records.append({
            "lat": lat,
            "lon": lon,
            "speed": speed,
            "azimuth": azimuth,
            "cam_type": cam_type,
        })
        stats["accepted"] += 1

    return records, dict(stats)


class OsmLimitGrid:
    """Пространственный индекс OSM-лимитов (`speed_limits_v2.json`).

    Используется для защиты зон ниже 60 км/ч (школы, 30/40/50), которые
    фильтр источника вырезал, и для отчёта сверки.
    """

    CELL = 0.02

    def __init__(self, segments):
        self._segs = [s for s in segments if isinstance(s, list) and len(s) >= 2 and s[0] >= OSM_MIN_VALID_SPEED]
        self._grid = defaultdict(list)
        for idx, seg in enumerate(self._segs):
            pts = seg[-1]
            if len(pts) < 4:
                continue
            lats = pts[0::2]
            lons = pts[1::2]
            r0, r1 = int(min(lats) / self.CELL), int(max(lats) / self.CELL)
            c0, c1 = int(min(lons) / self.CELL), int(max(lons) / self.CELL)
            for r in range(r0, r1 + 1):
                for c in range(c0, c1 + 1):
                    self._grid[(r, c)].append(idx)

    @classmethod
    def from_file(cls, path):
        with open(path, encoding="utf-8") as f:
            doc = json.load(f)
        return cls(doc.get("segments", []))

    def limit_near(self, lat, lon, max_m=OSM_SEARCH_RADIUS_M):
        r0, c0 = int(lat / self.CELL), int(lon / self.CELL)
        best_d = max_m
        best_lim = None
        seen = set()
        for dr in (-1, 0, 1):
            for dc in (-1, 0, 1):
                for idx in self._grid.get((r0 + dr, c0 + dc), ()):
                    if idx in seen:
                        continue
                    seen.add(idx)
                    pts = self._segs[idx][-1]
                    for i in range(0, len(pts) - 2, 2):
                        d = seg_dist_m(lat, lon, pts[i], pts[i + 1], pts[i + 2], pts[i + 3])
                        if d < best_d:
                            best_d = d
                            best_lim = int(self._segs[idx][0])
        return best_lim


class VerifiedOverrides:
    """Официальные подтверждённые снижения (`limit_overrides.json`, status=verified)."""

    def __init__(self, overrides):
        self._zones = [
            (int(o["limit"]), o.get("probes", []))
            for o in overrides
            if isinstance(o, dict) and o.get("status") == "verified" and len(o.get("probes", [])) >= 2
        ]

    @classmethod
    def from_file(cls, path):
        with open(path, encoding="utf-8") as f:
            doc = json.load(f)
        return cls(doc.get("overrides", []))

    def limit_at(self, lat, lon, max_m=OVERRIDE_SEARCH_RADIUS_M):
        matched = None
        for limit, probes in self._zones:
            for i in range(len(probes) - 1):
                d = seg_dist_m(lat, lon, probes[i][0], probes[i][1], probes[i + 1][0], probes[i + 1][1])
                if d <= max_m:
                    matched = limit if matched is None else min(matched, limit)
                    break
        return matched


class _SourceGrid:
    """Сетка ~1.1 км для быстрого поиска ближайших записей источника."""

    def __init__(self, records):
        self._records = records
        self._cells = defaultdict(list)
        for i, rec in enumerate(records):
            self._cells[(round(rec["lat"], 2), round(rec["lon"], 2))].append(i)

    def nearby(self, lat, lon, radius_m):
        out = []
        for dlat in (-0.01, 0.0, 0.01):
            for dlon in (-0.01, 0.0, 0.01):
                key = (round(lat + dlat, 2), round(lon + dlon, 2))
                for idx in self._cells.get(key, ()):
                    rec = self._records[idx]
                    d = meters(lat, lon, rec["lat"], rec["lon"])
                    if d <= radius_m:
                        out.append((d, rec))
        out.sort(key=lambda pair: pair[0])
        return out


def _has_trusted_axis(camera):
    if camera.get("axis") is None:
        return False
    if camera.get("needsReview") is True:
        return False
    cls = camera.get("cls")
    if cls in UNTRUSTED_ROAD_CLASSES:
        return False
    return True


def match_camera(camera, candidates, osm_limit=None, override_limit=None):
    """Подобрать скорость для одной камеры среди ближайших кандидатов.

    `candidates` — список `(distance_m, record)`, отсортированный по дистанции.
    Возвращает `(speed_or_None, reason)`.
    """
    if not candidates:
        return None, "unmatched"

    chosen = []
    mode = None

    if _has_trusted_axis(camera):
        axis = camera["axis"]
        max_lat = BRIDGE_LATERAL_M if camera.get("bridge") else CORRIDOR_LATERAL_M
        aligned = []
        for dist, rec in candidates:
            az = rec["azimuth"]
            if az is not None:
                if angle_diff_180(axis, az % 180) > AXIS_MAX_ANGLE_DEG:
                    continue
            elif dist > INTERSECTION_RADIUS_M:
                continue
            al, lat_d = along_lateral(camera["lat"], camera["lon"], axis, rec["lat"], rec["lon"])
            if al <= CORRIDOR_ALONG_M and lat_d <= max_lat:
                aligned.append((dist, al, rec))

        if aligned:
            chosen = [(dist, rec) for dist, _al, rec in aligned]
            mode = "corridor_near" if aligned[0][1] <= 45.0 else "corridor_along"
        elif (not camera.get("bridge")
              and camera.get("cls") not in HIGHWAY_CLASSES):
            # Городской перекрёсток: камера сидит на одной из пересекающихся улиц.
            close = [(dist, rec) for dist, rec in candidates if dist <= INTERSECTION_RADIUS_M]
            if close:
                chosen = close
                mode = "intersection"
    else:
        # Нет надёжной оси (`axis=None`, `needsReview`, `footway`) — только тесный круг.
        close = [(dist, rec) for dist, rec in candidates if dist <= TIGHT_RADIUS_M]
        if close:
            chosen = close
            mode = "tight_no_axis"

    if not chosen:
        return None, "unmatched"

    speeds = sorted({rec["speed"] for _d, rec in chosen})

    # Спор скоростей в коридоре: пробуем снять по направлению `dir` камеры.
    if len(speeds) > 1 and camera.get("dir") is not None:
        cam_dir = camera["dir"]
        dir_hits = [
            (d, rec) for d, rec in chosen
            if rec["azimuth"] is not None and angle_diff_360(cam_dir, rec["azimuth"]) <= DIR_MAX_ANGLE_DEG
        ]
        if dir_hits:
            dir_speeds = sorted({rec["speed"] for _d, rec in dir_hits})
            if len(dir_speeds) == 1:
                chosen = dir_hits
                speeds = dir_speeds
                mode += "+dir_resolved"

    if len(speeds) > 1:
        return None, "conflict_skipped"

    speed = speeds[0]

    # Защита зон ниже 60 из OSM (фильтр источника вырезал 30/40/50).
    if osm_limit is not None and OSM_MIN_VALID_SPEED <= osm_limit < 60 and speed > osm_limit:
        return None, "protected_osm_low"

    # Защита официальных проверенных снижений (например, 80 на Камчике).
    if override_limit is not None and speed > override_limit:
        return None, "protected_override"

    return speed, mode


def merge_limits(base, records, osm_grid=None, overrides=None, overwrite=False):
    """Слить скорости из `records` в копию `base`. Чистая функция.

    Возвращает `(result, report)`.
    """
    sgrid = _SourceGrid(records)
    search_radius = max(CORRIDOR_ALONG_M, TIGHT_RADIUS_M) + CORRIDOR_LATERAL_M

    result = []
    modes = Counter()
    speed_dist = Counter()
    osm_pairs = Counter()
    by_region = defaultdict(lambda: [0, 0])  # [matched, total]
    conflicts = []
    protected_low = []
    protected_ovr = []
    osm_total = 0
    covered_union = 0
    gap_filled = 0

    for cam in base:
        region = cam.get("region", "")
        by_region[region][1] += 1

        olim = osm_grid.limit_near(cam["lat"], cam["lon"]) if osm_grid else None
        if olim is not None:
            osm_total += 1
        ovlim = overrides.limit_at(cam["lat"], cam["lon"]) if overrides else None

        existing = cam.get("speedLimit")
        if existing is not None and not overwrite:
            result.append(dict(cam))
            modes["kept_existing"] += 1
            speed_dist[existing] += 1
            by_region[region][0] += 1
            covered_union += 1
            continue

        candidates = sgrid.nearby(cam["lat"], cam["lon"], search_radius)
        speed, reason = match_camera(cam, candidates, osm_limit=olim, override_limit=ovlim)
        modes[reason] += 1

        out = dict(cam)
        if speed is not None:
            out["speedLimit"] = int(speed)
            speed_dist[speed] += 1
            by_region[region][0] += 1
            covered_union += 1
            if olim is None:
                gap_filled += 1
            else:
                osm_pairs[(olim, speed)] += 1
        else:
            if overwrite:
                out.pop("speedLimit", None)
            if olim is not None:
                covered_union += 1
            if reason == "conflict_skipped":
                conflicts.append((cam["id"], cam.get("city", ""), cam.get("location", "")))
            elif reason == "protected_osm_low":
                protected_low.append((cam["id"], olim, cam.get("city", ""), cam.get("location", "")))
            elif reason == "protected_override":
                protected_ovr.append((cam["id"], ovlim, cam.get("city", ""), cam.get("location", "")))

        result.append(out)

    total_matched = sum(1 for c in result if c.get("speedLimit") is not None)
    report = {
        "base_total": len(base),
        "matched_total": total_matched,
        "modes": dict(modes),
        "speed_dist": dict(sorted(speed_dist.items())),
        "osm_total": osm_total,
        "covered_union": covered_union,
        "gap_filled": gap_filled,
        "osm_pairs": dict(osm_pairs),
        "by_region": {k: tuple(v) for k, v in sorted(by_region.items())},
        "conflicts": conflicts,
        "protected_low": protected_low,
        "protected_ovr": protected_ovr,
    }
    return result, report


def verify(base, result):
    """Жёсткий инвариант перед записью: изменилось ТОЛЬКО поле `speedLimit`."""
    if len(base) != len(result):
        return False, "число камер изменилось: было %d, стало %d" % (len(base), len(result))
    for old, new in zip(base, result):
        if old.get("id") != new.get("id"):
            return False, "порядок или id камеры изменился: %r != %r" % (old.get("id"), new.get("id"))
        old_rest = {k: v for k, v in old.items() if k != "speedLimit"}
        new_rest = {k: v for k, v in new.items() if k != "speedLimit"}
        if old_rest != new_rest:
            return False, "у камеры %r изменились поля кроме speedLimit" % (old.get("id"),)
        if "speedLimit" in new:
            lim = new["speedLimit"]
            if isinstance(lim, bool) or not isinstance(lim, int) or lim not in ALLOWED_SPEEDS:
                return False, "недопустимый speedLimit=%r у камеры %r" % (lim, old.get("id"))
    return True, "все %d камер сохранены байт-в-байт, добавлено только поле speedLimit" % len(base)


def print_report(source_stats, report):
    total = report["base_total"]
    matched = report["matched_total"]
    print("Источник: всего=%d, принято стационарных=%d, отброшено засад/постов=%d, битых скоростей=%d" % (
        source_stats.get("raw_total", 0),
        source_stats.get("accepted", 0),
        source_stats.get("dropped_non_stationary", 0),
        source_stats.get("dropped_invalid_speed", 0),
    ))
    print("База: %d камер, получили speedLimit: %d (%.1f%%)" % (
        total, matched, (100.0 * matched / total) if total else 0.0,
    ))
    print("Распределение скоростей:", report["speed_dist"])
    print("Режимы сопоставления:", report["modes"])
    if report["osm_total"]:
        print("Покрытие лимитами: только OSM %d (%.1f%%) -> OSM + speedLimit %d (%.1f%%), закрыто дыр: +%d" % (
            report["osm_total"], 100.0 * report["osm_total"] / total,
            report["covered_union"], 100.0 * report["covered_union"] / total,
            report["gap_filled"],
        ))
        pairs = report["osm_pairs"]
        both = sum(pairs.values())
        exact = sum(v for (o, f), v in pairs.items() if o == f)
        safer = sum(v for (o, f), v in pairs.items() if f < o)
        higher = sum(v for (o, f), v in pairs.items() if f > o)
        if both:
            print("Сверка с OSM (где есть оба, %d): совпали=%d (%.1f%%), камера строже=%d, камера выше=%d" % (
                both, exact, 100.0 * exact / both, safer, higher,
            ))
    if report["conflicts"]:
        print("Пропущено из-за конфликта скоростей (%d):" % len(report["conflicts"]))
        for cid, city, loc in report["conflicts"]:
            print("  id=%d %s | %s" % (cid, city, loc[:60]))
    if report["protected_low"]:
        print("Защищено зон OSM <60 (%d):" % len(report["protected_low"]))
        for cid, olim, city, loc in report["protected_low"]:
            print("  id=%d osm=%d %s | %s" % (cid, olim, city, loc[:60]))
    if report["protected_ovr"]:
        print("Защищено официальных зон overrides (%d):" % len(report["protected_ovr"]))
        for cid, ovlim, city, loc in report["protected_ovr"]:
            print("  id=%d override=%d %s | %s" % (cid, ovlim, city, loc[:60]))


def main():
    ap = argparse.ArgumentParser(description="Слияние только лимитов скорости в базу камер")
    ap.add_argument("--base", required=True, help="боевая база RadarMap/Resources/cameras.json")
    ap.add_argument("--source", required=True, help="источник скоростей (JSON с radars/raw_fields)")
    ap.add_argument("--osm-limits", help="speed_limits_v2.json для защиты зон <60 и сверки")
    ap.add_argument("--overrides", help="limit_overrides.json для защиты официальных зон (80)")
    ap.add_argument("--overwrite", action="store_true", help="перезаписать уже проставленные speedLimit")
    ap.add_argument("--apply", action="store_true", help="записать результат в --base")
    args = ap.parse_args()

    with open(args.base, encoding="utf-8") as f:
        base = json.load(f)
    with open(args.source, encoding="utf-8") as f:
        source_doc = json.load(f)

    records, source_stats = read_source(source_doc)
    osm_grid = OsmLimitGrid.from_file(args.osm_limits) if args.osm_limits else None
    overrides = VerifiedOverrides.from_file(args.overrides) if args.overrides else None

    result, report = merge_limits(base, records, osm_grid=osm_grid, overrides=overrides,
                                  overwrite=args.overwrite)
    ok, why = verify(base, result)
    print_report(source_stats, report)
    print("Проверка инварианта:", why)
    if not ok:
        print("ОТКАЗ: база не тронута", file=sys.stderr)
        return 1

    if not args.apply:
        print("(показ без записи; повторите с --apply)")
        return 0

    tmp = args.base + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(result, f, ensure_ascii=False, separators=(",", ":"))
    os.replace(tmp, args.base)
    print("записано:", args.base)
    return 0


if __name__ == "__main__":
    sys.exit(main())
