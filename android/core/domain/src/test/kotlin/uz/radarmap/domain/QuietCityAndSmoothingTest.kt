package uz.radarmap.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class QuietCityAndSmoothingTest {

    // ==================== CameraBeepPolicy ====================

    @Test
    fun withinLimitNeverBeepsInAnyModeOrLevel() {
        val modes = listOf(AlertPolicy.VoiceMode.SMART, AlertPolicy.VoiceMode.ALWAYS, AlertPolicy.VoiceMode.OFF)
        val levels = listOf(1, 2, 3)
        val overs = listOf(null, -10.0, 0.0, 2.0, 5.0) // <= tolerance (5.0)

        for (mode in modes) {
            for (level in levels) {
                for (over in overs) {
                    for (isSudden in listOf(false, true)) {
                        val plan = VoiceDirector.decide(
                            VoiceDirector.Situation(
                                mode = mode,
                                isSudden = isSudden,
                                overKmh = over,
                                limitKmh = 60,
                                toleranceKmh = 5.0,
                            ),
                        )
                        assertFalse(
                            CameraBeepPolicy.shouldBeep(
                                mode = mode,
                                firedLevel = level,
                                voicePlan = plan,
                                isSudden = isSudden,
                                overKmh = over,
                                toleranceKmh = 5.0,
                                decelerationKmhPerSec = 0.0,
                            ),
                            "Expected NO beep within limit: mode=$mode level=$level over=$over sudden=$isSudden",
                        )
                    }
                }
            }
        }
    }

    @Test
    fun speedingWithoutBrakingEscalatesWithBeepsOnL1L2L3() {
        for (mode in AlertPolicy.VoiceMode.entries) {
            val plan = VoiceDirector.decide(
                VoiceDirector.Situation(
                    mode = mode,
                    overKmh = 12.0,
                    limitKmh = 60,
                    toleranceKmh = 5.0,
                ),
            )
            for (level in listOf(1, 2, 3)) {
                assertTrue(
                    CameraBeepPolicy.shouldBeep(
                        mode = mode,
                        firedLevel = level,
                        voicePlan = plan,
                        isSudden = false,
                        overKmh = 12.0,
                        toleranceKmh = 5.0,
                        decelerationKmhPerSec = 0.0,
                    ),
                    "Expected urgent beep when speeding without braking: mode=$mode level=$level",
                )
            }
        }
    }

    @Test
    fun speedingOnL1ThenSlowedIntoLimitSilencesL2AndL3() {
        val urgentPlan = VoiceDirector.Plan(voice = VoiceDirector.Voice.URGENT, speaksLimit = true)
        assertTrue(
            CameraBeepPolicy.shouldBeep(
                mode = AlertPolicy.VoiceMode.SMART,
                firedLevel = 1,
                voicePlan = urgentPlan,
                isSudden = false,
                overKmh = 12.0,
                toleranceKmh = 5.0,
                decelerationKmhPerSec = 0.0,
            ),
        )
        // Водитель сбросил скорость до +3 км/ч (в допуске +5 км/ч) на L2 и L3 -> полная тишина
        assertFalse(
            CameraBeepPolicy.shouldBeep(
                mode = AlertPolicy.VoiceMode.SMART,
                firedLevel = 2,
                voicePlan = VoiceDirector.Plan.SILENT,
                isSudden = false,
                overKmh = 3.0,
                toleranceKmh = 5.0,
                decelerationKmhPerSec = 0.0,
            ),
        )
        assertFalse(
            CameraBeepPolicy.shouldBeep(
                mode = AlertPolicy.VoiceMode.SMART,
                firedLevel = 3,
                voicePlan = VoiceDirector.Plan.SILENT,
                isSudden = false,
                overKmh = 3.0,
                toleranceKmh = 5.0,
                decelerationKmhPerSec = 0.0,
            ),
        )
    }

    @Test
    fun brakingAwareEscalationOnL2AndL3() {
        val plan = VoiceDirector.Plan(voice = VoiceDirector.Voice.URGENT, speaksLimit = true)

        // L2: +10 км/ч (<= tol 5 + 8 = 13) и активное торможение 4.5 км/ч/с (>= 3.5) -> не надоедаем бипом
        assertFalse(
            CameraBeepPolicy.shouldBeep(
                mode = AlertPolicy.VoiceMode.SMART,
                firedLevel = 2,
                voicePlan = plan,
                isSudden = false,
                overKmh = 10.0,
                toleranceKmh = 5.0,
                decelerationKmhPerSec = 4.5,
            ),
        )

        // L2: тормозит слишком слабо (2.0 < 3.5) -> бип!
        assertTrue(
            CameraBeepPolicy.shouldBeep(
                mode = AlertPolicy.VoiceMode.SMART,
                firedLevel = 2,
                voicePlan = plan,
                isSudden = false,
                overKmh = 10.0,
                toleranceKmh = 5.0,
                decelerationKmhPerSec = 2.0,
            ),
        )

        // L2: даже при 4.5 км/ч/с, но слишком далеко от лимита (+16 > 5 + 8 = 13) -> бип!
        assertTrue(
            CameraBeepPolicy.shouldBeep(
                mode = AlertPolicy.VoiceMode.SMART,
                firedLevel = 2,
                voicePlan = plan,
                isSudden = false,
                overKmh = 16.0,
                toleranceKmh = 5.0,
                decelerationKmhPerSec = 4.5,
            ),
        )

        // L3: +12 км/ч прямо перед камерой без жёсткого торможения -> срочный бип!
        assertTrue(
            CameraBeepPolicy.shouldBeep(
                mode = AlertPolicy.VoiceMode.SMART,
                firedLevel = 3,
                voicePlan = plan,
                isSudden = false,
                overKmh = 12.0,
                toleranceKmh = 5.0,
                decelerationKmhPerSec = 4.0,
            ),
        )

        // L3: жёсткое торможение >= 5.0 прямо на границе допуска (+7 <= 5 + 3 = 8) -> тихо
        assertFalse(
            CameraBeepPolicy.shouldBeep(
                mode = AlertPolicy.VoiceMode.SMART,
                firedLevel = 3,
                voicePlan = plan,
                isSudden = false,
                overKmh = 7.0,
                toleranceKmh = 5.0,
                decelerationKmhPerSec = 5.5,
            ),
        )

        // L3: даже жёсткое торможение 6.0, но всё ещё +9 (> 5 + 3 = 8) прямо перед камерой -> бип!
        assertTrue(
            CameraBeepPolicy.shouldBeep(
                mode = AlertPolicy.VoiceMode.SMART,
                firedLevel = 3,
                voicePlan = plan,
                isSudden = false,
                overKmh = 9.0,
                toleranceKmh = 5.0,
                decelerationKmhPerSec = 6.0,
            ),
        )
    }

    @Test
    fun vibrationFiresOnceOnL1InLimitAndEscalatesOnlyOnOverspeedOrSudden() {
        val silent = VoiceDirector.Plan.SILENT
        val urgent = VoiceDirector.Plan(voice = VoiceDirector.Voice.URGENT, speaksLimit = true)

        // L1: всегда тихий тактильный сигнал (не трогает музыку)
        assertTrue(CameraBeepPolicy.shouldVibrate(AlertPolicy.VoiceMode.SMART, 1, silent, exceedsLimit = false, isSudden = false))
        assertTrue(CameraBeepPolicy.shouldVibrate(AlertPolicy.VoiceMode.SMART, 1, urgent, exceedsLimit = true, isSudden = false))

        // L2/L3 в лимите для обычной камеры: НЕ жужжим трижды!
        assertFalse(CameraBeepPolicy.shouldVibrate(AlertPolicy.VoiceMode.SMART, 2, silent, exceedsLimit = false, isSudden = false))
        assertFalse(CameraBeepPolicy.shouldVibrate(AlertPolicy.VoiceMode.SMART, 3, silent, exceedsLimit = false, isSudden = false))

        // L2/L3 при превышении или внезапной треноге/ДПС -> вибрируем
        assertTrue(CameraBeepPolicy.shouldVibrate(AlertPolicy.VoiceMode.SMART, 2, urgent, exceedsLimit = true, isSudden = false))
        assertTrue(CameraBeepPolicy.shouldVibrate(AlertPolicy.VoiceMode.SMART, 3, urgent, exceedsLimit = false, isSudden = true))
        assertFalse(CameraBeepPolicy.shouldVibrate(AlertPolicy.VoiceMode.SMART, 0, urgent, exceedsLimit = true, isSudden = true))
    }

    // ==================== SpeedDecelerationTracker ====================

    @Test
    fun decelerationTrackerComputesBrakingConstantAcceleratingAndWindowExpiry() {
        val tracker = SpeedDecelerationTracker()

        // Мало данных / короткое окно < 0.8 с -> 0.0
        tracker.record(75.0, 100.0)
        assertEquals(0.0, tracker.decelerationKmhPerSec(100.0), 1e-6)
        tracker.record(70.0, 100.5)
        assertEquals(0.0, tracker.decelerationKmhPerSec(100.5), 1e-6)

        // Торможение с 75 до 60 км/ч за 3 с -> ~5.0 км/ч/с
        tracker.reset()
        tracker.record(75.0, 200.0)
        tracker.record(70.0, 201.0)
        tracker.record(65.0, 202.0)
        tracker.record(60.0, 203.0)
        assertEquals(5.0, tracker.decelerationKmhPerSec(203.0), 1e-6)

        // Постоянная скорость за следующие 3 с вытесняет старое торможение -> 0.0
        tracker.record(60.0, 204.0)
        tracker.record(60.0, 205.0)
        tracker.record(60.0, 206.0)
        assertEquals(0.0, tracker.decelerationKmhPerSec(206.0), 1e-6)

        // Разгон -> 0.0 (никогда не отрицательно)
        tracker.reset()
        tracker.record(50.0, 300.0)
        tracker.record(56.0, 301.0)
        tracker.record(62.0, 302.0)
        tracker.record(68.0, 303.0)
        assertEquals(0.0, tracker.decelerationKmhPerSec(303.0), 1e-6)

        // Устаревшие сэмплы (> 3 с назад) не дают ложного торможения
        tracker.reset()
        tracker.record(80.0, 400.0)
        tracker.record(60.0, 402.0)
        assertEquals(10.0, tracker.decelerationKmhPerSec(402.0), 1e-6)
        assertEquals(0.0, tracker.decelerationKmhPerSec(406.0), 1e-6)
    }

    // ==================== HeadingSmoother ====================

    @Test
    fun headingSmootherFreezesAtStopDampsLowSpeedWobbleWrapsNorthAndSnapsTurns() {
        val smoother = HeadingSmoother()
        assertEquals(-1.0, smoother.smoothedCourse, 1e-6)
        assertEquals(-1.0, smoother.update(-1.0, speedKmh = 30.0, isStopped = false), 1e-6)

        // Инициализация первым валидным курсом
        assertEquals(90.0, smoother.update(90.0, speedKmh = 15.0, isStopped = false), 1e-6)

        // Стоянка или ползание (< 6 км/ч) полностью замораживают курс даже при перевороте GPS на 180°
        assertEquals(90.0, smoother.update(270.0, speedKmh = 0.0, isStopped = true), 1e-6)
        assertEquals(90.0, smoother.update(180.0, speedKmh = 4.5, isStopped = false), 1e-6)

        // Мёртвая зона ±2° на малых скоростях (< 25 км/ч) убирает микродрожь
        assertEquals(90.0, smoother.update(91.5, speedKmh = 18.0, isStopped = false), 1e-6)
        assertEquals(90.0, smoother.update(88.6, speedKmh = 18.0, isStopped = false), 1e-6)

        // Болтанка ±12° на 15 км/ч (raw GPS) сильно демпфируется (отклонение < 3.5° от 90°)
        val wobbleSequence = listOf(102.0, 78.0, 102.0, 78.0, 102.0, 78.0)
        for (raw in wobbleSequence) {
            val out = smoother.update(raw, speedKmh = 15.0, isStopped = false, isSnappedToRoad = false)
            assertTrue(
                GeoMath.angleDifference(out, 90.0) < 3.5,
                "Expected low-speed wobble damped near 90°, got $out",
            )
        }

        // Переход через 0°/360° (355° <-> 5°) строго по кратчайшей дуге
        smoother.reset()
        assertEquals(355.0, smoother.update(355.0, speedKmh = 40.0, isStopped = false), 1e-6)
        val towardFive = smoother.update(5.0, speedKmh = 40.0, isStopped = false, isSnappedToRoad = false)
        // delta = +10°, alpha = 0.36 -> 355 + 3.6 = 358.6° (через север, а не через юг 180°!)
        assertEquals(358.6, towardFive, 1e-6)
        val crossedNorth = smoother.update(5.0, speedKmh = 40.0, isStopped = false, isSnappedToRoad = false)
        // delta = +6.4°, alpha = 0.36 -> (358.6 + 2.304) % 360 = 0.904°
        assertEquals(0.904, crossedNorth, 1e-3)

        // Обратный переход 5° -> 355° тоже по кратчайшей дуге
        smoother.reset()
        smoother.update(5.0, speedKmh = 40.0, isStopped = false)
        val toward355 = smoother.update(355.0, speedKmh = 40.0, isStopped = false, isSnappedToRoad = false)
        // delta = -10°, alpha = 0.36 -> 1.4°
        assertEquals(1.4, toward355, 1e-6)

        // Реальный поворот 90° на перекрёстке (0° -> 90°) быстро догоняется (alpha = 0.65)
        smoother.reset()
        smoother.update(0.0, speedKmh = 18.0, isStopped = false)
        val turnTick1 = smoother.update(90.0, speedKmh = 18.0, isStopped = false, isSnappedToRoad = true)
        assertEquals(58.5, turnTick1, 1e-6)
        val turnTick2 = smoother.update(90.0, speedKmh = 18.0, isStopped = false, isSnappedToRoad = true)
        val turnTick3 = smoother.update(90.0, speedKmh = 18.0, isStopped = false, isSnappedToRoad = true)
        assertTrue(turnTick2 > turnTick1)
        assertTrue(turnTick3 > 75.0, "Expected rapid convergence on 90° turn, got $turnTick3")
    }

    // ==================== DisplayPositionSmoother ====================

    @Test
    fun displayPositionSmootherBlendsSnapEngageDisengageTeleportsAndHoldsStopAnchor() {
        val smoother = DisplayPositionSmoother()
        val p0 = GeoPoint(41.3100, 69.2800)

        // Fix 0: едем без прижима -> точная координата
        val d0 = smoother.update(raw = p0, snapped = null, isStopped = false)
        assertEquals(p0, d0)

        // Fix 1: прижим к дороге включается на 20 м восточнее — НЕ прыгаем мгновенно на 20 м!
        val p1 = GeoMath.destination(p0, bearingDeg = 0.0, distanceMeters = 10.0)
        val s1 = GeoMath.destination(p1, bearingDeg = 90.0, distanceMeters = 20.0)
        val d1 = smoother.update(raw = p1, snapped = s1, isStopped = false)
        val lateralAfter1 = GeoMath.fastDistance(p1, d1)
        assertTrue(
            lateralAfter1 in 5.0..9.0,
            "Expected gentle ~7m lateral step instead of 20m jump, got ${lateralAfter1}m",
        )

        // Fix 2 & 3: плавно подтягивается ближе к прижатой дороге
        val p2 = GeoMath.destination(p1, bearingDeg = 0.0, distanceMeters = 10.0)
        val s2 = GeoMath.destination(p2, bearingDeg = 90.0, distanceMeters = 20.0)
        val d2 = smoother.update(raw = p2, snapped = s2, isStopped = false)
        val lateralAfter2 = GeoMath.fastDistance(p2, d2)

        val p3 = GeoMath.destination(p2, bearingDeg = 0.0, distanceMeters = 10.0)
        val s3 = GeoMath.destination(p3, bearingDeg = 90.0, distanceMeters = 20.0)
        val d3 = smoother.update(raw = p3, snapped = s3, isStopped = false)
        val lateralAfter3 = GeoMath.fastDistance(p3, d3)

        assertTrue(lateralAfter2 > lateralAfter1 && lateralAfter3 > lateralAfter2)
        assertTrue(lateralAfter3 in 12.0..17.0, "Expected ~14.5m after 3 fixes, got ${lateralAfter3}m")

        // Доводим до полного прижима, затем выключаем прижим (перекрёсток) -> плавный откат без 20 м рывка
        var curRaw = p3
        repeat(10) {
            curRaw = GeoMath.destination(curRaw, bearingDeg = 0.0, distanceMeters = 10.0)
            val snapped = GeoMath.destination(curRaw, bearingDeg = 90.0, distanceMeters = 20.0)
            smoother.update(raw = curRaw, snapped = snapped, isStopped = false)
        }
        val disengageRaw = GeoMath.destination(curRaw, bearingDeg = 0.0, distanceMeters = 10.0)
        val dDisengage1 = smoother.update(raw = disengageRaw, snapped = null, isStopped = false)
        val remAfterDisengage1 = GeoMath.fastDistance(disengageRaw, dDisengage1)
        assertTrue(
            remAfterDisengage1 in 10.0..15.0,
            "Expected smooth decay from ~20m to ~13m on snap disengage, got ${remAfterDisengage1}m",
        )
        val dDisengage2 = smoother.update(raw = disengageRaw, snapped = null, isStopped = false)
        assertTrue(GeoMath.fastDistance(disengageRaw, dDisengage2) < remAfterDisengage1)

        // Стоянка (светофор): удерживает якорь даже при дрейфе GPS на 10 м и мигании road-snap
        val stopAnchor = smoother.update(raw = disengageRaw, snapped = null, isStopped = true)
        val driftedRaw = GeoMath.destination(disengageRaw, bearingDeg = 135.0, distanceMeters = 10.0)
        val driftedSnap = GeoMath.destination(driftedRaw, bearingDeg = 90.0, distanceMeters = 12.0)
        val stillHeld1 = smoother.update(raw = driftedRaw, snapped = driftedSnap, isStopped = true)
        val stillHeld2 = smoother.update(raw = driftedRaw, snapped = null, isStopped = true)
        assertEquals(stopAnchor, stillHeld1)
        assertEquals(stopAnchor, stillHeld2)

        // Телепорт > 60 м (например, 120 м после выезда из тоннеля) -> мгновенный переход на новую точку
        val teleportRaw = GeoMath.destination(disengageRaw, bearingDeg = 0.0, distanceMeters = 120.0)
        val teleportSnap = GeoMath.destination(teleportRaw, bearingDeg = 90.0, distanceMeters = 15.0)
        val afterTeleport = smoother.update(raw = teleportRaw, snapped = teleportSnap, isStopped = false)
        assertTrue(
            abs(afterTeleport.lat - teleportSnap.lat) < 1e-9 && abs(afterTeleport.lon - teleportSnap.lon) < 1e-9,
            "Expected immediate jump on > 60m teleport",
        )
    }
}
