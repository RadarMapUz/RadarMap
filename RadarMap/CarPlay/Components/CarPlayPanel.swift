//
//  CarPlayPanel.swift
//  RadarMap
//
//  Одна подложка нашего слоя в машине — док, круг скорости, капсулы,
//  плашки состояния, прибор плитки, компас приборки (каркас C1, C15, C16).
//  До 08.12 их было четыре: `background` 0,94 у капсулы, 0,94 у плашки, 0,9
//  у прибора плитки и компаса — и все полупрозрачные, тогда как на телефоне
//  правило — сплошной `Theme.surface` (`mapSurface`). Здесь то же: сплошная
//  заливка и кромка `Theme.edgeOverMap`, без тени — как на телефоне.
//

import SwiftUI

extension View {
    /// Подложка панели над картой машины — та же, что `mapSurface` на
    /// телефоне: сплошная заливка и кромка `edgeOverMap`, без тени.
    func carPanel<S: InsettableShape>(_ shape: S, fill: Color = Theme.surface) -> some View {
        background(fill, in: shape)
            .overlay(shape.strokeBorder(Theme.edgeOverMap, lineWidth: 1))
    }
}
