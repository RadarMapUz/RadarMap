#!/usr/bin/env python3
"""Разбор экспорта поездок RadarMap (GPX) в поездки и очистка точек.

Точка — (t, lat, lon, v): t — секунды UNIX, v — м/с из <speed> (None, если нет).
Очистка: точка со временем не позже предыдущей отбрасывается; точка, до которой
от последней принятой надо ехать быстрее MAX_JUMP_MPS, — тоже. Если таких
подряд больше RESET_AFTER, выброс скорее был опорой: принимаем текущую.
"""
import sys
import xml.etree.ElementTree as ET
from datetime import datetime

from geo import haversine

MAX_JUMP_MPS = 70.0
RESET_AFTER = 3


def _ts(s):
    return datetime.fromisoformat(s.strip().replace('Z', '+00:00')).timestamp()


def _local(tag):
    return tag.rsplit('}', 1)[-1]


def parse(path):
    """→ (поездки [{'name', 'points'}], проезды камер [(t, lat, lon, имя)])."""
    trips, wpts = [], []
    cur = None
    for ev, el in ET.iterparse(path, events=('start', 'end')):
        tag = _local(el.tag)
        if ev == 'start':
            if tag == 'trk':
                cur = {'name': '', 'points': []}
            continue
        if tag == 'trkpt':
            t = v = None
            for ch in el.iter():
                ct = _local(ch.tag)
                if ct == 'time':
                    t = _ts(ch.text)
                elif ct == 'speed' and ch.text:
                    v = float(ch.text)
                    if v < 0:
                        v = None
            if t is not None and cur is not None:
                cur['points'].append((t, float(el.get('lat')), float(el.get('lon')), v))
            el.clear()
        elif tag == 'wpt':
            t = name = None
            for ch in el:
                ct = _local(ch.tag)
                if ct == 'time':
                    t = _ts(ch.text)
                elif ct == 'name':
                    name = ch.text
            wpts.append((t, float(el.get('lat')), float(el.get('lon')), name))
            el.clear()
        elif tag == 'name' and cur is not None and not cur['name']:
            cur['name'] = (el.text or '').strip()
        elif tag == 'trk':
            trips.append(cur)
            cur = None
    return trips, wpts


def clean(points, max_jump=MAX_JUMP_MPS, reset_after=RESET_AFTER):
    """→ (точки, {'dup_time': n, 'jump': n})."""
    out, stats = [], {'dup_time': 0, 'jump': 0}
    dropped = 0
    for p in points:
        if not out:
            out.append(p)
            continue
        q = out[-1]
        dt = p[0] - q[0]
        if dt <= 0:
            stats['dup_time'] += 1
            continue
        if haversine(q[1], q[2], p[1], p[2]) / dt > max_jump:
            dropped += 1
            if dropped <= reset_after:
                stats['jump'] += 1
                continue
        dropped = 0
        out.append(p)
    return out, stats


def load(path):
    """Поездки с очищенными точками, отсортированные по времени начала."""
    trips, wpts = parse(path)
    res = []
    for tr in trips:
        pts, st = clean(tr['points'])
        if len(pts) >= 2:
            res.append({'name': tr['name'], 'points': pts, 'clean': st,
                        'raw_n': len(tr['points'])})
    res.sort(key=lambda r: r['points'][0][0])
    return res, wpts


if __name__ == '__main__':
    trips, wpts = load(sys.argv[1])
    n = sum(len(t['points']) for t in trips)
    raw = sum(t['raw_n'] for t in trips)
    dup = sum(t['clean']['dup_time'] for t in trips)
    jump = sum(t['clean']['jump'] for t in trips)
    print(f'поездок {len(trips)}, точек {raw} → {n} (дубли времени {dup}, скачки {jump}), '
          f'проездов камер {len(wpts)}')
