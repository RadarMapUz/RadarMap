"""PBF → roads.geojsonl, houses.geojsonl, hwareas.geojsonl (полигоны area:highway).

python extract_pbf.py <in.osm.pbf> <out_dir>
"""
import json
import os
import sys

import osmium

HIGHWAYS = {"motorway", "trunk", "primary", "secondary", "tertiary", "unclassified", "residential",
            "living_street", "service", "motorway_link", "trunk_link", "primary_link", "secondary_link",
            "tertiary_link"}
DRIVE_AREAS = HIGHWAYS | {"road"}


class Handler(osmium.SimpleHandler):
    def __init__(self, out):
        super().__init__()
        self.geo = osmium.geom.GeoJSONFactory()
        self.roads = open(os.path.join(out, "roads.geojsonl"), "w", encoding="utf-8")
        self.houses = open(os.path.join(out, "houses.geojsonl"), "w", encoding="utf-8")
        self.areas = open(os.path.join(out, "hwareas.geojsonl"), "w", encoding="utf-8")
        self.n = {"roads": 0, "houses": 0, "areas": 0}

    def way(self, w):
        hw = w.tags.get("highway")
        if hw not in HIGHWAYS or w.tags.get("area") == "yes" or len(w.nodes) < 2:
            return
        try:
            geom = self.geo.create_linestring(w)
        except Exception:
            return
        props = {t.k: t.v for t in w.tags}
        props["@id"] = w.id
        self.roads.write(json.dumps({"type": "Feature", "properties": props, "geometry": json.loads(geom)},
                                    ensure_ascii=False) + "\n")
        self.n["roads"] += 1

    def area(self, a):
        tags = a.tags
        kind = None
        if tags.get("area:highway") in DRIVE_AREAS:
            kind = "areas"
        elif "building" in tags:
            kind = "houses"
        if not kind:
            return
        try:
            geom = self.geo.create_multipolygon(a)
        except Exception:
            return
        props = {"area:highway": tags.get("area:highway")} if kind == "areas" else {}
        (self.areas if kind == "areas" else self.houses).write(
            json.dumps({"type": "Feature", "properties": props, "geometry": json.loads(geom)}) + "\n")
        self.n[kind] += 1


def main():
    src, out = sys.argv[1], sys.argv[2]
    os.makedirs(out, exist_ok=True)
    h = Handler(out)
    h.apply_file(src, locations=True, idx="flex_mem")
    for f in (h.roads, h.houses, h.areas):
        f.close()
    print(src, h.n, flush=True)


if __name__ == "__main__":
    main()
