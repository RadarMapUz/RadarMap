//
//  DriveFrameProbe.swift
//  RadarMap
//
//  Прямоугольники плашек для строки «КАДР» (DEBUG `-logDriveFrame`, этап А
//  плана 29.11): плашка сама сообщает, где она, в координатах своего окна.
//  В релизе модификаторы ничего не делают.
//

import SwiftUI

extension View {
    /// Корень окна карты машины: от него меряются плашки.
    func driveFrameSpace() -> some View {
        #if DEBUG
        coordinateSpace(.named(DriveFrameProbeSpace.name))
        #else
        self
        #endif
    }

    /// Плашка `name` поверхности `surface` (CarPlaySurface.healthTag).
    func driveFrameProbe(_ name: String, surface: String) -> some View {
        #if DEBUG
        modifier(DriveFrameProbe(name: name, surface: surface))
        #else
        self
        #endif
    }
}

#if DEBUG
private nonisolated enum DriveFrameProbeSpace {
    static let name = "driveFrame"
}

private struct DriveFrameProbe: ViewModifier {
    let name: String
    let surface: String

    func body(content: Content) -> some View {
        if DriveFrameLog.enabled {
            content
                .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(DriveFrameProbeSpace.name)) } action: {
                    DriveFrameLog.panel(name, surface: surface, rect: $0)
                }
                .onDisappear { DriveFrameLog.panel(name, surface: surface, rect: nil) }
        } else {
            content
        }
    }
}
#endif
