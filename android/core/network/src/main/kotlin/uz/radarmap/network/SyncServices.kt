package uz.radarmap.network

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import uz.radarmap.crypto.OtaSignature
import uz.radarmap.crypto.SignedPayloadVerifier
import uz.radarmap.data.CameraStore
import uz.radarmap.data.JsonFile
import uz.radarmap.data.Storage
import uz.radarmap.domain.AddressBook
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CngStationDto
import uz.radarmap.domain.CngStationsResponse
import uz.radarmap.domain.DbRelease
import uz.radarmap.domain.DbVersionDecision
import uz.radarmap.domain.DbVersionManifest
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.LaneOverlay
import uz.radarmap.domain.LanesManifest
import uz.radarmap.domain.LimitIndex
import uz.radarmap.domain.LimitsManifest
import uz.radarmap.domain.LimitsTrust
import uz.radarmap.domain.MobileReportsResponse
import uz.radarmap.domain.OfflineLandmarks
import uz.radarmap.domain.OfflineRouteGraph
import uz.radarmap.domain.RegionCatalog
import uz.radarmap.domain.RemoteConfig
import uz.radarmap.domain.ReportSubmitResponse
import uz.radarmap.domain.RoadEvent
import uz.radarmap.domain.RoadTiles
import uz.radarmap.domain.RoadTilesIndex
import uz.radarmap.domain.RoadWeatherFeed
import uz.radarmap.domain.RouteGraphManifest
import uz.radarmap.domain.SearchIndex
import uz.radarmap.domain.TrafficEdge
import uz.radarmap.domain.TrafficSnapshot
import uz.radarmap.domain.TripodFreshness
import uz.radarmap.domain.TripodHotspot
import uz.radarmap.domain.TripodHotspotsFile
import uz.radarmap.domain.VenueBook
import uz.radarmap.domain.VoteResponse
import uz.radarmap.domain.WeatherTodayFeed
import java.io.File

/** Пульт управления (`config.json`, Ed25519 fail-closed, правило 19 и 20). */
class RemoteConfigService(
    context: Context,
    private val storage: Storage,
    private val api: ApiClient,
) {
    private val cacheFile = File(context.applicationContext.filesDir, "remote_config_envelope.json")
    private val _config = MutableStateFlow(RemoteConfig.DEFAULT)
    val config: StateFlow<RemoteConfig> = _config.asStateFlow()

    suspend fun loadCached() = withContext(Dispatchers.IO) {
        val bytes = JsonFile.readBytesOrNull(cacheFile) ?: return@withContext
        val verified = SignedPayloadVerifier.verifiedOrNull(bytes, RemoteConfig.serializer()) ?: return@withContext
        val last = storage.get(Storage.Keys.REMOTE_CONFIG_LAST_CHECK) ?: 0L
        val age = (System.currentTimeMillis() / 1000L) - last
        if (age in 0 until AppConfig.REMOTE_CONFIG_MAX_AGE_SECONDS) {
            _config.value = verified
        }
    }

    suspend fun refreshIfDue(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis() / 1000L
        val last = storage.get(Storage.Keys.REMOTE_CONFIG_LAST_CHECK) ?: 0L
        if (!force && now - last < 6 * 3600L) return@withContext true
        try {
            val bytes = api.getBytes(AppConfig.REMOTE_CONFIG_PATH)
            val verified = SignedPayloadVerifier.verifiedOrNull(bytes, RemoteConfig.serializer()) ?: return@withContext false
            JsonFile.writeAtomic(cacheFile, bytes)
            storage.set(Storage.Keys.REMOTE_CONFIG_LAST_CHECK, now)
            _config.value = verified
            true
        } catch (_: Exception) {
            false
        }
    }
}

/** OTA-обновление базы камер (`version.json` + `cameras.json`) и правок модератора (`overrides.json`). */
class RemoteSyncService(
    private val cameraStore: CameraStore,
    private val storage: Storage,
    private val api: ApiClient,
) {
    sealed interface SyncState {
        data object Idle : SyncState
        data object Checking : SyncState
        data object Downloading : SyncState
        data object UpToDate : SyncState
        data class Updated(val count: Int) : SyncState
        data class Failed(val reason: String) : SyncState
    }

    private val _state = MutableStateFlow<SyncState>(SyncState.Idle)
    val state: StateFlow<SyncState> = _state.asStateFlow()

    suspend fun checkOverridesIfDue(force: Boolean = false): Boolean {
        val now = System.currentTimeMillis() / 1000L
        val last = storage.get(Storage.Keys.OVERRIDES_CHECK) ?: 0L
        if (!force && now - last < AppConfig.OVERRIDES_CHECK_INTERVAL_SECONDS) return true
        return try {
            val bytes = api.getBytes(AppConfig.CAMERA_OVERRIDES_PATH)
            val applied = cameraStore.applyOverridesEnvelope(bytes)
            if (applied) storage.set(Storage.Keys.OVERRIDES_CHECK, now)
            applied
        } catch (_: Exception) {
            false
        }
    }

    suspend fun checkDatabase(force: Boolean = false): Boolean {
        val now = System.currentTimeMillis() / 1000L
        val last = storage.get(Storage.Keys.LAST_SYNC_CHECK) ?: 0L
        if (!force && now - last < AppConfig.SYNC_CHECK_INTERVAL_SECONDS) return true
        _state.value = SyncState.Checking
        return try {
            val manifest = api.get("version.json", DbVersionManifest.serializer())
            val verifiedRelease = manifest.release?.let { env ->
                when (val r = SignedPayloadVerifier.verifyEnvelope(env, DbRelease.serializer())) {
                    is uz.radarmap.domain.SignedVerifyResult.Success -> r.value
                    is uz.radarmap.domain.SignedVerifyResult.Failure -> null
                }
            }
            val signedSeen = storage.getOrDefault(Storage.Keys.DB_RELEASE_SIGNED_SEEN, false)
            when (
                val decision = DbVersionDecision.decide(
                    manifestVersion = manifest.version,
                    manifestSha = manifest.sha256,
                    releasePresent = manifest.release != null,
                    verifiedRelease = verifiedRelease,
                    signedSeen = signedSeen,
                    currentVersion = cameraStore.dbVersion.value,
                )
            ) {
                DbVersionDecision.UpToDate -> {
                    storage.set(Storage.Keys.LAST_SYNC_CHECK, now)
                    _state.value = SyncState.UpToDate
                    true
                }
                is DbVersionDecision.Refuse -> {
                    storage.set(Storage.Keys.LAST_SYNC_CHECK, now)
                    _state.value = SyncState.Failed(decision.reason)
                    false
                }
                is DbVersionDecision.Download -> {
                    _state.value = SyncState.Downloading
                    val payload = api.withTimeouts(30, 60).getBytes("cameras.json")
                    val expectedSha = decision.sha256?.lowercase()
                    if (expectedSha != null && OtaSignature.sha256Hex(payload) != expectedSha) {
                        _state.value = SyncState.Failed("sha256 mismatch")
                        return false
                    }
                    val sig = manifest.sig
                    if (sig.isNullOrEmpty() || !OtaSignature.isValid(payload, sig)) {
                        _state.value = SyncState.Failed("Ed25519 signature invalid")
                        return false
                    }
                    val count = cameraStore.applyRemoteDatabase(payload, decision.version)
                    if (verifiedRelease != null) storage.set(Storage.Keys.DB_RELEASE_SIGNED_SEEN, true)
                    storage.set(Storage.Keys.LAST_SYNC_CHECK, now)
                    _state.value = SyncState.Updated(count)
                    true
                }
            }
        } catch (e: Exception) {
            _state.value = SyncState.Failed(e.message ?: "network error")
            false
        }
    }
}

/** Краудсорсинг: `/api/mobile`, `/api/road`, `/api/report`, `/api/report/cancel`, `/api/vote`. */
class MobileCameraService(
    private val cameraStore: CameraStore,
    private val storage: Storage,
    private val api: ApiClient,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val _roadEvents = MutableStateFlow<List<RoadEvent>>(emptyList())
    val roadEvents: StateFlow<List<RoadEvent>> = _roadEvents.asStateFlow()

    /** Вызывается при погасании свежей отметки водителей по 40-минутному таймеру (без нового ответа сервера). */
    @Volatile
    var onLiveMarksFaded: (() -> Unit)? = null

    private val fadeLock = Any()
    private var fadeJob: Job? = null
    @Volatile
    private var lastMobileCameras: List<Camera> = emptyList()

    suspend fun poll(): Boolean {
        val okMobile = pollMobile()
        val okRoad = pollRoad()
        return okMobile || okRoad
    }

    fun cancelFadeTimer() {
        synchronized(fadeLock) {
            fadeJob?.cancel()
            fadeJob = null
        }
    }

    private suspend fun pollMobile(): Boolean = try {
        val etag = storage.get(Storage.Keys.ETAG_MOBILE)
        val res = api.getIfChanged("api/mobile", MobileReportsResponse.serializer(), etag)
        if (res != null) {
            res.serverEpochSec?.let { storage.recordServerDate(it) }
            res.etag?.let { storage.set(Storage.Keys.ETAG_MOBILE, it) }
            val skew = storage.serverClockSkewSec()
            val cams = res.value.reports.map { it.toCamera(skew) }
            cameraStore.setMobileCameras(cams)
            scheduleFade(cams)
        }
        true
    } catch (_: Exception) {
        false
    }

    private fun scheduleFade(cams: List<Camera>) {
        synchronized(fadeLock) {
            lastMobileCameras = cams
            fadeJob?.cancel()
            fadeJob = null
            val nowSec = System.currentTimeMillis() / 1000L
            val infos = cams.mapNotNull { it.mobileFresh }
            val nextFade = TripodFreshness.nextFade(infos, nowSec) ?: return
            val delayMs = maxOf(0L, (nextFade - nowSec) * 1000L) + FADE_TIMER_SLACK_MS
            fadeJob = scope.launch {
                delay(delayMs)
                cameraStore.liveMarksFaded()
                onLiveMarksFaded?.invoke()
                scheduleFade(lastMobileCameras)
            }
        }
    }

    private suspend fun pollRoad(): Boolean = try {
        val etag = storage.get(Storage.Keys.ETAG_ROAD)
        val res = api.getIfChanged("api/road", MobileReportsResponse.serializer(), etag)
        if (res != null) {
            res.serverEpochSec?.let { storage.recordServerDate(it) }
            res.etag?.let { storage.set(Storage.Keys.ETAG_ROAD, it) }
            val skew = storage.serverClockSkewSec()
            _roadEvents.value = res.value.reports.map { dto ->
                RoadEvent(
                    id = dto.id,
                    lat = dto.lat,
                    lon = dto.lon,
                    type = dto.type,
                    confirmed = dto.confirmed,
                    confirmers = dto.confirmers,
                    course = dto.course,
                    expiresEpochSec = if (dto.expires > 0L) dto.expires - skew else 0L,
                )
            }
        }
        true
    } catch (_: Exception) {
        false
    }

    suspend fun submitReport(
        lat: Double,
        lon: Double,
        type: String,
        courseDeg: Double? = null,
        roadClassOsm: String? = null,
        amendId: Int? = null,
    ): ReportSubmitResponse? = try {
        val device = storage.anonymousId(Storage.AnonScope.MOBILE)
        val body = buildJsonObject {
            put("lat", lat)
            put("lon", lon)
            put("device", device)
            put("type", type)
            if (courseDeg != null && courseDeg >= 0.0) put("course", courseDeg)
            if (!roadClassOsm.isNullOrEmpty()) put("cls", roadClassOsm)
            if (amendId != null) put("amend_id", amendId)
        }.toString()
        api.postJson("api/report", body, ReportSubmitResponse.serializer())
    } catch (_: Exception) {
        null
    }

    suspend fun cancelReport(id: Int): Boolean {
        val device = storage.anonymousId(Storage.AnonScope.MOBILE)
        val body = buildJsonObject {
            put("id", id)
            put("device", device)
        }.toString()
        return api.postOutcome("api/report/cancel", body) == ApiClient.PostOutcome.ACCEPTED
    }

    suspend fun vote(id: Int, value: Int, kind: String = "pass", courseDeg: Double? = null): VoteResponse? = try {
        val device = storage.anonymousId(Storage.AnonScope.MOBILE)
        val body = buildJsonObject {
            put("id", id)
            put("device", device)
            put("value", value)
            put("kind", kind)
            if (courseDeg != null && courseDeg >= 0.0) put("course", courseDeg)
        }.toString()
        api.postJson("api/vote", body, VoteResponse.serializer())
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val FADE_TIMER_SLACK_MS = 500L
    }
}

/** АГНКС / Метан (`/api/cng`). */
class CngService(
    private val storage: Storage,
    private val api: ApiClient,
) {
    private val _stations = MutableStateFlow<List<CngStationDto>>(emptyList())
    val stations: StateFlow<List<CngStationDto>> = _stations.asStateFlow()

    suspend fun poll(): Boolean = try {
        val etag = storage.get(Storage.Keys.ETAG_CNG)
        val res = api.getIfChanged("api/cng", CngStationsResponse.serializer(), etag)
        if (res != null) {
            res.etag?.let { storage.set(Storage.Keys.ETAG_CNG, it) }
            _stations.value = res.value.stations
        }
        true
    } catch (_: Exception) {
        false
    }

    suspend fun reportStatus(lat: Double, lon: Double, kind: String): Boolean {
        val device = storage.anonymousId(Storage.AnonScope.MOBILE)
        val body = buildJsonObject {
            put("lat", lat)
            put("lon", lon)
            put("kind", kind)
            put("device", device)
        }.toString()
        return api.postOutcome("api/cng", body) == ApiClient.PostOutcome.ACCEPTED
    }
}

/** Живые пробки (`traffic/now2.json` с фолбэком на `traffic/now.json`) и анонимные трек-пробы (`POST /api/traffic`). */
class TrafficService(
    private val storage: Storage,
    private val api: ApiClient,
) {
    private val _snapshot = MutableStateFlow<TrafficSnapshot?>(null)
    val snapshot: StateFlow<TrafficSnapshot?> = _snapshot.asStateFlow()

    /**
     * Живые рёбра пробок для раскраски линии маршрута (`level >= 2`, без обычного/профильного трафика).
     * Устаревший снимок старше [AppConfig.TRAFFIC_STALE_SECONDS] не используется.
     */
    fun liveEdgesForRoute(nowEpochSec: Long = System.currentTimeMillis() / 1000L): List<TrafficEdge> {
        val snap = _snapshot.value ?: return emptyList()
        if (snap.generatedEpochSec > 0L && (nowEpochSec - snap.generatedEpochSec) > AppConfig.TRAFFIC_STALE_SECONDS) {
            return emptyList()
        }
        return snap.edges.filter { it.level >= 2 }
    }

    suspend fun refresh(): Boolean = withContext(Dispatchers.IO) {
        try {
            val etag = storage.get(Storage.Keys.ETAG_TRAFFIC)
            val res = try {
                api.getRawIfChanged("traffic/now2.json", etag)
            } catch (e: ApiClient.HttpStatusException) {
                if (e.statusCode == 404) api.getRawIfChanged("traffic/now.json", etag) else throw e
            }
            if (res != null) {
                res.etag?.let { storage.set(Storage.Keys.ETAG_TRAFFIC, it) }
                decodeTraffic(res.bytes)?.let { _snapshot.value = it }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Отправка анонимных кусков трека БЕЗ device ID (`POST api/traffic`). */
    suspend fun sendProbes(pieces: List<List<DoubleArray>>): Boolean {
        if (pieces.isEmpty()) return true
        val body = buildJsonObject {
            put("v", 1)
            put(
                "pieces",
                buildJsonArray {
                    for (piece in pieces.take(12)) {
                        add(
                            buildJsonObject {
                                put(
                                    "p",
                                    buildJsonArray {
                                        for (pt in piece.take(120)) {
                                            add(
                                                buildJsonArray {
                                                    add(JsonPrimitive(pt[0]))
                                                    add(JsonPrimitive(pt[1]))
                                                    add(JsonPrimitive(pt[2].toInt()))
                                                    add(JsonPrimitive(pt[3].toInt()))
                                                },
                                            )
                                        }
                                    },
                                )
                            },
                        )
                    }
                },
            )
        }.toString()
        return api.postOutcome("api/traffic", body) == ApiClient.PostOutcome.ACCEPTED
    }

    companion object {
        fun decodeTraffic(bytes: ByteArray): TrafficSnapshot? {
            val root = try {
                Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: return null
            val gen = (root["generated"] as? JsonPrimitive)?.longOrNull ?: 0L
            val v = (root["v"] as? JsonPrimitive)?.intOrNull ?: 1
            val edges = ArrayList<TrafficEdge>()
            if (v == 2) {
                val chains = root["chains"] as? JsonArray ?: return null
                for (el in chains) {
                    val c = el as? JsonArray ?: continue
                    if (c.size < 7) continue
                    var lat = (c[0] as? JsonPrimitive)?.intOrNull ?: continue
                    var lon = (c[1] as? JsonPrimitive)?.intOrNull ?: continue
                    var i = 2
                    while (i + 4 < c.size) {
                        val dLat = (c[i] as? JsonPrimitive)?.intOrNull ?: break
                        val dLon = (c[i + 1] as? JsonPrimitive)?.intOrNull ?: break
                        val level = (c[i + 2] as? JsonPrimitive)?.intOrNull ?: break
                        val kmh = (c[i + 3] as? JsonPrimitive)?.doubleOrNull ?: break
                        val model = (c[i + 4] as? JsonPrimitive)?.doubleOrNull ?: break
                        val nLat = lat + dLat
                        val nLon = lon + dLon
                        edges.add(TrafficEdge(lat / 1e5, lon / 1e5, nLat / 1e5, nLon / 1e5, level, kmh, model))
                        lat = nLat
                        lon = nLon
                        i += 5
                    }
                }
            } else {
                val rawEdges = root["edges"] as? JsonArray ?: return null
                for (el in rawEdges) {
                    val e = el as? JsonArray ?: continue
                    if (e.size < 7) continue
                    val lat1 = (e[0] as? JsonPrimitive)?.doubleOrNull ?: continue
                    val lon1 = (e[1] as? JsonPrimitive)?.doubleOrNull ?: continue
                    val lat2 = (e[2] as? JsonPrimitive)?.doubleOrNull ?: continue
                    val lon2 = (e[3] as? JsonPrimitive)?.doubleOrNull ?: continue
                    val level = (e[4] as? JsonPrimitive)?.intOrNull ?: continue
                    val kmh = (e[5] as? JsonPrimitive)?.doubleOrNull ?: continue
                    val model = (e[6] as? JsonPrimitive)?.doubleOrNull ?: continue
                    edges.add(TrafficEdge(lat1, lon1, lat2, lon2, level, kmh, model))
                }
            }
            return TrafficSnapshot(gen, edges)
        }
    }
}

/** Погода на перевалах (`weather/roads.json`) и погода дня (`weather/today.json`). */
class WeatherService(
    private val storage: Storage,
    private val api: ApiClient,
) {
    private val _roadWeather = MutableStateFlow<RoadWeatherFeed?>(null)
    val roadWeather: StateFlow<RoadWeatherFeed?> = _roadWeather.asStateFlow()

    private val _weatherToday = MutableStateFlow<WeatherTodayFeed?>(null)
    val weatherToday: StateFlow<WeatherTodayFeed?> = _weatherToday.asStateFlow()

    suspend fun refreshRoadWeather(): Boolean = try {
        val etag = storage.get(Storage.Keys.ETAG_ROAD_WEATHER)
        val res = api.getIfChanged("weather/roads.json", RoadWeatherFeed.serializer(), etag)
        if (res != null) {
            res.etag?.let { storage.set(Storage.Keys.ETAG_ROAD_WEATHER, it) }
            _roadWeather.value = res.value
        }
        true
    } catch (_: Exception) {
        false
    }

    suspend fun refreshWeatherToday(): Boolean = try {
        val etag = storage.get(Storage.Keys.ETAG_WEATHER_TODAY)
        val res = api.getIfChanged("weather/today.json", WeatherTodayFeed.serializer(), etag)
        if (res != null) {
            res.etag?.let { storage.set(Storage.Keys.ETAG_WEATHER_TODAY, it) }
            _weatherToday.value = res.value
        }
        true
    } catch (_: Exception) {
        false
    }
}

/** Подписанные очаги треног (`hotspots.json`). */
class HotspotService(
    context: Context,
    private val storage: Storage,
    private val api: ApiClient,
) {
    private val cacheFile = File(context.applicationContext.noBackupFilesDir, "hotspots_envelope.json")
    private val _spots = MutableStateFlow<List<TripodHotspot>>(emptyList())
    val spots: StateFlow<List<TripodHotspot>> = _spots.asStateFlow()

    suspend fun loadCached() = withContext(Dispatchers.IO) {
        val bytes = JsonFile.readBytesOrNull(cacheFile) ?: return@withContext
        SignedPayloadVerifier.verifiedOrNull(bytes, TripodHotspotsFile.serializer())?.let {
            _spots.value = it.spots
        }
    }

    suspend fun refreshIfDue(): Boolean = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis() / 1000L
        val last = storage.get(Storage.Keys.HOTSPOTS_LAST_CHECK) ?: 0L
        if (now - last < 7 * 86_400L && _spots.value.isNotEmpty()) return@withContext true
        try {
            val bytes = api.getBytes(AppConfig.HOTSPOTS_PATH)
            val parsed = SignedPayloadVerifier.verifiedOrNull(bytes, TripodHotspotsFile.serializer()) ?: return@withContext false
            JsonFile.writeAtomic(cacheFile, bytes)
            storage.set(Storage.Keys.HOTSPOTS_LAST_CHECK, now)
            _spots.value = parsed.spots
            true
        } catch (_: Exception) {
            false
        }
    }
}

/** Подписанные лимиты скорости (`speed_limits_index.json` + SHA-256 файла + храповик). */
class SpeedLimitSyncService(
    context: Context,
    private val storage: Storage,
    private val api: ApiClient,
) {
    private val appContext = context.applicationContext
    private val dir: File by lazy {
        File(appContext.noBackupFilesDir, "SpeedLimits").apply { mkdirs() }
    }
    private val indexFile: File by lazy { File(dir, "speed_limits_index.json") }
    private val dataFile: File by lazy { File(dir, "speed_limits.json") }

    private val _limitIndex = MutableStateFlow<LimitIndex?>(null)
    val limitIndex: StateFlow<LimitIndex?> = _limitIndex.asStateFlow()

    suspend fun loadCached() = withContext(Dispatchers.IO) {
        val idxBytes = JsonFile.readBytesOrNull(indexFile) ?: return@withContext
        val manifest = SignedPayloadVerifier.verifiedOrNull(idxBytes, LimitsManifest.serializer()) ?: return@withContext
        if (manifest.schemaProblem() != null) return@withContext
        val fileSpec = manifest.preferredFile() ?: return@withContext
        val dataBytes = JsonFile.readBytesOrNull(dataFile) ?: return@withContext
        if (dataBytes.size != fileSpec.bytes || OtaSignature.sha256Hex(dataBytes) != fileSpec.sha256) return@withContext
        storage.set(Storage.Keys.SPEED_LIMITS_SIGNED_SEEN, true)
        LimitIndex.build(dataBytes)?.let { _limitIndex.value = it }
    }

    suspend fun refreshIfDue(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis() / 1000L
        val last = storage.get(Storage.Keys.SPEED_LIMITS_LAST_CHECK) ?: 0L
        if (!force && _limitIndex.value != null && now - last < 7 * 86_400L) return@withContext true

        val idxBytes = try {
            api.withTimeouts(30, 60).getBytes(AppConfig.SPEED_LIMITS_INDEX_PATH)
        } catch (_: Exception) {
            null
        }
        val state = when {
            idxBytes == null -> LimitsTrust.IndexState.Absent
            else -> {
                val manifest = SignedPayloadVerifier.verifiedOrNull(idxBytes, LimitsManifest.serializer())
                when {
                    manifest == null -> LimitsTrust.IndexState.Invalid("signature")
                    manifest.schemaProblem() != null -> LimitsTrust.IndexState.Invalid(manifest.schemaProblem()!!)
                    else -> LimitsTrust.IndexState.Valid(manifest)
                }
            }
        }
        val ratchet = storage.getOrDefault(Storage.Keys.SPEED_LIMITS_SIGNED_SEEN, false)
        val lastVer = storage.get(Storage.Keys.SPEED_LIMITS_SIGNED_VERSION)
        when (val decision = LimitsTrust.decide(state, ratchet, lastVer)) {
            is LimitsTrust.Decision.UseSigned -> {
                val manifest = decision.manifest
                val fileSpec = manifest.preferredFile() ?: return@withContext false
                storage.set(Storage.Keys.SPEED_LIMITS_SIGNED_SEEN, true)
                val existing = JsonFile.readBytesOrNull(dataFile)
                val dataBytes = if (existing != null && existing.size == fileSpec.bytes && OtaSignature.sha256Hex(existing) == fileSpec.sha256) {
                    existing
                } else {
                    try {
                        api.withTimeouts(60, 120).getBytes(fileSpec.name)
                    } catch (_: Exception) {
                        return@withContext false
                    }
                }
                if (dataBytes.size != fileSpec.bytes || OtaSignature.sha256Hex(dataBytes) != fileSpec.sha256) {
                    return@withContext false
                }
                val built = LimitIndex.build(dataBytes) ?: return@withContext false
                JsonFile.writeAtomic(dataFile, dataBytes)
                JsonFile.writeAtomic(indexFile, idxBytes!!)
                storage.set(Storage.Keys.SPEED_LIMITS_SIGNED_VERSION, maxOf(manifest.version, lastVer ?: 0L))
                storage.set(Storage.Keys.SPEED_LIMITS_LAST_CHECK, now)
                _limitIndex.value = built
                true
            }
            LimitsTrust.Decision.UseLegacy, LimitsTrust.Decision.KeepVerified -> false
        }
    }
}

/** Подписанный слой полос (`lanes/lanes_index.json`). */
class LaneOverlaySyncService(
    context: Context,
    private val storage: Storage,
    private val api: ApiClient,
) {
    private val appContext = context.applicationContext
    private val dir: File by lazy {
        File(appContext.noBackupFilesDir, "Lanes").apply { mkdirs() }
    }
    private val indexFile: File by lazy { File(dir, "lanes_index.json") }

    private val _overlay = MutableStateFlow<LaneOverlay?>(null)
    val overlay: StateFlow<LaneOverlay?> = _overlay.asStateFlow()

    suspend fun loadCached() = withContext(Dispatchers.IO) {
        val idxBytes = JsonFile.readBytesOrNull(indexFile) ?: return@withContext
        val manifest = SignedPayloadVerifier.verifiedOrNull(idxBytes, LanesManifest.serializer()) ?: return@withContext
        val fileSpec = manifest.usableFile ?: return@withContext
        val dataBytes = JsonFile.readBytesOrNull(File(dir, fileSpec.name)) ?: return@withContext
        if (dataBytes.size != fileSpec.bytes || OtaSignature.sha256Hex(dataBytes) != fileSpec.sha256) return@withContext
        val decoded = LaneOverlay.decode(dataBytes)
        if (decoded is LaneOverlay.DecodeResult.Success) _overlay.value = decoded.overlay
    }

    suspend fun refreshIfDue(): Boolean = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis() / 1000L
        val last = storage.get(Storage.Keys.LANE_OVERLAY_LAST_CHECK) ?: 0L
        if (_overlay.value != null && now - last < 7 * 86_400L) return@withContext true
        try {
            val idxBytes = api.getBytes(AppConfig.LANES_INDEX_PATH)
            val manifest = SignedPayloadVerifier.verifiedOrNull(idxBytes, LanesManifest.serializer()) ?: return@withContext false
            val curVer = storage.get(Storage.Keys.LANE_OVERLAY_VERSION) ?: 0L
            if (manifest.version < curVer) return@withContext false
            val fileSpec = manifest.usableFile ?: return@withContext false
            val dataBytes = api.getBytes("lanes/${fileSpec.name}")
            if (dataBytes.size != fileSpec.bytes || OtaSignature.sha256Hex(dataBytes) != fileSpec.sha256) return@withContext false
            val decoded = LaneOverlay.decode(dataBytes)
            if (decoded !is LaneOverlay.DecodeResult.Success) return@withContext false
            JsonFile.writeAtomic(File(dir, fileSpec.name), dataBytes)
            JsonFile.writeAtomic(indexFile, idxBytes)
            storage.set(Storage.Keys.LANE_OVERLAY_VERSION, manifest.version)
            storage.set(Storage.Keys.LANE_OVERLAY_LAST_CHECK, now)
            _overlay.value = decoded.overlay
            true
        } catch (_: Exception) {
            false
        }
    }
}

/** Подписанный граф оффлайн-маршрутов + ALT-ориентиры (`routes/route_graph_index.json`). */
class OfflineRouteSyncService(
    context: Context,
    private val storage: Storage,
    private val api: ApiClient,
) {
    private val appContext = context.applicationContext
    private val dir: File by lazy {
        File(appContext.noBackupFilesDir, "OfflineRoute").apply { mkdirs() }
    }
    private val indexFile: File by lazy { File(dir, "route_graph_index.json") }

    private val _graph = MutableStateFlow<OfflineRouteGraph?>(null)
    val graph: StateFlow<OfflineRouteGraph?> = _graph.asStateFlow()

    suspend fun loadCached() = withContext(Dispatchers.IO) {
        val idxBytes = JsonFile.readBytesOrNull(indexFile) ?: return@withContext
        val manifest = SignedPayloadVerifier.verifiedOrNull(idxBytes, RouteGraphManifest.serializer()) ?: return@withContext
        val gSpec = manifest.graphFile ?: return@withContext
        val gBytes = JsonFile.readBytesOrNull(File(dir, gSpec.name.substringAfterLast('/'))) ?: return@withContext
        if (gBytes.size != gSpec.bytes || OtaSignature.sha256Hex(gBytes) != gSpec.sha256) return@withContext
        val lines = RoadTiles.decodeTile(gBytes) ?: return@withContext
        val built = OfflineRouteGraph.build(lines)

        manifest.landmarksFile?.let { lmSpec ->
            val lmBytes = JsonFile.readBytesOrNull(File(dir, lmSpec.name.substringAfterLast('/')))
            if (lmBytes != null && lmBytes.size == lmSpec.bytes && OtaSignature.sha256Hex(lmBytes) == lmSpec.sha256) {
                val dec = OfflineLandmarks.decode(lmBytes, built)
                if (dec is OfflineLandmarks.DecodeResult.Success) built.landmarks = dec.landmarks
            }
        }
        _graph.value = built
    }

    suspend fun refreshIfDue(): Boolean = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis() / 1000L
        val last = storage.get(Storage.Keys.ROUTE_GRAPH_LAST_CHECK) ?: 0L
        if (_graph.value != null && now - last < 7 * 86_400L) return@withContext true
        try {
            val idxBytes = api.getBytes(AppConfig.ROUTE_GRAPH_INDEX_PATH)
            val manifest = SignedPayloadVerifier.verifiedOrNull(idxBytes, RouteGraphManifest.serializer()) ?: return@withContext false
            val curVer = storage.get(Storage.Keys.ROUTE_GRAPH_VERSION) ?: 0L
            if (manifest.version < curVer) return@withContext false
            val gSpec = manifest.graphFile ?: return@withContext false
            val gBytes = api.withTimeouts(60, 180).getBytes(gSpec.name)
            if (gBytes.size != gSpec.bytes || OtaSignature.sha256Hex(gBytes) != gSpec.sha256) return@withContext false
            val lines = RoadTiles.decodeTile(gBytes) ?: return@withContext false
            val built = OfflineRouteGraph.build(lines)
            JsonFile.writeAtomic(File(dir, gSpec.name.substringAfterLast('/')), gBytes)

            manifest.landmarksFile?.let { lmSpec ->
                val lmBytes = runCatching { api.withTimeouts(60, 180).getBytes(lmSpec.name) }.getOrNull()
                if (lmBytes != null && lmBytes.size == lmSpec.bytes && OtaSignature.sha256Hex(lmBytes) == lmSpec.sha256) {
                    val dec = OfflineLandmarks.decode(lmBytes, built)
                    if (dec is OfflineLandmarks.DecodeResult.Success) {
                        built.landmarks = dec.landmarks
                        JsonFile.writeAtomic(File(dir, lmSpec.name.substringAfterLast('/')), lmBytes)
                    }
                }
            }
            JsonFile.writeAtomic(indexFile, idxBytes)
            storage.set(Storage.Keys.ROUTE_GRAPH_VERSION, manifest.version)
            storage.set(Storage.Keys.ROUTE_GRAPH_LAST_CHECK, now)
            _graph.value = built
            true
        } catch (_: Exception) {
            false
        }
    }
}

/** Оффлайн-книги поиска (`_a`, `_u`, `_v`, `search_country` из подписанного `roads_index_v2.json`). */
class SearchIndexStore(
    context: Context,
    private val api: ApiClient,
) {
    private val appContext = context.applicationContext
    private val dir: File by lazy {
        File(appContext.noBackupFilesDir, "SearchBooks").apply { mkdirs() }
    }
    private val indexFile: File by lazy { File(dir, "roads_index_v2.json") }

    private var roadsIndex: RoadTilesIndex? = null
    private var loadedCell: String? = null
    private var countryBook: VenueBook? = null

    private val _searchIndex = MutableStateFlow<SearchIndex?>(null)
    val searchIndex: StateFlow<SearchIndex?> = _searchIndex.asStateFlow()

    suspend fun ensureIndexFor(point: GeoPoint) = withContext(Dispatchers.IO) {
        val idx = loadOrFetchRoadsIndex() ?: return@withContext
        val aKey = AddressBook.key(point)
        if (loadedCell == aKey && _searchIndex.value != null) return@withContext

        val uKey = AddressBook.streetsKey(point)
        val vKey = VenueBook.key(point)

        val aBytes = fetchVerifiedTile(idx, aKey)
        val uBytes = fetchVerifiedTile(idx, uKey)
        val vBytes = fetchVerifiedTile(idx, vKey)
        val countryBytes = if (countryBook == null) fetchVerifiedTile(idx, VenueBook.COUNTRY_KEY) else null

        var book = aBytes?.let { AddressBook.decode(it) }
        val extras = uBytes?.let { AddressBook.decodeExtras(it) }
        if (book != null && !extras.isNullOrEmpty()) book = book.adding(extras)

        if (countryBytes != null) countryBook = VenueBook.decode(countryBytes)
        val venues = (vBytes?.let { VenueBook.decode(it) } ?: VenueBook.create(emptyList()))
            .addingCountry(countryBook, vKey)

        if (book != null || venues.venues.isNotEmpty()) {
            _searchIndex.value = SearchIndex(book, venues)
            loadedCell = aKey
        }
    }

    private suspend fun loadOrFetchRoadsIndex(): RoadTilesIndex? {
        roadsIndex?.let { return it }
        JsonFile.readBytesOrNull(indexFile)?.let { bytes ->
            SignedPayloadVerifier.verifiedOrNull(bytes, RoadTilesIndex.serializer())?.let {
                roadsIndex = it
                return it
            }
        }
        return try {
            val bytes = api.getBytes(AppConfig.ROADS_INDEX_V2_PATH)
            val parsed = SignedPayloadVerifier.verifiedOrNull(bytes, RoadTilesIndex.serializer()) ?: return null
            JsonFile.writeAtomic(indexFile, bytes)
            roadsIndex = parsed
            parsed
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun fetchVerifiedTile(index: RoadTilesIndex, key: String): ByteArray? {
        val meta = index.tiles[key] ?: return null
        val fileName = RoadTiles.fileName(key, index.version)
        val disk = File(dir, fileName)
        JsonFile.readBytesOrNull(disk)?.let { bytes ->
            if (bytes.size == meta.bytes && OtaSignature.sha256Hex(bytes) == meta.sha256) return bytes
        }
        return try {
            val bytes = api.getBytes("roads/$fileName")
            if (bytes.size != meta.bytes || OtaSignature.sha256Hex(bytes) != meta.sha256) return null
            JsonFile.writeAtomic(disk, bytes)
            bytes
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Онлайн-допоиск мест через наш VPS (`GET api/search`, ADR-3).
     * Работает на любых Android-устройствах (включая Huawei/без Google Play Services).
     */
    @kotlinx.serialization.Serializable
    data class OnlineSearchHit(
        val title: String,
        val kind: Int = 0,
        val lat: Double,
        val lon: Double,
        @kotlinx.serialization.SerialName("dist_m") val distMeters: Int? = null,
    )

    @kotlinx.serialization.Serializable
    private data class OnlineSearchResponse(
        val results: List<OnlineSearchHit> = emptyList(),
    )

    suspend fun searchOnline(
        query: String,
        near: GeoPoint? = null,
        limit: Int = 8,
    ): List<OnlineSearchHit> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@withContext emptyList()
        val encQ = java.net.URLEncoder.encode(trimmed, "UTF-8")
        val coords = if (near != null) "&lat=${near.lat}&lon=${near.lon}" else ""
        try {
            api.get(
                "api/search?q=$encQ$coords&limit=${limit.coerceIn(1, 15)}",
                OnlineSearchResponse.serializer(),
            ).results
        } catch (_: Exception) {
            emptyList()
        }
    }
}

/** Оффлайн-регионы PMTiles (`regions.json` + потоковая SHA-256 проверка). */
class OfflineRegionService(
    context: Context,
    private val api: ApiClient,
) {
    private val appContext = context.applicationContext
    private val dir: File by lazy {
        File(appContext.noBackupFilesDir, "OfflineMaps").apply { mkdirs() }
    }
    private val catalogFile: File by lazy { File(dir, "regions_envelope.json") }

    private val _catalog = MutableStateFlow<RegionCatalog?>(null)
    val catalog: StateFlow<RegionCatalog?> = _catalog.asStateFlow()

    private val _downloadProgress = MutableStateFlow<Map<String, Double>>(emptyMap())
    val downloadProgress: StateFlow<Map<String, Double>> = _downloadProgress.asStateFlow()

    private val _downloadedRegionIds = MutableStateFlow<Set<String>>(emptySet())
    val downloadedRegionIds: StateFlow<Set<String>> = _downloadedRegionIds.asStateFlow()

    private fun refreshDownloadedIds(catalog: RegionCatalog? = _catalog.value) {
        val cat = catalog ?: run {
            _downloadedRegionIds.value = emptySet()
            return
        }
        val ver = cat.version
        val downloaded = HashSet<String>(cat.regions.size)
        for (region in cat.regions) {
            if (isRegionDownloaded(region, ver)) {
                downloaded.add(region.id)
            }
        }
        _downloadedRegionIds.value = downloaded
    }

    suspend fun loadCatalog(forceRefresh: Boolean = false): RegionCatalog? = withContext(Dispatchers.IO) {
        if (!forceRefresh) {
            _catalog.value?.let {
                refreshDownloadedIds(it)
                return@withContext it
            }
            JsonFile.readBytesOrNull(catalogFile)?.let { bytes ->
                SignedPayloadVerifier.verifiedOrNull(bytes, RegionCatalog.serializer())?.let {
                    _catalog.value = it
                    refreshDownloadedIds(it)
                    return@withContext it
                }
            }
        }
        try {
            val bytes = api.getBytes(AppConfig.REGIONS_CATALOG_PATH)
            val parsed = SignedPayloadVerifier.verifiedOrNull(bytes, RegionCatalog.serializer())
                ?: return@withContext _catalog.value.also { refreshDownloadedIds(it) }
            JsonFile.writeAtomic(catalogFile, bytes)
            _catalog.value = parsed
            refreshDownloadedIds(parsed)
            parsed
        } catch (_: Exception) {
            _catalog.value.also { refreshDownloadedIds(it) }
        }
    }

    fun localPmtilesFiles(region: RegionCatalog.Region, version: Long): Pair<File, File>? {
        val omt = region.files["omt"] ?: return null
        val mvt = region.files["mvt"] ?: return null
        val omtFile = File(dir, "$version-${omt.file}")
        val mvtFile = File(dir, "$version-${mvt.file}")
        return if (omtFile.isFile && mvtFile.isFile) omtFile to mvtFile else null
    }

    fun isRegionDownloaded(region: RegionCatalog.Region, version: Long): Boolean =
        localPmtilesFiles(region, version) != null

    suspend fun downloadRegion(region: RegionCatalog.Region, version: Long): Boolean = withContext(Dispatchers.IO) {
        val omt = region.files["omt"] ?: return@withContext false
        val mvt = region.files["mvt"] ?: return@withContext false
        val longApi = api.withTimeouts(60, 1800)
        val total = (omt.bytes + mvt.bytes).coerceAtLeast(1L).toDouble()
        try {
            val pairs = listOf(omt to 0.0, mvt to omt.bytes.toDouble())
            for ((spec, offset) in pairs) {
                val target = File(dir, "$version-${spec.file}")
                if (target.isFile && target.length() == spec.bytes) continue
                val tmp = File(dir, "$version-${spec.file}.part")
                longApi.downloadToFile("regions/$version/${spec.file}", tmp) { frac ->
                    val overall = (offset + frac * spec.bytes) / total
                    _downloadProgress.value = _downloadProgress.value + (region.id to overall.coerceIn(0.0, 1.0))
                }
                if (tmp.length() != spec.bytes || JsonFile.sha256HexStream(tmp) != spec.sha256) {
                    tmp.delete()
                    return@withContext false
                }
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.delete()
                    return@withContext false
                }
            }
            true
        } catch (_: Exception) {
            false
        } finally {
            _downloadProgress.value = _downloadProgress.value - region.id
            val cat = _catalog.value
            if (cat != null) {
                refreshDownloadedIds(cat)
            } else if (isRegionDownloaded(region, version)) {
                _downloadedRegionIds.value = _downloadedRegionIds.value + region.id
            }
        }
    }

    fun deleteRegion(region: RegionCatalog.Region, version: Long) {
        region.files.values.forEach { spec -> File(dir, "$version-${spec.file}").delete() }
        if (_catalog.value != null) {
            refreshDownloadedIds()
        } else {
            _downloadedRegionIds.value = _downloadedRegionIds.value - region.id
        }
    }
}

/** ETA-шаринг, обратная связь и анонимная дневная статистика. */
class TelemetryAndShareService(
    private val storage: Storage,
    private val api: ApiClient,
) {
    suspend fun pushEta(
        writeKey: String,
        publicToken: String,
        etaEpochSec: Long?,
        leftMeters: Int,
        status: String,
        driverName: String?,
        goingHome: Boolean,
        revoke: Boolean = false,
    ): Boolean {
        val body = buildJsonObject {
            put("key", writeKey)
            put("token", publicToken)
            if (etaEpochSec != null) put("eta", etaEpochSec)
            put("left_m", leftMeters)
            put("status", status)
            if (!driverName.isNullOrEmpty()) put("name", driverName)
            if (goingHome) put("home", true)
            if (revoke) put("revoke", true)
        }.toString()
        return api.postOutcome("api/eta", body) == ApiClient.PostOutcome.ACCEPTED
    }

    suspend fun probeEtaBot(): String? {
        val res = runCatching { api.getRaw("api/eta/AAAAAAAAAAAAAAAAAAAAAA", extractHeader = "X-Eta-Bot") }.getOrNull()
        val bot = res?.headerValue?.takeIf { it.length in 5..32 }
        if (bot != null) storage.set(Storage.Keys.ETA_BOT_USERNAME, bot)
        storage.set(Storage.Keys.ETA_PROBE_AT, System.currentTimeMillis() / 1000L)
        return bot ?: storage.get(Storage.Keys.ETA_BOT_USERNAME)
    }

    suspend fun sendFeedback(message: String, contact: String?, appVersion: String): Boolean {
        val device = storage.anonymousId(Storage.AnonScope.FEEDBACK)
        val body = buildJsonObject {
            put("message", message.take(2000))
            if (!contact.isNullOrBlank()) put("contact", contact.take(200))
            put("app_version", appVersion.take(32))
            put("device", device)
        }.toString()
        return api.postOutcome("api/feedback", body) == ApiClient.PostOutcome.ACCEPTED
    }

    suspend fun reportCameraIssue(cameraId: Int, reason: String, lat: Double, lon: Double, dbVersion: Int): Boolean {
        val device = storage.anonymousId(Storage.AnonScope.FEEDBACK)
        val body = buildJsonObject {
            put("camera_id", cameraId)
            put("reason", reason)
            put("lat", lat)
            put("lon", lon)
            put("db_version", dbVersion)
            put("device", device)
        }.toString()
        return api.postOutcome("api/camera_report", body) == ApiClient.PostOutcome.ACCEPTED
    }
}
