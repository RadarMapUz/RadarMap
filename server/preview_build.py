#!/usr/bin/env python3
"""Предпросмотр квартала: принятые правки в настоящих тайлах MVT за минуту.

Модератор в конструкторе карты жмёт «Собрать этот квартал» и видит свою
правку так, как её увидит телефон, а не ждёт воскресной сборки страны.

Режима рамки у build_roads.py нет, и заводить его там незачем: из выгрузок
страны вырезается кусок вокруг рамки, и по нему идёт ТА ЖЕ команда, что в
кроне (update_roads.sh). Тогда предпросмотр не может разойтись со сборкой
по логике — разница только в объёме входа.

Запас вокруг тайлов двойной. Дома, местность и деревья — 300 м: этого
хватает, чтобы края тайлов были полными. Дороги и точки — 2500 м: полосы
угадываются голосами соседей в радиусе 1,5 км (lane_inference), а разметка
садится по точкам дальних узлов, и с запасом в 300 м пунктир и стрелки
в предпросмотре расходились со сборкой страны (замер на Ташкенте, 14.12).
"""
import gzip
import hashlib
import io
import json
import math
import os
import re
import secrets
import shutil
import subprocess
import sys
import tarfile
import threading
import time

ZOOM = 15
MAX_TILES = 9
MARGIN_METERS = 300.0
WIDE_MARGIN_METERS = 2500.0
BUILD_TIMEOUT = 240
MAX_AGE = 2 * 3600

# Только то, что рисуется в тайле. Заведения, адреса и местности — это поиск,
# в тайл они не попадают, а весят сотни мегабайт. Места (подписи махаллей)
# в тайл попадают и весят 10 МБ — без них предпросмотр был бы без подписей.
INPUTS = ("roads", "areas", "points", "trees", "houses", "places")
# Входы, которым нужен широкий запас (см. шапку). Точки весят 2 МБ, им всё равно.
WIDE_INPUTS = ("roads", "points")
FLAGS = {"roads": "--in", "areas": "--areas", "points": "--points",
         "trees": "--trees", "houses": "--houses", "places": "--places"}

METERS_PER_DEGREE = 111_320.0
ERROR_TAIL_LINES = 3
ERROR_MAX_CHARS = 500

TOKEN_RE = re.compile(r"[0-9a-f]{16}")
NUMBER_RE = re.compile(r"[0-9]{1,7}")
# Массив координат: только скобки, запятые и числа. Жадный класс упирается в
# «}» конца геометрии — свойства (сотни байт имён) json-разбором не трогаем.
COORDS_RE = re.compile(rb'"coordinates"\s*:\s*(\[[\[\]0-9eE+\-.,\s]*\])')

ACTIVE_STATES = ("queued", "cutting", "building")
# Вырезка входов дороже всей сборки рамки (страна читается целиком), а правят
# обычно подряд в одном районе. Режем с запасом и держим: следующая правка в
# пределах запаса берёт готовое.
CUT_SLACK_METERS = 600.0
CUT_MAX_AGE = 2 * 3600
CUT_KEEP = 3
CUTS_DIR = "cuts"
REPORT_FILE = "edits_report.json"
# Правки поиска в тайл не попадают, и предпросмотр их не проверяет: заведений и
# адресов во вырезанных входах нет, и «не найдено» было бы неправдой про правку.
SEARCH_ONLY_KINDS = frozenset({"venue", "address", "street_alias"})


def _edit_points(edit):
    """Точки геометрии правки (lon, lat): одна у точечной, все вершины у линии."""
    geom = edit.get("geom") or []
    if len(geom) >= 2 and not isinstance(geom[0], (list, tuple)):
        geom = [geom]
    points = []
    for pair in geom:
        try:
            points.append((float(pair[0]), float(pair[1])))
        except (TypeError, ValueError, IndexError):
            continue
    return points


def edits_in_box(edits, box):
    """Правки, у которых хоть одна точка внутри рамки (south, west, north, east)."""
    south, west, north, east = box
    return [edit for edit in edits
            if any(south <= lat <= north and west <= lon <= east
                   for lon, lat in _edit_points(edit))]


def box_report(out_dir, edits, box):
    """Отчёт сборки по правкам рамки: [{id, version, applied, reason}].

    Сборка куска получает ВСЕ принятые правки, а дороги только вырезанного
    куска, поэтому правка за рамкой в отчёте сборки «не легла» — это неправда
    про неё. Здесь остаются только правки, лежащие в рамке предпросмотра.
    """
    try:
        with open(os.path.join(out_dir, REPORT_FILE), encoding="utf-8") as handle:
            rows = json.load(handle)
    except (OSError, ValueError):
        return []
    if not isinstance(rows, list):
        return []
    inside = {edit.get("id") for edit in edits_in_box(edits, box)
              if edit.get("kind") not in SEARCH_ONLY_KINDS}
    return [row for row in rows if isinstance(row, dict) and row.get("id") in inside]


class PreviewBusy(RuntimeError):
    """Второе задание при живом первом."""


# --- Тайлы и рамки ----------------------------------------------------------

def _tile_x(lon, zoom):
    return (lon + 180.0) / 360.0 * (1 << zoom)


def _tile_y(lat, zoom):
    # Та же формула, что у mvt.project: тайл предпросмотра обязан совпасть с
    # тайлом, который пишет сборка.
    sin = math.sin(math.radians(lat))
    sin = min(max(sin, -0.9999), 0.9999)
    return (0.5 - math.log((1 + sin) / (1 - sin)) / (4 * math.pi)) * (1 << zoom)


def _tile_lat(y, zoom):
    n = math.pi - 2.0 * math.pi * y / (1 << zoom)
    return math.degrees(math.atan(math.sinh(n)))


def tile_bounds(x, y, zoom=ZOOM):
    """Тайл XYZ → (south, west, north, east) в градусах."""
    scale = 1 << zoom
    west = x / scale * 360.0 - 180.0
    east = (x + 1) / scale * 360.0 - 180.0
    return (_tile_lat(y + 1, zoom), west, _tile_lat(y, zoom), east)


def _check_box(south, west, north, east):
    values = []
    for value in (south, west, north, east):
        if isinstance(value, bool):
            raise ValueError("рамка задана не числами")
        try:
            number = float(value)
        except (TypeError, ValueError):
            raise ValueError("рамка задана не числами")
        if not math.isfinite(number):
            raise ValueError("рамка задана не числами")
        values.append(number)
    south, west, north, east = values
    if not (-85.0 <= south < north <= 85.0) or not (-180.0 <= west < east <= 180.0):
        raise ValueError("рамка перевёрнута или вне карты")
    return south, west, north, east


def tiles_for_box(south, west, north, east, zoom=ZOOM):
    """Рамка → множество (x, y) тайлов зума, которые её покрывают (XYZ, y вниз)."""
    south, west, north, east = _check_box(south, west, north, east)
    scale = 1 << zoom
    low_x = int(math.floor(_tile_x(west, zoom)))
    # Край рамки ровно на границе тайла не тянет за собой соседний тайл.
    high_x = max(low_x, int(math.ceil(_tile_x(east, zoom))) - 1)
    low_y = int(math.floor(_tile_y(north, zoom)))
    high_y = max(low_y, int(math.ceil(_tile_y(south, zoom))) - 1)
    low_x, high_x = max(0, low_x), min(scale - 1, high_x)
    low_y, high_y = max(0, low_y), min(scale - 1, high_y)
    count = (high_x - low_x + 1) * (high_y - low_y + 1)
    if count > MAX_TILES:
        raise ValueError(f"слишком большой кусок — приблизьте карту "
                         f"({count} тайлов, можно не больше {MAX_TILES})")
    return {(x, y) for x in range(low_x, high_x + 1) for y in range(low_y, high_y + 1)}


def box_with_margin(tiles, margin_meters=MARGIN_METERS, zoom=ZOOM):
    """Тайлы → объемлющая рамка (south, west, north, east) с запасом в метрах."""
    if not tiles:
        raise ValueError("нет тайлов")
    bounds = [tile_bounds(x, y, zoom) for x, y in tiles]
    south = min(b[0] for b in bounds)
    west = min(b[1] for b in bounds)
    north = max(b[2] for b in bounds)
    east = max(b[3] for b in bounds)
    dlat = margin_meters / METERS_PER_DEGREE
    # Градус долготы короче у края, ближнего к полюсу, — берём больший запас.
    widest = max(abs(south), abs(north))
    dlon = margin_meters / (METERS_PER_DEGREE * max(math.cos(math.radians(widest)), 0.01))
    return (south - dlat, west - dlon, north + dlat, east + dlon)


# --- Вырезка входов ---------------------------------------------------------

def _walk(coords, lons, lats):
    if (isinstance(coords, list) and len(coords) >= 2
            and all(isinstance(v, (int, float)) for v in coords[:2])):
        lons.append(float(coords[0]))
        lats.append(float(coords[1]))
        return
    if isinstance(coords, list):
        for part in coords:
            _walk(part, lons, lats)


def _slow_extent(line):
    try:
        feature = json.loads(line.lstrip(b"\x1e").strip())
    except ValueError:
        return None
    if not isinstance(feature, dict):
        return None
    geometry = feature.get("geometry") or {}
    lons, lats = [], []
    _walk(geometry.get("coordinates"), lons, lats)
    if not lons:
        return None
    return min(lats), min(lons), max(lats), max(lons)


def feature_extent(line):
    """Строка geojsonl (байты) → (south, west, north, east) геометрии или None.

    Быстрый путь — числа из массива координат без разбора свойств: дома это
    475 МБ, и полный json.loads каждой строки съел бы весь бюджет минуты.
    """
    match = COORDS_RE.search(line)
    if match:
        flat = (match.group(1).replace(b"[", b" ").replace(b"]", b" ")
                .replace(b",", b" ").split())
        if flat and len(flat) % 2 == 0:
            try:
                lons = [float(v) for v in flat[0::2]]
                lats = [float(v) for v in flat[1::2]]
            except ValueError:
                lons = None
            if lons:
                return min(lats), min(lons), max(lats), max(lons)
    # Нечётное число чисел (высота в координатах) или чужой порядок ключей.
    return _slow_extent(line)


def _overlaps(extent, box):
    south, west, north, east = extent
    b_south, b_west, b_north, b_east = box
    return south <= b_north and north >= b_south and west <= b_east and east >= b_west


def cut_file(source, target, box):
    """Потоком переписать фичи, чья геометрия задевает рамку. → (прочитано, оставлено).

    По пересечению охватов, а не по вершинам: длинный отрезок дороги или
    парк, накрывший рамку целиком, может не иметь в ней ни одной вершины.
    Лишняя дорога на краю стоит миллисекунд, потерянный парк — ложной картинки.
    """
    read = kept = 0
    with open(source, "rb") as src, open(target, "wb") as out:
        for line in src:
            if not line.strip(b"\x1e \t\r\n"):
                continue
            read += 1
            extent = feature_extent(line)
            if extent is None or not _overlaps(extent, box):
                continue
            out.write(line if line.endswith(b"\n") else line + b"\n")
            kept += 1
    return read, kept


def cut_inputs(work_dir, out_dir, box_with_margin, wide_box=None):
    """Вырезать из выгрузок страны кусок вокруг рамки.

    `wide_box` — рамка для дорог и точек (WIDE_INPUTS); None — та же, что у
    остальных. → {имя: (прочитано, оставлено)} только для найденных файлов;
    отсутствующий вход пропускается, как и в самой сборке.
    """
    os.makedirs(out_dir, exist_ok=True)
    result = {}
    for name in INPUTS:
        source = os.path.join(work_dir, name + ".geojsonl")
        if not os.path.isfile(source):
            continue
        box = wide_box if (wide_box is not None and name in WIDE_INPUTS) else box_with_margin
        result[name] = cut_file(source, os.path.join(out_dir, name + ".geojsonl"), box)
    return result


def build_command(build_roads_py, cut_dir, edits_path, out_dir, python=None, wrap=None,
                  focus=None):
    """Аргументы сборки куска: флаги крона, но только вырезанные входы.

    wrap — приставка запуска. На сервере панель живёт в юните с потолком
    памяти 256 МБ, а сборка куска берёт до 250 МБ: запущенная прямо из
    панели, она уронила бы панель вместе с собой. Поэтому там сборка уходит
    в собственный scope systemd со своим потолком (см. admin.preview_jobs)."""
    command = list(wrap or []) + ["nice", "-n", "15", python or sys.executable, build_roads_py]
    for name in INPUTS:
        path = os.path.join(cut_dir, name + ".geojsonl")
        if name == "roads" or os.path.isfile(path):
            command += [FLAGS[name], path]
    if edits_path:
        command += ["--edits", edits_path]
    command += ["--mvt", "--tiles", out_dir]
    if focus:
        # Сборка считает только окрестность рамки и пишет только её тайлы —
        # те же байты, что у полной сборки куска (test_build_roads, FocusTests).
        command += ["--focus-tiles", ",".join(f"{x}:{y}" for x, y in sorted(focus))]
    return command


def _contains(outer, inner):
    return (outer[0] <= inner[0] and outer[1] <= inner[1]
            and outer[2] >= inner[2] and outer[3] >= inner[3])


def inputs_stamp(work_dir):
    """Подпись выгрузок страны: при новой выгрузке старые вырезки негодны."""
    stamp = {}
    for name in INPUTS:
        path = os.path.join(work_dir, name + ".geojsonl")
        try:
            info = os.stat(path)
        except OSError:
            continue
        stamp[name] = [int(info.st_mtime), info.st_size]
    return stamp


class CutCache:
    """Вырезки входов с запасом: {каталог: рамки и подпись выгрузок}."""

    def __init__(self, root, clock=time.time, slack_meters=CUT_SLACK_METERS,
                 max_age=CUT_MAX_AGE, keep=CUT_KEEP, cutter=None):
        self.root = os.path.join(root, CUTS_DIR)
        self._clock = clock
        self._slack = slack_meters
        self._max_age = max_age
        self._keep = keep
        self._cutter = cutter or cut_inputs

    def _entries(self):
        out = []
        if not os.path.isdir(self.root):
            return out
        for name in os.listdir(self.root):
            if not TOKEN_RE.fullmatch(name):
                continue
            meta_path = os.path.join(self.root, name, "meta.json")
            try:
                with open(meta_path, encoding="utf-8") as handle:
                    meta = json.load(handle)
            except (OSError, ValueError):
                shutil.rmtree(os.path.join(self.root, name), ignore_errors=True)
                continue
            out.append((name, meta))
        return out

    def get(self, work_dir, tiles, margin, wide_margin):
        """Каталог вырезки, покрывающей рамку тайлов → (путь, взята_готовой)."""
        narrow = box_with_margin(tiles, margin)
        wide = box_with_margin(tiles, wide_margin)
        stamp = inputs_stamp(work_dir)
        now = self._clock()
        for name, meta in self._entries():
            fresh = now - meta.get("made", 0) <= self._max_age
            if (fresh and meta.get("stamp") == stamp
                    and _contains(meta["narrow"], narrow) and _contains(meta["wide"], wide)):
                return os.path.join(self.root, name), True
        name = secrets.token_hex(8)
        path = os.path.join(self.root, name)
        narrow_cut = box_with_margin(tiles, margin + self._slack)
        wide_cut = box_with_margin(tiles, wide_margin + self._slack)
        counts = self._cutter(work_dir, path, narrow_cut, wide_cut)
        with open(os.path.join(path, "meta.json"), "w", encoding="utf-8") as handle:
            json.dump({"narrow": list(narrow_cut), "wide": list(wide_cut), "stamp": stamp,
                       "made": now, "inputs": sorted(counts)}, handle)
        self.prune(keep_name=name)
        return path, False

    def prune(self, keep_name=None):
        """Старые и лишние вырезки — вон; свежая остаётся всегда."""
        now = self._clock()
        entries = sorted(self._entries(), key=lambda item: -item[1].get("made", 0))
        kept = 0
        for name, meta in entries:
            stale = now - meta.get("made", 0) > self._max_age
            if name != keep_name and (stale or kept >= self._keep):
                shutil.rmtree(os.path.join(self.root, name), ignore_errors=True)
                continue
            kept += 1


# --- Запуск -----------------------------------------------------------------

def run_command(command, cwd, timeout):
    """Запуск сборки → (код или None при таймауте, stdout, stderr)."""
    try:
        done = subprocess.run(command, cwd=cwd, stdout=subprocess.PIPE,
                              stderr=subprocess.PIPE, timeout=timeout)
    except subprocess.TimeoutExpired as error:
        return None, _text(error.stdout), _text(error.stderr)
    return done.returncode, _text(done.stdout), _text(done.stderr)


def _text(data):
    if data is None:
        return ""
    if isinstance(data, bytes):
        return data.decode("utf-8", "replace")
    return data


def human_error(code, stderr, timeout=BUILD_TIMEOUT):
    """Ошибка сборки → строка для модератора, без трассировок."""
    if code is None:
        return f"сборка не уложилась в {timeout} с — возьмите кусок поменьше"
    lines = [line.strip() for line in (stderr or "").splitlines() if line.strip()]
    if any(line.startswith("Traceback") for line in lines):
        # От трассировки человеку полезна только последняя строка — что упало.
        lines = lines[-1:]
    else:
        lines = lines[-ERROR_TAIL_LINES:]
    text = " / ".join(lines)
    if not text:
        text = f"сборка завершилась с кодом {code}"
    if len(text) > ERROR_MAX_CHARS:
        text = "…" + text[-ERROR_MAX_CHARS:]
    return text


def _number(value):
    if isinstance(value, bool):
        return None
    if isinstance(value, int):
        return value if value >= 0 else None
    if isinstance(value, str) and NUMBER_RE.fullmatch(value):
        return int(value)
    return None


# --- Сборщик на ноутбуке ------------------------------------------------------
#
# Домашний ноутбук владельца (WireGuard 10.20.0.3) собирает участок втрое
# быстрее VPS. Панель сначала отдаёт задание ему (preview_remote.py по SSH с
# ключом, ограниченным этой одной командой), а если он выключен, спит, не
# ответил вовремя или у него другая версия кода/выгрузок — собирает у себя.
REMOTE_CONNECT_SECONDS = 3
REMOTE_HELLO_SECONDS = 8
REMOTE_BUILD_SECONDS = 120
REMOTE_HELLO_TTL = 60


def code_signature(folder):
    """Та же подпись, что preview_remote.code_hash: *.py папки сборки."""
    digest = hashlib.sha256()
    for name in sorted(os.listdir(folder)):
        if re.fullmatch(r"[a-z_][a-z0-9_]*\.py", name):
            with open(os.path.join(folder, name), "rb") as handle:
                digest.update(name.encode() + b"\0" + hashlib.sha256(handle.read()).digest())
    return digest.hexdigest()[:16]


class RemoteBuilder:
    """Обёртка над `ssh … preview_remote.py`: hello, build, install-code, put-input.

    `command` — приставка запуска (`ssh -o … builder`); режим идёт аргументом,
    на ноутбуке его прочтёт forced command из SSH_ORIGINAL_COMMAND."""

    def __init__(self, command, run=subprocess.run, clock=time.time):
        self.command = list(command)
        self._run = run
        self._clock = clock
        self._hello = None
        self._hello_at = 0.0
        self.syncing = False
        self.last_error = None

    def call(self, words, data=b"", timeout=REMOTE_BUILD_SECONDS):
        done = self._run(self.command + list(words), input=data, capture_output=True, timeout=timeout)
        if done.returncode != 0:
            raise RuntimeError((done.stderr or b"").decode("utf-8", "replace").strip()[-300:] or
                               f"код {done.returncode}")
        return done.stdout

    def hello(self, force=False):
        if not force and self._hello is not None and self._clock() - self._hello_at < REMOTE_HELLO_TTL:
            return self._hello
        try:
            self._hello = json.loads(self.call(["hello"], timeout=REMOTE_HELLO_SECONDS) or b"{}")
        except (OSError, RuntimeError, ValueError, subprocess.TimeoutExpired) as error:
            self.last_error = f"ноутбук не ответил: {error}"
            self._hello = None
        self._hello_at = self._clock()
        return self._hello

    def ready_for(self, work_dir, code_dir):
        """Можно ли собирать на ноутбуке: он отвечает, код и выгрузки — как у нас."""
        info = self.hello()
        if not info:
            return False
        if info.get("code") != code_signature(code_dir):
            return False
        stamp = inputs_stamp(work_dir)
        return all(info.get("inputs", {}).get(name) == value for name, value in stamp.items())

    def build(self, tiles, items, out_dir):
        """Собрать на ноутбуке и распаковать в out_dir → {seconds, cut_reused}."""
        job = json.dumps({"tiles": sorted([x, y] for x, y in tiles), "items": items},
                         ensure_ascii=False).encode()
        blob = self.call(["build"], job, timeout=REMOTE_BUILD_SECONDS)
        meta = {}
        with tarfile.open(fileobj=io.BytesIO(blob), mode="r:gz") as tar:
            for member in tar.getmembers():
                name = member.name
                if not member.isfile() or name.startswith(("/", "\\")) or ".." in name.split("/"):
                    raise RuntimeError(f"в ответе ноутбука лишнее: {name!r}")
                data = tar.extractfile(member).read()
                if name == "remote.json":
                    meta = json.loads(data or b"{}")
                    continue
                target = os.path.join(out_dir, *name.split("/"))
                os.makedirs(os.path.dirname(target), exist_ok=True)
                with open(target, "wb") as handle:
                    handle.write(data)
        return meta

    def sync(self, work_dir, code_dir):
        """Довезти до ноутбука код и выгрузки, которые у него другие. → что довезли."""
        info = self.hello(force=True)
        if not info:
            return []
        done = []
        if info.get("code") != code_signature(code_dir):
            buffer = io.BytesIO()
            # dereference: на стенде и в установках кода .py бывают ссылками.
            with tarfile.open(fileobj=buffer, mode="w:gz", dereference=True) as tar:
                for name in sorted(os.listdir(code_dir)):
                    if re.fullmatch(r"[a-z_][a-z0-9_]*\.py", name):
                        tar.add(os.path.join(code_dir, name), arcname=name)
            self.call(["install-code"], buffer.getvalue(), timeout=120)
            done.append("код")
        remote = info.get("inputs") or {}
        for name, value in inputs_stamp(work_dir).items():
            if remote.get(name) == value:
                continue
            path = os.path.join(work_dir, name + ".geojsonl")
            pipe = io.BytesIO()
            with open(path, "rb") as src, gzip.GzipFile(fileobj=pipe, mode="wb", compresslevel=4) as gz:
                shutil.copyfileobj(src, gz, 1 << 20)
            stamp = json.dumps(value, separators=(",", ":"))
            self.call(["put-input", name, stamp], pipe.getvalue(), timeout=3600)
            done.append(name)
        self.hello(force=True)
        return done


class PreviewJobs:
    """Задания предпросмотра в памяти процесса панели, по одному за раз.

    Одно за раз — не из вежливости: сборка куска живёт на той же машине, что
    API и панель, и две параллельные сборки — это две очереди к одной памяти.
    """

    def __init__(self, root, clock=time.time, runner=run_command,
                 timeout=BUILD_TIMEOUT, margin_meters=MARGIN_METERS,
                 wide_margin_meters=WIDE_MARGIN_METERS, python=None, wrap=None, remote=None):
        self.root = root
        self._wrap = wrap
        self._clock = clock
        self._runner = runner
        self._timeout = timeout
        self._margin = margin_meters
        self._wide_margin = wide_margin_meters
        self._python = python
        self._lock = threading.Lock()
        self._jobs = {}
        self._threads = {}
        self.cuts = CutCache(root, clock=clock)
        self.remote = remote

    # Путь задания — только из проверенного токена.
    def _job_dir(self, token):
        return os.path.join(self.root, token)

    def start(self, box, edits_path, work_dir, build_roads_py):
        """Поставить сборку рамки (south, west, north, east) → токен.

        `edits_path` — путь к файлу правок ({"items": [...]}) или сам список
        правок; None — собрать без правок.
        """
        tiles = tiles_for_box(*box)
        with self._lock:
            if any(job["state"] in ACTIVE_STATES for job in self._jobs.values()):
                raise PreviewBusy("уже собирается, подождите")
            token = secrets.token_hex(8)
            self._jobs[token] = {
                "state": "queued", "error": None, "started": self._clock(),
                "finished": None, "tiles": [], "report": [],
            }
        self.cleanup()
        try:
            os.makedirs(self._job_dir(token), exist_ok=True)
        except OSError as error:
            # Иначе задание навсегда осталось бы «в очереди» и заперло бы следующие.
            self._fail(token, f"предпросмотр не собрался: {error}")
            raise
        thread = threading.Thread(
            target=self._run, args=(token, tiles, edits_path, work_dir, build_roads_py),
            name=f"preview-{token}", daemon=True)
        self._threads[token] = thread
        thread.start()
        return token

    def join(self, token, timeout=None):
        """Дождаться задания (для тестов и командной строки)."""
        thread = self._threads.get(token)
        if thread is not None:
            thread.join(timeout)

    def _set(self, token, **fields):
        with self._lock:
            self._jobs[token].update(fields)

    def _fail(self, token, text):
        self._set(token, state="failed", error=text, finished=self._clock())

    def _run(self, token, tiles, edits_path, work_dir, build_roads_py):
        job_dir = self._job_dir(token)
        out_dir = os.path.join(job_dir, "tiles")
        try:
            os.makedirs(out_dir, exist_ok=True)
            if isinstance(edits_path, (list, tuple)):
                edits_file = os.path.join(job_dir, "edits.json")
                with open(edits_file, "w", encoding="utf-8") as handle:
                    json.dump({"items": list(edits_path)}, handle, ensure_ascii=False)
                items = list(edits_path)
            else:
                edits_file = edits_path
                items = []
                if edits_path and os.path.isfile(edits_path):
                    try:
                        with open(edits_path, encoding="utf-8") as handle:
                            items = json.load(handle).get("items") or []
                    except (OSError, ValueError):
                        items = []
            if self._try_remote(token, tiles, items, out_dir, work_dir, build_roads_py):
                return
            self._set(token, state="cutting")
            cut_dir, reused = self.cuts.get(work_dir, tiles, self._margin, self._wide_margin)
            if not os.path.isfile(os.path.join(cut_dir, "roads.geojsonl")):
                self._fail(token, "нет выгрузки дорог (roads.geojsonl) в рабочем каталоге")
                return
            self._set(token, state="building", cut_reused=reused)
            command = build_command(build_roads_py, cut_dir, edits_file, out_dir,
                                    python=self._python, wrap=self._wrap, focus=tiles)
            code, stdout, stderr = self._runner(command, job_dir, self._timeout)
            with open(os.path.join(job_dir, "build.log"), "w", encoding="utf-8") as log:
                log.write(stdout or "")
                log.write(stderr or "")
            if code != 0:
                self._fail(token, human_error(code, stderr, self._timeout))
                return
            written = [[ZOOM, x, y] for x, y in sorted(tiles)
                       if os.path.isfile(self._mvt_path(token, x, y))]
            report = box_report(out_dir, items, box_with_margin(tiles, self._margin))
            self._set(token, state="ready", tiles=written, report=report, finished=self._clock())
        except Exception as error:  # noqa: BLE001 — задание обязано закончиться статусом
            self._fail(token, f"предпросмотр не собрался: {error}")

    def _try_remote(self, token, tiles, items, out_dir, work_dir, build_roads_py):
        """Собрать на ноутбуке; True — готово. Любой сбой — False, и сборка
        идёт здесь же: ноутбук ускоряет, но не нужен для работы."""
        remote = self.remote
        if remote is None or remote.syncing:
            return False
        code_dir = os.path.dirname(os.path.abspath(build_roads_py))
        try:
            if not remote.ready_for(work_dir, code_dir):
                self._sync_later(work_dir, code_dir)
                return False
            self._set(token, state="building", where="ноутбук")
            meta = remote.build(tiles, items, out_dir)
        except Exception as error:  # noqa: BLE001 — запасной путь на VPS
            remote.last_error = str(error)
            remote._hello = None
            self._set(token, where="VPS")
            return False
        written = [[ZOOM, x, y] for x, y in sorted(tiles) if os.path.isfile(self._mvt_path(token, x, y))]
        report = box_report(out_dir, items, box_with_margin(tiles, self._margin))
        self._set(token, state="ready", tiles=written, report=report, finished=self._clock(),
                  cut_reused=bool(meta.get("cut_reused")), where="ноутбук")
        return True

    def _sync_later(self, work_dir, code_dir):
        """Довезти код и выгрузки в фоне, по одной синхронизации за раз."""
        remote = self.remote
        if remote is None or remote.syncing or remote.hello() is None:
            return

        def go():
            try:
                remote.sync(work_dir, code_dir)
            except Exception as error:  # noqa: BLE001 — останемся на сборке VPS
                remote.last_error = f"не довёз на ноутбук: {error}"
            finally:
                remote.syncing = False

        remote.syncing = True
        threading.Thread(target=go, name="preview-remote-sync", daemon=True).start()

    def _mvt_path(self, token, x, y):
        return os.path.join(self._job_dir(token), "tiles", "mvt", str(ZOOM), str(x), f"{y}.mvt")

    def status(self, token):
        """Токен → {state, error, started, finished, tiles, report} или None.

        report — исход каждой правки рамки: [{id, version, applied, reason}]."""
        if not isinstance(token, str) or not TOKEN_RE.fullmatch(token):
            return None
        with self._lock:
            job = self._jobs.get(token)
            if job is None:
                return None
            return {"state": job["state"], "error": job["error"],
                    "started": job["started"], "finished": job["finished"],
                    "tiles": [list(t) for t in job["tiles"]],
                    "cut_reused": bool(job.get("cut_reused")),
                    "where": job.get("where") or "VPS",
                    "report": [dict(row) for row in job.get("report") or []]}

    def tile_path(self, token, z, x, y):
        """Путь к .mvt, если тайл из рамки готового задания и файл на месте."""
        if not isinstance(token, str) or not TOKEN_RE.fullmatch(token):
            return None
        z, x, y = _number(z), _number(x), _number(y)
        if z != ZOOM or x is None or y is None:
            return None
        with self._lock:
            job = self._jobs.get(token)
            if job is None or job["state"] != "ready" or [ZOOM, x, y] not in job["tiles"]:
                return None
        path = os.path.realpath(self._mvt_path(token, x, y))
        root = os.path.realpath(self.root)
        if not path.startswith(root + os.sep) or not os.path.isfile(path):
            return None
        return path

    def cleanup(self, max_age=MAX_AGE):
        """Удалить задания старше max_age (по окончанию, иначе по началу). → сколько."""
        now = self._clock()
        removed = 0
        with self._lock:
            stale = []
            for token, job in self._jobs.items():
                if job["state"] in ACTIVE_STATES:
                    continue
                if now - (job["finished"] or job["started"]) > max_age:
                    stale.append(token)
            for token in stale:
                del self._jobs[token]
                self._threads.pop(token, None)
            known = set(self._jobs)
        for token in stale:
            shutil.rmtree(self._job_dir(token), ignore_errors=True)
            removed += 1
        # Каталоги прошлого запуска панели: в памяти их уже нет, судим по mtime.
        if os.path.isdir(self.root):
            for name in os.listdir(self.root):
                if not TOKEN_RE.fullmatch(name) or name in known or name in stale:
                    continue
                path = self._job_dir(name)
                try:
                    age = now - os.path.getmtime(path)
                except OSError:
                    continue
                if age > max_age:
                    shutil.rmtree(path, ignore_errors=True)
                    removed += 1
        return removed
