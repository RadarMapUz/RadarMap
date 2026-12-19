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
    /// Снимки карты по теме (false — ночная): каждый снимается раз на лист
    /// и только когда его просит выбранный вид.
    @State private var bases: [Bool: TripMapSnapshot.Base] = [:]
    @State private var tried: Set<Bool> = []
    @State private var image: UIImage?
    @State private var payload: ShareImagePayload?

    var body: some View {
        SheetPage(title: Text("Поделиться"), scrolls: false) {
            VStack(spacing: Theme.Space.edge) {
                preview
                if case .achievement = subject {} else { lookPicker }
                formatPicker
                shareButton
            }
            .padding(.horizontal, Theme.Space.edge)
            .padding(.bottom, Theme.Space.edge)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        }
        .presentationDetents([.large])
        .onAppear {
            if !looks.contains(look), let first = looks.first { look = first }
        }
        // Первый рендер и перерисовка на смену вида или формата — одним путём.
        .task(id: RenderKey(look: look, format: format)) {
            let daylight = look.daylight
            if look.needsTrack, subject.hasTrack, !tried.contains(daylight) {
                image = nil
                tried.insert(daylight)
                bases[daylight] = await TripMapSnapshot.base(tracks: subject.tracks, daylight: daylight)
            }
            image = render()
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
    }

    /// Без трека — только виды, которым карта не нужна.
    private var looks: [ShareLook] {
        subject.hasTrack ? ShareLook.allCases : ShareLook.allCases.filter { !$0.needsTrack }
    }

    /// Видов больше, чем влезает в сегмент, — полоса чипов с прокруткой.
    private var lookPicker: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: Theme.Space.gap) {
                ForEach(looks) { item in
                    let selected = item == look
                    Button {
                        withAnimation(Motion.ok(Motion.quick)) { look = item }
                    } label: {
                        Text(item.title)
                            .font(.ui(15, .semibold))
                            .foregroundStyle(selected ? Theme.onSelected : Theme.textPrimary)
                            .padding(.horizontal, Theme.Space.edge)
                            .padding(.vertical, Theme.Space.gap)
                            .background(selected ? Theme.selectedSurface : Theme.quietFill, in: Capsule())
                            .overlay(Capsule().strokeBorder(selected ? Theme.onSelected.opacity(0.4) : .clear,
                                                            lineWidth: 1))
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(selected ? .isSelected : [])
                }
            }
        }
        .scrollClipDisabled()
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
        bases[look.daylight].map { TripMapSnapshot.compose($0, tracks: tracks, passes: passes, style: style) }
    }

    private var card: AnyView {
        let tracks: [[TrackPoint]]
        let passes: [PassedCamera]
        let numbers: ShareNumbers
        let summaryCard: (UIImage?, ColorScheme) -> AnyView
        var travel: Commute.ShareTime?
        switch subject {
        case .trip(let record):
            tracks = [record.trackPoints]
            passes = record.passed
            numbers = .trip(record)
            travel = Commute.shareTime(tripID: record.id, in: env.commute)
            summaryCard = { AnyView(TripShareCard(record: record, mapImage: $0, format: format, scheme: $1)) }
        case .period(let summary, let title, let periodTracks, let periodPasses):
            tracks = periodTracks
            passes = periodPasses
            numbers = .period(summary, title: title)
            summaryCard = { AnyView(PeriodShareCard(summary: summary, periodTitle: title, mapImage: $0,
                                                    format: format, scheme: $1)) }
        case .achievement(let badge, let lifetime):
            return AnyView(AchievementShareCard(badge: badge, lifetime: lifetime, format: format))
        }
        let routeStyle: TripMapSnapshot.Style = numbers.isTrip ? .trip : .period
        switch look {
        case .summary:
            return summaryCard(map(tracks, passes, routeStyle), .dark)
        case .light:
            return summaryCard(map(tracks, passes, routeStyle), .light)
        case .speed:
            return AnyView(SpeedShareCard(subtitle: numbers.subtitle, mapImage: map(tracks, [], .speed),
                                          split: SpeedBands.split(tracks), distanceMeters: numbers.distance,
                                          movingDuration: numbers.moving, travel: travel, format: format))
        case .race:
            return AnyView(RaceShareCard(numbers: numbers, mapImage: map(tracks, [], .speed),
                                         split: SpeedBands.split(tracks), format: format))
        case .mapPoster:
            guard let image = map(tracks, passes, routeStyle) else { return summaryCard(nil, .dark) }
            return AnyView(MapPosterShareCard(numbers: numbers, mapImage: image, format: format))
        case .receipt:
            return AnyView(ReceiptShareCard(numbers: numbers, format: format))
        case .poster:
            return AnyView(PosterShareCard(subtitle: numbers.subtitle, distanceMeters: numbers.distance,
                                           facts: numbers.facts, verdict: numbers.verdict,
                                           score: numbers.score, format: format))
        }
    }
}
