//
//  IconMotion.swift
//  RadarMap
//
//  Значок отвечает на нажатие своим движением: «Поделиться» улетает вверх,
//  звезда подпрыгивает с искрами, «к себе» доворачивает. Движение выбирается
//  по имени символа в одном месте (`IconMotionKind.for`), счётчик нажатий
//  даёт `PressableStyle` — кнопке не нужно ничего знать.
//

import SwiftUI

nonisolated enum IconMotionKind: Equatable, Sendable {
    case none
    /// Короткий подскок — значок по умолчанию.
    case bounce
    /// Подскок вниз: «удалить», «скачать».
    case drop
    /// Улетает вверх и возвращается снизу: «поделиться», «отправить».
    case flyUp
    /// Подскок с искрами: избранное.
    case pop
    /// Доворот стрелки: «к себе», компас.
    case nudge
    /// Покачивание: колокольчик, звук, предупреждение.
    case wiggle
    /// Оборот: «обновить», «повторить».
    case spin

    static func `for`(symbol: String) -> IconMotionKind {
        let name = symbol.lowercased()
        func starts(_ prefixes: String...) -> Bool { prefixes.contains { name.hasPrefix($0) } }
        if starts("xmark", "chevron", "multiply") { return .none }
        if starts("square.and.arrow.up", "paperplane", "arrowshape.turn.up") { return .flyUp }
        if starts("star", "heart", "bookmark", "trophy", "rosette") { return .pop }
        if starts("location", "scope", "safari", "compass") { return .nudge }
        if starts("bell", "speaker", "exclamationmark.triangle", "megaphone") { return .wiggle }
        if starts("arrow.clockwise", "arrow.counterclockwise", "arrow.triangle.2.circlepath", "arrow.2.circlepath") {
            return .spin
        }
        if starts("trash", "arrow.down.circle", "arrow.down.to.line", "square.and.arrow.down", "tray.and.arrow.down") {
            return .drop
        }
        return .bounce
    }

    /// Сколько подождать с действием, чтобы движение успело читаться: лист
    /// «Поделиться» сразу рисует картинку с картой и забирал кадры у взлёта.
    var actionDelay: Duration? {
        self == .flyUp ? .milliseconds(180) : nil
    }
}

enum IconMotion {
    /// Отложенное действие ещё не сработало: второе касание в эти 180 мс не
    /// открывает второй лист «Поделиться».
    private static var pending = false

    /// Действие кнопки со значком `symbol`: сразу или после начала его движения.
    static func perform(_ symbol: String?, _ action: @escaping @MainActor () -> Void) {
        guard let symbol, !Motion.isReduced, let delay = IconMotionKind.for(symbol: symbol).actionDelay else {
            action()
            return
        }
        guard !pending else { return }
        pending = true
        Task { @MainActor in
            defer { pending = false }
            do {
                try await Task.sleep(for: delay)
            } catch {
                return
            }
            action()
        }
    }
}

extension EnvironmentValues {
    /// Сколько раз сработала кнопка, внутри которой стоит значок (`PressableStyle`).
    @Entry var pressCount = 0
    /// Кнопка сейчас прижата пальцем — облик может сменить заливку (`actionPressed`).
    @Entry var isPressedFace = false
    /// Кнопка сама рисует «недоступно» (своя нейтральная пара) — без общего затемнения.
    @Entry var drawsOwnDisabled = false
}

extension View {
    /// Движение значка на нажатие кнопки, по имени символа.
    func tapMotion(_ symbol: String) -> some View {
        modifier(TapMotion(kind: .for(symbol: symbol)))
    }

    func tapMotion(_ kind: IconMotionKind) -> some View {
        modifier(TapMotion(kind: kind))
    }
}

private struct TapMotion: ViewModifier {
    let kind: IconMotionKind
    @Environment(\.pressCount) private var count

    func body(content: Content) -> some View {
        if Motion.isReduced {
            content
        } else {
            switch kind {
            case .none:
                content
            case .bounce:
                content.symbolEffect(.bounce, options: .nonRepeating, value: count)
            case .drop:
                content.symbolEffect(.bounce.down, options: .nonRepeating, value: count)
            case .wiggle:
                content.symbolEffect(.wiggle, options: .nonRepeating, value: count)
            case .spin:
                content.symbolEffect(.rotate, options: .nonRepeating, value: count)
            case .pop:
                content
                    .symbolEffect(.bounce.up, options: .nonRepeating, value: count)
                    .overlay { SparkBurst(trigger: count) }
            case .flyUp:
                content.keyframeAnimator(initialValue: Flight(), trigger: count) { view, frame in
                    view.offset(y: frame.lift).opacity(frame.opacity)
                } keyframes: { _ in
                    KeyframeTrack(\.lift) {
                        CubicKeyframe(-18, duration: 0.16)
                        MoveKeyframe(14)
                        SpringKeyframe(0, duration: 0.34, spring: .snappy)
                    }
                    KeyframeTrack(\.opacity) {
                        LinearKeyframe(0, duration: 0.16)
                        MoveKeyframe(0)
                        LinearKeyframe(1, duration: 0.18)
                    }
                }
            case .nudge:
                content.keyframeAnimator(initialValue: 0.0, trigger: count) { view, angle in
                    view.rotationEffect(.degrees(angle))
                } keyframes: { _ in
                    CubicKeyframe(-40, duration: 0.12)
                    SpringKeyframe(0, duration: 0.45, spring: .bouncy)
                }
            }
        }
    }
}

private struct Flight {
    var lift: CGFloat = 0
    var opacity: Double = 1
}

// MARK: - Искры и волна

/// Восемь искр разлетаются из центра: избранное, заработанный значок.
struct SparkBurst: View {
    let trigger: Int
    var color: Color = Theme.action
    var reach: CGFloat = 26

    var body: some View {
        Color.clear
            .keyframeAnimator(initialValue: 1.0, trigger: trigger) { view, progress in
                view.overlay {
                    if progress < 1 {
                        Canvas { context, size in
                            let center = CGPoint(x: size.width / 2, y: size.height / 2)
                            let distance = reach * progress
                            let radius = 3 * (1 - progress) + 0.5
                            for index in 0..<8 {
                                let angle = Double(index) / 8 * .pi * 2 + .pi / 8
                                let point = CGPoint(x: center.x + cos(angle) * distance,
                                                    y: center.y + sin(angle) * distance)
                                context.fill(Path(ellipseIn: CGRect(x: point.x - radius, y: point.y - radius,
                                                                    width: radius * 2, height: radius * 2)),
                                             with: .color(color.opacity(1 - progress * 0.6)))
                            }
                        }
                        .frame(width: reach * 2 + 8, height: reach * 2 + 8)
                    }
                }
            } keyframes: { _ in
                MoveKeyframe(0)
                CubicKeyframe(1, duration: 0.55)
            }
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }
}

/// Волна расходится от кнопки, как радарный круг: «Радар!», старт поездки.
struct RippleRing: View {
    let trigger: Int
    var color: Color = Theme.danger
    /// Форма кнопки: скруглённый прямоугольник `cornerInner` или капсула.
    var rounded = false

    var body: some View {
        Color.clear
            .keyframeAnimator(initialValue: 1.0, trigger: trigger) { view, progress in
                view.overlay {
                    if progress < 1 {
                        shape
                            .stroke(color.opacity(0.8 * (1 - progress)), lineWidth: 2.5)
                            .scaleEffect(1 + progress * 0.6)
                    }
                }
            } keyframes: { _ in
                MoveKeyframe(0)
                CubicKeyframe(1, duration: 0.7)
            }
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }

    private var shape: AnyShape {
        if rounded {
            AnyShape(RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
        } else {
            AnyShape(Capsule())
        }
    }
}

extension View {
    /// Волна от формы кнопки на каждое изменение `trigger`. Без «Уменьшения движения».
    func ripple(trigger: Int, color: Color = Theme.danger, rounded: Bool = false) -> some View {
        overlay {
            if !Motion.isReduced {
                RippleRing(trigger: trigger, color: color, rounded: rounded)
            }
        }
    }
}

// MARK: - Отсчёт числа

/// Число, которое при появлении отсчитывается от нуля до своего значения:
/// километры на карточке «Поездка сохранена». Последний кадр — ровно `final`.
struct CountUpText: View {
    let target: Double
    let format: (Double) -> String
    var final: String

    @State private var value: Double

    init(target: Double, format: @escaping (Double) -> String, final: String) {
        self.target = target
        self.format = format
        self.final = final
        _value = State(initialValue: Motion.isReduced ? target : 0)
    }

    var body: some View {
        CountUpFrame(value: value, target: target, format: format, final: final)
            .accessibilityLabel(Text(verbatim: final))
            .task(id: target) {
                guard !Motion.isReduced else {
                    value = target
                    return
                }
                value = 0
                withMotion(.easeOut(duration: 0.9)) { value = target }
            }
    }
}

private struct CountUpFrame: View, Animatable {
    var value: Double
    let target: Double
    let format: (Double) -> String
    let final: String

    var animatableData: Double {
        get { value }
        set { value = newValue }
    }

    var body: some View {
        Text(verbatim: abs(value - target) < 0.001 ? final : format(value))
    }
}
