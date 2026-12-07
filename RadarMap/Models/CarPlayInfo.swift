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

    /// Варианты строки баннера: целиком, а не влезет — один заголовок.
    static func bannerVariants(title: String, message: String) -> [String] {
        message.isEmpty ? [title] : [title + ". " + message, title]
    }
}
