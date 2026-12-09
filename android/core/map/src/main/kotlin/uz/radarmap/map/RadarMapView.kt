package uz.radarmap.map

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CngStationDto
import uz.radarmap.domain.DriveCamera
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.StyleReloadPolicy
import uz.radarmap.domain.TileRelease
import uz.radarmap.domain.TrafficEdge
import uz.radarmap.domain.TrafficSnapshot
import uz.radarmap.domain.TripodHotspot
import uz.radarmap.network.TileReleaseStore
import java.io.File
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Снимок текущего положения камеры карты. */
data class MapCameraSnapshot(
    val center: GeoPoint = AppConfig.MAP_FALLBACK_CENTER,
    val zoom: Double = 13.0,
    val bearing: Double = 0.0,
    val pitch: Double = 0.0,
)

/** Результат нажатия по карте (камера / альтернативный маршрут / точка). */
sealed interface MapTapResult {
    data class CameraTap(val cameraId: Int, val point: GeoPoint) : MapTapResult
    data class AltRouteTap(val routeId: Int, val point: GeoPoint) : MapTapResult
    data class MapPointTap(val point: GeoPoint) : MapTapResult
}

/** Режим потолка FPS рендерера для теплового и энергосберегающего бюджета. */
enum class MapFpsMode(val maxFps: Int) {
    FULL(60),
    CRUISE(30),
    ECO(20),
    THERMAL(15),
}

/** Конфигурация стиля карты и режима вождения. */
data class MapStyleConfig(
    val isDark: Boolean = false,
    val driveMode: Boolean = false,
    val drive3d: Boolean = false,
    val carMode: Boolean = false,
    val showBuildings3d: Boolean = true,
    val showHouses: Boolean = true,
    val showPlaces: Boolean = true,
    val labelLanguage: String = "ru",
    val release: TileRelease? = null,
    val useSeedOnly: Boolean = false,
    val offlineOmtFile: File? = null,
    val offlineMvtFile: File? = null,
) {
    /** Ключ полной перезагрузки JSON-стиля (смена driveMode/drive3d НЕ перезагружает стиль!). */
    fun styleReloadKey(): String = buildString {
        append(isDark).append('|')
        append(showBuildings3d).append('|')
        append(showHouses).append('|')
        append(showPlaces).append('|')
        append(labelLanguage).append('|')
        append(release?.version ?: -1).append('|')
        append(useSeedOnly).append('|')
        append(offlineOmtFile?.absolutePath ?: "-").append('|')
        append(offlineMvtFile?.absolutePath ?: "-")
    }
}

/**
 * Императивный контроллер карты MapLibre (MV-паттерн, без ViewModel-бойлерплейта).
 *
 * - Линейное слежение за GPS через `map.easeCamera(..., durationMs, false)` (НИКОГДА не `animateCamera`!).
 * - Сдвиг камеры вперёд от машины через [DriveCamera.centreAhead].
 * - Безопасное кэширование последнего состояния слоёв: все обновления, пришедшие до загрузки
 *   или во время перезагрузки стиля, автоматически применяются в `onStyleLoaded`.
 */
class RadarMapController {
    private var appContext: Context? = null
    private var mapView: MapView? = null
    private var map: MapLibreMap? = null
    private var style: Style? = null

    private val driveAsphalt = EngineDriveAsphalt()
    private val routeLayers = EngineRouteLayers()
    private val driveSmoother = DriveCamera.Smoother()

    private val _cameraPosition = MutableStateFlow(MapCameraSnapshot())
    val cameraPosition: StateFlow<MapCameraSnapshot> = _cameraPosition.asStateFlow()

    private val _isFollowing = MutableStateFlow(true)
    val isFollowing: StateFlow<Boolean> = _isFollowing.asStateFlow()

    private val _isStyleLoaded = MutableStateFlow(false)
    val isStyleLoaded: StateFlow<Boolean> = _isStyleLoaded.asStateFlow()

    private val _carAnchorYFraction = MutableStateFlow(DEFAULT_CAR_ANCHOR_Y)
    val carAnchorYFraction: StateFlow<Float> = _carAnchorYFraction.asStateFlow()

    // Политика перезагрузки стиля
    private var styleReloadMinGapSec: Double = StyleReloadPolicy.MIN_RELOAD_GAP_SECONDS
    private var allowImmediateStyleReload: Boolean = false
    private var currentStyleKey: String? = null
    private var lastStyleReloadSec: Double = Double.NEGATIVE_INFINITY
    private var styleConfig: MapStyleConfig = MapStyleConfig()
    private var hasExplicitStyleConfig: Boolean = false
    private var requestedMaxFps: Int = MapFpsMode.FULL.maxFps

    // Кэшированное состояние всех живых слоёв для восстановления после перезагрузки стиля
    private var cachedCameras: List<Camera> = emptyList()
    private var cachedAlertCameraId: Int? = null
    private var cachedPathCameraIds: Set<Int> = emptySet()
    private var cachedCameraLimits: Map<Int, Int> = emptyMap()

    private var cachedRouteCoords: List<GeoPoint> = emptyList()
    private var cachedRouteProgress: Double = 0.0
    private var cachedManeuverAlong: Double? = null
    private var cachedRouteTraffic: List<TrafficEdge> = emptyList()
    private var cachedAlternatives: List<AlternativeRoute> = emptyList()

    private var cachedLiveTraffic: TrafficSnapshot? = null
    private var cachedUsualTraffic: TrafficSnapshot? = null

    private var cachedCameraZoneCenter: GeoPoint? = null
    private var cachedCameraZoneBearing: Double? = null
    private var cachedCameraZoneLength: Double = AppConfig.PASS_ZONE_METERS
    private var cachedCameraZoneConeHalfAngle: Double? = null
    private var cachedTripodHotspots: List<TripodHotspot> = emptyList()

    private var cachedDestination: GeoPoint? = null
    private var cachedParkedCar: GeoPoint? = null
    private var cachedCngStations: List<CngStationDto> = emptyList()
    private var cachedPois: List<MapPoiMarker> = emptyList()

    private var cachedUserPoint: GeoPoint? = null
    private var cachedUserBearing: Double = 0.0
    private var cachedUserAccuracyMeters: Double = 0.0
    private var cachedCursorStyle: CursorStyle = CursorStyle.ARROW

    internal fun attach(
        context: Context,
        view: MapView,
        mapLibreMap: MapLibreMap,
        initialCenter: GeoPoint,
        initialZoom: Double,
        initialIsDark: Boolean,
        initialDrive3d: Boolean,
        onTap: () -> ((MapTapResult) -> Unit),
        onLongPress: () -> ((GeoPoint) -> Unit),
        onUserGesture: () -> (() -> Unit),
    ) {
        appContext = context.applicationContext
        mapView = view
        map = mapLibreMap
        if (!hasExplicitStyleConfig) {
            styleConfig = styleConfig.copy(isDark = initialIsDark, drive3d = initialDrive3d)
        }

        mapLibreMap.setMaxPitchPreference(AppConfig.ENGINE_MAP_PITCH_DEGREES)
        mapLibreMap.setMaxZoomPreference(ENGINE_MAX_ZOOM)
        mapLibreMap.uiSettings.apply {
            isCompassEnabled = false
            isLogoEnabled = false
            isAttributionEnabled = false
            isTiltGesturesEnabled = true
            isRotateGesturesEnabled = true
            isZoomGesturesEnabled = true
            isScrollGesturesEnabled = true
        }
        view.setMaximumFps(requestedMaxFps)

        val initPos = CameraPosition.Builder()
            .target(LatLng(initialCenter.lat, initialCenter.lon))
            .zoom(initialZoom)
            .bearing(0.0)
            .tilt(0.0)
            .build()
        mapLibreMap.moveCamera(CameraUpdateFactory.newCameraPosition(initPos))
        publishCameraSnapshot(mapLibreMap)

        mapLibreMap.addOnCameraMoveStartedListener { reason ->
            if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                if (_isFollowing.value) {
                    _isFollowing.value = false
                    driveSmoother.reset()
                }
                onUserGesture().invoke()
            }
        }
        mapLibreMap.addOnCameraMoveListener {
            publishCameraSnapshot(mapLibreMap)
        }
        mapLibreMap.addOnCameraIdleListener {
            publishCameraSnapshot(mapLibreMap)
        }
        mapLibreMap.addOnMapClickListener { latLng ->
            val result = resolveTap(mapLibreMap, context, latLng)
            onTap().invoke(result)
            true
        }
        mapLibreMap.addOnMapLongClickListener { latLng ->
            onLongPress().invoke(GeoPoint(latLng.latitude, latLng.longitude))
            true
        }

        // Первичная загрузка стиля
        loadStyleNow(force = true)
    }

    internal fun detach() {
        style = null
        map = null
        mapView = null
        _isStyleLoaded.value = false
    }

    // --- Управление камерой ---

    /**
     * Линейное слежение за GPS-позицией автомобиля (`easeCamera(..., durationMs, false)`).
     * Автоматически рассчитывает зум/наклон по [DriveCamera] и сдвигает центр вперёд
     * по курсу на [DriveCamera.centreAhead], чтобы машина находилась в нижней трети экрана.
     */
    fun followLocation(
        point: GeoPoint,
        bearingDeg: Double,
        speedKmh: Double,
        maneuverDistanceMeters: Double? = null,
        pitchAllowed: Boolean = true,
        northUp: Boolean = false,
        accuracyMeters: Double = 0.0,
        durationMs: Int = DEFAULT_FOLLOW_DURATION_MS,
    ) {
        setUserPosition(point, bearingDeg, accuracyMeters)
        if (!_isFollowing.value) return
        val m = map ?: return
        val view = mapView ?: return

        val density = max(1f, view.resources.displayMetrics.density)
        val viewHeightDp = max(300.0, view.height.toDouble() / density)
        val targetFrame = DriveCamera.target(
            speedKmh = speedKmh,
            maneuverDistance = maneuverDistanceMeters,
            pitchAllowed = pitchAllowed,
            maxPitch = AppConfig.ENGINE_MAP_PITCH_DEGREES,
            screen = DriveCamera.Screen.PHONE,
            viewHeight = viewHeightDp,
            latitude = point.lat,
        )
        val nowSec = System.nanoTime() / 1_000_000_000.0
        val smooth = driveSmoother.step(targetFrame, nowSec)
        _carAnchorYFraction.value = smooth.carShare.toFloat()

        val hasCourse = bearingDeg.isFinite() && bearingDeg >= 0.0
        val mapBearing = if (northUp || !hasCourse) 0.0 else bearingDeg % 360.0
        val spanMeters = DriveCamera.span(smooth.zoom, viewHeightDp, point.lat)
        val aheadMeters = if (hasCourse && !northUp) {
            DriveCamera.centreAhead(spanMeters, smooth.carShare, smooth.pitchDegrees)
        } else {
            0.0
        }
        val targetCenter = if (aheadMeters > 0.5) {
            GeoMath.destination(point, mapBearing, aheadMeters)
        } else {
            point
        }

        val cameraPos = CameraPosition.Builder()
            .target(LatLng(targetCenter.lat, targetCenter.lon))
            .zoom(smooth.zoom)
            .bearing(mapBearing)
            .tilt(smooth.pitchDegrees)
            .build()

        // КРИТИЧНО: easingInterpolator = false -> линейное движение в темпе GPS-фиксов (никогда не animateCamera!)
        m.easeCamera(CameraUpdateFactory.newCameraPosition(cameraPos), durationMs.coerceAtLeast(0), false)
    }

    /** Возвращает камеру в режим слежения и центрирует на точке [point]. */
    fun recenter(
        point: GeoPoint,
        bearingDeg: Double = 0.0,
        zoom: Double = 16.5,
        pitchDeg: Double = 0.0,
        durationMs: Int = DEFAULT_TRANSITION_MS,
    ) {
        _isFollowing.value = true
        driveSmoother.reset()
        val m = map ?: return
        val pos = CameraPosition.Builder()
            .target(LatLng(point.lat, point.lon))
            .zoom(zoom.coerceIn(MIN_ZOOM, ENGINE_MAX_ZOOM))
            .bearing(if (bearingDeg.isFinite() && bearingDeg >= 0.0) bearingDeg % 360.0 else 0.0)
            .tilt(pitchDeg.coerceIn(0.0, AppConfig.ENGINE_MAP_PITCH_DEGREES))
            .build()
        m.easeCamera(CameraUpdateFactory.newCameraPosition(pos), durationMs.coerceAtLeast(0), false)
    }

    /** Свободное перемещение камеры (например, к найденному месту). */
    fun moveTo(
        point: GeoPoint,
        zoom: Double? = null,
        bearingDeg: Double? = null,
        pitchDeg: Double? = null,
        animated: Boolean = true,
        durationMs: Int = DEFAULT_TRANSITION_MS,
    ) {
        val m = map ?: return
        val cur = m.cameraPosition
        val pos = CameraPosition.Builder()
            .target(LatLng(point.lat, point.lon))
            .zoom((zoom ?: cur.zoom).coerceIn(MIN_ZOOM, ENGINE_MAX_ZOOM))
            .bearing(bearingDeg ?: cur.bearing)
            .tilt((pitchDeg ?: cur.tilt).coerceIn(0.0, AppConfig.ENGINE_MAP_PITCH_DEGREES))
            .build()
        val update = CameraUpdateFactory.newCameraPosition(pos)
        if (animated && durationMs > 0) {
            m.easeCamera(update, durationMs, false)
        } else {
            m.moveCamera(update)
        }
    }

    fun zoomIn() {
        val m = map ?: return
        val target = min(ENGINE_MAX_ZOOM, m.cameraPosition.zoom + 1.0)
        m.easeCamera(CameraUpdateFactory.zoomTo(target), ZOOM_STEP_DURATION_MS, false)
    }

    fun zoomOut() {
        val m = map ?: return
        val target = max(MIN_ZOOM, m.cameraPosition.zoom - 1.0)
        m.easeCamera(CameraUpdateFactory.zoomTo(target), ZOOM_STEP_DURATION_MS, false)
    }

    /** Вписывает список координат (например, превью маршрута) в видимую область карты. */
    fun fitBounds(
        points: List<GeoPoint>,
        paddingLeft: Int = 64,
        paddingTop: Int = 180,
        paddingRight: Int = 64,
        paddingBottom: Int = 280,
        durationMs: Int = FIT_BOUNDS_DURATION_MS,
    ) {
        val valid = points.filter { it.isValid }
        if (valid.isEmpty()) return
        _isFollowing.value = false
        driveSmoother.reset()
        val m = map ?: return
        if (valid.size == 1) {
            moveTo(valid.first(), zoom = 15.5, pitchDeg = 0.0, animated = true, durationMs = durationMs)
            return
        }
        val builder = LatLngBounds.Builder()
        for (p in valid) builder.include(LatLng(p.lat, p.lon))
        val bounds = builder.build()
        m.easeCamera(
            CameraUpdateFactory.newLatLngBounds(bounds, paddingLeft, paddingTop, paddingRight, paddingBottom),
            durationMs.coerceAtLeast(0),
            false,
        )
    }

    fun setFollowing(enabled: Boolean) {
        _isFollowing.value = enabled
        if (!enabled) driveSmoother.reset()
    }

    fun setMaxFps(fps: Int) {
        val clamped = fps.coerceIn(10, 120)
        requestedMaxFps = clamped
        mapView?.setMaximumFps(clamped)
    }

    fun setFpsMode(mode: MapFpsMode) {
        setMaxFps(mode.maxFps)
    }

    // --- Политика и конфигурация стиля ---

    fun setStyleReloadPolicy(
        minGapSeconds: Double = StyleReloadPolicy.MIN_RELOAD_GAP_SECONDS,
        allowImmediate: Boolean = false,
    ) {
        styleReloadMinGapSec = max(0.0, minGapSeconds)
        allowImmediateStyleReload = allowImmediate
    }

    fun setStyleConfig(config: MapStyleConfig) {
        val prev = styleConfig
        styleConfig = config
        hasExplicitStyleConfig = true

        val desiredKey = config.styleReloadKey()
        val nowSec = System.nanoTime() / 1_000_000_000.0
        val needsFullReload = currentStyleKey != desiredKey && (
            allowImmediateStyleReload ||
                (nowSec - lastStyleReloadSec) >= styleReloadMinGapSec ||
                StyleReloadPolicy.shouldReload(currentStyleKey, desiredKey, lastStyleReloadSec, nowSec)
            )

        if (needsFullReload) {
            loadStyleNow(force = false)
        } else {
            // Смена driveMode / drive3d / carMode — живой мутатор без перезагрузки стиля!
            val st = style
            val ctx = appContext
            if (st != null && ctx != null && st.isFullyLoaded && (
                    prev.driveMode != config.driveMode ||
                        prev.drive3d != config.drive3d ||
                        prev.carMode != config.carMode ||
                        prev.showBuildings3d != config.showBuildings3d
                    )
            ) {
                st.getLayer(MapIds.BASE_BUILDING_3D)?.setProperties(
                    PropertyFactory.visibility(if (config.showBuildings3d) Property.VISIBLE else Property.NONE),
                )
                driveAsphalt.update(
                    context = ctx,
                    style = st,
                    active = config.driveMode,
                    isDark = config.isDark,
                    drive3d = config.drive3d,
                    carMode = config.carMode,
                )
            }
        }
    }

    fun setStyleConfig(
        isDark: Boolean,
        driveMode: Boolean = styleConfig.driveMode,
        drive3d: Boolean = styleConfig.drive3d,
        showBuildings3d: Boolean = styleConfig.showBuildings3d,
        showHouses: Boolean = styleConfig.showHouses,
        showPlaces: Boolean = styleConfig.showPlaces,
        labelLanguage: String = styleConfig.labelLanguage,
        release: TileRelease? = styleConfig.release,
        useSeedOnly: Boolean = styleConfig.useSeedOnly,
        offlineOmtFile: File? = styleConfig.offlineOmtFile,
        offlineMvtFile: File? = styleConfig.offlineMvtFile,
    ) {
        setStyleConfig(
            MapStyleConfig(
                isDark = isDark,
                driveMode = driveMode,
                drive3d = drive3d,
                carMode = styleConfig.carMode,
                showBuildings3d = showBuildings3d,
                showHouses = showHouses,
                showPlaces = showPlaces,
                labelLanguage = labelLanguage,
                release = release,
                useSeedOnly = useSeedOnly,
                offlineOmtFile = offlineOmtFile,
                offlineMvtFile = offlineMvtFile,
            ),
        )
    }

    // --- Обновления живых данных карты ---

    fun setCameras(
        cameras: List<Camera>,
        alertCameraId: Int? = null,
        pathCameraIds: Set<Int> = emptySet(),
        cameraLimits: Map<Int, Int> = emptyMap(),
    ) {
        cachedCameras = cameras
        cachedAlertCameraId = alertCameraId
        cachedPathCameraIds = pathCameraIds
        cachedCameraLimits = cameraLimits
        style?.takeIf { it.isFullyLoaded }?.let { st ->
            routeLayers.updateCameras(st, cameras, alertCameraId, pathCameraIds, cameraLimits, styleConfig.isDark)
        }
    }

    fun setActiveRoute(
        coords: List<GeoPoint>,
        progressMeters: Double = 0.0,
        maneuverAlongMeters: Double? = null,
        routeTrafficEdges: List<TrafficEdge> = emptyList(),
    ) {
        cachedRouteCoords = coords
        cachedRouteProgress = progressMeters
        cachedManeuverAlong = maneuverAlongMeters
        cachedRouteTraffic = routeTrafficEdges
        style?.takeIf { it.isFullyLoaded }?.let { st ->
            routeLayers.updateActiveRoute(
                style = st,
                coords = coords,
                progressMeters = progressMeters,
                maneuverAlongMeters = maneuverAlongMeters,
                routeTrafficEdges = routeTrafficEdges,
                isDark = styleConfig.isDark || (styleConfig.driveMode && !styleConfig.drive3d),
                zoom = _cameraPosition.value.zoom,
            )
        }
    }

    fun clearRoute() {
        cachedRouteCoords = emptyList()
        cachedRouteProgress = 0.0
        cachedManeuverAlong = null
        cachedRouteTraffic = emptyList()
        style?.takeIf { it.isFullyLoaded }?.let { st ->
            routeLayers.clearActiveRoute(st)
        }
    }

    fun setAlternativeRoutes(alternatives: List<AlternativeRoute>) {
        cachedAlternatives = alternatives
        style?.takeIf { it.isFullyLoaded }?.let { st ->
            routeLayers.updateAlternativeRoutes(st, alternatives)
        }
    }

    fun setTraffic(live: TrafficSnapshot?, usual: TrafficSnapshot? = null) {
        cachedLiveTraffic = live
        cachedUsualTraffic = usual
        style?.takeIf { it.isFullyLoaded }?.let { st ->
            routeLayers.updateTraffic(st, live, usual)
        }
    }

    fun setCameraZone(
        center: GeoPoint?,
        bearingDeg: Double?,
        lengthMeters: Double = AppConfig.PASS_ZONE_METERS,
        coneHalfAngleDeg: Double? = null,
    ) {
        cachedCameraZoneCenter = center
        cachedCameraZoneBearing = bearingDeg
        cachedCameraZoneLength = lengthMeters
        cachedCameraZoneConeHalfAngle = coneHalfAngleDeg
        style?.takeIf { it.isFullyLoaded }?.let { st ->
            routeLayers.updateCameraZone(st, center, bearingDeg, lengthMeters, coneHalfAngleDeg)
        }
    }

    fun setTripodZones(hotspots: List<TripodHotspot>) {
        cachedTripodHotspots = hotspots
        style?.takeIf { it.isFullyLoaded }?.let { st ->
            routeLayers.updateTripodZones(st, hotspots)
        }
    }

    fun setDestination(point: GeoPoint?) {
        cachedDestination = point
        style?.takeIf { it.isFullyLoaded }?.let { st ->
            routeLayers.updateDestination(st, point)
        }
    }

    fun setParkedCar(point: GeoPoint?) {
        cachedParkedCar = point
        style?.takeIf { it.isFullyLoaded }?.let { st ->
            routeLayers.updateParkedCar(st, point)
        }
    }

    fun setCngStations(stations: List<CngStationDto>) {
        cachedCngStations = stations
        style?.takeIf { it.isFullyLoaded }?.let { st ->
            routeLayers.updateCngStations(st, stations)
        }
    }

    fun setPois(pois: List<MapPoiMarker>) {
        cachedPois = pois
        style?.takeIf { it.isFullyLoaded }?.let { st ->
            routeLayers.updatePois(st, pois)
        }
    }

    fun setUserPosition(point: GeoPoint?, bearingDeg: Double, accuracyMeters: Double = 0.0) {
        cachedUserPoint = point
        cachedUserBearing = bearingDeg
        cachedUserAccuracyMeters = accuracyMeters
        val st = style?.takeIf { it.isFullyLoaded } ?: return
        val accPx = computeAccuracyPx(point, accuracyMeters)
        routeLayers.updateUserPosition(st, point, bearingDeg, accPx, cachedCursorStyle)
    }

    fun setCursorStyle(cursorStyle: CursorStyle) {
        cachedCursorStyle = cursorStyle
        val st = style?.takeIf { it.isFullyLoaded } ?: return
        val accPx = computeAccuracyPx(cachedUserPoint, cachedUserAccuracyMeters)
        routeLayers.updateUserPosition(st, cachedUserPoint, cachedUserBearing, accPx, cursorStyle)
    }

    // --- Внутренняя загрузка стиля и обработка тапов ---

    private fun loadStyleNow(force: Boolean) {
        val ctx = appContext ?: return
        val m = map ?: return
        val cfg = styleConfig
        val key = cfg.styleReloadKey()
        if (!force && key == currentStyleKey) return

        currentStyleKey = key
        lastStyleReloadSec = System.nanoTime() / 1_000_000_000.0
        _isStyleLoaded.value = false

        val styleJson = EngineModernStyle.buildStyleJson(
            context = ctx,
            isDark = cfg.isDark,
            labelLanguage = cfg.labelLanguage,
            release = cfg.release,
            useSeedOnly = cfg.useSeedOnly,
            offlineOmtFile = cfg.offlineOmtFile,
            offlineMvtFile = cfg.offlineMvtFile,
            showHouses = cfg.showHouses,
            showBuildings3d = cfg.showBuildings3d,
            showPlaces = cfg.showPlaces,
            driving = false,
        )

        m.setStyle(Style.Builder().fromJson(styleJson)) { loadedStyle ->
            style = loadedStyle
            driveAsphalt.styleLoaded()
            routeLayers.styleLoaded()

            EngineRuntimeIcons.registerAll(ctx, loadedStyle, isDark = cfg.isDark)
            EngineModernStyle.setupLiveSourcesAndLayers(
                style = loadedStyle,
                isDark = cfg.isDark,
                showBuildings3d = cfg.showBuildings3d,
            )
            driveAsphalt.update(
                context = ctx,
                style = loadedStyle,
                active = cfg.driveMode,
                isDark = cfg.isDark,
                drive3d = cfg.drive3d,
                carMode = cfg.carMode,
            )
            reapplyAllCachedLayers(loadedStyle)
            _isStyleLoaded.value = true
        }
    }

    private fun reapplyAllCachedLayers(st: Style) {
        val cfg = styleConfig
        routeLayers.updateTraffic(st, cachedLiveTraffic, cachedUsualTraffic)
        routeLayers.updateCameraZone(
            st,
            cachedCameraZoneCenter,
            cachedCameraZoneBearing,
            cachedCameraZoneLength,
            cachedCameraZoneConeHalfAngle,
        )
        routeLayers.updateTripodZones(st, cachedTripodHotspots)
        routeLayers.updateAlternativeRoutes(st, cachedAlternatives)
        if (cachedRouteCoords.size >= 2) {
            routeLayers.updateActiveRoute(
                style = st,
                coords = cachedRouteCoords,
                progressMeters = cachedRouteProgress,
                maneuverAlongMeters = cachedManeuverAlong,
                routeTrafficEdges = cachedRouteTraffic,
                isDark = cfg.isDark || (cfg.driveMode && !cfg.drive3d),
                zoom = _cameraPosition.value.zoom,
            )
        }
        routeLayers.updateCameras(
            st,
            cachedCameras,
            cachedAlertCameraId,
            cachedPathCameraIds,
            cachedCameraLimits,
            cfg.isDark,
        )
        routeLayers.updateDestination(st, cachedDestination)
        routeLayers.updateParkedCar(st, cachedParkedCar)
        routeLayers.updateCngStations(st, cachedCngStations)
        routeLayers.updatePois(st, cachedPois)
        val accPx = computeAccuracyPx(cachedUserPoint, cachedUserAccuracyMeters)
        routeLayers.updateUserPosition(st, cachedUserPoint, cachedUserBearing, accPx, cachedCursorStyle)
    }

    private fun computeAccuracyPx(point: GeoPoint?, accuracyMeters: Double): Double {
        if (point == null || accuracyMeters <= 0.0 || !accuracyMeters.isFinite()) return 0.0
        val m = map ?: return 0.0
        val mpp = m.projection.getMetersPerPixelAtLatitude(point.lat)
        if (mpp <= 0.0 || !mpp.isFinite()) return 0.0
        return (accuracyMeters / mpp).coerceIn(0.0, MAX_ACCURACY_HALO_PX)
    }

    private fun resolveTap(m: MapLibreMap, context: Context, latLng: LatLng): MapTapResult {
        val geo = GeoPoint(latLng.latitude, latLng.longitude)
        val screenPt = m.projection.toScreenLocation(latLng)
        // Область нажатия 48dp x 48dp (радиус 24dp) — стандарт доступности RadarMap
        val hitHalfPx = TAP_HIT_RADIUS_DP * context.resources.displayMetrics.density
        val hitBox = RectF(
            screenPt.x - hitHalfPx,
            screenPt.y - hitHalfPx,
            screenPt.x + hitHalfPx,
            screenPt.y + hitHalfPx,
        )

        val camFeatures = m.queryRenderedFeatures(hitBox, MapIds.LAYER_CAMERA_ICONS, MapIds.LAYER_CAMERA_DOTS)
        val camId = camFeatures.firstOrNull()?.getNumberProperty("id")?.toInt()
        if (camId != null) {
            return MapTapResult.CameraTap(camId, geo)
        }

        val altFeatures = m.queryRenderedFeatures(hitBox, MapIds.LAYER_ROUTE_ALT_LINE)
        val altId = altFeatures.firstOrNull()?.getNumberProperty("id")?.toInt()
        if (altId != null) {
            return MapTapResult.AltRouteTap(altId, geo)
        }

        return MapTapResult.MapPointTap(geo)
    }

    private fun publishCameraSnapshot(m: MapLibreMap) {
        val pos = m.cameraPosition
        val target = pos.target
        _cameraPosition.value = MapCameraSnapshot(
            center = if (target != null) GeoPoint(target.latitude, target.longitude) else AppConfig.MAP_FALLBACK_CENTER,
            zoom = pos.zoom,
            bearing = pos.bearing,
            pitch = pos.tilt,
        )
    }

    companion object {
        private const val MIN_ZOOM = 3.0
        private const val ENGINE_MAX_ZOOM = 19.5
        private const val DEFAULT_FOLLOW_DURATION_MS = 950
        private const val DEFAULT_TRANSITION_MS = 450
        private const val ZOOM_STEP_DURATION_MS = 280
        private const val FIT_BOUNDS_DURATION_MS = 600
        private const val DEFAULT_CAR_ANCHOR_Y = 0.70f
        private const val TAP_HIT_RADIUS_DP = 24f
        private const val MAX_ACCURACY_HALO_PX = 96.0
    }
}

/**
 * Основной Compose-компонент карты RadarMap на MapLibre Native (`textureMode = true`).
 *
 * - Безопасно инициализирует [MapLibre.getInstance] и [EngineTileGuard.install] ДО создания [MapView].
 * - Привязывает жизненный цикл Android (`onStart`, `onResume`, `onPause`, `onStop`, `onDestroy`, `onLowMemory`).
 * - Поверх карты рисует [HorizonHazeOverlay] и [CompassRingOverlay].
 */
@Composable
fun RadarMapView(
    controller: RadarMapController,
    modifier: Modifier = Modifier,
    tileReleaseStore: TileReleaseStore? = null,
    initialCenter: GeoPoint = AppConfig.MAP_FALLBACK_CENTER,
    initialZoom: Double = 13.0,
    isDark: Boolean = false,
    drive3d: Boolean = false,
    showCompassRing: Boolean = false,
    showHorizonHaze: Boolean = true,
    onTap: (MapTapResult) -> Unit = {},
    onLongPress: (GeoPoint) -> Unit = {},
    onUserGesture: () -> Unit = {},
    onMapReady: (RadarMapController) -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val onTapState = rememberUpdatedState(onTap)
    val onLongPressState = rememberUpdatedState(onLongPress)
    val onUserGestureState = rememberUpdatedState(onUserGesture)
    val onMapReadyState = rememberUpdatedState(onMapReady)

    val mapView = remember(context) {
        val appCtx = context.applicationContext
        if (!MapLibre.hasInstance()) {
            MapLibre.getInstance(appCtx)
        }
        if (tileReleaseStore != null) {
            EngineTileGuard.install(appCtx, tileReleaseStore)
        } else {
            EngineTileGuard.configureCacheOnce(appCtx)
        }
        // textureMode(true) исключает рассинхрон кадров SurfaceView с Compose-оверлеями
        val options = MapLibreMapOptions.createFromAttributes(context).textureMode(true)
        MapView(context, options).apply {
            onCreate(null)
            getMapAsync { mapLibreMap ->
                controller.attach(
                    context = context,
                    view = this,
                    mapLibreMap = mapLibreMap,
                    initialCenter = initialCenter,
                    initialZoom = initialZoom,
                    initialIsDark = isDark,
                    initialDrive3d = drive3d,
                    onTap = { onTapState.value },
                    onLongPress = { onLongPressState.value },
                    onUserGesture = { onUserGestureState.value },
                )
                onMapReadyState.value(controller)
            }
        }
    }

    DisposableEffect(lifecycleOwner, mapView) {
        var started = false
        var resumed = false
        var destroyed = false

        val observer = LifecycleEventObserver { _, event ->
            if (destroyed) return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_START -> {
                    if (!started) {
                        mapView.onStart()
                        started = true
                    }
                }
                Lifecycle.Event.ON_RESUME -> {
                    if (!started) {
                        mapView.onStart()
                        started = true
                    }
                    if (!resumed) {
                        mapView.onResume()
                        resumed = true
                    }
                }
                Lifecycle.Event.ON_PAUSE -> {
                    if (resumed) {
                        mapView.onPause()
                        resumed = false
                    }
                }
                Lifecycle.Event.ON_STOP -> {
                    if (resumed) {
                        mapView.onPause()
                        resumed = false
                    }
                    if (started) {
                        mapView.onStop()
                        started = false
                    }
                }
                Lifecycle.Event.ON_DESTROY -> {
                    if (resumed) {
                        mapView.onPause()
                        resumed = false
                    }
                    if (started) {
                        mapView.onStop()
                        started = false
                    }
                    controller.detach()
                    mapView.onDestroy()
                    destroyed = true
                }
                else -> Unit
            }
        }

        val memCallbacks = object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            override fun onLowMemory() {
                if (!destroyed) mapView.onLowMemory()
            }

            override fun onTrimMemory(level: Int) {
                if (!destroyed && level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
                    mapView.onLowMemory()
                }
            }
        }

        val appCtx = context.applicationContext
        lifecycleOwner.lifecycle.addObserver(observer)
        appCtx.registerComponentCallbacks(memCallbacks)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            appCtx.unregisterComponentCallbacks(memCallbacks)
            if (!destroyed) {
                if (resumed) mapView.onPause()
                if (started) mapView.onStop()
                controller.detach()
                mapView.onDestroy()
                destroyed = true
            }
        }
    }

    val cam by controller.cameraPosition.collectAsState()
    val following by controller.isFollowing.collectAsState()
    val anchorY by controller.carAnchorYFraction.collectAsState()

    Box(modifier = modifier) {
        AndroidView(
            factory = { mapView },
            modifier = Modifier.fillMaxSize(),
        )

        if (showHorizonHaze) {
            HorizonHazeOverlay(
                pitchDegrees = cam.pitch,
                isDark = isDark,
                drive3d = drive3d,
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter),
            )
        }

        if (showCompassRing && following) {
            CompassRingOverlay(
                mapBearingDegrees = cam.bearing,
                pitchDegrees = cam.pitch,
                carAnchorYFraction = anchorY,
                isDark = isDark,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/**
 * Перспективное кольцо компаса N / E / S / W вокруг машины в поездке (зеркало `CompassRing.swift`).
 * Север выделен синим акцентом палитры А (красный на карте — только камеры!).
 */
@Composable
fun CompassRingOverlay(
    mapBearingDegrees: Double,
    pitchDegrees: Double,
    carAnchorYFraction: Float = 0.70f,
    radiusDp: Dp = 56.dp,
    isDark: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val radiusPx = with(density) { radiusDp.toPx() }
    val ringStrokePx = with(density) { 1.25.dp.toPx() }
    val textSizePx = with(density) { 11.dp.toPx() }

    val northPaint = remember(textSizePx, isDark) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) 0xFF5FA2FF.toInt() else 0xFF0B62D0.toInt()
            textSize = textSizePx
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setShadowLayer(2f, 0f, 1f, if (isDark) 0xCC000000.toInt() else 0xCCFFFFFF.toInt())
        }
    }
    val cardinalPaint = remember(textSizePx, isDark) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) 0xB8E3E7ED.toInt() else 0xB83D4652.toInt()
            textSize = textSizePx * 0.92f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setShadowLayer(2f, 0f, 1f, if (isDark) 0xCC000000.toInt() else 0xCCFFFFFF.toInt())
        }
    }
    val ringColor = if (isDark) Color(0x40FFFFFF) else Color(0x380B62D0)

    Canvas(modifier = modifier) {
        val cx = size.width * 0.5f
        val cy = size.height * carAnchorYFraction.coerceIn(0.45f, 0.88f)
        val clampedPitchRad = Math.toRadians(pitchDegrees.coerceIn(0.0, 80.0))
        val squash = cos(clampedPitchRad).toFloat().coerceAtLeast(0.28f)
        val rx = radiusPx
        val ry = radiusPx * squash

        drawOval(
            color = ringColor,
            topLeft = Offset(cx - rx, cy - ry),
            size = Size(rx * 2f, ry * 2f),
            style = Stroke(width = ringStrokePx),
        )

        val marks = arrayOf(
            "N" to 0.0,
            "E" to 90.0,
            "S" to 180.0,
            "W" to 270.0,
        )
        val labelRx = rx + textSizePx * 0.85f
        val labelRy = ry + textSizePx * 0.85f * squash
        val native = drawContext.canvas.nativeCanvas

        for ((label, bearing) in marks) {
            val angleRad = Math.toRadians(bearing - mapBearingDegrees)
            val x = cx + labelRx * sin(angleRad).toFloat()
            val y = cy - labelRy * cos(angleRad).toFloat()
            val paint = if (bearing == 0.0) northPaint else cardinalPaint
            val baselineOffset = -(paint.descent() + paint.ascent()) * 0.5f
            native.drawText(label, x, y + baselineOffset, paint)
        }
    }
}

/**
 * Мягкая воздушная дымка у верхнего края наклонной 3D-карты (зеркало `HorizonHaze.swift`).
 * На плоской карте (`pitch <= 18°`) полностью прозрачна и ничего не рисует.
 */
@Composable
fun HorizonHazeOverlay(
    pitchDegrees: Double,
    isDark: Boolean,
    drive3d: Boolean = false,
    modifier: Modifier = Modifier,
) {
    if (pitchDegrees <= HAZE_START_PITCH) return
    val t = ((pitchDegrees - HAZE_START_PITCH) / (HAZE_FULL_PITCH - HAZE_START_PITCH)).coerceIn(0.0, 1.0)
    val eased = (t * t * (3.0 - 2.0 * t)).toFloat()
    if (eased <= 0.01f) return

    val heightShare = (HAZE_MIN_HEIGHT_SHARE + (HAZE_MAX_HEIGHT_SHARE - HAZE_MIN_HEIGHT_SHARE) * eased).toFloat()
    val stops = remember(isDark, drive3d, eased) {
        if (!isDark) {
            if (drive3d) {
                arrayOf(
                    0.00f to Color(0xFFDCE6F2).copy(alpha = HAZE_TOP_ALPHA * eased),
                    0.35f to Color(0xFFE4E9ED).copy(alpha = 0.50f * eased),
                    0.70f to Color(0xFFECECE9).copy(alpha = 0.14f * eased),
                    1.00f to Color(0xFFEFEDE8).copy(alpha = 0f),
                )
            } else {
                arrayOf(
                    0.00f to Color(0xFFDCE6F2).copy(alpha = HAZE_TOP_ALPHA * eased),
                    0.35f to Color(0xFFE4EBF4).copy(alpha = 0.50f * eased),
                    0.70f to Color(0xFFEEF2F7).copy(alpha = 0.14f * eased),
                    1.00f to Color(0xFFF2F4F7).copy(alpha = 0f),
                )
            }
        } else {
            if (drive3d) {
                arrayOf(
                    0.00f to Color(0xFF0A0F18).copy(alpha = HAZE_TOP_ALPHA * eased),
                    0.30f to Color(0xFF1A2436).copy(alpha = 0.55f * eased),
                    0.62f to Color(0xFF151B26).copy(alpha = 0.16f * eased),
                    1.00f to Color(0xFF0F1215).copy(alpha = 0f),
                )
            } else {
                arrayOf(
                    0.00f to Color(0xFF0A0F18).copy(alpha = HAZE_TOP_ALPHA * eased),
                    0.30f to Color(0xFF1A2436).copy(alpha = 0.55f * eased),
                    0.62f to Color(0xFF182030).copy(alpha = 0.16f * eased),
                    1.00f to Color(0xFF16181C).copy(alpha = 0f),
                )
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxHeight(heightShare)
            .background(Brush.verticalGradient(colorStops = stops)),
    )
}

private const val HAZE_START_PITCH = 18.0
private const val HAZE_FULL_PITCH = 52.0
private const val HAZE_MIN_HEIGHT_SHARE = 0.14
private const val HAZE_MAX_HEIGHT_SHARE = 0.26
private const val HAZE_TOP_ALPHA = 0.85f
