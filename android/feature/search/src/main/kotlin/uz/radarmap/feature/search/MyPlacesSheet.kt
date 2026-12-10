package uz.radarmap.feature.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import uz.radarmap.data.AppSettings
import uz.radarmap.data.PlaceSlot
import uz.radarmap.data.SavedPlace
import uz.radarmap.data.TripStore
import uz.radarmap.data.UserPlacesAndCarStore
import uz.radarmap.designsystem.EmptyState
import uz.radarmap.designsystem.FormHeader
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSpace
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RecentPlaceLook
import uz.radarmap.designsystem.RowDivider
import uz.radarmap.designsystem.RowGroup
import uz.radarmap.designsystem.RowMetrics
import uz.radarmap.designsystem.SheetHeader
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.network.CngService
import uz.radarmap.network.SearchIndexStore
import uz.radarmap.network.TileReleaseStore

private sealed interface MyPlacesSubScreen {
    data class AssignSlotSearch(val slot: PlaceSlot, val previous: SavedPlace?) : MyPlacesSubScreen
    data class AssignSlotMap(val slot: PlaceSlot, val previous: SavedPlace?) : MyPlacesSubScreen
    data object PickFavoriteSearch : MyPlacesSubScreen
    data object PickFavoriteMap : MyPlacesSubScreen
}

/**
 * Лист «Мои места» 1:1 с `s34-1210/MyPlacesSheet.swift` и единым языком дизайна (§4.6):
 * - Шапка `SheetHeader` «Мои места» / «Mening joylarim».
 * - Секция 1 (`RowGroup`): чистые строки Дом (`IconTone.BLUE`) и Работа (`IconTone.AMBER`).
 *   Касание строки сразу строит маршрут (или открывает выбор, если место не задано);
 *   справа «Изменить» / «Задать» с меню выбора (текущее место, поиск, карта, удалить).
 * - Секция 2 (`RowGroup`): Избранное с плиткой вида заведения (`IconTone.ofVenueKind(...)` или `IconTone.NEUTRAL`),
 *   касание строки строит маршрут, справа меню «…» (карта, удалить).
 * - Секции «Недавние» и синих стрелок маршрута в строках НЕТ (недавние живут в Поиске).
 */
@Composable
fun MyPlacesSheet(
    settings: AppSettings,
    searchIndexStore: SearchIndexStore,
    cngService: CngService,
    userPosition: GeoPoint?,
    onSelect: (SearchSelection) -> Unit,
    onRouteTo: ((SearchSelection) -> Unit)? = null,
    onAddStop: ((SearchSelection) -> Unit)? = null,
    hasActiveRoute: Boolean = false,
    userStore: UserPlacesAndCarStore? = null,
    tileReleaseStore: TileReleaseStore? = null,
    tripStore: TripStore? = null,
    onClose: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val appState by settings.state.collectAsStateWithLifecycle()

    val isUz = isUzbekLanguage(appState.language)
    val lang = if (isUz) "uz" else "ru"
    val effectiveRoute: (SearchSelection) -> Unit = onRouteTo ?: onSelect

    var subScreen by remember { mutableStateOf<MyPlacesSubScreen?>(null) }
    var pendingFavorite by remember { mutableStateOf<SearchSelection?>(null) }
    var favoriteNameInput by remember { mutableStateOf("") }
    var undoState by remember { mutableStateOf<PlaceUndoState?>(null) }

    fun triggerPrimaryRoute(sel: SearchSelection) {
        if (hasActiveRoute && onAddStop != null) {
            onAddStop(sel)
        } else {
            effectiveRoute(sel)
        }
    }

    fun assignCurrentPositionToSlot(slot: PlaceSlot, prev: SavedPlace?) {
        val pos = userPosition ?: return
        scope.launch {
            val resolved = withTimeoutOrNull(1_000L) {
                PlaceTitleResolver.resolveAddress(
                    context = context,
                    searchIndexStore = searchIndexStore,
                    point = pos,
                    isUz = isUz,
                ).title
            }
            val finalTitle = PlaceNameHelper.shown(resolved, isUz)
            saveSlotPlace(
                settings = settings,
                userStore = userStore,
                slot = slot,
                title = finalTitle,
                subtitle = "",
                coordinate = pos,
            )
            undoState = PlaceUndoState(
                text = "${slotName(slot, isUz)}: $finalTitle",
                onUndo = {
                    scope.launch { restoreSlotPlace(settings, userStore, slot, prev) }
                },
            )
        }
    }

    // Вложенные экраны назначения Дом/Работа и добавления в Избранное
    when (val sub = subScreen) {
        is MyPlacesSubScreen.AssignSlotSearch -> {
            BackHandler { subScreen = null }
            SearchScreen(
                settings = settings,
                searchIndexStore = searchIndexStore,
                cngService = cngService,
                userPosition = userPosition,
                pickingSlot = sub.slot,
                userStore = userStore,
                tileReleaseStore = tileReleaseStore,
                tripStore = tripStore,
                onSelect = { sel ->
                    subScreen = null
                    undoState = PlaceUndoState(
                        text = "${slotName(sub.slot, isUz)}: ${sel.title}",
                        onUndo = {
                            scope.launch { restoreSlotPlace(settings, userStore, sub.slot, sub.previous) }
                        },
                    )
                },
                onPickOnMap = {
                    subScreen = MyPlacesSubScreen.AssignSlotMap(sub.slot, sub.previous)
                },
                onClose = { subScreen = null },
            )
            return
        }
        is MyPlacesSubScreen.AssignSlotMap -> {
            PlacePickerMap(
                settings = settings,
                searchIndexStore = searchIndexStore,
                userPosition = userPosition,
                tileReleaseStore = tileReleaseStore,
                slot = sub.slot,
                userStore = userStore,
                onConfirm = { sel ->
                    subScreen = null
                    undoState = PlaceUndoState(
                        text = "${slotName(sub.slot, isUz)}: ${sel.title}",
                        onUndo = {
                            scope.launch { restoreSlotPlace(settings, userStore, sub.slot, sub.previous) }
                        },
                    )
                },
                onCancel = { subScreen = null },
            )
            return
        }
        MyPlacesSubScreen.PickFavoriteSearch -> {
            BackHandler { subScreen = null }
            SearchScreen(
                settings = settings,
                searchIndexStore = searchIndexStore,
                cngService = cngService,
                userPosition = userPosition,
                favoritePick = true,
                userStore = userStore,
                tileReleaseStore = tileReleaseStore,
                tripStore = tripStore,
                onSelect = { sel ->
                    subScreen = null
                    favoriteNameInput = ""
                    pendingFavorite = sel
                },
                onPickOnMap = {
                    subScreen = MyPlacesSubScreen.PickFavoriteMap
                },
                onClose = { subScreen = null },
            )
            return
        }
        MyPlacesSubScreen.PickFavoriteMap -> {
            PlacePickerMap(
                settings = settings,
                searchIndexStore = searchIndexStore,
                userPosition = userPosition,
                tileReleaseStore = tileReleaseStore,
                userStore = userStore,
                onConfirm = { sel ->
                    subScreen = null
                    favoriteNameInput = ""
                    pendingFavorite = sel
                },
                onCancel = { subScreen = null },
            )
            return
        }
        null -> Unit
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            SheetHeader(
                title = if (isUz) "Mening joylarim" else "Мои места",
                doneLabel = if (isUz) "Tayyor" else "Готово",
                onClose = onClose,
                contentPadding = PaddingValues(
                    start = RadarSpace.edge,
                    end = RadarSpace.gap,
                    top = RadarSpace.edge,
                    bottom = RadarSpace.gap,
                ),
            )

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = RadarSpace.edge,
                    end = RadarSpace.edge,
                    top = RadarSpace.gap,
                    bottom = RadarSpace.section,
                ),
            ) {
                // 1. Дом и Работа — чистые строки в одном RowGroup (Дом = BLUE, Работа = AMBER)
                item("slots_group") {
                    RowGroup {
                        val slots = listOf(PlaceSlot.HOME, PlaceSlot.WORK)
                        slots.forEachIndexed { idx, slot ->
                            if (idx > 0) RowDivider(insetStart = RowMetrics.dividerLeading)
                            val place = if (slot == PlaceSlot.HOME) appState.homePlace else appState.workPlace
                            val slotTitle = slotName(slot, isUz)
                            val iconName = if (slot == PlaceSlot.HOME) "home" else "work"
                            val setTone = if (slot == PlaceSlot.HOME) IconTone.BLUE else IconTone.AMBER
                            val addressCaption = if (place != null) {
                                if (
                                    (place.name == "Дом" || place.name == "Uy" || place.name == "Работа" || place.name == "Ish") &&
                                    place.subtitle.isNotBlank()
                                ) {
                                    PlaceNameHelper.shown(place.subtitle, isUz)
                                } else {
                                    PlaceNameHelper.shown(place.name, isUz)
                                }
                            } else {
                                when (slot) {
                                    PlaceSlot.HOME -> if (isUz) "Belgilanmagan" else "Не задан"
                                    PlaceSlot.WORK -> if (isUz) "Belgilanmagan" else "Не задана"
                                }
                            }
                            val sel = place?.let {
                                SearchSelection(
                                    title = slotTitle,
                                    subtitle = addressCaption,
                                    coordinate = it.coordinate,
                                )
                            }
                            var assignMenuOpen by remember(slot) { mutableStateOf(false) }

                            PlaceRow(
                                icon = iconName,
                                iconTone = if (place != null) setTone else IconTone.NEUTRAL,
                                title = slotTitle,
                                caption = addressCaption,
                                onClick = {
                                    if (sel != null) {
                                        triggerPrimaryRoute(sel)
                                    } else {
                                        subScreen = MyPlacesSubScreen.AssignSlotSearch(slot, null)
                                    }
                                },
                                contextMenu = if (sel != null) {
                                    { dismiss ->
                                        PlaceRouteContextMenuItems(
                                            hasActiveRoute = hasActiveRoute,
                                            isUz = isUz,
                                            onShowOnMap = { onSelect(sel) },
                                            onReplaceDestination = { effectiveRoute(sel) },
                                            onDismiss = dismiss,
                                        )
                                    }
                                } else null,
                                trailing = {
                                    Box {
                                        Box(
                                            modifier = Modifier
                                                .defaultMinSize(
                                                    minWidth = RadarRadius.controlSize,
                                                    minHeight = RadarRadius.controlSize,
                                                )
                                                .clip(RoundedCornerShape(RadarRadius.cornerSmall))
                                                .clickable(role = Role.Button) { assignMenuOpen = true }
                                                .padding(horizontal = RadarSpace.gap, vertical = RadarSpace.gap),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = if (place != null) {
                                                    if (isUz) "O‘zgartirish" else "Изменить"
                                                } else {
                                                    if (isUz) "Belgilash" else "Задать"
                                                },
                                                style = RadarTypography.bodyMedium,
                                                color = colors.accent,
                                                maxLines = 1,
                                            )
                                        }
                                        DropdownMenu(
                                            expanded = assignMenuOpen,
                                            onDismissRequest = { assignMenuOpen = false },
                                            containerColor = colors.surface,
                                        ) {
                                            if (userPosition != null) {
                                                DropdownMenuItem(
                                                    text = {
                                                        Text(
                                                            text = if (isUz) "Hozirgi joy" else "Текущее место",
                                                            style = RadarTypography.body,
                                                            color = colors.textPrimary,
                                                        )
                                                    },
                                                    leadingIcon = {
                                                        RadarUiIcon(name = "locationFill", tint = colors.textSecondary, size = 16.dp)
                                                    },
                                                    onClick = {
                                                        assignMenuOpen = false
                                                        assignCurrentPositionToSlot(slot, place)
                                                    },
                                                )
                                            }
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        text = if (isUz) "Manzil izlash" else "Найти адрес",
                                                        style = RadarTypography.body,
                                                        color = colors.textPrimary,
                                                    )
                                                },
                                                leadingIcon = {
                                                    RadarUiIcon(name = "search", tint = colors.textSecondary, size = 16.dp)
                                                },
                                                onClick = {
                                                    assignMenuOpen = false
                                                    subScreen = MyPlacesSubScreen.AssignSlotSearch(slot, place)
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        text = if (isUz) "Xaritadan tanlash" else "Выбрать на карте",
                                                        style = RadarTypography.body,
                                                        color = colors.textPrimary,
                                                    )
                                                },
                                                leadingIcon = {
                                                    RadarUiIcon(name = "map", tint = colors.textSecondary, size = 16.dp)
                                                },
                                                onClick = {
                                                    assignMenuOpen = false
                                                    subScreen = MyPlacesSubScreen.AssignSlotMap(slot, place)
                                                },
                                            )
                                            if (place != null) {
                                                DropdownMenuItem(
                                                    text = {
                                                        Text(
                                                            text = if (isUz) "O‘chirish" else "Удалить",
                                                            style = RadarTypography.body,
                                                            color = colors.danger,
                                                        )
                                                    },
                                                    leadingIcon = {
                                                        RadarUiIcon(name = "trash", tint = colors.danger, size = 16.dp)
                                                    },
                                                    onClick = {
                                                        assignMenuOpen = false
                                                        val prev = place
                                                        scope.launch {
                                                            restoreSlotPlace(settings, userStore, slot, null)
                                                            undoState = PlaceUndoState(
                                                                text = when (slot) {
                                                                    PlaceSlot.HOME -> if (isUz) "Uy o‘chirildi" else "Дом удалён"
                                                                    PlaceSlot.WORK -> if (isUz) "Ish o‘chirildi" else "Работа удалена"
                                                                },
                                                                onUndo = {
                                                                    scope.launch { restoreSlotPlace(settings, userStore, slot, prev) }
                                                                },
                                                            )
                                                        }
                                                    },
                                                )
                                            }
                                        }
                                    }
                                },
                            )
                        }
                    }
                }

                // 2. Избранное (плитка вида заведения по IconTone.ofVenueKind, касание строит маршрут)
                item("favorites_spacer") { Spacer(Modifier.height(RadarSpace.section)) }
                item("favorites_header") {
                    FormHeader(text = if (isUz) "Tanlanganlar" else "Избранное")
                }

                if (appState.favorites.isEmpty()) {
                    item("favorites_empty") {
                        EmptyState(
                            icon = "star",
                            iconTone = IconTone.NEUTRAL,
                            title = if (isUz) "Tanlanganlar hali yo‘q" else "Избранного пока нет",
                            message = if (isUz) "Dacha, sportzal, ota-ona — bir bosishda marshrut"
                            else "Дача, спортзал, родители — маршрут в одно касание",
                            actionTitle = if (isUz) "Joy qo‘shish" else "Добавить место",
                            onAction = { subScreen = MyPlacesSubScreen.PickFavoriteSearch },
                            inCard = false,
                        )
                    }
                } else {
                    item("favorites_group") {
                        RowGroup {
                            val favoritesList = appState.favorites
                            favoritesList.forEachIndexed { idx, place ->
                                if (idx > 0) RowDivider(insetStart = RowMetrics.dividerLeading)
                                val shownTitle = PlaceNameHelper.shown(place.name, isUz)
                                val kind = RecentPlaceLook.venueKind(place.name)
                                val favIcon = kind?.let { VenueMeta.icon(it) } ?: "star"
                                val favTone = kind?.let { IconTone.ofVenueKind(it) } ?: IconTone.NEUTRAL
                                val distText = userPosition?.let {
                                    RadarFormatting.distance(GeoMath.fastDistance(it, place.coordinate), lang)
                                }
                                val caption = listOfNotNull(
                                    place.subtitle.takeIf { it.isNotBlank() && !it.equals(shownTitle, ignoreCase = true) },
                                    distText,
                                ).joinToString(" · ").takeIf { it.isNotEmpty() }
                                val sel = SearchSelection(
                                    title = shownTitle,
                                    subtitle = place.subtitle,
                                    coordinate = place.coordinate,
                                )
                                var menuOpen by remember(place.id) { mutableStateOf(false) }

                                PlaceRow(
                                    icon = favIcon,
                                    iconTone = favTone,
                                    title = shownTitle,
                                    caption = caption,
                                    onClick = { triggerPrimaryRoute(sel) },
                                    contextMenu = { dismiss ->
                                        PlaceRouteContextMenuItems(
                                            hasActiveRoute = hasActiveRoute,
                                            isUz = isUz,
                                            onShowOnMap = { onSelect(sel) },
                                            onReplaceDestination = { effectiveRoute(sel) },
                                            onDismiss = dismiss,
                                        )
                                    },
                                    trailing = {
                                        Box {
                                            Box(
                                                modifier = Modifier
                                                    .size(RadarRadius.controlSize)
                                                    .clip(CircleShape)
                                                    .semantics {
                                                        contentDescription = if (isUz) "Yana" else "Ещё"
                                                    }
                                                    .clickable(role = Role.Button) { menuOpen = true },
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                RadarUiIcon(
                                                    name = "ellipsis",
                                                    tint = colors.textSecondary,
                                                    size = 16.dp,
                                                )
                                            }
                                            DropdownMenu(
                                                expanded = menuOpen,
                                                onDismissRequest = { menuOpen = false },
                                                containerColor = colors.surface,
                                            ) {
                                                DropdownMenuItem(
                                                    text = {
                                                        Text(
                                                            text = if (isUz) "Xaritada ko‘rsatish" else "Показать на карте",
                                                            style = RadarTypography.body,
                                                            color = colors.textPrimary,
                                                        )
                                                    },
                                                    leadingIcon = {
                                                        RadarUiIcon(name = "map", tint = colors.textSecondary, size = 16.dp)
                                                    },
                                                    onClick = {
                                                        menuOpen = false
                                                        onSelect(sel)
                                                    },
                                                )
                                                DropdownMenuItem(
                                                    text = {
                                                        Text(
                                                            text = if (isUz) "O‘chirish" else "Удалить",
                                                            style = RadarTypography.body,
                                                            color = colors.danger,
                                                        )
                                                    },
                                                    leadingIcon = {
                                                        RadarUiIcon(
                                                            name = "trash",
                                                            tint = colors.danger,
                                                            size = 16.dp,
                                                        )
                                                    },
                                                    onClick = {
                                                        menuOpen = false
                                                        val prevList = appState.favorites
                                                        scope.launch {
                                                            removeFavoritePlace(
                                                                settings = settings,
                                                                userStore = userStore,
                                                                currentFavorites = prevList,
                                                                placeId = place.id,
                                                            )
                                                            undoState = PlaceUndoState(
                                                                text = if (isUz) "Tanlanganlardan o‘chirildi"
                                                                else "Удалено из избранного",
                                                                onUndo = {
                                                                    scope.launch {
                                                                        settings.setFavorites(prevList)
                                                                        userStore?.addOrUpdatePlace(
                                                                            uz.radarmap.domain.SavedPlace(
                                                                                id = place.id,
                                                                                title = place.name,
                                                                                subtitle = place.subtitle,
                                                                                lat = place.lat,
                                                                                lon = place.lon,
                                                                                kind = UserPlacesAndCarStore.KIND_FAVORITE,
                                                                            ),
                                                                        )
                                                                    }
                                                                },
                                                            )
                                                        }
                                                    },
                                                )
                                            }
                                        }
                                    },
                                )
                            }

                            RowDivider(insetStart = RowMetrics.dividerLeading)
                            PlaceActionRow(
                                icon = "plus",
                                iconTone = IconTone.NEUTRAL,
                                title = if (isUz) "Joy qo‘shish" else "Добавить место",
                                onClick = { subScreen = MyPlacesSubScreen.PickFavoriteSearch },
                            )
                        }
                    }
                }
            }
        }

        val activeUndo = undoState
        if (activeUndo != null) {
            PlaceUndoToast(
                state = activeUndo,
                isUz = isUz,
                onDismiss = { undoState = null },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
            )
        }
    }

    // Диалог «Как назвать?» после выбора точки для Избранного (1:1 с MyPlacesSheet.swift)
    val pending = pendingFavorite
    if (pending != null) {
        val addressShown = PlaceNameHelper.shown(pending.title, isUz)
        AlertDialog(
            onDismissRequest = { pendingFavorite = null },
            containerColor = colors.surface,
            title = {
                Text(
                    text = if (isUz) "Qanday nomlaymiz?" else "Как назвать?",
                    style = RadarTypography.headline,
                    color = colors.textPrimary,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                    Text(
                        text = "$addressShown\n${if (isUz) "Bo‘sh qoldirsangiz — manzil saqlanadi" else "Пусто — сохраним адрес"}",
                        style = RadarTypography.body,
                        color = colors.textSecondary,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = RadarRadius.controlSize)
                            .clip(RoundedCornerShape(RadarRadius.cornerInner))
                            .background(colors.quietFill)
                            .padding(horizontal = RadarSpace.inset, vertical = RadarSpace.inset),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (favoriteNameInput.isEmpty()) {
                            Text(
                                text = addressShown,
                                style = RadarTypography.body,
                                color = colors.textTertiary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = favoriteNameInput,
                            onValueChange = { favoriteNameInput = it },
                            singleLine = true,
                            textStyle = RadarTypography.body.copy(color = colors.textPrimary),
                            cursorBrush = SolidColor(colors.accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val customName = favoriteNameInput.trim()
                        val finalTitle = customName.ifEmpty { addressShown }
                        val finalSub = if (customName.isNotEmpty() && !PlaceNameHelper.isPlaceholder(pending.title, isUz)) {
                            addressShown
                        } else {
                            pending.subtitle
                        }
                        val target = pending
                        val currentList = appState.favorites
                        pendingFavorite = null
                        scope.launch {
                            addFavoritePlace(
                                settings = settings,
                                userStore = userStore,
                                currentFavorites = currentList,
                                title = finalTitle,
                                subtitle = finalSub,
                                coordinate = target.coordinate,
                            )
                        }
                    },
                ) {
                    Text(
                        text = if (isUz) "Saqlash" else "Сохранить",
                        style = RadarTypography.bodyMedium,
                        color = colors.accent,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingFavorite = null }) {
                    Text(
                        text = if (isUz) "Bekor" else "Отмена",
                        style = RadarTypography.body,
                        color = colors.textSecondary,
                    )
                }
            },
        )
    }
}
