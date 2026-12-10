package uz.radarmap.auto

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Presentation
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.os.Bundle
import android.text.TextPaint
import android.text.TextUtils
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import uz.radarmap.data.AppSettingsState
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSpace
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.ArrivalClock
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CameraZonePolicy
import uz.radarmap.domain.CngStationDto
import uz.radarmap.domain.DriveCamera
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.RouteCut
import uz.radarmap.domain.RouteHeading
import uz.radarmap.domain.RouteProjection
import uz.radarmap.domain.StyleReloadPolicy
import uz.radarmap.domain.TileRelease
import uz.radarmap.domain.TrafficSnapshot
import uz.radarmap.domain.TripRecord
import uz.radarmap.domain.TripodHotspot
import uz.radarmap.location.LiveAlertState
import uz.radarmap.location.LiveRouteState
import uz.radarmap.location.LiveTelemetry
import uz.radarmap.location.LiveTripState
import uz.radarmap.location.PerformanceMode
import uz.radarmap.map.AlternativeRoute
import uz.radarmap.map.CameraMotionPolicy
import uz.radarmap.map.CursorStyle as MapCursorStyle
import uz.radarmap.map.EngineDriveAsphalt
import uz.radarmap.map.EngineModernStyle
import uz.radarmap.map.EngineRouteLayers
import uz.radarmap.map.EngineRuntimeIcons
import uz.radarmap.map.EngineTileGuard
import uz.radarmap.map.MapIds
import uz.radarmap.map.MapStyleConfig
import uz.radarmap.network.ApiClient
import uz.radarmap.network.NetworkMonitor
import uz.radarmap.network.OfflineRegionService
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Рендерер живой векторной карты MapLibre на `SurfaceContainer` Android Auto.
 *
 * Основной путь: `VirtualDisplay("RadarMapCar", ...)` + `Presentation` с настоящим `MapView`
 * (`textureMode = true`), полными слоями (`EngineModernStyle`, `EngineDriveAsphalt(carMode = true)`,
 * `EngineRouteLayers`, `EngineRuntimeIcons`), линейным слежением `easeCamera(..., false)` по
 * `DriveCamera.Screen.CAR`, реакцией на Coolwalk `visibleArea`/`stableArea`, жестами Android Auto
 * и компактной плашкой «скорость + лимит» строго внутри правого нижнего угла `stableArea`.
 *
 * Резервный путь: безопасная Canvas-отрисовка напрямую на `Surface`, если на нестандартном
 * головном устройстве не удалось поднять `VirtualDisplay` или EGL/MapLibre.
 */
class CarSurfaceRenderer(
    private val carContext: CarContext,
    private val lifecycle: Lifecycle,
    private val env: CarEnvironmentAccess?,
) : SurfaceCallback, DefaultLifecycleObserver {

    private val appContext: Context = carContext.applicationContext
    private val driveAsphalt = EngineDriveAsphalt()
    private val routeLayers = EngineRouteLayers()
    private val driveDirector = DriveCamera.Director()

    private val fallbackOfflineRegionService: OfflineRegionService by lazy {
        OfflineRegionService(appContext, ApiClient(baseUrl = AppConfig.SYNC_BASE_URL))
    }
    private val fallbackNetworkMonitor: NetworkMonitor by lazy {
        NetworkMonitor(appContext)
    }
    private var ownsFallbackNetworkMonitor: Boolean = false
    private var latestIsOnline: Boolean = true
    private var latestTileServerDown: Boolean = false
    private var latestOfflineFiles: Pair<File, File?>? = null

    private val _isFollowing = MutableStateFlow(true)
    val isFollowing: StateFlow<Boolean> = _isFollowing.asStateFlow()

    private var surface: Surface? = null
    private var surfaceWidth: Int = 0
    private var surfaceHeight: Int = 0
    private var surfaceDpi: Int = DisplayMetrics.DENSITY_DEFAULT

    private var visibleArea: Rect = Rect()
    private var stableArea: Rect = Rect()
    private var isInPanMode: Boolean = false
    private var isInRouteOverview: Boolean = false

    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: CarMapPresentation? = null
    private var mapView: MapView? = null
    private var mapLibreMap: MapLibreMap? = null
    private var mapStyle: Style? = null
    private var hudOverlayView: CarHudOverlayView? = null
    private var useFallbackCanvas: Boolean = false

    private var currentStyleKey: String? = null
    private var lastStyleReloadSec: Double = Double.NEGATIVE_INFINITY
    private var styleConfig: MapStyleConfig = MapStyleConfig(carMode = true, driveMode = true)
    private var styleLoadedOnce: Boolean = false

    // Текущая улица под курсором (только при свободной езде без маршрута, §4.2–4.3)
    private var currentStreetName: String? = null
    private var lastStreetProbeMs: Long = 0L
    private var lastStreetProbeCoord: GeoPoint? = null
    private var shownArrivalEpochSec: Double? = null
    private var lastArrivalRouteId: String? = null

    // Последние снимки состояния для мгновенного восстановления и резервного Canvas
    private var latestTelemetry: LiveTelemetry = LiveTelemetry()
    private var latestAlert: LiveAlertState = LiveAlertState()
    private var latestTrip: LiveTripState = LiveTripState()
    private var latestRoute: LiveRouteState = LiveRouteState()
    private var latestSettings: AppSettingsState = AppSettingsState()
    private var latestCameras: List<Camera> = emptyList()
    private var latestLiveLookRevision: Int = 0
    private var latestFamiliarCameraIds: Set<Int> = emptySet()
    private var latestTripHistory: List<TripRecord> = emptyList()
    private var latestRouteCameraZones: List<CameraZonePolicy.RouteZone> = emptyList()
    private var routeZonesRouteId: String? = null
    private var routeZonesCamerasRef: List<Camera>? = null
    private var latestTraffic: TrafficSnapshot? = null
    private var latestCng: List<CngStationDto> = emptyList()
    private var latestHotspots: List<TripodHotspot> = emptyList()
    private var latestRelease: TileRelease? = null
    private var latestThermalReduced: Boolean = false
    private var latestQuantizedCourseDeg: Double? = null
    private var latestAlertCameraLimit: Int? = null

    private val collectorJobs = ArrayList<Job>()
    private var styleLoadJob: Job? = null
    private var pendingStyleReloadJob: Job? = null
    private var asphaltDiffJob: Job? = null
    private var cameraBuildJob: Job? = null
    private var routeZoneBuildJob: Job? = null
    private var familiarBuildJob: Job? = null
    private var trafficBuildJob: Job? = null
    private var cursorLoadJob: Job? = null
    private val cameraBuildGen = AtomicLong(0L)
    private val routeZoneBuildGen = AtomicLong(0L)
    private val trafficBuildGen = AtomicLong(0L)
    private var cachedCameraSnapshot: EngineRouteLayers.CameraFeatureSnapshot? = null
    private var lastFallbackDrawMs: Long = 0L

    // Синхронный glide курсора и состояние мёртвой зоны камеры слежения
    private var displayedUserPoint: GeoPoint? = null
    private var displayedUserBearing: Double = 0.0
    private var displayedUserAccuracyMeters: Double? = null
    private var puckGlideAnimator: ValueAnimator? = null
    private var loadingCursorStyle: MapCursorStyle? = null

    private var cameraPlaced: Boolean = false
    private var lastFollowElapsedMs: Long? = null
    private var lastCamPoint: GeoPoint? = null
    private var lastCamBearing: Double = 0.0
    private var lastCamZoom: Double = 0.0
    private var lastCamPitch: Double = 0.0
    private var lastCamAnchorY: Double = 0.72
    private var hasEverHadCourse: Boolean = false

    // Переиспользуемые примитивы резервного Canvas-рендерера (0 аллокаций в кадре)
    private val fallbackHudPainter = CarHudPainter()
    private val fallbackGridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2f }
    private val fallbackRoutePath = Path()
    private val fallbackRoutePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 14f
    }
    private val fallbackCamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val fallbackPuckPath = Path()
    private val fallbackPuckFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = CarIconFactory.COLOR_ACCENT_DAY
    }
    private val fallbackPuckStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.WHITE
    }

    // ==================== SurfaceCallback ====================

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        val incomingSurface = surfaceContainer.surface
        val w = surfaceContainer.width
        val h = surfaceContainer.height
        val dpi = surfaceContainer.dpi.takeIf { it > 0 } ?: DisplayMetrics.DENSITY_DEFAULT
        if (incomingSurface == null || w <= 0 || h <= 0) {
            Log.w(TAG, "onSurfaceAvailable ignored: invalid surface ${w}x${h}")
            return
        }

        teardownSurfaceOnly()

        surface = incomingSurface
        surfaceWidth = w
        surfaceHeight = h
        surfaceDpi = dpi
        if (visibleArea.isEmpty) visibleArea = Rect(0, 0, w, h)
        if (stableArea.isEmpty) stableArea = Rect(0, 0, w, h)

        snapshotInitialState()
        startCollectorsIfNeeded()

        val mounted = mountMapLibrePresentation(incomingSurface, w, h, dpi)
        useFallbackCanvas = !mounted
        if (useFallbackCanvas) {
            renderFallbackCanvas(force = true)
        }
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        if (visibleArea.width() <= 0 || visibleArea.height() <= 0) return
        this.visibleArea = Rect(visibleArea)
        applyMapPadding()
        lastCamPoint = null
        hudOverlayView?.updateSafeArea(effectiveStableArea())
        if (useFallbackCanvas) renderFallbackCanvas(force = true)
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        if (stableArea.width() <= 0 || stableArea.height() <= 0) return
        this.stableArea = Rect(stableArea)
        hudOverlayView?.updateSafeArea(effectiveStableArea())
        if (useFallbackCanvas) renderFallbackCanvas(force = true)
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        stopCollectors()
        teardownSurfaceOnly()
    }

    override fun onScroll(distanceX: Float, distanceY: Float) {
        breakFollowMode()
        val m = mapLibreMap ?: run {
            if (useFallbackCanvas) renderFallbackCanvas(force = true)
            return
        }
        val anchorX = visibleArea.exactCenterX().takeIf { !visibleArea.isEmpty } ?: (surfaceWidth * 0.5f)
        val anchorY = visibleArea.exactCenterY().takeIf { !visibleArea.isEmpty } ?: (surfaceHeight * 0.5f)
        val nextLatLng = runCatching {
            m.projection.fromScreenLocation(PointF(anchorX + distanceX, anchorY + distanceY))
        }.getOrNull() ?: return
        m.moveCamera(CameraUpdateFactory.newLatLng(nextLatLng))
    }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        if (!scaleFactor.isFinite() || scaleFactor <= 0f) return
        breakFollowMode()
        val m = mapLibreMap ?: return
        val cur = m.cameraPosition
        val deltaZoom = ln(scaleFactor.toDouble()) / ln(2.0)
        val nextZoom = (cur.zoom + deltaZoom).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val focal = runCatching {
            m.projection.fromScreenLocation(PointF(focusX, focusY))
        }.getOrNull()
        val builder = CameraPosition.Builder(cur).zoom(nextZoom)
        if (focal != null && scaleFactor > 1.05f && focusX > 0f && focusY > 0f) {
            // Плавно подтягиваем центр к точке двойного тапа/щипка
            val curTarget = cur.target
            if (curTarget != null) {
                val blend = ((scaleFactor - 1f) * 0.25f).coerceIn(0f, 0.35f).toDouble()
                val lat = curTarget.latitude + (focal.latitude - curTarget.latitude) * blend
                val lon = curTarget.longitude + (focal.longitude - curTarget.longitude) * blend
                builder.target(LatLng(lat, lon))
            }
        }
        m.moveCamera(CameraUpdateFactory.newCameraPosition(builder.build()))
    }

    override fun onFling(velocityX: Float, velocityY: Float) {
        breakFollowMode()
        val m = mapLibreMap ?: return
        val maxShiftX = surfaceWidth * 0.45f
        val maxShiftY = surfaceHeight * 0.45f
        val dx = (-velocityX * FLING_TIME_SECONDS).coerceIn(-maxShiftX, maxShiftX)
        val dy = (-velocityY * FLING_TIME_SECONDS).coerceIn(-maxShiftY, maxShiftY)
        val anchorX = visibleArea.exactCenterX().takeIf { !visibleArea.isEmpty } ?: (surfaceWidth * 0.5f)
        val anchorY = visibleArea.exactCenterY().takeIf { !visibleArea.isEmpty } ?: (surfaceHeight * 0.5f)
        val target = runCatching {
            m.projection.fromScreenLocation(PointF(anchorX + dx, anchorY + dy))
        }.getOrNull() ?: return
        m.easeCamera(CameraUpdateFactory.newLatLng(target), FLING_DURATION_MS, false)
    }

    override fun onClick(x: Float, y: Float) {
        val m = mapLibreMap
        if (m != null) {
            val hitHalfPx = TAP_HIT_RADIUS_DP * (surfaceDpi.toFloat() / DisplayMetrics.DENSITY_DEFAULT)
            val hitBox = RectF(x - hitHalfPx, y - hitHalfPx, x + hitHalfPx, y + hitHalfPx)
            val features = runCatching {
                m.queryRenderedFeatures(hitBox, MapIds.LAYER_CAMERA_ICONS, MapIds.LAYER_CAMERA_DOTS)
            }.getOrNull().orEmpty()
            val camId = features.firstOrNull()?.getNumberProperty("id")?.toInt()
            if (camId != null) {
                val cam = latestCameras.firstOrNull { it.id == camId }
                if (cam != null) {
                    val lang = CarUiSupport.languageCode(latestSettings)
                    val title = RadarFormatting.cameraTypeTitle(cam.kind, lang)
                    val label = if (cam.displayTitle.isNotBlank()) "$title · ${cam.displayTitle}" else title
                    CarToast.makeText(carContext, label, CarToast.LENGTH_SHORT).show()
                    return
                }
            }
        }
        if (!_isFollowing.value && !isInPanMode && !isInRouteOverview) {
            recenter()
        }
    }

    // ==================== Lifecycle ====================

    override fun onStart(owner: LifecycleOwner) {
        mapView?.onStart()
    }

    override fun onResume(owner: LifecycleOwner) {
        mapView?.onResume()
    }

    override fun onPause(owner: LifecycleOwner) {
        stopPositionGlide()
        mapView?.onPause()
    }

    override fun onStop(owner: LifecycleOwner) {
        stopPositionGlide()
        mapView?.onStop()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        stopCollectors()
        teardownSurfaceOnly()
    }

    // ==================== Публичные команды управления картой ====================

    fun onCarConfigurationChanged() {
        syncStyleIfNeeded()
        pushHudStateToOverlay()
        if (useFallbackCanvas) renderFallbackCanvas(force = true)
    }

    fun setPanMode(inPanMode: Boolean) {
        isInPanMode = inPanMode
        if (inPanMode) {
            breakFollowMode()
        }
    }

    fun recenter() {
        stopPositionGlide()
        isInRouteOverview = false
        _isFollowing.value = true
        driveDirector.reset()
        lastFollowElapsedMs = null
        lastCamPoint = null
        val tel = latestTelemetry
        val pt = tel.snappedCoordinate ?: tel.coordinate ?: AppConfig.MAP_FALLBACK_CENTER
        followTelemetryOnMap(tel.copy(snappedCoordinate = pt), durationMsOverride = RECENTER_DURATION_MS)
        if (useFallbackCanvas) renderFallbackCanvas(force = true)
    }

    fun zoomIn() {
        if (_isFollowing.value && !isInPanMode && !isInRouteOverview) {
            driveDirector.stepZoomBias(zoomIn = true)
            lastCamPoint = null
            followTelemetryOnMap(latestTelemetry, durationMsOverride = ZOOM_STEP_DURATION_MS)
            return
        }
        breakFollowMode()
        val m = mapLibreMap ?: return
        val next = min(MAX_ZOOM, m.cameraPosition.zoom + 1.0)
        m.easeCamera(CameraUpdateFactory.zoomTo(next), ZOOM_STEP_DURATION_MS, false)
    }

    fun zoomOut() {
        if (_isFollowing.value && !isInPanMode && !isInRouteOverview) {
            driveDirector.stepZoomBias(zoomIn = false)
            lastCamPoint = null
            followTelemetryOnMap(latestTelemetry, durationMsOverride = ZOOM_STEP_DURATION_MS)
            return
        }
        breakFollowMode()
        val m = mapLibreMap ?: return
        val next = max(MIN_ZOOM, m.cameraPosition.zoom - 1.0)
        m.easeCamera(CameraUpdateFactory.zoomTo(next), ZOOM_STEP_DURATION_MS, false)
    }

    /** Вписывает выбранный маршрут в видимую зону Coolwalk на экране выбора маршрута. */
    fun fitRouteOverview(points: List<GeoPoint>) {
        val valid = points.filter { it.isValid }
        if (valid.isEmpty()) return
        stopPositionGlide()
        isInRouteOverview = true
        _isFollowing.value = false
        driveDirector.reset()
        lastFollowElapsedMs = null
        lastCamPoint = null
        pushHudStateToOverlay()
        val m = mapLibreMap ?: run {
            if (useFallbackCanvas) renderFallbackCanvas(force = true)
            return
        }
        if (valid.size == 1) {
            val pt = valid.first()
            val pos = CameraPosition.Builder()
                .target(LatLng(pt.lat, pt.lon))
                .zoom(15.0)
                .tilt(0.0)
                .bearing(0.0)
                .build()
            m.easeCamera(CameraUpdateFactory.newCameraPosition(pos), OVERVIEW_DURATION_MS, false)
            return
        }
        val builder = LatLngBounds.Builder()
        for (p in valid) builder.include(LatLng(p.lat, p.lon))
        val pad = computeInsetsPx()
        val extra = (OVERVIEW_EXTRA_PADDING_DP * (surfaceDpi.toFloat() / DisplayMetrics.DENSITY_DEFAULT)).roundToInt()
        m.easeCamera(
            CameraUpdateFactory.newLatLngBounds(
                builder.build(),
                pad[0] + extra,
                pad[1] + extra,
                pad[2] + extra,
                pad[3] + extra,
            ),
            OVERVIEW_DURATION_MS,
            false,
        )
    }

    fun exitRouteOverview() {
        if (!isInRouteOverview) return
        isInRouteOverview = false
        pushHudStateToOverlay()
        recenter()
    }

    // ==================== Монтирование VirtualDisplay + MapLibre ====================

    private fun mountMapLibrePresentation(
        targetSurface: Surface,
        width: Int,
        height: Int,
        dpi: Int,
    ): Boolean {
        return try {
            val tileStore = env?.tileReleaseStore
            if (tileStore != null && !EngineTileGuard.isInstalled) {
                EngineTileGuard.registerStore(tileStore)
            }
            EngineTileGuard.ensureInstalled(appContext)
            EngineTileGuard.configureCacheOnce(appContext)

            val displayManager = carContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                ?: return false
            val vd = displayManager.createVirtualDisplay(
                VIRTUAL_DISPLAY_NAME,
                width,
                height,
                dpi,
                targetSurface,
                0,
            ) ?: return false

            val pres = CarMapPresentation(carContext, vd.display)
            pres.show()

            val mv = pres.mapView
            val overlay = pres.hudOverlayView
            overlay.updateSafeArea(effectiveStableArea())

            mv.onCreate(null)
            mv.onStart()
            mv.onResume()

            virtualDisplay = vd
            presentation = pres
            mapView = mv
            hudOverlayView = overlay
            pushHudStateToOverlay()

            mv.getMapAsync { map ->
                if (mapView !== mv) return@getMapAsync
                mapLibreMap = map
                configureMapInstance(map)
                loadStyle(force = true)
            }
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to mount MapLibre VirtualDisplay; falling back to Canvas", t)
            teardownSurfaceOnly()
            false
        }
    }

    private fun configureMapInstance(map: MapLibreMap) {
        map.setMaxPitchPreference(AppConfig.ENGINE_MAP_PITCH_DEGREES)
        map.setMaxZoomPreference(MAX_ZOOM)
        runCatching {
            @Suppress("DEPRECATION")
            map.setPrefetchesTiles(true)
            map.setPrefetchZoomDelta(2)
        }
        map.uiSettings.apply {
            isCompassEnabled = false
            isLogoEnabled = false
            isAttributionEnabled = false
            isTiltGesturesEnabled = false
            isRotateGesturesEnabled = false
            isZoomGesturesEnabled = false
            isScrollGesturesEnabled = false
        }
        mapView?.setMaximumFps(CAR_MAX_FPS)

        val initial = latestTelemetry.snappedCoordinate
            ?: latestTelemetry.coordinate
            ?: AppConfig.MAP_FALLBACK_CENTER
        val pad = computeInsetsPx()
        map.setPadding(pad[0], pad[1], pad[2], pad[3])
        val initTilt = if (latestSettings.drive3DEnabled) AppConfig.DRIVE_FOLLOW_PITCH_DEGREES else 0.0
        val initBearing = latestTelemetry.course.takeIf { it.isFinite() && it >= 0.0 }?.let {
            CameraMotionPolicy.normalizeBearing(it)
        }
        if (initBearing != null) {
            lastCamBearing = initBearing
            displayedUserBearing = initBearing
            hasEverHadCourse = true
        }
        val initPos = CameraPosition.Builder()
            .target(LatLng(initial.lat, initial.lon))
            .zoom(AppConfig.DRIVE_TIER_ZOOM_CAR_FAST)
            .bearing(initBearing ?: 0.0)
            .tilt(initTilt)
            .padding(pad[0].toDouble(), pad[1].toDouble(), pad[2].toDouble(), pad[3].toDouble())
            .build()
        map.moveCamera(CameraUpdateFactory.newCameraPosition(initPos))
    }

    private fun teardownSurfaceOnly() {
        stopPositionGlide()
        cameraPlaced = false
        lastFollowElapsedMs = null
        lastCamPoint = null
        hasEverHadCourse = false
        displayedUserPoint = null
        displayedUserAccuracyMeters = null
        loadingCursorStyle = null
        latestQuantizedCourseDeg = null
        latestAlertCameraLimit = null
        styleLoadJob?.cancel()
        styleLoadJob = null
        pendingStyleReloadJob?.cancel()
        pendingStyleReloadJob = null
        asphaltDiffJob?.cancel()
        asphaltDiffJob = null
        cameraBuildJob?.cancel()
        cameraBuildJob = null
        routeZoneBuildJob?.cancel()
        routeZoneBuildJob = null
        familiarBuildJob?.cancel()
        familiarBuildJob = null
        trafficBuildJob?.cancel()
        trafficBuildJob = null
        cursorLoadJob?.cancel()
        cursorLoadJob = null
        driveDirector.reset()

        mapStyle = null
        mapLibreMap = null
        styleLoadedOnce = false
        currentStyleKey = null

        mapView?.let { mv ->
            runCatching { mv.onPause() }
            runCatching { mv.onStop() }
            runCatching { mv.onDestroy() }
        }
        mapView = null
        hudOverlayView = null

        presentation?.let { pres ->
            runCatching { pres.dismiss() }
        }
        presentation = null

        virtualDisplay?.let { vd ->
            runCatching { vd.release() }
        }
        virtualDisplay = null

        surface = null
        useFallbackCanvas = false
    }

    // ==================== Стиль и синхронизация слоёв ====================

    private fun offlineRegions(): OfflineRegionService =
        env?.offlineRegionService ?: fallbackOfflineRegionService

    private fun activeNetworkMonitor(): NetworkMonitor =
        env?.networkMonitor ?: fallbackNetworkMonitor

    private fun buildDesiredStyleConfig(): MapStyleConfig {
        val isDark = resolveIsDark()
        val s = latestSettings
        val coord = latestTelemetry.snappedCoordinate ?: latestTelemetry.coordinate
        val localFiles = offlineRegions().localPmtilesFiles(coord ?: AppConfig.MAP_FALLBACK_CENTER)
        latestOfflineFiles = localFiles
        val thermalReduced = env?.locationEngine?.deviceHealth?.value
            ?.let { it.performanceMode != PerformanceMode.FULL }
            ?: latestThermalReduced
        latestThermalReduced = thermalReduced
        return MapStyleConfig(
            isDark = isDark,
            driveMode = true,
            drive3d = s.drive3DEnabled,
            carMode = true,
            showBuildings3d = s.buildingsLayerEnabled,
            showHouses = true,
            showPlaces = s.placesLayerEnabled,
            labelLanguage = CarUiSupport.languageCode(s),
            release = latestRelease,
            useSeedOnly = (!latestIsOnline || latestTileServerDown) && localFiles == null,
            offlineOmtFile = localFiles?.first,
            offlineMvtFile = localFiles?.second,
            isOffline = !latestIsOnline,
            thermalReduced = thermalReduced,
        )
    }

    private fun syncStyleIfNeeded() {
        val next = buildDesiredStyleConfig()
        val prev = styleConfig
        styleConfig = next

        val desiredKey = next.styleReloadKey()
        val nowSec = System.nanoTime() / 1_000_000_000.0
        val keyChanged = !styleLoadedOnce || currentStyleKey != desiredKey
        val urgentUpgrade = !styleLoadedOnce ||
            (prev.release == null && next.release != null) ||
            (prev.useSeedOnly && !next.useSeedOnly) ||
            prev.isOffline != next.isOffline ||
            prev.offlineOmtFile != next.offlineOmtFile ||
            prev.offlineMvtFile != next.offlineMvtFile
        val canReloadNow = urgentUpgrade || StyleReloadPolicy.shouldReload(
            currentKey = currentStyleKey,
            desiredKey = desiredKey,
            lastReloadAtSec = lastStyleReloadSec,
            nowSec = nowSec,
        )

        if (keyChanged && canReloadNow) {
            pendingStyleReloadJob?.cancel()
            pendingStyleReloadJob = null
            loadStyle(force = false)
        } else if (keyChanged) {
            val waitMs = ((StyleReloadPolicy.MIN_RELOAD_GAP_SECONDS - (nowSec - lastStyleReloadSec)).coerceAtLeast(0.05) * 1000.0).toLong()
            pendingStyleReloadJob?.cancel()
            pendingStyleReloadJob = lifecycle.coroutineScope.launch(Dispatchers.Main.immediate) {
                delay(waitMs)
                if (styleConfig.styleReloadKey() != currentStyleKey) {
                    loadStyle(force = false)
                }
            }
        } else {
            pendingStyleReloadJob?.cancel()
            pendingStyleReloadJob = null
            val st = mapStyle?.takeIf { it.isFullyLoaded } ?: return
            if (prev.driveMode != next.driveMode ||
                prev.drive3d != next.drive3d ||
                prev.showBuildings3d != next.showBuildings3d ||
                prev.thermalReduced != next.thermalReduced
            ) {
                applyDriveAsphaltSafely(st, next)
            }
        }
    }

    private fun applyDriveAsphaltSafely(st: Style, cfg: MapStyleConfig) {
        if (EngineDriveAsphalt.areDiffsCached(cfg.driveMode, cfg.isDark, cfg.drive3d, carMode = true)) {
            driveAsphalt.update(
                context = appContext,
                style = st,
                active = cfg.driveMode,
                isDark = cfg.isDark,
                drive3d = cfg.drive3d,
                carMode = true,
                thermalReduced = cfg.thermalReduced,
                showBuildings3d = cfg.showBuildings3d,
                onRoutePaletteChanged = { routeDaylight ->
                    routeLayers.refreshNearGradient(st, isDark = !routeDaylight)
                },
            )
            return
        }
        asphaltDiffJob?.cancel()
        asphaltDiffJob = lifecycle.coroutineScope.launch(Dispatchers.Main.immediate) {
            withContext(Dispatchers.IO) {
                EngineDriveAsphalt.preloadForConfig(
                    context = appContext,
                    active = cfg.driveMode,
                    isDark = cfg.isDark,
                    drive3d = cfg.drive3d,
                    carMode = true,
                )
            }
            val curSt = mapStyle?.takeIf { it === st && it.isFullyLoaded } ?: return@launch
            val curCfg = styleConfig
            driveAsphalt.update(
                context = appContext,
                style = curSt,
                active = curCfg.driveMode,
                isDark = curCfg.isDark,
                drive3d = curCfg.drive3d,
                carMode = true,
                thermalReduced = curCfg.thermalReduced,
                showBuildings3d = curCfg.showBuildings3d,
                onRoutePaletteChanged = { routeDaylight ->
                    routeLayers.refreshNearGradient(curSt, isDark = !routeDaylight)
                },
            )
        }
    }

    private fun loadStyle(force: Boolean) {
        val m = mapLibreMap ?: return
        val cfg = buildDesiredStyleConfig()
        styleConfig = cfg
        val key = cfg.styleReloadKey()
        if (!force && key == currentStyleKey && styleLoadedOnce) return

        currentStyleKey = key
        lastStyleReloadSec = System.nanoTime() / 1_000_000_000.0
        val activeCursor = toMapCursorStyle(latestSettings.cursorStyle)

        styleLoadJob?.cancel()
        styleLoadJob = lifecycle.coroutineScope.launch(Dispatchers.Main.immediate) {
            val styleJson = withContext(Dispatchers.IO) {
                EngineDriveAsphalt.preloadForTheme(appContext, isDark = cfg.isDark, carMode = true)
                EngineRuntimeIcons.preloadIcons(appContext, isDark = cfg.isDark, activeCursor = activeCursor)
                EngineModernStyle.buildStyleJson(
                    context = appContext,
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
                    isOffline = cfg.isOffline,
                )
            }
            if (mapLibreMap !== m || currentStyleKey != key) return@launch

            m.setStyle(Style.Builder().fromJson(styleJson)) { loaded ->
                if (mapLibreMap !== m || currentStyleKey != key) return@setStyle
                mapStyle = loaded
                styleLoadedOnce = true
                lastStreetProbeMs = 0L
                lastStreetProbeCoord = null
                driveAsphalt.styleLoaded()
                routeLayers.styleLoaded()

                EngineRuntimeIcons.registerAll(
                    context = appContext,
                    style = loaded,
                    isDark = cfg.isDark,
                    activeCursor = toMapCursorStyle(latestSettings.cursorStyle),
                )
                EngineModernStyle.setupLiveSourcesAndLayers(
                    style = loaded,
                    isDark = cfg.isDark,
                    showBuildings3d = cfg.showBuildings3d,
                )
                val latestCfg = styleConfig
                driveAsphalt.update(
                    context = appContext,
                    style = loaded,
                    active = latestCfg.driveMode,
                    isDark = latestCfg.isDark,
                    drive3d = latestCfg.drive3d,
                    carMode = true,
                    thermalReduced = latestCfg.thermalReduced,
                    showBuildings3d = latestCfg.showBuildings3d,
                    onRoutePaletteChanged = { routeDaylight ->
                        routeLayers.refreshNearGradient(loaded, isDark = !routeDaylight)
                    },
                )
                reapplyAllLayers(loaded)
            }
        }
    }

    private fun reapplyAllLayers(st: Style) {
        syncTrafficLayer(st)
        syncTripodHotspotsLayer(st)
        syncRouteLayers(st)
        syncCamerasLayer(st)
        syncCngLayer(st)
        syncUserPuckLayer(st)
    }

    private fun syncTrafficLayer(styleArg: Style? = mapStyle) {
        val st = styleArg ?: return
        if (!st.isFullyLoaded) return
        val live = if (latestSettings.trafficLayerEnabled) latestTraffic else null
        val routePts = latestRoute.activeRoute?.points.orEmpty()
        val gen = trafficBuildGen.incrementAndGet()
        trafficBuildJob?.cancel()

        if (live == null) {
            routeLayers.applyTrafficFeatures(st, EngineRouteLayers.EMPTY_FC, EngineRouteLayers.EMPTY_FC)
            if (routePts.size >= 2) {
                routeLayers.applyRouteTrafficFeatures(st, EngineRouteLayers.EMPTY_FC)
            }
            return
        }

        trafficBuildJob = lifecycle.coroutineScope.launch(Dispatchers.Main.immediate) {
            val (liveFc, routeTrafficFc) = withContext(Dispatchers.Default) {
                val lFc = EngineRouteLayers.buildTrafficFeatures(live, isUsual = false)
                val rFc = if (routePts.size >= 2) {
                    EngineRouteLayers.buildRouteTrafficForRoute(routePts, live, isUsual = false)
                } else {
                    null
                }
                lFc to rFc
            }
            if (trafficBuildGen.get() != gen) return@launch
            val curSt = mapStyle?.takeIf { it === st && it.isFullyLoaded } ?: return@launch
            routeLayers.applyTrafficFeatures(curSt, liveFc, EngineRouteLayers.EMPTY_FC)
            if (routeTrafficFc != null && latestRoute.activeRoute?.points === routePts) {
                routeLayers.applyRouteTrafficFeatures(curSt, routeTrafficFc)
            }
        }
    }

    private fun syncTripodHotspotsLayer(styleArg: Style? = mapStyle) {
        val st = styleArg ?: return
        if (!st.isFullyLoaded) return
        val spots = if (latestSettings.tripodHotspotsEnabled) latestHotspots else emptyList()
        routeLayers.updateTripodZones(st, spots)
    }

    private fun syncCngLayer(styleArg: Style? = mapStyle) {
        val st = styleArg ?: return
        if (!st.isFullyLoaded) return
        routeLayers.updateCngStations(st, latestCng)
    }

    private fun resolveMapAlertCameraId(): Int? {
        val alertCam = latestAlert.displayCamera ?: latestAlert.nearestCamera
        val familiar = alertCam != null && alertCam.id in latestFamiliarCameraIds
        return CarUiSupport.cameraCue(alertCam?.id, latestAlert.isApproaching, familiar).mapAlertId
    }

    private fun resolveAlertCameraLimit(
        alertId: Int? = resolveMapAlertCameraId(),
        tel: LiveTelemetry = latestTelemetry,
    ): Int? = if (alertId != null) tel.currentLimitKmh?.takeIf { it > 0 } else null

    private fun syncCamerasLayer(styleArg: Style? = mapStyle) {
        val st = styleArg ?: return
        if (!st.isFullyLoaded) return
        val alertCam = latestAlert.displayCamera ?: latestAlert.nearestCamera
        val alertId = resolveMapAlertCameraId()
        val pathIds = emptySet<Int>()
        val alertLimit = resolveAlertCameraLimit(alertId = alertId)
        latestAlertCameraLimit = alertLimit
        val cameraLimits = if (alertId != null && alertLimit != null && alertLimit > 0) {
            mapOf(alertId to alertLimit)
        } else {
            emptyMap()
        }
        val quantizedCourseDeg = EngineRouteLayers.quantizeDrivingCourse(
            courseDeg = latestTelemetry.course,
            speedKmh = latestTelemetry.speedKmh,
            isTripActive = latestTrip.isActive,
        )
        latestQuantizedCourseDeg = quantizedCourseDeg
        val cameras = latestCameras
        val familiarIds = latestFamiliarCameraIds
        val liveRev = latestLiveLookRevision
        val isDark = styleConfig.isDark
        val hasRoute = latestRoute.activeRoute != null && (latestRoute.activeRoute?.points?.size ?: 0) >= 2
        val gen = cameraBuildGen.incrementAndGet()
        cameraBuildJob?.cancel()

        if (!hasRoute && alertId != null && alertCam != null) {
            routeLayers.updateCameraZone(
                style = st,
                center = alertCam.coordinate,
                bearingDeg = alertCam.markerDirection?.toDouble() ?: alertCam.dir?.toDouble(),
                lengthMeters = AppConfig.CAMERA_ZONE_METERS,
            )
        } else {
            routeLayers.updateCameraZone(st, null, null)
        }

        if (hasRoute) {
            syncRouteCameraZones(st)
        }

        val prevSnap = cachedCameraSnapshot
        if (cameras.isEmpty()) {
            val emptySnap = EngineRouteLayers.buildCameraFeatureSnapshot(
                previous = null,
                cameras = cameras,
                alertCameraId = alertId,
                pathCameraIds = pathIds,
                cameraLimits = cameraLimits,
                isDark = isDark,
                familiarCameraIds = familiarIds,
                liveLookRevision = liveRev,
                drivingCourseDeg = quantizedCourseDeg,
            )
            cachedCameraSnapshot = emptySnap
            routeLayers.applyCameraFeatures(st, emptySnap.collection)
            return
        }

        cameraBuildJob = lifecycle.coroutineScope.launch(Dispatchers.Main.immediate) {
            val nextSnap = withContext(Dispatchers.Default) {
                EngineRouteLayers.buildCameraFeatureSnapshot(
                    previous = prevSnap,
                    cameras = cameras,
                    alertCameraId = alertId,
                    pathCameraIds = pathIds,
                    cameraLimits = cameraLimits,
                    isDark = isDark,
                    familiarCameraIds = familiarIds,
                    liveLookRevision = liveRev,
                    drivingCourseDeg = quantizedCourseDeg,
                )
            }
            if (cameraBuildGen.get() != gen) return@launch
            cachedCameraSnapshot = nextSnap
            val curSt = mapStyle?.takeIf { it === st && it.isFullyLoaded } ?: return@launch
            routeLayers.applyCameraFeatures(curSt, nextSnap.collection)
        }
    }

    private fun syncRouteLayers(styleArg: Style? = mapStyle) {
        val st = styleArg ?: return
        if (!st.isFullyLoaded) return
        val r = latestRoute
        val active = r.activeRoute
        val alts = r.alternatives.mapIndexedNotNull { idx, opt ->
            if (idx == r.selectedIndex) null else AlternativeRoute(idx, opt.points)
        }
        routeLayers.updateAlternativeRoutes(st, alts)
        routeLayers.updateDestination(st, r.destination)

        if (active != null && active.points.size >= 2) {
            val zoom = mapLibreMap?.cameraPosition?.zoom ?: AppConfig.DRIVE_TIER_ZOOM_CAR_FAST
            val routeDark = styleConfig.isDark || (styleConfig.driveMode && !styleConfig.drive3d)
            routeLayers.updateActiveRoute(
                style = st,
                coords = active.points,
                progressMeters = r.routeAlongMeters,
                maneuverAlongMeters = r.nextManeuver?.distanceAlongMeters,
                isDark = routeDark,
                zoom = zoom,
            )
            routeLayers.updateCameraZone(st, null, null)
            ensureRouteCameraZonesComputed(active.id, active.points)
            syncRouteCameraZones(st)
        } else {
            latestRouteCameraZones = emptyList()
            routeZonesRouteId = null
            routeZonesCamerasRef = null
            routeZoneBuildJob?.cancel()
            routeLayers.clearActiveRoute(st)
        }
    }

    private fun ensureRouteCameraZonesComputed(routeId: String, points: List<GeoPoint>) {
        val cams = latestCameras
        if (routeZonesRouteId == routeId && routeZonesCamerasRef === cams) return
        routeZonesRouteId = routeId
        routeZonesCamerasRef = cams
        if (points.size < 2 || cams.isEmpty()) {
            latestRouteCameraZones = emptyList()
            return
        }
        val gen = routeZoneBuildGen.incrementAndGet()
        routeZoneBuildJob?.cancel()
        routeZoneBuildJob = lifecycle.coroutineScope.launch(Dispatchers.Main.immediate) {
            val computed = withContext(Dispatchers.Default) {
                computeRouteCameraZones(points, cams)
            }
            if (routeZoneBuildGen.get() != gen) return@launch
            if (latestRoute.activeRoute?.id != routeId) return@launch
            latestRouteCameraZones = computed
            syncRouteCameraZones()
        }
    }

    private fun syncRouteCameraZones(styleArg: Style? = mapStyle) {
        val st = styleArg ?: return
        if (!st.isFullyLoaded) return
        val r = latestRoute
        val active = r.activeRoute ?: return
        if (active.points.size < 2) return
        routeLayers.updateRouteCameraZones(
            style = st,
            coords = active.points,
            progressMeters = r.routeAlongMeters,
            zones = latestRouteCameraZones,
            alertCameraId = resolveMapAlertCameraId(),
        )
    }

    private fun recomputeFamiliarCameraIds() {
        val history = latestTripHistory
        val enabled = latestSettings.smartSilenceEnabled
        familiarBuildJob?.cancel()
        if (!enabled || history.isEmpty()) {
            if (latestFamiliarCameraIds.isNotEmpty()) {
                latestFamiliarCameraIds = emptySet()
                syncCamerasLayer()
            }
            return
        }
        familiarBuildJob = lifecycle.coroutineScope.launch(Dispatchers.Main.immediate) {
            val ids = withContext(Dispatchers.Default) {
                CarUiSupport.familiarCameraIds(history, smartSilenceEnabled = true)
            }
            if (ids != latestFamiliarCameraIds) {
                latestFamiliarCameraIds = ids
                syncCamerasLayer()
            }
        }
    }

    private fun syncUserPuckLayer(styleArg: Style? = mapStyle) {
        val st = styleArg ?: return
        if (!st.isFullyLoaded) return
        val tel = latestTelemetry
        val pt = displayedUserPoint ?: (tel.snappedCoordinate ?: tel.coordinate)
        val bearing = if (displayedUserPoint != null) {
            displayedUserBearing
        } else {
            CameraMotionPolicy.normalizeBearing(
                CameraMotionPolicy.continuousHeading(tel.course, displayedUserBearing),
            )
        }
        val haloMeters = if (displayedUserPoint != null) {
            displayedUserAccuracyMeters
        } else {
            env?.locationEngine?.accuracyHaloMeters(allowed = true)
        }
        renderCarUserPositionNow(pt, bearing, haloMeters, styleArg = st)
    }

    private fun renderCarUserPositionNow(
        point: GeoPoint?,
        bearingDeg: Double,
        accuracyMeters: Double?,
        styleArg: Style? = mapStyle,
    ) {
        displayedUserPoint = point
        if (bearingDeg.isFinite() && bearingDeg >= 0.0) {
            displayedUserBearing = CameraMotionPolicy.normalizeBearing(bearingDeg)
        }
        displayedUserAccuracyMeters = accuracyMeters
        val st = styleArg ?: return
        if (!st.isFullyLoaded) return
        val cursor = toMapCursorStyle(latestSettings.cursorStyle)
        if (cursor.drawableRes != null && st.getImage(cursor.iconName) == null) {
            if (cursorLoadJob?.isActive == true && loadingCursorStyle == cursor) return
            loadingCursorStyle = cursor
            cursorLoadJob?.cancel()
            cursorLoadJob = lifecycle.coroutineScope.launch(Dispatchers.Main.immediate) {
                withContext(Dispatchers.IO) {
                    EngineRuntimeIcons.preloadCursor(appContext, cursor)
                }
                if (loadingCursorStyle == cursor) loadingCursorStyle = null
                val curSt = mapStyle?.takeIf { it === st && it.isFullyLoaded } ?: return@launch
                EngineRuntimeIcons.ensureCursorRegistered(appContext, curSt, cursor)
                val curPt = displayedUserPoint ?: (latestTelemetry.snappedCoordinate ?: latestTelemetry.coordinate)
                val curHalo = displayedUserAccuracyMeters ?: env?.locationEngine?.accuracyHaloMeters(allowed = true)
                routeLayers.updateUserPosition(
                    style = curSt,
                    point = curPt,
                    bearingDeg = displayedUserBearing,
                    accuracyPx = computeAccuracyPx(curPt, curHalo),
                    cursorStyle = toMapCursorStyle(latestSettings.cursorStyle),
                )
            }
            return
        }
        val accPx = computeAccuracyPx(point, accuracyMeters)
        routeLayers.updateUserPosition(
            style = st,
            point = point,
            bearingDeg = displayedUserBearing,
            accuracyPx = accPx,
            cursorStyle = cursor,
        )
    }

    private fun stopPositionGlide() {
        val anim = puckGlideAnimator ?: return
        puckGlideAnimator = null
        anim.cancel()
    }

    private fun startPositionGlide(
        fromPoint: GeoPoint,
        toPoint: GeoPoint,
        fromBearing: Double,
        toBearing: Double,
        accuracyMeters: Double?,
        durationMs: Int,
    ) {
        stopPositionGlide()
        if (durationMs <= 0) {
            renderCarUserPositionNow(toPoint, toBearing, accuracyMeters)
            return
        }
        val startBearing = CameraMotionPolicy.normalizeBearing(fromBearing)
        val endBearing = CameraMotionPolicy.normalizeBearing(toBearing)
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs.toLong()
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                if (puckGlideAnimator !== anim) return@addUpdateListener
                val fraction = anim.animatedValue as Float
                val t = fraction.toDouble()
                val interpPoint = GeoPoint(
                    lat = fromPoint.lat + (toPoint.lat - fromPoint.lat) * t,
                    lon = fromPoint.lon + (toPoint.lon - fromPoint.lon) * t,
                )
                val interpBearing = CameraMotionPolicy.interpolateBearing(startBearing, endBearing, fraction)
                renderCarUserPositionNow(interpPoint, interpBearing, accuracyMeters)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (puckGlideAnimator === animation) {
                        puckGlideAnimator = null
                    }
                }
            })
        }
        puckGlideAnimator = animator
        animator.start()
    }

    // ==================== Слежение за GPS (DriveCamera.Director, Screen.CAR, 55°) ====================

    private fun followTelemetryOnMap(tel: LiveTelemetry, durationMsOverride: Int? = null) {
        val pt = tel.snappedCoordinate ?: tel.coordinate
        val haloMeters = env?.locationEngine?.accuracyHaloMeters(allowed = true)
        val targetPuckBearing = CameraMotionPolicy.normalizeBearing(
            CameraMotionPolicy.continuousHeading(tel.course, displayedUserBearing),
        )
        probeStreetNameIfNeeded(pt)
        if (!_isFollowing.value || isInRouteOverview || pt == null || !pt.isValid) {
            stopPositionGlide()
            renderCarUserPositionNow(pt, targetPuckBearing, haloMeters)
            return
        }
        val m = mapLibreMap
        if (m == null) {
            stopPositionGlide()
            renderCarUserPositionNow(pt, targetPuckBearing, haloMeters)
            return
        }

        val density = max(1f, surfaceDpi.toFloat() / DisplayMetrics.DENSITY_DEFAULT)
        val effVis = effectiveVisibleArea()
        val viewHeightDp = max(240.0, effVis.height().toDouble() / density)
        val viewWidthDp = max(240.0, effVis.width().toDouble() / density)
        val clearTop = if (surfaceHeight > 0) {
            (effVis.top.toDouble() / surfaceHeight.toDouble()).coerceIn(0.0, 0.45)
        } else {
            0.0
        }

        // RouteHeading поворачивает ТОЛЬКО камеру карты и ТОЛЬКО в активной поездке (курсор — всегда живой GPS)
        val rawCameraCourse = if (latestTrip.isActive) {
            RouteHeading.course(tel.course, env?.locationEngine?.routeHeadingAhead())
        } else {
            tel.course
        }
        val nowNanos = System.nanoTime()
        val nowSec = nowNanos / 1_000_000_000.0
        val nowElapsedMs = nowNanos / 1_000_000L
        val observedCourse = driveDirector.observe(
            speedKmh = tel.speedKmh,
            course = rawCameraCourse,
            atSec = nowSec,
            standsAtStart = latestTrip.isActive,
        )
        val standingNow = driveDirector.standing || !tel.speedKmh.isFinite() || tel.speedKmh < STANDING_SPEED_THRESHOLD_KMH

        val maneuverDist = latestRoute.distanceToManeuverMeters.takeIf { it.isFinite() && it >= 0.0 }
        val pitchAllowed = latestSettings.drive3DEnabled || latestSettings.tilt3DEnabled
        val smooth = driveDirector.step(
            speedKmh = tel.speedKmh,
            maneuverDistance = maneuverDist,
            pitchAllowed = pitchAllowed,
            maxPitch = AppConfig.DRIVE_FOLLOW_PITCH_DEGREES,
            screen = DriveCamera.Screen.CAR,
            viewHeight = viewHeightDp,
            latitude = pt.lat,
            clear = DriveCamera.Clear(top = clearTop, width = viewWidthDp),
            atSec = nowSec,
        ).frame

        val hasCourse = observedCourse.isFinite() && observedCourse >= 0.0
        if (hasCourse) hasEverHadCourse = true
        val effectiveHasCourse = hasCourse || hasEverHadCourse
        val mapBearing = if (hasCourse) {
            CameraMotionPolicy.normalizeBearing(
                CameraMotionPolicy.continuousHeading(observedCourse, lastCamBearing),
            )
        } else {
            // Удерживаем последний курс вместо рывка на север (0°) при краткой потере курса GPS
            lastCamBearing
        }
        val carShare = if (effectiveHasCourse) smooth.carShare else AppConfig.CAR_NO_COURSE_ME_SHARE
        val targetZoom = smooth.zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val targetPitch = smooth.pitchDegrees.coerceIn(0.0, AppConfig.ENGINE_MAP_PITCH_DEGREES)

        val cameraChanged = CameraMotionPolicy.shouldUpdateFollowCamera(
            prevPoint = lastCamPoint,
            nextPoint = pt,
            prevBearing = lastCamBearing,
            nextBearing = mapBearing,
            prevZoom = lastCamZoom,
            nextZoom = targetZoom,
            prevPitch = lastCamPitch,
            nextPitch = targetPitch,
            prevAnchorY = lastCamAnchorY,
            nextAnchorY = carShare,
            prevNorthUp = false,
            nextNorthUp = false,
            isStanding = standingNow,
        )

        if (cameraChanged) {
            val actualDurationMs = if (durationMsOverride != null) {
                if (cameraPlaced) durationMsOverride.coerceAtLeast(0) else 0
            } else {
                CameraMotionPolicy.computeFollowDurationMs(
                    lastFollowMs = lastFollowElapsedMs,
                    nowMs = nowElapsedMs,
                    cameraPlaced = cameraPlaced,
                )
            }

            val spanMeters = DriveCamera.span(targetZoom, viewHeightDp, pt.lat)
            val aheadMeters = if (effectiveHasCourse) {
                DriveCamera.centreAhead(spanMeters, carShare, targetPitch)
            } else {
                0.0
            }
            val targetCenter = if (aheadMeters > 0.5) {
                GeoMath.destination(pt, mapBearing, aheadMeters)
            } else {
                pt
            }

            val pad = computeInsetsPx()
            val cameraPos = CameraPosition.Builder()
                .target(LatLng(targetCenter.lat, targetCenter.lon))
                .zoom(targetZoom)
                .bearing(mapBearing)
                .tilt(targetPitch)
                .padding(pad[0].toDouble(), pad[1].toDouble(), pad[2].toDouble(), pad[3].toDouble())
                .build()

            val update = CameraUpdateFactory.newCameraPosition(cameraPos)
            if (actualDurationMs == 0) {
                m.moveCamera(update)
            } else {
                // КРИТИЧНО: easingInterpolator = false — линейное движение в темпе GPS-фиксов
                m.easeCamera(update, actualDurationMs, false)
            }

            cameraPlaced = true
            if (durationMsOverride == null || lastFollowElapsedMs == null) {
                lastFollowElapsedMs = nowElapsedMs
            }
            lastCamPoint = pt
            lastCamBearing = mapBearing
            lastCamZoom = targetZoom
            lastCamPitch = targetPitch
            lastCamAnchorY = carShare

            val fromPoint = displayedUserPoint
            val fromBearing = displayedUserBearing
            if (fromPoint != null && !CameraMotionPolicy.shouldSkipPuckGlide(fromPoint, pt, actualDurationMs)) {
                startPositionGlide(
                    fromPoint = fromPoint,
                    toPoint = pt,
                    fromBearing = fromBearing,
                    toBearing = targetPuckBearing,
                    accuracyMeters = haloMeters,
                    durationMs = actualDurationMs,
                )
            } else if (!(durationMsOverride != null && puckGlideAnimator != null && fromPoint != null &&
                    GeoMath.fastDistance(fromPoint, pt) < CameraMotionPolicy.PUCK_GLIDE_MIN_METERS)
            ) {
                stopPositionGlide()
                renderCarUserPositionNow(pt, targetPuckBearing, haloMeters)
            }
        } else if (!standingNow) {
            val curPt = displayedUserPoint
            val movedMeters = if (curPt != null) GeoMath.fastDistance(curPt, pt) else Double.POSITIVE_INFINITY
            val bearingDiff = GeoMath.angleDifference(displayedUserBearing, targetPuckBearing)
            if (movedMeters >= SUB_DEADBAND_PUCK_MOVE_METERS || bearingDiff >= SUB_DEADBAND_PUCK_BEARING_DEG) {
                if (curPt != null && !CameraMotionPolicy.shouldSkipPuckGlide(curPt, pt, SUB_DEADBAND_PUCK_GLIDE_MS)) {
                    startPositionGlide(
                        fromPoint = curPt,
                        toPoint = pt,
                        fromBearing = displayedUserBearing,
                        toBearing = targetPuckBearing,
                        accuracyMeters = haloMeters,
                        durationMs = SUB_DEADBAND_PUCK_GLIDE_MS,
                    )
                } else {
                    stopPositionGlide()
                    renderCarUserPositionNow(pt, targetPuckBearing, haloMeters)
                }
            }
        } else if (puckGlideAnimator == null &&
            displayedUserPoint != null &&
            abs((haloMeters ?: 0.0) - (displayedUserAccuracyMeters ?: 0.0)) >= ACCURACY_HALO_EPS_METERS
        ) {
            renderCarUserPositionNow(displayedUserPoint, displayedUserBearing, haloMeters)
        }
    }

    /**
     * Определяет название текущей улицы под курсором при свободной езде (§4.2–4.3).
     * При активном маршруте скрыто (улицу называет инструкция манёвра).
     */
    private fun probeStreetNameIfNeeded(pt: GeoPoint?) {
        if (latestRoute.activeRoute != null || isInRouteOverview || pt == null || !pt.isValid) {
            if (currentStreetName != null) {
                currentStreetName = null
                pushHudStateToOverlay()
            }
            return
        }
        val m = mapLibreMap ?: return
        if (mapStyle?.isFullyLoaded != true) return

        val nowMs = System.currentTimeMillis()
        if ((nowMs - lastStreetProbeMs) < STREET_PROBE_INTERVAL_MS) return
        val prevPt = lastStreetProbeCoord
        if (currentStreetName != null && prevPt != null &&
            GeoMath.fastDistance(prevPt, pt) < STREET_PROBE_STEP_METERS
        ) {
            return
        }
        lastStreetProbeMs = nowMs
        lastStreetProbeCoord = pt

        val screenPt = runCatching {
            m.projection.toScreenLocation(LatLng(pt.lat, pt.lon))
        }.getOrNull() ?: return
        val halfPx = STREET_PROBE_HALF_DP * max(1f, surfaceDpi.toFloat() / DisplayMetrics.DENSITY_DEFAULT)
        val probeRect = RectF(
            screenPt.x - halfPx,
            screenPt.y - halfPx,
            screenPt.x + halfPx,
            screenPt.y + halfPx,
        )
        val features = runCatching {
            m.queryRenderedFeatures(probeRect, *STREET_PROBE_LAYERS)
        }.getOrNull().orEmpty()

        val lang = CarUiSupport.languageCode(latestSettings)
        val keys = if (lang == "uz") STREET_KEYS_UZ else STREET_KEYS_RU
        var found: String? = null
        for (feature in features) {
            for (key in keys) {
                val raw = feature.getStringProperty(key)?.trim()
                if (!raw.isNullOrEmpty()) {
                    found = raw
                    break
                }
            }
            if (found != null) break
        }
        if (found == null) {
            lastStreetProbeCoord = null
        }
        if (found != currentStreetName) {
            currentStreetName = found
            pushHudStateToOverlay()
        }
    }

    private fun pushHudStateToOverlay() {
        val overlay = hudOverlayView ?: return
        val route = latestRoute
        val activeRoute = route.activeRoute
        val hasRoute = activeRoute != null && !isInRouteOverview && !route.hasArrived
        val nowSec = System.currentTimeMillis() / 1000.0
        val arrivalSec = if (hasRoute) {
            computeHudArrivalEpochSec(route, nowSec)
        } else {
            shownArrivalEpochSec = null
            lastArrivalRouteId = null
            null
        }
        val remainingSec = if (arrivalSec != null) {
            ArrivalClock.secondsUntil(arrivalSec, nowSec).coerceAtLeast(0.0)
        } else {
            0.0
        }
        val limitShown = if (latestSettings.speedLimitsEnabled) latestTelemetry.currentLimitKmh else null
        overlay.updateHud(
            speedKmh = latestTelemetry.speedKmh,
            limitKmh = limitShown,
            isOverspeeding = latestTelemetry.isOverspeeding && limitShown != null,
            hasActiveRoute = hasRoute,
            arrivalEpochSec = arrivalSec,
            remainingSeconds = remainingSec,
            remainingMeters = route.remainingMeters,
            streetName = if (hasRoute || isInRouteOverview) null else currentStreetName,
            isDark = resolveIsDark(),
            languageCode = CarUiSupport.languageCode(latestSettings),
        )
    }

    private fun computeHudArrivalEpochSec(route: LiveRouteState, nowSec: Double): Double {
        val routeId = route.activeRoute?.id
        val sameRoute = routeId != null && routeId == lastArrivalRouteId
        val raw = route.arrivalEpochSec ?: ArrivalClock.raw(nowSec, route.remainingSeconds)
        val next = ArrivalClock.next(
            shownSec = if (sameRoute) shownArrivalEpochSec else null,
            rawSec = raw,
            sameRoute = sameRoute,
        ) ?: ArrivalClock.rounded(raw)
        lastArrivalRouteId = routeId
        shownArrivalEpochSec = next
        return next
    }

    private fun applyMapPadding() {
        val m = mapLibreMap ?: return
        val pad = computeInsetsPx()
        m.setPadding(pad[0], pad[1], pad[2], pad[3])
    }

    private fun computeInsetsPx(): IntArray {
        if (surfaceWidth <= 0 || surfaceHeight <= 0 || visibleArea.isEmpty) return intArrayOf(0, 0, 0, 0)
        val left = visibleArea.left.coerceIn(0, surfaceWidth / 2)
        val top = visibleArea.top.coerceIn(0, surfaceHeight / 2)
        val right = (surfaceWidth - visibleArea.right).coerceIn(0, surfaceWidth / 2)
        val bottom = (surfaceHeight - visibleArea.bottom).coerceIn(0, surfaceHeight / 2)
        return intArrayOf(left, top, right, bottom)
    }

    private fun effectiveVisibleArea(): Rect =
        if (!visibleArea.isEmpty) visibleArea else Rect(0, 0, surfaceWidth, surfaceHeight)

    private fun effectiveStableArea(): Rect = when {
        !stableArea.isEmpty -> stableArea
        !visibleArea.isEmpty -> visibleArea
        else -> Rect(0, 0, surfaceWidth, surfaceHeight)
    }

    private fun breakFollowMode() {
        stopPositionGlide()
        if (_isFollowing.value) {
            _isFollowing.value = false
            driveDirector.reset()
        }
        lastFollowElapsedMs = null
        lastCamPoint = null
    }

    // ==================== Потоки данных из CarEnvironmentAccess ====================

    private fun snapshotInitialState() {
        val e = env ?: return
        latestTelemetry = e.locationEngine.telemetry.value
        latestAlert = e.locationEngine.alertState.value
        latestTrip = e.locationEngine.tripState.value
        latestRoute = e.locationEngine.routeState.value
        latestSettings = e.settings.state.value
        latestCameras = e.cameraStore.cameras.value
        latestLiveLookRevision = e.cameraStore.liveLookRevision.value
        latestTripHistory = e.tripStore.history.value
        latestFamiliarCameraIds = CarUiSupport.familiarCameraIds(
            latestTripHistory,
            smartSilenceEnabled = latestSettings.smartSilenceEnabled,
        )
        latestTraffic = e.trafficService.snapshot.value
        latestCng = e.cngService.stations.value
        latestHotspots = e.hotspotService.spots.value
        latestRelease = e.tileReleaseStore.release.value
        latestTileServerDown = e.tileReleaseStore.health.isDown.value
        latestIsOnline = activeNetworkMonitor().isOnline.value
        latestThermalReduced = e.locationEngine.deviceHealth.value.performanceMode != PerformanceMode.FULL
        latestQuantizedCourseDeg = EngineRouteLayers.quantizeDrivingCourse(
            courseDeg = latestTelemetry.course,
            speedKmh = latestTelemetry.speedKmh,
            isTripActive = latestTrip.isActive,
        )
        latestAlertCameraLimit = resolveAlertCameraLimit()
    }

    private fun startCollectorsIfNeeded() {
        if (collectorJobs.isNotEmpty()) return
        val e = env ?: return
        val scope = lifecycle.coroutineScope

        if (e.networkMonitor == null && !ownsFallbackNetworkMonitor) {
            fallbackNetworkMonitor.start()
            ownsFallbackNetworkMonitor = true
        }
        val offlineSvc = offlineRegions()
        if (e.offlineRegionService == null) {
            collectorJobs += scope.launch(Dispatchers.IO) {
                offlineSvc.loadCatalog(forceRefresh = false)
            }
        }

        collectorJobs += scope.launch(Dispatchers.Main) {
            e.locationEngine.deviceHealth
                .map { it.performanceMode != PerformanceMode.FULL }
                .distinctUntilChanged()
                .collect { reduced ->
                    if (latestThermalReduced != reduced || styleConfig.thermalReduced != reduced) {
                        latestThermalReduced = reduced
                        syncStyleIfNeeded()
                    }
                }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            e.locationEngine.telemetry.collect { tel ->
                latestTelemetry = tel
                val nextCourse = EngineRouteLayers.quantizeDrivingCourse(
                    courseDeg = tel.course,
                    speedKmh = tel.speedKmh,
                    isTripActive = latestTrip.isActive,
                )
                val nextAlertLimit = resolveAlertCameraLimit(tel = tel)
                val camerasNeedSync = nextCourse != latestQuantizedCourseDeg || nextAlertLimit != latestAlertCameraLimit
                latestQuantizedCourseDeg = nextCourse
                latestAlertCameraLimit = nextAlertLimit
                if (camerasNeedSync) {
                    syncCamerasLayer()
                }
                val coord = tel.snappedCoordinate ?: tel.coordinate
                val nextOffline = offlineSvc.localPmtilesFiles(coord ?: AppConfig.MAP_FALLBACK_CENTER)
                if (nextOffline != latestOfflineFiles) {
                    syncStyleIfNeeded()
                }
                pushHudStateToOverlay()
                followTelemetryOnMap(tel)
                if (useFallbackCanvas) renderFallbackCanvas(force = false)
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            e.locationEngine.routeState.collect { route ->
                latestRoute = route
                if (route.activeRoute != null) {
                    currentStreetName = null
                }
                syncStyleIfNeeded()
                syncRouteLayers()
                pushHudStateToOverlay()
                if (useFallbackCanvas) renderFallbackCanvas(force = true)
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            e.locationEngine.alertState
                .map { alert ->
                    val activeAlertId = if (alert.isApproaching) {
                        (alert.displayCamera ?: alert.nearestCamera)?.id
                    } else {
                        null
                    }
                    activeAlertId to alert.displayCamera?.id
                }
                .distinctUntilChanged()
                .collect {
                    latestAlert = e.locationEngine.alertState.value
                    latestAlertCameraLimit = resolveAlertCameraLimit()
                    syncCamerasLayer()
                    if (useFallbackCanvas) renderFallbackCanvas(force = false)
                }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            e.locationEngine.tripState.collect { trip ->
                val wasActive = latestTrip.isActive
                latestTrip = trip
                if (wasActive != trip.isActive) {
                    driveDirector.onTripChanged(wasTrip = wasActive, isTrip = trip.isActive, isCar = true)
                    val nextCourse = EngineRouteLayers.quantizeDrivingCourse(
                        courseDeg = latestTelemetry.course,
                        speedKmh = latestTelemetry.speedKmh,
                        isTripActive = trip.isActive,
                    )
                    if (nextCourse != latestQuantizedCourseDeg) {
                        latestQuantizedCourseDeg = nextCourse
                        syncCamerasLayer()
                    }
                }
                syncStyleIfNeeded()
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            e.cameraStore.cameras.collect { cams ->
                latestCameras = cams
                val active = latestRoute.activeRoute
                if (active != null && active.points.size >= 2) {
                    ensureRouteCameraZonesComputed(active.id, active.points)
                }
                syncCamerasLayer()
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            e.cameraStore.liveLookRevision.collect { rev ->
                if (latestLiveLookRevision != rev) {
                    latestLiveLookRevision = rev
                    syncCamerasLayer()
                }
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            e.tripStore.history.collect { history ->
                latestTripHistory = history
                recomputeFamiliarCameraIds()
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            e.trafficService.snapshot.collect { snap ->
                latestTraffic = snap
                syncTrafficLayer()
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            e.cngService.stations.collect { stations ->
                latestCng = stations
                syncCngLayer()
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            e.hotspotService.spots.collect { spots ->
                latestHotspots = spots
                syncTripodHotspotsLayer()
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            e.settings.state.collect { settings ->
                val smartSilenceChanged = settings.smartSilenceEnabled != latestSettings.smartSilenceEnabled
                val langChanged = settings.language != latestSettings.language
                latestSettings = settings
                if (langChanged) {
                    lastStreetProbeMs = 0L
                    lastStreetProbeCoord = null
                }
                if (smartSilenceChanged) {
                    recomputeFamiliarCameraIds()
                }
                syncStyleIfNeeded()
                syncTrafficLayer()
                syncTripodHotspotsLayer()
                syncUserPuckLayer()
                pushHudStateToOverlay()
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            CarThemeSource.revision.collect {
                syncStyleIfNeeded()
                pushHudStateToOverlay()
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            e.tileReleaseStore.release.collect { release ->
                latestRelease = release
                syncStyleIfNeeded()
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            e.tileReleaseStore.health.isDown.collect { down ->
                if (latestTileServerDown != down) {
                    latestTileServerDown = down
                    syncStyleIfNeeded()
                }
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            activeNetworkMonitor().isOnline.collect { online ->
                if (latestIsOnline != online) {
                    latestIsOnline = online
                    syncStyleIfNeeded()
                }
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            offlineSvc.downloadedRegionIds.collect {
                syncStyleIfNeeded()
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            offlineSvc.catalog.collect {
                syncStyleIfNeeded()
            }
        }
    }

    private fun stopCollectors() {
        for (job in collectorJobs) job.cancel()
        collectorJobs.clear()
        if (ownsFallbackNetworkMonitor) {
            fallbackNetworkMonitor.stop()
            ownsFallbackNetworkMonitor = false
        }
    }

    // ==================== Резервный Canvas-рендерер ====================

    private fun renderFallbackCanvas(force: Boolean) {
        val target = surface ?: return
        if (!target.isValid || surfaceWidth <= 0 || surfaceHeight <= 0) return
        val nowMs = System.currentTimeMillis()
        if (!force && (nowMs - lastFallbackDrawMs) < FALLBACK_MIN_FRAME_MS) return
        lastFallbackDrawMs = nowMs

        val canvas = try {
            target.lockHardwareCanvas()
        } catch (_: Throwable) {
            try {
                target.lockCanvas(null)
            } catch (_: Throwable) {
                return
            }
        } ?: return

        try {
            val isDark = resolveIsDark()
            val bgColor = if (isDark) 0xFF14181D.toInt() else 0xFFE9ECEF.toInt()
            val gridColor = if (isDark) 0xFF222A33.toInt() else 0xFFD5DCE4.toInt()
            canvas.drawColor(bgColor)

            // Координатная сетка дорог
            fallbackGridPaint.color = gridColor
            val step = max(60f, min(surfaceWidth, surfaceHeight) / 6f)
            var x = step
            while (x < surfaceWidth) {
                canvas.drawLine(x, 0f, x, surfaceHeight.toFloat(), fallbackGridPaint)
                x += step
            }
            var y = step
            while (y < surfaceHeight) {
                canvas.drawLine(0f, y, surfaceWidth.toFloat(), y, fallbackGridPaint)
                y += step
            }

            val vis = effectiveVisibleArea()
            val cx = vis.exactCenterX()
            val cy = vis.top + vis.height() * 0.72f
            val centerPt = latestTelemetry.snappedCoordinate
                ?: latestTelemetry.coordinate
                ?: AppConfig.MAP_FALLBACK_CENTER
            val headingRad = Math.toRadians(
                latestTelemetry.course.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
            )
            val pxPerMeter = max(0.35, min(surfaceWidth, surfaceHeight) / 900.0)

            fun project(pt: GeoPoint): Pair<Float, Float> {
                val dNorth = (pt.lat - centerPt.lat) * GeoMath.METERS_PER_DEGREE_LAT
                val dEast = (pt.lon - centerPt.lon) * GeoMath.METERS_PER_DEGREE_LAT *
                    max(0.01, cos(Math.toRadians(centerPt.lat)))
                val rx = dEast * cos(headingRad) - dNorth * sin(headingRad)
                val ry = dEast * sin(headingRad) + dNorth * cos(headingRad)
                return (cx + (rx * pxPerMeter).toFloat()) to (cy - (ry * pxPerMeter).toFloat())
            }

            // Активный маршрут
            val routePts = latestRoute.activeRoute?.points.orEmpty()
            if (routePts.size >= 2) {
                fallbackRoutePath.rewind()
                val first = project(routePts.first())
                fallbackRoutePath.moveTo(first.first, first.second)
                for (i in 1 until routePts.size) {
                    val p = project(routePts[i])
                    fallbackRoutePath.lineTo(p.first, p.second)
                }
                fallbackRoutePaint.color = if (isDark) CarIconFactory.COLOR_ACCENT_NIGHT else CarIconFactory.COLOR_ACCENT_DAY
                canvas.drawPath(fallbackRoutePath, fallbackRoutePaint)
            }

            // Ближайшие камеры
            val alertId = if (latestAlert.isApproaching) latestAlert.displayCamera?.id else null
            for (cam in latestCameras) {
                if (GeoMath.fastDistance(centerPt, cam.coordinate) > 1500.0) continue
                val (px, py) = project(cam.coordinate)
                if (px < -24f || px > surfaceWidth + 24f || py < -24f || py > surfaceHeight + 24f) continue
                fallbackCamPaint.color = if (cam.id == alertId) CarIconFactory.COLOR_DANGER else CarIconFactory.COLOR_WARNING_AMBER
                canvas.drawCircle(px, py, if (cam.id == alertId) 14f else 9f, fallbackCamPaint)
            }

            // Стрелка автомобиля (без кольца превышения — §4.3)
            fallbackPuckPath.rewind()
            fallbackPuckPath.moveTo(cx, cy - 22f)
            fallbackPuckPath.lineTo(cx + 16f, cy + 16f)
            fallbackPuckPath.lineTo(cx, cy + 8f)
            fallbackPuckPath.lineTo(cx - 16f, cy + 16f)
            fallbackPuckPath.close()
            canvas.drawPath(fallbackPuckPath, fallbackPuckFillPaint)
            canvas.drawPath(fallbackPuckPath, fallbackPuckStrokePaint)

            // HUD скорости, лимита, прибытия / улицы строго внутри stableArea (Stage 0 / Stage 2)
            val route = latestRoute
            val hasRoute = route.activeRoute != null && !isInRouteOverview && !route.hasArrived
            val nowSec = System.currentTimeMillis() / 1000.0
            val arrivalSec = if (hasRoute) computeHudArrivalEpochSec(route, nowSec) else null
            val remainingSec = arrivalSec?.let { ArrivalClock.secondsUntil(it, nowSec).coerceAtLeast(0.0) } ?: 0.0
            val limitShown = if (latestSettings.speedLimitsEnabled) latestTelemetry.currentLimitKmh else null
            fallbackHudPainter.draw(
                canvas = canvas,
                safeArea = effectiveStableArea(),
                density = max(1f, surfaceDpi.toFloat() / DisplayMetrics.DENSITY_DEFAULT),
                speedKmh = latestTelemetry.speedKmh,
                limitKmh = limitShown,
                isOverspeeding = latestTelemetry.isOverspeeding && limitShown != null,
                hasActiveRoute = hasRoute,
                arrivalEpochSec = arrivalSec,
                remainingSeconds = remainingSec,
                remainingMeters = route.remainingMeters,
                streetName = if (hasRoute || isInRouteOverview) null else currentStreetName,
                isDark = isDark,
                languageCode = CarUiSupport.languageCode(latestSettings),
            )
        } finally {
            runCatching { target.unlockCanvasAndPost(canvas) }
        }
    }

    // ==================== Вспомогательные ====================

    private fun resolveIsDark(): Boolean =
        CarThemeSource.isDark(
            carContext = carContext,
            settings = latestSettings,
            coordinate = latestTelemetry.coordinate,
        )

    private fun computeAccuracyPx(point: GeoPoint?, accuracyMeters: Double?): Double {
        if (point == null || accuracyMeters == null ||
            accuracyMeters <= AppConfig.ACCURACY_HALO_THRESHOLD_METERS ||
            !accuracyMeters.isFinite()
        ) return 0.0
        val m = mapLibreMap ?: return 0.0
        val mpp = m.projection.getMetersPerPixelAtLatitude(point.lat)
        if (mpp <= 0.0 || !mpp.isFinite()) return 0.0
        val cappedMeters = min(accuracyMeters, AppConfig.ACCURACY_HALO_MAX_METERS)
        val density = max(1f, surfaceDpi.toFloat() / DisplayMetrics.DENSITY_DEFAULT).toDouble()
        val rawDp = (cappedMeters / mpp) / density
        return rawDp.coerceIn(AppConfig.ACCURACY_HALO_MIN_DP, AppConfig.ACCURACY_HALO_MAX_DP)
    }

    private fun computeRouteCameraZones(
        points: List<GeoPoint>,
        cameras: List<Camera>,
    ): List<CameraZonePolicy.RouteZone> {
        if (points.size < 2 || cameras.isEmpty()) return emptyList()
        var minLat = Double.POSITIVE_INFINITY
        var maxLat = Double.NEGATIVE_INFINITY
        var minLon = Double.POSITIVE_INFINITY
        var maxLon = Double.NEGATIVE_INFINITY
        for (p in points) {
            if (p.lat < minLat) minLat = p.lat
            if (p.lat > maxLat) maxLat = p.lat
            if (p.lon < minLon) minLon = p.lon
            if (p.lon > maxLon) maxLon = p.lon
        }
        val pad = 0.002
        val line = RouteCut.Line(points)
        val alongPairs = ArrayList<Pair<Camera, Double>>()
        for (cam in cameras) {
            if (!cam.kind.recordsPasses) continue
            if (cam.lat < minLat - pad || cam.lat > maxLat + pad ||
                cam.lon < minLon - pad || cam.lon > maxLon + pad
            ) {
                continue
            }
            val proj = RouteProjection.project(
                point = cam.coordinate,
                coords = line.coordinates,
                mercator = line.points,
                cumulative = line.cumulative,
                hintSegment = 0,
                allowFullScan = true,
            )
            if (proj.deviationMeters > AppConfig.CORRIDOR_CITY_METERS) continue
            val camDir = cam.markerDirection
            if (camDir != null && GeoMath.angleDifference(camDir.toDouble(), proj.segmentBearing) > AppConfig.CAMERA_DIRECTION_MAX_ANGLE) {
                continue
            }
            alongPairs.add(cam to proj.along)
        }
        return CameraZonePolicy.routeZones(alongPairs)
    }

    private fun toMapCursorStyle(style: uz.radarmap.data.CursorStyle): MapCursorStyle = when (style) {
        uz.radarmap.data.CursorStyle.ARROW -> MapCursorStyle.ARROW
        uz.radarmap.data.CursorStyle.PREMIUM -> MapCursorStyle.PREMIUM
        uz.radarmap.data.CursorStyle.SUV -> MapCursorStyle.SUV
        uz.radarmap.data.CursorStyle.CROSSOVER -> MapCursorStyle.CROSSOVER
        uz.radarmap.data.CursorStyle.TAXI -> MapCursorStyle.TAXI
        uz.radarmap.data.CursorStyle.SPORT -> MapCursorStyle.SPORT
        uz.radarmap.data.CursorStyle.PICKUP -> MapCursorStyle.PICKUP
        uz.radarmap.data.CursorStyle.MOTO -> MapCursorStyle.MOTO
    }

    /** Встроенная `Presentation` для рендеринга MapLibre + HUD на виртуальном дисплее машины. */
    private class CarMapPresentation(
        outerContext: Context,
        display: Display,
    ) : Presentation(outerContext, display) {

        lateinit var mapView: MapView
            private set
        lateinit var hudOverlayView: CarHudOverlayView
            private set

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            val root = FrameLayout(context)
            val options = MapLibreMapOptions.createFromAttributes(context).textureMode(true)
            mapView = MapView(context, options)
            hudOverlayView = CarHudOverlayView(context)

            root.addView(
                mapView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            root.addView(
                hudOverlayView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            setContentView(root)
        }
    }

    /**
     * Лёгкий HUD поверх MapView (Stage 0 / Stage 2 CarPlay parity, §4.3):
     * - Скорость + знак ограничения в правом нижнем углу `stableArea` (`cornerPanel = 20dp`, `1dp edgeOverMap`,
     *   без теней, колец и свечения; при превышении — сплошная `dangerFill` с белыми цифрами и `км/ч` / `km/soat`).
     * - Прибытие при активном маршруте: время первым (`11:46`), остаток вторым (`24 мин · 18 км` / `24 daq · 18 km`),
     *   строго в локали приложения, БЕЗ плиток «флаг» / «дорога».
     * - Улица при свободной езде (скрыта при ведении): чистая строка `19sp` SemiBold на `cornerPanel = 20dp`,
     *   НЕ капсула и БЕЗ плитки значка.
     * - Без кольца превышения и без объявлений владельца поверх карты.
     */
    private class CarHudOverlayView(context: Context) : View(context) {
        private val safeArea: Rect = Rect()
        private val drawArea: Rect = Rect()
        private val hudPainter = CarHudPainter()

        private var speedKmh: Double = 0.0
        private var limitKmh: Int? = null
        private var isOverspeeding: Boolean = false
        private var hasActiveRoute: Boolean = false
        private var arrivalEpochSec: Double? = null
        private var remainingSeconds: Double = 0.0
        private var remainingMeters: Double = 0.0
        private var streetName: String? = null
        private var isDark: Boolean = true
        private var languageCode: String = "ru"

        init {
            setWillNotDraw(false)
            isClickable = false
            isFocusable = false
        }

        fun updateSafeArea(rect: Rect) {
            if (safeArea == rect) return
            safeArea.set(rect)
            invalidate()
        }

        fun updateHud(
            speedKmh: Double,
            limitKmh: Int?,
            isOverspeeding: Boolean,
            hasActiveRoute: Boolean,
            arrivalEpochSec: Double?,
            remainingSeconds: Double,
            remainingMeters: Double,
            streetName: String?,
            isDark: Boolean,
            languageCode: String,
        ) {
            val roundedSpeed = speedKmh.roundToInt()
            val arrivalMin = arrivalEpochSec?.let { (it / 60.0).toLong() }
            val prevArrivalMin = this.arrivalEpochSec?.let { (it / 60.0).toLong() }
            val remMin = (remainingSeconds / 60.0).roundToInt()
            val prevRemMin = (this.remainingSeconds / 60.0).roundToInt()
            val remDistBucket = (remainingMeters / 100.0).roundToInt()
            val prevRemDistBucket = (this.remainingMeters / 100.0).roundToInt()
            if (this.speedKmh.roundToInt() == roundedSpeed &&
                this.limitKmh == limitKmh &&
                this.isOverspeeding == isOverspeeding &&
                this.hasActiveRoute == hasActiveRoute &&
                arrivalMin == prevArrivalMin &&
                remMin == prevRemMin &&
                remDistBucket == prevRemDistBucket &&
                this.streetName == streetName &&
                this.isDark == isDark &&
                this.languageCode == languageCode
            ) return
            this.speedKmh = speedKmh
            this.limitKmh = limitKmh
            this.isOverspeeding = isOverspeeding
            this.hasActiveRoute = hasActiveRoute
            this.arrivalEpochSec = arrivalEpochSec
            this.remainingSeconds = remainingSeconds
            this.remainingMeters = remainingMeters
            this.streetName = streetName
            this.isDark = isDark
            this.languageCode = languageCode
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val density = max(1f, resources.displayMetrics.density)
            val area = if (!safeArea.isEmpty) {
                safeArea
            } else {
                drawArea.set(0, 0, width, height)
                drawArea
            }
            if (area.width() <= 0 || area.height() <= 0) return
            hudPainter.draw(
                canvas = canvas,
                safeArea = area,
                density = density,
                speedKmh = speedKmh,
                limitKmh = limitKmh,
                isOverspeeding = isOverspeeding,
                hasActiveRoute = hasActiveRoute,
                arrivalEpochSec = arrivalEpochSec,
                remainingSeconds = remainingSeconds,
                remainingMeters = remainingMeters,
                streetName = streetName,
                isDark = isDark,
                languageCode = languageCode,
            )
        }
    }

    /**
     * Переиспользуемый рисовальщик автомобильного HUD (0 аллокаций в `onDraw`):
     * строго 8pt-сетка (`4 / 8 / 12 / 16 dp`), `cornerPanel = 20 dp`, 1dp `edgeOverMap`,
     * три веса шрифта (`Bold` / `SemiBold` / `Regular`), 0 теней, 0 колец/свечений, 0 плиток в капсулах.
     */
    private class CarHudPainter {
        private val boldTypeface: Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        private val semiBoldTypeface: Typeface = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Typeface.create(Typeface.SANS_SERIF, 600, false)
        } else {
            Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        private val regularTypeface: Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)

        private val panelRect = RectF()
        private val fontMetrics = Paint.FontMetrics()

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val speedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = boldTypeface
            textAlign = Paint.Align.CENTER
            fontFeatureSettings = "tnum"
        }
        private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = semiBoldTypeface
            textAlign = Paint.Align.CENTER
        }
        private val signFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        private val signRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = CarIconFactory.COLOR_SIGN_RED
        }
        private val limitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = CarIconFactory.COLOR_TEXT_PRIMARY_DAY
            typeface = boldTypeface
            textAlign = Paint.Align.CENTER
            fontFeatureSettings = "tnum"
        }
        private val arrivalClockPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = boldTypeface
            textAlign = Paint.Align.LEFT
            fontFeatureSettings = "tnum"
        }
        private val arrivalSubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = regularTypeface
            textAlign = Paint.Align.LEFT
            fontFeatureSettings = "tnum"
        }
        private val streetPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = semiBoldTypeface
            textAlign = Paint.Align.LEFT
        }

        fun draw(
            canvas: Canvas,
            safeArea: Rect,
            density: Float,
            speedKmh: Double,
            limitKmh: Int?,
            isOverspeeding: Boolean,
            hasActiveRoute: Boolean,
            arrivalEpochSec: Double?,
            remainingSeconds: Double,
            remainingMeters: Double,
            streetName: String?,
            isDark: Boolean,
            languageCode: String,
        ) {
            // Строго сетка 8pt (`RadarSpace`) и радиус `cornerPanel = 20 dp` (`RadarRadius`)
            val edge = RadarSpace.edge.value * density       // 16dp
            val inset = RadarSpace.inset.value * density     // 12dp
            val gap = RadarSpace.gap.value * density         // 8dp
            val tight = RadarSpace.tight.value * density     // 4dp
            val cornerR = RadarRadius.cornerPanel.value * density // 20dp
            val borderW = 1f * density

            val surfaceColor = if (isDark) CarIconFactory.COLOR_SURFACE_NIGHT else CarIconFactory.COLOR_SURFACE_DAY
            val edgeColor = if (isDark) CarIconFactory.COLOR_EDGE_OVER_MAP_NIGHT else CarIconFactory.COLOR_EDGE_OVER_MAP_DAY
            val primaryColor = if (isDark) CarIconFactory.COLOR_TEXT_PRIMARY_NIGHT else CarIconFactory.COLOR_TEXT_PRIMARY_DAY
            val secondaryColor = if (isDark) CarIconFactory.COLOR_TEXT_SECONDARY_NIGHT else CarIconFactory.COLOR_TEXT_SECONDARY_DAY
            val dangerFill = if (isDark) CarIconFactory.COLOR_DANGER_FILL_NIGHT else CarIconFactory.COLOR_DANGER_FILL_DAY

            val compact = (safeArea.height() / density) < 320f
            val speedTextSize = (if (compact) 38f else 46f) * density
            val unitTextSize = 15f * density
            val signDiameter = 44f * density

            val speedVal = max(0, speedKmh.roundToInt()).toString()
            val unitVal = CarUiSupport.speedUnit(languageCode)
            speedPaint.textSize = speedTextSize
            unitPaint.textSize = unitTextSize

            val speedColW = max(
                max(speedPaint.measureText("888"), speedPaint.measureText(speedVal)),
                unitPaint.measureText(unitVal),
            )
            speedPaint.getFontMetrics(fontMetrics)
            val speedCapH = -fontMetrics.ascent * 0.78f
            unitPaint.getFontMetrics(fontMetrics)
            val unitCapH = -fontMetrics.ascent * 0.80f

            val activeLimit = limitKmh?.takeIf { it > 0 }
            val speedContentH = speedCapH + tight + unitCapH
            val panelH = max(speedContentH + inset * 2f, signDiameter + inset * 2f)
            val speedPanelW = edge + speedColW + (if (activeLimit != null) gap + signDiameter + inset else edge)

            if (safeArea.width() < speedPanelW + edge * 2f || safeArea.height() < panelH + edge * 2f) return

            // 1. Блок скорости (+ знак ограничения) в правом нижнем углу stableArea
            val speedRight = safeArea.right - edge
            val bottom = safeArea.bottom - edge
            val speedLeft = speedRight - speedPanelW
            val top = bottom - panelH
            panelRect.set(speedLeft, top, speedRight, bottom)

            bgPaint.color = if (isOverspeeding) dangerFill else surfaceColor
            borderPaint.strokeWidth = borderW
            borderPaint.color = edgeColor
            canvas.drawRoundRect(panelRect, cornerR, cornerR, bgPaint)
            canvas.drawRoundRect(panelRect, cornerR, cornerR, borderPaint)

            val speedCenterX = speedLeft + edge + speedColW * 0.5f
            val contentTop = top + (panelH - speedContentH) * 0.5f
            speedPaint.color = if (isOverspeeding) Color.WHITE else primaryColor
            unitPaint.color = if (isOverspeeding) Color.WHITE else secondaryColor
            canvas.drawText(speedVal, speedCenterX, contentTop + speedCapH, speedPaint)
            canvas.drawText(unitVal, speedCenterX, contentTop + speedCapH + tight + unitCapH, unitPaint)

            // Круглый знак ограничения скорости — БЕЗ колец превышения и свечений (§4.3)
            if (activeLimit != null) {
                val cx = speedRight - inset - signDiameter * 0.5f
                val cy = panelRect.centerY()
                val r = signDiameter * 0.5f
                val ringWidth = 4f * density

                signRingPaint.strokeWidth = ringWidth
                canvas.drawCircle(cx, cy, r, signFillPaint)
                canvas.drawCircle(cx, cy, r - ringWidth * 0.5f, signRingPaint)

                limitPaint.textSize = (if (activeLimit >= 100) 15f else 19f) * density
                limitPaint.getFontMetrics(fontMetrics)
                val baseline = cy - (fontMetrics.ascent + fontMetrics.descent) * 0.5f
                canvas.drawText(activeLimit.toString(), cx, baseline, limitPaint)
            }

            // Свободное место левее блока скорости внутри stableArea
            val leftAreaRight = speedLeft - gap
            val leftAreaLeft = safeArea.left + edge
            val availLeftW = leftAreaRight - leftAreaLeft
            if (availLeftW < 96f * density) return

            // 2A. Прибытие при активном маршруте: время первым (11:46), остаток вторым (24 мин · 18 км / 24 daq · 18 km),
            //     строго в локали приложения, БЕЗ плитки «флаг» (§4.3). Улица при ведении скрыта всегда.
            if (hasActiveRoute) {
                if (arrivalEpochSec != null) {
                    val clockStr = RadarFormatting.clockTime(arrivalEpochSec)
                    val remStr = CarUiSupport.remainingSummary(remainingSeconds, remainingMeters, languageCode)

                    arrivalClockPaint.textSize = (if (compact) 24f else 30f) * density
                    arrivalClockPaint.color = primaryColor
                    arrivalSubPaint.textSize = 15f * density
                    arrivalSubPaint.color = secondaryColor

                    val textW = max(arrivalClockPaint.measureText(clockStr), arrivalSubPaint.measureText(remStr))
                    val arrW = textW + edge * 2f
                    if (arrW <= availLeftW) {
                        val arrLeft = leftAreaRight - arrW
                        panelRect.set(arrLeft, top, leftAreaRight, bottom)
                        bgPaint.color = surfaceColor
                        canvas.drawRoundRect(panelRect, cornerR, cornerR, bgPaint)
                        canvas.drawRoundRect(panelRect, cornerR, cornerR, borderPaint)

                        arrivalClockPaint.getFontMetrics(fontMetrics)
                        val clockCapH = -fontMetrics.ascent * 0.78f
                        arrivalSubPaint.getFontMetrics(fontMetrics)
                        val subCapH = -fontMetrics.ascent * 0.80f
                        val totalTextH = clockCapH + tight + subCapH
                        val textTop = top + (panelH - totalTextH) * 0.5f
                        val textX = arrLeft + edge

                        canvas.drawText(clockStr, textX, textTop + clockCapH, arrivalClockPaint)
                        canvas.drawText(remStr, textX, textTop + clockCapH + tight + subCapH, arrivalSubPaint)
                    }
                }
                return
            }

            // 2B. Улица при свободной езде (скрыта при ведении): чистая строка 19sp SemiBold на cornerPanel 20dp,
            //     НЕ капсула и БЕЗ плитки «дорога» (§4.2–4.3)
            val cleanStreet = streetName?.trim()?.takeIf { it.isNotEmpty() } ?: return
            streetPaint.textSize = 19f * density
            streetPaint.color = primaryColor
            streetPaint.getFontMetrics(fontMetrics)
            val streetLineH = fontMetrics.descent - fontMetrics.ascent
            val streetPanelH = streetLineH + inset * 2f
            val maxStreetTextW = (availLeftW - edge * 2f).coerceAtLeast(0f)
            if (maxStreetTextW < 48f * density) return

            val ellipsized = TextUtils.ellipsize(cleanStreet, streetPaint, maxStreetTextW, TextUtils.TruncateAt.END)
            val measuredW = streetPaint.measureText(ellipsized, 0, ellipsized.length)
            val streetPanelW = min(availLeftW, measuredW + edge * 2f)

            val streetTop = bottom - streetPanelH
            panelRect.set(leftAreaLeft, streetTop, leftAreaLeft + streetPanelW, bottom)
            bgPaint.color = surfaceColor
            canvas.drawRoundRect(panelRect, cornerR, cornerR, bgPaint)
            canvas.drawRoundRect(panelRect, cornerR, cornerR, borderPaint)

            val streetBaseline = panelRect.centerY() - (fontMetrics.ascent + fontMetrics.descent) * 0.5f
            canvas.drawText(ellipsized, 0, ellipsized.length, leftAreaLeft + edge, streetBaseline, streetPaint)
        }
    }

    companion object {
        private const val TAG = "CarSurfaceRenderer"
        private const val VIRTUAL_DISPLAY_NAME = "RadarMapCar"
        private const val CAR_MAX_FPS = 30
        private const val MIN_ZOOM = 4.0
        private const val MAX_ZOOM = 19.0
        private const val RECENTER_DURATION_MS = 450
        private const val ZOOM_STEP_DURATION_MS = 260
        private const val STANDING_SPEED_THRESHOLD_KMH = 3.0
        private const val SUB_DEADBAND_PUCK_MOVE_METERS = 0.5
        private const val SUB_DEADBAND_PUCK_BEARING_DEG = 3.0
        private const val SUB_DEADBAND_PUCK_GLIDE_MS = 220
        private const val ACCURACY_HALO_EPS_METERS = 5.0
        private const val OVERVIEW_DURATION_MS = 550
        private const val FLING_DURATION_MS = 320
        private const val FLING_TIME_SECONDS = 0.22f
        private const val TAP_HIT_RADIUS_DP = 24f
        private const val OVERVIEW_EXTRA_PADDING_DP = 36f
        private const val FALLBACK_MIN_FRAME_MS = 250L
        private const val STREET_PROBE_INTERVAL_MS = 1_500L
        private const val STREET_PROBE_STEP_METERS = 15.0
        private const val STREET_PROBE_HALF_DP = 24f
        private val STREET_PROBE_LAYERS = arrayOf(
            "radar-roads",
            "radar-roads-stub",
            "radar-bridge",
            "radar-tunnel",
            "highway-name-major",
            "highway-name-minor",
        )
        private val STREET_KEYS_RU = arrayOf("name:ru", "name", "name:latin", "name:uz")
        private val STREET_KEYS_UZ = arrayOf("name:uz", "name:latin", "name", "name:ru")
    }
}
