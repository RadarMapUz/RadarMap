//
//  ApproachAlertView.swift
//  RadarMap
//
//  Предупреждение при приближении к камере — крупно, читается боковым зрением.
//
//  Экран НЕПРОЗРАЧНЫЙ и всегда тёмный (`colorScheme` закреплён): днём на
//  светлой карте полупрозрачный градиент был нечитаем (снимок 12.10). С 08.12
//  (каркасы 6а–6в) — без цветной полосы и градиента: красное здесь только
//  значок камеры, деления приближения и цифра скорости при превышении
//  (штраф). Порядок чтения: что за камера → сколько до неё (главное число,
//  белым) → деления → ваша скорость рядом со знаком лимита → кнопки.
//
//  Один скелет на три раскладки (`Layout`), меняется только высота:
//  весь экран без маршрута, карточка снизу в навигации (над панелью поездки —
//  «Радар!» и «Стоп» остаются под ней), карточка сверху при выборе маршрута
//  (снизу остаются варианты и «Поехали», 28.K).
//
//  Кнопки: «Скрыть до следующей» — широкая и тихая; «Без звука до конца
//  поездки» — ниже, отдельно и ещё тише: промах между «убрать окно» и
//  «замолчать до вечера» — худшая ошибка продукта. Жёлтой здесь нет: самое
//  яркое пятно экрана — расстояние, а не кнопка. Скрыть окно — только
//  кнопкой: телефон в держателе задевают (аудит 10.10).
//
//  Своя отметка на весь экран (панель поездки под окном не видна) — с 10.12
//  наверху, на другом краю от «Скрыть», и подписью «Отметить другое»: тихий
//  «Радар!» рядом со «Скрыть» нажимали как «подтверждаю камеру», и тренога
//  вставала на стационарной. Касание открывает тот же выбор, что в панели
//  поездки, — карточкой на месте кнопок; «Отменить» после — там же.
//

import SwiftUI
import UIKit

struct ApproachAlertView: View {
    /// Как показать предупреждение. Чистое решение — ApproachAlertLayoutTests.
    enum Layout: Equatable {
        /// Без маршрута: весь экран, читается боковым зрением.
        case fullScreen
        /// В навигации: карточка снизу, баннер манёвра сверху остаётся виден.
        case bottomCard
        /// Выбор маршрута (маршрут строится или построен, поездки нет):
        /// карточка сверху — снизу панель вариантов и «Поехали» (28.K).
        case topCard

        /// `choosingRoute` — поездки нет, а маршрут строится или построен.
        /// Ведение старше выбора: в поездке манёвр сверху, карточка снизу.
        static func choose(navigating: Bool, choosingRoute: Bool = false) -> Layout {
            if navigating { return .bottomCard }
            return choosingRoute ? .topCard : .fullScreen
        }

        /// Раскладка по живому состоянию — одна на окно и на карту под ним
        /// (частота кадров «накрыто» обязана знать то же, что видит водитель).
        static func current(isTripActive: Bool, hasRoute: Bool, isBuildingRoute: Bool) -> Layout {
            choose(navigating: MapMode.current(isTripActive: isTripActive, hasRoute: hasRoute).showsManeuver,
                   choosingRoute: !isTripActive && (hasRoute || isBuildingRoute))
        }

        /// Закрывает ли окно карту целиком: только полный экран. Под
        /// карточками карта видна и обязана рисоваться в полную силу.
        var coversMap: Bool { self == .fullScreen }
    }

    @Environment(AppEnvironment.self) private var env
    let camera: Camera
    let distance: Double
    let speedKmh: Double
    let relativeBearing: Double?
    let alertRadius: Double
    var layout: Layout = .fullScreen
    /// Пример из онбординга и настроек (`AlertSample`): без «Без звука»,
    /// лимит и скорость свои, закрывается одной кнопкой.
    var isSample = false
    /// Верхняя кромка нижней карточки в пунктах окна (nil — карточки нет):
    /// карта поднимает «я» и камеру над ней (MapFrameState).
    var onCardEdge: (CGFloat?) -> Void = { _ in }
    /// Нижняя кромка верхней карточки (nil — её нет): карта опускает «я» и
    /// начало маршрута под неё.
    var onTopCardEdge: (CGFloat?) -> Void = { _ in }
    let onDismiss: () -> Void

    /// Кто читает метку вслух: VoiceOver, Switch Control, «Экран вслух».
    /// Полная фраза собирается только для них.
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver
    @Environment(\.accessibilitySwitchControlEnabled) private var switchControl

    var body: some View {
        let _ = Perf.event(Perf.Name.approachView)
        // Расстояние форматируется один раз за тик: число, единица и фраза
        // для чтения вслух берут его отсюда.
        let parts = Self.parts(of: distance)
        let reader = voiceOver || switchControl || UIAccessibility.isSpeakScreenEnabled
        let spoken = reader ? accessibilitySummary(parts) : title
        switch layout {
        case .fullScreen: fullScreen(parts, spoken: spoken)
        case .bottomCard: bottomCard(parts, spoken: spoken)
        case .topCard:    topCard(parts, spoken: spoken)
        }
    }

    // MARK: - Данные

    /// Отметка водителей, которую никто не подтвердил: янтарный ромб и слово
    /// «не подтверждена» — голос говорит так же («Отметка водителей: …»).
    private var isDriverMark: Bool { !isSample && camera.isUnconfirmedMobile }

    private var title: String {
        if let phrase = camera.checkPhrase { return VoiceText.text(phrase) }
        return isDriverMark
            ? String(format: String(localized: "Отметка водителей: %@"), camera.kind.displayName.lowercased())
            : camera.kind.displayName
    }

    private var detail: String? {
        if isDriverMark { return String(localized: "не подтверждена") }
        return camera.location.isEmpty ? nil : camera.location
    }

    private var limit: Int? {
        if isSample { return AlertSample.limitKmh }
        guard env.settings.speedLimitsEnabled, camera.measuresSpeed else { return nil }
        return env.speedLimits.currentLimit
    }

    private var limitIsAssumed: Bool { isSample ? false : env.speedLimits.isCurrentLimitAssumed }
    private var isOverspeeding: Bool { isSample || !camera.measuresSpeed ? false : env.speedLimits.isOverspeeding }
    private var speed: Int { Int(speedKmh.rounded()) }

    /// «240 м» / «1,2 км» общей функцией (Formatting.distance), разрезанное на
    /// число и единицу: число — главное на экране, единица мельче.
    static func parts(of meters: Double) -> (number: String, unit: String) {
        let text = Formatting.distance(meters)
        guard let space = text.lastIndex(of: "\u{00A0}") else { return (text, "") }
        return (String(text[..<space]), String(text[text.index(after: space)...]))
    }

    /// Сколько из `count` делений залить: ноль — на краю радиуса, все — у камеры.
    /// Одно деление горит всегда: окно уже на экране, значит камера в зоне.
    static func litSegments(distance: Double, radius: Double, count: Int) -> Int {
        let share = max(0, min(1, 1 - distance / max(radius, 1)))
        return max(1, min(count, Int((share * Double(count)).rounded(.up))))
    }

    // MARK: - Весь экран

    private func fullScreen(_ distanceParts: (number: String, unit: String), spoken: String) -> some View {
        ZStack {
            Theme.alertSurface.ignoresSafeArea()
            VStack(spacing: 0) {
                let own = isSample ? nil : RoadPromptContent.ownTouch(env)
                if !isSample, own == nil, env.location.isTripActive {
                    HStack {
                        Spacer(minLength: 0)
                        ReportButton(source: .phoneAlert, quiet: true, caption: "Отметить другое")
                    }
                    .padding(.bottom, Theme.Space.gap)
                }
                VStack(spacing: 0) {
                    if isSample { sampleBadge.padding(.bottom, Theme.Space.inset) }
                    header(iconSide: 44)
                    Spacer(minLength: Theme.Space.inset)
                    VStack(spacing: Theme.Space.tight) {
                        HStack(alignment: .lastTextBaseline, spacing: Theme.Space.tight) {
                            Text(verbatim: distanceParts.number)
                                .font(.numeralFree(96, .bold))
                                .foregroundStyle(Theme.textPrimary)
                                .lineLimit(1)
                                .minimumScaleFactor(0.6)
                                .liveNumber()
                            Text(verbatim: distanceParts.unit)
                                .font(.denseNumeral(24, .bold))
                                .foregroundStyle(Theme.textSecondary)
                        }
                        caption
                    }
                    Spacer(minLength: Theme.Space.inset)
                    segments(count: 8)
                        .padding(.bottom, Theme.Space.section)
                    speedRow(sign: 64)
                }
                // VoiceOver: сведения — одна фраза; скрыть — только кнопкой.
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(spoken)
                Spacer(minLength: Theme.Space.edge)
                if isSample {
                    closeSampleButton
                } else if let own {
                    // Выбор, «отправляю…», «Отменить» или «не ушло» — тот же
                    // облик, что в панели поездки; «Скрыть» вернётся после.
                    RoadPromptPanel {
                        RoadPromptCard(model: own) { ReportButton(source: .phoneAlert, quiet: true) }
                    }
                    .transition(.opacity)
                } else {
                    VStack(spacing: Theme.Space.inset) {
                        hideButton(height: ReportButton.height)
                        muteButton(fill: false)
                    }
                }
            }
            .padding(.horizontal, Theme.Space.section)
            .padding(.top, Theme.Space.inset)
            .padding(.bottom, Theme.Space.gap)
        }
        .environment(\.colorScheme, .dark)
        // Касание мимо кнопок не уходит в карту под экраном и ничего не скрывает.
        .contentShape(Rectangle())
        .onTapGesture {}
        .transition(.opacity.combined(with: .scale(scale: 1.03)))
    }

    /// «до камеры · ↑ прямо» — направление стрелкой и словом.
    private var caption: some View {
        HStack(spacing: Theme.Space.tight) {
            Text("до камеры")
            if let rel = relativeBearing {
                Text(verbatim: "·")
                Image(systemName: "location.north.fill")
                    .font(.dense(12, .bold))
                    .rotationEffect(.degrees(CameraDirection.arrowAngle(relativeBearing: rel)))
                Text(verbatim: directionText(rel))
            }
        }
        .font(.dense(15, .semibold))
        .foregroundStyle(Theme.textSecondary)
        .lineLimit(1)
        .minimumScaleFactor(0.8)
    }

    /// Знак лимита дорожным знаком и ваша скорость рядом: превышение — цифра
    /// красная и «на N выше лимита» (красный здесь — штраф, он разрешён явно).
    private func speedRow(sign diameter: CGFloat) -> some View {
        HStack(spacing: Theme.Space.inset) {
            if let limit {
                SpeedLimitSign(limit: limit, diameter: diameter, isAssumed: limitIsAssumed)
            }
            VStack(alignment: .leading, spacing: 0) {
                Text(verbatim: "\(speed)")
                    .font(.denseNumeral(38, .bold).monospacedDigit())
                    .foregroundStyle(isOverspeeding ? Theme.danger : Theme.textPrimary)
                    .liveNumber()
                Text(verbatim: speedCaption)
                    .font(.dense(12, .semibold))
                    .foregroundStyle(isOverspeeding ? Theme.danger : Theme.textSecondary)
                    .lineLimit(1)
            }
        }
    }

    private var speedCaption: String {
        if isOverspeeding, let limit, speed > limit {
            return String(format: String(localized: "на %lld выше лимита"), speed - limit)
        }
        return String(localized: "ваша скорость")
    }

    // MARK: - Карточки

    /// Верхняя карточка выбора маршрута: стоим у старта — скорость не нужна,
    /// знак лимита остаётся (как ехать от старта).
    private func topCard(_ parts: (number: String, unit: String), spoken: String) -> some View {
        VStack {
            card(showsLimit: true, distanceParts: parts, spoken: spoken)
                .onGeometryChange(for: CGFloat.self) { $0.frame(in: .global).maxY } action: { onTopCardEdge($0) }
                .onDisappear { onTopCardEdge(nil) }
                .padding(.horizontal, Theme.Space.inset)
                .padding(.top, Theme.Space.tight)
            Spacer()
        }
        .environment(\.colorScheme, .dark)
        .transition(.move(edge: .top).combined(with: .opacity))
    }

    /// Нижняя карточка навигации — в стопке над панелью поездки, «Радар!» и
    /// «Стоп» остаются под ней. Скорости и знака в ней нет: они в верхней
    /// карточке поездки на постоянном месте (4.2) — одна цифра дважды на
    /// экране только спорила бы сама с собой.
    private func bottomCard(_ parts: (number: String, unit: String), spoken: String) -> some View {
        card(showsLimit: false, distanceParts: parts, spoken: spoken)
            .onGeometryChange(for: CGFloat.self) { $0.frame(in: .global).minY } action: { onCardEdge($0) }
            .onDisappear { onCardEdge(nil) }
            // Зазор до панели поездки — у самой карточки: без тревоги в стопке
            // не остаётся пустого места (стопка над панелями — без отступов).
            .padding(.bottom, Theme.Space.gap)
            .environment(\.colorScheme, .dark)
            .transition(.move(edge: .bottom).combined(with: .opacity))
    }

    /// Общий скелет карточки: значок, расстояние, подпись, знак (при выборе
    /// маршрута), деления, две кнопки 44.
    private func card(showsLimit: Bool, distanceParts: (number: String, unit: String),
                      spoken: String) -> some View {
        VStack(spacing: Theme.Space.gap) {
            HStack(spacing: Theme.Space.gap) {
                typeIcon(side: 40)
                VStack(alignment: .leading, spacing: 0) {
                    HStack(alignment: .lastTextBaseline, spacing: Theme.Space.tight) {
                        Text(verbatim: distanceParts.number)
                            .font(.denseNumeral(38, .bold))
                            .foregroundStyle(Theme.textPrimary)
                            .lineLimit(1)
                            .minimumScaleFactor(0.7)
                            .liveNumber()
                        Text(verbatim: distanceParts.unit)
                            .font(.dense(15, .semibold))
                            .foregroundStyle(Theme.textSecondary)
                    }
                    Text(verbatim: [title, detail].compactMap { $0 }.joined(separator: " · "))
                        .font(.dense(15, .regular))
                        .foregroundStyle(Theme.textSecondary)
                        .lineLimit(1)
                }
                Spacer(minLength: Theme.Space.tight)
                if showsLimit, let limit {
                    SpeedLimitSign(limit: limit, diameter: 40, isAssumed: limitIsAssumed)
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(spoken)
            segments(count: 8)
            // Две кнопки одним рядом (11.12): в навигации карточка стоит над
            // панелью поездки, и каждый её ряд поднимал машину и съедал дорогу
            // впереди — между карточками оставалась полоска (снимок владельца).
            HStack(spacing: Theme.Space.gap) {
                hideButton(height: Theme.controlSize)
                muteButton(fill: false, iconOnly: true)
            }
        }
        .padding(Theme.Space.inset)
        .background(Theme.alertSurface,
                    in: RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)
            .strokeBorder(Theme.edgePanel, lineWidth: 1))
        .contentShape(Rectangle())
        .onTapGesture {}
    }

    // MARK: - Общие части

    /// Тип камеры: квадратный значок цвета тревоги с глифом вида и слово;
    /// неподтверждённая отметка водителей — янтарный ромб с пунктиром.
    private func header(iconSide: CGFloat) -> some View {
        HStack(spacing: Theme.Space.inset) {
            typeIcon(side: iconSide)
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                Text(verbatim: title)
                    .font(.dense(19, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                    .lineLimit(2)
                    .minimumScaleFactor(0.85)
                    .fixedSize(horizontal: false, vertical: true)
                if let detail {
                    Text(verbatim: detail)
                        .font(.dense(12))
                        .foregroundStyle(Theme.textSecondary)
                        .lineLimit(1)
                }
            }
            Spacer(minLength: 0)
        }
    }

    @ViewBuilder
    private func typeIcon(side: CGFloat) -> some View {
        if isDriverMark {
            CameraIcon(kind: camera.kind, side: side, dashedRim: true, alert: true)
        } else {
            CameraGlyphView(glyph: camera.kind.glyph, ink: camera.kind.alertGlyphTint, side: side * 0.5)
                .frame(width: side, height: side)
                .background(camera.kind.alertTint,
                            in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
                .accessibilityHidden(true)
        }
    }

    /// Деления приближения: 8 тонких, красным — пройденная часть радиуса.
    private func segments(count: Int) -> some View {
        let lit = Self.litSegments(distance: distance, radius: alertRadius, count: count)
        return HStack(spacing: Theme.Space.tight) {
            ForEach(0..<count, id: \.self) { index in
                // Деление высотой 6 — прямоугольник: любой токен радиуса сделал бы его капсулой.
                Rectangle()
                    .fill(index < lit ? camera.kind.alertTint : Theme.edgeControl)
                    .frame(height: 6)
            }
        }
        .motionAnimation(.linear(duration: 0.3), value: lit)
        .accessibilityHidden(true)
    }

    /// Скрыть окно до следующей камеры — главная тихая кнопка.
    private func hideButton(height: CGFloat) -> some View {
        Button(action: onDismiss) {
            Text("Скрыть до следующей")
                .font(.dense(15, .semibold))
                .foregroundStyle(Theme.textPrimary)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
                .frame(maxWidth: .infinity, minHeight: height)
                .background(Theme.quietFill,
                            in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
                .contentShape(RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
        }
        .buttonStyle(PressableStyle(.ownFeedback))
    }

    /// «Без звука до конца поездки» — тот же механизм, что круг звука на
    /// карте (TripMute): голос и сигнал обрываются сразу, вибрация и окно
    /// остаются. Звук выключен — кнопка возвращает его, обведена янтарём.
    /// `fill` — во всю ширину (карточки); на весь экран — по своему тексту.
    private func muteButton(fill: Bool, iconOnly: Bool = false) -> some View {
        let muted = env.settings.isMuted
        let shape = RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous)
        return Button {
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
            env.settings.setMuted(!muted, untilTripEnd: true)
            if !muted { env.alerts.hush() }
        } label: {
            Label {
                Text(verbatim: muted ? String(localized: "Включить звук")
                                     : TripMute.title(isTripActive: env.location.isTripActive))
            } icon: {
                Image(systemName: muted ? "speaker.wave.2.fill" : "speaker.slash.fill")
            }
            .labelStyle(MuteLabelStyle(iconOnly: iconOnly))
            .font(.dense(15, .semibold))
            .foregroundStyle(muted ? Theme.warning : Theme.textSecondary)
            .lineLimit(1)
            .minimumScaleFactor(0.8)
            .padding(.horizontal, Theme.Space.edge)
            .frame(maxWidth: fill ? .infinity : nil, minHeight: Theme.controlSize)
            .overlay(shape.strokeBorder(muted ? Theme.warning : Theme.edgeControl, lineWidth: muted ? 2 : 1))
            .contentShape(shape)
        }
        .buttonStyle(PressableStyle(.ownFeedback))
        .accessibilityLabel(Text(verbatim: muted ? String(localized: "Включить звук")
                                                 : TripMute.title(isTripActive: env.location.isTripActive)))
    }

    /// Звук в ряду с «Скрыть»: значок без слов, квадрат 44 — подпись читает VoiceOver.
    private struct MuteLabelStyle: LabelStyle {
        let iconOnly: Bool

        func makeBody(configuration: Configuration) -> some View {
            if iconOnly {
                configuration.icon
                    .frame(width: Theme.controlSize - 2 * Theme.Space.edge)
            } else {
                Label(configuration)
            }
        }
    }

    // MARK: - Пример

    private var sampleBadge: some View {
        Text("Пример")
            .font(.dense(15, .bold))
            .foregroundStyle(Theme.textPrimary)
            .padding(.horizontal, Theme.Space.edge).padding(.vertical, Theme.Space.gap)
            .background(Theme.quietFill, in: RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous))
            .accessibilityHidden(true)
    }

    private var closeSampleButton: some View {
        Button(action: onDismiss) {
            Text("Закрыть")
                .font(.dense(15, .semibold))
                .foregroundStyle(Theme.textPrimary)
                .frame(maxWidth: .infinity, minHeight: 46)
                .background(Theme.quietFill,
                            in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
                .contentShape(RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
        }
        .buttonStyle(PressableStyle(.ownFeedback))
    }

    // MARK: - Слова

    /// «Тренога — 220 м, прямо. Скорость 47 км/ч» — для VoiceOver.
    private func accessibilitySummary(_ parts: (number: String, unit: String)) -> String {
        let distanceText = parts.unit.isEmpty ? parts.number : parts.number + "\u{00A0}" + parts.unit
        var text = "\(title) — \(distanceText)"
        if isSample { text = String(localized: "Пример") + ". " + text }
        if let rel = relativeBearing { text += ", \(directionText(rel))" }
        text += ". " + String(format: String(localized: "Скорость %lld км/ч"), speed)
        if isOverspeeding, let limit, speed > limit {
            text += ", " + String(format: String(localized: "на %lld выше лимита"), speed - limit)
        }
        return text
    }

    private func directionText(_ rel: Double) -> String {
        switch CameraDirection.classify(relativeBearing: rel) {
        case .ahead:       return String(localized: "прямо")
        case .right:       return String(localized: "справа")
        case .behindRight: return String(localized: "сзади справа")
        case .behindLeft:  return String(localized: "сзади слева")
        case .left:        return String(localized: "слева")
        }
    }
}
