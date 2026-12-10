package uz.radarmap.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint

class CameraMotionPolicyTest {

    private val origin = GeoPoint(41.3111, 69.2797)

    @Test
    fun shortestAngleDeltaTakesShortestArcAcrossNorthAndBoundsRange() {
        assertEquals(20.0, CameraMotionPolicy.shortestAngleDelta(350.0, 10.0), 1e-6)
        assertEquals(-20.0, CameraMotionPolicy.shortestAngleDelta(10.0, 350.0), 1e-6)
        assertEquals(180.0, CameraMotionPolicy.shortestAngleDelta(0.0, 180.0), 1e-6)
        assertEquals(180.0, CameraMotionPolicy.shortestAngleDelta(180.0, 0.0), 1e-6)
        assertEquals(0.0, CameraMotionPolicy.shortestAngleDelta(0.0, 360.0), 1e-6)
        assertEquals(20.0, CameraMotionPolicy.shortestAngleDelta(710.0, 10.0), 1e-6)
        assertEquals(0.0, CameraMotionPolicy.shortestAngleDelta(Double.NaN, 90.0), 1e-6)
    }

    @Test
    fun interpolateBearingWrapsThroughZeroNot180() {
        // 350° -> 10° идёт через 0° (355°, 0°, 5°, 10°), а не через 180°
        assertEquals(350.0, CameraMotionPolicy.interpolateBearing(350.0, 10.0, 0.0f), 1e-6)
        assertEquals(355.0, CameraMotionPolicy.interpolateBearing(350.0, 10.0, 0.25f), 1e-6)
        assertEquals(0.0, CameraMotionPolicy.interpolateBearing(350.0, 10.0, 0.5f), 1e-6)
        assertEquals(5.0, CameraMotionPolicy.interpolateBearing(350.0, 10.0, 0.75f), 1e-6)
        assertEquals(10.0, CameraMotionPolicy.interpolateBearing(350.0, 10.0, 1.0f), 1e-6)

        // 10° -> 350° идёт обратно через 0° (5°, 0°, 355°, 350°)
        assertEquals(10.0, CameraMotionPolicy.interpolateBearing(10.0, 350.0, 0.0f), 1e-6)
        assertEquals(5.0, CameraMotionPolicy.interpolateBearing(10.0, 350.0, 0.25f), 1e-6)
        assertEquals(0.0, CameraMotionPolicy.interpolateBearing(10.0, 350.0, 0.5f), 1e-6)
        assertEquals(355.0, CameraMotionPolicy.interpolateBearing(10.0, 350.0, 0.75f), 1e-6)
        assertEquals(350.0, CameraMotionPolicy.interpolateBearing(10.0, 350.0, 1.0f), 1e-6)
    }

    @Test
    fun continuousHeadingStaysNearPreviousAndHoldsOnMissingCourse() {
        assertEquals(370.0, CameraMotionPolicy.continuousHeading(10.0, 350.0), 1e-6)
        assertEquals(-10.0, CameraMotionPolicy.continuousHeading(350.0, 10.0), 1e-6)
        // При потере GPS-курса (-1.0 / NaN) держим прежний курс, не дёргаем карту на север (0°)
        assertEquals(240.0, CameraMotionPolicy.continuousHeading(-1.0, 240.0), 1e-6)
        assertEquals(240.0, CameraMotionPolicy.continuousHeading(Double.NaN, 240.0), 1e-6)
    }

    @Test
    fun computeFollowDurationMsSnapsFirstFixAndClampsIntervals() {
        // Первое размещение — мгновенный snap (0 мс)
        assertEquals(0, CameraMotionPolicy.computeFollowDurationMs(lastFollowMs = null, nowMs = 1_000L, cameraPlaced = false))
        assertEquals(0, CameraMotionPolicy.computeFollowDurationMs(lastFollowMs = 200L, nowMs = 1_000L, cameraPlaced = false))

        // После сброса при уже размещённой камере — 850 мс
        assertEquals(850, CameraMotionPolicy.computeFollowDurationMs(lastFollowMs = null, nowMs = 1_000L, cameraPlaced = true))

        // Слишком частые фиксы зажимаются снизу в 220 мс
        assertEquals(220, CameraMotionPolicy.computeFollowDurationMs(lastFollowMs = 1_000L, nowMs = 1_080L, cameraPlaced = true))
        assertEquals(220, CameraMotionPolicy.computeFollowDurationMs(lastFollowMs = 1_000L, nowMs = 900L, cameraPlaced = true))

        // Нормальный интервал 800 мс проходит без искажения
        assertEquals(800, CameraMotionPolicy.computeFollowDurationMs(lastFollowMs = 1_000L, nowMs = 1_800L, cameraPlaced = true))

        // Медленный фикс или долгий фон зажимаются сверху в 1050 мс без Int-переполнения
        assertEquals(1050, CameraMotionPolicy.computeFollowDurationMs(lastFollowMs = 1_000L, nowMs = 6_000L, cameraPlaced = true))
        assertEquals(
            1050,
            CameraMotionPolicy.computeFollowDurationMs(
                lastFollowMs = 0L,
                nowMs = 10_000_000_000L,
                cameraPlaced = true,
            ),
        )
    }

    @Test
    fun shouldUpdateFollowCameraSuppressesDriftAndTriggersOnRealChanges() {
        // Первая точка всегда обновляет камеру
        assertTrue(
            CameraMotionPolicy.shouldUpdateFollowCamera(
                prevPoint = null,
                nextPoint = origin,
                prevBearing = 0.0,
                nextBearing = 0.0,
                prevZoom = 17.0,
                nextZoom = 17.0,
                prevPitch = 55.0,
                nextPitch = 55.0,
                prevAnchorY = 0.72,
                nextAnchorY = 0.72,
                prevNorthUp = false,
                nextNorthUp = false,
                isStanding = true,
            ),
        )

        // Стоячий GPS-дрейф 0.8 м и 1° (и даже 3 м / 5°) гасится мёртвой зоной
        val drift08m = GeoMath.destination(origin, 90.0, 0.8)
        assertFalse(
            CameraMotionPolicy.shouldUpdateFollowCamera(
                prevPoint = origin,
                nextPoint = drift08m,
                prevBearing = 120.0,
                nextBearing = 121.0,
                prevZoom = 17.0,
                nextZoom = 17.01,
                prevPitch = 55.0,
                nextPitch = 55.2,
                prevAnchorY = 0.72,
                nextAnchorY = 0.724,
                prevNorthUp = false,
                nextNorthUp = false,
                isStanding = true,
            ),
        )
        val drift3m = GeoMath.destination(origin, 90.0, 3.0)
        assertFalse(
            CameraMotionPolicy.shouldUpdateFollowCamera(
                prevPoint = origin,
                nextPoint = drift3m,
                prevBearing = 120.0,
                nextBearing = 125.0,
                prevZoom = 17.0,
                nextZoom = 17.0,
                prevPitch = 55.0,
                nextPitch = 55.0,
                prevAnchorY = 0.72,
                nextAnchorY = 0.72,
                prevNorthUp = false,
                nextNorthUp = false,
                isStanding = true,
            ),
        )

        // На стоянке сдвиг >= 4 м срабатывает
        val move4m = GeoMath.destination(origin, 90.0, 4.0)
        assertTrue(
            CameraMotionPolicy.shouldUpdateFollowCamera(
                prevPoint = origin,
                nextPoint = move4m,
                prevBearing = 120.0,
                nextBearing = 120.0,
                prevZoom = 17.0,
                nextZoom = 17.0,
                prevPitch = 55.0,
                nextPitch = 55.0,
                prevAnchorY = 0.72,
                nextAnchorY = 0.72,
                prevNorthUp = false,
                nextNorthUp = false,
                isStanding = true,
            ),
        )

        // На ходу сдвиг >= 2 м срабатывает
        val move2m = GeoMath.destination(origin, 0.0, 2.0)
        assertTrue(
            CameraMotionPolicy.shouldUpdateFollowCamera(
                prevPoint = origin,
                nextPoint = move2m,
                prevBearing = 120.0,
                nextBearing = 120.0,
                prevZoom = 17.0,
                nextZoom = 17.0,
                prevPitch = 55.0,
                nextPitch = 55.0,
                prevAnchorY = 0.72,
                nextAnchorY = 0.72,
                prevNorthUp = false,
                nextNorthUp = false,
                isStanding = false,
            ),
        )

        // На ходу поворот >= 3° (в том числе через 0°/360°) срабатывает; 2° — нет
        assertFalse(
            CameraMotionPolicy.shouldUpdateFollowCamera(
                prevPoint = origin,
                nextPoint = origin,
                prevBearing = 359.0,
                nextBearing = 1.0,
                prevZoom = 17.0,
                nextZoom = 17.0,
                prevPitch = 55.0,
                nextPitch = 55.0,
                prevAnchorY = 0.72,
                nextAnchorY = 0.72,
                prevNorthUp = false,
                nextNorthUp = false,
                isStanding = false,
            ),
        )
        assertTrue(
            CameraMotionPolicy.shouldUpdateFollowCamera(
                prevPoint = origin,
                nextPoint = origin,
                prevBearing = 359.0,
                nextBearing = 2.0,
                prevZoom = 17.0,
                nextZoom = 17.0,
                prevPitch = 55.0,
                nextPitch = 55.0,
                prevAnchorY = 0.72,
                nextAnchorY = 0.72,
                prevNorthUp = false,
                nextNorthUp = false,
                isStanding = false,
            ),
        )

        // Изменения zoom / pitch / anchorY / northUp пробивают мёртвую зону
        assertTrue(
            CameraMotionPolicy.shouldUpdateFollowCamera(
                prevPoint = origin, nextPoint = origin,
                prevBearing = 0.0, nextBearing = 0.0,
                prevZoom = 17.0, nextZoom = 17.03,
                prevPitch = 55.0, nextPitch = 55.0,
                prevAnchorY = 0.72, nextAnchorY = 0.72,
                prevNorthUp = false, nextNorthUp = false,
                isStanding = true,
            ),
        )
        assertTrue(
            CameraMotionPolicy.shouldUpdateFollowCamera(
                prevPoint = origin, nextPoint = origin,
                prevBearing = 0.0, nextBearing = 0.0,
                prevZoom = 17.0, nextZoom = 17.0,
                prevPitch = 55.0, nextPitch = 55.5,
                prevAnchorY = 0.72, nextAnchorY = 0.72,
                prevNorthUp = false, nextNorthUp = false,
                isStanding = true,
            ),
        )
        assertTrue(
            CameraMotionPolicy.shouldUpdateFollowCamera(
                prevPoint = origin, nextPoint = origin,
                prevBearing = 0.0, nextBearing = 0.0,
                prevZoom = 17.0, nextZoom = 17.0,
                prevPitch = 55.0, nextPitch = 55.0,
                prevAnchorY = 0.72, nextAnchorY = 0.73,
                prevNorthUp = false, nextNorthUp = false,
                isStanding = true,
            ),
        )
        assertTrue(
            CameraMotionPolicy.shouldUpdateFollowCamera(
                prevPoint = origin, nextPoint = origin,
                prevBearing = 0.0, nextBearing = 0.0,
                prevZoom = 17.0, nextZoom = 17.0,
                prevPitch = 55.0, nextPitch = 55.0,
                prevAnchorY = 0.72, nextAnchorY = 0.72,
                prevNorthUp = false, nextNorthUp = true,
                isStanding = true,
            ),
        )
    }

    @Test
    fun shouldSkipPuckGlideHandlesZeroDurationTinyAndHugeJumps() {
        val step15m = GeoMath.destination(origin, 45.0, 15.0)
        val tiny01m = GeoMath.destination(origin, 45.0, 0.1)
        val jump300m = GeoMath.destination(origin, 45.0, 300.0)

        // Обычный шаг езды 15 м за 900 мс — плавный glide!
        assertFalse(CameraMotionPolicy.shouldSkipPuckGlide(origin, step15m, durationMs = 900))

        // Нулевая длительность -> пропуск (мгновенная постановка)
        assertTrue(CameraMotionPolicy.shouldSkipPuckGlide(origin, step15m, durationMs = 0))
        assertTrue(CameraMotionPolicy.shouldSkipPuckGlide(origin, step15m, durationMs = -10))

        // Слишком маленький сдвиг (< 0.25 м) -> пропуск
        assertTrue(CameraMotionPolicy.shouldSkipPuckGlide(origin, tiny01m, durationMs = 900))

        // Слишком большой скачок (> 250 м, например выход из тоннеля / рецентр) -> пропуск
        assertTrue(CameraMotionPolicy.shouldSkipPuckGlide(origin, jump300m, durationMs = 900))
    }
}
