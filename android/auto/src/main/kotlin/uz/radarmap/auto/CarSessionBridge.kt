package uz.radarmap.auto

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.car.app.model.Distance
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.AppSettingsState
import uz.radarmap.data.CameraStore
import uz.radarmap.data.TripStore
import uz.radarmap.location.LocationEngine
import uz.radarmap.network.CngService
import uz.radarmap.network.HotspotService
import uz.radarmap.network.SearchIndexStore
import uz.radarmap.network.TileReleaseStore
import uz.radarmap.network.TrafficService
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.round

/**
 * Контракт доступа к общим сервисам приложения из модуля `:auto`.
 * Реализуется классом `RadarMapApplication` в `:app` для исключения циклических зависимостей.
 */
interface CarEnvironmentAccess {
    val locationEngine: LocationEngine
    val cameraStore: CameraStore
    val settings: AppSettings
    val tripStore: TripStore
    val searchIndexStore: SearchIndexStore
    val tileReleaseStore: TileReleaseStore
    val trafficService: TrafficService
    val cngService: CngService
    val hotspotService: HotspotService
}

/**
 * Мост состояния подключения Android Auto между `RadarCarAppService` (`:auto`)
 * и основным приложением (`:app` / `LocationEngine`).
 */
object CarSessionBridge {
    private val _isCarConnected = MutableStateFlow(false)
    val isCarConnected: StateFlow<Boolean> = _isCarConnected.asStateFlow()

    fun setCarConnected(connected: Boolean) {
        _isCarConnected.value = connected
    }

    fun resolveEnvironment(context: Context): CarEnvironmentAccess? =
        context.applicationContext as? CarEnvironmentAccess
}

/** Вспомогательное локализованное форматирование для шаблонов Android Auto (RU/UZ). */
internal object CarUiSupport {
    private const val METERS_TO_KM_THRESHOLD = 1000.0
    private const val KM_DECIMAL_THRESHOLD = 100.0
    private const val METER_ROUND_STEP = 10.0
    private const val MIN_NONZERO_KM = 0.1

    private val localizedResourcesCache = ConcurrentHashMap<String, Resources>()

    fun languageCode(settings: AppSettingsState?): String = when (settings?.language) {
        AppLanguage.UZ -> "uz"
        AppLanguage.RU -> "ru"
        AppLanguage.SYSTEM, null -> {
            if (Locale.getDefault().language.startsWith("uz", ignoreCase = true)) "uz" else "ru"
        }
    }

    fun localizedResources(context: Context, settings: AppSettingsState?): Resources {
        val targetLang = when (settings?.language) {
            AppLanguage.RU -> "ru"
            AppLanguage.UZ -> "uz"
            AppLanguage.SYSTEM, null -> return context.resources
        }
        localizedResourcesCache[targetLang]?.let { return it }
        val appCtx = context.applicationContext ?: context
        val config = Configuration(appCtx.resources.configuration)
        config.setLocale(Locale(targetLang))
        val created = appCtx.createConfigurationContext(config).resources
        return localizedResourcesCache.putIfAbsent(targetLang, created) ?: created
    }

    fun string(
        context: Context,
        settings: AppSettingsState?,
        @StringRes resId: Int,
        vararg args: Any,
    ): String {
        val res = localizedResources(context, settings)
        return if (args.isEmpty()) res.getString(resId) else res.getString(resId, *args)
    }

    /**
     * Переводит дистанцию в метрах в `androidx.car.app.model.Distance` с шагом 10 м до 1 км,
     * десятыми километра до 100 км и целыми километрами дальше (зеркало `CarPlayGuidanceMapping`).
     */
    fun toCarDistance(meters: Double): Distance {
        val safe = if (meters.isFinite()) max(0.0, meters) else 0.0
        val roundedTens = round(safe / METER_ROUND_STEP) * METER_ROUND_STEP
        if (roundedTens < METERS_TO_KM_THRESHOLD) {
            return Distance.create(roundedTens, Distance.UNIT_METERS)
        }
        val km = safe / METERS_TO_KM_THRESHOLD
        return if (km >= KM_DECIMAL_THRESHOLD) {
            Distance.create(round(km), Distance.UNIT_KILOMETERS)
        } else {
            val oneDecimal = max(MIN_NONZERO_KM, round(km * 10.0) / 10.0)
            Distance.create(oneDecimal, Distance.UNIT_KILOMETERS_P1)
        }
    }
}
