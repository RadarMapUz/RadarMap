package uz.radarmap.location

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import uz.radarmap.audio.R as AudioR
import uz.radarmap.data.Storage
import uz.radarmap.domain.Camera
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/** Снимок данных для живого уведомления активной поездки. */
data class OngoingTripNotificationState(
    val speedKmh: Int = 0,
    val limitKmh: Int? = null,
    val nearestCameraTitle: String? = null,
    val nearestCameraDistanceMeters: Int? = null,
    val etaText: String? = null,
    val isMuted: Boolean = false,
    val canUndoReport: Boolean = false,
    val isLockScreenPrivate: Boolean = false,
    val nearestCameraId: Int? = null,
    val alertLevel: Int = 0,
    val liveActive: Boolean = false,
)

/**
 * Контроллер системных уведомлений RadarMap:
 * - создаёт 4 канала (`trip_ongoing`, `camera_approaching`, `interactive_prompts`, `reminders`),
 * - строит постоянное уведомление поездки (`VISIBILITY_PRIVATE`, «Радар!» / 8 с «Отменить»,
 *   «Звук», «Стоп», поддержка Android 16 API 36 Promoted Ongoing Live Updates),
 * - отправляет фоновые оповещения о камерах (в т.ч. для часов Wear OS),
 * - отправляет интерактивные вопросы «Я за рулём / Я пассажир» и «Как на заправке?» (АГНКС).
 */
class NotificationController(context: Context) {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val compatManager = NotificationManagerCompat.from(appContext)

    // Лениво кэшируемые статические PendingIntent (убирают 5+ Binder IPC/сек при обновлении уведомления).
    private val openAppIntent: PendingIntent? by lazy { createLaunchAppPendingIntent() }
    private val reportRadarIntent: PendingIntent by lazy {
        actionBroadcastPendingIntent(DrivingForegroundService.ACTION_REPORT_RADAR, REQ_REPORT_RADAR)
    }
    private val undoReportIntent: PendingIntent by lazy {
        actionBroadcastPendingIntent(DrivingForegroundService.ACTION_UNDO_REPORT, REQ_UNDO_REPORT)
    }
    private val toggleSoundIntent: PendingIntent by lazy {
        actionBroadcastPendingIntent(DrivingForegroundService.ACTION_TOGGLE_SOUND, REQ_TOGGLE_SOUND)
    }
    private val stopTripIntent: PendingIntent by lazy {
        actionBroadcastPendingIntent(DrivingForegroundService.ACTION_STOP_TRIP, REQ_STOP_TRIP)
    }
    private val confirmDriverIntent: PendingIntent by lazy {
        actionBroadcastPendingIntent(DrivingForegroundService.ACTION_CONFIRM_DRIVER, REQ_CONFIRM_DRIVER)
    }
    private val confirmPassengerIntent: PendingIntent by lazy {
        actionBroadcastPendingIntent(DrivingForegroundService.ACTION_CONFIRM_PASSENGER, REQ_CONFIRM_PASSENGER)
    }

    private val ongoingThrottleLock = Any()
    private var lastOngoingNotifyElapsedMs: Long = 0L
    private var lastOngoingState: OngoingTripNotificationState? = null

    fun ensureChannels() {
        if (!channelsCreated.compareAndSet(false, true)) return
        val tripChannel = NotificationChannel(
            CHANNEL_TRIP_ONGOING,
            appContext.getString(R.string.loc_channel_trip_ongoing),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = appContext.getString(R.string.loc_channel_trip_ongoing_desc)
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }

        val alertSoundUri = Uri.parse("android.resource://${appContext.packageName}/${AudioR.raw.alert}")
        val alertAudioAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        val cameraChannel = NotificationChannel(
            CHANNEL_CAMERA_APPROACHING,
            appContext.getString(R.string.loc_channel_camera_approaching),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = appContext.getString(R.string.loc_channel_camera_approaching_desc)
            setSound(alertSoundUri, alertAudioAttrs)
            enableVibration(true)
            vibrationPattern = longArrayOf(0L, 60L, 80L, 60L)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

        val promptChannel = NotificationChannel(
            CHANNEL_INTERACTIVE_PROMPTS,
            appContext.getString(R.string.loc_channel_interactive_prompts),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = appContext.getString(R.string.loc_channel_interactive_prompts_desc)
            enableVibration(true)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }

        val remindersChannel = NotificationChannel(
            CHANNEL_REMINDERS,
            appContext.getString(R.string.loc_channel_reminders),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = appContext.getString(R.string.loc_channel_reminders_desc)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }

        try {
            manager.createNotificationChannels(
                listOf(tripChannel, cameraChannel, promptChannel, remindersChannel),
            )
        } catch (_: Throwable) {
            channelsCreated.set(false)
        }
    }

    fun hasNotificationPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            compatManager.areNotificationsEnabled()
        }

    fun buildOngoingTripNotification(state: OngoingTripNotificationState): Notification {
        ensureChannels()

        val titleParts = ArrayList<String>(3)
        titleParts.add(appContext.getString(R.string.loc_trip_speed_kmh, state.speedKmh.coerceAtLeast(0)))
        state.limitKmh?.let { lim ->
            titleParts.add(appContext.getString(R.string.loc_trip_limit_part, lim))
        }
        state.etaText?.takeIf { it.isNotBlank() }?.let { eta ->
            titleParts.add(appContext.getString(R.string.loc_trip_eta_part, eta))
        }
        val title = titleParts.joinToString(" · ")

        val contentText = if (!state.nearestCameraTitle.isNullOrBlank() && state.nearestCameraDistanceMeters != null) {
            appContext.getString(
                R.string.loc_trip_camera_ahead,
                state.nearestCameraTitle,
                state.nearestCameraDistanceMeters.coerceAtLeast(0),
            )
        } else {
            appContext.getString(R.string.loc_trip_watching_cameras)
        }

        val publicVersion = NotificationCompat.Builder(appContext, CHANNEL_TRIP_ONGOING)
            .setSmallIcon(R.drawable.ic_notification_radar)
            .setContentTitle(appContext.getString(R.string.loc_trip_public_title))
            .setContentText(appContext.getString(R.string.loc_trip_public_body))
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

        val builder = NotificationCompat.Builder(appContext, CHANNEL_TRIP_ONGOING)
            .setSmallIcon(R.drawable.ic_notification_radar)
            .setContentTitle(title)
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .apply {
                openAppIntent?.let { setContentIntent(it) }
            }

        // Действие 1: «Радар!» или 8-секундная «Отменить»
        if (state.canUndoReport) {
            builder.addAction(
                0,
                appContext.getString(R.string.loc_action_undo_report),
                undoReportIntent,
            )
        } else {
            builder.addAction(
                0,
                appContext.getString(R.string.loc_action_report_radar),
                reportRadarIntent,
            )
        }

        // Действие 2: «Звук» / «Без звука»
        val soundLabel = if (state.isMuted) {
            appContext.getString(R.string.loc_action_sound_muted)
        } else {
            appContext.getString(R.string.loc_action_sound_on)
        }
        builder.addAction(
            0,
            soundLabel,
            toggleSoundIntent,
        )

        // Действие 3: «Стоп»
        builder.addAction(
            0,
            appContext.getString(R.string.loc_action_stop),
            stopTripIntent,
        )

        // Android 16 (API 36+) Promoted Ongoing / Live Updates — только публичный Bundle extra без рефлексии.
        if (Build.VERSION.SDK_INT >= 36) {
            applyApi36PromotedOngoing(builder)
        }

        return builder.build()
    }

    /** Лёгкое тихое уведомление для кратковременной фоновой работы WorkManager (`SHORT_SERVICE`). */
    fun buildBackgroundWorkNotification(): Notification {
        ensureChannels()
        return NotificationCompat.Builder(appContext, CHANNEL_TRIP_ONGOING)
            .setSmallIcon(R.drawable.ic_notification_radar)
            .setContentTitle(appContext.getString(R.string.loc_trip_public_title))
            .setContentText(appContext.getString(R.string.loc_trip_public_body))
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(false)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .apply { openAppIntent?.let { setContentIntent(it) } }
            .build()
    }

    fun updateOngoingTripNotification(state: OngoingTripNotificationState) {
        val nowMs = SystemClock.elapsedRealtime()
        val shouldEmit = synchronized(ongoingThrottleLock) {
            val prev = lastOngoingState
            val bypassThrottle = prev == null ||
                prev.nearestCameraId != state.nearestCameraId ||
                prev.nearestCameraTitle != state.nearestCameraTitle ||
                prev.alertLevel != state.alertLevel ||
                prev.liveActive != state.liveActive ||
                prev.isMuted != state.isMuted ||
                prev.canUndoReport != state.canUndoReport
            val intervalElapsed = (nowMs - lastOngoingNotifyElapsedMs) >= ONGOING_NOTIFY_THROTTLE_MS
            if (!bypassThrottle && (!intervalElapsed || prev == state)) {
                false
            } else {
                lastOngoingNotifyElapsedMs = nowMs
                lastOngoingState = state
                true
            }
        }
        if (!shouldEmit) return
        if (!hasNotificationPermission()) return
        val notification = buildOngoingTripNotification(state)
        notifySafely(ID_TRIP_ONGOING, notification)
    }

    fun showCameraApproaching(
        camera: Camera,
        distanceMeters: Int,
        limitKmh: Int? = null,
        quietMode: Boolean = false,
        lockScreenPrivate: Boolean = false,
    ) {
        if (!hasNotificationPermission()) return
        ensureChannels()

        val title = appContext.getString(
            R.string.loc_camera_alert_title,
            camera.type.ifBlank { "Камера" },
            distanceMeters.coerceAtLeast(0),
        )
        val place = camera.displayTitle.ifBlank { camera.subtitle }
        val body = if (limitKmh != null && place.isNotBlank()) {
            appContext.getString(R.string.loc_camera_alert_body_limit, limitKmh, place)
        } else if (limitKmh != null) {
            appContext.getString(R.string.loc_trip_limit_part, limitKmh)
        } else {
            appContext.getString(R.string.loc_camera_alert_body_plain, place.ifBlank { camera.type })
        }

        val visibility = if (lockScreenPrivate) {
            NotificationCompat.VISIBILITY_PRIVATE
        } else {
            NotificationCompat.VISIBILITY_PUBLIC
        }

        val builder = NotificationCompat.Builder(appContext, CHANNEL_CAMERA_APPROACHING)
            .setSmallIcon(R.drawable.ic_notification_radar)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setVisibility(visibility)
            .setAutoCancel(true)
            .setTimeoutAfter(CAMERA_ALERT_TIMEOUT_MS)
            .setLocalOnly(false) // Разрешаем проброс на умные часы (Wear OS).
            .setSilent(!quietMode) // В активном приложении звук/голос даёт AlertPlayer; в тихом фоне звучит канал.
            .apply {
                openAppIntent?.let { setContentIntent(it) }
            }

        notifySafely(ID_CAMERA_APPROACHING, builder.build())
    }

    fun clearCameraApproaching() {
        runCatching { compatManager.cancel(ID_CAMERA_APPROACHING) }
    }

    @JvmOverloads
    fun showDriverCheckPrompt(
        autoStartSeconds: Int? = null,
        startedOptOut: Boolean = false,
    ) {
        if (!hasNotificationPermission()) return
        ensureChannels()

        val title: String
        val body: String
        when {
            autoStartSeconds != null -> {
                title = appContext.getString(R.string.loc_driver_check_countdown_title)
                body = appContext.getString(
                    R.string.loc_driver_check_countdown_body,
                    autoStartSeconds.coerceAtLeast(1),
                )
            }
            startedOptOut -> {
                title = appContext.getString(R.string.loc_driver_check_started_title)
                body = appContext.getString(R.string.loc_driver_check_started_body)
            }
            else -> {
                title = appContext.getString(R.string.loc_driver_check_ask_title)
                body = appContext.getString(R.string.loc_driver_check_ask_body)
            }
        }

        val builder = NotificationCompat.Builder(appContext, CHANNEL_INTERACTIVE_PROMPTS)
            .setSmallIcon(R.drawable.ic_notification_radar)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setTimeoutAfter(DRIVER_CHECK_TIMEOUT_MS)
            .apply {
                if (!startedOptOut) {
                    addAction(
                        0,
                        appContext.getString(R.string.loc_action_driver),
                        confirmDriverIntent,
                    )
                }
                addAction(
                    0,
                    appContext.getString(R.string.loc_action_passenger),
                    confirmPassengerIntent,
                )
                openAppIntent?.let { setContentIntent(it) }
            }

        notifySafely(ID_DRIVER_CHECK, builder.build())
    }

    fun clearDriverCheckPrompt() {
        runCatching { compatManager.cancel(ID_DRIVER_CHECK) }
    }

    /**
     * Мягкое кликабельное уведомление при фоновом автостарте без разрешения `ACCESS_BACKGROUND_LOCATION`:
     * не запускает FGS из фона (исключает краш Android 14/15/16), а открывает приложение по нажатию.
     */
    fun showBackgroundStartPrompt(isUz: Boolean) {
        if (!hasNotificationPermission()) return
        ensureChannels()

        val title = if (isUz) "Safar boshlandimi?" else "Поездка началась?"
        val body = if (isUz) {
            "RadarMap’ni ishga tushirish uchun bosing"
        } else {
            "Нажмите, чтобы запустить RadarMap"
        }

        val secret = resolveInternalSecret(null)
        val contentPi = if (!secret.isNullOrBlank()) {
            launchDeepLinkPendingIntent("radarmap://trip", REQ_BG_START_PROMPT, secret)
        } else {
            openAppIntent
        }

        val notification = NotificationCompat.Builder(appContext, CHANNEL_INTERACTIVE_PROMPTS)
            .setSmallIcon(R.drawable.ic_notification_radar)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setTimeoutAfter(DRIVER_CHECK_TIMEOUT_MS)
            .apply { contentPi?.let { setContentIntent(it) } }
            .build()

        notifySafely(ID_BACKGROUND_START_PROMPT, notification)
    }

    fun clearBackgroundStartPrompt() {
        runCatching { compatManager.cancel(ID_BACKGROUND_START_PROMPT) }
    }

    fun showCngPrompt(stationName: String, lat: Double, lon: Double) {
        if (!hasNotificationPermission()) return
        ensureChannels()

        val body = appContext.getString(R.string.loc_cng_body, stationName.ifBlank { "АГНКС" })
        val notification = NotificationCompat.Builder(appContext, CHANNEL_INTERACTIVE_PROMPTS)
            .setSmallIcon(R.drawable.ic_notification_radar)
            .setContentTitle(appContext.getString(R.string.loc_cng_title))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setSilent(true)
            .setAutoCancel(true)
            .setTimeoutAfter(CNG_PROMPT_TIMEOUT_MS)
            .addAction(
                0,
                appContext.getString(R.string.loc_cng_gas),
                cngPendingIntent("gas", lat, lon, REQ_CNG_GAS),
            )
            .addAction(
                0,
                appContext.getString(R.string.loc_cng_nogas),
                cngPendingIntent("nogas", lat, lon, REQ_CNG_NOGAS),
            )
            .addAction(
                0,
                appContext.getString(R.string.loc_cng_queue15),
                cngPendingIntent("queue15", lat, lon, REQ_CNG_QUEUE15),
            )
            .apply { openAppIntent?.let { setContentIntent(it) } }
            .build()

        notifySafely(ID_CNG_PROMPT, notification)
    }

    fun clearCngPrompt() {
        runCatching { compatManager.cancel(ID_CNG_PROMPT) }
    }

    @JvmOverloads
    fun showTripSummary(
        tripId: Double,
        distanceMeters: Double,
        rating: Int?,
        fineRisk: Double,
        internalSecret: String? = null,
    ) {
        if (!hasNotificationPermission()) return
        ensureChannels()

        val km = distanceMeters / 1000.0
        val title = appContext.getString(R.string.loc_trip_summary_title, km)
        val parts = ArrayList<String>(2)
        if (rating != null) {
            parts.add(appContext.getString(R.string.loc_trip_summary_rating, rating))
        }
        parts.add(
            if (fineRisk > 0.0) {
                appContext.getString(R.string.loc_trip_summary_risk, fineRisk.roundToInt())
            } else {
                appContext.getString(R.string.loc_trip_summary_clean)
            },
        )
        val body = parts.joinToString(" · ")
        val secret = resolveInternalSecret(internalSecret)

        val notification = NotificationCompat.Builder(appContext, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_notification_radar)
            .setContentTitle(title)
            .setContentText(body)
            .setSilent(true)
            .setAutoCancel(true)
            .apply {
                launchDeepLinkPendingIntent("radarmap://stats?trip=$tripId", REQ_TRIP_SUMMARY, secret)
                    ?.let { setContentIntent(it) }
                    ?: openAppIntent?.let { setContentIntent(it) }
            }
            .build()

        notifySafely(ID_TRIP_SUMMARY, notification)
    }

    @JvmOverloads
    fun showReminder(
        id: Int,
        title: String,
        body: String,
        deepLinkUri: String? = null,
        internalSecret: String? = null,
    ) {
        if (!hasNotificationPermission()) return
        ensureChannels()

        val secret = if (deepLinkUri != null) resolveInternalSecret(internalSecret) else null
        val notification = NotificationCompat.Builder(appContext, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_notification_radar)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .apply {
                val pi = deepLinkUri?.let { launchDeepLinkPendingIntent(it, ID_REMINDER_BASE + id, secret) }
                    ?: openAppIntent
                pi?.let { setContentIntent(it) }
            }
            .build()

        notifySafely(ID_REMINDER_BASE + id, notification)
    }

    private fun applyApi36PromotedOngoing(builder: NotificationCompat.Builder) {
        val extras = Bundle().apply {
            putBoolean("android.requestPromotedOngoing", true)
        }
        builder.addExtras(extras)
    }

    private fun resolveInternalSecret(provided: String?): String? {
        if (!provided.isNullOrBlank()) {
            cachedInternalSecret = provided
            return provided
        }
        cachedInternalSecret?.takeIf { it.isNotBlank() }?.let { return it }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return cachedInternalSecret
        }
        val storage = (appContext as? HeadlessRuntimeProvider)?.sharedStorage ?: Storage(appContext)
        val loaded = runCatching {
            runBlocking(Dispatchers.IO) {
                storage.get(Storage.Keys.INTERNAL_LINK_SECRET)
            }
        }.getOrNull()?.takeIf { it.isNotBlank() }
        if (loaded != null) {
            cachedInternalSecret = loaded
        }
        return loaded
    }

    private fun notifySafely(id: Int, notification: Notification) {
        try {
            compatManager.notify(id, notification)
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS отозвано на Android 13+.
        }
    }

    private fun actionBroadcastPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(appContext, DrivingNotificationReceiver::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            appContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun cngPendingIntent(kind: String, lat: Double, lon: Double, requestCode: Int): PendingIntent {
        val intent = Intent(appContext, DrivingNotificationReceiver::class.java).apply {
            action = DrivingForegroundService.ACTION_CNG_ANSWER
            putExtra(DrivingForegroundService.EXTRA_CNG_KIND, kind)
            putExtra(DrivingForegroundService.EXTRA_LAT, lat)
            putExtra(DrivingForegroundService.EXTRA_LON, lon)
        }
        return PendingIntent.getBroadcast(
            appContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun createLaunchAppPendingIntent(): PendingIntent? {
        val launch = appContext.packageManager.getLaunchIntentForPackage(appContext.packageName) ?: return null
        launch.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        return PendingIntent.getActivity(
            appContext,
            REQ_OPEN_APP,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun launchDeepLinkPendingIntent(
        uri: String,
        requestCode: Int,
        internalSecret: String? = null,
    ): PendingIntent? {
        val signedUri = appendInternalLinkSecret(uri, internalSecret)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(signedUri)).apply {
            setPackage(appContext.packageName)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            appContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val CHANNEL_TRIP_ONGOING = "trip_ongoing"
        const val CHANNEL_CAMERA_APPROACHING = "camera_approaching"
        const val CHANNEL_INTERACTIVE_PROMPTS = "interactive_prompts"
        const val CHANNEL_REMINDERS = "reminders"

        const val ID_TRIP_ONGOING = 1001
        const val ID_CAMERA_APPROACHING = 1002
        const val ID_DRIVER_CHECK = 1003
        const val ID_CNG_PROMPT = 1004
        const val ID_TRIP_SUMMARY = 1005
        const val ID_BACKGROUND_START_PROMPT = 1006
        const val ID_BACKGROUND_WORK = 1007
        const val ID_REMINDER_BASE = 2000

        private const val CAMERA_ALERT_TIMEOUT_MS = 30_000L
        private const val DRIVER_CHECK_TIMEOUT_MS = 10 * 60_000L
        private const val CNG_PROMPT_TIMEOUT_MS = 15 * 60_000L
        private const val ONGOING_NOTIFY_THROTTLE_MS = 2_500L

        private val channelsCreated = AtomicBoolean(false)

        @Volatile
        private var cachedInternalSecret: String? = null

        fun primeInternalSecret(secret: String?) {
            if (!secret.isNullOrBlank()) {
                cachedInternalSecret = secret
            }
        }

        /** Подписывает внутренний `radarmap://` диплинк секретом `t=` для открытия без диалога подтверждения. */
        internal fun appendInternalLinkSecret(uri: String, secret: String?): String {
            if (secret.isNullOrBlank()) return uri
            if (!uri.startsWith("radarmap://", ignoreCase = true)) return uri
            val query = uri.substringAfter('?', "")
            if (query.split('&').any { it.startsWith("t=") }) return uri
            val encoded = URLEncoder.encode(secret, "UTF-8")
            val sep = if (uri.contains('?')) '&' else '?'
            return "$uri${sep}t=$encoded"
        }

        private const val REQ_OPEN_APP = 100
        private const val REQ_REPORT_RADAR = 101
        private const val REQ_UNDO_REPORT = 102
        private const val REQ_TOGGLE_SOUND = 103
        private const val REQ_STOP_TRIP = 104
        private const val REQ_CONFIRM_DRIVER = 105
        private const val REQ_CONFIRM_PASSENGER = 106
        private const val REQ_CNG_GAS = 107
        private const val REQ_CNG_NOGAS = 108
        private const val REQ_CNG_QUEUE15 = 109
        private const val REQ_TRIP_SUMMARY = 110
        private const val REQ_BG_START_PROMPT = 111
    }
}
