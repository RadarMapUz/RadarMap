package uz.radarmap.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.radarmap.data.AppSettingsState
import uz.radarmap.data.VoiceMode

class SettingsSummaryAndVoiceParityTest {

    @Test
    fun alertsSummary_isCompactAcrossAllVoiceModesRuAndUz() {
        val smart5 = AppSettingsState(voiceMode = VoiceMode.SMART, overspeedToleranceKmh = 5, speedLimitsEnabled = true)
        assertEquals("Умный · +5", formatAlertsSummary(smart5, isUz = false))
        assertEquals("Oshganda · +5", formatAlertsSummary(smart5, isUz = true))

        val smart0 = AppSettingsState(voiceMode = VoiceMode.SMART, overspeedToleranceKmh = 0, speedLimitsEnabled = true)
        assertEquals("Умный · 0", formatAlertsSummary(smart0, isUz = false))
        assertEquals("Oshganda · 0", formatAlertsSummary(smart0, isUz = true))

        val always10 = AppSettingsState(voiceMode = VoiceMode.ALWAYS, overspeedToleranceKmh = 10, speedLimitsEnabled = true)
        assertEquals("Обо всех · +10", formatAlertsSummary(always10, isUz = false))
        assertEquals("Barchasi · +10", formatAlertsSummary(always10, isUz = true))

        val off = AppSettingsState(voiceMode = VoiceMode.OFF, overspeedToleranceKmh = 5, speedLimitsEnabled = true)
        assertEquals("Без голоса", formatAlertsSummary(off, isUz = false))
        assertEquals("Ovozsiz", formatAlertsSummary(off, isUz = true))

        val muted = AppSettingsState(voiceMode = VoiceMode.ALWAYS, muteUntilTripEnd = true)
        assertEquals("Без звука", formatAlertsSummary(muted, isUz = false))
        assertEquals("Ovozsiz", formatAlertsSummary(muted, isUz = true))
    }

    @Test
    fun searchIndex_hidesAlertLengthUnlessVoiceModeAlways() {
        val whenAlways = SettingsSearchIndex.filter("длина фраз", voiceMode = VoiceMode.ALWAYS)
        assertTrue(whenAlways.any { it.titleRu == "Длина фраз" })

        val whenSmart = SettingsSearchIndex.filter("длина фраз", voiceMode = VoiceMode.SMART)
        assertFalse(whenSmart.any { it.titleRu == "Длина фраз" })

        val whenOff = SettingsSearchIndex.filter("ночь", voiceMode = VoiceMode.OFF)
        assertFalse(whenOff.any { it.titleRu == "Ночью короче" })
    }

    @Test
    fun feedbackMessageWithCrash_appendsOnlyWhenOptedInAndPresent() {
        val summary = "--- Crash Diagnostic ---\nException: java.lang.IllegalStateException: boom"
        assertEquals(
            "Вылетает на карте\n\n$summary",
            buildFeedbackMessageWithCrash("  Вылетает на карте  ", attachCrashLog = true, crashSummary = summary),
        )
        assertEquals(
            "Вылетает на карте",
            buildFeedbackMessageWithCrash("  Вылетает на карте  ", attachCrashLog = false, crashSummary = summary),
        )
        assertEquals(
            "Вылетает на карте",
            buildFeedbackMessageWithCrash("Вылетает на карте", attachCrashLog = true, crashSummary = null),
        )
        assertEquals(
            "Вылетает на карте",
            buildFeedbackMessageWithCrash("Вылетает на карте", attachCrashLog = true, crashSummary = "   "),
        )
    }
}
