import json, math, re, sys, unicodedata
Q = json.load(open(sys.argv[1])); R = json.load(open(sys.argv[2]))
verbose = "-v" in sys.argv
def fold(s):
    s = unicodedata.normalize("NFC", s.lower()).replace("ё", "е")
    return re.sub("[ʻʼ’‘`'´]", "", s)
def km(a, b):
    k = math.cos(math.radians(a[0])) * 111.32
    return math.hypot((a[0]-b[0]) * 111.32, (a[1]-b[1]) * k)
def house_ok(want, got):
    norm = lambda h: fold(h).replace("а", "a").replace("б", "b").replace(" ", "")
    return norm(want) == norm(got)
def hit(e, row):
    if e["rx"] and not re.search(e["rx"], fold(row["title"])): return False
    if e["near"] and km(e["near"], (row["lat"], row["lon"])) > e["km"]: return False
    if e["house"] and not house_ok(e["house"], row["house"]): return False
    if e["kind"] and e["kind"].startswith("venue") and row["kind"] != e["kind"]: return False
    return True
groups = {}; tot = [0, 0, 0]; gaps = [0, 0]; dups = 0
for e, r in zip(Q, R["results"]):
    rows = r["rows"]
    if e["kind"] and e["kind"].startswith("category"):
        ok1 = ok3 = r["category"] == int(e["kind"].split(":")[1])
    else:
        flags = [hit(e, x) for x in rows]
        ok1 = bool(flags[:1] and flags[0]); ok3 = any(flags[:3])
    names = [fold(x["title"]).split(",")[0] for x in rows[:3]]
    base = [re.sub(r"\b(kochasi|koch|shoh|street|avenue|улица|проспект)\b", "", n).strip() for n in names]
    dup = len(base) != len(set(base)) and not e["house"]
    dups += dup
    g = groups.setdefault(e["group"], [0, 0, 0]); g[0] += 1; g[1] += ok1; g[2] += ok3
    if e["gap"]: gaps[0] += 1; gaps[1] += ok3
    else: tot[0] += 1; tot[1] += ok1; tot[2] += ok3
    if verbose or not ok1:
        mark = "✓" if ok1 else ("~" if ok3 else "✗")
        top = " | ".join(f'{x["title"]} [{x["kind"]}, {km((41.3111,69.2797),(x["lat"],x["lon"])):.1f} км]' for x in rows[:3]) or "— пусто —"
        print(f'{mark} {e["q"]!r:42} → {top}{"  (дубли)" if dup else ""}')
print()
for k, (n, a, b) in groups.items(): print(f"{k:14} {a}/{n} первым, {b}/{n} в тройке")
print(f"\nИТОГО без пробелов данных: первым {tot[1]}/{tot[0]} ({100*tot[1]//tot[0]}%), в тройке {tot[2]}/{tot[0]} ({100*tot[2]//tot[0]}%)")
print(f"Ориентиры, которых нет в данных: найдено {gaps[1]}/{gaps[0]}")
print(f"Дубли одной улицы в тройке: {dups}; сборка индекса {R['build_s']:.2f} с, самый медленный запрос {1000*R['slowest_s']:.0f} мс")
