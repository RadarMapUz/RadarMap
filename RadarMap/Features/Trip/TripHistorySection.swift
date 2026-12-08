//
//  TripHistorySection.swift
//  RadarMap
//
//  Строка поездки — одна на главный лист «Итогов», страницу «Поездки» и
//  поездки за всё время — и её правила (самая дорогая камера, цвет балла).
//  Тап по строке открывает деталь поездки.
//

import SwiftUI

/// Правила строки поездки — самая дорогая камера, место ждущего штрафа и
/// цвет балла; ими пользуются строка списка, карточка «поделиться» и тесты.
enum TripHistorySection {
    /// Самая дорогая камера поездки — короткий ответ на «почему не 100».
    /// Считается по проездам (их единицы), трек не разбирается: строка списка
    /// не имеет права стоить дороже, чем она читается.
    /// `edge` — проезд «на грани» (PassVerdict): строка жёлтая, не красная.
    static func worstPenalty(_ record: TripRecord) -> (points: Int, place: String, edge: Bool)? {
        var worst: (points: Double, place: String, edge: Bool)?
        for pass in record.passed {
            guard let limit = pass.limitKmh else { continue }
            let points = DrivingScore.penaltyPoints(overKmh: pass.speedKmh - Double(limit))
            guard points > 0, points > (worst?.points ?? 0) else { continue }
            worst = (points, pass.location.isEmpty ? pass.kind.displayName : pass.location,
                     pass.verdict == .edge)
        }
        return worst.map { (Int($0.points.rounded()), $0.place, $0.edge) }
    }

    /// Место самого дорогого ЖДУЩЕГО штрафа — пара к сумме риска. Лидер по
    /// баллам (`worstPenalty`) мог быть с отменённым штрафом или с
    /// предположенным лимитом, а в сумму риска такие проезды не входят.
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


/// Строка поездки — одна на список периода и «Архив поездок» (38C): архив
/// показывал свою строку, без превью трека, камер и «почему не 100», и одна
/// и та же поездка выглядела в двух списках по-разному. Заголовок задаёт
/// список: в дне — время, в архиве (по месяцам) — дата и время.
struct TripListRow: View {
    let record: TripRecord
    let title: String
    /// «→ Дом» / «→ Работа» — куда приехали (архив).
    var finish: TripArchive.Finish? = nil

    var body: some View {
        HStack(spacing: 12) {
            trackThumbnail
            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 6) {
                    Text(title)
                        .font(.rounded(15, .semibold))
                        .foregroundStyle(Theme.textPrimary)
                    // Куда приехали — значком места, не стрелкой-символом:
                    // строку узнают по цели, а не по времени старта.
                    if let finish {
                        Label {
                            // Две строки каталога, не тернарник литералов (правило 7).
                            Text(finish == .home ? String(localized: "Дом") : String(localized: "Работа"))
                        } icon: {
                            SymbolIcon(finish == .home ? "house.fill" : "briefcase.fill", size: 11)
                        }
                        .labelStyle(.titleAndIcon)
                        .font(.rounded(12, .semibold))
                        .foregroundStyle(Theme.textSecondary)
                    }
                }
                Text(factsLine)
                    .font(.rounded(12))
                    .foregroundStyle(Theme.textSecondary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.85)
                // «Почему не 100» — прямо в строке: самая дорогая камера
                // поездки, словами «к баллу» — голое «−25» читалось чем
                // угодно, а «баллов» путалось с рейтингом недели.
                if let worst = TripHistorySection.worstPenalty(record) {
                    Text(String(format: String(localized: "%1$@ к баллу · %2$@"),
                                Formatting.points(worst.points), worst.place))
                        .font(.rounded(12, .medium))
                        .foregroundStyle(worst.edge ? PassVerdict.edge.tint : PassVerdict.over.tint)
                        .lineLimit(2)
                }
                // Склеенная поездка: сразу видно, что внутри был заезд по пути.
                if let stops = record.stops, !stops.isEmpty {
                    Label(String(format: String(localized: "Остановок в пути: %lld"), stops.count),
                          systemImage: "pause.circle.fill")
                        .font(.rounded(12, .medium))
                        .foregroundStyle(Theme.textTertiary)
                }
            }
            Spacer(minLength: 8)
            // «балл 55» — балл поездки, не рейтинг (аудит, п. 4); цвет по зоне.
            if let score = record.score {
                VStack(spacing: 0) {
                    Text("\(Int(score))")
                        .font(.rounded(15, .heavy).monospacedDigit())
                        .foregroundStyle(TripHistorySection.scoreColor(Int(score)))
                    Text("балл")
                        .font(.rounded(12))
                        .foregroundStyle(Theme.textTertiary)
                }
                .frame(minWidth: 40)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(Text(String(format: String(localized: "Балл поездки: %lld"), Int(score))))
            }
            trailingIcon
        }
        .padding(.horizontal, 14).padding(.vertical, 12)
        .contentShape(Rectangle())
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

    private var trailingIcon: some View {
        Image(systemName: "chevron.right")
            .font(.rounded(12, .semibold))
            .foregroundStyle(Theme.textTertiary)
            .frame(width: 20)
    }

    /// Мини-силуэт трека — поездку узнаёшь с одного взгляда.
    private var trackThumbnail: some View {
        Group {
            // hasTrack существует ровно для этого: trackPoints разбирает
            // плоский массив заново, и без него строка списка делала это
            // дважды — на проверку и на отрисовку.
            if record.hasTrack {
                TrackCanvas(points: TrackCanvas.thinned(record.trackPoints,
                                                        to: AppConfig.trackThumbnailPoints),
                            lineWidth: 2, endpointSize: 7)
            } else {
                Image(systemName: "car.side")
                    .font(.rounded(15))
                    .foregroundStyle(Theme.textTertiary)
            }
        }
        .frame(width: 44, height: 44)
        .background(Theme.background.opacity(0.6),
                    in: RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous))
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
        Divider().overlay(Theme.stroke).padding(.leading, 70)
        TripListRow(record: record,
                    title: Formatting.dateAndClock(record.startedAt, .dateTime.day().month(.abbreviated)),
                    finish: .work)
    }
    .statCard(padding: 0, radius: Theme.cornerMedium)
    .padding(20)
    .frame(width: 375)
    .background(Theme.background)
}
#endif
