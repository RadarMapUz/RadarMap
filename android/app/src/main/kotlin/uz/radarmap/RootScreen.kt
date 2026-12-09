package uz.radarmap

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import uz.radarmap.domain.Sun
import uz.radarmap.domain.VoiceLanguage
import uz.radarmap.feature.fines.FinesScreen
import uz.radarmap.feature.map.MapScreen
import uz.radarmap.feature.onboarding.OnboardingScreen
import uz.radarmap.feature.search.SearchScreen
import uz.radarmap.feature.settings.SettingsScreen
import uz.radarmap.feature.trip.TripStatsScreen
import uz.radarmap.map.RadarMapController
import java.util.UUID

private sealed interface RootOverlay {
    data object None : RootOverlay
    data class Search(val pickingSlot: PlaceSlot? = null) : RootOverlay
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
    val appSettings by env.settings.state.collectAsState()
    val telemetry by env.locationEngine.telemetry.collectAsState()
    val isCarConnected by CarSessionBridge.isCarConnected.collectAsState()
    val mapController = remember { RadarMapController() }

    var onboardingCompleted by remember { mutableStateOf<Boolean?>(null) }
    var overlay by remember { mutableStateOf<RootOverlay>(RootOverlay.None) }
    var pickingPlaceSlot by remember { mutableStateOf<PlaceSlot?>(null) }
    var pickingRoutePoint by remember { mutableStateOf(false) }
    var untrustedConfirmLink by remember { mutableStateOf<DeepLink?>(null) }
    var overridePhoneMap by remember { mutableStateOf(false) }

    LaunchedEffect(isCarConnected) {
        if (!isCarConnected) overridePhoneMap = false
    }

    val showingCarHandoff = onboardingCompleted == true &&
        isCarConnected &&
        !overridePhoneMap &&
        overlay == RootOverlay.None &&
        pickingPlaceSlot == null &&
        !pickingRoutePoint &&
        untrustedConfirmLink == null

    LaunchedEffect(showingCarHandoff) {
        onCarHandoffShowingChanged(showingCarHandoff)
    }

    LaunchedEffect(Unit) {
        onboardingCompleted = env.storage.getOrDefault(Storage.Keys.HAS_COMPLETED_ONBOARDING, false)
        env.locationEngine.startObserving()
    }

    val isUz = appSettings.language == AppLanguage.UZ
    val daylight = when (appSettings.mapAppearance) {
        MapAppearance.LIGHT -> true
        MapAppearance.DARK -> false
        MapAppearance.AUTO -> Sun.isDaytime(telemetry.coordinate, System.currentTimeMillis() / 1000.0)
    }

    LaunchedEffect(daylight) {
        onDaylightChanged(daylight)
    }

    fun executeDeepLink(link: DeepLink) {
        when (link) {
            DeepLink.StartTrip -> {
                overlay = RootOverlay.None
                env.locationEngine.startTrip(manual = true)
            }
            DeepLink.StopTrip -> {
                env.locationEngine.stopTrip(uz.radarmap.domain.NavigationFlow.TripEnd.MANUAL)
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
                // Короткая пауза чтения DataStore (доли миллисекунды)
                Box(modifier = Modifier.fillMaxSize())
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
                BackHandler(enabled = overlay != RootOverlay.None || pickingPlaceSlot != null || pickingRoutePoint) {
                    when {
                        pickingPlaceSlot != null -> {
                            pickingPlaceSlot = null
                            overlay = RootOverlay.Settings
                        }
                        pickingRoutePoint -> {
                            pickingRoutePoint = false
                            overlay = RootOverlay.Search()
                        }
                        else -> overlay = RootOverlay.None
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
                        onOpenItogi = { overlay = RootOverlay.Itogi },
                        onOpenFines = { overlay = RootOverlay.Fines },
                        onOpenSettings = { overlay = RootOverlay.Settings },
                        onOpenTripDetail = { overlay = RootOverlay.Itogi },
                        isPickingPlace = pickingPlaceSlot != null || pickingRoutePoint,
                        onPickedPlace = { point ->
                            val slot = pickingPlaceSlot
                            if (slot != null) {
                                val title = when (slot) {
                                    PlaceSlot.HOME -> if (isUz) "Uy" else "Дом"
                                    PlaceSlot.WORK -> if (isUz) "Ish" else "Работа"
                                }
                                scope.launch {
                                    env.settings.setPlaceSlot(
                                        slot,
                                        SavedPlace(UUID.randomUUID().toString(), title, "", point.lat, point.lon),
                                    )
                                    val domainPlace = uz.radarmap.domain.SavedPlace(
                                        id = slot.name.lowercase(),
                                        title = title,
                                        lat = point.lat,
                                        lon = point.lon,
                                        kind = slot.name.lowercase(),
                                    )
                                    if (slot == PlaceSlot.HOME) env.userStore.setHome(domainPlace)
                                    else env.userStore.setWork(domainPlace)
                                }
                                pickingPlaceSlot = null
                                overlay = RootOverlay.Settings
                            } else if (pickingRoutePoint) {
                                pickingRoutePoint = false
                                env.locationEngine.buildRoute(point, if (isUz) "Xaritadagi nuqta" else "Точка на карте")
                            }
                        },
                        onCancelPickPlace = {
                            if (pickingPlaceSlot != null) {
                                pickingPlaceSlot = null
                                overlay = RootOverlay.Settings
                            } else {
                                pickingRoutePoint = false
                            }
                        },
                        mobileCameraService = env.mobileCameraService,
                    )

                    when (val active = overlay) {
                        RootOverlay.None -> Unit
                        is RootOverlay.Search -> {
                            SearchScreen(
                                settings = env.settings,
                                searchIndexStore = env.searchIndexStore,
                                cngService = env.cngService,
                                userPosition = telemetry.coordinate,
                                pickingSlot = active.pickingSlot,
                                onSelect = { sel ->
                                    val slot = active.pickingSlot
                                    if (slot != null) {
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
                                            if (slot == PlaceSlot.HOME) env.userStore.setHome(dp)
                                            else env.userStore.setWork(dp)
                                        }
                                        overlay = RootOverlay.Settings
                                    } else {
                                        overlay = RootOverlay.None
                                        env.locationEngine.buildRoute(sel.coordinate, sel.title)
                                    }
                                },
                                onPickOnMap = {
                                    if (active.pickingSlot != null) {
                                        pickingPlaceSlot = active.pickingSlot
                                    } else {
                                        pickingRoutePoint = true
                                    }
                                    overlay = RootOverlay.None
                                },
                                onClose = { overlay = RootOverlay.None },
                            )
                        }
                        RootOverlay.Itogi -> {
                            TripStatsScreen(
                                tripStore = env.tripStore,
                                userStore = env.userStore,
                                settings = env.settings,
                                onOpenFines = { overlay = RootOverlay.Fines },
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
