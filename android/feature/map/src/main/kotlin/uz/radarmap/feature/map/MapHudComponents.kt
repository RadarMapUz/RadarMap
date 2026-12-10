package uz.radarmap.feature.map

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import uz.radarmap.data.SavedPlace
import uz.radarmap.designsystem.CameraCoinIcon
import uz.radarmap.designsystem.ChoiceChip
import uz.radarmap.designsystem.CircleControl
import uz.radarmap.designsystem.CloseButton
import uz.radarmap.designsystem.IconTile
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.MapSurface
import uz.radarmap.designsystem.PillButton
import uz.radarmap.designsystem.PillButtonStyle
import uz.radarmap.designsystem.PrimaryButton
import uz.radarmap.designsystem.QuietButton
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarMapTheme
import uz.radarmap.designsystem.RadarPalette
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSpace
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RatingRing
import uz.radarmap.designsystem.SecondaryButton
import uz.radarmap.designsystem.SpeedLimitSign
import uz.radarmap.designsystem.StatusBanner
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.ArrivalClock
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CameraType
import uz.radarmap.domain.FineSchedule
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.LaneHint
import uz.radarmap.domain.MapTopQueue
import uz.radarmap.domain.NavigationFlow
import uz.radarmap.domain.ParkedCar
import uz.radarmap.domain.ReportDraft
import uz.radarmap.domain.ReportKind
import uz.radarmap.domain.ReportWords
import uz.radarmap.domain.RouteCorridor
import uz.radarmap.domain.TripRecord
import uz.radarmap.domain.VoiceLanguage
import uz.radarmap.domain.WeatherTodayFeed
import uz.radarmap.location.LocationEngine
import uz.radarmap.location.PendingDriverCheck
import uz.radarmap.location.PendingTripodVote
import uz.radarmap.location.ReportFlowState
import uz.radarmap.map.RadarMapController
import uz.radarmap.network.RouteOption
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Камера на маршруте с расстоянием от старта вдоль полилинии. */
data class RouteCameraEntry(
    val camera: Camera,
    val alongMeters: Double,
)

/** Состояние ориентации карты: свободна / север сверху / по курсу движения. */
enum class MapOrientation { FREE, FOLLOWING, HEADING }

/** Компоновка оверлея приближения к камере. */
enum class ApproachAlertLayout { FULL_SCREEN, BOTTOM_CARD, TOP_CARD }

/** Модель подсказки «Куда едем?» в свободной поездке на остановке. */
data class TripDestinationGuessUi(
    val isHome: Boolean,
    val coordinate: GeoPoint,
    val title: String,
    val minutes: Int?,
)

/** Активное предупреждение о погоде дня / на дороге с точным глифом и тоном. */
internal data class ActiveWeatherHazard(
    val kind: String,
    val title: String,
    val detail: String?,
    val icon: String,
    val isCold: Boolean,
)

private const val NEAREST_CHIP_VISIBLE_METERS = 1_200.0
private const val WEATHER_MAX_RANGE_METERS = 50_000.0
private const val HOME_WORK_HERE_METERS = 150.0
private const val OVERSPEED_FILL_RELEASE_KMH = 2.0

/**
 * Гистерезис красной заливки превышения (1:1 с iOS `3b4ae141` `TripScreenLayout.speedIsOver`):
 * - без показанного знака лимита или при устаревшем GPS заливка всегда выключена;
 * - включается при `overKmh > toleranceKmh` (или `isOverspeeding`);
 * - гаснет только при `overKmh <= toleranceKmh - 2.0` (убирает мигание на границе порога).
 */
internal fun computeOverspeedFill(
    speedKmh: Double,
    limitKmh: Int?,
    toleranceKmh: Double,
    isOverspeeding: Boolean,
    isGpsStale: Boolean,
    wasOver: Boolean,
): Boolean {
    if (isGpsStale || limitKmh == null || limitKmh <= 0) return false
    val overKmh = speedKmh - limitKmh.toDouble()
    if (isOverspeeding || overKmh > toleranceKmh) return true
    return wasOver && overKmh > toleranceKmh - OVERSPEED_FILL_RELEASE_KMH
}

// ==================== Общая капсула поверх карты (edgeOverMap, НОЛЬ тени) ====================

@Composable
internal fun MapChipSurface(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = RadarSpace.inset, vertical = RadarSpace.gap),
    content: @Composable () -> Unit,
) {
    val colors = LocalRadarColors.current
    val shape = RoundedCornerShape(50)
    val baseMod = modifier.defaultMinSize(minHeight = RadarRadius.controlSize)
    if (onClick != null) {
        val haptic = LocalHapticFeedback.current
        Surface(
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
            modifier = baseMod,
            shape = shape,
            color = colors.surface,
            border = BorderStroke(1.dp, colors.edgeOverMap),
        ) {
            Box(modifier = Modifier.padding(contentPadding), contentAlignment = Alignment.CenterStart) {
                content()
            }
        }
    } else {
        Surface(
            modifier = baseMod,
            shape = shape,
            color = colors.surface,
            border = BorderStroke(1.dp, colors.edgeOverMap),
        ) {
            Box(modifier = Modifier.padding(contentPadding), contentAlignment = Alignment.CenterStart) {
                content()
            }
        }
    }
}

// ==================== 1. Stage 1: Чип ближайшей камеры (IdleCameraChipLeaf) ====================

/**
 * Верхний чип ближайшей камеры в покое и выборе маршрута (Stage 1, §4.1):
 * - Капсула `MapChip` с кромкой `edgeOverMap` и нулевой тенью.
 * - Монета камеры + дистанция (`130 м`).
 * - Если камера знакомая (тихая) или звук выключен — перечёркнутый динамик + «без голоса» (НЕ зелёная галочка!).
 */
@Composable
fun IdleCameraChipLeaf(
    locationEngine: LocationEngine,
    hasLocationPermission: Boolean,
    isUz: Boolean,
    onTapCamera: (Camera) -> Unit,
    modifier: Modifier = Modifier,
    liveLookRevision: Int = 0,
    familiarCameraIds: Set<Int> = emptySet(),
    isMuted: Boolean = false,
    showNextCameraInPanel: Boolean = true,
) {
    val colors = LocalRadarColors.current
    val alert by locationEngine.alertState.collectAsStateWithLifecycle()
    val hasFix by remember(locationEngine) {
        locationEngine.telemetry.map { it.coordinate != null }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = locationEngine.telemetry.value.coordinate != null)
    if (!showNextCameraInPanel && !alert.isApproaching && hasLocationPermission && hasFix) return
    val lang = if (isUz) "uz" else "ru"

    val cam = alert.displayCamera
    val dist = alert.distanceMeters
    val visibleCam = cam?.takeIf { dist.isFinite() && dist <= NEAREST_CHIP_VISIBLE_METERS }

    MapChipSurface(
        modifier = modifier,
        onClick = visibleCam?.let { target -> { onTapCamera(target) } },
        contentPadding = PaddingValues(
            start = if (visibleCam != null) RadarSpace.gap else RadarSpace.inset,
            end = RadarSpace.inset,
            top = RadarSpace.tight,
            bottom = RadarSpace.tight,
        ),
    ) {
        when {
            visibleCam != null -> {
                val silentBadge = isMuted || visibleCam.id in familiarCameraIds
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                ) {
                    CameraCoinIcon(
                        type = visibleCam.kind,
                        size = 28.dp,
                        alert = alert.isApproaching,
                        dashedRim = visibleCam.isUnconfirmedLiveMark,
                        active = liveLookRevision >= 0 && visibleCam.isActiveLiveMark(),
                    )
                    Text(
                        text = RadarFormatting.distance(dist, lang),
                        style = RadarTypography.bodyBoldNumeral,
                        color = if (alert.isApproaching) colors.danger else colors.textPrimary,
                        maxLines = 1,
                    )
                    if (silentBadge) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                        ) {
                            RadarUiIcon(
                                name = "speakerOff",
                                tint = colors.textSecondary,
                                size = 14.dp,
                            )
                            Text(
                                text = if (isUz) "ovozsiz" else "без голоса",
                                style = RadarTypography.caption,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            !hasLocationPermission -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                ) {
                    RadarUiIcon(name = "location", tint = colors.textSecondary, size = 16.dp)
                    Text(
                        text = if (isUz) "Joylashuv oʻchiq" else "Нет геолокации",
                        style = RadarTypography.bodyMedium,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            !hasFix -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                ) {
                    RadarUiIcon(name = "location", tint = colors.textSecondary, size = 16.dp)
                    Text(
                        text = if (isUz) "GPS izlanmoqda…" else "Ищем GPS…",
                        style = RadarTypography.bodyMedium,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            else -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                ) {
                    RadarUiIcon(name = "shieldCheck", tint = colors.textSecondary, size = 16.dp)
                    Text(
                        text = if (isUz) "Yaqinda kameralar yoʻq" else "Камер рядом нет",
                        style = RadarTypography.bodyMedium,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

// ==================== 2. Stage 1: Единая поверхность погоды (Карточка ИЛИ Компактный чип 6°) ====================

/**
 * Карточка погодного предупреждения в покое (Stage 1, §4.1):
 * - Показывается ТОЛЬКО при активной опасности и пока не нажата кнопка «Понятно».
 * - Точный глиф и цвет по `hazard.kind` (НИКОГДА захардкоженный `"ice"` для ветра!).
 * - БЕЗ пустой строки, если `detail` отсутствует.
 * - Пока карточка видна, компактный чип `WeatherTodayChip` СКРЫТ (никогда не оба одновременно).
 */
@Composable
internal fun WeatherTodayCard(
    hazard: ActiveWeatherHazard,
    isUz: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val tint = if (hazard.isCold) colors.weatherCold else colors.warning
    val tileFill = tint.copy(alpha = if (colors.isDaylight) 0.14f else 0.22f)

    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.cornerPanel,
        borderColor = colors.edgeOverMap,
        contentPadding = PaddingValues(RadarSpace.inset),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(RadarRadius.cornerSmall))
                    .background(tileFill),
                contentAlignment = Alignment.Center,
            ) {
                RadarUiIcon(name = hazard.icon, tint = tint, size = 20.dp)
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
            ) {
                Text(
                    text = hazard.title,
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!hazard.detail.isNullOrBlank()) {
                    Text(
                        text = hazard.detail,
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .defaultMinSize(minHeight = RadarRadius.controlSize)
                    .clip(RoundedCornerShape(RadarRadius.cornerSmall))
                    .clickable(role = Role.Button, onClick = onDismiss)
                    .padding(horizontal = RadarSpace.gap),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (isUz) "Tushunarli" else "Понятно",
                    style = RadarTypography.bodyMedium,
                    color = colors.accent,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Компактный чип температуры `6°` в верхней строке (Stage 1, §4.1):
 * СКРЫТ, пока видна карточка `WeatherTodayCard` (`cardShown == true`).
 */
@Composable
fun WeatherTodayChip(
    weatherToday: WeatherTodayFeed?,
    userPosition: GeoPoint?,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    cardShown: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    if (!enabled || cardShown) return
    val point = remember(weatherToday, userPosition) {
        val pts = weatherToday?.points ?: return@remember null
        val near = userPosition ?: AppConfig.MAP_FALLBACK_CENTER
        pts.minByOrNull { GeoMath.fastDistance(near, GeoPoint(it.lat, it.lon)) }
            ?.takeIf { GeoMath.fastDistance(near, GeoPoint(it.lat, it.lon)) <= WEATHER_MAX_RANGE_METERS }
    } ?: return
    val current = point.now ?: return
    val colors = LocalRadarColors.current
    val (glyph, isCold) = remember(current.code) { wmoWeatherGlyphAndCold(current.code) }
    val tint = if (isCold) colors.weatherCold else colors.textSecondary

    MapChipSurface(
        modifier = modifier,
        onClick = onClick,
        contentPadding = PaddingValues(
            start = RadarSpace.gap,
            end = RadarSpace.inset,
            top = RadarSpace.tight,
            bottom = RadarSpace.tight,
        ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(RadarRadius.cornerSmall))
                    .background(colors.quietFill),
                contentAlignment = Alignment.Center,
            ) {
                RadarUiIcon(name = glyph, tint = tint, size = 16.dp)
            }
            Text(
                text = "${current.t.roundToInt()}°",
                style = RadarTypography.bodyBoldNumeral,
                color = colors.textPrimary,
                maxLines = 1,
            )
        }
    }
}

private fun wmoWeatherGlyphAndCold(code: Int): Pair<String, Boolean> = when (code) {
    0, 1 -> "heat" to false
    2, 3 -> "cloud" to false
    45, 48 -> "fog" to false
    51, 53, 55, 61, 63, 65, 80, 81, 82 -> "rain" to false
    56, 57, 66, 67 -> "ice" to true
    71, 73, 75, 77, 85, 86 -> "snow" to true
    95, 96, 99 -> "thunder" to false
    else -> "cloud" to false
}

// ==================== 3. Stage 2: Единая объединённая верхняя карточка поездки (TripTopCardLeaf) ====================

/**
 * ОДНА верхняя карточка активной поездки (Stage 2, `docs/design_language.md`, §4.2):
 * - При ведении (`isGuiding`): сверху синий блок `accentFill` (стрелка, `38sp Bold` дистанция,
 *   `19sp SemiBold` инструкция макс. 2 строки без ужатия, встроенные полосы `LaneRowView`).
 * - Сразу под ним внутри ТОЙ ЖЕ карточки `cornerPanel = 20.dp` (или автономно в свободной поездке):
 *   нейтральная строка: слева скорость `46sp Bold` + `15sp SemiBold` «км/ч» + `SpeedLimitSign`
 *   (при превышении заливается сплошным `dangerFill` с белыми цифрами!), разделитель `1dp`,
 *   справа монетка камеры + `30sp Bold` дистанция (`302 м`).
 * - НОЛЬ скрытых жестов по скорости (QuickToggles открываются строго из Trip «…»!).
 */
@Composable
internal fun TripTopCardLeaf(
    locationEngine: LocationEngine,
    isGuiding: Boolean,
    speedLimitsEnabled: Boolean,
    isUz: Boolean,
    onTapCamera: (Camera) -> Unit,
    modifier: Modifier = Modifier,
    liveLookRevision: Int = 0,
    familiarCameraIds: Set<Int> = emptySet(),
    isMuted: Boolean = false,
    showNextCameraInPanel: Boolean = true,
    alertCardShown: Boolean = false,
    overspeedToleranceKmh: Int = FineSchedule.TOLERANCE_KMH.toInt(),
) {
    val colors = LocalRadarColors.current
    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.cornerPanel,
        borderColor = colors.edgeOverMap,
        contentPadding = PaddingValues(0.dp),
    ) {
        if (isGuiding) {
            TripManeuverSectionLeaf(
                locationEngine = locationEngine,
                isUz = isUz,
            )
        }
        TripSpeedAndCameraRowLeaf(
            locationEngine = locationEngine,
            speedLimitsEnabled = speedLimitsEnabled,
            overspeedToleranceKmh = overspeedToleranceKmh,
            isUz = isUz,
            liveLookRevision = liveLookRevision,
            familiarCameraIds = familiarCameraIds,
            isMuted = isMuted,
            showNextCameraInPanel = showNextCameraInPanel,
            alertCardShown = alertCardShown,
            onTapCamera = onTapCamera,
        )
    }
}

@Composable
private fun TripManeuverSectionLeaf(
    locationEngine: LocationEngine,
    isUz: Boolean,
) {
    val colors = LocalRadarColors.current
    val route by locationEngine.routeState.collectAsStateWithLifecycle()
    val lang = if (isUz) "uz" else "ru"
    val step = route.nextManeuver

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.accentFill)
            .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
        verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
    ) {
        if (route.isRerouting) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
            ) {
                RadarUiIcon(name = "routeArrow", tint = colors.onAccentFill, size = 24.dp)
                Text(
                    text = if (isUz) "Yoʻnalish qayta hisoblanmoqda…" else "Перестраиваю маршрут…",
                    style = RadarTypography.headline,
                    color = colors.onAccentFill,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else if (step != null) {
            val distText = if (route.distanceToManeuverMeters.isFinite()) {
                RadarFormatting.distance(route.distanceToManeuverMeters, lang)
            } else {
                ""
            }
            val titleText = step.streetName.takeIf { it.isNotBlank() }
                ?: maneuverTitle(step.maneuverKind, step.roundaboutExit, isUz)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
            ) {
                ManeuverArrowIcon(
                    kind = step.maneuverKind,
                    roundaboutExit = step.roundaboutExit,
                    tint = colors.onAccentFill,
                    size = 44.dp,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                ) {
                    if (distText.isNotEmpty()) {
                        Text(
                            text = distText,
                            style = RadarTypography.speedHud,
                            color = colors.onAccentFill,
                            maxLines = 1,
                        )
                    }
                    Text(
                        text = titleText,
                        style = RadarTypography.headline,
                        color = colors.onAccentFill,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (route.laneHint.isNotEmpty()) {
                LaneRowView(
                    lanes = route.laneHint,
                    onBlueBackground = true,
                )
            }
        }
    }
}

@Composable
private fun TripSpeedAndCameraRowLeaf(
    locationEngine: LocationEngine,
    speedLimitsEnabled: Boolean,
    overspeedToleranceKmh: Int,
    isUz: Boolean,
    liveLookRevision: Int,
    familiarCameraIds: Set<Int>,
    isMuted: Boolean,
    showNextCameraInPanel: Boolean,
    alertCardShown: Boolean,
    onTapCamera: (Camera) -> Unit,
) {
    val colors = LocalRadarColors.current
    val fontScale = LocalDensity.current.fontScale
    val tel by locationEngine.telemetry.collectAsStateWithLifecycle()
    val alert by locationEngine.alertState.collectAsStateWithLifecycle()
    val lang = if (isUz) "uz" else "ru"

    val speedInt = tel.speedKmh.roundToInt().coerceAtLeast(0)
    val effectiveLimit = if (speedLimitsEnabled && !tel.isGpsStale) {
        tel.currentLimitKmh?.takeIf { it > 0 }
    } else {
        null
    }
    var wasOver by remember { mutableStateOf(false) }
    val isOver = computeOverspeedFill(
        speedKmh = tel.speedKmh,
        limitKmh = effectiveLimit,
        toleranceKmh = overspeedToleranceKmh.toDouble(),
        isOverspeeding = tel.isOverspeeding,
        isGpsStale = tel.isGpsStale,
        wasOver = wasOver,
    )
    LaunchedEffect(isOver) {
        wasOver = isOver
    }

    val speedBg = if (isOver) colors.dangerFill else Color.Transparent
    val speedFg = if (isOver) Color.White else colors.textPrimary
    val unitFg = if (isOver) Color.White.copy(alpha = 0.85f) else colors.textSecondary

    val cam = alert.displayCamera
    val dist = alert.distanceMeters
    val visibleCam = cam?.takeIf { dist.isFinite() && dist <= NEAREST_CHIP_VISIBLE_METERS }
    // Когда на экране крупная карточка приближения к камере — дистанцию сверху не дублируем (iOS 3b4ae141)
    val showCameraPanel = !alertCardShown && (showNextCameraInPanel || alert.isApproaching)

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val stackVertically = showCameraPanel &&
            effectiveLimit != null &&
            (maxWidth < 360.dp || fontScale > 1.15f)

        if (stackVertically) {
            Column(modifier = Modifier.fillMaxWidth()) {
                TripSpeedBlockCell(
                    speedInt = speedInt,
                    limit = effectiveLimit,
                    limitAssumed = tel.limitAssumed,
                    speedBg = speedBg,
                    speedFg = speedFg,
                    unitFg = unitFg,
                    isUz = isUz,
                    modifier = Modifier.fillMaxWidth(),
                )
                HorizontalDivider(thickness = 1.dp, color = colors.stroke)
                TripCameraBlockCell(
                    visibleCam = visibleCam,
                    dist = dist,
                    isApproaching = alert.isApproaching,
                    isMuted = isMuted,
                    familiarCameraIds = familiarCameraIds,
                    liveLookRevision = liveLookRevision,
                    lang = lang,
                    isUz = isUz,
                    horizontalPadding = RadarSpace.edge,
                    onTapCamera = onTapCamera,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TripSpeedBlockCell(
                    speedInt = speedInt,
                    limit = effectiveLimit,
                    limitAssumed = tel.limitAssumed,
                    speedBg = speedBg,
                    speedFg = speedFg,
                    unitFg = unitFg,
                    isUz = isUz,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )

                if (showCameraPanel) {
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(colors.stroke),
                    )
                    TripCameraBlockCell(
                        visibleCam = visibleCam,
                        dist = dist,
                        isApproaching = alert.isApproaching,
                        isMuted = isMuted,
                        familiarCameraIds = familiarCameraIds,
                        liveLookRevision = liveLookRevision,
                        lang = lang,
                        isUz = isUz,
                        horizontalPadding = RadarSpace.inset,
                        onTapCamera = onTapCamera,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                }
            }
        }
    }
}

@Composable
private fun TripSpeedBlockCell(
    speedInt: Int,
    limit: Int?,
    limitAssumed: Boolean,
    speedBg: Color,
    speedFg: Color,
    unitFg: Color,
    isUz: Boolean,
    modifier: Modifier = Modifier,
) {
    // Скорость 46sp Bold + «км/ч» 15sp SemiBold + SpeedLimitSign (БЕЗ клика!)
    Row(
        modifier = modifier
            .background(speedBg)
            .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
    ) {
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
            modifier = Modifier.weight(1f),
        ) {
            Text(
                text = speedInt.toString(),
                style = RadarTypography.alertHero,
                color = speedFg,
                maxLines = 1,
                softWrap = false,
            )
            Text(
                text = if (isUz) "km/s" else "км/ч",
                style = RadarTypography.bodyMedium,
                color = unitFg,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(bottom = RadarSpace.gap),
            )
        }
        if (limit != null && limit > 0) {
            SpeedLimitSign(
                limitKmh = limit,
                size = 40.dp,
                isAssumed = limitAssumed,
            )
        }
    }
}

@Composable
private fun TripCameraBlockCell(
    visibleCam: Camera?,
    dist: Double,
    isApproaching: Boolean,
    isMuted: Boolean,
    familiarCameraIds: Set<Int>,
    liveLookRevision: Int,
    lang: String,
    isUz: Boolean,
    horizontalPadding: Dp,
    onTapCamera: (Camera) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val camModifier = modifier
        .then(
            if (visibleCam != null) {
                Modifier.clickable(role = Role.Button) { onTapCamera(visibleCam) }
            } else {
                Modifier
            },
        )
        .padding(horizontal = horizontalPadding, vertical = RadarSpace.inset)

    Row(
        modifier = camModifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
    ) {
        if (visibleCam != null) {
            val silentBadge = isMuted || visibleCam.id in familiarCameraIds
            CameraCoinIcon(
                type = visibleCam.kind,
                size = 30.dp,
                alert = isApproaching,
                dashedRim = visibleCam.isUnconfirmedLiveMark,
                active = liveLookRevision >= 0 && visibleCam.isActiveLiveMark(),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
            ) {
                Text(
                    text = RadarFormatting.distance(dist, lang),
                    style = RadarTypography.metric,
                    color = if (isApproaching) colors.danger else colors.textPrimary,
                    maxLines = 1,
                    softWrap = false,
                )
                if (silentBadge) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                    ) {
                        RadarUiIcon(name = "speakerOff", tint = colors.textSecondary, size = 12.dp)
                        Text(
                            text = if (isUz) "ovozsiz" else "без голоса",
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else {
                    Text(
                        text = cameraGenitiveCaption(visibleCam.kind, isUz),
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        } else {
            RadarUiIcon(name = "shieldCheck", tint = colors.textSecondary, size = 20.dp)
            Text(
                text = if (isUz) "Oldinda tinch" else "Камер нет",
                style = RadarTypography.bodyMedium,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Ряд полос движения внутри синей секции манёвра. */
@Composable
fun LaneRowView(
    lanes: List<LaneHint>,
    onBlueBackground: Boolean = true,
    modifier: Modifier = Modifier,
) {
    if (lanes.isEmpty()) return
    val colors = LocalRadarColors.current
    val bg = if (onBlueBackground) Color.White.copy(alpha = 0.16f) else colors.quietFill
    val active = if (onBlueBackground) colors.onAccentFill else colors.textPrimary
    val inactive = if (onBlueBackground) colors.onAccentFill.copy(alpha = 0.35f) else colors.textTertiary

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(RadarRadius.cornerSmall))
            .background(bg)
            .padding(horizontal = RadarSpace.gap, vertical = RadarSpace.tight),
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (lane in lanes.take(6)) {
            LaneArrowCanvas(
                arrows = lane.arrows,
                isValid = lane.isValid,
                activeColor = active,
                inactiveColor = inactive,
                size = 24.dp,
            )
        }
    }
}

// ==================== 4. Stage 2: Единая строка объявлений под верхней карточкой (TripAnnouncementRowLeaf) ====================

internal enum class TripAnnouncementSlot {
    DRIVER_CHECK,
    ZERO_VOLUME_HINT,
    CRITICAL_SYSTEM_BANNER,
    PASSENGER,
    FAMILY,
    TRIPOD_VOTE,
    JAM_AHEAD,
    DESTINATION_GUESS,
    SYSTEM_BANNER,
}

/**
 * Выбор единственного слота объявления под верхней карточкой поездки (1:1 с iOS `51dc1fb1`):
 * подтверждение автостарта -> нулевая громкость -> критический системный баннер (UPDATE/ACCESS/CAMERAS_FAILED) ->
 * пассажир -> семья -> подтверждение треноги после проезда ->
 * пробка впереди -> «Куда едем?» -> прочие системные статусы (OFFLINE/SERVER_DOWN/OVERHEATED/SAVING_BATTERY).
 */
internal fun resolveTripAnnouncementSlot(
    hasDriverCheck: Boolean,
    showZeroVolumeHint: Boolean,
    systemBannerItem: MapTopQueue.Item?,
    isPassengerMode: Boolean,
    isFamilyWatching: Boolean,
    hasTripodVote: Boolean = false,
    hasJamAhead: Boolean,
    hasDestinationGuess: Boolean,
): TripAnnouncementSlot? {
    val isCritical = systemBannerItem == MapTopQueue.Item.UPDATE ||
        systemBannerItem == MapTopQueue.Item.ACCESS ||
        systemBannerItem == MapTopQueue.Item.CAMERAS_FAILED
    return when {
        hasDriverCheck -> TripAnnouncementSlot.DRIVER_CHECK
        showZeroVolumeHint -> TripAnnouncementSlot.ZERO_VOLUME_HINT
        isCritical -> TripAnnouncementSlot.CRITICAL_SYSTEM_BANNER
        isPassengerMode -> TripAnnouncementSlot.PASSENGER
        isFamilyWatching -> TripAnnouncementSlot.FAMILY
        hasTripodVote -> TripAnnouncementSlot.TRIPOD_VOTE
        hasJamAhead -> TripAnnouncementSlot.JAM_AHEAD
        hasDestinationGuess -> TripAnnouncementSlot.DESTINATION_GUESS
        systemBannerItem != null -> TripAnnouncementSlot.SYSTEM_BANNER
        else -> null
    }
}

/**
 * ОДНА строка объявлений под `TripTopCardLeaf` (Stage 2, `docs/design_language.md`, §4.2; 1:1 с iOS `51dc1fb1`):
 * единая очередь с приоритетом (НИКОГДА две стопки!):
 * 1. Подтверждение автостарта (`driverCheck`) / Нулевая громкость (`showZeroVolumeHint`)
 * 2. Критический системный статус (`UPDATE`, `ACCESS`, `CAMERAS_FAILED`)
 * 3. Режим пассажира («Вы пассажир» + «Я за рулём»)
 * 4. Трансляция близким («Близкие видят прибытие» + «Пауза»)
 * 5. Подтверждение треноги / мобильного радара после проезда (`pendingTripodVote`)
 * 6. Пробка впереди (`alertState.jamAhead`) — ВЫШЕ «Нет сети»!
 * 7. Стояночная подсказка «Куда едем?» (`destinationGuess`) — ВЫШЕ «Нет сети» (поиск работает офлайн)!
 * 8. Прочие системные статусы (`OFFLINE`, `SERVER_DOWN`, `OVERHEATED`, `SAVING_BATTERY`)
 */
@Composable
internal fun TripAnnouncementRowLeaf(
    locationEngine: LocationEngine,
    systemBannerItem: MapTopQueue.Item?,
    isPassengerMode: Boolean,
    destinationGuess: TripDestinationGuessUi?,
    isFamilyWatching: Boolean,
    isUz: Boolean,
    onOpenAppSettings: () -> Unit,
    onDismissSystemBanner: (MapTopQueue.Item) -> Unit,
    onConfirmDriver: () -> Unit,
    onAcceptDestinationGuess: (TripDestinationGuessUi) -> Unit,
    onDismissDestinationGuess: () -> Unit,
    onPauseFamily: () -> Unit,
    modifier: Modifier = Modifier,
    showZeroVolumeHint: Boolean = false,
    onDismissZeroVolumeHint: () -> Unit = {},
) {
    val colors = LocalRadarColors.current
    val lang = if (isUz) "uz" else "ru"
    val jamAhead by remember(locationEngine) {
        locationEngine.alertState.map { it.jamAhead }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = locationEngine.alertState.value.jamAhead)
    val driverCheck by locationEngine.pendingDriverCheck.collectAsStateWithLifecycle()
    val pendingTripodVote by locationEngine.pendingTripodVote.collectAsStateWithLifecycle()

    val slot = resolveTripAnnouncementSlot(
        hasDriverCheck = driverCheck != null,
        showZeroVolumeHint = showZeroVolumeHint,
        systemBannerItem = systemBannerItem,
        isPassengerMode = isPassengerMode,
        isFamilyWatching = isFamilyWatching,
        hasTripodVote = pendingTripodVote != null,
        hasJamAhead = jamAhead != null,
        hasDestinationGuess = destinationGuess != null,
    )

    when (slot) {
        TripAnnouncementSlot.DRIVER_CHECK -> {
            val prompt = driverCheck ?: return
            DriverCheckPromptCard(
                prompt = prompt,
                isUz = isUz,
                onConfirmDriver = { locationEngine.confirmDriverFromPrompt() },
                onConfirmPassenger = { locationEngine.confirmPassengerFromPrompt() },
                modifier = modifier,
            )
        }

        TripAnnouncementSlot.ZERO_VOLUME_HINT -> {
            ZeroVolumeHintBanner(
                isUz = isUz,
                onDismiss = onDismissZeroVolumeHint,
                modifier = modifier,
            )
        }

        TripAnnouncementSlot.CRITICAL_SYSTEM_BANNER,
        TripAnnouncementSlot.SYSTEM_BANNER,
        -> {
            val item = systemBannerItem ?: return
            SystemStatusBannerCard(
                item = item,
                isUz = isUz,
                onOpenAppSettings = onOpenAppSettings,
                onDismiss = { onDismissSystemBanner(item) },
                modifier = modifier,
            )
        }

        TripAnnouncementSlot.PASSENGER -> {
            AnnouncementBarSurface(modifier = modifier) {
                RadarUiIcon(name = "seatbelt", tint = colors.textSecondary, size = 18.dp)
                Text(
                    text = if (isUz) "Yoʻlovchi rejimi · ogohlantirishlar oʻchiq" else "Вы пассажир · без оповещений",
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .defaultMinSize(minHeight = RadarRadius.controlSize)
                        .clip(RoundedCornerShape(RadarRadius.cornerSmall))
                        .clickable(role = Role.Button, onClick = onConfirmDriver)
                        .padding(horizontal = RadarSpace.gap),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (isUz) "Ruldaman" else "Я за рулём",
                        style = RadarTypography.bodyMedium,
                        color = colors.accent,
                        maxLines = 1,
                    )
                }
            }
        }

        TripAnnouncementSlot.FAMILY -> {
            AnnouncementBarSurface(modifier = modifier) {
                RadarUiIcon(name = "locationFill", tint = colors.accent, size = 16.dp)
                Text(
                    text = if (isUz) "Yaqinlar yetib borishni koʻrmoqda" else "Близкие видят прибытие",
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .defaultMinSize(minHeight = RadarRadius.controlSize)
                        .clip(RoundedCornerShape(RadarRadius.cornerSmall))
                        .clickable(role = Role.Button, onClick = onPauseFamily)
                        .padding(horizontal = RadarSpace.gap),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (isUz) "Pauza" else "Пауза",
                        style = RadarTypography.bodyMedium,
                        color = colors.accent,
                        maxLines = 1,
                    )
                }
            }
        }

        TripAnnouncementSlot.TRIPOD_VOTE -> {
            val vote = pendingTripodVote ?: return
            TripodVoteCard(
                vote = vote,
                isUz = isUz,
                onVote = { id, stillThere -> locationEngine.submitTripodVote(id, stillThere) },
                onDismiss = { locationEngine.dismissTripodVote() },
                modifier = modifier,
            )
        }

        TripAnnouncementSlot.JAM_AHEAD -> {
            val jam = jamAhead ?: return
            val starts = RadarFormatting.distance(jam.startsIn, lang)
            val delayMin = (jam.delay / 60.0).roundToInt().coerceAtLeast(1)
            val text = if (isUz) {
                "Oldinda tirbandlik $starts dan · +$delayMin daq"
            } else {
                "Пробка через $starts · +$delayMin мин"
            }
            AnnouncementBarSurface(modifier = modifier) {
                RadarUiIcon(name = "warningTriangle", tint = colors.warning, size = 18.dp)
                Text(
                    text = text,
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        TripAnnouncementSlot.DESTINATION_GUESS -> {
            val guess = destinationGuess ?: return
            val label = if (guess.minutes != null) {
                if (isUz) "${guess.title} · ${guess.minutes} daq" else "${guess.title} · ${guess.minutes} мин"
            } else {
                guess.title
            }
            AnnouncementBarSurface(modifier = modifier) {
                IconTile(
                    icon = if (guess.isHome) "home" else "work",
                    tone = if (guess.isHome) IconTone.BLUE else IconTone.AMBER,
                    size = 30.dp,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isUz) "Qayerga boramiz?" else "Куда едем?",
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                        maxLines = 1,
                    )
                    Text(
                        text = label,
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                PillButton(
                    text = if (isUz) "Ketdik" else "Поехали",
                    style = PillButtonStyle.ACCENT,
                    onClick = { onAcceptDestinationGuess(guess) },
                )
                CloseButton(onClick = onDismissDestinationGuess)
            }
        }

        null -> Unit
    }
}

@Composable
private fun AnnouncementBarSurface(
    modifier: Modifier = Modifier,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    val colors = LocalRadarColors.current
    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.cornerPanel,
        borderColor = colors.edgeOverMap,
        contentPadding = PaddingValues(horizontal = RadarSpace.inset, vertical = RadarSpace.gap),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 36.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
            content = content,
        )
    }
}

@Composable
internal fun ZeroVolumeHintBanner(
    isUz: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    StatusBanner(
        text = if (isUz) "Telefon ovozi oʻchiq" else "Громкость телефона на нуле",
        icon = "speakerOff",
        accentColor = colors.warning,
        onDismiss = onDismiss,
        modifier = modifier,
    )
}

@Composable
internal fun SystemStatusBannerCard(
    item: MapTopQueue.Item,
    isUz: Boolean,
    onOpenAppSettings: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    when (item) {
        MapTopQueue.Item.ACCESS -> StatusBanner(
            text = if (isUz) "Joylashuv ruxsatisiz kameralar ishlamaydi" else "Без геолокации камеры не работают",
            icon = "location",
            accentColor = colors.danger,
            actionLabel = if (isUz) "Sozlamalar" else "Настройки",
            onAction = onOpenAppSettings,
            modifier = modifier,
        )
        MapTopQueue.Item.CAMERAS_FAILED -> StatusBanner(
            text = if (isUz) "Kameralar bazasi yuklanmadi" else "База камер не загрузилась",
            icon = "warningTriangle",
            accentColor = colors.danger,
            modifier = modifier,
        )
        MapTopQueue.Item.OFFLINE -> StatusBanner(
            text = if (isUz) "Internet yoʻq · oflayn rejim" else "Нет сети · работаем офлайн",
            icon = "infoCircle",
            accentColor = colors.textSecondary,
            onDismiss = onDismiss,
            modifier = modifier,
        )
        MapTopQueue.Item.SERVER_DOWN -> StatusBanner(
            text = if (isUz) "Xarita serveri vaqtincha mavjud emas" else "Сервер карты временно недоступен",
            icon = "warningTriangle",
            accentColor = colors.warning,
            onDismiss = onDismiss,
            modifier = modifier,
        )
        MapTopQueue.Item.OVERHEATED -> StatusBanner(
            text = if (isUz) "Telefon qizidi · xarita soddalashtirildi" else "Телефон нагрелся · карта упрощена",
            icon = "warningTriangle",
            accentColor = colors.warning,
            onDismiss = onDismiss,
            modifier = modifier,
        )
        MapTopQueue.Item.SAVING_BATTERY -> StatusBanner(
            text = if (isUz) "Quvvat tejalmoqda · ovozli xabarlar ishlaydi" else "Экономия заряда · голос о камерах работает",
            icon = "infoCircle",
            accentColor = colors.warning,
            onDismiss = onDismiss,
            modifier = modifier,
        )
        else -> Unit
    }
}

// ==================== 5. Phase 2: Единая карточка отметки водителя (ReportFlowCard + RoadPromptHostLeaf) ====================

/**
 * Единая карточка черновика отметки (Phase 2, `ReportFlowState`):
 * - `isChoosing`: выбор «Тренога / ДПС / ДТП / Другое» + закрыть `X` (+ «Другое» -> «Радар / Перекрыто / Ремонт / Назад»).
 * - `isInFlight || awaitingFix`: отправка / ожидание GPS.
 * - `canUndo`: баннер «Отмечено» + живой таймер + «Отменить».
 * - `notice != null`: причины отказа сервера 429 (`too_soon`, `too_many_active`, `daily_cap`, `ip_cap`) + закрыть.
 */
@Composable
internal fun ReportFlowCard(
    state: ReportFlowState,
    isUz: Boolean,
    onChooseKind: (ReportKind) -> Unit,
    onHoldChoice: () -> Unit,
    onCancelChoice: () -> Unit,
    onUndo: () -> Unit,
    onClearNotice: () -> Unit,
    modifier: Modifier = Modifier,
    darkSurface: Boolean = false,
) {
    val colors = LocalRadarColors.current
    val voiceLang = if (isUz) VoiceLanguage.UZ else VoiceLanguage.RU
    var otherExpanded by remember(state.serial) { mutableStateOf(false) }

    val cardBg = if (darkSurface) RadarPalette.Dark.surface else colors.surface
    val cardBorder = if (darkSurface) RadarPalette.Dark.edgeOverMap else colors.edgeOverMap

    val choosing = state.choosing
    val sent = state.sent
    val notice = state.notice

    when {
        choosing != null -> {
            var remainingSec by remember(state.serial, choosing.deadlineSec, state.isPaused) {
                mutableDoubleStateOf((choosing.deadlineSec - System.currentTimeMillis() / 1000.0).coerceAtLeast(0.0))
            }
            LaunchedEffect(state.serial, choosing.deadlineSec, state.isPaused) {
                if (state.isPaused) return@LaunchedEffect
                while (true) {
                    val left = (choosing.deadlineSec - System.currentTimeMillis() / 1000.0).coerceAtLeast(0.0)
                    remainingSec = left
                    if (left <= 0.0) break
                    delay(200L)
                }
            }

            MapSurface(
                modifier = modifier.fillMaxWidth(),
                cornerRadius = RadarRadius.cornerPanel,
                containerColor = cardBg,
                borderColor = cardBorder,
                contentPadding = PaddingValues(RadarSpace.inset),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = ReportWords.choosePrompt(voiceLang),
                                style = RadarTypography.headline,
                                color = colors.textPrimary,
                                maxLines = 1,
                            )
                            val hintText = when {
                                otherExpanded || choosing.silence == ReportDraft.Silence.NOTHING ->
                                    if (isUz) "Tugmani bosing" else "Выберите на экране"
                                else -> {
                                    val secs = ceil(remainingSec).toInt().coerceAtLeast(1)
                                    if (isUz) "Uch oyoq $secs s dan keyin" else "Тренога через $secs с"
                                }
                            }
                            Text(
                                text = hintText,
                                style = RadarTypography.caption,
                                color = colors.textSecondary,
                                maxLines = 1,
                            )
                        }
                        CloseButton(onClick = onCancelChoice)
                    }

                    if (!otherExpanded) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                        ) {
                            ReportKindTile(
                                label = ReportWords.title(ReportKind.TRIPOD, voiceLang),
                                cameraType = CameraType.Tripod,
                                emphasized = choosing.silence == ReportDraft.Silence.TRIPOD,
                                onClick = { onChooseKind(ReportKind.TRIPOD) },
                                modifier = Modifier.weight(1f),
                            )
                            ReportKindTile(
                                label = if (isUz) "YPX" else "ДПС",
                                cameraType = CameraType.DpsPost,
                                emphasized = false,
                                onClick = { onChooseKind(ReportKind.POST) },
                                modifier = Modifier.weight(1f),
                            )
                            ReportKindTile(
                                label = ReportWords.title(ReportKind.ACCIDENT, voiceLang),
                                cameraType = CameraType.Accident,
                                emphasized = false,
                                onClick = { onChooseKind(ReportKind.ACCIDENT) },
                                modifier = Modifier.weight(1f),
                            )
                            ReportActionTile(
                                label = if (isUz) "Boshqa" else "Другое",
                                icon = "ellipsis",
                                onClick = {
                                    onHoldChoice()
                                    otherExpanded = true
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                        ) {
                            ReportKindTile(
                                label = ReportWords.title(ReportKind.RADAR, voiceLang),
                                cameraType = CameraType.MobileRadar,
                                emphasized = false,
                                onClick = { onChooseKind(ReportKind.RADAR) },
                                modifier = Modifier.weight(1f),
                            )
                            ReportActionTile(
                                label = ReportWords.title(ReportKind.CLOSURE, voiceLang),
                                icon = "warningTriangle",
                                onClick = { onChooseKind(ReportKind.CLOSURE) },
                                modifier = Modifier.weight(1f),
                            )
                            ReportActionTile(
                                label = ReportWords.title(ReportKind.ROADWORK, voiceLang),
                                icon = "warningTriangle",
                                onClick = { onChooseKind(ReportKind.ROADWORK) },
                                modifier = Modifier.weight(1f),
                            )
                            ReportActionTile(
                                label = if (isUz) "Orqaga" else "Назад",
                                icon = "chevronLeft",
                                onClick = { otherExpanded = false },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        state.isInFlight || state.awaitingFix -> {
            val sendingKind = (state.phase as? ReportDraft.Phase.Sending)?.kind ?: ReportKind.TRIPOD
            val text = if (state.awaitingFix) {
                if (isUz) "Aniq GPS kutilmoqda…" else "Ждём точный GPS…"
            } else {
                ReportWords.sending(sendingKind, voiceLang)
            }
            MapSurface(
                modifier = modifier.fillMaxWidth(),
                cornerRadius = RadarRadius.cornerPanel,
                containerColor = cardBg,
                borderColor = cardBorder,
                contentPadding = PaddingValues(RadarSpace.edge),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                ) {
                    CameraCoinIcon(type = sendingKind.cameraType, size = 32.dp)
                    Text(
                        text = text,
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        sent != null && state.canUndo -> {
            var undoLeftSec by remember(state.serial, sent.undoUntilSec, state.isPaused) {
                mutableDoubleStateOf((sent.undoUntilSec - System.currentTimeMillis() / 1000.0).coerceAtLeast(0.0))
            }
            LaunchedEffect(state.serial, sent.undoUntilSec, state.isPaused) {
                if (state.isPaused) return@LaunchedEffect
                while (true) {
                    val left = (sent.undoUntilSec - System.currentTimeMillis() / 1000.0).coerceAtLeast(0.0)
                    undoLeftSec = left
                    if (left <= 0.0) break
                    delay(250L)
                }
            }
            val secs = ceil(undoLeftSec).toInt().coerceAtLeast(1)

            MapSurface(
                modifier = modifier.fillMaxWidth(),
                cornerRadius = RadarRadius.cornerPanel,
                containerColor = cardBg,
                borderColor = cardBorder,
                contentPadding = PaddingValues(RadarSpace.inset),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                ) {
                    CameraCoinIcon(type = sent.kind.cameraType, size = 32.dp)
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                    ) {
                        Text(
                            text = ReportWords.marked(sent.kind, voiceLang),
                            style = RadarTypography.bodyMedium,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${ReportWords.sentDetail(sent, voiceLang)} · ${secs}s".replace("s", if (isUz) " s" else " с"),
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    PillButton(
                        text = if (isUz) "Bekor" else "Отменить",
                        style = PillButtonStyle.QUIET,
                        onClick = onUndo,
                    )
                }
            }
        }

        notice != null -> {
            MapSurface(
                modifier = modifier.fillMaxWidth(),
                cornerRadius = RadarRadius.cornerPanel,
                containerColor = cardBg,
                borderColor = cardBorder,
                contentPadding = PaddingValues(RadarSpace.inset),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                ) {
                    RadarUiIcon(name = "warningTriangle", tint = colors.warning, size = 20.dp)
                    Text(
                        text = notice.text,
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    CloseButton(onClick = onClearNotice)
                }
            }
        }
    }
}

@Composable
private fun ReportKindTile(
    label: String,
    cameraType: CameraType,
    emphasized: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val haptic = LocalHapticFeedback.current
    Surface(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
        modifier = modifier.defaultMinSize(minHeight = 68.dp),
        shape = RoundedCornerShape(RadarRadius.cornerInner),
        color = if (emphasized) colors.accentFill else colors.quietFill,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = RadarSpace.tight, vertical = RadarSpace.gap),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(RadarSpace.tight, Alignment.CenterVertically),
        ) {
            CameraCoinIcon(type = cameraType, size = 28.dp)
            Text(
                text = label,
                style = RadarTypography.captionSemibold,
                color = if (emphasized) colors.onAccentFill else colors.textPrimary,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ReportActionTile(
    label: String,
    icon: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val haptic = LocalHapticFeedback.current
    Surface(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
        modifier = modifier.defaultMinSize(minHeight = 68.dp),
        shape = RoundedCornerShape(RadarRadius.cornerInner),
        color = colors.quietFill,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = RadarSpace.tight, vertical = RadarSpace.gap),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(RadarSpace.tight, Alignment.CenterVertically),
        ) {
            Box(
                modifier = Modifier.size(28.dp),
                contentAlignment = Alignment.Center,
            ) {
                RadarUiIcon(name = icon, tint = colors.textPrimary, size = 18.dp)
            }
            Text(
                text = label,
                style = RadarTypography.captionSemibold,
                color = colors.textPrimary,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun ReportFlowState.isUiActive(): Boolean =
    isChoosing || isInFlight || awaitingFix || canUndo || notice != null

/** Листовой хост `ReportFlowState` для показа вне `TripLiveBarLeaf` (например, в покое или выборе маршрута). */
@Composable
internal fun RoadPromptHostLeaf(
    locationEngine: LocationEngine,
    isUz: Boolean,
    modifier: Modifier = Modifier,
) {
    val reportFlow by locationEngine.reportFlowState.collectAsStateWithLifecycle()
    if (!reportFlow.isUiActive()) return
    ReportFlowCard(
        state = reportFlow,
        isUz = isUz,
        onChooseKind = { locationEngine.chooseReportKind(it) },
        onHoldChoice = { locationEngine.holdReportChoice() },
        onCancelChoice = { locationEngine.cancelReportChoice() },
        onUndo = { locationEngine.undoLastReport() },
        onClearNotice = { locationEngine.clearReportNotice() },
        modifier = modifier,
    )
}

// ==================== 6. Phase 2: Оверлей приближения к камере (ApproachAlertOverlayLeaf) ====================

/**
 * Оверлей приближения к камере (`FULL_SCREEN`, `BOTTOM_CARD`, `TOP_CARD`):
 * - Сегменты индикатора приближения — СТРОГО прямоугольники `RoundedCornerShape(2.dp)`, НЕ капсулы!
 * - На полноэкранном окне поддерживает нажатие «Радар!» через
 *   `locationEngine.beginReport(ReportDraft.Source.PHONE_ALERT, overCamera = true)` и показывает `ReportFlowCard` прямо на окне!
 * - Ставит на паузу часы внешнего черновика отметки (`pauseReportClocks()`) при появлении полноэкранного окна
 *   и возобновляет их (`resumeReportClocks()`) при уходе.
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
    modifier: Modifier = Modifier,
    overspeedToleranceKmh: Int = FineSchedule.TOLERANCE_KMH.toInt(),
) {
    val alert by locationEngine.alertState.collectAsStateWithLifecycle()
    val tel by locationEngine.telemetry.collectAsStateWithLifecycle()
    val reportFlow by locationEngine.reportFlowState.collectAsStateWithLifecycle()

    if (layout == ApproachAlertLayout.FULL_SCREEN) {
        DisposableEffect(locationEngine) {
            if (locationEngine.reportFlowState.value.origin != ReportDraft.Source.PHONE_ALERT) {
                locationEngine.pauseReportClocks()
            }
            onDispose {
                locationEngine.resumeReportClocks()
            }
        }
    }

    val cam = alert.nearestCamera ?: alert.displayCamera ?: return
    val dist = alert.distanceMeters
    if (!dist.isFinite()) return

    val lang = if (isUz) "uz" else "ru"
    val limit = if (speedLimitsEnabled && !tel.isGpsStale) tel.currentLimitKmh?.takeIf { it > 0 } else null
    var wasOver by remember { mutableStateOf(false) }
    val isOver = computeOverspeedFill(
        speedKmh = tel.speedKmh,
        limitKmh = limit,
        toleranceKmh = overspeedToleranceKmh.toDouble(),
        isOverspeeding = tel.isOverspeeding,
        isGpsStale = tel.isGpsStale,
        wasOver = wasOver,
    )
    LaunchedEffect(isOver) {
        wasOver = isOver
    }
    val speedInt = tel.speedKmh.roundToInt().coerceAtLeast(0)
    val distText = RadarFormatting.distance(dist, lang)
    val dirText = approachDirectionText(alert.relativeBearing, isUz)
    val camTitle = RadarFormatting.cameraTypeTitle(cam.kind, lang)
    val litCount = approachLitSegments(dist, alert.effectiveRadiusMeters, count = 8)

    when (layout) {
        ApproachAlertLayout.FULL_SCREEN -> {
            RadarMapTheme(daylight = false) {
                val dark = LocalRadarColors.current
                val bgColor = if (isOver) dark.dangerFill else RadarPalette.Dark.alertSurface
                val primaryFg = Color.White
                val secondaryFg = Color.White.copy(alpha = 0.78f)

                Box(
                    modifier = modifier
                        .fillMaxSize()
                        .background(bgColor)
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
                ) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.SpaceBetween,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // Верхняя строка: звук + закрыть
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircleControl(
                                onClick = onToggleMute,
                                containerColor = Color.White.copy(alpha = 0.14f),
                                borderColor = Color.White.copy(alpha = 0.22f),
                            ) {
                                RadarUiIcon(
                                    name = if (isMuted) "speakerOff" else "speakerOn",
                                    tint = if (isMuted) dark.warning else primaryFg,
                                    size = 20.dp,
                                )
                            }
                            if (isTripActive && !reportFlow.isUiActive()) {
                                PillButton(
                                    text = if (isUz) "Radar!" else "Радар!",
                                    icon = "reportTriangle",
                                    style = PillButtonStyle.QUIET,
                                    onClick = {
                                        locationEngine.beginReport(
                                            source = ReportDraft.Source.PHONE_ALERT,
                                            overCamera = true,
                                        )
                                    },
                                )
                            }
                            CircleControl(
                                onClick = { onDismiss(cam.id) },
                                containerColor = Color.White.copy(alpha = 0.14f),
                                borderColor = Color.White.copy(alpha = 0.22f),
                            ) {
                                RadarUiIcon(name = "xmark", tint = primaryFg, size = 16.dp)
                            }
                        }

                        // Центр: монета камеры, расстояние, прямоугольная шкала приближения, скорость и лимит
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(RadarSpace.edge),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            CameraCoinIcon(
                                type = cam.kind,
                                size = 64.dp,
                                alert = true,
                                dashedRim = cam.isUnconfirmedLiveMark,
                                active = cam.isActiveLiveMark(),
                            )
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                            ) {
                                Text(
                                    text = distText,
                                    style = RadarTypography.alertMega,
                                    color = primaryFg,
                                    maxLines = 1,
                                )
                                Text(
                                    text = "$camTitle · $dirText",
                                    style = RadarTypography.headline,
                                    color = secondaryFg,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            ApproachSegmentsBar(
                                total = 8,
                                lit = litCount,
                                activeColor = if (isOver) Color.White else dark.danger,
                                inactiveColor = Color.White.copy(alpha = 0.20f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = RadarSpace.section),
                            )

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(RadarSpace.edge),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.Bottom,
                                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                                ) {
                                    Text(
                                        text = speedInt.toString(),
                                        style = RadarTypography.alertHero,
                                        color = primaryFg,
                                        maxLines = 1,
                                    )
                                    Text(
                                        text = if (isUz) "km/s" else "км/ч",
                                        style = RadarTypography.bodyMedium,
                                        color = secondaryFg,
                                        modifier = Modifier.padding(bottom = RadarSpace.gap),
                                    )
                                }
                                if (limit != null && limit > 0) {
                                    SpeedLimitSign(
                                        limitKmh = limit,
                                        size = 48.dp,
                                        isAssumed = tel.limitAssumed,
                                    )
                                }
                            }
                        }

                        // Нижний слот: карточка ReportFlow (если пользователь нажал «Радар!» прямо на тревоге) или пустой отступ
                        if (reportFlow.isUiActive()) {
                            ReportFlowCard(
                                state = reportFlow,
                                isUz = isUz,
                                darkSurface = true,
                                onChooseKind = { locationEngine.chooseReportKind(it) },
                                onHoldChoice = { locationEngine.holdReportChoice() },
                                onCancelChoice = { locationEngine.cancelReportChoice() },
                                onUndo = { locationEngine.undoLastReport() },
                                onClearNotice = { locationEngine.clearReportNotice() },
                            )
                        } else {
                            Spacer(Modifier.height(RadarSpace.section))
                        }
                    }
                }
            }
        }

        ApproachAlertLayout.BOTTOM_CARD, ApproachAlertLayout.TOP_CARD -> {
            val colors = LocalRadarColors.current
            val cardBg = if (isOver) colors.dangerFill else colors.surface
            val primaryFg = if (isOver) Color.White else colors.textPrimary
            val secondaryFg = if (isOver) Color.White.copy(alpha = 0.85f) else colors.textSecondary
            val barActive = if (isOver) Color.White else colors.danger
            val barInactive = if (isOver) Color.White.copy(alpha = 0.25f) else colors.quietFill

            MapSurface(
                modifier = modifier.fillMaxWidth(),
                cornerRadius = RadarRadius.cornerPanel,
                containerColor = cardBg,
                borderColor = colors.edgeOverMap,
                contentPadding = PaddingValues(RadarSpace.inset),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                    ) {
                        CameraCoinIcon(
                            type = cam.kind,
                            size = 40.dp,
                            alert = true,
                            dashedRim = cam.isUnconfirmedLiveMark,
                            active = cam.isActiveLiveMark(),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                        ) {
                            Text(
                                text = distText,
                                style = RadarTypography.metric,
                                color = primaryFg,
                                maxLines = 1,
                            )
                            Text(
                                text = "$camTitle · $dirText",
                                style = RadarTypography.body,
                                color = secondaryFg,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (limit != null && limit > 0) {
                            SpeedLimitSign(
                                limitKmh = limit,
                                size = 40.dp,
                                isAssumed = tel.limitAssumed,
                            )
                        }
                        CloseButton(onClick = { onDismiss(cam.id) })
                    }

                    ApproachSegmentsBar(
                        total = 8,
                        lit = litCount,
                        activeColor = barActive,
                        inactiveColor = barInactive,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/** Прямоугольная шкала приближения (СТРОГО `RoundedCornerShape(2.dp)`, НЕ капсулы!). */
@Composable
private fun ApproachSegmentsBar(
    total: Int,
    lit: Int,
    activeColor: Color,
    inactiveColor: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
    ) {
        for (i in 0 until total) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(8.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (i < lit) activeColor else inactiveColor),
            )
        }
    }
}

// ==================== 7. Stage 2: Кнопки «Стоп» и «Радар!» + Единая нижняя панель поездки (TripLiveBarLeaf) ====================

@Composable
fun StopTripButton(
    isUz: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()

    Surface(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
        interactionSource = interaction,
        modifier = modifier
            .scale(if (pressed) 0.96f else 1f)
            .height(52.dp),
        shape = RoundedCornerShape(RadarRadius.cornerInner),
        color = colors.quietFill,
    ) {
        Box(
            modifier = Modifier.padding(horizontal = RadarSpace.edge),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (isUz) "Toʻxta" else "Стоп",
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun ReportButton(
    isUz: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()

    Surface(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onClick()
        },
        interactionSource = interaction,
        modifier = modifier
            .scale(if (pressed) 0.96f else 1f)
            .height(52.dp),
        shape = RoundedCornerShape(RadarRadius.cornerInner),
        color = colors.action,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = RadarSpace.edge),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
        ) {
            RadarUiIcon(name = "reportTriangle", tint = colors.onAction, size = 18.dp)
            Text(
                text = if (isUz) "Radar!" else "Радар!",
                style = RadarTypography.bodyMedium,
                color = colors.onAction,
                maxLines = 1,
            )
        }
    }
}

/**
 * ОДНА нижняя панель активной поездки (Stage 2, `docs/design_language.md`, §4.2):
 * - При активном `ReportFlowState` морфится в `ReportFlowCard` (выбор типа / отправка / «Отменить» / 429).
 * - При `showMuteNotice` показывает краткое подтверждение выключенного звука.
 * - В обычном состоянии:
 *   - Слева при ведении: `11:46` (`30sp Bold`) + `24 мин · 18 км` (`15sp Regular textSecondary`).
 *   - Слева в свободной поездке: текущая улица (`19sp SemiBold`) или `время · км`.
 *   - Справа: `52dp` `cornerInner` «Стоп» (`quietFill`) + `52dp` `cornerInner` «Радар!» (`action` у правого края).
 * - БЕЗ погоды, БЕЗ глаза близких, БЕЗ строки «Куда едем?» внутри нижней панели!
 */
@Composable
fun TripLiveBarLeaf(
    locationEngine: LocationEngine,
    showMuteNotice: Boolean,
    isUz: Boolean,
    onStopTrip: () -> Unit,
    onTapReport: () -> Unit,
    onRestoreSound: () -> Unit,
    onDismissMuteNotice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val route by locationEngine.routeState.collectAsStateWithLifecycle()
    val trip by locationEngine.tripState.collectAsStateWithLifecycle()
    val reportFlow by locationEngine.reportFlowState.collectAsStateWithLifecycle()
    val lang = if (isUz) "uz" else "ru"

    val isGuiding = route.phase == NavigationFlow.Phase.GUIDING && route.activeRoute != null

    val startedAtSec = trip.startedAtSec
    var nowEpochSec by remember(startedAtSec) {
        mutableDoubleStateOf(System.currentTimeMillis() / 1000.0)
    }
    LaunchedEffect(startedAtSec, isGuiding) {
        if (startedAtSec == null || isGuiding) return@LaunchedEffect
        while (true) {
            delay(5_000L)
            nowEpochSec = System.currentTimeMillis() / 1000.0
        }
    }

    LaunchedEffect(showMuteNotice) {
        if (showMuteNotice) {
            delay(4_500L)
            onDismissMuteNotice()
        }
    }

    when {
        reportFlow.isUiActive() -> {
            ReportFlowCard(
                state = reportFlow,
                isUz = isUz,
                onChooseKind = { locationEngine.chooseReportKind(it) },
                onHoldChoice = { locationEngine.holdReportChoice() },
                onCancelChoice = { locationEngine.cancelReportChoice() },
                onUndo = { locationEngine.undoLastReport() },
                onClearNotice = { locationEngine.clearReportNotice() },
                modifier = modifier,
            )
        }

        showMuteNotice -> {
            MapSurface(
                modifier = modifier.fillMaxWidth(),
                cornerRadius = RadarRadius.cornerPanel,
                borderColor = colors.edgeOverMap,
                contentPadding = PaddingValues(RadarSpace.inset),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                ) {
                    RadarUiIcon(name = "speakerOff", tint = colors.warning, size = 20.dp)
                    Text(
                        text = if (isUz) "Safar oxirigacha ovozsiz" else "Без звука до конца поездки",
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    PillButton(
                        text = if (isUz) "Yoqish" else "Вернуть",
                        style = PillButtonStyle.ACCENT,
                        onClick = onRestoreSound,
                    )
                    CloseButton(onClick = onDismissMuteNotice)
                }
            }
        }

        else -> {
            MapSurface(
                modifier = modifier.fillMaxWidth(),
                cornerRadius = RadarRadius.cornerPanel,
                borderColor = colors.edgeOverMap,
                contentPadding = PaddingValues(RadarSpace.inset),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                ) {
                    if (isGuiding) {
                        val arrival = route.arrivalEpochSec
                        val remTime = RadarFormatting.duration(route.remainingSeconds, lang)
                        val remDist = RadarFormatting.distance(route.remainingMeters, lang)
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                        ) {
                            Text(
                                text = arrival?.let { RadarFormatting.clockTime(it) } ?: "—:—",
                                style = RadarTypography.metric,
                                color = colors.textPrimary,
                                maxLines = 1,
                            )
                            Text(
                                text = "$remTime · $remDist",
                                style = RadarTypography.body,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        val street = route.nextManeuver?.streetName?.takeIf { it.isNotBlank() }
                        val elapsed = startedAtSec?.let { (nowEpochSec - it).coerceAtLeast(0.0) } ?: 0.0
                        val progressText = "${RadarFormatting.duration(elapsed, lang)} · ${RadarFormatting.distance(trip.distanceMeters, lang)}"
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                        ) {
                            Text(
                                text = street ?: (if (isUz) "Yoʻlda" else "В пути"),
                                style = RadarTypography.headline,
                                color = colors.textPrimary,
                                maxLines = 2,
                            )
                            Text(
                                text = progressText,
                                style = RadarTypography.body,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StopTripButton(isUz = isUz, onClick = onStopTrip)
                        ReportButton(isUz = isUz, onClick = onTapReport)
                    }
                }
            }
        }
    }
}

// ==================== 8. Stage 1: Припаркованная машина (ParkedCarChipLeaf) & IdleDock ====================

@Composable
fun ParkedCarChipLeaf(
    parkedCar: ParkedCar,
    locationEngine: LocationEngine,
    mapController: RadarMapController,
    isUz: Boolean,
    onFocusCar: (ParkedCar) -> Unit,
    onForgetCar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val lang = if (isUz) "uz" else "ru"
    val userCoord by remember(locationEngine) {
        locationEngine.telemetry.map { it.coordinate }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = locationEngine.telemetry.value.coordinate)

    val distText = userCoord?.let {
        RadarFormatting.distance(GeoMath.fastDistance(it, parkedCar.coordinate), lang)
    }

    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.cornerPanel,
        borderColor = colors.edgeOverMap,
        contentPadding = PaddingValues(horizontal = RadarSpace.inset, vertical = RadarSpace.gap),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button) { onFocusCar(parkedCar) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
        ) {
            IconTile(icon = "parking", tone = IconTone.BLUE, size = 32.dp)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isUz) "Avtomobil toʻxtab turibdi" else "Машина припаркована",
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (distText != null) {
                    Text(
                        text = distText,
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                        maxLines = 1,
                    )
                }
            }
            CloseButton(onClick = onForgetCar)
        }
    }
}

/**
 * Док экрана покоя (Stage 1, `docs/design_language.md`, §4.1):
 * - Поверхность `cornerPanel = 20.dp`, кромка `edgeOverMap`, НОЛЬ тени.
 * - Верхняя строка: поле поиска (`cornerInner = 12.dp`) + нейтральная плитка `64×56dp` (`cornerInner = 12.dp`)
 *   «Итоги» (`quietFill`, НЕ зелёная!) с подписью `15sp`.
 * - Нижняя строка: капсулы `ChoiceChip` «Домой · 54 мин» (`IconTone.BLUE`) и «Работа» (`IconTone.AMBER`).
 *   Место, где пользователь находится сейчас (`<= 150 м`), СКРЫТО.
 * - УДАЛЕНЫ: кнопка ★ «Мои места» из дока и чип «Вы дома / на работе».
 * - Жёлтая `PrimaryButton` «Начать поездку» — ТОЛЬКО в ручном режиме старта.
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
    onOpenItogi: () -> Unit,
    onStartTrip: () -> Unit,
    modifier: Modifier = Modifier,
    isAtHome: Boolean? = null,
    isAtWork: Boolean? = null,
) {
    val colors = LocalRadarColors.current
    val haptic = LocalHapticFeedback.current

    val atHome = isAtHome ?: (homePlace != null && userPosition != null &&
        GeoMath.fastDistance(userPosition, homePlace.coordinate) <= HOME_WORK_HERE_METERS)
    val atWork = isAtWork ?: (workPlace != null && userPosition != null &&
        GeoMath.fastDistance(userPosition, workPlace.coordinate) <= HOME_WORK_HERE_METERS)

    val visibleHome = homePlace?.takeIf { !atHome }
    val visibleWork = workPlace?.takeIf { !atWork }

    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.cornerPanel,
        borderColor = colors.edgeOverMap,
        contentPadding = PaddingValues(RadarSpace.inset),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.inset)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Поле поиска (cornerInner = 12.dp)
                Surface(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSearch()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(56.dp),
                    shape = RoundedCornerShape(RadarRadius.cornerInner),
                    color = colors.quietFill,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = RadarSpace.edge),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                    ) {
                        RadarUiIcon(name = "search", tint = colors.textSecondary, size = 20.dp)
                        Text(
                            text = if (isUz) "Qayerga boramiz?" else "Куда поедем?",
                            style = RadarTypography.bodyMedium,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Нейтральная плитка «Итоги» (64×56dp, cornerInner = 12.dp, quietFill — НЕ зелёная!)
                Surface(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onOpenItogi()
                    },
                    modifier = Modifier
                        .widthIn(min = 64.dp)
                        .height(56.dp),
                    shape = RoundedCornerShape(RadarRadius.cornerInner),
                    color = colors.quietFill,
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = RadarSpace.gap, vertical = RadarSpace.tight),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        RadarUiIcon(name = "chart", tint = colors.textSecondary, size = 20.dp)
                        Text(
                            text = if (isUz) "Natija" else "Итоги",
                            style = RadarTypography.bodyMedium,
                            color = colors.textPrimary,
                            maxLines = 1,
                        )
                    }
                }
            }

            if (visibleHome != null || visibleWork != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (visibleHome != null) {
                        val homeLabel = if (homeMinutes != null) {
                            if (isUz) "Uyga · $homeMinutes daq" else "Домой · $homeMinutes мин"
                        } else {
                            if (isUz) "Uyga" else "Домой"
                        }
                        ChoiceChip(
                            label = homeLabel,
                            selected = false,
                            icon = "home",
                            tone = IconTone.BLUE,
                            onClick = { onRouteToPlace(visibleHome.coordinate, visibleHome.name) },
                        )
                    }
                    if (visibleWork != null) {
                        val workLabel = if (workMinutes != null) {
                            if (isUz) "Ishga · $workMinutes daq" else "Работа · $workMinutes мин"
                        } else {
                            if (isUz) "Ishga" else "Работа"
                        }
                        ChoiceChip(
                            label = workLabel,
                            selected = false,
                            icon = "work",
                            tone = IconTone.AMBER,
                            onClick = { onRouteToPlace(visibleWork.coordinate, visibleWork.name) },
                        )
                    }
                }
            }

            if (showManualStartButton) {
                PrimaryButton(
                    text = if (isUz) "Safarni boshlash" else "Начать поездку",
                    icon = "play",
                    onClick = onStartTrip,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

// ==================== 9. Выбор маршрута (RoutePanel + RouteBuildCard) ====================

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
    onOpenLongTrip: (() -> Unit)? = null,
) {
    val colors = LocalRadarColors.current
    val lang = if (isUz) "uz" else "ru"
    val selected = alternatives.getOrNull(selectedIndex) ?: alternatives.firstOrNull()
    val selectedCameras = cameraCounts.getOrElse(selectedIndex) { 0 }
    val isLongRoute = selected != null && RouteCorridor.isLong(selected.distanceMeters)

    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.cornerPanel,
        borderColor = colors.edgeOverMap,
        contentPadding = PaddingValues(RadarSpace.edge),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.inset)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(RadarSpace.tight)) {
                    Text(
                        text = destinationLabel?.takeIf { it.isNotBlank() }
                            ?: if (isUz) "Yoʻnalish" else "Маршрут",
                        style = RadarTypography.headline,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isOffline) {
                        Text(
                            text = if (isUz) "Oflayn xarita boʻyicha" else "По офлайн-карте",
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                            maxLines = 1,
                        )
                    }
                }
                CloseButton(onClick = onCancel)
            }

            if (alternatives.size > 1) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                ) {
                    alternatives.take(3).forEachIndexed { idx, opt ->
                        val isSel = idx == selectedIndex
                        val delaySec = trafficDelays.getOrNull(idx) ?: 0.0
                        val dur = RadarFormatting.duration(opt.durationSeconds + delaySec, lang)
                        val dist = RadarFormatting.distance(opt.distanceMeters, lang)
                        val cams = cameraCounts.getOrElse(idx) { 0 }
                        Surface(
                            onClick = { onSelectAlternative(idx) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(RadarRadius.cornerInner),
                            color = if (isSel) colors.accentFill else colors.quietFill,
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = RadarSpace.gap, vertical = RadarSpace.gap),
                                verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                            ) {
                                Text(
                                    text = dur,
                                    style = RadarTypography.bodyBoldNumeral,
                                    color = if (isSel) colors.onAccentFill else colors.textPrimary,
                                    maxLines = 1,
                                )
                                Text(
                                    text = dist,
                                    style = RadarTypography.caption,
                                    color = if (isSel) colors.onAccentFill.copy(alpha = 0.85f) else colors.textSecondary,
                                    maxLines = 1,
                                )
                                Text(
                                    text = camerasCountLabel(cams, isUz),
                                    style = RadarTypography.caption,
                                    color = if (isSel) colors.onAccentFill.copy(alpha = 0.85f) else colors.textSecondary,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            } else if (selected != null) {
                val delaySec = trafficDelays.getOrNull(selectedIndex) ?: 0.0
                val etaSec = ArrivalClock.rounded(
                    ArrivalClock.raw(System.currentTimeMillis() / 1000.0, selected.durationSeconds + delaySec),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.tight)) {
                        Text(
                            text = RadarFormatting.duration(selected.durationSeconds + delaySec, lang),
                            style = RadarTypography.metric,
                            color = colors.textPrimary,
                            maxLines = 1,
                        )
                        Text(
                            text = "${RadarFormatting.distance(selected.distanceMeters, lang)} · ${if (isUz) "yetib borish" else "прибытие"} ${RadarFormatting.clockTime(etaSec)}",
                            style = RadarTypography.body,
                            color = colors.textSecondary,
                            maxLines = 1,
                        )
                    }
                    PillButton(
                        text = camerasCountLabel(selectedCameras, isUz),
                        style = PillButtonStyle.QUIET,
                        onClick = onOpenRouteCameras,
                    )
                }
            }

            if (alternatives.size > 1 && selected != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                ) {
                    QuietButton(
                        text = camerasCountLabel(selectedCameras, isUz),
                        onClick = onOpenRouteCameras,
                        modifier = Modifier.weight(1f),
                    )
                    if (isLongRoute && onOpenLongTrip != null) {
                        QuietButton(
                            text = if (isUz) "Uzoq yoʻl" else "Перед дорогой",
                            onClick = onOpenLongTrip,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            } else if (isLongRoute && onOpenLongTrip != null) {
                QuietButton(
                    text = if (isUz) "Uzoq yoʻl oldidan" else "Перед дальней дорогой",
                    onClick = onOpenLongTrip,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            PrimaryButton(
                text = if (isUz) "Ketdik" else "Поехали",
                icon = "routeArrow",
                enabled = !isBuilding && selected != null,
                onClick = onStartGuidance,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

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
    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.cornerPanel,
        borderColor = colors.edgeOverMap,
        contentPadding = PaddingValues(RadarSpace.edge),
    ) {
        if (isBuilding) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(RadarSpace.tight)) {
                    Text(
                        text = if (isUz) "Yoʻnalish tuzilmoqda…" else "Строю маршрут…",
                        style = RadarTypography.headline,
                        color = colors.textPrimary,
                        maxLines = 1,
                    )
                    if (!destinationLabel.isNullOrBlank()) {
                        Text(
                            text = destinationLabel,
                            style = RadarTypography.body,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                CloseButton(onClick = onCancel)
            }
        } else if (routeError != null) {
            Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.inset)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                ) {
                    RadarUiIcon(name = "warningTriangle", tint = colors.warning, size = 20.dp)
                    Text(
                        text = routeError,
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    CloseButton(onClick = onDismissError)
                }
                if (canRetry) {
                    SecondaryButton(
                        text = if (isUz) "Qayta urinish" else "Повторить",
                        onClick = onRetry,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

// ==================== 10. Прибытие и Итог поездки (ArrivalCardLeaf + TripEndCard) ====================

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
    val trip by locationEngine.tripState.collectAsStateWithLifecycle()
    val lang = if (isUz) "uz" else "ru"

    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.cornerPanel,
        borderColor = colors.edgeOverMap,
        contentPadding = PaddingValues(RadarSpace.edge),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.inset)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
            ) {
                IconTile(icon = "checkCircle", tone = IconTone.GREEN, size = 36.dp)
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(RadarSpace.tight)) {
                    Text(
                        text = if (isUz) "Manzilga yetdingiz" else "Вы на месте",
                        style = RadarTypography.headline,
                        color = colors.textPrimary,
                        maxLines = 1,
                    )
                    if (!destinationLabel.isNullOrBlank()) {
                        Text(
                            text = destinationLabel,
                            style = RadarTypography.body,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                CloseButton(onClick = onDismiss)
            }

            Text(
                text = "${RadarFormatting.distance(trip.distanceMeters, lang)} · ${camerasCountLabel(trip.passedCameras.size, isUz)}",
                style = RadarTypography.body,
                color = colors.textSecondary,
            )

            if (isTripActive) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                ) {
                    QuietButton(
                        text = if (isUz) "Davom etish" else "Ехать дальше",
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                    )
                    SecondaryButton(
                        text = if (isUz) "Yakunlash" else "Завершить",
                        onClick = onStopTrip,
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                SecondaryButton(
                    text = if (isUz) "Tayyor" else "Готово",
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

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
    val dur = trip.movingDuration.takeIf { it > 0.0 } ?: trip.duration
    val scoreVal = trip.score?.roundToInt()

    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.cornerPanel,
        borderColor = colors.edgeOverMap,
        contentPadding = PaddingValues(RadarSpace.edge),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.inset)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
            ) {
                if (scoreVal != null) {
                    RatingRing(score = scoreVal, size = 48.dp)
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(RadarSpace.tight)) {
                    Text(
                        text = if (isUz) "Safar saqlandi" else "Поездка сохранена",
                        style = RadarTypography.headline,
                        color = colors.textPrimary,
                        maxLines = 1,
                    )
                    Text(
                        text = "${RadarFormatting.distance(trip.distanceMeters, lang)} · ${RadarFormatting.duration(dur, lang)} · ${camerasCountLabel(trip.camerasPassed, isUz)}",
                        style = RadarTypography.body,
                        color = colors.textSecondary,
                        maxLines = 2,
                    )
                }
                CloseButton(onClick = onDismiss)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
            ) {
                QuietButton(
                    text = if (isUz) "Ulashish" else "Поделиться",
                    onClick = onShare,
                    modifier = Modifier.weight(1f),
                )
                SecondaryButton(
                    text = if (isUz) "Batafsil" else "Подробнее",
                    onClick = onOpenDetail,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

// ==================== 11. Stage 1 & Stage 2: Правая колонка (3 круга 44dp, edgeOverMap, НОЛЬ тени!) ====================

/**
 * Правая колонка управления (`docs/design_language.md`, §4.1, §4.2):
 * - Ровно 3 постоянных круга `44dp` с кромкой `edgeOverMap` и нулевой тенью:
 *   1. `…` (меню «Ещё»)
 *   2. Центрирование / ориентация карты (север / по курсу)
 *   3. Звук (нейтральный глиф `textPrimary`; при выключенном звуке — янтарный `speakerOff` БЕЗ кольца и заливки! БЕЗ долгого нажатия!)
 * - УДАЛЕНЫ: балл пробок, отдельный компас, кнопка обзора маршрута.
 * - В покое при `showZoomButtons == true` добавляется плоская капсула `+ / −`.
 */
@Composable
internal fun RightControlColumn(
    isTripActive: Boolean,
    isTripMenuOpen: Boolean,
    orientation: MapOrientation,
    showZoomButtons: Boolean,
    isMuted: Boolean,
    onToggleTripMenu: () -> Unit,
    onCycleOrientation: () -> Unit,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onToggleMute: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val orientIcon = when (orientation) {
        MapOrientation.HEADING -> "locationNorth"
        MapOrientation.FOLLOWING -> "locationFill"
        MapOrientation.FREE -> "location"
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
    ) {
        // 1. Кнопка меню «Ещё» (…)
        CircleControl(
            onClick = onToggleTripMenu,
            containerColor = if (isTripMenuOpen) colors.accentFill else colors.surface,
            borderColor = colors.edgeOverMap,
        ) {
            RadarUiIcon(
                name = "ellipsis",
                tint = if (isTripMenuOpen) colors.onAccentFill else colors.textPrimary,
                size = 20.dp,
            )
        }

        // 2. Единая кнопка центрирования / ориентации (север / по курсу)
        CircleControl(
            onClick = onCycleOrientation,
            containerColor = colors.surface,
            borderColor = colors.edgeOverMap,
        ) {
            RadarUiIcon(
                name = orientIcon,
                tint = colors.textPrimary,
                size = 20.dp,
            )
        }

        // 3. Звук: нейтральный глиф; при выключенном — янтарный speakerOff БЕЗ кольца и заливки!
        CircleControl(
            onClick = onToggleMute,
            containerColor = colors.surface,
            borderColor = colors.edgeOverMap,
        ) {
            RadarUiIcon(
                name = if (isMuted) "speakerOff" else "speakerOn",
                tint = if (isMuted) colors.warning else colors.textPrimary,
                size = 20.dp,
            )
        }

        // Опциональный масштаб +/− (только в покое, если включён в Слоях)
        if (!isTripActive && showZoomButtons) {
            MapZoomCapsule(
                onZoomIn = onZoomIn,
                onZoomOut = onZoomOut,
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
    val haptic = LocalHapticFeedback.current
    MapSurface(
        cornerRadius = RadarRadius.cornerPanel,
        borderColor = colors.edgeOverMap,
        contentPadding = PaddingValues(0.dp),
    ) {
        Box(
            modifier = Modifier
                .size(RadarRadius.controlSize)
                .clickable(role = Role.Button) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onZoomIn()
                },
            contentAlignment = Alignment.Center,
        ) {
            RadarUiIcon(name = "plus", tint = colors.textPrimary, size = 18.dp)
        }
        HorizontalDivider(
            modifier = Modifier.width(RadarRadius.controlSize),
            thickness = 1.dp,
            color = colors.stroke,
        )
        Box(
            modifier = Modifier
                .size(RadarRadius.controlSize)
                .clickable(role = Role.Button) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onZoomOut()
                },
            contentAlignment = Alignment.Center,
        ) {
            RadarUiIcon(name = "minus", tint = colors.textPrimary, size = 18.dp)
        }
    }
}

/**
 * Изолированный лист карточки подтверждения автостарта без Bluetooth/Android Auto:
 * 1-секундный обратный отсчёт перерисовывает только этот лист, не затрагивая `MapScreen`.
 */
@Composable
internal fun DriverCheckPromptLeaf(
    locationEngine: LocationEngine,
    isUz: Boolean,
    modifier: Modifier = Modifier,
) {
    val prompt by locationEngine.pendingDriverCheck.collectAsStateWithLifecycle()
    val active = prompt ?: return
    DriverCheckPromptCard(
        prompt = active,
        isUz = isUz,
        onConfirmDriver = { locationEngine.confirmDriverFromPrompt() },
        onConfirmPassenger = { locationEngine.confirmPassengerFromPrompt() },
        modifier = modifier,
    )
}

/**
 * Карточка подтверждения автостарта поездки (`cornerPanel = 20.dp`, `edgeOverMap`, 0 теней):
 * - При обратном отсчёте показывает оставшиеся секунды до автостарта и кнопки «Да» / «Пассажир».
 * - При мгновенном автостарте («Авто») показывает опцию отказа «Я пассажир».
 */
@Composable
internal fun DriverCheckPromptCard(
    prompt: PendingDriverCheck,
    isUz: Boolean,
    onConfirmDriver: () -> Unit,
    onConfirmPassenger: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val haptic = LocalHapticFeedback.current
    val title = when {
        prompt.isAutoStartedOptOut -> if (isUz) "Safar boshlandi" else "Поездка началась"
        prompt.remainingSeconds != null -> if (isUz) "Ruldamisiz?" else "Едете за рулём?"
        else -> if (isUz) "Ruldamisiz?" else "Вы за рулём?"
    }
    val subtitle = when {
        prompt.isAutoStartedOptOut ->
            if (isUz) "Taksida boʻlsangiz, bosing" else "Если не за рулём — отмените"
        prompt.remainingSeconds != null -> {
            val sec = prompt.remainingSeconds!!.coerceAtLeast(1)
            if (isUz) "$sec soniyada oʻzi boshlanadi" else "Автостарт через $sec с"
        }
        else ->
            if (isUz) "Kameralarni yoqish uchun bosing" else "Включить предупреждения о камерах"
    }

    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.cornerPanel,
        borderColor = colors.edgeOverMap,
        contentPadding = PaddingValues(RadarSpace.inset),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
            Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.tight)) {
                Text(
                    text = title,
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                )
                Text(
                    text = subtitle,
                    style = RadarTypography.body,
                    color = colors.textSecondary,
                    maxLines = 2,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
            ) {
                if (!prompt.isAutoStartedOptOut) {
                    Surface(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onConfirmDriver()
                        },
                        shape = RoundedCornerShape(RadarRadius.cornerInner),
                        color = colors.accentFill,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = RadarRadius.controlSize),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = RadarSpace.inset, vertical = RadarSpace.gap),
                        ) {
                            Text(
                                text = if (isUz) "Ha, ruldaman" else "Да, за рулём",
                                style = RadarTypography.bodyMedium,
                                color = colors.onAccentFill,
                                maxLines = 1,
                            )
                        }
                    }
                }
                Surface(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onConfirmPassenger()
                    },
                    shape = RoundedCornerShape(RadarRadius.cornerInner),
                    color = colors.quietFill,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = RadarRadius.controlSize),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = RadarSpace.inset, vertical = RadarSpace.gap),
                    ) {
                        Text(
                            text = if (isUz) "Yoʻlovchiman" else "Я пассажир",
                            style = RadarTypography.bodyMedium,
                            color = colors.textPrimary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Однотаповая карточка подтверждения треноги / передвижного радара после проезда
 * (`cornerPanel = 20.dp`, `edgeOverMap`, 0 теней, в едином слоте объявлений):
 * «Нет» (`quietFill`, `textPrimary`) и «Да» (`accentFill`, `onAccentFill` — не жёлтая).
 */
@Composable
internal fun TripodVoteCard(
    vote: PendingTripodVote,
    isUz: Boolean,
    onVote: (cameraId: Int, stillThere: Boolean) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val haptic = LocalHapticFeedback.current

    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.cornerPanel,
        borderColor = colors.edgeOverMap,
        contentPadding = PaddingValues(RadarSpace.inset),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
            ) {
                CameraCoinIcon(
                    type = vote.kind,
                    size = 30.dp,
                    active = true,
                )
                Text(
                    text = if (isUz) "Radar hali turibdimi?" else "Радар ещё стоит?",
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                CloseButton(onClick = onDismiss)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
            ) {
                Surface(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onVote(vote.cameraId, false)
                    },
                    shape = RoundedCornerShape(RadarRadius.cornerInner),
                    color = colors.quietFill,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = RadarRadius.controlSize),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = RadarSpace.inset, vertical = RadarSpace.gap),
                    ) {
                        Text(
                            text = if (isUz) "Yoʻq" else "Нет",
                            style = RadarTypography.bodyMedium,
                            color = colors.textPrimary,
                            maxLines = 1,
                        )
                    }
                }
                Surface(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onVote(vote.cameraId, true)
                    },
                    shape = RoundedCornerShape(RadarRadius.cornerInner),
                    color = colors.accentFill,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = RadarRadius.controlSize),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = RadarSpace.inset, vertical = RadarSpace.gap),
                    ) {
                        Text(
                            text = if (isUz) "Ha" else "Да",
                            style = RadarTypography.bodyMedium,
                            color = colors.onAccentFill,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
