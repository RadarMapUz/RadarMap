//
//  MapPointBar.swift
//  RadarMap
//
//  Долгий тап по карте: «поеду вот сюда» — базовый жест навигатора.
//  Glass-бар с действиями для выбранной точки + быстрые чипы Дом/Работа.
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

/// Бар действий для точки: маршрут / передвижной радар / своя камера.
struct MapPointBar: View {
    var title: String? = nil
    /// nil — геопозиции нет, маршрут строить не из чего.
    let onRoute: (() -> Void)?
    let onRadar: () -> Void
    /// Почему «Радар здесь» сейчас нельзя (TripodAvailability); nil — можно.
    /// Зовётся в body бара, а не экрана: своя точка меняется каждый фикс.
    var radarNote: () -> String? = { nil }
    let onOwnCamera: () -> Void
    let onCancel: () -> Void

    var body: some View {
        let radarNote = radarNote()
        VStack(spacing: 10) {
            HStack {
                Label {
                    if let title { Text(title).lineLimit(1) } else { Text("Точка на карте") }
                } icon: {
                    Image(systemName: "mappin.and.ellipse")
                }
                .font(.dense(15, .semibold))
                .foregroundStyle(Theme.textPrimary)
                Spacer()
                Button(action: onCancel) {
                    Image(systemName: "xmark.circle.fill")
                        .font(.dense(19))
                        .foregroundStyle(Theme.textTertiary)
                        .tapTarget()
                }
                .accessibilityLabel(Text("Закрыть"))
            }
            HStack(spacing: 8) {
                if let onRoute {
                    action("Маршрут сюда", "arrow.triangle.turn.up.right.circle.fill",
                           tint: Theme.accent, action: onRoute)
                }
                // Отметка водителей — янтарный ромб с глифом радара, как на
                // карте (93); подпись — обычным текстом.
                action("Радар здесь", "dot.radiowaves.left.and.right",
                       tint: Theme.textPrimary, chip: CameraType.mobileRadar.tint,
                       glyph: CameraType.mobileRadar.glyphTint, action: onRadar)
                    .disabled(radarNote != nil)
                    .opacity(radarNote == nil ? 1 : 0.55)
                action("Своя камера", "plus.viewfinder",
                       tint: Theme.textPrimary, action: onOwnCamera)
            }
            if let radarNote {
                Text(radarNote)
                    .font(.dense(12))
                    .foregroundStyle(Theme.textSecondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(12)
        .liftedBackground(Theme.surface, in: RoundedRectangle(cornerRadius: Theme.cornerLarge, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: Theme.cornerLarge, style: .continuous).strokeBorder(Theme.edgePanel, lineWidth: 1))
        .transition(.move(edge: .bottom).combined(with: .opacity))
    }

    /// `chip` — заливка кружка под значком (тогда значок — `glyph`), для
    /// цветов, которые нельзя ставить текстом. Без неё значок в цвет `tint`.
    /// Ячейка значка одной высоты в обоих случаях, иначе кнопки ряда разной
    /// высоты.
    private func action(_ title: LocalizedStringKey, _ icon: String, tint: Color,
                        chip: Color? = nil, glyph: Color = .white,
                        action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 4) {
                if let chip {
                    TypeChipGlyph(symbol: icon, camera: CameraGlyph(symbol: icon), fill: chip, glyph: glyph)
                } else {
                    Image(systemName: icon).font(.dense(19, .semibold))
                        .frame(height: TypeChipGlyph.side)
                }
                Text(title)
                    .font(.dense(12, .medium))
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
            }
            .foregroundStyle(tint)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 8)
            .background(Theme.background,
                        in: RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous))
        }
    }
}

/// Пикер типа отметки: что впереди — радар, тренога, пост ДПС или ДТП.
/// Больше типов → живее карта: этим живут Waze и водительские чаты.
struct ReportPickerBar: View {
    /// Засады — первым рядом; перекрытие и ремонт — вторым, когда сервер их
    /// знает (12б.5): дорога — не засада, и в один ряд шесть кружков на SE
    /// сжимали подписи до нечитаемого.
    var roadKinds: [ReportKind] = []
    let onPick: (ReportKind) -> Void
    let onCancel: () -> Void

    var body: some View {
        VStack(spacing: 10) {
            HStack {
                Label("Что впереди?", systemImage: "eye.fill")
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                Spacer()
                Button(action: onCancel) {
                    Image(systemName: "xmark.circle.fill")
                        .font(.dense(19))
                        .foregroundStyle(Theme.textTertiary)
                        .tapTarget()
                }
                .accessibilityLabel(Text("Закрыть"))
            }
            row(ReportKind.offered)
            if !roadKinds.isEmpty { row(roadKinds) }
        }
        .padding(12)
        .liftedBackground(Theme.surface, in: RoundedRectangle(cornerRadius: Theme.cornerLarge, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: Theme.cornerLarge, style: .continuous).strokeBorder(Theme.edgePanel, lineWidth: 1))
        .transition(.move(edge: .bottom).combined(with: .opacity))
    }

    private func row(_ kinds: [ReportKind]) -> some View {
            HStack(spacing: 8) {
                ForEach(kinds) { kind in
                    Button {
                        onPick(kind)
                    } label: {
                        // Цвет типа — заливкой кружка, не краской подписи:
                        // янтарная тренога текстом на светлой панели давала
                        // 1,9:1. Кружок с глифом — тот же язык, что маркер
                        // на карте; подпись — обычный текст.
                        VStack(spacing: 4) {
                            TypeChipGlyph(symbol: kind.symbol, camera: kind.cameraGlyph,
                                          fill: kind.tint, glyph: kind.glyphTint)
                            Text(kind.title)
                                .font(.dense(12, .medium))
                                .lineLimit(1)
                                .minimumScaleFactor(0.7)
                        }
                        .foregroundStyle(Theme.textPrimary)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 8)
                        .background(Theme.background,
                                    in: RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous))
                    }
                    .buttonStyle(PressableStyle())
                }
            }
    }
}

/// Значок типа на кружке цвета типа — как маркер камеры на карте. Цвета типов
/// подобраны как ЗАЛИВКИ (глиф на них ≥ 4,6:1), а не как текст: светлый
/// янтарь радара текстом на светлой панели нечитаем.
private struct TypeChipGlyph: View {
    static let side: CGFloat = 26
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
                .font(.dense(12, .bold))
                .foregroundStyle(glyph)
                .frame(width: Self.side, height: Self.side)
                .background(fill, in: Circle())
        }
    }
}
