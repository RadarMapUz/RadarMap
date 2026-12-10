package uz.radarmap.feature.settings

import android.Manifest
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import uz.radarmap.audio.AlertPlayer
import uz.radarmap.audio.VoicePackManager
import uz.radarmap.data.AlertMode
import uz.radarmap.data.AppSettings
import uz.radarmap.data.AppSettingsState
import uz.radarmap.data.AudioOutputRoute
import uz.radarmap.data.BackgroundAlertMode
import uz.radarmap.data.CameraFilter
import uz.radarmap.data.CameraStore
import uz.radarmap.data.CursorStyle
import uz.radarmap.data.FineStore
import uz.radarmap.data.MapAppearance
import uz.radarmap.data.OverspeedVoice
import uz.radarmap.data.PlaceSlot
import uz.radarmap.data.SecretStore
import uz.radarmap.data.Storage
import uz.radarmap.data.TripStartMode
import uz.radarmap.data.TripStore
import uz.radarmap.data.UserPlacesAndCarStore
import uz.radarmap.data.VoiceGender
import uz.radarmap.data.VoiceMode
import uz.radarmap.designsystem.CloseButton
import uz.radarmap.designsystem.FormHeader
import uz.radarmap.designsystem.FormNote
import uz.radarmap.designsystem.IconTile
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.MeCursorCanvas
import uz.radarmap.designsystem.MeterBar
import uz.radarmap.designsystem.PillButton
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSegmentedControl
import uz.radarmap.designsystem.RadarSpace
import uz.radarmap.designsystem.RadarTheme
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RowDivider
import uz.radarmap.designsystem.RowItem
import uz.radarmap.designsystem.RowMetrics
import uz.radarmap.designsystem.SettingsToggleRow
import uz.radarmap.designsystem.StatCard
import uz.radarmap.domain.RegionCatalog
import uz.radarmap.domain.VoiceLanguage
import uz.radarmap.location.GeofenceManager
import uz.radarmap.location.LocationEngine
import uz.radarmap.location.MotionActivityService
import uz.radarmap.map.R as MapR
import uz.radarmap.network.OfflineRegionService
import uz.radarmap.network.RemoteSyncService
import uz.radarmap.network.TelemetryAndShareService
import kotlin.math.abs
import kotlin.math.roundToInt

private val OVERSPEED_STEPS = listOf(0, 5, 10, 15, 20)

@Composable
internal fun SettingsSubPageRouter(
    destination: SettingsDestination,
    isUz: Boolean,
    appState: AppSettingsState,
    settings: AppSettings,
    storage: Storage,
    secretStore: SecretStore,
    cameraStore: CameraStore,
    tripStore: TripStore,
    fineStore: FineStore,
    userStore: UserPlacesAndCarStore,
    offlineRegionService: OfflineRegionService,
    shareService: TelemetryAndShareService,
    remoteSyncService: RemoteSyncService,
    alertPlayer: AlertPlayer,
    locationEngine: LocationEngine,
    resumeTick: Int,
    onRequestRefreshPermissions: () -> Unit,
    onNavigateTo: (SettingsDestination) -> Unit,
    onOpenFeedback: () -> Unit,
    onOpenPlacePicker: (PlaceSlot) -> Unit,
    onOpenFines: (() -> Unit)?,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    when (destination) {
        is SettingsDestination.Page -> when (destination.page) {
            SettingsPage.CAMERAS_AND_SOUND -> CamerasSoundPage(
                isUz = isUz,
                appState = appState,
                settings = settings,
                cameraStore = cameraStore,
                alertPlayer = alertPlayer,
                locationEngine = locationEngine,
                resumeTick = resumeTick,
                onOpenHiddenCameras = { onNavigateTo(SettingsDestination.HiddenCameras) },
                onBack = onBack,
                onClose = onClose,
            )
            SettingsPage.TRIP_AND_CAR -> TripSettingsPage(
                isUz = isUz,
                appState = appState,
                settings = settings,
                locationEngine = locationEngine,
                resumeTick = resumeTick,
                onRefreshPermissions = onRequestRefreshPermissions,
                onBack = onBack,
                onClose = onClose,
            )
            SettingsPage.ROUTE -> RouteSettingsPage(
                isUz = isUz,
                appState = appState,
                settings = settings,
                resumeTick = resumeTick,
                onBack = onBack,
                onClose = onClose,
            )
            SettingsPage.MAP_AND_CURSOR -> MapSettingsPage(
                isUz = isUz,
                appState = appState,
                settings = settings,
                onBack = onBack,
                onClose = onClose,
            )
            SettingsPage.OFFLINE_MAPS -> OfflineMapsPage(
                isUz = isUz,
                appState = appState,
                userStore = userStore,
                locationEngine = locationEngine,
                offlineRegionService = offlineRegionService,
                onBack = onBack,
                onClose = onClose,
            )
            SettingsPage.MY_PLACES -> PlacesSettingsPage(
                isUz = isUz,
                appState = appState,
                settings = settings,
                userStore = userStore,
                onOpenPlacePicker = onOpenPlacePicker,
                onBack = onBack,
                onClose = onClose,
            )
            SettingsPage.VEHICLE -> EnergySettingsPage(
                isUz = isUz,
                appState = appState,
                settings = settings,
                fineStore = fineStore,
                userStore = userStore,
                onOpenMaintenance = { onNavigateTo(SettingsDestination.Maintenance) },
                onOpenFines = onOpenFines,
                onBack = onBack,
                onClose = onClose,
            )
            SettingsPage.FAMILY_SHARE -> FamilyShareSettingsPage(
                isUz = isUz,
                appState = appState,
                settings = settings,
                storage = storage,
                secretStore = secretStore,
                userStore = userStore,
                onOpenRecipient = { id -> onNavigateTo(SettingsDestination.FamilyRecipientDetail(id)) },
                onBack = onBack,
                onClose = onClose,
            )
            SettingsPage.LEARNING -> LearningSettingsPage(
                isUz = isUz,
                appState = appState,
                settings = settings,
                tripStore = tripStore,
                onBack = onBack,
                onClose = onClose,
            )
            SettingsPage.HISTORY_BACKUP -> TripHistorySettingsPage(
                isUz = isUz,
                appState = appState,
                settings = settings,
                tripStore = tripStore,
                cameraStore = cameraStore,
                onBack = onBack,
                onClose = onClose,
            )
            SettingsPage.PRIVACY -> PrivacySettingsPage(
                isUz = isUz,
                appState = appState,
                settings = settings,
                onBack = onBack,
                onClose = onClose,
            )
            SettingsPage.LANGUAGE -> LanguageSettingsPage(
                isUz = isUz,
                appState = appState,
                settings = settings,
                onBack = onBack,
                onClose = onClose,
            )
            SettingsPage.NOTIFICATIONS -> NotificationsSettingsPage(
                isUz = isUz,
                appState = appState,
                storage = storage,
                resumeTick = resumeTick,
                onNavigateTo = onNavigateTo,
                onBack = onBack,
                onClose = onClose,
            )
            SettingsPage.PERMISSIONS -> PermissionsSettingsPage(
                isUz = isUz,
                resumeTick = resumeTick,
                onRefreshPermissions = onRequestRefreshPermissions,
                onBack = onBack,
                onClose = onClose,
            )
            SettingsPage.HELP_FAQ -> HelpSettingsPage(
                isUz = isUz,
                onNavigateTo = onNavigateTo,
                onOpenFeedback = onOpenFeedback,
                onBack = onBack,
                onClose = onClose,
            )
            SettingsPage.FEEDBACK -> FeedbackFormSheet(
                isUz = isUz,
                shareService = shareService,
                onDismiss = onBack,
            )
            SettingsPage.ABOUT -> AboutSettingsPage(
                isUz = isUz,
                cameraStore = cameraStore,
                onOpenDatabase = { onNavigateTo(SettingsDestination.Database) },
                onOpenDataSources = { onNavigateTo(SettingsDestination.DataSources) },
                onOpenLicenses = { onNavigateTo(SettingsDestination.Licenses) },
                onBack = onBack,
                onClose = onClose,
            )
        }
        is SettingsDestination.FamilyRecipientDetail -> FamilyRecipientPage(
            recipientId = destination.recipientId,
            isUz = isUz,
            storage = storage,
            secretStore = secretStore,
            userStore = userStore,
            shareService = shareService,
            onBack = onBack,
            onClose = onClose,
        )
        SettingsDestination.Maintenance -> MaintenancePage(
            isUz = isUz,
            userStore = userStore,
            onBack = onBack,
            onClose = onClose,
        )
        SettingsDestination.Database -> DatabaseSettingsPage(
            isUz = isUz,
            storage = storage,
            cameraStore = cameraStore,
            remoteSyncService = remoteSyncService,
            onOpenHidden = { onNavigateTo(SettingsDestination.HiddenCameras) },
            onBack = onBack,
            onClose = onClose,
        )
        SettingsDestination.HiddenCameras -> HiddenCamerasPage(
            isUz = isUz,
            cameraStore = cameraStore,
            onBack = onBack,
            onClose = onClose,
        )
        SettingsDestination.DataSources -> DataSourcesPage(
            isUz = isUz,
            onOpenLicenses = { onNavigateTo(SettingsDestination.Licenses) },
            onBack = onBack,
            onClose = onClose,
        )
        SettingsDestination.Licenses -> LicensesPage(
            isUz = isUz,
            onOpenLicense = { id -> onNavigateTo(SettingsDestination.LicenseText(id)) },
            onBack = onBack,
            onClose = onClose,
        )
        is SettingsDestination.LicenseText -> LicenseTextPage(
            licenseId = destination.licenseId,
            isUz = isUz,
            onBack = onBack,
            onClose = onClose,
        )
    }
}

// ============================================================================
// 1. Камеры и звук (1:1 с s34-1210/SettingsPages.swift: единый словарь голоса)
// ============================================================================

@Composable
private fun CamerasSoundPage(
    isUz: Boolean,
    appState: AppSettingsState,
    settings: AppSettings,
    cameraStore: CameraStore,
    alertPlayer: AlertPlayer,
    locationEngine: LocationEngine,
    resumeTick: Int,
    onOpenHiddenCameras: () -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tripState by locationEngine.tripState.collectAsStateWithLifecycle()
    val alertState by locationEngine.alertState.collectAsStateWithLifecycle()
    val cameras by cameraStore.cameras.collectAsStateWithLifecycle()
    val voiceLang = if (isUz) VoiceLanguage.UZ else VoiceLanguage.RU
    val permSnap = remember(resumeTick) { readPermissionSnapshot(context) }
    val hasRecordedVoicePack = remember(voiceLang) {
        alertPlayer.voicePackManager.hasPackForLanguage(voiceLang)
    }
    val isPhoneVolumeMuted = remember(resumeTick, appState.audioOutputRoute) {
        alertPlayer.isOutputVolumeMuted()
    }
    val gmsSupported = remember(context) {
        GeofenceManager(context).isSupported && MotionActivityService(context).isSupported
    }

    val hiddenCount = remember(cameras) { cameraStore.hiddenCameraIds().size }

    // Паритет с iOS 3d81daa5: при «При превышении» скрытая «Длина фраз» держится на «Авто»,
    // чтобы прежний выбор «Коротко» (CITY) не глушил трассовый контекст.
    LaunchedEffect(appState.voiceMode, appState.alertMode) {
        if (appState.voiceMode == VoiceMode.SMART && appState.alertMode != AlertMode.AUTO) {
            settings.setAlertMode(AlertMode.AUTO)
        }
    }

    val voiceDetailFooter = when (appState.voiceMode) {
        VoiceMode.ALWAYS -> if (isUz) {
            "Oldindagi har bir kamera haqida aytadi. Ibora uzunligi — pastda: «Avto» shahar va trassani oʻzi ajratadi."
        } else {
            "Говорит о каждой камере. Длина фраз — ниже: «Авто» сама различает город и трассу."
        }
        VoiceMode.SMART -> if (isUz) {
            "Chegarada musiqani uzmaydi. Tezlik oshganda (sekinlashmasangiz signal beradi) va kutilmagan radarlarda ogohlantiradi."
        } else {
            "Не перебивает музыку в лимите. Предупреждает при превышении (пиликает, если не сбрасываете) и о внезапных радарах."
        }
        VoiceMode.OFF -> if (isUz) {
            "Soʻzsiz: kamerani panel koʻrsatadi, tebranish bildiradi."
        } else {
            "Без слов: камеру показывает панель, отмечает вибрация."
        }
    }

    SettingsSubPageScaffold(
        title = if (isUz) "Kameralar va ovoz" else "Камеры и звук",
        onBack = onBack,
        onClose = onClose,
    ) {
        if (appState.muteUntilTripEnd) {
            val inTrip = tripState.isActive
            SettingsSection {
                RowItem(
                    icon = "speakerOff",
                    iconTint = colors.warning,
                    iconTone = RadarTheme.attentionTone,
                    title = if (inTrip) {
                        if (isUz) "Ovoz safar oxirigacha oʻchirilgan" else "Звук выключен до конца поездки"
                    } else {
                        if (isUz) "Ovoz safar boshlanguncha oʻchirilgan" else "Звук выключен до начала поездки"
                    },
                    subtitle = if (inTrip) {
                        if (isUz) "Safar tugagach oʻzi yoqiladi." else "Вернётся сам, когда поездка закончится."
                    } else {
                        if (isUz) "Safar boshlangach oʻzi yoqiladi." else "Вернётся сам, когда поездка начнётся."
                    },
                    showChevron = false,
                )
                RowDivider(insetStart = RadarSpace.edge)
                SettingsActionRow(
                    title = if (isUz) "Hozir yoqish" else "Включить сейчас",
                    onClick = {
                        scope.launch {
                            settings.setMuteUntilTripEnd(false)
                            settings.setSoundEnabled(true)
                        }
                    },
                )
            }
        }

        // Единый словарь голоса: «Обо всех / При превышении / Без голоса»
        SettingsSection(
            header = if (isUz) "Kameralar haqida ovoz" else "Голос о камерах",
            footer = voiceDetailFooter,
        ) {
            val voiceModes = listOf(VoiceMode.ALWAYS, VoiceMode.SMART, VoiceMode.OFF)
            voiceModes.forEachIndexed { idx, mode ->
                if (idx > 0) RowDivider(insetStart = RadarSpace.edge)
                SettingsChoiceRow(
                    title = voiceModeLabel(mode, isUz),
                    selected = appState.voiceMode == mode,
                    onClick = {
                        scope.launch {
                            settings.setMuteUntilTripEnd(false)
                            settings.setSoundEnabled(true)
                            settings.setVoiceMode(mode)
                            if (mode == VoiceMode.SMART) {
                                settings.setAlertMode(AlertMode.AUTO)
                            }
                        }
                    },
                )
            }
        }

        // Секция «Как говорить»: «Длина фраз» — только при «Обо всех» (паритет с iOS aea827f5 + 3d81daa5),
        // «Ночью короче» и голос диктора — при включённом голосе.
        if (appState.voiceMode != VoiceMode.OFF) {
            SettingsSection(header = if (isUz) "Qanday aytish" else "Как говорить") {
                val showAlertLength = appState.voiceMode == VoiceMode.ALWAYS
                if (showAlertLength) {
                    val lengthModes = listOf(AlertMode.AUTO, AlertMode.CITY, AlertMode.HIGHWAY)
                    SettingsSegmentRow(
                        title = if (isUz) "Ibora uzunligi" else "Длина фраз",
                        options = listOf(
                            if (isUz) "Avto" else "Авто",
                            if (isUz) "Qisqa" else "Коротко",
                            if (isUz) "Batafsil" else "Подробно",
                        ),
                        selectedIndex = lengthModes.indexOf(appState.alertMode).coerceAtLeast(0),
                        onSelect = { idx -> scope.launch { settings.setAlertMode(lengthModes[idx]) } },
                    )
                    RowDivider(insetStart = RadarSpace.edge)
                }
                SettingsToggleRow(
                    title = if (isUz) "Kechasi qisqaroq" else "Ночью короче",
                    subtitle = if (isUz) "quyosh botgach «Kamera, 300 metr»" else "после заката «Камера, 300 метров»",
                    checked = appState.nightVoiceEnabled,
                    onCheckedChange = { v -> scope.launch { settings.setNightVoiceEnabled(v) } },
                )
                if (hasRecordedVoicePack) {
                    RowDivider(insetStart = RadarSpace.edge)
                    SettingsSegmentRow(
                        title = if (isUz) "Diktor ovozi" else "Голос диктора",
                        options = listOf(
                            if (isUz) "Yozilgan" else "Записанный",
                            if (isUz) "Tizimli" else "Системный",
                        ),
                        selectedIndex = if (appState.recordedVoiceEnabled) 0 else 1,
                        onSelect = { idx -> scope.launch { settings.setRecordedVoiceEnabled(idx == 0) } },
                    )
                    if (appState.recordedVoiceEnabled) {
                        RowDivider(insetStart = RadarSpace.edge)
                        SettingsSegmentRow(
                            title = if (isUz) "Ovoz" else "Голос",
                            options = listOf(
                                if (isUz) "Ayol" else "Женский",
                                if (isUz) "Erkak" else "Мужской",
                            ),
                            selectedIndex = if (appState.voiceGender == VoiceGender.FEMALE) 0 else 1,
                            onSelect = { idx ->
                                val g = if (idx == 0) VoiceGender.FEMALE else VoiceGender.MALE
                                scope.launch { settings.setVoiceGender(g) }
                            },
                        )
                    }
                }
            }
        }

        // Секция «Звук»
        SettingsSection(
            header = if (isUz) "Tovush" else "Звук",
            footer = if (isUz) {
                "Mashinada radio yoqilganida ovoz eshitilmasa — BT HFP yoki Dinamikni tanlang."
            } else {
                "Если в машине играет радио и голос не слышен — выберите BT HFP или Динамик."
            },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
                verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (isUz) "Ovoz va signal balandligi" else "Громкость голоса и сигнала",
                        style = RadarTypography.body,
                        color = colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${(appState.voiceVolume * 100f).roundToInt()}%",
                        style = RadarTypography.body,
                        color = colors.textSecondary,
                        maxLines = 1,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                ) {
                    RadarUiIcon(name = "speakerOff", tint = colors.textSecondary, size = 16.dp)
                    Slider(
                        value = appState.voiceVolume.coerceIn(0.2f, 1f),
                        onValueChange = { v -> scope.launch { settings.setVoiceVolume(v) } },
                        valueRange = 0.2f..1f,
                        colors = SliderDefaults.colors(
                            thumbColor = colors.accent,
                            activeTrackColor = colors.accent,
                            inactiveTrackColor = colors.quietFill,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    RadarUiIcon(name = "speakerOn", tint = colors.textSecondary, size = 16.dp)
                }
            }
            if (isPhoneVolumeMuted) {
                RowDivider(insetStart = RadarSpace.edge)
                FormNote(
                    text = if (isUz) {
                        "Telefonda ovoz 0 ga tushirilgan — balandroq qiling"
                    } else {
                        "Громкость на телефоне на нуле — прибавьте кнопками громкости"
                    },
                    icon = "warningTriangle",
                    iconTint = colors.warning,
                    modifier = Modifier.padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
                )
            }
            RowDivider(insetStart = RadarSpace.edge)
            SettingsToggleRow(
                title = if (isUz) "Kamera oldida signal" else "Сигнал у камеры",
                subtitle = if (isUz) "bip va bildirishnoma tovushi" else "бип и звук уведомления",
                checked = appState.beepEnabled && appState.soundEnabled,
                onCheckedChange = { v ->
                    scope.launch {
                        settings.setMuteUntilTripEnd(false)
                        if (v && !appState.soundEnabled) settings.setSoundEnabled(true)
                        settings.setBeepEnabled(v)
                    }
                },
            )
            RowDivider(insetStart = RadarSpace.edge)
            SettingsToggleRow(
                title = if (isUz) "Kamera oldida tebranish" else "Вибрация у камеры",
                checked = appState.hapticsEnabled,
                onCheckedChange = { v -> scope.launch { settings.setHapticsEnabled(v) } },
            )
            RowDivider(insetStart = RadarSpace.edge)
            val outputRoutes = listOf(
                AudioOutputRoute.AUTO,
                AudioOutputRoute.BLUETOOTH_HFP,
                AudioOutputRoute.PHONE_SPEAKER,
            )
            SettingsSegmentRow(
                title = if (isUz) "Tovush chiqishi" else "Вывод звука",
                options = listOf(
                    if (isUz) "Avto" else "Авто",
                    "BT HFP",
                    if (isUz) "Dinamik" else "Динамик",
                ),
                selectedIndex = outputRoutes.indexOf(appState.audioOutputRoute).coerceAtLeast(0),
                onSelect = { idx -> scope.launch { settings.setAudioOutputRoute(outputRoutes[idx]) } },
            )
            RowDivider(insetStart = RadarSpace.edge)
            val sampleAllowed = !tripState.isActive && !alertState.isApproaching
            RowItem(
                icon = "play",
                iconTint = if (sampleAllowed) colors.textSecondary else colors.textTertiary,
                iconTone = IconTone.NEUTRAL,
                title = if (isUz) "Namuna tinglash" else "Прослушать пример",
                subtitle = if (sampleAllowed) null else (if (isUz) "safar vaqtida mavjud emas" else "недоступно в поездке"),
                titleRegular = true,
                showChevron = false,
                onClick = if (sampleAllowed) {
                    {
                        val packId = VoicePackManager.defaultPackId(voiceLang, appState.voiceGender)
                        alertPlayer.playSample(language = voiceLang, voicePackId = packId)
                    }
                } else null,
                modifier = Modifier.alpha(if (sampleAllowed) 1f else 0.45f),
            )
        }

        // Секция «Превышение»
        SettingsSection(header = if (isUz) "Tezlik oshirish" else "Превышение") {
            SettingsToggleRow(
                title = if (isUz) "Tezlik cheklovlari" else "Лимиты скорости",
                subtitle = if (isUz) "cheklov belgisi va oshish haqida ovoz" else "знак лимита и фраза о превышении",
                checked = appState.speedLimitsEnabled,
                onCheckedChange = { v -> scope.launch { settings.setSpeedLimitsEnabled(v) } },
            )
            if (appState.speedLimitsEnabled) {
                RowDivider(insetStart = RadarSpace.edge)
                val closestIdx = OVERSPEED_STEPS.indices.minByOrNull {
                    abs(OVERSPEED_STEPS[it] - appState.overspeedToleranceKmh)
                } ?: 1
                SettingsSegmentRow(
                    title = if (isUz) "Cheklovga qoʻshimcha, km/s" else "Допуск к лимиту, км/ч",
                    options = listOf("0", "+5", "+10", "+15", "+20"),
                    selectedIndex = closestIdx,
                    onSelect = { idx -> scope.launch { settings.setOverspeedTolerance(OVERSPEED_STEPS[idx]) } },
                )
                RowDivider(insetStart = RadarSpace.edge)
                val overModes = listOf(OverspeedVoice.ALWAYS, OverspeedVoice.NEAR_CAMERAS, OverspeedVoice.OFF)
                SettingsSegmentRow(
                    title = if (isUz) "Tezlik oshganda ovoz" else "Голос о превышении",
                    options = listOf(
                        if (isUz) "Doim" else "Всегда",
                        if (isUz) "Kameralarda" else "У камер",
                        if (isUz) "Oʻchiq" else "Выкл.",
                    ),
                    selectedIndex = overModes.indexOf(appState.overspeedVoice).coerceAtLeast(0),
                    onSelect = { idx -> scope.launch { settings.setOverspeedVoice(overModes[idx]) } },
                )
            }
        }

        // Секция «Когда поездка не идёт»
        val backgroundGmsFooter = if (!gmsSupported) {
            if (isUz) {
                "GPS va kamera ogohlantirishlari Google xizmatlarisiz ham ishlaydi. Harakatni avtomatik aniqlash va safardan tashqaridagi fon geozonalari Google Play Services talab qiladi."
            } else {
                "GPS и предупреждения о камерах работают без сервисов Google. Автоматическое определение движения и фоновые геозоны требуют Google Play Services."
            }
        } else {
            null
        }
        SettingsSection(
            header = if (isUz) "Safar ketmayotganda" else "Когда поездка не идёт",
            footer = backgroundGmsFooter,
        ) {
            val bgModes = listOf(BackgroundAlertMode.ALL, BackgroundAlertMode.RADARS_ONLY, BackgroundAlertMode.OFF)
            SettingsSegmentRow(
                title = if (isUz) "Kameralar haqida bildirishnomalar" else "Уведомления о камерах",
                options = listOf(
                    if (isUz) "Barchasi" else "Все",
                    if (isUz) "Radarlar" else "Радары",
                    if (isUz) "Oʻchiq" else "Выкл.",
                ),
                selectedIndex = bgModes.indexOf(appState.backgroundAlertMode).coerceAtLeast(0),
                onSelect = { idx -> scope.launch { settings.setBackgroundAlertMode(bgModes[idx]) } },
            )
            if (appState.backgroundAlertMode != BackgroundAlertMode.OFF && !permSnap.notifications) {
                NotificationsOffNoteRow(
                    isUz = isUz,
                    onOpenSettings = { openAppNotificationSettings(context) },
                )
            }
            if (hiddenCount > 0) {
                RowDivider(insetStart = RadarSpace.edge)
                RowItem(
                    title = if (isUz) "Yashirin kameralar" else "Скрытые камеры",
                    titleRegular = true,
                    trailingValue = hiddenCount.toString(),
                    showChevron = true,
                    onClick = onOpenHiddenCameras,
                )
            }
        }
    }
}

// ============================================================================
// 2. Поездка (1:1 с s34-1210/TripSettingsPage + Bluetooth CarLink + OEM Battery)
// ============================================================================

@Composable
private fun TripSettingsPage(
    isUz: Boolean,
    appState: AppSettingsState,
    settings: AppSettings,
    locationEngine: LocationEngine,
    resumeTick: Int,
    onRefreshPermissions: () -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val scope = rememberCoroutineScope()
    val carLink by locationEngine.carLinkState.collectAsStateWithLifecycle()
    val batteryExempt = remember(resumeTick) { SettingsOemBatteryHelper.isIgnoringBatteryOptimizations(context) }
    val hasBtPerm = remember(resumeTick) { locationEngine.carLinkService.hasBluetoothConnectPermission() }
    val gmsSupported = remember(context) {
        GeofenceManager(context).isSupported && MotionActivityService(context).isSupported
    }

    var btAttempted by remember { mutableStateOf(false) }
    var btHadRationale by remember { mutableStateOf(false) }
    var btStartElapsedMs by remember { mutableLongStateOf(0L) }

    val btPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            btAttempted = false
            locationEngine.carLinkService.refreshBondedDevices()
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val elapsedMs = SystemClock.elapsedRealtime() - btStartElapsedMs
            val hasRationaleAfter = activity != null &&
                ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.BLUETOOTH_CONNECT)
            if (!btHadRationale && !hasRationaleAfter && elapsedMs < 350L) {
                SettingsOemBatteryHelper.openAppDetailsSettings(context)
            }
        }
        onRefreshPermissions()
    }

    LaunchedEffect(Unit) {
        locationEngine.carLinkService.refreshBondedDevices()
    }

    val autoStartGmsFooter = if (!gmsSupported) {
        if (isUz) {
            "Bu qurilmada Google Play Services yoʻq: GPS va kamera ogohlantirishlari bevosita ishlaydi, harakat boʻyicha avtostart va fon geozonalari esa Google Play Services talab qiladi."
        } else {
            "На этом устройстве нет Google Play Services: GPS и предупреждения о камерах работают напрямую, а автостарт по движению и фоновые геозоны требуют Google Play Services."
        }
    } else {
        null
    }

    SettingsSubPageScaffold(
        title = if (isUz) "Safar" else "Поездка",
        onBack = onBack,
        onClose = onClose,
    ) {
        // Старт поездки
        SettingsSection(
            header = if (isUz) "Safar boshlanishi" else "Старт поездки",
            footer = autoStartGmsFooter,
        ) {
            val modes = listOf(
                Triple(
                    TripStartMode.AUTO,
                    tripStartModeLabel(TripStartMode.AUTO, isUz),
                    if (isUz) "yoʻlga chiqishingiz bilan oʻzi — taksida ham" else "сама, как поедете, — и в такси",
                ),
                Triple(
                    TripStartMode.SMART,
                    tripStartModeLabel(TripStartMode.SMART, isUz),
                    if (isUz) "oʻz mashinangizda oʻzi, begonasida soʻraydi" else "сама в своей машине, в чужой спросит",
                ),
                Triple(
                    TripStartMode.CAR_ONLY,
                    tripStartModeLabel(TripStartMode.CAR_ONLY, isUz),
                    if (isUz) "Bluetooth va Android Auto orqali" else "по Bluetooth и Android Auto",
                ),
                Triple(
                    TripStartMode.MANUAL,
                    tripStartModeLabel(TripStartMode.MANUAL, isUz),
                    if (isUz) "faqat tugma bilan" else "только кнопкой",
                ),
            )
            modes.forEachIndexed { idx, (mode, label, caption) ->
                if (idx > 0) RowDivider(insetStart = RadarSpace.edge)
                SettingsChoiceRow(
                    title = label,
                    caption = caption,
                    selected = appState.tripStartMode == mode,
                    onClick = { scope.launch { settings.setTripStartMode(mode) } },
                )
            }
        }

        // Моя машина (Bluetooth CarLink)
        if (appState.tripStartMode != TripStartMode.MANUAL) {
            val savedIds = remember(appState.knownCarDevices) { appState.knownCarDevices.map { it.id }.toSet() }
            val available = remember(carLink.bondedAudioDevices, savedIds) {
                carLink.bondedAudioDevices.filter { it.id !in savedIds }
            }
            SettingsSection(header = if (isUz) "Mening mashinam" else "Моя машина") {
                SettingsInfoRow(
                    icon = "car",
                    iconTint = colors.textSecondary,
                    iconTone = IconTone.NEUTRAL,
                    title = "Android Auto",
                    value = if (isUz) "doim" else "всегда",
                )
                if (!hasBtPerm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    RowDivider(insetStart = RadarSpace.edge)
                    SettingsActionRow(
                        title = if (isUz) "Bluetooth ruxsatini berish" else "Разрешить доступ к Bluetooth",
                        onClick = {
                            if (btAttempted) {
                                SettingsOemBatteryHelper.openAppDetailsSettings(context)
                            } else {
                                btAttempted = true
                                btHadRationale = activity != null &&
                                    ActivityCompat.shouldShowRequestPermissionRationale(
                                        activity,
                                        Manifest.permission.BLUETOOTH_CONNECT,
                                    )
                                btStartElapsedMs = SystemClock.elapsedRealtime()
                                btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                            }
                        },
                    )
                } else {
                    for (dev in appState.knownCarDevices) {
                        RowDivider(insetStart = RowMetrics.dividerLeading)
                        val isConnectedNow = carLink.isLinked && carLink.connectedDeviceAddress.equals(dev.id, ignoreCase = true)
                        RowItem(
                            icon = "car",
                            iconTint = colors.textSecondary,
                            iconTone = IconTone.NEUTRAL,
                            title = dev.name,
                            subtitle = if (isConnectedNow) {
                                if (isUz) "Hozir ulangan" else "Подключено сейчас"
                            } else null,
                            titleRegular = true,
                            showChevron = false,
                            trailingContent = {
                                Box(
                                    modifier = Modifier
                                        .size(RadarRadius.controlSize)
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button) {
                                            val next = appState.knownCarDevices.filterNot { it.id == dev.id }
                                            scope.launch { settings.setKnownCarDevices(next) }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    RadarUiIcon(name = "minus", tint = colors.danger, size = 18.dp, strokeScale = 1.2f)
                                }
                            },
                        )
                    }
                    for (dev in available) {
                        RowDivider(insetStart = RadarSpace.edge)
                        RowItem(
                            title = dev.name,
                            titleRegular = true,
                            showChevron = false,
                            trailingContent = {
                                Box(
                                    modifier = Modifier
                                        .size(RadarRadius.controlSize)
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button) {
                                            val next = appState.knownCarDevices + dev
                                            scope.launch { settings.setKnownCarDevices(next) }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    RadarUiIcon(name = "plus", tint = colors.accent, size = 18.dp, strokeScale = 1.2f)
                                }
                            },
                            onClick = {
                                val next = appState.knownCarDevices + dev
                                scope.launch { settings.setKnownCarDevices(next) }
                            },
                        )
                    }
                    if (appState.knownCarDevices.isEmpty() && available.isEmpty()) {
                        RowDivider(insetStart = RadarSpace.edge)
                        Text(
                            text = if (isUz) "Mashinaga oʻtiring va telefoningizni Bluetooth orqali magnitolaga ulang — u shu yerda paydo boʻladi."
                            else "Сядьте в машину, подключите телефон к магнитоле по Bluetooth — она появится здесь.",
                            style = RadarTypography.body,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
                        )
                    }
                }
            }
        }

        // В поездке
        SettingsSection(header = if (isUz) "Safarda" else "В поездке") {
            SettingsToggleRow(
                title = if (isUz) "Ekranni oʻchirmaslik" else "Не гасить экран",
                checked = appState.keepScreenOn,
                onCheckedChange = { v -> scope.launch { settings.setKeepScreenOn(v) } },
            )
            RowDivider(insetStart = RadarSpace.edge)
            SettingsToggleRow(
                title = if (isUz) "Haydovchi boʻlib ishlayman" else "Работаю водителем",
                subtitle = if (isUz) "safarlar smenalarga yigʻiladi, ovoz qisqaroq" else "поездки собираются в смены, голос короче",
                checked = appState.workDriverMode,
                onCheckedChange = { v -> scope.launch { settings.setWorkDriverMode(v) } },
            )
        }

        // Работа в фоне (OEM-батарея на Android — единственная сноска на странице)
        SettingsSection(
            header = if (isUz) "Fonda ishlash" else "Работа в фоне",
            footer = SettingsOemBatteryHelper.hint(isUz),
        ) {
            RowItem(
                title = SettingsOemBatteryHelper.vendorTitle(),
                titleRegular = true,
                trailingValue = if (batteryExempt) {
                    if (isUz) "Cheklovsiz" else "Без ограничений"
                } else {
                    if (isUz) "Cheklangan" else "Ограничено"
                },
                trailingValueColor = if (batteryExempt) colors.textSecondary else colors.warning,
                showChevron = !batteryExempt,
                onClick = if (!batteryExempt) {
                    {
                        SettingsOemBatteryHelper.openBatterySettings(context)
                        onRefreshPermissions()
                    }
                } else null,
            )
            RowDivider(insetStart = RadarSpace.edge)
            SettingsActionRow(
                title = if (isUz) "Avtoishga tushirish sozlamalari" else "Настройки автозапуска",
                onClick = { SettingsOemBatteryHelper.openVendorAutostartOrBattery(context) },
            )
        }
    }
}

// ============================================================================
// 3. Маршрут и погода (1:1 с s34-1210/RouteSettingsPage)
// ============================================================================

@Composable
private fun RouteSettingsPage(
    isUz: Boolean,
    appState: AppSettingsState,
    settings: AppSettings,
    resumeTick: Int,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val permSnap = remember(resumeTick) { readPermissionSnapshot(context) }

    SettingsSubPageScaffold(
        title = if (isUz) "Marshrut va ob-havo" else "Маршрут и погода",
        onBack = onBack,
        onClose = onClose,
    ) {
        SettingsSection(header = if (isUz) "Marshrut" else "Маршрут") {
            SettingsToggleRow(
                title = if (isUz) "Burilishlarni ovoz bilan aytish" else "Повороты голосом",
                checked = appState.routeVoiceEnabled,
                onCheckedChange = { v -> scope.launch { settings.setRouteVoiceEnabled(v) } },
            )
            RowDivider(insetStart = RadarSpace.edge)
            SettingsToggleRow(
                title = if (isUz) "Variantlarni taklif qilish" else "Предлагать варианты",
                checked = appState.routeAlternativesEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.ROUTE_ALTS] = v } } },
            )
        }

        // Единственная точка настройки «Погода утром» + единственная сноска на странице
        SettingsSection(
            header = if (isUz) "Ob-havo" else "Погода",
            footer = if (isUz) "Bu prognoz, fakt emas: ilova kameralar haqida doim ogohlantiradi."
            else "Прогноз, а не факт: о камерах приложение предупреждает всегда.",
        ) {
            SettingsToggleRow(
                title = if (isUz) "Xaritada ob-havo" else "Погода на карте",
                subtitle = if (isUz) "va xavfli kunda safar boshida ibora" else "и фраза при старте в опасный день",
                checked = appState.weatherTodayEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.WEATHER_TODAY] = v } } },
            )
            RowDivider(insetStart = RadarSpace.edge)
            SettingsToggleRow(
                title = if (isUz) "Ertalabki ob-havo" else "Погода утром",
                subtitle = if (appState.weatherTodayEnabled) {
                    if (isUz) "ishga chiqishdan 30 daqiqa oldin" else "за 30 минут до выезда на работу"
                } else {
                    if (isUz) "xaritada ob-havo yoqilgan boʻlishi kerak" else "нужна погода на карте"
                },
                checked = appState.weatherMorningAlertEnabled,
                enabled = appState.weatherTodayEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.WEATHER_MORNING] = v } } },
            )
            if (appState.weatherTodayEnabled && appState.weatherMorningAlertEnabled && !permSnap.notifications) {
                NotificationsOffNoteRow(
                    isUz = isUz,
                    onOpenSettings = { openAppNotificationSettings(context) },
                )
            }
            RowDivider(insetStart = RadarSpace.edge)
            SettingsToggleRow(
                title = if (isUz) "Dovonlarda" else "На перевалах",
                subtitle = if (isUz) "Qamchiq, Taxtaqaracha — bitta ibora" else "Камчик, Тахтакарача — одна фраза",
                checked = appState.roadWeatherAlertsEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.ROAD_WEATHER] = v } } },
            )
        }
    }
}

// ============================================================================
// 4. Карта и тема + CursorStylePicker (без дубля «Кнопки масштаба» — он в Слоях)
// ============================================================================

@Composable
private fun MapSettingsPage(
    isUz: Boolean,
    appState: AppSettingsState,
    settings: AppSettings,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()

    SettingsSubPageScaffold(
        title = if (isUz) "Xarita va mavzu" else "Карта и тема",
        onBack = onBack,
        onClose = onClose,
    ) {
        // Секция «Тема»: 3 сегмента Светлая / По солнцу / Тёмная
        val appearanceOrder = listOf(MapAppearance.LIGHT, MapAppearance.AUTO, MapAppearance.DARK)
        SettingsSection(header = if (isUz) "Mavzu" else "Тема") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
            ) {
                RadarSegmentedControl(
                    options = appearanceOrder.map { mapAppearanceLabel(it, isUz) },
                    selectedIndex = appearanceOrder.indexOf(appState.mapAppearance).coerceAtLeast(0),
                    onSelect = { idx -> scope.launch { settings.setMapAppearance(appearanceOrder[idx]) } },
                )
            }
        }

        // Секция «Значок на карте»: CursorStylePicker (4-колоночная сетка в StatCard с кромкой edgePanel)
        Column(modifier = Modifier.fillMaxWidth()) {
            FormHeader(if (isUz) "Xaritadagi belgi" else "Значок на карте")
            StatCard(
                modifier = Modifier.fillMaxWidth(),
                showBorder = true,
                contentPadding = PaddingValues(RadarSpace.edge),
            ) {
                CursorStylePicker(
                    selected = appState.cursorStyle,
                    isUz = isUz,
                    onSelect = { style -> scope.launch { settings.setCursorStyle(style) } },
                )
            }
        }

        // Секция «На карте» (без дубля «Масштаб +/−» — он живёт в Слоях)
        val filterOrder = listOf(CameraFilter.ALL, CameraFilter.RADARS, CameraFilter.CAMERAS)
        SettingsSection(
            header = if (isUz) "Xaritada" else "На карте",
            footer = if (isUz) "Filtr faqat belgilarni yashiradi, ovoz barchasini aytadi."
            else "Фильтр скрывает только значки, голос — обо всех.",
        ) {
            SettingsSegmentRow(
                title = if (isUz) "Xaritadagi kameralar" else "Камеры на карте",
                options = listOf(
                    if (isUz) "Barchasi" else "Все",
                    if (isUz) "Radarlar" else "Радары",
                    if (isUz) "Qoidabuz." else "Нарушения",
                ),
                selectedIndex = filterOrder.indexOf(appState.cameraFilter).coerceAtLeast(0),
                onSelect = { idx -> scope.launch { settings.setCameraFilter(filterOrder[idx]) } },
            )
            RowDivider(insetStart = RadarSpace.edge)
            SettingsToggleRow(
                title = if (isUz) "Panelda keyingi kamera" else "Следующая камера в панели",
                checked = appState.showNextCameraInPanel,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.NEXT_CAM_PANEL] = v } } },
            )
        }
    }
}

/**
 * Выбор значка водителя на карте 1:1 с `CursorStylePicker.swift` (сетка 8 pt, `cornerInner = 12dp`).
 */
@Composable
fun CursorStylePicker(
    selected: CursorStyle,
    isUz: Boolean,
    onSelect: (CursorStyle) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(RadarSpace.inset),
    ) {
        CursorStyle.entries.chunked(4).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
            ) {
                for (style in rowItems) {
                    CursorStyleTile(
                        style = style,
                        label = cursorStyleLabel(style, isUz),
                        isSelected = style == selected,
                        onClick = { onSelect(style) },
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(4 - rowItems.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun CursorStyleTile(
    style: CursorStyle,
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val shape = RoundedCornerShape(RadarRadius.cornerInner)
    val cursorScale by animateFloatAsState(
        targetValue = if (isSelected) 1.12f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 360f),
        label = "cursorScale",
    )
    val cursorOffsetY by animateDpAsState(
        targetValue = if (isSelected) (-4).dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 360f),
        label = "cursorOffset",
    )

    Column(
        modifier = modifier
            .clip(shape)
            .clickable(role = Role.RadioButton, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(72.dp)
                .clip(shape)
                .background(colors.background)
                .border(
                    width = if (isSelected) 2.dp else 1.dp,
                    color = if (isSelected) colors.accent else colors.stroke,
                    shape = shape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .width(34.dp)
                    .fillMaxHeight()
                    .background(colors.textTertiary.copy(alpha = 0.16f)),
            ) {
                Canvas(modifier = Modifier.fillMaxWidth().fillMaxHeight()) {
                    val dashPx = 5.dp.toPx()
                    drawLine(
                        color = colors.textTertiary.copy(alpha = 0.35f),
                        start = Offset(size.width / 2f, 0f),
                        end = Offset(size.width / 2f, size.height),
                        strokeWidth = 1.5.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(dashPx, dashPx)),
                    )
                }
            }

            val drawableRes = cursorDrawableRes(style)
            Box(
                modifier = Modifier
                    .offset(y = cursorOffsetY)
                    .scale(cursorScale),
                contentAlignment = Alignment.Center,
            ) {
                if (drawableRes != null) {
                    Image(
                        painter = painterResource(drawableRes),
                        contentDescription = label,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(width = 28.dp, height = 44.dp),
                    )
                } else {
                    MeCursorCanvas(width = 30.dp, height = 36.dp)
                }
            }

            androidx.compose.animation.AnimatedVisibility(
                visible = isSelected,
                enter = scaleIn() + fadeIn(),
                exit = scaleOut() + fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(RadarSpace.tight),
            ) {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(colors.accent),
                    contentAlignment = Alignment.Center,
                ) {
                    RadarUiIcon(
                        name = "check",
                        tint = Color.White,
                        size = 10.dp,
                        strokeScale = 1.3f,
                    )
                }
            }
        }

        Text(
            text = label,
            style = if (isSelected) RadarTypography.captionSemibold else RadarTypography.caption,
            color = if (isSelected) colors.textPrimary else colors.textSecondary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun cursorDrawableRes(style: CursorStyle): Int? = when (style) {
    CursorStyle.ARROW -> null
    CursorStyle.PREMIUM -> MapR.drawable.cursor_premium
    CursorStyle.SUV -> MapR.drawable.cursor_suv
    CursorStyle.CROSSOVER -> MapR.drawable.cursor_crossover
    CursorStyle.TAXI -> MapR.drawable.cursor_taxi
    CursorStyle.SPORT -> MapR.drawable.cursor_sport
    CursorStyle.PICKUP -> MapR.drawable.cursor_pickup
    CursorStyle.MOTO -> MapR.drawable.cursor_moto
}

private fun cursorStyleLabel(style: CursorStyle, isUz: Boolean): String = when (style) {
    CursorStyle.ARROW -> if (isUz) "Strelka" else "Стрелка"
    CursorStyle.PREMIUM -> if (isUz) "Sedan" else "Седан"
    CursorStyle.SUV -> if (isUz) "Jip" else "Джип"
    CursorStyle.CROSSOVER -> if (isUz) "Krossover" else "Кроссовер"
    CursorStyle.TAXI -> if (isUz) "Taksi" else "Такси"
    CursorStyle.SPORT -> if (isUz) "Sportkar" else "Спорткар"
    CursorStyle.PICKUP -> if (isUz) "Pikap" else "Пикап"
    CursorStyle.MOTO -> if (isUz) "Moto" else "Мото"
}

// ============================================================================
// 5. Офлайн-карты (1:1 с OfflineMapsView.swift — нейтральные плитки)
// ============================================================================

@Composable
private fun OfflineMapsPage(
    isUz: Boolean,
    appState: AppSettingsState,
    userStore: UserPlacesAndCarStore,
    locationEngine: LocationEngine,
    offlineRegionService: OfflineRegionService,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val scope = rememberCoroutineScope()
    val catalog by offlineRegionService.catalog.collectAsStateWithLifecycle()
    val progressMap by offlineRegionService.downloadProgress.collectAsStateWithLifecycle()
    val downloadedIds by offlineRegionService.downloadedRegionIds.collectAsStateWithLifecycle()
    val telemetry by locationEngine.telemetry.collectAsStateWithLifecycle()
    val userPlaces by userStore.places.collectAsStateWithLifecycle()

    val lang = if (isUz) "uz" else "ru"
    var isLoading by remember { mutableStateOf(false) }
    var failedRegions by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirmDeleteRegion by remember { mutableStateOf<RegionCatalog.Region?>(null) }
    var confirmDeleteAll by remember { mutableStateOf(false) }
    val activeJobs = remember { mutableStateMapOf<String, Job>() }

    LaunchedEffect(Unit) {
        isLoading = true
        offlineRegionService.loadCatalog(forceRefresh = false)
        isLoading = false
    }

    fun startDownload(region: RegionCatalog.Region, version: Long) {
        if (activeJobs[region.id]?.isActive == true) return
        failedRegions = failedRegions - region.id
        activeJobs[region.id] = scope.launch {
            try {
                val ok = offlineRegionService.downloadRegion(region, version)
                if (!ok) {
                    failedRegions = failedRegions + region.id
                }
            } catch (_: CancellationException) {
                // Отменено пользователем
            } finally {
                activeJobs.remove(region.id)
            }
        }
    }

    fun cancelDownload(regionId: String) {
        activeJobs.remove(regionId)?.cancel()
        failedRegions = failedRegions - regionId
    }

    SettingsSubPageScaffold(
        title = if (isUz) "Oflayn xaritalar" else "Офлайн-карты",
        onBack = onBack,
        onClose = onClose,
    ) {
        val cat = catalog
        if (isLoading && cat == null) {
            SettingsSection {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = colors.accent,
                    )
                    Text(
                        text = if (isUz) "Viloyatlar roʻyxati yuklanmoqda…" else "Загружаем список областей…",
                        style = RadarTypography.body,
                        color = colors.textSecondary,
                    )
                }
            }
        } else if (cat == null) {
            SettingsSection {
                RowItem(
                    icon = "warningTriangle",
                    iconTint = colors.warning,
                    iconTone = RadarTheme.attentionTone,
                    title = if (isUz) "Viloyatlar roʻyxatini yuklab boʻlmadi." else "Не удалось загрузить список областей.",
                    titleRegular = true,
                    showChevron = false,
                )
                RowDivider(insetStart = RadarSpace.edge)
                SettingsActionRow(
                    title = if (isUz) "Qayta urinish" else "Повторить",
                    onClick = {
                        scope.launch {
                            isLoading = true
                            offlineRegionService.loadCatalog(forceRefresh = true)
                            isLoading = false
                        }
                    },
                )
            }
        } else {
            val anchor = remember(telemetry.coordinate, appState.homePlace, userPlaces) {
                val curCoord = telemetry.coordinate
                val homeCoord = appState.homePlace?.coordinate
                    ?: userPlaces.firstOrNull { it.kind == UserPlacesAndCarStore.KIND_HOME }?.coordinate
                curCoord ?: homeCoord
            }
            val mine = remember(cat, anchor) {
                anchor?.let { cat.regionContaining(it) }
            }
            val otherRegions = remember(cat, mine, lang) {
                cat.regions
                    .filter { it.id != mine?.id }
                    .sortedBy { it.title(lang).lowercase() }
            }
            val downloadedBytes = remember(cat, downloadedIds) {
                cat.regions
                    .filter { it.id in downloadedIds }
                    .sumOf { it.totalBytes }
            }

            if (mine != null) {
                SettingsSection(header = if (isUz) "Sizning viloyatingiz" else "Ваша область") {
                    OfflineRegionRow(
                        region = mine,
                        lang = lang,
                        isUz = isUz,
                        isDownloaded = mine.id in downloadedIds,
                        progress = progressMap[mine.id],
                        failed = mine.id in failedRegions,
                        isRecommended = true,
                        onDownload = { startDownload(mine, cat.version) },
                        onCancel = { cancelDownload(mine.id) },
                        onRequestDelete = { confirmDeleteRegion = mine },
                    )
                }
            }

            val pageFooter = if (downloadedBytes > 0L) {
                if (isUz) "Internetsiz xarita va qidiruv · Band: ${formatMb(downloadedBytes, lang)}."
                else "Карта и поиск без интернета · Занято ${formatMb(downloadedBytes, lang)}."
            } else {
                if (isUz) "Internetsiz xarita va qidiruv." else "Карта и поиск без интернета."
            }

            SettingsSection(
                header = if (mine == null) {
                    if (isUz) "Viloyatlar" else "Области"
                } else {
                    if (isUz) "Boshqa viloyatlar" else "Остальные области"
                },
                footer = pageFooter,
            ) {
                otherRegions.forEachIndexed { idx, region ->
                    if (idx > 0) RowDivider(insetStart = RowMetrics.dividerLeading)
                    OfflineRegionRow(
                        region = region,
                        lang = lang,
                        isUz = isUz,
                        isDownloaded = region.id in downloadedIds,
                        progress = progressMap[region.id],
                        failed = region.id in failedRegions,
                        onDownload = { startDownload(region, cat.version) },
                        onCancel = { cancelDownload(region.id) },
                        onRequestDelete = { confirmDeleteRegion = region },
                    )
                }
            }

            if (downloadedBytes > 0L) {
                SettingsSection {
                    SettingsDangerRow(
                        title = if (isUz) "Barcha xaritalarni oʻchirish" else "Удалить все карты",
                        onClick = { confirmDeleteAll = true },
                    )
                }
            }
        }
    }

    val pendingDelete = confirmDeleteRegion
    val activeCat = catalog
    if (pendingDelete != null && activeCat != null) {
        val regionTitle = pendingDelete.title(lang)
        SettingsConfirmDialog(
            title = if (isUz) "«$regionTitle» oʻchirilsinmi?" else "Удалить «$regionTitle»?",
            message = if (isUz) "Internetsiz xarita kulrang boʻladi; kameralar baribir ogohlantiradi."
            else "Карта этой области без интернета станет серой; камеры предупреждают и без неё.",
            confirmLabel = if (isUz) "Oʻchirish" else "Удалить",
            cancelLabel = if (isUz) "Bekor qilish" else "Отмена",
            destructive = true,
            onConfirm = {
                offlineRegionService.deleteRegion(pendingDelete, activeCat.version)
                confirmDeleteRegion = null
            },
            onDismiss = { confirmDeleteRegion = null },
        )
    }

    if (confirmDeleteAll && activeCat != null) {
        SettingsConfirmDialog(
            title = if (isUz) "Barcha xaritalar oʻchirilsinmi?" else "Удалить все карты?",
            message = if (isUz) "Internetsiz xarita kulrang boʻladi; kameralar baribir ogohlantiradi."
            else "Карта без интернета станет серой; камеры предупреждают и без неё.",
            confirmLabel = if (isUz) "Barcha xaritalarni oʻchirish" else "Удалить все карты",
            cancelLabel = if (isUz) "Bekor qilish" else "Отмена",
            destructive = true,
            onConfirm = {
                activeJobs.values.forEach { it.cancel() }
                activeJobs.clear()
                activeCat.regions.forEach { offlineRegionService.deleteRegion(it, activeCat.version) }
                confirmDeleteAll = false
            },
            onDismiss = { confirmDeleteAll = false },
        )
    }
}

@Composable
private fun OfflineRegionRow(
    region: RegionCatalog.Region,
    lang: String,
    isUz: Boolean,
    isDownloaded: Boolean,
    progress: Double?,
    failed: Boolean,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onRequestDelete: () -> Unit,
    isRecommended: Boolean = false,
) {
    val colors = LocalRadarColors.current
    val sizeText = formatMb(region.totalBytes, lang)
    val caption = when {
        progress != null -> {
            val pct = (progress * 100.0).roundToInt().coerceIn(0, 100)
            if (isUz) "yuklanmoqda · $pct %" else "скачивается · $pct %"
        }
        isDownloaded -> {
            if (isUz) "oʻchirish uchun bosing · $sizeText" else "нажмите, чтобы удалить · $sizeText"
        }
        failed -> {
            if (isUz) "yuklash uzildi" else "загрузка прервалась"
        }
        else -> sizeText
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .then(
                if (isDownloaded && progress == null) {
                    Modifier.clickable(role = Role.Button, onClick = onRequestDelete)
                } else Modifier,
            )
            .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
    ) {
        IconTile(
            icon = if (isRecommended) "download" else "map",
            tone = IconTone.NEUTRAL,
            size = if (isRecommended) 36.dp else RowMetrics.badge,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
        ) {
            Text(
                text = region.title(lang),
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = caption,
                style = RadarTypography.body,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        when {
            progress != null -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                ) {
                    MeterBar(
                        progress = progress.toFloat(),
                        modifier = Modifier.width(64.dp),
                        height = 6.dp,
                    )
                    CloseButton(onClick = onCancel)
                }
            }
            isDownloaded -> {
                Box(
                    modifier = Modifier.size(RadarRadius.controlSize),
                    contentAlignment = Alignment.Center,
                ) {
                    RadarUiIcon(
                        name = "checkCircle",
                        tint = colors.success,
                        size = 24.dp,
                    )
                }
            }
            failed -> {
                PillButton(
                    text = if (isUz) "Qayta" else "Повторить",
                    onClick = onDownload,
                )
            }
            else -> {
                Box(
                    modifier = Modifier
                        .size(RadarRadius.controlSize)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onDownload),
                    contentAlignment = Alignment.Center,
                ) {
                    RadarUiIcon(
                        name = "download",
                        tint = colors.accent,
                        size = 24.dp,
                    )
                }
            }
        }
    }
}
