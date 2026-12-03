#!/usr/bin/env python3
"""Тесты улиц, перекрёстков, местностей и справочника страны (7.1–7.4, 7.13).
Запуск: python3 -m unittest test_search_streets"""
import json
import os
import shutil
import tempfile
import unittest

import build_roads
import search_names as N
import search_streets as T


def line(coords, **properties):
    return {"type": "Feature", "geometry": {"type": "LineString", "coordinates": coords},
            "properties": properties}


def point(lon, lat, **properties):
    return {"type": "Feature", "geometry": {"type": "Point", "coordinates": [lon, lat]},
            "properties": properties}


def square(lon, lat, side, **properties):
    ring = [[lon, lat], [lon + side, lat], [lon + side, lat + side], [lon, lat + side], [lon, lat]]
    return {"type": "Feature", "geometry": {"type": "Polygon", "coordinates": [ring]},
            "properties": properties}


class Base(unittest.TestCase):
    def setUp(self):
        self.work = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.work)

    def write(self, name, features):
        path = os.path.join(self.work, name)
        with open(path, "w", encoding="utf-8") as handle:
            for feature in features:
                handle.write("\x1e" + json.dumps(feature, ensure_ascii=False) + "\n")
        return path

    def build(self, features, addresses=None):
        cells, stats = T.build(self.write("roads.geojsonl", features), addresses or {},
                               build_roads.address_key)
        return cells, stats

    @staticmethod
    def streets(cells):
        return [s for payload in cells.values() for s in payload["streets"]]

    @staticmethod
    def crossings(cells):
        out = []
        for payload in cells.values():
            table = payload["crossings"]["names"]
            for a, b, lat, lon in payload["crossings"]["at"]:
                out.append((table[a][0] + T.CROSS + table[b][0], lat, lon, table[a], table[b]))
        return out


# Навои — с запада на восток, Абая — с юга на север; узел (69.25, 41.30).
NAVOI_W = line([[69.240, 41.300], [69.250, 41.300]], highway="secondary",
               name="Alisher Navoiy ko'chasi", **{"name:ru": "улица Алишера Навои"})
NAVOI_E = line([[69.250, 41.300], [69.260, 41.300]], highway="secondary",
               name="Alisher Navoiy ko'chasi", **{"name:ru": "улица Алишера Навои"})
ABAY = line([[69.250, 41.295], [69.250, 41.300], [69.250, 41.305]], highway="residential",
            name="Abay ko'chasi", **{"name:ru": "улица Абая", "old_name": "Пушкина"})


class StreetTests(Base):
    def test_street_without_houses_is_found(self):
        cells, stats = self.build([NAVOI_W, NAVOI_E, ABAY])
        names = {s["n"]: s for s in self.streets(cells)}
        self.assertEqual(set(names), {"Alisher Navoiy ko'chasi", "Abay ko'chasi"},
                         "улица без домов с адресом — тоже объект поиска")
        abay = names["Abay ko'chasi"]
        self.assertEqual(abay["c"], 6)
        self.assertIn("улица Абая", abay["a"])
        self.assertEqual(abay["o"], ["Пушкина"])
        lat, lon = abay["p"]
        self.assertEqual(lon, 6925000, "точка лежит на самой улице")
        self.assertAlmostEqual(lat, 4130000, delta=10, msg="середина цепочки")
        navoi = names["Alisher Navoiy ko'chasi"]
        self.assertAlmostEqual(navoi["p"][1], 6925000, delta=10, msg="два куска — одна улица, середина общая")
        self.assertEqual(stats["written"], 2)

    def test_street_with_addresses_is_not_repeated(self):
        addresses = build_roads.addresses_by_cell([("Abay ko'chasi", "1", 69.2502, 41.2990),
                                                   ("Abay ko'chasi", "3", 69.2502, 41.2995)])
        cells, stats = self.build([NAVOI_W, NAVOI_E, ABAY], addresses)
        self.assertEqual([s["n"] for s in self.streets(cells)], ["Alisher Navoiy ko'chasi"],
                         "улица с домами уже есть в адресном файле")
        self.assertEqual(stats["covered"], 1)

    def test_namesake_far_from_the_houses_is_another_street(self):
        far = line([[69.40, 41.40], [69.41, 41.40]], highway="residential", name="Abay ko'chasi")
        addresses = build_roads.addresses_by_cell([("Abay ko'chasi", "1", 69.2502, 41.2990)])
        cells, _ = self.build([ABAY, far], addresses)
        streets = self.streets(cells)
        self.assertEqual(len(streets), 1)
        self.assertEqual(streets[0]["p"][1], 6940500, "тёзка в другом районе — своя запись")

    def test_gap_in_osm_is_one_street_but_namesakes_far_apart_are_two(self):
        piece = line([[69.2605, 41.300], [69.270, 41.300]], highway="secondary", name="Alisher Navoiy ko'chasi")
        other = line([[69.40, 41.40], [69.41, 41.40]], highway="secondary", name="Alisher Navoiy ko'chasi")
        cells, _ = self.build([NAVOI_W, NAVOI_E, piece, other])
        self.assertEqual(len(self.streets(cells)), 2, "разрыв 40 м — та же улица; 15 км — другая")

    def test_service_roads_and_links_are_not_streets(self):
        cells, _ = self.build([line([[69.25, 41.30], [69.26, 41.30]], highway="service", name="Korzinka"),
                               line([[69.25, 41.31], [69.26, 41.31]], highway="primary_link", name="Съезд")])
        self.assertEqual(self.streets(cells), [])


class CrossingTests(Base):
    def test_two_streets_give_one_crossing(self):
        # Абая — двумя проезжими частями в 50 м: узлов два, перекрёсток один.
        abay_west = line([[69.2497, 41.295], [69.2497, 41.300], [69.2497, 41.305]], highway="tertiary",
                         name="Abay ko'chasi", **{"name:ru": "улица Абая"})
        abay_east = line([[69.2503, 41.305], [69.2503, 41.300], [69.2503, 41.295]], highway="tertiary",
                         name="Abay ko'chasi", **{"name:ru": "улица Абая"})
        navoi = line([[69.240, 41.300], [69.2497, 41.300], [69.2503, 41.300], [69.260, 41.300]],
                     highway="secondary", name="Alisher Navoiy ko'chasi", **{"name:ru": "улица Алишера Навои"})
        cells, stats = self.build([abay_west, abay_east, navoi])
        found = self.crossings(cells)
        self.assertEqual(len(found), 1, found)
        name, lat, lon, first, second = found[0]
        self.assertEqual(name, "Alisher Navoiy × Abay", "главная улица первой, без «ko'chasi»")
        self.assertEqual(first, ["Alisher Navoiy", "Алишера Навои"])
        self.assertEqual(second, ["Abay", "Абая"])
        self.assertEqual(lat, 4130000)
        self.assertEqual(stats["crossings"], 1)

    def test_minor_streets_without_houses_do_not_cross(self):
        one = line([[69.25, 41.295], [69.25, 41.30], [69.25, 41.305]], highway="living_street", name="Kukcha")
        two = line([[69.245, 41.30], [69.25, 41.30], [69.255, 41.30]], highway="living_street", name="Chorsu")
        cells, _ = self.build([one, two])
        self.assertEqual(self.crossings(cells), [])
        addresses = build_roads.addresses_by_cell(
            [("Kukcha", str(n), 69.2501, 41.296 + n * 0.0005) for n in range(3)]
            + [("Chorsu", str(n), 69.246 + n * 0.0005, 41.3001) for n in range(3)])
        cells, _ = self.build([one, two], addresses)
        self.assertEqual(len(self.crossings(cells)), 1, "у обеих по три дома с адресом")

    def test_street_and_its_own_passage_are_not_a_crossing(self):
        main = line([[69.24, 41.30], [69.25, 41.30], [69.26, 41.30]], highway="tertiary", name="Munis ko'chasi")
        side = line([[69.25, 41.30], [69.25, 41.31]], highway="tertiary", name="Munis 3-o'tish ko'chasi")
        typo = line([[69.25, 41.29], [69.25, 41.30]], highway="tertiary", name="Munis ko'chas")
        cells, _ = self.build([main, side, typo])
        self.assertEqual(self.crossings(cells), [])


class VenueAndLocalityTests(Base):
    def test_new_kinds_and_brand_in_names(self):
        path = self.write("v.geojsonl", [
            square(69.25, 41.30, 0.002, shop="mall", name="Mega Planet", brand="Mega Planet",
                   **{"name:ru": "Мега Планет", "brand:ru": "Мега Планет"}),
            point(69.26, 41.30, shop="supermarket", name="Супермаркет №12", brand="Korzinka"),
            point(69.27, 41.30, amenity="marketplace", name="Чорсу базар"),
            point(69.28, 41.30, amenity="clinic", name="Семейная поликлиника №36"),
            point(69.29, 41.30, amenity="college", name="Колледж"),
            point(69.30, 41.30, office="government", name="Хокимият"),
            point(69.31, 41.30, railway="station", name="Ташкент-Пассажирский"),
            point(69.32, 41.30, railway="station", station="subway", name="Новза"),
            point(69.33, 41.30, railway="station", usage="freight", name="Товарная"),
            point(69.34, 41.30, aeroway="aerodrome", iata="TAS", name="Ташкент"),
            point(69.35, 41.30, aeroway="aerodrome", name="Аэроклуб"),
            point(69.36, 41.30, amenity="bus_station", name="Автовокзал"),
        ])
        rows = {row[1]: row for row in build_roads.collect_venues(path)}
        self.assertEqual(rows["Мега Планет"][0], 16)
        self.assertEqual(rows["Супермаркет №12"][4], ["Korzinka"], "бренд — в другие имена")
        self.assertEqual([rows[n][0] for n in ("Чорсу базар", "Семейная поликлиника №36", "Колледж",
                                               "Хокимият", "Ташкент-Пассажирский", "Новза", "Ташкент",
                                               "Автовокзал")],
                         [17, 18, 19, 20, 21, 14, 22, 21])
        self.assertNotIn("Товарная", rows)
        self.assertNotIn("Аэроклуб", rows, "аэродром без IATA — не аэропорт")

    def test_localities_are_kind_15(self):
        path = self.write("l.geojsonl", [
            square(69.20, 41.30, 0.01, landuse="residential", name="Чиланзар-13"),
            square(69.22, 41.30, 0.01, landuse="residential"),
            square(69.24, 41.30, 0.01, boundary="administrative", admin_level="8", name="Кукча махалля"),
            square(69.26, 41.30, 0.01, boundary="administrative", admin_level="4", name="Ташкентская область"),
            point(69.28, 41.30, place="neighbourhood", name="Богкуча (Ц-27)"),
            point(69.29, 41.30, place="quarter", name="Юнусабад-4"),
        ])
        rows = {row[1]: row for row in build_roads.collect_venues(path, places=True)}
        self.assertEqual(set(rows), {"Чиланзар-13", "Кукча махалля", "Богкуча (Ц-27)", "Юнусабад-4"})
        self.assertTrue(all(row[0] == N.VENUE_PLACE for row in rows.values()))
        self.assertEqual(rows["Богкуча (Ц-27)"][4], ["Ц-27"], "скобки места — нынешнее имя, не старое")

    def test_node_and_outline_from_two_files_are_one(self):
        places = self.write("p.geojsonl", [point(69.245, 41.305, place="neighbourhood", name="Кукча махалля")])
        localities = self.write("l.geojsonl", [square(69.24, 41.30, 0.01, boundary="administrative",
                                                      admin_level="8", name="Кукча махалля")])
        rows = build_roads.collect_venues([places, localities], places=True)
        self.assertEqual([(r[1], r[2], r[3]) for r in rows], [("Кукча махалля", 69.245, 41.305)])


class CountryTests(Base):
    def test_cities_first_and_under_budget(self):
        features = [point(66.97, 39.65, place="city", name="Samarqand", **{"name:ru": "Самарканд"})]
        # Синтетика страны: десятки тысяч посёлков и кишлаков с длинными именами.
        for n in range(20000):
            features.append(point(60 + n * 0.0005, 40, place="town" if n % 2 else "village",
                                  population="5000", name=f"Посёлок номер {n} с длинным именем",
                                  **{"name:en": f"Settlement number {n}", "name:uz": f"Qishloq {n}"}))
        venues = [(22, "Ташкент", 69.28, 41.26, ["Toshkent"], []), (16, "Мега Планет", 69.24, 41.36),
                  (18, "Больница", 69.25, 41.30)]
        payload = build_roads.country_directory(self.write("p.geojsonl", features), venues)
        blob = json.dumps(payload, separators=(",", ":"), ensure_ascii=False).encode()
        self.assertLessEqual(len(blob), build_roads.COUNTRY_MAX_BYTES)
        rows = payload["venues"]
        self.assertEqual(rows[0][:2], [15, "Самарканд"])
        self.assertEqual(rows[1][:2], [22, "Ташкент"])
        self.assertNotIn(18, {row[0] for row in rows}, "больница — не объект страны")
        self.assertEqual(rows[-1][0], 15, "не влезло — режется хвост: кишлаки и посёлки, не аэропорт")
        small = build_roads.country_directory(self.write("q.geojsonl", features[:1]), venues)["venues"]
        self.assertEqual([row[0] for row in small], [15, 22, 16])

    def test_small_villages_stay_in_their_cell(self):
        path = self.write("p.geojsonl", [
            point(69.0, 41.0, place="village", name="Малый", population="300"),
            point(69.1, 41.0, place="village", name="Без числа"),
            point(69.2, 41.0, place="town", name="Посёлок"),
        ])
        names = [row[1] for row in build_roads.country_directory(path, [])["venues"]]
        self.assertEqual(names, ["Посёлок"])


class FormatTests(Base):
    """7.13: старые сборки читают прежние файлы — новые лежат под новыми
    ключами того же индекса, версия индекса прежняя."""

    def test_new_files_are_new_keys_and_old_files_are_byte_identical(self):
        road = (5, 0, [(69.24, 41.30), (69.26, 41.30)], "Navoiy")
        addresses = build_roads.addresses_by_cell([("Navoiy", "1", 69.25, 41.30)])
        venues = build_roads.venues_by_cell([(1, "A", 69.25, 41.30)])
        streets = {"262_498": {"version": 1, "streets": [{"n": "Abay", "p": [4130000, 6925000], "c": 6}],
                               "crossings": {"names": [], "at": []}}}
        country = {"version": 1, "venues": [[15, "Самарканд", 3965000, 6697000]]}
        old_dir, new_dir = os.path.join(self.work, "old"), os.path.join(self.work, "new")
        _, before = build_roads.write_tiles([road], old_dir, addresses=addresses, venues=venues, surface=False)
        _, after = build_roads.write_tiles([road], new_dir, addresses=addresses, venues=venues, surface=False,
                                           streets=streets, country=country)
        self.assertEqual(set(after) - set(before), {"262_498_u", build_roads.COUNTRY_KEY})
        for key in before:
            self.assertEqual(before[key], after[key], key)
        with open(os.path.join(new_dir, "index_payload_v2.json")) as handle:
            index = json.load(handle)
        self.assertEqual(index["version"], 2, "версию индекса не поднимаем — старые сборки её отвергли бы")
        self.assertTrue(os.path.exists(os.path.join(new_dir, "road2_search_country.json")))
        self.assertTrue(os.path.exists(os.path.join(new_dir, "road2_262_498_u.json")))

    def test_venue_rows_of_new_kinds_keep_four_leading_fields(self):
        cells = build_roads.venues_by_cell([(16, "Мега Планет", 69.24, 41.36, ["Mega Planet"], [])])
        row = next(iter(cells.values()))["venues"][0]
        self.assertEqual(row[:4], [16, "Мега Планет", 4136000, 6924000])


if __name__ == "__main__":
    unittest.main()
