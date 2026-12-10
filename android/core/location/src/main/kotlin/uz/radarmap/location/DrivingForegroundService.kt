package uz.radarmap.location

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.CameraStore
import uz.radarmap.data.FineStore
import uz.radarmap.data.Storage
import uz.radarmap.data.TripStore
import uz.radarmap.data.UserPlacesAndCarStore
import uz.radarmap.domain.AutoStartPolicy
import uz.radarmap.network.WeatherService
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Контракт headless-доступа к единому композиционному корню (`RadarMapApplication`) из фоновых
 * сервисов, `BroadcastReceiver` и `CoroutineWorker` без жёсткой зависимости `:core:location` на `:app`.
 */
interface HeadlessRuntimeProvider {
    fun ensureHeadlessStarted()
    val sharedSettings: AppSettings
    val sharedCameraStore: CameraStore
    val sharedUserStore: UserPlacesAndCarStore
    val sharedFineStore: FineStore
    val sharedTripStore: TripStore
    val sharedStorage: Storage
    val sharedWeatherService: WeatherService
}

/**
 * Общий мост команд и состояния между `DrivingForegroundService`, `DrivingNotificationReceiver`
 * и `LocationEngine` без жёсткой связности на Activity/ViewModel.
 *
 * Гарантирует доставку холодных команд: пока `LocationEngine.startObserving()` ещё не подключён,
 * команды складываются в потокобезопасную очередь и детерминированно вычитываются ровно один раз
 * при подключении потребителя (`attachConsumerAndDrain`).
 */
object DrivingServiceBridge {
    sealed interface Command {
        data object StartTrip : Command
        data object StopTrip : Command
        data object ReportRadar : Command
        data object UndoReport : Command
        data object ToggleSound : Command
        data object ConfirmDriver : Command
        data object ConfirmPassenger : Command
        data class CngAnswer(val kind: String, val lat: Double, val lon: Double) : Command
        data class MotionTransition(
            val inVehicle: Boolean,
            val walking: Boolean,
            val still: Boolean,
        ) : Command
        data class BluetoothAclChanged(
            val connected: Boolean,
            val name: String?,
            val address: String?,
            val isCarClass: Boolean,
        ) : Command
        data object StaleTimeout : Command
    }

    private const val MAX_PENDING_COMMANDS = 32

    private val _commands = MutableSharedFlow<Command>(
        replay = 0,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val commands: SharedFlow<Command> = _commands.asSharedFlow()

    // Отдельный живой поток для UI-таймера «Отменить» внутри DrivingForegroundService
    // (не пересекается с буфером холодного старта LocationEngine).
    private val _serviceEvents = MutableSharedFlow<Command>(
        replay = 0,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    internal val serviceEvents: SharedFlow<Command> = _serviceEvents.asSharedFlow()

    private val pendingLock = Any()
    private val pendingCommands = ArrayDeque<Command>()
    private var consumerAttached: Boolean = false

    private val _notificationState = MutableStateFlow(OngoingTripNotificationState())
    val notificationState: StateFlow<OngoingTripNotificationState> = _notificationState.asStateFlow()

    private val _isServiceRunning = MutableStateFlow(false)
    val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

    private val lastFixElapsedMs = AtomicLong(0L)
    private val tripActive = AtomicBoolean(false)
    private val manualTrip = AtomicBoolean(false)
    private val engineActive = AtomicBoolean(false)

    /** Поднимает headless-движок (`LocationEngine.startObserving()`) при холодном старте из сервиса или ресивера. */
    fun ensureHeadlessRuntime(context: Context) {
        val provider = context.applicationContext as? HeadlessRuntimeProvider ?: return
        runCatching { provider.ensureHeadlessStarted() }
    }

    fun emitCommand(command: Command) {
        _serviceEvents.tryEmit(command)
        val shouldEmitLive = synchronized(pendingLock) {
            if (consumerAttached) {
                true
            } else {
                while (pendingCommands.size >= MAX_PENDING_COMMANDS) {
                    pendingCommands.removeFirst()
                }
                pendingCommands.addLast(command)
                false
            }
        }
        if (shouldEmitLive) {
            _commands.tryEmit(command)
        }
    }

    fun markConsumerAttached() {
        synchronized(pendingLock) {
            consumerAttached = true
        }
    }

    fun markConsumerDetached() {
        synchronized(pendingLock) {
            consumerAttached = false
        }
    }

    fun drainPendingCommands(): List<Command> = synchronized(pendingLock) {
        if (pendingCommands.isEmpty()) return emptyList()
        val drained = pendingCommands.toList()
        pendingCommands.clear()
        drained
    }

    /** Атомарно помечает потребителя подключённым и вычитывает накопленные холодные команды без гонки. */
    fun attachConsumerAndDrain(): List<Command> = synchronized(pendingLock) {
        consumerAttached = true
        if (pendingCommands.isEmpty()) return emptyList()
        val drained = pendingCommands.toList()
        pendingCommands.clear()
        drained
    }

    fun updateNotificationState(state: OngoingTripNotificationState) {
        _notificationState.value = state
    }

    fun updateUndoReportFlag(canUndo: Boolean) {
        val cur = _notificationState.value
        if (cur.canUndoReport != canUndo) {
            _notificationState.value = cur.copy(canUndoReport = canUndo)
        }
    }

    fun noteMovementOrFix(elapsedMs: Long = SystemClock.elapsedRealtime()) {
        lastFixElapsedMs.set(elapsedMs)
    }

    fun lastFixAgeMs(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Long {
        val last = lastFixElapsedMs.get()
        return if (last == 0L) 0L else (nowElapsedMs - last).coerceAtLeast(0L)
    }

    fun setTripActive(active: Boolean, manual: Boolean = false) {
        tripActive.set(active)
        manualTrip.set(active && manual)
        if (active) noteMovementOrFix()
    }

    fun isTripActive(): Boolean = tripActive.get()

    fun isManualTrip(): Boolean = tripActive.get() && manualTrip.get()

    fun setEngineActive(active: Boolean) {
        engineActive.set(active)
    }

    fun isEngineActive(): Boolean = engineActive.get()

    internal fun setServiceRunning(running: Boolean) {
        _isServiceRunning.value = running
    }

    internal fun resetForTest() {
        synchronized(pendingLock) {
            consumerAttached = false
            pendingCommands.clear()
        }
        lastFixElapsedMs.set(0L)
        tripActive.set(false)
        manualTrip.set(false)
        engineActive.set(false)
        _isServiceRunning.value = false
        _notificationState.value = OngoingTripNotificationState()
    }
}

/**
 * Получатель нажатий на кнопки уведомлений («Радар!», «Отменить», «Звук», «Стоп»,
 * «Я за рулём / Я пассажир», ответы АГНКС).
 */
class DrivingNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        DrivingServiceBridge.ensureHeadlessRuntime(context)
        val notifier = NotificationController(context)
        when (action) {
            DrivingForegroundService.ACTION_REPORT_RADAR -> {
                DrivingServiceBridge.updateUndoReportFlag(true)
                DrivingServiceBridge.emitCommand(DrivingServiceBridge.Command.ReportRadar)
            }
            DrivingForegroundService.ACTION_UNDO_REPORT -> {
                DrivingServiceBridge.updateUndoReportFlag(false)
                DrivingServiceBridge.emitCommand(DrivingServiceBridge.Command.UndoReport)
            }
            DrivingForegroundService.ACTION_TOGGLE_SOUND -> {
                DrivingServiceBridge.emitCommand(DrivingServiceBridge.Command.ToggleSound)
            }
            DrivingForegroundService.ACTION_STOP_TRIP -> {
                DrivingServiceBridge.emitCommand(DrivingServiceBridge.Command.StopTrip)
                DrivingForegroundService.stop(context)
            }
            DrivingForegroundService.ACTION_CONFIRM_DRIVER -> {
                notifier.clearDriverCheckPrompt()
                CarLinkStateCache.clearPassengerSession(context)
                DrivingServiceBridge.emitCommand(DrivingServiceBridge.Command.ConfirmDriver)
                if (!DrivingServiceBridge.isEngineActive()) {
                    DrivingForegroundService.start(
                        context,
                        DrivingForegroundService.ACTION_START_TRIP,
                        fromBackground = true,
                    )
                }
            }
            DrivingForegroundService.ACTION_CONFIRM_PASSENGER -> {
                notifier.clearDriverCheckPrompt()
                val untilSec = (System.currentTimeMillis() / 1000.0) + AutoStartPolicy.PASSENGER_SESSION_SECONDS
                CarLinkStateCache.savePassengerUntil(context, untilSec)
                DrivingServiceBridge.emitCommand(DrivingServiceBridge.Command.ConfirmPassenger)
                DrivingForegroundService.stop(context)
            }
            DrivingForegroundService.ACTION_CNG_ANSWER -> {
                notifier.clearCngPrompt()
                val kind = intent.getStringExtra(DrivingForegroundService.EXTRA_CNG_KIND) ?: return
                val lat = intent.getDoubleExtra(DrivingForegroundService.EXTRA_LAT, Double.NaN)
                val lon = intent.getDoubleExtra(DrivingForegroundService.EXTRA_LON, Double.NaN)
                if (lat.isFinite() && lon.isFinite()) {
                    DrivingServiceBridge.emitCommand(DrivingServiceBridge.Command.CngAnswer(kind, lat, lon))
                }
            }
        }
    }
}

/**
 * Foreground Service активной поездки и фоновой охраны радаров (`FOREGROUND_SERVICE_TYPE_LOCATION`).
 *
 * - Поддерживает живое уведомление (`NotificationController`),
 * - Удерживает ограниченный `PARTIAL_WAKE_LOCK` на время активной поездки для стабильных GPS-фиксов при выключенном экране,
 * - Предоставляет 8-секундное окно «Отменить» после нажатия «Радар!»,
 * - Запускает сторож полного отказа GPS: если 5 минут (15 мин для ручной поездки) не приходит
 *   ни одного валидного GPS-фикса — аккуратно снимает foreground-уведомление и завершает сервис.
 */
class DrivingForegroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var notifications: NotificationController

    private var isPromotedForeground = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var undoWindowJob: Job? = null
    private var watchdogJob: Job? = null
    private var startedAtElapsedMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        DrivingServiceBridge.ensureHeadlessRuntime(this)
        notifications = NotificationController(this)
        notifications.ensureChannels()
        startedAtElapsedMs = SystemClock.elapsedRealtime()
        DrivingServiceBridge.noteMovementOrFix(startedAtElapsedMs)
        DrivingServiceBridge.setServiceRunning(true)

        // Обновляем живое уведомление при изменении телеметрии/состояния поездки.
        serviceScope.launch {
            DrivingServiceBridge.notificationState.collectLatest { state ->
                if (isPromotedForeground) {
                    notifications.updateOngoingTripNotification(state)
                }
            }
        }

        // Следим за кнопкой «Радар!» из DrivingNotificationReceiver, чтобы через 8 с вернуть кнопку обратно.
        serviceScope.launch {
            DrivingServiceBridge.serviceEvents.collect { cmd ->
                when (cmd) {
                    DrivingServiceBridge.Command.ReportRadar -> armUndoReportWindow()
                    DrivingServiceBridge.Command.UndoReport -> cancelUndoReportWindow()
                    else -> Unit
                }
            }
        }

        startStaleWatchdog()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START_TRIP

        if (action == ACTION_STOP_TRIP) {
            DrivingServiceBridge.emitCommand(DrivingServiceBridge.Command.StopTrip)
            if (isPromotedForeground) {
                stopServiceCleanly()
            } else {
                releaseWakeLock()
                stopSelf()
            }
            return START_NOT_STICKY
        }

        if (!promoteToForegroundIfNeeded()) {
            releaseWakeLock()
            stopSelf()
            return START_NOT_STICKY
        }

        when (action) {
            ACTION_START_TRIP -> {
                DrivingServiceBridge.noteMovementOrFix()
                DrivingServiceBridge.emitCommand(DrivingServiceBridge.Command.StartTrip)
            }
            ACTION_START_GUARD -> {
                DrivingServiceBridge.noteMovementOrFix()
            }
            ACTION_REPORT_RADAR -> {
                armUndoReportWindow()
                DrivingServiceBridge.emitCommand(DrivingServiceBridge.Command.ReportRadar)
            }
            ACTION_UNDO_REPORT -> {
                cancelUndoReportWindow()
                DrivingServiceBridge.emitCommand(DrivingServiceBridge.Command.UndoReport)
            }
            ACTION_TOGGLE_SOUND -> {
                DrivingServiceBridge.emitCommand(DrivingServiceBridge.Command.ToggleSound)
            }
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        undoWindowJob?.cancel()
        watchdogJob?.cancel()
        releaseWakeLock()
        DrivingServiceBridge.updateUndoReportFlag(false)
        DrivingServiceBridge.setServiceRunning(false)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun promoteToForegroundIfNeeded(): Boolean {
        if (isPromotedForeground) {
            acquireOrRefreshWakeLock()
            return true
        }
        if (!HybridLocationProvider.hasAnyLocationPermission(this)) {
            return false
        }
        val notification = notifications.buildOngoingTripNotification(DrivingServiceBridge.notificationState.value)
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else {
            0
        }
        return try {
            ServiceCompat.startForeground(
                this,
                NotificationController.ID_TRIP_ONGOING,
                notification,
                fgsType,
            )
            isPromotedForeground = true
            acquireOrRefreshWakeLock()
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        } catch (_: Throwable) {
            false
        }
    }

    private fun acquireOrRefreshWakeLock() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val wl = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                setReferenceCounted(false)
                wakeLock = this
            }
            wl.acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            wakeLock?.let { wl ->
                if (wl.isHeld) {
                    wl.release()
                }
            }
        }
        wakeLock = null
    }

    private fun armUndoReportWindow() {
        undoWindowJob?.cancel()
        DrivingServiceBridge.updateUndoReportFlag(true)
        undoWindowJob = serviceScope.launch {
            delay(UNDO_REPORT_WINDOW_MS)
            DrivingServiceBridge.updateUndoReportFlag(false)
        }
    }

    private fun cancelUndoReportWindow() {
        undoWindowJob?.cancel()
        undoWindowJob = null
        DrivingServiceBridge.updateUndoReportFlag(false)
    }

    private fun startStaleWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = serviceScope.launch {
            while (isActive) {
                delay(WATCHDOG_POLL_INTERVAL_MS)
                val now = SystemClock.elapsedRealtime()
                val ageMs = DrivingServiceBridge.lastFixAgeMs(now)
                val uptimeMs = (now - startedAtElapsedMs).coerceAtLeast(0L)
                val watchdogMs = if (DrivingServiceBridge.isManualTrip()) {
                    MANUAL_GPS_BLACKOUT_WATCHDOG_MS
                } else {
                    GPS_STALE_WATCHDOG_MS
                }
                // Стоячие GPS-фиксы в пробке обновляют lastFixElapsedMs каждую секунду,
                // поэтому срабатывает только при реальном полном отказе GPS.
                if (uptimeMs >= watchdogMs && ageMs >= watchdogMs) {
                    DrivingServiceBridge.emitCommand(DrivingServiceBridge.Command.StaleTimeout)
                    stopServiceCleanly()
                    break
                } else if (isPromotedForeground && ageMs < WATCHDOG_POLL_INTERVAL_MS * 2) {
                    // Безопасно продлеваем ограниченный wake lock на длинных междугородних поездках.
                    acquireOrRefreshWakeLock()
                }
            }
        }
    }

    private fun stopServiceCleanly() {
        isPromotedForeground = false
        releaseWakeLock()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    companion object {
        const val ACTION_START_TRIP = "uz.radarmap.location.ACTION_START_TRIP"
        const val ACTION_START_GUARD = "uz.radarmap.location.ACTION_START_GUARD"
        const val ACTION_STOP_TRIP = "uz.radarmap.location.ACTION_STOP_TRIP"
        const val ACTION_REPORT_RADAR = "uz.radarmap.location.ACTION_REPORT_RADAR"
        const val ACTION_UNDO_REPORT = "uz.radarmap.location.ACTION_UNDO_REPORT"
        const val ACTION_TOGGLE_SOUND = "uz.radarmap.location.ACTION_TOGGLE_SOUND"
        const val ACTION_CONFIRM_DRIVER = "uz.radarmap.location.ACTION_CONFIRM_DRIVER"
        const val ACTION_CONFIRM_PASSENGER = "uz.radarmap.location.ACTION_CONFIRM_PASSENGER"
        const val ACTION_CNG_ANSWER = "uz.radarmap.location.ACTION_CNG_ANSWER"

        const val EXTRA_CNG_KIND = "extra_cng_kind"
        const val EXTRA_LAT = "extra_lat"
        const val EXTRA_LON = "extra_lon"

        const val UNDO_REPORT_WINDOW_MS: Long = 8_000L
        const val GPS_STALE_WATCHDOG_MS: Long = 5 * 60 * 1_000L
        const val MANUAL_GPS_BLACKOUT_WATCHDOG_MS: Long = 15 * 60 * 1_000L
        private const val WATCHDOG_POLL_INTERVAL_MS: Long = 30_000L
        private const val WAKE_LOCK_TAG = "RadarMap:DrivingTrip"
        private const val WAKE_LOCK_TIMEOUT_MS: Long = 4L * 60L * 60L * 1_000L

        @JvmOverloads
        fun start(
            context: Context,
            action: String = ACTION_START_TRIP,
            fromBackground: Boolean = false,
        ): Boolean {
            if (action == ACTION_STOP_TRIP) {
                DrivingServiceBridge.emitCommand(DrivingServiceBridge.Command.StopTrip)
                stop(context)
                return true
            }
            if (!HybridLocationProvider.hasAnyLocationPermission(context)) return false
            if (fromBackground &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                !HybridLocationProvider.hasBackgroundLocationPermission(context)
            ) {
                NotificationController(context).showBackgroundStartPrompt(isUz = resolveIsUz(context))
                return false
            }
            val intent = Intent(context.applicationContext, DrivingForegroundService::class.java).apply {
                this.action = action
            }
            return try {
                ContextCompat.startForegroundService(context.applicationContext, intent)
                true
            } catch (_: SecurityException) {
                false
            } catch (_: IllegalStateException) {
                // Включает ForegroundServiceStartNotAllowedException на Android 12-16 (API 31+).
                false
            } catch (_: Throwable) {
                false
            }
        }

        fun stop(context: Context) {
            val app = context.applicationContext
            runCatching {
                app.stopService(Intent(app, DrivingForegroundService::class.java))
            }
        }

        private fun resolveIsUz(context: Context): Boolean {
            val lang = (context.applicationContext as? HeadlessRuntimeProvider)
                ?.sharedSettings?.current?.language
            return when (lang) {
                AppLanguage.UZ -> true
                AppLanguage.RU -> false
                AppLanguage.SYSTEM, null -> Locale.getDefault().language.startsWith("uz", ignoreCase = true)
            }
        }
    }
}
