package uz.radarmap.map

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Timeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import uz.radarmap.crypto.OtaSignature
import uz.radarmap.crypto.TileDigestIndex
import uz.radarmap.domain.TileRelease
import uz.radarmap.network.TileReleaseStore
import uz.radarmap.network.TileServerHealth
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class EngineTileGuardTest {

    private class FakeProvider(
        initialRelease: TileRelease? = null,
        private val lookupFn: (TileRelease.TileRef) -> TileReleaseStore.BucketLookup = { TileReleaseStore.BucketLookup.Unavailable },
    ) : EngineTileGuard.TileReleaseProvider {
        override val release: StateFlow<TileRelease?> = MutableStateFlow(initialRelease)
        override val health: TileServerHealth = TileServerHealth()
        override suspend fun bucketFor(tile: TileRelease.TileRef): TileReleaseStore.BucketLookup = lookupFn(tile)
    }

    private class FakeCall : Call {
        override fun request(): Request = Request.Builder().url("https://example.com").build()
        override fun execute(): Response = error("unused")
        override fun enqueue(responseCallback: okhttp3.Callback) = error("unused")
        override fun cancel() {}
        override fun isExecuted(): Boolean = false
        override fun isCanceled(): Boolean = false
        override fun timeout(): Timeout = Timeout.NONE
        override fun clone(): Call = FakeCall()
    }

    private class FakeChain(
        private val req: Request,
        private val handler: (Request) -> Response,
    ) : Interceptor.Chain {
        val proceedCount = AtomicInteger(0)
        var lastForwardedRequest: Request? = null

        override fun request(): Request = req
        override fun proceed(request: Request): Response {
            proceedCount.incrementAndGet()
            lastForwardedRequest = request
            return handler(request)
        }
        override fun connection(): Connection? = null
        override fun call(): Call = FakeCall()
        override fun connectTimeoutMillis(): Int = 10_000
        override fun withConnectTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
        override fun readTimeoutMillis(): Int = 10_000
        override fun withReadTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
        override fun writeTimeoutMillis(): Int = 10_000
        override fun withWriteTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
    }

    private fun okResponse(request: Request, body: ByteArray): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .header("Content-Encoding", "gzip")
        .body(body.toResponseBody("application/x-protobuf".toMediaType()))
        .build()

    @Test
    fun stripConditionalHeadersRemovesEtagIfModifiedAndAcceptEncoding() {
        val req = Request.Builder()
            .url("https://soulmed.uz/radarmap/mvt/14/11339/6102.mvt")
            .header("If-None-Match", "\"etag-123\"")
            .header("If-Modified-Since", "Wed, 21 Oct 2025 07:28:00 GMT")
            .header("Accept-Encoding", "gzip")
            .header("User-Agent", "RadarMap-Android")
            .build()

        val cleaned = EngineTileGuard.TileGuardInterceptor.stripConditionalHeaders(req)
        assertNull(cleaned.header("If-None-Match"))
        assertNull(cleaned.header("If-Modified-Since"))
        assertNull(cleaned.header("Accept-Encoding"))
        assertEquals("RadarMap-Android", cleaned.header("User-Agent"))
    }

    @Test
    fun parseLegacyTileKeyParsesValidPathsAndRejectsInvalidOnes() {
        assertEquals(
            "14/11339/6102",
            EngineTileGuard.TileGuardInterceptor.parseLegacyTileKey("/radarmap/mvt/14/11339/6102.mvt"),
        )
        assertEquals(
            "10/708/381",
            EngineTileGuard.TileGuardInterceptor.parseLegacyTileKey("/tiles/10/708/381.pbf?v=2"),
        )
        assertNull(EngineTileGuard.TileGuardInterceptor.parseLegacyTileKey("/radarmap/glyphs/0-255.pbf"))
        assertNull(EngineTileGuard.TileGuardInterceptor.parseLegacyTileKey("/radarmap/mvt/2/9/9.mvt")) // out of bounds for z=2
        assertNull(EngineTileGuard.TileGuardInterceptor.parseLegacyTileKey("/radarmap/mvt/14/11339/6102.json"))
    }

    @Test
    fun failClosedWhenNoSignedIndexLoadedForLegacyTile() {
        val provider = FakeProvider()
        val interceptor = EngineTileGuard.TileGuardInterceptor(provider, AtomicReference(null))
        val req = Request.Builder().url("https://soulmed.uz/radarmap/mvt/14/11339/6102.mvt").build()
        val chain = FakeChain(req) { okResponse(it, byteArrayOf(1, 2, 3)) }

        try {
            interceptor.intercept(chain)
            fail("Expected IOException when signed legacy tile index is missing")
        } catch (_: IOException) {
            assertEquals(0, chain.proceedCount.get())
        }
    }

    @Test
    fun synthetic204WhenTileAbsentFromSignedIndexWithoutNetworkCall() {
        val goodPayload = "valid-mvt-bytes".toByteArray()
        val index = TileDigestIndex.fromMap(1L, mapOf("14/11339/6102" to OtaSignature.sha256Hex(goodPayload)))
        val provider = FakeProvider()
        val interceptor = EngineTileGuard.TileGuardInterceptor(provider, AtomicReference(index))

        val absentReq = Request.Builder().url("https://soulmed.uz/radarmap/mvt/14/11340/6102.mvt").build()
        val chain = FakeChain(absentReq) { okResponse(it, goodPayload) }

        val res = interceptor.intercept(chain)
        assertEquals(204, res.code)
        assertEquals(0, chain.proceedCount.get())
    }

    @Test
    fun verifiedTilePassesWithExactBytesAndStrippedConditionalHeaders() {
        val goodPayload = byteArrayOf(0x1A, 0x2B, 0x3C, 0x4D, 0x5E)
        val index = TileDigestIndex.fromMap(1L, mapOf("14/11339/6102" to OtaSignature.sha256Hex(goodPayload)))
        val provider = FakeProvider()
        val interceptor = EngineTileGuard.TileGuardInterceptor(provider, AtomicReference(index))

        val req = Request.Builder()
            .url("https://soulmed.uz/radarmap/mvt/14/11339/6102.mvt")
            .header("If-None-Match", "\"abc\"")
            .build()
        val chain = FakeChain(req) { okResponse(it, goodPayload) }

        val res = interceptor.intercept(chain)
        assertEquals(200, res.code)
        assertEquals(1, chain.proceedCount.get())
        assertNull(chain.lastForwardedRequest?.header("If-None-Match"))
        assertNull(res.header("Content-Encoding"))
        assertArrayEquals(goodPayload, res.body?.bytes())
        assertFalse(provider.health.isDown.value)
    }

    @Test
    fun tamperedTileRejectedFailClosedAndRecordedInHealth() {
        val goodPayload = byteArrayOf(0x1A, 0x2B, 0x3C, 0x4D, 0x5E)
        val tamperedPayload = byteArrayOf(0x1A, 0x2B, 0x3C, 0x4D, 0x5F)
        val index = TileDigestIndex.fromMap(1L, mapOf("14/11339/6102" to OtaSignature.sha256Hex(goodPayload)))
        val provider = FakeProvider()
        val interceptor = EngineTileGuard.TileGuardInterceptor(provider, AtomicReference(index))

        val req = Request.Builder().url("https://soulmed.uz/radarmap/mvt/14/11339/6102.mvt").build()
        val chain = FakeChain(req) { okResponse(it, tamperedPayload) }

        try {
            interceptor.intercept(chain)
            fail("Expected IOException on SHA-256 mismatch")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("SHA-256 mismatch"))
        }
    }

    @Test
    fun tileServerHealthTripsAfterFourFailuresAndRecoversOnSuccess() {
        val health = TileServerHealth()
        val t0 = 1_700_000_000_000L
        assertFalse(health.isDown.value)
        health.recordFailure(t0)
        health.recordFailure(t0 + 1_000)
        health.recordFailure(t0 + 2_000)
        assertFalse(health.isDown.value)
        health.recordFailure(t0 + 3_000)
        assertTrue(health.isDown.value)

        health.recordSuccess()
        assertFalse(health.isDown.value)
    }

    @Test
    fun glyphAndSpriteNetworkErrorsNeverTripTileServerHealth() {
        val provider = FakeProvider()
        val interceptor = EngineTileGuard.TileGuardInterceptor(provider, AtomicReference(null))
        val urls = listOf(
            "https://soulmed.uz/radarmap/glyphs/Noto%20Sans%20Regular/0-255.pbf",
            "https://soulmed.uz/radarmap/glyphs/Noto%20Sans%20Regular/1024-1279.pbf",
            "https://soulmed.uz/radarmap/sprite/sprite@2x.json",
            "https://soulmed.uz/radarmap/sprite/sprite@2x.png",
            "https://soulmed.uz/radarmap/glyphs/Noto%20Sans%20Bold/0-255.pbf",
        )
        for (url in urls) {
            val req = Request.Builder().url(url).build()
            val chain = FakeChain(req) { throw UnknownHostException("offline") }
            try {
                interceptor.intercept(chain)
                fail("Expected UnknownHostException to propagate")
            } catch (_: UnknownHostException) {
                // expected
            }
        }
        assertFalse("Glyph/sprite offline failures must not mark tile server down", provider.health.isDown.value)
    }

    @Test
    fun offlineVectorTileConnectErrorsDoNotTripTileServerHealth() {
        val goodPayload = byteArrayOf(1, 2, 3, 4)
        val index = TileDigestIndex.fromMap(1L, mapOf("14/11339/6102" to OtaSignature.sha256Hex(goodPayload)))
        val provider = FakeProvider()
        val interceptor = EngineTileGuard.TileGuardInterceptor(
            tileReleaseStore = provider,
            legacyIndexRef = AtomicReference(index),
            isOnlineProvider = { false },
        )
        val req = Request.Builder().url("https://soulmed.uz/radarmap/mvt/14/11339/6102.mvt").build()
        repeat(6) {
            val chain = FakeChain(req) { throw ConnectException("Network is unreachable") }
            try {
                interceptor.intercept(chain)
                fail("Expected ConnectException")
            } catch (_: ConnectException) {
                // expected
            }
        }
        assertFalse("Offline connectivity loss must not mark tile server down", provider.health.isDown.value)
    }

    @Test
    fun onlineVectorTileFailuresDoTripTileServerHealth() {
        val goodPayload = byteArrayOf(1, 2, 3, 4)
        val index = TileDigestIndex.fromMap(1L, mapOf("14/11339/6102" to OtaSignature.sha256Hex(goodPayload)))
        val provider = FakeProvider()
        val interceptor = EngineTileGuard.TileGuardInterceptor(
            tileReleaseStore = provider,
            legacyIndexRef = AtomicReference(index),
            isOnlineProvider = { true },
        )
        val req = Request.Builder().url("https://soulmed.uz/radarmap/mvt/14/11339/6102.mvt").build()
        repeat(4) {
            val chain = FakeChain(req) { throw ConnectException("Connection refused") }
            try {
                interceptor.intercept(chain)
                fail("Expected ConnectException")
            } catch (_: ConnectException) {
                // expected
            }
        }
        assertTrue("Online vector tile server failures must trip TileServerHealth", provider.health.isDown.value)
    }

    @Test
    fun isStyleAssetPathMatchesGlyphsAndSpritesOnly() {
        assertTrue(EngineTileGuard.TileGuardInterceptor.isStyleAssetPath("/radarmap/glyphs/Noto/0-255.pbf"))
        assertTrue(EngineTileGuard.TileGuardInterceptor.isStyleAssetPath("/radarmap/sprite/sprite@2x.png?v=1"))
        assertFalse(EngineTileGuard.TileGuardInterceptor.isStyleAssetPath("/radarmap/v/7/omt/14/11339/6102.pbf"))
        assertFalse(EngineTileGuard.TileGuardInterceptor.isStyleAssetPath("/radarmap/mvt/14/11339/6102.mvt"))
    }
}
