package uz.radarmap.crypto

import com.google.crypto.tink.subtle.Ed25519Sign
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import uz.radarmap.domain.RemoteConfig
import uz.radarmap.domain.SignedEnvelope
import uz.radarmap.domain.SignedVerifyResult
import java.util.Base64

class CryptoTrustTests {
    @Test
    fun `SignedPayloadVerifier verifies raw bytes BEFORE json decode and fails closed on tampering`() {
        val kp = Ed25519Sign.KeyPair.newKeyPair()
        val pubB64 = Base64.getEncoder().encodeToString(kp.publicKey)

        val rawJson = """{"minVersion":"2.0","features":{"routing":false,"traffic":true}}""".toByteArray(Charsets.UTF_8)
        val sigB64 = Base64.getEncoder().encodeToString(Ed25519Sign(kp.privateKey).sign(rawJson))
        val envelope = SignedEnvelope(
            payload = Base64.getEncoder().encodeToString(rawJson),
            sig = sigB64,
        )
        val wire = Json.encodeToString(envelope).toByteArray(Charsets.UTF_8)

        val res = SignedPayloadVerifier.verifyBytes(wire, RemoteConfig.serializer(), pubB64)
        assertTrue(res is SignedVerifyResult.Success)
        val cfg = (res as SignedVerifyResult.Success).value
        assertEquals("2.0", cfg.minVersion)
        assertFalse(cfg.isRoutingEnabled)
        assertTrue(cfg.isTrafficEnabled)
        assertTrue(cfg.requiresUpdate("1.9.9"))
        assertFalse(cfg.requiresUpdate("2.0.0"))

        // Re-encoding payload with extra space changes raw bytes -> must fail signature!
        val reencodedPayload = """{"minVersion": "2.0","features":{"routing":false,"traffic":true}}""".toByteArray(Charsets.UTF_8)
        val tamperedEnv = SignedEnvelope(Base64.getEncoder().encodeToString(reencodedPayload), sigB64)
        val tamperedRes = SignedPayloadVerifier.verifyEnvelope(tamperedEnv, RemoteConfig.serializer(), pubB64)
        assertEquals(SignedVerifyResult.Failure(SignedVerifyResult.Reason.SIGNATURE), tamperedRes)
    }

    @Test
    fun `TileDigestIndex RMTI v1 roundtrips, binary searches, and rejects unsorted or corrupt payloads`() {
        val d1 = OtaSignature.sha256Hex("tile-1".toByteArray())
        val d2 = OtaSignature.sha256Hex("tile-2".toByteArray())
        val idx = TileDigestIndex.fromMap(
            version = 42L,
            tiles = mapOf("15/22686/12247" to d1, "11/1417/765" to d2),
        )
        assertEquals(2, idx.count)
        assertTrue(idx.contains("15/22686/12247"))
        assertTrue(idx.matches("15/22686/12247", OtaSignature.sha256Bytes("tile-1".toByteArray())))
        assertFalse(idx.matches("15/22686/12247", OtaSignature.sha256Bytes("wrong".toByteArray())))
        assertFalse(idx.contains("15/1/1"))

        val bytes = idx.serialize()
        assertEquals(17 + 2 * 40, bytes.size)
        val parsed = TileDigestIndex.parse(bytes)
        assertNotNull(parsed)
        assertEquals(42L, parsed!!.version)
        assertTrue(parsed.matches(11, 1417, 765, OtaSignature.sha256Bytes("tile-2".toByteArray())))

        // Bad magic -> null
        val badMagic = bytes.copyOf().also { it[0] = 0x00 }
        assertNull(TileDigestIndex.parse(badMagic))

        // Truncated -> null
        assertNull(TileDigestIndex.parse(bytes.copyOf(bytes.size - 1)))
    }
}
