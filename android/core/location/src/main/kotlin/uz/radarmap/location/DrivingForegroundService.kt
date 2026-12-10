package uz.radarmap.location

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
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
import uz.radarmap.domain.AutoStartPolicy
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Общий мост команд и состояния между `DrivingForegroundService`, `DrivingNotificationReceiver`
 * и `LocationEngine` без жёсткой связности на Activity/ViewModel.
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

    private val _commands = MutableSharedFlow<Command>(
        replay = 0,
        extraBufferCapacity = 24,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val commands: SharedFlow<Command> = _commands.asSharedFlow()

    private val _notificationState = MutableStateFlow(OngoingTripNotificationState())
    val notificationState: StateFlow<OngoingTripNotificationState> = _notificationState.asStateFlow()

    private val _isServiceRunning = MutableStateFlow(false)
    val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

    private val lastFixElapsedMs = AtomicLong(0L)
    private val tripActive = AtomicBoolean(false)
    private val engineActive = AtomicBoolean(false)

    fun emitCommand(command: Command) {
        _commands.tryEmit(command)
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

    fun setTripActive(active: Boolean) {
        tripActive.set(active)
        if (active) noteMovementOrFix()
    }

    fun isTripActive(): Boolean = tripActive.get()

    fun setEngineActive(active: Boolean) {
        engineActive.set(active)
    }

    fun isEngineActive(): Boolean = engineActive.get()

    internal fun setServiceRunning(running: Boolean) {
        _isServiceRunning.value = running
    }
}

/**
 * Получатель нажатий на кнопки уведомлений («Радар!», «Отменить», «Звук», «Стоп»,
 * «Я за рулём / Я пассажир», ответы АГНКС).
 */
class DrivingNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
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
                    DrivingForegroundService.start(context, DrivingForegroundService.ACTION_START_TRIP)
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
 * - Предоставляет 8-секундное окно «Отменить» после нажатия «Радар!»,
 * - Запускает 5-минутный сторож тишины GPS: если в простое 5 минут нет фиксов/движения —
 *   аккуратно снимает foreground-уведомление и завершает сервис, чтобы не расходовать батарею.
 */
class DrivingForegroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var notifications: NotificationController

    private var isPromotedForeground = false
    private var undoWindowJob: Job? = null
    private var watchdogJob: Job? = null
    private var startedAtElapsedMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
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
            DrivingServiceBridge.commands.collect { cmd ->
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
            stopServiceCleanly()
            return START_NOT_STICKY
        }

        if (!promoteToForegroundIfNeeded()) {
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
        DrivingServiceBridge.updateUndoReportFlag(false)
        DrivingServiceBridge.setServiceRunning(false)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun promoteToForegroundIfNeeded(): Boolean {
        if (isPromotedForeground) return true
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
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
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
                // Если 5 минут нет ни GPS-фиксов, ни движения — останавливаемся, чтобы не жечь батарею.
                if (uptimeMs >= GPS_STALE_WATCHDOG_MS && ageMs >= GPS_STALE_WATCHDOG_MS) {
                    DrivingServiceBridge.emitCommand(DrivingServiceBridge.Command.StaleTimeout)
                    stopServiceCleanly()
                    break
                }
            }
        }
    }

    private fun stopServiceCleanly() {
        isPromotedForeground = false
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
        private const val WATCHDOG_POLL_INTERVAL_MS: Long = 30_000L

        fun start(context: Context, action: String = ACTION_START_TRIP): Boolean {
            if (!HybridLocationProvider.hasAnyLocationPermission(context)) return false
            val intent = Intent(context.applicationContext, DrivingForegroundService::class.java).apply {
                this.action = action
            }
            return try {
                ContextCompat.startForegroundService(context.applicationContext, intent)
                true
            } catch (_: SecurityException) {
                false
            } catch (_: IllegalStateException) {
                // Включает ForegroundServiceStartNotAllowedException на Android 12-15 (API 31+).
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
    }
}
