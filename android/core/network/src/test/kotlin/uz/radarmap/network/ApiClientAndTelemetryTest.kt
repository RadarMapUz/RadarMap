package uz.radarmap.network

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import uz.radarmap.data.CrashReport
import uz.radarmap.data.Storage

class ApiClientAndTelemetryTest {

    private data class CapturedRequest(
        val url: String,
        val method: String,
        val body: String,
    )

    private fun stubClient(
        statusCode: Int = 200,
        responseJson: String = """{"ok":true}""",
        onRequest: (CapturedRequest) -> Unit = {},
    ): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val req = chain.request()
            val bodyStr = req.body?.let { body ->
                Buffer().also { body.writeTo(it) }.readUtf8()
            }.orEmpty()
            onRequest(CapturedRequest(req.url.toString(), req.method, bodyStr))
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(statusCode)
                .message(if (statusCode in 200..299) "OK" else "ERR")
                .body(responseJson.toResponseBody("application/json; charset=utf-8".toMediaType()))
                .build()
        }
        .build()

    // --- ApiClient cleartext defense-in-depth ---

    @Test
    fun resolveUrlAllowsHttpsAndLocalhostOnly() {
        val httpsClient = ApiClient(baseUrl = "https://soulmed.uz/radarmap")
        assertEquals("https://soulmed.uz/radarmap/api/eta", httpsClient.resolveUrl("api/eta"))
        assertEquals("https://soulmed.uz/radarmap/api/stat", httpsClient.resolveUrl("/api/stat"))
        assertEquals("https://cdn.example.uz/file.bin", httpsClient.resolveUrl("https://cdn.example.uz/file.bin"))
        assertEquals("http://127.0.0.1:8090/api/eta", httpsClient.resolveUrl("http://127.0.0.1:8090/api/eta"))
        assertEquals("http://localhost:8090/api/health", httpsClient.resolveUrl("http://localhost:8090/api/health"))
        assertEquals("http://[::1]:8090/api/health", httpsClient.resolveUrl("http://[::1]:8090/api/health"))

        val localClient = ApiClient(baseUrl = "http://127.0.0.1:18090")
        assertEquals("http://127.0.0.1:18090/api/eta", localClient.resolveUrl("api/eta"))
    }

    @Test
    fun resolveUrlRejectsRemoteCleartextAndSpoofedLoopbackHosts() {
        val client = ApiClient(baseUrl = "https://soulmed.uz/radarmap")
        val forbidden = listOf(
            "http://soulmed.uz/radarmap/api/eta",
            "HTTP://SOULMED.UZ/radarmap/api/eta",
            "http://example.com/api/stat",
            "http://127.0.0.1.evil.com/api/eta",
            "http://localhost.evil.com/api/eta",
            "http://127.0.0.1@evil.com/api/eta",
        )
        for (url in forbidden) {
            try {
                client.resolveUrl(url)
                fail("Expected cleartext URL to be rejected: $url")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message.orEmpty().contains("Cleartext"))
            }
        }

        val cleartextBase = ApiClient(baseUrl = "http://evil.example.com/radarmap")
        try {
            cleartextBase.resolveUrl("api/eta")
            fail("Expected cleartext remote baseUrl to be rejected")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("Cleartext"))
        }
    }

    @Test
    fun postOutcomeRejectsCleartextRemoteUrlWithoutNetworkCall() = runTest {
        var called = false
        val client = ApiClient(
            baseUrl = "https://soulmed.uz/radarmap",
            client = stubClient { called = true },
        )
        val outcome = client.postOutcome("http://evil.example.com/api/eta", "{}")
        assertEquals(ApiClient.PostOutcome.REJECTED, outcome)
        assertFalse("OkHttp must not be invoked for cleartext remote URL", called)
    }

    @Test
    fun sharedClientDisablesSslDowngradeRedirects() {
        assertFalse(ApiClient.sharedClient.followSslRedirects)
    }

    // --- TelemetryAndShareService.pushEta ---

    @Test
    fun pushEtaFormatsPayloadMatchingVpsContractAndReturnsTrueOnAccepted() = runTest {
        val captured = ArrayList<CapturedRequest>()
        val api = ApiClient(
            baseUrl = "http://127.0.0.1:18090",
            client = stubClient(statusCode = 200) { captured.add(it) },
        )
        val service = TelemetryAndShareService(api) { "anon-id" }

        val ok = service.pushEta(
            token = "AbCdEfGhIjKlMnOpQrStUvWx",
            etaEpochSec = 1_750_000_900L,
            remainingKm = 12.345,
            driverName = "  Зафар\n  ",
            active = true,
            revoke = false,
            writeKey = "WriteKey123456789012345678901234",
            goingHome = true,
        )

        assertTrue(ok)
        assertEquals(1, captured.size)
        assertEquals("http://127.0.0.1:18090/api/eta", captured[0].url)
        assertEquals("POST", captured[0].method)

        val obj = Json.parseToJsonElement(captured[0].body).jsonObject
        assertEquals("WriteKey123456789012345678901234", obj["key"]?.jsonPrimitive?.content)
        assertEquals("AbCdEfGhIjKlMnOpQrStUvWx", obj["token"]?.jsonPrimitive?.content)
        assertEquals(1_750_000_900L, obj["eta"]?.jsonPrimitive?.long)
        assertEquals(12_345, obj["left_m"]?.jsonPrimitive?.int)
        assertEquals("driving", obj["status"]?.jsonPrimitive?.content)
        assertEquals("Зафар", obj["name"]?.jsonPrimitive?.content)
        assertEquals(true, obj["home"]?.jsonPrimitive?.boolean)
        assertNull(obj["revoke"])
    }

    @Test
    fun pushEtaNormalizesIdleAndRevokeToEndedForVpsCompatibility() = runTest {
        val captured = ArrayList<CapturedRequest>()
        val api = ApiClient(
            baseUrl = "https://soulmed.uz/radarmap",
            client = stubClient(statusCode = 200) { captured.add(it) },
        )
        val service = TelemetryAndShareService(api) { "anon-id" }

        val ok = service.pushEta(
            writeKey = "WriteKey123456789012345678901234",
            publicToken = "AbCdEfGhIjKlMnOpQrStUvWx",
            etaEpochSec = null,
            leftMeters = -50,
            status = "idle",
            driverName = null,
            goingHome = false,
            revoke = true,
        )

        assertTrue(ok)
        val obj = Json.parseToJsonElement(captured.single().body).jsonObject
        assertEquals("ended", obj["status"]?.jsonPrimitive?.content)
        assertEquals(true, obj["revoke"]?.jsonPrimitive?.boolean)
        assertEquals(0, obj["left_m"]?.jsonPrimitive?.int)
        assertNull(obj["eta"])
        assertNull(obj["name"])
    }

    @Test
    fun pushEtaReturnsFalseOnServerError() = runTest {
        val api = ApiClient(
            baseUrl = "https://soulmed.uz/radarmap",
            client = stubClient(statusCode = 503),
        )
        val service = TelemetryAndShareService(api) { "anon-id" }

        val ok = service.pushEta(
            token = "AbCdEfGhIjKlMnOpQrStUvWx",
            etaEpochSec = 1_750_000_900L,
            remainingKm = 3.2,
            active = true,
        )
        assertFalse(ok)
    }

    // --- TelemetryAndShareService.sendUsageStat ---

    @Test
    fun sendUsageStatPostsToApiStatWithMetricsScopeAndPrivacyFiltering() = runTest {
        val captured = ArrayList<CapturedRequest>()
        val requestedScopes = ArrayList<Storage.AnonScope>()
        val api = ApiClient(
            baseUrl = "https://soulmed.uz/radarmap",
            client = stubClient(statusCode = 200) { captured.add(it) },
        )
        val service = TelemetryAndShareService(api) { scope ->
            requestedScopes.add(scope)
            "metrics-anon-uuid-01"
        }

        val ok = service.sendUsageStat(
            event = "map_open",
            payload = mapOf(
                "day" to "2026-12-10",
                "app" to "2.5.0",
                "os" to "14",
                "model" to "Pixel 8",
                "location_auth" to "always",
                "onboarded" to true,
                "trips" to 3,
                "km" to 42.5,
                "alerts" to 12,
                "passes" to 9,
                "reports" to 1,
                "screens" to mapOf("map_open" to 4, "settings" to 2),
                "androidAuto" to mapOf("sessions" to 1),
                "dataVersions" to mapOf("cameras" to 123, "secret_key" to 999),
                // Must NEVER leak into /api/stat payload:
                "lat" to 41.3111,
                "lon" to 69.2797,
                "phone" to "+998901234567",
            ),
        )

        assertTrue(ok)
        assertEquals(listOf(Storage.AnonScope.METRICS), requestedScopes)
        assertEquals(1, captured.size)
        assertEquals("https://soulmed.uz/radarmap/api/stat", captured[0].url)

        val obj = Json.parseToJsonElement(captured[0].body).jsonObject
        assertEquals("metrics-anon-uuid-01", obj["device"]?.jsonPrimitive?.content)
        assertEquals("2026-12-10", obj["day"]?.jsonPrimitive?.content)
        assertEquals("android", obj["platform"]?.jsonPrimitive?.content)
        assertEquals("2.5.0", obj["app"]?.jsonPrimitive?.content)
        assertEquals("always", obj["location_auth"]?.jsonPrimitive?.content)
        assertEquals(true, obj["onboarded"]?.jsonPrimitive?.boolean)
        assertEquals(3, obj["trips"]?.jsonPrimitive?.int)
        assertEquals(42.5, obj["km"]?.jsonPrimitive?.double ?: 0.0, 1e-6)
        assertEquals(5, obj["screens"]?.jsonObject?.get("map_open")?.jsonPrimitive?.int)
        assertEquals(2, obj["screens"]?.jsonObject?.get("settings")?.jsonPrimitive?.int)
        assertEquals(1, obj["androidAuto"]?.jsonObject?.get("sessions")?.jsonPrimitive?.int)
        assertEquals(123, obj["dataVersions"]?.jsonObject?.get("cameras")?.jsonPrimitive?.int)
        assertNull("Unknown dataVersions keys must be dropped", obj["dataVersions"]?.jsonObject?.get("secret_key"))
        assertNull("Latitude must never be sent in usage stats", obj["lat"])
        assertNull("Longitude must never be sent in usage stats", obj["lon"])
        assertNull("PII must never be sent in usage stats", obj["phone"])
    }

    // --- TelemetryAndShareService.sendCrashDiagnostic ---

    @Test
    fun buildCrashDiagnosticBodyMatchesVpsMetricsSchemaWithZeroPii() {
        val rawReport = CrashReport(
            appVersion = "2.5.0",
            versionCode = 4L,
            sdkInt = 35,
            manufacturer = "Google",
            model = "Pixel 8",
            abi = "arm64-v8a",
            threadName = "main",
            timestampSec = 1_796_920_000L,
            exceptionClass = "java.lang.IllegalStateException",
            message = "Crash near 41.311081, 69.240562 for +998 90 123 45 67 (driver@example.com)",
            stackTrace = "java.lang.IllegalStateException: near 41.311081, 69.240562 t=abcdef1234567890\n\tat uz.radarmap.Map.render(Map.kt:88)",
        )

        val body = TelemetryAndShareService.buildCrashDiagnosticBody(
            deviceId = "metrics-anon-uuid-42",
            report = rawReport,
        )

        assertFalse("Coordinates must never appear in diagnostic body", body.contains("41.311081"))
        assertFalse("Coordinates must never appear in diagnostic body", body.contains("69.240562"))
        assertFalse("Phone must never appear in diagnostic body", body.contains("+998 90 123 45 67"))
        assertFalse("Email must never appear in diagnostic body", body.contains("driver@example.com"))
        assertFalse("Secret token must never appear in diagnostic body", body.contains("abcdef1234567890"))

        val root = Json.parseToJsonElement(body).jsonObject
        assertEquals("metrics-anon-uuid-42", root["device"]?.jsonPrimitive?.content)
        assertEquals("diagnostic", root["kind"]?.jsonPrimitive?.content)

        val payload = root["payload"]!!.jsonObject
        assertEquals("android_crash", payload["type"]?.jsonPrimitive?.content)
        assertEquals("2.5.0", payload["app"]?.jsonPrimitive?.content)
        assertEquals(4L, payload["code"]?.jsonPrimitive?.long)
        assertEquals(35, payload["sdk"]?.jsonPrimitive?.int)
        assertEquals("Google", payload["manufacturer"]?.jsonPrimitive?.content)
        assertEquals("Pixel 8", payload["model"]?.jsonPrimitive?.content)
        assertEquals("arm64-v8a", payload["abi"]?.jsonPrimitive?.content)
        assertEquals("main", payload["thread"]?.jsonPrimitive?.content)
        assertEquals(1_796_920_000L, payload["at"]?.jsonPrimitive?.long)
        assertEquals("java.lang.IllegalStateException", payload["exception"]?.jsonPrimitive?.content)
        assertTrue(payload["message"]!!.jsonPrimitive.content.contains("<coord>"))
        assertTrue(payload["stack"]!!.jsonPrimitive.content.contains("uz.radarmap.Map.render(Map.kt:88)"))
        assertTrue(payload["stack"]!!.jsonPrimitive.content.contains("t=<redacted>"))
        assertNull("No top-level lat allowed", root["lat"])
        assertNull("No top-level lon allowed", root["lon"])
        assertNull("No payload lat allowed", payload["lat"])
        assertNull("No payload lon allowed", payload["lon"])
    }

    @Test
    fun sendCrashDiagnosticPostsToApiMetricsWithMetricsScope() = runTest {
        val captured = ArrayList<CapturedRequest>()
        val requestedScopes = ArrayList<Storage.AnonScope>()
        val api = ApiClient(
            baseUrl = "https://soulmed.uz/radarmap",
            client = stubClient(statusCode = 200) { captured.add(it) },
        )
        val service = TelemetryAndShareService(api) { scope ->
            requestedScopes.add(scope)
            "metrics-anon-crash-id"
        }

        val report = CrashReport(
            appVersion = "2.5.0",
            versionCode = 4L,
            sdkInt = 35,
            manufacturer = "Samsung",
            model = "SM-S921B",
            abi = "arm64-v8a",
            threadName = "DefaultDispatcher-worker-1",
            timestampSec = 1_796_920_123L,
            exceptionClass = "java.lang.RuntimeException",
            message = "Tile parse error",
            stackTrace = "java.lang.RuntimeException: Tile parse error\n\tat uz.radarmap.Tile.load(Tile.kt:12)",
        )

        val ok = service.sendCrashDiagnostic(report)
        assertTrue(ok)
        assertEquals(listOf(Storage.AnonScope.METRICS), requestedScopes)
        assertEquals(1, captured.size)
        assertEquals("https://soulmed.uz/radarmap/api/metrics", captured[0].url)
        assertEquals("POST", captured[0].method)

        val root = Json.parseToJsonElement(captured[0].body).jsonObject
        assertEquals("metrics-anon-crash-id", root["device"]?.jsonPrimitive?.content)
        assertEquals("diagnostic", root["kind"]?.jsonPrimitive?.content)
        assertEquals("android_crash", root["payload"]?.jsonObject?.get("type")?.jsonPrimitive?.content)
    }

    @Test
    fun sendCrashDiagnosticReturnsFalseOnRateLimitOrServerError() = runTest {
        val report = CrashReport(
            appVersion = "2.5.0",
            versionCode = 4L,
            sdkInt = 35,
            manufacturer = "Google",
            model = "Pixel 8",
            abi = "arm64-v8a",
            threadName = "main",
            timestampSec = 1_796_920_123L,
            exceptionClass = "java.lang.RuntimeException",
            message = "Oops",
            stackTrace = "trace",
        )

        val rateLimited = TelemetryAndShareService(
            api = ApiClient(baseUrl = "https://soulmed.uz/radarmap", client = stubClient(statusCode = 429)),
            anonIdProvider = { "metrics-anon-id" },
        )
        assertFalse(rateLimited.sendCrashDiagnostic(report))

        val serverError = TelemetryAndShareService(
            api = ApiClient(baseUrl = "https://soulmed.uz/radarmap", client = stubClient(statusCode = 503)),
            anonIdProvider = { "metrics-anon-id" },
        )
        assertFalse(serverError.sendCrashDiagnostic(report))
    }
}
