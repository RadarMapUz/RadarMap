//
//  StreetNamePill.swift
//  RadarMap
//
//  «По какой улице едем» (29.F, как у Amap): имя ленты под значком «я»
//  (EngineStreetProbe → StreetPill). Правило одно на телефоне и в машине
//  (docs/design_language.md, 4.2, 4.3 и дубль 21): с маршрутом улицу
//  называет инструкция манёвра, отдельно её нет; без маршрута — строка 19.
//  На телефоне строка живёт в панели поездки (TripLiveBar), в машине и на
//  плитке — эта панель r20 в левом углу низа, не капсула.
//
//  Сплошная заливка, а не стекло: стекло над движущейся картой размывается
//  заново каждый кадр (аудит 11.10). Имя меняется раз в сотни метров —
//  своя маленькая вью, тело экрана с картой его не читает.
//

import SwiftUI

struct StreetNamePill: View {
    let name: String?
    /// Экран машины: строка 19 (смотрят с 70–80 см); плитка — 15.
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

    private func label(_ name: String) -> some View {
        Text(verbatim: name)
            .font(.dense(large ? 19 : 15, .semibold))
            .foregroundStyle(Theme.textPrimary)
            // Одна строка: резерв кадра машины (carPlayStreetRowPoints) и
            // раскладка низа плитки считают ровно её.
            .lineLimit(1)
            .padding(.horizontal, large ? Theme.Space.edge : Theme.Space.inset)
            .padding(.vertical, Theme.Space.gap)
            .carPanel(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
    }
}
