package uz.radarmap.feature.map

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import uz.radarmap.data.SavedPlace
import uz.radarmap.designsystem.CameraCoinIcon
import uz.radarmap.designsystem.ChoiceChipPill
import uz.radarmap.designsystem.CircleActionButton
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.PrimaryButton
import uz.radarmap.designsystem.QuietButton
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarGlyphIcon
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.SecondaryButton
import uz.radarmap.designsystem.SolidPanel
import uz.radarmap.designsystem.SpeedLimitSign
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.ArrivalClock
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CameraDirection
import uz.radarmap.domain.CameraType
import uz.radarmap.domain.FineSchedule
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.LaneHint
import uz.radarmap.domain.ManeuverKind
import uz.radarmap.domain.NavigationFlow
import uz.radarmap.domain.ParkedCar
import uz.radarmap.domain.TripRecord
import uz.radarmap.location.DrivingForegroundService
import uz.radarmap.location.LocationEngine
import uz.radarmap.map.RadarMapController
import uz.radarmap.network.RouteOption
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/** Камера вдоль маршрута с координатой вдоль линии [alongMeters]. */
data class RouteCameraEntry(
    val camera: Camera,
    val alongMeters: Double,
)

private object HudConst {
    const val APPROACH_SEGMENTS = 8
    const val STOP_CONFIRM_TIMEOUT_MS = 3_000L
    const val REPORT_AUTO_SUBMIT_MS = 3_000L
    const val PROGRESS_TICK_MS = 50L
    const val ELAPSED_CLOCK_TICK_MS = 30_000L
    const val CHIP_CAMERA_MAX_METERS = 1_500.0
    const val ROUTE_CAMERA_MIN_LIST_BADGE = 0

    // Цвета высокой контрастности для тёмной карточки тревоги (#14181D)
    val AlertInkPrimary = Color(0xFFF5F6F8)
    val AlertInkSecondary = Color(0xFFAAB2BE)
    val AlertSpeedOk = Color(0xFF4CC27A)
    val AlertSpeedWarn = Color(0xFFFFB020)
    val AlertSpeedOver = Color(0xFFFF6B5F)
    val AlertSegmentOff = Color(0x2EFFFFFF)
    val AlertQuietSurface = Color(0x1EFFFFFF)
}

internal fun speedTint(
    speedKmh: Double,
    limitKmh: Int?,
    onDarkSurface: Boolean,
    okColor: Color,
    warnColor: Color,
    dangerColor: Color,
    neutralColor: Color,
): Color {
    val lim = limitKmh ?: return neutralColor
    val over = speedKmh - lim.toDouble()
    return when {
        over > FineSchedule.TOLERANCE_KMH -> if (onDarkSurface) HudConst.AlertSpeedOver else dangerColor
        over > AppConfig.CAMERA_OVERSPEED_WARN_MARGIN_KMH -> if (onDarkSurface) HudConst.AlertSpeedWarn else warnColor
        else -> if (onDarkSurface) HudConst.AlertSpeedOk else okColor
    }
}

// ==================== 1. SpeedHudLeaf (изолированный 1 Гц лист) ====================

/**
 * Компактный верхний HUD скорости и ближайшей камеры в режиме свободной поездки ([MapMode.DRIVING]).
 * Изолирует пер-тиковое чтение `telemetry` и `alertState` от основного `MapScreen`.
 */
@Composable
fun SpeedHudLeaf(
    locationEngine: LocationEngine,
    showNextCamera: Boolean,
    speedLimitsEnabled: Boolean,
    isUz: Boolean,
    onTapCamera: (Camera) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val telemetry by locationEngine.telemetry.collectAsState()
    val alert by locationEngine.alertState.collectAsState()
    val lang = if (isUz) "uz" else "ru"

    val limit = if (speedLimitsEnabled) telemetry.currentLimitKmh else null
    val speedInt = telemetry.speedKmh.roundToInt().coerceAtLeast(0)
    val speedColor = speedTint(
        speedKmh = telemetry.speedKmh,
        limitKmh = limit,
        onDarkSurface = false,
        okColor = colors.success,
        warnColor = colors.warning,
        dangerColor = colors.danger,
        neutralColor = colors.textPrimary,
    )

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Спидометр + дорожный знак ограничения скорости
            SolidPanel(
                cornerRadius = 18.dp,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = speedInt.toString(),
                            style = RadarTypography.speedHud,
                            color = speedColor,
                            maxLines = 1,
                        )
                        Text(
                            text = RadarFormatting.speedUnit(lang),
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                            maxLines = 1,
                        )
                    }
                    if (limit != null) {
                        SpeedLimitSign(
                            limitKmh = limit,
                            size = 46.dp,
                            isAssumed = telemetry.limitAssumed,
                        )
                    }
                }
            }

            // Бейдж скорого снижения лимита скорости впереди
            val aheadLimit = alert.limitAheadValue
            val aheadDist = alert.limitAheadBadgeMeters
            if (speedLimitsEnabled && aheadLimit != null && aheadDist != null) {
                SolidPanel(
                    cornerRadius = 16.dp,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        SpeedLimitSign(limitKmh = aheadLimit, size = 34.dp)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = RadarFormatting.distance(aheadDist.toDouble(), lang),
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        // Ближайшая камера впереди (если не перекрыта карточкой тревоги)
        val cam = alert.displayCamera
        if (showNextCamera && cam != null && !alert.isApproaching &&
            alert.distanceMeters.isFinite() && alert.distanceMeters <= HudConst.CHIP_CAMERA_MAX_METERS
        ) {
            NearestCameraPill(
                camera = cam,
                distanceMeters = alert.distanceMeters,
                isGpsStale = telemetry.isGpsStale,
                isUz = isUz,
                onClick = { onTapCamera(cam) },
            )
        }
    }
}

/** Компактный чип ближайшей камеры под баннером манёвра в режиме ведения ([MapMode.NAVIGATING]). */
@Composable
fun TripCameraChipLeaf(
    locationEngine: LocationEngine,
    isUz: Boolean,
    onTapCamera: (Camera) -> Unit,
    modifier: Modifier = Modifier,
) {
    val telemetry by locationEngine.telemetry.collectAsState()
    val alert by locationEngine.alertState.collectAsState()
    val cam = alert.displayCamera
    val shown = cam != null &&
        !alert.isApproaching &&
        !telemetry.isGpsStale &&
        alert.distanceMeters.isFinite() &&
        alert.distanceMeters <= HudConst.CHIP_CAMERA_MAX_METERS

    AnimatedVisibility(
        visible = shown,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier,
    ) {
        if (cam != null) {
            NearestCameraPill(
                camera = cam,
                distanceMeters = alert.distanceMeters,
                isGpsStale = telemetry.isGpsStale,
                isUz = isUz,
                onClick = { onTapCamera(cam) },
            )
        }
    }
}

@Composable
private fun NearestCameraPill(
    camera: Camera,
    distanceMeters: Double,
    isGpsStale: Boolean,
    isUz: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val lang = if (isUz) "uz" else "ru"
    Surface(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = 48.dp),
        shape = RoundedCornerShape(16.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.hairline),
        shadowElevation = 3.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CameraCoinIcon(type = camera.kind, size = 32.dp)
            Column(modifier = Modifier.weight(1f, fill = false)) {
                Text(
                    text = if (isGpsStale) {
                        if (isUz) "GPS kutilmoqda…" else "Ждём GPS…"
                    } else {
                        RadarFormatting.distance(distanceMeters, lang)
                    },
                    style = RadarTypography.headline,
                    color = colors.textPrimary,
                    maxLines = 1,
                )
                Text(
                    text = RadarFormatting.cameraTypeTitle(camera.kind, lang),
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

// ==================== 2. ManeuverBannerLeaf + LaneRowView ====================

/**
 * Верхний баннер следующего манёвра в навигации ([MapMode.NAVIGATING]).
 * Читает `routeState` локально, изолируя 1 Гц обратный отсчёт расстояния до поворота.
 */
@Composable
fun ManeuverBannerLeaf(
    locationEngine: LocationEngine,
    isUz: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val route by locationEngine.routeState.collectAsState()
    val lang = if (isUz) "uz" else "ru"
    val step = route.nextManeuver
    val kind = step?.maneuverKind ?: ManeuverKind.STRAIGHT
    val distMeters = route.distanceToManeuverMeters.takeIf { it.isFinite() } ?: route.remainingMeters
    val street = step?.streetName?.takeIf { it.isNotBlank() }
        ?: route.destinationLabel?.takeIf { it.isNotBlank() }
        ?: maneuverTitle(kind, step?.roundaboutExit, isUz)
    val lanes = route.laneHint

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = colors.accentFill,
            shadowElevation = 5.dp,
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    ManeuverArrowIcon(
                        kind = kind,
                        roundaboutExit = step?.roundaboutExit,
                        tint = Color.White,
                        size = 44.dp,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = RadarFormatting.distance(distMeters, lang),
                                style = RadarTypography.metric,
                                color = Color.White,
                                maxLines = 1,
                            )
                            if (route.isRerouting) {
                                Text(
                                    text = if (isUz) "Qayta tuzilmoqda…" else "Перестраиваем…",
                                    style = RadarTypography.caption,
                                    color = Color.White.copy(alpha = 0.85f),
                                    maxLines = 1,
                                )
                            } else if (route.isOfflineRoute) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = Color.White.copy(alpha = 0.2f),
                                ) {
                                    Text(
                                        text = if (isUz) "Oflayn" else "Оффлайн",
                                        style = RadarTypography.caption,
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = street,
                            style = RadarTypography.headline,
                            color = Color.White.copy(alpha = 0.94f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (kind == ManeuverKind.ROUNDABOUT && step?.roundaboutExit != null) {
                            Text(
                                text = maneuverTitle(kind, step.roundaboutExit, isUz),
                                style = RadarTypography.caption,
                                color = Color.White.copy(alpha = 0.85f),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

        if (lanes.isNotEmpty()) {
            LaneRowView(
                lanes = lanes,
                modifier = Modifier.align(Alignment.Start),
            )
        }
    }
}

/** Ряд полос движения (рекомендуемые — яркие, недоступные — приглушённые). */
@Composable
fun LaneRowView(
    lanes: List<LaneHint>,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = colors.alertSurface,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
        shadowElevation = 4.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            lanes.forEachIndexed { idx, lane ->
                if (idx > 0) {
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 4.dp)
                            .width(1.dp)
                            .height(22.dp)
                            .background(Color.White.copy(alpha = 0.22f)),
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (lane.isValid) colors.accentFill.copy(alpha = 0.35f) else Color.Transparent,
                        )
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    LaneArrowCanvas(
                        arrows = lane.arrows,
                        isValid = lane.isValid,
                        activeColor = Color.White,
                        inactiveColor = Color.White.copy(alpha = 0.30f),
                        size = 24.dp,
                    )
                }
            }
        }
    }
}

// ==================== 3. ApproachAlertOverlay (тёмная карточка #14181D) ====================

/**
 * Полноширинный высококонтрастный оверлей приближения к камере (всегда тёмный `#14181D`).
 * Читает `telemetry` и `alertState` локально (1 Гц лист).
 */
@Composable
fun ApproachAlertOverlay(
    locationEngine: LocationEngine,
    speedLimitsEnabled: Boolean,
    isTripActive: Boolean,
    isMutedThisTrip: Boolean,
    isUz: Boolean,
    onDismiss: (Int) -> Unit,
    onMuteTrip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val telemetry by locationEngine.telemetry.collectAsState()
    val alert by locationEngine.alertState.collectAsState()

    val camera = alert.nearestCamera ?: alert.displayCamera
    if (!alert.isApproaching || camera == null) return

    val lang = if (isUz) "uz" else "ru"
    val (distNumber, distUnit) = splitDistanceParts(alert.distanceMeters, lang)
    val litCount = approachLitSegments(
        distanceMeters = alert.distanceMeters,
        radiusMeters = alert.effectiveRadiusMeters,
        count = HudConst.APPROACH_SEGMENTS,
    )
    val limit = if (speedLimitsEnabled) telemetry.currentLimitKmh else null
    val speedInt = telemetry.speedKmh.roundToInt().coerceAtLeast(0)
    val liveSpeedColor = speedTint(
        speedKmh = telemetry.speedKmh,
        limitKmh = limit,
        onDarkSurface = true,
        okColor = HudConst.AlertSpeedOk,
        warnColor = HudConst.AlertSpeedWarn,
        dangerColor = HudConst.AlertSpeedOver,
        neutralColor = HudConst.AlertInkPrimary,
    )
    val arrowAngle = CameraDirection.arrowAngle(alert.relativeBearing).toFloat()
    val titleText = if (camera.isUnconfirmedMobile) {
        val kindLower = RadarFormatting.cameraTypeTitle(camera.kind, lang).lowercase()
        if (isUz) "Haydovchilar belgisi: $kindLower" else "Отметка водителей: $kindLower"
    } else {
        RadarFormatting.cameraTypeTitle(camera.kind, lang)
    }
    val detailText = when {
        camera.isUnconfirmedMobile -> if (isUz) "tasdiqlanmagan" else "не подтверждена"
        camera.location.isNotBlank() -> camera.location
        else -> null
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = colors.alertSurface,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
        shadowElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Заголовок: монетка камеры + название + стрелка относительного направления
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CameraCoinIcon(type = camera.kind, size = 44.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = titleText,
                        style = RadarTypography.headline,
                        color = HudConst.AlertInkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!detailText.isNullOrBlank()) {
                        Text(
                            text = detailText,
                            style = RadarTypography.caption,
                            color = HudConst.AlertInkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(HudConst.AlertQuietSurface),
                    contentAlignment = Alignment.Center,
                ) {
                    DirectionArrowIcon(
                        angleDegrees = arrowAngle,
                        tint = HudConst.AlertInkPrimary,
                        size = 20.dp,
                    )
                }
            }

            // Главная строка: крупный счётчик дистанции + знак лимита + живая скорость
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = distNumber,
                        style = RadarTypography.alertHero,
                        color = HudConst.AlertInkPrimary,
                        maxLines = 1,
                    )
                    if (distUnit.isNotEmpty()) {
                        Text(
                            text = distUnit,
                            style = RadarTypography.title,
                            color = HudConst.AlertInkSecondary,
                            modifier = Modifier.padding(bottom = 6.dp),
                            maxLines = 1,
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = speedInt.toString(),
                            style = RadarTypography.speedHud,
                            color = liveSpeedColor,
                            maxLines = 1,
                        )
                        Text(
                            text = RadarFormatting.speedUnit(lang),
                            style = RadarTypography.caption,
                            color = HudConst.AlertInkSecondary,
                            maxLines = 1,
                        )
                    }
                    if (limit != null) {
                        SpeedLimitSign(
                            limitKmh = limit,
                            size = 54.dp,
                            isAssumed = telemetry.limitAssumed,
                        )
                    }
                }
            }

            // 8 делений шкалы приближения (красные — только для камеры!)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val litColor = if (camera.kind.isSudden && alert.level < 3) {
                    HudConst.AlertSpeedWarn
                } else {
                    HudConst.AlertSpeedOver
                }
                for (i in 0 until HudConst.APPROACH_SEGMENTS) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(if (i < litCount) litColor else HudConst.AlertSegmentOff),
                    )
                }
            }

            // Кнопки управления: широкая «Скрыть» + отдельная тихая «Без звука»
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    onClick = { onDismiss(camera.id) },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = HudConst.AlertQuietSurface,
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 16.dp)) {
                        Text(
                            text = if (isUz) "Yashirish" else "Скрыть",
                            style = RadarTypography.bodyMedium,
                            color = HudConst.AlertInkPrimary,
                            maxLines = 1,
                        )
                    }
                }
                if (isTripActive && !isMutedThisTrip) {
                    Surface(
                        onClick = onMuteTrip,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        shape = RoundedCornerShape(14.dp),
                        color = Color.Transparent,
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 14.dp)) {
                            Text(
                                text = if (isUz) "Ovozsiz" else "Без звука",
                                style = RadarTypography.bodyMedium,
                                color = HudConst.AlertInkSecondary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

// ==================== 4. TripLiveBarLeaf + TripMenuPanel ====================

/**
 * Нижняя панель активной поездки (с маршрутом и без).
 * Изолированный 1 Гц лист: читает `telemetry`, `tripState` и `routeState` локально.
 */
@Composable
fun TripLiveBarLeaf(
    locationEngine: LocationEngine,
    speedLimitsEnabled: Boolean,
    routeCameraCount: Int,
    isMenuExpanded: Boolean,
    isUz: Boolean,
    onToggleMenu: () -> Unit,
    onStopTrip: () -> Unit,
    onPassengerMode: () -> Unit,
    onAddCamera: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenRouteCameras: () -> Unit,
    onClearRoute: () -> Unit,
    onToggleMute: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val telemetry by locationEngine.telemetry.collectAsState()
    val trip by locationEngine.tripState.collectAsState()
    val route by locationEngine.routeState.collectAsState()
    val lang = if (isUz) "uz" else "ru"

    val isGuiding = route.phase == NavigationFlow.Phase.GUIDING && route.activeRoute != null
    val limit = if (speedLimitsEnabled) telemetry.currentLimitKmh else null
    val speedInt = telemetry.speedKmh.roundToInt().coerceAtLeast(0)
    val liveSpeedColor = speedTint(
        speedKmh = telemetry.speedKmh,
        limitKmh = limit,
        onDarkSurface = false,
        okColor = colors.success,
        warnColor = colors.warning,
        dangerColor = colors.danger,
        neutralColor = colors.textPrimary,
    )

    // Двухшаговое подтверждение «Стоп» -> «Точно?» (автосброс через 3 с)
    var stopArmed by remember { mutableStateOf(false) }
    LaunchedEffect(stopArmed) {
        if (stopArmed) {
            delay(HudConst.STOP_CONFIRM_TIMEOUT_MS)
            stopArmed = false
        }
    }

    // Периодический тик (раз в 30 с) для обновления длительности поездки даже на длинном светофоре
    var clockEpochSec by remember { mutableLongStateOf(System.currentTimeMillis() / 1_000L) }
    LaunchedEffect(trip.startedAtSec, isGuiding) {
        if (trip.startedAtSec == null || isGuiding) return@LaunchedEffect
        while (true) {
            clockEpochSec = System.currentTimeMillis() / 1_000L
            delay(HudConst.ELAPSED_CLOCK_TICK_MS)
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AnimatedVisibility(
            visible = isMenuExpanded,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            TripMenuPanel(
                hasRoute = isGuiding,
                isMutedThisTrip = trip.isMutedThisTrip,
                routeCameraCount = routeCameraCount,
                isUz = isUz,
                onPassengerMode = {
                    onToggleMenu()
                    onPassengerMode()
                },
                onAddCamera = {
                    onToggleMenu()
                    onAddCamera()
                },
                onOpenSearch = {
                    onToggleMenu()
                    onOpenSearch()
                },
                onOpenRouteCameras = {
                    onToggleMenu()
                    onOpenRouteCameras()
                },
                onClearRoute = {
                    onToggleMenu()
                    onClearRoute()
                },
                onToggleMute = {
                    onToggleMenu()
                    onToggleMute()
                },
            )
        }

        SolidPanel(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 20.dp,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Компактный блок скорости + знак лимита (всегда доступен боковым зрением)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = speedInt.toString(),
                            style = RadarTypography.metric,
                            color = liveSpeedColor,
                            maxLines = 1,
                        )
                        Text(
                            text = RadarFormatting.speedUnit(lang),
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                            maxLines = 1,
                        )
                    }
                    if (limit != null) {
                        SpeedLimitSign(
                            limitKmh = limit,
                            size = 38.dp,
                            isAssumed = telemetry.limitAssumed,
                        )
                    }
                }

                // Сведения о пути: ETA (ArrivalClock) + остаток при ведении, либо дистанция + длительность
                Column(modifier = Modifier.weight(1f)) {
                    if (isGuiding) {
                        val nowSec = System.currentTimeMillis() / 1000.0
                        val etaEpoch = route.arrivalEpochSec
                            ?: ArrivalClock.rounded(ArrivalClock.raw(nowSec, route.remainingSeconds))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = RadarFormatting.clockTime(etaEpoch),
                                style = RadarTypography.title,
                                color = colors.textPrimary,
                                maxLines = 1,
                            )
                            CameraCountPill(
                                count = routeCameraCount,
                                onClick = onOpenRouteCameras,
                            )
                        }
                        Text(
                            text = "${RadarFormatting.duration(route.remainingSeconds, lang)} · ${RadarFormatting.distance(route.remainingMeters, lang)}",
                            style = RadarTypography.body,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        val nowSec = max(clockEpochSec.toDouble(), System.currentTimeMillis() / 1000.0)
                        val elapsedSec = trip.startedAtSec?.let { max(0.0, nowSec - it) } ?: 0.0
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = RadarFormatting.distance(trip.distanceMeters, lang),
                                style = RadarTypography.headline,
                                color = colors.textPrimary,
                                maxLines = 1,
                            )
                            CameraCountPill(
                                count = trip.passedCameras.size,
                                onClick = onToggleMenu,
                            )
                        }
                        Text(
                            text = if (isUz) {
                                "Yoʻlda ${RadarFormatting.duration(elapsedSec, lang)}"
                            } else {
                                "В пути ${RadarFormatting.duration(elapsedSec, lang)}"
                            },
                            style = RadarTypography.body,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Кнопка меню поездки «⋯» (48dp)
                CircleActionButton(
                    onClick = onToggleMenu,
                    containerColor = if (isMenuExpanded) colors.accentFill else colors.quietFill,
                    contentColor = if (isMenuExpanded) Color.White else colors.textPrimary,
                    size = 48.dp,
                ) {
                    MenuDotsIcon(tint = if (isMenuExpanded) Color.White else colors.textPrimary)
                }

                // Кнопка остановки поездки (48dp+, 2-шаговое подтверждение)
                Surface(
                    onClick = {
                        if (stopArmed) {
                            stopArmed = false
                            onStopTrip()
                        } else {
                            stopArmed = true
                        }
                    },
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = if (stopArmed) colors.danger else colors.quietFill,
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = if (stopArmed) 14.dp else 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (stopArmed) {
                            Text(
                                text = if (isUz) "Aniqmi?" else "Точно?",
                                style = RadarTypography.bodyMedium,
                                color = Color.White,
                                maxLines = 1,
                            )
                        } else {
                            StopSquareIcon(tint = colors.danger, size = 18.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraCountPill(
    count: Int,
    onClick: () -> Unit,
) {
    val colors = LocalRadarColors.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        color = colors.quietFill,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            RadarGlyphIcon(glyph = "camera", tint = colors.danger, size = 13.dp)
            Text(
                text = count.toString(),
                style = RadarTypography.caption,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary,
                maxLines = 1,
            )
        }
    }
}

/** Раскрывающаяся панель действий активной поездки. */
@Composable
fun TripMenuPanel(
    hasRoute: Boolean,
    isMutedThisTrip: Boolean,
    routeCameraCount: Int,
    isUz: Boolean,
    onPassengerMode: () -> Unit,
    onAddCamera: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenRouteCameras: () -> Unit,
    onClearRoute: () -> Unit,
    onToggleMute: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    SolidPanel(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 18.dp,
        contentPadding = PaddingValues(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QuietButton(
                    text = if (isUz) "Men yoʻlovchiman" else "Я пассажир",
                    onClick = onPassengerMode,
                    modifier = Modifier.weight(1f),
                )
                QuietButton(
                    text = if (isUz) "Kamera qoʻshish" else "Добавить камеру",
                    onClick = onAddCamera,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (hasRoute) {
                    QuietButton(
                        text = if (isUz) "Yoʻldagi kameralar ($routeCameraCount)" else "Камеры на пути ($routeCameraCount)",
                        onClick = onOpenRouteCameras,
                        modifier = Modifier.weight(1f),
                    )
                    QuietButton(
                        text = if (isUz) "Yoʻnalishni bekor" else "Отменить маршрут",
                        onClick = onClearRoute,
                        textColor = colors.danger,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    QuietButton(
                        text = if (isUz) "Yoʻnalish tuzish" else "Построить маршрут",
                        onClick = onOpenSearch,
                        textColor = colors.accent,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            QuietButton(
                text = if (isMutedThisTrip) {
                    if (isUz) "Ovozni yoqish" else "Включить звук в поездке"
                } else {
                    if (isUz) "Safar oxirigacha ovozsiz" else "Без звука до конца поездки"
                },
                onClick = onToggleMute,
                textColor = if (isMutedThisTrip) colors.accent else colors.textPrimary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

// ==================== 5. IdleDock (спокойный режим) ====================

/**
 * Нижний док в режиме ожидания ([MapMode.IDLE]):
 * поле поиска «Куда едем?», быстрые чипы Дом / Работа / Припаркованная машина,
 * главная жёлтая CTA «Поехать» и быстрые переходы в «Итоги», «Штрафы», «Настройки».
 */
@Composable
fun IdleDock(
    homePlace: SavedPlace?,
    workPlace: SavedPlace?,
    parkedCar: ParkedCar?,
    userPosition: GeoPoint?,
    isUz: Boolean,
    onSearch: () -> Unit,
    onRouteToPlace: (GeoPoint, String) -> Unit,
    onFocusParkedCar: (ParkedCar) -> Unit,
    onClearParkedCar: () -> Unit,
    onStartTrip: () -> Unit,
    onOpenItogi: () -> Unit,
    onOpenFines: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val lang = if (isUz) "uz" else "ru"

    SolidPanel(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 22.dp,
        contentPadding = PaddingValues(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Поисковая строка «Куда едем?»
            Surface(
                onClick = onSearch,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 52.dp),
                shape = RoundedCornerShape(16.dp),
                color = colors.quietFill,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SearchIcon(tint = colors.accent, size = 20.dp)
                    Text(
                        text = if (isUz) "Qayerga boramiz?" else "Куда едем?",
                        style = RadarTypography.headline,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Быстрые чипы: Дом, Работа, Припаркованная машина
            if (homePlace != null || workPlace != null || parkedCar != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (homePlace != null) {
                        val homeLabel = if (isUz) "Uyga" else "Домой"
                        QuickPlaceChip(
                            label = homeLabel,
                            icon = { HomeIcon(tint = colors.accent, size = 16.dp) },
                            onClick = { onRouteToPlace(homePlace.coordinate, homePlace.name.ifBlank { homeLabel }) },
                        )
                    }
                    if (workPlace != null) {
                        val workLabel = if (isUz) "Ishga" else "На работу"
                        QuickPlaceChip(
                            label = workLabel,
                            icon = { WorkIcon(tint = colors.accent, size = 16.dp) },
                            onClick = { onRouteToPlace(workPlace.coordinate, workPlace.name.ifBlank { workLabel }) },
                        )
                    }
                    if (parkedCar != null) {
                        val distText = userPosition?.let {
                            RadarFormatting.distance(GeoMath.fastDistance(it, parkedCar.coordinate), lang)
                        }
                        val carLabel = if (distText != null) {
                            if (isUz) "Mashina · $distText" else "Машина · $distText"
                        } else {
                            if (isUz) "Mashina" else "Машина"
                        }
                        Surface(
                            onClick = { onFocusParkedCar(parkedCar) },
                            modifier = Modifier.defaultMinSize(minHeight = 42.dp),
                            shape = RoundedCornerShape(12.dp),
                            color = colors.quietFill,
                            border = BorderStroke(1.dp, colors.hairline),
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                RadarGlyphIcon(glyph = "parkedCar", tint = colors.accent, size = 16.dp)
                                Text(
                                    text = carLabel,
                                    style = RadarTypography.bodyMedium,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                )
                                Text(
                                    text = "✕",
                                    style = RadarTypography.caption,
                                    color = colors.textTertiary,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .clickable(onClick = onClearParkedCar)
                                        .padding(6.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Нижний ряд: жёлтая CTA «Поехать» + Итоги / Штрафы / Настройки
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PrimaryButton(
                    text = if (isUz) "Ketdik" else "Поехать",
                    onClick = onStartTrip,
                    modifier = Modifier.weight(1.35f),
                )
                DockNavButton(
                    label = if (isUz) "Natija" else "Итоги",
                    onClick = onOpenItogi,
                    icon = { StatsIcon(tint = colors.textPrimary, size = 18.dp) },
                )
                DockNavButton(
                    label = if (isUz) "Jarima" else "Штрафы",
                    onClick = onOpenFines,
                    icon = { FinesIcon(tint = colors.danger, size = 18.dp) },
                )
                DockNavButton(
                    label = if (isUz) "Sozlama" else "Настройки",
                    onClick = onOpenSettings,
                    icon = { SettingsIcon(tint = colors.textPrimary, size = 18.dp) },
                )
            }
        }
    }
}

@Composable
private fun QuickPlaceChip(
    label: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    val colors = LocalRadarColors.current
    Surface(
        onClick = onClick,
        modifier = Modifier.defaultMinSize(minHeight = 42.dp),
        shape = RoundedCornerShape(12.dp),
        color = colors.quietFill,
        border = BorderStroke(1.dp, colors.hairline),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            icon()
            Text(
                text = label,
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun DockNavButton(
    label: String,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    val colors = LocalRadarColors.current
    Surface(
        onClick = onClick,
        modifier = Modifier.defaultMinSize(minWidth = 54.dp, minHeight = 52.dp),
        shape = RoundedCornerShape(14.dp),
        color = colors.quietFill,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            icon()
            Spacer(Modifier.height(2.dp))
            Text(
                text = label,
                style = RadarTypography.caption.copy(fontSize = 11.sp),
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ==================== 6. RoutePanel (режим выбора маршрута CHOOSING) ====================

/**
 * Панель выбора маршрута (`NavigationFlow.Phase.CHOOSING`):
 * заголовок цели, альтернативы (время + дистанция + камеры), «Камеры на пути», отмена и CTA «Поехали!».
 */
@Composable
fun RoutePanel(
    destinationLabel: String?,
    alternatives: List<RouteOption>,
    selectedIndex: Int,
    cameraCounts: List<Int>,
    isOffline: Boolean,
    isUz: Boolean,
    onSelectAlternative: (Int) -> Unit,
    onOpenRouteCameras: () -> Unit,
    onCancel: () -> Unit,
    onStartGuidance: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val lang = if (isUz) "uz" else "ru"
    val selectedCameras = cameraCounts.getOrElse(selectedIndex) { 0 }

    SolidPanel(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 22.dp,
        contentPadding = PaddingValues(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = destinationLabel?.takeIf { it.isNotBlank() }
                            ?: if (isUz) "Tanlangan manzil" else "Выбранная точка",
                        style = RadarTypography.headline,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isOffline) {
                        Text(
                            text = if (isUz) "Oflayn marshrut (tarmoqsiz)" else "Оффлайн-маршрут (без сети)",
                            style = RadarTypography.caption,
                            color = colors.warning,
                            maxLines = 1,
                        )
                    }
                }
                CircleActionButton(
                    onClick = onCancel,
                    containerColor = colors.quietFill,
                    size = 44.dp,
                ) {
                    Text("✕", color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            }

            // Чипы альтернативных маршрутов
            if (alternatives.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    alternatives.forEachIndexed { idx, opt ->
                        val selected = idx == selectedIndex
                        val camCount = cameraCounts.getOrElse(idx) { 0 }
                        Surface(
                            onClick = { onSelectAlternative(idx) },
                            modifier = Modifier.defaultMinSize(minWidth = 112.dp, minHeight = 56.dp),
                            shape = RoundedCornerShape(14.dp),
                            color = if (selected) colors.accentFill else colors.quietFill,
                            border = if (selected) null else BorderStroke(1.dp, colors.hairline),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = RadarFormatting.duration(opt.durationSeconds, lang),
                                    style = RadarTypography.headline,
                                    color = if (selected) Color.White else colors.textPrimary,
                                    maxLines = 1,
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = RadarFormatting.distance(opt.distanceMeters, lang),
                                        style = RadarTypography.caption,
                                        color = if (selected) Color.White.copy(alpha = 0.85f) else colors.textSecondary,
                                        maxLines = 1,
                                    )
                                    Text(
                                        text = "·",
                                        style = RadarTypography.caption,
                                        color = if (selected) Color.White.copy(alpha = 0.7f) else colors.textTertiary,
                                    )
                                    RadarGlyphIcon(
                                        glyph = "camera",
                                        tint = if (selected) Color.White else colors.danger,
                                        size = 12.dp,
                                    )
                                    Text(
                                        text = camCount.toString(),
                                        style = RadarTypography.caption,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (selected) Color.White else colors.textPrimary,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Нижний ряд: «Камеры на пути» + главная жёлтая CTA «Поехали!»
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                QuietButton(
                    text = if (isUz) "Kameralar ($selectedCameras)" else "Камеры на пути ($selectedCameras)",
                    onClick = onOpenRouteCameras,
                    enabled = selectedCameras >= HudConst.ROUTE_CAMERA_MIN_LIST_BADGE,
                    modifier = Modifier.weight(1f),
                )
                PrimaryButton(
                    text = if (isUz) "Kettik!" else "Поехали!",
                    onClick = onStartGuidance,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

// ==================== 7. Карточки RoadPrompt: Undo / Arrival / TripEnd ====================

/** 8-секундная карточка «Отметка отправлена · Отменить». */
@Composable
fun UndoReportCard(
    isUz: Boolean,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    var progress by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(Unit) {
        val totalMs = DrivingForegroundService.UNDO_REPORT_WINDOW_MS.toFloat().coerceAtLeast(1f)
        val started = System.currentTimeMillis()
        while (true) {
            val elapsed = (System.currentTimeMillis() - started).toFloat()
            progress = ((totalMs - elapsed) / totalMs).coerceIn(0f, 1f)
            if (progress <= 0f) break
            delay(HudConst.PROGRESS_TICK_MS)
        }
    }

    SolidPanel(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 18.dp,
        contentPadding = PaddingValues(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isUz) "Belgi yuborildi" else "Отметка отправлена",
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                )
                Text(
                    text = if (isUz) "Yaqindagi haydovchilar koʻradi" else "Увидят водители поблизости",
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
            }
            QuietButton(
                text = if (isUz) "Bekor qilish" else "Отменить",
                onClick = onUndo,
                textColor = colors.danger,
            )
        }
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp)),
            color = colors.accent,
            trackColor = colors.quietFill,
        )
    }
}

/** Карточка прибытия «Вы на месте!». */
@Composable
fun ArrivalCard(
    destinationLabel: String?,
    isTripActive: Boolean,
    isUz: Boolean,
    onFinishRoute: () -> Unit,
    onStopTrip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    SolidPanel(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 18.dp,
        contentPadding = PaddingValues(16.dp),
    ) {
        Text(
            text = if (isUz) "Manzilga yetdingiz!" else "Вы на месте!",
            style = RadarTypography.headline,
            color = colors.success,
        )
        if (!destinationLabel.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = destinationLabel,
                style = RadarTypography.body,
                color = colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            QuietButton(
                text = if (isUz) "Yopish" else "Закрыть",
                onClick = onFinishRoute,
                modifier = Modifier.weight(1f),
            )
            if (isTripActive) {
                SecondaryButton(
                    text = if (isUz) "Safarni tugatish" else "Завершить поездку",
                    onClick = onStopTrip,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** Карточка сохранённой поездки с вердиктом, баллом и переходом в детали. */
@Composable
fun TripEndCard(
    trip: TripRecord,
    isUz: Boolean,
    onOpenDetail: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val lang = if (isUz) "uz" else "ru"
    val (verdictLabel, verdictColor) = when (val v = trip.verdict) {
        is TripRecord.Verdict.Risk -> (
            if (isUz) "Jarima xavfi: ${RadarFormatting.money(v.sum, lang)}"
            else "Риск штрафов: ${RadarFormatting.money(v.sum, lang)}"
            ) to colors.danger
        is TripRecord.Verdict.Overspeed -> (
            if (isUz) "Tezlik oshdi: ${v.count}" else "Превышений: ${v.count}"
            ) to colors.danger
        is TripRecord.Verdict.Edge -> (
            if (isUz) "Chegarada: ${v.count}" else "На грани: ${v.count}"
            ) to colors.warning
        TripRecord.Verdict.Clean -> (
            if (isUz) "Barcha kameralar limitda" else "Все камеры в лимите"
            ) to colors.success
        TripRecord.Verdict.UnknownLimits -> (
            if (isUz) "Kameralar: ${trip.camerasPassed}" else "Камер пройдено: ${trip.camerasPassed}"
            ) to colors.textSecondary
        TripRecord.Verdict.NoCameras -> (
            if (isUz) "Yoʻlda kameralar uchramadi" else "Без камер на пути"
            ) to colors.success
    }

    SolidPanel(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 18.dp,
        contentPadding = PaddingValues(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isUz) "Safar saqlandi" else "Поездка сохранена",
                    style = RadarTypography.headline,
                    color = colors.textPrimary,
                )
                Text(
                    text = verdictLabel,
                    style = RadarTypography.bodyMedium,
                    color = verdictColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            trip.score?.let { score ->
                val rounded = score.roundToInt()
                val scoreTint = when {
                    rounded >= 85 -> colors.success
                    rounded >= 65 -> colors.warning
                    else -> colors.danger
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = scoreTint.copy(alpha = 0.14f),
                ) {
                    Text(
                        text = "$rounded/100",
                        style = RadarTypography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = scoreTint,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "${RadarFormatting.distance(trip.distanceMeters, lang)} · ${RadarFormatting.duration(trip.duration, lang)} · ${
                if (isUz) "kameralar: ${trip.camerasPassed}" else "камер: ${trip.camerasPassed}"
            }",
            style = RadarTypography.caption,
            color = colors.textSecondary,
        )
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            QuietButton(
                text = if (isUz) "Yopish" else "Закрыть",
                onClick = onDismiss,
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

// ==================== 8. ReportRadarPromptSheet (быстрый выбор типа с 3с авто-отправкой) ====================

/**
 * Всплывающая панель выбора типа мобильной отметки («Радар!»).
 * Без выбора через 3 секунды автоматически отправляет «Треногу» (`"tripod"`).
 */
@Composable
fun ReportRadarPromptSheet(
    isUz: Boolean,
    onSubmitType: (String) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    var progress by remember { mutableFloatStateOf(1f) }

    LaunchedEffect(Unit) {
        val totalMs = HudConst.REPORT_AUTO_SUBMIT_MS.toFloat()
        val started = System.currentTimeMillis()
        while (true) {
            val elapsed = (System.currentTimeMillis() - started).toFloat()
            progress = ((totalMs - elapsed) / totalMs).coerceIn(0f, 1f)
            if (progress <= 0f) {
                onSubmitType("tripod")
                break
            }
            delay(HudConst.PROGRESS_TICK_MS)
        }
    }

    SolidPanel(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
        contentPadding = PaddingValues(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isUz) "Yoʻlda nima bor?" else "Что на дороге?",
                    style = RadarTypography.headline,
                    color = colors.textPrimary,
                )
                Text(
                    text = if (isUz) "3 soniyadan keyin — uchoyoq radar" else "Через 3 сек отправится «Тренога»",
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
            }
            CircleActionButton(
                onClick = onCancel,
                containerColor = colors.quietFill,
                size = 44.dp,
            ) {
                Text("✕", color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp)),
            color = colors.danger,
            trackColor = colors.quietFill,
        )
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ReportTypeTile(
                type = CameraType.Tripod,
                label = if (isUz) "Uchoyoq" else "Тренога",
                highlighted = true,
                onClick = { onSubmitType("tripod") },
                modifier = Modifier.weight(1f),
            )
            ReportTypeTile(
                type = CameraType.MobileRadar,
                label = if (isUz) "Radar" else "Радар",
                highlighted = false,
                onClick = { onSubmitType("radar") },
                modifier = Modifier.weight(1f),
            )
            ReportTypeTile(
                type = CameraType.DpsPost,
                label = if (isUz) "YPX" else "Пост ДПС",
                highlighted = false,
                onClick = { onSubmitType("post") },
                modifier = Modifier.weight(1f),
            )
            ReportTypeTile(
                type = CameraType.Accident,
                label = if (isUz) "YTH" else "ДТП",
                highlighted = false,
                onClick = { onSubmitType("accident") },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun ReportTypeTile(
    type: CameraType,
    label: String,
    highlighted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Surface(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = 76.dp),
        shape = RoundedCornerShape(14.dp),
        color = if (highlighted) colors.danger.copy(alpha = 0.14f) else colors.quietFill,
        border = BorderStroke(
            width = if (highlighted) 1.5.dp else 1.dp,
            color = if (highlighted) colors.danger else colors.hairline,
        ),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            CameraCoinIcon(type = type, size = 32.dp)
            Spacer(Modifier.height(6.dp))
            Text(
                text = label,
                style = RadarTypography.caption,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ==================== 9. AddPointCrosshairOverlay (выбор точки / своя камера) ====================

/**
 * Прицел в центре экрана и нижняя панель подтверждения для выбора места или добавления своей камеры.
 * Чтение `mapController.cameraPosition` изолировано внутри листа координат.
 */
@Composable
fun AddPointCrosshairOverlay(
    mapController: RadarMapController,
    isCustomCamera: Boolean,
    isUz: Boolean,
    onConfirmPlace: (GeoPoint) -> Unit,
    onConfirmCamera: (GeoPoint, CameraType) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    var selectedCameraType by remember { mutableStateOf<CameraType>(CameraType.StationaryCamera) }

    Box(modifier = modifier.fillMaxSize()) {
        // Прицел строго по центру карты
        Box(
            modifier = Modifier.align(Alignment.Center),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(48.dp)) {
                val cx = size.width * 0.5f
                val cy = size.height * 0.5f
                val accent = if (isCustomCamera) colors.danger else colors.accent
                drawCircle(color = Color.White, radius = 16.dp.toPx(), center = Offset(cx, cy))
                drawCircle(
                    color = accent,
                    radius = 16.dp.toPx(),
                    center = Offset(cx, cy),
                    style = Stroke(width = 3.dp.toPx()),
                )
                drawCircle(color = accent, radius = 4.dp.toPx(), center = Offset(cx, cy))
                drawLine(accent, Offset(cx, 0f), Offset(cx, 7.dp.toPx()), 2.5.dp.toPx(), StrokeCap.Round)
                drawLine(accent, Offset(cx, size.height - 7.dp.toPx()), Offset(cx, size.height), 2.5.dp.toPx(), StrokeCap.Round)
                drawLine(accent, Offset(0f, cy), Offset(7.dp.toPx(), cy), 2.5.dp.toPx(), StrokeCap.Round)
                drawLine(accent, Offset(size.width - 7.dp.toPx(), cy), Offset(size.width, cy), 2.5.dp.toPx(), StrokeCap.Round)
            }
        }

        // Нижняя панель выбора точки (MapPointBar)
        SolidPanel(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            cornerRadius = 22.dp,
            contentPadding = PaddingValues(16.dp),
        ) {
            Text(
                text = if (isCustomCamera) {
                    if (isUz) "Kamerani xaritaga joylashtiring" else "Укажите точку камеры"
                } else {
                    if (isUz) "Xaritadan joyni tanlang" else "Выберите точку на карте"
                },
                style = RadarTypography.headline,
                color = colors.textPrimary,
            )
            Spacer(Modifier.height(4.dp))
            CrosshairCoordinateLeaf(mapController = mapController)

            if (isCustomCamera) {
                Spacer(Modifier.height(10.dp))
                val choices = remember {
                    listOf(
                        CameraType.StationaryCamera,
                        CameraType.StationaryRadar,
                        CameraType.Tripod,
                        CameraType.DpsPost,
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val lang = if (isUz) "uz" else "ru"
                    for (t in choices) {
                        ChoiceChipPill(
                            label = RadarFormatting.cameraTypeTitle(t, lang),
                            selected = selectedCameraType == t,
                            onClick = { selectedCameraType = t },
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            HorizontalDivider(color = colors.hairline)
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                QuietButton(
                    text = if (isUz) "Bekor qilish" else "Отмена",
                    onClick = onCancel,
                    modifier = Modifier.weight(1f),
                )
                PrimaryButton(
                    text = if (isUz) "Tasdiqlash" else "Подтвердить",
                    onClick = {
                        val center = mapController.cameraPosition.value.center
                        if (isCustomCamera) {
                            onConfirmCamera(center, selectedCameraType)
                        } else {
                            onConfirmPlace(center)
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun CrosshairCoordinateLeaf(mapController: RadarMapController) {
    val colors = LocalRadarColors.current
    val cam by mapController.cameraPosition.collectAsState()
    Text(
        text = String.format(Locale.US, "%.5f, %.5f", cam.center.lat, cam.center.lon),
        style = RadarTypography.caption,
        color = colors.textSecondary,
        maxLines = 1,
    )
}
