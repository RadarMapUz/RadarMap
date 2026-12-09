package uz.radarmap.domain

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

/** Географическая координата (чистая замена `CLLocationCoordinate2D` в JVM-домене). */
data class GeoPoint(
    val lat: Double,
    val lon: Double,
) {
    val isValid: Boolean
        get() = lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0
}

/**
 * Проекция Web Mercator в шкале `MKMapPoint` (мир = 2^28 = 268_435_456.0 единиц, y растёт на юг).
 * Сохраняет 1:1 численную эквивалентность с iOS `LimitIndex` / `RouteIndex` без зависимости от MapKit.
 */
data class MercatorPoint(
    val x: Double,
    val y: Double,
) {
    fun toGeoPoint(): GeoPoint {
        val lon = (x / WORLD_SIZE) * 360.0 - 180.0
        val mercY = PI * (1.0 - 2.0 * (y / WORLD_SIZE))
        val lat = atan(sinh(mercY)) * 180.0 / PI
        return GeoPoint(lat = lat, lon = lon)
    }

    fun distanceMetersTo(other: MercatorPoint): Double {
        val a = toGeoPoint()
        val b = other.toGeoPoint()
        return GeoMath.fastDistance(a.lat, a.lon, b.lat, b.lon)
    }

    companion object {
        const val WORLD_SIZE: Double = 268_435_456.0 // 2^28, как MKMapSizeWorld
        private const val EARTH_CIRCUMFERENCE_METERS: Double = 40_075_016.68557849
        private const val MAX_LAT: Double = 85.05112878

        fun from(point: GeoPoint): MercatorPoint = from(point.lat, point.lon)

        fun from(lat: Double, lon: Double): MercatorPoint {
            val clampedLat = lat.coerceIn(-MAX_LAT, MAX_LAT)
            val rad = clampedLat * PI / 180.0
            val x = ((lon + 180.0) / 360.0) * WORLD_SIZE
            val y = ((1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0) * WORLD_SIZE
            return MercatorPoint(x, y)
        }

        /** Метров в одной единице `MercatorPoint` на широте [lat] (аналог `MKMetersPerMapPointAtLatitude`). */
        fun metersPerPointAtLatitude(lat: Double): Double =
            (EARTH_CIRCUMFERENCE_METERS * cos(lat * PI / 180.0)) / WORLD_SIZE

        /** Единиц `MercatorPoint` в одном метре на широте [lat] (аналог `MKMapPointsPerMeterAtLatitude`). */
        fun pointsPerMeterAtLatitude(lat: Double): Double =
            1.0 / metersPerPointAtLatitude(lat)
    }
}

/**
 * Геодезическая и плоская математика (зеркало `RadarMap/Support/GeoMath.swift`).
 */
object GeoMath {
    private const val EARTH_RADIUS_METERS = 6_371_000.0
    const val METERS_PER_DEGREE_LAT = 111_320.0

    /** Азимут (0..<360°, 0 = север) из [from] в [to]. */
    fun bearing(from: GeoPoint, to: GeoPoint): Double =
        bearing(from.lat, from.lon, to.lat, to.lon)

    fun bearing(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): Double {
        val lat1 = fromLat * PI / 180.0
        val lat2 = toLat * PI / 180.0
        val dLon = (toLon - fromLon) * PI / 180.0
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        val deg = (atan2(y, x) * 180.0 / PI + 360.0) % 360.0
        return if (deg < 0) deg + 360.0 else deg
    }

    /** Минимальная угловая разница между двумя азимутами (0..180°). */
    fun angleDifference(a: Double, b: Double): Double {
        val d = abs(a - b) % 360.0
        return if (d > 180.0) 360.0 - d else d
    }

    /** Знаковая разница угла в диапазоне (-180, 180]. */
    fun signedAngleDifference(deltaDegrees: Double): Double {
        var d = ((deltaDegrees + 180.0) % 360.0)
        if (d < 0) d += 360.0
        return d - 180.0
    }

    /** Отклонение курса (0..360°) от недирекционной оси дороги (0..180°): 0..90°. */
    fun axisDifference(course: Double, axis: Double): Double {
        var modCourse = course % 180.0
        if (modCourse < 0) modCourse += 180.0
        val d = abs(modCourse - axis)
        return minOf(d, 180.0 - d)
    }

    /** Быстрая дистанция (метры) — equirectangular-приближение (<0.5% погрешность по стране). */
    fun fastDistance(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val dLat = (bLat - aLat) * METERS_PER_DEGREE_LAT
        val dLon = (bLon - aLon) * METERS_PER_DEGREE_LAT * cos(aLat * PI / 180.0)
        return sqrt(dLat * dLat + dLon * dLon)
    }

    fun fastDistance(a: GeoPoint, b: GeoPoint): Double =
        fastDistance(a.lat, a.lon, b.lat, b.lon)

    /** Точка на расстоянии [distanceMeters] по азимуту [bearingDeg] от [from]. */
    fun destination(from: GeoPoint, bearingDeg: Double, distanceMeters: Double): GeoPoint {
        val delta = distanceMeters / EARTH_RADIUS_METERS
        val theta = bearingDeg * PI / 180.0
        val phi1 = from.lat * PI / 180.0
        val lambda1 = from.lon * PI / 180.0
        val phi2 = asin(sin(phi1) * cos(delta) + cos(phi1) * sin(delta) * cos(theta))
        val lambda2 = lambda1 + atan2(
            sin(theta) * sin(delta) * cos(phi1),
            cos(delta) - sin(phi1) * sin(phi2),
        )
        return GeoPoint(phi2 * 180.0 / PI, lambda2 * 180.0 / PI)
    }
}
