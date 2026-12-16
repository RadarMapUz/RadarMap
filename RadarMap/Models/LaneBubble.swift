//
//  LaneBubble.swift
//  RadarMap
//
//  Пузырь полос у перекрёстка (этап Б плана 16.12, снимок Яндекса в машине):
//  выноска манёвра (ManeuverCallout) несёт ряд полос общим рисунком
//  (LaneGlyph) — все стрелки полосы, нужная подсвечена — и стоит и на
//  телефоне, и на экране машины. Здесь — то, чем две поверхности различаются:
//
//  • в машине метров нет: они уже в карточке манёвра системы, и пузырь без
//    полос там не показывается вовсе;
//  • размер — по высоте окна машины (382–800 pt), а не телефонный;
//  • место — внутри DriveCamera.Clear машины: под баром, над доком и
//    плашкой улицы, левее кнопок карты.
//
//  Чистые функции; LaneBubbleTests.
//

import CoreGraphics
import Foundation

nonisolated extension ManeuverCallout {

    /// Где стоит пузырь: телефон — с метрами, машина — только ряд полос.
    enum Surface: Equatable, Sendable {
        case phone, car

        var showsMeters: Bool { self == .phone }
    }

    /// Коды полос для рисунка (LaneGlyph): все стрелки полосы и подсвеченная
    /// по манёвру; полоса не по маршруту — без подсветки.
    static func laneCodes(_ content: Content) -> [LaneGlyph.Code] {
        content.lanes.map { $0.glyph(for: content.kind) }
    }

    /// Размеры тела пузыря, pt. Телефон — прежние числа выноски; машина —
    /// они же, растянутые по высоте окна.
    struct Metrics: Equatable, Sendable {
        var laneWidth: CGFloat = 26
        var laneHeight: CGFloat = 30
        var laneGap: CGFloat = 2
        /// Поле стрелки внутри клетки полосы и скругление плашки нужной полосы.
        var glyphInset: CGFloat = 3
        var plateCorner: CGFloat = 7
        var padH: CGFloat = 10
        /// Высота строки: ряд полос или стрелка с расстоянием.
        var rowHeight: CGFloat = 40
        /// Строка расстояния над рядом полос (только телефон).
        var textRow: CGFloat = 22
        /// Стрелка манёвра в пузыре без полос и зазор до подписи.
        var icon: CGFloat = 22
        var gap: CGFloat = 8
        /// Поле вокруг значка «я», которое пузырь не закрывает.
        var cursorRadius: CGFloat = AppConfig.maneuverCalloutCursorRadius

        static let phone = Metrics()

        /// Машина: масштаб по высоте окна (не меньше телефонного, не больше
        /// `laneBubbleCarMaxScale`) и поле «я» по выбранному значку — в
        /// машине он крупнее телефонных 30 pt.
        static func car(viewHeight: Double, cursorHalfHeight: Double) -> Metrics {
            let height = viewHeight.isFinite ? viewHeight : 0
            let scale = CGFloat(min(max(height / AppConfig.laneBubbleCarReferenceHeight, 1),
                                    AppConfig.laneBubbleCarMaxScale))
            let base = Metrics()
            var m = base
            m.laneWidth = (base.laneWidth * scale).rounded()
            m.laneHeight = (base.laneHeight * scale).rounded()
            m.laneGap = (base.laneGap * scale).rounded()
            m.glyphInset = (base.glyphInset * scale).rounded()
            m.plateCorner = (base.plateCorner * scale).rounded()
            m.padH = (base.padH * scale).rounded()
            m.rowHeight = (base.rowHeight * scale).rounded()
            let cursor = cursorHalfHeight.isFinite ? CGFloat(cursorHalfHeight) : 0
            m.cursorRadius = max(base.cursorRadius, cursor)
            return m
        }

        /// Ширина ряда из `count` полос.
        func lanesWidth(_ count: Int) -> CGFloat {
            guard count > 0 else { return 0 }
            return CGFloat(count) * laneWidth + CGFloat(count - 1) * laneGap
        }

        /// Тело без хвостика. Расстояние и ряд вместе — двумя строками (цифра
        /// над рядом): в одну строку пять полос с «140 м» не вставали сбоку
        /// от подъезда. `textWidth` 0 — подписи нет.
        func bodySize(lanes: Int, textWidth: CGFloat) -> CGSize {
            if lanes == 0 {
                let inner = icon + (textWidth > 0 ? gap + textWidth : 0)
                return CGSize(width: inner + padH * 2, height: rowHeight)
            }
            return CGSize(width: max(lanesWidth(lanes), textWidth) + padH * 2,
                          height: textWidth > 0 ? rowHeight + textRow : rowHeight)
        }
    }

    /// Свободная часть окна машины для пузыря — по кадру камеры поездки
    /// (DriveCamera.Clear): под баром, над нижним полем, а угловые панели
    /// (док справа, плашка улицы слева) — закрытые прямоугольники.
    /// `leading`/`trailing` — что закрыто у краёв окна (safe area, кнопки
    /// карты), pt.
    static func carFrame(_ clear: DriveCamera.Clear, height: Double, leading: Double, trailing: Double,
                         margin: Double = AppConfig.maneuverCalloutMarginPoints) -> Frame {
        let width = clear.width
        let rect = clearRect(width: width, height: height, topShare: clear.top, bottomShare: clear.bottom,
                             left: max(0, leading), right: max(0, trailing), margin: margin)
        var blocked: [CGRect] = []
        let cornerY = clear.cornerTop * height - margin
        if clear.cornerWidth > 0 {
            blocked.append(CGRect(x: width - clear.cornerWidth - margin, y: cornerY,
                                  width: clear.cornerWidth + margin, height: max(0, height - cornerY)))
        }
        if clear.cornerLeftWidth > 0 {
            blocked.append(CGRect(x: 0, y: cornerY, width: clear.cornerLeftWidth + margin,
                                  height: max(0, height - cornerY)))
        }
        return Frame(clear: rect, blocked: blocked)
    }

    /// Основание хвостика по горизонтали (над/под точкой): под кончиком, но
    /// не заходя на скругление тела, — тело, сдвинутое вбок, тянет хвостик
    /// наискось к точке манёвра.
    static func tailBaseX(tipX: CGFloat, bodyMinX: CGFloat, bodyMaxX: CGFloat,
                          corner: CGFloat, halfWidth: CGFloat) -> CGFloat {
        let low = bodyMinX + corner + halfWidth, high = bodyMaxX - corner - halfWidth
        guard high >= low else { return (bodyMinX + bodyMaxX) / 2 }
        return min(max(tipX, low), high)
    }
}
