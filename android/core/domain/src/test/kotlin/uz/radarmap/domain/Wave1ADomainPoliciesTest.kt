package uz.radarmap.domain

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Wave1ADomainPoliciesTest {

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    // ==================== TripodFreshness & MobileReportDto ====================

    @Test
    fun tripodFreshness40MinDecayDoubtedAndNextFade() {
        val t0 = 1_730_000_000L
        val createdOnly = TripodFreshnessInfo(
            createdEpochSec = t0,
            confirmedEpochSec = null,
            trust = 0,
            doubted = 0,
            confirmed = false,
        )
        assertEquals(t0, TripodFreshness.lastEvent(createdOnly))
        assertTrue(TripodFreshness.isActive(createdOnly, t0 + TripodFreshness.STALE_SECONDS - 1))
        assertFalse(TripodFreshness.isActive(createdOnly, t0 + TripodFreshness.STALE_SECONDS))
        assertEquals(t0 + TripodFreshness.STALE_SECONDS, TripodFreshness.fadesAt(createdOnly))
        assertTrue(TripodFreshness.isUnconfirmed(createdOnly))

        // Confirmation extends active window from confirmedEpochSec
        val confirmedLater = createdOnly.copy(
            confirmedEpochSec = t0 + 1200L,
            trust = 1,
            confirmed = true,
        )
        assertEquals(t0 + 1200L, TripodFreshness.lastEvent(confirmedLater))
        assertTrue(TripodFreshness.isActive(confirmedLater, t0 + 2400L))
        assertFalse(TripodFreshness.isUnconfirmed(confirmedLater))

        // Server doubted=1 deactivates immediately, while confirmed=true stays NOT unconfirmed (even if trust==0)
        val doubted = confirmedLater.copy(trust = 0, doubted = 1, confirmed = true)
        assertFalse(TripodFreshness.isActive(doubted, t0 + 1250L))
        assertNull(TripodFreshness.fadesAt(doubted))
        assertFalse(TripodFreshness.isUnconfirmed(doubted))

        // Legacy server (trust == null) falls back to confirmed flag and never schedules a fade timer
        val legacy = TripodFreshnessInfo(createdEpochSec = t0, trust = null, confirmed = true)
        assertTrue(TripodFreshness.isActive(legacy, t0 + 10_000L))
        assertNull(TripodFreshness.fadesAt(legacy))

        // nextFade returns earliest future fade > nowEpochSec
        val fadeA = TripodFreshnessInfo(createdEpochSec = t0 + 100L, trust = 0, doubted = 0, confirmed = false)
        val fadeB = TripodFreshnessInfo(createdEpochSec = t0 + 300L, trust = 1, doubted = 0, confirmed = true)
        val alreadyExpired = TripodFreshnessInfo(createdEpochSec = t0 - 5000L, trust = 0, doubted = 0, confirmed = false)
        assertEquals(
            t0 + 100L + TripodFreshness.STALE_SECONDS,
            TripodFreshness.nextFade(listOf(fadeB, doubted, legacy, alreadyExpired, fadeA), nowEpochSec = t0 + 500L),
        )
        assertEquals(
            t0 + 300L + TripodFreshness.STALE_SECONDS,
            TripodFreshness.nextFade(listOf(fadeB, fadeA), nowEpochSec = t0 + 100L + TripodFreshness.STALE_SECONDS),
        )
        assertNull(TripodFreshness.nextFade(listOf(doubted, legacy, alreadyExpired), nowEpochSec = t0 + 500L))
    }

    @Test
    fun mobileReportDtoDecodesIntegerDoubtedAndMapsToCamera() {
        val raw = """
            {
              "reports": [
                {
                  "id": 42,
                  "lat": 41.3111,
                  "lon": 69.2797,
                  "created": 1730000000,
                  "expires": 1730010800,
                  "type": "tripod",
                  "confirmed": false,
                  "course": -1,
                  "last_confirmed": null,
                  "trust": 0,
                  "doubted": 0
                },
                {
                  "id": 43,
                  "lat": 41.3200,
                  "lon": 69.2900,
                  "created": 1730000000,
                  "expires": 1730010800,
                  "type": "radar",
                  "confirmed": true,
                  "course": 180.0,
                  "last_confirmed": 1730000600,
                  "trust": 1,
                  "doubted": 1
                }
              ]
            }
        """.trimIndent()
        val parsed = json.decodeFromString(MobileReportsResponse.serializer(), raw)
        assertEquals(2, parsed.reports.size)

        val tripodCam = parsed.reports[0].toCamera(clockSkewSeconds = 0L)
        assertTrue(tripodCam.kind.isLiveMark)
        assertNull(tripodCam.dir)
        assertTrue(tripodCam.isActiveLiveMark(1_730_000_500L))
        assertFalse(tripodCam.isActiveLiveMark(1_730_002_400L))
        assertTrue(tripodCam.isUnconfirmedLiveMark)

        val doubtedRadarCam = parsed.reports[1].toCamera(clockSkewSeconds = 0L)
        assertTrue(doubtedRadarCam.kind.isLiveMark)
        assertEquals(180, doubtedRadarCam.dir)
        assertFalse(doubtedRadarCam.isActiveLiveMark(1_730_000_700L))
        assertFalse(doubtedRadarCam.isUnconfirmedLiveMark)

        // Stationary DB camera is never an active or unconfirmed live mark
        val stationary = Camera(id = 1, lat = 41.31, lon = 69.28, type = "Стационар камера")
        assertFalse(stationary.kind.isLiveMark)
        assertFalse(stationary.isActiveLiveMark(1_730_000_500L))
        assertFalse(stationary.isUnconfirmedLiveMark)
    }

    // ==================== SpeedRingGate ====================

    @Test
    fun speedRingGateHysteresisAndInstantStaleReset() {
        assertNull(SpeedRingGate.verdict(allowed = false, stale = false, over = true))
        assertNull(SpeedRingGate.verdict(allowed = true, stale = true, over = true))
        assertEquals(true, SpeedRingGate.verdict(allowed = true, stale = false, over = true))
        assertEquals(false, SpeedRingGate.verdict(allowed = true, stale = false, over = false))

        val gate = SpeedRingGate.Gate(appearSec = 2.0, clearSec = 2.0)
        assertFalse(gate.update(over = true, visible = true, nowSec = 10.0))
        assertEquals(1.0, gate.secondsToChange(11.0)!!, 1e-6)
        assertFalse(gate.update(over = true, visible = true, nowSec = 11.9))
        assertTrue(gate.update(over = true, visible = true, nowSec = 12.0))
        assertTrue(gate.isOn)
        assertNull(gate.secondsToChange(12.0))

        // Return to limit holds for clearSec = 2.0
        assertTrue(gate.update(over = false, visible = true, nowSec = 13.0))
        assertTrue(gate.update(over = false, visible = true, nowSec = 14.9))
        assertFalse(gate.update(over = false, visible = true, nowSec = 15.0))

        // Turn back on, then verify instant reset on stale (over == null) and !visible
        gate.update(over = true, visible = true, nowSec = 20.0)
        assertTrue(gate.update(over = true, visible = true, nowSec = 22.0))
        assertFalse(gate.update(over = null, visible = true, nowSec = 22.1))
        assertFalse(gate.isOn)
        assertNull(gate.secondsToChange(22.1))

        gate.update(over = true, visible = true, nowSec = 30.0)
        assertTrue(gate.update(over = true, visible = true, nowSec = 32.0))
        assertFalse(gate.update(over = true, visible = false, nowSec = 32.1))
        assertFalse(gate.isOn)
    }

    // ==================== AccuracyHalo ====================

    @Test
    fun accuracyHaloThresholdsCoarseAndStale() {
        assertNull(AccuracyHalo.meters(allowed = false, fixAccuracy = 80.0, isCoarse = false, coarseAccuracy = -1.0, isStale = false))
        assertNull(AccuracyHalo.meters(allowed = true, fixAccuracy = 25.0, isCoarse = false, coarseAccuracy = -1.0, isStale = false))
        assertEquals(
            42.0,
            AccuracyHalo.meters(allowed = true, fixAccuracy = 42.0, isCoarse = false, coarseAccuracy = -1.0, isStale = false)!!,
            1e-6,
        )
        assertEquals(
            150.0,
            AccuracyHalo.meters(allowed = true, fixAccuracy = 280.0, isCoarse = false, coarseAccuracy = -1.0, isStale = false)!!,
            1e-6,
        )
        assertEquals(
            95.0,
            AccuracyHalo.meters(allowed = true, fixAccuracy = 8.0, isCoarse = true, coarseAccuracy = 95.0, isStale = false)!!,
            1e-6,
        )
        assertEquals(
            150.0,
            AccuracyHalo.meters(allowed = true, fixAccuracy = 5.0, isCoarse = false, coarseAccuracy = -1.0, isStale = true)!!,
            1e-6,
        )
        assertNull(AccuracyHalo.meters(allowed = true, fixAccuracy = Double.POSITIVE_INFINITY, isCoarse = false, coarseAccuracy = -1.0, isStale = false))
        assertEquals(2.0, AccuracyHalo.scale(12.0), 1e-6) // 24 / 12
        assertEquals(0.5, AccuracyHalo.scale(180.0), 1e-6) // 90 / 180
        assertEquals(1.0, AccuracyHalo.scale(50.0), 1e-6)
    }

    // ==================== RouteHeading ====================

    @Test
    fun routeHeadingAheadOffsetAndUturnRejection() {
        val origin = GeoPoint(41.3100, 69.2800)
        // Straight north 60m
        val p1 = GeoMath.destination(origin, 0.0, 30.0)
        val p2 = GeoMath.destination(origin, 0.0, 60.0)
        val line = RouteCut.Line(listOf(origin, p1, p2))

        val brg = RouteHeading.bearing(line.coordinates, line.cumulative, along = 5.0, car = origin)
        assertNotNull(brg)
        assertTrue(GeoMath.angleDifference(brg!!, 0.0) < 1.0)

        // Car 45m east (> 30m maxOffset) -> rejected
        val offRouteCar = GeoMath.destination(origin, 90.0, 45.0)
        assertNull(RouteHeading.bearing(line.coordinates, line.cumulative, along = 0.0, car = offRouteCar))

        // Hairpin U-turn inside 20m window: 8m north, 4m east, 8m south (total 20m, 180° turn!)
        val u1 = GeoMath.destination(origin, 0.0, 8.0)
        val u2 = GeoMath.destination(u1, 90.0, 4.0)
        val u3 = GeoMath.destination(u2, 180.0, 8.0)
        val hairpin = RouteCut.Line(listOf(origin, u1, u2, u3))
        assertNull(RouteHeading.bearing(hairpin.coordinates, hairpin.cumulative, along = 0.0, car = origin))

        // At end of line (< 1m remaining) -> null
        assertNull(RouteHeading.bearing(line.coordinates, line.cumulative, along = line.length))

        // RouteHeading.course priority
        assertEquals(45.0, RouteHeading.course(live = 45.0, route = 180.0), 1e-6)
        assertEquals(180.0, RouteHeading.course(live = -1.0, route = 180.0), 1e-6)
        assertEquals(-1.0, RouteHeading.course(live = -1.0, route = null), 1e-6)
    }

    // ==================== CameraZonePolicy ====================

    @Test
    fun cameraZonePolicyFiltersTargetsAndMergesSpans() {
        val speedCam1 = Camera(id = 1, lat = 41.31, lon = 69.28, type = "Стационар радар")
        val speedCam2 = Camera(id = 2, lat = 41.32, lon = 69.28, type = "Стационар камера")
        val dpsPost = Camera(id = 3, lat = 41.33, lon = 69.28, type = "Пост ДПС")
        val accident = Camera(id = 4, lat = 41.34, lon = 69.28, type = "ДТП")

        val zones = CameraZonePolicy.routeZones(
            listOf(
                speedCam2 to 230.0,
                dpsPost to 300.0,
                accident to 350.0,
                speedCam1 to 180.0,
            ),
        )
        assertEquals(2, zones.size)
        assertEquals(CameraZonePolicy.RouteZone(1, 100.0, 180.0), zones[0])
        assertEquals(CameraZonePolicy.RouteZone(2, 150.0, 230.0), zones[1])

        // Target selection: first ahead with 20m slack, or alertCameraId if ahead
        assertEquals(1, CameraZonePolicy.routeTarget(zones, progressMeters = 195.0, alertCameraId = null))
        assertEquals(2, CameraZonePolicy.routeTarget(zones, progressMeters = 205.0, alertCameraId = null))
        assertEquals(2, CameraZonePolicy.routeTarget(zones, progressMeters = 50.0, alertCameraId = 2))
        assertNull(CameraZonePolicy.routeTarget(zones, progressMeters = 260.0, alertCameraId = 2))

        // Merge overlapping spans: target wins overlap [150, 180] and merges with [180, 230]
        val spans = CameraZonePolicy.mergeSpans(zones, targetCameraId = 2)
        assertEquals(
            listOf(
                CameraZonePolicy.RouteSpan(100.0, 150.0, isTarget = false),
                CameraZonePolicy.RouteSpan(150.0, 230.0, isTarget = true),
            ),
            spans,
        )

        // When neither is target, overlapping zones collapse into a single non-target span
        val collapsed = CameraZonePolicy.mergeSpans(zones, targetCameraId = null)
        assertEquals(listOf(CameraZonePolicy.RouteSpan(100.0, 230.0, isTarget = false)), collapsed)
    }

    // ==================== DestinationGuess ====================

    @Test
    fun destinationGuessBoardingOriginReachedAndSeatFix() {
        val home = GeoPoint(41.3100, 69.2800)
        val seated = GeoPoint(41.3110, 69.2810)
        val start = GeoPoint(41.3120, 69.2820)
        val stop = GeoPoint(41.3200, 69.2900)
        val farPrev = GeoPoint(41.3500, 69.3500)

        // Not active trip: seatedAt ?: current
        assertEquals(seated, DestinationGuess.origin(DestinationGuess.Boarding(isTripActive = false, current = start, seatedAt = seated)))
        assertEquals(start, DestinationGuess.origin(DestinationGuess.Boarding(isTripActive = false, current = start)))

        // Active trip: lastStop has highest priority
        assertEquals(
            stop,
            DestinationGuess.origin(
                DestinationGuess.Boarding(
                    isTripActive = true,
                    current = start,
                    seatedAt = seated,
                    connectedAtSec = 100.0,
                    tripStartedAtSec = 110.0,
                    tripStart = start,
                    lastStop = stop,
                    previousTripEnd = home,
                ),
            ),
        )

        // Connected before trip start -> seatedAt wins over previousTripEnd
        assertEquals(
            seated,
            DestinationGuess.origin(
                DestinationGuess.Boarding(
                    isTripActive = true,
                    current = start,
                    seatedAt = seated,
                    connectedAtSec = 100.0,
                    tripStartedAtSec = 110.0,
                    tripStart = start,
                    previousTripEnd = home,
                ),
            ),
        )

        // Connected AFTER trip start -> ignores seatedAt, uses previousTripEnd within 1000m
        assertEquals(
            home,
            DestinationGuess.origin(
                DestinationGuess.Boarding(
                    isTripActive = true,
                    current = start,
                    seatedAt = seated,
                    connectedAtSec = 120.0,
                    tripStartedAtSec = 110.0,
                    tripStart = start,
                    previousTripEnd = home,
                ),
            ),
        )

        // Previous trip end > 1000m away -> falls back to tripStart
        assertEquals(
            start,
            DestinationGuess.origin(
                DestinationGuess.Boarding(
                    isTripActive = true,
                    current = seated,
                    tripStart = start,
                    previousTripEnd = farPrev,
                ),
            ),
        )

        // isReached within 250m
        val nearHome = GeoMath.destination(home, 0.0, 200.0)
        val beyondHome = GeoMath.destination(home, 0.0, 300.0)
        assertTrue(DestinationGuess.isReached(nearHome, home))
        assertFalse(DestinationGuess.isReached(beyondHome, home))
        assertFalse(DestinationGuess.isReached(null, home))

        // seatFixUsable
        assertTrue(DestinationGuess.seatFixUsable(isCoarse = false, lastAcceptedSec = 105.0, connectedSec = 100.0))
        assertFalse(DestinationGuess.seatFixUsable(isCoarse = true, lastAcceptedSec = 105.0, connectedSec = 100.0))
        assertFalse(DestinationGuess.seatFixUsable(isCoarse = false, lastAcceptedSec = 100.0, connectedSec = 100.0))
    }

    // ==================== TripScreenLayout ====================

    @Test
    fun tripScreenLayoutPhoneMeYWhereToRowAndSlots() {
        // Zero height falls back to MAP_ME_Y (0.78)
        assertEquals(AppConfig.MAP_ME_Y, TripScreenLayout.phoneMeY(0.0, 0.0, 0.0, 30.0), 1e-9)

        // Crowded screen keeps car centered between top & bottom panels
        assertEquals(0.5, TripScreenLayout.phoneMeY(600.0, 0.45, 0.45, 30.0), 1e-9)

        // Spacious screen places car cursorHalf + gap above clearBottom
        val y = TripScreenLayout.phoneMeY(viewHeight = 800.0, clearTop = 0.15, clearBottom = 0.15, cursorHalf = 20.0, gap = 12.0)
        assertEquals((800.0 * 0.85 - 20.0 - 12.0) / 800.0, y, 1e-9)

        // whereToRow hysteresis
        assertTrue(TripScreenLayout.whereToRow(wasShown = false, frameParked = true, speedKmh = 0.0))
        assertTrue(TripScreenLayout.whereToRow(wasShown = true, frameParked = false, speedKmh = 15.0))
        assertFalse(TripScreenLayout.whereToRow(wasShown = true, frameParked = false, speedKmh = 20.0))
        assertFalse(TripScreenLayout.whereToRow(wasShown = false, frameParked = false, speedKmh = 10.0))

        // Visibility & lifts
        assertTrue(TripScreenLayout.showsTripDestinations(isFreeDriveTrip = true, standing = true, promptShown = false))
        assertFalse(TripScreenLayout.showsTripDestinations(isFreeDriveTrip = false, standing = true, promptShown = false))
        assertFalse(TripScreenLayout.showsTripDestinations(isFreeDriveTrip = true, standing = true, promptShown = true))

        assertTrue(TripScreenLayout.showsCameraChip(distanceMeters = 550.0, isAlerting = false, isSignalStale = false))
        assertFalse(TripScreenLayout.showsCameraChip(distanceMeters = 650.0, isAlerting = false, isSignalStale = false))
        assertTrue(TripScreenLayout.showsCameraChip(distanceMeters = 1500.0, isAlerting = true, isSignalStale = false))
        assertTrue(TripScreenLayout.showsCameraChip(distanceMeters = null, isAlerting = false, isSignalStale = true))

        assertFalse(TripScreenLayout.familyMarkOnTop(tripBarShown = true, promptMorphsBar = false))
        assertTrue(TripScreenLayout.familyMarkOnTop(tripBarShown = true, promptMorphsBar = true))
        assertTrue(TripScreenLayout.familyMarkOnTop(tripBarShown = false, promptMorphsBar = false))

        assertEquals(0.25, TripScreenLayout.frameClearBottom(0.15, 80.0, 800.0, rowShown = true), 1e-9)
        assertEquals(0.15, TripScreenLayout.frameClearBottom(0.15, 80.0, 800.0, rowShown = false), 1e-9)
        assertEquals(44.0, TripScreenLayout.rowLift(rowShown = true, measured = 44.0), 1e-9)
        assertEquals(0.0, TripScreenLayout.rowLift(rowShown = false, measured = 44.0), 1e-9)

        assertEquals(2, TripScreenLayout.columnRoomSlots(topPx = 100.0, bottomPx = 200.0, tripRowExtraPx = 0.0, slotHeightPx = 56.0, spacingPx = 12.0))
        assertEquals(1, TripScreenLayout.columnRoomSlots(topPx = 100.0, bottomPx = 199.0, tripRowExtraPx = 0.0, slotHeightPx = 56.0, spacingPx = 12.0))
        assertEquals(0, TripScreenLayout.columnRoomSlots(topPx = 220.0, bottomPx = 180.0, tripRowExtraPx = 0.0, slotHeightPx = 56.0, spacingPx = 12.0))
    }

    // ==================== DriveCamera 55° overhaul ====================

    @Test
    fun driveCamera55PitchTiersPhoneFlatFloorAndParkingFreeze() {
        // Single 55° follow pitch moving & standing, phone & car
        val phoneCity = DriveCamera.target(
            speedKmh = 30.0,
            maneuverDistance = null,
            pitchAllowed = true,
            screen = DriveCamera.Screen.PHONE,
            viewHeight = 800.0,
            latitude = 41.31,
        )
        assertEquals(55.0, phoneCity.pitchDegrees, 1e-6)
        assertEquals(17.0, phoneCity.zoom, 1e-6)

        val carHighway = DriveCamera.target(
            speedKmh = 95.0,
            maneuverDistance = null,
            pitchAllowed = true,
            screen = DriveCamera.Screen.CAR,
            viewHeight = 480.0,
            latitude = 41.31,
        )
        assertEquals(55.0, carHighway.pitchDegrees, 1e-6)
        assertEquals(16.0, carHighway.zoom, 1e-6)

        // Phone flat city floor >= 16.5 (so traffic signals stay visible)
        val phoneFlatCity = DriveCamera.target(
            speedKmh = 30.0,
            maneuverDistance = null,
            pitchAllowed = false,
            screen = DriveCamera.Screen.PHONE,
            viewHeight = 800.0,
            latitude = 41.31,
        )
        assertEquals(0.0, phoneFlatCity.pitchDegrees, 1e-6)
        assertTrue(phoneFlatCity.zoom >= AppConfig.DRIVE_PHONE_FLAT_CITY_MIN_ZOOM - 1e-9)

        // TierTracker dwell (5s), down hysteresis (10 km/h), min interval (8s)
        val tracker = DriveCamera.TierTracker()
        assertEquals(DriveCamera.Tier.CITY, tracker.update(speedKmh = 30.0, atSec = 0.0))
        assertEquals(DriveCamera.Tier.CITY, tracker.update(speedKmh = 60.0, atSec = 1.0))
        assertEquals(DriveCamera.Tier.CITY, tracker.update(speedKmh = 60.0, atSec = 5.5))
        assertEquals(DriveCamera.Tier.FAST, tracker.update(speedKmh = 60.0, atSec = 6.0)) // 5s dwell elapsed
        // 45 km/h is within down hysteresis (50 - 10 = 40), must stay FAST
        assertEquals(DriveCamera.Tier.FAST, tracker.update(speedKmh = 45.0, atSec = 20.0))
        // 35 km/h below 40 for 5s drops back to CITY (rested > 8s)
        assertEquals(DriveCamera.Tier.FAST, tracker.update(speedKmh = 35.0, atSec = 21.0))
        assertEquals(DriveCamera.Tier.CITY, tracker.update(speedKmh = 35.0, atSec = 26.0))

        // Director: startedStanding -> parked freeze -> live tilt glide while parked -> exit on 12 km/h
        val director = DriveCamera.Director()
        director.observe(speedKmh = 0.0, course = 90.0, atSec = 0.0, standsAtStart = true)
        assertTrue(director.standing)
        assertFalse(director.parked)

        val first = director.step(
            speedKmh = 0.0,
            maneuverDistance = null,
            pitchAllowed = true,
            screen = DriveCamera.Screen.PHONE,
            viewHeight = 800.0,
            latitude = 41.31,
            atSec = 0.0,
        )
        assertEquals(55.0, first.frame.pitchDegrees, 1e-6)
        assertEquals(17.0, first.frame.zoom, 1e-6)

        // After 1s at <= 5 km/h, frame parks and freezes zoom, but pitch still glides to 0 when 3D turns off
        director.observe(speedKmh = 0.0, course = 90.0, atSec = 1.1)
        assertTrue(director.parked)
        assertTrue(director.standing)
        val tiltedDown = director.step(
            speedKmh = 0.0,
            maneuverDistance = null,
            pitchAllowed = false,
            screen = DriveCamera.Screen.PHONE,
            viewHeight = 800.0,
            latitude = 41.31,
            atSec = 2.0,
        )
        assertEquals(17.0, tiltedDown.target.zoom, 1e-6) // frozen zoom (NOT pulled out to 16.5 while parked!)
        assertEquals(0.0, tiltedDown.target.pitchDegrees, 1e-6) // pitch glides live even while parked!
        assertTrue(tiltedDown.frame.pitchDegrees < 55.0)

        // Fast exit at >= 12 km/h unparks immediately
        director.observe(speedKmh = 13.0, course = 90.0, atSec = 3.0)
        assertFalse(director.parked)
        assertFalse(director.standing)

        // Bias resets: Car resets only on trip start; Phone resets on both start and end
        assertTrue(DriveCamera.biasResets(wasTrip = false, isTrip = true, isCar = true))
        assertFalse(DriveCamera.biasResets(wasTrip = true, isTrip = false, isCar = true))
        assertTrue(DriveCamera.biasResets(wasTrip = false, isTrip = true, isCar = false))
        assertTrue(DriveCamera.biasResets(wasTrip = true, isTrip = false, isCar = false))
    }
}
