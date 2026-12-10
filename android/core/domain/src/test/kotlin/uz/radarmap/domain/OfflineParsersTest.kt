package uz.radarmap.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OfflineParsersTest {
    @Test
    fun `RoadTiles v2 decodes delta coordinates, flags, lanes, and builds TileRoadNetwork`() {
        // flags: 1 (oneway) | 2 (bridge) | (3 << 4 = 48 lanes) = 51
        val payload = """
            {"version":2,"roads":[
              [3, 51, [4131110, 6927970, 100, 0, 100, 50], "Amir Temur"],
              [6, 8,  [4131110, 6927970, 50, 50]]
            ]}
        """.trimIndent().toByteArray()

        val lines = RoadTiles.decodeTile(payload)
        assertNotNull(lines)
        assertEquals(2, lines!!.size)
        val first = lines[0]
        assertEquals(RoadClass.PRIMARY, first.kind)
        assertEquals(1, first.level)
        assertTrue(first.isOneWay)
        assertEquals(3, first.lanes)
        assertEquals("Amir Temur", first.name)
        assertEquals(41.3131, first.points[2].lat, 1e-5)
        assertEquals(69.2802, first.points[2].lon, 1e-5)
        // Ring suppresses isOneWay for display
        assertTrue(lines[1].isRing)
        assertFalse(lines[1].isOneWay)

        val net = TileRoadNetwork.build(listOf(lines))
        assertEquals(2, net.roadsNear(GeoPoint(41.3115, 69.2797), 500.0).size)
    }

    @Test
    fun `LimitIndex parses format 2 and prefers major road over nearby service road`() {
        val json = """
            {"segments":[
              [70, 3, [41.3100, 69.2800, 41.3150, 69.2800]],
              [20, 7, [41.3100, 69.28015, 41.3150, 69.28015]],
              [999, 3, [41.31, 69.28, 41.32, 69.28]]
            ]}
        """.trimIndent().toByteArray()
        val index = LimitIndex.build(json)
        assertNotNull(index)
        assertEquals(2, index!!.segmentCount) // 999 km/h rejected

        // Point slightly closer to service road (lon 69.28010 vs 69.28015 = ~4m, vs primary ~8m):
        // Service penalty (15m) makes primary road (70 km/h) win!
        val matched = index.match(GeoPoint(41.3125, 69.28010), courseDegrees = 0.0)
        assertEquals(70, matched)
    }

    @Test
    fun `SearchIndex folds Cyrillic and Uzbek Latin, matches former names and swapped layout`() {
        val book = AddressBook.create(
            addresses = listOf(
                Address("Alisher Navoiy koʻchasi", "12", GeoPoint(41.320, 69.260)),
                Address("Amir Temur shoh koʻchasi", "100", GeoPoint(41.330, 69.285)),
            ),
            names = mapOf(
                "Amir Temur shoh koʻchasi" to (listOf("Проспект Амира Темура") to listOf("Московский проспект")),
            ),
        )
        val venues = VenueBook.create(
            listOf(
                Venue(Venue.Kind.METRO, "Novza", GeoPoint(41.292, 69.223), oldNames = listOf("Хамза")),
            ),
        )
        val index = SearchIndex(book, venues)

        // Cyrillic -> Uzbek Latin + house number
        val r1 = index.search("навои 12", GeoPoint(41.320, 69.260))
        assertTrue(r1.addresses.isNotEmpty())
        assertEquals("12", r1.addresses.first().house)

        // Former name "метро хамза" -> Novza with formerNames caption!
        val r2 = index.search("метро хамза", GeoPoint(41.300, 69.240))
        assertEquals("Novza", r2.venues.firstOrNull()?.name)
        assertEquals("Хамза", r2.formerNames[r2.venues.first().id])

        // Wrong keyboard layout "yfdjb" -> "навои"
        val r3 = index.search("yfdjb", GeoPoint(41.320, 69.260))
        assertEquals("навои", r3.layoutQuery)
        assertTrue(r3.addresses.isNotEmpty())
    }

    @Test
    fun `OfflineRouteGraph builds graph and finds shortest route`() {
        val lines = listOf(
            RoadLine(
                points = listOf(GeoPoint(41.300, 69.200), GeoPoint(41.300, 69.250), GeoPoint(41.300, 69.300)),
                kind = RoadClass.TRUNK,
            ),
        )
        val graph = OfflineRouteGraph.build(lines)
        assertEquals(3, graph.nodeCount)
        val path = graph.route(GeoPoint(41.300, 69.200), GeoPoint(41.300, 69.300))
        assertNotNull(path)
        assertTrue(path!!.distance > 7_000.0)
        assertTrue(path.travelTime > 300.0)
    }

    @Test
    fun `CameraOverrideEngine enforces 5 percent sanity cap and 500m max move`() {
        val base = (1..100).map { i ->
            Camera(id = i, region = "Ташкент", city = "Ташкент", location = "ул. $i", lat = 41.30 + i * 0.001, lon = 69.25, type = "Стационар камера")
        }
        val sane = CameraOverrides(version = 1, items = listOf(CameraOverride(1, CameraOverride.Operation.HIDE)))
        assertTrue(CameraOverrideEngine.isSane(sane, base.size))

        val insane = CameraOverrides(version = 2, items = (1..6).map { CameraOverride(it, CameraOverride.Operation.HIDE) })
        assertFalse(CameraOverrideEngine.isSane(insane, base.size))

        val farMove = CameraOverrides(version = 1, items = listOf(CameraOverride(1, CameraOverride.Operation.MOVE, lat = 41.35, lon = 69.25)))
        val res = CameraOverrideEngine.apply(farMove, base)
        assertEquals(1, res.rejected)
        assertEquals(0, res.moved)
    }

    @Test
    fun `TileRelease parses v-path and computes z10 bucket names matching server`() {
        val ref = TileRelease.parsePath("/radarmap/v/2612040452/mvt/15/22686/12247.mvt")
        assertNotNull(ref)
        assertEquals(2612040452L, ref!!.version)
        assertEquals("mvt", ref.set)
        assertEquals("15/22686/12247", ref.key)
        assertEquals("708_382", TileRelease.bucketName(15, 22686, 12247, bucketZoom = 10))
        assertEquals(TileRelease.LOW_BUCKET, TileRelease.bucketName(9, 100, 200, bucketZoom = 10))

        val decodedRelease = kotlinx.serialization.json.Json.decodeFromString(
            TileRelease.serializer(),
            """{"version":2612040452,"bucketZoom":10,"sets":{"omt":{"path":"omt","ext":"pbf","buckets":{"709_382":"abcd"}}}}""",
        )
        assertEquals(2612040452L, decodedRelease.version)
        assertNotNull(decodedRelease.tileAtPath("/radarmap/v/2612040452/omt/12/2836/1531.pbf"))

        val decodedRegions = kotlinx.serialization.json.Json.decodeFromString(
            RegionCatalog.serializer(),
            """{"version":2610071033,"cellZoom":12,"regions":[]}""",
        )
        assertEquals(2610071033L, decodedRegions.version)
    }
}
