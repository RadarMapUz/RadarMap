package uz.radarmap.location

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import uz.radarmap.data.AppSettings
import uz.radarmap.data.CarAudioDevice
import uz.radarmap.data.TripStartMode
import uz.radarmap.domain.CarLinkPolicy

/** Состояние подключения телефона к магнитоле автомобиля (Bluetooth CarLink). */
data class CarLinkState(
    val isLinked: Boolean = false,
    val connectedDeviceName: String? = null,
    val connectedDeviceAddress: String? = null,
    val isDisconnectGraceActive: Boolean = false,
    val bondedAudioDevices: List<CarAudioDevice> = emptyList(),
    val activeAudioDeviceName: String? = null,
    val activeAudioDeviceAddress: String? = null,
)

/**
 * Лёгкий персистентный кэш CarLink и настроек распознавания для фоновых `BroadcastReceiver`
 * и `QuietAlertWorker` после холодного пробуждения без блокировки на DataStore.
 */
object CarLinkStateCache {
    private const val PREFS_NAME = "radarmap_carlink_cache"
    private const val KEY_LINKED = "is_linked"
    private const val KEY_UPDATED_MS = "updated_ms"
    private const val KEY_CONFIGURED_IDS = "configured_ids"
    private const val KEY_CONFIGURED_NAMES = "configured_names"
    private const val KEY_LEARNED_NAMES = "learned_names"
    private const val KEY_TRIP_START_MODE = "trip_start_mode"
    private const val KEY_PASSENGER_UNTIL_SEC = "passenger_until_sec"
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

    fun saveRecognitionConfig(
        context: Context,
        configuredIds: Set<String>,
        configuredNames: Set<String>,
        learnedNames: Set<String>,
        tripStartModeName: String? = null,
    ) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_CONFIGURED_IDS, configuredIds.toSet())
            .putStringSet(KEY_CONFIGURED_NAMES, configuredNames.toSet())
            .putStringSet(KEY_LEARNED_NAMES, learnedNames.toSet())
            .apply {
                if (tripStartModeName != null) {
                    putString(KEY_TRIP_START_MODE, tripStartModeName)
                }
            }
            .apply()
    }

    fun configuredIds(context: Context): Set<String> =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(KEY_CONFIGURED_IDS, null)
            .orEmpty()
            .toSet()

    fun configuredNames(context: Context): Set<String> =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(KEY_CONFIGURED_NAMES, null)
            .orEmpty()
            .toSet()

    fun learnedNames(context: Context): Set<String> =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(KEY_LEARNED_NAMES, null)
            .orEmpty()
            .toSet()

    fun tripStartModeName(context: Context): String? =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_TRIP_START_MODE, null)

    fun savePassengerUntil(context: Context, untilEpochSec: Double) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_PASSENGER_UNTIL_SEC, untilEpochSec.toRawBits())
            .apply()
    }

    fun passengerUntilSec(context: Context): Double? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_PASSENGER_UNTIL_SEC)) return null
        val v = Double.fromBits(prefs.getLong(KEY_PASSENGER_UNTIL_SEC, 0L))
        return v.takeIf { it.isFinite() && it > 0.0 }
    }

    fun clearPassengerSession(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_PASSENGER_UNTIL_SEC)
            .apply()
    }

    fun isPassengerActive(
        context: Context,
        nowEpochSec: Double = System.currentTimeMillis() / 1000.0,
    ): Boolean {
        val until = passengerUntilSec(context) ?: return false
        if (nowEpochSec >= until) {
            clearPassengerSession(context)
            return false
        }
        return true
    }
}

/**
 * Служба определения подключения к своей машине по Bluetooth (`CarLinkService` v2):
 * - при старте немедленно опрашивает уже подключённые Bluetooth-аудиовыходы через
 *   `AudioManager.getDevices(GET_DEVICES_OUTPUTS)` и профили `A2DP`/`HEADSET`;
 * - отслеживает имя и адрес ЛЮБОГО активного Bluetooth-аудиоустройства (для самообучения
 *   обычных магнитол/FM-трансмиттеров без класса `CAR_AUDIO`, отфильтровывая наушники через
 *   [CarLinkPolicy.looksLikeHeadphones]);
 * - распознаёт автомобиль через [CarLinkPolicy.isRecognizedCar] по выбранным устройствам,
 *   выученным именам и классу `AUDIO_VIDEO_CAR_AUDIO`;
 * - слушает `ACTION_ACL_CONNECTED` / `ACTION_ACL_DISCONNECTED` и выдерживает 120-секундный
 *   grace-период после отключения.
 */
class CarLinkService(
    context: Context,
    private val settings: AppSettings,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext
    private val bluetoothManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val _state = MutableStateFlow(CarLinkState())
    val state: StateFlow<CarLinkState> = _state.asStateFlow()

    var onCarConnected: ((deviceName: String, address: String) -> Unit)? = null
    var onCarDisconnectedAfterGrace: (() -> Unit)? = null

    private val stateLock = Any()
    @Volatile
    private var registered = false
    private var disconnectGraceJob: Job? = null
    private var settingsJob: Job? = null
    private var activeAudioIsCarClass: Boolean = false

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
                        clearActiveAudioDevice()
                        scheduleDisconnectGrace()
                    } else if (btState == BluetoothAdapter.STATE_ON) {
                        refreshBondedDevices()
                        probeConnectedAudioDevices()
                    }
                }
            }
        }
    }

    fun start() {
        synchronized(stateLock) {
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
        }

        settingsJob?.cancel()
        settingsJob = scope.launch {
            settings.state.collectLatest { st ->
                val isEmptyDefault = st.knownCarDevices.isEmpty() &&
                    st.learnedCarAudioNames.isEmpty() &&
                    st.tripStartMode == TripStartMode.SMART
                if (isEmptyDefault) {
                    // Не затираем кэш CarLink пустым начальным снимком до гидратации DataStore.
                    delay(SETTINGS_CACHE_DEBOUNCE_MS)
                }
                syncRecognitionCache(st)
                reevaluateActiveAudioDevice()
            }
        }

        refreshBondedDevices()
        probeConnectedAudioDevices()
    }

    fun stop() {
        settingsJob?.cancel()
        settingsJob = null
        val shouldUnregister = synchronized(stateLock) {
            disconnectGraceJob?.cancel()
            disconnectGraceJob = null
            if (!registered) {
                false
            } else {
                registered = false
                true
            }
        }
        if (shouldUnregister) {
            runCatching { appContext.unregisterReceiver(receiver) }
        }
    }

    fun hasBluetoothConnectPermission(): Boolean = hasBluetoothConnectPermission(appContext)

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
        synchronized(stateLock) {
            _state.value = _state.value.copy(bondedAudioDevices = bonded)
        }
    }

    /**
     * Немедленно опрашивает уже подключённые Bluetooth-аудиовыходы через `AudioManager`
     * и (при наличии `BLUETOOTH_CONNECT`) через системные профили `A2DP` и `HEADSET`.
     */
    fun probeConnectedAudioDevices() {
        val detected = collectAudioManagerBluetoothDevices()
        if (detected.isNotEmpty()) {
            applyDetectedAudioDevices(detected)
        }
        probeBluetoothProfileProxies()
    }

    /**
     * Если прямо сейчас активно Bluetooth-аудиоустройство и его имя не похоже на наушники,
     * запоминает его как магнитолу пользователя и переводит CarLink в состояние `isLinked = true`.
     */
    suspend fun learnCurrentAudioDeviceIfCar(): Boolean {
        if (_state.value.activeAudioDeviceName.isNullOrBlank()) {
            val detected = collectAudioManagerBluetoothDevices()
            if (detected.isNotEmpty()) {
                applyDetectedAudioDevices(detected)
            }
        }
        val activeName = _state.value.activeAudioDeviceName?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        if (CarLinkPolicy.looksLikeHeadphones(activeName)) return false

        settings.addLearnedCarAudioName(activeName)

        val st = settings.current
        val updatedLearned = st.learnedCarAudioNames + activeName
        CarLinkStateCache.saveRecognitionConfig(
            context = appContext,
            configuredIds = st.knownCarDevices.map { it.id }.toSet(),
            configuredNames = st.knownCarDevices.map { it.name }.toSet(),
            learnedNames = updatedLearned,
            tripStartModeName = st.tripStartMode.name,
        )

        synchronized(stateLock) {
            disconnectGraceJob?.cancel()
            disconnectGraceJob = null
            val cur = _state.value
            val address = cur.activeAudioDeviceAddress ?: cur.connectedDeviceAddress
            _state.value = cur.copy(
                isLinked = true,
                connectedDeviceName = activeName,
                connectedDeviceAddress = address,
                isDisconnectGraceActive = false,
            )
        }
        CarLinkStateCache.save(appContext, true)
        return true
    }

    /** Обрабатывает событие от статического [BluetoothCarReceiver] (идемпотентно). */
    fun handleExternalAclEvent(
        connected: Boolean,
        deviceName: String?,
        deviceAddress: String?,
        isCarAudioClass: Boolean,
    ) {
        val info = DeviceInfo(
            address = deviceAddress?.trim()?.takeIf { it.isNotEmpty() },
            name = deviceName?.trim()?.takeIf { it.isNotEmpty() } ?: deviceAddress?.trim(),
            isCarAudioClass = isCarAudioClass,
        )
        if (connected) {
            handleDeviceConnected(info)
        } else {
            handleDeviceDisconnected(info)
        }
    }

    private fun handleAclConnected(device: BluetoothDevice) {
        if (!hasBluetoothConnectPermission()) return
        val info = readDeviceInfoSafely(device) ?: return
        handleDeviceConnected(info)
    }

    private fun handleAclDisconnected(device: BluetoothDevice) {
        if (!hasBluetoothConnectPermission()) return
        val info = readDeviceInfoSafely(device) ?: return
        handleDeviceDisconnected(info)
    }

    private fun handleDeviceConnected(info: DeviceInfo) {
        val recognized = isRecognizedCar(info)
        var fireConnected: Pair<String, String>? = null

        synchronized(stateLock) {
            val cur = _state.value
            val shouldPromoteActive = recognized ||
                cur.activeAudioDeviceName == null ||
                (info.name != null && !CarLinkPolicy.looksLikeHeadphones(info.name))

            var nextState = if (shouldPromoteActive && (info.name != null || info.address != null)) {
                activeAudioIsCarClass = info.isCarAudioClass
                cur.copy(
                    activeAudioDeviceName = info.name ?: cur.activeAudioDeviceName,
                    activeAudioDeviceAddress = info.address ?: cur.activeAudioDeviceAddress,
                )
            } else {
                cur
            }

            if (recognized) {
                disconnectGraceJob?.cancel()
                disconnectGraceJob = null
                val wasLinked = nextState.isLinked
                val resolvedName = info.name ?: info.address ?: nextState.connectedDeviceName.orEmpty()
                val resolvedAddress = info.address ?: nextState.connectedDeviceAddress.orEmpty()
                nextState = nextState.copy(
                    isLinked = true,
                    connectedDeviceName = resolvedName.takeIf { it.isNotEmpty() },
                    connectedDeviceAddress = resolvedAddress.takeIf { it.isNotEmpty() },
                    isDisconnectGraceActive = false,
                )
                if (!wasLinked) {
                    fireConnected = resolvedName to resolvedAddress
                }
            }
            _state.value = nextState
        }

        if (recognized) {
            CarLinkStateCache.save(appContext, true)
        }
        fireConnected?.let { (name, address) ->
            onCarConnected?.invoke(name, address)
        }
    }

    private fun handleDeviceDisconnected(info: DeviceInfo) {
        val recognized = isRecognizedCar(info)
        var shouldGrace = false

        synchronized(stateLock) {
            val cur = _state.value
            val matchesActive = matchesIdentity(
                cur.activeAudioDeviceAddress,
                cur.activeAudioDeviceName,
                info.address,
                info.name,
            )
            if (matchesActive) {
                activeAudioIsCarClass = false
                _state.value = cur.copy(
                    activeAudioDeviceName = null,
                    activeAudioDeviceAddress = null,
                )
            }

            val matchesConnected = matchesIdentity(
                cur.connectedDeviceAddress,
                cur.connectedDeviceName,
                info.address,
                info.name,
            )
            if (cur.isLinked && (matchesConnected || recognized)) {
                shouldGrace = true
            }
        }

        if (shouldGrace) {
            scheduleDisconnectGrace()
        } else {
            // Если отключилось одно из устройств, проверим оставшиеся активные BT-аудиовыходы.
            val remaining = collectAudioManagerBluetoothDevices()
            if (remaining.isNotEmpty()) {
                applyDetectedAudioDevices(remaining)
            }
        }
    }

    private fun clearActiveAudioDevice() {
        synchronized(stateLock) {
            activeAudioIsCarClass = false
            _state.value = _state.value.copy(
                activeAudioDeviceName = null,
                activeAudioDeviceAddress = null,
            )
        }
    }

    private fun reevaluateActiveAudioDevice() {
        var fireConnected: Pair<String, String>? = null
        var linkedNow = false

        synchronized(stateLock) {
            val cur = _state.value
            val name = cur.activeAudioDeviceName ?: cur.connectedDeviceName
            val address = cur.activeAudioDeviceAddress ?: cur.connectedDeviceAddress
            if (name == null && address == null) return
            val info = DeviceInfo(address = address, name = name, isCarAudioClass = activeAudioIsCarClass)
            if (isRecognizedCar(info)) {
                linkedNow = true
                disconnectGraceJob?.cancel()
                disconnectGraceJob = null
                val wasLinked = cur.isLinked
                val resolvedName = name ?: address.orEmpty()
                val resolvedAddress = address.orEmpty()
                _state.value = cur.copy(
                    isLinked = true,
                    connectedDeviceName = resolvedName.takeIf { it.isNotEmpty() },
                    connectedDeviceAddress = resolvedAddress.takeIf { it.isNotEmpty() },
                    isDisconnectGraceActive = false,
                )
                if (!wasLinked) {
                    fireConnected = resolvedName to resolvedAddress
                }
            }
        }

        if (linkedNow) {
            CarLinkStateCache.save(appContext, true)
        }
        fireConnected?.let { (name, address) ->
            onCarConnected?.invoke(name, address)
        }
    }

    private fun scheduleDisconnectGrace() {
        synchronized(stateLock) {
            if (!_state.value.isLinked) return
            if (disconnectGraceJob?.isActive == true) return
            _state.value = _state.value.copy(isDisconnectGraceActive = true)
            disconnectGraceJob = scope.launch {
                delay(DISCONNECT_GRACE_MS)
                val fired = synchronized(stateLock) {
                    if (!_state.value.isLinked) {
                        false
                    } else {
                        _state.value = _state.value.copy(
                            isLinked = false,
                            connectedDeviceName = null,
                            connectedDeviceAddress = null,
                            isDisconnectGraceActive = false,
                        )
                        disconnectGraceJob = null
                        true
                    }
                }
                if (fired) {
                    CarLinkStateCache.save(appContext, false)
                    onCarDisconnectedAfterGrace?.invoke()
                }
            }
        }
    }

    private fun collectAudioManagerBluetoothDevices(): List<DeviceInfo> {
        val manager = audioManager ?: return emptyList()
        val outputs = runCatching { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }
            .getOrNull()
            ?: return emptyList()

        val bondedInfo = readBondedDevicesMapSafely()
        val result = ArrayList<DeviceInfo>()
        for (dev in outputs) {
            if (!isBluetoothAudioOutputType(dev.type)) continue
            val rawName = dev.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val rawAddress = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                dev.address?.trim()?.takeIf { it.isNotEmpty() && it != INVALID_BT_ADDRESS }
            } else {
                null
            }
            val matchedBonded = bondedInfo.firstOrNull { b ->
                (rawAddress != null && b.address != null && b.address.equals(rawAddress, ignoreCase = true)) ||
                    (rawName != null && b.name != null && b.name.equals(rawName, ignoreCase = true))
            }
            val resolvedName = rawName ?: matchedBonded?.name ?: rawAddress
            val resolvedAddress = rawAddress ?: matchedBonded?.address
            val isCarClass = matchedBonded?.isCarAudioClass == true
            if (resolvedName != null || resolvedAddress != null) {
                result.add(
                    DeviceInfo(
                        address = resolvedAddress,
                        name = resolvedName,
                        isCarAudioClass = isCarClass,
                    ),
                )
            }
        }
        return result
    }

    private fun probeBluetoothProfileProxies() {
        if (!hasBluetoothConnectPermission()) return
        val adapter = bluetoothManager?.adapter ?: return
        if (runCatching { !adapter.isEnabled }.getOrDefault(true)) return

        for (profile in intArrayOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET)) {
            try {
                adapter.getProfileProxy(
                    appContext,
                    object : BluetoothProfile.ServiceListener {
                        override fun onServiceConnected(p: Int, proxy: BluetoothProfile) {
                            try {
                                if (!registered) return
                                val devices = try {
                                    proxy.connectedDevices.orEmpty().mapNotNull { readDeviceInfoSafely(it) }
                                } catch (_: SecurityException) {
                                    emptyList()
                                }
                                if (devices.isNotEmpty()) {
                                    applyDetectedAudioDevices(devices)
                                }
                            } finally {
                                runCatching { adapter.closeProfileProxy(p, proxy) }
                            }
                        }

                        override fun onServiceDisconnected(p: Int) = Unit
                    },
                    profile,
                )
            } catch (_: SecurityException) {
            } catch (_: Throwable) {
            }
        }
    }

    private fun applyDetectedAudioDevices(devices: List<DeviceInfo>) {
        if (devices.isEmpty()) return
        val recognizedCar = devices.firstOrNull { isRecognizedCar(it) }
        val preferredActive = recognizedCar
            ?: devices.firstOrNull { it.name != null && !CarLinkPolicy.looksLikeHeadphones(it.name) }
            ?: devices.first()

        var fireConnected: Pair<String, String>? = null
        synchronized(stateLock) {
            val cur = _state.value
            activeAudioIsCarClass = preferredActive.isCarAudioClass
            var nextState = cur.copy(
                activeAudioDeviceName = preferredActive.name ?: cur.activeAudioDeviceName,
                activeAudioDeviceAddress = preferredActive.address ?: cur.activeAudioDeviceAddress,
            )
            if (recognizedCar != null) {
                disconnectGraceJob?.cancel()
                disconnectGraceJob = null
                val wasLinked = cur.isLinked
                val resolvedName = recognizedCar.name ?: recognizedCar.address.orEmpty()
                val resolvedAddress = recognizedCar.address.orEmpty()
                nextState = nextState.copy(
                    isLinked = true,
                    connectedDeviceName = resolvedName.takeIf { it.isNotEmpty() },
                    connectedDeviceAddress = resolvedAddress.takeIf { it.isNotEmpty() },
                    isDisconnectGraceActive = false,
                )
                if (!wasLinked) {
                    fireConnected = resolvedName to resolvedAddress
                }
            }
            _state.value = nextState
        }

        if (recognizedCar != null) {
            CarLinkStateCache.save(appContext, true)
        }
        fireConnected?.let { (name, address) ->
            onCarConnected?.invoke(name, address)
        }
    }

    private fun readBondedDevicesMapSafely(): List<DeviceInfo> {
        if (!hasBluetoothConnectPermission()) return emptyList()
        val adapter = bluetoothManager?.adapter ?: return emptyList()
        return try {
            adapter.bondedDevices.orEmpty().mapNotNull { readDeviceInfoSafely(it) }
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    private fun syncRecognitionCache(st: uz.radarmap.data.AppSettingsState) {
        CarLinkStateCache.saveRecognitionConfig(
            context = appContext,
            configuredIds = st.knownCarDevices.map { it.id }.toSet(),
            configuredNames = st.knownCarDevices.map { it.name }.toSet(),
            learnedNames = st.learnedCarAudioNames,
            tripStartModeName = st.tripStartMode.name,
        )
    }

    private fun isBluetoothAudioOutputType(type: Int): Boolean = when {
        type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> true
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER) -> true
        else -> false
    }

    private data class DeviceInfo(
        val address: String?,
        val name: String?,
        val isCarAudioClass: Boolean,
    )

    private fun readDeviceInfoSafely(device: BluetoothDevice): DeviceInfo? = try {
        val address = device.address?.trim()?.takeIf { it.isNotEmpty() && it != INVALID_BT_ADDRESS }
        val name = device.name?.trim()?.takeIf { it.isNotEmpty() } ?: address
        val isCarClass = device.bluetoothClass?.deviceClass == BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO
        if (address == null && name == null) null else DeviceInfo(address, name, isCarClass)
    } catch (_: SecurityException) {
        null
    }

    private fun isRecognizedCar(info: DeviceInfo): Boolean {
        val st = settings.current
        return CarLinkPolicy.isRecognizedCar(
            deviceAddress = info.address,
            deviceName = info.name,
            isCarAudioClass = info.isCarAudioClass,
            configuredIds = st.knownCarDevices.map { it.id }.toSet(),
            configuredNames = st.knownCarDevices.map { it.name }.toSet(),
            learnedNames = st.learnedCarAudioNames,
        )
    }

    private fun matchesIdentity(
        currentAddress: String?,
        currentName: String?,
        otherAddress: String?,
        otherName: String?,
    ): Boolean {
        if (!currentAddress.isNullOrBlank() && !otherAddress.isNullOrBlank() &&
            currentAddress.equals(otherAddress, ignoreCase = true)
        ) {
            return true
        }
        if (!currentName.isNullOrBlank() && !otherName.isNullOrBlank() &&
            currentName.equals(otherName, ignoreCase = true)
        ) {
            return true
        }
        return false
    }

    companion object {
        const val DISCONNECT_GRACE_MS: Long = 120_000L // 120 с на краткую остановку / перезапуск двигателя
        private const val INVALID_BT_ADDRESS = "00:00:00:00:00:00"
        private const val SETTINGS_CACHE_DEBOUNCE_MS: Long = 300L

        fun hasBluetoothConnectPermission(context: Context): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
    }
}

/**
 * Статический приёмник `ACL_CONNECTED` / `ACL_DISCONNECTED` для пробуждения при подключении
 * магнитолы автомобиля даже когда приложение свёрнуто или выгружено.
 */
class BluetoothCarReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val connected = when (action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> true
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> false
            else -> return
        }

        val appContext = context.applicationContext
        if (!CarLinkService.hasBluetoothConnectPermission(appContext)) return

        val device = IntentCompat.getParcelableExtra(
            intent,
            BluetoothDevice.EXTRA_DEVICE,
            BluetoothDevice::class.java,
        ) ?: return

        val address: String?
        val name: String?
        val isCarClass: Boolean
        try {
            address = device.address?.trim()?.takeIf { it.isNotEmpty() }
            name = device.name?.trim()?.takeIf { it.isNotEmpty() } ?: address
            isCarClass = device.bluetoothClass?.deviceClass == BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO
        } catch (_: SecurityException) {
            return
        }

        DrivingServiceBridge.ensureHeadlessRuntime(appContext)

        DrivingServiceBridge.emitCommand(
            DrivingServiceBridge.Command.BluetoothAclChanged(
                connected = connected,
                name = name,
                address = address,
                isCarClass = isCarClass,
            ),
        )

        val recognized = CarLinkPolicy.isRecognizedCar(
            deviceAddress = address,
            deviceName = name,
            isCarAudioClass = isCarClass,
            configuredIds = CarLinkStateCache.configuredIds(appContext),
            configuredNames = CarLinkStateCache.configuredNames(appContext),
            learnedNames = CarLinkStateCache.learnedNames(appContext),
        )

        if (connected && recognized && !DrivingServiceBridge.isTripActive()) {
            CarLinkStateCache.save(appContext, true)
            val modeName = CarLinkStateCache.tripStartModeName(appContext)
            val isManual = modeName == TripStartMode.MANUAL.name
            if (!isManual && !CarLinkStateCache.isPassengerActive(appContext) && !DrivingServiceBridge.isEngineActive()) {
                val started = DrivingForegroundService.start(
                    appContext,
                    DrivingForegroundService.ACTION_START_TRIP,
                    fromBackground = true,
                )
                if (!started && HybridLocationProvider.hasBackgroundLocationPermission(appContext)) {
                    NotificationController(appContext).showDriverCheckPrompt(autoStartSeconds = null)
                }
            }
        } else if (!connected && recognized && !DrivingServiceBridge.isEngineActive() && !DrivingServiceBridge.isTripActive()) {
            CarLinkStateCache.save(appContext, false)
        }
    }
}
