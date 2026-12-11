package uz.radarmap.feature.map

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uz.radarmap.audio.AlertPlayer
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.AudioOutputRoute
import uz.radarmap.data.CameraFilter
import uz.radarmap.data.CameraStore
import uz.radarmap.data.CursorStyle as DataCursorStyle
import uz.radarmap.data.MapAppearance
import uz.radarmap.data.TripStartMode
import uz.radarmap.data.TripStore
import uz.radarmap.data.VehicleEnergy
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarSpace
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.ArrivalClock
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CameraType
import uz.radarmap.domain.CameraZonePolicy
import uz.radarmap.domain.CommuteStats
import uz.radarmap.domain.DestinationGuess
import uz.radarmap.domain.FineSchedule
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.MapTopQueue
import uz.radarmap.domain.NavigationFlow
import uz.radarmap.domain.ParkedCar
import uz.radarmap.domain.ReportDraft
import uz.radarmap.domain.RoadWeatherFeed
import uz.radarmap.domain.RouteCorridor
import uz.radarmap.domain.RouteCut
import uz.radarmap.domain.RouteHeading
import uz.radarmap.domain.RouteProjection
import uz.radarmap.domain.Sun
import uz.radarmap.domain.TrafficEdge
import uz.radarmap.domain.TripRecord
import uz.radarmap.domain.TripScreenLayout
import uz.radarmap.domain.TripodHotspot
import uz.radarmap.domain.WeatherTodayFeed
import uz.radarmap.location.LocationEngine
import uz.radarmap.location.PerformanceMode
import uz.radarmap.map.AlternativeRoute
import uz.radarmap.map.CameraMotionPolicy
import uz.radarmap.map.CursorStyle as MapCursorStyle
import uz.radarmap.map.EngineRouteLayers
import uz.radarmap.map.MapFpsMode
import uz.radarmap.map.MapStyleConfig
import uz.radarmap.map.MapTapResult
import uz.radarmap.map.RadarMapController
import uz.radarmap.map.RadarMapView
import uz.radarmap.network.CngService
import uz.radarmap.network.HotspotService
import uz.radarmap.network.MobileCameraService
import uz.radarmap.network.NetworkMonitor
import uz.radarmap.network.OfflineRegionService
import uz.radarmap.network.RouteOption
import uz.radarmap.network.SearchIndexStore
import uz.radarmap.network.SpeedLimitSyncService
import uz.radarmap.network.TelemetryAndShareService
import uz.radarmap.network.TileReleaseStore
import uz.radarmap.network.TrafficService
import uz.radarmap.network.WeatherService
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private object MapScreenConst {
    const val SUN_REFRESH_INTERVAL_MS = 5 * 60 * 1_000L
    const val ROUTE_BBOX_PAD_DEGREES = 0.0025
    const val WEATHER_MAX_RANGE_METERS = 50_000.0
    const val WEATHER_LOOKAHEAD_SECONDS = 6 * 3_600L
    const val FOCUS_CAMERA_ZOOM = 16.5
    const val RECENTER_IDLE_ZOOM = 16.0
    const val RECENTER_DRIVE_ZOOM = 17.0
    const val INITIAL_MAP_ZOOM = 13.5
    const val STANDING_TILT_DEGREES = 45.0
    const val HOTSPOT_TAP_RADIUS_METERS = 120.0
    const val FAMILIAR_MIN_PASSES = 6
    const val FAMILIAR_WINDOW_DAYS = 30
    const val PARKED_CAR_MAX_DISTANCE_METERS = 5_000.0
    const val PARKED_CAR_MAX_AGE_SECONDS = 72 * 3_600.0
    val TILT_3D_PREF_KEY = booleanPreferencesKey("tilt_3d")
}

private data class RouteHeaderSnap(
    val destination: GeoPoint?,
    val destinationLabel: String?,
    val alternatives: List<RouteOption>,
    val selectedIndex: Int,
    val activeRoute: RouteOption?,
    val isOfflineRoute: Boolean,
)

private data class AlertCoarseSnap(
    val isApproaching: Boolean,
    val alertCameraId: Int?,
)

private data class DeviceHealthUiSnap(
    val pitchAllowed: Boolean,
    val isOverheated: Boolean,
    val isSavingBattery: Boolean,
)

private class PreparedRouteGeometry(
    val option: RouteOption,
    val line: RouteCut.Line,
    val minLat: Double,
    val maxLat: Double,
    val minLon: Double,
    val maxLon: Double,
)

private data class PressedMapPoint(
    val coordinate: GeoPoint,
    val title: String? = null,
)

private enum class MapPopover { TRIP_MENU, QUICK_TOGGLES }

private sealed interface MapSheet {
    data class CameraDetail(val camera: Camera) : MapSheet
    data class TripodPlace(val hotspot: TripodHotspot) : MapSheet
    data object AlongRoute : MapSheet
    data class LongTrip(val route: RouteOption) : MapSheet
    data object NearbyCameras : MapSheet
    data object RouteCameras : MapSheet
    data object Layers : MapSheet
    data object TrafficLegend : MapSheet
}

/**
 * Зависимости главного экрана карты — сгруппированы в один `@Stable`-контейнер,
 * чтобы у `MapScreen` не было 30+ аргументов (иначе R8 в AGP 8.9.1 повреждает
 * регистры вокруг `$changed`-битовых масок Compose и вызывает `VerifyError`).
 */
@Stable
data class MapScreenDeps(
    val locationEngine: LocationEngine,
    val cameraStore: CameraStore,
    val settings: AppSettings,
    val tripStore: TripStore,
    val tileReleaseStore: TileReleaseStore,
    val trafficService: TrafficService,
    val cngService: CngService,
    val hotspotService: HotspotService,
    val weatherService: WeatherService,
    val networkMonitor: NetworkMonitor,
    val mapController: RadarMapController,
    val mobileCameraService: MobileCameraService? = null,
    val offlineRegionService: OfflineRegionService? = null,
    val searchIndexStore: SearchIndexStore? = null,
    val speedLimitService: SpeedLimitSyncService? = null,
    val shareService: TelemetryAndShareService? = null,
    val alertPlayer: AlertPlayer? = null,
)

@Stable
data class MapScreenCallbacks(
    val onOpenSearch: () -> Unit,
    val onOpenItogi: () -> Unit,
    val onOpenFines: () -> Unit,
    val onOpenSettings: () -> Unit,
    val onOpenTripDetail: (Double) -> Unit,
    val onOpenMyPlaces: () -> Unit = onOpenSearch,
    val onPickedPlace: ((GeoPoint) -> Unit)? = null,
    val onCancelPickPlace: (() -> Unit)? = null,
    val onGoingHome: (() -> Unit)? = null,
    val onPauseFamily: (() -> Unit)? = null,
)

/**
 * Главный экран карты RadarMap (единый язык дизайна, Stage 1 покой + Stage 2 поездка + Stage 3 шторки).
 *
 * Пер-тиковые потоки (`telemetry`, `alertState`, `routeState`, `tripState`, `reportFlowState`)
 * строго изолированы в листовых Composable (`IdleCameraChipLeaf`, `TripTopCardLeaf`,
 * `TripAnnouncementRowLeaf`, `TripLiveBarLeaf`, `RoadPromptHostLeaf`, `ApproachAlertOverlayLeaf`,
 * `ParkedCarChipLeaf`, `ArrivalCardLeaf`), поэтому `RadarMapView` НИКОГДА не перерисовывается на 1 Гц.
 */
@Composable
fun MapScreen(
    deps: MapScreenDeps,
    callbacks: MapScreenCallbacks,
    familySharingActive: Boolean = false,
    hasFamilyRecipients: Boolean = false,
    isPickingPlace: Boolean = false,
) {
    val locationEngine = deps.locationEngine
    val cameraStore = deps.cameraStore
    val settings = deps.settings
    val tripStore = deps.tripStore
    val tileReleaseStore = deps.tileReleaseStore
    val trafficService = deps.trafficService
    val cngService = deps.cngService
    val hotspotService = deps.hotspotService
    val weatherService = deps.weatherService
    val networkMonitor = deps.networkMonitor
    val mapController = deps.mapController
    val mobileCameraService = deps.mobileCameraService
    val offlineRegionService = deps.offlineRegionService
    val searchIndexStore = deps.searchIndexStore
    val speedLimitService = deps.speedLimitService
    val shareService = deps.shareService
    val alertPlayer = deps.alertPlayer

    val onOpenSearch = callbacks.onOpenSearch
    val onOpenItogi = callbacks.onOpenItogi
    val onOpenFines = callbacks.onOpenFines
    val onOpenSettings = callbacks.onOpenSettings
    val onOpenTripDetail = callbacks.onOpenTripDetail
    val onOpenMyPlaces = callbacks.onOpenMyPlaces
    val onPickedPlace = callbacks.onPickedPlace
    val onCancelPickPlace = callbacks.onCancelPickPlace
    val onGoingHome = callbacks.onGoingHome
    val onPauseFamily = callbacks.onPauseFamily

    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    // --- Редко меняющиеся потоки состояния ---
    val appState by settings.state.collectAsStateWithLifecycle()
    val allCameras by cameraStore.cameras.collectAsStateWithLifecycle()
    val camerasLoaded by cameraStore.isLoaded.collectAsStateWithLifecycle()
    val liveLookRevision by cameraStore.liveLookRevision.collectAsStateWithLifecycle()
    val parkedCar by tripStore.parkedCar.collectAsStateWithLifecycle()
    val tripHistory by tripStore.history.collectAsStateWithLifecycle()
    val tileRelease by tileReleaseStore.release.collectAsStateWithLifecycle()
    val tileServerDown by tileReleaseStore.health.isDown.collectAsStateWithLifecycle()
    val trafficSnapshot by trafficService.snapshot.collectAsStateWithLifecycle()
    val cngStations by cngService.stations.collectAsStateWithLifecycle()
    val hotspots by hotspotService.spots.collectAsStateWithLifecycle()
    val roadWeather by weatherService.roadWeather.collectAsStateWithLifecycle()
    val weatherToday by weatherService.weatherToday.collectAsStateWithLifecycle()
    val isOnline by networkMonitor.isOnline.collectAsStateWithLifecycle()
    val isFollowing by mapController.isFollowing.collectAsStateWithLifecycle()
    val isFrameParked by mapController.isFrameParked.collectAsStateWithLifecycle()

    val emptyRegionsFlow = remember { MutableStateFlow<Set<String>>(emptySet()) }
    val emptyCatalogFlow = remember { MutableStateFlow<uz.radarmap.domain.RegionCatalog?>(null) }
    val emptySearchFlow = remember { MutableStateFlow<uz.radarmap.domain.SearchIndex?>(null) }
    val emptyLimitsFlow = remember { MutableStateFlow<uz.radarmap.domain.LimitIndex?>(null) }

    val downloadedRegionIds by (offlineRegionService?.downloadedRegionIds ?: emptyRegionsFlow)
        .collectAsStateWithLifecycle()
    val offlineCatalog by (offlineRegionService?.catalog ?: emptyCatalogFlow)
        .collectAsStateWithLifecycle()
    val searchIndex by (searchIndexStore?.searchIndex ?: emptySearchFlow)
        .collectAsStateWithLifecycle()
    val limitIndex by (speedLimitService?.limitIndex ?: emptyLimitsFlow)
        .collectAsStateWithLifecycle()

    // --- Грубые структурные проекции потоков LocationEngine (без 1 Гц перерисовок) ---
    val deviceHealthUiFlow = remember(locationEngine) {
        locationEngine.deviceHealth.map {
            DeviceHealthUiSnap(
                pitchAllowed = it.pitchAllowed,
                isOverheated = it.isOverheated,
                isSavingBattery = it.isSavingBattery,
            )
        }.distinctUntilChanged()
    }
    val deviceMaxFpsFlow = remember(locationEngine) {
        locationEngine.deviceHealth.map { it.maxFps }.distinctUntilChanged()
    }
    val thermalReducedFlow = remember(locationEngine) {
        locationEngine.deviceHealth
            .map { it.performanceMode != PerformanceMode.FULL }
            .distinctUntilChanged()
    }
    val isTripActiveFlow = remember(locationEngine) {
        locationEngine.tripState.map { it.isActive }.distinctUntilChanged()
    }
    val isPassengerFlow = remember(locationEngine) {
        locationEngine.tripState.map { it.isPassengerMode }.distinctUntilChanged()
    }
    val isMutedTripFlow = remember(locationEngine) {
        locationEngine.tripState.map { it.isMutedThisTrip }.distinctUntilChanged()
    }
    val lastFinishedTripFlow = remember(locationEngine) {
        locationEngine.tripState.map { it.lastFinishedTrip }.distinctUntilChanged()
    }
    val routePhaseFlow = remember(locationEngine) {
        locationEngine.routeState.map { it.phase }.distinctUntilChanged()
    }
    val hasArrivedFlow = remember(locationEngine) {
        locationEngine.routeState.map { it.hasArrived }.distinctUntilChanged()
    }
    val isBuildingRouteFlow = remember(locationEngine) {
        locationEngine.routeState.map { it.isBuildingRoute }.distinctUntilChanged()
    }
    val routeErrorFlow = remember(locationEngine) {
        locationEngine.routeState.map { it.routeError }.distinctUntilChanged()
    }
    val routeHeaderFlow = remember(locationEngine) {
        locationEngine.routeState.map {
            RouteHeaderSnap(
                destination = it.destination,
                destinationLabel = it.destinationLabel,
                alternatives = it.alternatives,
                selectedIndex = it.selectedIndex,
                activeRoute = it.activeRoute,
                isOfflineRoute = it.isOfflineRoute,
            )
        }.distinctUntilChanged()
    }
    val alertCoarseFlow = remember(locationEngine) {
        locationEngine.alertState.map {
            AlertCoarseSnap(
                isApproaching = it.isApproaching,
                alertCameraId = if (it.isApproaching) (it.nearestCamera ?: it.displayCamera)?.id else null,
            )
        }.distinctUntilChanged()
    }
    val coarseUserCoordFlow = remember(locationEngine) {
        locationEngine.telemetry.map { tel ->
            tel.coordinate?.let { pt ->
                GeoPoint((pt.lat * 20.0).roundToInt() / 20.0, (pt.lon * 20.0).roundToInt() / 20.0)
            }
        }.distinctUntilChanged()
    }
    val atHomeFlow = remember(locationEngine, appState.homePlace) {
        val home = appState.homePlace
        locationEngine.telemetry.map { tel ->
            val pt = tel.coordinate
            home != null && pt != null && GeoMath.fastDistance(pt, home.coordinate) <= 150.0
        }.distinctUntilChanged()
    }
    val atWorkFlow = remember(locationEngine, appState.workPlace) {
        val work = appState.workPlace
        locationEngine.telemetry.map { tel ->
            val pt = tel.coordinate
            work != null && pt != null && GeoMath.fastDistance(pt, work.coordinate) <= 150.0
        }.distinctUntilChanged()
    }
    val hasActiveReportFlow = remember(locationEngine) {
        locationEngine.reportFlowState.map { it.isUiActive() }.distinctUntilChanged()
    }
    val sentReportServerIdFlow = remember(locationEngine) {
        locationEngine.reportFlowState.map { it.sent?.serverId }.distinctUntilChanged()
    }
    val isMovingFlow = remember(locationEngine) {
        locationEngine.telemetry.map { !it.isStopped }.distinctUntilChanged()
    }
    val hasPendingDriverCheckFlow = remember(locationEngine) {
        locationEngine.pendingDriverCheck.map { it != null }.distinctUntilChanged()
    }
    val parkedCarEligibleFlow = remember(locationEngine, parkedCar) {
        val car = parkedCar
        if (car == null) {
            MutableStateFlow(false)
        } else {
            locationEngine.telemetry.map { tel ->
                isParkedCarVisible(
                    parkedCar = car,
                    userCoord = tel.coordinate,
                    nowEpochSec = System.currentTimeMillis() / 1000.0,
                )
            }.distinctUntilChanged()
        }
    }

    val deviceHealth by deviceHealthUiFlow.collectAsStateWithLifecycle(
        initialValue = locationEngine.deviceHealth.value.let {
            DeviceHealthUiSnap(it.pitchAllowed, it.isOverheated, it.isSavingBattery)
        },
    )
    val deviceMaxFps by deviceMaxFpsFlow.collectAsStateWithLifecycle(
        initialValue = locationEngine.deviceHealth.value.maxFps,
    )
    val thermalReduced by thermalReducedFlow.collectAsStateWithLifecycle(
        initialValue = locationEngine.deviceHealth.value.performanceMode != PerformanceMode.FULL,
    )
    val isTripActive by isTripActiveFlow.collectAsStateWithLifecycle(initialValue = locationEngine.tripState.value.isActive)
    val isPassengerMode by isPassengerFlow.collectAsStateWithLifecycle(initialValue = locationEngine.tripState.value.isPassengerMode)
    val isMutedThisTrip by isMutedTripFlow.collectAsStateWithLifecycle(initialValue = locationEngine.tripState.value.isMutedThisTrip)
    val lastFinishedTrip by lastFinishedTripFlow.collectAsStateWithLifecycle(initialValue = locationEngine.tripState.value.lastFinishedTrip)
    val routePhase by routePhaseFlow.collectAsStateWithLifecycle(initialValue = locationEngine.routeState.value.phase)
    val hasArrived by hasArrivedFlow.collectAsStateWithLifecycle(initialValue = locationEngine.routeState.value.hasArrived)
    val isBuildingRoute by isBuildingRouteFlow.collectAsStateWithLifecycle(initialValue = locationEngine.routeState.value.isBuildingRoute)
    val routeError by routeErrorFlow.collectAsStateWithLifecycle(initialValue = locationEngine.routeState.value.routeError)
    val routeHeader by routeHeaderFlow.collectAsStateWithLifecycle(
        initialValue = locationEngine.routeState.value.let {
            RouteHeaderSnap(it.destination, it.destinationLabel, it.alternatives, it.selectedIndex, it.activeRoute, it.isOfflineRoute)
        },
    )
    val alertSnap by alertCoarseFlow.collectAsStateWithLifecycle(
        initialValue = locationEngine.alertState.value.let {
            AlertCoarseSnap(it.isApproaching, if (it.isApproaching) (it.nearestCamera ?: it.displayCamera)?.id else null)
        },
    )
    val quantizedCourseFlow = remember(locationEngine, isTripActive) {
        locationEngine.telemetry
            .map { EngineRouteLayers.quantizeDrivingCourse(it.course, it.speedKmh, isTripActive) }
            .distinctUntilChanged()
    }
    val quantizedCourseDeg by quantizedCourseFlow.collectAsStateWithLifecycle(
        initialValue = locationEngine.telemetry.value.let {
            EngineRouteLayers.quantizeDrivingCourse(it.course, it.speedKmh, isTripActive)
        },
    )
    val alertCurrentLimitFlow = remember(locationEngine, alertSnap.alertCameraId) {
        if (alertSnap.alertCameraId == null) {
            MutableStateFlow<Int?>(null)
        } else {
            locationEngine.telemetry.map { it.currentLimitKmh }.distinctUntilChanged()
        }
    }
    val alertCurrentLimit by alertCurrentLimitFlow.collectAsStateWithLifecycle(
        initialValue = if (alertSnap.alertCameraId != null) locationEngine.telemetry.value.currentLimitKmh else null,
    )
    val coarseUserCoord by coarseUserCoordFlow.collectAsStateWithLifecycle(
        initialValue = locationEngine.telemetry.value.coordinate?.let { pt ->
            GeoPoint((pt.lat * 20.0).roundToInt() / 20.0, (pt.lon * 20.0).roundToInt() / 20.0)
        },
    )
    val isAtHome by atHomeFlow.collectAsStateWithLifecycle(
        initialValue = appState.homePlace?.let { home ->
            locationEngine.telemetry.value.coordinate?.let { GeoMath.fastDistance(it, home.coordinate) <= 150.0 }
        } ?: false,
    )
    val isAtWork by atWorkFlow.collectAsStateWithLifecycle(
        initialValue = appState.workPlace?.let { work ->
            locationEngine.telemetry.value.coordinate?.let { GeoMath.fastDistance(it, work.coordinate) <= 150.0 }
        } ?: false,
    )
    val hasGpsFix = coarseUserCoord != null
    val hasActiveReportPrompt by hasActiveReportFlow.collectAsStateWithLifecycle(
        initialValue = locationEngine.reportFlowState.value.isUiActive(),
    )
    val sentReportServerId by sentReportServerIdFlow.collectAsStateWithLifecycle(
        initialValue = locationEngine.reportFlowState.value.sent?.serverId,
    )
    val isMoving by isMovingFlow.collectAsStateWithLifecycle(
        initialValue = !locationEngine.telemetry.value.isStopped,
    )
    val hasPendingDriverCheck by hasPendingDriverCheckFlow.collectAsStateWithLifecycle(
        initialValue = locationEngine.pendingDriverCheck.value != null,
    )
    val isParkedCarEligible by parkedCarEligibleFlow.collectAsStateWithLifecycle(
        initialValue = parkedCar?.let { car ->
            isParkedCarVisible(
                parkedCar = car,
                userCoord = locationEngine.telemetry.value.coordinate,
                nowEpochSec = System.currentTimeMillis() / 1000.0,
            )
        } ?: false,
    )

    val isUz = remember(appState.language) { resolveIsUz(appState.language) }
    val langCode = if (isUz) "uz" else "ru"

    // --- 4 точных состояния экрана ---
    val isGuiding = isTripActive && routePhase == NavigationFlow.Phase.GUIDING && routeHeader.activeRoute != null
    val isRouteChoice = !isTripActive && routePhase == NavigationFlow.Phase.CHOOSING && routeHeader.activeRoute != null
    val isFreeDrive = isTripActive && !isGuiding
    val isIdle = !isTripActive && !isRouteChoice

    // --- Локальное состояние UI-элементов ---
    var activeSheet by remember { mutableStateOf<MapSheet?>(null) }
    var activePopover by remember { mutableStateOf<MapPopover?>(null) }
    var pressedPoint by remember { mutableStateOf<PressedMapPoint?>(null) }
    var reportPickerPoint by remember { mutableStateOf<PressedMapPoint?>(null) }
    var showMuteNotice by remember { mutableStateOf(false) }
    var showZeroVolumeHint by remember { mutableStateOf(false) }
    var zeroVolumeHintTick by remember { mutableIntStateOf(0) }
    var isAddingCustomCamera by remember { mutableStateOf(false) }
    var dismissedBanners by remember { mutableStateOf(emptySet<MapTopQueue.Item>()) }
    var dismissedWeatherKey by remember { mutableStateOf<String?>(null) }
    var dismissedGuessTripStart by remember { mutableStateOf<Double?>(null) }
    var dismissedRouteError by remember { mutableStateOf<String?>(null) }
    var arrivalDismissed by remember { mutableStateOf(false) }
    var dismissedFinishedTripId by remember {
        mutableStateOf(locationEngine.tripState.value.lastFinishedTrip?.id)
    }
    var lastRequestedRoute by remember { mutableStateOf<Pair<GeoPoint, String?>?>(null) }
    var permissionCheckTick by remember { mutableIntStateOf(0) }

    // Свои мобильные отметки этого устройства (карта + CameraDetail)
    var ownReportIds by remember {
        val initial = mobileCameraService?.lastSentId?.let { setOf(toMobileCameraId(it)) } ?: emptySet()
        mutableStateOf(initial)
    }
    LaunchedEffect(sentReportServerId, mobileCameraService?.lastSentId) {
        val added = buildSet {
            sentReportServerId?.let { add(toMobileCameraId(it)) }
            mobileCameraService?.lastSentId?.let { add(toMobileCameraId(it)) }
        }
        if (added.isNotEmpty()) ownReportIds = ownReportIds + added
    }

    // Ориентация карты (FREE / FOLLOWING / HEADING), ручной выбор действует в пределах поездки
    var orientation by remember { mutableStateOf(if (isTripActive) MapOrientation.HEADING else MapOrientation.FOLLOWING) }
    var orientationChosenByHand by remember { mutableStateOf(false) }
    var orientationChosenInTrip by remember { mutableStateOf(false) }
    val orientationLatest by rememberUpdatedState(orientation)
    val orientationChosenByHandLatest by rememberUpdatedState(orientationChosenByHand)
    val orientationChosenInTripLatest by rememberUpdatedState(orientationChosenInTrip)
    val isTripActiveLatest by rememberUpdatedState(isTripActive)
    val isFrameParkedLatest by rememberUpdatedState(isFrameParked)

    // Семейная трансляция в поездке (пауза — в единой строке объявлений)
    var familyPausedLocally by remember { mutableStateOf(false) }
    LaunchedEffect(familySharingActive) { familyPausedLocally = false }
    val isFamilyWatching = familySharingActive && !familyPausedLocally && isTripActive

    // Гистерезис стоянки для подсказки «Куда едем?» в свободной поездке
    var whereToShown by remember { mutableStateOf(false) }

    // Измеренные кромки панелей для кадра поездки и поповеров
    var screenHeightPx by remember { mutableIntStateOf(0) }
    var topPanelsBottomPx by remember { mutableIntStateOf(0) }
    var bottomPanelsHeightPx by remember { mutableIntStateOf(0) }
    var bottomStackTopPx by remember { mutableIntStateOf(0) }
    var bottomAlertTopPx by remember { mutableIntStateOf(0) }

    val isPickingPlaceLatest by rememberUpdatedState(isPickingPlace)
    val isAddingCustomCameraLatest by rememberUpdatedState(isAddingCustomCamera)
    val isPickingActive = isPickingPlace || isAddingCustomCamera

    val hasDismissibleOverlay = activePopover != null ||
        reportPickerPoint != null ||
        isAddingCustomCamera ||
        pressedPoint != null
    BackHandler(enabled = hasDismissibleOverlay) {
        when {
            activePopover != null -> activePopover = null
            reportPickerPoint != null -> reportPickerPoint = null
            isAddingCustomCamera -> isAddingCustomCamera = false
            pressedPoint != null -> pressedPoint = null
        }
    }

    LaunchedEffect(isFollowing) {
        if (!isFollowing && orientation != MapOrientation.FREE) {
            orientation = MapOrientation.FREE
            orientationChosenByHand = false
            orientationChosenInTrip = false
        }
    }

    LaunchedEffect(locationEngine) {
        locationEngine.telemetry
            .map { it.speedKmh }
            .collect { speed ->
                val active = isTripActiveLatest
                val nextRow = if (!active) {
                    false
                } else {
                    TripScreenLayout.whereToRow(
                        wasShown = whereToShown,
                        frameParked = isFrameParkedLatest,
                        speedKmh = speed,
                    )
                }
                if (nextRow != whereToShown) whereToShown = nextRow
            }
    }
    LaunchedEffect(isFrameParked, isTripActive) {
        if (!isTripActive) {
            whereToShown = false
        } else {
            val speed = locationEngine.telemetry.value.speedKmh
            val nextRow = TripScreenLayout.whereToRow(
                wasShown = whereToShown,
                frameParked = isFrameParked,
                speedKmh = speed,
            )
            if (nextRow != whereToShown) whereToShown = nextRow
        }
    }

    LaunchedEffect(isTripActive) {
        mapController.resetCameraDirector()
        activePopover = null
        if (isTripActive) {
            orientationChosenByHand = false
            orientationChosenInTrip = false
            orientation = MapOrientation.HEADING
            mapController.setFollowing(true)
            val curSettings = settings.current
            val curTrip = locationEngine.tripState.value
            val mutedNow = isMapSoundEffectivelyMuted(
                soundEnabled = curSettings.soundEnabled,
                isMutedThisTrip = curTrip.isMutedThisTrip,
                muteUntilTripEnd = curSettings.muteUntilTripEnd,
            )
            if (!mutedNow && isDeviceOutputVolumeMuted(context, alertPlayer, curSettings.audioOutputRoute)) {
                showZeroVolumeHint = true
                zeroVolumeHintTick++
            }
        } else {
            showMuteNotice = false
            familyPausedLocally = false
            whereToShown = false
            mapController.setSpeedRingOver(null)
            val tripHandChoice = orientationChosenByHand && orientationChosenInTrip
            if (!(tripHandChoice && orientation != MapOrientation.FREE)) {
                orientation = MapOrientation.FOLLOWING
            }
            orientationChosenByHand = false
            orientationChosenInTrip = false
        }
    }

    fun applyAutoHeadingOnAppear() {
        val tripHandChoice = orientationChosenByHandLatest && orientationChosenInTripLatest
        if (isTripActiveLatest && orientationLatest == MapOrientation.FOLLOWING && !tripHandChoice) {
            orientation = MapOrientation.HEADING
            mapController.setFollowing(true)
        }
    }

    LaunchedEffect(Unit) { applyAutoHeadingOnAppear() }

    LaunchedEffect(alertSnap.isApproaching) {
        if (alertSnap.isApproaching) {
            activePopover = null
            if (activeSheet == MapSheet.Layers || isTripActive) {
                activeSheet = null
            }
        }
    }

    LaunchedEffect(activeSheet, isPickingActive) {
        if (activeSheet != null || isPickingActive) {
            activePopover = null
        }
        if (activeSheet == MapSheet.AlongRoute || activeSheet is MapSheet.LongTrip) {
            searchIndexStore?.ensureIndexFor(coarseUserCoord ?: AppConfig.MAP_FALLBACK_CENTER)
        }
    }

    LaunchedEffect(hasArrived) { if (hasArrived) arrivalDismissed = false }
    LaunchedEffect(routeError) { if (routeError == null) dismissedRouteError = null }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissionCheckTick++
                applyAutoHeadingOnAppear()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val hasLocationPermission = remember(permissionCheckTick) {
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    val keepScreenOnActive = appState.keepScreenOn && isTripActive
    DisposableEffect(view, keepScreenOnActive) {
        val prev = view.keepScreenOn
        view.keepScreenOn = keepScreenOnActive
        onDispose { view.keepScreenOn = prev }
    }

    // --- День / Ночь ---
    var isSunDaytime by remember {
        mutableStateOf(
            Sun.isDaytime(
                locationEngine.telemetry.value.coordinate ?: AppConfig.MAP_FALLBACK_CENTER,
                System.currentTimeMillis() / 1000.0,
            ),
        )
    }
    LaunchedEffect(appState.mapAppearance, hasGpsFix) {
        if (appState.mapAppearance != MapAppearance.AUTO) return@LaunchedEffect
        while (isActive) {
            val coord = locationEngine.telemetry.value.coordinate ?: AppConfig.MAP_FALLBACK_CENTER
            isSunDaytime = Sun.isDaytime(coord, System.currentTimeMillis() / 1000.0)
            delay(MapScreenConst.SUN_REFRESH_INTERVAL_MS)
        }
    }
    val isDark = when (appState.mapAppearance) {
        MapAppearance.LIGHT -> false
        MapAppearance.DARK -> true
        MapAppearance.AUTO -> !isSunDaytime
    }

    // --- Знакомые (тихие) камеры, балл пробок и оценка Дом/Работа ---
    val familiarCameraIds = remember(tripHistory, appState.smartSilenceEnabled) {
        computeFamiliarCameraIds(tripHistory, appState.smartSilenceEnabled)
    }
    val cityTrafficScore = remember(trafficSnapshot) { computeCityTrafficScore(trafficSnapshot) }
    val commuteMinutes = remember(tripHistory, appState.homePlace, appState.workPlace) {
        val home = appState.homePlace
        val work = appState.workPlace
        if (home == null || work == null || tripHistory.isEmpty()) null to null
        else {
            val toHome = CommuteStats.summarize(tripHistory, home.coordinate, work.coordinate, toWork = false)
                ?.medianSeconds?.let { (it / 60.0).roundToInt().coerceAtLeast(1) }
            val toWork = CommuteStats.summarize(tripHistory, home.coordinate, work.coordinate, toWork = true)
                ?.medianSeconds?.let { (it / 60.0).roundToInt().coerceAtLeast(1) }
            toHome to toWork
        }
    }

    // --- Фильтрация камер и расчёт камер/пробок вдоль маршрута ---
    val filteredCameras = remember(allCameras, appState.cameraFilter) {
        filterCamerasForMap(allCameras, appState.cameraFilter)
    }
    var preparedRoutes by remember {
        mutableStateOf<Pair<List<RouteOption>, List<PreparedRouteGeometry?>>>(emptyList<RouteOption>() to emptyList())
    }
    LaunchedEffect(routeHeader.alternatives) {
        if (routeHeader.alternatives.isEmpty()) {
            preparedRoutes = emptyList<RouteOption>() to emptyList()
            return@LaunchedEffect
        }
        val built = withContext(Dispatchers.Default) {
            routeHeader.alternatives.map { opt -> prepareRouteGeometry(opt) }
        }
        preparedRoutes = routeHeader.alternatives to built
    }

    var allRouteCameras by remember { mutableStateOf<List<List<RouteCameraEntry>>>(emptyList()) }
    LaunchedEffect(preparedRoutes, filteredCameras) {
        val (_, geoms) = preparedRoutes
        if (geoms.isEmpty()) {
            allRouteCameras = emptyList()
            return@LaunchedEffect
        }
        allRouteCameras = withContext(Dispatchers.Default) {
            geoms.map { geom -> if (geom != null) findCamerasAlongRoute(geom, filteredCameras) else emptyList() }
        }
    }
    val routeCameraCounts = remember(allRouteCameras) { allRouteCameras.map { it.size } }
    val selectedRouteCameras = remember(allRouteCameras, routeHeader.selectedIndex) {
        allRouteCameras.getOrElse(routeHeader.selectedIndex) { emptyList() }
    }
    val routeCameraZones = remember(selectedRouteCameras) {
        CameraZonePolicy.routeZones(
            selectedRouteCameras.map { it.camera to it.alongMeters },
        )
    }

    var allRouteTraffic by remember { mutableStateOf<List<List<TrafficEdge>>>(emptyList()) }
    var routeTrafficDelays by remember { mutableStateOf<List<Double?>>(emptyList()) }
    LaunchedEffect(preparedRoutes, trafficSnapshot, appState.trafficLayerEnabled) {
        val (_, geoms) = preparedRoutes
        val liveEdges = if (appState.trafficLayerEnabled) trafficService.liveEdgesForRoute() else emptyList()
        if (liveEdges.isEmpty() || geoms.isEmpty()) {
            allRouteTraffic = emptyList()
            routeTrafficDelays = emptyList()
            return@LaunchedEffect
        }
        val (edgesByRoute, delays) = withContext(Dispatchers.Default) {
            val allEdges = geoms.map { geom -> if (geom != null) findTrafficEdgesAlongRoute(geom, liveEdges) else emptyList() }
            val delayList = allEdges.map { edges -> estimateTrafficDelaySeconds(edges) }
            allEdges to delayList
        }
        allRouteTraffic = edgesByRoute
        routeTrafficDelays = delays
    }
    val routeTrafficEdges = remember(allRouteTraffic, preparedRoutes, routeHeader.activeRoute?.id, routeHeader.selectedIndex) {
        val (opts, _) = preparedRoutes
        val activeId = routeHeader.activeRoute?.id
        val idx = if (activeId != null) opts.indexOfFirst { it.id == activeId } else routeHeader.selectedIndex
        if (idx in allRouteTraffic.indices) allRouteTraffic[idx] else emptyList()
    }

    // --- Вычисляемые флаги видимости и геометрия кадра поездки ---
    val freshFinishedTrip = lastFinishedTrip?.takeIf { !isTripActive && it.id != dismissedFinishedTripId }
    val arrivalShown = hasArrived && !arrivalDismissed && (isTripActive || freshFinishedTrip == null)
    val showsControlColumn = !arrivalShown && !isPickingActive
    val alertLayout = when {
        isGuiding -> ApproachAlertLayout.BOTTOM_CARD
        !isTripActive && (routePhase == NavigationFlow.Phase.CHOOSING || isBuildingRoute) -> ApproachAlertLayout.TOP_CARD
        else -> ApproachAlertLayout.FULL_SCREEN
    }
    val showsFullScreenAlert = alertSnap.isApproaching && alertLayout == ApproachAlertLayout.FULL_SCREEN && !isPickingActive
    val showsTopCardAlert = alertSnap.isApproaching && alertLayout == ApproachAlertLayout.TOP_CARD && !isPickingActive
    val showsBottomCardAlert = alertSnap.isApproaching && alertLayout == ApproachAlertLayout.BOTTOM_CARD && !isPickingActive

    LaunchedEffect(showsBottomCardAlert) {
        if (!showsBottomCardAlert) bottomAlertTopPx = 0
    }

    val currentTripStartSec = locationEngine.tripState.value.startedAtSec
    val showsDestinationGuess = isFreeDrive &&
        whereToShown &&
        !hasActiveReportPrompt &&
        dismissedGuessTripStart != currentTripStartSec

    val tripDestinationGuess = remember(
        showsDestinationGuess,
        appState.destinationSuggestionsEnabled,
        appState.workDriverMode,
        appState.homePlace,
        appState.workPlace,
        commuteMinutes,
        coarseUserCoord,
        tripHistory.firstOrNull()?.id,
        isUz,
    ) {
        if (!showsDestinationGuess || !appState.destinationSuggestionsEnabled || appState.workDriverMode) {
            null
        } else {
            val here = locationEngine.telemetry.value.coordinate
            val origin = DestinationGuess.origin(
                DestinationGuess.Boarding(
                    isTripActive = isTripActive,
                    current = here,
                    tripStartedAtSec = locationEngine.tripState.value.startedAtSec,
                    tripStart = locationEngine.tripStartCoordinate,
                    previousTripEnd = tripHistory.firstOrNull()?.endCoordinate,
                ),
            )
            resolveTripDestinationGuess(
                home = appState.homePlace,
                work = appState.workPlace,
                homeMinutes = commuteMinutes.first,
                workMinutes = commuteMinutes.second,
                origin = origin,
                current = here,
                hourOfDay = LocalTime.now().hour,
                isUz = isUz,
            )
        }
    }

    val panelGapPx = remember(density) { with(density) { RadarSpace.gap.roundToPx() } }
    val viewHeightPx = screenHeightPx.toDouble()
    val viewHeightDp = if (viewHeightPx > 1.0) viewHeightPx / density.density else 0.0
    val effectiveTopPx = if (topPanelsBottomPx > 0) topPanelsBottomPx + panelGapPx else 0
    val baseBottomTopPx = if (bottomStackTopPx > 0) bottomStackTopPx - panelGapPx else 0

    val clearTopShare = if (viewHeightPx > 1.0 && effectiveTopPx > 0) {
        (effectiveTopPx.toDouble() / viewHeightPx).coerceIn(0.0, 0.5)
    } else 0.14

    val effectiveBottomPanelTopPx = when {
        showsBottomCardAlert && bottomAlertTopPx > 0 && baseBottomTopPx > 0 ->
            minOf(baseBottomTopPx, bottomAlertTopPx - panelGapPx)
        showsBottomCardAlert && bottomAlertTopPx > 0 ->
            bottomAlertTopPx - panelGapPx
        else -> baseBottomTopPx
    }
    val clearBottomShare = if (viewHeightPx > 1.0 && effectiveBottomPanelTopPx > 0) {
        ((viewHeightPx - effectiveBottomPanelTopPx.toDouble()) / viewHeightPx).coerceIn(0.0, 0.75)
    } else 0.16

    val clearTopLatest by rememberUpdatedState(clearTopShare)
    val clearBottomLatest by rememberUpdatedState(clearBottomShare)
    val viewHeightDpLatest by rememberUpdatedState(viewHeightDp)

    // ==================== Императивные привязки к RadarMapController ====================

    // 1. Стиль карты: предпочитаем скачанные оффлайн PMTiles региона даже при наличии сети
    LaunchedEffect(
        isDark,
        isTripActive,
        appState.drive3DEnabled,
        appState.buildingsLayerEnabled,
        appState.placesLayerEnabled,
        deviceHealth.pitchAllowed,
        thermalReduced,
        isUz,
        tileRelease?.version,
        tileServerDown,
        isOnline,
        downloadedRegionIds,
        offlineCatalog,
        coarseUserCoord,
    ) {
        val offlineFiles = offlineRegionService?.localPmtilesFiles(
            coarseUserCoord ?: AppConfig.MAP_FALLBACK_CENTER,
        )
        mapController.setStyleConfig(
            MapStyleConfig(
                isDark = isDark,
                driveMode = isTripActive,
                drive3d = appState.drive3DEnabled && deviceHealth.pitchAllowed,
                showBuildings3d = appState.buildingsLayerEnabled,
                showPlaces = appState.placesLayerEnabled,
                labelLanguage = if (isUz) "uz" else "ru",
                release = tileRelease,
                useSeedOnly = (tileServerDown || !isOnline) && offlineFiles == null,
                offlineOmtFile = offlineFiles?.first,
                offlineMvtFile = offlineFiles?.second,
                isOffline = !isOnline,
                thermalReduced = thermalReduced,
            ),
        )
    }

    // 2. Потолок FPS рендерера по тепловому и батарейному состоянию
    LaunchedEffect(deviceMaxFps, isTripActive) {
        val idleCap = if (isTripActive) MapFpsMode.FULL.maxFps else MapFpsMode.CRUISE.maxFps
        mapController.setMaxFps(minOf(deviceMaxFps, idleCap))
    }

    // 3. Стиль курсора автомобиля
    LaunchedEffect(appState.cursorStyle) {
        mapController.setCursorStyle(appState.cursorStyle.toMapCursorStyle())
    }

    // 4. Камеры (включая familiarCameraIds + ownReportIds + лимит тревожной камеры + квантованный курс) и зона фиксации
    val alertCameraLimit = remember(alertSnap.alertCameraId, filteredCameras, limitIndex, alertCurrentLimit) {
        val alertId = alertSnap.alertCameraId ?: return@remember null
        val alertCam = filteredCameras.firstOrNull { it.id == alertId }
        val nearLimit = alertCam?.let { (limitIndex ?: speedLimitService?.limitIndex?.value)?.limitNear(it.coordinate) }
        (nearLimit ?: alertCurrentLimit)?.takeIf { it > 0 }
    }
    LaunchedEffect(
        filteredCameras,
        alertSnap.alertCameraId,
        alertCameraLimit,
        selectedRouteCameras,
        familiarCameraIds,
        ownReportIds,
        liveLookRevision,
        quantizedCourseDeg,
    ) {
        val alertId = alertSnap.alertCameraId
        val alertCam = alertId?.let { id -> filteredCameras.firstOrNull { it.id == id } }
        val cameraLimits = if (alertId != null && alertCameraLimit != null && alertCameraLimit > 0) {
            mapOf(alertId to alertCameraLimit)
        } else {
            emptyMap()
        }
        val pathIds = selectedRouteCameras.mapTo(HashSet(selectedRouteCameras.size)) { it.camera.id }
        mapController.setCameras(
            cameras = filteredCameras,
            alertCameraId = alertId,
            pathCameraIds = pathIds,
            cameraLimits = cameraLimits,
            familiarCameraIds = familiarCameraIds,
            ownReportIds = ownReportIds,
            liveLookRevision = liveLookRevision,
            drivingCourseDeg = quantizedCourseDeg,
        )
        mapController.setCameraZone(
            center = alertCam?.coordinate,
            bearingDeg = alertCam?.dir?.toDouble(),
            lengthMeters = AppConfig.PASS_ZONE_METERS,
        )
    }

    // 5. Живые пробки, АГНКС, очаги треног и припаркованная машина
    LaunchedEffect(trafficSnapshot, appState.trafficLayerEnabled) {
        mapController.setTraffic(if (appState.trafficLayerEnabled) trafficSnapshot else null)
    }
    LaunchedEffect(cngStations, appState.placesLayerEnabled, appState.vehicleEnergy) {
        val showCng = appState.placesLayerEnabled || appState.vehicleEnergy == VehicleEnergy.CNG
        mapController.setCngStations(if (showCng) cngStations else emptyList())
    }
    LaunchedEffect(hotspots, appState.tripodHotspotsEnabled) {
        mapController.setTripodZones(if (appState.tripodHotspotsEnabled) hotspots else emptyList())
    }
    LaunchedEffect(parkedCar) {
        mapController.setParkedCar(parkedCar?.coordinate)
    }

    // 6. Пер-тиковое линейное слежение за GPS
    LaunchedEffect(locationEngine, mapController) {
        locationEngine.telemetry.collect { tel ->
            val pt = tel.snappedCoordinate ?: tel.coordinate ?: return@collect
            val acc = tel.accuracyMeters.takeIf { it.isFinite() } ?: 0.0
            val tripActiveNow = locationEngine.tripState.value.isActive
            val routeNow = locationEngine.routeState.value
            val curSettings = settings.current
            val healthNow = locationEngine.deviceHealth.value
            val curOrientation = orientationLatest
            val halo = locationEngine.accuracyHaloMeters(allowed = true)
            val ringOver = locationEngine.speedRingOver(allowed = tripActiveNow)
            mapController.setSpeedRingOver(ringOver)

            if (mapController.isFollowing.value &&
                curOrientation != MapOrientation.FREE &&
                !isPickingPlaceLatest &&
                !isAddingCustomCameraLatest
            ) {
                val headingUp = curOrientation == MapOrientation.HEADING
                val cameraBearing = if (tripActiveNow && headingUp) {
                    RouteHeading.course(tel.course, locationEngine.routeHeadingAhead()).takeIf { it >= 0.0 }
                } else {
                    null
                }
                val vh = viewHeightDpLatest
                val carYOverride = if (tripActiveNow && vh > 1.0) {
                    TripScreenLayout.phoneMeY(
                        viewHeight = vh,
                        clearTop = clearTopLatest,
                        clearBottom = clearBottomLatest,
                        cursorHalf = curSettings.cursorStyle.screenHalfHeightDp(),
                    )
                } else {
                    null
                }
                mapController.followLocation(
                    point = pt,
                    bearingDeg = tel.course,
                    speedKmh = tel.speedKmh,
                    maneuverDistanceMeters = routeNow.distanceToManeuverMeters.takeIf { it.isFinite() },
                    pitchAllowed = headingUp && healthNow.pitchAllowed &&
                        (if (tripActiveNow) curSettings.drive3DEnabled else curSettings.tilt3DEnabled),
                    northUp = !headingUp,
                    accuracyMeters = acc,
                    cameraBearingDeg = cameraBearing,
                    clearTop = clearTopLatest,
                    clearBottom = clearBottomLatest,
                    carYOverride = carYOverride,
                    isTripActive = tripActiveNow,
                    accuracyHaloMeters = halo,
                )
            } else {
                mapController.setUserPosition(
                    point = pt,
                    bearingDeg = tel.course,
                    accuracyMeters = halo ?: 0.0,
                )
            }
        }
    }

    val lastAppliedInsets = remember(mapController) { mutableStateOf<Triple<Double, Double, Boolean>?>(null) }
    LaunchedEffect(clearTopShare, clearBottomShare, isTripActive) {
        if (!isTripActive) {
            lastAppliedInsets.value = null
            return@LaunchedEffect
        }
        val prev = lastAppliedInsets.value
        val meaningfulChange = prev == null ||
            prev.third != isTripActive ||
            abs(prev.first - clearTopShare) >= CameraMotionPolicy.ANCHOR_Y_THRESHOLD ||
            abs(prev.second - clearBottomShare) >= CameraMotionPolicy.ANCHOR_Y_THRESHOLD
        if (!meaningfulChange) return@LaunchedEffect

        // Короткий debounce, чтобы многокадровые промеры панелей не боролись с 1 Гц телеметрией
        delay(60L)
        if (!mapController.isFollowing.value ||
            orientationLatest == MapOrientation.FREE ||
            isPickingPlaceLatest ||
            isAddingCustomCameraLatest
        ) {
            return@LaunchedEffect
        }
        val tel = locationEngine.telemetry.value
        val pt = tel.snappedCoordinate ?: tel.coordinate ?: return@LaunchedEffect
        val vh = viewHeightDpLatest
        if (vh <= 1.0) return@LaunchedEffect
        val headingUp = orientationLatest == MapOrientation.HEADING
        val cameraBearing = if (headingUp) {
            RouteHeading.course(tel.course, locationEngine.routeHeadingAhead()).takeIf { it >= 0.0 }
        } else {
            null
        }
        val halo = locationEngine.accuracyHaloMeters(allowed = true)
        val curSettings = settings.current
        val carY = TripScreenLayout.phoneMeY(
            viewHeight = vh,
            clearTop = clearTopShare,
            clearBottom = clearBottomShare,
            cursorHalf = curSettings.cursorStyle.screenHalfHeightDp(),
        )
        lastAppliedInsets.value = Triple(clearTopShare, clearBottomShare, isTripActive)
        mapController.followLocation(
            point = pt,
            bearingDeg = tel.course,
            speedKmh = tel.speedKmh,
            maneuverDistanceMeters = locationEngine.routeState.value.distanceToManeuverMeters.takeIf { it.isFinite() },
            pitchAllowed = headingUp && locationEngine.deviceHealth.value.pitchAllowed && curSettings.drive3DEnabled,
            northUp = !headingUp,
            accuracyMeters = tel.accuracyMeters.takeIf { it.isFinite() } ?: 0.0,
            durationMs = 250,
            cameraBearingDeg = cameraBearing,
            clearTop = clearTopShare,
            clearBottom = clearBottomShare,
            carYOverride = carY,
            isTripActive = true,
            accuracyHaloMeters = halo,
        )
    }

    // 7a. Пин цели маршрута
    LaunchedEffect(mapController, routeHeader.destination) {
        mapController.setDestination(routeHeader.destination)
    }

    // 7b. Альтернативные маршруты
    LaunchedEffect(mapController, routePhase, routeHeader.alternatives, routeHeader.selectedIndex) {
        if (routePhase == NavigationFlow.Phase.CHOOSING && routeHeader.alternatives.size > 1) {
            val alts = routeHeader.alternatives.mapIndexedNotNull { idx, opt ->
                if (idx == routeHeader.selectedIndex || opt.points.size < 2) null
                else AlternativeRoute(id = idx, coordinates = opt.points)
            }
            mapController.setAlternativeRoutes(alts)
        } else {
            mapController.setAlternativeRoutes(emptyList())
        }
    }

    // 7c. Пер-тиковое обновление прогресса активной линии маршрута
    val hadActiveRoute = remember(mapController) { mutableStateOf(false) }
    val alertCameraIdLatest by rememberUpdatedState(alertSnap.alertCameraId)
    LaunchedEffect(locationEngine, mapController, routeTrafficEdges, routeCameraZones, alertSnap.alertCameraId) {
        locationEngine.routeState
            .map { Triple(it.activeRoute, it.routeAlongMeters, it.nextManeuver?.distanceAlongMeters) }
            .distinctUntilChanged()
            .collect { (active, alongMeters, maneuverAlong) ->
                if (active != null && active.points.size >= 2) {
                    hadActiveRoute.value = true
                    mapController.setActiveRoute(
                        coords = active.points,
                        progressMeters = alongMeters,
                        maneuverAlongMeters = maneuverAlong,
                        routeTrafficEdges = routeTrafficEdges,
                        routeCameraZones = routeCameraZones,
                        alertCameraId = alertCameraIdLatest,
                    )
                } else if (hadActiveRoute.value) {
                    hadActiveRoute.value = false
                    mapController.clearRoute()
                }
            }
    }

    // 8. Автофокус превью при выборе маршрута и возврат слежения при старте ведения
    LaunchedEffect(routePhase, routeHeader.activeRoute?.id, routeHeader.alternatives.size) {
        when (routePhase) {
            NavigationFlow.Phase.CHOOSING -> {
                val allPts = routeHeader.alternatives.flatMap { it.points }
                    .ifEmpty { routeHeader.activeRoute?.points.orEmpty() }
                if (allPts.size >= 2) mapController.fitBounds(allPts)
            }
            NavigationFlow.Phase.GUIDING -> {
                orientation = MapOrientation.HEADING
                orientationChosenByHand = false
                orientationChosenInTrip = false
                mapController.setFollowing(true)
            }
            NavigationFlow.Phase.FREE -> Unit
        }
    }

    // --- Единая поверхность погоды (Stage 1) и системные статус-баннеры (MapTopQueue) ---
    val activeWeatherHazard = remember(weatherToday, roadWeather, appState.roadWeatherAlertsEnabled, isUz, coarseUserCoord) {
        if (!appState.roadWeatherAlertsEnabled) null
        else resolveActiveWeatherHazard(
            weatherToday = weatherToday,
            roadWeather = roadWeather,
            near = coarseUserCoord ?: AppConfig.MAP_FALLBACK_CENTER,
            nowSec = System.currentTimeMillis() / 1000L,
            isUz = isUz,
        )
    }
    val weatherHazardKey = activeWeatherHazard?.let { "${it.kind}|${it.title}" }
    val showWeatherCard = isIdle && activeWeatherHazard != null && dismissedWeatherKey != weatherHazardKey

    val systemBannerItem = remember(
        hasLocationPermission,
        camerasLoaded,
        allCameras.isEmpty(),
        isOnline,
        tileServerDown,
        deviceHealth.isOverheated,
        deviceHealth.isSavingBattery,
        dismissedBanners,
        isTripActive,
    ) {
        val wanted = buildSet {
            if (!hasLocationPermission) add(MapTopQueue.Item.ACCESS)
            if (camerasLoaded && allCameras.isEmpty()) add(MapTopQueue.Item.CAMERAS_FAILED)
            if (!isOnline && MapTopQueue.Item.OFFLINE !in dismissedBanners) add(MapTopQueue.Item.OFFLINE)
            if (tileServerDown && MapTopQueue.Item.SERVER_DOWN !in dismissedBanners) add(MapTopQueue.Item.SERVER_DOWN)
            if (deviceHealth.isOverheated && MapTopQueue.Item.OVERHEATED !in dismissedBanners) add(MapTopQueue.Item.OVERHEATED)
            if (deviceHealth.isSavingBattery && MapTopQueue.Item.SAVING_BATTERY !in dismissedBanners) add(MapTopQueue.Item.SAVING_BATTERY)
        }
        MapTopQueue.pick(wanted, inTrip = isTripActive)
    }

    // --- Вспомогательные действия ---
    fun openAppLocationSettings() {
        runCatching {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    fun requestRoute(point: GeoPoint, label: String?, stop: GeoPoint? = null) {
        lastRequestedRoute = point to label
        locationEngine.buildRoute(to = point, label = label, stop = stop)
    }

    fun shareText(text: String) {
        runCatching {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            val chooser = Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
        }
    }

    fun shareCurrentRouteArrival() {
        val route = locationEngine.routeState.value
        val active = route.activeRoute ?: return
        val nowSec = System.currentTimeMillis() / 1000.0
        val remSec = if (route.phase == NavigationFlow.Phase.GUIDING && route.remainingSeconds > 0.0) {
            route.remainingSeconds
        } else {
            active.durationSeconds
        }
        val eta = RadarFormatting.clockTime(ArrivalClock.rounded(ArrivalClock.raw(nowSec, remSec)))
        val dest = route.destinationLabel?.takeIf { it.isNotBlank() }
        val text = if (isUz) {
            if (dest != null) "Yoʻldaman: $dest, taxminan $eta da yetib boraman."
            else "Yoʻldaman, taxminan $eta da yetib boraman."
        } else {
            if (dest != null) "Еду в «$dest», буду примерно в $eta."
            else "Еду, буду примерно в $eta."
        }
        shareText(text)
    }

    fun shareTripSummary(trip: TripRecord) {
        val dist = RadarFormatting.distance(trip.distanceMeters, langCode)
        val dur = RadarFormatting.duration(trip.movingDuration.takeIf { it > 0.0 } ?: trip.duration, langCode)
        val scorePart = trip.score?.roundToInt()?.let { s ->
            if (isUz) " · $s ball" else " · балл $s"
        }.orEmpty()
        val text = if (isUz) {
            "RadarMap safari: $dist · $dur · kameralar: ${trip.camerasPassed}$scorePart"
        } else {
            "Поездка в RadarMap: $dist · $dur · камер: ${trip.camerasPassed}$scorePart"
        }
        shareText(text)
    }

    fun fitRouteOverview() {
        val allPts = routeHeader.alternatives.flatMap { it.points }
            .ifEmpty { routeHeader.activeRoute?.points.orEmpty() }
        if (allPts.size >= 2) {
            orientation = MapOrientation.FREE
            orientationChosenByHand = true
            orientationChosenInTrip = isTripActive
            mapController.fitBounds(allPts)
        }
    }

    fun cycleMapOrientation() {
        val tel = locationEngine.telemetry.value
        val pt = tel.snappedCoordinate ?: tel.coordinate ?: AppConfig.MAP_FALLBACK_CENTER
        val zoom = if (isTripActive) MapScreenConst.RECENTER_DRIVE_ZOOM else MapScreenConst.RECENTER_IDLE_ZOOM
        val next = when (orientation) {
            MapOrientation.FREE -> if (isTripActive) MapOrientation.HEADING else MapOrientation.FOLLOWING
            MapOrientation.FOLLOWING -> MapOrientation.HEADING
            MapOrientation.HEADING -> MapOrientation.FOLLOWING
        }
        orientation = next
        orientationChosenByHand = true
        orientationChosenInTrip = isTripActive
        val headingUp = next == MapOrientation.HEADING
        val pitch = if (headingUp && deviceHealth.pitchAllowed &&
            (if (isTripActive) appState.drive3DEnabled else appState.tilt3DEnabled)
        ) {
            if (isTripActive) AppConfig.ENGINE_MAP_PITCH_DEGREES * 0.75 else MapScreenConst.STANDING_TILT_DEGREES
        } else {
            0.0
        }
        mapController.recenter(
            point = pt,
            bearingDeg = if (headingUp) tel.course else 0.0,
            zoom = zoom,
            pitchDeg = pitch,
        )
    }

    val effectiveMuted = isMapSoundEffectivelyMuted(
        soundEnabled = appState.soundEnabled,
        isMutedThisTrip = isMutedThisTrip,
        muteUntilTripEnd = appState.muteUntilTripEnd,
    )

    LaunchedEffect(effectiveMuted) {
        if (effectiveMuted) showZeroVolumeHint = false
    }

    LaunchedEffect(showZeroVolumeHint, zeroVolumeHintTick) {
        if (showZeroVolumeHint) {
            delay(4_500L)
            showZeroVolumeHint = false
        }
    }

    fun maybeShowZeroVolumeHint() {
        if (isDeviceOutputVolumeMuted(context, alertPlayer, appState.audioOutputRoute)) {
            showZeroVolumeHint = true
            zeroVolumeHintTick++
        }
    }

    fun toggleMuteWithNotice() {
        val willMute = !effectiveMuted
        locationEngine.toggleTripSound()
        showMuteNotice = isTripActive && willMute
        if (!willMute) {
            maybeShowZeroVolumeHint()
        }
    }

    val initialCenter = remember { locationEngine.telemetry.value.coordinate ?: AppConfig.MAP_FALLBACK_CENTER }

    // ==================== Компоновка экрана ====================

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { size ->
                if (abs(size.height - screenHeightPx) > 2) {
                    screenHeightPx = size.height
                }
            },
    ) {
        // 1. Полноэкранная живая карта MapLibre (НИКОГДА не перерисовывается на 1 Гц!)
        RadarMapView(
            controller = mapController,
            modifier = Modifier.fillMaxSize(),
            tileReleaseStore = tileReleaseStore,
            initialCenter = initialCenter,
            initialZoom = MapScreenConst.INITIAL_MAP_ZOOM,
            isDark = isDark,
            drive3d = appState.drive3DEnabled && deviceHealth.pitchAllowed,
            showHorizonHaze = true,
            onTap = { tap ->
                if (isPickingActive) return@RadarMapView
                when (tap) {
                    is MapTapResult.CameraTap -> {
                        val found = filteredCameras.firstOrNull { it.id == tap.cameraId }
                            ?: allCameras.firstOrNull { it.id == tap.cameraId }
                        if (found != null) {
                            activeSheet = MapSheet.CameraDetail(found)
                        }
                    }
                    is MapTapResult.AltRouteTap -> {
                        locationEngine.selectAlternative(tap.routeId)
                    }
                    is MapTapResult.MapPointTap -> {
                        if (activePopover != null) {
                            activePopover = null
                            return@RadarMapView
                        }
                        if (pressedPoint != null || reportPickerPoint != null) {
                            pressedPoint = null
                            reportPickerPoint = null
                            return@RadarMapView
                        }
                        if (appState.tripodHotspotsEnabled && hotspots.isNotEmpty()) {
                            val tappedSpot = hotspots
                                .minByOrNull { GeoMath.fastDistance(tap.point, it.coordinate) }
                                ?.takeIf { GeoMath.fastDistance(tap.point, it.coordinate) <= MapScreenConst.HOTSPOT_TAP_RADIUS_METERS }
                            if (tappedSpot != null) {
                                activeSheet = MapSheet.TripodPlace(tappedSpot)
                            }
                        }
                    }
                }
            },
            onLongPress = { point ->
                val speedNow = locationEngine.telemetry.value.speedKmh
                if (!isPickingActive && !(isTripActive && speedNow >= 20.0)) {
                    activePopover = null
                    reportPickerPoint = null
                    pressedPoint = PressedMapPoint(coordinate = point)
                }
            },
            onUserGesture = {
                if (activePopover != null) activePopover = null
            },
        )

        // 2. Верхний слой HUD + правая колонка (НОЛЬ градиентов, НОЛЬ теней, 8pt сетка!)
        if (!isPickingActive) {
            val weatherCardHazard = if (showWeatherCard) activeWeatherHazard else null
            val hasIdleFullWidthBanner = !isTripActive && (
                hasPendingDriverCheck ||
                    showZeroVolumeHint ||
                    weatherCardHazard != null ||
                    systemBannerItem != null
                )

            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = RadarSpace.edge, end = RadarSpace.edge, top = RadarSpace.gap),
                verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
            ) {
                if (isTripActive) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { coords ->
                                val edge = (coords.positionInRoot().y + coords.size.height).roundToInt()
                                if (abs(edge - topPanelsBottomPx) > 2) {
                                    topPanelsBottomPx = edge
                                }
                            },
                        verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                    ) {
                        // Stage 2: ОДНА объединённая верхняя карточка поездки
                        TripTopCardLeaf(
                            locationEngine = locationEngine,
                            isGuiding = isGuiding,
                            speedLimitsEnabled = appState.speedLimitsEnabled,
                            overspeedToleranceKmh = appState.overspeedToleranceKmh,
                            isUz = isUz,
                            liveLookRevision = liveLookRevision,
                            familiarCameraIds = familiarCameraIds,
                            isMuted = effectiveMuted,
                            showNextCameraInPanel = appState.showNextCameraInPanel,
                            alertCardShown = showsBottomCardAlert || showsTopCardAlert || showsFullScreenAlert,
                            onTapCamera = { cam -> activeSheet = MapSheet.CameraDetail(cam) },
                        )

                        // Stage 2: ОДНА единая строка объявлений под верхней карточкой
                        TripAnnouncementRowLeaf(
                            locationEngine = locationEngine,
                            systemBannerItem = systemBannerItem,
                            isPassengerMode = isPassengerMode,
                            destinationGuess = tripDestinationGuess,
                            isFamilyWatching = isFamilyWatching,
                            isUz = isUz,
                            onOpenAppSettings = ::openAppLocationSettings,
                            onDismissSystemBanner = { item -> dismissedBanners = dismissedBanners + item },
                            onConfirmDriver = { locationEngine.setPassengerMode(false) },
                            onAcceptDestinationGuess = { guess -> requestRoute(guess.coordinate, guess.title) },
                            onDismissDestinationGuess = { dismissedGuessTripStart = currentTripStartSec },
                            onPauseFamily = {
                                familyPausedLocally = true
                                onPauseFamily?.invoke()
                            },
                            showZeroVolumeHint = showZeroVolumeHint,
                            onDismissZeroVolumeHint = { showZeroVolumeHint = false },
                        )
                    }

                    // Правая колонка управления — под полноширинной карточкой поездки
                    if (showsControlColumn) {
                        Box(modifier = Modifier.fillMaxWidth()) {
                            RightControlColumn(
                                isTripActive = true,
                                isTripMenuOpen = activePopover == MapPopover.TRIP_MENU,
                                orientation = orientation,
                                showZoomButtons = appState.showZoomButtons,
                                isMuted = effectiveMuted,
                                onToggleTripMenu = {
                                    activePopover = if (activePopover == MapPopover.TRIP_MENU) null
                                    else MapPopover.TRIP_MENU
                                },
                                onCycleOrientation = ::cycleMapOrientation,
                                onZoomIn = { mapController.zoomIn() },
                                onZoomOut = { mapController.zoomOut() },
                                onToggleMute = ::toggleMuteWithNotice,
                                modifier = Modifier.align(Alignment.TopEnd),
                            )
                        }
                    }
                } else if (!hasIdleFullWidthBanner) {
                    // Stage 1: Покой без полноширинных баннеров — чипы слева и правая колонка на одной верхней линии!
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .onGloballyPositioned { coords ->
                                    val edge = (coords.positionInRoot().y + coords.size.height).roundToInt()
                                    if (abs(edge - topPanelsBottomPx) > 2) {
                                        topPanelsBottomPx = edge
                                    }
                                },
                            horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IdleCameraChipLeaf(
                                locationEngine = locationEngine,
                                hasLocationPermission = hasLocationPermission,
                                familiarCameraIds = familiarCameraIds,
                                isMuted = effectiveMuted,
                                showNextCameraInPanel = appState.showNextCameraInPanel,
                                isUz = isUz,
                                liveLookRevision = liveLookRevision,
                                onTapCamera = { cam -> activeSheet = MapSheet.CameraDetail(cam) },
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            WeatherTodayChip(
                                weatherToday = weatherToday,
                                userPosition = coarseUserCoord,
                                enabled = appState.weatherTodayEnabled,
                                cardShown = showWeatherCard,
                                onClick = if (activeWeatherHazard != null) {
                                    { dismissedWeatherKey = null }
                                } else {
                                    null
                                },
                            )
                        }

                        if (showsControlColumn) {
                            RightControlColumn(
                                isTripActive = false,
                                isTripMenuOpen = activePopover == MapPopover.TRIP_MENU,
                                orientation = orientation,
                                showZoomButtons = appState.showZoomButtons,
                                isMuted = effectiveMuted,
                                onToggleTripMenu = {
                                    activePopover = if (activePopover == MapPopover.TRIP_MENU) null
                                    else MapPopover.TRIP_MENU
                                },
                                onCycleOrientation = ::cycleMapOrientation,
                                onZoomIn = { mapController.zoomIn() },
                                onZoomOut = { mapController.zoomOut() },
                                onToggleMute = ::toggleMuteWithNotice,
                            )
                        }
                    }
                } else {
                    // Stage 1: Покой с полноширинным баннером — колонка кнопок строго ниже баннера (без перекрытий)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { coords ->
                                val edge = (coords.positionInRoot().y + coords.size.height).roundToInt()
                                if (abs(edge - topPanelsBottomPx) > 2) {
                                    topPanelsBottomPx = edge
                                }
                            },
                        verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IdleCameraChipLeaf(
                                locationEngine = locationEngine,
                                hasLocationPermission = hasLocationPermission,
                                familiarCameraIds = familiarCameraIds,
                                isMuted = effectiveMuted,
                                showNextCameraInPanel = appState.showNextCameraInPanel,
                                isUz = isUz,
                                liveLookRevision = liveLookRevision,
                                onTapCamera = { cam -> activeSheet = MapSheet.CameraDetail(cam) },
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            WeatherTodayChip(
                                weatherToday = weatherToday,
                                userPosition = coarseUserCoord,
                                enabled = appState.weatherTodayEnabled,
                                cardShown = showWeatherCard,
                                onClick = if (activeWeatherHazard != null) {
                                    { dismissedWeatherKey = null }
                                } else {
                                    null
                                },
                            )
                        }

                        // Подтверждение автостарта без Bluetooth (15 с обратный отсчёт -> автостарт)
                        DriverCheckPromptLeaf(
                            locationEngine = locationEngine,
                            isUz = isUz,
                        )

                        // Единая поверхность погоды: либо карточка опасности, либо компактный чип (НИКОГДА оба!)
                        if (showZeroVolumeHint) {
                            ZeroVolumeHintBanner(
                                isUz = isUz,
                                onDismiss = { showZeroVolumeHint = false },
                            )
                        } else if (weatherCardHazard != null) {
                            WeatherTodayCard(
                                hazard = weatherCardHazard,
                                isUz = isUz,
                                onDismiss = { dismissedWeatherKey = weatherHazardKey },
                            )
                        } else if (systemBannerItem != null) {
                            SystemStatusBannerCard(
                                item = systemBannerItem,
                                isUz = isUz,
                                onOpenAppSettings = ::openAppLocationSettings,
                                onDismiss = { dismissedBanners = dismissedBanners + systemBannerItem },
                            )
                        }
                    }

                    if (showsControlColumn) {
                        Box(modifier = Modifier.fillMaxWidth()) {
                            RightControlColumn(
                                isTripActive = false,
                                isTripMenuOpen = activePopover == MapPopover.TRIP_MENU,
                                orientation = orientation,
                                showZoomButtons = appState.showZoomButtons,
                                isMuted = effectiveMuted,
                                onToggleTripMenu = {
                                    activePopover = if (activePopover == MapPopover.TRIP_MENU) null
                                    else MapPopover.TRIP_MENU
                                },
                                onCycleOrientation = ::cycleMapOrientation,
                                onZoomIn = { mapController.zoomIn() },
                                onZoomOut = { mapController.zoomOut() },
                                onToggleMute = ::toggleMuteWithNotice,
                                modifier = Modifier.align(Alignment.TopEnd),
                            )
                        }
                    }
                }
            }
        }

        // 3. Нижняя зона: ApproachAlert(BOTTOM_CARD) -> bottomPanels -> TripLiveBar / IdleDock / RoutePanel
        if (!isPickingActive) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(start = RadarSpace.edge, end = RadarSpace.edge, bottom = RadarSpace.gap),
                verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
            ) {
                AnimatedVisibility(
                    visible = showsBottomCardAlert,
                    enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                    exit = fadeOut(tween(140)) + shrinkVertically(tween(160)),
                    modifier = Modifier.onGloballyPositioned { coords ->
                        val topY = coords.positionInRoot().y.roundToInt()
                        if (showsBottomCardAlert && coords.size.height > 0 && abs(topY - bottomAlertTopPx) > 2) {
                            bottomAlertTopPx = topY
                        }
                    },
                ) {
                    ApproachAlertOverlayLeaf(
                        locationEngine = locationEngine,
                        layout = ApproachAlertLayout.BOTTOM_CARD,
                        speedLimitsEnabled = appState.speedLimitsEnabled,
                        overspeedToleranceKmh = appState.overspeedToleranceKmh,
                        isTripActive = isTripActive,
                        isMuted = effectiveMuted,
                        isUz = isUz,
                        onDismiss = { camId -> locationEngine.dismissApproachAlert(camId) },
                        onToggleMute = ::toggleMuteWithNotice,
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { coords ->
                            val topY = coords.positionInRoot().y.roundToInt()
                            val h = coords.size.height
                            if (abs(topY - bottomStackTopPx) > 2) bottomStackTopPx = topY
                            if (abs(h - bottomPanelsHeightPx) > 2) bottomPanelsHeightPx = h
                        },
                    verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                ) {
                    val activeError = routeError?.takeIf { it != dismissedRouteError }
                    if (isBuildingRoute || activeError != null) {
                        RouteBuildCard(
                            isBuilding = isBuildingRoute,
                            destinationLabel = routeHeader.destinationLabel,
                            routeError = activeError,
                            canRetry = lastRequestedRoute != null,
                            isUz = isUz,
                            onCancel = { locationEngine.clearRoute() },
                            onRetry = {
                                lastRequestedRoute?.let { (pt, lbl) -> requestRoute(pt, lbl) }
                            },
                            onDismissError = { dismissedRouteError = activeError },
                        )
                    }

                    // Хост ReportFlow вне активной панели поездки (например, при отказе 429 в покое)
                    if (!isTripActive || arrivalShown) {
                        RoadPromptHostLeaf(
                            locationEngine = locationEngine,
                            isUz = isUz,
                        )
                    }

                    val curPressed = pressedPoint
                    val curReportPoint = reportPickerPoint

                    when {
                        curPressed != null -> {
                            MapPointBar(
                                point = curPressed.coordinate,
                                title = curPressed.title,
                                userPosition = locationEngine.telemetry.value.coordinate,
                                inGuidingTrip = isGuiding,
                                isUz = isUz,
                                onRouteHere = {
                                    val lbl = curPressed.title ?: if (isUz) "Xaritadagi nuqta" else "Точка на карте"
                                    pressedPoint = null
                                    requestRoute(curPressed.coordinate, lbl)
                                },
                                onAddStop = if (isGuiding && routeHeader.destination != null) {
                                    {
                                        val dest = routeHeader.destination
                                        val lbl = routeHeader.destinationLabel
                                        pressedPoint = null
                                        if (dest != null) {
                                            requestRoute(dest, lbl, stop = curPressed.coordinate)
                                        }
                                    }
                                } else {
                                    null
                                },
                                onRadarHere = {
                                    pressedPoint = null
                                    reportPickerPoint = curPressed
                                },
                                onCancel = { pressedPoint = null },
                            )
                        }

                        curReportPoint != null -> {
                            ReportPickerBar(
                                isUz = isUz,
                                onPickType = { wireType ->
                                    val pt = curReportPoint.coordinate
                                    reportPickerPoint = null
                                    if (mobileCameraService != null) {
                                        scope.launch(Dispatchers.IO) {
                                            val resp = mobileCameraService.submitReport(
                                                lat = pt.lat,
                                                lon = pt.lon,
                                                type = wireType,
                                                courseDeg = locationEngine.telemetry.value.course.takeIf { it >= 0.0 },
                                            )
                                            if (resp != null && resp.id > 0) {
                                                withContext(Dispatchers.Main) {
                                                    ownReportIds = ownReportIds + toMobileCameraId(resp.id)
                                                }
                                            }
                                        }
                                    } else {
                                        locationEngine.reportMobileCamera(wireType)
                                    }
                                },
                                onCancel = { reportPickerPoint = null },
                            )
                        }

                        else -> {
                            if (freshFinishedTrip != null) {
                                TripEndCard(
                                    trip = freshFinishedTrip,
                                    isUz = isUz,
                                    onOpenDetail = {
                                        dismissedFinishedTripId = freshFinishedTrip.id
                                        onOpenTripDetail(freshFinishedTrip.id)
                                    },
                                    onShare = { shareTripSummary(freshFinishedTrip) },
                                    onDismiss = { dismissedFinishedTripId = freshFinishedTrip.id },
                                )
                            }

                            when {
                                arrivalShown -> {
                                    ArrivalCardLeaf(
                                        locationEngine = locationEngine,
                                        destinationLabel = routeHeader.destinationLabel,
                                        destinationPoint = routeHeader.destination,
                                        isTripActive = isTripActive,
                                        autoFinishEnabled = appState.tripStartMode != TripStartMode.MANUAL,
                                        isUz = isUz,
                                        onStopTrip = { locationEngine.stopTrip(NavigationFlow.TripEnd.MANUAL) },
                                        onDismiss = {
                                            arrivalDismissed = true
                                            locationEngine.clearRoute()
                                        },
                                    )
                                }

                                isRouteChoice -> {
                                    val selectedOpt = routeHeader.alternatives.getOrNull(routeHeader.selectedIndex)
                                        ?: routeHeader.activeRoute
                                    RoutePanel(
                                        destinationLabel = routeHeader.destinationLabel,
                                        alternatives = routeHeader.alternatives,
                                        selectedIndex = routeHeader.selectedIndex,
                                        cameraCounts = routeCameraCounts,
                                        isOffline = routeHeader.isOfflineRoute,
                                        isBuilding = isBuildingRoute,
                                        isUz = isUz,
                                        onSelectAlternative = { idx -> locationEngine.selectAlternative(idx) },
                                        onOpenRouteCameras = { activeSheet = MapSheet.RouteCameras },
                                        onCancel = { locationEngine.clearRoute() },
                                        onStartGuidance = { locationEngine.startGuidance() },
                                        trafficDelays = routeTrafficDelays,
                                        onOpenLongTrip = selectedOpt?.let { opt ->
                                            { activeSheet = MapSheet.LongTrip(opt) }
                                        },
                                    )
                                }

                                !isTripActive -> {
                                    val car = parkedCar
                                    val showMoreMenu = activePopover == MapPopover.TRIP_MENU
                                    if (appState.parkedCarHintEnabled &&
                                        car != null &&
                                        freshFinishedTrip == null &&
                                        !showMoreMenu &&
                                        isParkedCarEligible
                                    ) {
                                        ParkedCarChipLeaf(
                                            parkedCar = car,
                                            locationEngine = locationEngine,
                                            mapController = mapController,
                                            isUz = isUz,
                                            onFocusCar = { target ->
                                                mapController.setFollowing(false)
                                                mapController.moveTo(target.coordinate, zoom = MapScreenConst.FOCUS_CAMERA_ZOOM)
                                            },
                                            onForgetCar = {
                                                scope.launch { tripStore.setParkedCar(null) }
                                            },
                                        )
                                    }

                                    IdleDock(
                                        homePlace = appState.homePlace,
                                        workPlace = appState.workPlace,
                                        homeMinutes = commuteMinutes.first,
                                        workMinutes = commuteMinutes.second,
                                        userPosition = locationEngine.telemetry.value.coordinate,
                                        isAtHome = isAtHome,
                                        isAtWork = isAtWork,
                                        showManualStartButton = appState.tripStartMode == TripStartMode.MANUAL && freshFinishedTrip == null,
                                        isUz = isUz,
                                        onSearch = onOpenSearch,
                                        onRouteToPlace = { coord, label -> requestRoute(coord, label) },
                                        onOpenItogi = onOpenItogi,
                                        onStartTrip = { locationEngine.startTrip(manual = true) },
                                    )
                                }
                            }
                        }
                    }

                    // Stage 2: ОДНА нижняя панель активной поездки
                    if (isTripActive && !arrivalShown) {
                        TripLiveBarLeaf(
                            locationEngine = locationEngine,
                            showMuteNotice = showMuteNotice,
                            isUz = isUz,
                            onStopTrip = { locationEngine.stopTrip(NavigationFlow.TripEnd.MANUAL) },
                            onTapReport = {
                                activePopover = null
                                showMuteNotice = false
                                locationEngine.beginReport(source = ReportDraft.Source.PHONE)
                            },
                            onRestoreSound = {
                                showMuteNotice = false
                                if (effectiveMuted) {
                                    locationEngine.toggleTripSound()
                                    maybeShowZeroVolumeHint()
                                }
                            },
                            onDismissMuteNotice = { showMuteNotice = false },
                        )
                    }
                }
            }
        }

        // 4. Слой поповеров («Ещё» / «Звук и сигнал»)
        var lastPopover by remember { mutableStateOf(activePopover) }
        if (activePopover != null) lastPopover = activePopover
        AnimatedVisibility(
            visible = activePopover != null && !isPickingActive,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(120)),
            modifier = Modifier.fillMaxSize(),
        ) {
            val renderedPopover = activePopover ?: lastPopover
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(renderedPopover) {
                        detectDragGestures(
                            onDragStart = { activePopover = null },
                            onDrag = { _, _ -> },
                        )
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { activePopover = null },
                    ),
            ) {
                when (renderedPopover) {
                    MapPopover.QUICK_TOGGLES -> {
                        val topOffset = if (topPanelsBottomPx > 0) {
                            with(density) { topPanelsBottomPx.toDp() } + RadarSpace.gap
                        } else {
                            72.dp
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .padding(top = topOffset, start = RadarSpace.edge, end = RadarSpace.edge)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {},
                                ),
                        ) {
                            QuickTogglesBar(
                                appState = appState,
                                isTripActive = isTripActive,
                                isMuted = effectiveMuted,
                                isUz = isUz,
                                onToggleMute = ::toggleMuteWithNotice,
                                onSelectVoiceMode = { mode -> scope.launch { settings.setVoiceMode(mode) } },
                                onToggleBeep = { v -> scope.launch { settings.setBeepEnabled(v) } },
                                onToggleHaptics = { v -> scope.launch { settings.setHapticsEnabled(v) } },
                                onClose = { activePopover = null },
                            )
                        }
                    }

                    MapPopover.TRIP_MENU -> {
                        BoxWithConstraints(
                            modifier = Modifier
                                .fillMaxSize()
                                .navigationBarsPadding(),
                        ) {
                            val bottomOffset = with(density) { bottomPanelsHeightPx.toDp() } + RadarSpace.edge
                            val topEdgeDp = if (topPanelsBottomPx > 0) {
                                with(density) { topPanelsBottomPx.toDp() } + RadarSpace.inset
                            } else {
                                72.dp
                            }
                            val availableHeight = (maxHeight - topEdgeDp - bottomOffset).coerceAtLeast(180.dp)
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .padding(start = RadarSpace.edge, end = RadarSpace.edge, bottom = bottomOffset)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = {},
                                    ),
                            ) {
                                TripMenuPopoverHost(
                                    isTripActive = isTripActive,
                                    isGuiding = isGuiding,
                                    isManualStartMode = appState.tripStartMode == TripStartMode.MANUAL,
                                    hasFamilyRecipients = hasFamilyRecipients,
                                    isUz = isUz,
                                    maxHeight = availableHeight,
                                    isMuted = effectiveMuted,
                                    voiceMode = appState.voiceMode,
                                    isMoving = isMoving,
                                    onAction = { action ->
                                        activePopover = null
                                        when (action) {
                                            TripMenuAction.LAYERS -> activeSheet = MapSheet.Layers
                                            TripMenuAction.MY_PLACES -> onOpenMyPlaces()
                                            TripMenuAction.ADD_CAMERA -> {
                                                mapController.setFollowing(false)
                                                isAddingCustomCamera = true
                                            }
                                            TripMenuAction.GOING_HOME -> {
                                                if (onGoingHome != null) {
                                                    onGoingHome()
                                                } else {
                                                    val home = appState.homePlace
                                                    if (home != null) requestRoute(home.coordinate, home.name)
                                                    else locationEngine.startTrip(manual = true)
                                                }
                                            }
                                            TripMenuAction.START_TRIP -> locationEngine.startTrip(manual = true)
                                            TripMenuAction.ALONG_ROUTE -> activeSheet = MapSheet.AlongRoute
                                            TripMenuAction.SHARE -> shareCurrentRouteArrival()
                                            TripMenuAction.ROUTE_OVERVIEW -> fitRouteOverview()
                                            TripMenuAction.QUICK_TOGGLES -> activePopover = MapPopover.QUICK_TOGGLES
                                            TripMenuAction.PASSENGER -> locationEngine.setPassengerMode(true)
                                            TripMenuAction.SETTINGS -> onOpenSettings()
                                        }
                                    },
                                    onClose = { activePopover = null },
                                )
                            }
                        }
                    }

                    null -> Unit
                }
            }
        }

        // 5. Верхняя карточка предупреждения о камере в ROUTE_CHOICE
        AnimatedVisibility(
            visible = showsTopCardAlert,
            enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { -it / 2 },
            exit = fadeOut(tween(140)) + slideOutVertically(tween(160)) { -it / 2 },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.gap),
        ) {
            ApproachAlertOverlayLeaf(
                locationEngine = locationEngine,
                layout = ApproachAlertLayout.TOP_CARD,
                speedLimitsEnabled = appState.speedLimitsEnabled,
                overspeedToleranceKmh = appState.overspeedToleranceKmh,
                isTripActive = isTripActive,
                isMuted = effectiveMuted,
                isUz = isUz,
                onDismiss = { camId -> locationEngine.dismissApproachAlert(camId) },
                onToggleMute = ::toggleMuteWithNotice,
            )
        }

        // 6. Полноэкранный тёмный оверлей приближения к камере (IDLE / FREE_DRIVE)
        AnimatedVisibility(
            visible = showsFullScreenAlert,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(140)),
            modifier = Modifier.fillMaxSize(),
        ) {
            ApproachAlertOverlayLeaf(
                locationEngine = locationEngine,
                layout = ApproachAlertLayout.FULL_SCREEN,
                speedLimitsEnabled = appState.speedLimitsEnabled,
                overspeedToleranceKmh = appState.overspeedToleranceKmh,
                isTripActive = isTripActive,
                isMuted = effectiveMuted,
                isUz = isUz,
                onDismiss = { camId -> locationEngine.dismissApproachAlert(camId) },
                onToggleMute = ::toggleMuteWithNotice,
            )
        }

        // 7. Режим прицела выбора точки / добавления своей камеры
        if (isPickingActive) {
            AddPointCrosshairOverlay(
                mapController = mapController,
                isCustomCamera = isAddingCustomCamera,
                isUz = isUz,
                onConfirmPlace = { point -> onPickedPlace?.invoke(point) },
                onConfirmCamera = { point, camType, customName ->
                    isAddingCustomCamera = false
                    scope.launch {
                        cameraStore.addCustomCamera(
                            Camera(
                                id = -1,
                                region = "",
                                city = "",
                                location = customName.ifBlank {
                                    if (isUz) "Mening kameram" else "Моя камера"
                                },
                                lat = point.lat,
                                lon = point.lon,
                                type = camType.sourceString,
                            ),
                        )
                    }
                },
                onReportTripodAt = { point ->
                    isAddingCustomCamera = false
                    if (mobileCameraService != null) {
                        scope.launch(Dispatchers.IO) {
                            val resp = mobileCameraService.submitReport(
                                lat = point.lat,
                                lon = point.lon,
                                type = "tripod",
                                courseDeg = locationEngine.telemetry.value.course.takeIf { it >= 0.0 },
                            )
                            if (resp != null && resp.id > 0) {
                                withContext(Dispatchers.Main) {
                                    ownReportIds = ownReportIds + toMobileCameraId(resp.id)
                                }
                            }
                        }
                    } else {
                        locationEngine.reportMobileCamera("tripod")
                    }
                },
                onCancel = {
                    if (isAddingCustomCamera) isAddingCustomCamera = false
                    else onCancelPickPlace?.invoke()
                },
            )
        }
    }

    // ==================== Модальные нижние листы (Stage 3) ====================

    when (val sheet = activeSheet) {
        is MapSheet.CameraDetail -> {
            val serverId = sheet.camera.id - AppConfig.MOBILE_CAMERA_ID_OFFSET.toInt()
            val cancellableId = mobileCameraService?.cancellableReportId()
            val canCancelOwn = serverId > 0 && cancellableId == serverId
            val camLimit = remember(sheet.camera.id, limitIndex) {
                limitIndex?.limitNear(sheet.camera.coordinate)
            }
            CameraDetailSheet(
                camera = sheet.camera,
                userPosition = locationEngine.telemetry.value.coordinate,
                isUz = isUz,
                liveLookRevision = liveLookRevision,
                speedLimit = camLimit,
                canCancelOwn = canCancelOwn,
                onRouteHere = { cam ->
                    requestRoute(
                        cam.coordinate,
                        cam.displayTitle.ifBlank { RadarFormatting.cameraTypeTitle(cam.kind, langCode) },
                    )
                },
                onVoteMobile = { cam, value ->
                    if (locationEngine.pendingTripodVote.value?.cameraId == cam.id) {
                        locationEngine.dismissTripodVote()
                    }
                    val sid = cam.id - AppConfig.MOBILE_CAMERA_ID_OFFSET.toInt()
                    val course = locationEngine.telemetry.value.course.takeIf { it >= 0.0 }
                    if (mobileCameraService != null && sid > 0) {
                        scope.launch(Dispatchers.IO) {
                            mobileCameraService.vote(sid, value, kind = "manual", courseDeg = course)
                        }
                    }
                },
                onReportIssue = { cam, reason ->
                    if (shareService != null) {
                        scope.launch(Dispatchers.IO) {
                            shareService.reportCameraIssue(
                                cameraId = cam.id,
                                reason = reason,
                                lat = cam.lat,
                                lon = cam.lon,
                                dbVersion = cameraStore.dbVersion.value,
                            )
                        }
                    }
                },
                onCancelOwnReport = { cam ->
                    val sid = cam.id - AppConfig.MOBILE_CAMERA_ID_OFFSET.toInt()
                    if (mobileCameraService != null && sid > 0) {
                        scope.launch(Dispatchers.IO) {
                            val ok = mobileCameraService.cancelReport(sid)
                            if (ok) {
                                withContext(Dispatchers.Main) {
                                    ownReportIds = ownReportIds - cam.id
                                }
                            }
                        }
                    }
                },
                onHideCamera = { cam -> scope.launch { cameraStore.hideCamera(cam.id) } },
                onDeleteCustomCamera = { cam -> scope.launch { cameraStore.deleteCustomCamera(cam.id) } },
                onDismiss = { activeSheet = null },
            )
        }

        is MapSheet.TripodPlace -> {
            TripodPlaceSheet(
                hotspot = sheet.hotspot,
                isUz = isUz,
                onDismiss = { activeSheet = null },
            )
        }

        MapSheet.AlongRoute -> {
            val activePts = routeHeader.activeRoute?.points.orEmpty()
            val curAlong = locationEngine.routeState.value.routeAlongMeters
            AlongRouteSheet(
                routeCoordinates = activePts,
                currentAlongMeters = curAlong,
                vehicleEnergy = appState.vehicleEnergy,
                searchIndex = searchIndex,
                cngStations = cngStations,
                isUz = isUz,
                onAddStop = { stopPt, stopName ->
                    val dest = routeHeader.destination
                    val destLabel = routeHeader.destinationLabel
                    if (isGuiding && dest != null) {
                        requestRoute(dest, destLabel, stop = stopPt)
                    } else {
                        requestRoute(stopPt, stopName)
                    }
                },
                onDismiss = { activeSheet = null },
            )
        }

        is MapSheet.LongTrip -> {
            val routeRegions = remember(sheet.route.id, offlineCatalog) {
                val cat = offlineCatalog ?: return@remember emptyList()
                RouteCorridor.regions(sheet.route.points, cat)
            }
            LongTripSheet(
                route = sheet.route,
                routeCameras = selectedRouteCameras,
                vehicleEnergy = appState.vehicleEnergy,
                searchIndex = searchIndex,
                cngStations = cngStations,
                regions = routeRegions,
                downloadedRegionIds = downloadedRegionIds,
                isUz = isUz,
                liveLookRevision = liveLookRevision,
                onAddStop = { stopPt, stopName ->
                    val dest = routeHeader.destination
                    val destLabel = routeHeader.destinationLabel
                    if (dest != null) {
                        requestRoute(dest, destLabel, stop = stopPt)
                    } else {
                        requestRoute(stopPt, stopName)
                    }
                },
                onSelectCamera = { cam ->
                    mapController.setFollowing(false)
                    mapController.moveTo(cam.coordinate, zoom = MapScreenConst.FOCUS_CAMERA_ZOOM)
                    activeSheet = MapSheet.CameraDetail(cam)
                },
                onDismiss = { activeSheet = null },
            )
        }

        MapSheet.NearbyCameras -> {
            val userCoord = locationEngine.telemetry.value.coordinate
            val origin = userCoord ?: mapController.cameraPosition.value.center
            NearbyCamerasSheet(
                cameras = filteredCameras,
                origin = origin,
                hasLocationPermission = hasLocationPermission,
                hasUserCoordinate = userCoord != null,
                isUz = isUz,
                liveLookRevision = liveLookRevision,
                onSelectCamera = { cam ->
                    mapController.setFollowing(false)
                    mapController.moveTo(cam.coordinate, zoom = MapScreenConst.FOCUS_CAMERA_ZOOM)
                    activeSheet = MapSheet.CameraDetail(cam)
                },
                onOpenAppSettings = ::openAppLocationSettings,
                onDismiss = { activeSheet = null },
            )
        }

        MapSheet.RouteCameras -> {
            RouteCamerasSheet(
                entries = selectedRouteCameras,
                currentAlongMeters = locationEngine.routeState.value.routeAlongMeters,
                isUz = isUz,
                liveLookRevision = liveLookRevision,
                onSelectCamera = { cam ->
                    mapController.setFollowing(false)
                    mapController.moveTo(cam.coordinate, zoom = MapScreenConst.FOCUS_CAMERA_ZOOM)
                    activeSheet = MapSheet.CameraDetail(cam)
                },
                onOpenNearby = { activeSheet = MapSheet.NearbyCameras },
                onDismiss = { activeSheet = null },
            )
        }

        MapSheet.Layers -> {
            MapLayersSheet(
                appState = appState,
                isUz = isUz,
                onToggleTilt3d = { enabled ->
                    scope.launch {
                        settings.update { it[MapScreenConst.TILT_3D_PREF_KEY] = enabled }
                    }
                    if (!isTripActive) {
                        val center = mapController.cameraPosition.value.center
                        mapController.moveTo(
                            point = center,
                            pitchDeg = if (enabled && deviceHealth.pitchAllowed) MapScreenConst.STANDING_TILT_DEGREES else 0.0,
                        )
                    }
                },
                onToggleTraffic = { v -> scope.launch { settings.setTrafficLayerEnabled(v) } },
                onTogglePlaces = { v -> scope.launch { settings.setPlacesLayerEnabled(v) } },
                onToggleBuildings3d = { v -> scope.launch { settings.setBuildingsLayerEnabled(v) } },
                onToggleDrive3d = { v -> scope.launch { settings.setDrive3DEnabled(v) } },
                onToggleZoomButtons = { v -> scope.launch { settings.setShowZoomButtons(v) } },
                onOpenTrafficLegend = { activeSheet = MapSheet.TrafficLegend },
                onDismiss = { activeSheet = null },
            )
        }

        MapSheet.TrafficLegend -> {
            TrafficLegendSheet(
                score = cityTrafficScore,
                isUz = isUz,
                onDismiss = { activeSheet = null },
            )
        }

        null -> Unit
    }
}

// ==================== Чистые помощники экрана карты ====================

internal fun isMapSoundEffectivelyMuted(
    soundEnabled: Boolean,
    isMutedThisTrip: Boolean,
    muteUntilTripEnd: Boolean,
): Boolean = !soundEnabled || isMutedThisTrip || muteUntilTripEnd

/**
 * Показываем баннер «Машина припаркована» только в пределах пешей/городской дистанции (<= 5 км,
 * если текущая координата известна) и не старше 72 часов — исключает «Машина припаркована · 719 км».
 */
internal fun isParkedCarVisible(
    parkedCar: ParkedCar,
    userCoord: GeoPoint?,
    nowEpochSec: Double = System.currentTimeMillis() / 1000.0,
): Boolean {
    if (parkedCar.parkedAtEpochSec <= 0.0) return false
    val ageSec = nowEpochSec - parkedCar.parkedAtEpochSec
    if (ageSec > MapScreenConst.PARKED_CAR_MAX_AGE_SECONDS) return false
    if (userCoord != null &&
        GeoMath.fastDistance(userCoord, parkedCar.coordinate) > MapScreenConst.PARKED_CAR_MAX_DISTANCE_METERS
    ) {
        return false
    }
    return true
}

private fun isDeviceOutputVolumeMuted(
    context: Context,
    alertPlayer: AlertPlayer?,
    route: AudioOutputRoute,
): Boolean {
    if (alertPlayer != null) return alertPlayer.isOutputVolumeMuted()
    return runCatching {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        val stream = when (route) {
            AudioOutputRoute.BLUETOOTH_HFP -> AudioManager.STREAM_VOICE_CALL
            AudioOutputRoute.AUTO, AudioOutputRoute.PHONE_SPEAKER -> AudioManager.STREAM_MUSIC
        }
        am.getStreamVolume(stream) <= 0
    }.getOrDefault(false)
}

private fun toMobileCameraId(serverId: Int): Int =
    if (serverId >= AppConfig.MOBILE_CAMERA_ID_OFFSET) serverId
    else (AppConfig.MOBILE_CAMERA_ID_OFFSET + serverId).toInt()

/** Знакомые (тихие) камеры: >= 6 спокойных проездов за 30 дней без нарушений (1:1 с `CameraFamiliarity.swift`). */
private fun computeFamiliarCameraIds(
    history: List<TripRecord>,
    smartSilenceEnabled: Boolean,
    nowEpochSec: Double = System.currentTimeMillis() / 1000.0,
): Set<Int> {
    if (!smartSilenceEnabled || history.isEmpty()) return emptySet()
    val since = nowEpochSec - MapScreenConst.FAMILIAR_WINDOW_DAYS * 86_400.0
    val calm = HashMap<Int, Int>()
    val violated = HashSet<Int>()
    for (record in history) {
        if (record.endedAtEpochSec < since) continue
        for (pass in record.passed) {
            if (pass.dateEpochSec < since) continue
            val over = pass.overLimitKmh
            if (over != null && over > FineSchedule.TOLERANCE_KMH) {
                violated.add(pass.cameraId)
            } else {
                calm[pass.cameraId] = (calm[pass.cameraId] ?: 0) + 1
            }
        }
    }
    val out = HashSet<Int>()
    for ((camId, count) in calm) {
        if (count >= MapScreenConst.FAMILIAR_MIN_PASSES && camId !in violated) {
            out.add(camId)
        }
    }
    return out
}

private fun resolveIsUz(language: AppLanguage): Boolean = when (language) {
    AppLanguage.UZ -> true
    AppLanguage.RU -> false
    AppLanguage.SYSTEM -> Locale.getDefault().language.startsWith("uz", ignoreCase = true)
}

private fun DataCursorStyle.screenHalfHeightDp(): Double =
    (if (this == DataCursorStyle.ARROW) 26.0 else 30.0) * 1.15

private fun resolveTripDestinationGuess(
    home: uz.radarmap.data.SavedPlace?,
    work: uz.radarmap.data.SavedPlace?,
    homeMinutes: Int?,
    workMinutes: Int?,
    origin: GeoPoint?,
    current: GeoPoint?,
    hourOfDay: Int,
    isUz: Boolean,
): TripDestinationGuessUi? {
    val homeBase = if (isUz) "Uy" else "Дом"
    val workBase = if (isUz) "Ish" else "Работа"
    val chosenIsHome: Boolean = when {
        home != null && work != null -> {
            val atHomeOrigin = origin != null &&
                GeoMath.fastDistance(origin, home.coordinate) <= AppConfig.COMMUTE_PLACE_RADIUS_METERS
            val atWorkOrigin = origin != null &&
                GeoMath.fastDistance(origin, work.coordinate) <= AppConfig.COMMUTE_PLACE_RADIUS_METERS
            when {
                atHomeOrigin -> false
                atWorkOrigin -> true
                else -> hourOfDay !in 5..12
            }
        }
        home != null -> true
        work != null -> false
        else -> return null
    }
    val place = if (chosenIsHome) home else work
    if (place == null) return null
    if (DestinationGuess.isReached(here = current, target = place.coordinate)) return null
    val fallbackTitle = if (chosenIsHome) homeBase else workBase
    return TripDestinationGuessUi(
        isHome = chosenIsHome,
        coordinate = place.coordinate,
        title = place.name.ifBlank { fallbackTitle },
        minutes = if (chosenIsHome) homeMinutes else workMinutes,
    )
}

private fun DataCursorStyle.toMapCursorStyle(): MapCursorStyle = when (this) {
    DataCursorStyle.ARROW -> MapCursorStyle.ARROW
    DataCursorStyle.PREMIUM -> MapCursorStyle.PREMIUM
    DataCursorStyle.SUV -> MapCursorStyle.SUV
    DataCursorStyle.CROSSOVER -> MapCursorStyle.CROSSOVER
    DataCursorStyle.TAXI -> MapCursorStyle.TAXI
    DataCursorStyle.SPORT -> MapCursorStyle.SPORT
    DataCursorStyle.PICKUP -> MapCursorStyle.PICKUP
    DataCursorStyle.MOTO -> MapCursorStyle.MOTO
}

private fun filterCamerasForMap(cameras: List<Camera>, filter: CameraFilter): List<Camera> = when (filter) {
    CameraFilter.ALL -> cameras
    CameraFilter.CAMERAS -> cameras.filter {
        it.kind is CameraType.StationaryCamera || it.kind is CameraType.IntelligentRadar
    }
    CameraFilter.RADARS -> cameras.filter {
        it.kind is CameraType.StationaryRadar ||
            it.kind is CameraType.IntelligentRadar ||
            it.kind is CameraType.MobileRadar ||
            it.kind is CameraType.Tripod
    }
}

private fun prepareRouteGeometry(route: RouteOption): PreparedRouteGeometry? {
    val pts = route.points
    if (pts.size < 2) return null

    var minLat = Double.POSITIVE_INFINITY
    var maxLat = Double.NEGATIVE_INFINITY
    var minLon = Double.POSITIVE_INFINITY
    var maxLon = Double.NEGATIVE_INFINITY
    for (p in pts) {
        if (p.lat < minLat) minLat = p.lat
        if (p.lat > maxLat) maxLat = p.lat
        if (p.lon < minLon) minLon = p.lon
        if (p.lon > maxLon) maxLon = p.lon
    }
    return PreparedRouteGeometry(
        option = route,
        line = RouteCut.Line(pts),
        minLat = minLat,
        maxLat = maxLat,
        minLon = minLon,
        maxLon = maxLon,
    )
}

private fun findCamerasAlongRoute(
    geom: PreparedRouteGeometry,
    cameras: List<Camera>,
): List<RouteCameraEntry> {
    if (cameras.isEmpty()) return emptyList()

    val pad = MapScreenConst.ROUTE_BBOX_PAD_DEGREES
    val line = geom.line
    val out = ArrayList<RouteCameraEntry>()

    for (cam in cameras) {
        if (cam.lat < geom.minLat - pad ||
            cam.lat > geom.maxLat + pad ||
            cam.lon < geom.minLon - pad ||
            cam.lon > geom.maxLon + pad
        ) {
            continue
        }
        val proj = RouteProjection.project(
            point = cam.coordinate,
            coords = line.coordinates,
            mercator = line.points,
            cumulative = line.cumulative,
            allowFullScan = true,
        )
        if (proj.deviationMeters <= AppConfig.CORRIDOR_CITY_METERS) {
            out.add(RouteCameraEntry(camera = cam, alongMeters = proj.along))
        }
    }
    out.sortBy { it.alongMeters }
    return out
}

private fun findTrafficEdgesAlongRoute(
    geom: PreparedRouteGeometry,
    liveEdges: List<TrafficEdge>,
): List<TrafficEdge> {
    if (liveEdges.isEmpty()) return emptyList()

    val pad = MapScreenConst.ROUTE_BBOX_PAD_DEGREES
    val line = geom.line
    val out = ArrayList<TrafficEdge>()

    for (edge in liveEdges) {
        if (edge.level < 2) continue
        val midLat = (edge.lat1 + edge.lat2) * 0.5
        val midLon = (edge.lon1 + edge.lon2) * 0.5
        if (midLat < geom.minLat - pad ||
            midLat > geom.maxLat + pad ||
            midLon < geom.minLon - pad ||
            midLon > geom.maxLon + pad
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
        if (proj.deviationMeters <= AppConfig.CORRIDOR_CITY_METERS) {
            out.add(edge)
        }
    }
    return out
}

private fun estimateTrafficDelaySeconds(edges: List<TrafficEdge>): Double? {
    if (edges.isEmpty()) return null
    var delay = 0.0
    var matched = 0
    for (e in edges) {
        if (e.modelKmh <= 1.0 || e.speedKmh <= 0.0) continue
        val len = GeoMath.fastDistance(e.lat1, e.lon1, e.lat2, e.lon2)
        if (len <= 1.0) continue
        val liveSec = len / (max(3.0, e.speedKmh) / 3.6)
        val modelSec = len / (max(5.0, e.modelKmh) / 3.6)
        delay += max(0.0, liveSec - modelSec)
        matched++
    }
    return if (matched > 0) delay else null
}

private val WEATHER_HAZARD_KINDS = setOf("ice", "snow", "frost", "fog", "wind", "rain", "thunder", "heat", "dust")
private val WEATHER_TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm", Locale.US)

private fun resolveActiveWeatherHazard(
    weatherToday: WeatherTodayFeed?,
    roadWeather: RoadWeatherFeed?,
    near: GeoPoint,
    nowSec: Long,
    isUz: Boolean,
): ActiveWeatherHazard? {
    val lookaheadEnd = nowSec + MapScreenConst.WEATHER_LOOKAHEAD_SECONDS

    val todayPoint = weatherToday?.points
        ?.minByOrNull { GeoMath.fastDistance(near.lat, near.lon, it.lat, it.lon) }
        ?.takeIf { GeoMath.fastDistance(near.lat, near.lon, it.lat, it.lon) <= MapScreenConst.WEATHER_MAX_RANGE_METERS }
    val todayHazard = todayPoint?.hazards?.firstOrNull { h ->
        (h.from == 0L || (h.from <= lookaheadEnd && h.to >= nowSec)) &&
            h.k in WEATHER_HAZARD_KINDS
    }
    if (todayHazard != null) {
        val detail = formatHazardDetail(
            fromSec = todayHazard.from,
            toSec = todayHazard.to,
            gustMs = todayHazard.gust,
            visMeters = todayHazard.vis,
            placeName = null,
            isUz = isUz,
        )
        return buildWeatherHazard(todayHazard.k, detail, isUz)
    }

    val roadPoint = roadWeather?.points?.firstOrNull { p ->
        val range = max(p.r, MapScreenConst.WEATHER_MAX_RANGE_METERS)
        GeoMath.fastDistance(near.lat, near.lon, p.lat, p.lon) <= range &&
            p.hazards.any { h -> (h.from == 0L || (h.from <= lookaheadEnd && h.to >= nowSec)) && h.k in WEATHER_HAZARD_KINDS }
    }
    if (roadPoint != null) {
        val hazard = roadPoint.hazards.first { h ->
            (h.from == 0L || (h.from <= lookaheadEnd && h.to >= nowSec)) && h.k in WEATHER_HAZARD_KINDS
        }
        val place = roadPoint.name[if (isUz) "uz" else "ru"] ?: roadPoint.name.values.firstOrNull()
        val detail = formatHazardDetail(
            fromSec = hazard.from,
            toSec = hazard.to,
            gustMs = null,
            visMeters = null,
            placeName = place,
            isUz = isUz,
        )
        return buildWeatherHazard(hazard.k, detail, isUz)
    }
    return null
}

private fun buildWeatherHazard(kind: String, detail: String?, isUz: Boolean): ActiveWeatherHazard {
    val title = if (isUz) {
        when (kind) {
            "ice" -> "Yoʻllarda yaxmalak"
            "snow" -> "Yoʻllarda qor"
            "frost" -> "Sovuq tushadi"
            "fog" -> "Yoʻllarda tuman"
            "wind" -> "Kuchli shamol"
            "rain" -> "Kuchli yomgʻir"
            "thunder" -> "Momaqaldiroq"
            "heat" -> "Kuchli issiq"
            "dust" -> "Chang boʻroni"
            else -> "Ob-havo ogohlantirishi"
        }
    } else {
        when (kind) {
            "ice" -> "Гололёд на дорогах"
            "snow" -> "Снегопад на дорогах"
            "frost" -> "Заморозки на дорогах"
            "fog" -> "Туман на дорогах"
            "wind" -> "Сильный ветер"
            "rain" -> "Сильный дождь"
            "thunder" -> "Гроза"
            "heat" -> "Сильная жара"
            "dust" -> "Пыльная буря"
            else -> "Опасная погода на дорогах"
        }
    }
    val icon = when (kind) {
        "ice" -> "ice"
        "snow" -> "snow"
        "frost" -> "frost"
        "fog" -> "fog"
        "wind" -> "wind"
        "rain" -> "rain"
        "thunder" -> "thunder"
        "heat" -> "heat"
        "dust" -> "dust"
        else -> "warningTriangle"
    }
    val isCold = kind == "ice" || kind == "snow" || kind == "frost"
    return ActiveWeatherHazard(
        kind = kind,
        title = title,
        detail = detail?.takeIf { it.isNotBlank() },
        icon = icon,
        isCold = isCold,
    )
}

private fun formatHazardDetail(
    fromSec: Long,
    toSec: Long,
    gustMs: Double?,
    visMeters: Double?,
    placeName: String?,
    isUz: Boolean,
): String? {
    val parts = buildList {
        if (!placeName.isNullOrBlank()) add(placeName)
        if (gustMs != null && gustMs >= 8.0) {
            val v = gustMs.roundToInt()
            add(if (isUz) "shamol $v m/s gacha" else "порывы до $v м/с")
        }
        if (visMeters != null && visMeters in 1.0..1_000.0) {
            val v = visMeters.roundToInt()
            add(if (isUz) "koʻrinish $v m" else "видимость $v м")
        }
        if (fromSec > 0L && toSec > fromSec) {
            val zone = ZoneId.systemDefault()
            val a = Instant.ofEpochSecond(fromSec).atZone(zone).format(WEATHER_TIME_FORMATTER)
            val b = Instant.ofEpochSecond(toSec).atZone(zone).format(WEATHER_TIME_FORMATTER)
            add("$a–$b")
        }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}
