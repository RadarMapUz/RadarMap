#!/usr/bin/env python3
"""mbtiles (Planetiler, схема OpenMapTiles) → каталог z/x/y.pbf + индекс sha256.

Индекс той же формы, что mvt_index нашей карты — {"version": 1, "tiles":
{"z/x/y": {"sha256", "bytes"}}}, — и подписывается тем же ключом владельца:
телефон (EngineTileGuard) пропускает к движку только тайл, чей sha совпал с
подписанным индексом. Взломанный сервер не нарисует водителю своих дорог.

Тайлы пишутся РАСПАКОВАННЫМИ: sha считается по телу, которое видит телефон,
а URLSession распаковывает gzip сам. Сжимает при отдаче nginx.

Тайлам z14 по дороге дописывается назначение домов (building_use.py, 30.A):
больница, школа, магазин, промзона, храм — стиль красит их своим оттенком.
Экстракт домов (--houses, тот же houses.geojsonl, что у сборки дорог) даёт
назначение по тегам самого здания; без него — по заведениям и территориям
внутри тайла.

    python3 server/omt/export_mbtiles.py uz.mbtiles out_dir \
        [--houses houses.geojsonl] [--extra-buildings gba.geojsonl.gz ...]
"""
import gzip
import hashlib
import json
import os
import sqlite3
import sys

import building_use
import extra_buildings as eb


def z14_tiles(mbtiles):
    """Множество координат XYZ (x, y) тайлов z14 в mbtiles."""
    conn = sqlite3.connect(mbtiles)
    try:
        zoom = building_use.ZOOM
        flip = (1 << zoom) - 1
        return {(col, flip - row) for col, row in conn.execute(
            "SELECT tile_column, tile_row FROM tiles WHERE zoom_level = ?", (zoom,))}
    finally:
        conn.close()


def export(mbtiles, out_dir, footprints=None, extra=None):
    conn = sqlite3.connect(mbtiles)
    index = {}
    tagged = 0
    try:
        for zoom, column, row, data in conn.execute(
                "SELECT zoom_level, tile_column, tile_row, tile_data FROM tiles "
                "ORDER BY zoom_level, tile_column, tile_row"):
            y = (1 << zoom) - 1 - row           # mbtiles хранит TMS, наружу — XYZ
            body = gzip.decompress(data) if data[:2] == b"\x1f\x8b" else data
            if zoom == building_use.ZOOM:
                if extra is not None:
                    body = extra.merge_tile(body, column, y)
                new = building_use.tag_tile(body, column, y, footprints)
                tagged += new != body
                body = new
            folder = os.path.join(out_dir, "omt", str(zoom), str(column))
            os.makedirs(folder, exist_ok=True)
            with open(os.path.join(folder, f"{y}.pbf"), "wb") as handle:
                handle.write(body)
            index[f"{zoom}/{column}/{y}"] = {"sha256": hashlib.sha256(body).hexdigest(),
                                            "bytes": len(body)}
        meta = dict(conn.execute("SELECT name, value FROM metadata"))
    finally:
        conn.close()
    payload = json.dumps({"version": 1, "tiles": index,
                          "minzoom": int(meta.get("minzoom", 0)),
                          "maxzoom": int(meta.get("maxzoom", 14))},
                         separators=(",", ":"), sort_keys=True).encode()
    with open(os.path.join(out_dir, "omt_index_payload.json"), "wb") as handle:
        handle.write(payload)
    export.tagged = tagged
    return index


if __name__ == "__main__":
    houses = sys.argv[sys.argv.index("--houses") + 1] if "--houses" in sys.argv else None
    extra_paths = [sys.argv[i + 1] for i, a in enumerate(sys.argv[:-1]) if a == "--extra-buildings"]
    footprints = building_use.load_footprints(houses)
    extra = None
    if extra_paths:
        extra = eb.load_extra_buildings(extra_paths, tile_filter=z14_tiles(sys.argv[1]))
    made = export(sys.argv[1], sys.argv[2], footprints, extra=extra)
    extra_note = ""
    if extra is not None:
        extra_note = (f"; доп. дома: загружено {extra.loaded}, добавлено {extra.buildings_added} "
                      f"(тайлов {extra.tiles_modified}, пропущено OSM {extra.skipped_osm}, "
                      f"вода {extra.skipped_water}, мелкие {extra.skipped_small})")
    print(f"тайлов {len(made)}, {sum(m['bytes'] for m in made.values()) / 1e6:.1f} МБ; "
          f"дома по назначению: контуров OSM {footprints.count}, тайлов z{building_use.ZOOM} {export.tagged}{extra_note}")
