package uz.radarmap.crypto

import com.google.crypto.tink.subtle.Ed25519Sign
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

class OtaSignatureTest {
    @Test
    fun `valid Ed25519 signature passes and tampered payload fails closed`() {
        val keyPair = Ed25519Sign.KeyPair.newKeyPair()
        val payload = """{"version":15,"count":3745}""".toByteArray(Charsets.UTF_8)
        val sig = Ed25519Sign(keyPair.privateKey).sign(payload)
        val sigB64 = Base64.getEncoder().encodeToString(sig)

        assertTrue(OtaSignature.isValid(payload, sigB64, keyPair.publicKey))

        // Tampered payload
        val tampered = """{"version":16,"count":3745}""".toByteArray(Charsets.UTF_8)
        assertFalse(OtaSignature.isValid(tampered, sigB64, keyPair.publicKey))

        // Wrong public key (production key vs ephemeral key)
        assertFalse(OtaSignature.isValid(payload, sigB64))

        // Malformed base64 / wrong length
        assertFalse(OtaSignature.isValid(payload, "not-base64!!!", keyPair.publicKey))
        assertFalse(OtaSignature.isValid(payload, Base64.getEncoder().encodeToString(ByteArray(10)), keyPair.publicKey))
    }

    @Test
    fun `sha256Hex matches known NIST vector`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            OtaSignature.sha256Hex("abc".toByteArray(Charsets.UTF_8)),
        )
    }
}
