package uz.radarmap.designsystem

import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.Venue
import java.util.Locale

/**
 * Классификация недавней цели и фильтр показа в поиске (1:1 с `RecentPlaceLook.swift` и `IconTone.swift`):
 * - Дом и Работа — по координатам в радиусе [SLOT_RADIUS_METERS] (150 м);
 * - Заведение — по слову вида в названии (метан и пропан проверяются раньше бензина);
 * - Точка без имени / координаты — [Point], остальное — [Address] (оба с [IconTone.NEUTRAL]).
 * - [isShown] скрывает недавние, совпадающие с Домом, Работой, Избранным или текущим местом.
 */
sealed class RecentPlaceLook {
    data object Home : RecentPlaceLook()
    data object Work : RecentPlaceLook()
    data class VenueMatch(val kind: Venue.Kind) : RecentPlaceLook()
    data object Point : RecentPlaceLook()
    data object Address : RecentPlaceLook()

    /** Смысловой тон плитки (1:1 с `extension RecentPlaceLook { var tone: IconTone }`). */
    val tone: IconTone
        get() = when (this) {
            Home -> IconTone.BLUE
            Work -> IconTone.AMBER
            is VenueMatch -> IconTone.ofVenueKind(kind)
            Point, Address -> IconTone.NEUTRAL
        }

    /** Ключ иконки для [RadarUiIcon] / `IconPaths`. */
    val icon: String
        get() = when (this) {
            Home -> "home"
            Work -> "work"
            is VenueMatch -> venueIcon(kind)
            Point, Address -> "pin"
        }

    companion object {
        /** Дальше этого от Дома/Работы/Избранного/текущей точки цель считается отдельной. */
        const val SLOT_RADIUS_METERS: Double = 150.0

        private val COORDINATE_REGEX = Regex("""^\s*-?\d{1,3}[.,]\d+\s*[,;]\s*-?\d{1,3}[.,]\d+\s*$""")
        private val NON_LETTER_REGEX = Regex("""[^\p{L}]+""")

        /** Проверка заглушки имени (пусто, сырые координаты, «Точка на карте» / «Xaritadagi nuqta»). */
        fun isPlaceholder(title: String?): Boolean {
            val trimmed = title?.trim() ?: return true
            if (trimmed.isEmpty() || COORDINATE_REGEX.matches(trimmed)) return true
            return trimmed == "Точка на карте" || trimmed == "Xaritadagi nuqta"
        }

        /** Классификация недавней цели по названию и координатам. */
        fun classify(
            title: String,
            lat: Double,
            lon: Double,
            home: GeoPoint? = null,
            work: GeoPoint? = null,
        ): RecentPlaceLook {
            if (home != null && GeoMath.fastDistance(lat, lon, home.lat, home.lon) <= SLOT_RADIUS_METERS) {
                return Home
            }
            if (work != null && GeoMath.fastDistance(lat, lon, work.lat, work.lon) <= SLOT_RADIUS_METERS) {
                return Work
            }
            if (isPlaceholder(title)) {
                return Point
            }
            venueKind(title)?.let { return VenueMatch(it) }
            return Address
        }

        /**
         * Показывать ли недавнюю цель в поиске (`docs/design_language.md`, §4.5):
         * исключает Дом, Работу, Избранное и текущую позицию в радиусе [SLOT_RADIUS_METERS].
         */
        fun isShown(
            lat: Double,
            lon: Double,
            home: GeoPoint? = null,
            work: GeoPoint? = null,
            saved: List<GeoPoint> = emptyList(),
            here: GeoPoint? = null,
        ): Boolean {
            val excluded = buildList {
                home?.let(::add)
                work?.let(::add)
                here?.let(::add)
                addAll(saved)
            }
            return excluded.none { pt ->
                GeoMath.fastDistance(lat, lon, pt.lat, pt.lon) <= SLOT_RADIUS_METERS
            }
        }

        /**
         * Вид заведения по слову названия: метан и пропан раньше бензина;
         * `PLACE` и `METRO` не угадываются по обычным адресам.
         */
        fun venueKind(title: String): Venue.Kind? {
            val tokens = title.lowercase(Locale.ROOT)
                .split(NON_LETTER_REGEX)
                .filter { it.length >= 2 }
            if (tokens.isEmpty()) return null

            val orderedKinds = listOf(Venue.Kind.CNG, Venue.Kind.LPG) +
                Venue.Kind.entries.filter {
                    it != Venue.Kind.CNG &&
                        it != Venue.Kind.LPG &&
                        it != Venue.Kind.PLACE &&
                        it != Venue.Kind.METRO
                }

            for (kind in orderedKinds) {
                for (rawWord in kind.searchWords) {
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

        /** Ключ иконки для [Venue.Kind] в `RadarUiIcon` / `IconPaths`. */
        fun venueIcon(kind: Venue.Kind): String = when (kind) {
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
}
