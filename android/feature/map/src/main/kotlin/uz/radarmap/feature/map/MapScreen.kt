package uz.radarmap.feature.map

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import uz.radarmap.data.PlaceSlot
import uz.radarmap.data.SavedPlace
import uz.radarmap.data.TripStore
import uz.radarmap.data.VehicleEnergy
import uz.radarmap.designsystem.CircleActionButton
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarGlyphIcon
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.StatusBanner
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CameraType
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.MapMode
import uz.radarmap.domain.MapTopQueue
import uz.radarmap.domain.NavigationFlow
import uz.radarmap.domain.RoadPromptPolicy
import uz.radarmap.domain.RoadWeatherFeed
import uz.radarmap.domain.RouteCut
import uz.radarmap.domain.RouteProjection
import uz.radarmap.domain.Sun
import uz.radarmap.domain.TrafficEdge
import uz.radarmap.domain.TrafficSnapshot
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
import java.util.Locale
import java.util.UUID
import kotlin.math.max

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
}

private data class RouteHeaderSnap(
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

private sealed interface MapSheet {
    data class CameraDetail(val camera: Camera) : MapSheet
    data object NearbyCameras : MapSheet
    data object RouteCameras : MapSheet
    data object Layers : MapSheet
    data object TrafficLegend : MapSheet
    data class MapPoint(val point: GeoPoint) : MapSheet
}

/**
 * Главный экран карты RadarMap (MV-паттерн, Палитра А «Синий навигатор»).
 *
 * Пер-тиковые потоки (`telemetry`, `alertState`, `routeState` прогресс, `tripState` дистанция)
 * изолированы в листовых Composable ([SpeedHudLeaf], [ManeuverBannerLeaf], [TripCameraChipLeaf],
 * [TripLiveBarLeaf], [ApproachAlertOverlay]) и императивных `LaunchedEffect`-синхронизаторах,
 * поэтому сам `MapScreen` НЕ перерисовывается на 1 Гц GPS-тиках.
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
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    // --- Редко меняющиеся потоки состояния ---
    val appState by settings.state.collectAsState()
    val allCameras by cameraStore.cameras.collectAsState()
    val camerasLoaded by cameraStore.isLoaded.collectAsState()
    val parkedCar by tripStore.parkedCar.collectAsState()
    val tileRelease by tileReleaseStore.release.collectAsState()
    val tileServerDown by tileReleaseStore.health.isDown.collectAsState()
    val trafficSnapshot by trafficService.snapshot.collectAsState()
    val cngStations by cngService.stations.collectAsState()
    val hotspots by hotspotService.spots.collectAsState()
    val roadWeather by weatherService.roadWeather.collectAsState()
    val weatherToday by weatherService.weatherToday.collectAsState()
    val isOnline by networkMonitor.isOnline.collectAsState()
    val deviceHealth by locationEngine.deviceHealth.collectAsState()
    val isFollowing by mapController.isFollowing.collectAsState()

    // --- Грубые структурные проекции потоков LocationEngine (без 1 Гц перерисовок) ---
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

    val isTripActive by isTripActiveFlow.collectAsState(initial = locationEngine.tripState.value.isActive)
    val isPassengerMode by isPassengerFlow.collectAsState(initial = locationEngine.tripState.value.isPassengerMode)
    val isMutedThisTrip by isMutedTripFlow.collectAsState(initial = locationEngine.tripState.value.isMutedThisTrip)
    val canUndoLastReport by canUndoReportFlow.collectAsState(initial = locationEngine.tripState.value.canUndoLastReport)
    val lastFinishedTrip by lastFinishedTripFlow.collectAsState(initial = locationEngine.tripState.value.lastFinishedTrip)
    val routePhase by routePhaseFlow.collectAsState(initial = locationEngine.routeState.value.phase)
    val hasArrived by hasArrivedFlow.collectAsState(initial = locationEngine.routeState.value.hasArrived)
    val isBuildingRoute by isBuildingRouteFlow.collectAsState(initial = locationEngine.routeState.value.isBuildingRoute)
    val routeError by routeErrorFlow.collectAsState(initial = locationEngine.routeState.value.routeError)
    val routeHeader by routeHeaderFlow.collectAsState(
        initial = locationEngine.routeState.value.let {
            RouteHeaderSnap(it.destinationLabel, it.alternatives, it.selectedIndex, it.activeRoute, it.isOfflineRoute)
        },
    )
    val alertSnap by alertCoarseFlow.collectAsState(
        initial = locationEngine.alertState.value.let {
            AlertCoarseSnap(it.isApproaching, if (it.isApproaching) (it.nearestCamera ?: it.displayCamera)?.id else null)
        },
    )
    val hasGpsFix by hasGpsFixFlow.collectAsState(initial = locationEngine.telemetry.value.coordinate != null)

    val isUz = remember(appState.language) { resolveIsUz(appState.language) }
    val mapMode = when {
        routePhase == NavigationFlow.Phase.GUIDING -> MapMode.NAVIGATING
        isTripActive -> MapMode.DRIVING
        else -> MapMode.IDLE
    }

    // --- Локальное состояние UI-элементов ---
    var activeSheet by remember { mutableStateOf<MapSheet?>(null) }
    var isTripMenuExpanded by remember { mutableStateOf(false) }
    var isReportPickerOpen by remember { mutableStateOf(false) }
    var isAddingCustomCamera by remember { mutableStateOf(false) }
    var dismissedBanners by remember { mutableStateOf(emptySet<MapTopQueue.Item>()) }
    var dismissedRouteError by remember { mutableStateOf<String?>(null) }
    var dismissedFinishedTripId by remember {
        mutableStateOf(locationEngine.tripState.value.lastFinishedTrip?.id)
    }
    var permissionCheckTick by remember { mutableIntStateOf(0) }

    val isPickingPlaceLatest by rememberUpdatedState(isPickingPlace)
    val isPickingActive = isPickingPlace || isAddingCustomCamera

    // Закрываем меню поездки при выходе из поездки
    LaunchedEffect(isTripActive) {
        if (!isTripActive) {
            isTripMenuExpanded = false
            isReportPickerOpen = false
        }
    }

    // Сброс скрытия ошибки маршрута при появлении новой
    LaunchedEffect(routeError) {
        if (routeError == null) dismissedRouteError = null
    }

    // Проверка разрешений геолокации на каждый ON_RESUME
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissionCheckTick++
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

    // --- Фильтрация камер и расчёт камер/пробок вдоль маршрута (Dispatchers.Default) ---
    val filteredCameras = remember(allCameras, appState.cameraFilter) {
        filterCamerasForMap(allCameras, appState.cameraFilter)
    }
    var routeCameraCounts by remember { mutableStateOf<List<Int>>(emptyList()) }
    var selectedRouteCameras by remember { mutableStateOf<List<RouteCameraEntry>>(emptyList()) }
    var routeTrafficEdges by remember { mutableStateOf<List<TrafficEdge>>(emptyList()) }

    LaunchedEffect(routeHeader.alternatives, routeHeader.selectedIndex, filteredCameras) {
        if (routeHeader.alternatives.isEmpty()) {
            routeCameraCounts = emptyList()
            selectedRouteCameras = emptyList()
            return@LaunchedEffect
        }
        val (counts, selectedList) = withContext(Dispatchers.Default) {
            val allLists = routeHeader.alternatives.map { opt -> findCamerasAlongRoute(opt, filteredCameras) }
            val sel = allLists.getOrElse(routeHeader.selectedIndex) { emptyList() }
            allLists.map { it.size } to sel
        }
        routeCameraCounts = counts
        selectedRouteCameras = selectedList
    }

    LaunchedEffect(routeHeader.activeRoute?.id, trafficSnapshot, appState.trafficLayerEnabled) {
        val active = routeHeader.activeRoute
        val snap = trafficSnapshot
        if (active == null || snap == null || !appState.trafficLayerEnabled) {
            routeTrafficEdges = emptyList()
            return@LaunchedEffect
        }
        routeTrafficEdges = withContext(Dispatchers.Default) {
            findTrafficEdgesAlongRoute(active, snap)
        }
    }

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

    // 2. Потолок FPS рендерера по тепловому и батарейному состоянию
    LaunchedEffect(deviceHealth.isOverheated, deviceHealth.isSavingBattery, isTripActive) {
        val fpsMode = when {
            deviceHealth.isOverheated -> MapFpsMode.THERMAL
            deviceHealth.isSavingBattery -> MapFpsMode.ECO
            isTripActive -> MapFpsMode.FULL
            else -> MapFpsMode.CRUISE
        }
        mapController.setFpsMode(fpsMode)
    }

    // 3. Стиль курсора автомобиля
    LaunchedEffect(appState.cursorStyle) {
        mapController.setCursorStyle(appState.cursorStyle.toMapCursorStyle())
    }

    // 4. Камеры и зона фиксации активной камеры
    LaunchedEffect(filteredCameras, alertSnap.alertCameraId, selectedRouteCameras) {
        val pathIds = selectedRouteCameras.mapTo(HashSet(selectedRouteCameras.size)) { it.camera.id }
        mapController.setCameras(
            cameras = filteredCameras,
            alertCameraId = alertSnap.alertCameraId,
            pathCameraIds = pathIds,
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

    // 6. Пер-тиковое линейное слежение за GPS (БЕЗ рекомпозиции MapScreen!)
    LaunchedEffect(locationEngine, mapController) {
        locationEngine.telemetry.collect { tel ->
            val pt = tel.snappedCoordinate ?: tel.coordinate ?: return@collect
            val acc = tel.accuracyMeters.takeIf { it.isFinite() } ?: 0.0
            val tripActiveNow = locationEngine.tripState.value.isActive
            val routeNow = locationEngine.routeState.value
            val curSettings = settings.current
            val healthNow = locationEngine.deviceHealth.value
            if (mapController.isFollowing.value && !isPickingPlaceLatest && !isAddingCustomCamera) {
                mapController.followLocation(
                    point = pt,
                    bearingDeg = tel.course,
                    speedKmh = tel.speedKmh,
                    maneuverDistanceMeters = routeNow.distanceToManeuverMeters.takeIf { it.isFinite() },
                    pitchAllowed = tripActiveNow && healthNow.pitchAllowed && curSettings.drive3DEnabled && curSettings.tilt3DEnabled,
                    northUp = !tripActiveNow,
                    accuracyMeters = acc,
                )
            } else {
                mapController.setUserPosition(
                    point = pt,
                    bearingDeg = tel.course,
                    accuracyMeters = acc,
                )
            }
        }
    }

    // 7. Пер-тиковое обновление активного маршрута, альтернатив и пина цели
    LaunchedEffect(locationEngine, mapController, routeTrafficEdges) {
        locationEngine.routeState.collect { route ->
            mapController.setDestination(route.destination)
            val active = route.activeRoute
            if (active != null && active.points.size >= 2) {
                mapController.setActiveRoute(
                    coords = active.points,
                    progressMeters = route.routeAlongMeters,
                    maneuverAlongMeters = route.nextManeuver?.distanceAlongMeters,
                    routeTrafficEdges = routeTrafficEdges,
                )
            } else {
                mapController.clearRoute()
            }
            if (route.phase == NavigationFlow.Phase.CHOOSING && route.alternatives.size > 1) {
                val alts = route.alternatives.mapIndexedNotNull { idx, opt ->
                    if (idx == route.selectedIndex || opt.points.size < 2) null
                    else AlternativeRoute(id = idx, coordinates = opt.points)
                }
                mapController.setAlternativeRoutes(alts)
            } else {
                mapController.setAlternativeRoutes(emptyList())
            }
        }
    }

    // 8. Автофокус превью при выборе маршрута и возврат слежения при старте ведения
    LaunchedEffect(routePhase, routeHeader.activeRoute?.id, routeHeader.alternatives.size) {
        when (routePhase) {
            NavigationFlow.Phase.CHOOSING -> {
                val pts = routeHeader.activeRoute?.points.orEmpty()
                if (pts.size >= 2) {
                    mapController.fitBounds(pts)
                }
            }
            NavigationFlow.Phase.GUIDING -> {
                mapController.setFollowing(true)
            }
            NavigationFlow.Phase.FREE -> Unit
        }
    }

    // --- Приоритетный верхний статус-баннер через MapTopQueue ---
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
    ) {
        val wanted = buildSet {
            if (!hasLocationPermission) add(MapTopQueue.Item.ACCESS)
            if (camerasLoaded && allCameras.isEmpty()) add(MapTopQueue.Item.CAMERAS_FAILED)
            if (!isOnline && MapTopQueue.Item.OFFLINE !in dismissedBanners) add(MapTopQueue.Item.OFFLINE)
            if (tileServerDown && MapTopQueue.Item.SERVER_DOWN !in dismissedBanners) add(MapTopQueue.Item.SERVER_DOWN)
            if (weatherHazardBanner != null && MapTopQueue.Item.ICE_TODAY !in dismissedBanners) add(MapTopQueue.Item.ICE_TODAY)
            if (deviceHealth.isOverheated && MapTopQueue.Item.OVERHEATED !in dismissedBanners) add(MapTopQueue.Item.OVERHEATED)
            if (deviceHealth.isSavingBattery && MapTopQueue.Item.SAVING_BATTERY !in dismissedBanners) add(MapTopQueue.Item.SAVING_BATTERY)
        }
        MapTopQueue.pick(wanted, inTrip = isTripActive)
    }

    // --- Приоритетная карточка RoadPrompt над нижним доком ---
    val freshFinishedTrip = lastFinishedTrip?.takeIf { !isTripActive && it.id != dismissedFinishedTripId }
    val promptOutcome = remember(
        canUndoLastReport,
        hasArrived,
        freshFinishedTrip?.id,
        alertSnap.isApproaching,
        isPickingActive,
        isReportPickerOpen,
        isTripActive,
    ) {
        val candidates = buildList {
            if (canUndoLastReport) {
                add(RoadPromptPolicy.Candidate(RoadPromptPolicy.Kind.OWN_TOUCH, "undo_report"))
            }
            if (hasArrived) {
                add(RoadPromptPolicy.Candidate(RoadPromptPolicy.Kind.NEW_CAMERAS, "arrival"))
            }
            if (freshFinishedTrip != null) {
                add(RoadPromptPolicy.Candidate(RoadPromptPolicy.Kind.CORRIDOR, "trip_end"))
            }
        }
        RoadPromptPolicy.decide(
            candidates = candidates,
            covered = alertSnap.isApproaching || isPickingActive || isReportPickerOpen,
            standing = !isTripActive,
        )
    }

    val initialCenter = remember {
        locationEngine.telemetry.value.coordinate ?: AppConfig.MAP_FALLBACK_CENTER
    }
    val effectiveMuted = if (isTripActive) isMutedThisTrip else !appState.soundEnabled

    // ==================== Компоновка экрана ====================

    Box(modifier = Modifier.fillMaxSize()) {
        // 1. Полноэкранная живая карта MapLibre
        RadarMapView(
            controller = mapController,
            modifier = Modifier.fillMaxSize(),
            tileReleaseStore = tileReleaseStore,
            initialCenter = initialCenter,
            initialZoom = MapScreenConst.INITIAL_MAP_ZOOM,
            isDark = isDark,
            drive3d = appState.drive3DEnabled && deviceHealth.pitchAllowed,
            showCompassRing = isTripActive && appState.drive3DEnabled && !isPickingActive,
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
                        if (isTripMenuExpanded) isTripMenuExpanded = false
                    }
                }
            },
            onLongPress = { point ->
                if (!isPickingActive) {
                    activeSheet = MapSheet.MapPoint(point)
                }
            },
            onUserGesture = {
                if (isTripMenuExpanded) isTripMenuExpanded = false
            },
        )

        // 2. Верхний слой HUD: манёвр / спидометр + статус-баннер + индикатор пассажира
        if (!isPickingActive) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (alertSnap.isApproaching && routePhase == NavigationFlow.Phase.CHOOSING) {
                    // В режиме выбора маршрута карточка тревоги сверху — снизу остаётся RoutePanel
                    ApproachAlertOverlay(
                        locationEngine = locationEngine,
                        speedLimitsEnabled = appState.speedLimitsEnabled,
                        isTripActive = isTripActive,
                        isMutedThisTrip = isMutedThisTrip,
                        isUz = isUz,
                        onDismiss = { camId -> locationEngine.dismissApproachAlert(camId) },
                        onMuteTrip = { locationEngine.toggleMuteThisTrip() },
                    )
                } else {
                    when (mapMode) {
                        MapMode.NAVIGATING -> {
                            ManeuverBannerLeaf(
                                locationEngine = locationEngine,
                                isUz = isUz,
                            )
                            TripCameraChipLeaf(
                                locationEngine = locationEngine,
                                isUz = isUz,
                                onTapCamera = { cam -> activeSheet = MapSheet.CameraDetail(cam) },
                            )
                        }
                        MapMode.DRIVING -> {
                            SpeedHudLeaf(
                                locationEngine = locationEngine,
                                showNextCamera = appState.showNextCameraInPanel,
                                speedLimitsEnabled = appState.speedLimitsEnabled,
                                isUz = isUz,
                                onTapCamera = { cam -> activeSheet = MapSheet.CameraDetail(cam) },
                            )
                        }
                        MapMode.IDLE -> Unit
                    }
                }

                // Единый приоритетный статус-баннер (MapTopQueue)
                if (topBannerItem != null) {
                    MapStatusBanner(
                        item = topBannerItem,
                        weatherText = weatherHazardBanner,
                        isUz = isUz,
                        onOpenAppSettings = {
                            runCatching {
                                val intent = Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", context.packageName, null),
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                context.startActivity(intent)
                            }
                        },
                        onDismiss = { dismissedBanners = dismissedBanners + topBannerItem },
                    )
                }

                // Индикатор построения маршрута / ошибка маршрутизации
                if (isBuildingRoute) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colors.surface,
                        border = BorderStroke(1.dp, colors.hairline),
                        shadowElevation = 3.dp,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = colors.accent,
                            )
                            Text(
                                text = if (isUz) "Yoʻnalish tuzilmoqda…" else "Строим маршрут…",
                                style = RadarTypography.bodyMedium,
                                color = colors.textPrimary,
                            )
                        }
                    }
                } else if (routeError != null && routeError != dismissedRouteError) {
                    StatusBanner(
                        text = routeError!!,
                        accentColor = colors.danger,
                        onDismiss = { dismissedRouteError = routeError },
                    )
                }

                // Постоянный индикатор режима пассажира
                if (isPassengerMode) {
                    Surface(
                        onClick = { locationEngine.setPassengerMode(false) },
                        modifier = Modifier.defaultMinSize(minHeight = 40.dp),
                        shape = RoundedCornerShape(14.dp),
                        color = colors.surface,
                        border = BorderStroke(1.dp, colors.accent),
                        shadowElevation = 3.dp,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = if (isUz) "Yoʻlovchi rejimi" else "Режим пассажира",
                                style = RadarTypography.bodyMedium,
                                color = colors.textPrimary,
                            )
                            Text(
                                text = if (isUz) "Oʻchirish" else "Отключить",
                                style = RadarTypography.caption,
                                fontWeight = FontWeight.Bold,
                                color = colors.accent,
                            )
                        }
                    }
                }
            }
        }

        // 3. Правая колонка управления картой (48dp тач-таргеты)
        if (!isPickingActive) {
            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 12.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Слои карты
                CircleActionButton(
                    onClick = { activeSheet = MapSheet.Layers },
                ) {
                    LayersIcon(tint = colors.textPrimary)
                }

                // Звук / Без звука
                CircleActionButton(
                    onClick = {
                        if (isTripActive) {
                            locationEngine.toggleMuteThisTrip()
                        } else {
                            scope.launch { settings.setSoundEnabled(!appState.soundEnabled) }
                        }
                    },
                    containerColor = if (effectiveMuted) colors.danger.copy(alpha = 0.16f) else colors.surface,
                ) {
                    SoundIcon(
                        muted = effectiveMuted,
                        tint = if (effectiveMuted) colors.danger else colors.textPrimary,
                    )
                }

                // Список ближайших камер
                CircleActionButton(
                    onClick = { activeSheet = MapSheet.NearbyCameras },
                ) {
                    RadarGlyphIcon(glyph = "camera", tint = colors.textPrimary, size = 22.dp)
                }

                // Возврат слежения за машиной (показывается, когда камера отвязана)
                AnimatedVisibility(
                    visible = !isFollowing,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    CircleActionButton(
                        onClick = {
                            val tel = locationEngine.telemetry.value
                            val pt = tel.snappedCoordinate ?: tel.coordinate ?: AppConfig.MAP_FALLBACK_CENTER
                            mapController.recenter(
                                point = pt,
                                bearingDeg = if (isTripActive && tel.course >= 0.0) tel.course else 0.0,
                                zoom = if (isTripActive) MapScreenConst.RECENTER_DRIVE_ZOOM else MapScreenConst.RECENTER_IDLE_ZOOM,
                                pitchDeg = if (isTripActive && appState.drive3DEnabled && deviceHealth.pitchAllowed) {
                                    AppConfig.ENGINE_MAP_PITCH_DEGREES * 0.75
                                } else {
                                    0.0
                                },
                            )
                        },
                        containerColor = colors.accentFill,
                        contentColor = Color.White,
                    ) {
                        RecenterIcon(tint = Color.White)
                    }
                }

                // Кнопки масштаба +/- (если включены в настройках)
                if (appState.showZoomButtons) {
                    CircleActionButton(onClick = { mapController.zoomIn() }) {
                        Text("+", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = colors.textPrimary)
                    }
                    CircleActionButton(onClick = { mapController.zoomOut() }) {
                        Text("−", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = colors.textPrimary)
                    }
                }

                // В поездке: красная быстрая кнопка «Радар!» (56dp)
                if (isTripActive) {
                    Spacer(Modifier.height(4.dp))
                    Surface(
                        onClick = {
                            if (isReportPickerOpen) {
                                isReportPickerOpen = false
                                locationEngine.reportMobileCamera("tripod")
                            } else {
                                isTripMenuExpanded = false
                                isReportPickerOpen = true
                            }
                        },
                        modifier = Modifier.size(56.dp),
                        shape = RoundedCornerShape(18.dp),
                        color = colors.danger,
                        shadowElevation = 6.dp,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.padding(4.dp),
                        ) {
                            RadarGlyphIcon(glyph = "tripod", tint = Color.White, size = 22.dp)
                            Text(
                                text = if (isUz) "Radar!" else "Радар!",
                                style = RadarTypography.caption.copy(fontSize = 10.sp),
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Clip,
                            )
                        }
                    }
                }
            }
        }

        // 4. Нижняя зона: тревога приближения / выбор типа отметки / RoadPrompt / нижний док
        if (!isPickingActive) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Полноширинная тёмная карточка приближения к камере
                if (alertSnap.isApproaching && routePhase != NavigationFlow.Phase.CHOOSING) {
                    ApproachAlertOverlay(
                        locationEngine = locationEngine,
                        speedLimitsEnabled = appState.speedLimitsEnabled,
                        isTripActive = isTripActive,
                        isMutedThisTrip = isMutedThisTrip,
                        isUz = isUz,
                        onDismiss = { camId -> locationEngine.dismissApproachAlert(camId) },
                        onMuteTrip = { locationEngine.toggleMuteThisTrip() },
                    )
                }

                // Быстрый выбор типа отметки «Радар!» (3 с авто-отправка треноги)
                AnimatedVisibility(
                    visible = isReportPickerOpen,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    ReportRadarPromptSheet(
                        isUz = isUz,
                        onSubmitType = { type ->
                            isReportPickerOpen = false
                            locationEngine.reportMobileCamera(type)
                        },
                        onCancel = { isReportPickerOpen = false },
                    )
                }

                // Приоритетная карточка RoadPrompt (8с Undo / ArrivalCard / TripEndCard)
                when (promptOutcome.shown?.id) {
                    "undo_report" -> {
                        UndoReportCard(
                            isUz = isUz,
                            onUndo = { locationEngine.undoLastReport() },
                        )
                    }
                    "arrival" -> {
                        ArrivalCard(
                            destinationLabel = routeHeader.destinationLabel,
                            isTripActive = isTripActive,
                            isUz = isUz,
                            onFinishRoute = { locationEngine.clearRoute() },
                            onStopTrip = { locationEngine.stopTrip(NavigationFlow.TripEnd.MANUAL) },
                        )
                    }
                    "trip_end" -> {
                        if (freshFinishedTrip != null) {
                            TripEndCard(
                                trip = freshFinishedTrip,
                                isUz = isUz,
                                onOpenDetail = {
                                    dismissedFinishedTripId = freshFinishedTrip.id
                                    onOpenTripDetail(freshFinishedTrip.id)
                                },
                                onDismiss = { dismissedFinishedTripId = freshFinishedTrip.id },
                            )
                        }
                    }
                }

                // Основная нижняя панель по режиму экрана
                when {
                    isTripActive -> {
                        TripLiveBarLeaf(
                            locationEngine = locationEngine,
                            speedLimitsEnabled = appState.speedLimitsEnabled,
                            routeCameraCount = selectedRouteCameras.size,
                            isMenuExpanded = isTripMenuExpanded,
                            isUz = isUz,
                            onToggleMenu = { isTripMenuExpanded = !isTripMenuExpanded },
                            onStopTrip = { locationEngine.stopTrip(NavigationFlow.TripEnd.MANUAL) },
                            onPassengerMode = { locationEngine.setPassengerMode(true) },
                            onAddCamera = {
                                mapController.setFollowing(false)
                                isAddingCustomCamera = true
                            },
                            onOpenSearch = onOpenSearch,
                            onOpenRouteCameras = { activeSheet = MapSheet.RouteCameras },
                            onClearRoute = { locationEngine.clearRoute() },
                            onToggleMute = { locationEngine.toggleMuteThisTrip() },
                        )
                    }
                    routePhase == NavigationFlow.Phase.CHOOSING -> {
                        RoutePanel(
                            destinationLabel = routeHeader.destinationLabel,
                            alternatives = routeHeader.alternatives,
                            selectedIndex = routeHeader.selectedIndex,
                            cameraCounts = routeCameraCounts,
                            isOffline = routeHeader.isOfflineRoute,
                            isUz = isUz,
                            onSelectAlternative = { idx -> locationEngine.selectAlternative(idx) },
                            onOpenRouteCameras = { activeSheet = MapSheet.RouteCameras },
                            onCancel = { locationEngine.clearRoute() },
                            onStartGuidance = { locationEngine.startGuidance() },
                        )
                    }
                    else -> {
                        IdleDock(
                            homePlace = appState.homePlace,
                            workPlace = appState.workPlace,
                            parkedCar = parkedCar,
                            userPosition = locationEngine.telemetry.value.coordinate,
                            isUz = isUz,
                            onSearch = onOpenSearch,
                            onRouteToPlace = { coord, label ->
                                locationEngine.buildRoute(coord, label = label)
                            },
                            onFocusParkedCar = { car ->
                                mapController.setFollowing(false)
                                mapController.moveTo(car.coordinate, zoom = MapScreenConst.FOCUS_CAMERA_ZOOM)
                                locationEngine.buildRoute(
                                    car.coordinate,
                                    label = car.address ?: if (isUz) "Mashina" else "Припаркованная машина",
                                )
                            },
                            onClearParkedCar = {
                                scope.launch { tripStore.setParkedCar(null) }
                            },
                            onStartTrip = { locationEngine.startTrip(manual = true) },
                            onOpenItogi = onOpenItogi,
                            onOpenFines = onOpenFines,
                            onOpenSettings = onOpenSettings,
                        )
                    }
                }
            }
        }

        // 5. Режим прицела выбора точки / добавления своей камеры
        if (isPickingActive) {
            AddPointCrosshairOverlay(
                mapController = mapController,
                isCustomCamera = isAddingCustomCamera,
                isUz = isUz,
                onConfirmPlace = { point ->
                    onPickedPlace?.invoke(point)
                },
                onConfirmCamera = { point, camType ->
                    isAddingCustomCamera = false
                    scope.launch {
                        cameraStore.addCustomCamera(
                            Camera(
                                id = -1,
                                region = "",
                                city = "",
                                location = if (isUz) "Mening kameram" else "Моя камера",
                                lat = point.lat,
                                lon = point.lon,
                                type = camType.sourceString,
                            ),
                        )
                    }
                },
                onCancel = {
                    if (isAddingCustomCamera) {
                        isAddingCustomCamera = false
                    } else {
                        onCancelPickPlace?.invoke()
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding(),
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
                onRouteHere = { cam ->
                    locationEngine.buildRoute(
                        cam.coordinate,
                        label = cam.displayTitle.ifBlank {
                            RadarFormatting.cameraTypeTitle(
                                cam.kind,
                                if (isUz) "uz" else "ru",
                            )
                        },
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
            val origin = locationEngine.telemetry.value.coordinate
                ?: mapController.cameraPosition.value.center
            NearbyCamerasSheet(
                cameras = filteredCameras,
                origin = origin,
                isUz = isUz,
                onSelectCamera = { cam ->
                    mapController.setFollowing(false)
                    mapController.moveTo(cam.coordinate, zoom = MapScreenConst.FOCUS_CAMERA_ZOOM)
                    activeSheet = MapSheet.CameraDetail(cam)
                },
                onDismiss = { activeSheet = null },
            )
        }

        MapSheet.RouteCameras -> {
            RouteCamerasSheet(
                entries = selectedRouteCameras,
                currentAlongMeters = locationEngine.routeState.value.routeAlongMeters,
                isUz = isUz,
                onSelectCamera = { cam ->
                    mapController.setFollowing(false)
                    mapController.moveTo(cam.coordinate, zoom = MapScreenConst.FOCUS_CAMERA_ZOOM)
                    activeSheet = MapSheet.CameraDetail(cam)
                },
                onDismiss = { activeSheet = null },
            )
        }

        MapSheet.Layers -> {
            MapLayersSheet(
                appState = appState,
                isUz = isUz,
                onToggleTraffic = { v -> scope.launch { settings.setTrafficLayerEnabled(v) } },
                onTogglePlaces = { v -> scope.launch { settings.setPlacesLayerEnabled(v) } },
                onToggleBuildings3d = { v -> scope.launch { settings.setBuildingsLayerEnabled(v) } },
                onToggleDrive3d = { v -> scope.launch { settings.setDrive3DEnabled(v) } },
                onSelectCameraFilter = { f -> scope.launch { settings.setCameraFilter(f) } },
                onSelectAppearance = { a -> scope.launch { settings.setMapAppearance(a) } },
                onOpenTrafficLegend = { activeSheet = MapSheet.TrafficLegend },
                onDismiss = { activeSheet = null },
            )
        }

        MapSheet.TrafficLegend -> {
            TrafficLegendSheet(
                isDark = isDark,
                isUz = isUz,
                onDismiss = { activeSheet = null },
            )
        }

        is MapSheet.MapPoint -> {
            MapPointSheet(
                point = sheet.point,
                userPosition = locationEngine.telemetry.value.coordinate,
                isUz = isUz,
                onRouteHere = { pt ->
                    val label = String.format(Locale.US, "%.4f, %.4f", pt.lat, pt.lon)
                    locationEngine.buildRoute(pt, label = label)
                },
                onAddCustomCamera = { pt ->
                    mapController.setFollowing(false)
                    mapController.moveTo(pt, zoom = MapScreenConst.FOCUS_POINT_ZOOM)
                    isAddingCustomCamera = true
                },
                onSaveHome = { pt ->
                    scope.launch {
                        settings.setPlaceSlot(
                            PlaceSlot.HOME,
                            SavedPlace(
                                id = UUID.randomUUID().toString(),
                                name = if (isUz) "Uy" else "Дом",
                                subtitle = String.format(Locale.US, "%.4f, %.4f", pt.lat, pt.lon),
                                lat = pt.lat,
                                lon = pt.lon,
                            ),
                        )
                    }
                },
                onSaveWork = { pt ->
                    scope.launch {
                        settings.setPlaceSlot(
                            PlaceSlot.WORK,
                            SavedPlace(
                                id = UUID.randomUUID().toString(),
                                name = if (isUz) "Ish" else "Работа",
                                subtitle = String.format(Locale.US, "%.4f, %.4f", pt.lat, pt.lon),
                                lat = pt.lat,
                                lon = pt.lon,
                            ),
                        )
                    }
                },
                onDismiss = { activeSheet = null },
            )
        }

        null -> Unit
    }
}

// ==================== Приоритетный статус-баннер и чистые помощники ====================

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
            accentColor = colors.danger,
            actionLabel = if (isUz) "Sozlama" else "Настройки",
            onAction = onOpenAppSettings,
        )
        MapTopQueue.Item.CAMERAS_FAILED -> StatusBanner(
            text = if (isUz) "Kameralar bazasi yuklanmadi" else "База камер не загрузилась",
            accentColor = colors.danger,
        )
        MapTopQueue.Item.OFFLINE -> StatusBanner(
            text = if (isUz) "Internet yoʻq · oflayn rejim" else "Нет сети · работаем оффлайн",
            accentColor = colors.alertSurface,
            onDismiss = onDismiss,
        )
        MapTopQueue.Item.SERVER_DOWN -> StatusBanner(
            text = if (isUz) "Xarita serveri vaqtincha mavjud emas" else "Сервер карты временно недоступен",
            accentColor = colors.warning,
            onDismiss = onDismiss,
        )
        MapTopQueue.Item.ICE_TODAY -> StatusBanner(
            text = weatherText ?: if (isUz) "Yoʻllarda ob-havo ogohlantirishi" else "Опасная погода на дорогах",
            accentColor = colors.weatherCold,
            onDismiss = onDismiss,
        )
        MapTopQueue.Item.OVERHEATED -> StatusBanner(
            text = if (isUz) "Telefon qizidi · xarita soddalashtirildi" else "Телефон нагрелся · карта упрощена",
            accentColor = colors.warning,
            onDismiss = onDismiss,
        )
        MapTopQueue.Item.SAVING_BATTERY -> StatusBanner(
            text = if (isUz) "Quvvat tejalmoqda · ovozli xabarlar ishlaydi" else "Экономия заряда · голос о камерах работает",
            accentColor = colors.alertSurface,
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

private fun findCamerasAlongRoute(route: RouteOption, cameras: List<Camera>): List<RouteCameraEntry> {
    val pts = route.points
    if (pts.size < 2 || cameras.isEmpty()) return emptyList()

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
    val pad = MapScreenConst.ROUTE_BBOX_PAD_DEGREES
    val line = RouteCut.Line(pts)
    val out = ArrayList<RouteCameraEntry>()

    for (cam in cameras) {
        if (cam.lat < minLat - pad || cam.lat > maxLat + pad || cam.lon < minLon - pad || cam.lon > maxLon + pad) {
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

private fun findTrafficEdgesAlongRoute(route: RouteOption, snapshot: TrafficSnapshot): List<TrafficEdge> {
    val pts = route.points
    if (pts.size < 2 || snapshot.edges.isEmpty()) return emptyList()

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
    val pad = MapScreenConst.ROUTE_BBOX_PAD_DEGREES
    val line = RouteCut.Line(pts)
    val out = ArrayList<TrafficEdge>()

    for (edge in snapshot.edges) {
        if (edge.level < 1) continue
        val midLat = (edge.lat1 + edge.lat2) * 0.5
        val midLon = (edge.lon1 + edge.lon2) * 0.5
        if (midLat < minLat - pad || midLat > maxLat + pad || midLon < minLon - pad || midLon > maxLon + pad) {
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

private fun activeWeatherHazardBanner(
    weatherToday: WeatherTodayFeed?,
    roadWeather: RoadWeatherFeed?,
    near: GeoPoint,
    nowSec: Long,
    isUz: Boolean,
): String? {
    val lookaheadEnd = nowSec + MapScreenConst.WEATHER_LOOKAHEAD_SECONDS

    // 1. Проверяем городскую погоду дня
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

    // 2. Проверяем погоду на перевалах / трассах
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
