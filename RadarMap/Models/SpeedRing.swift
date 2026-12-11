//
//  SpeedRing.swift
//  RadarMap
//
//  Кольцо превышения вокруг значка «я»: красное, пока водитель выше лимита.
//  Выдержка с обеих сторон, чтобы кольцо не мигало на границе: появляется
//  после подтверждённого превышения, гаснет через паузу после возврата в лимит.
//  Чистая логика — SpeedRingTests.
//

import CoreGraphics
import Foundation

nonisolated struct SpeedRingGate: Equatable {

    private(set) var isOn = false
    /// С какого момента вердикт расходится с показываемым состоянием.
    private var differingSince: TimeInterval?

    /// Решение «показывать сейчас». `over`: nil — поверхность не годится или сигнал
    /// устарел (HUD показывает «—»): сразу гасим без выдержки; иначе вердикт по лимиту.
    /// `visible` — значок «я» на экране; нет значка — нет кольца.
    @discardableResult
    mutating func update(over: Bool?, visible: Bool, now: TimeInterval) -> Bool {
        guard visible, let over else {
            reset()
            return false
        }
        guard over != isOn else {
            differingSince = nil
            return isOn
        }
        let since = differingSince ?? now
        differingSince = since
        let hold = over ? AppConfig.speedRingAppearSeconds : AppConfig.speedRingClearSeconds
        if now - since >= hold {
            isOn = over
            differingSince = nil
        }
        return isOn
    }

    /// Вердикт для кольца: nil — не годится поверхность или сигнал устарел.
    static func verdict(allowed: Bool, stale: Bool, over: Bool) -> Bool? {
        allowed && !stale ? over : nil
    }

    /// Через сколько секунд состояние сменится, если вердикт не изменится; nil — смены нет.
    func secondsToChange(now: TimeInterval) -> TimeInterval? {
        guard let since = differingSince else { return nil }
        let hold = isOn ? AppConfig.speedRingClearSeconds : AppConfig.speedRingAppearSeconds
        return max(0, since + hold - now)
    }

    mutating func reset() {
        isOn = false
        differingSince = nil
    }

    /// Радиус кольца на земле, pt: по длинной стороне значка.
    static func radius(cursorSize: CGSize) -> CGFloat {
        max(cursorSize.width, cursorSize.height) * AppConfig.speedRingRadiusScale
    }
}
