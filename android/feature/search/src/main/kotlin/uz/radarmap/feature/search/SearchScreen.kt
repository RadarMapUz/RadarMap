package uz.radarmap.feature.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import uz.radarmap.data.AppSettings
import uz.radarmap.data.PlaceSlot
import uz.radarmap.data.SavedPlace
import uz.radarmap.data.TripStore
import uz.radarmap.data.UserPlacesAndCarStore
import uz.radarmap.designsystem.ChoiceChip
import uz.radarmap.designsystem.EmptyState
import uz.radarmap.designsystem.FormHeader
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.InlineNavBar
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RowDivider
import uz.radarmap.designsystem.RowGroup
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.SearchIndex
import uz.radarmap.domain.SearchRank
import uz.radarmap.domain.TripRecord
import uz.radarmap.domain.Venue
import uz.radarmap.domain.VenueBook
import uz.radarmap.network.CngService
import uz.radarmap.network.SearchIndexStore
import uz.radarmap.network.TileReleaseStore

data class SearchSelection(
    val title: String,
    val subtitle: String,
    val coordinate: GeoPoint,
)

private data class OnlineSearchHit(
    val selection: SearchSelection,
    val kind: Venue.Kind? = null,
)

private sealed interface MergedSearchRow {
    val key: String
    val icon: String
    val iconTone: IconTone
    val title: String
    val subtitle: String
    val caption: String?
    val coordinate: GeoPoint
    val recentId: String

    data class Item(
        override val key: String,
        override val icon: String,
        override val iconTone: IconTone,
        override val title: String,
        override val subtitle: String,
        override val caption: String?,
        override val coordinate: GeoPoint,
        override val recentId: String,
    ) : MergedSearchRow
}

private sealed interface InlineMapPicker {
    data class ForSlot(val slot: PlaceSlot, val previous: SavedPlace?) : InlineMapPicker
    data object ForPoint : InlineMapPicker
}

/**
 * Экран поиска 1:1 с `SearchView.swift` и палитрой 31D «Строгий навигатор»:
 * - `InlineNavBar`: «Поиск» + «Готово» (в обычном режиме) или «Адрес дома» / «Адрес работы» + «Отмена» слева.
 * - Компактное поле поиска (`12.dp`, `colors.quietFill`, без тяжёлой рамки).
 * - При пустом запросе — строго 3 секции:
 *   1) 2-колоночный ряд плиток `PlaceSlotTile` (Дом / Работа) прямо на `colors.background`;
 *   2) `FormHeader("Рядом")` + горизонтальный ряд 10 капсульных `ChoiceChip` с иконками (топливо машины первым) -> пуш в `SearchCategoryList`;
 *   3) `FormHeader("Недавние")` + один `RowGroup` (без Избранного — оно живёт в `MyPlacesSheet`).
 * - При запросе ≥ 2 символов — опциональный ярлык «{Категория} рядом ›» + ОДИН объединённый `RowGroup`
 *   (оффлайн + VPS + Geocoder без отдельного заголовка), дистанция внутри middot-подписи, иконки `textSecondary`.
 */
@Composable
fun SearchScreen(
    settings: AppSettings,
    searchIndexStore: SearchIndexStore,
    cngService: CngService,
    userPosition: GeoPoint?,
    pickingSlot: PlaceSlot? = null,
    onSelect: (SearchSelection) -> Unit,
    onPickOnMap: () -> Unit,
    onClose: () -> Unit,
    onRouteTo: ((SearchSelection) -> Unit)? = null,
    onAddStop: ((SearchSelection) -> Unit)? = null,
    hasActiveRoute: Boolean = false,
    userStore: UserPlacesAndCarStore? = null,
    tileReleaseStore: TileReleaseStore? = null,
    tripStore: TripStore? = null,
    initialCategory: Venue.Kind? = null,
    favoritePick: Boolean = false,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()

    val appState by settings.state.collectAsStateWithLifecycle()
    val searchIndex by searchIndexStore.searchIndex.collectAsStateWithLifecycle()
    val cngStations by cngService.stations.collectAsStateWithLifecycle()
    val tripHistory by (tripStore?.history?.collectAsStateWithLifecycle() ?: remember { mutableStateOf<List<TripRecord>>(emptyList()) })

    val isUz = isUzbekLanguage(appState.language)
    val lang = if (isUz) "uz" else "ru"
    val near = userPosition ?: appState.homePlace?.coordinate ?: AppConfig.MAP_FALLBACK_CENTER

    var query by remember { mutableStateOf("") }
    var assigningSlot by remember(pickingSlot) { mutableStateOf(pickingSlot) }
    var activeCategory by remember(initialCategory) { mutableStateOf(initialCategory) }
    var inlineMapPicker by remember { mutableStateOf<InlineMapPicker?>(null) }
    var undoState by remember { mutableStateOf<PlaceUndoState?>(null) }

    var offlineAnswer by remember { mutableStateOf(SearchIndex.Answer.EMPTY) }
    var onlineHits by remember { mutableStateOf<List<OnlineSearchHit>>(emptyList()) }
    var isSearchingOnline by remember { mutableStateOf(false) }
    var hasAnswered by remember { mutableStateOf(false) }

    var hereTitle by remember { mutableStateOf<String?>(null) }
    var isSavingSlot by remember { mutableStateOf(false) }

    val activeSlot = assigningSlot
    val isPicking = activeSlot != null || favoritePick
    val effectiveRoute: (SearchSelection) -> Unit = onRouteTo ?: onSelect

    val personalPoints = remember(appState.homePlace, appState.workPlace, appState.favorites, appState.recents) {
        buildList {
            appState.homePlace?.let { add(SearchRank.Personal(it.coordinate, 1.0)) }
            appState.workPlace?.let { add(SearchRank.Personal(it.coordinate, 1.0)) }
            appState.favorites.forEach { add(SearchRank.Personal(it.coordinate, 0.9)) }
            appState.recents.forEach { add(SearchRank.Personal(it.coordinate, 0.6)) }
        }
    }

    // Прогреваем оффлайн-индекс для текущей клетки
    LaunchedEffect(near.lat, near.lon) {
        searchIndexStore.ensureIndexFor(near)
    }

    // Определяем адрес «Здесь, где я сейчас» в режиме выбора точки
    LaunchedEffect(isPicking, userPosition?.lat, userPosition?.lon, isUz) {
        if (!isPicking) return@LaunchedEffect
        val pos = userPosition ?: return@LaunchedEffect
        val res = PlaceTitleResolver.resolveAddress(
            context = context,
            searchIndexStore = searchIndexStore,
            point = pos,
            isUz = isUz,
        )
        hereTitle = res.title
    }

    // Мгновенный оффлайн-поиск + отложенный онлайн-допоиск (VPS api/search + Android Geocoder)
    LaunchedEffect(query, searchIndex, near.lat, near.lon, isUz) {
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            offlineAnswer = SearchIndex.Answer.EMPTY
            onlineHits = emptyList()
            isSearchingOnline = false
            hasAnswered = false
            return@LaunchedEffect
        }
        hasAnswered = false
        val idx = searchIndex
        val offline = if (idx != null) {
            withContext(Dispatchers.Default) {
                idx.search(
                    text = trimmed,
                    near = near,
                    personal = personalPoints,
                    streetLimit = 14,
                    venueLimit = 10,
                )
            }
        } else {
            SearchIndex.Answer.EMPTY
        }
        offlineAnswer = offline

        if (offline.rows.size >= 6) {
            onlineHits = emptyList()
            isSearchingOnline = false
            hasAnswered = true
            return@LaunchedEffect
        }

        delay(280L)
        isSearchingOnline = true
        val vpsHits = searchIndexStore.searchOnline(trimmed, near = near, limit = 8).mapNotNull { hit ->
            val cleanTitle = PlaceNameHelper.usable(hit.title) ?: return@mapNotNull null
            val kind = Venue.Kind.fromCode(hit.kind)
            OnlineSearchHit(
                selection = SearchSelection(
                    title = cleanTitle,
                    subtitle = kind?.let { VenueMeta.title(it, isUz) }.orEmpty(),
                    coordinate = GeoPoint(hit.lat, hit.lon),
                ),
                kind = kind,
            )
        }
        onlineHits = if (vpsHits.size >= 4) {
            vpsHits
        } else {
            val geoHits = PlaceTitleResolver.geocodeUzbekistan(context, trimmed, near, isUz)
            val combined = ArrayList<OnlineSearchHit>(vpsHits.size + geoHits.size)
            combined.addAll(vpsHits)
            for (g in geoHits) {
                if (combined.none {
                        PlaceTitleResolver.isSamePlace(it.selection.title, it.selection.coordinate, g.title, g.coordinate)
                    }
                ) {
                    combined.add(OnlineSearchHit(selection = g, kind = null))
                }
            }
            combined
        }
        isSearchingOnline = false
        hasAnswered = true
    }

    val quickCategories = remember(appState.vehicleEnergy) {
        VenueMeta.quickOrder(appState.vehicleEnergy)
    }

    val trimmedQuery = query.trim()
    val matchedCategory: Venue.Kind? = remember(trimmedQuery, offlineAnswer.category, isPicking) {
        if (isPicking || trimmedQuery.length < 2) null
        else offlineAnswer.category ?: VenueBook.kindMatch(trimmedQuery)?.first
    }

    // Единый объединённый список (оффлайн + VPS + Geocoder без дублей и без отдельного онлайн-заголовка)
    val mergedRows = remember(offlineAnswer, onlineHits, cngStations, userPosition, isUz, lang) {
        val out = ArrayList<MergedSearchRow>(offlineAnswer.rows.size + onlineHits.size)
        val missingHouse = offlineAnswer.missingHouse
        for (row in offlineAnswer.rows) {
            when (row) {
                is SearchIndex.Row.Addr -> {
                    val a = row.address
                    val former = offlineAnswer.formerNames[a.id] ?: offlineAnswer.formerNames[a.street]
                    val dist = userPosition?.let { GeoMath.fastDistance(it, a.point) }
                    val caption = SearchCaptionHelper.addressCaption(
                        address = a,
                        former = former,
                        missingHouse = missingHouse,
                        distanceMeters = dist,
                        isUz = isUz,
                        lang = lang,
                    )
                    out.add(
                        MergedSearchRow.Item(
                            key = "a_${a.id}",
                            icon = "pin",
                            iconTone = IconTone.ROUTE,
                            title = a.title,
                            subtitle = former?.let { if (isUz) "sobiq $it" else "бывш. $it" }.orEmpty(),
                            caption = caption,
                            coordinate = a.point,
                            recentId = a.id,
                        ),
                    )
                }
                is SearchIndex.Row.Place -> {
                    val v = row.venue
                    val former = offlineAnswer.formerNames[v.id]
                    val dist = userPosition?.let { GeoMath.fastDistance(it, v.point) }
                    val cngCaption = if (v.kind == Venue.Kind.CNG && cngStations.isNotEmpty()) {
                        CngRulesHelper.stationFor(v.point, cngStations)
                            ?.let { CngRulesHelper.caption(it, isUz) }
                    } else null
                    val caption = SearchCaptionHelper.venueCaption(
                        kind = v.kind,
                        former = former,
                        distanceMeters = dist,
                        cngCaption = cngCaption,
                        includeKind = true,
                        isUz = isUz,
                        lang = lang,
                    )
                    val kindLabel = VenueMeta.title(v.kind, isUz)
                    out.add(
                        MergedSearchRow.Item(
                            key = "v_${v.id}",
                            icon = VenueMeta.icon(v.kind),
                            iconTone = IconTone.ofVenueKind(v.kind),
                            title = v.name,
                            subtitle = kindLabel,
                            caption = caption,
                            coordinate = v.point,
                            recentId = v.id,
                        ),
                    )
                }
            }
        }
        for (online in onlineHits) {
            val hit = online.selection
            if (out.any { PlaceTitleResolver.isSamePlace(it.title, it.coordinate, hit.title, hit.coordinate) }) {
                continue
            }
            val dist = userPosition?.let { GeoMath.fastDistance(it, hit.coordinate) }
            val caption = listOfNotNull(
                hit.subtitle.takeIf { it.isNotBlank() },
                dist?.let { RadarFormatting.distance(it, lang) },
            ).joinToString(" · ").takeIf { it.isNotEmpty() }
            val hitKind = online.kind
            out.add(
                MergedSearchRow.Item(
                    key = "o_${hit.title}_${hit.coordinate.lat}_${hit.coordinate.lon}",
                    icon = hitKind?.let { VenueMeta.icon(it) } ?: "pin",
                    iconTone = hitKind?.let { IconTone.ofVenueKind(it) } ?: IconTone.ROUTE,
                    title = hit.title,
                    subtitle = hit.subtitle,
                    caption = caption,
                    coordinate = hit.coordinate,
                    recentId = "o_${hit.coordinate.lat}_${hit.coordinate.lon}",
                ),
            )
        }
        out
    }

    fun openMapPicker() {
        focusManager.clearFocus()
        if (tileReleaseStore != null) {
            val slot = activeSlot
            inlineMapPicker = if (slot != null) {
                val prev = if (slot == PlaceSlot.HOME) appState.homePlace else appState.workPlace
                InlineMapPicker.ForSlot(slot, prev)
            } else {
                InlineMapPicker.ForPoint
            }
        } else {
            onPickOnMap()
        }
    }

    fun assignSlotWithTitle(slot: PlaceSlot, point: GeoPoint, knownTitle: String?, subtitle: String = "") {
        if (isSavingSlot) return
        isSavingSlot = true
        val previous = if (slot == PlaceSlot.HOME) appState.homePlace else appState.workPlace
        scope.launch {
            val resolved = PlaceNameHelper.usable(knownTitle)?.takeIf { !PlaceNameHelper.isPlaceholder(it, isUz) }
                ?: withTimeoutOrNull(1_000L) {
                    PlaceTitleResolver.resolveAddress(
                        context = context,
                        searchIndexStore = searchIndexStore,
                        point = point,
                        isUz = isUz,
                    ).title
                }
            val finalTitle = PlaceNameHelper.shown(resolved, isUz)
            saveSlotPlace(
                settings = settings,
                userStore = userStore,
                slot = slot,
                title = finalTitle,
                subtitle = subtitle,
                coordinate = point,
            )
            isSavingSlot = false
            query = ""
            if (pickingSlot != null) {
                onSelect(SearchSelection(finalTitle, subtitle, point))
            } else {
                assigningSlot = null
                undoState = PlaceUndoState(
                    text = "${slotName(slot, isUz)}: $finalTitle",
                    onUndo = {
                        scope.launch { restoreSlotPlace(settings, userStore, slot, previous) }
                    },
                )
            }
        }
    }

    fun handlePickHere() {
        val pos = userPosition ?: return
        val slot = activeSlot
        if (slot != null) {
            assignSlotWithTitle(slot, pos, hereTitle)
        } else {
            if (isSavingSlot) return
            isSavingSlot = true
            scope.launch {
                val resolved = hereTitle ?: withTimeoutOrNull(1_000L) {
                    PlaceTitleResolver.resolveAddress(
                        context = context,
                        searchIndexStore = searchIndexStore,
                        point = pos,
                        isUz = isUz,
                    ).title
                }
                val finalTitle = PlaceNameHelper.shown(resolved, isUz)
                isSavingSlot = false
                onSelect(SearchSelection(finalTitle, "", pos))
            }
        }
    }

    // Полноэкранный выбор на карте поверх поиска
    val activePicker = inlineMapPicker
    if (activePicker != null) {
        val pickerSlot = (activePicker as? InlineMapPicker.ForSlot)?.slot
        PlacePickerMap(
            settings = settings,
            searchIndexStore = searchIndexStore,
            userPosition = userPosition,
            tileReleaseStore = tileReleaseStore,
            slot = pickerSlot,
            userStore = userStore,
            onConfirm = { sel ->
                inlineMapPicker = null
                when (activePicker) {
                    is InlineMapPicker.ForSlot -> {
                        query = ""
                        if (pickingSlot != null) {
                            onSelect(sel)
                        } else {
                            assigningSlot = null
                            undoState = PlaceUndoState(
                                text = "${slotName(activePicker.slot, isUz)}: ${sel.title}",
                                onUndo = {
                                    scope.launch {
                                        restoreSlotPlace(settings, userStore, activePicker.slot, activePicker.previous)
                                    }
                                },
                            )
                        }
                    }
                    InlineMapPicker.ForPoint -> {
                        if (!favoritePick) {
                            scope.launch {
                                settings.addRecent(
                                    SavedPlace(
                                        id = "map_${sel.coordinate.lat}_${sel.coordinate.lon}",
                                        name = sel.title,
                                        subtitle = sel.subtitle,
                                        lat = sel.coordinate.lat,
                                        lon = sel.coordinate.lon,
                                    ),
                                )
                            }
                        }
                        onSelect(sel)
                    }
                }
            },
            onCancel = { inlineMapPicker = null },
        )
        return
    }

    // Экран категории «{Категория} рядом» поверх поиска
    val categoryToShow = activeCategory
    if (categoryToShow != null) {
        SearchCategoryList(
            kind = categoryToShow,
            settings = settings,
            searchIndexStore = searchIndexStore,
            cngService = cngService,
            userPosition = userPosition,
            hasActiveRoute = hasActiveRoute,
            onShow = { sel -> onSelect(sel) },
            onRoute = { sel -> effectiveRoute(sel) },
            onAddStop = onAddStop,
            onBack = {
                if (initialCategory != null) onClose() else activeCategory = null
            },
        )
        return
    }

    // Системная кнопка «Назад» внутри встроенного режима назначения Дом/Работа
    BackHandler(enabled = activeSlot != null && pickingSlot == null) {
        assigningSlot = null
        query = ""
    }

    val navTitle = when {
        activeSlot != null -> slotAssignTitle(activeSlot, isUz)
        favoritePick -> if (isUz) "Yangi joy" else "Новое место"
        else -> if (isUz) "Qidiruv" else "Поиск"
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
            if (isPicking) {
                InlineNavBar(
                    title = navTitle,
                    leadingLabel = if (isUz) "Bekor" else "Отмена",
                    onLeading = {
                        if (!isSavingSlot) {
                            if (pickingSlot != null || favoritePick) onClose()
                            else {
                                assigningSlot = null
                                query = ""
                            }
                        }
                    },
                )
            } else {
                InlineNavBar(
                    title = navTitle,
                    trailingLabel = if (isUz) "Tayyor" else "Готово",
                    onTrailing = onClose,
                )
            }

            CompactSearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = if (isPicking) {
                    if (isUz) "Manzil, ko‘cha" else "Адрес, улица"
                } else {
                    if (isUz) "Manzil, joy, ko‘cha" else "Адрес, место, улица"
                },
                onSearchAction = { focusManager.clearFocus() },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
            ) {
                if (isPicking) {
                    item("pick_section") {
                        val pos = userPosition
                        RowGroup(modifier = Modifier.padding(horizontal = 16.dp)) {
                            if (pos != null) {
                                PlaceActionRow(
                                    icon = "locationFill",
                                    iconTone = IconTone.ROUTE,
                                    title = if (isUz) "Hozir turgan joyim" else "Здесь, где я сейчас",
                                    caption = hereTitle,
                                    onClick = { handlePickHere() },
                                )
                                RowDivider(insetStart = 58.dp)
                            }
                            PlaceActionRow(
                                icon = "map",
                                iconTone = IconTone.MAP,
                                title = if (isUz) "Xaritadan tanlash" else "Выбрать на карте",
                                showChevron = true,
                                onClick = { openMapPicker() },
                            )
                        }
                    }
                    if (trimmedQuery.length >= 2) {
                        item("pick_spacer") { Spacer(Modifier.height(14.dp)) }
                    }
                } else if (query.isEmpty()) {
                    // 1. Дом и Работа — 2-колоночный ряд плиток прямо на colors.background
                    item("home_work_slots") {
                        PlaceSlotRow(
                            homePlace = appState.homePlace,
                            workPlace = appState.workPlace,
                            tripHistory = tripHistory,
                            isUz = isUz,
                            lang = lang,
                            onShow = onSelect,
                            onRoute = effectiveRoute,
                            onAssignSlot = { slot ->
                                focusManager.clearFocus()
                                assigningSlot = slot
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
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }

                    // 2. «Рядом» — 10 капсульных ChoiceChip с иконками (топливо машины первым)
                    item("nearby_header") {
                        Spacer(Modifier.height(10.dp))
                        FormHeader(
                            text = if (isUz) "Yaqin atrofda" else "Рядом",
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                    item("nearby_chips") {
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(quickCategories, key = { it.code }) { kind ->
                                ChoiceChip(
                                    label = VenueMeta.title(kind, isUz),
                                    icon = VenueMeta.icon(kind),
                                    tone = IconTone.ofVenueKind(kind),
                                    selected = false,
                                    onClick = {
                                        focusManager.clearFocus()
                                        query = ""
                                        activeCategory = kind
                                    },
                                )
                            }
                        }
                    }

                    // 3. «Недавние» — виртуализированная сгруппированная карточка (без Избранного!)
                    if (appState.recents.isNotEmpty()) {
                        item("recents_header") {
                            Spacer(Modifier.height(10.dp))
                            FormHeader(
                                text = if (isUz) "So‘nggi" else "Недавние",
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        }
                        val recentsList = appState.recents
                        itemsIndexed(
                            items = recentsList,
                            key = { idx, place -> "recent_${place.id}_$idx" },
                        ) { idx, place ->
                            val title = PlaceNameHelper.shown(place.name, isUz)
                            val dist = userPosition?.let {
                                RadarFormatting.distance(GeoMath.fastDistance(it, place.coordinate), lang)
                            }
                            val sel = SearchSelection(
                                title = title,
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
                                modifier = Modifier.padding(horizontal = 16.dp),
                            ) {
                                PlaceRow(
                                    icon = look.icon,
                                    iconTone = look.tone,
                                    title = title,
                                    caption = dist,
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
                }

                // Результаты поиска (при вводе ≥ 2 символов)
                if (trimmedQuery.length >= 2) {
                    val catShortcut = matchedCategory
                    if (catShortcut != null && !isPicking) {
                        item("category_shortcut") {
                            val catTitle = VenueMeta.title(catShortcut, isUz)
                            RowGroup(modifier = Modifier.padding(horizontal = 16.dp)) {
                                PlaceActionRow(
                                    icon = VenueMeta.icon(catShortcut),
                                    iconTint = colors.textSecondary,
                                    iconTone = IconTone.ofVenueKind(catShortcut),
                                    title = if (isUz) "$catTitle yaqin atrofda" else "$catTitle рядом",
                                    showChevron = true,
                                    onClick = {
                                        focusManager.clearFocus()
                                        query = ""
                                        activeCategory = catShortcut
                                    },
                                )
                            }
                            Spacer(Modifier.height(12.dp))
                        }
                    }

                    val swapped = offlineAnswer.layoutQuery
                    if (swapped != null && mergedRows.isNotEmpty()) {
                        item("layout_swap_header") {
                            FormHeader(
                                text = if (isUz) "«$swapped» bo‘yicha natijalar"
                                else "Показаны результаты для «$swapped»",
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        }
                    }

                    if (mergedRows.isNotEmpty()) {
                        itemsIndexed(
                            items = mergedRows,
                            key = { idx, row -> "${row.key}_$idx" },
                        ) { idx, row ->
                            val sel = SearchSelection(
                                title = row.title,
                                subtitle = row.subtitle,
                                coordinate = row.coordinate,
                            )
                            GroupedCardRow(
                                isFirst = idx == 0,
                                isLast = idx == mergedRows.lastIndex,
                                modifier = Modifier.padding(horizontal = 16.dp),
                            ) {
                                PlaceRow(
                                    icon = row.icon,
                                    iconTint = colors.textSecondary,
                                    iconTone = row.iconTone,
                                    title = row.title,
                                    caption = row.caption,
                                    onClick = {
                                        focusManager.clearFocus()
                                        val slot = activeSlot
                                        when {
                                            slot != null -> assignSlotWithTitle(slot, row.coordinate, row.title, row.subtitle)
                                            favoritePick -> onSelect(sel)
                                            else -> {
                                                scope.launch {
                                                    settings.addRecent(
                                                        SavedPlace(
                                                            id = row.recentId,
                                                            name = row.title,
                                                            subtitle = row.subtitle,
                                                            lat = row.coordinate.lat,
                                                            lon = row.coordinate.lon,
                                                        ),
                                                    )
                                                }
                                                onSelect(sel)
                                            }
                                        }
                                    },
                                    trailing = if (!isPicking) {
                                        {
                                            RouteActionControl(
                                                hasActiveRoute = hasActiveRoute,
                                                onRoute = {
                                                    focusManager.clearFocus()
                                                    scope.launch {
                                                        settings.addRecent(
                                                            SavedPlace(
                                                                id = row.recentId,
                                                                name = row.title,
                                                                subtitle = row.subtitle,
                                                                lat = row.coordinate.lat,
                                                                lon = row.coordinate.lon,
                                                            ),
                                                        )
                                                    }
                                                    effectiveRoute(sel)
                                                },
                                                onAddStop = onAddStop?.let { add -> { add(sel) } },
                                                isUz = isUz,
                                            )
                                        }
                                    } else null,
                                )
                            }
                        }
                    } else if (isSearchingOnline) {
                        item("searching_spinner") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 32.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(24.dp),
                                    strokeWidth = 2.dp,
                                    color = colors.accent,
                                )
                            }
                        }
                    } else if (hasAnswered && catShortcut == null) {
                        item("empty_search") {
                            EmptyState(
                                icon = "search",
                                title = if (isUz) "Hech narsa topilmadi" else "Ничего не найдено",
                                message = if (isUz) "Uy raqamini tekshiring yoki xaritadan nuqta tanlang"
                                else "Проверьте номер дома или выберите точку на карте",
                                actionTitle = if (isUz) "Xaritadan tanlash" else "Выбрать на карте",
                                onAction = { openMapPicker() },
                                inCard = false,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    }
                }
            }
        }

        if (isSavingSlot) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.background.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(28.dp),
                    strokeWidth = 2.5.dp,
                    color = colors.accent,
                )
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
}
