package uz.radarmap.feature.settings

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.AppSettingsState
import uz.radarmap.data.BackgroundAlertMode
import uz.radarmap.data.CameraStore
import uz.radarmap.data.CrashReporter
import uz.radarmap.data.Storage
import uz.radarmap.data.TripStore
import uz.radarmap.designsystem.EmptyState
import uz.radarmap.designsystem.FormNote
import uz.radarmap.designsystem.IconBadge
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.PillButton
import uz.radarmap.designsystem.PrimaryButton
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSpace
import uz.radarmap.designsystem.RadarTheme
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RowDivider
import uz.radarmap.designsystem.RowGroup
import uz.radarmap.designsystem.RowItem
import uz.radarmap.designsystem.RowMetrics
import uz.radarmap.designsystem.SecondaryButton
import uz.radarmap.designsystem.SettingsRow
import uz.radarmap.designsystem.SettingsToggleRow
import uz.radarmap.designsystem.SheetHeader
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.FineSchedule
import uz.radarmap.location.GeofenceManager
import uz.radarmap.location.MotionActivityService
import uz.radarmap.location.NotificationController
import uz.radarmap.network.RemoteSyncService
import uz.radarmap.network.TelemetryAndShareService
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private const val ASSETS_LICENSES_DIR = "Licenses"
private const val MIN_FEEDBACK_LENGTH = 2

private const val URL_OPEN_MAP_TILES = "https://openmaptiles.org/"
private const val URL_OSM_COPYRIGHT = "https://www.openstreetmap.org/copyright"
private const val URL_OPEN_DATA_UZ = "https://data.egov.uz"
private const val URL_OPEN_METEO = "https://open-meteo.com/"
private const val URL_WIKIPEDIA_METRO = "https://ru.wikipedia.org/wiki/%D0%A1%D0%BF%D0%B8%D1%81%D0%BE%D0%BA_%D1%81%D1%82%D0%B0%D0%BD%D1%86%D0%B8%D0%B9_%D0%A2%D0%B0%D1%88%D0%BA%D0%B5%D0%BD%D1%82%D1%81%D0%BA%D0%BE%D0%B3%D0%BE_%D0%BC%D0%B5%D1%82%D1%80%D0%BE%D0%BF%D0%BE%D0%BB%D0%B8%D1%82%D0%B5%D0%BD%D0%B0"
private const val URL_OSM_BRIGHT = "https://github.com/openmaptiles/osm-bright-gl-style"
private const val URL_MAPLIBRE = "https://github.com/maplibre/maplibre-native"
private const val URL_NOTO_FONTS = "https://github.com/openmaptiles/fonts"
private const val URL_ODBL = "https://opendatacommons.org/licenses/odbl/1-0/"
private const val URL_CC_BY_4 = "https://creativecommons.org/licenses/by/4.0/"
private const val URL_CC_BY_SA_4 = "https://creativecommons.org/licenses/by-sa/4.0/"

// ============================================================================
// 10. История поездок (без «Как это работает», одна сноска на страницу)
// ============================================================================

@Composable
internal fun TripHistorySettingsPage(
    isUz: Boolean,
    appState: AppSettingsState,
    settings: AppSettings,
    tripStore: TripStore,
    cameraStore: CameraStore,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val trips by tripStore.history.collectAsStateWithLifecycle()
    val days by tripStore.days.collectAsStateWithLifecycle()
    val isLoaded by tripStore.isLoaded.collectAsStateWithLifecycle()

    var report by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var erased by remember { mutableStateOf(false) }
    var eraseConfirmStep by remember { mutableIntStateOf(0) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        report = null
        failure = null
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
            if (ok) {
                report = if (isUz) "Nusxa saqlandi" else "Копия сохранена"
            } else {
                failure = if (isUz) "Faylga yozib boʻlmadi" else "Не удалось сохранить копию"
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        report = null
        failure = null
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
            if (result != null) {
                erased = false
                report = if (result.addedTrips > 0 || result.addedDays > 0) {
                    if (isUz) "Qoʻshildi: ${result.addedTrips} safar, ${result.addedDays} kun"
                    else "Добавлено поездок: ${result.addedTrips}, дней: ${result.addedDays}"
                } else {
                    if (isUz) "Nusxadagi barcha maʼlumotlar allaqachon telefonda bor"
                    else "Всё из копии уже есть на телефоне"
                }
            } else {
                failure = if (isUz) "Bu RadarMap nusxasi emas yoki fayl oʻqilmadi"
                else "Это не копия RadarMap или файл не читается"
            }
        }
    }

    SettingsSubPageScaffold(
        title = if (isUz) "Safarlar tarixi" else "История поездок",
        onBack = onBack,
        onClose = onClose,
    ) {
        SettingsSection(
            header = if (isUz) "Nusxa va koʻchirish" else "Копия и перенос",
            footer = if (isUz) {
                "Safarlar avtomatik ravishda Android shifrlangan nusxasida va Yuklamalar/RadarMap papkasida saqlanadi. Ilova oʻchirilsa ham fayldan bir bosishda tiklash mumkin."
            } else {
                "Поездки автоматически сохраняются в зашифрованную системную копию Android и в Загрузки/RadarMap. Даже после удаления приложения их можно вернуть из файла в одно нажатие."
            },
        ) {
            SettingsToggleRow(
                title = if (isUz) "Qurilmada avtonusxa" else "Автокопия поездок на устройстве",
                subtitle = if (isUz) {
                    "har safardan keyin Yuklamalar/RadarMap faylini yangilaydi"
                } else {
                    "обновляет файл в Загрузки/RadarMap после каждой поездки"
                },
                checked = appState.autoLocalBackupEnabled,
                onCheckedChange = { v -> scope.launch { settings.setAutoLocalBackupEnabled(v) } },
            )
            RowDivider(insetStart = RadarSpace.edge)
            SettingsActionRow(
                title = if (isUz) "Nusxani faylga saqlash" else "Сохранить копию в файл",
                enabled = isLoaded,
                onClick = {
                    val stamp = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
                    exportLauncher.launch("RadarMap-$stamp.json")
                },
            )
            RowDivider(insetStart = RadarSpace.edge)
            SettingsActionRow(
                title = if (isUz) "Fayldan tiklash" else "Восстановить из файла",
                subtitle = if (isUz) "yetishmayotganlarini qoʻshadi, hech narsani oʻchirmaydi"
                else "добавит недостающие, ничего не сотрёт",
                enabled = isLoaded,
                onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
            )
            val rep = report
            if (rep != null) {
                RowDivider(insetStart = RadarSpace.edge)
                FormNote(
                    text = rep,
                    icon = "checkCircle",
                    iconTint = colors.success,
                    modifier = Modifier.padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
                )
            }
            val fail = failure
            if (fail != null) {
                RowDivider(insetStart = RadarSpace.edge)
                FormNote(
                    text = fail,
                    icon = "warningTriangle",
                    iconTint = colors.warning,
                    modifier = Modifier.padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
                )
            }
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            RowGroup {
                SettingsDangerRow(
                    title = if (isUz) "Butun tarixni oʻchirish" else "Удалить всю историю",
                    enabled = isLoaded,
                    onClick = { eraseConfirmStep = 1 },
                )
            }
            if (erased) {
                FormNote(
                    text = if (isUz) "Tarix oʻchirildi" else "История удалена",
                    icon = "checkCircle",
                    iconTint = colors.success,
                    modifier = Modifier.padding(start = RadarSpace.tight, top = RadarSpace.gap),
                )
            }
        }
    }

    if (eraseConfirmStep == 1) {
        val tripsRu = ruPlural(trips.size, "поездка", "поездки", "поездок")
        val daysRu = ruPlural(days.size, "день", "дня", "дней")
        SettingsConfirmDialog(
            title = if (isUz) "Butun tarix oʻchirilsinmi?" else "Удалить всю историю?",
            message = if (isUz) {
                "Hozir ${trips.size} ta safar va ${days.size} kun saqlangan. Avval nusxani faylga saqlashni tavsiya qilamiz."
            } else {
                "Сейчас сохранено $tripsRu и $daysRu. Советуем сначала сохранить копию в файл."
            },
            confirmLabel = if (isUz) "Davom etish" else "Продолжить",
            cancelLabel = if (isUz) "Bekor qilish" else "Отмена",
            destructive = true,
            onConfirm = { eraseConfirmStep = 2 },
            onDismiss = { eraseConfirmStep = 0 },
        )
    } else if (eraseConfirmStep == 2) {
        SettingsConfirmDialog(
            title = if (isUz) "Oʻchirishni tasdiqlang" else "Подтвердите удаление",
            message = if (isUz) "Bu amalni bekor qilib boʻlmaydi. Barcha safarlar va kunlik yakunlar butunlay oʻchiriladi."
            else "Это действие необратимо. Все поездки, дневные итоги и счётчики удалятся навсегда.",
            confirmLabel = if (isUz) "Butunlay oʻchirish" else "Удалить навсегда",
            cancelLabel = if (isUz) "Bekor qilish" else "Отмена",
            destructive = true,
            onConfirm = {
                eraseConfirmStep = 0
                scope.launch {
                    tripStore.eraseAll()
                    report = null
                    failure = null
                    erased = true
                }
            },
            onDismiss = { eraseConfirmStep = 0 },
        )
    }
}

// ============================================================================
// 11. Конфиденциальность (без «Как это работает», одна сноска)
// ============================================================================

@Composable
internal fun PrivacySettingsPage(
    isUz: Boolean,
    appState: AppSettingsState,
    settings: AppSettings,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    SettingsSubPageScaffold(
        title = if (isUz) "Maxfiylik" else "Конфиденциальность",
        onBack = onBack,
        onClose = onClose,
    ) {
        SettingsSection(
            footer = if (isUz) "Bu sozlamalar kameralar haqidagi ogohlantirishlarga taʼsir qilmaydi."
            else "На оповещения о камерах эти настройки не влияют.",
        ) {
            SettingsToggleRow(
                title = if (isUz) "Statistika yuborish" else "Отправлять статистику",
                subtitle = if (isUz) "shaxssiz, kuniga bir marta: hisoblagichlar, telefon modeli va versiya — koordinata va marshrutlarsiz"
                else "обезличенно, раз в сутки: счётчики, модель телефона и версия — без координат и маршрутов",
                checked = appState.anonymousUsageStatsEnabled,
                onCheckedChange = { v -> scope.launch { settings.setUsageStatsEnabled(v) } },
            )
            RowDivider(insetStart = RadarSpace.edge)
            SettingsToggleRow(
                title = if (isUz) "Tirbandliklarga yordam berish" else "Помогать с пробками",
                subtitle = if (isUz) "safarda — koordinata va tezlikli yoʻl boʻlaklari, boshi, oxiri va uysiz"
                else "в поездке — куски пути с координатами и скоростью, без начала, конца и дома",
                checked = appState.trafficProbesEnabled,
                onCheckedChange = { v -> scope.launch { settings.setTrafficProbesEnabled(v) } },
            )
            RowDivider(insetStart = RadarSpace.edge)
            SettingsToggleRow(
                title = if (isUz) "Manzilni koʻrsatmaslik" else "Не называть цель",
                subtitle = if (isUz) "qulflangan ekranda «Uyga» oʻrniga «Yoʻl»"
                else "на экране блокировки «Дорога» вместо «Домой»",
                checked = appState.lockScreenPrivate,
                onCheckedChange = { v -> scope.launch { settings.setLockScreenPrivate(v) } },
            )
            RowDivider(insetStart = RadarSpace.edge)
            SettingsExternalRow(
                title = if (isUz) "Maxfiylik siyosati" else "Политика конфиденциальности",
                onClick = { openExternalUrl(context, AppConfig.PRIVACY_POLICY_URL) },
            )
        }
    }
}

// ============================================================================
// 12. Язык · Til
// ============================================================================

@Composable
internal fun LanguageSettingsPage(
    isUz: Boolean,
    appState: AppSettingsState,
    settings: AppSettings,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val options = listOf(
        AppLanguage.SYSTEM to languageLabel(AppLanguage.SYSTEM, isUz),
        AppLanguage.RU to "Русский",
        AppLanguage.UZ to "Oʻzbekcha",
    )

    SettingsSubPageScaffold(
        title = "Язык · Til",
        onBack = onBack,
        onClose = onClose,
    ) {
        SettingsSection(
            footer = if (isUz) "Interfeys va ovoz tili darhol oʻzgaradi."
            else "Язык интерфейса и голоса изменится сразу.",
        ) {
            options.forEachIndexed { idx, (lang, title) ->
                if (idx > 0) RowDivider(insetStart = RadarSpace.edge)
                SettingsChoiceRow(
                    title = title,
                    selected = appState.language == lang,
                    onClick = {
                        scope.launch { settings.setLanguage(lang) }
                        val locales = when (lang) {
                            AppLanguage.SYSTEM -> LocaleListCompat.getEmptyLocaleList()
                            AppLanguage.RU -> LocaleListCompat.forLanguageTags("ru")
                            AppLanguage.UZ -> LocaleListCompat.forLanguageTags("uz")
                        }
                        AppCompatDelegate.setApplicationLocales(locales)
                    },
                )
            }
        }
    }
}

// ============================================================================
// 13. Уведомления (1:1 с s34-1210: без дубля тумблера «Погода утром»!)
// ============================================================================

@Composable
internal fun NotificationsSettingsPage(
    isUz: Boolean,
    appState: AppSettingsState,
    storage: Storage,
    resumeTick: Int,
    onNavigateTo: (SettingsDestination) -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val enabled = remember(resumeTick) { readPermissionSnapshot(context).notifications }

    var weeklyDigest by remember { mutableStateOf(true) }
    var maintenanceReminders by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        weeklyDigest = storage.getOrDefault(SettingsStorageKeys.NOTIF_WEEKLY_DIGEST, true)
        maintenanceReminders = storage.getOrDefault(SettingsStorageKeys.NOTIF_MAINTENANCE, true)
    }

    val backgroundTitle = when (appState.backgroundAlertMode) {
        BackgroundAlertMode.ALL -> if (isUz) "Barcha kameralar" else "Все камеры"
        BackgroundAlertMode.RADARS_ONLY -> if (isUz) "Radarlar va uchoyoqlar" else "Радары и треноги"
        BackgroundAlertMode.OFF -> if (isUz) "Oʻchiq" else "Выкл."
    }
    fun onOff(flag: Boolean): String = if (flag) (if (isUz) "Yoqiq" else "Вкл.") else (if (isUz) "Oʻchiq" else "Выкл.")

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
            if (isUz) "Fonda va aqlli soatlarda (Wear OS) tezkor signal"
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
            if (isUz) "Safar xulosasi, TX muddatlari va jarima chegirmasi"
            else "Итоги поездки, напоминания о ТО и сроках оплаты штрафов",
        ),
    )

    SettingsSubPageScaffold(
        title = if (isUz) "Bildirishnomalar" else "Уведомления",
        onBack = onBack,
        onClose = onClose,
    ) {
        // Статус в Android
        SettingsSection {
            RowItem(
                icon = if (enabled) "bellBadge" else "bellSlash",
                iconTint = if (enabled) colors.textSecondary else colors.warning,
                iconTone = if (enabled) IconTone.NEUTRAL else RadarTheme.attentionTone,
                title = if (isUz) "Android bildirishnomalari" else "Уведомления Android",
                titleRegular = true,
                trailingValue = if (enabled) {
                    if (isUz) "Yoqilgan" else "Включены"
                } else {
                    if (isUz) "Oʻchirilgan" else "Выключены"
                },
                trailingValueColor = if (enabled) colors.textSecondary else colors.warning,
                showChevron = false,
            )
            if (!enabled) {
                RowDivider(insetStart = RadarSpace.edge)
                SettingsActionRow(
                    title = if (isUz) "Android sozlamalarini ochish" else "Открыть настройки Android",
                    onClick = { openAppNotificationSettings(context) },
                )
            }
        }

        // Тумблер живёт у своей функции; здесь — только «Итоги недели» и переходы к разделам (без дубля «Погода утром»!)
        SettingsSection {
            RowItem(
                title = if (isUz) "Safarsiz kameralar haqida" else "О камерах без поездки",
                titleRegular = true,
                trailingValue = backgroundTitle,
                showChevron = true,
                onClick = if (enabled) ({ onNavigateTo(SettingsDestination.Page(SettingsPage.CAMERAS_AND_SOUND)) }) else null,
                modifier = Modifier.alpha(if (enabled) 1f else 0.45f),
            )
            RowDivider(insetStart = RadarSpace.edge)
            SettingsToggleRow(
                title = if (isUz) "Hafta yakunlari" else "Итоги недели",
                subtitle = if (isUz) "yakshanba kunlari" else "по воскресеньям",
                checked = weeklyDigest,
                enabled = enabled,
                onCheckedChange = { v ->
                    weeklyDigest = v
                    scope.launch { storage.set(SettingsStorageKeys.NOTIF_WEEKLY_DIGEST, v) }
                },
            )
            RowDivider(insetStart = RadarSpace.edge)
            RowItem(
                title = if (isUz) "Ertalabki ob-havo" else "Погода утром",
                titleRegular = true,
                trailingValue = onOff(appState.weatherTodayEnabled && appState.weatherMorningAlertEnabled),
                showChevron = true,
                onClick = if (enabled) ({ onNavigateTo(SettingsDestination.Page(SettingsPage.ROUTE)) }) else null,
                modifier = Modifier.alpha(if (enabled) 1f else 0.45f),
            )
            RowDivider(insetStart = RadarSpace.edge)
            RowItem(
                title = if (isUz) "Mashina texnik xizmati" else "Обслуживание машины",
                titleRegular = true,
                trailingValue = onOff(maintenanceReminders),
                showChevron = true,
                onClick = if (enabled) ({ onNavigateTo(SettingsDestination.Maintenance) }) else null,
                modifier = Modifier.alpha(if (enabled) 1f else 0.45f),
            )
        }

        // Системные каналы Android
        SettingsSection(header = if (isUz) "Android kanallari" else "Каналы Android") {
            channels.forEachIndexed { idx, (channelId, title, desc) ->
                if (idx > 0) RowDivider(insetStart = RadarSpace.edge)
                RowItem(
                    title = title,
                    subtitle = desc,
                    titleRegular = true,
                    showChevron = true,
                    onClick = { openChannelNotificationSettings(context, channelId) },
                )
            }
        }
    }
}

internal fun openAppNotificationSettings(context: Context) {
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
// 14. Разрешения (выданное — NEUTRAL, проблема — RadarTheme.attentionTone AMBER)
// ============================================================================

@Composable
internal fun PermissionsSettingsPage(
    isUz: Boolean,
    resumeTick: Int,
    onRefreshPermissions: () -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val snap = remember(resumeTick) { readPermissionSnapshot(context) }
    val gmsSupported = remember(context) {
        GeofenceManager(context).isSupported && MotionActivityService(context).isSupported
    }

    var attemptedPermissions by remember { mutableStateOf(emptySet<String>()) }
    var pendingPermission by remember { mutableStateOf<String?>(null) }
    var pendingHadRationale by remember { mutableStateOf(false) }
    var pendingStartElapsedMs by remember { mutableLongStateOf(0L) }
    var pendingFallback by remember { mutableStateOf<(() -> Unit)?>(null) }

    LaunchedEffect(snap) {
        val granted = buildSet {
            if (snap.fineLocation) add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (snap.backgroundLocation && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
            if (snap.notifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (snap.activityRecognition && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(Manifest.permission.ACTIVITY_RECOGNITION)
            }
            if (snap.bluetoothConnect && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }
        if (granted.isNotEmpty()) {
            attemptedPermissions = attemptedPermissions - granted
        }
    }

    fun handleRuntimePermissionResult(granted: Boolean) {
        val perm = pendingPermission
        val hadRationale = pendingHadRationale
        val elapsedMs = SystemClock.elapsedRealtime() - pendingStartElapsedMs
        val fallback = pendingFallback
        pendingPermission = null
        pendingFallback = null
        onRefreshPermissions()

        if (!granted && perm != null) {
            val hasRationaleAfter = activity != null &&
                ActivityCompat.shouldShowRequestPermissionRationale(activity, perm)
            // Если Android молча отклонил запрос без показа диалога (постоянный отказ ранее),
            // сразу открываем экран системных настроек, чтобы не было тупика.
            if (!hadRationale && !hasRationaleAfter && elapsedMs < 350L) {
                (fallback ?: { SettingsOemBatteryHelper.openAppDetailsSettings(context) }).invoke()
            }
        }
    }

    val fineLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val granted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true
        handleRuntimePermissionResult(granted)
    }

    val singlePermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        handleRuntimePermissionResult(granted)
    }

    fun requestRuntimePermission(
        permission: String,
        fallbackToSettings: () -> Unit = { SettingsOemBatteryHelper.openAppDetailsSettings(context) },
        launch: () -> Unit,
    ) {
        val alreadyAttempted = permission in attemptedPermissions
        val showRationale = activity != null &&
            ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
        if (alreadyAttempted) {
            fallbackToSettings()
            return
        }
        attemptedPermissions = attemptedPermissions + permission
        pendingPermission = permission
        pendingHadRationale = showRationale
        pendingStartElapsedMs = SystemClock.elapsedRealtime()
        pendingFallback = fallbackToSettings
        launch()
    }

    fun requestLocationPermission() {
        when {
            !snap.fineLocation -> requestRuntimePermission(
                permission = Manifest.permission.ACCESS_FINE_LOCATION,
                launch = {
                    fineLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                        ),
                    )
                },
            )
            !snap.backgroundLocation -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    requestRuntimePermission(
                        permission = Manifest.permission.ACCESS_BACKGROUND_LOCATION,
                        launch = { singlePermLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) },
                    )
                } else {
                    SettingsOemBatteryHelper.openAppDetailsSettings(context)
                }
            }
            else -> SettingsOemBatteryHelper.openAppDetailsSettings(context)
        }
    }

    fun requestActivityPermission() {
        if (!snap.activityRecognition && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            requestRuntimePermission(
                permission = Manifest.permission.ACTIVITY_RECOGNITION,
                launch = { singlePermLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION) },
            )
        } else {
            SettingsOemBatteryHelper.openAppDetailsSettings(context)
        }
    }

    fun requestBluetoothPermission() {
        if (!snap.bluetoothConnect && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            requestRuntimePermission(
                permission = Manifest.permission.BLUETOOTH_CONNECT,
                launch = { singlePermLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT) },
            )
        } else {
            SettingsOemBatteryHelper.openAppDetailsSettings(context)
        }
    }

    val locationOk = snap.fineLocation && snap.backgroundLocation
    val locationValue = when {
        locationOk -> if (isUz) "Har doim" else "Всегда"
        snap.fineLocation -> if (isUz) "Ilova ochiqligida" else "При использовании"
        else -> if (isUz) "Oʻchirilgan" else "Выключено"
    }
    val locationCaption = when {
        locationOk -> null
        snap.fineLocation -> if (isUz) "«Har doim»siz avtostart ishlamaydi" else "без «Всегда» нет автостарта"
        else -> if (isUz) "geolokatsiyasiz kameralar ishlamaydi" else "без геолокации камеры не работают"
    }

    val allOk = snap.allOk

    fun fixNextMissing() {
        when {
            !snap.fineLocation || !snap.backgroundLocation -> requestLocationPermission()
            !snap.notifications -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    requestRuntimePermission(
                        permission = Manifest.permission.POST_NOTIFICATIONS,
                        fallbackToSettings = { openAppNotificationSettings(context) },
                        launch = { singlePermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                    )
                } else {
                    openAppNotificationSettings(context)
                }
            }
            !snap.batteryExempt -> {
                SettingsOemBatteryHelper.openBatterySettings(context)
                onRefreshPermissions()
            }
            !snap.activityRecognition && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                requestActivityPermission()
            }
            !snap.bluetoothConnect && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                requestBluetoothPermission()
            }
            else -> SettingsOemBatteryHelper.openAppDetailsSettings(context)
        }
    }

    val gmsFooter = if (!gmsSupported) {
        if (isUz) {
            "Bu qurilmada Google Play Services yoʻq: GPS va kamera ogohlantirishlari bevosita ishlaydi, harakat boʻyicha avtostart va fon geozonalari esa Google Play Services talab qiladi."
        } else {
            "На этом устройстве нет Google Play Services: GPS и предупреждения о камерах работают напрямую, а автостарт по движению и фоновые геозоны требуют Google Play Services."
        }
    } else {
        null
    }

    SettingsSubPageScaffold(
        title = if (isUz) "Ruxsatlar" else "Разрешения",
        onBack = onBack,
        onClose = onClose,
    ) {
        SettingsSection(footer = gmsFooter) {
            PermissionStatusRow(
                icon = "locationFill",
                title = if (isUz) "Geolokatsiya" else "Геолокация",
                value = locationValue,
                ok = locationOk,
                caption = locationCaption,
                onClick = { requestLocationPermission() },
            )
            RowDivider(insetStart = RowMetrics.dividerLeading)
            PermissionStatusRow(
                icon = "bellBadge",
                title = if (isUz) "Bildirishnomalar" else "Уведомления",
                value = if (snap.notifications) {
                    if (isUz) "Yoqilgan" else "Включены"
                } else {
                    if (isUz) "Oʻchirilgan" else "Выключены"
                },
                ok = snap.notifications,
                caption = if (snap.notifications) null else {
                    if (isUz) "ularsiz safardan tashqarida kameralar bildirishnomasi yoʻq"
                    else "без них нет уведомлений о камерах вне поездки"
                },
                onClick = { openAppNotificationSettings(context) },
            )
            if (snap.activityRecognitionApplicable) {
                RowDivider(insetStart = RowMetrics.dividerLeading)
                PermissionStatusRow(
                    icon = "car",
                    title = if (isUz) "Harakatni aniqlash" else "Движение",
                    value = if (snap.activityRecognition) {
                        if (isUz) "Yoqilgan" else "Включено"
                    } else {
                        if (isUz) "Oʻchirilgan" else "Выключено"
                    },
                    ok = snap.activityRecognition,
                    caption = if (isUz) "avtostart uchun (ixtiyoriy)" else "для автостарта поездки (необязательно)",
                    onClick = { requestActivityPermission() },
                )
            }
            if (snap.bluetoothConnectApplicable) {
                RowDivider(insetStart = RowMetrics.dividerLeading)
                PermissionStatusRow(
                    icon = "steeringWheel",
                    title = "Bluetooth",
                    value = if (snap.bluetoothConnect) {
                        if (isUz) "Yoqilgan" else "Включён"
                    } else {
                        if (isUz) "Oʻchirilgan" else "Выключен"
                    },
                    ok = snap.bluetoothConnect,
                    caption = if (snap.bluetoothConnect) null else {
                        if (isUz) "mashina magnitolasi orqali avtostart uchun (ixtiyoriy)"
                        else "для автостарта по магнитоле авто (необязательно)"
                    },
                    onClick = { requestBluetoothPermission() },
                )
            }
            RowDivider(insetStart = RowMetrics.dividerLeading)
            PermissionStatusRow(
                icon = "shieldCheck",
                title = if (isUz) "Batareya (fon rejimi)" else "Работа в фоне (батарея)",
                value = if (snap.batteryExempt) {
                    if (isUz) "Cheklovsiz" else "Без ограничений"
                } else {
                    if (isUz) "Cheklangan" else "Ограничено"
                },
                ok = snap.batteryExempt,
                caption = if (snap.batteryExempt) null else SettingsOemBatteryHelper.hint(isUz),
                onClick = {
                    SettingsOemBatteryHelper.openBatterySettings(context)
                    onRefreshPermissions()
                },
            )
        }

        if (!allOk) {
            SecondaryButton(
                text = if (isUz) "Sozlamalarni ochish" else "Открыть настройки",
                onClick = { fixNextMissing() },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (!snap.batteryExempt) {
            SettingsSection(header = if (isUz) "Telefon ishlab chiqaruvchisi" else "Настройка батареи OEM") {
                RowItem(
                    icon = "settings",
                    iconTint = colors.textSecondary,
                    iconTone = IconTone.NEUTRAL,
                    title = SettingsOemBatteryHelper.vendorTitle(),
                    subtitle = SettingsOemBatteryHelper.hint(isUz),
                    titleRegular = true,
                    showChevron = true,
                    onClick = { SettingsOemBatteryHelper.openVendorAutostartOrBattery(context) },
                )
            }
        }
    }
}

@Composable
private fun PermissionStatusRow(
    icon: String,
    title: String,
    value: String,
    ok: Boolean,
    caption: String?,
    onClick: () -> Unit,
) {
    val colors = LocalRadarColors.current
    RowItem(
        icon = icon,
        iconTint = if (ok) colors.textSecondary else colors.warning,
        iconTone = if (ok) IconTone.NEUTRAL else RadarTheme.attentionTone,
        title = title,
        subtitle = caption,
        titleRegular = true,
        trailingValue = value,
        trailingValueColor = if (ok) colors.textSecondary else colors.warning,
        showChevron = true,
        onClick = onClick,
    )
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

// ============================================================================
// 15. Помощь (1:1 с s34-1210/SettingsHelpPage.swift:
//     вопросы по темам, НОЛЬ плиток значков — только простой знак «?»)
// ============================================================================

private data class HelpFaqEntry(
    val questionRu: String,
    val questionUz: String,
    val answersRu: List<String>,
    val answersUz: List<String>,
    val linkRu: String? = null,
    val linkUz: String? = null,
    val destination: SettingsDestination? = null,
)

private data class HelpFaqGroup(
    val titleRu: String,
    val titleUz: String,
    val items: List<HelpFaqEntry>,
)

@Composable
internal fun HelpSettingsPage(
    isUz: Boolean,
    onNavigateTo: (SettingsDestination) -> Unit,
    onOpenFeedback: () -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val lang = if (isUz) "uz" else "ru"
    val brvText = RadarFormatting.money(FineSchedule.BRV, lang)

    val groups = remember(brvText) {
        listOf(
            HelpFaqGroup(
                titleRu = "Голос и камеры",
                titleUz = "Ovoz va kameralar",
                items = listOf(
                    HelpFaqEntry(
                        questionRu = "Почему не сказало о камере?",
                        questionUz = "Nega kamera haqida aytmadi?",
                        answersRu = listOf(
                            "Проверьте звук — кнопка с динамиком на карте. Чаще всего молчит скрытая камера.",
                            "Знакомые камеры без превышений молчат намеренно (Настройки → Приложение учится).",
                        ),
                        answersUz = listOf(
                            "Ovozni tekshiring — xaritadagi dinamik tugmasi. Koʻpincha yashirilgan kamera jim qoladi.",
                            "Tezlik oshirmay oʻtgan tanish kameralar ataylab ovozsiz qoladi (Sozlamalar → Ilova oʻrganadi).",
                        ),
                        linkRu = "Открыть «Скрытые камеры»",
                        linkUz = "«Yashirin kameralar»ni ochish",
                        destination = SettingsDestination.HiddenCameras,
                    ),
                    HelpFaqEntry(
                        questionRu = "Что значат «Обо всех», «При превышении» и «Без голоса»?",
                        questionUz = "«Hammasi haqida», «Oshirganda» va «Ovozsiz» nimani anglatadi?",
                        answersRu = listOf(
                            "«Обо всех» — голос о каждой камере. «При превышении» — молчит в лимите и говорит при превышении и о внезапных точках: тренога, передвижной радар, ДТП. «Без голоса» — панель и вибрация.",
                            "«Длина фраз: Авто» сама различает город и трассу: в городе коротко, на трассе подробно. «Коротко» и «Подробно» закрепляют одну длину.",
                        ),
                        answersUz = listOf(
                            "«Hammasi haqida» — har bir kamera haqida ovoz. «Oshirganda» — chegarada jim, tezlik oshirganda hamda kutilmagan nuqtalar (uchoyoq, koʻchma radar, YTH) haqida aytadi. «Ovozsiz» — panel va tebranish.",
                            "«Ibora uzunligi: Avto» shahar va trassani oʻzi farqlaydi: shaharda qisqa, trassada batafsil. «Qisqa» va «Batafsil» bitta uzunlikni mahkamlaydi.",
                        ),
                        linkRu = "Открыть «Камеры и звук»",
                        linkUz = "«Kameralar va ovoz»ni ochish",
                        destination = SettingsDestination.Page(SettingsPage.CAMERAS_AND_SOUND),
                    ),
                    HelpFaqEntry(
                        questionRu = "Как выключить голос?",
                        questionUz = "Ovozni qanday oʻchirish mumkin?",
                        answersRu = listOf(
                            "«Без голоса» в «Камеры и звук» — ни слова: камеру показывает панель, отмечает вибрация.",
                            "Кнопка с динамиком на карте выключает звук до конца поездки.",
                        ),
                        answersUz = listOf(
                            "«Kameralar va ovoz»dagi «Ovozsiz» — bir soʻz ham aytmaydi: kamerani panel koʻrsatadi, tebranish bildiradi.",
                            "Xaritadagi dinamik tugmasi safar oxirigacha ovozni oʻchiradi.",
                        ),
                        linkRu = "Открыть «Камеры и звук»",
                        linkUz = "«Kameralar va ovoz»ni ochish",
                        destination = SettingsDestination.Page(SettingsPage.CAMERAS_AND_SOUND),
                    ),
                    HelpFaqEntry(
                        questionRu = "Зачем отмечать треноги?",
                        questionUz = "Nima uchun uchoyoq radarlarni belgilash kerak?",
                        answersRu = listOf(
                            "Передвижные радары и треноги меняют место каждый день — отметки водителей предупреждают всех, кто едет следом.",
                            "Ответ «Стоит» или «Уже нет» после проезда держит отметку свежей для всех.",
                        ),
                        answersUz = listOf(
                            "Koʻchma va uchoyoq radarlar har kuni joyini oʻzgartiradi — haydovchilar belgilari ortdan kelayotganlarni ogohlantiradi.",
                            "Oʻtgandan keyin «Turibdi» yoki «Endi yoʻq» javobi belgini barcha uchun dolzarb saqlaydi.",
                        ),
                    ),
                    HelpFaqEntry(
                        questionRu = "Как считаются штрафы по БРВ?",
                        questionUz = "BHM boʻyicha jarimalar qanday hisoblanadi?",
                        answersRu = listOf(
                            "По КоАО РУз ст. 128-3 (1 БРВ = $brvText, нештрафуемый допуск +5 км/ч): +6…20 км/ч = 1 БРВ, +21…40 км/ч = 5 БРВ, свыше +40 км/ч = 9 БРВ.",
                            "При оплате в течение 15 дней действует скидка 50%.",
                        ),
                        answersUz = listOf(
                            "OʻzR MJtK 128-3-moddasi (1 BHM = $brvText, jarimasiz +5 km/s): +6…20 km/s = 1 BHM, +21…40 km/s = 5 BHM, +40 km/s dan yuqori = 9 BHM.",
                            "15 kun ichida toʻlansa 50% chegirma amal qiladi.",
                        ),
                    ),
                ),
            ),
            HelpFaqGroup(
                titleRu = "Поездка и маршрут",
                titleUz = "Safar va marshrut",
                items = listOf(
                    HelpFaqEntry(
                        questionRu = "Как начать поездку без Bluetooth?",
                        questionUz = "Bluetoothʼsiz safarni qanday boshlash mumkin?",
                        answersRu = listOf(
                            "Старт «Авто» начинает поездку сам, как только машина поехала, — Bluetooth не нужен.",
                            "«Умный» без своей магнитолы сначала спросит «вы за рулём?». Всегда можно начать кнопкой на карте.",
                        ),
                        answersUz = listOf(
                            "«Avto» rejimi mashina yura boshlaganda safarni oʻzi boshlaydi — Bluetooth shart emas.",
                            "«Aqlli» rejim magnitolasiz avval «ruldamisiz?» deb soʻraydi. Xaritadagi tugma bilan ham boshlash mumkin.",
                        ),
                        linkRu = "Открыть «Поездка»",
                        linkUz = "«Safar»ni ochish",
                        destination = SettingsDestination.Page(SettingsPage.TRIP_AND_CAR),
                    ),
                    HelpFaqEntry(
                        questionRu = "Работают ли камеры и карты без интернета?",
                        questionUz = "Kameralar va xaritalar internetsiz ishlaydimi?",
                        answersRu = listOf(
                            "База стационарных камер встроена в приложение и предупреждает без связи.",
                            "Чтобы карта и поиск тоже работали офлайн, скачайте свою область в «Офлайн-картах».",
                        ),
                        answersUz = listOf(
                            "Statsionar kameralar bazasi ilovaga oʻrnatilgan va aloqasiz ham ogohlantiradi.",
                            "Xarita va qidiruv ham oflayn ishlashi uchun «Oflayn xaritalar»dan viloyatingizni yuklab oling.",
                        ),
                        linkRu = "Открыть «Офлайн-карты»",
                        linkUz = "«Oflayn xaritalar»ni ochish",
                        destination = SettingsDestination.Page(SettingsPage.OFFLINE_MAPS),
                    ),
                    HelpFaqEntry(
                        questionRu = "Можно ли пользоваться вместе с Яндекс Навигатором?",
                        questionUz = "Yandex Navigator bilan birga ishlatsa boʻladimi?",
                        answersRu = listOf(
                            "Да. Начните поездку в RadarMap (или она начнётся сама), затем откройте Яндекс: голос о камерах прозвучит поверх него.",
                            "Нужен доступ к геопозиции «Всегда» и работа в фоне без ограничений батареи.",
                        ),
                        answersUz = listOf(
                            "Ha. RadarMapʼda safarni boshlang (yoki u oʻzi boshlanadi), soʻng Yandexʼni oching: kameralar ovozi uning ustidan eshitiladi.",
                            "Geolokatsiyaga «Har doim» ruxsati va batareya cheklovisiz fon rejimi kerak.",
                        ),
                    ),
                ),
            ),
            HelpFaqGroup(
                titleRu = "Данные и телефон",
                titleUz = "Maʼlumotlar va telefon",
                items = listOf(
                    HelpFaqEntry(
                        questionRu = "Зачем доступ к геопозиции «Всегда»?",
                        questionUz = "Geolokatsiyaga «Har doim» ruxsati nimaga kerak?",
                        answersRu = listOf(
                            "Без него поездка не начнётся сама, пока приложение свёрнуто, и о камерах оно промолчит.",
                            "Вдали от камер точность GPS снижается автоматически, чтобы беречь батарею.",
                        ),
                        answersUz = listOf(
                            "Usiz ilova yigʻilgan paytda safar oʻzi boshlanmaydi va kameralar haqida ogohlantirmaydi.",
                            "Kameralardan uzoqda batareyani tejash uchun GPS aniqligi avtomatik pasayadi.",
                        ),
                        linkRu = "Открыть «Разрешения»",
                        linkUz = "«Ruxsatlar»ni ochish",
                        destination = SettingsDestination.Page(SettingsPage.PERMISSIONS),
                    ),
                    HelpFaqEntry(
                        questionRu = "Как не терять GPS в фоне на Xiaomi, Samsung и Honor?",
                        questionUz = "Xiaomi, Samsung va Honorʼda fonda GPS uzilmasligi uchun nima qilish kerak?",
                        answersRu = listOf(
                            "Выберите для RadarMap режим батареи «Без ограничений» и разрешите автозапуск.",
                            "Больше всего батареи тратит экран: при доступе «Всегда» его можно погасить — о камерах скажет голос.",
                        ),
                        answersUz = listOf(
                            "RadarMap uchun batareya rejimini «Cheklovlarsiz» qiling va avtoishga tushirishga ruxsat bering.",
                            "Eng koʻp quvvatni ekran sarflaydi: «Har doim» ruxsati bilan ekranni oʻchirib qoʻyish mumkin — ovoz ogohlantiradi.",
                        ),
                        linkRu = "Открыть «Разрешения»",
                        linkUz = "«Ruxsatlar»ni ochish",
                        destination = SettingsDestination.Page(SettingsPage.PERMISSIONS),
                    ),
                    HelpFaqEntry(
                        questionRu = "Как перенести поездки на другой телефон?",
                        questionUz = "Safarlarni boshqa telefonga qanday oʻtkazish mumkin?",
                        answersRu = listOf(
                            "Настройки → История поездок → «Сохранить копию в файл», на новом телефоне (Android или iPhone) — «Восстановить из файла».",
                            "Формат полностью совместим с iOS; на наш сервер история не уходит.",
                        ),
                        answersUz = listOf(
                            "Sozlamalar → Safarlar tarixi → «Nusxani faylga saqlash», yangi telefonda (Android yoki iPhone) — «Fayldan tiklash».",
                            "Format iOS bilan toʻliq mos; tarix serverga yuborilmaydi.",
                        ),
                        linkRu = "Открыть «История поездок»",
                        linkUz = "«Safarlar tarixi»ni ochish",
                        destination = SettingsDestination.Page(SettingsPage.HISTORY_BACKUP),
                    ),
                ),
            ),
        )
    }

    var expandedKey by remember { mutableStateOf<String?>(null) }

    SettingsSubPageScaffold(
        title = if (isUz) "Yordam" else "Помощь",
        onBack = onBack,
        onClose = onClose,
    ) {
        groups.forEachIndexed { gIdx, group ->
            SettingsSection(header = if (isUz) group.titleUz else group.titleRu) {
                group.items.forEachIndexed { idx, item ->
                    if (idx > 0) RowDivider(insetStart = RadarSpace.edge)
                    val key = "${gIdx}_$idx"
                    HelpFaqDisclosureRow(
                        item = item,
                        isUz = isUz,
                        expanded = expandedKey == key,
                        onToggle = { expandedKey = if (expandedKey == key) null else key },
                        onNavigate = { dest -> onNavigateTo(dest) },
                    )
                }
            }
        }

        SettingsSection(
            footer = if (isUz) "Javob topmadingizmi — bizga yozing." else "Не нашли ответа — напишите нам.",
        ) {
            SettingsActionRow(
                title = if (isUz) "Dasturchiga yozish" else "Написать разработчику",
                onClick = onOpenFeedback,
            )
        }
    }
}

/**
 * Вопрос «Помощи» БЕЗ плитки значка: только простой знак `?` и текст (единый язык дизайна, §4.7).
 */
@Composable
private fun HelpFaqDisclosureRow(
    item: HelpFaqEntry,
    isUz: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    onNavigate: (SettingsDestination) -> Unit,
) {
    val colors = LocalRadarColors.current
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 450f),
        label = "faqChevronRotation",
    )
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = RadarRadius.controlSize)
                .clickable(role = Role.Button, onClick = onToggle)
                .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
        ) {
            Text(
                text = "?",
                style = RadarTypography.bodyMedium,
                color = colors.textSecondary,
                maxLines = 1,
            )
            Text(
                text = if (isUz) item.questionUz else item.questionRu,
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f),
            )
            RadarUiIcon(
                name = "chevronDown",
                tint = colors.accent,
                size = 13.dp,
                modifier = Modifier.graphicsLayer { rotationZ = chevronRotation },
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = RadarSpace.edge, end = RadarSpace.edge, bottom = RadarSpace.inset),
                verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
            ) {
                val lines = if (isUz) item.answersUz else item.answersRu
                lines.forEach { line ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = RadarSpace.gap)
                                .size(RadarSpace.tight)
                                .clip(CircleShape)
                                .background(colors.textTertiary),
                        )
                        Text(
                            text = line,
                            style = RadarTypography.body,
                            color = colors.textSecondary,
                        )
                    }
                }
                val target = item.destination
                val linkLabel = if (isUz) item.linkUz else item.linkRu
                if (target != null && !linkLabel.isNullOrBlank()) {
                    HorizontalDivider(thickness = 1.dp, color = colors.stroke)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = RadarRadius.controlSize)
                            .clickable(role = Role.Button) { onNavigate(target) }
                            .padding(vertical = RadarSpace.tight),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = linkLabel,
                            style = RadarTypography.bodyMedium,
                            color = colors.accent,
                            modifier = Modifier.weight(1f),
                        )
                        RadarUiIcon(name = "chevronRight", tint = colors.textTertiary, size = 13.dp)
                    }
                }
            }
        }
    }
}

// ============================================================================
// 16. Написать разработчику (заголовок совпадает с пунктом меню — §4.7!)
// ============================================================================

private enum class FeedbackSendState { IDLE, SENDING, SENT, FAILED }

internal fun buildFeedbackMessageWithCrash(
    userMessage: String,
    attachCrashLog: Boolean,
    crashSummary: String?,
): String {
    val trimmed = userMessage.trim()
    val summary = crashSummary?.trim()?.takeIf { attachCrashLog && it.isNotEmpty() }
    return if (summary != null) "$trimmed\n\n$summary" else trimmed
}

@Composable
internal fun FeedbackFormSheet(
    isUz: Boolean,
    shareService: TelemetryAndShareService,
    onDismiss: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val appVersionShort = remember { resolveAppVersionName(context) }
    val hasCrashLog = remember { CrashReporter.hasLastCrash(context) }

    var message by remember { mutableStateOf("") }
    var contact by remember { mutableStateOf("") }
    var attachCrashLog by remember { mutableStateOf(true) }
    var sendState by remember { mutableStateOf(FeedbackSendState.IDLE) }
    var confirmDiscard by remember { mutableStateOf(false) }

    val hasDraft = sendState == FeedbackSendState.IDLE && message.trim().isNotEmpty()
    val canSend = (sendState == FeedbackSendState.IDLE || sendState == FeedbackSendState.FAILED) &&
        message.trim().length >= MIN_FEEDBACK_LENGTH

    fun tryClose() {
        if (hasDraft) confirmDiscard = true else onDismiss()
    }

    BackHandler { tryClose() }

    val scrollState = rememberScrollState()
    val isScrolled by remember { derivedStateOf { scrollState.value > 0 } }
    val dividerAlpha by animateFloatAsState(
        targetValue = if (isScrolled) 1f else 0f,
        label = "feedbackNavDividerAlpha",
    )
    val fieldShape = RoundedCornerShape(RadarRadius.cornerInner)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        SheetHeader(
            title = if (isUz) "Dasturchiga yozish" else "Написать разработчику",
            onClose = { tryClose() },
            contentPadding = PaddingValues(
                start = RadarSpace.edge,
                end = RadarSpace.gap,
                top = RadarSpace.edge,
                bottom = RadarSpace.gap,
            ),
        )
        HorizontalDivider(
            thickness = 1.dp,
            color = colors.stroke,
            modifier = Modifier.graphicsLayer { alpha = dividerAlpha },
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .imePadding()
                .verticalScroll(scrollState)
                .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.edge),
        ) {
            if (sendState == FeedbackSendState.SENT) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                ) {
                    IconBadge(icon = "checkCircle", tint = colors.success, size = RadarRadius.controlSize, tone = IconTone.NEUTRAL)
                    Text(
                        text = if (isUz) "Rahmat! Biz har bir xabarni oʻqiymiz."
                        else "Спасибо! Мы читаем каждое сообщение.",
                        style = RadarTypography.headline,
                        color = colors.textPrimary,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                Text(
                    text = if (isUz) "Xatolik topdingizmi yoki taklifingiz bormi? Biz har bir xabarni oʻqiymiz."
                    else "Нашли ошибку или есть идея? Мы читаем каждое сообщение.",
                    style = RadarTypography.body,
                    color = colors.textSecondary,
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 148.dp)
                        .clip(fieldShape)
                        .background(colors.surface)
                        .border(1.dp, colors.edgePanel, fieldShape)
                        .padding(RadarSpace.inset),
                ) {
                    if (message.isEmpty()) {
                        Text(
                            text = if (isUz) "Muammo yoki gʻoyani yozing…" else "Опишите проблему или идею…",
                            style = RadarTypography.body,
                            color = colors.textTertiary,
                        )
                    }
                    BasicTextField(
                        value = message,
                        onValueChange = { message = it.take(1800) },
                        textStyle = RadarTypography.body.copy(color = colors.textPrimary),
                        cursorBrush = SolidColor(colors.accent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 120.dp),
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                    Text(
                        text = if (isUz) "Javob uchun aloqa (ixtiyoriy)" else "Контакт для ответа (необязательно)",
                        style = RadarTypography.captionSemibold,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(start = RadarSpace.tight),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .clip(fieldShape)
                            .background(colors.surface)
                            .border(1.dp, colors.edgePanel, fieldShape)
                            .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (contact.isEmpty()) {
                            Text(
                                text = if (isUz) "Telefon yoki Telegram" else "Телефон или Telegram",
                                style = RadarTypography.body,
                                color = colors.textTertiary,
                            )
                        }
                        BasicTextField(
                            value = contact,
                            onValueChange = { contact = it.take(120) },
                            singleLine = true,
                            textStyle = RadarTypography.body.copy(color = colors.textPrimary),
                            cursorBrush = SolidColor(colors.accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                if (hasCrashLog) {
                    RowGroup {
                        SettingsToggleRow(
                            title = if (isUz) "Oxirgi xatolik hisobotini ilova qilish" else "Приложить отчёт о последнем сбое",
                            subtitle = if (isUz) "joylashuv va safarlarsiz — faqat texnik xatolik" else "без координат и поездок — только техническая ошибка",
                            checked = attachCrashLog,
                            enabled = sendState != FeedbackSendState.SENDING,
                            onCheckedChange = { attachCrashLog = it },
                        )
                    }
                }

                PrimaryButton(
                    text = if (isUz) "Yuborish" else "Отправить",
                    enabled = canSend,
                    onClick = {
                        scope.launch {
                            sendState = FeedbackSendState.SENDING
                            val crashSummary = if (hasCrashLog && attachCrashLog) {
                                withContext(Dispatchers.IO) {
                                    CrashReporter.readLastCrashSummary(context)
                                }
                            } else {
                                null
                            }
                            val payloadMessage = buildFeedbackMessageWithCrash(
                                userMessage = message,
                                attachCrashLog = hasCrashLog && attachCrashLog,
                                crashSummary = crashSummary,
                            )
                            val ok = shareService.sendFeedback(
                                message = payloadMessage,
                                contact = contact.trim().ifEmpty { null },
                                appVersion = appVersionShort,
                            )
                            if (ok) {
                                if (hasCrashLog && attachCrashLog) {
                                    withContext(Dispatchers.IO) {
                                        CrashReporter.clearLastCrash(context)
                                    }
                                }
                                sendState = FeedbackSendState.SENT
                                delay(1500)
                                onDismiss()
                            } else {
                                sendState = FeedbackSendState.FAILED
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                when (sendState) {
                    FeedbackSendState.SENDING -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = RadarSpace.gap),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = colors.accent,
                            )
                            Spacer(Modifier.width(RadarSpace.gap))
                            Text(
                                text = if (isUz) "Yuborilmoqda…" else "Отправляем…",
                                style = RadarTypography.body,
                                color = colors.textSecondary,
                            )
                        }
                    }
                    FeedbackSendState.FAILED -> {
                        FormNote(
                            text = if (isUz) "Yuborib boʻlmadi — internetni tekshirib qayta urinib koʻring."
                            else "Не удалось отправить — проверьте интернет и попробуйте ещё раз.",
                            icon = "warningTriangle",
                            iconTint = colors.warning,
                        )
                    }
                    else -> {
                        Text(
                            text = if (isUz) "Xatga $appVersionShort versiyasi biriktiriladi."
                            else "К письму приложим версию $appVersionShort.",
                            style = RadarTypography.caption,
                            color = colors.textTertiary,
                            modifier = Modifier.padding(start = RadarSpace.tight),
                        )
                    }
                }
            }
        }
    }

    if (confirmDiscard) {
        SettingsConfirmDialog(
            title = if (isUz) "Xabarni oʻchirasizmi?" else "Удалить сообщение?",
            message = if (isUz) "Yozilgan matn saqlanmaydi." else "Набранный текст не сохранится.",
            confirmLabel = if (isUz) "Oʻchirish" else "Удалить",
            cancelLabel = if (isUz) "Yozishda davom etish" else "Продолжить писать",
            destructive = true,
            onConfirm = {
                confirmDiscard = false
                onDismiss()
            },
            onDismiss = { confirmDiscard = false },
        )
    }
}

// ============================================================================
// 17. О приложении + База камер + Скрытые камеры + Источники + Лицензии
// ============================================================================

@Composable
internal fun AboutSettingsPage(
    isUz: Boolean,
    cameraStore: CameraStore,
    onOpenDatabase: () -> Unit,
    onOpenDataSources: () -> Unit,
    onOpenLicenses: () -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val dbVersion by cameraStore.dbVersion.collectAsStateWithLifecycle()
    val appVersionFull = remember { resolveAppVersionFull(context) }

    SettingsSubPageScaffold(
        title = if (isUz) "Ilova haqida" else "О приложении",
        onBack = onBack,
        onClose = onClose,
    ) {
        SettingsSection(
            footer = if (isUz) "Bepul, reklamasiz va kuzatuvsiz." else "Бесплатно, без рекламы и без слежки.",
        ) {
            RowItem(
                title = if (isUz) "Versiya" else "Версия",
                icon = "infoCircle",
                iconTint = LocalRadarColors.current.textSecondary,
                iconTone = IconTone.NEUTRAL,
                trailingValue = appVersionFull,
                showChevron = false,
                onClick = null,
            )
            RowDivider(insetStart = RowMetrics.dividerLeading)
            SettingsRow(
                title = if (isUz) "Kameralar bazasi" else "База камер",
                icon = "camera",
                iconTone = IconTone.NEUTRAL,
                trailingValue = "v$dbVersion",
                onClick = onOpenDatabase,
            )
            RowDivider(insetStart = RowMetrics.dividerLeading)
            SettingsExternalRow(
                title = if (isUz) "Loyiha sahifasi" else "Страница проекта",
                icon = "globe",
                iconTone = IconTone.NEUTRAL,
                onClick = { openExternalUrl(context, AppConfig.PUBLIC_WEB_URL) },
            )
            RowDivider(insetStart = RowMetrics.dividerLeading)
            SettingsRow(
                title = if (isUz) "Maʼlumot manbalari" else "Источники данных",
                icon = "doc",
                iconTone = IconTone.NEUTRAL,
                onClick = onOpenDataSources,
            )
            RowDivider(insetStart = RowMetrics.dividerLeading)
            SettingsRow(
                title = if (isUz) "Litsenziyalar" else "Лицензии",
                icon = "checkSeal",
                iconTone = IconTone.NEUTRAL,
                onClick = onOpenLicenses,
            )
        }
    }
}

@Composable
internal fun DatabaseSettingsPage(
    isUz: Boolean,
    storage: Storage,
    cameraStore: CameraStore,
    remoteSyncService: RemoteSyncService,
    onOpenHidden: () -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val scope = rememberCoroutineScope()
    val cameras by cameraStore.cameras.collectAsStateWithLifecycle()
    val dbVersion by cameraStore.dbVersion.collectAsStateWithLifecycle()
    val syncState by remoteSyncService.state.collectAsStateWithLifecycle()
    val lang = if (isUz) "uz" else "ru"

    var lastCheckEpochSec by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(syncState) {
        lastCheckEpochSec = storage.get(Storage.Keys.LAST_SYNC_CHECK)
    }

    val customCount = remember(cameras) { cameras.count { it.id < 0 } }
    val hiddenCount = remember(cameras) { cameraStore.hiddenCameraIds().size }
    val busy = syncState is RemoteSyncService.SyncState.Checking ||
        syncState is RemoteSyncService.SyncState.Downloading

    val checkedFooter = lastCheckEpochSec?.let { ts ->
        val formatted = RadarFormatting.fullDateTime(ts.toDouble(), lang)
        if (isUz) "Tekshirilgan: $formatted." else "Проверено $formatted."
    }

    SettingsSubPageScaffold(
        title = if (isUz) "Kameralar bazasi" else "База камер",
        onBack = onBack,
        onClose = onClose,
    ) {
        SettingsSection(footer = checkedFooter) {
            SettingsInfoRow(
                title = if (isUz) "Baza versiyasi" else "Версия базы",
                value = "v$dbVersion",
            )
            RowDivider(insetStart = RadarSpace.edge)
            SettingsInfoRow(
                title = if (isUz) "Bazadagi kameralar" else "Камер в базе",
                value = RadarFormatting.formatInt(cameras.size.toLong(), lang),
            )
            RowDivider(insetStart = RadarSpace.edge)
            SettingsInfoRow(
                title = if (isUz) "Oʻzingiz qoʻshgan kameralar" else "Своих камер",
                value = customCount.toString(),
            )
            if (hiddenCount > 0) {
                RowDivider(insetStart = RadarSpace.edge)
                RowItem(
                    title = if (isUz) "Yashirin kameralar" else "Скрытые камеры",
                    titleRegular = true,
                    trailingValue = hiddenCount.toString(),
                    showChevron = true,
                    onClick = onOpenHidden,
                )
            }
            RowDivider(insetStart = RadarSpace.edge)
            SettingsActionRow(
                title = if (isUz) "Yangilanishlarni tekshirish" else "Проверить обновления",
                enabled = !busy,
                onClick = {
                    scope.launch {
                        remoteSyncService.checkDatabase(force = true)
                        remoteSyncService.checkOverridesIfDue(force = true)
                    }
                },
                trailingContent = {
                    when (syncState) {
                        RemoteSyncService.SyncState.Checking,
                        RemoteSyncService.SyncState.Downloading,
                        -> CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = colors.accent,
                        )
                        RemoteSyncService.SyncState.UpToDate -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                            ) {
                                RadarUiIcon(name = "checkCircle", tint = colors.success, size = 14.dp)
                                Text(
                                    text = if (isUz) "Dolzarb" else "Актуальна",
                                    style = RadarTypography.caption,
                                    color = colors.success,
                                )
                            }
                        }
                        is RemoteSyncService.SyncState.Updated -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                            ) {
                                RadarUiIcon(name = "download", tint = colors.accent, size = 14.dp)
                                Text(
                                    text = if (isUz) "Yangilandi" else "Обновлено",
                                    style = RadarTypography.caption,
                                    color = colors.accent,
                                )
                            }
                        }
                        else -> Unit
                    }
                },
            )
            val failed = syncState as? RemoteSyncService.SyncState.Failed
            if (failed != null) {
                RowDivider(insetStart = RadarSpace.edge)
                FormNote(
                    text = if (isUz) "Tekshirib boʻlmadi: ${failed.reason}" else "Не удалось проверить: ${failed.reason}",
                    icon = "warningTriangle",
                    iconTint = colors.warning,
                    modifier = Modifier.padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
                )
            }
        }
    }
}

@Composable
internal fun HiddenCamerasPage(
    isUz: Boolean,
    cameraStore: CameraStore,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val scope = rememberCoroutineScope()
    val cameras by cameraStore.cameras.collectAsStateWithLifecycle()
    var refreshTick by remember { mutableIntStateOf(0) }
    var restoredIds by remember { mutableStateOf<List<Int>>(emptyList()) }

    val hiddenIds = remember(cameras, refreshTick) {
        cameraStore.hiddenCameraIds().sorted()
    }

    SettingsSubPageScaffold(
        title = if (isUz) "Yashirin kameralar" else "Скрытые камеры",
        onBack = onBack,
        onClose = onClose,
    ) {
        if (restoredIds.isNotEmpty()) {
            SettingsSection {
                RowItem(
                    icon = "checkCircle",
                    iconTint = colors.success,
                    iconTone = IconTone.NEUTRAL,
                    title = if (isUz) "Qaytarildi: ${restoredIds.size}" else "Вернули: ${restoredIds.size}",
                    titleRegular = true,
                    showChevron = false,
                    trailingContent = {
                        PillButton(
                            text = if (isUz) "Bekor qilish" else "Отменить",
                            onClick = {
                                val toRehide = restoredIds
                                restoredIds = emptyList()
                                scope.launch {
                                    for (id in toRehide) cameraStore.hideCamera(id)
                                    refreshTick++
                                }
                            },
                        )
                    },
                )
            }
        }

        if (hiddenIds.isEmpty() && restoredIds.isEmpty()) {
            EmptyState(
                icon = "eyeSlash",
                iconTone = IconTone.NEUTRAL,
                title = if (isUz) "Yashirin kameralar yoʻq" else "Скрытых камер нет",
                message = if (isUz) "Yashirilgan kameralar ogohlantirmaydi va shu yerda koʻrinadi."
                else "Скрытые камеры не предупреждают и отображаются здесь.",
                inCard = false,
            )
        } else if (hiddenIds.isNotEmpty()) {
            SettingsSection(
                footer = if (isUz) "Yashirilgan kamera ovoz chiqarmaydi." else "Скрытая камера молчит.",
            ) {
                hiddenIds.forEachIndexed { idx, camId ->
                    if (idx > 0) RowDivider(insetStart = RowMetrics.dividerLeading)
                    RowItem(
                        icon = "camera",
                        iconTint = colors.textSecondary,
                        iconTone = IconTone.RED,
                        title = if (isUz) "Kamera #$camId" else "Камера #$camId",
                        titleRegular = true,
                        showChevron = false,
                        trailingContent = {
                            PillButton(
                                text = if (isUz) "Qaytarish" else "Вернуть",
                                onClick = {
                                    scope.launch {
                                        cameraStore.unhideCamera(camId)
                                        refreshTick++
                                    }
                                },
                            )
                        },
                    )
                }
                if (hiddenIds.size > 1) {
                    RowDivider(insetStart = RadarSpace.edge)
                    SettingsActionRow(
                        title = if (isUz) "Barchasini qaytarish" else "Вернуть все",
                        onClick = {
                            val snapshot = hiddenIds.toList()
                            restoredIds = snapshot
                            scope.launch {
                                for (id in snapshot) cameraStore.unhideCamera(id)
                                refreshTick++
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun DataSourcesPage(
    isUz: Boolean,
    onOpenLicenses: () -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current

    SettingsSubPageScaffold(
        title = if (isUz) "Maʼlumot manbalari" else "Источники данных",
        onBack = onBack,
        onClose = onClose,
    ) {
        SettingsSection(header = if (isUz) "Xarita" else "Карта") {
            DataSourceRow(
                title = "© OpenMapTiles",
                detail = if (isUz) "Vektor xarita sxemasi" else "Схема векторной карты",
                license = "CC BY 4.0",
                onClick = { openExternalUrl(context, URL_OPEN_MAP_TILES) },
            )
            RowDivider(insetStart = RadarSpace.edge)
            DataSourceRow(
                title = if (isUz) "© OpenStreetMap ishtirokchilari" else "© участники OpenStreetMap",
                detail = if (isUz) "Yoʻllar, manzillar, muassasalar, tezlik cheklovlari, marshrutlar"
                else "Дороги, адреса, заведения, ограничения скорости, маршруты",
                license = "ODbL 1.0",
                onClick = { openExternalUrl(context, URL_OSM_COPYRIGHT) },
            )
        }

        SettingsSection(header = if (isUz) "Maʼlumotlar va uslub" else "Данные и стиль") {
            DataSourceRow(
                title = if (isUz) "Oʻzbekiston Respublikasi ochiq maʼlumotlar portali"
                else "Портал открытых данных Республики Узбекистан",
                detail = if (isUz) "Kameralar, bankomatlar va mehmonxonalar (data.egov.uz)"
                else "Камеры, банкоматы и гостиницы (data.egov.uz)",
                license = "CC BY-SA 4.0",
                onClick = { openExternalUrl(context, URL_OPEN_DATA_UZ) },
            )
            RowDivider(insetStart = RadarSpace.edge)
            DataSourceRow(
                title = "Weather data by Open-Meteo.com",
                detail = if (isUz) "Dovonlardagi ob-havo" else "Погода на перевалах",
                license = "CC BY 4.0",
                onClick = { openExternalUrl(context, URL_OPEN_METEO) },
            )
            RowDivider(insetStart = RadarSpace.edge)
            DataSourceRow(
                title = if (isUz) "Vikipediya, © maqola mualliflari" else "Википедия, © авторы статей",
                detail = if (isUz) "Qidiruvda Toshkent metro bekatlari va tumanlarining avvalgi nomlari"
                else "Прежние названия станций метро и районов Ташкента в поиске",
                license = "CC BY-SA 4.0",
                onClick = { openExternalUrl(context, URL_WIKIPEDIA_METRO) },
            )
            RowDivider(insetStart = RadarSpace.edge)
            DataSourceRow(
                title = "OSM Bright © MapTiler, OpenMapTiles, Mapbox",
                detail = if (isUz) "Xarita uslubi asosi" else "Основа стиля карты",
                license = "BSD 3-Clause, CC BY 4.0",
                onClick = { openExternalUrl(context, URL_OSM_BRIGHT) },
            )
        }

        SettingsSection(
            footer = if (isUz) "Ilova bepul, reklamasiz va kuzatuvsiz."
            else "Приложение бесплатное, без рекламы и без слежки.",
        ) {
            SettingsRow(
                title = if (isUz) "Litsenziyalar" else "Лицензии",
                icon = "checkSeal",
                iconTone = IconTone.NEUTRAL,
                onClick = onOpenLicenses,
            )
        }
    }
}

@Composable
private fun DataSourceRow(
    title: String,
    detail: String,
    license: String,
    onClick: () -> Unit,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
        ) {
            Text(text = title, style = RadarTypography.body, color = colors.textPrimary)
            Text(text = detail, style = RadarTypography.body, color = colors.textSecondary)
            Text(text = license, style = RadarTypography.caption, color = colors.textTertiary)
        }
        RadarUiIcon(name = "arrowUpRight", tint = colors.textTertiary, size = 13.dp, strokeScale = 1.2f)
    }
}

private data class ThirdPartyComponent(
    val id: String,
    val name: String,
    val licenseName: String,
    val url: String,
    val assetFiles: List<String>,
)

private val THIRD_PARTY_LICENSES = listOf(
    ThirdPartyComponent(
        id = "maplibre",
        name = "MapLibre Native",
        licenseName = "BSD 2-Clause",
        url = URL_MAPLIBRE,
        assetFiles = listOf("license-maplibre-native.txt", "license-maplibre-native-android.txt"),
    ),
    ThirdPartyComponent(
        id = "osm_bright",
        name = "OSM Bright",
        licenseName = "BSD 3-Clause, CC BY 4.0",
        url = URL_OSM_BRIGHT,
        assetFiles = listOf("license-osm-bright.txt"),
    ),
    ThirdPartyComponent(
        id = "noto_sans",
        name = "Noto Sans",
        licenseName = "SIL Open Font License 1.1",
        url = URL_NOTO_FONTS,
        assetFiles = listOf("license-noto-sans.txt"),
    ),
)

@Composable
internal fun LicensesPage(
    isUz: Boolean,
    onOpenLicense: (String) -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current

    SettingsSubPageScaffold(
        title = if (isUz) "Litsenziyalar" else "Лицензии",
        onBack = onBack,
        onClose = onClose,
    ) {
        SettingsSection(header = if (isUz) "Dasturlar va shriftlar" else "Программы и шрифты") {
            THIRD_PARTY_LICENSES.forEachIndexed { idx, lic ->
                if (idx > 0) RowDivider(insetStart = RadarSpace.edge)
                RowItem(
                    title = lic.name,
                    subtitle = lic.licenseName,
                    titleRegular = true,
                    showChevron = true,
                    onClick = { onOpenLicense(lic.id) },
                )
            }
        }

        SettingsSection(
            header = if (isUz) "Maʼlumot litsenziyalari" else "Лицензии данных",
            footer = if (isUz) "Litsenziyaning toʻliq matni — asl tilda."
            else "Полный текст лицензий — на языке оригинала.",
        ) {
            SettingsExternalRow(
                title = "Open Database License 1.0",
                onClick = { openExternalUrl(context, URL_ODBL) },
            )
            RowDivider(insetStart = RadarSpace.edge)
            SettingsExternalRow(
                title = "Creative Commons Attribution 4.0",
                onClick = { openExternalUrl(context, URL_CC_BY_4) },
            )
            RowDivider(insetStart = RadarSpace.edge)
            SettingsExternalRow(
                title = "Creative Commons Attribution-ShareAlike 4.0",
                onClick = { openExternalUrl(context, URL_CC_BY_SA_4) },
            )
        }
    }
}

@Composable
internal fun LicenseTextPage(
    licenseId: String,
    isUz: Boolean,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val component = remember(licenseId) {
        THIRD_PARTY_LICENSES.firstOrNull { it.id == licenseId } ?: THIRD_PARTY_LICENSES.first()
    }

    var blocks by remember(licenseId) { mutableStateOf<List<String>>(emptyList()) }
    var failed by remember(licenseId) { mutableStateOf(false) }

    LaunchedEffect(licenseId) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val sep = "\n\n" + "=".repeat(40) + "\n\n"
                val joined = component.assetFiles.mapNotNull { file ->
                    runCatching {
                        context.assets.open("$ASSETS_LICENSES_DIR/$file")
                            .bufferedReader(Charsets.UTF_8)
                            .use { it.readText() }
                    }.getOrNull()
                }.joinToString(sep)
                if (joined.isBlank()) null else splitLicenseParagraphs(joined)
            }.getOrNull()
        }
        if (loaded == null) {
            failed = true
        } else {
            blocks = loaded
        }
    }

    val listState = rememberLazyListState()
    val isScrolled by remember { derivedStateOf { listState.canScrollBackward } }
    val dividerAlpha by animateFloatAsState(
        targetValue = if (isScrolled) 1f else 0f,
        label = "licenseNavDividerAlpha",
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        SheetHeader(
            title = component.name,
            onBack = onBack,
            onClose = onClose,
            contentPadding = PaddingValues(
                start = RadarSpace.gap,
                end = RadarSpace.gap,
                top = RadarSpace.edge,
                bottom = RadarSpace.gap,
            ),
        )
        HorizontalDivider(
            thickness = 1.dp,
            color = colors.stroke,
            modifier = Modifier.graphicsLayer { alpha = dividerAlpha },
        )

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(
                start = RadarSpace.edge,
                end = RadarSpace.edge,
                top = RadarSpace.gap,
                bottom = RadarSpace.section,
            ),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.inset),
        ) {
            item("url_header") {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(RadarRadius.cornerSmall))
                        .clickable(role = Role.Button) { openExternalUrl(context, component.url) }
                        .padding(vertical = RadarSpace.tight),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                ) {
                    Text(
                        text = component.url.removePrefix("https://"),
                        style = RadarTypography.body,
                        color = colors.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    RadarUiIcon(name = "arrowUpRight", tint = colors.accent, size = 13.dp)
                }
            }
            if (failed) {
                item("failed") {
                    Text(
                        text = if (isUz) "Litsenziya matni topilmadi." else "Текст лицензии не найден в сборке.",
                        style = RadarTypography.body,
                        color = colors.textSecondary,
                    )
                }
            }
            items(blocks) { block ->
                Text(
                    text = block,
                    style = RadarTypography.caption,
                    color = colors.textPrimary,
                )
            }
        }
    }
}

private fun splitLicenseParagraphs(raw: String): List<String> {
    val out = ArrayList<String>()
    val cur = ArrayList<String>()
    for (line in raw.lines()) {
        if (line.isBlank()) {
            if (cur.isNotEmpty()) {
                out.add(cur.joinToString("\n"))
                cur.clear()
            }
        } else {
            cur.add(line)
        }
    }
    if (cur.isNotEmpty()) out.add(cur.joinToString("\n"))
    return out
}

private fun ruPlural(count: Int, one: String, few: String, many: String): String {
    val n = kotlin.math.abs(count)
    val mod100 = n % 100
    val mod10 = n % 10
    val word = when {
        mod100 in 11..14 -> many
        mod10 == 1 -> one
        mod10 in 2..4 -> few
        else -> many
    }
    return "$count\u00A0$word"
}
