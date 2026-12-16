"""Замыкание полотна улицы: щели и клинья между лентами — асфальтом.

Ленты одной улицы (две проезжие, карман, съезд вдоль проспекта) рисуются
каждая своей линией, и между ними остаётся фон: белый клин у кармана, щель
вдоль ленты другой ширины (Навои у «Театра драмы», 16.12.2026). У Яндекса
улица — одно полотно. Здесь оно получается морфологическим замыканием:
асфальт на сетке CELL_METERS раздувается на радиус и сжимается обратно —
всё, что уже двух радиусов, заливается, внешний край не меняется, внутренние
углы скругляются. Наружу уходят только ДОБАВЛЕННЫЕ клетки, многоугольниками.

Чистый stdlib: сборка на Pi без внешних библиотек.
"""
import math

LAT_METERS = 111_320.0
CELL_METERS = 0.5
CLOSE_RADIUS_METERS = 1.75
ISLAND_RADIUS_METERS = 4.0
SIMPLIFY_METERS = 0.35
# Островку — грубее шага сетки: косой край иначе выходит лесенкой.
ISLAND_SIMPLIFY_METERS = 0.75
MIN_REGION_CELLS = 6


class Grid:
    """Окно сетки: клетка (ix, iy) ↔ метры от угла окна ↔ (lon, lat)."""

    def __init__(self, west, south, east, north, cell=CELL_METERS):
        self.west, self.south, self.cell = west, south, cell
        self.kx = LAT_METERS * math.cos(math.radians((south + north) / 2.0))
        self.nx = max(1, int(math.ceil((east - west) * self.kx / cell)))
        self.ny = max(1, int(math.ceil((north - south) * LAT_METERS / cell)))

    def to_xy(self, point):
        return (point[0] - self.west) * self.kx, (point[1] - self.south) * LAT_METERS

    def to_lonlat(self, x, y):
        return (self.west + x / self.kx, self.south + y / LAT_METERS)

    def key(self, ix, iy):
        return iy * self.nx + ix


def rasterize_ribbon(cells, grid, points, half):
    """Клетки, чей центр ближе half метров к ломаной (линия с круглыми стыками)."""
    xy = [grid.to_xy(p) for p in points]
    c = grid.cell
    for (ax, ay), (bx, by) in zip(xy, xy[1:]):
        dx, dy = bx - ax, by - ay
        length2 = dx * dx + dy * dy
        x0 = max(0, int((min(ax, bx) - half) / c))
        x1 = min(grid.nx - 1, int((max(ax, bx) + half) / c))
        y0 = max(0, int((min(ay, by) - half) / c))
        y1 = min(grid.ny - 1, int((max(ay, by) + half) / c))
        half2 = half * half
        for iy in range(y0, y1 + 1):
            py = (iy + 0.5) * c
            row = iy * grid.nx
            for ix in range(x0, x1 + 1):
                px = (ix + 0.5) * c
                if length2 > 0:
                    t = ((px - ax) * dx + (py - ay) * dy) / length2
                    t = 0.0 if t < 0.0 else 1.0 if t > 1.0 else t
                    qx, qy = ax + dx * t - px, ay + dy * t - py
                else:
                    qx, qy = ax - px, ay - py
                if qx * qx + qy * qy <= half2:
                    cells.add(row + ix)


def rasterize_polygon(cells, grid, ring):
    """Клетки, чей центр внутри многоугольника (чётность пересечений)."""
    xy = [grid.to_xy(p) for p in ring]
    c = grid.cell
    ys = [p[1] for p in xy]
    y0 = max(0, int(min(ys) / c))
    y1 = min(grid.ny - 1, int(max(ys) / c))
    n = len(xy)
    for iy in range(y0, y1 + 1):
        py = (iy + 0.5) * c
        xs = []
        for i in range(n):
            ax, ay = xy[i]
            bx, by = xy[(i + 1) % n]
            if (ay > py) != (by > py):
                xs.append(ax + (py - ay) * (bx - ax) / (by - ay))
        xs.sort()
        row = iy * grid.nx
        for a, b in zip(xs[0::2], xs[1::2]):
            for ix in range(max(0, int(a / c + 0.5)), min(grid.nx - 1, int(b / c - 0.5)) + 1):
                cells.add(row + ix)


def _disk(radius_cells):
    r = int(math.floor(radius_cells))
    return [(dx, dy) for dy in range(-r, r + 1) for dx in range(-r, r + 1)
            if dx * dx + dy * dy <= radius_cells * radius_cells]


def _dilate(cells, nx, ny, disk):
    out = set()
    for dx, dy in disk:
        shift = dy * nx + dx
        for k in cells:
            ix = k % nx + dx
            if 0 <= ix < nx:
                j = k + shift
                if 0 <= j < nx * ny:
                    out.add(j)
    return out


def _edge_cells(cells, nx, ny):
    """Клетки множества, у которых есть сосед вне его (за рамкой — своё)."""
    out = []
    for k in cells:
        ix, iy = k % nx, k // nx
        if ((ix > 0 and (k - 1) not in cells) or (ix < nx - 1 and (k + 1) not in cells)
                or (iy > 0 and (k - nx) not in cells) or (iy < ny - 1 and (k + nx) not in cells)):
            out.append(k)
    return out


def _outside_edge(cells, nx, ny):
    """Клетки вне множества, соседние с ним (внутри окна)."""
    out = set()
    for k in cells:
        ix, iy = k % nx, k // nx
        if ix > 0 and (k - 1) not in cells:
            out.add(k - 1)
        if ix < nx - 1 and (k + 1) not in cells:
            out.add(k + 1)
        if iy > 0 and (k - nx) not in cells:
            out.add(k - nx)
        if iy < ny - 1 and (k + nx) not in cells:
            out.add(k + nx)
    return out


def close(cells, grid, radius_meters=CLOSE_RADIUS_METERS):
    """Замыкание: раздуть, потом сжать. Раздувается только край: внутренность
    множества дисков не добавляет. Сжатие — снять с раздутого всё, что ближе
    радиуса к фону; за рамкой окна — асфальт, чтобы не съедать ленты у края."""
    nx, ny = grid.nx, grid.ny
    disk = _disk(radius_meters / grid.cell)
    grown = set(cells)
    grown |= _dilate(_edge_cells(cells, nx, ny), nx, ny, disk)
    rim = _outside_edge(grown, nx, ny)
    return grown - _dilate(rim, nx, ny, disk)


def open_(cells, grid, radius_meters):
    """Размыкание: сжать, потом раздуть обратно в пределах исходного. Остаётся
    только то, куда помещается круг радиуса — узкие места уходят."""
    nx, ny = grid.nx, grid.ny
    disk = _disk(radius_meters / grid.cell)
    core = set(cells) - _dilate(_outside_edge(cells, nx, ny), nx, ny, disk)
    return (core | _dilate(_edge_cells(core, nx, ny), nx, ny, disk)) & set(cells)


def _components(cells, nx):
    left = set(cells)
    while left:
        start = left.pop()
        stack, part = [start], [start]
        while stack:
            k = stack.pop()
            ix = k % nx
            for j in ((k - 1) if ix > 0 else None, (k + 1) if ix < nx - 1 else None, k - nx, k + nx):
                if j is not None and j in left:
                    left.remove(j)
                    stack.append(j)
                    part.append(j)
        yield part


def _outer_ring(part, nx):
    """Внешний контур связной области клеток: обход рёбер против часовой."""
    inside = set(part)
    edges = {}
    for k in part:
        ix, iy = k % nx, k // nx
        if (k - nx) not in inside or iy == 0:
            edges.setdefault((ix, iy), []).append((ix + 1, iy))
        if (k + 1) not in inside or ix == nx - 1:
            edges.setdefault((ix + 1, iy), []).append((ix + 1, iy + 1))
        if (k + nx) not in inside:
            edges.setdefault((ix + 1, iy + 1), []).append((ix, iy + 1))
        if (k - 1) not in inside or ix == 0:
            edges.setdefault((ix, iy + 1), []).append((ix, iy))
    start = min(edges)
    ring = [start]
    previous = None
    here = start
    for _ in range(4 * len(part) + 8):
        options = edges.get(here) or []
        if not options:
            break
        if len(options) > 1 and previous is not None:
            # Седло: держимся левее, чтобы обойти одну область, а не восьмёрку.
            px, py = here[0] - previous[0], here[1] - previous[1]
            options.sort(key=lambda t: -(px * (t[1] - here[1]) - py * (t[0] - here[0])))
        nxt = options.pop(0)
        previous, here = here, nxt
        if here == start:
            break
        ring.append(here)
    return ring


def _simplify(points, tolerance):
    """Дуглас — Пекер без рекурсии: на кольце большой клетки глубина рекурсии
    переходила за предел Python, и сборка страны падала."""
    if len(points) < 3:
        return points
    keep = [False] * len(points)
    keep[0] = keep[-1] = True
    stack = [(0, len(points) - 1)]
    while stack:
        first, last = stack.pop()
        if last - first < 2:
            continue
        a, b = points[first], points[last]
        dx, dy = b[0] - a[0], b[1] - a[1]
        norm = math.hypot(dx, dy)
        worst, at = -1.0, first
        for i in range(first + 1, last):
            p = points[i]
            d = (abs(dy * (p[0] - a[0]) - dx * (p[1] - a[1])) / norm) if norm else math.hypot(p[0] - a[0], p[1] - a[1])
            if d > worst:
                worst, at = d, i
        if worst > tolerance:
            keep[at] = True
            stack.append((first, at))
            stack.append((at, last))
    return [p for p, k in zip(points, keep) if k]


def added_rings(original, closed, grid, keep=None, tolerance_meters=SIMPLIFY_METERS):
    """Многоугольники (lon, lat) из клеток, которые добавило замыкание.
    keep(ix, iy) → False — клетка не наша (поле окна, площадь узла)."""
    added = closed - original
    if keep is not None:
        added = {k for k in added if keep(k % grid.nx, k // grid.nx)}
    out = []
    for part in _components(added, grid.nx):
        if len(part) < MIN_REGION_CELLS:
            continue
        ring = _outer_ring(part, grid.nx)
        if len(ring) < 4:
            continue
        # Замкнутая ломаная: упрощаем двумя половинами, чтобы концы остались.
        middle = len(ring) // 2
        tol = tolerance_meters / grid.cell
        simple = _simplify(ring[:middle + 1], tol)[:-1] + _simplify(ring[middle:] + [ring[0]], tol)[:-1]
        if len(simple) < 3:
            continue
        out.append([grid.to_lonlat(x * grid.cell, y * grid.cell) for x, y in simple])
    return out
