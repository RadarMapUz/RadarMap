package uz.radarmap.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.max

/**
 * Отказ сервера «не частите» (HTTP 429) на отметку водителя: почему и что дальше
 * (зеркало `RadarMap/Models/ReportRateLimit.swift`).
 *
 * Контракт сервера: `{"error": "rate_limited", "reason": "<код>", "retry_after": <сек>}`.
 * Старый сервер шлёт только `error` — его строки сопоставлены тем же причинам через [legacy].
 */
object ReportRateLimit {

    enum class Reason(val wire: String) {
        /** Своя отметка той же семьи меньше двух минут назад — подождать. */
        TOO_SOON("too_soon"),
        /** У устройства уже несколько живых отметок. */
        TOO_MANY_ACTIVE("too_many_active"),
        /** На сегодня лимит отметок исчерпан. */
        DAILY_CAP("daily_cap"),
        /** С этого адреса сети слишком много отметок. */
        IP_CAP("ip_cap"),
        /** Причина не названа или незнакома этой сборке. */
        OTHER("other");

        companion object {
            fun fromWire(raw: String): Reason? = entries.firstOrNull { it.wire == raw }
        }
    }

    /**
     * Отказ целиком: причина и, для «рано», сколько ждать по словам сервера.
     *
     * @property retryAfter секунды до конца паузы (`retry_after`); `null` для старого сервера или других причин.
     */
    data class Refusal(
        val reason: Reason,
        val retryAfter: Double? = null,
    )

    /**
     * Разбор тела ответа 429. Нечитаемое или нетиповое тело даёт [Reason.OTHER]
     * (общая фраза честнее догадки).
     */
    fun refusal(body: ByteArray): Refusal {
        if (body.isEmpty()) return Refusal(Reason.OTHER)
        val obj = try {
            Json.parseToJsonElement(body.toString(Charsets.UTF_8)) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return Refusal(Reason.OTHER)

        val errorEl = obj["error"]
        val errorStr: String? = when (errorEl) {
            null, JsonNull -> null
            is JsonPrimitive -> if (errorEl.isString) errorEl.content else return Refusal(Reason.OTHER)
            else -> return Refusal(Reason.OTHER)
        }

        val reasonEl = obj["reason"]
        val reasonStr: String? = when (reasonEl) {
            null, JsonNull -> null
            is JsonPrimitive -> if (reasonEl.isString) reasonEl.content else return Refusal(Reason.OTHER)
            else -> return Refusal(Reason.OTHER)
        }

        val retryEl = obj["retry_after"]
        val retryRaw: Double? = when (retryEl) {
            null, JsonNull -> null
            is JsonPrimitive -> if (!retryEl.isString) {
                retryEl.doubleOrNull ?: return Refusal(Reason.OTHER)
            } else {
                return Refusal(Reason.OTHER)
            }
            else -> return Refusal(Reason.OTHER)
        }

        val reason = if (reasonStr != null) {
            Reason.fromWire(reasonStr) ?: Reason.OTHER
        } else {
            legacy(errorStr)
        }
        val wait = retryRaw?.takeIf { it.isFinite() && it >= 0.0 }
        return Refusal(
            reason = reason,
            retryAfter = if (reason == Reason.TOO_SOON) wait else null,
        )
    }

    /** Строки старого сервера (до появления поля `reason`). */
    fun legacy(error: String?): Reason = when (error) {
        "too fast" -> Reason.TOO_SOON
        "too many active reports" -> Reason.TOO_MANY_ACTIVE
        // Общий потолок страны (500) недостижим на деле — остаётся адрес.
        "too many active" -> Reason.IP_CAP
        // Суточная квота адреса на отметки.
        "too many" -> Reason.DAILY_CAP
        else -> Reason.OTHER
    }

    /**
     * Когда повторить отметку, получившую [answers]-й отказ подряд (живой ответ — первый);
     * `null` — не повторять.
     *
     * Повторяется только [Reason.TOO_SOON]: остальное временем в пределах срока отметки не лечится.
     * Ждём `retry_after` сервера с запасом [margin]; старый сервер его не шлёт — тогда [fallback].
     * Пауза сервера считается от приёма прошлой отметки, поэтому повтор с прежним моментом
     * касания (`age`) проходит.
     */
    fun retryAt(
        refusal: Refusal,
        answers: Int,
        nowSec: Double,
        maxAnswers: Int = AppConfig.REPORT_TOO_SOON_MAX_ATTEMPTS,
        fallback: Double = AppConfig.REPORT_TOO_SOON_FALLBACK_SECONDS,
        margin: Double = AppConfig.REPORT_TOO_SOON_MARGIN_SECONDS,
        minimum: Double = AppConfig.REPORT_TOO_SOON_RETRY_MIN_SECONDS,
    ): Double? {
        if (refusal.reason != Reason.TOO_SOON || answers >= maxAnswers) return null
        val wait = refusal.retryAfter?.let { it + margin } ?: fallback
        return nowSec + max(minimum, wait)
    }
}
