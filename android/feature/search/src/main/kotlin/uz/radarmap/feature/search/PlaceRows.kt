package uz.radarmap.feature.search

import android.content.Context
import android.location.Geocoder
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RowDivider
import uz.radarmap.designsystem.RowItem
import uz.radarmap.domain.Address
import uz.radarmap.domain.AddressBook
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.CngStationDto
import uz.radarmap.domain.CommuteStats
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.SearchIndex
import uz.radarmap.domain.SearchRank
import uz.radarmap.domain.TripRecord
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

internal fun slotRouteLabel(slot: PlaceSlot, isUz: Boolean): String = when (slot) {
    PlaceSlot.HOME -> if (isUz) "Uyga marshrut" else "Маршрут домой"
    PlaceSlot.WORK -> if (isUz) "Ishga marshrut" else "Маршрут на работу"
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
        // Если имя совпадает только с номером дома, собираем «улица, дом»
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
 * Классификация значка и тона недавней цели (1:1 с `RecentPlaceLook.swift` + стиль D):
 * 1. В пределах 150 м от сохранённого Дома -> `"home"` + [IconTone.ROUTE].
 * 2. В пределах 150 м от сохранённой Работы -> `"work"` + [IconTone.MONEY].
 * 3. Безымянная точка («Точка на карте» / пусто / координаты) -> `"pin"` + [IconTone.SYSTEM].
 * 4. Ключевое слово категории (метан/CNG -> `MAP` и пропан/LPG -> `MONEY` РАНЬШЕ бензина/АЗС -> `ROUTE`;
 *    зарядка/EV -> `TRIP`; кафе/еда/рынок/банкомат -> `MONEY`; аптека/больница -> `TRIP`;
 *    парковка/метро/аэропорт/отель -> `ROUTE`).
 * 5. Обычный адрес -> `"pin"` + [IconTone.ROUTE].
 */
internal sealed class RecentPlaceLook {
    data object Home : RecentPlaceLook()
    data object Work : RecentPlaceLook()
    data class VenueMatch(val kind: Venue.Kind) : RecentPlaceLook()
    data object Point : RecentPlaceLook()
    data object Address : RecentPlaceLook()

    val icon: String
        get() = when (this) {
            Home -> "home"
            Work -> "work"
            is VenueMatch -> VenueMeta.icon(kind)
            Point -> "pin"
            Address -> "pin"
        }

    val tone: IconTone
        get() = when (this) {
            Home -> IconTone.ROUTE
            Work -> IconTone.MONEY
            is VenueMatch -> IconTone.ofVenueKind(kind)
            Point -> IconTone.SYSTEM
            Address -> IconTone.ROUTE
        }

    companion object {
        const val SLOT_RADIUS_METERS = 150.0
        private val NON_LETTER_REGEX = Regex("[^\\p{L}]+")

        fun classify(
            title: String,
            lat: Double,
            lon: Double,
            home: GeoPoint?,
            work: GeoPoint?,
            isUz: Boolean,
        ): RecentPlaceLook {
            if (home != null && GeoMath.fastDistance(lat, lon, home.lat, home.lon) <= SLOT_RADIUS_METERS) {
                return Home
            }
            if (work != null && GeoMath.fastDistance(lat, lon, work.lat, work.lon) <= SLOT_RADIUS_METERS) {
                return Work
            }
            if (PlaceNameHelper.isPlaceholder(title, isUz)) {
                return Point
            }
            venueKind(title)?.let { return VenueMatch(it) }
            return Address
        }

        fun venueKind(title: String): Venue.Kind? {
            val tokens = title.lowercase(Locale.ROOT)
                .split(NON_LETTER_REGEX)
                .filter { it.length >= 2 }
            if (tokens.isEmpty()) return null

            // Метан (CNG) и пропан (LPG) всегда проверяются РАНЬШЕ бензина (FUEL)
            val orderedKinds = listOf(Venue.Kind.CNG, Venue.Kind.LPG) +
                Venue.Kind.entries.filter {
                    it != Venue.Kind.CNG && it != Venue.Kind.LPG && it != Venue.Kind.PLACE
                }

            for (kind in orderedKinds) {
                if (kind == Venue.Kind.CHARGING && tokens.any { it == "ev" }) {
                    return Venue.Kind.CHARGING
                }
                val words = kind.searchWords + extraKeywords(kind)
                for (rawWord in words) {
                    val word = rawWord.lowercase(Locale.ROOT)
                    if (word.length < 3) continue
                    val byPrefix = kind.matchesPrefix && word.length >= 4
                    if (tokens.any { tok -> tok == word || (byPrefix && tok.startsWith(word)) }) {
                        return kind
                    }
                }
            }
            return null
        }

        private fun extraKeywords(kind: Venue.Kind): List<String> = when (kind) {
            Venue.Kind.CNG -> listOf("cng", "метан", "metan", "агнкс", "agnks")
            Venue.Kind.LPG -> listOf("lpg", "пропан", "propan", "агзс", "agzs")
            Venue.Kind.FUEL -> listOf("азс", "бензин", "benzin", "petrol", "fuel", "заправка", "ayoksh", "ayoqsh")
            Venue.Kind.CHARGING -> listOf("зарядка", "заряд", "zaryadka", "quvvatlash", "charging", "электро")
            Venue.Kind.FOOD -> listOf("кафе", "cafe", "ресторан", "restoran", "еда", "ovqat", "oshxona", "столовая", "чайхана", "choyxona", "кофе", "coffee")
            Venue.Kind.MARKET -> listOf("рынок", "базар", "bozor", "market")
            Venue.Kind.ATM -> listOf("банкомат", "bankomat", "atm")
            Venue.Kind.PHARMACY -> listOf("аптека", "dorixona", "pharmacy")
            Venue.Kind.HOSPITAL -> listOf("больница", "клиника", "shifoxona", "klinika", "hospital")
            Venue.Kind.PARKING -> listOf("парковка", "стоянка", "parkovka", "parking")
            Venue.Kind.METRO -> listOf("метро", "metro")
            Venue.Kind.AIRPORT -> listOf("аэропорт", "aeroport", "airport")
            Venue.Kind.HOTEL -> listOf("отель", "гостиница", "mehmonxona", "hotel")
            else -> emptyList()
        }
    }
}

/**
 * Ранжирование и подписи метановых станций 1:1 с `CngRules` (`CngStatus.swift`).
 * Статус и свежесть форматируются прямо в единую подпись `12sp textTertiary` через ` · `.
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
        val status = st.status
        return when (status) {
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
 * «Категория · бывш. Хамза · 1,2 км» (дистанция всегда ВНУТРИ подписи, НЕ в правой колонке).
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

// ==================== Общие UI-компоненты Поиска и «Моих мест» (31D) ====================

/**
 * Компактное поле поиска 1:1 с iOS `.searchable`:
 * `RoundedCornerShape(12.dp)`, заливка `colors.quietFill`, БЕЗ тяжёлой рамки Material `OutlinedTextField`,
 * иконка `search` слева, компактная кнопка очистки `xmark` справа.
 */
@Composable
internal fun CompactSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    onSearchAction: () -> Unit = {},
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 40.dp)
            .clip(RoundedCornerShape(RadarRadius.small))
            .background(colors.quietFill)
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadarUiIcon(name = "search", tint = colors.textSecondary, size = 16.dp)
        Box(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 6.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = RadarTypography.body,
                    color = colors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = RadarTypography.body.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearchAction() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button) { onValueChange("") },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(colors.textTertiary.copy(alpha = 0.28f)),
                    contentAlignment = Alignment.Center,
                ) {
                    RadarUiIcon(
                        name = "xmark",
                        tint = colors.surface,
                        size = 10.dp,
                        strokeScale = 1.4f,
                    )
                }
            }
        } else {
            Spacer(Modifier.width(8.dp))
        }
    }
}

/**
 * Стрелка «Маршрут сюда» 1:1 с `RouteArrowButton` (`PlaceRows.swift`):
 * иконка `routeArrow` `24.dp` цветом `colors.accent` в области нажатия `44×44.dp`.
 */
@Composable
internal fun RouteArrowButton(
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Box(
        modifier = modifier
            .size(RadarRadius.controlSize)
            .clip(CircleShape)
            .semantics { this.contentDescription = contentDescription }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        RadarUiIcon(
            name = "routeArrow",
            tint = colors.accent,
            size = 24.dp,
        )
    }
}

/**
 * Кнопка маршрута у строки места:
 * без активного маршрута — мгновенно строит маршрут (`RouteArrowButton`);
 * при активном маршруте и наличии `onAddStop` — открывает меню «Заехать по пути» / «Новая цель».
 */
@Composable
internal fun RouteActionControl(
    hasActiveRoute: Boolean,
    onRoute: (() -> Unit)?,
    onAddStop: (() -> Unit)?,
    isUz: Boolean,
    routeLabel: String = if (isUz) "Shu yerga marshrut" else "Маршрут сюда",
) {
    val colors = LocalRadarColors.current
    if (hasActiveRoute && onAddStop != null) {
        var menuOpen by remember { mutableStateOf(false) }
        Box {
            RouteArrowButton(
                onClick = { menuOpen = true },
                contentDescription = if (isUz) "Yo‘l-yo‘lakay kirish yoki yangi manzil" else "Заехать по пути или новая цель",
            )
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                containerColor = colors.surface,
            ) {
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (isUz) "Yo‘l-yo‘lakay kirish" else "Заехать по пути",
                            style = RadarTypography.body,
                            color = colors.textPrimary,
                        )
                    },
                    leadingIcon = {
                        RadarUiIcon(name = "plus", tint = colors.accent, size = 18.dp)
                    },
                    onClick = {
                        menuOpen = false
                        onAddStop()
                    },
                )
                if (onRoute != null) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (isUz) "Yangi manzil" else "Новая цель",
                                style = RadarTypography.body,
                                color = colors.textPrimary,
                            )
                        },
                        leadingIcon = {
                            RadarUiIcon(name = "routeArrow", tint = colors.textSecondary, size = 18.dp)
                        },
                        onClick = {
                            menuOpen = false
                            onRoute()
                        },
                    )
                }
            }
        }
    } else if (onRoute != null) {
        RouteArrowButton(onClick = onRoute, contentDescription = routeLabel)
    }
}

/**
 * Виртуализированная строка сгруппированной карточки для `LazyColumn.itemsIndexed`:
 * - первая строка — скругление сверху `14.dp`,
 * - средние строки — `0.dp`,
 * - последняя — снизу `14.dp`,
 * - одиночная — все `14.dp`,
 * + тонкий разделитель `RowDivider` между строками.
 */
@Composable
internal fun GroupedCardRow(
    isFirst: Boolean,
    isLast: Boolean,
    modifier: Modifier = Modifier,
    dividerInsetStart: Dp = 58.dp,
    content: @Composable () -> Unit,
) {
    val colors = LocalRadarColors.current
    val top = if (isFirst) 14.dp else 0.dp
    val bottom = if (isLast) 14.dp else 0.dp
    val shape = RoundedCornerShape(
        topStart = top,
        topEnd = top,
        bottomStart = bottom,
        bottomEnd = bottom,
    )
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface),
    ) {
        content()
        if (!isLast) {
            RowDivider(insetStart = dividerInsetStart)
        }
    }
}

/**
 * Строка места 1:1 с `PlaceRow` (`PlaceRows.swift`):
 * `IconBadge(30.dp)` + заголовок `15sp SemiBold` + единая middot-подпись `12sp textTertiary`
 * (дистанция ВНУТРИ подписи!) + правый контрол (`RouteArrowButton`, «Заехать» и т.д.).
 */
@Composable
internal fun PlaceRow(
    icon: String,
    title: String,
    caption: String? = null,
    iconTint: Color? = null,
    iconTone: IconTone? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 56.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(
                    start = 16.dp,
                    end = if (trailing == null) 16.dp else 4.dp,
                    top = 10.dp,
                    bottom = 10.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            IconBadge(
                icon = icon,
                tint = iconTint ?: colors.textSecondary,
                size = 30.dp,
                tone = iconTone,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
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
                        style = RadarTypography.caption,
                        color = colors.textTertiary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (trailing != null) {
            Box(modifier = Modifier.padding(end = 6.dp)) {
                trailing()
            }
        }
    }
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
    iconTone: IconTone? = null,
    showChevron: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    RowItem(
        title = title,
        subtitle = caption,
        icon = icon,
        iconTint = iconTint ?: colors.accent,
        iconTone = iconTone,
        showChevron = showChevron,
        onClick = onClick,
        modifier = modifier,
    )
}

/**
 * Плитка Дома или Работы 1:1 с `PlaceSlotTile` (`PlaceRows.swift`, стиль D):
 * - `RoundedCornerShape(16.dp)`, `colors.surface`, тонкая обводка `1.dp edgePanel`, НОЛЬ тени.
 * - Слева от заголовка — `30.dp` `IconBadge` (`8.dp` зазор, `12.dp` ведущий отступ):
 *   Дом = `IconTone.ROUTE`, Работа = `IconTone.MONEY`; если не задано — тихий круг (`textTertiary`, `tone = null`).
 * - `minHeight = 104.dp`, `padding(start = 12.dp / 14.dp, end = 4.dp, bottom = 12.dp)`.
 * - Пустая: «задать» (`15sp SemiBold colors.accent`).
 * - Заданная: подписи `12sp Regular textSecondary` до 2 строк + `…` вверху справа + `RouteArrowButton` внизу справа.
 */
@Composable
internal fun PlaceSlotTile(
    title: String,
    isEmpty: Boolean,
    lines: List<String>,
    isUz: Boolean,
    routeLabel: String,
    onOpen: () -> Unit,
    onRoute: (() -> Unit)?,
    onChange: () -> Unit,
    onDelete: (() -> Unit)?,
    modifier: Modifier = Modifier,
    icon: String? = null,
    tone: IconTone = IconTone.SYSTEM,
) {
    val colors = LocalRadarColors.current
    val shape = RoundedCornerShape(RadarRadius.medium)
    val hasMenu = !isEmpty
    var menuOpen by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier.defaultMinSize(minHeight = 104.dp),
        shape = shape,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.edgePanel),
    ) {
        Box(modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 104.dp)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 104.dp)
                    .clickable(role = Role.Button, onClick = onOpen)
                    .padding(start = if (icon == null) 14.dp else 12.dp, end = 4.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = RadarRadius.controlSize)
                        .padding(end = if (hasMenu) 36.dp else 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (icon != null) {
                        IconBadge(
                            icon = icon,
                            tint = if (isEmpty) colors.textTertiary else colors.textSecondary,
                            size = 30.dp,
                            tone = if (isEmpty) null else tone,
                        )
                    }
                    Text(
                        text = title,
                        style = RadarTypography.headline,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (isEmpty) {
                    Text(
                        text = if (isUz) "belgilash" else "задать",
                        style = RadarTypography.bodyMedium,
                        color = colors.accent,
                        maxLines = 1,
                    )
                } else {
                    val trailingPad = if (onRoute != null) 38.dp else 10.dp
                    lines.forEach { line ->
                        Text(
                            text = line,
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(end = trailingPad),
                        )
                    }
                }
            }

            if (hasMenu) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(2.dp),
                ) {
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
                                    text = if (isUz) "O‘zgartirish" else "Изменить",
                                    style = RadarTypography.body,
                                    color = colors.textPrimary,
                                )
                            },
                            leadingIcon = {
                                RadarUiIcon(name = "pencil", tint = colors.textSecondary, size = 16.dp)
                            },
                            onClick = {
                                menuOpen = false
                                onChange()
                            },
                        )
                        if (onDelete != null) {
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
                                    menuOpen = false
                                    onDelete()
                                },
                            )
                        }
                    }
                }
            }

            if (!isEmpty && onRoute != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(2.dp),
                ) {
                    RouteArrowButton(
                        onClick = onRoute,
                        contentDescription = routeLabel,
                    )
                }
            }
        }
    }
}

/**
 * 2-колоночный ряд плиток Дом и Работа (прямо на `colors.background`, `spacing = 8.dp`).
 */
@Composable
internal fun PlaceSlotRow(
    homePlace: SavedPlace?,
    workPlace: SavedPlace?,
    tripHistory: List<TripRecord>,
    isUz: Boolean,
    lang: String,
    onShow: (SearchSelection) -> Unit,
    onRoute: (SearchSelection) -> Unit,
    onAssignSlot: (PlaceSlot) -> Unit,
    onDeleteSlot: (PlaceSlot, SavedPlace) -> Unit,
    modifier: Modifier = Modifier,
) {
    val homePoint = homePlace?.coordinate
    val workPoint = workPlace?.coordinate
    val commuteToHome = remember(tripHistory, homePoint, workPoint) {
        if (homePoint != null && workPoint != null && tripHistory.isNotEmpty()) {
            CommuteStats.summarize(tripHistory, homePoint, workPoint, toWork = false)
        } else null
    }
    val commuteToWork = remember(tripHistory, homePoint, workPoint) {
        if (homePoint != null && workPoint != null && tripHistory.isNotEmpty()) {
            CommuteStats.summarize(tripHistory, homePoint, workPoint, toWork = true)
        } else null
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        for (slot in listOf(PlaceSlot.HOME, PlaceSlot.WORK)) {
            val place = if (slot == PlaceSlot.HOME) homePlace else workPlace
            val commute = if (slot == PlaceSlot.HOME) commuteToHome else commuteToWork
            val title = slotName(slot, isUz)
            val slotIcon = if (slot == PlaceSlot.HOME) "home" else "work"
            val slotTone = if (slot == PlaceSlot.HOME) IconTone.ROUTE else IconTone.MONEY
            if (place != null) {
                val lines = buildList {
                    if (commute != null) {
                        val dur = RadarFormatting.duration(commute.medianSeconds, lang)
                        add(if (isUz) "odatda $dur" else "обычно $dur")
                    }
                    val addrLine = if (
                        (place.name == "Дом" || place.name == "Uy" || place.name == "Работа" || place.name == "Ish") &&
                        place.subtitle.isNotBlank()
                    ) {
                        PlaceNameHelper.shown(place.subtitle, isUz)
                    } else {
                        PlaceNameHelper.shown(place.name, isUz)
                    }
                    add(addrLine)
                }
                val sel = SearchSelection(
                    title = title,
                    subtitle = PlaceNameHelper.shown(place.name, isUz),
                    coordinate = place.coordinate,
                )
                PlaceSlotTile(
                    title = title,
                    icon = slotIcon,
                    tone = slotTone,
                    isEmpty = false,
                    lines = lines,
                    isUz = isUz,
                    routeLabel = slotRouteLabel(slot, isUz),
                    onOpen = { onShow(sel) },
                    onRoute = { onRoute(sel) },
                    onChange = { onAssignSlot(slot) },
                    onDelete = { onDeleteSlot(slot, place) },
                    modifier = Modifier.weight(1f),
                )
            } else {
                PlaceSlotTile(
                    title = title,
                    icon = slotIcon,
                    tone = slotTone,
                    isEmpty = true,
                    lines = emptyList(),
                    isUz = isUz,
                    routeLabel = slotRouteLabel(slot, isUz),
                    onOpen = { onAssignSlot(slot) },
                    onRoute = null,
                    onChange = { onAssignSlot(slot) },
                    onDelete = null,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/**
 * Тост отмены сохранения/удаления 1:1 с `PlaceUndoToast` (`PlaceRows.swift`).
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
        cornerRadius = RadarRadius.medium,
        contentPadding = PaddingValues(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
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
