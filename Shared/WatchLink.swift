//
//  WatchLink.swift
//  RadarMap
//
//  Связь часов с телефоном для HUD (каркас E1b). Застывшее «300 м» на
//  запястье опаснее пустого экрана: без связи расстояние и «Радар!»
//  гаснут, и HUD называет время последних данных.
//
//  Контекст телефон шлёт только на смене (WatchBridgeService), поэтому
//  «давно ничего не приходило» само по себе связь не рвёт: в спокойной
//  езде цифры просто не меняются. Рвёт её недоступный телефон дольше
//  `lostAfter` — короткое мигание доступности экран не трогает.
//
//  Чистая логика — WatchLinkTests.
//

import Foundation

nonisolated enum WatchLink {
    /// Сколько телефон может быть недоступен, пока HUD держит цифры.
    static let lostAfter: TimeInterval = 20

    /// Потеряна ли связь. `unreachableSince` — с какого момента телефон
    /// недоступен; nil — доступен.
    static func isLost(unreachableSince: Date?, now: Date, lostAfter: TimeInterval = lostAfter) -> Bool {
        guard let unreachableSince else { return false }
        return now.timeIntervalSince(unreachableSince) >= lostAfter
    }
}
