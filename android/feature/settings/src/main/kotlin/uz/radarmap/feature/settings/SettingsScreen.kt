package uz.radarmap.feature.settings

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uz.radarmap.audio.AlertPlayer
import uz.radarmap.data.AlertMode
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.AppSettingsState
import uz.radarmap.data.BackgroundAlertMode
import uz.radarmap.data.CameraStore
import uz.radarmap.data.FineStore
import uz.radarmap.data.MapAppearance
import uz.radarmap.data.PlaceSlot
import uz.radarmap.data.SecretStore
import uz.radarmap.data.Storage
import uz.radarmap.data.TripStartMode
import uz.radarmap.data.TripStore
import uz.radarmap.data.UserPlacesAndCarStore
import uz.radarmap.data.VehicleEnergy
import uz.radarmap.data.VoiceMode
import uz.radarmap.designsystem.EmptyState
import uz.radarmap.designsystem.FormHeader
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.InlineNavBar
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RowDivider
import uz.radarmap.designsystem.RowGroup
import uz.radarmap.designsystem.RowItem
import uz.radarmap.designsystem.SettingsRow
import uz.radarmap.location.LocationEngine
import uz.radarmap.network.OfflineRegionService
import uz.radarmap.network.RemoteSyncService
import uz.radarmap.network.TelemetryAndShareService
import java.util.Locale

private const val BYTES_PER_MIB = 1024.0 * 1024.0

/** Все 17 основных разделов экрана настроек RadarMap (совместимость с внешним кодом). */
enum class SettingsPage {
    CAMERAS_AND_SOUND,
    TRIP_AND_CAR,
    ROUTE,
    MAP_AND_CURSOR,
    OFFLINE_MAPS,
    MY_PLACES,
    VEHICLE,
    FAMILY_SHARE,
    LEARNING,
    HISTORY_BACKUP,
    PRIVACY,
    LANGUAGE,
    NOTIFICATIONS,
    PERMISSIONS,
    HELP_FAQ,
    FEEDBACK,
    ABOUT,
}

/** Внутренний стек маршрутов Настроек: 17 основных страниц + глубокие подстраницы. */
internal sealed interface SettingsDestination {
    data class Page(val page: SettingsPage) : SettingsDestination
    data class FamilyRecipientDetail(val recipientId: String) : SettingsDestination
    data object Maintenance : SettingsDestination
    data object Database : SettingsDestination
    data object HiddenCameras : SettingsDestination
    data object DataSources : SettingsDestination
    data object Licenses : SettingsDestination
    data class LicenseText(val licenseId: String) : SettingsDestination
}

/** Элемент индекса поиска по всем разделам настроек (RU + UZ, 1:1 с `SettingsSearchIndex.swift`). */
internal data class SettingsSearchEntry(
    val page: SettingsPage,
    val titleRu: String,
    val titleUz: String,
    val sectionRu: String,
    val sectionUz: String,
    val keywords: List<String> = emptyList(),
    internal val destinationOverride: SettingsDestination? = null,
) {
    fun title(isUz: Boolean): String = if (isUz) titleUz else titleRu
    fun section(isUz: Boolean): String = if (isUz) sectionUz else sectionRu
    internal fun destination(): SettingsDestination = destinationOverride ?: SettingsDestination.Page(page)
}

/**
 * Единый индекс поиска по всем 17 разделам и отдельным строкам настроек (RU + UZ).
 */
internal object SettingsSearchIndex {
    val entries: List<SettingsSearchEntry> = listOf(
        // 1. Камеры и звук
        entry(
            SettingsPage.CAMERAS_AND_SOUND,
            "Камеры и звук", "Kameralar va ovoz",
            "Настройки", "Sozlamalar",
            listOf("камера", "радар", "звук", "голос", "оповещение", "бип", "вибрация", "kamera", "radar", "ovoz", "tovush", "tebranish"),
        ),
        entry(
            SettingsPage.CAMERAS_AND_SOUND,
            "Как говорить", "Qanday aytish",
            "Камеры и звук", "Kameralar va ovoz",
            listOf("голос", "профиль", "авто", "город", "трасса", "тихий", "свой", "shahar", "trassa", "jim", "ovoz"),
        ),
        entry(
            SettingsPage.CAMERAS_AND_SOUND,
            "Ночью короче", "Kechasi qisqaroq",
            "Камеры и звук", "Kameralar va ovoz",
            listOf("ночь", "голос", "kechasi", "tun", "ovoz"),
        ),
        entry(
            SettingsPage.CAMERAS_AND_SOUND,
            "Голос диктора", "Diktor ovozi",
            "Камеры и звук", "Kameralar va ovoz",
            listOf("диктор", "записанный", "женский", "мужской", "узбекский", "diktor", "yozilgan", "ayol", "erkak"),
        ),
        entry(
            SettingsPage.CAMERAS_AND_SOUND,
            "Громкость голоса и сигнала", "Ovoz va signal balandligi",
            "Камеры и звук", "Kameralar va ovoz",
            listOf("громкость", "звук", "сигнал", "бип", "balandlik", "tovush"),
        ),
        entry(
            SettingsPage.CAMERAS_AND_SOUND,
            "Допуск к лимиту, км/ч", "Cheklovga qoʻshimcha, km/s",
            "Камеры и звук", "Kameralar va ovoz",
            listOf("лимит", "скорость", "превышение", "допуск", "штраф", "limit", "tezlik", "jarima"),
        ),
        entry(
            SettingsPage.CAMERAS_AND_SOUND,
            "Уведомления о камерах", "Kameralar haqida bildirishnomalar",
            "Камеры и звук", "Kameralar va ovoz",
            listOf("фон", "уведомления", "радары", "треноги", "fon", "bildirishnoma"),
        ),
        entry(
            SettingsPage.CAMERAS_AND_SOUND,
            "Скрытые камеры", "Yashirin kameralar",
            "Камеры и звук", "Kameralar va ovoz",
            listOf("скрытые", "вернуть", "камера", "yashirin", "qaytarish"),
            destinationOverride = SettingsDestination.HiddenCameras,
        ),

        // 2. Поездка
        entry(
            SettingsPage.TRIP_AND_CAR,
            "Поездка", "Safar",
            "Настройки", "Sozlamalar",
            listOf("поездка", "автостарт", "bluetooth", "магнитола", "carlink", "такси", "экран", "батарея", "safar", "avtostart", "magnitola", "taksi", "ekran", "batareya"),
        ),
        entry(
            SettingsPage.TRIP_AND_CAR,
            "Старт поездки", "Safar boshlanishi",
            "Поездка", "Safar",
            listOf("автостарт", "умный", "авто", "вручную", "aqlli", "qoʻlda"),
        ),
        entry(
            SettingsPage.TRIP_AND_CAR,
            "Моя машина", "Mening mashinam",
            "Поездка", "Safar",
            listOf("bluetooth", "android auto", "carlink", "магнитола", "magnitola"),
        ),
        entry(
            SettingsPage.TRIP_AND_CAR,
            "Работаю водителем", "Haydovchi boʻlib ishlayman",
            "Поездка", "Safar",
            listOf("такси", "доставка", "смена", "taksi", "smena"),
        ),
        entry(
            SettingsPage.TRIP_AND_CAR,
            "Работа в фоне и батарея", "Fonda ishlash va batareya",
            "Поездка", "Safar",
            listOf("xiaomi", "miui", "hyperos", "samsung", "honor", "huawei", "oppo", "vivo", "realme", "автозапуск", "батарея", "batareya"),
        ),

        // 3. Маршрут и погода
        entry(
            SettingsPage.ROUTE,
            "Маршрут и погода", "Marshrut va ob-havo",
            "Настройки", "Sozlamalar",
            listOf("маршрут", "навигация", "повороты", "варианты", "погода", "перевал", "marshrut", "navigatsiya", "burilish", "ob-havo", "dovon"),
        ),
        entry(
            SettingsPage.ROUTE,
            "Повороты голосом", "Burilishlarni ovoz bilan aytish",
            "Маршрут и погода", "Marshrut va ob-havo",
            listOf("поворот", "голос", "навигация", "burilish", "ovoz"),
        ),
        entry(
            SettingsPage.ROUTE,
            "Погода на карте и на перевалах", "Xaritada va dovonlarda ob-havo",
            "Маршрут и погода", "Marshrut va ob-havo",
            listOf("погода", "гололёд", "туман", "камчик", "перевал", "ob-havo", "tuman", "muz", "qamchiq"),
        ),

        // 4. Карта и тема
        entry(
            SettingsPage.MAP_AND_CURSOR,
            "Карта и тема", "Xarita va mavzu",
            "Настройки", "Sozlamalar",
            listOf("карта", "тема", "курсор", "значок", "машинка", "зум", "xarita", "mavzu", "kursor", "mashtab"),
        ),
        entry(
            SettingsPage.MAP_AND_CURSOR,
            "Тема", "Mavzu",
            "Карта и тема", "Xarita va mavzu",
            listOf("светлая", "тёмная", "по солнцу", "ночь", "день", "yorugʻ", "qorongʻi", "quyosh"),
        ),
        entry(
            SettingsPage.MAP_AND_CURSOR,
            "Значок на карте", "Xaritadagi belgi",
            "Карта и тема", "Xarita va mavzu",
            listOf("курсор", "стрелка", "седан", "джип", "кроссовер", "такси", "спорткар", "пикап", "мото", "kursor", "strelka"),
        ),
        entry(
            SettingsPage.MAP_AND_CURSOR,
            "Камеры на карте", "Xaritadagi kameralar",
            "Карта и тема", "Xarita va mavzu",
            listOf("фильтр", "радары", "нарушения", "filtr", "radarlar"),
        ),

        // 5. Офлайн-карты
        entry(
            SettingsPage.OFFLINE_MAPS,
            "Офлайн-карты", "Oflayn xaritalar",
            "Настройки", "Sozlamalar",
            listOf("офлайн", "оффлайн", "область", "регион", "скачать", "без интернета", "ташкент", "самарканд", "oflayn", "viloyat", "yuklab olish", "internetsiz"),
        ),

        // 6. Дом и работа
        entry(
            SettingsPage.MY_PLACES,
            "Дом и работа", "Uy va ish",
            "Настройки", "Sozlamalar",
            listOf("дом", "работа", "избранное", "адрес", "места", "uy", "ish", "tanlanganlar", "manzil"),
        ),

        // 7. Машина
        entry(
            SettingsPage.VEHICLE,
            "Машина", "Mashina",
            "Настройки", "Sozlamalar",
            listOf("машина", "авто", "тип", "топливо", "метан", "пропан", "бензин", "гибрид", "электро", "госномер", "штрафы", "автодневник", "mashina", "yoqilgʻi", "metan", "propan", "benzin", "elektr", "raqam", "jarima"),
        ),
        entry(
            SettingsPage.VEHICLE,
            "Обслуживание", "Texnik xizmat",
            "Машина", "Mashina",
            listOf("то", "масло", "фильтр", "осаго", "страховка", "техосмотр", "tx", "moy", "sugʻurta"),
            destinationOverride = SettingsDestination.Maintenance,
        ),
        entry(
            SettingsPage.VEHICLE,
            "Госномер и штрафы", "Davlat raqami va jarimalar",
            "Машина", "Mashina",
            listOf("госномер", "номер", "штраф", "портал", "my.gov", "raqam", "jarima"),
        ),

        // 8. Близкие видят прибытие
        entry(
            SettingsPage.FAMILY_SHARE,
            "Близкие видят прибытие", "Yaqinlar yetib borishni koʻradi",
            "Настройки", "Sozlamalar",
            listOf("близкие", "семья", "eta", "прибытие", "ссылка", "telegram", "мама", "пауза", "yaqinlar", "oila", "havola", "kelish"),
        ),

        // 9. Приложение учится
        entry(
            SettingsPage.LEARNING,
            "Приложение учится", "Ilova oʻrganadi",
            "Настройки", "Sozlamalar",
            listOf("тишина", "знакомые камеры", "треноги", "подсказки", "парковка", "выезд", "учится", "jimjitlik", "uchoyoq", "parkovka", "maslahat"),
        ),

        // 10. История поездок
        entry(
            SettingsPage.HISTORY_BACKUP,
            "История поездок", "Safarlar tarixi",
            "Настройки", "Sozlamalar",
            listOf("история", "трек", "копия", "бэкап", "файл", "json", "перенос", "удалить", "tarix", "trek", "nusxa", "oʻchirish"),
        ),
        entry(
            SettingsPage.HISTORY_BACKUP,
            "Сохранить копию в файл", "Nusxani faylga saqlash",
            "История поездок", "Safarlar tarixi",
            listOf("экспорт", "импорт", "восстановить", "перенос", "iphone", "android", "eksport", "import", "tiklash"),
        ),

        // 11. Конфиденциальность
        entry(
            SettingsPage.PRIVACY,
            "Конфиденциальность", "Maxfiylik",
            "Настройки", "Sozlamalar",
            listOf("приватность", "конфиденциальность", "статистика", "пробки", "блокировка", "политика", "maxfiylik", "statistika", "tirbandlik", "siyosat"),
        ),

        // 12. Язык · Til
        entry(
            SettingsPage.LANGUAGE,
            "Язык · Til", "Язык · Til",
            "Настройки", "Sozlamalar",
            listOf("язык", "русский", "узбекский", "системный", "til", "oʻzbekcha", "rus", "tizim"),
        ),

        // 13. Уведомления
        entry(
            SettingsPage.NOTIFICATIONS,
            "Уведомления", "Bildirishnomalar",
            "Настройки", "Sozlamalar",
            listOf("уведомления", "каналы", "шторка", "часы", "wear", "итоги недели", "bildirishnoma", "kanallar"),
        ),

        // 14. Разрешения
        entry(
            SettingsPage.PERMISSIONS,
            "Разрешения", "Ruxsatlar",
            "Настройки", "Sozlamalar",
            listOf("разрешения", "геолокация", "gps", "всегда", "движение", "bluetooth", "батарея", "ruxsatlar", "geolokatsiya", "harakat", "batareya"),
        ),

        // 15. Помощь
        entry(
            SettingsPage.HELP_FAQ,
            "Помощь", "Yordam",
            "Настройки", "Sozlamalar",
            listOf("помощь", "вопросы", "faq", "брв", "штрафы", "яндекс", "офлайн", "yordam", "savol", "bhm", "jarima"),
        ),

        // 16. Написать разработчику
        entry(
            SettingsPage.FEEDBACK,
            "Написать разработчику", "Dasturchiga yozish",
            "Настройки", "Sozlamalar",
            listOf("обратная связь", "написать", "письмо", "разработчик", "ошибка", "баг", "предложение", "fikr", "xato", "yozish", "taklif"),
        ),

        // 17. О приложении + подстраницы
        entry(
            SettingsPage.ABOUT,
            "О приложении", "Ilova haqida",
            "Настройки", "Sozlamalar",
            listOf("версия", "о приложении", "проект", "versiya", "ilova"),
        ),
        entry(
            SettingsPage.ABOUT,
            "База камер", "Kameralar bazasi",
            "О приложении", "Ilova haqida",
            listOf("база", "обновления", "проверить", "ota", "baza", "yangilash"),
            destinationOverride = SettingsDestination.Database,
        ),
        entry(
            SettingsPage.ABOUT,
            "Источники данных", "Maʼlumot manbalari",
            "О приложении", "Ilova haqida",
            listOf("источники", "openstreetmap", "openmaptiles", "egov", "open-meteo", "manbalar"),
            destinationOverride = SettingsDestination.DataSources,
        ),
        entry(
            SettingsPage.ABOUT,
            "Лицензии", "Litsenziyalar",
            "О приложении", "Ilova haqida",
            listOf("лицензии", "maplibre", "noto", "osm", "open source", "litsenziya"),
            destinationOverride = SettingsDestination.Licenses,
        ),
    )

    fun filter(query: String): List<SettingsSearchEntry> {
        val tokens = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()
        return entries.filter { item ->
            val haystack = buildString {
                append(item.titleRu.lowercase()).append(' ')
                append(item.titleUz.lowercase()).append(' ')
                append(item.sectionRu.lowercase()).append(' ')
                append(item.sectionUz.lowercase()).append(' ')
                for (kw in item.keywords) append(kw.lowercase()).append(' ')
            }
            tokens.all { token -> haystack.contains(token) }
        }
    }

    private fun entry(
        page: SettingsPage,
        titleRu: String,
        titleUz: String,
        sectionRu: String,
        sectionUz: String,
        keywords: List<String>,
        destinationOverride: SettingsDestination? = null,
    ) = SettingsSearchEntry(page, titleRu, titleUz, sectionRu, sectionUz, keywords, destinationOverride)
}

/** Ключи DataStore из `AppSettings.kt` для переключателей без отдельных сеттеров. */
internal object SettingsPrefKeys {
    val ROUTE_ALTS = booleanPreferencesKey("route_alts")
    val PERSONAL_ROUTES = booleanPreferencesKey("personal_routes")
    val PERSONAL_PACE = booleanPreferencesKey("personal_pace")
    val WEATHER_TODAY = booleanPreferencesKey("weather_today")
    val WEATHER_MORNING = booleanPreferencesKey("weather_morning")
    val ROAD_WEATHER = booleanPreferencesKey("road_weather")
    val NEXT_CAM_PANEL = booleanPreferencesKey("next_cam_panel")
    val SMART_SILENCE = booleanPreferencesKey("smart_silence")
    val TRIPOD_HOTSPOTS = booleanPreferencesKey("tripod_hotspots")
    val DEST_SUGGESTIONS = booleanPreferencesKey("dest_suggestions")
    val COMMUTE_LEARNING = booleanPreferencesKey("commute_learning")
    val DEPARTURE_REMINDERS = booleanPreferencesKey("departure_reminders")
    val PARKED_CAR = booleanPreferencesKey("parked_car")
    val TIMED_TRACK = booleanPreferencesKey("timed_track")
}

/** Дополнительные ключи `Storage` для паузы Family Share, статуса отправки ссылок и напоминаний. */
internal object SettingsStorageKeys {
    val FAMILY_PAUSE_UNTIL = longPreferencesKey("family_pause_until_sec")
    val NOTIF_WEEKLY_DIGEST = booleanPreferencesKey("notif_weekly_digest")
    val NOTIF_MAINTENANCE = booleanPreferencesKey("notif_maintenance_reminders")

    fun familyLinkSentKey(recipientId: String) = longPreferencesKey("family_link_sent_$recipientId")
}

/**
 * Помощник по настройке OEM-батареи и автозапуска для устройств Узбекистана
 * (Xiaomi/Redmi/POCO, Samsung, Honor/Huawei, Oppo/Realme/OnePlus, Vivo/iQOO).
 */
internal object SettingsOemBatteryHelper {
    enum class Vendor { XIAOMI, SAMSUNG, HUAWEI_HONOR, OPPO_REALME, VIVO, GENERIC }

    fun detectVendor(): Vendor {
        val m = Build.MANUFACTURER.lowercase(Locale.US)
        return when {
            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") -> Vendor.XIAOMI
            m.contains("samsung") -> Vendor.SAMSUNG
            m.contains("huawei") || m.contains("honor") -> Vendor.HUAWEI_HONOR
            m.contains("oppo") || m.contains("realme") || m.contains("oneplus") -> Vendor.OPPO_REALME
            m.contains("vivo") || m.contains("iqoo") -> Vendor.VIVO
            else -> Vendor.GENERIC
        }
    }

    fun vendorTitle(): String = when (detectVendor()) {
        Vendor.XIAOMI -> "Xiaomi / Redmi / POCO"
        Vendor.SAMSUNG -> "Samsung OneUI"
        Vendor.HUAWEI_HONOR -> "Honor / Huawei"
        Vendor.OPPO_REALME -> "OPPO / Realme / OnePlus"
        Vendor.VIVO -> "Vivo / iQOO"
        Vendor.GENERIC -> "Android"
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun requestIgnoreBatteryOptimizations(context: Context) {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
            .onFailure { openAppDetailsSettings(context) }
    }

    fun openVendorAutostartOrBattery(context: Context) {
        val candidates = when (detectVendor()) {
            Vendor.XIAOMI -> listOf(
                ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
                ComponentName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"),
            )
            Vendor.SAMSUNG -> listOf(
                ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
                ComponentName("com.samsung.android.sm", "com.samsung.android.sm.ui.battery.BatteryActivity"),
            )
            Vendor.HUAWEI_HONOR -> listOf(
                ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            )
            Vendor.OPPO_REALME -> listOf(
                ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
                ComponentName("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"),
            )
            Vendor.VIVO -> listOf(
                ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
                ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            )
            Vendor.GENERIC -> emptyList()
        }
        for (cn in candidates) {
            val intent = Intent().setComponent(cn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent.resolveActivity(context.packageManager) != null) {
                if (runCatching { context.startActivity(intent) }.isSuccess) return
            }
        }
        openAppDetailsSettings(context)
    }

    fun openAppDetailsSettings(context: Context) {
        val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(fallback) }
    }

    fun hint(isUz: Boolean): String = when (detectVendor()) {
        Vendor.XIAOMI -> if (isUz) {
            "MIUI / HyperOS: «Avtoishga tushirish»ni yoqing va batareya rejimini «Cheklovlarsiz» qiling."
        } else {
            "MIUI / HyperOS: включите «Автозапуск» и выберите «Без ограничений» в контроле активности."
        }
        Vendor.SAMSUNG -> if (isUz) {
            "Samsung: Batareya boʻlimida «Cheklanmagan» rejimini tanlang va uyqu roʻyxatidan chiqaring."
        } else {
            "Samsung: выберите «Не ограничено» в разделе Батарея и уберите RadarMap из спящих приложений."
        }
        Vendor.HUAWEI_HONOR -> if (isUz) {
            "Honor / Huawei: «Ilovalarni ishga tushirish»da qoʻlda boshqarish va fon ishini yoqing."
        } else {
            "Honor / Huawei: в «Запуске приложений» включите ручное управление и работу в фоне."
        }
        Vendor.OPPO_REALME, Vendor.VIVO -> if (isUz) {
            "Avtoishga tushirish va fonda ishlashga ruxsat bering, shunda ekran oʻchiq boʻlganda ham kameralar ogohlantiradi."
        } else {
            "Разрешите автозапуск и фоновую работу, чтобы предупреждения работали при погашенном экране."
        }
        Vendor.GENERIC -> if (isUz) {
            "Batareya tejamkorligidan istisno qiling — fondagi GPS va kamera ogohlantirishlari uzilmaydi."
        } else {
            "Исключите RadarMap из оптимизации батареи, чтобы GPS и оповещения не прерывались в фоне."
        }
    }
}

internal fun resolveIsUzbek(language: AppLanguage): Boolean = when (language) {
    AppLanguage.UZ -> true
    AppLanguage.RU -> false
    AppLanguage.SYSTEM -> {
        val locales = AppCompatDelegate.getApplicationLocales()
        val lang = if (!locales.isEmpty) locales[0]?.language else Locale.getDefault().language
        lang?.lowercase(Locale.US)?.startsWith("uz") == true
    }
}

internal fun resolveAppVersionName(context: Context): String = runCatching {
    val pm = context.packageManager
    val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
    } else {
        @Suppress("DEPRECATION")
        pm.getPackageInfo(context.packageName, 0)
    }
    info.versionName ?: "1.0"
}.getOrDefault("1.0")

internal fun resolveAppVersionFull(context: Context): String = runCatching {
    val pm = context.packageManager
    val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
    } else {
        @Suppress("DEPRECATION")
        pm.getPackageInfo(context.packageName, 0)
    }
    val name = info.versionName ?: "1.0"
    val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else {
        @Suppress("DEPRECATION")
        info.versionCode.toLong()
    }
    "$name ($code)"
}.getOrDefault("1.0")

internal data class PermissionSnapshot(
    val fineLocation: Boolean,
    val backgroundLocation: Boolean,
    val notifications: Boolean,
    val activityRecognition: Boolean,
    val bluetoothConnect: Boolean,
    val batteryExempt: Boolean,
) {
    /** Единое правило для корня Настроек и страницы «Разрешения». */
    val essentialOk: Boolean get() = fineLocation && backgroundLocation && notifications && batteryExempt
}

internal fun readPermissionSnapshot(context: Context): PermissionSnapshot {
    val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    val bg = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    } else {
        NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
    val activity = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) ==
        PackageManager.PERMISSION_GRANTED
    val bt = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
        PackageManager.PERMISSION_GRANTED
    val battery = SettingsOemBatteryHelper.isIgnoringBatteryOptimizations(context)
    return PermissionSnapshot(fine, bg, notif, activity, bt, battery)
}

/**
 * Главный экран настроек RadarMap (31D, 1:1 с `SettingsView.swift`):
 * `InlineNavBar`, компактный поиск, 4 группы (17 разделов) с нейтральными `IconBadge(30dp)`,
 * вниманием к разрешениям без дублирования и полным стеком подстраниц.
 */
@Composable
fun SettingsScreen(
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
    onOpenPlacePicker: (PlaceSlot) -> Unit,
    onClose: () -> Unit,
    onOpenFines: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val appState by settings.state.collectAsStateWithLifecycle()
    val familyRecipients by userStore.familyRecipients.collectAsStateWithLifecycle()
    val userPlaces by userStore.places.collectAsStateWithLifecycle()
    val catalog by offlineRegionService.catalog.collectAsStateWithLifecycle()
    val downloadedIds by offlineRegionService.downloadedRegionIds.collectAsStateWithLifecycle()

    val isUz = resolveIsUzbek(appState.language)
    val lang = if (isUz) "uz" else "ru"

    var searchQuery by remember { mutableStateOf("") }
    var navStack by remember { mutableStateOf<List<SettingsDestination>>(emptyList()) }
    var showFeedbackSheet by remember { mutableStateOf(false) }
    var resumeTick by remember { mutableIntStateOf(0) }
    var familyPauseUntil by remember { mutableLongStateOf(0L) }
    var weeklyDigest by remember { mutableStateOf(true) }
    var maintenanceReminders by remember { mutableStateOf(true) }

    LaunchedEffect(resumeTick, navStack.size) {
        familyPauseUntil = storage.getOrDefault(SettingsStorageKeys.FAMILY_PAUSE_UNTIL, 0L)
        weeklyDigest = storage.getOrDefault(SettingsStorageKeys.NOTIF_WEEKLY_DIGEST, true)
        maintenanceReminders = storage.getOrDefault(SettingsStorageKeys.NOTIF_MAINTENANCE, true)
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permSnap = remember(resumeTick) { readPermissionSnapshot(context) }

    val navigateTo: (SettingsDestination) -> Unit = { dest ->
        if (dest is SettingsDestination.Page && dest.page == SettingsPage.FEEDBACK) {
            showFeedbackSheet = true
        } else {
            navStack = navStack + dest
        }
    }
    val navigateToPage: (SettingsPage) -> Unit = { page ->
        navigateTo(SettingsDestination.Page(page))
    }
    val navigateBack: () -> Unit = {
        if (navStack.isNotEmpty()) {
            navStack = navStack.dropLast(1)
        } else {
            onClose()
        }
    }

    BackHandler(enabled = showFeedbackSheet || navStack.isNotEmpty()) {
        if (showFeedbackSheet) {
            showFeedbackSheet = false
        } else {
            navStack = navStack.dropLast(1)
        }
    }

    // Модальный лист «Письмо» поверх любого экрана настроек (1:1 с `.sheet { FeedbackFormView() }`)
    if (showFeedbackSheet) {
        FeedbackFormSheet(
            isUz = isUz,
            shareService = shareService,
            onDismiss = { showFeedbackSheet = false },
        )
        return
    }

    val activeDestination = navStack.lastOrNull()
    if (activeDestination != null) {
        val parentLabel = if (navStack.size <= 1) {
            if (isUz) "Sozlamalar" else "Настройки"
        } else {
            destinationBackTitle(navStack[navStack.size - 2], isUz)
        }
        SettingsSubPageRouter(
            destination = activeDestination,
            backLabel = parentLabel,
            isUz = isUz,
            appState = appState,
            settings = settings,
            storage = storage,
            secretStore = secretStore,
            cameraStore = cameraStore,
            tripStore = tripStore,
            fineStore = fineStore,
            userStore = userStore,
            offlineRegionService = offlineRegionService,
            shareService = shareService,
            remoteSyncService = remoteSyncService,
            alertPlayer = alertPlayer,
            locationEngine = locationEngine,
            resumeTick = resumeTick,
            onRequestRefreshPermissions = { resumeTick++ },
            onNavigateTo = navigateTo,
            onOpenFeedback = { showFeedbackSheet = true },
            onOpenPlacePicker = onOpenPlacePicker,
            onOpenFines = onOpenFines,
            onBack = navigateBack,
        )
        return
    }

    // --- Корневой экран настроек (31D, 1:1 с SettingsView.swift) ---
    val colors = LocalRadarColors.current
    val appVersionShort = remember { resolveAppVersionName(context) }
    val permissionsOK = permSnap.essentialOk

    val alertsSummary = remember(appState, isUz) { formatAlertsSummary(appState, isUz) }
    val tripSummary = remember(appState.tripStartMode, isUz) { tripStartModeLabel(appState.tripStartMode, isUz) }
    val mapSummary = remember(appState.mapAppearance, isUz) { mapAppearanceLabel(appState.mapAppearance, isUz) }
    val offlineSummary = remember(catalog, downloadedIds, lang) {
        val cat = catalog ?: return@remember null
        val downloaded = cat.regions.filter { it.id in downloadedIds }
        if (downloaded.isEmpty()) {
            null
        } else {
            val first = downloaded.first().title(lang)
            if (downloaded.size > 1) "$first +${downloaded.size - 1}" else first
        }
    }
    val placesSummary = remember(appState.homePlace, appState.workPlace, userPlaces, isUz) {
        val home = appState.homePlace
        val work = appState.workPlace
        val hasHome = home != null || userPlaces.any { it.kind == UserPlacesAndCarStore.KIND_HOME }
        val hasWork = work != null || userPlaces.any { it.kind == UserPlacesAndCarStore.KIND_WORK }
        when {
            hasHome && hasWork -> if (isUz) "belgilangan" else "заданы"
            hasHome -> if (isUz) "faqat uy" else "только дом"
            hasWork -> if (isUz) "faqat ish" else "только работа"
            else -> if (isUz) "belgilanmagan" else "не заданы"
        }
    }
    val vehicleSummary = remember(appState.vehicleEnergy, isUz) { vehicleEnergyShortLabel(appState.vehicleEnergy, isUz) }
    val familySummary = remember(familyRecipients, familyPauseUntil, isUz) {
        if (familyRecipients.isEmpty()) {
            null
        } else {
            val nowSec = System.currentTimeMillis() / 1000L
            if (familyPauseUntil > nowSec) {
                if (isUz) "ertagacha pauza" else "пауза до завтра"
            } else {
                val activeNames = familyRecipients.filter { it.enabled }.map { it.name }
                when {
                    activeNames.isEmpty() -> if (isUz) "oʻchirilgan" else "выключено"
                    activeNames.size == 1 -> activeNames.first()
                    else -> "${activeNames.first()} +${activeNames.size - 1}"
                }
            }
        }
    }
    val historySummary = if (isUz) "Telefonda" else "На телефоне"
    val languageSummary = remember(appState.language, isUz) { languageLabel(appState.language, isUz) }

    val notifAttention = !permSnap.notifications
    val notificationsSummary = remember(
        permSnap.notifications,
        appState.backgroundAlertMode,
        appState.weatherTodayEnabled,
        appState.weatherMorningAlertEnabled,
        appState.departureRemindersEnabled,
        weeklyDigest,
        maintenanceReminders,
        isUz,
    ) {
        if (!permSnap.notifications) {
            if (isUz) "Oʻchirilgan" else "Выключены"
        } else {
            val kinds = listOf(
                appState.backgroundAlertMode != BackgroundAlertMode.OFF,
                weeklyDigest,
                appState.weatherTodayEnabled && appState.weatherMorningAlertEnabled,
                appState.departureRemindersEnabled,
                maintenanceReminders,
            )
            val onCount = kinds.count { it }
            if (isUz) "$onCount / ${kinds.size}" else "$onCount из ${kinds.size}"
        }
    }

    val searchResults = remember(searchQuery) { SettingsSearchIndex.filter(searchQuery) }
    val mainListState = rememberLazyListState()
    val searchListState = rememberLazyListState()
    val isSearching = searchQuery.isNotBlank()
    val isRootScrolled by remember(isSearching) {
        derivedStateOf {
            if (isSearching) searchListState.canScrollBackward else mainListState.canScrollBackward
        }
    }
    val dividerAlpha by animateFloatAsState(
        targetValue = if (isRootScrolled) 1f else 0f,
        label = "settingsNavDividerAlpha",
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        InlineNavBar(
            title = if (isUz) "Sozlamalar" else "Настройки",
            trailingLabel = if (isUz) "Tayyor" else "Готово",
            onTrailing = onClose,
        )

        // Компактное скруглённое поле поиска (`quietFill`, 12dp, без обводки)
        SettingsSearchField(
            query = searchQuery,
            onQueryChange = { searchQuery = it },
            placeholder = if (isUz) "Sozlamalardan qidirish" else "Поиск в настройках",
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )

        HorizontalDivider(
            thickness = 0.75.dp,
            color = colors.stroke,
            modifier = Modifier.graphicsLayer { alpha = dividerAlpha },
        )

        if (isSearching) {
            LazyColumn(
                state = searchListState,
                modifier = Modifier
                    .weight(1f)
                    .imePadding(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
            ) {
                if (searchResults.isEmpty()) {
                    item("no_results") {
                        EmptyState(
                            icon = "search",
                            iconTone = IconTone.ROUTE,
                            title = if (isUz) "Hech narsa topilmadi" else "Ничего не нашли",
                            message = if (isUz) "Boshqa soʻz bilan urinib koʻring." else "Попробуйте другое слово.",
                            inCard = false,
                        )
                    }
                } else {
                    item("search_results_group") {
                        RowGroup(showBorder = false) {
                            searchResults.forEachIndexed { idx, entry ->
                                if (idx > 0) RowDivider(insetStart = 16.dp)
                                RowItem(
                                    title = entry.title(isUz),
                                    titleRegular = true,
                                    trailingValue = entry.section(isUz),
                                    showChevron = true,
                                    onClick = { navigateTo(entry.destination()) },
                                )
                            }
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                state = mainListState,
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
            ) {
                // Первая строка — только если не хватает разрешений (без дублирования в «Приложение»!)
                if (!permissionsOK) {
                    item("perm_attention") {
                        RowGroup(showBorder = false) {
                            SettingsRow(
                                title = if (isUz) "Ruxsatlar" else "Разрешения",
                                icon = "shieldCheck",
                                iconTone = IconTone.MONEY,
                                trailingValue = if (isUz) "Eʼtibor kerak" else "Нужно внимание",
                                attention = true,
                                onClick = { navigateToPage(SettingsPage.PERMISSIONS) },
                            )
                        }
                    }
                }

                // Группа 1: В дороге (5 строк)
                item("group_road") {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        FormHeader(if (isUz) "Yoʻlda" else "В дороге")
                        RowGroup(showBorder = false) {
                            SettingsRow(
                                title = if (isUz) "Kameralar va ovoz" else "Камеры и звук",
                                icon = "bellBadge",
                                iconTone = IconTone.SOUND,
                                trailingValue = alertsSummary,
                                onClick = { navigateToPage(SettingsPage.CAMERAS_AND_SOUND) },
                            )
                            RowDivider(insetStart = 58.dp)
                            SettingsRow(
                                title = if (isUz) "Safar" else "Поездка",
                                icon = "car",
                                iconTone = IconTone.TRIP,
                                trailingValue = tripSummary,
                                onClick = { navigateToPage(SettingsPage.TRIP_AND_CAR) },
                            )
                            RowDivider(insetStart = 58.dp)
                            SettingsRow(
                                title = if (isUz) "Marshrut va ob-havo" else "Маршрут и погода",
                                icon = "routeOverview",
                                iconTone = IconTone.ROUTE,
                                onClick = { navigateToPage(SettingsPage.ROUTE) },
                            )
                            RowDivider(insetStart = 58.dp)
                            SettingsRow(
                                title = if (isUz) "Xarita va mavzu" else "Карта и тема",
                                icon = "map",
                                iconTone = IconTone.MAP,
                                trailingValue = mapSummary,
                                onClick = { navigateToPage(SettingsPage.MAP_AND_CURSOR) },
                            )
                            RowDivider(insetStart = 58.dp)
                            SettingsRow(
                                title = if (isUz) "Oflayn xaritalar" else "Офлайн-карты",
                                icon = "download",
                                iconTone = IconTone.MAP,
                                trailingValue = offlineSummary,
                                onClick = { navigateToPage(SettingsPage.OFFLINE_MAPS) },
                            )
                        }
                    }
                }

                // Группа 2: Моё (4 строки)
                item("group_mine") {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        FormHeader(if (isUz) "Mening" else "Моё")
                        RowGroup(showBorder = false) {
                            SettingsRow(
                                title = if (isUz) "Uy va ish" else "Дом и работа",
                                icon = "home",
                                iconTone = IconTone.ROUTE,
                                trailingValue = placesSummary,
                                onClick = { navigateToPage(SettingsPage.MY_PLACES) },
                            )
                            RowDivider(insetStart = 58.dp)
                            SettingsRow(
                                title = if (isUz) "Mashina" else "Машина",
                                icon = "fuel",
                                iconTone = IconTone.TRIP,
                                trailingValue = vehicleSummary,
                                onClick = { navigateToPage(SettingsPage.VEHICLE) },
                            )
                            RowDivider(insetStart = 58.dp)
                            SettingsRow(
                                title = if (isUz) "Yaqinlar yetib borishni koʻradi" else "Близкие видят прибытие",
                                icon = "person2",
                                iconTone = IconTone.ROUTE,
                                trailingValue = familySummary,
                                onClick = { navigateToPage(SettingsPage.FAMILY_SHARE) },
                            )
                            RowDivider(insetStart = 58.dp)
                            SettingsRow(
                                title = if (isUz) "Ilova oʻrganadi" else "Приложение учится",
                                icon = "sparkles",
                                iconTone = IconTone.TRIP,
                                onClick = { navigateToPage(SettingsPage.LEARNING) },
                            )
                        }
                    }
                }

                // Группа 3: Данные и приватность (2 строки)
                item("group_data") {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        FormHeader(if (isUz) "Maʼlumotlar va maxfiylik" else "Данные и приватность")
                        RowGroup(showBorder = false) {
                            SettingsRow(
                                title = if (isUz) "Safarlar tarixi" else "История поездок",
                                icon = "clock",
                                iconTone = IconTone.TRIP,
                                trailingValue = historySummary,
                                onClick = { navigateToPage(SettingsPage.HISTORY_BACKUP) },
                            )
                            RowDivider(insetStart = 58.dp)
                            SettingsRow(
                                title = if (isUz) "Maxfiylik" else "Конфиденциальность",
                                icon = "handRaised",
                                iconTone = IconTone.SYSTEM,
                                onClick = { navigateToPage(SettingsPage.PRIVACY) },
                            )
                        }
                    }
                }

                // Группа 4: Приложение (5 или 6 строк — «Разрешения» только если всё ОК)
                item("group_app") {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        FormHeader(if (isUz) "Ilova" else "Приложение")
                        RowGroup(showBorder = false) {
                            SettingsRow(
                                title = "Язык · Til",
                                icon = "globe",
                                iconTone = IconTone.SYSTEM,
                                trailingValue = languageSummary,
                                onClick = { navigateToPage(SettingsPage.LANGUAGE) },
                            )
                            RowDivider(insetStart = 58.dp)
                            SettingsRow(
                                title = if (isUz) "Bildirishnomalar" else "Уведомления",
                                icon = "bell",
                                iconTone = if (notifAttention) IconTone.MONEY else IconTone.SOUND,
                                trailingValue = notificationsSummary,
                                attention = notifAttention,
                                onClick = { navigateToPage(SettingsPage.NOTIFICATIONS) },
                            )
                            if (permissionsOK) {
                                RowDivider(insetStart = 58.dp)
                                SettingsRow(
                                    title = if (isUz) "Ruxsatlar" else "Разрешения",
                                    icon = "shieldCheck",
                                    iconTone = IconTone.SYSTEM,
                                    trailingValue = if (isUz) "Hammasi yoqilgan" else "Всё включено",
                                    onClick = { navigateToPage(SettingsPage.PERMISSIONS) },
                                )
                            }
                            RowDivider(insetStart = 58.dp)
                            SettingsRow(
                                title = if (isUz) "Yordam" else "Помощь",
                                icon = "questionCircle",
                                iconTone = IconTone.ROUTE,
                                onClick = { navigateToPage(SettingsPage.HELP_FAQ) },
                            )
                            RowDivider(insetStart = 58.dp)
                            SettingsRow(
                                title = if (isUz) "Dasturchiga yozish" else "Написать разработчику",
                                icon = "envelope",
                                iconTone = IconTone.ROUTE,
                                showChevron = false,
                                onClick = { showFeedbackSheet = true },
                            )
                            RowDivider(insetStart = 58.dp)
                            SettingsRow(
                                title = if (isUz) "Ilova haqida" else "О приложении",
                                icon = "infoCircle",
                                iconTone = IconTone.SYSTEM,
                                trailingValue = appVersionShort,
                                onClick = { navigateToPage(SettingsPage.ABOUT) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 44.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(colors.quietFill)
            .padding(start = 12.dp, end = if (query.isNotEmpty()) 2.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadarUiIcon(
            name = "search",
            tint = colors.textTertiary,
            size = 16.dp,
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 10.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (query.isEmpty()) {
                Text(
                    text = placeholder,
                    style = RadarTypography.body,
                    color = colors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = RadarTypography.body.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button) { onQueryChange("") },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(colors.stroke),
                    contentAlignment = Alignment.Center,
                ) {
                    RadarUiIcon(
                        name = "xmark",
                        tint = colors.textSecondary,
                        size = 10.dp,
                        strokeScale = 1.3f,
                    )
                }
            }
        }
    }
}

private fun destinationBackTitle(dest: SettingsDestination, isUz: Boolean): String = when (dest) {
    is SettingsDestination.Page -> when (dest.page) {
        SettingsPage.CAMERAS_AND_SOUND -> if (isUz) "Kameralar" else "Камеры"
        SettingsPage.VEHICLE -> if (isUz) "Mashina" else "Машина"
        SettingsPage.FAMILY_SHARE -> if (isUz) "Yaqinlar" else "Близкие"
        SettingsPage.ABOUT -> if (isUz) "Ilova haqida" else "О приложении"
        SettingsPage.HELP_FAQ -> if (isUz) "Yordam" else "Помощь"
        else -> if (isUz) "Orqaga" else "Назад"
    }
    SettingsDestination.Database -> if (isUz) "Baza" else "База камер"
    SettingsDestination.DataSources -> if (isUz) "Manbalar" else "Источники"
    SettingsDestination.Licenses -> if (isUz) "Litsenziya" else "Лицензии"
    else -> if (isUz) "Orqaga" else "Назад"
}

internal fun formatAlertsSummary(state: AppSettingsState, isUz: Boolean): String {
    if (state.muteUntilTripEnd || !state.soundEnabled || (state.voiceMode == VoiceMode.OFF && !state.beepEnabled)) {
        return if (isUz) "Ovozsiz" else "Без звука"
    }
    val profile = when {
        state.voiceMode == VoiceMode.OFF -> if (isUz) "Jim" else "Тихий"
        state.voiceMode == VoiceMode.ALWAYS -> if (isUz) "Oʻzimniki" else "Свой"
        state.alertMode == AlertMode.AUTO -> if (isUz) "Avto" else "Авто"
        state.alertMode == AlertMode.CITY -> if (isUz) "Shahar" else "Город"
        else -> if (isUz) "Trassa" else "Трасса"
    }
    if (!state.speedLimitsEnabled) return profile
    val tol = if (state.overspeedToleranceKmh == 0) {
        if (isUz) "0 km/s" else "0 км/ч"
    } else {
        if (isUz) "+${state.overspeedToleranceKmh} km/s" else "+${state.overspeedToleranceKmh} км/ч"
    }
    return "$profile · $tol"
}

internal fun tripStartModeLabel(mode: TripStartMode, isUz: Boolean): String = when (mode) {
    TripStartMode.SMART -> if (isUz) "Aqlli" else "Умный"
    TripStartMode.AUTO -> if (isUz) "Avto" else "Авто"
    TripStartMode.CAR_ONLY -> if (isUz) "Faqat mashinada" else "Только в машине"
    TripStartMode.MANUAL -> if (isUz) "Qoʻlda" else "Вручную"
}

internal fun mapAppearanceLabel(appearance: MapAppearance, isUz: Boolean): String = when (appearance) {
    MapAppearance.LIGHT -> if (isUz) "Yorugʻ" else "Светлая"
    MapAppearance.AUTO -> if (isUz) "Quyosh boʻyicha" else "По солнцу"
    MapAppearance.DARK -> if (isUz) "Qorongʻi" else "Тёмная"
}

internal fun vehicleEnergyLabel(energy: VehicleEnergy, isUz: Boolean): String = when (energy) {
    VehicleEnergy.FUEL -> if (isUz) "Benzin yoki dizel" else "Бензин или дизель"
    VehicleEnergy.CNG -> if (isUz) "Metan" else "Метан"
    VehicleEnergy.LPG -> if (isUz) "Propan" else "Пропан"
    VehicleEnergy.HEV -> if (isUz) "Gibrid" else "Гибрид"
    VehicleEnergy.HYBRID -> if (isUz) "Plagin-gibrid" else "Плагин-гибрид"
    VehicleEnergy.ELECTRIC -> if (isUz) "Elektromobil" else "Электромобиль"
}

internal fun vehicleEnergyShortLabel(energy: VehicleEnergy, isUz: Boolean): String = when (energy) {
    VehicleEnergy.FUEL -> if (isUz) "Benzin" else "Бензин"
    VehicleEnergy.CNG -> if (isUz) "Metan" else "Метан"
    VehicleEnergy.LPG -> if (isUz) "Propan" else "Пропан"
    VehicleEnergy.HEV -> if (isUz) "Gibrid" else "Гибрид"
    VehicleEnergy.HYBRID -> if (isUz) "Plagin-gibrid" else "Плагин-гибрид"
    VehicleEnergy.ELECTRIC -> if (isUz) "Elektromobil" else "Электромобиль"
}

internal fun vehicleEnergyIcon(energy: VehicleEnergy): String = when (energy) {
    VehicleEnergy.FUEL, VehicleEnergy.HEV -> "fuel"
    VehicleEnergy.CNG -> "cng"
    VehicleEnergy.LPG -> "lpg"
    VehicleEnergy.HYBRID, VehicleEnergy.ELECTRIC -> "charging"
}

internal fun languageLabel(lang: AppLanguage, isUz: Boolean): String = when (lang) {
    AppLanguage.SYSTEM -> if (isUz) "Telefon tili" else "Как в телефоне"
    AppLanguage.RU -> "Русский"
    AppLanguage.UZ -> "Oʻzbekcha"
}

internal fun formatMb(bytes: Long, lang: String): String {
    val mb = bytes.toDouble() / BYTES_PER_MIB
    val unit = if (RadarFormatting.isUzbek(lang)) "MB" else "МБ"
    return "${RadarFormatting.formatDecimal(mb, 1, lang)}\u00A0$unit"
}
