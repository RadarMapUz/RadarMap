#!/usr/bin/env python3
"""Счётчики интерфейса по исходникам: кегли, веса, радиусы числом, сырые кривые анимации.

    python3 tools/ui_lint/report.py            # таблица
    python3 tools/ui_lint/report.py --check    # хуже базы → выход 1
    python3 tools/ui_lint/report.py --update   # записать базу, если ничего не стало хуже

План docs/plan_ui_2026-12-07.md, этап 145. Читает RadarMap/{Features,CarPlay,App,DesignSystem},
строки-комментарии пропускает. Кегль прижимается к шкале так же, как Font.snapType: ближайшая
ступень из Theme.typeSteps, при равном расстоянии — большая.

База (baseline.json) — храповик. Счётчики «числом» (радиусы, кривые, системные шрифты,
.plain-кнопки) расти не могут вовсе. Доли мелкого кегля и жирного веса могут вырасти не
больше чем на SHARE_TOLERANCE процентного пункта: новый экран со своими подписями — не повод
ронять проверку, а вот возврат к прежнему перекосу — повод.
"""
import argparse
import json
import os
import re
import sys
from collections import Counter, defaultdict

HERE = os.path.dirname(os.path.abspath(__file__))
DEFAULT_ROOT = os.path.dirname(os.path.dirname(HERE))
BASELINE = os.path.join(HERE, "baseline.json")
DIRS = ("Features", "CarPlay", "App", "DesignSystem")
SHARE_TOLERANCE = 1.0

FONT = re.compile(r"\.(denseNumeral|numeral|dense|rounded)\((\d+)(?:,\s*\.([a-z]+))?")
RADIUS = re.compile(r"cornerRadius(?::\s*|\()(\d+)")
CURVE = re.compile(r"\.(easeInOut|easeOut|easeIn|linear|spring|snappy|smooth|bouncy|"
                   r"interactiveSpring|interpolatingSpring)\b")
PLAIN = re.compile(r"\.buttonStyle\(\.(plain|borderless)\)")
SYSTEM_FONT = re.compile(r"\.font\(\.(system|largeTitle|title|title2|title3|headline|"
                         r"subheadline|body|callout|footnote|caption|caption2)\b")
STEPS = re.compile(r"typeSteps:\s*\[CGFloat\]\s*=\s*\[([^\]]+)\]")
CURVE_HOME = os.path.join("DesignSystem", "Motion.swift")
BOLD = ("semibold", "bold", "heavy", "black")


def type_steps(root):
    path = os.path.join(root, "RadarMap", "DesignSystem", "Theme.swift")
    with open(path, encoding="utf-8") as f:
        match = STEPS.search(f.read())
    if not match:
        sys.exit(f"нет typeSteps в {path}")
    return [float(x) for x in match.group(1).split(",")]


def snap(size, steps):
    if size <= steps[0]:
        return steps[0]
    if size >= steps[-1]:
        return steps[-1]
    best, gap = steps[-1], float("inf")
    for step in steps:
        if abs(step - size) <= gap:
            best, gap = step, abs(step - size)
    return best


def area(rel):
    parts = rel.split(os.sep)
    return parts[1] if parts[0] == "Features" and len(parts) > 2 else parts[0]


def sources(root):
    base = os.path.join(root, "RadarMap")
    for top in DIRS:
        for folder, _, names in os.walk(os.path.join(base, top)):
            for name in sorted(names):
                if name.endswith(".swift"):
                    path = os.path.join(folder, name)
                    yield os.path.relpath(path, base), path


def measure(root):
    steps = type_steps(root)
    sizes, weights = Counter(), Counter()
    per_area = defaultdict(Counter)
    counts = Counter()
    for rel, path in sources(root):
        with open(path, encoding="utf-8") as f:
            for line in f:
                code = line.strip()
                if code.startswith("//"):
                    continue
                for _, size, weight in FONT.findall(code):
                    step = int(snap(float(size), steps))
                    sizes[step] += 1
                    weights[weight or "regular"] += 1
                    per_area[area(rel)][step] += 1
                counts["radius_literals"] += len(RADIUS.findall(code))
                counts["plain_buttons"] += len(PLAIN.findall(code))
                counts["system_fonts"] += len(SYSTEM_FONT.findall(code))
                if rel != CURVE_HOME:
                    counts["raw_curves"] += len(CURVE.findall(code))
    smallest = int(steps[0])
    total = sum(sizes.values())

    def share(part, whole):
        return round(part * 100 / whole, 1) if whole else 0.0

    shares = {"small_type.total": share(sizes[smallest], total),
              "bold_weight.total": share(sum(weights[w] for w in BOLD), total)}
    for name, counter in per_area.items():
        shares[f"small_type.{name}"] = share(counter[smallest], sum(counter.values()))
    return {"steps": [int(s) for s in steps], "fonts_total": total,
            "sizes": dict(sorted(sizes.items())), "weights": dict(weights.most_common()),
            "areas": {k: dict(sorted(v.items())) for k, v in sorted(per_area.items())},
            "counts": dict(sorted(counts.items())), "shares": dict(sorted(shares.items()))}


def regressions(current, baseline):
    worse = []
    for key, limit in baseline.get("counts", {}).items():
        value = current["counts"].get(key, 0)
        if value > limit:
            worse.append(f"{key}: {value} > {limit}")
    for key, limit in baseline.get("shares", {}).items():
        value = current["shares"].get(key, 0.0)
        if value > limit + SHARE_TOLERANCE:
            worse.append(f"{key}: {value} % > {limit} % + {SHARE_TOLERANCE}")
    return worse


def table(m):
    total = m["fonts_total"]
    lines = [f"Текстовых стилей: {total}"]
    lines.append("Кегль: " + "  ".join(
        f"{s}:{n} ({n * 100 / total:.0f} %)" for s, n in m["sizes"].items()))
    lines.append("Вес: " + "  ".join(f"{w} {n}" for w, n in m["weights"].items()))
    smallest = m["steps"][0]
    lines.append(f"Кегль {smallest} по разделам:")
    for name, counter in m["areas"].items():
        whole = sum(counter.values())
        lines.append(f"  {name:<14} {counter.get(smallest, 0):>4} из {whole:<4}"
                     f" {m['shares'][f'small_type.{name}']:>5} %")
    lines.append("Числом: " + "  ".join(f"{k} {v}" for k, v in m["counts"].items()))
    return "\n".join(lines)


def load_baseline():
    if not os.path.exists(BASELINE):
        return None
    with open(BASELINE, encoding="utf-8") as f:
        return json.load(f)


def write_baseline(m):
    data = {"counts": m["counts"], "shares": m["shares"]}
    with open(BASELINE, "w", encoding="utf-8") as f:
        json.dump(data, f, indent=2, ensure_ascii=False, sort_keys=True)
        f.write("\n")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--root", default=DEFAULT_ROOT)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--check", action="store_true")
    mode.add_argument("--update", action="store_true")
    parser.add_argument("--json", action="store_true")
    args = parser.parse_args(argv)

    current = measure(args.root)
    print(json.dumps(current, ensure_ascii=False, indent=2) if args.json else table(current))
    if not (args.check or args.update):
        return 0
    baseline = load_baseline()
    worse = regressions(current, baseline) if baseline else []
    if worse:
        print("\nХуже базы:\n  " + "\n  ".join(worse))
        return 1
    if args.update:
        write_baseline(current)
        print(f"\nБаза записана: {os.path.relpath(BASELINE, args.root)}")
    elif baseline is None:
        print("\nБазы нет — запустите --update")
        return 1
    else:
        print("\nНе хуже базы")
    return 0


if __name__ == "__main__":
    sys.exit(main())
