package uz.radarmap.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import uz.radarmap.domain.AppConfig
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/**
 * Единая точка сетевых запросов RadarMap (зеркало `RadarMap/Support/APIClient.swift`).
 * Общий HTTP/2 пул OkHttp без кук и дискового кэша — попутные запросы `NetScheduler`
 * делят одно TCP+TLS соединение и экономят сотовое радио.
 */
class ApiClient(
    val baseUrl: String = AppConfig.SYNC_BASE_URL,
    private val client: OkHttpClient = sharedClient,
    val json: Json = defaultJson,
) {
    class HttpStatusException(
        val statusCode: Int,
        val path: String,
        val responseBody: ByteArray = ByteArray(0),
    ) : IOException("HTTP $statusCode at $path")

    data class ConditionalResult<T>(
        val value: T,
        val etag: String?,
        val serverEpochSec: Long?,
    )

    data class RawConditionalResult(
        val bytes: ByteArray,
        val etag: String?,
        val serverEpochSec: Long?,
    )

    data class RawStatusResult(
        val statusCode: Int,
        val bytes: ByteArray,
        val contentType: String?,
        val headerValue: String?,
    )

    enum class PostOutcome { ACCEPTED, RETRY, REJECTED }

    fun withTimeouts(readTimeoutSec: Long, callTimeoutSec: Long): ApiClient = ApiClient(
        baseUrl = baseUrl,
        client = client.newBuilder()
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .callTimeout(callTimeoutSec, TimeUnit.SECONDS)
            .build(),
        json = json,
    )

    suspend fun <T> get(path: String, serializer: KSerializer<T>): T {
        val bytes = getBytes(path)
        return json.decodeFromString(serializer, bytes.toString(Charsets.UTF_8))
    }

    suspend fun getBytes(path: String): ByteArray = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(resolveUrl(path)).get().build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw HttpStatusException(resp.code, path)
            resp.body?.bytes() ?: ByteArray(0)
        }
    }

    suspend fun <T> getIfChanged(
        path: String,
        serializer: KSerializer<T>,
        etag: String?,
    ): ConditionalResult<T>? {
        val raw = getRawIfChanged(path, etag) ?: return null
        val value = json.decodeFromString(serializer, raw.bytes.toString(Charsets.UTF_8))
        return ConditionalResult(value, raw.etag, raw.serverEpochSec)
    }

    suspend fun getRawIfChanged(path: String, etag: String?): RawConditionalResult? = withContext(Dispatchers.IO) {
        val b = Request.Builder().url(resolveUrl(path)).get()
        if (!etag.isNullOrEmpty()) b.header("If-None-Match", etag)
        client.newCall(b.build()).execute().use { resp ->
            if (resp.code == 304) return@withContext null
            if (!resp.isSuccessful) throw HttpStatusException(resp.code, path)
            val bytes = resp.body?.bytes() ?: ByteArray(0)
            val serverEpoch = resp.header("Date")?.let { parseHttpDateEpochSec(it) }
            RawConditionalResult(bytes, resp.header("ETag"), serverEpoch)
        }
    }

    suspend fun getRaw(
        path: String,
        query: List<Pair<String, String>> = emptyList(),
        extractHeader: String? = null,
    ): RawStatusResult = withContext(Dispatchers.IO) {
        val urlBuilder = resolveUrl(path).toHttpUrl().newBuilder()
        for ((k, v) in query) urlBuilder.addQueryParameter(k, v)
        val req = Request.Builder().url(urlBuilder.build()).get().build()
        client.newCall(req).execute().use { resp ->
            RawStatusResult(
                statusCode = resp.code,
                bytes = resp.body?.bytes() ?: ByteArray(0),
                contentType = resp.header("Content-Type"),
                headerValue = extractHeader?.let { resp.header(it) },
            )
        }
    }

    suspend fun <T> postJson(path: String, jsonBody: String, serializer: KSerializer<T>): T = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(resolveUrl(path))
            .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val errBody = runCatching { resp.peekBody(MAX_ERROR_BODY_BYTES).bytes() }.getOrDefault(ByteArray(0))
                throw HttpStatusException(resp.code, path, errBody)
            }
            val text = resp.body?.string().orEmpty()
            json.decodeFromString(serializer, text)
        }
    }

    /**
     * POST JSON с возвратом сырого HTTP-статуса и байтов тела (не бросает исключение на 4xx/5xx).
     * Нужен для разбора тела 429 (`ReportRateLimit.refusal`) и точных кодов отказа (403/409/5xx).
     */
    suspend fun postRaw(path: String, jsonBody: String): RawStatusResult = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(resolveUrl(path))
            .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        client.newCall(req).execute().use { resp ->
            RawStatusResult(
                statusCode = resp.code,
                bytes = resp.body?.bytes() ?: ByteArray(0),
                contentType = resp.header("Content-Type"),
                headerValue = resp.header("Retry-After"),
            )
        }
    }

    suspend fun postOutcome(path: String, jsonBody: String): PostOutcome = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(resolveUrl(path))
                .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(req).execute().use { resp ->
                outcomeForStatus(resp.code)
            }
        } catch (_: IllegalArgumentException) {
            PostOutcome.REJECTED
        } catch (_: Exception) {
            PostOutcome.RETRY
        }
    }

    suspend fun downloadToFile(
        path: String,
        target: File,
        onProgress: (Double) -> Unit = {},
    ) = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(resolveUrl(path)).get().build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw HttpStatusException(resp.code, path)
            val body = resp.body ?: throw IOException("Empty body at $path")
            val total = body.contentLength()
            target.parentFile?.mkdirs()
            val buf = ByteArray(64 * 1024)
            var downloaded = 0L
            body.byteStream().use { input ->
                FileOutputStream(target).use { output ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        downloaded += n
                        if (total > 0) onProgress((downloaded.toDouble() / total).coerceIn(0.0, 1.0))
                    }
                    output.fd.sync()
                }
            }
        }
    }

    fun resolveUrl(path: String): String {
        val trimmed = path.trim()
        val resolved = if (
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            val root = if (baseUrl.endsWith("/")) baseUrl.dropLast(1) else baseUrl
            val clean = if (trimmed.startsWith("/")) trimmed.drop(1) else trimmed
            "$root/$clean"
        }
        val parsed = resolved.toHttpUrl()
        require(parsed.scheme == "https" || isAllowedCleartextHost(parsed.host)) {
            "Cleartext HTTP is forbidden for remote host: ${parsed.host}"
        }
        return resolved
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val MAX_ERROR_BODY_BYTES: Long = 16L * 1024L

        internal fun isAllowedCleartextHost(host: String): Boolean {
            val lower = host.lowercase()
            return lower == "127.0.0.1" || lower == "localhost" || lower == "::1"
        }

        val defaultJson: Json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            encodeDefaults = true
        }

        val sharedClient: OkHttpClient = OkHttpClient.Builder()
            .dispatcher(Dispatcher().apply { maxRequestsPerHost = 16 })
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followSslRedirects(false)
            .addNetworkInterceptor { chain ->
                val url = chain.request().url
                if (url.scheme != "https" && !isAllowedCleartextHost(url.host)) {
                    throw IOException("Cleartext HTTP is forbidden for remote host: ${url.host}")
                }
                chain.proceed(chain.request())
            }
            .build()

        fun outcomeForStatus(code: Int): PostOutcome = when (code) {
            in 200..299 -> PostOutcome.ACCEPTED
            400, 413, 415, 422 -> PostOutcome.REJECTED
            else -> PostOutcome.RETRY
        }

        fun parseHttpDateEpochSec(header: String): Long? = try {
            ZonedDateTime.parse(header.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond()
        } catch (_: Exception) {
            null
        }
    }
}
