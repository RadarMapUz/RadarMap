package uz.radarmap.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SecretStoreTest {

    @Test
    fun writeKeyAndPublicTokenContract() {
        val key = SecretStore.generateWriteKey()
        // 16 random bytes in base64url without padding = 22 chars
        assertEquals(22, key.length)
        assertFalse(key.contains("="))
        assertFalse(key.contains("+"))
        assertFalse(key.contains("/"))

        // Known SHA-256 of ASCII "abc" = ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad
        // base64url without padding: ungWv48Bz-pBQUDeXa4iI7ADYaOWF3qctBD_YfIAFa0
        val token = SecretStore.derivePublicToken("abc")
        assertEquals(43, token.length)
        assertEquals("ungWv48Bz-pBQUDeXa4iI7ADYaOWF3qctBD_YfIAFa0", token)

        val key2 = SecretStore.generateWriteKey()
        assertNotEquals(key, key2)
    }
}
