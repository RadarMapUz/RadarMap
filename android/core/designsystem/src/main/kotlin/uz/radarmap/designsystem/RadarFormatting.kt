package uz.radarmap.designsystem

import uz.radarmap.domain.CameraType
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Форматирование чисел, дистанций, длительности, денег и дат строго по языку приложения (RU/UZ).
 * Все форматтеры дат подняты в константы, а форматирование чисел работает без аллокаций `DecimalFormat`.
 */
object RadarFormatting {

    private val localeRu: Locale = Locale.Builder().setLanguage("ru").setRegion("RU").build()
    private val localeUz: Locale = Locale.Builder().setLanguage("uz").setRegion("UZ").build()

    private val fmtClock: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
    private val fmtShortRu: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM", localeRu)
    private val fmtShortUz: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM", localeUz)
    private val fmtFullRu: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM, HH:mm", localeRu)
    private val fmtFullUz: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM, HH:mm", localeUz)

    fun isUzbek(languageCode: String): Boolean = languageCode.lowercase().startsWith("uz")

    fun decimalLocale(languageCode: String): Locale =
        if (isUzbek(languageCode)) localeUz else localeRu

    /** Форматирует десятичное число с запятой и неразрывным пробелом разрядов (без аллокаций DecimalFormat). */
    fun formatDecimal(value: Double, decimals: Int = 1, languageCode: String = "ru"): String {
        if (!value.isFinite()) return "0"
        if (decimals <= 0) return formatInt(value.roundToLong(), languageCode)
        val factor = 10.0.pow(decimals).toLong()
        val scaled = (value * factor).roundToLong()
        val neg = scaled < 0L
        val absScaled = abs(scaled)
        val intPart = absScaled / factor
        val fracPart = absScaled % factor
        val sb = StringBuilder(16)
        if (neg) sb.append('−')
        appendGroupedLong(sb, intPart)
        sb.append(',')
        val fracStr = fracPart.toString()
        for (i in fracStr.length until decimals) sb.append('0')
        sb.append(fracStr)
        return sb.toString()
    }

    /** Форматирует целое число с неразрывным пробелом `\u00A0` разрядов (zero-ICU fast path). */
    fun formatInt(value: Long, languageCode: String = "ru"): String {
        val sb = StringBuilder(16)
        if (value < 0L) sb.append('−')
        appendGroupedLong(sb, abs(value))
        return sb.toString()
    }

    private fun appendGroupedLong(sb: StringBuilder, nonNeg: Long) {
        val digits = nonNeg.toString()
        val len = digits.length
        for (i in 0 until len) {
            if (i > 0 && (len - i) % 3 == 0) sb.append('\u00A0')
            sb.append(digits[i])
        }
    }

    fun distance(meters: Double, languageCode: String = "ru"): String {
        val (num, unit) = distanceParts(meters, languageCode)
        return "$num\u00A0$unit"
    }

    /** Разделяет дистанцию на число и единицу (для крупного 38sp числа + 19sp «км» в «Итогах» и алерте). */
    fun distanceParts(meters: Double, languageCode: String = "ru"): Pair<String, String> {
        val m = if (meters.isFinite()) meters.coerceAtLeast(0.0) else 0.0
        val uz = isUzbek(languageCode)
        val unitM = if (uz) "m" else "м"
        val unitKm = if (uz) "km" else "км"
        return when {
            m < 950.0 -> "${m.roundToInt()}" to unitM
            m < 10_000.0 -> formatDecimal(m / 1000.0, 1, languageCode) to unitKm
            else -> formatInt((m / 1000.0).roundToLong(), languageCode) to unitKm
        }
    }

    /** Пробег в километрах разделённо на число и единицу (для героя «Итогов»). */
    fun kilometersParts(meters: Double, languageCode: String = "ru"): Pair<String, String> {
        val km = (if (meters.isFinite()) meters.coerceAtLeast(0.0) else 0.0) / 1000.0
        val unit = if (isUzbek(languageCode)) "km" else "км"
        val number = when {
            km < 0.05 -> "0"
            km < 100.0 -> formatDecimal(km, 1, languageCode)
            else -> formatInt(km.roundToLong(), languageCode)
        }
        return number to unit
    }

    fun duration(seconds: Double, languageCode: String = "ru"): String {
        val totalMin = (seconds.coerceAtLeast(0.0) / 60.0).roundToInt()
        val uz = isUzbek(languageCode)
        val h = totalMin / 60
        val m = totalMin % 60
        return when {
            h == 0 -> "${maxOf(1, m)}\u00A0${if (uz) "daq" else "мин"}"
            m == 0 -> "$h\u00A0${if (uz) "soat" else "ч"}"
            else -> "$h\u00A0${if (uz) "soat" else "ч"} $m\u00A0${if (uz) "daq" else "мин"}"
        }
    }

    fun money(sum: Double, languageCode: String = "ru"): String {
        val uz = isUzbek(languageCode)
        return "${formatInt(sum.roundToLong(), languageCode)}\u00A0${if (uz) "soʻm" else "сум"}"
    }

    fun speedUnit(languageCode: String = "ru"): String =
        if (isUzbek(languageCode)) "km/s" else "км/ч"

    fun signed(delta: Int): String = when {
        delta > 0 -> "+$delta"
        delta < 0 -> "−${abs(delta)}"
        else -> "0"
    }

    fun clockTime(epochSec: Double, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochSecond(epochSec.toLong()).atZone(zone).format(fmtClock)

    fun shortDate(epochSec: Double, languageCode: String = "ru", zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochSecond(epochSec.toLong()).atZone(zone)
            .format(if (isUzbek(languageCode)) fmtShortUz else fmtShortRu)

    fun fullDateTime(epochSec: Double, languageCode: String = "ru", zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochSecond(epochSec.toLong()).atZone(zone)
            .format(if (isUzbek(languageCode)) fmtFullUz else fmtFullRu)

    fun cameraTypeTitle(type: CameraType, languageCode: String = "ru"): String {
        val uz = isUzbek(languageCode)
        return when (type) {
            CameraType.StationaryCamera -> if (uz) "Statsionar kamera" else "Стационарная камера"
            CameraType.StationaryRadar -> if (uz) "Statsionar radar" else "Стационарный радар"
            CameraType.IntelligentRadar -> if (uz) "Intellektual radar" else "Интеллектуальный радар"
            CameraType.MobileRadar -> if (uz) "Koʻchma radar" else "Передвижной радар"
            CameraType.Tripod -> if (uz) "Uchoyoq radar" else "Тренога"
            CameraType.DpsPost -> if (uz) "YPX posti" else "Пост ДПС"
            CameraType.Accident -> if (uz) "YTH" else "ДТП"
            is CameraType.Other -> type.raw
        }
    }

    /**
     * Точное соответствие ключам `IconPaths.glyphs` и `Shared/CameraGlyph.swift`:
     * все 3 стационарных типа используют один глиф `"camera"`, пост — `"post"`, прочие — `"other"`.
     */
    fun cameraGlyphName(type: CameraType): String = when (type) {
        CameraType.StationaryCamera,
        CameraType.StationaryRadar,
        CameraType.IntelligentRadar,
        -> "camera"
        CameraType.MobileRadar -> "mobileRadar"
        CameraType.Tripod -> "tripod"
        CameraType.DpsPost -> "post"
        CameraType.Accident -> "accident"
        is CameraType.Other -> "other"
    }
}
