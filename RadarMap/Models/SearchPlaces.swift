//
//  SearchPlaces.swift
//  RadarMap
//
//  Чистые правила поиска и «Моих мест»: как назвать сохраняемую точку и в
//  каком порядке стоят виды мест в ряду «Рядом». Покрыто SearchPlacesTests.
//

import Foundation

/// Название точки для Дома, Работы и Избранного: адрес из своего адресника,
/// иначе ответ геокодера, иначе «Точка на карте». Координаты названием не
/// становятся никогда: «41.31123, 69.27954» потом расползались по строке Дома,
/// плитке CarPlay и кнопке приборки.
nonisolated enum PlaceName {

    /// Запасное имя, когда адреса нет или он не успел прийти.
    static var placeholder: String { String(localized: "Точка на карте") }

    /// Первое пригодное имя по старшинству источников.
    static func choose(own: String?, geocoded: String?) -> String? {
        for candidate in [own, geocoded] {
            if let name = usable(candidate) { return name }
        }
        return nil
    }

    /// Имя из ответа геокодера: название места, иначе «улица, дом».
    static func geocoded(name: String?, street: String?, house: String?) -> String? {
        if let name = usable(name) { return name }
        let parts = [street, house].compactMap { usable($0) }
        return parts.isEmpty ? nil : parts.joined(separator: ", ")
    }

    /// Сохранённое имя для показа: старые координаты-имена — «Точка на карте».
    static func shown(_ title: String) -> String {
        usable(title) ?? placeholder
    }

    /// Имя — заглушка, которую стоит дописать, когда придёт адрес.
    static func isPlaceholder(_ title: String) -> Bool {
        title == placeholder || looksLikeCoordinates(title)
    }

    /// «41.31123, 69.27954» и подобное: две десятичные дроби через запятую.
    static func looksLikeCoordinates(_ text: String) -> Bool {
        text.range(of: #"^\s*-?\d{1,3}[.,]\d+\s*[,;]\s*-?\d{1,3}[.,]\d+\s*$"#,
                   options: .regularExpression) != nil
    }

    private static func usable(_ text: String?) -> String? {
        guard let trimmed = text?.trimmingCharacters(in: .whitespacesAndNewlines),
              !trimmed.isEmpty, !looksLikeCoordinates(trimmed) else { return nil }
        return trimmed
    }
}

/// Ряд видов мест в поиске: все десять, первыми — то, чем заправляется своя
/// машина («Машина» в Настройках), как в сетке «Куда» CarPlay.
nonisolated enum VenueChips {
    static func kinds(first: [Venue.Kind], all: [Venue.Kind] = Venue.Kind.quick) -> [Venue.Kind] {
        let lead = first.filter { all.contains($0) }
        return lead + all.filter { !lead.contains($0) }
    }
}
