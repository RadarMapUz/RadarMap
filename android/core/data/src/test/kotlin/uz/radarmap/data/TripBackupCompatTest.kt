package uz.radarmap.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.radarmap.domain.Camera
import uz.radarmap.domain.FineDeadline
import uz.radarmap.domain.FineSchedule
import uz.radarmap.domain.LifetimeStats
import uz.radarmap.domain.ReceivedFine
import uz.radarmap.domain.TripBackup
import uz.radarmap.domain.TripBackupMerge
import java.io.File
import java.nio.file.Files
import java.time.ZoneOffset

class TripBackupCompatTest {

    private val compatJson = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }

    @Test
    fun iosBackupFixtureDecodesAndMergesIdempotently() {
        val iosFixture = """
            {
              "app": "radarmap.backup",
              "schema": 1,
              "createdAt": 1765200000.0,
              "appVersion": "2.4.1",
              "iosOnlyFutureField": "ignored-cleanly",
              "history": [
                {
                  "id": 1765190000.0,
                  "startedAt": 1765190000.0,
                  "endedAt": 1765191800.0,
                  "distanceMeters": 14200.0,
                  "maxSpeedKmh": 78.5,
                  "passed": [
                    {
                      "id": "pass-1",
                      "cameraID": 1001,
                      "typeRaw": "Стационар радар",
                      "location": "ул. Амира Темура",
                      "speedKmh": 62.0,
                      "limitKmh": 60,
                      "date": 1765190900.0,
                      "lat": 41.3111,
                      "lon": 69.2797
                    }
                  ],
                  "score": 96.0
                }
              ],
              "days": [
                {
                  "day": 1765152000.0,
                  "trips": 1,
                  "distanceMeters": 14200.0,
                  "movingDuration": 1800.0,
                  "cameraPasses": 1,
                  "cleanPasses": 1,
                  "overPasses": 0,
                  "fineRisk": 0.0,
                  "maxSpeedKmh": 78.5,
                  "scoreSum": 96.0,
                  "scoreWeight": 1.0
                }
              ],
              "lifetime": {
                "trips": 42,
                "distanceMeters": 512000.0,
                "camerasPassed": 180,
                "camerasInLimit": 175,
                "savedFinesSum": 8800000.0,
                "riskFinesSum": 440000.0,
                "cleanStreak": 12,
                "bestStreak": 27
              },
              "customCameras": [
                {
                  "id": -1001,
                  "lat": 41.3201,
                  "lon": 69.2801,
                  "type": "speed",
                  "speedLimit": 70,
                  "name": "Мой радар"
                }
              ],
              "hiddenCameraIDs": [501, 502]
            }
        """.trimIndent()

        val decoded = compatJson.decodeFromString(TripBackup.serializer(), iosFixture)
        assertTrue(decoded.isReadable)
        assertFalse(decoded.isEmpty)
        assertEquals(1, decoded.history.size)
        assertEquals(1, decoded.days.size)
        assertEquals(42, decoded.lifetime.trips)
        assertEquals(listOf(501, 502), decoded.hiddenCameraIds)
        assertEquals(1, decoded.customCameras.size)

        val firstMerge = TripBackupMerge.merge(
            backup = decoded,
            history = emptyList(),
            days = emptyList(),
            lifetime = LifetimeStats(trips = 10, bestStreak = 30),
            customCameras = emptyList(),
            hiddenCameraIds = setOf(502, 777),
            zone = ZoneOffset.UTC,
        )
        assertEquals(1, firstMerge.history.size)
        assertEquals(1, firstMerge.addedTrips)
        assertEquals(42, firstMerge.lifetime.trips)
        assertEquals(30, firstMerge.lifetime.bestStreak)
        assertEquals(setOf(501, 502, 777), firstMerge.hiddenCameraIds)

        // Повторный импорт того же бэкапа не плодит дубликатов
        val secondMerge = TripBackupMerge.merge(
            backup = decoded,
            history = firstMerge.history,
            days = firstMerge.days,
            lifetime = firstMerge.lifetime,
            customCameras = firstMerge.customCameras,
            hiddenCameraIds = firstMerge.hiddenCameraIds,
            zone = ZoneOffset.UTC,
        )
        assertEquals(0, secondMerge.addedTrips)
        assertEquals(0, secondMerge.addedDays)
        assertEquals(firstMerge.history.size, secondMerge.history.size)
        assertEquals(firstMerge.customCameras.size, secondMerge.customCameras.size)
    }

    @Test
    fun fineScheduleAndEarlyDiscountMatchUzbekistanLaw() {
        assertEquals(0.0, FineSchedule.fine(5.0), 0.01)
        assertEquals(FineSchedule.BRV, FineSchedule.fine(6.0), 0.01)
        assertEquals(FineSchedule.BRV, FineSchedule.fine(20.0), 0.01)
        assertEquals(5.0 * FineSchedule.BRV, FineSchedule.fine(25.0), 0.01)
        assertEquals(9.0 * FineSchedule.BRV, FineSchedule.fine(45.0), 0.01)

        val issuedSec = 1_765_000_000.0
        val fine = ReceivedFine(
            id = "f-1",
            addedAtEpochSec = issuedSec,
            issuedAtEpochSec = issuedSec,
            amount = FineSchedule.BRV,
        )
        val terms = FineDeadline.terms(fine, ZoneOffset.UTC)
        assertTrue(terms != null)
        assertEquals(FineSchedule.BRV * 0.5, terms!!.discountedAmount ?: 0.0, 1.0)
        assertTrue(FineDeadline.status(fine, issuedSec + 86_400.0, ZoneOffset.UTC) is FineDeadline.Status.Discount)
    }

    @Test
    fun jsonFileAtomicWriteAndStreamSha256Match() {
        val dir = Files.createTempDirectory("radarmap_data_test").toFile()
        try {
            val target = File(dir, "nested/sample.json")
            val payload = """{"ok":true,"uz":"Toshkent"}""".toByteArray(Charsets.UTF_8)
            JsonFile.writeAtomic(target, payload)

            val readBack = JsonFile.readBytesOrNull(target)
            assertTrue(readBack != null)
            assertEquals(payload.toString(Charsets.UTF_8), readBack!!.toString(Charsets.UTF_8))
            assertEquals(64, JsonFile.sha256HexStream(target).length)
        } finally {
            dir.deleteRecursively()
        }
    }
}
