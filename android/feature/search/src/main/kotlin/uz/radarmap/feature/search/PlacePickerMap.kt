package uz.radarmap.feature.search

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import uz.radarmap.data.AppSettings
import uz.radarmap.data.PlaceSlot
import uz.radarmap.data.UserPlacesAndCarStore
import uz.radarmap.designsystem.CircleControl
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.MapSurface
import uz.radarmap.designsystem.PrimaryButton
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSpace
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.SheetHeader
import uz.radarmap.domain.AddressBook
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.TileRelease
import uz.radarmap.map.RadarMapController
import uz.radarmap.map.RadarMapView
import uz.radarmap.network.SearchIndexStore
import uz.radarmap.network.TileReleaseStore

private val PIN_HEAD_SIZE = 44.dp
private val PIN_STEM_HEIGHT = 14.dp
private val PIN_LIFT_DP = 10.dp

/**
 * Полноэкранный выбор точки на карте 1:1 с `s34-1210/PlacePickerMap.swift`:
 * - Сверху `SheetHeader` («Дом на карте» / «Работа на карте» / «Выбрать на карте»).
 * - В центре чистая северная `RadarMapView` без камер + булавка без теней + `CircleControl`s (`edgeOverMap`).
 * - Внизу панель `MapSurface` (`cornerPanel = 20dp`, `edgeOverMap = 1dp`, ноль теней, сетка 8 pt).
 */
@Composable
fun PlacePickerMap(
    settings: AppSettings,
    searchIndexStore: SearchIndexStore,
    userPosition: GeoPoint?,
    tileReleaseStore: TileReleaseStore? = null,
    slot: PlaceSlot? = null,
    initialPoint: GeoPoint? = null,
    initialTitle: String? = null,
    userStore: UserPlacesAndCarStore? = null,
    onConfirm: (SearchSelection) -> Unit,
    onCancel: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val appState by settings.state.collectAsStateWithLifecycle()
    val tileRelease by (tileReleaseStore?.release?.collectAsStateWithLifecycle() ?: remember { mutableStateOf<TileRelease?>(null) })

    val isUz = isUzbekLanguage(appState.language)
    val lang = if (isUz) "uz" else "ru"
    val isDark = !colors.isDaylight

    val existingSlotPlace = remember(slot, appState.homePlace, appState.workPlace) {
        when (slot) {
            PlaceSlot.HOME -> appState.homePlace
            PlaceSlot.WORK -> appState.workPlace
            null -> null
        }
    }

    val startPoint = remember(initialPoint, existingSlotPlace, userPosition) {
        initialPoint
            ?: existingSlotPlace?.coordinate
            ?: userPosition
            ?: AppConfig.MAP_FALLBACK_CENTER
    }

    val startTitle = remember(initialTitle, existingSlotPlace, isUz) {
        val candidate = initialTitle ?: existingSlotPlace?.name
        PlaceNameHelper.usable(candidate)?.takeIf { !PlaceNameHelper.isPlaceholder(it, isUz) }
    }

    val mapController = remember { RadarMapController() }
    val cameraSnapshot by mapController.cameraPosition.collectAsStateWithLifecycle()
    val isStyleLoaded by mapController.isStyleLoaded.collectAsStateWithLifecycle()

    var settledCenter by remember { mutableStateOf(startPoint) }
    var isMoving by remember { mutableStateOf(false) }
    var gestureTick by remember { mutableIntStateOf(0) }
    var mapReady by remember { mutableStateOf(false) }

    var resolvedTitle by remember { mutableStateOf(startTitle) }
    var resolvedForPoint by remember { mutableStateOf(if (startTitle != null) startPoint else null) }
    var isLookingUp by remember { mutableStateOf(startTitle == null) }
    var isSaving by remember { mutableStateOf(false) }

    var cachedBook by remember { mutableStateOf<AddressBook?>(null) }
    var cachedBookKey by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = !isSaving) { onCancel() }

    // Держим чистую северную карту без камер и без 3D-наклона
    LaunchedEffect(mapReady, isDark, tileRelease, appState.placesLayerEnabled, lang) {
        if (!mapReady) return@LaunchedEffect
        mapController.setFollowing(false)
        mapController.setCameras(emptyList())
        mapController.setStyleConfig(
            isDark = isDark,
            driveMode = false,
            drive3d = false,
            showBuildings3d = false,
            showHouses = true,
            showPlaces = appState.placesLayerEnabled,
            labelLanguage = lang,
            release = tileRelease,
        )
    }

    // Показываем голубую точку текущего положения (если есть GPS)
    LaunchedEffect(userPosition, isStyleLoaded) {
        if (!isStyleLoaded) return@LaunchedEffect
        val pos = userPosition
        if (pos != null) {
            mapController.setUserPosition(pos, 0.0, 0.0)
        }
    }

    // Остановка карты после жеста / перелёта: булавка опускается и запускается поиск адреса
    LaunchedEffect(mapReady, gestureTick, cameraSnapshot.center.lat, cameraSnapshot.center.lon) {
        if (!mapReady) return@LaunchedEffect
        val liveCenter = cameraSnapshot.center
        val moved = GeoMath.fastDistance(liveCenter, settledCenter) >= 1.0
        if (moved && !isMoving) {
            isMoving = true
        }
        if (isMoving || moved) {
            delay(280L)
            isMoving = false
            if (moved) {
                settledCenter = liveCenter
            }
        }
    }

    // Определение человеческого адреса под булавкой (свой AddressBook <= 60м -> Geocoder -> null)
    LaunchedEffect(settledCenter.lat, settledCenter.lon, isUz) {
        val target = settledCenter
        val prevResolved = resolvedForPoint
        if (prevResolved != null &&
            resolvedTitle != null &&
            GeoMath.fastDistance(prevResolved, target) < 1.0
        ) {
            isLookingUp = false
            return@LaunchedEffect
        }
        isLookingUp = true
        val res = PlaceTitleResolver.resolveAddress(
            context = context,
            searchIndexStore = searchIndexStore,
            point = target,
            isUz = isUz,
            cachedBook = cachedBook,
            cachedBookKey = cachedBookKey,
        )
        cachedBook = res.book
        cachedBookKey = res.bookKey
        resolvedTitle = res.title
        resolvedForPoint = target
        isLookingUp = false
    }

    val pinIcon = when (slot) {
        PlaceSlot.HOME -> "home"
        PlaceSlot.WORK -> "work"
        null -> "pin"
    }

    val navTitle = when (slot) {
        PlaceSlot.HOME -> if (isUz) "Uy xaritada" else "Дом на карте"
        PlaceSlot.WORK -> if (isUz) "Ish xaritada" else "Работа на карте"
        null -> if (isUz) "Xaritadan tanlash" else "Выбрать на карте"
    }

    val confirmLabel = when (slot) {
        PlaceSlot.HOME -> slotSaveTitle(PlaceSlot.HOME, isUz)
        PlaceSlot.WORK -> slotSaveTitle(PlaceSlot.WORK, isUz)
        null -> if (isUz) "Shu nuqtani tanlash" else "Выбрать эту точку"
    }

    val isBusy = isMoving || isLookingUp
    val headlineText = when {
        isBusy -> if (isUz) "Manzil izlanmoqda…" else "Ищу адрес…"
        else -> PlaceNameHelper.shown(resolvedTitle, isUz)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        Surface(color = colors.surface) {
            SheetHeader(
                title = navTitle,
                onClose = { if (!isSaving) onCancel() },
                contentPadding = PaddingValues(
                    start = RadarSpace.edge,
                    end = RadarSpace.gap,
                    top = RadarSpace.edge,
                    bottom = RadarSpace.gap,
                ),
                modifier = Modifier.statusBarsPadding(),
            )
        }

        // Верхняя зона — живая карта и булавка строго в её центре
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            RadarMapView(
                controller = mapController,
                tileReleaseStore = tileReleaseStore,
                initialCenter = startPoint,
                initialZoom = 16.5,
                isDark = isDark,
                drive3d = false,
                showCompassRing = false,
                showHorizonHaze = false,
                onUserGesture = {
                    isMoving = true
                    gestureTick++
                },
                onMapReady = { ctrl ->
                    ctrl.setFollowing(false)
                    ctrl.setCameras(emptyList())
                    ctrl.setStyleConfig(
                        isDark = isDark,
                        driveMode = false,
                        drive3d = false,
                        showBuildings3d = false,
                        showHouses = true,
                        showPlaces = appState.placesLayerEnabled,
                        labelLanguage = lang,
                        release = tileRelease,
                    )
                    val pos = userPosition
                    if (pos != null) {
                        ctrl.setUserPosition(pos, 0.0, 0.0)
                    }
                    mapReady = true
                },
                modifier = Modifier.fillMaxSize(),
            )

            // Булавка строго по центру области карты (без теней)
            PickerCenterPin(
                icon = pinIcon,
                isMoving = isMoving,
                modifier = Modifier.align(Alignment.Center),
            )

            // Столбик управления «+ / − / к себе» (`CircleControl` с `1dp edgeOverMap`)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(RadarSpace.edge),
                verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
            ) {
                CircleControl(
                    onClick = { mapController.zoomIn() },
                    modifier = Modifier.semantics {
                        contentDescription = if (isUz) "Yaqinlashtirish" else "Приблизить"
                    },
                ) {
                    RadarUiIcon(name = "plus", tint = colors.textPrimary, size = 20.dp)
                }
                CircleControl(
                    onClick = { mapController.zoomOut() },
                    modifier = Modifier.semantics {
                        contentDescription = if (isUz) "Uzoqlashtirish" else "Отдалить"
                    },
                ) {
                    RadarUiIcon(name = "minus", tint = colors.textPrimary, size = 20.dp)
                }
                val mePos = userPosition
                if (mePos != null) {
                    CircleControl(
                        onClick = {
                            isMoving = true
                            gestureTick++
                            mapController.moveTo(
                                point = mePos,
                                zoom = 16.5,
                                bearingDeg = 0.0,
                                pitchDeg = 0.0,
                                animated = true,
                            )
                        },
                        modifier = Modifier.semantics {
                            contentDescription = if (isUz) "Mening joylashuvim" else "Моё местоположение"
                        },
                    ) {
                        RadarUiIcon(name = "locationFill", tint = colors.textPrimary, size = 19.dp)
                    }
                }
            }
        }

        // Нижняя панель `cornerPanel = 20dp` с кромкой `edgeOverMap = 1dp`, ноль теней
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.background)
                .navigationBarsPadding()
                .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
        ) {
            MapSurface(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = RadarRadius.cornerPanel,
                borderColor = colors.edgeOverMap,
                contentPadding = PaddingValues(RadarSpace.edge),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = RadarRadius.controlSize),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                        ) {
                            Text(
                                text = headlineText,
                                style = RadarTypography.headline,
                                color = colors.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (isUz) "Tuzatish uchun xaritani suring"
                                else "Сдвиньте карту, чтобы поправить",
                                style = RadarTypography.body,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (isBusy || isSaving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = colors.accent,
                            )
                        }
                    }

                    PrimaryButton(
                        text = confirmLabel,
                        enabled = !isSaving,
                        onClick = {
                            if (isSaving) return@PrimaryButton
                            isSaving = true
                            val targetPoint = if (mapReady) cameraSnapshot.center else settledCenter
                            scope.launch {
                                val resolved = resolvedForPoint
                                var candidate = if (resolved != null &&
                                    GeoMath.fastDistance(resolved, targetPoint) < 2.0
                                ) {
                                    resolvedTitle
                                } else {
                                    PlaceTitleResolver.ownAddress(targetPoint, cachedBook)
                                }
                                if (candidate == null) {
                                    candidate = withTimeoutOrNull(1_000L) {
                                        PlaceTitleResolver.resolveAddress(
                                            context = context,
                                            searchIndexStore = searchIndexStore,
                                            point = targetPoint,
                                            isUz = isUz,
                                            cachedBook = cachedBook,
                                            cachedBookKey = cachedBookKey,
                                        ).title
                                    }
                                }
                                val finalTitle = PlaceNameHelper.shown(candidate, isUz)
                                val activeSlot = slot
                                if (activeSlot != null) {
                                    saveSlotPlace(
                                        settings = settings,
                                        userStore = userStore,
                                        slot = activeSlot,
                                        title = finalTitle,
                                        subtitle = "",
                                        coordinate = targetPoint,
                                    )
                                }
                                isSaving = false
                                onConfirm(
                                    SearchSelection(
                                        title = finalTitle,
                                        subtitle = "",
                                        coordinate = targetPoint,
                                    ),
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun PickerCenterPin(
    icon: String,
    isMoving: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val liftDp by animateDpAsState(
        targetValue = if (isMoving) PIN_LIFT_DP else 0.dp,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 500f),
        label = "pickerPinLift",
    )
    // Полувысота всей булавки (44 + 14) / 2 = 29dp: остриё ножки касается ровно центра метки на земле
    val baseOffsetY = -((PIN_HEAD_SIZE + PIN_STEM_HEIGHT) / 2)

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        // Неподвижная метка точки на земле (показывает, куда опустится булавка)
        val groundMarkColor = colors.textPrimary.copy(alpha = 0.25f)
        Canvas(modifier = Modifier.size(width = 12.dp, height = 5.dp)) {
            drawOval(color = groundMarkColor)
        }

        // Головка + ножка поднимаются вверх при сдвиге карты (ноль .shadow())
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.offset(y = baseOffsetY - liftDp),
        ) {
            Box(
                modifier = Modifier
                    .size(PIN_HEAD_SIZE)
                    .clip(CircleShape)
                    .background(colors.accentFill)
                    .border(2.dp, colors.onAccentFill, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                RadarUiIcon(
                    name = icon,
                    tint = colors.onAccentFill,
                    size = 20.dp,
                )
            }
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(PIN_STEM_HEIGHT)
                    .background(colors.accentFill),
            )
        }
    }
}
