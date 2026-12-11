//
//  RoadSignArt.swift
//  RadarMap
//
//  Дорожная обстановка, которую рисует приложение: лежачий полицейский и
//  плашка указателя (номер трассы, направление съезда). Тот же рисунок — в
//  спрайте выпуска (server/omt/make_arrows.py: speed_bump, sign_board); стиль
//  берёт свои имена (EngineModernStyle.ownRoadSigns), спрайт их не перебьёт.
//

import UIKit

enum RoadSignArt {
    nonisolated static let speedBumpImage = "radar-speed-bump"
    nonisolated static let signBoardImage = "radar-sign-board"
    /// Имя спрайта → своё имя приложения.
    nonisolated static let ownNames = ["speed-bump": speedBumpImage, "sign-board": signBoardImage]

    /// Капсула поперёк дороги: графит, косые янтарные полосы, кант — язык светофора.
    static let speedBumpSize = CGSize(width: 40, height: 8)
    static let speedBumpRim: CGFloat = 1.2
    static let speedBumpStripe: CGFloat = 4
    /// Синий щит указателя; середина тянется под текст (icon-text-fit).
    static let signBoardSide: CGFloat = 16
    static let signBoardCorner: CGFloat = 3
    static let signBoardRim: CGFloat = 1.2

    static func speedBump(daylight: Bool) -> UIImage {
        let size = speedBumpSize
        return UIGraphicsImageRenderer(size: size).image { context in
            let outer = UIBezierPath(roundedRect: CGRect(origin: .zero, size: size), cornerRadius: size.height / 2)
            Theme.rgb(daylight ? 0xFFFFFF : MapIconColors.signalNightRim).setFill()
            outer.fill()
            let inner = CGRect(origin: .zero, size: size).insetBy(dx: speedBumpRim, dy: speedBumpRim)
            let body = UIBezierPath(roundedRect: inner, cornerRadius: inner.height / 2)
            Theme.rgb(MapIconColors.signalBody).setFill()
            body.fill()
            body.addClip()
            Theme.rgb(MapIconColors.signalCaution).setFill()
            let h = size.height, band = speedBumpStripe
            var x = -h
            while x < size.width + h {
                let stripe = UIBezierPath()
                stripe.move(to: CGPoint(x: x, y: h))
                stripe.addLine(to: CGPoint(x: x + band, y: h))
                stripe.addLine(to: CGPoint(x: x + band + h, y: 0))
                stripe.addLine(to: CGPoint(x: x + h, y: 0))
                stripe.close()
                stripe.fill()
                x += 2 * band
            }
            context.cgContext.resetClip()
        }
    }

    static func signBoard(daylight: Bool) -> UIImage {
        let side = signBoardSide
        let image = UIGraphicsImageRenderer(size: CGSize(width: side, height: side)).image { _ in
            let frame = CGRect(x: 0, y: 0, width: side, height: side)
            Theme.rgb(daylight ? 0xFFFFFF : MapIconColors.signalNightRim).setFill()
            UIBezierPath(roundedRect: frame, cornerRadius: signBoardCorner + signBoardRim / 2).fill()
            Theme.rgb(daylight ? WidgetPalette.accentFill.light : WidgetPalette.accentFill.dark).setFill()
            UIBezierPath(roundedRect: frame.insetBy(dx: signBoardRim, dy: signBoardRim),
                         cornerRadius: signBoardCorner - signBoardRim / 2).fill()
        }
        let edge = (signBoardCorner + signBoardRim).rounded(.up)
        return image.resizableImage(withCapInsets: UIEdgeInsets(top: edge, left: edge, bottom: edge, right: edge),
                                    resizingMode: .stretch)
    }

    /// Картинки темы для стиля (EnginePlaceIcons.install).
    static func images(daylight: Bool) -> [(name: String, image: UIImage)] {
        [(speedBumpImage, speedBump(daylight: daylight)), (signBoardImage, signBoard(daylight: daylight))]
    }
}
