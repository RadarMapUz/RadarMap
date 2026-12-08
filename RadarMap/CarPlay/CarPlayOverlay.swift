//
//  CarPlayOverlay.swift
//  RadarMap
//
//  HUD поверх карты/схемы CarPlay: док (скорость | камера | прибытие),
//  баннеры манёвра и приближения, чип жары.
//
//  Отдельная вью — это изолятор пер-тиковых чтений, тот же принцип, что
//  MapTickGates на телефоне: скорость, дистанции и уровень тревоги меняются
//  каждый GPS-фикс, и пока они читались в body самого экрана, каждый тик
//  переоценивал всё дерево вместе с UIViewRepresentable карты и обеими
//  раскладками ViewThatFits. Здесь пересборка стоит маленький HUD, не карту.
//

import SwiftUI
import MapKit

struct CarPlayOverlay: View {
    @Environment(AppEnvironment.self) private var env
    /// Свой баннер манёвра. Выключен, пока манёвр рисует сама машина
    /// (навигационная сессия CarPlay).
    var showsManeuver = true
    /// Источник плашки улицы (29.F): читает её только CarStreetSlot.
    var street: CarPlayMapModel?
    /// Сколько занимают кнопки карты по краям окна (CarPlayWindowRoot →
    /// mapButtonSafeAreaLayoutGuide): док у правого края встаёт левее них.
    var buttonInsets = EdgeInsets()
    /// Ведение на паузе «Нет сигнала GPS» — плашку об этом рисует система.
    var systemLocating = false
    /// Безопасная зона окна — от неё уже отступает весь HUD.
    @State private var safe = EdgeInsets()
    /// Ширина HUD. Меняется только со сменой экрана, а не тиком: решение
    /// «влезает ли третья зона» раньше принимал ViewThatFits, раскладывая обе
    /// версии дока на КАЖДЫЙ фикс (perf-аудит 07.10, п. 12).
    @State private var width: CGFloat = 0

    /// Свой манёвр и прибытие — только в ведении (NavigationFlow): маршрут
    /// без поездки — это выбор с «Поехали» на телефоне, а не «через 300 м
    /// направо» без голоса (сценарий D1, 20.10).
    private var isGuiding: Bool {
        NavigationFlow.phase(hasRoute: env.route.isActive, isTripActive: env.location.isTripActive) == .guiding
    }

    // MARK: - Раскладка

    var body: some View {
        VStack(spacing: 0) {
            HStack(alignment: .top, spacing: 10) {
                // Ведение уступлено другому навигатору (Р8): его поворот на
                // экране машины главнее нашего — линия и время остаются.
                if showsManeuver, isGuiding, !env.isGuidanceYielded,
                   let step = env.route.nextStep {
                    maneuverBanner(step: step)
                        .driveFrameProbe("манёвр", surface: CarPlaySurface.car.healthTag)
                }
                // Камеры наверху нет: до 11.10 тут стоял второй баннер той же
                // камеры, что и в углу снизу, — одна цифра дважды на экране.
                // Тревогу несёт нижняя карточка (кольцо, кромка, тип, знак).
                Spacer(minLength: 0)
            }
            // Состояния, о которых водитель обязан узнать: нет разрешения,
            // нет сети, жара, объявление владельца. Раньше здесь был только
            // чип жары — про серую карту без сети машина молчала.
            HStack {
                CarPlayStatusChips(systemLocating: systemLocating)
                Spacer(minLength: 0)
            }
            Spacer(minLength: 0)
            dock
        }
        // Колонку своих кнопок CarPlay кладёт в safe area, и сторона зависит от
        // системы машины. Раньше здесь стоял отступ 76 pt справа — в машине с
        // кнопками слева панель уехала бы прямо под них.
        //
        // Отступ по ВСЕМ сторонам, а не только по горизонтали: свои кнопки
        // («Куда», предупреждение) CarPlay держит в верхних углах и резервирует
        // под них верхнюю safe area. Пока мы уважали только горизонталь, баннер
        // приближения заезжал под них и обрезался ровно на самом важном — на
        // типе камеры и знаке ограничения.
        // Безопасную зону окна HUD уважает сам (он не игнорирует её, в
        // отличие от карты под ним); `.safeAreaPadding()` без длины добавлял
        // к ней ещё системные ~16 pt с каждой стороны — на 800×480 это треть
        // высоты баннера манёвра (10.7).
        .padding(.horizontal, 14)
        .padding(.vertical, 12)
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
        .onGeometryChange(for: EdgeInsets.self) { $0.safeAreaInsets } action: { safe = $0 }
        .motionAnimation(Motion.standard, value: env.route.isActive)
        // HUD — только показывает: касаний в окне машины нет (осмотр и зум
        // приходят командами шаблона), и ничего перехватывать он не должен.
        .allowsHitTesting(false)
    }

    // MARK: - Приборная панель

    /// Низ экрана: скорость со знаком — кругом в углу, камера и прибытие —
    /// капсулами по размеру своего текста. Как у Amap и Яндекса.
    ///
    /// До 11.10 здесь была одна широкая плашка на три зоны. В CarPlay
    /// Simulator на 800×480 она легла на середину карты — туда, куда смотрят
    /// на дорогу и машину, — и при этом обрезала текст («Камер…» вместо
    /// «Камер рядом нет»): ширина делилась на трети, а не по содержимому.
    /// Теперь элементы занимают ровно свой текст.
    ///
    /// С 12.10 док — у ПРАВОГО края, вплотную слева от кнопок карты, а не
    /// у левого края безопасной зоны. В навигации левый край зоны начинается
    /// сразу за системными карточками (манёвр, прибытие), и док вставал
    /// посреди карты — на дорогу перед машиной («расположены вещи не
    /// правильно», владелец, 12.10). Справа он группируется с кнопками, а
    /// скорость со знаком лимита стоит крайней — одно место для «еду/можно».
    ///
    /// С 21.10 камеры в доке нет (CarPlayCameraCue): Руководство CarPlay
    /// (стр. 7, 36) своих панелей поверх карты не любит, Waze и Google Maps
    /// держат в углу только скорость с лимитом, а о камере говорят системный
    /// баннер и подпись «400 м» у её значка на самой карте. Док — скорость со
    /// знаком; прибытие или призрак — только пока их не рисует сама машина.
    private var dock: some View {
        let ownArrival = showsManeuver && isGuiding && env.route.isActive
        let bottom = bottomRow
        let layout = bottom.layout
        // Вторая капсула — правее машины или никак: прибытие — целиком или
        // сжатым, подпись призрака — сжимается.
        let second = layout.secondWidth
        let secondFits = ownArrival ? layout.arrival != nil : second != nil
        let items = CarPlayCameraCue.dock(ownArrival: ownArrival,
                                          hasRoute: env.route.isActive,
                                          hasGhost: env.commuteLive.display != nil,
                                          fitsSecond: Self.fitsRoute(hudWidth: width) && secondFits)
        return HStack(alignment: .bottom, spacing: 10) {
            // Плашка улицы (29.F) — в левом углу (29.11): середина низа —
            // машине, и улица не шире места левее неё (carDock).
            CarStreetSlot(model: street, bottom: bottom)
            Spacer(minLength: 0)
            if items.contains(.arrival) {
                pill { CarEtaCell(compact: layout.arrival == .compact) }
                    .driveFrameProbe("капсула", surface: CarPlaySurface.car.healthTag)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            } else if items.contains(.ghost), let ghost = env.commuteLive.display {
                // Дорога на работу без маршрута (8.8.3б): прибытие по своим
                // поездкам — на месте капсулы прибытия маршрута; подпись —
                // не шире места правее машины.
                pill { ghostCell(ghost, maxWidth: second.map { CGFloat($0) - 28 - 50 }) }
                    .driveFrameProbe("капсула", surface: CarPlaySurface.car.healthTag)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
            // Явление погоды рядом с лимитом (3.6) — первым уходит при нехватке места.
            if let hazard = env.weatherToday.liveHazard,
               layout.fitsWeather(second: layout.secondUsed(arrival: items.contains(.arrival),
                                                            ghost: items.contains(.ghost))) {
                CarWeatherBadge(window: hazard)
                    .transition(.opacity)
            }
            // Узкое окно: круг скорости меньше или никак — на значок он не ложится.
            if layout.speed != .hidden {
                CarSpeedBadge()
                    .scaleEffect(CGFloat(layout.speed.scale), anchor: .bottomTrailing)
                    .driveFrameProbe("скорость", surface: CarPlaySurface.car.healthTag)
            }
        }
        // Левее кнопок карты: HUD уже отступил на безопасную зону и 14 pt,
        // добираем до ширины колонки кнопок и 8 pt воздуха.
        .padding(.trailing, dockTrailingPadding)
        .frame(height: AppConfig.carPlayDockHeight, alignment: .bottom)
    }

    private var dockTrailingPadding: CGFloat { max(0, buttonInsets.trailing + 8 - safe.trailing - 14) }

    /// Где машина и что рядом с ней влезает: окно — HUD с его полями и
    /// безопасной зоной, машина — по центру окна (карта под HUD на всё окно).
    private var bottomRow: CarStreetSlot.Bottom {
        let window = Double(width + safe.leading + safe.trailing)
        let leading = Double(safe.leading) + 14
        let trailing = Double(safe.trailing) + 14 + Double(dockTrailingPadding)
        let cursorWidth = env.settings.cursorStyle.screenWidth
        return CarStreetSlot.Bottom(window: window, leading: leading, trailing: trailing, cursorWidth: cursorWidth)
    }

    /// Общая подложка капсулы низа: тёмное стекло темы, кромка, тень. Размер —
    /// по содержимому (`fixedSize`): обрезать текст ради ровной сетки нельзя.
    private func pill<Content: View>(edge: Color = Theme.stroke, edgeWidth: CGFloat = 1,
                                     @ViewBuilder _ content: () -> Content) -> some View {
        content()
            .fixedSize()
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            // Подъём без размытия (см. круг скорости выше).
            .background {
                CarPlayLift(shape: RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous),
                            fill: Theme.background.opacity(0.94))
            }
            .overlay(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)
                .stroke(edge, lineWidth: edgeWidth))
    }

    /// Влезает ли третья зона (прибытие): ширина дока — ширина HUD без его
    /// отступов, но не шире потолка острова; минус внутренние поля.
    static func fitsRoute(hudWidth: CGFloat) -> Bool {
        let dock = min(hudWidth - 28, AppConfig.carPlayDockMaxWidth) - 36
        return dock >= AppConfig.carPlayDockThreeZoneWidth
    }

    /// Значок карточки: квадрат со скруглением, глиф по центру. Один на все
    /// карточки низа — камера, состояние, прибытие читаются как семья.
    static func glyphTile(_ symbol: String, fill: some ShapeStyle, glyph: Color) -> some View {
        Image(systemName: symbol)
            .font(.dense(19, .bold))
            .symbolRenderingMode(.hierarchical)
            .foregroundStyle(glyph)
            .frame(width: 40, height: 40)
            .background(fill, in: RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous))
    }

    /// Призрак: «9:12» крупно, «Работа · +4 мин к обычному» мелко — те же
    /// слова, что на панели поездки телефона (GhostText).
    private func ghostCell(_ ghost: CommuteLiveService.Display, maxWidth: CGFloat? = nil) -> some View {
        HStack(spacing: 10) {
            Self.glyphTile(GhostText.symbol(ghost), fill: Theme.quietFill, glyph: Theme.accent)
            VStack(alignment: .leading, spacing: 1) {
                Text(verbatim: Formatting.clock(ghost.arrival))
                    .font(.denseNumeral(24, .heavy).monospacedDigit())
                    .foregroundStyle(Theme.textPrimary)
                    .contentTransition(.numericText())
                // Длинная подпись («Работа · на 12 мин позже 9:00 · пробка») не
                // раздвигает док под кнопки карты: потолок ширины капсулы.
                Text(verbatim: GhostText.caption(ghost))
                    .font(.dense(12, .semibold))
                    .foregroundStyle(GhostText.tint(ghost))
                    .lineLimit(1)
                    .truncationMode(.tail)
                    .frame(maxWidth: min(AppConfig.carPlayGhostCaptionMaxWidth, max(0, maxWidth ?? .infinity)),
                           alignment: .leading)
            }
        }
    }

    // MARK: - Верхние баннеры

    /// Манёвр: «через 300 м — направо на Амира Темура».
    ///
    /// Сама инструкция — первичный текст, дистанция — вторичный по цвету:
    /// водитель ищет глазами «куда», а не «сколько». Раньше было наоборот —
    /// имя улицы стояло самым мелким текстом баннера (12 pt), при том что
    /// у Google и Apple именно оно доминирует.
    /// Синяя карточка с белым текстом — та же, что на телефоне (вариант А,
    /// 10.10): манёвр узнаётся одним видом на обоих экранах.
    private func maneuverBanner(step: RouteStep) -> some View {
        HStack(spacing: 12) {
            Image(systemName: step.icon)
                .font(.dense(24, .bold))
                .foregroundStyle(Theme.onAccentFill)
                .frame(width: 50, height: 50)
                .background(Theme.onAccentFill.opacity(0.18),
                            in: RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous))
            VStack(alignment: .leading, spacing: 1) {
                CarManeuverDistance()
                Text(step.compactInstruction)
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.onAccentFillSecondary)
                    .lineLimit(1)
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .frame(maxWidth: 360, alignment: .leading)
        .layoutPriority(0)
        // Подъём карточки без размытия (см. круг скорости).
        .background {
            CarPlayLift(shape: RoundedRectangle(cornerRadius: Theme.cornerMedium, style: .continuous), fill: Theme.accentFill)
        }
        .overlay(RoundedRectangle(cornerRadius: Theme.cornerMedium, style: .continuous)
            .stroke(Theme.onAccentFill.opacity(0.12), lineWidth: 1))
        .transition(.move(edge: .top).combined(with: .opacity))
    }

    // MARK: - Цвета и мелочи

}

/// Плашка улицы в доке машины: своя вью — имя и знак смены лимита у машины
/// читаются только здесь.
private struct CarStreetSlot: View {
    /// Окно и поля низа, точки: от них — место левее машины (CarPlaySurface.carDock).
    struct Bottom: Equatable {
        var window, leading, trailing, cursorWidth: Double

        var layout: CarPlaySurface.CarDockLayout { layout(limitBadge: false) }

        func layout(limitBadge: Bool) -> CarPlaySurface.CarDockLayout {
            CarPlaySurface.carDock(windowWidth: window, hudLeading: leading, dockTrailing: trailing,
                                   cursorWidth: cursorWidth, limitBadge: limitBadge)
        }
    }

    @Environment(AppEnvironment.self) private var env
    let model: CarPlayMapModel?
    let bottom: Bottom

    var body: some View {
        // Знак «Ограничение 40 через 200 м» стоит левее машины (EngineCarDecor),
        // под HUD: плашка улицы, пока он есть, уже или уходит.
        let street = bottom.layout(limitBadge: env.speedLimits.limitAheadCue != nil).streetWidth
        if let street {
            StreetNamePill(name: model?.streetName, large: true)
                .driveFrameProbe("улица", surface: CarPlaySurface.car.healthTag)
                .frame(maxWidth: CGFloat(street), alignment: .leading)
                .padding(.bottom, 6)
        }
    }
}

// MARK: - Листья тика (аудит 05.11, №7)

// Скорость, расстояние до манёвра и остаток пути меняются на каждом фиксе.
// Пока их читало тело HUD, каждый фикс пересобирал весь HUD — док, капсулы,
// баннер, плашку улицы и чипы состояний; теперь фикс трогает только эти листья.

/// Скорость в круге со знаком ограничения.
private struct CarSpeedBadge: View {
    @Environment(AppEnvironment.self) private var env

    /// Скорость в круге и знак ограничения поверх его угла — сравнение
    /// «еду / можно» одним взглядом, как на приборке. Кольцо круга греется
    /// по превышению: цвет цифры — не единственный носитель.
    var body: some View {
        let limit = env.settings.speedLimitsEnabled ? env.speedLimits.currentLimit : nil
        return ZStack(alignment: .topTrailing) {
            VStack(spacing: -2) {
                Text("\(Int(env.location.speedKmh.rounded()))")
                    .font(.denseNumeral(30, .heavy).monospacedDigit())
                    .foregroundStyle(speedColor)
                    .lineLimit(1)
                    .minimumScaleFactor(0.6)
                    .liveNumber()
                Text("км/ч")
                    .font(.dense(12, .semibold))
                    .foregroundStyle(Theme.textTertiary)
            }
            .frame(width: 78, height: 78)
            // Подъём — без размытия (аудит 05.11, №4): тень CA без пути — проход
            // вне экрана на каждом кадре карты машины под HUD (до 30 к/с).
            // Сдвинутый тёмный диск и мягкое кольцо дают тот же «подъём».
            .background { CarPlayLift(shape: Circle(), fill: Theme.background.opacity(0.94)) }
            .overlay(Circle().stroke(speedColor == Theme.textPrimary ? Theme.stroke : speedColor,
                                     lineWidth: speedColor == Theme.textPrimary ? 1 : 3))
            if let limit {
                // Свечение — кольцом без размытия (аудит 05.11, №4): тень на
                // круге знака пересчитывалась на каждом кадре карты под ним.
                SpeedLimitSign(limit: limit, diameter: 42,
                               isAssumed: env.speedLimits.isCurrentLimitAssumed)
                    .background {
                        // «Горит» — два кольца с убывающей непрозрачностью за
                        // бортиком знака, без размытия; в норме — тонкая кромка.
                        if isOver {
                            ZStack {
                                Circle().stroke(Theme.danger.opacity(0.5), lineWidth: 3).padding(-2.5)
                                Circle().stroke(Theme.danger.opacity(0.22), lineWidth: 3).padding(-5.5)
                            }
                        } else {
                            Circle().stroke(Color.black.opacity(0.22), lineWidth: 1.5).padding(-1) // lint:allow тёмная обводка рисунка точки
                        }
                    }
                    .offset(x: 16, y: -12)
                    .transition(.scale.combined(with: .opacity))
            }
        }
        // Знак выступает за круг — место под него, чтобы капсула камеры не
        // легла на знак.
        .padding(.trailing, limit == nil ? 0 : 16)
        .padding(.top, limit == nil ? 0 : 12)
        .motionAnimation(Motion.standard, value: env.speedLimits.currentLimit)
    }

    /// Превышение — то же правило, что у знака рядом, плитки и телефона
    /// (`OverspeedThreshold.showsOverspeed`): до 22.10 цифра здесь красилась
    /// по штрафной шкале, и при 64 в зоне 60 знак был красным, а цифра белой.
    private var isOver: Bool {
        OverspeedThreshold.showsOverspeed(
            limitShown: env.settings.speedLimitsEnabled ? env.speedLimits.currentLimit : nil,
            isOverspeeding: env.speedLimits.isOverspeeding)
    }

    /// Цвет скорости: обычный в рамках лимита, красный при превышении.
    private var speedColor: Color { isOver ? Theme.danger : Theme.textPrimary }
}

/// Значок явления погоды в доке машины (3.6): тон — как у чипа телефона
/// (холод голубой, остальное янтарь), без температуры. Центр — на уровне
/// центра круга скорости.
private struct CarWeatherBadge: View {
    let window: WeatherToday.Window

    var body: some View {
        let side = AppConfig.carPlayDockWeatherSide
        WeatherGlyph(symbol: WeatherToday.symbol(window.hazard), tint: WeatherGlyph.tint(window.hazard), size: side)
            .background { CarPlayLift(shape: Circle(), fill: Theme.background.opacity(0.94)) }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text(window.title(now: Date())))
            .padding(.bottom, (78 - side) / 2)
    }
}

/// Расстояние до манёвра в карточке манёвра.
private struct CarManeuverDistance: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        Text(Formatting.distance(env.route.nextStepDistance))
            .font(.denseNumeral(24, .heavy).monospacedDigit())
            .foregroundStyle(Theme.onAccentFill)
            .liveNumber()
    }
}

/// Капсула прибытия: сколько ехать, во сколько и камеры впереди.
private struct CarEtaCell: View {
    @Environment(AppEnvironment.self) private var env
    /// Сжатая (окно 800 pt): без значка и камер — время и строка под ним.
    var compact = false

    /// Прибытие. Главное число — СКОЛЬКО ЕХАТЬ: это первый вопрос водителя, и
    /// именно его Apple с Google держат героем. Время прибытия и остаток —
    /// строкой ниже; камеры впереди — значком с числом.
    var body: some View {
        HStack(spacing: 10) {
            if !compact {
                CarPlayOverlay.glyphTile("flag.checkered", fill: Theme.quietFill, glyph: Theme.success)
            }
            VStack(alignment: .leading, spacing: 1) {
                Text(Formatting.duration(env.route.remainingTime))
                    .font(.denseNumeral(24, .heavy).monospacedDigit())
                    .foregroundStyle(Theme.textPrimary)
                    .contentTransition(.numericText())
                HStack(spacing: 6) {
                    Text(verbatim: "\(env.route.arrivalText) · \(Formatting.distance(env.route.remainingDistance))")
                        .font(.dense(12, .semibold).monospacedDigit())
                        .foregroundStyle(Theme.textSecondary)
                    if !compact, camerasAhead > 0 {
                        Label { Text(verbatim: "\(camerasAhead)") } icon: { SymbolIcon(Icon.cameras, size: 13, weight: .bold) }
                            .font(.dense(12, .bold).monospacedDigit())
                            .foregroundStyle(Theme.Types.camera)
                            .labelStyle(.titleAndIcon)
                    }
                }
            }
        }
    }

    /// Сколько камер маршрута ещё впереди (пройденные не считаем).
    private var camerasAhead: Int {
        // Только свои (29.E): встречная камера проспекта — не «впереди у нас».
        RouteCamerasAhead.count(env.route.camerasOnRoute, progress: env.route.progressAlong)
    }

}

/// Подъём панели над картой машины без размытия (аудит 05.11, №4): сдвинутая
/// вниз тёмная копия фигуры и кромка вокруг. `.shadow` у фигуры без
/// `shadowPath` — проход вне экрана на каждом кадре окна машины, а карта под
/// HUD рисуется до 30 раз в секунду. Днём на светлой карте тёмная кромка
/// читалась жёсткой рамкой (ревью 48, F): днём — полупрозрачная светлая
/// кромка и сдвиг не темнее 0,15, ночью — тёмный сдвиг и тёмная кромка.
private struct CarPlayLift<S: Shape>: View {
    @Environment(\.colorScheme) private var scheme
    let shape: S
    let fill: Color

    var body: some View {
        let day = scheme == .light
        ZStack {
            shape.fill(Color.black.opacity(day ? 0.12 : 0.32)).offset(y: day ? 2 : 3) // lint:allow подъём без размытия
            shape.stroke(day ? Color.white.opacity(0.55) : Color.black.opacity(0.14), lineWidth: day ? 2 : 3) // lint:allow подъём без размытия
            shape.fill(fill)
        }
    }
}
