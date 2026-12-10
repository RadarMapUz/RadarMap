package uz.radarmap.feature.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import uz.radarmap.data.AppSettings
import uz.radarmap.data.PlaceSlot
import uz.radarmap.data.SavedPlace
import uz.radarmap.data.TripStore
import uz.radarmap.data.UserPlacesAndCarStore
import uz.radarmap.designsystem.EmptyState
import uz.radarmap.designsystem.FormHeader
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.InlineNavBar
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.TripRecord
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
 * Лист «Мои места» 1:1 с `MyPlacesSheet.swift` (кнопка звезды на `IdleDock`):
 * - `InlineNavBar`: «Мои места» / «Mening joylarim» + «Готово» / «Tayyor».
 * - 3 секции на `colors.background`:
 *   1) 2-колоночный ряд `PlaceSlotTile` (Дом / Работа) с меню `…` (Изменить / Удалить) и стрелкой маршрута;
 *   2) `FormHeader("Избранное")` + `EmptyState` или `RowGroup` с `IconBadge("star", colors.accent)`,
 *      удалением и строкой «Добавить место» (`plus`);
 *   3) `FormHeader("Недавние")` + `RowGroup` (если есть недавние места).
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
    val scope = rememberCoroutineScope()
    val appState by settings.state.collectAsStateWithLifecycle()
    val tripHistory by (tripStore?.history?.collectAsStateWithLifecycle() ?: remember { mutableStateOf<List<TripRecord>>(emptyList()) })

    val isUz = isUzbekLanguage(appState.language)
    val lang = if (isUz) "uz" else "ru"
    val effectiveRoute: (SearchSelection) -> Unit = onRouteTo ?: onSelect

    var subScreen by remember { mutableStateOf<MyPlacesSubScreen?>(null) }
    var pendingFavorite by remember { mutableStateOf<SearchSelection?>(null) }
    var favoriteNameInput by remember { mutableStateOf("") }
    var undoState by remember { mutableStateOf<PlaceUndoState?>(null) }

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
            InlineNavBar(
                title = if (isUz) "Mening joylarim" else "Мои места",
                trailingLabel = if (isUz) "Tayyor" else "Готово",
                onTrailing = onClose,
            )

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                // 1. Дом и Работа — 2-колоночный ряд плиток
                item("slots") {
                    PlaceSlotRow(
                        homePlace = appState.homePlace,
                        workPlace = appState.workPlace,
                        tripHistory = tripHistory,
                        isUz = isUz,
                        lang = lang,
                        onShow = onSelect,
                        onRoute = effectiveRoute,
                        onAssignSlot = { slot ->
                            val prev = if (slot == PlaceSlot.HOME) appState.homePlace else appState.workPlace
                            subScreen = MyPlacesSubScreen.AssignSlotSearch(slot, prev)
                        },
                        onDeleteSlot = { slot, prev ->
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

                // 2. Избранное
                item("favorites_header") {
                    Spacer(Modifier.height(10.dp))
                    FormHeader(text = if (isUz) "Tanlanganlar" else "Избранное")
                }

                if (appState.favorites.isEmpty()) {
                    item("favorites_empty") {
                        EmptyState(
                            icon = "star",
                            iconTone = IconTone.MONEY,
                            title = if (isUz) "Tanlanganlar hali yo‘q" else "Избранного пока нет",
                            message = if (isUz) "Dacha, sportzal, ota-ona — bir bosishda marshrut"
                            else "Дача, спортзал, родители — маршрут в одно касание",
                            actionTitle = if (isUz) "Joy qo‘shish" else "Добавить место",
                            onAction = { subScreen = MyPlacesSubScreen.PickFavoriteSearch },
                            inCard = false,
                        )
                    }
                } else {
                    val favoritesList = appState.favorites
                    itemsIndexed(
                        items = favoritesList,
                        key = { idx, place -> "fav_${place.id}_$idx" },
                    ) { idx, place ->
                        val shownTitle = PlaceNameHelper.shown(place.name, isUz)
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

                        GroupedCardRow(
                            isFirst = idx == 0,
                            isLast = false,
                        ) {
                            PlaceRow(
                                icon = "star",
                                iconTone = IconTone.MONEY,
                                title = shownTitle,
                                caption = caption,
                                onClick = { onSelect(sel) },
                                trailing = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box {
                                            Box(
                                                modifier = Modifier
                                                    .size(width = 40.dp, height = RadarRadius.controlSize)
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
                                        RouteActionControl(
                                            hasActiveRoute = hasActiveRoute,
                                            onRoute = { effectiveRoute(sel) },
                                            onAddStop = onAddStop?.let { add -> { add(sel) } },
                                            isUz = isUz,
                                        )
                                    }
                                },
                            )
                        }
                    }

                    item("favorites_add") {
                        GroupedCardRow(
                            isFirst = false,
                            isLast = true,
                        ) {
                            PlaceActionRow(
                                icon = "plus",
                                iconTone = IconTone.ROUTE,
                                title = if (isUz) "Joy qo‘shish" else "Добавить место",
                                onClick = { subScreen = MyPlacesSubScreen.PickFavoriteSearch },
                            )
                        }
                    }
                }

                // 3. Недавние
                if (appState.recents.isNotEmpty()) {
                    item("recents_header") {
                        Spacer(Modifier.height(10.dp))
                        FormHeader(text = if (isUz) "So‘nggi" else "Недавние")
                    }
                    val recentsList = appState.recents
                    itemsIndexed(
                        items = recentsList,
                        key = { idx, place -> "recent_${place.id}_$idx" },
                    ) { idx, place ->
                        val shownTitle = PlaceNameHelper.shown(place.name, isUz)
                        val distText = userPosition?.let {
                            RadarFormatting.distance(GeoMath.fastDistance(it, place.coordinate), lang)
                        }
                        val sel = SearchSelection(
                            title = shownTitle,
                            subtitle = place.subtitle,
                            coordinate = place.coordinate,
                        )
                        val look = RecentPlaceLook.classify(
                            title = place.name,
                            lat = place.lat,
                            lon = place.lon,
                            home = appState.homePlace?.coordinate,
                            work = appState.workPlace?.coordinate,
                            isUz = isUz,
                        )
                        GroupedCardRow(
                            isFirst = idx == 0,
                            isLast = idx == recentsList.lastIndex,
                        ) {
                            PlaceRow(
                                icon = look.icon,
                                iconTone = look.tone,
                                title = shownTitle,
                                caption = distText,
                                onClick = { onSelect(sel) },
                                trailing = {
                                    RouteActionControl(
                                        hasActiveRoute = hasActiveRoute,
                                        onRoute = { effectiveRoute(sel) },
                                        onAddStop = onAddStop?.let { add -> { add(sel) } },
                                        isUz = isUz,
                                    )
                                },
                            )
                        }
                    }
                }

                item("bottom_spacer") { Spacer(Modifier.height(16.dp)) }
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
                    .padding(horizontal = 16.dp, vertical = 12.dp),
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
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "$addressShown\n${if (isUz) "Bo‘sh qoldirsangiz — manzil saqlanadi" else "Пусто — сохраним адрес"}",
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 42.dp)
                            .clip(RoundedCornerShape(RadarRadius.small))
                            .background(colors.quietFill)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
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
