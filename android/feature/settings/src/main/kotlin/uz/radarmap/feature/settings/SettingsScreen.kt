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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import uz.radarmap.audio.AlertPlayer
import uz.radarmap.data.AlertMode
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.AppSettingsState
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
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.RadarGlyphIcon
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.SettingsRow
import uz.radarmap.designsystem.SheetHeader
import uz.radarmap.designsystem.SolidPanel
import uz.radarmap.location.LocationEngine
import uz.radarmap.network.OfflineRegionService
import uz.radarmap.network.RemoteSyncService
import uz.radarmap.network.TelemetryAndShareService
import java.util.Locale

/** Все 17 разделов экрана настроек RadarMap. */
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

/** Элемент индекса поиска по всем 17 разделам настроек (RU + UZ). */
data class SettingsSearchEntry(
    val page: SettingsPage,
    val titleRu: String,
    val titleUz: String,
    val sectionRu: String,
    val sectionUz: String,
    val keywords: List<String> = emptyList(),
) {
    fun title(isUz: Boolean): String = if (isUz) titleUz else titleRu
    fun section(isUz: Boolean): String = if (isUz) sectionUz else sectionRu
}

/**
 * Единый индекс поиска по всем 17 разделам и отдельным настройкам на русском и узбекском языках.
 */
object SettingsSearchIndex {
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
            "Фильтр камер и режим город/трасса", "Kameralar filtri va shahar/trassa rejimi",
            "Камеры и звук", "Kameralar va ovoz",
            listOf("фильтр", "город", "трасса", "авто", "shahar", "trassa", "filtr"),
        ),
        entry(
            SettingsPage.CAMERAS_AND_SOUND,
            "Допуск превышения скорости (+0…+20 км/ч)", "Tezlik oshirish chegarasi (+0…+20 km/soat)",
            "Камеры и звук", "Kameralar va ovoz",
            listOf("лимит", "скорость", "превышение", "допуск", "штраф", "limit", "tezlik", "jarima"),
        ),
        entry(
            SettingsPage.CAMERAS_AND_SOUND,
            "Узбекский голос диктора (женский / мужской)", "Oʻzbekcha diktor ovozi (ayol / erkak)",
            "Камеры и звук", "Kameralar va ovoz",
            listOf("диктор", "записанный", "громкость", "ночью", "прослушать", "diktor", "yozilgan", "balandlik", "kechasi", "tinglash"),
        ),

        // 2. Поездка и машина
        entry(
            SettingsPage.TRIP_AND_CAR,
            "Поездка и машина", "Safar va mashina",
            "Настройки", "Sozlamalar",
            listOf("поездка", "автостарт", "bluetooth", "магнитола", "carlink", "такси", "экран", "батарея", "safar", "avtostart", "magnitola", "taksi", "ekran", "batareya"),
        ),
        entry(
            SettingsPage.TRIP_AND_CAR,
            "Старт поездки и режим в фоне", "Safar boshlanishi va fon rejimi",
            "Поездка и машина", "Safar va mashina",
            listOf("умный", "авто", "вручную", "фон", "aqlli", "qolda", "fon"),
        ),
        entry(
            SettingsPage.TRIP_AND_CAR,
            "Bluetooth магнитола (CarLink)", "Bluetooth magnitola (CarLink)",
            "Поездка и машина", "Safar va mashina",
            listOf("bluetooth", "carlink", "машина", "аудио", "магнитола", "mashina", "audio"),
        ),
        entry(
            SettingsPage.TRIP_AND_CAR,
            "Батарея и автозапуск (Xiaomi, Samsung, Honor)", "Batareya va avtoishga tushirish (Xiaomi, Samsung, Honor)",
            "Поездка и машина", "Safar va mashina",
            listOf("xiaomi", "miui", "hyperos", "samsung", "honor", "huawei", "oppo", "vivo", "realme", "автозапуск", "батарея", "batareya", "optimizatsiya"),
        ),

        // 3. Маршрут
        entry(
            SettingsPage.ROUTE,
            "Маршрут", "Marshrut",
            "Настройки", "Sozlamalar",
            listOf("маршрут", "навигация", "повороты", "варианты", "погода", "перевал", "marshrut", "navigatsiya", "burilish", "ob-havo", "dovon"),
        ),
        entry(
            SettingsPage.ROUTE,
            "Голосовые манёвры и альтернативы", "Ovozli burilishlar va muqobil yoʻllar",
            "Маршрут", "Marshrut",
            listOf("поворот", "голос", "варианты", "личные маршруты", "темп", "burilish", "variant"),
        ),
        entry(
            SettingsPage.ROUTE,
            "Погода дня и погода на дорогах", "Kunlik va yoʻllardagi ob-havo",
            "Маршрут", "Marshrut",
            listOf("погода", "гололёд", "туман", "перевал", "камчик", "ob-havo", "tuman", "muz", "qamchiq"),
        ),

        // 4. Карта и курсор
        entry(
            SettingsPage.MAP_AND_CURSOR,
            "Карта и курсор", "Xarita va kursor",
            "Настройки", "Sozlamalar",
            listOf("карта", "тема", "курсор", "машинка", "пробки", "здания", "3d", "зум", "xarita", "mavzu", "kursor", "tirbandlik", "binolar", "mashtab"),
        ),
        entry(
            SettingsPage.MAP_AND_CURSOR,
            "Тема оформления (авто / светлая / тёмная)", "Mavzu (avto / yorugʻ / qorongʻi)",
            "Карта и курсор", "Xarita va kursor",
            listOf("тема", "день", "ночь", "светлая", "тёмная", "солнце", "kun", "tun", "yorug", "qorongi"),
        ),
        entry(
            SettingsPage.MAP_AND_CURSOR,
            "Стиль курсора (8 вариантов)", "Kursor uslubi (8 xil)",
            "Карта и курсор", "Xarita va kursor",
            listOf("стрелка", "седан", "внедорожник", "кроссовер", "такси", "спорткар", "пикап", "мотоцикл", "strelka", "taksi", "mototsikl"),
        ),

        // 5. Оффлайн-карты
        entry(
            SettingsPage.OFFLINE_MAPS,
            "Оффлайн-карты", "Oflayn xaritalar",
            "Настройки", "Sozlamalar",
            listOf("офлайн", "оффлайн", "область", "регион", "скачать", "без интернета", "pmtiles", "ташкент", "самарканд", "oflayn", "viloyat", "yuklab olish", "internetsiz"),
        ),

        // 6. Мои места
        entry(
            SettingsPage.MY_PLACES,
            "Мои места", "Mening joylarim",
            "Настройки", "Sozlamalar",
            listOf("дом", "работа", "избранное", "адрес", "места", "uy", "ish", "tanlanganlar", "manzil"),
        ),

        // 7. Автомобиль
        entry(
            SettingsPage.VEHICLE,
            "Автомобиль", "Avtomobil",
            "Настройки", "Sozlamalar",
            listOf("машина", "авто", "топливо", "метан", "пропан", "бензин", "гибрид", "электро", "госномер", "то", "масло", "осаго", "avtomobil", "yoqilgi", "metan", "propan", "benzin", "elektr", "raqam", "moy"),
        ),
        entry(
            SettingsPage.VEHICLE,
            "Регламент ТО и обслуживание", "Texnik xizmat (TX) va eslatmalar",
            "Автомобиль", "Avtomobil",
            listOf("масло", "фильтр", "страховка", "осаго", "техосмотр", "регламент", "tx", "moy", "sugurta"),
        ),

        // 8. Близкие
        entry(
            SettingsPage.FAMILY_SHARE,
            "Близкие (отправка прибытия)", "Yaqinlar (yetib borish vaqti)",
            "Настройки", "Sozlamalar",
            listOf("близкие", "семья", "eta", "прибытие", "ссылка", "telegram", "мама", "жена", "yaqinlar", "oila", "havola", "kelish"),
        ),

        // 9. Обучение и подсказки
        entry(
            SettingsPage.LEARNING,
            "Обучение и подсказки", "Oʻrganish va maslahatlar",
            "Настройки", "Sozlamalar",
            listOf("тишина", "знакомые камеры", "треноги", "подсказки", "парковка", "выезд", "учится", "jimjitlik", "uchoyoq", "parkovka", "maslahat"),
        ),

        // 10. История и резервная копия
        entry(
            SettingsPage.HISTORY_BACKUP,
            "История и резервная копия", "Tarix va zaxira nusxa",
            "Настройки", "Sozlamalar",
            listOf("история", "копия", "бэкап", "экспорт", "импорт", "json", "ios", "перенос", "стереть", "удалить", "tarix", "nusxa", "eksport", "import", "ochirish"),
        ),

        // 11. Приватность
        entry(
            SettingsPage.PRIVACY,
            "Приватность", "Maxfiylik",
            "Настройки", "Sozlamalar",
            listOf("приватность", "конфиденциальность", "статистика", "пробки", "блокировка", "политика", "maxfiylik", "statistika", "tirbandlik", "siyosat"),
        ),

        // 12. Язык
        entry(
            SettingsPage.LANGUAGE,
            "Язык · Til", "Til · Язык",
            "Настройки", "Sozlamalar",
            listOf("язык", "русский", "узбекский", "системный", "til", "ozbek", "rus", "tizim"),
        ),

        // 13. Уведомления
        entry(
            SettingsPage.NOTIFICATIONS,
            "Уведомления", "Bildirishnomalar",
            "Настройки", "Sozlamalar",
            listOf("уведомления", "каналы", "шторка", "часы", "wear", "bildirishnoma", "kanallar"),
        ),

        // 14. Разрешения
        entry(
            SettingsPage.PERMISSIONS,
            "Разрешения", "Ruxsatlar",
            "Настройки", "Sozlamalar",
            listOf("разрешения", "геолокация", "gps", "всегда", "движение", "bluetooth", "батарея", "ruxsatlar", "geolokatsiya", "harakat", "batareya"),
        ),

        // 15. Помощь и FAQ
        entry(
            SettingsPage.HELP_FAQ,
            "Помощь и FAQ", "Yordam va savollar",
            "Настройки", "Sozlamalar",
            listOf("помощь", "вопросы", "faq", "брв", "штрафы", "яндекс", "офлайн", "yordam", "savol", "bhm", "jarima"),
        ),

        // 16. Обратная связь
        entry(
            SettingsPage.FEEDBACK,
            "Обратная связь", "Fikr-mulohaza",
            "Настройки", "Sozlamalar",
            listOf("обратная связь", "написать", "разработчик", "ошибка", "баг", "предложение", "fikr", "xato", "yozish", "taklif"),
        ),

        // 17. О приложении
        entry(
            SettingsPage.ABOUT,
            "О приложении", "Ilova haqida",
            "Настройки", "Sozlamalar",
            listOf("версия", "база камер", "обновления", "скрытые камеры", "лицензии", "maplibre", "osm", "versiya", "baza", "yangilash", "yashirin", "litsenziya"),
        ),
        entry(
            SettingsPage.ABOUT,
            "Скрытые камеры и обновление базы", "Yashirin kameralar va bazani yangilash",
            "О приложении", "Ilova haqida",
            listOf("скрытые", "вернуть", "обновить базу", "ota", "yashirin", "qaytarish", "yangilash"),
        ),
        entry(
            SettingsPage.ABOUT,
            "Лицензии открытого ПО", "Ochiq kodli litsenziyalar",
            "О приложении", "Ilova haqida",
            listOf("лицензии", "maplibre", "noto", "osm", "open source", "litsenziya"),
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
    ) = SettingsSearchEntry(page, titleRu, titleUz, sectionRu, sectionUz, keywords)
}

/** Ключи DataStore из `AppSettings.kt` для переключателей без отдельных сеттеров. */
internal object SettingsPrefKeys {
    val ROUTE_ALTS = booleanPreferencesKey("route_alts")
    val PERSONAL_ROUTES = booleanPreferencesKey("personal_routes")
    val PERSONAL_PACE = booleanPreferencesKey("personal_pace")
    val WEATHER_TODAY = booleanPreferencesKey("weather_today")
    val ROAD_WEATHER = booleanPreferencesKey("road_weather")
    val NEXT_CAM_PANEL = booleanPreferencesKey("next_cam_panel")
    val SMART_SILENCE = booleanPreferencesKey("smart_silence")
    val TRIPOD_HOTSPOTS = booleanPreferencesKey("tripod_hotspots")
    val DEST_SUGGESTIONS = booleanPreferencesKey("dest_suggestions")
    val COMMUTE_LEARNING = booleanPreferencesKey("commute_learning")
    val DEPARTURE_REMINDERS = booleanPreferencesKey("departure_reminders")
    val PARKED_CAR = booleanPreferencesKey("parked_car")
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

internal data class PermissionSnapshot(
    val fineLocation: Boolean,
    val backgroundLocation: Boolean,
    val notifications: Boolean,
    val activityRecognition: Boolean,
    val bluetoothConnect: Boolean,
    val batteryExempt: Boolean,
) {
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
 * Главный экран настроек RadarMap: поиск по всем 17 разделам (RU/UZ) и стек подстраниц.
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
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val appState by settings.state.collectAsState()
    val trips by tripStore.history.collectAsState()
    val familyRecipients by userStore.familyRecipients.collectAsState()
    val userPlaces by userStore.places.collectAsState()
    val catalog by offlineRegionService.catalog.collectAsState()

    val isUz = resolveIsUzbek(appState.language)
    var searchQuery by remember { mutableStateOf("") }
    var pageStack by remember { mutableStateOf<List<SettingsPage>>(emptyList()) }
    var resumeTick by remember { mutableIntStateOf(0) }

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

    val navigateTo: (SettingsPage) -> Unit = { page ->
        pageStack = pageStack + page
    }
    val navigateBack: () -> Unit = {
        if (pageStack.isNotEmpty()) {
            pageStack = pageStack.dropLast(1)
        } else {
            onClose()
        }
    }

    BackHandler(enabled = pageStack.isNotEmpty()) {
        pageStack = pageStack.dropLast(1)
    }

    val activePage = pageStack.lastOrNull()
    if (activePage != null) {
        SettingsSubPageRouter(
            page = activePage,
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
            onOpenPlacePicker = onOpenPlacePicker,
            onBack = navigateBack,
        )
        return
    }

    // --- Корневой экран настроек с поиском и 4 группами (17 разделов) ---
    val colors = LocalRadarColors.current
    val appVersion = remember { resolveAppVersionName(context) }

    val alertsSummary = remember(appState, isUz) { formatAlertsSummary(appState, isUz) }
    val tripSummary = remember(appState.tripStartMode, isUz) { tripStartModeLabel(appState.tripStartMode, isUz) }
    val mapSummary = remember(appState.mapAppearance, isUz) { mapAppearanceLabel(appState.mapAppearance, isUz) }
    val offlineSummary = remember(catalog, isUz) {
        val cat = catalog ?: return@remember null
        val downloaded = cat.regions.filter { offlineRegionService.isRegionDownloaded(it, cat.version) }
        if (downloaded.isEmpty()) null
        else if (isUz) "${downloaded.size} ta" else "${downloaded.size} обл."
    }
    val placesSummary = remember(appState.homePlace, appState.workPlace, userPlaces, isUz) {
        val hasHome = appState.homePlace != null || userPlaces.any { it.kind == UserPlacesAndCarStore.KIND_HOME }
        val hasWork = appState.workPlace != null || userPlaces.any { it.kind == UserPlacesAndCarStore.KIND_WORK }
        when {
            hasHome && hasWork -> if (isUz) "belgilangan" else "заданы"
            hasHome -> if (isUz) "faqat uy" else "только дом"
            hasWork -> if (isUz) "faqat ish" else "только работа"
            else -> if (isUz) "belgilanmagan" else "не заданы"
        }
    }
    val vehicleSummary = remember(appState.vehicleEnergy, isUz) { vehicleEnergyLabel(appState.vehicleEnergy, isUz) }
    val familySummary = remember(familyRecipients, isUz) {
        if (familyRecipients.isEmpty()) null
        else if (isUz) "${familyRecipients.size} kishi" else "${familyRecipients.size} чел."
    }
    val historySummary = remember(trips.size, isUz) {
        if (trips.isEmpty()) null
        else if (isUz) "${trips.size} safar" else "${trips.size} поездок"
    }
    val languageSummary = remember(appState.language, isUz) { languageLabel(appState.language, isUz) }
    val notificationsSummary = remember(permSnap.notifications, isUz) {
        if (permSnap.notifications) {
            if (isUz) "Yoqilgan" else "Включены"
        } else {
            if (isUz) "Oʻchirilgan" else "Выключены"
        }
    }

    val searchResults = remember(searchQuery) { SettingsSearchIndex.filter(searchQuery) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        SheetHeader(
            title = if (isUz) "Sozlamalar" else "Настройки",
            onClose = onClose,
        )

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = {
                Text(
                    text = if (isUz) "Sozlamalardan qidirish…" else "Поиск в настройках…",
                    color = colors.textTertiary,
                )
            },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = colors.surface,
                unfocusedContainerColor = colors.surface,
                focusedBorderColor = colors.accent,
                unfocusedBorderColor = colors.hairline,
                focusedTextColor = colors.textPrimary,
                unfocusedTextColor = colors.textPrimary,
            ),
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    Text(
                        text = "✕",
                        color = colors.textSecondary,
                        modifier = Modifier
                            .clickable { searchQuery = "" }
                            .padding(10.dp),
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(12.dp))

        if (searchQuery.isNotBlank()) {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                if (searchResults.isEmpty()) {
                    item("no_results") {
                        SolidPanel(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = if (isUz) "Hech narsa topilmadi" else "Ничего не найдено",
                                style = RadarTypography.bodyMedium,
                                color = colors.textPrimary,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = if (isUz) "Boshqa soʻz bilan urinib koʻring." else "Попробуйте другое слово.",
                                style = RadarTypography.caption,
                                color = colors.textSecondary,
                            )
                        }
                    }
                } else {
                    items(searchResults, key = { "${it.page.name}_${it.titleRu}" }) { hit ->
                        Surface(
                            onClick = { navigateTo(hit.page) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = colors.surface,
                            border = BorderStroke(1.dp, colors.hairline),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 56.dp)
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = hit.title(isUz),
                                        style = RadarTypography.bodyMedium,
                                        color = colors.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = hit.section(isUz),
                                        style = RadarTypography.caption,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Text("›", fontSize = 20.sp, color = colors.textTertiary)
                            }
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                // Предупреждение о недостающих разрешениях (первой строкой, как в iOS)
                if (!permSnap.essentialOk) {
                    item("perm_attention") {
                        Surface(
                            onClick = { navigateTo(SettingsPage.PERMISSIONS) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = colors.surface,
                            border = BorderStroke(1.5.dp, colors.warning),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 56.dp)
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadarGlyphIcon(glyph = "shield", tint = colors.warning, size = 22.dp)
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (isUz) "Ruxsatlar eʼtibor talab qiladi" else "Разрешения требуют внимания",
                                        style = RadarTypography.bodyMedium,
                                        color = colors.warning,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        text = if (isUz) "Fonda kameralar ishlashi uchun tekshiring"
                                        else "Проверьте GPS, уведомления и батарею",
                                        style = RadarTypography.caption,
                                        color = colors.textSecondary,
                                    )
                                }
                                Text("›", fontSize = 20.sp, color = colors.warning)
                            }
                        }
                    }
                }

                // Группа 1: В дороге (1–5)
                item("group_road") {
                    SettingsGroupCard(title = if (isUz) "YOʻLDA" else "В ДОРОГЕ") {
                        SettingsRow(
                            title = if (isUz) "Kameralar va ovoz" else "Камеры и звук",
                            trailingValue = alertsSummary,
                            onClick = { navigateTo(SettingsPage.CAMERAS_AND_SOUND) },
                        )
                        SettingsRowDivider()
                        SettingsRow(
                            title = if (isUz) "Safar va mashina" else "Поездка и машина",
                            trailingValue = tripSummary,
                            onClick = { navigateTo(SettingsPage.TRIP_AND_CAR) },
                        )
                        SettingsRowDivider()
                        SettingsRow(
                            title = if (isUz) "Marshrut" else "Маршрут",
                            trailingValue = if (appState.routeVoiceEnabled) {
                                if (isUz) "Ovoz yoqilgan" else "Голос вкл."
                            } else {
                                if (isUz) "Ovozsiz" else "Без голоса"
                            },
                            onClick = { navigateTo(SettingsPage.ROUTE) },
                        )
                        SettingsRowDivider()
                        SettingsRow(
                            title = if (isUz) "Xarita va kursor" else "Карта и курсор",
                            trailingValue = mapSummary,
                            onClick = { navigateTo(SettingsPage.MAP_AND_CURSOR) },
                        )
                        SettingsRowDivider()
                        SettingsRow(
                            title = if (isUz) "Oflayn xaritalar" else "Оффлайн-карты",
                            trailingValue = offlineSummary,
                            onClick = { navigateTo(SettingsPage.OFFLINE_MAPS) },
                        )
                    }
                }

                // Группа 2: Моё (6–9)
                item("group_mine") {
                    SettingsGroupCard(title = if (isUz) "MENING" else "МОЁ") {
                        SettingsRow(
                            title = if (isUz) "Mening joylarim" else "Мои места",
                            trailingValue = placesSummary,
                            onClick = { navigateTo(SettingsPage.MY_PLACES) },
                        )
                        SettingsRowDivider()
                        SettingsRow(
                            title = if (isUz) "Avtomobil" else "Автомобиль",
                            trailingValue = vehicleSummary,
                            onClick = { navigateTo(SettingsPage.VEHICLE) },
                        )
                        SettingsRowDivider()
                        SettingsRow(
                            title = if (isUz) "Yaqinlar (yetib borish)" else "Близкие (Family Share)",
                            trailingValue = familySummary,
                            onClick = { navigateTo(SettingsPage.FAMILY_SHARE) },
                        )
                        SettingsRowDivider()
                        SettingsRow(
                            title = if (isUz) "Oʻrganish va maslahatlar" else "Обучение и подсказки",
                            onClick = { navigateTo(SettingsPage.LEARNING) },
                        )
                    }
                }

                // Группа 3: Данные и приватность (10–11)
                item("group_data") {
                    SettingsGroupCard(title = if (isUz) "MAʼLUMOTLAR VA MAXFIYLIK" else "ДАННЫЕ И ПРИВАТНОСТЬ") {
                        SettingsRow(
                            title = if (isUz) "Tarix va zaxira nusxa" else "История и резервная копия",
                            trailingValue = historySummary,
                            onClick = { navigateTo(SettingsPage.HISTORY_BACKUP) },
                        )
                        SettingsRowDivider()
                        SettingsRow(
                            title = if (isUz) "Maxfiylik" else "Приватность",
                            onClick = { navigateTo(SettingsPage.PRIVACY) },
                        )
                    }
                }

                // Группа 4: Приложение (12–17)
                item("group_app") {
                    SettingsGroupCard(title = if (isUz) "ILOVA" else "ПРИЛОЖЕНИЕ") {
                        SettingsRow(
                            title = "Язык · Til",
                            trailingValue = languageSummary,
                            onClick = { navigateTo(SettingsPage.LANGUAGE) },
                        )
                        SettingsRowDivider()
                        SettingsRow(
                            title = if (isUz) "Bildirishnomalar" else "Уведомления",
                            trailingValue = notificationsSummary,
                            onClick = { navigateTo(SettingsPage.NOTIFICATIONS) },
                        )
                        SettingsRowDivider()
                        SettingsRow(
                            title = if (isUz) "Ruxsatlar" else "Разрешения",
                            trailingValue = if (permSnap.essentialOk) {
                                if (isUz) "Hammasi yoqilgan" else "Всё включено"
                            } else {
                                if (isUz) "Tekshiring" else "Нужно внимание"
                            },
                            onClick = { navigateTo(SettingsPage.PERMISSIONS) },
                        )
                        SettingsRowDivider()
                        SettingsRow(
                            title = if (isUz) "Yordam va FAQ" else "Помощь и FAQ",
                            onClick = { navigateTo(SettingsPage.HELP_FAQ) },
                        )
                        SettingsRowDivider()
                        SettingsRow(
                            title = if (isUz) "Fikr-mulohaza" else "Обратная связь",
                            onClick = { navigateTo(SettingsPage.FEEDBACK) },
                        )
                        SettingsRowDivider()
                        SettingsRow(
                            title = if (isUz) "Ilova haqida" else "О приложении",
                            trailingValue = appVersion,
                            onClick = { navigateTo(SettingsPage.ABOUT) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsGroupCard(
    title: String? = null,
    content: @Composable () -> Unit,
) {
    val colors = LocalRadarColors.current
    Column(modifier = Modifier.fillMaxWidth()) {
        if (!title.isNullOrBlank()) {
            Text(
                text = title,
                style = RadarTypography.caption,
                color = colors.textSecondary,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 8.dp, bottom = 6.dp),
            )
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = colors.surface,
            border = BorderStroke(1.dp, colors.hairline),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
internal fun SettingsRowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        thickness = 1.dp,
        color = LocalRadarColors.current.hairline,
    )
}

private fun formatAlertsSummary(state: AppSettingsState, isUz: Boolean): String {
    if (!state.soundEnabled) return if (isUz) "Ovozsiz" else "Без звука"
    val mode = when (state.alertMode) {
        AlertMode.AUTO -> if (isUz) "Avto" else "Авто"
        AlertMode.CITY -> if (isUz) "Shahar" else "Город"
        AlertMode.HIGHWAY -> if (isUz) "Trassa" else "Трасса"
    }
    if (!state.speedLimitsEnabled) return mode
    val tol = if (state.overspeedToleranceKmh == 0) {
        if (isUz) "0 km/s" else "0 км/ч"
    } else {
        if (isUz) "+${state.overspeedToleranceKmh} km/s" else "+${state.overspeedToleranceKmh} км/ч"
    }
    return "$mode · $tol"
}

internal fun tripStartModeLabel(mode: TripStartMode, isUz: Boolean): String = when (mode) {
    TripStartMode.SMART -> if (isUz) "Aqlli" else "Умный"
    TripStartMode.AUTO -> if (isUz) "Avto" else "Авто"
    TripStartMode.CAR_ONLY -> if (isUz) "Faqat mashinada" else "Только в машине"
    TripStartMode.MANUAL -> if (isUz) "Qoʻlda" else "Вручную"
}

internal fun mapAppearanceLabel(appearance: MapAppearance, isUz: Boolean): String = when (appearance) {
    MapAppearance.AUTO -> if (isUz) "Quyosh boʻyicha" else "По солнцу"
    MapAppearance.LIGHT -> if (isUz) "Yorugʻ" else "Светлая"
    MapAppearance.DARK -> if (isUz) "Qorongʻi" else "Тёмная"
}

internal fun vehicleEnergyLabel(energy: VehicleEnergy, isUz: Boolean): String = when (energy) {
    VehicleEnergy.FUEL -> if (isUz) "Benzin / dizel" else "Бензин / дизель"
    VehicleEnergy.CNG -> if (isUz) "Metan (AGTKSh)" else "Метан (АГНКС)"
    VehicleEnergy.LPG -> if (isUz) "Propan" else "Пропан"
    VehicleEnergy.HEV -> if (isUz) "Gibrid (HEV)" else "Гибрид (HEV)"
    VehicleEnergy.HYBRID -> if (isUz) "Plagin-gibrid" else "Плагин-гибрид"
    VehicleEnergy.ELECTRIC -> if (isUz) "Elektromobil" else "Электромобиль"
}

internal fun languageLabel(lang: AppLanguage, isUz: Boolean): String = when (lang) {
    AppLanguage.SYSTEM -> if (isUz) "Tizim tili" else "Как в системе"
    AppLanguage.RU -> "Русский"
    AppLanguage.UZ -> "Oʻzbekcha"
}
