#!/usr/bin/env python3
"""Лимит из собранного файла в точке: «сейчас здесь: 60» для панели.

Ответ тот же, что даст приложение: LimitIndex.matchHit в SpeedLimitService.swift
берёт ближайшую дорогу по оси курса (±40°, дорога двусторонняя — в файле нет
oneway), не тротуар, и доплачивает метрами за мелкий класс, чтобы дублёр вдоль
проспекта не побеждал сам проспект. Без азимута — просто ближайшая, как
карточка камеры. Расхождение с приложением сделало бы подсказку панели враньём.

Модуль самостоятельный (stdlib, без импортов проекта): панель грузит его без
сборщика лимитов.
"""
import json
import math
import os
import threading

# Как у клиента (LimitIndex.matchHit / AppConfig.limit*PenaltyMeters).
AXIS_DEGREES = 40
MINOR_PENALTY_METERS = 6     # tertiary, residential
SERVICE_PENALTY_METERS = 12  # service
PEDESTRIAN = 8
_PENALTY = {5: MINOR_PENALTY_METERS, 6: MINOR_PENALTY_METERS, 7: SERVICE_PENALTY_METERS}

# Клетка индекса: 0.01° ≈ 1 км, точка смотрит в свою и восемь соседних.
_CELL = 100

_cache = {}
_lock = threading.Lock()


class Segments(list):
    """Список сегментов с сеточным индексом: 21 тысяча сегментов на каждый щелчок — много."""

    def __init__(self, items=()):
        super().__init__(items)
        self.grid = {}
        for index, segment in enumerate(self):
            flat = _flat(segment)
            if len(flat) < 4:
                continue
            rows = [math.floor(v * _CELL) for v in flat[0::2]]
            cols = [math.floor(v * _CELL) for v in flat[1::2]]
            for row in range(min(rows), max(rows) + 1):
                for col in range(min(cols), max(cols) + 1):
                    self.grid.setdefault((row, col), []).append(index)

    def around(self, lat, lon):
        row, col = math.floor(lat * _CELL), math.floor(lon * _CELL)
        seen = set()
        for d_row in (-1, 0, 1):
            for d_col in (-1, 0, 1):
                for index in self.grid.get((row + d_row, col + d_col), ()):
                    if index not in seen:
                        seen.add(index)
                        yield self[index]


def _flat(segment):
    """Формат 2 — [limit, cls, flat], формат 1 — [limit, flat]."""
    return segment[2] if len(segment) >= 3 else segment[1]


def _cls(segment):
    return segment[1] if len(segment) >= 3 else None


def load_segments(path):
    """Сегменты файла лимитов; файл читается заново, только если сменились mtime или размер."""
    stat = os.stat(path)
    key = (stat.st_mtime_ns, stat.st_size)
    with _lock:
        cached = _cache.get(path)
        if cached and cached[0] == key:
            return cached[1]
    with open(path, encoding="utf-8") as handle:
        doc = json.load(handle)
    segments = doc.get("segments") if isinstance(doc, dict) else None
    if not isinstance(segments, list):
        raise ValueError("%s: нет списка segments" % path)
    built = Segments(segment for segment in segments
                     if isinstance(segment, list) and len(segment) in (2, 3))
    with _lock:
        _cache[path] = (key, built)
    return built


def _project(lat, lon, a, b):
    """Метры до отрезка ab и азимут ab (локальная проекция: десятки метров)."""
    scale = math.cos(math.radians(lat))
    ax, ay = (a[1] - lon) * scale, a[0] - lat
    bx, by = (b[1] - lon) * scale, b[0] - lat
    dx, dy = bx - ax, by - ay
    squared = dx * dx + dy * dy
    t = 0.0 if squared == 0 else max(0.0, min(1.0, -(ax * dx + ay * dy) / squared))
    distance = math.hypot(ax + t * dx, ay + t * dy) * 111320.0
    return distance, math.degrees(math.atan2(dx, dy)) % 360


def _axis_matches(first, second):
    diff = abs(first - second) % 360
    diff = min(diff, 360 - diff)
    return min(diff, 180 - diff) <= AXIS_DEGREES


def limit_at(segments, lon, lat, bearing=None, meters=20):
    """(лимит, класс) дороги у точки или None.

    bearing — азимут движения или оси (0–360): тогда только дороги по этой оси,
    без тротуаров и с доплатой за мелкий класс, как при езде. Класс у формата 1
    — None.
    """
    candidates = segments.around(lat, lon) if isinstance(segments, Segments) else segments
    best = None
    for segment in candidates:
        cls = _cls(segment)
        if bearing is not None and cls == PEDESTRIAN:
            continue
        flat = _flat(segment)
        local = None
        for i in range(0, len(flat) - 3, 2):
            a, b = (flat[i], flat[i + 1]), (flat[i + 2], flat[i + 3])
            if a == b:
                continue
            distance, axis = _project(lat, lon, a, b)
            if distance > meters or (local is not None and distance >= local):
                continue
            if bearing is not None and not _axis_matches(axis, bearing):
                continue
            local = distance
        if local is None:
            continue
        score = local + (_PENALTY.get(cls, 0) if bearing is not None else 0)
        if best is None or score < best[0]:
            best = (score, segment[0], cls)
    return None if best is None else (best[1], best[2])
