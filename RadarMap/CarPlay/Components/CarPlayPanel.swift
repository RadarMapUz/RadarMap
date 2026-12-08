//
//  CarPlayPanel.swift
//  RadarMap
//
//  Одна подложка нашего слоя в машине — док, круг скорости, капсулы,
//  плашки состояния, прибор плитки, компас приборки (каркас C1, C15, C16).
//  До 08.12 их было четыре: `background` 0,94 у капсулы, 0,94 у плашки, 0,9
//  у прибора плитки и компаса — и все полупрозрачные, тогда как на телефоне
//  правило — сплошной `Theme.surface` (`mapSurface`). Здесь то же: сплошная
//  заливка, кромка `Theme.edgePanel` и подъём без размытия.
//

import SwiftUI

extension View {
    /// Подложка панели над картой машины.
    func carPanel<S: InsettableShape>(_ shape: S, fill: Color = Theme.surface) -> some View {
        background { CarPlayLift(shape: shape, fill: fill) }
            .overlay(shape.strokeBorder(Theme.edgePanel, lineWidth: 1))
    }
}

/// Подъём панели над картой машины без размытия (аудит 05.11, №4): сдвинутая
/// вниз тёмная копия фигуры и кромка вокруг. `.shadow` у фигуры без
/// `shadowPath` — проход вне экрана на каждом кадре окна машины, а карта под
/// HUD рисуется до 30 раз в секунду. Днём на светлой карте тёмная кромка
/// читалась жёсткой рамкой (ревью 48, F): днём — полупрозрачная светлая
/// кромка и сдвиг не темнее 0,15, ночью — тёмный сдвиг и тёмная кромка.
struct CarPlayLift<S: Shape>: View {
    @Environment(\.colorScheme) private var scheme
    let shape: S
    let fill: Color

    var body: some View {
        let day = scheme == .light
        ZStack {
            shape.fill(Color.black.opacity(day ? 0.12 : 0.32)).offset(y: day ? 2 : 3) // lint:allow подъём без размытия
            shape.stroke(day ? Color.white.opacity(0.55) : Color.black.opacity(0.14), lineWidth: day ? 2 : 3) // lint:allow подъём без размытия
            shape.fill(fill)
        }
    }
}
