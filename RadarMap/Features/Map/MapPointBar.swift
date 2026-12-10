//
//  MapPointBar.swift
//  RadarMap
//
//  Долгий тап по карте: «поеду вот сюда» — базовый жест навигатора.
//  Сплошной бар с действиями для выбранной точки.
//

import SwiftUI
import CoreLocation

/// Точка, выбранная долгим тапом (Identifiable — для маркера на карте).
struct MapPoint: Identifiable, Equatable {
    let id = UUID()
    let coordinate: CLLocationCoordinate2D
    /// Название из поиска; у точки долгого нажатия его нет.
    var title: String? = nil

    static func == (lhs: MapPoint, rhs: MapPoint) -> Bool { lhs.id == rhs.id }
}

/// Бар действий для точки: маршрут и «Радар!». Вне поездки главное — жёлтая
/// «Маршрут сюда»; в поездке с маршрутом (`onAddStop`) жёлтой нет: «Заехать
/// по пути» и «Новый маршрут». «Своя камера» отсюда ушла — у неё одно место,
/// «Ещё» → «Добавить камеру» (docs/design_language.md, 4.11, дубль 7).
struct MapPointBar: View {
    @Environment(AppEnvironment.self) private var env
    var title: String? = nil
    /// Точка бара: по ней берём ближайший адрес и расстояние от вас; nil — только `title`.
    var coordinate: CLLocationCoordinate2D? = nil
    /// nil — геопозиции нет, маршрут строить не из чего.
    let onRoute: (() -> Void)?
    /// Не nil — в поездке есть маршрут: «Маршрут сюда» заменил бы текущий молча.
    var onAddStop: (() -> Void)? = nil
    let onRadar: () -> Void
    /// Почему «Радар здесь» сейчас нельзя (TripodAvailability); nil — можно.
    /// Зовётся в body бара, а не экрана: своя точка меняется каждый фикс.
    var radarNote: () -> String? = { nil }
    let onCancel: () -> Void

    @State private var address: String?
    @State private var meters: Double?

    var body: some View {
        let radarNote = radarNote()
        VStack(spacing: Theme.Space.inset) {
            HStack(spacing: Theme.Space.gap) {
                VStack(alignment: .leading, spacing: 0) {
                    Text(verbatim: title ?? address ?? String(localized: "Точка на карте"))
                        .font(.dense(15, .semibold))
                        .foregroundStyle(Theme.textPrimary)
                        .fixedSize(horizontal: false, vertical: true)
                    if let meters {
                        Text(verbatim: String(format: String(localized: "%@ от вас"), Formatting.distance(meters)))
                            .font(.dense(15, .regular))
                            .foregroundStyle(Theme.textSecondary)
                    }
                }
                Spacer(minLength: 0)
                CloseButton(action: onCancel)
            }
            .accessibilityElement(children: .combine)
            routeActions
            VStack(spacing: Theme.Space.tight) {
                // «Радар!» — то же имя и значок, что у кнопки поездки (08.12).
                action("Радар!", Icon.reportRadar, action: onRadar)
                    .disabled(radarNote != nil)
                if let radarNote {
                    Text(radarNote)
                        .font(.dense(15))
                        .foregroundStyle(Theme.textSecondary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
        .padding(Theme.Space.inset)
        .typeDensity(.dense)
        .mapSurface(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
        .transition(.move(edge: .bottom).combined(with: .opacity))
        .task(id: coordinate.map { "\($0.latitude),\($0.longitude)" }) { await resolve() }
    }

    @ViewBuilder
    private var routeActions: some View {
        if let onAddStop {
            HStack(spacing: Theme.Space.gap) {
                SecondaryButton(title: "Заехать по пути", touch: .primary, action: onAddStop)
                if let onRoute {
                    SecondaryButton(title: "Новый маршрут", action: onRoute)
                }
            }
        } else if let onRoute {
            PrimaryButton(title: "Маршрут сюда", systemImage: "arrow.triangle.turn.up.right.circle.fill",
                          action: onRoute)
        }
    }

    /// Адрес — из своего индекса, как у булавки выбора места; расстояние — раз, не по фиксам.
    private func resolve() async {
        // Новая точка — прежний адрес и расстояние не её.
        address = nil
        meters = nil
        guard let coordinate else { return }
        if let here = env.location.currentCoordinate {
            meters = GeoMath.fastDistance(here.latitude, here.longitude,
                                          coordinate.latitude, coordinate.longitude)
        }
        guard title == nil else { return }
        let book = await env.roads.addressBook(for: coordinate)
        guard !Task.isCancelled,
              let found = book?.nearest(to: coordinate, within: AppConfig.placePickerAddressMeters)
        else { return }
        let street = StreetName.display(found.street, language: env.settings.appLanguage.mapCode)
        address = found.house.isEmpty ? street : "\(street), \(found.house)"
    }

    /// Плитка 44: значок и слово в одну строку. Отключённая — стилем (каталог, правило 3).
    private func action(_ title: LocalizedStringKey, _ icon: String,
                        action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: Theme.Space.gap) {
                Image(systemName: icon).font(.dense(15, .semibold))
                Text(title)
                    .font(.dense(15, .semibold))
            }
            .foregroundStyle(Theme.textPrimary)
            .frame(maxWidth: .infinity, minHeight: Theme.controlSize)
            // Тихая заливка, как у кнопок дока: на `background` ночью плитка
            // была чёрной дырой, и отключённая выглядела светлее включённой.
            .background(Theme.quietFill,
                        in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
            .contentShape(RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
        }
        .buttonStyle(PressableStyle())
    }
}

/// Пикер типа отметки для точки: касание отправляет сразу, выбора-рамки нет.
/// Плитки — как в вопросе на ходу: значок 30, подпись 15.
struct ReportPickerBar: View {
    /// Засады — первым рядом; перекрытие и ремонт — вторым, когда сервер их
    /// знает (12б.5): дорога — не засада.
    var roadKinds: [ReportKind] = []
    let onPick: (ReportKind) -> Void
    let onCancel: () -> Void

    /// Тренога, Пост ДПС, ДТП — как на ходу, затем остальное из `offered` (радар).
    private static var kinds: [ReportKind] {
        ReportKind.chosenOnTheGo + ReportKind.offered.filter { !ReportKind.chosenOnTheGo.contains($0) }
    }

    var body: some View {
        VStack(spacing: Theme.Space.inset) {
            HStack {
                Label("Что отметить здесь?", systemImage: Icon.reportRadar)
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                Spacer()
                CloseButton(action: onCancel)
            }
            row(Self.kinds)
            if !roadKinds.isEmpty { row(roadKinds) }
        }
        .padding(Theme.Space.inset)
        .mapSurface(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
        .transition(.move(edge: .bottom).combined(with: .opacity))
    }

    private func row(_ kinds: [ReportKind]) -> some View {
        HStack(spacing: Theme.Space.gap) {
            ForEach(kinds) { kind in
                Button {
                    onPick(kind)
                } label: {
                    // Цвет типа — заливкой кружка, не краской подписи:
                    // янтарная тренога текстом на светлой панели давала 1,9:1.
                    VStack(spacing: Theme.Space.tight) {
                        TypeChipGlyph(symbol: kind.symbol, camera: kind.cameraGlyph,
                                      fill: kind.tint, glyph: kind.glyphTint)
                        Text(kind == .radar ? kind.title : ReportWords.title(kind))
                            .font(.dense(15, .semibold))
                            .lineLimit(2)
                            .minimumScaleFactor(0.7)
                            .multilineTextAlignment(.center)
                    }
                    .foregroundStyle(Theme.textPrimary)
                    .frame(maxWidth: .infinity, minHeight: Theme.controlSize)
                    .padding(.vertical, Theme.Space.gap)
                    .background(Theme.quietFill,
                                in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
                    .contentShape(RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
                }
                .buttonStyle(PressableStyle(.primary))
            }
        }
    }
}

/// Значок типа на кружке цвета типа — как маркер камеры на карте. Цвета типов
/// подобраны как ЗАЛИВКИ (глиф на них ≥ 4,6:1), а не как текст: светлый
/// янтарь радара текстом на светлой панели нечитаем.
private struct TypeChipGlyph: View {
    static let side: CGFloat = 30
    let symbol: String
    /// Тип камеры — значок «Монета» (у треноги и радара — ромб), как маркер
    /// на карте; nil — событие дороги со своим символом.
    let camera: CameraGlyph?
    let fill: Color
    let glyph: Color

    var body: some View {
        if let camera {
            CameraCoinView(glyph: camera, fill: fill, ink: glyph, side: Self.side)
        } else {
            Image(systemName: symbol)
                .font(.dense(15, .bold))
                .foregroundStyle(glyph)
                .frame(width: Self.side, height: Self.side)
                .background(fill, in: Circle())
        }
    }
}
