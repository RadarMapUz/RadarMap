package uz.radarmap.feature.settings

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import uz.radarmap.designsystem.IconTile
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.MeCursorCanvas
import uz.radarmap.designsystem.MeterBar
import uz.radarmap.designsystem.PillButton
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSegmentedControl
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RowDivider
import uz.radarmap.designsystem.RowItem
import uz.radarmap.designsystem.SettingsToggleRow
import uz.radarmap.designsystem.StatCard
import uz.radarmap.domain.RegionCatalog
import uz.radarmap.domain.VoiceLanguage
import uz.radarmap.location.LocationEngine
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
    backLabel: String,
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
) {
    when (destination) {
        is SettingsDestination.Page -> when (destination.page) {
            SettingsPage.CAMERAS_AND_SOUND -> CamerasSoundPage(
                isUz = isUz,
                backLabel = backLabel,
                appState = appState,
                settings = settings,
                cameraStore = cameraStore,
                alertPlayer = alertPlayer,
                locationEngine = locationEngine,
                resumeTick = resumeTick,
                onOpenHiddenCameras = { onNavigateTo(SettingsDestination.HiddenCameras) },
                onBack = onBack,
            )
            SettingsPage.TRIP_AND_CAR -> TripSettingsPage(
                isUz = isUz,
                backLabel = backLabel,
                appState = appState,
                settings = settings,
                locationEngine = locationEngine,
                resumeTick = resumeTick,
                onRefreshPermissions = onRequestRefreshPermissions,
                onBack = onBack,
            )
            SettingsPage.ROUTE -> RouteSettingsPage(
                isUz = isUz,
                backLabel = backLabel,
                appState = appState,
                settings = settings,
                resumeTick = resumeTick,
                onBack = onBack,
            )
            SettingsPage.MAP_AND_CURSOR -> MapSettingsPage(
                isUz = isUz,
                backLabel = backLabel,
                appState = appState,
                settings = settings,
                onBack = onBack,
            )
            SettingsPage.OFFLINE_MAPS -> OfflineMapsPage(
                isUz = isUz,
                backLabel = backLabel,
                appState = appState,
                userStore = userStore,
                locationEngine = locationEngine,
                offlineRegionService = offlineRegionService,
                onBack = onBack,
            )
            SettingsPage.MY_PLACES -> PlacesSettingsPage(
                isUz = isUz,
                backLabel = backLabel,
                appState = appState,
                settings = settings,
                userStore = userStore,
                onOpenPlacePicker = onOpenPlacePicker,
                onBack = onBack,
            )
            SettingsPage.VEHICLE -> EnergySettingsPage(
                isUz = isUz,
                backLabel = backLabel,
                appState = appState,
                settings = settings,
                fineStore = fineStore,
                userStore = userStore,
                onOpenMaintenance = { onNavigateTo(SettingsDestination.Maintenance) },
                onOpenFines = onOpenFines,
                onBack = onBack,
            )
            SettingsPage.FAMILY_SHARE -> FamilyShareSettingsPage(
                isUz = isUz,
                backLabel = backLabel,
                appState = appState,
                settings = settings,
                storage = storage,
                secretStore = secretStore,
                userStore = userStore,
                onOpenRecipient = { id -> onNavigateTo(SettingsDestination.FamilyRecipientDetail(id)) },
                onBack = onBack,
            )
            SettingsPage.LEARNING -> LearningSettingsPage(
                isUz = isUz,
                backLabel = backLabel,
                appState = appState,
                settings = settings,
                tripStore = tripStore,
                resumeTick = resumeTick,
                onBack = onBack,
            )
            SettingsPage.HISTORY_BACKUP -> TripHistorySettingsPage(
                isUz = isUz,
                backLabel = backLabel,
                appState = appState,
                settings = settings,
                tripStore = tripStore,
                cameraStore = cameraStore,
                onBack = onBack,
            )
            SettingsPage.PRIVACY -> PrivacySettingsPage(
                isUz = isUz,
                backLabel = backLabel,
                appState = appState,
                settings = settings,
                onBack = onBack,
            )
            SettingsPage.LANGUAGE -> LanguageSettingsPage(
                isUz = isUz,
                backLabel = backLabel,
                appState = appState,
                settings = settings,
                onBack = onBack,
            )
            SettingsPage.NOTIFICATIONS -> NotificationsSettingsPage(
                isUz = isUz,
                backLabel = backLabel,
                appState = appState,
                settings = settings,
                storage = storage,
                resumeTick = resumeTick,
                onOpenAlerts = { onNavigateTo(SettingsDestination.Page(SettingsPage.CAMERAS_AND_SOUND)) },
                onBack = onBack,
            )
            SettingsPage.PERMISSIONS -> PermissionsSettingsPage(
                isUz = isUz,
                backLabel = backLabel,
                resumeTick = resumeTick,
                onRefreshPermissions = onRequestRefreshPermissions,
                onBack = onBack,
            )
            SettingsPage.HELP_FAQ -> HelpSettingsPage(
                isUz = isUz,
                backLabel = backLabel,
                onNavigateTo = onNavigateTo,
                onOpenFeedback = onOpenFeedback,
                onBack = onBack,
            )
            SettingsPage.FEEDBACK -> FeedbackFormSheet(
                isUz = isUz,
                shareService = shareService,
                onDismiss = onBack,
            )
            SettingsPage.ABOUT -> AboutSettingsPage(
                isUz = isUz,
                backLabel = backLabel,
                cameraStore = cameraStore,
                onOpenDatabase = { onNavigateTo(SettingsDestination.Database) },
                onOpenDataSources = { onNavigateTo(SettingsDestination.DataSources) },
                onOpenLicenses = { onNavigateTo(SettingsDestination.Licenses) },
                onBack = onBack,
            )
        }
        is SettingsDestination.FamilyRecipientDetail -> FamilyRecipientPage(
            recipientId = destination.recipientId,
            backLabel = backLabel,
            isUz = isUz,
            storage = storage,
            secretStore = secretStore,
            userStore = userStore,
            shareService = shareService,
            onBack = onBack,
        )
        SettingsDestination.Maintenance -> MaintenancePage(
            isUz = isUz,
            backLabel = backLabel,
            userStore = userStore,
            onBack = onBack,
        )
        SettingsDestination.Database -> DatabaseSettingsPage(
            isUz = isUz,
            backLabel = backLabel,
            storage = storage,
            cameraStore = cameraStore,
            remoteSyncService = remoteSyncService,
            onOpenHidden = { onNavigateTo(SettingsDestination.HiddenCameras) },
            onBack = onBack,
        )
        SettingsDestination.HiddenCameras -> HiddenCamerasPage(
            isUz = isUz,
            backLabel = backLabel,
            cameraStore = cameraStore,
            onBack = onBack,
        )
        SettingsDestination.DataSources -> DataSourcesPage(
            isUz = isUz,
            backLabel = backLabel,
            onOpenLicenses = { onNavigateTo(SettingsDestination.Licenses) },
            onBack = onBack,
        )
        SettingsDestination.Licenses -> LicensesPage(
            isUz = isUz,
            backLabel = backLabel,
            onOpenLicense = { id -> onNavigateTo(SettingsDestination.LicenseText(id)) },
            onBack = onBack,
        )
        is SettingsDestination.LicenseText -> LicenseTextPage(
            licenseId = destination.licenseId,
            isUz = isUz,
            backLabel = backLabel,
            onBack = onBack,
        )
    }
}

// ============================================================================
// 1. Камеры и звук (1:1 с CamerasSoundPage в SettingsPages.swift)
// ============================================================================

private enum class AlertProfileOption { AUTO, CITY, HIGHWAY, QUIET, CUSTOM }

@Composable
private fun CamerasSoundPage(
    isUz: Boolean,
    backLabel: String,
    appState: AppSettingsState,
    settings: AppSettings,
    cameraStore: CameraStore,
    alertPlayer: AlertPlayer,
    locationEngine: LocationEngine,
    resumeTick: Int,
    onOpenHiddenCameras: () -> Unit,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tripState by locationEngine.tripState.collectAsStateWithLifecycle()
    val alertState by locationEngine.alertState.collectAsStateWithLifecycle()
    val cameras by cameraStore.cameras.collectAsStateWithLifecycle()
    val voiceLang = if (isUz) VoiceLanguage.UZ else VoiceLanguage.RU
    val permSnap = remember(resumeTick) { readPermissionSnapshot(context) }

    var customSelected by remember { mutableStateOf(appState.voiceMode == VoiceMode.ALWAYS) }
    val activeProfile = remember(customSelected, appState.voiceMode, appState.alertMode, appState.soundEnabled) {
        when {
            customSelected -> AlertProfileOption.CUSTOM
            !appState.soundEnabled || appState.voiceMode == VoiceMode.OFF -> AlertProfileOption.QUIET
            appState.voiceMode == VoiceMode.ALWAYS -> AlertProfileOption.CUSTOM
            appState.alertMode == AlertMode.AUTO -> AlertProfileOption.AUTO
            appState.alertMode == AlertMode.CITY -> AlertProfileOption.CITY
            else -> AlertProfileOption.HIGHWAY
        }
    }

    val hiddenCount = remember(cameras) { cameraStore.hiddenCameraIds().size }

    SettingsSubPageScaffold(
        title = if (isUz) "Kameralar va ovoz" else "Камеры и звук",
        backLabel = backLabel,
        onBack = onBack,
    ) {
        if (appState.muteUntilTripEnd) {
            val inTrip = tripState.isActive
            SettingsSection {
                RowItem(
                    icon = "speakerOff",
                    iconTint = colors.warning,
                    iconTone = IconTone.MONEY,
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
                RowDivider(insetStart = 16.dp)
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

        // Секция «Как говорить»
        SettingsSection(
            header = if (isUz) "Qanday aytish" else "Как говорить",
            footer = if (isUz) "Ovoz ham kameralarni, ham burilishlarni aytadi." else "Голос читает и камеры, и повороты.",
        ) {
            val profiles = listOf(
                Triple(
                    AlertProfileOption.AUTO,
                    if (isUz) "Avto" else "Авто",
                    if (isUz) "shaharda qisqa, trassada toʻliq ibora" else "город коротко, трасса полной фразой",
                ),
                Triple(
                    AlertProfileOption.CITY,
                    if (isUz) "Shahar" else "Город",
                    if (isUz) "doim qisqa" else "всегда коротко",
                ),
                Triple(
                    AlertProfileOption.HIGHWAY,
                    if (isUz) "Trassa" else "Трасса",
                    if (isUz) "toʻliq ibora va oldindan" else "полная фраза и заранее",
                ),
                Triple(
                    AlertProfileOption.QUIET,
                    if (isUz) "Jim" else "Тихий",
                    if (isUz) "ovozsiz: panel va tebranish" else "ни слова: панель и вибрация",
                ),
                Triple(
                    AlertProfileOption.CUSTOM,
                    if (isUz) "Oʻzimniki" else "Свой",
                    if (isUz) "ovoz va rejim qoʻlda" else "голос и режим вручную",
                ),
            )
            profiles.forEachIndexed { idx, (option, label, caption) ->
                if (idx > 0) RowDivider(insetStart = 16.dp)
                SettingsChoiceRow(
                    title = label,
                    caption = caption,
                    selected = activeProfile == option,
                    onClick = {
                        scope.launch {
                            settings.setMuteUntilTripEnd(false)
                            settings.setSoundEnabled(true)
                            when (option) {
                                AlertProfileOption.AUTO -> {
                                    customSelected = false
                                    settings.setVoiceMode(VoiceMode.SMART)
                                    settings.setAlertMode(AlertMode.AUTO)
                                }
                                AlertProfileOption.CITY -> {
                                    customSelected = false
                                    settings.setVoiceMode(VoiceMode.SMART)
                                    settings.setAlertMode(AlertMode.CITY)
                                }
                                AlertProfileOption.HIGHWAY -> {
                                    customSelected = false
                                    settings.setVoiceMode(VoiceMode.SMART)
                                    settings.setAlertMode(AlertMode.HIGHWAY)
                                }
                                AlertProfileOption.QUIET -> {
                                    customSelected = false
                                    settings.setVoiceMode(VoiceMode.OFF)
                                }
                                AlertProfileOption.CUSTOM -> {
                                    customSelected = true
                                }
                            }
                        }
                    },
                )
            }
            RowDivider(insetStart = 16.dp)
            SettingsToggleRow(
                title = if (isUz) "Kechasi qisqaroq" else "Ночью короче",
                subtitle = if (isUz) "quyosh botgach «Kamera, 300 metr»" else "после заката «Камера, 300 метров»",
                checked = appState.nightVoiceEnabled,
                onCheckedChange = { v -> scope.launch { settings.setNightVoiceEnabled(v) } },
            )
            RowDivider(insetStart = 16.dp)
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
                RowDivider(insetStart = 16.dp)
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
            RowDivider(insetStart = 16.dp)
            SettingsInlineExplainer(
                title = if (isUz) "Bu qanday ishlaydi" else "Как это работает",
                bullets = if (isUz) {
                    listOf(
                        "«Avto» shahar va trassani farqlaydi: shaharda qisqa, trassada toʻliq ibora, tezlik oshganda — balandroq va cheklov bilan.",
                        "Har kuni xotirjam oʻtadigan kameralaringizda jim turadi — faqat tebranish. Tezlik oshsa ogohlantiradi.",
                        "«Kechasi qisqaroq» — quyosh botgach ibora qisqaradi, balandlik oʻsha-oʻsha; tezlik oshganda toʻliq aytadi.",
                    )
                } else {
                    listOf(
                        "«Авто» различает город и трассу: в городе фраза короткая, на трассе полная, при превышении — громче и с лимитом.",
                        "О камерах, что вы каждый день проезжаете спокойно, молчит — только вибрация. С превышением заговорит.",
                        "«Ночью короче» — после заката фраза короче, громкость та же; при превышении фраза полная.",
                    )
                },
            )
        }

        // Условная секция «Профиль «Свой»»
        if (activeProfile == AlertProfileOption.CUSTOM) {
            val voiceFooter = when (appState.voiceMode) {
                VoiceMode.OFF -> if (isUz) "Ovoz oʻchirilgan — faqat panel va tebranish." else "Голос выключен — только панель и вибрация."
                VoiceMode.SMART -> if (isUz) "Tanish kameralarda jim, qolganlarida ogohlantiradi." else "У знакомых камер молчит, об остальных предупреждает."
                VoiceMode.ALWAYS -> if (isUz) "Yoʻldagi barcha kameralarni istisnosiz aytadi." else "Называет все камеры на пути без исключений."
            }
            SettingsSection(
                header = if (isUz) "«Oʻzimniki» profili" else "Профиль «Свой»",
                footer = voiceFooter,
            ) {
                val voiceModes = listOf(VoiceMode.OFF, VoiceMode.SMART, VoiceMode.ALWAYS)
                SettingsSegmentRow(
                    title = if (isUz) "Kameralar haqida ovoz" else "Голос о камерах",
                    options = listOf(
                        if (isUz) "Oʻchiq" else "Выкл.",
                        if (isUz) "Aqlli" else "Умный",
                        if (isUz) "Doim" else "Всегда",
                    ),
                    selectedIndex = voiceModes.indexOf(appState.voiceMode).coerceAtLeast(0),
                    onSelect = { idx ->
                        scope.launch {
                            settings.setMuteUntilTripEnd(false)
                            settings.setSoundEnabled(true)
                            settings.setVoiceMode(voiceModes[idx])
                        }
                    },
                )
                RowDivider(insetStart = 16.dp)
                val alertModes = listOf(AlertMode.AUTO, AlertMode.CITY, AlertMode.HIGHWAY)
                SettingsSegmentRow(
                    title = if (isUz) "Shahar yoki trassa" else "Город или трасса",
                    options = listOf(
                        if (isUz) "Avto" else "Авто",
                        if (isUz) "Shahar" else "Город",
                        if (isUz) "Trassa" else "Трасса",
                    ),
                    selectedIndex = alertModes.indexOf(appState.alertMode).coerceAtLeast(0),
                    onSelect = { idx -> scope.launch { settings.setAlertMode(alertModes[idx]) } },
                )
            }
        }

        // Секция «Звук»
        SettingsSection(header = if (isUz) "Tovush" else "Звук") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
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
            RowDivider(insetStart = 16.dp)
            SettingsToggleRow(
                title = if (isUz) "Kamera oldida signal" else "Сигнал у камер",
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
            RowDivider(insetStart = 16.dp)
            SettingsToggleRow(
                title = if (isUz) "Kamera oldida tebranish" else "Вибрация у камер",
                checked = appState.hapticsEnabled,
                onCheckedChange = { v -> scope.launch { settings.setHapticsEnabled(v) } },
            )
            RowDivider(insetStart = 16.dp)
            val sampleAllowed = !tripState.isActive && !alertState.isApproaching
            RowItem(
                icon = "play",
                iconTint = if (sampleAllowed) colors.textSecondary else colors.textTertiary,
                iconTone = if (sampleAllowed) IconTone.SOUND else null,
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

        // Секция «Превышение» (5-шаговый сегмент 0/+5/+10/+15/+20 — НЕ ползунок!)
        SettingsSection(
            header = if (isUz) "Tezlik oshirish" else "Превышение",
            footer = if (appState.speedLimitsEnabled && appState.overspeedVoice == OverspeedVoice.NEAR_CAMERAS) {
                if (isUz) "Kameralardan tashqarida oshish tezlik rangi bilan koʻrinadi."
                else "Вне камер превышение видно цветом скорости."
            } else null,
        ) {
            SettingsToggleRow(
                title = if (isUz) "Tezlik cheklovlari" else "Лимиты скорости",
                subtitle = if (isUz) "cheklov belgisi va oshish haqida ovoz" else "знак лимита и фраза о превышении",
                checked = appState.speedLimitsEnabled,
                onCheckedChange = { v -> scope.launch { settings.setSpeedLimitsEnabled(v) } },
            )
            if (appState.speedLimitsEnabled) {
                RowDivider(insetStart = 16.dp)
                val closestIdx = OVERSPEED_STEPS.indices.minByOrNull {
                    abs(OVERSPEED_STEPS[it] - appState.overspeedToleranceKmh)
                } ?: 1
                SettingsSegmentRow(
                    title = if (isUz) "Cheklovga qoʻshimcha, km/s" else "Допуск к лимиту, км/ч",
                    options = listOf("0", "+5", "+10", "+15", "+20"),
                    selectedIndex = closestIdx,
                    onSelect = { idx -> scope.launch { settings.setOverspeedTolerance(OVERSPEED_STEPS[idx]) } },
                )
                RowDivider(insetStart = 16.dp)
                val overModes = listOf(OverspeedVoice.ALWAYS, OverspeedVoice.NEAR_CAMERAS, OverspeedVoice.OFF)
                SettingsSegmentRow(
                    title = if (isUz) "Tezlik oshganda ovoz" else "Голос о превышении",
                    options = listOf(
                        if (isUz) "Doim" else "Всегда",
                        if (isUz) "Kameralarda" else "У камер",
                        if (isUz) "Oʻchiq" else "Выкл.",
                    ),
                    selectedIndex = overModes.indexOf(appState.overspeedVoice).coerceAtLeast(1),
                    onSelect = { idx -> scope.launch { settings.setOverspeedVoice(overModes[idx]) } },
                )
            }
        }

        // Секция «Когда поездка не идёт»
        SettingsSection(
            header = if (isUz) "Safar ketmayotganda" else "Когда поездка не идёт",
            footer = if (isUz) "Uyda, toʻxtash joyida va piyoda — jimjitlik." else "Дома, на стоянке и пешком — тишина.",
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
                RowDivider(insetStart = 16.dp)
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
// 2. Поездка (1:1 с TripSettingsPage + Bluetooth CarLink + OEM Battery)
// ============================================================================

@Composable
private fun TripSettingsPage(
    isUz: Boolean,
    backLabel: String,
    appState: AppSettingsState,
    settings: AppSettings,
    locationEngine: LocationEngine,
    resumeTick: Int,
    onRefreshPermissions: () -> Unit,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val carLink by locationEngine.carLinkState.collectAsStateWithLifecycle()
    val batteryExempt = remember(resumeTick) { SettingsOemBatteryHelper.isIgnoringBatteryOptimizations(context) }
    val hasBtPerm = remember(resumeTick) { locationEngine.carLinkService.hasBluetoothConnectPermission() }

    val btPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            locationEngine.carLinkService.refreshBondedDevices()
        }
        onRefreshPermissions()
    }

    LaunchedEffect(Unit) {
        locationEngine.carLinkService.refreshBondedDevices()
    }

    SettingsSubPageScaffold(
        title = if (isUz) "Safar" else "Поездка",
        backLabel = backLabel,
        onBack = onBack,
    ) {
        // Старт поездки
        SettingsSection(header = if (isUz) "Safar boshlanishi" else "Старт поездки") {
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
                if (idx > 0) RowDivider(insetStart = 16.dp)
                SettingsChoiceRow(
                    title = label,
                    caption = caption,
                    selected = appState.tripStartMode == mode,
                    onClick = { scope.launch { settings.setTripStartMode(mode) } },
                )
            }
            RowDivider(insetStart = 16.dp)
            SettingsInlineExplainer(
                title = if (isUz) "Bu qanday ishlaydi" else "Как это работает",
                bullets = if (isUz) {
                    listOf(
                        "«Aqlli» oʻz mashinangizda (Android Auto yoki tanish magnitola) oʻzi boshlanadi; begona mashinada avval «ruldamisiz?» deb soʻraydi.",
                        "«Avto» har qanday avtomobil safarini yozadi, taksida ham. «Qoʻlda» — faqat tugma bilan.",
                        "Yoʻl-yoʻlakay doʻkon yoki zapravkaga kirish yangi safar boʻlmaydi — shu safarning toʻxtashi boʻlib qoladi.",
                    )
                } else {
                    listOf(
                        "«Умный» стартует сам в вашей машине — Android Auto или знакомая магнитола; в чужой сначала спросит «вы за рулём?».",
                        "«Авто» пишет любую поездку на машине, и в такси тоже. «Вручную» — только кнопкой, слежение за движением выключено.",
                        "Заезд по пути — магазин, заправка — новой поездкой не становится: это остановка внутри той же.",
                    )
                },
            )
        }

        // Моя машина (Bluetooth CarLink)
        if (appState.tripStartMode != TripStartMode.MANUAL) {
            val savedIds = remember(appState.knownCarDevices) { appState.knownCarDevices.map { it.id }.toSet() }
            val available = remember(carLink.bondedAudioDevices, savedIds) {
                carLink.bondedAudioDevices.filter { it.id !in savedIds }
            }
            SettingsSection(
                header = if (isUz) "Mening mashinam" else "Моя машина",
                footer = if (isUz) "Shu qurilmalarga ulanganda safar boshlanadi."
                else "Поездка начинается при подключении к этим устройствам.",
            ) {
                SettingsInfoRow(
                    icon = "car",
                    iconTint = colors.textSecondary,
                    iconTone = IconTone.TRIP,
                    title = "Android Auto",
                    value = if (isUz) "doim" else "всегда",
                )
                if (!hasBtPerm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    RowDivider(insetStart = 16.dp)
                    SettingsActionRow(
                        title = if (isUz) "Bluetooth ruxsatini berish" else "Разрешить доступ к Bluetooth",
                        onClick = { btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT) },
                    )
                } else {
                    for (dev in appState.knownCarDevices) {
                        RowDivider(insetStart = 58.dp)
                        val isConnectedNow = carLink.isLinked && carLink.connectedDeviceAddress.equals(dev.id, ignoreCase = true)
                        RowItem(
                            icon = "car",
                            iconTint = colors.textSecondary,
                            iconTone = IconTone.TRIP,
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
                        RowDivider(insetStart = 16.dp)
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
                        RowDivider(insetStart = 16.dp)
                        Text(
                            text = if (isUz) "Mashinaga oʻtiring va telefoningizni Bluetooth orqali magnitolaga ulang — u shu yerda paydo boʻladi."
                            else "Сядьте в машину, подключите телефон к магнитоле по Bluetooth — она появится здесь.",
                            style = RadarTypography.body,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                }
                RowDivider(insetStart = 16.dp)
                SettingsInlineExplainer(
                    title = if (isUz) "Bu qanday ishlaydi" else "Как это работает",
                    bullets = if (isUz) {
                        listOf(
                            "Android Auto va Bluetooth magnitola ulanganda safar avtomatik boshlanadi.",
                            "Uzilgandan ikki daqiqa oʻtib safar tugaydi — zapravka yoki qisqa toʻxtash bitta safar boʻlib qoladi.",
                        )
                    } else {
                        listOf(
                            "Android Auto и знакомая Bluetooth-магнитола начинают поездку сразу при подключении.",
                            "Отключились — поездка закончится через две минуты. Заправка и магазин по пути останутся одной поездкой.",
                        )
                    },
                )
            }
        }

        // В поездке
        SettingsSection(header = if (isUz) "Safarda" else "В поездке") {
            SettingsToggleRow(
                title = if (isUz) "Ekranni oʻchirmaslik" else "Не гасить экран",
                checked = appState.keepScreenOn,
                onCheckedChange = { v -> scope.launch { settings.setKeepScreenOn(v) } },
            )
            RowDivider(insetStart = 16.dp)
            SettingsToggleRow(
                title = if (isUz) "Haydovchi boʻlib ishlayman" else "Работаю водителем",
                subtitle = if (isUz) "safarlar smenalarga yigʻiladi, ovoz qisqaroq" else "поездки собираются в смены, голос короче",
                checked = appState.workDriverMode,
                onCheckedChange = { v -> scope.launch { settings.setWorkDriverMode(v) } },
            )
            RowDivider(insetStart = 16.dp)
            SettingsInlineExplainer(
                title = if (isUz) "Bu qanday ishlaydi" else "Как это работает",
                bullets = if (isUz) {
                    listOf(
                        "Ekran telefon taymeri boʻyicha oʻchadi, kameralar haqida esa ovoz ogohlantiradi.",
                        "«Haydovchi boʻlib ishlayman» — taksi va yetkazib berish uchun: «Uyga/Ishga» maslahatlarisiz smena.",
                    )
                } else {
                    listOf(
                        "Экран гаснет по таймеру Android, а о камерах скажет голос.",
                        "«Работаю водителем» — для такси и доставки: смена от первого рейса до простоя дольше часа, без подсказок «Домой» и «На работу».",
                    )
                },
            )
        }

        // Работа в фоне (OEM-батарея на Android)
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
                        SettingsOemBatteryHelper.requestIgnoreBatteryOptimizations(context)
                        onRefreshPermissions()
                    }
                } else null,
            )
            RowDivider(insetStart = 16.dp)
            SettingsActionRow(
                title = if (isUz) "Avtoishga tushirish sozlamalari" else "Настройки автозапуска",
                onClick = { SettingsOemBatteryHelper.openVendorAutostartOrBattery(context) },
            )
        }
    }
}

// ============================================================================
// 3. Маршрут и погода (1:1 с RouteSettingsPage в SettingsPages.swift)
// ============================================================================

@Composable
private fun RouteSettingsPage(
    isUz: Boolean,
    backLabel: String,
    appState: AppSettingsState,
    settings: AppSettings,
    resumeTick: Int,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val permSnap = remember(resumeTick) { readPermissionSnapshot(context) }
    var confirmForgetPace by remember { mutableStateOf(false) }

    SettingsSubPageScaffold(
        title = if (isUz) "Marshrut va ob-havo" else "Маршрут и погода",
        backLabel = backLabel,
        onBack = onBack,
    ) {
        SettingsSection(header = if (isUz) "Marshrut" else "Маршрут") {
            SettingsToggleRow(
                title = if (isUz) "Burilishlarni ovoz bilan aytish" else "Повороты голосом",
                checked = appState.routeVoiceEnabled,
                onCheckedChange = { v -> scope.launch { settings.setRouteVoiceEnabled(v) } },
            )
            RowDivider(insetStart = 16.dp)
            SettingsToggleRow(
                title = if (isUz) "Variantlarni taklif qilish" else "Предлагать варианты",
                checked = appState.routeAlternativesEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.ROUTE_ALTS] = v } } },
            )
            RowDivider(insetStart = 16.dp)
            SettingsToggleRow(
                title = if (isUz) "Mening safarlarimni hisobga olish" else "Учитывать мои поездки",
                subtitle = if (appState.routeAlternativesEnabled) {
                    if (isUz) "tanish yoʻllar — yuqorida" else "знакомые дороги — выше"
                } else {
                    if (isUz) "variantlar yoqilganda ishlaydi" else "работает, когда предлагаются варианты"
                },
                checked = appState.personalRoutesEnabled,
                enabled = appState.routeAlternativesEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.PERSONAL_ROUTES] = v } } },
            )
            RowDivider(insetStart = 16.dp)
            SettingsToggleRow(
                title = if (isUz) "Yetib borish vaqti mening tempim boʻyicha" else "Время прибытия по моей езде",
                subtitle = if (isUz) "telefonda hisoblanadi" else "считается на телефоне",
                checked = appState.personalPaceEnabled,
                onCheckedChange = { v ->
                    if (v) {
                        scope.launch { settings.update { it[SettingsPrefKeys.PERSONAL_PACE] = true } }
                    } else {
                        confirmForgetPace = true
                    }
                },
            )
            RowDivider(insetStart = 16.dp)
            SettingsInlineExplainer(
                title = if (isUz) "Bu qanday ishlaydi" else "Как это работает",
                bullets = if (isUz) {
                    listOf(
                        "«Tanish» — siz avval yurgan yoʻl, «Xotirjamroq» — ilgari tezlik oshirgan kameralarsiz yoʻl.",
                        "Yetib borish vaqti 50 km safardan soʻng sizning odatiy tempingizga moslanadi — 15 % dan koʻp emas.",
                        "Hammasi telefonda hisoblanadi va hech qayerga yuborilmaydi.",
                    )
                } else {
                    listOf(
                        "«Знакомый» — путь, которым вы уже ездили, «Спокойнее» — без камер, где вы раньше превышали.",
                        "Время прибытия поправляется на ваш темп по свободной дороге — не больше 15 %, после 50 км поездок.",
                        "Всё считается на телефоне и никуда не отправляется.",
                    )
                },
            )
        }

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
            RowDivider(insetStart = 16.dp)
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
            RowDivider(insetStart = 16.dp)
            SettingsToggleRow(
                title = if (isUz) "Dovonlarda" else "На перевалах",
                subtitle = if (isUz) "Qamchiq, Taxtaqaracha — bitta ibora" else "Камчик, Тахтакарача — одна фраза",
                checked = appState.roadWeatherAlertsEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.ROAD_WEATHER] = v } } },
            )
            RowDivider(insetStart = 16.dp)
            SettingsInlineExplainer(
                title = if (isUz) "Bu qanday ishlaydi" else "Как это работает",
                bullets = if (isUz) {
                    listOf(
                        "Muzlamani yoʻl harorati va yogʻingarchilik boʻyicha hisoblaymiz; Oʻzgidromet ogohlantirishi ustuvor.",
                        "Dovonlarda qor, muzlama, tuman yoki shamol haqida 20–40 km oldindan aytadi; kamera ogohlantirishini boʻlmaydi.",
                        "Chiqish vaqti telefonda qoladi; ob-havo serveri qayerdaligingizni bilmaydi.",
                    )
                } else {
                    listOf(
                        "Гололёд считаем по температуре дороги и осадкам; предупреждение Узгидромета важнее расчёта.",
                        "На перевалах — фраза о снеге, гололёде, тумане или ветре за 20–40 км; она не перебивает предупреждение о камере.",
                        "Время выезда остаётся на телефоне; где вы, сервер погоды не знает.",
                    )
                },
            )
        }
    }

    if (confirmForgetPace) {
        SettingsConfirmDialog(
            title = if (isUz) "Oʻchirib unutaylikmi?" else "Выключить и забыть?",
            message = if (isUz) "Sizning tempingiz boʻyicha hisoblangan yetib borish vaqtini unutamiz. Qayta yoqsangiz — noldan boshlanadi."
            else "Забудем расчёт прибытия по вашей езде. Включите снова — начнём с нуля.",
            confirmLabel = if (isUz) "Oʻchirish va unutish" else "Выключить и забыть",
            cancelLabel = if (isUz) "Bekor qilish" else "Отмена",
            destructive = true,
            onConfirm = {
                confirmForgetPace = false
                scope.launch { settings.update { it[SettingsPrefKeys.PERSONAL_PACE] = false } }
            },
            onDismiss = { confirmForgetPace = false },
        )
    }
}

// ============================================================================
// 4. Карта и тема + CursorStylePicker (1:1 с MapSettingsPage + CursorStylePicker.swift)
// ============================================================================

@Composable
private fun MapSettingsPage(
    isUz: Boolean,
    backLabel: String,
    appState: AppSettingsState,
    settings: AppSettings,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()

    SettingsSubPageScaffold(
        title = if (isUz) "Xarita va mavzu" else "Карта и тема",
        backLabel = backLabel,
        onBack = onBack,
    ) {
        // Секция «Тема»: 3 сегмента Светлая / По солнцу / Тёмная
        val appearanceOrder = listOf(MapAppearance.LIGHT, MapAppearance.AUTO, MapAppearance.DARK)
        SettingsSection(
            header = if (isUz) "Mavzu" else "Тема",
            footer = if (isUz) "Faqat xarita emas, butun ilova uchun." else "Для всего приложения, не только карты.",
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                RadarSegmentedControl(
                    options = appearanceOrder.map { mapAppearanceLabel(it, isUz) },
                    selectedIndex = appearanceOrder.indexOf(appState.mapAppearance).coerceAtLeast(1),
                    onSelect = { idx -> scope.launch { settings.setMapAppearance(appearanceOrder[idx]) } },
                )
            }
        }

        // Секция «Значок на карте»: CursorStylePicker (4-колоночная сетка в StatCard)
        Column(modifier = Modifier.fillMaxWidth()) {
            FormHeader(if (isUz) "Xaritadagi belgi" else "Значок на карте")
            StatCard(
                modifier = Modifier.fillMaxWidth(),
                showBorder = false,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
            ) {
                CursorStylePicker(
                    selected = appState.cursorStyle,
                    isUz = isUz,
                    onSelect = { style -> scope.launch { settings.setCursorStyle(style) } },
                )
            }
        }

        // Секция «На карте»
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
            RowDivider(insetStart = 16.dp)
            SettingsToggleRow(
                title = if (isUz) "Panelda keyingi kamera" else "Следующая камера в панели",
                checked = appState.showNextCameraInPanel,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.NEXT_CAM_PANEL] = v } } },
            )
            RowDivider(insetStart = 16.dp)
            SettingsToggleRow(
                title = if (isUz) "Masshtab tugmalari" else "Кнопки масштаба",
                checked = appState.showZoomButtons,
                onCheckedChange = { v -> scope.launch { settings.setShowZoomButtons(v) } },
            )
        }
    }
}

/**
 * Выбор значка водителя на карте 1:1 с `CursorStylePicker.swift`:
 * - 4 колонки (`horizontal = 10dp`, `vertical = 12dp`),
 * - отдельная превью-коробка `72dp` (`radius = 12dp`, фон `colors.background`) с вертикальной
 *   полосой асфальта `34dp` (`textTertiary @ 16%`) и пунктирной осевой (`textTertiary @ 35%`),
 * - живой `MeCursorCanvas` / машинка с пружинным прыжком (`scale 1.12f`, `offset y = -4dp`),
 * - обводка `2dp accent` (vs `1dp stroke`) + правый верхний `checkCircle`,
 * - подпись `12sp` ПОД превью-коробкой.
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
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CursorStyle.entries.chunked(4).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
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
    val shape = RoundedCornerShape(RadarRadius.small)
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
        verticalArrangement = Arrangement.spacedBy(6.dp),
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
            // Полотно дороги (34dp) и пунктирная осевая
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

            // Живой курсор на дороге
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

            // Правый верхний значок выбора
            androidx.compose.animation.AnimatedVisibility(
                visible = isSelected,
                enter = scaleIn() + fadeIn(),
                exit = scaleOut() + fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp),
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

        // Подпись 12sp ПОД коробкой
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
// 5. Офлайн-карты (1:1 с OfflineMapsView.swift — БЕЗ сводной карточки и синих кнопок)
// ============================================================================

@Composable
private fun OfflineMapsPage(
    isUz: Boolean,
    backLabel: String,
    appState: AppSettingsState,
    userStore: UserPlacesAndCarStore,
    locationEngine: LocationEngine,
    offlineRegionService: OfflineRegionService,
    onBack: () -> Unit,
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
                // Пользователь отменил загрузку — не помечаем как ошибку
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
        backLabel = backLabel,
        onBack = onBack,
    ) {
        val cat = catalog
        if (isLoading && cat == null) {
            SettingsSection {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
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
                    iconTone = IconTone.MONEY,
                    title = if (isUz) "Viloyatlar roʻyxatini yuklab boʻlmadi." else "Не удалось загрузить список областей.",
                    titleRegular = true,
                    showChevron = false,
                )
                RowDivider(insetStart = 16.dp)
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
                SettingsSection(
                    header = if (isUz) "Sizning viloyatingiz" else "Ваша область",
                    footer = if (isUz) "Internetsiz xarita va qidiruv." else "Карта и поиск без интернета.",
                ) {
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

            val othersFooter = when {
                downloadedBytes > 0L -> if (isUz) {
                    "Band: ${formatMb(downloadedBytes, lang)}."
                } else {
                    "Занято ${formatMb(downloadedBytes, lang)}."
                }
                mine == null -> if (isUz) "Internetsiz xarita va qidiruv." else "Карта и поиск без интернета."
                else -> null
            }

            SettingsSection(
                header = if (mine == null) {
                    if (isUz) "Viloyatlar" else "Области"
                } else {
                    if (isUz) "Boshqa viloyatlar" else "Остальные области"
                },
                footer = othersFooter,
            ) {
                otherRegions.forEachIndexed { idx, region ->
                    if (idx > 0) RowDivider(insetStart = 58.dp)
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
                        icon = "trash",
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
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IconTile(
            icon = if (isRecommended) "download" else "map",
            tone = IconTone.MAP,
            size = if (isRecommended) 36.dp else 30.dp,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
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
                style = RadarTypography.caption,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        when {
            progress != null -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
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
