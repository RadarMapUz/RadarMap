//
//  CarPlayInfo.swift
//  RadarMap
//
//  Справка на касание водителя («Дом не задан», «АЗС рядом не нашлось»):
//  окном или баннером.
//
//  На ходу окно во весь экран закрывает карту и ждёт «Понятно» — ещё одно
//  касание за рулём ради справки (аудит 08.12). Тогда — баннер навигатора с
//  голосом: он гаснет сам, а если не встал (впереди камера), звучит голосом.
//  Стоя окно остаётся: его успевают прочитать целиком.
//
//  Чистая логика; CarPlayInfoTests.
//

import Foundation

nonisolated enum CarPlayInfo {

    enum Channel: Equatable, Sendable { case window, banner }

    static func channel(speedKmh: Double, threshold: Double = AppConfig.carPlayEndTripConfirmKmh) -> Channel {
        speedKmh >= threshold ? .banner : .window
    }

    /// Голосовой ответ машины на касание. Звук выключен (кнопкой бара или в
    /// настройках голоса) — ответ не звучит: «Без звука» в машине значит без
    /// звука, а не «кроме ответов» (аудит 08.12, круг 2). Ответ тогда остаётся
    /// баннером, если он встал.
    static func speaksReply(voiceEnabled: Bool) -> Bool { voiceEnabled }

    /// Прибытие на экране машины: карточка манёвра исчезает молча, а со
    /// звуком, выключенным в машине, или во время звонка (только тон) это
    /// выглядело поломкой. Строки баннера — от полной к короткой.
    static func arrivalLines(name: String, side: ArrivalDoor.Side?) -> [String] {
        let phrase = ArrivalDoor.phrase(side)
        let name = name.trimmingCharacters(in: .whitespacesAndNewlines)
        return name.isEmpty ? [phrase] : [phrase + " · " + name, phrase]
    }

    /// Ответ на снятый маршрут — тем же глаголом, что кнопка («Завершить
    /// маршрут», каркас C3): поездка идёт — камеры остаются, так и говорим.
    static func routeClearedText(tripActive: Bool) -> String {
        tripActive ? String(localized: "Маршрут завершён, поездка продолжается") : String(localized: "Маршрут завершён")
    }

    /// Одноразовый показ («Куда едем?») уже потрачен: переживает моргание
    /// кабеля — новое подключение в пределах окна не спрашивает второй раз.
    static func stillSpent(at: Date?, now: Date, window: TimeInterval, tripSavedAt: Date? = nil) -> Bool {
        guard let at else { return false }
        // Поездка сохранилась после показа — это уже новая посадка (заехал в
        // магазин): «Домой» спросим снова.
        if let tripSavedAt, tripSavedAt > at { return false }
        let age = now.timeIntervalSince(at)
        return age >= 0 && age < window
    }

    /// «Куда едем?» ещё ждёт показа: не показан и окно «сели и поехали» от
    /// подключения не вышло. До 09.12 была одна попытка через 4 с — без
    /// первого фикса или уже на ходу она пропадала до возврата к карте, и
    /// водитель баннер не видел никогда.
    static func destinationOfferPending(offered: Bool, connectedAt: Date?, now: Date,
                                        window: TimeInterval = AppConfig.carPlayDestinationOfferWindow) -> Bool {
        guard !offered, let connectedAt else { return false }
        let age = now.timeIntervalSince(connectedAt)
        return age >= 0 && age < window
    }

    /// Варианты строки баннера: целиком, а не влезет — один заголовок.
    static func bannerVariants(title: String, message: String) -> [String] {
        message.isEmpty ? [title] : [title + ". " + message, title]
    }
}
