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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Уровень важности для `StatusTag` / `StatusBanner` (зеркало `Theme.StatusLevel`). */
enum class StatusLevel {
    NEUTRAL,
    NORMAL,
    ATTENTION,
    ALARM,
}

/** Палитра дорожной сцены онбординга и превью (`Theme.Scene`). */
@Immutable
data class SceneColors(
    val grass: Color,
    val panel: Color,
    val asphalt: Color,
    val marking: Color,
    val kerb: Color,
)

/** Цвета монеток и меток камер по варианту C (задачи 90/93): красный — только активное предупреждение! */
@Immutable
data class CameraEmblemColors(
    val calmCircle: Color,
    val calmInk: Color,
    val alertRed: Color,
    val alertHalo: Color,
    val liveAmber: Color,
    val liveInk: Color,
    val liveRim: Color,
    val postSlate: Color,
    val accidentRed: Color,
    val otherSlate: Color,
)

/** Цвета графиков «Итогов» (`ChartStyle.swift`). */
@Immutable
data class ChartColors(
    val bar: Color,
    val barMuted: Color,
    val grid: Color,
    val over: Color,
)

/**
 * Палитра А «Строгий навигатор» (31D — зеркало `RadarMap/DesignSystem/Theme.swift` и `Shared/WidgetPalette.swift`).
 * Без градиентов и неона:
 * - жёлтый `#FFD43B` — максимум ОДНА главная CTA-кнопка на экране;
 * - вторичная кнопка — поверхность с тонкой рамкой и синим текстом;
 * - красный — только активные камеры, превышение и штрафы;
 * - контентные карточки без теней; тени только у плавающих панелей поверх живой карты.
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
    val onAccentFill: Color,
    val onAccentFillSecondary: Color,
    val action: Color,
    val onAction: Color,
    val warning: Color,
    val warningMark: Color,
    val danger: Color,
    val dangerFill: Color,
    val success: Color,
    val successFill: Color,
    val weatherCold: Color,
    val signRed: Color,
    /** Делители строк, неактивные точки, рамка `SecondaryButton` (8% Light / 10% Dark). */
    val stroke: Color,
    /** 1dp обводка карточек `.statCard`, `MapSurface`, `MapChip` (8% Light / 12% Dark). */
    val edgePanel: Color,
    /** 1dp обводка круглых кнопок поверх карты `CircleControl` (10% Light / 16% Dark). */
    val edgeControl: Color,
    /** Тень плавающих панелей поверх карты (`radius 14, y 6`). */
    val panelShadow: Color,
    val trafficUnknown: Color,
    val scene: SceneColors,
    val cameraEmblem: CameraEmblemColors,
    val chart: ChartColors,
    val isDaylight: Boolean,
) {
    /** Совместимый алиас на `stroke` для аккуратных 1dp-делителей. */
    val hairline: Color get() = stroke

    /** Пороги рейтинга вождения (1:1 с `DrivingScore.tier` / `WidgetPalette.scoreTier`: ≥75 / ≥60 / <60). */
    fun scoreColor(rating: Int): Color = when {
        rating >= 75 -> success
        rating >= 60 -> warning
        else -> danger
    }

    /** Цвет кольца/графики рейтинга (в светлой теме `warningMark` ярче текстового `warning`). */
    fun scoreMarkColor(rating: Int): Color = when {
        rating >= 75 -> success
        rating >= 60 -> warningMark
        else -> danger
    }

    fun roleColor(level: StatusLevel): Color = when (level) {
        StatusLevel.NEUTRAL -> accent
        StatusLevel.NORMAL -> success
        StatusLevel.ATTENTION -> warning
        StatusLevel.ALARM -> danger
    }
}

/** Единые радиусы и сетка 31D (`Theme.swift`). */
object RadarRadius {
    val panel: Dp = 24.dp
    val large: Dp = 24.dp
    val medium: Dp = 16.dp
    val control: Dp = 14.dp
    val small: Dp = 12.dp
    val tiny: Dp = 6.dp
    val controlSize: Dp = 44.dp
}

/** Цвета пробок «Сигнал» (`TrafficPalette.active`). */
object TrafficColors {
    fun levelColor(level: Int, isDaylight: Boolean): Color = when (level) {
        0, 1 -> if (isDaylight) Color(0xFF7BAC89) else Color(0xFF8ED3A0)
        2 -> if (isDaylight) Color(0xFFBB731E) else Color(0xFFFCBE62)
        3 -> if (isDaylight) Color(0xFF993357) else Color(0xFFD86691)
        else -> if (isDaylight) Color(0xFF562353) else Color(0xFFB06AAD)
    }
}

/** Цвета маршрута (`RouteColors`). */
object RouteColors {
    fun alternative(isDaylight: Boolean): Color =
        if (isDaylight) Color(0xFF93B4EA) else Color(0xFF98ACD2)
}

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
        onAccentFill = Color(0xFFFFFFFF),
        onAccentFillSecondary = Color(0xFFE3ECFA),
        action = Color(0xFFFFD43B),
        onAction = Color(0xFF1C1C1E),
        warning = Color(0xFF9A5800),
        warningMark = Color(0xFFB97A00),
        danger = Color(0xFFC62828),
        dangerFill = Color(0xFFC62828),
        success = Color(0xFF177A41),
        successFill = Color(0xFF177A41),
        weatherCold = Color(0xFF0B7285),
        signRed = Color(0xFFD90D1A),
        stroke = Color(0x14000000),
        edgePanel = Color(0x14000000),
        edgeControl = Color(0x1A000000),
        panelShadow = Color(0x240B1B33),
        trafficUnknown = Color(0xFFCFCFCB),
        scene = SceneColors(
            grass = Color(0xFFE2E8D4),
            panel = Color(0xFFEBEAE6),
            asphalt = Color(0xFFCFCFCB),
            marking = Color(0xFFFFFFFF),
            kerb = Color(0xFFE3B341),
        ),
        cameraEmblem = CameraEmblemColors(
            calmCircle = Color(0xFF3D4652),
            calmInk = Color(0xFFFFFFFF),
            alertRed = Color(0xFFD93025),
            alertHalo = Color(0x2ED93025),
            liveAmber = Color(0xFFFFB020),
            liveInk = Color(0xFF1C1C1E),
            liveRim = Color(0xFF1C1C1E),
            postSlate = Color(0xFF46525E),
            accidentRed = Color(0xFFC62828),
            otherSlate = Color(0xFF556070),
        ),
        chart = ChartColors(
            bar = Color(0xFFCFCAC2),
            barMuted = Color(0xFFE4E2DD),
            grid = Color(0x14000000),
            over = Color(0xFFC62828),
        ),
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
        onAccentFill = Color(0xFFFFFFFF),
        onAccentFillSecondary = Color(0xFFE6EEFB),
        action = Color(0xFFFFD43B),
        onAction = Color(0xFF1C1C1E),
        warning = Color(0xFFFFB020),
        warningMark = Color(0xFFFFB020),
        danger = Color(0xFFFF7A70),
        dangerFill = Color(0xFFD0362C),
        success = Color(0xFF4CC27A),
        successFill = Color(0xFF1A7F45),
        weatherCold = Color(0xFF5ED1EA),
        signRed = Color(0xFFD90D1A),
        stroke = Color(0x1AFFFFFF),
        edgePanel = Color(0x1FFFFFFF),
        edgeControl = Color(0x29FFFFFF),
        panelShadow = Color(0x4D000000),
        trafficUnknown = Color(0xFF4A4A4A),
        scene = SceneColors(
            grass = Color(0xFF1C2420),
            panel = Color(0xFF1C1C1C),
            asphalt = Color(0xFF343434),
            marking = Color(0xFF6E6E6E),
            kerb = Color(0xFF8C7033),
        ),
        cameraEmblem = CameraEmblemColors(
            calmCircle = Color(0xFF2B323B),
            calmInk = Color(0xFFFFFFFF),
            alertRed = Color(0xFFD93025),
            alertHalo = Color(0x2ED93025),
            liveAmber = Color(0xFFFFB020),
            liveInk = Color(0xFF1C1C1E),
            liveRim = Color(0xFFFFFFFF),
            postSlate = Color(0xFF46525E),
            accidentRed = Color(0xFFC62828),
            otherSlate = Color(0xFF556070),
        ),
        chart = ChartColors(
            bar = Color(0xFF4A4A48),
            barMuted = Color(0xFF333332),
            grid = Color(0x1AFFFFFF),
            over = Color(0xFFFF7A70),
        ),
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
            surfaceVariant = palette.quietFill,
            onSurfaceVariant = palette.textSecondary,
            surfaceContainerLowest = Color(0xFFFFFFFF),
            surfaceContainerLow = Color(0xFFF6F6F4),
            surfaceContainer = Color(0xFFFFFFFF),
            surfaceContainerHigh = Color(0xFFFFFFFF),
            surfaceContainerHighest = Color(0xFFF0F0ED),
            outline = palette.stroke,
            outlineVariant = palette.stroke,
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
            surfaceVariant = palette.quietFill,
            onSurfaceVariant = palette.textSecondary,
            surfaceContainerLowest = Color(0xFF101010),
            surfaceContainerLow = Color(0xFF1A1A1A),
            surfaceContainer = Color(0xFF1F1F1F),
            surfaceContainerHigh = Color(0xFF262626),
            surfaceContainerHighest = Color(0xFF2E2E2E),
            outline = palette.stroke,
            outlineVariant = palette.stroke,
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
