package uz.radarmap

import com.google.android.play.core.install.model.AppUpdateType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.radarmap.data.AppLanguage
import uz.radarmap.domain.DeepLink
import uz.radarmap.domain.FamilyRecipient
import java.util.Locale

class AppWiringAndLanguageTest {

    // --- resolveIsUz (P1-4) ---

    @Test
    fun resolveIsUzDetectsUzbekForSystemLocale() {
        assertTrue(resolveIsUz(AppLanguage.SYSTEM, Locale.forLanguageTag("uz")))
        assertTrue(resolveIsUz(AppLanguage.SYSTEM, Locale.forLanguageTag("uz-UZ")))
        assertFalse(resolveIsUz(AppLanguage.SYSTEM, Locale.forLanguageTag("ru")))
        assertFalse(resolveIsUz(AppLanguage.SYSTEM, Locale.forLanguageTag("ru-RU")))
        assertFalse(resolveIsUz(AppLanguage.SYSTEM, Locale.forLanguageTag("en-US")))
    }

    @Test
    fun resolveIsUzRespectsExplicitLanguageOverrides() {
        assertTrue(resolveIsUz(AppLanguage.UZ, Locale.forLanguageTag("ru-RU")))
        assertTrue(resolveIsUz(AppLanguage.UZ, Locale.US))
        assertFalse(resolveIsUz(AppLanguage.RU, Locale.forLanguageTag("uz-UZ")))
        assertFalse(resolveIsUz(AppLanguage.RU, Locale.forLanguageTag("uz")))
    }

    // --- Dynamic shortcut URI signing (P1-6) ---

    @Test
    fun dynamicShortcutUrisIncludeValidSecretAcceptedByDeepLinkParse() {
        val secret = "550e8400-e29b-41d4-a716-446655440000"
        val expectedByHost = mapOf(
            "trip" to DeepLink.StartTrip,
            "report" to DeepLink.ReportRadar,
            "home" to DeepLink.GoHome,
            "work" to DeepLink.GoWork,
        )

        for ((host, expectedLink) in expectedByHost) {
            val uri = AppShortcuts.buildSignedShortcutUri(host, secret)
            assertTrue("Shortcut URI must include ?t= token: $uri", uri.contains("?t="))
            val parsed = DeepLink.parse(uri, secret)
            assertNotNull("DeepLink.parse must accept $uri", parsed)
            assertEquals(expectedLink, parsed!!.link)
            assertTrue("Shortcut URI must be trusted internal: $uri", parsed.isTrustedInternal)

            val untrusted = DeepLink.parse(uri, "different-secret")
            assertNotNull(untrusted)
            assertFalse("Wrong secret must NOT be trusted", untrusted!!.isTrustedInternal)
        }
    }

    @Test
    fun dynamicShortcutUriEncodesSpecialCharactersInSecret() {
        val secretWithSpecialChars = "abc+def/ghi=123&x=1"
        val uri = AppShortcuts.buildSignedShortcutUri("home", secretWithSpecialChars)
        val parsed = DeepLink.parse(uri, secretWithSpecialChars)
        assertNotNull(parsed)
        assertEquals(DeepLink.GoHome, parsed!!.link)
        assertTrue(parsed.isTrustedInternal)
    }

    @Test
    fun dynamicShortcutUriWithoutSecretIsUntrusted() {
        val uri = AppShortcuts.buildSignedShortcutUri("trip", null)
        assertEquals("radarmap://trip", uri)
        val parsed = DeepLink.parse(uri, "expected-secret")
        assertNotNull(parsed)
        assertEquals(DeepLink.StartTrip, parsed!!.link)
        assertFalse(parsed.isTrustedInternal)
    }

    // --- Family pause window FAMILY_PAUSE_UNTIL (P0-5) ---

    @Test
    fun familyPauseWindowDistinguishesActiveVsExpired() {
        val now = 1_765_000_000L
        assertFalse(isFamilyPauseActive(pauseUntilEpochSec = null, nowEpochSec = now))
        assertFalse(isFamilyPauseActive(pauseUntilEpochSec = 0L, nowEpochSec = now))
        assertFalse(isFamilyPauseActive(pauseUntilEpochSec = now - 1L, nowEpochSec = now))
        assertFalse(isFamilyPauseActive(pauseUntilEpochSec = now, nowEpochSec = now))
        assertTrue(isFamilyPauseActive(pauseUntilEpochSec = now + 1L, nowEpochSec = now))
        assertTrue(isFamilyPauseActive(pauseUntilEpochSec = now + 3600L, nowEpochSec = now))
    }

    @Test
    fun shouldShareFamilyEtaHonorsPauseWindowAndRecipientRules() {
        val now = 1_765_000_000L
        val homeOnly = FamilyRecipient(id = "r1", name = "Мама", everyTrip = false, enabled = true)
        val everyTrip = FamilyRecipient(id = "r2", name = "Жена", everyTrip = true, enabled = true)
        val disabled = FamilyRecipient(id = "r3", name = "Брат", everyTrip = true, enabled = false)

        // Active pause blocks sharing even during an active trip
        assertFalse(
            shouldShareFamilyEta(
                isTripActive = true,
                etaEnabled = true,
                pausedThisTrip = false,
                pauseUntilEpochSec = now + 600L,
                nowEpochSec = now,
                recipients = listOf(everyTrip),
                goingHome = true,
            ),
        )

        // Expired pause resumes sharing for eligible recipients
        assertTrue(
            shouldShareFamilyEta(
                isTripActive = true,
                etaEnabled = true,
                pausedThisTrip = false,
                pauseUntilEpochSec = now - 60L,
                nowEpochSec = now,
                recipients = listOf(everyTrip),
                goingHome = false,
            ),
        )

        // Home-only recipient shares only when heading home
        assertFalse(
            shouldShareFamilyEta(
                isTripActive = true,
                etaEnabled = true,
                pausedThisTrip = false,
                pauseUntilEpochSec = 0L,
                nowEpochSec = now,
                recipients = listOf(homeOnly, disabled),
                goingHome = false,
            ),
        )
        assertTrue(
            shouldShareFamilyEta(
                isTripActive = true,
                etaEnabled = true,
                pausedThisTrip = false,
                pauseUntilEpochSec = 0L,
                nowEpochSec = now,
                recipients = listOf(homeOnly, disabled),
                goingHome = true,
            ),
        )

        // Per-trip pause blocks sharing
        assertFalse(
            shouldShareFamilyEta(
                isTripActive = true,
                etaEnabled = true,
                pausedThisTrip = true,
                pauseUntilEpochSec = 0L,
                nowEpochSec = now,
                recipients = listOf(everyTrip),
                goingHome = true,
            ),
        )
    }

    @Test
    fun playUpdatePolicyRespectsActiveTripAnd72hCooldown() {
        val now = 1_800_000_000_000L
        // Active trip suppresses flexible updates
        assertNull(
            PlayUpdateController.decideUpdateFlow(
                forceImmediate = false,
                isTripActive = true,
                immediateAllowed = true,
                flexibleAllowed = true,
                lastPromptEpochMs = 0L,
                nowEpochMs = now,
            ),
        )
        // Forced minVersion update uses IMMEDIATE even if trip is active
        assertEquals(
            AppUpdateType.IMMEDIATE,
            PlayUpdateController.decideUpdateFlow(
                forceImmediate = true,
                isTripActive = true,
                immediateAllowed = true,
                flexibleAllowed = true,
                lastPromptEpochMs = now - 1_000L,
                nowEpochMs = now,
            ),
        )
        // Within 72h cooldown suppresses flexible prompt
        assertNull(
            PlayUpdateController.decideUpdateFlow(
                forceImmediate = false,
                isTripActive = false,
                immediateAllowed = true,
                flexibleAllowed = true,
                lastPromptEpochMs = now - (PlayUpdateController.FLEXIBLE_COOLDOWN_MS - 60_000L),
                nowEpochMs = now,
            ),
        )
        // After 72h cooldown in idle triggers FLEXIBLE
        assertEquals(
            AppUpdateType.FLEXIBLE,
            PlayUpdateController.decideUpdateFlow(
                forceImmediate = false,
                isTripActive = false,
                immediateAllowed = true,
                flexibleAllowed = true,
                lastPromptEpochMs = now - (PlayUpdateController.FLEXIBLE_COOLDOWN_MS + 60_000L),
                nowEpochMs = now,
            ),
        )
    }
}
