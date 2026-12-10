package uz.radarmap.map

import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import kotlin.math.abs

/**
 * Чистая детерминированная политика плавного слежения камеры и курсора карты:
 * - синхронная длительность линейного хода по реальному интервалу GPS-фиксов;
 * - мёртвая зона на микродрейф GPS и дрожание курса (особенно на стоянке);
 * - непрерывность курса по кратчайшей дуге через 0°/360° без рывка на север.
 */
object CameraMotionPolicy {
    const val DEFAULT_MAX_DURATION_MS: Int = 1050
    const val DEFAULT_MIN_DURATION_MS: Int = 220
    const val DEFAULT_INITIAL_FOLLOW_MS: Int = 850

    const val MOVE_THRESHOLD_MOVING_METERS: Double = 1.5
    const val MOVE_THRESHOLD_STANDING_METERS: Double = 3.5
    const val HEADING_THRESHOLD_MOVING_DEG: Double = 2.5
    const val HEADING_THRESHOLD_STANDING_DEG: Double = 6.0
    const val ZOOM_THRESHOLD: Double = 0.025
    const val PITCH_THRESHOLD_DEG: Double = 0.4
    const val ANCHOR_Y_THRESHOLD: Double = 0.008

    const val PUCK_GLIDE_MIN_METERS: Double = 0.25
    const val PUCK_GLIDE_MAX_METERS: Double = 250.0

    /** Нормализует азимут в полуинтервал `[0.0, 360.0)`. */
    fun normalizeBearing(deg: Double): Double {
        if (!deg.isFinite()) return 0.0
        val mod = ((deg % 360.0) + 360.0) % 360.0
        return if (mod >= 360.0 || mod == 0.0) 0.0 else mod
    }

    /**
     * Кратчайшая знаковая угловая дельта от [fromDeg] к [toDeg] в диапазоне `(-180.0..180.0]`.
     * Например: `350° -> 10°` даёт `+20°`, `10° -> 350°` даёт `-20°`.
     */
    fun shortestAngleDelta(fromDeg: Double, toDeg: Double): Double {
        if (!fromDeg.isFinite() || !toDeg.isFinite()) return 0.0
        var delta = (toDeg - fromDeg) % 360.0
        if (delta > 180.0) delta -= 360.0
        if (delta <= -180.0) delta += 360.0
        return if (delta == 0.0) 0.0 else delta
    }

    /**
     * Линейная интерполяция азимута по кратчайшей дуге вокруг 0°/360°, нормализованная в `[0.0, 360.0)`.
     */
    fun interpolateBearing(fromDeg: Double, toDeg: Double, fraction: Float): Double {
        if (!fromDeg.isFinite()) return normalizeBearing(toDeg)
        if (!toDeg.isFinite()) return normalizeBearing(fromDeg)
        val t = if (fraction.isFinite()) fraction.coerceIn(0f, 1f).toDouble() else 1.0
        val delta = shortestAngleDelta(fromDeg, toDeg)
        return normalizeBearing(fromDeg + delta * t)
    }

    /**
     * Непрерывный курс рядом с [nearDeg] (аналог iOS `EngineMapPresentation.heading`).
     * Если [targetDeg] невалидный или `< 0`, удерживает [nearDeg] вместо сброса на север (`0°`).
     */
    fun continuousHeading(targetDeg: Double, nearDeg: Double): Double {
        val base = if (nearDeg.isFinite()) nearDeg else 0.0
        if (!targetDeg.isFinite() || targetDeg < 0.0) return base
        return base + shortestAngleDelta(base, targetDeg)
    }

    /**
     * Вычисляет длительность линейного хода камеры и курсора (мс):
     * - на первом размещении (`!cameraPlaced`) — `0` (мгновенная постановка без пролёта);
     * - после сброса (`lastFollowMs == null`) — `850` мс;
     * - далее — реальный интервал между фиксами, зажатый в `[minDurationMs, maxDurationMs]`.
     */
    fun computeFollowDurationMs(
        lastFollowMs: Long?,
        nowMs: Long,
        cameraPlaced: Boolean,
        maxDurationMs: Int = DEFAULT_MAX_DURATION_MS,
        minDurationMs: Int = DEFAULT_MIN_DURATION_MS,
    ): Int {
        if (!cameraPlaced) return 0
        val lo = minDurationMs.coerceAtLeast(0)
        val hi = maxDurationMs.coerceAtLeast(lo)
        if (lastFollowMs == null) return DEFAULT_INITIAL_FOLLOW_MS.coerceIn(lo, hi)
        return (nowMs - lastFollowMs).coerceIn(lo.toLong(), hi.toLong()).toInt()
    }

    /**
     * Мёртвая зона камеры слежения: отсекает микродрейф GPS и дрожание курса,
     * не перезапуская `easeCamera` на каждом тике при отсутствии реального движения.
     */
    fun shouldUpdateFollowCamera(
        prevPoint: GeoPoint?,
        nextPoint: GeoPoint,
        prevBearing: Double,
        nextBearing: Double,
        prevZoom: Double,
        nextZoom: Double,
        prevPitch: Double,
        nextPitch: Double,
        prevAnchorY: Double,
        nextAnchorY: Double,
        prevNorthUp: Boolean,
        nextNorthUp: Boolean,
        isStanding: Boolean,
    ): Boolean {
        if (prevPoint == null) return true
        if (prevNorthUp != nextNorthUp) return true

        val moveThreshold = if (isStanding) MOVE_THRESHOLD_STANDING_METERS else MOVE_THRESHOLD_MOVING_METERS
        if (GeoMath.fastDistance(prevPoint, nextPoint) >= moveThreshold) return true

        val headingThreshold = if (isStanding) HEADING_THRESHOLD_STANDING_DEG else HEADING_THRESHOLD_MOVING_DEG
        if (GeoMath.angleDifference(prevBearing, nextBearing) >= headingThreshold) return true

        if (abs(prevZoom - nextZoom) >= ZOOM_THRESHOLD) return true
        if (abs(prevPitch - nextPitch) >= PITCH_THRESHOLD_DEG) return true
        if (abs(prevAnchorY - nextAnchorY) >= ANCHOR_Y_THRESHOLD) return true

        return false
    }

    /**
     * Возвращает `true`, если курсор нужно поставить мгновенно без 60fps glide:
     * нулевая длительность, слишком малый сдвиг (`< 0.25 м`) или телепорт/рецентр (`> 250 м`).
     */
    fun shouldSkipPuckGlide(from: GeoPoint, to: GeoPoint, durationMs: Int): Boolean {
        if (durationMs <= 0 || !from.isValid || !to.isValid) return true
        val distanceMeters = GeoMath.fastDistance(from, to)
        return !distanceMeters.isFinite() ||
            distanceMeters < PUCK_GLIDE_MIN_METERS ||
            distanceMeters > PUCK_GLIDE_MAX_METERS
    }
}
