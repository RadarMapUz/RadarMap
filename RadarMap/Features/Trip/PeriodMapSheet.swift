//
//  PeriodMapSheet.swift
//  RadarMap
//
//  «Где я превышал» — полноэкранная интерактивная карта периода: все треки,
//  все пройденные камеры (цвет — состояние PassVerdict, размер и цифра — по
//  числу проездов; всё это названо в легенде под картой). Тап по маркеру — карточка места: сколько раз
//  проезжал, макс скорость против лимита. Зона риска в Итогах открывает эту
//  карту сразу сфокусированной на «своей» камере.
//
//  Данные приходят готовыми из TripHistory (треки и маркеры); линии, точки
//  и кадр собирает HistoryMapContent один раз на открытие, а не body.
//
//  Карта — наша (движок), как главный экран, выбор места и снимки «Итогов»:
//  карта Apple здесь была единственным живым экраном с чужой подложкой и
//  логотипом. Просмотр истории — без «я» и без слежения. Apple-карта
//  осталась запасной — для сборки без движка.
//

import SwiftUI
import MapKit
import CoreLocation

struct PeriodMapSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(AppEnvironment.self) private var env
    @Environment(\.colorScheme) private var colorScheme
    /// Треки, камеры и слой частоты — ровно то же, что показывает превью Итогов
    /// (включая режим одной выбранной поездки).
    let data: PeriodMapData
    /// Открыть сразу с выбранной камерой (тап по зоне риска).
    var focus: PassMarker? = nil
    /// Окно, за которое карта: «19–25 октября» под заголовком (6.8) — на
    /// полноэкранной карте период из шапки «Итогов» уже не виден.
    var periodTitle: String? = nil

    @State private var selected: PassMarker?
    /// «Только превышения»: из полусотни зелёных точек найти три красные.
    @State private var onlyViolations = false
    /// Линии, точки по фильтру и кадр — собраны в onAppear, не в body.
    @State private var content = HistoryMapContent()
    #if !canImport(MapLibre)
    @State private var position: MapCameraPosition = .automatic
    #endif

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                filterRow
                ZStack(alignment: .bottom) {
                    map
                    if let marker = selected {
                        markerCard(marker)
                            .transition(.move(edge: .bottom).combined(with: .opacity))
                    }
                }
                .motionAnimation(Motion.standard, value: selected)
                legend
            }
            .background(Theme.background)
            .navigationTitle("Карта проездов")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Готово") { dismiss() } }
            }
        }
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
        .onAppear {
            selected = focus
            // Фокус на зоне риска — близко, чтобы было видно улицу; иначе всё.
            content = HistoryMapContent.make(data, focus: focus, onlyViolations: onlyViolations)
            #if !canImport(MapLibre)
            if let rect = content.frame { position = .rect(rect) }
            #endif
        }
    }

    /// Камеры под фильтром — точки карты, легенда и список для VoiceOver.
    private var shownMarkers: [PassMarker] {
        onlyViolations ? data.markers.filter(\.hasViolation) : data.markers
    }

    /// Тап по точке: та же — снять выбор, другая — её карточка.
    private func toggle(_ id: Int) {
        selected = selected?.id == id ? nil : data.markers.first { $0.id == id }
    }

    /// Фильтр нужен, только когда есть из чего выбирать.
    private var showsFilter: Bool {
        data.markers.contains(where: \.hasViolation) && data.markers.contains(where: { !$0.hasViolation })
    }

    /// Период под заголовком и фильтр словом-чипом (каркас 8): воронка в углу
    /// навбара не показывала, включена ли она.
    @ViewBuilder private var filterRow: some View {
        if periodTitle != nil || showsFilter {
            HStack(spacing: Theme.Space.gap) {
                if let periodTitle {
                    Text(periodTitle)
                        .font(.ui(12))
                        .foregroundStyle(Theme.textSecondary)
                }
                Spacer(minLength: 0)
                if showsFilter {
                    ChoiceChip(title: "Только превышения", isSelected: onlyViolations) {
                        withMotion(Motion.standard) {
                            onlyViolations.toggle()
                            if onlyViolations, selected?.hasViolation == false { selected = nil }
                        }
                        content.dots = HistoryMapContent.dots(data.markers, onlyViolations: onlyViolations)
                    }
                }
            }
            .padding(.horizontal, Theme.Space.edge)
            .padding(.vertical, showsFilter ? 0 : Theme.Space.gap)
        }
    }

    /// Легенда — каждый цвет и цифра в круге названы; следует за фильтром.
    /// Цвета — те же `.mark`, что у кругов и у превью «Итогов».
    private var legend: some View {
        let shown = shownMarkers
        let verdicts = Set(shown.map(\.verdict))
        let order: [PassVerdict] = onlyViolations ? [.over] : [.clean, .edge, .over, .unknown]
        let items = order.filter { verdicts.contains($0) }.map { ChartLegendItem.dot($0.mark, $0.word) }
        return VStack(alignment: .leading, spacing: Theme.Space.tight) {
            ChartLegend(items: items)
            if shown.contains(where: { $0.times > 1 }) {
                Text("цифра — сколько раз проехали")
                    .font(.ui(12))
                    .foregroundStyle(Theme.textTertiary)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, Theme.Space.edge)
        .padding(.vertical, Theme.Space.gap)
    }

    @ViewBuilder private var map: some View {
        #if canImport(MapLibre)
        // До onAppear кадра нет: карта с центром по умолчанию сменила бы
        // офлайн-файлы на втором применении и перезагрузила стиль.
        if content.frame != nil || data.isEmpty {
            engineMap
        } else {
            Theme.background
        }
        #else
        appleMap
        #endif
    }

    #if canImport(MapLibre)
    /// Наша карта: север вверху, без наклона, без «я» и слежения — кадр на
    /// содержимое ставит движок один раз, дальше пан и зум пальцем. Камер
    /// базы нет: на карте только проезды — как было.
    private var engineMap: some View {
        let centre = content.frame.map { MKMapPoint(x: $0.midX, y: $0.midY).coordinate }
            ?? AppConfig.searchFallbackCenter
        return EngineMapView(
            coordinate: centre,
            courseDegrees: -1,
            spanMeters: AppConfig.historyFocusMeters,
            anchorY: 0.5,
            pitchDegrees: 0,
            daylight: colorScheme == .light,
            houses: env.settings.mapHouses,
            cameras: [],
            route: [],
            modernStyle: true,
            performance: env.thermal.mode,
            lowPower: ProcessInfo.processInfo.isLowPowerModeEnabled,
            northUp: true,
            offline: env.network.isMapOnline ? nil : env.offlineMaps.offlineFiles(at: centre),
            places: env.settings.mapPlaces,
            labelLanguage: env.settings.appLanguage.mapCode,
            history: content,
            historySelectedID: selected?.id,
            onSelectHistoryDot: { toggle($0) },
            showsPosition: false)
            .overlay(alignment: .bottomLeading) { MapAttribution() }
            // Точки рисует движок — VoiceOver получает их списком кнопок с
            // тем же текстом, что был у маркеров карты Apple.
            .accessibilityElement(children: .contain)
            .accessibilityLabel(Text("Карта проездов"))
            .accessibilityChildren {
                ForEach(shownMarkers) { marker in
                    Button { toggle(marker.id) } label: { accessibilityText(marker) }
                        .accessibilityAddTraits(selected?.id == marker.id ? .isSelected : [])
                }
            }
    }
    #else
    private var appleMap: some View {
        Map(position: $position) {
            ForEach(Array(content.lines.enumerated()), id: \.offset) { _, line in
                if line.casingWidth > 0 {
                    MapPolyline(coordinates: line.coordinates)
                        .stroke(Theme.background.opacity(line.casingOpacity),
                                style: Self.stroke(width: line.casingWidth))
                }
            }
            ForEach(Array(content.lines.enumerated()), id: \.offset) { _, line in
                MapPolyline(coordinates: line.coordinates)
                    .stroke(Theme.route.opacity(line.opacity), style: Self.stroke(width: line.width))
            }
            ForEach(shownMarkers) { marker in
                Annotation("", coordinate: marker.coordinate, anchor: .center) {
                    markerDot(marker, isSelected: selected?.id == marker.id)
                        // Кружок от 20 pt, а палец — 44: мишень растёт, рисунок
                        // нет. И это кнопка (открывает карточку) — VoiceOver
                        // должен так её и назвать, а не читать как картинку.
                        .tapTarget()
                        .onTapGesture {
                            selected = selected?.id == marker.id ? nil : marker
                        }
                        .accessibilityAddTraits(selected?.id == marker.id
                                                ? [.isButton, .isSelected] : .isButton)
                }
                .annotationTitles(.hidden)
            }
        }
        .mapStyle(.standard(elevation: .flat, pointsOfInterest: .excludingAll,
                            showsTraffic: false))
    }

    /// Размер кружка растёт с числом проездов: где катаешься чаще — виднее.
    private func markerDot(_ marker: PassMarker, isSelected: Bool) -> some View {
        let size = HistoryMapContent.diameter(times: marker.times)
        return ZStack {
            Circle()
                .fill(Self.tint(marker))
                .frame(width: size, height: size)
            if marker.times > 1 {
                Text("\(marker.times)")
                    .font(.numeralFree(size * 0.42, .bold))
                    // Заливки состояний ночью светлые — белая цифра на них не
                    // читалась бы; Theme.background контрастен в обеих темах.
                    .foregroundStyle(Theme.background)
            }
        }
        .overlay(Circle().stroke(Theme.onAccentFill.opacity(isSelected ? 1 : 0.85),
                                 lineWidth: isSelected ? 3 : 1.5))
        .scaleEffect(isSelected ? 1.25 : 1)
        // Без тени: белое кольцо и так отделяет точку от подложки, а тень на
        // составном маркере размывала отдельно круг и цифру — по два прохода
        // на каждую из сотен точек при каждом сдвиге карты.
        // Цвет маркера — единственное, что говорит о превышении; имя места
        // без этого не отвечает на вопрос, ради которого открыли карту.
        .accessibilityLabel(accessibilityText(marker))
    }
    #endif

    /// VoiceOver называет то же состояние, что цвет точки (PassVerdict):
    /// жёлтая «на грани» не может звучать «без превышений».
    private func accessibilityText(_ marker: PassMarker) -> Text {
        switch marker.verdict {
        case .over:    return Text("\(marker.location), превышений: \(marker.overTimes) из \(marker.times)")
        case .edge:    return Text("\(marker.location), на грани: \(marker.edgeTimes) из \(marker.times)")
        case .unknown: return Text("\(marker.location), лимит неизвестен, проездов: \(marker.times)")
        case .clean:   return Text("\(marker.location), без превышений, проездов: \(marker.times)")
        }
    }

    /// Красный — превышение, зелёный — в лимите, серый — лимит неизвестен:
    /// зелёным такую точку красить нельзя, «в лимите» мы о ней не знаем.
    /// Цвет формы (`PassVerdict.mark`) — тот же, что у превью «Итогов» и
    /// легенды: днём «на грани» было бледным на превью и тёмным здесь.
    static func tint(_ marker: PassMarker) -> Color { marker.verdict.mark }

    /// Карточка выбранной камеры: место, «до 88 при лимите 60 · проездов: 4»
    /// и тег состояния. Сплошная подложка, общий крестик.
    private func markerCard(_ marker: PassMarker) -> some View {
        HStack(alignment: .top, spacing: Theme.Space.gap) {
            VStack(alignment: .leading, spacing: Theme.Space.gap) {
                VStack(alignment: .leading, spacing: Theme.Space.tight) {
                    Text(marker.location.isEmpty ? String(localized: "Камера") : marker.location)
                        .font(.ui(15, .semibold))
                        .foregroundStyle(Theme.textPrimary)
                        .lineLimit(2)
                    Text(markerFacts(marker))
                        .font(.ui(15))
                        .foregroundStyle(Theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                StatusTag(title: markerTag(marker), level: marker.verdict.level)
            }
            Spacer(minLength: 0)
            CloseButton { selected = nil }
        }
        .padding(Theme.Space.edge)
        .mapSurface(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
        .padding(.horizontal, Theme.Space.edge)
        .padding(.bottom, Theme.Space.inset)
    }

    /// «до 88 при лимите 60 · проездов: 4» — худший проезд и сколько их было.
    private func markerFacts(_ marker: PassMarker) -> String {
        let speed = PassVerdict.speedText(speedKmh: marker.maxSpeedKmh, limitKmh: marker.limitKmh)
        let top = marker.limitKmh.map {
            String(format: String(localized: "до %1$@ при лимите %2$lld"), speed, $0)
        } ?? String(format: String(localized: "до %@ км/ч"), speed)
        return top + " · " + String(format: String(localized: "проездов: %lld"), marker.times)
    }

    /// «превышений: 1 · на грани: 1» — счёт по состояниям тем же словом.
    private func markerTag(_ marker: PassMarker) -> String {
        if marker.limitUnknown { return PassVerdict.unknown.word }
        var parts: [String] = []
        if marker.overTimes > 0 {
            parts.append(String(format: String(localized: "превышений: %lld"), marker.overTimes))
        }
        if marker.edgeTimes > 0 {
            parts.append(String(format: String(localized: "на грани: %lld"), marker.edgeTimes))
        }
        return parts.isEmpty ? String(localized: "все проезды в лимите") : parts.joined(separator: " · ")
    }

    private static func stroke(width: CGFloat) -> StrokeStyle {
        StrokeStyle(lineWidth: width, lineCap: .round, lineJoin: .round)
    }
}
