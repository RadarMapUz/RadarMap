package uz.radarmap.map

import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.gte
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CameraType
import uz.radarmap.domain.CameraZonePolicy
import uz.radarmap.domain.CngStationDto
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.RouteCut
import uz.radarmap.domain.RouteProjection
import uz.radarmap.domain.TrafficEdge
import uz.radarmap.domain.TrafficSnapshot
import uz.radarmap.domain.TripodHotspot
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/** Альтернативный маршрут на экране выбора. */
data class AlternativeRoute(
    val id: Int,
    val coordinates: List<GeoPoint>,
)

/** Точка POI на живом слое `poi-src`. */
data class MapPoiMarker(
    val id: String,
    val coordinate: GeoPoint,
    val iconName: String = EngineRuntimeIcons.POI_DEFAULT,
    val title: String = "",
)

/**
 * Сборщик GeoJSON `FeatureCollection` и управляющий живыми источниками маршрута,
 * пробок, камер, зон и позиции пользователя (зеркало `EngineRouteLine.swift`,
 * `EngineCameraZone.swift`, `EngineManeuverArrow.swift`).
 *
 * Минимизирует перетайливание MapLibre:
 * - пройденный маршрут (`route-passed-src`) и стрелки (`route-arrows-src`) пишутся один раз на маршрут;
 * - окно у машины (`route-near-src` с `lineMetrics=true`) режется градиентом `line-gradient` каждый тик без перетайливания;
 * - стрелки за спиной скрываются фильтром `gte(get("a"), threshold)`.
 */
class EngineRouteLayers {

    private var activeRouteSignature: RouteSignature? = null
    private var activeRouteLine: RouteCut.Line? = null
    private var activeWindow: RouteCut.Window? = null
    private var activeArrows: List<RouteCut.Arrow> = emptyList()
    private var lastArrowThreshold: Double = Double.NaN
    private var lastPaintedCut: Double = Double.NaN
    private var lastPaintedDark: Boolean? = null
    private var lastManeuverKey: Pair<Double?, Boolean>? = null
    private var lastRouteTrafficEdges: List<TrafficEdge>? = null
    private var cachedZoneKey: RouteZoneCacheKey? = null
    private var cachedMergedSpans: List<CameraZonePolicy.RouteSpan> = emptyList()
    private var lastWrittenZoneSpans: List<CameraZonePolicy.RouteSpan>? = null
    private var lastWrittenZoneCut: Double = Double.NaN

    private data class RouteSignature(
        val size: Int,
        val firstLat: Double,
        val firstLon: Double,
        val lastLat: Double,
        val lastLon: Double,
    )

    private data class RouteZoneCacheKey(
        val routeSignature: RouteSignature,
        val targetCameraId: Int?,
        val zones: List<CameraZonePolicy.RouteZone>,
    )

    /** Иммутабельный снимок собранных фич камер для быстрого инкрементального обновления при смене `alertCameraId`. */
    class CameraFeatureSnapshot internal constructor(
        internal val cameras: List<Camera>,
        internal val pathCameraIds: Set<Int>,
        internal val cameraLimits: Map<Int, Int>,
        internal val isDark: Boolean,
        internal val alertCameraId: Int?,
        internal val familiarCameraIds: Set<Int>,
        internal val ownReportIds: Set<Int>,
        internal val liveLookRevision: Int,
        internal val drivingCourseDeg: Double? = null,
        internal val features: List<Feature>,
        internal val indexById: Map<Int, Int>,
        internal val cameraById: Map<Int, Camera>,
        val collection: FeatureCollection,
    )

    /** Сбрасывает кэш записанных источников после перезагрузки стиля MapLibre. */
    fun styleLoaded() {
        activeRouteSignature = null
        activeWindow = null
        lastArrowThreshold = Double.NaN
        lastPaintedCut = Double.NaN
        lastPaintedDark = null
        lastManeuverKey = null
        lastRouteTrafficEdges = null
        cachedZoneKey = null
        cachedMergedSpans = emptyList()
        lastWrittenZoneSpans = null
        lastWrittenZoneCut = Double.NaN
    }

    /**
     * Обновляет активный маршрут, окно `route-near` с `line-gradient`, стрелки направления,
     * пробки на маршруте и стрелку ближайшего манёвра.
     */
    fun updateActiveRoute(
        style: Style,
        coords: List<GeoPoint>,
        progressMeters: Double,
        maneuverAlongMeters: Double? = null,
        routeTrafficEdges: List<TrafficEdge> = emptyList(),
        isDark: Boolean = false,
        zoom: Double = 16.0,
    ) {
        if (coords.size < 2) {
            clearActiveRoute(style)
            return
        }

        val sig = RouteSignature(
            size = coords.size,
            firstLat = coords.first().lat,
            firstLon = coords.first().lon,
            lastLat = coords.last().lat,
            lastLon = coords.last().lon,
        )

        val line: RouteCut.Line
        if (sig != activeRouteSignature || activeRouteLine == null) {
            activeRouteSignature = sig
            line = RouteCut.Line(coords)
            activeRouteLine = line
            activeWindow = null
            lastArrowThreshold = Double.NaN
            lastPaintedCut = Double.NaN
            lastManeuverKey = null
            activeArrows = RouteCut.arrows(line)

            setSource(style, MapIds.SRC_ROUTE_PASSED, buildPolylineCollection(coords))
            setSource(style, MapIds.SRC_ROUTE_ARROWS, buildRouteArrowFeatures(activeArrows))
            lastRouteTrafficEdges = routeTrafficEdges
            setSource(style, MapIds.SRC_ROUTE_TRAFFIC, buildRouteTrafficCollection(routeTrafficEdges))
        } else {
            line = activeRouteLine!!
            if (routeTrafficEdges != lastRouteTrafficEdges) {
                lastRouteTrafficEdges = routeTrafficEdges
                setSource(style, MapIds.SRC_ROUTE_TRAFFIC, buildRouteTrafficCollection(routeTrafficEdges))
            }
        }

        val cut = progressMeters.coerceIn(0.0, line.length)
        val wantedWindow = RouteCut.window(activeWindow, cut = cut, routeLength = line.length)
        if (wantedWindow != null && wantedWindow != activeWindow) {
            activeWindow = wantedWindow
            val nearSlice = sliceLine(line, wantedWindow.start, wantedWindow.end)
            val remainSlice = sliceLine(line, wantedWindow.end, line.length)
            setSource(style, MapIds.SRC_ROUTE_NEAR, buildPolylineCollection(nearSlice))
            setSource(style, MapIds.SRC_ROUTE_REMAIN, buildPolylineCollection(remainSlice))
            lastPaintedCut = Double.NaN
        }

        // Обновляем line-gradient окна без перетайливания источника
        val window = activeWindow
        if (window != null && (lastPaintedDark != isDark || lastPaintedCut.isNaN() || abs(cut - lastPaintedCut) >= GRADIENT_STEP_METERS)) {
            lastPaintedCut = cut
            lastPaintedDark = isDark
            applyNearGradient(style, window, cut, isDark)
        }

        // Обновляем порог фильтра стрелок позади машины
        if (activeArrows.isNotEmpty()) {
            val minRank = RouteCut.arrowMinRank(zoom)
            val threshold = nextVisibleArrowAlong(activeArrows, cut, minRank)
            if (threshold != lastArrowThreshold) {
                lastArrowThreshold = threshold
                style.getLayerAs<SymbolLayer>(MapIds.LAYER_ROUTE_ARROWS)?.setFilter(gte(get("a"), threshold))
            }
        }

        // Стрелка ближайшего манёвра
        val maneuverVisible = maneuverAlongMeters != null &&
            (maneuverAlongMeters - cut) in -MANEUVER_GONE_METERS..MANEUVER_SHOW_METERS
        val maneuverKey = (if (maneuverVisible) maneuverAlongMeters else null) to maneuverVisible
        if (maneuverKey != lastManeuverKey) {
            lastManeuverKey = maneuverKey
            val maneuverFc = if (maneuverVisible && maneuverAlongMeters != null) {
                buildManeuverArrowFeatures(line, maneuverAlongMeters)
            } else {
                EMPTY_FC
            }
            setSource(style, MapIds.SRC_MANEUVER_ARROW, maneuverFc)
        }
    }

    /**
     * Обновляет красные зоны замера камер на линии маршрута (`SRC_ROUTE_CAMERA_ZONES`, feat/route-zone-1210).
     * Нарезает только отрезки впереди `progressMeters - 20 м` и кэширует объединение по `(routeSignature, targetCameraId, zones)`.
     */
    fun updateRouteCameraZones(
        style: Style,
        coords: List<GeoPoint>,
        progressMeters: Double,
        zones: List<CameraZonePolicy.RouteZone>,
        alertCameraId: Int? = null,
    ) {
        if (coords.size < 2 || zones.isEmpty()) {
            if (lastWrittenZoneSpans != null) {
                cachedZoneKey = null
                cachedMergedSpans = emptyList()
                lastWrittenZoneSpans = null
                lastWrittenZoneCut = Double.NaN
                setSource(style, MapIds.SRC_ROUTE_CAMERA_ZONES, EMPTY_FC)
            }
            return
        }

        val sig = RouteSignature(
            size = coords.size,
            firstLat = coords.first().lat,
            firstLon = coords.first().lon,
            lastLat = coords.last().lat,
            lastLon = coords.last().lon,
        )
        val cachedLine = activeRouteLine
        val line = if (sig == activeRouteSignature && cachedLine != null) {
            cachedLine
        } else {
            RouteCut.Line(coords)
        }

        val safeProgress = if (progressMeters.isFinite()) progressMeters.coerceIn(0.0, line.length) else 0.0
        val targetId = CameraZonePolicy.routeTarget(zones, safeProgress, alertCameraId)
        val key = RouteZoneCacheKey(sig, targetId, zones)
        val keyChanged = key != cachedZoneKey
        val merged = if (keyChanged) {
            cachedZoneKey = key
            CameraZonePolicy.mergeSpans(zones, targetId).also { cachedMergedSpans = it }
        } else {
            cachedMergedSpans
        }

        val cutFloor = max(0.0, safeProgress - AppConfig.CAMERA_ZONE_PASSED_METERS)
        val visibleSpans = ArrayList<CameraZonePolicy.RouteSpan>(merged.size)
        for (span in merged) {
            if (span.to <= cutFloor) continue
            val from = max(span.from, cutFloor)
            if (span.to - from < 0.5) continue
            visibleSpans.add(CameraZonePolicy.RouteSpan(from = from, to = span.to, isTarget = span.isTarget))
        }

        val prevSpans = lastWrittenZoneSpans
        if (!keyChanged && prevSpans != null) {
            if (prevSpans == visibleSpans) return
            val sameStructure = prevSpans.size == visibleSpans.size &&
                prevSpans.indices.all { i ->
                    prevSpans[i].to == visibleSpans[i].to && prevSpans[i].isTarget == visibleSpans[i].isTarget
                }
            if (sameStructure && !lastWrittenZoneCut.isNaN() &&
                abs(cutFloor - lastWrittenZoneCut) < AppConfig.CAMERA_ZONE_REWRITE_METERS
            ) {
                return
            }
        }

        lastWrittenZoneSpans = visibleSpans
        lastWrittenZoneCut = cutFloor

        if (visibleSpans.isEmpty()) {
            setSource(style, MapIds.SRC_ROUTE_CAMERA_ZONES, EMPTY_FC)
            return
        }

        val features = ArrayList<Feature>(visibleSpans.size)
        for (span in visibleSpans) {
            val slice = sliceLine(line, span.from, span.to)
            if (slice.size < 2) continue
            val pts = slice.map { Point.fromLngLat(it.lon, it.lat) }
            val f = Feature.fromGeometry(LineString.fromLngLats(pts))
            f.addNumberProperty("t", if (span.isTarget) 1 else 0)
            features.add(f)
        }
        setSource(
            style,
            MapIds.SRC_ROUTE_CAMERA_ZONES,
            if (features.isEmpty()) EMPTY_FC else FeatureCollection.fromFeatures(features),
        )
    }

    /** Очищает все слои активного маршрута, зоны камер маршрута и стрелку манёвра. */
    fun clearActiveRoute(style: Style) {
        activeRouteSignature = null
        activeRouteLine = null
        activeWindow = null
        activeArrows = emptyList()
        lastArrowThreshold = Double.NaN
        lastPaintedCut = Double.NaN
        lastManeuverKey = null
        lastRouteTrafficEdges = null
        cachedZoneKey = null
        cachedMergedSpans = emptyList()
        lastWrittenZoneSpans = null
        lastWrittenZoneCut = Double.NaN
        setSource(style, MapIds.SRC_ROUTE_PASSED, EMPTY_FC)
        setSource(style, MapIds.SRC_ROUTE_REMAIN, EMPTY_FC)
        setSource(style, MapIds.SRC_ROUTE_NEAR, EMPTY_FC)
        setSource(style, MapIds.SRC_ROUTE_TRAFFIC, EMPTY_FC)
        setSource(style, MapIds.SRC_ROUTE_CAMERA_ZONES, EMPTY_FC)
        setSource(style, MapIds.SRC_ROUTE_ARROWS, EMPTY_FC)
        setSource(style, MapIds.SRC_MANEUVER_ARROW, EMPTY_FC)
    }

    /** Перекрашивает градиент окна `route-near-*` при смене темы линии (например, старт/стоп дневной поездки). */
    fun refreshNearGradient(style: Style, isDark: Boolean) {
        val window = activeWindow ?: return
        val cut = lastPaintedCut
        if (cut.isNaN()) return
        lastPaintedDark = isDark
        applyNearGradient(style, window, cut, isDark)
    }

    /** Инкрементально перекрашивает пробки поверх активного маршрута при обновлении [traffic]. */
    fun updateRouteTraffic(style: Style, routePts: List<GeoPoint>, traffic: TrafficSnapshot?) {
        val reusedLine = activeRouteLine?.takeIf {
            routePts.size >= 2 &&
                it.coordinates.size == routePts.size &&
                it.coordinates.first() == routePts.first() &&
                it.coordinates.last() == routePts.last()
        }
        val fc = buildRouteTrafficForRoute(routePts, traffic, reusedLine)
        lastRouteTrafficEdges = null
        setSource(style, MapIds.SRC_ROUTE_TRAFFIC, fc)
    }

    /** Загружает заранее собранный `FeatureCollection` пробок маршрута (собранный на `Dispatchers.Default`). */
    fun applyRouteTrafficFeatures(style: Style, fc: FeatureCollection) {
        lastRouteTrafficEdges = null
        setSource(style, MapIds.SRC_ROUTE_TRAFFIC, fc)
    }

    /** Загружает заранее собранные `FeatureCollection` живых и обычных пробок. */
    fun applyTrafficFeatures(style: Style, liveFc: FeatureCollection, usualFc: FeatureCollection) {
        setSource(style, MapIds.SRC_TRAFFIC_LIVE, liveFc)
        setSource(style, MapIds.SRC_TRAFFIC_USUAL, usualFc)
    }

    /** Загружает заранее собранный `FeatureCollection` камер в основной и кластерный источники. */
    fun applyCameraFeatures(style: Style, fc: FeatureCollection) {
        setSource(style, MapIds.SRC_CAMERAS, fc)
        setSource(style, MapIds.SRC_CAMERAS_CLUSTER, fc)
    }

    fun updateAlternativeRoutes(style: Style, alternatives: List<AlternativeRoute>) {
        setSource(style, MapIds.SRC_ROUTE_ALT, buildAlternativeRoutes(alternatives))
    }

    fun updateTraffic(style: Style, live: TrafficSnapshot?, usual: TrafficSnapshot? = null) {
        setSource(style, MapIds.SRC_TRAFFIC_LIVE, buildTrafficFeatures(live, isUsual = false))
        setSource(style, MapIds.SRC_TRAFFIC_USUAL, buildTrafficFeatures(usual, isUsual = true))
    }

    fun updateCameras(
        style: Style,
        cameras: List<Camera>,
        alertCameraId: Int? = null,
        pathCameraIds: Set<Int> = emptySet(),
        cameraLimits: Map<Int, Int> = emptyMap(),
        isDark: Boolean = false,
        familiarCameraIds: Set<Int> = emptySet(),
        ownReportIds: Set<Int> = emptySet(),
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
        drivingCourseDeg: Double? = null,
    ) {
        applyCameraFeatures(
            style,
            buildCameraFeatures(
                cameras = cameras,
                alertCameraId = alertCameraId,
                pathCameraIds = pathCameraIds,
                cameraLimits = cameraLimits,
                isDark = isDark,
                familiarCameraIds = familiarCameraIds,
                ownReportIds = ownReportIds,
                nowEpochSec = nowEpochSec,
                drivingCourseDeg = drivingCourseDeg,
            ),
        )
    }

    fun updateCameraZone(
        style: Style,
        center: GeoPoint?,
        bearingDeg: Double?,
        lengthMeters: Double = AppConfig.PASS_ZONE_METERS,
        coneHalfAngleDeg: Double? = null,
    ) {
        setSource(
            style,
            MapIds.SRC_CAMERA_ZONE,
            buildCameraZoneFeatures(center, bearingDeg, lengthMeters, coneHalfAngleDeg),
        )
    }

    fun updateTripodZones(
        style: Style,
        hotspots: List<TripodHotspot>,
        radiusMeters: Double = DEFAULT_HOTSPOT_RADIUS_METERS,
    ) {
        setSource(style, MapIds.SRC_TRIPOD_ZONE, buildTripodZoneFeatures(hotspots, radiusMeters))
    }

    fun updateDestination(style: Style, point: GeoPoint?) {
        val fc = if (point != null && point.isValid) {
            FeatureCollection.fromFeature(Feature.fromGeometry(Point.fromLngLat(point.lon, point.lat)))
        } else {
            EMPTY_FC
        }
        setSource(style, MapIds.SRC_DESTINATION, fc)
    }

    fun updateParkedCar(style: Style, point: GeoPoint?) {
        val fc = if (point != null && point.isValid) {
            FeatureCollection.fromFeature(Feature.fromGeometry(Point.fromLngLat(point.lon, point.lat)))
        } else {
            EMPTY_FC
        }
        setSource(style, MapIds.SRC_PARKED_CAR, fc)
    }

    fun updateCngStations(style: Style, stations: List<CngStationDto>) {
        setSource(style, MapIds.SRC_CNG, buildCngFeatures(stations))
    }

    fun updatePois(style: Style, pois: List<MapPoiMarker>) {
        setSource(style, MapIds.SRC_POI, buildPoiFeatures(pois))
    }

    fun updateUserPosition(
        style: Style,
        point: GeoPoint?,
        bearingDeg: Double,
        accuracyPx: Double = 0.0,
        cursorStyle: CursorStyle = CursorStyle.ARROW,
    ) {
        setSource(
            style,
            MapIds.SRC_USER_PUCK,
            buildUserPuckFeatures(point, bearingDeg, accuracyPx, cursorStyle),
        )
    }

    private fun applyNearGradient(style: Style, window: RouteCut.Window, cut: Double, isDark: Boolean) {
        val daylight = !isDark
        val bodyHex = if (daylight) EngineModernStyle.RoutePalette.BODY_DAY else EngineModernStyle.RoutePalette.BODY_NIGHT
        val casingHex = if (daylight) EngineModernStyle.RoutePalette.CASING_DAY else EngineModernStyle.RoutePalette.CASING_NIGHT

        val progress = window.progress(cut)
        val bodyGrad = buildCutGradientExpression(progress, bodyHex)
        val casingGrad = buildCutGradientExpression(progress, casingHex)

        style.getLayerAs<LineLayer>(MapIds.LAYER_ROUTE_NEAR_GLOW)?.setProperties(PropertyFactory.lineGradient(bodyGrad))
        style.getLayerAs<LineLayer>(MapIds.LAYER_ROUTE_NEAR_CASE)?.setProperties(PropertyFactory.lineGradient(casingGrad))
        style.getLayerAs<LineLayer>(MapIds.LAYER_ROUTE_NEAR_LINE)?.setProperties(PropertyFactory.lineGradient(bodyGrad))
    }

    private fun setSource(style: Style, sourceId: String, fc: FeatureCollection) {
        style.getSourceAs<GeoJsonSource>(sourceId)?.setGeoJson(fc)
    }

    companion object {
        private const val GRADIENT_STEP_METERS = 1.5
        private const val GRADIENT_EPSILON = 1e-4
        private const val MANEUVER_SHOW_METERS = 350.0
        private const val MANEUVER_GONE_METERS = 20.0
        private const val MANEUVER_SHAFT_BEFORE_METERS = 28.0
        private const val MANEUVER_SHAFT_AFTER_METERS = 22.0
        private const val DEFAULT_HOTSPOT_RADIUS_METERS = 120.0
        private const val COURSE_DIM_MIN_SPEED_KMH = 15.0
        private const val COURSE_BUCKET_DEG = 15.0
        private const val COURSE_BUCKET_COUNT = 24
        private const val OPPOSITE_COURSE_THRESHOLD_DEG = 110.0

        val EMPTY_FC: FeatureCollection = FeatureCollection.fromFeatures(emptyList())

        /**
         * Квантует курс движения с шагом 15° (`0.0, 15.0, ..., 345.0`) для приглушения встречных камер
         * без лишних пересборок GeoJSON на каждом градусе поворота руля.
         * Возвращает `null` вне активной поездки, на скорости `< 15 км/ч` или при невалидном курсе.
         */
        fun quantizeDrivingCourse(
            courseDeg: Double,
            speedKmh: Double,
            isTripActive: Boolean,
        ): Double? {
            if (!isTripActive || !speedKmh.isFinite() || speedKmh < COURSE_DIM_MIN_SPEED_KMH) return null
            if (!courseDeg.isFinite() || courseDeg < 0.0) return null
            val normalized = ((courseDeg % 360.0) + 360.0) % 360.0
            val bucketIndex = round(normalized / COURSE_BUCKET_DEG).toInt() % COURSE_BUCKET_COUNT
            return bucketIndex * COURSE_BUCKET_DEG
        }

        /**
         * Определяет, направлена ли камера строго против курса водителя (`angleDifference > 110°`),
         * чтобы приглушить её на карте. Тревожная, попутная на маршруте, внезапная (тренога/мобильный/ДТП)
         * и всенаправленная (`dir == null`) камера НИКОГДА не приглушаются.
         */
        fun isCameraOppositeCourse(
            camera: Camera,
            drivingCourseDeg: Double?,
            isAlert: Boolean,
            onPath: Boolean,
        ): Boolean {
            if (drivingCourseDeg == null || !drivingCourseDeg.isFinite() || drivingCourseDeg < 0.0) return false
            if (isAlert || onPath || camera.kind.isSudden) return false
            val camDir = camera.dir ?: return false
            if (camDir < 0) return false
            return GeoMath.angleDifference(drivingCourseDeg, camDir.toDouble()) > OPPOSITE_COURSE_THRESHOLD_DEG
        }

        /** Строит FeatureCollection из одной полилинии (или пустую коллекцию, если точек < 2). */
        fun buildPolylineCollection(coords: List<GeoPoint>): FeatureCollection {
            if (coords.size < 2) return EMPTY_FC
            val points = coords.map { Point.fromLngLat(it.lon, it.lat) }
            return FeatureCollection.fromFeature(Feature.fromGeometry(LineString.fromLngLats(points)))
        }

        /** Строит FeatureCollection альтернативных маршрутов со свойством `"id"`. */
        fun buildAlternativeRoutes(alternatives: List<AlternativeRoute>): FeatureCollection {
            if (alternatives.isEmpty()) return EMPTY_FC
            val features = ArrayList<Feature>(alternatives.size)
            for (alt in alternatives) {
                if (alt.coordinates.size < 2) continue
                val pts = alt.coordinates.map { Point.fromLngLat(it.lon, it.lat) }
                val f = Feature.fromGeometry(LineString.fromLngLats(pts))
                f.addNumberProperty("id", alt.id)
                features.add(f)
            }
            return FeatureCollection.fromFeatures(features)
        }

        /** Строит FeatureCollection пробок (`TrafficSnapshot`) со свойствами `level`, `speed`, `usual`. */
        fun buildTrafficFeatures(snapshot: TrafficSnapshot?, isUsual: Boolean = false): FeatureCollection {
            val edges = snapshot?.edges ?: return EMPTY_FC
            if (edges.isEmpty()) return EMPTY_FC
            val features = ArrayList<Feature>(edges.size)
            for (edge in edges) {
                val ls = LineString.fromLngLats(
                    listOf(
                        Point.fromLngLat(edge.lon1, edge.lat1),
                        Point.fromLngLat(edge.lon2, edge.lat2),
                    ),
                )
                val f = Feature.fromGeometry(ls)
                f.addNumberProperty("level", edge.level)
                f.addNumberProperty("speed", edge.speedKmh)
                f.addNumberProperty("usual", if (isUsual) 1 else 0)
                features.add(f)
            }
            return FeatureCollection.fromFeatures(features)
        }

        /** Строит FeatureCollection пробок поверх маршрута (`level >= 2`: медленно / пробка / стоит). */
        fun buildRouteTrafficCollection(edges: List<TrafficEdge>): FeatureCollection {
            if (edges.isEmpty()) return EMPTY_FC
            val features = ArrayList<Feature>(edges.size)
            for (edge in edges) {
                if (edge.level < 2) continue
                val ls = LineString.fromLngLats(
                    listOf(
                        Point.fromLngLat(edge.lon1, edge.lat1),
                        Point.fromLngLat(edge.lon2, edge.lat2),
                    ),
                )
                val f = Feature.fromGeometry(ls)
                f.addNumberProperty("level", edge.level)
                features.add(f)
            }
            return FeatureCollection.fromFeatures(features)
        }

        /**
         * Отбирает ТОЛЬКО живые рёбра [traffic] (`level >= 2`) вдоль [routePts] с проверкой коридора и направления.
         * Исторические («обычно») пробки на линию маршрута не кладутся (`isUsual = true` -> пусто).
         */
        fun buildRouteTrafficForRoute(
            routePts: List<GeoPoint>,
            traffic: TrafficSnapshot?,
            prebuiltLine: RouteCut.Line? = null,
            isUsual: Boolean = false,
        ): FeatureCollection {
            if (isUsual) return EMPTY_FC
            val edges = traffic?.edges
            if (routePts.size < 2 || edges.isNullOrEmpty()) return EMPTY_FC

            var minLat = Double.POSITIVE_INFINITY
            var maxLat = Double.NEGATIVE_INFINITY
            var minLon = Double.POSITIVE_INFINITY
            var maxLon = Double.NEGATIVE_INFINITY
            for (p in routePts) {
                if (p.lat < minLat) minLat = p.lat
                if (p.lat > maxLat) maxLat = p.lat
                if (p.lon < minLon) minLon = p.lon
                if (p.lon > maxLon) maxLon = p.lon
            }
            val pad = 0.002
            val line = prebuiltLine ?: RouteCut.Line(routePts)
            val matched = ArrayList<TrafficEdge>()
            for (edge in edges) {
                if (edge.level < 2) continue
                val midLat = (edge.lat1 + edge.lat2) * 0.5
                val midLon = (edge.lon1 + edge.lon2) * 0.5
                if (midLat < minLat - pad || midLat > maxLat + pad ||
                    midLon < minLon - pad || midLon > maxLon + pad
                ) {
                    continue
                }
                val proj = RouteProjection.project(
                    point = GeoPoint(midLat, midLon),
                    coords = line.coordinates,
                    mercator = line.points,
                    cumulative = line.cumulative,
                    allowFullScan = true,
                )
                if (proj.deviationMeters > AppConfig.CORRIDOR_CITY_METERS) continue
                val edgeLen = GeoMath.fastDistance(edge.lat1, edge.lon1, edge.lat2, edge.lon2)
                if (edgeLen > 1.0) {
                    val edgeBearing = GeoMath.bearing(edge.lat1, edge.lon1, edge.lat2, edge.lon2)
                    if (GeoMath.angleDifference(edgeBearing, proj.segmentBearing) > 45.0) continue
                }
                matched.add(edge)
            }
            return buildRouteTrafficCollection(matched)
        }

        /**
         * Строит [CameraFeatureSnapshot] для камер. Если изменился ТОЛЬКО `alertCameraId`
         * (при неизменных `cameras`, `pathCameraIds`, `cameraLimits`, `isDark`, `familiarCameraIds`,
         * `ownReportIds`, `liveLookRevision`), пересобирает максимум 2 `Feature` без обхода всей базы.
         */
        fun buildCameraFeatureSnapshot(
            previous: CameraFeatureSnapshot?,
            cameras: List<Camera>,
            alertCameraId: Int? = null,
            pathCameraIds: Set<Int> = emptySet(),
            cameraLimits: Map<Int, Int> = emptyMap(),
            isDark: Boolean = false,
            familiarCameraIds: Set<Int> = emptySet(),
            ownReportIds: Set<Int> = emptySet(),
            nowEpochSec: Long = System.currentTimeMillis() / 1000L,
            liveLookRevision: Int = 0,
            drivingCourseDeg: Double? = null,
        ): CameraFeatureSnapshot {
            if (previous != null &&
                previous.cameras === cameras &&
                previous.pathCameraIds == pathCameraIds &&
                previous.cameraLimits == cameraLimits &&
                previous.isDark == isDark &&
                previous.familiarCameraIds == familiarCameraIds &&
                previous.ownReportIds == ownReportIds &&
                previous.liveLookRevision == liveLookRevision &&
                previous.drivingCourseDeg == drivingCourseDeg
            ) {
                if (previous.alertCameraId == alertCameraId) return previous
                val updated = ArrayList<Feature>(previous.features)
                val oldId = previous.alertCameraId
                if (oldId != null) {
                    val oldIdx = previous.indexById[oldId]
                    val oldCam = previous.cameraById[oldId]
                    if (oldIdx != null && oldCam != null) {
                        updated[oldIdx] = buildSingleCameraFeature(
                            cam = oldCam,
                            isAlert = false,
                            onPath = oldCam.id in pathCameraIds,
                            limit = cameraLimits[oldCam.id] ?: 0,
                            isDark = isDark,
                            familiarCameraIds = familiarCameraIds,
                            ownReportIds = ownReportIds,
                            nowEpochSec = nowEpochSec,
                            drivingCourseDeg = drivingCourseDeg,
                        )
                    }
                }
                if (alertCameraId != null) {
                    val newIdx = previous.indexById[alertCameraId]
                    val newCam = previous.cameraById[alertCameraId]
                    if (newIdx != null && newCam != null) {
                        updated[newIdx] = buildSingleCameraFeature(
                            cam = newCam,
                            isAlert = true,
                            onPath = newCam.id in pathCameraIds,
                            limit = cameraLimits[newCam.id] ?: 0,
                            isDark = isDark,
                            familiarCameraIds = familiarCameraIds,
                            ownReportIds = ownReportIds,
                            nowEpochSec = nowEpochSec,
                            drivingCourseDeg = drivingCourseDeg,
                        )
                    }
                }
                return CameraFeatureSnapshot(
                    cameras = cameras,
                    pathCameraIds = pathCameraIds,
                    cameraLimits = cameraLimits,
                    isDark = isDark,
                    alertCameraId = alertCameraId,
                    familiarCameraIds = familiarCameraIds,
                    ownReportIds = ownReportIds,
                    liveLookRevision = liveLookRevision,
                    drivingCourseDeg = drivingCourseDeg,
                    features = updated,
                    indexById = previous.indexById,
                    cameraById = previous.cameraById,
                    collection = FeatureCollection.fromFeatures(updated),
                )
            }

            if (cameras.isEmpty()) {
                return CameraFeatureSnapshot(
                    cameras = cameras,
                    pathCameraIds = pathCameraIds,
                    cameraLimits = cameraLimits,
                    isDark = isDark,
                    alertCameraId = alertCameraId,
                    familiarCameraIds = familiarCameraIds,
                    ownReportIds = ownReportIds,
                    liveLookRevision = liveLookRevision,
                    drivingCourseDeg = drivingCourseDeg,
                    features = emptyList(),
                    indexById = emptyMap(),
                    cameraById = emptyMap(),
                    collection = EMPTY_FC,
                )
            }

            val features = ArrayList<Feature>(cameras.size)
            val indexById = HashMap<Int, Int>(cameras.size)
            val cameraById = HashMap<Int, Camera>(cameras.size)
            for (cam in cameras) {
                if (!cam.coordinate.isValid) continue
                val f = buildSingleCameraFeature(
                    cam = cam,
                    isAlert = cam.id == alertCameraId,
                    onPath = cam.id in pathCameraIds,
                    limit = cameraLimits[cam.id] ?: 0,
                    isDark = isDark,
                    familiarCameraIds = familiarCameraIds,
                    ownReportIds = ownReportIds,
                    nowEpochSec = nowEpochSec,
                    drivingCourseDeg = drivingCourseDeg,
                )
                indexById[cam.id] = features.size
                cameraById[cam.id] = cam
                features.add(f)
            }
            return CameraFeatureSnapshot(
                cameras = cameras,
                pathCameraIds = pathCameraIds,
                cameraLimits = cameraLimits,
                isDark = isDark,
                alertCameraId = alertCameraId,
                familiarCameraIds = familiarCameraIds,
                ownReportIds = ownReportIds,
                liveLookRevision = liveLookRevision,
                drivingCourseDeg = drivingCourseDeg,
                features = features,
                indexById = indexById,
                cameraById = cameraById,
                collection = FeatureCollection.fromFeatures(features),
            )
        }

        private fun buildSingleCameraFeature(
            cam: Camera,
            isAlert: Boolean,
            onPath: Boolean,
            limit: Int,
            isDark: Boolean,
            familiarCameraIds: Set<Int> = emptySet(),
            ownReportIds: Set<Int> = emptySet(),
            nowEpochSec: Long = System.currentTimeMillis() / 1000L,
            drivingCourseDeg: Double? = null,
        ): Feature {
            val kind = cam.kind
            val active = cam.isActiveLiveMark(nowEpochSec)
            val ghost = cam.isUnconfirmedLiveMark && cam.id !in ownReportIds
            val icon = EngineRuntimeIcons.iconNameFor(
                type = kind,
                isAlert = isAlert,
                onPath = onPath,
                active = active,
                ghost = ghost,
            )
            val anchor = if (EngineRuntimeIcons.usesBottomAnchor(kind, isAlert, onPath)) {
                Property.ICON_ANCHOR_BOTTOM
            } else {
                Property.ICON_ANCHOR_CENTER
            }
            val tier = when {
                isAlert -> "alert"
                onPath -> "path"
                else -> "calm"
            }
            val figure = when {
                kind.isLiveMark -> "diamond"
                kind is CameraType.Accident -> "triangle"
                else -> "pin"
            }
            val badge = when {
                ghost -> EngineRuntimeIcons.BADGE_GHOST
                cam.id in familiarCameraIds -> EngineRuntimeIcons.BADGE_OWN
                else -> ""
            }
            val badgeCalm = tier == "calm" && badge == EngineRuntimeIcons.BADGE_OWN
            val sort = when {
                isAlert -> 3
                kind.isSudden -> 2
                onPath -> 1
                else -> 0
            }
            val dimmed = isCameraOppositeCourse(
                camera = cam,
                drivingCourseDeg = drivingCourseDeg,
                isAlert = isAlert,
                onPath = onPath,
            )
            val f = Feature.fromGeometry(Point.fromLngLat(cam.lon, cam.lat))
            f.addNumberProperty("id", cam.id)
            f.addStringProperty("icon", icon)
            f.addStringProperty("anchor", anchor)
            f.addNumberProperty("dir", cam.markerDirection ?: cam.dir ?: -1)
            f.addNumberProperty("limit", limit)
            f.addBooleanProperty("alert", isAlert)
            f.addBooleanProperty("dimmed", dimmed)
            f.addBooleanProperty("unconfirmed", cam.isUnconfirmedMobile)
            f.addBooleanProperty("ghost", ghost)
            f.addStringProperty("tier", tier)
            f.addStringProperty("badge", badge)
            f.addBooleanProperty("badgeCalm", badgeCalm)
            f.addStringProperty("place", "$figure-$tier")
            f.addNumberProperty("sort", sort)
            f.addStringProperty(
                "color",
                EngineRuntimeIcons.dotColorHex(type = kind, active = active, isDark = isDark, isAlert = isAlert),
            )
            return f
        }

        /**
         * Строит FeatureCollection камер со свойствами `id`, `icon` (`radar-*`), `anchor`,
         * `dir`, `limit`, `alert`, `dimmed`, `sort`, `unconfirmed`, `ghost`, `tier`, `badge`, `badgeCalm`, `place`, `color`.
         */
        fun buildCameraFeatures(
            cameras: List<Camera>,
            alertCameraId: Int? = null,
            pathCameraIds: Set<Int> = emptySet(),
            cameraLimits: Map<Int, Int> = emptyMap(),
            isDark: Boolean = false,
            familiarCameraIds: Set<Int> = emptySet(),
            ownReportIds: Set<Int> = emptySet(),
            nowEpochSec: Long = System.currentTimeMillis() / 1000L,
            drivingCourseDeg: Double? = null,
        ): FeatureCollection {
            if (cameras.isEmpty()) return EMPTY_FC
            val features = ArrayList<Feature>(cameras.size)
            for (cam in cameras) {
                if (!cam.coordinate.isValid) continue
                features.add(
                    buildSingleCameraFeature(
                        cam = cam,
                        isAlert = cam.id == alertCameraId,
                        onPath = cam.id in pathCameraIds,
                        limit = cameraLimits[cam.id] ?: 0,
                        isDark = isDark,
                        familiarCameraIds = familiarCameraIds,
                        ownReportIds = ownReportIds,
                        nowEpochSec = nowEpochSec,
                        drivingCourseDeg = drivingCourseDeg,
                    ),
                )
            }
            return FeatureCollection.fromFeatures(features)
        }

        /** Строит стрелки направления вдоль линии маршрута (`a` = along, `r` = rank, `b` = bearing). */
        fun buildRouteArrowFeatures(arrows: List<RouteCut.Arrow>): FeatureCollection {
            if (arrows.isEmpty()) return EMPTY_FC
            val features = ArrayList<Feature>(arrows.size)
            for (arrow in arrows) {
                val f = Feature.fromGeometry(Point.fromLngLat(arrow.coordinate.lon, arrow.coordinate.lat))
                f.addNumberProperty("a", arrow.along)
                f.addNumberProperty("r", arrow.rank)
                f.addNumberProperty("b", arrow.bearing)
                features.add(f)
            }
            return FeatureCollection.fromFeatures(features)
        }

        /** Строит белую стрелку поворота (древко + наконечник) в точке манёвра [maneuverAlong]. */
        fun buildManeuverArrowFeatures(line: RouteCut.Line, maneuverAlong: Double): FeatureCollection {
            if (line.length <= 1.0) return EMPTY_FC
            val from = max(0.0, maneuverAlong - MANEUVER_SHAFT_BEFORE_METERS)
            val to = min(line.length, maneuverAlong + MANEUVER_SHAFT_AFTER_METERS)
            val shaft = sliceLine(line, from, to)
            if (shaft.size < 2) return EMPTY_FC

            val shaftLine = Feature.fromGeometry(
                LineString.fromLngLats(shaft.map { Point.fromLngLat(it.lon, it.lat) }),
            )
            val tip = shaft.last()
            val prev = shaft[shaft.size - 2]
            val headBearing = GeoMath.bearing(prev, tip)
            val headPoint = Feature.fromGeometry(Point.fromLngLat(tip.lon, tip.lat)).apply {
                addNumberProperty("b", headBearing)
            }
            return FeatureCollection.fromFeatures(listOf(shaftLine, headPoint))
        }

        /**
         * Строит пунктирную осевую линию зоны замера камеры без маршрута (`LAYER_CAMERA_ZONE_LINE`):
         * от точки подхода (`bearingDeg + 180°` на `lengthMeters`) ровно до точки камеры.
         */
        fun buildCameraZoneFeatures(
            center: GeoPoint?,
            bearingDeg: Double?,
            lengthMeters: Double = AppConfig.CAMERA_ZONE_METERS,
            coneHalfAngleDeg: Double? = null,
        ): FeatureCollection {
            if (center == null || !center.isValid) return EMPTY_FC
            if (bearingDeg != null && bearingDeg.isFinite() && lengthMeters > 1.0) {
                val approachDir = (bearingDeg + 180.0) % 360.0
                val startPt = GeoMath.destination(center, approachDir, lengthMeters)
                val line = LineString.fromLngLats(
                    listOf(
                        Point.fromLngLat(startPt.lon, startPt.lat),
                        Point.fromLngLat(center.lon, center.lat),
                    ),
                )
                return FeatureCollection.fromFeature(Feature.fromGeometry(line))
            }
            return EMPTY_FC
        }

        fun buildTripodZoneFeatures(
            hotspots: List<TripodHotspot>,
            radiusMeters: Double = DEFAULT_HOTSPOT_RADIUS_METERS,
        ): FeatureCollection {
            if (hotspots.isEmpty()) return EMPTY_FC
            val features = ArrayList<Feature>(hotspots.size)
            for (spot in hotspots) {
                if (!spot.coordinate.isValid) continue
                features.add(EngineRuntimeIcons.drawCircleZone(spot.coordinate, radiusMeters))
            }
            return FeatureCollection.fromFeatures(features)
        }

        fun buildCngFeatures(stations: List<CngStationDto>): FeatureCollection {
            if (stations.isEmpty()) return EMPTY_FC
            val features = ArrayList<Feature>(stations.size)
            for (st in stations) {
                val icon = when (st.status) {
                    "gas" -> EngineRuntimeIcons.CNG_GAS
                    "nogas" -> EngineRuntimeIcons.CNG_NOGAS
                    else -> EngineRuntimeIcons.CNG_UNKNOWN
                }
                val f = Feature.fromGeometry(Point.fromLngLat(st.lon, st.lat))
                f.addStringProperty("icon", icon)
                f.addBooleanProperty("confirmed", st.confirmed)
                st.queue?.let { f.addNumberProperty("queue", it) }
                features.add(f)
            }
            return FeatureCollection.fromFeatures(features)
        }

        fun buildPoiFeatures(pois: List<MapPoiMarker>): FeatureCollection {
            if (pois.isEmpty()) return EMPTY_FC
            val features = ArrayList<Feature>(pois.size)
            for (poi in pois) {
                if (!poi.coordinate.isValid) continue
                val f = Feature.fromGeometry(Point.fromLngLat(poi.coordinate.lon, poi.coordinate.lat))
                f.addStringProperty("id", poi.id)
                f.addStringProperty("icon", poi.iconName)
                f.addStringProperty("title", poi.title)
                features.add(f)
            }
            return FeatureCollection.fromFeatures(features)
        }

        fun buildUserPuckFeatures(
            point: GeoPoint?,
            bearingDeg: Double,
            accuracyPx: Double,
            cursorStyle: CursorStyle,
        ): FeatureCollection {
            if (point == null || !point.isValid) return EMPTY_FC
            val f = Feature.fromGeometry(Point.fromLngLat(point.lon, point.lat))
            f.addStringProperty("icon", cursorStyle.iconName)
            f.addNumberProperty("bearing", if (bearingDeg.isFinite() && bearingDeg >= 0.0) bearingDeg % 360.0 else 0.0)
            f.addNumberProperty("accuracyPx", max(0.0, accuracyPx))
            return FeatureCollection.fromFeature(f)
        }

        /** Вырезает подлинию [RouteCut.Line] на отрезке `[fromMeters, toMeters]`. */
        fun sliceLine(line: RouteCut.Line, fromMeters: Double, toMeters: Double): List<GeoPoint> {
            if (line.coordinates.size < 2 || toMeters <= fromMeters) return emptyList()
            val start = fromMeters.coerceIn(0.0, line.length)
            val end = toMeters.coerceIn(0.0, line.length)
            if (end - start < 0.5) return emptyList()

            val out = ArrayList<GeoPoint>()
            out.add(line.pose(start).first)
            val firstIdx = line.segment(start) + 1
            val lastIdx = line.segment(end)
            for (i in firstIdx..lastIdx) {
                if (i in line.coordinates.indices) {
                    val d = line.cumulative[i]
                    if (d > start + 0.25 && d < end - 0.25) {
                        out.add(line.coordinates[i])
                    }
                }
            }
            out.add(line.pose(end).first)
            return out
        }

        /**
         * Выражение `line-gradient`: до `cutProgress` полностью прозрачно (`rgba(0,0,0,0)`),
         * после `cutProgress` — сплошной цвет [activeColorCss].
         */
        fun buildCutGradientExpression(cutProgress: Double, activeColorCss: String): Expression {
            val t = cutProgress.coerceIn(0.0, 1.0)
            val json = when {
                t <= GRADIENT_EPSILON -> {
                    """["interpolate",["linear"],["line-progress"],0,"$activeColorCss",1,"$activeColorCss"]"""
                }
                t >= 1.0 - GRADIENT_EPSILON -> {
                    """["interpolate",["linear"],["line-progress"],0,"rgba(0,0,0,0)",1,"rgba(0,0,0,0)"]"""
                }
                else -> {
                    val before = max(GRADIENT_EPSILON, t - GRADIENT_EPSILON)
                    val after = min(1.0 - GRADIENT_EPSILON, max(before + GRADIENT_EPSILON, t))
                    val bStr = String.format(Locale.US, "%.5f", before)
                    val aStr = String.format(Locale.US, "%.5f", after)
                    """["interpolate",["linear"],["line-progress"],0,"rgba(0,0,0,0)",$bStr,"rgba(0,0,0,0)",$aStr,"$activeColorCss",1,"$activeColorCss"]"""
                }
            }
            return Expression.raw(json)
        }

        private fun nextVisibleArrowAlong(arrows: List<RouteCut.Arrow>, cut: Double, minRank: Int): Double {
            var lo = 0
            var hi = arrows.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (arrows[mid].along <= cut) lo = mid + 1 else hi = mid
            }
            for (i in lo until arrows.size) {
                if (arrows[i].rank >= minRank) return arrows[i].along
            }
            return (arrows.lastOrNull()?.along ?: 0.0) + 1.0
        }
    }
}
