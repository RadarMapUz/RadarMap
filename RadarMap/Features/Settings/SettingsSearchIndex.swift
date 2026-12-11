//
//  SettingsSearchIndex.swift
//  RadarMap
//
//  Что находит поиск в настройках: строки страниц и их синонимы. Новая
//  строка на странице — строка и здесь, иначе её не найти.
//

import Foundation

enum SettingsSearchIndex {
    /// Строки, что видны сейчас: «Длина фраз» — только при «Обо всех»,
    /// «Ночью короче» — при голосе, «Голос диктора» — при записанном голосе,
    /// допуск и голос о превышении — при лимитах, «Моя машина» — не при ручном
    /// старте, «Журнал заправок» — при автодневнике. Найденная строка, которой
    /// на странице нет, — переход в никуда.
    static func entries(voiceMode: VoiceMode, recordedVoice: Bool, speedLimits: Bool = true,
                        carLink: Bool = true, carLog: Bool = true,
                        voiceGender: Bool = false) -> [SettingsSearchEntry] {
        func page(_ item: SettingsItem, _ rows: [(String, [String])]) -> [SettingsSearchEntry] {
            [SettingsSearchEntry(title: item.title, page: String(localized: "Настройки"), route: item.route)]
                + rows.map { SettingsSearchEntry(title: $0.0, page: item.title, route: item.route, keywords: $0.1) }
        }
        let voice = String(localized: "голос")
        let sound = String(localized: "звук")
        let notice = String(localized: "уведомления")
        var all: [SettingsSearchEntry] = []
        var voiceRows: [(String, [String])] = [
            (String(localized: "Голос о камерах"), [voice, String(localized: "Обо всех"), String(localized: "При превышении")]),
        ]
        if voiceMode == .always {
            voiceRows.append((String(localized: "Длина фраз"), [voice, String(localized: "Коротко"), String(localized: "Подробно")]))
        }
        if voiceMode != .off {
            voiceRows.append((String(localized: "Ночью короче"), [voice, String(localized: "ночь")]))
        }
        if recordedVoice {
            voiceRows.append((String(localized: "Голос диктора"), [voice]))
        }
        if voiceGender {
            voiceRows.append((String(localized: "Голос"), [voice, String(localized: "Женский"), String(localized: "Мужской")]))
        }
        all += page(.alerts, voiceRows + [
            (String(localized: "Громкость голоса и сигнала"), [sound]),
            (String(localized: "Сигнал у камеры"), [sound, String(localized: "бип")]),
            (String(localized: "Вибрация у камеры"), []),
            (String(localized: "Прослушать и показать пример"), [sound]),
            (String(localized: "Лимиты скорости"), [String(localized: "скорость")]),
        ] + (speedLimits ? [
            (String(localized: "Допуск к лимиту, км/ч"), [String(localized: "скорость"), String(localized: "превышение")]),
            (String(localized: "Голос о превышении"), [voice, String(localized: "скорость")]),
        ] : []) + [
            (String(localized: "Уведомления о камерах"), [notice, String(localized: "фон")]),
            (String(localized: "Без голоса"), [sound, voice, String(localized: "выключить")]),
        ])
        all.append(SettingsSearchEntry(title: String(localized: "Скрытые камеры"), page: SettingsItem.alerts.title,
                                       route: "hidden", keywords: [String(localized: "камера")]))
        all += page(.trip, [
            (String(localized: "Старт поездки"), [String(localized: "автостарт")]),
        ] + (carLink ? [(String(localized: "Моя машина"), ["Bluetooth", "CarPlay"])] : []) + [
            (String(localized: "Не гасить экран"), [String(localized: "экран")]),
            (String(localized: "Работаю водителем"), [String(localized: "такси"), String(localized: "смена")]),
        ])
        all += page(.route, [
            (String(localized: "Повороты голосом"), [voice, String(localized: "навигация")]),
            (String(localized: "Предлагать варианты"), [String(localized: "маршрут")]),
            (String(localized: "Учитывать мои поездки"), [String(localized: "маршрут")]),
            (String(localized: "Время прибытия по моей езде"), [String(localized: "маршрут")]),
            (String(localized: "Погода на карте"), [String(localized: "погода")]),
            (String(localized: "Погода утром"), [String(localized: "погода"), notice]),
            (String(localized: "На перевалах"), [String(localized: "погода")]),
        ])
        all += page(.map, [
            (String(localized: "Тема"), [String(localized: "тёмная"), String(localized: "светлая"), String(localized: "ночь")]),
            (String(localized: "Значок на карте"), [String(localized: "машина"), String(localized: "стрелка")]),
            (String(localized: "Камеры на карте"), [String(localized: "фильтр")]),
        ])
        all += page(.offline, [(String(localized: "Удалить все карты"), [String(localized: "без интернета")])])
        all += page(.vehicle, [
            (String(localized: "Тип машины"), [String(localized: "метан"), String(localized: "пропан"),
                                              String(localized: "бензин"), String(localized: "электромобиль")]),
            (String(localized: "Обслуживание"), [String(localized: "масло"), String(localized: "ОСАГО")]),
            (String(localized: "Госномер"), [String(localized: "штрафы")]),
            (String(localized: "Мои штрафы"), []),
            (String(localized: "Вести автодневник"), [String(localized: "журнал")]),
        ] + (carLog ? [(String(localized: "Журнал заправок"), [String(localized: "заправка")])] : []))
        all += page(.family, [(String(localized: "Добавить близкого"), [String(localized: "прибытие")])])
        all += page(.learning, [
            (String(localized: "Молчать у знакомых камер"), [voice]),
            (String(localized: "Частые места треног"), [String(localized: "тренога")]),
            (String(localized: "Говорить о них заранее"), [voice, String(localized: "тренога")]),
            (String(localized: "Подсказка «Домой»"), []),
            (String(localized: "Запоминать время дороги"), []),
            (String(localized: "Напоминать, когда выезжать"), [notice]),
            (String(localized: "Запоминать, где машина"), [String(localized: "парковка")]),
        ])
        all += page(.history, [
            (String(localized: "В iCloud"), ["iCloud", String(localized: "На iPhone")]),
            (String(localized: "Подробный трек"), [String(localized: "регистратор")]),
            (String(localized: "Сохранить копию в файл"), [String(localized: "перенос")]),
            (String(localized: "Восстановить из файла"), [String(localized: "перенос")]),
            (String(localized: "Таблица поездок"), ["Excel", "CSV"]),
            (String(localized: "Треки для других карт (GPX)"), ["GPX"]),
            (String(localized: "Удалить всю историю"), []),
        ])
        all += page(.privacy, [
            (String(localized: "Отправлять статистику"), []),
            (String(localized: "Помогать с пробками"), [String(localized: "пробки")]),
            (String(localized: "Не называть цель"), [String(localized: "экран блокировки")]),
        ])
        all += page(.language, [(String(localized: "Как в iPhone"), ["Oʻzbekcha", "Русский"])])
        all += page(.notifications, [
            (String(localized: "Итоги недели"), [notice]),
            (String(localized: "Обслуживание машины"), [notice]),
        ])
        all += page(.permissions, [(String(localized: "Геолокация"), [String(localized: "Всегда")])])
        all += page(.help, [])
        all += page(.about, [(String(localized: "Версия"), [])])
        let about = SettingsItem.about.title
        all += [
            SettingsSearchEntry(title: SettingsItem.database.title, page: about, route: SettingsItem.database.route,
                                keywords: [String(localized: "Проверить обновления"), String(localized: "Скрытые камеры")]),
            SettingsSearchEntry(title: SettingsItem.licenses.title, page: about, route: SettingsItem.licenses.route),
            SettingsSearchEntry(title: SettingsItem.openData.title, page: about, route: SettingsItem.openData.route),
        ]
        return all
    }
}
