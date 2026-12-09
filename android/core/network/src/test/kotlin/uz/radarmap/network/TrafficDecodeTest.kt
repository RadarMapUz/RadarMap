package uz.radarmap.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TrafficDecodeTest {

    @Test
    fun decodeV2ChainsDelta() {
        val json = """
            {"v":2,"generated":1730000000,"chains":[[4131000,6927000,100,200,3,12.5,50.0,50,-100,2,25.0,50.0]]}
        """.trimIndent().toByteArray()
        val snap = TrafficService.decodeTraffic(json)
        assertNotNull(snap)
        assertEquals(1730000000L, snap!!.generatedEpochSec)
        assertEquals(2, snap.edges.size)
        assertEquals(41.31, snap.edges[0].lat1, 1e-6)
        assertEquals(69.27, snap.edges[0].lon1, 1e-6)
        assertEquals(41.311, snap.edges[0].lat2, 1e-6)
        assertEquals(69.272, snap.edges[0].lon2, 1e-6)
        assertEquals(3, snap.edges[0].level)
        assertEquals(41.3115, snap.edges[1].lat2, 1e-6)
        assertEquals(69.271, snap.edges[1].lon2, 1e-6)
        assertEquals(2, snap.edges[1].level)
    }

    @Test
    fun decodeV1LegacyEdges() {
        val json = """
            {"v":1,"generated":1730000100,"edges":[[41.30,69.25,41.31,69.26,2,20.0,60.0]]}
        """.trimIndent().toByteArray()
        val snap = TrafficService.decodeTraffic(json)
        assertNotNull(snap)
        assertEquals(1, snap!!.edges.size)
        assertEquals(20.0, snap.edges[0].speedKmh, 1e-6)
        assertEquals(60.0, snap.edges[0].modelKmh, 1e-6)
    }

    @Test
    fun malformedJsonReturnsNull() {
        assertNull(TrafficService.decodeTraffic("not json".toByteArray()))
    }
}
