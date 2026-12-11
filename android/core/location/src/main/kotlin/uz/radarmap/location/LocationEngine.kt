package uz.radarmap.location

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import uz.radarmap.audio.AlertPlayer
import uz.radarmap.audio.VoicePackManager
import uz.radarmap.data.AlertMode
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.BackgroundAlertMode
import uz.radarmap.data.CameraFilter
import uz.radarmap.data.CameraStore
import uz.radarmap.data.OverspeedVoice
import uz.radarmap.data.Storage
import uz.radarmap.data.TripStartMode
import uz.radarmap.data.TripStore
import uz.radarmap.data.VoiceMode
import uz.radarmap.domain.AccuracyHalo
import uz.radarmap.domain.AlertContext
import uz.radarmap.domain.AlertEngine
import uz.radarmap.domain.AlertPolicy
import uz.radarmap.domain.AlertRecall
import uz.radarmap.domain.AngleSmoother
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.ArrivalClock
import uz.radarmap.domain.ArrivalFinish
import uz.radarmap.domain.AutoStartPolicy
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CameraBeepPolicy
import uz.radarmap.domain.CameraDirection
import uz.radarmap.domain.CameraType
import uz.radarmap.domain.DisplayPositionSmoother
import uz.radarmap.domain.DrivingScore
import uz.radarmap.domain.EnforcedLimit
import uz.radarmap.domain.FineSchedule
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.GpsTiers
import uz.radarmap.domain.HeadingSmoother
import uz.radarmap.domain.JamAhead
import uz.radarmap.domain.LaneHint
import uz.radarmap.domain.LimitAhead
import uz.radarmap.domain.LocationFilter
import uz.radarmap.domain.LocationGates
import uz.radarmap.domain.ManeuverKind
import uz.radarmap.domain.NavigationFlow
import uz.radarmap.domain.NearestDisplayHold
import uz.radarmap.domain.OffRouteSprt
import uz.radarmap.domain.OverLimitTally
import uz.radarmap.domain.OverspeedRun
import uz.radarmap.domain.ParkedCar
import uz.radarmap.domain.PassTracker
import uz.radarmap.domain.PassedCamera
import uz.radarmap.domain.ReportDraft
import uz.radarmap.domain.ReportGuard
import uz.radarmap.domain.ReportKind
import uz.radarmap.domain.ReportTrack
import uz.radarmap.domain.ReportWords
import uz.radarmap.domain.RerouteGate
import uz.radarmap.domain.RoadSnapper
import uz.radarmap.domain.RouteCut
import uz.radarmap.domain.RouteHeading
import uz.radarmap.domain.RouteProjection
import uz.radarmap.domain.SpeedAutoStartDetector
import uz.radarmap.domain.SpeedBound
import uz.radarmap.domain.SpeedDecelerationTracker
import uz.radarmap.domain.SpeedRingGate
import uz.radarmap.domain.SpeedSmoother
import uz.radarmap.domain.Standstill
import uz.radarmap.domain.Sun
import uz.radarmap.domain.TripHistory
import uz.radarmap.domain.TripJam
import uz.radarmap.domain.TripMerge
import uz.radarmap.domain.TripRecord
import uz.radarmap.domain.VoiceDirector
import uz.radarmap.domain.VoiceEvent
import uz.radarmap.domain.VoiceLanguage
import uz.radarmap.domain.VoiceText
import uz.radarmap.network.CngService
import uz.radarmap.network.LaneOverlaySyncService
import uz.radarmap.network.MobileCameraService
import uz.radarmap.network.RouteClient
import uz.radarmap.network.RouteFetchResult
import uz.radarmap.network.RouteOption
import uz.radarmap.network.RouteStep
import uz.radarmap.network.SpeedLimitSyncService
import uz.radarmap.network.TelemetryAndShareService
import uz.radarmap.network.TrafficService
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Гранулярный поток живой телеметрии (1 Гц, для изоляции перерисовок спидометра и курсора). */
data class LiveTelemetry(
    val coordinate: GeoPoint? = null,
    val snappedCoordinate: GeoPoint? = null,
    val course: Double = -1.0,
    val speedKmh: Double = 0.0,
    val rawSpeedKmh: Double = 0.0,
    val isStopped: Boolean = true,
    val accuracyMeters: Double = Double.POSITIVE_INFINITY,
    val isGpsStale: Boolean = false,
    val currentLimitKmh: Int? = null,
    val limitAssumed: Boolean = false,
    val isOverspeeding: Boolean = false,
    val alertContext: AlertContext = AlertContext.CITY,
)

/** Гранулярный поток состояния приближения к камерам, смены лимита и пробки впереди. */
data class LiveAlertState(
    val nearestCamera: Camera? = null,
    val displayCamera: Camera? = null,
    val distanceMeters: Double = Double.POSITIVE_INFINITY,
    val level: Int = 0,
    val relativeBearing: Double = 0.0,
    val direction: CameraDirection = CameraDirection.AHEAD,
    val isApproaching: Boolean = false,
    val limitAheadBadgeMeters: Int? = null,
    val limitAheadValue: Int? = null,
    val jamAhead: JamAhead.Jam? = null,
    val effectiveRadiusMeters: Double = AppConfig.ALERT_RADIUS_METERS,
)

/** Гранулярный поток состояния активной поездки. */
data class LiveTripState(
    val isActive: Boolean = false,
    val isPassengerMode: Boolean = false,
    val startedAtSec: Double? = null,
    val distanceMeters: Double = 0.0,
    val maxSpeedKmh: Double = 0.0,
    val passedCameras: List<PassedCamera> = emptyList(),
    val isMutedThisTrip: Boolean = false,
    val lastFinishedTrip: TripRecord? = null,
    val canUndoLastReport: Boolean = false,
    val alertRecall: AlertRecall.Tally = AlertRecall.Tally(),
)

/** Гранулярный поток состояния маршрута и ведения. */
data class LiveRouteState(
    val phase: NavigationFlow.Phase = NavigationFlow.Phase.FREE,
    val destination: GeoPoint? = null,
    val destinationLabel: String? = null,
    val alternatives: List<RouteOption> = emptyList(),
    val selectedIndex: Int = 0,
    val activeRoute: RouteOption? = null,
    val remainingMeters: Double = 0.0,
    val remainingSeconds: Double = 0.0,
    val arrivalEpochSec: Double? = null,
    val nextManeuver: RouteStep? = null,
    val distanceToManeuverMeters: Double = Double.POSITIVE_INFINITY,
    val laneHint: List<LaneHint> = emptyList(),
    val routeCutWindow: RouteCut.Window? = null,
    val routeAlongMeters: Double = 0.0,
    val isRerouting: Boolean = false,
    val isBuildingRoute: Boolean = false,
    val isOfflineRoute: Boolean = false,
    val hasArrived: Boolean = false,
    val routeError: String? = null,
)

/** Карточка отказа сервера на отметку водителя (показывается на месте выбора / «Отменить» ~5 с). */
data class ReportNotice(
    val serial: Int,
    val text: String,
    val untilEpochSec: Double,
)

/** Публичный снимок состояния черновика отметки (зеркало `ReportFlow.swift`) для UI телефона и Android Auto. */
data class ReportFlowState(
    val phase: ReportDraft.Phase = ReportDraft.Phase.Idle,
    val serial: Int = 0,
    val isPaused: Boolean = false,
    val origin: ReportDraft.Source? = null,
    val awaitingFix: Boolean = false,
    val notice: ReportNotice? = null,
) {
    val choosing: ReportDraft.Choosing?
        get() = (phase as? ReportDraft.Phase.Choosing)?.value
    val sent: ReportDraft.Sent?
        get() = (phase as? ReportDraft.Phase.Sent)?.value
    val isInFlight: Boolean
        get() = phase is ReportDraft.Phase.Sending
    val isChoosing: Boolean
        get() = phase is ReportDraft.Phase.Choosing
    val canUndo: Boolean
        get() = sent?.canUndo == true
}

/**
 * Состояние активного вопроса «Едете за рулём?» / обратного отсчёта автостарта /
 * окна отказа «Я пассажир» для баннера в UI.
 */
data class PendingDriverCheck(
    val autoStartAtEpochSec: Double?,
    val remainingSeconds: Int?,
    val isAutoStartedOptOut: Boolean = false,
)

/**
 * Одноразовый запрос после проезда треноги / передвижного радара
 * «Радар ещё стоит? Да / Нет» с автоскрытием по [expiresAtEpochSec].
 */
data class PendingTripodVote(
    val cameraId: Int,
    val kind: CameraType,
    val passedAtEpochSec: Double,
    val expiresAtEpochSec: Double,
    val courseDeg: Double?,
)

/**
 * Чистая политика показа карточки подтверждения после проезда мобильного радара / треноги:
 * спрашиваем только в активной поездке, не в режиме пассажира, не о собственной отметке,
 * не повторно и только для треноги или передвижного радара.
 */
internal fun shouldPromptTripodVote(
    camera: Camera,
    isTripActive: Boolean,
    isOwnReport: Boolean,
    alreadyVoted: Boolean,
    isPassengerMode: Boolean,
): Boolean =
    isTripActive &&
        !isPassengerMode &&
        !isOwnReport &&
        !alreadyVoted &&
        (camera.kind is CameraType.Tripod || camera.kind is CameraType.MobileRadar)

/**
 * Центральный MV-координатор геолокации, камер, оповещений, поездок и ведения маршрута
 * (зеркало `LocationService.swift` + `RouteService.swift`, чистый state-holder на `StateFlow`).
 */
class LocationEngine(
    context: Context,
    private val scope: CoroutineScope,
    private val cameraStore: CameraStore,
    private val speedLimitService: SpeedLimitSyncService,
    private val trafficService: TrafficService,
    private val routeClient: RouteClient,
    private val tripStore: TripStore,
    private val settings: AppSettings,
    private val alertPlayer: AlertPlayer,
    private val locationProvider: LocationProvider = HybridLocationProvider(context),
    val geofenceManager: GeofenceManager = GeofenceManager(context),
    val carLinkService: CarLinkService = CarLinkService(context, settings, scope),
    val thermalMonitor: ThermalAndBatteryMonitor = ThermalAndBatteryMonitor(context),
    private val notificationController: NotificationController = NotificationController(context),
    private val mobileCameraService: MobileCameraService? = null,
    private val cngService: CngService? = null,
    private val laneOverlayService: LaneOverlaySyncService? = null,
    private val shareService: TelemetryAndShareService? = null,
    val motionActivityService: MotionActivityService = MotionActivityService(context),
) {
    private val appContext = context.applicationContext
    private val storage = Storage(appContext)
    private val motionLogStore = MotionLogStore(appContext)
    private val engineMutex = Mutex()
    private val reportMutex = Mutex()

    // --- Выходные гранулярные StateFlow ---
    private val _telemetry = MutableStateFlow(LiveTelemetry())
    val telemetry: StateFlow<LiveTelemetry> = _telemetry.asStateFlow()

    private val _alertState = MutableStateFlow(LiveAlertState())
    val alertState: StateFlow<LiveAlertState> = _alertState.asStateFlow()

    private val _tripState = MutableStateFlow(LiveTripState())
    val tripState: StateFlow<LiveTripState> = _tripState.asStateFlow()

    private val _routeState = MutableStateFlow(LiveRouteState())
    val routeState: StateFlow<LiveRouteState> = _routeState.asStateFlow()

    private val _reportFlowState = MutableStateFlow(ReportFlowState())
    val reportFlowState: StateFlow<ReportFlowState> = _reportFlowState.asStateFlow()

    private val _pendingDriverCheck = MutableStateFlow<PendingDriverCheck?>(null)
    val pendingDriverCheck: StateFlow<PendingDriverCheck?> = _pendingDriverCheck.asStateFlow()

    private val _pendingTripodVote = MutableStateFlow<PendingTripodVote?>(null)
    val pendingTripodVote: StateFlow<PendingTripodVote?> = _pendingTripodVote.asStateFlow()

    private val _familySharingActive = MutableStateFlow(false)
    val familySharingActive: StateFlow<Boolean> =
        shareService?.familySharingActive ?: _familySharingActive.asStateFlow()

    val carLinkState: StateFlow<CarLinkState> get() = carLinkService.state
    val deviceHealth: StateFlow<DeviceHealthState> get() = thermalMonitor.state

    // --- Доменные автоматы ---
    private val locationFilter = LocationFilter()
    private val standstill = Standstill()
    private val speedSmoother = SpeedSmoother()
    private val roadSnapper = RoadSnapper()
    private val headingSmoother = HeadingSmoother()
    private val displayPositionSmoother = DisplayPositionSmoother()
    private val speedDecelerationTracker = SpeedDecelerationTracker()
    private val contextDetector = AlertPolicy.ContextDetector()
    private val alertEngine = AlertEngine()
    private val passTracker = PassTracker()
    private val alertRecall = AlertRecall()
    private val angleSmoother = AngleSmoother()
    private val overspeedRun = OverspeedRun()
    private val nearestDisplayHold = NearestDisplayHold()
    private val limitBadge = LimitAhead.Badge()
    private val limitAnnouncer = LimitAhead.Announcer()
    private val jamAnnouncer = JamAhead.Announcer()
    private val rerouteGate = RerouteGate()
    private val speedAutoStartDetector = SpeedAutoStartDetector()

    // --- Рабочее состояние ---
    private val observingFlag = AtomicBoolean(false)
    private val observing: Boolean get() = observingFlag.get()
    @Volatile
    var onTripEndedCallback: (() -> Unit)? = null
    @Volatile
    private var familiarCameraIds: Set<Int> = emptySet()
    @Volatile
    private var isAppForeground = true
    @Volatile
    private var isCarSessionConnected = false
    @Volatile
    private var motionInVehicle = false
    @Volatile
    private var motionWalking = false
    @Volatile
    private var motionStill = false
    private var gpsRunning = false
    private var fixJob: Job? = null
    private var commandJob: Job? = null
    private var tickJob: Job? = null
    private var settingsSyncJob: Job? = null
    private var familiarCamerasJob: Job? = null
    private var driverCheckJob: Job? = null
    private var tripodVoteDelayJob: Job? = null
    private var routeBuildJob: Job? = null
    private var routeCameraPrecomputeJob: Job? = null
    private var undoReportJob: Job? = null
    private var reportChoiceJob: Job? = null
    private var reportNoticeJob: Job? = null
    private var passengerUntilEpochSec: Double? = null
    private var autoStopStationarySinceSec: Double? = null
    private var autoStopWalkingSinceSec: Double? = null
    private var autoStopTriggered: Boolean = false

    private val reportTrack = ReportTrack()
    private val reportDraft = ReportDraft()
    private var reportAwaitingFix: Boolean = false
    private var reportNotice: ReportNotice? = null
    @Volatile
    private var familyPausedThisTrip: Boolean = false

    private val isCarLinked: Boolean
        get() = carLinkService.state.value.isLinked || isCarSessionConnected

    private var currentGpsRequest: GpsTiers.Request = GpsTiers.foreground(lowPower = false)
    @Volatile
    private var lastFixEpochSec: Double = 0.0
    @Volatile
    var isPositionCoarse: Boolean = false
        private set
    @Volatile
    var coarseAccuracyMeters: Double = -1.0
        private set
    @Volatile
    var lastAcceptedFixEpochSec: Double? = null
        private set
    private var lastSpeedEpochSec: Double = 0.0
    private var lastMovementEpochSec: Double = 0.0
    private var lastSpeedCoord: GeoPoint? = null
    private var lastKnownCoord: GeoPoint? = null
    private var lastAcceptedCourse: Double = -1.0
    private var lastSmoothedSpeedKmh: Double = 0.0
    private var lastLimitCheckSec: Double = 0.0
    private var lastJamCheckSec: Double = 0.0
    private var lastOverspeedSpeechSec: Double = 0.0
    private var lastGeofenceSyncCoord: GeoPoint? = null

    private val speedSamples = ArrayDeque<Double>()
    private val dismissedCameraIds = HashSet<Int>()
    private val votedTripodIdsThisTrip: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    private val ownReportedServerIds: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    // --- Аккумулятор активной поездки ---
    private var tripStartedByCarLink = false
    private var tripStartedAutomatically = false
    private var tripBatteryStartPercent: Int? = null
    @Volatile
    private var tripStartCoord: GeoPoint? = null
    val tripStartCoordinate: GeoPoint? get() = tripStartCoord
    private var tripLastFixCoord: GeoPoint? = null
    private var tripLastFixSec: Double = 0.0
    private var tripLastTrackCoord: GeoPoint? = null
    private var tripLastTrackSec: Double = 0.0
    private val tripTrackFlat = ArrayList<Double>()
    private val tripPassed = ArrayList<PassedCamera>()
    private val tripJams = ArrayList<TripJam>()
    private var activeJamStartSec: Double? = null
    private var activeJamCoord: GeoPoint? = null
    private var tripOverLimit = OverLimitTally()

    // --- Буфер анонимных трек-проб для TrafficService.sendProbes (без user/device ID) ---
    private data class TrafficProbePoint(
        val lat: Double,
        val lon: Double,
        val speedKmh: Double,
        val epochSec: Long,
    )

    private val trafficProbeBuffer = ArrayDeque<TrafficProbePoint>(TRAFFIC_PROBE_MAX_POINTS + 1)
    private var trafficProbeBatchStartSec: Double = 0.0

    // --- Состояние маршрута ---
    @Volatile
    private var activeRouteLine: RouteCut.Line? = null
    private var activeRouteStop: GeoPoint? = null
    private var routeHintSegment: Int = 0
    private val announcedManeuverKeys = HashSet<String>()
    private var pendingArrival: ArrivalFinish.Arrival? = null

    private class RouteCameraProjectionCache(
        val line: RouteCut.Line,
        val minLat: Double,
        val maxLat: Double,
        val minLon: Double,
        val maxLon: Double,
        val alongByCameraId: ConcurrentHashMap<Int, Double> = ConcurrentHashMap(),
    ) {
        fun isInsideBbox(lat: Double, lon: Double): Boolean =
            lat in minLat..maxLat && lon in minLon..maxLon
    }

    @Volatile
    private var cameraAlongRouteCache: RouteCameraProjectionCache? = null

    // --- Последняя пользовательская отметка (окно «Отменить» 8 с) ---
    private var lastSubmittedReportId: Int? = null

    // ==================== Публичное управление ====================

    fun startObserving() {
        if (!observingFlag.compareAndSet(false, true)) return
        DrivingServiceBridge.setEngineActive(true)

        val savedPassengerUntil = CarLinkStateCache.passengerUntilSec(appContext)
        val startNowSec = nowEpochSec()
        if (savedPassengerUntil != null && savedPassengerUntil > startNowSec) {
            passengerUntilEpochSec = savedPassengerUntil
            _tripState.value = _tripState.value.copy(isPassengerMode = true)
        } else if (savedPassengerUntil != null) {
            CarLinkStateCache.clearPassengerSession(appContext)
        }

        notificationController.ensureChannels()
        scope.launch(Dispatchers.IO) {
            val secret = runCatching { storage.internalLinkSecret() }.getOrNull()
            NotificationController.primeInternalSecret(secret)
        }
        thermalMonitor.start()

        carLinkService.onCarConnected = { _, _ ->
            scope.launch(Dispatchers.Default) {
                engineMutex.withLock {
                    expirePassengerIfNeededLocked(nowEpochSec())
                    reconcileActiveTrackingLocked()
                }
                val mode = settings.current.tripStartMode
                if (mode != TripStartMode.MANUAL && !_tripState.value.isActive && !_tripState.value.isPassengerMode) {
                    cancelPendingDriverCheck()
                    startTripInternal(manual = false, byCarLink = true)
                }
            }
        }
        carLinkService.onCarDisconnectedAfterGrace = {
            scope.launch(Dispatchers.Default) {
                if (_tripState.value.isActive && (tripStartedByCarLink || tripStartedAutomatically)) {
                    pendingArrival = pendingArrival?.copy(carDisconnected = true)
                    stopTripInternal(NavigationFlow.TripEnd.AUTO)
                }
                engineMutex.withLock { reconcileActiveTrackingLocked() }
            }
        }
        carLinkService.start()

        motionActivityService.syncEnabled(settings.current.usesMotion)
        settingsSyncJob = scope.launch(Dispatchers.Default) {
            settings.state.collect { st ->
                motionActivityService.syncEnabled(st.usesMotion)
                if (_tripState.value.isActive) {
                    engineMutex.withLock {
                        if (_tripState.value.isActive) {
                            pushOngoingNotificationLocked()
                        }
                    }
                }
            }
        }

        familiarCamerasJob = scope.launch(Dispatchers.Default) {
            combine(
                tripStore.history,
                settings.state.map { it.smartSilenceEnabled }.distinctUntilChanged(),
            ) { history, smartSilence ->
                computeFamiliarCameraIds(history, smartSilence)
            }.collect { ids ->
                familiarCameraIds = ids
            }
        }

        fixJob = scope.launch(Dispatchers.Default) {
            engineMutex.withLock {
                reconcileActiveTrackingLocked()
            }
            // Засеваем последнюю известную координату для быстрого старта карты/маршрутов
            locationProvider.lastKnownFix()?.let { seed ->
                engineMutex.withLock {
                    if (lastKnownCoord == null && seed.coordinate.isValid) {
                        lastKnownCoord = seed.coordinate
                        isPositionCoarse = true
                        coarseAccuracyMeters = seed.horizontalAccuracy
                        _telemetry.value = _telemetry.value.copy(
                            coordinate = seed.coordinate,
                            snappedCoordinate = seed.coordinate,
                            accuracyMeters = seed.horizontalAccuracy,
                        )
                    }
                }
            }
            locationProvider.fixes.collect { fix ->
                engineMutex.withLock {
                    processFixLocked(fix)
                }
            }
        }

        commandJob = scope.launch(Dispatchers.Default) {
            DrivingServiceBridge.commands
                .onSubscription {
                    val pending = DrivingServiceBridge.attachConsumerAndDrain()
                    for (cmd in pending) {
                        handleServiceCommand(cmd)
                    }
                }
                .collect { cmd ->
                    handleServiceCommand(cmd)
                }
        }
    }

    /**
     * Уведомляет движок о переходе приложения на передний/задний план.
     * В фоне без активной поездки и без подключённой машины/Android Auto снимает
     * высокочастотный GPS-запрос и останавливает 1 Гц `tickJob`, экономя батарею.
     */
    fun setAppForeground(foreground: Boolean) {
        isAppForeground = foreground
        scope.launch(Dispatchers.Default) {
            engineMutex.withLock {
                reconcileActiveTrackingLocked()
            }
        }
    }

    /** Уведомляет движок о подключении/отключении сессии Android Auto. */
    fun setCarSessionConnected(connected: Boolean) {
        isCarSessionConnected = connected
        scope.launch(Dispatchers.Default) {
            engineMutex.withLock {
                reconcileActiveTrackingLocked()
            }
        }
    }

    /** Погрешность для ореола точности GPS у значка «я», м; `null` — ореол скрыт. */
    fun accuracyHaloMeters(allowed: Boolean): Double? {
        val tel = _telemetry.value
        val nowSec = nowEpochSec()
        val lastFix = lastFixEpochSec
        val isSignalStale = tel.isGpsStale || (lastFix > 0.0 && (nowSec - lastFix) > AppConfig.GPS_STALE_SECONDS)
        return AccuracyHalo.meters(
            allowed = allowed,
            fixAccuracy = tel.accuracyMeters,
            isCoarse = isPositionCoarse,
            coarseAccuracy = coarseAccuracyMeters,
            isStale = isSignalStale,
        )
    }

    /** Вердикт «превышаем сейчас» для кольца вокруг значка «я» (`null` — поверхность не годится или сигнал устарел). */
    fun speedRingOver(allowed: Boolean): Boolean? {
        val tel = _telemetry.value
        val nowSec = nowEpochSec()
        val lastFix = lastFixEpochSec
        val isSignalStale = tel.isGpsStale || (lastFix > 0.0 && (nowSec - lastFix) > AppConfig.GPS_STALE_SECONDS)
        return SpeedRingGate.verdict(
            allowed = allowed,
            stale = isSignalStale,
            over = tel.isOverspeeding,
        )
    }

    /** Направление маршрута чуть впереди машины (когда нет живого GPS-курса); `null` — маршрута нет или не у линии. */
    fun routeHeadingAhead(): Double? {
        val line = activeRouteLine ?: return null
        val route = _routeState.value
        if (route.activeRoute == null || route.hasArrived) return null
        val tel = _telemetry.value
        val car = tel.snappedCoordinate ?: tel.coordinate
        return RouteHeading.bearing(
            points = line.coordinates,
            cumulative = line.cumulative,
            along = route.routeAlongMeters,
            car = car,
        )
    }

    /** Принудительно обновляет живое уведомление активной поездки (например, при погасании треноги стоя). */
    fun refreshOngoingNotification() {
        scope.launch(Dispatchers.Default) {
            engineMutex.withLock {
                if (_tripState.value.isActive) {
                    pushOngoingNotificationLocked()
                }
            }
        }
    }

    private fun shouldRunActiveTrackingLocked(): Boolean =
        observing && (isAppForeground || _tripState.value.isActive || isCarLinked)

    private fun reconcileActiveTrackingLocked() {
        if (shouldRunActiveTrackingLocked()) {
            if (!gpsRunning) {
                val lowPower = thermalMonitor.state.value.isSavingBattery
                val req = if (_tripState.value.isActive) {
                    GpsTiers.request(tier = 0, watched = true)
                } else {
                    GpsTiers.foreground(lowPower = lowPower)
                }
                currentGpsRequest = req
                locationProvider.start(req)
                gpsRunning = true
            }
            if (tickJob == null || tickJob?.isActive != true) {
                tickJob = scope.launch(Dispatchers.Default) {
                    while (isActive) {
                        delay(HOUSEKEEPING_TICK_MS)
                        engineMutex.withLock {
                            housekeepingTickLocked()
                        }
                    }
                }
            }
        } else {
            tickJob?.cancel()
            tickJob = null
            if (gpsRunning) {
                locationProvider.stop()
                gpsRunning = false
            }
            motionLogStore.flush()
            val center = lastKnownCoord
            if (observing &&
                center != null &&
                lastGeofenceSyncCoord == null &&
                !_tripState.value.isActive &&
                settings.current.backgroundAlertMode != BackgroundAlertMode.OFF
            ) {
                lastGeofenceSyncCoord = center
                scope.launch(Dispatchers.IO) {
                    val cams = cameraStore.nearestCameras(center, AppConfig.MAX_MONITORED_CAMERA_GEOFENCES)
                    geofenceManager.syncGeofences(center, cams, AppConfig.ALERT_RADIUS_METERS)
                }
            }
        }
    }

    fun stopObserving() {
        if (!observingFlag.compareAndSet(true, false)) return
        DrivingServiceBridge.markConsumerDetached()
        DrivingServiceBridge.setEngineActive(false)
        fixJob?.cancel()
        commandJob?.cancel()
        tickJob?.cancel()
        settingsSyncJob?.cancel()
        familiarCamerasJob?.cancel()
        driverCheckJob?.cancel()
        tripodVoteDelayJob?.cancel()
        routeBuildJob?.cancel()
        routeCameraPrecomputeJob?.cancel()
        undoReportJob?.cancel()
        reportChoiceJob?.cancel()
        reportNoticeJob?.cancel()
        fixJob = null
        commandJob = null
        tickJob = null
        settingsSyncJob = null
        familiarCamerasJob = null
        driverCheckJob = null
        _pendingDriverCheck.value = null
        tripodVoteDelayJob = null
        _pendingTripodVote.value = null
        routeCameraPrecomputeJob = null
        undoReportJob = null
        reportChoiceJob = null
        reportNoticeJob = null
        cameraAlongRouteCache = null
        gpsRunning = false
        speedAutoStartDetector.reset()
        speedDecelerationTracker.reset()
        displayPositionSmoother.reset()
        locationProvider.stop()
        motionActivityService.stop()
        carLinkService.stop()
        thermalMonitor.stop()
        motionLogStore.flush()

        // При остановке наблюдения в фоне держим геозоны взведёнными вокруг последней точки (если фон включён).
        val center = lastKnownCoord
        if (center != null && !_tripState.value.isActive && settings.current.backgroundAlertMode != BackgroundAlertMode.OFF) {
            scope.launch(Dispatchers.IO) {
                val cams = cameraStore.nearestCameras(center, AppConfig.MAX_MONITORED_CAMERA_GEOFENCES)
                geofenceManager.syncGeofences(center, cams, AppConfig.ALERT_RADIUS_METERS)
            }
        }
    }

    fun startTrip(manual: Boolean = true) {
        scope.launch(Dispatchers.Default) {
            startTripInternal(manual = manual, byCarLink = false)
        }
    }

    fun stopTrip(end: NavigationFlow.TripEnd = NavigationFlow.TripEnd.MANUAL) {
        scope.launch(Dispatchers.Default) {
            stopTripInternal(end)
        }
    }

    fun toggleTripSound() = toggleMuteThisTrip()

    fun toggleMuteThisTrip() {
        scope.launch(Dispatchers.Default) {
            engineMutex.withLock {
                val st = settings.current
                val action = resolveSoundToggleAction(
                    soundEnabled = st.soundEnabled,
                    isMutedThisTrip = _tripState.value.isMutedThisTrip || st.muteUntilTripEnd,
                )
                val nextMuted = when (action) {
                    SoundToggleAction.ENABLE_GLOBAL_AND_UNMUTE -> {
                        _tripState.value = _tripState.value.copy(isMutedThisTrip = false)
                        settings.enableSoundForTrip()
                        false
                    }
                    SoundToggleAction.MUTE_THIS_TRIP -> {
                        _tripState.value = _tripState.value.copy(isMutedThisTrip = true)
                        alertPlayer.hush()
                        settings.setMuteUntilTripEnd(true)
                        true
                    }
                    SoundToggleAction.UNMUTE_THIS_TRIP -> {
                        _tripState.value = _tripState.value.copy(isMutedThisTrip = false)
                        settings.setMuteUntilTripEnd(false)
                        false
                    }
                }
                pushOngoingNotificationLocked(mutedOverride = nextMuted)
            }
        }
    }

    fun setPassengerMode(enabled: Boolean) {
        scope.launch(Dispatchers.Default) {
            if (enabled) {
                confirmPassengerFromPromptInternal()
            } else {
                engineMutex.withLock {
                    passengerUntilEpochSec = null
                    _tripState.value = _tripState.value.copy(isPassengerMode = false)
                }
                CarLinkStateCache.clearPassengerSession(appContext)
                scope.launch(Dispatchers.IO) {
                    runCatching { storage.remove(Storage.Keys.PASSENGER_SESSION_UNTIL) }
                }
            }
        }
    }

    /** Подтверждение из баннера/уведомления «Я за рулём»: отменяет отсчёт, учит Bluetooth-магнитолу и начинает поездку. */
    fun confirmDriverFromPrompt() {
        scope.launch(Dispatchers.Default) {
            confirmDriverFromPromptInternal()
        }
    }

    /** Подтверждение из баннера/уведомления «Я пассажир»: включает 2-часовой режим пассажира и отбрасывает ложный автостарт (< 500 м). */
    fun confirmPassengerFromPrompt() {
        scope.launch(Dispatchers.Default) {
            confirmPassengerFromPromptInternal()
        }
    }

    fun buildRoute(to: GeoPoint, label: String? = null, stop: GeoPoint? = null) {
        routeBuildJob?.cancel()
        routeBuildJob = scope.launch(Dispatchers.Default) {
            val origin = engineMutex.withLock {
                lastKnownCoord ?: _telemetry.value.coordinate
            } ?: locationProvider.lastKnownFix()?.coordinate

            if (origin == null || !to.isValid) {
                _routeState.value = _routeState.value.copy(
                    isBuildingRoute = false,
                    routeError = "Нет GPS-координат",
                )
                speakPhrase(VoiceEvent.Phrase.ROUTE_NO_POSITION, urgent = false)
                return@launch
            }

            val heading = engineMutex.withLock { lastAcceptedCourse.takeIf { it >= 0.0 } }
            _routeState.value = _routeState.value.copy(
                destination = to,
                destinationLabel = label,
                isBuildingRoute = true,
                routeError = null,
                hasArrived = false,
            )

            val result = routeClient.buildRoutes(
                from = origin,
                to = to,
                stop = stop,
                headingDeg = heading,
                alternatives = settings.current.routeAlternativesEnabled,
            )

            engineMutex.withLock {
                when (result) {
                    is RouteFetchResult.Success -> {
                        activeRouteStop = stop
                        applyRouteOptionsLocked(result.options, selectedIndex = 0, to = to, label = label)
                    }
                    RouteFetchResult.NoRoute -> {
                        _routeState.value = _routeState.value.copy(
                            isBuildingRoute = false,
                            routeError = "Маршрут не найден",
                        )
                        speakPhrase(VoiceEvent.Phrase.ROUTE_FAILED, urgent = false)
                    }
                    is RouteFetchResult.Error -> {
                        _routeState.value = _routeState.value.copy(
                            isBuildingRoute = false,
                            routeError = result.message,
                        )
                        speakPhrase(VoiceEvent.Phrase.ROUTE_FAILED, urgent = false)
                    }
                }
            }
        }
    }

    fun selectAlternative(index: Int) {
        scope.launch(Dispatchers.Default) {
            engineMutex.withLock {
                val cur = _routeState.value
                if (index !in cur.alternatives.indices) return@withLock
                val dest = cur.destination ?: return@withLock
                applyRouteOptionsLocked(cur.alternatives, selectedIndex = index, to = dest, label = cur.destinationLabel)
            }
        }
    }

    fun startGuidance() {
        scope.launch(Dispatchers.Default) {
            val hasRoute = engineMutex.withLock { _routeState.value.activeRoute != null }
            if (!hasRoute) return@launch
            if (!_tripState.value.isActive) {
                startTripInternal(manual = true, byCarLink = false)
            }
            engineMutex.withLock {
                _routeState.value = _routeState.value.copy(
                    phase = NavigationFlow.Phase.GUIDING,
                    hasArrived = false,
                )
                pushOngoingNotificationLocked()
            }
        }
    }

    fun clearRoute() {
        routeBuildJob?.cancel()
        scope.launch(Dispatchers.Default) {
            engineMutex.withLock {
                clearRouteLocked()
                pushOngoingNotificationLocked()
            }
        }
    }

    fun dismissApproachAlert(cameraId: Int) {
        scope.launch(Dispatchers.Default) {
            engineMutex.withLock {
                dismissedCameraIds.add(cameraId)
                alertPlayer.hush()
                notificationController.clearCameraApproaching()
                val cur = _alertState.value
                if (cur.nearestCamera?.id == cameraId || cur.displayCamera?.id == cameraId) {
                    _alertState.value = cur.copy(
                        isApproaching = false,
                        level = 0,
                    )
                }
            }
        }
    }

    /** Отправка голоса «Радар ещё стоит? Да / Нет» после проезда треноги / передвижного радара. */
    fun submitTripodVote(cameraId: Int, stillThere: Boolean) {
        val pending = _pendingTripodVote.value
        _pendingTripodVote.value = null
        votedTripodIdsThisTrip.add(cameraId)
        val voteCourse = pending?.takeIf { it.cameraId == cameraId }?.courseDeg
            ?: _telemetry.value.course.takeIf { it.isFinite() && it >= 0.0 }
        val serverId = mobileServerId(cameraId) ?: cameraId
        if (serverId <= 0) return
        scope.launch(Dispatchers.IO) {
            val response = mobileCameraService?.vote(
                id = serverId,
                value = if (stillThere) 1 else -1,
                kind = "pass",
                courseDeg = voteCourse,
            )
            if (response != null) {
                mobileCameraService?.poll()
            }
        }
    }

    /** Скрыть карточку подтверждения треноги и не спрашивать повторно за эту поездку. */
    fun dismissTripodVote() {
        val pending = _pendingTripodVote.value
        _pendingTripodVote.value = null
        if (pending != null) {
            votedTripodIdsThisTrip.add(pending.cameraId)
        }
    }

    /** Пауза семейной трансляции на текущую поездку (один тап из меню «…»). */
    fun pauseFamilySharing() {
        familyPausedThisTrip = true
        _familySharingActive.value = false
        shareService?.pauseFamilySharing()
    }

    /** Обновление статуса семейной трансляции (при автономной работе без `shareService`). */
    fun setFamilySharingActive(active: Boolean) {
        if (shareService != null) {
            shareService.setFamilySharingActive(active)
        } else {
            _familySharingActive.value = active && !familyPausedThisTrip
        }
    }

    /**
     * Начать сценарий отметки водителя (зеркало `ReportFlow.begin`):
     * открывает 3-секундный выбор типа (Тренога / Пост ДПС / ДТП / ✕) — включая
     * нажатие поверх окна оповещения о камере ([ReportDraft.Source.PHONE_ALERT], [ReportDraft.Source.CAR_ALERT]).
     * Повторное касание во время выбора отправляет треногу сразу по ПЕРВОЙ точке.
     */
    fun beginReport(
        source: ReportDraft.Source = ReportDraft.Source.PHONE,
        overCamera: Boolean = false,
        speak: Boolean = true,
    ) {
        scope.launch(Dispatchers.Default) {
            val secondTapEffect = reportMutex.withLock {
                if (reportDraft.choosing != null) {
                    val effect = reportDraft.tap(placeholderTouch(source), refusal = null, showsChoice = false)
                    publishReportFlowLocked()
                    effect
                } else {
                    null
                }
            }
            if (secondTapEffect != null) {
                performReportEffect(secondTapEffect, speak = speak)
                return@launch
            }

            val canStart = reportMutex.withLock {
                if (reportDraft.isInFlight || reportAwaitingFix) {
                    false
                } else {
                    clearReportNoticeLocked()
                    reportAwaitingFix = true
                    publishReportFlowLocked()
                    true
                }
            }
            if (!canStart) return@launch

            val tappedAtSec = nowEpochSec()
            val touch = snapshotReportTouch(source, tappedAtSec)
            val refusal = refusalForReportTouch(touch, ReportDraft.DEFAULT_KIND)
            val effect = reportMutex.withLock {
                reportAwaitingFix = false
                val eff = reportDraft.tap(
                    touch = touch,
                    refusal = refusal,
                    showsChoice = source.offersChoice,
                    shownAtSec = nowEpochSec(),
                )
                publishReportFlowLocked()
                eff
            }
            performReportEffect(
                effect = effect,
                speak = speak,
                promptOverCamera = overCamera || source == ReportDraft.Source.PHONE_ALERT || source == ReportDraft.Source.CAR_ALERT,
            )
        }
    }

    /** Выбрать конкретный тип в открытом окне выбора. */
    fun chooseReportKind(kind: ReportKind, speak: Boolean = true) {
        scope.launch(Dispatchers.Default) {
            val effect = reportMutex.withLock {
                val eff = reportDraft.choose(kind)
                publishReportFlowLocked()
                eff
            }
            performReportEffect(effect, speak = speak)
        }
    }

    /** Нажать «✕» в открытом окне выбора: ничего не отправляется. */
    fun cancelReportChoice(speak: Boolean = true) {
        scope.launch(Dispatchers.Default) {
            val effect = reportMutex.withLock {
                val eff = reportDraft.cancel()
                publishReportFlowLocked()
                eff
            }
            performReportEffect(effect, speak = speak)
        }
    }

    /** Перевести открытый выбор в режим удержания (сетка в машине: молчание ничего не отправляет). */
    fun holdReportChoice() {
        scope.launch(Dispatchers.Default) {
            val deadline = nowEpochSec() + AppConfig.REPORT_GRID_IDLE_SECONDS
            reportMutex.withLock {
                if (reportDraft.choosing != null) {
                    reportDraft.hold(deadline)
                    armReportChoiceTimerLocked(deadline)
                    publishReportFlowLocked()
                }
            }
        }
    }

    /** Поставить часы выбора и окна «Отменить» на паузу, пока экран телефона занят оповещением о камере. */
    fun pauseReportClocks() {
        scope.launch(Dispatchers.Default) {
            reportMutex.withLock {
                if (reportDraft.pause(nowEpochSec())) {
                    reportChoiceJob?.cancel()
                    reportChoiceJob = null
                    undoReportJob?.cancel()
                    undoReportJob = null
                    publishReportFlowLocked()
                }
            }
        }
    }

    /** Возобновить часы выбора / окна «Отменить» после освобождения экрана телефона. */
    fun resumeReportClocks() {
        scope.launch(Dispatchers.Default) {
            reportMutex.withLock {
                val dl = reportDraft.resume(nowEpochSec())
                if (dl != null) {
                    if (reportDraft.choosing != null) {
                        armReportChoiceTimerLocked(dl)
                    } else if (reportDraft.sent != null) {
                        armReportUndoTimerLocked(dl)
                    }
                }
                publishReportFlowLocked()
            }
        }
    }

    /** Скрыть карточку отказа сервера раньше срока. */
    fun clearReportNotice() {
        scope.launch(Dispatchers.Default) {
            reportMutex.withLock {
                clearReportNoticeLocked()
                publishReportFlowLocked()
            }
        }
    }

    /** Проверить, доступно ли прямо сейчас «Отменить» для последней отметки. */
    fun canUndoReport(nowSec: Double = nowEpochSec()): Boolean {
        val state = _reportFlowState.value
        val sent = state.sent ?: return _tripState.value.canUndoLastReport
        if (!sent.canUndo) return false
        if (!state.isPaused && nowSec >= sent.undoUntilSec) return false
        val id = sent.serverId
        if (id != null) {
            val cancellable = mobileCameraService?.cancellableReportId(nowSec)
            if (cancellable != null && cancellable != id) return false
        }
        return true
    }

    /** Явная отправка конкретного типа (закрывает открытый выбор первой точкой или шлёт сразу). */
    fun reportExplicitKind(
        kind: ReportKind,
        source: ReportDraft.Source = ReportDraft.Source.PHONE,
        speak: Boolean = true,
    ) {
        scope.launch(Dispatchers.Default) {
            val openChoiceEffect = reportMutex.withLock {
                if (reportDraft.choosing != null) {
                    val eff = reportDraft.explicit(kind, placeholderTouch(source), refusal = null)
                    publishReportFlowLocked()
                    eff
                } else {
                    null
                }
            }
            if (openChoiceEffect != null) {
                performReportEffect(openChoiceEffect, speak = speak)
                return@launch
            }

            val canStart = reportMutex.withLock {
                if (reportDraft.isInFlight || reportAwaitingFix) {
                    false
                } else {
                    clearReportNoticeLocked()
                    reportAwaitingFix = true
                    publishReportFlowLocked()
                    true
                }
            }
            if (!canStart) return@launch

            val tappedAtSec = nowEpochSec()
            val touch = snapshotReportTouch(source, tappedAtSec)
            val refusal = refusalForReportTouch(touch, kind)
            val effect = reportMutex.withLock {
                reportAwaitingFix = false
                val eff = reportDraft.explicit(kind, touch, refusal)
                publishReportFlowLocked()
                eff
            }
            performReportEffect(effect, speak = speak)
        }
    }

    /** Обратная совместимость: прямая отправка типа отметки через единый конвейер `ReportFlow`. */
    fun reportMobileCamera(type: String = "radar") {
        val kind = ReportKind.fromWire(type) ?: ReportKind.RADAR
        reportExplicitKind(kind = kind, source = ReportDraft.Source.PHONE, speak = true)
    }

    /** Отменить последнюю ушедшую или отложенную в очередь отметку. */
    fun undoLastReport() {
        scope.launch(Dispatchers.Default) {
            val sent = reportMutex.withLock {
                undoReportJob?.cancel()
                undoReportJob = null
                val curSent = reportDraft.sent
                if (curSent != null) {
                    reportDraft.undone()
                    publishReportFlowLocked()
                }
                curSent
            }
            val legacyId = engineMutex.withLock {
                val id = lastSubmittedReportId
                lastSubmittedReportId = null
                _tripState.value = _tripState.value.copy(canUndoLastReport = false)
                DrivingServiceBridge.updateUndoReportFlag(false)
                id
            }

            val service = mobileCameraService ?: return@launch
            val sentServerId = sent?.serverId
            val failure: MobileCameraService.ReportResult.Failure? = when {
                sentServerId != null -> service.cancelReportDetailed(sentServerId)
                sent != null && sent.queued -> service.cancelQueued(sent.touchedAtSec)
                legacyId != null -> service.cancelReportDetailed(legacyId)
                else -> return@launch
            }

            if (failure == null) {
                speakPhrase(VoiceEvent.Phrase.REPORT_REMOVED, urgent = false)
            } else {
                val lang = activeVoiceLanguage()
                val phrase = failure.voicePhrase()
                if (phrase != null) {
                    speakPhrase(phrase, urgent = false)
                } else {
                    alertPlayer.speak(
                        event = null,
                        fallbackText = failure.spoken(lang),
                        language = lang,
                        urgent = false,
                        voicePackId = activeVoicePackId(lang),
                    )
                }
            }
        }
    }

    private suspend fun performReportEffect(
        effect: ReportDraft.Effect,
        speak: Boolean,
        promptOverCamera: Boolean = false,
    ) {
        when (effect) {
            ReportDraft.Effect.None, ReportDraft.Effect.Busy -> Unit
            is ReportDraft.Effect.Refused -> {
                if (_reportFlowState.value.sent == null) {
                    DrivingServiceBridge.updateUndoReportFlag(false)
                }
                val outcome = MobileCameraService.QuickOutcome.Refused(effect.refusal)
                if (speak) {
                    outcome.voicePhrase()?.let { speakPhrase(it, urgent = false) }
                }
            }
            is ReportDraft.Effect.Choose -> {
                reportMutex.withLock {
                    if (reportDraft.choosing?.deadlineSec == effect.deadlineSec) {
                        armReportChoiceTimerLocked(effect.deadlineSec)
                    }
                }
                if (speak && (promptOverCamera || !_alertState.value.isApproaching)) {
                    val lang = activeVoiceLanguage()
                    alertPlayer.speak(
                        event = null,
                        fallbackText = ReportWords.choosePrompt(lang),
                        language = lang,
                        urgent = false,
                        voicePackId = activeVoicePackId(lang),
                    )
                }
            }
            ReportDraft.Effect.Cancelled -> {
                reportMutex.withLock {
                    reportChoiceJob?.cancel()
                    reportChoiceJob = null
                }
                if (speak) {
                    val lang = activeVoiceLanguage()
                    alertPlayer.speak(
                        event = null,
                        fallbackText = ReportWords.notMarked(lang),
                        language = lang,
                        urgent = false,
                        voicePackId = activeVoicePackId(lang),
                    )
                }
            }
            is ReportDraft.Effect.Send -> {
                reportMutex.withLock {
                    reportChoiceJob?.cancel()
                    reportChoiceJob = null
                }
                sendDraftReport(effect.touch, effect.kind, speak = speak)
            }
        }
    }

    private suspend fun sendDraftReport(touch: ReportDraft.Touch, kind: ReportKind, speak: Boolean) {
        val service = mobileCameraService
        val outcome = if (service == null) {
            MobileCameraService.QuickOutcome.Sent(
                MobileCameraService.ReportResult.Failed(MobileCameraService.ReportResult.Failure.Disabled),
            )
        } else {
            service.quickReport(
                kind = kind,
                coordinate = touch.coordinate,
                speedKmh = touch.speedKmh,
                isTripActive = touch.isTripActive,
                placement = ReportGuard.Placement.BLIND,
                fix = touch.fix,
                course = touch.course,
                touchedAtSec = touch.atSec,
            )
        }

        var queued = false
        var waitsForPause = false
        var serverId: Int? = null
        when (outcome) {
            is MobileCameraService.QuickOutcome.Sent -> {
                outcome.result.serverId?.let { id ->
                    if (id > 0) {
                        if (ownReportedServerIds.size >= MAX_OWN_REPORTED_IDS) {
                            ownReportedServerIds.clear()
                        }
                        ownReportedServerIds.add(id)
                    }
                }
                val created = outcome.result as? MobileCameraService.ReportResult.Created
                if (created != null) {
                    serverId = created.id
                }
            }
            is MobileCameraService.QuickOutcome.Queued -> {
                queued = true
                if (outcome.failure is MobileCameraService.ReportResult.Failure.RateLimited) {
                    waitsForPause = true
                }
            }
            is MobileCameraService.QuickOutcome.Refused -> Unit
        }

        val nowSec = nowEpochSec()
        val lang = activeVoiceLanguage()
        val sentAfter = reportMutex.withLock {
            reportDraft.finished(
                delivered = outcome.isSuccess,
                serverId = serverId,
                queued = queued,
                waitsForPause = waitsForPause,
                nowSec = nowSec,
            )
            if (outcome is MobileCameraService.QuickOutcome.Sent &&
                outcome.result is MobileCameraService.ReportResult.Failed
            ) {
                showReportNoticeLocked(outcome.spoken(lang), nowSec)
            }
            reportDraft.sent?.let { armReportUndoTimerLocked(it.undoUntilSec) }
            publishReportFlowLocked()
            reportDraft.sent
        }

        engineMutex.withLock {
            lastSubmittedReportId = sentAfter?.serverId
            val canUndo = sentAfter?.canUndo == true
            _tripState.value = _tripState.value.copy(canUndoLastReport = canUndo)
            DrivingServiceBridge.updateUndoReportFlag(canUndo)
        }

        if (speak) {
            val phrase = outcome.voicePhrase()
            val text = outcome.spoken(kind, lang)
            alertPlayer.speak(
                event = phrase?.let { VoiceEvent.PhraseEvent(it) },
                fallbackText = text,
                language = lang,
                urgent = false,
                voicePackId = activeVoicePackId(lang),
            )
        }
    }

    private suspend fun snapshotReportTouch(source: ReportDraft.Source, tappedAtSec: Double): ReportDraft.Touch {
        val initiallyTrusted = engineMutex.withLock { ReportGuard.isTrusted(reportFixLocked(nowEpochSec())) }
        if (!initiallyTrusted) {
            val deadline = nowEpochSec() + source.fixWaitSeconds
            while (nowEpochSec() < deadline) {
                delay(200L)
                val ready = engineMutex.withLock { ReportGuard.isTrusted(reportFixLocked(nowEpochSec())) }
                if (ready) break
            }
        }
        return engineMutex.withLock {
            val nowSec = nowEpochSec()
            val raw = lastKnownCoord ?: _telemetry.value.coordinate
            val fix = reportFixLocked(nowSec)
            if (raw == null || !raw.isValid) {
                ReportDraft.Touch(
                    latitude = 0.0,
                    longitude = 0.0,
                    speedKmh = 0.0,
                    course = -1.0,
                    isTripActive = _tripState.value.isActive,
                    fix = fix,
                    atSec = tappedAtSec,
                    source = source,
                )
            } else {
                val origin = ReportTrack.origin(
                    points = reportTrack.points,
                    touchSec = tappedAtSec,
                    reactionSec = source.reactionSeconds,
                    coordinate = raw,
                    course = lastAcceptedCourse,
                    speedKmh = lastSmoothedSpeedKmh,
                )
                ReportDraft.Touch(
                    latitude = origin.latitude,
                    longitude = origin.longitude,
                    speedKmh = lastSmoothedSpeedKmh,
                    course = origin.course,
                    isTripActive = _tripState.value.isActive,
                    fix = fix,
                    atSec = tappedAtSec,
                    source = source,
                )
            }
        }
    }

    private fun reportFixLocked(nowSec: Double): ReportGuard.Fix {
        val tel = _telemetry.value
        val lastAcc = lastAcceptedFixEpochSec
        val ageSec = lastAcc?.let { max(0.0, nowSec - it) }
        val isSignalStale = tel.isGpsStale ||
            (lastFixEpochSec > 0.0 && (nowSec - lastFixEpochSec) > AppConfig.GPS_STALE_SECONDS)
        return ReportGuard.Fix(
            isCoarse = isPositionCoarse,
            isSignalStale = isSignalStale,
            accuracy = tel.accuracyMeters,
            ageSec = ageSec,
            isContinuous = gpsRunning,
        )
    }

    private fun placeholderTouch(source: ReportDraft.Source): ReportDraft.Touch = ReportDraft.Touch(
        latitude = 0.0,
        longitude = 0.0,
        speedKmh = 0.0,
        course = -1.0,
        isTripActive = false,
        fix = null,
        atSec = nowEpochSec(),
        source = source,
    )

    private fun refusalForReportTouch(touch: ReportDraft.Touch, kind: ReportKind): ReportGuard.Refusal? {
        val point = if (touch.latitude == 0.0 && touch.longitude == 0.0) null else touch.coordinate
        return ReportGuard.check(
            kind = kind,
            coordinate = point,
            speedKmh = touch.speedKmh,
            isTripActive = touch.isTripActive,
            placement = ReportGuard.Placement.BLIND,
            fix = touch.fix,
            lastSent = mobileCameraService?.lastSent,
            nowSec = touch.atSec,
        )
    }

    private fun armReportChoiceTimerLocked(deadlineSec: Double) {
        reportChoiceJob?.cancel()
        val delayMs = max(0L, ((deadlineSec - nowEpochSec()) * 1000.0).toLong())
        reportChoiceJob = scope.launch(Dispatchers.Default) {
            delay(delayMs)
            val effect = reportMutex.withLock {
                val eff = reportDraft.expire(max(nowEpochSec(), deadlineSec))
                publishReportFlowLocked()
                eff
            }
            performReportEffect(effect, speak = true)
        }
    }

    private fun armReportUndoTimerLocked(untilSec: Double) {
        undoReportJob?.cancel()
        val delayMs = max(0L, ((untilSec - nowEpochSec()) * 1000.0).toLong())
        undoReportJob = scope.launch(Dispatchers.Default) {
            delay(delayMs)
            val closed = reportMutex.withLock {
                val didClose = reportDraft.closeUndo(max(nowEpochSec(), untilSec))
                if (didClose) publishReportFlowLocked()
                didClose
            }
            if (closed) {
                engineMutex.withLock {
                    lastSubmittedReportId = null
                    _tripState.value = _tripState.value.copy(canUndoLastReport = false)
                    DrivingServiceBridge.updateUndoReportFlag(false)
                }
            }
        }
    }

    private fun showReportNoticeLocked(text: String, nowSec: Double) {
        val until = nowSec + AppConfig.REPORT_FAILURE_NOTICE_SECONDS
        val notice = ReportNotice(serial = reportDraft.serial, text = text, untilEpochSec = until)
        reportNotice = notice
        reportNoticeJob?.cancel()
        val delayMs = max(0L, (AppConfig.REPORT_FAILURE_NOTICE_SECONDS * 1000.0).toLong())
        reportNoticeJob = scope.launch(Dispatchers.Default) {
            delay(delayMs)
            reportMutex.withLock {
                if (reportNotice?.untilEpochSec == until) {
                    reportNotice = null
                    publishReportFlowLocked()
                }
            }
        }
    }

    private fun clearReportNoticeLocked() {
        if (reportNotice == null) return
        reportNotice = null
        reportNoticeJob?.cancel()
        reportNoticeJob = null
    }

    private fun publishReportFlowLocked() {
        val snap = reportDraft.snapshot()
        _reportFlowState.value = ReportFlowState(
            phase = snap.phase,
            serial = snap.serial,
            isPaused = snap.pausedLeftSec != null,
            origin = snap.origin,
            awaitingFix = reportAwaitingFix,
            notice = reportNotice,
        )
    }

    // ==================== Внутренняя логика поездки ====================

    private suspend fun startTripInternal(manual: Boolean, byCarLink: Boolean): Boolean {
        if (manual) {
            cancelPendingDriverCheck()
        }
        val startedNow = engineMutex.withLock {
            if (_tripState.value.isActive) return@withLock false
            val nowSec = nowEpochSec()
            if (manual) {
                passengerUntilEpochSec = null
                _tripState.value = _tripState.value.copy(isPassengerMode = false)
            }
            tripStartedByCarLink = byCarLink || carLinkService.state.value.isLinked
            tripStartedAutomatically = !manual
            tripBatteryStartPercent = thermalMonitor.state.value.batteryPercent
            tripStartCoord = lastKnownCoord
            tripLastFixCoord = null
            tripLastFixSec = nowSec
            tripLastTrackCoord = null
            tripLastTrackSec = 0.0
            tripTrackFlat.clear()
            tripPassed.clear()
            tripJams.clear()
            activeJamStartSec = null
            activeJamCoord = null
            tripOverLimit = OverLimitTally()
            trafficProbeBuffer.clear()
            trafficProbeBatchStartSec = 0.0
            pendingArrival = null
            autoStopStationarySinceSec = null
            autoStopWalkingSinceSec = null
            autoStopTriggered = false
            speedAutoStartDetector.reset()
            speedDecelerationTracker.reset()
            alertRecall.reset()
            passTracker.reset()
            alertEngine.reset()
            dismissedCameraIds.clear()
            votedTripodIdsThisTrip.clear()
            tripodVoteDelayJob?.cancel()
            tripodVoteDelayJob = null
            _pendingTripodVote.value = null
            lastMovementEpochSec = nowSec
            familyPausedThisTrip = false
            shareService?.resetTripFamilyPause()

            _tripState.value = _tripState.value.copy(
                isActive = true,
                startedAtSec = nowSec,
                distanceMeters = 0.0,
                maxSpeedKmh = 0.0,
                passedCameras = emptyList(),
                isMutedThisTrip = false,
                alertRecall = AlertRecall.Tally(),
            )

            // Переводим маршрут из CHOOSING в GUIDING, если маршрут уже выбран.
            val curRoute = _routeState.value
            if (curRoute.activeRoute != null) {
                _routeState.value = curRoute.copy(
                    phase = NavigationFlow.phase(hasRoute = true, isTripActive = true),
                )
            }

            DrivingServiceBridge.setTripActive(true, manual = manual)
            reconcileActiveTrackingLocked()
            pushOngoingNotificationLocked()
            true
        }

        if (!startedNow) return false

        if (manual) {
            CarLinkStateCache.clearPassengerSession(appContext)
            scope.launch(Dispatchers.IO) {
                runCatching { storage.remove(Storage.Keys.PASSENGER_SESSION_UNTIL) }
                val learned = runCatching { carLinkService.learnCurrentAudioDeviceIfCar() }.getOrDefault(false)
                if (learned) {
                    engineMutex.withLock {
                        if (_tripState.value.isActive) {
                            tripStartedByCarLink = true
                        }
                    }
                }
            }
        }

        settings.setMuteUntilTripEnd(false)
        tripStore.setParkedCar(null)
        alertPlayer.warmUp(activeVoiceLanguage())
        val fromBg = !isAppForeground && !isCarSessionConnected
        val fgsStarted = DrivingForegroundService.start(
            appContext,
            DrivingForegroundService.ACTION_START_TRIP,
            fromBackground = fromBg,
        )
        if (!manual && fromBg && !fgsStarted) {
            // Android 12-16 ограничил фоновый запуск FGS (например, без ACCESS_BACKGROUND_LOCATION):
            // откатываем незащищённую фоновую поездку; уведомление-подсказка уже показано при отсутствии разрешения.
            stopTripInternal(NavigationFlow.TripEnd.PASSENGER, discardIfTiny = true)
            if (HybridLocationProvider.hasBackgroundLocationPermission(appContext)) {
                notificationController.showDriverCheckPrompt(autoStartSeconds = null, startedOptOut = false)
            }
            return false
        }
        if (manual) {
            speakPhrase(VoiceEvent.Phrase.TRIP_STARTED, urgent = false)
        }
        return true
    }

    private suspend fun stopTripInternal(
        end: NavigationFlow.TripEnd,
        discardIfTiny: Boolean = false,
    ) {
        val finishedRecord: TripRecord?
        val endCoord: GeoPoint?
        engineMutex.withLock {
            if (!_tripState.value.isActive) return
            val nowSec = nowEpochSec()
            val curTrip = _tripState.value
            val startSec = curTrip.startedAtSec ?: nowSec

            closeActiveJamLocked(nowSec)

            val durationSec = max(0.0, nowSec - startSec)
            val batteryDrop = tripBatteryStartPercent?.let { startPct ->
                (startPct - thermalMonitor.state.value.batteryPercent).takeIf { it >= 0 }
            }
            val speeds = ArrayList<Double>(tripTrackFlat.size / 3)
            var idx = 2
            while (idx < tripTrackFlat.size) {
                speeds.add(tripTrackFlat[idx])
                idx += 3
            }

            val finalPassed = tripPassed.toList()
            val finalScore = DrivingScore.tripScore(
                passes = finalPassed.map { DrivingScore.Pass(it.speedKmh, it.limitKmh) },
                trackSpeeds = speeds,
            )

            endCoord = lastKnownCoord
            val shouldSave = when {
                discardIfTiny && curTrip.distanceMeters < PASSENGER_DISCARD_MAX_METERS -> false
                end == NavigationFlow.TripEnd.PASSENGER -> false
                else -> curTrip.distanceMeters >= MIN_RECORDED_TRIP_METERS || durationSec >= MIN_RECORDED_TRIP_SECONDS
            }

            finishedRecord = if (shouldSave) {
                TripRecord(
                    id = nowSec,
                    startedAtEpochSec = startSec,
                    endedAtEpochSec = nowSec,
                    distanceMeters = curTrip.distanceMeters,
                    maxSpeedKmh = curTrip.maxSpeedKmh,
                    passed = finalPassed,
                    endLat = endCoord?.lat,
                    endLon = endCoord?.lon,
                    track = if (tripTrackFlat.size >= 6) tripTrackFlat.toList() else null,
                    score = finalScore,
                    endedManually = end == NavigationFlow.TripEnd.MANUAL,
                    batteryDropPercent = batteryDrop,
                    startLat = tripStartCoord?.lat,
                    startLon = tripStartCoord?.lon,
                    work = if (settings.current.workDriverMode) true else null,
                    endedAtDestination = _routeState.value.hasArrived.takeIf { it },
                    jams = tripJams.takeIf { it.isNotEmpty() }?.toList(),
                    overLimit = tripOverLimit.takeIf { it.knownMeters > 0.0 },
                )
            } else {
                null
            }

            _tripState.value = curTrip.copy(
                isActive = false,
                startedAtSec = null,
                isMutedThisTrip = false,
                lastFinishedTrip = finishedRecord ?: curTrip.lastFinishedTrip,
                alertRecall = alertRecall.tally(),
            )

            if (!NavigationFlow.keepsRoute(end)) {
                clearRouteLocked()
            } else if (_routeState.value.activeRoute != null) {
                _routeState.value = _routeState.value.copy(
                    phase = NavigationFlow.phase(hasRoute = true, isTripActive = false),
                )
            }

            pendingArrival = null
            autoStopStationarySinceSec = null
            autoStopWalkingSinceSec = null
            autoStopTriggered = false
            votedTripodIdsThisTrip.clear()
            tripodVoteDelayJob?.cancel()
            tripodVoteDelayJob = null
            _pendingTripodVote.value = null
            speedAutoStartDetector.reset()
            speedDecelerationTracker.reset()
            trafficProbeBuffer.clear()
            trafficProbeBatchStartSec = 0.0
            _familySharingActive.value = false
            shareService?.setFamilySharingActive(false)
            DrivingServiceBridge.setTripActive(false, manual = false)
            notificationController.clearCameraApproaching()
            notificationController.clearDriverCheckPrompt()
            reconcileActiveTrackingLocked()
        }

        motionLogStore.flush()
        settings.setMuteUntilTripEnd(false)
        DrivingForegroundService.stop(appContext)

        if (finishedRecord != null) {
            val prevTrip = tripStore.history.value.firstOrNull()
            val stopCoord = prevTrip?.endCoordinate ?: finishedRecord.startCoordinate
            val savedPlaceCoords = buildList {
                val st = settings.current
                st.homePlace?.coordinate?.let { add(it) }
                st.workPlace?.coordinate?.let { add(it) }
                st.favorites.forEach { add(it.coordinate) }
                (appContext as? HeadlessRuntimeProvider)?.sharedUserStore?.places?.value?.forEach {
                    add(it.coordinate)
                }
            }
            val stopNearSavedPlace = stopCoord != null &&
                savedPlaceCoords.isNotEmpty() &&
                TripMerge.isNearSavedPlace(stopCoord, savedPlaceCoords)
            val stopAtDestination = prevTrip?.endedAtDestination == true

            tripStore.recordTrip(
                trip = finishedRecord,
                endedManually = (end == NavigationFlow.TripEnd.MANUAL),
                stopNearSavedPlace = stopNearSavedPlace,
                stopAtDestination = stopAtDestination,
            )
            runCatching { onTripEndedCallback?.invoke() }
            if (end == NavigationFlow.TripEnd.AUTO) {
                val secret = runCatching { storage.internalLinkSecret() }.getOrNull()
                NotificationController.primeInternalSecret(secret)
                notificationController.showTripSummary(
                    tripId = finishedRecord.id,
                    distanceMeters = finishedRecord.distanceMeters,
                    rating = finishedRecord.score?.roundToInt(),
                    fineRisk = TripHistory.fineRisk(finishedRecord.passed),
                    internalSecret = secret,
                )
            }
        }

        if (!discardIfTiny && end != NavigationFlow.TripEnd.PASSENGER && endCoord != null && settings.current.parkedCarHintEnabled) {
            tripStore.setParkedCar(
                ParkedCar(
                    lat = endCoord.lat,
                    lon = endCoord.lon,
                    parkedAtEpochSec = nowEpochSec(),
                ),
            )
        }

        if (end == NavigationFlow.TripEnd.MANUAL) {
            speakPhrase(VoiceEvent.Phrase.TRIP_ENDED, urgent = false)
        }

        // Перенарезаем фоновые геозоны вокруг точки остановки (если фон включён).
        if (endCoord != null && settings.current.backgroundAlertMode != BackgroundAlertMode.OFF) {
            scope.launch(Dispatchers.IO) {
                val cams = cameraStore.nearestCameras(endCoord, AppConfig.MAX_MONITORED_CAMERA_GEOFENCES)
                geofenceManager.syncGeofences(endCoord, cams, AppConfig.ALERT_RADIUS_METERS)
            }
        }
    }

    private suspend fun confirmDriverFromPromptInternal() {
        cancelPendingDriverCheck()
        engineMutex.withLock {
            passengerUntilEpochSec = null
            _tripState.value = _tripState.value.copy(isPassengerMode = false)
        }
        CarLinkStateCache.clearPassengerSession(appContext)
        scope.launch(Dispatchers.IO) {
            runCatching { storage.remove(Storage.Keys.PASSENGER_SESSION_UNTIL) }
        }
        val learned = runCatching { carLinkService.learnCurrentAudioDeviceIfCar() }.getOrDefault(false)
        if (!_tripState.value.isActive) {
            startTripInternal(manual = true, byCarLink = learned || isCarLinked)
        }
    }

    private suspend fun confirmPassengerFromPromptInternal() {
        cancelPendingDriverCheck()
        val nowSec = nowEpochSec()
        val untilSec = nowSec + AutoStartPolicy.PASSENGER_SESSION_SECONDS
        val (shouldStopActive, discardIfTiny) = engineMutex.withLock {
            passengerUntilEpochSec = untilSec
            tripodVoteDelayJob?.cancel()
            tripodVoteDelayJob = null
            _pendingTripodVote.value = null
            speedAutoStartDetector.reset()
            _tripState.value = _tripState.value.copy(isPassengerMode = true)
            val active = _tripState.value.isActive
            val tiny = active && tripStartedAutomatically && _tripState.value.distanceMeters < PASSENGER_DISCARD_MAX_METERS
            active to tiny
        }
        CarLinkStateCache.savePassengerUntil(appContext, untilSec)
        scope.launch(Dispatchers.IO) {
            runCatching { storage.set(Storage.Keys.PASSENGER_SESSION_UNTIL, untilSec.toLong()) }
        }
        if (shouldStopActive) {
            stopTripInternal(NavigationFlow.TripEnd.PASSENGER, discardIfTiny = discardIfTiny)
        }
    }

    private suspend fun handleMotionOrSpeedDrivingDetected(fromActivity: Boolean) {
        val decision = engineMutex.withLock {
            val nowSec = nowEpochSec()
            expirePassengerIfNeededLocked(nowSec)
            if (_tripState.value.isActive) return@withLock AutoStartPolicy.Decision.Ignore

            val st = settings.current
            val mode = mapAutoStartMode(st.tripStartMode)
            val ownCarConfigured = st.knownCarDevices.isNotEmpty() || st.learnedCarAudioNames.isNotEmpty()
            AutoStartPolicy.evaluateMotionStart(
                mode = mode,
                recognizedCar = isCarLinked,
                isPassenger = _tripState.value.isPassengerMode,
                ownCarConfigured = ownCarConfigured,
            )
        }

        when (decision) {
            AutoStartPolicy.Decision.Ignore -> Unit

            AutoStartPolicy.Decision.StartImmediately -> {
                cancelPendingDriverCheck()
                startTripInternal(manual = false, byCarLink = isCarLinked)
            }

            AutoStartPolicy.Decision.StartWithPassengerOption -> {
                cancelPendingDriverCheck()
                val started = startTripInternal(manual = false, byCarLink = false)
                if (started) {
                    notificationController.showDriverCheckPrompt(
                        autoStartSeconds = null,
                        startedOptOut = true,
                    )
                    showTimedPendingDriverCheck(
                        initial = PendingDriverCheck(
                            autoStartAtEpochSec = null,
                            remainingSeconds = null,
                            isAutoStartedOptOut = true,
                        ),
                        durationSeconds = AUTO_STARTED_OPT_OUT_BANNER_SECONDS,
                    )
                }
            }

            is AutoStartPolicy.Decision.CountdownThenAutoStart -> {
                startDriverCheckCountdown(decision.delaySeconds)
            }

            AutoStartPolicy.Decision.AskOnly -> {
                val alreadyPending = engineMutex.withLock { driverCheckJob?.isActive == true }
                if (alreadyPending) return
                notificationController.showDriverCheckPrompt(
                    autoStartSeconds = null,
                    startedOptOut = false,
                )
                showTimedPendingDriverCheck(
                    initial = PendingDriverCheck(
                        autoStartAtEpochSec = null,
                        remainingSeconds = null,
                        isAutoStartedOptOut = false,
                    ),
                    durationSeconds = ASK_ONLY_BANNER_SECONDS,
                )
            }
        }
    }

    private suspend fun startDriverCheckCountdown(delaySeconds: Int) {
        val totalSec = delaySeconds.coerceAtLeast(1)
        engineMutex.withLock {
            if (_tripState.value.isActive || driverCheckJob?.isActive == true) return
            val autoStartAt = nowEpochSec() + totalSec
            _pendingDriverCheck.value = PendingDriverCheck(
                autoStartAtEpochSec = autoStartAt,
                remainingSeconds = totalSec,
                isAutoStartedOptOut = false,
            )
            notificationController.showDriverCheckPrompt(
                autoStartSeconds = totalSec,
                startedOptOut = false,
            )
            driverCheckJob = scope.launch(Dispatchers.Default) {
                runDriverCheckCountdownLoop(totalSec, autoStartAt)
            }
        }
    }

    private suspend fun runDriverCheckCountdownLoop(totalSec: Int, autoStartAt: Double) {
        val thisJob = currentCoroutineContext()[Job]
        for (remaining in totalSec downTo 1) {
            currentCoroutineContext().ensureActive()
            _pendingDriverCheck.value = PendingDriverCheck(
                autoStartAtEpochSec = autoStartAt,
                remainingSeconds = remaining,
                isAutoStartedOptOut = false,
            )
            delay(1_000L)
        }
        currentCoroutineContext().ensureActive()

        val (stillOwner, shouldCommit) = engineMutex.withLock {
            if (driverCheckJob !== thisJob) return@withLock (false to false)
            val nowSec = nowEpochSec()
            expirePassengerIfNeededLocked(nowSec)
            driverCheckJob = null
            _pendingDriverCheck.value = null
            val commit = if (_tripState.value.isActive) {
                false
            } else {
                val recentSpeedKmh = if (lastFixEpochSec > 0.0 && (nowSec - lastFixEpochSec) <= RECENT_SPEED_MAX_AGE_SEC) {
                    _telemetry.value.speedKmh
                } else {
                    0.0
                }
                AutoStartPolicy.shouldCommitAfterCountdown(
                    inVehicle = motionInVehicle,
                    walking = motionWalking,
                    recentSpeedKmh = recentSpeedKmh,
                    isPassenger = _tripState.value.isPassengerMode,
                )
            }
            true to commit
        }

        if (!stillOwner) return
        notificationController.clearDriverCheckPrompt()

        if (shouldCommit) {
            startTripInternal(manual = false, byCarLink = isCarLinked)
        }
    }

    private suspend fun showTimedPendingDriverCheck(
        initial: PendingDriverCheck,
        durationSeconds: Int,
    ) {
        engineMutex.withLock {
            driverCheckJob?.cancel()
            _pendingDriverCheck.value = initial
            driverCheckJob = scope.launch(Dispatchers.Default) {
                val thisJob = currentCoroutineContext()[Job]
                delay(durationSeconds * 1_000L)
                currentCoroutineContext().ensureActive()
                val cleared = engineMutex.withLock {
                    if (driverCheckJob !== thisJob) {
                        false
                    } else {
                        if (_pendingDriverCheck.value == initial) {
                            _pendingDriverCheck.value = null
                        }
                        driverCheckJob = null
                        true
                    }
                }
                if (cleared && initial.isAutoStartedOptOut) {
                    notificationController.clearDriverCheckPrompt()
                }
            }
        }
    }

    private suspend fun cancelPendingDriverCheck() {
        engineMutex.withLock {
            driverCheckJob?.cancel()
            driverCheckJob = null
            _pendingDriverCheck.value = null
        }
        notificationController.clearDriverCheckPrompt()
    }

    private fun expirePassengerIfNeededLocked(nowSec: Double) {
        val until = passengerUntilEpochSec ?: return
        if (nowSec >= until) {
            passengerUntilEpochSec = null
            CarLinkStateCache.clearPassengerSession(appContext)
            scope.launch(Dispatchers.IO) {
                runCatching { storage.remove(Storage.Keys.PASSENGER_SESSION_UNTIL) }
            }
            if (_tripState.value.isPassengerMode) {
                _tripState.value = _tripState.value.copy(isPassengerMode = false)
            }
        }
    }

    private fun checkAutoStopLocked(speedKmh: Double, nowSec: Double) {
        if (!_tripState.value.isActive || !tripStartedAutomatically || tripStartedByCarLink || autoStopTriggered) {
            autoStopStationarySinceSec = null
            autoStopWalkingSinceSec = null
            return
        }

        val walkingSec = if (motionWalking && speedKmh < AUTO_STOP_WALKING_MAX_SPEED_KMH) {
            val since = autoStopWalkingSinceSec ?: nowSec.also { autoStopWalkingSinceSec = it }
            max(0.0, nowSec - since)
        } else {
            autoStopWalkingSinceSec = null
            0.0
        }

        val stationarySec = if (speedKmh < AUTO_STOP_STATIONARY_MAX_SPEED_KMH) {
            val since = autoStopStationarySinceSec ?: nowSec.also { autoStopStationarySinceSec = it }
            max(0.0, nowSec - since)
        } else {
            autoStopStationarySinceSec = null
            0.0
        }

        if (shouldAutoStopTrip(
                startedAutomatically = tripStartedAutomatically,
                stationarySec = stationarySec,
                walkingSec = walkingSec,
                startedByCarLink = tripStartedByCarLink,
            )
        ) {
            autoStopTriggered = true
            scope.launch(Dispatchers.Default) {
                stopTripInternal(NavigationFlow.TripEnd.AUTO)
            }
        }
    }

    private fun mapAutoStartMode(mode: TripStartMode): AutoStartPolicy.Mode = when (mode) {
        TripStartMode.AUTO -> AutoStartPolicy.Mode.AUTO
        TripStartMode.SMART -> AutoStartPolicy.Mode.SMART
        TripStartMode.CAR_ONLY -> AutoStartPolicy.Mode.CAR_ONLY
        TripStartMode.MANUAL -> AutoStartPolicy.Mode.MANUAL
    }

    private suspend fun handleServiceCommand(cmd: DrivingServiceBridge.Command) {
        when (cmd) {
            DrivingServiceBridge.Command.StartTrip -> startTripInternal(manual = true, byCarLink = false)
            DrivingServiceBridge.Command.StopTrip -> stopTripInternal(NavigationFlow.TripEnd.MANUAL)
            DrivingServiceBridge.Command.ReportRadar -> reportExplicitKind(
                kind = ReportDraft.DEFAULT_KIND,
                source = ReportDraft.Source.LIVE_ACTIVITY,
                speak = true,
            )
            DrivingServiceBridge.Command.UndoReport -> undoLastReport()
            DrivingServiceBridge.Command.ToggleSound -> toggleMuteThisTrip()
            DrivingServiceBridge.Command.ConfirmDriver -> confirmDriverFromPromptInternal()
            DrivingServiceBridge.Command.ConfirmPassenger -> confirmPassengerFromPromptInternal()
            is DrivingServiceBridge.Command.MotionTransition -> {
                motionInVehicle = cmd.inVehicle
                motionWalking = cmd.walking
                motionStill = cmd.still
                if (cmd.inVehicle) {
                    engineMutex.withLock {
                        autoStopStationarySinceSec = null
                        autoStopWalkingSinceSec = null
                    }
                    handleMotionOrSpeedDrivingDetected(fromActivity = true)
                } else if (cmd.walking) {
                    val pending = _pendingDriverCheck.value
                    if (pending != null && !pending.isAutoStartedOptOut) {
                        cancelPendingDriverCheck()
                    }
                }
            }
            is DrivingServiceBridge.Command.BluetoothAclChanged -> {
                carLinkService.handleExternalAclEvent(
                    connected = cmd.connected,
                    deviceName = cmd.name,
                    deviceAddress = cmd.address,
                    isCarAudioClass = cmd.isCarClass,
                )
            }
            is DrivingServiceBridge.Command.CngAnswer -> {
                scope.launch(Dispatchers.IO) {
                    cngService?.reportStatus(cmd.lat, cmd.lon, cmd.kind)
                }
            }
            DrivingServiceBridge.Command.StaleTimeout -> {
                val shouldStop = engineMutex.withLock {
                    if (!_tripState.value.isActive) {
                        false
                    } else {
                        // Стоячие GPS-фиксы в пробке постоянно обновляют noteMovementOrFix();
                        // StaleTimeout останавливает поездку только при реальном отсутствии фиксов от GPS.
                        val fixAgeSec = if (lastFixEpochSec > 0.0) {
                            max(0.0, nowEpochSec() - lastFixEpochSec)
                        } else {
                            Double.POSITIVE_INFINITY
                        }
                        val blackoutThresholdSec = if (tripStartedAutomatically) {
                            DrivingForegroundService.GPS_STALE_WATCHDOG_MS / 1000.0
                        } else {
                            DrivingForegroundService.MANUAL_GPS_BLACKOUT_WATCHDOG_MS / 1000.0
                        }
                        fixAgeSec >= blackoutThresholdSec
                    }
                }
                if (shouldStop) {
                    stopTripInternal(NavigationFlow.TripEnd.AUTO)
                }
            }
        }
    }

    // ==================== Главный конвейер обработки GPS-фикса ====================

    private fun processFixLocked(rawFix: LocationFilter.Fix) {
        val nowSec = nowEpochSec()
        val outcome = locationFilter.process(rawFix, nowSec)
        if (outcome !is LocationFilter.Outcome.Accepted) {
            val rejected = outcome as LocationFilter.Outcome.Rejected
            val acceptedAt = lastAcceptedFixEpochSec
            val positionIsOld = lastKnownCoord == null ||
                acceptedAt == null ||
                (nowSec - acceptedAt) > AppConfig.GPS_STALE_SECONDS
            if (rejected.reason != LocationFilter.RejectReason.TELEPORT &&
                rawFix.horizontalAccuracy.isFinite() &&
                rawFix.horizontalAccuracy > 0.0 &&
                rawFix.coordinate.isValid &&
                positionIsOld
            ) {
                isPositionCoarse = true
                coarseAccuracyMeters = rawFix.horizontalAccuracy
                lastKnownCoord = rawFix.coordinate
                _telemetry.value = _telemetry.value.copy(
                    coordinate = rawFix.coordinate,
                    snappedCoordinate = rawFix.coordinate,
                    accuracyMeters = rawFix.horizontalAccuracy,
                )
            }
            return
        }

        isPositionCoarse = false
        coarseAccuracyMeters = -1.0
        lastAcceptedFixEpochSec = nowSec

        val fix = outcome.fix
        val coord = fix.coordinate
        reportTrack.append(coord, fix.timestampSec)
        val rawKmh = if (outcome.trustedSpeedMps >= 0.0) outcome.trustedSpeedMps * 3.6 else -1.0
        val speedAccKmh = if (fix.speedAccuracy >= 0.0) fix.speedAccuracy * 3.6 else -1.0

        standstill.update(
            coordinate = coord,
            rawKmh = rawKmh,
            speedAccuracyKmh = speedAccKmh,
            accuracy = fix.horizontalAccuracy,
            course = outcome.trustedCourse,
            atSec = nowSec,
        )

        val smoothedKmh = when {
            standstill.isStopped -> {
                speedSmoother.reset()
                0.0
            }
            rawKmh >= 0.0 -> speedSmoother.update(rawKmh, speedAccKmh, nowSec)
            else -> lastSmoothedSpeedKmh
        }
        speedDecelerationTracker.record(smoothedKmh, nowSec)

        lastFixEpochSec = nowSec
        lastKnownCoord = coord
        lastSmoothedSpeedKmh = smoothedKmh
        // Любой принятый валидный GPS-фикс (включая стояние 0 км/ч в пробке / на АГНКС) сбрасывает сторож GPS.
        DrivingServiceBridge.noteMovementOrFix()
        if (rawKmh >= 0.0) {
            lastSpeedEpochSec = nowSec
            lastSpeedCoord = coord
        }
        if (smoothedKmh >= AppConfig.MOVEMENT_SEEN_SPEED_KMH) {
            lastMovementEpochSec = nowSec
        }

        val effectiveCourse = when {
            standstill.isStopped && standstill.anchorCourse >= 0.0 -> standstill.anchorCourse
            outcome.trustedCourse >= 0.0 -> outcome.trustedCourse
            else -> lastAcceptedCourse
        }
        if (outcome.trustedCourse >= 0.0) {
            lastAcceptedCourse = outcome.trustedCourse
        }

        // Скользящая средняя скорость для ContextDetector
        speedSamples.addLast(smoothedKmh)
        while (speedSamples.size > AVG_SPEED_WINDOW) speedSamples.removeFirst()
        val avgSpeedKmh = if (speedSamples.isEmpty()) 0.0 else speedSamples.average()

        // Сохраняем фикс в журнал для тихого фона (не чаще чем раз в ~5 с)
        expirePassengerIfNeededLocked(nowSec)
        if (!_tripState.value.isActive) {
            motionLogStore.recordFix(fix)
            val speedTriggered = speedAutoStartDetector.update(
                lat = coord.lat,
                lon = coord.lon,
                speedKmh = smoothedKmh,
                accuracyMeters = fix.horizontalAccuracy,
                timestampSec = fix.timestampSec,
            )
            if (speedTriggered) {
                scope.launch(Dispatchers.Default) {
                    handleMotionOrSpeedDrivingDetected(fromActivity = false)
                }
            }
        } else if (tripStartedAutomatically && !tripStartedByCarLink) {
            checkAutoStopLocked(smoothedKmh, nowSec)
        }

        // 1. Поиск лимита дороги и прижим к геометрии (RoadSnapper)
        val limitIdx = speedLimitService.limitIndex.value
        val roadHit = if (limitIdx != null && effectiveCourse >= 0.0) {
            limitIdx.matchHit(coord, effectiveCourse)
        } else {
            null
        }
        val snapped = roadSnapper.update(effectiveCourse, roadHit)
        val displayCoord = displayPositionSmoother.update(
            raw = coord,
            snapped = snapped?.coordinate,
            isStopped = standstill.isStopped,
            anchor = standstill.anchor,
        )
        val displayCourse = headingSmoother.update(
            rawCourse = snapped?.courseDegrees ?: effectiveCourse,
            speedKmh = smoothedKmh,
            isStopped = standstill.isStopped,
            isSnappedToRoad = snapped != null,
        )

        val roadLimit = roadHit?.limit ?: limitIdx?.limitNear(coord)
        val assumedLimit = if (roadLimit == null) roadHit?.cls?.assumedLimitKmhOffline else null
        var enforcedLimit = if (settings.current.speedLimitsEnabled) {
            EnforcedLimit.applied(roadLimit ?: assumedLimit)
        } else {
            null
        }
        var isLimitAssumed = roadLimit == null && assumedLimit != null

        // 2. Активный маршрут: проекция, срез линии, ETA, манёвры, перестроение
        val routeProj = updateRouteProgressLocked(coord, displayCourse, smoothedKmh, fix.horizontalAccuracy, nowSec)

        // 3. Ближайшие камеры + контекст город/трасса + 5 гейтов LocationGates
        val rawCameras = cameraStore.nearestCameras(coord, AppConfig.TRACKED_CAMERAS_LIMIT, nowSec.toLong())
        val filteredCameras = filterCamerasBySettings(rawCameras, settings.current.cameraFilter)
        val nearbyDensityCount = filteredCameras.count {
            GeoMath.fastDistance(coord.lat, coord.lon, it.lat, it.lon) <= AppConfig.MAX_DYNAMIC_RADIUS_METERS
        }
        val detectedContext = when (settings.current.alertMode) {
            AlertMode.CITY -> AlertContext.CITY
            AlertMode.HIGHWAY -> AlertContext.HIGHWAY
            AlertMode.AUTO -> contextDetector.update(roadLimit, avgSpeedKmh, nearbyDensityCount, nowSec)
        }

        val gateSituation = LocationGates.Situation(
            coordinate = coord,
            course = displayCourse,
            speedKmh = smoothedKmh,
            horizontalAccuracy = fix.horizontalAccuracy,
            context = detectedContext,
        )

        val candidates = filteredCameras.map { cam ->
            val dist = GeoMath.fastDistance(coord.lat, coord.lon, cam.lat, cam.lon)
            val routeRemaining = if (dist <= AppConfig.TRACKED_COVERAGE_METERS) {
                routeCameraRemainingMeters(cam, routeProj)
            } else {
                null
            }
            LocationGates.Candidate(
                camera = cam,
                distance = dist,
                onRoute = routeRemaining != null,
                remainingRouteMeters = routeRemaining,
            )
        }

        // Очищаем dismissedCameraIds, если уже уехали за пределы радиуса
        val effectiveRadius = AlertPolicy.effectiveRadius(smoothedKmh, AppConfig.ALERT_RADIUS_METERS, detectedContext)
        dismissedCameraIds.removeAll { id ->
            val c = candidates.firstOrNull { it.camera.id == id }
            c == null || c.distance > effectiveRadius + AppConfig.ALERT_EXIT_HYSTERESIS_METERS
        }

        // Собираем статистику AlertRecall для траверза
        for (c in candidates) {
            if (c.distance <= AppConfig.ALERT_TRAVERSE_METERS) {
                val verdict = LocationGates.evaluate(c.camera, gateSituation, c.onRoute, c.remainingRouteMeters)
                alertRecall.noteTraverse(c.camera.id, AlertRecall.traverseEvidence(verdict, fix.horizontalAccuracy))
            }
        }

        val alertIdx = LocationGates.nearestOursIndex(candidates, gateSituation)
        val heldIdx = nearestDisplayHold.update(candidates, alertIdx, gateSituation, nowSec)
        val nearestCand = alertIdx?.let { candidates[it] }
        val displayCand = (heldIdx ?: alertIdx)?.let { candidates[it] }

        // 4. Конечный автомат приближения (AlertEngine)
        val alertTarget = nearestCand?.takeIf { it.camera.id !in dismissedCameraIds }
        val alertOut = alertEngine.tick(
            nearestCamera = alertTarget?.camera,
            distanceMeters = alertTarget?.distance ?: Double.POSITIVE_INFINITY,
            effectiveRadius = effectiveRadius,
            speedKmh = smoothedKmh,
            course = displayCourse,
            position = coord,
            nowSec = nowSec,
        )

        alertOut.passedCameraId?.let { passedId ->
            alertRecall.notePassed(passedId)
            notificationController.clearCameraApproaching()
            maybeScheduleTripodVoteLocked(
                passedId = passedId,
                candidates = candidates,
                displayCourse = displayCourse,
            )
        }

        val firedLevel = alertOut.firedLevel
        val approachingCam = alertOut.approachingCamera
        // Лимит самой камеры из базы v15: при наличии берётся строжайший из
        // дорожного и камерного (паритет с iOS SpeedLimitService).
        val cameraSpeedLimit = (approachingCam ?: displayCand?.camera)?.speedLimit?.takeIf { it > 0 }
        if (cameraSpeedLimit != null && settings.current.speedLimitsEnabled) {
            val combined = roadLimit?.let { minOf(it, cameraSpeedLimit) } ?: cameraSpeedLimit
            enforcedLimit = EnforcedLimit.applied(combined)
            isLimitAssumed = false
        }
        var voicePlan = VoiceDirector.Plan.SILENT
        val tolKmh = settings.current.overspeedToleranceKmh.toDouble()

        if (approachingCam != null && firedLevel != null) {
            alertRecall.noteAlert(approachingCam.id, alertOut.distanceMeters)
            val tripMuted = _tripState.value.isMutedThisTrip || _tripState.value.isPassengerMode
            if (!tripMuted) {
                val over = enforcedLimit?.let { smoothedKmh - it.toDouble() }
                val isNight = !Sun.isDaytime(coord, nowSec)
                voicePlan = VoiceDirector.decide(
                    VoiceDirector.Situation(
                        mode = mapVoiceMode(settings.current.voiceMode),
                        context = detectedContext,
                        isSudden = approachingCam.kind.isSudden,
                        isFamiliar = isCameraFamiliarForVoice(
                            cameraId = approachingCam.id,
                            smartSilenceEnabled = settings.current.smartSilenceEnabled,
                            familiarCameraIds = familiarCameraIds,
                        ),
                        overKmh = over,
                        limitKmh = enforcedLimit,
                        isCrawling = smoothedKmh < AppConfig.VOICE_MIN_SPEED_KMH && !approachingCam.kind.isSudden,
                        isFirst = alertOut.isFirstAlertForCamera,
                        isNight = effectiveNightVoiceFlag(
                            isNightTime = isNight,
                            nightVoiceEnabled = settings.current.nightVoiceEnabled,
                        ),
                        toleranceKmh = tolKmh,
                    ),
                )

                val voiceMode = mapVoiceMode(settings.current.voiceMode)
                val decelKmhPerSec = speedDecelerationTracker.decelerationKmhPerSec(nowSec)
                val exceedsLimit = over != null && over > tolKmh
                if (CameraBeepPolicy.shouldVibrate(
                        mode = voiceMode,
                        firedLevel = firedLevel,
                        voicePlan = voicePlan,
                        exceedsLimit = exceedsLimit,
                        isSudden = approachingCam.kind.isSudden,
                    )
                ) {
                    alertPlayer.vibrate(firedLevel)
                }
                if (CameraBeepPolicy.shouldBeep(
                        mode = voiceMode,
                        firedLevel = firedLevel,
                        voicePlan = voicePlan,
                        isSudden = approachingCam.kind.isSudden,
                        overKmh = over,
                        toleranceKmh = tolKmh,
                        decelerationKmhPerSec = decelKmhPerSec,
                    )
                ) {
                    alertPlayer.beep(firedLevel)
                }
                if (alertOut.isFirstAlertForCamera && voicePlan.voice != VoiceDirector.Voice.NONE) {
                    val relBearing = relativeBearing(coord, approachingCam.coordinate, displayCourse)
                    speakCameraAlert(
                        camera = approachingCam,
                        distanceMeters = alertOut.distanceMeters,
                        relativeBearing = relBearing,
                        onRoute = alertTarget?.onRoute == true,
                        speedKmh = smoothedKmh,
                        limitKmh = enforcedLimit,
                        plan = voicePlan,
                        toleranceKmh = tolKmh,
                    )
                }
                notificationController.showCameraApproaching(
                    camera = approachingCam,
                    distanceMeters = AlertPolicy.spokenDistanceMeters(alertOut.distanceMeters),
                    limitKmh = enforcedLimit,
                    quietMode = false,
                    lockScreenPrivate = settings.current.lockScreenPrivate,
                )
            }
        }

        // 5. Устойчивое превышение скорости (OverspeedRun)
        val limitThreshold = enforcedLimit?.let { it + tolKmh }
        val isOverspeeding = limitThreshold != null && smoothedKmh > limitThreshold
        overspeedRun.note(smoothedKmh, isOverspeeding, nowSec)
        val sustainSec = if (approachingCam != null) {
            AppConfig.OVERSPEED_SUSTAIN_NEAR_CAMERA_SECONDS
        } else {
            AppConfig.OVERSPEED_SUSTAIN_SECONDS
        }
        if (limitThreshold != null &&
            isOverspeeding &&
            overspeedRun.isSustained(limitThreshold, sustainSec, nowSec) &&
            shouldSpeakStandaloneOverspeed(approachingCam != null, voicePlan, nowSec)
        ) {
            lastOverspeedSpeechSec = nowSec
            speakPhrase(VoiceEvent.Phrase.OVERSPEED, urgent = true)
        }

        // 6. Смена лимита впереди (LimitAhead) и пробка впереди (JamAhead)
        val (badgeMeters, badgeLimit) = checkLimitAheadLocked(
            coord = coord,
            course = displayCourse,
            currentLimit = enforcedLimit,
            speedKmh = smoothedKmh,
            tolKmh = tolKmh,
            routeAlong = routeProj?.along,
            nowSec = nowSec,
        )
        val jam = checkJamAheadLocked(coord, displayCourse, nowSec)

        // 7. Проезд камер (PassTracker) и накопление поездки
        if (_tripState.value.isActive) {
            updateTripAccumulatorsLocked(
                coord = coord,
                speedKmh = smoothedKmh,
                course = displayCourse,
                candidates = candidates,
                enforcedLimit = enforcedLimit,
                roadLimit = roadLimit,
                limitAssumed = isLimitAssumed,
                nowSec = nowSec,
            )
        }

        // 8. Относительный пеленг для стрелки на HUD
        val dispCam = displayCand?.camera
        val dispDist = displayCand?.distance ?: Double.POSITIVE_INFINITY
        val rawRelBearing = if (dispCam != null && displayCourse >= 0.0) {
            relativeBearing(coord, dispCam.coordinate, displayCourse)
        } else {
            0.0
        }
        val smoothRelBearing = if (dispCam != null) angleSmoother.update(rawRelBearing) else 0.0
        val direction = CameraDirection.classify(smoothRelBearing)

        // 9. Публикуем гранулярные StateFlow
        _telemetry.value = LiveTelemetry(
            coordinate = coord,
            snappedCoordinate = displayCoord,
            course = displayCourse,
            speedKmh = smoothedKmh,
            rawSpeedKmh = max(0.0, rawKmh),
            isStopped = standstill.isStopped,
            accuracyMeters = fix.horizontalAccuracy,
            isGpsStale = false,
            currentLimitKmh = enforcedLimit,
            limitAssumed = isLimitAssumed,
            isOverspeeding = isOverspeeding,
            alertContext = detectedContext,
        )

        _alertState.value = LiveAlertState(
            nearestCamera = nearestCand?.camera,
            displayCamera = dispCam,
            distanceMeters = dispDist,
            level = alertOut.level,
            relativeBearing = smoothRelBearing,
            direction = direction,
            isApproaching = approachingCam != null,
            limitAheadBadgeMeters = badgeMeters,
            limitAheadValue = badgeLimit,
            jamAhead = jam,
            effectiveRadiusMeters = effectiveRadius,
        )

        // 10. Адаптивный GPS-тир и обновление живого уведомления
        updateAdaptiveGpsTierLocked(dispDist, smoothedKmh, nowSec)
        if (_tripState.value.isActive) {
            pushOngoingNotificationLocked()
        } else {
            maybeSyncGeofencesInBackgroundLocked(coord, filteredCameras)
        }
    }

    private fun housekeepingTickLocked() {
        val nowSec = nowEpochSec()
        expirePassengerIfNeededLocked(nowSec)
        val pendingVote = _pendingTripodVote.value
        if (pendingVote != null && nowSec >= pendingVote.expiresAtEpochSec) {
            _pendingTripodVote.value = null
        }
        if (_tripState.value.isActive && tripStartedAutomatically && !tripStartedByCarLink) {
            checkAutoStopLocked(_telemetry.value.speedKmh, nowSec)
        }
        if (lastFixEpochSec <= 0.0) return

        val sinceFix = max(0.0, nowSec - lastFixEpochSec)
        val stale = sinceFix >= AppConfig.GPS_STALE_SECONDS

        val movedSinceSpeed = if (lastKnownCoord != null && lastSpeedCoord != null) {
            GeoMath.fastDistance(lastKnownCoord!!, lastSpeedCoord!!)
        } else {
            0.0
        }
        val curTel = _telemetry.value
        val cappedKmh = SpeedBound.capped(
            kmh = curTel.speedKmh,
            distanceFilter = currentGpsRequest.distanceFilterMeters,
            secondsSinceFix = sinceFix,
            secondsSinceSpeed = if (lastSpeedEpochSec > 0.0) max(0.0, nowSec - lastSpeedEpochSec) else null,
            movedSinceSpeed = movedSinceSpeed,
            accuracy = if (curTel.accuracyMeters.isFinite()) curTel.accuracyMeters else 0.0,
            motionStationary = curTel.isStopped,
        )

        if (stale != curTel.isGpsStale || cappedKmh != curTel.speedKmh) {
            lastSmoothedSpeedKmh = cappedKmh
            _telemetry.value = curTel.copy(
                speedKmh = cappedKmh,
                isStopped = curTel.isStopped || cappedKmh < 1.0,
                isGpsStale = stale,
            )
            if (_tripState.value.isActive) {
                pushOngoingNotificationLocked()
            }
        }

        // Обновляем ETA-часы, если есть активный маршрут
        val curRoute = _routeState.value
        if (curRoute.activeRoute != null && !curRoute.hasArrived) {
            val nextArrival = ArrivalClock.next(
                shownSec = curRoute.arrivalEpochSec,
                rawSec = ArrivalClock.raw(nowSec, curRoute.remainingSeconds),
                sameRoute = true,
            )
            if (nextArrival != curRoute.arrivalEpochSec) {
                _routeState.value = curRoute.copy(arrivalEpochSec = nextArrival)
            }
        }

        // Автозавершение поездки после прибытия (ArrivalFinish)
        val arrival = pendingArrival
        if (arrival != null && _tripState.value.isActive) {
            val decision = ArrivalFinish.decide(
                ArrivalFinish.Situation(
                    arrival = arrival,
                    nowSec = nowSec,
                    isTripActive = _tripState.value.isActive,
                    startsByItself = tripStartedAutomatically || tripStartedByCarLink,
                    hasNewRoute = curRoute.activeRoute != null && !curRoute.hasArrived,
                    speedKmh = _telemetry.value.speedKmh,
                    lastMovementAtSec = lastMovementEpochSec,
                    here = lastKnownCoord,
                ),
            )
            when (decision) {
                is ArrivalFinish.Decision.Finish -> {
                    pendingArrival = null
                    scope.launch(Dispatchers.Default) { stopTripInternal(NavigationFlow.TripEnd.AUTO) }
                }
                ArrivalFinish.Decision.Drop -> pendingArrival = null
                is ArrivalFinish.Decision.Wait -> Unit
            }
        }
    }

    // ==================== Маршрут, манёвры и перестроение ====================

    private fun applyRouteOptionsLocked(
        options: List<RouteOption>,
        selectedIndex: Int,
        to: GeoPoint,
        label: String?,
    ) {
        val chosen = options.getOrNull(selectedIndex) ?: return
        val line = RouteCut.Line(chosen.points)
        activeRouteLine = line
        scheduleRouteCameraPrecomputeLocked(line)
        routeHintSegment = 0
        rerouteGate.reset()
        announcedManeuverKeys.clear()
        pendingArrival = null

        val nowSec = nowEpochSec()
        val lineLen = activeRouteLine?.length ?: chosen.distanceMeters
        val window = RouteCut.window(current = null, cut = 0.0, routeLength = lineLen)
        val arrival = ArrivalClock.next(
            shownSec = null,
            rawSec = ArrivalClock.raw(nowSec, chosen.durationSeconds),
            sameRoute = false,
        )
        val firstStep = chosen.steps.firstOrNull { it.distanceAlongMeters > 10.0 } ?: chosen.steps.firstOrNull()

        _routeState.value = LiveRouteState(
            phase = NavigationFlow.phase(hasRoute = true, isTripActive = _tripState.value.isActive),
            destination = to,
            destinationLabel = label,
            alternatives = options,
            selectedIndex = selectedIndex,
            activeRoute = chosen,
            remainingMeters = chosen.distanceMeters,
            remainingSeconds = chosen.durationSeconds,
            arrivalEpochSec = arrival,
            nextManeuver = firstStep,
            distanceToManeuverMeters = firstStep?.distanceAlongMeters ?: chosen.distanceMeters,
            laneHint = firstStep?.lanes.orEmpty(),
            routeCutWindow = window,
            routeAlongMeters = 0.0,
            isRerouting = false,
            isBuildingRoute = false,
            isOfflineRoute = chosen.isOffline,
            hasArrived = false,
            routeError = null,
        )
    }

    private fun clearRouteLocked() {
        routeCameraPrecomputeJob?.cancel()
        routeCameraPrecomputeJob = null
        cameraAlongRouteCache = null
        activeRouteLine = null
        activeRouteStop = null
        routeHintSegment = 0
        rerouteGate.reset()
        announcedManeuverKeys.clear()
        _routeState.value = LiveRouteState(phase = NavigationFlow.Phase.FREE)
    }

    /**
     * Один раз на `Dispatchers.Default` предвычисляет проекцию камер внутри коридора маршрута,
     * чтобы 1 Гц цикл `routeCameraRemainingMeters(...)` выполнялся за O(1).
     */
    private fun scheduleRouteCameraPrecomputeLocked(line: RouteCut.Line) {
        routeCameraPrecomputeJob?.cancel()
        val coords = line.coordinates
        if (coords.size < 2) {
            cameraAlongRouteCache = null
            return
        }

        var minLat = Double.POSITIVE_INFINITY
        var maxLat = Double.NEGATIVE_INFINITY
        var minLon = Double.POSITIVE_INFINITY
        var maxLon = Double.NEGATIVE_INFINITY
        for (pt in coords) {
            minLat = min(minLat, pt.lat)
            maxLat = max(maxLat, pt.lat)
            minLon = min(minLon, pt.lon)
            maxLon = max(maxLon, pt.lon)
        }
        val midLat = (minLat + maxLat) * 0.5
        val padLat = (AppConfig.CORRIDOR_CITY_METERS + 50.0) / 111_000.0
        val padLon = padLat / max(0.2, cos(Math.toRadians(midLat)))
        val cache = RouteCameraProjectionCache(
            line = line,
            minLat = minLat - padLat,
            maxLat = maxLat + padLat,
            minLon = minLon - padLon,
            maxLon = maxLon + padLon,
        )
        cameraAlongRouteCache = cache

        routeCameraPrecomputeJob = scope.launch(Dispatchers.Default) {
            val nearby = cameraStore.camerasInBounds(
                minLat = cache.minLat,
                maxLat = cache.maxLat,
                minLon = cache.minLon,
                maxLon = cache.maxLon,
            )
            for (cam in nearby) {
                if (!isActive || cameraAlongRouteCache !== cache) return@launch
                val camProj = RouteProjection.project(
                    point = cam.coordinate,
                    coords = line.coordinates,
                    mercator = line.points,
                    cumulative = line.cumulative,
                    hintSegment = 0,
                    allowFullScan = true,
                )
                val value = if (camProj.deviationMeters <= AppConfig.CORRIDOR_CITY_METERS) {
                    camProj.along
                } else {
                    Double.NaN
                }
                cache.alongByCameraId[cam.id] = value
            }
        }
    }

    private fun updateRouteProgressLocked(
        coord: GeoPoint,
        course: Double,
        speedKmh: Double,
        accuracy: Double,
        nowSec: Double,
    ): RouteProjection.Result? {
        val route = _routeState.value.activeRoute ?: return null
        val line = activeRouteLine ?: return null
        if (_routeState.value.hasArrived) return null

        var proj = RouteProjection.project(
            point = coord,
            coords = line.coordinates,
            mercator = line.points,
            cumulative = line.cumulative,
            hintSegment = routeHintSegment,
            allowFullScan = false,
            course = course,
        )
        if (proj.deviationMeters > AppConfig.REROUTE_DEVIATION_METERS) {
            proj = RouteProjection.project(
                point = coord,
                coords = line.coordinates,
                mercator = line.points,
                cumulative = line.cumulative,
                hintSegment = 0,
                allowFullScan = true,
                course = course,
            )
        }
        routeHintSegment = proj.segmentIndex

        val remainingMeters = max(0.0, line.length - proj.along)
        val fractionLeft = if (line.length > 0.0) (remainingMeters / line.length).coerceIn(0.0, 1.0) else 0.0
        val remainingSeconds = route.durationSeconds * fractionLeft
        val nextArrival = ArrivalClock.next(
            shownSec = _routeState.value.arrivalEpochSec,
            rawSec = ArrivalClock.raw(nowSec, remainingSeconds),
            sameRoute = true,
        )
        val nextWindow = RouteCut.window(
            current = _routeState.value.routeCutWindow,
            cut = proj.along,
            routeLength = line.length,
        )

        // Ближайший манёвр и подсказка полос (OSRM + подписанный LaneOverlay)
        val nextStep = route.steps.firstOrNull { it.distanceAlongMeters > proj.along + MANEUVER_PASS_MARGIN_METERS }
        val distToManeuver = nextStep?.let { max(0.0, it.distanceAlongMeters - proj.along) } ?: remainingMeters
        val laneHints = resolveLaneHints(nextStep, course)

        // Проверка прибытия
        val dest = _routeState.value.destination
        val distToDest = dest?.let { GeoMath.fastDistance(coord, it) } ?: remainingMeters
        val arrived = remainingMeters <= ARRIVAL_REMAINING_METERS || distToDest <= ARRIVAL_DIRECT_METERS

        if (arrived) {
            pendingArrival = ArrivalFinish.Arrival(
                atSec = nowSec,
                destination = dest,
                point = coord,
            )
            _routeState.value = _routeState.value.copy(
                remainingMeters = 0.0,
                remainingSeconds = 0.0,
                routeAlongMeters = line.length,
                routeCutWindow = nextWindow,
                hasArrived = true,
                nextManeuver = null,
                laneHint = emptyList(),
            )
            if (settings.current.routeVoiceEnabled && !_tripState.value.isMutedThisTrip) {
                speakPhrase(VoiceEvent.Phrase.ARRIVED, urgent = false)
            }
            return proj
        }

        // Голосовые подсказки манёвров (850 м / 280 м / 45 м)
        if (_routeState.value.phase == NavigationFlow.Phase.GUIDING &&
            nextStep != null &&
            settings.current.routeVoiceEnabled &&
            !_tripState.value.isMutedThisTrip &&
            !_tripState.value.isPassengerMode
        ) {
            maybeAnnounceManeuverLocked(nextStep, distToManeuver)
        }

        // Проверка ухода с маршрута (RerouteGate + SPRT)
        if (_routeState.value.phase == NavigationFlow.Phase.GUIDING && !_routeState.value.isRerouting) {
            val devLimit = if (route.isOffline) AppConfig.OFFLINE_ROUTE_REROUTE_METERS else AppConfig.REROUTE_DEVIATION_METERS
            val drift = if (route.isOffline) null else RerouteGate.driftLimit(accuracy)
            val heading = RerouteGate.Heading(
                along = proj.along,
                against = RerouteGate.isAgainst(course, speedKmh, proj.segmentBearing),
            )
            val motion = OffRouteSprt.Motion(
                accuracy = accuracy,
                speedKmh = speedKmh,
                courseError = RerouteGate.courseError(course, proj.segmentBearing),
            )
            if (rerouteGate.note(proj.deviationMeters, nowSec, limit = devLimit, drift = drift, heading = heading, motion = motion)) {
                triggerRerouteLocked(coord, course)
            }
        }

        _routeState.value = _routeState.value.copy(
            remainingMeters = remainingMeters,
            remainingSeconds = remainingSeconds,
            arrivalEpochSec = nextArrival,
            nextManeuver = nextStep,
            distanceToManeuverMeters = distToManeuver,
            laneHint = laneHints,
            routeCutWindow = nextWindow,
            routeAlongMeters = proj.along,
        )
        return proj
    }

    private fun triggerRerouteLocked(from: GeoPoint, course: Double) {
        val dest = _routeState.value.destination ?: return
        val label = _routeState.value.destinationLabel
        val stop = activeRouteStop
        _routeState.value = _routeState.value.copy(isRerouting = true)
        routeBuildJob?.cancel()
        routeBuildJob = scope.launch(Dispatchers.Default) {
            val res = routeClient.buildRoutes(
                from = from,
                to = dest,
                stop = stop,
                headingDeg = course.takeIf { it >= 0.0 },
                alternatives = false,
            )
            engineMutex.withLock {
                when (res) {
                    is RouteFetchResult.Success -> {
                        rerouteGate.noteSuccess()
                        applyRouteOptionsLocked(res.options, selectedIndex = 0, to = dest, label = label)
                        if (settings.current.routeVoiceEnabled && !_tripState.value.isMutedThisTrip) {
                            speakPhrase(VoiceEvent.Phrase.REROUTED, urgent = false)
                        }
                    }
                    else -> {
                        rerouteGate.noteFailure()
                        _routeState.value = _routeState.value.copy(isRerouting = false)
                    }
                }
            }
        }
    }

    private fun resolveLaneHints(step: RouteStep?, course: Double): List<LaneHint> {
        if (step == null) return emptyList()
        if (step.lanes.isNotEmpty()) return step.lanes
        val overlay = laneOverlayService?.overlay?.value ?: return emptyList()
        val approachBearing = if (step.bearingBefore >= 0.0) step.bearingBefore else course
        return overlay.lanesAt(step.location, approachBearing, step.maneuverKind).orEmpty()
    }

    private fun maybeAnnounceManeuverLocked(step: RouteStep, distanceMeters: Double) {
        val action = mapManeuverAction(step) ?: return
        val threshold = when {
            distanceMeters <= AppConfig.MANEUVER_NOW_CALL_METERS -> "now"
            distanceMeters <= AppConfig.MANEUVER_NEAR_CALL_METERS -> "near"
            distanceMeters <= AppConfig.MANEUVER_FAR_CALL_METERS -> "far"
            else -> return
        }
        val key = "${step.distanceAlongMeters.roundToInt()}_$threshold"
        if (!announcedManeuverKeys.add(key)) return

        val spokenMeters = if (threshold == "now") null else AlertPolicy.spokenDistanceMeters(distanceMeters)
        val event = VoiceEvent.Maneuver(VoiceEvent.ManeuverCall(action = action, meters = spokenMeters))
        val lang = activeVoiceLanguage()
        val fallback = VoicePhraseFormatter.maneuverText(step.maneuverKind, step.roundaboutExit, spokenMeters, lang)
        alertPlayer.speak(
            event = event,
            fallbackText = fallback,
            language = lang,
            urgent = false,
            voicePackId = activeVoicePackId(lang),
        )
    }

    // ==================== Поездные аккумуляторы, LimitAhead, JamAhead ====================

    private fun updateTripAccumulatorsLocked(
        coord: GeoPoint,
        speedKmh: Double,
        course: Double,
        candidates: List<LocationGates.Candidate>,
        enforcedLimit: Int?,
        roadLimit: Int?,
        limitAssumed: Boolean,
        nowSec: Double,
    ) {
        var addedMeters = 0.0
        val prevCoord = tripLastFixCoord
        if (prevCoord != null) {
            val step = GeoMath.fastDistance(prevCoord, coord)
            val dt = max(0.1, nowSec - tripLastFixSec)
            val impliedSpeedMps = step / dt
            if (step <= AppConfig.TRIP_MAX_STEP_METERS && impliedSpeedMps <= AppConfig.TRIP_GAP_MAX_SPEED_MPS) {
                addedMeters = step
            }
        }
        tripLastFixCoord = coord
        tripLastFixSec = nowSec
        if (tripStartCoord == null) tripStartCoord = coord

        // Учёт доли пути с превышением лимита
        if (addedMeters > 0.0 && enforcedLimit != null && !limitAssumed) {
            val over = speedKmh > enforcedLimit + FineSchedule.TOLERANCE_KMH
            tripOverLimit = tripOverLimit + OverLimitTally(
                knownMeters = addedMeters,
                overMeters = if (over) addedMeters else 0.0,
            )
        }

        // Запись прореженного трека ([lat, lon, speedKmh])
        val trackDist = tripLastTrackCoord?.let { GeoMath.fastDistance(it, coord) } ?: Double.POSITIVE_INFINITY
        if (trackDist >= TRACK_POINT_MIN_METERS || (nowSec - tripLastTrackSec) >= TRACK_POINT_MIN_SECONDS) {
            tripTrackFlat.add(coord.lat)
            tripTrackFlat.add(coord.lon)
            tripTrackFlat.add(speedKmh)
            tripLastTrackCoord = coord
            tripLastTrackSec = nowSec
        }

        // Учёт пробок в поездке
        if (speedKmh < TRIP_JAM_SPEED_KMH && !standstill.isStopped) {
            if (activeJamStartSec == null) {
                activeJamStartSec = nowSec
                activeJamCoord = coord
            }
        } else if (speedKmh >= TRIP_JAM_EXIT_SPEED_KMH) {
            closeActiveJamLocked(nowSec)
        }

        // PassTracker: фиксируем проезд speed-камер в зоне 80 м и скорость на отходе 60..200 м
        val speedCameras = candidates
            .filter { it.camera.kind.recordsPasses && it.distance <= AppConfig.PASS_RELEASE_HYSTERESIS_METERS * 2.0 }
            .map { it.camera to it.distance }

        val passResult = passTracker.update(
            position = coord,
            speedKmh = speedKmh,
            course = course,
            candidates = speedCameras,
            currentLimitKmh = enforcedLimit,
            currentRoadLimitKmh = roadLimit,
            currentLimitAssumed = limitAssumed,
            wasAlerted = { alertRecall.wasAlerted(it) },
            nowSec = nowSec,
            idFactory = { UUID.randomUUID().toString() },
        )

        if (passResult.recorded.isNotEmpty()) {
            tripPassed.addAll(passResult.recorded)
            for (p in passResult.recorded) {
                alertRecall.notePassed(p.cameraId)
            }
        }
        if (passResult.afterUpdates.isNotEmpty()) {
            for ((passId, afterKmh) in passResult.afterUpdates) {
                val idx = tripPassed.indexOfFirst { it.id == passId }
                if (idx >= 0) {
                    tripPassed[idx] = tripPassed[idx].copy(speedAfterKmh = afterKmh)
                } else {
                    scope.launch(Dispatchers.IO) {
                        tripStore.updateAfterSpeed(passId, afterKmh)
                    }
                }
            }
        }

        val curTrip = _tripState.value
        _tripState.value = curTrip.copy(
            distanceMeters = curTrip.distanceMeters + addedMeters,
            maxSpeedKmh = max(curTrip.maxSpeedKmh, speedKmh),
            passedCameras = tripPassed.toList(),
            alertRecall = alertRecall.tally(),
        )

        recordTrafficProbeLocked(coord, speedKmh, nowSec)
    }

    /**
     * Накапливает анонимные трек-пробы (без user/device ID) при движении ≥ 5 км/ч и отправляет
     * пачкой через `TrafficService.sendProbes` каждые ~60 с или по достижении 20 точек.
     * Формат точки совпадает с `server/api.py` (`clean_traffic_piece`): `[lat, lon, relSec, speedKmh]`.
     */
    private fun recordTrafficProbeLocked(coord: GeoPoint, speedKmh: Double, nowSec: Double) {
        if (!settings.current.trafficProbesEnabled) {
            if (trafficProbeBuffer.isNotEmpty()) {
                trafficProbeBuffer.clear()
                trafficProbeBatchStartSec = 0.0
            }
            return
        }
        if (speedKmh < TRAFFIC_PROBE_MIN_SPEED_KMH || !coord.isValid || !speedKmh.isFinite()) return

        val epochSec = nowSec.toLong()
        val prev = trafficProbeBuffer.lastOrNull()
        if (prev != null) {
            val dtSec = epochSec - prev.epochSec
            if (dtSec < TRAFFIC_PROBE_MIN_INTERVAL_SEC) return
            val stepM = GeoMath.fastDistance(prev.lat, prev.lon, coord.lat, coord.lon)
            val spanSec = epochSec - trafficProbeBuffer.first().epochSec
            if (stepM / dtSec > TRAFFIC_PROBE_MAX_STEP_MPS || spanSec > TRAFFIC_PROBE_MAX_SPAN_SEC) {
                flushTrafficProbeBatchLocked()
            }
        }

        if (trafficProbeBuffer.isEmpty()) {
            trafficProbeBatchStartSec = nowSec
        }
        if (trafficProbeBuffer.size >= TRAFFIC_PROBE_MAX_POINTS) {
            trafficProbeBuffer.removeFirst()
        }
        trafficProbeBuffer.addLast(
            TrafficProbePoint(
                lat = coord.lat,
                lon = coord.lon,
                speedKmh = speedKmh.coerceIn(0.0, 250.0),
                epochSec = epochSec,
            ),
        )

        val batchAgeSec = nowSec - trafficProbeBatchStartSec
        if (trafficProbeBuffer.size >= TRAFFIC_PROBE_BATCH_SIZE ||
            (trafficProbeBuffer.size >= TRAFFIC_PROBE_MIN_POINTS && batchAgeSec >= TRAFFIC_PROBE_FLUSH_INTERVAL_SEC)
        ) {
            flushTrafficProbeBatchLocked()
        }
    }

    private fun flushTrafficProbeBatchLocked() {
        if (trafficProbeBuffer.size < TRAFFIC_PROBE_MIN_POINTS) {
            trafficProbeBuffer.clear()
            trafficProbeBatchStartSec = 0.0
            return
        }
        val baseSec = trafficProbeBuffer.first().epochSec
        val piece = trafficProbeBuffer.map { pt ->
            doubleArrayOf(
                pt.lat,
                pt.lon,
                (pt.epochSec - baseSec).coerceAtLeast(0L).toDouble(),
                pt.speedKmh,
            )
        }
        trafficProbeBuffer.clear()
        trafficProbeBatchStartSec = 0.0
        scope.launch(Dispatchers.IO) {
            runCatching { trafficService.sendProbes(listOf(piece)) }
        }
    }

    private fun closeActiveJamLocked(nowSec: Double) {
        val start = activeJamStartSec ?: return
        val dur = nowSec - start
        if (dur >= AppConfig.JAM_MIN_DELAY_SECONDS) {
            tripJams.add(TripJam(startSec = start, seconds = dur, lat = activeJamCoord?.lat, lon = activeJamCoord?.lon))
        }
        activeJamStartSec = null
        activeJamCoord = null
    }

    private fun checkLimitAheadLocked(
        coord: GeoPoint,
        course: Double,
        currentLimit: Int?,
        speedKmh: Double,
        tolKmh: Double,
        routeAlong: Double?,
        nowSec: Double,
    ): Pair<Int?, Int?> {
        if ((nowSec - lastLimitCheckSec) < AppConfig.LIMIT_AHEAD_CHECK_SECONDS) {
            return _alertState.value.limitAheadBadgeMeters to _alertState.value.limitAheadValue
        }
        lastLimitCheckSec = nowSec

        val index = speedLimitService.limitIndex.value
        if (index == null || currentLimit == null || course < 0.0 || speedKmh < AppConfig.LIMIT_AHEAD_MIN_SPEED_KMH) {
            limitBadge.meters(null, Double.POSITIVE_INFINITY)
            return null to null
        }

        val probes = ArrayList<LimitAhead.Probe>(8)
        var d = AppConfig.LIMIT_AHEAD_STEP_METERS
        while (d <= AppConfig.LIMIT_AHEAD_MAX_METERS) {
            val (probePt, probeBrg) = if (activeRouteLine != null && routeAlong != null) {
                activeRouteLine!!.pose(routeAlong + d)
            } else {
                GeoMath.destination(coord, course, d) to course
            }
            val lim = EnforcedLimit.applied(index.match(probePt, probeBrg))
            probes.add(LimitAhead.Probe(along = d, limit = lim, coordinate = probePt))
            d += AppConfig.LIMIT_AHEAD_STEP_METERS
        }

        val visual = LimitAhead.visual(currentLimit, probes)
        val badgeDist = limitBadge.meters(visual, visual?.distance ?: Double.POSITIVE_INFINITY)

        val voiceNotice = LimitAhead.notice(currentLimit, speedKmh, tolKmh, probes)
        if (voiceNotice != null &&
            !_tripState.value.isMutedThisTrip &&
            !_tripState.value.isPassengerMode &&
            limitAnnouncer.shouldAnnounce(voiceNotice, nowSec)
        ) {
            val spokenMeters = AlertPolicy.spokenDistanceMeters(voiceNotice.distance)
            val lang = activeVoiceLanguage()
            val text = if (lang == VoiceLanguage.UZ) {
                "$spokenMeters metrdan keyin tezlik cheklovi ${voiceNotice.limit}"
            } else {
                "Ограничение ${voiceNotice.limit} через $spokenMeters метров"
            }
            alertPlayer.speak(
                event = VoiceEvent.LimitAhead(voiceNotice.limit, spokenMeters),
                fallbackText = text,
                language = lang,
                urgent = false,
                voicePackId = activeVoicePackId(lang),
            )
        }
        return badgeDist to (if (badgeDist != null) visual?.limit else null)
    }

    private fun checkJamAheadLocked(
        coord: GeoPoint,
        course: Double,
        nowSec: Double,
    ): JamAhead.Jam? {
        if ((nowSec - lastJamCheckSec) < AppConfig.JAM_CHECK_INTERVAL_SECONDS) {
            return _alertState.value.jamAhead
        }
        lastJamCheckSec = nowSec

        val snap = trafficService.snapshot.value ?: return null
        if (course < 0.0 || (nowSec - snap.generatedEpochSec) > AppConfig.TRAFFIC_STALE_SECONDS) return null

        val jam = JamAhead.detect(snap, coord, course) ?: return null
        if (!_tripState.value.isMutedThisTrip &&
            !_tripState.value.isPassengerMode &&
            jamAnnouncer.shouldAnnounce(jam, nowSec)
        ) {
            val meters = AlertPolicy.spokenDistanceMeters(jam.startsIn)
            val delaySec = jam.delay.roundToInt()
            val lang = activeVoiceLanguage()
            val mins = max(1, (delaySec / 60))
            val text = if (lang == VoiceLanguage.UZ) {
                "Oldinda tirbandlik, taxminan $meters metr, plyus $mins daqiqa"
            } else {
                "Впереди пробка, около $meters метров, плюс $mins минут"
            }
            alertPlayer.speak(
                event = VoiceEvent.Jam(meters, delaySec),
                fallbackText = text,
                language = lang,
                urgent = false,
                voicePackId = activeVoicePackId(lang),
            )
        }
        return jam
    }

    // ==================== GPS-тиры, геозоны, голос, уведомления ====================

    private fun updateAdaptiveGpsTierLocked(nearestDistMeters: Double, speedKmh: Double, nowSec: Double) {
        if (!gpsRunning) return
        val idleSeconds = if (lastMovementEpochSec > 0.0) max(0.0, nowSec - lastMovementEpochSec) else 0.0
        val lowPower = thermalMonitor.state.value.isSavingBattery
        val nextReq = if (_tripState.value.isActive) {
            val tier = GpsTiers.tier(
                GpsTiers.Situation(
                    nearestTargetMeters = nearestDistMeters,
                    speedKmh = speedKmh,
                    idleSeconds = idleSeconds,
                ),
                lowPower = lowPower,
            )
            GpsTiers.request(tier = tier, watched = true)
        } else {
            val fgIdle = GpsTiers.foregroundIdle(
                idleSeconds = idleSeconds,
                hasPosition = lastKnownCoord != null,
                nearestCameraMeters = nearestDistMeters,
            )
            GpsTiers.foreground(lowPower = lowPower, idle = fgIdle)
        }

        if (nextReq != currentGpsRequest) {
            currentGpsRequest = nextReq
            locationProvider.updateRequest(nextReq)
        }
    }

    private fun maybeSyncGeofencesInBackgroundLocked(coord: GeoPoint, cameras: List<Camera>) {
        if (settings.current.backgroundAlertMode == BackgroundAlertMode.OFF) return
        val prev = lastGeofenceSyncCoord
        if (prev != null && GeoMath.fastDistance(prev, coord) < AppConfig.RETILE_MIN_DISTANCE_METERS) return
        lastGeofenceSyncCoord = coord
        val snapshot = cameras.take(AppConfig.MAX_MONITORED_CAMERA_GEOFENCES)
        scope.launch(Dispatchers.IO) {
            geofenceManager.syncGeofences(coord, snapshot, AppConfig.ALERT_RADIUS_METERS)
        }
    }

    private fun pushOngoingNotificationLocked(mutedOverride: Boolean? = null) {
        val tel = _telemetry.value
        val alert = _alertState.value
        val trip = _tripState.value
        val route = _routeState.value
        val nowSec = nowEpochSec().toLong()
        val etaStr = route.arrivalEpochSec?.takeIf { route.activeRoute != null && !route.hasArrived }?.let { epoch ->
            Instant.ofEpochSecond(epoch.toLong()).atZone(ZoneId.systemDefault()).format(etaFormatter)
        }
        val shownCamera = alert.displayCamera
        val effectiveMuted = mutedOverride ?: (trip.isMutedThisTrip || !settings.current.soundEnabled)
        DrivingServiceBridge.updateNotificationState(
            OngoingTripNotificationState(
                speedKmh = tel.speedKmh.roundToInt(),
                limitKmh = tel.currentLimitKmh,
                nearestCameraTitle = shownCamera?.type,
                nearestCameraDistanceMeters = alert.distanceMeters.takeIf { it.isFinite() && it <= 2000.0 }?.roundToInt(),
                etaText = etaStr,
                isMuted = effectiveMuted,
                canUndoReport = trip.canUndoLastReport,
                isLockScreenPrivate = settings.current.lockScreenPrivate,
                nearestCameraId = shownCamera?.id,
                alertLevel = alert.level,
                liveActive = shownCamera?.isActiveLiveMark(nowSec) == true,
            ),
        )
    }

    private fun routeCameraRemainingMeters(cam: Camera, proj: RouteProjection.Result?): Double? {
        val line = activeRouteLine ?: return null
        val cur = proj ?: return null
        val cache = cameraAlongRouteCache?.takeIf { it.line === line }
        if (cache != null) {
            if (!cache.isInsideBbox(cam.lat, cam.lon)) return null
            val cachedAlong = cache.alongByCameraId[cam.id]
            if (cachedAlong != null) {
                return if (cachedAlong.isNaN()) null else cachedAlong - cur.along
            }
        }
        val camProj = RouteProjection.project(
            point = cam.coordinate,
            coords = line.coordinates,
            mercator = line.points,
            cumulative = line.cumulative,
            hintSegment = cur.segmentIndex,
            allowFullScan = true,
        )
        val alongOrNaN = if (camProj.deviationMeters <= AppConfig.CORRIDOR_CITY_METERS) {
            camProj.along
        } else {
            Double.NaN
        }
        cache?.alongByCameraId?.put(cam.id, alongOrNaN)
        return if (alongOrNaN.isNaN()) null else alongOrNaN - cur.along
    }

    private fun shouldSpeakStandaloneOverspeed(
        cameraAhead: Boolean,
        cameraPlan: VoiceDirector.Plan,
        nowSec: Double,
    ): Boolean {
        if (_tripState.value.isMutedThisTrip || _tripState.value.isPassengerMode) return false
        if ((nowSec - lastOverspeedSpeechSec) < OVERSPEED_SPEECH_COOLDOWN_SEC) return false
        return when (settings.current.overspeedVoice) {
            OverspeedVoice.OFF -> false
            OverspeedVoice.NEAR_CAMERAS -> cameraAhead && VoiceDirector.announcesOverspeedAlone(cameraAhead, cameraPlan)
            OverspeedVoice.ALWAYS -> VoiceDirector.announcesOverspeedAlone(cameraAhead, cameraPlan)
        }
    }

    private fun speakCameraAlert(
        camera: Camera,
        distanceMeters: Double,
        relativeBearing: Double,
        onRoute: Boolean,
        speedKmh: Double,
        limitKmh: Int?,
        plan: VoiceDirector.Plan,
        toleranceKmh: Double = FineSchedule.TOLERANCE_KMH,
    ) {
        val kind = VoiceEvent.Kind.fromCameraType(camera.kind) ?: VoiceEvent.Kind.STATIONARY_CAMERA
        val spokenDist = AlertPolicy.spokenDistanceMeters(distanceMeters)
        val side = when (CameraDirection.classify(relativeBearing)) {
            CameraDirection.LEFT, CameraDirection.BEHIND_LEFT -> VoiceEvent.Side.AHEAD_LEFT
            CameraDirection.RIGHT, CameraDirection.BEHIND_RIGHT -> VoiceEvent.Side.AHEAD_RIGHT
            CameraDirection.AHEAD -> VoiceEvent.Side.AHEAD
        }
        val form = when {
            plan.isBrief -> VoiceEvent.CameraForm.Brief
            onRoute -> VoiceEvent.CameraForm.OnRoute
            else -> VoiceEvent.CameraForm.Full(side)
        }
        val tail = when {
            plan.voice == VoiceDirector.Voice.URGENT && limitKmh != null && speedKmh > limitKmh + toleranceKmh ->
                VoiceEvent.CameraTail.SpeedAndLimit(speedKmh.roundToInt(), limitKmh)
            plan.speaksLimit && limitKmh != null ->
                VoiceEvent.CameraTail.Limit(limitKmh)
            else -> VoiceEvent.CameraTail.None
        }
        val call = VoiceEvent.CameraCall(
            kind = kind,
            form = form,
            meters = spokenDist,
            fromDrivers = camera.mobileConfirmed != null,
            tail = tail,
        )
        val lang = activeVoiceLanguage()
        val fallback = VoicePhraseFormatter.cameraText(call, lang)
        alertPlayer.speak(
            event = VoiceEvent.Camera(call),
            fallbackText = fallback,
            language = lang,
            urgent = plan.voice == VoiceDirector.Voice.URGENT,
            voicePackId = activeVoicePackId(lang),
        )
    }

    private fun speakPhrase(phrase: VoiceEvent.Phrase, urgent: Boolean) {
        val lang = activeVoiceLanguage()
        alertPlayer.speak(
            event = VoiceEvent.PhraseEvent(phrase),
            fallbackText = VoicePhraseFormatter.phraseText(phrase, lang),
            language = lang,
            urgent = urgent,
            voicePackId = activeVoicePackId(lang),
        )
    }

    private fun activeVoiceLanguage(): VoiceLanguage = when (settings.current.language) {
        AppLanguage.RU -> VoiceLanguage.RU
        AppLanguage.UZ -> VoiceLanguage.UZ
        AppLanguage.SYSTEM -> if (Locale.getDefault().language.startsWith("uz", ignoreCase = true)) {
            VoiceLanguage.UZ
        } else {
            VoiceLanguage.RU
        }
    }

    private fun activeVoicePackId(language: VoiceLanguage): String =
        VoicePackManager.defaultPackId(language, settings.current.voiceGender)

    private fun mapVoiceMode(mode: VoiceMode): AlertPolicy.VoiceMode = when (mode) {
        VoiceMode.OFF -> AlertPolicy.VoiceMode.OFF
        VoiceMode.SMART -> AlertPolicy.VoiceMode.SMART
        VoiceMode.ALWAYS -> AlertPolicy.VoiceMode.ALWAYS
    }

    private fun mapManeuverAction(step: RouteStep): VoiceEvent.Action? = when (step.maneuverKind) {
        ManeuverKind.LEFT -> VoiceEvent.Action.TurnLeft
        ManeuverKind.RIGHT -> VoiceEvent.Action.TurnRight
        ManeuverKind.SLIGHT_LEFT -> VoiceEvent.Action.SlightLeft
        ManeuverKind.SLIGHT_RIGHT -> VoiceEvent.Action.SlightRight
        ManeuverKind.SHARP_LEFT -> VoiceEvent.Action.SharpLeft
        ManeuverKind.SHARP_RIGHT -> VoiceEvent.Action.SharpRight
        ManeuverKind.UTURN -> VoiceEvent.Action.Uturn
        ManeuverKind.ARRIVE -> VoiceEvent.Action.Arrived
        ManeuverKind.ROUNDABOUT -> VoiceEvent.Action.Roundabout((step.roundaboutExit ?: 1).coerceIn(1, 6))
        ManeuverKind.STRAIGHT -> null
    }

    private fun filterCamerasBySettings(cameras: List<Camera>, filter: CameraFilter): List<Camera> = when (filter) {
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

    private fun relativeBearing(from: GeoPoint, to: GeoPoint, course: Double): Double {
        val brg = GeoMath.bearing(from, to)
        return (((brg - course) % 360.0) + 360.0) % 360.0
    }

    private fun nowEpochSec(): Double = System.currentTimeMillis() / 1000.0

    private fun mobileServerId(cameraId: Int): Int? {
        val offset = AppConfig.MOBILE_CAMERA_ID_OFFSET.toInt()
        return if (cameraId > offset) cameraId - offset else null
    }

    private fun isOwnMobileReportLocked(cameraId: Int): Boolean {
        val serverId = mobileServerId(cameraId) ?: cameraId
        if (serverId in ownReportedServerIds || cameraId in ownReportedServerIds) return true
        val lastSub = lastSubmittedReportId
        if (lastSub != null && (lastSub == serverId || lastSub == cameraId)) return true
        val svcLastId = mobileCameraService?.lastSentId
        if (svcLastId != null && (svcLastId == serverId || svcLastId == cameraId)) return true
        val svcLastSent = mobileCameraService?.lastSent?.serverId
        if (svcLastSent != null && (svcLastSent == serverId || svcLastSent == cameraId)) return true
        return false
    }

    private fun maybeScheduleTripodVoteLocked(
        passedId: Int,
        candidates: List<LocationGates.Candidate>,
        displayCourse: Double,
    ) {
        if (mobileCameraService?.isEnabled != true) return
        val passedCam = candidates.firstOrNull { it.camera.id == passedId }?.camera
            ?: cameraStore.cameras.value.firstOrNull { it.id == passedId }
            ?: return
        val isCrowdsourced = passedCam.mobileConfirmed != null || passedCam.id > AppConfig.MOBILE_CAMERA_ID_OFFSET
        if (!isCrowdsourced) return
        val trip = _tripState.value
        if (!shouldPromptTripodVote(
                camera = passedCam,
                isTripActive = trip.isActive,
                isOwnReport = isOwnMobileReportLocked(passedId),
                alreadyVoted = passedId in votedTripodIdsThisTrip,
                isPassengerMode = trip.isPassengerMode,
            )
        ) {
            return
        }
        val passedKind = passedCam.kind
        val passedCourse = displayCourse.takeIf { it.isFinite() && it >= 0.0 }
        tripodVoteDelayJob?.cancel()
        tripodVoteDelayJob = scope.launch(Dispatchers.Default) {
            val thisJob = currentCoroutineContext()[Job]
            delay(TRIPOD_VOTE_DELAY_MS)
            currentCoroutineContext().ensureActive()
            engineMutex.withLock {
                if (tripodVoteDelayJob !== thisJob) return@withLock
                tripodVoteDelayJob = null
                val curTrip = _tripState.value
                if (!curTrip.isActive || curTrip.isPassengerMode) return@withLock
                if (passedId in votedTripodIdsThisTrip) return@withLock
                if (_alertState.value.isApproaching) return@withLock
                val now = nowEpochSec()
                _pendingTripodVote.value = PendingTripodVote(
                    cameraId = passedId,
                    kind = passedKind,
                    passedAtEpochSec = now,
                    expiresAtEpochSec = now + TRIPOD_VOTE_TTL_SECONDS,
                    courseDeg = passedCourse,
                )
            }
        }
    }

    internal enum class SoundToggleAction {
        ENABLE_GLOBAL_AND_UNMUTE,
        MUTE_THIS_TRIP,
        UNMUTE_THIS_TRIP,
    }

    companion object {
        private const val HOUSEKEEPING_TICK_MS = 1_000L
        private const val AVG_SPEED_WINDOW = 20
        private const val MIN_RECORDED_TRIP_METERS = 100.0
        private const val MIN_RECORDED_TRIP_SECONDS = 30.0
        private const val TRACK_POINT_MIN_METERS = 20.0
        private const val TRACK_POINT_MIN_SECONDS = 5.0
        private const val TRIP_JAM_SPEED_KMH = 12.0
        private const val TRIP_JAM_EXIT_SPEED_KMH = 22.0
        private const val MANEUVER_PASS_MARGIN_METERS = 12.0
        private const val ARRIVAL_REMAINING_METERS = 40.0
        private const val ARRIVAL_DIRECT_METERS = 45.0
        private const val OVERSPEED_SPEECH_COOLDOWN_SEC = 30.0
        private const val AUTO_STARTED_OPT_OUT_BANNER_SECONDS = 20
        private const val ASK_ONLY_BANNER_SECONDS = 30
        private const val TRIPOD_VOTE_DELAY_MS = 3_500L
        private const val TRIPOD_VOTE_TTL_SECONDS = 15.0
        private const val MAX_OWN_REPORTED_IDS = 200
        private const val PASSENGER_DISCARD_MAX_METERS = 500.0
        private const val AUTO_STOP_STATIONARY_MAX_SPEED_KMH = 3.0
        private const val AUTO_STOP_WALKING_MAX_SPEED_KMH = 8.0
        private const val RECENT_SPEED_MAX_AGE_SEC = 20.0

        private const val FAMILIAR_WINDOW_DAYS = 30
        private const val FAMILIAR_MIN_PASSES = 6

        private const val TRAFFIC_PROBE_MIN_SPEED_KMH = 5.0
        private const val TRAFFIC_PROBE_MIN_INTERVAL_SEC = 2L
        private const val TRAFFIC_PROBE_MIN_POINTS = 3
        private const val TRAFFIC_PROBE_BATCH_SIZE = 20
        private const val TRAFFIC_PROBE_MAX_POINTS = 60
        private const val TRAFFIC_PROBE_FLUSH_INTERVAL_SEC = 60.0
        private const val TRAFFIC_PROBE_MAX_SPAN_SEC = 600L
        private const val TRAFFIC_PROBE_MAX_STEP_MPS = 65.0

        private val etaFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)

        /**
         * Политика автозавершения поездки при простое/ходьбе:
         * - ручные поездки (`startedAutomatically == false`) и поездки по CarLink (`startedByCarLink == true`)
         *   НИКОГДА не завершаются автоматически из-за пробки или очереди АГНКС;
         * - автозапущенные поездки завершаются после 45 с ходьбы или 5 мин полной неподвижности.
         */
        internal fun shouldAutoStopTrip(
            startedAutomatically: Boolean,
            stationarySec: Double,
            walkingSec: Double,
            startedByCarLink: Boolean = false,
        ): Boolean {
            if (!startedAutomatically || startedByCarLink) return false
            if (walkingSec.isFinite() && walkingSec >= AutoStartPolicy.AUTO_STOP_WALKING_SECONDS) return true
            if (stationarySec.isFinite() && stationarySec >= AutoStartPolicy.AUTO_STOP_STATIONARY_SECONDS) return true
            return false
        }

        /** Флаг тихого ночного голоса для `VoiceDirector.Situation`: включён только ночью при `nightVoiceEnabled = true`. */
        internal fun effectiveNightVoiceFlag(
            isNightTime: Boolean,
            nightVoiceEnabled: Boolean,
        ): Boolean = isNightTime && nightVoiceEnabled

        /**
         * «Свои» (знакомые) камеры по истории поездок (1:1 с `MapScreen` и `CarSessionBridge`):
         * >= 6 спокойных проездов за 30 дней без штрафуемых превышений.
         */
        internal fun computeFamiliarCameraIds(
            history: List<TripRecord>,
            smartSilenceEnabled: Boolean,
            nowEpochSec: Double = System.currentTimeMillis() / 1000.0,
        ): Set<Int> {
            if (!smartSilenceEnabled || history.isEmpty()) return emptySet()
            val since = nowEpochSec - FAMILIAR_WINDOW_DAYS * 86_400.0
            val calm = HashMap<Int, Int>()
            val violated = HashSet<Int>()
            for (record in history) {
                if (record.endedAtEpochSec < since) continue
                for (pass in record.passed) {
                    if (pass.dateEpochSec < since) continue
                    val enforced = EnforcedLimit.applied(pass.limitKmh)
                    val over = enforced?.let { pass.speedKmh - it.toDouble() }
                    if (over != null && over > FineSchedule.TOLERANCE_KMH) {
                        violated.add(pass.cameraId)
                    } else {
                        calm[pass.cameraId] = (calm[pass.cameraId] ?: 0) + 1
                    }
                }
            }
            val out = HashSet<Int>()
            for ((camId, count) in calm) {
                if (count >= FAMILIAR_MIN_PASSES && camId !in violated) {
                    out.add(camId)
                }
            }
            return out
        }

        internal fun isCameraFamiliarForVoice(
            cameraId: Int,
            smartSilenceEnabled: Boolean,
            familiarCameraIds: Set<Int>,
        ): Boolean = smartSilenceEnabled && cameraId in familiarCameraIds

        internal fun resolveSoundToggleAction(
            soundEnabled: Boolean,
            isMutedThisTrip: Boolean,
        ): SoundToggleAction = when {
            !soundEnabled -> SoundToggleAction.ENABLE_GLOBAL_AND_UNMUTE
            !isMutedThisTrip -> SoundToggleAction.MUTE_THIS_TRIP
            else -> SoundToggleAction.UNMUTE_THIS_TRIP
        }
    }
}

/** Локализованный фолбэк-текст для TTS (RU и UZ) для всех событий `VoiceEvent`. */
private object VoicePhraseFormatter {
    fun cameraText(call: VoiceEvent.CameraCall, lang: VoiceLanguage): String {
        val kind = kindTitle(call.kind, lang)
        val base = when (lang) {
            VoiceLanguage.RU -> when (val f = call.form) {
                VoiceEvent.CameraForm.Group -> "Камеры впереди, ${call.meters} метров"
                VoiceEvent.CameraForm.Brief -> "$kind, ${call.meters} метров"
                VoiceEvent.CameraForm.OnRoute -> "По маршруту $kind через ${call.meters} метров"
                is VoiceEvent.CameraForm.Full -> "$kind ${sideRu(f.side)}, ${call.meters} метров"
            }
            VoiceLanguage.UZ -> when (val f = call.form) {
                VoiceEvent.CameraForm.Group -> "Oldinda kameralar, ${call.meters} metr"
                VoiceEvent.CameraForm.Brief -> "$kind, ${call.meters} metr"
                VoiceEvent.CameraForm.OnRoute -> "Yo‘nalishda ${call.meters} metrdan keyin $kind"
                is VoiceEvent.CameraForm.Full -> "$kind ${sideUz(f.side)}, ${call.meters} metr"
            }
        }
        val tail = when (val t = call.tail) {
            VoiceEvent.CameraTail.None -> ""
            is VoiceEvent.CameraTail.Limit -> if (lang == VoiceLanguage.UZ) ", bu yerda ${t.limit}" else ", здесь ${t.limit}"
            is VoiceEvent.CameraTail.Speed -> if (lang == VoiceLanguage.UZ) ". Tezligingiz ${t.speed}" else ". Ваша скорость ${t.speed}"
            is VoiceEvent.CameraTail.SpeedAndLimit -> if (lang == VoiceLanguage.UZ) {
                ". Tezligingiz ${t.speed}, cheklov ${t.limit}"
            } else {
                ". Ваша скорость ${t.speed}, лимит ${t.limit}"
            }
        }
        return base + tail
    }

    fun maneuverText(kind: ManeuverKind, exit: Int?, meters: Int?, lang: VoiceLanguage): String {
        val cmd = when (lang) {
            VoiceLanguage.RU -> when (kind) {
                ManeuverKind.LEFT -> "поверните налево"
                ManeuverKind.RIGHT -> "поверните направо"
                ManeuverKind.SLIGHT_LEFT -> "плавно левее"
                ManeuverKind.SLIGHT_RIGHT -> "плавно правее"
                ManeuverKind.SHARP_LEFT -> "круто налево"
                ManeuverKind.SHARP_RIGHT -> "круто направо"
                ManeuverKind.UTURN -> "разворот"
                ManeuverKind.ROUNDABOUT -> "на кольце ${exit ?: 1}-й съезд"
                ManeuverKind.ARRIVE -> "вы прибыли"
                ManeuverKind.STRAIGHT -> "прямо"
            }
            VoiceLanguage.UZ -> when (kind) {
                ManeuverKind.LEFT -> "chapga buriling"
                ManeuverKind.RIGHT -> "o‘ngga buriling"
                ManeuverKind.SLIGHT_LEFT -> "biroz chaproqqa"
                ManeuverKind.SLIGHT_RIGHT -> "biroz o‘ngroqqa"
                ManeuverKind.SHARP_LEFT -> "keskin chapga"
                ManeuverKind.SHARP_RIGHT -> "keskin o‘ngga"
                ManeuverKind.UTURN -> "qayrilib oling"
                ManeuverKind.ROUNDABOUT -> "aylanada ${exit ?: 1}-chiqish"
                ManeuverKind.ARRIVE -> "manzilga yetdingiz"
                ManeuverKind.STRAIGHT -> "to‘g‘riga"
            }
        }
        if (meters == null) return cmd
        return if (lang == VoiceLanguage.UZ) "$meters metrdan keyin $cmd" else "Через $meters метров — $cmd"
    }

    fun phraseText(phrase: VoiceEvent.Phrase, lang: VoiceLanguage): String =
        VoiceText.phrase(phrase, lang)

    private fun kindTitle(kind: VoiceEvent.Kind, lang: VoiceLanguage): String = when (lang) {
        VoiceLanguage.RU -> when (kind) {
            VoiceEvent.Kind.STATIONARY_CAMERA -> "Камера"
            VoiceEvent.Kind.STATIONARY_RADAR -> "Радар"
            VoiceEvent.Kind.INTELLIGENT_RADAR -> "Камера"
            VoiceEvent.Kind.MOBILE_RADAR -> "Передвижной радар"
            VoiceEvent.Kind.TRIPOD -> "Тренога"
            VoiceEvent.Kind.DPS_POST -> "Пост ДПС"
            VoiceEvent.Kind.ACCIDENT -> "ДТП"
        }
        VoiceLanguage.UZ -> when (kind) {
            VoiceEvent.Kind.STATIONARY_CAMERA -> "Kamera"
            VoiceEvent.Kind.STATIONARY_RADAR, VoiceEvent.Kind.INTELLIGENT_RADAR -> "Radar"
            VoiceEvent.Kind.MOBILE_RADAR -> "Ko‘chma radar"
            VoiceEvent.Kind.TRIPOD -> "Uchoyoq radar"
            VoiceEvent.Kind.DPS_POST -> "YPX posti"
            VoiceEvent.Kind.ACCIDENT -> "YTH"
        }
    }

    private fun sideRu(side: VoiceEvent.Side): String = when (side) {
        VoiceEvent.Side.AHEAD -> "впереди"
        VoiceEvent.Side.AHEAD_LEFT -> "впереди слева"
        VoiceEvent.Side.AHEAD_RIGHT -> "впереди справа"
    }

    private fun sideUz(side: VoiceEvent.Side): String = when (side) {
        VoiceEvent.Side.AHEAD -> "oldinda"
        VoiceEvent.Side.AHEAD_LEFT -> "oldinda chapda"
        VoiceEvent.Side.AHEAD_RIGHT -> "oldinda o‘ngda"
    }
}
