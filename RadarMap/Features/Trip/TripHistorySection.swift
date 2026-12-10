//
//  TripHistorySection.swift
//  RadarMap
//
//  Строка поездки — одна на главный лист «Итогов», страницу «Поездки» и
//  поездки за всё время — и её правила (место ждущего штрафа, цвет балла).
//  Тап по строке открывает деталь поездки.
//

import SwiftUI

/// Правила строки поездки — место ждущего штрафа и цвет балла; ими
/// пользуются строка списка, карточка «поделиться» и тесты.
enum TripHistorySection {
    /// Место самого дорогого ЖДУЩЕГО штрафа — пара к сумме риска: проезды с
    /// отменённым штрафом или предположенным лимитом в неё не входят.
    static func worstRiskPlace(_ record: TripRecord) -> String? {
        var best: (fine: Double, place: String)?
        for pass in record.passed where pass.limitIsCertain && pass.countsTowardFines {
            guard let limit = pass.limitKmh else { continue }
            let fine = FineSchedule.fine(overKmh: pass.speedKmh - Double(limit))
            guard fine > 0, fine > (best?.fine ?? 0) else { continue }
            best = (fine, pass.location.isEmpty ? pass.kind.displayName : pass.location)
        }
        return best?.place
    }

    static func scoreColor(_ score: Int) -> Color { Theme.score(score) }
}


/// Строка поездки — одна на список периода, страницу «Поездки» и архив, на
/// метриках `ListRow` (поля 16×12, заголовок 15, подпись одной строкой, факт
/// справа). Заголовок задаёт список: в дне — время, в архиве — дата и время.
/// Балл поездки — число цветом ступени, как рейтинг в «Итогах».
struct TripListRow: View {
    let record: TripRecord
    let title: String
    /// «Дом» / «Работа» — куда приехали (архив).
    var finish: TripArchive.Finish? = nil

    var body: some View {
        RowContent(title: fullTitle, caption: factsLine,
                   value: record.score.map { "\(Int($0))" },
                   valueTint: record.score.map { TripHistorySection.scoreColor(Int($0)) },
                   chevron: true)
            .padding(.horizontal, RowMetrics.horizontal)
            .padding(.vertical, RowMetrics.vertical)
            .frame(minHeight: Theme.controlSize)
            .contentShape(Rectangle())
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text(accessibilityText))
    }

    private var fullTitle: String {
        guard let finish else { return title }
        // Две строки каталога, не тернарник литералов (правило 7).
        return title + " · " + (finish == .home ? String(localized: "Дом") : String(localized: "Работа"))
    }

    /// «12,4 км · 29 мин за рулём» — одна длительность во всех «Итогах»
    /// (movingDuration); у старой поездки — «без трека».
    private var factsLine: String {
        var parts = [Formatting.distance(record.distanceMeters),
                     Formatting.unbreakable(Formatting.duration(record.movingDuration)) + " "
                        + String(localized: "за рулём")]
        if !record.hasTrack { parts.append(String(localized: "без трека")) }
        return parts.joined(separator: " · ")
    }

    private var accessibilityText: String {
        var text = fullTitle + ", " + factsLine
        if let score = record.score {
            text += ", " + String(format: String(localized: "Балл поездки: %lld"), Int(score))
        }
        return text
    }
}

#if DEBUG
#Preview("Строка поездки · список и архив · SE") {
    let start = Date().addingTimeInterval(-86_400)
    let pass = PassedCamera(id: UUID(), cameraID: 1, typeRaw: "Стационар радар",
                            location: "Юнусабад", speedKmh: 88, date: start.addingTimeInterval(600),
                            lat: 41.31, lon: 69.28, limitKmh: 60)
    let record = TripRecord(id: start.timeIntervalSince1970, startedAt: start,
                            endedAt: start.addingTimeInterval(1_080), distanceMeters: 12_400,
                            maxSpeedKmh: 88, passed: [pass], score: 55)
    return VStack(spacing: 0) {
        TripListRow(record: record, title: Formatting.clock(record.startedAt))
        Divider().overlay(Theme.stroke).padding(.leading, RowMetrics.horizontal)
        TripListRow(record: record,
                    title: Formatting.dateAndClock(record.startedAt, .dateTime.day().month(.abbreviated)),
                    finish: .work)
    }
    .statCard(padding: 0)
    .padding(Theme.Space.edge)
    .frame(width: 375)
    .background(Theme.background)
}
#endif
