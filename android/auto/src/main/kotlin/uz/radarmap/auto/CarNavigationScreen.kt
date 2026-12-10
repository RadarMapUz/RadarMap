package uz.radarmap.auto

import android.util.Log
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Alert
import androidx.car.app.model.AlertCallback
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarText
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Template
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.Destination
import androidx.car.app.navigation.model.Lane
import androidx.car.app.navigation.model.LaneDirection
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uz.radarmap.data.AppSettingsState
import uz.radarmap.data.SavedPlace
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.ArrivalClock
import uz.radarmap.domain.CameraType
import uz.radarmap.domain.CarAlertQueue
import uz.radarmap.domain.CarReportChoice
import uz.radarmap.domain.CommuteStats
import uz.radarmap.domain.DestinationGuess
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.LaneArrow
import uz.radarmap.domain.ManeuverKind
import uz.radarmap.domain.NavigationFlow
import uz.radarmap.domain.ReportDraft
import uz.radarmap.domain.ReportWords
import uz.radarmap.domain.TripRecord
import uz.radarmap.location.LiveAlertState
import uz.radarmap.location.LiveRouteState
import uz.radarmap.location.LiveTelemetry
import uz.radarmap.location.LiveTripState
import uz.radarmap.location.ReportFlowState
import uz.radarmap.network.RouteStep
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal fun supportsMapActionStrip(apiLevel: Int): Boolean = apiLevel >= 2

internal fun isSoundEffectivelyMuted(
    soundEnabled: Boolean,
    isMutedThisTrip: Boolean,
    muteUntilTripEnd: Boolean,
): Boolean = !soundEnabled || isMutedThisTrip || muteUntilTripEnd

/**
 * Корневой экран Android Auto (`NavigationTemplate`).
 *
 * - Подключается к `NavigationManager` (`onStopNavigation` / `onAutoDriveEnabled`),
 *   публикует живой `Trip` с `RoutingInfo`, `Maneuver`, `Lane`/`LaneDirection` и `TravelEstimate`
 *   (синхронизировано с `ArrivalClock`).
 * - Ведёт 9-уровневую очередь `CarAlertQueue` через `AppManager.showAlert` (API >= 5)
 *   с безопасным фолбэком на `CarToast` для более старых хостов.
 * - Автоматически открывает `CarRoutePreviewScreen` по `NavigationFlow.carChoice(...)`.
 */
class CarNavigationScreen(
    carContext: CarContext,
    private val surfaceRenderer: CarSurfaceRenderer,
    private val env: CarEnvironmentAccess?,
) : Screen(carContext), DefaultLifecycleObserver {

    private val navigationManager: NavigationManager =
        carContext.getCarService(NavigationManager::class.java)
    private val appManager: AppManager =
        carContext.getCarService(AppManager::class.java)

    private val guidanceYield = NavigationFlow.Yield()
    private val collectorJobs = ArrayList<Job>()
    private var reportCountdownTickJob: Job? = null
    private var reportDismissGraceJob: Job? = null
    private var familiarComputeJob: Job? = null
    private var destinationOfferJob: Job? = null

    private var telemetry: LiveTelemetry = LiveTelemetry()
    private var alertState: LiveAlertState = LiveAlertState()
    private var tripState: LiveTripState = LiveTripState()
    private var routeState: LiveRouteState = LiveRouteState()
    private var reportFlowState: ReportFlowState = ReportFlowState()
    private var settingsState: AppSettingsState = AppSettingsState()
    private var tripHistory: List<TripRecord> = emptyList()
    private var familiarCameraIds: Set<Int> = emptySet()
    private var isFollowingMap: Boolean = true

    // Предложение пункта назначения при посадке (CarAlertQueue.Kind.OFFER)
    private data class DestinationOffer(
        val place: SavedPlace,
        val isWork: Boolean,
        val title: String,
        val subtitle: String?,
        val expiresAtSec: Double,
    )

    private var connectedAtSec: Double = 0.0
    private var seatedAt: GeoPoint? = null
    private var offeredDestination: Boolean = false
    private var activeOffer: DestinationOffer? = null

    private var isCarNavigationStarted: Boolean = false
    private var previousPhase: NavigationFlow.Phase? = null
    private var isPreviewPushed: Boolean = false
    private var lastActiveRouteId: String? = null
    private var shownArrivalEpochSec: Double? = null

    private var lastInvalidateMs: Long = 0L
    private var lastTripSignature: String? = null
    private var pendingInvalidateJob: Job? = null

    // Очередь 9-уровневых алертов + Phase 2 ReportFlow (в т.ч. поверх баннера камеры)
    private var reportOverCamera: Boolean = false
    private var lastShownNoticeSerial: Int? = null
    private var dismissedSentSerial: Int? = null
    private var infoBannerEntry: CarAlertQueue.Entry? = null
    private var activeAlertId: Int? = null
    private var activeAlertFingerprint: String? = null
    private var nextAlertId: Int = ALERT_ID_BASE
    private var lastFallbackToastId: String? = null
    private var dismissedJamStartKey: String? = null

    private val navigationCallback = object : NavigationManagerCallback {
        override fun onStopNavigation() {
            val nowSec = nowEpochSec()
            val curRoute = routeState.activeRoute
            isCarNavigationStarted = false
            lastTripSignature = null
            if (curRoute != null) {
                // Уступаем ведение другому навигатору, сохраняя линию и предупреждения о камерах (NavigationFlow.Yield)
                guidanceYield.systemCancelled(curRoute.id, nowSec)
                env?.locationEngine?.stopTrip(NavigationFlow.TripEnd.AUTO)
            } else if (tripState.isActive) {
                env?.locationEngine?.stopTrip(NavigationFlow.TripEnd.MANUAL)
            }
            requestTemplateRefresh(immediate = true)
        }

        override fun onAutoDriveEnabled() {
            Log.i(TAG, "Android Auto onAutoDriveEnabled() received")
            val msg = CarUiSupport.string(carContext, settingsState, R.string.car_auto_drive_enabled)
            CarToast.makeText(carContext, msg, CarToast.LENGTH_SHORT).show()
        }
    }

    init {
        lifecycle.addObserver(this)
    }

    // ==================== Lifecycle ====================

    override fun onCreate(owner: LifecycleOwner) {
        connectedAtSec = nowEpochSec()
        seatedAt = null
        offeredDestination = false
        activeOffer = null
        snapshotInitialState()
        navigationManager.setNavigationManagerCallback(
            ContextCompat.getMainExecutor(carContext),
            navigationCallback,
        )
        startObservingFlows()
        startDestinationOfferWatch()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        reportCountdownTickJob?.cancel()
        reportDismissGraceJob?.cancel()
        familiarComputeJob?.cancel()
        destinationOfferJob?.cancel()
        pendingInvalidateJob?.cancel()
        for (job in collectorJobs) job.cancel()
        collectorJobs.clear()

        dismissCurrentHostAlert()
        if (isCarNavigationStarted) {
            runCatching { navigationManager.navigationEnded() }
            isCarNavigationStarted = false
        }
        runCatching { navigationManager.clearNavigationManagerCallback() }
    }

    // ==================== Построение NavigationTemplate ====================

    override fun onGetTemplate(): Template {
        val builder = NavigationTemplate.Builder()
            .setActionStrip(buildActionStrip())
        if (supportsMapActionStrip(carContext.carAppApiLevel)) {
            builder
                .setMapActionStrip(buildMapActionStrip())
                .setPanModeListener { inPan ->
                    surfaceRenderer.setPanMode(inPan)
                }
        }

        val nowSec = nowEpochSec()
        val route = routeState
        val activeRoute = route.activeRoute
        val yielded = guidanceYield.isYielded(activeRoute?.id, activeRoute != null, nowSec)
        val guiding = NavigationFlow.carGuides(route.phase, isPreviewPushed, yielded) && activeRoute != null

        when {
            guiding -> {
                builder.setBackgroundColor(CarIconFactory.NAV_CARD_CAR_COLOR)
                if (route.isRerouting || route.isBuildingRoute) {
                    builder.setNavigationInfo(
                        RoutingInfo.Builder().setLoading(true).build(),
                    )
                } else {
                    val step = buildCurrentStep(route)
                    val distToStep = effectiveManeuverDistance(route)
                    val routingBuilder = RoutingInfo.Builder()
                        .setCurrentStep(step, CarUiSupport.toCarDistance(distToStep))
                    findNextStepAfterCurrent(route)?.let { next ->
                        routingBuilder.setNextStep(buildSecondaryStep(next))
                    }
                    builder.setNavigationInfo(routingBuilder.build())
                }
                buildDestinationTravelEstimate(route, nowSec)?.let { estimate ->
                    builder.setDestinationTravelEstimate(estimate)
                }
            }
            route.isBuildingRoute -> {
                builder.setBackgroundColor(CarIconFactory.NAV_CARD_CAR_COLOR)
                builder.setNavigationInfo(RoutingInfo.Builder().setLoading(true).build())
            }
            route.hasArrived -> {
                builder.setBackgroundColor(CarIconFactory.NAV_CARD_CAR_COLOR)
                val title = CarUiSupport.string(carContext, settingsState, R.string.car_arrived_title)
                val msgBuilder = MessageInfo.Builder(title)
                    .setImage(CarIconFactory.maneuverIcon(carContext, ManeuverKind.ARRIVE))
                route.destinationLabel?.takeIf { it.isNotBlank() }?.let { msgBuilder.setText(it) }
                builder.setNavigationInfo(msgBuilder.build())
            }
            carContext.carAppApiLevel < MIN_ALERT_API_LEVEL && isCameraApproachingCue() -> {
                // На старых хостах (API < 5 без showAlert) показываем карточку камеры прямо в MessageInfo
                val cam = alertState.displayCamera ?: alertState.nearestCamera
                if (cam != null) {
                    val lang = CarUiSupport.languageCode(settingsState)
                    val distText = RadarFormatting.distance(alertState.distanceMeters, lang)
                    val title = "${RadarFormatting.cameraTypeTitle(cam.kind, lang)} · $distText"
                    val msgBuilder = MessageInfo.Builder(title)
                        .setImage(CarIconFactory.cameraAlertIcon(carContext, cam.kind))
                    telemetry.currentLimitKmh?.let { lim ->
                        msgBuilder.setText(CarUiSupport.string(carContext, settingsState, R.string.car_alert_limit, lim))
                    }
                    builder.setNavigationInfo(msgBuilder.build())
                }
            }
        }

        return builder.build()
    }

    // ==================== ActionStrip & MapActionStrip ====================

    private fun buildActionStrip(): ActionStrip {
        val whereTitle = CarUiSupport.string(carContext, settingsState, R.string.car_action_where)
        val radarTitle = CarUiSupport.string(carContext, settingsState, R.string.car_action_radar)
        val soundMuted = isSoundEffectivelyMuted(
            soundEnabled = settingsState.soundEnabled,
            isMutedThisTrip = tripState.isMutedThisTrip,
            muteUntilTripEnd = settingsState.muteUntilTripEnd,
        )
        val soundTitle = CarUiSupport.string(
            carContext,
            settingsState,
            if (soundMuted) R.string.car_action_muted else R.string.car_action_sound,
        )
        val tripActive = tripState.isActive
        val tripTitle = CarUiSupport.string(
            carContext,
            settingsState,
            if (tripActive) R.string.car_action_stop else R.string.car_action_go,
        )

        return ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle(whereTitle)
                    .setIcon(CarIconFactory.searchIcon(carContext))
                    .setOnClickListener {
                        screenManager.push(CarDestinationsScreen(carContext, surfaceRenderer, env))
                    }
                    .build(),
            )
            .addAction(
                Action.Builder()
                    .setTitle(radarTitle)
                    .setIcon(CarIconFactory.radarActionIcon(carContext))
                    .setOnClickListener {
                        beginCarReport()
                    }
                    .build(),
            )
            .addAction(
                Action.Builder()
                    .setTitle(soundTitle)
                    .setIcon(
                        CarIconFactory.soundIcon(
                            context = carContext,
                            voiceMode = settingsState.voiceMode,
                            beepEnabled = settingsState.beepEnabled,
                            muted = soundMuted,
                        ),
                    )
                    .setOnClickListener {
                        env?.locationEngine?.toggleTripSound()
                        val msgRes = if (soundMuted) R.string.car_sound_on else R.string.car_sound_off
                        pushInfoBanner(CarUiSupport.string(carContext, settingsState, msgRes))
                    }
                    .build(),
            )
            .addAction(
                Action.Builder()
                    .setTitle(tripTitle)
                    .setIcon(CarIconFactory.tripToggleIcon(carContext, tripActive))
                    .setOnClickListener {
                        val engine = env?.locationEngine ?: return@setOnClickListener
                        if (tripActive) {
                            engine.stopTrip(NavigationFlow.TripEnd.MANUAL)
                            pushInfoBanner(CarUiSupport.string(carContext, settingsState, R.string.car_trip_stopped))
                        } else {
                            guidanceYield.end()
                            engine.startTrip(manual = true)
                            pushInfoBanner(CarUiSupport.string(carContext, settingsState, R.string.car_trip_started))
                        }
                    }
                    .build(),
            )
            .build()
    }

    private fun buildMapActionStrip(): ActionStrip = ActionStrip.Builder()
        .addAction(
            Action.Builder(Action.PAN)
                .setIcon(CarIconFactory.panIcon(carContext))
                .build(),
        )
        .addAction(
            Action.Builder()
                .setIcon(CarIconFactory.zoomInIcon(carContext))
                .setOnClickListener { surfaceRenderer.zoomIn() }
                .build(),
        )
        .addAction(
            Action.Builder()
                .setIcon(CarIconFactory.zoomOutIcon(carContext))
                .setOnClickListener { surfaceRenderer.zoomOut() }
                .build(),
        )
        .addAction(
            Action.Builder()
                .setIcon(CarIconFactory.recenterIcon(carContext, isFollowingMap))
                .setOnClickListener { surfaceRenderer.recenter() }
                .build(),
        )
        .build()

    // ==================== Потоки состояния и троттлинг ====================

    private fun snapshotInitialState() {
        val e = env ?: return
        telemetry = e.locationEngine.telemetry.value
        alertState = e.locationEngine.alertState.value
        tripState = e.locationEngine.tripState.value
        routeState = e.locationEngine.routeState.value
        reportFlowState = e.locationEngine.reportFlowState.value
        settingsState = e.settings.state.value
        tripHistory = e.tripStore.history.value
        familiarCameraIds = CarUiSupport.familiarCameraIds(
            history = tripHistory,
            smartSilenceEnabled = settingsState.smartSilenceEnabled,
        )
        isFollowingMap = surfaceRenderer.isFollowing.value
        previousPhase = routeState.phase
        lastActiveRouteId = routeState.activeRoute?.id
    }

    private fun startObservingFlows() {
        val e = env ?: return
        val scope = lifecycle.coroutineScope

        collectorJobs += scope.launch(Dispatchers.Main) {
            e.locationEngine.telemetry.collect { next ->
                val speedOrLimitChanged = next.currentLimitKmh != telemetry.currentLimitKmh ||
                    next.isOverspeeding != telemetry.isOverspeeding
                telemetry = next
                if (activeOffer != null && next.speedKmh >= AppConfig.CAR_DESTINATION_OFFER_MAX_KMH) {
                    activeOffer = null
                    syncAlertQueue()
                } else if (speedOrLimitChanged) {
                    syncAlertQueue()
                }
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            e.locationEngine.alertState.collect { next ->
                val approachingChanged = next.isApproaching != alertState.isApproaching ||
                    next.displayCamera?.id != alertState.displayCamera?.id ||
                    next.jamAhead?.start != alertState.jamAhead?.start
                alertState = next
                syncAlertQueue()
                if (approachingChanged) {
                    requestTemplateRefresh(immediate = true)
                }
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            e.locationEngine.tripState.collect { next ->
                val important = next.isActive != tripState.isActive ||
                    next.isMutedThisTrip != tripState.isMutedThisTrip
                tripState = next
                if (next.isActive) guidanceYield.end()
                if (important) {
                    syncNavigationManager()
                    requestTemplateRefresh(immediate = true)
                }
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            e.locationEngine.routeState.collect { next ->
                val prevRoute = routeState
                val nextId = next.activeRoute?.id
                if (nextId != lastActiveRouteId) {
                    if (nextId != null && lastActiveRouteId != null && prevRoute.destination == next.destination) {
                        guidanceYield.carry(lastActiveRouteId, nextId)
                    } else if (nextId != null) {
                        guidanceYield.end()
                    }
                    lastActiveRouteId = nextId
                    shownArrivalEpochSec = null
                }
                routeState = next
                if (next.activeRoute != null && activeOffer != null) {
                    activeOffer = null
                    syncAlertQueue()
                }
                handleRoutePreviewTransition(next)
                syncNavigationManager()

                val structuralChange = prevRoute.phase != next.phase ||
                    prevRoute.activeRoute?.id != next.activeRoute?.id ||
                    prevRoute.nextManeuver?.distanceAlongMeters != next.nextManeuver?.distanceAlongMeters ||
                    prevRoute.isRerouting != next.isRerouting ||
                    prevRoute.isBuildingRoute != next.isBuildingRoute ||
                    prevRoute.hasArrived != next.hasArrived ||
                    prevRoute.laneHint != next.laneHint
                requestTemplateRefresh(immediate = structuralChange)
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            e.locationEngine.reportFlowState.collect { next ->
                val prev = reportFlowState
                reportFlowState = next
                handleReportFlowChanged(prev, next)
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            e.tripStore.history.collect { history ->
                tripHistory = history
                recomputeFamiliarCameras()
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            e.settings.state.collect { next ->
                val smartSilenceChanged = next.smartSilenceEnabled != settingsState.smartSilenceEnabled
                val changed = next.language != settingsState.language ||
                    next.soundEnabled != settingsState.soundEnabled ||
                    next.muteUntilTripEnd != settingsState.muteUntilTripEnd ||
                    next.voiceMode != settingsState.voiceMode ||
                    next.beepEnabled != settingsState.beepEnabled
                settingsState = next
                if (smartSilenceChanged) {
                    recomputeFamiliarCameras()
                }
                if (changed) {
                    syncAlertQueue()
                    requestTemplateRefresh(immediate = true)
                }
            }
        }
        collectorJobs += scope.launch(Dispatchers.Main) {
            surfaceRenderer.isFollowing.collect { following ->
                if (isFollowingMap != following) {
                    isFollowingMap = following
                    requestTemplateRefresh(immediate = true)
                }
            }
        }
    }

    private fun recomputeFamiliarCameras() {
        val history = tripHistory
        val enabled = settingsState.smartSilenceEnabled
        familiarComputeJob?.cancel()
        if (!enabled || history.isEmpty()) {
            if (familiarCameraIds.isNotEmpty()) {
                familiarCameraIds = emptySet()
                syncAlertQueue()
                requestTemplateRefresh(immediate = true)
            }
            return
        }
        familiarComputeJob = lifecycle.coroutineScope.launch(Dispatchers.Main) {
            val computed = withContext(Dispatchers.Default) {
                CarUiSupport.familiarCameraIds(history, smartSilenceEnabled = true)
            }
            if (computed != familiarCameraIds) {
                familiarCameraIds = computed
                syncAlertQueue()
                requestTemplateRefresh(immediate = true)
            }
        }
    }

    // ==================== Предложение пункта назначения при посадке ====================

    private fun isDestinationOfferWindowOpen(nowSec: Double): Boolean =
        !offeredDestination &&
            settingsState.destinationSuggestionsEnabled &&
            (nowSec - connectedAtSec) <= AppConfig.CAR_DESTINATION_OFFER_WINDOW_SECONDS

    private fun startDestinationOfferWatch() {
        destinationOfferJob?.cancel()
        val retryMs = (AppConfig.CAR_DESTINATION_OFFER_RETRY_SECONDS * 1000.0).roundToLong().coerceAtLeast(1_000L)
        destinationOfferJob = lifecycle.coroutineScope.launch(Dispatchers.Main) {
            delay(OFFER_INITIAL_DELAY_MS)
            while (isDestinationOfferWindowOpen(nowEpochSec())) {
                tryPrepareDestinationOffer()
                if (offeredDestination) break
                delay(retryMs)
            }
        }
    }

    private fun tryPrepareDestinationOffer() {
        val e = env ?: return
        val engine = e.locationEngine
        val nowSec = nowEpochSec()
        if (!isDestinationOfferWindowOpen(nowSec)) return

        if (seatedAt == null && DestinationGuess.seatFixUsable(
                isCoarse = engine.isPositionCoarse,
                lastAcceptedSec = engine.lastAcceptedFixEpochSec,
                connectedSec = connectedAtSec,
            )
        ) {
            seatedAt = telemetry.coordinate ?: telemetry.snappedCoordinate
        }
        val seat = seatedAt ?: return

        if (activeOffer != null || isPreviewPushed || routeState.activeRoute != null || routeState.isBuildingRoute) return
        if (telemetry.isGpsStale || telemetry.speedKmh >= AppConfig.CAR_DESTINATION_OFFER_MAX_KMH) return

        val prevTripEnd = tripHistory.firstOrNull()?.endCoordinate
        val boarding = DestinationGuess.Boarding(
            isTripActive = tripState.isActive,
            current = telemetry.coordinate ?: telemetry.snappedCoordinate,
            seatedAt = seat,
            connectedAtSec = connectedAtSec,
            tripStartedAtSec = tripState.startedAtSec,
            tripStart = engine.tripStartCoordinate,
            lastStop = e.tripStore.parkedCar.value?.coordinate,
            previousTripEnd = prevTripEnd,
        )
        val origin = DestinationGuess.origin(boarding) ?: return

        val home = settingsState.homePlace
        val work = settingsState.workPlace
        val atHome = home != null && DestinationGuess.isReached(origin, home.coordinate, AppConfig.PLACE_AT_RADIUS_METERS)
        val atWork = work != null && DestinationGuess.isReached(origin, work.coordinate, AppConfig.PLACE_AT_RADIUS_METERS)
        val hour = ZonedDateTime.now().hour

        val guess: Pair<SavedPlace, Boolean>? = when {
            atHome && work != null && !atWork -> work to true
            atWork && home != null && !atHome -> home to false
            !atWork && work != null && hour in 6..11 -> work to true
            !atHome && home != null && (hour >= 16 || hour <= 2) -> home to false
            else -> null
        }
        val (target, isWork) = guess ?: return

        val commuteSummary = if (home != null && work != null) {
            CommuteStats.summarize(tripHistory, home.coordinate, work.coordinate, toWork = isWork)
        } else {
            null
        }
        val lang = CarUiSupport.languageCode(settingsState)
        val subtitle = when {
            commuteSummary != null -> CarUiSupport.offerEtaSubtitle(
                minutes = max(1, (commuteSummary.medianSeconds / 60.0).roundToInt()),
                settings = settingsState,
            )
            else -> {
                val distStr = RadarFormatting.distance(GeoMath.fastDistance(origin, target.coordinate), lang)
                val placeName = target.name.takeIf { it.isNotBlank() }
                listOfNotNull(placeName, distStr).joinToString(" · ").takeIf { it.isNotEmpty() }
            }
        }

        activeOffer = DestinationOffer(
            place = target,
            isWork = isWork,
            title = CarUiSupport.offerDestinationQuestion(isWork, settingsState),
            subtitle = subtitle,
            expiresAtSec = nowSec + OFFER_BANNER_SECONDS,
        )
        syncAlertQueue()
    }

    private fun requestTemplateRefresh(immediate: Boolean) {
        val nowMs = System.currentTimeMillis()
        val elapsed = nowMs - lastInvalidateMs
        if (immediate || elapsed >= MIN_TEMPLATE_REFRESH_MS) {
            pendingInvalidateJob?.cancel()
            pendingInvalidateJob = null
            lastInvalidateMs = nowMs
            invalidate()
        } else if (pendingInvalidateJob == null) {
            val waitMs = (MIN_TEMPLATE_REFRESH_MS - elapsed).coerceAtLeast(100L)
            pendingInvalidateJob = lifecycle.coroutineScope.launch(Dispatchers.Main) {
                delay(waitMs)
                pendingInvalidateJob = null
                lastInvalidateMs = System.currentTimeMillis()
                invalidate()
            }
        }
    }

    // ==================== Автопоказ CarRoutePreviewScreen ====================

    private fun handleRoutePreviewTransition(route: LiveRouteState) {
        val moving = telemetry.speedKmh >= AppConfig.STANDSTILL_EXIT_KMH
        val decision = NavigationFlow.carChoice(
            from = previousPhase,
            to = route.phase,
            showing = isPreviewPushed,
            building = route.isBuildingRoute,
            moving = moving,
        )
        previousPhase = route.phase

        when (decision) {
            NavigationFlow.CarChoice.SHOW -> {
                if (!isPreviewPushed && route.alternatives.isNotEmpty()) {
                    isPreviewPushed = true
                    screenManager.pushForResult(
                        CarRoutePreviewScreen(carContext, surfaceRenderer, env),
                    ) {
                        isPreviewPushed = false
                        surfaceRenderer.exitRouteOverview()
                        syncNavigationManager()
                        requestTemplateRefresh(immediate = true)
                    }
                }
            }
            NavigationFlow.CarChoice.CLOSE -> {
                if (isPreviewPushed && screenManager.top is CarRoutePreviewScreen) {
                    screenManager.pop()
                }
                isPreviewPushed = false
                surfaceRenderer.exitRouteOverview()
            }
            NavigationFlow.CarChoice.NONE -> Unit
        }
    }

    // ==================== NavigationManager & Trip ====================

    private fun syncNavigationManager() {
        val nowSec = nowEpochSec()
        val route = routeState
        val activeRoute = route.activeRoute
        guidanceYield.settle(activeRoute?.id, activeRoute != null, nowSec)
        val yielded = guidanceYield.isYielded(activeRoute?.id, activeRoute != null, nowSec)
        val shouldGuide = NavigationFlow.carGuides(route.phase, isPreviewPushed, yielded) && activeRoute != null

        if (!shouldGuide) {
            if (isCarNavigationStarted) {
                runCatching { navigationManager.navigationEnded() }
                isCarNavigationStarted = false
                lastTripSignature = null
            }
            return
        }

        if (!isCarNavigationStarted) {
            runCatching { navigationManager.navigationStarted() }
            isCarNavigationStarted = true
            lastTripSignature = null
        }

        if (route.isRerouting || route.isBuildingRoute) {
            val sig = "loading:${activeRoute.id}"
            if (sig != lastTripSignature) {
                lastTripSignature = sig
                runCatching { navigationManager.updateTrip(Trip.Builder().setLoading(true).build()) }
            }
            return
        }

        // Уважаем окно ArrivalClock.carMaySend в конце минуты, если подпись манёвра не менялась
        val stepDist = effectiveManeuverDistance(route)
        val stepDistBucket = ((stepDist / 10.0).roundToInt()) * 10
        val destDistBucket = ((route.remainingMeters / 50.0).roundToInt()) * 50
        val arrivalSec = computeSyncedArrivalEpochSec(route, nowSec)
        val etaMinute = (arrivalSec / 60.0).roundToLong()
        val langCode = CarUiSupport.languageCode(settingsState)
        val sig = "${activeRoute.id}|${route.nextManeuver?.distanceAlongMeters}|$stepDistBucket|$destDistBucket|$etaMinute|${route.laneHint.size}|$langCode"
        if (sig == lastTripSignature) return
        if (lastTripSignature != null && !ArrivalClock.carMaySend(nowSec)) return

        val destEstimate = buildDestinationTravelEstimate(route, nowSec) ?: return
        val destName = route.destinationLabel?.takeIf { it.isNotBlank() }
            ?: CarUiSupport.string(carContext, settingsState, R.string.car_destination_default)
        val destAddress = route.destination?.let {
            String.format(Locale.US, "%.4f, %.4f", it.lat, it.lon)
        }.orEmpty()
        val destination = Destination.Builder()
            .setName(destName)
            .apply { if (destAddress.isNotEmpty()) setAddress(destAddress) }
            .build()

        val step = buildCurrentStep(route)
        val stepDurationSec = if (route.remainingMeters > 1.0 && route.remainingSeconds > 0.0) {
            (route.remainingSeconds * (stepDist / route.remainingMeters).coerceIn(0.0, 1.0)).roundToLong()
        } else {
            0L
        }
        val stepArrivalZdt = Instant.ofEpochSecond((nowSec + stepDurationSec).toLong())
            .atZone(ZoneId.systemDefault())
        val stepEstimate = TravelEstimate.Builder(
            CarUiSupport.toCarDistance(stepDist),
            DateTimeWithZone.create(stepArrivalZdt),
        )
            .setRemainingTimeSeconds(max(0L, stepDurationSec))
            .build()

        val currentRoad = route.nextManeuver?.streetName?.takeIf { it.isNotBlank() }
        val tripBuilder = Trip.Builder()
            .addDestination(destination, destEstimate)
            .addStep(step, stepEstimate)
        if (currentRoad != null) {
            tripBuilder.setCurrentRoad(currentRoad)
        }

        lastTripSignature = sig
        runCatching { navigationManager.updateTrip(tripBuilder.build()) }
            .onFailure { Log.w(TAG, "navigationManager.updateTrip failed", it) }
    }

    private fun buildDestinationTravelEstimate(route: LiveRouteState, nowSec: Double): TravelEstimate? {
        if (route.activeRoute == null) return null
        val arrivalSec = computeSyncedArrivalEpochSec(route, nowSec)
        val remainingSec = ArrivalClock.secondsUntil(arrivalSec, nowSec).roundToLong().coerceAtLeast(0L)
        val arrivalZdt = Instant.ofEpochSecond(arrivalSec.toLong()).atZone(ZoneId.systemDefault())
        val trafficColor = resolveTrafficColor()

        val estimateBuilder = TravelEstimate.Builder(
            CarUiSupport.toCarDistance(route.remainingMeters),
            DateTimeWithZone.create(arrivalZdt),
        )
            .setRemainingTimeSeconds(remainingSec)
            .setRemainingTimeColor(trafficColor)

        // Прибытие временем первым, остатком вторым — строго в локали приложения (RU/UZ), без плиток и английского ETA/min
        if (carContext.carAppApiLevel >= MIN_ALERT_API_LEVEL) {
            val lang = CarUiSupport.languageCode(settingsState)
            val summary = CarUiSupport.arrivalSummary(
                arrivalEpochSec = arrivalSec,
                remainingSeconds = remainingSec.toDouble(),
                remainingMeters = route.remainingMeters,
                languageCode = lang,
            )
            estimateBuilder.setTripText(CarText.create(summary))
        }
        return estimateBuilder.build()
    }

    private fun computeSyncedArrivalEpochSec(route: LiveRouteState, nowSec: Double): Double {
        val raw = route.arrivalEpochSec ?: ArrivalClock.raw(nowSec, route.remainingSeconds)
        val next = ArrivalClock.next(
            shownSec = shownArrivalEpochSec,
            rawSec = raw,
            sameRoute = route.activeRoute?.id == lastActiveRouteId,
        ) ?: ArrivalClock.rounded(raw)
        shownArrivalEpochSec = next
        return next
    }

    private fun resolveTrafficColor(): CarColor {
        val jam = alertState.jamAhead
        return when {
            jam != null && jam.delay >= HEAVY_JAM_DELAY_SEC -> CarColor.RED
            jam != null && jam.delay >= MODERATE_JAM_DELAY_SEC -> CarColor.YELLOW
            else -> CarColor.GREEN
        }
    }

    // ==================== Step, Maneuver и LaneDirection ====================

    private fun buildCurrentStep(route: LiveRouteState): Step {
        val step = route.nextManeuver
        val kind = step?.maneuverKind ?: if (route.remainingMeters <= ARRIVE_HINT_METERS) {
            ManeuverKind.ARRIVE
        } else {
            ManeuverKind.STRAIGHT
        }
        val cueText = buildManeuverCue(kind, step?.streetName, step?.roundaboutExit)
        val maneuver = buildCarManeuver(kind, step?.roundaboutExit)

        val builder = Step.Builder(cueText)
            .setManeuver(maneuver)

        step?.streetName?.takeIf { it.isNotBlank() }?.let { road ->
            builder.setRoad(road)
        }

        // Нативные полосы движения (`Lane` + `LaneDirection` + обязательный `lanesImage`)
        val hints = route.laneHint
        if (hints.isNotEmpty() && hints.any { it.isValid }) {
            var addedCount = 0
            for (hint in hints.take(AppConfig.LANE_OVERLAY_MAX_LANES)) {
                val laneBuilder = Lane.Builder()
                var dirCount = 0
                for (arrow in hint.arrows) {
                    laneBuilder.addDirection(LaneDirection.create(mapLaneArrow(arrow), hint.isValid))
                    dirCount++
                }
                if (dirCount > 0) {
                    builder.addLane(laneBuilder.build())
                    addedCount++
                }
            }
            if (addedCount > 0) {
                builder.setLanesImage(CarIconFactory.lanesIcon(carContext, hints))
            }
        }
        return builder.build()
    }

    private fun buildSecondaryStep(step: RouteStep): Step {
        val cue = buildManeuverCue(step.maneuverKind, step.streetName, step.roundaboutExit)
        val maneuver = buildCarManeuver(step.maneuverKind, step.roundaboutExit)
        return Step.Builder(cue)
            .setManeuver(maneuver)
            .apply {
                if (step.streetName.isNotBlank()) setRoad(step.streetName)
            }
            .build()
    }

    private fun findNextStepAfterCurrent(route: LiveRouteState): RouteStep? {
        val active = route.activeRoute ?: return null
        val current = route.nextManeuver ?: return null
        val idx = active.steps.indexOfFirst {
            it.distanceAlongMeters == current.distanceAlongMeters && it.maneuverKind == current.maneuverKind
        }
        return if (idx >= 0 && idx + 1 < active.steps.size) active.steps[idx + 1] else null
    }

    private fun effectiveManeuverDistance(route: LiveRouteState): Double {
        val d = route.distanceToManeuverMeters
        return if (d.isFinite() && d >= 0.0) d else max(0.0, route.remainingMeters)
    }

    private fun buildCarManeuver(kind: ManeuverKind, roundaboutExit: Int?): Maneuver {
        val type = mapManeuverType(kind)
        val builder = Maneuver.Builder(type)
            .setIcon(CarIconFactory.maneuverIcon(carContext, kind, roundaboutExit))
        if (kind == ManeuverKind.ROUNDABOUT) {
            builder.setRoundaboutExitNumber((roundaboutExit ?: 1).coerceAtLeast(1))
        }
        return builder.build()
    }

    private fun buildManeuverCue(kind: ManeuverKind, streetName: String?, exit: Int?): String {
        val base = when (kind) {
            ManeuverKind.STRAIGHT -> CarUiSupport.string(carContext, settingsState, R.string.car_maneuver_straight)
            ManeuverKind.LEFT -> CarUiSupport.string(carContext, settingsState, R.string.car_maneuver_left)
            ManeuverKind.RIGHT -> CarUiSupport.string(carContext, settingsState, R.string.car_maneuver_right)
            ManeuverKind.SLIGHT_LEFT -> CarUiSupport.string(carContext, settingsState, R.string.car_maneuver_slight_left)
            ManeuverKind.SLIGHT_RIGHT -> CarUiSupport.string(carContext, settingsState, R.string.car_maneuver_slight_right)
            ManeuverKind.SHARP_LEFT -> CarUiSupport.string(carContext, settingsState, R.string.car_maneuver_sharp_left)
            ManeuverKind.SHARP_RIGHT -> CarUiSupport.string(carContext, settingsState, R.string.car_maneuver_sharp_right)
            ManeuverKind.UTURN -> CarUiSupport.string(carContext, settingsState, R.string.car_maneuver_uturn)
            ManeuverKind.ROUNDABOUT -> CarUiSupport.string(
                carContext,
                settingsState,
                R.string.car_maneuver_roundabout,
                (exit ?: 1).coerceAtLeast(1),
            )
            ManeuverKind.ARRIVE -> CarUiSupport.string(carContext, settingsState, R.string.car_maneuver_arrive)
        }
        val cleanStreet = streetName?.trim().orEmpty()
        return if (cleanStreet.isNotEmpty() && kind != ManeuverKind.ARRIVE) "$base · $cleanStreet" else base
    }

    // ==================== Phase 2 ReportFlow & 9-уровневая очередь CarAlertQueue ====================

    private fun beginCarReport() {
        val engine = env?.locationEngine ?: return
        val alertActive = isCameraApproachingCue()
        if (!reportFlowState.isChoosing) {
            reportOverCamera = alertActive
        }
        val source = if (alertActive) ReportDraft.Source.CAR_ALERT else ReportDraft.Source.CAR_MAP
        engine.beginReport(source = source, overCamera = alertActive)
    }

    private fun handleReportFlowChanged(prev: ReportFlowState, next: ReportFlowState) {
        val choosing = next.choosing
        if (choosing != null && choosing.silence == ReportDraft.Silence.TRIPOD) {
            startReportCountdownTicker()
        } else {
            reportCountdownTickJob?.cancel()
            reportCountdownTickJob = null
        }

        if (prev.isChoosing && !next.isChoosing && screenManager.top is CarReportGridScreen) {
            screenManager.pop()
        }

        if (next.phase is ReportDraft.Phase.Idle) {
            val wasOverCamera = reportOverCamera
            reportOverCamera = false
            val notice = next.notice
            if (notice != null && notice.serial != lastShownNoticeSerial && (wasOverCamera || isCameraApproachingCue())) {
                // Поверх активного баннера камеры причина 429 не вытесняет камеру — показываем короткий CarToast
                lastShownNoticeSerial = notice.serial
                CarToast.makeText(carContext, notice.text, CarToast.LENGTH_LONG).show()
            }
        }

        syncAlertQueue()
    }

    private fun startReportCountdownTicker() {
        if (reportCountdownTickJob?.isActive == true) return
        reportCountdownTickJob = lifecycle.coroutineScope.launch(Dispatchers.Main) {
            while (reportFlowState.choosing?.silence == ReportDraft.Silence.TRIPOD) {
                syncAlertQueue()
                delay(REPORT_COUNTDOWN_TICK_MS)
            }
        }
    }

    private fun pushInfoBanner(text: String) {
        val nowSec = nowEpochSec()
        infoBannerEntry = CarAlertQueue.Entry(
            id = "info:$nowSec",
            kind = CarAlertQueue.Kind.INFO,
            title = text,
            expiresAtSec = nowSec + INFO_BANNER_SECONDS,
        )
        syncAlertQueue()
        lifecycle.coroutineScope.launch(Dispatchers.Main) {
            delay((INFO_BANNER_SECONDS * 1000.0).roundToLong())
            if (infoBannerEntry?.title == text) {
                infoBannerEntry = null
                syncAlertQueue()
            }
        }
    }

    private fun isCameraApproachingCue(): Boolean {
        val cam = alertState.displayCamera ?: alertState.nearestCamera
        val familiar = cam != null && cam.id in familiarCameraIds
        return CarUiSupport.cameraCue(cam?.id, alertState.isApproaching, familiar = familiar).showBanner
    }

    private fun syncAlertQueue() {
        val nowSec = nowEpochSec()
        val lang = CarUiSupport.languageCode(settingsState)
        val voiceLang = CarUiSupport.voiceLanguage(settingsState)
        val entries = ArrayList<CarAlertQueue.Entry>(5)

        val repState = reportFlowState
        val sentActive = repState.sent != null && dismissedSentSerial != repState.serial
        val reportActiveOverCamera = reportOverCamera &&
            (repState.isChoosing || repState.isInFlight || sentActive)

        // Приоритет 0: Камера впереди (для «своей» камеры подавляется баннер, но не маркер на карте).
        // Если водитель нажал «Радар!» поверх баннера камеры, выбор и «Отменить» встают поверх неё,
        // а после завершения камера сразу возвращается (зеркало CarPlayBanners.requestOverCamera).
        val cam = alertState.displayCamera ?: alertState.nearestCamera
        val familiar = cam != null && cam.id in familiarCameraIds
        val camCue = CarUiSupport.cameraCue(cam?.id, alertState.isApproaching, familiar = familiar)
        if (camCue.showBanner && cam != null && !reportActiveOverCamera) {
            val rawDist = max(0.0, alertState.distanceMeters)
            val bucket = if (rawDist >= CAMERA_ALERT_FAR_BUCKET_THRESHOLD_M) {
                CAMERA_ALERT_FAR_BUCKET_M
            } else {
                CAMERA_ALERT_NEAR_BUCKET_M
            }
            val distRounded = ((rawDist / bucket).roundToInt()) * bucket
            val distStr = RadarFormatting.distance(distRounded, lang)
            val title = "${RadarFormatting.cameraTypeTitle(cam.kind, lang)} · $distStr"
            val subtitle = buildString {
                telemetry.currentLimitKmh?.let { lim ->
                    append(CarUiSupport.string(carContext, settingsState, R.string.car_alert_limit, lim))
                }
                if (cam.displayTitle.isNotBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(cam.displayTitle)
                }
            }.takeIf { it.isNotEmpty() }
            entries.add(
                CarAlertQueue.Entry(
                    id = "cam:${cam.id}",
                    kind = CarAlertQueue.Kind.CAMERA,
                    title = title,
                    subtitle = subtitle,
                    expiresAtSec = null,
                ),
            )
        }

        // Приоритет 1: Единый конвейер отметок ReportFlow (выбор → отправка → Отменить / отказ 429)
        when (val phase = repState.phase) {
            is ReportDraft.Phase.Choosing -> {
                if (phase.value.silence == ReportDraft.Silence.TRIPOD) {
                    val secondsLeft = max(1, ceil(phase.value.deadlineSec - nowSec).toInt())
                    entries.add(
                        CarAlertQueue.Entry(
                            id = "report:choosing:${repState.serial}",
                            kind = CarAlertQueue.Kind.REPORT,
                            title = CarUiSupport.reportCountdownTitle(secondsLeft, settingsState),
                            subtitle = CarUiSupport.string(carContext, settingsState, R.string.car_report_countdown_sub),
                            expiresAtSec = phase.value.deadlineSec,
                        ),
                    )
                }
            }
            is ReportDraft.Phase.Sending -> {
                entries.add(
                    CarAlertQueue.Entry(
                        id = "report:sending:${repState.serial}",
                        kind = CarAlertQueue.Kind.REPORT,
                        title = ReportWords.sending(phase.kind, voiceLang),
                        subtitle = null,
                        expiresAtSec = null,
                    ),
                )
            }
            is ReportDraft.Phase.Sent -> {
                val remaining = phase.value.undoUntilSec - nowSec
                val notDismissed = dismissedSentSerial != repState.serial
                if (notDismissed && remaining > 0.0 && (CarReportChoice.showsUndoBanner(remaining) || activeAlertFingerprint?.startsWith("report:") == true || reportOverCamera)) {
                    entries.add(
                        CarAlertQueue.Entry(
                            id = "report:sent:${repState.serial}",
                            kind = CarAlertQueue.Kind.REPORT,
                            title = ReportWords.marked(phase.value.kind, voiceLang),
                            subtitle = ReportWords.sentDetail(phase.value, voiceLang),
                            expiresAtSec = phase.value.undoUntilSec,
                        ),
                    )
                }
            }
            ReportDraft.Phase.Idle -> {
                val notice = repState.notice
                if (notice != null && notice.untilEpochSec > nowSec) {
                    entries.add(
                        CarAlertQueue.Entry(
                            id = "report:notice:${notice.serial}",
                            kind = CarAlertQueue.Kind.REPORT,
                            title = notice.text,
                            subtitle = CarUiSupport.reportNoticeSubtitle(settingsState),
                            expiresAtSec = notice.untilEpochSec,
                        ),
                    )
                }
            }
        }

        // Приоритет 3: Пробка впереди
        val jam = alertState.jamAhead
        if (jam != null && jam.delay >= AppConfig.JAM_MIN_DELAY_SECONDS) {
            val jamKey = String.format(Locale.US, "%.3f,%.3f", jam.start.lat, jam.start.lon)
            if (jamKey != dismissedJamStartKey) {
                val mins = max(1, ceil(jam.delay / 60.0).toInt())
                entries.add(
                    CarAlertQueue.Entry(
                        id = "jam:$jamKey",
                        kind = CarAlertQueue.Kind.JAM,
                        title = CarUiSupport.string(
                            carContext,
                            settingsState,
                            R.string.car_jam_title,
                            RadarFormatting.distance(jam.startsIn, lang),
                        ),
                        subtitle = CarUiSupport.string(
                            carContext,
                            settingsState,
                            R.string.car_jam_sub,
                            mins,
                            RadarFormatting.distance(jam.length, lang),
                        ),
                        expiresAtSec = null,
                    ),
                )
            }
        } else {
            dismissedJamStartKey = null
        }

        // Приоритет 6: Предложение маршрута при посадке (Дом / Работа)
        val offer = activeOffer
        if (offer != null) {
            if (offer.expiresAtSec <= nowSec || routeState.activeRoute != null ||
                telemetry.speedKmh >= AppConfig.CAR_DESTINATION_OFFER_MAX_KMH
            ) {
                activeOffer = null
            } else {
                entries.add(
                    CarAlertQueue.Entry(
                        id = "offer:${offer.place.id}:${if (offer.isWork) "work" else "home"}",
                        kind = CarAlertQueue.Kind.OFFER,
                        title = offer.title,
                        subtitle = offer.subtitle,
                        expiresAtSec = offer.expiresAtSec,
                    ),
                )
            }
        }

        // Приоритет 7: Короткое подтверждение
        infoBannerEntry?.let { entries.add(it) }

        val winner = CarAlertQueue.pick(entries, nowSec)
        if (winner == null) {
            dismissCurrentHostAlert()
            return
        }

        if (winner.kind == CarAlertQueue.Kind.OFFER) {
            offeredDestination = true
        }
        if (winner.id.startsWith("report:notice:")) {
            reportFlowState.notice?.let { lastShownNoticeSerial = it.serial }
        }

        val fingerprint = "${winner.id}|${winner.title}|${winner.subtitle.orEmpty()}"
        if (fingerprint == activeAlertFingerprint) return
        activeAlertFingerprint = fingerprint

        if (carContext.carAppApiLevel < MIN_ALERT_API_LEVEL) {
            if (lastFallbackToastId != winner.id) {
                lastFallbackToastId = winner.id
                val text = if (winner.subtitle.isNullOrBlank()) winner.title else "${winner.title} · ${winner.subtitle}"
                CarToast.makeText(carContext, text, CarToast.LENGTH_LONG).show()
            }
            return
        }

        // Android Auto игнорирует showAlert с тем же alertId, поэтому при изменении контента
        // (отсчёт 3→2→1, переход Countdown→Sent, шаг дистанции до камеры) выдаём новый ID —
        // хост плавно заменяет предыдущий алерт без мерцания.
        val alertId = allocateAlertId()
        val hostAlert = buildHostAlert(alertId, winner, cam?.kind, cam?.id, activeOffer)
        activeAlertId = alertId
        runCatching { appManager.showAlert(hostAlert) }
            .onFailure { err ->
                Log.w(TAG, "AppManager.showAlert failed, falling back to CarToast", err)
                activeAlertId = null
                CarToast.makeText(carContext, winner.title, CarToast.LENGTH_SHORT).show()
            }
    }

    private fun buildHostAlert(
        alertId: Int,
        entry: CarAlertQueue.Entry,
        cameraType: CameraType?,
        cameraId: Int?,
        offer: DestinationOffer?,
    ): Alert {
        val repState = reportFlowState
        val durationMs = when (entry.kind) {
            CarAlertQueue.Kind.CAMERA -> 30_000L
            CarAlertQueue.Kind.REPORT -> when (val phase = repState.phase) {
                is ReportDraft.Phase.Choosing -> max(2_000L, ((phase.value.deadlineSec - nowEpochSec()) * 1000.0).roundToLong())
                is ReportDraft.Phase.Sending -> 12_000L
                is ReportDraft.Phase.Sent -> max(2_000L, ((phase.value.undoUntilSec - nowEpochSec()) * 1000.0).roundToLong())
                ReportDraft.Phase.Idle -> {
                    val notice = repState.notice
                    if (notice != null) {
                        max(2_000L, ((notice.untilEpochSec - nowEpochSec()) * 1000.0).roundToLong())
                    } else {
                        5_000L
                    }
                }
            }
            CarAlertQueue.Kind.JAM -> (AppConfig.CAR_JAM_MIN_SECONDS * 2000.0).roundToLong()
            CarAlertQueue.Kind.OFFER -> if (offer != null) {
                max(2_000L, ((offer.expiresAtSec - nowEpochSec()) * 1000.0).roundToLong())
            } else {
                (OFFER_BANNER_SECONDS * 1000.0).roundToLong()
            }
            else -> (INFO_BANNER_SECONDS * 1000.0).roundToLong()
        }

        val builder = Alert.Builder(alertId, CarText.create(entry.title), durationMs)
        entry.subtitle?.takeIf { it.isNotBlank() }?.let { sub ->
            builder.setSubtitle(CarText.create(sub))
        }

        val icon: CarIcon? = when (entry.kind) {
            CarAlertQueue.Kind.CAMERA -> CarIconFactory.cameraAlertIcon(
                carContext,
                cameraType ?: CameraType.StationaryCamera,
            )
            CarAlertQueue.Kind.REPORT -> when (val phase = repState.phase) {
                is ReportDraft.Phase.Choosing -> CarIconFactory.reportTileIcon(carContext, ReportDraft.DEFAULT_KIND)
                is ReportDraft.Phase.Sending -> CarIconFactory.reportTileIcon(carContext, phase.kind)
                is ReportDraft.Phase.Sent -> CarIconFactory.reportTileIcon(carContext, phase.value.kind)
                ReportDraft.Phase.Idle -> CarIconFactory.noticeIcon(carContext)
            }
            CarAlertQueue.Kind.JAM -> CarIconFactory.jamAlertIcon(carContext)
            CarAlertQueue.Kind.OFFER -> if (offer != null) {
                val isDark = CarThemeSource.isDark(carContext, settingsState, telemetry.coordinate)
                CarIconFactory.movingTileIcon(
                    context = carContext,
                    iconName = if (offer.isWork) "work" else "home",
                    tone = if (offer.isWork) IconTone.ofWork() else IconTone.ofHome(),
                    isDark = isDark,
                )
            } else {
                null
            }
            else -> null
        }
        if (icon != null) builder.setIcon(icon)

        // Действия алерта (максимум 2 по спецификации Android Auto)
        when (entry.kind) {
            CarAlertQueue.Kind.CAMERA -> {
                if (cameraId != null) {
                    builder.addAction(
                        Action.Builder()
                            .setTitle(CarUiSupport.string(carContext, settingsState, R.string.car_alert_ack))
                            .setOnClickListener {
                                env?.locationEngine?.dismissApproachAlert(cameraId)
                                dismissCurrentHostAlert()
                            }
                            .build(),
                    )
                }
            }
            CarAlertQueue.Kind.REPORT -> {
                when (repState.phase) {
                    is ReportDraft.Phase.Choosing -> {
                        builder.addAction(
                            Action.Builder()
                                .setTitle(CarUiSupport.string(carContext, settingsState, R.string.car_report_other_btn))
                                .setOnClickListener {
                                    env?.locationEngine?.holdReportChoice()
                                    dismissCurrentHostAlert()
                                    screenManager.push(CarReportGridScreen(carContext, env))
                                }
                                .build(),
                        )
                        builder.addAction(
                            Action.Builder()
                                .setTitle(CarUiSupport.string(carContext, settingsState, R.string.car_alert_cancel))
                                .setOnClickListener {
                                    env?.locationEngine?.cancelReportChoice()
                                    dismissCurrentHostAlert()
                                }
                                .build(),
                        )
                    }
                    is ReportDraft.Phase.Sending -> Unit
                    is ReportDraft.Phase.Sent -> {
                        val canUndo = env?.locationEngine?.canUndoReport(nowEpochSec()) == true
                        if (canUndo) {
                            builder.addAction(
                                Action.Builder()
                                    .setTitle(CarUiSupport.string(carContext, settingsState, R.string.car_alert_undo))
                                    .setOnClickListener {
                                        env?.locationEngine?.undoLastReport()
                                        dismissCurrentHostAlert()
                                    }
                                    .build(),
                            )
                        }
                        builder.addAction(
                            Action.Builder()
                                .setTitle(CarUiSupport.dismissLabel(settingsState))
                                .setOnClickListener {
                                    dismissedSentSerial = repState.serial
                                    reportOverCamera = false
                                    dismissCurrentHostAlert()
                                    syncAlertQueue()
                                }
                                .build(),
                        )
                    }
                    ReportDraft.Phase.Idle -> {
                        builder.addAction(
                            Action.Builder()
                                .setTitle(CarUiSupport.dismissLabel(settingsState))
                                .setOnClickListener {
                                    env?.locationEngine?.clearReportNotice()
                                    dismissCurrentHostAlert()
                                }
                                .build(),
                        )
                    }
                }
            }
            CarAlertQueue.Kind.JAM -> {
                builder.addAction(
                    Action.Builder()
                        .setTitle(CarUiSupport.string(carContext, settingsState, R.string.car_alert_ack))
                        .setOnClickListener {
                            alertState.jamAhead?.let { j ->
                                dismissedJamStartKey = String.format(Locale.US, "%.3f,%.3f", j.start.lat, j.start.lon)
                            }
                            dismissCurrentHostAlert()
                        }
                        .build(),
                )
            }
            CarAlertQueue.Kind.OFFER -> {
                if (offer != null) {
                    builder.addAction(
                        Action.Builder()
                            .setTitle(CarUiSupport.string(carContext, settingsState, R.string.car_route_start_btn))
                            .setOnClickListener {
                                activeOffer = null
                                dismissCurrentHostAlert()
                                env?.locationEngine?.buildRoute(offer.place.coordinate, label = offer.place.name)
                                surfaceRenderer.recenter()
                            }
                            .build(),
                    )
                    builder.addAction(
                        Action.Builder()
                            .setTitle(CarUiSupport.string(carContext, settingsState, R.string.car_alert_cancel))
                            .setOnClickListener {
                                activeOffer = null
                                dismissCurrentHostAlert()
                            }
                            .build(),
                    )
                }
            }
            else -> Unit
        }

        val choosingSerialAtBuild = if (entry.id.startsWith("report:choosing:")) repState.serial else null
        builder.setCallback(
            object : AlertCallback {
                override fun onCancel(reason: Int) {
                    if (entry.kind == CarAlertQueue.Kind.OFFER) {
                        activeOffer = null
                    }
                    if (entry.id.startsWith("report:notice:")) {
                        env?.locationEngine?.clearReportNotice()
                    }
                    if (choosingSerialAtBuild != null && reason == AlertCallback.REASON_USER_ACTION) {
                        scheduleReportChoiceCancelIfNotHandled(choosingSerialAtBuild)
                    }
                    if (activeAlertId == alertId) {
                        activeAlertId = null
                        activeAlertFingerprint = null
                    }
                }

                override fun onDismiss() {
                    if (entry.kind == CarAlertQueue.Kind.OFFER) {
                        activeOffer = null
                    }
                    if (entry.id.startsWith("report:notice:")) {
                        env?.locationEngine?.clearReportNotice()
                    }
                    if (activeAlertId == alertId) {
                        activeAlertId = null
                        activeAlertFingerprint = null
                    }
                }
            },
        )
        return builder.build()
    }

    private fun scheduleReportChoiceCancelIfNotHandled(serial: Int) {
        reportDismissGraceJob?.cancel()
        reportDismissGraceJob = lifecycle.coroutineScope.launch(Dispatchers.Main) {
            delay(REPORT_DISMISS_GRACE_MS)
            val cur = reportFlowState
            if (screenManager.top !is CarReportGridScreen &&
                cur.serial == serial &&
                cur.choosing?.silence == ReportDraft.Silence.TRIPOD
            ) {
                env?.locationEngine?.cancelReportChoice()
            }
        }
    }

    private fun dismissCurrentHostAlert() {
        val currentId = activeAlertId
        activeAlertId = null
        activeAlertFingerprint = null
        if (currentId != null && carContext.carAppApiLevel >= MIN_ALERT_API_LEVEL) {
            runCatching { appManager.dismissAlert(currentId) }
        }
    }

    private fun allocateAlertId(): Int {
        val id = nextAlertId
        nextAlertId = if (nextAlertId >= ALERT_ID_MAX) ALERT_ID_BASE else nextAlertId + 1
        return id
    }

    private fun nowEpochSec(): Double = System.currentTimeMillis() / 1000.0

    companion object {
        private const val TAG = "CarNavigationScreen"
        private const val MIN_ALERT_API_LEVEL = 5
        private const val ALERT_ID_BASE = 7000
        private const val ALERT_ID_MAX = 7999
        private const val CAMERA_ALERT_FAR_BUCKET_THRESHOLD_M = 150.0
        private const val CAMERA_ALERT_FAR_BUCKET_M = 50.0
        private const val CAMERA_ALERT_NEAR_BUCKET_M = 20.0
        private const val MIN_TEMPLATE_REFRESH_MS = 1_000L
        private const val REPORT_COUNTDOWN_TICK_MS = 250L
        private const val REPORT_DISMISS_GRACE_MS = 350L
        private const val INFO_BANNER_SECONDS = 4.0
        private const val OFFER_INITIAL_DELAY_MS = 2_000L
        private const val OFFER_BANNER_SECONDS = 12.0
        private const val ARRIVE_HINT_METERS = 50.0
        private const val MODERATE_JAM_DELAY_SEC = 180.0
        private const val HEAVY_JAM_DELAY_SEC = 600.0

        fun mapManeuverType(kind: ManeuverKind): Int = when (kind) {
            ManeuverKind.STRAIGHT -> Maneuver.TYPE_STRAIGHT
            ManeuverKind.LEFT -> Maneuver.TYPE_TURN_NORMAL_LEFT
            ManeuverKind.RIGHT -> Maneuver.TYPE_TURN_NORMAL_RIGHT
            ManeuverKind.SLIGHT_LEFT -> Maneuver.TYPE_TURN_SLIGHT_LEFT
            ManeuverKind.SLIGHT_RIGHT -> Maneuver.TYPE_TURN_SLIGHT_RIGHT
            ManeuverKind.SHARP_LEFT -> Maneuver.TYPE_TURN_SHARP_LEFT
            ManeuverKind.SHARP_RIGHT -> Maneuver.TYPE_TURN_SHARP_RIGHT
            ManeuverKind.UTURN -> Maneuver.TYPE_U_TURN_LEFT
            ManeuverKind.ROUNDABOUT -> Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW
            ManeuverKind.ARRIVE -> Maneuver.TYPE_DESTINATION
        }

        /** Расширенный маппинг строковых OSRM-типов (merge, on ramp, off ramp) для совместимости. */
        fun mapOsrmManeuverType(osrmType: String?, modifier: String?): Int {
            val t = osrmType?.lowercase(Locale.ROOT).orEmpty()
            val m = modifier?.lowercase(Locale.ROOT).orEmpty()
            return when (t) {
                "merge" -> when {
                    m.contains("left") -> Maneuver.TYPE_MERGE_LEFT
                    m.contains("right") -> Maneuver.TYPE_MERGE_RIGHT
                    else -> Maneuver.TYPE_MERGE_SIDE_UNSPECIFIED
                }
                "off ramp" -> when {
                    m.contains("left") -> Maneuver.TYPE_OFF_RAMP_NORMAL_LEFT
                    else -> Maneuver.TYPE_OFF_RAMP_NORMAL_RIGHT
                }
                "on ramp" -> when {
                    m.contains("left") -> Maneuver.TYPE_ON_RAMP_NORMAL_LEFT
                    else -> Maneuver.TYPE_ON_RAMP_NORMAL_RIGHT
                }
                else -> mapManeuverType(ManeuverKind.fromOsrm(osrmType, modifier))
            }
        }

        fun mapLaneArrow(arrow: LaneArrow): Int = when (arrow) {
            LaneArrow.STRAIGHT -> LaneDirection.SHAPE_STRAIGHT
            LaneArrow.LEFT -> LaneDirection.SHAPE_NORMAL_LEFT
            LaneArrow.SLIGHT_LEFT -> LaneDirection.SHAPE_SLIGHT_LEFT
            LaneArrow.SHARP_LEFT -> LaneDirection.SHAPE_SHARP_LEFT
            LaneArrow.RIGHT -> LaneDirection.SHAPE_NORMAL_RIGHT
            LaneArrow.SLIGHT_RIGHT -> LaneDirection.SHAPE_SLIGHT_RIGHT
            LaneArrow.SHARP_RIGHT -> LaneDirection.SHAPE_SHARP_RIGHT
            LaneArrow.UTURN -> LaneDirection.SHAPE_U_TURN_LEFT
        }
    }
}
