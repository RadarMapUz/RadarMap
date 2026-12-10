package uz.radarmap.data

import android.content.SharedPreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.radarmap.domain.PassedCamera
import uz.radarmap.domain.TripBackup
import uz.radarmap.domain.TripRecord
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.GeneralSecurityException
import java.time.ZoneOffset
import java.time.ZonedDateTime

class SecretStoreAndTripMergeTest {

    // ==================== SecretStore Keystore corruption recovery ====================

    @Test
    fun corruptKeysetFailureTriggersPurgeAndRetryAndUsesAead() {
        val prefs = InMemorySharedPreferences()
        prefs.edit().putString(SecretStore.KEYSET_NAME, "corrupted-ciphertext-keyset").commit()

        var createAttempts = 0
        var purgeCount = 0
        AeadConfig.register()
        val workingAead = KeysetHandle.generateNew(KeyTemplates.get("AES256_GCM"))
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)

        val store = SecretStore(
            prefsProvider = { prefs },
            keysetInitializer = object : SecretStore.KeysetInitializer {
                override fun createAead(): Aead {
                    createAttempts++
                    if (createAttempts == 1) {
                        throw GeneralSecurityException("Keystore key permanently invalidated")
                    }
                    return workingAead
                }

                override fun purgeCorruptedKeyset() {
                    purgeCount++
                    prefs.edit().remove(SecretStore.KEYSET_NAME).commit()
                }
            },
        )

        store.putSecret("family-1", "super-secret-write-key")

        assertEquals(2, createAttempts)
        assertEquals(1, purgeCount)
        assertFalse(prefs.contains(SecretStore.KEYSET_NAME))

        val storedRaw = prefs.getString(SecretStore.KEY_PREFIX + "family-1", null)
        assertNotNull(storedRaw)
        assertTrue("Expected AEAD enc: prefix, got $storedRaw", storedRaw!!.startsWith("enc:"))
        assertFalse(storedRaw.startsWith("raw:"))
        assertFalse(storedRaw.contains("super-secret-write-key"))
        assertEquals("super-secret-write-key", store.getSecret("family-1"))

        // Повторная запись переиспользует кэшированный AEAD без повторной инициализации
        store.putSecret("family-2", "second-secret")
        assertEquals(2, createAttempts)
        assertEquals("second-secret", store.getSecret("family-2"))
    }

    @Test
    fun ioExceptionCorruptProtoKeysetAlsoTriggersPurgeAndRecovers() {
        val prefs = InMemorySharedPreferences()
        var createAttempts = 0
        var purgeCount = 0

        val store = SecretStore(
            prefsProvider = { prefs },
            keysetInitializer = object : SecretStore.KeysetInitializer {
                override fun createAead(): Aead {
                    createAttempts++
                    if (createAttempts == 1) {
                        throw IOException("InvalidProtocolBufferException: truncated keyset")
                    }
                    return TestXorAead()
                }

                override fun purgeCorruptedKeyset() {
                    purgeCount++
                }
            },
        )

        store.putSecret("eta-1", "write-key-abc")
        assertEquals(2, createAttempts)
        assertEquals(1, purgeCount)
        assertTrue(prefs.getString(SecretStore.KEY_PREFIX + "eta-1", "")!!.startsWith("enc:"))
        assertEquals("write-key-abc", store.getSecret("eta-1"))
    }

    @Test
    fun doubleKeystoreFailureFallsBackToRawWithoutCrashing() {
        val prefs = InMemorySharedPreferences()
        var createAttempts = 0
        var purgeCount = 0

        val store = SecretStore(
            prefsProvider = { prefs },
            keysetInitializer = object : SecretStore.KeysetInitializer {
                override fun createAead(): Aead {
                    createAttempts++
                    throw GeneralSecurityException("OEM Keystore permanently broken")
                }

                override fun purgeCorruptedKeyset() {
                    purgeCount++
                }
            },
        )

        store.putSecret("fallback-1", "plain-write-key")
        assertEquals(2, createAttempts)
        assertEquals(1, purgeCount)
        assertTrue(prefs.getString(SecretStore.KEY_PREFIX + "fallback-1", "")!!.startsWith("raw:"))
        assertEquals("plain-write-key", store.getSecret("fallback-1"))
    }

    @Test
    fun appSettingsSnapshotAudioRouteAndAtomicEnableSoundWorkOnDataStore() = runBlocking {
        val dir = Files.createTempDirectory("radarmap_settings_test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val ds = PreferenceDataStoreFactory.create(
                scope = scope,
                produceFile = { File(dir, "radarmap_settings.preferences_pb") },
            )
            val settings = AppSettings(ds, scope)

            val initial = settings.snapshot()
            assertEquals(VoiceMode.SMART, initial.voiceMode)
            assertEquals(AudioOutputRoute.AUTO, initial.audioOutputRoute)
            assertEquals("auto", AudioOutputRoute.AUTO.wire)
            assertEquals("hfp", AudioOutputRoute.BLUETOOTH_HFP.wire)
            assertEquals("speaker", AudioOutputRoute.PHONE_SPEAKER.wire)

            settings.setAudioOutputRoute(AudioOutputRoute.BLUETOOTH_HFP)
            settings.setMuteUntilTripEnd(true)
            settings.setSoundEnabled(false)
            val muted = settings.snapshot()
            assertEquals(AudioOutputRoute.BLUETOOTH_HFP, muted.audioOutputRoute)
            assertTrue(muted.muteUntilTripEnd)
            assertFalse(muted.soundEnabled)

            settings.enableSoundForTrip(VoiceMode.ALWAYS)
            val restored = settings.snapshot()
            assertFalse(restored.muteUntilTripEnd)
            assertTrue(restored.soundEnabled)
            assertEquals(VoiceMode.ALWAYS, restored.voiceMode)
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    // ==================== TripStore automatic pit-stop merge ====================

    @Test
    fun shortPitStopAutoMergesIntoSingleTripWithoutDoubleCounting() = runBlocking {
        val dir = Files.createTempDirectory("radarmap_trip_merge_ok").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = TripStore(dir, scope)
            store.loadInitial()

            val dayStart = ZonedDateTime.of(2026, 10, 5, 9, 0, 0, 0, ZoneOffset.UTC).toEpochSecond().toDouble()
            val leg1End = dayStart + 1200.0 // 20 мин езды
            val leg2Start = leg1End + 300.0 // 5 мин заправка/кофе
            val leg2End = leg2Start + 900.0 // 15 мин езды

            val pass1 = PassedCamera(
                id = "p-1",
                cameraId = 101,
                typeRaw = "Стационар радар",
                location = "Бунёдкор",
                speedKmh = 58.0,
                dateEpochSec = dayStart + 600.0,
                limitKmh = 60,
            )
            val pass2 = PassedCamera(
                id = "p-2",
                cameraId = 102,
                typeRaw = "Стационар радар",
                location = "Амир Темур",
                speedKmh = 60.0,
                dateEpochSec = leg2Start + 400.0,
                limitKmh = 60,
            )

            val leg1 = TripRecord(
                id = dayStart,
                startedAtEpochSec = dayStart,
                endedAtEpochSec = leg1End,
                distanceMeters = 8_000.0,
                maxSpeedKmh = 70.0,
                passed = listOf(pass1),
                startLat = 41.3000,
                startLon = 69.2700,
                endLat = 41.3150,
                endLon = 69.2800,
                score = 100.0,
                endedManually = false,
            )
            val leg2 = TripRecord(
                id = leg2Start,
                startedAtEpochSec = leg2Start,
                endedAtEpochSec = leg2End,
                distanceMeters = 6_500.0,
                maxSpeedKmh = 76.0,
                passed = listOf(pass2),
                // Старт в ~35 м от финиша leg1 (заправка)
                startLat = 41.3153,
                startLon = 69.2801,
                endLat = 41.3300,
                endLon = 69.2950,
                score = 100.0,
                endedManually = false,
            )

            store.recordTrip(leg1, nowEpochSec = leg1End + 5.0, zone = ZoneOffset.UTC)
            store.recordTrip(leg2, nowEpochSec = leg2End + 5.0, stopId = "pitstop-1", zone = ZoneOffset.UTC)

            assertEquals(1, store.history.value.size)
            val merged = store.history.value.single()
            assertEquals(leg1.id, merged.id, 1e-6)
            assertEquals(14_500.0, merged.distanceMeters, 1e-6)
            assertEquals(76.0, merged.maxSpeedKmh, 1e-6)
            assertEquals(2, merged.passed.size)
            assertEquals(1, merged.stops?.size)
            assertEquals(300.0, merged.stops!!.single().duration, 1e-6)
            assertEquals(2100.0, merged.movingDuration, 1e-6)

            // Дневная сводка и пожизненные счётчики не удваивают поездку
            val day = store.days.value.single()
            assertEquals(1, day.trips)
            assertEquals(14_500.0, day.distanceMeters, 1e-6)
            assertEquals(2, day.cameraPasses)

            val life = store.lifetime.value
            assertEquals(1, life.trips)
            assertEquals(14_500.0, life.distanceMeters, 1e-6)
            assertEquals(2, life.camerasPassed)
            assertEquals(1, life.cleanStreak)

            // Экспорт и повторный импорт через TripStore совместим с iOS Apple epoch
            val exported = store.exportBackup(appVersion = "2.6.0")
            val decoded = TripBackup.fromJson(exported)
            assertEquals(1, decoded.history.size)
            assertEquals(leg1.startedAtEpochSec, decoded.history.single().startedAtEpochSec, 1e-6)
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun separateTripsDoNotAutoMergeWhenManualLongGapOrFarAway() = runBlocking {
        val dir = Files.createTempDirectory("radarmap_trip_merge_sep").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = TripStore(dir, scope)
            store.loadInitial()

            val t0 = ZonedDateTime.of(2026, 10, 6, 8, 0, 0, 0, ZoneOffset.UTC).toEpochSecond().toDouble()

            // Поездка 1 завершена вручную -> следующая через 5 мин НЕ склеивается
            val manualTrip = TripRecord(
                id = t0,
                startedAtEpochSec = t0,
                endedAtEpochSec = t0 + 900.0,
                distanceMeters = 5_000.0,
                maxSpeedKmh = 60.0,
                startLat = 41.3000,
                startLon = 69.2700,
                endLat = 41.3100,
                endLon = 69.2800,
                endedManually = true,
            )
            val afterManual = TripRecord(
                id = t0 + 1200.0,
                startedAtEpochSec = t0 + 1200.0,
                endedAtEpochSec = t0 + 2100.0,
                distanceMeters = 4_000.0,
                maxSpeedKmh = 62.0,
                startLat = 41.3101,
                startLon = 69.2801,
                endLat = 41.3200,
                endLon = 69.2900,
                endedManually = false,
            )
            // Поездка 3 начинается через 2 часа (> 60 мин max stop) -> НЕ склеивается
            val muchLater = TripRecord(
                id = t0 + 9300.0,
                startedAtEpochSec = t0 + 9300.0,
                endedAtEpochSec = t0 + 10200.0,
                distanceMeters = 7_000.0,
                maxSpeedKmh = 68.0,
                startLat = 41.3201,
                startLon = 69.2901,
                endLat = 41.3350,
                endLon = 69.3050,
                endedManually = false,
            )
            // Поездка 4 начинается через 25 мин (серая зона 15..60 мин), но у дома (stopNearSavedPlace = true) -> НЕ склеивается
            val afterSavedPlaceStop = TripRecord(
                id = t0 + 11700.0,
                startedAtEpochSec = t0 + 11700.0,
                endedAtEpochSec = t0 + 12600.0,
                distanceMeters = 3_000.0,
                maxSpeedKmh = 55.0,
                startLat = 41.3351,
                startLon = 69.3051,
                endLat = 41.3450,
                endLon = 69.3150,
                endedManually = false,
            )

            store.recordTrip(manualTrip, nowEpochSec = t0 + 905.0, zone = ZoneOffset.UTC)
            store.recordTrip(afterManual, nowEpochSec = t0 + 2105.0, zone = ZoneOffset.UTC)
            store.recordTrip(muchLater, nowEpochSec = t0 + 10205.0, zone = ZoneOffset.UTC)
            store.recordTrip(
                afterSavedPlaceStop,
                nowEpochSec = t0 + 12605.0,
                stopNearSavedPlace = true,
                zone = ZoneOffset.UTC,
            )

            assertEquals(4, store.history.value.size)
            assertEquals(4, store.days.value.single().trips)
            assertEquals(4, store.lifetime.value.trips)
            assertEquals(19_000.0, store.lifetime.value.distanceMeters, 1e-6)
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    // ==================== Test doubles ====================

    private class TestXorAead : Aead {
        override fun encrypt(plaintext: ByteArray, associatedData: ByteArray?): ByteArray {
            val aadByte = associatedData?.fold(0x5A) { acc, b -> acc xor b.toInt() }?.toByte() ?: 0x5A.toByte()
            return ByteArray(plaintext.size) { i -> (plaintext[i].toInt() xor aadByte.toInt() xor (i + 17)).toByte() }
        }

        override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray?): ByteArray =
            encrypt(ciphertext, associatedData)
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val map = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = EditorImpl()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        private inner class EditorImpl : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private val removals = HashSet<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = values?.toSet()
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) removals.add(key)
            }

            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

            override fun commit(): Boolean {
                if (clearAll) map.clear()
                for (k in removals) map.remove(k)
                for ((k, v) in pending) {
                    if (v == null) map.remove(k) else map[k] = v
                }
                return true
            }

            override fun apply() {
                commit()
            }
        }
    }

    @Test
    fun localAutoBackupNeverOverwritesWithEmptyHistoryAfterReinstall() {
        assertFalse(
            LocalAutoBackup.shouldWriteAutoBackup(
                enabled = true,
                tripCount = 0,
                dayCount = 0,
                customCameraCount = 0,
            ),
        )
        assertFalse(
            LocalAutoBackup.shouldWriteAutoBackup(
                enabled = false,
                tripCount = 5,
                dayCount = 3,
                customCameraCount = 1,
            ),
        )
        assertTrue(
            LocalAutoBackup.shouldWriteAutoBackup(
                enabled = true,
                tripCount = 1,
                dayCount = 0,
                customCameraCount = 0,
            ),
        )
        assertTrue(
            LocalAutoBackup.shouldWriteAutoBackup(
                enabled = true,
                tripCount = 0,
                dayCount = 2,
                customCameraCount = 0,
            ),
        )
    }
}
