package uz.radarmap.feature.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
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
import uz.radarmap.data.Storage
import uz.radarmap.data.TripStore
import uz.radarmap.designsystem.EmptyState
import uz.radarmap.designsystem.FormNote
import uz.radarmap.designsystem.IconBadge
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.InlineNavBar
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.PillButton
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RowDivider
import uz.radarmap.designsystem.RowGroup
import uz.radarmap.designsystem.RowItem
import uz.radarmap.designsystem.SecondaryButton
import uz.radarmap.designsystem.SettingsRow
import uz.radarmap.designsystem.SettingsToggleRow
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.FineSchedule
import uz.radarmap.location.NotificationController
import uz.radarmap.network.RemoteSyncService
import uz.radarmap.network.TelemetryAndShareService
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private const val ASSETS_LICENSES_DIR = "Licenses"
private const val MIN_FEEDBACK_LENGTH = 2

// URL-адреса источников данных и лицензий (1:1 с AppConfig.swift)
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
// 10. История поездок (1:1 с TripHistorySettingsPage.swift — БЕЗ 2×2 MetricTile!)
// ============================================================================

@Composable
internal fun TripHistorySettingsPage(
    isUz: Boolean,
    backLabel: String,
    appState: AppSettingsState,
    settings: AppSettings,
    tripStore: TripStore,
    cameraStore: CameraStore,
    onBack: () -> Unit,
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
    var eraseConfirmStep by remember { mutableIntStateOf(0) } // 0=скрыт, 1=шаг 1, 2=шаг 2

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
        backLabel = backLabel,
        onBack = onBack,
    ) {
        // Секция 1: Запись и хранение
        SettingsSection(header = if (isUz) "Yozish va saqlash" else "Запись и хранение") {
            SettingsToggleRow(
                title = if (isUz) "Batafsil trek" else "Подробный трек",
                subtitle = if (isUz) "soniyasiga bir nuqta — videoregistrator uchun, joy egallaydi"
                else "точка в секунду — для видео регистратора, занимает место",
                checked = appState.timedTrackEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.TIMED_TRACK] = v } } },
            )
            RowDivider(insetStart = 16.dp)
            SettingsInlineExplainer(
                title = if (isUz) "Bu qanday ishlaydi" else "Как это работает",
                bullets = if (isUz) {
                    listOf(
                        "Safarlar, joylar va jarimalar faqat telefoningizda saqlanadi va serverga yuborilmaydi.",
                        "Batafsil trek telefonda 30 kun davomida saqlanadi.",
                        "Boshqa telefonga (Android yoki iPhone) oʻtkazish uchun JSON nusxa faylini saqlang.",
                    )
                } else {
                    listOf(
                        "Поездки, места и штрафы хранятся только на вашем телефоне и никогда не уходят на сервер.",
                        "Подробный трек хранится только на телефоне 30 дней.",
                        "Для переноса на другой телефон (Android или iPhone) сохраните резервную копию в файл JSON.",
                    )
                },
            )
        }

        // Секция 2: Копия и перенос (простые строки действий, без тяжёлых кнопок)
        SettingsSection(
            header = if (isUz) "Nusxa va koʻchirish" else "Копия и перенос",
            footer = if (isUz) "Nusxa — tarixni boshqa telefonga (Android yoki iPhone) oʻtkazish usuli."
            else "Копия — способ перенести историю на другой телефон (Android или iPhone).",
        ) {
            SettingsActionRow(
                title = if (isUz) "Nusxani faylga saqlash" else "Сохранить копию в файл",
                enabled = isLoaded,
                onClick = {
                    val stamp = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
                    exportLauncher.launch("RadarMap-$stamp.json")
                },
            )
            RowDivider(insetStart = 16.dp)
            SettingsActionRow(
                title = if (isUz) "Fayldan tiklash" else "Восстановить из файла",
                subtitle = if (isUz) "yetishmayotganlarini qoʻshadi, hech narsani oʻchirmaydi"
                else "добавит недостающие, ничего не сотрёт",
                enabled = isLoaded,
                onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
            )
            val rep = report
            if (rep != null) {
                RowDivider(insetStart = 16.dp)
                FormNote(
                    text = rep,
                    icon = "checkCircle",
                    iconTint = colors.success,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
            val fail = failure
            if (fail != null) {
                RowDivider(insetStart = 16.dp)
                FormNote(
                    text = fail,
                    icon = "warningTriangle",
                    iconTint = colors.warning,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }

        // Секция 3: Удалить всю историю
        Column(modifier = Modifier.fillMaxWidth()) {
            RowGroup(showBorder = false) {
                SettingsDangerRow(
                    title = if (isUz) "Butun tarixni oʻchirish" else "Удалить всю историю",
                    icon = "trash",
                    enabled = isLoaded,
                    onClick = { eraseConfirmStep = 1 },
                )
            }
            if (erased) {
                FormNote(
                    text = if (isUz) "Tarix oʻchirildi" else "История удалена",
                    icon = "checkCircle",
                    iconTint = colors.success,
                    modifier = Modifier.padding(start = 4.dp, top = 8.dp),
                )
            }
        }
    }

    if (eraseConfirmStep == 1) {
        SettingsConfirmDialog(
            title = if (isUz) "Butun tarix oʻchirilsinmi?" else "Удалить всю историю?",
            message = if (isUz) {
                "Hozir ${trips.size} ta safar va ${days.size} kun saqlangan. Avval nusxani faylga saqlashni tavsiya qilamiz."
            } else {
                "Сейчас сохранено ${trips.size} поездок и ${days.size} дней. Советуем сначала сохранить копию в файл."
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
// 11. Конфиденциальность (1:1 с PrivacySettingsPage в SettingsAppPages.swift)
// ============================================================================

@Composable
internal fun PrivacySettingsPage(
    isUz: Boolean,
    backLabel: String,
    appState: AppSettingsState,
    settings: AppSettings,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    SettingsSubPageScaffold(
        title = if (isUz) "Maxfiylik" else "Конфиденциальность",
        backLabel = backLabel,
        onBack = onBack,
    ) {
        SettingsSection {
            SettingsToggleRow(
                title = if (isUz) "Statistika yuborish" else "Отправлять статистику",
                subtitle = if (isUz) "shaxssiz, kuniga bir marta: hisoblagichlar, telefon modeli va versiya — koordinata va marshrutlarsiz"
                else "обезличенно, раз в сутки: счётчики, модель телефона и версия — без координат и маршрутов",
                checked = appState.anonymousUsageStatsEnabled,
                onCheckedChange = { v -> scope.launch { settings.setUsageStatsEnabled(v) } },
            )
            RowDivider(insetStart = 16.dp)
            SettingsToggleRow(
                title = if (isUz) "Tirbandliklarga yordam berish" else "Помогать с пробками",
                subtitle = if (isUz) "safarda — koordinata va tezlikli yoʻl boʻlaklari, boshi, oxiri va uysiz"
                else "в поездке — куски пути с координатами и скоростью, без начала, конца и дома",
                checked = appState.trafficProbesEnabled,
                onCheckedChange = { v -> scope.launch { settings.setTrafficProbesEnabled(v) } },
            )
            RowDivider(insetStart = 16.dp)
            SettingsToggleRow(
                title = if (isUz) "Manzilni koʻrsatmaslik" else "Не называть цель",
                subtitle = if (isUz) "qulflangan ekranda «Uyga» oʻrniga «Yoʻl»"
                else "на экране блокировки «Дорога» вместо «Домой»",
                checked = appState.lockScreenPrivate,
                onCheckedChange = { v -> scope.launch { settings.setLockScreenPrivate(v) } },
            )
            RowDivider(insetStart = 16.dp)
            SettingsInlineExplainer(
                title = if (isUz) "Bu qanday ishlaydi" else "Как это работает",
                bullets = if (isUz) {
                    listOf(
                        "Statistika kuniga bir marta: safarlar, kilometrlar, ogohlantirishlar, telefon modeli va ilova versiyasi, har 30 kunda almashadigan tasodifiy ID. Marshrut va koordinatalarsiz.",
                        "Tirbandliklar uchun taxminan 1 km yoʻl boʻlaklari yuboriladi — qurilma ID siz. Safarning boshi va oxiri (400 m) hamda uy/ishdan 300 m hech qachon yuborilmaydi.",
                        "Bularning ikkalasi ham kameralar haqidagi ogohlantirishlarga taʼsir qilmaydi.",
                    )
                } else {
                    listOf(
                        "Статистика раз в сутки: поездки, километры, оповещения, проезды камер, отметки, открытые экраны; модель телефона, версии Android и приложения и номер устройства, который сам меняется раз в 30 дней. Без маршрутов, координат и времени событий.",
                        "Для пробок уходят куски пути около километра: точки с временем от начала куска и скоростью. Без устройства и без времени суток; первые и последние 400 м поездки и всё ближе 300 м от дома и работы не уходят никогда.",
                        "На оповещения о камерах ни то ни другое не влияет.",
                    )
                },
            )
            RowDivider(insetStart = 16.dp)
            SettingsExternalRow(
                title = if (isUz) "Maxfiylik siyosati" else "Политика конфиденциальности",
                onClick = { openExternalUrl(context, AppConfig.PRIVACY_POLICY_URL) },
            )
        }
    }
}

// ============================================================================
// 12. Язык · Til (1:1 с LanguageSettingsPage в SettingsAppPages.swift)
// ============================================================================

@Composable
internal fun LanguageSettingsPage(
    isUz: Boolean,
    backLabel: String,
    appState: AppSettingsState,
    settings: AppSettings,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val options = listOf(
        AppLanguage.SYSTEM to languageLabel(AppLanguage.SYSTEM, isUz),
        AppLanguage.RU to "Русский",
        AppLanguage.UZ to "Oʻzbekcha",
    )

    SettingsSubPageScaffold(
        title = "Язык · Til",
        backLabel = backLabel,
        onBack = onBack,
    ) {
        SettingsSection(
            footer = if (isUz) "Interfeys va ovoz tili darhol oʻzgaradi."
            else "Язык интерфейса и голоса изменится сразу.",
        ) {
            options.forEachIndexed { idx, (lang, title) ->
                if (idx > 0) RowDivider(insetStart = 16.dp)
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
// 13. Уведомления (1:1 с NotificationsSettingsPage + 4 канала Android)
// ============================================================================

@Composable
internal fun NotificationsSettingsPage(
    isUz: Boolean,
    backLabel: String,
    appState: AppSettingsState,
    settings: AppSettings,
    storage: Storage,
    resumeTick: Int,
    onOpenAlerts: () -> Unit,
    onBack: () -> Unit,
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
        backLabel = backLabel,
        onBack = onBack,
    ) {
        // Статус в Android
        SettingsSection {
            RowItem(
                icon = if (enabled) "bellBadge" else "bell",
                iconTint = if (enabled) colors.textSecondary else colors.warning,
                iconTone = if (enabled) IconTone.SOUND else IconTone.MONEY,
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
                RowDivider(insetStart = 16.dp)
                SettingsActionRow(
                    title = if (isUz) "Android sozlamalarini ochish" else "Открыть настройки Android",
                    onClick = { openAppNotificationSettings(context) },
                )
            }
        }

        // 5 видов уведомлений (1:1 с NotificationsSettingsPage.swift)
        SettingsSection {
            RowItem(
                title = if (isUz) "Safarsiz kameralar haqida" else "О камерах без поездки",
                titleRegular = true,
                trailingValue = backgroundTitle,
                showChevron = true,
                onClick = if (enabled) onOpenAlerts else null,
                modifier = Modifier.alpha(if (enabled) 1f else 0.45f),
            )
            RowDivider(insetStart = 16.dp)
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
            RowDivider(insetStart = 16.dp)
            SettingsToggleRow(
                title = if (isUz) "Ertalabki ob-havo" else "Погода утром",
                subtitle = if (appState.weatherTodayEnabled) {
                    if (isUz) "chiqishdan 30 daqiqa oldin" else "за 30 минут до выезда"
                } else {
                    if (isUz) "xaritada ob-havo kerak" else "нужна погода на карте"
                },
                checked = appState.weatherMorningAlertEnabled,
                enabled = enabled && appState.weatherTodayEnabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.WEATHER_MORNING] = v } } },
            )
            RowDivider(insetStart = 16.dp)
            SettingsToggleRow(
                title = if (isUz) "Ishga qachon chiqish" else "Когда выезжать на работу",
                subtitle = if (isUz) "ish kunlari" else "по будням",
                checked = appState.departureRemindersEnabled,
                enabled = enabled,
                onCheckedChange = { v -> scope.launch { settings.update { it[SettingsPrefKeys.DEPARTURE_REMINDERS] = v } } },
            )
            RowDivider(insetStart = 16.dp)
            SettingsToggleRow(
                title = if (isUz) "Mashina texnik xizmati" else "Обслуживание машины",
                subtitle = if (isUz) "TX va hujjatlar" else "ТО и документы",
                checked = maintenanceReminders,
                enabled = enabled,
                onCheckedChange = { v ->
                    maintenanceReminders = v
                    scope.launch { storage.set(SettingsStorageKeys.NOTIF_MAINTENANCE, v) }
                },
            )
        }

        // Системные каналы Android
        SettingsSection(header = if (isUz) "Android kanallari" else "Каналы Android") {
            channels.forEachIndexed { idx, (channelId, title, desc) ->
                if (idx > 0) RowDivider(insetStart = 16.dp)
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
// 14. Разрешения (1:1 с PermissionsSettingsPage.swift — БЕЗ зелёных галочек и кнопок в строках!)
// ============================================================================

@Composable
internal fun PermissionsSettingsPage(
    isUz: Boolean,
    backLabel: String,
    resumeTick: Int,
    onRefreshPermissions: () -> Unit,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val snap = remember(resumeTick) { readPermissionSnapshot(context) }

    val fineLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { onRefreshPermissions() }

    val singlePermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { onRefreshPermissions() }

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

    val allOk = snap.essentialOk && snap.activityRecognition && snap.bluetoothConnect

    fun fixNextMissing() {
        when {
            !snap.fineLocation -> fineLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ),
            )
            !snap.backgroundLocation -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    singlePermLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                } else {
                    SettingsOemBatteryHelper.openAppDetailsSettings(context)
                }
            }
            !snap.notifications -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    singlePermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    openAppNotificationSettings(context)
                }
            }
            !snap.batteryExempt -> {
                SettingsOemBatteryHelper.requestIgnoreBatteryOptimizations(context)
                onRefreshPermissions()
            }
            !snap.activityRecognition && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                singlePermLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION)
            }
            !snap.bluetoothConnect && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                singlePermLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
            }
            else -> SettingsOemBatteryHelper.openAppDetailsSettings(context)
        }
    }

    SettingsSubPageScaffold(
        title = if (isUz) "Ruxsatlar" else "Разрешения",
        backLabel = backLabel,
        onBack = onBack,
    ) {
        SettingsSection {
            PermissionStatusRow(
                icon = "locationFill",
                iconTone = IconTone.ROUTE,
                title = if (isUz) "Geolokatsiya" else "Геолокация",
                value = locationValue,
                ok = locationOk,
                caption = locationCaption,
            )
            RowDivider(insetStart = 58.dp)
            PermissionStatusRow(
                icon = "bellBadge",
                iconTone = IconTone.SOUND,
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
            )
            RowDivider(insetStart = 58.dp)
            PermissionStatusRow(
                icon = "car",
                iconTone = IconTone.TRIP,
                title = if (isUz) "Harakatni aniqlash" else "Движение",
                value = if (snap.activityRecognition) {
                    if (isUz) "Yoqilgan" else "Включено"
                } else {
                    if (isUz) "Oʻchirilgan" else "Выключено"
                },
                ok = snap.activityRecognition,
                caption = if (isUz) "safar oʻzi boshlanishi uchun" else "чтобы поездка начиналась сама",
            )
            RowDivider(insetStart = 58.dp)
            PermissionStatusRow(
                icon = "steeringWheel",
                iconTone = IconTone.TRIP,
                title = "Bluetooth",
                value = if (snap.bluetoothConnect) {
                    if (isUz) "Yoqilgan" else "Включён"
                } else {
                    if (isUz) "Oʻchirilgan" else "Выключен"
                },
                ok = snap.bluetoothConnect,
                caption = if (snap.bluetoothConnect) null else {
                    if (isUz) "mashina magnitolasini tanish uchun" else "для распознавания магнитолы авто"
                },
            )
            RowDivider(insetStart = 58.dp)
            PermissionStatusRow(
                icon = "shieldCheck",
                iconTone = IconTone.SYSTEM,
                title = if (isUz) "Batareya (fon rejimi)" else "Работа в фоне (батарея)",
                value = if (snap.batteryExempt) {
                    if (isUz) "Cheklovsiz" else "Без ограничений"
                } else {
                    if (isUz) "Cheklangan" else "Ограничено"
                },
                ok = snap.batteryExempt,
                caption = if (snap.batteryExempt) null else SettingsOemBatteryHelper.hint(isUz),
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
                    iconTone = IconTone.SYSTEM,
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
    iconTone: IconTone,
    title: String,
    value: String,
    ok: Boolean,
    caption: String?,
) {
    val colors = LocalRadarColors.current
    RowItem(
        icon = icon,
        iconTint = if (ok) colors.textSecondary else colors.warning,
        iconTone = if (ok) iconTone else IconTone.MONEY,
        title = title,
        subtitle = caption,
        titleRegular = true,
        trailingValue = value,
        trailingValueColor = if (ok) colors.textSecondary else colors.warning,
        showChevron = false,
    )
}

// ============================================================================
// 15. Помощь (1:1 с SettingsHelpPage.swift: 2 секции «За рулём» и «Телефон»)
// ============================================================================

private data class HelpFaqEntry(
    val icon: String,
    val tone: IconTone,
    val questionRu: String,
    val questionUz: String,
    val answersRu: List<String>,
    val answersUz: List<String>,
    val linkRu: String? = null,
    val linkUz: String? = null,
    val destination: SettingsDestination? = null,
)

@Composable
internal fun HelpSettingsPage(
    isUz: Boolean,
    backLabel: String,
    onNavigateTo: (SettingsDestination) -> Unit,
    onOpenFeedback: () -> Unit,
    onBack: () -> Unit,
) {
    val lang = if (isUz) "uz" else "ru"
    val brvText = RadarFormatting.money(FineSchedule.BRV, lang)

    val roadFaq = remember(brvText) {
        listOf(
            HelpFaqEntry(
                icon = "speakerOff",
                tone = IconTone.SOUND,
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
                icon = "speakerOn",
                tone = IconTone.SOUND,
                questionRu = "Как выключить голос",
                questionUz = "Ovozni qanday oʻchirish mumkin?",
                answersRu = listOf(
                    "Профиль «Тихий» — ни слова: камеру показывает панель, отмечает вибрация.",
                    "Кнопка с динамиком на карте выключает звук до конца поездки.",
                ),
                answersUz = listOf(
                    "«Jim» profili — bir soʻz ham aytmaydi: kamerani panel koʻrsatadi, tebranish bildiradi.",
                    "Xaritadagi dinamik tugmasi safar oxirigacha ovozni oʻchiradi.",
                ),
                linkRu = "Открыть «Камеры и звук»",
                linkUz = "«Kameralar va ovoz»ni ochish",
                destination = SettingsDestination.Page(SettingsPage.CAMERAS_AND_SOUND),
            ),
            HelpFaqEntry(
                icon = "layers",
                tone = IconTone.MAP,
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
            HelpFaqEntry(
                icon = "tripod",
                tone = IconTone.CAMERA,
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
                icon = "creditCard",
                tone = IconTone.MONEY,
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
            HelpFaqEntry(
                icon = "download",
                tone = IconTone.MAP,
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
        )
    }

    val phoneFaq = remember {
        listOf(
            HelpFaqEntry(
                icon = "car",
                tone = IconTone.TRIP,
                questionRu = "Начать поездку без Bluetooth",
                questionUz = "Bluetoothʼsiz safarni boshlash",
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
                icon = "locationFill",
                tone = IconTone.ROUTE,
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
                icon = "shieldCheck",
                tone = IconTone.SYSTEM,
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
                icon = "archive",
                tone = IconTone.SYSTEM,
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
        )
    }

    var expandedKey by remember { mutableStateOf<String?>(null) }

    SettingsSubPageScaffold(
        title = if (isUz) "Yordam" else "Помощь",
        backLabel = backLabel,
        onBack = onBack,
    ) {
        SettingsSection(header = if (isUz) "Rulda" else "За рулём") {
            roadFaq.forEachIndexed { idx, item ->
                if (idx > 0) RowDivider(insetStart = 58.dp)
                val key = "road_$idx"
                HelpFaqDisclosureRow(
                    item = item,
                    isUz = isUz,
                    expanded = expandedKey == key,
                    onToggle = { expandedKey = if (expandedKey == key) null else key },
                    onNavigate = { dest -> onNavigateTo(dest) },
                )
            }
        }

        SettingsSection(header = if (isUz) "Telefon" else "Телефон") {
            phoneFaq.forEachIndexed { idx, item ->
                if (idx > 0) RowDivider(insetStart = 58.dp)
                val key = "phone_$idx"
                HelpFaqDisclosureRow(
                    item = item,
                    isUz = isUz,
                    expanded = expandedKey == key,
                    onToggle = { expandedKey = if (expandedKey == key) null else key },
                    onNavigate = { dest -> onNavigateTo(dest) },
                )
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
                .defaultMinSize(minHeight = 52.dp)
                .clickable(role = Role.Button, onClick = onToggle)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            IconBadge(
                icon = item.icon,
                tint = colors.textSecondary,
                size = 30.dp,
                tone = item.tone,
                cameraActive = item.icon == "tripod",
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
                    .padding(start = 58.dp, end = 16.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val lines = if (isUz) item.answersUz else item.answersRu
                lines.forEach { line ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 7.dp)
                                .size(5.dp)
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
                    HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 40.dp)
                            .clickable(role = Role.Button) { onNavigate(target) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = linkLabel,
                            style = RadarTypography.body,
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
// 16. Письмо разработчику (1:1 с FeedbackFormView.swift)
// ============================================================================

private enum class FeedbackSendState { IDLE, SENDING, SENT, FAILED }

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

    var message by remember { mutableStateOf("") }
    var contact by remember { mutableStateOf("") }
    var sendState by remember { mutableStateOf(FeedbackSendState.IDLE) }
    var confirmDiscard by remember { mutableStateOf(false) }

    val hasDraft = sendState == FeedbackSendState.IDLE && message.trim().isNotEmpty()
    val canSend = sendState == FeedbackSendState.IDLE && message.trim().length >= MIN_FEEDBACK_LENGTH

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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        InlineNavBar(
            title = if (isUz) "Xat" else "Письмо",
            leadingLabel = if (isUz) "Bekor qilish" else "Отмена",
            onLeading = { tryClose() },
            trailingLabel = if (sendState == FeedbackSendState.IDLE || sendState == FeedbackSendState.FAILED) {
                if (isUz) "Yuborish" else "Отправить"
            } else null,
            trailingEnabled = canSend || (sendState == FeedbackSendState.FAILED && message.trim().length >= MIN_FEEDBACK_LENGTH),
            onTrailing = {
                scope.launch {
                    sendState = FeedbackSendState.SENDING
                    val ok = shareService.sendFeedback(
                        message = message.trim(),
                        contact = contact.trim().ifEmpty { null },
                        appVersion = appVersionShort,
                    )
                    if (ok) {
                        sendState = FeedbackSendState.SENT
                        delay(1500)
                        onDismiss()
                    } else {
                        sendState = FeedbackSendState.FAILED
                    }
                }
            },
        )
        HorizontalDivider(
            thickness = 0.75.dp,
            color = colors.stroke,
            modifier = Modifier.graphicsLayer { alpha = dividerAlpha },
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .imePadding()
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (sendState == FeedbackSendState.SENT) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 56.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    IconBadge(icon = "checkCircle", tint = colors.success, size = 44.dp, tone = IconTone.TRIP)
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

                // Многострочное поле на `colors.surface` (corner 12dp)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 148.dp)
                        .clip(RoundedCornerShape(RadarRadius.small))
                        .background(colors.surface)
                        .padding(14.dp),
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

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = if (isUz) "Javob uchun aloqa (ixtiyoriy)" else "Контакт для ответа (необязательно)",
                        style = RadarTypography.captionSemibold,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 46.dp)
                            .clip(RoundedCornerShape(RadarRadius.small))
                            .background(colors.surface)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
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

                when (sendState) {
                    FeedbackSendState.SENDING -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = colors.accent,
                            )
                            Spacer(Modifier.size(10.dp))
                            Text(
                                text = if (isUz) "Yuborilmoqda…" else "Отправляем…",
                                style = RadarTypography.bodyMediumRegular,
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
                            modifier = Modifier.padding(start = 4.dp),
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

/**
 * «О приложении» 1:1 с `AboutSettingsPage` (`SettingsAppPages.swift`):
 * чистая 5-строчная карточка `RowGroup` + `FormFooter("Бесплатно, без рекламы и без слежки.")` —
 * БЕЗ гигантского героя-баннера!
 */
@Composable
internal fun AboutSettingsPage(
    isUz: Boolean,
    backLabel: String,
    cameraStore: CameraStore,
    onOpenDatabase: () -> Unit,
    onOpenDataSources: () -> Unit,
    onOpenLicenses: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val dbVersion by cameraStore.dbVersion.collectAsStateWithLifecycle()
    val appVersionFull = remember { resolveAppVersionFull(context) }

    SettingsSubPageScaffold(
        title = if (isUz) "Ilova haqida" else "О приложении",
        backLabel = backLabel,
        onBack = onBack,
    ) {
        SettingsSection(
            footer = if (isUz) "Bepul, reklamasiz va kuzatuvsiz." else "Бесплатно, без рекламы и без слежки.",
        ) {
            RowItem(
                title = if (isUz) "Versiya" else "Версия",
                icon = "infoCircle",
                iconTint = LocalRadarColors.current.textSecondary,
                iconTone = IconTone.SYSTEM,
                trailingValue = appVersionFull,
                showChevron = false,
                onClick = null,
            )
            RowDivider(insetStart = 58.dp)
            SettingsRow(
                title = if (isUz) "Kameralar bazasi" else "База камер",
                icon = "camera",
                iconTone = IconTone.CAMERA,
                trailingValue = "v$dbVersion",
                onClick = onOpenDatabase,
            )
            RowDivider(insetStart = 58.dp)
            SettingsExternalRow(
                title = if (isUz) "Loyiha sahifasi" else "Страница проекта",
                icon = "globe",
                iconTone = IconTone.SYSTEM,
                onClick = { openExternalUrl(context, AppConfig.PUBLIC_WEB_URL) },
            )
            RowDivider(insetStart = 58.dp)
            SettingsRow(
                title = if (isUz) "Maʼlumot manbalari" else "Источники данных",
                icon = "doc",
                iconTone = IconTone.SYSTEM,
                onClick = onOpenDataSources,
            )
            RowDivider(insetStart = 58.dp)
            SettingsRow(
                title = if (isUz) "Litsenziyalar" else "Лицензии",
                icon = "checkSeal",
                iconTone = IconTone.SYSTEM,
                onClick = onOpenLicenses,
            )
        }
    }
}

/**
 * «База камер» 1:1 с `DatabaseSettingsPage` (`SettingsAppPages.swift`).
 */
@Composable
internal fun DatabaseSettingsPage(
    isUz: Boolean,
    backLabel: String,
    storage: Storage,
    cameraStore: CameraStore,
    remoteSyncService: RemoteSyncService,
    onOpenHidden: () -> Unit,
    onBack: () -> Unit,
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
        backLabel = backLabel,
        onBack = onBack,
    ) {
        SettingsSection(footer = checkedFooter) {
            SettingsInfoRow(
                title = if (isUz) "Baza versiyasi" else "Версия базы",
                value = "v$dbVersion",
            )
            RowDivider(insetStart = 16.dp)
            SettingsInfoRow(
                title = if (isUz) "Bazadagi kameralar" else "Камер в базе",
                value = RadarFormatting.formatInt(cameras.size.toLong(), lang),
            )
            RowDivider(insetStart = 16.dp)
            SettingsInfoRow(
                title = if (isUz) "Oʻzingiz qoʻshgan kameralar" else "Своих камер",
                value = customCount.toString(),
            )
            if (hiddenCount > 0) {
                RowDivider(insetStart = 16.dp)
                RowItem(
                    title = if (isUz) "Yashirin kameralar" else "Скрытые камеры",
                    titleRegular = true,
                    trailingValue = hiddenCount.toString(),
                    showChevron = true,
                    onClick = onOpenHidden,
                )
            }
            RowDivider(insetStart = 16.dp)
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
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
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
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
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
                RowDivider(insetStart = 16.dp)
                FormNote(
                    text = if (isUz) "Tekshirib boʻlmadi: ${failed.reason}" else "Не удалось проверить: ${failed.reason}",
                    icon = "warningTriangle",
                    iconTint = colors.warning,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }
    }
}

/**
 * «Скрытые камеры» 1:1 с `HiddenCamerasPage` (`SettingsAppPages.swift`).
 */
@Composable
internal fun HiddenCamerasPage(
    isUz: Boolean,
    backLabel: String,
    cameraStore: CameraStore,
    onBack: () -> Unit,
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
        backLabel = backLabel,
        onBack = onBack,
    ) {
        if (restoredIds.isNotEmpty()) {
            SettingsSection {
                RowItem(
                    icon = "checkCircle",
                    iconTint = colors.success,
                    iconTone = IconTone.TRIP,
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
                iconTone = IconTone.SYSTEM,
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
                    if (idx > 0) RowDivider(insetStart = 58.dp)
                    RowItem(
                        icon = "camera",
                        iconTint = colors.textSecondary,
                        iconTone = IconTone.CAMERA,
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
                    RowDivider(insetStart = 16.dp)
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

/**
 * «Источники данных» 1:1 с `DataSourcesPage` (`LicensesPages.swift`).
 */
@Composable
internal fun DataSourcesPage(
    isUz: Boolean,
    backLabel: String,
    onOpenLicenses: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current

    SettingsSubPageScaffold(
        title = if (isUz) "Maʼlumot manbalari" else "Источники данных",
        backLabel = backLabel,
        onBack = onBack,
    ) {
        SettingsSection(
            header = if (isUz) "Xarita" else "Карта",
            footer = if (isUz) "Xarita OpenMapTiles sxemasi boʻyicha OpenStreetMap maʼlumotlaridan tuzilgan."
            else "Карта собрана из данных OpenStreetMap по схеме OpenMapTiles.",
        ) {
            DataSourceRow(
                title = "© OpenMapTiles",
                detail = if (isUz) "Vektor xarita sxemasi" else "Схема векторной карты",
                license = "CC BY 4.0",
                onClick = { openExternalUrl(context, URL_OPEN_MAP_TILES) },
            )
            RowDivider(insetStart = 16.dp)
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
            RowDivider(insetStart = 16.dp)
            DataSourceRow(
                title = "Weather data by Open-Meteo.com",
                detail = if (isUz) "Dovonlardagi ob-havo" else "Погода на перевалах",
                license = "CC BY 4.0",
                onClick = { openExternalUrl(context, URL_OPEN_METEO) },
            )
            RowDivider(insetStart = 16.dp)
            DataSourceRow(
                title = if (isUz) "Vikipediya, © maqola mualliflari" else "Википедия, © авторы статей",
                detail = if (isUz) "Qidiruvda Toshkent metro bekatlari va tumanlarining avvalgi nomlari"
                else "Прежние названия станций метро и районов Ташкента в поиске",
                license = "CC BY-SA 4.0",
                onClick = { openExternalUrl(context, URL_WIKIPEDIA_METRO) },
            )
            RowDivider(insetStart = 16.dp)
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
                iconTone = IconTone.SYSTEM,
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
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(text = title, style = RadarTypography.body, color = colors.textPrimary)
            Text(text = detail, style = RadarTypography.caption, color = colors.textSecondary)
            Text(text = license, style = RadarTypography.captionMedium, color = colors.textTertiary)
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
        assetFiles = listOf("license-maplibre-native.txt", "license-maplibre-native-ios.txt"),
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

/**
 * «Лицензии» 1:1 с `LicensesPage` (`LicensesPages.swift`).
 */
@Composable
internal fun LicensesPage(
    isUz: Boolean,
    backLabel: String,
    onOpenLicense: (String) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current

    SettingsSubPageScaffold(
        title = if (isUz) "Litsenziyalar" else "Лицензии",
        backLabel = backLabel,
        onBack = onBack,
    ) {
        SettingsSection(
            header = if (isUz) "Dasturlar va shriftlar" else "Программы и шрифты",
            footer = if (isUz) "Litsenziyaning toʻliq matni — asl tilda."
            else "Полный текст лицензии — на языке оригинала.",
        ) {
            THIRD_PARTY_LICENSES.forEachIndexed { idx, lic ->
                if (idx > 0) RowDivider(insetStart = 16.dp)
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
            footer = if (isUz) "OpenStreetMap maʼlumotlari, OpenMapTiles sxemasi, ob-havo va ochiq maʼlumotlar portali shu shartlarda tarqatiladi."
            else "На этих условиях распространяются данные OpenStreetMap, схема OpenMapTiles, погода и наборы портала открытых данных.",
        ) {
            SettingsExternalRow(
                title = "Open Database License 1.0",
                onClick = { openExternalUrl(context, URL_ODBL) },
            )
            RowDivider(insetStart = 16.dp)
            SettingsExternalRow(
                title = "Creative Commons Attribution 4.0",
                onClick = { openExternalUrl(context, URL_CC_BY_4) },
            )
            RowDivider(insetStart = 16.dp)
            SettingsExternalRow(
                title = "Creative Commons Attribution-ShareAlike 4.0",
                onClick = { openExternalUrl(context, URL_CC_BY_SA_4) },
            )
        }
    }
}

/**
 * Полный текст лицензии в `LazyColumn` (100 КБ MapLibre крутятся плавно при 60 fps).
 */
@Composable
internal fun LicenseTextPage(
    licenseId: String,
    isUz: Boolean,
    backLabel: String,
    onBack: () -> Unit,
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
        InlineNavBar(
            title = component.name,
            onBack = onBack,
            backLabel = backLabel,
        )
        HorizontalDivider(
            thickness = 0.75.dp,
            color = colors.stroke,
            modifier = Modifier.graphicsLayer { alpha = dividerAlpha },
        )

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item("url_header") {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button) { openExternalUrl(context, component.url) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = component.url.removePrefix("https://"),
                        style = RadarTypography.bodyMediumRegular,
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
