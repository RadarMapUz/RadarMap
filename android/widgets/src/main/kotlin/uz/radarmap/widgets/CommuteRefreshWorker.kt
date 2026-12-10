package uz.radarmap.widgets

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.updateAll
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import uz.radarmap.data.TripStore
import uz.radarmap.data.UserPlacesAndCarStore
import uz.radarmap.domain.CommuteStats
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.location.HeadlessRuntimeProvider
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/** Снимок прогноза дороги «На работу / Домой» для виджета главного экрана. */
data class CommuteSnapshot(
    val direction: String,          // "to_work" | "to_home"
    val medianSeconds: Double?,     // медианное время в пути, сек (null если нет данных)
    val sampleCount: Int,           // число поездок в выборке
    val typicalDepartureMinute: Int?,
    val hasHomeAndWork: Boolean,
    val updatedAtEpochSec: Long,
) {
    val isToWork: Boolean get() = direction == DIR_TO_WORK

    companion object {
        const val DIR_TO_WORK = "to_work"
        const val DIR_TO_HOME = "to_home"
    }
}

/** Лёгкий SharedPreferences-кэш последнего расчёта дороги на работу/домой. */
internal object CommuteCache {
    private const val PREFS = "radarmap_commute_widget_cache"
    private const val K_DIR = "dir"
    private const val K_MEDIAN = "median_sec"
    private const val K_SAMPLES = "samples"
    private const val K_DEP_MIN = "dep_min"
    private const val K_HAS_PLACES = "has_places"
    private const val K_UPDATED = "updated_sec"

    fun save(context: Context, snap: CommuteSnapshot) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(K_DIR, snap.direction)
            .putFloat(K_MEDIAN, (snap.medianSeconds ?: -1.0).toFloat())
            .putInt(K_SAMPLES, snap.sampleCount)
            .putInt(K_DEP_MIN, snap.typicalDepartureMinute ?: -1)
            .putBoolean(K_HAS_PLACES, snap.hasHomeAndWork)
            .putLong(K_UPDATED, snap.updatedAtEpochSec)
            .apply()
    }

    fun load(context: Context): CommuteSnapshot? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val updated = prefs.getLong(K_UPDATED, 0L)
        if (updated == 0L) return null
        val medianRaw = prefs.getFloat(K_MEDIAN, -1f).toDouble()
        val depRaw = prefs.getInt(K_DEP_MIN, -1)
        return CommuteSnapshot(
            direction = prefs.getString(K_DIR, CommuteSnapshot.DIR_TO_WORK) ?: CommuteSnapshot.DIR_TO_WORK,
            medianSeconds = if (medianRaw > 0.0) medianRaw else null,
            sampleCount = prefs.getInt(K_SAMPLES, 0),
            typicalDepartureMinute = if (depRaw in 0 until 24 * 60) depRaw else null,
            hasHomeAndWork = prefs.getBoolean(K_HAS_PLACES, false),
            updatedAtEpochSec = updated,
        )
    }
}

/**
 * Фоновый WorkManager-воркер, периодически пересчитывающий прогноз дороги
 * «На работу / Домой» и обновляющий Glance-виджеты RadarMap.
 */
class CommuteRefreshWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val snapshot = computeCommuteSnapshot(applicationContext)
        CommuteCache.save(applicationContext, snapshot)

        runCatching { StartTripWidget().updateAll(applicationContext) }
        runCatching { RadarCommuteWidget().updateAll(applicationContext) }
        runCatching { RadarStatsWidget().updateAll(applicationContext) }
        return Result.success()
    }

    companion object {
        const val WORK_NAME = "radarmap_commute_widget_refresh"
        private const val REFRESH_INTERVAL_MINUTES = 30L
        private const val AFTERNOON_SWITCH_HOUR = 14
        private const val ESTIMATE_AVG_CITY_SPEED_MPS = 9.0 // ~32.4 км/ч средняя скорость по городу
        private const val ROUTE_DETOUR_FACTOR = 1.28

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<CommuteRefreshWorker>(
                REFRESH_INTERVAL_MINUTES,
                TimeUnit.MINUTES,
            ).build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        /**
         * Планирует периодическое обновление только если на рабочем столе установлен хотя бы один
         * виджет (`RadarCommuteWidget` или `RadarStatsWidget`). Выполняется на `Dispatchers.IO`.
         */
        suspend fun scheduleIfWidgetInstalled(context: Context) = withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            val manager = GlanceAppWidgetManager(appContext)
            val hasCommuteWidget = runCatching {
                manager.getGlanceIds(RadarCommuteWidget::class.java).isNotEmpty()
            }.getOrDefault(false)
            val hasStatsWidget = runCatching {
                manager.getGlanceIds(RadarStatsWidget::class.java).isNotEmpty()
            }.getOrDefault(false)
            if (hasCommuteWidget || hasStatsWidget) {
                schedule(appContext)
            } else {
                runCatching { WorkManager.getInstance(appContext).cancelUniqueWork(WORK_NAME) }
            }
        }

        fun refreshNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<CommuteRefreshWorker>().build()
            WorkManager.getInstance(context.applicationContext).enqueue(request)
        }

        suspend fun computeCommuteSnapshot(context: Context): CommuteSnapshot {
            val nowSec = System.currentTimeMillis() / 1000L
            val hour = ZonedDateTime.now().hour
            val preferToWork = hour < AFTERNOON_SWITCH_HOUR
            val defaultDir = if (preferToWork) CommuteSnapshot.DIR_TO_WORK else CommuteSnapshot.DIR_TO_HOME

            val appCtx = context.applicationContext
            val settingsSnap = WidgetSupport.loadSettingsSnapshot(appCtx)
            val runtime = appCtx as? HeadlessRuntimeProvider
            val tempJob = if (runtime == null) SupervisorJob() else null
            val tempScope = tempJob?.let { CoroutineScope(it + Dispatchers.IO) }
            return try {
                val userStore = runtime?.sharedUserStore ?: UserPlacesAndCarStore(appCtx, tempScope!!)
                val tripStore = runtime?.sharedTripStore ?: TripStore(appCtx, tempScope!!)
                userStore.loadInitial()
                tripStore.loadInitial()

                val home: GeoPoint? = settingsSnap.homePlace?.coordinate ?: userStore.home?.coordinate
                val work: GeoPoint? = settingsSnap.workPlace?.coordinate ?: userStore.work?.coordinate
                if (home == null || work == null) {
                    return CommuteSnapshot(
                        direction = defaultDir,
                        medianSeconds = null,
                        sampleCount = 0,
                        typicalDepartureMinute = null,
                        hasHomeAndWork = false,
                        updatedAtEpochSec = nowSec,
                    )
                }

                val history = tripStore.history.value
                val primary = CommuteStats.summarize(history, home, work, toWork = preferToWork)
                val fallback = primary ?: CommuteStats.summarize(history, home, work, toWork = !preferToWork)

                if (fallback != null) {
                    CommuteSnapshot(
                        direction = if (preferToWork) CommuteSnapshot.DIR_TO_WORK else CommuteSnapshot.DIR_TO_HOME,
                        medianSeconds = fallback.medianSeconds,
                        sampleCount = fallback.sampleCount,
                        typicalDepartureMinute = fallback.typicalDepartureMinute,
                        hasHomeAndWork = true,
                        updatedAtEpochSec = nowSec,
                    )
                } else {
                    // Оценка по расстоянию между Домом и Работой до накопления 3 поездок
                    val straightMeters = GeoMath.fastDistance(home.lat, home.lon, work.lat, work.lon)
                    val estimatedSec = (straightMeters * ROUTE_DETOUR_FACTOR / ESTIMATE_AVG_CITY_SPEED_MPS)
                        .coerceAtLeast(60.0)
                    CommuteSnapshot(
                        direction = defaultDir,
                        medianSeconds = estimatedSec,
                        sampleCount = 0,
                        typicalDepartureMinute = null,
                        hasHomeAndWork = true,
                        updatedAtEpochSec = nowSec,
                    )
                }
            } catch (_: Exception) {
                CommuteSnapshot(
                    direction = defaultDir,
                    medianSeconds = null,
                    sampleCount = 0,
                    typicalDepartureMinute = null,
                    hasHomeAndWork = false,
                    updatedAtEpochSec = nowSec,
                )
            } finally {
                tempJob?.cancel()
            }
        }
    }
}
