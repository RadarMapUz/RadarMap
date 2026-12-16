#!/usr/bin/env python3
"""Сборки RadarMap на офисном Pi (server/pi/README.md).

Запускает /usr/local/sbin/radarmap-pi-build: он забирает с VPS свежий код
сборок (шлюз get-code) и зовёт этот файл уже из него. Всё с VPS — через шлюз
radarmap-pi-gate, только чтением; обратно едет одно — архив кандидата в ящик.

    pi_build.py roads [--force] [--no-upload]    дороги и тайлы (update_roads.sh с VPS)
    pi_build.py osrm  [--force] [--no-upload]    граф MLD и CH (graph_refresh.py build + audit)
    pi_build.py status [--json]                  коротко: что собрано, сдано, принято VPS
    pi_build.py cameras                          реестр радаров на VPS → кандидат; что осталось на маке
    pi_build.py advice                           советы для malinka-bot (JSON-строки), один запрос к VPS
    pi_build.py poll                             раз в 10 мин: ждёт ли панель «Выпустить сейчас» → запуск сборки дорог
    pi_build.py nightly                          ночью: собрать дороги, только если с прошлой сборки есть принятые правки

Одна сборка за раз (замок build.lock, вторая ждёт). Уже собранное из той же
выгрузки, правок и кода не пересобирается — повторный запуск после выключения
света просто досылает архив. Коды: 0 — готово или нечего делать, 1 — ошибка,
75 — VPS не принял сейчас (место, нагрузка), повторить позже.
"""
import datetime
import fcntl
import glob
import hashlib
import json
import os
import platform
import re
import resource
import signal
import shutil
import subprocess
import sys
import tarfile
import threading
import time
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
SERVER = os.path.dirname(HERE)
BUNDLE = os.path.dirname(SERVER)
OSRM_CODE = os.path.join(SERVER, "osrm")

ROOT = os.environ.get("RADARMAP_PI_ROOT", "/srv/radarmap")
KEY = os.environ.get("RADARMAP_PI_KEY", "/root/.ssh/vps_gate")
VPS = os.environ.get("RADARMAP_PI_VPS", "root@10.20.0.1")
# Тесты подменяют ssh скриптом, который сам играет шлюз.
GATE = os.environ.get("RADARMAP_PI_GATE")
KUMA_DIR = os.environ.get("RADARMAP_PI_KUMA", "/etc/malinka")
STATE = os.path.join(ROOT, "state.json")
# Потоки OSRM и доля ядер контейнеру: в жаркую погоду — RADARMAP_PI_THREADS=2,
# RADARMAP_PI_DOCKER_ARGS=--cpus=2 в юните (Docker не входит в его CPUQuota).
THREADS = int(os.environ.get("RADARMAP_PI_THREADS", "4"))
DOCKER_LIMITS = os.environ.get("RADARMAP_PI_DOCKER_ARGS", "--cpus=4")
# Термопредохранитель: выше HOT — пауза всей сборки, продолжение ниже COOL.
TEMP_HOT = float(os.environ.get("RADARMAP_PI_TEMP_HOT", "75"))
TEMP_COOL = float(os.environ.get("RADARMAP_PI_TEMP_COOL", "65"))
TEMP_FILE = os.environ.get("RADARMAP_PI_TEMP_FILE", "/sys/class/thermal/thermal_zone0/temp")
TEMP_POLL_S = float(os.environ.get("RADARMAP_PI_TEMP_POLL", "15"))

LOCK_WAIT_S = 10 * 3600
BUSY_WAIT_S = 3 * 3600          # VPS сам качает выгрузку (вс 04:17) — подождать
UPLOAD_RETRY_S = 6 * 3600       # VPS сказал «нельзя сейчас» (75) — повторять столько
UPLOAD_PAUSE_S = int(os.environ.get("RADARMAP_PI_UPLOAD_PAUSE", "1200"))
KEEP_ARCHIVES = 2               # архивы кандидатов живут на Pi, не на VPS; Pi не копит
KEEP_PBF = 1
KEEP_REFRESH = 2                # сборки графа: сданная и прежняя (эталон после подмены)
OSRM_FILES = ("graph_refresh.py", "car_radarmap.lua", "route_patches.py", "turn_audit.py",
              "route_audit.py", "audit_pairs.json", "patches/route_patches.json")


LOG_TO_STDERR = False   # советы: в stdout только JSON-строки


def log(*args):
    print(time.strftime("%Y-%m-%dT%H:%M:%S"), *args, flush=True, file=sys.stderr if LOG_TO_STDERR else sys.stdout)


def step(n, total, what):
    """Шаг в журнал строкой «--- N/M: …» — её узнаёт malinka-build-reporter."""
    print(f"--- {n}/{total}: {what}", flush=True)


def now_iso():
    return datetime.datetime.now().astimezone().isoformat(timespec="seconds")


class Transient(SystemExit):
    """Временное: туннель, VPS занят, выгрузка сменилась. Код 75 — systemd
    повторит запуск через RestartSec, сборка уже сделанного не повторяется."""

    def __init__(self, msg):
        super().__init__(msg)


MIN_FREE_GB = float(os.environ.get("RADARMAP_PI_MIN_FREE_GB", "20"))
MIN_INODES = 1_000_000


def check_space():
    """До работы: места и inode на Pi хватает; нет — сначала самоочистка."""
    os.makedirs(ROOT, exist_ok=True)
    for attempt in (0, 1):
        st = os.statvfs(ROOT)
        free_gb, inodes = st.f_bavail * st.f_frsize / 2 ** 30, st.f_favail
        if free_gb >= MIN_FREE_GB and inodes >= MIN_INODES:
            return
        if attempt == 0:
            log(f"мало места на Pi ({free_gb:.1f} ГБ, inode {inodes}) — чищу старое")
            for pattern in ("roads/out/roads-*.tgz", "osrm/out/osrm-mld-*.tgz", "osrm/out/osrm-ch-*.tgz"):
                prune(os.path.join(ROOT, pattern), keep=1)
            prune(os.path.join(ROOT, "pbf", "uzbekistan-*.osm.pbf"), keep=1)
            prune_logs(keep=5)
    raise SystemExit(f"на Pi мало места: {free_gb:.1f} ГБ, inode {inodes} (нужно {MIN_FREE_GB:.0f} ГБ)")


def cleanup_after_delivery(job):
    """Сдано — промежуточное не нужно: выгрузки, экстракты, распакованный
    кандидат (он в архиве), копии выгрузки в сборках графа."""
    shutil.rmtree(os.path.join(ROOT, "pbf"), ignore_errors=True)
    if job == "roads":
        work = os.path.join(ROOT, "roads", "work")
        for pattern in ("*.geojsonl", "*.osm.pbf", "*.json.new"):
            for path in glob.glob(os.path.join(work, pattern)):
                os.remove(path)
        for d in ("roads_tiles_candidate", "roads_tiles_candidate.check"):
            shutil.rmtree(os.path.join(work, d), ignore_errors=True)
        shutil.rmtree(os.path.join(ROOT, "roads", "meta"), ignore_errors=True)
        return
    refresh = os.path.join(ROOT, "osrm", "refresh")
    days = sorted(d for d in os.listdir(refresh) if re.match(r"^\d{4}-\d{2}-\d{2}$", d)) if os.path.isdir(refresh) else []
    for d in days[:-KEEP_REFRESH]:
        shutil.rmtree(os.path.join(refresh, d), ignore_errors=True)
    for d in days[-KEEP_REFRESH:]:
        for path in glob.glob(os.path.join(refresh, d, "*.osm.pbf")):
            os.remove(path)
        for sub in ("audit", "route_patches"):
            shutil.rmtree(os.path.join(refresh, d, sub), ignore_errors=True)


def prune_logs(keep=30):
    for job in ("roads", "osrm"):
        prune(os.path.join(ROOT, job, "logs", "*.log"), keep=keep)


# ------------------------------------------------------------------ шлюз

def gate_cmd(*words):
    if GATE:
        return [GATE, *words]
    return ["ssh", "-i", KEY, "-o", "BatchMode=yes", "-o", "ConnectTimeout=30",
            "-o", "ServerAliveInterval=15", "-o", "ServerAliveCountMax=8", VPS, " ".join(words)]


def gate(*words, stdin=None, stdout=None, timeout=3600):
    """Команда шлюза → (код, stdout в байтах или None, если stdout — файл)."""
    try:
        r = subprocess.run(gate_cmd(*words), stdin=stdin, stdout=stdout or subprocess.PIPE,
                           stderr=subprocess.PIPE, timeout=timeout)
    except subprocess.TimeoutExpired:
        raise Transient(f"шлюз {words[0]}: нет ответа за {timeout} с")
    if r.returncode != 0:
        log(f"шлюз {words[0]}: код {r.returncode}: {r.stderr.decode(errors='replace').strip()[:300]}")
    return r.returncode, (r.stdout if stdout is None else None)


def gate_json(*words):
    code, out = gate(*words, timeout=600)
    if code != 0:
        raise Transient(f"шлюз {words[0]} не ответил (код {code})")
    return json.loads(out)


# ------------------------------------------------------------- состояние

def load_state():
    try:
        with open(STATE) as f:
            return json.load(f)
    except (OSError, ValueError):
        return {}


def save_state(state):
    os.makedirs(ROOT, exist_ok=True)
    with open(STATE + ".tmp", "w") as f:
        json.dump(state, f, ensure_ascii=False, indent=1)
    os.replace(STATE + ".tmp", STATE)


def update_state(job, **fields):
    state = load_state()
    state.setdefault(job, {}).update(fields)
    save_state(state)
    return state[job]


class BuildLock:
    """Одна тяжёлая сборка за раз: дороги и граф делят память Pi."""

    def __init__(self, wait=LOCK_WAIT_S):
        self.wait = wait

    def __enter__(self):
        os.makedirs(ROOT, exist_ok=True)
        self.fd = os.open(os.path.join(ROOT, "build.lock"), os.O_WRONLY | os.O_CREAT, 0o644)
        deadline = time.time() + self.wait
        while True:
            try:
                fcntl.flock(self.fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
                return self
            except OSError:
                if time.time() > deadline:
                    raise Transient("замок build.lock занят слишком долго")
                time.sleep(60)

    def __exit__(self, *exc):
        os.close(self.fd)


def kuma(job, ok, msg):
    """Пуш в Uptime Kuma на Pi, если для задачи заведён адрес."""
    path = os.path.join(KUMA_DIR, f"kuma-push-{job}")
    try:
        with open(path) as f:
            url = f.read().strip()
    except OSError:
        return
    q = urllib.parse.urlencode({"status": "up" if ok else "down", "msg": msg[:200]})
    try:
        urllib.request.urlopen(f"{url}?{q}", timeout=10).read()
    except Exception as e:  # noqa: BLE001 — пульт не часть сборки
        log("kuma:", e.__class__.__name__)


# ------------------------------------------------------------ мелочи

def file_hash(path, algo="sha256"):
    h = hashlib.new(algo)
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def files_hash(paths):
    h = hashlib.sha256()
    for p in sorted(paths):
        h.update(os.path.relpath(p, BUNDLE).encode() + b"\0")
        with open(p, "rb") as f:
            h.update(f.read())
    return h.hexdigest()[:16]


def items_hash(payload):
    """Правки без даты выгрузки: updatedAt меняется каждый день."""
    return hashlib.sha256(json.dumps(payload.get("items") or [], sort_keys=True,
                                     ensure_ascii=False).encode()).hexdigest()[:16]


def native_platform():
    m = platform.machine().lower()
    return "linux/arm64" if m in ("aarch64", "arm64") else "linux/amd64"


def wait_not_busy(info):
    """VPS сам качает выгрузку и режет экстракт (update_roads.sh) — подождать."""
    deadline = time.time() + BUSY_WAIT_S
    while info.get("roads_busy"):
        if time.time() > deadline:
            raise Transient("на VPS update_roads.sh идёт больше 3 ч")
        log("на VPS идёт update_roads.sh — жду 5 мин")
        time.sleep(300)
        info = gate_json("info")
    return info


def fetch_pbf(meta):
    """Выгрузка, которую VPS скачал сам (work/uzbekistan.osm.pbf), по md5."""
    md5 = meta["md5"]
    pdir = os.path.join(ROOT, "pbf")
    os.makedirs(pdir, exist_ok=True)
    path = os.path.join(pdir, f"uzbekistan-{md5}.osm.pbf")
    if os.path.exists(path) and file_hash(path, "md5") == md5:
        return path
    part = path + ".part"
    log(f"→ выгрузка с VPS: {meta['bytes'] / 1048576:.0f} МБ")
    start = time.monotonic()
    with open(part, "wb") as out:
        code, _ = gate("get-roads-pbf", stdout=out, timeout=4 * 3600)
    got = file_hash(part, "md5") if code == 0 else ""
    if got != md5:
        os.remove(part)
        raise Transient(f"выгрузка не сошлась по md5 ({got or 'обрыв'} ≠ {md5}) — на VPS сменилась?")
    os.replace(part, path)
    log(f"  за {time.monotonic() - start:.0f} с")
    for old in sorted(glob.glob(os.path.join(pdir, "uzbekistan-*.osm.pbf")), key=os.path.getmtime)[:-KEEP_PBF]:
        os.remove(old)
    return path


def prune(pattern, keep=KEEP_ARCHIVES):
    for old in sorted(glob.glob(pattern), key=os.path.getmtime)[:-keep]:
        os.remove(old)
        log(f"  − старый архив {os.path.basename(old)}")


def pack(name, parts, out_dir):
    """tar.gz из [(каталог, член, имя в архиве)] → (путь, sha256, байт).
    Только обычные файлы и каталоги, владелец 0: так их и принимает VPS."""
    os.makedirs(out_dir, exist_ok=True)
    path = os.path.join(out_dir, name)

    def clean(info):
        if not (info.isfile() or info.isdir()):
            raise SystemExit(f"в кандидате не файл: {info.name}")
        info.uid = info.gid = 0
        info.uname = info.gname = ""
        return info

    with tarfile.open(path + ".part", "w:gz", compresslevel=1) as tar:
        for base, member, arc in parts:
            tar.add(os.path.join(base, member), arcname=arc, filter=clean)
    os.replace(path + ".part", path)
    return path, file_hash(path), os.path.getsize(path)


def verify_sums(root, lines):
    """Строки «sha  файл» против файлов каталога → список несошедшихся."""
    bad = []
    for line in lines:
        want, _, rel = line.partition("  ")
        full = os.path.join(root, rel)
        if not os.path.isfile(full) or file_hash(full) != want:
            bad.append(rel)
    return bad


def upload(path, sha, size):
    """В ящик VPS. 75 от шлюза — «сейчас нельзя», ждём; обрыв — три повтора."""
    name = os.path.basename(path)
    deadline = time.time() + UPLOAD_RETRY_S
    failures = 0
    while True:
        start = time.monotonic()
        with open(path, "rb") as f:
            code, out = gate("put-candidate", name, sha, str(size), stdin=f, timeout=4 * 3600)
        if code == 0:
            log(f"↑ {name}: {size / 1048576:.0f} МБ за {time.monotonic() - start:.0f} с — {out.decode(errors='replace').strip()}")
            return 0
        if code == 75:
            if time.time() + UPLOAD_PAUSE_S > deadline:
                return 75
            log(f"  VPS сейчас не принимает — повтор через {UPLOAD_PAUSE_S // 60} мин")
        else:
            failures += 1
            if failures >= 3:
                return 1
            log(f"  обрыв — повтор {failures + 1} из 3")
        time.sleep(UPLOAD_PAUSE_S if code == 75 else 120 * failures)


def cpu_temp():
    """°C процессора или None (не Pi, нет датчика)."""
    try:
        with open(TEMP_FILE) as f:
            return int(f.read().strip()) / 1000
    except (OSError, ValueError):
        return None


def wait_cool(what):
    """Перед тяжёлым шагом: горячо — ждать остывания, а не валить сборку."""
    t = cpu_temp()
    if t is None or t < TEMP_HOT:
        return
    log(f"🌡 {t:.1f} °C перед «{what}» — жду {TEMP_COOL:.0f} °C")
    while (t := cpu_temp()) is not None and t > TEMP_COOL:
        time.sleep(TEMP_POLL_S)
    log(f"🌡 {t:.1f} °C — продолжаю")


def osrm_image():
    """Образ OSRM — из build_osrm_mld.sh, как у graph_refresh.image_digest."""
    with open(os.path.join(SERVER, "build_osrm_mld.sh")) as f:
        m = re.search(r'IMAGE="\$\{RADARMAP_OSRM_IMAGE:-([^}]+)\}"', f.read())
    return os.environ.get("RADARMAP_OSRM_IMAGE") or (m.group(1) if m else "")


def osrm_containers():
    """Запущенные контейнеры образа OSRM (соседние kuma и wg-easy не трогаем)."""
    img = subprocess.run(["docker", "image", "inspect", "-f", "{{.Id}}", osrm_image()],
                         capture_output=True, text=True).stdout.strip()
    if not img:
        return []
    r = subprocess.run(["docker", "ps", "-q", "--filter", f"ancestor={img}"], capture_output=True, text=True)
    return r.stdout.split()


class ThermalGuard:
    """Во время шага: выше TEMP_HOT — SIGSTOP группе процессов шага и docker pause
    контейнерам OSRM (сами контейнеры — не наши потомки), ниже TEMP_COOL — дальше."""

    def __init__(self, pgid, docker=False):
        self.pgid, self.docker = pgid, docker
        self.stop = threading.Event()
        self.paused, self.frozen = False, []
        self.pauses = 0
        self.thread = threading.Thread(target=self.loop, daemon=True)

    def __enter__(self):
        self.thread.start()
        return self

    def __exit__(self, *exc):
        self.stop.set()
        self.thread.join()
        if self.paused:
            self.resume(None)

    def pause(self, t):
        self.paused, self.pauses = True, self.pauses + 1
        log(f"🌡 {t:.1f} °C — пауза сборки до {TEMP_COOL:.0f} °C")
        try:
            os.killpg(self.pgid, signal.SIGSTOP)
        except ProcessLookupError:
            pass
        if self.docker:
            self.frozen = osrm_containers()
            if self.frozen:
                subprocess.run(["docker", "pause", *self.frozen], capture_output=True)

    def resume(self, t):
        if self.frozen:
            subprocess.run(["docker", "unpause", *self.frozen], capture_output=True)
            self.frozen = []
        try:
            os.killpg(self.pgid, signal.SIGCONT)
        except ProcessLookupError:
            pass
        self.paused = False
        if t is not None:
            log(f"🌡 {t:.1f} °C — сборка продолжается")

    def loop(self):
        while not self.stop.wait(TEMP_POLL_S):
            t = cpu_temp()
            if t is None:
                return
            if not self.paused and t >= TEMP_HOT:
                self.pause(t)
            elif self.paused and t <= TEMP_COOL:
                self.resume(t)


def run_logged(cmd, log_path, env=None, cwd=None, docker=False):
    """Команда с выводом и в журнал, и в файл, под термопредохранителем
    → (код, мин, пик RSS МБ потомков)."""
    os.makedirs(os.path.dirname(log_path), exist_ok=True)
    wait_cool(os.path.basename(log_path))
    start = time.monotonic()
    with open(log_path, "w") as lf:
        p = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, env=env, cwd=cwd,
                             start_new_session=True)
        with ThermalGuard(p.pid, docker=docker) as guard:
            for line in iter(p.stdout.readline, b""):
                sys.stdout.buffer.write(line)
                sys.stdout.flush()
                lf.write(line.decode(errors="replace"))
            code = p.wait()
            p.stdout.close()
        if guard.pauses:
            log(f"🌡 пауз на остывание: {guard.pauses}")
    peak = resource.getrusage(resource.RUSAGE_CHILDREN).ru_maxrss // 1024
    return code, round((time.monotonic() - start) / 60, 1), peak


def already_delivered(job, info, archives, kinds):
    """Уже сдано — но принял ли VPS? Отказ VPS виден в его status.json:
    повторно тот же архив не шлём (откажет снова), а говорим в пульт."""
    names = {os.path.basename(a) for a in archives if a}
    status = info.get("status") or {}
    for kind in kinds:
        rejected = (status.get(kind) or {}).get("rejected") or ""
        if any(n in rejected for n in names):
            log(f"✗ {job}: VPS отверг сданный архив — {rejected}. Пересобрать: --force")
            kuma(job, False, f"VPS отверг: {rejected[:150]}")
            return 1
    log(f"{job}: выгрузка {info['roads_pbf']['mtime']} уже собрана и сдана")
    kuma(job, True, "уже сдано")
    return 0


# ----------------------------------------------------------------- дороги

def roads_key(info, edits):
    code = glob.glob(os.path.join(BUNDLE, "work", "*.py")) + [os.path.join(BUNDLE, "update_roads.sh")]
    return {"pbf": info["roads_pbf"]["md5"], "edits": items_hash(edits), "code": files_hash(code)}


def prepare_roads_work(work, pbf, edits):
    """Рабочий каталог как work на VPS: код, эталон метрик, реестры, выгрузка."""
    os.makedirs(work, exist_ok=True)
    src = os.path.join(BUNDLE, "work")
    for old in glob.glob(os.path.join(work, "*.py")):
        os.remove(old)
    for p in glob.glob(os.path.join(src, "*.py")):
        shutil.copy2(p, work)
    live = os.path.join(work, "roads_metrics_live.json")
    if os.path.exists(os.path.join(src, "roads_metrics_live.json")):
        shutil.copy2(os.path.join(src, "roads_metrics_live.json"), live)
    elif os.path.exists(live):
        os.remove(live)
    shutil.rmtree(os.path.join(work, "poi"), ignore_errors=True)
    if os.path.isdir(os.path.join(src, "poi")):
        shutil.copytree(os.path.join(src, "poi"), os.path.join(work, "poi"))
    target = os.path.join(work, "uzbekistan.osm.pbf")
    if os.path.lexists(target):
        os.remove(target)
    os.link(pbf, target)
    edits_path = os.path.join(work, "edits.pi.json")
    with open(edits_path, "w") as f:
        json.dump(edits, f, ensure_ascii=False)
    return edits_path


def write_sums(cand, out):
    """SHA256SUMS всех файлов кандидата (пути от его корня) → число файлов."""
    lines = []
    for root, dirs, files in os.walk(cand):
        dirs.sort()
        for name in sorted(files):
            full = os.path.join(root, name)
            lines.append(f"{file_hash(full)}  {os.path.relpath(full, cand)}")
    with open(out, "w") as f:
        f.write("\n".join(lines) + "\n")
    return len(lines)


ROADS_UNIT = "radarmap-pi-roads.service"
BUSY_UNIT_STATES = ("active", "activating", "reloading", "deactivating")


def gate_want():
    """Запрос панели {"want": true, "at": …} или None; недоступный шлюз — «запроса нет»."""
    try:
        code, out = gate("want-roads", timeout=120)
        want = json.loads(out) if code == 0 else None
    except (Transient, ValueError):
        return None
    return want if isinstance(want, dict) and want.get("want") and want.get("at") else None


def want_needs_build(want, st):
    """Запрос висит, а последняя сборка (или её отсутствие) старше запроса — нужна новая."""
    if not want:
        return False
    at, built = parse_time(want.get("at")), parse_time(st.get("built"))
    return at is not None and (built is None or built <= at)


def should_start_roads(want, unit_state):
    """Запускать ли сборку дорог по опросу: запрос есть и юнит не занят."""
    return bool(want and want.get("want")) and unit_state not in BUSY_UNIT_STATES


def repeat_of_failure(want, st, key):
    """Запрос панели уже отработан сборкой с теми же выгрузкой, правками и
    кодом, и она упала (ворота качества): повтор даст то же самое. Без этого
    висящий запрос перезапускал четырёхчасовую сборку каждые 10 минут."""
    if st.get("failed_key") != key:
        return False
    failed = parse_time((st.get("failed") or "")[:25])
    at = parse_time((want or {}).get("at"))
    return failed is not None and (at is None or failed > at)


def unit_state(unit=ROADS_UNIT):
    r = subprocess.run(["systemctl", "is-active", unit], capture_output=True, text=True)
    return r.stdout.strip()


def cmd_poll(_args):
    want = gate_want()
    state = unit_state()
    if not should_start_roads(want, state):
        log(f"опрос: запроса нет или сборка идёт ({'запрос' if want else 'нет'}, юнит {state})")
        return 0
    st = load_state().get("roads", {})
    if st.get("failed_key"):
        try:
            info = gate_json("info")
            code, raw = gate("get-edits", timeout=600)
            key = roads_key(info, json.loads(raw)) if code == 0 and "roads_pbf" in info else None
        except (ValueError, KeyError, TypeError):
            key = None
        if key and repeat_of_failure(want, st, key):
            log("опрос: те же выгрузка, правки и код уже не прошли ворота — не запускаю, "
                "жду новых данных или разрешения пропустить ворота")
            return 0
    log(f"опрос: панель просит дороги ({want['at']}) — запускаю {ROADS_UNIT}")
    return subprocess.run(["systemctl", "start", "--no-block", ROADS_UNIT]).returncode


def cmd_roads(args):
    job = "roads"
    with BuildLock():
        check_space()
        prune_logs()
        step(0, 5, "выгрузка и правки с VPS")
        info = wait_not_busy(gate_json("info"))
        if "roads_pbf" not in info:
            raise Transient("на VPS нет work/uzbekistan.osm.pbf")
        code, raw = gate("get-edits", timeout=600)
        if code != 0:
            raise Transient("правки панели не получены — без них не собираем")
        edits = json.loads(raw)
        if not isinstance(edits.get("items"), list):
            raise SystemExit("правки панели без items")
        key = roads_key(info, edits)
        st = load_state().get(job, {})
        want = gate_want()
        if want_needs_build(want, st) and repeat_of_failure(want, st, key):
            log("→ дороги: с этими выгрузкой, правками и кодом сборка уже не прошла ворота — не повторяю")
            return 0
        if want_needs_build(want, st):
            log(f"→ дороги: запрос панели от {want['at']}, прежняя сборка старше — собираем заново")
            args.force = True
        if not args.force and st.get("delivered_key") == key:
            return already_delivered(job, info, [st.get("archive")], ["roads"])
        archive = st.get("archive")
        if args.force or st.get("built_key") != key or not (archive and os.path.exists(archive)):
            archive = build_roads(job, info, edits, key)
            if not archive:
                return 1
        if args.no_upload:
            log(f"--no-upload: архив {archive} не отправлен")
            return 0
        st = load_state()[job]
        step(5, 5, "сдача кандидата на VPS")
        code = upload(archive, st["archive_sha"], st["archive_bytes"])
        if code == 0:
            update_state(job, delivered_key=key, delivered=now_iso())
            cleanup_after_delivery(job)
            kuma(job, True, f"сдано {os.path.basename(archive)}")
        else:
            kuma(job, False, f"не сдано (код {code})")
        return code


def edits_lost(cand):
    """Правки, не легшие на карту, по отчёту сборки (edits_report.json в кандидате).
    Нет файла или он битый — пусто: сборка старого образца отчёта не писала."""
    try:
        with open(os.path.join(cand, "edits_report.json"), encoding="utf-8") as f:
            rows = json.load(f)
    except (OSError, ValueError):
        return []
    if not isinstance(rows, list):
        return []
    return [row for row in rows if isinstance(row, dict) and not row.get("applied")]


def cmd_nightly(args):
    """Ночная сборка: дороги пересобираются, только если с прошлой сборки
    появились принятые правки панели; иначе выход без работы. Утром остаётся
    нажать «Выкатить» в панели."""
    code, raw = gate("get-edits", timeout=600)
    if code != 0:
        raise Transient("правки панели не получены — ночную сборку пропускаю")
    edits = json.loads(raw)
    if not isinstance(edits.get("items"), list):
        raise SystemExit("правки панели без items")
    built = (load_state().get("roads", {}).get("built_key") or {}).get("edits")
    if not edits["items"]:
        log("ночь: принятых правок нет — собирать нечего")
        kuma("roads", True, "ночью правок нет")
        return 0
    if items_hash(edits) == built:
        log("ночь: с прошлой сборки новых правок нет — собирать нечего")
        kuma("roads", True, "ночью новых правок нет")
        return 0
    log(f"ночь: правки изменились с прошлой сборки ({len(edits['items'])} принятых) — собираю дороги")
    return cmd_roads(args)


def build_roads(job, info, edits, key):
    pbf = fetch_pbf(info["roads_pbf"])
    base = os.path.join(ROOT, "roads")
    work = os.path.join(base, "work")
    edits_path = prepare_roads_work(work, pbf, edits)
    stamp = time.strftime("%Y-%m-%dT%H%M")
    env = dict(os.environ, RADARMAP_WORK=work, RADARMAP_WEBROOT=os.path.join(BUNDLE, "www"),
               RADARMAP_ADMIN=os.path.join(work, "нет-панели.py"), RADARMAP_REUSE_PBF="1",
               RADARMAP_BUILD_ON_VPS="1", RADARMAP_EDITS=edits_path,
               RADARMAP_LOCK=os.path.join(base, "update.lock"))
    log(f"→ дороги: выгрузка {info['roads_pbf']['mtime']}, правок {len(edits['items'])}, код {key['code']}")
    code, minutes, peak = run_logged(["bash", os.path.join(BUNDLE, "update_roads.sh")],
                                     os.path.join(base, "logs", f"{stamp}.log"), env=env, cwd=work)
    if code != 0:
        log(f"✗ дороги: update_roads.sh код {code} за {minutes} мин — кандидата нет, VPS ждёт мак")
        update_state(job, failed=f"{now_iso()} код {code}", failed_key=key,
                     log=os.path.join(base, "logs", f"{stamp}.log"))
        kuma(job, False, f"сборка упала, код {code}")
        return None
    cand = os.path.join(work, "roads_tiles_candidate")
    meta = os.path.join(base, "meta")
    shutil.rmtree(meta, ignore_errors=True)
    os.makedirs(meta)
    files = write_sums(cand, os.path.join(meta, "SHA256SUMS"))
    for name in ("junction_worklist.json", "lane_queue.json"):
        if os.path.exists(os.path.join(work, name)):
            shutil.copy2(os.path.join(work, name), meta)
    with open(os.path.join(cand, "roads_report.json")) as f:
        report = json.load(f)
    lost = edits_lost(cand)
    build = {"built_at": report["built_at"], "pbf_md5": key["pbf"], "pbf_mtime": info["roads_pbf"]["mtime"],
             "edits": key["edits"], "code": key["code"], "files": files, "minutes": minutes, "peak_mb": peak,
             "edits_count": len(edits["items"]), "edits_lost": len(lost),
             "host": platform.node(), "arch": platform.machine(), "changed": report.get("changed")}
    with open(os.path.join(meta, "build.json"), "w") as f:
        json.dump(build, f, ensure_ascii=False, indent=1)
    step(5, 5, "упаковка кандидата")
    wait_cool("упаковка")
    path, sha, size = pack(f"roads-{stamp}.tgz", [(work, "roads_tiles_candidate", "candidate"), (base, "meta", "meta")],
                           os.path.join(base, "out"))
    prune(os.path.join(base, "out", "roads-*.tgz"))
    log(f"✓ дороги: {files} файлов за {minutes} мин, пик {peak} МБ, архив {size / 1048576:.0f} МБ, "
        f"изменилось {report.get('changed')}")
    for row in lost[:20]:
        log(f"  правка {row.get('id')} не легла: {row.get('reason')}")
    if len(lost) > 20:
        log(f"  … и ещё {len(lost) - 20}")
    update_state(job, built_key=key, built=now_iso(), archive=path, archive_sha=sha, archive_bytes=size,
                 minutes=minutes, peak_mb=peak, failed=None, failed_key=None)
    return path


# ------------------------------------------------------------------- OSRM

def sha_lines(text):
    return sorted(line.strip() for line in text.splitlines()
                  if re.match(r"^[0-9a-f]{64}  \S+$", line.strip()))


def find_local_set(kind, want, dirs):
    for path in dirs:
        m = os.path.join(path, "manifest.txt")
        if os.path.exists(m):
            with open(m) as f:
                text = f.read()
            if f"algorithm {kind}" in text and sha_lines(text) == want:
                return path
    return None


def ensure_baseline(kind):
    """Локальная копия боевого графа (эталон аудита): своя сборка с тем же
    манифестом, иначе — скачать с VPS один раз (до 0,9 ГБ по туннелю)."""
    code, raw = gate("osrm-manifest", kind, timeout=120)
    want = sha_lines(raw.decode()) if code == 0 else []
    if not want:
        raise Transient(f"манифест боевого {kind} не получен")
    live = os.path.join(ROOT, "osrm", "live")
    dirs = sorted(glob.glob(os.path.join(live, f"{kind}-*")))
    dirs += sorted(glob.glob(os.path.join(ROOT, "osrm", "refresh", "*", f"{kind}-uzbekistan")), reverse=True)
    found = find_local_set(kind, want, [d for d in dirs if not d.endswith(".part")])
    if found:
        return found
    tag = hashlib.sha256("\n".join(want).encode()).hexdigest()[:12]
    dest = os.path.join(live, f"{kind}-{tag}")
    part = dest + ".part"
    shutil.rmtree(part, ignore_errors=True)
    os.makedirs(part)
    log(f"→ боевой {kind} с VPS (локальной копии нет)")
    start = time.monotonic()
    tar = subprocess.Popen(["tar", "-xzf", "-", "-C", part, "--no-same-owner"], stdin=subprocess.PIPE)
    code, _ = gate("get-osrm-live", kind, stdout=tar.stdin, timeout=6 * 3600)
    tar.stdin.close()
    if tar.wait() != 0 or code != 0:
        raise Transient(f"боевой {kind} не скачан (шлюз {code})")
    with open(os.path.join(part, "SHA256SUMS"), "w") as f:
        f.write("\n".join(want) + "\n")
    bad = verify_sums(part, want)
    if bad:
        raise Transient(f"боевой {kind}: sha не сошлись ({', '.join(bad[:3])})")
    os.replace(part, dest)
    for old in glob.glob(os.path.join(live, f"{kind}-*")):
        if old != dest:
            shutil.rmtree(old, ignore_errors=True)
    log(f"  за {time.monotonic() - start:.0f} с")
    return dest


def osrm_key(info, patches):
    files = [os.path.join(OSRM_CODE, n) for n in OSRM_FILES] + [os.path.join(SERVER, "build_osrm_mld.sh")]
    return {"pbf": info["roads_pbf"]["md5"], "patches": items_hash(patches), "code": files_hash(files)}


def cmd_osrm(args):
    job = "osrm"
    with BuildLock():
        check_space()
        prune_logs()
        step(1, 5, "выгрузка и правки маршрута с VPS")
        info = wait_not_busy(gate_json("info"))
        code, raw = gate("get-route-patches", timeout=600)
        if code != 0:
            raise Transient("правки маршрута не получены — без них не собираем")
        patches = json.loads(raw)
        key = osrm_key(info, patches)
        st = load_state().get(job, {})
        if not args.force and st.get("delivered_key") == key:
            return already_delivered(job, info, st.get("archives", []), ["osrm-mld", "osrm-ch"])
        if args.force or st.get("built_key") != key or not all(os.path.exists(a) for a in st.get("archives", [])):
            if not build_osrm(job, info, patches, key, args.date):
                return 1
        st = load_state()[job]
        if not st.get("archives"):
            log("граф: аудит не пропустил ни одного вида — сдавать нечего")
            return 1
        if args.no_upload:
            log(f"--no-upload: архивы {st['archives']} не отправлены")
            return 0
        step(5, 5, "сдача кандидатов на VPS")
        rc = 0
        for path, sha, size in zip(st["archives"], st["archive_sha"], st["archive_bytes"]):
            rc = upload(path, sha, size) or rc
        if rc == 0:
            update_state(job, delivered_key=key, delivered=now_iso())
            cleanup_after_delivery(job)
            kuma(job, True, "сдано " + ", ".join(os.path.basename(a) for a in st["archives"]))
        else:
            kuma(job, False, f"не сдано (код {rc})")
        return rc


def build_osrm(job, info, patches, key, date):
    pbf = fetch_pbf(info["roads_pbf"])
    base = os.path.join(ROOT, "osrm")
    refresh = os.path.join(base, "refresh")
    os.makedirs(refresh, exist_ok=True)
    panel = os.path.join(base, "panel_route_patches.json")
    with open(panel, "w") as f:
        json.dump(patches, f, ensure_ascii=False)
    date = date or datetime.date.today().isoformat()
    env = dict(os.environ, RADARMAP_REFRESH_WORK=refresh, RADARMAP_OSRM_PLATFORM=native_platform(),
               RADARMAP_OSRM_DOCKER_ARGS=DOCKER_LIMITS)
    script = os.path.join(OSRM_CODE, "graph_refresh.py")
    logs = os.path.join(base, "logs")
    step(2, 5, f"сборка MLD и CH, {THREADS} потока")
    code, minutes, peak = run_logged([sys.executable, script, "build", "--date", date, "--pbf", pbf,
                                      "--panel-patches", panel, "--threads", str(THREADS)],
                                     os.path.join(logs, f"{date}-build.log"), env=env, docker=True)
    if code != 0:
        update_state(job, failed=f"{now_iso()} build код {code}")
        kuma(job, False, f"сборка графа упала, код {code}")
        return False
    step(3, 5, "эталон — копия боевого графа")
    baseline = {k: ensure_baseline(k) for k in ("mld", "ch")}
    step(4, 5, "аудит против боевого")
    code, audit_min, _ = run_logged([sys.executable, script, "audit", "--date", date,
                                     "--old-mld", baseline["mld"], "--old-ch", baseline["ch"]],
                                    os.path.join(logs, f"{date}-audit.log"), env=env, docker=True)
    day = os.path.join(refresh, date)
    try:
        with open(os.path.join(day, "audit.json")) as f:
            audit = json.load(f)
    except (OSError, ValueError):
        update_state(job, failed=f"{now_iso()} аудит без audit.json (код {code})")
        kuma(job, False, "аудит графа упал")
        return False
    with open(os.path.join(day, "build.json")) as f:
        build = json.load(f)
    archives, shas, sizes = [], [], []
    step(5, 5, "упаковка прошедших аудит")
    for kind in ("mld", "ch"):
        verdict = audit[kind]
        if not verdict["pass"]:
            log(f"✗ граф {kind}: аудит не пройден — {'; '.join(verdict['fails'])}")
            continue
        set_dir = os.path.join(day, f"{kind}-uzbekistan")
        with open(os.path.join(set_dir, "PI-BUILD.json"), "w") as f:
            json.dump({"date": date, "pbf_md5": key["pbf"], "code": key["code"], "patches": key["patches"],
                       "arch": platform.machine(), "host": platform.node(), "minutes": build[kind].get("minutes"),
                       "audit": {"pass": True, "slower_pairs": verdict["slower_pairs"],
                                 "variants": verdict["variants"], "errors": verdict["errors"]}},
                      f, ensure_ascii=False, indent=1)
        members = sorted(n for n in os.listdir(set_dir) if n.startswith("uzbekistan.osrm"))
        members += ["manifest.txt", "SHA256SUMS", "PI-BUILD.json"]
        wait_cool("упаковка")
        path, sha, size = pack(f"osrm-{kind}-{date}.tgz", [(set_dir, m, m) for m in members],
                               os.path.join(base, "out"))
        prune(os.path.join(base, "out", f"osrm-{kind}-*.tgz"))
        log(f"✓ граф {kind}: аудит пройден, архив {size / 1048576:.0f} МБ")
        archives.append(path)
        shas.append(sha)
        sizes.append(size)
    update_state(job, built_key=key, built=now_iso(), date=date, archives=archives, archive_sha=shas,
                 archive_bytes=sizes, minutes=minutes, audit_minutes=audit_min, peak_mb=peak, failed=None,
                 audit_md=os.path.join(day, "audit.md"))
    return True


# ------------------------------------------------------------------- main

def short_status(state, vps, temp):
    """≤ 8 строк для бота: по задаче — сдано/принято/отказ, плюс температура."""
    lines = []
    for job, kinds, title in (("roads", ("roads",), "Дороги"), ("osrm", ("osrm-mld", "osrm-ch"), "Граф")):
        st = state.get(job) or {}
        line = f"{title}: сдано {(st.get('delivered') or '—')[:16]}"
        if st.get("failed"):
            line += f", сбой {st['failed'][:40]}"
        lines.append(line)
        for kind in kinds:
            v = (vps.get("status") or {}).get(kind) or {}
            if v.get("rejected"):
                lines.append(f"  VPS {kind}: отказ — {v['rejected'][:70]}")
            elif v.get("accepted"):
                extra = f", подменён {v['switched'][:16]}" if v.get("switched") else ""
                lines.append(f"  VPS {kind}: принят {v['accepted'][:16]}{extra}")
            elif v.get("waiting"):
                lines.append(f"  VPS {kind}: ждёт — {v['waiting'][:60]}")
    if vps.get("roads_pbf"):
        lines.append(f"Выгрузка на VPS: {vps['roads_pbf']['mtime'][:16]}, inode {vps.get('inodes_free')}")
    if temp is not None:
        lines.append(f"Pi: {temp:.0f} °C")
    return lines


def cmd_status(args):
    state = load_state()
    try:
        vps = gate_json("info")
    except Transient as e:
        vps = {}
        print(f"VPS не ответил: {e.code}")
    if args.json:
        print(json.dumps({"pi": state, "vps": vps}, ensure_ascii=False, indent=1))
        return 0
    print("\n".join(short_status(state, vps, cpu_temp())))
    return 0


def cameras_report(r):
    """Ответ кнопки «радары»: честно, что сделано на VPS и что осталось на маке."""
    live, cand, diff = r.get("live") or {}, r.get("candidate") or {}, r.get("diff") or {}
    head = (r.get("log") or ["—"])[-1][20:].strip() or "реестр прочитан"
    lines = [("✓ " if r.get("code") == 0 else "✗ отказ: ") + head]
    since = diff.get("since_last")
    if since:
        lines.append(f"С прошлой выгрузки: +{since['added']}, −{since['removed']}, без изменений {since['same']}")
    vs = diff.get("vs_live")
    if vs:
        lines.append(f"Против боевой базы v{live.get('version')} ({vs['live']} камер, ≈150 м): "
                     f"в реестре новых {vs['new_in_registry']}, пропало из реестра {vs['gone_from_registry']}")
    if cand:
        lines.append(f"Кандидат: {cand['count']} записей ({cand['mtime'][:16]}), www/cameras_candidate.json")
    lines.append("Публикация — на маке (подпись только там): append_registry.py по кандидату → "
                 "проверка → bump AppConfig.bundledDBVersion → deploy_db.sh <версия>")
    return lines


def parse_time(value):
    try:
        t = datetime.datetime.fromisoformat(value)
        return t if t.tzinfo else t.astimezone()
    except (TypeError, ValueError):
        return None


def days_since(value, now):
    t = parse_time(value)
    return None if t is None else (now - t).total_seconds() / 86400


ACTIONS = {"roads": "radarmap-roads", "osrm": "radarmap-osrm"}
TITLES = {"roads": "дорог", "osrm": "графа маршрутов"}
BUTTONS = {"roads": "«▶️ Собрать дороги сейчас»", "osrm": "«▶️ Собрать граф OSRM сейчас»"}


def advise(state, vps, now, prev=None):
    """Советы владельцу: [{id, level, text, action}]. prev — что видели в прошлый
    раз (число записей реестра), чтобы заметить резкую убыль, а не постоянную."""
    out = []

    def add(id_, level, text, action=""):
        out.append({"id": id_, "level": level, "text": text, "action": action})

    if not vps:
        add("radarmap-vps-silent", "warn", "Pi не может связаться с сервером RadarMap (туннель или сервер). "
            "Приложение у водителей работает, но новые сборки не уходят. Если не пройдёт само за пару часов — "
            "проверьте туннель wgrl на Pi.")
        return out
    status = vps.get("status") or {}
    pbf = vps.get("roads_pbf") or {}
    pbf_age = days_since(pbf.get("mtime"), now)
    for job in ("roads", "osrm"):
        st = state.get(job) or {}
        failed, delivered = parse_time((st.get("failed") or "")[:25]), parse_time(st.get("delivered"))
        if failed and (delivered is None or failed > delivered):
            add(f"radarmap-{job}-failed", "warn", f"Сборка {TITLES[job]} на Pi не удалась ({st['failed'][:16]}). "
                f"У водителей всё работает на прежних данных. Нажмите {BUTTONS[job]}; если снова не выйдет — "
                f"нужен разбор журнала на Pi.", ACTIONS[job])
    roads_pbf_done = ((state.get("roads") or {}).get("delivered_key") or {}).get("pbf")
    if pbf.get("md5") and roads_pbf_done != pbf["md5"] and pbf_age is not None and pbf_age > 1.25 \
            and not any(a["id"] == "radarmap-roads-failed" for a in out):
        add("radarmap-roads-late", "warn", f"Свежая карта OSM лежит на сервере уже {pbf_age:.0f} дн., а дороги из неё "
            f"на Pi ещё не собраны. Нажмите «▶️ Собрать дороги сейчас».", "radarmap-roads")
    osrm_age = days_since((state.get("osrm") or {}).get("delivered"), now)
    if (osrm_age is None or osrm_age > 35) and not any(a["id"] == "radarmap-osrm-failed" for a in out):
        add("radarmap-osrm-late", "warn", "Граф маршрутов не обновлялся больше месяца: новые дороги и запреты "
            "поворотов не попадают в маршруты. Нажмите «▶️ Собрать граф OSRM сейчас».", "radarmap-osrm")
    if pbf_age is not None and pbf_age > 9:
        add("radarmap-osm-stale", "warn", f"Сервер не скачивал свежую карту OSM {pbf_age:.0f} дн. (обычно по "
            "воскресеньям). Нужна проверка update_roads.sh на сервере — с Pi это не чинится.")
    for kind, job in (("roads", "roads"), ("osrm-mld", "osrm"), ("osrm-ch", "osrm")):
        v = status.get(kind) or {}
        rejected = v.get("rejected") or ""
        rej_t, acc_t = parse_time(rejected[:25]), parse_time(v.get("accepted"))
        if rejected and (acc_t is None or (rej_t and rej_t > acc_t)):
            add(f"radarmap-{kind}-rejected", "warn", f"Сервер отказался принять собранные на Pi {TITLES[job]}: "
                f"{rejected[26:200]}. Прежние данные у водителей целы. После исправления нажмите {BUTTONS[job]}.",
                ACTIONS[job])
        if v.get("switch_failed"):
            add(f"radarmap-{kind}-switch", "crit", f"Подмена графа маршрутов на сервере не удалась "
                f"({v['switch_failed'][:16]}), сработал откат. Маршруты работают на прежнем графе; нужен разбор "
                "на сервере (/var/log/radarmap-pi.log).")
    built = parse_time((status.get("roads") or {}).get("built_at"))
    published = parse_time(vps.get("roads_published"))
    if built and published and (built - published).total_seconds() > 2 * 86400:
        add("radarmap-roads-unpublished", "info", f"Новые дороги собраны {days_since(built.isoformat(), now):.0f} дн. "
            "назад и лежат на сервере, но не опубликованы для телефонов. Опубликовать можно только с мака: "
            "bash server/publish_roads.sh --auto.")
    cams = vps.get("cameras") or {}
    vs = cams.get("vs_live") or {}
    if vs.get("new_in_registry"):
        wait = days_since(cams.get("candidate_mtime"), now) or 0
        add("radarmap-cameras-new", "info" if wait < 7 else "warn",
            f"В реестре МВД {vs['new_in_registry']} радаров, которых нет в приложении (реестр от "
            f"{(cams.get('candidate_mtime') or '')[:10]}, база в приложении v{cams.get('live_version')}). "
            "Нажмите «📡 Обновить радары», чтобы взять свежий реестр; добавить их в приложение можно только "
            "на маке: append_registry.py → deploy_db.sh.", "radarmap-cameras")
    count, before = cams.get("candidate"), (prev or {}).get("cameras_candidate")
    if count and before and count < before * 0.9:
        add("radarmap-cameras-drop", "warn", f"Реестр МВД резко уменьшился: {before} → {count} записей. Скорее "
            "всего это сбой источника, а не снятые камеры. Камеры в приложении сами не пропадают; ничего не "
            "делайте, пока реестр не восстановится (проверить — «📡 Обновить радары»).", "radarmap-cameras")
    return out


def cmd_advice(_args):
    """Советы для malinka-bot: только JSON-строки в stdout, журнал — в stderr."""
    global LOG_TO_STDERR
    LOG_TO_STDERR = True
    try:
        code, out = gate("info", timeout=25)
        vps = json.loads(out) if code == 0 and out else {}
    except (Transient, ValueError):
        vps = {}
    state = load_state()
    prev = state.get("advice") or {}
    for item in advise(state, vps, datetime.datetime.now().astimezone(), prev):
        print(json.dumps(item, ensure_ascii=False))
    count = (vps.get("cameras") or {}).get("candidate")
    if count:
        update_state("advice", cameras_candidate=count)
    return 0


def cmd_cameras(_args):
    step(1, 2, "реестр МВД на VPS (update_cameras.py)")
    code, out = gate("cameras-check", timeout=1200)
    if code not in (0, 1) or not out:
        raise Transient(f"VPS не ответил на cameras-check (код {code})")
    r = json.loads(out)
    step(2, 2, "сводка")
    print("\n".join(cameras_report(r)))
    return 0 if r.get("code") == 0 else 1


def main(argv=None):
    import argparse
    p = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    p.add_argument("job", choices=("roads", "osrm", "status", "cameras", "advice", "poll", "nightly"))
    p.add_argument("--json", action="store_true", help="status: всё состояние JSON")
    p.add_argument("--force", action="store_true", help="собрать заново, даже если уже сдано")
    p.add_argument("--no-upload", action="store_true", help="собрать и проверить, на VPS не отправлять")
    p.add_argument("--date", help="дата сборки графа (по умолчанию сегодня)")
    args = p.parse_args(argv)
    try:
        return {"roads": cmd_roads, "osrm": cmd_osrm, "status": cmd_status, "cameras": cmd_cameras,
                "advice": cmd_advice, "poll": cmd_poll, "nightly": cmd_nightly}[args.job](args)
    except Transient as e:
        log(f"↻ {args.job}: {e.code} — systemd повторит")
        kuma(args.job, False, f"повтор: {e.code}")
        return 75
    except SystemExit as e:
        if isinstance(e.code, str):
            log(f"✗ {args.job}: {e.code}")
            kuma(args.job, False, e.code)
            return 1
        raise
    except Exception as e:  # noqa: BLE001 — о любом сбое должен узнать пульт
        log(f"✗ {args.job}: {e.__class__.__name__}: {e}")
        kuma(args.job, False, f"{e.__class__.__name__}: {e}")
        raise


if __name__ == "__main__":
    sys.exit(main())
