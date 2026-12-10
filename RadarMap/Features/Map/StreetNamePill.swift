//
//  StreetNamePill.swift
//  RadarMap
//
//  «По какой улице едем» (29.F, как у Amap): имя ленты под значком «я»
//  (EngineStreetProbe → StreetPill). На карте само имя улицы под машиной
//  закрыто значком и линией маршрута. В машине — плашка, на телефоне в
//  поездке — строка в панели поездки (10.12).
//
//  Сплошная заливка, а не стекло: стекло над движущейся картой размывается
//  заново каждый кадр (аудит 11.10). Имя меняется раз в сотни метров —
//  своя маленькая вью, тело экрана с картой его не читает.
//

import SwiftUI

struct StreetNamePill: View {
    let name: String?
    /// Экран машины: крупнее (смотрят с 70–80 см).
    var large = false

    var body: some View {
        ZStack {
            if let name {
                label(name)
                    .transition(.opacity.combined(with: .scale(scale: 0.96)))
                    .id(name)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(Text("Улица: \(name)"))
            }
        }
        .motionAnimation(Motion.standard, value: name)
        .allowsHitTesting(false)
    }

    @ViewBuilder private func label(_ name: String) -> some View {
        let text = Text(verbatim: name)
            .font(.dense(large ? 19 : 15, .semibold))
            .foregroundStyle(Theme.textPrimary)
            .lineLimit(1)
            .truncationMode(.tail)
        if large {
            text
                .padding(.horizontal, 16).padding(.vertical, 8)
                .mapSurface(Capsule())
        } else {
            text.mapChip()
        }
    }
}

/// Телефон в поездке: имя улицы тонкой строкой в панели поездки (10.12) —
/// плашка над панелью стояла бы на машине. Высота строки держится и без
/// имени: панель не прыгает, а с ней и машина, стоящая прямо над ней.
/// Имя из MapState читается только здесь.
struct TripStreetLine: View {
    let map: MapState

    var body: some View {
        let name = map.streetName
        Text(verbatim: name ?? " ")
            .font(.dense(15, .regular))
            .foregroundStyle(Theme.textSecondary)
            .lineLimit(1)
            .truncationMode(.tail)
            .frame(maxWidth: .infinity, alignment: .leading)
            .opacity(name == nil ? 0 : 1)
            .motionAnimation(Motion.standard, value: name)
            .accessibilityHidden(name == nil)
            .accessibilityLabel(Text("Улица: \(name ?? "")"))
    }
}
