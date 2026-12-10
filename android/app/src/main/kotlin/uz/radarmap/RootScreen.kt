package uz.radarmap

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uz.radarmap.auto.CarSessionBridge
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.MapAppearance
import uz.radarmap.data.PlaceSlot
import uz.radarmap.data.SavedPlace
import uz.radarmap.data.Storage
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.RadarMapTheme
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.domain.DeepLink
import uz.radarmap.domain.NavigationFlow
import uz.radarmap.domain.Sun
import uz.radarmap.domain.VoiceLanguage
import uz.radarmap.feature.fines.FinesScreen
import uz.radarmap.feature.map.MapScreen
import uz.radarmap.feature.onboarding.OnboardingScreen
import uz.radarmap.feature.search.MyPlacesSheet
import uz.radarmap.feature.search.PlacePickerMap
import uz.radarmap.feature.search.SearchScreen
import uz.radarmap.feature.search.SearchSelection
import uz.radarmap.feature.settings.SettingsScreen
import uz.radarmap.feature.trip.TripStatsScreen
import uz.radarmap.map.RadarMapController
import java.util.UUID

private sealed interface RootOverlay {
    data object None : RootOverlay
    data class Search(val pickingSlot: PlaceSlot? = null) : RootOverlay
    data object MyPlaces : RootOverlay
    data class PlacePicker(val slot: PlaceSlot? = null) : RootOverlay
    data object Itogi : RootOverlay
    data object Fines : RootOverlay
    data object Settings : RootOverlay
}

@Composable
fun RootScreen(
    env: AppEnvironment,
    pendingDeepLinkUri: String?,
    onDeepLinkConsumed: () -> Unit,
    onCarHandoffShowingChanged: (Boolean) -> Unit = {},
    onDaylightChanged: (Boolean) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val appSettings by env.settings.state.collectAsStateWithLifecycle()
    val isCarConnected by CarSessionBridge.isCarConnected.collectAsStateWithLifecycle()
    val familySharingActive by env.locationEngine.familySharingActive.collectAsStateWithLifecycle()
    val familyRecipients by env.userStore.familyRecipients.collectAsStateWithLifecycle()
    val mapController = remember { RadarMapController() }

    var onboardingCompleted by remember { mutableStateOf<Boolean?>(null) }
    var overlay by remember { mutableStateOf<RootOverlay>(RootOverlay.None) }
    var untrustedConfirmLink by remember { mutableStateOf<DeepLink?>(null) }
    var overridePhoneMap by remember { mutableStateOf(false) }

    // Пересчёт дневного/ночного режима раз в минуту без 1 Гц перерисовки корня!
    var sunTickMin by remember { mutableLongStateOf(System.currentTimeMillis() / 60_000L) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L)
            sunTickMin = System.currentTimeMillis() / 60_000L
        }
    }

    LaunchedEffect(isCarConnected) {
        if (!isCarConnected) overridePhoneMap = false
    }

    val showingCarHandoff = onboardingCompleted == true &&
        isCarConnected &&
        !overridePhoneMap &&
        overlay == RootOverlay.None &&
        untrustedConfirmLink == null

    LaunchedEffect(showingCarHandoff) {
        onCarHandoffShowingChanged(showingCarHandoff)
    }

    LaunchedEffect(Unit) {
        onboardingCompleted = env.storage.getOrDefault(Storage.Keys.HAS_COMPLETED_ONBOARDING, false)
        env.locationEngine.startObserving()
    }

    val isUz = appSettings.language == AppLanguage.UZ
    val daylight = remember(appSettings.mapAppearance, sunTickMin) {
        when (appSettings.mapAppearance) {
            MapAppearance.LIGHT -> true
            MapAppearance.DARK -> false
            MapAppearance.AUTO -> Sun.isDaytime(
                env.locationEngine.telemetry.value.coordinate,
                System.currentTimeMillis() / 1000.0,
            )
        }
    }

    LaunchedEffect(daylight) {
        onDaylightChanged(daylight)
    }

    fun saveSlotPlace(slot: PlaceSlot, sel: SearchSelection) {
        scope.launch {
            env.settings.setPlaceSlot(
                slot,
                SavedPlace(
                    id = UUID.randomUUID().toString(),
                    name = sel.title,
                    subtitle = sel.subtitle,
                    lat = sel.coordinate.lat,
                    lon = sel.coordinate.lon,
                ),
            )
            val dp = uz.radarmap.domain.SavedPlace(
                id = slot.name.lowercase(),
                title = sel.title,
                subtitle = sel.subtitle,
                lat = sel.coordinate.lat,
                lon = sel.coordinate.lon,
                kind = slot.name.lowercase(),
            )
            if (slot == PlaceSlot.HOME) env.userStore.setHome(dp) else env.userStore.setWork(dp)
        }
    }

    fun executeDeepLink(link: DeepLink) {
        when (link) {
            DeepLink.StartTrip -> {
                overlay = RootOverlay.None
                env.locationEngine.startTrip(manual = true)
            }
            DeepLink.StopTrip -> {
                env.locationEngine.stopTrip(NavigationFlow.TripEnd.MANUAL)
            }
            DeepLink.ReportRadar -> {
                overlay = RootOverlay.None
                env.locationEngine.reportMobileCamera("tripod")
            }
            DeepLink.ToggleSound -> {
                if (env.locationEngine.tripState.value.isActive) {
                    env.locationEngine.toggleMuteThisTrip()
                } else {
                    scope.launch { env.settings.setSoundEnabled(!appSettings.soundEnabled) }
                }
            }
            DeepLink.GoHome -> {
                overlay = RootOverlay.None
                val home = appSettings.homePlace
                if (home != null) {
                    env.locationEngine.buildRoute(home.coordinate, home.name)
                } else {
                    overlay = RootOverlay.Search(PlaceSlot.HOME)
                }
            }
            DeepLink.GoWork -> {
                overlay = RootOverlay.None
                val work = appSettings.workPlace
                if (work != null) {
                    env.locationEngine.buildRoute(work.coordinate, work.name)
                } else {
                    overlay = RootOverlay.Search(PlaceSlot.WORK)
                }
            }
            DeepLink.OpenStats -> overlay = RootOverlay.Itogi
            DeepLink.OpenFines -> overlay = RootOverlay.Fines
            is DeepLink.OpenPlace -> {
                overlay = RootOverlay.None
                mapController.moveTo(uz.radarmap.domain.GeoPoint(link.lat, link.lon), zoom = 16.0)
            }
            is DeepLink.RouteTo -> {
                overlay = RootOverlay.None
                env.locationEngine.buildRoute(
                    to = uz.radarmap.domain.GeoPoint(link.lat, link.lon),
                    label = link.label,
                )
            }
        }
    }

    // Обработка входящих radarmap:// диплинков (внутренние — сразу, внешние — через подтверждение)
    LaunchedEffect(pendingDeepLinkUri, onboardingCompleted) {
        val uri = pendingDeepLinkUri ?: return@LaunchedEffect
        if (onboardingCompleted != true) return@LaunchedEffect
        val secret = env.storage.get(Storage.Keys.INTERNAL_LINK_SECRET)
        val parsed = DeepLink.parse(uri, secret)
        onDeepLinkConsumed()
        if (parsed != null) {
            if (parsed.isTrustedInternal) {
                executeDeepLink(parsed.link)
            } else {
                untrustedConfirmLink = parsed.link
            }
        }
    }

    RadarMapTheme(daylight = daylight) {
        when (onboardingCompleted) {
            null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(LocalRadarColors.current.background),
                )
            }
            false -> {
                OnboardingScreen(
                    settings = env.settings,
                    onPlayVoiceSample = {
                        val voiceLang = if (appSettings.language == AppLanguage.UZ) VoiceLanguage.UZ else VoiceLanguage.RU
                        env.alertPlayer.playSample(voiceLang)
                    },
                    onComplete = {
                        scope.launch {
                            env.storage.set(Storage.Keys.HAS_COMPLETED_ONBOARDING, true)
                            onboardingCompleted = true
                            env.locationEngine.startObserving()
                        }
                    },
                )
            }
            true -> {
                if (showingCarHandoff) {
                    CarHandoffView(
                        env = env,
                        onShowPhoneMap = { overridePhoneMap = true },
                    )
                } else {
                    BackHandler(enabled = overlay != RootOverlay.None) {
                        overlay = when (val cur = overlay) {
                            is RootOverlay.PlacePicker -> {
                                if (cur.slot != null) RootOverlay.MyPlaces else RootOverlay.Search()
                            }
                            is RootOverlay.Search -> {
                                if (cur.pickingSlot != null) RootOverlay.MyPlaces else RootOverlay.None
                            }
                            else -> RootOverlay.None
                        }
                    }

                    Box(modifier = Modifier.fillMaxSize()) {
                        // Базовый полноэкранный MapScreen всегда живёт под оверлеями — карта не пересоздаётся!
                        MapScreen(
                            locationEngine = env.locationEngine,
                            cameraStore = env.cameraStore,
                            settings = env.settings,
                            tripStore = env.tripStore,
                            tileReleaseStore = env.tileReleaseStore,
                            trafficService = env.trafficService,
                            cngService = env.cngService,
                            hotspotService = env.hotspotService,
                            weatherService = env.weatherService,
                            networkMonitor = env.networkMonitor,
                            mapController = mapController,
                            onOpenSearch = { overlay = RootOverlay.Search() },
                            onOpenMyPlaces = { overlay = RootOverlay.MyPlaces },
                            onOpenItogi = { overlay = RootOverlay.Itogi },
                            onOpenFines = { overlay = RootOverlay.Fines },
                            onOpenSettings = { overlay = RootOverlay.Settings },
                            onOpenTripDetail = { overlay = RootOverlay.Itogi },
                            mobileCameraService = env.mobileCameraService,
                            offlineRegionService = env.offlineRegionService,
                            searchIndexStore = env.searchIndexStore,
                            speedLimitService = env.speedLimitService,
                            shareService = env.shareService,
                            familySharingActive = familySharingActive,
                            hasFamilyRecipients = familyRecipients.any { it.enabled },
                            onGoingHome = {
                                env.shareService.markGoingHome()
                                val home = appSettings.homePlace
                                if (home != null) {
                                    env.locationEngine.buildRoute(home.coordinate, home.name)
                                } else {
                                    env.locationEngine.startTrip(manual = true)
                                }
                            },
                            onPauseFamily = { env.locationEngine.pauseFamilySharing() },
                        )

                        val currentPos = env.locationEngine.telemetry.value.coordinate
                        val hasActiveRoute = env.locationEngine.routeState.value.phase != NavigationFlow.Phase.FREE

                        when (val active = overlay) {
                            RootOverlay.None -> Unit
                            is RootOverlay.Search -> {
                                SearchScreen(
                                    settings = env.settings,
                                    searchIndexStore = env.searchIndexStore,
                                    cngService = env.cngService,
                                    userPosition = currentPos,
                                    pickingSlot = active.pickingSlot,
                                    hasActiveRoute = hasActiveRoute,
                                    userStore = env.userStore,
                                    tileReleaseStore = env.tileReleaseStore,
                                    tripStore = env.tripStore,
                                    onSelect = { sel ->
                                        val slot = active.pickingSlot
                                        if (slot != null) {
                                            saveSlotPlace(slot, sel)
                                            overlay = RootOverlay.MyPlaces
                                        } else {
                                            overlay = RootOverlay.None
                                            mapController.moveTo(sel.coordinate, zoom = 16.0)
                                        }
                                    },
                                    onRouteTo = { sel ->
                                        overlay = RootOverlay.None
                                        env.locationEngine.buildRoute(sel.coordinate, sel.title)
                                    },
                                    onPickOnMap = {
                                        overlay = RootOverlay.PlacePicker(active.pickingSlot)
                                    },
                                    onClose = {
                                        overlay = if (active.pickingSlot != null) RootOverlay.MyPlaces else RootOverlay.None
                                    },
                                )
                            }
                            RootOverlay.MyPlaces -> {
                                MyPlacesSheet(
                                    settings = env.settings,
                                    searchIndexStore = env.searchIndexStore,
                                    cngService = env.cngService,
                                    userPosition = currentPos,
                                    hasActiveRoute = hasActiveRoute,
                                    userStore = env.userStore,
                                    tileReleaseStore = env.tileReleaseStore,
                                    tripStore = env.tripStore,
                                    onSelect = { sel ->
                                        overlay = RootOverlay.None
                                        mapController.moveTo(sel.coordinate, zoom = 16.0)
                                    },
                                    onRouteTo = { sel ->
                                        overlay = RootOverlay.None
                                        env.locationEngine.buildRoute(sel.coordinate, sel.title)
                                    },
                                    onClose = { overlay = RootOverlay.None },
                                )
                            }
                            is RootOverlay.PlacePicker -> {
                                PlacePickerMap(
                                    settings = env.settings,
                                    searchIndexStore = env.searchIndexStore,
                                    userPosition = currentPos,
                                    tileReleaseStore = env.tileReleaseStore,
                                    slot = active.slot,
                                    userStore = env.userStore,
                                    onConfirm = { sel ->
                                        val slot = active.slot
                                        if (slot != null) {
                                            saveSlotPlace(slot, sel)
                                            overlay = RootOverlay.MyPlaces
                                        } else {
                                            overlay = RootOverlay.None
                                            env.locationEngine.buildRoute(sel.coordinate, sel.title)
                                        }
                                    },
                                    onCancel = {
                                        overlay = if (active.slot != null) RootOverlay.MyPlaces else RootOverlay.Search()
                                    },
                                )
                            }
                            RootOverlay.Itogi -> {
                                TripStatsScreen(
                                    tripStore = env.tripStore,
                                    userStore = env.userStore,
                                    settings = env.settings,
                                    fineStore = env.fineStore,
                                    onOpenFines = { overlay = RootOverlay.Fines },
                                    onRepeatRoute = { coord, label ->
                                        overlay = RootOverlay.None
                                        env.locationEngine.buildRoute(coord, label)
                                    },
                                    onClose = { overlay = RootOverlay.None },
                                )
                            }
                            RootOverlay.Fines -> {
                                FinesScreen(
                                    tripStore = env.tripStore,
                                    fineStore = env.fineStore,
                                    settings = env.settings,
                                    onClose = { overlay = RootOverlay.None },
                                )
                            }
                            RootOverlay.Settings -> {
                                SettingsScreen(
                                    settings = env.settings,
                                    storage = env.storage,
                                    secretStore = env.secretStore,
                                    cameraStore = env.cameraStore,
                                    tripStore = env.tripStore,
                                    fineStore = env.fineStore,
                                    userStore = env.userStore,
                                    offlineRegionService = env.offlineRegionService,
                                    shareService = env.shareService,
                                    remoteSyncService = env.remoteSyncService,
                                    alertPlayer = env.alertPlayer,
                                    locationEngine = env.locationEngine,
                                    onOpenPlacePicker = { slot ->
                                        overlay = RootOverlay.Search(slot)
                                    },
                                    onOpenFines = { overlay = RootOverlay.Fines },
                                    onClose = { overlay = RootOverlay.None },
                                )
                            }
                        }

                        // Диалог подтверждения для внешних (неподписанных) radarmap:// ссылок
                        untrustedConfirmLink?.let { link ->
                            val colors = LocalRadarColors.current
                            AlertDialog(
                                onDismissRequest = { untrustedConfirmLink = null },
                                containerColor = colors.surface,
                                title = {
                                    Text(
                                        text = if (isUz) "Tashqi havolani bajarish?" else "Выполнить внешнюю ссылку?",
                                        style = RadarTypography.headline,
                                        color = colors.textPrimary,
                                    )
                                },
                                text = {
                                    Text(
                                        text = if (isUz) "Boshqa ilova RadarMap’da amalni ishga tushirmoqchi. Davom etasizmi?"
                                        else "Другое приложение запрашивает действие в RadarMap. Подтвердить?",
                                        style = RadarTypography.body,
                                        color = colors.textSecondary,
                                    )
                                },
                                confirmButton = {
                                    TextButton(
                                        onClick = {
                                            val target = link
                                            untrustedConfirmLink = null
                                            executeDeepLink(target)
                                        },
                                    ) {
                                        Text(if (isUz) "Ha" else "Выполнить", color = colors.accent)
                                    }
                                },
                                dismissButton = {
                                    TextButton(onClick = { untrustedConfirmLink = null }) {
                                        Text(if (isUz) "Bekor qilish" else "Отмена", color = colors.textSecondary)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
