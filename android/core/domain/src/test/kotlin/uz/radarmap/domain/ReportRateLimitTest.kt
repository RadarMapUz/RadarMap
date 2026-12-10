package uz.radarmap.domain

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 1:1 порт `ReportRateLimitTests.swift` + проверка 5 новых фраз 429 в `VoiceComposer` / `VoiceText` / `VoiceScript`.
 */
class ReportRateLimitTest {

    private val t0 = 1_800_000_000.0
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private fun body(raw: String): ByteArray = raw.toByteArray(Charsets.UTF_8)

    private fun retry(refusal: ReportRateLimit.Refusal, answers: Int): Double? =
        ReportRateLimit.retryAt(
            refusal = refusal,
            answers = answers,
            nowSec = t0,
            maxAnswers = 4,
            fallback = 125.0,
            margin = 3.0,
            minimum = 5.0,
        )

    @Test
    fun newContractReasons() {
        for (reason in ReportRateLimit.Reason.entries) {
            if (reason == ReportRateLimit.Reason.OTHER) continue
            val data = body("""{"error": "rate_limited", "reason": "${reason.wire}"}""")
            assertEquals(reason, ReportRateLimit.refusal(data).reason)
        }
        assertEquals(
            ReportRateLimit.Reason.OTHER,
            ReportRateLimit.refusal(body("""{"error": "rate_limited", "reason": "other"}""")).reason,
        )
    }

    @Test
    fun retryAfterIsReadOnlyForTooSoon() {
        val soon = ReportRateLimit.refusal(
            body("""{"error": "rate_limited", "reason": "too_soon", "retry_after": 87}"""),
        )
        assertEquals(ReportRateLimit.Refusal(ReportRateLimit.Reason.TOO_SOON, 87.0), soon)

        val cap = ReportRateLimit.refusal(
            body("""{"error": "rate_limited", "reason": "daily_cap", "retry_after": 87}"""),
        )
        assertNull(cap.retryAfter, "лимит на день временем в окне отметки не лечится")

        val bad = ReportRateLimit.refusal(
            body("""{"reason": "too_soon", "retry_after": -5}"""),
        )
        assertEquals(ReportRateLimit.Refusal(ReportRateLimit.Reason.TOO_SOON, null), bad)
    }

    @Test
    fun unknownReasonIsOther() {
        val parsed = ReportRateLimit.refusal(
            body("""{"error": "too fast", "reason": "moon_phase"}"""),
        )
        assertEquals(ReportRateLimit.Reason.OTHER, parsed.reason)
    }

    @Test
    fun legacyServerStrings() {
        assertEquals(
            ReportRateLimit.Refusal(ReportRateLimit.Reason.TOO_SOON),
            ReportRateLimit.refusal(body("""{"error": "too fast"}""")),
        )
        assertEquals(
            ReportRateLimit.Reason.TOO_MANY_ACTIVE,
            ReportRateLimit.refusal(body("""{"error": "too many active reports"}""")).reason,
        )
        assertEquals(
            ReportRateLimit.Reason.IP_CAP,
            ReportRateLimit.refusal(body("""{"error": "too many active"}""")).reason,
        )
        assertEquals(
            ReportRateLimit.Reason.DAILY_CAP,
            ReportRateLimit.refusal(body("""{"error": "too many"}""")).reason,
        )
        assertEquals(
            ReportRateLimit.Reason.OTHER,
            ReportRateLimit.refusal(body("""{"error": "slow down"}""")).reason,
        )
    }

    @Test
    fun unreadableBodyIsOther() {
        assertEquals(ReportRateLimit.Reason.OTHER, ReportRateLimit.refusal(ByteArray(0)).reason)
        assertEquals(ReportRateLimit.Reason.OTHER, ReportRateLimit.refusal(body("<html>429</html>")).reason)
        assertEquals(ReportRateLimit.Reason.OTHER, ReportRateLimit.refusal(body("""{"reason": 5}""")).reason)
        assertEquals(ReportRateLimit.Reason.OTHER, ReportRateLimit.refusal(body("""{"reason": "too_soon", "retry_after": "87"}""")).reason)
    }

    @Test
    fun onlyTooSoonIsRetried() {
        assertNotNull(retry(ReportRateLimit.Refusal(ReportRateLimit.Reason.TOO_SOON, 60.0), answers = 1))
        for (reason in listOf(
            ReportRateLimit.Reason.TOO_MANY_ACTIVE,
            ReportRateLimit.Reason.DAILY_CAP,
            ReportRateLimit.Reason.IP_CAP,
            ReportRateLimit.Reason.OTHER,
        )) {
            assertNull(retry(ReportRateLimit.Refusal(reason, 60.0), answers = 1), reason.wire)
        }
    }

    @Test
    fun retryWaitsForServerRetryAfter() {
        assertEquals(
            t0 + 90.0,
            retry(ReportRateLimit.Refusal(ReportRateLimit.Reason.TOO_SOON, 87.0), answers = 1)!!,
            1e-9,
        )
        assertEquals(
            t0 + 5.0,
            retry(ReportRateLimit.Refusal(ReportRateLimit.Reason.TOO_SOON, 0.0), answers = 2)!!,
            1e-9,
        )
    }

    @Test
    fun legacyServerWaitsFullPause() {
        assertEquals(
            t0 + 125.0,
            retry(ReportRateLimit.Refusal(ReportRateLimit.Reason.TOO_SOON), answers = 1)!!,
            1e-9,
        )
    }

    @Test
    fun retryGivesUpAfterMaxAnswers() {
        assertNotNull(retry(ReportRateLimit.Refusal(ReportRateLimit.Reason.TOO_SOON, 10.0), answers = 3))
        assertNull(retry(ReportRateLimit.Refusal(ReportRateLimit.Reason.TOO_SOON, 10.0), answers = 4))
    }

    @Test
    fun queueWaitsUntilServerMomentAcrossRelaunch() {
        val notBefore = retry(ReportRateLimit.Refusal(ReportRateLimit.Reason.TOO_SOON, 87.0), answers = 1)
        assertNotNull(notBefore)
        assertFalse(ReportQueue.isDue(count = 1, notBeforeSec = notBefore, nowSec = t0 + 60.0))
        assertTrue(ReportQueue.isDue(count = 1, notBeforeSec = notBefore, nowSec = t0 + 90.0))
        assertFalse(ReportQueue.isDue(count = 0, notBeforeSec = null, nowSec = t0))
        assertTrue(ReportQueue.isDue(count = 1, notBeforeSec = null, nowSec = t0))
    }

    @Test
    fun queuedItemKeepsAnswersAndTouchMoment() {
        val item = PendingReport(
            kind = "tripod",
            lat = 41.3,
            lon = 69.2,
            cls = "",
            atSec = t0,
            tooSoonAnswers = 2,
        )
        val encoded = json.encodeToString(PendingReport.serializer(), item)
        val restored = json.decodeFromString(PendingReport.serializer(), encoded)
        assertEquals(2, restored.tooSoonAnswers)
        assertEquals(t0, restored.atSec, 1e-9)

        val legacyJson = """{"kind":"tripod","lat":41.3,"lon":69.2,"cls":"","at":0}"""
        val legacyItem = json.decodeFromString(PendingReport.serializer(), legacyJson)
        assertNull(legacyItem.tooSoonAnswers)
        assertEquals(0.0, legacyItem.atSec, 1e-9)
    }

    @Test
    fun everyReasonHasDistinctVoicePhraseAndSegmentsInRuAndUz() {
        val phrases = ReportRateLimit.Reason.entries.map { VoiceText.rateLimitPhrase(it) }
        assertEquals(phrases.size, phrases.toSet().size)

        val ruTexts = phrases.map { VoiceText.phrase(it, VoiceLanguage.RU) }
        val uzTexts = phrases.map { VoiceText.phrase(it, VoiceLanguage.UZ) }
        assertEquals(ruTexts.size, ruTexts.toSet().size)
        assertEquals(uzTexts.size, uzTexts.toSet().size)
        assertEquals("Слишком часто, подождите минуту", VoiceText.phrase(VoiceText.rateLimitPhrase(ReportRateLimit.Reason.OTHER), VoiceLanguage.RU))
        assertEquals("Juda tez-tez, bir daqiqa kuting", VoiceText.phrase(VoiceText.rateLimitPhrase(ReportRateLimit.Reason.OTHER), VoiceLanguage.UZ))

        val expectedSegments = mapOf(
            VoiceEvent.Phrase.REPORT_TOO_SOON to SegmentId("p.report_too_soon"),
            VoiceEvent.Phrase.REPORT_TOO_SOON_QUEUED to SegmentId("p.report_too_soon_queued"),
            VoiceEvent.Phrase.REPORT_TOO_MANY_ACTIVE to SegmentId("p.report_too_many_active"),
            VoiceEvent.Phrase.REPORT_DAILY_CAP to SegmentId("p.report_daily_cap"),
            VoiceEvent.Phrase.REPORT_IP_CAP to SegmentId("p.report_ip_cap"),
        )
        for ((phrase, segId) in expectedSegments) {
            for (lang in VoiceLanguage.entries) {
                assertEquals(listOf(segId), VoiceComposer.segments(VoiceEvent.PhraseEvent(phrase), lang))
                assertEquals(VoiceText.phrase(phrase, lang), VoiceScript.phraseText(segId, lang))
            }
        }
        assertNotEquals(
            VoiceText.phrase(VoiceEvent.Phrase.REPORT_TOO_SOON_QUEUED, VoiceLanguage.RU),
            VoiceText.phrase(VoiceEvent.Phrase.REPORT_QUEUED_OFFLINE, VoiceLanguage.RU),
        )
        assertEquals(
            "Только что отмечали — отправлю через пару минут",
            VoiceText.phrase(VoiceEvent.Phrase.REPORT_TOO_SOON_QUEUED, VoiceLanguage.RU),
        )
        assertEquals(
            "Hozirgina belgilangan — bir-ikki daqiqadan soʻng yuboraman",
            VoiceText.phrase(VoiceEvent.Phrase.REPORT_TOO_SOON_QUEUED, VoiceLanguage.UZ),
        )
    }
}
