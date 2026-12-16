//
//  CarPlayBottomLayout.swift
//  RadarMap
//
//  Низ карты в машине с машиной внизу (29.11, Р1 — «внизу, как у Яндекса»).
//  Машина стоит по центру внизу, и плашки низа — улица слева, прибор плитки
//  или док экрана машины справа — оставляют ей зазор по горизонтали (её
//  ширина и по 12 pt с боков); не хватает — сначала уходит улица и сжимается
//  прибор, а плитка, где места нет и сжатому прибору, ставит машину над ним.
//
//  Чистое решение, покрыто CarPlayTileTests; полоса пути (carRail) —
//  CarPlayRailLayoutTests.
//

import Foundation

extension CarPlaySurface {

    // MARK: - Плитка

    /// Что показывает прибор плитки (Р2: при ведении — без времени в пути и
    /// прибытия, их рисует системная полоса).
    enum TileGauge: Equatable, Sendable {
        /// Скорость, знак, камера и подпись (TileLine): «строим маршрут»,
        /// призрак, поездка без маршрута.
        case wide
        /// Скорость, знак и камера с расстоянием.
        case full
        /// Скорость и знак.
        case compact

        /// Сколько он просит, точки (оценка с запасом на крупный текст).
        var width: Double {
            switch self {
            case .wide:    Double(AppConfig.carPlayGaugeArrivalWidth)
            case .full:    AppConfig.carPlayGaugeFullWidth
            case .compact: AppConfig.carPlayGaugeCompactWidth
            }
        }
    }

    /// Раскладка низа плитки.
    struct TileLayout: Equatable, Sendable {
        /// Сколько ширины у прибора, точки.
        var gaugeRoom: Double
        /// Ширина под плашку улицы, точки; nil — без улицы.
        var streetWidth: Double?
        /// Правее машины нет места и сжатому прибору — машина над ним.
        var carAboveGauge: Bool
        /// Верхняя кромка прибора, точки от верха плитки.
        var gaugeTop: Double

        /// Влезает ли «камер впереди N» в прибор `gauge` (план 29.11, Д.3):
        /// уходит раньше расстояния до камеры, и только правее машины — узкую
        /// плитку, где машина над прибором, он не расширяет.
        func fitsCamerasAhead(_ gauge: TileGauge) -> Bool {
            !carAboveGauge && gauge != .compact && gaugeRoom >= gauge.width + AppConfig.carPlayGaugeAheadWidth
        }

        /// Самый широкий прибор, что влезает, со счётчиком камер, если влезает и он.
        var widestGaugeWidth: Double {
            [true, false].map { extra in
                let gauge = CarPlaySurface.tileGauge(room: gaugeRoom, extra: extra)
                return gauge.width + (fitsCamerasAhead(gauge) ? AppConfig.carPlayGaugeAheadWidth : 0)
            }.max() ?? 0
        }
    }

    /// Подпись широкого прибора плитки.
    enum TileLine: Equatable, Sendable {
        /// «Строим маршрут…» — ответ на касание Дом/Работа.
        case building
        /// Прибытие по маршруту, пока его не рисует системная полоса плитки:
        /// маршрут без поездки (выбор) или ведение уступлено (09.12).
        case arrival
        /// Дорога на работу без маршрута (призрак).
        case ghost
        /// Поездка без маршрута: «12,4 км», «в пути 24 мин» (09.12).
        case trip
    }

    /// Какая подпись у прибора: постройка → своё прибытие → призрак → поездка.
    /// При ведении навигационной сессией (`ownsArrival` false) ни прибытия, ни
    /// призрака, ни поездки (Р2): время рисует системная полоса плитки.
    static func tileLine(building: Bool, hasRoute: Bool, ownsArrival: Bool = false, hasGhost: Bool,
                         tripActive: Bool) -> TileLine? {
        if building { return .building }
        guard !hasRoute else { return ownsArrival ? .arrival : nil }
        if hasGhost { return .ghost }
        return tripActive ? .trip : nil
    }

    /// Рисует ли прибытие на плитке сама машина: только навигационная сессия
    /// (ведение, не уступленное другому навигатору). Карточки выбора
    /// `CPTripPreview` — на экране машины, плитке они времени не дают.
    static func tileSystemDrawsArrival(phase: NavigationFlow.Phase, yielded: Bool) -> Bool {
        NavigationFlow.carGuides(phase: phase, choosing: false, yielded: yielded)
    }

    /// Как прибытие или поездка встают в прибор.
    enum TileExtra: Equatable, Sendable {
        /// Широкий прибор: крупное число и строка под ним за разделителем.
        case line
        /// Полный прибор: только число («09:12», «12,4 км») — в месте счётчика
        /// «камер впереди» (плитка 672: 224 + 56 из 288). Широкий прибор
        /// просит 340 pt правее машины и на обычных плитках не встаёт; камеру
        /// с расстоянием они не вытесняют никогда.
        case short
    }

    static func tileExtra(line: TileLine?, gauge: TileGauge, layout: TileLayout) -> TileExtra? {
        guard line == .trip || line == .arrival else { return nil }
        if gauge == .wide { return .line }
        return layout.fitsCamerasAhead(gauge) ? .short : nil
    }

    /// Какой прибор влезает в `room`; `extra` — есть подпись без маршрута.
    static func tileGauge(room: Double, extra: Bool) -> TileGauge {
        if extra, room >= TileGauge.wide.width { return .wide }
        return room >= TileGauge.full.width ? .full : .compact
    }

    /// - Parameters:
    ///   - width, height: плитка целиком (карта лежит и под безопасной зоной);
    ///     машина — по центру ширины.
    ///   - safeLeading, safeTrailing, safeBottom: безопасная зона плитки — от
    ///     неё отступают прибор и улица.
    ///   - cursorWidth: ширина значка «я» на экране (CursorStyle.screenWidth).
    static func tileLayout(width: Double, height: Double, safeLeading: Double = 0, safeTrailing: Double = 0,
                           safeBottom: Double = 0, cursorWidth: Double = CursorStyle.largestWidth) -> TileLayout {
        let inset = AppConfig.carPlayGaugeInset
        let left = max(0, safeLeading) + inset
        let right = width - max(0, safeTrailing) - inset
        let band = cursorWidth / 2 + AppConfig.carPlayMeSideGapPoints
        let gaugeTop = height - max(0, safeBottom) - inset - AppConfig.carPlayGaugeHeight
        let streetAllowed = width >= Double(AppConfig.carPlayTileStreetWidth)
        let beside = right - (width / 2 + band)
        if beside >= TileGauge.compact.width {
            let street = width / 2 - band - left
            return TileLayout(gaugeRoom: beside,
                              streetWidth: streetAllowed && street >= AppConfig.carPlayStreetMinWidth ? street : nil,
                              carAboveGauge: false, gaugeTop: gaugeTop)
        }
        // Рядом места нет (узкая плитка): строка низа — на всю ширину, машина над ней.
        let room = max(0, right - left)
        let street = room - tileGauge(room: room, extra: false).width - 8
        return TileLayout(gaugeRoom: room,
                          streetWidth: streetAllowed && street >= AppConfig.carPlayStreetMinWidth ? street : nil,
                          carAboveGauge: true, gaugeTop: gaugeTop)
    }

    /// Нижний отступ подписи данных на плитке (её левый нижний угол), точки от
    /// края безопасной зоны: над строкой низа, если слева в ней улица или
    /// прибор на всю ширину; угол свободен — у самого края.
    static func tileAttributionBottom(width: Double, height: Double, safeLeading: Double = 0,
                                      safeTrailing: Double = 0, safeBottom: Double = 0,
                                      cursorWidth: Double = CursorStyle.largestWidth) -> Double {
        let layout = tileLayout(width: width, height: height, safeLeading: safeLeading, safeTrailing: safeTrailing,
                                safeBottom: safeBottom, cursorWidth: cursorWidth)
        let edge = AppConfig.carPlayGaugeInset
        guard layout.streetWidth != nil || layout.carAboveGauge else { return edge }
        return edge + AppConfig.carPlayGaugeHeight + AppConfig.carPlayAttributionGap
    }

    /// Где «я» на плитке (0 — верх, 1 — низ): доля `share` высоты, но низ
    /// значка (`cursorHalf` — половина с полями и ростом под наклоном) не ниже
    /// безопасной зоны — при ведении система рисует там свою полосу прибытия,
    /// если кладёт её в безопасную зону (на симуляторе не замерено, 29.11), — и
    /// не на приборе, когда машина над ним (`gaugeTop`).
    static func tileMeY(height: Double, safeBottom: Double, cursorHalf: Double = CursorStyle.largestHalfHeight,
                        share: Double = AppConfig.carPlayDashboardMeY, gaugeTop: Double? = nil) -> Double {
        guard height > 0 else { return share }
        let gap = AppConfig.carPlayMeBottomGapPoints
        var y = min(share * height, height - max(0, safeBottom) - cursorHalf - gap)
        if let gaugeTop { y = min(y, gaugeTop - cursorHalf - gap) }
        // Совсем низкая плитка: выше середины машину не ставим.
        return max(min(share, 0.5), y / height)
    }

    /// «Я» на плитке по раскладке: `share` — доля кадра (DriveCamera.Frame.carShare;
    /// без курса у камеры — ниже доли-цели). Узкая плитка (машина над прибором)
    /// — прежняя доля `carPlayNarrowTileMeY`.
    static func tileMeY(width: Double, height: Double, safeLeading: Double, safeTrailing: Double,
                        safeBottom: Double, cursor: CursorStyle, share: Double) -> Double {
        let layout = tileLayout(width: width, height: height, safeLeading: safeLeading, safeTrailing: safeTrailing,
                                safeBottom: safeBottom, cursorWidth: cursor.screenWidth)
        let target = layout.carAboveGauge ? AppConfig.carPlayNarrowTileMeY : AppConfig.carPlayDashboardMeY
        return tileMeY(height: height, safeBottom: safeBottom, cursorHalf: cursor.screenHalfHeight,
                       share: min(share, target), gaugeTop: layout.carAboveGauge ? layout.gaugeTop : nil)
    }

    // MARK: - Экран машины

    /// Низ экрана машины: улица — в левом углу, док (скорость со знаком и
    /// вторая капсула) — у правого края; середина — машине.
    struct CarDockLayout: Equatable, Sendable {
        /// Ширина под плашку улицы, точки; nil — без улицы.
        var streetWidth: Double?
        /// Ширина под вторую капсулу дока (прибытие, призрак, поездка), точки; nil — её нет.
        var secondWidth: Double?
        /// Круг скорости правее машины: целиком, уменьшенный или никак.
        var speed: Speed
        /// Место правее машины до кнопок карты, точки.
        var room: Double = 0

        /// Капсула прибытия: целиком (значок, время, «22:01 · 12,8 км», камеры)
        /// или сжатая (время и строка под ним); nil — не влезает. По той же
        /// ступени — капсула поездки (значок и «камер: N» только целиком).
        var arrival: Arrival? {
            guard let secondWidth else { return nil }
            if secondWidth >= AppConfig.carPlayDockEtaWidth { return .full }
            return secondWidth >= AppConfig.carPlayDockEtaCompactWidth ? .compact : nil
        }
    }

    enum Speed: Equatable, Sendable {
        case full, compact, hidden

        /// Во сколько раз уменьшен круг.
        var scale: Double {
            switch self {
            case .full:    1
            case .compact: AppConfig.carPlaySpeedBadgeCompactScale
            case .hidden:  0
            }
        }
    }

    enum Arrival: Equatable, Sendable {
        case full, compact
    }

    /// Потолок текста панели поездки на ступени `step`: ступень минус поля
    /// панели (2 × 12, Theme.Space.inset); значка в панели с 10.12 нет.
    /// Длинная подпись («yoʻlda 1 soat 25 daqiqa · kameralar: 12» — около
    /// 300 pt) переносится, а не раздвигает док на машину.
    static func tripTextWidth(_ step: Arrival) -> Double {
        (step == .full ? AppConfig.carPlayDockEtaWidth : AppConfig.carPlayDockEtaCompactWidth) - 24
    }

    /// - Parameters:
    ///   - windowWidth: окно машины целиком; машина — по центру.
    ///   - hudLeading: от левого края окна до левого края HUD (безопасная зона —
    ///     в навигации это системные карточки — и поля HUD).
    ///   - dockTrailing: от правого края окна до правого края дока (кнопки карты).
    ///   - limitBadge: у машины слева стоит знак смены лимита (EngineCarDecor) —
    ///     плашка улицы его не закрывает.
    static func carDock(windowWidth: Double, hudLeading: Double, dockTrailing: Double,
                        cursorWidth: Double = CursorStyle.largestWidth, limitBadge: Bool = false) -> CarDockLayout {
        let center = windowWidth / 2
        let band = cursorWidth / 2 + AppConfig.carPlayMeSideGapPoints
        let leftEdge = limitBadge
            ? min(center - band, center - Double(AppConfig.limitBadgeGapPoints) - AppConfig.carPlayLimitBadgeWidth
                  - AppConfig.carPlayMeSideGapPoints)
            : center - band
        let street = leftEdge - hudLeading
        let right = windowWidth - dockTrailing - (center + band)
        let badge = AppConfig.carPlaySpeedBadgeWidth
        // Узкое окно (~400 pt и уже): круг скорости иначе лёг бы на значок.
        let speed: Speed = right >= badge ? .full
            : right >= badge * AppConfig.carPlaySpeedBadgeCompactScale ? .compact : .hidden
        let second = right - badge - 10
        return CarDockLayout(streetWidth: street >= AppConfig.carPlayStreetMinWidth ? street : nil,
                             secondWidth: speed == .full && second >= AppConfig.carPlayDockSecondMinWidth ? second : nil,
                             speed: speed, room: right)
    }

    // MARK: - Полоса пути (этап Б плана 16.12)

    /// Полоса пути на экране машины, точки окна.
    struct CarRail: Equatable, Sendable {
        /// Ось полосы от левого края окна.
        var centerX: Double
        /// Концы дорожки от верха окна: сверху финиш, снизу старт.
        var top: Double
        var bottom: Double
        /// Отметка «я» и флажок финиша — на концах дорожки выходят за них на полразмера.
        var mark: Double

        var height: Double { bottom - top }
        /// Что занимает полоса вместе с отметками.
        var minX: Double { centerX - mark / 2 }
        var maxX: Double { centerX + mark / 2 }
        var minY: Double { top - mark / 2 }
        var maxY: Double { bottom + mark / 2 }
    }

    /// Полоса пути у правого края: правой кромкой — на кромке дока (поле HUD
    /// от безопасной зоны и зазор от колонки кнопок карты, `buttonsTrailing` —
    /// mapButtonSafeAreaLayoutGuide), сверху — от бара с полем HUD, снизу — над
    /// доком. nil — дорожка короче `carPlayRailMinHeight`.
    static func carRail(windowWidth: Double, windowHeight: Double, safeTop: Double, safeBottom: Double,
                        safeTrailing: Double, buttonsTrailing: Double, hudInset: Double, buttonGap: Double,
                        mark: Double = AppConfig.carPlayRailMarkSize) -> CarRail? {
        let trailing = max(max(0, safeTrailing) + hudInset, max(0, buttonsTrailing) + buttonGap)
        let centerX = windowWidth - trailing - mark / 2
        let top = max(0, safeTop) + hudInset + mark / 2
        let dockTop = windowHeight - max(0, safeBottom) - hudInset - Double(AppConfig.carPlayDockHeight)
        let bottom = dockTop - buttonGap - mark / 2
        guard centerX - mark / 2 >= 0, bottom - top >= AppConfig.carPlayRailMinHeight else { return nil }
        return CarRail(centerX: centerX, top: top, bottom: bottom, mark: mark)
    }
}
