package uz.radarmap

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import uz.radarmap.audio.AlertPlayer
import uz.radarmap.audio.VoicePackManager
import uz.radarmap.auto.CarSessionBridge
import uz.radarmap.data.AppSettings
import uz.radarmap.data.CameraStore
import uz.radarmap.data.FineStore
import uz.radarmap.data.SecretStore
import uz.radarmap.data.Storage
import uz.radarmap.data.TripStore
import uz.radarmap.data.UserPlacesAndCarStore
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.DestinationGuess
import uz.radarmap.domain.FamilyRecipient
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.NavigationFlow
import uz.radarmap.domain.PerformanceMode
import uz.radarmap.domain.SyncPlan
import uz.radarmap.location.LocationEngine
import uz.radarmap.map.EngineModernStyle
import uz.radarmap.map.EngineTileGuard
import uz.radarmap.network.ApiClient
import uz.radarmap.network.CngService
import uz.radarmap.network.HotspotService
import uz.radarmap.network.LaneOverlaySyncService
import uz.radarmap.network.MobileCameraService
import uz.radarmap.network.NetScheduler
import uz.radarmap.network.NetworkMonitor
import uz.radarmap.network.OfflineRegionService
import uz.radarmap.network.OfflineRouteSyncService
import uz.radarmap.network.RemoteConfigService
import uz.radarmap.network.RemoteSyncService
import uz.radarmap.network.RouteClient
import uz.radarmap.network.SearchIndexStore
import uz.radarmap.network.SpeedLimitSyncService
import uz.radarmap.network.TelemetryAndShareService
import uz.radarmap.network.TileReleaseStore
import uz.radarmap.network.TrafficService
import uz.radarmap.network.WeatherService
import java.util.UUID

/**
 * Единый композиционный корень RadarMap Android (зеркало `Wiring.swift`).
 * Конструирует все сервисы, устанавливает Ed25519/SHA-256 сторож тайлов ДО MapView
 * и запускает единый планировщик сети (`NetScheduler`).
 */
class AppEnvironment(context: Context) {
    val appContext: Context = context.applicationContext
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // --- Базовые хранилища ---
    val storage = Storage(appContext)
    val secretStore = SecretStore(appContext)
    val settings = AppSettings(appContext, appScope)
    val cameraStore = CameraStore(appContext, storage)
    val tripStore = TripStore(appContext, appScope)
    val fineStore = FineStore(appContext, appScope)
    val userStore = UserPlacesAndCarStore(appContext, appScope)

    // --- Сеть и OTA-сервисы ---
    val apiClient = ApiClient(baseUrl = AppConfig.SYNC_BASE_URL)
    val networkMonitor = NetworkMonitor(appContext)
    val tileReleaseStore = TileReleaseStore(appContext, storage, apiClient)
    val remoteConfigService = RemoteConfigService(appContext, storage, apiClient)
    val remoteSyncService = RemoteSyncService(cameraStore, storage, apiClient)
    val mobileCameraService = MobileCameraService(cameraStore, storage, apiClient, appScope)
    val cngService = CngService(storage, apiClient)
    val trafficService = TrafficService(storage, apiClient)
    val weatherService = WeatherService(storage, apiClient)
    val hotspotService = HotspotService(appContext, storage, apiClient)
    val speedLimitService = SpeedLimitSyncService(appContext, storage, apiClient)
    val laneOverlayService = LaneOverlaySyncService(appContext, storage, apiClient)
    val offlineRouteService = OfflineRouteSyncService(appContext, storage, apiClient)
    val searchIndexStore = SearchIndexStore(appContext, apiClient)
    val offlineRegionService = OfflineRegionService(appContext, apiClient)
    val shareService = TelemetryAndShareService(storage, apiClient)

    val routeClient = RouteClient(
        offlineGraphProvider = { offlineRouteService.graph.value },
    )

    // --- Аудио и геолокация ---
    val voicePackManager = VoicePackManager(appContext)
    val alertPlayer = AlertPlayer(appContext, settings, voicePackManager, appScope)
    val locationEngine = LocationEngine(
        context = appContext,
        scope = appScope,
        cameraStore = cameraStore,
        speedLimitService = speedLimitService,
        trafficService = trafficService,
        routeClient = routeClient,
        tripStore = tripStore,
        settings = settings,
        alertPlayer = alertPlayer,
        mobileCameraService = mobileCameraService,
        cngService = cngService,
        laneOverlayService = laneOverlayService,
        shareService = shareService,
    )

    @Volatile
    var isForeground: Boolean = false

    val netScheduler = NetScheduler(
        scope = appScope,
        situationProvider = { buildSyncSituation() },
    )

    init {
        // КРИТИЧНО: регистрируем TileReleaseStore ДО любого MapView / MapSnapshotter / CarSurfaceRenderer;
        // сам MapLibre.getInstance + OkHttp-сторож лениво поднимаются при первом создании карты (EngineTileGuard.ensureInstalled).
        EngineTileGuard.registerStore(tileReleaseStore)
        mobileCameraService.isOnlineProvider = { networkMonitor.isOnline.value }
        mobileCameraService.isEnabledProvider = { remoteConfigService.config.value.areMobileReportsEnabled }
        mobileCameraService.onLiveMarksFaded = {
            locationEngine.refreshOngoingNotification()
        }
        networkMonitor.onBackOnline = {
            if (tileReleaseStore.health.isDown.value) {
                appScope.launch { tileReleaseStore.probeServerHealth() }
            }
            if (mobileCameraService.isQueueDue()) {
                appScope.launch { mobileCameraService.flushPending() }
            }
            netScheduler.triggerAsync(SyncPlan.Trigger.ONLINE)
        }
        networkMonitor.start()
        appScope.launch {
            tileReleaseStore.health.isDown.collectLatest { isDown ->
                if (!isDown) return@collectLatest
                while (isActive && tileReleaseStore.health.isDown.value) {
                    delay(TILE_HEALTH_PROBE_INTERVAL_MS)
                    if (tileReleaseStore.health.isDown.value) {
                        tileReleaseStore.probeServerHealth()
                    }
                }
            }
        }
        observeFamilySharing()
        appScope.launch {
            CarSessionBridge.isCarConnected.collect { connected ->
                locationEngine.setCarSessionConnected(connected)
            }
        }
        registerNetworkJobs()
        bootstrapAsync()
    }

    private data class FamilySyncSnap(
        val recipients: List<FamilyRecipient>,
        val home: GeoPoint?,
        val paused: Boolean,
        val headingHome: Boolean,
    )

    private fun observeFamilySharing() {
        appScope.launch {
            val tripAndRoute = combine(
                locationEngine.tripState.map { it.isActive }.distinctUntilChanged(),
                locationEngine.routeState.map { it.destination }.distinctUntilChanged(),
                remoteConfigService.config.map { it.isEtaShareEnabled }.distinctUntilChanged(),
            ) { isTripActive, routeDest, etaEnabled -> Triple(isTripActive, routeDest, etaEnabled) }

            val familyFlags = combine(
                userStore.familyRecipients,
                userStore.places,
                shareService.familyPausedThisTrip,
                shareService.isHeadingHome,
            ) { recipients, places, paused, headingHome ->
                val home = places.firstOrNull { it.kind == UserPlacesAndCarStore.KIND_HOME }?.coordinate
                    ?: settings.current.homePlace?.coordinate
                FamilySyncSnap(recipients, home, paused, headingHome)
            }

            combine(tripAndRoute, familyFlags) { (isTripActive, routeDest, etaEnabled), fam ->
                if (!isTripActive || !etaEnabled || fam.paused) {
                    false
                } else {
                    val goingHome = fam.headingHome ||
                        (fam.home != null && routeDest != null &&
                            GeoMath.fastDistance(fam.home, routeDest) <= AppConfig.PLACE_AT_RADIUS_METERS)
                    fam.recipients.any { it.enabled && (it.everyTrip || goingHome) }
                }
            }.distinctUntilChanged().collect { active ->
                shareService.setFamilySharingActive(active)
            }
        }
    }

    private fun bootstrapAsync() {
        appScope.launch {
            if (storage.get(Storage.Keys.INTERNAL_LINK_SECRET).isNullOrEmpty()) {
                storage.set(Storage.Keys.INTERNAL_LINK_SECRET, UUID.randomUUID().toString())
            }
            launch { EngineModernStyle.ensureSeedPmtilesExtracted(appContext) }
            launch { cameraStore.loadInitial() }
            // tripStore, fineStore и userStore уже запускают loadInitial() в своих init-блоках.
            launch { voicePackManager.loadPacks() }
            launch { remoteConfigService.loadCached() }
            launch {
                tileReleaseStore.loadCachedRoot()
                if (tileReleaseStore.release.value == null) {
                    tileReleaseStore.refreshRootIfDue()
                }
            }
            launch { speedLimitService.loadCached() }
            launch { laneOverlayService.loadCached() }
            launch { offlineRouteService.loadCached() }
            launch { hotspotService.loadCached() }
            launch { offlineRegionService.loadCatalog(forceRefresh = false) }
            launch { mobileCameraService.loadQueue() }
            netScheduler.start()
            netScheduler.triggerAsync(SyncPlan.Trigger.ACTIVATION)
        }
    }

    private fun registerNetworkJobs() {
        netScheduler.register(
            SyncPlan.Job.REMOTE_CONFIG,
            object : NetScheduler.JobHandler {
                override suspend fun run() = remoteConfigService.refreshIfDue()
            },
        )
        netScheduler.register(
            SyncPlan.Job.MOBILE,
            object : NetScheduler.JobHandler {
                override suspend fun run() = mobileCameraService.poll()
            },
        )
        netScheduler.register(
            SyncPlan.Job.REPORTS,
            object : NetScheduler.JobHandler {
                override fun isDue(): Boolean = mobileCameraService.isQueueDue()
                override suspend fun run(): Boolean = mobileCameraService.flushPending()
            },
        )
        netScheduler.register(
            SyncPlan.Job.CNG,
            object : NetScheduler.JobHandler {
                override suspend fun run() = cngService.poll()
            },
        )
        netScheduler.register(
            SyncPlan.Job.TRAFFIC,
            object : NetScheduler.JobHandler {
                override suspend fun run() = trafficService.refresh()
            },
        )
        netScheduler.register(
            SyncPlan.Job.ROAD_WEATHER,
            object : NetScheduler.JobHandler {
                override suspend fun run() = weatherService.refreshRoadWeather()
            },
        )
        netScheduler.register(
            SyncPlan.Job.WEATHER_TODAY,
            object : NetScheduler.JobHandler {
                override suspend fun run() = weatherService.refreshWeatherToday()
            },
        )
        netScheduler.register(
            SyncPlan.Job.CAMERA_DB,
            object : NetScheduler.JobHandler {
                override suspend fun run(): Boolean {
                    val ov = remoteSyncService.checkOverridesIfDue()
                    val db = remoteSyncService.checkDatabase()
                    val tiles = tileReleaseStore.refreshRootIfDue()
                    return ov && db && tiles
                }
            },
        )
        netScheduler.register(
            SyncPlan.Job.HOTSPOTS,
            object : NetScheduler.JobHandler {
                override suspend fun run() = hotspotService.refreshIfDue()
            },
        )
        netScheduler.register(
            SyncPlan.Job.SPEED_LIMITS,
            object : NetScheduler.JobHandler {
                override suspend fun run() = speedLimitService.refreshIfDue()
            },
        )
        netScheduler.register(
            SyncPlan.Job.LANE_OVERLAY,
            object : NetScheduler.JobHandler {
                override suspend fun run() = laneOverlayService.refreshIfDue()
            },
        )
        netScheduler.register(
            SyncPlan.Job.OFFLINE_GRAPH,
            object : NetScheduler.JobHandler {
                override suspend fun run() = offlineRouteService.refreshIfDue()
            },
        )
    }

    private fun buildSyncSituation(): SyncPlan.Situation {
        val tel = locationEngine.telemetry.value
        val trip = locationEngine.tripState.value
        val route = locationEngine.routeState.value
        val car = locationEngine.carLinkState.value
        val health = locationEngine.deviceHealth.value
        val cfg = remoteConfigService.config.value

        val disabled = buildSet {
            if (!cfg.isTrafficEnabled) add(SyncPlan.Job.TRAFFIC)
            if (cfg.features?.roadWeather == false) add(SyncPlan.Job.ROAD_WEATHER)
            if (cfg.features?.weatherToday == false) add(SyncPlan.Job.WEATHER_TODAY)
            if (cfg.features?.laneOverlay == false) add(SyncPlan.Job.LANE_OVERLAY)
            if (!cfg.isEtaShareEnabled) add(SyncPlan.Job.ETA_SHARE)
            if (!cfg.areMobileReportsEnabled) {
                add(SyncPlan.Job.MOBILE)
                add(SyncPlan.Job.REPORTS)
            }
        }
        val carLinked = car.isLinked || CarSessionBridge.isCarConnected.value
        val mode = when {
            trip.isActive -> SyncPlan.Mode.TRIP
            isForeground || carLinked -> SyncPlan.Mode.WATCHING
            else -> SyncPlan.Mode.IDLE
        }
        val thermal = when (health.performanceMode) {
            uz.radarmap.location.PerformanceMode.FULL -> PerformanceMode.FULL
            uz.radarmap.location.PerformanceMode.REDUCED -> PerformanceMode.REDUCED
            uz.radarmap.location.PerformanceMode.MINIMAL -> PerformanceMode.MINIMAL
        }
        return SyncPlan.Situation(
            nowEpochSec = System.currentTimeMillis() / 1000.0,
            mode = mode,
            isOnline = networkMonitor.isOnline.value,
            screenOn = isForeground,
            carConnected = carLinked,
            hasRoute = route.phase != NavigationFlow.Phase.FREE,
            speedKmh = tel.speedKmh,
            thermal = thermal,
            remotePollInterval = cfg.mobilePollInterval,
            remoteTrafficInterval = cfg.trafficPollInterval,
            disabled = disabled,
        )
    }

    fun onForegroundChanged(foreground: Boolean) {
        isForeground = foreground
        locationEngine.setAppForeground(foreground)
        if (foreground) {
            if (tileReleaseStore.health.isDown.value) {
                appScope.launch { tileReleaseStore.probeServerHealth() }
            }
            if (tileReleaseStore.release.value == null) {
                appScope.launch { tileReleaseStore.refreshRootIfDue() }
            }
        }
        netScheduler.triggerAsync(if (foreground) SyncPlan.Trigger.ACTIVATION else SyncPlan.Trigger.BACKGROUND)
    }

    /**
     * Точка посадки для догадки «Куда едем?» (`DestinationGuess.origin`):
     * единый расчёт для экрана карты телефона и Android Auto.
     */
    fun destinationGuessOrigin(
        seatedAt: GeoPoint? = null,
        connectedAtSec: Double? = null,
    ): GeoPoint? {
        val trip = locationEngine.tripState.value
        val tel = locationEngine.telemetry.value
        val current = tel.snappedCoordinate ?: tel.coordinate
        val prevTrip = tripStore.history.value.firstOrNull()
        val prevEnd = prevTrip?.endCoordinate ?: tripStore.parkedCar.value?.coordinate
        return DestinationGuess.origin(
            DestinationGuess.Boarding(
                isTripActive = trip.isActive,
                current = current,
                seatedAt = seatedAt,
                connectedAtSec = connectedAtSec,
                tripStartedAtSec = trip.startedAtSec,
                tripStart = locationEngine.tripStartCoordinate,
                lastStop = null,
                previousTripEnd = prevEnd,
            ),
        )
    }

    companion object {
        private const val TILE_HEALTH_PROBE_INTERVAL_MS: Long = 30_000L
    }
}
