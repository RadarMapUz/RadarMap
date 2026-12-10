package uz.radarmap.feature.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uz.radarmap.data.AppSettings
import uz.radarmap.data.SavedPlace
import uz.radarmap.designsystem.EmptyState
import uz.radarmap.designsystem.FormHeader
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.RadarSpace
import uz.radarmap.designsystem.RowDivider
import uz.radarmap.designsystem.RowGroup
import uz.radarmap.designsystem.RowMetrics
import uz.radarmap.designsystem.SheetHeader
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.Venue
import uz.radarmap.network.CngService
import uz.radarmap.network.SearchIndexStore

private data class CategoryVenueRow(
    val id: String,
    val title: String,
    val subtitle: String,
    val coordinate: GeoPoint,
    val distanceMeters: Double,
)

private const val INITIAL_CATEGORY_LIMIT = 15
private const val EXPANDED_CATEGORY_LIMIT = 40

/**
 * Экран «{Категория} рядом» 1:1 с `s34-1210/SearchCategoryList.swift`:
 * - Шапка `SheetHeader` с кнопкой назад и заголовком «Метан рядом» / «АЗС рядом».
 * - Карточка `RowGroup` (`cornerPanel = 20dp`, `1dp edgePanel`):
 *   - Для метана: ранжирование «газ есть → неизвестно/неподтверждено → подтверждено газа нет»;
 *   - Касание строки сразу строит маршрут (или добавляет остановку при активном маршруте) — без синих стрелок;
 *   - Долгое нажатие — меню («Показать на карте» / «Новая цель вместо текущей»).
 * - В конце того же `RowGroup`: строка «Искать дальше» (`IconTone.NEUTRAL`).
 */
@Composable
fun SearchCategoryList(
    kind: Venue.Kind,
    settings: AppSettings,
    searchIndexStore: SearchIndexStore,
    cngService: CngService,
    userPosition: GeoPoint?,
    hasActiveRoute: Boolean = false,
    onShow: (SearchSelection) -> Unit,
    onRoute: (SearchSelection) -> Unit,
    onAddStop: ((SearchSelection) -> Unit)? = null,
    onBack: () -> Unit,
    onClose: () -> Unit = onBack,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val appState by settings.state.collectAsStateWithLifecycle()
    val searchIndex by searchIndexStore.searchIndex.collectAsStateWithLifecycle()
    val cngStations by cngService.stations.collectAsStateWithLifecycle()

    val isUz = isUzbekLanguage(appState.language)
    val lang = if (isUz) "uz" else "ru"
    val near = userPosition ?: appState.homePlace?.coordinate ?: AppConfig.MAP_FALLBACK_CENTER

    var limit by remember(kind) { mutableIntStateOf(INITIAL_CATEGORY_LIMIT) }
    var searchedFurther by remember(kind) { mutableStateOf(false) }
    var isLoading by remember(kind) { mutableStateOf(true) }
    var fromOfflineOnly by remember(kind) { mutableStateOf(true) }
    var rows by remember(kind) { mutableStateOf<List<CategoryVenueRow>>(emptyList()) }

    BackHandler(onBack = onBack)

    LaunchedEffect(kind, searchIndex, limit, searchedFurther, near.lat, near.lon) {
        isLoading = true
        val idx = searchIndex
        val queryWord = kind.searchWords.firstOrNull().orEmpty()

        val offlineVenues = if (idx != null && queryWord.isNotEmpty()) {
            withContext(Dispatchers.Default) {
                idx.search(queryWord, near = near, streetLimit = 0, venueLimit = limit).venues
            }
        } else {
            emptyList()
        }

        val combined = ArrayList<CategoryVenueRow>(offlineVenues.size + 15)
        for (v in offlineVenues) {
            val cleanTitle = PlaceNameHelper.usable(v.name) ?: VenueMeta.title(kind, isUz)
            combined.add(
                CategoryVenueRow(
                    id = v.id,
                    title = cleanTitle,
                    subtitle = "",
                    coordinate = v.point,
                    distanceMeters = GeoMath.fastDistance(near, v.point),
                ),
            )
        }

        val shouldFetchOnline = searchedFurther || combined.isEmpty()
        if (shouldFetchOnline && queryWord.isNotEmpty()) {
            val onlineHits = searchIndexStore.searchOnline(queryWord, near = near, limit = 15)
            for (hit in onlineHits) {
                val hitKind = Venue.Kind.fromCode(hit.kind)
                if (hitKind != null && hitKind != kind) continue
                val pt = GeoPoint(hit.lat, hit.lon)
                val cleanTitle = PlaceNameHelper.usable(hit.title) ?: continue
                if (combined.none { PlaceTitleResolver.isSamePlace(it.title, it.coordinate, cleanTitle, pt) }) {
                    combined.add(
                        CategoryVenueRow(
                            id = "vps_${hit.lat}_${hit.lon}_$cleanTitle",
                            title = cleanTitle,
                            subtitle = "",
                            coordinate = pt,
                            distanceMeters = GeoMath.fastDistance(near, pt),
                        ),
                    )
                }
            }
            if (searchedFurther && combined.size < limit) {
                val geoWord = VenueMeta.title(kind, isUz)
                val geoHits = PlaceTitleResolver.geocodeUzbekistan(context, geoWord, near, isUz)
                for (hit in geoHits) {
                    if (combined.none {
                            PlaceTitleResolver.isSamePlace(it.title, it.coordinate, hit.title, hit.coordinate)
                        }
                    ) {
                        combined.add(
                            CategoryVenueRow(
                                id = "geo_${hit.coordinate.lat}_${hit.coordinate.lon}_${hit.title}",
                                title = hit.title,
                                subtitle = hit.subtitle,
                                coordinate = hit.coordinate,
                                distanceMeters = GeoMath.fastDistance(near, hit.coordinate),
                            ),
                        )
                    }
                }
            }
            fromOfflineOnly = onlineHits.isEmpty() && !searchedFurther
        } else {
            fromOfflineOnly = true
        }

        rows = combined
            .sortedBy { it.distanceMeters }
            .take(EXPANDED_CATEGORY_LIMIT)
        isLoading = false
    }

    val rankedRows = remember(rows, kind, cngStations) {
        if (kind == Venue.Kind.CNG && cngStations.isNotEmpty()) {
            rows.withIndex()
                .sortedWith(
                    compareBy<IndexedValue<CategoryVenueRow>> {
                        CngRulesHelper.rank(it.value.coordinate, cngStations)
                    }.thenBy { it.index },
                )
                .map { it.value }
        } else {
            rows
        }
    }

    val kindTitle = VenueMeta.title(kind, isUz)
    val navTitle = if (isUz) "$kindTitle yaqin atrofda" else "$kindTitle рядом"
    val kindIcon = VenueMeta.icon(kind)
    val kindTone = remember(kind) { IconTone.ofVenueKind(kind) }

    fun expandSearch() {
        limit = EXPANDED_CATEGORY_LIMIT
        searchedFurther = true
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        SheetHeader(
            title = navTitle,
            onBack = onBack,
            onClose = onClose,
            contentPadding = PaddingValues(
                start = RadarSpace.gap,
                end = RadarSpace.gap,
                top = RadarSpace.edge,
                bottom = RadarSpace.gap,
            ),
        )

        when {
            isLoading && rankedRows.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.dp,
                        color = colors.accent,
                    )
                }
            }
            rankedRows.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = RadarSpace.edge),
                    contentAlignment = Alignment.Center,
                ) {
                    EmptyState(
                        icon = kindIcon,
                        iconTone = kindTone,
                        title = if (isUz) "Yaqin atrofda ${kindTitle.lowercase()} topilmadi"
                        else "$kindTitle рядом не нашлось",
                        message = if (searchedFurther) {
                            if (isUz) "Boshqa hududni sinab ko‘ring"
                            else "Попробуйте поискать в другом районе"
                        } else {
                            if (isUz) "Tarmoqsiz faqat o‘z xaritamizdan qidiramiz"
                            else "Без сети ищем только в своей карте"
                        },
                        actionTitle = if (!searchedFurther) {
                            if (isUz) "Uzoqroqdan qidirish" else "Искать дальше"
                        } else null,
                        onAction = if (!searchedFurther) ({ expandSearch() }) else null,
                        inCard = false,
                    )
                }
            }
            else -> {
                val showFurtherRow = !searchedFurther && rankedRows.size < EXPANDED_CATEGORY_LIMIT
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(
                        start = RadarSpace.edge,
                        end = RadarSpace.edge,
                        top = RadarSpace.inset,
                        bottom = RadarSpace.section,
                    ),
                ) {
                    if (fromOfflineOnly && searchIndex == null) {
                        item("offline_header") {
                            FormHeader(
                                text = if (isUz) "Tarmoqsiz — o‘z xaritamizdan"
                                else "Без сети — из своей карты",
                            )
                        }
                    }

                    item("category_group") {
                        RowGroup {
                            rankedRows.forEachIndexed { index, item ->
                                if (index > 0) RowDivider(insetStart = RowMetrics.dividerLeading)
                                val cngCaption = if (kind == Venue.Kind.CNG && cngStations.isNotEmpty()) {
                                    CngRulesHelper.stationFor(item.coordinate, cngStations)
                                        ?.let { CngRulesHelper.caption(it, isUz) }
                                } else null
                                val distForCaption = userPosition?.let {
                                    GeoMath.fastDistance(it, item.coordinate)
                                } ?: item.distanceMeters
                                val caption = SearchCaptionHelper.venueCaption(
                                    kind = kind,
                                    former = null,
                                    distanceMeters = distForCaption,
                                    cngCaption = cngCaption,
                                    subtitle = item.subtitle.takeIf { it.isNotBlank() },
                                    includeKind = false,
                                    isUz = isUz,
                                    lang = lang,
                                )
                                val selection = SearchSelection(
                                    title = item.title,
                                    subtitle = kindTitle,
                                    coordinate = item.coordinate,
                                )
                                PlaceRow(
                                    icon = kindIcon,
                                    iconTone = kindTone,
                                    title = item.title,
                                    caption = caption,
                                    onClick = {
                                        if (hasActiveRoute && onAddStop != null) {
                                            onAddStop(selection)
                                        } else {
                                            scope.launch {
                                                settings.addRecent(
                                                    SavedPlace(
                                                        id = item.id,
                                                        name = item.title,
                                                        subtitle = kindTitle,
                                                        lat = item.coordinate.lat,
                                                        lon = item.coordinate.lon,
                                                    ),
                                                )
                                            }
                                            onRoute(selection)
                                        }
                                    },
                                    contextMenu = { dismiss ->
                                        PlaceRouteContextMenuItems(
                                            hasActiveRoute = hasActiveRoute,
                                            isUz = isUz,
                                            onShowOnMap = { onShow(selection) },
                                            onReplaceDestination = {
                                                scope.launch {
                                                    settings.addRecent(
                                                        SavedPlace(
                                                            id = item.id,
                                                            name = item.title,
                                                            subtitle = kindTitle,
                                                            lat = item.coordinate.lat,
                                                            lon = item.coordinate.lon,
                                                        ),
                                                    )
                                                }
                                                onRoute(selection)
                                            },
                                            onDismiss = dismiss,
                                        )
                                    },
                                )
                            }

                            if (showFurtherRow) {
                                if (rankedRows.isNotEmpty()) {
                                    RowDivider(insetStart = RowMetrics.dividerLeading)
                                }
                                PlaceActionRow(
                                    icon = "search",
                                    iconTone = IconTone.NEUTRAL,
                                    title = if (isUz) "Uzoqroqdan qidirish" else "Искать дальше",
                                    onClick = { expandSearch() },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
