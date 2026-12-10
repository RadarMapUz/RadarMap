package uz.radarmap.feature.map

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import uz.radarmap.data.SavedPlace
import uz.radarmap.designsystem.CameraCoinIcon
import uz.radarmap.designsystem.CameraEmblem
import uz.radarmap.designsystem.CircleControl
import uz.radarmap.designsystem.CloseButton
import uz.radarmap.designsystem.IconBadge
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.MapSurface
import uz.radarmap.designsystem.PillButton
import uz.radarmap.designsystem.PillButtonStyle
import uz.radarmap.designsystem.PrimaryButton
import uz.radarmap.designsystem.QuietButton
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarGlyphIcon
import uz.radarmap.designsystem.RadarPalette
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RouteColors
import uz.radarmap.designsystem.SecondaryButton
import uz.radarmap.designsystem.SpeedLimitSign
import uz.radarmap.designsystem.TrafficColors
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.ArrivalClock
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CameraDirection
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.LaneHint
import uz.radarmap.domain.ManeuverKind
import uz.radarmap.domain.NavigationFlow
import uz.radarmap.domain.ParkedCar
import uz.radarmap.domain.TripRecord
import uz.radarmap.domain.TripScreenLayout
import uz.radarmap.domain.WeatherTodayFeed
import uz.radarmap.location.DrivingForegroundService
import uz.radarmap.location.LocationEngine
import uz.radarmap.map.RadarMapController
import uz.radarmap.network.RouteOption
import uz.radarmap.network.RouteStep
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Камера вдоль маршрута с координатой вдоль линии [alongMeters]. */
data class RouteCameraEntry(
    val camera: Camera,
    val alongMeters: Double,
)

/** Три состояния ориентации карты (1:1 с `MapState.Orientation`). */
enum class MapOrientation { FREE, FOLLOWING, HEADING }

/** Три раскладки окна приближения к камере (1:1 с `ApproachAlertView.Layout`). */
enum class ApproachAlertLayout { FULL_SCREEN, BOTTOM_CARD, TOP_CARD }

private object HudConst {
    const val APPROACH_SEGMENTS = 8
    const val STOP_CONFIRM_TIMEOUT_MS = 3_000L
    const val REPORT_AUTO_SUBMIT_SECONDS = 3
    const val MUTE_NOTICE_SECONDS = 6
    const val ELAPSED_CLOCK_TICK_MS = 30_000L
    const val MANEUVER_THEN_SHOW_METERS = 500.0
    const val ARRIVAL_CONFIRM_MIN_KMH = 5.0
    const val ARRIVAL_COLLAPSE_KMH = 20.0
    const val ARRIVAL_COLLAPSE_METERS = 250.0
    const val HOME_WORK_HERE_METERS = 250.0
    const val WEATHER_MAX_RANGE_METERS = 50_000.0
}

// ==================== Общая капсула-чип поверх живой карты (36dp / 44dp) ====================

@Composable
internal fun MapChipSurface(
    modifier: Modifier = Modifier,
    glyph: Boolean = false,
    tappable: Boolean = false,
    trailingPadding: Dp = 12.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = LocalRadarColors.current
    val minH = if (tappable) RadarRadius.controlSize else 36.dp
    val startPad = if (glyph) 4.dp else 12.dp
    val surfaceMod = modifier
        .shadow(
            elevation = 6.dp,
            shape = CircleShape,
            ambientColor = colors.panelShadow,
            spotColor = colors.panelShadow,
        )
        .defaultMinSize(minHeight = minH)
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = surfaceMod,
            shape = CircleShape,
            color = colors.surface,
            border = BorderStroke(1.dp, colors.edgePanel),
        ) {
            Row(
                modifier = Modifier.padding(start = startPad, end = trailingPadding, top = 3.dp, bottom = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    } else {
        Surface(
            modifier = surfaceMod,
            shape = CircleShape,
            color = colors.surface,
            border = BorderStroke(1.dp, colors.edgePanel),
        ) {
            Row(
                modifier = Modifier.padding(start = startPad, end = trailingPadding, top = 3.dp, bottom = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}

// ==================== 1. IdleCameraChip / TripCameraChip / NearestCameraReadout ====================

/**
 * Однострочный чип ближайшей камеры `36dp` (1:1 с `IdleCameraChip` + `NearestCameraReadout`).
 * Читает `telemetry` и `alertState` изолированно — главный экран не перерисовывается на 1 Гц!
 */
@Composable
fun IdleCameraChipLeaf(
    locationEngine: LocationEngine,
    hasLocationPermission: Boolean,
    isUz: Boolean,
    onTapCamera: (Camera) -> Unit,
    modifier: Modifier = Modifier,
    liveLookRevision: Int = 0,
) {
    val telemetry by locationEngine.telemetry.collectAsStateWithLifecycle()
    val alert by locationEngine.alertState.collectAsStateWithLifecycle()
    val cam = alert.displayCamera
    val isStale = telemetry.isGpsStale || !hasLocationPermission
    val clickableCam = if (!isStale && alert.distanceMeters.isFinite()) cam else null

    MapChipSurface(
        modifier = modifier,
        glyph = clickableCam != null || isStale,
        tappable = false,
        onClick = clickableCam?.let { target -> { onTapCamera(target) } },
    ) {
        NearestCameraReadoutContent(
            camera = cam,
            distanceMeters = alert.distanceMeters,
            relativeBearing = alert.relativeBearing,
            hasCourse = telemetry.course >= 0.0,
            isApproaching = alert.isApproaching,
            isPositionCoarse = locationEngine.isPositionCoarse,
            effectiveRadius = alert.effectiveRadiusMeters,
            isGpsStale = telemetry.isGpsStale,
            hasLocationPermission = hasLocationPermission,
            liveLookRevision = liveLookRevision,
            isUz = isUz,
        )
    }
}

/**
 * Чип камеры под синей карточкой манёвра в `GUIDING` (1:1 с `TripCameraChip`):
 * показывается только при дистанции `<= 600 м`, тревоге или потере GPS, и скрывается,
 * пока на экране открыта карточка предупреждения о камере.
 */
@Composable
fun TripCameraChipLeaf(
    locationEngine: LocationEngine,
    hasLocationPermission: Boolean,
    isAlertPanelShown: Boolean,
    isUz: Boolean,
    onTapCamera: (Camera) -> Unit,
    modifier: Modifier = Modifier,
    liveLookRevision: Int = 0,
) {
    val telemetry by locationEngine.telemetry.collectAsStateWithLifecycle()
    val alert by locationEngine.alertState.collectAsStateWithLifecycle()
    val cam = alert.displayCamera
    val stale = telemetry.isGpsStale || !hasLocationPermission
    val dist = if (cam != null && alert.distanceMeters.isFinite()) alert.distanceMeters else null
    val shown = TripScreenLayout.showsCameraChip(
        distanceMeters = dist,
        isAlerting = alert.level >= 1,
        isSignalStale = stale,
    ) && !(isAlertPanelShown && !stale)

    AnimatedVisibility(
        visible = shown,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier,
    ) {
        MapChipSurface(
            glyph = true,
            onClick = if (!stale && cam != null) ({ onTapCamera(cam) }) else null,
        ) {
            NearestCameraReadoutContent(
                camera = cam,
                distanceMeters = alert.distanceMeters,
                relativeBearing = alert.relativeBearing,
                hasCourse = telemetry.course >= 0.0,
                isApproaching = alert.isApproaching,
                isPositionCoarse = locationEngine.isPositionCoarse,
                effectiveRadius = alert.effectiveRadiusMeters,
                isGpsStale = telemetry.isGpsStale,
                hasLocationPermission = hasLocationPermission,
                liveLookRevision = liveLookRevision,
                isUz = isUz,
            )
        }
    }
}

@Composable
private fun NearestCameraReadoutContent(
    camera: Camera?,
    distanceMeters: Double,
    relativeBearing: Double,
    hasCourse: Boolean,
    isApproaching: Boolean,
    isPositionCoarse: Boolean,
    effectiveRadius: Double,
    isGpsStale: Boolean,
    hasLocationPermission: Boolean,
    liveLookRevision: Int,
    isUz: Boolean,
) {
    val colors = LocalRadarColors.current
    val lang = if (isUz) "uz" else "ru"

    if (isGpsStale || !hasLocationPermission) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconBadge(
                icon = if (hasLocationPermission) "warningTriangle" else "location",
                tint = colors.warning,
                size = 28.dp,
            )
            Text(
                text = if (hasLocationPermission) {
                    if (isUz) "GPS signali yoʻq" else "Нет сигнала GPS"
                } else {
                    if (isUz) "Ogohlantirish yoʻq" else "Оповещений нет"
                },
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        return
    }

    if (camera == null || !distanceMeters.isFinite()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            RadarUiIcon(name = "shieldCheck", tint = colors.textSecondary, size = 16.dp)
            Text(
                text = if (isUz) "Yaqinda kameralar yoʻq" else "Камер рядом нет",
                style = RadarTypography.bodyMediumRegular,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        return
    }

    val alerting = isApproaching && distanceMeters <= effectiveRadius && !isPositionCoarse
    val isNear = distanceMeters <= effectiveRadius * 3.0
    // Читаем liveLookRevision, чтобы свежая янтарная тренога гасла в графит стоя без новых GPS-фиксов.
    val isActiveLive = liveLookRevision >= 0 && camera.isActiveLiveMark()
    val fillOverride: Color
    val inkOverride: Color
    val rimOverride: Color
    when {
        alerting -> {
            fillOverride = CameraEmblem.fill(camera.kind, alert = true, active = false)
            inkOverride = CameraEmblem.ink(camera.kind, alert = true, active = false)
            rimOverride = CameraEmblem.rim(camera.kind, alert = true, active = false)
        }
        isNear -> {
            fillOverride = CameraEmblem.fill(camera.kind, alert = false, active = isActiveLive)
            inkOverride = CameraEmblem.ink(camera.kind, alert = false, active = isActiveLive)
            rimOverride = CameraEmblem.rim(camera.kind, alert = false, active = isActiveLive)
        }
        else -> {
            fillOverride = colors.textTertiary
            inkOverride = colors.background
            rimOverride = Color.White
        }
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CameraCoinIcon(
            type = camera.kind,
            size = 30.dp,
            alert = alerting,
            active = isActiveLive,
            dashedRim = camera.isUnconfirmedLiveMark,
            shadow = false,
            fillOverride = fillOverride,
            inkOverride = inkOverride,
            rimOverride = rimOverride,
        )
        Text(
            text = RadarFormatting.distance(distanceMeters, lang),
            style = RadarTypography.headlineNumeral,
            color = if (alerting) colors.danger else colors.textPrimary,
            maxLines = 1,
            softWrap = false,
        )
        Text(
            text = cameraGenitiveCaption(camera.kind, isUz),
            style = RadarTypography.bodyMediumRegular,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (hasCourse || relativeBearing.isFinite()) {
            val angle = CameraDirection.arrowAngle(relativeBearing).toFloat()
            RadarUiIcon(
                name = "arrowUp",
                tint = if (alerting) colors.cameraEmblem.alertRed else colors.textSecondary,
                size = 15.dp,
                strokeScale = 1.15f,
                modifier = Modifier.rotate(angle),
            )
        }
    }
}

// ==================== 2. WeatherTodayChip (36dp капсула рядом с чипом камеры) ====================

@Composable
fun WeatherTodayChip(
    weatherToday: WeatherTodayFeed?,
    userPosition: GeoPoint?,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!enabled || weatherToday == null) return
    val colors = LocalRadarColors.current
    val near = userPosition ?: AppConfig.MAP_FALLBACK_CENTER
    val point = remember(weatherToday, near.lat, near.lon) {
        weatherToday.points
            .minByOrNull { GeoMath.fastDistance(near.lat, near.lon, it.lat, it.lon) }
            ?.takeIf { GeoMath.fastDistance(near.lat, near.lon, it.lat, it.lon) <= HudConst.WEATHER_MAX_RANGE_METERS }
    } ?: return

    val nowSec = remember(weatherToday, point) { System.currentTimeMillis() / 1000L }
    val mainHazard = point.hazards.firstOrNull { h -> h.from == 0L || (h.from <= nowSec + 6 * 3600L && h.to >= nowSec) }
    val current = point.now
    if (mainHazard == null && current == null) return

    val (glyph, tint) = when (mainHazard?.k) {
        "ice" -> "ice" to colors.weatherCold
        "snow" -> "snow" to colors.weatherCold
        "frost" -> "frost" to colors.weatherCold
        "fog" -> "fog" to colors.warning
        "wind" -> "wind" to colors.warning
        "rain" -> "rain" to colors.warning
        "thunder" -> "thunder" to colors.warning
        "heat" -> "heat" to colors.warning
        "dust" -> "dust" to colors.warning
        else -> when (current?.code ?: 0) {
            0 -> "heat" to colors.textSecondary
            in 1..3 -> "cloud" to colors.textSecondary
            45, 48 -> "fog" to colors.warning
            in 51..67, in 80..82 -> "rain" to colors.weatherCold
            in 71..77, 85, 86 -> "snow" to colors.weatherCold
            in 95..99 -> "thunder" to colors.warning
            else -> "cloud" to colors.textSecondary
        }
    }

    val tempText = current?.t?.roundToInt()?.let { t ->
        if (t < 0) "−${abs(t)}°" else "$t°"
    }

    MapChipSurface(
        modifier = modifier,
        glyph = true,
        trailingPadding = if (tempText == null) 4.dp else 12.dp,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            IconBadge(icon = glyph, tint = tint, size = 28.dp)
            if (tempText != null) {
                Text(
                    text = tempText,
                    style = RadarTypography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    color = colors.textPrimary,
                    maxLines = 1,
                )
            }
        }
    }
}

// ==================== 3. SpeedHUDView (1:1, 46sp Bold + 46dp знак, красный при превышении) ====================

/**
 * Прибор скорости 1:1 с `SpeedHUDView.swift`:
 * - `MapSurface(16dp)`, `minHeight = 62dp`, `padding(start = 14, end = 8, vertical = 6)`.
 * - Обычный фон `colors.surface`, при превышении — **СПЛОШНОЙ `colors.dangerFill` с БЕЛЫМ текстом** (НИКОГДА не зелёный!).
 * - `46sp Bold` + `"км/ч"` `15sp SemiBold` на `firstBaseline` + `SpeedLimitSign(46dp)` справа.
 * - Нажатие или удержание открывает `QuickTogglesBar`.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SpeedHudLeaf(
    locationEngine: LocationEngine,
    speedLimitsEnabled: Boolean,
    isUz: Boolean,
    onOpenQuickToggles: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val colors = LocalRadarColors.current
    val telemetry by locationEngine.telemetry.collectAsStateWithLifecycle()
    val health by locationEngine.deviceHealth.collectAsStateWithLifecycle()
    val lang = if (isUz) "uz" else "ru"

    val stale = telemetry.isGpsStale
    val limit = if (!stale && speedLimitsEnabled) telemetry.currentLimitKmh else null
    val over = !stale && telemetry.isOverspeeding
    val speedInt = telemetry.speedKmh.roundToInt().coerceAtLeast(0)

    val bg = if (over) colors.dangerFill else colors.surface
    val speedColor = if (over) Color.White else colors.textPrimary
    val unitColor = if (over) Color.White else colors.textSecondary
    val shape = RoundedCornerShape(RadarRadius.medium)
    val speedStyle = if (compact) {
        RadarTypography.alertHero.copy(fontSize = 30.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold)
    } else {
        RadarTypography.alertHero
    }
    val unitStyle = if (compact) RadarTypography.captionSemibold else RadarTypography.bodyMedium

    Box(
        modifier = modifier
            .shadow(
                elevation = 8.dp,
                shape = shape,
                ambientColor = colors.panelShadow,
                spotColor = colors.panelShadow,
            )
            .clip(shape)
            .background(bg)
            .combinedClickable(
                role = Role.Button,
                onClick = onOpenQuickToggles,
                onLongClick = onOpenQuickToggles,
            ),
    ) {
        Surface(
            color = Color.Transparent,
            shape = shape,
            border = BorderStroke(1.dp, colors.edgePanel),
            modifier = Modifier.defaultMinSize(minHeight = if (compact) RadarRadius.controlSize else 62.dp),
        ) {
            Row(
                modifier = Modifier.padding(
                    start = if (compact) 12.dp else 14.dp,
                    end = if (compact) (if (limit != null) 4.dp else 12.dp) else 8.dp,
                    top = if (compact) 3.dp else 6.dp,
                    bottom = if (compact) 3.dp else 6.dp,
                ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 4.dp)) {
                        Text(
                            text = if (stale) "—" else speedInt.toString(),
                            style = speedStyle,
                            color = speedColor,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.alignByBaseline(),
                        )
                        Text(
                            text = RadarFormatting.speedUnit(lang),
                            style = unitStyle,
                            color = unitColor,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.alignByBaseline(),
                        )
                    }
                    if (stale) {
                        Text(
                            text = if (isUz) "GPS signali yoʻq" else "нет сигнала GPS",
                            style = RadarTypography.captionSemibold,
                            color = colors.warning,
                            maxLines = 1,
                        )
                    } else if (health.isSavingBattery) {
                        Text(
                            text = if (isUz) "quvvat tejash" else "энергосбережение",
                            style = RadarTypography.captionSemibold,
                            color = if (over) Color.White else colors.warning,
                            maxLines = 1,
                        )
                    }
                }

                if (limit != null) {
                    SpeedLimitSign(
                        limitKmh = limit,
                        size = if (compact) 38.dp else 46.dp,
                        isAssumed = telemetry.limitAssumed,
                    )
                }
            }
        }
    }
}

// ==================== 4. ManeuverBanner + интегрированный LaneRowView ====================

/**
 * Верхняя синяя карточка манёвра (`GUIDING`, 1:1 с `ManeuverBanner` + `LaneRowView`):
 * - Сплошная `colors.accentFill`, `radius 24dp`, `1dp white 12%` рамка, тень `panelShadow`.
 * - Верхний ряд (`12dp` pad): `56×56` `white 18%` (`12dp`) бокс со стрелкой `38dp` + `38sp Bold` дистанция
 *   + `19sp SemiBold` улица/инструкция + `"затем [стрелка]"` при следующем манёвре `<= 500м`.
 * - Ряд полос `LaneRowView` встроен ВНУТРИ нижней части той же синей карточки:
 *   подложка `white 12%` (`12dp`), активные полосы — **сплошной БЕЛЫЙ `6dp` со стрелкой `accentFill`**,
 *   неактивные — прозрачные со стрелкой `white 45%`, разделители `1.5dp × 24dp` `white 30%`.
 */
@Composable
fun ManeuverBannerLeaf(
    locationEngine: LocationEngine,
    isUz: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val route by locationEngine.routeState.collectAsStateWithLifecycle()
    val lang = if (isUz) "uz" else "ru"

    val step = route.nextManeuver
    val kind = step?.maneuverKind ?: ManeuverKind.STRAIGHT
    val distMeters = route.distanceToManeuverMeters.takeIf { it.isFinite() } ?: route.remainingMeters
    val street = step?.streetName?.takeIf { it.isNotBlank() }
        ?: maneuverTitle(kind, step?.roundaboutExit, isUz)

    val steps = route.activeRoute?.steps.orEmpty()
    val thenStep: RouteStep? = remember(step, steps) {
        if (step == null || steps.size < 2) null
        else {
            val idx = steps.indexOfFirst {
                it === step || (abs(it.distanceAlongMeters - step.distanceAlongMeters) < 1.0 && it.maneuverKind == step.maneuverKind)
            }
            if (idx >= 0 && idx + 1 < steps.size) {
                val candidate = steps[idx + 1]
                val gap = candidate.distanceAlongMeters - step.distanceAlongMeters
                if (gap in 1.0..HudConst.MANEUVER_THEN_SHOW_METERS && candidate.maneuverKind != ManeuverKind.STRAIGHT) {
                    candidate
                } else null
            } else null
        }
    }

    val lanes = route.laneHint
    val showLanes = lanes.isNotEmpty() && lanes.size <= 8 && lanes.any { it.isValid }
    val shape = RoundedCornerShape(RadarRadius.panel)
    val ink = colors.onAccentFill

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .shadow(
                elevation = 8.dp,
                shape = shape,
                ambientColor = colors.panelShadow,
                spotColor = colors.panelShadow,
            ),
        shape = shape,
        color = colors.accentFill,
        border = BorderStroke(1.dp, ink.copy(alpha = 0.12f)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(RadarRadius.small))
                        .background(ink.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center,
                ) {
                    ManeuverArrowIcon(
                        kind = kind,
                        roundaboutExit = step?.roundaboutExit,
                        tint = ink,
                        size = 38.dp,
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = RadarFormatting.distance(distMeters, lang),
                            style = RadarTypography.speedHud,
                            color = ink,
                            maxLines = 1,
                            softWrap = false,
                        )
                        if (route.isRerouting) {
                            Text(
                                text = if (isUz) "Qayta tuzilmoqda…" else "Перестраиваем…",
                                style = RadarTypography.captionMedium,
                                color = colors.onAccentFillSecondary,
                                maxLines = 1,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = street,
                            style = RadarTypography.headline,
                            color = ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (thenStep != null && distMeters <= HudConst.MANEUVER_THEN_SHOW_METERS) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = if (isUz) "soʻng" else "затем",
                                    style = RadarTypography.bodyMedium,
                                    color = colors.onAccentFillSecondary,
                                    maxLines = 1,
                                )
                                ManeuverArrowIcon(
                                    kind = thenStep.maneuverKind,
                                    roundaboutExit = thenStep.roundaboutExit,
                                    tint = ink,
                                    size = 19.dp,
                                )
                            }
                        }
                    }
                }
            }

            if (showLanes) {
                LaneRowView(
                    lanes = lanes,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                )
            }
        }
    }
}

/** Ряд полос движения, встроенный в нижнюю часть синей карточки манёвра (1:1 с `LaneRowView`). */
@Composable
fun LaneRowView(
    lanes: List<LaneHint>,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val ink = colors.onAccentFill

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(RadarRadius.small))
            .background(ink.copy(alpha = 0.12f))
            .padding(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        lanes.forEachIndexed { idx, lane ->
            if (idx > 0) {
                Box(
                    modifier = Modifier
                        .width(1.5.dp)
                        .height(24.dp)
                        .background(ink.copy(alpha = 0.30f)),
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 32.dp)
                    .padding(horizontal = 2.dp)
                    .clip(RoundedCornerShape(RadarRadius.tiny))
                    .background(if (lane.isValid) ink else Color.Transparent),
                contentAlignment = Alignment.Center,
            ) {
                LaneArrowCanvas(
                    arrows = lane.arrows,
                    isValid = lane.isValid,
                    activeColor = colors.accentFill,
                    inactiveColor = ink.copy(alpha = 0.45f),
                    size = 22.dp,
                )
            }
        }
    }
}

// ==================== 5. StreetNamePill (36dp капсула текущей улицы) ====================

@Composable
fun StreetNamePillLeaf(
    locationEngine: LocationEngine,
    modifier: Modifier = Modifier,
) {
    val streetFlow = remember(locationEngine) {
        locationEngine.routeState.map { state ->
            state.nextManeuver?.streetName?.takeIf { it.isNotBlank() }
        }.distinctUntilChanged()
    }
    val street by streetFlow.collectAsStateWithLifecycle(
        initialValue = locationEngine.routeState.value.nextManeuver?.streetName?.takeIf { it.isNotBlank() },
    )
    val name = street ?: return
    val colors = LocalRadarColors.current

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        MapChipSurface(glyph = false, tappable = false) {
            Text(
                text = name,
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ==================== 6. ApproachAlertView (3 раскладки: FULL_SCREEN / BOTTOM_CARD / TOP_CARD) ====================

/**
 * Предупреждение о приближении к камере (всегда тёмная поверхность `#14181D`, 1:1 с `ApproachAlertView.swift`):
 * - `FULL_SCREEN` (`IDLE` / `FREE_DRIVE`): `96sp Black` дистанция, 8 делений, `64dp` знак + `38sp` скорость (белый/красный, НИКОГДА не зелёный!),
 *   `56dp` «Скрыть до следующей» + тихая `56×56` «Радар!» + контурная «Без звука до конца поездки».
 * - `BOTTOM_CARD` (`GUIDING`): тёмная `24dp` карточка над `TripLiveBar` (скорость `24sp` + `40dp` знак).
 * - `TOP_CARD` (`ROUTE_CHOICE`): тёмная `24dp` карточка сверху экрана (без скорости, `RoutePanel` остаётся снизу).
 */
@Composable
fun ApproachAlertOverlayLeaf(
    locationEngine: LocationEngine,
    layout: ApproachAlertLayout,
    speedLimitsEnabled: Boolean,
    isTripActive: Boolean,
    isMuted: Boolean,
    isUz: Boolean,
    onDismiss: (Int) -> Unit,
    onToggleMute: () -> Unit,
    onQuickReport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val telemetry by locationEngine.telemetry.collectAsStateWithLifecycle()
    val alert by locationEngine.alertState.collectAsStateWithLifecycle()
    val camera = alert.nearestCamera ?: alert.displayCamera
    if (!alert.isApproaching || camera == null) return

    CompositionLocalProvider(LocalRadarColors provides RadarPalette.Dark) {
        val colors = LocalRadarColors.current
        val lang = if (isUz) "uz" else "ru"
        val (distNum, distUnit) = RadarFormatting.distanceParts(alert.distanceMeters, lang)
        val litCount = approachLitSegments(
            distanceMeters = alert.distanceMeters,
            radiusMeters = alert.effectiveRadiusMeters,
            count = HudConst.APPROACH_SEGMENTS,
        )
        val isDriverMark = camera.isUnconfirmedMobile
        val titleText = if (isDriverMark) {
            val kindLower = RadarFormatting.cameraTypeTitle(camera.kind, lang).lowercase()
            if (isUz) "Haydovchilar belgisi: $kindLower" else "Отметка водителей: $kindLower"
        } else {
            RadarFormatting.cameraTypeTitle(camera.kind, lang)
        }
        val detailText = when {
            isDriverMark -> if (isUz) "tasdiqlanmagan" else "не подтверждена"
            camera.location.isNotBlank() -> camera.location
            else -> null
        }
        val limit = if (speedLimitsEnabled) telemetry.currentLimitKmh else null
        val speedInt = telemetry.speedKmh.roundToInt().coerceAtLeast(0)
        val isOver = telemetry.isOverspeeding
        val alertAccent = if (isDriverMark) colors.cameraEmblem.liveAmber else colors.cameraEmblem.alertRed

        when (layout) {
            ApproachAlertLayout.FULL_SCREEN -> {
                val view = LocalView.current
                val context = LocalContext.current
                DisposableEffect(view) {
                    val window = findMapActivityWindow(context)
                    val insetsController = window?.let { WindowInsetsControllerCompat(it, view) }
                    val prevLightStatusBars = insetsController?.isAppearanceLightStatusBars
                    if (insetsController != null) {
                        insetsController.isAppearanceLightStatusBars = false
                    }
                    onDispose {
                        if (insetsController != null && prevLightStatusBars != null) {
                            insetsController.isAppearanceLightStatusBars = prevLightStatusBars
                        }
                    }
                }
                Box(
                    modifier = modifier
                        .fillMaxSize()
                        .background(colors.alertSurface)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .navigationBarsPadding()
                            .padding(horizontal = 24.dp, vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // Шапка: 44dp значок + название + локация
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            AlertTypeIcon(camera = camera, isDriverMark = isDriverMark, side = 44.dp)
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = titleText,
                                    style = RadarTypography.headline,
                                    color = colors.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (!detailText.isNullOrBlank()) {
                                    Text(
                                        text = detailText,
                                        style = RadarTypography.caption,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.weight(1f))

                        // Главная дистанция 96sp Black + единица + «до камеры · ↑ прямо»
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = distNum,
                                    style = RadarTypography.alertMega,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.alignByBaseline(),
                                )
                                if (distUnit.isNotEmpty()) {
                                    Text(
                                        text = distUnit,
                                        style = RadarTypography.titleNumeral,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        modifier = Modifier.alignByBaseline(),
                                    )
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = cameraGenitiveCaption(camera.kind, isUz),
                                    style = RadarTypography.bodyMedium,
                                    color = colors.textSecondary,
                                    maxLines = 1,
                                )
                                if (alert.relativeBearing.isFinite()) {
                                    Text(text = "·", style = RadarTypography.bodyMedium, color = colors.textSecondary)
                                    val angle = CameraDirection.arrowAngle(alert.relativeBearing).toFloat()
                                    RadarUiIcon(
                                        name = "locationNorth",
                                        tint = colors.textSecondary,
                                        size = 12.dp,
                                        modifier = Modifier.rotate(angle),
                                    )
                                    Text(
                                        text = approachDirectionText(alert.relativeBearing, isUz),
                                        style = RadarTypography.bodyMedium,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.weight(1f))

                        // 8 делений шкалы приближения
                        ApproachSegmentsBar(
                            litCount = litCount,
                            total = HudConst.APPROACH_SEGMENTS,
                            litColor = alertAccent,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 20.dp),
                        )

                        // Знак лимита 64dp СЛЕВА + скорость 38sp (белая или danger, НИКОГДА не зелёная!)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            if (limit != null) {
                                SpeedLimitSign(
                                    limitKmh = limit,
                                    size = 64.dp,
                                    isAssumed = telemetry.limitAssumed,
                                )
                            }
                            Column(horizontalAlignment = Alignment.Start) {
                                Text(
                                    text = speedInt.toString(),
                                    style = RadarTypography.speedHud,
                                    color = if (isOver) colors.danger else colors.textPrimary,
                                    maxLines = 1,
                                )
                                val speedCap = if (isOver && limit != null && speedInt > limit) {
                                    val delta = speedInt - limit
                                    if (isUz) "limitdan $delta yuqori" else "на $delta выше лимита"
                                } else {
                                    if (isUz) "sizning tezligingiz" else "ваша скорость"
                                }
                                Text(
                                    text = speedCap,
                                    style = RadarTypography.captionSemibold,
                                    color = if (isOver) colors.danger else colors.textSecondary,
                                    maxLines = 1,
                                )
                            }
                        }

                        Spacer(Modifier.weight(1f))

                        // Нижние кнопки: [56dp Скрыть до следующей] + [56×56 quiet ReportButton], ниже контурная «Без звука»
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AlertHideButton(
                                    isUz = isUz,
                                    minHeight = 56.dp,
                                    onClick = { onDismiss(camera.id) },
                                    modifier = Modifier.weight(1f),
                                )
                                if (isTripActive) {
                                    ReportButton(
                                        isUz = isUz,
                                        quiet = true,
                                        onClick = onQuickReport,
                                    )
                                }
                            }
                            AlertMuteButton(
                                isMuted = isMuted,
                                isTripActive = isTripActive,
                                isUz = isUz,
                                fillWidth = false,
                                onClick = onToggleMute,
                            )
                        }
                    }
                }
            }

            ApproachAlertLayout.BOTTOM_CARD, ApproachAlertLayout.TOP_CARD -> {
                val showsSpeed = layout == ApproachAlertLayout.BOTTOM_CARD
                val shape = RoundedCornerShape(RadarRadius.panel)
                Surface(
                    modifier = modifier
                        .fillMaxWidth()
                        .shadow(
                            elevation = 10.dp,
                            shape = shape,
                            ambientColor = colors.panelShadow,
                            spotColor = colors.panelShadow,
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                    shape = shape,
                    color = colors.alertSurface,
                    border = BorderStroke(1.dp, colors.edgePanel),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // Строка 1: [40dp icon] + [38sp dist + subtitle] + [24sp speed (BOTTOM_CARD)] + [40dp sign]
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            AlertTypeIcon(camera = camera, isDriverMark = isDriverMark, side = 40.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = distNum,
                                        style = RadarTypography.speedHud,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.alignByBaseline(),
                                    )
                                    if (distUnit.isNotEmpty()) {
                                        Text(
                                            text = distUnit,
                                            style = RadarTypography.bodyBoldNumeral,
                                            color = colors.textSecondary,
                                            maxLines = 1,
                                            modifier = Modifier.alignByBaseline(),
                                        )
                                    }
                                }
                                val subLine = listOfNotNull(titleText, detailText).joinToString(" · ")
                                Text(
                                    text = subLine,
                                    style = RadarTypography.captionMedium,
                                    color = colors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (showsSpeed) {
                                Text(
                                    text = speedInt.toString(),
                                    style = RadarTypography.titleNumeral,
                                    color = if (isOver) colors.danger else colors.textPrimary,
                                    maxLines = 1,
                                )
                            }
                            if (limit != null) {
                                SpeedLimitSign(
                                    limitKmh = limit,
                                    size = 40.dp,
                                    isAssumed = telemetry.limitAssumed,
                                )
                            }
                        }

                        // Строка 2: 8 делений
                        ApproachSegmentsBar(
                            litCount = litCount,
                            total = HudConst.APPROACH_SEGMENTS,
                            litColor = alertAccent,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        // Строка 3: «Скрыть до следующей» во всю ширину
                        AlertHideButton(
                            isUz = isUz,
                            minHeight = RadarRadius.controlSize,
                            onClick = { onDismiss(camera.id) },
                            modifier = Modifier.fillMaxWidth(),
                        )

                        // Строка 4: «Без звука до конца поездки» / янтарная «Включить звук» ВЕРТИКАЛЬНО под ней
                        AlertMuteButton(
                            isMuted = isMuted,
                            isTripActive = isTripActive,
                            isUz = isUz,
                            fillWidth = true,
                            onClick = onToggleMute,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AlertTypeIcon(camera: Camera, isDriverMark: Boolean, side: Dp) {
    val colors = LocalRadarColors.current
    if (isDriverMark) {
        CameraCoinIcon(type = camera.kind, size = side, alert = true, dashedRim = true)
    } else {
        Box(
            modifier = Modifier
                .size(side)
                .clip(RoundedCornerShape(RadarRadius.small))
                .background(colors.cameraEmblem.alertRed),
            contentAlignment = Alignment.Center,
        ) {
            RadarGlyphIcon(
                glyph = RadarFormatting.cameraGlyphName(camera.kind),
                tint = Color.White,
                size = side * 0.52f,
            )
        }
    }
}

@Composable
private fun ApproachSegmentsBar(
    litCount: Int,
    total: Int,
    litColor: Color,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        for (i in 0 until total) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(if (i < litCount) litColor else colors.edgeControl),
            )
        }
    }
}

@Composable
private fun AlertHideButton(
    isUz: Boolean,
    minHeight: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Surface(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = minHeight),
        shape = RoundedCornerShape(RadarRadius.control),
        color = colors.quietFill,
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (isUz) "Keyingisigacha yashirish" else "Скрыть до следующей",
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AlertMuteButton(
    isMuted: Boolean,
    isTripActive: Boolean,
    isUz: Boolean,
    fillWidth: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val label = when {
        isMuted -> if (isUz) "Ovozni yoqish" else "Включить звук"
        isTripActive -> if (isUz) "Safar oxirigacha ovozsiz" else "Без звука до конца поездки"
        else -> if (isUz) "Ovozsiz" else "Без звука"
    }
    val fg = if (isMuted) colors.warning else colors.textSecondary
    val borderColor = if (isMuted) colors.warning else colors.edgeControl
    val borderWidth = if (isMuted) 2.dp else 1.dp

    Surface(
        onClick = onClick,
        modifier = Modifier
            .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
            .defaultMinSize(minHeight = RadarRadius.controlSize),
        shape = RoundedCornerShape(RadarRadius.control),
        color = Color.Transparent,
        border = BorderStroke(borderWidth, borderColor),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadarUiIcon(
                name = if (isMuted) "speakerOn" else "speakerOff",
                tint = fg,
                size = 16.dp,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = label,
                style = RadarTypography.bodyMediumRegular,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ==================== 7. StopTripButton + ReportButton + TripLiveBar (с морфом RoadPromptCard) ====================

/**
 * Кнопка «Стоп» 1:1 с `StopTripButton.swift`:
 * `44×44` нейтральная `quietFill` + `1dp stroke`, иконка `textPrimary` (НИКОГДА не красная!),
 * на первое касание расширяется ВЛЕВО до «Точно?» (3 с), не двигая жёлтую кнопку «Радар!».
 */
@Composable
fun StopTripButton(
    isUz: Boolean,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    var armed by remember { mutableStateOf(false) }

    LaunchedEffect(armed) {
        if (armed) {
            delay(HudConst.STOP_CONFIRM_TIMEOUT_MS)
            armed = false
        }
    }

    Surface(
        onClick = {
            if (armed) {
                armed = false
                onStop()
            } else {
                armed = true
            }
        },
        modifier = modifier
            .animateContentSize()
            .defaultMinSize(minWidth = RadarRadius.controlSize, minHeight = RadarRadius.controlSize)
            .height(RadarRadius.controlSize),
        shape = RoundedCornerShape(RadarRadius.control),
        color = colors.quietFill,
        border = BorderStroke(1.dp, colors.stroke),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = if (armed) 14.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        ) {
            RadarUiIcon(
                name = if (armed) "questionCircle" else "stop",
                tint = colors.textPrimary,
                size = 16.dp,
            )
            if (armed) {
                Text(
                    text = if (isUz) "Aniqmi?" else "Точно?",
                    style = RadarTypography.bodyBoldNumeral,
                    color = colors.textPrimary,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Жёлтая кнопка `56×56` «Радар!» 1:1 с `ReportButton.swift`:
 * `#FFD43B` + угольный `#1C1C1E` `reportTriangle` + `"Радар!"` (`12sp ExtraBold`).
 * При `quiet = true` (на полноэкранном алерте) — нейтральная `quietFill` с `textPrimary`.
 */
@Composable
fun ReportButton(
    isUz: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    quiet: Boolean = false,
) {
    val colors = LocalRadarColors.current
    val bg = if (quiet) colors.quietFill else colors.action
    val ink = if (quiet) colors.textPrimary else colors.onAction

    Surface(
        onClick = onClick,
        modifier = modifier.size(56.dp),
        shape = RoundedCornerShape(RadarRadius.control),
        color = bg,
        contentColor = ink,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 3.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        ) {
            RadarUiIcon(name = "reportTriangle", tint = ink, size = 19.dp, strokeScale = 1.15f)
            Text(
                text = if (isUz) "Radar!" else "Радар!",
                style = RadarTypography.captionBold,
                color = ink,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/** Догадка «Домой / На работу» для строки «Куда едем?» в свободной поездке (`TripDestinationRow`). */
data class TripDestinationGuessUi(
    val isHome: Boolean,
    val coordinate: GeoPoint,
    val title: String,
    val minutes: Int?,
)

/**
 * Значок «Близкие видят прибытие» (`FamilyWatchMark.swift`):
 * - `chip = false` — внутри `TripLiveBar` рядом со временем прибытия/пробегом;
 * - `chip = true` — капсулой в `tripTopRow`, пока нижней панели нет или она морфирована в вопрос.
 */
@Composable
fun FamilyWatchMark(
    isActive: Boolean,
    modifier: Modifier = Modifier,
    chip: Boolean = false,
    isUz: Boolean = false,
    menuReachable: Boolean = true,
) {
    if (!isActive) return
    val colors = LocalRadarColors.current
    val desc = if (menuReachable) {
        if (isUz) "Yaqinlar yetib borish vaqtini koʻrmoqda. Pauza — «…» menyusida."
        else "Время прибытия видят близкие. Пауза — в меню «…»."
    } else {
        if (isUz) "Yaqinlar yetib borish vaqtini koʻrmoqda"
        else "Время прибытия видят близкие"
    }
    if (chip) {
        MapChipSurface(
            modifier = modifier.semantics(mergeDescendants = true) { contentDescription = desc },
            glyph = false,
            tappable = false,
        ) {
            RadarUiIcon(name = "eye", tint = colors.accent, size = 15.dp, strokeScale = 1.15f)
        }
    } else {
        RadarUiIcon(
            name = "eye",
            tint = colors.accent,
            size = 15.dp,
            strokeScale = 1.15f,
            modifier = modifier.semantics { contentDescription = desc },
        )
    }
}

/**
 * Тонкая строка текущей улицы внутри `TripLiveBar` (`TripStreetLine` в `StreetNamePill.swift`):
 * держит постоянную высоту через невидимый пробел, когда имени нет — панель и курсор над ней не прыгают.
 */
@Composable
private fun TripStreetLineLeaf(
    locationEngine: LocationEngine,
    modifier: Modifier = Modifier,
) {
    val streetFlow = remember(locationEngine) {
        locationEngine.routeState.map { state ->
            state.nextManeuver?.streetName?.takeIf { it.isNotBlank() }
        }.distinctUntilChanged()
    }
    val street by streetFlow.collectAsStateWithLifecycle(
        initialValue = locationEngine.routeState.value.nextManeuver?.streetName?.takeIf { it.isNotBlank() },
    )
    val colors = LocalRadarColors.current
    Text(
        text = street ?: " ",
        style = RadarTypography.bodyMediumRegular,
        color = colors.textSecondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 2.dp)
            .alpha(if (street == null) 0f else 1f),
    )
}

/**
 * Строка «Куда едем?» в свободной поездке на стоянке (`TripDestinationRow.swift`):
 * поле поиска + опциональный чип догадки («Домой · 25 мин», при тесноте без минут) + «Мои места» ★.
 */
@Composable
private fun TripDestinationRow(
    guess: TripDestinationGuessUi?,
    isUz: Boolean,
    onSearch: () -> Unit,
    onRouteGuess: (GeoPoint, String) -> Unit,
    onOpenMyPlaces: () -> Unit,
    onRowHeightPx: (Int) -> Unit,
    onRowDisappeared: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val isDark = !colors.isDaylight
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val lang = if (isUz) "uz" else "ru"
    val latestOnDisappeared by rememberUpdatedState(onRowDisappeared)
    val gapPx = remember(density) { with(density) { 8.dp.roundToPx() } }

    DisposableEffect(Unit) {
        onDispose { latestOnDisappeared() }
    }

    val searchLabel = if (isUz) "Qayerga boramiz?" else "Куда едем?"
    val guessBaseLabel = guess?.let { g ->
        if (g.isHome) (if (isUz) "Uyga" else "Домой") else (if (isUz) "Ishga" else "На работу")
    }
    val guessFullLabel = if (guess != null && guessBaseLabel != null && guess.minutes != null) {
        "$guessBaseLabel · ${RadarFormatting.duration(guess.minutes * 60.0, lang)}"
    } else {
        guessBaseLabel
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords ->
                val h = coords.size.height
                if (h > 0) onRowHeightPx(h + gapPx)
            },
    ) {
        val showMinutes = remember(constraints.maxWidth, searchLabel, guessFullLabel, guess?.minutes) {
            if (guess == null || guess.minutes == null || guessFullLabel == null) {
                false
            } else {
                val searchW = textMeasurer.measure(text = searchLabel, style = RadarTypography.bodyMedium, maxLines = 1).size.width
                val guessW = textMeasurer.measure(text = guessFullLabel, style = RadarTypography.bodyMedium, maxLines = 1).size.width
                val chromePx = with(density) {
                    // search pill chrome (12+15+8+12=47dp) + guess chip chrome (14+13+6+14=47dp) + star (44dp) + 2 gaps (16dp)
                    (47 + 47 + 44 + 16).dp.roundToPx()
                }
                searchW + guessW + chromePx <= constraints.maxWidth
            }
        }
        val effectiveGuessLabel = if (showMinutes) guessFullLabel else guessBaseLabel

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                onClick = onSearch,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = RadarRadius.controlSize),
                shape = RoundedCornerShape(RadarRadius.control),
                color = colors.quietFill,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RadarUiIcon(name = "search", tint = colors.accent, size = 15.dp)
                    Text(
                        text = searchLabel,
                        style = RadarTypography.bodyMedium,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (guess != null && effectiveGuessLabel != null) {
                val chipTone = if (guess.isHome) IconTone.ROUTE else IconTone.MONEY
                Surface(
                    onClick = { onRouteGuess(guess.coordinate, guess.title) },
                    modifier = Modifier.defaultMinSize(minHeight = RadarRadius.controlSize),
                    shape = CircleShape,
                    color = colors.quietFill,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        RadarUiIcon(
                            name = if (guess.isHome) "home" else "work",
                            tint = chipTone.ink(isDark),
                            size = 13.dp,
                            strokeScale = 1.15f,
                        )
                        Text(
                            text = effectiveGuessLabel,
                            style = RadarTypography.bodyMedium,
                            color = colors.textPrimary,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            Surface(
                onClick = onOpenMyPlaces,
                modifier = Modifier.size(RadarRadius.controlSize),
                shape = CircleShape,
                color = colors.quietFill,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    RadarUiIcon(
                        name = "star",
                        tint = IconTone.MONEY.ink(isDark),
                        size = 17.dp,
                        strokeScale = 1.15f,
                    )
                }
            }
        }
    }
}

/**
 * Нижняя панель активной поездки `TripLiveBar` (1:1 с `TripLiveBar.swift` + `feat/trip-view-1210`):
 * - В обычном состоянии: опциональная строка `TripDestinationRow` сверху -> тонкая `TripStreetLine`
 *   -> строка сводки с inline `FamilyWatchMark` слева, `StopTripButton` + `ReportButton` справа.
 * - При выборе отметки / окне «Отменить» / плашке «Без звука» — **морфится НА МЕСТЕ** в `RoadPromptCard`.
 */
@Composable
fun TripLiveBarLeaf(
    locationEngine: LocationEngine,
    isReportPickerOpen: Boolean,
    canUndoLastReport: Boolean,
    showMuteNotice: Boolean,
    isUz: Boolean,
    onStopTrip: () -> Unit,
    onTapReport: () -> Unit,
    onSubmitReportType: (String) -> Unit,
    onCancelReportPicker: () -> Unit,
    onUndoReport: () -> Unit,
    onRestoreSound: () -> Unit,
    onDismissMuteNotice: () -> Unit,
    modifier: Modifier = Modifier,
    showsTripDestinations: Boolean = false,
    destinationGuess: TripDestinationGuessUi? = null,
    familyWatching: Boolean = false,
    onOpenSearch: () -> Unit = {},
    onRouteToGuess: (GeoPoint, String) -> Unit = { _, _ -> },
    onOpenMyPlaces: () -> Unit = {},
    onTripRowHeightPx: (Int) -> Unit = {},
    onTripRowDisappeared: () -> Unit = {},
) {
    val colors = LocalRadarColors.current
    val trip by locationEngine.tripState.collectAsStateWithLifecycle()
    val route by locationEngine.routeState.collectAsStateWithLifecycle()
    val lang = if (isUz) "uz" else "ru"

    val isGuiding = route.phase == NavigationFlow.Phase.GUIDING && route.activeRoute != null
    var clockEpochSec by remember { mutableLongStateOf(System.currentTimeMillis() / 1_000L) }
    val needsClockTicker = (!isGuiding && trip.startedAtSec != null) || (isGuiding && route.arrivalEpochSec == null)
    LaunchedEffect(trip.startedAtSec, needsClockTicker) {
        if (!needsClockTicker) return@LaunchedEffect
        while (true) {
            clockEpochSec = System.currentTimeMillis() / 1_000L
            delay(HudConst.ELAPSED_CLOCK_TICK_MS)
        }
    }

    val etaText: String? = if (isGuiding) {
        val etaEpoch = route.arrivalEpochSec
            ?: ArrivalClock.rounded(ArrivalClock.raw(clockEpochSec.toDouble(), route.remainingSeconds))
        RadarFormatting.clockTime(etaEpoch)
    } else null

    MapSurface(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(),
        cornerRadius = RadarRadius.panel,
        contentPadding = PaddingValues(0.dp),
    ) {
        when {
            isReportPickerOpen -> {
                ReportPickerPromptInBar(
                    etaText = etaText,
                    isUz = isUz,
                    onSubmitType = onSubmitReportType,
                    onCancel = onCancelReportPicker,
                    onTapReportButton = { onSubmitReportType("tripod") },
                )
            }

            canUndoLastReport -> {
                UndoReportPromptInBar(
                    etaText = etaText,
                    isUz = isUz,
                    onUndo = onUndoReport,
                    onTapReportButton = onTapReport,
                )
            }

            showMuteNotice -> {
                MuteNoticePromptInBar(
                    etaText = etaText,
                    isUz = isUz,
                    onRestoreSound = onRestoreSound,
                    onTimeout = onDismissMuteNotice,
                    onTapReportButton = onTapReport,
                )
            }

            else -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showsTripDestinations,
                        enter = fadeIn(tween(300, delayMillis = 150)) + expandVertically(tween(300, delayMillis = 150)),
                        exit = fadeOut(tween(180)) + shrinkVertically(tween(200)),
                    ) {
                        TripDestinationRow(
                            guess = destinationGuess,
                            isUz = isUz,
                            onSearch = onOpenSearch,
                            onRouteGuess = onRouteToGuess,
                            onOpenMyPlaces = onOpenMyPlaces,
                            onRowHeightPx = onTripRowHeightPx,
                            onRowDisappeared = onTripRowDisappeared,
                        )
                    }

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        TripStreetLineLeaf(locationEngine = locationEngine)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(0.dp),
                            ) {
                                if (isGuiding && etaText != null) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = etaText,
                                            style = RadarTypography.titleNumeral,
                                            color = colors.textPrimary,
                                            maxLines = 1,
                                        )
                                        FamilyWatchMark(
                                            isActive = familyWatching,
                                            chip = false,
                                            isUz = isUz,
                                        )
                                    }
                                    Text(
                                        text = "${RadarFormatting.duration(route.remainingSeconds, lang)} · ${RadarFormatting.distance(route.remainingMeters, lang)}",
                                        style = RadarTypography.bodyMediumRegular.copy(fontFeatureSettings = "tnum"),
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                } else {
                                    val elapsedSec = trip.startedAtSec?.let { max(0.0, clockEpochSec.toDouble() - it) } ?: 0.0
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = RadarFormatting.distance(trip.distanceMeters, lang),
                                            style = RadarTypography.headlineNumeral,
                                            color = colors.textPrimary,
                                            maxLines = 1,
                                        )
                                        FamilyWatchMark(
                                            isActive = familyWatching,
                                            chip = false,
                                            isUz = isUz,
                                        )
                                    }
                                    Text(
                                        text = if (isUz) {
                                            "yoʻlda ${RadarFormatting.duration(elapsedSec, lang)}"
                                        } else {
                                            "в пути ${RadarFormatting.duration(elapsedSec, lang)}"
                                        },
                                        style = RadarTypography.bodyMediumRegular.copy(fontFeatureSettings = "tnum"),
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            StopTripButton(
                                isUz = isUz,
                                onStop = onStopTrip,
                                modifier = Modifier.padding(end = 4.dp),
                            )
                            ReportButton(
                                isUz = isUz,
                                onClick = onTapReport,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportPickerPromptInBar(
    etaText: String?,
    isUz: Boolean,
    onSubmitType: (String) -> Unit,
    onCancel: () -> Unit,
    onTapReportButton: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val latestOnSubmit by rememberUpdatedState(onSubmitType)
    var secondsLeft by remember { mutableIntStateOf(HudConst.REPORT_AUTO_SUBMIT_SECONDS) }

    LaunchedEffect(Unit) {
        while (secondsLeft > 0) {
            delay(1_000L)
            secondsLeft--
        }
        latestOnSubmit("tripod")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Шапка: 40dp жёлтый бейдж + «Что отметить?» + ETA в углу
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(colors.action),
                contentAlignment = Alignment.Center,
            ) {
                RadarUiIcon(name = "reportTriangle", tint = colors.onAction, size = 19.dp, strokeScale = 1.15f)
            }
            Text(
                text = if (isUz) "Nimani belgilaymiz?" else "Что отметить?",
                style = RadarTypography.headlineNumeral,
                color = colors.textPrimary,
                maxLines = 2,
                modifier = Modifier
                    .weight(1f)
                    .align(Alignment.CenterVertically),
            )
            if (etaText != null) {
                Text(
                    text = etaText,
                    style = RadarTypography.bodyBoldNumeral,
                    color = colors.textSecondary,
                    maxLines = 1,
                )
            }
        }

        // Ряд: [44×72 ✕] + [Тренога (синий accentFill)] + [Пост ДПС] + [ДТП] + [прибитая 56×56 жёлтая ReportButton]
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Surface(
                onClick = onCancel,
                modifier = Modifier
                    .width(RadarRadius.controlSize)
                    .height(72.dp),
                shape = RoundedCornerShape(RadarRadius.control),
                color = colors.quietFill,
                border = BorderStroke(1.dp, colors.stroke),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    RadarUiIcon(name = "xmark", tint = colors.textSecondary, size = 18.dp, strokeScale = 1.2f)
                }
            }

            ReportMorphTile(
                glyph = "tripod",
                label = if (isUz) "Uchoyoq" else "Тренога",
                primary = true,
                onClick = { onSubmitType("tripod") },
                modifier = Modifier.weight(1f),
            )
            ReportMorphTile(
                glyph = "post",
                label = if (isUz) "YPX posti" else "Пост ДПС",
                primary = false,
                onClick = { onSubmitType("post") },
                modifier = Modifier.weight(1f),
            )
            ReportMorphTile(
                glyph = "accident",
                label = if (isUz) "YTH" else "ДТП",
                primary = false,
                onClick = { onSubmitType("accident") },
                modifier = Modifier.weight(1f),
            )

            ReportButton(
                isUz = isUz,
                onClick = onTapReportButton,
            )
        }

        // Текстовый отсчёт БЕЗ полосы прогресса!
        Text(
            text = if (isUz) {
                "Indamasangiz — uchoyoq ketadi · yana $secondsLeft s"
            } else {
                "Промолчите — уйдёт тренога · ещё $secondsLeft с"
            },
            style = RadarTypography.captionMedium.copy(fontFeatureSettings = "tnum"),
            color = colors.textTertiary,
            maxLines = 2,
        )
    }
}

@Composable
private fun ReportMorphTile(
    glyph: String,
    label: String,
    primary: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val bg = if (primary) colors.accentFill else colors.quietFill
    val fg = if (primary) colors.onAccentFill else colors.textPrimary

    Surface(
        onClick = onClick,
        modifier = modifier.height(72.dp),
        shape = RoundedCornerShape(RadarRadius.control),
        color = bg,
        border = if (primary) null else BorderStroke(1.dp, colors.stroke),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 2.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        ) {
            RadarGlyphIcon(glyph = glyph, tint = fg, size = 24.dp)
            Text(
                text = label,
                style = RadarTypography.captionSemibold.copy(
                    fontSize = 11.sp,
                    lineHeight = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = fg,
                textAlign = TextAlign.Center,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun UndoReportPromptInBar(
    etaText: String?,
    isUz: Boolean,
    onUndo: () -> Unit,
    onTapReportButton: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val totalSec = (DrivingForegroundService.UNDO_REPORT_WINDOW_MS / 1_000L).toInt().coerceAtLeast(1)
    var secondsLeft by remember { mutableIntStateOf(totalSec) }

    LaunchedEffect(Unit) {
        while (secondsLeft > 0) {
            delay(1_000L)
            secondsLeft--
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            IconBadge(icon = "checkCircle", tint = colors.success, size = 40.dp)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = if (isUz) "Belgi yuborildi" else "Отметка отправлена",
                    style = RadarTypography.headlineNumeral,
                    color = colors.textPrimary,
                    maxLines = 1,
                )
                Text(
                    text = if (isUz) "Boshqa haydovchilar koʻradi" else "Увидят другие водители",
                    style = RadarTypography.captionMedium,
                    color = colors.textSecondary,
                    maxLines = 1,
                )
            }
            if (etaText != null) {
                Text(
                    text = etaText,
                    style = RadarTypography.bodyBoldNumeral,
                    color = colors.textSecondary,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                onClick = onUndo,
                modifier = Modifier
                    .weight(1f)
                    .height(56.dp),
                shape = RoundedCornerShape(RadarRadius.control),
                color = colors.quietFill,
                border = BorderStroke(1.dp, colors.stroke),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 12.dp),
                ) {
                    RadarUiIcon(name = "undo", tint = colors.textPrimary, size = 18.dp)
                    Text(
                        text = if (isUz) "Bekor qilish" else "Отменить",
                        style = RadarTypography.bodyBoldNumeral,
                        color = colors.textPrimary,
                        maxLines = 1,
                    )
                }
            }
            ReportButton(isUz = isUz, onClick = onTapReportButton)
        }

        Text(
            text = if (isUz) {
                "Indamasangiz — belgi qoladi · yana $secondsLeft s"
            } else {
                "Промолчите — отметка останется · ещё $secondsLeft с"
            },
            style = RadarTypography.captionMedium.copy(fontFeatureSettings = "tnum"),
            color = colors.textTertiary,
            maxLines = 1,
        )
    }
}

@Composable
private fun MuteNoticePromptInBar(
    etaText: String?,
    isUz: Boolean,
    onRestoreSound: () -> Unit,
    onTimeout: () -> Unit,
    onTapReportButton: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val latestOnTimeout by rememberUpdatedState(onTimeout)
    var secondsLeft by remember { mutableIntStateOf(HudConst.MUTE_NOTICE_SECONDS) }

    LaunchedEffect(Unit) {
        while (secondsLeft > 0) {
            delay(1_000L)
            secondsLeft--
        }
        latestOnTimeout()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            IconBadge(icon = "speakerOff", tint = colors.warning, size = 40.dp)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = if (isUz) "Safar oxirigacha ovozsiz" else "Без звука до конца поездки",
                    style = RadarTypography.headlineNumeral,
                    color = colors.textPrimary,
                    maxLines = 2,
                )
                Text(
                    text = if (isUz) "Tebranish va ekran qoladi" else "Вибрация и экран остаются",
                    style = RadarTypography.captionMedium,
                    color = colors.textSecondary,
                    maxLines = 1,
                )
            }
            if (etaText != null) {
                Text(
                    text = etaText,
                    style = RadarTypography.bodyBoldNumeral,
                    color = colors.textSecondary,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                onClick = onRestoreSound,
                modifier = Modifier
                    .weight(1f)
                    .height(56.dp),
                shape = RoundedCornerShape(RadarRadius.control),
                color = colors.accentFill,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 12.dp),
                ) {
                    RadarUiIcon(name = "speakerOn", tint = colors.onAccentFill, size = 18.dp)
                    Text(
                        text = if (isUz) "Qaytarish" else "Вернуть",
                        style = RadarTypography.bodyBoldNumeral,
                        color = colors.onAccentFill,
                        maxLines = 1,
                    )
                }
            }
            ReportButton(isUz = isUz, onClick = onTapReportButton)
        }

        Text(
            text = if (isUz) {
                "Indamasangiz — ovozsiz qoladi · yana $secondsLeft s"
            } else {
                "Промолчите — звук останется выключен · ещё $secondsLeft с"
            },
            style = RadarTypography.captionMedium.copy(fontFeatureSettings = "tnum"),
            color = colors.textTertiary,
            maxLines = 1,
        )
    }
}

// ==================== 8. ParkedCarChip (отдельная нижняя капсула со стрелкой) ====================

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ParkedCarChipLeaf(
    parkedCar: ParkedCar?,
    locationEngine: LocationEngine,
    mapController: RadarMapController,
    isUz: Boolean,
    onFocusCar: (ParkedCar) -> Unit,
    onForgetCar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val car = parkedCar ?: return
    val colors = LocalRadarColors.current
    val lang = if (isUz) "uz" else "ru"

    val userCoordFlow = remember(locationEngine) {
        locationEngine.telemetry.map { it.coordinate }.distinctUntilChanged()
    }
    val userCoord by userCoordFlow.collectAsStateWithLifecycle(initialValue = locationEngine.telemetry.value.coordinate)

    val distMeters = userCoord?.let { GeoMath.fastDistance(it, car.coordinate) }
    val bearingToCar: Float? = remember(userCoord, car.lat, car.lon) {
        userCoord?.let { GeoMath.bearing(it.lat, it.lon, car.lat, car.lon).toFloat() }
    }

    var showForgetConfirm by remember { mutableStateOf(false) }

    val label = if (distMeters != null) {
        val d = RadarFormatting.distance(distMeters, lang)
        if (isUz) "Mashina · $d" else "Машина · $d"
    } else {
        if (isUz) "Mashina" else "Машина"
    }

    Box(modifier = modifier) {
        Surface(
            modifier = Modifier
                .shadow(
                    elevation = 6.dp,
                    shape = CircleShape,
                    ambientColor = colors.panelShadow,
                    spotColor = colors.panelShadow,
                )
                .defaultMinSize(minHeight = RadarRadius.controlSize)
                .clip(CircleShape)
                .combinedClickable(
                    role = Role.Button,
                    onClick = {
                        if (showForgetConfirm) showForgetConfirm = false
                        else onFocusCar(car)
                    },
                    onLongClick = { showForgetConfirm = !showForgetConfirm },
                ),
            shape = CircleShape,
            color = colors.surface,
            border = BorderStroke(1.dp, colors.edgePanel),
        ) {
            Row(
                modifier = Modifier.padding(start = 6.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(colors.accentFill),
                    contentAlignment = Alignment.Center,
                ) {
                    RadarGlyphIcon(glyph = "car", tint = colors.onAccentFill, size = 15.dp)
                }
                Text(
                    text = label,
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                )
                if (showForgetConfirm) {
                    Text(
                        text = if (isUz) "Unutish" else "Забыть",
                        style = RadarTypography.captionSemibold,
                        color = colors.danger,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.quietFill)
                            .clickable {
                                showForgetConfirm = false
                                onForgetCar()
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                } else if (bearingToCar != null) {
                    RadarUiIcon(
                        name = "locationNorth",
                        tint = colors.accent,
                        size = 12.dp,
                        modifier = Modifier.graphicsLayer {
                            val mapBearing = mapController.liveBearing
                            val rel = bearingToCar - (if (mapBearing.isFinite()) mapBearing else 0f)
                            rotationZ = ((rel % 360f) + 360f) % 360f
                        },
                    )
                }
            }
        }
    }
}

// ==================== 9. IdleDock (1:1 с IdleDock.swift — БЕЗ жёлтой «Поехать», Штрафов, Настроек!) ====================

/**
 * Нижний док режима ожидания (`IDLE`):
 * - `MapSurface(24dp, padding = 8dp)`, `Column(spacing = 8dp)`.
 * - Строка 1: `56dp` поле поиска «Куда едем?» (`14dp`, `quietFill`, синяя лупа `19dp` + `19sp SemiBold`).
 * - Строка 2: бесрамочные `44dp` `quietFill` капсулы «Домой» и «На работу» (с ETA или «✓ Вы дома»)
 *   + `Spacer(weight(1f))` + `44×44` круг `star` (`onOpenMyPlaces`) + `44×44` круг `chart` (`onOpenItogi`).
 * - Строка 3 (ТОЛЬКО в ручном старте `TripStartMode.MANUAL` и без `TripEndCard`):
 *   полноширинная **`SecondaryButton("Начать поездку", icon = "play")`** (белая/тёмная поверхность + рамка + синий текст, НЕ жёлтая!).
 */
@Composable
fun IdleDock(
    homePlace: SavedPlace?,
    workPlace: SavedPlace?,
    homeMinutes: Int?,
    workMinutes: Int?,
    userPosition: GeoPoint?,
    showManualStartButton: Boolean,
    isUz: Boolean,
    onSearch: () -> Unit,
    onRouteToPlace: (GeoPoint, String) -> Unit,
    onOpenMyPlaces: () -> Unit,
    onOpenItogi: () -> Unit,
    onStartTrip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val lang = if (isUz) "uz" else "ru"

    val isAtHome = homePlace != null && userPosition != null &&
        GeoMath.fastDistance(userPosition, homePlace.coordinate) <= HudConst.HOME_WORK_HERE_METERS
    val isAtWork = workPlace != null && userPosition != null &&
        GeoMath.fastDistance(userPosition, workPlace.coordinate) <= HudConst.HOME_WORK_HERE_METERS

    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.panel,
        contentPadding = PaddingValues(8.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Строка 1: 56dp поле «Куда едем?»
            Surface(
                onClick = onSearch,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 56.dp),
                shape = RoundedCornerShape(RadarRadius.control),
                color = colors.quietFill,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    RadarUiIcon(name = "search", tint = colors.accent, size = 19.dp)
                    Text(
                        text = if (isUz) "Qayerga boramiz?" else "Куда едем?",
                        style = RadarTypography.headline,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Строка 2: Дом + Работа (бесрамочные капсулы 44dp, без сжатия) + star + chart (44×44 круги)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val isDark = !colors.isDaylight
                    val homeBase = if (isUz) "Uyga" else "Домой"
                    val homeLabel = when {
                        isAtHome -> if (isUz) "Uydasiz" else "Вы дома"
                        homeMinutes != null -> "$homeBase · ${RadarFormatting.duration(homeMinutes * 60.0, lang)}"
                        else -> homeBase
                    }
                    IdlePlaceCapsule(
                        icon = if (isAtHome) "check" else "home",
                        iconTint = IconTone.ROUTE.ink(isDark),
                        label = homeLabel,
                        enabled = !isAtHome,
                        onClick = {
                            val p = homePlace
                            if (p != null) onRouteToPlace(p.coordinate, p.name.ifBlank { homeBase })
                            else onOpenMyPlaces()
                        },
                    )

                    val workBase = if (isUz) "Ishga" else "На работу"
                    val workLabel = when {
                        isAtWork -> if (isUz) "Ishdasiz" else "Вы на работе"
                        workMinutes != null -> "$workBase · ${RadarFormatting.duration(workMinutes * 60.0, lang)}"
                        else -> workBase
                    }
                    IdlePlaceCapsule(
                        icon = if (isAtWork) "check" else "work",
                        iconTint = IconTone.MONEY.ink(isDark),
                        label = workLabel,
                        enabled = !isAtWork,
                        onClick = {
                            val p = workPlace
                            if (p != null) onRouteToPlace(p.coordinate, p.name.ifBlank { workBase })
                            else onOpenMyPlaces()
                        },
                    )
                }

                val isDarkBtn = !colors.isDaylight
                IdleDockCircleButton(icon = "star", iconTint = IconTone.MONEY.ink(isDarkBtn), onClick = onOpenMyPlaces)
                IdleDockCircleButton(icon = "chart", iconTint = IconTone.TRIP.ink(isDarkBtn), onClick = onOpenItogi)
            }

            // Строка 3: «Начать поездку» (SecondaryButton — ТОЛЬКО в ручном режиме старта!)
            if (showManualStartButton) {
                SecondaryButton(
                    text = if (isUz) "Safarni boshlash" else "Начать поездку",
                    icon = "play",
                    onClick = onStartTrip,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun IdlePlaceCapsule(
    icon: String,
    iconTint: Color,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    if (enabled) {
        Surface(
            onClick = onClick,
            modifier = modifier.defaultMinSize(minHeight = RadarRadius.controlSize),
            shape = CircleShape,
            color = colors.quietFill,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RadarUiIcon(name = icon, tint = iconTint, size = 14.dp, strokeScale = 1.15f)
                Text(
                    text = label,
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    } else {
        Surface(
            modifier = modifier.defaultMinSize(minHeight = RadarRadius.controlSize),
            shape = CircleShape,
            color = colors.quietFill,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RadarUiIcon(name = icon, tint = iconTint, size = 14.dp, strokeScale = 1.2f)
                Text(
                    text = label,
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun IdleDockCircleButton(
    icon: String,
    iconTint: Color,
    onClick: () -> Unit,
) {
    val colors = LocalRadarColors.current
    Surface(
        onClick = onClick,
        modifier = Modifier.size(RadarRadius.controlSize),
        shape = CircleShape,
        color = colors.quietFill,
    ) {
        Box(contentAlignment = Alignment.Center) {
            RadarUiIcon(name = icon, tint = iconTint, size = 19.dp)
        }
    }
}

// ==================== 10. RoutePanel (1:1 с RoutePanel.swift) ====================

@Composable
fun RoutePanel(
    destinationLabel: String?,
    alternatives: List<RouteOption>,
    selectedIndex: Int,
    cameraCounts: List<Int>,
    isOffline: Boolean,
    isBuilding: Boolean,
    isUz: Boolean,
    onSelectAlternative: (Int) -> Unit,
    onOpenRouteCameras: () -> Unit,
    onCancel: () -> Unit,
    onStartGuidance: () -> Unit,
    modifier: Modifier = Modifier,
    trafficDelays: List<Double?> = emptyList(),
) {
    val colors = LocalRadarColors.current
    val lang = if (isUz) "uz" else "ru"
    val selected = alternatives.getOrNull(selectedIndex) ?: alternatives.firstOrNull()
    val selectedCameras = cameraCounts.getOrElse(selectedIndex) { 0 }
    var nowSec by remember { mutableDoubleStateOf(System.currentTimeMillis() / 1000.0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(HudConst.ELAPSED_CLOCK_TICK_MS)
            nowSec = System.currentTimeMillis() / 1000.0
        }
    }
    val arrivalText = remember(selected?.durationSeconds, nowSec) {
        selected?.let {
            RadarFormatting.clockTime(ArrivalClock.rounded(ArrivalClock.raw(nowSec, it.durationSeconds)))
        } ?: ""
    }

    // Определяем ярлыки вариантов (Быстрый / Меньше камер / Без камер / Короткий)
    val fastestIdx = alternatives.indices.minByOrNull { alternatives[it].durationSeconds } ?: 0
    val shortestIdx = alternatives.indices.minByOrNull { alternatives[it].distanceMeters } ?: 0
    val fastestCams = cameraCounts.getOrElse(fastestIdx) { 0 }

    val variantLabels = remember(alternatives, cameraCounts, isUz) {
        alternatives.mapIndexed { idx, _ ->
            val cams = cameraCounts.getOrElse(idx) { 0 }
            when {
                idx == fastestIdx -> if (isUz) "Tezroq" else "Быстрый"
                cams == 0 && fastestCams > 0 -> if (isUz) "Kamerasiz" else "Без камер"
                cams < fastestCams -> if (isUz) "Kamroq kamera" else "Меньше камер"
                idx == shortestIdx && idx != fastestIdx -> if (isUz) "Qisqaroq" else "Короткий"
                else -> if (isUz) "Variant ${idx + 1}" else "Вариант ${idx + 1}"
            }
        }
    }

    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.panel,
        contentPadding = PaddingValues(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Шапка: цель + CloseButton
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = destinationLabel?.takeIf { it.isNotBlank() }
                        ?: if (isUz) "Tanlangan manzil" else "Точка на карте",
                    style = RadarTypography.headline,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                CloseButton(onClick = onCancel)
            }

            // Варианты или одиночная сводка
            val anyTraffic = !isOffline && trafficDelays.any { it != null }
            if (alternatives.size > 1) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    alternatives.forEachIndexed { idx, opt ->
                        val isSelected = idx == selectedIndex
                        val camCount = cameraCounts.getOrElse(idx) { 0 }
                        val delaySec = trafficDelays.getOrNull(idx)
                        val cardShape = RoundedCornerShape(RadarRadius.medium)
                        Surface(
                            onClick = { if (!isBuilding) onSelectAlternative(idx) },
                            modifier = Modifier.weight(1f),
                            shape = cardShape,
                            color = if (isSelected) colors.accentFill else colors.surface,
                            border = if (isSelected) null else BorderStroke(1.dp, colors.stroke),
                        ) {
                            Box(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 11.dp, end = 11.dp, top = 10.dp, bottom = 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        text = variantLabels.getOrElse(idx) { "" },
                                        style = RadarTypography.captionBold,
                                        color = if (isSelected) colors.onAccentFill else colors.accent,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = RadarFormatting.duration(opt.durationSeconds, lang),
                                        style = RadarTypography.headlineNumeral,
                                        color = if (isSelected) colors.onAccentFill else colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${RadarFormatting.distance(opt.distanceMeters, lang)} · ${camerasCountLabel(camCount, isUz)}",
                                        style = RadarTypography.captionSemibold,
                                        color = if (isSelected) colors.onAccentFillSecondary else colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (anyTraffic) {
                                        val isDelayed = delaySec != null && delaySec >= 60.0
                                        val trafficText = when {
                                            delaySec == null -> " "
                                            isDelayed -> "+${RadarFormatting.duration(delaySec, lang)}"
                                            else -> if (isUz) "tirbandliksiz" else "без пробок"
                                        }
                                        val trafficInk = when {
                                            delaySec == null -> Color.Transparent
                                            isSelected -> colors.onAccentFillSecondary
                                            isDelayed -> colors.warning
                                            else -> colors.success
                                        }
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            if (delaySec != null) {
                                                RadarGlyphIcon(glyph = "car", tint = trafficInk, size = 12.dp)
                                            }
                                            Text(
                                                text = trafficText,
                                                style = RadarTypography.captionBold,
                                                color = trafficInk,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                                // Цветная полоска альтернативной линии снизу (у невыбранного)
                                if (!isSelected) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomCenter)
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp)
                                            .padding(bottom = 5.dp)
                                            .height(4.dp)
                                            .clip(CircleShape)
                                            .background(RouteColors.alternative(colors.isDaylight)),
                                    )
                                }
                            }
                        }
                    }
                }

                // Строка выбора под плитками («Быстрый · прибытие 19:38»)
                if (selected != null) {
                    val chosenLabel = variantLabels.getOrElse(selectedIndex) { "" }
                    val arrivalPhrase = if (isUz) "yetib borish $arrivalText" else "прибытие $arrivalText"
                    val choiceText = if (chosenLabel.isNotBlank()) "$chosenLabel · $arrivalPhrase" else arrivalPhrase
                    Text(
                        text = choiceText,
                        style = RadarTypography.captionMedium,
                        color = colors.textSecondary,
                        maxLines = 2,
                    )
                }
            } else if (selected != null) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = RadarFormatting.duration(selected.durationSeconds, lang),
                        style = RadarTypography.metric,
                        color = colors.textPrimary,
                        maxLines = 1,
                    )
                    val arrivalPhrase = if (isUz) "yetib borish $arrivalText" else "прибытие $arrivalText"
                    Text(
                        text = "${RadarFormatting.distance(selected.distanceMeters, lang)} · ${camerasCountLabel(selectedCameras, isUz)} · $arrivalPhrase",
                        style = RadarTypography.bodyMediumRegular.copy(fontFeatureSettings = "tnum"),
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (isOffline) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    RadarUiIcon(
                        name = "warningTriangle",
                        tint = colors.warning,
                        size = 16.dp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = if (isUz) "Tarmoqsiz taxminiy yoʻnalish" else "Маршрут без сети, приблизительно",
                            style = RadarTypography.bodyMedium,
                            color = colors.warning,
                        )
                        Text(
                            text = if (isUz) {
                                "Burilish cheklovlarisiz. Aloqa tiklansa — aniq yoʻnalishga almashtiramiz"
                            } else {
                                "Без запретов поворотов и подсказок манёвров. Появится связь — заменю точным"
                            },
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                        )
                    }
                }
            }

            // Нижний ряд: широкая жёлтая PrimaryButton «Поехали» СЛЕВА + 56×54 camerasPlate СПРАВА!
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PrimaryButton(
                    text = if (isUz) "Ketdik" else "Поехали",
                    icon = "play",
                    enabled = !isBuilding,
                    onClick = onStartGuidance,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    onClick = onOpenRouteCameras,
                    enabled = !isBuilding,
                    modifier = Modifier.size(width = 56.dp, height = 54.dp),
                    shape = RoundedCornerShape(RadarRadius.medium),
                    color = colors.quietFill,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                    ) {
                        RadarGlyphIcon(
                            glyph = "camera",
                            tint = if (selectedCameras == 0) colors.textSecondary else colors.textPrimary,
                            size = 16.dp,
                        )
                        Text(
                            text = selectedCameras.toString(),
                            style = RadarTypography.bodyBoldNumeral,
                            color = colors.textPrimary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

// ==================== 11. RouteBuildCard (снизу над доком) ====================

@Composable
fun RouteBuildCard(
    isBuilding: Boolean,
    destinationLabel: String?,
    routeError: String?,
    canRetry: Boolean,
    isUz: Boolean,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    if (!isBuilding && routeError == null) return

    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.medium,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    ) {
        if (isBuilding) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.2.dp,
                    color = colors.accent,
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val dest = destinationLabel?.takeIf { it.isNotBlank() }
                    Text(
                        text = if (dest != null) {
                            if (isUz) "Yoʻnalish tuzilmoqda: $dest" else "Строим маршрут: $dest"
                        } else {
                            if (isUz) "Yoʻnalish tuzilmoqda…" else "Строим маршрут…"
                        },
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (isUz) "Eng qulay yoʻl izlanmoqda…" else "Ищем маршрут…",
                        style = RadarTypography.captionMedium,
                        color = colors.textSecondary,
                        maxLines = 1,
                    )
                }
                PillButton(
                    text = if (isUz) "Bekor" else "Отмена",
                    style = PillButtonStyle.QUIET,
                    onClick = onCancel,
                )
            }
        } else if (routeError != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                RadarUiIcon(name = "warningTriangle", tint = colors.warning, size = 19.dp)
                Text(
                    text = routeError,
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (canRetry) {
                    PillButton(
                        text = if (isUz) "Qayta" else "Повторить",
                        style = PillButtonStyle.ACCENT,
                        onClick = onRetry,
                    )
                }
                CloseButton(onClick = onDismissError)
            }
        }
    }
}

// ==================== 12. ArrivalCardView (заменяет TripLiveBar, прячет правую колонку и скорость) ====================

@Composable
fun ArrivalCardLeaf(
    locationEngine: LocationEngine,
    destinationLabel: String?,
    destinationPoint: GeoPoint?,
    isTripActive: Boolean,
    autoFinishEnabled: Boolean,
    isUz: Boolean,
    onStopTrip: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val telemetry by locationEngine.telemetry.collectAsStateWithLifecycle()
    val needsConfirm = telemetry.speedKmh >= HudConst.ARRIVAL_CONFIRM_MIN_KMH

    var isArmed by remember { mutableStateOf(false) }
    LaunchedEffect(isArmed) {
        if (isArmed) {
            delay(HudConst.STOP_CONFIRM_TIMEOUT_MS)
            isArmed = false
        }
    }

    // Автосворачивание, если поехали дальше (искать парковку)
    val shouldCollapse = remember(isTripActive, telemetry.speedKmh, telemetry.coordinate, destinationPoint) {
        if (!isTripActive) false
        else if (telemetry.speedKmh >= HudConst.ARRIVAL_COLLAPSE_KMH) true
        else {
            val here = telemetry.coordinate
            val dest = destinationPoint
            here != null && dest != null && GeoMath.fastDistance(here, dest) > HudConst.ARRIVAL_COLLAPSE_METERS
        }
    }
    LaunchedEffect(shouldCollapse) {
        if (shouldCollapse) onDismiss()
    }
    LaunchedEffect(isTripActive) {
        if (!isTripActive) {
            delay(12_000L)
            onDismiss()
        }
    }

    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.panel,
        contentPadding = PaddingValues(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(colors.quietFill),
                    contentAlignment = Alignment.Center,
                ) {
                    RadarGlyphIcon(glyph = "flag", tint = colors.success, size = 20.dp)
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val dest = destinationLabel?.takeIf { it.isNotBlank() }
                    Text(
                        text = if (dest != null) {
                            if (isUz) "Yetib keldik: $dest" else "Приехали: $dest"
                        } else {
                            if (isUz) "Yetib keldik" else "Приехали"
                        },
                        style = RadarTypography.headlineNumeral,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isTripActive && autoFinishEnabled) {
                        Text(
                            text = if (isUz) "Toʻxtaganingizda oʻzi yakunlanadi" else "Завершится сама, когда встанете",
                            style = RadarTypography.captionMedium,
                            color = colors.textSecondary,
                            maxLines = 1,
                        )
                    }
                }
            }

            if (isTripActive) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    PrimaryButton(
                        text = if (isArmed) {
                            if (isUz) "Aniqmi? Yana bosing" else "Точно? Нажмите ещё раз"
                        } else {
                            if (isUz) "Safarni tugatish" else "Завершить поездку"
                        },
                        icon = if (isArmed) "questionCircle" else "stop",
                        onClick = {
                            if (!needsConfirm || isArmed) {
                                isArmed = false
                                onStopTrip()
                                onDismiss()
                            } else {
                                isArmed = true
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (needsConfirm) {
                        Text(
                            text = if (isUz) "Harakatda — ikki marta bosing" else "На ходу — двойным касанием",
                            style = RadarTypography.captionMedium,
                            color = colors.textSecondary,
                        )
                    }
                }
            }

            QuietButton(
                text = if (isUz) "Yigʻish" else "Свернуть",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

// ==================== 13. TripEndCard (1:1 с TripEndCard.swift — пороги 75/60, IconBadge 30dp) ====================

@Composable
fun TripEndCard(
    trip: TripRecord,
    isUz: Boolean,
    onOpenDetail: () -> Unit,
    onShare: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val lang = if (isUz) "uz" else "ru"
    val (distNum, distUnit) = RadarFormatting.distanceParts(trip.distanceMeters, lang)
    val scoreInt = trip.score?.roundToInt()

    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.panel,
        contentPadding = PaddingValues(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Шапка: «Поездка сохранена» + PillButton(«Поделиться») + CloseButton
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = if (isUz) "Safar saqlandi" else "Поездка сохранена",
                    style = RadarTypography.bodyMedium,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                PillButton(
                    text = if (isUz) "Ulashish" else "Поделиться",
                    icon = "share",
                    style = PillButtonStyle.QUIET,
                    onClick = onShare,
                )
                CloseButton(onClick = onDismiss)
            }

            // Кликабельная строка пробега + «балл N / из чего ›» (пороги 75 / 60!)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(RadarRadius.small))
                    .clickable(role = Role.Button, onClick = onOpenDetail)
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = distNum,
                            style = RadarTypography.speedHud,
                            color = colors.textPrimary,
                            maxLines = 1,
                            modifier = Modifier.alignByBaseline(),
                        )
                        Text(
                            text = distUnit,
                            style = RadarTypography.headline,
                            color = colors.textSecondary,
                            maxLines = 1,
                            modifier = Modifier.alignByBaseline(),
                        )
                    }
                    val movingDur = RadarFormatting.duration(trip.movingDuration.takeIf { it > 0.0 } ?: trip.duration, lang)
                    val driveSuffix = if (isUz) " rulda" else " за рулём"
                    Text(
                        text = buildAnnotatedString {
                            withStyle(SpanStyle(color = colors.textPrimary, fontWeight = FontWeight.SemiBold)) {
                                append(movingDur)
                            }
                            withStyle(SpanStyle(color = colors.textSecondary, fontWeight = FontWeight.Normal)) {
                                append(driveSuffix)
                            }
                        },
                        style = RadarTypography.body,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (scoreInt != null) {
                        Text(
                            text = if (isUz) "$scoreInt ball" else "балл $scoreInt",
                            style = RadarTypography.headlineNumeral,
                            color = colors.scoreColor(scoreInt),
                            maxLines = 1,
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = if (isUz) "nimadan" else "из чего",
                            style = RadarTypography.captionSemibold,
                            color = colors.accent,
                        )
                        RadarUiIcon(name = "chevronRight", tint = colors.accent, size = 12.dp, strokeScale = 1.2f)
                    }
                }
            }

            // Строка заработанного с нейтральным IconBadge(30dp)
            val factTint = when {
                scoreInt == null -> colors.danger
                scoreInt >= 75 -> colors.warning
                else -> colors.scoreColor(scoreInt)
            }
            val tally = trip.cameraTally
            val (rewardIcon, rewardIconTint, rewardText, rewardTextColor) = when (val v = trip.verdict) {
                is TripRecord.Verdict.Risk -> Quad(
                    "warningTriangle",
                    factTint,
                    if (isUz) "≈ ${RadarFormatting.money(v.sum, lang)} kelishi mumkin · taxminiy baho"
                    else "Могут прийти ≈ ${RadarFormatting.money(v.sum, lang)} · оценка, не постановления",
                    factTint,
                )
                is TripRecord.Verdict.Overspeed -> Quad(
                    "warningTriangle",
                    factTint,
                    if (isUz) "Jarima xavfli oshirishlar: ${v.count}" else "Штрафуемых превышений: ${v.count}",
                    factTint,
                )
                is TripRecord.Verdict.Edge -> Quad(
                    "exclamationCircle",
                    colors.warning,
                    if (tally.clean > 0) {
                        if (isUz) "Kameralar: limitda ${tally.clean} · chegarada ${v.count}"
                        else "Камеры: в лимите ${tally.clean} · на грани ${v.count}"
                    } else {
                        if (isUz) "Chegaradagi kameralar: ${v.count} — ball kamaydi"
                        else "Камеры на грани: ${v.count} — штрафа обычно нет, балл снят"
                    },
                    colors.textPrimary,
                )
                TripRecord.Verdict.Clean -> Quad(
                    "checkCircle",
                    colors.success,
                    if (trip.camerasPassed == 1) {
                        if (isUz) "Kamera — tezlik oshirmasdan" else "Камера — без превышения"
                    } else {
                        if (isUz) "Barcha ${trip.camerasPassed} kamera — tezlik oshirmasdan"
                        else "Все ${trip.camerasPassed} камер — без превышения"
                    },
                    colors.textPrimary,
                )
                TripRecord.Verdict.NoCameras -> Quad(
                    "shieldCheck",
                    colors.success,
                    if (isUz) "Yoʻlda kameralar uchramadi" else "Без камер на пути",
                    colors.textPrimary,
                )
                TripRecord.Verdict.UnknownLimits -> Quad(
                    "camera",
                    colors.textSecondary,
                    if (isUz) "Oʻtilgan kameralar: ${trip.camerasPassed}" else "Камер пройдено: ${trip.camerasPassed}",
                    colors.textPrimary,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IconBadge(icon = rewardIcon, tint = rewardIconTint, size = 30.dp)
                Text(
                    text = rewardText,
                    style = RadarTypography.bodyMedium,
                    color = rewardTextColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

// ==================== 14. Правая колонка управления (1:1 с MapScreen+Controls.swift) ====================

/**
 * Правая колонка `44dp` `CircleControl`s (`spacing = 12dp`), прибитая к верхнему правому углу
 * ровно на `10dp` ниже `topPanels`:
 * - `IDLE`: `[⋯]` → `[3-state Orientation]` → `[Compass?]` → `[TrafficScoreChip?]` → `[Zoom capsule?]` → `[Mute]`
 * - `ROUTE_CHOICE`: `[⋯]` → `[3-state Orientation]` → `[Compass?]` → `[TrafficScoreChip?]` → `[Overview]` → `[Zoom capsule?]` → `[Mute]`
 * - `FREE_DRIVE`: `[⋯]` → `[3-state Orientation]` → `[Compass?]` → `[TrafficScoreChip?]` → `[Mute]`
 * - `GUIDING`: `[⋯]` → `[Overview]` → `[3-state Orientation]` → `[Compass?]` → `[TrafficScoreChip?]` → `[Mute]`
 * НЕТ круга «Слои», НЕТ круга «Рядом», НЕТ красной кнопки «Радар!»!
 */
@Composable
internal fun RightControlColumn(
    isTripActive: Boolean,
    isGuiding: Boolean,
    hasRoute: Boolean,
    isTripMenuOpen: Boolean,
    orientation: MapOrientation,
    mapController: RadarMapController,
    cityTrafficScore: CityTrafficScore?,
    trafficLayerEnabled: Boolean,
    showZoomButtons: Boolean,
    isMuted: Boolean,
    onToggleTripMenu: () -> Unit,
    onRouteOverview: () -> Unit,
    onCycleOrientation: () -> Unit,
    onResetNorth: () -> Unit,
    onOpenTrafficLegend: () -> Unit,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onToggleMute: () -> Unit,
    onOpenQuickToggles: () -> Unit,
    modifier: Modifier = Modifier,
    maxSlots: Int? = null,
) {
    val colors = LocalRadarColors.current
    val isNorthUp by mapController.isNorthUp.collectAsStateWithLifecycle()

    // Ограничиваем второстепенные кнопки по просвету колонки (TripScreenLayout.columnRoomSlots)
    val fixedSlots = 3 + if (isGuiding && hasRoute) 1 else 0
    var freeSlots = if (maxSlots != null) (maxSlots - fixedSlots).coerceAtLeast(0) else Int.MAX_VALUE
    val showCompass = !isNorthUp && freeSlots >= 1
    if (showCompass) freeSlots -= 1
    val showTrafficScore = trafficLayerEnabled && cityTrafficScore != null && freeSlots >= 1
    if (showTrafficScore) freeSlots -= 1
    val showIdleOverview = !isTripActive && hasRoute && freeSlots >= 1
    if (showIdleOverview) freeSlots -= 1
    val showZoom = !isTripActive && showZoomButtons && freeSlots >= 2

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. «⋯» Ещё
        CircleControl(onClick = onToggleTripMenu) {
            RadarUiIcon(
                name = "ellipsis",
                tint = if (isTripMenuOpen) colors.accent else colors.textPrimary,
                size = 19.dp,
            )
        }

        // 2. В GUIDING: «Весь маршрут» сразу под «⋯»
        if (isGuiding && hasRoute) {
            CircleControl(onClick = onRouteOverview) {
                RadarUiIcon(name = "routeOverview", tint = colors.textPrimary, size = 19.dp)
            }
        }

        // 3. 3-state Orientation — ВСЕГДА видна (FREE / FOLLOWING / HEADING)
        val (orientIcon, orientTint) = when (orientation) {
            MapOrientation.FREE -> "location" to colors.textPrimary
            MapOrientation.FOLLOWING -> "locationFill" to colors.accent
            MapOrientation.HEADING -> "locationNorth" to colors.accent
        }
        CircleControl(onClick = onCycleOrientation) {
            RadarUiIcon(name = orientIcon, tint = orientTint, size = 19.dp)
        }

        // 4. Компас (только когда карта повёрнута руками и есть слот в просвете)
        if (showCompass) {
            MapCompassLeaf(
                mapController = mapController,
                onResetNorth = onResetNorth,
            )
        }

        // 5. Балл пробок города с цветным кольцом
        if (showTrafficScore && cityTrafficScore != null) {
            TrafficScoreChipControl(
                score = cityTrafficScore,
                onClick = onOpenTrafficLegend,
            )
        }

        // 6. В ROUTE_CHOICE (без активной поездки): «Весь маршрут»
        if (showIdleOverview) {
            CircleControl(onClick = onRouteOverview) {
                RadarUiIcon(name = "routeOverview", tint = colors.textPrimary, size = 19.dp)
            }
        }

        // 7. Единая капсула масштаба +/− (только вне поездки, если включена в «Слоях» и влезает)
        if (showZoom) {
            MapZoomCapsule(onZoomIn = onZoomIn, onZoomOut = onZoomOut)
        }

        // 8. Звук (янтарное кольцо 2dp при mute; долгое нажатие -> QuickTogglesBar)
        MapMuteControl(
            isMuted = isMuted,
            onToggleMute = onToggleMute,
            onOpenQuickToggles = onOpenQuickToggles,
        )
    }
}

@Composable
private fun MapCompassLeaf(
    mapController: RadarMapController,
    onResetNorth: () -> Unit,
) {
    val isNorthUp by mapController.isNorthUp.collectAsStateWithLifecycle()
    if (isNorthUp) return
    val colors = LocalRadarColors.current
    val needleColor = colors.textPrimary
    CircleControl(onClick = onResetNorth) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.graphicsLayer {
                val b = mapController.liveBearing
                rotationZ = if (b.isFinite()) -b else 0f
            },
        ) {
            Spacer(
                modifier = Modifier
                    .size(width = 8.dp, height = 6.dp)
                    .drawWithCache {
                        val triangle = Path().apply {
                            moveTo(size.width / 2f, 0f)
                            lineTo(size.width, size.height)
                            lineTo(0f, size.height)
                            close()
                        }
                        onDrawBehind {
                            drawPath(triangle, color = needleColor)
                        }
                    },
            )
            Text(
                text = "N",
                style = RadarTypography.bodyBoldNumeral,
                fontSize = 14.sp,
                lineHeight = 14.sp,
                color = needleColor,
            )
        }
    }
}

@Composable
private fun TrafficScoreChipControl(
    score: CityTrafficScore,
    onClick: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val ringColor = TrafficColors.levelColor(score.level, colors.isDaylight)
    CircleControl(onClick = onClick) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val strokePx = 3.5.dp.toPx()
                val inset = 2.5.dp.toPx() + strokePx / 2f
                drawCircle(
                    color = ringColor,
                    radius = size.minDimension / 2f - inset,
                    center = Offset(size.width / 2f, size.height / 2f),
                    style = Stroke(width = strokePx),
                )
            }
            Text(
                text = score.value.toString(),
                style = RadarTypography.headlineNumeral,
                color = colors.textPrimary,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun MapZoomCapsule(
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
) {
    val colors = LocalRadarColors.current
    Surface(
        modifier = Modifier
            .width(RadarRadius.controlSize)
            .shadow(
                elevation = 5.dp,
                shape = CircleShape,
                ambientColor = Color(0x2E000000),
                spotColor = Color(0x2E000000),
            ),
        shape = CircleShape,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.edgeControl),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(RadarRadius.controlSize)
                    .clickable(role = Role.Button, onClick = onZoomIn),
                contentAlignment = Alignment.Center,
            ) {
                RadarUiIcon(name = "plus", tint = colors.textPrimary, size = 19.dp)
            }
            Box(
                modifier = Modifier
                    .width(24.dp)
                    .height(1.dp)
                    .background(colors.stroke),
            )
            Box(
                modifier = Modifier
                    .size(RadarRadius.controlSize)
                    .clickable(role = Role.Button, onClick = onZoomOut),
                contentAlignment = Alignment.Center,
            ) {
                RadarUiIcon(name = "minus", tint = colors.textPrimary, size = 19.dp)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MapMuteControl(
    isMuted: Boolean,
    onToggleMute: () -> Unit,
    onOpenQuickToggles: () -> Unit,
) {
    val colors = LocalRadarColors.current
    Surface(
        modifier = Modifier
            .size(RadarRadius.controlSize)
            .shadow(
                elevation = 5.dp,
                shape = CircleShape,
                ambientColor = Color(0x2E000000),
                spotColor = Color(0x2E000000),
            )
            .clip(CircleShape)
            .combinedClickable(
                role = Role.Button,
                onClick = onToggleMute,
                onLongClick = onOpenQuickToggles,
            ),
        shape = CircleShape,
        color = colors.surface,
        border = BorderStroke(
            width = if (isMuted) 2.dp else 1.dp,
            color = if (isMuted) colors.warning else colors.edgeControl,
        ),
    ) {
        Box(contentAlignment = Alignment.Center) {
            RadarUiIcon(
                name = if (isMuted) "speakerOff" else "speakerOn",
                tint = if (isMuted) colors.warning else colors.textPrimary,
                size = 19.dp,
            )
        }
    }
}

private tailrec fun findMapActivityWindow(context: Context?): Window? = when (context) {
    is Activity -> context.window
    is ContextWrapper -> findMapActivityWindow(context.baseContext)
    else -> null
}
