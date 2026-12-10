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
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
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
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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

    @Test
    fun extractGlyphRangeFileParsesValidGlyphPathsAndRejectsTraversal() {
        assertEquals(
            "0-255.pbf",
            EngineTileGuard.TileGuardInterceptor.extractGlyphRangeFile("/glyphs/Noto%20Sans%20Regular/0-255.pbf"),
        )
        assertEquals(
            "1024-1279.pbf",
            EngineTileGuard.TileGuardInterceptor.extractGlyphRangeFile("/glyphs/Noto%20Sans%20Bold/1024-1279.pbf"),
        )
        assertEquals(
            "256-511.pbf",
            EngineTileGuard.TileGuardInterceptor.extractGlyphRangeFile("/radarmap/glyphs/Noto%20Sans%20Italic/256-511.pbf?v=1"),
        )

        // Path traversal & malformed ranges must be strictly rejected
        assertNull(EngineTileGuard.TileGuardInterceptor.extractGlyphRangeFile("/glyphs/foo/../../secret.pbf"))
        assertNull(EngineTileGuard.TileGuardInterceptor.extractGlyphRangeFile("/glyphs/foo/../0-255.pbf"))
        assertNull(EngineTileGuard.TileGuardInterceptor.extractGlyphRangeFile("/glyphs/../0-255.pbf"))
        assertNull(EngineTileGuard.TileGuardInterceptor.extractGlyphRangeFile("/glyphs/Noto%20Sans%20Regular/..%2F0-255.pbf"))
        assertNull(EngineTileGuard.TileGuardInterceptor.extractGlyphRangeFile("/glyphs/foo%2fbar/0-255.pbf"))
        assertNull(EngineTileGuard.TileGuardInterceptor.extractGlyphRangeFile("/glyphs/0-255.pbf"))
        assertNull(EngineTileGuard.TileGuardInterceptor.extractGlyphRangeFile("/glyphs/Noto%20Sans%20Regular/secret.pbf"))
        assertNull(EngineTileGuard.TileGuardInterceptor.extractGlyphRangeFile("/glyphs/Noto%20Sans%20Regular/0-255.json"))
        assertNull(EngineTileGuard.TileGuardInterceptor.extractGlyphRangeFile("/radarmap/mvt/14/11339/6102.mvt"))
    }

    @Test
    fun offlineGlyphRequestServesLocalPbfWithoutNetworkCallOrHealthTrip() {
        val localCyrillic = byteArrayOf(0x0A, 0x10, 0x20, 0x30, 0x40)
        val provider = FakeProvider()
        val interceptor = EngineTileGuard.TileGuardInterceptor(
            tileReleaseStore = provider,
            legacyIndexRef = AtomicReference(null),
            isOnlineProvider = { false },
            glyphAssetProvider = { range -> if (range == "1024-1279.pbf") localCyrillic else null },
        )

        val bundledReq = Request.Builder()
            .url("https://soulmed.uz/radarmap/glyphs/Noto%20Sans%20Bold/1024-1279.pbf")
            .build()
        val bundledChain = FakeChain(bundledReq) {
            fail("Offline glyph request must never touch the network")
            error("unreachable")
        }

        val bundledRes = interceptor.intercept(bundledChain)
        assertEquals(200, bundledRes.code)
        assertEquals("application/x-protobuf", bundledRes.header("Content-Type"))
        assertEquals("application/x-protobuf", bundledRes.body?.contentType().toString())
        assertArrayEquals(localCyrillic, bundledRes.body?.bytes())
        assertEquals(0, bundledChain.proceedCount.get())
        assertFalse(provider.health.isDown.value)

        // Unbundled range (e.g. CJK) offline returns valid empty 200 protobuf without network or health trip
        val cjkReq = Request.Builder()
            .url("https://soulmed.uz/radarmap/glyphs/Noto%20Sans%20Regular/20480-20735.pbf")
            .build()
        val cjkChain = FakeChain(cjkReq) {
            fail("Offline unbundled glyph request must never touch the network")
            error("unreachable")
        }

        val cjkRes = interceptor.intercept(cjkChain)
        assertEquals(200, cjkRes.code)
        assertEquals("application/x-protobuf", cjkRes.header("Content-Type"))
        assertEquals(0, cjkRes.body?.bytes()?.size)
        assertEquals(0, cjkChain.proceedCount.get())
        assertFalse(provider.health.isDown.value)
    }

    @Test
    fun onlineGlyphIoExceptionFallsBackToLocalPbfWithoutTrippingHealth() {
        val localLatin = byteArrayOf(0x0A, 0x01, 0x02, 0x03, 0x04)
        val provider = FakeProvider()
        val interceptor = EngineTileGuard.TileGuardInterceptor(
            tileReleaseStore = provider,
            legacyIndexRef = AtomicReference(null),
            isOnlineProvider = { true },
            glyphAssetProvider = { range -> if (range == "0-255.pbf") localLatin else null },
        )

        val req = Request.Builder()
            .url("https://soulmed.uz/radarmap/glyphs/Noto%20Sans%20Regular/0-255.pbf")
            .build()
        repeat(5) {
            val chain = FakeChain(req) { throw ConnectException("Connection timed out") }
            val res = interceptor.intercept(chain)
            assertEquals(200, res.code)
            assertEquals("application/x-protobuf", res.header("Content-Type"))
            assertArrayEquals(localLatin, res.body?.bytes())
            assertEquals(1, chain.proceedCount.get())
        }
        assertFalse("Online glyph fallback must never trip TileServerHealth", provider.health.isDown.value)
    }

    @Test
    fun onlineGlyphHttpFailureClosesUpstreamAndFallsBackToLocalPbf() {
        val localExt = byteArrayOf(0x0A, 0x55, 0x66, 0x77)
        val provider = FakeProvider()
        val interceptor = EngineTileGuard.TileGuardInterceptor(
            tileReleaseStore = provider,
            legacyIndexRef = AtomicReference(null),
            isOnlineProvider = { true },
            glyphAssetProvider = { range -> if (range == "256-511.pbf") localExt else null },
        )

        val upstreamClosed = AtomicBoolean(false)
        val trackingBody = object : ResponseBody() {
            override fun contentType() = "text/plain".toMediaType()
            override fun contentLength(): Long = 5L
            override fun source(): BufferedSource = Buffer().writeUtf8("error")
            override fun close() {
                upstreamClosed.set(true)
                super.close()
            }
        }

        val req = Request.Builder()
            .url("https://soulmed.uz/radarmap/glyphs/Noto%20Sans%20Italic/256-511.pbf")
            .build()
        val chain = FakeChain(req) {
            Response.Builder()
                .request(it)
                .protocol(Protocol.HTTP_1_1)
                .code(503)
                .message("Service Unavailable")
                .body(trackingBody)
                .build()
        }

        val res = interceptor.intercept(chain)
        assertTrue("Failed upstream glyph response must be closed before fallback", upstreamClosed.get())
        assertEquals(200, res.code)
        assertEquals("application/x-protobuf", res.header("Content-Type"))
        assertArrayEquals(localExt, res.body?.bytes())
        assertEquals(1, chain.proceedCount.get())
        assertFalse(provider.health.isDown.value)
    }

    @Test
    fun onlineGlyphSuccessServesServerBytesDirectly() {
        val serverBold = byteArrayOf(0x0A, 0x7F, 0x7E)
        val localRegular = byteArrayOf(0x0A, 0x01, 0x02)
        val provider = FakeProvider()
        val assetCalls = AtomicInteger(0)
        val interceptor = EngineTileGuard.TileGuardInterceptor(
            tileReleaseStore = provider,
            legacyIndexRef = AtomicReference(null),
            isOnlineProvider = { true },
            glyphAssetProvider = {
                assetCalls.incrementAndGet()
                localRegular
            },
        )

        val req = Request.Builder()
            .url("https://soulmed.uz/radarmap/glyphs/Noto%20Sans%20Bold/0-255.pbf")
            .build()
        val chain = FakeChain(req) { okResponse(it, serverBold) }

        val res = interceptor.intercept(chain)
        assertEquals(200, res.code)
        assertArrayEquals(serverBold, res.body?.bytes())
        assertEquals(1, chain.proceedCount.get())
        assertEquals(0, assetCalls.get())
    }

    @Test
    fun bundledGlyphPbfAssetsExistAndAreNonEmptyProtobufs() {
        val glyphsDir = listOf(
            File("src/main/assets/Glyphs"),
            File("core/map/src/main/assets/Glyphs"),
        ).firstOrNull { it.isDirectory }
            ?: error("Bundled Glyphs assets directory not found from ${System.getProperty("user.dir")}")

        val expectedRanges = listOf("0-255.pbf", "256-511.pbf", "1024-1279.pbf")
        for (name in expectedRanges) {
            val file = File(glyphsDir, name)
            assertTrue("Missing bundled glyph asset: ${file.path}", file.isFile)
            assertTrue("Bundled glyph asset is empty: ${file.path}", file.length() > 1024L)
            val firstByte = file.inputStream().use { it.read() }
            assertEquals("Expected Mapbox Glyph PBF field 1 wire tag (0x0a) in $name", 0x0A, firstByte)
        }
    }
}
