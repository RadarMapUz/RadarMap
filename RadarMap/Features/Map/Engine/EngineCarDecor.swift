//
//  EngineCarDecor.swift
//  RadarMap
//
//  Что рисуется у значка «я» в поездке (29.B): ореол точности, кольцо
//  превышения и знак смены лимита впереди («200 м · 40») слева от машины.
//  Кольца компаса N/E/S/W нет с 10.12 — ни в машине, ни на телефоне.
//
//  Всё — виды поверх карты, как сама стрелка (правило аудита 11.10: ничего
//  на тике в источники стиля). Знак перерисовывается картинкой только на
//  смене цифр.
//

#if canImport(MapLibre)
import CoreLocation
import MapLibre
import SwiftUI
import UIKit

@MainActor
final class EngineCarDecor {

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
    func layout(at point: CGPoint, coordinate: CLLocationCoordinate2D, accuracyMeters: Double,
                speedOver: Bool?, cursorSize: CGSize, cameraPitch: Double,
                limit: LimitAhead.Notice?, visible: Bool, in view: MLNMapView) {
        layoutHalo(at: point, coordinate: coordinate, accuracyMeters: accuracyMeters, visible: visible, in: view)
        let ringRadius = layoutSpeedRing(at: point, over: speedOver, cursorSize: cursorSize, pitch: cameraPitch,
                                         visible: visible, in: view)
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

#endif
