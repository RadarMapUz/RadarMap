package uz.radarmap.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import uz.radarmap.crypto.SignedPayloadVerifier
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CameraOverrideEngine
import uz.radarmap.domain.CameraOverrides
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import kotlin.math.floor

/**
 * Единый репозиторий камер (зеркало `CameraRepository.swift` / `CameraStore`).
 * Совмещает:
 * 1) базовую базу (`assets/cameras.json` или подписанную OTA-копию в `filesDir/cameras_ota.json`),
 * 2) подписанные правки модератора (`filesDir/overrides_envelope.json`, проверяются при каждом чтении!),
 * 3) свои камеры пользователя (`filesDir/custom_cameras.json`),
 * 4) скрытые пользователем камеры (`filesDir/hidden_cameras.json`),
 * 5) живые краудсорсинговые отметки (`/api/mobile`),
 * 6) пространственный 0.05°-индекс для мгновенного поиска N ближайших.
 */
class CameraStore(
    context: Context,
    private val storage: Storage,
) {
    private val appContext = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val mutex = Mutex()

    private val otaCamerasFile = File(appContext.filesDir, "cameras_ota.json")
    private val overridesEnvelopeFile = File(appContext.filesDir, "overrides_envelope.json")
    private val customCamerasFile = File(appContext.filesDir, "custom_cameras.json")
    private val hiddenIdsFile = File(appContext.filesDir, "hidden_cameras.json")

    private var baseCameras: List<Camera> = emptyList()
    private var overrides: CameraOverrides = CameraOverrides.EMPTY
    private var customCameras: List<Camera> = emptyList()
    private var hiddenIds: Set<Int> = emptySet()
    private var mobileCameras: List<Camera> = emptyList()

    @Volatile
    private var grid: Map<Long, List<Camera>> = emptyMap()

    private val _cameras = MutableStateFlow<List<Camera>>(emptyList())
    val cameras: StateFlow<List<Camera>> = _cameras.asStateFlow()

    private val _dbVersion = MutableStateFlow(BUNDLED_DB_VERSION)
    val dbVersion: StateFlow<Int> = _dbVersion.asStateFlow()

    private val _isLoaded = MutableStateFlow(false)
    val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()

    /**
     * Ревизия визуальной свежести живых отметок водителей (тренога / передвижной радар):
     * инкрементируется таймером погасания БЕЗ пересборки пространственного грида и БЕЗ перенарезки геозон.
     */
    private val _liveLookRevision = MutableStateFlow(0)
    val liveLookRevision: StateFlow<Int> = _liveLookRevision.asStateFlow()

    fun liveMarksFaded() {
        _liveLookRevision.update { it + 1 }
    }

    suspend fun loadInitial() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val savedVer = storage.get(Storage.Keys.DB_VERSION) ?: BUNDLED_DB_VERSION
            val loadedOta = if (savedVer > BUNDLED_DB_VERSION && otaCamerasFile.isFile) {
                decodeCamerasFromFile(otaCamerasFile)?.takeIf { it.size >= MIN_VALID_DB_COUNT }
            } else {
                null
            }
            val loadedBase = loadedOta ?: loadBundledCameras()
            baseCameras = loadedBase
            _dbVersion.value = if (loadedOta != null) savedVer else BUNDLED_DB_VERSION

            // Правило 19: конверт правок на диске проверяется Ed25519 на КАЖДОМ чтении.
            val envBytes = JsonFile.readBytesOrNull(overridesEnvelopeFile)
            val verifiedOv = envBytes?.let {
                SignedPayloadVerifier.verifiedOrNull(it, CameraOverrides.serializer())
            }
            overrides = if (verifiedOv != null && CameraOverrideEngine.isSane(verifiedOv, baseCameras.size)) {
                verifiedOv
            } else {
                CameraOverrides.EMPTY
            }

            customCameras = if (customCamerasFile.isFile) {
                decodeCamerasFromFile(customCamerasFile) ?: emptyList()
            } else {
                emptyList()
            }
            hiddenIds = JsonFile.readBytesOrNull(hiddenIdsFile)?.let {
                runCatching { json.decodeFromString(SetSerializer(Int.serializer()), it.toString(Charsets.UTF_8)) }.getOrNull()
            } ?: emptySet()

            rebuildLocked()
            _isLoaded.value = true
        }
    }

    /** Применяет уже проверенную Ed25519 + SHA-256 OTA-базу камер. */
    suspend fun applyRemoteDatabase(rawBytes: ByteArray, version: Int): Int = withContext(Dispatchers.IO) {
        val parsed = decodeCameras(rawBytes)
            ?: throw IllegalArgumentException("cameras.json decode failed")
        if (parsed.size < MIN_VALID_DB_COUNT) {
            throw IllegalArgumentException("cameras.json too small: ${parsed.size}")
        }
        JsonFile.writeAtomic(otaCamerasFile, rawBytes)
        storage.set(Storage.Keys.DB_VERSION, version)
        mutex.withLock {
            baseCameras = parsed
            _dbVersion.value = version
            if (!CameraOverrideEngine.isSane(overrides, baseCameras.size)) {
                overrides = CameraOverrides.EMPTY
            }
            rebuildLocked()
        }
        parsed.size
    }

    /** Сохраняет и применяет проверенный конверт `overrides.json` (fail-closed). */
    suspend fun applyOverridesEnvelope(rawEnvelopeBytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
        val fresh = SignedPayloadVerifier.verifiedOrNull(rawEnvelopeBytes, CameraOverrides.serializer())
            ?: return@withContext false
        mutex.withLock {
            if (!CameraOverrideEngine.isNotOlder(fresh, overrides)) return@withContext false
            if (!CameraOverrideEngine.isSane(fresh, baseCameras.size)) return@withContext false
            JsonFile.writeAtomic(overridesEnvelopeFile, rawEnvelopeBytes)
            overrides = fresh
            storage.set(Storage.Keys.OVERRIDES_VERSION, fresh.version)
            rebuildLocked()
            true
        }
    }

    suspend fun setMobileCameras(reports: List<Camera>) = withContext(Dispatchers.Default) {
        mutex.withLock {
            mobileCameras = reports
            rebuildLocked()
        }
    }

    suspend fun addCustomCamera(camera: Camera) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val nextId = minOf(-1, (customCameras.minOfOrNull { it.id } ?: 0) - 1)
            val saved = camera.copy(id = if (camera.id < 0) camera.id else nextId)
            customCameras = customCameras + saved
            persistCustomLocked()
            rebuildLocked()
        }
    }

    suspend fun deleteCustomCamera(id: Int) = withContext(Dispatchers.IO) {
        mutex.withLock {
            customCameras = customCameras.filterNot { it.id == id }
            persistCustomLocked()
            rebuildLocked()
        }
    }

    suspend fun hideCamera(id: Int) = withContext(Dispatchers.IO) {
        mutex.withLock {
            hiddenIds = hiddenIds + id
            persistHiddenLocked()
            rebuildLocked()
        }
    }

    suspend fun unhideCamera(id: Int) = withContext(Dispatchers.IO) {
        mutex.withLock {
            hiddenIds = hiddenIds - id
            persistHiddenLocked()
            rebuildLocked()
        }
    }

    fun hiddenCameraIds(): Set<Int> = hiddenIds

    /** Поиск до [limit] ближайших неистёкших камер к [point] по 0.05° гриду. */
    fun nearestCameras(
        point: GeoPoint,
        limit: Int = AppConfig.TRACKED_CAMERAS_LIMIT,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
    ): List<Camera> {
        val all = _cameras.value
        if (all.isEmpty()) return emptyList()
        val snapGrid = grid
        val cLat = floor((point.lat + 90.0) / GRID_DEG).toInt()
        val cLon = floor((point.lon + 180.0) / GRID_DEG).toInt()
        val collected = ArrayList<Camera>(limit * 2)
        // Расширяем кольца до 6 (~33 км) либо берём всю базу, если не набрали
        var ring = 0
        while (ring <= 6 && collected.size < limit * 2) {
            for (dLat in -ring..ring) {
                for (dLon in -ring..ring) {
                    if (maxOf(kotlin.math.abs(dLat), kotlin.math.abs(dLon)) != ring) continue
                    val list = snapGrid[cellKey(cLat + dLat, cLon + dLon)] ?: continue
                    for (cam in list) {
                        if (!cam.isExpiredMobile(nowEpochSec)) collected.add(cam)
                    }
                }
            }
            ring++
        }
        val pool = if (collected.size >= limit) collected else all.filter { !it.isExpiredMobile(nowEpochSec) }
        val scored = ArrayList<Pair<Camera, Double>>(pool.size)
        for (cam in pool) {
            scored.add(cam to GeoMath.fastDistance(point.lat, point.lon, cam.lat, cam.lon))
        }
        scored.sortBy { it.second }
        val outCount = minOf(limit, scored.size)
        val out = ArrayList<Camera>(outCount)
        for (i in 0 until outCount) {
            out.add(scored[i].first)
        }
        return out
    }

    fun camerasInBounds(
        minLat: Double,
        maxLat: Double,
        minLon: Double,
        maxLon: Double,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
    ): List<Camera> {
        val snapGrid = grid
        val r0 = floor((minLat + 90.0) / GRID_DEG).toInt()
        val r1 = floor((maxLat + 90.0) / GRID_DEG).toInt()
        val c0 = floor((minLon + 180.0) / GRID_DEG).toInt()
        val c1 = floor((maxLon + 180.0) / GRID_DEG).toInt()
        val out = ArrayList<Camera>()
        for (r in r0..r1) {
            for (c in c0..c1) {
                val list = snapGrid[cellKey(r, c)] ?: continue
                for (cam in list) {
                    if (cam.lat in minLat..maxLat && cam.lon in minLon..maxLon && !cam.isExpiredMobile(nowEpochSec)) {
                        out.add(cam)
                    }
                }
            }
        }
        return out
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun loadBundledCameras(): List<Camera> = try {
        appContext.assets.open("cameras.json").buffered().use { stream ->
            json.decodeFromStream(ListSerializer(Camera.serializer()), stream)
        }
    } catch (_: Exception) {
        emptyList()
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun decodeCamerasFromFile(file: File): List<Camera>? = try {
        FileInputStream(file).buffered().use { stream ->
            json.decodeFromStream(ListSerializer(Camera.serializer()), stream)
        }
    } catch (_: Exception) {
        null
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun decodeCameras(bytes: ByteArray): List<Camera>? = try {
        ByteArrayInputStream(bytes).use { stream ->
            json.decodeFromStream(ListSerializer(Camera.serializer()), stream)
        }
    } catch (_: Exception) {
        null
    }

    private fun persistCustomLocked() {
        val bytes = json.encodeToString(ListSerializer(Camera.serializer()), customCameras).toByteArray(Charsets.UTF_8)
        JsonFile.writeAtomic(customCamerasFile, bytes)
    }

    private fun persistHiddenLocked() {
        val bytes = json.encodeToString(SetSerializer(Int.serializer()), hiddenIds).toByteArray(Charsets.UTF_8)
        JsonFile.writeAtomic(hiddenIdsFile, bytes)
    }

    private fun rebuildLocked() {
        val overridden = CameraOverrideEngine.apply(overrides, baseCameras).cameras
        val merged = ArrayList<Camera>(overridden.size + customCameras.size + mobileCameras.size)
        for (c in overridden) if (c.id !in hiddenIds) merged.add(c)
        for (c in customCameras) if (c.id !in hiddenIds) merged.add(c)
        for (c in mobileCameras) if (c.id !in hiddenIds) merged.add(c)

        val newGrid = HashMap<Long, ArrayList<Camera>>()
        for (cam in merged) {
            val r = floor((cam.lat + 90.0) / GRID_DEG).toInt()
            val c = floor((cam.lon + 180.0) / GRID_DEG).toInt()
            newGrid.getOrPut(cellKey(r, c)) { ArrayList() }.add(cam)
        }
        grid = newGrid
        _cameras.value = merged
    }

    companion object {
        const val BUNDLED_DB_VERSION = 14
        const val MIN_VALID_DB_COUNT = 500
        private const val GRID_DEG = 0.05

        private fun cellKey(r: Int, c: Int): Long = (r.toLong() shl 32) or (c.toLong() and 0xFFFF_FFFFL)
    }
}
