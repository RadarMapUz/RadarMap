package uz.radarmap.feature.search

import android.content.Context
import android.location.Geocoder
import android.os.Build
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.PlaceSlot
import uz.radarmap.data.SavedPlace
import uz.radarmap.data.UserPlacesAndCarStore
import uz.radarmap.data.VehicleEnergy
import uz.radarmap.designsystem.IconBadge
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.MapSurface
import uz.radarmap.designsystem.PillButton
import uz.radarmap.designsystem.PillButtonStyle
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSpace
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RowItem
import uz.radarmap.designsystem.RowMetrics
import uz.radarmap.domain.Address
import uz.radarmap.domain.AddressBook
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.CngStationDto
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.SearchIndex
import uz.radarmap.domain.SearchRank
import uz.radarmap.domain.Venue
import uz.radarmap.network.SearchIndexStore
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

// ==================== Язык, имена мест и категории ====================

internal fun isUzbekLanguage(language: AppLanguage): Boolean = when (language) {
    AppLanguage.UZ -> true
    AppLanguage.RU -> false
    AppLanguage.SYSTEM -> Locale.getDefault().language.lowercase(Locale.ROOT).startsWith("uz")
}

internal fun slotName(slot: PlaceSlot, isUz: Boolean): String = when (slot) {
    PlaceSlot.HOME -> if (isUz) "Uy" else "Дом"
    PlaceSlot.WORK -> if (isUz) "Ish" else "Работа"
}

internal fun slotAssignTitle(slot: PlaceSlot, isUz: Boolean): String = when (slot) {
    PlaceSlot.HOME -> if (isUz) "Uy manzili" else "Адрес дома"
    PlaceSlot.WORK -> if (isUz) "Ish manzili" else "Адрес работы"
}

internal fun slotSaveTitle(slot: PlaceSlot, isUz: Boolean): String = when (slot) {
    PlaceSlot.HOME -> if (isUz) "Uy sifatida saqlash" else "Сохранить как Дом"
    PlaceSlot.WORK -> if (isUz) "Ish sifatida saqlash" else "Сохранить как Работу"
}

/**
 * Чистые правила названия точки 1:1 с `PlaceName` (`SearchPlaces.swift`):
 * координаты НИКОГДА не становятся названием места — при отсутствии адреса
 * всегда показывается «Точка на карте» / «Xaritadagi nuqta».
 */
internal object PlaceNameHelper {
    private val COORDINATE_REGEX = Regex("""^\s*-?\d{1,3}[.,]\d+\s*[,;]\s*-?\d{1,3}[.,]\d+\s*$""")

    fun placeholder(isUz: Boolean): String =
        if (isUz) "Xaritadagi nuqta" else "Точка на карте"

    fun looksLikeCoordinates(text: String): Boolean =
        COORDINATE_REGEX.matches(text)

    fun usable(text: String?): String? {
        val trimmed = text?.trim() ?: return null
        if (trimmed.isEmpty() || looksLikeCoordinates(trimmed)) return null
        return trimmed
    }

    fun shown(title: String?, isUz: Boolean): String =
        usable(title) ?: placeholder(isUz)

    fun isPlaceholder(title: String?, isUz: Boolean): Boolean {
        val u = usable(title) ?: return true
        return u == placeholder(isUz) || u == "Точка на карте" || u == "Xaritadagi nuqta"
    }

    fun choose(own: String?, geocoded: String?): String? =
        usable(own) ?: usable(geocoded)

    fun geocoded(name: String?, street: String?, house: String?): String? {
        val streetUsable = usable(street)
        val houseUsable = usable(house)
        val nameUsable = usable(name)
        if (nameUsable != null && streetUsable != null && nameUsable == houseUsable) {
            return "$streetUsable, $houseUsable"
        }
        if (streetUsable != null && houseUsable != null) {
            return "$streetUsable, $houseUsable"
        }
        if (nameUsable != null) return nameUsable
        return listOfNotNull(streetUsable, houseUsable).joinToString(", ").takeIf { it.isNotEmpty() }
    }
}

/**
 * Порядок 10 чипов «Рядом», названия и иконки категорий 1:1 с `VenueChips` / `VenueBook.swift`.
 */
internal object VenueMeta {
    fun vehicleStops(energy: VehicleEnergy): List<Venue.Kind> = when (energy) {
        VehicleEnergy.FUEL, VehicleEnergy.HEV -> listOf(Venue.Kind.FUEL)
        VehicleEnergy.CNG -> listOf(Venue.Kind.CNG, Venue.Kind.FUEL)
        VehicleEnergy.LPG -> listOf(Venue.Kind.LPG, Venue.Kind.FUEL)
        VehicleEnergy.ELECTRIC -> listOf(Venue.Kind.CHARGING)
        VehicleEnergy.HYBRID -> listOf(Venue.Kind.CHARGING, Venue.Kind.FUEL)
    }

    fun quickOrder(energy: VehicleEnergy): List<Venue.Kind> {
        val all = Venue.Kind.QUICK
        val lead = vehicleStops(energy).filter { it in all }
        return lead + all.filter { it !in lead }
    }

    fun title(kind: Venue.Kind, isUz: Boolean): String = when (kind) {
        Venue.Kind.FUEL -> if (isUz) "AYoQSh" else "АЗС"
        Venue.Kind.CNG -> if (isUz) "Metan" else "Метан"
        Venue.Kind.LPG -> if (isUz) "Propan" else "Пропан"
        Venue.Kind.PARKING -> if (isUz) "Parkovka" else "Парковка"
        Venue.Kind.CAR_WASH -> if (isUz) "Moyka" else "Мойка"
        Venue.Kind.CAR_REPAIR -> if (isUz) "Avtoservis" else "Автосервис"
        Venue.Kind.TYRES -> if (isUz) "Shinomontaj" else "Шиномонтаж"
        Venue.Kind.CHARGING -> if (isUz) "Zaryadka" else "Зарядка"
        Venue.Kind.PHARMACY -> if (isUz) "Dorixona" else "Аптека"
        Venue.Kind.ATM -> if (isUz) "Bankomat" else "Банкомат"
        Venue.Kind.FOOD -> if (isUz) "Ovqat" else "Еда"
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
        Venue.Kind.PLACE -> if (isUz) "Hudud" else "Район"
    }

    fun icon(kind: Venue.Kind): String = when (kind) {
        Venue.Kind.FUEL -> "fuel"
        Venue.Kind.CNG -> "cng"
        Venue.Kind.LPG -> "lpg"
        Venue.Kind.PARKING -> "parking"
        Venue.Kind.CAR_WASH -> "carWash"
        Venue.Kind.CAR_REPAIR -> "carRepair"
        Venue.Kind.TYRES -> "tyres"
        Venue.Kind.CHARGING -> "charging"
        Venue.Kind.PHARMACY -> "pharmacy"
        Venue.Kind.ATM -> "atm"
        Venue.Kind.FOOD -> "food"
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
        Venue.Kind.PLACE -> "pin"
    }
}

/**
 * Ранжирование и подписи метановых станций 1:1 с `CngRules` (`CngStatus.swift`).
 */
internal object CngRulesHelper {
    private const val MATCH_METERS = 60.0

    fun stationFor(point: GeoPoint, stations: List<CngStationDto>): CngStationDto? {
        var best: CngStationDto? = null
        var bestDist = Double.POSITIVE_INFINITY
        for (st in stations) {
            val d = GeoMath.fastDistance(point.lat, point.lon, st.lat, st.lon)
            if (d <= MATCH_METERS && d < bestDist) {
                best = st
                bestDist = d
            }
        }
        return best
    }

    fun rank(point: GeoPoint, stations: List<CngStationDto>): Int {
        val st = stationFor(point, stations) ?: return 1
        return when (st.status) {
            "gas" -> 0
            "nogas" -> if (st.confirmed) 2 else 1
            else -> 1
        }
    }

    fun caption(station: CngStationDto, isUz: Boolean): String? {
        val parts = ArrayList<String>(2)
        val status = station.status
        if (status == "gas" || status == "nogas") {
            var text = if (status == "gas") {
                if (isUz) "Gaz bor" else "Газ есть"
            } else {
                if (isUz) "Gaz yo‘q" else "Газа нет"
            }
            if (!station.confirmed) {
                text += if (isUz) " (haydovchi so‘ziga ko‘ra)" else " (по словам водителя)"
            }
            val age = station.statusAge
            parts.add(if (age != null) "$text, ${ago(age, isUz)}" else text)
        }
        val queue = station.queue
        if (queue != null) {
            val qText = if (queue >= 60) {
                if (isUz) "navbat 30+ daq" else "очередь 30+ мин"
            } else {
                if (isUz) "navbat ~$queue daq" else "очередь ~$queue мин"
            }
            val qAge = station.queueAge
            parts.add(if (qAge != null) "$qText, ${ago(qAge, isUz)}" else qText)
        }
        return if (parts.isEmpty()) null else parts.joinToString(" · ")
    }

    private fun ago(minutes: Int, isUz: Boolean): String = when {
        minutes >= 60 -> {
            val h = minutes / 60
            if (isUz) "$h soat oldin" else "$h ч назад"
        }
        minutes <= 0 -> if (isUz) "hozirgina" else "только что"
        else -> if (isUz) "$minutes daq oldin" else "$minutes мин назад"
    }
}

/**
 * Единая подпись строки результата 1:1 с `SearchCaption.swift`:
 * «Категория · бывш. Хамза · 1,2 км» (дистанция всегда ВНУТРИ подписи).
 */
internal object SearchCaptionHelper {
    fun addressCaption(
        address: Address,
        former: String?,
        missingHouse: String?,
        distanceMeters: Double?,
        isUz: Boolean,
        lang: String,
    ): String? {
        val parts = ArrayList<String>(4)
        when {
            address.isCrossing -> parts.add(if (isUz) "Chorraha" else "Перекрёсток")
            address.isStreet && missingHouse != null -> parts.add(
                if (isUz) "${missingHouse.uppercase(Locale.ROOT)}-uy topilmadi, ko‘cha"
                else "Дом ${missingHouse.uppercase(Locale.ROOT)} не найден, улица",
            )
            address.isStreet -> parts.add(if (isUz) "Ko‘cha" else "Улица")
        }
        if (!former.isNullOrBlank()) {
            parts.add(if (isUz) "sobiq $former" else "бывш. $former")
        }
        if (distanceMeters != null) {
            parts.add(RadarFormatting.distance(distanceMeters, lang))
        }
        return if (parts.isEmpty()) null else parts.joinToString(" · ")
    }

    fun venueCaption(
        kind: Venue.Kind?,
        former: String?,
        distanceMeters: Double?,
        cngCaption: String? = null,
        subtitle: String? = null,
        includeKind: Boolean = true,
        isUz: Boolean,
        lang: String,
    ): String? {
        val parts = ArrayList<String>(4)
        if (!cngCaption.isNullOrBlank()) {
            parts.add(cngCaption)
        }
        if (includeKind && kind != null) {
            parts.add(VenueMeta.title(kind, isUz))
        } else if (!subtitle.isNullOrBlank()) {
            parts.add(subtitle)
        }
        if (!former.isNullOrBlank()) {
            parts.add(if (isUz) "sobiq $former" else "бывш. $former")
        }
        if (distanceMeters != null) {
            parts.add(RadarFormatting.distance(distanceMeters, lang))
        }
        return if (parts.isEmpty()) null else parts.joinToString(" · ")
    }
}

// ==================== Оффлайн/онлайн определение адреса (PlaceTitleResolver) ====================

internal data class AddressResolveResult(
    val title: String?,
    val book: AddressBook?,
    val bookKey: String,
)

internal object PlaceTitleResolver {
    const val OWN_ADDRESS_MAX_METERS = 60.0

    suspend fun loadAddressBook(context: Context, point: GeoPoint): AddressBook? = withContext(Dispatchers.IO) {
        val dir = File(context.applicationContext.noBackupFilesDir, "SearchBooks")
        if (!dir.isDirectory) return@withContext null
        val key = AddressBook.key(point)
        val file = File(dir, "road2_$key.json").takeIf { it.isFile }
            ?: File(dir, "tile_$key.json").takeIf { it.isFile }
            ?: return@withContext null
        runCatching { AddressBook.decode(file.readBytes()) }.getOrNull()
    }

    fun ownAddress(point: GeoPoint, book: AddressBook?): String? {
        val nearest = book?.nearest(point, OWN_ADDRESS_MAX_METERS) ?: return null
        return PlaceNameHelper.usable(nearest.title)
    }

    suspend fun resolveAddress(
        context: Context,
        searchIndexStore: SearchIndexStore,
        point: GeoPoint,
        isUz: Boolean,
        cachedBook: AddressBook? = null,
        cachedBookKey: String? = null,
    ): AddressResolveResult {
        val key = AddressBook.key(point)
        val book = if (key == cachedBookKey && cachedBook != null) {
            cachedBook
        } else {
            runCatching { searchIndexStore.ensureIndexFor(point) }
            loadAddressBook(context, point)
        }
        val own = ownAddress(point, book)
        if (own != null) {
            return AddressResolveResult(title = own, book = book, bookKey = key)
        }
        val geo = reverseGeocode(context, point, isUz)
        return AddressResolveResult(title = PlaceNameHelper.choose(null, geo), book = book, bookKey = key)
    }

    suspend fun reverseGeocode(
        context: Context,
        point: GeoPoint,
        isUz: Boolean,
    ): String? = withContext(Dispatchers.IO) {
        if (!Geocoder.isPresent()) return@withContext null
        val locale = if (isUz) Locale.Builder().setLanguage("uz").setRegion("UZ").build()
        else Locale.Builder().setLanguage("ru").setRegion("RU").build()
        val geocoder = Geocoder(context, locale)
        val list: List<android.location.Address> = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                suspendCancellableCoroutine { cont ->
                    geocoder.getFromLocation(point.lat, point.lon, 1) { res ->
                        if (cont.isActive) cont.resume(res)
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                geocoder.getFromLocation(point.lat, point.lon, 1).orEmpty()
            }
        } catch (_: Exception) {
            emptyList()
        }
        val first = list.firstOrNull() ?: return@withContext null
        PlaceNameHelper.geocoded(
            name = first.featureName,
            street = first.thoroughfare,
            house = first.subThoroughfare,
        ) ?: PlaceNameHelper.usable(first.subLocality)
            ?: PlaceNameHelper.usable(first.locality)
    }

    suspend fun geocodeUzbekistan(
        context: Context,
        query: String,
        near: GeoPoint,
        isUz: Boolean,
    ): List<SearchSelection> = withContext(Dispatchers.IO) {
        if (!Geocoder.isPresent()) return@withContext emptyList()
        val locale = if (isUz) Locale.Builder().setLanguage("uz").setRegion("UZ").build()
        else Locale.Builder().setLanguage("ru").setRegion("RU").build()
        val geocoder = Geocoder(context, locale)
        val raw: List<android.location.Address> = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                suspendCancellableCoroutine { cont ->
                    geocoder.getFromLocationName(
                        query,
                        8,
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
                    8,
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
            val title = PlaceNameHelper.geocoded(addr.featureName, addr.thoroughfare, addr.subThoroughfare)
                ?: PlaceNameHelper.usable(addr.getAddressLine(0))
                ?: return@mapNotNull null
            val sub = listOfNotNull(addr.locality, addr.subAdminArea, addr.adminArea)
                .mapNotNull { PlaceNameHelper.usable(it) }
                .distinct()
                .filterNot { it.equals(title, ignoreCase = true) }
                .joinToString(", ")
            SearchSelection(title = title, subtitle = sub, coordinate = pt)
        }.sortedBy { GeoMath.fastDistance(near, it.coordinate) }
    }

    fun isSamePlace(titleA: String, pointA: GeoPoint, titleB: String, pointB: GeoPoint): Boolean {
        val dist = GeoMath.fastDistance(pointA, pointB)
        if (dist > AppConfig.SEARCH_DUPLICATE_METERS) return false
        if (dist <= AppConfig.ADDRESS_DUPLICATE_METERS) return true
        val fa = SearchIndex.fold(titleA)
        val fb = SearchIndex.fold(titleB)
        if (fa == fb) return true
        if (fa.isEmpty() || fb.isEmpty()) return false
        val sim = SearchRank.jaroWinkler(fa.toByteArray(Charsets.UTF_8), fb.toByteArray(Charsets.UTF_8))
        return sim >= AppConfig.SEARCH_DUPLICATE_NAME_SIMILARITY
    }
}

internal suspend fun saveSlotPlace(
    settings: AppSettings,
    userStore: UserPlacesAndCarStore?,
    slot: PlaceSlot,
    title: String,
    subtitle: String,
    coordinate: GeoPoint,
): SavedPlace {
    val saved = SavedPlace(
        id = slot.name.lowercase(Locale.ROOT),
        name = title,
        subtitle = subtitle,
        lat = coordinate.lat,
        lon = coordinate.lon,
    )
    settings.setPlaceSlot(slot, saved)
    if (userStore != null) {
        val domainPlace = uz.radarmap.domain.SavedPlace(
            id = slot.name.lowercase(Locale.ROOT),
            title = title,
            subtitle = subtitle,
            lat = coordinate.lat,
            lon = coordinate.lon,
            kind = slot.name.lowercase(Locale.ROOT),
        )
        if (slot == PlaceSlot.HOME) userStore.setHome(domainPlace)
        else userStore.setWork(domainPlace)
    }
    return saved
}

internal suspend fun restoreSlotPlace(
    settings: AppSettings,
    userStore: UserPlacesAndCarStore?,
    slot: PlaceSlot,
    previous: SavedPlace?,
) {
    settings.setPlaceSlot(slot, previous)
    if (userStore != null) {
        if (previous == null) {
            if (slot == PlaceSlot.HOME) userStore.setHome(null)
            else userStore.setWork(null)
        } else {
            val dp = uz.radarmap.domain.SavedPlace(
                id = slot.name.lowercase(Locale.ROOT),
                title = previous.name,
                subtitle = previous.subtitle,
                lat = previous.lat,
                lon = previous.lon,
                kind = slot.name.lowercase(Locale.ROOT),
            )
            if (slot == PlaceSlot.HOME) userStore.setHome(dp)
            else userStore.setWork(dp)
        }
    }
}

internal suspend fun addFavoritePlace(
    settings: AppSettings,
    userStore: UserPlacesAndCarStore?,
    currentFavorites: List<SavedPlace>,
    title: String,
    subtitle: String,
    coordinate: GeoPoint,
): SavedPlace {
    val place = SavedPlace(
        id = UUID.randomUUID().toString(),
        name = title,
        subtitle = subtitle,
        lat = coordinate.lat,
        lon = coordinate.lon,
    )
    settings.setFavorites(listOf(place) + currentFavorites)
    userStore?.addOrUpdatePlace(
        uz.radarmap.domain.SavedPlace(
            id = place.id,
            title = title,
            subtitle = subtitle,
            lat = coordinate.lat,
            lon = coordinate.lon,
            kind = UserPlacesAndCarStore.KIND_FAVORITE,
        ),
    )
    return place
}

internal suspend fun removeFavoritePlace(
    settings: AppSettings,
    userStore: UserPlacesAndCarStore?,
    currentFavorites: List<SavedPlace>,
    placeId: String,
) {
    settings.setFavorites(currentFavorites.filterNot { it.id == placeId })
    userStore?.removePlace(placeId)
}

// ==================== Единые UI-компоненты Поиска и «Моих мест» (Stage 3) ====================

/**
 * Строка места 1:1 с `PlaceRow` (`s34-1210/PlaceRows.swift`):
 * - Значок (`icon` + `iconTone`) — ТОЛЬКО там, где он различает объекты (Дом, Работа, вид заведения);
 *   у недавних и обычных адресов `icon = null` (без значков, без часов, без синих стрелок!).
 * - Заголовок `15sp SemiBold` (`textPrimary`), подпись `15sp Regular` (`textSecondary`).
 * - Касание строки — сразу маршрут (или заезд по пути / выбор точки), долгое нажатие — меню.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PlaceRow(
    title: String,
    caption: String? = null,
    icon: String? = null,
    iconTint: Color? = null,
    iconTone: IconTone? = null,
    trailingValue: String? = null,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    contextMenu: (@Composable (dismiss: () -> Unit) -> Unit)? = null,
) {
    val colors = LocalRadarColors.current
    var menuOpen by remember { mutableStateOf(false) }

    Box(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = RadarRadius.controlSize),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = RadarRadius.controlSize)
                    .then(
                        if (onClick != null || contextMenu != null) {
                            Modifier.combinedClickable(
                                role = Role.Button,
                                onClick = { onClick?.invoke() },
                                onLongClick = if (contextMenu != null) ({ menuOpen = true }) else null,
                            )
                        } else {
                            Modifier
                        },
                    )
                    .padding(
                        start = RowMetrics.horizontal,
                        end = if (trailing == null) RowMetrics.horizontal else RadarSpace.gap,
                        top = RowMetrics.vertical,
                        bottom = RowMetrics.vertical,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RowMetrics.gap),
            ) {
                if (icon != null) {
                    IconBadge(
                        icon = icon,
                        tint = iconTint ?: colors.textSecondary,
                        size = RowMetrics.badge,
                        tone = iconTone,
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                ) {
                    Text(
                        text = title,
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!caption.isNullOrBlank()) {
                        Text(
                            text = caption,
                            style = RadarTypography.body,
                            color = colors.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (!trailingValue.isNullOrBlank()) {
                    Text(
                        text = trailingValue,
                        style = RadarTypography.body,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailing != null) {
                Box(modifier = Modifier.padding(end = RadarSpace.gap)) {
                    trailing()
                }
            }
        }

        if (contextMenu != null) {
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                containerColor = colors.surface,
            ) {
                contextMenu { menuOpen = false }
            }
        }
    }
}

/**
 * Пункты контекстного меню строки места по долгому нажатию (1:1 с `PlaceActions.menu`):
 * при активном маршруте — «Новая цель вместо текущей», всегда — «Показать на карте».
 */
@Composable
internal fun PlaceRouteContextMenuItems(
    hasActiveRoute: Boolean,
    isUz: Boolean,
    onShowOnMap: () -> Unit,
    onReplaceDestination: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val colors = LocalRadarColors.current
    if (hasActiveRoute && onReplaceDestination != null) {
        DropdownMenuItem(
            text = {
                Text(
                    text = if (isUz) "Joriy o‘rniga yangi manzil" else "Новая цель вместо текущей",
                    style = RadarTypography.body,
                    color = colors.textPrimary,
                )
            },
            leadingIcon = {
                RadarUiIcon(name = "routeOverview", tint = colors.textSecondary, size = 18.dp)
            },
            onClick = {
                onDismiss()
                onReplaceDestination()
            },
        )
    }
    DropdownMenuItem(
        text = {
            Text(
                text = if (isUz) "Xaritada ko‘rsatish" else "Показать на карте",
                style = RadarTypography.body,
                color = colors.textPrimary,
            )
        },
        leadingIcon = {
            RadarUiIcon(name = "map", tint = colors.textSecondary, size = 18.dp)
        },
        onClick = {
            onDismiss()
            onShowOnMap()
        },
    )
}

/**
 * Строка-действие списка 1:1 с `PlaceActionRow` (`PlaceRows.swift`):
 * «Здесь, где я сейчас», «Выбрать на карте ›», «Добавить место», «Искать дальше».
 */
@Composable
internal fun PlaceActionRow(
    icon: String,
    title: String,
    caption: String? = null,
    iconTint: Color? = null,
    iconTone: IconTone = IconTone.NEUTRAL,
    showChevron: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    RowItem(
        title = title,
        subtitle = caption,
        icon = icon,
        iconTint = iconTint ?: colors.textSecondary,
        iconTone = iconTone,
        showChevron = showChevron,
        onClick = onClick,
        modifier = modifier,
    )
}

/**
 * Тост отмены сохранения/удаления 1:1 с `PlaceUndoToast` (`s34-1210/PlaceRows.swift`).
 */
internal data class PlaceUndoState(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val onUndo: () -> Unit,
)

@Composable
internal fun PlaceUndoToast(
    state: PlaceUndoState,
    isUz: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    LaunchedEffect(state.id) {
        delay(4_500L)
        onDismiss()
    }
    MapSurface(
        modifier = modifier
            .fillMaxWidth()
            .imePadding(),
        cornerRadius = RadarRadius.cornerPanel,
        contentPadding = PaddingValues(
            start = RadarSpace.edge,
            end = RadarSpace.gap,
            top = RadarSpace.gap,
            bottom = RadarSpace.gap,
        ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
        ) {
            Text(
                text = state.text,
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            PillButton(
                text = if (isUz) "Bekor qilish" else "Отменить",
                style = PillButtonStyle.ACCENT,
                onClick = {
                    state.onUndo()
                    onDismiss()
                },
            )
        }
    }
}
