package uz.radarmap.location

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionEvent
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import uz.radarmap.data.TripStartMode
import uz.radarmap.domain.AutoStartPolicy
import uz.radarmap.domain.QuietAlertGate

/**
 * Служба аппаратного распознавания поездок через Google Play Services Activity Recognition
 * (`IN_VEHICLE`, `WALKING`, `RUNNING`, `ON_BICYCLE`, `STILL`).
 *
 * Позволяет определять начало вождения и выход из машины в фоне без постоянного GPS,
 * в том числе в автомобилях без Bluetooth-магнитолы и Android Auto. На устройствах без GMS
 * или без разрешения `ACTIVITY_RECOGNITION` безопасно отключается (no-op).
 */
class MotionActivityService(context: Context) {
    private val appContext = context.applicationContext
    private val lock = Any()

    @Volatile
    private var registered = false

    val isSupported: Boolean by lazy {
        runCatching {
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(appContext) ==
                ConnectionResult.SUCCESS
        }.getOrDefault(false)
    }

    val isRegistered: Boolean
        get() = registered

    fun hasActivityRecognitionPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACTIVITY_RECOGNITION) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    fun start(): Boolean {
        if (!isSupported || !hasActivityRecognitionPermission()) return false
        synchronized(lock) {
            if (registered) return true
            val transitions = listOf(
                ActivityTransition.Builder()
                    .setActivityType(DetectedActivity.IN_VEHICLE)
                    .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER)
                    .build(),
                ActivityTransition.Builder()
                    .setActivityType(DetectedActivity.IN_VEHICLE)
                    .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_EXIT)
                    .build(),
                ActivityTransition.Builder()
                    .setActivityType(DetectedActivity.WALKING)
                    .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER)
                    .build(),
                ActivityTransition.Builder()
                    .setActivityType(DetectedActivity.RUNNING)
                    .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER)
                    .build(),
                ActivityTransition.Builder()
                    .setActivityType(DetectedActivity.ON_BICYCLE)
                    .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER)
                    .build(),
                ActivityTransition.Builder()
                    .setActivityType(DetectedActivity.STILL)
                    .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER)
                    .build(),
            )
            val request = ActivityTransitionRequest(transitions)
            val pendingIntent = transitionPendingIntent(appContext)
            return try {
                registered = true
                ActivityRecognition.getClient(appContext)
                    .requestActivityTransitionUpdates(request, pendingIntent)
                    .addOnFailureListener {
                        synchronized(lock) { registered = false }
                    }
                true
            } catch (_: SecurityException) {
                registered = false
                false
            } catch (_: Throwable) {
                registered = false
                false
            }
        }
    }

    fun stop() {
        val shouldRemove = synchronized(lock) {
            if (!registered) {
                false
            } else {
                registered = false
                true
            }
        }
        if (!shouldRemove || !isSupported) return
        runCatching {
            ActivityRecognition.getClient(appContext)
                .removeActivityTransitionUpdates(transitionPendingIntent(appContext))
        }
    }

    fun syncEnabled(usesMotion: Boolean) {
        if (usesMotion) start() else stop()
    }

    companion object {
        const val ACTION_ACTIVITY_TRANSITION = "uz.radarmap.location.ACTION_ACTIVITY_TRANSITION"
        private const val TRANSITION_REQ_CODE = 4202

        fun transitionPendingIntent(context: Context): PendingIntent {
            val app = context.applicationContext
            val intent = Intent(app, ActivityTransitionReceiver::class.java).apply {
                action = ACTION_ACTIVITY_TRANSITION
            }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            return PendingIntent.getBroadcast(app, TRANSITION_REQ_CODE, intent, flags)
        }
    }
}

/**
 * Статический приёмник переходов `ActivityTransitionResult`:
 * - записывает сэмплы [QuietAlertGate.MotionSample] в [MotionLogStore] для тихого фона;
 * - передаёт событие [DrivingServiceBridge.Command.MotionTransition] в живой [LocationEngine];
 * - при холодном пробуждении в фоне по `IN_VEHICLE ENTER` (когда движок не запущен)
 *   показывает уведомление «Едете за рулём?» без рискованного фонового запуска FGS.
 */
class ActivityTransitionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null || !ActivityTransitionResult.hasResult(intent)) return
        val result = runCatching { ActivityTransitionResult.extractResult(intent) }.getOrNull() ?: return
        val events = result.transitionEvents.orEmpty()
        if (events.isEmpty()) return

        val appContext = context.applicationContext
        DrivingServiceBridge.ensureHeadlessRuntime(appContext)
        val sorted = events.sortedBy { it.elapsedRealTimeNanos }
        val nowEpochSec = System.currentTimeMillis() / 1000.0
        val nowElapsedNanos = SystemClock.elapsedRealtimeNanos()

        val samples = ArrayList<QuietAlertGate.MotionSample>(sorted.size)
        var inVehicle = false
        var walking = false
        var still = false
        var hasInVehicleEnter = false

        for (event in sorted) {
            val eventSec = eventEpochSec(event, nowEpochSec, nowElapsedNanos)
            val isEnter = event.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER
            val isExit = event.transitionType == ActivityTransition.ACTIVITY_TRANSITION_EXIT

            if (isEnter) {
                when (event.activityType) {
                    DetectedActivity.IN_VEHICLE -> {
                        inVehicle = true
                        walking = false
                        still = false
                        hasInVehicleEnter = true
                        samples.add(QuietAlertGate.MotionSample(startSec = eventSec, automotive = true, confident = true))
                    }
                    DetectedActivity.WALKING -> {
                        inVehicle = false
                        walking = true
                        still = false
                        samples.add(QuietAlertGate.MotionSample(startSec = eventSec, walking = true, confident = true))
                    }
                    DetectedActivity.RUNNING -> {
                        inVehicle = false
                        walking = true
                        still = false
                        samples.add(QuietAlertGate.MotionSample(startSec = eventSec, running = true, confident = true))
                    }
                    DetectedActivity.ON_BICYCLE -> {
                        inVehicle = false
                        walking = true
                        still = false
                        samples.add(QuietAlertGate.MotionSample(startSec = eventSec, cycling = true, confident = true))
                    }
                    DetectedActivity.STILL -> {
                        inVehicle = false
                        walking = false
                        still = true
                        samples.add(QuietAlertGate.MotionSample(startSec = eventSec, stationary = true, confident = true))
                    }
                }
            } else if (isExit && event.activityType == DetectedActivity.IN_VEHICLE) {
                inVehicle = false
                samples.add(QuietAlertGate.MotionSample(startSec = eventSec, automotive = false, confident = true))
            }
        }

        DrivingServiceBridge.emitCommand(
            DrivingServiceBridge.Command.MotionTransition(
                inVehicle = inVehicle,
                walking = walking,
                still = still,
            ),
        )

        if (hasInVehicleEnter && !DrivingServiceBridge.isTripActive() && !DrivingServiceBridge.isEngineActive()) {
            val modeName = CarLinkStateCache.tripStartModeName(appContext)
            val usesMotion = modeName == null ||
                modeName == TripStartMode.AUTO.name ||
                modeName == TripStartMode.SMART.name
            if (usesMotion && !CarLinkStateCache.isPassengerActive(appContext, nowEpochSec)) {
                NotificationController(appContext).showDriverCheckPrompt(
                    autoStartSeconds = AutoStartPolicy.DEFAULT_CONFIRM_SECONDS,
                )
            }
        }

        if (samples.isNotEmpty()) {
            val pending = goAsync()
            receiverScope.launch {
                try {
                    val store = MotionLogStore(appContext)
                    for (sample in samples) {
                        store.recordMotion(sample, nowEpochSec)
                    }
                } finally {
                    pending.finish()
                }
            }
        }
    }

    private fun eventEpochSec(
        event: ActivityTransitionEvent,
        nowEpochSec: Double,
        nowElapsedNanos: Long,
    ): Double {
        val nanos = event.elapsedRealTimeNanos
        return if (nanos > 0L) {
            val ageSec = ((nowElapsedNanos - nanos) / 1e9).coerceAtLeast(0.0)
            nowEpochSec - ageSec
        } else {
            nowEpochSec
        }
    }

    companion object {
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
