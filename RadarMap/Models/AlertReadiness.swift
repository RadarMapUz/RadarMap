//
//  AlertReadiness.swift
//  RadarMap
//
//  Строка готовности над доком («Кобальт», docs/cobalt_ux_plan_2026-12-18.md,
//  1.3, вариант 1): спокойно и по реальному состоянию сказать, что сейчас
//  работает. «Оповещения включены» — только когда это правда: есть доступ
//  «Всегда», позиция известна, база камер прочитана и звук не выключен.
//
//  Нет доступа к геопозиции и не прочиталась база — строки нет: эти случаи
//  уже объясняет плашка сверху (MapStatusBanner) с кнопкой, и вторая строка
//  о том же только спорила бы с ней.
//

nonisolated enum AlertReadiness: Equatable, Sendable {
    /// Доступ есть, ждём первую позицию.
    case locating
    /// Звук и голос выключены.
    case muted
    /// Доступ только «При использовании»: с погашенным экраном не предупредим.
    case screenOnly
    /// В поездке предупредим, а вне её с погашенным экраном — нет:
    /// уведомления о камерах выключены настройкой или запрещены в системе.
    case tripOnly
    /// Всё готово.
    case ready

    /// Порядок — по тому, что сильнее мешает предупреждению: без позиции
    /// нет ничего, без звука не слышно, без «Всегда» не слышно в кармане.
    static func resolve(authorized: Bool, always: Bool, hasLocation: Bool,
                        muted: Bool, camerasLoaded: Bool,
                        idleNotifications: Bool = true) -> AlertReadiness? {
        guard authorized, camerasLoaded else { return nil }
        if !hasLocation { return .locating }
        if muted { return .muted }
        if !always { return .screenOnly }
        if !idleNotifications { return .tripOnly }
        return .ready
    }
}
