package uz.radarmap.network

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uz.radarmap.crypto.OtaSignature
import uz.radarmap.crypto.SignedPayloadVerifier
import uz.radarmap.crypto.TileDigestIndex
import uz.radarmap.data.JsonFile
import uz.radarmap.data.Storage
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.TileRelease
import java.io.File

/**
 * Трекер доступности сервера тайлов (зеркало `TileServerHealth` в `EngineTileGuard.swift`).
 * После 4 подряд отказов за 30 с переводит карту в локальный PMTiles-режим, пока проба `version.json` не вернёт 2xx.
 */
class TileServerHealth {
    private val lock = Any()
    private val failureTimestamps = ArrayDeque<Long>()

    private val _isDown = MutableStateFlow(false)
    val isDown: StateFlow<Boolean> = _isDown.asStateFlow()

    fun recordSuccess() {
        synchronized(lock) {
            failureTimestamps.clear()
            if (_isDown.value) _isDown.value = false
        }
    }

    fun recordFailure(nowMs: Long = System.currentTimeMillis()) {
        val windowMs = (AppConfig.TILE_SERVER_FAILURE_WINDOW_SECONDS * 1000.0).toLong()
        synchronized(lock) {
            failureTimestamps.addLast(nowMs)
            while (failureTimestamps.isNotEmpty() && nowMs - failureTimestamps.first() > windowMs) {
                failureTimestamps.removeFirst()
            }
            if (failureTimestamps.size >= AppConfig.TILE_SERVER_FAILURE_THRESHOLD) {
                _isDown.value = true
            }
        }
    }
}

/**
 * Хранилище подписанного корня тайлов (`tiles_root.json`) и LRU-кэш z10 `RMTI`-корзин
 * (зеркало `TileReleaseStore.swift`).
 *
 * Цепочка доверия (fail-closed):
 * `tiles_root.json` (Ed25519) -> `v/<N>/idx/<set>/<bucket>.bin` (SHA-256) -> тайл `.pbf`/`.mvt` (SHA-256).
 */
class TileReleaseStore(
    context: Context,
    private val storage: Storage,
    private val api: ApiClient,
    val health: TileServerHealth = TileServerHealth(),
) {
    private val appContext = context.applicationContext
    private val cacheDir: File by lazy {
        File(appContext.noBackupFilesDir, "TileRelease").apply { mkdirs() }
    }
    private val rootEnvelopeFile: File by lazy {
        File(cacheDir, "root.json")
    }
    private val mutex = Mutex()
    private val inFlightBuckets = HashMap<String, CompletableDeferred<BucketLookup>>()

    private val _release = MutableStateFlow<TileRelease?>(null)
    val release: StateFlow<TileRelease?> = _release.asStateFlow()

    // LRU до 48 корзин в памяти (как в iOS)
    private val bucketCache = object : LinkedHashMap<String, TileDigestIndex>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TileDigestIndex>?): Boolean =
            size > MAX_MEMORY_BUCKETS
    }

    suspend fun loadCachedRoot() = withContext(Dispatchers.IO) {
        val bytes = JsonFile.readBytesOrNull(rootEnvelopeFile) ?: return@withContext
        val verified = SignedPayloadVerifier.verifiedOrNull(bytes, TileRelease.serializer()) ?: return@withContext
        mutex.withLock {
            if (_release.value == null || verified.version >= (_release.value?.version ?: 0L)) {
                _release.value = verified
            }
        }
    }

    suspend fun refreshRootIfDue(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val nowSec = System.currentTimeMillis() / 1000L
        val last = storage.get(Storage.Keys.TILE_RELEASE_LAST_CHECK) ?: 0L
        if (!force && _release.value != null && nowSec - last < ROOT_REFRESH_SECONDS) return@withContext true

        return@withContext try {
            val bytes = api.getBytes(AppConfig.TILES_ROOT_PATH)
            val fresh = SignedPayloadVerifier.verifiedOrNull(bytes, TileRelease.serializer())
                ?: return@withContext false
            val currentVer = _release.value?.version ?: (storage.get(Storage.Keys.TILE_RELEASE_VERSION) ?: 0L)
            if (fresh.version < currentVer) return@withContext false

            JsonFile.writeAtomic(rootEnvelopeFile, bytes)
            storage.set(Storage.Keys.TILE_RELEASE_VERSION, fresh.version)
            storage.set(Storage.Keys.TILE_RELEASE_LAST_CHECK, nowSec)
            mutex.withLock {
                if (_release.value?.version != fresh.version) {
                    bucketCache.clear()
                }
                _release.value = fresh
            }
            health.recordSuccess()
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Получить проверенную корзину `RMTI` для тайла [tile].
     * - Возвращает `BucketLookup.Absent`, если корзины нет в подписанном корне (пустая клетка -> синтетический 204).
     * - Возвращает `BucketLookup.Ready(index)`, если корзина прошла SHA-256 и разбор `RMTI`.
     * - Возвращает `BucketLookup.Unavailable` при сбое сети/SHA-256 (fail-closed).
     */
    sealed interface BucketLookup {
        data class Ready(val index: TileDigestIndex) : BucketLookup
        data object Absent : BucketLookup
        data object Unavailable : BucketLookup
    }

    suspend fun bucketFor(tile: TileRelease.TileRef): BucketLookup = withContext(Dispatchers.IO) {
        val rel = _release.value ?: return@withContext BucketLookup.Unavailable
        if (tile.version != rel.version) return@withContext BucketLookup.Unavailable
        val (bucketName, expectedSha) = rel.bucketDigest(tile) ?: return@withContext BucketLookup.Absent
        val cacheKey = "${rel.version}/${tile.set}/$bucketName"

        var leader: CompletableDeferred<BucketLookup>? = null
        val existing: CompletableDeferred<BucketLookup>? = mutex.withLock {
            bucketCache[cacheKey]?.let { return@withContext BucketLookup.Ready(it) }
            val inFlight = inFlightBuckets[cacheKey]
            if (inFlight != null) {
                inFlight
            } else {
                val created = CompletableDeferred<BucketLookup>()
                inFlightBuckets[cacheKey] = created
                leader = created
                null
            }
        }

        if (existing != null) {
            return@withContext existing.await()
        }

        val deferred = leader ?: return@withContext BucketLookup.Unavailable
        var result: BucketLookup = BucketLookup.Unavailable
        try {
            result = loadOrDownloadBucket(rel, tile.set, bucketName, expectedSha, cacheKey)
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    if (inFlightBuckets[cacheKey] === deferred) {
                        inFlightBuckets.remove(cacheKey)
                    }
                }
                deferred.complete(result)
            }
        }
        result
    }

    private suspend fun loadOrDownloadBucket(
        rel: TileRelease,
        tileSet: String,
        bucketName: String,
        expectedSha: String,
        cacheKey: String,
    ): BucketLookup {
        val diskFile = File(cacheDir, "${rel.version}/$tileSet/$bucketName.bin")
        val diskBytes = JsonFile.readBytesOrNull(diskFile)
        if (diskBytes != null && OtaSignature.sha256Hex(diskBytes) == expectedSha) {
            TileDigestIndex.parse(diskBytes)?.let { parsed ->
                mutex.withLock { bucketCache[cacheKey] = parsed }
                return BucketLookup.Ready(parsed)
            }
        }

        val url = rel.bucketUrl(api.baseUrl, tileSet, bucketName)
        return try {
            val netBytes = api.getBytes(url)
            if (OtaSignature.sha256Hex(netBytes) != expectedSha) {
                return BucketLookup.Unavailable
            }
            val parsed = TileDigestIndex.parse(netBytes) ?: return BucketLookup.Unavailable
            JsonFile.writeAtomic(diskFile, netBytes)
            mutex.withLock { bucketCache[cacheKey] = parsed }
            BucketLookup.Ready(parsed)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            BucketLookup.Unavailable
        }
    }

    /** Проба `version.json` для вывода тайлового сервера из состояния `isDown`. */
    suspend fun probeServerHealth(): Boolean = withContext(Dispatchers.IO) {
        try {
            val res = api.getRaw(AppConfig.TILE_SERVER_PROBE_PATH)
            if (res.statusCode in 200..499) {
                health.recordSuccess()
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val ROOT_REFRESH_SECONDS = 6 * 3600L
        private const val MAX_MEMORY_BUCKETS = 48
    }
}
