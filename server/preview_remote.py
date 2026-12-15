#!/usr/bin/env python3
"""Сборщик предпросмотра на домашнем ноутбуке владельца (Windows, Python 3.11+).

VPS собирает участок живого вида ~30 с, ноутбук (Ryzen 9 5900HS) — ~9 с, тайлы
байт в байт те же (замер 15.12). Панель отдаёт сюда задание по SSH и, если
ноутбук молчит, собирает у себя (preview_build.RemoteBuilder).

Ключ VPS на ноутбуке ограничен одной командой — этим файлом
(authorized_keys: command="…python… preview_remote.py",restrict), поэтому
режим приходит в SSH_ORIGINAL_COMMAND, а не в аргументах:

    hello              → JSON: подпись кода и выгрузок
    build              ← JSON {tiles, items}; → tar.gz тайлов рамки и отчёта
    install-code       ← tar.gz *.py сборки (только плоские имена .py)
    put-input <name>   ← gzip выгрузки страны (только имена из preview_build.INPUTS)

Только stdlib. Ничего, кроме этих четырёх режимов, файл не делает.
"""
import gzip
import hashlib
import io
import json
import os
import re
import shutil
import subprocess
import sys
import tarfile
import time

CODE = os.path.dirname(os.path.abspath(__file__))
WORK = os.environ.get("RADARMAP_REMOTE_WORK") or os.path.join(os.path.dirname(CODE), "work")
STAMP_FILE = "inputs_stamp.json"
NAME_RE = re.compile(r"[a-z_][a-z0-9_]*\.py")
BUILD_TIMEOUT = 240


def code_hash(folder=CODE):
    """Подпись кода сборки: sha256 по именам и содержимому всех *.py папки."""
    digest = hashlib.sha256()
    for name in sorted(os.listdir(folder)):
        if NAME_RE.fullmatch(name):
            with open(os.path.join(folder, name), "rb") as handle:
                digest.update(name.encode() + b"\0" + hashlib.sha256(handle.read()).digest())
    return digest.hexdigest()[:16]


def read_stamp(work=WORK):
    try:
        with open(os.path.join(work, STAMP_FILE), encoding="utf-8") as handle:
            return json.load(handle)
    except (OSError, ValueError):
        return {}


def hello():
    return {"code": code_hash(), "inputs": read_stamp(), "python": sys.version.split()[0]}


def install_code(stream, folder=CODE):
    """Распаковать *.py с плоскими именами; прочее в архиве — отказ целиком."""
    data = stream.read()
    with tarfile.open(fileobj=io.BytesIO(data), mode="r:gz") as tar:
        members = tar.getmembers()
        for member in members:
            if not member.isfile() or not NAME_RE.fullmatch(member.name):
                raise ValueError(f"в архиве кода лишнее: {member.name!r}")
        for member in members:
            target = os.path.join(folder, member.name)
            with open(target + ".new", "wb") as out:
                out.write(tar.extractfile(member).read())
            os.replace(target + ".new", target)
    return {"code": code_hash(folder), "files": len(members)}


def put_input(name, stream, stamp, work=WORK):
    """Выгрузка страны: gzip из stdin → work/<name>.geojsonl, атомарно."""
    sys.path.insert(0, CODE)
    import preview_build
    if name not in preview_build.INPUTS:
        raise ValueError(f"неизвестная выгрузка: {name!r}")
    os.makedirs(work, exist_ok=True)
    target = os.path.join(work, name + ".geojsonl")
    with gzip.open(stream, "rb") as src, open(target + ".new", "wb") as out:
        shutil.copyfileobj(src, out, 1 << 20)
    os.replace(target + ".new", target)
    current = read_stamp(work)
    current[name] = stamp
    with open(os.path.join(work, STAMP_FILE + ".new"), "w", encoding="utf-8") as handle:
        json.dump(current, handle)
    os.replace(os.path.join(work, STAMP_FILE + ".new"), os.path.join(work, STAMP_FILE))
    return {"name": name, "bytes": os.path.getsize(target)}


def build(job, work=WORK, runner=None):
    """Задание {tiles: [[x, y]…], items: […]} → байты tar.gz: mvt рамки, отчёт, журнал."""
    sys.path.insert(0, CODE)
    import preview_build as pb
    tiles = {(int(x), int(y)) for x, y in job["tiles"]}
    if not tiles or len(tiles) > pb.MAX_TILES:
        raise ValueError("рамка — от 1 до %d тайлов" % pb.MAX_TILES)
    root = os.path.join(work, "preview")
    os.makedirs(root, exist_ok=True)
    cuts = pb.CutCache(root)
    started = time.time()
    cut_dir, reused = cuts.get(work, tiles, pb.MARGIN_METERS, pb.WIDE_MARGIN_METERS)
    job_dir = os.path.join(root, "job-%d" % os.getpid())
    shutil.rmtree(job_dir, ignore_errors=True)
    out_dir = os.path.join(job_dir, "tiles")
    os.makedirs(out_dir)
    edits = os.path.join(job_dir, "edits.json")
    with open(edits, "w", encoding="utf-8") as handle:
        json.dump({"items": job.get("items") or []}, handle, ensure_ascii=False)
    command = pb.build_command(os.path.join(CODE, "build_roads.py"), cut_dir, edits, out_dir,
                               python=sys.executable, focus=tiles)
    command = [part for part in command if part not in ("nice", "-n", "15")]
    env = dict(os.environ, PYTHONUTF8="1", PYTHONIOENCODING="utf-8")
    done = (runner or subprocess.run)(command, cwd=job_dir, capture_output=True, timeout=BUILD_TIMEOUT, env=env)
    log = (done.stdout or b"") + (done.stderr or b"")
    if done.returncode != 0:
        tail = log.decode("utf-8", "replace").strip().splitlines()[-3:]
        raise RuntimeError("сборка на ноутбуке: " + " / ".join(tail))
    buffer = io.BytesIO()
    with tarfile.open(fileobj=buffer, mode="w:gz") as tar:
        for x, y in sorted(tiles):
            path = os.path.join(out_dir, "mvt", "15", str(x), f"{y}.mvt")
            if os.path.isfile(path):
                tar.add(path, arcname=f"mvt/15/{x}/{y}.mvt")
        report = os.path.join(out_dir, pb.REPORT_FILE)
        if os.path.isfile(report):
            tar.add(report, arcname=pb.REPORT_FILE)
        meta = json.dumps({"seconds": round(time.time() - started, 1), "cut_reused": reused}).encode()
        info = tarfile.TarInfo("remote.json")
        info.size = len(meta)
        tar.addfile(info, io.BytesIO(meta))
        info = tarfile.TarInfo("build.log")
        info.size = len(log)
        tar.addfile(info, io.BytesIO(log))
    shutil.rmtree(job_dir, ignore_errors=True)
    return buffer.getvalue()


def main(argv=None):
    # Windows пишет stderr в своей кодировке; VPS читает UTF-8.
    if hasattr(sys.stderr, "reconfigure"):
        sys.stderr.reconfigure(encoding="utf-8")
    words = (os.environ.get("SSH_ORIGINAL_COMMAND") or " ".join(argv or sys.argv[1:])).split()
    mode = words[0] if words else "hello"
    out = sys.stdout.buffer
    try:
        if mode == "hello":
            out.write(json.dumps(hello()).encode())
        elif mode == "build":
            out.write(build(json.load(sys.stdin.buffer)))
        elif mode == "install-code":
            out.write(json.dumps(install_code(sys.stdin.buffer)).encode())
        elif mode == "put-input" and len(words) == 3:
            out.write(json.dumps(put_input(words[1], sys.stdin.buffer, json.loads(words[2]))).encode())
        else:
            raise ValueError(f"неизвестный режим: {mode!r}")
    except Exception as error:  # noqa: BLE001 — ответ VPS: причина одной строкой
        sys.stderr.write(f"{error.__class__.__name__}: {error}\n")
        return 1
    out.flush()
    return 0


if __name__ == "__main__":
    sys.exit(main())
