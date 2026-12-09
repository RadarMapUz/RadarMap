package uz.radarmap.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Палитра А «Синий навигатор» (зеркало `RadarMap/DesignSystem/Theme.swift` и `Shared/WidgetPalette.swift`).
 * Без градиентов и неона: синий акцент, жёлтый только на главной CTA-кнопке, красный — только камеры и штрафы.
 */
@Immutable
data class RadarColors(
    val background: Color,
    val surface: Color,
    val quietFill: Color,
    val alertSurface: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val accent: Color,
    val accentFill: Color,
    val action: Color,
    val onAction: Color,
    val warning: Color,
    val danger: Color,
    val success: Color,
    val weatherCold: Color,
    val hairline: Color,
    val isDaylight: Boolean,
)

object RadarPalette {
    val Light = RadarColors(
        background = Color(0xFFF2F1EE),
        surface = Color(0xFFFFFFFF),
        quietFill = Color(0x0D000000),
        alertSurface = Color(0xFF14181D),
        textPrimary = Color(0xFF1D1D1B),
        textSecondary = Color(0xFF5C5B57),
        textTertiary = Color(0xFF6A6964),
        accent = Color(0xFF0B62D0),
        accentFill = Color(0xFF0B62D0),
        action = Color(0xFFFFD43B),
        onAction = Color(0xFF1C1C1E),
        warning = Color(0xFF9A5800),
        danger = Color(0xFFC62828),
        success = Color(0xFF177A41),
        weatherCold = Color(0xFF0B7285),
        hairline = Color(0x1F000000),
        isDaylight = true,
    )

    val Dark = RadarColors(
        background = Color(0xFF121212),
        surface = Color(0xFF1F1F1F),
        quietFill = Color(0x14FFFFFF),
        alertSurface = Color(0xFF14181D),
        textPrimary = Color(0xFFF2F1EE),
        textSecondary = Color(0xFFAAA9A4),
        textTertiary = Color(0xFF9A9993),
        accent = Color(0xFF5FA2FF),
        accentFill = Color(0xFF1E5DC4),
        action = Color(0xFFFFD43B),
        onAction = Color(0xFF1C1C1E),
        warning = Color(0xFFFFB020),
        danger = Color(0xFFFF7A70),
        success = Color(0xFF4CC27A),
        weatherCold = Color(0xFF5ED1EA),
        hairline = Color(0x24FFFFFF),
        isDaylight = false,
    )
}

val LocalRadarColors = staticCompositionLocalOf { RadarPalette.Dark }

@Composable
fun RadarMapTheme(
    daylight: Boolean = !isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val palette = if (daylight) RadarPalette.Light else RadarPalette.Dark
    val materialColors = if (daylight) {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = Color.White,
            secondary = palette.action,
            onSecondary = palette.onAction,
            background = palette.background,
            onBackground = palette.textPrimary,
            surface = palette.surface,
            onSurface = palette.textPrimary,
            error = palette.danger,
            onError = Color.White,
        )
    } else {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = Color(0xFF0B192C),
            secondary = palette.action,
            onSecondary = palette.onAction,
            background = palette.background,
            onBackground = palette.textPrimary,
            surface = palette.surface,
            onSurface = palette.textPrimary,
            error = palette.danger,
            onError = Color(0xFF1C1C1E),
        )
    }

    CompositionLocalProvider(LocalRadarColors provides palette) {
        MaterialTheme(
            colorScheme = materialColors,
            content = content,
        )
    }
}
