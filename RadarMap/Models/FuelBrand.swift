//
//  FuelBrand.swift
//  RadarMap
//
//  Одна сеть заправок — одно имя на экране (12.12). В OSM «Узбекнефтегаз»
//  записан шестью способами, и список «АЗС» в машине выглядел как шесть
//  разных сетей. Только показ: имя записи и поиск по нему не меняются.
//  Чистая логика — FuelBrandTests.
//

import Foundation

nonisolated enum FuelBrand {

    /// Имя известной сети на языке приложения; nil — показывать как записано.
    static func canonical(_ name: String) -> String? {
        switch key(name) {
        case "uzbekneftegaz", "uzbekneftgaz", "uzneftegaz": return String(localized: "Узбекнефтегаз")
        case "lukoil", "lukojl": return String(localized: "Лукойл")
        case "tatneft": return String(localized: "Татнефть")
        case "uzgazoil": return String(localized: "Узгазоил")
        case "metan": return String(localized: "Метан")
        case "mustang": return "Mustang"
        case "intranservice", "intranservis": return "Intran Service"
        case "poytahtoil", "poytaxtoil": return "Poytaxt Oil"
        default: return nil
        }
    }

    /// Ключ сравнения: только буквы и цифры, без регистра, кириллица латиницей.
    static func key(_ name: String) -> String {
        var out = ""
        for char in name.lowercased() {
            if let latin = cyrillic[char] {
                out += latin
            } else if char.isLetter || char.isNumber {
                out.append(char)
            }
        }
        return out
    }

    private static let cyrillic: [Character: String] = [
        "а": "a", "б": "b", "в": "v", "г": "g", "д": "d", "е": "e", "ё": "e", "ж": "zh", "з": "z",
        "и": "i", "й": "j", "к": "k", "л": "l", "м": "m", "н": "n", "о": "o", "п": "p", "р": "r",
        "с": "s", "т": "t", "у": "u", "ф": "f", "х": "h", "ц": "c", "ч": "ch", "ш": "sh", "щ": "sh",
        "ъ": "", "ы": "y", "ь": "", "э": "e", "ю": "yu", "я": "ya", "ў": "o", "қ": "q", "ғ": "g", "ҳ": "h",
    ]
}
