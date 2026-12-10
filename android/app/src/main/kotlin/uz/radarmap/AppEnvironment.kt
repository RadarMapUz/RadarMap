package uz.radarmap

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import uz.radarmap.audio.AlertPlayer
import uz.radarmap.audio.VoicePackManager
import uz.radarmap.auto.CarSessionBridge
import uz.radarmap.data.AppSettings
import uz.radarmap.data.AppSettingsState
import uz.radarmap.data.CameraStore
import uz.radarmap.data.CrashReporter
import uz.radarmap.data.FineStore
import uz.radarmap.data.LocalAutoBackup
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
import uz.radarmap.location.NotificationController
import uz.radarmap.location.ReminderWorker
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
import uz.radarmap.widgets.RadarWidgets
import java.net.URLEncoder
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToLong

internal fun isFamilyPauseActive(
    pauseUntilEpochSec: Long?,
    nowEpochSec: Long = System.currentTimeMillis() / 1000L,
): Boolean = pauseUntilEpochSec != null && pauseUntilEpochSec > nowEpochSec

internal fun shouldShareFamilyEta(
    isTripActive: Boolean,
    etaEnabled: Boolean,
    pausedThisTrip: Boolean,
    pauseUntilEpochSec: Long?,
    nowEpochSec: Long,
    recipients: List<FamilyRecipient>,
    goingHome: Boolean,
): Boolean {
    if (!isTripActive || !etaEnabled || pausedThisTrip) return false
    if (isFamilyPauseActive(pauseUntilEpochSec, nowEpochSec)) return false
    return recipients.any { it.enabled && (it.everyTrip || goingHome) }
}

/**
 * Динамические ярлыки лаунчера с подписью `?t=<secret>` и динамическим `packageName`,
 * чтобы и `.debug`, и release открывались мгновенно без диалога внешней ссылки.
 */
internal object AppShortcuts {
    fun buildSignedShortcutUri(host: String, internalSecret: String?): String {
        val cleanHost = host.trim().lowercase()
        val secret = internalSecret?.trim()
        return if (!secret.isNullOrEmpty()) {
            "radarmap://$cleanHost?t=${URLEncoder.encode(secret, "UTF-8")}"
        } else {
            "radarmap://$cleanHost"
        }
    }

    fun publish(context: Context, secret: String, settings: AppSettingsState) {
        val appCtx = context.applicationContext
        val isUz = resolveIsUz(settings.language)
        val icon = IconCompat.createWithResource(appCtx, R.mipmap.ic_launcher)

        fun buildShortcut(
            id: String,
            host: String,
            shortLabel: String,
            longLabel: String,
        ): ShortcutInfoCompat {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(buildSignedShortcutUri(host, secret))).apply {
                setPackage(appCtx.packageName)
                setClass(appCtx, MainActivity::class.java)
            }
            return ShortcutInfoCompat.Builder(appCtx, id)
                .setShortLabel(shortLabel)
                .setLongLabel(longLabel)
                .setIcon(icon)
                .setIntent(intent)
                .build()
        }

        val homeName = settings.homePlace?.name?.trim()?.takeIf { it.isNotEmpty() }
        val workName = settings.workPlace?.name?.trim()?.takeIf { it.isNotEmpty() }

        val shortcuts = listOf(
            buildShortcut(
                id = "start_trip",
                host = "trip",
                shortLabel = if (isUz) "Safar" else "Поехать",
                longLabel = if (isUz) "Radar bilan safarni boshlash" else "Начать поездку с радаром",
            ),
            buildShortcut(
                id = "report_radar",
                host = "report",
                shortLabel = if (isUz) "Radar!" else "Радар!",
                longLabel = if (isUz) "Ko‘chma radarni belgilash" else "Отметить мобильный радар",
            ),
            buildShortcut(
                id = "go_home",
                host = "home",
                shortLabel = if (isUz) "Uyga" else "Домой",
                longLabel = if (homeName != null) {
                    if (isUz) "Uyga · $homeName" else "Домой · $homeName"
                } else {
                    if (isUz) "Uyga yo‘nalish" else "Маршрут домой"
                },
            ),
            buildShortcut(
                id = "go_work",
                host = "work",
                shortLabel = if (isUz) "Ishga" else "На работу",
                longLabel = if (workName != null) {
                    if (isUz) "Ishga · $workName" else "На работу · $workName"
                } else {
                    if (isUz) "Ishga yo‘nalish" else "Маршрут на работу"
                },
            ),
        )
        runCatching { ShortcutManagerCompat.setDynamicShortcuts(appCtx, shortcuts) }
    }
}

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

    private val familyPauseWindowActive = MutableStateFlow(false)
    private val sharedRecipientsThisTrip = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var sharedGoingHomeThisTrip: Boolean = false

    @Volatile
    private var lastEtaPushEpochSec: Double = 0.0

    val netScheduler = NetScheduler(
        scope = appScope,
        situationProvider = { buildSyncSituation() },
    )

    init {
        // КРИТИЧНО: регистрируем TileReleaseStore и провайдер сети ДО любого MapView / MapSnapshotter / CarSurfaceRenderer;
        // сам MapLibre.getInstance + OkHttp-сторож лениво поднимаются при первом создании карты (EngineTileGuard.ensureInstalled).
        EngineTileGuard.registerStore(tileReleaseStore)
        EngineTileGuard.setOnlineProvider { networkMonitor.isOnline.value }
        locationEngine.onTripEndedCallback = {
            RadarWidgets.refreshAll(appContext)
            triggerLocalAutoBackup()
        }
        // Немедленно поднимаем наблюдатель LocationEngine (идемпотентно), чтобы холодный старт
        // фоновых BroadcastReceiver / Services / Quick Settings сразу имел активного потребителя DrivingServiceBridge.
        locationEngine.startObserving()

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
            appScope.launch { maybeSendDailyUsageStat() }
            appScope.launch { maybeUploadPendingCrash() }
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
        observeSettingsForWidgetsAndShortcuts()
        observeTripsForAutoBackup()
        observeFamilySharing()
        appScope.launch {
            CarSessionBridge.isCarConnected.collect { connected ->
                locationEngine.setCarSessionConnected(connected)
            }
        }
        registerNetworkJobs()
        bootstrapAsync()
    }

    private fun observeSettingsForWidgetsAndShortcuts() {
        appScope.launch {
            settings.state
                .map { Triple(it.homePlace, it.workPlace, it.language) }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    RadarWidgets.refreshAll(appContext)
                    LocalAutoBackup.notifySystemBackup(appContext)
                    val secret = runCatching { storage.internalLinkSecret() }.getOrNull()
                    if (!secret.isNullOrBlank()) {
                        NotificationController.primeInternalSecret(secret)
                        AppShortcuts.publish(appContext, secret, settings.current)
                    }
                }
        }
    }

    private fun observeTripsForAutoBackup() {
        appScope.launch {
            tripStore.history
                .map { trips -> trips.size to trips.firstOrNull()?.endedAtEpochSec }
                .distinctUntilChanged()
                .collect { (count, _) ->
                    if (count > 0) {
                        triggerLocalAutoBackup()
                    }
                }
        }
    }

    fun triggerLocalAutoBackup() {
        appScope.launch(Dispatchers.IO) {
            val enabled = runCatching { settings.snapshot().autoLocalBackupEnabled }
                .getOrElse { settings.current.autoLocalBackupEnabled }
            val trips = tripStore.history.value
            val days = tripStore.days.value
            val customCams = cameraStore.cameras.value.filter { it.id < 0 }
            val hiddenIds = cameraStore.hiddenCameraIds()
            if (!LocalAutoBackup.shouldWriteAutoBackup(enabled, trips.size, days.size, customCams.size)) {
                LocalAutoBackup.notifySystemBackup(appContext)
                return@launch
            }
            val json = runCatching {
                tripStore.exportBackup(
                    appVersion = BuildConfig.VERSION_NAME,
                    customCameras = customCams,
                    hiddenIds = hiddenIds,
                )
            }.getOrNull() ?: return@launch
            LocalAutoBackup.saveSnapshot(
                context = appContext,
                jsonContent = json,
                storage = storage,
                tripCount = trips.size,
                dayCount = days.size,
                customCameraCount = customCams.size,
                enabled = enabled,
            )
        }
    }

    private data class FamilySyncSnap(
        val recipients: List<FamilyRecipient>,
        val home: GeoPoint?,
        val pausedThisTrip: Boolean,
        val headingHome: Boolean,
    )

    private data class FamilySharingEval(
        val isTripActive: Boolean,
        val active: Boolean,
        val home: GeoPoint?,
    )

    private suspend fun refreshFamilyPauseWindow(): Boolean {
        val pauseUntil = runCatching { storage.getOrDefault(KEY_FAMILY_PAUSE_UNTIL, 0L) }.getOrDefault(0L)
        val paused = isFamilyPauseActive(pauseUntil)
        familyPauseWindowActive.value = paused
        return paused
    }

    private fun observeFamilySharing() {
        appScope.launch {
            locationEngine.tripState
                .map { it.isActive }
                .distinctUntilChanged()
                .collectLatest { isActive ->
                    refreshFamilyPauseWindow()
                    if (!isActive) return@collectLatest
                    lastEtaPushEpochSec = 0.0
                    while (isActive && this.isActive) {
                        delay(FAMILY_PAUSE_POLL_INTERVAL_MS)
                        refreshFamilyPauseWindow()
                    }
                }
        }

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

            var wasTripActive = false
            var wasSharingActive = false

            combine(tripAndRoute, familyFlags, familyPauseWindowActive) { (isTripActive, routeDest, etaEnabled), fam, pauseWindowActive ->
                val goingHome = fam.headingHome ||
                    (fam.home != null && routeDest != null &&
                        GeoMath.fastDistance(fam.home, routeDest) <= AppConfig.PLACE_AT_RADIUS_METERS)
                val nowSec = System.currentTimeMillis() / 1000L
                val pauseUntilSynthetic = if (pauseWindowActive) nowSec + 60L else 0L
                val active = shouldShareFamilyEta(
                    isTripActive = isTripActive,
                    etaEnabled = etaEnabled,
                    pausedThisTrip = fam.pausedThisTrip,
                    pauseUntilEpochSec = pauseUntilSynthetic,
                    nowEpochSec = nowSec,
                    recipients = fam.recipients,
                    goingHome = goingHome,
                )
                FamilySharingEval(isTripActive = isTripActive, active = active, home = fam.home)
            }.distinctUntilChanged().collect { eval ->
                shareService.setFamilySharingActive(eval.active)

                if (!wasSharingActive && eval.active) {
                    lastEtaPushEpochSec = 0.0
                    netScheduler.triggerAsync(SyncPlan.Trigger.TRIP_START)
                }

                if (wasTripActive && !eval.isTripActive) {
                    val finishedAtDest = locationEngine.tripState.value.lastFinishedTrip?.endedAtDestination == true
                    val routeArrived = locationEngine.routeState.value.hasArrived
                    val pos = locationEngine.telemetry.value.snappedCoordinate
                        ?: locationEngine.telemetry.value.coordinate
                    val arrivedHome = sharedGoingHomeThisTrip && eval.home != null && pos != null &&
                        GeoMath.fastDistance(pos, eval.home) <= AppConfig.PLACE_AT_RADIUS_METERS
                    val arrived = finishedAtDest || routeArrived || arrivedHome
                    val goingHome = sharedGoingHomeThisTrip
                    appScope.launch { pushFamilySessionEnded(arrived = arrived, goingHome = goingHome) }
                } else if (wasSharingActive && !eval.active && eval.isTripActive) {
                    val goingHome = sharedGoingHomeThisTrip
                    appScope.launch { pushFamilySessionEnded(arrived = false, goingHome = goingHome) }
                }

                wasTripActive = eval.isTripActive
                wasSharingActive = eval.active
            }
        }
    }

    private suspend fun pushLiveFamilyEta(): Boolean {
        val trip = locationEngine.tripState.value
        val route = locationEngine.routeState.value
        val tel = locationEngine.telemetry.value
        val cfg = remoteConfigService.config.value

        if (!trip.isActive || !cfg.isEtaShareEnabled || shareService.familyPausedThisTrip.value) {
            return true
        }
        val nowSec = System.currentTimeMillis() / 1000.0
        val pauseUntil = runCatching { storage.getOrDefault(KEY_FAMILY_PAUSE_UNTIL, 0L) }.getOrDefault(0L)
        val pauseActive = isFamilyPauseActive(pauseUntil, nowSec.toLong())
        familyPauseWindowActive.value = pauseActive
        if (pauseActive) {
            shareService.setFamilySharingActive(false)
            pushFamilySessionEnded(arrived = false, goingHome = sharedGoingHomeThisTrip)
            return true
        }

        val home = userStore.places.value.firstOrNull { it.kind == UserPlacesAndCarStore.KIND_HOME }?.coordinate
            ?: settings.current.homePlace?.coordinate
        val routeDest = route.destination
        val goingHome = shareService.isHeadingHome.value ||
            (home != null && routeDest != null &&
                GeoMath.fastDistance(home, routeDest) <= AppConfig.PLACE_AT_RADIUS_METERS)
        val eligible = userStore.familyRecipients.value.filter { it.enabled && (it.everyTrip || goingHome) }
        if (eligible.isEmpty()) return true

        val (etaEpochSec, remainingKm) = computeLiveFamilyEta(
            nowSec = nowSec,
            route = route,
            position = tel.snappedCoordinate ?: tel.coordinate,
            speedKmh = tel.speedKmh,
            home = home,
            goingHome = goingHome,
        )
        val driverName = settings.current.driverName.trim().takeIf { it.isNotEmpty() }

        var attempted = 0
        var succeeded = 0
        for (recipient in eligible) {
            val writeKey = secretStore.getSecret(FAMILY_SECRET_PREFIX + recipient.id)
                ?.takeIf { it.isNotBlank() }
                ?: continue
            val publicToken = SecretStore.derivePublicToken(writeKey)
            attempted++
            val ok = runCatching {
                shareService.pushEta(
                    token = publicToken,
                    etaEpochSec = etaEpochSec,
                    remainingKm = remainingKm,
                    driverName = driverName,
                    active = true,
                    revoke = false,
                    writeKey = writeKey,
                    goingHome = goingHome,
                    arrived = false,
                )
            }.getOrDefault(false)
            if (ok) {
                succeeded++
                sharedRecipientsThisTrip.add(recipient.id)
                sharedGoingHomeThisTrip = goingHome
            }
        }
        if (succeeded > 0) {
            lastEtaPushEpochSec = nowSec
        }
        return attempted == 0 || succeeded > 0
    }

    private suspend fun pushFamilySessionEnded(arrived: Boolean, goingHome: Boolean) {
        if (sharedRecipientsThisTrip.isEmpty()) return
        val recipientIds = ArrayList<String>()
        val iter = sharedRecipientsThisTrip.iterator()
        while (iter.hasNext()) {
            recipientIds.add(iter.next())
            iter.remove()
        }
        sharedGoingHomeThisTrip = false
        val driverName = settings.current.driverName.trim().takeIf { it.isNotEmpty() }
        for (recipientId in recipientIds) {
            val writeKey = secretStore.getSecret(FAMILY_SECRET_PREFIX + recipientId)
                ?.takeIf { it.isNotBlank() }
                ?: continue
            val publicToken = SecretStore.derivePublicToken(writeKey)
            runCatching {
                shareService.pushEta(
                    token = publicToken,
                    etaEpochSec = null,
                    remainingKm = 0.0,
                    driverName = driverName,
                    active = false,
                    revoke = false,
                    writeKey = writeKey,
                    goingHome = goingHome,
                    arrived = arrived,
                )
            }
        }
    }

    private fun computeLiveFamilyEta(
        nowSec: Double,
        route: uz.radarmap.location.LiveRouteState,
        position: GeoPoint?,
        speedKmh: Double,
        home: GeoPoint?,
        goingHome: Boolean,
    ): Pair<Long?, Double> {
        if (route.phase != NavigationFlow.Phase.FREE &&
            (route.arrivalEpochSec != null || route.remainingMeters > 0.0)
        ) {
            val remainingKm = (route.remainingMeters / 1000.0).coerceAtLeast(0.0)
            val eta = route.arrivalEpochSec?.roundToLong()
                ?: route.remainingSeconds.takeIf { it > 0.0 }?.let { (nowSec + it).roundToLong() }
            return eta to remainingKm
        }
        if (goingHome && home != null && position != null) {
            val estMeters = GeoMath.fastDistance(position, home) * FAMILY_HOME_DETOUR_FACTOR
            val remainingKm = (estMeters / 1000.0).coerceAtLeast(0.0)
            val estSpeedMps = maxOf(speedKmh, FAMILY_FALLBACK_SPEED_KMH) / 3.6
            val eta = (nowSec + estMeters / estSpeedMps).roundToLong()
            return eta to remainingKm
        }
        return null to 0.0
    }

    private fun bootstrapAsync() {
        appScope.launch {
            val secret = storage.internalLinkSecret()
            NotificationController.primeInternalSecret(secret)
            val currentSettings = runCatching { settings.snapshot() }.getOrElse { settings.current }
            AppShortcuts.publish(appContext, secret, currentSettings)
            ReminderWorker.schedule(appContext)
            refreshFamilyPauseWindow()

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
            launch { maybeSendDailyUsageStat() }
            launch { maybeUploadPendingCrash() }
            netScheduler.start()
            netScheduler.triggerAsync(SyncPlan.Trigger.ACTIVATION)
        }
    }

    private suspend fun maybeSendDailyUsageStat() {
        val currentSettings = runCatching { settings.snapshot() }.getOrElse { settings.current }
        if (!currentSettings.anonymousUsageStatsEnabled) return
        val today = LocalDate.now(ZoneOffset.UTC).toString()
        val lastSentDay = runCatching { storage.get(KEY_USAGE_STAT_LAST_DAY) }.getOrNull()
        if (lastSentDay == today) return
        val sent = runCatching {
            shareService.sendUsageStat(
                event = "daily_active",
                payload = mapOf(
                    "os" to "android",
                    "platform" to "android",
                    "app" to BuildConfig.VERSION_NAME,
                ),
            )
        }.getOrDefault(false)
        if (sent) {
            runCatching { storage.set(KEY_USAGE_STAT_LAST_DAY, today) }
        }
    }

    private suspend fun maybeUploadPendingCrash() {
        if (!networkMonitor.isOnline.value) return
        val currentSettings = runCatching { settings.snapshot() }.getOrElse { settings.current }
        if (!currentSettings.anonymousUsageStatsEnabled) return
        val pending = CrashReporter.readPendingCrash(appContext) ?: return
        val uploaded = runCatching { shareService.sendCrashDiagnostic(pending) }.getOrDefault(false)
        if (uploaded) {
            CrashReporter.clearPendingCrash(appContext)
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
            SyncPlan.Job.ETA_SHARE,
            object : NetScheduler.JobHandler {
                override fun isDue(): Boolean {
                    if (!shareService.familySharingActive.value) return false
                    if (!locationEngine.tripState.value.isActive) return false
                    val nowSec = System.currentTimeMillis() / 1000.0
                    return (nowSec - lastEtaPushEpochSec) >= ETA_PUSH_MIN_INTERVAL_SECONDS
                }

                override suspend fun run(): Boolean = pushLiveFamilyEta()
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
            appScope.launch { refreshFamilyPauseWindow() }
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
        private const val FAMILY_PAUSE_POLL_INTERVAL_MS: Long = 5_000L
        private const val ETA_PUSH_MIN_INTERVAL_SECONDS: Double = 30.0
        private const val FAMILY_HOME_DETOUR_FACTOR: Double = 1.25
        private const val FAMILY_FALLBACK_SPEED_KMH: Double = 30.0
        private const val FAMILY_SECRET_PREFIX: String = "family_w_"

        // Точное совпадение с SettingsStorageKeys.FAMILY_PAUSE_UNTIL в :feature:settings
        private val KEY_FAMILY_PAUSE_UNTIL = longPreferencesKey("family_pause_until_sec")
        private val KEY_USAGE_STAT_LAST_DAY = stringPreferencesKey("usage_stat_last_day")
    }
}
