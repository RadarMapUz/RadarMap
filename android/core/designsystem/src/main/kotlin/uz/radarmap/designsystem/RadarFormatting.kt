package uz.radarmap.designsystem

import uz.radarmap.domain.CameraType
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Форматирование чисел, дистанций, длительности, денег и дат строго по языку приложения (RU/UZ).
 */
object RadarFormatting {

    private val localeRu: Locale = Locale.Builder().setLanguage("ru").setRegion("RU").build()
    private val localeUz: Locale = Locale.Builder().setLanguage("uz").setRegion("UZ").build()

    fun isUzbek(languageCode: String): Boolean = languageCode.lowercase().startsWith("uz")

    fun decimalLocale(languageCode: String): Locale =
        if (isUzbek(languageCode)) localeUz else localeRu

    fun formatDecimal(value: Double, decimals: Int = 1, languageCode: String = "ru"): String {
        val symbols = DecimalFormatSymbols(decimalLocale(languageCode)).apply {
            decimalSeparator = ','
            groupingSeparator = '\u00A0'
        }
        val pattern = if (decimals <= 0) "#,##0" else "#,##0." + "0".repeat(decimals)
        return DecimalFormat(pattern, symbols).format(value)
    }

    fun formatInt(value: Long, languageCode: String = "ru"): String {
        val symbols = DecimalFormatSymbols(decimalLocale(languageCode)).apply {
            groupingSeparator = '\u00A0'
        }
        return DecimalFormat("#,##0", symbols).format(value)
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
        Instant.ofEpochSecond(epochSec.toLong()).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm"))

    fun shortDate(epochSec: Double, languageCode: String = "ru", zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochSecond(epochSec.toLong()).atZone(zone)
            .format(DateTimeFormatter.ofPattern("d MMM", decimalLocale(languageCode)))

    fun fullDateTime(epochSec: Double, languageCode: String = "ru", zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochSecond(epochSec.toLong()).atZone(zone)
            .format(DateTimeFormatter.ofPattern("d MMM, HH:mm", decimalLocale(languageCode)))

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
