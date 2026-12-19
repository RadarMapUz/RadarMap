//
//  SharePreviewSheet.swift
//  RadarMap
//
//  Предпросмотр карточки перед отправкой.
//
//  Раньше тап по «поделиться» рендерил картинку и сразу открывал системный
//  шит: человек отправлял вслепую, а увидеть, что именно ушло, мог только у
//  собеседника. Здесь он сначала смотрит, потом выбирает формат — лента (4:5)
//  или сторис (9:16), — и только затем делится.
//
//  Вид карточки («Итог», «Скорость», «Без карты») выбирается здесь же. Карта
//  снимается один раз на лист; вид и формат меняют только то, что поверх неё,
//  и рендер идёт по требованию для выбранной пары.
//

import SwiftUI

/// Что рисуем. Карточки собираются здесь, а не передаются готовым `View`:
/// формат меняется по тапу, и пересобрать нужно именно содержимое.
enum ShareSubject {
    case trip(TripRecord)
    case period(PeriodSummary, title: String, tracks: [[TrackPoint]], passes: [PassedCamera])
    case achievement(Achievement, lifetime: LifetimeStats)

    var tracks: [[TrackPoint]] {
        switch self {
        case .trip(let record): return [record.trackPoints]
        case .period(_, _, let tracks, _): return tracks
        case .achievement: return []
        }
    }

    /// Виды есть, только когда есть трек: без него «Итог» и так без карты,
    /// а «Скорости» нечего показать.
    var hasTrack: Bool { tracks.contains { $0.count >= 2 } }
}

/// Обёртка для `.sheet(item:)`: сам ShareSubject не Identifiable и не должен
/// им быть — идентичность здесь у показа, а не у темы.
struct ShareSubjectBox: Identifiable {
    let id = UUID()
    let subject: ShareSubject
}

struct SharePreviewSheet: View {
    let subject: ShareSubject
    @Environment(\.dismiss) private var dismiss
    @Environment(AppEnvironment.self) private var env

    @State private var format: ShareFormat = .feed
    @State private var look: ShareLook = .summary
    @State private var base: TripMapSnapshot.Base?
    @State private var baseLoaded = false
    @State private var image: UIImage?
    @State private var payload: ShareImagePayload?

    var body: some View {
        SheetPage(title: Text("Поделиться"), scrolls: false) {
            VStack(spacing: Theme.Space.edge) {
                preview
                if subject.hasTrack { lookPicker }
                formatPicker
                shareButton
            }
            .padding(.horizontal, Theme.Space.edge)
            .padding(.bottom, Theme.Space.edge)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        }
        .presentationDetents([.large])
        .task {
            if subject.hasTrack { base = await TripMapSnapshot.base(tracks: subject.tracks) }
            baseLoaded = true
        }
        // Первый рендер и перерисовка на смену вида или формата — одним путём.
        .task(id: RenderKey(look: look, format: format, baseLoaded: baseLoaded)) {
            image = baseLoaded ? render() : nil
        }
        .sheet(item: $payload) { item in
            ActivityShareSheet(image: item.image)
                .presentationDetents([.medium, .large])
                .ignoresSafeArea()
        }
    }

    @ViewBuilder private var preview: some View {
        if let image {
            Image(uiImage: image)
                .resizable()
                .aspectRatio(contentMode: .fit)
                .clipShape(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)
                    .stroke(Theme.stroke, lineWidth: 1))
                .frame(maxHeight: .infinity)
                .transition(.opacity)
        } else {
            // Место под картинку держим заранее: без этого экран прыгает,
            // когда рендер заканчивается.
            RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)
                .fill(Theme.surface)
                .overlay(ProgressView().tint(Theme.accent))
                .aspectRatio(format.size.width / format.size.height, contentMode: .fit)
                .frame(maxHeight: .infinity)
        }
    }

    private struct RenderKey: Hashable {
        let look: ShareLook
        let format: ShareFormat
        let baseLoaded: Bool
    }

    private var lookPicker: some View {
        Picker("", selection: $look.animation(Motion.ok(Motion.quick))) {
            ForEach(ShareLook.allCases) { item in
                Text(item.title).tag(item)
            }
        }
        .pickerStyle(.segmented)
        .accessibilityLabel(Text("Вид"))
    }

    /// Формат — системный сегмент (каркас 08.12, окно 25): выбор, а не действие.
    private var formatPicker: some View {
        Picker("", selection: $format.animation(Motion.ok(Motion.quick))) {
            ForEach(ShareFormat.allCases) { item in
                Text(item.title).tag(item)
            }
        }
        .pickerStyle(.segmented)
        .accessibilityLabel(Text("Формат"))
    }

    /// Единственное главное действие экрана — общий жёлтый `PrimaryButton`,
    /// а не самодельная синяя капсула того же цвета, что выбранный формат.
    private var shareButton: some View {
        PrimaryButton(title: "Поделиться", systemImage: "square.and.arrow.up") {
            guard let image else { return }
            payload = ShareImagePayload(image: image)
        }
        .disabled(image == nil)
    }

    /// Отрисовка выбранной карточки. `@MainActor` неявно (весь тип на нём):
    /// ImageRenderer работает только на главном.
    private func render() -> UIImage? {
        let renderer = ImageRenderer(content: card)
        renderer.scale = 2
        renderer.proposedSize = ProposedViewSize(format.size)
        return renderer.uiImage
    }

    private func map(_ tracks: [[TrackPoint]], _ passes: [PassedCamera], _ style: TripMapSnapshot.Style) -> UIImage? {
        base.map { TripMapSnapshot.compose($0, tracks: tracks, passes: passes, style: style) }
    }

    private var card: AnyView {
        switch subject {
        case .trip(let record):
            let subtitle = Formatting.dateAndClock(record.startedAt)
            switch look {
            case .summary:
                return AnyView(TripShareCard(record: record, mapImage: map([record.trackPoints], record.passed, .trip),
                                             format: format))
            case .speed:
                return AnyView(SpeedShareCard(subtitle: subtitle,
                                              mapImage: map([record.trackPoints], [], .speed),
                                              split: SpeedBands.split([record.trackPoints]),
                                              distanceMeters: record.distanceMeters,
                                              movingDuration: record.movingDuration,
                                              travel: Commute.shareTime(tripID: record.id, in: env.commute),
                                              format: format))
            case .poster:
                return AnyView(PosterShareCard(subtitle: subtitle, distanceMeters: record.distanceMeters,
                                               facts: TripShareCard.facts(record), verdict: record.cameraVerdict,
                                               score: record.score.map { Int($0) }, format: format))
            }
        case .period(let summary, let title, let tracks, let passes):
            switch look {
            case .summary:
                return AnyView(PeriodShareCard(summary: summary, periodTitle: title,
                                               mapImage: map(tracks, passes, .period), format: format))
            case .speed:
                return AnyView(SpeedShareCard(subtitle: title, mapImage: map(tracks, [], .speed),
                                              split: SpeedBands.split(tracks),
                                              distanceMeters: summary.distance,
                                              movingDuration: summary.movingDuration, format: format))
            case .poster:
                return AnyView(PosterShareCard(
                    subtitle: title, distanceMeters: summary.distance,
                    facts: ItogiPeriodHero<EmptyView>.factsLine(moving: summary.movingDuration, count: summary.trips),
                    verdict: TripStatsSheet.verdict(summary), score: summary.rating, format: format))
            }
        case .achievement(let badge, let lifetime):
            return AnyView(AchievementShareCard(badge: badge, lifetime: lifetime, format: format))
        }
    }
}
