package uz.radarmap.designsystem

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 7-ступенчатая модульная шкала RadarMap `[12, 15, 19, 24, 30, 38, 46]` sp (зеркало `Theme.swift`).
 * Обычный текст использует системный гротеск (без округления),
 * все живые цифры и крупные KPI — табличные цифры (`tnum`).
 */
object RadarTypography {
    /** 12 sp Regular — подписи строк, футеры форм, детали баннеров. */
    val caption = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Normal,
    )

    /** 12 sp Medium — заметки приватности, «из 100», таймер отсчёта. */
    val captionMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
    )

    /** 12 sp SemiBold — `GroupTitle`, `FormHeader`, `StatusTag`, подписи на графиках. */
    val captionSemibold = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.SemiBold,
    )

    /** 12 sp Bold — `RU`/`UZ` переключатель, бейджи на плашках, метки выбора маршрута. */
    val captionBold = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 12.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    )

    /** 15 sp Regular — основной текст, значения `.choice`, пункты подстраниц Настроек. */
    val body = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
    )

    /** 15 sp Medium — подписи HUD, счётчики в `TripLiveBar`. */
    val bodyMediumRegular = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium,
    )

    /** 15 sp SemiBold — заголовки строк, `PillButton`, `ChoiceChip`, `MapChip`, «Готово». */
    val bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
    )

    /** 15 sp Bold (`tnum`) — факты в строках, суммы в списке штрафов, скорость проезда. */
    val bodyBoldNumeral = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    )

    /** 17 sp SemiBold — заголовок встроенной iOS-подобной шапки `InlineNavBar`. */
    val navTitle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 17.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
    )

    /** 19 sp SemiBold — полноширинные кнопки (`PrimaryButton`, `SecondaryButton`, `QuietButton`), подзаголовки карточек. */
    val headline = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 19.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
    )

    /** 19 sp Bold (`tnum`) — дистанция на чипах камер, значения `MetricsCard`, ETA альтернатив. */
    val headlineNumeral = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 19.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    )

    /** 24 sp Bold — заголовки `SheetHeader` и экранов онбординга. */
    val title = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 24.sp,
        lineHeight = 29.sp,
        fontWeight = FontWeight.Bold,
    )

    /** 24 sp Heavy (`tnum`) — время прибытия в `TripLiveBar`, компактная скорость. */
    val titleNumeral = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 24.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.ExtraBold,
        fontFeatureSettings = "tnum",
    )

    /** 30 sp Heavy (`tnum`) — `RatingRing`, сумма риска в «Штрафах», длительность «Обычно». */
    val metric = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 30.sp,
        lineHeight = 34.sp,
        fontWeight = FontWeight.ExtraBold,
        fontFeatureSettings = "tnum",
    )

    /** 38 sp Heavy (`tnum`) — главный пробег в «Итогах», дистанция в `ManeuverBanner` и компактном алерте. */
    val speedHud = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 38.sp,
        lineHeight = 41.sp,
        fontWeight = FontWeight.ExtraBold,
        fontFeatureSettings = "tnum",
    )

    /** 46 sp Bold (`tnum`) — крупный спидометр `SpeedHUDView`. */
    val alertHero = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 46.sp,
        lineHeight = 48.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    )

    /** 96 sp Black (`tnum`) — дистанция до камеры на полноэкранном `ApproachAlertView`. */
    val alertMega = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 96.sp,
        lineHeight = 98.sp,
        fontWeight = FontWeight.Black,
        fontFeatureSettings = "tnum",
    )
}
