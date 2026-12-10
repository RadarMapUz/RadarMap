package uz.radarmap.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import uz.radarmap.domain.CameraType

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

/** Цвета монеток и меток камер по варианту D «Яркие камеры» (1:1 с `CameraEmblem` / `CameraGlyph.swift`). */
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
    val liveFaded: Color = Color(0xFF3D4652),
)

/**
 * Единые цвета значков камер вне карты и на карте по варианту D «Яркие камеры» (1:1 с `CameraEmblem` в `CameraGlyph.swift`):
 * - Стационарная камера / радар / интеллектуальная: `#D93025`, белый глиф и белый кант.
 * - Пост ДПС: `#7A2FB0`, белый глиф и белый кант.
 * - ДТП: `#C62828`, белый глиф и белый кант.
 * - Прочее: `#007C80`, белый глиф и белый кант.
 * - Тренога / передвижной радар свежая (`active = true`): янтарь `#FFA000`, тёмный глиф `#1C1C1E` и тёмный кант `#1C1C1E`.
 * - Тренога / передвижной радар погасшая (`active = false`): графит `#3D4652`, белый глиф и белый кант.
 * - Любая тревога (`alert = true`): `#D93025` (ДТП `#C62828`), белый глиф и белый кант.
 */
object CameraEmblem {
    val cameraFill: Color = Color(0xFFD93025)
    val postFill: Color = Color(0xFF7A2FB0)
    val accidentFill: Color = Color(0xFFC62828)
    val otherFill: Color = Color(0xFF007C80)
    val liveFadedFill: Color = Color(0xFF3D4652)
    val liveActiveFill: Color = Color(0xFFFFA000)
    val liveActiveInk: Color = Color(0xFF1C1C1E)
    val graphiteNight: Color = Color(0xFF2B323B)
    val graphiteBare: Color = Color(0xFFAEB6C2)
    val postBare: Color = Color(0xFFA06CE0)
    val alertFill: Color = cameraFill
    val defaultRim: Color = Color(0xFFFFFFFF)

    fun isLiveMark(kind: CameraType): Boolean =
        kind is CameraType.Tripod || kind is CameraType.MobileRadar

    /** Заливка значка камеры; `active` — свежая отметка водителей (тренога / передвижной радар). */
    fun fill(kind: CameraType, alert: Boolean = false, active: Boolean = false): Color {
        if (alert) return if (kind is CameraType.Accident) accidentFill else alertFill
        if (active && isLiveMark(kind)) return liveActiveFill
        return when (kind) {
            CameraType.StationaryCamera,
            CameraType.StationaryRadar,
            CameraType.IntelligentRadar,
            -> cameraFill
            CameraType.DpsPost -> postFill
            CameraType.Accident -> accidentFill
            CameraType.Tripod,
            CameraType.MobileRadar,
            -> liveFadedFill
            is CameraType.Other -> otherFill
        }
    }

    /** Цвет глифа поверх [fill]. */
    fun ink(kind: CameraType, alert: Boolean = false, active: Boolean = false): Color {
        if (alert) return Color.White
        return if (active && isLiveMark(kind)) liveActiveInk else Color.White
    }

    /** Цвет канта: белый для всех тёмных/ярких заливок, тёмный `#1C1C1E` у свежей янтарной отметки. */
    fun rim(kind: CameraType, alert: Boolean = false, active: Boolean = false): Color =
        if (!alert && active && isLiveMark(kind)) liveActiveInk else defaultRim

    /** Цвет глифа без основы на тёмном фоне (компактные индикаторы / уведомления). */
    fun bareInk(kind: CameraType, alert: Boolean = false, active: Boolean = false): Color {
        if (alert) return Color(0xFFFF7A70)
        return when (kind) {
            CameraType.Tripod,
            CameraType.MobileRadar,
            -> if (active) liveActiveFill else graphiteBare
            CameraType.DpsPost -> postBare
            CameraType.Accident -> Color(0xFFFF7A70)
            CameraType.StationaryCamera,
            CameraType.StationaryRadar,
            CameraType.IntelligentRadar,
            -> cameraFill
            is CameraType.Other -> otherFill
        }
    }

    /** Цвет глифа на «острове» вдали от камеры (нейтральный светлый у камеры/ДТП, цвет типа у остальных). */
    fun islandInk(kind: CameraType): Color = when (kind) {
        CameraType.StationaryCamera,
        CameraType.StationaryRadar,
        CameraType.IntelligentRadar,
        CameraType.Accident,
        -> Color(0xFFF2F1EE)
        else -> bareInk(kind, alert = false, active = false)
    }
}

/** Цвета графиков «Итогов» (`ChartStyle.swift`). */
@Immutable
data class ChartColors(
    val bar: Color,
    val barMuted: Color,
    val grid: Color,
    val over: Color,
)

/**
 * Палитра единого языка дизайна (`docs/design_language.md`, §2.4; зеркало `Theme.swift` и `WidgetPalette.swift`).
 * Без теней, градиентов, стекла и неона:
 * - жёлтый `#FFD43B` — максимум ОДНА главная CTA-кнопка на экране;
 * - вторичная кнопка — поверхность с тонкой рамкой и синим текстом;
 * - красный — только камеры, превышение и штрафы;
 * - поверхности над картой отделяет кромка 1 dp (`edgeOverMap`), карточки в листах — 1 dp (`edgePanel`).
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
    /** Сплошная красная заливка под белым текстом (полнопанельное превышение, «Стоп», необратимые действия). */
    val dangerFill: Color,
    val success: Color,
    val successFill: Color,
    val weatherCold: Color,
    val signRed: Color,
    /** Делители строк, неактивные точки, рамка `SecondaryButton` (8% Light / 10% Dark). */
    val stroke: Color,
    /** 1dp обводка карточек в листах `.statCard`, `RowGroup`, `MetricsCard` (11% Light / 14% Dark). */
    val edgePanel: Color,
    /** 1dp обводка круглых кнопок и вставок (10% Light / 16% Dark). */
    val edgeControl: Color,
    /**
     * 1dp обводка панелей и кругов ПОВЕРХ КАРТЫ (`Theme.edgeOverMap`):
     * `#000000` 18% днём (`0x2E000000`) и `#FFFFFF` 14% ночью (`0x24FFFFFF`).
     */
    val edgeOverMap: Color,
    val trafficUnknown: Color,
    val scene: SceneColors,
    val cameraEmblem: CameraEmblemColors,
    val chart: ChartColors,
    val isDaylight: Boolean,
) {
    /** Совместимый алиас на `stroke` для аккуратных 1dp-делителей. */
    val hairline: Color get() = stroke

    /** Единый тон «требует внимания» (`Theme.attentionTone` = янтарь). */
    val attentionTone: IconTone get() = IconTone.AMBER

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

/** Точка входа единого языка дизайна (`Theme.swift`). */
object RadarTheme {
    /** Тон «требует внимания» — штраф к оплате, не дано разрешение «Всегда», опасная погода. */
    val attentionTone: IconTone = IconTone.AMBER

    val colors: RadarColors
        @Composable
        @ReadOnlyComposable
        get() = LocalRadarColors.current
}

/**
 * Сетка отступов 8 pt (`docs/design_language.md`, §2.1):
 * `4 / 8 / 12 / 16 / 24 dp`. Других отступов (2, 3, 5, 6, 10, 14, 18, 20 dp) нет.
 */
object RadarSpace {
    /** От числа до подписи под ним; половина шага внутри компонента. */
    val tight: Dp = 4.dp
    /** Между панелями над картой, между кругами, между элементами в ряду, от заголовка группы до карточки. */
    val gap: Dp = 8.dp
    /** Поле внутри панели или карточки; строка — `edge` × `inset`. */
    val inset: Dp = 12.dp
    /** От края экрана или листа до панели или карточки. */
    val edge: Dp = 16.dp
    /** Между группами в листе, над заголовком группы. */
    val section: Dp = 24.dp

    val all: List<Dp> = listOf(tight, gap, inset, edge, section)
}

/** Метрики строки списка (`ListRows.swift`). */
object RowMetrics {
    val horizontal: Dp = RadarSpace.edge
    val vertical: Dp = RadarSpace.inset
    val badge: Dp = 30.dp
    val gap: Dp = RadarSpace.inset
    /** Разделитель начинается там же, где текст: `16 + 30 + 12 = 58 dp`. */
    val dividerLeading: Dp = horizontal + badge + gap

    fun dividerLeading(hasSymbol: Boolean): Dp = if (hasSymbol) dividerLeading else horizontal
}

/**
 * Три радиуса скругления (`docs/design_language.md`, §2.2):
 * - [cornerPanel] (`20.dp`) — панели над картой, док, «Ещё», карточки в листах, строка объявления;
 * - [cornerInner] (`12.dp`) — вложенное: поле поиска, кнопки, плитка >= 44 dp, карта внутри карточки;
 * - [cornerSmall] (`8.dp`) — мелочь: плитка значка 30 и 22 dp, ряд полос, тег, столбик графика.
 * Круг — только у 44 dp кнопок карты и монеты камеры; капсула — только у чипов выбора и `MapChip`.
 */
object RadarRadius {
    val cornerPanel: Dp = 20.dp
    val cornerInner: Dp = 12.dp
    val cornerSmall: Dp = 8.dp
    val controlSize: Dp = 44.dp

    val allowed: List<Dp> = listOf(cornerSmall, cornerInner, cornerPanel)

    fun cornerTile(side: Dp): Dp = uz.radarmap.designsystem.cornerTile(side)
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
        edgePanel = Color(0x1C000000),
        edgeControl = Color(0x1A000000),
        edgeOverMap = Color(0x2E000000),
        trafficUnknown = Color(0xFFCFCFCB),
        scene = SceneColors(
            grass = Color(0xFFE2E8D4),
            panel = Color(0xFFEBEAE6),
            asphalt = Color(0xFFCFCFCB),
            marking = Color(0xFFFFFFFF),
            kerb = Color(0xFFE3B341),
        ),
        cameraEmblem = CameraEmblemColors(
            calmCircle = CameraEmblem.cameraFill,
            calmInk = Color(0xFFFFFFFF),
            alertRed = CameraEmblem.alertFill,
            alertHalo = Color(0x2ED93025),
            liveAmber = CameraEmblem.liveActiveFill,
            liveInk = CameraEmblem.liveActiveInk,
            liveRim = CameraEmblem.liveActiveInk,
            postSlate = CameraEmblem.postFill,
            accidentRed = CameraEmblem.accidentFill,
            otherSlate = CameraEmblem.otherFill,
            liveFaded = CameraEmblem.liveFadedFill,
        ),
        chart = ChartColors(
            bar = Color(0xFF7D7A74),
            barMuted = Color(0xFFC4C1BA),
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
        edgePanel = Color(0x24FFFFFF),
        edgeControl = Color(0x29FFFFFF),
        edgeOverMap = Color(0x24FFFFFF),
        trafficUnknown = Color(0xFF4A4A4A),
        scene = SceneColors(
            grass = Color(0xFF1C2420),
            panel = Color(0xFF1C1C1C),
            asphalt = Color(0xFF343434),
            marking = Color(0xFF6E6E6E),
            kerb = Color(0xFF8C7033),
        ),
        cameraEmblem = CameraEmblemColors(
            calmCircle = CameraEmblem.cameraFill,
            calmInk = Color(0xFFFFFFFF),
            alertRed = CameraEmblem.alertFill,
            alertHalo = Color(0x2ED93025),
            liveAmber = CameraEmblem.liveActiveFill,
            liveInk = CameraEmblem.liveActiveInk,
            liveRim = CameraEmblem.liveActiveInk,
            postSlate = CameraEmblem.postFill,
            accidentRed = CameraEmblem.accidentFill,
            otherSlate = CameraEmblem.otherFill,
            liveFaded = CameraEmblem.liveFadedFill,
        ),
        chart = ChartColors(
            bar = Color(0xFF8C8B86),
            barMuted = Color(0xFF555450),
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
            typography = RadarTypography.materialTypography,
            content = content,
        )
    }
}
