//
//  ShareLookCards.swift
//  RadarMap
//
//  Виды карточки «Поделиться» помимо «Итога»: «Скорость» — трек цветом
//  скорости и доли пути по полосам, «Без карты» — крупный итог без маршрута
//  (не всем хочется показывать, где ездят). Шапка, подвал и форматы — общие
//  (ShareCardShell).
//

import SwiftUI
import UIKit

enum ShareLook: String, CaseIterable, Identifiable {
    case summary, speed, race, mapPoster, receipt, light, poster

    var id: String { rawValue }

    var title: String {
        switch self {
        case .summary:   return String(localized: "Итог")
        case .speed:     return String(localized: "Скорость")
        case .race:      return String(localized: "Трасса")
        case .mapPoster: return String(localized: "Карта")
        case .receipt:   return String(localized: "Чек")
        case .light:     return String(localized: "Светлая")
        case .poster:    return String(localized: "Без карты")
        }
    }

    /// Виды, которым нужен трек. Без него остаются «Без карты» и «Чек».
    var needsTrack: Bool { ![.receipt, .poster].contains(self) }
    /// Светлый вид снимает карту в дневной теме.
    var daylight: Bool { self == .light || self == .receipt }
}

/// Числа карточки одним набором — поездка и период дают одно и то же.
struct ShareNumbers {
    let subtitle: String
    let isTrip: Bool
    let distance: Double
    let moving: TimeInterval
    let trips: Int
    let cameras: Int
    let score: Int?
    let verdict: CameraVerdict?
    let facts: String

    /// Средняя — по времени в движении: стоянки её не занижают.
    var averageKmh: Int? {
        guard moving > 60, distance > 0 else { return nil }
        return Int((distance / moving * 3.6).rounded())
    }

    static func trip(_ record: TripRecord) -> ShareNumbers {
        ShareNumbers(subtitle: Formatting.dateAndClock(record.startedAt), isTrip: true,
                     distance: record.distanceMeters, moving: record.movingDuration, trips: 1,
                     cameras: record.camerasPassed, score: record.score.map { Int($0) },
                     verdict: record.cameraVerdict, facts: TripShareCard.facts(record))
    }

    static func period(_ summary: PeriodSummary, title: String) -> ShareNumbers {
        ShareNumbers(subtitle: title, isTrip: false, distance: summary.distance,
                     moving: summary.movingDuration, trips: summary.trips, cameras: summary.cameras,
                     score: summary.rating, verdict: TripStatsSheet.verdict(summary),
                     facts: ItogiPeriodHero<EmptyView>.factsLine(moving: summary.movingDuration, count: summary.trips))
    }
}

/// «Скорость в пути»: карта, доли пути по полосам скоростей и три числа.
struct SpeedShareCard: View {
    let subtitle: String
    var mapImage: UIImage?
    let split: SpeedBands.Split
    let distanceMeters: Double
    let movingDuration: TimeInterval
    /// Дорога дом↔работа с «обычно»: тогда вместо трёх чисел — время в пути.
    var travel: Commute.ShareTime? = nil
    var format: ShareFormat = .feed

    var body: some View {
        ShareCardShell(subtitle: subtitle, format: format) {
            if let mapImage {
                ShareMapFrame(image: mapImage)
                    .padding(.horizontal, Theme.Space.section)
                    .padding(.top, Theme.Space.edge)
            } else {
                Spacer(minLength: 0)
            }
            VStack(spacing: Theme.Space.inset) {
                SpeedSplitPanel(split: split)
                if let travel {
                    TravelTimePanel(time: travel)
                } else {
                    factsPanel
                }
            }
            .padding(.horizontal, Theme.Space.section)
            .padding(.vertical, Theme.Space.edge)
            if mapImage == nil { Spacer(minLength: 0) }
        }
    }

    private var averageKmh: Int? {
        guard movingDuration > 60, distanceMeters > 0 else { return nil }
        return Int((distanceMeters / movingDuration * 3.6).rounded())
    }

    private var factsPanel: some View {
        HStack(alignment: .top, spacing: 0) {
            fact(Formatting.distance(distanceMeters), Text("Пробег"))
            divider
            fact(Formatting.duration(movingDuration), Text("За рулём"))
            if let averageKmh {
                divider
                fact(String(localized: "\(averageKmh) км/ч"), Text("Средняя"))
            }
        }
        .padding(.vertical, Theme.Space.edge)
        .sharePanel()
    }

    private var divider: some View {
        Rectangle().fill(Theme.stroke).frame(width: 1, height: 44)
    }

    private func fact(_ value: String, _ caption: Text) -> some View {
        VStack(spacing: Theme.Space.tight) {
            Text(verbatim: Formatting.unbreakable(value))
                .font(.numeralFree(24, .bold))
                .foregroundStyle(Theme.textPrimary)
                .lineLimit(1)
                .minimumScaleFactor(0.7)
            caption
                .font(.uiFree(13, .semibold))
                .foregroundStyle(Theme.textSecondary)
        }
        .frame(maxWidth: .infinity)
    }
}

/// Полоса долей и легенда два на два: цвет, диапазон, процент.
struct SpeedSplitPanel: View {
    let split: SpeedBands.Split
    /// Справа в строке заголовка («149 км · 7 ч 41 мин» в «Трассе» на ленте).
    var trailing: String? = nil

    var body: some View {
        let percents = split.percents
        VStack(alignment: .leading, spacing: Theme.Space.inset) {
            HStack(alignment: .firstTextBaseline) {
                Text("Скорость в пути")
                    .textCase(.uppercase)
                    .font(.uiFree(13, .bold))
                    .tracking(2)
                    .foregroundStyle(Theme.textSecondary)
                if let trailing {
                    Spacer(minLength: Theme.Space.gap)
                    Text(verbatim: trailing)
                        .font(.uiFree(15, .bold))
                        .foregroundStyle(Theme.textPrimary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                }
            }
            bar
            Grid(horizontalSpacing: Theme.Space.section, verticalSpacing: Theme.Space.gap) {
                GridRow {
                    legend(.slow, percents)
                    legend(.city, percents)
                }
                GridRow {
                    legend(.fast, percents)
                    legend(.highway, percents)
                }
            }
        }
        .padding(Theme.Space.edge)
        .sharePanel()
    }

    /// Куски шириной по доле пути; пустая полоса не рисуется вовсе.
    private var bar: some View {
        GeometryReader { proxy in
            let bands = SpeedBands.Band.allCases.filter { split.share($0) > 0 }
            let gaps = CGFloat(max(0, bands.count - 1)) * 4
            HStack(spacing: 4) {
                ForEach(bands, id: \.self) { band in
                    Capsule()
                        .fill(Color(uiColor: TripMapSnapshot.speedColor(band)))
                        .frame(width: max(6, (proxy.size.width - gaps) * split.share(band)))
                }
            }
        }
        .frame(height: 8)
    }

    private func legend(_ band: SpeedBands.Band, _ percents: [SpeedBands.Band: Int]) -> some View {
        HStack(spacing: Theme.Space.gap) {
            Circle()
                .fill(Color(uiColor: TripMapSnapshot.speedColor(band)))
                .frame(width: 10, height: 10)
            label(band)
                .font(.uiFree(15, .semibold))
                .foregroundStyle(Theme.textPrimary)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
            Spacer(minLength: Theme.Space.tight)
            Text(verbatim: "\(percents[band] ?? 0)\u{00A0}%")
                .font(.numeralFree(17, .bold))
                .foregroundStyle(Theme.textPrimary)
        }
    }

    private func label(_ band: SpeedBands.Band) -> Text {
        let range = SpeedBands.range(band)
        switch (range.low, range.high) {
        case (nil, let high?): return Text("до \(high) км/ч")
        case (let low?, nil):  return Text("от \(low) км/ч")
        case (let low?, let high?): return Text("\(low)–\(high) км/ч")
        default: return Text(verbatim: "")
        }
    }
}

/// «Время в пути»: обычно — разница — эта поездка.
struct TravelTimePanel: View {
    let time: Commute.ShareTime

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.inset) {
            Text("Время в пути")
                .textCase(.uppercase)
                .font(.uiFree(13, .bold))
                .tracking(2)
                .foregroundStyle(Theme.textSecondary)
            HStack(alignment: .center, spacing: Theme.Space.gap) {
                value(time.usual, Text("Обычно"), alignment: .leading)
                Spacer(minLength: 0)
                chip
                Spacer(minLength: 0)
                value(time.actual, Text("Эта поездка"), alignment: .trailing)
            }
        }
        .padding(Theme.Space.edge)
        .sharePanel()
    }

    private func value(_ seconds: TimeInterval, _ caption: Text, alignment: HorizontalAlignment) -> some View {
        VStack(alignment: alignment, spacing: Theme.Space.tight) {
            Text(verbatim: Formatting.unbreakable(Formatting.duration(seconds)))
                .font(.numeralFree(28, .bold))
                .foregroundStyle(Theme.textPrimary)
                .lineLimit(1)
                .minimumScaleFactor(0.7)
            caption
                .font(.uiFree(13, .semibold))
                .foregroundStyle(Theme.textSecondary)
        }
    }

    /// Плашка разницы: быстрее — зелёная со стрелкой вниз, дольше — янтарная.
    @ViewBuilder private var chip: some View {
        let minutes = abs(time.delta)
        let tint = time.delta < 0 ? Theme.success : time.delta > 0 ? Theme.warning : Theme.textSecondary
        HStack(spacing: Theme.Space.tight) {
            if time.delta != 0 {
                Image(systemName: time.delta < 0 ? "arrow.down" : "arrow.up")
            }
            if time.delta < 0 {
                Text("на \(minutes) мин быстрее")
            } else if time.delta > 0 {
                Text("на \(minutes) мин дольше")
            } else {
                Text("как обычно")
            }
        }
        .font(.uiFree(15, .bold))
        .foregroundStyle(tint)
        .lineLimit(1)
        .minimumScaleFactor(0.8)
        .padding(.horizontal, Theme.Space.inset)
        .padding(.vertical, Theme.Space.gap)
        .background(tint.opacity(0.14), in: Capsule())
        .overlay(Capsule().strokeBorder(tint.opacity(0.5), lineWidth: 1))
    }
}

/// «Без карты»: балл, километры крупно, факты и вердикт — по центру.
struct PosterShareCard: View {
    let subtitle: String
    let distanceMeters: Double
    let facts: String
    let verdict: CameraVerdict?
    let score: Int?
    var format: ShareFormat = .feed

    var body: some View {
        let parts = ItogiPeriodHero<EmptyView>.split(Formatting.distance(distanceMeters))
        ShareCardShell(subtitle: subtitle, format: format) {
            Spacer(minLength: 0)
            VStack(spacing: Theme.Space.edge) {
                if let score {
                    VStack(spacing: Theme.Space.gap) {
                        RatingRing(rating: score, animated: false)
                            .frame(width: 132, height: 132)
                        Text(DrivingScore.level(for: score))
                            .font(.uiFree(15, .semibold))
                            .foregroundStyle(Theme.score(score))
                    }
                    .padding(.bottom, Theme.Space.gap)
                }
                VStack(spacing: Theme.Space.tight) {
                    Text("Пробег")
                        .font(.uiFree(15, .semibold))
                        .foregroundStyle(Theme.textSecondary)
                    HStack(alignment: .firstTextBaseline, spacing: Theme.Space.gap) {
                        Text(verbatim: parts.number)
                            .font(.numeralFree(96, .bold))
                            .foregroundStyle(Theme.textPrimary)
                            .lineLimit(1)
                            .minimumScaleFactor(0.6)
                        Text(verbatim: parts.unit)
                            .font(.uiFree(24, .semibold))
                            .foregroundStyle(Theme.textSecondary)
                    }
                    Text(facts)
                        .font(.uiFree(17))
                        .foregroundStyle(Theme.textSecondary)
                        .multilineTextAlignment(.center)
                }
                if let verdict {
                    Label {
                        Text(verdict.title)
                            .foregroundStyle(Theme.textPrimary)
                    } icon: {
                        Image(systemName: verdict.symbol)
                            .foregroundStyle(verdict.isClean ? Theme.success : Theme.danger)
                    }
                    .font(.uiFree(19, .semibold))
                    .lineLimit(2)
                    .multilineTextAlignment(.center)
                }
            }
            .padding(.horizontal, Theme.Space.section)
            Spacer(minLength: 0)
        }
    }
}

/// «Трасса»: своя крупная шапка, карта во всю ширину, доли скоростей и два
/// больших числа.
struct RaceShareCard: View {
    let numbers: ShareNumbers
    var mapImage: UIImage?
    let split: SpeedBands.Split
    var format: ShareFormat = .feed

    var body: some View {
        ShareCardShell(subtitle: numbers.subtitle, format: format, showsHeader: false) {
            VStack(spacing: Theme.Space.tight) {
                HStack(spacing: 0) {
                    Text(verbatim: "RADAR").foregroundStyle(Theme.textPrimary)
                    Text(verbatim: "MAP").foregroundStyle(Theme.accent)
                }
                .font(.system(size: 40, weight: .black).italic())
                HStack(spacing: Theme.Space.gap) {
                    Group {
                        if numbers.isTrip { Text("Поездка") } else { Text("За рулём") }
                    }
                    .foregroundStyle(Theme.textPrimary)
                    Text(verbatim: "·")
                    Text(numbers.subtitle)
                }
                .textCase(.uppercase)
                .font(.uiFree(13, .bold))
                .tracking(3)
                .foregroundStyle(Theme.textSecondary)
                .lineLimit(1)
                .minimumScaleFactor(0.7)
            }
            .padding(.top, Theme.Space.section)
            .padding(.horizontal, Theme.Space.section)
            if let mapImage {
                ShareMapFrame(image: mapImage, bleed: true)
                    .padding(.top, Theme.Space.edge)
            } else {
                Spacer(minLength: 0)
            }
            VStack(spacing: Theme.Space.inset) {
                // На ленте числа уходят в строку заголовка панели: вторая
                // панель оставляла карте полосу в 150 pt.
                SpeedSplitPanel(split: split, trailing: format == .feed ? compactTotals : nil)
                if format == .story {
                    HStack(spacing: 0) {
                        big(Formatting.distance(numbers.distance), Text("Пробег"))
                        Rectangle().fill(Theme.stroke).frame(width: 1, height: 52)
                        big(Formatting.duration(numbers.moving), Text("За рулём"))
                    }
                    .padding(.vertical, Theme.Space.edge)
                    .sharePanel()
                }
            }
            .padding(.horizontal, Theme.Space.section)
            .padding(.vertical, Theme.Space.edge)
        }
    }

    private var compactTotals: String {
        Formatting.unbreakable(Formatting.distance(numbers.distance)) + " · "
            + Formatting.unbreakable(Formatting.duration(numbers.moving))
    }

    private func big(_ value: String, _ caption: Text) -> some View {
        VStack(spacing: Theme.Space.tight) {
            Text(verbatim: Formatting.unbreakable(value))
                .font(.numeralFree(34, .bold))
                .foregroundStyle(Theme.textPrimary)
                .lineLimit(1)
                .minimumScaleFactor(0.6)
            caption
                .textCase(.uppercase)
                .font(.uiFree(12, .bold))
                .tracking(2)
                .foregroundStyle(Theme.textSecondary)
        }
        .frame(maxWidth: .infinity)
    }
}

/// «Карта»: карта во всю ширину между шапкой и подвалом, километры —
/// плашкой поверх неё.
struct MapPosterShareCard: View {
    let numbers: ShareNumbers
    let mapImage: UIImage
    var format: ShareFormat = .feed

    var body: some View {
        let parts = ItogiPeriodHero<EmptyView>.split(Formatting.distance(numbers.distance))
        ShareCardShell(subtitle: numbers.subtitle, format: format) {
            ShareMapFrame(image: mapImage, bleed: true)
                .overlay(alignment: .bottomLeading) {
                    // Ниже полосы трека (`ShareMapFrame.trackAspect`): плашка не прячет
                    // маршрут; на ленте места меньше — одна строка во всю ширину.
                    Group {
                        if format == .feed {
                            HStack(alignment: .center, spacing: Theme.Space.edge) {
                                distance(parts)
                                VStack(alignment: .leading, spacing: Theme.Space.tight) { details }
                                Spacer(minLength: 0)
                            }
                        } else {
                            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                                distance(parts)
                                details
                            }
                            .frame(maxWidth: 330, alignment: .leading)
                        }
                    }
                    .padding(.horizontal, Theme.Space.edge)
                    .padding(.vertical, Theme.Space.inset)
                    .sharePanel()
                    .padding(Theme.Space.edge)
                    .padding(.bottom, format == .feed ? Theme.Space.edge : 0)
                }
                .padding(.top, Theme.Space.edge)
        }
    }

    private func distance(_ parts: (number: String, unit: String)) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: Theme.Space.tight) {
            Text(verbatim: parts.number)
                .font(.numeralFree(48, .bold))
                .foregroundStyle(Theme.textPrimary)
            Text(verbatim: parts.unit)
                .font(.uiFree(19, .semibold))
                .foregroundStyle(Theme.textSecondary)
        }
        .fixedSize()
    }

    @ViewBuilder private var details: some View {
        Text(numbers.facts)
            .font(.uiFree(15, .semibold))
            .foregroundStyle(Theme.textSecondary)
            .lineLimit(2)
        if let score = numbers.score {
            Text(verbatim: "\(score) · \(DrivingScore.level(for: score))")
                .font(.uiFree(15, .bold))
                .foregroundStyle(Theme.score(score))
                .lineLimit(1)
        }
    }
}

/// «Чек»: итог кассовым чеком — моноширинные строки с точками-выносками.
struct ReceiptShareCard: View {
    let numbers: ShareNumbers
    var format: ShareFormat = .feed

    var body: some View {
        ShareCardShell(subtitle: numbers.subtitle, format: format, scheme: .light) {
            Spacer(minLength: 0)
            VStack(spacing: Theme.Space.inset) {
                VStack(spacing: Theme.Space.tight) {
                    Group {
                        if numbers.isTrip { Text("Чек поездки") } else { Text("Чек за рулём") }
                    }
                    .textCase(.uppercase)
                    .font(mono(19, .bold))
                    .tracking(3)
                    Text(numbers.subtitle)
                        .font(mono(13))
                        .foregroundStyle(Theme.textSecondary)
                }
                cut
                row(Text("Пробег"), Formatting.distance(numbers.distance))
                row(Text("За рулём"), Formatting.duration(numbers.moving))
                if !numbers.isTrip {
                    row(Text("Поездок"), "\(numbers.trips)")
                }
                if let average = numbers.averageKmh {
                    row(Text("Средняя"), String(localized: "\(average) км/ч"))
                }
                row(Text("Камер на пути"), "\(numbers.cameras)")
                cut
                if let score = numbers.score {
                    HStack(alignment: .firstTextBaseline) {
                        Text("Балл")
                            .textCase(.uppercase)
                        Spacer()
                        Text(verbatim: "\(score) / 100")
                    }
                    .font(mono(24, .bold))
                    Text(DrivingScore.level(for: score))
                        .font(mono(15, .bold))
                        .foregroundStyle(Theme.score(score))
                        .frame(maxWidth: .infinity, alignment: .trailing)
                }
                if let verdict = numbers.verdict {
                    cut
                    Text(verdict.title)
                        .font(mono(15, .semibold))
                        .foregroundStyle(verdict.isClean ? Theme.success : Theme.danger)
                        .multilineTextAlignment(.center)
                }
            }
            .foregroundStyle(Theme.textPrimary)
            .padding(Theme.Space.section)
            .background(Theme.surface, in: RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous)
                .strokeBorder(Theme.stroke, lineWidth: 1))
            .padding(.horizontal, Theme.Space.section * 2)
            Spacer(minLength: 0)
        }
    }

    private func mono(_ size: CGFloat, _ weight: Font.Weight = .regular) -> Font {
        .system(size: size, weight: weight, design: .monospaced)
    }

    private var cut: some View {
        Line()
            .stroke(Theme.textTertiary, style: StrokeStyle(lineWidth: 1, dash: [6, 5]))
            .frame(height: 1)
    }

    private func row(_ label: Text, _ value: String) -> some View {
        HStack(alignment: .lastTextBaseline, spacing: Theme.Space.gap) {
            label.lineLimit(1)
            Line()
                .stroke(Theme.textTertiary, style: StrokeStyle(lineWidth: 1.5, lineCap: .round, dash: [0.1, 5]))
                .frame(height: 1.5)
                .offset(y: -4)
            Text(verbatim: Formatting.unbreakable(value)).bold()
        }
        .font(mono(17))
    }

    private struct Line: Shape {
        func path(in rect: CGRect) -> Path {
            Path { path in
                path.move(to: CGPoint(x: rect.minX, y: rect.midY))
                path.addLine(to: CGPoint(x: rect.maxX, y: rect.midY))
            }
        }
    }
}

private extension View {
    /// Панель карточки: заливка поверхности и тонкая рамка, без тени
    /// (картинка плоская, тень на ней — грязь после сжатия соцсетью).
    func sharePanel() -> some View {
        let shape = RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)
        return background(Theme.surface, in: shape)
            .overlay(shape.strokeBorder(Theme.stroke, lineWidth: 1))
    }
}
