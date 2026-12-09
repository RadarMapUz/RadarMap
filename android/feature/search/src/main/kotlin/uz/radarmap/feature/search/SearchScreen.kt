package uz.radarmap.feature.search

import android.content.Context
import android.location.Geocoder
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.PlaceSlot
import uz.radarmap.data.SavedPlace
import uz.radarmap.data.VehicleEnergy
import uz.radarmap.designsystem.ChoiceChipPill
import uz.radarmap.designsystem.CircleActionButton
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.QuietButton
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarGlyphIcon
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.SheetHeader
import uz.radarmap.designsystem.SolidPanel
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.CngStationDto
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.SearchIndex
import uz.radarmap.domain.Venue
import uz.radarmap.network.CngService
import uz.radarmap.network.SearchIndexStore
import java.util.Locale
import kotlin.coroutines.resume

data class SearchSelection(
    val title: String,
    val subtitle: String,
    val coordinate: GeoPoint,
)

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
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val appState by settings.state.collectAsState()
    val searchIndex by searchIndexStore.searchIndex.collectAsState()
    val cngStations by cngService.stations.collectAsState()

    val isUz = appState.language == AppLanguage.UZ
    val lang = if (isUz) "uz" else "ru"
    val near = userPosition ?: AppConfig.MAP_FALLBACK_CENTER

    var query by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf<Venue.Kind?>(null) }
    var offlineAnswer by remember { mutableStateOf(SearchIndex.Answer.EMPTY) }
    var onlineHits by remember { mutableStateOf<List<SearchSelection>>(emptyList()) }
    var isSearchingOnline by remember { mutableStateOf(false) }

    // Обеспечиваем загрузку оффлайн-индекса для текущей клетки пользователя
    LaunchedEffect(near.lat, near.lon) {
        searchIndexStore.ensureIndexFor(near)
    }

    // Мгновенный оффлайн-поиск + отложенный онлайн-допоиск через Android Geocoder
    LaunchedEffect(query, selectedCategory, searchIndex) {
        val cat = selectedCategory
        val idx = searchIndex
        if (cat != null) {
            val q = cat.searchWords.firstOrNull().orEmpty()
            offlineAnswer = withContext(Dispatchers.Default) {
                idx?.search(q, near = near, streetLimit = 0, venueLimit = 25) ?: SearchIndex.Answer.EMPTY
            }
            onlineHits = emptyList()
            isSearchingOnline = false
            return@LaunchedEffect
        }
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            offlineAnswer = SearchIndex.Answer.EMPTY
            onlineHits = emptyList()
            isSearchingOnline = false
            return@LaunchedEffect
        }
        offlineAnswer = withContext(Dispatchers.Default) {
            idx?.search(trimmed, near = near, streetLimit = 14, venueLimit = 10) ?: SearchIndex.Answer.EMPTY
        }
        if (offlineAnswer.rows.size >= 4) {
            onlineHits = emptyList()
            isSearchingOnline = false
            return@LaunchedEffect
        }
        delay(350)
        isSearchingOnline = true
        val vpsHits = searchIndexStore.searchOnline(trimmed, near = near, limit = 8).map { hit ->
            val kind = Venue.Kind.fromCode(hit.kind)
            SearchSelection(
                title = hit.title,
                subtitle = kind?.let { categoryTitle(it, isUz) }.orEmpty(),
                coordinate = GeoPoint(hit.lat, hit.lon),
            )
        }
        onlineHits = if (vpsHits.size >= 4) {
            vpsHits
        } else {
            val geoHits = geocodeUzbekistan(context, trimmed, near)
            (vpsHits + geoHits).distinctBy {
                "${it.title.lowercase()}_${(it.coordinate.lat * 1000).toInt()}_${(it.coordinate.lon * 1000).toInt()}"
            }
        }
        isSearchingOnline = false
    }

    val quickCategories = remember(appState.vehicleEnergy) {
        buildList {
            when (appState.vehicleEnergy) {
                VehicleEnergy.CNG -> add(Venue.Kind.CNG)
                VehicleEnergy.LPG -> add(Venue.Kind.LPG)
                VehicleEnergy.ELECTRIC -> add(Venue.Kind.CHARGING)
                else -> add(Venue.Kind.FUEL)
            }
            for (k in listOf(
                Venue.Kind.FUEL,
                Venue.Kind.CNG,
                Venue.Kind.CHARGING,
                Venue.Kind.PARKING,
                Venue.Kind.CAR_WASH,
                Venue.Kind.TYRES,
                Venue.Kind.PHARMACY,
                Venue.Kind.FOOD,
                Venue.Kind.ATM,
            )) {
                if (k !in this) add(k)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        SheetHeader(
            title = when (pickingSlot) {
                PlaceSlot.HOME -> if (isUz) "Uy manzili" else "Адрес дома"
                PlaceSlot.WORK -> if (isUz) "Ish manzili" else "Адрес работы"
                null -> if (isUz) "Qayerga boramiz?" else "Куда едем?"
            },
            onClose = onClose,
        )

        OutlinedTextField(
            value = query,
            onValueChange = {
                query = it
                selectedCategory = null
            },
            placeholder = {
                Text(
                    text = if (isUz) "Ko‘cha, uy, joy yoki zapravka…" else "Улица, дом, место или АЗС…",
                    color = colors.textTertiary,
                )
            },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = colors.surface,
                unfocusedContainerColor = colors.surface,
                focusedBorderColor = colors.accent,
                unfocusedBorderColor = colors.hairline,
                focusedTextColor = colors.textPrimary,
                unfocusedTextColor = colors.textPrimary,
            ),
            trailingIcon = {
                if (query.isNotEmpty() || selectedCategory != null) {
                    Text(
                        text = "✕",
                        color = colors.textSecondary,
                        modifier = Modifier
                            .clickable {
                                query = ""
                                selectedCategory = null
                            }
                            .padding(10.dp),
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(10.dp))

        // Быстрые категории (с приоритетом топлива машины)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (kind in quickCategories) {
                ChoiceChipPill(
                    label = categoryTitle(kind, isUz),
                    selected = selectedCategory == kind,
                    onClick = {
                        selectedCategory = if (selectedCategory == kind) null else kind
                        if (selectedCategory != null) query = ""
                    },
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            // Кнопка выбора точки на карте
            if (query.isBlank() && selectedCategory == null) {
                item("pick_map") {
                    QuietButton(
                        text = if (isUz) "Xaritada nuqtani tanlash" else "Выбрать точку на карте",
                        onClick = onPickOnMap,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                // Дом и Работа (если не выбираем сам слот)
                if (pickingSlot == null) {
                    item("home_work") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SlotPlaceCard(
                                title = if (isUz) "Uy" else "Дом",
                                subtitle = appState.homePlace?.name ?: (if (isUz) "Belgilash" else "Указать"),
                                glyph = "home",
                                onClick = {
                                    appState.homePlace?.let {
                                        onSelect(SearchSelection(it.name, it.subtitle, it.coordinate))
                                    } ?: onPickOnMap()
                                },
                                modifier = Modifier.weight(1f),
                            )
                            SlotPlaceCard(
                                title = if (isUz) "Ish" else "Работа",
                                subtitle = appState.workPlace?.name ?: (if (isUz) "Belgilash" else "Указать"),
                                glyph = "work",
                                onClick = {
                                    appState.workPlace?.let {
                                        onSelect(SearchSelection(it.name, it.subtitle, it.coordinate))
                                    } ?: onPickOnMap()
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                // Избранное и недавние
                if (appState.favorites.isNotEmpty()) {
                    item("fav_header") {
                        Text(
                            text = if (isUz) "Tanlanganlar" else "Избранное",
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(top = 6.dp, start = 4.dp),
                        )
                    }
                    items(appState.favorites, key = { "fav_${it.id}" }) { place ->
                        SearchResultRow(
                            title = place.name,
                            subtitle = place.subtitle,
                            distanceText = RadarFormatting.distance(GeoMath.fastDistance(near, place.coordinate), lang),
                            glyph = "star",
                            badge = null,
                            onClick = { onSelect(SearchSelection(place.name, place.subtitle, place.coordinate)) },
                        )
                    }
                }

                if (appState.recents.isNotEmpty()) {
                    item("rec_header") {
                        Text(
                            text = if (isUz) "So‘nggi qidiruvlar" else "Недавние",
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(top = 6.dp, start = 4.dp),
                        )
                    }
                    items(appState.recents, key = { "rec_${it.id}" }) { place ->
                        SearchResultRow(
                            title = place.name,
                            subtitle = place.subtitle,
                            distanceText = RadarFormatting.distance(GeoMath.fastDistance(near, place.coordinate), lang),
                            glyph = "clock",
                            badge = null,
                            onClick = { onSelect(SearchSelection(place.name, place.subtitle, place.coordinate)) },
                        )
                    }
                }
            } else {
                // Результаты оффлайн-индекса
                items(offlineAnswer.rows, key = { row ->
                    when (row) {
                        is SearchIndex.Row.Addr -> "a_${row.address.id}"
                        is SearchIndex.Row.Place -> "v_${row.venue.id}"
                    }
                }) { row ->
                    when (row) {
                        is SearchIndex.Row.Addr -> {
                            val a = row.address
                            val former = offlineAnswer.formerNames[a.street]
                            val sub = former?.let {
                                if (isUz) "sobiq $it" else "бывш. $it"
                            }.orEmpty()
                            SearchResultRow(
                                title = a.title,
                                subtitle = sub,
                                distanceText = RadarFormatting.distance(GeoMath.fastDistance(near, a.point), lang),
                                glyph = "pin",
                                badge = null,
                                onClick = {
                                    val sel = SearchSelection(a.title, sub, a.point)
                                    scope.launch {
                                        settings.addRecent(SavedPlace(a.id, a.title, sub, a.point.lat, a.point.lon))
                                    }
                                    onSelect(sel)
                                },
                            )
                        }
                        is SearchIndex.Row.Place -> {
                            val v = row.venue
                            val cngBadge = if (v.kind == Venue.Kind.CNG) {
                                cngStatusBadge(v.point, cngStations, isUz)
                            } else null
                            val sub = categoryTitle(v.kind, isUz)
                            SearchResultRow(
                                title = v.name,
                                subtitle = sub,
                                distanceText = RadarFormatting.distance(GeoMath.fastDistance(near, v.point), lang),
                                glyph = categoryGlyph(v.kind),
                                badge = cngBadge,
                                onClick = {
                                    val sel = SearchSelection(v.name, sub, v.point)
                                    scope.launch {
                                        settings.addRecent(SavedPlace(v.id, v.name, sub, v.point.lat, v.point.lon))
                                    }
                                    onSelect(sel)
                                },
                            )
                        }
                    }
                }

                // Результаты онлайн-допоиска (Android Geocoder)
                if (onlineHits.isNotEmpty()) {
                    item("online_hdr") {
                        Text(
                            text = if (isUz) "Tarmoqdan topildi" else "Найдено онлайн",
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(top = 6.dp, start = 4.dp),
                        )
                    }
                    items(onlineHits, key = { "geo_${it.title}_${it.coordinate.lat}" }) { hit ->
                        SearchResultRow(
                            title = hit.title,
                            subtitle = hit.subtitle,
                            distanceText = RadarFormatting.distance(GeoMath.fastDistance(near, hit.coordinate), lang),
                            glyph = "pin",
                            badge = null,
                            onClick = {
                                scope.launch {
                                    settings.addRecent(
                                        SavedPlace(
                                            id = "geo_${hit.coordinate.lat}_${hit.coordinate.lon}",
                                            name = hit.title,
                                            subtitle = hit.subtitle,
                                            lat = hit.coordinate.lat,
                                            lon = hit.coordinate.lon,
                                        ),
                                    )
                                }
                                onSelect(hit)
                            },
                        )
                    }
                }

                if (offlineAnswer.rows.isEmpty() && onlineHits.isEmpty() && !isSearchingOnline) {
                    item("empty") {
                        SolidPanel(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = if (isUz) "Hech narsa topilmadi" else "Ничего не найдено",
                                style = RadarTypography.bodyMedium,
                                color = colors.textPrimary,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = if (isUz) "Boshqa so‘z bilan qidiring yoki xaritadan tanlang."
                                else "Попробуйте другой запрос или укажите точку на карте.",
                                style = RadarTypography.caption,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SlotPlaceCard(
    title: String,
    subtitle: String,
    glyph: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = colors.surface,
        shadowElevation = 2.dp,
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadarGlyphIcon(glyph = glyph, tint = colors.accent, size = 22.dp)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = RadarTypography.bodyMedium, color = colors.textPrimary, maxLines = 1)
                Text(subtitle, style = RadarTypography.caption, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun SearchResultRow(
    title: String,
    subtitle: String,
    distanceText: String,
    glyph: String,
    badge: Pair<String, Boolean>?,
    onClick: () -> Unit,
) {
    val colors = LocalRadarColors.current
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = colors.surface,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadarGlyphIcon(glyph = glyph, tint = colors.accent, size = 22.dp)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (badge != null) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = badge.first,
                        style = RadarTypography.caption,
                        fontWeight = FontWeight.SemiBold,
                        color = if (badge.second) colors.success else colors.danger,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = distanceText,
                style = RadarTypography.caption,
                color = colors.textTertiary,
            )
        }
    }
}

private fun cngStatusBadge(point: GeoPoint, stations: List<CngStationDto>, isUz: Boolean): Pair<String, Boolean>? {
    val match = stations.minByOrNull { GeoMath.fastDistance(point.lat, point.lon, it.lat, it.lon) } ?: return null
    if (GeoMath.fastDistance(point.lat, point.lon, match.lat, match.lon) > 150.0) return null
    return when (match.status) {
        "gas" -> {
            val q = match.queue?.let { if (isUz) " · navbat ~${it} daq" else " · очередь ~${it} мин" }.orEmpty()
            (if (isUz) "Gaz bor$q" else "Есть газ$q") to true
        }
        "nogas" -> (if (isUz) "Gaz yo‘q" else "Нет газа") to false
        else -> null
    }
}

private fun categoryTitle(kind: Venue.Kind, isUz: Boolean): String = when (kind) {
    Venue.Kind.FUEL -> if (isUz) "AYoQSh" else "АЗС"
    Venue.Kind.CNG -> if (isUz) "Metan" else "Метан"
    Venue.Kind.LPG -> if (isUz) "Propan" else "Пропан"
    Venue.Kind.CHARGING -> if (isUz) "Zaryadka" else "Зарядка"
    Venue.Kind.PARKING -> if (isUz) "Parkovka" else "Парковка"
    Venue.Kind.CAR_WASH -> if (isUz) "Avtomoyka" else "Мойка"
    Venue.Kind.CAR_REPAIR -> if (isUz) "Avtoservis" else "Сервис"
    Venue.Kind.TYRES -> if (isUz) "Shinomontaj" else "Шиномонтаж"
    Venue.Kind.FOOD -> if (isUz) "Kafe" else "Кафе"
    Venue.Kind.PHARMACY -> if (isUz) "Dorixona" else "Аптека"
    Venue.Kind.ATM -> if (isUz) "Bankomat" else "Банкомат"
    Venue.Kind.SUPERMARKET -> if (isUz) "Do‘kon" else "Магазин"
    Venue.Kind.HOTEL -> if (isUz) "Mehmonxona" else "Отель"
    Venue.Kind.METRO -> if (isUz) "Metro" else "Метро"
    Venue.Kind.MALL -> if (isUz) "Savdo markazi" else "ТЦ"
    Venue.Kind.MARKET -> if (isUz) "Bozor" else "Рынок"
    Venue.Kind.HOSPITAL -> if (isUz) "Shifoxona" else "Больница"
    Venue.Kind.UNIVERSITY -> if (isUz) "Universitet" else "ВУЗ"
    Venue.Kind.GOVERNMENT -> if (isUz) "Idora" else "Госучреждение"
    Venue.Kind.STATION -> if (isUz) "Vokzal" else "Вокзал"
    Venue.Kind.AIRPORT -> if (isUz) "Aeroport" else "Аэропорт"
    Venue.Kind.PLACE -> if (isUz) "Joy" else "Район"
}

private fun categoryGlyph(kind: Venue.Kind): String = when (kind) {
    Venue.Kind.FUEL, Venue.Kind.CNG, Venue.Kind.LPG -> "fuel"
    Venue.Kind.CHARGING -> "bolt"
    Venue.Kind.PARKING -> "parking"
    Venue.Kind.CAR_WASH, Venue.Kind.CAR_REPAIR, Venue.Kind.TYRES -> "car"
    Venue.Kind.FOOD -> "cafe"
    Venue.Kind.PHARMACY, Venue.Kind.HOSPITAL -> "pharmacy"
    Venue.Kind.ATM -> "atm"
    Venue.Kind.SUPERMARKET, Venue.Kind.MALL, Venue.Kind.MARKET -> "bazaar"
    Venue.Kind.HOTEL -> "hotel"
    Venue.Kind.METRO, Venue.Kind.STATION -> "busStop"
    else -> "pin"
}

private suspend fun geocodeUzbekistan(
    context: Context,
    query: String,
    near: GeoPoint,
): List<SearchSelection> = withContext(Dispatchers.IO) {
    if (!Geocoder.isPresent()) return@withContext emptyList()
    val geocoder = Geocoder(context, Locale.getDefault())
    val raw: List<android.location.Address> = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            suspendCancellableCoroutine { cont ->
                geocoder.getFromLocationName(
                    query,
                    6,
                    AppConfig.UZ_MIN_LAT,
                    AppConfig.UZ_MIN_LON,
                    AppConfig.UZ_MAX_LAT,
                    AppConfig.UZ_MAX_LON,
                ) { list ->
                    if (cont.isActive) cont.resume(list)
                }
            }
        } else {
            @Suppress("DEPRECATION")
            geocoder.getFromLocationName(
                query,
                6,
                AppConfig.UZ_MIN_LAT,
                AppConfig.UZ_MIN_LON,
                AppConfig.UZ_MAX_LAT,
                AppConfig.UZ_MAX_LON,
            ).orEmpty()
        }
    } catch (_: Exception) {
        emptyList()
    }
    raw.mapNotNull { addr ->
        if (!addr.hasLatitude() || !addr.hasLongitude()) return@mapNotNull null
        val pt = GeoPoint(addr.latitude, addr.longitude)
        val title = addr.featureName?.takeIf { it.isNotBlank() }
            ?: addr.thoroughfare?.takeIf { it.isNotBlank() }
            ?: addr.getAddressLine(0)?.takeIf { it.isNotBlank() }
            ?: return@mapNotNull null
        val sub = listOfNotNull(addr.locality, addr.subAdminArea, addr.adminArea)
            .distinct()
            .joinToString(", ")
        SearchSelection(title, sub, pt)
    }.sortedBy { GeoMath.fastDistance(near, it.coordinate) }
}
