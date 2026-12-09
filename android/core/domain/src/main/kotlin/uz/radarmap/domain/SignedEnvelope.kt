package uz.radarmap.domain

import kotlinx.serialization.Serializable

/**
 * Конверт для подписанных OTA-файлов (зеркало `RadarMap/Support/SignedPayload.swift`).
 * `payload` — стандартный Base64 ТОЧНЫХ байтов, по которым посчитана подпись Ed25519.
 */
@Serializable
data class SignedEnvelope(
    val payload: String,
    val sig: String? = null,
)

/** Результат проверки конверта `SignedEnvelope`. */
sealed interface SignedVerifyResult<out T> {
    data class Success<T>(val value: T, val rawBytes: ByteArray) : SignedVerifyResult<T>
    data class Failure(val reason: Reason) : SignedVerifyResult<Nothing>

    enum class Reason {
        NOT_ENVELOPE,
        PAYLOAD_NOT_BASE64,
        SIGNATURE,
        JSON,
    }
}
