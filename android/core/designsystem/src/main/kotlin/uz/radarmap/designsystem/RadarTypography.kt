package uz.radarmap.designsystem

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * Кегли по ролям (`docs/design_language.md`, §2.3; 1:1 с `TypeRole` в `Theme.swift`).
 * 7-ступенчатая шкала `[12, 15, 19, 24, 30, 38, 46] sp`.
 * Весов ровно три: [FontWeight.Bold] (числа и заголовки от 24 sp),
 * [FontWeight.SemiBold] (текст и кнопки), [FontWeight.Normal] (вторичное).
 */
object TypeRole {
    /** Скорость (телефон и машина), число-герой «Итогов». Bold. */
    val hero: TextUnit = 46.sp

    /** Расстояние до манёвра, число-герой виджета. Bold. */
    val maneuver: TextUnit = 38.sp

    /** Время прибытия, расстояние до камеры в поездке. Bold. */
    val figure: TextUnit = 30.sp

    /** Заголовок листа (`SheetHeader`). Bold. */
    val sheetTitle: TextUnit = 24.sp

    /** Инструкция манёвра, улица, заголовок панели и группы, поле поиска, кнопки. SemiBold. */
    val heading: TextUnit = 19.sp

    /** Заголовок строки и факт — SemiBold/Bold; вторичный текст, подпись, выбор — Regular. */
    val body: TextUnit = 15.sp

    /** Только оси графиков и одна сноска на страницу. SemiBold. */
    val axis: TextUnit = 12.sp

    /** Полная 7-ступенчатая шкала кеглей по возрастанию. */
    val scale: List<TextUnit> = listOf(axis, body, heading, sheetTitle, figure, maneuver, hero)
}

/**
 * Типографика единого языка дизайна (`docs/design_language.md`, §2.3; зеркало `Theme.swift`).
 * Только 3 начертания: [FontWeight.Bold], [FontWeight.SemiBold], [FontWeight.Normal].
 * Все живые цифры и крупные KPI используют табличные цифры (`tnum`).
 */
object RadarTypography {
    /** 12 sp Regular (`tnum`) — сноски, детали баннеров, таймер отсчёта. */
    val caption = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = TypeRole.axis,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = "tnum",
    )

    /** 12 sp Regular (`tnum`) — алиас для заметок приватности, «из 100», таймера отсчёта. */
    val captionMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = TypeRole.axis,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = "tnum",
    )

    /** 12 sp SemiBold (`tnum`) — оси графиков, `GroupTitle`, `FormHeader`, `StatusTag`. */
    val captionSemibold = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = TypeRole.axis,
        lineHeight = 16.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum",
    )

    /** 12 sp Bold (`tnum`) — `RU`/`UZ` переключатель, бейджи на плашках, метки выбора маршрута. */
    val captionBold = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = TypeRole.axis,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    )

    /** 15 sp Regular — вторичный текст, подпись под строкой, значения выбора, остаток пути. */
    val body = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = TypeRole.body,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
    )

    /** 15 sp Regular (`tnum`) — вторичные подписи HUD и счётчики. */
    val bodyMediumRegular = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = TypeRole.body,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = "tnum",
    )

    /** 15 sp SemiBold — заголовки строк, `PillButton`, `ChoiceChip`, `MapChip`, «Готово». */
    val bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = TypeRole.body,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
    )

    /** 15 sp Bold (`tnum`) — факты в строках, суммы в списке штрафов, скорость проезда. */
    val bodyBoldNumeral = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = TypeRole.body,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    )

    /** 19 sp SemiBold — заголовок навигационной панели `InlineNavBar`. */
    val navTitle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = TypeRole.heading,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
    )

    /** 19 sp SemiBold — инструкция манёвра, улица, заголовок панели/группы, поле поиска, кнопки. */
    val headline = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = TypeRole.heading,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
    )

    /** 19 sp Bold (`tnum`) — дистанция на чипах камер, значения `MetricsCard`, ETA альтернатив. */
    val headlineNumeral = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = TypeRole.heading,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    )

    /** 24 sp Bold — заголовки `SheetHeader` и экранов онбординга. */
    val title = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = TypeRole.sheetTitle,
        lineHeight = 29.sp,
        fontWeight = FontWeight.Bold,
    )

    /** 24 sp Bold (`tnum`) — компактные числовые заголовки. */
    val titleNumeral = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = TypeRole.sheetTitle,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    )

    /** 30 sp Bold (`tnum`) — время прибытия, расстояние до камеры в поездке, `RatingRing`. */
    val metric = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = TypeRole.figure,
        lineHeight = 34.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    )

    /** 38 sp Bold (`tnum`) — расстояние до манёвра, число-герой виджета. */
    val speedHud = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = TypeRole.maneuver,
        lineHeight = 42.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    )

    /** 46 sp Bold (`tnum`) — скорость (телефон и машина), число-герой «Итогов». */
    val alertHero = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = TypeRole.hero,
        lineHeight = 48.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    )

    /** 96 sp Bold (`tnum`) — дистанция до камеры на полноэкранном `ApproachAlertView`. */
    val alertMega = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 96.sp,
        lineHeight = 98.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    )

    /**
     * Material 3 [Typography] на базе [FontFamily.SansSerif]: защищает любые стандартные
     * `Text` / диалоги от декоративных системных шрифтов (MIUI/HyperOS, Samsung One UI).
     */
    val materialTypography = Typography(
        displayLarge = alertHero,
        displayMedium = speedHud,
        displaySmall = metric,
        headlineLarge = title,
        headlineMedium = title,
        headlineSmall = headline,
        titleLarge = title,
        titleMedium = headline,
        titleSmall = bodyMedium,
        bodyLarge = body,
        bodyMedium = body,
        bodySmall = caption,
        labelLarge = bodyMedium,
        labelMedium = captionSemibold,
        labelSmall = caption,
    )
}
