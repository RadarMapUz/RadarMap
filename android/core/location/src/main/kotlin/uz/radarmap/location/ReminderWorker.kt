package uz.radarmap.location

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.AppSettingsState
import uz.radarmap.data.FineStore
import uz.radarmap.data.Storage
import uz.radarmap.data.TripStore
import uz.radarmap.data.UserPlacesAndCarStore
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.FineDeadline
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.MaintenanceItem
import uz.radarmap.domain.ReceivedFine
import uz.radarmap.domain.WeatherTodayFeed
import uz.radarmap.network.ApiClient
import uz.radarmap.network.WeatherService
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Периодический `CoroutineWorker` напоминаний RadarMap (раз в 6 часов):
 * 1. Скидка 50% на оплату штрафов (`FineStore`, `reminderAtEpochSec <= now`);
 * 2. Утренний прогноз погоды (`weatherMorningAlertEnabled`, окно 06:30–09:30, раз в день);
 * 3. Недельный дайджест поездок (`notif_weekly_digest`, вс вечер / пн утро, если были поездки);
 * 4. Напоминание о плановом ТО автомобиля (`notif_maintenance_reminders`, раз в неделю при просрочке/приближении).
 */
class ReminderWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val notifier = NotificationController(applicationContext)
        if (!notifier.hasNotificationPermission()) {
            return Result.success()
        }

        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        return try {
            val runtime = applicationContext as? HeadlessRuntimeProvider
            val storage = runtime?.sharedStorage ?: Storage(applicationContext)
            val settings = runtime?.sharedSettings ?: AppSettings(applicationContext, workerScope)
            val fineStore = runtime?.sharedFineStore ?: FineStore(applicationContext, workerScope)
            val tripStore = runtime?.sharedTripStore ?: TripStore(applicationContext, workerScope)
            val userStore = runtime?.sharedUserStore ?: UserPlacesAndCarStore(applicationContext, workerScope)
            val weatherService = runtime?.sharedWeatherService
                ?: WeatherService(storage, ApiClient(AppConfig.SYNC_BASE_URL))

            val currentSettings = settings.snapshot()
            val isUz = resolveIsUz(currentSettings.language)
            val secret = runCatching { storage.internalLinkSecret() }.getOrNull()
            NotificationController.primeInternalSecret(secret)

            val nowSec = System.currentTimeMillis() / 1000.0
            val zone = ZoneId.systemDefault()
            val zdt = Instant.ofEpochSecond(nowSec.toLong()).atZone(zone)

            checkFineDiscountReminders(
                fineStore = fineStore,
                storage = storage,
                notifier = notifier,
                nowSec = nowSec,
                zone = zone,
                isUz = isUz,
                secret = secret,
            )

            checkMorningWeatherReminder(
                currentSettings = currentSettings,
                userStore = userStore,
                weatherService = weatherService,
                storage = storage,
                notifier = notifier,
                zdt = zdt,
                isUz = isUz,
            )

            checkWeeklyDigestReminder(
                tripStore = tripStore,
                storage = storage,
                notifier = notifier,
                nowSec = nowSec,
                zdt = zdt,
                isUz = isUz,
                secret = secret,
            )

            checkMaintenanceReminder(
                userStore = userStore,
                storage = storage,
                notifier = notifier,
                nowSec = nowSec,
                zdt = zdt,
                isUz = isUz,
            )

            Result.success()
        } catch (_: Exception) {
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
        } finally {
            workerScope.cancel()
        }
    }

    private suspend fun checkFineDiscountReminders(
        fineStore: FineStore,
        storage: Storage,
        notifier: NotificationController,
        nowSec: Double,
        zone: ZoneId,
        isUz: Boolean,
        secret: String?,
    ) {
        fineStore.loadInitial()
        val fines = fineStore.fines.value
        if (fines.isEmpty()) return

        val notified = storage.get(KEY_NOTIFIED_FINES).orEmpty().toMutableSet()
        var changed = false

        for (fine in fines) {
            if (fine.isPaid) continue
            val remindAt = fine.reminderAtEpochSec ?: continue
            if (remindAt > nowSec) continue

            val token = fineReminderToken(fine.id, remindAt)
            if (token in notified) continue

            val terms = FineDeadline.terms(fine, zone)
            val title = if (isUz) {
                "Jarimaga 50% chegirma"
            } else {
                "Скидка 50% на штраф"
            }
            val body = formatFineReminderBody(fine, terms, isUz)
            val notifId = REMINDER_ID_FINE_BASE + (fine.id.hashCode() and 0xFF)
            notifier.showReminder(
                id = notifId,
                title = title,
                body = body,
                deepLinkUri = "radarmap://fines",
                internalSecret = secret,
            )
            notified.add(token)
            changed = true
        }

        if (changed) {
            val bounded = if (notified.size > MAX_TRACKED_FINE_TOKENS) {
                notified.toList().takeLast(MAX_TRACKED_FINE_TOKENS).toSet()
            } else {
                notified
            }
            storage.set(KEY_NOTIFIED_FINES, bounded)
        }
    }

    private suspend fun checkMorningWeatherReminder(
        currentSettings: AppSettingsState,
        userStore: UserPlacesAndCarStore,
        weatherService: WeatherService,
        storage: Storage,
        notifier: NotificationController,
        zdt: ZonedDateTime,
        isUz: Boolean,
    ) {
        if (!currentSettings.weatherMorningAlertEnabled) return
        if (!isMorningWeatherWindow(zdt)) return

        val todayKey = zdt.toLocalDate().toString()
        if (storage.get(KEY_LAST_WEATHER_DAY) == todayKey) return

        if (weatherService.weatherToday.value == null) {
            runCatching { weatherService.refreshWeatherToday() }
        }
        val feed = weatherService.weatherToday.value ?: return
        if (feed.points.isEmpty()) return

        userStore.loadInitial()
        val anchor = currentSettings.homePlace?.coordinate
            ?: userStore.home?.coordinate
            ?: currentSettings.workPlace?.coordinate
            ?: runCatching { HybridLocationProvider(applicationContext).lastKnownFix()?.coordinate }.getOrNull()

        val point = selectWeatherPoint(feed.points, anchor) ?: return
        val cityName = if (isUz) {
            point.nameUz.ifBlank { point.nameRu }
        } else {
            point.nameRu.ifBlank { point.nameUz }
        }

        val title = if (isUz) {
            if (cityName.isNotBlank()) "Bugungi ob-havo · $cityName" else "Bugungi yo‘l ob-havosi"
        } else {
            if (cityName.isNotBlank()) "Погода на сегодня · $cityName" else "Утренняя погода на дороге"
        }
        val body = formatWeatherBody(point, isUz)
        notifier.showReminder(
            id = REMINDER_ID_MORNING_WEATHER,
            title = title,
            body = body,
            deepLinkUri = null,
        )
        storage.set(KEY_LAST_WEATHER_DAY, todayKey)
    }

    private suspend fun checkWeeklyDigestReminder(
        tripStore: TripStore,
        storage: Storage,
        notifier: NotificationController,
        nowSec: Double,
        zdt: ZonedDateTime,
        isUz: Boolean,
        secret: String?,
    ) {
        if (!storage.getOrDefault(KEY_NOTIF_WEEKLY_DIGEST, true)) return
        val anchorKey = weeklyDigestAnchorKey(zdt) ?: return
        if (storage.get(KEY_LAST_WEEKLY_DIGEST_KEY) == anchorKey) return

        tripStore.loadInitial()
        val cutoffSec = nowSec - SEVEN_DAYS_SECONDS
        val weekTrips = tripStore.history.value.filter { it.endedAtEpochSec >= cutoffSec }
        if (weekTrips.isEmpty()) return

        val count = weekTrips.size
        val totalKm = weekTrips.sumOf { it.distanceMeters } / 1000.0
        val avgScore = weekTrips.mapNotNull { it.score }
            .takeIf { it.isNotEmpty() }
            ?.average()
            ?.roundToInt()

        val title = if (isUz) "Haftalik safarlar yakuni" else "Итоги недели в пути"
        val kmText = String.format(Locale.US, "%.1f", totalKm)
        val body = if (isUz) {
            buildString {
                append("$count ta safar · $kmText km")
                if (avgScore != null) append(" · o‘rtacha ball $avgScore")
            }
        } else {
            buildString {
                append("$count поездок · $kmText км")
                if (avgScore != null) append(" · средний рейтинг $avgScore")
            }
        }

        notifier.showReminder(
            id = REMINDER_ID_WEEKLY_DIGEST,
            title = title,
            body = body,
            deepLinkUri = "radarmap://stats",
            internalSecret = secret,
        )
        storage.set(KEY_LAST_WEEKLY_DIGEST_KEY, anchorKey)
    }

    private suspend fun checkMaintenanceReminder(
        userStore: UserPlacesAndCarStore,
        storage: Storage,
        notifier: NotificationController,
        nowSec: Double,
        zdt: ZonedDateTime,
        isUz: Boolean,
    ) {
        if (!storage.getOrDefault(KEY_NOTIF_MAINTENANCE, true)) return
        val weekKey = isoWeekKey(zdt)
        if (storage.get(KEY_LAST_MAINTENANCE_WEEK) == weekKey) return

        userStore.loadInitial()
        val items = userStore.maintenanceItems.value
        if (items.isEmpty()) return

        val currentOdometerKm = userStore.energyEntries.value
            .mapNotNull { it.odometerKm }
            .maxOrNull()

        val urgent = findUrgentMaintenanceItems(
            items = items,
            nowSec = nowSec,
            currentOdometerKm = currentOdometerKm,
        )
        if (urgent.isEmpty()) return

        val top = urgent.first()
        val extraCount = urgent.size - 1
        val title = if (isUz) {
            if (top.overdue) "Texnik ko‘rik muddati o‘tdi" else "Texnik ko‘rik yaqinlashmoqda"
        } else {
            if (top.overdue) "Пора на плановое ТО" else "Скоро плановое ТО"
        }
        val body = if (isUz) {
            val suffix = if (extraCount > 0) " va yana $extraCount ta ish" else ""
            if (top.overdue) {
                "${top.item.title}$suffix — xizmat muddati yetdi"
            } else {
                "${top.item.title}$suffix — tez orada tekshiring"
            }
        } else {
            val suffix = if (extraCount > 0) " и ещё $extraCount" else ""
            if (top.overdue) {
                "${top.item.title}$suffix — срок обслуживания наступил"
            } else {
                "${top.item.title}$suffix — скоро потребуется обслуживание"
            }
        }

        notifier.showReminder(
            id = REMINDER_ID_MAINTENANCE,
            title = title,
            body = body,
            deepLinkUri = null,
        )
        storage.set(KEY_LAST_MAINTENANCE_WEEK, weekKey)
    }

    private fun formatFineReminderBody(
        fine: ReceivedFine,
        terms: FineDeadline.Terms?,
        isUz: Boolean,
    ): String {
        val parts = ArrayList<String>(3)
        fine.place?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        terms?.discountedAmount?.let { discounted ->
            val sumText = String.format(Locale.US, "%,d", discounted.roundToInt()).replace(',', ' ')
            parts.add(if (isUz) "50% bilan: $sumText so‘m" else "со скидкой 50%: $sumText сум")
        }
        terms?.discountUntil?.let { until ->
            val dateText = until.format(shortDateFormatter)
            parts.add(if (isUz) "$dateText gacha" else "до $dateText")
        }
        if (parts.isEmpty()) {
            return if (isUz) {
                "Jarimani 50% chegirma bilan to‘lash muddatini tekshiring"
            } else {
                "Проверьте срок оплаты штрафа со скидкой 50%"
            }
        }
        return parts.joinToString(" · ")
    }

    private fun formatWeatherBody(point: WeatherTodayFeed.Point, isUz: Boolean): String {
        val parts = ArrayList<String>(2)
        val range = point.today
        val cur = point.now
        if (range != null) {
            val tMin = range.tmin.roundToInt()
            val tMax = range.tmax.roundToInt()
            parts.add(if (isUz) "$tMin…$tMax°C" else "от $tMin до $tMax°C")
        } else if (cur != null) {
            parts.add("${cur.t.roundToInt()}°C")
        }
        val hazard = point.hazards.maxByOrNull { it.lvl }
        if (hazard != null) {
            parts.add(hazardLabel(hazard.k, isUz))
        }
        if (parts.isEmpty()) {
            return if (isUz) "Yo‘lda ehtiyot bo‘ling" else "Хорошей дороги сегодня"
        }
        return parts.joinToString(" · ")
    }

    private fun hazardLabel(kind: String, isUz: Boolean): String = when (kind.lowercase(Locale.US)) {
        "fog" -> if (isUz) "tuman" else "туман"
        "ice", "glaze" -> if (isUz) "yaxmalak" else "гололёд"
        "snow" -> if (isUz) "qor" else "снег"
        "rain", "shower" -> if (isUz) "yomg‘ir" else "дождь"
        "wind", "dust" -> if (isUz) "kuchli shamol" else "сильный ветер"
        "heat" -> if (isUz) "jazirama issiq" else "сильная жара"
        else -> if (isUz) "ob-havo ogohlantirishi" else "погодное предупреждение"
    }

    private fun selectWeatherPoint(
        points: List<WeatherTodayFeed.Point>,
        anchor: GeoPoint?,
    ): WeatherTodayFeed.Point? {
        if (points.isEmpty()) return null
        if (anchor == null || !anchor.isValid) return points.first()
        return points.minByOrNull { pt ->
            GeoMath.fastDistance(anchor.lat, anchor.lon, pt.lat, pt.lon)
        }
    }

    private fun resolveIsUz(language: AppLanguage): Boolean = when (language) {
        AppLanguage.UZ -> true
        AppLanguage.RU -> false
        AppLanguage.SYSTEM -> Locale.getDefault().language.startsWith("uz", ignoreCase = true)
    }

    internal data class UrgentMaintenance(
        val item: MaintenanceItem,
        val overdue: Boolean,
        val remainingDays: Double?,
        val remainingKm: Double?,
    )

    companion object {
        const val UNIQUE_WORK_NAME = "radarmap_periodic_reminders"

        private const val REPEAT_INTERVAL_HOURS = 6L
        private const val MAX_RETRY_ATTEMPTS = 3
        private const val MAX_TRACKED_FINE_TOKENS = 200
        private const val SEVEN_DAYS_SECONDS = 7.0 * 86_400.0
        private const val MAINTENANCE_SOON_DAYS = 14.0
        private const val MAINTENANCE_SOON_KM = 500.0

        private const val MORNING_WINDOW_START_MIN = 6 * 60 + 30 // 06:30
        private const val MORNING_WINDOW_END_MIN = 9 * 60 + 30   // 09:30

        private const val REMINDER_ID_MORNING_WEATHER = 10
        private const val REMINDER_ID_WEEKLY_DIGEST = 11
        private const val REMINDER_ID_MAINTENANCE = 12
        private const val REMINDER_ID_FINE_BASE = 100

        // Ключи настроек уведомлений совпадают 1:1 с SettingsStorageKeys в :feature:settings.
        private val KEY_NOTIF_WEEKLY_DIGEST = booleanPreferencesKey("notif_weekly_digest")
        private val KEY_NOTIF_MAINTENANCE = booleanPreferencesKey("notif_maintenance_reminders")

        private val KEY_NOTIFIED_FINES = stringSetPreferencesKey("reminder_notified_fine_ids")
        private val KEY_LAST_WEATHER_DAY = stringPreferencesKey("reminder_last_weather_day")
        private val KEY_LAST_WEEKLY_DIGEST_KEY = stringPreferencesKey("reminder_last_weekly_digest_key")
        private val KEY_LAST_MAINTENANCE_WEEK = stringPreferencesKey("reminder_last_maintenance_week")

        private val shortDateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM", Locale.US)

        /** Планирует периодическую проверку напоминаний раз в 6 часов (`ExistingPeriodicWorkPolicy.KEEP`). */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<ReminderWorker>(
                REPEAT_INTERVAL_HOURS,
                TimeUnit.HOURS,
            ).build()
            runCatching {
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    UNIQUE_WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request,
                )
            }
        }

        internal fun fineReminderToken(fineId: String, reminderAtEpochSec: Double): String =
            "$fineId:${reminderAtEpochSec.toLong()}"

        /** Утреннее окно погоды: 06:30..09:30 по локальному времени (включительно). */
        internal fun isMorningWeatherWindow(zdt: ZonedDateTime): Boolean {
            val minutes = zdt.hour * 60 + zdt.minute
            return minutes in MORNING_WINDOW_START_MIN..MORNING_WINDOW_END_MIN
        }

        /**
         * Ключ окна недельного дайджеста: воскресенье >= 18:00 и понедельник < 12:00
         * отображаются в одну и ту же дату понедельника, чтобы дайджест пришёл ровно 1 раз.
         */
        internal fun weeklyDigestAnchorKey(zdt: ZonedDateTime): String? = when (zdt.dayOfWeek) {
            DayOfWeek.SUNDAY -> if (zdt.hour >= 18) zdt.toLocalDate().plusDays(1).toString() else null
            DayOfWeek.MONDAY -> if (zdt.hour < 12) zdt.toLocalDate().toString() else null
            else -> null
        }

        internal fun isoWeekKey(zdt: ZonedDateTime): String {
            val wf = WeekFields.ISO
            return "${zdt.get(wf.weekBasedYear())}-W${zdt.get(wf.weekOfWeekBasedYear())}"
        }

        /** Возвращает просроченные и приближающиеся (≤ 14 дн. или ≤ 500 км) регламентные работы ТО. */
        internal fun findUrgentMaintenanceItems(
            items: List<MaintenanceItem>,
            nowSec: Double,
            currentOdometerKm: Double?,
        ): List<UrgentMaintenance> {
            val out = ArrayList<UrgentMaintenance>()
            for (item in items) {
                val remDays = if (item.intervalDays != null && item.lastDoneEpochSec != null) {
                    val dueSec = item.lastDoneEpochSec!! + item.intervalDays!! * 86_400.0
                    (dueSec - nowSec) / 86_400.0
                } else {
                    null
                }
                val remKm = currentOdometerKm?.let { item.remainingKm(it) }
                val overdue = (remDays != null && remDays <= 0.0) || (remKm != null && remKm <= 0.0)
                val approaching = (remDays != null && remDays <= MAINTENANCE_SOON_DAYS) ||
                    (remKm != null && remKm <= MAINTENANCE_SOON_KM)
                if (overdue || approaching) {
                    out.add(UrgentMaintenance(item, overdue, remDays, remKm))
                }
            }
            return out.sortedWith(
                compareByDescending<UrgentMaintenance> { it.overdue }
                    .thenBy { it.remainingDays ?: Double.POSITIVE_INFINITY }
                    .thenBy { it.remainingKm ?: Double.POSITIVE_INFINITY },
            )
        }
    }
}
