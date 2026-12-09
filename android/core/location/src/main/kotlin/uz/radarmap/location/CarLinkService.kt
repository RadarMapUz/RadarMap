package uz.radarmap.location

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import uz.radarmap.data.AppSettings
import uz.radarmap.data.CarAudioDevice

/** Состояние подключения телефона к магнитоле автомобиля (Bluetooth CarLink). */
data class CarLinkState(
    val isLinked: Boolean = false,
    val connectedDeviceName: String? = null,
    val connectedDeviceAddress: String? = null,
    val isDisconnectGraceActive: Boolean = false,
    val bondedAudioDevices: List<CarAudioDevice> = emptyList(),
)

/** Лёгкий персистентный флаг CarLink для фонового `QuietAlertWorker` после холодного пробуждения. */
object CarLinkStateCache {
    private const val PREFS_NAME = "radarmap_carlink_cache"
    private const val KEY_LINKED = "is_linked"
    private const val KEY_UPDATED_MS = "updated_ms"
    private const val MAX_STALE_MS = 6 * 3600 * 1_000L

    fun save(context: Context, linked: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_LINKED, linked)
            .putLong(KEY_UPDATED_MS, System.currentTimeMillis())
            .apply()
    }

    fun isLinked(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val updated = prefs.getLong(KEY_UPDATED_MS, 0L)
        if (updated == 0L || (System.currentTimeMillis() - updated) > MAX_STALE_MS) return false
        return prefs.getBoolean(KEY_LINKED, false)
    }
}

/**
 * Служба определения подключения к своей машине по Bluetooth (`CarLinkService.swift`):
 * - слушает `ACTION_ACL_CONNECTED` / `ACTION_ACL_DISCONNECTED`,
 * - распознаёт автомобильное головное устройство (`BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO`)
 *   либо выбранный пользователем MAC-адрес из `AppSettings.knownCarDevices`,
 * - выдерживает 120-секундный grace-период после отключения (краткая остановка на АЗС/перезапуск ДВС),
 *   прежде чем сообщить о завершении поездки.
 */
class CarLinkService(
    context: Context,
    private val settings: AppSettings,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext
    private val bluetoothManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager

    private val _state = MutableStateFlow(CarLinkState())
    val state: StateFlow<CarLinkState> = _state.asStateFlow()

    var onCarConnected: ((deviceName: String, address: String) -> Unit)? = null
    var onCarDisconnectedAfterGrace: (() -> Unit)? = null

    private var registered = false
    private var disconnectGraceJob: Job? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent?) {
            when (intent?.action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val device = IntentCompat.getParcelableExtra(
                        intent,
                        BluetoothDevice.EXTRA_DEVICE,
                        BluetoothDevice::class.java,
                    ) ?: return
                    handleAclConnected(device)
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = IntentCompat.getParcelableExtra(
                        intent,
                        BluetoothDevice.EXTRA_DEVICE,
                        BluetoothDevice::class.java,
                    ) ?: return
                    handleAclDisconnected(device)
                }
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val btState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    if (btState == BluetoothAdapter.STATE_OFF || btState == BluetoothAdapter.STATE_TURNING_OFF) {
                        scheduleDisconnectGrace()
                    } else if (btState == BluetoothAdapter.STATE_ON) {
                        refreshBondedDevices()
                    }
                }
            }
        }
    }

    fun start() {
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        runCatching {
            ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
            registered = true
        }
        refreshBondedDevices()
    }

    fun stop() {
        disconnectGraceJob?.cancel()
        disconnectGraceJob = null
        if (!registered) return
        registered = false
        runCatching { appContext.unregisterReceiver(receiver) }
    }

    fun hasBluetoothConnectPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    /** Перечитывает список сопряжённых Bluetooth-аудиоустройств (для выбора магнитолы в настройках). */
    fun refreshBondedDevices() {
        if (!hasBluetoothConnectPermission()) return
        val adapter = bluetoothManager?.adapter ?: return
        val bonded = try {
            adapter.bondedDevices.orEmpty().mapNotNull { dev ->
                val address = dev.address ?: return@mapNotNull null
                val major = dev.bluetoothClass?.majorDeviceClass
                val deviceClass = dev.bluetoothClass?.deviceClass
                val isAudioOrCar = major == BluetoothClass.Device.Major.AUDIO_VIDEO ||
                    deviceClass == BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO
                if (!isAudioOrCar) return@mapNotNull null
                CarAudioDevice(id = address, name = dev.name?.takeIf { it.isNotBlank() } ?: address)
            }.sortedBy { it.name.lowercase() }
        } catch (_: SecurityException) {
            emptyList()
        }
        _state.value = _state.value.copy(bondedAudioDevices = bonded)
    }

    private fun handleAclConnected(device: BluetoothDevice) {
        if (!hasBluetoothConnectPermission()) return
        val info = readDeviceInfoSafely(device) ?: return
        if (!isMatchingCarDevice(info)) return

        disconnectGraceJob?.cancel()
        disconnectGraceJob = null

        val wasLinked = _state.value.isLinked
        _state.value = _state.value.copy(
            isLinked = true,
            connectedDeviceName = info.name,
            connectedDeviceAddress = info.address,
            isDisconnectGraceActive = false,
        )
        CarLinkStateCache.save(appContext, true)
        if (!wasLinked) {
            onCarConnected?.invoke(info.name, info.address)
        }
    }

    private fun handleAclDisconnected(device: BluetoothDevice) {
        if (!hasBluetoothConnectPermission()) return
        val info = readDeviceInfoSafely(device) ?: return
        val cur = _state.value
        val matchesCurrent = cur.connectedDeviceAddress != null &&
            cur.connectedDeviceAddress.equals(info.address, ignoreCase = true)
        if (!matchesCurrent && !isMatchingCarDevice(info)) return
        if (!cur.isLinked) return

        scheduleDisconnectGrace()
    }

    private fun scheduleDisconnectGrace() {
        if (!_state.value.isLinked) return
        disconnectGraceJob?.cancel()
        _state.value = _state.value.copy(isDisconnectGraceActive = true)
        disconnectGraceJob = scope.launch {
            delay(DISCONNECT_GRACE_MS)
            _state.value = _state.value.copy(
                isLinked = false,
                connectedDeviceName = null,
                connectedDeviceAddress = null,
                isDisconnectGraceActive = false,
            )
            CarLinkStateCache.save(appContext, false)
            onCarDisconnectedAfterGrace?.invoke()
        }
    }

    private data class DeviceInfo(
        val address: String,
        val name: String,
        val deviceClass: Int,
    )

    private fun readDeviceInfoSafely(device: BluetoothDevice): DeviceInfo? = try {
        val address = device.address ?: return null
        val name = device.name?.takeIf { it.isNotBlank() } ?: address
        val devClass = device.bluetoothClass?.deviceClass ?: 0
        DeviceInfo(address, name, devClass)
    } catch (_: SecurityException) {
        null
    }

    private fun isMatchingCarDevice(info: DeviceInfo): Boolean {
        val configured = settings.current.knownCarDevices
        if (configured.isNotEmpty()) {
            return configured.any {
                it.id.equals(info.address, ignoreCase = true) ||
                    it.name.equals(info.name, ignoreCase = true)
            }
        }
        return info.deviceClass == BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO
    }

    companion object {
        const val DISCONNECT_GRACE_MS: Long = 120_000L // 120 с на краткую остановку / перезапуск двигателя
    }
}
