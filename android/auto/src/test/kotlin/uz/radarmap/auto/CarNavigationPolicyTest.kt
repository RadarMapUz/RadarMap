package uz.radarmap.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.radarmap.domain.GeoPoint

class CarNavigationPolicyTest {

    @Test
    fun supportsMapActionStripRequiresCarApiLevel2() {
        assertFalse(supportsMapActionStrip(0))
        assertFalse(supportsMapActionStrip(1))
        assertTrue(supportsMapActionStrip(2))
        assertTrue(supportsMapActionStrip(5))
        assertTrue(supportsMapActionStrip(7))
    }

    @Test
    fun isSoundEffectivelyMutedCoversAllCombinations() {
        for (soundEnabled in listOf(false, true)) {
            for (isMutedThisTrip in listOf(false, true)) {
                for (muteUntilTripEnd in listOf(false, true)) {
                    val expectedMuted = !soundEnabled || isMutedThisTrip || muteUntilTripEnd
                    assertEquals(
                        "soundEnabled=$soundEnabled, isMutedThisTrip=$isMutedThisTrip, muteUntilTripEnd=$muteUntilTripEnd",
                        expectedMuted,
                        isSoundEffectivelyMuted(
                            soundEnabled = soundEnabled,
                            isMutedThisTrip = isMutedThisTrip,
                            muteUntilTripEnd = muteUntilTripEnd,
                        ),
                    )
                }
            }
        }
        assertFalse(isSoundEffectivelyMuted(soundEnabled = true, isMutedThisTrip = false, muteUntilTripEnd = false))
        assertTrue(isSoundEffectivelyMuted(soundEnabled = false, isMutedThisTrip = false, muteUntilTripEnd = false))
        assertTrue(isSoundEffectivelyMuted(soundEnabled = true, isMutedThisTrip = true, muteUntilTripEnd = false))
        assertTrue(isSoundEffectivelyMuted(soundEnabled = true, isMutedThisTrip = false, muteUntilTripEnd = true))
    }

    @Test
    fun parseGeoNavigationUriHandlesDirectCoordinates() {
        val parsed = parseGeoNavigationUri("geo:41.3111,69.2797")
        assertNotNull(parsed)
        assertEquals(GeoPoint(41.3111, 69.2797), parsed?.point)
        assertNull(parsed?.label)
        assertNull(parsed?.searchQuery)

        val withQuery = parseGeoNavigationUri("geo:41.3111,69.2797;u=35?z=16&q=Chorsu%20Bazaar")
        assertNotNull(withQuery)
        assertEquals(GeoPoint(41.3111, 69.2797), withQuery?.point)
        assertEquals("Chorsu Bazaar", withQuery?.label)
        assertNull(withQuery?.searchQuery)

        val upperCaseScheme = parseGeoNavigationUri("GEO:41.3111,69.2797,450")
        assertEquals(GeoPoint(41.3111, 69.2797), upperCaseScheme?.point)
    }

    @Test
    fun parseGeoNavigationUriHandlesZeroCoordsWithLabeledQueryCoordinates() {
        val parsed = parseGeoNavigationUri("geo:0,0?q=41.55,60.63(Urgench)")
        assertNotNull(parsed)
        assertEquals(GeoPoint(41.55, 60.63), parsed?.point)
        assertEquals("Urgench", parsed?.label)
        assertNull(parsed?.searchQuery)

        val plusEncoded = parseGeoNavigationUri("geo:0,0?q=41.55,60.63(Urgench+Center)")
        assertEquals(GeoPoint(41.55, 60.63), plusEncoded?.point)
        assertEquals("Urgench Center", plusEncoded?.label)

        val bareCoordsInQuery = parseGeoNavigationUri("geo:0,0?q=41.55,60.63")
        assertEquals(GeoPoint(41.55, 60.63), bareCoordsInQuery?.point)
        assertNull(bareCoordsInQuery?.label)

        val bothCoordsAndLabeledQuery = parseGeoNavigationUri("geo:41.3111,69.2797?q=41.3111,69.2797(Tashkent)")
        assertEquals(GeoPoint(41.3111, 69.2797), bothCoordsAndLabeledQuery?.point)
        assertEquals("Tashkent", bothCoordsAndLabeledQuery?.label)
    }

    @Test
    fun parseGeoNavigationUriHandlesFreeTextSearchQuery() {
        val parsed = parseGeoNavigationUri("geo:0,0?q=Amir+Temur+15")
        assertNotNull(parsed)
        assertNull(parsed?.point)
        assertNull(parsed?.label)
        assertEquals("Amir Temur 15", parsed?.searchQuery)
    }

    @Test
    fun parseGeoNavigationUriRejectsMalformedUris() {
        assertNull(parseGeoNavigationUri(null))
        assertNull(parseGeoNavigationUri(""))
        assertNull(parseGeoNavigationUri("   "))
        assertNull(parseGeoNavigationUri("https://example.com"))
        assertNull(parseGeoNavigationUri("geo:"))
        assertNull(parseGeoNavigationUri("geo:0,0"))
        assertNull(parseGeoNavigationUri("geo:0,0?q="))
        assertNull(parseGeoNavigationUri("geo:0,0?q=   "))
        assertNull(parseGeoNavigationUri("geo:abc,def"))
        assertNull(parseGeoNavigationUri("geo:41.3111"))
        assertNull(parseGeoNavigationUri("geo:41.3111,69.2797,not_an_alt"))
        assertNull(parseGeoNavigationUri("geo:999,999"))
        assertNull(parseGeoNavigationUri("geo:0,0?q=999,999(OutOfBounds)"))
        assertNull(parseGeoNavigationUri("geo:0,0?q=0,0(NullIsland)"))
        assertNull(parseGeoNavigationUri("geo:0,0?q=%ZZ"))
    }
}
