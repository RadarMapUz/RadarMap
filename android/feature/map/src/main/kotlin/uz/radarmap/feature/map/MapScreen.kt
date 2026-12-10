package uz.radarmap.feature.map

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.CameraFilter
import uz.radarmap.data.CameraStore
import uz.radarmap.data.CursorStyle as DataCursorStyle
import uz.radarmap.data.MapAppearance
import uz.radarmap.data.TripStartMode
import uz.radarmap.data.TripStore
import uz.radarmap.data.VehicleEnergy
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.StatusBanner
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.ArrivalClock
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CameraType
import uz.radarmap.domain.CameraZonePolicy
import uz.radarmap.domain.CommuteStats
import uz.radarmap.domain.DestinationGuess
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.MapTopQueue
import uz.radarmap.domain.NavigationFlow
import uz.radarmap.domain.RoadWeatherFeed
import uz.radarmap.domain.RouteCut
import uz.radarmap.domain.RouteHeading
import uz.radarmap.domain.RouteProjection
import uz.radarmap.domain.Sun
import uz.radarmap.domain.TrafficEdge
import uz.radarmap.domain.TripRecord
import uz.radarmap.domain.TripScreenLayout
import uz.radarmap.domain.WeatherTodayFeed
import uz.radarmap.location.LocationEngine
import uz.radarmap.map.AlternativeRoute
import uz.radarmap.map.CursorStyle as MapCursorStyle
import uz.radarmap.map.MapFpsMode
import uz.radarmap.map.MapStyleConfig
import uz.radarmap.map.MapTapResult
import uz.radarmap.map.RadarMapController
import uz.radarmap.map.RadarMapView
import uz.radarmap.network.CngService
import uz.radarmap.network.HotspotService
import uz.radarmap.network.MobileCameraService
import uz.radarmap.network.NetworkMonitor
import uz.radarmap.network.RouteOption
import uz.radarmap.network.TileReleaseStore
import uz.radarmap.network.TrafficService
import uz.radarmap.network.WeatherService
import java.time.LocalTime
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
    const val FOCUS_POINT_ZOOM = 17.0
    const val RECENTER_IDLE_ZOOM = 16.0
    const val RECENTER_DRIVE_ZOOM = 17.0
    const val INITIAL_MAP_ZOOM = 13.5
    const val STANDING_TILT_DEGREES = 45.0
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
    data object NearbyCameras : MapSheet
    data object RouteCameras : MapSheet
    data object Layers : MapSheet
    data object TrafficLegend : MapSheet
}

/**
 * Главный экран карты RadarMap («Строгий навигатор» 31D, 1:1 с iOS `MapScreen.swift`).
 *
 * Пер-тиковые потоки (`telemetry`, `alertState`, `routeState`, `tripState`, `cameraPosition.bearing`)
 * строго изолированы в листовых Composable (`IdleCameraChipLeaf`, `TripCameraChipLeaf`, `SpeedHudLeaf`,
 * `ManeuverBannerLeaf`, `StreetNamePillLeaf`, `TripLiveBarLeaf`, `ApproachAlertOverlayLeaf`,
 * `ParkedCarChipLeaf`, `MapCompassLeaf`, `ArrivalCardLeaf`), поэтому `RadarMapView` НИКОГДА
 * не перерисовывается на 1 Гц GPS-тиках.
 */
@Composable
fun MapScreen(
    locationEngine: LocationEngine,
    cameraStore: CameraStore,
    settings: AppSettings,
    tripStore: TripStore,
    tileReleaseStore: TileReleaseStore,
    trafficService: TrafficService,
    cngService: CngService,
    hotspotService: HotspotService,
    weatherService: WeatherService,
    networkMonitor: NetworkMonitor,
    mapController: RadarMapController,
    onOpenSearch: () -> Unit,
    onOpenItogi: () -> Unit,
    onOpenFines: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTripDetail: (Double) -> Unit,
    isPickingPlace: Boolean = false,
    onPickedPlace: ((GeoPoint) -> Unit)? = null,
    onCancelPickPlace: (() -> Unit)? = null,
    mobileCameraService: MobileCameraService? = null,
    onOpenMyPlaces: () -> Unit = onOpenSearch,
    familySharingActive: Boolean = false,
    onPauseFamily: (() -> Unit)? = null,
) {
    val colors = LocalRadarColors.current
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

    // --- Грубые структурные проекции потоков LocationEngine (без 1 Гц и 1% батареи перерисовок) ---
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
    val isTripActiveFlow = remember(locationEngine) {
        locationEngine.tripState.map { it.isActive }.distinctUntilChanged()
    }
    val isPassengerFlow = remember(locationEngine) {
        locationEngine.tripState.map { it.isPassengerMode }.distinctUntilChanged()
    }
    val isMutedTripFlow = remember(locationEngine) {
        locationEngine.tripState.map { it.isMutedThisTrip }.distinctUntilChanged()
    }
    val canUndoReportFlow = remember(locationEngine) {
        locationEngine.tripState.map { it.canUndoLastReport }.distinctUntilChanged()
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
    val hasGpsFixFlow = remember(locationEngine) {
        locationEngine.telemetry.map { it.coordinate != null }.distinctUntilChanged()
    }

    val deviceHealth by deviceHealthUiFlow.collectAsStateWithLifecycle(
        initialValue = locationEngine.deviceHealth.value.let {
            DeviceHealthUiSnap(it.pitchAllowed, it.isOverheated, it.isSavingBattery)
        },
    )
    val deviceMaxFps by deviceMaxFpsFlow.collectAsStateWithLifecycle(
        initialValue = locationEngine.deviceHealth.value.maxFps,
    )
    val isTripActive by isTripActiveFlow.collectAsStateWithLifecycle(initialValue = locationEngine.tripState.value.isActive)
    val isPassengerMode by isPassengerFlow.collectAsStateWithLifecycle(initialValue = locationEngine.tripState.value.isPassengerMode)
    val isMutedThisTrip by isMutedTripFlow.collectAsStateWithLifecycle(initialValue = locationEngine.tripState.value.isMutedThisTrip)
    val canUndoLastReport by canUndoReportFlow.collectAsStateWithLifecycle(initialValue = locationEngine.tripState.value.canUndoLastReport)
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
    val hasGpsFix by hasGpsFixFlow.collectAsStateWithLifecycle(initialValue = locationEngine.telemetry.value.coordinate != null)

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
    var isReportPickerOpen by remember { mutableStateOf(false) }
    var showMuteNotice by remember { mutableStateOf(false) }
    var isAddingCustomCamera by remember { mutableStateOf(false) }
    var dismissedBanners by remember { mutableStateOf(emptySet<MapTopQueue.Item>()) }
    var dismissedRouteError by remember { mutableStateOf<String?>(null) }
    var arrivalDismissed by remember { mutableStateOf(false) }
    var dismissedFinishedTripId by remember {
        mutableStateOf(locationEngine.tripState.value.lastFinishedTrip?.id)
    }
    var lastRequestedRoute by remember { mutableStateOf<Pair<GeoPoint, String?>?>(null) }
    var permissionCheckTick by remember { mutableIntStateOf(0) }

    // 3-состояния ориентации карты (FREE / FOLLOWING / HEADING), ручной выбор действует только в пределах одной поездки
    var orientation by remember { mutableStateOf(if (isTripActive) MapOrientation.HEADING else MapOrientation.FOLLOWING) }
    var orientationChosenByHand by remember { mutableStateOf(false) }
    var orientationChosenInTrip by remember { mutableStateOf(false) }
    val orientationLatest by rememberUpdatedState(orientation)
    val orientationChosenByHandLatest by rememberUpdatedState(orientationChosenByHand)
    val orientationChosenInTripLatest by rememberUpdatedState(orientationChosenInTrip)
    val isTripActiveLatest by rememberUpdatedState(isTripActive)
    val isFrameParkedLatest by rememberUpdatedState(isFrameParked)

    // Семейная трансляция в поездке (пауза — в меню «…»)
    var familyPausedLocally by remember { mutableStateOf(false) }
    LaunchedEffect(familySharingActive) { familyPausedLocally = false }
    val isFamilyWatching = familySharingActive && !familyPausedLocally && isTripActive

    // Строка «Куда едем?» в свободной поездке + гистерезис третьего ряда «…» (БЕЗ 1 Гц перерисовок MapScreen!)
    var whereToShown by remember { mutableStateOf(false) }
    var tripMenuParked by remember { mutableStateOf(true) }
    var tripRowExtraPx by remember { mutableIntStateOf(0) }
    var tripRowHeightPx by remember { mutableIntStateOf(0) }

    // Измеренные кромки верхних и нижних панелей для кадра поездки, колонки и поповеров
    var screenHeightPx by remember { mutableIntStateOf(0) }
    var topPanelsBottomPx by remember { mutableIntStateOf(0) }
    var bottomPanelsHeightPx by remember { mutableIntStateOf(0) }
    var bottomStackTopPx by remember { mutableIntStateOf(0) }
    var bottomAlertTopPx by remember { mutableIntStateOf(0) }

    val isPickingPlaceLatest by rememberUpdatedState(isPickingPlace)
    val isAddingCustomCameraLatest by rememberUpdatedState(isAddingCustomCamera)
    val isPickingActive = isPickingPlace || isAddingCustomCamera

    // Системная кнопка «Назад» закрывает открытые поповеры и встроенные панели по приоритету
    val hasDismissibleOverlay = activePopover != null ||
        isReportPickerOpen ||
        reportPickerPoint != null ||
        isAddingCustomCamera ||
        pressedPoint != null
    BackHandler(enabled = hasDismissibleOverlay) {
        when {
            activePopover != null -> activePopover = null
            isReportPickerOpen -> isReportPickerOpen = false
            reportPickerPoint != null -> reportPickerPoint = null
            isAddingCustomCamera -> isAddingCustomCamera = false
            pressedPoint != null -> pressedPoint = null
        }
    }

    // Синхронизация пользовательского сдвига карты -> MapOrientation.FREE
    LaunchedEffect(isFollowing) {
        if (!isFollowing && orientation != MapOrientation.FREE) {
            orientation = MapOrientation.FREE
            orientationChosenByHand = false
            orientationChosenInTrip = false
        }
    }

    // Гистерезис «стоим» для строки «Куда едем?» (whereToRow) и третьего ряда «…» (tripMenuParked)
    LaunchedEffect(locationEngine) {
        locationEngine.telemetry
            .map { it.speedKmh }
            .collect { speed ->
                val active = isTripActiveLatest
                val nextParked = if (!active) {
                    true
                } else if (tripMenuParked) {
                    speed < AppConfig.VOICE_MIN_SPEED_KMH
                } else {
                    speed < AppConfig.TRIP_MENU_PARKED_ENTER_KMH
                }
                if (nextParked != tripMenuParked) tripMenuParked = nextParked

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
            tripMenuParked = true
            tripRowExtraPx = 0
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

    // Реакции на смену состояния поездки: сброс режиссёра камеры и пер-поездочная ориентация (1:1 с MapState)
    LaunchedEffect(isTripActive) {
        mapController.resetCameraDirector()
        activePopover = null
        if (isTripActive) {
            // Выбор со стоянки прошлую/следующую поездку не держит — сбрасываем ДО решения
            orientationChosenByHand = false
            orientationChosenInTrip = false
            orientation = MapOrientation.HEADING
            mapController.setFollowing(true)
        } else {
            isReportPickerOpen = false
            showMuteNotice = false
            familyPausedLocally = false
            whereToShown = false
            tripMenuParked = true
            tripRowExtraPx = 0
            mapController.setSpeedRingOver(null)
            val tripHandChoice = orientationChosenByHand && orientationChosenInTrip
            if (!(tripHandChoice && orientation != MapOrientation.FREE)) {
                orientation = MapOrientation.FOLLOWING
            }
            // Выбор этой поездки сбрасываем ПОСЛЕ её завершения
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

    LaunchedEffect(Unit) {
        applyAutoHeadingOnAppear()
    }

    // Реакция на приближение камеры: закрываем поповеры и листы (как iOS CameraAlertWatch)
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
    }

    LaunchedEffect(hasArrived) {
        if (hasArrived) arrivalDismissed = false
    }

    LaunchedEffect(routeError) {
        if (routeError == null) dismissedRouteError = null
    }

    // Проверка разрешений геолокации и авто-курс поездки на каждый ON_RESUME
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

    // Удержание экрана включённым во время активной поездки
    val keepScreenOnActive = appState.keepScreenOn && isTripActive
    DisposableEffect(view, keepScreenOnActive) {
        val prev = view.keepScreenOn
        view.keepScreenOn = keepScreenOnActive
        onDispose { view.keepScreenOn = prev }
    }

    // --- День / Ночь через Sun.isDaytime для MapAppearance.AUTO ---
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

    // --- Городской балл пробок и оценка Дом/Работа по истории ---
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

    // --- Фильтрация камер и расчёт камер/пробок вдоль маршрута (Dispatchers.Default) ---
    // RouteCut.Line(pts) строится ОДИН раз на каждый вариант маршрута и переиспользуется и для камер, и для пробок.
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
        // Только живые свежие пробки (level >= 2), НИКОГДА не usual-профиль на линии маршрута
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

    // --- Вычисляемые флаги видимости и геометрия кадра поездки (TripScreenLayout) ---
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
    val alertPanelShown = showsBottomCardAlert || showsTopCardAlert
    val idleDockVisible = isIdle && !isPickingActive && pressedPoint == null && reportPickerPoint == null && !arrivalShown
    val promptMorphsBar = isReportPickerOpen || canUndoLastReport || showMuteNotice
    val tripBarShown = isTripActive && !arrivalShown && !isPickingActive
    val showsTripDestinations = TripScreenLayout.showsTripDestinations(
        isFreeDriveTrip = isFreeDrive,
        standing = whereToShown,
        promptShown = promptMorphsBar,
    )
    LaunchedEffect(showsTripDestinations) {
        if (!showsTripDestinations) tripRowExtraPx = 0
    }
    LaunchedEffect(showsBottomCardAlert) {
        if (!showsBottomCardAlert) bottomAlertTopPx = 0
    }

    val tripDestinationGuess = remember(
        showsTripDestinations,
        isFreeDrive,
        appState.destinationSuggestionsEnabled,
        appState.workDriverMode,
        appState.homePlace,
        appState.workPlace,
        commuteMinutes,
        hasGpsFix,
        tripHistory.firstOrNull()?.id,
        isUz,
    ) {
        if (!showsTripDestinations || !appState.destinationSuggestionsEnabled || appState.workDriverMode) {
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

    val panelGapPx = remember(density) { with(density) { 8.dp.roundToPx() } }
    val slotHeightPx = remember(density) { with(density) { AppConfig.MAP_COLUMN_SLOT_HEIGHT.dp.toPx() }.toDouble() }
    val slotSpacingPx = remember(density) { with(density) { AppConfig.MAP_COLUMN_SPACING.dp.toPx() }.toDouble() }

    val viewHeightPx = screenHeightPx.toDouble()
    val viewHeightDp = if (viewHeightPx > 1.0) viewHeightPx / density.density else 0.0
    val activeTripRowExtraPx = if (showsTripDestinations) tripRowExtraPx else 0
    val effectiveTopPx = if (topPanelsBottomPx > 0) topPanelsBottomPx + panelGapPx else 0
    val baseBottomTopPx = if (bottomStackTopPx > 0) bottomStackTopPx - panelGapPx + activeTripRowExtraPx else 0
    val columnSlots: Int? = if (screenHeightPx > 0 && effectiveTopPx > 0 && baseBottomTopPx > effectiveTopPx) {
        TripScreenLayout.columnRoomSlots(
            topPx = effectiveTopPx.toDouble(),
            bottomPx = baseBottomTopPx.toDouble(),
            tripRowExtraPx = activeTripRowExtraPx.toDouble(),
            slotHeightPx = slotHeightPx,
            spacingPx = slotSpacingPx,
        )
    } else null

    val clearTopShare = if (viewHeightPx > 1.0 && effectiveTopPx > 0) {
        (effectiveTopPx.toDouble() / viewHeightPx).coerceIn(0.0, 0.5)
    } else 0.12

    val effectiveBottomPanelTopPx = when {
        showsBottomCardAlert && bottomAlertTopPx > 0 && baseBottomTopPx > 0 ->
            minOf(baseBottomTopPx, bottomAlertTopPx - panelGapPx)
        showsBottomCardAlert && bottomAlertTopPx > 0 ->
            bottomAlertTopPx - panelGapPx
        else -> baseBottomTopPx
    }
    val baseBottomShare = if (viewHeightPx > 1.0 && effectiveBottomPanelTopPx > 0) {
        ((viewHeightPx - effectiveBottomPanelTopPx.toDouble()) / viewHeightPx).coerceIn(0.0, 0.75)
    } else 0.16
    val rowLiftPx = TripScreenLayout.rowLift(
        rowShown = showsTripDestinations,
        measured = tripRowHeightPx.toDouble(),
    )
    val clearBottomShare = TripScreenLayout.frameClearBottom(
        baseBottom = baseBottomShare,
        rowHeight = rowLiftPx,
        viewHeight = viewHeightPx,
        rowShown = rowLiftPx > 0.0,
    )

    val clearTopLatest by rememberUpdatedState(clearTopShare)
    val clearBottomLatest by rememberUpdatedState(clearBottomShare)
    val viewHeightDpLatest by rememberUpdatedState(viewHeightDp)

    // ==================== Императивные привязки к RadarMapController ====================

    // 1. Стиль карты, режим вождения и тайловый релиз
    LaunchedEffect(
        isDark,
        isTripActive,
        appState.drive3DEnabled,
        appState.buildingsLayerEnabled,
        appState.placesLayerEnabled,
        deviceHealth.pitchAllowed,
        isUz,
        tileRelease?.version,
        tileServerDown,
        isOnline,
    ) {
        mapController.setStyleConfig(
            MapStyleConfig(
                isDark = isDark,
                driveMode = isTripActive,
                drive3d = appState.drive3DEnabled && deviceHealth.pitchAllowed,
                showBuildings3d = appState.buildingsLayerEnabled,
                showPlaces = appState.placesLayerEnabled,
                labelLanguage = if (isUz) "uz" else "ru",
                release = tileRelease,
                useSeedOnly = tileServerDown || !isOnline,
            ),
        )
    }

    // 2. Потолок FPS рендерера по тепловому и батарейному состоянию (deviceHealth.maxFps)
    LaunchedEffect(deviceMaxFps, isTripActive) {
        val idleCap = if (isTripActive) MapFpsMode.FULL.maxFps else MapFpsMode.CRUISE.maxFps
        mapController.setMaxFps(minOf(deviceMaxFps, idleCap))
    }

    // 3. Стиль курсора автомобиля
    LaunchedEffect(appState.cursorStyle) {
        mapController.setCursorStyle(appState.cursorStyle.toMapCursorStyle())
    }

    // 4. Камеры и зона фиксации активной камеры (liveLookRevision обновляет свежесть треног стоя)
    LaunchedEffect(filteredCameras, alertSnap.alertCameraId, selectedRouteCameras, liveLookRevision) {
        val pathIds = selectedRouteCameras.mapTo(HashSet(selectedRouteCameras.size)) { it.camera.id }
        mapController.setCameras(
            cameras = filteredCameras,
            alertCameraId = alertSnap.alertCameraId,
            pathCameraIds = pathIds,
            liveLookRevision = liveLookRevision,
        )
        val alertCam = alertSnap.alertCameraId?.let { id -> filteredCameras.firstOrNull { it.id == id } }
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

    // 6. Пер-тиковое линейное слежение за GPS + SpeedRing + AccuracyHalo + RouteHeading + PhoneMeY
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

    // Немедленный подъём/спуск курсора при появлении строки «Куда едем?» или карточки тревоги стоя
    LaunchedEffect(clearTopShare, clearBottomShare, showsTripDestinations, isTripActive) {
        if (!isTripActive || !mapController.isFollowing.value || orientation == MapOrientation.FREE || isPickingActive) {
            return@LaunchedEffect
        }
        val tel = locationEngine.telemetry.value
        val pt = tel.snappedCoordinate ?: tel.coordinate ?: return@LaunchedEffect
        val vh = viewHeightDp
        if (vh <= 1.0) return@LaunchedEffect
        val headingUp = orientation == MapOrientation.HEADING
        val cameraBearing = if (headingUp) {
            RouteHeading.course(tel.course, locationEngine.routeHeadingAhead()).takeIf { it >= 0.0 }
        } else null
        val halo = locationEngine.accuracyHaloMeters(allowed = true)
        val carY = TripScreenLayout.phoneMeY(
            viewHeight = vh,
            clearTop = clearTopShare,
            clearBottom = clearBottomShare,
            cursorHalf = appState.cursorStyle.screenHalfHeightDp(),
        )
        mapController.followLocation(
            point = pt,
            bearingDeg = tel.course,
            speedKmh = tel.speedKmh,
            maneuverDistanceMeters = locationEngine.routeState.value.distanceToManeuverMeters.takeIf { it.isFinite() },
            pitchAllowed = headingUp && deviceHealth.pitchAllowed && appState.drive3DEnabled,
            northUp = !headingUp,
            accuracyMeters = tel.accuracyMeters.takeIf { it.isFinite() } ?: 0.0,
            durationMs = 300,
            cameraBearingDeg = cameraBearing,
            clearTop = clearTopShare,
            clearBottom = clearBottomShare,
            carYOverride = carY,
            isTripActive = true,
            accuracyHaloMeters = halo,
        )
    }

    // 7a. Пин цели маршрута (обновляется ТОЛЬКО при смене цели, без 1 Гц загрузок!)
    LaunchedEffect(mapController, routeHeader.destination) {
        mapController.setDestination(routeHeader.destination)
    }

    // 7b. Альтернативные маршруты (обновляются ТОЛЬКО при смене фазы/альтернатив/выбора!)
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

    // 7c. Пер-тиковое обновление прогресса активной линии маршрута + зоны замера камер маршрута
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
                if (allPts.size >= 2) {
                    mapController.fitBounds(allPts)
                }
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

    // --- Приоритетный верхний статус-баннер через MapTopQueue (гололёд разрешён в покое И в свободной поездке!) ---
    val weatherHazardBanner = remember(weatherToday, roadWeather, appState.roadWeatherAlertsEnabled, isUz, hasGpsFix) {
        if (!appState.roadWeatherAlertsEnabled) null
        else activeWeatherHazardBanner(
            weatherToday = weatherToday,
            roadWeather = roadWeather,
            near = locationEngine.telemetry.value.coordinate ?: AppConfig.MAP_FALLBACK_CENTER,
            nowSec = System.currentTimeMillis() / 1000L,
            isUz = isUz,
        )
    }
    val topBannerItem = remember(
        hasLocationPermission,
        camerasLoaded,
        allCameras.isEmpty(),
        isOnline,
        tileServerDown,
        weatherHazardBanner,
        deviceHealth.isOverheated,
        deviceHealth.isSavingBattery,
        dismissedBanners,
        isTripActive,
        isFreeDrive,
        isGuiding,
    ) {
        val wanted = buildSet {
            if (!hasLocationPermission) add(MapTopQueue.Item.ACCESS)
            if (camerasLoaded && allCameras.isEmpty()) add(MapTopQueue.Item.CAMERAS_FAILED)
            if (!isOnline && MapTopQueue.Item.OFFLINE !in dismissedBanners) add(MapTopQueue.Item.OFFLINE)
            if (tileServerDown && MapTopQueue.Item.SERVER_DOWN !in dismissedBanners) add(MapTopQueue.Item.SERVER_DOWN)
            if (!isGuiding && weatherHazardBanner != null && MapTopQueue.Item.ICE_TODAY !in dismissedBanners) {
                add(MapTopQueue.Item.ICE_TODAY)
            }
            if (deviceHealth.isOverheated && MapTopQueue.Item.OVERHEATED !in dismissedBanners) add(MapTopQueue.Item.OVERHEATED)
            if (deviceHealth.isSavingBattery && MapTopQueue.Item.SAVING_BATTERY !in dismissedBanners) add(MapTopQueue.Item.SAVING_BATTERY)
        }
        val picked = MapTopQueue.pick(wanted, inTrip = isTripActive)
        // Погода/гололёд разрешена и в свободной поездке (подавляется только в навигации GUIDING)
        if (isFreeDrive && MapTopQueue.Item.ICE_TODAY in wanted) {
            if (picked == null || MapTopQueue.Item.ICE_TODAY.ordinal < picked.ordinal) {
                MapTopQueue.Item.ICE_TODAY
            } else {
                picked
            }
        } else {
            picked
        }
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
            bearingDeg = if (headingUp && tel.course >= 0.0) tel.course else 0.0,
            zoom = zoom,
            pitchDeg = pitch,
        )
    }

    fun resetNorthUp() {
        val tel = locationEngine.telemetry.value
        val pt = tel.snappedCoordinate ?: tel.coordinate ?: mapController.cameraPosition.value.center
        orientation = MapOrientation.FOLLOWING
        orientationChosenByHand = true
        orientationChosenInTrip = isTripActive
        mapController.recenter(
            point = pt,
            bearingDeg = 0.0,
            zoom = mapController.cameraPosition.value.zoom.coerceAtLeast(MapScreenConst.INITIAL_MAP_ZOOM),
            pitchDeg = 0.0,
        )
    }

    val effectiveMuted = if (isTripActive) isMutedThisTrip else !appState.soundEnabled

    fun toggleMuteWithNotice() {
        if (isTripActive) {
            val willMute = !isMutedThisTrip
            locationEngine.toggleMuteThisTrip()
            showMuteNotice = willMute
        } else {
            scope.launch { settings.setSoundEnabled(!appState.soundEnabled) }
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
                        if (activePopover != null) activePopover = null
                        if (pressedPoint != null) pressedPoint = null
                        if (reportPickerPoint != null) reportPickerPoint = null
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

        // 2. Верхнее затемнение 110dp под статус-баром (colors.background 70% -> Transparent)
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(110.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(colors.background.copy(alpha = 0.70f), Color.Transparent),
                    ),
                ),
        )

        // 3. Верхний слой HUD + правая колонка (якорится на 10dp ниже topPanels)
        if (!isPickingActive) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = 16.dp, end = 16.dp, top = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { coords ->
                            val edge = (coords.positionInRoot().y + coords.size.height).roundToInt()
                            if (abs(edge - topPanelsBottomPx) > 2) {
                                topPanelsBottomPx = edge
                            }
                        },
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when {
                        isTripActive -> {
                            // 1. В GUIDING: синяя карточка манёвра сверху
                            if (isGuiding) {
                                ManeuverBannerLeaf(
                                    locationEngine = locationEngine,
                                    isUz = isUz,
                                )
                            }
                            // 2. Единая tripTopRow для ОБЕИХ фаз поездки (FREE_DRIVE и GUIDING, feat/trip-view-1210):
                            // компактная скорость + глаз близких (если панель скрыта/морф) + камера (+ погода в свободной поездке)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                androidx.compose.animation.AnimatedVisibility(
                                    visible = !alertPanelShown,
                                    enter = fadeIn(tween(180)) + slideInHorizontally(tween(200)) { -it / 2 },
                                    exit = fadeOut(tween(140)) + slideOutHorizontally(tween(160)) { -it / 2 },
                                ) {
                                    SpeedHudLeaf(
                                        locationEngine = locationEngine,
                                        speedLimitsEnabled = appState.speedLimitsEnabled,
                                        isUz = isUz,
                                        compact = true,
                                        onOpenQuickToggles = {
                                            activePopover = if (activePopover == MapPopover.QUICK_TOGGLES) null
                                            else MapPopover.QUICK_TOGGLES
                                        },
                                    )
                                }
                                if (isFamilyWatching && TripScreenLayout.familyMarkOnTop(
                                        tripBarShown = tripBarShown,
                                        promptMorphsBar = promptMorphsBar,
                                    )
                                ) {
                                    FamilyWatchMark(
                                        isActive = true,
                                        chip = true,
                                        isUz = isUz,
                                        menuReachable = showsControlColumn,
                                    )
                                }
                                if (isGuiding) {
                                    TripCameraChipLeaf(
                                        locationEngine = locationEngine,
                                        hasLocationPermission = hasLocationPermission,
                                        isAlertPanelShown = alertPanelShown,
                                        isUz = isUz,
                                        liveLookRevision = liveLookRevision,
                                        onTapCamera = { cam -> activeSheet = MapSheet.CameraDetail(cam) },
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                } else {
                                    IdleCameraChipLeaf(
                                        locationEngine = locationEngine,
                                        hasLocationPermission = hasLocationPermission,
                                        isUz = isUz,
                                        liveLookRevision = liveLookRevision,
                                        onTapCamera = { cam -> activeSheet = MapSheet.CameraDetail(cam) },
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    WeatherTodayChip(
                                        weatherToday = weatherToday,
                                        userPosition = locationEngine.telemetry.value.coordinate,
                                        enabled = appState.weatherTodayEnabled,
                                    )
                                }
                            }
                        }

                        else -> {
                            // IDLE и ROUTE_CHOICE: однострочный чип ближайшей камеры + опциональная погода
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IdleCameraChipLeaf(
                                    locationEngine = locationEngine,
                                    hasLocationPermission = hasLocationPermission,
                                    isUz = isUz,
                                    liveLookRevision = liveLookRevision,
                                    onTapCamera = { cam -> activeSheet = MapSheet.CameraDetail(cam) },
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                WeatherTodayChip(
                                    weatherToday = weatherToday,
                                    userPosition = locationEngine.telemetry.value.coordinate,
                                    enabled = appState.weatherTodayEnabled,
                                )
                            }
                        }
                    }

                    // Единый приоритетный статус-баннер (MapTopQueue)
                    var lastBannerItem by remember { mutableStateOf(topBannerItem) }
                    if (topBannerItem != null) lastBannerItem = topBannerItem
                    androidx.compose.animation.AnimatedVisibility(
                        visible = topBannerItem != null,
                        enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                        exit = fadeOut(tween(140)) + shrinkVertically(tween(160)),
                    ) {
                        val shownBanner = topBannerItem ?: lastBannerItem
                        if (shownBanner != null) {
                            MapStatusBanner(
                                item = shownBanner,
                                weatherText = weatherHazardBanner,
                                isUz = isUz,
                                onOpenAppSettings = ::openAppLocationSettings,
                                onDismiss = { dismissedBanners = dismissedBanners + shownBanner },
                            )
                        }
                    }

                    // Плашка режима пассажира (капсула MapSurface)
                    androidx.compose.animation.AnimatedVisibility(
                        visible = isPassengerMode,
                        enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                        exit = fadeOut(tween(140)) + shrinkVertically(tween(160)),
                    ) {
                        PassengerBannerChip(
                            isUz = isUz,
                            onConfirmDriver = { locationEngine.setPassengerMode(false) },
                        )
                    }
                }

                // Правая колонка управления — на 10dp ниже topPanels!
                if (showsControlColumn) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        RightControlColumn(
                            isTripActive = isTripActive,
                            isGuiding = isGuiding,
                            hasRoute = routeHeader.activeRoute != null,
                            isTripMenuOpen = activePopover == MapPopover.TRIP_MENU,
                            orientation = orientation,
                            mapController = mapController,
                            cityTrafficScore = cityTrafficScore,
                            trafficLayerEnabled = appState.trafficLayerEnabled,
                            showZoomButtons = appState.showZoomButtons,
                            isMuted = effectiveMuted,
                            onToggleTripMenu = {
                                activePopover = if (activePopover == MapPopover.TRIP_MENU) null
                                else MapPopover.TRIP_MENU
                            },
                            onRouteOverview = ::fitRouteOverview,
                            onCycleOrientation = ::cycleMapOrientation,
                            onResetNorth = ::resetNorthUp,
                            onOpenTrafficLegend = { activeSheet = MapSheet.TrafficLegend },
                            onZoomIn = { mapController.zoomIn() },
                            onZoomOut = { mapController.zoomOut() },
                            onToggleMute = ::toggleMuteWithNotice,
                            onOpenQuickToggles = {
                                activePopover = if (activePopover == MapPopover.QUICK_TOGGLES) null
                                else MapPopover.QUICK_TOGGLES
                            },
                            maxSlots = columnSlots,
                            modifier = Modifier.align(Alignment.TopEnd),
                        )
                    }
                }
            }
        }

        // 4. Нижняя зона (feat/trip-view-1210): ApproachAlert(BOTTOM_CARD) -> bottomPanels -> TripLiveBar (со строкой улицы и «Куда едем?»)
        if (!isPickingActive) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Нижняя карточка тревоги в GUIDING — прямо над TripLiveBar (измеряем верхнюю кромку для phoneMeY)
                androidx.compose.animation.AnimatedVisibility(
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
                        isTripActive = isTripActive,
                        isMuted = effectiveMuted,
                        isUz = isUz,
                        onDismiss = { camId -> locationEngine.dismissApproachAlert(camId) },
                        onToggleMute = ::toggleMuteWithNotice,
                        onQuickReport = { locationEngine.reportMobileCamera("tripod") },
                    )
                }

                // Стопка нижних панелей (измеряется для поповера TripMenuPanel, колонки и кадра поездки)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { coords ->
                            val topY = coords.positionInRoot().y.roundToInt()
                            val h = coords.size.height
                            if (abs(topY - bottomStackTopPx) > 2) {
                                bottomStackTopPx = topY
                            }
                            if (abs(h - bottomPanelsHeightPx) > 2) {
                                bottomPanelsHeightPx = h
                            }
                        },
                    verticalArrangement = Arrangement.spacedBy(10.dp),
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
                                } else null,
                                onRadarHere = {
                                    pressedPoint = null
                                    reportPickerPoint = curPressed
                                },
                                onOwnCamera = {
                                    pressedPoint = null
                                    mapController.setFollowing(false)
                                    mapController.moveTo(curPressed.coordinate, zoom = MapScreenConst.FOCUS_POINT_ZOOM)
                                    isAddingCustomCamera = true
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
                                            mobileCameraService.submitReport(
                                                lat = pt.lat,
                                                lon = pt.lon,
                                                type = wireType,
                                                courseDeg = locationEngine.telemetry.value.course.takeIf { it >= 0.0 },
                                            )
                                        }
                                    } else {
                                        locationEngine.reportMobileCamera(wireType)
                                    }
                                },
                                onCancel = { reportPickerPoint = null },
                            )
                        }

                        else -> {
                            // Карточка «Поездка сохранена» в покое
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
                                    )
                                }

                                !isTripActive -> {
                                    // Отдельная нижняя капсула припаркованной машины (когда нет TripEndCard)
                                    val car = parkedCar
                                    if (appState.parkedCarHintEnabled && car != null && freshFinishedTrip == null) {
                                        ParkedCarChipLeaf(
                                            parkedCar = car,
                                            locationEngine = locationEngine,
                                            mapController = mapController,
                                            isUz = isUz,
                                            onFocusCar = { car ->
                                                mapController.setFollowing(false)
                                                mapController.moveTo(car.coordinate, zoom = MapScreenConst.FOCUS_CAMERA_ZOOM)
                                            },
                                            onForgetCar = {
                                                scope.launch { tripStore.setParkedCar(null) }
                                            },
                                        )
                                    }

                                    // IdleDock 1:1 (без жёлтой «Поехать», Штрафов, Настроек!)
                                    IdleDock(
                                        homePlace = appState.homePlace,
                                        workPlace = appState.workPlace,
                                        homeMinutes = commuteMinutes.first,
                                        workMinutes = commuteMinutes.second,
                                        userPosition = locationEngine.telemetry.value.coordinate,
                                        showManualStartButton = appState.tripStartMode == TripStartMode.MANUAL && freshFinishedTrip == null,
                                        isUz = isUz,
                                        onSearch = onOpenSearch,
                                        onRouteToPlace = { coord, label -> requestRoute(coord, label) },
                                        onOpenMyPlaces = onOpenMyPlaces,
                                        onOpenItogi = onOpenItogi,
                                        onStartTrip = { locationEngine.startTrip(manual = true) },
                                    )
                                }
                            }
                        }
                    }

                    // Нижняя панель активной поездки (одна постоянная на все ветки; внутри улица + «Куда едем?», морфится в RoadPromptCard!)
                    if (isTripActive && !arrivalShown) {
                        TripLiveBarLeaf(
                            locationEngine = locationEngine,
                            isReportPickerOpen = isReportPickerOpen,
                            canUndoLastReport = canUndoLastReport,
                            showMuteNotice = showMuteNotice,
                            isUz = isUz,
                            showsTripDestinations = showsTripDestinations,
                            destinationGuess = tripDestinationGuess,
                            familyWatching = isFamilyWatching,
                            onOpenSearch = onOpenSearch,
                            onRouteToGuess = { coord, label -> requestRoute(coord, label) },
                            onOpenMyPlaces = onOpenMyPlaces,
                            onTripRowHeightPx = { extraPx ->
                                if (showsTripDestinations && abs(extraPx - tripRowExtraPx) > 2) {
                                    tripRowExtraPx = extraPx
                                }
                                if (abs(extraPx - tripRowHeightPx) > 2) tripRowHeightPx = extraPx
                            },
                            onTripRowDisappeared = { tripRowExtraPx = 0 },
                            onStopTrip = { locationEngine.stopTrip(NavigationFlow.TripEnd.MANUAL) },
                            onTapReport = {
                                activePopover = null
                                if (isReportPickerOpen) {
                                    isReportPickerOpen = false
                                    locationEngine.reportMobileCamera("tripod")
                                } else {
                                    showMuteNotice = false
                                    isReportPickerOpen = true
                                }
                            },
                            onSubmitReportType = { type ->
                                isReportPickerOpen = false
                                locationEngine.reportMobileCamera(type)
                            },
                            onCancelReportPicker = { isReportPickerOpen = false },
                            onUndoReport = { locationEngine.undoLastReport() },
                            onRestoreSound = {
                                showMuteNotice = false
                                if (isMutedThisTrip) locationEngine.toggleMuteThisTrip()
                            },
                            onDismissMuteNotice = { showMuteNotice = false },
                        )
                    }
                }
            }
        }

        // 5. Слой поповеров («Ещё» / «Оповещения») с полноэкранной ловушкой касаний и свайпов
        var lastPopover by remember { mutableStateOf(activePopover) }
        if (activePopover != null) lastPopover = activePopover
        androidx.compose.animation.AnimatedVisibility(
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
                            with(density) { topPanelsBottomPx.toDp() } + 10.dp
                        } else {
                            72.dp
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .padding(top = topOffset, start = 16.dp, end = 16.dp)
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
                                onMarkPassenger = { locationEngine.setPassengerMode(true) },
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
                            val bottomOffset = with(density) { bottomPanelsHeightPx.toDp() } + 18.dp
                            val topEdgeDp = if (topPanelsBottomPx > 0) {
                                with(density) { topPanelsBottomPx.toDp() } + 12.dp
                            } else {
                                72.dp
                            }
                            val availableHeight = (maxHeight - topEdgeDp - bottomOffset).coerceAtLeast(180.dp)
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, bottom = bottomOffset)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = {},
                                    ),
                            ) {
                                TripMenuPopoverHost(
                                    locationEngine = locationEngine,
                                    isTripActive = isTripActive,
                                    hasRoute = routeHeader.activeRoute != null,
                                    searchOnScreen = idleDockVisible,
                                    vehicleEnergy = appState.vehicleEnergy,
                                    isUz = isUz,
                                    maxHeight = availableHeight,
                                    tripDestinationsVisible = showsTripDestinations,
                                    familySharingActive = isFamilyWatching,
                                    parkedOverride = tripMenuParked,
                                    onAction = { action ->
                                        activePopover = null
                                        when (action) {
                                            TripMenuAction.LAYERS -> activeSheet = MapSheet.Layers
                                            TripMenuAction.SEARCH -> onOpenSearch()
                                            TripMenuAction.MY_PLACES -> onOpenMyPlaces()
                                            TripMenuAction.NEARBY_STOPS -> onOpenSearch()
                                            TripMenuAction.CAMERAS -> {
                                                activeSheet = if (routeHeader.activeRoute != null) {
                                                    MapSheet.RouteCameras
                                                } else {
                                                    MapSheet.NearbyCameras
                                                }
                                            }
                                            TripMenuAction.SHARE -> shareCurrentRouteArrival()
                                            TripMenuAction.PAUSE_FAMILY -> {
                                                familyPausedLocally = true
                                                onPauseFamily?.invoke()
                                            }
                                            TripMenuAction.START_TRIP -> locationEngine.startTrip(manual = true)
                                            TripMenuAction.ITOGI -> onOpenItogi()
                                            TripMenuAction.FINES -> onOpenFines()
                                            TripMenuAction.ADD_CAMERA -> {
                                                mapController.setFollowing(false)
                                                isAddingCustomCamera = true
                                            }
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

        // 6. Верхняя карточка предупреждения о камере в ROUTE_CHOICE (снизу остаётся RoutePanel)
        androidx.compose.animation.AnimatedVisibility(
            visible = showsTopCardAlert,
            enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { -it / 2 },
            exit = fadeOut(tween(140)) + slideOutVertically(tween(160)) { -it / 2 },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            ApproachAlertOverlayLeaf(
                locationEngine = locationEngine,
                layout = ApproachAlertLayout.TOP_CARD,
                speedLimitsEnabled = appState.speedLimitsEnabled,
                isTripActive = isTripActive,
                isMuted = effectiveMuted,
                isUz = isUz,
                onDismiss = { camId -> locationEngine.dismissApproachAlert(camId) },
                onToggleMute = ::toggleMuteWithNotice,
                onQuickReport = { locationEngine.reportMobileCamera("tripod") },
            )
        }

        // 7. Полноэкранный тёмный оверлей приближения к камере (IDLE / FREE_DRIVE)
        androidx.compose.animation.AnimatedVisibility(
            visible = showsFullScreenAlert,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(140)),
            modifier = Modifier.fillMaxSize(),
        ) {
            ApproachAlertOverlayLeaf(
                locationEngine = locationEngine,
                layout = ApproachAlertLayout.FULL_SCREEN,
                speedLimitsEnabled = appState.speedLimitsEnabled,
                isTripActive = isTripActive,
                isMuted = effectiveMuted,
                isUz = isUz,
                onDismiss = { camId -> locationEngine.dismissApproachAlert(camId) },
                onToggleMute = ::toggleMuteWithNotice,
                onQuickReport = { locationEngine.reportMobileCamera("tripod") },
            )
        }

        // 8. Режим прицела выбора точки / добавления своей камеры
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
                            mobileCameraService.submitReport(
                                lat = point.lat,
                                lon = point.lon,
                                type = "tripod",
                                courseDeg = locationEngine.telemetry.value.course.takeIf { it >= 0.0 },
                            )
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

    // ==================== Модальные нижние листы ====================

    when (val sheet = activeSheet) {
        is MapSheet.CameraDetail -> {
            CameraDetailSheet(
                camera = sheet.camera,
                userPosition = locationEngine.telemetry.value.coordinate,
                isUz = isUz,
                liveLookRevision = liveLookRevision,
                onRouteHere = { cam ->
                    requestRoute(
                        cam.coordinate,
                        cam.displayTitle.ifBlank { RadarFormatting.cameraTypeTitle(cam.kind, langCode) },
                    )
                },
                onVoteMobile = { cam, value ->
                    val serverId = cam.id - AppConfig.MOBILE_CAMERA_ID_OFFSET.toInt()
                    val course = locationEngine.telemetry.value.course.takeIf { it >= 0.0 }
                    if (mobileCameraService != null && serverId > 0) {
                        scope.launch(Dispatchers.IO) {
                            mobileCameraService.vote(serverId, value, kind = "manual", courseDeg = course)
                        }
                    }
                },
                onHideCamera = { cam ->
                    scope.launch { cameraStore.hideCamera(cam.id) }
                },
                onDeleteCustomCamera = { cam ->
                    scope.launch { cameraStore.deleteCustomCamera(cam.id) }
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

// ==================== Плашка пассажира, приоритетный баннер и чистые помощники ====================

@Composable
private fun PassengerBannerChip(
    isUz: Boolean,
    onConfirmDriver: () -> Unit,
) {
    val colors = LocalRadarColors.current
    Surface(
        onClick = onConfirmDriver,
        modifier = Modifier
            .fillMaxWidth()
            .shadow(
                elevation = 8.dp,
                shape = CircleShape,
                ambientColor = colors.panelShadow,
                spotColor = colors.panelShadow,
            )
            .defaultMinSize(minHeight = RadarRadius.controlSize),
        shape = CircleShape,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.edgePanel),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RadarUiIcon(name = "seatbelt", tint = colors.textSecondary, size = 16.dp)
            Text(
                text = if (isUz) "Siz yoʻlovchisiz — ogohlantirishlar oʻchiq" else "Вы пассажир — оповещения выключены",
                style = RadarTypography.bodyMedium,
                color = colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (isUz) "Ruldaman" else "Я за рулём",
                style = RadarTypography.bodyBoldNumeral,
                color = colors.accent,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun MapStatusBanner(
    item: MapTopQueue.Item,
    weatherText: String?,
    isUz: Boolean,
    onOpenAppSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalRadarColors.current
    when (item) {
        MapTopQueue.Item.ACCESS -> StatusBanner(
            text = if (isUz) "Joylashuv ruxsatisiz kameralar ishlamaydi" else "Без геолокации камеры не работают",
            icon = "location",
            accentColor = colors.danger,
            actionLabel = if (isUz) "Sozlamalar" else "Настройки",
            onAction = onOpenAppSettings,
        )
        MapTopQueue.Item.CAMERAS_FAILED -> StatusBanner(
            text = if (isUz) "Kameralar bazasi yuklanmadi" else "База камер не загрузилась",
            icon = "warningTriangle",
            accentColor = colors.danger,
        )
        MapTopQueue.Item.OFFLINE -> StatusBanner(
            text = if (isUz) "Internet yoʻq · oflayn rejim" else "Нет сети · работаем оффлайн",
            icon = "infoCircle",
            accentColor = colors.textSecondary,
            onDismiss = onDismiss,
        )
        MapTopQueue.Item.SERVER_DOWN -> StatusBanner(
            text = if (isUz) "Xarita serveri vaqtincha mavjud emas" else "Сервер карты временно недоступен",
            icon = "warningTriangle",
            accentColor = colors.warning,
            onDismiss = onDismiss,
        )
        MapTopQueue.Item.ICE_TODAY -> StatusBanner(
            text = weatherText ?: if (isUz) "Yoʻllarda ob-havo ogohlantirishi" else "Опасная погода на дорогах",
            icon = "ice",
            accentColor = colors.weatherCold,
            onDismiss = onDismiss,
        )
        MapTopQueue.Item.OVERHEATED -> StatusBanner(
            text = if (isUz) "Telefon qizidi · xarita soddalashtirildi" else "Телефон нагрелся · карта упрощена",
            icon = "warningTriangle",
            accentColor = colors.warning,
            onDismiss = onDismiss,
        )
        MapTopQueue.Item.SAVING_BATTERY -> StatusBanner(
            text = if (isUz) "Quvvat tejalmoqda · ovozli xabarlar ishlaydi" else "Экономия заряда · голос о камерах работает",
            icon = "infoCircle",
            accentColor = colors.warning,
            onDismiss = onDismiss,
        )
        else -> Unit
    }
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

private fun activeWeatherHazardBanner(
    weatherToday: WeatherTodayFeed?,
    roadWeather: RoadWeatherFeed?,
    near: GeoPoint,
    nowSec: Long,
    isUz: Boolean,
): String? {
    val lookaheadEnd = nowSec + MapScreenConst.WEATHER_LOOKAHEAD_SECONDS

    val todayPoint = weatherToday?.points
        ?.minByOrNull { GeoMath.fastDistance(near.lat, near.lon, it.lat, it.lon) }
        ?.takeIf { GeoMath.fastDistance(near.lat, near.lon, it.lat, it.lon) <= MapScreenConst.WEATHER_MAX_RANGE_METERS }
    val todayHazard = todayPoint?.hazards?.firstOrNull { h ->
        (h.from == 0L || (h.from <= lookaheadEnd && h.to >= nowSec)) &&
            h.k in WEATHER_HAZARD_KINDS
    }
    if (todayHazard != null) {
        return formatHazardText(todayHazard.k, placeName = null, isUz = isUz)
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
        return formatHazardText(hazard.k, placeName = place, isUz = isUz)
    }
    return null
}

private val WEATHER_HAZARD_KINDS = setOf("ice", "snow", "fog", "wind")

private fun formatHazardText(kind: String, placeName: String?, isUz: Boolean): String {
    val base = if (isUz) {
        when (kind) {
            "ice" -> "Yoʻllarda yaxmalak"
            "snow" -> "Yoʻllarda qor"
            "fog" -> "Yoʻllarda tuman"
            "wind" -> "Kuchli shamol"
            else -> "Ob-havo ogohlantirishi"
        }
    } else {
        when (kind) {
            "ice" -> "Гололёд на дорогах"
            "snow" -> "Снегопад на дорогах"
            "fog" -> "Туман на дорогах"
            "wind" -> "Сильный ветер"
            else -> "Опасная погода на дорогах"
        }
    }
    return if (!placeName.isNullOrBlank()) "$base · $placeName" else base
}
