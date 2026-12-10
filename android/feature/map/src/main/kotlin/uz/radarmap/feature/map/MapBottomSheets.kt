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
import androidx.compose.foundation.horizontalScroll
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
import kotlinx.coroutines.delay
import uz.radarmap.data.AppSettingsState
import uz.radarmap.data.VehicleEnergy
import uz.radarmap.data.VoiceMode
import uz.radarmap.designsystem.CameraCoinIcon
import uz.radarmap.designsystem.ChoiceChip
import uz.radarmap.designsystem.CloseButton
import uz.radarmap.designsystem.EmptyState
import uz.radarmap.designsystem.GroupTitle
import uz.radarmap.designsystem.IconTile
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
import uz.radarmap.designsystem.RadarSpace
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RowDivider
import uz.radarmap.designsystem.RowGroup
import uz.radarmap.designsystem.RowItem
import uz.radarmap.designsystem.SecondaryButton
import uz.radarmap.designsystem.SettingsToggleRow
import uz.radarmap.designsystem.SheetHeader
import uz.radarmap.designsystem.SpeedLimitSign
import uz.radarmap.designsystem.StatCard
import uz.radarmap.designsystem.TrafficColors
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CameraType
import uz.radarmap.domain.CngStationDto
import uz.radarmap.domain.DriveCamera
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.MercatorPoint
import uz.radarmap.domain.RegionCatalog
import uz.radarmap.domain.RouteCorridor
import uz.radarmap.domain.RouteProjection
import uz.radarmap.domain.SearchIndex
import uz.radarmap.domain.TripodHotspot
import uz.radarmap.domain.Venue
import uz.radarmap.map.MapCameraSnapshot
import uz.radarmap.map.RadarMapController
import uz.radarmap.network.RouteOption
import java.util.Locale
import kotlin.math.roundToInt

private const val NEARBY_CAMERAS_LIMIT = 25
private const val POPOVER_IDLE_CLOSE_MS = 8_000L
private const val PASSENGER_CONFIRM_MS = 3_000L

// ==================== 1. Поповер «Ещё» (Stage 1 / Stage 2: чисто текстовые строки БЕЗ плиток значков!) ====================

internal enum class TripMenuAction {
    // Покой (Stage 1)
    LAYERS,
    MY_PLACES,
    ADD_CAMERA,
    GOING_HOME,
    START_TRIP,
    // Поездка (Stage 2)
    ALONG_ROUTE,
    SHARE,
    ROUTE_OVERVIEW,
    QUICK_TOGGLES,
    PASSENGER,
    // Общее
    SETTINGS,
}

private data class MenuTextRow(
    val action: TripMenuAction,
    val title: String,
    val subtitle: String? = null,
)

/**
 * Меню «Ещё» (Stage 1 / Stage 2, `docs/design_language.md`, §4.1, §4.2, §4.11; 1:1 с iOS `ad66afc7`):
 * - Заголовок «Ещё» `19sp Bold` + `CloseButton` в `MapSurface` (`cornerPanel = 20.dp`, `edgeOverMap`, БЕЗ тени).
 * - Только текстовые строки БЕЗ плиток иконок и БЕЗ заблокированных пунктов.
 * - В покое: Слои, Мои места, Добавить камеру, Еду домой (если есть близкие), Начать поездку (если автостарт), Звук и сигнал, Настройки.
 * - В поездке: По пути, Поделиться прибытием (если ведение), Весь маршрут (если ведение), Звук и сигнал, Настройки, Я пассажир (всегда последней; на ходу — двумя касаниями).
 */
@Composable
internal fun TripMenuPopoverHost(
    isTripActive: Boolean,
    isGuiding: Boolean,
    isManualStartMode: Boolean,
    hasFamilyRecipients: Boolean,
    isUz: Boolean,
    maxHeight: Dp,
    onAction: (TripMenuAction) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    isMuted: Boolean = false,
    voiceMode: VoiceMode = VoiceMode.SMART,
    isMoving: Boolean = false,
) {
    val latestOnClose by rememberUpdatedState(onClose)
    val haptic = LocalHapticFeedback.current
    val twoStepPassenger = isTripActive && isMoving
    var passengerArmed by remember(isTripActive) { mutableStateOf(false) }

    LaunchedEffect(passengerArmed) {
        if (!passengerArmed) return@LaunchedEffect
        delay(PASSENGER_CONFIRM_MS)
        passengerArmed = false
    }

    LaunchedEffect(isTripActive, isGuiding, isManualStartMode, hasFamilyRecipients, passengerArmed) {
        if (!isTripActive) return@LaunchedEffect
        delay(POPOVER_IDLE_CLOSE_MS)
        latestOnClose()
    }

    val soundSubtitle = remember(isMuted, voiceMode, isUz) {
        if (isMuted) {
            if (isUz) "Oʻchirilgan" else "Выключен"
        } else {
            voiceModeTitle(voiceMode, isUz)
        }
    }

    val rows = remember(
        isTripActive,
        isGuiding,
        isManualStartMode,
        hasFamilyRecipients,
        soundSubtitle,
        passengerArmed,
        isUz,
    ) {
        buildList {
            if (!isTripActive) {
                add(MenuTextRow(TripMenuAction.LAYERS, if (isUz) "Qatlamlar" else "Слои"))
                add(
                    MenuTextRow(
                        action = TripMenuAction.MY_PLACES,
                        title = if (isUz) "Mening joylarim" else "Мои места",
                        subtitle = if (isUz) "Uy, ish, sevimlilar" else "Дом, работа, избранное",
                    ),
                )
                add(MenuTextRow(TripMenuAction.ADD_CAMERA, if (isUz) "Kamera qoʻshish" else "Добавить камеру"))
                if (hasFamilyRecipients) {
                    add(MenuTextRow(TripMenuAction.GOING_HOME, if (isUz) "Uyga ketyapman" else "Еду домой"))
                }
                if (!isManualStartMode) {
                    add(
                        MenuTextRow(
                            action = TripMenuAction.START_TRIP,
                            title = if (isUz) "Safarni boshlash" else "Начать поездку",
                            subtitle = if (isUz) "Odatda oʻzi boshlanadi" else "Обычно начинается сама",
                        ),
                    )
                }
                add(
                    MenuTextRow(
                        action = TripMenuAction.QUICK_TOGGLES,
                        title = if (isUz) "Ovoz va signal" else "Звук и сигнал",
                        subtitle = soundSubtitle,
                    ),
                )
                add(MenuTextRow(TripMenuAction.SETTINGS, if (isUz) "Sozlamalar" else "Настройки"))
            } else {
                add(MenuTextRow(TripMenuAction.ALONG_ROUTE, if (isUz) "Yoʻl-yoʻlakay" else "По пути"))
                if (isGuiding) {
                    add(MenuTextRow(TripMenuAction.SHARE, if (isUz) "Yetib borishni ulashish" else "Поделиться прибытием"))
                    add(MenuTextRow(TripMenuAction.ROUTE_OVERVIEW, if (isUz) "Butun yoʻnalish" else "Весь маршрут"))
                }
                add(
                    MenuTextRow(
                        action = TripMenuAction.QUICK_TOGGLES,
                        title = if (isUz) "Ovoz va signal" else "Звук и сигнал",
                        subtitle = soundSubtitle,
                    ),
                )
                add(MenuTextRow(TripMenuAction.SETTINGS, if (isUz) "Sozlamalar" else "Настройки"))
                add(
                    MenuTextRow(
                        action = TripMenuAction.PASSENGER,
                        title = if (passengerArmed) {
                            if (isUz) "Aniqmi? Yana bir bosing" else "Точно? Нажмите ещё раз"
                        } else {
                            if (isUz) "Men yoʻlovchiman" else "Я пассажир"
                        },
                        subtitle = if (passengerArmed) {
                            if (isUz) "Ogohlantirishlar oʻchadi, safar saqlanmaydi"
                            else "Оповещения выключатся, поездка не сохранится"
                        } else {
                            if (isUz) "Safar saqlanmaydi" else "Поездка не сохранится"
                        },
                    ),
                )
            }
        }
    }

    val colors = LocalRadarColors.current
    MapSurface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = maxHeight),
        cornerRadius = RadarRadius.cornerPanel,
        contentPadding = PaddingValues(top = RadarSpace.gap, bottom = RadarSpace.gap),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = RadarSpace.edge, end = RadarSpace.gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (isUz) "Yana" else "Ещё",
                style = RadarTypography.headlineNumeral,
                color = colors.textPrimary,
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
                    RowDivider(insetStart = RadarSpace.edge)
                }
                RowItem(
                    title = row.title,
                    subtitle = row.subtitle,
                    showChevron = false,
                    onClick = {
                        if (row.action == TripMenuAction.PASSENGER && twoStepPassenger && !passengerArmed) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            passengerArmed = true
                        } else {
                            passengerArmed = false
                            onAction(row.action)
                        }
                    },
                )
            }
        }
    }
}

// ==================== 2. Поповер «Звук и сигнал» (QuickTogglesBar, открывается из «…» в покое и поездке) ====================

/**
 * Поповер «Звук и сигнал» (`docs/design_language.md`, §4.2, §4.7):
 * открывается из меню «…» (без скрытых жестов по скорости или звуку);
 * единый словарь голоса: «Обо всех / При превышении / Без голоса».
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
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val latestOnClose by rememberUpdatedState(onClose)

    LaunchedEffect(isMuted, appState.voiceMode, appState.beepEnabled, appState.hapticsEnabled) {
        delay(POPOVER_IDLE_CLOSE_MS)
        latestOnClose()
    }

    val voiceModes = remember { listOf(VoiceMode.ALWAYS, VoiceMode.SMART, VoiceMode.OFF) }
    val voiceLabels = remember(isUz) { voiceModes.map { voiceModeTitle(it, isUz) } }
    val selectedVoiceIdx = voiceModes.indexOf(appState.voiceMode).coerceAtLeast(0)

    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.cornerPanel,
        contentPadding = PaddingValues(RadarSpace.edge),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.inset)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (isUz) "Ovoz va signal" else "Звук и сигнал",
                    style = RadarTypography.headlineNumeral,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                CloseButton(onClick = onClose)
            }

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

            Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                RadarSegmentedControl(
                    options = voiceLabels,
                    selectedIndex = selectedVoiceIdx,
                    onSelect = { idx -> onSelectVoiceMode(voiceModes[idx]) },
                )
                Text(
                    text = voiceModeDetail(appState.voiceMode, isUz),
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
            }

            Column(modifier = Modifier.fillMaxWidth()) {
                PopoverSwitchRow(
                    icon = "bell",
                    title = if (isUz) "Kamera yonida signal" else "Сигнал у камеры",
                    checked = appState.beepEnabled,
                    onCheckedChange = onToggleBeep,
                )
                HorizontalDivider(thickness = 1.dp, color = colors.stroke)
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
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                ) {
                    RadarUiIcon(name = "infoCircle", tint = colors.warning, size = 16.dp)
                    Text(
                        text = if (isUz) "Kameralar faqat ekranda koʻrinadi" else "У камер — только экран",
                        style = RadarTypography.body,
                        color = colors.warning,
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
    val uncheckedTrack = if (colors.isDaylight) Color(0xFFDAD8D2) else Color(0xFF3A3A38)
    val uncheckedBorder = colors.edgeControl

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RadarRadius.controlSize)
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(!checked)
            }
            .padding(vertical = RadarSpace.tight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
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
 * Встроенная нижняя панель долгого нажатия по карте (без сырых координат и без дубля «Своя камера»).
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
        cornerRadius = RadarRadius.cornerPanel,
        contentPadding = PaddingValues(RadarSpace.inset),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.inset)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(RadarSpace.tight)) {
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
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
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

            QuietButton(
                text = if (isUz) "Bu yerda radar!" else "Отметить радар здесь",
                icon = "reportTriangle",
                onClick = onRadarHere,
                modifier = Modifier.fillMaxWidth(),
            )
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
        modifier = modifier.defaultMinSize(minHeight = 48.dp),
        shape = RoundedCornerShape(RadarRadius.cornerInner),
        color = colors.surface,
        contentColor = colors.accent,
        border = BorderStroke(1.dp, colors.stroke),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RadarSpace.inset, vertical = RadarSpace.gap),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                style = RadarTypography.bodyMedium,
                color = colors.accent,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Встроенный пикер типа отметки для точки долгого нажатия на карте. */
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
        cornerRadius = RadarRadius.cornerPanel,
        contentPadding = PaddingValues(RadarSpace.inset),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.inset)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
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
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
            ) {
                for ((wire, type, label) in items) {
                    Surface(
                        onClick = { onPickType(wire) },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 68.dp),
                        shape = RoundedCornerShape(RadarRadius.cornerInner),
                        color = colors.quietFill,
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = RadarSpace.tight, vertical = RadarSpace.gap),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(RadarSpace.tight, Alignment.CenterVertically),
                        ) {
                            CameraCoinIcon(type = type, size = 30.dp)
                            Text(
                                text = label,
                                style = RadarTypography.captionSemibold,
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
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = barHeightDp),
            contentAlignment = Alignment.Center,
        ) {
            BlueMapCrosshair()
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .onSizeChanged { barHeightPx = it.height }
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.gap),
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

        drawCircle(color = white, radius = ringR, center = Offset(cx, cy), style = Stroke(width = 6.dp.toPx()))
        drawCircle(color = accent, radius = ringR, center = Offset(cx, cy), style = Stroke(width = 3.dp.toPx()))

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
        cornerRadius = RadarRadius.cornerPanel,
        contentPadding = PaddingValues(RadarSpace.edge),
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.inset),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.tight)) {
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

            Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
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
                        shape = RoundedCornerShape(RadarRadius.cornerInner),
                        color = if (isSel) colors.accentFill else colors.quietFill,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = RadarSpace.inset, vertical = RadarSpace.gap),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                        ) {
                            CameraCoinIcon(type = opt.cameraType, size = 28.dp, dashedRim = opt.isTripod)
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
                        .clip(RoundedCornerShape(RadarRadius.cornerInner))
                        .background(colors.quietFill)
                        .padding(horizontal = RadarSpace.inset, vertical = RadarSpace.inset),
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
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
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
        cornerRadius = RadarRadius.cornerPanel,
        contentPadding = PaddingValues(RadarSpace.edge),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.inset)) {
            Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.tight)) {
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
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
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

// ==================== Общая оболочка модальных штор (фон background, 8pt сетка, НОЛЬ тени) ====================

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
                .padding(horizontal = RadarSpace.edge)
                .padding(bottom = RadarSpace.edge),
        ) {
            content()
        }
    }
}

// ==================== 5. CameraDetailSheet (Stage 3: 1 шапка, 1 RowGroup фактов, QuietButton) ====================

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
    speedLimit: Int? = null,
    canCancelOwn: Boolean = false,
    onReportIssue: (camera: Camera, reason: String) -> Unit = { _, _ -> },
    onCancelOwnReport: (Camera) -> Unit = {},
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

    val typeTitle = RadarFormatting.cameraTypeTitle(camera.kind, lang)
    val addressSubtitle = remember(camera, isMobile, isCustom, typeTitle, isUz) {
        when {
            isMobile -> if (isUz) "Haydovchilar belgisi" else "Отметка водителей"
            camera.displayTitle.isNotBlank() && camera.displayTitle != typeTitle -> camera.displayTitle
            camera.city.isNotBlank() -> camera.city
            camera.region.isNotBlank() -> camera.region
            isCustom -> if (isUz) "Sizning kamerangiz" else "Ваша камера"
            else -> null
        }
    }

    val factsLine = remember(distMeters, camera, isCustom, isMobile, lang, isUz) {
        buildList {
            if (distMeters != null) {
                val d = RadarFormatting.distance(distMeters, lang)
                add(if (isUz) "sizdan $d" else "$d от вас")
            }
            if (isCustom) {
                add(if (isUz) "Sizning kamerangiz" else "Ваша камера")
            } else if (!isMobile) {
                val area = camera.city.ifBlank { camera.region }
                if (area.isNotBlank() && area != addressSubtitle) add(area)
            }
            camera.dir?.let { add(formatCompassHeading(it, isUz)) }
        }.joinToString(" · ")
    }

    val violations = camera.effectiveViolations

    RadarModalSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            // Единая шапка: тип + адрес (БЕЗ второго заголовка в теле!), отступ под шапкой строго RadarSpace.gap (8.dp)
            SheetHeader(
                title = typeTitle,
                subtitle = addressSubtitle,
                onClose = onDismiss,
                contentPadding = PaddingValues(bottom = RadarSpace.gap),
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
                                RadarUiIcon(name = "ellipsis", tint = colors.textSecondary, size = 14.dp)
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

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(RadarSpace.inset),
            ) {
            // ОДИН RowGroup для всех фактов (15sp), монетка камеры — единственное цветовое пятно
            RowGroup {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                ) {
                    CameraCoinIcon(
                        type = camera.kind,
                        size = 40.dp,
                        active = liveLookRevision >= 0 && camera.isActiveLiveMark(),
                        dashedRim = camera.isUnconfirmedLiveMark,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                    ) {
                        if (factsLine.isNotEmpty()) {
                            Text(
                                text = factsLine,
                                style = RadarTypography.body,
                                color = colors.textPrimary,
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
                                style = RadarTypography.body,
                                color = if (camera.isUnconfirmedMobile) colors.warning else colors.textSecondary,
                            )
                        } else if (factsLine.isEmpty()) {
                            Text(
                                text = if (isUz) "Statsionar nazorat" else "Стационарный контроль",
                                style = RadarTypography.body,
                                color = colors.textSecondary,
                            )
                        }
                    }
                    if (speedLimit != null && speedLimit > 0) {
                        SpeedLimitSign(limitKmh = speedLimit, size = 36.dp)
                    }
                }

                if (camera.isApproximate) {
                    RowDivider(insetStart = RadarSpace.edge)
                    RowItem(
                        title = if (isUz) "Joylashuv aniqlanmoqda — zaxira bilan ogohlantiramiz"
                        else "Место уточняется — предупреждаем с запасом",
                        titleRegular = true,
                        showChevron = false,
                        trailingContent = {
                            RadarUiIcon(
                                name = if (reviewExpanded) "chevronUp" else "chevronDown",
                                tint = colors.textTertiary,
                                size = 14.dp,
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
                            modifier = Modifier.padding(
                                start = RadarSpace.edge,
                                end = RadarSpace.edge,
                                bottom = RadarSpace.inset,
                            ),
                        )
                    }
                }

                if (!isMobile && violations.isNotEmpty()) {
                    RowDivider(insetStart = RadarSpace.edge)
                    RowItem(
                        title = if (isUz) "Bunday majmua nimalarni qayd etadi" else "Что умеет такой комплекс",
                        titleRegular = true,
                        showChevron = false,
                        trailingContent = {
                            RadarUiIcon(
                                name = if (violationsExpanded) "chevronUp" else "chevronDown",
                                tint = colors.textTertiary,
                                size = 14.dp,
                            )
                        },
                        onClick = { violationsExpanded = !violationsExpanded },
                    )
                    AnimatedVisibility(visible = violationsExpanded) {
                        Column(
                            modifier = Modifier.padding(
                                start = RadarSpace.edge,
                                end = RadarSpace.edge,
                                bottom = RadarSpace.inset,
                            ),
                            verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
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
                                modifier = Modifier.padding(top = RadarSpace.tight),
                            )
                        }
                    }
                }
            }

            // Действия по камере — тихие кнопки (QuietButton)
            if (isMobile) {
                if (canCancelOwn) {
                    QuietButton(
                        text = if (isUz) "Belgimni olib tashlash" else "Убрать мою отметку",
                        destructive = true,
                        onClick = {
                            onCancelOwnReport(camera)
                            onDismiss()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else if (feedbackSent) {
                    StatCard(contentPadding = PaddingValues(RadarSpace.edge)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                    ) {
                        QuietButton(
                            text = if (isUz) "Turibdi" else "Стоит",
                            onClick = {
                                feedbackSent = true
                                onVoteMobile(camera, 1)
                            },
                            modifier = Modifier.weight(1f),
                        )
                        QuietButton(
                            text = if (isUz) "Endi yoʻq" else "Уже нет",
                            onClick = {
                                feedbackSent = true
                                onVoteMobile(camera, -1)
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            } else if (isCustom) {
                QuietButton(
                    text = if (isUz) "Kamerani oʻchirish" else "Удалить камеру",
                    destructive = true,
                    onClick = { pendingConfirm = CameraConfirmDialog.DELETE_CUSTOM },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                if (feedbackSent) {
                    StatCard(contentPadding = PaddingValues(RadarSpace.edge)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                    ) {
                        QuietButton(
                            text = if (isUz) "Notoʻgʻri joy" else "Неверное место",
                            onClick = {
                                feedbackSent = true
                                onReportIssue(camera, "wrong_place")
                            },
                            modifier = Modifier.weight(1f),
                        )
                        QuietButton(
                            text = if (isUz) "Kamera yoʻq" else "Камеры нет",
                            onClick = { pendingConfirm = CameraConfirmDialog.GONE },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                QuietButton(
                    text = if (isUz) "Xaritamdan yashirish" else "Скрыть на моей карте",
                    destructive = true,
                    onClick = { pendingConfirm = CameraConfirmDialog.HIDE },
                    modifier = Modifier.fillMaxWidth(),
                )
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
    }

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
                                onReportIssue(camera, "gone")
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

// ==================== 6. TripodPlaceSheet (Stage 3: 1 шапка + 1 связное предложение 15sp) ====================

@Composable
fun TripodPlaceSheet(
    hotspot: TripodHotspot,
    isUz: Boolean,
    onDismiss: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val summary = remember(hotspot, isUz) {
        val peak = when (hotspot.peak) {
            0 -> if (isUz) "kechasi" else "ночью"
            1 -> if (isUz) "ertalab" else "утром"
            2 -> if (isUz) "kunduzi" else "днём"
            3 -> if (isUz) "kechqurun" else "вечером"
            else -> null
        }
        if (isUz) {
            when {
                peak != null && hotspot.days >= 2 ->
                    "Haydovchilar bu yerda uchoyoqni tez-tez, ayniqsa $peak koʻrishgan. Yana paydo boʻlsa, oldindan ogohlantiramiz."
                hotspot.n >= 3 ->
                    "Haydovchilar bu joyda uchoyoqni bir necha bor belgilashgan. Yana paydo boʻlsa, oldindan ogohlantiramiz."
                else ->
                    "Bu uchastkada koʻchma radar tez-tez uchraydi. Paydo boʻlsa, oldindan ogohlantiramiz."
            }
        } else {
            when {
                peak != null && hotspot.days >= 2 ->
                    "Водители не раз отмечали здесь треногу, чаще $peak. Предупредим заранее, если снова появится."
                hotspot.n >= 3 ->
                    "Водители не раз отмечали здесь треногу. Предупредим заранее, если снова появится."
                else ->
                    "На этом участке часто ставят передвижной радар. Предупредим заранее, если появится."
            }
        }
    }

    RadarModalSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.inset),
        ) {
            SheetHeader(
                title = if (isUz) "Bu yerda tez-tez uchoyoq qoʻyiladi" else "Здесь часто ставят треногу",
                onClose = onDismiss,
            )
            StatCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                ) {
                    CameraCoinIcon(
                        type = CameraType.Tripod,
                        size = 40.dp,
                        active = false,
                    )
                    Text(
                        text = summary,
                        style = RadarTypography.body,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

// ==================== 7. AlongRouteSheet & LongTripSheet (Stage 3: SheetHeader, ChoiceChip, RowGroup) ====================

private enum class AlongFilter { ALL, FUEL, HOTEL, FOOD }

private data class CorridorVenue(
    val venue: Venue,
    val alongMeters: Double,
    val offsetMeters: Double,
    val cngStatus: CngStationDto? = null,
)

private fun fuelKindsFor(energy: VehicleEnergy): List<Venue.Kind> = when (energy) {
    VehicleEnergy.CNG -> listOf(Venue.Kind.CNG, Venue.Kind.FUEL)
    VehicleEnergy.LPG -> listOf(Venue.Kind.LPG, Venue.Kind.FUEL)
    VehicleEnergy.ELECTRIC -> listOf(Venue.Kind.CHARGING)
    VehicleEnergy.HYBRID -> listOf(Venue.Kind.FUEL, Venue.Kind.CHARGING)
    else -> listOf(Venue.Kind.FUEL, Venue.Kind.CNG, Venue.Kind.LPG)
}

private fun queryWordFor(kind: Venue.Kind): String = when (kind) {
    Venue.Kind.FUEL -> "азс"
    Venue.Kind.CNG -> "метан"
    Venue.Kind.LPG -> "пропан"
    Venue.Kind.CHARGING -> "зарядка"
    Venue.Kind.HOTEL -> "гостиница"
    Venue.Kind.FOOD -> "кафе"
    else -> kind.searchWords.firstOrNull().orEmpty()
}

private fun collectCorridorVenues(
    routeCoordinates: List<GeoPoint>,
    minAlongMeters: Double,
    kinds: List<Venue.Kind>,
    searchIndex: SearchIndex?,
    cngStations: List<CngStationDto>,
    limit: Int = 30,
): List<CorridorVenue> {
    if (routeCoordinates.size < 2 || searchIndex == null) return emptyList()
    val mercator = routeCoordinates.map { MercatorPoint.from(it) }
    val cumulative = DoubleArray(routeCoordinates.size)
    var acc = 0.0
    for (i in 1 until routeCoordinates.size) {
        acc += GeoMath.fastDistance(routeCoordinates[i - 1], routeCoordinates[i])
        cumulative[i] = acc
    }
    val sampleCount = 3
    val anchors = (0 until sampleCount).map { idx ->
        val pos = ((routeCoordinates.lastIndex.toDouble() * idx) / (sampleCount - 1).coerceAtLeast(1)).roundToInt()
            .coerceIn(0, routeCoordinates.lastIndex)
        routeCoordinates[pos]
    }.distinct()

    val seen = HashSet<String>()
    val candidates = ArrayList<Venue>()
    for (kind in kinds) {
        val word = queryWordFor(kind)
        if (word.isEmpty()) continue
        for (anchor in anchors) {
            val hits = searchIndex.search(word, near = anchor, streetLimit = 0, venueLimit = 80).venues
            for (v in hits) {
                if (v.kind == kind && seen.add(v.id)) candidates.add(v)
            }
        }
    }

    val out = ArrayList<CorridorVenue>()
    for (venue in candidates) {
        val proj = RouteProjection.project(
            point = venue.point,
            coords = routeCoordinates,
            mercator = mercator,
            cumulative = cumulative,
            allowFullScan = true,
        )
        if (proj.deviationMeters > AppConfig.CORRIDOR_VENUE_METERS) continue
        if (proj.along < minAlongMeters) continue
        val cng = if (venue.kind == Venue.Kind.CNG) {
            cngStations.firstOrNull { GeoMath.fastDistance(venue.point, GeoPoint(it.lat, it.lon)) <= 180.0 }
        } else {
            null
        }
        out.add(CorridorVenue(venue = venue, alongMeters = proj.along, offsetMeters = proj.deviationMeters, cngStatus = cng))
    }
    return out.sortedBy { it.alongMeters }.take(limit)
}

private fun formatCngTag(dto: CngStationDto, isUz: Boolean): String? {
    val parts = buildList {
        when (dto.status) {
            "gas" -> add(if (isUz) "gaz bor" else "есть газ")
            "nogas" -> add(if (isUz) "gaz yoʻq" else "нет газа")
        }
        val q = dto.queue
        if (q != null && q > 0) {
            add(if (isUz) "navbat ~$q daq" else "очередь ~$q мин")
        }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

@Composable
fun AlongRouteSheet(
    routeCoordinates: List<GeoPoint>,
    currentAlongMeters: Double,
    vehicleEnergy: VehicleEnergy,
    searchIndex: SearchIndex?,
    cngStations: List<CngStationDto>,
    isUz: Boolean,
    onAddStop: (GeoPoint, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val lang = if (isUz) "uz" else "ru"
    var filter by remember { mutableStateOf(AlongFilter.ALL) }

    val fuelLabel = remember(vehicleEnergy, isUz) {
        when (vehicleEnergy) {
            VehicleEnergy.ELECTRIC -> if (isUz) "Quvvatlash" else "Зарядки"
            VehicleEnergy.CNG -> if (isUz) "Metan" else "Метан"
            VehicleEnergy.LPG -> if (isUz) "Propan" else "Пропан"
            else -> if (isUz) "Zapravkalar" else "Заправки"
        }
    }

    val kinds = remember(filter, vehicleEnergy) {
        when (filter) {
            AlongFilter.ALL -> (fuelKindsFor(vehicleEnergy) + listOf(Venue.Kind.HOTEL, Venue.Kind.FOOD)).distinct()
            AlongFilter.FUEL -> fuelKindsFor(vehicleEnergy)
            AlongFilter.HOTEL -> listOf(Venue.Kind.HOTEL)
            AlongFilter.FOOD -> listOf(Venue.Kind.FOOD)
        }
    }

    val items = remember(routeCoordinates, currentAlongMeters, kinds, searchIndex, cngStations) {
        collectCorridorVenues(
            routeCoordinates = routeCoordinates,
            minAlongMeters = (currentAlongMeters - 200.0).coerceAtLeast(0.0),
            kinds = kinds,
            searchIndex = searchIndex,
            cngStations = cngStations,
            limit = 30,
        )
    }

    RadarModalSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.inset),
        ) {
            SheetHeader(
                title = if (isUz) "Yoʻl-yoʻlakay" else "По пути",
                onClose = onDismiss,
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
            ) {
                ChoiceChip(
                    label = if (isUz) "Barchasi" else "Все",
                    selected = filter == AlongFilter.ALL,
                    onClick = { filter = AlongFilter.ALL },
                )
                ChoiceChip(
                    label = fuelLabel,
                    selected = filter == AlongFilter.FUEL,
                    onClick = { filter = AlongFilter.FUEL },
                )
                ChoiceChip(
                    label = if (isUz) "Mehmonxona" else "Гостиницы",
                    selected = filter == AlongFilter.HOTEL,
                    onClick = { filter = AlongFilter.HOTEL },
                )
                ChoiceChip(
                    label = if (isUz) "Kafe" else "Кафе",
                    selected = filter == AlongFilter.FOOD,
                    onClick = { filter = AlongFilter.FOOD },
                )
            }

            if (items.isEmpty()) {
                EmptyState(
                    icon = "routeArrow",
                    title = if (isUz) "Yoʻl boʻyida joylar topilmadi" else "По пути ничего не нашлось",
                    message = if (isUz) {
                        "Boshqa toifani tanlang yoki yoʻnalish boʻylab oldinga harakatlaning."
                    } else {
                        "Попробуйте другую категорию или посмотрите дальше по маршруту."
                    },
                    inCard = false,
                )
            } else {
                RowGroup {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp),
                    ) {
                        itemsIndexed(items, key = { _, item -> item.venue.id }) { idx, item ->
                            if (idx > 0) RowDivider()
                            val ahead = (item.alongMeters - currentAlongMeters).coerceAtLeast(0.0)
                            val title = item.venue.name.ifBlank { venueKindTitle(item.venue.kind, isUz) }
                            val distPart = if (isUz) {
                                "${RadarFormatting.distance(ahead, lang)} dan"
                            } else {
                                "через ${RadarFormatting.distance(ahead, lang)}"
                            }
                            val offsetPart = if (item.offsetMeters >= 150.0) {
                                val off = RadarFormatting.distance(item.offsetMeters, lang)
                                if (isUz) "$off chetda" else "$off в сторону"
                            } else {
                                null
                            }
                            val cngPart = item.cngStatus?.let { formatCngTag(it, isUz) }
                            val subtitle = listOfNotNull(distPart, offsetPart, cngPart).joinToString(" · ")

                            RowItem(
                                title = title,
                                subtitle = subtitle,
                                showChevron = false,
                                leadingContent = {
                                    IconTile(
                                        icon = venueKindGlyph(item.venue.kind),
                                        tone = IconTone.ofVenueKind(item.venue.kind),
                                    )
                                },
                                trailingContent = {
                                    PillButton(
                                        text = if (isUz) "Kirib oʻtish" else "Заехать",
                                        style = PillButtonStyle.QUIET,
                                        onClick = {
                                            onAddStop(item.venue.point, title)
                                            onDismiss()
                                        },
                                    )
                                },
                                onClick = {
                                    onAddStop(item.venue.point, title)
                                    onDismiss()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun LongTripSheet(
    route: RouteOption,
    routeCameras: List<RouteCameraEntry>,
    vehicleEnergy: VehicleEnergy,
    searchIndex: SearchIndex?,
    cngStations: List<CngStationDto>,
    regions: List<RegionCatalog.Region>,
    downloadedRegionIds: Set<String>,
    isUz: Boolean,
    onAddStop: (GeoPoint, String) -> Unit,
    onSelectCamera: (Camera) -> Unit,
    onDismiss: () -> Unit,
    liveLookRevision: Int = 0,
) {
    val colors = LocalRadarColors.current
    val lang = if (isUz) "uz" else "ru"

    val fuelStops = remember(route.points, vehicleEnergy, searchIndex, cngStations) {
        collectCorridorVenues(
            routeCoordinates = route.points,
            minAlongMeters = 1_000.0,
            kinds = fuelKindsFor(vehicleEnergy),
            searchIndex = searchIndex,
            cngStations = cngStations,
            limit = 6,
        )
    }

    val regionSummary = remember(regions, downloadedRegionIds, lang, isUz) {
        if (regions.isEmpty()) null else {
            val names = RouteCorridor.shortNames(regions.map { it.title(lang) })
            val missingCount = regions.count { it.id !in downloadedRegionIds }
            val listText = names.joinToString(" → ")
            if (missingCount > 0) {
                val tail = if (isUz) "$missingCount ta hudud oflayn yuklanmagan" else "без офлайн-карты: $missingCount"
                "$listText · $tail"
            } else {
                listText
            }
        }
    }

    RadarModalSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.inset),
        ) {
            SheetHeader(
                title = if (isUz) "Uzoq yoʻl oldidan" else "Перед дальней дорогой",
                onClose = onDismiss,
            )

            StatCard {
                Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                    Text(
                        text = "${RadarFormatting.distance(route.distanceMeters, lang)} · ${RadarFormatting.duration(route.durationSeconds, lang)}",
                        style = RadarTypography.headlineNumeral,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = if (routeCameras.isEmpty()) {
                            if (isUz) "Yoʻnalishda kameralar topilmadi" else "Камер на маршруте не найдено"
                        } else {
                            camerasCountLabel(routeCameras.size, isUz)
                        },
                        style = RadarTypography.body,
                        color = colors.textSecondary,
                    )
                    if (regionSummary != null) {
                        Text(
                            text = regionSummary,
                            style = RadarTypography.body,
                            color = colors.textSecondary,
                        )
                    }
                }
            }

            if (fuelStops.isNotEmpty()) {
                GroupTitle(
                    text = when (vehicleEnergy) {
                        VehicleEnergy.ELECTRIC -> if (isUz) "Yoʻldagi quvvatlash" else "Зарядки по пути"
                        VehicleEnergy.CNG -> if (isUz) "Yoʻldagi metan" else "Метан по пути"
                        VehicleEnergy.LPG -> if (isUz) "Yoʻldagi propan" else "Пропан по пути"
                        else -> if (isUz) "Yoʻldagi zapravkalar" else "Заправки по пути"
                    },
                )
                RowGroup {
                    fuelStops.forEachIndexed { idx, item ->
                        if (idx > 0) RowDivider()
                        val title = item.venue.name.ifBlank { venueKindTitle(item.venue.kind, isUz) }
                        val kmText = if (isUz) {
                            "${RadarFormatting.distance(item.alongMeters, lang)} da"
                        } else {
                            "на ${RadarFormatting.distance(item.alongMeters, lang)}"
                        }
                        val cngPart = item.cngStatus?.let { formatCngTag(it, isUz) }
                        val subtitle = listOfNotNull(kmText, cngPart).joinToString(" · ")
                        RowItem(
                            title = title,
                            subtitle = subtitle,
                            showChevron = false,
                            leadingContent = {
                                IconTile(
                                    icon = venueKindGlyph(item.venue.kind),
                                    tone = IconTone.ofVenueKind(item.venue.kind),
                                )
                            },
                            trailingContent = {
                                PillButton(
                                    text = if (isUz) "Kirib oʻtish" else "Заехать",
                                    style = PillButtonStyle.QUIET,
                                    onClick = {
                                        onAddStop(item.venue.point, title)
                                        onDismiss()
                                    },
                                )
                            },
                            onClick = {
                                onAddStop(item.venue.point, title)
                                onDismiss()
                            },
                        )
                    }
                }
            }

            if (routeCameras.isNotEmpty()) {
                GroupTitle(text = if (isUz) "Yoʻldagi kameralar" else "Камеры на маршруте")
                RowGroup {
                    routeCameras.take(20).forEachIndexed { idx, entry ->
                        if (idx > 0) RowDivider()
                        val kmText = RadarFormatting.distance(entry.alongMeters, lang)
                        RowItem(
                            title = entry.camera.displayTitle.ifBlank { RadarFormatting.cameraTypeTitle(entry.camera.kind, lang) },
                            subtitle = RadarFormatting.cameraTypeTitle(entry.camera.kind, lang),
                            trailingValue = kmText,
                            showChevron = false,
                            leadingContent = {
                                CameraCoinIcon(
                                    type = entry.camera.kind,
                                    size = 30.dp,
                                    active = liveLookRevision >= 0 && entry.camera.isActiveLiveMark(),
                                    dashedRim = entry.camera.isUnconfirmedLiveMark,
                                )
                            },
                            onClick = {
                                onDismiss()
                                onSelectCamera(entry.camera)
                            },
                        )
                    }
                }
            }

            Text(
                text = if (isUz) {
                    "Aloqa uziladigan hududlar uchun oflayn xaritalarni oldindan yuklab oling."
                } else {
                    "Офлайн-карты областей и база камер работают в дороге без связи."
                },
                style = RadarTypography.caption,
                color = colors.textSecondary,
                modifier = Modifier.padding(horizontal = RadarSpace.tight),
            )
        }
    }
}

// ==================== 8. MapLayersSheet (нейтральные плитки IconTone.NEUTRAL, 8pt сетка) ====================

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
            verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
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
                    modifier = Modifier.padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
                )
                RowDivider(insetStart = RadarSpace.edge)
                SettingsToggleRow(
                    title = if (isUz) "Tirbandlik" else "Пробки",
                    icon = "map",
                    iconTone = IconTone.NEUTRAL,
                    checked = appState.trafficLayerEnabled,
                    onCheckedChange = onToggleTraffic,
                )
                RowDivider()
                SettingsToggleRow(
                    title = if (isUz) "Kafe va doʻkonlar" else "Кафе и магазины",
                    icon = "cafe",
                    iconTone = IconTone.NEUTRAL,
                    checked = appState.placesLayerEnabled,
                    onCheckedChange = onTogglePlaces,
                )
                RowDivider()
                SettingsToggleRow(
                    title = if (isUz) "Binolar" else "Здания",
                    icon = "home",
                    iconTone = IconTone.NEUTRAL,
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
                    iconTone = IconTone.NEUTRAL,
                    checked = appState.drive3DEnabled,
                    onCheckedChange = onToggleDrive3d,
                )
            }

            GroupTitle(text = if (isUz) "Tugmalar" else "Кнопки")
            RowGroup {
                SettingsToggleRow(
                    title = if (isUz) "Masshtab +/−" else "Масштаб +/−",
                    icon = "plus",
                    iconTone = IconTone.NEUTRAL,
                    checked = appState.showZoomButtons,
                    onCheckedChange = onToggleZoomButtons,
                )
            }

            Spacer(Modifier.height(RadarSpace.tight))
            RowGroup {
                RowItem(
                    title = if (isUz) "Tirbandlik belgilari" else "Обозначения пробок",
                    icon = "infoCircle",
                    iconTone = IconTone.NEUTRAL,
                    titleRegular = true,
                    onClick = onOpenTrafficLegend,
                )
            }
        }
    }
}

// ==================== 9. NearbyCamerasSheet ====================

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

// ==================== 10. RouteCamerasSheet ====================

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
            verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
        ) {
            SheetHeader(
                title = if (isUz) "Yoʻldagi kameralar" else "Камеры на маршруте",
                subtitle = if (ahead.isNotEmpty()) {
                    if (isUz) "oldinda ${ahead.size}" else "впереди ${ahead.size}"
                } else {
                    null
                },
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

// ==================== 11. TrafficLegendSheet ====================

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
            verticalArrangement = Arrangement.spacedBy(RadarSpace.inset),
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
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(32.dp)
                                .height(8.dp)
                                .clip(RoundedCornerShape(50))
                                .background(TrafficColors.levelColor(score.level, day)),
                        )
                        Text(
                            text = headline,
                            style = RadarTypography.headline,
                            color = colors.textPrimary,
                        )
                    }
                    Spacer(Modifier.height(RadarSpace.tight))
                    Text(
                        text = if (isUz) "Hozirgi haydovchilar maʼlumoti boʻyicha" else "По данным водителей сейчас",
                        style = RadarTypography.body,
                        color = colors.textSecondary,
                    )
                }
            }

            StatCard {
                Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.inset)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.edge),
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
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.edge),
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
                    HorizontalDivider(thickness = 1.dp, color = colors.stroke)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(24.dp)
                                .height(4.dp)
                                .clip(RoundedCornerShape(50))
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
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
    ) {
        Box(
            modifier = Modifier
                .width(24.dp)
                .height(8.dp)
                .clip(RoundedCornerShape(50))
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
