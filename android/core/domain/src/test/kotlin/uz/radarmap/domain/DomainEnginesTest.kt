package uz.radarmap.domain

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class DomainEnginesTest {

    private val tashkentZone = ZoneId.of("Asia/Tashkent")

    @Test
    fun scenarioCityDriveAlertPassAndRecall() {
        val cam = Camera(
            id = 101,
            lat = 41.3150,
            lon = 69.2800,
            type = "Стационар радар",
            location = "ул. Амира Темура",
            dir = 0,
            cls = "primary",
            split = false,
        )
        val filter = LocationFilter()
        val engine = AlertEngine()
        val tracker = PassTracker()
        val recall = AlertRecall()

        var t = 1_730_000_000.0
        val firedLevels = mutableListOf<Int>()
        val recorded = mutableListOf<PassedCamera>()
        var passSeq = 0

        // Drive north from 41.3090 (~667 m south of camera) to 41.3175 (~278 m north of camera) at 72 km/h (20 m/s)
        var lat = 41.3090
        while (lat <= 41.3175) {
            val fix = LocationFilter.Fix(
                lat = lat,
                lon = 69.2800,
                horizontalAccuracy = 6.0,
                speed = 20.0, // 72 km/h
                speedAccuracy = 1.0,
                course = 0.0,
                courseAccuracy = 5.0,
                timestampSec = t,
            )
            val accepted = filter.process(fix, t) as LocationFilter.Outcome.Accepted
            val speedKmh = accepted.trustedSpeedMps * 3.6
            val dist = GeoMath.fastDistance(fix.lat, fix.lon, cam.lat, cam.lon)
            val sit = LocationGates.Situation(fix.coordinate, accepted.trustedCourse, speedKmh, fix.horizontalAccuracy)
            val verdict = LocationGates.evaluate(cam, sit)
            val radius = AlertPolicy.effectiveRadius(speedKmh, 400.0, AlertContext.CITY)

            if (dist <= AppConfig.PASS_ZONE_METERS) {
                recall.notePassed(cam.id)
                recall.noteTraverse(cam.id, AlertRecall.traverseEvidence(verdict, fix.horizontalAccuracy))
            }

            val out = engine.tick(
                nearestCamera = if (verdict.isOurs) cam else null,
                distanceMeters = dist,
                effectiveRadius = radius,
                speedKmh = speedKmh,
                course = accepted.trustedCourse,
                position = fix.coordinate,
                nowSec = t,
            )
            if (out.firedLevel != null) {
                firedLevels.add(out.firedLevel)
                recall.noteAlert(cam.id, dist)
            }

            val tr = tracker.update(
                position = fix.coordinate,
                speedKmh = speedKmh,
                course = accepted.trustedCourse,
                candidates = listOf(cam to dist),
                currentLimitKmh = 60,
                currentRoadLimitKmh = 60,
                currentLimitAssumed = false,
                wasAlerted = recall::wasAlerted,
                nowSec = t,
                idFactory = { "pass-${++passSeq}" },
            )
            recorded.addAll(tr.recorded)

            // Step ~20 m north (~0.00018 deg lat) per second
            lat += 0.00018
            t += 1.0
        }

        assertEquals(listOf(1, 2, 3), firedLevels)
        assertEquals(1, recorded.size)
        assertEquals(101, recorded.first().cameraId)
        assertEquals(60, recorded.first().limitKmh)
        assertTrue(recorded.first().speedKmh >= 71.0)
        assertEquals(PassVerdict.OVER, recorded.first().verdict)

        val tally = recall.tally()
        assertEquals(1, tally.passed)
        assertEquals(1, tally.warned)
        assertEquals(0, tally.silent)
        assertEquals(1.0, tally.recall)
    }

    @Test
    fun locationFilterRejectsTeleportAndPoorAccuracy() {
        val filter = LocationFilter()
        val t0 = 1000.0
        val ok = filter.process(LocationFilter.Fix(41.31, 69.28, 8.0, 15.0, 1.0, 0.0, 5.0, t0), t0)
        assertTrue(ok is LocationFilter.Outcome.Accepted)

        val poor = filter.process(LocationFilter.Fix(41.31, 69.28, 120.0, 15.0, 1.0, 0.0, 5.0, t0 + 1), t0 + 1)
        assertEquals(LocationFilter.Outcome.Rejected(LocationFilter.RejectReason.POOR_ACCURACY), poor)

        // 50 km teleport in 1 second
        val jump = filter.process(LocationFilter.Fix(41.80, 69.28, 8.0, 15.0, 1.0, 0.0, 5.0, t0 + 1), t0 + 1)
        assertEquals(LocationFilter.Outcome.Rejected(LocationFilter.RejectReason.TELEPORT), jump)
    }

    @Test
    fun standstillEntersAndExitsCleanly() {
        val ss = Standstill()
        val p = GeoPoint(41.31, 69.28)
        ss.update(p, rawKmh = 1.0, speedAccuracyKmh = 1.0, accuracy = 8.0, course = 90.0, atSec = 10.0)
        assertFalse(ss.isStopped)
        ss.update(p, rawKmh = 1.5, speedAccuracyKmh = 1.0, accuracy = 8.0, course = 90.0, atSec = 12.5)
        assertTrue(ss.isStopped)
        // Confident exit: >= 6 km/h and >= 3 * sigma
        ss.update(p, rawKmh = 12.0, speedAccuracyKmh = 2.0, accuracy = 8.0, course = 90.0, atSec = 14.0)
        assertFalse(ss.isStopped)
    }

    @Test
    fun quietAlertGateBlocksHomeWifiDriftAndAllowsAutomotive() {
        val home = GeoPoint(41.311, 69.280)
        val driftFix = LocationFilter.Fix(41.3112, 69.2801, 35.0, speed = -1.0, timestampSec = 1000.0)
        val atHome = QuietAlertGate.Situation(
            nowSec = 1005.0,
            cameraLat = 41.313,
            cameraLon = 69.280,
            radius = 400.0,
            fixes = listOf(driftFix),
            motion = QuietAlertGate.Motion.UNKNOWN,
            quietZones = listOf(home),
            lastNotifiedAtSec = null,
            requiresCarLink = false,
            carLinked = false,
        )
        assertEquals(QuietAlertGate.Decision.Silence(QuietAlertGate.Reason.AT_HOME_OR_WORK), QuietAlertGate.decide(atHome))

        val driving = atHome.copy(motion = QuietAlertGate.Motion.AUTOMOTIVE)
        assertEquals(QuietAlertGate.Decision.Notify, QuietAlertGate.decide(driving))
    }

    @Test
    fun voiceDirectorPrioritiesAndOverspeedSuppression() {
        val urgent = VoiceDirector.decide(VoiceDirector.Situation(overKmh = 12.0, limitKmh = 60))
        assertEquals(VoiceDirector.Voice.URGENT, urgent.voice)
        assertTrue(urgent.beeps)
        assertTrue(urgent.speaksLimit)
        assertFalse(VoiceDirector.announcesOverspeedAlone(cameraAhead = true, plan = urgent))

        val nightHighway = VoiceDirector.decide(
            VoiceDirector.Situation(
                mode = AlertPolicy.VoiceMode.ALWAYS,
                context = AlertContext.HIGHWAY,
                isNight = true,
                limitKmh = 90,
            ),
        )
        assertEquals(VoiceDirector.Voice.BRIEF, nightHighway.voice)

        val dayHighway = VoiceDirector.decide(
            VoiceDirector.Situation(
                mode = AlertPolicy.VoiceMode.ALWAYS,
                context = AlertContext.HIGHWAY,
                isNight = false,
                limitKmh = 90,
            ),
        )
        assertEquals(VoiceDirector.Voice.CALM, dayHighway.voice)
    }

    @Test
    fun rerouteGateAndOffRouteSprt() {
        val gate = RerouteGate()
        assertFalse(gate.note(160.0, nowSec = 100.0))
        assertFalse(gate.note(160.0, nowSec = 101.0))
        assertTrue(gate.note(160.0, nowSec = 102.0)) // 3rd tick fires
        // Cooldown prevents immediate refire
        assertFalse(gate.note(160.0, nowSec = 105.0))

        // SPRT catches parallel street 45m off within ~4 ticks at 50 km/h
        val sprt = OffRouteSprt()
        var triggered = false
        repeat(6) {
            if (sprt.note(45.0, OffRouteSprt.Motion(accuracy = 8.0, speedKmh = 50.0, courseError = 35.0))) {
                triggered = true
            }
        }
        assertTrue(triggered)
    }

    @Test
    fun tripDayBookHalfOpenBoundariesAndBackupMerge() {
        val monStart = ZonedDateTime.of(2026, 10, 5, 0, 0, 0, 0, tashkentZone).toEpochSecond().toDouble()
        val tueStart = ZonedDateTime.of(2026, 10, 6, 0, 0, 0, 0, tashkentZone).toEpochSecond().toDouble()

        val passOver = PassedCamera(
            id = "p1", cameraId = 1, typeRaw = "Стационар радар", location = "Бунёдкор",
            speedKmh = 75.0, dateEpochSec = monStart + 3600.0, limitKmh = 60,
        )
        val tripMon = TripRecord(
            id = monStart, startedAtEpochSec = monStart + 3000.0, endedAtEpochSec = monStart + 4200.0,
            distanceMeters = 10_000.0, maxSpeedKmh = 80.0, passed = listOf(passOver), score = 88.0,
        )
        val tripTue = TripRecord(
            id = tueStart, startedAtEpochSec = tueStart + 100.0, endedAtEpochSec = tueStart + 700.0,
            distanceMeters = 5_000.0, maxSpeedKmh = 60.0, passed = emptyList(), score = 100.0,
        )

        val days = TripDayBook.folded(tripTue, TripDayBook.folded(tripMon, emptyList(), tashkentZone), tashkentZone)
        assertEquals(2, days.size)

        // Half-open [monStart, tueStart) MUST NOT include Tuesday midnight row
        val monOnly = TripDayBook.summary(days, EpochInterval(monStart, tueStart))
        assertEquals(1, monOnly.trips)
        assertEquals(10_000.0, monOnly.distance, 0.1)
        assertEquals(FineSchedule.BRV, monOnly.fineRisk, 0.1)

        // Surgical unfold restores exact single-day state
        val unfolded = TripDayBook.unfolded(tripMon, days, tashkentZone)
        assertEquals(1, unfolded.size)
        assertEquals(tueStart, unfolded.first().dayEpochSec, 0.1)

        // TripBackup JSON round-trip & merge
        val backup = TripBackup(
            createdAt = tueStart,
            appVersion = "1.0.0",
            history = listOf(tripMon),
            days = TripDayBook.rebuilt(listOf(tripMon), tashkentZone),
            lifetime = LifetimeStats().recording(tripMon),
            hiddenCameraIds = listOf(55),
        )
        val json = Json.encodeToString(backup)
        val decoded = Json.decodeFromString<TripBackup>(json)
        assertTrue(decoded.isReadable)
        val merged = TripBackupMerge.merge(
            backup = decoded,
            history = listOf(tripTue),
            days = TripDayBook.rebuilt(listOf(tripTue), tashkentZone),
            lifetime = LifetimeStats().recording(tripTue),
            customCameras = emptyList(),
            hiddenCameraIds = setOf(77),
            zone = tashkentZone,
        )
        assertEquals(2, merged.history.size)
        assertEquals(2, merged.days.size)
        assertEquals(setOf(55, 77), merged.hiddenCameraIds)
    }

    @Test
    fun fineTextParserParsesRuAndUzSmsAndRejectsBankSms() {
        val bank = FineTextParser.parse("HUMO: Покупка 150 000 сум в Korzinka 12.10.2026 14:20")
        assertFalse(bank.looksLikeFine)

        val ruSms = FineTextParser.parse(
            "УБДД: Постановление № AA1234567 от 13.10.2026. Авто 01 A 777 BC. " +
                "Нарушение 12.10.2026 08:15 по адресу: г. Ташкент, ул. Бунёдкор 12. " +
                "Скорость 78 км/ч при ограничении 60 км/ч. Сумма штрафа: 440 000 сум. Оплата до 12.11.2026.",
        )
        assertTrue(ruSms.looksLikeFine)
        assertEquals(FineDraft.Day(2026, 10, 12), ruSms.date?.value)
        assertEquals(FineDraft.Clock(8, 15), ruSms.time?.value)
        assertEquals(78, ruSms.speedKmh?.value)
        assertEquals(60, ruSms.limitKmh?.value)
        assertEquals(440_000.0, ruSms.amount?.value)
        assertEquals("AA1234567", ruSms.resolution?.value)
        assertNotNull(ruSms.place?.value)

        val uzSms = FineTextParser.parse(
            "YHXB: 01 123 ABC avto 05.10.2026 09:30 da tezlik 85 km/soat (ruxsat 60 km/soat). " +
                "Jarima miqdori 5 BHM. Qaror № UZ998877.",
        )
        assertTrue(uzSms.looksLikeFine)
        assertEquals(85, uzSms.speedKmh?.value)
        assertEquals(60, uzSms.limitKmh?.value)
        assertEquals(5 * FineSchedule.BRV, uzSms.amount?.value)
    }

    @Test
    fun voiceComposerAndUzbekSpeech() {
        val ev = VoiceEvent.Camera(
            VoiceEvent.CameraCall(
                kind = VoiceEvent.Kind.STATIONARY_RADAR,
                form = VoiceEvent.CameraForm.Brief,
                meters = 300,
                tail = VoiceEvent.CameraTail.Limit(60),
            ),
        )
        val uzSegs = VoiceComposer.segments(ev, VoiceLanguage.UZ)
        assertEquals(
            listOf("kind.radar", "_pause.comma", "dist.300", "_pause.comma", "w.here", "num.60").map(::SegmentId),
            uzSegs,
        )
        val ruSegs = VoiceComposer.segments(ev, VoiceLanguage.RU)
        assertEquals(
            listOf("kind.radar", "_pause.comma", "dist.300", "_pause.comma", "w.here", "num.60").map(::SegmentId),
            ruSegs,
        )

        assertEquals("uch yuz", UzbekSpeech.numeral(300))
        assertEquals("ming ikki yuz qirq besh", UzbekSpeech.numeral(1245))
        assertEquals("Toşkent, uç yuz metr", UzbekSpeech.spoken("Toshkent, 300 metr"))
        assertTrue(UzbekSpeech.spoken("Chilonzor, oʻttiz, shahar").contains("Çilonzor"))
        assertTrue(UzbekSpeech.spoken("Chilonzor, oʻttiz, shahar").contains("öttiz"))
        assertTrue(UzbekSpeech.spoken("Chilonzor, oʻttiz, shahar").contains("şahar"))
    }

    @Test
    fun sunNoaaTashkentDayAndNight() {
        val tashkent = GeoPoint(41.3111, 69.2797)
        val noon = ZonedDateTime.of(2026, 6, 15, 12, 0, 0, 0, tashkentZone).toEpochSecond().toDouble()
        val midnight = ZonedDateTime.of(2026, 6, 15, 2, 0, 0, 0, tashkentZone).toEpochSecond().toDouble()
        assertTrue(Sun.isDaytime(tashkent, noon, tashkentZone))
        assertFalse(Sun.isDaytime(tashkent, midnight, tashkentZone))
    }

    @Test
    fun topQueuePromptsAndDeepLinkTrust() {
        val picked = MapTopQueue.pick(setOf(MapTopQueue.Item.OFFLINE, MapTopQueue.Item.ACCESS, MapTopQueue.Item.ICE_TODAY), inTrip = true)
        assertEquals(MapTopQueue.Item.ACCESS, picked)

        val internal = DeepLink.parse("radarmap://trip?t=secret123", internalSecret = "secret123")
        assertNotNull(internal)
        assertTrue(internal!!.isTrustedInternal)
        assertEquals(DeepLink.StartTrip, internal.link)

        val external = DeepLink.parse("radarmap://route?lat=41.31&lon=69.28&q=Home", internalSecret = "secret123")
        assertNotNull(external)
        assertFalse(external!!.isTrustedInternal)
        assertTrue(external.link is DeepLink.RouteTo)
        assertNull(DeepLink.parse("radarmap://route?lat=999&lon=69.28", internalSecret = "secret123"))
    }
}
