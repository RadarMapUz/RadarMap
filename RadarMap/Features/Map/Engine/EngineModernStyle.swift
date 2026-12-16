//
//  EngineModernStyle.swift
//  RadarMap
//
//  Новая карта: основа OpenMapTiles и наши слои дороги — стилем из бандла.
//
//  Стиль генерирует server/omt/make_style.py --app (тот же, что видит панель
//  и превью), а test_make_style сверяет, что в бандле лежит ровно он: забыть
//  перегенерировать — красный тест, а не старая карта у водителя.
//
//  Стиль ВШИТ, а не качается: это цвета и порядок слоёв, и молча применять
//  неподписанное с сервера правило 19 не позволяет. С сервера приходят только
//  тайлы — по адресам выпуска (TileRelease), и каждый проходит сторожа.
//
//  Поверх основы — живые слои приложения из EngineMapStyle: маршрут над
//  дорогой и под подписями, камеры и «я» над всем.
//
//  Без выпуска на сервере и на диске (или если стиль не собрался) экран
//  остаётся на прежнем стиле EngineMapStyle.
//

import Foundation
import os

nonisolated enum EngineModernStyle {

    static let lightResource = "map_style_light"
    static let darkResource = "map_style_dark"

    /// Рельеф (docs/plan_relief_2026-12-11.md) — имена из make_style
    /// (RELIEF_SOURCE, RELIEF_LAYER). Тень гор нужна на обзоре: в поездке и на
    /// горячем телефоне слой гаснет, и движок не качает его тайлы.
    static let reliefSource = "relief"
    static let reliefLayer = "radar-hillshade"

    /// Свои источники приложения — пустые при сборке, наполняются на тике.
    static let liveSources = ["cameras", "route", "traveled", "maneuver", "traffic", "route-traffic",
                              "route-near", "route-arrows", "route-connector", "route-camera-zone",
                              "position", "marks", "road-events", "cng-status", "hotspots", "tripod-places", "camera-label",
                              "curb-zones",
                              EngineMapStyle.jamLabelSource]

    /// Готовые стили по набору входов. Сборка — это чтение и разбор 214 КБ
    /// шаблона, правка слоёв и сериализация обратно, и шла она на главном
    /// потоке при КАЖДОЙ смене: тема, «в поездке» на старте и в конце,
    /// дома, места. Входов немного, и они повторяются — второй раз стиль
    /// берётся готовым. Неудача не кэшируется: битый выпуск может починиться.
    private static let cache = OSAllocatedUnfairLock<[String: String]>(initialState: [:])

    /// Стиль новой карты. nil — ресурса нет, он битый или в выпуске нет
    /// нужного набора: тогда вызывающий остаётся на прежнем стиле.
    static func json(daylight: Bool, base: URL, release: TileRelease,
                     houses: Bool, places: Bool = true, landmarks: Bool = false, driving: Bool = false,
                     offline: OfflineFiles? = nil,
                     labelLanguage: String = "ru", bundle: Bundle = .main) -> String? {
        let key = [String(daylight), base.absoluteString,
                   release.tilesTemplate(base: base, set: "omt") ?? "-",
                   release.tilesTemplate(base: base, set: "mvt") ?? "-",
                   release.tilesTemplate(base: base, set: TileRelease.demSet) ?? "-",
                   String(houses), String(places), String(landmarks), String(driving),
                   offline.map { $0.omt.absoluteString + " " + $0.mvt.absoluteString } ?? "-",
                   labelLanguage, bundle.bundlePath].joined(separator: "\u{1F}")
        if let hit = cache.withLock({ $0[key] }) { return hit }
        guard let built = build(daylight: daylight, base: base, release: release, houses: houses,
                                places: places, landmarks: landmarks, driving: driving, offline: offline,
                                labelLanguage: labelLanguage, bundle: bundle) else { return nil }
        cache.withLock { store in
            if store.count >= AppConfig.engineStyleCacheLimit { store.removeAll() }
            store[key] = built
        }
        return built
    }

    private static func build(daylight: Bool, base: URL, release: TileRelease,
                              houses: Bool, places: Bool, landmarks: Bool, driving: Bool,
                              offline: OfflineFiles?, labelLanguage: String,
                              bundle: Bundle) -> String? {
        guard var style = template(daylight: daylight, base: base, language: labelLanguage, bundle: bundle),
              var sources = style["sources"] as? [String: Any],
              var layers = style["layers"] as? [[String: Any]],
              let omt = release.tilesTemplate(base: base, set: "omt"),
              let mvt = release.tilesTemplate(base: base, set: "mvt") else { return nil }

        // Адреса тайлов — из подписанного корня, а не из шаблона: путь и
        // расширение набора задаёт выпуск.
        for (name, tiles) in [("openmaptiles", omt), ("radar", mvt)] {
            guard var source = sources[name] as? [String: Any] else { return nil }
            source["tiles"] = [tiles]
            sources[name] = source
        }
        // Рельеф — из подписанного корня и только с сетью. Набора «dem» в
        // выпуске нет (не опубликован) или карта идёт из скачанного региона —
        // ни источника, ни слоя: карта ровно как до рельефа, без запросов,
        // ошибок и серых клеток.
        let relief = offline == nil ? release.tilesTemplate(base: base, set: TileRelease.demSet) : nil
        if let relief, var source = sources[reliefSource] as? [String: Any] {
            source["tiles"] = [relief]
            sources[reliefSource] = source
        } else {
            sources[reliefSource] = nil
            layers.removeAll { $0["source"] as? String == reliefSource }
        }
        // Без связи внутри скачанного региона — локальные файлы PMTiles.
        // Они проверены sha256 при скачивании (OfflineMapService), поэтому
        // сторож тайлов здесь не нужен: чтение идёт с диска, не из сети.
        if let offline {
            for (name, file) in [("openmaptiles", offline.omt), ("radar", offline.mvt)] {
                guard var source = sources[name] as? [String: Any] else { return nil }
                source["tiles"] = nil
                source["url"] = "pmtiles://" + file.absoluteString
                sources[name] = source
            }
        }
        for (name, source) in EngineMapStyle.liveSources() { sources[name] = source }
        // Обзорная основа из бандла — под сетевой: карта не белая, пока идут
        // тайлы (первый запуск, слабая сеть). У скачанного региона своя основа.
        let seed = offline == nil ? seedURL(bundle: bundle) : nil
        if let seed { sources[seedSource] = ["type": "vector", "url": "pmtiles://" + seed.absoluteString] }
        style["sources"] = sources

        // Камеру ставит приложение. Положение из стиля при загрузке дёрнуло
        // бы карту в центр Ташкента на кадр.
        for key in ["center", "zoom", "bearing", "pitch"] { style[key] = nil }

        // Дома — тумблер, общий со схемой: выключенный слой не попадает в стиль
        // вовсе, и движок перестаёт за ним ходить.
        if !houses {
            layers.removeAll { layer in
                let sourceLayer = layer["source-layer"] as? String
                return sourceLayer == "building" || sourceLayer == "houses"
            }
        }

        // «Места» — общие POI (кафе, банки, магазины). Заправки и парковки
        // остаются всегда: это то, что водитель ищет на карте.
        // Машина (Р5, план 29.11): без «Мест», но с ориентирами — первый ряд
        // только мечеть, больница, торговый центр, скрытый до решения.
        if !places {
            layers = layers.compactMap { layer in
                guard let id = layer["id"] as? String, id.hasPrefix("poi-level") else { return layer }
                return landmarks && id == MapDetailLayers.landmarkRow ? MapDetailLayers.landmarkLayer(layer) : nil
            }
        } else if landmarks,
                  let row = layers.firstIndex(where: { $0["id"] as? String == MapDetailLayers.landmarkRow }) {
            // Телефон с «Местами» (план 16.12, Ж): на ходу ряды заведений гаснут,
            // а ориентиры — копией первого ряда с фильтром машины; видимость —
            // по решению (MapDetailPolicy.Decision.tripLandmarks). Значки набора —
            // как у машины, без лестницы: ориентир нужен и вдали.
            var own = PoiClassIcons.withOwnIcons(MapDetailLayers.landmarkLayer(layers[row]), daylight: daylight,
                                                 ladder: false)
            own["id"] = MapDetailLayers.tripLandmarks
            layers.insert(own, at: row + 1)
        }

        // В поездке — как у навигаторов: на ходу читают дорогу, а не вывески.
        if driving { layers = drivingLayers(layers) }

        // Светофор — свой значок приложения (EngineMapView.trafficLightIcon).
        // Подменять картинку «traffic-light» спрайта нельзя: спрайт выпуска
        // приходит с сервера ПОСЛЕ загрузки стиля и перезаписывает её обратно
        // (снимки 12.10 — огни остались цветными). Своё имя спрайту не
        // перебить.
        layers = layers.map { Self.ownTrafficLight($0, daylight: daylight) }
        // Лежачий и плашка указателя — тоже свои (RoadSignArt): ставятся набором темы.
        layers = layers.map(Self.ownRoadSigns)
        // АЗС и парковка — значками набора (EnginePlaceIcons, план 4.7).
        layers = layers.map(Self.ownPlaceIcons)
        // Места основы — значки набора стилем Б и лестница по зуму вместо
        // «{class}_11» спрайта (этап 5 плана 09.12). Ориентиры машины без «Мест» —
        // без лестницы: подпись ориентира в машине нужна и вдали.
        let ladder = places || !landmarks
        layers = layers.map { PoiClassIcons.withOwnIcons($0, daylight: daylight, ladder: ladder) }

        if seed != nil { layers = withSeed(layers, daylight: daylight) }

        // Маршрут — над дорогой и разметкой, под подписями основы.
        let labels = layers.firstIndex {
            $0["type"] as? String == "symbol" && $0["source"] as? String == "openmaptiles"
        } ?? layers.count
        layers.insert(contentsOf: EngineMapStyle.routeLayers(daylight: daylight), at: labels)
        layers = withRouteLabelGuard(layers)

        layers += EngineMapStyle.markerLayers(label: daylight ? Self.labelHex.day : Self.labelHex.night,
                                              halo: daylight ? Self.haloHex.day : Self.haloHex.night)
        style["layers"] = layers

        let data: Data
        do {
            data = try JSONSerialization.data(withJSONObject: style)
        } catch {
            Log.app.error("стиль новой карты не сериализовался: \(error.localizedDescription, privacy: .public)")
            return nil
        }
        guard let text = String(data: data, encoding: .utf8) else { return nil }
        return text
    }

    /// Подпись у камеры («400 м» в машине) — тоном подписей и ореолом самой
    /// новой карты (make_style.PALETTES label/halo, «Б — Чистый», 28.A).
    /// Тона схемы (MapPalette) сюда не подходят: её дневная земля — тёплый
    /// серый, и ореол лежал бы серой заплаткой на светлой карте.
    /// test_palette_check сверяет эти числа с генератором стиля.
    static let labelHex = (day: "#2d3036", night: "#e6e9ee")
    static let haloHex = (day: "#ffffff", night: "#16181c")

    // MARK: - Обзорная основа из бандла

    /// План 13.11, решение 5: на первом запуске карта 15–30 с была белой, пока
    /// не придут тайлы. В бандле — OMT страны z0–9 и Ташкента z10–12
    /// (server/omt/build_seed.py, < 10 МБ); её копии слоёв земли, воды и
    /// дорог лежат сразу над фоном, под всей сетевой основой, и прячутся под
    /// ней, как только она придёт. Подписей нет — их не растянуть с z12.
    static let seedSource = "seed"
    static let seedResource = "omt_seed"
    /// Выше — камера поездки (z17+), там основа не нужна, а растянутый z12
    /// только тратил бы кадр.
    static let seedMaxZoom = 16.5
    static let seedGround: Set<String> = ["landcover-wood", "landcover-grass", "landcover-grass-park", "water",
                                          "waterway-river", "waterway-stream-canal"]
    static let seedRoads: Set<String> = ["highway-motorway", "highway-trunk", "highway-primary",
                                         "highway-secondary-tertiary", "highway-minor"]
    /// Дороги основы из бандла выше `seedMaxZoom` — тонкой осью, пикселей
    /// (от, до) к z20. Сервер недоступен (07.12: VPS не отвечал), сетевой
    /// основы и наших лент нет — на масштабе поездки CarPlay показывал одни
    /// дома без единой дороги. Ось уже ленты, и под нашим полотном её не видно.
    static let seedNearRoadWidth = (from: 2.0, to: 4.0)

    static func seedURL(bundle: Bundle) -> URL? {
        if let url = bundle.url(forResource: seedResource, withExtension: "pmtiles")
            ?? bundle.url(forResource: seedResource, withExtension: "pmtiles", subdirectory: "MapSeed") {
            return url
        }
        // Нет файла в бандле — карта работает, но на первом запуске снова белая.
        Log.app.error("Обзорная основа \(seedResource, privacy: .public).pmtiles не найдена в бандле")
        return nil
    }

    /// Копии слоёв основы на источнике `seed`, сразу над фоном. Днём дорога
    /// берёт цвет своей каймы: белая линия на светлой земле без каймы не видна,
    /// а сама кайма шире нашей ленты и торчала бы из-под неё (FALLBACK_SHARE).
    static func withSeed(_ layers: [[String: Any]], daylight: Bool) -> [[String: Any]] {
        var casings: [String: Any] = [:]
        for layer in layers {
            guard let id = layer["id"] as? String, id.hasSuffix("-casing"),
                  let colour = (layer["paint"] as? [String: Any])?["line-color"] else { continue }
            casings[String(id.dropLast("-casing".count))] = colour
        }
        var seeds: [[String: Any]] = []
        for layer in layers {
            guard let id = layer["id"] as? String, layer["source"] as? String == "openmaptiles",
                  seedGround.contains(id) || seedRoads.contains(id) else { continue }
            var copy = layer
            copy["id"] = "seed-" + id
            copy["source"] = seedSource
            let maxZoom = (layer["maxzoom"] as? NSNumber)?.doubleValue ?? seedMaxZoom
            copy["maxzoom"] = min(maxZoom, seedMaxZoom)
            if daylight, seedRoads.contains(id), let colour = casings[id],
               var paint = copy["paint"] as? [String: Any] {
                paint["line-color"] = colour
                copy["paint"] = paint
            }
            seeds.append(copy)
        }
        seeds += seeds.compactMap(nearSeedRoad)
        let at = layers.firstIndex { $0["id"] as? String == "background" }.map { $0 + 1 } ?? 0
        var out = layers
        out.insert(contentsOf: seeds, at: at)
        return out
    }

    /// Продолжение дороги основы выше `seedMaxZoom`: та же линия тонкой осью.
    static func nearSeedRoad(_ seed: [String: Any]) -> [String: Any]? {
        guard let id = seed["id"] as? String, seedRoads.contains(String(id.dropFirst("seed-".count))),
              let colour = (seed["paint"] as? [String: Any])?["line-color"] else { return nil }
        var near = seed
        near["id"] = id + "-near"
        near["minzoom"] = seedMaxZoom
        near["maxzoom"] = nil
        near["paint"] = ["line-color": colour, "line-opacity": 1,
                         "line-width": ["interpolate", ["linear"], ["zoom"],
                                        seedMaxZoom, seedNearRoadWidth.from, 20, seedNearRoadWidth.to]] as [String: Any]
        return near
    }

    static let trafficLightImage = "radar-traffic-light"
    /// Ночью — светлый корпус (план 03.12, 5.4): графит на тёмной карте пропадал.
    static let trafficLightNightImage = "radar-traffic-light-n"

    static func ownTrafficLight(_ layer: [String: Any], daylight: Bool = true) -> [String: Any] {
        guard var layout = layer["layout"] as? [String: Any],
              layout["icon-image"] as? String == "traffic-light" else { return layer }
        var own = layer
        layout["icon-image"] = daylight ? trafficLightImage : trafficLightNightImage
        // Значок 14×30 pt на z16 и плавный рост к z18 (владелец, 09.12).
        layout["icon-size"] = ["interpolate", ["linear"], ["zoom"],
                               AppConfig.signalGrowFromZoom, 1.0,
                               AppConfig.signalGrowToZoom, AppConfig.signalGrowScale]
        // Значок должен занимать место в collision index: иначе соседние
        // светофоры накладываются друг на друга на дальнем масштабе.
        layout["icon-allow-overlap"] = false
        layout["icon-ignore-placement"] = false
        // Значок узла (обзор до 16,5): с 15,5, как в машине, и сбоку от центра
        // перекрёстка — машина у перекрёстка его не закрывает (10.12).
        if layer["id"] as? String == signalNodeLayer {
            own["minzoom"] = AppConfig.signalNodeMinZoom
            layout["icon-anchor"] = "bottom-left"
            layout["icon-offset"] = [AppConfig.signalNodeOffsetPoints.dx, AppConfig.signalNodeOffsetPoints.dy]
        }
        own["layout"] = layout
        return own
    }

    static func ownRoadSigns(_ layer: [String: Any]) -> [String: Any] {
        guard var layout = layer["layout"] as? [String: Any], let name = layout["icon-image"] as? String,
              let own = RoadSignArt.ownNames[name] else { return layer }
        var out = layer
        layout["icon-image"] = own
        out["layout"] = layout
        return out
    }

    // MARK: - Подписи не на линии маршрута (план 03.12, 6.1)

    static let routeGuardImage = "radar-route-guard"
    /// Заслонки на обоих источниках линии: остаток и окно у машины (RouteCut).
    static let routeGuardLayers = [(id: "route-label-guard", source: "route"),
                                   (id: "route-near-label-guard", source: EngineMapStyle.routeNearSource)]
    static let signalNodeLayer = "radar-signal-node"
    static let signalLayers = ["radar-signal-icon", signalNodeLayer]

    /// Прозрачные значки вдоль линии маршрута шириной с линию и каймой. Движок
    /// раскладывает символы сверху вниз по слоям (Placement::placeLayers идёт
    /// с конца списка), поэтому заслонки стоят над подписями улиц: те ставятся
    /// позже и обходят линию, как обходят значок камеры. Сами заслонки не
    /// уступают никому (allow-overlap: соседние в цепочке касаются друг друга).
    static func routeLabelGuard(id: String, source: String) -> [String: Any] {
        let side = AppConfig.routeLabelGuardPoints
        let width = EngineMapStyle.routeWidth(extra: 3)
        var size: [Any] = Array(width.prefix(3))
        var spacing: [Any] = Array(width.prefix(3))
        for pair in stride(from: 3, to: width.count - 1, by: 2) {
            guard let zoom = (width[pair] as? NSNumber)?.doubleValue,
                  let points = (width[pair + 1] as? NSNumber)?.doubleValue else { continue }
            size += [zoom, points / side]
            spacing += [zoom, points]
        }
        return ["id": id, "type": "symbol", "source": source, "minzoom": 13,
                "layout": ["symbol-placement": "line", "symbol-spacing": spacing,
                           "icon-image": routeGuardImage, "icon-size": size,
                           "icon-rotation-alignment": "map",
                           "icon-allow-overlap": true, "icon-ignore-placement": false,
                           "icon-padding": 0]]
    }

    /// Заслонки — сразу над последним слоем подписей улиц; светофоры — над
    /// заслонками: раскладываются раньше и не прячутся под линией маршрута.
    static func withRouteLabelGuard(_ layers: [[String: Any]]) -> [[String: Any]] {
        var out = layers
        let signals = out.filter { signalLayers.contains($0["id"] as? String ?? "") }
        out.removeAll { signalLayers.contains($0["id"] as? String ?? "") }
        let streets = out.lastIndex {
            let id = $0["id"] as? String ?? ""
            return id.hasPrefix("highway-name") || id == "highway-shield"
        }
        let routeTop = out.lastIndex { ($0["source"] as? String).map(liveSources.contains) ?? false }
        guard let after = streets ?? routeTop else { return layers }
        let guards = routeGuardLayers.map { routeLabelGuard(id: $0.id, source: $0.source) }
        out.insert(contentsOf: guards + signals, at: after + 1)
        return out
    }

    static func ownPlaceIcons(_ layer: [String: Any]) -> [String: Any] {
        guard var layout = layer["layout"] as? [String: Any] else { return layer }
        var own = layer
        switch layer["id"] as? String {
        case "radar-poi-fuel":
            // Плашка 22 pt набора: 16 pt на z13 → 22 pt на z17; разные иконки для АЗС/Метан/Пропан/Электро.
            layout["icon-image"] = PoiClassIcons.fuelIconExpression
            layout["icon-size"] = ["interpolate", ["linear"], ["zoom"], 13, 0.73, 17, 1.0]
            layout["icon-padding"] = 0
            layout["text-offset"] = [0, 1.25]
        case "radar-poi-parking":
            // Была буква «P» на ореоле текста — теперь значок; подписи нет.
            for key in ["text-field", "text-font", "text-size", "text-padding", "text-allow-overlap"] {
                layout[key] = nil
            }
            layout["icon-image"] = EnginePlaceIcons.parking
            layout["icon-size"] = ["interpolate", ["linear"], ["zoom"], 14.5, 0.65, 17, 0.9]
            layout["icon-allow-overlap"] = false
            layout["icon-padding"] = 4
            own["paint"] = [String: Any]()
        default:
            return layer
        }
        own["layout"] = layout
        return own
    }

    // MARK: - Режим «в поездке»

    /// Слой, которого в поездке нет: общие POI (кафе, банки, магазины),
    /// ориентиры и метро (на ходу читают дорогу; стоя их возвращает
    /// MapDetailLayers вместе с заведениями), номера домов, подписи пешеходных
    /// дорожек и рельеф. Заправки, парковки, подписи улиц, камеры и маршрут —
    /// остаются: это то, что нужно за рулём.
    static func hiddenWhileDriving(_ id: String) -> Bool {
        id.hasPrefix("poi-level") || MapDetailLayers.orientation.contains(id) || id == "housenumber"
            || id == "highway-name-path" || id == reliefLayer
    }

    /// Слои стиля для поездки: лишнее убрано. Дома НЕ приглушаются
    /// прозрачностью (29.F): объём при 0,75 просвечивал собственными
    /// задними стенами и крышами соседей — «пластиковые» кубы-призраки.
    /// Тише в поездке они становятся цветом (make_style drive_building).
    static func drivingLayers(_ layers: [[String: Any]]) -> [[String: Any]] {
        layers.filter { layer in
            guard let id = layer["id"] as? String else { return true }
            return !hiddenWhileDriving(id)
        }
    }

    /// Шаблон из бандла с подставленным адресом сервера и языком подписей.
    ///
    /// Подписи в стиле — одно имя: `coalesce(name:ru, name)` (make_style.NAME).
    /// Узбекская версия меняет name:ru на name:uz — без узбекского имени у
    /// объекта остаётся местное `name`, а это в Узбекистане и есть узбекское.
    static func template(daylight: Bool, base: URL, language: String = "ru",
                         bundle: Bundle = .main) -> [String: Any]? {
        let name = daylight ? lightResource : darkResource
        guard let url = bundle.url(forResource: name, withExtension: "json")
                ?? bundle.url(forResource: name, withExtension: "json", subdirectory: "MapStyle")
        else { return nil }
        let raw: String
        do {
            raw = try String(contentsOf: url, encoding: .utf8)
        } catch {
            Log.app.error("шаблон стиля \(name, privacy: .public) не читается: \(error.localizedDescription, privacy: .public)")
            return nil
        }
        // Подстановка — по тексту, до разбора: плейсхолдер стоит и в шрифтах,
        // и в спрайте, и в адресах тайлов.
        var text = raw.replacingOccurrences(of: "{{BASE}}", with: TileRelease.root(base))
        if language != "ru" {
            text = text.replacingOccurrences(of: "\"name:ru\"", with: "\"name:\(language)\"")
        }
        guard let data = text.data(using: .utf8) else { return nil }
        do {
            return try JSONSerialization.jsonObject(with: data) as? [String: Any]
        } catch {
            Log.app.error("шаблон стиля \(name, privacy: .public) — не JSON: \(error.localizedDescription, privacy: .public)")
            return nil
        }
    }
}
