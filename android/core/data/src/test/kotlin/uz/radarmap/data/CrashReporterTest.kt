package uz.radarmap.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CrashReporterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sanitizeScrubsCoordinatesPhonesEmailsAndSecrets() {
        val raw = buildString {
            append("Crash near 41.311081, 69.240562 and -33.868820, -122.419416; ")
            append("phone=+998 90 123 45 67 compact=+998901234567 raw=998901234567 alt=(90) 123-45-67; ")
            append("mail=driver@example.com; ")
            append("url=https://soulmed.uz/radarmap/eta?t=abcdef1234567890&token=MySecretToken999&key=WriteKey12345678&secret=TopSecret1234; ")
            append("Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload123.sig456")
        }

        val cleaned = CrashReporter.sanitize(raw)

        assertFalse("Latitude leaked: $cleaned", cleaned.contains("41.311081"))
        assertFalse("Longitude leaked: $cleaned", cleaned.contains("69.240562"))
        assertFalse("Negative lat leaked: $cleaned", cleaned.contains("-33.868820"))
        assertFalse("Negative lon leaked: $cleaned", cleaned.contains("-122.419416"))
        assertFalse("Phone leaked: $cleaned", cleaned.contains("+998 90 123 45 67"))
        assertFalse("Compact phone leaked: $cleaned", cleaned.contains("998901234567"))
        assertFalse("Local phone leaked: $cleaned", cleaned.contains("123-45-67"))
        assertFalse("Email leaked: $cleaned", cleaned.contains("driver@example.com"))
        assertFalse("Short query secret t= leaked: $cleaned", cleaned.contains("abcdef1234567890"))
        assertFalse("token= leaked: $cleaned", cleaned.contains("MySecretToken999"))
        assertFalse("key= leaked: $cleaned", cleaned.contains("WriteKey12345678"))
        assertFalse("secret= leaked: $cleaned", cleaned.contains("TopSecret1234"))
        assertFalse("Bearer token leaked: $cleaned", cleaned.contains("eyJhbGciOiJIUzI1NiJ9"))

        assertTrue(cleaned.contains("<coord>, <coord>"))
        assertTrue(cleaned.contains("phone=<phone>"))
        assertTrue(cleaned.contains("compact=<phone>"))
        assertTrue(cleaned.contains("raw=<phone>"))
        assertTrue(cleaned.contains("alt=<phone>"))
        assertTrue(cleaned.contains("mail=<email>"))
        assertTrue(cleaned.contains("t=<redacted>"))
        assertTrue(cleaned.contains("token=<redacted>"))
        assertTrue(cleaned.contains("key=<redacted>"))
        assertTrue(cleaned.contains("secret=<redacted>"))
        assertTrue(cleaned.contains("Bearer <redacted>"))

        // Idempotent: sanitizing twice yields identical output
        assertEquals(cleaned, CrashReporter.sanitize(cleaned))
    }

    @Test
    fun sanitizePreservesStackFramesDatesAndVersions() {
        val raw = "java.lang.IllegalStateException: Failed on v2.5.0 (2026-12-10) at=notasecret123456 timeout=12345678 obj=uz.radarmap.Map@7f31245a\n" +
            "\tat uz.radarmap.app.MapScreenKt.MapScreen(MapScreen.kt:42)"
        val cleaned = CrashReporter.sanitize(raw)

        assertTrue(cleaned.contains("v2.5.0"))
        assertTrue(cleaned.contains("2026-12-10"))
        assertTrue(cleaned.contains("at=notasecret123456"))
        assertTrue(cleaned.contains("timeout=12345678"))
        assertTrue(cleaned.contains("uz.radarmap.Map@7f31245a"))
        assertTrue(cleaned.contains("MapScreen.kt:42"))
    }

    @Test
    fun hugeStackTraceOver50KbIsCappedUnder16KbJson() {
        val hugeStack = buildString {
            append("java.lang.StackOverflowError: Deep recursion at 41.311081, 69.240562\n")
            repeat(900) { idx ->
                append("\tat uz.radarmap.nav.RouteEngine.step$idx(RouteEngine.kt:${idx + 10}) // кириллица проверка\n")
            }
        }
        assertTrue("Precondition: raw stack trace must exceed 50 KB", hugeStack.toByteArray(Charsets.UTF_8).size > 50 * 1024)

        val hugeMessage = "Ошибка навигации ".repeat(40) + "41.311081, 69.240562"
        val report = CrashReport(
            appVersion = "2.5.0",
            versionCode = 4L,
            sdkInt = 35,
            manufacturer = "Google",
            model = "Pixel 8",
            abi = "arm64-v8a",
            threadName = "main",
            timestampSec = 1_796_920_000L,
            exceptionClass = "java.lang.StackOverflowError",
            message = hugeMessage,
            stackTrace = hugeStack,
        )

        val bytes = CrashReporter.encodeCappedJson(report)
        assertTrue(
            "Encoded JSON (${bytes.size} bytes) must be <= ${CrashReporter.MAX_REPORT_JSON_BYTES}",
            bytes.size <= CrashReporter.MAX_REPORT_JSON_BYTES,
        )

        val decoded = Json.decodeFromString(CrashReport.serializer(), bytes.toString(Charsets.UTF_8))
        assertTrue("Message must be <= ${CrashReporter.MAX_MESSAGE_CHARS} chars", decoded.message.length <= CrashReporter.MAX_MESSAGE_CHARS)
        assertTrue("StackTrace must be <= ${CrashReporter.MAX_STACK_TRACE_CHARS} chars", decoded.stackTrace.length <= CrashReporter.MAX_STACK_TRACE_CHARS)
        assertFalse("Coordinates must not survive truncation", decoded.message.contains("41.311081"))
        assertFalse("Coordinates must not survive in stack", decoded.stackTrace.contains("69.240562"))
    }

    @Test
    fun atomicSaveReadPendingClearPendingAndLastCrashSummaryFlow() {
        val dir = tempFolder.newFolder("crash_flow")
        val pendingFile = File(dir, CrashReporter.PENDING_FILE_NAME)
        val lastFile = File(dir, CrashReporter.LAST_FILE_NAME)
        val nowSec = 1_796_920_000L

        val stack = buildString {
            append("java.lang.NullPointerException: Null camera at 41.311081, 69.240562 for driver@example.com\n")
            for (i in 1..25) {
                append("\tat uz.radarmap.nav.Frame$i.run(Frame$i.kt:$i)\n")
            }
        }
        val report = CrashReport(
            appVersion = "2.5.0",
            versionCode = 4L,
            sdkInt = 35,
            manufacturer = "Samsung",
            model = "SM-S921B",
            abi = "arm64-v8a",
            threadName = "main",
            timestampSec = nowSec - 120L,
            exceptionClass = "java.lang.NullPointerException",
            message = "Null camera at 41.311081, 69.240562 (+998 90 123 45 67)",
            stackTrace = stack,
        )

        CrashReporter.saveCrashReport(pendingFile, lastFile, report)

        // Verify atomic writes leave no leftover temp files
        val files = dir.listFiles()?.map { it.name }.orEmpty()
        assertEquals(setOf(CrashReporter.PENDING_FILE_NAME, CrashReporter.LAST_FILE_NAME), files.toSet())
        assertTrue(pendingFile.length() <= CrashReporter.MAX_REPORT_JSON_BYTES)

        val pending = CrashReporter.readPendingCrash(pendingFile, nowEpochSec = nowSec)
        assertNotNull(pending)
        assertEquals("2.5.0", pending!!.appVersion)
        assertEquals(4L, pending.versionCode)
        assertEquals(35, pending.sdkInt)
        assertEquals("java.lang.NullPointerException", pending.exceptionClass)
        assertFalse(pending.message.contains("41.311081"))
        assertFalse(pending.message.contains("+998 90 123 45 67"))

        // Clear pending does NOT remove last_crash.json
        CrashReporter.clearPendingCrash(pendingFile)
        assertNull(CrashReporter.readPendingCrash(pendingFile, nowEpochSec = nowSec))
        assertFalse(pendingFile.exists())
        assertTrue(CrashReporter.hasLastCrash(lastFile, nowEpochSec = nowSec))

        // Summary includes metadata + top ~15 frames + ZERO PII
        val summary = CrashReporter.readLastCrashSummary(lastFile, nowEpochSec = nowSec)
        assertNotNull(summary)
        val text = summary!!
        assertTrue("Summary missing exception class: $text", text.contains("java.lang.NullPointerException"))
        assertTrue("Summary missing Android SDK: $text", text.contains("35"))
        assertTrue("Summary missing device model: $text", text.contains("Samsung SM-S921B"))
        assertTrue("Summary missing app version: $text", text.contains("2.5.0"))
        assertTrue("Summary missing first frame: $text", text.contains("Frame1.kt:1"))
        assertTrue("Summary missing 15th frame: $text", text.contains("Frame15.kt:15"))
        assertFalse("Summary should cap around top 15 frames: $text", text.contains("Frame20.kt:20"))
        assertFalse("Summary leaked coordinate: $text", text.contains("41.311081"))
        assertFalse("Summary leaked phone: $text", text.contains("998 90 123"))
        assertFalse("Summary leaked email: $text", text.contains("driver@example.com"))

        // Clear last crash
        CrashReporter.clearLastCrash(lastFile)
        assertFalse(CrashReporter.hasLastCrash(lastFile, nowEpochSec = nowSec))
        assertNull(CrashReporter.readLastCrashSummary(lastFile, nowEpochSec = nowSec))
    }

    @Test
    fun sevenDayExpiryAutoPurgesStalePendingAndLastCrashFiles() {
        val dir = tempFolder.newFolder("crash_expiry")
        val pendingFile = File(dir, CrashReporter.PENDING_FILE_NAME)
        val lastFile = File(dir, CrashReporter.LAST_FILE_NAME)
        val crashAt = 1_796_920_000L

        val report = CrashReport(
            appVersion = "2.5.0",
            versionCode = 4L,
            sdkInt = 35,
            manufacturer = "Google",
            model = "Pixel 8",
            abi = "arm64-v8a",
            threadName = "main",
            timestampSec = crashAt,
            exceptionClass = "java.lang.IllegalStateException",
            message = "Boom",
            stackTrace = "java.lang.IllegalStateException: Boom\n\tat uz.radarmap.A.b(A.kt:1)",
        )
        CrashReporter.saveCrashReport(pendingFile, lastFile, report)

        // Exactly 7 days (604_800s) is still valid
        val atBoundary = crashAt + CrashReporter.MAX_AGE_SECONDS
        assertNotNull(CrashReporter.readPendingCrash(pendingFile, nowEpochSec = atBoundary))
        assertTrue(CrashReporter.hasLastCrash(lastFile, nowEpochSec = atBoundary))

        // 1 second past 7 days -> auto-purged and returns null / false
        val expiredNow = crashAt + CrashReporter.MAX_AGE_SECONDS + 1L
        assertNull(CrashReporter.readPendingCrash(pendingFile, nowEpochSec = expiredNow))
        assertFalse("Stale pending_crash.json must be deleted", pendingFile.exists())

        assertFalse(CrashReporter.hasLastCrash(lastFile, nowEpochSec = expiredNow))
        assertFalse("Stale last_crash.json must be deleted", lastFile.exists())
        assertNull(CrashReporter.readLastCrashSummary(lastFile, nowEpochSec = expiredNow))
    }

    @Test
    fun corruptedCrashFileIsSafelyIgnoredAndCleanedUp() {
        val dir = tempFolder.newFolder("crash_corrupt")
        val pendingFile = File(dir, CrashReporter.PENDING_FILE_NAME)
        pendingFile.writeText("{not-valid-json")

        assertNull(CrashReporter.readPendingCrash(pendingFile, nowEpochSec = 1_796_920_000L))
        assertFalse("Corrupted crash file should be purged", pendingFile.exists())
    }

    @Test
    fun captureAndSaveFromThrowableSanitizesAndPersists() {
        val dir = tempFolder.newFolder("crash_capture")
        val nowSec = 1_796_920_500L
        val err = IllegalStateException(
            "Failed at 41.311081, 69.240562 for driver@example.com token=secret1234567890",
        )

        val saved = CrashReporter.captureAndSave(
            filesDir = dir,
            appVersion = "2.5.1",
            versionCode = 5L,
            thread = Thread.currentThread(),
            throwable = err,
            timestampSec = nowSec,
        )

        assertEquals("java.lang.IllegalStateException", saved.exceptionClass)
        assertFalse(saved.message.contains("41.311081"))
        assertFalse(saved.message.contains("driver@example.com"))
        assertFalse(saved.message.contains("secret1234567890"))

        val pending = CrashReporter.readPendingCrash(File(dir, CrashReporter.PENDING_FILE_NAME), nowSec + 10L)
        assertNotNull(pending)
        assertEquals(saved, pending)
        assertTrue(CrashReporter.hasLastCrash(File(dir, CrashReporter.LAST_FILE_NAME), nowSec + 10L))
    }
}
