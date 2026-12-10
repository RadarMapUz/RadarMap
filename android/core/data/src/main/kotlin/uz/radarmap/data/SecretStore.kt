package uz.radarmap.data

import android.content.Context
import android.content.SharedPreferences
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.MessageDigest
import java.security.ProviderException
import java.security.SecureRandom
import java.util.Base64

/**
 * Локальное зашифрованное хранилище секретных ключей записи `W` для Семьи и ETA-ссылок
 * (зеркало `RadarMap/Support/SecretStore.swift` на Android Keystore + Tink AEAD).
 *
 * Ключи `W` никогда не покидают устройство и исключены из облачного бэкапа (`data_extraction_rules.xml`).
 *
 * При повреждении Android Keystore / keyset (частая проблема на Xiaomi/Samsung после смены блокировки
 * экрана) автоматически очищает битый keyset и мастер-ключ и один раз пересоздаёт Tink AEAD.
 */
class SecretStore internal constructor(
    private val prefsProvider: () -> SharedPreferences,
    private val keysetInitializer: KeysetInitializer,
) {
    internal interface KeysetInitializer {
        /** Инициализирует и возвращает Tink AEAD-примитив. */
        fun createAead(): Aead

        /** Удаляет повреждённый keyset из SharedPreferences и мастер-ключ из AndroidKeyStore. */
        fun purgeCorruptedKeyset()
    }

    private class AndroidKeysetInitializer(
        private val appContext: Context,
    ) : KeysetInitializer {
        override fun createAead(): Aead {
            AeadConfig.register()
            val handle = AndroidKeysetManager.Builder()
                .withSharedPref(appContext, KEYSET_NAME, PREFS_NAME)
                .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
                .withMasterKeyUri(MASTER_KEY_URI)
                .build()
                .keysetHandle
            return handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        }

        override fun purgeCorruptedKeyset() {
            runCatching {
                appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .remove(KEYSET_NAME)
                    .commit()
            }
            runCatching {
                KeyStore.getInstance(ANDROID_KEYSTORE).apply {
                    load(null)
                    deleteEntry(MASTER_KEY_ALIAS)
                }
            }
        }
    }

    constructor(context: Context) : this(
        prefsProvider = {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        },
        keysetInitializer = AndroidKeysetInitializer(context.applicationContext),
    )

    private val prefs: SharedPreferences by lazy { prefsProvider() }

    private val aeadLock = Any()

    @Volatile
    private var aeadInitialized: Boolean = false

    @Volatile
    private var cachedAead: Aead? = null

    private fun getOrInitAead(): Aead? {
        if (aeadInitialized) return cachedAead
        synchronized(aeadLock) {
            if (aeadInitialized) return cachedAead
            val initialized = initAeadWithRecovery()
            cachedAead = initialized
            aeadInitialized = true
            return initialized
        }
    }

    private fun initAeadWithRecovery(): Aead? = try {
        keysetInitializer.createAead()
    } catch (first: Exception) {
        if (!isRecoverableKeystoreFailure(first)) {
            null
        } else {
            runCatching { keysetInitializer.purgeCorruptedKeyset() }
            try {
                keysetInitializer.createAead()
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun isRecoverableKeystoreFailure(error: Throwable): Boolean =
        error is GeneralSecurityException ||
            error is KeyStoreException ||
            error is IOException ||
            error is ProviderException ||
            error.javaClass.simpleName == "InvalidProtocolBufferException"

    fun putSecret(id: String, secret: String) {
        val plaintext = secret.toByteArray(Charsets.UTF_8)
        val aad = id.toByteArray(Charsets.UTF_8)
        val cipher = getOrInitAead()
        val stored = if (cipher != null) {
            val enc = runCatching { cipher.encrypt(plaintext, aad) }.getOrNull()
            if (enc != null) {
                "enc:" + Base64.getEncoder().encodeToString(enc)
            } else {
                // Аварийный фолбэк только на битых OEM Keystore (никогда не роняем приложение)
                "raw:" + Base64.getEncoder().encodeToString(plaintext)
            }
        } else {
            // Аварийный фолбэк только на битых OEM Keystore (никогда не роняем приложение)
            "raw:" + Base64.getEncoder().encodeToString(plaintext)
        }
        prefs.edit().putString(KEY_PREFIX + id, stored).apply()
    }

    fun getSecret(id: String): String? {
        val raw = prefs.getString(KEY_PREFIX + id, null) ?: return null
        return try {
            when {
                raw.startsWith("enc:") -> {
                    val cipher = getOrInitAead() ?: return null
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
        internal const val KEYSET_NAME = "radarmap_aead_keyset"
        internal const val MASTER_KEY_ALIAS = "radarmap_secret_master_key"
        private const val MASTER_KEY_URI = "android-keystore://$MASTER_KEY_ALIAS"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        internal const val KEY_PREFIX = "secret_"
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
