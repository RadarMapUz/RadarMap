#!/usr/bin/env python3
"""Эталон маршрутов на поездках из экспорта RadarMap (М0 плана 03.12).

  bench.py <gpx> --scratch <папка> [--fixture <gps_noise.json>] [--dry]

В --scratch — кэш OSRM, список узлов для osm_index.py, частные подробности (места
расхождения) и summary.json. В stdout и summary.json — только агрегаты, без координат.
"""
import argparse
import json
import os
import sys

import analysis as A
import osrm
import parse_gpx
from geo import haversine

MIN_TRIP_M = 1500
MAJOR = {'motorway', 'motorway_link', 'trunk', 'trunk_link', 'primary', 'primary_link',
         'secondary', 'secondary_link'}
MINOR = {'residential', 'living_street', 'service', 'unclassified'}
JUNCTION_TYPES = {'roundabout', 'rotary', 'roundabout turn', 'exit roundabout', 'exit rotary',
                  'on ramp', 'off ramp', 'fork', 'merge'}


def radius(p):
    return 10 if (p[3] or 0) >= 3 else 15


def length_band(m):
    km = m / 1000
    if km < 5:
        return '1,5–5 км'
    if km < 10:
        return '5–10 км'
    if km < 15:
        return '10–15 км'
    return '15+ км'


def matchings(resp, chunk):
    """[(геометрия [(lat, lon)], [(время_a, время_b, leg)])] одного ответа match."""
    if resp.get('code') != 'Ok':
        return []
    by_m = {}
    for i, tp in enumerate(resp.get('tracepoints') or []):
        if tp is None:
            continue
        by_m.setdefault(tp['matchings_index'], []).append((tp['waypoint_index'], i))
    out = []
    for m, mt in enumerate(resp['matchings']):
        tps = [i for _, i in sorted(by_m.get(m, []))]
        geom = [(c[1], c[0]) for c in mt['geometry']['coordinates']]
        legs = []
        for k, leg in enumerate(mt['legs']):
            if k + 1 < len(tps):
                legs.append((chunk[tps[k]][0], chunk[tps[k + 1]][0], leg))
        out.append((geom, legs, mt.get('confidence', 0)))
    return out


def fetch(trips, client, dry=False):
    plan = []
    for k, tr in enumerate(trips):
        pts = tr['points']
        core = A.trip_core(pts)
        rec = {'k': k, 'core': core, 'points': pts}
        if core and core['length_m'] >= MIN_TRIP_M:
            th = A.thin(pts, core['i0'], core['i1'])
            rec['chunks'] = A.chunks(th, osrm.MAX_MATCH_POINTS)
        plan.append(rec)
    need = sum(1 + len(r['chunks']) for r in plan if 'chunks' in r)
    print(f'поездок ≥ {MIN_TRIP_M} м: {sum(1 for r in plan if "chunks" in r)}, '
          f'ответов OSRM нужно: {need} (что есть в кэше — без сети)', file=sys.stderr)
    if dry:
        return plan
    for r in plan:
        if 'chunks' not in r:
            continue
        p = r['points']
        a, b = p[r['core']['i0']], p[r['core']['i1']]
        try:
            r['route'] = client.route((a[1], a[2]), (b[1], b[2]))
        except osrm.Budget as e:
            print(e, file=sys.stderr)
            return plan
    for r in plan:
        if 'chunks' not in r:
            continue
        r['match'] = []
        for ch in r['chunks']:
            try:
                r['match'].append((ch, client.match(ch, radius)))
            except osrm.Budget as e:
                print(e, file=sys.stderr)
                return plan
    return plan


def collect_nodes(plan):
    nodes = set()
    for r in plan:
        rt = r.get('route') or {}
        for route in rt.get('routes', [])[:1]:
            for leg in route['legs']:
                nodes.update(leg['annotation']['nodes'])
        for ch, resp in r.get('match', []):
            for _, legs, _ in matchings(resp, ch):
                for _, _, leg in legs:
                    nodes.update((leg.get('annotation') or {}).get('nodes', []))
    return nodes


def edge_class(osm, u, v, gspeed_kmh):
    if osm:
        c = osm['pairs'].get(f'{min(u, v)}-{max(u, v)}')
        if c:
            return c
    return None


def speed_class(kmh):
    """Класс по графовой скорости профиля, когда классов OSM нет."""
    if kmh >= 70:
        return 'магистраль (≥70)'
    if kmh >= 45:
        return 'главная (45–70)'
    if kmh >= 30:
        return 'районная (30–45)'
    return 'малая (<30)'


CLASS_GROUP = {
    'motorway': 'trunk/motorway', 'trunk': 'trunk/motorway',
    'motorway_link': 'съезды', 'trunk_link': 'съезды', 'primary_link': 'съезды',
    'secondary_link': 'съезды', 'tertiary_link': 'съезды',
    'primary': 'primary', 'secondary': 'secondary', 'tertiary': 'tertiary',
    'residential': 'residential/unclassified', 'unclassified': 'residential/unclassified',
    'living_street': 'living_street/service', 'service': 'living_street/service',
}


def q(xs, *qs):
    return [None if not xs else round(A.quantile(xs, x), 3) for x in qs]


def long_stop_windows(r):
    c, pts = r['core'], r['points']
    return [(pts[a][0], pts[b][0]) for a, b, d in A.stop_intervals(pts, None, c['i0'], c['i1'])
            if d >= A.LONG_STOP_S]


def clean_legs(r):
    """Ноги match без стоянок «по делам» и без разрывов дольше 120 с: [(t_a, t_b, leg)]."""
    if not r.get('core') or not r.get('match'):
        return []
    wins = long_stop_windows(r)
    out = []
    for ch, resp in r.get('match', []):
        for _, legs, _ in matchings(resp, ch):
            for ta, tb, leg in legs:
                if not (0 < tb - ta <= 120):
                    continue
                if any(ta < we and tb > ws for ws, we in wins):
                    continue
                out.append((ta, tb, leg))
    return out


def time_truth(plan):
    rows = []
    for r in plan:
        rt = r.get('route')
        if not rt or rt.get('code') != 'Ok':
            continue
        c = r['core']
        route = rt['routes'][0]
        g_sum = t_sum = 0.0
        for ta, tb, leg in clean_legs(r):
            g_sum += leg['duration']
            t_sum += tb - ta
        rows.append({
            'part': c['part'], 'band': length_band(c['length_m']),
            'length_m': c['length_m'], 't_drive': c['t_drive'], 't_full': c['t_full'],
            't_move': c['t_move'], 'route_s': route['duration'], 'route_m': route['distance'],
            'route_edges_s': sum(sum(l['annotation']['duration']) for l in route['legs']),
            'err': route['duration'] / c['t_drive'] - 1,
            'err_move': route['duration'] / c['t_move'] - 1 if c['t_move'] else None,
            'path_err': g_sum / t_sum - 1 if t_sum > 0 else None,
            'path_cover': t_sum / c['t_drive'] if c['t_drive'] else 0,
            'path_graph_s': g_sum,
            # маршрут «туда и обратно» или с заездом: начало и конец рядом
            'loop': not (0.75 <= route['distance'] / c['length_m'] <= 1.3),
        })
    return rows


def summarize_err(rows, key='err'):
    xs = [x[key] for x in rows if x.get(key) is not None]
    ab = [abs(x) for x in xs]
    return {'n': len(xs), 'median_signed': q(xs, 0.5)[0], 'median_abs': q(ab, 0.5)[0],
            'p90_abs': q(ab, 0.9)[0], 'share_slower_than_graph': (
                round(sum(1 for x in xs if x < 0) / len(xs), 3) if xs else None)}


def path_overlap(plan, osm, private):
    shares, shares_trim, back = [], [], []
    types, n_div, feat_n, div_len, places, div_trips = {}, 0, {}, [], {}, set()
    rates = {'km': {True: 0.0, False: 0.0}, 'uturn': {True: 0, False: 0},
             'left_major_nosignal': {True: 0, False: 0}}
    for r in plan:
        rt = r.get('route')
        if not rt or rt.get('code') != 'Ok' or not r.get('match'):
            continue
        route = rt['routes'][0]
        if not 0.75 <= route['distance'] / r['core']['length_m'] <= 1.3:
            continue
        coords = [(c[1], c[0]) for c in route['geometry']['coordinates']]
        driven = []
        for ch, resp in r['match']:
            for geom, _, _ in matchings(resp, ch):
                driven.append(geom)
        if not driven:
            continue
        samp = A.coverage(coords, driven)
        s_all, s_trim = A.share(samp), A.share(samp, 500)
        if s_all is None:
            continue
        shares.append(s_all)
        if s_trim is not None:
            shares_trim.append(s_trim)
        # обратное: доля проеханного внутри буфера маршрута
        bs = [A.share(A.coverage(g, [coords])) for g in driven if len(g) >= 2]
        lens = [sum(haversine(*g[i], *g[i + 1]) for i in range(len(g) - 1)) for g in driven]
        tot = sum(lens)
        if tot > 0:
            back.append(sum((b or 0) * L for b, L in zip(bs, lens)) / tot)
        ann = route['legs'][0]['annotation']
        nodes = ann['nodes']
        aligned = len(nodes) == len(coords)
        steps = route['legs'][0]['steps']
        rate_count(coords, steps, nodes if aligned else None, samp, osm, rates)
        for d0, d1, seg0, seg1 in A.divergences(samp):
            n_div += 1
            div_trips.add(r['k'])
            t, feats = classify(coords, steps, nodes if aligned else None, ann, seg0, seg1, osm)
            types[t] = types.get(t, 0) + 1
            for f in feats:
                feat_n[f] = feat_n.get(f, 0) + 1
            div_len.append(d1 - d0)
            place = nodes[seg0] if aligned and seg0 < len(nodes) else None
            places[place] = places.get(place, 0) + 1
            private.append({'trip': r['k'], 'type': t, 'features': feats, 'len_m': round(d1 - d0),
                            'from_node': nodes[seg0] if aligned and seg0 < len(nodes) else None,
                            'edge': ([nodes[seg0], nodes[seg0 + 1]]
                                     if aligned and seg0 + 1 < len(nodes) else None)})
    return {'n': len(shares), 'median_share': q(shares, 0.5)[0],
            'p10_share': q(shares, 0.1)[0], 'mean_share': (
                round(sum(shares) / len(shares), 3) if shares else None),
            'median_share_trim500': q(shares_trim, 0.5)[0],
            'trips_ge_95': sum(1 for s in shares if s >= 0.95),
            'trips_lt_80': sum(1 for s in shares if s < 0.8),
            'median_driven_in_route': q(back, 0.5)[0],
            'divergences': n_div, 'divergence_types': types, 'divergence_features': feat_n,
            'divergence_len_m': q(div_len, 0.1, 0.5, 0.9),
            'divergence_places': len(places),
            'divergence_top_place_counts': sorted(places.values(), reverse=True)[:6],
            'trips_with_divergence': len(div_trips),
            'per_km_shared_vs_avoided': {
                k: {'проехал': round(rates[k][True] / rates['km'][True], 3) if rates['km'][True] else None,
                    'не поехал': round(rates[k][False] / rates['km'][False], 3) if rates['km'][False] else None}
                for k in ('uturn', 'left_major_nosignal')},
            'km_shared_vs_avoided': {'проехал': round(rates['km'][True], 1),
                                     'не поехал': round(rates['km'][False], 1)}}


def rate_count(coords, steps, nodes, samp, osm, rates, trim_m=500.0):
    """Развороты и левые через главную без светофора на км маршрута OSRM: на части, которую
    водитель проехал, и на части, которую объехал (контроль к признакам расхождений)."""
    if not samp:
        return
    total = samp[-1][0]
    hit_by_seg = {}
    for s_, seg, hit in samp:
        if trim_m <= s_ <= total - trim_m:
            hit_by_seg.setdefault(seg, hit)
    step_m = samp[1][0] - samp[0][0] if len(samp) > 1 else 10.0
    for s_, seg, hit in samp:
        if trim_m <= s_ <= total - trim_m:
            rates['km'][hit] += step_m / 1000
    at = {(round(c[0], 6), round(c[1], 6)): i for i, c in enumerate(coords)}
    for st in steps:
        m = st['maneuver']
        i = at.get((round(m['location'][1], 6), round(m['location'][0], 6)))
        if i is None:
            continue
        hit = None
        for k in range(i, max(-1, i - 50), -1):
            if k in hit_by_seg:
                hit = hit_by_seg[k]
                break
        if hit is None:
            continue
        typ, mod = m.get('type', ''), m.get('modifier', '')
        if mod == 'uturn' and typ not in JUNCTION_TYPES:
            rates['uturn'][hit] += 1
        elif (mod in ('left', 'sharp left') and typ in ('turn', 'end of road', 'continue', 'new name')
              and nodes and osm and i < len(nodes)):
            node = nodes[i]
            if set(osm['node_classes'].get(str(node), [])) & MAJOR and node not in osm['_signals']:
                rates['left_major_nosignal'][hit] += 1


def classify(coords, steps, nodes, ann, seg0, seg1, osm):
    """Что на отрезке маршрута OSRM, по которому водитель не поехал: признаки, а не один тип.
    Порядок важности: развязка → разворот → левый через главную без светофора →
    дворовый срез (≥ 30 % длины по residential/living_street/service) → выбор коридора."""
    at = {(round(c[0], 6), round(c[1], 6)): i for i, c in enumerate(coords)}
    feats = set()
    for st in steps:
        m = st['maneuver']
        i = at.get((round(m['location'][1], 6), round(m['location'][0], 6)))
        if i is None or not (seg0 - 3 <= i <= seg1 + 3):
            continue
        typ, mod = m.get('type', ''), m.get('modifier', '')
        if typ in JUNCTION_TYPES:
            feats.add('развязка/кольцо')
        elif mod == 'uturn':
            feats.add('разворот')
        elif mod in ('left', 'sharp left') and typ in ('turn', 'end of road', 'continue', 'new name'):
            node = nodes[i] if nodes and i < len(nodes) else None
            if osm and node is not None:
                major = set(osm['node_classes'].get(str(node), [])) & MAJOR
                sig = node in osm['_signals']
                if major and not sig:
                    feats.add('левый через главную без светофора')
                else:
                    feats.add('левый поворот')
            else:
                feats.add('левый поворот')
    if nodes and osm:
        w, tot = 0.0, 0.0
        for i in range(seg0, min(seg1 + 1, len(nodes) - 1)):
            c = osm['pairs'].get(f'{min(nodes[i], nodes[i + 1])}-{max(nodes[i], nodes[i + 1])}')
            d = ann['distance'][i] if i < len(ann['distance']) else 0
            tot += d
            if c in MINOR:
                w += d
        if tot and w >= 0.3 * tot:
            feats.add('дворовый срез')
    for t in ('развязка/кольцо', 'разворот', 'левый через главную без светофора',
              'дворовый срез', 'левый поворот'):
        if t in feats:
            return t, sorted(feats)
    return 'выбор коридора', sorted(feats)


def noise(plan):
    by = {}
    far = total = 0
    seqs = []
    for r in plan:
        if not r.get('match'):
            continue
        pts = r['points']
        c = r['core']
        for ch, resp in r['match']:
            for geom, legs, conf in matchings(resp, ch):
                if not legs or conf < 0.05:
                    continue
                ta, tb = legs[0][0], legs[-1][1]
                raw = [p for p in pts[c['i0']:c['i1'] + 1] if ta <= p[0] <= tb]
                smp, f = A.noise_samples(raw, geom)
                far += f
                total += len(raw)
                for kmh, d, cerr in smp:
                    b = by.setdefault(A.bucket_name(kmh), {'lat': [], 'course': []})
                    b['lat'].append(d)
                    if cerr is not None:
                        b['course'].append(cerr)
                seqs.append([(kmh, d) for kmh, d, _ in smp])
    return by, far, total, seqs


LAT_EDGES = [0, 1, 2, 3, 4, 5, 6, 8, 10, 12, 15, 20, 25, 30, 40, 50, 75, 100]
COURSE_EDGES = [0, 2, 5, 10, 15, 20, 30, 45, 60, 90, 135]


def noise_fixture(by, far, total):
    out = {'source': 'экспорт поездок одного водителя, 1 Гц, без точности фикса; '
                     'линия — OSRM match по точкам через ~5 с',
           'note': 'только распределения, без координат',
           'raw_points': total, 'beyond_150m': far, 'buckets': {}}
    for name in sorted(by, key=lambda s: int(s.split('-')[0].rstrip('+'))):
        lat = by[name]['lat']
        ab = [abs(x) for x in lat]
        co = [abs(x) for x in by[name]['course']]
        trimmed = sorted(ab)[:int(len(ab) * 0.95)]
        out['buckets'][name] = {
            'n': len(lat),
            'lateral_abs_m': dict(zip(['p50', 'p68', 'p90', 'p95', 'p99'],
                                      q(ab, 0.5, 0.68, 0.9, 0.95, 0.99))),
            'lateral_signed_mean_m': round(sum(lat) / len(lat), 2) if lat else None,
            'lateral_signed_median_m': q(lat, 0.5)[0],
            'lateral_rms_trim95_m': (round((sum(x * x for x in trimmed) / len(trimmed)) ** 0.5, 2)
                                     if trimmed else None),
            'lateral_hist_edges_m': LAT_EDGES,
            'lateral_hist': A.histogram(ab, LAT_EDGES),
            'course_n': len(co),
            'course_abs_deg': dict(zip(['p50', 'p68', 'p90', 'p95', 'p99'],
                                       q(co, 0.5, 0.68, 0.9, 0.95, 0.99))),
            'course_hist_edges_deg': COURSE_EDGES,
            'course_hist': A.histogram(co, COURSE_EDGES),
        }
    return out


WALD_CONFIGS = (  # (σ м, D м, обрезка вклада, от скорости км/ч)
    (4, 30, 3.0, 10), (6, 40, 2.0, 10), (6, 40, 2.0, 20), (8, 40, 2.0, 20),
    (8, 50, 2.0, 10), (8, 50, 2.0, 20), (8, 50, 1.5, 20))


def wald(seqs, alpha=0.01, beta=0.05, configs=WALD_CONFIGS, offsets=(20, 30, 50)):
    """Вальд по боковому отклонению на настоящих последовательностях 1 Гц (соседние фиксы
    зависимы — поэтому меряем на треках, а формулу Вальда даём только для сравнения).
    H0: |d| ~ N(0, σ); H1: |d| ~ N(D, σ), D — смещение «другой дороги». Ложная тревога —
    решение «другая дорога», пока машина на сопоставленной линии; задержка — номер фикса
    решения после сдвига куска из 30 фиксов на offset метров вбок."""
    Ab, Bb = A.wald_bounds(alpha, beta)
    res = {'alpha': alpha, 'beta': beta, 'A': round(Ab, 3), 'B': round(Bb, 3), 'configs': []}
    for sig, D, clip, vmin in configs:
        mov = [[d for k, d in s_ if k >= vmin] for s_ in seqs]
        hours = sum(len(m) for m in mov) / 3600
        l0 = [[A.llr_shift(d, sig, D, clip) for d in m] for m in mov]
        fa = sum(len(A.run_sprt(x, Ab, Bb)[0]) for x in l0)
        mu0 = sum(sum(x) for x in l0) / max(1, sum(len(x) for x in l0))
        row = {'sigma_m': sig, 'D_m': D, 'clip': clip, 'min_kmh': vmin,
               'hours': round(hours, 2), 'false_alarms': fa,
               'false_alarms_per_hour': round(fa / hours, 2) if hours else None, 'detect': {}}
        for off in offsets:
            ds, l1all = [], []
            for m in mov:
                for st in range(0, max(0, len(m) - 30), 60):
                    l1 = [A.llr_shift(abs(d) + off, sig, D, clip) for d in m[st:st + 30]]
                    l1all.extend(l1)
                    ds.append(A.first_alarm(l1, Ab, Bb) or 99)
            mu1 = sum(l1all) / len(l1all) if l1all else 0
            n0, n1 = A.expected_n(mu0, mu1, alpha, beta)
            row['detect'][str(off)] = {
                'median_fixes': q(ds, 0.5)[0], 'p90_fixes': q(ds, 0.9)[0],
                'missed_30': round(sum(1 for x in ds if x == 99) / len(ds), 3) if ds else None,
                'wald_E_N_H1': round(n1, 2) if n1 != float('inf') else None}
            row['wald_E_N_H0'] = round(n0, 2) if n0 != float('inf') else None
        res['configs'].append(row)
    return res


def legacy_rule(seqs, thr=50, ticks=4):
    """Нынешнее правило «дальше thr м ticks фиксов подряд» на тех же последовательностях."""
    fa, n = 0, 0
    for s_ in seqs:
        c = 0
        for _, d in s_:
            n += 1
            c = c + 1 if abs(d) > thr else 0
            if c == ticks:
                fa += 1
    return {'thr_m': thr, 'ticks': ticks, 'false_alarms': fa, 'hours': round(n / 3600, 2)}


def arrival_stats(plan):
    tails_s, tails_m = [], []
    near90 = near180 = 0
    near_d, near_left = [], []
    n = 0
    for r in plan:
        a = A.arrival(r['points'])
        if a is None or not r['core'] or r['core']['length_m'] < MIN_TRIP_M:
            continue
        n += 1
        tails_s.append(a['tail_s'])
        tails_m.append(a['tail_m'])
        if a['near_stops'][90]:
            near90 += 1
            for s in a['near_stops'][90]:
                near_d.append(s['dist_m'])
                near_left.append(s['path_left_m'])
        if a['near_stops'][180]:
            near180 += 1
    return {'n': n, 'tail_s': q(tails_s, 0.1, 0.5, 0.9), 'tail_m': q(tails_m, 0.1, 0.5, 0.9),
            'tail_s_ge_60': sum(1 for x in tails_s if x >= 60),
            'trips_stop90_within400': near90, 'trips_stop180_within400': near180,
            'stop90_dist_m': q(near_d, 0.1, 0.5, 0.9),
            'stop90_path_left_m': q(near_left, 0.1, 0.5, 0.9),
            'stop90_path_left_le150': sum(1 for x in near_left if x <= 150),
            'stop90_dist_le60': sum(1 for x in near_d if x <= 60),
            'stop90_dist_le60_path_gt150': sum(1 for x, y in zip(near_d, near_left)
                                               if x <= 60 and y > 150),
            'stop90_count': len(near_d)}


def edge_speeds(plan, osm):
    """Время по классам: наблюдаемое время ноги делится между её рёбрами пропорционально
    графовому времени рёбер (annotation — без штрафов узлов). Стоянки внутри — в счёт класса."""
    agg, agg_part, agg_move = {}, {}, {}
    pen = [0.0, 0.0]
    for r in plan:
        prev = None
        for ta, tb, leg in clean_legs(r):
            ann = leg.get('annotation') or {}
            nodes, dist, dur = ann.get('nodes', []), ann.get('distance', []), ann.get('duration', [])
            pen[0] += leg['duration'] - sum(dur)
            pen[1] += leg['duration']
            dt = tb - ta
            per = {}
            for i, d in enumerate(dist):
                if i + 1 >= len(nodes):
                    break
                g = d / dur[i] * 3.6 if dur[i] > 0 else 0
                c = edge_class(osm, nodes[i], nodes[i + 1], g)
                c = CLASS_GROUP.get(c, 'прочее') if c else speed_class(g)
                x = per.setdefault(c, [0.0, 0.0])
                x[0] += d
                x[1] += dur[i]
            gsum = sum(x[1] for x in per.values())
            if gsum <= 0:
                if prev:
                    per = {prev: [0.0, 0.0]}
                    gsum = None
                else:
                    continue
            moving = leg['distance'] / dt >= A.MOVE_V
            for c, (d, g) in per.items():
                t = dt if gsum is None else dt * g / gsum
                keys = [(agg, c), (agg_part, (c, A.day_part(ta)))]
                if moving:
                    keys.append((agg_move, c))
                for store, key in keys:
                    s_ = store.setdefault(key, [0.0, 0.0, 0.0])
                    s_[0] += d
                    s_[1] += t
                    s_[2] += g
            prev = max(per.items(), key=lambda x: x[1][0])[0]
    out = {'node_penalty_share_of_graph': round(pen[0] / pen[1], 3) if pen[1] else None,
           'classes': {}}
    for c, (d, t, g) in sorted(agg.items(), key=lambda x: -x[1][0]):
        if d < 1000:
            continue
        m = agg_move.get(c, [0, 0, 0])
        out['classes'][c] = {
            'km': round(d / 1000, 1), 'obs_kmh': round(d / t * 3.6, 1),
            'obs_moving_kmh': round(m[0] / m[1] * 3.6, 1) if m[1] else None,
            'graph_edge_kmh': round(d / g * 3.6, 1) if g else None,
            'time_ratio_obs_to_graph': round(t / g, 2) if g else None, 'by_part': {}}
    for (c, part), (d, t, g) in agg_part.items():
        if c in out['classes'] and d >= 5000 and g:
            out['classes'][c]['by_part'][part] = round(t / g, 2)
    return out


def node_passes(r, pick):
    """Моменты проезда узлов, отобранных pick(node): время ноги делится по её длине."""
    passes = []
    for ch, resp in r.get('match', []):
        for _, legs, _ in matchings(resp, ch):
            for ta, tb, leg in legs:
                ann = leg.get('annotation') or {}
                nodes, dist = ann.get('nodes', []), ann.get('distance', [])
                tot = sum(dist)
                acc = 0.0
                for i, nd in enumerate(nodes[1:], start=1):
                    acc += dist[i - 1] if i - 1 < len(dist) else 0
                    if pick(nd):
                        passes.append((ta + (acc / tot if tot > 0 else 0) * (tb - ta), nd))
    passes.sort()
    # стоя на ребре перед узлом, каждая нога снова содержит узел: берём последнее появление
    last = {}
    for t, nd in passes:
        if nd in last and t - last[nd][-1] <= 300:
            last[nd][-1] = t
        else:
            last.setdefault(nd, []).append(t)
    passes = sorted(t for ts in last.values() for t in ts)
    merged = []
    for t in passes:  # два узла одного перекрёстка (разделительная) — один проезд
        if merged and t - merged[-1] < 15:
            merged[-1] = t
        else:
            merged.append(t)
    return merged


def stood_before(pts, v, passes, window):
    out, j = [], 0
    for t in passes:
        lo = t - window
        while j < len(pts) - 1 and pts[j][0] < lo:
            j += 1
        k, stood = j, 0.0
        while k < len(pts) - 1 and pts[k][0] < t:
            if v[k] < A.STOP_V:
                stood += min(pts[k + 1][0], t) - max(pts[k][0], lo)
            k += 1
        out.append(stood)
    return out


def stops_at_signals(plan, osm, signal_passes, near_m=60.0):
    """Стоянки (3 с … LONG_STOP_S) по месту, где машина тронулась: у светофорного узла
    (≤ near_m) или в другом месте. Ожидание на проезд = стояние у светофоров / проезды."""
    xy = osm.get('signal_coords') or {}
    if not xy:
        return None
    grid = {}
    for lat, lon in xy.values():
        grid.setdefault((int(lat * 500), int(lon * 500)), []).append((lat, lon))

    def near(lat, lon):
        gx, gy = int(lat * 500), int(lon * 500)
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                for a, b in grid.get((gx + dx, gy + dy), ()):
                    if haversine(lat, lon, a, b) <= near_m:
                        return True
        return False

    at, other, at_d = 0.0, 0.0, []
    for r in plan:
        if not r.get('match'):
            continue
        c, pts = r['core'], r['points']
        for a, b, d in A.stop_intervals(pts, None, c['i0'], c['i1']):
            if not 3 <= d < A.LONG_STOP_S:
                continue
            if near(pts[b][1], pts[b][2]):
                at += d
                at_d.append(d)
            else:
                other += d
    return {'near_m': near_m, 'stood_at_signals_share': round(at / (at + other), 3) if at + other else None,
            'stop_at_signal_s': q(at_d, 0.25, 0.5, 0.75, 0.9),
            'wait_per_signal_pass_s': round(at / signal_passes, 1) if signal_passes else None}


def signal_delays(plan, osm, window=90):
    """Сколько машина стояла за window с до проезда светофорного узла; контроль — узлы
    главных улиц без светофора (та же мера: «стояние в пробке» без светофора)."""
    if not osm:
        return None
    sig = osm['_signals']
    major = {int(k) for k, v in osm['node_classes'].items() if set(v) & MAJOR} - sig
    res = {}
    for name, pick in (('signal', lambda n: n in sig), ('control', lambda n: n in major)):
        waits, by_part = [], {}
        for r in plan:
            if not r.get('match'):
                continue
            pts = r['points']
            v = A.speeds(pts)
            passes = node_passes(r, pick)
            if name == 'control':
                passes = passes[::5]
            for t, w in zip(passes, stood_before(pts, v, passes, window)):
                waits.append(w)
                by_part.setdefault(A.day_part(t), []).append(w)
        if not waits:
            continue
        res[name] = {'passes': len(waits), 'stood_s': q(waits, 0.25, 0.5, 0.75, 0.9),
                     'mean_stood_s': round(sum(waits) / len(waits), 1),
                     'share_no_stop': round(sum(1 for w in waits if w < 1) / len(waits), 3),
                     'mean_by_part': {k: round(sum(x) / len(x), 1)
                                      for k, x in by_part.items() if len(x) >= 30}}
    res['window_s'] = window
    res['stops_by_place'] = stops_at_signals(plan, osm, res.get('signal', {}).get('passes', 0))
    if 'signal' in res and 'control' in res:
        res['signal_minus_control_mean_s'] = round(
            res['signal']['mean_stood_s'] - res['control']['mean_stood_s'], 1)
    return res


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('gpx')
    ap.add_argument('--scratch', required=True)
    ap.add_argument('--fixture')
    ap.add_argument('--max-requests', type=int, default=600)
    ap.add_argument('--dry', action='store_true')
    args = ap.parse_args()

    trips, _ = parse_gpx.load(args.gpx)
    client = osrm.Client(os.path.join(args.scratch, 'osrm_cache'), args.max_requests)
    plan = fetch(trips, client, args.dry)
    if args.dry:
        return

    nodes = collect_nodes(plan)
    text = '\n'.join(str(n) for n in sorted(nodes))
    npath = os.path.join(args.scratch, 'nodes_needed.txt')
    if not os.path.exists(npath) or open(npath).read() != text:
        with open(npath, 'w') as f:
            f.write(text)
    osm = None
    osm_path = os.path.join(args.scratch, 'osm_index.json')
    if os.path.exists(osm_path):
        with open(osm_path) as f:
            osm = json.load(f)
        osm['_signals'] = set(osm['signals'])

    cleaned = {'raw_points': sum(t['raw_n'] for t in trips),
               'points': sum(len(t['points']) for t in trips),
               'dup_time': sum(t['clean']['dup_time'] for t in trips),
               'jump': sum(t['clean']['jump'] for t in trips), 'trips': len(trips)}
    rows_all = time_truth(plan)
    rows = [x for x in rows_all if not x['loop']]
    tt = {'loops_excluded': len(rows_all) - len(rows),'all': summarize_err(rows), 'all_moving_only': summarize_err(rows, 'err_move'),
          'driven_path_graph': summarize_err([x for x in rows if x['path_cover'] >= 0.8],
                                             'path_err'),
          'by_part': {}, 'by_band': {},
          'route_vs_driven_graph': None}
    for part in ('утро', 'день', 'вечер', 'ночь'):
        sel = [x for x in rows if x['part'] == part]
        if sel:
            tt['by_part'][part] = summarize_err(sel)
    for band in ('1,5–5 км', '5–10 км', '10–15 км', '15+ км'):
        sel = [x for x in rows if x['band'] == band]
        if sel:
            tt['by_band'][band] = summarize_err(sel)
    cov = [x for x in rows if x['path_cover'] >= 0.9]
    if cov:
        # графовое время пути водителя, дотянутое до полного по доле покрытия
        rel = [x['path_graph_s'] / x['path_cover'] / x['route_s'] - 1 for x in cov]
        tt['node_penalty_share_route'] = q([1 - x['route_edges_s'] / x['route_s'] for x in rows], 0.5)[0]
        tt['route_vs_driven_graph'] = {'n': len(rel), 'median': q(rel, 0.5)[0],
                                       'share_driven_slower_10pct': round(
                                           sum(1 for x in rel if x > 0.1) / len(rel), 3)}
    tt['trip_minutes'] = q([x['t_drive'] / 60 for x in rows], 0.1, 0.5, 0.9)
    tt['moving_share'] = q([x['t_move'] / x['t_full'] for x in rows if x['t_full']], 0.1, 0.5, 0.9)
    tt['route_len_vs_driven'] = q([x['route_m'] / x['length_m'] for x in rows], 0.1, 0.5, 0.9)

    private = []
    ov = path_overlap(plan, osm, private)
    with open(os.path.join(args.scratch, 'divergences_private.json'), 'w') as f:
        json.dump(private, f, ensure_ascii=False, indent=1)

    by, far, total, seqs = noise(plan)
    fx = noise_fixture(by, far, total)
    fx['wald'] = wald(seqs)
    fx['wald']['legacy'] = [legacy_rule(seqs, 50, 4), legacy_rule(seqs, 150, 3),
                            legacy_rule(seqs, 25, 4)]
    if args.fixture:
        with open(args.fixture, 'w') as f:
            json.dump(fx, f, ensure_ascii=False, indent=1)
            f.write('\n')

    summary = {'clean': cleaned, 'requests_used': client._count(), 'osm_classes': bool(osm),
               'time': tt, 'overlap': ov, 'noise': fx, 'arrival': arrival_stats(plan),
               'edges': edge_speeds(plan, osm), 'signals': signal_delays(plan, osm)}
    with open(os.path.join(args.scratch, 'summary.json'), 'w') as f:
        json.dump(summary, f, ensure_ascii=False, indent=1)
    print(json.dumps(summary, ensure_ascii=False, indent=1))


if __name__ == '__main__':
    main()
