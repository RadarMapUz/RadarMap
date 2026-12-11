//
//  MetroLines.swift
//  RadarMap
//
//  Цвета линий Ташкентского метро на карте (Чиланзарская, Узбекистанская,
//  Юнусабадская и Кольцевая / 30-летия Независимости).
//
//  Значок остаётся узнаваемой плашкой «М», а внизу добавляется аккуратная
//  цветная полоса линии — так пассажир и водитель с одного взгляда отличают
//  пересадочные и соседние ветки. Красный камеры (#D93025) не используется:
//  Чиланзарская линия взята приглушённым бордово-рубиновым тоном (ΔE > 40).
//
//  Список станций синхронизирован с server/poi/metro_tashkent.tsv (50 станций).
//

import Foundation

nonisolated enum MetroLines {

    /// Четыре линии Ташкентского метро.
    enum Line: String, CaseIterable, Sendable {
        case chilonzor
        case ozbekiston
        case yunusobod
        case halqa

        /// Имя картинки в стиле MapLibre (EnginePlaceIcons рисует по теме).
        var iconName: String { PoiClassIcons.iconName("metro-\(rawValue)") }

        /// Цвет нижней полосы линии на значке метро (0xRRGGBB).
        /// У Чиланзарской — приглушённый бордовый, далёкий от красного камер (#D93025).
        func barRGB(daylight: Bool) -> UInt32 {
            switch self {
            case .chilonzor:  return daylight ? 0xB84A6A : 0xCC6A86
            case .ozbekiston: return daylight ? 0x1D6FD6 : 0x4C94EE
            case .yunusobod:  return daylight ? 0x1F9D63 : 0x3EBA7E
            case .halqa:      return daylight ? 0xC78A1A : 0xE0A83B
            }
        }
    }

    /// Все 50 станций Ташкентского метро (RU, UZ латиница, UZ кириллица, варианты OSM).
    static let stationsByLine: [(line: Line, names: [String])] = [
        (.chilonzor, [
            "Чинор", "Chinor",
            "Янгихаёт", "Янгиҳаёт", "Yangihayot",
            "Сергели", "Sergeli",
            "Узгариш", "Ўзгариш", "Oʻzgarish", "O‘zgarish", "O'zgarish",
            "Чоштепа", "Choshtepa",
            "Алмазар", "Олмазор", "Olmazor",
            "Чиланзар", "Чилонзор", "Chilonzor",
            "Мирзо Улугбек", "Мирзо Улуғбек", "Mirzo Ulugʻbek", "Mirzo Ulug'bek",
            "Новза", "Novza",
            "Миллий бог", "Миллий боғ", "Milliy bogʻ", "Milliy bog'i", "Milliy bog'",
            "Халклар Дустлиги", "Халқлар дўстлиги", "Xalqlar doʻstligi", "Xalqlar do'stligi",
            "Пахтакор", "Paxtakor",
            "Мустакиллик майдони", "Мустақиллик майдони", "Mustaqillik maydoni",
            "Амир Темур хиёбони", "Amir Temur xiyoboni",
            "Хамид Алимджан", "Ҳамид Олимжон", "Hamid Olimjon",
            "Пушкинская", "Пушкин", "Pushkin",
            "Буюк Ипак Йули", "Буюк Ипак Йўли", "Buyuk Ipak Yoʻli", "Buyuk Ipak Yo'li",
        ]),
        (.ozbekiston, [
            "Беруни", "Беруний", "Beruniy",
            "Тинчлик", "Tinchlik",
            "Чорсу", "Chorsu",
            "Гафура Гуляма", "Ғофур Ғулом", "Gʻofur Gʻulom", "G'afur G'ulom", "G'ofur G'ulom",
            "Алишера Навои", "Алишер Навоий", "Alisher Navoiy",
            "Узбекистанская", "Ўзбекистон", "Oʻzbekiston", "O'zbekiston",
            "Космонавтлар", "Kosmonavtlar",
            "Айбек", "Ойбек", "Oybek",
            "Ташкент", "Тошкент", "Toshkent",
            "Машинасозлар", "Mashinasozlar",
            "Дустлик", "Дўстлик", "Doʻstlik", "Do'stlik",
        ]),
        (.yunusobod, [
            "Туркистон", "Turkiston",
            "Юнусабад", "Юнусобод", "Yunusobod",
            "Шахристан", "Шаҳристон", "Shahriston",
            "Бадамзар", "Бодомзор", "Bodomzor",
            "Минор", "Minor",
            "Абдулла Кодирий", "Абдулла Қодирий", "Abdulla Qodiriy",
            "Юнус Раджаби", "Юнус Ражабий", "Yunus Rajabiy",
            "Минг Урик", "Минг Ўрик", "Ming Oʻrik", "Mingoʻrik", "Ming O'rik", "Mingo'rik",
        ]),
        (.halqa, [
            "Технопарк", "Texnopark",
            "Яшнобод", "Yashnobod",
            "Тузель", "Тузел", "Tuzel",
            "Олмос", "Olmos",
            "Рохат", "Роҳат", "Rohat",
            "Янгиобод", "Yangiobod",
            "Куйлюк", "Қўйлиқ", "Qoʻyliq", "Qo‘yliq", "Qo'yliq",
            "Матонат", "Matonat",
            "Киёт", "Қиёт", "Qiyot",
            "Толарик", "Толариқ", "Tolariq", "Tolarik",
            "Хонобод", "Xonobod",
            "Курувчилар", "Қурувчилар", "Quruvchilar",
            "Турон", "Turon",
            "Кипчак", "Қипчоқ", "Qipchoq", "Qipchok",
        ]),
    ]

    /// Быстрый индекс: нормализованное имя → линия.
    private static let lookup: [String: Line] = {
        var map: [String: Line] = [:]
        for (line, names) in stationsByLine {
            for name in names {
                let key = normalize(name)
                if map[key] == nil { map[key] = line }
            }
        }
        return map
    }()

    /// Определить линию станции метро по названию; nil — неизвестная станция.
    static func line(forStation name: String) -> Line? {
        lookup[normalize(name)]
    }

    private static func normalize(_ raw: String) -> String {
        var text = raw
            .replacingOccurrences(of: "ʻ", with: "'")
            .replacingOccurrences(of: "ʼ", with: "'")
            .replacingOccurrences(of: "‘", with: "'")
            .replacingOccurrences(of: "’", with: "'")
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
        for prefix in ["метро ", "metro ", "ст. ", "ст. м. "] {
            if text.hasPrefix(prefix) {
                text = String(text.dropFirst(prefix.count))
                break
            }
        }
        return text
    }

    /// Выражение стиля MapLibre для `subclass == "subway"` слоя `poi-railway`:
    /// ищет станцию по `name:ru` или `name` и возвращает значок линии с цветной
    /// полосой; для остальных станций — общий значок метро `radar-poi-metro`.
    static var iconMatch: [Any] {
        var byLine: [Line: [String]] = [:]
        var seen: Set<String> = []
        for (line, names) in stationsByLine {
            for name in names where seen.insert(name).inserted {
                byLine[line, default: []].append(name)
            }
        }
        var expr: [Any] = ["match", ["coalesce", ["get", "name:ru"], ["get", "name"], ""]]
        for line in Line.allCases {
            guard let labels = byLine[line], !labels.isEmpty else { continue }
            expr += [labels.sorted(), line.iconName]
        }
        expr.append(PoiClassIcons.iconName("metro"))
        return expr
    }
}
