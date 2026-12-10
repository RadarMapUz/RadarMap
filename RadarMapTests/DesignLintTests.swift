//
//  DesignLintTests.swift
//  RadarMapTests
//
//  Сторож единого языка дизайна (docs/design_language.md): читает исходники
//  из `cleanPaths` и ловит то, что уводит экран мимо шкалы и токенов. Файлы
//  вне проверки — в `exclusions` с причиной. Строка с `// lint:allow <причина>`
//  и файл с `// lint:allow-file <причина>` не проверяются; комментарии тоже.
//
//  С 10.12 (этап 0) — правила R5 (три радиуса), R7 (три веса), R8 (без
//  теней), R9 (отступы только токенами сетки), R10 (цвет плитки — только
//  `tone:`, не `tint:`) и R11 (капсула — только у чипов выбора). Нарушения, которые чистят
//  этапы 1–6, перечислены в `pending` по файлам с пометкой этапа; файл,
//  ставший чистым, обязан уйти из списка (`testPendingListIsNotStale`).
//
//  Виджеты и часы: своя мини-шкала `Font.widget`/`widgetNumeral`
//  (Shared/WidgetType: 12/15/19/24/30/38). `.buttonStyle(.plain)` там
//  разрешён: у виджета и часов нет PressableStyle.
//

import XCTest
@testable import RadarMap

final class DesignLintTests: XCTestCase {

    /// Пути от корня проекта: папка или файл.
    private let cleanPaths = [
        "RadarMap/Features/",
        "RadarMap/CarPlay/",
        "RadarMap/DesignSystem/",
        "RadarMapWidgets/",
        "RadarWatch/",
    ]

    /// Что внутри `cleanPaths` не проверяется: часть пути, причина и правила,
    /// которые действуют и там (`keeps`).
    private let exclusions: [(match: String, reason: String, keeps: Set<String>)] = [
        ("/Engine/", "стиль и слои движка карты: рисунок, не интерфейс", []),
        ("Debug", "отладочные экраны и ключи запуска, в релиз не попадают", []),
        ("Demo", "демо-данные для снимков, в релиз не попадают", []),
        ("ShareCard", "картинки для шеринга рисуются своим кеглем; тени запрещены и там", ["R8"]),
        ("TripMapSnapshot.swift", "снимок карты — рисунок; тени запрещены и там", ["R8"]),
    ]

    /// Нарушения, которые вычищают этапы 1–6 плана (docs/design_language.md,
    /// раздел 5): правило → файл → этап. Новый файл сюда не добавляют — он
    /// пишется по токенам сразу. TODO(этапы 1–6): вычистить и убрать строку.
    private let pending: [String: [String: String]] = [
        "R11": [
            "RadarMap/CarPlay/CarPlayDashboardView.swift": "этап 2",
            "RadarMap/CarPlay/CarPlayOverlay.swift": "этап 2",
            "RadarMap/CarPlay/Components/CarPlayStatusChips.swift": "этап 2",
            "RadarMap/Features/Map/ApproachAlertView.swift": "этап 2",
            "RadarMap/Features/Map/MapScreen+TopPanels.swift": "этапы 1–2",
            "RadarMap/Features/Map/MapViewControls.swift": "этап 1",
            "RadarMap/Features/Map/OfflineOfferCard.swift": "этап 1",
            "RadarMap/Features/Map/ParkedCarChip.swift": "этап 1",
            "RadarMap/Features/Map/QuickTogglesBar.swift": "этап 2",
            "RadarMap/Features/Map/StreetNamePill.swift": "этап 2",
            "RadarMap/Features/Map/TripDestinationRow.swift": "этап 2",
            "RadarMap/Features/Onboarding/OnboardingPermissionStep.swift": "онбординг — вне этапов 1–6",
            "RadarMap/Features/Onboarding/OnboardingView.swift": "онбординг — вне этапов 1–6",
            "RadarMap/Features/Trip/ItogiPeriodHero.swift": "этап 5",
            "RadarMap/Features/Trip/RatingDetailSheet.swift": "этап 5",
            "RadarMapWidgets/CameraActivityWidget.swift": "этап 6",
            "RadarWatch/WatchHUDView.swift": "этап 6",
        ],
        "R5": [
            "RadarMap/Features/Trip/ItogiBarsChart.swift": "этап 5",
            "RadarMap/Features/Trip/RatingDetailSheet.swift": "этап 5",
            "RadarMapWidgets/RadarCommuteWidget.swift": "этап 6",
            "RadarMapWidgets/RadarStatsWidget.swift": "этап 6",
        ],
        "R7": [
            "RadarMapWidgets/CameraActivityWidget.swift": "этап 6",
            "RadarMapWidgets/RadarCommuteWidget.swift": "этап 6",
            "RadarMapWidgets/RadarStatsWidget.swift": "этап 6",
            "RadarMapWidgets/RadarWeekWidget.swift": "этап 6",
            "RadarMapWidgets/WidgetStyle.swift": "этап 6",
            "RadarWatch/WatchHUDView.swift": "этап 6",
        ],
        "R8": [
            "RadarMap/DesignSystem/CameraMarkerArt.swift": "??",
            "RadarMap/DesignSystem/PlaceIconArt.swift": "??",
        ],
        "R9": [
            "RadarMap/CarPlay/CarPlayDashboardView.swift": "этап 2",
            "RadarMap/CarPlay/CarPlayEngineLayer.swift": "этап 2",
            "RadarMap/CarPlay/CarPlayInstrumentClusterSceneDelegate.swift": "этап 2",
            "RadarMap/CarPlay/CarPlayOverlay.swift": "этап 2",
            "RadarMap/CarPlay/Components/CarPlayStatusChips.swift": "этап 2",
            "RadarMap/DesignSystem/ListRows.swift": "??",
            "RadarMap/DesignSystem/SheetHeader.swift": "??",
            "RadarMap/Features/Fines/FineEntrySheet+Match.swift": "этап 5",
            "RadarMap/Features/Fines/FineEntrySheet+Sections.swift": "этап 5",
            "RadarMap/Features/Fines/FinesScreen+Possible.swift": "этап 5",
            "RadarMap/Features/Fines/FinesScreen+Rows.swift": "этап 5",
            "RadarMap/Features/Fines/FinesScreen.swift": "этап 5",
            "RadarMap/Features/Map/AddCameraBar.swift": "этап 1",
            "RadarMap/Features/Map/AlongRouteSheet.swift": "этап 3",
            "RadarMap/Features/Map/ApproachAlertView.swift": "этап 2",
            "RadarMap/Features/Map/ArrivalCardView.swift": "этап 2",
            "RadarMap/Features/Map/CameraDetailSheet.swift": "этап 3",
            "RadarMap/Features/Map/CarPlayHandoffView.swift": "этап 2",
            "RadarMap/Features/Map/FamilyTripViews.swift": "этап 2",
            "RadarMap/Features/Map/IdleCameraChip.swift": "этап 1",
            "RadarMap/Features/Map/IdleDock.swift": "этап 1",
            "RadarMap/Features/Map/LongTripMapSection.swift": "этап 3",
            "RadarMap/Features/Map/LongTripSheet.swift": "этап 3",
            "RadarMap/Features/Map/MapBaseLayers.swift": "этап 1",
            "RadarMap/Features/Map/MapPointBar.swift": "этап 1",
            "RadarMap/Features/Map/MapPopoverChrome.swift": "этап 1",
            "RadarMap/Features/Map/MapScreen+BottomPanels.swift": "этапы 1–2",
            "RadarMap/Features/Map/MapScreen+Controls.swift": "этап 1",
            "RadarMap/Features/Map/MapScreen+TopPanels.swift": "этапы 1–2",
            "RadarMap/Features/Map/MapScreen.swift": "этап 1",
            "RadarMap/Features/Map/MapTickGates.swift": "этап 1",
            "RadarMap/Features/Map/MapViewControls.swift": "этап 1",
            "RadarMap/Features/Map/NavigationHUD.swift": "этап 2",
            "RadarMap/Features/Map/NearestCameraReadout.swift": "этап 2",
            "RadarMap/Features/Map/OfflineOfferCard.swift": "этап 1",
            "RadarMap/Features/Map/ParkedCarChip.swift": "этап 1",
            "RadarMap/Features/Map/QuickTogglesBar.swift": "этап 2",
            "RadarMap/Features/Map/ReportButton.swift": "этап 2",
            "RadarMap/Features/Map/RouteBuildCard.swift": "этап 2",
            "RadarMap/Features/Map/RoutePanel.swift": "этап 2",
            "RadarMap/Features/Map/SpeedHUDView.swift": "этап 2",
            "RadarMap/Features/Map/StopTripButton.swift": "этап 2",
            "RadarMap/Features/Map/StreetNamePill.swift": "этап 2",
            "RadarMap/Features/Map/TrafficLegendViews.swift": "этап 1",
            "RadarMap/Features/Map/TripDestinationRow.swift": "этап 2",
            "RadarMap/Features/Map/TripLiveBar.swift": "этап 2",
            "RadarMap/Features/Map/TripMenuPanel.swift": "этап 1",
            "RadarMap/Features/Map/TripodPlaceSheet.swift": "этап 3",
            "RadarMap/Features/Map/WeatherTodayViews.swift": "этап 1",
            "RadarMap/Features/Map/WhatsNewSheet.swift": "этап 1",
            "RadarMap/Features/Onboarding/OnboardingPermissionStep.swift": "онбординг — вне этапов 1–6",
            "RadarMap/Features/Onboarding/OnboardingScenes.swift": "онбординг — вне этапов 1–6",
            "RadarMap/Features/Onboarding/OnboardingSetup.swift": "онбординг — вне этапов 1–6",
            "RadarMap/Features/Onboarding/OnboardingView.swift": "онбординг — вне этапов 1–6",
            "RadarMap/Features/Search/MyPlacesSheet.swift": "этап 3",
            "RadarMap/Features/Search/PlacePickerMap.swift": "этап 3",
            "RadarMap/Features/Search/PlaceRows.swift": "этап 3",
            "RadarMap/Features/Search/SearchCategoryList.swift": "этап 3",
            "RadarMap/Features/Search/SearchView.swift": "этап 3",
            "RadarMap/Features/Settings/CarLinkSettingsSection.swift": "этап 4",
            "RadarMap/Features/Settings/CloudSyncSection.swift": "этап 4",
            "RadarMap/Features/Settings/CursorStylePicker.swift": "этап 4",
            "RadarMap/Features/Settings/EnergyCheckView.swift": "этап 4",
            "RadarMap/Features/Settings/EnergyChoiceEditors.swift": "этап 4",
            "RadarMap/Features/Settings/EnergyEditors.swift": "этап 4",
            "RadarMap/Features/Settings/EnergyExamples.swift": "этап 4",
            "RadarMap/Features/Settings/EnergyJournalPage.swift": "этап 4",
            "RadarMap/Features/Settings/EnergySettingsPage.swift": "этап 4",
            "RadarMap/Features/Settings/EnergyWizard.swift": "этап 4",
            "RadarMap/Features/Settings/EraseHistorySheet.swift": "этап 4",
            "RadarMap/Features/Settings/FamilyRecipientPage.swift": "этап 4",
            "RadarMap/Features/Settings/FamilyShareSettingsPage.swift": "этап 4",
            "RadarMap/Features/Settings/FeedbackFormView.swift": "этап 4",
            "RadarMap/Features/Settings/LicensesPages.swift": "этап 4",
            "RadarMap/Features/Settings/MaintenanceEditSheet.swift": "этап 4",
            "RadarMap/Features/Settings/MaintenancePage.swift": "этап 4",
            "RadarMap/Features/Settings/NumberField.swift": "этап 4",
            "RadarMap/Features/Settings/OfflineMapsView.swift": "этап 4",
            "RadarMap/Features/Settings/SettingsAppPages.swift": "этап 4",
            "RadarMap/Features/Settings/SettingsHelpPage.swift": "этап 4",
            "RadarMap/Features/Settings/SettingsMinePages.swift": "этап 4",
            "RadarMap/Features/Settings/SettingsPages.swift": "этап 4",
            "RadarMap/Features/Settings/SettingsView.swift": "этап 4",
            "RadarMap/Features/Settings/TripHistorySettingsPage.swift": "этап 4",
            "RadarMap/Features/Trip/ArchiveTripsPage.swift": "этап 5",
            "RadarMap/Features/Trip/CommuteCard.swift": "этап 5",
            "RadarMap/Features/Trip/CommuteChartCard.swift": "этап 5",
            "RadarMap/Features/Trip/CommuteDetailSheet.swift": "этап 5",
            "RadarMap/Features/Trip/CommuteLossCard.swift": "этап 5",
            "RadarMap/Features/Trip/CommuteQuestions.swift": "этап 5",
            "RadarMap/Features/Trip/ItogiBarsChart.swift": "этап 5",
            "RadarMap/Features/Trip/ItogiCalendarPage.swift": "этап 5",
            "RadarMap/Features/Trip/ItogiIconGallery.swift": "этап 5",
            "RadarMap/Features/Trip/ItogiPeriodHero.swift": "этап 5",
            "RadarMap/Features/Trip/ItogiPreviews.swift": "этап 5",
            "RadarMap/Features/Trip/ItogiWords.swift": "этап 5",
            "RadarMap/Features/Trip/PassMapSheet.swift": "этап 5",
            "RadarMap/Features/Trip/PeriodMapSheet.swift": "этап 5",
            "RadarMap/Features/Trip/RatingDetailSheet.swift": "этап 5",
            "RadarMap/Features/Trip/SharePreviewSheet.swift": "этап 5",
            "RadarMap/Features/Trip/SpeedProfileChart.swift": "этап 5",
            "RadarMap/Features/Trip/StatsInfoSheets.swift": "этап 5",
            "RadarMap/Features/Trip/TripDetailSheet.swift": "этап 5",
            "RadarMap/Features/Trip/TripEndCard.swift": "этап 5",
            "RadarMap/Features/Trip/TripEnergyCard.swift": "этап 5",
            "RadarMap/Features/Trip/TripHistorySection.swift": "этап 5",
            "RadarMap/Features/Trip/TripStatsSheet+Blocks.swift": "этап 5",
            "RadarMap/Features/Trip/TripStatsSheet+Hero.swift": "этап 5",
            "RadarMap/Features/Trip/TripStatsSheet+Lifetime.swift": "этап 5",
            "RadarMap/Features/Trip/TripStatsSheet+Pages.swift": "этап 5",
            "RadarMap/Features/Trip/TripStatsSheet+Risk.swift": "этап 5",
            "RadarMap/Features/Trip/TripStatsSheet+Road.swift": "этап 5",
            "RadarMap/Features/Trip/TripStatsSheet+Trips.swift": "этап 5",
            "RadarMap/Features/Trip/TripStatsSheet.swift": "этап 5",
            "RadarMap/Features/Trip/TripStopsSection.swift": "этап 5",
            "RadarMap/Features/Trip/WorkShiftsCard.swift": "этап 5",
            "RadarMapWidgets/CameraActivityWidget.swift": "этап 6",
            "RadarMapWidgets/RadarCommuteWidget.swift": "этап 6",
            "RadarMapWidgets/RadarStatsWidget.swift": "этап 6",
            "RadarMapWidgets/RadarWeekWidget.swift": "этап 6",
            "RadarMapWidgets/WidgetStyle.swift": "этап 6",
            "RadarWatch/WatchHUDView.swift": "этап 6",
        ],
    ]

    private let scale: Set<Int> = [12, 15, 19, 24, 30, 38, 46]
    /// Мини-шкала виджетов и часов (Font.widgetScale).
    private let widgetScale: Set<Int> = [12, 15, 19, 24, 30, 38]

    private static func isExtension(_ path: String) -> Bool {
        path.hasPrefix("RadarMapWidgets/") || path.hasPrefix("RadarWatch/")
    }

    private struct Rule {
        let name: String
        let regex: NSRegularExpression
        /// Дополнительное условие по совпадению; nil — совпадение и есть нарушение.
        var isViolation: ((NSTextCheckingResult, String) -> Bool)? = nil
        var appliesTo: (String) -> Bool = { _ in true }
    }

    private func re(_ pattern: String) -> NSRegularExpression {
        // swiftlint:disable:next force_try
        try! NSRegularExpression(pattern: pattern)
    }

    private func group(_ match: NSTextCheckingResult, _ index: Int, in line: String) -> String {
        Range(match.range(at: index), in: line).map { String(line[$0]) } ?? ""
    }

    /// Радиус — только один из трёх токенов (2.2), без арифметики с числом.
    private let radiusToken = try! NSRegularExpression(pattern: #"Theme\.corner(?:Panel|Inner|Small)\b"#)  // swiftlint:disable:this force_try
    private let numberArithmetic = try! NSRegularExpression(pattern: #"[+\-*/]\s*\d|\d\s*[+\-*/]"#)  // swiftlint:disable:this force_try

    private func contains(_ regex: NSRegularExpression, _ text: String) -> Bool {
        regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)) != nil
    }

    private var rules: [Rule] {
        [
            // Первый аргумент целиком: кегль в тернарнике (`.dense(compact ? 17 : 23)`)
            // уводил экран мимо шкалы, а прежнее правило видело только `.dense(17`.
            Rule(name: "R1 кегль вне шкалы",
                 regex: re(#"\.(ui|dense|numeral|denseNumeral|widget|widgetNumeral)\(([^,()]*)"#),
                 isViolation: { match, line in
                     let name = self.group(match, 1, in: line)
                     return !self.sizesInScale(self.group(match, 2, in: line),
                                               scale: name.hasPrefix("widget") ? self.widgetScale : self.scale)
                 }),
            Rule(name: "R2 .system(size:)",
                 regex: re(#"\.system\(size:"#),
                 appliesTo: { !$0.hasPrefix("RadarMap/DesignSystem/") }),
            Rule(name: "R3 текстовый стиль системы",
                 regex: re(#"\.font\(\.(footnote|subheadline|caption2?|headline|body|callout|title[23]?|largeTitle)\b"#)),
            Rule(name: "R3 текстовый стиль системы через .system",
                 regex: re(#"\.system\(\.(footnote|subheadline|caption2?|headline|body|callout|title[23]?|largeTitle)\b"#)),
            Rule(name: "R4 системный buttonStyle",
                 regex: re(#"\.buttonStyle\(\.(plain|bordered|borderless|borderedProminent)\)"#),
                 appliesTo: { !Self.isExtension($0) }),
            // Три радиуса: 20 / 12 / 8. Число, переменная и прежние синонимы
            // (`cornerLarge`, `cornerMedium`, `cornerControl`, `cornerTile`) — мимо.
            Rule(name: "R5 радиус вне трёх токенов",
                 regex: re(#"Theme\.corner(?!Panel\b|Inner\b|Small\b)\w+|(?:cornerRadius:|\.cornerRadius\(|(?:topLeading|topTrailing|bottomLeading|bottomTrailing)Radius:)\s*((?:[^,()\n]|\([^()\n]*\))*)"#),
                 isViolation: { match, line in
                     guard match.range(at: 1).location != NSNotFound else { return true }
                     let argument = self.group(match, 1, in: line)
                     return !self.contains(self.radiusToken, argument) || self.contains(self.numberArithmetic, argument)
                 }),
            // И голые `.white`/`.black` без `Color.` — в fill, stroke, shadow,
            // тернарнике; `Color(white:)` и `Color(UIColor.white)` — тот же
            // сырой цвет; `UIColor.white` и `Theme.Icon.ring` — не они.
            Rule(name: "R6 сырой белый или чёрный",
                 regex: re(#"(?<![A-Za-z])Color\.(white|black)\b|\.foregroundStyle\(\.(white|black|secondary|primary)\b|(?<![\w)\].])\.(white|black)\b|(?<![A-Za-z])Color\((white:|UIColor\.(white|black)\b)"#)),
            // Три веса: bold / semibold / regular (2.3).
            Rule(name: "R7 вес heavy/medium/black",
                 regex: re(#"(?:(?:weight:|fontWeight\(|\.weight\()\s*\.|Weight\s*=\s*\.|Weight\.|\.(?:ui|uiFree|dense|numeral|denseNumeral|numeralFree|widget|widgetNumeral|widgetFigure)\([^()\n]*,[^()\n]*\.)(heavy|medium|black)\b"#)),
            // Без теней (принцип 3): поверхность отделяют кромка и фон.
            Rule(name: "R8 тень",
                 regex: re(#"\bshadow\(|\bsetShadow\("#)),
            // Отступы — только `Theme.Space` (2.1); ноль — не отступ.
            Rule(name: "R9 отступ числом",
                 regex: re(#"\b(?:padding|safeAreaPadding|contentMargins|listSectionSpacing|listRowInsets)\(((?:[^()\n]|\((?:[^()\n]|\([^()\n]*\))*\))*)\)|\b(?:spacing|horizontalSpacing|verticalSpacing|minLength):\s*((?:[^,()\n]|\([^()\n]*\))*)"#),
                 isViolation: { match, line in
                     let argument = self.group(match, 1, in: line) + " " + self.group(match, 2, in: line)
                     return self.hasNonZeroNumber(argument)
                 }),
            // Капсула — форма только чипа выбора (2.2): чип — в `ChoiceChip` и
            // `MapChip`, остальное — `// lint:allow чип выбора` по строке.
            Rule(name: "R11 капсула не у чипа выбора",
                 regex: re(#"in: Capsule\(\)|(?:clipShape|contentShape|mapSurface|carPanel|background)\(Capsule\(\)"#),
                 appliesTo: { !$0.hasSuffix("DesignSystem/Controls.swift") && !$0.hasSuffix("DesignSystem/MapChip.swift") }),
        ]
    }

    /// R10: цвет плитки берётся только из `tone:`. Цветной `tint:` у строки или
    /// значка без облика `.glyph` плитку не красит (тон выбирается только явно) —
    /// значит, его пишут по ошибке. Вызов многострочный, поэтому разбор по скобкам.
    private static let tileConstructor = try! NSRegularExpression(  // swiftlint:disable:this force_try
        pattern: #"\b(IconBadge|RowContent|ListRowItem|ItogiRowItem|CardHeader|EmptyState|PlaceRow|PlaceActionRow)\("#)

    /// Номера строк, где у конструктора плитки цветной `tint:`.
    static func tileTintLines(_ text: String) -> [Int] {
        let chars = Array(text.utf16)
        var lines: [Int] = []
        for match in tileConstructor.matches(in: text, range: NSRange(location: 0, length: chars.count)) {
            var index = match.range.upperBound, depth = 1
            while index < chars.count, depth > 0 {
                if chars[index] == 40 { depth += 1 } else if chars[index] == 41 { depth -= 1 }
                index += 1
            }
            let body = String(utf16CodeUnits: Array(chars[match.range.upperBound..<max(match.range.upperBound, index - 1)]),
                              count: max(0, index - 1 - match.range.upperBound))
            guard !body.contains("style: .glyph"), let tint = body.range(of: #"\btint:\s*"#, options: .regularExpression)
            else { continue }
            var argument = "", level = 0
            for char in body[tint.upperBound...] {
                if "([".contains(char) { level += 1 } else if ")]".contains(char) { level -= 1 }
                if char == ",", level == 0 { break }
                argument.append(char)
            }
            let colour = argument.replacingOccurrences(of: #"Theme\.text(Secondary|Tertiary|Primary)"#, with: "",
                                                       options: .regularExpression)
            guard colour.range(of: #"Theme\.|PassVerdict\."#, options: .regularExpression) != nil else { continue }
            let prefix = String(utf16CodeUnits: Array(chars[0..<match.range.upperBound]), count: match.range.upperBound)
                + body[..<tint.lowerBound]
            lines.append(prefix.filter { $0 == "\n" }.count + 1)
        }
        return lines
    }

    func testTileTintRuleCatchesColourWithoutTone() {
        XCTAssertEqual(Self.tileTintLines("RowContent(symbol: \"x\",\n    tint: Theme.warning, title: t)"), [2])
        XCTAssertEqual(Self.tileTintLines("ItogiRowItem(id: \"a\", symbol: s, tint: PassVerdict.edge.tint, title: t)"), [1])
        XCTAssertTrue(Self.tileTintLines("RowContent(symbol: s, tint: isEmpty ? Theme.textTertiary : Theme.textSecondary)").isEmpty)
        XCTAssertTrue(Self.tileTintLines("IconBadge(symbol: s, tint: tint, size: side, style: .glyph)").isEmpty)
        XCTAssertTrue(Self.tileTintLines("RowContent(symbol: s, tone: Theme.attentionTone, title: t)").isEmpty)
    }

    private let numberLiteral = try! NSRegularExpression(pattern: #"(?<![\w.$])\d+(?:\.\d+)?(?![\w.])"#)  // swiftlint:disable:this force_try

    /// Множитель размера (`size * 0.45`) — не кегль: кегль от фигуры.
    private let multiplier = try! NSRegularExpression(pattern: #"[*/]\s*\d+(?:\.\d+)?|\d+(?:\.\d+)?\s*[*/]"#)  // swiftlint:disable:this force_try

    private func numbers(in text: String) -> [String] {
        numberLiteral.matches(in: text, range: NSRange(text.startIndex..., in: text)).compactMap {
            Range($0.range, in: text).map { String(text[$0]) }
        }
    }

    /// Все числа в аргументе кегля — из шкалы; дробное — всегда мимо неё.
    private func sizesInScale(_ argument: String, scale: Set<Int>) -> Bool {
        let argument = multiplier.stringByReplacingMatches(
            in: argument, range: NSRange(argument.startIndex..., in: argument), withTemplate: " ")
        return numbers(in: argument).allSatisfy { Int($0).map(scale.contains) ?? false }
    }

    private func hasNonZeroNumber(_ argument: String) -> Bool {
        numbers(in: argument).contains { (Double($0) ?? 1) != 0 }
    }

    /// Сторож сам ловит то, что должен, и не ловит законное.
    func testRulesCatchWhatTheyShould() {
        let samples: [(String, String)] = [
            (".font(.dense(compact ? 17 : 23, .bold))", "R1"),
            (".font(.ui(13.5))", "R1"),
            (".fill(.white.opacity(0.3))", "R6"),
            ("glow: over ? Theme.danger : .black.opacity(0.3)", "R6"),
            (".fill(Color(white: 0.2))", "R6"),
            (".background(Color(UIColor.black))", "R6"),
            (".font(.widget(13))", "R1"),
            (".font(.widgetNumeral(compact ? 30 : 46))", "R1"),
            ("RoundedRectangle(cornerRadius: 14, style: .continuous)", "R5"),
            ("RoundedRectangle(cornerRadius: radius)", "R5"),
            (".clipShape(.rect(cornerRadius: Theme.cornerPanel + 4))", "R5"),
            ("let r = Theme.cornerMedium", "R5"),
            (".cornerRadius(ChartStyle.barRadius)", "R5"),
            (".font(.ui(15, .medium))", "R7"),
            (".font(.dense(19, lane.isValid ? .heavy : .regular))", "R7"),
            (".font(.system(size: 13, weight: .black))", "R7"),
            ("UIFont.systemFont(ofSize: 15, weight: .heavy)", "R7"),
            (".fontWeight(.medium)", "R7"),
            (".shadow(color: Theme.danger, radius: 2)", "R8"),
            ("shadow(color: ink, radius: 14, y: 6)", "R8"),
            (".padding(14)", "R9"),
            (".padding(.horizontal, compact ? 0 : 10)", "R9"),
            (".padding(.bottom, -6)", "R9"),
            ("HStack(spacing: 6) {", "R9"),
            ("VStack(spacing: tone == nil ? 6 : Theme.Space.gap) {", "R9"),
            (".padding(EdgeInsets(top: 8, leading: 0, bottom: 0, trailing: 0))", "R9"),
            ("Grid(alignment: .leading, horizontalSpacing: 16, verticalSpacing: 10) {", "R9"),
            (".contentMargins(.horizontal, 16, for: .scrollContent)", "R9"),
            (".listRowInsets(EdgeInsets(top: 4, leading: 16, bottom: 4, trailing: 16))", "R9"),
            (".listSectionSpacing(16)", "R9"),
            ("Spacer(minLength: 8)", "R9"),
            ("cg.setShadow(offset: .zero, blur: 2, color: ink)", "R8"),
            (".font(.ui(15).weight(.medium))", "R7"),
            (".background(Theme.quietFill, in: Capsule())", "R11"),
            (".mapSurface(Capsule())", "R11"),
        ]
        for (code, rule) in samples {
            XCTAssertTrue(hits(code).contains { $0.hasPrefix(rule) }, "не пойман: \(code)")
        }
        let clean = [".font(.dense(compact ? 15 : 19, .bold))", ".font(.ui(size))",
                     "UIColor.white", "Theme.Icon.ring", "FuelCost.rounded($0)", ".whiteArrow",
                     ".font(.widget(compact ? 15 : 38))", "Color(uiColor: Theme.rgb(0xFFFFFF))",
                     ".font(.widgetNumeral(size * 0.45, .bold))",
                     "RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)",
                     "RoundedRectangle(cornerRadius: size >= 44 ? Theme.cornerInner : Theme.cornerSmall)",
                     ".font(.ui(15, .semibold))", ".presentationDetents([.medium, .large])",
                     "UIImpactFeedbackGenerator(style: .medium)", "VStack(spacing: 0) {",
                     ".padding(Theme.Space.edge)", ".padding(.horizontal, RowMetrics.horizontal)",
                     "HStack(spacing: Theme.Space.gap) {", ".padding(.top, compact ? 0 : Theme.Space.tight)",
                     ".listRowInsets(EdgeInsets())", "Spacer(minLength: 0)", ".listSectionSpacing(.compact)",
                     "Capsule().fill(Theme.accentFill).frame(width: 3, height: 12)"]
        for code in clean {
            XCTAssertTrue(hits(code).isEmpty, "ложное срабатывание: \(code) → \(hits(code))")
        }
    }

    private func hits(_ code: String) -> [String] {
        let whole = NSRange(code.startIndex..., in: code)
        return rules.filter { rule in
            rule.regex.matches(in: code, range: whole).contains { rule.isViolation?($0, code) ?? true }
        }.map(\.name)
    }

    /// Правила, снятые с файла: nil — снят весь файл, пусто — ничего не снято.
    static func fileAllowedRules(_ text: String) -> Set<String>? {
        var rules: Set<String> = []
        for line in text.split(separator: "\n") where line.contains("lint:allow-file") {
            let tail = line.components(separatedBy: "lint:allow-file").last ?? ""
            let tokens = tail.split(separator: " ").map(String.init)
            let named = tokens.prefix { $0.range(of: #"^R\d$"#, options: .regularExpression) != nil }
            if named.isEmpty { return nil }
            rules.formUnion(named)
        }
        return rules
    }

    func testFileAllowanceIsPerRule() {
        XCTAssertNil(Self.fileAllowedRules("// lint:allow-file рисунок"))
        XCTAssertEqual(Self.fileAllowedRules("// lint:allow-file R6 UIKit"), ["R6"])
        XCTAssertEqual(Self.fileAllowedRules("let a = 1"), [])
    }

    /// Файл, правила, которые для него действуют (nil — все).
    private func sourceFiles(root: URL) -> [(relative: String, url: URL, keeps: Set<String>?)] {
        var result: [(String, URL, Set<String>?)] = []
        for path in cleanPaths {
            let url = root.appendingPathComponent(path)
            let files = FileManager.default.enumerator(at: url, includingPropertiesForKeys: nil)?
                .compactMap { $0 as? URL }
                .filter { $0.pathExtension == "swift" } ?? []
            for file in files {
                let relative = String(file.path.dropFirst(root.path.count + 1))
                let matched = exclusions.filter { relative.contains($0.match) }
                let keeps = matched.isEmpty ? nil : matched.reduce(Set(matched[0].keeps)) { $0.intersection($1.keeps) }
                if let keeps, keeps.isEmpty { continue }
                result.append((relative, file, keeps))
            }
        }
        return result.sorted { $0.0 < $1.0 }
    }

    private let root = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent()
        .deletingLastPathComponent()

    /// Все нарушения дерева: файл → короткие имена правил («R9») → строки.
    private func violations() throws -> [String: [String: [Int]]] {
        let files = sourceFiles(root: root)
        try XCTSkipIf(files.isEmpty, "исходники не найдены — тест запущен вне дерева проекта")
        let rules = self.rules

        var found: [String: [String: [Int]]] = [:]
        for (relative, url, keeps) in files {
            let text = try String(contentsOf: url, encoding: .utf8)
            // `lint:allow-file R6 <причина>` снимает только своё правило, голое
            // `lint:allow-file <причина>` — все (рисунок, отладка).
            guard let fileAllowed = Self.fileAllowedRules(text) else { continue }
            let allLines = text.split(separator: "\n", omittingEmptySubsequences: false)
            if !fileAllowed.contains("R10"), keeps?.contains("R10") ?? true {
                for number in Self.tileTintLines(text) where !allLines[number - 1].contains("lint:allow") {
                    found[relative, default: [:]]["R10", default: []].append(number)
                }
            }
            for (index, line) in allLines.enumerated() {
                let code = String(line)
                if code.trimmingCharacters(in: .whitespaces).hasPrefix("//") || code.contains("lint:allow") { continue }
                let whole = NSRange(code.startIndex..., in: code)
                for rule in rules where rule.appliesTo(relative) {
                    let short = String(rule.name.prefix { $0 != " " })
                    if fileAllowed.contains(short) || !(keeps?.contains(short) ?? true) { continue }
                    let hit = rule.regex.matches(in: code, range: whole).contains {
                        rule.isViolation?($0, code) ?? true
                    }
                    if hit { found[relative, default: [:]][short, default: []].append(index + 1) }
                }
            }
        }
        return found
    }

    func testCleanPathsHaveNoViolations() throws {
        var offenders: [String] = []
        for (file, byRule) in try violations().sorted(by: { $0.key < $1.key }) {
            for (rule, lines) in byRule.sorted(by: { $0.key < $1.key }) where pending[rule]?[file] == nil {
                offenders += lines.map { "\(file):\($0): \(rule)" }
            }
        }
        XCTAssertTrue(offenders.isEmpty, "нарушения единого дизайна:\n" + offenders.joined(separator: "\n"))
    }

    /// Файлы `pending`, которых на стенде тестов нет (там только приложение):
    /// их отсутствие — не опечатка.
    private let outsideStand: Set<String> = [
        "RadarMapWidgets/CameraActivityWidget.swift",
        "RadarMapWidgets/RadarCommuteWidget.swift",
        "RadarMapWidgets/RadarStatsWidget.swift",
        "RadarMapWidgets/RadarWeekWidget.swift",
        "RadarMapWidgets/WidgetStyle.swift",
        "RadarWatch/WatchHUDView.swift",
    ]

    /// Этап вычистил файл — строка уходит из `pending`, иначе грязь вернётся
    /// молча; путь с опечаткой — тоже ошибка, а не тихий пропуск.
    func testPendingListIsNotStale() throws {
        let found = try violations()
        var stale: [String] = []
        for (rule, files) in pending {
            for (file, stage) in files where found[file]?[rule] == nil {
                if !FileManager.default.fileExists(atPath: root.appendingPathComponent(file).path) {
                    if !outsideStand.contains(file) { stale.append("\(rule) \(file) — нет такого файла") }
                    continue
                }
                stale.append("\(rule) \(file) (\(stage))")
            }
        }
        XCTAssertTrue(stale.isEmpty, "файлы уже чистые — убрать из DesignLintTests.pending:\n"
                      + stale.sorted().joined(separator: "\n"))
    }
}
