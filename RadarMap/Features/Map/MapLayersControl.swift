//
//  MapLayersControl.swift
//  RadarMap
//
//  Слои карты — своя кнопка в колонке и лист снизу (этап 155, вариант А,
//  выбор владельца 07.12).
//
//  С этапа 45 до 155 панель «Карта» открывалась плиткой меню «…» и вставала
//  у его круга: два касания до пробок, и «что на карте» было спрятано за
//  «ещё». У Яндекса, Google и Apple слои — отдельная кнопка вверху справа и
//  лист снизу; здесь так же. Лист открыт только до середины экрана, карта над
//  ним видна и двигается — результат переключения виден сразу.
//
//  Вид карты — переключатель «Плоская / Наклон» сверху, как у Яндекса
//  «Схема / Спутник». «Вождение 3D» — отдельной строкой, а не третьим
//  сегментом: оно действует только в поездке и не зависит от наклона в покое.
//

import SwiftUI

/// Круг «…»: плитки «Ещё» над нижними панелями (этап 45).
struct MapMoreButton: View {
    let isOpen: Bool
    let action: () -> Void

    var body: some View {
        CircleControl(systemName: "ellipsis",
                      tint: isOpen ? Theme.accent : Theme.textPrimary,
                      accessibilityLabel: "Ещё",
                      action: action)
            .accessibilityAddTraits(isOpen ? .isSelected : [])
    }
}

/// Круг «Слои» — первым в колонке, в покое и в поездке.
struct MapLayersButton: View {
    let isOpen: Bool
    let action: () -> Void

    var body: some View {
        CircleControl(systemName: Icon.layers,
                      tint: isOpen ? Theme.accent : Theme.textPrimary,
                      accessibilityLabel: "Слои",
                      action: action)
            .accessibilityAddTraits(isOpen ? .isSelected : [])
    }
}

/// Лист «Слои»: вид карты, слои и кнопки масштаба.
struct MapLayersSheet: View {
    /// Пробки от водителей (TrafficService) — первыми: их смотрят перед выездом.
    @Binding var traffic: Bool
    /// «Места» прячут кафе и банки, заправки и парковки остаются всегда.
    @Binding var places: Bool
    /// Объёмные дома (78 МБ из 347 по стране). «Тротуаров» в листе нет: слой
    /// остался от снятой своей схемы, и движок настройку не читает (аудит 07.12).
    @Binding var houses: Bool
    @Binding var threeD: Bool
    /// Серый асфальт и лента во всю полосу — только пока идёт поездка.
    @Binding var drive3D: Bool
    /// Кнопки «+ / −» в колонке.
    @Binding var zoomButtons: Bool
    /// «Весь маршрут» — пока маршрут есть.
    var onOverview: (() -> Void)? = nil
    /// Пробки выключены на сервере (пульт) — подпись у строки.
    var trafficPaused = false

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                header
                viewPicker
                    .padding(.bottom, 8)
                row("Пробки", Icon.trafficLayer,
                    caption: trafficPaused && traffic ? "временно выключены на сервере" : nil, isOn: $traffic)
                row("Места", Icon.placesLayer, isOn: $places)
                row("Дома", Icon.buildingsLayer, isOn: $houses)
                row("Вождение 3D", "road.lanes", caption: "в поездке: асфальт и полосы объёмом", isOn: $drive3D)
                if let onOverview {
                    Button {
                        dismiss()
                        onOverview()
                    } label: {
                        HStack(spacing: 14) {
                            glyph("point.topleft.down.to.point.bottomright.curvepath", isOn: false)
                            Text("Весь маршрут")
                                .font(.rounded(15, .medium))
                                .foregroundStyle(Theme.textPrimary)
                            Spacer(minLength: 8)
                            Image(systemName: "chevron.right")
                                .font(.rounded(13, .semibold))
                                .foregroundStyle(Theme.textTertiary)
                        }
                        .frame(minHeight: 56)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(PressableStyle(.row))
                }
                Text("Кнопки на карте")
                    .font(.rounded(12, .medium))
                    .foregroundStyle(Theme.textTertiary)
                    .padding(.top, 14)
                    .padding(.bottom, 2)
                    .accessibilityAddTraits(.isHeader)
                row("Масштаб +/−", Icon.zoomButtons, isOn: $zoomButtons)
            }
            .padding(.horizontal, 16)
            .padding(.bottom, 20)
        }
        .scrollBounceBehavior(.basedOnSize)
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .presentationBackground(Theme.surface)
        .presentationBackgroundInteraction(.enabled(upThrough: .medium))
        .presentationCornerRadius(Theme.cornerPanel + 4)
    }

    private var header: some View {
        HStack {
            Text("Слои")
                .font(.rounded(19, .semibold))
                .foregroundStyle(Theme.textPrimary)
                .accessibilityAddTraits(.isHeader)
            Spacer()
            Button { dismiss() } label: {
                Image(systemName: "xmark")
                    .font(.rounded(15, .semibold))
                    .foregroundStyle(Theme.textSecondary)
                    .frame(width: 32, height: 32)
                    .background(Theme.quietFill, in: Circle())
                    .tapTarget()
            }
            .buttonStyle(PressableStyle(.cancel))
            .accessibilityLabel(Text("Закрыть"))
        }
        .padding(.top, 18)
        .padding(.bottom, 10)
    }

    /// «Плоская / Наклон» — одна плашка переезжает между сегментами.
    private var viewPicker: some View {
        HStack(spacing: 4) {
            segment("Плоская", selected: !threeD) { threeD = false }
            segment("Наклон", selected: threeD) { threeD = true }
        }
        .padding(4)
        .background(Theme.quietFill, in: RoundedRectangle(cornerRadius: Theme.cornerMedium, style: .continuous))
    }

    private func segment(_ title: LocalizedStringKey, selected: Bool, action: @escaping () -> Void) -> some View {
        Button {
            withMotion(Motion.standard) { action() }
        } label: {
            Text(title)
                .font(.rounded(15, .semibold))
                .foregroundStyle(selected ? Theme.onAccentFill : Theme.textSecondary)
                .frame(maxWidth: .infinity, minHeight: 40)
                .background {
                    if selected {
                        RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous)
                            .fill(Theme.accentFill)
                    }
                }
                .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle(.choice))
        .accessibilityAddTraits(selected ? [.isButton, .isSelected] : .isButton)
    }

    private func row(_ title: LocalizedStringKey, _ icon: String, caption: LocalizedStringKey? = nil,
                     isOn: Binding<Bool>) -> some View {
        Toggle(isOn: isOn) {
            HStack(spacing: 14) {
                glyph(icon, isOn: isOn.wrappedValue)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.rounded(15, .medium))
                        .foregroundStyle(Theme.textPrimary)
                    if let caption {
                        Text(caption)
                            .font(.rounded(12))
                            .foregroundStyle(Theme.textTertiary)
                    }
                }
            }
        }
        .frame(minHeight: 56)
    }

    /// Значок в скруглённом квадрате: включённый слой — синий, выключенный — серый.
    private func glyph(_ systemName: String, isOn: Bool) -> some View {
        Image(systemName: systemName)
            .font(.rounded(19, .medium))
            .foregroundStyle(isOn ? Theme.accent : Theme.textSecondary)
            .frame(width: 44, height: 44)
            .background(Theme.quietFill, in: RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous))
            .accessibilityHidden(true)
    }
}
