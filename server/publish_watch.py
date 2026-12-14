#!/usr/bin/env python3
"""Выпуск карты по кнопке из панели — служба на маке владельца.

Ключ подписи живёт только здесь, поэтому кнопка «Выпустить к водителям» в
панели лишь кладёт на сервер разрешение (publish-approved.json). Этот скрипт
раз в несколько минут (launchd, uz.radarmap.publish.plist) спрашивает сервер,
есть ли разрешённый кандидат, и если есть — сам запускает
publish_roads.sh --auto с теми же воротами. Шаги пишет обратно на сервер
(publish-progress.json): из них панель рисует полосу прогресса.

Разрешение действует только на того кандидата, которого видел модератор:
сменился кандидат — разрешение снимается, выпуск не идёт. Ворота
пропускаются только с причиной, введённой человеком в панели.

Запуск руками: python3 server/publish_watch.py [--once]
"""
import fcntl
import json
import os
import re
import subprocess
import sys
import time

HOST = os.environ.get("RADARMAP_HOST", "root@45.130.148.94")
PI_DIR = "/opt/radarmap/pi"
CANDIDATE = "/opt/radarmap/work/roads_tiles_candidate/index_payload_v2.json"
LIVE = "/opt/radarmap/www/roads_index_v2.json"
HERE = os.path.dirname(os.path.abspath(__file__))
LOCK = os.path.expanduser("~/.radarmap/publish_watch.lock")
STEP = re.compile(r"^=== (\d)(?:[а-я])?/(\d):")

# Один заход на сервер: разрешение, кандидат и живой индекс — одной строкой JSON.
PROBE = r"""
import base64, hashlib, json, os
def sha(path, envelope=False):
    try:
        data = open(path, "rb").read()
        if envelope:
            data = base64.b64decode(json.loads(data)["payload"])
        return hashlib.sha256(data).hexdigest()[:16]
    except Exception:
        return None
try:
    approved = json.load(open("%(pi)s/publish-approved.json"))
except Exception:
    approved = None
print(json.dumps({"approved": approved, "candidate": sha("%(cand)s"), "live": sha("%(live)s", True)}))
""" % {"pi": PI_DIR, "cand": CANDIDATE, "live": LIVE}


def ssh(command, data=None, timeout=60):
    return subprocess.run(["ssh", "-o", "BatchMode=yes", "-o", "ConnectTimeout=20", HOST, command],
                          input=data, capture_output=True, text=True, timeout=timeout)


def probe():
    done = ssh("python3 -", data=PROBE)
    if done.returncode != 0:
        raise RuntimeError("сервер недоступен: " + (done.stderr or "").strip()[:200])
    return json.loads(done.stdout.strip().splitlines()[-1])


def report(state, **fields):
    """Шаг выпуска — на сервер, атомарно: панель читает этот файл."""
    value = dict(fields, state=state, updated=int(time.time()))
    path = f"{PI_DIR}/publish-progress.json"
    ssh(f"cat > {path}.tmp && mv {path}.tmp {path}", data=json.dumps(value, ensure_ascii=False))


def drop_approval():
    ssh(f"rm -f {PI_DIR}/publish-approved.json")


def decide(snapshot):
    """Что делать с тем, что лежит на сервере. Чистая функция — под тесты.

    → ("wait", None) | ("stale", причина) | ("publish", разрешение)"""
    approved = snapshot.get("approved")
    if not approved:
        return "wait", None
    cand, live = snapshot.get("candidate"), snapshot.get("live")
    if not cand:
        return "stale", "кандидата на сервере нет"
    if approved.get("candidate") != cand:
        return "stale", "кандидат сменился после разрешения — разрешите выпуск заново"
    if cand == live:
        return "stale", "этот кандидат уже у водителей"
    return "publish", approved


def gate_failure(lines):
    """Строки СТОП ворот — причина для панели; пусто, если упало не на воротах."""
    return [line.strip() for line in lines if line.strip().startswith("СТОП")]


def publish(approved, candidate):
    env = dict(os.environ)
    env.pop("RADARMAP_ALLOW_BIG", None)
    if approved.get("allow_big"):
        env["RADARMAP_ALLOW_BIG"] = f'{approved["allow_big"]} ({approved.get("by") or "панель"})'
    common = {"by": approved.get("by"), "candidate": candidate, "total": 4}
    report("publishing", step=0, **common)
    process = subprocess.Popen(["bash", os.path.join(HERE, "publish_roads.sh"), "--auto"], env=env,
                               stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    lines = []
    for line in process.stdout:
        sys.stdout.write(line)
        lines.append(line.rstrip("\n"))
        match = STEP.match(line)
        if match:
            report("publishing", step=int(match.group(1)), **common)
    code = process.wait()
    drop_approval()
    if code == 0:
        report("published", step=4, **common)
        return 0
    stops = gate_failure(lines)
    error = "; ".join(stops) if stops else "выпуск упал: " + " / ".join(lines[-3:])
    report("failed", error=error[:600], gate=bool(stops), **common)
    return code


def main():
    os.makedirs(os.path.dirname(LOCK), exist_ok=True)
    with open(LOCK, "w") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError:
            return 0                      # прошлый выпуск ещё идёт
        snapshot = probe()
        action, detail = decide(snapshot)
        if action == "wait":
            return 0
        if action == "stale":
            drop_approval()
            report("failed", error=detail, gate=False, candidate=snapshot.get("candidate"))
            return 0
        return publish(detail, snapshot["candidate"])


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception as error:  # noqa: BLE001 — launchd повторит через интервал
        print(f"publish_watch: {error}", file=sys.stderr)
        sys.exit(75)
