package uz.radarmap.location

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Ступень производительности карты: FULL (60 FPS) -> REDUCED (30 FPS) -> MINIMAL (15 FPS). */
enum class PerformanceMode {
    FULL,
    REDUCED,
    MINIMAL,
}

/** Снимок состояния нагрева, заряда и рекомендуемого режима отрисовки карты. */
data class DeviceHealthState(
    val performanceMode: PerformanceMode = PerformanceMode.FULL,
    val heatMode: PerformanceMode = PerformanceMode.FULL,
    val maxFps: Int = 60,
    val pitchAllowed: Boolean = true,
    val batteryPercent: Int = 100,
    val isCharging: Boolean = false,
    val isPowerSaveMode: Boolean = false,
    val isSavingBattery: Boolean = false,
    val isOverheated: Boolean = false,
    val isWarm: Boolean = false,
)

/**
 * Монитор нагрева и батареи (зеркало `ThermalService.swift` + `AutoEconomy`):
 * - слушает `PowerManager.OnThermalStatusChangedListener` (API 29+),
 * - отслеживает уровень заряда, зарядку и режим энергосбережения (`isPowerSaveMode`),
 * - применяет гистерезис автоэконома (вход ≤ 20% без зарядки, выход ≥ 25% или на зарядке),
 * - рекомендует `PerformanceMode`, `maxFps` и `pitchAllowed` для MapLibre (голос и оповещения не урезаются никогда).
 */
class ThermalAndBatteryMonitor(context: Context) {
    private val appContext = context.applicationContext
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager

    private val _state = MutableStateFlow(DeviceHealthState())
    val state: StateFlow<DeviceHealthState> = _state.asStateFlow()

    private var registered = false
    private var thermalListenerRef: Any? = null
    private var heatMode: PerformanceMode = PerformanceMode.FULL
    private var isWarm: Boolean = false
    private var batteryPercent: Int = 100
    private var isCharging: Boolean = false
    private var isPowerSaveMode: Boolean = false
    private var savingBattery: Boolean = false

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_BATTERY_CHANGED -> applyBatteryIntent(intent)
                PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                    isPowerSaveMode = powerManager.isPowerSaveMode
                    recompute()
                }
            }
        }
    }

    fun start() {
        if (registered) return
        registered = true

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        val stickyBattery = runCatching {
            ContextCompat.registerReceiver(appContext, systemReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }.getOrNull()

        if (stickyBattery != null) {
            applyBatteryIntent(stickyBattery)
        } else {
            refreshNow()
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Api29Thermal.readCurrent(powerManager).let { (mode, warm) ->
                heatMode = mode
                isWarm = warm
            }
            thermalListenerRef = Api29Thermal.register(powerManager) { mode, warm ->
                heatMode = mode
                isWarm = warm
                recompute()
            }
        }
        recompute()
    }

    fun stop() {
        if (!registered) return
        registered = false
        runCatching { appContext.unregisterReceiver(systemReceiver) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            thermalListenerRef?.let { Api29Thermal.unregister(powerManager, it) }
            thermalListenerRef = null
        }
    }

    fun refreshNow() {
        isPowerSaveMode = powerManager.isPowerSaveMode
        val batteryIntent = runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        if (batteryIntent != null) {
            applyBatteryIntent(batteryIntent)
        } else {
            val bm = appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            if (pct != null && pct in 0..100) {
                batteryPercent = pct
            }
            isCharging = bm?.isCharging ?: false
            recompute()
        }
    }

    private fun applyBatteryIntent(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level >= 0 && scale > 0) {
            batteryPercent = ((level * 100) / scale).coerceIn(0, 100)
        }
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL ||
            plugged != 0
        isPowerSaveMode = powerManager.isPowerSaveMode
        recompute()
    }

    private fun recompute() {
        savingBattery = when {
            isPowerSaveMode -> true
            isCharging -> false
            batteryPercent <= AUTO_ECONOMY_ENTER_PERCENT -> true
            batteryPercent >= AUTO_ECONOMY_EXIT_PERCENT -> false
            else -> savingBattery
        }

        val batteryMode = if (savingBattery) PerformanceMode.REDUCED else PerformanceMode.FULL
        val combined = if (heatMode.ordinal >= batteryMode.ordinal) heatMode else batteryMode
        val maxFps = when (combined) {
            PerformanceMode.FULL -> FPS_FULL
            PerformanceMode.REDUCED -> FPS_REDUCED
            PerformanceMode.MINIMAL -> FPS_MINIMAL
        }
        val overheated = heatMode != PerformanceMode.FULL
        val pitchAllowed = combined == PerformanceMode.FULL && !isPowerSaveMode

        _state.value = DeviceHealthState(
            performanceMode = combined,
            heatMode = heatMode,
            maxFps = maxFps,
            pitchAllowed = pitchAllowed,
            batteryPercent = batteryPercent,
            isCharging = isCharging,
            isPowerSaveMode = isPowerSaveMode,
            isSavingBattery = savingBattery,
            isOverheated = overheated,
            isWarm = isWarm || overheated,
        )
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private object Api29Thermal {
        fun mapStatus(status: Int): Pair<PerformanceMode, Boolean> = when (status) {
            PowerManager.THERMAL_STATUS_NONE -> PerformanceMode.FULL to false
            PowerManager.THERMAL_STATUS_LIGHT,
            PowerManager.THERMAL_STATUS_MODERATE,
            -> PerformanceMode.FULL to true
            PowerManager.THERMAL_STATUS_SEVERE -> PerformanceMode.REDUCED to true
            PowerManager.THERMAL_STATUS_CRITICAL,
            PowerManager.THERMAL_STATUS_EMERGENCY,
            PowerManager.THERMAL_STATUS_SHUTDOWN,
            -> PerformanceMode.MINIMAL to true
            else -> PerformanceMode.FULL to false
        }

        fun readCurrent(pm: PowerManager): Pair<PerformanceMode, Boolean> =
            runCatching { mapStatus(pm.currentThermalStatus) }.getOrDefault(PerformanceMode.FULL to false)

        fun register(
            pm: PowerManager,
            onChange: (PerformanceMode, Boolean) -> Unit,
        ): Any? {
            val listener = PowerManager.OnThermalStatusChangedListener { status ->
                val (mode, warm) = mapStatus(status)
                onChange(mode, warm)
            }
            return runCatching {
                pm.addThermalStatusListener(listener)
                listener
            }.getOrNull()
        }

        fun unregister(pm: PowerManager, ref: Any) {
            val listener = ref as? PowerManager.OnThermalStatusChangedListener ?: return
            runCatching { pm.removeThermalStatusListener(listener) }
        }
    }

    companion object {
        const val AUTO_ECONOMY_ENTER_PERCENT: Int = 20
        const val AUTO_ECONOMY_EXIT_PERCENT: Int = 25
        const val FPS_FULL: Int = 60
        const val FPS_REDUCED: Int = 30
        const val FPS_MINIMAL: Int = 15
    }
}
