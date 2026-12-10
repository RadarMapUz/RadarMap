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
//  Данные приходят готовыми из TripHistory (треки и маркеры) — вьюха не
//  считает ничего, кроме рамки камеры.
//

import SwiftUI
import MapKit
import CoreLocation

struct PeriodMapSheet: View {
    @Environment(\.dismiss) private var dismiss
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
    @State private var position: MapCameraPosition = .automatic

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
            if let focus {
                // Фокус на зоне риска: близко, чтобы было видно улицу.
                position = .region(MKCoordinateRegion(
                    center: focus.coordinate,
                    latitudinalMeters: 1200, longitudinalMeters: 1200))
            } else if let rect = Self.boundingRect(tracks: data.tracks, markers: data.markers) {
                position = .rect(rect)
            }
        }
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
        let shown = onlyViolations ? data.markers.filter(\.hasViolation) : data.markers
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

    private var map: some View {
        Map(position: $position) {
            // Слой частоты: постоянный коридор ярче и толще разовой поездки.
            // Пусто (одна выбранная поездка) — рисуем её трек в полную яркость.
            if data.heat.isEmpty {
                ForEach(Array(data.tracks.enumerated()), id: \.offset) { _, track in
                    MapPolyline(coordinates: track.map {
                        CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon)
                    })
                    .stroke(Theme.background.opacity(0.8), style: Self.stroke(width: 9))
                }
                ForEach(Array(data.tracks.enumerated()), id: \.offset) { _, track in
                    MapPolyline(coordinates: track.map {
                        CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon)
                    })
                    .stroke(Theme.route, style: Self.stroke(width: 4.5))
                }
            } else {
                ForEach(data.heat) { line in
                    if line.tier > 0 {
                        MapPolyline(coordinates: line.coordinates)
                            .stroke(Theme.background.opacity(0.7),
                                    style: Self.stroke(width: line.tier == 2 ? 9 : 7))
                    }
                }
                ForEach(data.heat) { line in
                    MapPolyline(coordinates: line.coordinates)
                        .stroke(Theme.route.opacity(line.tier == 2 ? 1
                                                     : line.tier == 1 ? 0.75 : 0.55),
                                style: Self.stroke(width: line.tier == 2 ? 5.5
                                                          : line.tier == 1 ? 4 : 2.5))
                }
            }
            ForEach(onlyViolations ? data.markers.filter(\.hasViolation) : data.markers) { marker in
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
        let size = min(34.0, 20 + Double(marker.times) * 2.5)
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

    /// Общая рамка всех треков и маркеров периода. nil — рисовать нечего.
    static func boundingRect(tracks: [[TrackPoint]], markers: [PassMarker]) -> MKMapRect? {
        var rect = MKMapRect.null
        for track in tracks {
            for point in track {
                let mp = MKMapPoint(CLLocationCoordinate2D(latitude: point.lat,
                                                           longitude: point.lon))
                rect = rect.union(MKMapRect(origin: mp, size: MKMapSize()))
            }
        }
        for marker in markers {
            rect = rect.union(MKMapRect(origin: MKMapPoint(marker.coordinate),
                                        size: MKMapSize()))
        }
        guard !rect.isNull else { return nil }
        // Совсем короткая поездка вырождается в точку — не даём карте уйти в бесконечный зум.
        let padX = max(rect.width * 0.15, 400)
        let padY = max(rect.height * 0.15, 400)
        return rect.insetBy(dx: -padX, dy: -padY)
    }
}
