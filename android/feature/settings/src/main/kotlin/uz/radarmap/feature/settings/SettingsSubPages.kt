package uz.radarmap.feature.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.os.LocaleListCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uz.radarmap.audio.AlertPlayer
import uz.radarmap.audio.VoicePackManager
import uz.radarmap.data.AlertMode
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.AppSettingsState
import uz.radarmap.data.BackgroundAlertMode
import uz.radarmap.data.CameraFilter
import uz.radarmap.data.CameraStore
import uz.radarmap.data.CarAudioDevice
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
import uz.radarmap.data.VehicleEnergy
import uz.radarmap.data.VoiceGender
import uz.radarmap.data.VoiceMode
import uz.radarmap.designsystem.ChoiceChipPill
import uz.radarmap.designsystem.CircleActionButton
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.MetricTile
import uz.radarmap.designsystem.PrimaryButton
import uz.radarmap.designsystem.QuietButton
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.SecondaryButton
import uz.radarmap.designsystem.SettingsRow
import uz.radarmap.designsystem.SettingsToggleRow
import uz.radarmap.designsystem.SolidPanel
import uz.radarmap.designsystem.StatusBanner
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.FamilyRecipient
import uz.radarmap.domain.FineSchedule
import uz.radarmap.domain.MaintenanceItem
import uz.radarmap.domain.RegionCatalog
import uz.radarmap.domain.VoiceLanguage
import uz.radarmap.location.LocationEngine
import uz.radarmap.location.NotificationController
import uz.radarmap.map.R as MapR
import uz.radarmap.network.OfflineRegionService
import uz.radarmap.network.RemoteSyncService
import uz.radarmap.network.TelemetryAndShareService
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

private const val MAX_FAMILY_RECIPIENTS = 5
private const val MAX_DRIVER_NAME_LENGTH = 32
private const val MAX_TOLERANCE_KMH = 20
private const val BYTES_PER_MIB = 1024.0 * 1024.0
private const val FAMILY_SECRET_PREFIX = "family_w_"
private const val ASSETS_LICENSES_DIR = "Licenses"
private const val MIN_FEEDBACK_LENGTH = 4

@Composable
internal fun SettingsSubPageRouter(
    page: SettingsPage,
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
    onNavigateTo: (SettingsPage) -> Unit,
    onOpenPlacePicker: (PlaceSlot) -> Unit,
    onBack: () -> Unit,
) {
    when (page) {
        SettingsPage.CAMERAS_AND_SOUND -> CamerasAndSoundPage(
            isUz = isUz,
            appState = appState,
            settings = settings,
            alertPlayer = alertPlayer,
            onBack = onBack,
        )
        SettingsPage.TRIP_AND_CAR -> TripAndCarPage(
            isUz = isUz,
            appState = appState,
            settings = settings,
            locationEngine = locationEngine,
            resumeTick = resumeTick,
            onRefreshPermissions = onRequestRefreshPermissions,
            onBack = onBack,
        )
        SettingsPage.ROUTE -> RouteSettingsPage(
            isUz = isUz,
            appState = appState,
            settings = settings,
            onBack = onBack,
        )
        SettingsPage.MAP_AND_CURSOR -> MapAndCursorPage(
            isUz = isUz,
            appState = appState,
            settings = settings,
            onBack = onBack,
        )
        SettingsPage.OFFLINE_MAPS -> OfflineMapsPage(
            isUz = isUz,
            offlineRegionService = offlineRegionService,
            onBack = onBack,
        )
        SettingsPage.MY_PLACES -> MyPlacesPage(
            isUz = isUz,
            appState = appState,
            settings = settings,
            userStore = userStore,
            onOpenPlacePicker = onOpenPlacePicker,
            onBack = onBack,
        )
        SettingsPage.VEHICLE -> VehiclePage(
            isUz = isUz,
            appState = appState,
            settings = settings,
            userStore = userStore,
            onBack = onBack,
        )
        SettingsPage.FAMILY_SHARE -> FamilySharePage(
            isUz = isUz,
            appState = appState,
            settings = settings,
            storage = storage,
            secretStore = secretStore,
            userStore = userStore,
            shareService = shareService,
            onBack = onBack,
        )
        SettingsPage.LEARNING -> LearningPage(
            isUz = isUz,
            appState = appState,
            settings = settings,
            onBack = onBack,
        )
        SettingsPage.HISTORY_BACKUP -> HistoryBackupPage(
            isUz = isUz,
            tripStore = tripStore,
            fineStore = fineStore,
            cameraStore = cameraStore,
            onBack = onBack,
        )
        SettingsPage.PRIVACY -> PrivacyPage(
            isUz = isUz,
            appState = appState,
            settings = settings,
            onBack = onBack,
        )
        SettingsPage.LANGUAGE -> LanguagePage(
            isUz = isUz,
            appState = appState,
            settings = settings,
            onBack = onBack,
        )
        SettingsPage.NOTIFICATIONS -> NotificationsPage(
            isUz = isUz,
            resumeTick = resumeTick,
            onBack = onBack,
        )
        SettingsPage.PERMISSIONS -> PermissionsPage(
            isUz = isUz,
            resumeTick = resumeTick,
            onRefreshPermissions = onRequestRefreshPermissions,
            onBack = onBack,
        )
        SettingsPage.HELP_FAQ -> HelpFaqPage(
            isUz = isUz,
            onNavigateTo = onNavigateTo,
            onBack = onBack,
        )
        SettingsPage.FEEDBACK -> FeedbackPage(
            isUz = isUz,
            shareService = shareService,
            onBack = onBack,
        )
        SettingsPage.ABOUT -> AboutPage(
            isUz = isUz,
            cameraStore = cameraStore,
            remoteSyncService = remoteSyncService,
            onBack = onBack,
        )
    }
}

// ============================================================================
// Общий каркас подстраницы настроек
// ============================================================================

@Composable
private fun SettingsSubPageScaffold(
    title: String,
    onBack: () -> Unit,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalRadarColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircleActionButton(
                onClick = onBack,
                containerColor = colors.surface,
                size = 48.dp,
            ) {
                Text("‹", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = colors.textPrimary)
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = RadarTypography.headline,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            content()
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun <T> SettingsChipPicker(
    title: String,
    subtitle: String? = null,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    columns: Int = 3,
) {
    val colors = LocalRadarColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(text = title, style = RadarTypography.bodyMedium, color = colors.textPrimary)
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(text = subtitle, style = RadarTypography.caption, color = colors.textSecondary)
        }
        Spacer(Modifier.height(10.dp))
        options.chunked(columns).forEachIndexed { rowIdx, chunk ->
            if (rowIdx > 0) Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for ((value, label) in chunk) {
                    ChoiceChipPill(
                        label = label,
                        selected = value == selected,
                        onClick = { onSelect(value) },
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(columns - chunk.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

// ============================================================================
// 1. Камеры и звук
// ============================================================================

@Composable
private fun CamerasAndSoundPage(
    isUz: Boolean,
    appState: AppSettingsState,
    settings: AppSettings,
    alertPlayer: AlertPlayer,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val scope = rememberCoroutineScope()
    val voiceLang = if (isUz) VoiceLanguage.UZ else VoiceLanguage.RU

    SettingsSubPageScaffold(
        title = if (isUz) "Kameralar va ovoz" else "Камеры и звук",
        onBack = onBack,
    ) {
        SettingsGroupCard(title = if (isUz) "KAMERALAR" else "КАМЕРЫ") {
            SettingsChipPicker(
                title = if (isUz) "Kameralar filtri" else "Фильтр камер",
                options = listOf(
                    CameraFilter.ALL to (if (isUz) "Barchasi" else "Все"),
                    CameraFilter.CAMERAS to (if (isUz) "Kameralar" else "Камеры"),
                    CameraFilter.RADARS to (if (isUz) "Radarlar" else "Радары"),
                ),
                selected = appState.cameraFilter,
                onSelect = { f -> scope.launch { settings.setCameraFilter(f) } },
            )
            SettingsRowDivider()
            SettingsChipPicker(
                title = if (isUz) "Ogohlantirish rejimi" else "Режим оповещений",
                subtitle = if (isUz) "«Avto» shahar va trassani tezlikka qarab ajratadi"
                else "«Авто» сам различает город и трассу по скорости",
                options = listOf(
                    AlertMode.AUTO to (if (isUz) "Avto" else "Авто"),
                    AlertMode.CITY to (if (isUz) "Shahar" else "Город"),
                    AlertMode.HIGHWAY to (if (isUz) "Trassa" else "Трасса"),
                ),
                selected = appState.alertMode,
                onSelect = { m -> scope.launch { settings.setAlertMode(m) } },
            )
        }

        SettingsGroupCard(title = if (isUz) "TEZLIK CHEGARALARI" else "ЛИМИТЫ СКОРОСТИ") {
            SettingsToggleRow(
                title = if (isUz) "Tezlik cheklovlari" else "Лимиты скорости",
                subtitle = if (isUz) "Belgilar, oshirish va jarima bahosi uchun"
                else "Для знаков, предупреждений о превышении и расчёта штрафов",
                checked = appState.speedLimitsEnabled,
                onCheckedChange = { v -> scope.launch { settings.setSpeedLimitsEnabled(v) } },
            )
            SettingsRowDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (isUz) "Oshirish chegarasi" else "Допуск к лимиту",
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = if (appState.overspeedToleranceKmh == 0) {
                            if (isUz) "0 km/s" else "0 км/ч"
                        } else {
                            if (isUz) "+${appState.overspeedToleranceKmh} km/s" else "+${appState.overspeedToleranceKmh} км/ч"
                        },
                        style = RadarTypography.bodyMedium,
                        color = colors.accent,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Slider(
                    value = appState.overspeedToleranceKmh.toFloat(),
                    onValueChange = { v -> scope.launch { settings.setOverspeedTolerance(v.roundToInt()) } },
                    valueRange = 0f..MAX_TOLERANCE_KMH.toFloat(),
                    steps = MAX_TOLERANCE_KMH - 1,
                    colors = SliderDefaults.colors(
                        thumbColor = colors.accent,
                        activeTrackColor = colors.accent,
                    ),
                )
            }
            SettingsRowDivider()
            SettingsChipPicker(
                title = if (isUz) "Tezlik oshganda ovoz" else "Голос о превышении",
                options = listOf(
                    OverspeedVoice.NEAR_CAMERAS to (if (isUz) "Kamera oldida" else "У камер"),
                    OverspeedVoice.ALWAYS to (if (isUz) "Doim" else "Всегда"),
                    OverspeedVoice.OFF to (if (isUz) "Oʻchiq" else "Выкл."),
                ),
                selected = appState.overspeedVoice,
                onSelect = { v -> scope.launch { settings.setOverspeedVoice(v) } },
            )
        }

        SettingsGroupCard(title = if (isUz) "OVOZ VA SIGNAL" else "ЗВУК И ГОЛОС") {
            SettingsToggleRow(
                title = if (isUz) "Ovozni yoqish" else "Звук включён",
                checked = appState.soundEnabled,
                onCheckedChange = { v -> scope.launch { settings.setSoundEnabled(v) } },
            )
            SettingsRowDivider()
            SettingsChipPicker(
                title = if (isUz) "Ovoz rejimi" else "Режим голоса",
                options = listOf(
                    VoiceMode.SMART to (if (isUz) "Aqlli" else "Умный"),
                    VoiceMode.ALWAYS to (if (isUz) "Barchasi" else "Всегда"),
                    VoiceMode.OFF to (if (isUz) "Ovozsiz" else "Выкл."),
                ),
                selected = appState.voiceMode,
                onSelect = { m -> scope.launch { settings.setVoiceMode(m) } },
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Kamera oldida signal (bip)" else "Сигнал у камер (бип)",
                checked = appState.beepEnabled,
                onCheckedChange = { v -> scope.launch { settings.setBeepEnabled(v) } },
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Tebranish (vibratsiya)" else "Вибрация у камер",
                checked = appState.hapticsEnabled,
                onCheckedChange = { v -> scope.launch { settings.setHapticsEnabled(v) } },
            )
            SettingsRowDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (isUz) "Ovoz balandligi" else "Громкость голоса и сигнала",
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = "${(appState.voiceVolume * 100f).roundToInt()}%",
                        style = RadarTypography.bodyMedium,
                        color = colors.accent,
                    )
                }
                Slider(
                    value = appState.voiceVolume,
                    onValueChange = { v -> scope.launch { settings.setVoiceVolume(v) } },
                    valueRange = 0f..1f,
                    colors = SliderDefaults.colors(
                        thumbColor = colors.accent,
                        activeTrackColor = colors.accent,
                    ),
                )
            }
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Kechasi qisqaroq" else "Ночью короче",
                subtitle = if (isUz) "Quyosh botgach qisqa iboralar; tezlik oshsa toʻliq"
                else "После заката фразы короче; при превышении — полные",
                checked = appState.nightVoiceEnabled,
                onCheckedChange = { v -> scope.launch { settings.setNightVoiceEnabled(v) } },
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Yozilgan diktor ovozi" else "Записанный голос диктора",
                subtitle = if (isUz) "Sintezatorsiz jonli oʻzbekcha diktor paketlari"
                else "Живые записанные фразы (узбекские пакеты)",
                checked = appState.recordedVoiceEnabled,
                onCheckedChange = { v -> scope.launch { settings.setRecordedVoiceEnabled(v) } },
            )
            SettingsRowDivider()
            SettingsChipPicker(
                title = if (isUz) "Oʻzbekcha diktor ovozi" else "Голос узбекского пакета",
                options = listOf(
                    VoiceGender.FEMALE to (if (isUz) "Ayol ovozi" else "Женский (UZ)"),
                    VoiceGender.MALE to (if (isUz) "Erkak ovozi" else "Мужской (UZ)"),
                ),
                selected = appState.voiceGender,
                onSelect = { g -> scope.launch { settings.setVoiceGender(g) } },
                columns = 2,
            )
        }

        SecondaryButton(
            text = if (isUz) "Ogohlantirishni tinglash" else "Прослушать оповещение",
            onClick = {
                val packId = VoicePackManager.defaultPackId(voiceLang, appState.voiceGender)
                alertPlayer.playSample(language = voiceLang, voicePackId = packId)
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ============================================================================
// 2. Поездка и машина (+ Bluetooth CarLink + OEM Battery Guide)
// ============================================================================

@Composable
private fun TripAndCarPage(
    isUz: Boolean,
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
    val carLink by locationEngine.carLinkState.collectAsState()
    val batteryExempt = remember(resumeTick) { SettingsOemBatteryHelper.isIgnoringBatteryOptimizations(context) }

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

    val hasBtPerm = remember(resumeTick) { locationEngine.carLinkService.hasBluetoothConnectPermission() }

    SettingsSubPageScaffold(
        title = if (isUz) "Safar va mashina" else "Поездка и машина",
        onBack = onBack,
    ) {
        SettingsGroupCard(title = if (isUz) "SAFAR" else "ПОЕЗДКА") {
            SettingsChipPicker(
                title = if (isUz) "Safar boshlanishi" else "Старт поездки",
                subtitle = if (isUz) "«Aqlli» oʻz mashinangizda oʻzi boshlanadi, begonasida soʻraydi"
                else "«Умный» стартует в своей машине и спрашивает в чужой",
                options = listOf(
                    TripStartMode.SMART to (if (isUz) "Aqlli" else "Умный"),
                    TripStartMode.AUTO to (if (isUz) "Avto" else "Авто"),
                    TripStartMode.CAR_ONLY to (if (isUz) "Faqat mashina" else "Только авто"),
                    TripStartMode.MANUAL to (if (isUz) "Qoʻlda" else "Вручную"),
                ),
                selected = appState.tripStartMode,
                onSelect = { m -> scope.launch { settings.setTripStartMode(m) } },
                columns = 2,
            )
            SettingsRowDivider()
            SettingsChipPicker(
                title = if (isUz) "Fonda ogohlantirishlar" else "Оповещения в фоне",
                options = listOf(
                    BackgroundAlertMode.ALL to (if (isUz) "Barchasi" else "Все"),
                    BackgroundAlertMode.RADARS_ONLY to (if (isUz) "Faqat radar" else "Только радары"),
                    BackgroundAlertMode.OFF to (if (isUz) "Oʻchiq" else "Выкл."),
                ),
                selected = appState.backgroundAlertMode,
                onSelect = { m -> scope.launch { settings.setBackgroundAlertMode(m) } },
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Ekranni oʻchirmaslik" else "Не гасить экран",
                subtitle = if (isUz) "Safar davomida ekran yoniq turadi"
                else "Держать экран включённым во время активной поездки",
                checked = appState.keepScreenOn,
                onCheckedChange = { v -> scope.launch { settings.setKeepScreenOn(v) } },
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Haydovchi boʻlib ishlayman" else "Работаю водителем",
                subtitle = if (isUz) "Taksi va yetkazib berish smenalari uchun («Uyga/Ishga» maslahatlarisiz)"
                else "Для такси и доставки: смены без подсказок «Домой/На работу»",
                checked = appState.workDriverMode,
                onCheckedChange = { v -> scope.launch { settings.setWorkDriverMode(v) } },
            )
        }

        // Bluetooth CarLink
        SettingsGroupCard(title = "BLUETOOTH CARLINK") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isUz) "Mashina magnitolasi" else "Магнитола моей машины",
                            style = RadarTypography.bodyMedium,
                            color = colors.textPrimary,
                        )
                        val statusText = when {
                            carLink.isLinked -> if (isUz) "Ulangan: ${carLink.connectedDeviceName.orEmpty()}"
                            else "Подключено: ${carLink.connectedDeviceName.orEmpty()}"
                            else -> if (isUz) "Ulanmagan" else "Не подключено"
                        }
                        Text(
                            text = statusText,
                            style = RadarTypography.caption,
                            color = if (carLink.isLinked) colors.success else colors.textSecondary,
                        )
                    }
                    QuietButton(
                        text = if (isUz) "Yangilash" else "Обновить",
                        onClick = { locationEngine.carLinkService.refreshBondedDevices() },
                    )
                }

                if (!hasBtPerm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    SecondaryButton(
                        text = if (isUz) "Bluetooth ruxsatini berish" else "Разрешить доступ к Bluetooth",
                        onClick = { btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    val savedIds = appState.knownCarDevices.map { it.id }.toSet()
                    val allDevices: List<CarAudioDevice> = remember(carLink.bondedAudioDevices, appState.knownCarDevices) {
                        val map = LinkedHashMap<String, CarAudioDevice>()
                        for (d in appState.knownCarDevices) map[d.id] = d
                        for (d in carLink.bondedAudioDevices) map.putIfAbsent(d.id, d)
                        map.values.toList()
                    }
                    if (allDevices.isEmpty()) {
                        Text(
                            text = if (isUz) "Ulangan Bluetooth audio qurilmalar topilmadi. Avval telefoningizni mashina magnitolasiga ulang."
                            else "Сопряжённые Bluetooth-аудиоустройства не найдены. Подключите магнитолу в настройках телефона.",
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                        )
                    } else {
                        for (dev in allDevices) {
                            val selected = dev.id in savedIds
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (selected) colors.accentFill.copy(alpha = 0.12f) else colors.quietFill)
                                    .clickable {
                                        val next = if (selected) {
                                            appState.knownCarDevices.filterNot { it.id == dev.id }
                                        } else {
                                            appState.knownCarDevices + dev
                                        }
                                        scope.launch { settings.setKnownCarDevices(next) }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(dev.name, style = RadarTypography.bodyMedium, color = colors.textPrimary)
                                    Text(dev.id, style = RadarTypography.caption, color = colors.textTertiary)
                                }
                                Text(
                                    text = if (selected) "✓" else "+",
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (selected) colors.accent else colors.textSecondary,
                                )
                            }
                        }
                    }
                }
            }
        }

        // OEM Battery & Autostart Guide
        SettingsGroupCard(title = if (isUz) "BATAREYA VA AVTOISHGA TUSHIRISH" else "БАТАРЕЯ И АВТОЗАПУСК") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = SettingsOemBatteryHelper.vendorTitle(),
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = if (batteryExempt) {
                            if (isUz) "✓ Cheklovsiz" else "✓ Без ограничений"
                        } else {
                            if (isUz) "Cheklangan" else "Ограничено"
                        },
                        style = RadarTypography.caption,
                        fontWeight = FontWeight.SemiBold,
                        color = if (batteryExempt) colors.success else colors.warning,
                    )
                }
                Text(
                    text = SettingsOemBatteryHelper.hint(isUz),
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!batteryExempt) {
                        SecondaryButton(
                            text = if (isUz) "Cheklovni olish" else "Без ограничений",
                            onClick = {
                                SettingsOemBatteryHelper.requestIgnoreBatteryOptimizations(context)
                                onRefreshPermissions()
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    QuietButton(
                        text = if (isUz) "Avtoishga tushirish" else "Настройки OEM",
                        onClick = { SettingsOemBatteryHelper.openVendorAutostartOrBattery(context) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

// ============================================================================
// 3. Маршрут
// ============================================================================

@Composable
private fun RouteSettingsPage(
    isUz: Boolean,
    appState: AppSettingsState,
    settings: AppSettings,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    SettingsSubPageScaffold(
        title = if (isUz) "Marshrut" else "Маршрут",
        onBack = onBack,
    ) {
        SettingsGroupCard(title = if (isUz) "NAVIGATSIYA" else "НАВИГАЦИЯ") {
            SettingsToggleRow(
                title = if (isUz) "Burilishlarni ovoz bilan aytish" else "Повороты голосом",
                checked = appState.routeVoiceEnabled,
                onCheckedChange = { v -> scope.launch { settings.setRouteVoiceEnabled(v) } },
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Muqobil marshrutlarni taklif qilish" else "Предлагать варианты маршрута",
                checked = appState.routeAlternativesEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.ROUTE_ALTS] = v } } },
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Mening yoʻllarimni hisobga olish" else "Учитывать личные маршруты",
                subtitle = if (isUz) "Har kuni yuradigan yoʻlingizni ustun qoʻyadi"
                else "Предпочитает привычную дорогу домой и на работу",
                checked = appState.personalRoutesEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.PERSONAL_ROUTES] = v } } },
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Yetib borish vaqtini tempimga moslash" else "Время прибытия по моему темпу",
                checked = appState.personalPaceEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.PERSONAL_PACE] = v } } },
            )
        }

        SettingsGroupCard(title = if (isUz) "OB-HAVO" else "ПОГОДА") {
            SettingsToggleRow(
                title = if (isUz) "Xaritada kunlik ob-havo" else "Погода дня на карте",
                checked = appState.weatherTodayEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.WEATHER_TODAY] = v } } },
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Dovon va yoʻllarda ob-havo xavfi" else "Погода на дорогах и перевалах",
                subtitle = if (isUz) "Tuman, muzlama va qor haqida ogohlantirishlar"
                else "Предупреждения о гололёде, тумане и снеге на перевалах",
                checked = appState.roadWeatherAlertsEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.ROAD_WEATHER] = v } } },
            )
        }
    }
}

// ============================================================================
// 4. Карта и курсор (+ CursorStylePicker)
// ============================================================================

@Composable
private fun MapAndCursorPage(
    isUz: Boolean,
    appState: AppSettingsState,
    settings: AppSettings,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    SettingsSubPageScaffold(
        title = if (isUz) "Xarita va kursor" else "Карта и курсор",
        onBack = onBack,
    ) {
        SettingsGroupCard(title = if (isUz) "KOʻRINISH" else "ОФОРМЛЕНИЕ") {
            SettingsChipPicker(
                title = if (isUz) "Xarita mavzusi" else "Тема карты",
                subtitle = if (isUz) "«Quyosh boʻyicha» — kunduzi yorugʻ, tunda grafit"
                else "«По солнцу» — днём светлая, после заката тёмная",
                options = listOf(
                    MapAppearance.AUTO to mapAppearanceLabel(MapAppearance.AUTO, isUz),
                    MapAppearance.LIGHT to mapAppearanceLabel(MapAppearance.LIGHT, isUz),
                    MapAppearance.DARK to mapAppearanceLabel(MapAppearance.DARK, isUz),
                ),
                selected = appState.mapAppearance,
                onSelect = { a -> scope.launch { settings.setMapAppearance(a) } },
            )
        }

        SettingsGroupCard(title = if (isUz) "KURSOR USLUBI" else "ЗНАЧОК НА КАРТЕ (КУРСОР)") {
            CursorStylePicker(
                selected = appState.cursorStyle,
                isUz = isUz,
                onSelect = { c -> scope.launch { settings.setCursorStyle(c) } },
            )
        }

        SettingsGroupCard(title = if (isUz) "QATLAM VA TUGMALAR" else "СЛОИ И ПАНЕЛИ") {
            SettingsToggleRow(
                title = if (isUz) "Tirbandliklar qatlami" else "Слой пробок",
                checked = appState.trafficLayerEnabled,
                onCheckedChange = { v -> scope.launch { settings.setTrafficLayerEnabled(v) } },
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Joylar va muassasalar" else "Места и организации",
                checked = appState.placesLayerEnabled,
                onCheckedChange = { v -> scope.launch { settings.setPlacesLayerEnabled(v) } },
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Binolar" else "Здания на карте",
                checked = appState.buildingsLayerEnabled,
                onCheckedChange = { v -> scope.launch { settings.setBuildingsLayerEnabled(v) } },
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Safarda 3D qiyalik" else "3D-наклон в поездке",
                checked = appState.drive3DEnabled,
                onCheckedChange = { v -> scope.launch { settings.setDrive3DEnabled(v) } },
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Masshtab tugmalari (+ / −)" else "Кнопки масштаба (+ / −)",
                checked = appState.showZoomButtons,
                onCheckedChange = { v -> scope.launch { settings.setShowZoomButtons(v) } },
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Panelda keyingi kamera" else "Следующая камера в панели",
                checked = appState.showNextCameraInPanel,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.NEXT_CAM_PANEL] = v } } },
            )
        }
    }
}

@Composable
fun CursorStylePicker(
    selected: CursorStyle,
    isUz: Boolean,
    onSelect: (CursorStyle) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CursorStyle.entries.chunked(4).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (style in rowItems) {
                    val isSelected = style == selected
                    Surface(
                        onClick = { onSelect(style) },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 88.dp),
                        shape = RoundedCornerShape(14.dp),
                        color = if (isSelected) colors.accentFill.copy(alpha = 0.14f) else colors.quietFill,
                        border = BorderStroke(
                            width = if (isSelected) 2.dp else 1.dp,
                            color = if (isSelected) colors.accent else colors.hairline,
                        ),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            val drawableRes = cursorDrawableRes(style)
                            if (drawableRes != null) {
                                Image(
                                    painter = painterResource(drawableRes),
                                    contentDescription = cursorStyleLabel(style, isUz),
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.size(44.dp),
                                )
                            } else {
                                DefaultArrowCursorPreview(modifier = Modifier.size(40.dp))
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = cursorStyleLabel(style, isUz),
                                style = RadarTypography.caption,
                                fontSize = 11.sp,
                                color = if (isSelected) colors.accent else colors.textPrimary,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DefaultArrowCursorPreview(modifier: Modifier = Modifier) {
    val accent = LocalRadarColors.current.accent
    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val tipY = size.height * 0.12f
        val baseY = size.height * 0.88f
        val notchY = size.height * 0.70f
        val wingHalf = size.width * 0.34f

        val leftHalf = Path().apply {
            moveTo(cx, tipY)
            lineTo(cx, notchY)
            lineTo(cx - wingHalf, baseY)
            close()
        }
        val rightHalf = Path().apply {
            moveTo(cx, tipY)
            lineTo(cx + wingHalf, baseY)
            lineTo(cx, notchY)
            close()
        }
        val fullCone = Path().apply {
            moveTo(cx, tipY)
            lineTo(cx + wingHalf, baseY)
            lineTo(cx, notchY)
            lineTo(cx - wingHalf, baseY)
            close()
        }
        drawPath(leftHalf, color = Color(0xFF4CA8FF), style = Fill)
        drawPath(rightHalf, color = accent, style = Fill)
        drawPath(fullCone, color = Color.White, style = Stroke(width = 3f, join = StrokeJoin.Round))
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
    CursorStyle.SUV -> if (isUz) "Yoʻltanlamas" else "Джип"
    CursorStyle.CROSSOVER -> if (isUz) "Krossover" else "Кроссовер"
    CursorStyle.TAXI -> if (isUz) "Taksi" else "Такси"
    CursorStyle.SPORT -> if (isUz) "Sportkar" else "Спорткар"
    CursorStyle.PICKUP -> if (isUz) "Pikap" else "Пикап"
    CursorStyle.MOTO -> if (isUz) "Moto" else "Мото"
}

// ============================================================================
// 5. Оффлайн-карты
// ============================================================================

@Composable
private fun OfflineMapsPage(
    isUz: Boolean,
    offlineRegionService: OfflineRegionService,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val scope = rememberCoroutineScope()
    val catalog by offlineRegionService.catalog.collectAsState()
    val progressMap by offlineRegionService.downloadProgress.collectAsState()
    var isLoading by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    val lang = if (isUz) "uz" else "ru"

    LaunchedEffect(Unit) {
        isLoading = true
        offlineRegionService.loadCatalog(forceRefresh = false)
        isLoading = false
    }

    SettingsSubPageScaffold(
        title = if (isUz) "Oflayn xaritalar" else "Оффлайн-карты",
        subtitle = if (isUz) "Oʻzbekiston viloyatlari · internetsiz ishlaydi"
        else "Области Узбекистана · работают без интернета",
        onBack = onBack,
    ) {
        if (!statusMessage.isNullOrBlank()) {
            StatusBanner(
                text = statusMessage!!,
                onDismiss = { statusMessage = null },
            )
        }

        val cat = catalog
        if (isLoading && cat == null) {
            SolidPanel(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = if (isUz) "Viloyatlar roʻyxati yuklanmoqda…" else "Загружаю список областей…",
                    style = RadarTypography.body,
                    color = colors.textSecondary,
                )
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = colors.accent,
                    trackColor = colors.quietFill,
                )
            }
        } else if (cat == null) {
            SolidPanel(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = if (isUz) "Katalog yuklanmadi" else "Не удалось загрузить каталог",
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (isUz) "Internet aloqasini tekshiring va qayta urinib koʻring."
                    else "Проверьте подключение к интернету и попробуйте снова.",
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
                Spacer(Modifier.height(12.dp))
                SecondaryButton(
                    text = if (isUz) "Qayta urinish" else "Повторить",
                    onClick = {
                        scope.launch {
                            isLoading = true
                            offlineRegionService.loadCatalog(forceRefresh = true)
                            isLoading = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            val downloadedBytes = remember(cat, refreshTick, progressMap) {
                cat.regions
                    .filter { offlineRegionService.isRegionDownloaded(it, cat.version) }
                    .sumOf { it.totalBytes }
            }
            SolidPanel(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isUz) "Yuklangan: ${formatMb(downloadedBytes, lang)}"
                            else "Скачано: ${formatMb(downloadedBytes, lang)}",
                            style = RadarTypography.bodyMedium,
                            color = colors.textPrimary,
                        )
                        Text(
                            text = if (isUz) "Versiya v${cat.version} · ${cat.regions.size} viloyat"
                            else "Версия v${cat.version} · ${cat.regions.size} регионов",
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                        )
                    }
                    QuietButton(
                        text = if (isUz) "Yangilash" else "Обновить",
                        enabled = !isLoading,
                        onClick = {
                            scope.launch {
                                isLoading = true
                                offlineRegionService.loadCatalog(forceRefresh = true)
                                isLoading = false
                                refreshTick++
                            }
                        },
                    )
                }
            }

            SettingsGroupCard {
                cat.regions.forEachIndexed { idx, region ->
                    if (idx > 0) SettingsRowDivider()
                    OfflineRegionRow(
                        region = region,
                        lang = lang,
                        isUz = isUz,
                        isDownloaded = remember(region.id, cat.version, refreshTick, progressMap) {
                            offlineRegionService.isRegionDownloaded(region, cat.version)
                        },
                        progress = progressMap[region.id],
                        onDownload = {
                            scope.launch {
                                val ok = offlineRegionService.downloadRegion(region, cat.version)
                                refreshTick++
                                statusMessage = if (ok) {
                                    if (isUz) "${region.title(lang)} yuklab olindi"
                                    else "${region.title(lang)} — скачано"
                                } else {
                                    if (isUz) "Yuklashda xatolik: ${region.title(lang)}"
                                    else "Ошибка загрузки: ${region.title(lang)}"
                                }
                            }
                        },
                        onDelete = {
                            offlineRegionService.deleteRegion(region, cat.version)
                            refreshTick++
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun OfflineRegionRow(
    region: RegionCatalog.Region,
    lang: String,
    isUz: Boolean,
    isDownloaded: Boolean,
    progress: Double?,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalRadarColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = region.title(lang),
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                )
                val statusStr = when {
                    progress != null -> "${(progress * 100.0).roundToInt()}% · ${formatMb(region.totalBytes, lang)}"
                    isDownloaded -> (if (isUz) "Yuklangan" else "Скачано") + " · ${formatMb(region.totalBytes, lang)}"
                    else -> formatMb(region.totalBytes, lang)
                }
                Text(
                    text = statusStr,
                    style = RadarTypography.caption,
                    color = if (isDownloaded) colors.success else colors.textSecondary,
                )
            }
            Spacer(Modifier.width(10.dp))
            when {
                progress != null -> {
                    Text(
                        text = "${(progress * 100.0).roundToInt()}%",
                        style = RadarTypography.bodyMedium,
                        color = colors.accent,
                    )
                }
                isDownloaded -> {
                    QuietButton(
                        text = if (isUz) "Oʻchirish" else "Удалить",
                        textColor = colors.danger,
                        onClick = onDelete,
                    )
                }
                else -> {
                    SecondaryButton(
                        text = if (isUz) "Yuklash" else "Скачать",
                        onClick = onDownload,
                    )
                }
            }
        }
        if (progress != null) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { progress.toFloat().coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp)),
                color = colors.accent,
                trackColor = colors.quietFill,
            )
        }
    }
}

private fun formatMb(bytes: Long, lang: String): String {
    val mb = bytes.toDouble() / BYTES_PER_MIB
    val unit = if (RadarFormatting.isUzbek(lang)) "MB" else "МБ"
    return "${RadarFormatting.formatDecimal(mb, 1, lang)}\u00A0$unit"
}

// ============================================================================
// 6. Мои места
// ============================================================================

@Composable
private fun MyPlacesPage(
    isUz: Boolean,
    appState: AppSettingsState,
    settings: AppSettings,
    userStore: UserPlacesAndCarStore,
    onOpenPlacePicker: (PlaceSlot) -> Unit,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val scope = rememberCoroutineScope()
    val domainPlaces by userStore.places.collectAsState()

    val homeName = appState.homePlace?.name
        ?: domainPlaces.firstOrNull { it.kind == UserPlacesAndCarStore.KIND_HOME }?.title
    val workName = appState.workPlace?.name
        ?: domainPlaces.firstOrNull { it.kind == UserPlacesAndCarStore.KIND_WORK }?.title

    val combinedFavorites = remember(appState.favorites, domainPlaces) {
        val byId = LinkedHashMap<String, Pair<String, String>>()
        for (p in appState.favorites) byId[p.id] = p.name to p.subtitle
        for (p in domainPlaces.filter { it.kind == UserPlacesAndCarStore.KIND_FAVORITE }) {
            byId.putIfAbsent(p.id, p.title to p.subtitle)
        }
        byId.entries.map { Triple(it.key, it.value.first, it.value.second) }
    }

    SettingsSubPageScaffold(
        title = if (isUz) "Mening joylarim" else "Мои места",
        onBack = onBack,
    ) {
        SettingsGroupCard(title = if (isUz) "UY VA ISH" else "ДОМ И РАБОТА") {
            PlaceSlotRow(
                title = if (isUz) "Uy" else "Дом",
                address = homeName,
                isUz = isUz,
                onPick = { onOpenPlacePicker(PlaceSlot.HOME) },
                onClear = {
                    scope.launch {
                        settings.setPlaceSlot(PlaceSlot.HOME, null)
                        userStore.setHome(null)
                    }
                },
            )
            SettingsRowDivider()
            PlaceSlotRow(
                title = if (isUz) "Ish" else "Работа",
                address = workName,
                isUz = isUz,
                onPick = { onOpenPlacePicker(PlaceSlot.WORK) },
                onClear = {
                    scope.launch {
                        settings.setPlaceSlot(PlaceSlot.WORK, null)
                        userStore.setWork(null)
                    }
                },
            )
        }

        SettingsGroupCard(title = if (isUz) "TANLANGANLAR" else "ИЗБРАННОЕ") {
            if (combinedFavorites.isEmpty()) {
                Text(
                    text = if (isUz) "Tanlangan manzillar hozircha yoʻq. Ularni xarita yoki qidiruvdan qoʻshishingiz mumkin."
                    else "В избранном пока пусто. Добавляйте места из поиска или с карты.",
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                combinedFavorites.forEachIndexed { idx, (id, name, subtitle) ->
                    if (idx > 0) SettingsRowDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 56.dp)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(name, style = RadarTypography.bodyMedium, color = colors.textPrimary)
                            if (subtitle.isNotBlank()) {
                                Text(subtitle, style = RadarTypography.caption, color = colors.textSecondary)
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        QuietButton(
                            text = if (isUz) "Oʻchirish" else "Удалить",
                            textColor = colors.danger,
                            onClick = {
                                scope.launch {
                                    settings.setFavorites(appState.favorites.filterNot { it.id == id })
                                    userStore.removePlace(id)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaceSlotRow(
    title: String,
    address: String?,
    isUz: Boolean,
    onPick: () -> Unit,
    onClear: () -> Unit,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 60.dp)
            .clickable(onClick = onPick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = RadarTypography.bodyMedium, color = colors.textPrimary)
            Text(
                text = address ?: (if (isUz) "Belgilanmagan — tanlash uchun bosing" else "Не задано — нажмите, чтобы выбрать"),
                style = RadarTypography.caption,
                color = if (address != null) colors.accent else colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        if (address != null) {
            QuietButton(
                text = if (isUz) "Tozalash" else "Убрать",
                textColor = colors.danger,
                onClick = onClear,
            )
        } else {
            Text("›", fontSize = 20.sp, color = colors.textTertiary)
        }
    }
}

// ============================================================================
// 7. Автомобиль (+ Maintenance CRUD)
// ============================================================================

@Composable
private fun VehiclePage(
    isUz: Boolean,
    appState: AppSettingsState,
    settings: AppSettings,
    userStore: UserPlacesAndCarStore,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val scope = rememberCoroutineScope()
    val maintenance by userStore.maintenanceItems.collectAsState()
    val lang = if (isUz) "uz" else "ru"

    var plateDraft by remember(appState.licensePlate) { mutableStateOf(appState.licensePlate) }
    var newMaintTitle by remember { mutableStateOf("") }
    var newMaintKm by remember { mutableStateOf("") }
    var newMaintDays by remember { mutableStateOf("") }

    SettingsSubPageScaffold(
        title = if (isUz) "Avtomobil" else "Автомобиль",
        onBack = onBack,
    ) {
        SettingsGroupCard(title = if (isUz) "YOQILGʻI TURI" else "ТИП ДВИГАТЕЛЯ / ТОПЛИВА") {
            SettingsChipPicker(
                title = if (isUz) "Mashina nimada yuradi" else "Энергия автомобиля",
                subtitle = if (isUz) "Qidiruvda AGTKSh, AYOQSH yoki zaryadkalarni birinchi chiqaradi"
                else "Приоритет АГНКС, АЗС или зарядок в быстром поиске",
                options = VehicleEnergy.entries.map { it to vehicleEnergyLabel(it, isUz) },
                selected = appState.vehicleEnergy,
                onSelect = { e -> scope.launch { settings.setVehicleEnergy(e) } },
                columns = 2,
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Avtokundalik yuritish" else "Вести автодневник",
                subtitle = if (isUz) "Yoqilgʻi va texnik xizmat yozuvlari faqat telefonda"
                else "Журнал заправок и ТО хранится только на телефоне",
                checked = appState.carLogEnabled,
                onCheckedChange = { v -> scope.launch { settings.setCarLogEnabled(v) } },
            )
        }

        SettingsGroupCard(title = if (isUz) "DAVLAT RAQAMI" else "ГОСНОМЕР (ЛОКАЛЬНО)") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = plateDraft,
                    onValueChange = { next ->
                        plateDraft = next.uppercase(Locale.US).take(14)
                        scope.launch { settings.setLicensePlate(plateDraft) }
                    },
                    label = { Text(if (isUz) "Masalan: 01 A 777 AA" else "Например: 01 A 777 AA") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.hairline,
                        focusedTextColor = colors.textPrimary,
                        unfocusedTextColor = colors.textPrimary,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = if (isUz) "Davlat raqami serverga yuborilmaydi — faqat telefoningizda saqlanadi."
                    else "Госномер никогда не отправляется на сервер и хранится только локально.",
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
            }
        }

        SettingsGroupCard(title = if (isUz) "TEXNIK XIZMAT (TX)" else "РЕГЛАМЕНТ ТО И НАПОМИНАНИЯ") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (maintenance.isEmpty()) {
                    Text(
                        text = if (isUz) "Hozircha TX eslatmalari yoʻq. Quyidan qoʻshing."
                        else "Список ТО пуст. Добавьте замену масла, ОСАГО или техосмотр ниже.",
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                    )
                } else {
                    for (item in maintenance) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = colors.quietFill,
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(item.title, style = RadarTypography.bodyMedium, color = colors.textPrimary)
                                val metaParts = buildList {
                                    item.intervalKm?.let { add("${RadarFormatting.formatInt(it.toLong(), lang)} ${if (isUz) "km" else "км"}") }
                                    item.intervalDays?.let { add("$it ${if (isUz) "kun" else "дн."}") }
                                    item.lastDoneEpochSec?.let {
                                        val dateStr = RadarFormatting.shortDate(it, lang)
                                        add(if (isUz) "Bajarildi: $dateStr" else "Сделано: $dateStr")
                                    }
                                }
                                if (metaParts.isNotEmpty()) {
                                    Text(
                                        text = metaParts.joinToString(" · "),
                                        style = RadarTypography.caption,
                                        color = colors.textSecondary,
                                    )
                                }
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SecondaryButton(
                                        text = if (isUz) "Bajarildi" else "Сделано",
                                        onClick = {
                                            val nowSec = System.currentTimeMillis() / 1000.0
                                            scope.launch {
                                                userStore.addOrUpdateMaintenance(item.copy(lastDoneEpochSec = nowSec))
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                    QuietButton(
                                        text = if (isUz) "Oʻchirish" else "Удалить",
                                        textColor = colors.danger,
                                        onClick = { scope.launch { userStore.removeMaintenance(item.id) } },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (isUz) "Yangi TX qoʻshish" else "Добавить напоминание ТО",
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                )
                OutlinedTextField(
                    value = newMaintTitle,
                    onValueChange = { newMaintTitle = it.take(64) },
                    label = { Text(if (isUz) "Nomi (masalan: Moy almashtirish)" else "Название (напр. Замена масла)") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = newMaintKm,
                        onValueChange = { newMaintKm = it.filter(Char::isDigit).take(6) },
                        label = { Text(if (isUz) "Interval (km)" else "Интервал (км)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = newMaintDays,
                        onValueChange = { newMaintDays = it.filter(Char::isDigit).take(4) },
                        label = { Text(if (isUz) "Interval (kun)" else "Интервал (дн.)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    )
                }
                PrimaryButton(
                    text = if (isUz) "Qoʻshish" else "Добавить",
                    enabled = newMaintTitle.isNotBlank(),
                    onClick = {
                        val title = newMaintTitle.trim()
                        if (title.isNotEmpty()) {
                            val item = MaintenanceItem(
                                id = UUID.randomUUID().toString(),
                                title = title,
                                intervalKm = newMaintKm.toIntOrNull(),
                                intervalDays = newMaintDays.toIntOrNull(),
                                lastDoneEpochSec = System.currentTimeMillis() / 1000.0,
                            )
                            scope.launch { userStore.addOrUpdateMaintenance(item) }
                            newMaintTitle = ""
                            newMaintKm = ""
                            newMaintDays = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

// ============================================================================
// 8. Близкие (Family Share — SecretStore W -> R, Android Share Sheet, Revoke)
// ============================================================================

@Composable
private fun FamilySharePage(
    isUz: Boolean,
    appState: AppSettingsState,
    settings: AppSettings,
    storage: Storage,
    secretStore: SecretStore,
    userStore: UserPlacesAndCarStore,
    shareService: TelemetryAndShareService,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val recipients by userStore.familyRecipients.collectAsState()

    var driverNameDraft by remember(appState.driverName) { mutableStateOf(appState.driverName) }
    var newName by remember { mutableStateOf("") }
    var newEmoji by remember { mutableStateOf("❤️") }
    var newEveryTrip by remember { mutableStateOf(false) }
    var statusBanner by remember { mutableStateOf<String?>(null) }

    val emojiChoices = listOf("❤️", "👩", "👨", "👵", "🚗", "⭐")

    fun ensureWriteKey(recipientId: String): String {
        val secretKey = FAMILY_SECRET_PREFIX + recipientId
        return secretStore.getSecret(secretKey) ?: SecretStore.generateWriteKey().also { w ->
            secretStore.putSecret(secretKey, w)
        }
    }

    fun shareRecipientLink(recipient: FamilyRecipient) {
        scope.launch {
            val writeKey = ensureWriteKey(recipient.id)
            val publicToken = SecretStore.derivePublicToken(writeKey)
            val webUrl = "${AppConfig.SYNC_BASE_URL}/api/eta/f/$publicToken"
            val bot = storage.get(Storage.Keys.ETA_BOT_USERNAME) ?: shareService.probeEtaBot()
            val tgLine = bot?.let { "\nTelegram: https://t.me/$it?start=f_$publicToken" }.orEmpty()
            val text = if (isUz) {
                "RadarMap orqali yetib borish vaqtimni kuzating:\n$webUrl$tgLine"
            } else {
                "Следить за моим временем прибытия в RadarMap:\n$webUrl$tgLine"
            }
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            val chooser = Intent.createChooser(
                sendIntent,
                if (isUz) "Havolani yuborish (${recipient.name})" else "Отправить ссылку (${recipient.name})",
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(chooser) }
        }
    }

    fun revokeRecipient(recipient: FamilyRecipient, deleteAfter: Boolean) {
        scope.launch {
            val secretKey = FAMILY_SECRET_PREFIX + recipient.id
            val oldKey = secretStore.getSecret(secretKey)
            if (oldKey != null) {
                val oldToken = SecretStore.derivePublicToken(oldKey)
                runCatching {
                    shareService.pushEta(
                        writeKey = oldKey,
                        publicToken = oldToken,
                        etaEpochSec = null,
                        leftMeters = 0,
                        status = "idle",
                        driverName = null,
                        goingHome = false,
                        revoke = true,
                    )
                }
            }
            if (deleteAfter) {
                secretStore.removeSecret(secretKey)
                userStore.removeFamily(recipient.id)
                statusBanner = if (isUz) "${recipient.name} oʻchirildi" else "${recipient.name} удалён"
            } else {
                val freshKey = SecretStore.generateWriteKey()
                secretStore.putSecret(secretKey, freshKey)
                statusBanner = if (isUz) "Yangi havola yaratildi — yuboring" else "Ссылка обновлена — отправьте новую"
                shareRecipientLink(recipient)
            }
        }
    }

    SettingsSubPageScaffold(
        title = if (isUz) "Yaqinlar (yetib borish)" else "Близкие (Family Share)",
        subtitle = if (isUz) "Faqat yetib borish vaqti koʻrinadi, xarita va manzil emas"
        else "Видно только время прибытия — без карты, маршрута и скорости",
        onBack = onBack,
    ) {
        if (!statusBanner.isNullOrBlank()) {
            StatusBanner(text = statusBanner!!, onDismiss = { statusBanner = null })
        }

        SettingsGroupCard(title = if (isUz) "ISMINGIZ" else "ВАШЕ ИМЯ ДЛЯ БЛИЗКИХ") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
            ) {
                OutlinedTextField(
                    value = driverNameDraft,
                    onValueChange = { v ->
                        driverNameDraft = v.take(MAX_DRIVER_NAME_LENGTH)
                        scope.launch { settings.setDriverName(driverNameDraft) }
                    },
                    label = { Text(if (isUz) "Yaqinlar koʻradigan ism" else "Как вас подписать близким") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        SettingsGroupCard(
            title = if (isUz) "YAQINLAR (${recipients.size}/$MAX_FAMILY_RECIPIENTS)"
            else "ПОЛУЧАТЕЛИ (${recipients.size}/$MAX_FAMILY_RECIPIENTS)",
        ) {
            if (recipients.isEmpty()) {
                Text(
                    text = if (isUz) "Hozircha hech kim qoʻshilmagan. 5 tagacha yaqin kishini qoʻshish mumkin."
                    else "Близких пока нет. Можно добавить до $MAX_FAMILY_RECIPIENTS человек — у каждого своя защищённая ссылка.",
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                recipients.forEachIndexed { idx, r ->
                    if (idx > 0) SettingsRowDivider()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${r.emoji} ${r.name}".trim(),
                                style = RadarTypography.bodyMedium,
                                color = colors.textPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(
                                checked = r.enabled,
                                onCheckedChange = { enabled ->
                                    scope.launch { userStore.addOrUpdateFamily(r.copy(enabled = enabled)) }
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = colors.accentFill,
                                ),
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ChoiceChipPill(
                                label = if (isUz) "Uyga ketganda" else "Когда домой",
                                selected = !r.everyTrip,
                                onClick = { scope.launch { userStore.addOrUpdateFamily(r.copy(everyTrip = false)) } },
                                modifier = Modifier.weight(1f),
                            )
                            ChoiceChipPill(
                                label = if (isUz) "Har bir safar" else "Каждая поездка",
                                selected = r.everyTrip,
                                onClick = { scope.launch { userStore.addOrUpdateFamily(r.copy(everyTrip = true)) } },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SecondaryButton(
                                text = if (isUz) "Havola" else "Поделиться",
                                onClick = { shareRecipientLink(r) },
                                modifier = Modifier.weight(1f),
                            )
                            QuietButton(
                                text = if (isUz) "Almashtirish" else "Сменить",
                                onClick = { revokeRecipient(r, deleteAfter = false) },
                            )
                            QuietButton(
                                text = "✕",
                                textColor = colors.danger,
                                onClick = { revokeRecipient(r, deleteAfter = true) },
                            )
                        }
                    }
                }
            }
        }

        if (recipients.size < MAX_FAMILY_RECIPIENTS) {
            SettingsGroupCard(title = if (isUz) "YAQIN QOʻSHISH" else "ДОБАВИТЬ БЛИЗКОГО") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it.take(MAX_DRIVER_NAME_LENGTH) },
                        label = { Text(if (isUz) "Ism (masalan: Ona)" else "Имя (например: Мама)") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (em in emojiChoices) {
                            ChoiceChipPill(
                                label = em,
                                selected = newEmoji == em,
                                onClick = { newEmoji = em },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ChoiceChipPill(
                            label = if (isUz) "Uyga ketganda" else "Когда еду домой",
                            selected = !newEveryTrip,
                            onClick = { newEveryTrip = false },
                            modifier = Modifier.weight(1f),
                        )
                        ChoiceChipPill(
                            label = if (isUz) "Har bir safar" else "Каждая поездка",
                            selected = newEveryTrip,
                            onClick = { newEveryTrip = true },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    PrimaryButton(
                        text = if (isUz) "Qoʻshish va havolani yuborish" else "Добавить и отправить ссылку",
                        enabled = newName.isNotBlank(),
                        onClick = {
                            val cleanName = newName.trim()
                            if (cleanName.isNotEmpty()) {
                                val recipient = FamilyRecipient(
                                    id = UUID.randomUUID().toString(),
                                    name = cleanName,
                                    emoji = newEmoji,
                                    everyTrip = newEveryTrip,
                                    enabled = true,
                                )
                                val w = SecretStore.generateWriteKey()
                                secretStore.putSecret(FAMILY_SECRET_PREFIX + recipient.id, w)
                                scope.launch {
                                    userStore.addOrUpdateFamily(recipient)
                                    shareRecipientLink(recipient)
                                }
                                newName = ""
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

// ============================================================================
// 9. Обучение и подсказки
// ============================================================================

@Composable
private fun LearningPage(
    isUz: Boolean,
    appState: AppSettingsState,
    settings: AppSettings,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    SettingsSubPageScaffold(
        title = if (isUz) "Oʻrganish va maslahatlar" else "Обучение и подсказки",
        onBack = onBack,
    ) {
        SettingsGroupCard {
            SettingsToggleRow(
                title = if (isUz) "Tanish kameralarda jimjitlik" else "Умная тишина у знакомых камер",
                subtitle = if (isUz) "6 marta xotirjam oʻtgan kameralaringizda ovoz bezovta qilmaydi"
                else "Молчит у камер, которые вы 6 раз подряд проехали в лимите",
                checked = appState.smartSilenceEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.SMART_SILENCE] = v } } },
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Uchoyoq radarlar koʻp turadigan joylar" else "Частые места треног",
                subtitle = if (isUz) "Oldindan xabar beradi, agar haydovchilar tez-tez belgilagan boʻlsa"
                else "Предупреждает заранее в местах, где часто стоят треноги",
                checked = appState.tripodHotspotsEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.TRIPOD_HOTSPOTS] = v } } },
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Manzil boʻyicha maslahatlar («Uyga/Ishga»)" else "Подсказки цели («Домой / На работу»)",
                checked = appState.destinationSuggestionsEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.DEST_SUGGESTIONS] = v } } },
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Ishga borish vaqtini eslab qolish" else "Обучение времени дороги на работу",
                checked = appState.commuteLearningEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.COMMUTE_LEARNING] = v } } },
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Qachon chiqishni eslatish" else "Напоминания о выезде",
                checked = appState.departureRemindersEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.DEPARTURE_REMINDERS] = v } } },
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Mashina qayerda qolganini eslab qolish" else "Подсказка «Где оставили машину»",
                checked = appState.parkedCarHintEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.PARKED_CAR] = v } } },
            )
        }
    }
}

// ============================================================================
// 10. История и резервная копия (iOS-совместимый JSON через SAF)
// ============================================================================

@Composable
private fun HistoryBackupPage(
    isUz: Boolean,
    tripStore: TripStore,
    fineStore: FineStore,
    cameraStore: CameraStore,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val trips by tripStore.history.collectAsState()
    val days by tripStore.days.collectAsState()
    val lifetime by tripStore.lifetime.collectAsState()
    val fines by fineStore.fines.collectAsState()
    val lang = if (isUz) "uz" else "ru"

    var statusBanner by remember { mutableStateOf<String?>(null) }
    var eraseConfirmStep by remember { mutableIntStateOf(0) } // 0=hidden, 1=step1, 2=step2

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val customCams = cameraStore.cameras.value.filter { it.id < 0 }
                    val json = tripStore.exportBackup(
                        appVersion = resolveAppVersionName(context),
                        customCameras = customCams,
                        hiddenIds = cameraStore.hiddenCameraIds(),
                    )
                    context.contentResolver.openOutputStream(uri)?.use { os ->
                        os.write(json.toByteArray(Charsets.UTF_8))
                        os.flush()
                    } ?: error("Cannot open output stream")
                }.isSuccess
            }
            statusBanner = if (ok) {
                if (isUz) "Zaxira nusxa (JSON) saqlandi" else "Резервная копия JSON сохранена"
            } else {
                if (isUz) "Faylga yozib boʻlmadi" else "Не удалось сохранить резервную копию"
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val raw = runCatching {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                }.getOrNull() ?: return@withContext null
                val customCams = cameraStore.cameras.value.filter { it.id < 0 }
                val merged = tripStore.importBackupJson(
                    json = raw,
                    customCameras = customCams,
                    hiddenIds = cameraStore.hiddenCameraIds(),
                ) ?: return@withContext null
                // Восстанавливаем свои и скрытые камеры из копии
                val existingCustomIds = customCams.map { it.id }.toSet()
                for (cam in merged.customCameras) {
                    if (cam.id !in existingCustomIds) cameraStore.addCustomCamera(cam)
                }
                val existingHidden = cameraStore.hiddenCameraIds()
                for (hid in merged.hiddenCameraIds) {
                    if (hid !in existingHidden) cameraStore.hideCamera(hid)
                }
                merged
            }
            statusBanner = if (result != null) {
                if (isUz) "Tiklandi: +${result.addedTrips} safar, +${result.addedDays} kun"
                else "Восстановлено: +${result.addedTrips} поездок, +${result.addedDays} дн."
            } else {
                if (isUz) "Fayl notoʻgʻri yoki RadarMap nusxasi emas"
                else "Не удалось прочитать файл — проверьте формат JSON RadarMap"
            }
        }
    }

    SettingsSubPageScaffold(
        title = if (isUz) "Tarix va zaxira nusxa" else "История и резервная копия",
        subtitle = if (isUz) "iOS va Android oʻrtasida mos JSON formati"
        else "iOS-совместимый формат JSON · слияние без потерь",
        onBack = onBack,
    ) {
        if (!statusBanner.isNullOrBlank()) {
            StatusBanner(text = statusBanner!!, onDismiss = { statusBanner = null })
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MetricTile(
                value = trips.size.toString(),
                label = if (isUz) "Safarlar (30 kun)" else "Поездок (30 дн.)",
                modifier = Modifier.weight(1f),
            )
            MetricTile(
                value = days.size.toString(),
                label = if (isUz) "Kunlar tarixda" else "Дней в истории",
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MetricTile(
                value = RadarFormatting.distance(lifetime.distanceMeters, lang),
                label = if (isUz) "Jami masofa" else "Всего пройдено",
                modifier = Modifier.weight(1f),
            )
            MetricTile(
                value = fines.size.toString(),
                label = if (isUz) "Jarimalar" else "Штрафов",
                modifier = Modifier.weight(1f),
            )
        }

        SettingsGroupCard(title = if (isUz) "JSON NUSXA (IOS BILAN MOS)" else "РЕЗЕРВНАЯ КОПИЯ JSON") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = if (isUz) "Barcha safarlar, kunlik xulosalar va yashirin kameralarni bitta JSON faylga saqlang yoki boshqa telefondan (iPhone/Android) tiklang."
                    else "Сохраните все поездки, дневные сводки и свои камеры в один файл JSON или восстановите копию с iPhone или другого Android.",
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
                SecondaryButton(
                    text = if (isUz) "JSON nusxani saqlash" else "Сохранить копию JSON",
                    onClick = {
                        val stamp = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
                        exportLauncher.launch("radarmap-backup-$stamp.json")
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                QuietButton(
                    text = if (isUz) "JSON fayldan tiklash" else "Восстановить из файла JSON",
                    onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        SettingsGroupCard(title = if (isUz) "XAVFLI HUDUD" else "ОЧИСТКА") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SecondaryButton(
                    text = if (isUz) "Butun tarixni oʻchirish" else "Стереть всю историю",
                    destructive = true,
                    onClick = { eraseConfirmStep = 1 },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = if (isUz) "Barcha safarlar va kunlik yakunlar qaytarib boʻlmaydigan tarzda oʻchiriladi."
                    else "Все поездки, дневные итоги и счётчики удалятся безвозвратно.",
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
            }
        }
    }

    if (eraseConfirmStep == 1) {
        AlertDialog(
            onDismissRequest = { eraseConfirmStep = 0 },
            title = { Text(if (isUz) "Tarixni oʻchirasizmi?" else "Стереть всю историю?") },
            text = {
                Text(
                    if (isUz) "Hozir ${trips.size} ta safar va ${days.size} kunlik xulosa saqlangan. Avval JSON nusxa saqlashni tavsiya qilamiz."
                    else "Сейчас сохранено ${trips.size} поездок и ${days.size} дней. Советуем сначала сохранить резервную копию JSON.",
                )
            },
            confirmButton = {
                TextButton(onClick = { eraseConfirmStep = 2 }) {
                    Text(if (isUz) "Davom etish" else "Продолжить", color = colors.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { eraseConfirmStep = 0 }) {
                    Text(if (isUz) "Bekor qilish" else "Отмена")
                }
            },
        )
    } else if (eraseConfirmStep == 2) {
        AlertDialog(
            onDismissRequest = { eraseConfirmStep = 0 },
            title = { Text(if (isUz) "Tasdiqlang" else "Подтвердите удаление") },
            text = {
                Text(
                    if (isUz) "Bu amalni bekor qilib boʻlmaydi. Barcha safarlar va statistika butunlay oʻchiriladi."
                    else "Это действие необратимо. Вся история поездок и пожизненные счётчики будут удалены.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        eraseConfirmStep = 0
                        scope.launch {
                            tripStore.eraseAll()
                            statusBanner = if (isUz) "Tarix tozalandi" else "Вся история удалена"
                        }
                    },
                ) {
                    Text(if (isUz) "Ha, butunlay oʻchirish" else "Да, удалить навсегда", color = colors.danger, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { eraseConfirmStep = 0 }) {
                    Text(if (isUz) "Bekor qilish" else "Отмена")
                }
            },
        )
    }
}

// ============================================================================
// 11. Приватность
// ============================================================================

@Composable
private fun PrivacyPage(
    isUz: Boolean,
    appState: AppSettingsState,
    settings: AppSettings,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    SettingsSubPageScaffold(
        title = if (isUz) "Maxfiylik" else "Приватность",
        onBack = onBack,
    ) {
        SettingsGroupCard {
            SettingsToggleRow(
                title = if (isUz) "Anonim statistika yuborish" else "Анонимная статистика использования",
                subtitle = if (isUz) "Shaxsiy maʼlumotsiz, har 30 kunda yangilanadigan tasodifiy ID"
                else "Без аккаунтов и PII, случайный UUID с ротацией каждые 30 дней",
                checked = appState.anonymousUsageStatsEnabled,
                onCheckedChange = { v -> scope.launch { settings.setUsageStatsEnabled(v) } },
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Tirbandliklarni aniqlashga yordam berish" else "Помогать с пробками",
                subtitle = if (isUz) "Uy va ishdan 300 m radiusda va safar boshi/oxirida hech narsa yuborilmaydi"
                else "Без device ID; начало/конец и 300 м вокруг дома/работы отрезаются всегда",
                checked = appState.trafficProbesEnabled,
                onCheckedChange = { v -> scope.launch { settings.setTrafficProbesEnabled(v) } },
            )
            SettingsRowDivider()
            SettingsToggleRow(
                title = if (isUz) "Qulflangan ekranda manzilni yashirish" else "Скрывать цель на экране блокировки",
                checked = appState.lockScreenPrivate,
                onCheckedChange = { v -> scope.launch { settings.setLockScreenPrivate(v) } },
            )
        }

        SettingsGroupCard {
            SettingsRow(
                title = if (isUz) "Maxfiylik siyosati" else "Политика конфиденциальности",
                subtitle = AppConfig.PRIVACY_POLICY_URL,
                onClick = { openExternalUrl(context, AppConfig.PRIVACY_POLICY_URL) },
            )
        }

        SolidPanel(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = if (isUz) "Maʼlumotlaringiz telefoningizda qoladi" else "Ваши данные остаются на телефоне",
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (isUz) "Safarlar, jarimalar, davlat raqami, uy va ish manzillari hech qachon serverga uzatilmaydi."
                else "Поездки, штрафы, госномер, Дом и Работа хранятся только локально и не уходят на сервер.",
                style = RadarTypography.caption,
                color = colors.textSecondary,
            )
        }
    }
}

// ============================================================================
// 12. Язык (живое переключение через AppCompatDelegate.setApplicationLocales)
// ============================================================================

@Composable
private fun LanguagePage(
    isUz: Boolean,
    appState: AppSettingsState,
    settings: AppSettings,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val scope = rememberCoroutineScope()

    val options = listOf(
        Triple(
            AppLanguage.SYSTEM,
            if (isUz) "Tizim tili" else "Как в системе",
            if (isUz) "Android sozlamalariga mos" else "По языку телефона Android",
        ),
        Triple(AppLanguage.RU, "Русский", "Русский интерфейс и голос"),
        Triple(AppLanguage.UZ, "Oʻzbekcha", "Oʻzbekcha interfeys va jonli diktor ovozi"),
    )

    SettingsSubPageScaffold(
        title = "Язык · Til",
        onBack = onBack,
    ) {
        SettingsGroupCard {
            options.forEachIndexed { idx, (lang, title, subtitle) ->
                if (idx > 0) SettingsRowDivider()
                val selected = appState.language == lang
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 60.dp)
                        .clickable {
                            scope.launch { settings.setLanguage(lang) }
                            val locales = when (lang) {
                                AppLanguage.SYSTEM -> LocaleListCompat.getEmptyLocaleList()
                                AppLanguage.RU -> LocaleListCompat.forLanguageTags("ru")
                                AppLanguage.UZ -> LocaleListCompat.forLanguageTags("uz")
                            }
                            AppCompatDelegate.setApplicationLocales(locales)
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(title, style = RadarTypography.bodyMedium, color = colors.textPrimary)
                        Text(subtitle, style = RadarTypography.caption, color = colors.textSecondary)
                    }
                    if (selected) {
                        Text("✓", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = colors.accent)
                    }
                }
            }
        }
    }
}

// ============================================================================
// 13. Уведомления (диплинк в системные каналы + описание всех 4 каналов)
// ============================================================================

@Composable
private fun NotificationsPage(
    isUz: Boolean,
    resumeTick: Int,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val enabled = remember(resumeTick) { readPermissionSnapshot(context).notifications }

    val channels = listOf(
        Triple(
            NotificationController.CHANNEL_TRIP_ONGOING,
            if (isUz) "Faol safar" else "Активная поездка",
            if (isUz) "Tezlik, cheklov, «Radar!», «Ovoz» va «Toʻxtatish» tugmalari"
            else "Живая панель: скорость, лимит, кнопки «Радар!», «Звук» и «Стоп»",
        ),
        Triple(
            NotificationController.CHANNEL_CAMERA_APPROACHING,
            if (isUz) "Kameraga yaqinlashish" else "Приближение к камере",
            if (isUz) "Fonda va aqlli soatlarda (Wear OS) yuqori ustuvorlikdagi signal"
            else "Высокоприоритетный сигнал в фоне и на умных часах Wear OS",
        ),
        Triple(
            NotificationController.CHANNEL_INTERACTIVE_PROMPTS,
            if (isUz) "Yoʻldagi savollar" else "Вопросы в дороге",
            if (isUz) "«Ruldamisiz?» va «AGTKShda gaz bormi?» tezkor javoblari"
            else "Интерактивные кнопки «Я за рулём / пассажир» и статус АГНКС",
        ),
        Triple(
            NotificationController.CHANNEL_REMINDERS,
            if (isUz) "Yakunlar va eslatmalar" else "Итоги и напоминания",
            if (isUz) "Safar xulosasi, TX muddatlari va jarima chegirmasi eslatmalari"
            else "Итоги поездки, напоминания о ТО и сроках оплаты штрафов",
        ),
    )

    SettingsSubPageScaffold(
        title = if (isUz) "Bildirishnomalar" else "Уведомления",
        onBack = onBack,
    ) {
        SolidPanel(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = if (enabled) {
                    if (isUz) "✓ Bildirishnomalar yoqilgan" else "✓ Уведомления разрешены"
                } else {
                    if (isUz) "Bildirishnomalar oʻchirilgan" else "Уведомления выключены в системе"
                },
                style = RadarTypography.bodyMedium,
                color = if (enabled) colors.success else colors.warning,
            )
            Spacer(Modifier.height(10.dp))
            SecondaryButton(
                text = if (isUz) "Tizim bildirishnoma sozlamalari" else "Настройки уведомлений Android",
                onClick = { openAppNotificationSettings(context) },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        SettingsGroupCard(title = if (isUz) "4 TA BILDIRISHNOMA KANALI" else "4 КАНАЛА УВЕДОМЛЕНИЙ") {
            channels.forEachIndexed { idx, (channelId, title, desc) ->
                if (idx > 0) SettingsRowDivider()
                SettingsRow(
                    title = title,
                    subtitle = desc,
                    onClick = { openChannelNotificationSettings(context, channelId) },
                )
            }
        }
    }
}

private fun openAppNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
        .onFailure { SettingsOemBatteryHelper.openAppDetailsSettings(context) }
}

private fun openChannelNotificationSettings(context: Context, channelId: String) {
    val intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
        .onFailure { openAppNotificationSettings(context) }
}

// ============================================================================
// 14. Разрешения (живой чек-лист из 6 пунктов)
// ============================================================================

@Composable
private fun PermissionsPage(
    isUz: Boolean,
    resumeTick: Int,
    onRefreshPermissions: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val snap = remember(resumeTick) { readPermissionSnapshot(context) }

    val fineLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { onRefreshPermissions() }

    val singlePermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { onRefreshPermissions() }

    SettingsSubPageScaffold(
        title = if (isUz) "Ruxsatlar" else "Разрешения",
        onBack = onBack,
    ) {
        SettingsGroupCard {
            PermissionRow(
                title = if (isUz) "Aniq geolokatsiya (GPS)" else "Точная геолокация",
                subtitle = if (isUz) "Tezlik va kameralar masofasi uchun" else "Для скорости и расстояния до камер",
                granted = snap.fineLocation,
                isUz = isUz,
                onFix = {
                    fineLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                        ),
                    )
                },
            )
            SettingsRowDivider()
            PermissionRow(
                title = if (isUz) "Fonda geolokatsiya («Har doim»)" else "Геолокация в фоне («Всегда»)",
                subtitle = if (isUz) "Ekran oʻchiq boʻlganda ogohlantirish" else "Оповещения с выключенным экраном",
                granted = snap.backgroundLocation,
                isUz = isUz,
                onFix = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && snap.fineLocation) {
                        singlePermLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                    } else {
                        SettingsOemBatteryHelper.openAppDetailsSettings(context)
                    }
                },
            )
            SettingsRowDivider()
            PermissionRow(
                title = if (isUz) "Bildirishnomalar" else "Уведомления",
                subtitle = if (isUz) "Safar paneli va fon ogohlantirishlari" else "Шторка поездки и фоновые алерты",
                granted = snap.notifications,
                isUz = isUz,
                onFix = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        singlePermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        openAppNotificationSettings(context)
                    }
                },
            )
            SettingsRowDivider()
            PermissionRow(
                title = if (isUz) "Harakatni aniqlash" else "Распознавание движения",
                subtitle = if (isUz) "Safarni avtomatik boshlash uchun" else "Автостарт и тишина пешком/дома",
                granted = snap.activityRecognition,
                isUz = isUz,
                onFix = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        singlePermLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION)
                    } else {
                        SettingsOemBatteryHelper.openAppDetailsSettings(context)
                    }
                },
            )
            SettingsRowDivider()
            PermissionRow(
                title = "Bluetooth Connect (CarLink)",
                subtitle = if (isUz) "Mashina magnitolasini tanish uchun" else "Для распознавания магнитолы авто",
                granted = snap.bluetoothConnect,
                isUz = isUz,
                onFix = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        singlePermLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                    } else {
                        SettingsOemBatteryHelper.openAppDetailsSettings(context)
                    }
                },
            )
            SettingsRowDivider()
            PermissionRow(
                title = if (isUz) "Batareya cheklovisiz ishlash" else "Исключение оптимизации батареи",
                subtitle = if (isUz) "Fonda GPS uzilib qolmasligi uchun" else "Чтобы система не останавливала GPS в фоне",
                granted = snap.batteryExempt,
                isUz = isUz,
                onFix = {
                    SettingsOemBatteryHelper.requestIgnoreBatteryOptimizations(context)
                    onRefreshPermissions()
                },
            )
        }

        QuietButton(
            text = if (isUz) "Ilova tizim sozlamalarini ochish" else "Открыть системные настройки приложения",
            onClick = { SettingsOemBatteryHelper.openAppDetailsSettings(context) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun PermissionRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    isUz: Boolean,
    onFix: () -> Unit,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 60.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = RadarTypography.bodyMedium, color = colors.textPrimary)
            Text(subtitle, style = RadarTypography.caption, color = colors.textSecondary)
        }
        Spacer(Modifier.width(10.dp))
        if (granted) {
            Text(
                text = if (isUz) "✓ Yoqilgan" else "✓ Вкл.",
                style = RadarTypography.bodyMedium,
                color = colors.success,
                fontWeight = FontWeight.SemiBold,
            )
        } else {
            SecondaryButton(
                text = if (isUz) "Yoqish" else "Включить",
                onClick = onFix,
            )
        }
    }
}

// ============================================================================
// 15. Помощь и FAQ
// ============================================================================

private data class FaqItem(
    val qRu: String,
    val aRu: String,
    val qUz: String,
    val aUz: String,
    val targetPage: SettingsPage? = null,
    val linkRu: String? = null,
    val linkUz: String? = null,
)

@Composable
private fun HelpFaqPage(
    isUz: Boolean,
    onNavigateTo: (SettingsPage) -> Unit,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val lang = if (isUz) "uz" else "ru"
    val brvText = RadarFormatting.money(FineSchedule.BRV, lang)

    val items = remember(brvText) {
        listOf(
            FaqItem(
                qRu = "Работают ли оповещения о камерах без интернета?",
                aRu = "Да. Вся база стационарных камер и радаров Узбекистана встроена в приложение и обновляется с криптографической подписью Ed25519. Для карты без интернета скачайте свою область в разделе «Оффлайн-карты».",
                qUz = "Kameralar haqida ogohlantirish internetsiz ishlaydimi?",
                aUz = "Ha. Oʻzbekistonning barcha statsionar kamera va radarlar bazasi ilova ichida saqlanadi va Ed25519 imzosi bilan yangilanadi. Xarita internetsiz koʻrinishi uchun «Oflayn xaritalar»dan viloyatingizni yuklab oling.",
                targetPage = SettingsPage.OFFLINE_MAPS,
                linkRu = "Открыть «Оффлайн-карты»",
                linkUz = "«Oflayn xaritalar»ni ochish",
            ),
            FaqItem(
                qRu = "Почему не предупредило о камере?",
                aRu = "Проверьте звук и «Умную тишину» (камеры, которые вы 6 раз проехали в лимите, не беспокоят голосом). Также камера могла быть скрыта вами вручную — проверьте список скрытых камер в «О приложении».",
                qUz = "Nega kamera haqida ogohlantirmadi?",
                aUz = "Ovoz va «Tanish kameralarda jimjitlik» sozlamasini tekshiring (6 marta limitda oʻtgan kameralar ovozsiz qoladi). Yoki kamera qoʻlda yashirilgan boʻlishi mumkin — «Ilova haqida» boʻlimidan tekshiring.",
                targetPage = SettingsPage.ABOUT,
                linkRu = "Открыть «Скрытые камеры»",
                linkUz = "«Yashirin kameralar»ni ochish",
            ),
            FaqItem(
                qRu = "Как считаются штрафы по БРВ?",
                aRu = "По КоАО РУз ст. 128-3 (1 БРВ = $brvText, нештрафуемый допуск +5 км/ч): превышение +6…20 км/ч = 1 БРВ, +21…40 км/ч = 5 БРВ, свыше +40 км/ч = 9 БРВ. При оплате в течение 15 дней действует скидка 50%.",
                qUz = "BHM boʻyicha jarimalar qanday hisoblanadi?",
                aUz = "OʻzR MJtK 128-3-moddasiga koʻra (1 BHM = $brvText, jarimasiz chegara +5 km/soat): +6…20 km/soat = 1 BHM, +21…40 km/soat = 5 BHM, +40 km/soatdan yuqori = 9 BHM. 15 kun ichida toʻlansa 50% chegirma.",
            ),
            FaqItem(
                qRu = "Как экономить батарею и не терять GPS в фоне?",
                aRu = "Вдали от камер RadarMap автоматически снижает частоту GPS. Чтобы Xiaomi, Samsung или Honor не останавливали сервис при выключенном экране, включите автозапуск и режим «Без ограничений» для батареи.",
                qUz = "Batareyani qanday tejash va fonda GPSni yoʻqotmaslik mumkin?",
                aUz = "Kameralardan uzoqda RadarMap GPS chastotasini oʻzi pasaytiradi. Xiaomi, Samsung yoki Honor ekran oʻchganda xizmatni toʻxtatmasligi uchun avtoishga tushirish va batareyada «Cheklovsiz» rejimini yoqing.",
                targetPage = SettingsPage.TRIP_AND_CAR,
                linkRu = "Настройка батареи OEM",
                linkUz = "OEM batareya sozlamalari",
            ),
            FaqItem(
                qRu = "Как работает узбекский голос?",
                aRu = "В приложение встроены два записанных пакета живого узбекского диктора (женский и мужской), работающие полностью оффлайн. Выбрать голос и послушать пример можно в «Камеры и звук».",
                qUz = "Oʻzbekcha ovoz qanday ishlaydi?",
                aUz = "Ilovada ikkita jonli oʻzbekcha diktor paketi (ayol va erkak) mavjud boʻlib, toʻliq oflayn ishlaydi. Ovozni tanlash va tinglash uchun «Kameralar va ovoz»ga oʻting.",
                targetPage = SettingsPage.CAMERAS_AND_SOUND,
                linkRu = "Открыть «Камеры и звук»",
                linkUz = "«Kameralar va ovoz»ni ochish",
            ),
            FaqItem(
                qRu = "Можно ли перенести историю с iPhone на Android?",
                aRu = "Да. Экспортируйте JSON-копию на iPhone и откройте этот файл через «Восстановить из файла JSON» на Android — формат полностью совместим, дубликаты не создаются.",
                qUz = "Tarixni iPhoneʼdan Androidʼga koʻchirish mumkinmi?",
                aUz = "Ha. iPhoneʼda JSON nusxa saqlang va Androidʼda «JSON fayldan tiklash» orqali oching — format toʻliq mos, takroriy yozuvlar yaratilmaydi.",
                targetPage = SettingsPage.HISTORY_BACKUP,
                linkRu = "Открыть «История и копия»",
                linkUz = "«Tarix va nusxa»ni ochish",
            ),
        )
    }

    var expandedIndex by remember { mutableIntStateOf(0) }

    SettingsSubPageScaffold(
        title = if (isUz) "Yordam va FAQ" else "Помощь и FAQ",
        onBack = onBack,
    ) {
        SettingsGroupCard {
            items.forEachIndexed { idx, item ->
                if (idx > 0) SettingsRowDivider()
                val expanded = expandedIndex == idx
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { expandedIndex = if (expanded) -1 else idx }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (isUz) item.qUz else item.qRu,
                            style = RadarTypography.bodyMedium,
                            color = colors.textPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (expanded) "−" else "+",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.accent,
                        )
                    }
                    if (expanded) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = if (isUz) item.aUz else item.aRu,
                            style = RadarTypography.body,
                            color = colors.textSecondary,
                        )
                        val target = item.targetPage
                        val linkLabel = if (isUz) item.linkUz else item.linkRu
                        if (target != null && !linkLabel.isNullOrBlank()) {
                            Spacer(Modifier.height(10.dp))
                            QuietButton(
                                text = linkLabel,
                                textColor = colors.accent,
                                onClick = { onNavigateTo(target) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }

        SecondaryButton(
            text = if (isUz) "Dasturchiga yozish" else "Написать разработчику",
            onClick = { onNavigateTo(SettingsPage.FEEDBACK) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ============================================================================
// 16. Обратная связь (анонимный FEEDBACK UUID, без PII)
// ============================================================================

@Composable
private fun FeedbackPage(
    isUz: Boolean,
    shareService: TelemetryAndShareService,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val categories = listOf(
        "cameras" to (if (isUz) "Kameralar" else "Камеры"),
        "map" to (if (isUz) "Xarita" else "Карта"),
        "voice" to (if (isUz) "Ovoz" else "Голос"),
        "bug" to (if (isUz) "Xatolik" else "Ошибка"),
        "idea" to (if (isUz) "Taklif" else "Идея"),
    )

    var selectedCat by remember { mutableStateOf("cameras") }
    var message by remember { mutableStateOf("") }
    var contact by remember { mutableStateOf("") }
    var isSending by remember { mutableStateOf(false) }
    var resultBanner by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    SettingsSubPageScaffold(
        title = if (isUz) "Fikr-mulohaza" else "Обратная связь",
        subtitle = if (isUz) "Anonim yuboriladi · shaxsiy maʼlumotsiz"
        else "Отправляется анонимно · без персональных данных",
        onBack = onBack,
    ) {
        resultBanner?.let { (text, ok) ->
            StatusBanner(
                text = text,
                accentColor = if (ok) colors.success else colors.danger,
                onDismiss = { resultBanner = null },
            )
        }

        SettingsGroupCard(title = if (isUz) "MAVZU" else "КАТЕГОРИЯ") {
            SettingsChipPicker(
                title = if (isUz) "Nima haqida yozmoqchisiz?" else "О чём сообщение?",
                options = categories,
                selected = selectedCat,
                onSelect = { selectedCat = it },
                columns = 3,
            )
        }

        SettingsGroupCard(title = if (isUz) "XABAR" else "СООБЩЕНИЕ") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = message,
                    onValueChange = { message = it.take(1800) },
                    label = { Text(if (isUz) "Xabaringizni yozing" else "Опишите проблему или предложение") },
                    minLines = 4,
                    maxLines = 8,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = contact,
                    onValueChange = { contact = it.take(120) },
                    label = { Text(if (isUz) "Aloqa (ixtiyoriy, Telegram/email)" else "Контакт для ответа (необязательно)") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                PrimaryButton(
                    text = if (isSending) {
                        if (isUz) "Yuborilmoqda…" else "Отправляю…"
                    } else {
                        if (isUz) "Yuborish" else "Отправить"
                    },
                    enabled = !isSending && message.trim().length >= MIN_FEEDBACK_LENGTH,
                    onClick = {
                        scope.launch {
                            isSending = true
                            val payload = "[$selectedCat] ${message.trim()}"
                            val ok = shareService.sendFeedback(
                                message = payload,
                                contact = contact.trim().ifEmpty { null },
                                appVersion = resolveAppVersionName(context),
                            )
                            isSending = false
                            if (ok) {
                                message = ""
                                resultBanner = (if (isUz) "Rahmat! Xabar yuborildi." else "Спасибо! Сообщение отправлено.") to true
                            } else {
                                resultBanner = (if (isUz) "Yuborib boʻlmadi — internetni tekshiring." else "Не удалось отправить — проверьте сеть.") to false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

// ============================================================================
// 17. О приложении (+ Обновление базы + Скрытые камеры + Лицензии из assets/Licenses)
// ============================================================================

@Composable
private fun AboutPage(
    isUz: Boolean,
    cameraStore: CameraStore,
    remoteSyncService: RemoteSyncService,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cameras by cameraStore.cameras.collectAsState()
    val dbVersion by cameraStore.dbVersion.collectAsState()
    val syncState by remoteSyncService.state.collectAsState()
    val lang = if (isUz) "uz" else "ru"

    var hiddenRefreshTick by remember { mutableIntStateOf(0) }
    var activeLicenseFile by remember { mutableStateOf<String?>(null) }
    var licenseText by remember { mutableStateOf("") }

    val hiddenIds = remember(cameras, hiddenRefreshTick) {
        cameraStore.hiddenCameraIds().sorted()
    }

    val licenseFiles = remember {
        runCatching {
            context.assets.list(ASSETS_LICENSES_DIR)
                ?.filter { it.endsWith(".txt") }
                ?.sorted()
        }.getOrNull().orEmpty().ifEmpty {
            listOf(
                "license-maplibre-native.txt",
                "license-noto-sans.txt",
                "license-osm-bright.txt",
                "license-maplibre-native-ios.txt",
            )
        }
    }

    // Просмотрщик текста конкретной лицензии из assets/Licenses/*.txt
    val selectedLicense = activeLicenseFile
    if (selectedLicense != null) {
        BackHandler { activeLicenseFile = null }
        LaunchedEffect(selectedLicense) {
            licenseText = withContext(Dispatchers.IO) {
                runCatching {
                    context.assets.open("$ASSETS_LICENSES_DIR/$selectedLicense")
                        .bufferedReader(Charsets.UTF_8)
                        .use { it.readText() }
                }.getOrDefault("—")
            }
        }
        SettingsSubPageScaffold(
            title = licenseDisplayTitle(selectedLicense),
            subtitle = selectedLicense,
            onBack = { activeLicenseFile = null },
        ) {
            SolidPanel(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = licenseText.ifEmpty { if (isUz) "Yuklanmoqda…" else "Загрузка…" },
                    style = RadarTypography.caption.copy(fontFamily = FontFamily.Monospace),
                    color = colors.textPrimary,
                )
            }
        }
        return
    }

    val appVersion = remember { resolveAppVersionName(context) }

    SettingsSubPageScaffold(
        title = if (isUz) "Ilova haqida" else "О приложении",
        onBack = onBack,
    ) {
        SolidPanel(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "RadarMap",
                style = RadarTypography.title,
                color = colors.accent,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = (if (isUz) "Versiya" else "Версия") + " $appVersion",
                style = RadarTypography.body,
                color = colors.textSecondary,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (isUz) "Bepul, reklamasiz va kuzatuvsiz. Oʻzbekiston haydovchilari uchun."
                else "Бесплатно, без рекламы и слежки. Для водителей Узбекистана.",
                style = RadarTypography.caption,
                color = colors.textSecondary,
            )
        }

        // База камер + OTA-проверка
        SettingsGroupCard(title = if (isUz) "KAMERALAR BAZASI" else "БАЗА КАМЕР") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (isUz) "Bazadagi kameralar" else "Камер в базе",
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = "${RadarFormatting.formatInt(cameras.size.toLong(), lang)} · v$dbVersion",
                        style = RadarTypography.bodyMedium,
                        color = colors.accent,
                        fontWeight = FontWeight.Bold,
                    )
                }

                val syncLabel = when (val st = syncState) {
                    RemoteSyncService.SyncState.Idle -> null
                    RemoteSyncService.SyncState.Checking -> if (isUz) "Tekshirilmoqda…" else "Проверяю обновления…"
                    RemoteSyncService.SyncState.Downloading -> if (isUz) "Yangi baza yuklanmoqda…" else "Загружаю новую базу…"
                    RemoteSyncService.SyncState.UpToDate -> if (isUz) "✓ Baza dolzarb" else "✓ База актуальна"
                    is RemoteSyncService.SyncState.Updated -> if (isUz) "✓ Yangilandi: ${st.count} kamera"
                    else "✓ Обновлено: ${st.count} камер"
                    is RemoteSyncService.SyncState.Failed -> if (isUz) "Xatolik: ${st.reason}" else "Ошибка: ${st.reason}"
                }
                if (syncLabel != null) {
                    Text(
                        text = syncLabel,
                        style = RadarTypography.caption,
                        color = when (syncState) {
                            is RemoteSyncService.SyncState.Failed -> colors.danger
                            is RemoteSyncService.SyncState.Updated,
                            RemoteSyncService.SyncState.UpToDate,
                            -> colors.success
                            else -> colors.textSecondary
                        },
                    )
                }

                val busy = syncState is RemoteSyncService.SyncState.Checking ||
                    syncState is RemoteSyncService.SyncState.Downloading
                SecondaryButton(
                    text = if (isUz) "Yangilanishlarni tekshirish" else "Проверить обновления",
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            remoteSyncService.checkDatabase(force = true)
                            remoteSyncService.checkOverridesIfDue(force = true)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // Скрытые камеры
        SettingsGroupCard(
            title = if (isUz) "YASHIRIN KAMERALAR (${hiddenIds.size})"
            else "СКРЫТЫЕ КАМЕРЫ (${hiddenIds.size})",
        ) {
            if (hiddenIds.isEmpty()) {
                Text(
                    text = if (isUz) "Yashirilgan kameralar yoʻq." else "Скрытых камер нет.",
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                hiddenIds.forEachIndexed { idx, camId ->
                    if (idx > 0) SettingsRowDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 52.dp)
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (isUz) "Kamera #$camId" else "Камера #$camId",
                            style = RadarTypography.bodyMedium,
                            color = colors.textPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        QuietButton(
                            text = if (isUz) "Qaytarish" else "Вернуть",
                            textColor = colors.accent,
                            onClick = {
                                scope.launch {
                                    cameraStore.unhideCamera(camId)
                                    hiddenRefreshTick++
                                }
                            },
                        )
                    }
                }
                if (hiddenIds.size > 1) {
                    SettingsRowDivider()
                    Box(modifier = Modifier.padding(12.dp)) {
                        QuietButton(
                            text = if (isUz) "Hammasini qaytarish" else "Вернуть все камеры",
                            textColor = colors.accent,
                            onClick = {
                                scope.launch {
                                    for (id in hiddenIds) cameraStore.unhideCamera(id)
                                    hiddenRefreshTick++
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        // Лицензии открытого ПО (из assets/Licenses/*.txt)
        SettingsGroupCard(title = if (isUz) "OCHIQ KODLI LITSENZIYALAR" else "ЛИЦЕНЗИИ ОТКРЫТОГО ПО") {
            licenseFiles.forEachIndexed { idx, fileName ->
                if (idx > 0) SettingsRowDivider()
                SettingsRow(
                    title = licenseDisplayTitle(fileName),
                    subtitle = fileName,
                    onClick = { activeLicenseFile = fileName },
                )
            }
        }

        SettingsGroupCard {
            SettingsRow(
                title = if (isUz) "Loyiha sahifasi" else "Страница проекта",
                subtitle = AppConfig.PUBLIC_WEB_URL,
                onClick = { openExternalUrl(context, AppConfig.PUBLIC_WEB_URL) },
            )
        }
    }
}

private fun licenseDisplayTitle(fileName: String): String = when (fileName) {
    "license-maplibre-native.txt" -> "MapLibre Native"
    "license-maplibre-native-ios.txt" -> "MapLibre Native (Third-Party)"
    "license-noto-sans.txt" -> "Noto Sans (SIL OFL)"
    "license-osm-bright.txt" -> "OSM Bright & OpenStreetMap"
    else -> fileName.removePrefix("license-").removeSuffix(".txt")
}

private fun openExternalUrl(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}
