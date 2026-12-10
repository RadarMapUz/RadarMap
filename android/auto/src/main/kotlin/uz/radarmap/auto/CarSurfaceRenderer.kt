package uz.radarmap.auto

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
import android.os.Bundle
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.View
import android.view.ViewGroup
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
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import uz.radarmap.data.AppSettingsState
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CameraZonePolicy
import uz.radarmap.domain.CngStationDto
import uz.radarmap.domain.DriveCamera
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.RouteCut
import uz.radarmap.domain.RouteHeading
import uz.radarmap.domain.RouteProjection
import uz.radarmap.domain.SpeedRingGate
import uz.radarmap.domain.StyleReloadPolicy
import uz.radarmap.domain.TileRelease
import uz.radarmap.domain.TrafficSnapshot
import uz.radarmap.domain.TripRecord
import uz.radarmap.domain.TripodHotspot
import uz.radarmap.location.LiveAlertState
import uz.radarmap.location.LiveRouteState
import uz.radarmap.location.LiveTelemetry
import uz.radarmap.location.LiveTripState
import uz.radarmap.map.AlternativeRoute
import uz.radarmap.map.CursorStyle as MapCursorStyle
import uz.radarmap.map.EngineDriveAsphalt
import uz.radarmap.map.EngineModernStyle
import uz.radarmap.map.EngineRouteLayers
import uz.radarmap.map.EngineRuntimeIcons
import uz.radarmap.map.EngineTileGuard
import uz.radarmap.map.MapIds
import uz.radarmap.map.MapStyleConfig
import java.util.concurrent.atomic.AtomicLong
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
    private val speedRingGate = SpeedRingGate.Gate()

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
    private var livePitchDeg: Double = 0.0
    private var liveCarShare: Double = AppConfig.CAR_NO_COURSE_ME_SHARE
    private var speedRingVisible: Boolean = false
    private var lastSpeedRingOver: Boolean? = null

    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: CarMapPresentation? = null
    private var mapView: MapView? = null
    private var mapLibreMap: MapLibreMap? = null
    private var mapStyle: Style? = null
    private var speedOverlayView: CarSpeedLimitOverlayView? = null
    private var useFallbackCanvas: Boolean = false

    private var currentStyleKey: String? = null
    private var lastStyleReloadSec: Double = Double.NEGATIVE_INFINITY
    private var styleConfig: MapStyleConfig = MapStyleConfig(carMode = true, driveMode = true)
    private var styleLoadedOnce: Boolean = false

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

    private val collectorJobs = ArrayList<Job>()
    private var styleLoadJob: Job? = null
    private var pendingStyleReloadJob: Job? = null
    private var asphaltDiffJob: Job? = null
    private var cameraBuildJob: Job? = null
    private var routeZoneBuildJob: Job? = null
    private var familiarBuildJob: Job? = null
    private var trafficBuildJob: Job? = null
    private var cursorLoadJob: Job? = null
    private var speedRingRecheckJob: Job? = null
    private val cameraBuildGen = AtomicLong(0L)
    private val routeZoneBuildGen = AtomicLong(0L)
    private val trafficBuildGen = AtomicLong(0L)
    private var cachedCameraSnapshot: EngineRouteLayers.CameraFeatureSnapshot? = null
    private var lastFallbackDrawMs: Long = 0L

    // Переиспользуемые примитивы резервного Canvas-рендерера (0 аллокаций в кадре)
    private val fallbackPillPainter = SpeedLimitPillPainter()
    private val fallbackRingRect = RectF()
    private val fallbackRingCasingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
    }
    private val fallbackRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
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
        speedOverlayView?.updateSafeArea(effectiveStableArea())
        if (useFallbackCanvas) renderFallbackCanvas(force = true)
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        if (stableArea.width() <= 0 || stableArea.height() <= 0) return
        this.stableArea = Rect(stableArea)
        speedOverlayView?.updateSafeArea(effectiveStableArea())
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
        mapView?.onPause()
    }

    override fun onStop(owner: LifecycleOwner) {
        mapView?.onStop()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        stopCollectors()
        teardownSurfaceOnly()
    }

    // ==================== Публичные команды управления картой ====================

    fun onCarConfigurationChanged() {
        syncStyleIfNeeded()
        speedOverlayView?.updateTelemetry(
            speedKmh = latestTelemetry.speedKmh,
            limitKmh = latestTelemetry.currentLimitKmh,
            isOverspeeding = latestTelemetry.isOverspeeding,
            isDark = resolveIsDark(),
            languageCode = CarUiSupport.languageCode(latestSettings),
        )
        pushSpeedRingToOverlay()
        if (useFallbackCanvas) renderFallbackCanvas(force = true)
    }

    fun setPanMode(inPanMode: Boolean) {
        isInPanMode = inPanMode
        if (inPanMode) {
            breakFollowMode()
        }
    }

    fun recenter() {
        isInRouteOverview = false
        _isFollowing.value = true
        driveDirector.reset()
        val tel = latestTelemetry
        val pt = tel.snappedCoordinate ?: tel.coordinate ?: AppConfig.MAP_FALLBACK_CENTER
        followTelemetryOnMap(tel.copy(snappedCoordinate = pt), durationMs = RECENTER_DURATION_MS)
        if (useFallbackCanvas) renderFallbackCanvas(force = true)
    }

    fun zoomIn() {
        if (_isFollowing.value && !isInPanMode && !isInRouteOverview) {
            driveDirector.stepZoomBias(zoomIn = true)
            followTelemetryOnMap(latestTelemetry, durationMs = ZOOM_STEP_DURATION_MS)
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
            followTelemetryOnMap(latestTelemetry, durationMs = ZOOM_STEP_DURATION_MS)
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
        isInRouteOverview = true
        _isFollowing.value = false
        driveDirector.reset()
        updateSpeedRingState(over = null)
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
            val overlay = pres.speedOverlayView
            overlay.updateSafeArea(effectiveStableArea())
            overlay.updateTelemetry(
                speedKmh = latestTelemetry.speedKmh,
                limitKmh = latestTelemetry.currentLimitKmh,
                isOverspeeding = latestTelemetry.isOverspeeding,
                isDark = resolveIsDark(),
                languageCode = CarUiSupport.languageCode(latestSettings),
            )

            mv.onCreate(null)
            mv.onStart()
            mv.onResume()

            virtualDisplay = vd
            presentation = pres
            mapView = mv
            speedOverlayView = overlay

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
        livePitchDeg = initTilt
        val initPos = CameraPosition.Builder()
            .target(LatLng(initial.lat, initial.lon))
            .zoom(AppConfig.DRIVE_TIER_ZOOM_CAR_FAST)
            .bearing(latestTelemetry.course.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0)
            .tilt(initTilt)
            .padding(pad[0].toDouble(), pad[1].toDouble(), pad[2].toDouble(), pad[3].toDouble())
            .build()
        map.moveCamera(CameraUpdateFactory.newCameraPosition(initPos))
    }

    private fun teardownSurfaceOnly() {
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
        speedRingRecheckJob?.cancel()
        speedRingRecheckJob = null
        speedRingGate.reset()
        speedRingVisible = false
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
        speedOverlayView = null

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

    private fun buildDesiredStyleConfig(): MapStyleConfig {
        val isDark = resolveIsDark()
        val s = latestSettings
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
            useSeedOnly = env?.tileReleaseStore?.health?.isDown?.value == true,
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
            (prev.useSeedOnly && !next.useSeedOnly)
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
                prev.showBuildings3d != next.showBuildings3d
            ) {
                st.getLayer(MapIds.BASE_BUILDING_3D)?.setProperties(
                    PropertyFactory.visibility(if (next.showBuildings3d) Property.VISIBLE else Property.NONE),
                )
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
                    showHouses = cfg.showHouses,
                    showBuildings3d = cfg.showBuildings3d,
                    showPlaces = cfg.showPlaces,
                    driving = false,
                )
            }
            if (mapLibreMap !== m || currentStyleKey != key) return@launch

            m.setStyle(Style.Builder().fromJson(styleJson)) { loaded ->
                if (mapLibreMap !== m || currentStyleKey != key) return@setStyle
                mapStyle = loaded
                styleLoadedOnce = true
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

    private fun syncCamerasLayer(styleArg: Style? = mapStyle) {
        val st = styleArg ?: return
        if (!st.isFullyLoaded) return
        val alertCam = latestAlert.displayCamera ?: latestAlert.nearestCamera
        val alertId = resolveMapAlertCameraId()
        val pathIds = emptySet<Int>()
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
                isDark = isDark,
                familiarCameraIds = familiarIds,
                liveLookRevision = liveRev,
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
                    isDark = isDark,
                    familiarCameraIds = familiarIds,
                    liveLookRevision = liveRev,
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
        val pt = tel.snappedCoordinate ?: tel.coordinate
        val haloMeters = env?.locationEngine?.accuracyHaloMeters(allowed = true)
        val accPx = computeAccuracyPx(pt, haloMeters)
        val cursor = toMapCursorStyle(latestSettings.cursorStyle)
        if (cursor.drawableRes != null && st.getImage(cursor.iconName) == null) {
            cursorLoadJob?.cancel()
            cursorLoadJob = lifecycle.coroutineScope.launch(Dispatchers.Main.immediate) {
                withContext(Dispatchers.IO) {
                    EngineRuntimeIcons.preloadCursor(appContext, cursor)
                }
                val curSt = mapStyle?.takeIf { it === st && it.isFullyLoaded } ?: return@launch
                EngineRuntimeIcons.ensureCursorRegistered(appContext, curSt, cursor)
                val curTel = latestTelemetry
                val curPt = curTel.snappedCoordinate ?: curTel.coordinate
                val curHaloMeters = env?.locationEngine?.accuracyHaloMeters(allowed = true)
                routeLayers.updateUserPosition(
                    style = curSt,
                    point = curPt,
                    bearingDeg = curTel.course,
                    accuracyPx = computeAccuracyPx(curPt, curHaloMeters),
                    cursorStyle = toMapCursorStyle(latestSettings.cursorStyle),
                )
            }
            return
        }
        // Стрелка автомобиля ВСЕГДА использует живой GPS-курс `tel.course`
        routeLayers.updateUserPosition(
            style = st,
            point = pt,
            bearingDeg = tel.course,
            accuracyPx = accPx,
            cursorStyle = cursor,
        )
    }

    // ==================== Слежение за GPS (DriveCamera.Director, Screen.CAR, 55°) ====================

    private fun followTelemetryOnMap(tel: LiveTelemetry, durationMs: Int = FOLLOW_DURATION_MS) {
        val pt = tel.snappedCoordinate ?: tel.coordinate
        mapStyle?.let { syncUserPuckLayer(it) }
        updateSpeedRingState(over = env?.locationEngine?.speedRingOver(allowed = true))
        if (!_isFollowing.value || isInRouteOverview || pt == null || !pt.isValid) return
        val m = mapLibreMap ?: return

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
        val nowSec = System.nanoTime() / 1_000_000_000.0
        val observedCourse = driveDirector.observe(
            speedKmh = tel.speedKmh,
            course = rawCameraCourse,
            atSec = nowSec,
            standsAtStart = latestTrip.isActive,
        )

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
        val mapBearing = if (hasCourse) observedCourse % 360.0 else 0.0
        val carShare = if (hasCourse) smooth.carShare else AppConfig.CAR_NO_COURSE_ME_SHARE
        livePitchDeg = smooth.pitchDegrees
        liveCarShare = carShare
        pushSpeedRingToOverlay()

        val spanMeters = DriveCamera.span(smooth.zoom, viewHeightDp, pt.lat)
        val aheadMeters = if (hasCourse) {
            DriveCamera.centreAhead(spanMeters, carShare, smooth.pitchDegrees)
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
            .zoom(smooth.zoom.coerceIn(MIN_ZOOM, MAX_ZOOM))
            .bearing(mapBearing)
            .tilt(smooth.pitchDegrees.coerceIn(0.0, AppConfig.ENGINE_MAP_PITCH_DEGREES))
            .padding(pad[0].toDouble(), pad[1].toDouble(), pad[2].toDouble(), pad[3].toDouble())
            .build()

        // КРИТИЧНО: easingInterpolator = false — линейное движение в темпе GPS-фиксов
        m.easeCamera(CameraUpdateFactory.newCameraPosition(cameraPos), durationMs.coerceAtLeast(0), false)
    }

    private fun updateSpeedRingState(over: Boolean?) {
        lastSpeedRingOver = over
        val pt = latestTelemetry.snappedCoordinate ?: latestTelemetry.coordinate
        val cursorVisible = pt != null && pt.isValid && !isInRouteOverview && _isFollowing.value
        val nowSec = System.nanoTime() / 1_000_000_000.0
        val nextOn = speedRingGate.update(over = over, visible = cursorVisible, nowSec = nowSec)
        if (speedRingVisible != nextOn) {
            speedRingVisible = nextOn
        }
        pushSpeedRingToOverlay()

        speedRingRecheckJob?.cancel()
        speedRingRecheckJob = null
        val waitSec = speedRingGate.secondsToChange(nowSec)
        if (waitSec != null && cursorVisible) {
            val waitMs = max(50L, (waitSec * 1000.0).toLong() + 20L)
            speedRingRecheckJob = lifecycle.coroutineScope.launch(Dispatchers.Main.immediate) {
                delay(waitMs)
                updateSpeedRingState(env?.locationEngine?.speedRingOver(allowed = true) ?: lastSpeedRingOver)
            }
        }
    }

    private fun pushSpeedRingToOverlay() {
        val overlay = speedOverlayView ?: return
        val vis = effectiveVisibleArea()
        val cx = vis.exactCenterX()
        val cy = vis.top + vis.height() * liveCarShare.toFloat().coerceIn(0.35f, 0.88f)
        val cursor = toMapCursorStyle(latestSettings.cursorStyle)
        val cw = if (cursor == MapCursorStyle.ARROW) 40.0 else 44.0
        val ch = if (cursor == MapCursorStyle.ARROW) 46.0 else 60.0
        overlay.updateSpeedRing(
            visible = speedRingVisible && _isFollowing.value && !isInRouteOverview,
            centerX = cx,
            centerY = cy,
            pitchDeg = livePitchDeg.toFloat(),
            cursorWidthDp = cw,
            cursorHeightDp = ch,
            isDark = resolveIsDark(),
        )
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
        if (_isFollowing.value) {
            _isFollowing.value = false
            driveDirector.reset()
            updateSpeedRingState(over = null)
        }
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
    }

    private fun startCollectorsIfNeeded() {
        if (collectorJobs.isNotEmpty()) return
        val e = env ?: return
        val scope = lifecycle.coroutineScope

        collectorJobs += scope.launch(Dispatchers.Main) {
            e.locationEngine.telemetry.collect { tel ->
                latestTelemetry = tel
                speedOverlayView?.updateTelemetry(
                    speedKmh = tel.speedKmh,
                    limitKmh = tel.currentLimitKmh,
                    isOverspeeding = tel.isOverspeeding,
                    isDark = resolveIsDark(),
                    languageCode = CarUiSupport.languageCode(latestSettings),
                )
                followTelemetryOnMap(tel)
                if (useFallbackCanvas) renderFallbackCanvas(force = false)
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            e.locationEngine.routeState.collect { route ->
                latestRoute = route
                syncStyleIfNeeded()
                syncRouteLayers()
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
                latestSettings = settings
                speedOverlayView?.updateTelemetry(
                    speedKmh = latestTelemetry.speedKmh,
                    limitKmh = latestTelemetry.currentLimitKmh,
                    isOverspeeding = latestTelemetry.isOverspeeding,
                    isDark = resolveIsDark(),
                    languageCode = CarUiSupport.languageCode(settings),
                )
                if (smartSilenceChanged) {
                    recomputeFamiliarCameraIds()
                }
                syncStyleIfNeeded()
                syncTrafficLayer()
                syncTripodHotspotsLayer()
                syncUserPuckLayer()
                pushSpeedRingToOverlay()
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            CarThemeSource.revision.collect {
                syncStyleIfNeeded()
                pushSpeedRingToOverlay()
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            e.tileReleaseStore.release.collect { release ->
                latestRelease = release
                syncStyleIfNeeded()
            }
        }
    }

    private fun stopCollectors() {
        for (job in collectorJobs) job.cancel()
        collectorJobs.clear()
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

            // Кольцо превышения скорости вокруг стрелки автомобиля (резервный Canvas)
            if (speedRingVisible && _isFollowing.value && !isInRouteOverview) {
                val fbDensity = max(1f, surfaceDpi.toFloat() / DisplayMetrics.DENSITY_DEFAULT)
                val rx = SpeedRingGate.radiusDp(40.0, 46.0).toFloat() * fbDensity
                val ry = rx * 0.72f
                fallbackRingRect.set(cx - rx, cy - ry, cx + rx, cy + ry)
                fallbackRingCasingPaint.strokeWidth = AppConfig.SPEED_RING_CASING_WIDTH.toFloat() * fbDensity
                fallbackRingCasingPaint.alpha = (255f * AppConfig.SPEED_RING_CASING_ALPHA.toFloat()).roundToInt()
                fallbackRingPaint.color = if (isDark) 0xFFFF7A70.toInt() else 0xFFC62828.toInt()
                fallbackRingPaint.strokeWidth = AppConfig.SPEED_RING_LINE_WIDTH.toFloat() * fbDensity
                canvas.drawOval(fallbackRingRect, fallbackRingCasingPaint)
                canvas.drawOval(fallbackRingRect, fallbackRingPaint)
            }

            // Стрелка автомобиля
            fallbackPuckPath.rewind()
            fallbackPuckPath.moveTo(cx, cy - 22f)
            fallbackPuckPath.lineTo(cx + 16f, cy + 16f)
            fallbackPuckPath.lineTo(cx, cy + 8f)
            fallbackPuckPath.lineTo(cx - 16f, cy + 16f)
            fallbackPuckPath.close()
            canvas.drawPath(fallbackPuckPath, fallbackPuckFillPaint)
            canvas.drawPath(fallbackPuckPath, fallbackPuckStrokePaint)

            // Компактная плашка скорости и лимита внутри stableArea
            fallbackPillPainter.draw(
                canvas = canvas,
                safeArea = effectiveStableArea(),
                density = max(1f, surfaceDpi.toFloat() / DisplayMetrics.DENSITY_DEFAULT),
                speedKmh = latestTelemetry.speedKmh,
                limitKmh = latestTelemetry.currentLimitKmh,
                isOverspeeding = latestTelemetry.isOverspeeding,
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

    /** Встроенная `Presentation` для рендеринга MapLibre + плашки скорости на виртуальном дисплее машины. */
    private class CarMapPresentation(
        outerContext: Context,
        display: Display,
    ) : Presentation(outerContext, display) {

        lateinit var mapView: MapView
            private set
        lateinit var speedOverlayView: CarSpeedLimitOverlayView
            private set

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            val root = FrameLayout(context)
            val options = MapLibreMapOptions.createFromAttributes(context).textureMode(true)
            mapView = MapView(context, options)
            speedOverlayView = CarSpeedLimitOverlayView(context)

            root.addView(
                mapView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            root.addView(
                speedOverlayView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            setContentView(root)
        }
    }

    /**
     * Лёгкий оверлей поверх MapView, рисующий компактную плашку скорости и круглый знак
     * ограничения строго внутри правого нижнего угла `stableArea` (требования Android Auto Quality).
     * Все [Paint], [Typeface], [RectF], [Rect] и [Path] переиспользуются без аллокаций в `onDraw()`.
     */
    private class CarSpeedLimitOverlayView(context: Context) : View(context) {
        private val safeArea: Rect = Rect()
        private val drawArea: Rect = Rect()
        private val pillPainter = SpeedLimitPillPainter()
        private var speedKmh: Double = 0.0
        private var limitKmh: Int? = null
        private var isOverspeeding: Boolean = false
        private var isDark: Boolean = true
        private var languageCode: String = "ru"

        // Перспективное кольцо превышения скорости (0 аллокаций в onDraw)
        private val speedRingRect = RectF()
        private val speedRingCasingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
        }
        private val speedRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private var speedRingTargetOn: Boolean = false
        private var speedRingAlpha: Float = 0f
        private var speedRingAnimFrom: Float = 0f
        private var speedRingAnimStartMs: Long = 0L
        private var speedRingAnimating: Boolean = false
        private var speedRingCx: Float = 0f
        private var speedRingCy: Float = 0f
        private var speedRingPitchDeg: Float = 0f
        private var speedRingRadiusDp: Float = SpeedRingGate.radiusDp(40.0, 46.0).toFloat()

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

        fun updateSpeedRing(
            visible: Boolean,
            centerX: Float,
            centerY: Float,
            pitchDeg: Float,
            cursorWidthDp: Double,
            cursorHeightDp: Double,
            isDark: Boolean,
        ) {
            val radiusDp = SpeedRingGate.radiusDp(cursorWidthDp, cursorHeightDp).toFloat()
            val geomChanged = speedRingCx != centerX || speedRingCy != centerY ||
                speedRingPitchDeg != pitchDeg || speedRingRadiusDp != radiusDp || this.isDark != isDark
            val visibilityChanged = speedRingTargetOn != visible
            if (!geomChanged && !visibilityChanged) return

            speedRingCx = centerX
            speedRingCy = centerY
            speedRingPitchDeg = pitchDeg
            speedRingRadiusDp = radiusDp
            this.isDark = isDark
            if (visibilityChanged) {
                speedRingTargetOn = visible
                speedRingAnimFrom = speedRingAlpha
                speedRingAnimStartMs = SystemClock.uptimeMillis()
                speedRingAnimating = true
            }
            invalidate()
        }

        fun updateTelemetry(
            speedKmh: Double,
            limitKmh: Int?,
            isOverspeeding: Boolean,
            isDark: Boolean,
            languageCode: String,
        ) {
            val roundedSpeed = speedKmh.roundToInt()
            if (this.speedKmh.roundToInt() == roundedSpeed &&
                this.limitKmh == limitKmh &&
                this.isOverspeeding == isOverspeeding &&
                this.isDark == isDark &&
                this.languageCode == languageCode
            ) return
            this.speedKmh = speedKmh
            this.limitKmh = limitKmh
            this.isOverspeeding = isOverspeeding
            this.isDark = isDark
            this.languageCode = languageCode
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val density = max(1f, resources.displayMetrics.density)

            if (speedRingAnimating) {
                val fadeMs = max(1f, (AppConfig.SPEED_RING_FADE_SECONDS * 1000.0).toFloat())
                val t = ((SystemClock.uptimeMillis() - speedRingAnimStartMs).toFloat() / fadeMs).coerceIn(0f, 1f)
                val target = if (speedRingTargetOn) 1f else 0f
                speedRingAlpha = speedRingAnimFrom + (target - speedRingAnimFrom) * t
                if (t >= 1f) {
                    speedRingAlpha = target
                    speedRingAnimating = false
                } else {
                    postInvalidateOnAnimation()
                }
            }
            if (speedRingAlpha > 0.005f && speedRingCx > 0f && speedRingCy > 0f) {
                val rx = speedRingRadiusDp * density
                val squash = cos(Math.toRadians(speedRingPitchDeg.toDouble().coerceIn(0.0, 80.0)))
                    .toFloat()
                    .coerceAtLeast(0.28f)
                val ry = rx * squash
                speedRingRect.set(speedRingCx - rx, speedRingCy - ry, speedRingCx + rx, speedRingCy + ry)

                speedRingCasingPaint.strokeWidth = AppConfig.SPEED_RING_CASING_WIDTH.toFloat() * density
                speedRingCasingPaint.alpha =
                    (255f * AppConfig.SPEED_RING_CASING_ALPHA.toFloat() * speedRingAlpha).roundToInt().coerceIn(0, 255)
                speedRingPaint.color = if (isDark) 0xFFFF7A70.toInt() else 0xFFC62828.toInt()
                speedRingPaint.strokeWidth = AppConfig.SPEED_RING_LINE_WIDTH.toFloat() * density
                speedRingPaint.alpha = (255f * speedRingAlpha).roundToInt().coerceIn(0, 255)

                canvas.drawOval(speedRingRect, speedRingCasingPaint)
                canvas.drawOval(speedRingRect, speedRingPaint)
            }

            val area = if (!safeArea.isEmpty) {
                safeArea
            } else {
                drawArea.set(0, 0, width, height)
                drawArea
            }
            if (area.width() <= 0 || area.height() <= 0) return
            pillPainter.draw(
                canvas = canvas,
                safeArea = area,
                density = density,
                speedKmh = speedKmh,
                limitKmh = limitKmh,
                isOverspeeding = isOverspeeding,
                isDark = isDark,
                languageCode = languageCode,
            )
        }
    }

    /** Переиспользуемый рисовальщик плашки скорости + знака ограничения (0 аллокаций в `onDraw`). */
    private class SpeedLimitPillPainter {
        private val boldTypeface: Typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        private val normalTypeface: Typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        private val pillRect = RectF()
        private val pillPath = Path()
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
            typeface = normalTypeface
            textAlign = Paint.Align.CENTER
        }
        private val signFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        private val signRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = CarIconFactory.COLOR_DANGER
        }
        private val limitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = CarIconFactory.COLOR_DARK_INK
            typeface = boldTypeface
            textAlign = Paint.Align.CENTER
            fontFeatureSettings = "tnum"
        }

        fun draw(
            canvas: Canvas,
            safeArea: Rect,
            density: Float,
            speedKmh: Double,
            limitKmh: Int?,
            isOverspeeding: Boolean,
            isDark: Boolean,
            languageCode: String,
        ) {
            val margin = 14f * density
            val pillH = 56f * density
            val signDiameter = 44f * density
            val limit = limitKmh
            val hasLimit = limit != null && limit > 0
            val pillW = (if (hasLimit) 132f else 82f) * density

            // Не рисуем, если безопасная область слишком узкая
            if (safeArea.width() < pillW + margin * 2f || safeArea.height() < pillH + margin * 2f) return

            val right = safeArea.right - margin
            val bottom = safeArea.bottom - margin
            val left = right - pillW
            val top = bottom - pillH
            pillRect.set(left, top, right, bottom)
            val cornerR = pillH * 0.5f

            bgPaint.color = when {
                isOverspeeding -> CarIconFactory.COLOR_DANGER
                isDark -> 0xE614181D.toInt()
                else -> 0xF2FFFFFF.toInt()
            }
            borderPaint.strokeWidth = 1.5f * density
            borderPaint.color = when {
                isOverspeeding -> 0x66FFFFFF
                isDark -> 0x33FFFFFF
                else -> 0x26000000
            }
            pillPath.rewind()
            pillPath.addRoundRect(pillRect, cornerR, cornerR, Path.Direction.CW)
            canvas.drawPath(pillPath, bgPaint)
            canvas.drawPath(pillPath, borderPaint)

            // Цифра скорости + единица измерения (слева в капсуле)
            val speedCenterX = if (hasLimit) left + 40f * density else pillRect.centerX()
            val textColor = if (isOverspeeding || isDark) Color.WHITE else CarIconFactory.COLOR_DARK_INK
            val subColor = if (isOverspeeding) 0xE6FFFFFF.toInt() else if (isDark) 0xB3FFFFFF.toInt() else 0xFF5C5B57.toInt()

            speedPaint.color = textColor
            speedPaint.textSize = 24f * density
            unitPaint.color = subColor
            unitPaint.textSize = 10.5f * density

            val speedVal = max(0, speedKmh.roundToInt()).toString()
            canvas.drawText(speedVal, speedCenterX, top + 31f * density, speedPaint)
            canvas.drawText(RadarFormatting.speedUnit(languageCode), speedCenterX, top + 46f * density, unitPaint)

            // Круглый знак ограничения скорости (белый круг + красная кайма)
            if (hasLimit && limit != null) {
                val cx = right - signDiameter * 0.5f - 6f * density
                val cy = pillRect.centerY()
                val r = signDiameter * 0.5f
                val ringWidth = 4.2f * density

                signRingPaint.strokeWidth = ringWidth
                canvas.drawCircle(cx, cy, r, signFillPaint)
                canvas.drawCircle(cx, cy, r - ringWidth * 0.5f, signRingPaint)

                limitPaint.textSize = (if (limit >= 100) 15f else 18f) * density
                limitPaint.getFontMetrics(fontMetrics)
                val baseline = cy - (fontMetrics.ascent + fontMetrics.descent) * 0.5f
                canvas.drawText(limit.toString(), cx, baseline, limitPaint)
            }
        }
    }

    companion object {
        private const val TAG = "CarSurfaceRenderer"
        private const val VIRTUAL_DISPLAY_NAME = "RadarMapCar"
        private const val CAR_MAX_FPS = 30
        private const val MIN_ZOOM = 4.0
        private const val MAX_ZOOM = 19.0
        private const val FOLLOW_DURATION_MS = 950
        private const val RECENTER_DURATION_MS = 450
        private const val ZOOM_STEP_DURATION_MS = 260
        private const val OVERVIEW_DURATION_MS = 550
        private const val FLING_DURATION_MS = 320
        private const val FLING_TIME_SECONDS = 0.22f
        private const val TAP_HIT_RADIUS_DP = 24f
        private const val OVERVIEW_EXTRA_PADDING_DP = 36f
        private const val FALLBACK_MIN_FRAME_MS = 250L
    }
}
