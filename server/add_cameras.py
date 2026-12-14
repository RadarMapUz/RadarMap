#!/usr/bin/env python3
"""Новые и изменённые камеры из панели — в базу cameras.json.

Модератор ставит камеру в панели; в базу её вносит владелец этим скриптом на
своём маке, потом публикует базу как обычно (deploy_db.sh). Порядок тот же,
что у прошлых пополнений: камеры только ДОПИСЫВАЮТСЯ в конец со следующими
id — id прошлых камер живут в истории поездок водителей, и переписывать их
нельзя.

    python3 server/add_cameras.py            # показать, что войдёт, и вписать
    python3 server/add_cameras.py --dry-run  # только показать

После записи скрипт печатает команду публикации и отмечает камеры в панели
как «в базе vN».
"""
import json
import math
import os
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import admin  # noqa: E402 — формат строки базы живёт рядом с панелью (camera_record)
import camera_checks  # noqa: E402 — слова для вывода: что именно у камеры поменялось

HOST = os.environ.get("RADARMAP_HOST", "root@45.130.148.94")
DB = os.path.join(HERE, "..", "RadarMap", "Resources", "cameras.json")
DUPLICATE_METERS = 15


def meters(a, b):
    lat = math.radians((a[0] + b[0]) / 2)
    return math.hypot((a[0] - b[0]) * 111320, (a[1] - b[1]) * 111320 * math.cos(lat))


def plan(cameras, additions):
    """→ (новые строки базы, пары (id в панели, id в базе), пропущенные с причиной)."""
    next_id = max(camera["id"] for camera in cameras) + 1
    records, pairs, skipped = [], [], []
    for row in additions:
        twin = next((c for c in cameras + records
                     if meters((c["lat"], c["lon"]), (row["lat"], row["lon"])) < DUPLICATE_METERS
                     and c.get("type") == admin.NEW_CAMERA_TYPES[row["type"]]), None)
        if twin:
            skipped.append((row["id"], f"рядом уже есть такая же камера #{twin['id']}"))
            continue
        records.append(admin.camera_record(row, next_id))
        pairs.append((row["id"], next_id))
        next_id += 1
    return records, pairs, skipped


def apply_edits(cameras, edits):
    """Правки существующих камер — на месте, id не меняются. → (база, применённые id, пропущенные)."""
    by_id = {camera["id"]: index for index, camera in enumerate(cameras)}
    out = list(cameras)
    done, skipped = [], []
    for edit in edits:
        index = by_id.get(edit["camera_id"])
        if index is None:
            skipped.append((edit["camera_id"], "такой камеры в базе нет"))
            continue
        out[index] = admin.apply_camera_edit(out[index], edit)
        done.append(edit["camera_id"])
    return out, done, skipped


def ssh(command):
    done = subprocess.run(["ssh", "-o", "BatchMode=yes", HOST, command], capture_output=True, text=True,
                          timeout=120)
    if done.returncode != 0:
        raise SystemExit("сервер: " + (done.stderr or done.stdout).strip()[:300])
    return done.stdout


def main():
    dry = "--dry-run" in sys.argv
    additions = json.loads(ssh("python3 /opt/radarmap/api/admin.py --export-camera-additions"))["items"]
    edits = json.loads(ssh("python3 /opt/radarmap/api/admin.py --export-camera-edits"))["items"]
    if not additions and not edits:
        print("новых и изменённых камер из панели нет")
        return 0
    with open(DB, encoding="utf-8") as handle:
        cameras = json.load(handle)
    cameras, edited, edit_skipped = apply_edits(cameras, edits)
    words = {edit["camera_id"]: admin.camera_card_words(
        {k: edit.get(k) for k in ("covers", "dir", "checks", "zone", "hours")}, "") for edit in edits}
    for camera_id in edited:
        print(f"  ~ #{camera_id} изменена: {words.get(camera_id) or 'тип, сторона, лимит'}")
    for camera_id, why in edit_skipped:
        print(f"  пропущена правка #{camera_id}: {why}")
    version = json.loads(ssh("cat /opt/radarmap/www/version.json"))["version"] + 1
    records, pairs, skipped = plan(cameras, additions)
    for record in records:
        side = ("обе стороны" if record.get("covers") == "both" or "dir" not in record
                else f"одна сторона {record['dir']}°")
        what = camera_checks.describe(record.get("checks"), None, zone=record.get("zone"), hours=record.get("hours"))
        print(f"  + #{record['id']} {record['type']} · {record['location'] or 'без улицы'} · {side}"
              + (f" · {what}" if what else ""))
    for add_id, why in skipped:
        print(f"  пропущена №{add_id}: {why}")
    if dry or not (records or edited):
        return 0
    with open(DB + ".tmp", "w", encoding="utf-8") as handle:
        json.dump(cameras + records, handle, ensure_ascii=False, separators=(",", ":"))
    os.replace(DB + ".tmp", DB)
    if pairs:
        ssh("python3 /opt/radarmap/api/admin.py --mark-camera-additions " + str(version) + " "
            + " ".join(f"{a}:{b}" for a, b in pairs))
    if edited:
        ssh("python3 /opt/radarmap/api/admin.py --mark-camera-edits " + str(version) + " "
            + " ".join(str(camera_id) for camera_id in edited))
    print(f"вписано новых {len(records)}, изменено {len(edited)}, всего в базе {len(cameras) + len(records)}.")
    print(f"дальше: bash server/deploy_db.sh {version}")
    print(f"и в приложении AppConfig.bundledDBVersion = {version} — бандл и прод из одного файла")
    return 0


if __name__ == "__main__":
    sys.exit(main())
