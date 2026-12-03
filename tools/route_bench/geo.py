"""Геометрия на малых расстояниях: локальная плоская проекция вокруг точки."""
import math

R = 6371008.8


def haversine(lat1, lon1, lat2, lon2):
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp, dl = p2 - p1, math.radians(lon2 - lon1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * R * math.asin(min(1.0, math.sqrt(a)))


def bearing(lat1, lon1, lat2, lon2):
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dl = math.radians(lon2 - lon1)
    y = math.sin(dl) * math.cos(p2)
    x = math.cos(p1) * math.sin(p2) - math.sin(p1) * math.cos(p2) * math.cos(dl)
    return math.degrees(math.atan2(y, x)) % 360


def angle_diff(a, b):
    """a − b в (−180, 180]."""
    d = (a - b + 180) % 360 - 180
    return 180.0 if d == -180 else d


class Plane:
    """Равнопромежуточная проекция в метрах вокруг опорной широты."""

    def __init__(self, lat0, lon0):
        self.lat0, self.lon0 = lat0, lon0
        self.kx = math.radians(1) * R * math.cos(math.radians(lat0))
        self.ky = math.radians(1) * R

    def xy(self, lat, lon):
        return ((lon - self.lon0) * self.kx, (lat - self.lat0) * self.ky)


def seg_project(px, py, ax, ay, bx, by):
    """(расстояние, знак: + справа от направления a→b, доля t вдоль отрезка)."""
    dx, dy = bx - ax, by - ay
    L2 = dx * dx + dy * dy
    t = 0.0 if L2 == 0 else max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / L2))
    qx, qy = ax + t * dx, ay + t * dy
    d = math.hypot(px - qx, py - qy)
    cross = dx * (py - ay) - dy * (px - ax)
    return d, (-1 if cross > 0 else 1), t


class PolyIndex:
    """Сетка отрезков ломаной для поиска ближайшего отрезка в радиусе."""

    def __init__(self, plane, coords, cell=50.0):
        self.plane, self.cell = plane, cell
        self.pts = [plane.xy(lat, lon) for lat, lon in coords]
        self.grid = {}
        for i in range(len(self.pts) - 1):
            (ax, ay), (bx, by) = self.pts[i], self.pts[i + 1]
            n = max(1, int(math.hypot(bx - ax, by - ay) / (cell / 2)) + 1)
            seen = set()
            for k in range(n + 1):
                x, y = ax + (bx - ax) * k / n, ay + (by - ay) * k / n
                key = (int(math.floor(x / cell)), int(math.floor(y / cell)))
                if key not in seen:
                    seen.add(key)
                    self.grid.setdefault(key, []).append(i)

    def nearest(self, lat, lon, radius):
        """(расстояние, знак, индекс отрезка, t) или None, если дальше radius."""
        px, py = self.plane.xy(lat, lon)
        r = int(math.ceil(radius / self.cell))
        cx, cy = int(math.floor(px / self.cell)), int(math.floor(py / self.cell))
        best = None
        seen = set()
        for gx in range(cx - r, cx + r + 1):
            for gy in range(cy - r, cy + r + 1):
                for i in self.grid.get((gx, gy), ()):
                    if i in seen:
                        continue
                    seen.add(i)
                    (ax, ay), (bx, by) = self.pts[i], self.pts[i + 1]
                    d, s, t = seg_project(px, py, ax, ay, bx, by)
                    if best is None or d < best[0]:
                        best = (d, s, i, t)
        if best is None or best[0] > radius:
            return None
        return best

    def seg_bearing(self, i):
        (ax, ay), (bx, by) = self.pts[i], self.pts[i + 1]
        return math.degrees(math.atan2(bx - ax, by - ay)) % 360


def resample(coords, step):
    """Точки через step метров вдоль ломаной: [(lat, lon, путь_м, индекс_отрезка)]."""
    out = []
    if len(coords) < 2:
        return out
    acc, nxt = 0.0, 0.0
    for i in range(len(coords) - 1):
        (la, lo), (lb, lob) = coords[i], coords[i + 1]
        L = haversine(la, lo, lb, lob)
        while L > 0 and nxt <= acc + L:
            f = (nxt - acc) / L
            out.append((la + (lb - la) * f, lo + (lob - lo) * f, nxt, i))
            nxt += step
        acc += L
    return out


def path_length(coords):
    return sum(haversine(*coords[i], *coords[i + 1]) for i in range(len(coords) - 1))
