package uz.radarmap.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.radarmap.domain.Camera
import java.io.File
import java.util.Locale

class MapVisualUpgradesTest {

    private fun stationaryCamera(id: Int = 1, dir: Int? = 180): Camera = Camera(
        id = id,
        lat = 41.3111,
        lon = 69.2797,
        type = "Стационар камера",
        dir = dir,
    )

    private fun suddenTripod(id: Int = 2, dir: Int? = 180): Camera = Camera(
        id = id,
        lat = 41.3120,
        lon = 69.2810,
        type = "Тренога",
        dir = dir,
        mobileConfirmed = true,
    )

    @Test
    fun layerVisibilityPlanIdleKeepsClutterVisibleAndFullOpacityBuildings() {
        val plan = EngineDriveAsphalt.computeLayerVisibilityPlan(
            active = false,
            drive3d = false,
            thermalReduced = false,
            showBuildings3d = true,
        )
        assertTrue(plan.hiddenLayerIds.isEmpty())
        assertTrue(plan.showBuilding3d)
        assertFalse(plan.showBuildingFlat)
        assertEquals(1.0f, plan.building3dOpacity, 1e-4f)
    }

    @Test
    fun layerVisibilityPlanActive2dHidesClutterAndTranslucentBuildings() {
        val plan = EngineDriveAsphalt.computeLayerVisibilityPlan(
            active = true,
            drive3d = false,
            thermalReduced = false,
            showBuildings3d = true,
        )
        assertTrue("housenumber" in plan.hiddenLayerIds)
        assertTrue("poi-level-1" in plan.hiddenLayerIds)
        assertTrue("poi-level-2" in plan.hiddenLayerIds)
        assertTrue("poi-level-3" in plan.hiddenLayerIds)
        assertTrue("waterway-name" in plan.hiddenLayerIds)
        assertTrue("building-ground-shadow" in plan.hiddenLayerIds)
        assertTrue("radar-asphalt-grain" in plan.hiddenLayerIds)
        assertTrue("radar-tree-3d" in plan.hiddenLayerIds)
        // Дороги, светофоры, АЗС и сами 3D-здания остаются видимыми
        assertFalse("building-3d" in plan.hiddenLayerIds)
        assertFalse("radar-poi-fuel" in plan.hiddenLayerIds)
        assertFalse("radar-signal-icon" in plan.hiddenLayerIds)
        assertFalse("highway-primary" in plan.hiddenLayerIds)

        assertTrue(plan.showBuilding3d)
        assertFalse(plan.showBuildingFlat)
        assertEquals(0.72f, plan.building3dOpacity, 1e-4f)
    }

    @Test
    fun layerVisibilityPlanActive3dAlsoHides3dDecorAndKeeps072Opacity() {
        val plan = EngineDriveAsphalt.computeLayerVisibilityPlan(
            active = true,
            drive3d = true,
            thermalReduced = false,
            showBuildings3d = true,
        )
        assertTrue("housenumber" in plan.hiddenLayerIds)
        assertTrue("poi-level-1" in plan.hiddenLayerIds)
        assertTrue("waterway-name" in plan.hiddenLayerIds)
        assertTrue("radar-roads-gutter" in plan.hiddenLayerIds)
        assertTrue("radar-oneway" in plan.hiddenLayerIds)
        assertTrue(plan.showBuilding3d)
        assertFalse(plan.showBuildingFlat)
        assertEquals(0.72f, plan.building3dOpacity, 1e-4f)
    }

    @Test
    fun layerVisibilityPlanThermalReducedHides3dAndEnablesFlatBuildings() {
        val idleHot = EngineDriveAsphalt.computeLayerVisibilityPlan(
            active = false,
            drive3d = false,
            thermalReduced = true,
            showBuildings3d = true,
        )
        assertTrue("building-3d" in idleHot.hiddenLayerIds)
        assertTrue("building-ground-shadow" in idleHot.hiddenLayerIds)
        assertTrue("radar-tree-3d" in idleHot.hiddenLayerIds)
        assertTrue("radar-barrier-3d" in idleHot.hiddenLayerIds)
        assertTrue("radar-tree-shadow" in idleHot.hiddenLayerIds)
        assertFalse(idleHot.showBuilding3d)
        assertTrue(idleHot.showBuildingFlat)
        assertEquals(1.0f, idleHot.building3dOpacity, 1e-4f)

        val tripHot = EngineDriveAsphalt.computeLayerVisibilityPlan(
            active = true,
            drive3d = true,
            thermalReduced = true,
            showBuildings3d = true,
        )
        assertTrue("building-3d" in tripHot.hiddenLayerIds)
        assertTrue("housenumber" in tripHot.hiddenLayerIds)
        assertFalse(tripHot.showBuilding3d)
        assertTrue(tripHot.showBuildingFlat)
        assertEquals(0.72f, tripHot.building3dOpacity, 1e-4f)
    }

    @Test
    fun thermalReducedDoesNotTriggerStyleReloadKeyChange() {
        val normal = MapStyleConfig(isDark = true, driveMode = true, thermalReduced = false)
        val hot = normal.copy(thermalReduced = true)
        assertEquals(normal.styleReloadKey(), hot.styleReloadKey())
    }

    @Test
    fun quantizeDrivingCourseHandlesThresholdsAndWraparound() {
        // Вне поездки или на скорости < 15 км/ч -> null
        assertNull(EngineRouteLayers.quantizeDrivingCourse(courseDeg = 90.0, speedKmh = 60.0, isTripActive = false))
        assertNull(EngineRouteLayers.quantizeDrivingCourse(courseDeg = 90.0, speedKmh = 14.9, isTripActive = true))
        assertNull(EngineRouteLayers.quantizeDrivingCourse(courseDeg = -1.0, speedKmh = 60.0, isTripActive = true))
        assertNull(EngineRouteLayers.quantizeDrivingCourse(courseDeg = Double.NaN, speedKmh = 60.0, isTripActive = true))

        // Граница скорости 15 км/ч и квантование по 15° с переносом через 360° -> 0°
        assertEquals(0.0, EngineRouteLayers.quantizeDrivingCourse(courseDeg = 358.0, speedKmh = 15.0, isTripActive = true)!!, 1e-6)
        assertEquals(15.0, EngineRouteLayers.quantizeDrivingCourse(courseDeg = 22.0, speedKmh = 50.0, isTripActive = true)!!, 1e-6)
        assertEquals(30.0, EngineRouteLayers.quantizeDrivingCourse(courseDeg = 23.0, speedKmh = 50.0, isTripActive = true)!!, 1e-6)
        assertEquals(345.0, EngineRouteLayers.quantizeDrivingCourse(courseDeg = 345.0, speedKmh = 80.0, isTripActive = true)!!, 1e-6)
    }

    @Test
    fun isCameraOppositeCourseDimsOnlyOppositeCalmDirectionalCameras() {
        val opposite = stationaryCamera(id = 1, dir = 180)
        val sameDir = stationaryCamera(id = 2, dir = 10)
        val omnidirectional = stationaryCamera(id = 3, dir = null)
        val tripod = suddenTripod(id = 4, dir = 180)

        // Встречная стационарная камера (180° vs 0°) -> true
        assertTrue(EngineRouteLayers.isCameraOppositeCourse(opposite, drivingCourseDeg = 0.0, isAlert = false, onPath = false))
        // Попутная (10° vs 0°) -> false
        assertFalse(EngineRouteLayers.isCameraOppositeCourse(sameDir, drivingCourseDeg = 0.0, isAlert = false, onPath = false))
        // Граница 110° ровно -> false, 111° -> true
        assertFalse(EngineRouteLayers.isCameraOppositeCourse(stationaryCamera(dir = 110), drivingCourseDeg = 0.0, isAlert = false, onPath = false))
        assertTrue(EngineRouteLayers.isCameraOppositeCourse(stationaryCamera(dir = 111), drivingCourseDeg = 0.0, isAlert = false, onPath = false))

        // Тревожная, на пути, внезапная тренога, всенаправленная (dir == null), или без курса -> ВСЕГДА false
        assertFalse(EngineRouteLayers.isCameraOppositeCourse(opposite, drivingCourseDeg = 0.0, isAlert = true, onPath = false))
        assertFalse(EngineRouteLayers.isCameraOppositeCourse(opposite, drivingCourseDeg = 0.0, isAlert = false, onPath = true))
        assertFalse(EngineRouteLayers.isCameraOppositeCourse(tripod, drivingCourseDeg = 0.0, isAlert = false, onPath = false))
        assertFalse(EngineRouteLayers.isCameraOppositeCourse(omnidirectional, drivingCourseDeg = 0.0, isAlert = false, onPath = false))
        assertFalse(EngineRouteLayers.isCameraOppositeCourse(opposite, drivingCourseDeg = null, isAlert = false, onPath = false))
    }

    @Test
    fun cameraFeaturesIncludeDimmedPropertyAndClusterConstantsMatch() {
        val opp = stationaryCamera(id = 10, dir = 180)
        val same = stationaryCamera(id = 11, dir = 5)
        val fc = EngineRouteLayers.buildCameraFeatures(
            cameras = listOf(opp, same),
            drivingCourseDeg = 0.0,
        )
        val byId = fc.features().orEmpty().associateBy { it.getNumberProperty("id").toInt() }
        assertTrue(byId.getValue(10).getBooleanProperty("dimmed"))
        assertFalse(byId.getValue(11).getBooleanProperty("dimmed"))

        assertEquals(13.5f, MapIds.CAMERA_CLUSTER_SEAM_ZOOM, 1e-4f)
        assertEquals("radarmap-cameras-cluster", MapIds.SRC_CAMERAS_CLUSTER)
        assertEquals("radarmap-camera-clusters", MapIds.LAYER_CAMERA_CLUSTERS)
        assertEquals("radarmap-camera-cluster-count", MapIds.LAYER_CAMERA_CLUSTER_COUNT)
        assertEquals("radarmap-camera-unclustered-dots", MapIds.LAYER_CAMERA_UNCLUSTERED_DOTS)
        assertEquals("radarmap-camera-limit-label", MapIds.LAYER_CAMERA_LIMIT_LABEL)
    }

    @Test
    fun cameraFeatureSnapshotRebuildsOnCourseChangeAndClearsDimmedOnAlert() {
        val opp = stationaryCamera(id = 20, dir = 180)
        val cameras = listOf(opp)

        // Курс 0°: встречная камера 180° приглушена
        val snap1 = EngineRouteLayers.buildCameraFeatureSnapshot(
            previous = null,
            cameras = cameras,
            alertCameraId = null,
            drivingCourseDeg = 0.0,
        )
        assertTrue(snap1.features.single().getBooleanProperty("dimmed"))

        // Инкрементальное обновление: та же камера стала тревожной -> dimmed мгновенно сбрасывается
        val snap2 = EngineRouteLayers.buildCameraFeatureSnapshot(
            previous = snap1,
            cameras = cameras,
            alertCameraId = 20,
            drivingCourseDeg = 0.0,
        )
        assertFalse(snap2.features.single().getBooleanProperty("dimmed"))
        assertTrue(snap2.features.single().getBooleanProperty("alert"))

        // Смена курса на 180° (попутно камере) -> пересборка снимка, dimmed == false
        val snap3 = EngineRouteLayers.buildCameraFeatureSnapshot(
            previous = snap1,
            cameras = cameras,
            alertCameraId = null,
            drivingCourseDeg = 180.0,
        )
        assertFalse(snap3.features.single().getBooleanProperty("dimmed"))
    }

    @Test
    fun nightHazeBaseHexMatchesDarkStyleBackground() {
        assertEquals(0xFF16181CL, NIGHT_HAZE_BASE_HEX)
        val expectedCss = String.format(Locale.US, "#%06x", NIGHT_HAZE_BASE_HEX and 0xFFFFFFL)
        assertEquals("#16181c", expectedCss)

        val darkStyleFile = File("src/main/assets/MapStyle/map_style_dark.json")
        assertTrue("map_style_dark.json must exist at ${darkStyleFile.absolutePath}", darkStyleFile.isFile)
        val raw = darkStyleFile.readText(Charsets.UTF_8)
        val match = Regex(""""id"\s*:\s*"background"[^}]*"background-color"\s*:\s*"(#[0-9a-fA-F]{6})"""").find(raw)
        val bgHex = match?.groupValues?.get(1)?.lowercase(Locale.US)
        assertEquals(expectedCss, bgHex)
    }
}
