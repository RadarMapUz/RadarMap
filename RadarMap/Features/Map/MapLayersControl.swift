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
//  Вид карты стоя — сегмент «Плоская / Наклон», как у Яндекса «Схема /
//  Спутник». «Асфальт и полосы объёмом» — отдельной группой «В поездке»: там
//  наклон подбирается по скорости, а переключатель даёт только объём.
//

import SwiftUI

/// Круг «…»: плитки «Ещё» над нижними панелями (этап 45).
struct MapMoreButton: View {
    let isOpen: Bool
    let action: () -> Void

    var body: some View {
        // Открытое меню — крестик на месте «…»: видно, чем его закрыть.
        CircleControl(systemName: isOpen ? "xmark" : "ellipsis",
                      tint: isOpen ? Theme.accent : Theme.textPrimary,
                      accessibilityLabel: isOpen ? "Закрыть меню" : "Ещё",
                      action: action)
            .accessibilityAddTraits(isOpen ? .isSelected : [])
    }
}

/// Лист «Слои» (каркас 14): вид карты стоя, слои, объём в поездке и кнопки
/// масштаба. «Весь маршрут» живёт кругом в колонке навигации, не здесь.
struct MapLayersSheet: View {
    /// Пробки от водителей (TrafficService) — первыми: их смотрят перед выездом.
    @Binding var traffic: Bool
    /// «Кафе и магазины» прячут кафе и банки, заправки и парковки остаются всегда.
    @Binding var places: Bool
    /// Объёмные здания (78 МБ из 347 по стране). «Тротуаров» в листе нет: слой
    /// остался от снятой своей схемы, и движок настройку не читает (аудит 07.12).
    @Binding var houses: Bool
    /// Вид карты стоя: плоская или с наклоном.
    @Binding var threeD: Bool
    /// Серый асфальт и лента во всю полосу — только пока идёт поездка. Наклон
    /// в поездке подбирает DriveCamera по скорости, этот переключатель его не трогает.
    @Binding var drive3D: Bool
    /// Кнопки «+ / −» в колонке.
    @Binding var zoomButtons: Bool
    /// Пробки выключены на сервере (пульт) — подпись у строки.
    var trafficPaused = false

    var body: some View {
        SheetPage(title: Text("Слои")) {
            GroupTitle(title: String(localized: "Карта стоя"))
            VStack(spacing: 0) {
                Picker("Карта стоя", selection: $threeD) {
                    Text("Плоская").tag(false)
                    Text("Наклон").tag(true)
                }
                .pickerStyle(.segmented)
                .controlSize(.large)
                .padding(.horizontal, RowMetrics.horizontal)
                .padding(.vertical, RowMetrics.vertical)
                divider
                toggleRow(String(localized: "Пробки"), Icon.trafficLayer,
                          caption: trafficPaused && traffic ? String(localized: "временно выключены на сервере") : nil,
                          isOn: $traffic)
                divider
                toggleRow(String(localized: "Кафе и магазины"), Icon.placesLayer, isOn: $places)
                divider
                toggleRow(String(localized: "Здания"), Icon.buildingsLayer, isOn: $houses)
            }
            .statCard(padding: 0)

            GroupTitle(title: String(localized: "В поездке"))
            toggleRow(String(localized: "Асфальт и полосы объёмом"), "road.lanes",
                      caption: String(localized: "Наклон в поездке подбирается по скорости сам"),
                      isOn: $drive3D)
                .statCard(padding: 0)

            GroupTitle(title: String(localized: "Кнопки"))
            toggleRow(String(localized: "Масштаб +/−"), Icon.zoomButtons, isOn: $zoomButtons)
                .statCard(padding: 0)
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .presentationBackgroundInteraction(.enabled(upThrough: .medium))
    }

    private var divider: some View {
        Divider().overlay(Theme.stroke)
            .padding(.leading, RowMetrics.dividerLeading)
    }

    /// Строка-переключатель: тело `RowContent` (контрол — заголовок regular).
    private func toggleRow(_ title: String, _ icon: String, caption: String? = nil,
                           isOn: Binding<Bool>) -> some View {
        Toggle(isOn: isOn) {
            // Состояние — у переключателя, тон плитки — карта, не выбор.
            RowContent(symbol: icon, title: title, titleWeight: .regular, caption: caption)
        }
        .padding(.horizontal, RowMetrics.horizontal)
        .padding(.vertical, RowMetrics.vertical)
        .frame(minHeight: Theme.controlSize)
    }
}
