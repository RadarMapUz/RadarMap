#!/usr/bin/env python3
"""Выпуск по кнопке «Выкатить всё» — служба на маке владельца.

Ключ подписи (~/.radarmap/ota_signing.pem) есть только здесь, поэтому панель
лишь создаёт выпуск с каналами, а исполняет его этот скрипт (launchd, раз в
5 минут, uz.radarmap.publish.plist). Пока выпуск идёт, скрипт не выходит:
ведёт каналы по очереди cameras → camdb → search → hotspots → map и докладывает панели шаги.
Упавший канал не останавливает следующие — камеры не ждут карту.

Панель зовётся по ssh: `python3 /opt/radarmap/api/admin.py <флаг>`, JSON — в
stdin, ответ — последняя строка stdout. Сами выкладки делают готовые скрипты
(publish_overrides.sh, deploy_db.sh, publish_search_patch.sh, publish_roads.sh, rollback_roads.sh).

Запуск руками: python3 server/release_runner.py
Коды выхода: 0 — готово или нечего делать; 75 — сервер недоступен (launchd повторит).
"""
import base64
import fcntl
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
import time

import map_edits

HOST = os.environ.get("RADARMAP_HOST", "root@45.130.148.94")
ADMIN = "python3 /opt/radarmap/api/admin.py"
WEBROOT = "/opt/radarmap/www"
CANDIDATE = "/opt/radarmap/work/roads_tiles_candidate/index_payload_v2.json"
PI_CODE = "/opt/radarmap/pi/code/server/pi"
HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
CAMERAS = os.path.join(ROOT, "RadarMap", "Resources", "cameras.json")
HOME = os.path.expanduser("~/.radarmap")
LOCK = os.path.join(HOME, "release_runner.lock")
ARCHIVE_DIR = os.path.join(HOME, "releases")
OVERRIDES_LAST = os.environ.get("RADARMAP_OVERRIDES_LAST", os.path.join(HOME, "overrides_published.json"))

SEARCH_LAST = os.environ.get("RADARMAP_SEARCH_PATCH_LAST", os.path.join(HOME, "search_patch_published.json"))

ORDER = ("cameras", "camdb", "search", "hotspots", "map")
STEP = re.compile(r"^=== (\d)(?:[а-я])?/(\d):")
DEPLOY = re.compile(r"deploy_db\.sh (\d+)")
POLL_SECONDS = 180
MAP_TIMEOUT_SECONDS = 8 * 3600
SSH_TRIES = 3
SSH_RETRY_SECONDS = 20
sleep = time.sleep


class SshDown(Exception):
    """Сервер недоступен по ssh."""


class ChannelFailed(Exception):
    def __init__(self, error, gate=False, before=None):
        super().__init__(error)
        self.error, self.gate, self.before = error, gate, before


def log(*args):
    print(time.strftime("%H:%M:%S"), *args, flush=True)


def ssh(command, data=None, timeout=120):
    """ssh на сервер. Код 255 — сама связь; после повторов — SshDown."""
    last = None
    for attempt in range(SSH_TRIES):
        last = subprocess.run(["ssh", "-o", "BatchMode=yes", "-o", "ConnectTimeout=20", HOST, command],
                              input=data, capture_output=True, text=True, timeout=timeout)
        if last.returncode != 255:
            return last
        if attempt + 1 < SSH_TRIES:
            sleep(SSH_RETRY_SECONDS)
    raise SshDown((last.stderr or "").strip()[:200])


def run(cmd, env=None, cwd=None, on_line=None):
    """Локальная команда с потоком строк в журнал. → (код, строки)."""
    process = subprocess.Popen(cmd, env=env, cwd=cwd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    lines = []
    for line in process.stdout:
        sys.stdout.write(line)
        line = line.rstrip("\n")
        lines.append(line)
        if on_line:
            on_line(line)
    return process.wait(), lines


def panel(flag, payload=None):
    """Вызов панели → словарь из последней строки stdout."""
    data = json.dumps(payload, ensure_ascii=False) if payload is not None else ""
    done = ssh(f"{ADMIN} {flag}", data=data)
    if done.returncode != 0:
        raise RuntimeError(f"панель {flag}: " + (done.stderr or done.stdout).strip()[-200:])
    lines = [line for line in done.stdout.strip().splitlines() if line.strip()]
    if not lines:
        raise RuntimeError(f"панель {flag} ответила пусто")
    return json.loads(lines[-1])


def upload(local, remote):
    """Файл на сервер атомарно (через .tmp). → текст ошибки или ''."""
    done = subprocess.run(["scp", "-q", local, f"{HOST}:{remote}.tmp"], capture_output=True, text=True, timeout=120)
    if done.returncode != 0:
        return (done.stderr or "scp не удался").strip()[-200:]
    moved = ssh(f"mv {remote}.tmp {remote}")
    return "" if moved.returncode == 0 else (moved.stderr or "mv не удался").strip()[-200:]


def remote_text(path):
    done = ssh(f"cat {path}")
    return done.stdout if done.returncode == 0 else None


def sha_of(data):
    return hashlib.sha256(data.encode() if isinstance(data, str) else data).hexdigest()


def server_version(name):
    text = remote_text(f"{WEBROOT}/{name}")
    try:
        return json.loads(text)["version"]
    except Exception:
        return None


def overrides_state():
    """(версия, sha256 файла) опубликованных решений; (0, None) — ещё не было."""
    return envelope_state("overrides.json")


def search_state():
    """(версия, sha256 файла) опубликованной заплатки поиска; (0, None) — ещё не было."""
    return envelope_state("search_patch.json")


def envelope_version(text):
    try:
        return int(json.loads(base64.b64decode(json.loads(text)["payload"]))["version"])
    except Exception:  # noqa: BLE001 — нечитаемый файл версии не даёт
        return 0


def local_envelope_version(path):
    try:
        with open(path, encoding="utf-8") as handle:
            return envelope_version(handle.read())
    except OSError:
        return 0


def next_version(server_version, last_path, archive_prefix=None, panel_known=0):
    """Новая версия = наибольшая из всех известных + 1, только вперёд: телефон
    держит файл по номеру версии, и повтор номера он принимает за «то же»."""
    top = max(int(server_version or 0), int(panel_known or 0), local_envelope_version(last_path))
    if archive_prefix and os.path.isdir(ARCHIVE_DIR):
        for name in os.listdir(ARCHIVE_DIR):
            if name.startswith(archive_prefix) and name.endswith(".json"):
                number = name[len(archive_prefix):-len(".json")].lstrip("v")
                top = max(top, int(number) if number.isdigit() else 0,
                          local_envelope_version(os.path.join(ARCHIVE_DIR, name)))
    return top + 1


def search_next_version(server_version):
    try:
        known = int(panel("--search-patch-known-version").get("version") or 0)
    except SshDown:
        raise
    except Exception as error:  # noqa: BLE001 — панель без флага: остальные источники всё равно считаются
        log("панель не назвала известную версию заплатки:", error)
        known = 0
    return next_version(server_version, SEARCH_LAST, "search_patch-", known)


def sign_envelope(payload_text):
    """Конверт {payload, sig} тем же ключом и тем же способом, что в publish_*.sh."""
    key = os.environ.get("RADARMAP_OTA_KEY", os.path.expanduser("~/.radarmap/ota_signing.pem"))
    if not os.path.exists(key):
        raise ChannelFailed("Нет ключа подписи: " + key)
    data = payload_text.encode("utf-8")
    with tempfile.NamedTemporaryFile(suffix=".payload") as source:
        source.write(data)
        source.flush()
        signed = subprocess.run(["openssl", "pkeyutl", "-sign", "-inkey", key, "-rawin", "-in", source.name],
                                capture_output=True, timeout=60)
    if signed.returncode != 0 or not signed.stdout:
        raise ChannelFailed("Не подписал заплатку: " + signed.stderr.decode(errors="replace").strip()[-200:])
    return json.dumps({"payload": base64.b64encode(data).decode(),
                       "sig": base64.b64encode(signed.stdout).decode()}) + "\n"


def envelope_state(name):
    text = remote_text(f"{WEBROOT}/{name}")
    if not text:
        return 0, None
    try:
        version = json.loads(base64.b64decode(json.loads(text)["payload"]))["version"]
    except Exception:
        return 0, sha_of(text)
    return version, sha_of(text)


# Хэши индекса дорог: живой (конверт, берём payload) и кандидата — как в проверке ворот.
SHA_PROBE = r"""
import base64, hashlib, json
def sha(path, envelope=False):
    try:
        data = open(path, "rb").read()
        if envelope:
            data = base64.b64decode(json.loads(data)["payload"])
        return hashlib.sha256(data).hexdigest()[:16]
    except Exception:
        return None
print(json.dumps({"live": sha("%s/roads_index_v2.json", True), "candidate": sha("%s")}))
""" % (WEBROOT, CANDIDATE)

ROADS_REQUEST = r"""
import json, sys
sys.path.insert(0, "%s")
import pi_vps
print(json.dumps(pi_vps.request_roads(json.load(sys.stdin)["by"])))
""" % PI_CODE

ROADS_PROGRESS = r"""
import json, sys
sys.path.insert(0, "%s")
import pi_vps
print(json.dumps(pi_vps.roads_progress()))
""" % PI_CODE


def roads_hashes():
    done = ssh("python3 -", data=SHA_PROBE)
    if done.returncode != 0:
        raise RuntimeError("не прочитал индекс дорог: " + (done.stderr or "").strip()[-200:])
    return json.loads(done.stdout.strip().splitlines()[-1])


def pi_call(code, payload=None):
    done = ssh("python3 -", data=code if payload is None else code.replace("json.load(sys.stdin)", json.dumps(payload)))
    if done.returncode != 0:
        raise RuntimeError("офисный компьютер: " + (done.stderr or done.stdout).strip()[-200:])
    return json.loads(done.stdout.strip().splitlines()[-1])


def minutes_text(minutes):
    minutes = max(int(minutes), 1)
    hours, rest = divmod(minutes, 60)
    return f"~{hours} ч {rest} мин" if hours and rest else (f"~{hours} ч" if hours else f"~{minutes} мин")


def tail(lines, count=3):
    return " / ".join(line.strip() for line in lines[-count:] if line.strip())


def before_of(rollback):
    """Что панель запомнила «до» откатываемого выпуска."""
    return (rollback or {}).get("before") or {}


# ---------- каналы выпуска ----------

def release_cameras(ctx):
    ctx.step(1, 4, "Забираю решения модератора")
    version, sha = overrides_state()
    before = {"version": version, "sha256": sha}
    new = next_version(version, OVERRIDES_LAST)
    ctx.step(2, 4, "Подписываю решения")
    code, lines = run(["bash", os.path.join(HERE, "publish_overrides.sh"), str(new), "--yes"])
    if code != 0:
        raise ChannelFailed("Решения не опубликованы: " + tail(lines), before=before)
    ctx.step(3, 4, "Проверяю, что сервер раздаёт новое")
    got_version, got_sha = overrides_state()
    expected = None
    if os.path.exists(OVERRIDES_LAST):
        with open(OVERRIDES_LAST, "rb") as handle:
            expected = sha_of(handle.read())
    if got_version != new or (expected and got_sha != expected):
        raise ChannelFailed(f"Сервер раздаёт не то: версия {got_version}, ждали {new}", before=before)
    ctx.step(4, 4, f"Решения опубликованы, версия {new}")
    return {"before": before, "after": {"version": new, "sha256": got_sha}}


def release_camdb(ctx):
    ctx.step(1, 4, "Сохраняю текущую базу камер")
    old = server_version("version.json")
    if old is None:
        raise ChannelFailed("Не прочитал версию базы на сервере")
    os.makedirs(ARCHIVE_DIR, exist_ok=True)
    archive = os.path.join(ARCHIVE_DIR, f"camdb-v{old}.json")
    with open(CAMERAS, encoding="utf-8") as handle:
        cameras_text = handle.read()
    with open(archive, "w", encoding="utf-8") as handle:
        json.dump({"version": old, "cameras": cameras_text, "version_json": remote_text(f"{WEBROOT}/version.json")},
                  handle, ensure_ascii=False)
    before = {"version": old, "archive": archive}
    ctx.step(2, 4, "Вписываю камеры из панели в базу")
    code, lines = run([sys.executable, os.path.join(HERE, "add_cameras.py")], cwd=ROOT)
    if code != 0:
        raise ChannelFailed("Не вписал камеры: " + tail(lines), before=before)
    found = next((m for m in map(DEPLOY.search, lines) if m), None)
    if not found:
        os.remove(archive)
        return {"state": "skipped", "message": "Новых и изменённых камер нет"}
    new = int(found.group(1))
    ctx.step(3, 4, "Подписываю и выкладываю базу")
    code, lines = run(["bash", os.path.join(HERE, "deploy_db.sh"), str(new)], cwd=ROOT)
    if code != 0:
        raise ChannelFailed("База не выложена: " + tail(lines), before=before)
    ctx.step(4, 4, "Проверяю, что сервер раздаёт новое")
    got = server_version("version.json")
    if got != new:
        raise ChannelFailed(f"Сервер раздаёт версию {got}, ждали {new}", before=before)
    return {"before": before, "after": {"version": new}}


def release_map(ctx):
    total = 7
    ctx.step(1, total, "Прошу офисный компьютер собрать карту")
    hashes = roads_hashes()
    before = {"index_sha": hashes["live"]}
    pi_call(ROADS_REQUEST, {"by": ctx.by})
    started = time.time()
    while True:
        panel("--release-heartbeat")
        progress = pi_call(ROADS_PROGRESS)
        stage = progress.get("stage")
        if stage == "accepted":
            break
        if stage == "rejected":
            raise ChannelFailed("Сборку отклонили: " + str(progress.get("error") or "причина не названа"), before=before)
        if time.time() - started > MAP_TIMEOUT_SECONDS:
            raise ChannelFailed("Сборка карты не завершилась за 8 часов", before=before)
        if stage == "received":
            text = "Сборка получена, сервер её проверяет"
        elif stage == "requested":
            text = "Запрос ждёт очереди на офисном компьютере"
        else:
            text = f"Сборка на офисном компьютере, осталось {minutes_text(progress.get('eta_minutes') or 5)}"
        ctx.step(2, total, text)
        sleep(POLL_SECONDS)
    candidate = roads_hashes()["candidate"]
    if not candidate:
        raise ChannelFailed("Кандидата карты на сервере нет", before=before)
    env = dict(os.environ)
    env.pop("RADARMAP_ALLOW_BIG", None)
    if ctx.waiver:
        env["RADARMAP_ALLOW_BIG"] = ctx.waiver
    names = {1: "Проверяю и забираю кандидата", 2: "Подписываю индексы", 3: "Выкладываю тайлы", 4: "Выкладываю подписанные индексы"}

    def on_line(line):
        match = STEP.match(line)
        if match:
            number = int(match.group(1))
            ctx.step(2 + number, total, names.get(number, "Выпускаю карту"))
    code, lines = run(["bash", os.path.join(HERE, "publish_roads.sh"), "--auto"], env=env, on_line=on_line)
    if code != 0:
        stops = [line.strip() for line in lines if line.strip().startswith("СТОП")]
        if stops:
            raise ChannelFailed("; ".join(stops)[:600], gate=True, before=before)
        raise ChannelFailed("Выпуск карты упал: " + tail(lines), before=before)
    ctx.step(7, total, "Проверяю, что сервер раздаёт новое")
    live = roads_hashes()["live"]
    if live != candidate:
        raise ChannelFailed("Сервер раздаёт не ту карту, что выложили", before=before)
    return {"before": before, "after": {"index_sha": live}}


def hotspots_state():
    """(sha файла, мест всего, из них модератора); (None, 0, 0) — файла нет."""
    text = remote_text(f"{WEBROOT}/hotspots.json")
    if not text:
        return None, 0, 0
    try:
        spots = json.loads(base64.b64decode(json.loads(text)["payload"]))["spots"]
    except Exception:
        return sha_of(text), 0, 0
    return sha_of(text), len(spots), sum(1 for spot in spots if spot.get("mod"))


def release_hotspots(ctx):
    ctx.step(1, 3, "Сохраняю текущие места треног")
    text = remote_text(f"{WEBROOT}/hotspots.json")
    before = {"sha256": sha_of(text) if text else None}
    if text:
        os.makedirs(ARCHIVE_DIR, exist_ok=True)
        archive = os.path.join(ARCHIVE_DIR, time.strftime("hotspots-%Y%m%d-%H%M%S.json"))
        with open(archive, "w", encoding="utf-8") as handle:
            handle.write(text)
        before["archive"] = archive
    ctx.step(2, 3, "Собираю места на сервере и подписываю")
    code, lines = run(["bash", os.path.join(HERE, "publish_hotspots.sh")])
    if code != 0:
        raise ChannelFailed("Места не опубликованы: " + tail(lines), before=before)
    ctx.step(3, 3, "Проверяю, что сервер раздаёт новое")
    sha, total, moderator = hotspots_state()
    if not sha:
        raise ChannelFailed("На сервере нет файла мест после публикации", before=before)
    return {"before": before, "after": {"sha256": sha},
            "message": f"Мест треног: {total}, из них отмечено модератором: {moderator}"}


def release_search(ctx):
    ctx.step(1, 4, "Сохраняю текущую заплатку поиска")
    version, sha = search_state()
    before = {"version": version, "sha256": sha}
    text = remote_text(f"{WEBROOT}/search_patch.json") if sha else None
    if text:
        os.makedirs(ARCHIVE_DIR, exist_ok=True)
        archive = os.path.join(ARCHIVE_DIR, f"search_patch-v{version}.json")
        with open(archive, "w", encoding="utf-8") as handle:
            handle.write(text)
        before["archive"] = archive
    new = search_next_version(version)
    ctx.step(2, 4, "Подписываю заплатку")
    code, lines = run(["bash", os.path.join(HERE, "publish_search_patch.sh"), str(new), "--yes"])
    if code != 0:
        raise ChannelFailed("Заплатка не опубликована: " + tail(lines), before=before)
    ctx.step(3, 4, "Проверяю, что сервер раздаёт новое")
    got_version, got_sha = search_state()
    expected = None
    if os.path.exists(SEARCH_LAST):
        with open(SEARCH_LAST, "rb") as handle:
            expected = sha_of(handle.read())
    if got_version != new or (expected and got_sha != expected):
        raise ChannelFailed(f"Сервер раздаёт не то: версия {got_version}, ждали {new}", before=before)
    ctx.step(4, 4, f"Заплатка опубликована, версия {new}")
    return {"before": before, "after": {"version": new, "sha256": got_sha},
            "message": "Телефоны берут заплатку в течение суток"}


# ---------- откат ----------

def rollback_cameras(ctx):
    # Панель, ставя откат в очередь, уже вернула решения этого выпуска
    # прежними (снятые решения больше не в списке). Остаётся выпустить
    # текущий снимок новой версией — тем же путём, что и обычный выпуск.
    return release_cameras(ctx)


def rollback_camdb(ctx):
    archive = before_of(ctx.rollback).get("archive")
    if not archive or not os.path.exists(archive):
        raise ChannelFailed("Архив прежней базы не найден: " + str(archive))
    ctx.step(1, 3, "Достаю прежнюю базу камер из архива")
    with open(archive, encoding="utf-8") as handle:
        saved = json.load(handle)
    current = server_version("version.json")
    if current is None:
        raise ChannelFailed("Не прочитал версию базы на сервере")
    new = current + 1
    before = {"version": current}
    with open(CAMERAS + ".tmp", "w", encoding="utf-8") as handle:
        handle.write(saved["cameras"])
    os.replace(CAMERAS + ".tmp", CAMERAS)
    ctx.step(2, 3, f"Выкладываю прежнюю базу как версию {new}")
    code, lines = run(["bash", os.path.join(HERE, "deploy_db.sh"), str(new)], cwd=ROOT)
    if code != 0:
        raise ChannelFailed("База не выложена: " + tail(lines), before=before)
    ctx.step(3, 3, "Проверяю, что сервер раздаёт новое")
    got = server_version("version.json")
    if got != new:
        raise ChannelFailed(f"Сервер раздаёт версию {got}, ждали {new}", before=before)
    return {"before": before, "after": {"version": new, "archive": archive}}


def rollback_search(ctx):
    # Прежнее содержимое выкладывается НОВОЙ версией и заново подписанным:
    # старый файл вернул бы телефонам уже виденную версию, и они его не взяли бы.
    # Версия «до» — 0 без архива: заплатки не было, выкладываем пустую.
    rolled = before_of(ctx.rollback)
    archive = rolled.get("archive")
    if archive:
        if not os.path.exists(archive):
            raise ChannelFailed("Прежней заплатки нет в архиве: " + str(archive))
        with open(archive, encoding="utf-8") as handle:
            saved = handle.read()
        try:
            old = json.loads(base64.b64decode(json.loads(saved)["payload"]))
            old_version = int(old["version"])
        except Exception:  # noqa: BLE001 — любой мусор в архиве — отказ, а не падение
            raise ChannelFailed("Архив прежней заплатки не читается: " + str(archive))
        content = {name: old.get(name) or [] for name in ("houses", "venues", "aliases")}
    elif "version" in rolled and not rolled["version"]:
        old_version = None
        content = {"houses": [], "venues": [], "aliases": []}
    else:
        raise ChannelFailed("Прежней заплатки нет в архиве: " + str(archive))
    current_version, current_sha = search_state()
    before = {"version": current_version, "sha256": current_sha}
    new = search_next_version(current_version)
    payload = dict(content, version=new, generated=time.strftime("%Y-%m-%d", time.gmtime()))
    problem = map_edits.search_patch_problem(payload, expect_version=new)
    if problem:
        raise ChannelFailed("Прежняя заплатка не проходит проверку: " + problem, before=before)
    ctx.step(1, 3, f"Выкладываю прежнюю заплатку поиска как версию {new}" if old_version
             else f"Выкладываю пустую заплатку как версию {new}")
    envelope = sign_envelope(map_edits.canonical_patch(payload))
    os.makedirs(os.path.dirname(SEARCH_LAST), exist_ok=True)
    staged = SEARCH_LAST + ".new"
    with open(staged, "w", encoding="utf-8") as handle:
        handle.write(envelope)
    error = upload(staged, f"{WEBROOT}/search_patch.json")
    if error:
        os.remove(staged)
        raise ChannelFailed("Не залил прежнюю заплатку: " + error, before=before)
    os.replace(staged, SEARCH_LAST)
    ctx.step(2, 3, "Проверяю, что сервер раздаёт прежнее")
    got_version, got_sha = search_state()
    if got_version != new or got_sha != sha_of(envelope):
        raise ChannelFailed("После отката сервер раздаёт не прежнюю заплатку", before=before)
    ctx.step(3, 3, "Сообщаю панели, какая заплатка лежит")
    if old_version:
        panel(f"--mark-search-patch {new} --like {int(old_version)}")
    else:
        panel(f"--mark-search-patch {new} --empty")
    return {"before": before, "after": {"version": got_version, "sha256": got_sha, "archive": archive}}


def rollback_hotspots(ctx):
    archive = before_of(ctx.rollback).get("archive")
    if not archive or not os.path.exists(archive):
        raise ChannelFailed("Архив прежних мест не найден: " + str(archive))
    before = {"sha256": hotspots_state()[0]}
    ctx.step(1, 2, "Возвращаю прежние места треног")
    error = upload(archive, f"{WEBROOT}/hotspots.json")
    if error:
        raise ChannelFailed("Не залил прежний файл мест: " + error, before=before)
    ctx.step(2, 2, "Проверяю, что сервер раздаёт прежнее")
    with open(archive, encoding="utf-8") as handle:
        wanted = sha_of(handle.read())
    got = hotspots_state()[0]
    if got != wanted:
        raise ChannelFailed("После отката сервер раздаёт не прежние места", before=before)
    return {"before": before, "after": {"sha256": got, "archive": archive}}


def rollback_map(ctx):
    wanted = before_of(ctx.rollback).get("index_sha")
    before = {"index_sha": roads_hashes()["live"]}
    ctx.step(1, 2, "Возвращаю прежние дороги")
    code, lines = run(["bash", os.path.join(HERE, "rollback_roads.sh")])
    if code != 0:
        raise ChannelFailed("Откат карты не удался: " + tail(lines), before=before)
    ctx.step(2, 2, "Проверяю, что сервер раздаёт прежнее")
    live = roads_hashes()["live"]
    if wanted and live != wanted:
        raise ChannelFailed("После отката сервер раздаёт не прежнюю карту", before=before)
    return {"before": before, "after": {"index_sha": live}}


RELEASE = {"cameras": release_cameras, "camdb": release_camdb, "search": release_search,
           "hotspots": release_hotspots, "map": release_map}
ROLLBACK = {"cameras": rollback_cameras, "camdb": rollback_camdb, "search": rollback_search,
            "hotspots": rollback_hotspots, "map": rollback_map}


class Context:
    def __init__(self, release, item):
        self.release_id = release["id"]
        self.channel = item["channel"]
        self.waiver = item.get("waiver") or ""
        self.rollback = item.get("rollback")
        self.by = release.get("by") or "панель"

    def report(self, state, **fields):
        value = dict(fields, release=self.release_id, channel=self.channel, state=state)
        try:
            panel("--release-report", value)
        except SshDown:
            raise
        except Exception as error:  # noqa: BLE001 — доклад не должен ронять выпуск
            log("доклад не принят:", error)

    def step(self, number, total, message):
        log(f"[{self.channel}] {number}/{total} {message}")
        self.report("running", step=number, total=total, message=message)


def run_channel(release, item):
    ctx = Context(release, item)
    table = ROLLBACK if release.get("kind") == "rollback" else RELEASE
    ctx.report("running", step=0, total=0, message="Начинаю")
    try:
        handler = table.get(ctx.channel)
        if not handler:
            raise ChannelFailed(f"Неизвестный канал: {ctx.channel}")
        result = handler(ctx)
    except SshDown:
        raise
    except ChannelFailed as failed:
        log(f"[{ctx.channel}] упал: {failed.error}")
        ctx.report("failed", error=failed.error, gate=failed.gate, before=failed.before or {})
        return
    except Exception as error:  # noqa: BLE001 — любая поломка — в панель, а не молча
        log(f"[{ctx.channel}] исключение: {error!r}")
        ctx.report("failed", error=f"Неожиданная ошибка: {error}"[:600], gate=False)
        return
    state = result.get("state", "done")
    ctx.report(state, message=result.get("message") or ("Готово" if state == "done" else ""),
               before=result.get("before") or {}, after=result.get("after") or {})


def handle(release):
    items = sorted(release.get("channels") or [],
                   key=lambda item: ORDER.index(item["channel"]) if item.get("channel") in ORDER else len(ORDER))
    log(f"выпуск {release['id']} ({release.get('kind')}): " + ", ".join(item["channel"] for item in items))
    for item in items:
        run_channel(release, item)
    panel("--release-finish", {"release": release["id"]})


def main():
    os.makedirs(HOME, exist_ok=True)
    with open(LOCK, "w") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError:
            return 0                      # прошлый выпуск ещё идёт
        try:
            panel("--release-heartbeat")
            release = panel("--release-next").get("release")
            if not release:
                return 0
            handle(release)
        except SshDown as error:
            log("сервер недоступен:", error)
            return 75
        return 0


if __name__ == "__main__":
    sys.exit(main())
