//
//  CarPlaySurface.swift
//  RadarMap
//
//  Три места, где в машине стоит наша карта, и чем они различаются.
//
//  • Экран машины (`car`) — навигатор: один наклон ведения, жесты шаблона,
//    дома по настройке, полная частота кадров у камеры и манёвра.
//  • Плитка главного экрана (`dashboard`) — только взгляд: без жестов, «я»
//    внизу по центру (tileMeY, 29.11); во «Вождении 3D» — тот же облик, что у
//    машины, с тем же углом ведения (55°) и упрощением первой на тёплом телефоне
//    (Drive3D.TileLevel).
//  • Приборка (`cluster`, 25.H2) — карта под глазами водителя, в окне
//    кластера рядом со спидометром машины. Она идёт ВТОРОЙ картой на движке
//    одновременно с экраном машины или плиткой (телефонная карта при
//    подключённой машине уже уступает — RootView), и картинка в машину
//    рисуется на телефоне в держателе под солнцем. Поэтому всё, что тянет
//    тайлы и кадры, здесь выключено: плоско (наклон тянет к горизонту втрое
//    больше тайлов), без домов, только дорога, малая частота кадров. Камеры,
//    маршрут и знак лимита — остаются: ради них приборка и нужна.
//
//  Чистое решение, покрыто CarPlayClusterTests.
//

import Foundation

nonisolated enum CarPlaySurface: Equatable, Sendable {
    case car, dashboard, cluster

    /// Метка строки здоровья карты в журнале (engineHealthLogSeconds, Log.carplay).
    var healthTag: String {
        switch self {
        case .car:       "машина"
        case .dashboard: "плитка"
        case .cluster:   "приборка"
        }
    }

    /// Жесты движка. В окне CarPlay касаний нет вовсе, но плитка и приборка —
    /// только для взгляда: случайный жест снимал бы слежение, а вернуть его
    /// там нечем (нет «к себе»).
    var interactive: Bool { self == .car }

    /// Наклон по скорости. Приборка — всегда сверху: экран маленький, а
    /// наклон — лишние тайлы у горизонта на второй карте (нагрузка, 25.H2).
    func pitchAllowed(performance: PerformanceMode) -> Bool {
        self != .cluster && performance == .full
    }

    /// Дома (тумблер «Дома»): на приборке — никогда; на плитке — только во
    /// «Вождении 3D» (48): там дома низкие (×0,45, ≤ 15 м) и при 55° дорогу не
    /// закрывают; полная высота при 58° закрывала (40J). Тёплый телефон гасит
    /// их видимостью (Drive3D.TileLevel), а не этим флагом: его смена —
    /// перезагрузка стиля.
    func houses(setting: Bool, drive3D: Bool = false) -> Bool {
        switch self {
        case .car: setting
        case .dashboard: setting && drive3D
        case .cluster: false
        }
    }

    /// Потолок наклона: плитка — `carPlayDashboard3DMaxPitch` во «Вождении 3D»
    /// (48), иначе `carPlayDashboardMaxPitch` (40J), оба с 09.12 — угол
    /// ведения; остальные — потолок движка.
    func maxPitch(drive3D: Bool) -> Double {
        guard self == .dashboard else { return AppConfig.engineMapPitchDegrees }
        return drive3D ? AppConfig.carPlayDashboard3DMaxPitch : AppConfig.carPlayDashboardMaxPitch
    }

    var maxPitch: Double { maxPitch(drive3D: false) }

    /// Малая частота кадров (как под полноэкранной тревогой, engineHotFPS):
    /// приборку читают боковым зрением, плавность там не видна, а кадры —
    /// это телефон, который греется.
    var lowFrameRate: Bool { self == .cluster }

    /// «Только дорога» всегда, не по скорости: на приборке окрестность не
    /// нужна и стоя.
    var alwaysDeclutter: Bool { self == .cluster }

    /// Подпись данных — внизу: у плитки в левом углу (верх — карточка
    /// манёвра, правый угол — прибор; план 03.12, 6.4), у экрана машины справа.
    var attributionAtLeading: Bool { self == .dashboard }

    /// Незакрытая часть плитки: снизу справа прибор (с 09.11), и камера позади
    /// или сбоку стоя не должна уходить под него; под прибором — безопасная
    /// зона плитки. С 29.11 машина стоит в строке прибора, и камера сбоку от
    /// неё держится левее прибора (`cornerTop`/`cornerWidth`, по tileLayout).
    static func dashboardClear(width: Double, height: Double, safeLeading: Double = 0, safeTrailing: Double = 0,
                               safeBottom: Double = 0,
                               cursorWidth: Double = CursorStyle.largestWidth) -> DriveCamera.Clear {
        let layout = tileLayout(width: width, height: height, safeLeading: safeLeading, safeTrailing: safeTrailing,
                                safeBottom: safeBottom, cursorWidth: cursorWidth)
        // Самый широкий прибор, что влезает (с подписью без маршрута или камерами впереди).
        let gauge = min(layout.gaugeRoom, layout.widestGaugeWidth)
        return DriveCamera.Clear(bottom: (Double(AppConfig.carPlayGaugeKeepReserve) + max(0, safeBottom)) / max(1, height),
                                 width: width, topKeepPoints: DriveCamera.keepMarginPoints,
                                 cornerTop: layout.gaugeTop / max(1, height),
                                 cornerWidth: max(0, safeTrailing) + AppConfig.carPlayGaugeInset + max(0, gauge),
                                 cornerLeftWidth: layout.streetWidth.map {
                                     max(0, safeLeading) + AppConfig.carPlayGaugeInset + $0
                                 } ?? 0)
    }

    /// Незакрытая часть экрана машины: сверху бар (безопасная зона), снизу
    /// строка плашки улицы, сбоку кнопки карты.
    /// С 29.11 машина в строке дока и плашки улицы: `dock` и `street` —
    /// сколько точек от правого и левого края окна они занимают (carDock);
    /// камера сбоку держится между ними.
    static func carClear(width: Double, height: Double, safeTop: Double, safeBottom: Double,
                         side: Double, dock: Double = 0, street: Double = 0) -> DriveCamera.Clear {
        DriveCamera.Clear(top: safeTop / max(1, height),
                          bottom: carBottomReserve(safeBottom: safeBottom) / max(1, height),
                          width: width, side: side + AppConfig.engineKeepSidePoints,
                          topKeepPoints: DriveCamera.keepMarginPoints,
                          cornerTop: (height - max(0, safeBottom) - 12 - Double(AppConfig.carPlayDockHeight))
                              / max(1, height),
                          cornerWidth: max(0, dock), cornerLeftWidth: max(0, street))
    }

    /// Сколько низа окна машины занимают док и плашка улицы (для carClear):
    /// по той же раскладке, что HUD; вторая капсула — только когда она есть.
    static func carCorners(windowWidth: Double, hudLeading: Double, dockTrailing: Double,
                           cursorWidth: Double = CursorStyle.largestWidth,
                           secondShown: Bool, weatherShown: Bool = false) -> (dock: Double, street: Double) {
        let layout = carDock(windowWidth: windowWidth, hudLeading: hudLeading, dockTrailing: dockTrailing,
                             cursorWidth: cursorWidth)
        var dock = dockTrailing + AppConfig.carPlaySpeedBadgeWidth * layout.speed.scale
        if secondShown, let second = layout.secondWidth { dock += 10 + second }
        if weatherShown, layout.fitsWeather(second: secondShown ? layout.secondWidth : nil) {
            dock += AppConfig.carPlayDockWeatherWidth
        }
        return (dock, layout.streetWidth.map { hudLeading + $0 } ?? 0)
    }

    /// Сколько точек снизу окна машины закрыто: поле HUD и строка плашки улицы
    /// с доком — по краям; камера позади и сбоку под них не уходит.
    static func carBottomReserve(safeBottom: Double) -> Double {
        max(0, safeBottom) + 12 + AppConfig.carPlayStreetRowPoints
    }

    /// Где «я» по высоте окна машины (0 — верх, 1 — низ): доля `share` поля от
    /// бара до низа, но низ значка (`cursorHalf` — половина с полями и ростом
    /// под наклоном) не ниже `carPlayMeBottomGapPoints` над полем HUD. До 29.11
    /// пол стоял над строкой плашки улицы: она была по центру, теперь — в
    /// левом углу (carDock), и середина низа — машине.
    static func carMeY(height: Double, safeTop: Double, safeBottom: Double,
                       share: Double = AppConfig.carPlayMeShare,
                       cursorHalf: Double = CursorStyle.largestHalfHeight) -> Double {
        guard height > 0 else { return AppConfig.mapMeY }
        let top = max(0, safeTop) + 12
        let bottom = height - max(0, safeBottom) - 12
        guard bottom > top else { return AppConfig.mapMeY }
        let wanted = top + (bottom - top) * share
        let floor = bottom - max(0, cursorHalf) - AppConfig.carPlayMeBottomGapPoints
        // Совсем низкое окно: предел поставил бы машину выше середины.
        let y = floor > (top + bottom) / 2 ? min(wanted, floor) : wanted
        return y / height
    }

    /// Чип на плитке, когда карте неоткуда взять тайлы. Как на экране машины,
    /// но только если и скачанной области здесь нет: со своей областью карта
    /// рисуется, и «нет сети» водителю ничего не объясняет.
    enum TileMapChip: Equatable, Sendable {
        case noNetwork(compact: Bool)
        case serverDown(compact: Bool)
    }

    static func tileMapChip(isOnline: Bool, tileServerDown: Bool, hasOfflineArea: Bool,
                            width: CGFloat) -> TileMapChip? {
        guard !(isOnline && !tileServerDown), !hasOfflineArea else { return nil }
        // Ширина ещё не измерена (0) — значком: текст на неизвестной ширине может не влезть.
        let compact = width < AppConfig.carPlayTileChipTextWidth
        return isOnline ? .serverDown(compact: compact) : .noNetwork(compact: compact)
    }

    /// «Я» по высоте окна — своя доля; nil — по раскладке: экран машины —
    /// между баром и низом (carMeY), плитка — внизу по центру (tileMeY, 29.11).
    var fixedMeY: Double? {
        switch self {
        case .car, .dashboard: nil
        case .cluster:         AppConfig.carPlayClusterMeY
        }
    }
}

/// Подключена ли машина: основная сцена или хотя бы одна плитка главного
/// экрана. Плитка приходит и без основной сцены (RadarMap не открывали на
/// экране машины) — по одной основной приложение считало себя в кармане: без
/// непрерывного GPS, опроса пробок и отметок плитка стояла пустой.
nonisolated struct CarPlayPresence: Equatable, Sendable {
    private var main = false
    private var dashboards = 0

    var isConnected: Bool { main || dashboards > 0 }

    mutating func setMain(_ connected: Bool) { main = connected }

    /// Счётчиком: поздний didDisconnect старой плитки приходит после
    /// didConnect новой и не должен гасить живую.
    mutating func dashboardChanged(connected: Bool) {
        dashboards = max(0, dashboards + (connected ? 1 : -1))
    }
}
