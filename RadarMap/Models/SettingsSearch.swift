//
//  SettingsSearch.swift
//  RadarMap
//
//  Поиск в настройках: около полусотни строк на двух языках — найти «голос»
//  глазами по четырём группам дольше, чем напечатать. Чистая логика —
//  SettingsSearchTests; сам список строк — SettingsSearchIndex.
//

import Foundation

/// Одна находимая строка: где она и как туда попасть.
nonisolated struct SettingsSearchEntry: Identifiable, Equatable, Sendable {
    let title: String
    /// Название страницы, на которой строка живёт.
    let page: String
    /// Маршрут страницы (`SettingsRoute`).
    let route: String
    /// Другие слова, которыми ищут то же самое.
    var keywords: [String] = []

    var id: String { route + "|" + title }
}

nonisolated enum SettingsSearch {
    /// Строки, где есть каждое слово запроса — в названии, странице или
    /// синонимах. Совпадение в начале названия — выше.
    static func filter(_ entries: [SettingsSearchEntry], query: String) -> [SettingsSearchEntry] {
        let words = normalized(query).split(whereSeparator: \.isWhitespace).map(String.init)
        guard !words.isEmpty else { return [] }
        let found = entries.filter { entry in
            let haystack = normalized(([entry.title, entry.page] + entry.keywords).joined(separator: " "))
            return words.allSatisfy { haystack.contains($0) }
        }
        let first = words[0]
        return found.enumerated().sorted { lhs, rhs in
            let l = normalized(lhs.element.title).hasPrefix(first)
            let r = normalized(rhs.element.title).hasPrefix(first)
            return l != r ? l : lhs.offset < rhs.offset
        }.map(\.element)
    }

    /// Без регистра, «ё» и узбекских апострофов: «oʻzbek», «o'zbek» и «ozbek» — одно.
    static func normalized(_ text: String) -> String {
        text.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)
            .filter { !"'ʻʼ`‘’".contains($0) }
    }
}
