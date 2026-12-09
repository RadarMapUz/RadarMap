package uz.radarmap.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

class AppConfigTest {
    @Test
    fun `ota public key decodes to exact 32 raw Ed25519 bytes`() {
        val raw = Base64.getDecoder().decode(AppConfig.OTA_PUBLIC_KEY_B64)
        assertEquals(32, raw.size)
    }

    @Test
    fun `uzbekistan bounds accept Tashkent and reject far coordinates`() {
        assertTrue(AppConfig.isInsideUzbekistan(41.3111, 69.2797))
        assertFalse(AppConfig.isInsideUzbekistan(55.7558, 37.6173))
    }
}
