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
    case summary, speed, poster

    var id: String { rawValue }

    var title: String {
        switch self {
        case .summary: return String(localized: "Итог")
        case .speed:   return String(localized: "Скорость")
        case .poster:  return String(localized: "Без карты")
        }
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

    /// Средняя — по времени в движении: стоянки её не занижают.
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

    var body: some View {
        let percents = split.percents
        VStack(alignment: .leading, spacing: Theme.Space.inset) {
            Text("Скорость в пути")
                .textCase(.uppercase)
                .font(.uiFree(13, .bold))
                .tracking(2)
                .foregroundStyle(Theme.textSecondary)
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

private extension View {
    /// Панель карточки: заливка поверхности и тонкая рамка, без тени
    /// (картинка плоская, тень на ней — грязь после сжатия соцсетью).
    func sharePanel() -> some View {
        let shape = RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)
        return background(Theme.surface, in: shape)
            .overlay(shape.strokeBorder(Theme.stroke, lineWidth: 1))
    }
}
