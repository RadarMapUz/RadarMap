//
//  TileReleaseTests.swift
//  RadarMapTests
//
//  Выпуск тайлов по версии и новая карта. Две вещи сразу: телефон и сервер
//  (server/tile_buckets.py) режут индекс на корзины ОДИНАКОВО — иначе тайл
//  искался бы не в той корзине и карта была бы пустой, — и охрана не
//  ослабла: тайл чужого выпуска или неподписанный корень не проходят.
//

import CryptoKit
import XCTest
@testable import RadarMap

final class TileReleaseTests: XCTestCase {

    private let base = URL(string: "https://radarmap.uz/radarmap")!

    /// Ровно в том виде, в каком корень пишет server/tile_buckets.py.
    private let payload = """
    {"bucketZoom":10,"sets":{"mvt":{"buckets":{"708_382":"aa","low":"bb"},"ext":"mvt","path":"mvt","tiles":2},\
    "omt":{"buckets":{"708_382":"cc","low":"dd"},"ext":"pbf","path":"omt","tiles":2}},"version":2610071018}
    """

    private func release() throws -> TileRelease {
        try JSONDecoder().decode(TileRelease.self, from: Data(payload.utf8))
    }

    // MARK: - Контракт с сервером

    func testDecodesServerPayload() throws {
        let release = try release()
        XCTAssertEqual(release.version, 2610071018)
        XCTAssertEqual(release.bucketZoom, 10)
        XCTAssertEqual(release.sets["omt"]?.ext, "pbf")
    }

    func testBucketNamesMatchServer() {
        // Те же значения, что в test_tile_buckets.py.
        XCTAssertEqual(TileRelease.bucket(z: 15, x: 22686, y: 12246, bucketZoom: 10), "708_382")
        XCTAssertEqual(TileRelease.bucket(z: 11, x: 1417, y: 765, bucketZoom: 10), "708_382")
        XCTAssertEqual(TileRelease.bucket(z: 10, x: 708, y: 382, bucketZoom: 10), "708_382")
        XCTAssertEqual(TileRelease.bucket(z: 9, x: 354, y: 191, bucketZoom: 10), "low")
        XCTAssertEqual(TileRelease.bucket(z: 0, x: 0, y: 0, bucketZoom: 10), "low")
    }

    // MARK: - Адреса

    func testParsesReleaseTileURL() throws {
        let url = URL(string: "https://radarmap.uz/radarmap/v/2610071018/mvt/15/22686/12246.mvt")!
        let tile = try XCTUnwrap(TileRelease.parse(url))
        XCTAssertEqual(tile, TileRelease.Tile(version: 2610071018, set: "mvt", z: 15, x: 22686, y: 12246))
        XCTAssertEqual(tile.key, "15/22686/12246")
        XCTAssertEqual(try release().tile(at: url), tile)
    }

    func testLegacyAndForeignURLsAreNotReleaseTiles() throws {
        XCTAssertNil(TileRelease.parse(URL(string: "https://radarmap.uz/radarmap/mvt/15/22686/12246.mvt")!))
        XCTAssertNil(TileRelease.parse(URL(string: "https://radarmap.uz/radarmap/v/1/idx/mvt/708_382.bin")!))
        XCTAssertNil(TileRelease.parse(URL(string: "https://radarmap.uz/radarmap/v/1/mvt/2/9/0.mvt")!),
                     "координата вне сетки зума")
    }

    func testTileOfAnotherReleaseIsRefused() throws {
        // Старый адрес после смены выпуска — не наш тайл: его корзины нет в корне.
        let url = URL(string: "https://radarmap.uz/radarmap/v/1/mvt/15/22686/12246.mvt")!
        XCTAssertNotNil(TileRelease.parse(url))
        XCTAssertNil(try release().tile(at: url))
        let wrongExt = URL(string: "https://radarmap.uz/radarmap/v/2610071018/omt/14/1/1.mvt")!
        XCTAssertNil(try release().tile(at: wrongExt), "расширение задаёт набор")
    }

    func testBucketDigestAndURLs() throws {
        let release = try release()
        let tile = TileRelease.Tile(version: release.version, set: "omt", z: 14, x: 11343, y: 6123)
        let bucket = try XCTUnwrap(release.bucketDigest(for: tile))
        XCTAssertEqual(bucket.name, "708_382")
        XCTAssertEqual(bucket.sha256, "cc")
        XCTAssertEqual(release.bucketURL(base: base, set: "omt", name: bucket.name).absoluteString,
                       "https://radarmap.uz/radarmap/v/2610071018/idx/omt/708_382.bin")
        XCTAssertEqual(release.tilesTemplate(base: base, set: "mvt"),
                       "https://radarmap.uz/radarmap/v/2610071018/mvt/{z}/{x}/{y}.mvt")
        let empty = TileRelease.Tile(version: release.version, set: "omt", z: 14, x: 0, y: 0)
        XCTAssertNil(release.bucketDigest(for: empty), "клетки нет в корне — тайла нет вовсе")
    }

    // MARK: - Корзина

    func testBucketIsAcceptedOnlyWithItsDigest() {
        let index = TileDigestIndex(version: 1, tiles: ["15/1/1": String(repeating: "ab", count: 32)])
        let data = index.serialized()
        let digest = TileReleaseStore.hex(SHA256.hash(data: data))
        XCTAssertNotNil(TileReleaseStore.parse(data, digest: digest))
        XCTAssertNotNil(TileReleaseStore.parse(data, digest: digest.uppercased()))
        XCTAssertNil(TileReleaseStore.parse(data, digest: String(repeating: "0", count: 64)),
                     "подменённая корзина не принимается")
    }

    // MARK: - Подпись корня

    func testRootSignedByOwnerIsAccepted() throws {
        let key = Curve25519.Signing.PrivateKey()
        let data = Data(payload.utf8)
        let envelope = SignedPayload<TileRelease>(payload: data.base64EncodedString(),
                                                  sig: try key.signature(for: data).base64EncodedString())
        let publicKey = key.publicKey.rawRepresentation.base64EncodedString()
        XCTAssertEqual(envelope.verified(publicKeyB64: publicKey)?.version, 2610071018)
    }

    func testUnsignedOrForeignRootIsRejected() throws {
        let data = Data(payload.utf8)
        XCTAssertNil(TileReleaseStore.verify(try JSONEncoder().encode(
            SignedPayload<TileRelease>(payload: data.base64EncodedString(), sig: nil))))
        let stranger = Curve25519.Signing.PrivateKey()
        XCTAssertNil(TileReleaseStore.verify(try JSONEncoder().encode(
            SignedPayload<TileRelease>(payload: data.base64EncodedString(),
                                       sig: try stranger.signature(for: data).base64EncodedString()))),
                     "корень, подписанный не владельцем, не открывает ни одного тайла")
    }

    // MARK: - Сторож

    #if canImport(MapLibre)
    func testGuardFetchesWholeTileEvenOnRevalidation() {
        // Движок переспрашивает протухший тайл с If-None-Match; 304 без тела
        // сторожу нечем проверить — тайл объявлялся неподписанным.
        var request = URLRequest(url: URL(string: "https://radarmap.uz/radarmap/v/1/mvt/15/1/1.mvt")!)
        request.setValue("\"abc\"", forHTTPHeaderField: "If-None-Match")
        request.setValue("Tue, 07 Oct 2026 10:00:00 GMT", forHTTPHeaderField: "If-Modified-Since")
        let own = EngineTileGuard.guardRequest(from: request)
        XCTAssertNil(own.value(forHTTPHeaderField: "If-None-Match"))
        XCTAssertNil(own.value(forHTTPHeaderField: "If-Modified-Since"))
        XCTAssertNotNil(own.value(forHTTPHeaderField: "X-RadarMap-Tile-Guard"))
    }
    #endif

    // MARK: - Новая карта

    private func modernStyle(daylight: Bool, houses: Bool = true) throws -> [String: Any] {
        let json = try XCTUnwrap(EngineModernStyle.json(daylight: daylight, base: base,
                                                        release: try release(), houses: houses))
        return try XCTUnwrap(JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any])
    }

    func testModernStyleIsBundledForBothThemes() throws {
        for daylight in [true, false] {
            let style = try modernStyle(daylight: daylight)
            let text = String(data: try JSONSerialization.data(withJSONObject: style), encoding: .utf8) ?? ""
            XCTAssertFalse(text.contains("{{"), "плейсхолдер остался в стиле")
            XCTAssertNil(style["center"], "камеру ставит приложение, а не стиль")
        }
    }

    func testModernStyleTilesComeFromTheSignedRelease() throws {
        let sources = try XCTUnwrap(try modernStyle(daylight: true)["sources"] as? [String: Any])
        let omt = try XCTUnwrap(sources["openmaptiles"] as? [String: Any])
        let mvt = try XCTUnwrap(sources["radar"] as? [String: Any])
        XCTAssertEqual(omt["tiles"] as? [String], ["https://radarmap.uz/radarmap/v/2610071018/omt/{z}/{x}/{y}.pbf"])
        XCTAssertEqual(mvt["tiles"] as? [String], ["https://radarmap.uz/radarmap/v/2610071018/mvt/{z}/{x}/{y}.mvt"])
        for name in EngineModernStyle.liveSources { XCTAssertNotNil(sources[name], name) }
    }

    func testRouteUnderLabelsAndMarkersOnTop() throws {
        let layers = try XCTUnwrap(try modernStyle(daylight: true)["layers"] as? [[String: Any]])
        let ids = layers.compactMap { $0["id"] as? String }
        XCTAssertEqual(Set(ids).count, ids.count, "id слоёв уникальны")
        let route = try XCTUnwrap(ids.firstIndex(of: "route"))
        let firstLabel = try XCTUnwrap(layers.firstIndex {
            $0["type"] as? String == "symbol" && $0["source"] as? String == "openmaptiles"
        })
        XCTAssertLessThan(route, firstLabel, "маршрут под подписями основы")
        XCTAssertEqual(ids.last, "user-location", "«я» — над всем")
        XCTAssertTrue(ids.contains("camera-icons"))
    }

    /// План 03.12, 6.1: заслонки линии маршрута раскладываются раньше подписей
    /// улиц (движок идёт с верхнего слоя), светофоры — раньше заслонок.
    /// Порядок, который получает движок (11.12): ориентиры раскладываются
    /// раньше подписей улиц и махаллей, но после заслонок маршрута, и карта
    /// при загрузке стиля не опускает их под линию (EngineStopDetail).
    func testOrientationStaysAboveStreetNamesInTheAppStyle() throws {
        for daylight in [true, false] {
            let layers = try XCTUnwrap(try modernStyle(daylight: daylight)["layers"] as? [[String: Any]])
            let ids = layers.compactMap { $0["id"] as? String }
            let streets = try XCTUnwrap(ids.firstIndex(of: "highway-name-major"))
            let districts = try XCTUnwrap(ids.firstIndex(of: "place-other"))
            let guards = try XCTUnwrap(ids.firstIndex(of: EngineModernStyle.routeGuardLayers[0].id))
            let route = try XCTUnwrap(ids.firstIndex(of: "route"))
            for id in ["poi-sight", "poi-landmark", "poi-railway"] {
                let at = try XCTUnwrap(ids.firstIndex(of: id), id)
                XCTAssertGreaterThan(at, streets, "\(id) раньше имён улиц")
                XCTAssertGreaterThan(at, districts, "\(id) раньше махаллей")
                XCTAssertGreaterThan(at, route, "\(id) над линией маршрута")
                XCTAssertLessThan(at, guards, "\(id) уступает заслонкам маршрута")
            }
            for id in MapDetailLayers.orientation {
                XCTAssertFalse(MapDetailLayers.liesUnderRoute(id), "\(id) карта не опускает под маршрут")
            }
            XCTAssertTrue(MapDetailLayers.liesUnderRoute("poi-level-1"), "ряды заведений — под маршрутом, как было")
        }
    }

    func testRouteGuardIsPlacedBeforeStreetLabels() throws {
        for daylight in [true, false] {
            let layers = try XCTUnwrap(try modernStyle(daylight: daylight)["layers"] as? [[String: Any]])
            let ids = layers.compactMap { $0["id"] as? String }
            let streets = try XCTUnwrap(ids.lastIndex { $0.hasPrefix("highway-name") || $0 == "highway-shield" })
            for item in EngineModernStyle.routeGuardLayers {
                let at = try XCTUnwrap(ids.firstIndex(of: item.id))
                XCTAssertGreaterThan(at, streets, "\(item.id) выше подписей улиц")
                let layer = layers[at], layout = try XCTUnwrap(layer["layout"] as? [String: Any])
                XCTAssertEqual(layer["source"] as? String, item.source)
                XCTAssertEqual(layout["symbol-placement"] as? String, "line")
                XCTAssertEqual(layout["icon-image"] as? String, EngineModernStyle.routeGuardImage)
                XCTAssertEqual(layout["icon-ignore-placement"] as? Bool, false, "занимает место")
                XCTAssertEqual(layout["icon-allow-overlap"] as? Bool, true, "цепочка без разрывов")
                XCTAssertNil((layer["paint"] as? [String: Any])?["icon-opacity"], "непрозрачность 0 не раскладывается")
            }
            let guardTop = try XCTUnwrap(ids.firstIndex(of: EngineModernStyle.routeGuardLayers[1].id))
            let route = try XCTUnwrap(ids.firstIndex(of: "route"))
            for signal in EngineModernStyle.signalLayers {
                let at = try XCTUnwrap(ids.firstIndex(of: signal))
                XCTAssertGreaterThan(at, guardTop, "\(signal) раньше заслонки")
                XCTAssertGreaterThan(at, route, "\(signal) над линией маршрута")
            }
            let night = layers.first { $0["id"] as? String == "radar-signal-icon" }?["layout"] as? [String: Any]
            XCTAssertEqual(night?["icon-image"] as? String,
                           daylight ? EngineModernStyle.trafficLightImage : EngineModernStyle.trafficLightNightImage)
            XCTAssertLessThan(try XCTUnwrap(ids.firstIndex(of: EngineModernStyle.routeGuardLayers[0].id)),
                              try XCTUnwrap(ids.firstIndex(of: "camera-icons")), "камеры раскладываются раньше")
        }
    }

    func testLabelsFollowAppLanguage() throws {
        // Подпись — одно имя на языке приложения; узбекская версия берёт
        // name:uz, а без него — местное name (make_style.NAME).
        let ru = try XCTUnwrap(EngineModernStyle.json(daylight: true, base: base,
                                                      release: try release(), houses: true))
        let uz = try XCTUnwrap(EngineModernStyle.json(daylight: true, base: base, release: try release(),
                                                      houses: true, labelLanguage: "uz"))
        XCTAssertTrue(ru.contains("\"name:ru\""))
        XCTAssertFalse(uz.contains("\"name:ru\""))
        XCTAssertTrue(uz.contains("\"name:uz\""))
        XCTAssertFalse(ru.contains("name:latin"), "автотранслитерации в подписях нет")
    }

    func testHousesSwitchRemovesBuildingLayers() throws {
        let with = try XCTUnwrap(try modernStyle(daylight: true, houses: true)["layers"] as? [[String: Any]])
        let without = try XCTUnwrap(try modernStyle(daylight: true, houses: false)["layers"] as? [[String: Any]])
        XCTAssertTrue(with.contains { $0["source-layer"] as? String == "building" })
        XCTAssertFalse(without.contains { $0["source-layer"] as? String == "building" })
    }

    func testPlacesSwitchKeepsFuelAndParking() throws {
        let release = try release()
        func ids(places: Bool) throws -> [String] {
            let json = try XCTUnwrap(EngineModernStyle.json(daylight: true, base: base, release: release,
                                                            houses: true, places: places))
            let style = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any])
            return (style["layers"] as? [[String: Any]] ?? []).compactMap { $0["id"] as? String }
        }
        let with = try ids(places: true), without = try ids(places: false)
        XCTAssertTrue(with.contains { $0.hasPrefix("poi-level") })
        XCTAssertFalse(without.contains { $0.hasPrefix("poi-level") }, "«Места» выключены — кафе и банков нет")
        for driver in ["radar-poi-fuel", "radar-poi-parking"] {
            XCTAssertTrue(with.contains(driver))
            XCTAssertTrue(without.contains(driver), "\(driver) водителю нужен всегда")
        }
    }

    func testCarLandmarksKeepOnlyTheFirstRowHiddenUntilDecided() throws {
        // Р5 (план 29.11): в машине «Места» выключены, но ориентиры есть —
        // первый ряд с фильтром по классам, скрытый до решения политики.
        let json = try XCTUnwrap(EngineModernStyle.json(daylight: true, base: base, release: try release(),
                                                        houses: true, places: false, landmarks: true))
        let style = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any])
        let layers = style["layers"] as? [[String: Any]] ?? []
        let rows = layers.filter { ($0["id"] as? String)?.hasPrefix("poi-level") == true }
        XCTAssertEqual(rows.compactMap { $0["id"] as? String }, [MapDetailLayers.landmarkRow],
                       "второй и третий ряд (кафе, банки) в машину не попадают")
        let row = try XCTUnwrap(rows.first)
        XCTAssertEqual((row["layout"] as? [String: Any])?["visibility"] as? String, "none")
        let filter = try XCTUnwrap(row["filter"])
        XCTAssertFalse(MapDetailLayers.isExpressionFilter(filter), "фильтр шаблона — старой записи, и наш — тоже")
        let text = String(describing: filter)
        XCTAssertTrue(text.contains("place_of_worship") && text.contains("hospital") && text.contains("mall"))
    }

    func testDrivingDropsClutterKeepsWhatDriverNeeds() throws {
        let release = try release()
        func layers(driving: Bool) throws -> [[String: Any]] {
            let json = try XCTUnwrap(EngineModernStyle.json(daylight: true, base: base, release: release,
                                                            houses: true, driving: driving))
            let style = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any])
            return style["layers"] as? [[String: Any]] ?? []
        }
        let parked = try layers(driving: false), driving = try layers(driving: true)
        let parkedIDs = parked.compactMap { $0["id"] as? String }
        let drivingIDs = driving.compactMap { $0["id"] as? String }

        XCTAssertTrue(parkedIDs.contains { $0.hasPrefix("poi-level") })
        XCTAssertTrue(parkedIDs.contains("housenumber"))
        XCTAssertFalse(drivingIDs.contains { $0.hasPrefix("poi-level") }, "в поездке кафе и банков нет")
        for clutter in ["housenumber", "highway-name-path"] {
            XCTAssertFalse(drivingIDs.contains(clutter), "\(clutter) за рулём не читают")
        }
        for needed in ["radar-poi-fuel", "radar-poi-parking", "camera-icons", "route"] {
            XCTAssertTrue(drivingIDs.contains(needed), "\(needed) водителю нужен и в поездке")
        }

        func opacity(_ layers: [[String: Any]]) -> Double? {
            let building = layers.first { $0["id"] as? String == "building-3d" }
            return (building?["paint"] as? [String: Any])?["fill-extrusion-opacity"] as? Double
        }
        // 29.F: объём в поездке непрозрачный — при 0,75 дом просвечивал
        // своими задними стенами. Тише его делает цвет, не прозрачность.
        XCTAssertEqual(opacity(driving), 1.0, "дома в поездке не просвечивают")
        XCTAssertEqual(opacity(parked), 1.0)
    }

    func testDrivingFilterIsPure() {
        XCTAssertTrue(EngineModernStyle.hiddenWhileDriving("poi-level-1"))
        XCTAssertTrue(EngineModernStyle.hiddenWhileDriving("housenumber"))
        XCTAssertTrue(EngineModernStyle.hiddenWhileDriving("highway-name-path"))
        for kept in ["radar-poi-fuel", "radar-poi-parking", "highway-name-major", "camera-icons", "route"] {
            XCTAssertFalse(EngineModernStyle.hiddenWhileDriving(kept), kept)
        }
    }

    // MARK: - Рельеф (docs/plan_relief_2026-12-11.md)

    /// Корень с рельефом — как его пишет tile_buckets.py: у набора свой зум клетки.
    private let reliefPayload = """
    {"bucketZoom":10,"sets":{"dem":{"bucketZoom":7,"buckets":{"87_47":"ee","low":"ff"},"ext":"png","path":"dem","tiles":3},\
    "mvt":{"buckets":{"708_382":"aa","low":"bb"},"ext":"mvt","path":"mvt","tiles":2},\
    "omt":{"buckets":{"708_382":"cc","low":"dd"},"ext":"pbf","path":"omt","tiles":2}},"version":2612110900}
    """

    private func reliefRelease() throws -> TileRelease {
        try JSONDecoder().decode(TileRelease.self, from: Data(reliefPayload.utf8))
    }

    func testOwnBucketZoomOfASet() throws {
        // Те же значения, что в test_tile_buckets.test_bucket_of_with_own_zoom_matches_swift.
        let release = try reliefRelease()
        XCTAssertEqual(release.sets[TileRelease.demSet]?.bucketZoom, 7)
        XCTAssertNil(release.sets["mvt"]?.bucketZoom, "старые наборы — по общей клетке")
        func bucket(_ set: String, _ z: Int, _ x: Int, _ y: Int) -> String? {
            release.bucketDigest(for: TileRelease.Tile(version: release.version, set: set, z: z, x: x, y: y))?.name
        }
        XCTAssertEqual(bucket("dem", 10, 702, 383), "87_47")
        XCTAssertEqual(bucket("dem", 7, 87, 47), "87_47")
        XCTAssertEqual(bucket("dem", 6, 43, 23), "low")
        XCTAssertEqual(bucket("mvt", 15, 22686, 12246), "708_382")
        let url = URL(string: "https://radarmap.uz/radarmap/v/2612110900/dem/10/702/383.png")!
        XCTAssertEqual(release.tile(at: url)?.key, "10/702/383")
        XCTAssertNil(release.tile(at: URL(string: "https://radarmap.uz/radarmap/v/2612110900/dem/10/702/383.webp")!),
                     "расширение задаёт набор")
    }

    #if canImport(MapLibre)
    func testGuardTakesEveryReleaseURL() throws {
        // Чего сторож не взял, движок скачал бы мимо подписи — поэтому любое
        // расширение адреса выпуска идёт к сторожу, а тот сверяет его с корнем.
        for ext in ["png", "webp", "mvt", "pbf", "jpg", "json"] {
            let url = URL(string: "https://radarmap.uz/radarmap/v/2612110900/dem/9/350/190.\(ext)")!
            XCTAssertTrue(EngineTileGuard.canInit(with: URLRequest(url: url)), ext)
        }
        let foreign = URL(string: "https://radarmap.uz/radarmap/v/2612110900/dem/9/350/190.jpg")!
        XCTAssertNil(try reliefRelease().tile(at: foreign), "расширение не того набора сторож отклонит")
    }
    #endif

    private func reliefParts(_ release: TileRelease, daylight: Bool = true,
                             offline: OfflineFiles? = nil) throws -> (source: [String: Any]?, layers: [[String: Any]]) {
        let json = try XCTUnwrap(EngineModernStyle.json(daylight: daylight, base: base, release: release,
                                                        houses: true, offline: offline))
        let style = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any])
        let sources = try XCTUnwrap(style["sources"] as? [String: Any])
        let layers = (style["layers"] as? [[String: Any]] ?? []).filter {
            $0["source"] as? String == EngineModernStyle.reliefSource
        }
        return (sources[EngineModernStyle.reliefSource] as? [String: Any], layers)
    }

    func testReliefOnlyWhenTheReleaseCarriesIt() throws {
        for daylight in [true, false] {
            // Рельеф не опубликован — ни источника, ни слоя: карта как была.
            let plain = try reliefParts(try release(), daylight: daylight)
            XCTAssertNil(plain.source)
            XCTAssertTrue(plain.layers.isEmpty)

            let shaded = try reliefParts(try reliefRelease(), daylight: daylight)
            let source = try XCTUnwrap(shaded.source)
            XCTAssertEqual(source["tiles"] as? [String],
                           ["https://radarmap.uz/radarmap/v/2612110900/dem/{z}/{x}/{y}.png"])
            XCTAssertEqual(source["encoding"] as? String, "terrarium")
            XCTAssertEqual(shaded.layers.compactMap { $0["id"] as? String }, [EngineModernStyle.reliefLayer])
            XCTAssertEqual(shaded.layers.first?["type"] as? String, "hillshade")
        }
    }

    func testReliefSitsUnderRoadsAndLabels() throws {
        let json = try XCTUnwrap(EngineModernStyle.json(daylight: true, base: base, release: try reliefRelease(),
                                                        houses: true))
        let style = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any])
        let layers = try XCTUnwrap(style["layers"] as? [[String: Any]])
        let relief = try XCTUnwrap(layers.firstIndex { $0["id"] as? String == EngineModernStyle.reliefLayer })
        // Сетевая основа: копии слоёв из бандла (seed-…) лежат под всем и рельефом не считаются.
        let base = { (layer: [String: Any]) in layer["source"] as? String == "openmaptiles" }
        let road = try XCTUnwrap(layers.firstIndex { base($0) && $0["source-layer"] as? String == "transportation" })
        let label = try XCTUnwrap(layers.firstIndex { base($0) && $0["type"] as? String == "symbol" })
        XCTAssertLessThan(relief, road)
        XCTAssertLessThan(relief, label)
    }

    func testOfflineRegionDropsRelief() throws {
        // Без связи внутри скачанного региона: в PMTiles рельефа нет, а сеть
        // только множила бы отказы и тревогу «сервер карты недоступен».
        let files = OfflineFiles(omt: URL(fileURLWithPath: "/tmp/r.omt.pmtiles"),
                                 mvt: URL(fileURLWithPath: "/tmp/r.mvt.pmtiles"))
        let parts = try reliefParts(try reliefRelease(), offline: files)
        XCTAssertNil(parts.source)
        XCTAssertTrue(parts.layers.isEmpty)
    }

    func testReliefGoesDarkWhileDrivingAndOnAHotPhone() {
        XCTAssertTrue(EngineModernStyle.hiddenWhileDriving(EngineModernStyle.reliefLayer))
        #if canImport(MapLibre)
        XCTAssertTrue(EngineMapView.Coordinator.hotHiddenLayers.contains(EngineModernStyle.reliefLayer))
        #endif
    }

    func testReleaseWithoutNeededSetFallsBack() throws {
        let partial = try JSONDecoder().decode(TileRelease.self, from: Data("""
        {"bucketZoom":10,"sets":{"mvt":{"buckets":{},"ext":"mvt","path":"mvt"}},"version":1}
        """.utf8))
        XCTAssertNil(EngineModernStyle.json(daylight: true, base: base, release: partial, houses: true),
                     "без основы в выпуске — остаёмся на прежнем стиле")
    }
}
