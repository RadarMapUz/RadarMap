#!/usr/bin/env python3
"""Классы дорог и светофоры для узлов из ответов OSRM — по локальной выгрузке OSM.

Необязательный шаг: нужен pyosmium (как build_camera_candidates.py). Без него эталон
считается, но классы берутся по графовой скорости, а задержка на светофорах не считается.

  osm_index.py <выгрузка.osm.pbf> <nodes_needed.txt> <osm_index.json>
"""
import json
import sys

MAJOR = {'motorway', 'motorway_link', 'trunk', 'trunk_link', 'primary', 'primary_link',
         'secondary', 'secondary_link'}


def build(pbf, needed):
    import osmium

    pairs, node_cls, signals, sig_xy = {}, {}, set(), {}

    class H(osmium.SimpleHandler):
        def node(self, n):
            if n.id in needed and n.tags.get('highway') == 'traffic_signals':
                signals.add(n.id)
                sig_xy[str(n.id)] = (round(n.location.lat, 6), round(n.location.lon, 6))

        def way(self, w):
            cls = w.tags.get('highway')
            if not cls:
                return
            ids = [nd.ref for nd in w.nodes]
            for a, b in zip(ids, ids[1:]):
                if a in needed and b in needed:
                    pairs[f'{min(a, b)}-{max(a, b)}'] = cls
            for a in ids:
                if a in needed:
                    node_cls.setdefault(a, set()).add(cls)

    H().apply_file(pbf)
    return {'pairs': pairs, 'signals': sorted(signals), 'signal_coords': sig_xy,
            'node_classes': {str(k): sorted(v) for k, v in node_cls.items()}}


if __name__ == '__main__':
    pbf, needed_path, out = sys.argv[1:4]
    with open(needed_path) as f:
        needed = {int(x) for x in f if x.strip()}
    idx = build(pbf, needed)
    with open(out, 'w') as f:
        json.dump(idx, f)
    print(f'пар рёбер {len(idx["pairs"])}, светофоров {len(idx["signals"])}')
