package uz.radarmap.map

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.maplibre.android.MapLibre
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.offline.OfflineManager
import uz.radarmap.crypto.OtaSignature
import uz.radarmap.crypto.TileDigestIndex
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.TileRelease
import uz.radarmap.network.ApiClient
import uz.radarmap.network.TileReleaseStore
import uz.radarmap.network.TileServerHealth
import java.io.IOException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Сторож векторных тайлов MapLibre Native (зеркало `EngineTileGuard.swift`).
 *
 * Правило fail-closed: ни один скачанный тайл дороги/карты не доходит до движка,
 * пока его SHA-256 не сошёлся с подписанным деревом доверия (`tiles_root.json` -> `RMTI`-корзина).
 *
 * Устанавливается через [HttpRequestUtil.setOkHttpClient] ДО создания первого `MapView`
 * или `MapSnapshotter`. Собственный дисковый кэш OkHttp отключён (`cache(null)`),
 * потому что оффлайн-кэш ведёт MapLibre `OfflineManager` ([AppConfig.MAPLIBRE_AMBIENT_CACHE_BYTES]).
 */
object EngineTileGuard {
    private const val TAG = "EngineTileGuard"
    private const val GLYPHS_ASSET_DIR = "Glyphs"
    private const val MAX_MISSING_GLYPH_CACHE = 256

    private val registeredStoreRef = AtomicReference<TileReleaseStore?>(null)
    private val installedStoreRef = AtomicReference<TileReleaseStore?>(null)
    private val legacyIndexRef = AtomicReference<TileDigestIndex?>(null)
    private val appContextRef = AtomicReference<Context?>(null)
    private val isOnlineProviderRef = AtomicReference<(() -> Boolean)?>(null)
    private val cacheConfigured = AtomicBoolean(false)
    private val glyphAssetCache = ConcurrentHashMap<String, ByteArray>()
    private val missingGlyphAssets = ConcurrentHashMap.newKeySet<String>()

    val isInstalled: Boolean
        get() = installedStoreRef.get() != null

    /**
     * Задаёт источник статуса сети (например, `{ networkMonitor.isOnline.value }`),
     * чтобы сетевые ошибки при отсутствии интернета не помечали тайловый сервер упавшим.
     */
    fun setOnlineProvider(provider: (() -> Boolean)?) {
        isOnlineProviderRef.set(provider)
    }

    private fun checkNetworkOnline(): Boolean {
        isOnlineProviderRef.get()?.let { return it.invoke() }
        val ctx = appContextRef.get() ?: return true
        return runCatching {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return@runCatching true
            val net = cm.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(net) ?: return@runCatching false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }.getOrDefault(true)
    }

    /**
     * Регистрирует [TileReleaseStore] для отложенной установки сторожа без загрузки MapLibre или OkHttp.
     */
    fun registerStore(tileReleaseStore: TileReleaseStore) {
        registeredStoreRef.set(tileReleaseStore)
    }

    /**
     * Гарантирует установку MapLibre и сторожа тайлов ДО создания первого [org.maplibre.android.maps.MapView]
     * или [org.maplibre.android.snapshotter.MapSnapshotter].
     */
    fun ensureInstalled(context: Context) {
        val appContext = context.applicationContext
        appContextRef.compareAndSet(null, appContext)
        if (isInstalled) return
        val store = registeredStoreRef.get()
        if (store != null) {
            install(appContext, store)
        } else {
            if (!MapLibre.hasInstance()) {
                MapLibre.getInstance(appContext)
            }
        }
    }

    /**
     * Устанавливает OkHttpClient с Application Interceptor в MapLibre.
     * Должен вызываться ДО создания первого [org.maplibre.android.maps.MapView] или [org.maplibre.android.snapshotter.MapSnapshotter].
     */
    fun install(tileReleaseStore: TileReleaseStore) {
        install(tileReleaseStore, ApiClient.sharedClient)
    }

    fun install(
        tileReleaseStore: TileReleaseStore,
        baseOkHttpClient: OkHttpClient,
    ) {
        if (installedStoreRef.get() === tileReleaseStore) return
        val guardedClient = buildGuardedClient(tileReleaseStore, baseOkHttpClient)
        HttpRequestUtil.setOkHttpClient(guardedClient)
        installedStoreRef.set(tileReleaseStore)
    }

    /**
     * Полная установка сторожа и настройка потолка ambient-кэша MapLibre (200 МБ).
     */
    fun install(
        context: Context,
        tileReleaseStore: TileReleaseStore,
    ) {
        install(context, tileReleaseStore, ApiClient.sharedClient)
    }

    fun install(
        context: Context,
        tileReleaseStore: TileReleaseStore,
        baseOkHttpClient: OkHttpClient,
    ) {
        val appContext = context.applicationContext
        appContextRef.compareAndSet(null, appContext)
        if (!MapLibre.hasInstance()) {
            MapLibre.getInstance(appContext)
        }
        install(tileReleaseStore, baseOkHttpClient)
        configureCacheOnce(appContext)
    }

    /**
     * Задаёт опциональный legacy-индекс (`mvt_index`) для путей `/mvt/<z>/<x>/<y>.mvt` и `/tiles/...`.
     */
    fun setLegacyIndex(index: TileDigestIndex?) {
        legacyIndexRef.set(index)
    }

    /**
     * Настраивает потолок ambient-кэша MapLibre один раз за жизнь процесса.
     */
    fun configureCacheOnce(context: Context) {
        val appContext = context.applicationContext
        appContextRef.compareAndSet(null, appContext)
        if (!cacheConfigured.compareAndSet(false, true)) return
        if (!MapLibre.hasInstance()) {
            MapLibre.getInstance(appContext)
        }
        try {
            OfflineManager.getInstance(appContext).setMaximumAmbientCacheSize(
                AppConfig.MAPLIBRE_AMBIENT_CACHE_BYTES,
                object : OfflineManager.FileSourceCallback {
                    override fun onSuccess() {
                        Log.i(TAG, "MapLibre ambient cache limit set to ${AppConfig.MAPLIBRE_AMBIENT_CACHE_BYTES} bytes")
                    }

                    override fun onError(message: String) {
                        Log.w(TAG, "MapLibre ambient cache limit error: $message")
                    }
                },
            )
        } catch (t: Throwable) {
            cacheConfigured.set(false)
            Log.e(TAG, "Failed to configure MapLibre ambient cache", t)
        }
    }

    internal interface TileReleaseProvider {
        val release: StateFlow<TileRelease?>
        val health: TileServerHealth
        suspend fun bucketFor(tile: TileRelease.TileRef): TileReleaseStore.BucketLookup
    }

    private class StoreProvider(private val store: TileReleaseStore) : TileReleaseProvider {
        override val release: StateFlow<TileRelease?> get() = store.release
        override val health: TileServerHealth get() = store.health
        override suspend fun bucketFor(tile: TileRelease.TileRef): TileReleaseStore.BucketLookup =
            store.bucketFor(tile)
    }

    /**
     * Загружает вшитый Noto Sans glyph PBF из `assets/Glyphs/<rangeFile>` с потокобезопасным кэшем в памяти.
     * Все 3 диапазона (`0-255`, `256-511`, `1024-1279`) весят ~329 КБ и читаются из assets максимум один раз.
     */
    internal fun loadBundledGlyph(rangeFile: String): ByteArray? {
        if (!TileGuardInterceptor.isValidGlyphRangeFile(rangeFile)) return null
        glyphAssetCache[rangeFile]?.let { return it }
        if (missingGlyphAssets.contains(rangeFile)) return null
        val assets = appContextRef.get()?.assets ?: return null
        return try {
            val bytes = assets.open("$GLYPHS_ASSET_DIR/$rangeFile").use { it.readBytes() }
            if (bytes.isEmpty()) {
                if (missingGlyphAssets.size < MAX_MISSING_GLYPH_CACHE) {
                    missingGlyphAssets.add(rangeFile)
                }
                null
            } else {
                glyphAssetCache.putIfAbsent(rangeFile, bytes) ?: bytes
            }
        } catch (_: IOException) {
            if (missingGlyphAssets.size < MAX_MISSING_GLYPH_CACHE) {
                missingGlyphAssets.add(rangeFile)
            }
            null
        }
    }

    /** Собирает OkHttpClient со сторожем тайлов и отключённым OkHttp-кэшем. */
    fun buildGuardedClient(
        tileReleaseStore: TileReleaseStore,
        baseOkHttpClient: OkHttpClient = ApiClient.sharedClient,
    ): OkHttpClient = baseOkHttpClient.newBuilder()
        .cache(null)
        .addInterceptor(
            TileGuardInterceptor(
                tileReleaseStore = StoreProvider(tileReleaseStore),
                legacyIndexRef = legacyIndexRef,
                isOnlineProvider = ::checkNetworkOnline,
                glyphAssetProvider = ::loadBundledGlyph,
            ),
        )
        .build()

    /**
     * Application Interceptor: работает ПОСЛЕ прозрачной gzip-распаковки OkHttp (`BridgeInterceptor`),
     * поэтому SHA-256 всегда считается по распакованным байтам ответа.
     */
    internal class TileGuardInterceptor(
        private val tileReleaseStore: TileReleaseProvider,
        private val legacyIndexRef: AtomicReference<TileDigestIndex?>,
        private val isOnlineProvider: () -> Boolean = { true },
        private val glyphAssetProvider: (String) -> ByteArray? = ::loadBundledGlyph,
    ) : Interceptor {

        private val syncHost: String? = try {
            URI(AppConfig.SYNC_BASE_URL).host?.lowercase()
        } catch (_: Exception) {
            null
        }

        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val path = request.url.encodedPath

            // 1. Версионированный тайл выпуска: .../v/<N>/<set>/<z>/<x>/<y>.<ext>
            val releaseTile = TileRelease.parsePath(path)
            if (releaseTile != null && isTileExtension(path)) {
                return interceptReleaseTile(chain, request, path, releaseTile)
            }

            // 2. Legacy-тайлы: .../mvt/<z>/<x>/<y>.mvt или .../tiles/<z>/<x>/<y>.(pbf|mvt)
            val legacyKey = parseLegacyTileKey(path)
            if (legacyKey != null) {
                return interceptLegacyTile(chain, request, path, legacyKey)
            }

            // 3. Глифы шрифтов карты: .../glyphs/<fontstack>/<range>.pbf —
            //    мгновенная оффлайн-отдача из вшитых Noto Sans PBF и прозрачный фоллбэк при сбое сети
            //    (никогда не помечает TileServerHealth упавшим).
            val glyphFile = extractGlyphRangeFile(path)
            if (glyphFile != null) {
                return interceptGlyph(chain, request, glyphFile)
            }

            // 4. Остальные ресурсы стиля (glyphs вне формата, sprites) — пропускаем БЕЗ учёта в TileServerHealth,
            //    чтобы оффлайн-рендеринг PMTiles не вызывал ложный каскад "сервер тайлов недоступен".
            val tracksHealth = isRadarMapHost(request.url.host) && !isStyleAssetPath(path)
            val response = try {
                chain.proceed(request)
            } catch (ioe: IOException) {
                if (tracksHealth && shouldRecordNetworkFailure(chain)) {
                    tileReleaseStore.health.recordFailure()
                }
                throw ioe
            }
            if (tracksHealth) {
                when (response.code) {
                    in 200..299 -> tileReleaseStore.health.recordSuccess()
                    in 500..599 -> tileReleaseStore.health.recordFailure()
                }
            }
            return response
        }

        private fun interceptGlyph(
            chain: Interceptor.Chain,
            request: Request,
            glyphFile: String,
        ): Response {
            // Case A (Offline): сразу отдаём вшитый Noto Sans PBF без сетевого запроса и таймаутов.
            // Для диапазонов вне вшитых 3 файлов (например CJK 20480-20735.pbf) отдаём минимальный
            // валидный пустой protobuf (0 байт — `glyphs {}`) с кодом 200, не дёргая сеть и TileServerHealth.
            if (!isOnlineProvider()) {
                val localBytes = glyphAssetProvider(glyphFile)
                return syntheticGlyphResponse(request, localBytes ?: ByteArray(0))
            }

            // Case B (Online): пробуем сеть, чтобы загружать настоящие Bold/Italic с сервера;
            // при IOException или неуспешном HTTP-ответе закрываем ответ и откатываемся на вшитый PBF,
            // никогда не помечая TileServerHealth упавшим.
            val response = try {
                chain.proceed(request)
            } catch (ioe: IOException) {
                if (!chain.call().isCanceled()) {
                    glyphAssetProvider(glyphFile)?.let { localBytes ->
                        return syntheticGlyphResponse(request, localBytes)
                    }
                }
                throw ioe
            }

            if (!response.isSuccessful) {
                val localBytes = glyphAssetProvider(glyphFile)
                if (localBytes != null) {
                    response.close()
                    return syntheticGlyphResponse(request, localBytes)
                }
            }
            return response
        }

        private fun interceptReleaseTile(
            chain: Interceptor.Chain,
            originalRequest: Request,
            path: String,
            tile: TileRelease.TileRef,
        ): Response {
            val release = tileReleaseStore.release.value
            if (release == null || release.tileAtPath(path) == null) {
                Log.w(TAG, "Tile outside verified release (fail-closed): $path")
                throw IOException("Tile outside verified release: $path")
            }

            val lookup = runBlocking(Dispatchers.IO) {
                tileReleaseStore.bucketFor(tile)
            }

            val index = when (lookup) {
                TileReleaseStore.BucketLookup.Absent -> {
                    // Пустая клетка в подписанном корне -> синтетический 204 без сети.
                    return syntheticNoContent(originalRequest)
                }
                TileReleaseStore.BucketLookup.Unavailable -> {
                    if (isOnlineProvider()) {
                        tileReleaseStore.health.recordFailure()
                    }
                    throw IOException("Tile digest bucket unavailable: ${tile.key}")
                }
                is TileReleaseStore.BucketLookup.Ready -> lookup.index
            }

            if (!index.contains(tile.key)) {
                // В подписанной корзине тайла нет -> синтетический 204 без сетевого запроса.
                return syntheticNoContent(originalRequest)
            }

            return fetchAndVerify(chain, originalRequest, path, tile.key, index)
        }

        private fun interceptLegacyTile(
            chain: Interceptor.Chain,
            originalRequest: Request,
            path: String,
            tileKey: String,
        ): Response {
            val index = legacyIndexRef.get()
            if (index == null) {
                Log.w(TAG, "Legacy tile index unavailable (fail-closed): $path")
                throw IOException("Signed tile index not ready: $path")
            }
            if (!index.contains(tileKey)) {
                return syntheticNoContent(originalRequest)
            }
            return fetchAndVerify(chain, originalRequest, path, tileKey, index)
        }

        private fun fetchAndVerify(
            chain: Interceptor.Chain,
            originalRequest: Request,
            path: String,
            tileKey: String,
            index: TileDigestIndex,
        ): Response {
            // Снимаем условные заголовки (иначе 304 без тела) и Accept-Encoding (чтобы OkHttp сам распаковал gzip).
            val cleanRequest = stripConditionalHeaders(originalRequest)
            val response = try {
                chain.proceed(cleanRequest)
            } catch (ioe: IOException) {
                if (shouldRecordNetworkFailure(chain)) {
                    tileReleaseStore.health.recordFailure()
                }
                throw ioe
            }

            val code = response.code
            if (code == 204 || code == 404) {
                response.close()
                tileReleaseStore.health.recordSuccess()
                return syntheticNoContent(originalRequest)
            }
            if (code != 200) {
                response.close()
                tileReleaseStore.health.recordFailure()
                throw IOException("Tile server returned HTTP $code for $path")
            }

            val body = response.body
            val contentType = body?.contentType()
            val bytes = try {
                body?.bytes() ?: ByteArray(0)
            } catch (ioe: IOException) {
                if (shouldRecordNetworkFailure(chain)) {
                    tileReleaseStore.health.recordFailure()
                }
                throw ioe
            }

            val digest = OtaSignature.sha256Bytes(bytes)
            if (!index.matches(tileKey, digest)) {
                tileReleaseStore.health.recordFailure()
                Log.e(TAG, "Tile SHA-256 mismatch (fail-closed): $path ($tileKey)")
                throw IOException("Tile SHA-256 mismatch: $tileKey")
            }

            tileReleaseStore.health.recordSuccess()
            return response.newBuilder()
                .removeHeader("Content-Encoding")
                .header("Content-Length", bytes.size.toString())
                .body(bytes.toResponseBody(contentType))
                .build()
        }

        private fun shouldRecordNetworkFailure(chain: Interceptor.Chain): Boolean {
            if (chain.call().isCanceled()) return false
            if (!isOnlineProvider()) return false
            return true
        }

        private fun isRadarMapHost(host: String): Boolean {
            val expected = syncHost ?: return false
            return host.equals(expected, ignoreCase = true)
        }

        companion object {
            private val GLYPH_RANGE_REGEX = Regex("^\\d+-\\d+\\.pbf$")
            private val PROTOBUF_MEDIA_TYPE = "application/x-protobuf".toMediaType()

            fun stripConditionalHeaders(request: Request): Request = request.newBuilder()
                .removeHeader("If-None-Match")
                .removeHeader("If-Modified-Since")
                .removeHeader("Accept-Encoding")
                .build()

            fun isTileExtension(path: String): Boolean {
                val lower = path.substringBefore('?').lowercase()
                return lower.endsWith(".pbf") || lower.endsWith(".mvt")
            }

            fun isStyleAssetPath(rawPath: String): Boolean {
                val clean = rawPath.substringBefore('?').lowercase()
                return clean.contains("/glyphs/") || clean.contains("/sprite/")
            }

            fun isValidGlyphRangeFile(rangeFile: String): Boolean = GLYPH_RANGE_REGEX.matches(rangeFile)

            /**
             * Извлекает имя файла диапазона глифов (`"<start>-<end>.pbf"`) из пути вида
             * `/glyphs/<fontstack>/<range>.pbf` или `/<prefix>/glyphs/<fontstack>/<range>.pbf`.
             *
             * Поддерживает URL-кодированные пробелы (`%20`) в `<fontstack>`, строго валидирует
             * `<range>.pbf` по `^\d+-\d+\.pbf$` и отклоняет любые попытки path traversal (`..`).
             */
            fun extractGlyphRangeFile(path: String): String? {
                val clean = path.substringBefore('?')
                if (!clean.startsWith('/') || clean.contains("..")) return null
                val segments = clean.trimStart('/').split('/')
                val glyphsIdx = segments.indexOfLast { it.equals("glyphs", ignoreCase = true) }
                if (glyphsIdx < 0 || segments.size - glyphsIdx != 3) return null
                val fontstack = segments[glyphsIdx + 1]
                val rangeFile = segments[glyphsIdx + 2]
                if (fontstack.isEmpty() || fontstack == "." || fontstack == "..") return null
                if (
                    fontstack.contains("%2e", ignoreCase = true) ||
                    fontstack.contains("%2f", ignoreCase = true) ||
                    fontstack.contains("%5c", ignoreCase = true) ||
                    fontstack.contains('\\')
                ) {
                    return null
                }
                if (!GLYPH_RANGE_REGEX.matches(rangeFile)) return null
                return rangeFile
            }

            /** Извлекает `"z/x/y"` из legacy-путей `.../mvt/z/x/y.mvt` или `.../tiles/z/x/y.(pbf|mvt)`. */
            fun parseLegacyTileKey(rawPath: String): String? {
                val clean = rawPath.substringBefore('?')
                if (!isTileExtension(clean)) return null
                val parts = clean.split('/').filter { it.isNotEmpty() }
                val markerIdx = maxOf(parts.lastIndexOf("mvt"), parts.lastIndexOf("tiles"))
                if (markerIdx < 0 || parts.size - markerIdx != 4) return null
                val z = parts[markerIdx + 1].toIntOrNull() ?: return null
                val x = parts[markerIdx + 2].toIntOrNull() ?: return null
                val yStr = parts[markerIdx + 3].substringBeforeLast('.')
                val y = yStr.toIntOrNull() ?: return null
                if (z !in 0..24) return null
                val limit = 1 shl z
                if (x < 0 || y < 0 || x >= limit || y >= limit) return null
                return "$z/$x/$y"
            }

            private fun syntheticGlyphResponse(request: Request, bytes: ByteArray): Response = Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "application/x-protobuf")
                .header("Content-Length", bytes.size.toString())
                .header("Cache-Control", "no-store")
                .body(bytes.toResponseBody(PROTOBUF_MEDIA_TYPE))
                .build()

            private fun syntheticNoContent(request: Request): Response = Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(204)
                .message("No Content")
                .body(ByteArray(0).toResponseBody(null))
                .build()
        }
    }
}
