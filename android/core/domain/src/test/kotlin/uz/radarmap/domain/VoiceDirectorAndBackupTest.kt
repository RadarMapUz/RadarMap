package uz.radarmap.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime

class VoiceDirectorAndBackupTest {

    // ==================== VoiceDirector ====================

    @Test
    fun voiceModeOffAlwaysSilentEvenOnSuddenOrOverspeed() {
        assertEquals(
            VoiceDirector.Plan.SILENT,
            VoiceDirector.decide(
                VoiceDirector.Situation(
                    mode = AlertPolicy.VoiceMode.OFF,
                    context = AlertContext.HIGHWAY,
                    isSudden = true,
                    overKmh = 30.0,
                    limitKmh = 60,
                ),
            ),
        )
    }

    @Test
    fun voiceModeSmartSilentInLimitAndUrgentOnOverspeedOrSuddenRespectingTolerance() {
        // В лимите (включая ровно границу допуска +5 км/ч) — молчит
        assertEquals(
            VoiceDirector.Plan.SILENT,
            VoiceDirector.decide(
                VoiceDirector.Situation(
                    mode = AlertPolicy.VoiceMode.SMART,
                    context = AlertContext.CITY,
                    overKmh = 0.0,
                    limitKmh = 60,
                ),
            ),
        )
        assertEquals(
            VoiceDirector.Plan.SILENT,
            VoiceDirector.decide(
                VoiceDirector.Situation(
                    mode = AlertPolicy.VoiceMode.SMART,
                    context = AlertContext.HIGHWAY,
                    overKmh = 5.0,
                    limitKmh = 90,
                ),
            ),
        )
        assertEquals(
            VoiceDirector.Plan.SILENT,
            VoiceDirector.decide(
                VoiceDirector.Situation(
                    mode = AlertPolicy.VoiceMode.SMART,
                    context = AlertContext.HIGHWAY,
                    overKmh = null,
                    limitKmh = null,
                ),
            ),
        )

        // Превышение выше допуска -> URGENT с озвучкой лимита
        val overDefault = VoiceDirector.decide(
            VoiceDirector.Situation(
                mode = AlertPolicy.VoiceMode.SMART,
                overKmh = 6.0,
                limitKmh = 60,
            ),
        )
        assertEquals(VoiceDirector.Voice.URGENT, overDefault.voice)
        assertTrue(overDefault.speaksLimit)
        assertTrue(overDefault.beeps)

        // Пользовательский допуск 10.0 км/ч: +8 молчит, +11 срочно
        assertEquals(
            VoiceDirector.Plan.SILENT,
            VoiceDirector.decide(
                VoiceDirector.Situation(
                    mode = AlertPolicy.VoiceMode.SMART,
                    overKmh = 8.0,
                    limitKmh = 60,
                    toleranceKmh = 10.0,
                ),
            ),
        )
        val overCustomHigh = VoiceDirector.decide(
            VoiceDirector.Situation(
                mode = AlertPolicy.VoiceMode.SMART,
                overKmh = 11.0,
                limitKmh = 60,
                toleranceKmh = 10.0,
            ),
        )
        assertEquals(VoiceDirector.Voice.URGENT, overCustomHigh.voice)

        // Пользовательский допуск 0.0 км/ч: +1 уже срочно, 0 молчит
        assertEquals(
            VoiceDirector.Plan.SILENT,
            VoiceDirector.decide(
                VoiceDirector.Situation(
                    mode = AlertPolicy.VoiceMode.SMART,
                    overKmh = 0.0,
                    limitKmh = 60,
                    toleranceKmh = 0.0,
                ),
            ),
        )
        val overZeroTol = VoiceDirector.decide(
            VoiceDirector.Situation(
                mode = AlertPolicy.VoiceMode.SMART,
                overKmh = 1.0,
                limitKmh = 60,
                toleranceKmh = 0.0,
            ),
        )
        assertEquals(VoiceDirector.Voice.URGENT, overZeroTol.voice)

        // Внезапный радар (тренога / передвижной) — всегда URGENT даже в лимите
        val suddenWithLimit = VoiceDirector.decide(
            VoiceDirector.Situation(
                mode = AlertPolicy.VoiceMode.SMART,
                isSudden = true,
                overKmh = -5.0,
                limitKmh = 60,
            ),
        )
        assertEquals(VoiceDirector.Voice.URGENT, suddenWithLimit.voice)
        assertTrue(suddenWithLimit.speaksLimit)

        val suddenNoLimit = VoiceDirector.decide(
            VoiceDirector.Situation(
                mode = AlertPolicy.VoiceMode.SMART,
                isSudden = true,
                limitKmh = null,
            ),
        )
        assertEquals(VoiceDirector.Voice.URGENT, suddenNoLimit.voice)
        assertFalse(suddenNoLimit.speaksLimit)
    }

    @Test
    fun voiceModeAlwaysHandlesCityHighwayDayNightFamiliarAndCrawling() {
        val city = VoiceDirector.decide(
            VoiceDirector.Situation(
                mode = AlertPolicy.VoiceMode.ALWAYS,
                context = AlertContext.CITY,
                limitKmh = 60,
            ),
        )
        assertEquals(VoiceDirector.Voice.BRIEF, city.voice)
        assertFalse(city.speaksLimit)

        val highwayDay = VoiceDirector.decide(
            VoiceDirector.Situation(
                mode = AlertPolicy.VoiceMode.ALWAYS,
                context = AlertContext.HIGHWAY,
                isNight = false,
                limitKmh = 90,
            ),
        )
        assertEquals(VoiceDirector.Voice.CALM, highwayDay.voice)
        assertTrue(highwayDay.speaksLimit)

        val highwayNight = VoiceDirector.decide(
            VoiceDirector.Situation(
                mode = AlertPolicy.VoiceMode.ALWAYS,
                context = AlertContext.HIGHWAY,
                isNight = true,
                limitKmh = 90,
            ),
        )
        assertEquals(VoiceDirector.Voice.BRIEF, highwayNight.voice)
        assertFalse(highwayNight.speaksLimit)

        val familiar = VoiceDirector.decide(
            VoiceDirector.Situation(
                mode = AlertPolicy.VoiceMode.ALWAYS,
                context = AlertContext.HIGHWAY,
                isFamiliar = true,
                limitKmh = 90,
            ),
        )
        assertEquals(VoiceDirector.Plan.SILENT, familiar)

        val crawling = VoiceDirector.decide(
            VoiceDirector.Situation(
                mode = AlertPolicy.VoiceMode.ALWAYS,
                context = AlertContext.CITY,
                isCrawling = true,
                limitKmh = 60,
            ),
        )
        assertEquals(VoiceDirector.Voice.NONE, crawling.voice)
        assertTrue(crawling.postpone)

        // Знакомая камера при превышении всё равно предупреждает срочно
        val familiarOverspeed = VoiceDirector.decide(
            VoiceDirector.Situation(
                mode = AlertPolicy.VoiceMode.ALWAYS,
                isFamiliar = true,
                overKmh = 12.0,
                limitKmh = 60,
            ),
        )
        assertEquals(VoiceDirector.Voice.URGENT, familiarOverspeed.voice)
    }

    // ==================== TripBackup iOS <-> Android Compatibility ====================

    @Test
    fun tripBackupImportsApple2001EpochAs2026Not1995() {
        val unixDay = ZonedDateTime.of(2026, 10, 5, 0, 0, 0, 0, ZoneOffset.UTC).toEpochSecond().toDouble()
        val unixStart = unixDay + 36000.0 // 2026-10-05T10:00:00Z
        val unixPass = unixStart + 600.0
        val unixStopFrom = unixStart + 900.0
        val unixStopTo = unixStart + 1200.0
        val unixJamAt = unixStart + 1500.0
        val unixEnd = unixStart + 2400.0
        val unixCreated = unixEnd + 60.0

        val offset = TripBackup.APPLE_EPOCH_OFFSET_SEC
        val appleCreated = unixCreated - offset
        val appleStart = unixStart - offset
        val appleEnd = unixEnd - offset
        val applePass = unixPass - offset
        val appleStopFrom = unixStopFrom - offset
        val appleStopTo = unixStopTo - offset
        val appleJamAt = unixJamAt - offset
        val appleDay = unixDay - offset

        // Без нормализации appleStart выглядел бы как 1995 год!
        assertEquals(1995, Instant.ofEpochSecond(appleStart.toLong()).atZone(ZoneOffset.UTC).year)

        val iosRawJson = """
            {
              "app": "radarmap.backup",
              "schema": 1,
              "createdAt": $appleCreated,
              "appVersion": "2.6.0",
              "history": [
                {
                  "id": $appleStart,
                  "startedAt": $appleStart,
                  "endedAt": $appleEnd,
                  "distanceMeters": 18500.0,
                  "maxSpeedKmh": 82.0,
                  "passed": [
                    {
                      "id": "pass-ios-1",
                      "cameraID": 2001,
                      "typeRaw": "Стационар радар",
                      "location": "ул. Навои",
                      "speedKmh": 58.0,
                      "limitKmh": 60,
                      "date": $applePass
                    }
                  ],
                  "stops": [
                    {
                      "id": "stop-ios-1",
                      "lat": 41.315,
                      "lon": 69.285,
                      "from": $appleStopFrom,
                      "to": $appleStopTo,
                      "title": "АЗС"
                    }
                  ],
                  "jams": [
                    {
                      "at": $appleJamAt,
                      "lat": 41.318,
                      "lon": 69.290,
                      "seconds": 215.0
                    }
                  ],
                  "score": 98.0
                }
              ],
              "days": [
                {
                  "day": $appleDay,
                  "trips": 1,
                  "distanceMeters": 18500.0,
                  "movingDuration": 2100.0,
                  "cameraPasses": 1,
                  "cleanPasses": 1,
                  "overPasses": 0,
                  "fineRisk": 0.0,
                  "maxSpeedKmh": 82.0,
                  "scoreSum": 1813000.0,
                  "scoreWeight": 18500.0
                }
              ],
              "lifetime": {
                "trips": 1,
                "distanceMeters": 18500.0,
                "camerasPassed": 1,
                "camerasInLimit": 1,
                "savedFinesSum": 110000.0,
                "riskFinesSum": 0.0,
                "cleanStreak": 1,
                "bestStreak": 1
              },
              "customCameras": [],
              "hiddenCameraIDs": []
            }
        """.trimIndent()

        val decoded = TripBackup.fromJson(iosRawJson)
        assertTrue(decoded.isReadable)
        assertEquals(unixCreated, decoded.createdAt, 1e-6)
        assertEquals(2026, Instant.ofEpochSecond(decoded.createdAt.toLong()).atZone(ZoneOffset.UTC).year)

        val trip = decoded.history.single()
        assertEquals(unixStart, trip.id, 1e-6)
        assertEquals(unixStart, trip.startedAtEpochSec, 1e-6)
        assertEquals(unixEnd, trip.endedAtEpochSec, 1e-6)
        assertEquals(2026, Instant.ofEpochSecond(trip.startedAtEpochSec.toLong()).atZone(ZoneOffset.UTC).year)

        assertEquals(unixPass, trip.passed.single().dateEpochSec, 1e-6)
        val stop = trip.stops!!.single()
        assertEquals(unixStopFrom, stop.fromEpochSec, 1e-6)
        assertEquals(unixStopTo, stop.toEpochSec, 1e-6)

        val jam = trip.jams!!.single()
        assertEquals(unixJamAt, jam.startSec, 1e-6)
        assertEquals(41.318, jam.lat!!, 1e-6)
        assertEquals(69.290, jam.lon!!, 1e-6)
        assertEquals(215.0, jam.seconds, 1e-6)

        assertEquals(unixDay, decoded.days.single().dayEpochSec, 1e-6)
        assertEquals(2026, Instant.ofEpochSecond(decoded.days.single().dayEpochSec.toLong()).atZone(ZoneOffset.UTC).year)
    }

    @Test
    fun tripBackupImportsLegacyAndroidUnixEpochAndStartSecJam() {
        val unixStart = ZonedDateTime.of(2026, 5, 10, 8, 30, 0, 0, ZoneOffset.UTC).toEpochSecond().toDouble()
        val unixEnd = unixStart + 1800.0
        val unixDay = ZonedDateTime.of(2026, 5, 10, 0, 0, 0, 0, ZoneOffset.UTC).toEpochSecond().toDouble()

        val legacyAndroidJson = """
            {
              "app": "radarmap.backup",
              "schema": 1,
              "createdAt": ${unixEnd + 10.0},
              "appVersion": "1.2.0",
              "history": [
                {
                  "id": $unixStart,
                  "startedAt": $unixStart,
                  "endedAt": $unixEnd,
                  "distanceMeters": 9200.0,
                  "maxSpeedKmh": 65.0,
                  "passed": [],
                  "jams": [
                    {
                      "startSec": ${unixStart + 300.0},
                      "seconds": 140.0
                    }
                  ]
                }
              ],
              "days": [
                {
                  "day": $unixDay,
                  "trips": 1,
                  "distanceMeters": 9200.0
                }
              ],
              "lifetime": { "trips": 1 },
              "customCameras": [],
              "hiddenCameraIDs": []
            }
        """.trimIndent()

        val decoded = TripBackup.fromJson(legacyAndroidJson)
        assertEquals(unixEnd + 10.0, decoded.createdAt, 1e-6)
        val trip = decoded.history.single()
        assertEquals(unixStart, trip.id, 1e-6)
        assertEquals(unixStart, trip.startedAtEpochSec, 1e-6)
        assertEquals(unixEnd, trip.endedAtEpochSec, 1e-6)
        assertEquals(unixDay, decoded.days.single().dayEpochSec, 1e-6)

        val jam = trip.jams!!.single()
        assertEquals(unixStart + 300.0, jam.startSec, 1e-6)
        assertEquals(140.0, jam.seconds, 1e-6)
        assertNull(jam.lat)
        assertNull(jam.lon)
    }

    @Test
    fun tripBackupExportsIosCompatibleJsonAndRoundTripsCleanly() {
        val unixDay = ZonedDateTime.of(2026, 11, 20, 0, 0, 0, 0, ZoneOffset.UTC).toEpochSecond().toDouble()
        val unixStart = unixDay + 28800.0
        val unixEnd = unixStart + 1800.0
        val unixPass = unixStart + 450.0
        val unixJam = unixStart + 900.0
        val unixCreated = unixEnd + 30.0

        val original = TripBackup(
            createdAt = unixCreated,
            appVersion = "2.6.0-android",
            history = listOf(
                TripRecord(
                    id = unixStart,
                    startedAtEpochSec = unixStart,
                    endedAtEpochSec = unixEnd,
                    distanceMeters = 12_400.0,
                    maxSpeedKmh = 74.0,
                    passed = listOf(
                        PassedCamera(
                            id = "p-1",
                            cameraId = 501,
                            typeRaw = "Стационар радар",
                            location = "Бунёдкор",
                            speedKmh = 62.0,
                            dateEpochSec = unixPass,
                            limitKmh = 60,
                        ),
                    ),
                    jams = listOf(
                        TripJam(startSec = unixJam, seconds = 185.0, lat = 41.3111, lon = 69.2797),
                    ),
                    score = 95.0,
                ),
            ),
            days = listOf(
                TripDay(dayEpochSec = unixDay, trips = 1, distanceMeters = 12_400.0),
            ),
            lifetime = LifetimeStats(trips = 1, distanceMeters = 12_400.0),
            hiddenCameraIds = listOf(42),
        )

        val exported = original.toIosCompatibleJson()
        val root = Json.parseToJsonElement(exported).jsonObject

        // Все Date-поля в JSON экспортированы в Apple 2001 epoch (< 1.2e9)
        val jsonCreated = root["createdAt"]!!.jsonPrimitive.double
        assertEquals(unixCreated - TripBackup.APPLE_EPOCH_OFFSET_SEC, jsonCreated, 1e-6)
        assertTrue(jsonCreated < TripBackup.APPLE_EPOCH_THRESHOLD_SEC)

        val jsonTrip = root["history"]!!.jsonArray.single().jsonObject
        // id остаётся Unix timeIntervalSince1970 (как в iOS TripRecord.id: Double)
        assertEquals(unixStart, jsonTrip["id"]!!.jsonPrimitive.double, 1e-6)
        assertEquals(unixStart - TripBackup.APPLE_EPOCH_OFFSET_SEC, jsonTrip["startedAt"]!!.jsonPrimitive.double, 1e-6)
        assertEquals(unixEnd - TripBackup.APPLE_EPOCH_OFFSET_SEC, jsonTrip["endedAt"]!!.jsonPrimitive.double, 1e-6)

        val jsonPass = jsonTrip["passed"]!!.jsonArray.single().jsonObject
        assertEquals(unixPass - TripBackup.APPLE_EPOCH_OFFSET_SEC, jsonPass["date"]!!.jsonPrimitive.double, 1e-6)

        // TripJam экспортируется строго с iOS-ключами: at, lat, lon, seconds
        val jsonJam = jsonTrip["jams"]!!.jsonArray.single().jsonObject
        assertNotNull(jsonJam["at"])
        assertNull(jsonJam["startSec"])
        assertEquals(unixJam - TripBackup.APPLE_EPOCH_OFFSET_SEC, jsonJam["at"]!!.jsonPrimitive.double, 1e-6)
        assertEquals(41.3111, jsonJam["lat"]!!.jsonPrimitive.double, 1e-6)
        assertEquals(69.2797, jsonJam["lon"]!!.jsonPrimitive.double, 1e-6)
        assertEquals(185.0, jsonJam["seconds"]!!.jsonPrimitive.double, 1e-6)

        val jsonDay = root["days"]!!.jsonArray.single().jsonObject
        assertEquals(unixDay - TripBackup.APPLE_EPOCH_OFFSET_SEC, jsonDay["day"]!!.jsonPrimitive.double, 1e-6)

        // Полный roundtrip обратно в Android возвращает точные Unix-метки 2026 года
        val roundTripped = TripBackup.fromJson(exported)
        assertEquals(original.createdAt, roundTripped.createdAt, 1e-6)
        assertEquals(original.history.single().id, roundTripped.history.single().id, 1e-6)
        assertEquals(original.history.single().startedAtEpochSec, roundTripped.history.single().startedAtEpochSec, 1e-6)
        assertEquals(original.history.single().endedAtEpochSec, roundTripped.history.single().endedAtEpochSec, 1e-6)
        assertEquals(
            original.history.single().passed.single().dateEpochSec,
            roundTripped.history.single().passed.single().dateEpochSec,
            1e-6,
        )
        assertEquals(
            original.history.single().jams!!.single(),
            roundTripped.history.single().jams!!.single(),
        )
        assertEquals(original.days.single().dayEpochSec, roundTripped.days.single().dayEpochSec, 1e-6)
    }
}
