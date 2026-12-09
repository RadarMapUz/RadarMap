package uz.radarmap.crypto

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.SignedEnvelope
import uz.radarmap.domain.SignedVerifyResult
import java.util.Base64

/**
 * Единственная точка проверки всех подписанных OTA-файлов RadarMap (правило 19 `ARCHITECTURE.md`).
 * Порядок проверок неизменен и строго fail-closed:
 * 1) разобрать внешний конверт `{payload, sig}`
 * 2) декодировать Base64 `payload` в сырые байты (без перекодировки JSON!)
 * 3) проверить подпись Ed25519 по этим сырым байтам
 * 4) только после успеха разобрать JSON в целевой тип `T`.
 */
object SignedPayloadVerifier {
    val lenientJson: Json = Json {
        ignoreUnknownKeys = true
        isLenient = false
        explicitNulls = false
    }

    fun <T> verifyBytes(
        envelopeBytes: ByteArray,
        serializer: KSerializer<T>,
        publicKeyB64: String = AppConfig.OTA_PUBLIC_KEY_B64,
        json: Json = lenientJson,
    ): SignedVerifyResult<T> {
        val envelope = try {
            json.decodeFromString(SignedEnvelope.serializer(), envelopeBytes.toString(Charsets.UTF_8))
        } catch (_: Exception) {
            return SignedVerifyResult.Failure(SignedVerifyResult.Reason.NOT_ENVELOPE)
        }
        return verifyEnvelope(envelope, serializer, publicKeyB64, json)
    }

    fun <T> verifyEnvelope(
        envelope: SignedEnvelope,
        serializer: KSerializer<T>,
        publicKeyB64: String = AppConfig.OTA_PUBLIC_KEY_B64,
        json: Json = lenientJson,
    ): SignedVerifyResult<T> {
        val rawPayload = try {
            Base64.getDecoder().decode(envelope.payload.trim())
        } catch (_: IllegalArgumentException) {
            return SignedVerifyResult.Failure(SignedVerifyResult.Reason.PAYLOAD_NOT_BASE64)
        }
        val sig = envelope.sig
            ?: return SignedVerifyResult.Failure(SignedVerifyResult.Reason.SIGNATURE)
        val pubKey = try {
            Base64.getDecoder().decode(publicKeyB64)
        } catch (_: IllegalArgumentException) {
            return SignedVerifyResult.Failure(SignedVerifyResult.Reason.SIGNATURE)
        }
        if (!OtaSignature.isValid(rawPayload, sig, pubKey)) {
            return SignedVerifyResult.Failure(SignedVerifyResult.Reason.SIGNATURE)
        }
        return try {
            val value = json.decodeFromString(serializer, rawPayload.toString(Charsets.UTF_8))
            SignedVerifyResult.Success(value, rawPayload)
        } catch (_: Exception) {
            SignedVerifyResult.Failure(SignedVerifyResult.Reason.JSON)
        }
    }

    fun <T> verifiedOrNull(
        envelopeBytes: ByteArray,
        serializer: KSerializer<T>,
        publicKeyB64: String = AppConfig.OTA_PUBLIC_KEY_B64,
        json: Json = lenientJson,
    ): T? = when (val res = verifyBytes(envelopeBytes, serializer, publicKeyB64, json)) {
        is SignedVerifyResult.Success -> res.value
        is SignedVerifyResult.Failure -> null
    }
}
