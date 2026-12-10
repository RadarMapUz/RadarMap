package uz.radarmap.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AutoStartPolicyTest {

    // ==================== AutoStartPolicy.evaluateMotionStart ====================

    @Test
    fun passengerAlwaysIgnoredAcrossAllModesAndCarStates() {
        for (mode in AutoStartPolicy.Mode.entries) {
            for (recognized in listOf(false, true)) {
                for (ownConfigured in listOf(false, true)) {
                    val decision = AutoStartPolicy.evaluateMotionStart(
                        mode = mode,
                        recognizedCar = recognized,
                        isPassenger = true,
                        ownCarConfigured = ownConfigured,
                    )
                    assertEquals(
                        AutoStartPolicy.Decision.Ignore,
                        decision,
                        "Expected Ignore for passenger in mode=$mode recognized=$recognized own=$ownConfigured",
                    )
                }
            }
        }
    }

    @Test
    fun manualAndCarOnlyAlwaysIgnoreMotionTriggers() {
        for (mode in listOf(AutoStartPolicy.Mode.MANUAL, AutoStartPolicy.Mode.CAR_ONLY)) {
            for (recognized in listOf(false, true)) {
                for (ownConfigured in listOf(false, true)) {
                    assertEquals(
                        AutoStartPolicy.Decision.Ignore,
                        AutoStartPolicy.evaluateMotionStart(
                            mode = mode,
                            recognizedCar = recognized,
                            isPassenger = false,
                            ownCarConfigured = ownConfigured,
                        ),
                    )
                }
            }
        }
    }

    @Test
    fun smartModeMatrixCoversAllCombinations() {
        assertEquals(
            AutoStartPolicy.Decision.StartImmediately,
            AutoStartPolicy.evaluateMotionStart(
                mode = AutoStartPolicy.Mode.SMART,
                recognizedCar = true,
                isPassenger = false,
                ownCarConfigured = true,
            ),
        )
        assertEquals(
            AutoStartPolicy.Decision.StartImmediately,
            AutoStartPolicy.evaluateMotionStart(
                mode = AutoStartPolicy.Mode.SMART,
                recognizedCar = true,
                isPassenger = false,
                ownCarConfigured = false,
            ),
        )
        assertEquals(
            AutoStartPolicy.Decision.CountdownThenAutoStart(AutoStartPolicy.DEFAULT_CONFIRM_SECONDS),
            AutoStartPolicy.evaluateMotionStart(
                mode = AutoStartPolicy.Mode.SMART,
                recognizedCar = false,
                isPassenger = false,
                ownCarConfigured = false,
            ),
        )
        assertEquals(
            AutoStartPolicy.Decision.AskOnly,
            AutoStartPolicy.evaluateMotionStart(
                mode = AutoStartPolicy.Mode.SMART,
                recognizedCar = false,
                isPassenger = false,
                ownCarConfigured = true,
            ),
        )
    }

    @Test
    fun autoModeMatrixCoversAllCombinations() {
        assertEquals(
            AutoStartPolicy.Decision.StartImmediately,
            AutoStartPolicy.evaluateMotionStart(
                mode = AutoStartPolicy.Mode.AUTO,
                recognizedCar = true,
                isPassenger = false,
                ownCarConfigured = true,
            ),
        )
        assertEquals(
            AutoStartPolicy.Decision.StartImmediately,
            AutoStartPolicy.evaluateMotionStart(
                mode = AutoStartPolicy.Mode.AUTO,
                recognizedCar = true,
                isPassenger = false,
                ownCarConfigured = false,
            ),
        )
        assertEquals(
            AutoStartPolicy.Decision.StartWithPassengerOption,
            AutoStartPolicy.evaluateMotionStart(
                mode = AutoStartPolicy.Mode.AUTO,
                recognizedCar = false,
                isPassenger = false,
                ownCarConfigured = false,
            ),
        )
        assertEquals(
            AutoStartPolicy.Decision.CountdownThenAutoStart(AutoStartPolicy.DEFAULT_CONFIRM_SECONDS),
            AutoStartPolicy.evaluateMotionStart(
                mode = AutoStartPolicy.Mode.AUTO,
                recognizedCar = false,
                isPassenger = false,
                ownCarConfigured = true,
            ),
        )
    }

    // ==================== AutoStartPolicy.shouldCommitAfterCountdown ====================

    @Test
    fun shouldCommitAfterCountdownRespectsMotionSpeedAndPassengerFlags() {
        assertTrue(
            AutoStartPolicy.shouldCommitAfterCountdown(
                inVehicle = true,
                walking = false,
                recentSpeedKmh = 0.0,
                isPassenger = false,
            ),
        )
        assertTrue(
            AutoStartPolicy.shouldCommitAfterCountdown(
                inVehicle = false,
                walking = false,
                recentSpeedKmh = 25.0,
                isPassenger = false,
            ),
        )
        assertTrue(
            AutoStartPolicy.shouldCommitAfterCountdown(
                inVehicle = false,
                walking = false,
                recentSpeedKmh = AutoStartPolicy.SPEED_CONFIRM_CONTINUE_KMH,
                isPassenger = false,
            ),
        )
        assertFalse(
            AutoStartPolicy.shouldCommitAfterCountdown(
                inVehicle = false,
                walking = false,
                recentSpeedKmh = 4.0,
                isPassenger = false,
            ),
        )
        assertFalse(
            AutoStartPolicy.shouldCommitAfterCountdown(
                inVehicle = true,
                walking = true,
                recentSpeedKmh = 30.0,
                isPassenger = false,
            ),
        )
        assertFalse(
            AutoStartPolicy.shouldCommitAfterCountdown(
                inVehicle = true,
                walking = false,
                recentSpeedKmh = 50.0,
                isPassenger = true,
            ),
        )
    }

    // ==================== CarLinkPolicy ====================

    @Test
    fun looksLikeHeadphonesFiltersEarbudsAndAllowsCarStereos() {
        val headphones = listOf(
            "AirPods Pro",
            "Samsung Galaxy Buds2 Pro",
            "JBL Tune 510BT",
            "JBL Live Pro 2",
            "HUAWEI FreeBuds 5i",
            "Sony WH-1000XM5",
            "WF-1000XM4",
            "Beats Studio",
            "Powerbeats Pro",
            "Pixel Buds A-Series",
            "Nothing Ear (2)",
            "Marshall Major IV",
            "Redmi Buds 4",
            "Xiaomi Buds 3",
            "Mi True Wireless",
            "AirDots 3",
            "Soundcore Liberty 4",
            "Bose QuietComfort 45",
            "Jabra Elite 7",
            "Мои наушники",
            "BT Headset",
        )
        for (name in headphones) {
            assertTrue(CarLinkPolicy.looksLikeHeadphones(name), "Expected headphones match for '$name'")
        }

        val carStereos = listOf(
            "Chevrolet Cobalt",
            "BYD Song Plus",
            "CAR-BT",
            "FM-01",
            "Pioneer MVH-S320BT",
            "KIA K5",
            "Malibu 2",
            "MyLink",
            "Teyes CC3",
            "",
        )
        for (name in carStereos) {
            assertFalse(CarLinkPolicy.looksLikeHeadphones(name), "Did not expect headphones match for '$name'")
        }
    }

    @Test
    fun isRecognizedCarMatchesConfiguredClassAndNonHeadphoneLearnedNames() {
        // Explicit configured address (case-insensitive)
        assertTrue(
            CarLinkPolicy.isRecognizedCar(
                deviceAddress = "aa:bb:cc:dd:ee:ff",
                deviceName = "AirPods Pro",
                isCarAudioClass = false,
                configuredIds = setOf("AA:BB:CC:DD:EE:FF"),
                configuredNames = emptySet(),
                learnedNames = emptySet(),
            ),
        )

        // Explicit configured name
        assertTrue(
            CarLinkPolicy.isRecognizedCar(
                deviceAddress = "11:22:33:44:55:66",
                deviceName = "Chevrolet Cobalt",
                isCarAudioClass = false,
                configuredIds = emptySet(),
                configuredNames = setOf("chevrolet cobalt"),
                learnedNames = emptySet(),
            ),
        )

        // Bluetooth CAR_AUDIO device class
        assertTrue(
            CarLinkPolicy.isRecognizedCar(
                deviceAddress = "11:22:33:44:55:66",
                deviceName = "BYD Song",
                isCarAudioClass = true,
                configuredIds = emptySet(),
                configuredNames = emptySet(),
                learnedNames = emptySet(),
            ),
        )

        // Learned non-headphone stereo name
        assertTrue(
            CarLinkPolicy.isRecognizedCar(
                deviceAddress = null,
                deviceName = "FM-01",
                isCarAudioClass = false,
                configuredIds = emptySet(),
                configuredNames = emptySet(),
                learnedNames = setOf("FM-01"),
            ),
        )

        // Learned name that looks like headphones must still be rejected
        assertFalse(
            CarLinkPolicy.isRecognizedCar(
                deviceAddress = null,
                deviceName = "Galaxy Buds Pro",
                isCarAudioClass = false,
                configuredIds = emptySet(),
                configuredNames = emptySet(),
                learnedNames = setOf("Galaxy Buds Pro"),
            ),
        )

        // Unknown non-car device
        assertFalse(
            CarLinkPolicy.isRecognizedCar(
                deviceAddress = "99:88:77:66:55:44",
                deviceName = "Unknown Speaker",
                isCarAudioClass = false,
                configuredIds = setOf("AA:BB:CC:DD:EE:FF"),
                configuredNames = setOf("BYD Song"),
                learnedNames = setOf("FM-01"),
            ),
        )
    }

    // ==================== SpeedAutoStartDetector ====================

    @Test
    fun speedDetectorFiresOnceOnSustainedDrivingWithDisplacement() {
        val detector = SpeedAutoStartDetector()
        val baseLat = 41.3111
        val baseLon = 69.2797

        // 0.0001 deg lat ≈ 11.13 m
        assertFalse(detector.update(baseLat, baseLon, speedKmh = 30.0, accuracyMeters = 10.0, timestampSec = 100.0))
        assertFalse(detector.update(baseLat + 0.0003, baseLon, speedKmh = 32.0, accuracyMeters = 10.0, timestampSec = 104.0))
        // At t=108.0: elapsed=8.0s, fixes=3, displacement ≈ 66.8m >= 50m -> fires!
        assertTrue(detector.update(baseLat + 0.0006, baseLon, speedKmh = 34.0, accuracyMeters = 12.0, timestampSec = 108.0))
        // Subsequent fix in the same run does not re-fire
        assertFalse(detector.update(baseLat + 0.0009, baseLon, speedKmh = 36.0, accuracyMeters = 10.0, timestampSec = 112.0))
    }

    @Test
    fun speedDetectorNeverFiresWhileWalking() {
        val detector = SpeedAutoStartDetector()
        var lat = 41.3111
        for (sec in 0..30) {
            lat += 0.000015 // ~1.67 m/s ≈ 6 km/h
            assertFalse(
                detector.update(
                    lat = lat,
                    lon = 69.2797,
                    speedKmh = 6.0,
                    accuracyMeters = 8.0,
                    timestampSec = 1000.0 + sec,
                ),
            )
        }
    }

    @Test
    fun speedDetectorRejectsPoorAccuracySpikes() {
        val detector = SpeedAutoStartDetector()
        val baseLat = 41.3111
        for (i in 0..10) {
            assertFalse(
                detector.update(
                    lat = baseLat + i * 0.0002,
                    lon = 69.2797,
                    speedKmh = 45.0,
                    accuracyMeters = 55.0, // > 45m limit
                    timestampSec = 200.0 + i * 2.0,
                ),
            )
        }
    }

    @Test
    fun speedDetectorResetsOnBriefBurstDropAndLargeGaps() {
        val detector = SpeedAutoStartDetector()
        val baseLat = 41.3111
        val baseLon = 69.2797

        // Brief 3s burst, then drop below 12 km/h -> resets
        assertFalse(detector.update(baseLat, baseLon, speedKmh = 35.0, accuracyMeters = 10.0, timestampSec = 10.0))
        assertFalse(detector.update(baseLat + 0.0002, baseLon, speedKmh = 35.0, accuracyMeters = 10.0, timestampSec = 11.5))
        assertFalse(detector.update(baseLat + 0.0004, baseLon, speedKmh = 35.0, accuracyMeters = 10.0, timestampSec = 13.0))
        assertFalse(detector.update(baseLat + 0.0005, baseLon, speedKmh = 8.0, accuracyMeters = 10.0, timestampSec = 14.0))

        // Immediately resuming needs a fresh 8s window
        assertFalse(detector.update(baseLat + 0.0006, baseLon, speedKmh = 35.0, accuracyMeters = 10.0, timestampSec = 16.0))
        assertFalse(detector.update(baseLat + 0.0009, baseLon, speedKmh = 35.0, accuracyMeters = 10.0, timestampSec = 19.0))
        assertFalse(detector.update(baseLat + 0.0012, baseLon, speedKmh = 35.0, accuracyMeters = 10.0, timestampSec = 22.0))

        // Gap > 10s resets the in-progress run
        assertFalse(detector.update(baseLat + 0.0020, baseLon, speedKmh = 35.0, accuracyMeters = 10.0, timestampSec = 35.0))
        assertFalse(detector.update(baseLat + 0.0024, baseLon, speedKmh = 35.0, accuracyMeters = 10.0, timestampSec = 39.0))
        assertTrue(detector.update(baseLat + 0.0028, baseLon, speedKmh = 35.0, accuracyMeters = 10.0, timestampSec = 43.0))
    }

    @Test
    fun speedDetectorRequiresMinimumDisplacement() {
        val detector = SpeedAutoStartDetector()
        // Same coordinate despite high reported GPS speed -> displacement 0m < 50m
        for (i in 0..10) {
            assertFalse(
                detector.update(
                    lat = 41.3111,
                    lon = 69.2797,
                    speedKmh = 30.0,
                    accuracyMeters = 12.0,
                    timestampSec = 500.0 + i * 2.0,
                ),
            )
        }
    }
}
