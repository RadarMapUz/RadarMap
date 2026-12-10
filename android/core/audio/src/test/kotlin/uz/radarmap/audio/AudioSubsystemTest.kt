package uz.radarmap.audio

import android.media.AudioManager
import android.speech.tts.TextToSpeech
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.radarmap.crypto.OtaSignature
import uz.radarmap.data.AppSettingsState
import uz.radarmap.data.AudioOutputRoute
import uz.radarmap.data.VoiceGender
import uz.radarmap.data.VoiceMode
import uz.radarmap.domain.SegmentId
import uz.radarmap.domain.VoiceLanguage
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AudioSubsystemTest {

    // ==================== shouldSuppressForCall (Dashcam / HFP fix) ====================

    @Test
    fun shouldSuppressForCallAllowsNormalModeAndOwnScoBlocksRealCalls() {
        // MODE_NORMAL never suppresses alerts (even when a background dashcam holds mic recording).
        assertFalse(AlertPlayer.shouldSuppressForCall(AudioManager.MODE_NORMAL, ownScoActive = false))
        assertFalse(AlertPlayer.shouldSuppressForCall(AudioManager.MODE_NORMAL, ownScoActive = true))

        // Real cellular call or incoming ringtone always suppresses speech.
        assertTrue(AlertPlayer.shouldSuppressForCall(AudioManager.MODE_IN_CALL, ownScoActive = false))
        assertTrue(AlertPlayer.shouldSuppressForCall(AudioManager.MODE_IN_CALL, ownScoActive = true))
        assertTrue(AlertPlayer.shouldSuppressForCall(AudioManager.MODE_RINGTONE, ownScoActive = false))
        assertTrue(AlertPlayer.shouldSuppressForCall(AudioManager.MODE_RINGTONE, ownScoActive = true))

        // MODE_IN_COMMUNICATION suppresses third-party VoIP calls, but NOT our own HFP/SCO alert routing.
        assertTrue(AlertPlayer.shouldSuppressForCall(AudioManager.MODE_IN_COMMUNICATION, ownScoActive = false))
        assertFalse(AlertPlayer.shouldSuppressForCall(AudioManager.MODE_IN_COMMUNICATION, ownScoActive = true))
    }

    @Test
    fun activeVolumeStreamMatchesSelectedAudioOutputRoute() {
        assertEquals(AudioManager.STREAM_VOICE_CALL, AlertPlayer.activeVolumeStream(AudioOutputRoute.BLUETOOTH_HFP))
        assertEquals(AudioManager.STREAM_MUSIC, AlertPlayer.activeVolumeStream(AudioOutputRoute.AUTO))
        assertEquals(AudioManager.STREAM_MUSIC, AlertPlayer.activeVolumeStream(AudioOutputRoute.PHONE_SPEAKER))
    }

    // ==================== chooseTtsLocale (Unchecked locale & Turkish fallback fix) ====================

    @Test
    fun chooseTtsLocalePrefersNativeUzbekWithoutTranslit() {
        val choice = AlertPlayer.chooseTtsLocale(VoiceLanguage.UZ) { locale ->
            if (locale.language == "uz") TextToSpeech.LANG_AVAILABLE else TextToSpeech.LANG_NOT_SUPPORTED
        }
        assertNotNull(choice.locale)
        assertEquals("uz", choice.locale!!.language)
        assertFalse(choice.useTurkishTranslit)
    }

    @Test
    fun chooseTtsLocaleUsesBaseUzbekWhenCountryVariantMissing() {
        val choice = AlertPlayer.chooseTtsLocale(VoiceLanguage.UZ) { locale ->
            when {
                locale.language == "uz" && locale.country.isEmpty() -> TextToSpeech.LANG_AVAILABLE
                locale.language == "tr" -> TextToSpeech.LANG_COUNTRY_AVAILABLE
                else -> TextToSpeech.LANG_MISSING_DATA
            }
        }
        assertEquals(AlertPlayer.LOCALE_UZ_BASE, choice.locale)
        assertFalse(choice.useTurkishTranslit)
    }

    @Test
    fun chooseTtsLocaleFallsBackToTurkishWithTranslitOnlyWhenTurkishAvailable() {
        val choice = AlertPlayer.chooseTtsLocale(VoiceLanguage.UZ) { locale ->
            if (locale == AlertPlayer.LOCALE_TR) {
                TextToSpeech.LANG_COUNTRY_AVAILABLE
            } else {
                TextToSpeech.LANG_MISSING_DATA
            }
        }
        assertEquals(AlertPlayer.LOCALE_TR, choice.locale)
        assertTrue(choice.useTurkishTranslit)
    }

    @Test
    fun chooseTtsLocaleDoesNotBlindlyForceTurkishWhenMissingOnHuaweiOrXiaomi() {
        // GMS-free Huawei/Xiaomi: neither uz nor tr is installed, ru-RU is available -> falls back to ru-RU cleanly.
        val withRussian = AlertPlayer.chooseTtsLocale(
            language = VoiceLanguage.UZ,
            defaultLocale = Locale.US,
        ) { locale ->
            if (locale == AlertPlayer.LOCALE_RU) {
                TextToSpeech.LANG_COUNTRY_AVAILABLE
            } else {
                TextToSpeech.LANG_NOT_SUPPORTED
            }
        }
        assertEquals(AlertPlayer.LOCALE_RU, withRussian.locale)
        assertFalse(withRussian.useTurkishTranslit)
        assertNotEquals("tr", withRussian.locale?.language)

        // When uz, tr, and ru are all missing and device default is English -> returns null (no garbled English!).
        val onlyEnglish = AlertPlayer.chooseTtsLocale(
            language = VoiceLanguage.UZ,
            defaultLocale = Locale.US,
        ) { locale ->
            if (locale.language == "en") TextToSpeech.LANG_COUNTRY_AVAILABLE else TextToSpeech.LANG_NOT_SUPPORTED
        }
        assertNull(onlyEnglish.locale)
        assertFalse(onlyEnglish.useTurkishTranslit)

        // When nothing at all is installed -> returns null cleanly (beep/vibration still fire).
        val nothingInstalled = AlertPlayer.chooseTtsLocale(
            language = VoiceLanguage.UZ,
            defaultLocale = Locale.forLanguageTag("kk-KZ"),
        ) { TextToSpeech.LANG_MISSING_DATA }
        assertNull(nothingInstalled.locale)
        assertFalse(nothingInstalled.useTurkishTranslit)

        // Non-English available device default (e.g., kk-KZ) can serve as graceful last resort.
        val nonEnglishDefault = AlertPlayer.chooseTtsLocale(
            language = VoiceLanguage.UZ,
            defaultLocale = Locale.forLanguageTag("kk-KZ"),
        ) { locale ->
            if (locale.language == "kk") TextToSpeech.LANG_AVAILABLE else TextToSpeech.LANG_NOT_SUPPORTED
        }
        assertEquals("kk", nonEnglishDefault.locale?.language)
        assertFalse(nonEnglishDefault.useTurkishTranslit)
    }

    @Test
    fun chooseTtsLocaleVerifiesRussianAvailability() {
        val available = AlertPlayer.chooseTtsLocale(VoiceLanguage.RU) { locale ->
            if (locale == AlertPlayer.LOCALE_RU) TextToSpeech.LANG_COUNTRY_AVAILABLE else TextToSpeech.LANG_NOT_SUPPORTED
        }
        assertEquals(AlertPlayer.LOCALE_RU, available.locale)
        assertFalse(available.useTurkishTranslit)

        val missing = AlertPlayer.chooseTtsLocale(VoiceLanguage.RU) { TextToSpeech.LANG_MISSING_DATA }
        assertNull(missing.locale)
        assertFalse(missing.useTurkishTranslit)
    }

    // ==================== SoundMode.fromSettings ====================

    @Test
    fun soundModeFromSettingsCoversAllCombinations() {
        assertEquals(
            SoundMode.SILENT,
            SoundMode.fromSettings(AppSettingsState(soundEnabled = false, beepEnabled = true, voiceMode = VoiceMode.ALWAYS)),
        )
        assertEquals(
            SoundMode.SILENT,
            SoundMode.fromSettings(AppSettingsState(soundEnabled = true, muteUntilTripEnd = true, beepEnabled = true, voiceMode = VoiceMode.ALWAYS)),
        )
        assertEquals(
            SoundMode.ALL,
            SoundMode.fromSettings(AppSettingsState(soundEnabled = true, muteUntilTripEnd = false, beepEnabled = true, voiceMode = VoiceMode.ALWAYS)),
        )
        assertEquals(
            SoundMode.ALL,
            SoundMode.fromSettings(AppSettingsState(soundEnabled = true, beepEnabled = true, voiceMode = VoiceMode.SMART)),
        )
        assertEquals(
            SoundMode.BEEP_ONLY,
            SoundMode.fromSettings(AppSettingsState(soundEnabled = true, beepEnabled = true, voiceMode = VoiceMode.OFF)),
        )
        assertEquals(
            SoundMode.VOICE_ONLY,
            SoundMode.fromSettings(AppSettingsState(soundEnabled = true, beepEnabled = false, voiceMode = VoiceMode.SMART)),
        )
        assertEquals(
            SoundMode.SILENT,
            SoundMode.fromSettings(AppSettingsState(soundEnabled = true, beepEnabled = false, voiceMode = VoiceMode.OFF)),
        )

        assertTrue(SoundMode.ALL.allowsBeep && SoundMode.ALL.allowsVoice)
        assertTrue(SoundMode.BEEP_ONLY.allowsBeep && !SoundMode.BEEP_ONLY.allowsVoice)
        assertTrue(!SoundMode.VOICE_ONLY.allowsBeep && SoundMode.VOICE_ONLY.allowsVoice)
        assertTrue(!SoundMode.SILENT.allowsBeep && !SoundMode.SILENT.allowsVoice)
    }

    // ==================== SegmentPlayer drain deadline & stall detection ====================

    @Test
    fun segmentPlayerDrainDeadlineAndStallDetectionPreventHalHangs() {
        val (expectedEnd, deadline) = SegmentPlayer.computeDrainDeadlines(
            playbackStartMs = 10_000L,
            durationSec = 2.4,
        )
        assertEquals(12_400L, expectedEnd)
        assertEquals(12_900L, deadline)

        // Normal advancing head -> never breaks on stall.
        assertFalse(
            SegmentPlayer.shouldBreakDrainOnStall(
                headPosition = 12_000,
                stagnantPolls = 0,
                stalledDurationMs = 0L,
                nowMs = 11_000L,
                expectedEndMs = expectedEnd,
            ),
        )

        // Head started moving (>0) and froze for 12 consecutive polls -> break cleanly.
        assertTrue(
            SegmentPlayer.shouldBreakDrainOnStall(
                headPosition = 47_936,
                stagnantPolls = SegmentPlayer.MAX_STAGNANT_DRAIN_POLLS,
                stalledDurationMs = 180L,
                nowMs = 12_200L,
                expectedEndMs = expectedEnd,
            ),
        )

        // Head started moving (>0) and stalled >= 250ms -> break cleanly even with fewer polls.
        assertTrue(
            SegmentPlayer.shouldBreakDrainOnStall(
                headPosition = 47_936,
                stagnantPolls = 4,
                stalledDurationMs = SegmentPlayer.DRAIN_STALL_TIMEOUT_MS,
                nowMs = 12_500L,
                expectedEndMs = expectedEnd,
            ),
        )

        // Head still 0 BEFORE expectedEnd (e.g., BT SCO starting up) -> do NOT cut off early.
        assertFalse(
            SegmentPlayer.shouldBreakDrainOnStall(
                headPosition = 0,
                stagnantPolls = 15,
                stalledDurationMs = 260L,
                nowMs = 11_500L,
                expectedEndMs = expectedEnd,
            ),
        )

        // Head stuck at 0 PAST expectedEnd + stall threshold -> break cleanly.
        assertTrue(
            SegmentPlayer.shouldBreakDrainOnStall(
                headPosition = 0,
                stagnantPolls = SegmentPlayer.MAX_STAGNANT_DRAIN_POLLS,
                stalledDurationMs = 250L,
                nowMs = expectedEnd + 10L,
                expectedEndMs = expectedEnd,
            ),
        )
    }

    // ==================== VoicePackManager defaultPackId, hasPackForLanguage & atomic cache ====================

    @Test
    fun voicePackManagerDefaultPackIdAndLanguageAvailabilityHelper() {
        assertEquals("voice-uz-female", VoicePackManager.defaultPackId(VoiceLanguage.UZ, VoiceGender.FEMALE))
        assertEquals("voice-uz-male", VoicePackManager.defaultPackId(VoiceLanguage.UZ, VoiceGender.MALE))
        assertEquals("voice-ru-female", VoicePackManager.defaultPackId(VoiceLanguage.RU, VoiceGender.FEMALE))
        assertEquals("voice-ru-male", VoicePackManager.defaultPackId(VoiceLanguage.RU, VoiceGender.MALE))

        // Before loadPacks(): bundled defaults have Uzbek packs, not Russian.
        assertTrue(
            VoicePackManager.hasPackForLanguage(
                language = VoiceLanguage.UZ,
                loadedPacks = emptyMap(),
                bundledPackIds = VoicePackManager.BUNDLED_PACK_IDS,
            ),
        )
        assertFalse(
            VoicePackManager.hasPackForLanguage(
                language = VoiceLanguage.RU,
                loadedPacks = emptyMap(),
                bundledPackIds = VoicePackManager.BUNDLED_PACK_IDS,
            ),
        )

        // Downloaded RU pack directory makes RU available even before loadPacks() completes.
        assertTrue(
            VoicePackManager.hasPackForLanguage(
                language = VoiceLanguage.RU,
                loadedPacks = emptyMap(),
                bundledPackIds = VoicePackManager.BUNDLED_PACK_IDS,
                downloadedPackIds = listOf("voice-ru-female"),
            ),
        )

        // Empty availableSegments in a loaded pack must not falsely report availability.
        val emptyRuPack = VoicePack(
            id = "voice-ru-female",
            source = VoicePackSource.Asset("Voice/voice-ru-female"),
            manifest = VoicePackManifest(
                format = 1,
                language = VoiceLanguage.RU,
                placeholder = false,
                sampleRate = 24_000,
                channels = 1,
                bitrate = 64_000,
                voiceDescription = "test",
                segments = emptyMap(),
            ),
            availableSegments = emptySet(),
        )
        assertFalse(
            VoicePackManager.hasPackForLanguage(
                language = VoiceLanguage.RU,
                loadedPacks = mapOf(emptyRuPack.id to emptyRuPack),
                bundledPackIds = emptyList(),
            ),
        )
    }

    @Test
    fun voicePackManagerAtomicCacheSwapNeverExposesEmptyMapDuringConcurrentReloads() = runBlocking {
        val tempDir = Files.createTempDirectory("radarmap_voice_pack_test").toFile()
        try {
            val clipBytes = "fake-aac-segment-payload".toByteArray(Charsets.UTF_8)
            val clipSha = OtaSignature.sha256Hex(clipBytes)
            val manifestJson = """
                {
                  "format": 1,
                  "language": "uz",
                  "placeholder": false,
                  "sampleRate": 24000,
                  "channels": 1,
                  "bitrate": 64000,
                  "voice": "uz-test",
                  "segments": {
                    "kind.camera": {
                      "file": "kind.camera.m4a",
                      "duration": 0.42,
                      "sha256": "$clipSha"
                    }
                  }
                }
            """.trimIndent().toByteArray(Charsets.UTF_8)

            // Write a real disk pack under downloadedRoot/voice-uz-female
            val packDir = File(tempDir, VoicePackManager.PACK_UZ_FEMALE).apply { mkdirs() }
            File(packDir, "manifest.json").writeBytes(manifestJson)
            File(packDir, "kind.camera.m4a").writeBytes(clipBytes)

            val manager = VoicePackManager(
                downloadedRoot = tempDir,
                assetLister = { path ->
                    when (path) {
                        VoicePackManager.ASSETS_VOICE_ROOT -> listOf(VoicePackManager.PACK_UZ_FEMALE)
                        "${VoicePackManager.ASSETS_VOICE_ROOT}/${VoicePackManager.PACK_UZ_FEMALE}" ->
                            listOf("manifest.json", "kind.camera.m4a")
                        else -> emptyList()
                    }
                },
                assetOpener = { path ->
                    when (path) {
                        "${VoicePackManager.ASSETS_VOICE_ROOT}/${VoicePackManager.PACK_UZ_FEMALE}/manifest.json" ->
                            manifestJson
                        "${VoicePackManager.ASSETS_VOICE_ROOT}/${VoicePackManager.PACK_UZ_FEMALE}/kind.camera.m4a" ->
                            clipBytes
                        else -> null
                    }
                },
            )

            // Before loadPacks(): UZ available via bundled/downloaded check, RU not available.
            assertTrue(manager.hasPackForLanguage(VoiceLanguage.UZ))
            assertFalse(manager.hasPackForLanguage(VoiceLanguage.RU))

            // Initial load populates cache atomically.
            val initial = manager.loadPacks()
            assertEquals(listOf(VoicePackManager.PACK_UZ_FEMALE), initial.keys.toList())
            assertTrue(manager.isReady.value)
            assertTrue(manager.hasPackForLanguage(VoiceLanguage.UZ))
            assertFalse(manager.hasPackForLanguage(VoiceLanguage.RU))
            assertTrue(manager.verifyPackIntegrity(VoicePackManager.PACK_UZ_FEMALE).isEmpty())

            // Stress test: reload packs repeatedly on IO while readers concurrently read packCache.
            // With atomic immutable map swap, readers must NEVER see an empty intermediate map!
            val reloading = AtomicBoolean(true)
            val emptyObservations = AtomicInteger(0)
            val totalReads = AtomicInteger(0)

            val readerJobs = List(4) {
                launch(Dispatchers.Default) {
                    while (reloading.get()) {
                        val ids = manager.availablePackIds(VoiceLanguage.UZ)
                        val hasUz = manager.hasPackForLanguage(VoiceLanguage.UZ)
                        val pack = manager.pack(VoicePackManager.PACK_UZ_FEMALE)
                        totalReads.incrementAndGet()
                        if (ids.isEmpty() || !hasUz || pack == null || SegmentId("kind.camera") !in pack.availableSegments) {
                            emptyObservations.incrementAndGet()
                        }
                    }
                }
            }

            repeat(50) {
                manager.loadPacks()
            }
            reloading.set(false)
            readerJobs.forEach { it.join() }

            assertTrue("Expected concurrent reads during reload", totalReads.get() > 0)
            assertEquals(
                "Atomic cache swap must never expose empty intermediate state to readers",
                0,
                emptyObservations.get(),
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
