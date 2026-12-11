//
//  CameraIconSheet.swift
//  RadarMap
//
//  DEBUG-лист значков камер (29.C, `-dumpCameraIcons <папка>`): все типы в
//  обликах карты (CameraMarkerLook.rasters — те же растры, что в движке) и
//  в размерах экранов (CameraIcon: спокойный и тревога).
//  Проверка глазами одного источника.
//
// lint:allow-file DEBUG-лист значков на белой и картовой подложке

#if DEBUG
import SwiftUI

struct CameraIconSheet: View {
    /// Глифы карты (90): все камеры — один, тренога и передвижной — свои.
    private let kinds: [CameraType] = [.stationaryCamera, .tripod, .mobileRadar, .dpsPost, .accident, .other("")]
    private let day = Theme.Scene.mapDay
    private let night = Theme.Scene.mapNight

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            ForEach(Array(kinds.enumerated()), id: \.offset) { _, kind in
                HStack(spacing: 0) {
                    Text(verbatim: kind.glyph == .camera ? "Камера (все типы)" : kind.displayName)
                        .font(.dense(12, .semibold))
                        .frame(width: 210, alignment: .leading).padding(.leading, 12)
                    ForEach(CameraMarkerLook.rasters(kind.glyph), id: \.suffix) { look in
                        cell(look.suffix.hasSuffix("-n") ? night : day) {
                            Image(uiImage: CameraIconArt.marker(kind.glyph, look: look))
                        }
                    }
                    cell(.white, width: 300) {
                        HStack(spacing: 12) {
                            ForEach([72.0, 46, 38, 34, 24], id: \.self) { side in
                                CameraIcon(kind: kind, side: side)
                            }
                        }
                    }
                    // Вне карты (93): тревога на экране оповещения.
                    cell(Theme.alertSurface, width: 300) {
                        HStack(spacing: 12) {
                            ForEach([72.0, 46, 38, 34, 24], id: \.self) { side in
                                CameraIcon(kind: kind, side: side, alert: true)
                            }
                        }
                    }
                }
            }
        }
        .background(Theme.Scene.mapDay)
        .environment(\.colorScheme, .light)
    }

    private func cell(_ background: Color, width: CGFloat = 70, @ViewBuilder _ content: () -> some View) -> some View {
        content().frame(width: width, height: 80).background(background)
    }
}
#endif
