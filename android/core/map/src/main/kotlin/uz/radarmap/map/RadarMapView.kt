package uz.radarmap.map

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.RectF
import android.view.animation.LinearInterpolator
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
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
import uz.radarmap.designsystem.RadarPalette
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CameraZonePolicy
import uz.radarmap.domain.CngStationDto
import uz.radarmap.domain.DriveCamera
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.SpeedRingGate
import uz.radarmap.domain.StyleReloadPolicy
import uz.radarmap.domain.TileRelease
import uz.radarmap.domain.TrafficEdge
import uz.radarmap.domain.TrafficSnapshot
import uz.radarmap.domain.TripScreenLayout
import uz.radarmap.domain.TripodHotspot
import uz.radarmap.network.TileReleaseStore
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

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
    val isOffline: Boolean = false,
    val thermalReduced: Boolean = false,
) {
    /** Ключ полной перезагрузки JSON-стиля (смена driveMode/drive3d/thermalReduced НЕ перезагружает стиль!). */
    fun styleReloadKey(): String = buildString {
        append(isDark).append('|')
        append(showBuildings3d).append('|')
        append(showHouses).append('|')
        append(showPlaces).append('|')
        append(labelLanguage).append('|')
        append(release?.version ?: -1).append('|')
        append(useSeedOnly).append('|')
        append(offlineOmtFile?.absolutePath ?: "-").append('|')
        append(offlineMvtFile?.absolutePath ?: "-").append('|')
        append(isOffline)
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
    private val driveDirector = DriveCamera.Director()
    private val speedRingGate = SpeedRingGate.Gate()

    private val _cameraPosition = MutableStateFlow(MapCameraSnapshot())
    val cameraPosition: StateFlow<MapCameraSnapshot> = _cameraPosition.asStateFlow()

    // Лёгкие snapshot-состояния для draw-фазы оверлеев (0 рекомпозиций при 60 FPS движении камеры)
    private val _liveBearing = mutableFloatStateOf(0f)
    val liveBearing: Float get() = _liveBearing.floatValue

    private val _livePitch = mutableFloatStateOf(0f)
    val livePitch: Float get() = _livePitch.floatValue

    private val _liveCarAnchorY = mutableFloatStateOf(DEFAULT_CAR_ANCHOR_Y)
    internal val liveCarAnchorY: Float get() = _liveCarAnchorY.floatValue

    private val _liveCursorStyle = mutableStateOf(CursorStyle.ARROW)
    internal val liveCursorStyle: CursorStyle get() = _liveCursorStyle.value

    private val _isNorthUp = MutableStateFlow(true)
    val isNorthUp: StateFlow<Boolean> = _isNorthUp.asStateFlow()

    private val _isFollowing = MutableStateFlow(true)
    val isFollowing: StateFlow<Boolean> = _isFollowing.asStateFlow()

    private val _isStyleLoaded = MutableStateFlow(false)
    val isStyleLoaded: StateFlow<Boolean> = _isStyleLoaded.asStateFlow()

    private val _carAnchorYFraction = MutableStateFlow(DEFAULT_CAR_ANCHOR_Y)
    val carAnchorYFraction: StateFlow<Float> = _carAnchorYFraction.asStateFlow()

    private val _isFrameParked = MutableStateFlow(false)
    val isFrameParked: StateFlow<Boolean> = _isFrameParked.asStateFlow()

    private val _speedRingVisible = MutableStateFlow(false)
    val speedRingVisible: StateFlow<Boolean> = _speedRingVisible.asStateFlow()

    // Внутренний корутинный scope контроллера для IO/Default подготовки стиля и GeoJSON
    private var controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var styleLoadJob: Job? = null
    private var pendingStyleReloadJob: Job? = null
    private var asphaltDiffJob: Job? = null
    private var cameraBuildJob: Job? = null
    private var trafficBuildJob: Job? = null
    private var cursorLoadJob: Job? = null
    private var speedRingRecheckJob: Job? = null
    private val cameraBuildGen = AtomicLong(0L)
    private val trafficBuildGen = AtomicLong(0L)
    private var cachedCameraSnapshot: EngineRouteLayers.CameraFeatureSnapshot? = null
    private var lastSpeedRingOver: Boolean? = null
    private var wasTripActive: Boolean = false

    // Ссылки на последний стиль, в который были загружены слои (пропуск избыточных JNI-вызовов)
    private var uploadedCamerasStyle: Style? = null
    private var uploadedTrafficStyle: Style? = null
    private var uploadedDestinationStyle: Style? = null
    private var uploadedParkedCarStyle: Style? = null
    private var uploadedAlternativesStyle: Style? = null
    private var uploadedTripodsStyle: Style? = null
    private var uploadedCameraZoneStyle: Style? = null
    private var uploadedCngStyle: Style? = null
    private var uploadedPoisStyle: Style? = null
    private var uploadedCursorStyle: Style? = null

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
    private var cachedFamiliarCameraIds: Set<Int> = emptySet()
    private var cachedOwnReportIds: Set<Int> = emptySet()
    private var cachedLiveLookRevision: Int = 0
    private var cachedDrivingCourseDeg: Double? = null

    private var cachedRouteCoords: List<GeoPoint> = emptyList()
    private var cachedRouteProgress: Double = 0.0
    private var cachedManeuverAlong: Double? = null
    private var cachedRouteTraffic: List<TrafficEdge> = emptyList()
    private var cachedRouteCameraZones: List<CameraZonePolicy.RouteZone> = emptyList()
    private var cachedRouteAlertCameraId: Int? = null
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

    // Синхронный 60fps glide курсора и состояние мёртвой зоны камеры слежения
    private var displayedUserPoint: GeoPoint? = null
    private var displayedUserBearing: Double = 0.0
    private var displayedUserAccuracyMeters: Double = 0.0
    private var puckGlideAnimator: ValueAnimator? = null

    private var cameraPlaced: Boolean = false
    private var lastFollowElapsedMs: Long? = null
    private var lastCamPoint: GeoPoint? = null
    private var lastCamBearing: Double = 0.0
    private var lastCamZoom: Double = 0.0
    private var lastCamPitch: Double = 0.0
    private var lastCamAnchorY: Double = DEFAULT_CAR_ANCHOR_Y.toDouble()
    private var lastCamNorthUp: Boolean = true
    private var hasEverHadCourse: Boolean = false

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
        if (!controllerScope.isActive) {
            controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        }
        stopPositionGlide()
        cameraPlaced = false
        lastFollowElapsedMs = null
        lastCamPoint = null
        hasEverHadCourse = false
        val appCtx = context.applicationContext
        appContext = appCtx
        mapView = view
        map = mapLibreMap
        if (!hasExplicitStyleConfig) {
            styleConfig = styleConfig.copy(isDark = initialIsDark, drive3d = initialDrive3d)
        }

        mapLibreMap.setMaxPitchPreference(AppConfig.ENGINE_MAP_PITCH_DEGREES)
        mapLibreMap.setMaxZoomPreference(ENGINE_MAX_ZOOM)
        runCatching {
            @Suppress("DEPRECATION")
            mapLibreMap.setPrefetchesTiles(true)
            mapLibreMap.setPrefetchZoomDelta(2)
        }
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
        publishCameraSnapshot(mapLibreMap, force = true)

        mapLibreMap.addOnCameraMoveStartedListener { reason ->
            if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                stopPositionGlide()
                if (_isFollowing.value) {
                    _isFollowing.value = false
                    resetCameraDirector()
                }
                onUserGesture().invoke()
            }
        }
        mapLibreMap.addOnCameraMoveListener {
            publishCameraSnapshot(mapLibreMap, force = false)
        }
        mapLibreMap.addOnCameraIdleListener {
            publishCameraSnapshot(mapLibreMap, force = true)
        }
        mapLibreMap.addOnMapClickListener { latLng ->
            val result = resolveTap(mapLibreMap, appCtx, latLng)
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

    internal fun onPause() {
        stopPositionGlide()
    }

    internal fun detach() {
        stopPositionGlide()
        cameraPlaced = false
        lastFollowElapsedMs = null
        lastCamPoint = null
        hasEverHadCourse = false
        styleLoadJob?.cancel()
        styleLoadJob = null
        pendingStyleReloadJob?.cancel()
        pendingStyleReloadJob = null
        asphaltDiffJob?.cancel()
        asphaltDiffJob = null
        cameraBuildJob?.cancel()
        cameraBuildJob = null
        trafficBuildJob?.cancel()
        trafficBuildJob = null
        cursorLoadJob?.cancel()
        cursorLoadJob = null
        speedRingRecheckJob?.cancel()
        speedRingRecheckJob = null
        speedRingGate.reset()
        _speedRingVisible.value = false
        controllerScope.cancel()
        resetUploadedStyleRefs()
        style = null
        map = null
        mapView = null
        _isStyleLoaded.value = false
    }

    // --- Управление камерой ---

    /** Сбрасывает режиссёра камеры поездки и флаг замороженного стоячего кадра. */
    fun resetCameraDirector() {
        driveDirector.reset()
        lastFollowElapsedMs = null
        lastCamPoint = null
        if (_isFrameParked.value) {
            _isFrameParked.value = false
        }
    }

    /** Ручная поправка масштаба `+ / −` поверх ступеней скорости `DriveCamera.Director`. */
    fun adjustZoomBias(delta: Int) {
        if (delta == 0) return
        val zoomIn = delta > 0
        repeat(abs(delta).coerceAtMost(6)) {
            driveDirector.stepZoomBias(zoomIn = zoomIn)
        }
        val m = map ?: return
        val target = (m.cameraPosition.zoom + delta.toDouble()).coerceIn(MIN_ZOOM, ENGINE_MAX_ZOOM)
        m.easeCamera(CameraUpdateFactory.zoomTo(target), ZOOM_STEP_DURATION_MS, false)
    }

    /**
     * Обновляет вердикт превышения скорости для кольца вокруг значка «я» (`SpeedRingGate`):
     * `null` гасит кольцо мгновенно, `true`/`false` выдерживаются `2 с` с авто-перепроверкой стоя.
     */
    fun setSpeedRingOver(over: Boolean?) {
        lastSpeedRingOver = over
        val nowSec = System.nanoTime() / 1_000_000_000.0
        val on = speedRingGate.update(over = over, visible = cachedUserPoint != null, nowSec = nowSec)
        if (_speedRingVisible.value != on) {
            _speedRingVisible.value = on
        }
        scheduleSpeedRingRecheck(nowSec)
    }

    private fun scheduleSpeedRingRecheck(nowSec: Double) {
        speedRingRecheckJob?.cancel()
        speedRingRecheckJob = null
        val delaySec = speedRingGate.secondsToChange(nowSec) ?: return
        val waitMs = max(50L, (delaySec * 1000.0).toLong() + 30L)
        speedRingRecheckJob = controllerScope.launch {
            delay(waitMs)
            val t = System.nanoTime() / 1_000_000_000.0
            val on = speedRingGate.update(
                over = lastSpeedRingOver,
                visible = cachedUserPoint != null,
                nowSec = t,
            )
            if (_speedRingVisible.value != on) {
                _speedRingVisible.value = on
            }
            if (speedRingGate.secondsToChange(t) != null) {
                scheduleSpeedRingRecheck(t)
            }
        }
    }

    /**
     * Линейное слежение за GPS-позицией автомобиля (`easeCamera(..., durationMs, false)`).
     * Автоматически рассчитывает зум/наклон по [DriveCamera.Director] (55°, 3 ступени скорости,
     * стоянка, пол 16.5 на плоской городской карте) и сдвигает центр вперёд на [DriveCamera.centreAhead].
     *
     * Стрелка курсора ВСЕГДА использует живой [bearingDeg]; камера карты поворачивается по
     * `[cameraBearingDeg] ?: [bearingDeg]` (чтобы `RouteHeading` вращал только карту в поездке).
     */
    fun followLocation(
        point: GeoPoint,
        bearingDeg: Double,
        speedKmh: Double,
        maneuverDistanceMeters: Double? = null,
        pitchAllowed: Boolean = true,
        northUp: Boolean = false,
        accuracyMeters: Double = 0.0,
        durationMs: Int? = null,
        cameraBearingDeg: Double? = null,
        clearTop: Double = 0.0,
        clearBottom: Double = 0.0,
        carYOverride: Double? = null,
        isTripActive: Boolean = false,
        accuracyHaloMeters: Double? = null,
    ) {
        val accHalo = accuracyHaloMeters ?: accuracyMeters
        if (!_isFollowing.value) {
            setUserPosition(point, bearingDeg, accHalo)
            return
        }
        val m = map
        val view = mapView
        if (m == null || view == null) {
            setUserPosition(point, bearingDeg, accHalo)
            return
        }

        if (wasTripActive != isTripActive) {
            driveDirector.onTripChanged(wasTrip = wasTripActive, isTrip = isTripActive, isCar = false)
            wasTripActive = isTripActive
        }

        val density = max(1f, view.resources.displayMetrics.density)
        val viewHeightDp = max(300.0, view.height.toDouble() / density)
        val viewWidthDp = max(200.0, view.width.toDouble() / density)
        val nowNanos = System.nanoTime()
        val nowSec = nowNanos / 1_000_000_000.0
        val nowElapsedMs = nowNanos / 1_000_000L

        val rawCamBearing = cameraBearingDeg ?: bearingDeg
        val directedCourse = driveDirector.observe(
            speedKmh = speedKmh,
            course = rawCamBearing,
            atSec = nowSec,
            standsAtStart = isTripActive,
        )
        val frameParked = driveDirector.standing
        if (_isFrameParked.value != frameParked) {
            _isFrameParked.value = frameParked
        }
        val standingNow = frameParked || !speedKmh.isFinite() || speedKmh < STANDING_SPEED_THRESHOLD_KMH

        val resolvedCourse = when {
            directedCourse.isFinite() && directedCourse >= 0.0 -> directedCourse
            cameraBearingDeg != null && cameraBearingDeg.isFinite() && cameraBearingDeg >= 0.0 -> cameraBearingDeg
            else -> -1.0
        }
        val hasCourse = resolvedCourse.isFinite() && resolvedCourse >= 0.0
        if (hasCourse) hasEverHadCourse = true
        val effectiveHasCourse = hasCourse || (!northUp && hasEverHadCourse)
        val mapBearing = when {
            northUp -> 0.0
            hasCourse -> CameraMotionPolicy.normalizeBearing(
                CameraMotionPolicy.continuousHeading(resolvedCourse, lastCamBearing),
            )
            // Удерживаем последний курс вместо рывка на север (0°) при краткой потере курса GPS
            else -> lastCamBearing
        }

        val clear = DriveCamera.Clear(
            top = clearTop.coerceIn(0.0, 0.5),
            bottom = clearBottom.coerceIn(0.0, 0.5),
            width = viewWidthDp,
        )
        val carYFn: (Double) -> Double = when {
            carYOverride != null && carYOverride.isFinite() -> { _ -> carYOverride.coerceIn(0.35, 0.88) }
            clearTop > 0.0 || clearBottom > 0.0 -> { _ ->
                TripScreenLayout.phoneMeY(
                    viewHeight = viewHeightDp,
                    clearTop = clear.top,
                    clearBottom = clear.bottom,
                    cursorHalf = DEFAULT_CURSOR_HALF_DP,
                )
            }
            else -> { share -> share }
        }

        val smooth = driveDirector.step(
            speedKmh = speedKmh,
            maneuverDistance = maneuverDistanceMeters,
            pitchAllowed = pitchAllowed,
            maxPitch = AppConfig.DRIVE_FOLLOW_PITCH_DEGREES,
            screen = DriveCamera.Screen.PHONE,
            viewHeight = viewHeightDp,
            latitude = point.lat,
            clear = clear,
            carY = carYFn,
            atSec = nowSec,
        ).frame

        val effectiveCarY = carYFn(smooth.carShare)
        val anchorShare = effectiveCarY.toFloat()
        _liveCarAnchorY.floatValue = anchorShare
        _carAnchorYFraction.value = anchorShare

        val targetZoom = smooth.zoom.coerceIn(MIN_ZOOM, ENGINE_MAX_ZOOM)
        val targetPitch = smooth.pitchDegrees.coerceIn(0.0, AppConfig.ENGINE_MAP_PITCH_DEGREES)
        val targetPuckBearing = CameraMotionPolicy.normalizeBearing(
            CameraMotionPolicy.continuousHeading(bearingDeg, cachedUserBearing),
        )

        val cameraChanged = CameraMotionPolicy.shouldUpdateFollowCamera(
            prevPoint = lastCamPoint,
            nextPoint = point,
            prevBearing = lastCamBearing,
            nextBearing = mapBearing,
            prevZoom = lastCamZoom,
            nextZoom = targetZoom,
            prevPitch = lastCamPitch,
            nextPitch = targetPitch,
            prevAnchorY = lastCamAnchorY,
            nextAnchorY = effectiveCarY,
            prevNorthUp = lastCamNorthUp,
            nextNorthUp = northUp,
            isStanding = standingNow,
        )

        if (cameraChanged) {
            val actualDurationMs = if (durationMs != null) {
                if (cameraPlaced) durationMs.coerceAtLeast(0) else 0
            } else {
                CameraMotionPolicy.computeFollowDurationMs(
                    lastFollowMs = lastFollowElapsedMs,
                    nowMs = nowElapsedMs,
                    cameraPlaced = cameraPlaced,
                )
            }

            val spanMeters = DriveCamera.span(targetZoom, viewHeightDp, point.lat)
            val aheadMeters = if (effectiveHasCourse && !northUp) {
                DriveCamera.centreAhead(spanMeters, effectiveCarY, targetPitch)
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
                .zoom(targetZoom)
                .bearing(mapBearing)
                .tilt(targetPitch)
                .build()

            val update = CameraUpdateFactory.newCameraPosition(cameraPos)
            if (actualDurationMs == 0) {
                m.moveCamera(update)
            } else {
                // КРИТИЧНО: easingInterpolator = false -> линейное движение в темпе GPS-фиксов (никогда не animateCamera!)
                m.easeCamera(update, actualDurationMs, false)
            }

            cameraPlaced = true
            if (durationMs == null || lastFollowElapsedMs == null) {
                lastFollowElapsedMs = nowElapsedMs
            }
            lastCamPoint = point
            lastCamBearing = mapBearing
            lastCamZoom = targetZoom
            lastCamPitch = targetPitch
            lastCamAnchorY = effectiveCarY
            lastCamNorthUp = northUp

            // Не обрываем активный glide курсора, если пришёл интерфейсный сдвиг инсетов с той же точкой
            val isInsetOnlyReshift = durationMs != null &&
                puckGlideAnimator != null &&
                cachedUserPoint != null &&
                GeoMath.fastDistance(cachedUserPoint!!, point) < CameraMotionPolicy.PUCK_GLIDE_MIN_METERS
            if (!isInsetOnlyReshift) {
                val fromPoint = displayedUserPoint
                val fromBearing = displayedUserBearing
                updateCachedUserState(point, targetPuckBearing, accHalo)
                if (fromPoint != null && !CameraMotionPolicy.shouldSkipPuckGlide(fromPoint, point, actualDurationMs)) {
                    startPositionGlide(
                        fromPoint = fromPoint,
                        toPoint = point,
                        fromBearing = fromBearing,
                        toBearing = targetPuckBearing,
                        accuracyMeters = accHalo,
                        durationMs = actualDurationMs,
                    )
                } else {
                    stopPositionGlide()
                    renderUserPositionNow(point, targetPuckBearing, accHalo)
                }
            }
        } else if (!standingNow) {
            // Камера не вышла из мёртвой зоны — НЕ перезапускаем easeCamera, мягко подправляем курсор на ходу
            val curPt = displayedUserPoint
            val movedMeters = if (curPt != null) GeoMath.fastDistance(curPt, point) else Double.POSITIVE_INFINITY
            val bearingDiff = GeoMath.angleDifference(displayedUserBearing, targetPuckBearing)
            if (movedMeters >= SUB_DEADBAND_PUCK_MOVE_METERS || bearingDiff >= SUB_DEADBAND_PUCK_BEARING_DEG) {
                updateCachedUserState(point, targetPuckBearing, accHalo)
                if (curPt != null && !CameraMotionPolicy.shouldSkipPuckGlide(curPt, point, SUB_DEADBAND_PUCK_GLIDE_MS)) {
                    startPositionGlide(
                        fromPoint = curPt,
                        toPoint = point,
                        fromBearing = displayedUserBearing,
                        toBearing = targetPuckBearing,
                        accuracyMeters = accHalo,
                        durationMs = SUB_DEADBAND_PUCK_GLIDE_MS,
                    )
                } else {
                    stopPositionGlide()
                    renderUserPositionNow(point, targetPuckBearing, accHalo)
                }
            }
        } else if (puckGlideAnimator == null &&
            displayedUserPoint != null &&
            abs(accHalo - displayedUserAccuracyMeters) >= ACCURACY_HALO_EPS_METERS
        ) {
            cachedUserAccuracyMeters = accHalo
            renderUserPositionNow(displayedUserPoint, displayedUserBearing, accHalo)
        }
    }

    /** Возвращает камеру в режим слежения и центрирует на точке [point]. */
    fun recenter(
        point: GeoPoint,
        bearingDeg: Double = 0.0,
        zoom: Double = 16.5,
        pitchDeg: Double = 0.0,
        durationMs: Int = DEFAULT_TRANSITION_MS,
    ) {
        stopPositionGlide()
        _isFollowing.value = true
        resetCameraDirector()
        val m = map ?: return
        val resolvedBearing = if (bearingDeg.isFinite() && bearingDeg >= 0.0) {
            CameraMotionPolicy.normalizeBearing(bearingDeg)
        } else {
            lastCamBearing
        }
        lastCamBearing = resolvedBearing
        val pos = CameraPosition.Builder()
            .target(LatLng(point.lat, point.lon))
            .zoom(zoom.coerceIn(MIN_ZOOM, ENGINE_MAX_ZOOM))
            .bearing(resolvedBearing)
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
        stopPositionGlide()
        lastFollowElapsedMs = null
        lastCamPoint = null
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
        if (_isFollowing.value) {
            adjustZoomBias(+1)
            return
        }
        val m = map ?: return
        val target = min(ENGINE_MAX_ZOOM, m.cameraPosition.zoom + 1.0)
        m.easeCamera(CameraUpdateFactory.zoomTo(target), ZOOM_STEP_DURATION_MS, false)
    }

    fun zoomOut() {
        if (_isFollowing.value) {
            adjustZoomBias(-1)
            return
        }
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
        stopPositionGlide()
        _isFollowing.value = false
        resetCameraDirector()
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
        if (!enabled) {
            stopPositionGlide()
            resetCameraDirector()
        } else {
            lastFollowElapsedMs = null
            lastCamPoint = null
        }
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
        val keyChanged = currentStyleKey != desiredKey
        val urgentUpgrade = (prev.release == null && config.release != null) ||
            (prev.useSeedOnly && !config.useSeedOnly) ||
            (prev.offlineOmtFile != config.offlineOmtFile) ||
            (prev.offlineMvtFile != config.offlineMvtFile)
        val canReloadNow = allowImmediateStyleReload ||
            urgentUpgrade ||
            (nowSec - lastStyleReloadSec) >= styleReloadMinGapSec ||
            StyleReloadPolicy.shouldReload(currentStyleKey, desiredKey, lastStyleReloadSec, nowSec)

        if (keyChanged && canReloadNow) {
            pendingStyleReloadJob?.cancel()
            pendingStyleReloadJob = null
            loadStyleNow(force = false)
        } else if (keyChanged) {
            // Не теряем смену стиля внутри MIN_RELOAD_GAP_SECONDS — догружаем сразу по истечении окна!
            val waitMs = ((styleReloadMinGapSec - (nowSec - lastStyleReloadSec)).coerceAtLeast(0.05) * 1000.0).toLong()
            pendingStyleReloadJob?.cancel()
            pendingStyleReloadJob = controllerScope.launch {
                delay(waitMs)
                if (styleConfig.styleReloadKey() != currentStyleKey) {
                    loadStyleNow(force = false)
                }
            }
        } else {
            pendingStyleReloadJob?.cancel()
            pendingStyleReloadJob = null
            // Смена driveMode / drive3d / carMode / thermalReduced — живой мутатор без перезагрузки стиля!
            val st = style
            val ctx = appContext
            if (st != null && ctx != null && st.isFullyLoaded && (
                    prev.driveMode != config.driveMode ||
                        prev.drive3d != config.drive3d ||
                        prev.carMode != config.carMode ||
                        prev.showBuildings3d != config.showBuildings3d ||
                        prev.thermalReduced != config.thermalReduced
                    )
            ) {
                applyDriveAsphaltSafely(ctx, st, config)
            }
        }
    }

    private fun applyDriveAsphaltSafely(ctx: Context, st: Style, config: MapStyleConfig) {
        if (EngineDriveAsphalt.areDiffsCached(config.driveMode, config.isDark, config.drive3d, config.carMode)) {
            driveAsphalt.update(
                context = ctx,
                style = st,
                active = config.driveMode,
                isDark = config.isDark,
                drive3d = config.drive3d,
                carMode = config.carMode,
                thermalReduced = config.thermalReduced,
                showBuildings3d = config.showBuildings3d,
                onRoutePaletteChanged = { routeDaylight ->
                    routeLayers.refreshNearGradient(st, isDark = !routeDaylight)
                },
            )
            return
        }
        asphaltDiffJob?.cancel()
        asphaltDiffJob = controllerScope.launch {
            withContext(Dispatchers.IO) {
                EngineDriveAsphalt.preloadForConfig(
                    context = ctx,
                    active = config.driveMode,
                    isDark = config.isDark,
                    drive3d = config.drive3d,
                    carMode = config.carMode,
                )
            }
            val curSt = style?.takeIf { it === st && it.isFullyLoaded } ?: return@launch
            val curCfg = styleConfig
            driveAsphalt.update(
                context = ctx,
                style = curSt,
                active = curCfg.driveMode,
                isDark = curCfg.isDark,
                drive3d = curCfg.drive3d,
                carMode = curCfg.carMode,
                thermalReduced = curCfg.thermalReduced,
                showBuildings3d = curCfg.showBuildings3d,
                onRoutePaletteChanged = { routeDaylight ->
                    routeLayers.refreshNearGradient(curSt, isDark = !routeDaylight)
                },
            )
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
        thermalReduced: Boolean = styleConfig.thermalReduced,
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
                isOffline = styleConfig.isOffline,
                thermalReduced = thermalReduced,
            ),
        )
    }

    // --- Обновления живых данных карты ---

    fun setCameras(
        cameras: List<Camera>,
        alertCameraId: Int? = null,
        pathCameraIds: Set<Int> = emptySet(),
        cameraLimits: Map<Int, Int> = emptyMap(),
        familiarCameraIds: Set<Int> = emptySet(),
        ownReportIds: Set<Int> = emptySet(),
        liveLookRevision: Int = 0,
        drivingCourseDeg: Double? = null,
    ) {
        val st = style?.takeIf { it.isFullyLoaded }
        val unchanged = (cameras === cachedCameras || cameras == cachedCameras) &&
            alertCameraId == cachedAlertCameraId &&
            pathCameraIds == cachedPathCameraIds &&
            cameraLimits == cachedCameraLimits &&
            familiarCameraIds == cachedFamiliarCameraIds &&
            ownReportIds == cachedOwnReportIds &&
            liveLookRevision == cachedLiveLookRevision &&
            drivingCourseDeg == cachedDrivingCourseDeg
        if (unchanged && st != null && uploadedCamerasStyle === st) return

        cachedCameras = cameras
        cachedAlertCameraId = alertCameraId
        cachedPathCameraIds = pathCameraIds
        cachedCameraLimits = cameraLimits
        cachedFamiliarCameraIds = familiarCameraIds
        cachedOwnReportIds = ownReportIds
        cachedLiveLookRevision = liveLookRevision
        cachedDrivingCourseDeg = drivingCourseDeg
        if (st != null) {
            scheduleCamerasUpload(st)
        }
    }

    fun setActiveRoute(
        coords: List<GeoPoint>,
        progressMeters: Double = 0.0,
        maneuverAlongMeters: Double? = null,
        routeTrafficEdges: List<TrafficEdge> = emptyList(),
        routeCameraZones: List<CameraZonePolicy.RouteZone> = emptyList(),
        alertCameraId: Int? = null,
    ) {
        cachedRouteCoords = coords
        cachedRouteProgress = progressMeters
        cachedManeuverAlong = maneuverAlongMeters
        cachedRouteTraffic = routeTrafficEdges
        cachedRouteCameraZones = routeCameraZones
        cachedRouteAlertCameraId = alertCameraId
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
            routeLayers.updateRouteCameraZones(
                style = st,
                coords = coords,
                progressMeters = progressMeters,
                zones = routeCameraZones,
                alertCameraId = alertCameraId ?: cachedAlertCameraId,
            )
        }
    }

    fun clearRoute() {
        cachedRouteCoords = emptyList()
        cachedRouteProgress = 0.0
        cachedManeuverAlong = null
        cachedRouteTraffic = emptyList()
        cachedRouteCameraZones = emptyList()
        cachedRouteAlertCameraId = null
        style?.takeIf { it.isFullyLoaded }?.let { st ->
            routeLayers.clearActiveRoute(st)
        }
    }

    fun setAlternativeRoutes(alternatives: List<AlternativeRoute>) {
        val st = style?.takeIf { it.isFullyLoaded }
        if ((alternatives === cachedAlternatives || alternatives == cachedAlternatives) &&
            st != null && uploadedAlternativesStyle === st
        ) return
        cachedAlternatives = alternatives
        if (st != null) {
            routeLayers.updateAlternativeRoutes(st, alternatives)
            uploadedAlternativesStyle = st
        }
    }

    fun setTraffic(live: TrafficSnapshot?, usual: TrafficSnapshot? = null) {
        val st = style?.takeIf { it.isFullyLoaded }
        val unchanged = (live === cachedLiveTraffic || live == cachedLiveTraffic) &&
            (usual === cachedUsualTraffic || usual == cachedUsualTraffic)
        if (unchanged && st != null && uploadedTrafficStyle === st) return

        cachedLiveTraffic = live
        cachedUsualTraffic = usual
        if (st != null) {
            scheduleTrafficUpload(st)
        }
    }

    fun setCameraZone(
        center: GeoPoint?,
        bearingDeg: Double?,
        lengthMeters: Double = AppConfig.PASS_ZONE_METERS,
        coneHalfAngleDeg: Double? = null,
    ) {
        val st = style?.takeIf { it.isFullyLoaded }
        val unchanged = center == cachedCameraZoneCenter &&
            bearingDeg == cachedCameraZoneBearing &&
            lengthMeters == cachedCameraZoneLength &&
            coneHalfAngleDeg == cachedCameraZoneConeHalfAngle
        if (unchanged && st != null && uploadedCameraZoneStyle === st) return

        cachedCameraZoneCenter = center
        cachedCameraZoneBearing = bearingDeg
        cachedCameraZoneLength = lengthMeters
        cachedCameraZoneConeHalfAngle = coneHalfAngleDeg
        if (st != null) {
            routeLayers.updateCameraZone(st, center, bearingDeg, lengthMeters, coneHalfAngleDeg)
            uploadedCameraZoneStyle = st
        }
    }

    fun setTripodZones(hotspots: List<TripodHotspot>) {
        val st = style?.takeIf { it.isFullyLoaded }
        if ((hotspots === cachedTripodHotspots || hotspots == cachedTripodHotspots) &&
            st != null && uploadedTripodsStyle === st
        ) return
        cachedTripodHotspots = hotspots
        if (st != null) {
            routeLayers.updateTripodZones(st, hotspots)
            uploadedTripodsStyle = st
        }
    }

    fun setDestination(point: GeoPoint?) {
        val st = style?.takeIf { it.isFullyLoaded }
        if (point == cachedDestination && st != null && uploadedDestinationStyle === st) return
        cachedDestination = point
        if (st != null) {
            routeLayers.updateDestination(st, point)
            uploadedDestinationStyle = st
        }
    }

    fun setParkedCar(point: GeoPoint?) {
        val st = style?.takeIf { it.isFullyLoaded }
        if (point == cachedParkedCar && st != null && uploadedParkedCarStyle === st) return
        cachedParkedCar = point
        if (st != null) {
            routeLayers.updateParkedCar(st, point)
            uploadedParkedCarStyle = st
        }
    }

    fun setCngStations(stations: List<CngStationDto>) {
        val st = style?.takeIf { it.isFullyLoaded }
        if ((stations === cachedCngStations || stations == cachedCngStations) &&
            st != null && uploadedCngStyle === st
        ) return
        cachedCngStations = stations
        if (st != null) {
            routeLayers.updateCngStations(st, stations)
            uploadedCngStyle = st
        }
    }

    fun setPois(pois: List<MapPoiMarker>) {
        val st = style?.takeIf { it.isFullyLoaded }
        if ((pois === cachedPois || pois == cachedPois) &&
            st != null && uploadedPoisStyle === st
        ) return
        cachedPois = pois
        if (st != null) {
            routeLayers.updatePois(st, pois)
            uploadedPoisStyle = st
        }
    }

    fun setUserPosition(point: GeoPoint?, bearingDeg: Double, accuracyMeters: Double = 0.0) {
        stopPositionGlide()
        updateCachedUserState(point, bearingDeg, accuracyMeters)
        renderUserPositionNow(point, cachedUserBearing, accuracyMeters)
    }

    private fun updateCachedUserState(point: GeoPoint?, bearingDeg: Double, accuracyMeters: Double) {
        cachedUserPoint = point
        if (bearingDeg.isFinite() && bearingDeg >= 0.0) {
            cachedUserBearing = CameraMotionPolicy.normalizeBearing(bearingDeg)
        }
        cachedUserAccuracyMeters = accuracyMeters
        if (point == null && _speedRingVisible.value) {
            speedRingGate.reset()
            _speedRingVisible.value = false
            speedRingRecheckJob?.cancel()
            speedRingRecheckJob = null
        }
    }

    private fun renderUserPositionNow(point: GeoPoint?, bearingDeg: Double, accuracyMeters: Double) {
        displayedUserPoint = point
        if (bearingDeg.isFinite() && bearingDeg >= 0.0) {
            displayedUserBearing = CameraMotionPolicy.normalizeBearing(bearingDeg)
        }
        displayedUserAccuracyMeters = accuracyMeters
        val st = style?.takeIf { it.isFullyLoaded } ?: return
        val accPx = computeAccuracyPx(point, accuracyMeters)
        routeLayers.updateUserPosition(st, point, displayedUserBearing, accPx, cachedCursorStyle)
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
        accuracyMeters: Double,
        durationMs: Int,
    ) {
        stopPositionGlide()
        if (durationMs <= 0) {
            renderUserPositionNow(toPoint, toBearing, accuracyMeters)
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
                renderUserPositionNow(interpPoint, interpBearing, accuracyMeters)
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

    fun setCursorStyle(cursorStyle: CursorStyle) {
        val st = style?.takeIf { it.isFullyLoaded }
        if (cursorStyle == cachedCursorStyle && st != null && uploadedCursorStyle === st) return
        cachedCursorStyle = cursorStyle
        _liveCursorStyle.value = cursorStyle
        if (st == null) return
        val ctx = appContext ?: return
        val applyPuck = { targetStyle: Style ->
            EngineRuntimeIcons.ensureCursorRegistered(ctx, targetStyle, cursorStyle)
            val renderPt = displayedUserPoint ?: cachedUserPoint
            val renderBearing = if (displayedUserPoint != null) displayedUserBearing else cachedUserBearing
            val renderAcc = if (displayedUserPoint != null) displayedUserAccuracyMeters else cachedUserAccuracyMeters
            val accPx = computeAccuracyPx(renderPt, renderAcc)
            routeLayers.updateUserPosition(targetStyle, renderPt, renderBearing, accPx, cursorStyle)
            uploadedCursorStyle = targetStyle
        }
        if (cursorStyle.drawableRes == null || st.getImage(cursorStyle.iconName) != null) {
            applyPuck(st)
        } else {
            cursorLoadJob?.cancel()
            cursorLoadJob = controllerScope.launch {
                withContext(Dispatchers.IO) {
                    EngineRuntimeIcons.preloadCursor(ctx, cursorStyle)
                }
                val curSt = style?.takeIf { it === st && it.isFullyLoaded } ?: return@launch
                if (cachedCursorStyle != cursorStyle) return@launch
                applyPuck(curSt)
            }
        }
    }

    // --- Асинхронная сборка GeoJSON камер и пробок на Dispatchers.Default ---

    private fun scheduleCamerasUpload(st: Style) {
        val cameras = cachedCameras
        val alertId = cachedAlertCameraId
        val pathIds = cachedPathCameraIds
        val limits = cachedCameraLimits
        val familiarIds = cachedFamiliarCameraIds
        val ownIds = cachedOwnReportIds
        val liveRev = cachedLiveLookRevision
        val drivingCourseDeg = cachedDrivingCourseDeg
        val isDark = styleConfig.isDark
        val gen = cameraBuildGen.incrementAndGet()
        cameraBuildJob?.cancel()

        val prevSnap = cachedCameraSnapshot
        if (prevSnap != null &&
            prevSnap.cameras === cameras &&
            prevSnap.alertCameraId == alertId &&
            prevSnap.pathCameraIds == pathIds &&
            prevSnap.cameraLimits == limits &&
            prevSnap.isDark == isDark &&
            prevSnap.familiarCameraIds == familiarIds &&
            prevSnap.ownReportIds == ownIds &&
            prevSnap.liveLookRevision == liveRev &&
            prevSnap.drivingCourseDeg == drivingCourseDeg
        ) {
            routeLayers.applyCameraFeatures(st, prevSnap.collection)
            uploadedCamerasStyle = st
            return
        }
        if (cameras.isEmpty()) {
            val emptySnap = EngineRouteLayers.buildCameraFeatureSnapshot(
                previous = null,
                cameras = cameras,
                alertCameraId = alertId,
                pathCameraIds = pathIds,
                cameraLimits = limits,
                isDark = isDark,
                familiarCameraIds = familiarIds,
                ownReportIds = ownIds,
                liveLookRevision = liveRev,
                drivingCourseDeg = drivingCourseDeg,
            )
            cachedCameraSnapshot = emptySnap
            routeLayers.applyCameraFeatures(st, emptySnap.collection)
            uploadedCamerasStyle = st
            return
        }

        val nowEpochSec = System.currentTimeMillis() / 1000L
        cameraBuildJob = controllerScope.launch {
            val nextSnap = withContext(Dispatchers.Default) {
                EngineRouteLayers.buildCameraFeatureSnapshot(
                    previous = prevSnap,
                    cameras = cameras,
                    alertCameraId = alertId,
                    pathCameraIds = pathIds,
                    cameraLimits = limits,
                    isDark = isDark,
                    familiarCameraIds = familiarIds,
                    ownReportIds = ownIds,
                    nowEpochSec = nowEpochSec,
                    liveLookRevision = liveRev,
                    drivingCourseDeg = drivingCourseDeg,
                )
            }
            if (cameraBuildGen.get() != gen) return@launch
            cachedCameraSnapshot = nextSnap
            val curSt = style?.takeIf { it === st && it.isFullyLoaded } ?: return@launch
            routeLayers.applyCameraFeatures(curSt, nextSnap.collection)
            uploadedCamerasStyle = curSt
        }
    }

    private fun scheduleTrafficUpload(st: Style) {
        val live = cachedLiveTraffic
        val usual = cachedUsualTraffic
        val routeCoordsSnap = cachedRouteCoords
        val gen = trafficBuildGen.incrementAndGet()
        trafficBuildJob?.cancel()

        if (live == null && usual == null) {
            routeLayers.applyTrafficFeatures(st, EngineRouteLayers.EMPTY_FC, EngineRouteLayers.EMPTY_FC)
            if (routeCoordsSnap.size >= 2) {
                routeLayers.applyRouteTrafficFeatures(st, EngineRouteLayers.EMPTY_FC)
            }
            uploadedTrafficStyle = st
            return
        }

        trafficBuildJob = controllerScope.launch {
            val (liveFc, usualFc, routeTrafficFc) = withContext(Dispatchers.Default) {
                val lFc = EngineRouteLayers.buildTrafficFeatures(live, isUsual = false)
                val uFc = EngineRouteLayers.buildTrafficFeatures(usual, isUsual = true)
                val rFc = if (routeCoordsSnap.size >= 2) {
                    EngineRouteLayers.buildRouteTrafficForRoute(routeCoordsSnap, live)
                } else {
                    null
                }
                Triple(lFc, uFc, rFc)
            }
            if (trafficBuildGen.get() != gen) return@launch
            val curSt = style?.takeIf { it === st && it.isFullyLoaded } ?: return@launch
            routeLayers.applyTrafficFeatures(curSt, liveFc, usualFc)
            if (routeTrafficFc != null && cachedRouteCoords.size >= 2 && cachedRouteCoords === routeCoordsSnap) {
                routeLayers.applyRouteTrafficFeatures(curSt, routeTrafficFc)
            }
            uploadedTrafficStyle = curSt
        }
    }

    private fun resetUploadedStyleRefs() {
        uploadedCamerasStyle = null
        uploadedTrafficStyle = null
        uploadedDestinationStyle = null
        uploadedParkedCarStyle = null
        uploadedAlternativesStyle = null
        uploadedTripodsStyle = null
        uploadedCameraZoneStyle = null
        uploadedCngStyle = null
        uploadedPoisStyle = null
        uploadedCursorStyle = null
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

        val cursorForPreload = cachedCursorStyle
        pendingStyleReloadJob?.cancel()
        pendingStyleReloadJob = null
        styleLoadJob?.cancel()
        styleLoadJob = controllerScope.launch {
            val styleJson = withContext(Dispatchers.IO) {
                EngineDriveAsphalt.preloadForTheme(ctx, isDark = cfg.isDark, carMode = cfg.carMode)
                EngineRuntimeIcons.preloadIcons(ctx, isDark = cfg.isDark, activeCursor = cursorForPreload)
                EngineModernStyle.buildStyleJson(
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
                    isOffline = cfg.isOffline,
                )
            }
            if (map !== m || currentStyleKey != key) return@launch

            m.setStyle(Style.Builder().fromJson(styleJson)) { loadedStyle ->
                if (map !== m || currentStyleKey != key) return@setStyle
                style = loadedStyle
                resetUploadedStyleRefs()
                driveAsphalt.styleLoaded()
                routeLayers.styleLoaded()

                EngineRuntimeIcons.registerAll(
                    context = ctx,
                    style = loadedStyle,
                    isDark = cfg.isDark,
                    activeCursor = cachedCursorStyle,
                )
                EngineModernStyle.setupLiveSourcesAndLayers(
                    style = loadedStyle,
                    isDark = cfg.isDark,
                    showBuildings3d = cfg.showBuildings3d,
                )
                val latestCfg = styleConfig
                driveAsphalt.update(
                    context = ctx,
                    style = loadedStyle,
                    active = latestCfg.driveMode,
                    isDark = latestCfg.isDark,
                    drive3d = latestCfg.drive3d,
                    carMode = latestCfg.carMode,
                    thermalReduced = latestCfg.thermalReduced,
                    showBuildings3d = latestCfg.showBuildings3d,
                    onRoutePaletteChanged = { routeDaylight ->
                        routeLayers.refreshNearGradient(loadedStyle, isDark = !routeDaylight)
                    },
                )
                reapplyAllCachedLayers(loadedStyle)
                _isStyleLoaded.value = true
            }
        }
    }

    private fun reapplyAllCachedLayers(st: Style) {
        val cfg = styleConfig
        routeLayers.updateCameraZone(
            st,
            cachedCameraZoneCenter,
            cachedCameraZoneBearing,
            cachedCameraZoneLength,
            cachedCameraZoneConeHalfAngle,
        )
        uploadedCameraZoneStyle = st
        routeLayers.updateTripodZones(st, cachedTripodHotspots)
        uploadedTripodsStyle = st
        routeLayers.updateAlternativeRoutes(st, cachedAlternatives)
        uploadedAlternativesStyle = st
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
            routeLayers.updateRouteCameraZones(
                style = st,
                coords = cachedRouteCoords,
                progressMeters = cachedRouteProgress,
                zones = cachedRouteCameraZones,
                alertCameraId = cachedRouteAlertCameraId ?: cachedAlertCameraId,
            )
        }
        routeLayers.updateDestination(st, cachedDestination)
        uploadedDestinationStyle = st
        routeLayers.updateParkedCar(st, cachedParkedCar)
        uploadedParkedCarStyle = st
        routeLayers.updateCngStations(st, cachedCngStations)
        uploadedCngStyle = st
        routeLayers.updatePois(st, cachedPois)
        uploadedPoisStyle = st
        val renderPt = displayedUserPoint ?: cachedUserPoint
        val renderBearing = if (displayedUserPoint != null) displayedUserBearing else cachedUserBearing
        val renderAcc = if (displayedUserPoint != null) displayedUserAccuracyMeters else cachedUserAccuracyMeters
        val accPx = computeAccuracyPx(renderPt, renderAcc)
        routeLayers.updateUserPosition(st, renderPt, renderBearing, accPx, cachedCursorStyle)
        uploadedCursorStyle = st

        scheduleTrafficUpload(st)
        scheduleCamerasUpload(st)
    }

    /**
     * Вычисляет экранный радиус ореола точности GPS (`AccuracyHalo`):
     * при погрешности <= 25 м ореол скрыт (0.0), выше — потолок 150 м и зажим в `24..90 dp`.
     */
    private fun computeAccuracyPx(point: GeoPoint?, accuracyMeters: Double): Double {
        if (point == null || !accuracyMeters.isFinite() || accuracyMeters <= AppConfig.ACCURACY_HALO_THRESHOLD_METERS) {
            return 0.0
        }
        val m = map ?: return 0.0
        val mpp = m.projection.getMetersPerPixelAtLatitude(point.lat)
        if (mpp <= 0.0 || !mpp.isFinite()) return 0.0
        val cappedMeters = min(accuracyMeters, AppConfig.ACCURACY_HALO_MAX_METERS)
        val density = max(1f, mapView?.resources?.displayMetrics?.density ?: 1f).toDouble()
        val rawDp = (cappedMeters / mpp) / density
        return rawDp.coerceIn(AppConfig.ACCURACY_HALO_MIN_DP, AppConfig.ACCURACY_HALO_MAX_DP)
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

        val camFeatures = m.queryRenderedFeatures(
            hitBox,
            MapIds.LAYER_CAMERA_ICONS,
            MapIds.LAYER_CAMERA_DOTS,
            MapIds.LAYER_CAMERA_UNCLUSTERED_DOTS,
        )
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

    private fun publishCameraSnapshot(m: MapLibreMap, force: Boolean = false) {
        val pos = m.cameraPosition
        val target = pos.target
        val center = if (target != null) GeoPoint(target.latitude, target.longitude) else AppConfig.MAP_FALLBACK_CENTER

        // Draw-phase snapshot-состояния обновляются каждый кадр без рекомпозиции
        _liveBearing.floatValue = pos.bearing.toFloat()
        _livePitch.floatValue = pos.tilt.toFloat()

        val normalizedBearing = ((pos.bearing % 360.0) + 360.0) % 360.0
        val northUp = normalizedBearing <= NORTH_UP_TOLERANCE_DEG || normalizedBearing >= (360.0 - NORTH_UP_TOLERANCE_DEG)
        if (_isNorthUp.value != northUp) {
            _isNorthUp.value = northUp
        }

        val prev = _cameraPosition.value
        val bearingDiff = GeoMath.angleDifference(prev.bearing, pos.bearing)
        val pitchDiff = abs(prev.pitch - pos.tilt)
        val zoomDiff = abs(prev.zoom - pos.zoom)
        val latDiff = abs(prev.center.lat - center.lat)
        val lonDiff = abs(prev.center.lon - center.lon)

        val shouldEmit = if (force) {
            prev.center != center || prev.zoom != pos.zoom || prev.bearing != pos.bearing || prev.pitch != pos.tilt
        } else {
            bearingDiff >= SNAPSHOT_BEARING_EPS ||
                pitchDiff >= SNAPSHOT_PITCH_EPS ||
                zoomDiff >= SNAPSHOT_ZOOM_EPS ||
                latDiff >= SNAPSHOT_COORD_EPS ||
                lonDiff >= SNAPSHOT_COORD_EPS
        }
        if (shouldEmit) {
            _cameraPosition.value = MapCameraSnapshot(
                center = center,
                zoom = pos.zoom,
                bearing = pos.bearing,
                pitch = pos.tilt,
            )
        }
    }

    companion object {
        private const val MIN_ZOOM = 3.0
        private const val ENGINE_MAX_ZOOM = 19.5
        private const val DEFAULT_TRANSITION_MS = 450
        private const val ZOOM_STEP_DURATION_MS = 280
        private const val FIT_BOUNDS_DURATION_MS = 600
        private const val STANDING_SPEED_THRESHOLD_KMH = 3.0
        private const val SUB_DEADBAND_PUCK_MOVE_METERS = 0.5
        private const val SUB_DEADBAND_PUCK_BEARING_DEG = 3.0
        private const val SUB_DEADBAND_PUCK_GLIDE_MS = 220
        private const val ACCURACY_HALO_EPS_METERS = 5.0
        private const val DEFAULT_CAR_ANCHOR_Y = 0.72f
        private const val DEFAULT_CURSOR_HALF_DP = 23.0
        private const val TAP_HIT_RADIUS_DP = 24f
        private const val NORTH_UP_TOLERANCE_DEG = 1.0
        private const val SNAPSHOT_BEARING_EPS = 0.5
        private const val SNAPSHOT_PITCH_EPS = 0.2
        private const val SNAPSHOT_ZOOM_EPS = 0.02
        private const val SNAPSHOT_COORD_EPS = 1e-5
    }
}

/**
 * Основной Compose-компонент карты RadarMap на MapLibre Native (`textureMode = true`).
 *
 * - Безопасно инициализирует [EngineTileGuard.ensureInstalled] ДО создания [MapView].
 * - Привязывает жизненный цикл Android (`onStart`, `onResume`, `onPause`, `onStop`, `onDestroy`, `onLowMemory`).
 * - Поверх карты рисует [HorizonHazeOverlay] и [SpeedRingOverlay].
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

    val (mapView, destroyed) = remember(context) {
        val destroyedFlag = AtomicBoolean(false)
        val appCtx = context.applicationContext
        if (tileReleaseStore != null && !EngineTileGuard.isInstalled) {
            EngineTileGuard.registerStore(tileReleaseStore)
        }
        EngineTileGuard.ensureInstalled(appCtx)
        EngineTileGuard.configureCacheOnce(appCtx)
        // textureMode(true) исключает рассинхрон кадров SurfaceView с Compose-оверлеями
        val options = MapLibreMapOptions.createFromAttributes(context).textureMode(true)
        val view = MapView(context, options).apply {
            onCreate(null)
            getMapAsync { mapLibreMap ->
                if (destroyedFlag.get()) return@getMapAsync
                controller.attach(
                    context = appCtx,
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
        view to destroyedFlag
    }

    DisposableEffect(lifecycleOwner, mapView) {
        var started = false
        var resumed = false

        val observer = LifecycleEventObserver { _, event ->
            if (destroyed.get()) return@LifecycleEventObserver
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
                    controller.onPause()
                    if (resumed) {
                        mapView.onPause()
                        resumed = false
                    }
                }
                Lifecycle.Event.ON_STOP -> {
                    controller.onPause()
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
                    if (destroyed.compareAndSet(false, true)) {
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
                    }
                }
                else -> Unit
            }
        }

        val memCallbacks = object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            override fun onLowMemory() {
                if (!destroyed.get()) mapView.onLowMemory()
            }

            override fun onTrimMemory(level: Int) {
                if (!destroyed.get() && level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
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
            if (destroyed.compareAndSet(false, true)) {
                if (resumed) mapView.onPause()
                if (started) mapView.onStop()
                controller.detach()
                mapView.onDestroy()
            }
        }
    }

    val following by controller.isFollowing.collectAsStateWithLifecycle()
    val speedRingOn by controller.speedRingVisible.collectAsStateWithLifecycle()
    val cursorStyle = controller.liveCursorStyle
    val cursorWidthDp = if (cursorStyle == CursorStyle.ARROW) 40.0 else 44.0
    val cursorHeightDp = if (cursorStyle == CursorStyle.ARROW) 46.0 else 60.0

    Box(modifier = modifier) {
        AndroidView(
            factory = { mapView },
            modifier = Modifier.fillMaxSize(),
        )

        if (showHorizonHaze) {
            HorizonHazeOverlay(
                pitchProvider = { controller.livePitch },
                isDark = isDark,
                drive3d = drive3d,
                modifier = Modifier.fillMaxSize(),
            )
        }

        SpeedRingOverlay(
            visible = speedRingOn && following,
            pitchProvider = { controller.livePitch },
            carAnchorYProvider = { controller.liveCarAnchorY },
            cursorWidthDp = cursorWidthDp,
            cursorHeightDp = cursorHeightDp,
            isDark = isDark,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * Кольцо превышения скорости вокруг значка «я» (зеркало `SpeedRing.swift`):
 * перспективный эллипс (`squash = cos(livePitch)`) вокруг позиции машины `(width/2, height * liveCarAnchorY)`,
 * плавное появление/затухание 250 мс (`animateFloatAsState`), белая кайма 4.5 dp @ 0.55 под красным кольцом
 * 2.5 dp (`#C62828` днём / `#FF7A70` ночью). Ноль аллокаций на кадре за счёт `drawWithCache`.
 */
@Composable
fun SpeedRingOverlay(
    visible: Boolean,
    pitchProvider: () -> Float,
    carAnchorYProvider: () -> Float = { 0.72f },
    cursorWidthDp: Double = 44.0,
    cursorHeightDp: Double = 60.0,
    isDark: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val fadeMs = (AppConfig.SPEED_RING_FADE_SECONDS * 1000.0).toInt().coerceAtLeast(1)
    val ringAlpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(durationMillis = fadeMs),
        label = "speedRingAlpha",
    )
    val ringRadiusDp = SpeedRingGate.radiusDp(cursorWidthDp, cursorHeightDp)
    val ringColor = if (isDark) RadarPalette.Dark.danger else RadarPalette.Light.danger
    val casingColor = Color.White.copy(alpha = AppConfig.SPEED_RING_CASING_ALPHA.toFloat())

    Box(
        modifier = modifier
            .fillMaxSize()
            .drawWithCache {
                val radiusPx = ringRadiusDp.dp.toPx()
                val casingStroke = Stroke(width = AppConfig.SPEED_RING_CASING_WIDTH.dp.toPx())
                val ringStroke = Stroke(width = AppConfig.SPEED_RING_LINE_WIDTH.dp.toPx())

                onDrawBehind {
                    val alpha = ringAlpha
                    if (alpha <= 0.005f) return@onDrawBehind

                    val pitchDeg = pitchProvider().toDouble().coerceIn(0.0, 80.0)
                    val squash = cos(Math.toRadians(pitchDeg)).toFloat().coerceAtLeast(0.28f)
                    val anchorY = carAnchorYProvider().coerceIn(0.35f, 0.88f)
                    val cx = size.width * 0.5f
                    val cy = size.height * anchorY
                    val rx = radiusPx
                    val ry = radiusPx * squash
                    val topLeft = Offset(cx - rx, cy - ry)
                    val ovalSize = Size(rx * 2f, ry * 2f)

                    drawOval(
                        color = casingColor,
                        topLeft = topLeft,
                        size = ovalSize,
                        alpha = alpha,
                        style = casingStroke,
                    )
                    drawOval(
                        color = ringColor,
                        topLeft = topLeft,
                        size = ovalSize,
                        alpha = alpha,
                        style = ringStroke,
                    )
                }
            },
    )
}

/**
 * Мягкая воздушная дымка у верхнего края наклонной 3D-карты (зеркало `HorizonHaze.swift`).
 * На плоской карте (`pitch <= 18°`) полностью прозрачна и ничего не рисует.
 * Читает `pitchProvider` строго внутри draw-фазы (`drawWithCache` / `onDrawBehind`) — без рекомпозиций и layout-проходов.
 */
@Composable
fun HorizonHazeOverlay(
    pitchProvider: () -> Float,
    isDark: Boolean,
    drive3d: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val baseStops = remember(isDark, drive3d) {
        if (!isDark) {
            if (drive3d) {
                arrayOf(
                    0.00f to Color(0xFFDCE6F2).copy(alpha = HAZE_TOP_ALPHA),
                    0.35f to Color(0xFFE4E9ED).copy(alpha = 0.50f),
                    0.70f to Color(0xFFECECE9).copy(alpha = 0.14f),
                    1.00f to Color(0xFFEFEDE8).copy(alpha = 0f),
                )
            } else {
                arrayOf(
                    0.00f to Color(0xFFDCE6F2).copy(alpha = HAZE_TOP_ALPHA),
                    0.35f to Color(0xFFE4EBF4).copy(alpha = 0.50f),
                    0.70f to Color(0xFFEEF2F7).copy(alpha = 0.14f),
                    1.00f to Color(0xFFF2F4F7).copy(alpha = 0f),
                )
            }
        } else {
            val nightBase = Color(NIGHT_HAZE_BASE_HEX)
            arrayOf(
                0.00f to nightBase.copy(alpha = HAZE_TOP_ALPHA),
                0.35f to nightBase.copy(alpha = 0.52f),
                0.68f to nightBase.copy(alpha = 0.16f),
                1.00f to nightBase.copy(alpha = 0f),
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .drawWithCache {
                val maxHazeHeight = size.height * HAZE_MAX_HEIGHT_SHARE.toFloat()
                val brush = Brush.verticalGradient(
                    colorStops = baseStops,
                    startY = 0f,
                    endY = max(1f, maxHazeHeight),
                )
                onDrawBehind {
                    val pitchDegrees = pitchProvider().toDouble()
                    if (pitchDegrees <= HAZE_START_PITCH) return@onDrawBehind
                    val t = ((pitchDegrees - HAZE_START_PITCH) / (HAZE_FULL_PITCH - HAZE_START_PITCH))
                        .coerceIn(0.0, 1.0)
                    val eased = (t * t * (3.0 - 2.0 * t)).toFloat()
                    if (eased <= 0.01f) return@onDrawBehind
                    val heightShare = (
                        HAZE_MIN_HEIGHT_SHARE +
                            (HAZE_MAX_HEIGHT_SHARE - HAZE_MIN_HEIGHT_SHARE) * eased
                        ).toFloat()
                    val scaleY = heightShare / HAZE_MAX_HEIGHT_SHARE.toFloat()
                    scale(scaleX = 1f, scaleY = scaleY, pivot = Offset.Zero) {
                        drawRect(
                            brush = brush,
                            topLeft = Offset.Zero,
                            size = Size(size.width, maxHazeHeight),
                            alpha = eased,
                        )
                    }
                }
            },
    )
}

/** Совместимая перегрузка [HorizonHazeOverlay] со статическим значением наклона. */
@Composable
fun HorizonHazeOverlay(
    pitchDegrees: Double,
    isDark: Boolean,
    drive3d: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val pitch = pitchDegrees.toFloat()
    HorizonHazeOverlay(
        pitchProvider = { pitch },
        isDark = isDark,
        drive3d = drive3d,
        modifier = modifier,
    )
}

internal const val NIGHT_HAZE_BASE_HEX: Long = 0xFF16181CL

private const val HAZE_START_PITCH = 18.0
private const val HAZE_FULL_PITCH = 52.0
private const val HAZE_MIN_HEIGHT_SHARE = 0.14
private const val HAZE_MAX_HEIGHT_SHARE = 0.26
private const val HAZE_TOP_ALPHA = 0.85f
