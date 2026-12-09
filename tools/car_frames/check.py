#!/usr/bin/env python3
"""Проверка кадров экрана машины и плитки по строкам «КАДР» — без глаз.

    python3 tools/car_frames/check.py <журнал> [<журнал> ...] [--all]
    xcrun simctl spawn <UDID> log stream ... | python3 tools/car_frames/check.py -

Строку пишет приложение с `-logDriveFrame` (Models/DriveFrameLine.swift):
`КАДР ключ=значение ...`. Берутся только строки карт машины (с `meY`); по
умолчанию — последняя строка каждого кадра (поверхность × размер × тема ×
сцена): первые секунды сцены камера ещё плывёт. `--all` — все строки.

Правила (этап А плана 29.11):
  - «я» на 0,84–0,90 высоты, когда курс известен и камера рядом держится не
    «в любую сторону» — экран машины и плитка, где машина рядом с прибором
    (узкая плитка ставит её над прибором, на 0,62);
  - «я» не пересекает ни одну плашку;
  - плитка на быстрой дороге (60–80 км/ч), без развилки в окне: впереди
    ≥ 400 м, наклон ≥ 55° (с 09.12 до 50 км/ч — городская ступень полос);
  - тревожный значок на плитке ≤ 28 pt (ромб треноги 0,72 × 38 = 27,4);
  - маршрут есть — видна линия или лента.

Выход: 0 — зелёный; 1 — нарушение (строка «что и где» на каждое); 2 — строк нет.
"""
import argparse
import sys

ME_Y_MIN, ME_Y_MAX = 0.84, 0.90
TILE_AHEAD_MIN_M = 400
TILE_PITCH_MIN = 55.0
TILE_SPEED_KMH = (60, 80)
# DriveCamera.maneuverWindowMax: ближе развилка — кадр ведёт к ней, а не вперёд.
MANEUVER_WINDOW_M = 450
TILE_ALERT_MAX_PT = 28.0
TILE = "плитка"
CAR = "машина"


def parse(line):
    """Строка журнала → словарь ключей или None, если это не кадр машины."""
    at = line.find("КАДР ")
    if at < 0:
        return None
    fields = {}
    for token in line[at + len("КАДР "):].split():
        key, sep, value = token.partition("=")
        if sep:
            fields[key] = value
    if "поверхность" not in fields or "meY" not in fields:
        return None
    return fields


def rect(text):
    try:
        x, y, w, h = (float(v) for v in text.split(","))
    except ValueError:
        return None
    return (x, y, w, h) if w > 0 and h > 0 else None


def intersects(a, b):
    ax, ay, aw, ah = a
    bx, by, bw, bh = b
    return ax < bx + bw and bx < ax + aw and ay < by + bh and by < ay + ah


def number(fields, key):
    value = fields.get(key, "-")
    try:
        return float(value)
    except ValueError:
        return None


def where(fields):
    return " ".join(fields.get(k, "?") for k in ("поверхность", "размер", "тема", "сцена"))


def problems(fields):
    """Нарушения одной строки — список «что не так»."""
    found = []
    surface = fields["поверхность"]
    me_y = number(fields, "meY")
    # Без курса камера рядом держится в любую сторону — машина выше (carPlayNoCourseMeShare).
    course = fields.get("курс") == "1" and fields.get("камера_любая") != "1"
    beside = surface == CAR or (surface == TILE and fields.get("низ") == "рядом")
    if course and beside and me_y is not None and not ME_Y_MIN <= me_y <= ME_Y_MAX:
        found.append(f"meY={me_y:.3f} вне {ME_Y_MIN:.2f}–{ME_Y_MAX:.2f}")

    me = rect(fields.get("я", ""))
    if me:
        for key, value in sorted(fields.items()):
            if not key.startswith("плашка."):
                continue
            panel = rect(value)
            if panel and intersects(me, panel):
                found.append(f"«я» {fields['я']} пересекает {key[len('плашка.'):]} {value}")

    if surface == TILE:
        speed = number(fields, "скорость")
        maneuver = number(fields, "развилка")
        cruising = (speed is not None and TILE_SPEED_KMH[0] <= speed <= TILE_SPEED_KMH[1]
                    and fields.get("стоим") == "0"
                    and (maneuver is None or maneuver >= MANEUVER_WINDOW_M))
        if cruising:
            ahead = number(fields, "впереди")
            pitch = number(fields, "наклон")
            if ahead is None or ahead < TILE_AHEAD_MIN_M:
                found.append(f"впереди={fields.get('впереди')} м < {TILE_AHEAD_MIN_M} на {speed:.0f} км/ч")
            if pitch is None or pitch < TILE_PITCH_MIN:
                found.append(f"наклон={fields.get('наклон')}° < {TILE_PITCH_MIN:.0f} на {speed:.0f} км/ч")
        alert = number(fields, "тревога")
        if alert is not None and alert > TILE_ALERT_MAX_PT:
            found.append(f"тревожный значок {alert:.1f} pt > {TILE_ALERT_MAX_PT:.0f}")

    if fields.get("маршрут") == "1" and fields.get("линия") != "1" and fields.get("лента") != "1":
        found.append("маршрут есть, а ни линии, ни ленты")
    return found


def frames(lines, every=False):
    """Строки кадров: последняя на кадр или все (по порядку)."""
    parsed = [f for f in (parse(line) for line in lines) if f]
    if every:
        return parsed
    last = {}
    for fields in parsed:
        last[where(fields)] = fields
    return list(last.values())


def run(lines, every=False, out=None):
    out = out or sys.stdout
    checked = frames(lines, every)
    if not checked:
        print("НЕТ ДАННЫХ: строк «КАДР» карт машины нет (-logDriveFrame?)", file=out)
        return 2
    red = 0
    for fields in checked:
        for problem in problems(fields):
            red += 1
            print(f"КРАСНЫЙ {where(fields)}: {problem}", file=out)
    if red:
        print(f"Итог: {red} нарушений на {len(checked)} кадрах", file=out)
        return 1
    print(f"ЗЕЛЁНЫЙ: {len(checked)} кадров", file=out)
    return 0


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("logs", nargs="+", help="файлы журнала или «-» для stdin")
    parser.add_argument("--all", action="store_true", help="проверять все строки, а не последнюю на кадр")
    args = parser.parse_args(argv)
    lines = []
    for path in args.logs:
        if path == "-":
            lines.extend(sys.stdin.read().splitlines())
        else:
            with open(path, encoding="utf-8", errors="replace") as handle:
                lines.extend(handle.read().splitlines())
    return run(lines, every=args.all)


if __name__ == "__main__":
    sys.exit(main())
