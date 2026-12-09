//
//  EngineCarDecor.swift
//  RadarMap
//
//  Что рисуется у значка «я» в поездке (29.B, как у Amap): тонкое кольцо
//  компаса N/E/S/W на земле вокруг машины и знак смены лимита впереди
//  («200 м · 40») слева от неё.
//
//  Оба — виды поверх карты, как сама стрелка (правило аудита 11.10: ничего
//  на тике в источники стиля). Кольцо — эллипс в плоскости карты: сплющено
//  по наклону и повёрнуто на север (CompassRing, чистая геометрия); буквы
//  стоят прямо. Знак перерисовывается картинкой только на смене цифр.
//
//  Буквы N/E/S/W — международные отметки сторон света, как у эталона
//  владельца (Amap), а не слова интерфейса; поэтому без перевода.
//  Кольцо — только телефон: в корневом окне CarPlay рисуется одна карта.
//

#if canImport(MapLibre)
import CoreLocation
import MapLibre
import SwiftUI
import UIKit

@MainActor
final class EngineCarDecor {

    private var ring: CompassRingView?
    private var halo: AccuracyHaloView?
    private var speedRing: SpeedRingView?
    private var speedGate = SpeedRingGate()
    private var speedRecheck: Task<Void, Never>?
    /// Когда сработает проверка: пересоздаём задачу, только если срок сменился.
    private var speedRecheckAt: CFTimeInterval?
    /// Последняя раскладка кольца — чтобы перепроверить выдержку без кадра камеры.
    private var speedRingLast: (point: CGPoint, over: Bool?, cursorSize: CGSize, pitch: Double, visible: Bool)?
    private weak var speedRingMap: MLNMapView?
    private var badge: UIImageView?
    private var badgeTracker = LimitAhead.Badge()
    /// Что на знаке сейчас: лимит и метры.
    private var badgeShown: (limit: Int, meters: Int)?
    private static var badgeCache: [String: UIImage] = [:]

    /// Расставить у машины. `point` — экранная точка значка «я».
    func layout(at point: CGPoint, coordinate: CLLocationCoordinate2D, mapDirection: Double,
                pitchDegrees: Double, compass: Bool, accuracyMeters: Double,
                speedOver: Bool?, cursorSize: CGSize, cameraPitch: Double,
                limit: LimitAhead.Notice?, visible: Bool, in view: MLNMapView) {
        layoutHalo(at: point, coordinate: coordinate, accuracyMeters: accuracyMeters, visible: visible, in: view)
        let ringRadius = layoutSpeedRing(at: point, over: speedOver, cursorSize: cursorSize, pitch: cameraPitch,
                                         visible: visible, in: view)
        layoutRing(at: point, mapDirection: mapDirection, pitchDegrees: pitchDegrees,
                   shown: compass && visible, in: view)
        layoutBadge(at: point, coordinate: coordinate, limit: visible ? limit : nil, ringRadius: ringRadius, in: view)
    }

    // MARK: - Ореол точности

    /// Ореол — вид над картой, как стрелка: двигается вместе с ней, без записи в источники.
    /// Форма — по двум точкам на земле, сдвинутым на погрешность к северу и востоку:
    /// верно при любом повороте и фактическом наклоне камеры.
    private func layoutHalo(at point: CGPoint, coordinate: CLLocationCoordinate2D, accuracyMeters: Double,
                            visible: Bool, in view: MLNMapView) {
        guard visible, accuracyMeters > 0 else {
            if halo?.isHidden == false { halo?.isHidden = true }
            return
        }
        let dLat = accuracyMeters / 111_320
        let dLon = accuracyMeters / (111_320 * max(0.2, cos(coordinate.latitude * .pi / 180)))
        let north = view.convert(CLLocationCoordinate2D(latitude: coordinate.latitude + dLat,
                                                        longitude: coordinate.longitude), toPointTo: view)
        let east = view.convert(CLLocationCoordinate2D(latitude: coordinate.latitude,
                                                       longitude: coordinate.longitude + dLon), toPointTo: view)
        var vn = CGVector(dx: north.x - point.x, dy: north.y - point.y)
        var ve = CGVector(dx: east.x - point.x, dy: east.y - point.y)
        let k = AccuracyHalo.scale(longestPoints: max(hypot(vn.dx, vn.dy), hypot(ve.dx, ve.dy)))
        vn = CGVector(dx: vn.dx * k, dy: vn.dy * k)
        ve = CGVector(dx: ve.dx * k, dy: ve.dy * k)
        let halo = self.halo ?? makeHalo(in: view)
        if halo.isHidden { halo.isHidden = false }
        halo.update(center: point, north: vn, east: ve)
    }

    private func makeHalo(in view: MLNMapView) -> AccuracyHaloView {
        let halo = AccuracyHaloView()
        halo.layer.zPosition = AppConfig.engineCursorZPosition - 30
        view.addSubview(halo)
        self.halo = halo
        return halo
    }

    // MARK: - Кольцо превышения

    /// Красное кольцо на земле вокруг значка: круг радиуса R, увиденный под фактическим
    /// наклоном камеры, — эллипс R × R·cos(наклон). Поверх ореола точности, под значком.
    /// Возвращает радиус показанного кольца, pt (0 — кольца нет): знак лимита уходит за него.
    @discardableResult
    private func layoutSpeedRing(at point: CGPoint, over: Bool?, cursorSize: CGSize, pitch: Double,
                                 visible: Bool, in view: MLNMapView) -> CGFloat {
        speedRingLast = (point, over, cursorSize, pitch, visible)
        speedRingMap = view
        let on = speedGate.update(over: over, visible: visible, now: CACurrentMediaTime())
        scheduleSpeedRecheck()
        guard on || speedRing != nil else { return 0 }
        let ring = speedRing ?? makeSpeedRing(in: view)
        let radius = SpeedRingGate.radius(cursorSize: cursorSize)
        if on { ring.update(center: point, radius: radius, pitchDegrees: pitch) }
        ring.setShown(on)
        return on ? radius : 0
    }

    /// Выдержка идёт по времени, а кадров у неподвижной карты нет: будим раскладку сами.
    private func scheduleSpeedRecheck() {
        guard let wait = speedGate.secondsToChange(now: CACurrentMediaTime()) else {
            cancelSpeedRecheck()
            return
        }
        let deadline = CACurrentMediaTime() + wait
        if speedRecheck != nil, let at = speedRecheckAt, abs(at - deadline) < 0.05 { return }
        speedRecheck?.cancel()
        speedRecheckAt = deadline
        speedRecheck = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(wait + 0.02))
            guard !Task.isCancelled, let self else { return }
            self.speedRecheck = nil
            self.speedRecheckAt = nil
            guard let last = self.speedRingLast, let view = self.speedRingMap else { return }
            self.layoutSpeedRing(at: last.point, over: last.over, cursorSize: last.cursorSize,
                                 pitch: last.pitch, visible: last.visible, in: view)
        }
    }

    func cancelSpeedRecheck() {
        speedRecheck?.cancel()
        speedRecheck = nil
        speedRecheckAt = nil
    }

    private func makeSpeedRing(in view: MLNMapView) -> SpeedRingView {
        let ring = SpeedRingView()
        ring.layer.zPosition = AppConfig.engineCursorZPosition - 25
        view.addSubview(ring)
        speedRing = ring
        return ring
    }

    // MARK: - Компас

    private func layoutRing(at point: CGPoint, mapDirection: Double, pitchDegrees: Double,
                            shown: Bool, in view: MLNMapView) {
        // Видимость — только на смене: сеттер isHidden у UIView не бесплатен
        // (обход маскирующих видов), а зовётся это на каждом кадре камеры.
        guard shown else {
            if ring?.isHidden == false { ring?.isHidden = true }
            return
        }
        let ring = self.ring ?? makeRing(in: view)
        if ring.isHidden { ring.isHidden = false }
        ring.update(center: point, mapDirection: mapDirection, pitchDegrees: pitchDegrees)
    }

    private func makeRing(in view: MLNMapView) -> CompassRingView {
        let ring = CompassRingView()
        // Под значком «я» (engineCursorZPosition), над картой.
        ring.layer.zPosition = AppConfig.engineCursorZPosition - 20
        view.addSubview(ring)
        self.ring = ring
        return ring
    }

    // MARK: - Знак лимита

    private func layoutBadge(at point: CGPoint, coordinate: CLLocationCoordinate2D,
                             limit: LimitAhead.Notice?, ringRadius: CGFloat, in view: MLNMapView) {
        let distance = limit.map {
            GeoMath.fastDistance(coordinate.latitude, coordinate.longitude, $0.at.latitude, $0.at.longitude)
        } ?? .infinity
        guard let limit, let meters = badgeTracker.meters(for: limit, distance: distance) else {
            _ = badgeTracker.meters(for: nil, distance: 0)
            // Сеттер isHidden не бесплатен, а без знака это каждый кадр.
            if badge?.isHidden == false { badge?.isHidden = true }
            badgeShown = nil
            return
        }
        let badge = self.badge ?? makeBadge(in: view)
        if badgeShown?.limit != limit.limit || badgeShown?.meters != meters {
            badgeShown = (limit.limit, meters)
            badge.image = Self.badgeImage(limit: limit.limit, meters: meters)
            badge.bounds = CGRect(origin: .zero, size: badge.image?.size ?? .zero)
            badge.accessibilityLabel = String(format: String(localized: "Ограничение %1$lld через %2$@"),
                                              limit.limit, Formatting.distance(Double(meters)))
        }
        if badge.isHidden { badge.isHidden = false }
        let half = badge.bounds.width / 2
        let gap = max(AppConfig.limitBadgeGapPoints, ringRadius > 0 ? ringRadius + AppConfig.speedRingBadgeClearance : 0)
        let x = max(half + 8, point.x - gap - half)
        let target = CGPoint(x: x, y: point.y)
        let now = badge.layer.position
        // Позиция — только при сдвиге от четверти точки, как у стрелки.
        guard abs(now.x - target.x) >= 0.25 || abs(now.y - target.y) >= 0.25 else { return }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        badge.layer.position = target
        CATransaction.commit()
    }

    private func makeBadge(in view: MLNMapView) -> UIImageView {
        let badge = UIImageView()
        badge.isUserInteractionEnabled = false
        badge.isAccessibilityElement = true
        badge.layer.zPosition = AppConfig.engineCursorZPosition - 10
        view.addSubview(badge)
        self.badge = badge
        return badge
    }

    private static func badgeImage(limit: Int, meters: Int) -> UIImage? {
        let key = "\(limit)-\(meters)-\(Formatting.distance(Double(meters)))"
        if let hit = badgeCache[key] { return hit }
        let renderer = ImageRenderer(content: LimitAheadBadge(limit: limit, distance: Formatting.distance(Double(meters)))
            .padding(6))
        renderer.scale = 3
        let image = renderer.uiImage
        if badgeCache.count > 64 { badgeCache.removeAll() }
        badgeCache[key] = image
        return image
    }
}

/// Знак смены лимита у машины: белая капсула с расстоянием и круглый знак.
/// Белая в обеих темах — это дорожный знак, а не панель интерфейса.
struct LimitAheadBadge: View {
    let limit: Int
    let distance: String

    var body: some View {
        HStack(spacing: 5) {
            Text(distance)
                .font(.system(size: 13, weight: .bold, design: .rounded))
                .foregroundStyle(Theme.textPrimary)
                .padding(.leading, 9)
            SpeedLimitSign(limit: limit, diameter: 26)
                .padding(.trailing, 2)
        }
        .frame(height: 30)
        .background {
            Capsule().fill(.white).shadow(color: .black.opacity(0.28), radius: 3, y: 1)
        }
        .environment(\.colorScheme, .light)
    }
}

/// Круг погрешности GPS на земле: заливка цвета маршрута с низкой прозрачностью,
/// без анимации. Перерисовывается только на сдвиге точки, радиуса или наклона.
final class AccuracyHaloView: UIView {

    private let disc = CAShapeLayer()
    private var shownCenter: CGPoint?
    private var axes: (north: CGVector, east: CGVector)?

    init() {
        super.init(frame: .zero)
        isUserInteractionEnabled = false
        isAccessibilityElement = false
        let tint = Theme.rgb(RouteColors.body.night)
        disc.fillColor = tint.withAlphaComponent(AppConfig.accuracyHaloFillAlpha).cgColor
        disc.strokeColor = tint.withAlphaComponent(AppConfig.accuracyHaloStrokeAlpha).cgColor
        disc.lineWidth = 1
        layer.addSublayer(disc)
    }

    required init?(coder: NSCoder) { nil }

    /// Сдвиг центра — только позиция слоя; путь пересобирается, когда оси изменились
    /// (радиус, наклон, поворот карты).
    func update(center: CGPoint, north: CGVector, east: CGVector) {
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        if let shown = shownCenter, abs(shown.x - center.x) < 0.25, abs(shown.y - center.y) < 0.25 {
            // позиция та же
        } else {
            shownCenter = center
            layer.position = center
        }
        if let axes, abs(axes.north.dx - north.dx) < 0.5, abs(axes.north.dy - north.dy) < 0.5,
           abs(axes.east.dx - east.dx) < 0.5, abs(axes.east.dy - east.dy) < 0.5 {
            CATransaction.commit()
            return
        }
        axes = (north, east)
        // Единичный круг, переведённый в экран матрицей из векторов «восток» и «север».
        let unit = UIBezierPath(ovalIn: CGRect(x: -1, y: -1, width: 2, height: 2))
        unit.apply(CGAffineTransform(a: east.dx, b: east.dy, c: north.dx, d: north.dy, tx: 0, ty: 0))
        disc.path = unit.cgPath
        CATransaction.commit()
    }
}

/// Кольцо превышения: тонкая красная линия на подложке, чтобы читалась и на светлой
/// земле, и на тёмном асфальте. Без пульса; только плавное появление и погасание.
/// Сдвиг — позиция слоя, путь — при смене радиуса или наклона.
final class SpeedRingView: UIView {

    private let casing = CAShapeLayer()
    private let line = CAShapeLayer()
    private var shownCenter: CGPoint?
    private var shownShape: (radius: CGFloat, pitch: Double)?
    private var target = false

    init() {
        super.init(frame: .zero)
        isUserInteractionEnabled = false
        isAccessibilityElement = false
        isHidden = true
        alpha = 0
        for shape in [casing, line] { shape.fillColor = UIColor.clear.cgColor }
        casing.strokeColor = UIColor.white.withAlphaComponent(AppConfig.speedRingCasingAlpha).cgColor
        casing.lineWidth = AppConfig.speedRingCasingWidth
        applyColor()
        registerForTraitChanges([UITraitUserInterfaceStyle.self]) { (view: SpeedRingView, _) in view.applyColor() }
        line.lineWidth = AppConfig.speedRingLineWidth
        layer.addSublayer(casing)
        layer.addSublayer(line)
    }

    required init?(coder: NSCoder) { nil }

    /// Адаптивный danger (ночью светлее), решённый под тему вида: CGColor динамикой не следует.
    fileprivate func applyColor() {
        line.strokeColor = Theme.dangerUIColor.resolvedColor(with: traitCollection).cgColor
    }

    func update(center: CGPoint, radius: CGFloat, pitchDegrees: Double) {
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        defer { CATransaction.commit() }
        if let shown = shownCenter, abs(shown.x - center.x) < 0.25, abs(shown.y - center.y) < 0.25 {
            // позиция та же
        } else {
            shownCenter = center
            layer.position = center
        }
        if let shape = shownShape, abs(shape.radius - radius) < 0.25, abs(shape.pitch - pitchDegrees) < 0.5 { return }
        shownShape = (radius, pitchDegrees)
        let squash = CGFloat(cos(min(max(0, pitchDegrees), 89) * .pi / 180))
        let rect = CGRect(x: -radius, y: -radius * squash, width: radius * 2, height: radius * squash * 2)
        let path = UIBezierPath(ovalIn: rect).cgPath
        casing.path = path
        line.path = path
    }

    func setShown(_ on: Bool) {
        guard on != target else { return }
        target = on
        if on { isHidden = false }
        UIView.animate(withDuration: AppConfig.speedRingFadeSeconds, delay: 0,
                       options: [.beginFromCurrentState, .allowUserInteraction]) {
            self.alpha = on ? 1 : 0
        } completion: { [weak self] _ in
            if let self, !self.target { self.isHidden = true }
        }
    }
}

/// Кольцо компаса: эллипс и четыре буквы. Перерисовывается только на
/// заметной смене наклона, поворота или точки.
final class CompassRingView: UIView {

    private let ellipse = CAShapeLayer()
    private let outline = CAShapeLayer()
    /// Мягкое световое пятно на асфальте под машиной (29.F, как у Amap):
    /// радиальный градиент цвета линии маршрута внутри кольца — значок
    /// стоит на дороге, а не висит над ней. Статичный слой, перестраивается
    /// только со сменой наклона.
    private let pool = CAGradientLayer()
    private var labels: [UILabel] = []
    private var shown: (center: CGPoint, direction: Double, pitch: Double)?

    init() {
        super.init(frame: .zero)
        isUserInteractionEnabled = false
        isAccessibilityElement = false
        // Тёмная подложка кольца под светлой линией: кольцо видно и на светлой
        // земле, и на тёмном асфальте поездки.
        outline.fillColor = UIColor.clear.cgColor
        outline.strokeColor = UIColor(white: 0.1, alpha: 0.35).cgColor
        outline.lineWidth = 3
        ellipse.fillColor = UIColor.clear.cgColor
        ellipse.strokeColor = UIColor.white.withAlphaComponent(0.85).cgColor
        ellipse.lineWidth = 1.3
        pool.type = .radial
        pool.startPoint = CGPoint(x: 0.5, y: 0.5)
        pool.endPoint = CGPoint(x: 1, y: 1)
        let tint = Theme.rgb(RouteColors.body.night)
        let poolAlpha = AppConfig.compassPoolAlpha
        pool.colors = [tint.withAlphaComponent(poolAlpha).cgColor,
                       tint.withAlphaComponent(poolAlpha * 0.45).cgColor,
                       tint.withAlphaComponent(0).cgColor]
        pool.locations = [0, 0.55, 1]
        layer.addSublayer(pool)
        layer.addSublayer(outline)
        layer.addSublayer(ellipse)
        for mark in CompassRing.marks {
            let label = UILabel()
            label.text = mark.letter
            label.font = .systemFont(ofSize: AppConfig.compassLetterSize, weight: .heavy)
            // Север — синим акцентом приложения (красный на этой карте — камера).
            label.textColor = mark.isNorth ? Theme.rgb(CompassRing.northRGB) : .white
            label.shadowColor = UIColor(white: 0, alpha: 0.75)
            label.shadowOffset = CGSize(width: 0, height: 0.5)
            label.layer.shadowColor = UIColor.black.cgColor
            label.layer.shadowRadius = 1.5
            label.layer.shadowOpacity = 0.8
            label.layer.shadowOffset = .zero
            label.sizeToFit()
            // Буква неизменна, меняется только место: растр с тенью собирается
            // один раз, а не на каждом кадре, пока карта крутится (тень слоя
            // без shadowPath — внеэкранный проход композитора).
            label.layer.shouldRasterize = true
            addSubview(label)
            labels.append(label)
        }
        // Размер вида постоянный — ставится один раз, не на каждом кадре.
        let side = AppConfig.compassRadiusPoints * 2 + 24
        bounds = CGRect(x: -side / 2, y: -side / 2, width: side, height: side)
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        let scale = window?.traitCollection.displayScale ?? traitCollection.displayScale
        for label in labels { label.layer.rasterizationScale = max(1, scale) }
    }

    required init?(coder: NSCoder) { nil }

    func update(center: CGPoint, mapDirection: Double, pitchDegrees: Double) {
        if let shown, abs(shown.center.x - center.x) < 0.25, abs(shown.center.y - center.y) < 0.25,
           abs(shown.direction - mapDirection) < 0.3, abs(shown.pitch - pitchDegrees) < 0.5 { return }
        let pitchChanged = shown.map { abs($0.pitch - pitchDegrees) >= 0.5 } ?? true
        shown = (center, mapDirection, pitchDegrees)
        let geometry = CompassRing.geometry(radius: AppConfig.compassRadiusPoints, mapDirection: mapDirection,
                                            pitchDegrees: pitchDegrees)
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        layer.position = center
        if pitchChanged {
            let rect = CGRect(x: -geometry.radiusX, y: -geometry.radiusY,
                              width: geometry.radiusX * 2, height: geometry.radiusY * 2)
            ellipse.path = UIBezierPath(ovalIn: rect).cgPath
            outline.path = ellipse.path
            pool.frame = rect
        }
        // Буквы — позицией слоя, а не `center` вида: UIKit на `center`
        // пересчитывает поля и отступы (треть цены кольца на кадре, аудит
        // 26.10), а у этих букв их нет. Для вида без своей раскладки это одно
        // и то же место.
        for index in labels.indices where index < geometry.letters.count {
            labels[index].layer.position = geometry.letters[index]
        }
        CATransaction.commit()
    }
}
#endif
