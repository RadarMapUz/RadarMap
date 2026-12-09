package uz.radarmap.crypto

import com.google.crypto.tink.subtle.Ed25519Verify
import uz.radarmap.domain.AppConfig
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.Base64

/**
 * Проверка Ed25519-подписей (RFC 8032, fail-closed) и SHA-256 для всех OTA-файлов RadarMap.
 * Зеркало `RadarMap/Support/OTASignature.swift`.
 */
object OtaSignature {
    private val defaultPublicKeyBytes: ByteArray =
        Base64.getDecoder().decode(AppConfig.OTA_PUBLIC_KEY_B64)

    /**
     * Проверяет 64-байтную Ed25519-подпись в стандартном Base64 по сырым байтам [payload].
     * Никогда не кидает исключение наружу — любая ошибка трактуется как невалидная подпись (fail-closed).
     */
    fun isValid(
        payload: ByteArray,
        signatureB64: String,
        publicKeyBytes: ByteArray = defaultPublicKeyBytes,
    ): Boolean {
        if (publicKeyBytes.size != 32) return false
        val sigBytes = try {
            Base64.getDecoder().decode(signatureB64.trim())
        } catch (_: IllegalArgumentException) {
            return false
        }
        if (sigBytes.size != 64) return false
        return try {
            Ed25519Verify(publicKeyBytes).verify(sigBytes, payload)
            true
        } catch (_: GeneralSecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    /** Нижний регистр hex SHA-256 от сырых байт [data]. */
    fun sha256Hex(data: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(data)
        val out = CharArray(digest.size * 2)
        val hex = "0123456789abcdef"
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            out[i * 2] = hex[v ushr 4]
            out[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(out)
    }

    /** Сырые 32 байта SHA-256 (для бинарного сравнения с `RMTI`). */
    fun sha256Bytes(data: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(data)
}
