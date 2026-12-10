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
//  Рендер идёт по требованию и только для выбранного формата: две картинки
//  «на всякий случай» — это две лишние отрисовки карты в память ради кадра,
//  который, возможно, не понадобится.
//

import SwiftUI

/// Что рисуем. Карточки собираются здесь, а не передаются готовым `View`:
/// формат меняется по тапу, и пересобрать нужно именно содержимое.
enum ShareSubject {
    case trip(TripRecord, map: UIImage?)
    case period(PeriodSummary, title: String, map: UIImage?)
    case achievement(Achievement, lifetime: LifetimeStats)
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

    @State private var format: ShareFormat = .feed
    @State private var image: UIImage?
    @State private var payload: ShareImagePayload?

    var body: some View {
        NavigationStack {
            VStack(spacing: Theme.Space.edge) {
                preview
                formatPicker
                shareButton
            }
            .padding(Theme.Space.edge)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            .background(Theme.background)
            .navigationTitle("Поделиться")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                // «Готово» — справа, как во всех остальных листах приложения.
                ToolbarItem(placement: .confirmationAction) {
                    Button("Готово") { dismiss() }
                }
            }
        }
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
        // Первый рендер и перерисовка на смену формата — одним путём.
        .task(id: format) { image = await render() }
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
    /// ImageRenderer работает только на главном, поэтому «вне main» здесь
    /// не бывает — зато рендерим ровно один формат и ровно по требованию.
    private func render() async -> UIImage? {
        let renderer: ImageRenderer<AnyView>
        switch subject {
        case .trip(let record, let map):
            renderer = ImageRenderer(content: AnyView(
                TripShareCard(record: record, mapImage: map, format: format)))
        case .period(let summary, let title, let map):
            renderer = ImageRenderer(content: AnyView(
                PeriodShareCard(summary: summary, periodTitle: title,
                                mapImage: map, format: format)))
        case .achievement(let badge, let lifetime):
            renderer = ImageRenderer(content: AnyView(
                AchievementShareCard(badge: badge, lifetime: lifetime, format: format)))
        }
        renderer.scale = 2
        renderer.proposedSize = ProposedViewSize(format.size)
        return renderer.uiImage
    }
}
