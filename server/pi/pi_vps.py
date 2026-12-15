#!/usr/bin/env python3
"""VPS-сторона сборок на офисном Pi (server/pi/README.md).

Pi сам ходит на VPS через шлюз radarmap-pi-gate, забирает код и выгрузку OSM
только чтением и кладёт собранное архивом в ящик pi/inbox. Принимает кандидата
крон этого же сценария: проверяет его и ставит туда, откуда работает прежняя
логика — дороги в work/roads_tiles_candidate (публикует мак владельца),
граф в osrm-mld/candidate-Д и ch-candidate-Д (подмена — graph_refresh.py switch).

    pi_vps.py info | status | get-code | get-roads-pbf | get-edits | get-route-patches | want-roads
    pi_vps.py osrm-manifest mld|ch | get-osrm-live mld|ch
    pi_vps.py put-candidate ИМЯ SHA256 БАЙТ          архив на stdin
    pi_vps.py cameras-check                          реестр МВД → кандидат базы (как недельный крон)
    pi_vps.py accept roads|osrm [--now]              крон; --now — без ночного окна
    pi_vps.py check                                  крон: пришёл ли кандидат дорог

Коды: 0 — готово или нечего делать, 1 — ошибка или кандидат отвергнут,
75 — сейчас нельзя (сервер занят, мало места, не ночь), повторить позже.
Python 3.10 (VPS): без match и без новых модулей.
"""
import datetime
import fcntl
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tarfile
import time
import urllib.error
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
SERVER = os.path.dirname(HERE)
OSRM_CODE = os.path.join(SERVER, "osrm")

BASE = os.environ.get("RADARMAP_BASE", "/opt/radarmap")
PI = os.path.join(BASE, "pi")
CODE = os.path.join(PI, "code")
INBOX = os.path.join(PI, "inbox")
# Взятый в приём архив переезжает сюда: put-candidate пишет только в ящик и
# не может подменить файл между проверкой и распаковкой.
ACCEPTING = os.path.join(PI, "accepting")
STATUS_FILE = os.path.join(PI, "status.json")
# Запрос «Выпустить сейчас» из панели: {"at": ISO, "by": логин}. Снимает приём кандидата.
WANT_ROADS = os.path.join(PI, "want-roads.json")
WORK = os.environ.get("RADARMAP_WORK", os.path.join(BASE, "work"))
WEBROOT = os.environ.get("RADARMAP_WEBROOT", os.path.join(BASE, "www"))
API = os.environ.get("RADARMAP_API", os.path.join(BASE, "api"))
DB = os.environ.get("RADARMAP_DB", os.path.join(API, "reports.db"))
MLD_ROOT = os.environ.get("RADARMAP_OSRM_MLD", os.path.join(BASE, "osrm-mld"))
ROADS_LOCK = os.environ.get("RADARMAP_ROADS_LOCK", "/var/lock/radarmap-roads.lock")
DOCKER = os.environ.get("RADARMAP_DOCKER", "docker")
PBF = os.path.join(WORK, "uzbekistan.osm.pbf")
CANDIDATE = os.path.join(WORK, "roads_tiles_candidate")

CH_CONTAINER = "radarmap-osrm"
MLD_CONTAINER = "radarmap-osrm-mld"
PROBE_CONTAINER = "radarmap-pi-probe"
PROBE_PORT = int(os.environ.get("RADARMAP_PI_PROBE_PORT", "8095"))
REF_PORT = int(os.environ.get("RADARMAP_PI_REF_PORT", "8092"))

KINDS = ("roads", "osrm-mld", "osrm-ch")
NAME_RE = re.compile(r"^(roads|osrm-mld|osrm-ch)-(\d{4}-\d{2}-\d{2})(T\d{4})?\.tgz$")
MAX_BYTES = {"roads": 1_500_000_000, "osrm-mld": 2_000_000_000, "osrm-ch": 2_000_000_000}
UNPACK_FACTOR = 5                 # архив + распакованное, с запасом
DISK_RESERVE = 2 << 30
ROADS_INODES_RESERVE = 350_000    # сверх файлов кандидата: публикации нужно своё (radarmap-vps-inodes)
ROADS_LOAD_MAX = 1.5
ROADS_MEM_MIN_MB = 500
OSRM_FILE_RE = re.compile(r"^(uzbekistan\.osrm(\.[a-z_]+)?|manifest\.txt|SHA256SUMS|PI-BUILD\.json)$")
# Ворота пробы кандидата OSRM против боевого CH (8092, тот же профиль, без пробок).
PROBE_RATIO = (0.67, 1.5)
PROBE_OUTLIERS_MAX = 0.10
OSRM_STALE_DAYS = 40


def log(*args):
    print(time.strftime("%Y-%m-%dT%H:%M:%S"), *args, flush=True)


def fail(msg, code=1):
    print(msg, file=sys.stderr, flush=True)
    return code


# ---------------------------------------------------------------- состояние

def load_status():
    try:
        with open(STATUS_FILE) as f:
            return json.load(f)
    except (OSError, ValueError):
        return {}


def save_status(status):
    os.makedirs(PI, exist_ok=True)
    tmp = STATUS_FILE + ".tmp"
    with open(tmp, "w") as f:
        json.dump(status, f, ensure_ascii=False, indent=1)
    os.replace(tmp, STATUS_FILE)


def set_status(key, **fields):
    os.makedirs(PI, exist_ok=True)
    fd = os.open(STATUS_FILE + ".lock", os.O_WRONLY | os.O_CREAT, 0o644)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX)
        status = load_status()
        entry = status.get(key) or {}
        entry.update(fields)
        status[key] = entry
        save_status(status)
    finally:
        os.close(fd)


def notify(text):
    """Владельцу тем же каналом, что сторож (admin.conf). Не доставили — не беда."""
    try:
        sys.path.insert(0, API)
        import notify as nt  # noqa: E402
        ok, why = nt.send_now("Pi-сборки: " + text)
        if not ok:
            log("уведомление не ушло:", why)
    except Exception as e:  # noqa: BLE001 — уведомление не часть приёма
        log("уведомление не ушло:", e.__class__.__name__, e)


def newer(a, b):
    """a позже b; наивное и с поясом время несравнимо — тогда «нет»."""
    try:
        return a > b
    except TypeError:
        return False


def now_iso():
    return datetime.datetime.now().astimezone().isoformat(timespec="seconds")


def parse_iso(value):
    try:
        return datetime.datetime.fromisoformat(value)
    except (TypeError, ValueError):
        return None


# ------------------------------------------------- «Выпустить сейчас» (панель)

def read_want(path=None):
    """Запрос на сборку дорог или None (нет файла, битый, без времени)."""
    try:
        with open(path or WANT_ROADS) as f:
            want = json.load(f)
    except (OSError, ValueError):
        return None
    if not isinstance(want, dict) or parse_iso(want.get("at")) is None:
        return None
    return want


def request_roads(by, now=None, path=None):
    """Панель просит собрать дороги сейчас. Прежний невыполненный запрос не
    плодится: возвращается он же. Отвергнутый кандидатом запрос заменяется."""
    path = path or WANT_ROADS
    prev = read_want(path)
    if prev and load_status().get("roads", {}).get("rejected_for") != prev["at"]:
        return prev
    at = (now or datetime.datetime.now().astimezone()).isoformat(timespec="seconds")
    want = {"at": at, "by": str(by)}
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = f"{path}.tmp-{os.getpid()}"
    with open(tmp, "w") as f:
        json.dump(want, f, ensure_ascii=False)
    os.replace(tmp, path)
    return want


def request_satisfied(want, built_at, picked_at):
    """Кандидат закрывает запрос, только если Pi взял правки уже после запроса
    и собрал позже запроса: сборка, начатая раньше, правок запроса не знает."""
    at, built, picked = parse_iso(want.get("at")), parse_iso(built_at), parse_iso(picked_at)
    if not (at and built and picked):
        return False
    return newer(built, at) and newer(picked, at)


def mark_picked(want):
    """Pi забрал правки для сборки (get-edits) при висящем запросе — первый раз."""
    if want and load_status().get("roads", {}).get("picked_for") != want["at"]:
        set_status("roads", picked_at=now_iso(), picked_for=want["at"])


def roads_progress(now=None):
    """Этап запроса для панели: idle|requested|building|received|accepted|rejected."""
    now = now or datetime.datetime.now().astimezone()
    roads = load_status().get("roads") or {}
    spent = roads.get("minutes")
    est = int(spent) if isinstance(spent, (int, float)) and spent > 0 else 240
    out = {"stage": "idle", "requested_at": None, "by": None, "started_at": None, "received_at": None,
           "accepted_at": None, "error": None, "eta_minutes": 0}
    want = read_want()
    if want:
        at = want["at"]
        out.update(stage="requested", requested_at=at, by=want.get("by"), eta_minutes=est + 10)
        picked = roads.get("picked_at") if roads.get("picked_for") == at else None
        if picked:
            elapsed = (now - parse_iso(picked)).total_seconds() / 60
            out.update(stage="building", started_at=picked, eta_minutes=max(5, int(est - elapsed)))
            if newer(parse_iso(roads.get("received")), parse_iso(picked)):
                out.update(stage="received", received_at=roads.get("received"), eta_minutes=60)
        if roads.get("rejected_for") == at:
            out.update(stage="rejected", error=roads.get("rejected_reason"), eta_minutes=0)
        return out
    last = roads.get("last_request") or {}
    done = parse_iso(last.get("accepted_at"))
    if done and (now - done).total_seconds() < 3 * 86400:
        out.update(stage="accepted", requested_at=last.get("at"), by=last.get("by"), started_at=last.get("picked_at"),
                   received_at=last.get("received_at"), accepted_at=last.get("accepted_at"))
    return out


# ------------------------------------------------------------------ система

def disk(path=BASE):
    st = os.statvfs(path)
    return st.f_bavail * st.f_frsize, st.f_favail


def mem_avail_mb():
    try:
        with open("/proc/meminfo") as f:
            for line in f:
                if line.startswith("MemAvailable:"):
                    return int(line.split()[1]) // 1024
    except OSError:
        pass
    return 0


def lock_busy(path):
    """Держит ли кто-то замок flock (update_roads.sh или приём дорог)."""
    try:
        fd = os.open(path, os.O_WRONLY | os.O_CREAT, 0o644)
    except OSError:
        return False
    try:
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        fcntl.flock(fd, fcntl.LOCK_UN)
        return False
    except OSError:
        return True
    finally:
        os.close(fd)


def take_lock(path):
    """Замок без ожидания: fd или None, если занят."""
    fd = os.open(path, os.O_WRONLY | os.O_CREAT, 0o644)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        return fd
    except OSError:
        os.close(fd)
        return None


class Locked:
    """flock с ожиданием (короткие правки ящика)."""

    def __init__(self, path):
        self.path = path

    def __enter__(self):
        os.makedirs(os.path.dirname(self.path), exist_ok=True)
        self.fd = os.open(self.path, os.O_WRONLY | os.O_CREAT, 0o644)
        fcntl.flock(self.fd, fcntl.LOCK_EX)
        return self

    def __exit__(self, *exc):
        os.close(self.fd)


def inbox_lock():
    return Locked(os.path.join(PI, "inbox.lock"))


def nice_run(cmd, **kw):
    io = ["ionice", "-c3"] if shutil.which("ionice") else []
    return subprocess.run(["nice", "-n", "19", *io, *cmd], **kw)


def verify_sums(root, sums_path):
    """sha256sum -c на Python: [(файл, причина)] несошедшихся, пусто — всё сошлось."""
    bad = []
    with open(sums_path) as f:
        for line in f:
            line = line.rstrip("\n")
            if not line:
                continue
            want, _, rel = line.partition("  ")
            if not re.match(r"^[0-9a-f]{64}$", want) or not rel or rel.startswith("/") or ".." in rel.split("/"):
                bad.append((rel or line, "строка не по форме"))
                continue
            full = os.path.join(root, rel)
            if not os.path.isfile(full):
                bad.append((rel, "нет файла"))
                continue
            h = hashlib.sha256()
            with open(full, "rb") as fh:
                for chunk in iter(lambda: fh.read(1 << 20), b""):
                    h.update(chunk)
            if h.hexdigest() != want:
                bad.append((rel, "sha"))
    return bad


def rm_tree(path):
    if os.path.lexists(path):
        nice_run(["rm", "-rf", path], check=True)


def file_md5(path):
    """md5 выгрузки с кэшем по размеру и времени: info зовут часто."""
    st = os.stat(path)
    cache_path = os.path.join(PI, "pbf_md5.json")
    key = f"{st.st_size}:{st.st_mtime_ns}"
    try:
        with open(cache_path) as f:
            cache = json.load(f)
        if cache.get("key") == key:
            return cache["md5"]
    except (OSError, ValueError):
        pass
    h = hashlib.md5()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    md5 = h.hexdigest()
    try:
        os.makedirs(PI, exist_ok=True)
        with open(cache_path, "w") as f:
            json.dump({"key": key, "md5": md5}, f)
    except OSError:
        pass
    return md5


def candidate_built_at(path=CANDIDATE):
    try:
        with open(os.path.join(path, "roads_report.json")) as f:
            return json.load(f).get("built_at")
    except (OSError, ValueError):
        return None


# ------------------------------------------------------- команды шлюза (чтение)

def cmd_info():
    out = {"now": now_iso(), "roads_busy": lock_busy(ROADS_LOCK)}
    if os.path.exists(PBF):
        st = os.stat(PBF)
        out["roads_pbf"] = {"bytes": st.st_size, "md5": file_md5(PBF),
                            "mtime": datetime.datetime.fromtimestamp(st.st_mtime).astimezone().isoformat(timespec="seconds")}
    idx = os.path.join(WEBROOT, "roads_index_v2.json")
    if os.path.exists(idx):
        out["roads_published"] = datetime.datetime.fromtimestamp(os.path.getmtime(idx)).astimezone().isoformat(
            timespec="seconds")
    cand_path = os.path.join(WEBROOT, "cameras_candidate.json")
    cand = load_points(cand_path)
    if cand is not None:
        try:
            with open(os.path.join(WEBROOT, "version.json")) as f:
                v = json.load(f)
        except (OSError, ValueError):
            v = {}
        out["cameras"] = dict(cameras_diff(None, cand, load_points(os.path.join(WEBROOT, "cameras.json"))),
                              candidate_mtime=datetime.datetime.fromtimestamp(os.path.getmtime(cand_path))
                              .astimezone().isoformat(timespec="seconds"),
                              live_version=v.get("version"), live_updated=v.get("updatedAt"))
    free, inodes = disk()
    out.update(disk_free_mb=free >> 20, inodes_free=inodes,
               inbox=sorted(os.listdir(INBOX)) if os.path.isdir(INBOX) else [],
               accepting=sorted(os.listdir(ACCEPTING)) if os.path.isdir(ACCEPTING) else [],
               candidate_built_at=candidate_built_at(), status=load_status())
    print(json.dumps(out, ensure_ascii=False))
    return 0


def cmd_want_roads():
    """Pi спрашивает, ждёт ли панель сборку дорог: одна строка JSON."""
    want = read_want()
    rejected = want and load_status().get("roads", {}).get("rejected_for") == want["at"]
    print(json.dumps({"want": bool(want and not rejected), "at": want["at"] if want else None}))
    return 0


def cmd_status():
    print(json.dumps(load_status(), ensure_ascii=False, indent=1))
    return 0


def code_entries():
    """(путь на диске, имя в архиве) кода сборок — то, что VPS собрал бы сам."""
    out = []
    server = os.path.join(CODE, "server")
    for root, dirs, files in os.walk(server):
        dirs[:] = sorted(d for d in dirs if d != "__pycache__")
        for name in sorted(files):
            if name.endswith((".pyc",)) or ".bak" in name:
                continue
            full = os.path.join(root, name)
            out.append((full, os.path.join("server", os.path.relpath(full, server))))
    if os.path.isdir(WORK):
        for name in sorted(os.listdir(WORK)):
            if name.endswith(".py") or name == "roads_metrics_live.json":
                out.append((os.path.join(WORK, name), "work/" + name))
        poi = os.path.join(WORK, "poi")
        if os.path.isdir(poi):
            for name in sorted(os.listdir(poi)):
                if re.match(r"^egov_[\w-]+\.geojsonl$", name):
                    out.append((os.path.join(poi, name), "work/poi/" + name))
    for src, arc in ((os.path.join(BASE, "update_roads.sh"), "update_roads.sh"),
                     (os.path.join(WEBROOT, "roads_index_v2.json"), "www/roads_index_v2.json")):
        if os.path.isfile(src):
            out.append((src, arc))
    return out


def cmd_get_code():
    with tarfile.open(fileobj=sys.stdout.buffer, mode="w|gz") as tar:
        for src, arc in code_entries():
            tar.add(src, arcname=arc, recursive=False)
    return 0


def stream_file(path):
    os.nice(10)
    with open(path, "rb") as f:
        shutil.copyfileobj(f, sys.stdout.buffer, 1 << 20)
    sys.stdout.buffer.flush()
    return 0


def read_only_db():
    """База панели только чтением. Нет файла — ошибка: Pi не должен собирать
    «без правок» оттого, что база переехала."""
    import sqlite3
    if not os.path.exists(DB):
        raise SystemExit(f"нет базы {DB}")
    conn = sqlite3.connect(f"file:{DB}?mode=ro", uri=True, timeout=10)
    conn.row_factory = sqlite3.Row
    return conn


def map_edits_module():
    sys.path.insert(0, API)
    import map_edits  # noqa: E402
    return map_edits


def cmd_get_edits():
    """Правки конструктора для тайлов — как admin.py --export-edits, но
    только чтением (тот зовёт init_db). Таблицы нет — правок нет."""
    import sqlite3
    mark_picked(read_want())
    me = map_edits_module()
    conn = read_only_db()
    try:
        try:
            items = me.export_accepted(conn)
        except sqlite3.OperationalError:
            items = []
    finally:
        conn.close()
    print(json.dumps({"version": 1, "updatedAt": time.strftime("%Y-%m-%d"), "items": items},
                     ensure_ascii=False, separators=(",", ":")))
    return 0


def cmd_get_route_patches():
    """Правки маршрута для графа — как admin.py --export-route-patches."""
    import sqlite3
    me = map_edits_module()
    if not hasattr(me, "export_route_patches"):
        print(json.dumps({"version": 1, "items": [], "old_panel": True}))
        return 0
    conn = read_only_db()
    try:
        try:
            payload = me.export_route_patches(conn)
        except sqlite3.OperationalError:
            payload = {"version": 1, "updatedAt": time.strftime("%Y-%m-%d"), "items": []}
    finally:
        conn.close()
    print(json.dumps(payload, ensure_ascii=False, separators=(",", ":")))
    return 0


def docker_out(*args):
    r = subprocess.run([DOCKER, *args], capture_output=True, text=True, timeout=60)
    if r.returncode != 0:
        raise SystemExit(f"docker {' '.join(args[:2])}: {r.stderr.strip()[:200]}")
    return r.stdout.strip()


def live_dir(kind):
    """Каталог боевого графа: эталон стенда MLD или смонтированный в CH."""
    if kind == "mld":
        return os.path.join(MLD_ROOT, "pristine")
    return docker_out("inspect", "-f", '{{range .Mounts}}{{if eq .Destination "/data"}}{{.Source}}{{end}}{{end}}',
                      CH_CONTAINER)


def sha_lines(text):
    return sorted(line.strip() for line in text.splitlines()
                  if re.match(r"^[0-9a-f]{64}  \S+$", line.strip()))


def cmd_osrm_manifest(kind):
    with open(os.path.join(live_dir(kind), "manifest.txt")) as f:
        sys.stdout.write(f.read())
    return 0


def cmd_get_osrm_live(kind):
    """Боевой набор (manifest + файлы из него) — эталон аудита на Pi."""
    os.nice(19)
    path = live_dir(kind)
    with open(os.path.join(path, "manifest.txt")) as f:
        names = [line.split()[1] for line in sha_lines(f.read())]
    if not names or any(not re.match(r"^uzbekistan\.osrm(\.[a-z_]+)?$", n) for n in names):
        raise SystemExit("манифест боевого графа не похож на набор OSRM")
    # Сжатие отдельным процессом: tarfile в потоке берёт уровень только с 3.12.
    gz = subprocess.Popen(["pigz" if shutil.which("pigz") else "gzip", "-1"], stdin=subprocess.PIPE,
                          stdout=sys.stdout.buffer)
    with tarfile.open(fileobj=gz.stdin, mode="w|") as tar:
        for name in ["manifest.txt"] + names:
            tar.add(os.path.join(path, name), arcname=name, recursive=False)
    gz.stdin.close()
    return gz.wait()


def load_points(path):
    try:
        with open(path) as f:
            data = json.load(f)
    except (OSError, ValueError):
        return None
    return [c for c in data if isinstance(c, dict) and "lat" in c and "lon" in c] if isinstance(data, list) else None


def point_key(c):
    return round(c["lat"], 4), round(c["lon"], 4), c.get("type")


def far_from(points, others, meters=150):
    """Сколько точек points дальше meters от любой из others (сетка 0,01°)."""
    import math
    grid = {}
    for o in others:
        grid.setdefault((int(o["lat"] * 100), int(o["lon"] * 100)), []).append(o)
    far = 0
    for p in points:
        gy, gx = int(p["lat"] * 100), int(p["lon"] * 100)
        kx = math.cos(math.radians(p["lat"]))
        near = any(((o["lat"] - p["lat"]) * 111_320) ** 2 + ((o["lon"] - p["lon"]) * 111_320 * kx) ** 2 <= meters ** 2
                   for dy in (-1, 0, 1) for dx in (-1, 0, 1) for o in grid.get((gy + dy, gx + dx), ()))
        far += not near
    return far


def cameras_diff(prev, cand, live):
    """Сводка кнопки «радары»: против прошлой выгрузки — по точке и типу;
    против боевой базы — примерно, по расстоянию 150 м (реестр переписывает
    адреса и сдвигает точки, точное сопоставление — append_registry.py на маке)."""
    out = {"candidate": len(cand)}
    if prev is not None:
        a, b = {point_key(c) for c in prev}, {point_key(c) for c in cand}
        out["since_last"] = {"added": len(b - a), "removed": len(a - b), "same": len(a & b)}
    if live is not None:
        out["vs_live"] = {"live": len(live), "new_in_registry": far_from(cand, live),
                          "gone_from_registry": far_from(live, cand)}
    return out


def cmd_cameras_check():
    """Кнопка «радары»: update_cameras.py, как его зовёт недельный крон (пишет
    только www/cameras_candidate.json и свой журнал), и сводка: что изменилось
    с прошлой выгрузки и чем реестр расходится с боевой базой. Подпись и
    выкладка базы — только на маке владельца."""
    os.nice(10)
    cand_path = os.path.join(WEBROOT, "cameras_candidate.json")
    prev = load_points(cand_path)
    r = subprocess.run([sys.executable, os.path.join(API, "update_cameras.py")], capture_output=True, text=True,
                       timeout=900)
    out = {"code": r.returncode, "log": (r.stdout + r.stderr).strip().splitlines()[-3:]}
    try:
        with open(os.path.join(WEBROOT, "version.json")) as f:
            v = json.load(f)
        out["live"] = {"version": v.get("version"), "count": v.get("count"), "updatedAt": v.get("updatedAt")}
    except (OSError, ValueError):
        out["live"] = None
    cand = load_points(cand_path)
    if cand is not None:
        out["diff"] = cameras_diff(prev, cand, load_points(os.path.join(WEBROOT, "cameras.json")))
        out["candidate"] = {"count": len(cand), "mtime": datetime.datetime.fromtimestamp(
            os.path.getmtime(cand_path)).astimezone().isoformat(timespec="minutes")}
    print(json.dumps(out, ensure_ascii=False))
    return r.returncode


# ------------------------------------------------------------- приём архива

def kind_of(name):
    m = NAME_RE.match(name)
    return m.group(1) if m else None


def claim(kind):
    """Взять свежий архив вида в приём → путь в ACCEPTING или None.
    Под замком ящика: свежий из ящика переезжает, старые удаляются; архив,
    оставшийся в приёме с прошлого раза («ждём»), остаётся, если новее нет."""
    with inbox_lock():
        os.makedirs(ACCEPTING, mode=0o700, exist_ok=True)
        fresh = sorted(n for n in os.listdir(INBOX) if kind_of(n) == kind) if os.path.isdir(INBOX) else []
        held = sorted(n for n in os.listdir(ACCEPTING) if kind_of(n) == kind)
        if fresh:
            for old in fresh[:-1]:
                os.remove(os.path.join(INBOX, old))
            for old in held:
                os.remove(os.path.join(ACCEPTING, old))
            os.rename(os.path.join(INBOX, fresh[-1]), os.path.join(ACCEPTING, fresh[-1]))
            return os.path.join(ACCEPTING, fresh[-1])
        for old in held[:-1]:
            os.remove(os.path.join(ACCEPTING, old))
        return os.path.join(ACCEPTING, held[-1]) if held else None


def drop(path):
    if path and os.path.exists(path):
        os.remove(path)


def safe_member(name):
    """Путь члена архива без «..», абсолютных и окольных форм."""
    return bool(name) and not name.startswith("/") and os.path.normpath(name) == name and \
        ".." not in name.split("/")


ARCHIVE_ERRORS = (ValueError, KeyError, AttributeError, TypeError, EOFError, OSError, tarfile.TarError,
                  subprocess.CalledProcessError)
def untar(path, dest):
    nice_run(["tar", "-xzf", path, "-C", dest, "--no-same-owner", "--no-same-permissions"],
             check=True, capture_output=True)


def cmd_put_candidate(name, sha, size):
    kind = kind_of(name)
    size = int(size)
    if not kind or not re.match(r"^[0-9a-f]{64}$", sha):
        return fail(f"не то имя или sha: {name}")
    if size <= 0 or size > MAX_BYTES[kind]:
        return fail(f"{name}: {size} байт — вне предела {MAX_BYTES[kind]}")
    os.makedirs(INBOX, mode=0o700, exist_ok=True)
    free, inodes = disk()
    if free < size * UNPACK_FACTOR + DISK_RESERVE:
        return fail(f"мало места: свободно {free >> 20} МБ, нужно {(size * UNPACK_FACTOR + DISK_RESERVE) >> 20}", 75)
    if kind == "roads" and inodes < ROADS_INODES_RESERVE:
        return fail(f"мало inode: свободно {inodes}, нужно больше {ROADS_INODES_RESERVE}", 75)
    # Своё имя .part на каждый приём: оборванный старый ssh не тронет новый.
    part = os.path.join(INBOX, f"{name}.part-{os.getpid()}")
    h = hashlib.sha256()
    got = 0
    with open(part, "wb") as out:
        src = sys.stdin.buffer
        while True:
            chunk = src.read(min(1 << 20, size + 1 - got))
            if not chunk:
                break
            got += len(chunk)
            if got > size:
                break
            h.update(chunk)
            out.write(chunk)
    if got != size or h.hexdigest() != sha:
        os.remove(part)
        return fail(f"{name}: пришло {got} байт из {size}" if got != size else f"{name}: sha не сошёлся")
    with inbox_lock():
        os.replace(part, os.path.join(INBOX, name))
        # В ящике — один готовый архив каждого вида; брошенные .part старше суток — мусор.
        for other in os.listdir(INBOX):
            full = os.path.join(INBOX, other)
            if other != name and kind_of(other) == kind:
                os.remove(full)
            elif ".part-" in other and time.time() - os.path.getmtime(full) > 86400:
                os.remove(full)
    set_status(kind, received=now_iso(), received_name=name, received_bytes=size)
    print(f"принято {name}: {size} байт")
    return 0


# ------------------------------------------------------------ приём дорог

def scan_roads_archive(path):
    """Проверка содержимого до распаковки → (файлов, файлы кандидата, байт, build.json)."""
    files = size = 0
    cand = set()
    meta = None
    with tarfile.open(path, "r:gz") as tar:
        for m in tar:
            name = m.name
            if not safe_member(name) or not (
                    name in ("candidate", "meta") or name.startswith(("candidate/", "meta/"))):
                raise ValueError(f"чужой путь в архиве: {name}")
            if m.isdir():
                continue
            if not m.isreg():
                raise ValueError(f"не файл в архиве: {name}")
            files += 1
            if name.startswith("candidate/"):
                cand.add(name[len("candidate/"):])
            size += m.size
            if name == "meta/build.json":
                meta = json.load(tar.extractfile(m))
    if not isinstance(meta, dict):
        raise ValueError("в архиве нет meta/build.json")
    return files, cand, size, meta


def sums_paths(sums):
    with open(sums) as f:
        return [line.rstrip("\n").partition("  ")[2] for line in f if line.strip()]


def live_payload():
    """Полезная часть опубликованного индекса v2 (подписанный конверт)."""
    import base64
    try:
        with open(os.path.join(WEBROOT, "roads_index_v2.json")) as f:
            envelope = json.load(f)
        return json.loads(base64.b64decode(envelope["payload"]))
    except Exception:  # noqa: BLE001 — нет опубликованного набора: сравнивать не с чем
        return {"tiles": {}}


def roads_gate_verdict(candidate):
    """Ворота публикации (roads_gate.py) заранее — для отчёта, не для отказа:
    решать «пропустить с причиной» вправе только владелец при публикации."""
    gate = os.path.join(SERVER, "roads_gate.py")
    if not os.path.exists(gate):
        return None, "roads_gate.py не выложен"
    live = os.path.join(PI, "live_payload.json")
    with open(live, "w") as f:
        json.dump(live_payload(), f)
    r = subprocess.run([sys.executable, gate, live, os.path.join(candidate, "index_payload_v2.json")],
                       capture_output=True, text=True, timeout=600)
    return r.returncode, (r.stdout + r.stderr).strip()


def accept_roads(args):
    path = claim("roads")
    if not path:
        return 0
    name = os.path.basename(path)
    load1 = os.getloadavg()[0]
    if not args.now and (load1 >= ROADS_LOAD_MAX or mem_avail_mb() < ROADS_MEM_MIN_MB):
        log(f"дороги {name}: сервер занят (load {load1:.2f}, памяти {mem_avail_mb()} МБ) — в следующий час")
        return 75
    fd = take_lock(ROADS_LOCK)
    if fd is None:
        log(f"дороги {name}: идёт update_roads.sh или другой приём — в следующий час")
        return 75
    staging = os.path.join(WORK, "roads_tiles_candidate.pi")
    try:
        try:
            files, cand_files, size, meta = scan_roads_archive(path)
        except ARCHIVE_ERRORS as e:
            return reject_roads(name, path, f"архив битый: {e.__class__.__name__}: {e}")
        free, inodes = disk(WORK)
        if inodes < files + ROADS_INODES_RESERVE or free < size + DISK_RESERVE:
            log(f"дороги {name}: мало места (inode {inodes}, нужно {files + ROADS_INODES_RESERVE}; "
                f"диск {free >> 20} МБ, нужно {(size + DISK_RESERVE) >> 20}) — ждём")
            set_status("roads", waiting=f"мало места: inode {inodes}, файлов {files}")
            return 75
        built = parse_iso(meta.get("built_at"))
        if built is None:
            return reject_roads(name, path, f"время сборки не читается: {meta.get('built_at')!r}")
        # У Pi нет часов на батарейке: время из будущего заперло бы все следующие кандидаты.
        if newer(built, datetime.datetime.now().astimezone() + datetime.timedelta(hours=1)):
            return reject_roads(name, path, f"время сборки в будущем: {built.isoformat()} (часы Pi?)")
        existing = parse_iso(candidate_built_at())
        if existing and newer(existing, built):
            return reject_roads(name, path, f"на VPS кандидат свежее ({existing.isoformat()} > {built.isoformat()})")
        rm_tree(staging)
        os.makedirs(staging)
        try:
            untar(path, staging)
            cand = os.path.join(staging, "candidate")
            for need in ("index_payload.json", "index_payload_v2.json", "roads_report.json"):
                if not os.path.isfile(os.path.join(cand, need)):
                    return reject_roads(name, path, f"в кандидате нет {need}", staging)
            sums = os.path.join(staging, "meta", "SHA256SUMS")
            listed = sums_paths(sums)
            if len(listed) != len(set(listed)) or set(listed) != cand_files:
                return reject_roads(name, path, f"SHA256SUMS не покрывает кандидата ({len(listed)} строк, "
                                    f"{len(cand_files)} файлов)", staging)
            bad = verify_sums(cand, sums)
            if bad:
                return reject_roads(name, path, f"sha не сошлись: {bad[:5]}", staging)
        except ARCHIVE_ERRORS as e:
            return reject_roads(name, path, f"не распаковался: {e.__class__.__name__}: {str(e)[:200]}", staging)
        gate_rc, gate_out = roads_gate_verdict(cand)
        old = CANDIDATE + ".old"
        rm_tree(old)
        if os.path.exists(CANDIDATE):
            os.rename(CANDIDATE, old)
        os.rename(cand, CANDIDATE)
        rm_tree(old)
        jw = os.path.join(staging, "meta", "junction_worklist.json")
        if os.path.exists(jw):
            shutil.copyfile(jw, os.path.join(WORK, "junction_worklist.json.new"))
            os.replace(os.path.join(WORK, "junction_worklist.json.new"), os.path.join(WORK, "junction_worklist.json"))
            first = os.path.join(WORK, "junction_worklist_first.json")
            if not os.path.exists(first):
                shutil.copyfile(jw, first)
        lq = os.path.join(staging, "meta", "lane_queue.json")
        if os.path.exists(lq):
            shutil.copyfile(lq, os.path.join(WORK, "lane_queue.json.new"))
            os.replace(os.path.join(WORK, "lane_queue.json.new"), os.path.join(WORK, "lane_queue.json"))
        rm_tree(staging)
        drop(path)
        sweep = sweep_edits()
        ingest = ingest_build_report()
        set_status("roads", accepted=now_iso(), accepted_name=name, built_at=meta.get("built_at"),
                   pbf_md5=meta.get("pbf_md5"), minutes=meta.get("minutes"), peak_mb=meta.get("peak_mb"),
                   gate_rc=gate_rc, gate=(gate_out or "")[:400], sweep=sweep, ingest=ingest,
                   edits_lost=meta.get("edits_lost"), rejected=None, waiting=None,
                   rejected_for=None, rejected_reason=None)
        verdict = "ворота пройдены" if gate_rc == 0 else f"ворота НЕ пройдены: {(gate_out or '')[:200]}"
        log(f"✓ дороги {name}: кандидат на месте ({files} файлов, собран {meta.get('built_at')}); {verdict}")
        if release_request(meta):
            n = meta.get("edits_count")
            what = f" ({n} правок)" if isinstance(n, int) else ""
            notify(f"Карта собрана с правками панели{what} и ждёт подписи: bash server/publish_roads.sh --auto")
        else:
            notify(f"дороги — кандидат с Pi принят ({meta.get('built_at')}), {verdict}. "
                   "Публикует мак: publish_roads.sh --auto")
        return 0
    finally:
        os.close(fd)


def ingest_build_report(candidate=None):
    """Сообщить панели, какие правки легли в принятый кандидат и какие нет.

    Отчёт сборки (edits_report.json) приехал вместе с кандидатом; панель ставит
    правкам built_at и причину (admin.py --ingest-build-report). Упавший вызов
    приём не ломает: кандидат уже на месте, а статусы правок догонит следующая
    сборка. Возвращает короткую строку для статуса.
    """
    candidate = candidate or CANDIDATE
    report = os.path.join(candidate, "edits_report.json")
    if not os.path.isfile(report):
        log("отчёта по правкам в кандидате нет — сборка старого образца")
        return "нет отчёта"
    admin = os.path.join(API, "admin.py")
    if not os.path.exists(admin):
        return "панели нет"
    try:
        r = subprocess.run([sys.executable, admin, "--ingest-build-report", report],
                           capture_output=True, text=True, timeout=300)
    except (OSError, subprocess.SubprocessError) as e:
        log(f"отчёт по правкам не передан панели: {e.__class__.__name__}: {e}")
        return "не удалась"
    if r.returncode != 0:
        log("отчёт по правкам не передан панели:", (r.stderr.strip() or r.stdout.strip())[-300:])
        return "не удалась"
    out = (r.stdout.strip().splitlines() or [""])[-1][:200]
    log("отчёт по правкам передан панели:", out)
    return out or "передан"


def release_request(meta):
    """Принятый кандидат новее запроса панели — запрос снимается. Возвращает его."""
    want = read_want()
    roads = load_status().get("roads") or {}
    if not want or not request_satisfied(want, meta.get("built_at"), roads.get("picked_at")):
        return None
    set_status("roads", last_request={"at": want["at"], "by": want.get("by"), "picked_at": roads.get("picked_at"),
                                      "received_at": roads.get("received"), "accepted_at": now_iso(),
                                      "built_at": meta.get("built_at")})
    if read_want() == want:   # новый запрос, пришедший за это время, не трогаем
        drop(WANT_ROADS)
    return want


def sweep_edits():
    """Сверка правок конструктора с новой сетью — как делал update_roads.sh."""
    admin = os.path.join(API, "admin.py")
    if not os.path.exists(admin):
        return "панели нет"
    r = subprocess.run([sys.executable, admin, "--sweep", CANDIDATE], capture_output=True, text=True, timeout=900)
    out = (r.stdout.strip().splitlines() or [""])[-1][:200]
    if r.returncode != 0:
        log("сверка правок не удалась:", r.stderr.strip()[-300:])
        return "не удалась"
    log("сверка правок:", out)
    return out


def reject_roads(name, path, why, staging=None):
    log(f"✗ дороги {name}: {why}")
    if staging:
        rm_tree(staging)
    drop(path)   # копия архива остаётся на Pi
    fields = {}
    want = read_want()
    picked = parse_iso(load_status().get("roads", {}).get("picked_at"))
    if want and newer(picked, parse_iso(want["at"])):
        fields = dict(rejected_for=want["at"], rejected_reason=why[:300])
    set_status("roads", rejected=f"{now_iso()} {name}: {why}", **fields)
    notify(f"дороги — кандидат {name} отвергнут: {why}. Прежний кандидат цел.")
    return 1


# ------------------------------------------------------------- приём OSRM

def graph_refresh():
    sys.path.insert(0, OSRM_CODE)
    import graph_refresh as gr  # noqa: E402
    return gr


def snapshot():
    """Как graph_refresh.SNAPSHOT, но локально (и с корнем из окружения)."""
    snap = {"hhmm": subprocess.run(["date", "+%H:%M"], capture_output=True, text=True,
                                   env=dict(os.environ, TZ="Asia/Tashkent")).stdout.strip(),
            "load1": os.getloadavg()[0], "load5": os.getloadavg()[1], "mem_avail_mb": mem_avail_mb()}
    free, inodes = disk(MLD_ROOT)
    snap.update(disk_free_mb=free >> 20, inodes_free=inodes,
                customize_lock=os.path.isdir(os.path.join(MLD_ROOT, ".lock")),
                entries=sorted(os.listdir(MLD_ROOT)), mounts=[])
    ids = subprocess.run([DOCKER, "ps", "-q"], capture_output=True, text=True).stdout.split()
    if ids:
        out = subprocess.run([DOCKER, "inspect", "-f", '{{range .Mounts}}{{.Source}}{{"\\n"}}{{end}}', *ids],
                             capture_output=True, text=True).stdout
        snap["mounts"] = [line.strip() for line in out.splitlines() if line.strip()]
    return snap


def scan_osrm_archive(path):
    total = 0
    names = []
    with tarfile.open(path, "r:gz") as tar:
        for m in tar:
            if not m.isreg() or not OSRM_FILE_RE.match(m.name):
                raise ValueError(f"чужой член архива: {m.name}")
            names.append(m.name)
            total += m.size
    for need in ("manifest.txt", "SHA256SUMS", "uzbekistan.osrm.properties"):
        if need not in names:
            raise ValueError(f"в архиве нет {need}")
    return names, total


def http_json(url, timeout=60):
    try:
        with urllib.request.urlopen(url, timeout=timeout) as r:
            return json.load(r)
    except urllib.error.HTTPError as e:
        try:
            return json.loads(e.read())
        except ValueError:
            return {"code": f"HTTP {e.code}"}
    except (urllib.error.URLError, OSError, ValueError) as e:
        return {"code": f"нет ответа: {e.__class__.__name__}"}


def compare_probe(pairs, cand, ref, ratio=PROBE_RATIO, share_max=PROBE_OUTLIERS_MAX):
    """Кандидат против боевого CH по парам аудита → (годен, строки отчёта).
    cand/ref: {id пары: ответ OSRM}. Грубая проверка: файлы с Pi открылись
    сервером VPS и отвечают по-человечески; тонкий аудит уже был на Pi."""
    lines, outliers, fails = [], 0, []
    for pair in pairs:
        c, r = cand.get(pair["id"]) or {}, ref.get(pair["id"]) or {}
        if c.get("code") != "Ok":
            if r.get("code") == "Ok":
                fails.append(f"{pair['id']}: у кандидата {c.get('code')}, у боевого Ok")
            continue
        if r.get("code") != "Ok":
            continue
        k = c["routes"][0]["duration"] / max(r["routes"][0]["duration"], 1)
        if not ratio[0] <= k <= ratio[1]:
            outliers += 1
            lines.append(f"{pair['id']}: время ×{k:.2f}")
    if outliers > len(pairs) * share_max:
        fails.append(f"время вне ×{ratio[0]}–{ratio[1]} у {outliers} пар из {len(pairs)}")
    return not fails, fails + lines


def probe_candidate(path, kind, image_id):
    """Поднять кандидата боевым образом (amd64) рядом и сравнить с 8092."""
    sys.path.insert(0, OSRM_CODE)
    import route_audit as ra  # noqa: E402
    gr = graph_refresh()
    subprocess.run([DOCKER, "rm", "-f", PROBE_CONTAINER], capture_output=True)
    cmd = [DOCKER, "run", "-d", "--rm", "--name", PROBE_CONTAINER, "-p", f"127.0.0.1:{PROBE_PORT}:5000",
           "-v", f"{path}:/data:ro", image_id, "osrm-routed", "--algorithm", kind, "--mmap", "1"]
    if kind == "mld":
        cmd += ["--max-alternatives", "3"]
    try:
        r = subprocess.run(cmd + ["/data/uzbekistan.osrm"], capture_output=True, text=True)
        if r.returncode != 0:
            return False, [f"контейнер не запустился: {r.stderr.strip()[:200]}"]
        up = False
        for _ in range(int(os.environ.get("RADARMAP_PI_PROBE_WAIT", "300"))):
            if http_json(f"http://127.0.0.1:{PROBE_PORT}{gr.PROBES[0]}", timeout=5).get("code") == "Ok":
                up = True
                break
            time.sleep(1)
        if not up:
            logs = subprocess.run([DOCKER, "logs", "--tail", "5", PROBE_CONTAINER], capture_output=True, text=True)
            return False, ["кандидат не ответил: " + (logs.stdout + logs.stderr).strip()[-300:]]
        for p in gr.PROBES:
            if http_json(f"http://127.0.0.1:{PROBE_PORT}{p}").get("code") != "Ok":
                return False, [f"проба {p} не Ok"]
        pairs = ra.load_pairs(os.path.join(OSRM_CODE, "audit_pairs.json"))
        cand = {p["id"]: http_json(ra.route_url(f"http://127.0.0.1:{PROBE_PORT}", p, "false"), 120) for p in pairs}
        ref = {p["id"]: http_json(ra.route_url(f"http://127.0.0.1:{REF_PORT}", p, "false"), 120) for p in pairs}
        return compare_probe(pairs, cand, ref)
    finally:
        subprocess.run([DOCKER, "rm", "-f", PROBE_CONTAINER], capture_output=True)


def accept_osrm(args):
    os.makedirs(PI, exist_ok=True)
    fd = take_lock(os.path.join(PI, "osrm-accept.lock"))
    if fd is None:
        log("OSRM: прошлый приём ещё идёт — пропуск")
        return 75
    try:
        gr = graph_refresh()
        rc = 0
        for kind in ("mld", "ch"):
            path = claim(f"osrm-{kind}")
            if not path:
                continue
            try:
                code = accept_osrm_one(args, gr, kind, path)
            except ARCHIVE_ERRORS as e:
                code = reject_osrm(kind, os.path.basename(path), path, f"{e.__class__.__name__}: {str(e)[:200]}",
                                   os.path.join(MLD_ROOT, gr.candidate_name(kind, NAME_RE.match(
                                       os.path.basename(path)).group(2), part=True)))
            if code == 75:
                return 75
            rc = rc or code
        return rc
    finally:
        os.close(fd)


def accept_osrm_one(args, gr, kind, path):
    name = os.path.basename(path)
    date = NAME_RE.match(name).group(2)
    snap = snapshot()
    final_name, part_name = gr.candidate_name(kind, date), gr.candidate_name(kind, date, part=True)
    if final_name in snap["entries"]:
        log(f"OSRM {kind} {date}: {final_name} уже на месте — архив лишний")
        drop(path)
        return 0
    later = [e for e in snap["entries"] if (m := gr.CANDIDATE_RE.match(e)) and not m[3]
             and (m[1] == "ch-") == (kind == "ch") and m[2] > date]
    if later:
        return reject_osrm(kind, name, path, f"на VPS кандидат новее: {later[-1]}")
    try:
        names, total = scan_osrm_archive(path)
    except (ValueError, tarfile.TarError, OSError) as e:
        return reject_osrm(kind, name, path, f"архив битый: {e}")
    reasons = gr.gate_reasons(snap, need_mb=total >> 20, any_time=args.now)
    if reasons:
        log(f"OSRM {kind} {date}: ждём — {'; '.join(reasons)}")
        set_status(f"osrm-{kind}", waiting="; ".join(reasons))
        return 75
    final, part = os.path.join(MLD_ROOT, final_name), os.path.join(MLD_ROOT, part_name)
    rm_tree(part)
    os.makedirs(part)
    untar(path, part)
    graph_files = {n for n in names if n.startswith("uzbekistan.osrm")}
    if set(sums_paths(os.path.join(part, "SHA256SUMS"))) != graph_files:
        return reject_osrm(kind, name, path, "SHA256SUMS не покрывает набор", part)
    bad = verify_sums(part, os.path.join(part, "SHA256SUMS"))
    if bad:
        return reject_osrm(kind, name, path, f"sha не сошлись: {bad[:5]}", part)
    with open(os.path.join(part, "manifest.txt")) as f:
        manifest = f.read()
    if f"algorithm {kind}" not in manifest:
        return reject_osrm(kind, name, path, f"в манифесте не {kind}", part)
    m = re.search(r"^image (\S+)$", manifest, re.M)
    try:
        image_id = docker_out("image", "inspect", "-f", "{{.Id}}", m.group(1)) if m else ""
        live_image = docker_out("inspect", "-f", "{{.Image}}", MLD_CONTAINER if kind == "mld" else CH_CONTAINER)
    except SystemExit as e:
        return reject_osrm(kind, name, path, str(e), part)
    if not image_id or image_id != live_image:
        return reject_osrm(kind, name, path, "образ кандидата не тот, что у боевого контейнера", part)
    ok, report = probe_candidate(part, kind, image_id)
    for line in report:
        log(f"  {line}")
    if not ok:
        return reject_osrm(kind, name, path, "проба: " + "; ".join(report[:3]), part)
    os.rename(part, final)
    drop(path)
    snap = snapshot()
    for e in prune_candidates(gr, snap["entries"], kind, final_name, snap["mounts"]):
        rm_tree(os.path.join(MLD_ROOT, e))
        log(f"  − {e}")
    pi_build = {}
    if os.path.exists(os.path.join(final, "PI-BUILD.json")):
        with open(os.path.join(final, "PI-BUILD.json")) as f:
            pi_build = json.load(f)
    if not isinstance(pi_build, dict):
        pi_build = {}
    set_status(f"osrm-{kind}", accepted=now_iso(), date=date, candidate=final_name, rejected=None, waiting=None,
               pbf_md5=pi_build.get("pbf_md5"), audit=pi_build.get("audit"))
    log(f"✓ OSRM {kind} {date}: {final} (sha, образ и проба на {PROBE_PORT} — в порядке)")
    if os.environ.get("RADARMAP_PI_AUTOSWITCH") == "1":
        return switch(gr, kind, date)
    notify(f"граф {kind.upper()} {date} с Pi принят кандидатом. Подмена: "
           f"python3 server/osrm/graph_refresh.py switch --date {date} --kind {kind} --i-am-owner")
    return 0


def prune_candidates(gr, entries, kind, keep, mounts, now=None):
    """На VPS — один кандидат вида: все прежние и недолитые уходят; неудачные
    подмены (.failed) — через две недели. Живое и смонтированное не трогается."""
    mounted = {m.rstrip("/") for m in mounts}
    now = now or time.time()
    drop = []
    for e in entries:
        full = os.path.join(MLD_ROOT, e)
        if e == keep or e in gr.LIVE_ENTRIES or full in mounted:
            continue
        m = gr.CANDIDATE_RE.match(e)
        if m and (m[1] == "ch-") == (kind == "ch"):
            drop.append(e)
        elif e.endswith(".failed") and gr.CANDIDATE_RE.match(e[:-len(".failed")]) and \
                os.path.exists(full) and now - os.path.getmtime(full) > 14 * 86400:
            drop.append(e)
    return sorted(drop)


def switch(gr, kind, date):
    """Подмена той же логикой, что у владельца (graph_refresh.switch_script,
    с откатом). MLD раньше CH: CH подменяется, только если MLD уже новый."""
    if kind == "ch" and load_status().get("osrm-mld", {}).get("switched_date") != date:
        notify(f"граф CH {date} принят, но MLD этой даты не подменён — CH ждёт владельца")
        return 0
    r = subprocess.run(["bash", "-s"], input=gr.switch_script(kind, date), text=True,
                       capture_output=True, timeout=3600)
    tail = (r.stdout + r.stderr).strip().splitlines()[-3:]
    for line in tail:
        log(f"  {line}")
    if r.returncode == 0:
        set_status(f"osrm-{kind}", switched=now_iso(), switched_date=date)
        notify(f"граф {kind.upper()} подменён на {date}. " + " ".join(tail)[:300])
        return 0
    set_status(f"osrm-{kind}", switch_failed=f"{now_iso()} {date}")
    notify(f"подмена {kind.upper()} на {date} не удалась, откат: " + " ".join(tail)[:300])
    return 1


def reject_osrm(kind, name, path, why, part=None):
    log(f"✗ OSRM {kind} {name}: {why}")
    if part:
        rm_tree(part)
    drop(path)
    set_status(f"osrm-{kind}", rejected=f"{now_iso()} {name}: {why}")
    notify(f"граф {kind.upper()} — кандидат {name} отвергнут: {why}. Боевой граф не тронут.")
    return 1


# ---------------------------------------------------------------- срок

def check_plan(status, pbf_md5, now, osrm_stale_days=OSRM_STALE_DAYS):
    """Что сказать владельцу в понедельник: [(ключ, текст)]."""
    out = []
    roads = status.get("roads") or {}
    if pbf_md5 and roads.get("pbf_md5") != pbf_md5:
        out.append(("roads", "кандидат дорог со свежей выгрузки с Pi не пришёл"
                    + (f" (последний отказ: {roads['rejected']})" if roads.get("rejected") else "")
                    + ". VPS страну не соберёт (память): собрать на маке ~/RadarMapBuild/build_country.sh "
                      "и опубликовать publish_roads.sh --auto. Карта на телефонах прежняя."))
    for kind in ("mld", "ch"):
        st = status.get(f"osrm-{kind}") or {}
        last = parse_iso(st.get("accepted"))
        if last is None or (now - last).days > osrm_stale_days:
            out.append((f"osrm-{kind}", f"граф {kind.upper()}: кандидата с Pi нет больше {osrm_stale_days} дней — "
                        "маршруты на прежнем графе; собрать на маке: graph_refresh.py build/audit/upload."))
    return out


def cmd_check():
    pbf_md5 = file_md5(PBF) if os.path.exists(PBF) else None
    plan = check_plan(load_status(), pbf_md5, datetime.datetime.now().astimezone())
    for key, text in plan:
        log(f"! {key}: {text}")
        notify(text)
    if not plan:
        log("срок: всё пришло")
    return 0


# ------------------------------------------------------------------- main

class Args:
    def __init__(self, argv):
        self.now = "--now" in argv
        self.words = [a for a in argv if not a.startswith("--")]


def main(argv=None):
    a = Args(sys.argv[1:] if argv is None else argv)
    w = a.words
    if not w:
        print(__doc__)
        return 1
    cmd = w[0]
    simple = {"info": cmd_info, "status": cmd_status, "get-code": cmd_get_code, "get-edits": cmd_get_edits,
              "get-route-patches": cmd_get_route_patches, "want-roads": cmd_want_roads, "check": cmd_check, "cameras-check": cmd_cameras_check,
              "get-roads-pbf": lambda: stream_file(PBF)}
    if cmd in simple and len(w) == 1:
        return simple[cmd]()
    if cmd in ("osrm-manifest", "get-osrm-live") and len(w) == 2 and w[1] in ("mld", "ch"):
        return (cmd_osrm_manifest if cmd == "osrm-manifest" else cmd_get_osrm_live)(w[1])
    if cmd == "put-candidate" and len(w) == 4 and w[3].isdigit():
        return cmd_put_candidate(w[1], w[2], w[3])
    if cmd == "accept" and len(w) == 2 and w[1] in ("roads", "osrm"):
        return (accept_roads if w[1] == "roads" else accept_osrm)(a)
    print(__doc__)
    return 1


if __name__ == "__main__":
    sys.exit(main())
