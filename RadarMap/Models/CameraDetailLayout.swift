//
//  CameraDetailLayout.swift
//  RadarMap
//
//  Геометрия листа деталей камеры над картой: насколько поднять карту, чтобы
//  выбранный значок не ушёл под лист, и сколько карты остаётся колонке справа.
//
//  Правило сдвига — минимальное: лист сам по себе не повод двигать карту.
//  Значок видно — карта стоит; значок под листом — карта поднимается ровно
//  настолько, чтобы низ значка встал на зазор выше листа, и не выше верхних
//  панелей. Масштаб, наклон и поворот не меняются никогда. Не помещается даже
//  значок (лист почти во весь экран) — не двигаем ничего: увести значок под
//  верхнюю панель хуже, чем оставить под листом, который можно опустить.
//
//  Все величины — в точках вида карты, ось Y вниз. Чистая логика;
//  CameraDetailLayoutTests.
//

import CoreGraphics
import Foundation

nonisolated enum CameraDetailLayout {

    static let gap = AppConfig.cameraDetailGapPoints

    /// На сколько поднять содержимое карты (pt, > 0), или nil — не двигать.
    /// - Parameters:
    ///   - marker: рамка значка на экране.
    ///   - cover: что закрывает лист (его рамка в точках карты).
    ///   - top: верхняя граница свободной карты (низ верхних панелей).
    ///   - bounds: видимая карта.
    static func lift(marker: CGRect, cover: CGRect, top: CGFloat, bounds: CGRect,
                     gap: CGFloat = gap) -> CGFloat? {
        guard [marker, cover, bounds].allSatisfy(\.isUsable), top.isFinite,
              marker.width > 0, marker.height > 0, bounds.width > 0, bounds.height > 0 else { return nil }
        // Значок увели с экрана руками — не возвращаем.
        guard bounds.intersects(marker) else { return nil }
        // Касание кромки — ещё не перекрытие: нужна общая площадь по обеим осям.
        let overlap = marker.intersection(cover)
        guard !overlap.isNull, overlap.width > 0, overlap.height > 0 else { return nil }
        // Чтобы низ значка встал над листом.
        let uncover = marker.maxY - cover.minY
        // Выше верхних панелей не поднимаем.
        let room = marker.minY - max(top, bounds.minY)
        guard room > uncover else { return nil }
        return min(uncover + max(0, gap), room)
    }

    /// Рамка значка камеры на экране по точке камеры, pt.
    /// - Parameters:
    ///   - point: точка камеры на экране.
    ///   - pinned: значок — булавка остриём на точке (иначе — фигура по центру).
    ///   - alert: значок тревоги (крупнее).
    ///   - zoom: масштаб карты: вблизи значки растут (CameraMarkerZoom).
    static func markerFrame(at point: CGPoint, pinned: Bool, alert: Bool, zoom: Double) -> CGRect {
        let grow = growth(zoom: zoom)
        if zoom < CameraMarkerZoom.seamZoom {
            // Обзорная точка — кружок с кантом (CameraMarkerZoom.dot).
            let half = CGFloat(AppConfig.cameraOverviewDotHalfPoints)
            return CGRect(x: point.x - half, y: point.y - half, width: half * 2, height: half * 2)
        }
        if pinned {
            let side = alert ? CameraMarkerLook.pinAlertSide : CameraMarkerLook.pinSide
            let head = CameraMarkerLook.pinHeadLift(side: side) * grow
            let half = side / 2 * grow
            let top = CGFloat(head + half)
            return CGRect(x: point.x - CGFloat(half), y: point.y - top, width: CGFloat(half * 2), height: top)
        }
        // Ромб и треугольник тревоги — самые крупные фигуры по центру.
        let half = CGFloat(CameraMarkerLook.diamondAlertSide / 2 * grow)
        return CGRect(x: point.x - half, y: point.y - half, width: half * 2, height: half * 2)
    }

    /// Рост значков вблизи (×1 до cameraGrowFromZoom → ×cameraGrowScale).
    static func growth(zoom: Double) -> Double {
        let from = AppConfig.cameraGrowFromZoom, to = AppConfig.cameraGrowToZoom
        guard zoom > from else { return 1 }
        let share = min(1, (zoom - from) / max(0.001, to - from))
        return 1 + (AppConfig.cameraGrowScale - 1) * share
    }

    /// Нижняя кромка свободного места для колонки справа: выше из нижних
    /// панелей, карточки предупреждения и листа деталей. 0 у панели — «ещё не
    /// мерили» (как MapFrameState.bottomEdge); лист и карточка — только когда есть.
    static func columnBottom(panel: CGFloat, overlays: [CGFloat?]) -> CGFloat {
        overlays.compactMap { $0 }.filter { $0.isFinite && $0 > 0 }
            .reduce(panel) { edge, overlay in edge > 0 ? min(edge, overlay) : overlay }
    }
}

private extension CGRect {
    nonisolated var isUsable: Bool {
        !isNull && !isInfinite && origin.x.isFinite && origin.y.isFinite && width.isFinite && height.isFinite
    }
}
