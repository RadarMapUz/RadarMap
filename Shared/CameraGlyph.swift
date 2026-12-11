//
//  CameraGlyph.swift
//  RadarMap (+ виджеты, часы)
//
//  Значок камеры — стиль A «Монета» (29.C, выбор владельца 26.10: «камеры
//  иконку одного стиля сделать, а то все разного»). До 29.C значки были
//  SF Symbols разного рода — залитый фотоаппарат, контурный спидометр, точка
//  с волнами, маяк, полущит: разная толщина, плотность и сетка, и каждый
//  экран рисовал свой круг по-своему.
//
//  Один источник на все поверхности (карта, HUD, оповещение, списки,
//  CarPlay, Live Activity, часы). Стационарные камеры (камера, радар,
//  интеллектуальная) — один глиф камеры (29.C2; с 09.12 — пиктограмма знака
//  «Фотовидеофиксация»); тренога и передвижной радар
//  — свои глифы на графитовом РОМБЕ (владелец 14.11: «только треногу
//  по-другому нужно отмечать»; 09.12: «серые — треноги»); пост ДПС, ДТП и
//  «прочее» — свои глифы на круге.
//    * глиф — контур на одной сетке 24×24, линия 2,2 со скруглёнными концами,
//      но не тоньше 1,5 pt на мелком значке (`gridLineWidth`): на 24 pt
//      контур 2,2 давал 1,3 pt и терялся боковым зрением и на тёмном асфальте;
//    * основа — круг с белым кантом и мягкой тенью, у отметок водителей —
//      ромб (`CameraCoin`);
//    * цвет — `CameraEmblem` (09.12, «Да, везде»): камеры из базы в цвете
//      своего типа, отметки водителей — янтарь свежей и графит погасшей,
//      тревога — красный.
//  Рисование — CoreGraphics, чтобы им же пользовались растры для движка и
//  CarPlay, и Canvas SwiftUI.
//
//  Чистые пути; CameraGlyphTests.
//

import SwiftUI
import CoreGraphics

nonisolated enum CameraGlyph: String, CaseIterable, Sendable {
    /// Стационарная камера любого типа, пост ДПС, ДТП, неизвестная точка,
    /// тренога и передвижной радар.
    case camera, post, accident, other, tripod, mobileRadar

    /// По имени символа типа (`CameraType.symbolName`): оно ходит строкой в
    /// Live Activity и на часы и служит именем картинки в стиле движка.
    /// nil — не камера (щит «камер нет», «нет геопозиции»): там свой символ.
    init?(symbol: String?) {
        switch symbol {
        // Стационарные камеры — один значок; отметки водителей — свои (93).
        case "camera.fill", "speedometer", "sensor.tag.radiowaves.forward.fill":
                                                   self = .camera
        case "light.beacon.max.fill":              self = .tripod
        case "dot.radiowaves.left.and.right":      self = .mobileRadar
        case "shield.lefthalf.filled":             self = .post
        case "exclamationmark.triangle.fill":      self = .accident
        case "mappin":                             self = .other
        default:                                   return nil
        }
    }

    /// Цвет типа (Theme.Types; PaletteTests) — владелец 09.12: «серые —
    /// треноги, остальные — яркими». Камера — красный; пост ДПС — фиолетовый,
    /// «прочее» — бирюзовый (не синий интерфейса, не цвета пробок, не зелёный
    /// «нормы»); ДТП — постоянный красный опасности (ночной #FF7A70 с белым
    /// глифом не дотягивал до 4,5:1), отличается от камеры глифом. Отметка
    /// водителей — графит погасшей (свежая — янтарь, CameraEmblem.liveActiveRGB).
    var fillRGB: UInt32 {
        switch self {
        case .camera:   return 0xD93025
        case .post:     return 0x7A2FB0
        case .accident: return 0xC62828
        case .other:    return 0x007C80
        case .tripod, .mobileRadar: return 0x3D4652
        }
    }

    /// Глиф на своей заливке — белый (≥ 4,5:1 на каждой).
    var inkRGB: UInt32 { 0xFFFFFF }

    /// Тренога и передвижной радар — отметка водителей: ромб, а не круг.
    var isLiveMark: Bool { self == .tripod || self == .mobileRadar }

    /// Сетка глифа.
    static let grid: CGFloat = 24
    /// Линия стиля A в единицах сетки.
    static let lineWidth: CGFloat = 2.2
    /// Тоньше этого линия не бывает (pt): мелкий значок толще своей сетки.
    static let minLinePoints: CGFloat = 1.5

    /// Толщина линии в единицах сетки для глифа стороной `side` pt.
    static func gridLineWidth(side: CGFloat) -> CGFloat {
        max(lineWidth, minLinePoints * grid / max(side, 1))
    }

    // MARK: - Части

    enum Role: Sendable { case stroke, fill }

    struct Part {
        let role: Role
        let path: CGPath
    }

    private static func circle(_ x: CGFloat, _ y: CGFloat, _ r: CGFloat) -> CGPath {
        CGPath(ellipseIn: CGRect(x: x - r, y: y - r, width: 2 * r, height: 2 * r), transform: nil)
    }

    private static func lines(_ points: [CGPoint], closed: Bool = false) -> CGPath {
        let path = CGMutablePath()
        path.addLines(between: points)
        if closed { path.closeSubpath() }
        return path
    }

    /// Глиф на сетке 24×24 при линии стиля.
    var parts: [Part] { parts(lineWidth: Self.lineWidth) }

    // Камера: корпус, видоискатель, объектив со зрачком, вспышка (сетка 24).
    static let cameraBody = CGRect(x: 2.4, y: 7.4, width: 19.2, height: 13.2)
    static let cameraCorner: CGFloat = 2.4
    /// Просвет между кольцом объектива и рамкой корпуса, между зрачком и
    /// кольцом и внутри видоискателя — в единицах сетки при любой линии.
    static let cameraGap: CGFloat = 1.0
    static let cameraViewfinderGap: CGFloat = 0.9
    static let cameraPupil: CGFloat = 1.2
    /// Зрачок мельче этого не рисуется: кольцо остаётся пустым.
    static let cameraPupilMin: CGFloat = 0.6
    static let cameraFlash = CGPoint(x: 18, y: 11)
    static let cameraFlashRadius: CGFloat = 0.95

    /// Глиф на сетке 24×24 при линии `lineWidth` (единицы сетки). Камера
    /// подстраивает объектив и видоискатель под толщину: на мелком значке
    /// линия до 3 единиц, и без этого кольцо въезжало в рамку корпуса, а
    /// просвет видоискателя закрывался. Остальные глифы от линии не зависят.
    func parts(lineWidth w: CGFloat) -> [Part] {
        switch self {
        case .camera:
            // Пиктограмма знака «Фотовидеофиксация» (6.21 / 8.23 — её водитель
            // знает с дороги; выбор владельца 09.12, вариант А). Один значок
            // на все стационарные типы — камеру, радар и интеллектуальную.
            let body = Self.cameraBody
            let gap = Self.cameraGap
            let lens = body.height / 2 - w - gap
            let pupil = min(Self.cameraPupil, lens - w / 2 - gap)
            let top = body.minY - w - Self.cameraViewfinderGap
            let corner: CGFloat = 1.4
            let viewfinder = CGMutablePath()
            viewfinder.move(to: CGPoint(x: 8.2, y: body.minY))
            viewfinder.addLine(to: CGPoint(x: 8.2, y: top + corner))
            viewfinder.addQuadCurve(to: CGPoint(x: 8.2 + corner, y: top), control: CGPoint(x: 8.2, y: top))
            viewfinder.addLine(to: CGPoint(x: 14.8 - corner, y: top))
            viewfinder.addQuadCurve(to: CGPoint(x: 14.8, y: top + corner), control: CGPoint(x: 14.8, y: top))
            viewfinder.addLine(to: CGPoint(x: 14.8, y: body.minY))
            var out = [Part(role: .stroke, path: CGPath(roundedRect: body, cornerWidth: Self.cameraCorner,
                                                        cornerHeight: Self.cameraCorner, transform: nil)),
                       Part(role: .stroke, path: viewfinder),
                       Part(role: .stroke, path: Self.circle(body.midX, body.midY, lens))]
            if pupil >= Self.cameraPupilMin {
                out.append(Part(role: .fill, path: Self.circle(body.midX, body.midY, pupil)))
            }
            out.append(Part(role: .fill, path: Self.circle(Self.cameraFlash.x, Self.cameraFlash.y,
                                                          Self.cameraFlashRadius)))
            return out
        case .post:
            // Пост ДПС: щит со звездой.
            let shield = CGMutablePath()
            shield.move(to: CGPoint(x: 12, y: 2.8))
            shield.addLine(to: CGPoint(x: 19.5, y: 5.6))
            shield.addLine(to: CGPoint(x: 19.5, y: 11.2))
            shield.addCurve(to: CGPoint(x: 12, y: 21.2), control1: CGPoint(x: 19.5, y: 15.8), control2: CGPoint(x: 16.4, y: 19.3))
            shield.addCurve(to: CGPoint(x: 4.5, y: 11.2), control1: CGPoint(x: 7.6, y: 19.3), control2: CGPoint(x: 4.5, y: 15.8))
            shield.addLine(to: CGPoint(x: 4.5, y: 5.6))
            shield.closeSubpath()
            let star = (0..<10).map { i -> CGPoint in
                let r: CGFloat = i.isMultiple(of: 2) ? 4.1 : 1.75
                let a = (-90 + Double(i) * 36) * .pi / 180
                return CGPoint(x: 12 + r * cos(a), y: 11.6 + r * sin(a))
            }
            return [Part(role: .stroke, path: shield), Part(role: .fill, path: Self.lines(star, closed: true))]
        case .accident:
            // ДТП: треугольник с восклицательным знаком.
            return [Part(role: .stroke, path: Self.lines([CGPoint(x: 12, y: 3.5), CGPoint(x: 21, y: 19.5),
                                                         CGPoint(x: 3, y: 19.5)], closed: true)),
                    Part(role: .stroke, path: Self.lines([CGPoint(x: 12, y: 9.6), CGPoint(x: 12, y: 13.8)])),
                    Part(role: .fill, path: Self.circle(12, 16.7, 1.3))]
        case .other:
            return [Part(role: .stroke, path: Self.circle(12, 12, 7.6)), Part(role: .fill, path: Self.circle(12, 12, 2.5))]
        case .tripod:
            // Тренога: камера сверху, три ноги.
            let legs = CGMutablePath()
            for foot in [CGPoint(x: 4.5, y: 21.5), CGPoint(x: 12, y: 21.5), CGPoint(x: 19.5, y: 21.5)] {
                legs.move(to: CGPoint(x: 12, y: 10)); legs.addLine(to: foot)
            }
            return [Part(role: .stroke, path: CGPath(roundedRect: CGRect(x: 5, y: 2.5, width: 14, height: 7.5),
                                                     cornerWidth: 2, cornerHeight: 2, transform: nil)),
                    Part(role: .fill, path: Self.circle(8.8, 6.3, 1.4)),
                    Part(role: .stroke, path: legs)]
        case .mobileRadar:
            // Радар-пистолет: корпус, рукоять назад и две дуги волны перед стволом.
            let grip = Self.lines([CGPoint(x: 6, y: 13.5), CGPoint(x: 3.5, y: 20.5),
                                   CGPoint(x: 7, y: 20.5), CGPoint(x: 9, y: 13.5)])
            let waves = CGMutablePath()
            for r in [4.0, 7.5] as [CGFloat] {
                waves.move(to: CGPoint(x: 13.5 + r * cos(-0.75), y: 10.5 + r * sin(-0.75)))
                waves.addArc(center: CGPoint(x: 13.5, y: 10.5), radius: r, startAngle: -0.75, endAngle: 0.75, clockwise: false)
            }
            return [Part(role: .stroke, path: CGPath(roundedRect: CGRect(x: 2, y: 7, width: 12, height: 6.5),
                                                     cornerWidth: 2, cornerHeight: 2, transform: nil)),
                    Part(role: .stroke, path: grip),
                    Part(role: .stroke, path: waves)]
        }
    }

    /// Глиф одной заливаемой фигурой в квадрате `rect`: линии обведены
    /// контуром той же толщины. Для SwiftUI-формы, которая берёт цвет из
    /// foregroundStyle (значок «камеры» внутри строки текста).
    func outline(in rect: CGRect) -> CGPath {
        let width = Self.gridLineWidth(side: rect.width)
        // Объединение, а не addPath: у обведённых частей разный обход, и в
        // перекрытиях (ножки видоискателя на кромке корпуса) nonzero давал
        // прозрачные зарубки.
        var merged: CGPath?
        for part in parts(lineWidth: width) {
            let piece = part.role == .stroke
                ? part.path.copy(strokingWithWidth: width, lineCap: .round, lineJoin: .round, miterLimit: 10)
                : part.path
            merged = merged.map { $0.union(piece) } ?? piece
        }
        let out = merged ?? CGMutablePath()
        var transform = CGAffineTransform(translationX: rect.minX, y: rect.minY)
            .scaledBy(x: rect.width / Self.grid, y: rect.height / Self.grid)
        return out.copy(using: &transform) ?? out
    }

    // MARK: - Рисование

    /// Глиф в квадрате `rect` цветом `ink`.
    func draw(in cg: CGContext, rect: CGRect, ink: CGColor) {
        let width = Self.gridLineWidth(side: rect.width)
        cg.saveGState()
        cg.translateBy(x: rect.minX, y: rect.minY)
        cg.scaleBy(x: rect.width / Self.grid, y: rect.height / Self.grid)
        cg.setStrokeColor(ink)
        cg.setFillColor(ink)
        cg.setLineCap(.round)
        cg.setLineJoin(.round)
        for part in parts(lineWidth: width) {
            cg.addPath(part.path)
            switch part.role {
            case .stroke:
                cg.setLineWidth(width)
                cg.strokePath()
            case .fill:
                cg.fillPath()
            }
        }
        cg.restoreGState()
    }
}

// MARK: - Облик вне карты

/// Цвета значка вне карты — то же правило, что на карте (владелец 09.12,
/// «Да, везде»): камера из базы — цвет своего типа, тренога и передвижной
/// радар — янтарный ромб, пока свежая (`active`, TripodFreshness.isActive), и
/// графитовый, когда погасла; в тревоге — красный камеры (у ДТП свой красный).
/// Одно правило на HUD, оповещение, баннер CarPlay, полосу хода маршрута,
/// Live Activity, виджеты и часы. Заливка от подложки не зависит: кант
/// отделяет значок и от светлой, и от тёмной панели (`rim`).
nonisolated enum CameraEmblem {
    /// Свежая отметка водителей — янтарь (#FFB020 до 09.12 был в ΔE 23 от
    /// «медленно» пробок ночью, этот — в 29) с тёмным глифом, 8,3:1.
    static let liveActiveRGB: UInt32 = 0xFFA000
    static let liveActiveInk: UInt32 = 0x1C1C1E
    /// Тёмный графит предметов карты (корпус светофора).
    static let graphiteNight: UInt32 = 0x2B323B
    /// Глиф отметки водителей без основы на тёмном (остров, часы): светлый графит.
    static let graphiteBare: UInt32 = 0xAEB6C2
    /// Глиф поста без основы на чёрном: фиолетовый поста там 2,5:1.
    static let postBare: UInt32 = 0xA06CE0
    /// Тревога — красный камеры.
    static let alertRGB: UInt32 = CameraGlyph.camera.fillRGB

    /// Заливка значка. `active` — свежая отметка водителей (у остальных не значит ничего).
    static func fill(_ glyph: CameraGlyph, alert: Bool, active: Bool = false) -> UInt32 {
        if alert { return glyph == .accident ? glyph.fillRGB : alertRGB }
        return active && glyph.isLiveMark ? liveActiveRGB : glyph.fillRGB
    }

    /// Глиф на заливке `fill(_:alert:active:)`.
    static func ink(_ glyph: CameraGlyph, alert: Bool, active: Bool = false) -> UInt32 {
        if alert { return 0xFFFFFF }
        return active && glyph.isLiveMark ? liveActiveInk : glyph.inkRGB
    }

    /// Кант: белый, у янтаря — тёмный в тон глифа. Янтарь на белой панели
    /// 2:1, белый кант его там не отделил бы; тёмный виден на светлой
    /// подложке, а на тёмной значок держит сама заливка.
    static func rim(_ glyph: CameraGlyph, alert: Bool, active: Bool = false) -> UInt32 {
        !alert && active && glyph.isLiveMark ? liveActiveInk : 0xFFFFFF
    }

    /// Глиф без основы на чёрном (Dynamic Island) — цвет типа, где он виден
    /// (≥ 3:1), иначе его светлая пара: графит треноги и фиолетовый поста.
    /// Свежая отметка — янтарь (на чёрном 8:1).
    static func bareInk(_ glyph: CameraGlyph, alert: Bool, active: Bool = false) -> UInt32 {
        if alert { return WidgetPalette.danger.dark }
        switch glyph {
        case .tripod, .mobileRadar: return active ? liveActiveRGB : graphiteBare
        case .post:                 return postBare
        case .accident:             return WidgetPalette.danger.dark
        case .camera, .other:       return glyph.fillRGB
        }
    }

    /// Глиф в острове Dynamic Island вдали от камеры. Там цвет — единственный
    /// носитель уровня (ближе — янтарь, у камеры — красный), поэтому у камеры
    /// и ДТП вдали — нейтральный светлый тон, а не красный типа; цвет типа
    /// остаётся посту и «прочему», графит — треноге, и свежей тоже: янтарь
    /// свежей отметки читался бы уровнем «ближе».
    static func islandInk(_ glyph: CameraGlyph) -> UInt32 {
        glyph == .camera || glyph == .accident ? WidgetPalette.primary.dark : bareInk(glyph, alert: false)
    }
}

// MARK: - Основа «Монета»

/// Основа значка камеры везде: круг с белым кантом и мягкой тенью; у треноги
/// и передвижного радара — ромб (как на карте).
nonisolated enum CameraCoin {
    /// Доля диаметра под глиф.
    static let glyphShare: CGFloat = 0.6
    /// Поле вокруг круга под тень (pt).
    static let shadowPad: CGFloat = 3
    /// Ромб шире круга той же рамки: при равной ширине его площадь вдвое меньше
    /// круга, и тренога рядом с камерой выглядела бы мельче. Как на карте
    /// (CameraMarkerArt): ромб в 1,2 стороны.
    static let diamondSpan: CGFloat = 1.2
    /// Доля стороны под глиф в ромбе (по стороне рамки, не ромба).
    static let diamondGlyphShare: CGFloat = 0.68

    static func rimWidth(side: CGFloat) -> CGFloat { max(2, side * 0.08) }

    /// Кант по умолчанию — белый: все заливки значков камер тёмные (≥ 4,5:1 к
    /// белому глифу), и белый кант отделяет их и от светлой, и от тёмной панели.
    static let defaultRim = CGColor(srgbRed: 1, green: 1, blue: 1, alpha: 1)

    static func diamondRimWidth(side: CGFloat) -> CGFloat { max(1.6, side * 0.06) }

    /// На сколько основа выходит за рамку `side` с каждой стороны (ромб).
    static func overflow(_ glyph: CameraGlyph, side: CGFloat) -> CGFloat {
        glyph.isLiveMark ? side * (diamondSpan - 1) / 2 : 0
    }

    /// Значок в круге `disc`. `dashedRim` — неподтверждённая отметка водителей
    /// (пунктир канта, как на онбординге). Ромб выходит за `disc` на
    /// `overflow` — холст должен оставить под него поле.
    static func draw(_ glyph: CameraGlyph, in cg: CGContext, disc: CGRect,
                     fill: CGColor, ink: CGColor, rim: CGColor,
                     shadow: Bool, dashedRim: Bool = false) {
        if glyph.isLiveMark {
            drawDiamond(glyph, in: cg, frame: disc, fill: fill, ink: ink, rim: rim,
                        shadow: shadow, dashedRim: dashedRim)
            return
        }
        let side = min(disc.width, disc.height)
        let rimWidth = rimWidth(side: side)
        if shadow {
            // Тень — только под основой, не под глифом.
            cg.saveGState()
            cg.setShadow(offset: CGSize(width: 0, height: 1), blur: 3,
                         color: CGColor(gray: 0, alpha: 0.3))
            cg.setFillColor(dashedRim ? fill : rim)
            cg.fillEllipse(in: disc)
            cg.restoreGState()
        }
        if dashedRim {
            cg.setFillColor(fill)
            cg.fillEllipse(in: disc)
            cg.saveGState()
            cg.setStrokeColor(rim)
            cg.setLineWidth(rimWidth)
            cg.setLineDash(phase: 0, lengths: [side * 0.12, side * 0.09])
            cg.strokeEllipse(in: disc.insetBy(dx: rimWidth / 2, dy: rimWidth / 2))
            cg.restoreGState()
        } else {
            cg.setFillColor(rim)
            cg.fillEllipse(in: disc)
            cg.setFillColor(fill)
            cg.fillEllipse(in: disc.insetBy(dx: rimWidth, dy: rimWidth))
        }
        let glyphSide = side * glyphShare
        glyph.draw(in: cg, rect: CGRect(x: disc.midX - glyphSide / 2, y: disc.midY - glyphSide / 2,
                                        width: glyphSide, height: glyphSide), ink: ink)
    }

    /// Ромб отметки водителей в рамке `frame` (выходит за неё на `overflow`).
    /// Кант — внутри ромба, как у круга.
    private static func drawDiamond(_ glyph: CameraGlyph, in cg: CGContext, frame: CGRect,
                                    fill: CGColor, ink: CGColor, rim: CGColor,
                                    shadow: Bool, dashedRim: Bool) {
        let side = min(frame.width, frame.height)
        let span = side * diamondSpan
        let rimWidth = diamondRimWidth(side: side)
        let outerRect = CGRect(x: frame.midX - span / 2, y: frame.midY - span / 2, width: span, height: span)
        let radius = side * 0.14
        let outer = diamond(in: outerRect, radius: radius)
        // Сдвиг стороны ромба внутрь на d — это √2·d по полудиагонали.
        let inset = rimWidth * 2.squareRoot()
        let inner = diamond(in: outerRect.insetBy(dx: inset, dy: inset), radius: max(1, radius - rimWidth * 0.4))
        if shadow {
            cg.saveGState()
            cg.setShadow(offset: CGSize(width: 0, height: 1), blur: 3, color: CGColor(gray: 0, alpha: 0.3))
            cg.addPath(outer)
            cg.setFillColor(dashedRim ? fill : rim)
            cg.fillPath()
            cg.restoreGState()
        }
        if dashedRim {
            cg.addPath(outer)
            cg.setFillColor(fill)
            cg.fillPath()
            let middle = diamond(in: outerRect.insetBy(dx: inset / 2, dy: inset / 2), radius: radius)
            cg.saveGState()
            cg.addPath(middle)
            cg.setStrokeColor(rim)
            cg.setLineWidth(rimWidth)
            cg.setLineJoin(.round)
            cg.setLineDash(phase: 0, lengths: [side * 0.14, side * 0.09])
            cg.strokePath()
            cg.restoreGState()
        } else {
            cg.addPath(outer)
            cg.setFillColor(rim)
            cg.fillPath()
            cg.addPath(inner)
            cg.setFillColor(fill)
            cg.fillPath()
        }
        let glyphSide = side * diamondGlyphShare
        glyph.draw(in: cg, rect: CGRect(x: frame.midX - glyphSide / 2, y: frame.midY - glyphSide / 2,
                                        width: glyphSide, height: glyphSide), ink: ink)
    }

    /// Ромб, вписанный в `rect`, со скруглёнными углами (и на карте —
    /// CameraMarkerArt).
    static func diamond(in rect: CGRect, radius: CGFloat) -> CGPath {
        rounded([CGPoint(x: rect.midX, y: rect.minY), CGPoint(x: rect.maxX, y: rect.midY),
                 CGPoint(x: rect.midX, y: rect.maxY), CGPoint(x: rect.minX, y: rect.midY)], radius: radius)
    }

    /// Многоугольник со скруглёнными углами.
    static func rounded(_ points: [CGPoint], radius: CGFloat) -> CGPath {
        let path = CGMutablePath()
        let n = points.count
        path.move(to: CGPoint(x: (points[0].x + points[n - 1].x) / 2, y: (points[0].y + points[n - 1].y) / 2))
        for i in 0..<n {
            path.addArc(tangent1End: points[i], tangent2End: points[(i + 1) % n], radius: radius)
        }
        path.closeSubpath()
        return path
    }
}

// MARK: - SwiftUI

/// Значок «Монета» стороной `side` (тень и ромб выходят за рамку, не меняя
/// раскладку).
struct CameraCoinView: View, Equatable {
    let glyph: CameraGlyph
    let fill: Color
    let ink: Color
    /// Кант; nil — белый (`CameraCoin.defaultRim`).
    var rim: Color?
    let side: CGFloat
    var shadow = false
    var dashedRim = false

    var body: some View {
        let pad = (shadow ? CameraCoin.shadowPad : 0) + CameraCoin.overflow(glyph, side: side)
        Canvas { context, _ in
            let environment = context.environment
            let fill = fill.resolve(in: environment).cgColor
            let ink = ink.resolve(in: environment).cgColor
            let rim = rim?.resolve(in: environment).cgColor ?? CameraCoin.defaultRim
            context.withCGContext { cg in
                CameraCoin.draw(glyph, in: cg, disc: CGRect(x: pad, y: pad, width: side, height: side),
                                fill: fill, ink: ink, rim: rim, shadow: shadow, dashedRim: dashedRim)
            }
        }
        .frame(width: side + 2 * pad, height: side + 2 * pad)
        .frame(width: side, height: side)
        .accessibilityHidden(true)
    }
}

/// Глиф формой: цвет — из foregroundStyle, как у SF Symbol в строке текста.
struct CameraGlyphShape: Shape {
    let glyph: CameraGlyph

    func path(in rect: CGRect) -> Path {
        let side = min(rect.width, rect.height)
        let square = CGRect(x: rect.midX - side / 2, y: rect.midY - side / 2, width: side, height: side)
        return Path(glyph.outline(in: square))
    }
}

/// Один глиф без основы (Dynamic Island, кнопки шаблонов CarPlay, подписи).
struct CameraGlyphView: View, Equatable {
    let glyph: CameraGlyph
    let ink: Color
    let side: CGFloat

    var body: some View {
        Canvas { context, _ in
            let ink = ink.resolve(in: context.environment).cgColor
            context.withCGContext { cg in
                glyph.draw(in: cg, rect: CGRect(x: 0, y: 0, width: side, height: side), ink: ink)
            }
        }
        .frame(width: side, height: side)
        .accessibilityHidden(true)
    }
}
