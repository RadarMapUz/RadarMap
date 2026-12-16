//
//  CarPlayForkSymbol.swift
//  RadarMap
//
//  Значок манёвра в машине на развилке — тот же рисунок, что в карточке и
//  выноске телефона (ForkGlyphShape): ствол и две ветки, наша толстой линией
//  со стрелкой, соседняя бледной. Стрелка «↗» в машине читалась «сверните
//  направо», а на развилке водитель выбирает ветку (план 16.12, 7.1).
//  Растр одного цвета под известный фон — как CarPlayGuidance.symbol.
//

import UIKit

extension CarPlayGuidance {

    /// Значок манёвра шага: на развилке — развилка с нашей веткой, иначе —
    /// символ шага (у прибытия — флажок).
    static func maneuverSymbol(_ step: RouteStep, pointSize: CGFloat, onDark: Bool) -> UIImage? {
        if step.isFork, let side = step.kind?.side {
            return forkSymbol(side: side, pointSize: pointSize, onDark: onDark)
        }
        return symbol(step.kind?.isDrawable == false ? "flag.checkered" : step.icon, pointSize: pointSize,
                      onDark: onDark)
    }

    /// Развилка квадратом в размер символа (`pointSize` × 1,15 — как глиф камеры).
    static func forkSymbol(side: ManeuverKind.Side, pointSize: CGFloat, onDark: Bool) -> UIImage {
        let edge = (pointSize * 1.15).rounded()
        let format = UIGraphicsImageRendererFormat()
        // Экран машины бывает @3x — рисуем с запасом, а не в масштабе телефона.
        format.scale = AppConfig.carPlaySymbolScale
        format.opaque = false
        let image = UIGraphicsImageRenderer(size: CGSize(width: edge, height: edge), format: format).image { context in
            ForkGlyphShape.draw(in: CGRect(x: 0, y: 0, width: edge, height: edge), side: side,
                                color: onDark ? UIColor.white : UIColor.black, context: context.cgContext)
        }
        return image.withRenderingMode(.alwaysOriginal)
    }
}
