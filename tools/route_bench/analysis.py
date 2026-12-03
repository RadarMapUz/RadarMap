"""Чистая логика эталона: время поездки, прореживание, совпадение пути, шум, прибытие,
критерий Вальда. Без сети и файлов — всё проверяется на синтетике."""
import math

from geo import PolyIndex, Plane, angle_diff, bearing, haversine, resample

STOP_V = 1.0         # м/с: ниже — машина стоит
MOVE_V = 2.0         # м/с: выше — точно едет (начало и конец движения)
LONG_STOP_S = 300    # стоянка дольше — дела по пути, не дорога
TZ_SHIFT = 5 * 3600  # Ташкент, UTC+5


def local_hour(t):
    return int(((t + TZ_SHIFT) % 86400) // 3600)


def day_part(t):
    h = local_hour(t)
    if 6 <= h < 11:
        return 'утро'
    if 11 <= h < 17:
        return 'день'
    if 17 <= h < 22:
        return 'вечер'
    return 'ночь'


def speeds(points):
    """Скорость точки: из файла, а если её нет — по соседям."""
    out = []
    for i, p in enumerate(points):
        if p[3] is not None:
            out.append(p[3])
            continue
        a, b = points[max(0, i - 1)], points[min(len(points) - 1, i + 1)]
        dt = b[0] - a[0]
        out.append(haversine(a[1], a[2], b[1], b[2]) / dt if dt > 0 else 0.0)
    return out


def stop_intervals(points, v=None, i0=0, i1=None):
    """Стоянки: [(i_начала, i_конца, длительность_с)] — подряд точки с v < STOP_V."""
    v = v or speeds(points)
    i1 = len(points) - 1 if i1 is None else i1
    out, s = [], None
    for i in range(i0, i1 + 1):
        if v[i] < STOP_V:
            if s is None:
                s = i
        elif s is not None:
            out.append((s, i, points[i][0] - points[s][0]))
            s = None
    if s is not None:
        out.append((s, i1, points[i1][0] - points[s][0]))
    return out


def trip_core(points):
    """Границы движения и времена. None, если машина так и не поехала."""
    v = speeds(points)
    moving = [i for i, x in enumerate(v) if x >= MOVE_V]
    if not moving:
        return None
    i0, i1 = moving[0], moving[-1]
    length = sum(haversine(points[i][1], points[i][2], points[i + 1][1], points[i + 1][2])
                 for i in range(i0, i1))
    t_full = points[i1][0] - points[i0][0]
    t_move = sum(points[i + 1][0] - points[i][0] for i in range(i0, i1)
                 if (v[i] + v[i + 1]) / 2 >= STOP_V)
    long_stops = [s for s in stop_intervals(points, v, i0, i1) if s[2] >= LONG_STOP_S]
    t_drive = t_full - sum(s[2] for s in long_stops)
    return {'i0': i0, 'i1': i1, 'length_m': length, 't_full': t_full, 't_drive': t_drive,
            't_move': t_move, 'long_stops': len(long_stops),
            'part': day_part(points[i0][0]), 'hour': local_hour(points[i0][0])}


def thin(points, i0, i1, step=5.0, still_step=30.0, still_m=5.0):
    """Точка на ~step секунд; стоя (сдвиг меньше still_m) — одна на still_step."""
    out = [points[i0]]
    for i in range(i0 + 1, i1 + 1):
        p, q = points[i], out[-1]
        dt = p[0] - q[0]
        if dt < step:
            continue
        if haversine(q[1], q[2], p[1], p[2]) < still_m and dt < still_step and i != i1:
            continue
        out.append(p)
    if out[-1] is not points[i1] and points[i1][0] > out[-1][0]:
        out.append(points[i1])
    return out


def chunks(seq, n=100):
    """Куски по n с одной общей точкой на стыке."""
    if len(seq) <= n:
        return [seq]
    out, i = [], 0
    while i < len(seq) - 1:
        out.append(seq[i:i + n])
        i += n - 1
    return out


def quantile(xs, q):
    if not xs:
        return None
    s = sorted(xs)
    pos = (len(s) - 1) * q
    lo = int(math.floor(pos))
    hi = min(lo + 1, len(s) - 1)
    return s[lo] + (s[hi] - s[lo]) * (pos - lo)


def histogram(xs, edges):
    """Счётчики по [edges[k], edges[k+1]) и последний — всё, что ≥ edges[-1]."""
    out = [0] * len(edges)
    for x in xs:
        k = len(edges) - 1
        for j in range(len(edges) - 1):
            if x < edges[j + 1]:
                k = j
                break
        out[k] += 1
    return out


# --- совпадение пути ---

def coverage(route_coords, driven_polylines, buffer=25.0, step=10.0):
    """Отсчёты маршрута через step м: [(путь_м, индекс_отрезка, совпал)]."""
    if not route_coords or not driven_polylines:
        return []
    lat0, lon0 = route_coords[0]
    plane = Plane(lat0, lon0)
    idx = [PolyIndex(plane, pl) for pl in driven_polylines if len(pl) >= 2]
    out = []
    for lat, lon, s, seg in resample(route_coords, step):
        hit = any(ix.nearest(lat, lon, buffer) is not None for ix in idx)
        out.append((s, seg, hit))
    return out


def share(samples, trim_m=0.0):
    if not samples:
        return None
    total = samples[-1][0]
    sel = [x for x in samples if trim_m <= x[0] <= total - trim_m]
    if not sel:
        return None
    return sum(1 for x in sel if x[2]) / len(sel)


def divergences(samples, trim_m=500.0, min_run_m=100.0):
    """Отрезки маршрута вне буфера проеханного длиной ≥ min_run_m, без концов trim_m:
    [(путь_начала, путь_конца, отрезок_начала, отрезок_конца)]."""
    if not samples:
        return []
    total = samples[-1][0]
    out, run = [], None
    for s, seg, hit in samples:
        inside = trim_m <= s <= total - trim_m
        if inside and not hit:
            if run is None:
                run = [s, s, seg, seg]
            run[1], run[3] = s, seg
        else:
            if run is not None and run[1] - run[0] >= min_run_m:
                out.append(tuple(run))
            run = None
    if run is not None and run[1] - run[0] >= min_run_m:
        out.append(tuple(run))
    return out


# --- шум GPS ---

SPEED_BUCKETS = ((0, 10), (10, 30), (30, 60), (60, 1000))


def bucket_name(kmh):
    for lo, hi in SPEED_BUCKETS:
        if lo <= kmh < hi:
            return f'{lo}-{hi}' if hi < 1000 else f'{lo}+'
    return f'{SPEED_BUCKETS[-1][0]}+'


def noise_samples(points, polyline, radius=150.0):
    """Сырые точки против сопоставленной линии: [(км/ч, боковое со знаком м, ошибка курса или None)].
    Знак: + справа от направления линии. Курс — по соседним точкам (в файле курса нет),
    только когда между ними ≥ 5 м и скорость ≥ 2 м/с."""
    if len(polyline) < 2:
        return [], 0
    plane = Plane(*polyline[0])
    ix = PolyIndex(plane, polyline)
    v = speeds(points)
    out, far = [], 0
    for i, p in enumerate(points):
        hit = ix.nearest(p[1], p[2], radius)
        if hit is None:
            far += 1
            continue
        d, sign, seg, _ = hit
        cerr = None
        if 0 < i < len(points) - 1 and v[i] >= 2.0:
            a, b = points[i - 1], points[i + 1]
            if haversine(a[1], a[2], b[1], b[2]) >= 5.0:
                cerr = angle_diff(bearing(a[1], a[2], b[1], b[2]), ix.seg_bearing(seg))
        out.append((v[i] * 3.6, d * sign, cerr))
    return out, far


# --- прибытие ---

def arrival(points, near_m=400.0, stop_s=(90, 180)):
    """Как кончается поездка: стоянка в хвосте, расстояние от последнего движения
    до последней точки и стоянки ≥ stop_s в пределах near_m от конечной ДО конца."""
    v = speeds(points)
    moving = [i for i, x in enumerate(v) if x >= MOVE_V]
    if not moving:
        return None
    j = moving[-1]
    last = points[-1]
    res = {'tail_s': last[0] - points[j][0],
           'tail_m': haversine(points[j][1], points[j][2], last[1], last[2])}
    near = {s: [] for s in stop_s}
    for a, b, dur in stop_intervals(points, v, 0, j):
        if b >= j:
            continue
        d = haversine(points[a][1], points[a][2], last[1], last[2])
        if d > near_m:
            continue
        rest = sum(haversine(points[k][1], points[k][2], points[k + 1][1], points[k + 1][2])
                   for k in range(b, len(points) - 1))
        for s in stop_s:
            if dur >= s:
                near[s].append({'dur': dur, 'dist_m': d, 'path_left_m': rest})
    res['near_stops'] = near
    return res


# --- критерий Вальда ---

def wald_bounds(alpha, beta):
    """(A, B): решение «другая дорога» при Λ ≥ A, «на линии» при Λ ≤ B."""
    return math.log((1 - beta) / alpha), math.log(beta / (1 - alpha))


def llr_shift(d, sigma, shift, clip):
    """Логарифм отношения N(shift, σ) к N(0, σ) по |d|, обрезанный по модулю clip."""
    x = abs(d)
    v = (x * shift - shift * shift / 2) / (sigma * sigma)
    return max(-clip, min(clip, v))


def expected_n(mu0, mu1, alpha, beta):
    """Средние числа фиксов до решения по Вальду при H0 и H1 (μ — средний вклад фикса)."""
    A, B = wald_bounds(alpha, beta)
    n0 = ((1 - alpha) * B + alpha * A) / mu0 if mu0 < 0 else math.inf
    n1 = ((1 - beta) * A + beta * B) / mu1 if mu1 > 0 else math.inf
    return n0, n1


def run_sprt(llrs, A, B):
    """Последовательный критерий с перезапуском: принятие H0 обнуляет сумму.
    → (индексы решений «другая дорога», число решений «на линии»)."""
    s, alarms, accepts = 0.0, [], 0
    for i, x in enumerate(llrs):
        s += x
        if s >= A:
            alarms.append(i)
            s = 0.0
        elif s <= B:
            accepts += 1
            s = 0.0
    return alarms, accepts


def first_alarm(llrs, A, B):
    """Номер фикса (с 1), на котором впервые решено «другая дорога», или None."""
    s = 0.0
    for i, x in enumerate(llrs):
        s += x
        if s >= A:
            return i + 1
        if s <= B:
            s = 0.0
    return None
