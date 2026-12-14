//
//  EngineAlongRoute.swift
//  RadarMap
//
//  Номера домов и заведения в поездке — в полосе вдоль пути (AlongRouteDetail),
//  фильтром `within` поверх исходного фильтра слоя. Видимость слоёв ставит
//  EngineMapView (applyLayerVisibility). Слои, которые стоя забрал
//  EngineStopDetail (круг у машины), здесь не трогаются.
//

#if canImport(MapLibre)
import CoreLocation
import MapLibre

@MainActor
final class EngineAlongRoute {
    static let numberLayers = MapDetailLayers.houseNumbers
    /// Первые два ряда заведений: третий — мелочь, на ходу лишняя.
    static let placeLayers = Array(MapDetailLayers.placeRows.prefix(2))
    static let layers = numberLayers + placeLayers

    private var base: [String: NSPredicate?] = [:]
    private var numberZoom: [String: Float] = [:]
    private var numberSize: [String: NSExpression] = [:]
    private var numberPaint: [String: (color: NSExpression, halo: NSExpression, haloWidth: NSExpression,
                                       opacity: NSExpression)] = [:]
    private var placePaint: [String: (icon: NSExpression, text: NSExpression)] = [:]
    private var anchor: AlongRouteDetail.Anchor?
    private var ring: [CLLocationCoordinate2D]?
    private var applied: Set<String> = []
    /// Как сейчас одеты номера: nil — как в стиле, иначе — день или ночь поездки.
    private var numbersStyled: Bool?
    private var cumulative: [Double] = []
    private var routeID: ObjectIdentifier?

    /// Новый стиль: исходные фильтры и вид номеров — заново.
    func styleLoaded(_ style: MLNStyle) {
        base = [:]
        numberZoom = [:]
        numberSize = [:]
        numberPaint = [:]
        placePaint = [:]
        for id in Self.layers {
            guard let layer = style.layer(withIdentifier: id) as? MLNVectorStyleLayer else { continue }
            var predicate = layer.predicate
            if Self.numberLayers.contains(id) {
                // В OSM в номер дома пишут и телефон («998909661110» на карте
                // поездки, 14.12): номер — не длиннее 7 знаков («128/3А»).
                let short = NSPredicate(mglJSONObject: ["<=", ["length", ["to-string", ["get", "housenumber"]]],
                                                        AppConfig.houseNumberMaxLength])
                predicate = predicate.map { NSCompoundPredicate(andPredicateWithSubpredicates: [$0, short]) } ?? short
                layer.predicate = predicate
            }
            base[id] = .some(predicate)
            guard let symbol = layer as? MLNSymbolStyleLayer else { continue }
            if Self.numberLayers.contains(id) {
                numberZoom[id] = symbol.minimumZoomLevel
                numberSize[id] = symbol.textFontSize
                numberPaint[id] = (symbol.textColor, symbol.textHaloColor, symbol.textHaloWidth, symbol.textOpacity)
            } else {
                placePaint[id] = (symbol.iconOpacity, symbol.textOpacity)
            }
        }
        anchor = nil
        ring = nil
        applied = []
        numbersStyled = nil
        placesQuiet = false
    }

    /// `active` — поездка; `busy` — слои, которые сейчас ведёт EngineStopDetail.
    func update(active: Bool, route: [CLLocationCoordinate2D], routeObject: AnyObject?, progress: Double,
                coordinate: CLLocationCoordinate2D, course: Double, daylight: Bool, busy: Set<String>,
                in style: MLNStyle) {
        styleNumbers(active ? daylight : nil, in: style)
        quietPlaces(active, in: style)
        let id = routeObject.map(ObjectIdentifier.init)
        let hasRoute = active && route.count >= 2
        var wanted: AlongRouteDetail.Anchor?
        if hasRoute || (active && course >= 0) {
            wanted = AlongRouteDetail.Anchor(route: hasRoute ? id : nil, progress: hasRoute ? progress : 0,
                                             latitude: coordinate.latitude, longitude: coordinate.longitude,
                                             course: max(0, course))
        }
        var rewritten = false
        if AlongRouteDetail.needsRewrite(anchor, wanted) {
            anchor = wanted
            rewritten = true
            if hasRoute {
                if id != routeID || cumulative.count != route.count {
                    routeID = id
                    cumulative = Self.cumulative(route)
                }
                ring = AlongRouteDetail.corridor(route: route, cumulative: cumulative,
                                                 from: progress - AppConfig.alongRouteBehindMeters,
                                                 to: progress + AppConfig.alongRouteAheadMeters,
                                                 halfWidth: AppConfig.alongRouteHalfWidthMeters)
            } else if wanted != nil {
                ring = AlongRouteDetail.straight(origin: coordinate, course: course,
                                                 ahead: AppConfig.alongRouteStraightAheadMeters,
                                                 behind: AppConfig.alongRouteBehindMeters,
                                                 halfWidth: AppConfig.alongRouteHalfWidthMeters)
            } else {
                ring = nil
            }
        }
        for id in Self.layers {
            guard let layer = style.layer(withIdentifier: id) as? MLNVectorStyleLayer else { continue }
            let original = base[id] ?? nil
            if var ring, ring.count >= 4, !busy.contains(id) {
                guard rewritten || !applied.contains(id) else { continue }
                let within = NSPredicate(format: "SELF IN %@", MLNPolygon(coordinates: &ring, count: UInt(ring.count)))
                layer.predicate = original.map { NSCompoundPredicate(andPredicateWithSubpredicates: [$0, within]) }
                    ?? within
                applied.insert(id)
            } else if applied.contains(id) {
                // Занятый стоя слой уже несёт фильтр круга — не возвращаем поверх него.
                if !busy.contains(id) { layer.predicate = original }
                applied.remove(id)
            }
        }
    }

    /// Номера в поездке — с z16,5, крупнее и контрастнее: серый 10 pt стиля
    /// на крыше с держателя на ходу не читался. `daylight` nil — как в стиле.
    private func styleNumbers(_ daylight: Bool?, in style: MLNStyle) {
        guard daylight != numbersStyled else { return }
        numbersStyled = daylight
        for id in Self.numberLayers {
            guard let layer = style.layer(withIdentifier: id) as? MLNSymbolStyleLayer else { continue }
            if let daylight {
                layer.minimumZoomLevel = Float(AppConfig.alongRouteHouseNumberMinZoom)
                layer.textFontSize = NSExpression(mglJSONObject: ["interpolate", ["linear"], ["zoom"],
                                                                  16.5, 12, 18, 14, 19, 15])
                layer.textColor = NSExpression(forConstantValue: Theme.rgb(daylight ? 0x3F4552 : 0xD3D8E0))
                layer.textHaloColor = NSExpression(forConstantValue: Theme.rgb(daylight ? 0xFFFFFF : 0x15181D))
                layer.textHaloWidth = NSExpression(forConstantValue: 1.5)
                layer.textOpacity = NSExpression(forConstantValue: AppConfig.alongRouteNumberOpacity)
            } else {
                if let zoom = numberZoom[id] { layer.minimumZoomLevel = zoom }
                if let size = numberSize[id] { layer.textFontSize = size }
                if let paint = numberPaint[id] {
                    layer.textColor = paint.color
                    layer.textHaloColor = paint.halo
                    layer.textHaloWidth = paint.haloWidth
                    layer.textOpacity = paint.opacity
                }
            }
        }
    }

    /// Заведения на ходу — только тихим названием, без значка: цветные значки
    /// у дороги спорили с камерой, и радар на их фоне терялся (владелец, 14.12).
    private var placesQuiet = false

    private func quietPlaces(_ on: Bool, in style: MLNStyle) {
        guard on != placesQuiet else { return }
        placesQuiet = on
        for id in Self.placeLayers {
            guard let layer = style.layer(withIdentifier: id) as? MLNSymbolStyleLayer,
                  let paint = placePaint[id] else { continue }
            layer.iconOpacity = on ? NSExpression(forConstantValue: 0) : paint.icon
            layer.textOpacity = on ? NSExpression(forConstantValue: AppConfig.alongRoutePlaceOpacity) : paint.text
        }
    }

    private static func cumulative(_ route: [CLLocationCoordinate2D]) -> [Double] {
        var out = [0.0]
        out.reserveCapacity(route.count)
        for index in 1..<route.count {
            let a = route[index - 1], b = route[index]
            out.append(out[index - 1] + GeoMath.fastDistance(a.latitude, a.longitude, b.latitude, b.longitude))
        }
        return out
    }
}
#endif
