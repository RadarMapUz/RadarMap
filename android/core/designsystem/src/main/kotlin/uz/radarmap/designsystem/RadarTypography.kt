package uz.radarmap.designsystem

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 7-ступенчатая типографическая шкала RadarMap `[12, 15, 19, 24, 30, 38, 46]` sp.
 * Все цифровые стили используют табличные цифры (`tnum`) против дрожания спидометра и счётчиков.
 */
object RadarTypography {
    val caption = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
    )
    val body = TextStyle(
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
    )
    val bodyMedium = TextStyle(
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
    )
    val headline = TextStyle(
        fontSize = 19.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
    )
    val title = TextStyle(
        fontSize = 24.sp,
        lineHeight = 29.sp,
        fontWeight = FontWeight.Bold,
    )
    val metric = TextStyle(
        fontSize = 30.sp,
        lineHeight = 34.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    )
    val speedHud = TextStyle(
        fontSize = 38.sp,
        lineHeight = 40.sp,
        fontWeight = FontWeight.ExtraBold,
        fontFeatureSettings = "tnum",
    )
    val alertHero = TextStyle(
        fontSize = 46.sp,
        lineHeight = 48.sp,
        fontWeight = FontWeight.Black,
        fontFeatureSettings = "tnum",
    )
}
