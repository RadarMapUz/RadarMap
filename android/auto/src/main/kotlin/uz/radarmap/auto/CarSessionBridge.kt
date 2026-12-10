package uz.radarmap.auto

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.car.app.CarContext
import androidx.car.app.model.Distance
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.AppSettingsState
import uz.radarmap.data.CameraStore
import uz.radarmap.data.MapAppearance
import uz.radarmap.data.TripStore
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.CarCameraCue
import uz.radarmap.domain.EnforcedLimit
import uz.radarmap.domain.FineSchedule
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.ReportDraft
import uz.radarmap.domain.ReportWords
import uz.radarmap.domain.Sun
import uz.radarmap.domain.TripRecord
import uz.radarmap.domain.VoiceLanguage
import uz.radarmap.location.LocationEngine
import uz.radarmap.network.CngService
import uz.radarmap.network.HotspotService
import uz.radarmap.network.NetworkMonitor
import uz.radarmap.network.OfflineRegionService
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
    val offlineRegionService: OfflineRegionService? get() = null
    val networkMonitor: NetworkMonitor? get() = null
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
        if (!connected) {
            CarThemeSource.reset()
        }
    }

    fun resolveEnvironment(context: Context): CarEnvironmentAccess? =
        context.applicationContext as? CarEnvironmentAccess
}

/**
 * День или ночь на экране машины в режиме `MapAppearance.AUTO` (1:1 с `CarDaylight.swift`):
 * основа — солнце ([Sun.isDaytime]); сигнал головного устройства (`carContext.isDarkMode`)
 * переопределяет тему ТОЛЬКО если он реально переключился посреди подключения (фары / тоннель).
 * Постоянно тёмный сигнал при подключении солнце не перебивает.
 */
class CarDaylight(initialCarDark: Boolean? = null) {

    data class Decision(
        val day: Boolean,
        val reason: String,
    )

    private var lastCarDark: Boolean? = initialCarDark
    private var lastSunDay: Boolean? = null
    private var carOverrideDay: Boolean? = null

    fun decide(appearance: MapAppearance, sunDay: Boolean, carDark: Boolean?): Decision {
        val sunChanged = lastSunDay != null && lastSunDay != sunDay
        lastSunDay = sunDay
        if (sunChanged) carOverrideDay = null

        if (carDark != null) {
            val prev = lastCarDark
            if (prev != null && prev != carDark) {
                carOverrideDay = !carDark
            }
            lastCarDark = carDark
        }

        return when (appearance) {
            MapAppearance.DARK -> {
                carOverrideDay = null
                Decision(day = false, reason = "manual dark")
            }
            MapAppearance.LIGHT -> {
                carOverrideDay = null
                Decision(day = true, reason = "manual light")
            }
            MapAppearance.AUTO -> {
                val override = carOverrideDay
                if (override != null) {
                    Decision(day = override, reason = "head unit switched theme")
                } else {
                    Decision(day = sunDay, reason = "sun")
                }
            }
        }
    }
}

/**
 * Единый источник темы Android Auto на всё подключение (зеркало `CarThemeSource` в `CarDaylight.swift`):
 * синхронизирует `CarSurfaceRenderer` и вторичные экраны, не позволяя постоянному тёмному
 * флагу головного устройства перебить дневное солнце в режиме `AUTO`.
 */
object CarThemeSource {
    private val lock = Any()
    private var state = CarDaylight()
    private var carDark: Boolean? = null
    private var lastDecision: CarDaylight.Decision? = null

    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    fun connect(initialCarDark: Boolean?) {
        synchronized(lock) {
            state = CarDaylight(initialCarDark)
            carDark = initialCarDark
            lastDecision = null
        }
    }

    fun signal(dark: Boolean?) {
        synchronized(lock) {
            carDark = dark
        }
    }

    fun decide(appearance: MapAppearance, sunDay: Boolean): CarDaylight.Decision {
        val decision: CarDaylight.Decision
        val changed: Boolean
        synchronized(lock) {
            decision = state.decide(appearance = appearance, sunDay = sunDay, carDark = carDark)
            changed = decision != lastDecision
            if (changed) {
                lastDecision = decision
            }
        }
        if (changed) {
            _revision.value = _revision.value + 1
        }
        return decision
    }

    fun isDark(
        carContext: CarContext,
        settings: AppSettingsState?,
        coordinate: GeoPoint?,
        nowEpochSec: Double = System.currentTimeMillis() / 1000.0,
    ): Boolean {
        val appearance = settings?.mapAppearance ?: MapAppearance.AUTO
        val sunDay = Sun.isDaytime(coordinate ?: AppConfig.MAP_FALLBACK_CENTER, nowEpochSec)
        signal(carContext.isDarkMode)
        return !decide(appearance = appearance, sunDay = sunDay).day
    }

    fun reset() {
        synchronized(lock) {
            state = CarDaylight()
            carDark = null
            lastDecision = null
        }
        _revision.value = _revision.value + 1
    }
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

    fun isUz(settings: AppSettingsState?): Boolean = languageCode(settings) == "uz"

    fun voiceLanguage(settings: AppSettingsState?): VoiceLanguage =
        if (isUz(settings)) VoiceLanguage.UZ else VoiceLanguage.RU

    /** Единица скорости в локали приложения (`км/ч` RU / `km/soat` UZ, §4.3). */
    fun speedUnit(languageCode: String): String =
        if (RadarFormatting.isUzbek(languageCode)) "km/soat" else "км/ч"

    /** Остаток времени и расстояния строго в локали приложения (`24 мин · 18 км` RU / `24 daq · 18 km` UZ). */
    fun remainingSummary(
        remainingSeconds: Double,
        remainingMeters: Double,
        languageCode: String,
    ): String = "${RadarFormatting.duration(remainingSeconds, languageCode)} · ${RadarFormatting.distance(remainingMeters, languageCode)}"

    /** Прибытие временем первым, остатком вторым (`11:46 · 24 мин · 18 км` RU / `11:46 · 24 daq · 18 km` UZ). */
    fun arrivalSummary(
        arrivalEpochSec: Double,
        remainingSeconds: Double,
        remainingMeters: Double,
        languageCode: String,
    ): String = "${RadarFormatting.clockTime(arrivalEpochSec)} · ${remainingSummary(remainingSeconds, remainingMeters, languageCode)}"

    fun reportCountdownTitle(secondsLeft: Int, settings: AppSettingsState?): String {
        val lang = voiceLanguage(settings)
        val sec = max(1, secondsLeft)
        val kindTitle = ReportWords.title(ReportDraft.DEFAULT_KIND, lang)
        return if (lang == VoiceLanguage.UZ) "$kindTitle · $sec s" else "$kindTitle · $sec с"
    }

    fun reportNoticeSubtitle(settings: AppSettingsState?): String =
        if (isUz(settings)) "Belgi yuborilmadi" else "Отметка не ушла"

    fun dismissLabel(settings: AppSettingsState?): String =
        if (isUz(settings)) "Yopish" else "Скрыть"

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

    /**
     * Решение о показе приближающейся камеры в машине (зеркало `CarPlayCameraCue.decide` 09.12):
     * для «своей» камеры (`familiar == true`) подавляем баннер и подпись расстояния,
     * но СОХРАНЯЕМ тревожный облик на карте (`mapAlertId = cameraId`) и зону замера на линии.
     */
    fun cameraCue(cameraId: Int?, approaching: Boolean, familiar: Boolean): CarCameraCue.Cue {
        if (!approaching || cameraId == null) return CarCameraCue.Cue.NONE
        return CarCameraCue.Cue(
            showBanner = !familiar,
            mapAlertId = cameraId,
            showDistanceLabel = !familiar,
        )
    }

    /**
     * «Свои» камеры по истории поездок (зеркало `CameraFamiliarity.swift`):
     * камера становится своей при >= 6 спокойных проездах и 0 штрафуемых превышениях за 30 дней.
     */
    fun familiarCameraIds(
        history: List<TripRecord>,
        smartSilenceEnabled: Boolean,
        nowEpochSec: Double = System.currentTimeMillis() / 1000.0,
    ): Set<Int> {
        if (!smartSilenceEnabled || history.isEmpty()) return emptySet()
        val since = nowEpochSec - FAMILIAR_WINDOW_DAYS * 86_400.0
        val calmCounts = HashMap<Int, Int>()
        val violated = HashSet<Int>()

        for (record in history) {
            if (record.endedAtEpochSec < since) continue
            for (pass in record.passed) {
                if (pass.dateEpochSec < since) continue
                val enforced = EnforcedLimit.applied(pass.limitKmh)
                val over = enforced?.let { pass.speedKmh - it.toDouble() }
                if (over != null && over > FineSchedule.TOLERANCE_KMH) {
                    violated.add(pass.cameraId)
                } else {
                    calmCounts[pass.cameraId] = (calmCounts[pass.cameraId] ?: 0) + 1
                }
            }
        }
        val out = HashSet<Int>()
        for ((id, count) in calmCounts) {
            if (count >= FAMILIAR_MIN_PASSES && id !in violated) {
                out.add(id)
            }
        }
        return out
    }

    fun offerDestinationQuestion(isWork: Boolean, settings: AppSettingsState?): String {
        val isUz = languageCode(settings) == "uz"
        return if (isWork) {
            if (isUz) "Ishga boramizmi?" else "На работу?"
        } else {
            if (isUz) "Uyga boramizmi?" else "Домой?"
        }
    }

    fun offerEtaSubtitle(minutes: Int, settings: AppSettingsState?): String {
        val safeMin = max(1, minutes)
        return if (languageCode(settings) == "uz") {
            "Odatda ~$safeMin daq"
        } else {
            "Обычно ~$safeMin мин"
        }
    }

    private const val FAMILIAR_MIN_PASSES = 6
    private const val FAMILIAR_WINDOW_DAYS = 30
}
