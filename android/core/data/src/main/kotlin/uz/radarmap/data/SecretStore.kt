package uz.radarmap.data

import android.content.Context
import android.content.SharedPreferences
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Локальное зашифрованное хранилище секретных ключей записи `W` для Семьи и ETA-ссылок
 * (зеркало `RadarMap/Support/SecretStore.swift` на Android Keystore + Tink AEAD).
 *
 * Ключи `W` никогда не покидают устройство и исключены из облачного бэкапа (`data_extraction_rules.xml`).
 */
class SecretStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences by lazy {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
    private val aead: Aead? by lazy { initAead() }

    private fun initAead(): Aead? = try {
        AeadConfig.register()
        val handle = AndroidKeysetManager.Builder()
            .withSharedPref(appContext, KEYSET_NAME, PREFS_NAME)
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri("android-keystore://radarmap_secret_master_key")
            .build()
            .keysetHandle
        handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    } catch (_: Exception) {
        null
    }

    fun putSecret(id: String, secret: String) {
        val cipher = aead
        val stored = if (cipher != null) {
            val enc = cipher.encrypt(secret.toByteArray(Charsets.UTF_8), id.toByteArray(Charsets.UTF_8))
            "enc:" + Base64.getEncoder().encodeToString(enc)
        } else {
            // Аварийный фолбэк только на битых OEM Keystore (никогда не роняем приложение)
            "raw:" + Base64.getEncoder().encodeToString(secret.toByteArray(Charsets.UTF_8))
        }
        prefs.edit().putString(KEY_PREFIX + id, stored).apply()
    }

    fun getSecret(id: String): String? {
        val raw = prefs.getString(KEY_PREFIX + id, null) ?: return null
        return try {
            when {
                raw.startsWith("enc:") -> {
                    val cipher = aead ?: return null
                    val bytes = Base64.getDecoder().decode(raw.removePrefix("enc:"))
                    cipher.decrypt(bytes, id.toByteArray(Charsets.UTF_8)).toString(Charsets.UTF_8)
                }
                raw.startsWith("raw:") -> {
                    Base64.getDecoder().decode(raw.removePrefix("raw:")).toString(Charsets.UTF_8)
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun removeSecret(id: String) {
        prefs.edit().remove(KEY_PREFIX + id).apply()
    }

    companion object {
        private const val PREFS_NAME = "radarmap_secrets"
        private const val KEYSET_NAME = "radarmap_aead_keyset"
        private const val KEY_PREFIX = "secret_"
        private val rng = SecureRandom()

        /** Генерирует 128-битный случайный ключ записи `W` (22 символа base64url без `=`). */
        fun generateWriteKey(): String {
            val bytes = ByteArray(16)
            rng.nextBytes(bytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        /**
         * Публичный токен чтения `R = base64url_nopad(SHA256(key_ascii))` (43 символа).
         * Точный контракт с `server/api.py` и `FamilyLink.swift`: хэшируется ASCII-строка ключа `W`.
         */
        fun derivePublicToken(writeKey: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(writeKey.toByteArray(Charsets.US_ASCII))
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        }
    }
}
