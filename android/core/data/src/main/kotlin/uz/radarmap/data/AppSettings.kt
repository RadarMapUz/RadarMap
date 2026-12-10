package uz.radarmap.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import uz.radarmap.domain.GeoPoint

private val Context.radarSettingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "radarmap_settings")

enum class AppLanguage(val code: String) { SYSTEM("system"), RU("ru"), UZ("uz") }
enum class MapAppearance { AUTO, LIGHT, DARK }
enum class CameraFilter { ALL, CAMERAS, RADARS }
enum class AlertMode { AUTO, CITY, HIGHWAY }
enum class VoiceMode { OFF, SMART, ALWAYS }
enum class OverspeedVoice { ALWAYS, NEAR_CAMERAS, OFF }
enum class TripStartMode { AUTO, SMART, CAR_ONLY, MANUAL }
enum class BackgroundAlertMode { ALL, RADARS_ONLY, OFF }
enum class VehicleEnergy { FUEL, CNG, LPG, HEV, HYBRID, ELECTRIC }
enum class VoiceGender { FEMALE, MALE }
enum class AudioOutputRoute(val wire: String) {
    AUTO("auto"),
    BLUETOOTH_HFP("hfp"),
    PHONE_SPEAKER("speaker"),
}
enum class CursorStyle(val drawableName: String?) {
    ARROW(null),
    PREMIUM("cursor_premium"),
    SUV("cursor_suv"),
    CROSSOVER("cursor_crossover"),
    TAXI("cursor_taxi"),
    SPORT("cursor_sport"),
    PICKUP("cursor_pickup"),
    MOTO("cursor_moto"),
}

enum class PlaceSlot { HOME, WORK }

@Serializable
data class SavedPlace(
    val id: String,
    val name: String,
    val subtitle: String = "",
    val lat: Double,
    val lon: Double,
    val visitedAtEpochSec: Long? = null,
) {
    val coordinate: GeoPoint get() = GeoPoint(lat, lon)
}

@Serializable
data class CarAudioDevice(
    val id: String,
    val name: String,
)

/**
 * Полный снимок пользовательских настроек RadarMap (зеркало `AppSettings.swift`).
 * Наблюдается через `StateFlow`, мутируется строго методами `AppSettings`.
 */
data class AppSettingsState(
    val language: AppLanguage = AppLanguage.SYSTEM,
    val mapAppearance: MapAppearance = MapAppearance.AUTO,
    val cameraFilter: CameraFilter = CameraFilter.ALL,
    val alertMode: AlertMode = AlertMode.AUTO,
    val voiceMode: VoiceMode = VoiceMode.SMART,
    val overspeedVoice: OverspeedVoice = OverspeedVoice.NEAR_CAMERAS,
    val overspeedToleranceKmh: Int = 5,
    val speedLimitsEnabled: Boolean = true,
    val soundEnabled: Boolean = true,
    val beepEnabled: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val voiceVolume: Float = 1.0f,
    val nightVoiceEnabled: Boolean = true,
    val recordedVoiceEnabled: Boolean = true,
    val voiceGender: VoiceGender = VoiceGender.FEMALE,
    val backgroundAlertMode: BackgroundAlertMode = BackgroundAlertMode.ALL,
    val tripStartMode: TripStartMode = TripStartMode.SMART,
    val keepScreenOn: Boolean = true,
    val workDriverMode: Boolean = false,
    val routeVoiceEnabled: Boolean = true,
    val routeAlternativesEnabled: Boolean = true,
    val personalRoutesEnabled: Boolean = true,
    val personalPaceEnabled: Boolean = true,
    val weatherTodayEnabled: Boolean = true,
    val weatherMorningAlertEnabled: Boolean = false,
    val roadWeatherAlertsEnabled: Boolean = true,
    val trafficLayerEnabled: Boolean = true,
    val placesLayerEnabled: Boolean = true,
    val buildingsLayerEnabled: Boolean = true,
    val tilt3DEnabled: Boolean = true,
    val drive3DEnabled: Boolean = true,
    val showZoomButtons: Boolean = false,
    val showNextCameraInPanel: Boolean = true,
    val cursorStyle: CursorStyle = CursorStyle.ARROW,
    val vehicleEnergy: VehicleEnergy = VehicleEnergy.FUEL,
    val carLogEnabled: Boolean = false,
    val licensePlate: String = "",
    val smartSilenceEnabled: Boolean = true,
    val tripodHotspotsEnabled: Boolean = true,
    val destinationSuggestionsEnabled: Boolean = true,
    val commuteLearningEnabled: Boolean = true,
    val departureRemindersEnabled: Boolean = true,
    val parkedCarHintEnabled: Boolean = true,
    val timedTrackEnabled: Boolean = false,
    val anonymousUsageStatsEnabled: Boolean = true,
    val trafficProbesEnabled: Boolean = true,
    val lockScreenPrivate: Boolean = false,
    val homePlace: SavedPlace? = null,
    val workPlace: SavedPlace? = null,
    val favorites: List<SavedPlace> = emptyList(),
    val recents: List<SavedPlace> = emptyList(),
    val knownCarDevices: List<CarAudioDevice> = emptyList(),
    val learnedCarAudioNames: Set<String> = emptySet(),
    val driverName: String = "",
    val muteUntilTripEnd: Boolean = false,
    val audioOutputRoute: AudioOutputRoute = AudioOutputRoute.AUTO,
    val autoLocalBackupEnabled: Boolean = true,
) {
    val usesMotion: Boolean
        get() = tripStartMode == TripStartMode.AUTO || tripStartMode == TripStartMode.SMART
}

class AppSettings internal constructor(
    private val ds: DataStore<Preferences>,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    constructor(
        context: Context,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    ) : this(context.applicationContext.radarSettingsDataStore, scope)

    private val json = Json { ignoreUnknownKeys = true }

    private class JsonCache<T>(
        private val parser: (String) -> T,
        private val defaultValue: T,
    ) {
        private var cachedRaw: String? = null
        private var cachedValue: T = defaultValue

        @Synchronized
        fun get(raw: String?): T {
            if (raw == null) {
                cachedRaw = null
                cachedValue = defaultValue
                return defaultValue
            }
            if (raw == cachedRaw) return cachedValue
            val parsed = parser(raw)
            cachedRaw = raw
            cachedValue = parsed
            return parsed
        }
    }

    private val homePlaceCache = JsonCache<SavedPlace?>(
        parser = { raw -> runCatching { json.decodeFromString<SavedPlace>(raw) }.getOrNull() },
        defaultValue = null,
    )
    private val workPlaceCache = JsonCache<SavedPlace?>(
        parser = { raw -> runCatching { json.decodeFromString<SavedPlace>(raw) }.getOrNull() },
        defaultValue = null,
    )
    private val favoritesCache = JsonCache<List<SavedPlace>>(
        parser = { raw -> runCatching { json.decodeFromString<List<SavedPlace>>(raw) }.getOrNull() ?: emptyList() },
        defaultValue = emptyList(),
    )
    private val recentsCache = JsonCache<List<SavedPlace>>(
        parser = { raw -> runCatching { json.decodeFromString<List<SavedPlace>>(raw) }.getOrNull() ?: emptyList() },
        defaultValue = emptyList(),
    )
    private val carDevicesCache = JsonCache<List<CarAudioDevice>>(
        parser = { raw -> runCatching { json.decodeFromString<List<CarAudioDevice>>(raw) }.getOrNull() ?: emptyList() },
        defaultValue = emptyList(),
    )

    val state: StateFlow<AppSettingsState> = ds.data
        .map { p -> decode(p) }
        .stateIn(scope, SharingStarted.Eagerly, AppSettingsState())

    val current: AppSettingsState get() = state.value

    /**
     * Читает актуальный снимок настроек напрямую с диска DataStore без гонок с `StateFlow`.
     * Используется в виджетах и фоновых `Worker`-ах вместо искусственных задержек.
     */
    suspend fun snapshot(): AppSettingsState = ds.data.first().toState()

    suspend fun update(block: suspend (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        ds.edit { block(it) }
    }

    /** Атомарно включает звук и снимает временное отключение до конца поездки за одну транзакцию DataStore. */
    suspend fun enableSoundForTrip(voiceMode: VoiceMode? = null) = ds.edit { p ->
        p[K.MUTE_TRIP] = false
        p[K.SOUND] = true
        if (voiceMode != null) {
            p[K.VOICE_MODE] = voiceMode.name
        }
    }

    suspend fun setLanguage(lang: AppLanguage) = ds.edit { it[K.LANGUAGE] = lang.name }
    suspend fun setMapAppearance(app: MapAppearance) = ds.edit { it[K.APPEARANCE] = app.name }
    suspend fun setCameraFilter(filter: CameraFilter) = ds.edit { it[K.CAMERA_FILTER] = filter.name }
    suspend fun setAlertMode(mode: AlertMode) = ds.edit { it[K.ALERT_MODE] = mode.name }
    suspend fun setVoiceMode(mode: VoiceMode) = ds.edit { it[K.VOICE_MODE] = mode.name }
    suspend fun setOverspeedVoice(v: OverspeedVoice) = ds.edit { it[K.OVERSPEED_VOICE] = v.name }
    suspend fun setOverspeedTolerance(kmh: Int) = ds.edit { it[K.OVERSPEED_TOL] = kmh.coerceIn(0, 20) }
    suspend fun setSpeedLimitsEnabled(v: Boolean) = ds.edit { it[K.SPEED_LIMITS] = v }
    suspend fun setSoundEnabled(v: Boolean) = ds.edit { it[K.SOUND] = v }
    suspend fun setBeepEnabled(v: Boolean) = ds.edit { it[K.BEEP] = v }
    suspend fun setHapticsEnabled(v: Boolean) = ds.edit { it[K.HAPTICS] = v }
    suspend fun setVoiceVolume(v: Float) = ds.edit { it[K.VOLUME] = v.coerceIn(0f, 1f) }
    suspend fun setNightVoiceEnabled(v: Boolean) = ds.edit { it[K.NIGHT_VOICE] = v }
    suspend fun setRecordedVoiceEnabled(v: Boolean) = ds.edit { it[K.RECORDED_VOICE] = v }
    suspend fun setVoiceGender(g: VoiceGender) = ds.edit { it[K.VOICE_GENDER] = g.name }
    suspend fun setAudioOutputRoute(route: AudioOutputRoute) = ds.edit { it[K.KEY_AUDIO_OUTPUT_ROUTE] = route.name }
    suspend fun setBackgroundAlertMode(m: BackgroundAlertMode) = ds.edit { it[K.BG_ALERT_MODE] = m.name }
    suspend fun setTripStartMode(m: TripStartMode) = ds.edit { it[K.TRIP_START_MODE] = m.name }
    suspend fun setKeepScreenOn(v: Boolean) = ds.edit { it[K.KEEP_SCREEN_ON] = v }
    suspend fun setWorkDriverMode(v: Boolean) = ds.edit { it[K.WORK_DRIVER] = v }
    suspend fun setRouteVoiceEnabled(v: Boolean) = ds.edit { it[K.ROUTE_VOICE] = v }
    suspend fun setTrafficLayerEnabled(v: Boolean) = ds.edit { it[K.TRAFFIC_LAYER] = v }
    suspend fun setPlacesLayerEnabled(v: Boolean) = ds.edit { it[K.PLACES_LAYER] = v }
    suspend fun setBuildingsLayerEnabled(v: Boolean) = ds.edit { it[K.BUILDINGS_LAYER] = v }
    suspend fun setDrive3DEnabled(v: Boolean) = ds.edit { it[K.DRIVE_3D] = v }
    suspend fun setShowZoomButtons(v: Boolean) = ds.edit { it[K.ZOOM_BUTTONS] = v }
    suspend fun setCursorStyle(c: CursorStyle) = ds.edit { it[K.CURSOR_STYLE] = c.name }
    suspend fun setVehicleEnergy(e: VehicleEnergy) = ds.edit { it[K.VEHICLE_ENERGY] = e.name }
    suspend fun setCarLogEnabled(v: Boolean) = ds.edit { it[K.CAR_LOG] = v }
    suspend fun setLicensePlate(p: String) = ds.edit { it[K.LICENSE_PLATE] = p.trim().uppercase() }
    suspend fun setMuteUntilTripEnd(v: Boolean) = ds.edit { it[K.MUTE_TRIP] = v }
    suspend fun setLockScreenPrivate(v: Boolean) = ds.edit { it[K.LOCK_PRIVATE] = v }
    suspend fun setTrafficProbesEnabled(v: Boolean) = ds.edit { it[K.TRAFFIC_PROBES] = v }
    suspend fun setUsageStatsEnabled(v: Boolean) = ds.edit { it[K.USAGE_STATS] = v }
    suspend fun setAutoLocalBackupEnabled(v: Boolean) = ds.edit { it[K.AUTO_LOCAL_BACKUP] = v }
    suspend fun setDriverName(name: String) = ds.edit { it[K.DRIVER_NAME] = name.trim() }

    suspend fun setPlaceSlot(slot: PlaceSlot, place: SavedPlace?) = ds.edit { p ->
        val key = if (slot == PlaceSlot.HOME) K.HOME_PLACE else K.WORK_PLACE
        if (place == null) p.remove(key) else p[key] = json.encodeToString(place)
    }

    suspend fun setFavorites(list: List<SavedPlace>) = ds.edit {
        it[K.FAVORITES] = json.encodeToString(list.take(12))
    }

    suspend fun addRecent(place: SavedPlace) = ds.edit { p ->
        val cur = decodeList<SavedPlace>(p[K.RECENTS])
        val next = listOf(place) + cur.filterNot { it.id == place.id }.take(19)
        p[K.RECENTS] = json.encodeToString(next)
    }

    suspend fun setKnownCarDevices(devices: List<CarAudioDevice>) = ds.edit {
        it[K.CAR_DEVICES] = json.encodeToString(devices)
    }

    /** Запоминает имя Bluetooth-аудиоустройства автомобиля (не наушников) для мгновенного автостарта. */
    suspend fun addLearnedCarAudioName(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        ds.edit { p ->
            val current = p[K.LEARNED_CAR_AUDIO_NAMES].orEmpty()
            if (current.any { it.equals(trimmed, ignoreCase = true) }) return@edit
            p[K.LEARNED_CAR_AUDIO_NAMES] = current + trimmed
        }
    }

    /** Удаляет ранее выученное имя Bluetooth-аудиоустройства автомобиля. */
    suspend fun removeLearnedCarAudioName(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        ds.edit { p ->
            val current = p[K.LEARNED_CAR_AUDIO_NAMES].orEmpty()
            val updated = current.filterNot { it.equals(trimmed, ignoreCase = true) }.toSet()
            if (updated.size != current.size) {
                p[K.LEARNED_CAR_AUDIO_NAMES] = updated
            }
        }
    }

    private inline fun <reified T : Enum<T>> enumOr(raw: String?, default: T): T =
        raw?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: default

    private inline fun <reified T> decodeList(raw: String?): List<T> =
        raw?.let { runCatching { json.decodeFromString<List<T>>(it) }.getOrNull() } ?: emptyList()

    private fun decodeAudioOutputRoute(raw: String?): AudioOutputRoute {
        if (raw == null) return AudioOutputRoute.AUTO
        return AudioOutputRoute.entries.firstOrNull { it.name == raw || it.wire == raw } ?: AudioOutputRoute.AUTO
    }

    private fun Preferences.toState(): AppSettingsState = decode(this)

    private fun decode(p: Preferences): AppSettingsState = AppSettingsState(
        language = enumOr(p[K.LANGUAGE], AppLanguage.SYSTEM),
        mapAppearance = enumOr(p[K.APPEARANCE], MapAppearance.AUTO),
        cameraFilter = enumOr(p[K.CAMERA_FILTER], CameraFilter.ALL),
        alertMode = enumOr(p[K.ALERT_MODE], AlertMode.AUTO),
        voiceMode = enumOr(p[K.VOICE_MODE], VoiceMode.SMART),
        overspeedVoice = enumOr(p[K.OVERSPEED_VOICE], OverspeedVoice.NEAR_CAMERAS),
        overspeedToleranceKmh = p[K.OVERSPEED_TOL] ?: 5,
        speedLimitsEnabled = p[K.SPEED_LIMITS] ?: true,
        soundEnabled = p[K.SOUND] ?: true,
        beepEnabled = p[K.BEEP] ?: true,
        hapticsEnabled = p[K.HAPTICS] ?: true,
        voiceVolume = p[K.VOLUME] ?: 1.0f,
        nightVoiceEnabled = p[K.NIGHT_VOICE] ?: true,
        recordedVoiceEnabled = p[K.RECORDED_VOICE] ?: true,
        voiceGender = enumOr(p[K.VOICE_GENDER], VoiceGender.FEMALE),
        backgroundAlertMode = enumOr(p[K.BG_ALERT_MODE], BackgroundAlertMode.ALL),
        tripStartMode = enumOr(p[K.TRIP_START_MODE], TripStartMode.SMART),
        keepScreenOn = p[K.KEEP_SCREEN_ON] ?: true,
        workDriverMode = p[K.WORK_DRIVER] ?: false,
        routeVoiceEnabled = p[K.ROUTE_VOICE] ?: true,
        routeAlternativesEnabled = p[K.ROUTE_ALTS] ?: true,
        personalRoutesEnabled = p[K.PERSONAL_ROUTES] ?: true,
        personalPaceEnabled = p[K.PERSONAL_PACE] ?: true,
        weatherTodayEnabled = p[K.WEATHER_TODAY] ?: true,
        weatherMorningAlertEnabled = p[K.WEATHER_MORNING] ?: false,
        roadWeatherAlertsEnabled = p[K.ROAD_WEATHER] ?: true,
        trafficLayerEnabled = p[K.TRAFFIC_LAYER] ?: true,
        placesLayerEnabled = p[K.PLACES_LAYER] ?: true,
        buildingsLayerEnabled = p[K.BUILDINGS_LAYER] ?: true,
        tilt3DEnabled = p[K.TILT_3D] ?: true,
        drive3DEnabled = p[K.DRIVE_3D] ?: true,
        showZoomButtons = p[K.ZOOM_BUTTONS] ?: false,
        showNextCameraInPanel = p[K.NEXT_CAM_PANEL] ?: true,
        cursorStyle = enumOr(p[K.CURSOR_STYLE], CursorStyle.ARROW),
        vehicleEnergy = enumOr(p[K.VEHICLE_ENERGY], VehicleEnergy.FUEL),
        carLogEnabled = p[K.CAR_LOG] ?: false,
        licensePlate = p[K.LICENSE_PLATE].orEmpty(),
        smartSilenceEnabled = p[K.SMART_SILENCE] ?: true,
        tripodHotspotsEnabled = p[K.TRIPOD_HOTSPOTS] ?: true,
        destinationSuggestionsEnabled = p[K.DEST_SUGGESTIONS] ?: true,
        commuteLearningEnabled = p[K.COMMUTE_LEARNING] ?: true,
        departureRemindersEnabled = p[K.DEPARTURE_REMINDERS] ?: true,
        parkedCarHintEnabled = p[K.PARKED_CAR] ?: true,
        timedTrackEnabled = p[K.TIMED_TRACK] ?: false,
        anonymousUsageStatsEnabled = p[K.USAGE_STATS] ?: true,
        trafficProbesEnabled = p[K.TRAFFIC_PROBES] ?: true,
        lockScreenPrivate = p[K.LOCK_PRIVATE] ?: false,
        homePlace = homePlaceCache.get(p[K.HOME_PLACE]),
        workPlace = workPlaceCache.get(p[K.WORK_PLACE]),
        favorites = favoritesCache.get(p[K.FAVORITES]),
        recents = recentsCache.get(p[K.RECENTS]),
        knownCarDevices = carDevicesCache.get(p[K.CAR_DEVICES]),
        learnedCarAudioNames = p[K.LEARNED_CAR_AUDIO_NAMES].orEmpty(),
        driverName = p[K.DRIVER_NAME].orEmpty(),
        muteUntilTripEnd = p[K.MUTE_TRIP] ?: false,
        audioOutputRoute = decodeAudioOutputRoute(p[K.KEY_AUDIO_OUTPUT_ROUTE]),
        autoLocalBackupEnabled = p[K.AUTO_LOCAL_BACKUP] ?: true,
    )

    private object K {
        val LANGUAGE = stringPreferencesKey("language")
        val APPEARANCE = stringPreferencesKey("map_appearance")
        val CAMERA_FILTER = stringPreferencesKey("camera_filter")
        val ALERT_MODE = stringPreferencesKey("alert_mode")
        val VOICE_MODE = stringPreferencesKey("voice_mode")
        val OVERSPEED_VOICE = stringPreferencesKey("overspeed_voice")
        val OVERSPEED_TOL = intPreferencesKey("overspeed_tolerance")
        val SPEED_LIMITS = booleanPreferencesKey("speed_limits")
        val SOUND = booleanPreferencesKey("sound")
        val BEEP = booleanPreferencesKey("beep")
        val HAPTICS = booleanPreferencesKey("haptics")
        val VOLUME = floatPreferencesKey("volume")
        val NIGHT_VOICE = booleanPreferencesKey("night_voice")
        val RECORDED_VOICE = booleanPreferencesKey("recorded_voice")
        val VOICE_GENDER = stringPreferencesKey("voice_gender")
        val KEY_AUDIO_OUTPUT_ROUTE = stringPreferencesKey("audio_output_route")
        val BG_ALERT_MODE = stringPreferencesKey("bg_alert_mode")
        val TRIP_START_MODE = stringPreferencesKey("trip_start_mode")
        val KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        val WORK_DRIVER = booleanPreferencesKey("work_driver")
        val ROUTE_VOICE = booleanPreferencesKey("route_voice")
        val ROUTE_ALTS = booleanPreferencesKey("route_alts")
        val PERSONAL_ROUTES = booleanPreferencesKey("personal_routes")
        val PERSONAL_PACE = booleanPreferencesKey("personal_pace")
        val WEATHER_TODAY = booleanPreferencesKey("weather_today")
        val WEATHER_MORNING = booleanPreferencesKey("weather_morning")
        val ROAD_WEATHER = booleanPreferencesKey("road_weather")
        val TRAFFIC_LAYER = booleanPreferencesKey("traffic_layer")
        val PLACES_LAYER = booleanPreferencesKey("places_layer")
        val BUILDINGS_LAYER = booleanPreferencesKey("buildings_layer")
        val TILT_3D = booleanPreferencesKey("tilt_3d")
        val DRIVE_3D = booleanPreferencesKey("drive_3d")
        val ZOOM_BUTTONS = booleanPreferencesKey("zoom_buttons")
        val NEXT_CAM_PANEL = booleanPreferencesKey("next_cam_panel")
        val CURSOR_STYLE = stringPreferencesKey("cursor_style")
        val VEHICLE_ENERGY = stringPreferencesKey("vehicle_energy")
        val CAR_LOG = booleanPreferencesKey("car_log")
        val LICENSE_PLATE = stringPreferencesKey("license_plate")
        val SMART_SILENCE = booleanPreferencesKey("smart_silence")
        val TRIPOD_HOTSPOTS = booleanPreferencesKey("tripod_hotspots")
        val DEST_SUGGESTIONS = booleanPreferencesKey("dest_suggestions")
        val COMMUTE_LEARNING = booleanPreferencesKey("commute_learning")
        val DEPARTURE_REMINDERS = booleanPreferencesKey("departure_reminders")
        val PARKED_CAR = booleanPreferencesKey("parked_car")
        val TIMED_TRACK = booleanPreferencesKey("timed_track")
        val USAGE_STATS = booleanPreferencesKey("usage_stats")
        val AUTO_LOCAL_BACKUP = booleanPreferencesKey("auto_local_backup")
        val TRAFFIC_PROBES = booleanPreferencesKey("traffic_probes")
        val LOCK_PRIVATE = booleanPreferencesKey("lock_private")
        val HOME_PLACE = stringPreferencesKey("home_place")
        val WORK_PLACE = stringPreferencesKey("work_place")
        val FAVORITES = stringPreferencesKey("favorites")
        val RECENTS = stringPreferencesKey("recents")
        val CAR_DEVICES = stringPreferencesKey("car_devices")
        val LEARNED_CAR_AUDIO_NAMES = stringSetPreferencesKey("learned_car_audio_names")
        val DRIVER_NAME = stringPreferencesKey("driver_name")
        val MUTE_TRIP = booleanPreferencesKey("mute_trip")
        val RESERVED_DOUBLE = doublePreferencesKey("_reserved")
    }
}
