//
//  CarPlayDashboardView.swift
//  RadarMap
//
//  Содержимое плитки главного экрана машины — карта, прибор (скорость, лимит,
//  камера), плашка улицы и чип «нет сети». Одна вью для сцены плитки
//  (CarPlayDashboardSceneDelegate) и для предпросмотра `-carplayDashboard`
//  (RootView): плитка в машине и на снимке — один и тот же код (этап А
//  плана 29.11; до него предпросмотр показывал только слой карты).
//

import CoreLocation
import SwiftUI

/// Плитка приборной панели: карта и маленький прибор поверх.
struct CarPlayDashboardView: View {
    @Environment(AppEnvironment.self) private var env
    let model: CarPlayMapModel
    /// Размер и безопасная зона плитки — меняются со сменой экрана, не тиком:
    /// по ним низ плитки оставляет место машине (CarPlaySurface.tileLayout).
    @State private var size: CGSize = .zero
    @State private var safe = EdgeInsets()

    private var width: CGFloat { size.width }

    /// Низ плитки: машина внизу по центру (29.11), улица левее, прибор правее неё.
    private var layout: CarPlaySurface.TileLayout {
        CarPlaySurface.tileLayout(width: Double(size.width + safe.leading + safe.trailing),
                                  height: Double(size.height + safe.top + safe.bottom),
                                  safeLeading: Double(safe.leading), safeTrailing: Double(safe.trailing),
                                  safeBottom: Double(safe.bottom), cursorWidth: env.settings.cursorStyle.screenWidth)
    }

    var body: some View {
        // Прибор справа: слева он сливался с подписями улиц и терялся (владелец, 09.11).
        ZStack(alignment: .bottomTrailing) {
            if model.isOnScreen {
                #if canImport(MapLibre)
                CarPlayEngineLayer(model: model, surface: .dashboard)
                #else
                Theme.background.ignoresSafeArea()
                #endif
            } else {
                Theme.background.ignoresSafeArea()
            }
            // Прибор — тоже только на экране (10.10): он читает скорость и
            // дистанцию каждого фикса, и плитка, которую никто не видит,
            // пересобиралась бы всю поездку.
            if model.isOnScreen {
                let bottom = self.layout
                HStack(alignment: .bottom, spacing: Theme.Space.gap) {
                    if let street = bottom.streetWidth {
                        TileStreetSlot(model: model)
                            .frame(maxWidth: CGFloat(street), alignment: .leading)
                    }
                    Spacer(minLength: 0)
                    CarPlayDashboardGauge(layout: bottom)
                        .driveFrameProbe("прибор", surface: CarPlaySurface.dashboard.healthTag)
                        .frame(maxWidth: CGFloat(max(0, bottom.gaugeRoom)), alignment: .trailing)
                        .layoutPriority(1)
                }
                .padding(CGFloat(AppConfig.carPlayGaugeInset))
            }
        }
        .overlay(alignment: .topTrailing) {
            if model.isOnScreen { TileMapStatus(width: width).padding(Theme.Space.gap) }
        }
        .onGeometryChange(for: CGSize.self) { $0.size } action: { size = $0 }
        .onGeometryChange(for: EdgeInsets.self) { $0.safeAreaInsets } action: { safe = $0 }
        .driveFrameSpace()
        .environment(\.colorScheme, model.isDaylight ? .light : .dark)
        .onChange(of: env.sunIsUp, initial: true) { _, day in
            model.refreshDaylight(appearance: env.settings.mapAppearance, sunDay: day)
        }
        // Настройку сменили на телефоне — плитка не ждёт солнца.
        .onChange(of: env.settings.mapAppearance) { _, appearance in
            model.refreshDaylight(appearance: appearance, sunDay: env.sunIsUp)
        }
        // Основная сцена сменила решение (фары, тоннель) — плитка следом.
        .onChange(of: CarThemeSource.shared.revision) {
            model.refreshDaylight(appearance: env.settings.mapAppearance, sunDay: env.sunIsUp)
        }
    }
}

/// Улица на широкой плитке: своя вью — имя читается только здесь.
private struct TileStreetSlot: View {
    @Environment(AppEnvironment.self) private var env
    let model: CarPlayMapModel
    var body: some View {
        // Улица — по правилу телефона (4.3, дубль 21): с маршрутом её называет
        // манёвр, без маршрута — строка.
        StreetNamePill(name: env.route.isActive ? nil : model.streetName)
            .driveFrameProbe("улица", surface: CarPlaySurface.dashboard.healthTag)
    }
}

/// Карте неоткуда взять тайлы. Пока сеть есть, координату не читает вовсе, и
/// фиксы эту вью не трогают; без сети фикс пересобирает её одну, а не плитку.
private struct TileMapStatus: View {
    @Environment(AppEnvironment.self) private var env
    let width: CGFloat

    var body: some View {
        if env.network.isMapOnline {
            EmptyView()
        } else {
            let me = env.location.displayCoordinate ?? env.location.currentCoordinate
            switch CarPlaySurface.tileMapChip(isOnline: env.network.isOnline,
                                              tileServerDown: env.network.isTileServerDown,
                                              hasOfflineArea: me.flatMap(env.offlineMaps.offlineFiles(at:)) != nil,
                                              width: width) {
            case .noNetwork(let compact)?:
                chip("wifi.slash", String(localized: "Нет сети — камеры работают"), compact: compact)
            case .serverDown(let compact)?:
                chip("server.rack", String(localized: "Карта не отвечает — камеры работают"), compact: compact)
            case nil:
                EmptyView()
            }
        }
    }

    @ViewBuilder
    private func chip(_ symbol: String, _ text: String, compact: Bool) -> some View {
        if compact {
            Image(systemName: symbol)
                .font(.dense(15, .bold))
                .foregroundStyle(Theme.warning)
                .padding(Theme.Space.gap)
                .carPanel(RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
                .accessibilityLabel(Text(text))
                .allowsHitTesting(false)
        } else {
            CarPlayStatusChip(chip: CarPlayChip(id: symbol, symbol: symbol, tint: Theme.warning, text: text))
                .frame(maxWidth: max(0, width - 20), alignment: .trailing)
                .allowsHitTesting(false)
        }
    }
}

/// Скорость, лимит и ближайшая камера — одной плашкой. Отдельная вью:
/// пер-тиковые чтения пересобирают её, а не плитку с картой.
///
/// Камера — по тому же правилу, что основной док (`carPlayNearestCameraMeters`),
/// а не только в момент тревоги: на главном экране машины водитель смотрит
/// мельком, и «до камеры 128 м» в доке рядом с пустой плиткой читалось как
/// «плитка не видит камер» (12.10). Времени в пути и прибытия при ведении нет
/// (29.11, Р2): их рисует системная полоса внизу плитки, и одно время стояло
/// дважды; а место правее машины нужно скорости, знаку и камере.
private struct CarPlayDashboardGauge: View {
    @Environment(AppEnvironment.self) private var env
    /// Заливка была на прошлом кадре — гистерезис (TripScreenLayout.speedIsOver).
    @State private var wasOver = false
    /// Низ плитки (CarPlaySurface.tileLayout): не хватает места — сначала
    /// уходят подпись и счётчик камер впереди, затем камера (TileGauge).
    let layout: CarPlaySurface.TileLayout

    private func straight(to camera: Camera) -> Double {
        guard let me = env.location.displayCoordinate ?? env.location.currentCoordinate else { return 0 }
        return GeoMath.fastDistance(me.latitude, me.longitude, camera.lat, camera.lon)
    }

    var body: some View {
        HStack(spacing: Theme.Space.gap) {
            // Цвет превышения — то же правило, что у круга скорости экрана машины
            // (OverspeedThreshold.showsOverspeed): без показанного знака цифра
            // не краснеет (аудит C15).
            // Превышение — красная заливка прибора с белой цифрой, как на
            // телефоне и экране машины (4.3), а не только красная цифра.
            Text("\(Int(env.location.speedKmh.rounded()))")
                .font(.denseNumeral(24, .bold).monospacedDigit())
                .foregroundStyle(isOver ? Theme.onAccentFill : Theme.textPrimary)
                .liveNumber()
                .padding(.horizontal, Theme.Space.tight)
                .background {
                    if isOver {
                        RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous).fill(Theme.dangerFill)
                    }
                }
            if env.settings.speedLimitsEnabled, let limit = env.speedLimits.currentLimit {
                SpeedLimitSign(limit: limit, diameter: 32, isAssumed: env.speedLimits.isCurrentLimitAssumed)
            }
            let line = env.route.buildFlow.state.gaugeLine
            let ghost = env.route.isActive ? nil : env.commuteLive.display
            let phase = NavigationFlow.phase(hasRoute: env.route.isActive, isTripActive: env.location.isTripActive)
            let shown = CarPlaySurface.tileLine(
                building: line != nil, hasRoute: env.route.isActive,
                ownsArrival: !CarPlaySurface.tileSystemDrawsArrival(phase: phase, yielded: env.isGuidanceYielded),
                hasGhost: ghost != nil, tripActive: env.location.isTripActive)
            let gauge = CarPlaySurface.tileGauge(room: layout.gaugeRoom, extra: shown != nil)
            let extra = CarPlaySurface.tileExtra(line: shown, gauge: gauge, layout: layout)
            // Камера — всегда, кроме сжатого прибора. Кнопка плитки может и не
            // перерисоваться: отклик «строим» — и здесь, в уже существующей
            // капсуле, но только при месте под него; иначе — кнопка и голос.
            if gauge != .compact { cameraCell }
            // Место счётчика камер впереди занимает своё прибытие, если ему
            // негде встать иначе (TileExtra.short).
            if env.route.isActive, layout.fitsCamerasAhead(gauge), extra != .short { CarPlayTileCamerasAhead() }
            if gauge == .wide, let line {
                Rectangle().fill(Theme.stroke).frame(width: 1, height: 24)
                Text(verbatim: line)
                    .font(.dense(12, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.75)
            } else if gauge == .wide, let ghost {
                // Дорога на работу без маршрута (8.8.3б): время прибытия по
                // своим поездкам и хвост подписи — на плитке тесно для места.
                Rectangle().fill(Theme.stroke).frame(width: 1, height: 24)
                VStack(alignment: .leading, spacing: 0) {
                    Text(verbatim: Formatting.clock(ghost.arrival))
                        .font(.dense(15, .bold).monospacedDigit())
                        .foregroundStyle(Theme.textPrimary)
                    Text(verbatim: GhostText.tail(ghost))
                        .font(.dense(12, .semibold))
                        .foregroundStyle(GhostText.tint(ghost))
                        .lineLimit(1)
                }
            } else if let extra {
                // Своё прибытие при маршруте без сессии и поездка без маршрута
                // (09.12): те же слова, что в доке экрана машины и на панели
                // поездки телефона (TripProgressText).
                if extra == .line { Rectangle().fill(Theme.stroke).frame(width: 1, height: 24) }
                VStack(alignment: .leading, spacing: 0) {
                    if shown == .arrival {
                        CarPlayTileArrival(narrow: extra == .short)
                        if extra == .line { CarPlayTileRemaining() }
                    } else {
                        CarPlayTileTripDistance(narrow: extra == .short)
                        if extra == .line { CarPlayTileTripElapsed() }
                    }
                }
                .lineLimit(1)
            }
        }
        .padding(.horizontal, Theme.Space.inset)
        .padding(.vertical, Theme.Space.tight)
        .carPanel(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
        .allowsHitTesting(false)
        .onChange(of: isOver, initial: true) { _, now in if now != wasOver { wasOver = now } }
    }

    private var isOver: Bool {
        TripScreenLayout.speedIsOver(
            speedKmh: env.location.speedKmh, line: env.speedLimits.overspeedLine,
            limitShown: env.settings.speedLimitsEnabled ? env.speedLimits.currentLimit : nil,
            isOverspeeding: env.speedLimits.isOverspeeding, wasOver: wasOver,
            isSignalStale: env.location.isSignalStale)
    }

    @ViewBuilder private var cameraCell: some View {
        // Отметка погасла стоя, без фикса, — значок перекрашивается и тогда.
        let _ = env.cameras.liveLookRevision
        let camera = env.location.displayNearestCamera
        let distance = camera == nil ? nil : env.location.displayDistanceToNearest
        switch CarPlayCameraCue.gaugeCamera(signalStale: env.location.isSignalStale, distance: distance,
                                            straight: camera.map(straight(to:)) ?? 0) {
        case .noSignal:
            Image(systemName: Icon.noGPSSignal)
                .font(.dense(15, .semibold))
                .foregroundStyle(Theme.warning)
                .accessibilityLabel(Text("Нет сигнала GPS"))
        case .distance:
            if let camera, let distance {
                HStack(spacing: Theme.Space.tight) {
                    CameraIcon(kind: camera.kind, side: 24, alert: env.location.isApproachingCamera,
                               active: camera.isActiveLiveMark(now: Date()))
                    Text(Formatting.distance(distance))
                        .font(.dense(15, .bold).monospacedDigit())
                        .foregroundStyle(env.location.isApproachingCamera ? Theme.danger : Theme.textPrimary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                        .liveNumber()
                }
            }
        case .hidden:
            EmptyView()
        }
    }
}

// Прибытие и поездка в приборе плитки — каждое число своим листом: пробег и
// остаток меняются на каждом фиксе, минута в пути — раз в минуту.

/// Время прибытия по маршруту: «09:12». Меняется раз в минуту.
private struct CarPlayTileArrival: View {
    @Environment(AppEnvironment.self) private var env
    let narrow: Bool

    var body: some View {
        Text(verbatim: env.route.arrivalText)
            .font(.dense(15, .bold).monospacedDigit())
            .foregroundStyle(Theme.textPrimary)
            .minimumScaleFactor(0.7)
            .frame(maxWidth: narrow ? CGFloat(AppConfig.carPlayGaugeAheadWidth - 10) : nil, alignment: .leading)
            .accessibilityLabel(Text(String(format: String(localized: "Прибытие %@"), env.route.arrivalText)))
    }
}

/// «24 мин · 12,4 км» под прибытием в широком приборе.
private struct CarPlayTileRemaining: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        Text(verbatim: "\(Formatting.duration(env.route.remainingTime)) · \(Formatting.distance(env.route.remainingDistance))")
            .font(.dense(12, .semibold).monospacedDigit())
            .foregroundStyle(Theme.textSecondary)
            .liveNumber()
    }
}

/// Пробег поездки: «12,4 км»; в месте счётчика камер — без разделителя
/// тысяч и не шире его.
private struct CarPlayTileTripDistance: View {
    @Environment(AppEnvironment.self) private var env
    let narrow: Bool

    var body: some View {
        let meters = env.trip.distanceMeters
        Text(verbatim: narrow ? TripProgressText.shortDistance(meters) : TripProgressText.distance(meters))
            .font(.dense(15, .bold).monospacedDigit())
            .foregroundStyle(Theme.textPrimary)
            .minimumScaleFactor(0.7)
            .liveNumber()
            .frame(maxWidth: narrow ? CGFloat(AppConfig.carPlayGaugeAheadWidth - 10) : nil, alignment: .leading)
    }
}

/// «в пути 24 мин». Такт — тик GPS, а не TimelineView: в окне машины такт
/// без экрана машины встаёт при погашенном экране телефона (форум Apple
/// 777989, CarPlaySceneDelegate+Window). Тот же текст на тике не перерисовывается.
private struct CarPlayTileTripElapsed: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        let _ = env.location.locationTick
        if let started = env.trip.startedAt {
            Text(verbatim: TripProgressText.elapsed(since: started, now: Date()))
                .font(.dense(12, .semibold))
                .foregroundStyle(Theme.textSecondary)
        }
    }
}

/// «Камер впереди N» в приборе плитки — то же число и тот же вид, что в доке
/// экрана машины (RouteCamerasAhead.count). Своя вью: прогресс по маршруту
/// меняется каждый фикс.
private struct CarPlayTileCamerasAhead: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        let count = RouteCamerasAhead.count(env.route.camerasOnRoute, progress: env.route.progressAlong)
        if count > 0 {
            Label { Text(verbatim: "\(count)") } icon: { SymbolIcon(Icon.cameras, size: 15, weight: .bold) }
                .font(.dense(15, .bold).monospacedDigit())
                .foregroundStyle(Theme.Types.camera)
                .labelStyle(.titleAndIcon)
                .lineLimit(1)
                .fixedSize()
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(Text(String(format: String(localized: "Камер впереди: %lld"), count)))
        }
    }
}
