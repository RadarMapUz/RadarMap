package uz.radarmap.auto

import android.text.SpannableString
import android.text.Spanned
import androidx.annotation.StringRes
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarLocation
import androidx.car.app.model.DistanceSpan
import androidx.car.app.model.DurationSpan
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Metadata
import androidx.car.app.model.Place
import androidx.car.app.model.PlaceMarker
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.PlaceListNavigationTemplate
import androidx.car.app.navigation.model.RoutePreviewNavigationTemplate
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
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CameraType
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.SearchIndex
import uz.radarmap.domain.Venue
import uz.radarmap.location.LiveRouteState
import uz.radarmap.network.RouteOption
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToLong

private const val MAX_CAR_LIST_ITEMS = 6
private const val MAX_ROUTE_ALTERNATIVES = 3

// ==================== 1. CarDestinationsScreen ====================

/**
 * Экран выбора назначения («Куда»): строго до 6 пунктов по UX-ограничениям Android Auto
 * (Дом, Работа, Поиск, Камеры рядом, Избранные, Недавние).
 */
class CarDestinationsScreen(
    carContext: CarContext,
    private val surfaceRenderer: CarSurfaceRenderer,
    private val env: CarEnvironmentAccess?,
) : Screen(carContext), DefaultLifecycleObserver {

    private var settings: AppSettingsState = env?.settings?.state?.value ?: AppSettingsState()
    private var routeState: LiveRouteState = env?.locationEngine?.routeState?.value ?: LiveRouteState()
    private val jobs = ArrayList<Job>()

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        val e = env ?: return
        val scope = lifecycle.coroutineScope
        jobs += scope.launch(Dispatchers.Main) {
            e.settings.state.collect { next ->
                settings = next
                invalidate()
            }
        }
        jobs += scope.launch(Dispatchers.Main) {
            e.locationEngine.routeState.collect { next ->
                if ((next.activeRoute != null) != (routeState.activeRoute != null)) {
                    routeState = next
                    invalidate()
                } else {
                    routeState = next
                }
            }
        }
        jobs += scope.launch(Dispatchers.Main) {
            CarThemeSource.revision.collect {
                invalidate()
            }
        }
    }

    override fun onDestroy(owner: LifecycleOwner) {
        for (j in jobs) j.cancel()
        jobs.clear()
    }

    override fun onGetTemplate(): Template {
        val lang = CarUiSupport.languageCode(settings)
        val here = currentPosition(env)
        val isDark = CarThemeSource.isDark(carContext, settings, here)
        val listBuilder = ItemList.Builder()

        // 1. Дом
        val home = settings.homePlace
        listBuilder.addItem(
            Row.Builder()
                .setTitle(CarUiSupport.string(carContext, settings, R.string.car_dest_home))
                .addText(placeSubtitle(home, here, lang))
                .setImage(CarIconFactory.homeIcon(carContext, isDark), Row.IMAGE_TYPE_SMALL)
                .setOnClickListener {
                    if (home != null) {
                        startRouteToPlace(home)
                    } else {
                        screenManager.push(CarSearchScreen(carContext, surfaceRenderer, env))
                    }
                }
                .build(),
        )

        // 2. Работа
        val work = settings.workPlace
        listBuilder.addItem(
            Row.Builder()
                .setTitle(CarUiSupport.string(carContext, settings, R.string.car_dest_work))
                .addText(placeSubtitle(work, here, lang))
                .setImage(CarIconFactory.workIcon(carContext, isDark), Row.IMAGE_TYPE_SMALL)
                .setOnClickListener {
                    if (work != null) {
                        startRouteToPlace(work)
                    } else {
                        screenManager.push(CarSearchScreen(carContext, surfaceRenderer, env))
                    }
                }
                .build(),
        )

        // 3. Поиск
        listBuilder.addItem(
            Row.Builder()
                .setTitle(CarUiSupport.string(carContext, settings, R.string.car_dest_search))
                .addText(CarUiSupport.string(carContext, settings, R.string.car_dest_search_sub))
                .setImage(
                    CarIconFactory.movingTileIcon(carContext, "search", IconTone.ROUTE, isDark),
                    Row.IMAGE_TYPE_SMALL,
                )
                .setBrowsable(true)
                .setOnClickListener {
                    screenManager.push(CarSearchScreen(carContext, surfaceRenderer, env))
                }
                .build(),
        )

        // 4. Камеры рядом
        val nearbyCount = here?.let { env?.cameraStore?.nearestCameras(it, MAX_CAR_LIST_ITEMS)?.size } ?: 0
        listBuilder.addItem(
            Row.Builder()
                .setTitle(CarUiSupport.string(carContext, settings, R.string.car_dest_cameras_nearby))
                .addText(CarUiSupport.string(carContext, settings, R.string.car_dest_cameras_count, nearbyCount))
                .setImage(
                    CarIconFactory.movingTileIcon(carContext, "camera", IconTone.CAMERA, isDark),
                    Row.IMAGE_TYPE_SMALL,
                )
                .setBrowsable(true)
                .setOnClickListener {
                    screenManager.push(CarNearbyCamerasScreen(carContext, env))
                }
                .build(),
        )

        // 5. Избранные
        val favs = settings.favorites
        listBuilder.addItem(
            Row.Builder()
                .setTitle(CarUiSupport.string(carContext, settings, R.string.car_dest_favorites))
                .addText(
                    if (favs.isEmpty()) {
                        CarUiSupport.string(carContext, settings, R.string.car_dest_empty)
                    } else {
                        CarUiSupport.string(carContext, settings, R.string.car_dest_count, favs.size)
                    },
                )
                .setImage(
                    CarIconFactory.movingTileIcon(carContext, "star", IconTone.MONEY, isDark),
                    Row.IMAGE_TYPE_SMALL,
                )
                .setBrowsable(favs.isNotEmpty())
                .setOnClickListener {
                    if (favs.isEmpty()) {
                        CarToast.makeText(
                            carContext,
                            CarUiSupport.string(carContext, settings, R.string.car_dest_empty),
                            CarToast.LENGTH_SHORT,
                        ).show()
                    } else {
                        screenManager.push(
                            CarSavedPlacesScreen(
                                carContext = carContext,
                                env = env,
                                titleResId = R.string.car_dest_favorites,
                                placesProvider = { it.favorites },
                            ),
                        )
                    }
                }
                .build(),
        )

        // 6. Недавние
        val recents = settings.recents
        listBuilder.addItem(
            Row.Builder()
                .setTitle(CarUiSupport.string(carContext, settings, R.string.car_dest_recents))
                .addText(
                    if (recents.isEmpty()) {
                        CarUiSupport.string(carContext, settings, R.string.car_dest_empty)
                    } else {
                        CarUiSupport.string(carContext, settings, R.string.car_dest_count, recents.size)
                    },
                )
                .setImage(CarIconFactory.recentIcon(carContext, isDark), Row.IMAGE_TYPE_SMALL)
                .setBrowsable(recents.isNotEmpty())
                .setOnClickListener {
                    if (recents.isEmpty()) {
                        CarToast.makeText(
                            carContext,
                            CarUiSupport.string(carContext, settings, R.string.car_dest_empty),
                            CarToast.LENGTH_SHORT,
                        ).show()
                    } else {
                        screenManager.push(
                            CarSavedPlacesScreen(
                                carContext = carContext,
                                env = env,
                                titleResId = R.string.car_dest_recents,
                                placesProvider = { it.recents },
                            ),
                        )
                    }
                }
                .build(),
        )

        val builder = ListTemplate.Builder()
            .setTitle(CarUiSupport.string(carContext, settings, R.string.car_dest_title))
            .setHeaderAction(Action.BACK)
            .setSingleList(listBuilder.build())

        if (routeState.activeRoute != null) {
            builder.setActionStrip(
                ActionStrip.Builder()
                    .addAction(
                        Action.Builder()
                            .setTitle(CarUiSupport.string(carContext, settings, R.string.car_action_cancel_route))
                            .setOnClickListener {
                                env?.locationEngine?.clearRoute()
                                screenManager.popToRoot()
                            }
                            .build(),
                    )
                    .build(),
            )
        }

        return builder.build()
    }

    private fun placeSubtitle(place: SavedPlace?, here: GeoPoint?, lang: String): String {
        if (place == null) return CarUiSupport.string(carContext, settings, R.string.car_dest_not_set)
        val dist = here?.let { RadarFormatting.distance(GeoMath.fastDistance(it, place.coordinate), lang) }
        val base = place.name.ifBlank { place.subtitle }
        return listOfNotNull(base.takeIf { it.isNotBlank() }, dist).joinToString(" · ")
            .ifEmpty { place.name }
    }

    private fun startRouteToPlace(place: SavedPlace) {
        env?.locationEngine?.buildRoute(place.coordinate, label = place.name)
        surfaceRenderer.recenter()
        screenManager.popToRoot()
    }
}

// ==================== 2. CarSearchScreen ====================

/**
 * Экран мгновенного оффлайн-поиска (RU/UZ) через `SearchTemplate` и `SearchIndexStore.searchIndex`.
 */
class CarSearchScreen(
    carContext: CarContext,
    private val surfaceRenderer: CarSurfaceRenderer,
    private val env: CarEnvironmentAccess?,
) : Screen(carContext), DefaultLifecycleObserver {

    private data class SearchResultRow(
        val id: String,
        val title: String,
        val subtitle: String,
        val point: GeoPoint,
        val glyphKey: String?,
        val tone: IconTone,
    )

    private var settings: AppSettingsState = env?.settings?.state?.value ?: AppSettingsState()
    private var searchIndex: SearchIndex? = env?.searchIndexStore?.searchIndex?.value
    private var queryText: String = ""
    private var results: List<SearchResultRow> = emptyList()
    private var isLoadingIndex: Boolean = searchIndex == null
    private var searchJob: Job? = null
    private val jobs = ArrayList<Job>()

    private val searchCallback = object : SearchTemplate.SearchCallback {
        override fun onSearchTextChanged(searchText: String) {
            queryText = searchText
            scheduleSearch(searchText, immediate = false)
        }

        override fun onSearchSubmitted(searchText: String) {
            queryText = searchText
            scheduleSearch(searchText, immediate = true)
        }
    }

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        val e = env ?: return
        val scope = lifecycle.coroutineScope

        // Подгружаем локальный индекс поиска вокруг текущей координаты
        scope.launch(Dispatchers.IO) {
            val anchor = currentPosition(e) ?: AppConfig.MAP_FALLBACK_CENTER
            e.searchIndexStore.ensureIndexFor(anchor)
        }

        jobs += scope.launch(Dispatchers.Main) {
            e.searchIndexStore.searchIndex.collect { idx ->
                searchIndex = idx
                isLoadingIndex = idx == null
                if (queryText.isNotBlank()) {
                    scheduleSearch(queryText, immediate = true)
                } else {
                    invalidate()
                }
            }
        }
        jobs += scope.launch(Dispatchers.Main) {
            e.settings.state.collect { next ->
                settings = next
                invalidate()
            }
        }
        jobs += scope.launch(Dispatchers.Main) {
            CarThemeSource.revision.collect {
                invalidate()
            }
        }
    }

    override fun onDestroy(owner: LifecycleOwner) {
        searchJob?.cancel()
        for (j in jobs) j.cancel()
        jobs.clear()
    }

    override fun onGetTemplate(): Template {
        val isDark = CarThemeSource.isDark(carContext, settings, currentPosition(env))
        val builder = SearchTemplate.Builder(searchCallback)
            .setHeaderAction(Action.BACK)
            .setSearchHint(CarUiSupport.string(carContext, settings, R.string.car_search_hint))
            .setShowKeyboardByDefault(true)

        if (queryText.isNotBlank() && isLoadingIndex && results.isEmpty()) {
            builder.setLoading(true)
            return builder.build()
        }

        val itemListBuilder = ItemList.Builder()
        if (queryText.isBlank()) {
            // Быстрые категории + недавние места до ввода текста (до 6 пунктов)
            val quickRows = buildQuickPromptRows(isDark)
            for (row in quickRows.take(MAX_CAR_LIST_ITEMS)) {
                itemListBuilder.addItem(row)
            }
        } else if (results.isEmpty()) {
            val emptyMsg = if (isLoadingIndex) {
                CarUiSupport.string(carContext, settings, R.string.car_search_loading_index)
            } else {
                CarUiSupport.string(carContext, settings, R.string.car_search_no_results)
            }
            itemListBuilder.setNoItemsMessage(emptyMsg)
        } else {
            for (hit in results.take(MAX_CAR_LIST_ITEMS)) {
                val rowBuilder = Row.Builder()
                    .setTitle(hit.title)
                    .setOnClickListener { selectDestination(hit) }
                if (hit.subtitle.isNotBlank()) rowBuilder.addText(hit.subtitle)
                hit.glyphKey?.let { key ->
                    rowBuilder.setImage(
                        CarIconFactory.movingTileIcon(carContext, key, hit.tone, isDark),
                        Row.IMAGE_TYPE_SMALL,
                    )
                }
                itemListBuilder.addItem(rowBuilder.build())
            }
        }

        builder.setItemList(itemListBuilder.build())
        return builder.build()
    }

    private data class QuickCategory(
        val titleRes: Int,
        val query: String,
        val glyph: String,
        val tone: IconTone,
    )

    private fun buildQuickPromptRows(isDark: Boolean): List<Row> {
        val out = ArrayList<Row>(MAX_CAR_LIST_ITEMS)
        val categories = listOf(
            QuickCategory(R.string.car_quick_fuel, "азс", "fuel", IconTone.ofVenueKind(Venue.Kind.FUEL)),
            QuickCategory(R.string.car_quick_cng, "метан", "cng", IconTone.ofVenueKind(Venue.Kind.CNG)),
            QuickCategory(R.string.car_quick_parking, "парковка", "parking", IconTone.ofVenueKind(Venue.Kind.PARKING)),
            QuickCategory(R.string.car_quick_pharmacy, "аптека", "pharmacy", IconTone.ofVenueKind(Venue.Kind.PHARMACY)),
        )
        for (cat in categories) {
            val label = CarUiSupport.string(carContext, settings, cat.titleRes)
            out.add(
                Row.Builder()
                    .setTitle(label)
                    .setImage(
                        CarIconFactory.movingTileIcon(carContext, cat.glyph, cat.tone, isDark),
                        Row.IMAGE_TYPE_SMALL,
                    )
                    .setOnClickListener {
                        queryText = cat.query
                        scheduleSearch(cat.query, immediate = true)
                    }
                    .build(),
            )
        }

        val lang = CarUiSupport.languageCode(settings)
        val here = currentPosition(env)
        for (recent in settings.recents) {
            if (out.size >= MAX_CAR_LIST_ITEMS) break
            val dist = here?.let { RadarFormatting.distance(GeoMath.fastDistance(it, recent.coordinate), lang) }
            val rowBuilder = Row.Builder()
                .setTitle(recent.name)
                .setImage(CarIconFactory.recentIcon(carContext, isDark), Row.IMAGE_TYPE_SMALL)
                .setOnClickListener {
                    env?.locationEngine?.buildRoute(recent.coordinate, label = recent.name)
                    surfaceRenderer.recenter()
                    screenManager.popToRoot()
                }
            if (!dist.isNullOrBlank()) rowBuilder.addText(dist)
            out.add(rowBuilder.build())
        }
        return out
    }

    private fun scheduleSearch(rawQuery: String, immediate: Boolean) {
        searchJob?.cancel()
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) {
            results = emptyList()
            invalidate()
            return
        }
        val idx = searchIndex ?: run {
            invalidate()
            return
        }
        val near = currentPosition(env) ?: AppConfig.MAP_FALLBACK_CENTER
        val lang = CarUiSupport.languageCode(settings)

        searchJob = lifecycle.coroutineScope.launch(Dispatchers.Main) {
            if (!immediate) delay(SEARCH_DEBOUNCE_MS)
            val found = withContext(Dispatchers.Default) {
                val answer = idx.search(
                    text = trimmed,
                    near = near,
                    streetLimit = MAX_CAR_LIST_ITEMS,
                    venueLimit = MAX_CAR_LIST_ITEMS,
                )
                answer.rows.take(MAX_CAR_LIST_ITEMS).map { row ->
                    when (row) {
                        is SearchIndex.Row.Addr -> {
                            val addr = row.address
                            val distStr = RadarFormatting.distance(GeoMath.fastDistance(near, addr.point), lang)
                            val former = answer.formerNames[addr.id]?.let {
                                CarUiSupport.string(carContext, settings, R.string.car_search_former, it)
                            }
                            SearchResultRow(
                                id = addr.id,
                                title = addr.title,
                                subtitle = listOfNotNull(distStr, former).joinToString(" · "),
                                point = addr.point,
                                glyphKey = "pin",
                                tone = IconTone.ROUTE,
                            )
                        }
                        is SearchIndex.Row.Place -> {
                            val v = row.venue
                            val distStr = RadarFormatting.distance(GeoMath.fastDistance(near, v.point), lang)
                            val former = answer.formerNames[v.id]?.let {
                                CarUiSupport.string(carContext, settings, R.string.car_search_former, it)
                            }
                            SearchResultRow(
                                id = v.id,
                                title = v.name,
                                subtitle = listOfNotNull(distStr, former).joinToString(" · "),
                                point = v.point,
                                glyphKey = venueGlyphKey(v.kind),
                                tone = IconTone.ofVenueKind(v.kind),
                            )
                        }
                    }
                }
            }
            results = found
            invalidate()
        }
    }

    private fun selectDestination(hit: SearchResultRow) {
        val e = env ?: return
        lifecycle.coroutineScope.launch(Dispatchers.IO) {
            e.settings.addRecent(
                SavedPlace(
                    id = hit.id,
                    name = hit.title,
                    subtitle = hit.subtitle,
                    lat = hit.point.lat,
                    lon = hit.point.lon,
                    visitedAtEpochSec = System.currentTimeMillis() / 1000L,
                ),
            )
        }
        e.locationEngine.buildRoute(hit.point, label = hit.title)
        surfaceRenderer.recenter()
        screenManager.popToRoot()
    }

    companion object {
        private const val SEARCH_DEBOUNCE_MS = 120L

        private fun venueGlyphKey(kind: Venue.Kind): String = when (kind) {
            Venue.Kind.FUEL -> "fuel"
            Venue.Kind.CNG -> "cng"
            Venue.Kind.LPG -> "lpg"
            Venue.Kind.PARKING -> "parking"
            Venue.Kind.CAR_WASH -> "carWash"
            Venue.Kind.CAR_REPAIR -> "carRepair"
            Venue.Kind.TYRES -> "tyres"
            Venue.Kind.CHARGING -> "charging"
            Venue.Kind.FOOD -> "food"
            Venue.Kind.PHARMACY -> "pharmacy"
            Venue.Kind.ATM -> "atm"
            Venue.Kind.SUPERMARKET -> "supermarket"
            Venue.Kind.HOTEL -> "hotel"
            Venue.Kind.METRO -> "metro"
            Venue.Kind.MALL -> "mall"
            Venue.Kind.MARKET -> "bazaar"
            Venue.Kind.HOSPITAL -> "hospital"
            Venue.Kind.UNIVERSITY -> "university"
            Venue.Kind.GOVERNMENT -> "bank"
            Venue.Kind.STATION -> "train"
            Venue.Kind.AIRPORT -> "plane"
            Venue.Kind.PLACE -> "other"
        }
    }
}

// ==================== 3. CarRoutePreviewScreen ====================

/**
 * Экран выбора альтернатив маршрута (`RoutePreviewNavigationTemplate`):
 * показывает ETA + расстояние (через обязательные `DurationSpan`/`DistanceSpan`) и число камер
 * по маршруту, переключение обновляет `locationEngine.selectAlternative(i)`,
 * кнопка «Поехали» запускает `locationEngine.startGuidance()` и возвращает на карту.
 */
@Suppress("DEPRECATION")
class CarRoutePreviewScreen(
    carContext: CarContext,
    private val surfaceRenderer: CarSurfaceRenderer,
    private val env: CarEnvironmentAccess?,
) : Screen(carContext), DefaultLifecycleObserver {

    private var settings: AppSettingsState = env?.settings?.state?.value ?: AppSettingsState()
    private var routeState: LiveRouteState = env?.locationEngine?.routeState?.value ?: LiveRouteState()
    private var cameraCounts: Map<String, Int> = emptyMap()
    private var lastFittedRouteId: String? = null
    private val jobs = ArrayList<Job>()

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        val e = env ?: return
        val scope = lifecycle.coroutineScope

        recomputeCameraCounts(routeState.alternatives)
        fitSelectedRouteIfNeeded(routeState)

        jobs += scope.launch(Dispatchers.Main) {
            e.locationEngine.routeState.collect { next ->
                val altsChanged = next.alternatives.map { it.id } != routeState.alternatives.map { it.id }
                routeState = next
                if (altsChanged) recomputeCameraCounts(next.alternatives)
                fitSelectedRouteIfNeeded(next)
                invalidate()
            }
        }
        jobs += scope.launch(Dispatchers.Main) {
            e.settings.state.collect { next ->
                settings = next
                invalidate()
            }
        }
    }

    override fun onDestroy(owner: LifecycleOwner) {
        for (j in jobs) j.cancel()
        jobs.clear()
        surfaceRenderer.exitRouteOverview()
    }

    override fun onGetTemplate(): Template {
        val title = routeState.destinationLabel?.takeIf { it.isNotBlank() }
            ?: CarUiSupport.string(carContext, settings, R.string.car_route_preview_title)
        val builder = RoutePreviewNavigationTemplate.Builder()
            .setTitle(title)
            .setHeaderAction(Action.BACK)

        val alternatives = routeState.alternatives.take(MAX_ROUTE_ALTERNATIVES)
        if (routeState.isBuildingRoute || alternatives.isEmpty()) {
            builder.setLoading(true)
            return builder.build()
        }

        val selectedIdx = routeState.selectedIndex.coerceIn(0, alternatives.lastIndex)
        val listBuilder = ItemList.Builder()
            .setSelectedIndex(selectedIdx)
            .setOnSelectedListener { index ->
                if (index in alternatives.indices) {
                    env?.locationEngine?.selectAlternative(index)
                }
            }

        for (option in alternatives) {
            val camCount = cameraCounts[option.id] ?: 0
            val camLabel = CarUiSupport.string(carContext, settings, R.string.car_route_cameras_count, camCount)
            val secondary = if (option.isOffline) {
                "$camLabel · ${CarUiSupport.string(carContext, settings, R.string.car_route_offline_tag)}"
            } else {
                camLabel
            }
            // В RoutePreviewNavigationTemplate каждая строка ОБЯЗАНА содержать DurationSpan или DistanceSpan
            // и НЕ должна иметь собственного OnClickListener (выбор ведёт ItemList.setOnSelectedListener).
            listBuilder.addItem(
                Row.Builder()
                    .setTitle(buildRouteSpanTitle(option.durationSeconds, option.distanceMeters))
                    .addText(secondary)
                    .build(),
            )
        }

        val navigateAction = Action.Builder()
            .setTitle(CarUiSupport.string(carContext, settings, R.string.car_route_start_btn))
            .setOnClickListener {
                env?.locationEngine?.startGuidance()
                surfaceRenderer.exitRouteOverview()
                screenManager.popToRoot()
            }
            .build()

        return builder
            .setItemList(listBuilder.build())
            .setNavigateAction(navigateAction)
            .build()
    }

    private fun fitSelectedRouteIfNeeded(state: LiveRouteState) {
        val selected = state.alternatives.getOrNull(state.selectedIndex) ?: state.activeRoute ?: return
        if (selected.id == lastFittedRouteId) return
        lastFittedRouteId = selected.id
        surfaceRenderer.fitRouteOverview(selected.points)
    }

    private fun recomputeCameraCounts(alternatives: List<RouteOption>) {
        val cams = env?.cameraStore?.cameras?.value.orEmpty()
        if (alternatives.isEmpty() || cams.isEmpty()) {
            cameraCounts = emptyMap()
            return
        }
        lifecycle.coroutineScope.launch(Dispatchers.Default) {
            val counts = HashMap<String, Int>(alternatives.size)
            for (opt in alternatives.take(MAX_ROUTE_ALTERNATIVES)) {
                counts[opt.id] = countCamerasAlongRoute(opt.points, cams)
            }
            withContext(Dispatchers.Main) {
                cameraCounts = counts
                invalidate()
            }
        }
    }

    companion object {
        private fun buildRouteSpanTitle(durationSeconds: Double, distanceMeters: Double): SpannableString {
            val templateText = "   ·   "
            return SpannableString(templateText).apply {
                setSpan(
                    DurationSpan.create(durationSeconds.roundToLong().coerceAtLeast(60L)),
                    0,
                    2,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                setSpan(
                    DistanceSpan.create(CarUiSupport.toCarDistance(distanceMeters)),
                    5,
                    7,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }

        /** Подсчитывает камеры в коридоре `CORRIDOR_CITY_METERS` вдоль полилинии маршрута. */
        private fun countCamerasAlongRoute(points: List<GeoPoint>, cameras: List<Camera>): Int {
            if (points.size < 2 || cameras.isEmpty()) return 0
            var minLat = Double.POSITIVE_INFINITY
            var maxLat = Double.NEGATIVE_INFINITY
            var minLon = Double.POSITIVE_INFINITY
            var maxLon = Double.NEGATIVE_INFINITY
            for (p in points) {
                if (p.lat < minLat) minLat = p.lat
                if (p.lat > maxLat) maxLat = p.lat
                if (p.lon < minLon) minLon = p.lon
                if (p.lon > maxLon) maxLon = p.lon
            }
            val marginDeg = 0.002 // ~220 м грубый фильтр по bounding box
            val candidates = cameras.filter { cam ->
                cam.lat in (minLat - marginDeg)..(maxLat + marginDeg) &&
                    cam.lon in (minLon - marginDeg)..(maxLon + marginDeg)
            }
            if (candidates.isEmpty()) return 0

            val threshold = AppConfig.CORRIDOR_CITY_METERS
            var count = 0
            for (cam in candidates) {
                if (isPointNearPolyline(cam.coordinate, points, threshold)) {
                    count++
                }
            }
            return count
        }

        private fun isPointNearPolyline(pt: GeoPoint, line: List<GeoPoint>, maxDistMeters: Double): Boolean {
            val cosLat = max(0.01, cos(Math.toRadians(pt.lat)))
            val latScale = GeoMath.METERS_PER_DEGREE_LAT
            val lonScale = GeoMath.METERS_PER_DEGREE_LAT * cosLat
            val px = pt.lon * lonScale
            val py = pt.lat * latScale
            val maxDistSq = maxDistMeters * maxDistMeters

            for (i in 0 until line.lastIndex) {
                val a = line[i]
                val b = line[i + 1]
                val ax = a.lon * lonScale
                val ay = a.lat * latScale
                val bx = b.lon * lonScale
                val by = b.lat * latScale
                val dx = bx - ax
                val dy = by - ay
                val len2 = dx * dx + dy * dy
                val t = if (len2 > 0.0) (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0.0, 1.0) else 0.0
                val cx = ax + dx * t
                val cy = ay + dy * t
                val d2 = (px - cx) * (px - cx) + (py - cy) * (py - cy)
                if (d2 <= maxDistSq) return true
            }
            return false
        }
    }
}

// ==================== 4. CarReportGridScreen ====================

/**
 * Сетка из 4 векторных плиток для отметки события в 1 нажатие:
 * Тренога, Передвижной радар, Пост ДПС, ДТП.
 */
class CarReportGridScreen(
    carContext: CarContext,
    private val env: CarEnvironmentAccess?,
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val settings = env?.settings?.state?.value
        val tiles = listOf(
            R.string.car_report_tripod to "tripod",
            R.string.car_report_mobile to "radar",
            R.string.car_report_dps to "post",
            R.string.car_report_accident to "accident",
        )

        val gridListBuilder = ItemList.Builder()
        for ((titleRes, reportType) in tiles) {
            val label = CarUiSupport.string(carContext, settings, titleRes)
            gridListBuilder.addItem(
                GridItem.Builder()
                    .setTitle(label)
                    .setImage(CarIconFactory.reportTileIcon(carContext, reportType), GridItem.IMAGE_TYPE_LARGE)
                    .setOnClickListener {
                        env?.locationEngine?.reportMobileCamera(reportType)
                        val sentMsg = CarUiSupport.string(carContext, settings, R.string.car_report_sent_title)
                        CarToast.makeText(carContext, "$label · $sentMsg", CarToast.LENGTH_SHORT).show()
                        screenManager.popToRoot()
                    }
                    .build(),
            )
        }

        return GridTemplate.Builder()
            .setTitle(CarUiSupport.string(carContext, settings, R.string.car_report_grid_title))
            .setHeaderAction(Action.BACK)
            .setSingleList(gridListBuilder.build())
            .build()
    }
}

// ==================== Вспомогательные списки (Камеры рядом / Избранные / Недавние) ====================

/** Список до 6 ближайших камер (`PlaceListNavigationTemplate` с `Place` и `DistanceSpan`). */
@Suppress("DEPRECATION")
internal class CarNearbyCamerasScreen(
    carContext: CarContext,
    private val env: CarEnvironmentAccess?,
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val settings = env?.settings?.state?.value
        val lang = CarUiSupport.languageCode(settings)
        val here = currentPosition(env) ?: AppConfig.MAP_FALLBACK_CENTER
        val isDark = CarThemeSource.isDark(carContext, settings, here)
        val nowEpochSec = System.currentTimeMillis() / 1000L
        val nearest = env?.cameraStore?.nearestCameras(here, MAX_CAR_LIST_ITEMS).orEmpty()

        val listBuilder = ItemList.Builder()
        if (nearest.isEmpty()) {
            listBuilder.setNoItemsMessage(CarUiSupport.string(carContext, settings, R.string.car_dest_empty))
        } else {
            for (cam in nearest.take(MAX_CAR_LIST_ITEMS)) {
                val distMeters = GeoMath.fastDistance(here, cam.coordinate)
                val title = RadarFormatting.cameraTypeTitle(cam.kind, lang)
                val subtitle = buildDistancePrefixedText(distMeters, cam.displayTitle)
                val active = cam.isActiveLiveMark(nowEpochSec)
                val markerColor = when (cam.kind) {
                    CameraType.DpsPost -> CarColor.createCustom(
                        CarIconFactory.COLOR_DPS_PURPLE,
                        CarIconFactory.COLOR_DPS_PURPLE,
                    )
                    CameraType.Tripod, CameraType.MobileRadar -> if (active) {
                        CarColor.YELLOW
                    } else {
                        CarColor.DEFAULT
                    }
                    is CameraType.Other -> CarColor.createCustom(
                        CarIconFactory.COLOR_OTHER_TEAL,
                        CarIconFactory.COLOR_OTHER_TEAL,
                    )
                    else -> CarColor.RED
                }
                val place = Place.Builder(CarLocation.create(cam.lat, cam.lon))
                    .setMarker(
                        PlaceMarker.Builder()
                            .setColor(markerColor)
                            .build(),
                    )
                    .build()

                listBuilder.addItem(
                    Row.Builder()
                        .setTitle(title)
                        .addText(subtitle)
                        .setImage(
                            CarIconFactory.cameraAlertIcon(
                                context = carContext,
                                type = cam.kind,
                                alert = false,
                                active = active,
                                isDark = isDark,
                            ),
                            Row.IMAGE_TYPE_SMALL,
                        )
                        .setMetadata(Metadata.Builder().setPlace(place).build())
                        .setOnClickListener {
                            val msg = if (cam.displayTitle.isNotBlank()) "$title · ${cam.displayTitle}" else title
                            CarToast.makeText(carContext, msg, CarToast.LENGTH_SHORT).show()
                        }
                        .build(),
                )
            }
        }

        return PlaceListNavigationTemplate.Builder()
            .setTitle(CarUiSupport.string(carContext, settings, R.string.car_dest_cameras_nearby))
            .setHeaderAction(Action.BACK)
            .setItemList(listBuilder.build())
            .build()
    }

    private fun buildDistancePrefixedText(meters: Double, suffix: String): SpannableString {
        val clean = suffix.trim()
        val raw = if (clean.isEmpty()) "  " else "   · $clean"
        return SpannableString(raw).apply {
            setSpan(
                DistanceSpan.create(CarUiSupport.toCarDistance(meters)),
                0,
                2,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
    }
}

/** Список сохранённых мест (Избранные / Недавние) до 6 пунктов. */
internal class CarSavedPlacesScreen(
    carContext: CarContext,
    private val env: CarEnvironmentAccess?,
    @StringRes private val titleResId: Int,
    private val placesProvider: (AppSettingsState) -> List<SavedPlace>,
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val settings = env?.settings?.state?.value ?: AppSettingsState()
        val lang = CarUiSupport.languageCode(settings)
        val here = currentPosition(env)
        val isDark = CarThemeSource.isDark(carContext, settings, here)
        val places = placesProvider(settings).take(MAX_CAR_LIST_ITEMS)
        val tileIcon = if (titleResId == R.string.car_dest_favorites) {
            CarIconFactory.movingTileIcon(carContext, "star", IconTone.MONEY, isDark)
        } else {
            CarIconFactory.recentIcon(carContext, isDark)
        }

        val listBuilder = ItemList.Builder()
        if (places.isEmpty()) {
            listBuilder.setNoItemsMessage(CarUiSupport.string(carContext, settings, R.string.car_dest_empty))
        } else {
            for (place in places) {
                val dist = here?.let { RadarFormatting.distance(GeoMath.fastDistance(it, place.coordinate), lang) }
                val sub = listOfNotNull(place.subtitle.takeIf { it.isNotBlank() }, dist).joinToString(" · ")
                val row = Row.Builder()
                    .setTitle(place.name)
                    .setImage(tileIcon, Row.IMAGE_TYPE_SMALL)
                    .setOnClickListener {
                        env?.locationEngine?.buildRoute(place.coordinate, label = place.name)
                        screenManager.popToRoot()
                    }
                if (sub.isNotBlank()) row.addText(sub)
                listBuilder.addItem(row.build())
            }
        }

        return ListTemplate.Builder()
            .setTitle(CarUiSupport.string(carContext, settings, titleResId))
            .setHeaderAction(Action.BACK)
            .setSingleList(listBuilder.build())
            .build()
    }
}

private fun currentPosition(env: CarEnvironmentAccess?): GeoPoint? {
    val tel = env?.locationEngine?.telemetry?.value ?: return null
    return tel.snappedCoordinate ?: tel.coordinate
}
