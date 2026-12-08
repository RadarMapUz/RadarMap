"""Подсчёт событий Perf из экспорта xctrace (таблица os-signpost).

Экспорт сжимает повторы: значение даётся один раз с id, дальше — ref на него.
Колонки строки идут в порядке схемы (<schema><col><mnemonic>).
"""
import sys
import xml.etree.ElementTree as ET
from collections import Counter

SUBSYSTEM = "uz.radarmap.ios"
CATEGORY = "perf"


def value(node, by_id):
    if "ref" in node.attrib:
        node = by_id.get(node.attrib["ref"], node)
    return node.attrib.get("fmt") or (node.text or "")


def count(xml_text):
    root = ET.fromstring(xml_text)
    by_id = {n.attrib["id"]: n for n in root.iter() if "id" in n.attrib}
    counts = Counter()
    for node in root.iter("node"):
        schema = node.find("schema")
        if schema is None:
            continue
        cols = [c.findtext("mnemonic") for c in schema.findall("col")]
        for row in node.findall("row"):
            fields = dict(zip(cols, (value(c, by_id) for c in row)))
            if fields.get("subsystem") != SUBSYSTEM or fields.get("category") != CATEGORY:
                continue
            kind = fields.get("event-type", "")
            if kind in ("Event", "Begin"):
                counts[fields.get("name", "?")] += 1
    return counts


def main():
    path = sys.argv[1]
    seconds = float(sys.argv[2]) if len(sys.argv) > 2 else 0
    with open(path, encoding="utf-8") as f:
        counts = count(f.read())
    if not counts:
        print("событий Perf нет: DEBUG-сборка? приложение запущено?")
        return
    for name, n in sorted(counts.items()):
        rate = f"  {n / seconds:6.2f}/с" if seconds else ""
        print(f"{name:18} {n:6}{rate}")


if __name__ == "__main__":
    main()
