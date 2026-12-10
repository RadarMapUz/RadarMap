package uz.radarmap.feature.map

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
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
import uz.radarmap.data.AppSettingsState
import uz.radarmap.data.VehicleEnergy
import uz.radarmap.data.VoiceMode
import uz.radarmap.designsystem.CameraCoinIcon
import uz.radarmap.designsystem.CloseButton
import uz.radarmap.designsystem.EmptyState
import uz.radarmap.designsystem.GroupTitle
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.MapSurface
import uz.radarmap.designsystem.PillButton
import uz.radarmap.designsystem.PillButtonStyle
import uz.radarmap.designsystem.PrimaryButton
import uz.radarmap.designsystem.QuietButton
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSegmentedControl
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RowDivider
import uz.radarmap.designsystem.RowGroup
import uz.radarmap.designsystem.RowItem
import uz.radarmap.designsystem.SecondaryButton
import uz.radarmap.designsystem.SettingsToggleRow
import uz.radarmap.designsystem.SheetHeader
import uz.radarmap.designsystem.StatCard
import uz.radarmap.designsystem.TrafficColors
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CameraType
import uz.radarmap.domain.DriveCamera
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.location.LocationEngine
import uz.radarmap.map.MapCameraSnapshot
import uz.radarmap.map.RadarMapController
import java.util.Locale

private const val NEARBY_CAMERAS_LIMIT = 25
private const val POPOVER_IDLE_CLOSE_MS = 8_000L
private const val PARKED_SPEED_KMH = 20.0

// ==================== 1. Поповер «Ещё» (TripMenuPanel, открывается кнопкой ⋯) ====================

internal enum class TripMenuAction {
    LAYERS,
    SEARCH,
    MY_PLACES,
    NEARBY_STOPS,
    CAMERAS,
    SHARE,
    PAUSE_FAMILY,
    START_TRIP,
    ITOGI,
    FINES,
    ADD_CAMERA,
    SETTINGS,
}

private data class TripMenuRowModel(
    val action: TripMenuAction,
    val title: String,
    val icon: String,
    val tone: IconTone,
    val enabled: Boolean = true,
    val hint: String? = null,
)

/**
 * Поповер меню «Ещё» (1:1 с `TripMenuPanel.swift` + `TripMenuSlots.swift`):
 * якорится над нижними панелями, вертикальные строки `44dp` `RowItem` со стилем D (`IconTone`),
 * фиксирует снимок раскладки при открытии (`openedParked` / `openedRow`) и автозакрывается через 8 с.
 */
@Composable
internal fun TripMenuPopoverHost(
    locationEngine: LocationEngine,
    isTripActive: Boolean,
    hasRoute: Boolean,
    searchOnScreen: Boolean,
    vehicleEnergy: VehicleEnergy,
    isUz: Boolean,
    maxHeight: Dp,
    onAction: (TripMenuAction) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    tripDestinationsVisible: Boolean = false,
    familySharingActive: Boolean = false,
    parkedOverride: Boolean? = null,
) {
    // Снимок состояния при открытии меню (TripMenuSlots.Opened): строки не прыгают под пальцем
    val initialSpeed = remember { locationEngine.telemetry.value.speedKmh }
    val openedParked = remember { !isTripActive || (parkedOverride ?: (initialSpeed < PARKED_SPEED_KMH)) }
    val openedRow = remember { tripDestinationsVisible }

    val underLeaveFlow = remember(locationEngine) {
        locationEngine.telemetry.map { it.speedKmh < AppConfig.VOICE_MIN_SPEED_KMH }.distinctUntilChanged()
    }
    val underLeave by underLeaveFlow.collectAsStateWithLifecycle(
        initialValue = initialSpeed < AppConfig.VOICE_MIN_SPEED_KMH,
    )
    val latestOnClose by rememberUpdatedState(onClose)

    val parkedSection = !isTripActive || (openedParked && underLeave)
    val effectiveSearchOnScreen = searchOnScreen || openedRow
    val placesMoved = openedRow && parkedSection

    // Автозакрытие через 8 секунд простоя
    LaunchedEffect(parkedSection, hasRoute, isTripActive) {
        delay(POPOVER_IDLE_CLOSE_MS)
        latestOnClose()
    }

    val (stopLabel, stopIcon) = nearbyStopMenuLabelAndIcon(vehicleEnergy, isUz)
    val stopTone = remember(vehicleEnergy) { IconTone.ofFuel(vehicleEnergy.name) }
    val familyPauseActive = familySharingActive && isTripActive
    val rows = remember(
        isTripActive,
        hasRoute,
        effectiveSearchOnScreen,
        placesMoved,
        parkedSection,
        familyPauseActive,
        stopLabel,
        stopIcon,
        stopTone,
        isUz,
    ) {
        buildList {
            add(TripMenuRowModel(TripMenuAction.LAYERS, if (isUz) "Qatlamlar" else "Слои", "layers", IconTone.MAP))
            if (effectiveSearchOnScreen) {
                add(TripMenuRowModel(TripMenuAction.SETTINGS, if (isUz) "Sozlamalar" else "Настройки", "settings", IconTone.SYSTEM))
            } else {
                add(TripMenuRowModel(TripMenuAction.SEARCH, if (isUz) "Qidiruv" else "Поиск", "search", IconTone.ROUTE))
            }
            if (placesMoved) {
                add(TripMenuRowModel(TripMenuAction.ITOGI, if (isUz) "Natijalar" else "Итоги", "chart", IconTone.TRIP))
            } else {
                add(TripMenuRowModel(TripMenuAction.MY_PLACES, if (isUz) "Mening joylarim" else "Мои места", "star", IconTone.MONEY))
            }
            add(TripMenuRowModel(TripMenuAction.NEARBY_STOPS, stopLabel, stopIcon, stopTone))
            add(
                TripMenuRowModel(
                    action = TripMenuAction.CAMERAS,
                    title = if (hasRoute) {
                        if (isUz) "Yoʻldagi kameralar" else "Камеры на маршруте"
                    } else {
                        if (isUz) "Yaqin kameralar" else "Ближайшие камеры"
                    },
                    icon = "camera",
                    tone = IconTone.CAMERA,
                ),
            )
            if (familyPauseActive && !hasRoute) {
                add(
                    TripMenuRowModel(
                        action = TripMenuAction.PAUSE_FAMILY,
                        title = if (isUz) "Yaqinlar uchun pauza" else "Пауза для близких",
                        icon = "eyeSlash",
                        tone = IconTone.SYSTEM,
                    ),
                )
            } else {
                add(
                    TripMenuRowModel(
                        action = TripMenuAction.SHARE,
                        title = if (isUz) "Ulashish" else "Поделиться",
                        icon = "share",
                        tone = IconTone.ROUTE,
                        enabled = hasRoute,
                        hint = if (hasRoute) null else (if (isUz) "Yoʻnalish kerak" else "Нужен маршрут"),
                    ),
                )
                if (familyPauseActive) {
                    add(
                        TripMenuRowModel(
                            action = TripMenuAction.PAUSE_FAMILY,
                            title = if (isUz) "Yaqinlar uchun pauza" else "Пауза для близких",
                            icon = "eyeSlash",
                            tone = IconTone.SYSTEM,
                        ),
                    )
                }
            }
            if (parkedSection) {
                if (!isTripActive) {
                    add(TripMenuRowModel(TripMenuAction.START_TRIP, if (isUz) "Safarni boshlash" else "Начать поездку", "play", IconTone.TRIP))
                }
                if (!placesMoved) {
                    add(TripMenuRowModel(TripMenuAction.ITOGI, if (isUz) "Natijalar" else "Итоги", "chart", IconTone.TRIP))
                }
                add(TripMenuRowModel(TripMenuAction.FINES, if (isUz) "Jarimalar" else "Штрафы", "doc", IconTone.MONEY))
                add(TripMenuRowModel(TripMenuAction.ADD_CAMERA, if (isUz) "Kamera qoʻshish" else "Добавить камеру", "plusViewfinder", IconTone.CAMERA))
                if (!effectiveSearchOnScreen) {
                    add(TripMenuRowModel(TripMenuAction.SETTINGS, if (isUz) "Sozlamalar" else "Настройки", "settings", IconTone.SYSTEM))
                }
            }
        }
    }

    val colors = LocalRadarColors.current
    MapSurface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = maxHeight),
        cornerRadius = RadarRadius.panel,
        contentPadding = PaddingValues(top = 4.dp, bottom = 6.dp),
    ) {
        // Шапка поповера «Ещё» + CloseButton
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (isUz) "Yana" else "Ещё",
                style = RadarTypography.captionSemibold,
                color = colors.textSecondary,
                modifier = Modifier.weight(1f),
            )
            CloseButton(onClick = onClose)
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            rows.forEachIndexed { idx, row ->
                if (idx > 0) {
                    RowDivider(insetStart = 58.dp)
                }
                Box(modifier = Modifier.alpha(if (row.enabled) 1f else 0.45f)) {
                    RowItem(
                        title = row.title,
                        subtitle = row.hint,
                        icon = row.icon,
                        iconTone = row.tone,
                        showChevron = false,
                        onClick = if (row.enabled) ({ onAction(row.action) }) else null,
                    )
                }
            }
        }
    }
}

// ==================== 2. Поповер «Оповещения» (QuickTogglesBar) ====================

/**
 * Поповер быстрых тумблеров «Оповещения» (1:1 с `QuickTogglesBar.swift`):
 * открывается нажатием на `SpeedHUDView` или долгим нажатием на кнопку звука;
 * якорится на `10dp` ниже `topPanels`, автозакрытие через 8 с без касаний.
 */
@Composable
internal fun QuickTogglesBar(
    appState: AppSettingsState,
    isTripActive: Boolean,
    isMuted: Boolean,
    isUz: Boolean,
    onToggleMute: () -> Unit,
    onSelectVoiceMode: (VoiceMode) -> Unit,
    onToggleBeep: (Boolean) -> Unit,
    onToggleHaptics: (Boolean) -> Unit,
    onMarkPassenger: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val latestOnClose by rememberUpdatedState(onClose)

    // Перезапускаем 8-секундный таймер простоя при любом изменении тумблеров
    LaunchedEffect(isMuted, appState.voiceMode, appState.beepEnabled, appState.hapticsEnabled) {
        delay(POPOVER_IDLE_CLOSE_MS)
        latestOnClose()
    }

    val voiceModes = remember { listOf(VoiceMode.OFF, VoiceMode.SMART, VoiceMode.ALWAYS) }
    val voiceLabels = remember(isUz) { voiceModes.map { voiceModeTitle(it, isUz) } }
    val selectedVoiceIdx = voiceModes.indexOf(appState.voiceMode).coerceAtLeast(0)

    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.panel,
        contentPadding = PaddingValues(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Шапка «Оповещения» + CloseButton
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (isUz) "Ogohlantirishlar" else "Оповещения",
                    style = RadarTypography.captionSemibold,
                    color = colors.textSecondary,
                    modifier = Modifier.weight(1f),
                )
                CloseButton(onClick = onClose)
            }

            // Полноширинная капсула звука
            val muteLabel = when {
                isMuted -> if (isUz) "Ovozni yoqish" else "Включить звук"
                isTripActive -> if (isUz) "Safar oxirigacha ovozsiz" else "Без звука до конца поездки"
                else -> if (isUz) "Ovozsiz" else "Без звука"
            }
            PillButton(
                text = muteLabel,
                icon = if (isMuted) "speakerOn" else "speakerOff",
                style = if (isMuted) PillButtonStyle.ACCENT else PillButtonStyle.QUIET,
                onClick = onToggleMute,
                modifier = Modifier.fillMaxWidth(),
            )

            // 3-позиционный RadarSegmentedControl для VoiceMode + пояснение
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                RadarSegmentedControl(
                    options = voiceLabels,
                    selectedIndex = selectedVoiceIdx,
                    onSelect = { idx -> onSelectVoiceMode(voiceModes[idx]) },
                )
                Text(
                    text = voiceModeDetail(appState.voiceMode, isUz),
                    style = RadarTypography.caption,
                    color = colors.textTertiary,
                )
            }

            // Переключатели «Сигнал у камеры» и «Вибрация»
            Column(modifier = Modifier.fillMaxWidth()) {
                PopoverSwitchRow(
                    icon = "bell",
                    title = if (isUz) "Kamera yonida signal" else "Сигнал у камеры",
                    checked = appState.beepEnabled,
                    onCheckedChange = onToggleBeep,
                )
                HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
                PopoverSwitchRow(
                    icon = "bellBadge",
                    title = if (isUz) "Tebranish" else "Вибрация",
                    checked = appState.hapticsEnabled,
                    onCheckedChange = onToggleHaptics,
                )
            }

            if (appState.voiceMode == VoiceMode.OFF && !appState.beepEnabled && !appState.hapticsEnabled) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RadarUiIcon(name = "infoCircle", tint = colors.warning, size = 16.dp)
                    Text(
                        text = if (isUz) "Kameralar faqat ekranda koʻrinadi" else "У камер — только экран",
                        style = RadarTypography.bodyMediumRegular,
                        color = colors.warning,
                    )
                }
            }

            // В активной поездке — «Я пассажир — завершить без записи»
            if (isTripActive) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    QuietButton(
                        text = if (isUz) "Men yoʻlovchiman — yozmasdan tugatish" else "Я пассажир — завершить без записи",
                        destructive = true,
                        onClick = {
                            onMarkPassenger()
                            onClose()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = if (isUz) "Safar saqlanmaydi" else "Поездка не сохранится",
                        style = RadarTypography.caption,
                        color = colors.textTertiary,
                    )
                }
            }
        }
    }
}

@Composable
private fun PopoverSwitchRow(
    icon: String,
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = LocalRadarColors.current
    val haptic = LocalHapticFeedback.current
    val uncheckedTrack = if (colors.isDaylight) Color(0xFFDCE0E5) else Color(0xFF39393D)
    val uncheckedBorder = if (colors.isDaylight) Color(0x1F000000) else Color(0x29FFFFFF)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RadarRadius.controlSize)
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(!checked)
            }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RadarUiIcon(name = icon, tint = colors.textSecondary, size = 18.dp)
        Text(
            text = title,
            style = RadarTypography.body,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = { next ->
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(next)
            },
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = colors.accentFill,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = uncheckedTrack,
                uncheckedBorderColor = uncheckedBorder,
            ),
        )
    }
}

// ==================== 3. Встроенные нижние бары: MapPointBar + ReportPickerBar ====================

/**
 * Встроенная нижняя панель долгого нажатия по карте (1:1 с `MapPointBar.swift`):
 * НЕ модальный шит, БЕЗ сырых координат широты/долготы!
 */
@Composable
internal fun MapPointBar(
    point: GeoPoint,
    title: String?,
    userPosition: GeoPoint?,
    inGuidingTrip: Boolean,
    isUz: Boolean,
    onRouteHere: () -> Unit,
    onAddStop: (() -> Unit)?,
    onRadarHere: () -> Unit,
    onOwnCamera: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val lang = if (isUz) "uz" else "ru"
    val distText = userPosition?.let {
        val d = RadarFormatting.distance(GeoMath.fastDistance(it, point), lang)
        if (isUz) "sizdan $d" else "$d от вас"
    }

    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.panel,
        contentPadding = PaddingValues(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = title?.takeIf { it.isNotBlank() }
                            ?: if (isUz) "Xaritadagi nuqta" else "Точка на карте",
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (distText != null) {
                        Text(
                            text = distText,
                            style = RadarTypography.captionMedium,
                            color = colors.textSecondary,
                            maxLines = 1,
                        )
                    }
                }
                CloseButton(onClick = onCancel)
            }

            if (inGuidingTrip && onAddStop != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MapPointDualButton(
                        text = if (isUz) "Yoʻl-yoʻlakay" else "По пути",
                        onClick = onAddStop,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                    MapPointDualButton(
                        text = if (isUz) "Yangi yoʻnalish" else "Новый маршрут",
                        onClick = onRouteHere,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                }
            } else {
                PrimaryButton(
                    text = if (isUz) "Bu yerga yoʻnalish" else "Маршрут сюда",
                    icon = "routeArrow",
                    onClick = onRouteHere,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PointActionTile(
                    icon = "reportTriangle",
                    label = if (isUz) "Radar!" else "Радар!",
                    onClick = onRadarHere,
                    modifier = Modifier.weight(1f),
                )
                PointActionTile(
                    icon = "scope",
                    label = if (isUz) "Oʻz kameram" else "Своя камера",
                    onClick = onOwnCamera,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun MapPointDualButton(
    text: String,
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
        modifier = modifier.defaultMinSize(minHeight = 50.dp),
        shape = RoundedCornerShape(RadarRadius.medium),
        color = colors.surface,
        contentColor = colors.accent,
        border = BorderStroke(1.dp, colors.stroke),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                style = RadarTypography.bodyMedium.copy(
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = colors.accent,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PointActionTile(
    icon: String,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Surface(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = RadarRadius.controlSize),
        shape = RoundedCornerShape(RadarRadius.small),
        color = colors.quietFill,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadarUiIcon(name = icon, tint = colors.textPrimary, size = 16.dp)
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

/** Встроенный пикер типа отметки для точки долгого нажатия (1:1 с `ReportPickerBar`). */
@Composable
internal fun ReportPickerBar(
    isUz: Boolean,
    onPickType: (String) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val items = remember(isUz) {
        listOf(
            Triple("tripod", CameraType.Tripod, if (isUz) "Uchoyoq" else "Тренога"),
            Triple("post", CameraType.DpsPost, if (isUz) "YPX posti" else "Пост ДПС"),
            Triple("accident", CameraType.Accident, if (isUz) "YTH" else "ДТП"),
            Triple("radar", CameraType.MobileRadar, if (isUz) "Radar" else "Радар"),
        )
    }

    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.panel,
        contentPadding = PaddingValues(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RadarUiIcon(name = "reportTriangle", tint = colors.textPrimary, size = 16.dp)
                Text(
                    text = if (isUz) "Bu yerda nimani belgilaymiz?" else "Что отметить здесь?",
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                CloseButton(onClick = onCancel)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for ((wire, type, label) in items) {
                    Surface(
                        onClick = { onPickType(wire) },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 68.dp),
                        shape = RoundedCornerShape(RadarRadius.small),
                        color = colors.quietFill,
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 2.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
                        ) {
                            CameraCoinIcon(type = type, size = 30.dp)
                            Text(
                                text = label,
                                style = RadarTypography.captionSemibold.copy(
                                    fontSize = 11.sp,
                                    lineHeight = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = colors.textPrimary,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

// ==================== 4. AddCameraBar + синий прицел строго по центру видимой карты ====================

private enum class AddPointOption(val cameraType: CameraType, val isTripod: Boolean) {
    SPEED_CAMERA(CameraType.StationaryRadar, false),
    SIGNAL_CAMERA(CameraType.StationaryCamera, false),
    TRIPOD(CameraType.Tripod, true),
}

/**
 * Прицел выбора точки / добавления своей камеры (1:1 с `AddCameraBar.swift` + `AddPointCrosshair`):
 * - Синий прицел строго по центру ВИДИМОЙ области карты НАД нижней панелью (измеряет высоту панели!).
 * - БЕЗ сырых координат широты/долготы!
 */
@Composable
internal fun AddPointCrosshairOverlay(
    mapController: RadarMapController,
    isCustomCamera: Boolean,
    isUz: Boolean,
    onConfirmPlace: (GeoPoint) -> Unit,
    onConfirmCamera: (GeoPoint, CameraType, String) -> Unit,
    onReportTripodAt: (GeoPoint) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    var overlayHeightPx by remember { mutableIntStateOf(0) }
    var barHeightPx by remember { mutableIntStateOf(0) }
    val overlayHeightDp = with(density) { overlayHeightPx.toDp() }
    val barHeightDp = with(density) { barHeightPx.toDp() }

    fun currentAimCoordinate(): GeoPoint = resolveCrosshairCoordinate(
        snap = mapController.cameraPosition.value,
        overlayHeightDp = overlayHeightDp.value.toDouble(),
        barHeightDp = barHeightDp.value.toDouble(),
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { overlayHeightPx = it.height },
    ) {
        // Синий прицел строго по центру видимого окна карты НАД панелью
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = barHeightDp),
            contentAlignment = Alignment.Center,
        ) {
            BlueMapCrosshair()
        }

        // Нижняя панель выбора (учитывает клавиатуру через imePadding)
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .onSizeChanged { barHeightPx = it.height }
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            if (isCustomCamera) {
                AddCameraBar(
                    isUz = isUz,
                    onCancel = onCancel,
                    onConfirm = { option, name ->
                        val aim = currentAimCoordinate()
                        if (option.isTripod) {
                            onReportTripodAt(aim)
                        } else {
                            onConfirmCamera(aim, option.cameraType, name.trim())
                        }
                    },
                )
            } else {
                PickPlaceBar(
                    isUz = isUz,
                    onCancel = onCancel,
                    onConfirm = { onConfirmPlace(currentAimCoordinate()) },
                )
            }
        }
    }
}

/**
 * Вычисляет точную географическую координату под центром синего прицела
 * `(H - barHeight) / 2` с учётом текущего масштаба, азимута и 3D-наклона карты
 * (через `DriveCamera.span` + `DriveCamera.groundOffset` — 1:1 с `AddPointAim`).
 */
private fun resolveCrosshairCoordinate(
    snap: MapCameraSnapshot,
    overlayHeightDp: Double,
    barHeightDp: Double,
): GeoPoint {
    if (overlayHeightDp <= 1.0 || barHeightDp <= 0.5) return snap.center
    val share = (-barHeightDp / (2.0 * overlayHeightDp)).coerceIn(-0.45, 0.0)
    val spanMeters = DriveCamera.span(snap.zoom, overlayHeightDp, snap.center.lat)
    val aheadMeters = -DriveCamera.groundOffset(spanMeters, share, snap.pitch)
    if (!aheadMeters.isFinite() || aheadMeters <= 0.1) return snap.center
    val bearing = if (snap.bearing.isFinite()) ((snap.bearing % 360.0) + 360.0) % 360.0 else 0.0
    return GeoMath.destination(snap.center, bearing, aheadMeters)
}

@Composable
private fun BlueMapCrosshair() {
    val colors = LocalRadarColors.current
    Canvas(modifier = Modifier.size(58.dp)) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val ringR = 23.dp.toPx()
        val white = Color.White
        val accent = colors.accentFill

        // Белая окантовка под синим кольцом
        drawCircle(color = white, radius = ringR, center = Offset(cx, cy), style = Stroke(width = 6.dp.toPx()))
        drawCircle(color = accent, radius = ringR, center = Offset(cx, cy), style = Stroke(width = 3.dp.toPx()))

        // 4 штриха по сторонам света
        val tickLen = 11.dp.toPx()
        val inner = ringR - tickLen * 0.45f
        val outer = ringR + tickLen * 0.55f
        val ticks = listOf(
            Offset(cx, cy - outer) to Offset(cx, cy - inner),
            Offset(cx, cy + inner) to Offset(cx, cy + outer),
            Offset(cx - outer, cy) to Offset(cx - inner, cy),
            Offset(cx + inner, cy) to Offset(cx + outer, cy),
        )
        for ((a, b) in ticks) {
            drawLine(white, a, b, strokeWidth = 5.dp.toPx(), cap = StrokeCap.Round)
            drawLine(accent, a, b, strokeWidth = 2.8.dp.toPx(), cap = StrokeCap.Round)
        }

        // Центральная точка
        drawCircle(color = white, radius = 5.5.dp.toPx(), center = Offset(cx, cy))
        drawCircle(color = accent, radius = 3.8.dp.toPx(), center = Offset(cx, cy))
    }
}

@Composable
private fun AddCameraBar(
    isUz: Boolean,
    onCancel: () -> Unit,
    onConfirm: (AddPointOption, String) -> Unit,
) {
    val colors = LocalRadarColors.current
    var selected by remember { mutableStateOf(AddPointOption.SPEED_CAMERA) }
    var name by remember { mutableStateOf("") }

    MapSurface(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding(),
        cornerRadius = RadarRadius.panel,
        contentPadding = PaddingValues(14.dp),
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = if (selected.isTripod) {
                        if (isUz) "Uchoyoq qayerda turibdi?" else "Где стоит тренога?"
                    } else {
                        if (isUz) "Kamera qayerda turibdi?" else "Где стоит камера?"
                    },
                    style = RadarTypography.headline,
                    color = colors.textPrimary,
                )
                Text(
                    text = if (isUz) "Nishon toʻgʻri kelishi uchun xaritani suring" else "Подвиньте карту, чтобы прицел встал на неё",
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (opt in AddPointOption.entries) {
                    val isSel = opt == selected
                    val title = when (opt) {
                        AddPointOption.SPEED_CAMERA -> if (isUz) "Tezlik kamerasi" else "Камера скорости"
                        AddPointOption.SIGNAL_CAMERA -> if (isUz) "Svetofor kamerasi" else "Камера на светофоре"
                        AddPointOption.TRIPOD -> if (isUz) "Uchoyoq radar" else "Тренога"
                    }
                    Surface(
                        onClick = { selected = opt },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = RadarRadius.controlSize),
                        shape = RoundedCornerShape(RadarRadius.small),
                        color = if (isSel) colors.accentFill else colors.background,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CameraCoinIcon(type = opt.cameraType, size = 26.dp, dashedRim = opt.isTripod)
                            Text(
                                text = title,
                                style = RadarTypography.bodyMedium,
                                color = if (isSel) colors.onAccentFill else colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            val consequence = when (selected) {
                AddPointOption.SPEED_CAMERA -> if (isUz) "Tezlikni oʻlchaydi · faqat sizda" else "Меряет скорость · только у вас"
                AddPointOption.SIGNAL_CAMERA -> if (isUz) "Svetofor va qatorlar · faqat sizda" else "Светофор и полосы · только у вас"
                AddPointOption.TRIPOD -> if (isUz) "Barcha haydovchilar koʻradi · oʻzi yoʻqoladi" else "Увидят все водители · исчезнет сама"
            }
            Text(
                text = consequence,
                style = RadarTypography.caption,
                color = colors.textSecondary,
            )

            if (!selected.isTripod) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = RadarRadius.controlSize)
                        .clip(RoundedCornerShape(RadarRadius.small))
                        .background(colors.background)
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (name.isEmpty()) {
                        Text(
                            text = if (isUz) "Nomi (ixtiyoriy)" else "Название (необязательно)",
                            style = RadarTypography.body,
                            color = colors.textTertiary,
                        )
                    }
                    BasicTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        textStyle = RadarTypography.body.copy(color = colors.textPrimary),
                        cursorBrush = SolidColor(colors.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                QuietButton(
                    text = if (isUz) "Bekor" else "Отмена",
                    onClick = onCancel,
                    modifier = Modifier.widthIn(min = 104.dp, max = 140.dp),
                )
                PrimaryButton(
                    text = if (selected.isTripod) {
                        if (isUz) "Radar!" else "Радар!"
                    } else {
                        if (isUz) "Saqlash" else "Сохранить"
                    },
                    icon = if (selected.isTripod) "reportTriangle" else "check",
                    onClick = { onConfirm(selected, name) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun PickPlaceBar(
    isUz: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val colors = LocalRadarColors.current
    MapSurface(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.panel,
        contentPadding = PaddingValues(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = if (isUz) "Xaritadan nuqtani tanlang" else "Выберите точку на карте",
                    style = RadarTypography.headline,
                    color = colors.textPrimary,
                )
                Text(
                    text = if (isUz) "Nishon ostiga xaritani suring" else "Подвиньте карту под прицел",
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                QuietButton(
                    text = if (isUz) "Bekor" else "Отмена",
                    onClick = onCancel,
                    modifier = Modifier.widthIn(min = 104.dp, max = 140.dp),
                )
                PrimaryButton(
                    text = if (isUz) "Tanlash" else "Выбрать",
                    icon = "check",
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

// ==================== Общая оболочка модальных штор 31D (фон background, карточки StatCard/RowGroup) ====================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RadarModalSheet(
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    val colors = LocalRadarColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.background,
        contentColor = colors.textPrimary,
        dragHandle = { BottomSheetDefaults.DragHandle(color = colors.stroke) },
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
        ) {
            content()
        }
    }
}

// ==================== 5. CameraDetailSheet (1:1 с CameraDetailSheet.swift — БЕЗ жёлтой кнопки!) ====================

private enum class CameraConfirmDialog { HIDE, DELETE_CUSTOM, GONE }

@Composable
fun CameraDetailSheet(
    camera: Camera,
    userPosition: GeoPoint?,
    isUz: Boolean,
    onRouteHere: (Camera) -> Unit,
    onVoteMobile: (camera: Camera, value: Int) -> Unit,
    onHideCamera: (Camera) -> Unit,
    onDeleteCustomCamera: (Camera) -> Unit,
    onDismiss: () -> Unit,
    liveLookRevision: Int = 0,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val lang = if (isUz) "uz" else "ru"

    val isCustom = camera.id < 0
    val isMobile = camera.id >= AppConfig.MOBILE_CAMERA_ID_OFFSET || camera.mobileConfirmed != null
    val distMeters = userPosition?.let { GeoMath.fastDistance(it, camera.coordinate) }

    var moreMenuExpanded by remember { mutableStateOf(false) }
    var reviewExpanded by remember { mutableStateOf(false) }
    var violationsExpanded by remember { mutableStateOf(false) }
    var feedbackSent by remember(camera.id) { mutableStateOf(false) }
    var pendingConfirm by remember { mutableStateOf<CameraConfirmDialog?>(null) }

    val coordsText = remember(camera.lat, camera.lon) {
        String.format(Locale.US, "%.6f, %.6f", camera.lat, camera.lon)
    }

    val sheetTitle = if (isMobile) {
        if (isUz) "Haydovchilar belgisi" else "Отметка водителей"
    } else {
        RadarFormatting.cameraTypeTitle(camera.kind, lang)
    }

    RadarModalSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SheetHeader(
                title = sheetTitle,
                onClose = onDismiss,
                accessory = {
                    Box {
                        Box(
                            modifier = Modifier
                                .size(RadarRadius.controlSize)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) { moreMenuExpanded = true },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(colors.quietFill),
                                contentAlignment = Alignment.Center,
                            ) {
                                RadarUiIcon(name = "ellipsis", tint = colors.accent, size = 14.dp)
                            }
                        }
                        DropdownMenu(
                            expanded = moreMenuExpanded,
                            onDismissRequest = { moreMenuExpanded = false },
                            containerColor = colors.surface,
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (isUz) "Xaritada ochish" else "Открыть в Картах",
                                        style = RadarTypography.body,
                                        color = colors.textPrimary,
                                    )
                                },
                                leadingIcon = { RadarUiIcon(name = "map", tint = colors.textSecondary, size = 18.dp) },
                                onClick = {
                                    moreMenuExpanded = false
                                    runCatching {
                                        val uri = Uri.parse("geo:${camera.lat},${camera.lon}?q=${camera.lat},${camera.lon}(${Uri.encode(camera.displayTitle)})")
                                        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (isUz) "Koordinatani nusxalash" else "Скопировать координаты",
                                        style = RadarTypography.body,
                                        color = colors.textPrimary,
                                    )
                                },
                                leadingIcon = { RadarUiIcon(name = "copy", tint = colors.textSecondary, size = 18.dp) },
                                onClick = {
                                    moreMenuExpanded = false
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("coordinates", coordsText))
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (isUz) "Kamera №${camera.id}" else "Камера №${camera.id}",
                                        style = RadarTypography.caption,
                                        color = colors.textTertiary,
                                    )
                                },
                                enabled = false,
                                onClick = {},
                            )
                        }
                    }
                },
            )

            // Сводка: монетка 44dp + название/место + расстояние и направление
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CameraCoinIcon(
                    type = camera.kind,
                    size = 44.dp,
                    active = liveLookRevision >= 0 && camera.isActiveLiveMark(),
                    dashedRim = camera.isUnconfirmedLiveMark,
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = if (isMobile) {
                            RadarFormatting.cameraTypeTitle(camera.kind, lang)
                        } else {
                            camera.displayTitle.ifBlank { RadarFormatting.cameraTypeTitle(camera.kind, lang) }
                        },
                        style = RadarTypography.headline,
                        color = colors.textPrimary,
                    )
                    val placeParts = buildList {
                        if (distMeters != null) {
                            val d = RadarFormatting.distance(distMeters, lang)
                            add(if (isUz) "sizdan $d" else "$d от вас")
                        }
                        if (isCustom) {
                            add(if (isUz) "Sizning kamerangiz" else "Ваша камера")
                        } else if (camera.city.isNotBlank()) {
                            add(camera.city)
                        } else if (camera.region.isNotBlank()) {
                            add(camera.region)
                        }
                        camera.dir?.let { add(formatCompassHeading(it, isUz)) }
                    }
                    if (placeParts.isNotEmpty()) {
                        Text(
                            text = placeParts.joinToString(" · "),
                            style = RadarTypography.body,
                            color = colors.textSecondary,
                        )
                    }
                    if (isMobile) {
                        val trustText = if (camera.isUnconfirmedMobile) {
                            if (isUz) "Hali tasdiqlanmagan" else "Ещё не подтверждена"
                        } else {
                            if (isUz) "Haydovchilar tasdiqlagan" else "Подтверждена водителями"
                        }
                        Text(
                            text = trustText,
                            style = RadarTypography.captionMedium,
                            color = if (camera.isUnconfirmedMobile) colors.warning else colors.textSecondary,
                        )
                    }
                }
            }

            // Приблизительная позиция — раскрывашка StatCard
            if (camera.isApproximate) {
                StatCard(contentPadding = PaddingValues(0.dp)) {
                    RowItem(
                        title = if (isUz) "Joylashuv aniqlanmoqda — zaxira bilan ogohlantiramiz"
                        else "Место уточняется — предупреждаем с запасом",
                        icon = "warningTriangle",
                        iconTint = colors.warning,
                        titleRegular = true,
                        showChevron = false,
                        trailingContent = {
                            RadarUiIcon(
                                name = if (reviewExpanded) "chevronUp" else "chevronDown",
                                tint = colors.textTertiary,
                                size = 13.dp,
                            )
                        },
                        onClick = { reviewExpanded = !reviewExpanded },
                    )
                    AnimatedVisibility(visible = reviewExpanded) {
                        Text(
                            text = if (isUz) {
                                "Manzil xaritadagi yoʻlga aniq bogʻlanmagan. Shuning uchun bu kamera haqida oldinroq ogohlantiramiz."
                            } else {
                                "Позиция уточняется: адрес из реестра не удалось привязать к дороге. Предупреждаем о такой камере с запасом."
                            },
                            style = RadarTypography.body,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(start = 58.dp, end = 16.dp, bottom = 12.dp),
                        )
                    }
                }
            }

            // Блок действий: голосование / проверка актуальности / удаление своей
            if (isMobile) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    GroupTitle(text = if (isUz) "Hali ham turibdimi?" else "Ещё стоит?")
                    if (feedbackSent) {
                        StatCard(contentPadding = PaddingValues(14.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                RadarUiIcon(name = "checkCircle", tint = colors.success, size = 18.dp)
                                Text(
                                    text = if (isUz) "Rahmat, ovozingiz hisobga olindi." else "Спасибо! Голос учтён.",
                                    style = RadarTypography.bodyMedium,
                                    color = colors.success,
                                )
                            }
                        }
                    } else {
                        RowGroup {
                            RowItem(
                                title = if (isUz) "Turibdi" else "Стоит",
                                icon = "check",
                                iconTint = colors.accent,
                                showChevron = false,
                                onClick = {
                                    feedbackSent = true
                                    onVoteMobile(camera, 1)
                                },
                            )
                            RowDivider()
                            RowItem(
                                title = if (isUz) "Endi yoʻq" else "Уже нет",
                                icon = "xmark",
                                iconTint = colors.accent,
                                showChevron = false,
                                onClick = {
                                    feedbackSent = true
                                    onVoteMobile(camera, -1)
                                },
                            )
                            RowDivider()
                            RowItem(
                                title = if (isUz) "Boshqa joyda turibdi" else "Стоит не там",
                                icon = "pin",
                                iconTint = colors.accent,
                                showChevron = false,
                                onClick = {
                                    feedbackSent = true
                                    onVoteMobile(camera, -1)
                                },
                            )
                        }
                    }
                }
            } else if (isCustom) {
                QuietButton(
                    text = if (isUz) "Kamerani oʻchirish" else "Удалить камеру",
                    icon = "trash",
                    destructive = true,
                    onClick = { pendingConfirm = CameraConfirmDialog.DELETE_CUSTOM },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    GroupTitle(text = if (isUz) "Kamera joyidami?" else "Камера на месте?")
                    if (feedbackSent) {
                        StatCard(contentPadding = PaddingValues(14.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                RadarUiIcon(name = "checkCircle", tint = colors.success, size = 18.dp)
                                Text(
                                    text = if (isUz) "Rahmat! Tekshiramiz va bazani yangilaymiz." else "Спасибо! Проверим и обновим базу.",
                                    style = RadarTypography.bodyMedium,
                                    color = colors.success,
                                )
                            }
                        }
                    } else {
                        RowGroup {
                            RowItem(
                                title = if (isUz) "Joyida" else "На месте",
                                icon = "check",
                                iconTint = colors.accent,
                                showChevron = false,
                                onClick = { feedbackSent = true },
                            )
                            RowDivider()
                            RowItem(
                                title = if (isUz) "U yerda yoʻq" else "Её нет",
                                icon = "xmark",
                                iconTint = colors.accent,
                                showChevron = false,
                                onClick = { pendingConfirm = CameraConfirmDialog.GONE },
                            )
                        }
                    }
                }
            }

            // Раскрывашка «Что умеет такой комплекс»
            val violations = camera.effectiveViolations
            if (!isMobile && violations.isNotEmpty()) {
                StatCard(contentPadding = PaddingValues(0.dp)) {
                    RowItem(
                        title = if (isUz) "Bunday majmua nimalarni qayd etadi" else "Что умеет такой комплекс",
                        icon = "doc",
                        iconTint = colors.textSecondary,
                        titleRegular = true,
                        showChevron = false,
                        trailingContent = {
                            RadarUiIcon(
                                name = if (violationsExpanded) "chevronUp" else "chevronDown",
                                tint = colors.textTertiary,
                                size = 13.dp,
                            )
                        },
                        onClick = { violationsExpanded = !violationsExpanded },
                    )
                    AnimatedVisibility(visible = violationsExpanded) {
                        Column(
                            modifier = Modifier.padding(start = 58.dp, end = 16.dp, bottom = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (v in violations) {
                                Text(
                                    text = v.replaceFirstChar { it.uppercase() },
                                    style = RadarTypography.body,
                                    color = colors.textPrimary,
                                )
                            }
                            Text(
                                text = if (isUz) {
                                    "Har bir kamera roʻyxati eʼlon qilinmaydi — tur imkoniyatlarini koʻrsatamiz"
                                } else {
                                    "Список по каждой камере МВД не публикует — показываем возможности типа"
                                },
                                style = RadarTypography.caption,
                                color = colors.textTertiary,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
            }

            // Тихая разрушающая «Скрыть на моей карте» для камер реестра
            if (!isMobile && !isCustom) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    QuietButton(
                        text = if (isUz) "Xaritamdan yashirish" else "Скрыть на моей карте",
                        icon = "eyeSlash",
                        destructive = true,
                        onClick = { pendingConfirm = CameraConfirmDialog.HIDE },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = if (isUz) "Kamera ogohlantirmaydi. Tasdiq soʻraymiz" else "Камера замолчит. Спросим подтверждение",
                        style = RadarTypography.caption,
                        color = colors.textTertiary,
                    )
                }
            }

            // Вторичная кнопка «Маршрут сюда» (НИКОГДА не жёлтая на CameraDetail!)
            SecondaryButton(
                text = if (isUz) "Bu yerga yoʻnalish" else "Маршрут сюда",
                icon = "routeArrow",
                onClick = {
                    onRouteHere(camera)
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    // Диалог подтверждения скрытия / удаления / жалобы
    pendingConfirm?.let { dialog ->
        val (dTitle, dMessage, dConfirm) = when (dialog) {
            CameraConfirmDialog.HIDE -> Triple(
                if (isUz) "Kamerani yashirish?" else "Скрыть камеру?",
                if (isUz) "Yashirilgan kamera koʻrinmaydi va ogohlantirmaydi. Uni Sozlamalarda qaytarish mumkin."
                else "Скрытая камера не показывается и не предупреждает. Вернуть её можно в Настройках.",
                if (isUz) "Yashirish" else "Скрыть",
            )
            CameraConfirmDialog.DELETE_CUSTOM -> Triple(
                if (isUz) "Kamerani oʻchirish?" else "Удалить камеру?",
                if (isUz) "Oʻz kamerangiz xaritadan oʻchadi va ogohlantirmaydi."
                else "Своя камера исчезнет с карты и перестанет предупреждать.",
                if (isUz) "Oʻchirish" else "Удалить",
            )
            CameraConfirmDialog.GONE -> Triple(
                if (isUz) "Kamera endi yoʻqmi?" else "Камеры больше нет?",
                if (isUz) "Moderatorga xabar beramiz. Tekshiruvgacha kamera ogohlantiraveradi."
                else "Сообщим модератору. Пока он не проверит, камера продолжит предупреждать.",
                if (isUz) "Xabar berish" else "Сообщить",
            )
        }
        AlertDialog(
            onDismissRequest = { pendingConfirm = null },
            containerColor = colors.surface,
            title = { Text(dTitle, style = RadarTypography.headline, color = colors.textPrimary) },
            text = { Text(dMessage, style = RadarTypography.body, color = colors.textSecondary) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingConfirm = null
                        when (dialog) {
                            CameraConfirmDialog.HIDE -> {
                                onHideCamera(camera)
                                onDismiss()
                            }
                            CameraConfirmDialog.DELETE_CUSTOM -> {
                                onDeleteCustomCamera(camera)
                                onDismiss()
                            }
                            CameraConfirmDialog.GONE -> {
                                feedbackSent = true
                            }
                        }
                    },
                ) {
                    Text(dConfirm, color = colors.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingConfirm = null }) {
                    Text(if (isUz) "Bekor qilish" else "Отмена", color = colors.textSecondary)
                }
            },
        )
    }
}

// ==================== 6. MapLayersSheet (1:1 с MapLayersControl.swift) ====================

@Composable
fun MapLayersSheet(
    appState: AppSettingsState,
    isUz: Boolean,
    onToggleTilt3d: (Boolean) -> Unit,
    onToggleTraffic: (Boolean) -> Unit,
    onTogglePlaces: (Boolean) -> Unit,
    onToggleBuildings3d: (Boolean) -> Unit,
    onToggleDrive3d: (Boolean) -> Unit,
    onToggleZoomButtons: (Boolean) -> Unit,
    onOpenTrafficLegend: () -> Unit,
    onDismiss: () -> Unit,
) {
    val tiltOptions = remember(isUz) {
        if (isUz) listOf("Tekis", "Qiya") else listOf("Плоская", "Наклон")
    }

    RadarModalSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SheetHeader(
                title = if (isUz) "Qatlamlar" else "Слои",
                onClose = onDismiss,
            )

            GroupTitle(text = if (isUz) "Toʻxtab turganda xarita" else "Карта стоя")
            RowGroup {
                RadarSegmentedControl(
                    options = tiltOptions,
                    selectedIndex = if (appState.tilt3DEnabled) 1 else 0,
                    onSelect = { idx -> onToggleTilt3d(idx == 1) },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
                RowDivider(insetStart = 16.dp)
                SettingsToggleRow(
                    title = if (isUz) "Tirbandlik" else "Пробки",
                    icon = "map",
                    iconTone = IconTone.MAP,
                    checked = appState.trafficLayerEnabled,
                    onCheckedChange = onToggleTraffic,
                )
                RowDivider()
                SettingsToggleRow(
                    title = if (isUz) "Kafe va doʻkonlar" else "Кафе и магазины",
                    icon = "cafe",
                    iconTone = IconTone.MAP,
                    checked = appState.placesLayerEnabled,
                    onCheckedChange = onTogglePlaces,
                )
                RowDivider()
                SettingsToggleRow(
                    title = if (isUz) "Binolar" else "Здания",
                    icon = "home",
                    iconTone = IconTone.MAP,
                    checked = appState.buildingsLayerEnabled,
                    onCheckedChange = onToggleBuildings3d,
                )
            }

            GroupTitle(text = if (isUz) "Safarda" else "В поездке")
            RowGroup {
                SettingsToggleRow(
                    title = if (isUz) "3D asfalt va qatorlar" else "Асфальт и полосы 3D",
                    subtitle = if (isUz) "Safarda qiyalik tezlikka qarab oʻzi tanlanadi"
                    else "Наклон в поездке подбирается по скорости сам",
                    icon = "layers",
                    iconTone = IconTone.MAP,
                    checked = appState.drive3DEnabled,
                    onCheckedChange = onToggleDrive3d,
                )
            }

            GroupTitle(text = if (isUz) "Tugmalar" else "Кнопки")
            RowGroup {
                SettingsToggleRow(
                    title = if (isUz) "Masshtab +/−" else "Масштаб +/−",
                    icon = "plus",
                    iconTone = IconTone.MAP,
                    checked = appState.showZoomButtons,
                    onCheckedChange = onToggleZoomButtons,
                )
            }

            Spacer(Modifier.height(4.dp))
            RowGroup {
                RowItem(
                    title = if (isUz) "Tirbandlik belgilari" else "Обозначения пробок",
                    icon = "infoCircle",
                    iconTone = IconTone.SYSTEM,
                    titleRegular = true,
                    onClick = onOpenTrafficLegend,
                )
            }
        }
    }
}

// ==================== 7. NearbyCamerasSheet (31D RowGroup + EmptyState) ====================

@Composable
fun NearbyCamerasSheet(
    cameras: List<Camera>,
    origin: GeoPoint,
    hasLocationPermission: Boolean,
    hasUserCoordinate: Boolean,
    isUz: Boolean,
    onSelectCamera: (Camera) -> Unit,
    onOpenAppSettings: () -> Unit,
    onDismiss: () -> Unit,
    liveLookRevision: Int = 0,
) {
    val lang = if (isUz) "uz" else "ru"
    val ranked = remember(cameras, origin.lat, origin.lon) {
        cameras.map { cam -> cam to GeoMath.fastDistance(origin, cam.coordinate) }
            .sortedBy { it.second }
            .take(NEARBY_CAMERAS_LIMIT)
    }

    RadarModalSheet(onDismiss = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SheetHeader(
                title = if (isUz) "Yaqin kameralar" else "Ближайшие камеры",
                onClose = onDismiss,
            )
            when {
                !hasLocationPermission -> {
                    EmptyState(
                        icon = "location",
                        title = if (isUz) "Joylashuvga ruxsat yoʻq" else "Нет доступа к геопозиции",
                        message = if (isUz) "Unsiz ilova yaqindagi kameralarni bilolmaydi."
                        else "Без него приложение не знает, какие камеры рядом.",
                        actionTitle = if (isUz) "Sozlamalar" else "Настройки",
                        onAction = onOpenAppSettings,
                    )
                }
                !hasUserCoordinate && ranked.isEmpty() -> {
                    EmptyState(
                        icon = "location",
                        title = if (isUz) "Joylashuvingiz izlanmoqda" else "Ищем ваше положение",
                        message = if (isUz) "Sunʼiy yoʻldoshlar topilgach kameralar koʻrinadi."
                        else "Камеры появятся, как только телефон увидит спутники.",
                        inCard = false,
                    )
                }
                ranked.isEmpty() -> {
                    EmptyState(
                        icon = "shieldCheck",
                        title = if (isUz) "Yaqinda kameralar yoʻq" else "Рядом камер нет",
                        message = if (isUz) "Atrofingizda kameralar topilmadi. Harakatlansangiz roʻyxat yangilanadi."
                        else "Вокруг вас камер не нашлось. Двигайтесь — список обновится сам.",
                        inCard = false,
                    )
                }
                else -> {
                    RowGroup {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 440.dp),
                        ) {
                            itemsIndexed(ranked, key = { _, pair -> pair.first.id }) { idx, (cam, dist) ->
                                if (idx > 0) RowDivider()
                                val caption = listOf(RadarFormatting.cameraTypeTitle(cam.kind, lang), cam.city)
                                    .filter { it.isNotBlank() }
                                    .joinToString(" · ")
                                RowItem(
                                    title = cam.displayTitle.ifBlank { RadarFormatting.cameraTypeTitle(cam.kind, lang) },
                                    subtitle = caption,
                                    trailingValue = RadarFormatting.distance(dist, lang),
                                    showChevron = false,
                                    leadingContent = {
                                        CameraCoinIcon(
                                            type = cam.kind,
                                            size = 30.dp,
                                            active = liveLookRevision >= 0 && cam.isActiveLiveMark(),
                                            dashedRim = cam.isUnconfirmedLiveMark,
                                        )
                                    },
                                    onClick = { onSelectCamera(cam) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ==================== 8. RouteCamerasSheet (31D RowGroup, Впереди / Позади + «Все камеры рядом») ====================

@Composable
fun RouteCamerasSheet(
    entries: List<RouteCameraEntry>,
    currentAlongMeters: Double,
    isUz: Boolean,
    onSelectCamera: (Camera) -> Unit,
    onOpenNearby: () -> Unit,
    onDismiss: () -> Unit,
    liveLookRevision: Int = 0,
) {
    val lang = if (isUz) "uz" else "ru"
    val edge = currentAlongMeters - AppConfig.ROUTE_PASSED_TOLERANCE_METERS
    val ahead = remember(entries, edge) { entries.filter { it.alongMeters > edge } }
    val behind = remember(entries, edge) { entries.filter { it.alongMeters <= edge }.reversed() }

    RadarModalSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SheetHeader(
                title = if (isUz) "Yoʻldagi kameralar" else "Камеры на маршруте",
                subtitle = if (ahead.isNotEmpty()) {
                    if (isUz) "oldinda ${ahead.size}" else "впереди ${ahead.size}"
                } else null,
                onClose = onDismiss,
            )

            if (ahead.isEmpty() && behind.isEmpty()) {
                EmptyState(
                    icon = "shieldCheck",
                    title = if (isUz) "Yoʻnalishda kameralar yoʻq" else "На маршруте камер нет",
                    message = if (isUz) "Atrofdagi kameralar — «Yaqindagi barcha kameralar» qatorida."
                    else "Камеры вокруг — в строке «Все камеры рядом».",
                    inCard = false,
                )
            } else {
                if (ahead.isNotEmpty()) {
                    RowGroup {
                        ahead.forEachIndexed { idx, entry ->
                            if (idx > 0) RowDivider()
                            val distAhead = (entry.alongMeters - currentAlongMeters).coerceAtLeast(0.0)
                            val distText = if (isUz) {
                                "${RadarFormatting.distance(distAhead, lang)} dan"
                            } else {
                                "через ${RadarFormatting.distance(distAhead, lang)}"
                            }
                            RowItem(
                                title = entry.camera.displayTitle.ifBlank { RadarFormatting.cameraTypeTitle(entry.camera.kind, lang) },
                                subtitle = RadarFormatting.cameraTypeTitle(entry.camera.kind, lang),
                                trailingValue = distText,
                                showChevron = false,
                                leadingContent = {
                                    CameraCoinIcon(
                                        type = entry.camera.kind,
                                        size = 30.dp,
                                        active = liveLookRevision >= 0 && entry.camera.isActiveLiveMark(),
                                        dashedRim = entry.camera.isUnconfirmedLiveMark,
                                    )
                                },
                                onClick = { onSelectCamera(entry.camera) },
                            )
                        }
                    }
                }

                if (behind.isNotEmpty()) {
                    GroupTitle(text = if (isUz) "Orqada" else "Позади")
                    RowGroup {
                        behind.forEachIndexed { idx, entry ->
                            if (idx > 0) RowDivider()
                            val distBack = (currentAlongMeters - entry.alongMeters).coerceAtLeast(0.0)
                            val distText = if (isUz) {
                                "${RadarFormatting.distance(distBack, lang)} oldin"
                            } else {
                                "${RadarFormatting.distance(distBack, lang)} назад"
                            }
                            Box(modifier = Modifier.alpha(0.65f)) {
                                RowItem(
                                    title = entry.camera.displayTitle.ifBlank { RadarFormatting.cameraTypeTitle(entry.camera.kind, lang) },
                                    subtitle = RadarFormatting.cameraTypeTitle(entry.camera.kind, lang),
                                    trailingValue = distText,
                                    showChevron = false,
                                    leadingContent = {
                                        CameraCoinIcon(
                                            type = entry.camera.kind,
                                            size = 30.dp,
                                            active = liveLookRevision >= 0 && entry.camera.isActiveLiveMark(),
                                            dashedRim = entry.camera.isUnconfirmedLiveMark,
                                        )
                                    },
                                    onClick = { onSelectCamera(entry.camera) },
                                )
                            }
                        }
                    }
                }
            }

            RowGroup {
                RowItem(
                    title = if (isUz) "Yaqindagi barcha kameralar" else "Все камеры рядом",
                    titleRegular = true,
                    onClick = {
                        onDismiss()
                        onOpenNearby()
                    },
                )
            }
        }
    }
}

// ==================== 9. TrafficLegendSheet (31D StatCard + TrafficColors) ====================

@Composable
internal fun TrafficLegendSheet(
    score: CityTrafficScore?,
    isUz: Boolean,
    onDismiss: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val day = colors.isDaylight

    RadarModalSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SheetHeader(
                title = if (isUz) "Tirbandlik" else "Пробки",
                onClose = onDismiss,
            )

            if (score != null) {
                val headline = when (score.level) {
                    1 -> if (isUz) "10 dan ${score.value} — erkin" else "${score.value} из 10 — свободно"
                    2 -> if (isUz) "10 dan ${score.value} — sekin" else "${score.value} из 10 — медленно"
                    else -> if (isUz) "10 dan ${score.value} — tirbandlik" else "${score.value} из 10 — пробки"
                }
                StatCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(34.dp)
                                .height(7.dp)
                                .clip(CircleShape)
                                .background(TrafficColors.levelColor(score.level, day)),
                        )
                        Text(
                            text = headline,
                            style = RadarTypography.headline,
                            color = colors.textPrimary,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (isUz) "Hozirgi haydovchilar maʼlumoti boʻyicha" else "По данным водителей сейчас",
                        style = RadarTypography.body,
                        color = colors.textSecondary,
                    )
                }
            }

            StatCard {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        TrafficLegendItem(
                            color = TrafficColors.levelColor(1, day),
                            label = if (isUz) "Erkin" else "Свободно",
                            modifier = Modifier.weight(1f),
                        )
                        TrafficLegendItem(
                            color = TrafficColors.levelColor(2, day),
                            label = if (isUz) "Sekin" else "Медленно",
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        TrafficLegendItem(
                            color = TrafficColors.levelColor(3, day),
                            label = if (isUz) "Tirbandlik" else "Пробка",
                            modifier = Modifier.weight(1f),
                        )
                        TrafficLegendItem(
                            color = TrafficColors.levelColor(4, day),
                            label = if (isUz) "Turibdi" else "Стоят",
                            modifier = Modifier.weight(1f),
                        )
                    }
                    HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(26.dp)
                                .height(3.5.dp)
                                .clip(CircleShape)
                                .background(TrafficColors.levelColor(1, day).copy(alpha = 0.5f)),
                        )
                        Text(
                            text = if (isUz) {
                                "Och va ingichkaroq — bu vaqtda odatda shunday"
                            } else {
                                "Светлее и тоньше — обычно в это время"
                            },
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TrafficLegendItem(
    color: Color,
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .width(26.dp)
                .height(6.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            text = label,
            style = RadarTypography.body,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
