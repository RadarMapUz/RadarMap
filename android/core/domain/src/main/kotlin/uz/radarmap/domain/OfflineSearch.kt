package uz.radarmap.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

// --- Адреса и улицы (_a / _u) ---

data class Address(
    val street: String,
    val house: String,
    val point: GeoPoint,
) {
    val title: String get() = if (house.isEmpty()) street else "$street, $house"
    val id: String get() = String.format(Locale.US, "%s|%.5f|%.5f", title, point.lat, point.lon)
    val isStreet: Boolean get() = house.isEmpty()
    val isCrossing: Boolean get() = house.isEmpty() && street.contains(AddressBook.CROSSING_SEPARATOR)
}

class AddressBook private constructor(
    val addresses: List<Address>,
    val streets: List<Street>,
) {
    enum class StreetKind { HOUSES, ROAD, CROSSING }

    data class Street(
        val name: String,
        val tokens: List<String>,
        val housesStart: Int,
        val housesEndExclusive: Int,
        val houseKeys: List<String>,
        val aliases: List<String> = emptyList(),
        val oldNames: List<String> = emptyList(),
        val kind: StreetKind = StreetKind.HOUSES,
        val roadClass: Int? = null,
    ) {
        val houseCount: Int get() = housesEndExclusive - housesStart
    }

    data class Extra(
        val street: Street,
        val point: GeoPoint,
    )

    fun adding(extras: List<Extra>): AddressBook {
        if (extras.isEmpty()) return this
        val newAddresses = ArrayList<Address>(addresses.size + extras.size).apply { addAll(addresses) }
        val newStreets = ArrayList<Street>(streets.size + extras.size).apply { addAll(streets) }
        for (ex in extras) {
            val idx = newAddresses.size
            newAddresses.add(Address(ex.street.name, "", ex.point))
            newStreets.add(ex.street.copy(housesStart = idx, housesEndExclusive = idx + 1, houseKeys = listOf("")))
        }
        return AddressBook(newAddresses, newStreets)
    }

    /** Ближайший дом к точке под булавкой «Выбрать на карте». */
    fun nearest(to: GeoPoint, withinMeters: Double): Address? {
        var best: Address? = null
        var bestDist = withinMeters
        for (addr in addresses) {
            if (addr.house.isEmpty()) continue
            val d = GeoMath.fastDistance(to, addr.point)
            if (d < bestDist) {
                best = addr
                bestDist = d
            }
        }
        return best
    }

    companion object {
        const val CELL_DEGREES = 0.5
        const val CROSSING_SEPARATOR = " × "

        private val APOSTROPHES = setOf('\'', '\u2018', '\u2019', '\u02BB', '\u02BC', '`', '\u00B4', '\u02B9')
        private val CYRILLIC = mapOf(
            'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "yo",
            'ж' to "j", 'з' to "z", 'и' to "i", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m",
            'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u",
            'ф' to "f", 'х' to "h", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "sh",
            'ъ' to "", 'ы' to "i", 'ь' to "", 'э' to "e", 'ю' to "yu", 'я' to "ya",
            'ў' to "u", 'қ' to "k", 'ғ' to "g", 'ҳ' to "h", 'ә' to "a",
        )

        val NOISE = setOf(
            "ulitsa", "ul", "kachasi", "kacha", "kuchasi", "kucha", "street", "st",
            "praezd", "pereulak", "per", "shasse", "tupik", "massiv", "mahalla",
            "mfy", "tar", "yuli", "yali", "dam", "tashkent",
            "praspekt", "pr", "shah",
        )

        fun key(point: GeoPoint): String {
            val row = floor((point.lat + 90.0) / CELL_DEGREES).toInt()
            val col = floor((point.lon + 180.0) / CELL_DEGREES).toInt()
            return "${row}_${col}_a"
        }

        fun streetsKey(point: GeoPoint): String {
            val row = floor((point.lat + 90.0) / CELL_DEGREES).toInt()
            val col = floor((point.lon + 180.0) / CELL_DEGREES).toInt()
            return "${row}_${col}_u"
        }

        fun create(addresses: List<Address>, names: Map<String, Pair<List<String>, List<String>>> = emptyMap()): AddressBook {
            val streets = ArrayList<Street>()
            var start = 0
            while (start < addresses.size) {
                val name = addresses[start].street
                var end = start + 1
                while (end < addresses.size && addresses[end].street == name) end++
                val meta = names[name]
                streets.add(
                    Street(
                        name = name,
                        tokens = streetTokens(name),
                        housesStart = start,
                        housesEndExclusive = end,
                        houseKeys = (start until end).map { houseKey(addresses[it].house) },
                        aliases = meta?.first.orEmpty(),
                        oldNames = meta?.second.orEmpty(),
                    ),
                )
                start = end
            }
            return AddressBook(addresses, streets)
        }

        fun fold(text: String, uzbekU: Boolean = true): String {
            val out = StringBuilder(text.length)
            var prev: Char? = null
            for (ch in text.lowercase(Locale.ROOT)) {
                if (ch in APOSTROPHES) {
                    if (prev == 'o' && uzbekU && out.isNotEmpty()) {
                        out.setCharAt(out.length - 1, 'u')
                    }
                    prev = null
                    continue
                }
                val lat = CYRILLIC[ch]
                if (lat != null) out.append(lat) else out.append(ch)
                prev = ch
            }
            val step = out.toString().replace("zh", "j")
            val loose = StringBuilder(step.length)
            for (ch in step) {
                when (ch) {
                    'q' -> loose.append('k')
                    'x' -> loose.append('h')
                    'w' -> loose.append('v')
                    'o' -> loose.append('a')
                    else -> if (ch.isLetterOrDigit()) loose.append(ch) else loose.append(' ')
                }
            }
            return loose.toString().split(' ').filter { it.isNotEmpty() }.joinToString(" ") { word ->
                if (word.length > 3 && word.endsWith("iy")) word.dropLast(1) else word
            }
        }

        fun houseKey(text: String): String {
            val out = StringBuilder(text.length)
            for (ch in text.lowercase(Locale.ROOT)) {
                when {
                    ch.isDigit() -> out.append(ch)
                    ch == '/' || ch == '-' -> out.append('/')
                    CYRILLIC[ch]?.length == 1 -> out.append(CYRILLIC[ch])
                    ch.isLetter() -> out.append(ch)
                }
            }
            return out.toString()
        }

        fun tokens(text: String, uzbekU: Boolean = true): List<String> =
            fold(text, uzbekU).split(' ').filter { it.isNotEmpty() && it !in NOISE }

        fun streetTokens(name: String): List<String> {
            val seen = LinkedHashSet<String>()
            seen.addAll(tokens(name, true))
            seen.addAll(tokens(name, false))
            return seen.toList()
        }

        fun decode(data: ByteArray): AddressBook? {
            val root = try {
                Json.parseToJsonElement(data.toString(Charsets.UTF_8)) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: return null
            val streetsArr = root["streets"] as? JsonArray ?: return null
            val out = ArrayList<Address>()
            val names = HashMap<String, Pair<List<String>, List<String>>>()
            for (el in streetsArr) {
                val obj = el as? JsonObject ?: continue
                val name = (obj["n"] as? JsonPrimitive)?.contentOrNull ?: continue
                val housesArr = obj["h"] as? JsonArray ?: continue
                val flat = obj["p"] as? JsonArray ?: continue
                val aliases = (obj["a"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                val old = (obj["o"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                if (aliases.isNotEmpty() || old.isNotEmpty()) names[name] = aliases to old
                if (flat.size != housesArr.size * 2) continue
                var lat = 0
                var lon = 0
                for (i in 0 until housesArr.size) {
                    val h = (housesArr[i] as? JsonPrimitive)?.contentOrNull ?: continue
                    val pLat = (flat[i * 2] as? JsonPrimitive)?.intOrNull ?: break
                    val pLon = (flat[i * 2 + 1] as? JsonPrimitive)?.intOrNull ?: break
                    if (i == 0) {
                        lat = pLat; lon = pLon
                    } else {
                        lat += pLat; lon += pLon
                    }
                    out.add(Address(name, h, GeoPoint(lat / RoadTiles.SCALE, lon / RoadTiles.SCALE)))
                }
            }
            return create(out, names)
        }

        fun decodeExtras(data: ByteArray): List<Extra>? {
            val root = try {
                Json.parseToJsonElement(data.toString(Charsets.UTF_8)) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: return null
            if (root["streets"] == null && root["crossings"] == null) return null
            val out = ArrayList<Extra>()
            (root["streets"] as? JsonArray)?.forEach { el ->
                val obj = el as? JsonObject ?: return@forEach
                val name = (obj["n"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() } ?: return@forEach
                val pArr = obj["p"] as? JsonArray ?: return@forEach
                if (pArr.size != 2) return@forEach
                val lat = (pArr[0] as? JsonPrimitive)?.doubleOrNull ?: return@forEach
                val lon = (pArr[1] as? JsonPrimitive)?.doubleOrNull ?: return@forEach
                val pt = GeoPoint(lat / RoadTiles.SCALE, lon / RoadTiles.SCALE)
                if (!pt.isValid) return@forEach
                val aliases = (obj["a"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                val old = (obj["o"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                val cls = (obj["c"] as? JsonPrimitive)?.intOrNull
                out.add(
                    Extra(
                        Street(name, streetTokens(name), 0, 1, listOf(""), aliases, old, StreetKind.ROAD, cls),
                        pt,
                    ),
                )
            }
            val crossings = root["crossings"] as? JsonObject
            val namesTable = crossings?.get("names") as? JsonArray
            val atRows = crossings?.get("at") as? JsonArray
            if (namesTable != null && atRows != null) {
                val parsedNames = namesTable.map { row ->
                    (row as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                }
                for (rowEl in atRows) {
                    val row = rowEl as? JsonArray ?: continue
                    if (row.size != 4) continue
                    val one = (row[0] as? JsonPrimitive)?.intOrNull ?: continue
                    val two = (row[1] as? JsonPrimitive)?.intOrNull ?: continue
                    val lat = (row[2] as? JsonPrimitive)?.doubleOrNull ?: continue
                    val lon = (row[3] as? JsonPrimitive)?.doubleOrNull ?: continue
                    if (one !in parsedNames.indices || two !in parsedNames.indices) continue
                    val f1 = parsedNames[one].firstOrNull() ?: continue
                    val f2 = parsedNames[two].firstOrNull() ?: continue
                    val pt = GeoPoint(lat / RoadTiles.SCALE, lon / RoadTiles.SCALE)
                    if (!pt.isValid) continue
                    val main = f1 + CROSSING_SEPARATOR + f2
                    val alt = (parsedNames[one].getOrNull(1) ?: f1) + CROSSING_SEPARATOR + (parsedNames[two].getOrNull(1) ?: f2)
                    val aliases = if (alt == main) emptyList() else listOf(alt)
                    out.add(
                        Extra(
                            Street(main, streetTokens(main), 0, 1, listOf(""), aliases, emptyList(), StreetKind.CROSSING, null),
                            pt,
                        ),
                    )
                }
            }
            return out
        }
    }
}

// --- Заведения и ориентиры (_v / search_country) ---

data class Venue(
    val kind: Kind,
    val name: String,
    val point: GeoPoint,
    val aliases: List<String> = emptyList(),
    val oldNames: List<String> = emptyList(),
) {
    enum class Kind(val code: Int, val searchWords: List<String>) {
        FUEL(1, listOf("азс", "заправка", "бензин", "zapravka", "benzin", "yoqilg'i", "azs")),
        PARKING(2, listOf("парковка", "стоянка", "parking", "avtoturargoh", "to'xtash")),
        CAR_WASH(3, listOf("мойка", "автомойка", "moyka", "avtomoyka")),
        CAR_REPAIR(4, listOf("автосервис", "сервис", "ремонт", "сто", "servis", "ta'mirlash")),
        TYRES(5, listOf("шиномонтаж", "вулканизация", "shinomontaj", "vulkanizatsiya")),
        CHARGING(6, listOf("зарядка", "электрозарядка", "zaryadka", "quvvatlash")),
        FOOD(7, listOf("кафе", "ресторан", "еда", "kafe", "restoran", "ovqat", "oshxona")),
        PHARMACY(8, listOf("аптека", "dorixona", "apteka")),
        ATM(9, listOf("банкомат", "банк", "bankomat", "bank")),
        SUPERMARKET(10, listOf("супермаркет", "магазин", "supermarket", "do'kon")),
        HOTEL(11, listOf("гостиница", "отель", "хостел", "mehmonxona", "hotel", "otel")),
        CNG(12, listOf("метан", "агнкс", "metan", "agnks", "gaz")),
        LPG(13, listOf("пропан", "агзс", "propan", "agzs", "suyultirilgan")),
        METRO(14, listOf("метро", "metro", "metrosi", "м", "станция", "stansiya", "stantsiya", "bekat", "bekati", "station", "subway")),
        PLACE(15, listOf("город", "shahar", "shahri", "шахар", "район", "rayon", "tuman", "махалля", "mahalla", "mahallasi", "mfy", "мфй", "квартал", "kvartal", "massiv", "массив", "mavze", "mavzesi", "микрорайон", "mikrorayon", "посёлок", "поселок", "кишлак", "qishloq")),
        MALL(16, listOf("тц", "трц", "молл", "mall", "торговый")),
        MARKET(17, listOf("базар", "рынок", "bozor", "bozori", "bazar", "dehqon")),
        HOSPITAL(18, listOf("больница", "поликлиника", "клиника", "госпиталь", "травмпункт", "kasalxona", "shifoxona", "poliklinika", "klinika")),
        UNIVERSITY(19, listOf("вуз", "университет", "институт", "колледж", "техникум", "академия", "universitet", "institut", "kollej", "texnikum", "akademiya", "oliygoh")),
        GOVERNMENT(20, listOf("хокимият", "hokimiyat", "администрация", "министерство", "vazirlik", "госуслуги", "загс", "prokuratura", "прокуратура")),
        STATION(21, listOf("вокзал", "автовокзал", "автостанция", "vokzal", "avtovokzal", "avtostansiya", "poezd", "поезд")),
        AIRPORT(22, listOf("аэропорт", "aeroport", "airport", "aeroporti", "аэровокзал"));

        val matchesPrefix: Boolean get() = code <= LPG.code

        companion object {
            private val byCode = entries.associateBy { it.code }
            fun fromCode(code: Int): Kind? = byCode[code]
            val QUICK = listOf(FUEL, CNG, LPG, PARKING, CAR_WASH, TYRES, CHARGING, PHARMACY, ATM, FOOD)
        }
    }

    val id: String get() = String.format(Locale.US, "%d|%s|%.5f|%.5f", kind.code, name, point.lat, point.lon)
}

class VenueBook private constructor(
    val venues: List<Venue>,
    val importance: DoubleArray,
) {
    fun addingCountry(country: VenueBook?, cellKey: String): VenueBook {
        if (country == null || country.venues.isEmpty()) return this
        val outVenues = ArrayList<Venue>(venues.size + country.venues.size).apply { addAll(venues) }
        val outImp = ArrayList<Double>(venues.size + country.venues.size).apply {
            for (v in importance) add(v)
        }
        val count = country.venues.size.toDouble()
        country.venues.forEachIndexed { idx, v ->
            if (key(v.point) != cellKey) {
                outVenues.add(v)
                outImp.add((1.0 - idx / count).pow(AppConfig.SEARCH_IMPORTANCE_CURVE))
            }
        }
        return VenueBook(outVenues, DoubleArray(outImp.size) { outImp[it] })
    }

    fun nearest(kind: Venue.Kind, to: GeoPoint?, limit: Int = 12): List<Venue> {
        val ofKind = venues.filter { it.kind == kind }
        if (to == null) return ofKind.take(limit)
        return ofKind.sortedBy { GeoMath.fastDistance(to, it.point) }.take(limit)
    }

    companion object {
        const val COUNTRY_KEY = "search_country"

        val foldedKindWords: List<Pair<Venue.Kind, List<String>>> =
            Venue.Kind.entries.map { k -> k to k.searchWords.map { AddressBook.fold(it) } }

        fun key(point: GeoPoint): String {
            val row = floor((point.lat + 90.0) / AddressBook.CELL_DEGREES).toInt()
            val col = floor((point.lon + 180.0) / AddressBook.CELL_DEGREES).toInt()
            return "${row}_${col}_v"
        }

        fun kindMatch(query: String): Pair<Venue.Kind, Boolean>? {
            val folded = AddressBook.fold(query)
            if (folded.length < 3) return null
            foldedKindWords.firstOrNull { folded in it.second }?.let { return it.first to true }
            if (folded.length < AppConfig.SEARCH_KIND_PREFIX_LETTERS) return null
            return foldedKindWords.firstOrNull { (kind, words) ->
                kind.matchesPrefix && words.any { it.startsWith(folded) }
            }?.let { it.first to false }
        }

        fun create(venues: List<Venue>): VenueBook = VenueBook(venues, DoubleArray(venues.size))

        fun decode(data: ByteArray): VenueBook? {
            val root = try {
                Json.parseToJsonElement(data.toString(Charsets.UTF_8)) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: return null
            val rows = root["venues"] as? JsonArray ?: return null
            val out = ArrayList<Venue>(rows.size)
            for (el in rows) {
                val arr = el as? JsonArray ?: continue
                if (arr.size < 4) continue
                val code = (arr[0] as? JsonPrimitive)?.intOrNull ?: continue
                val kind = Venue.Kind.fromCode(code) ?: continue
                val name = (arr[1] as? JsonPrimitive)?.contentOrNull ?: continue
                val lat = (arr[2] as? JsonPrimitive)?.doubleOrNull ?: continue
                val lon = (arr[3] as? JsonPrimitive)?.doubleOrNull ?: continue
                val aliases = if (arr.size > 4) (arr[4] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty() else emptyList()
                val old = if (arr.size > 5) (arr[5] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty() else emptyList()
                out.add(Venue(kind, name, GeoPoint(lat / RoadTiles.SCALE, lon / RoadTiles.SCALE), aliases, old))
            }
            return create(out)
        }
    }
}

// --- Разбор строки поиска и ранжирование (`SearchQuery`, `SearchRank`, `SearchIndex`) ---

object SearchQuery {
    data class Parsed(
        val words: List<String> = emptyList(),
        val house: String? = null,
        val all: List<String> = emptyList(),
        val typing: Boolean = false,
    )

    private val ABBREVIATIONS = mapOf(
        "пр-т" to "проспект", "пр-кт" to "проспект", "просп" to "проспект", "пр" to "проспект",
        "prosp" to "проспект", "pr-t" to "проспект", "pr" to "проспект",
        "ул" to "улица", "ul" to "улица",
        "мкр" to "микрорайон", "мкр-н" to "микрорайон", "м-н" to "микрорайон", "мкрн" to "микрорайон",
        "микр" to "микрорайон", "mkr" to "микрорайон", "mkr-n" to "микрорайон",
        "м-в" to "массив", "кв-л" to "квартал", "кв" to "квартал", "kv" to "квартал",
        "туп" to "тупик", "пр-д" to "проезд", "пр-зд" to "проезд", "пер" to "переулок",
        "ш" to "шоссе", "б-р" to "бульвар", "бул" to "бульвар", "р-н" to "район", "р-он" to "район",
        "г" to "город", "гор" to "город",
        "ko'ch" to "ko'chasi", "koʻch" to "ko'chasi", "ko‘ch" to "ko'chasi", "koch" to "ko'chasi",
        "kuch" to "ko'chasi", "кўч" to "ko'chasi", "куч" to "ko'chasi", "mfy" to "mahalla", "мфй" to "mahalla",
    )
    private val HOUSE_MARKERS = setOf("д", "дом", "uy", "№")
    private val CORPUS_MARKERS = setOf("к", "корп", "корпус", "korpus")
    private val ORDINAL_ENDINGS = setOf("й", "я", "ая", "ый", "ий", "ой", "го", "chi", "inchi", "nchi")
    private val APARTMENT_WORDS = setOf("квартира", "кв-ра", "xonadon", "хонадон", "подъезд", "под", "podyezd", "podezd", "этаж", "эт", "qavat", "офис", "оф", "ofis", "office", "apt", "apartment")
    private val DISTRICT_WORDS = setOf("район", "tumani", "туман", "тумани", "rayon", "district", "область", "viloyati", "вилояти", "viloyat")
    private val CITY_WORDS = setOf("город", "shahri", "шахри", "shahar", "шахар")

    private const val LATIN_KEYS = "qwertyuiop[]asdfghjkl;'zxcvbnm,.`"
    private const val CYR_KEYS = "йцукенгшщзхъфывапролджэячсмитьбюё"
    private val TO_CYR = LATIN_KEYS.indices.associate { LATIN_KEYS[it] to CYR_KEYS[it] }
    private val TO_LAT = CYR_KEYS.indices.associate { CYR_KEYS[it] to LATIN_KEYS[it] }

    private sealed interface Piece {
        data class Word(val v: String) : Piece
        data class Number(val v: String) : Piece
        data class Ordinal(val v: String) : Piece
        data object Marker : Piece
        data object Corpus : Piece
    }

    fun layoutSwapped(text: String): String? {
        val low = text.lowercase(Locale.ROOT)
        val letters = low.filter { it.isLetter() }
        if (letters.length < 3) return null
        val map = when {
            letters.all { it in TO_CYR } -> TO_CYR
            letters.all { it in TO_LAT } -> TO_LAT
            else -> return null
        }
        return low.map { map[it] ?: it }.joinToString("")
    }

    fun parse(text: String): Parsed {
        val low = text.lowercase(Locale.ROOT)
        val endsTyping = low.lastOrNull()?.let { !(it.isWhitespace() || it == ',') } ?: false
        val chunks = low.split(' ', '\t', '\n', ',', ';').filter { it.isNotEmpty() }
        val expanded = ArrayList<Piece>()
        chunks.forEachIndexed { idx, chunk ->
            expanded.addAll(pieces(chunk, open = idx == chunks.lastIndex && endsTyping))
        }
        val merged = dropNoise(mergeNumbers(expanded))
        val hasWords = merged.any { it is Piece.Word }
        val houseIdx = if (hasWords) merged.indexOfLast { it is Piece.Number } else -1

        val words = ArrayList<String>()
        val all = ArrayList<String>()
        var house: String? = null
        merged.forEachIndexed { idx, p ->
            when (p) {
                is Piece.Word -> { words.add(p.v); all.add(p.v) }
                Piece.Corpus -> { words.add("к"); all.add("к") }
                is Piece.Number -> {
                    all.add(p.v)
                    if (idx == houseIdx) house = AddressBook.houseKey(p.v) else words.add(p.v)
                }
                is Piece.Ordinal -> { words.add(p.v); all.add(p.v) }
                Piece.Marker -> Unit
            }
        }
        val typing = merged.lastOrNull() is Piece.Word && endsTyping
        return Parsed(words, house, all, typing)
    }

    private fun pieces(chunk: String, open: Boolean): List<Piece> {
        val trimmed = chunk.trim('.')
        if (trimmed.isEmpty()) return emptyList()
        val explicit = chunk.endsWith('.') || '-' in trimmed
        abbr(trimmed, explicit || !open)?.let { return listOf(it) }
        val dot = trimmed.indexOf('.')
        if (dot > 0 && trimmed.substring(0, dot).all { it.isLetter() }) {
            val head = trimmed.substring(0, dot)
            val tail = trimmed.substring(dot + 1)
            abbr(head, true)?.let { return listOf(it) + pieces(tail, open) }
        }
        val parts = splitChunk(trimmed)
        val out = ArrayList<Piece>(parts.size)
        var skip = false
        for (i in parts.indices) {
            if (skip) { skip = false; continue }
            val part = parts[i]
            when {
                part[0].isDigit() -> {
                    if (i + 1 < parts.size && parts[i + 1] in ORDINAL_ENDINGS) {
                        out.add(Piece.Ordinal(part)); skip = true
                    } else {
                        out.add(Piece.Number(part))
                    }
                }
                part == "№" -> out.add(Piece.Marker)
                else -> out.add(Piece.Word(part))
            }
        }
        for (i in 0 until out.size - 1) {
            if (out[i] == Piece.Word("c") && out[i + 1] is Piece.Number) out[i] = Piece.Word("ц")
        }
        return out
    }

    private fun abbr(word: String, explicit: Boolean): Piece? {
        if (!explicit) return null
        if (word in HOUSE_MARKERS) return Piece.Marker
        if (word in CORPUS_MARKERS) return Piece.Corpus
        return ABBREVIATIONS[word]?.let { Piece.Word(it) }
    }

    private fun splitChunk(text: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var prev: Char? = null
        for (i in text.indices) {
            val ch = text[i]
            val next = text.getOrNull(i + 1)
            if (prev != null) {
                val letterToDigit = prev.isLetter() && ch.isDigit()
                val digitToWord = prev.isDigit() && ch.isLetter() && (next?.isLetter() == true)
                if (letterToDigit || digitToWord) {
                    if (cur.isNotEmpty()) { out.add(cur.toString()); cur.clear() }
                }
                if (ch == '-') {
                    if (prev.isDigit() && next?.isDigit() == true) {
                        cur.append('/'); prev = '/'; continue
                    }
                    if (prev.isDigit() != (next?.isDigit() ?: prev.isDigit())) {
                        if (cur.isNotEmpty()) { out.add(cur.toString()); cur.clear() }
                        prev = ch; continue
                    }
                }
            }
            cur.append(ch)
            prev = ch
        }
        if (cur.isNotEmpty()) out.add(cur.toString())
        return out.filter { it.isNotEmpty() && it != "-" }
    }

    private fun mergeNumbers(list: List<Piece>): List<Piece> {
        val out = ArrayList<Piece>(list.size)
        var i = 0
        while (i < list.size) {
            val p = list[i]
            if (p !is Piece.Number) {
                if (p != Piece.Word("/")) out.add(p)
                i++; continue
            }
            var value = p.v
            i++
            while (i < list.size) {
                val cur = list[i]
                val nextNum = (list.getOrNull(i + 1) as? Piece.Number)?.v
                if ((cur == Piece.Word("/") || cur == Piece.Corpus) && nextNum != null) {
                    value += "/$nextNum"; i += 2
                } else if (cur is Piece.Word && cur.v.length == 1 && cur.v[0].isLetter() && value.last().isDigit()) {
                    value += cur.v; i++
                } else {
                    break
                }
            }
            out.add(Piece.Number(value))
        }
        return out
    }

    private fun dropNoise(list: List<Piece>): List<Piece> {
        val out = ArrayList<Piece>(list.size)
        var i = 0
        while (i < list.size) {
            val p = list[i]
            val next = list.getOrNull(i + 1)
            if (p is Piece.Word) {
                val afterHouse = out.any { it is Piece.Number }
                if ((p.v in APARTMENT_WORDS || (p.v == "квартал" && afterHouse)) && next is Piece.Number) {
                    i += 2; continue
                }
                if (p.v in DISTRICT_WORDS) {
                    if (out.lastOrNull() is Piece.Word) out.removeAt(out.lastIndex)
                    i++; continue
                }
                if (p.v in CITY_WORDS) {
                    i++; continue
                }
            }
            out.add(p)
            i++
        }
        return out
    }
}

object SearchRank {
    enum class Field(val weight: Double) { PRIMARY(1.0), ALIAS(0.75), BRAND(0.5), OLD(0.3) }
    enum class RowType(val weight: Double) {
        METRO(1.0), LANDMARK(0.8), STREET(0.6), HOUSE(0.5), OTHER(0.3);

        companion object {
            fun fromVenue(kind: Venue.Kind): RowType = when (kind) {
                Venue.Kind.METRO -> METRO
                Venue.Kind.PLACE, Venue.Kind.MALL, Venue.Kind.MARKET, Venue.Kind.HOSPITAL,
                Venue.Kind.UNIVERSITY, Venue.Kind.GOVERNMENT, Venue.Kind.STATION, Venue.Kind.AIRPORT -> LANDMARK
                else -> OTHER
            }
        }
    }

    data class Personal(val coordinate: GeoPoint, val weight: Double)

    fun textScore(match: Double, field: Field, extraWords: Int, optionalWords: Int): Double =
        AppConfig.SEARCH_WEIGHT_MATCH * match +
            AppConfig.SEARCH_WEIGHT_FIELD * field.weight -
            AppConfig.SEARCH_WEIGHT_EXTRA_WORD * min(max(extraWords, 0), 4) +
            AppConfig.SEARCH_WEIGHT_OPTIONAL_WORD * optionalWords

    fun placeScore(distance: Double?, urban: Boolean, type: RowType, own: Double, hinted: Boolean): Double =
        AppConfig.SEARCH_WEIGHT_PROXIMITY * proximity(distance, urban) +
            AppConfig.SEARCH_WEIGHT_TYPE * type.weight +
            AppConfig.SEARCH_WEIGHT_OWN * own +
            if (hinted) AppConfig.SEARCH_WEIGHT_HINT else 0.0

    fun proximity(distance: Double?, urban: Boolean): Double {
        if (distance == null) return 0.0
        val scale = if (urban) AppConfig.SEARCH_PROXIMITY_CITY_METERS else AppConfig.SEARCH_PROXIMITY_OUTSIDE_METERS
        return exp(-max(distance, 0.0) / scale)
    }

    fun ownWeight(point: GeoPoint, personal: List<Personal>): Double {
        var best = 0.0
        for (p in personal) {
            if (p.weight > best && GeoMath.fastDistance(point, p.coordinate) <= AppConfig.SEARCH_OWN_RADIUS_METERS) {
                best = p.weight
            }
        }
        return best
    }

    fun jaroWinkler(a: ByteArray, b: ByteArray): Double {
        if (a.isEmpty() || b.isEmpty()) return if (a.isEmpty() && b.isEmpty()) 1.0 else 0.0
        if (a.contentEquals(b)) return 1.0
        val window = max(max(a.size, b.size) / 2 - 1, 0)
        val aM = BooleanArray(a.size)
        val bM = BooleanArray(b.size)
        var matches = 0
        for (i in a.indices) {
            val lo = max(0, i - window)
            val hi = min(b.lastIndex, i + window)
            for (j in lo..hi) {
                if (!bM[j] && a[i] == b[j]) {
                    aM[i] = true; bM[j] = true; matches++; break
                }
            }
        }
        if (matches == 0) return 0.0
        var trans = 0
        var k = 0
        for (i in a.indices) {
            if (!aM[i]) continue
            while (!bM[k]) k++
            if (a[i] != b[k]) trans++
            k++
        }
        val m = matches.toDouble()
        val jaro = (m / a.size + m / b.size + (m - trans / 2.0) / m) / 3.0
        var prefix = 0
        val maxP = min(4, min(a.size, b.size))
        while (prefix < maxP && a[prefix] == b[prefix]) prefix++
        return jaro + prefix * 0.1 * (1.0 - jaro)
    }
}

/**
 * Полнотекстовый оффлайн-индекс поиска по городу и стране (`SearchIndex.swift`).
 * Поддерживает кириллица↔латиница, старые названия («бывш. Хамза»), триграммы + OSA + Джаро–Винклер + раскладку.
 */
class SearchIndex(
    private val book: AddressBook?,
    private val venueBook: VenueBook?,
) {
    sealed interface Row {
        data class Addr(val address: Address) : Row
        data class Place(val venue: Venue) : Row
    }

    data class Answer(
        val addresses: List<Address> = emptyList(),
        val venues: List<Venue> = emptyList(),
        val formerNames: Map<String, String> = emptyMap(),
        val venuesFirst: Boolean = true,
        val rows: List<Row> = emptyList(),
        val category: Venue.Kind? = null,
        val layoutQuery: String? = null,
        val strong: Boolean = false,
        val missingHouse: String? = null,
    ) {
        companion object {
            val EMPTY = Answer()
        }
    }

    private data class NameEntry(val doc: Int, val old: Boolean, val primary: Boolean, val core: Int, val text: String)
    private data class Candidate(val score: Double, val weak: Boolean, val former: String?) {
        fun betterThan(other: Candidate): Boolean = if (weak != other.weak) !weak else score > other.score
    }

    private val streetCount = book?.streets?.size ?: 0
    private val names: List<NameEntry>
    private val tokens: List<ByteArray>
    private val tokenIDs: Map<String, Int>
    private val postings: List<IntArray>
    private val streetToken: BooleanArray
    private val sortedTokens: IntArray
    private val trigrams: Map<Int, IntArray>
    private val urbanCells: Set<Long>

    init {
        val namesList = ArrayList<NameEntry>()
        val tokensList = ArrayList<ByteArray>()
        val tokenIdMap = HashMap<String, Int>()
        val postingsList = ArrayList<ArrayList<Int>>()

        fun addName(text: String, doc: Int, old: Boolean, primary: Boolean = false) {
            val vars = variants(text)
            val main = vars.firstOrNull()?.takeIf { it.isNotEmpty() } ?: return
            val id = namesList.size
            val core = main.filterTo(HashSet()) { it !in STREET_WORDS }.size
            namesList.add(NameEntry(doc, old, primary, max(core, 1), text))
            val seen = HashSet<Int>()
            for (v in vars) {
                for (w in v) {
                    val tid = tokenIdMap.getOrPut(w) {
                        val nextId = tokensList.size
                        tokensList.add(w.toByteArray(Charsets.UTF_8))
                        postingsList.add(ArrayList())
                        nextId
                    }
                    if (seen.add(tid)) postingsList[tid].add(id)
                }
            }
        }

        book?.streets?.forEachIndexed { i, s ->
            addName(s.name, i, old = false, primary = true)
            for (a in s.aliases) addName(a, i, old = false)
            for (o in s.oldNames) addName(o, i, old = true)
        }
        venueBook?.venues?.forEachIndexed { i, v ->
            if (v.name.isEmpty()) return@forEachIndexed
            val doc = streetCount + i
            addName(v.name, doc, old = false, primary = true)
            for (a in v.aliases) addName(a, doc, old = false)
            for (o in v.oldNames) addName(o, doc, old = true)
        }

        val triMap = HashMap<Int, ArrayList<Int>>()
        tokensList.forEachIndexed { id, bytes ->
            if (bytes.size >= 3) {
                val seen = HashSet<Int>()
                for (g in trigramsOf(bytes)) {
                    if (seen.add(g)) triMap.getOrPut(g) { ArrayList() }.add(id)
                }
            }
        }

        val perCell = HashMap<Long, Int>()
        book?.addresses?.forEach { a ->
            val k = urbanKey(a.point)
            perCell[k] = (perCell[k] ?: 0) + 1
        }
        urbanCells = perCell.filterValues { it >= AppConfig.SEARCH_URBAN_CELL_HOUSES }.keys

        names = namesList
        tokens = tokensList
        tokenIDs = tokenIdMap
        streetToken = BooleanArray(tokensList.size) { tokensList[it].toString(Charsets.UTF_8) in STREET_WORDS }
        postings = postingsList.map { it.toIntArray() }
        sortedTokens = (0 until tokensList.size).sortedWith { a, b -> compareBytes(tokensList[a], tokensList[b]) }.toIntArray()
        trigrams = triMap.mapValues { it.value.toIntArray() }
    }

    fun search(
        text: String,
        near: GeoPoint?,
        personal: List<SearchRank.Personal> = emptyList(),
        streetLimit: Int = 12,
        venueLimit: Int = 8,
    ): Answer {
        val first = answer(text, near, personal, streetLimit, venueLimit)
        if (first.strong) return first
        val swapped = SearchQuery.layoutSwapped(text) ?: return first
        val second = answer(swapped, near, personal, streetLimit, venueLimit)
        return if (second.strong) second.copy(layoutQuery = swapped) else first
    }

    private fun answer(
        text: String,
        near: GeoPoint?,
        personal: List<SearchRank.Personal>,
        streetLimit: Int,
        venueLimit: Int,
    ): Answer {
        if (fold(text).length < 2) return Answer.EMPTY
        val category = VenueBook.kindMatch(text)
        val parsed = SearchQuery.parse(text)
        val q = parseQuery(parsed, text, splitHouse = true)
        val placeQ = if (q.house == null) q.copy(initials = false) else parseQuery(parsed, text, splitHouse = false).copy(initials = false)

        if (q.required.isEmpty() && placeQ.required.isEmpty()) {
            if (category != null && category.second && venueBook != null) {
                val vs = venueBook.nearest(category.first, near, venueLimit)
                return Answer(
                    venues = vs,
                    rows = vs.map { Row.Place(it) },
                    category = category.first,
                    strong = vs.isNotEmpty(),
                    venuesFirst = true,
                )
            }
            return Answer.EMPTY
        }

        val streetDocs = candidates(q)
        val placeDocs = if (q.house == null && !q.initials) streetDocs else candidates(placeQ)

        var streets = streetDocs.entries.filter { it.key < streetCount }.map { it.key to it.value }
        var venues = placeDocs.entries.filter { it.key >= streetCount }.map { (it.key - streetCount) to it.value }

        val strong = streets.any { !it.second.weak } || venues.any { !it.second.weak }
        if (strong) {
            streets = streets.filter { !it.second.weak }
            venues = venues.filter { !it.second.weak }
        }

        val urban = near?.let { book == null || urbanKey(it) in urbanCells } ?: true
        val formerNames = HashMap<String, String>()

        fun placeExtra(pt: GeoPoint, type: SearchRank.RowType, hinted: Boolean): Pair<Double, Double> {
            val d = near?.let { GeoMath.fastDistance(it, pt) }
            return SearchRank.placeScore(d, urban, type, SearchRank.ownWeight(pt, personal), hinted) to (d ?: 0.0)
        }

        val venueRows = ArrayList<Pair<Venue, Double>>()
        if (venueBook != null && venues.isNotEmpty()) {
            val scored = venues.map { (idx, c) ->
                val v = venueBook.venues[idx]
                val (extra, dist) = placeExtra(v.point, SearchRank.RowType.fromVenue(v.kind), v.kind in placeQ.kinds)
                val imp = AppConfig.SEARCH_WEIGHT_IMPORTANCE * venueBook.importance[idx]
                Triple(idx to c, c.score + extra + imp, dist)
            }.sortedWith(compareByDescending<Triple<Pair<Int, Candidate>, Double, Double>> { it.second }.thenBy { it.third }.thenBy { it.first.first })

            val seen = HashSet<String>()
            for ((item, score, _) in scored) {
                if (venueRows.size >= venueLimit) break
                val v = venueBook.venues[item.first]
                if (!seen.add(v.id)) continue
                venueRows.add(v to score)
                item.second.former?.let { formerNames[v.id] = it }
            }
        }

        val addressRows = ArrayList<Pair<Address, Double>>()
        var missingHouse: String? = null
        if (book != null && streets.isNotEmpty()) {
            fun addStreetRows() {
                val scored = streets.mapNotNull { (idx, c) ->
                    val s = book.streets[idx]
                    if (s.houseCount == 0) return@mapNotNull null
                    var pick = s.housesStart + s.houseCount / 2
                    if (near != null) {
                        var bestD = Double.POSITIVE_INFINITY
                        for (h in s.housesStart until s.housesEndExclusive) {
                            val d = GeoMath.fastDistance(near, book.addresses[h].point)
                            if (d < bestD) { bestD = d; pick = h }
                        }
                    }
                    val (extra, dist) = placeExtra(book.addresses[pick].point, SearchRank.RowType.STREET, q.wantsStreet)
                    val sizeBonus = AppConfig.SEARCH_WEIGHT_STREET_SIZE * min(1.0, s.houseCount / AppConfig.SEARCH_STREET_SIZE_HOUSES)
                    val crossPen = if (s.kind == AddressBook.StreetKind.CROSSING && q.required.size < 2) AppConfig.SEARCH_CROSSING_SINGLE_NAME_PENALTY else 0.0
                    Triple(Triple(idx, pick, c), c.score + extra + sizeBonus - crossPen, dist)
                }.sortedWith(compareByDescending<Triple<Triple<Int, Int, Candidate>, Double, Double>> { it.second }.thenBy { it.third }.thenBy { it.first.first })

                for ((item, score, _) in scored) {
                    if (addressRows.size >= streetLimit) break
                    val addr = Address(book.streets[item.first].name, "", book.addresses[item.second].point)
                    val dup = addressRows.any { (other, _) ->
                        sameStreet(other.street, addr.street) && GeoMath.fastDistance(other.point, addr.point) < AppConfig.SEARCH_STREET_DUPLICATE_METERS
                    }
                    if (dup) continue
                    addressRows.add(addr to score)
                    item.third.former?.let { formerNames[addr.id] = it }
                }
            }

            val house = q.house
            if (house != null) {
                val prefixPenalty = AppConfig.SEARCH_WEIGHT_MATCH * (1.0 - STRONG_MATCH)
                val exactScored = ArrayList<Triple<Pair<Int, Candidate>, Double, Double>>()
                val prefixScored = ArrayList<Triple<Pair<Int, Candidate>, Double, Double>>()
                for ((sIdx, c) in streets) {
                    val s = book.streets[sIdx]
                    s.houseKeys.forEachIndexed { off, hk ->
                        val isExact = hk == house
                        val isPref = !isExact && hk.startsWith(house)
                        if (!isExact && !isPref) return@forEachIndexed
                        val addrIdx = s.housesStart + off
                        val (extra, dist) = placeExtra(book.addresses[addrIdx].point, SearchRank.RowType.HOUSE, q.wantsStreet)
                        val row = Triple(addrIdx to c, c.score + extra - if (isExact) 0.0 else prefixPenalty, dist)
                        if (isExact) exactScored.add(row) else prefixScored.add(row)
                    }
                }
                fun consume(list: List<Triple<Pair<Int, Candidate>, Double, Double>>) {
                    val sorted = list.sortedWith(compareByDescending<Triple<Pair<Int, Candidate>, Double, Double>> { it.second }.thenBy { it.third }.thenBy { it.first.first })
                    for ((item, score, _) in sorted) {
                        if (addressRows.size >= streetLimit) break
                        val addr = book.addresses[item.first]
                        val dup = addressRows.any { (other, _) ->
                            other.house == addr.house && sameStreet(other.street, addr.street) &&
                                GeoMath.fastDistance(other.point, addr.point) < AppConfig.ADDRESS_DUPLICATE_METERS
                        }
                        if (dup) continue
                        addressRows.add(addr to score)
                        item.second.former?.let { formerNames[addr.id] = it }
                    }
                }
                consume(exactScored)
                if (addressRows.size < streetLimit) consume(prefixScored)
                if (addressRows.isEmpty()) {
                    addStreetRows()
                    if (addressRows.isNotEmpty()) missingHouse = house
                }
            } else {
                addStreetRows()
            }
        }

        val merged = ArrayList<Row>(addressRows.size + venueRows.size)
        var a = 0
        var v = 0
        while (a < addressRows.size || v < venueRows.size) {
            val takeVenue = a == addressRows.size || (v < venueRows.size && venueRows[v].second >= addressRows[a].second)
            if (takeVenue) merged.add(Row.Place(venueRows[v++].first)) else merged.add(Row.Addr(addressRows[a++].first))
        }

        return Answer(
            addresses = addressRows.map { it.first },
            venues = venueRows.map { it.first },
            formerNames = formerNames,
            venuesFirst = merged.firstOrNull() !is Row.Addr,
            rows = merged,
            category = if (category != null && (category.second || !strong)) category.first else null,
            strong = strong,
            missingHouse = missingHouse,
        )
    }

    private data class Query(
        val required: List<String>,
        val optional: List<String>,
        val kinds: Set<Venue.Kind>,
        val wantsStreet: Boolean,
        val house: String?,
        val typing: Boolean,
        val initials: Boolean,
    )

    private fun parseQuery(parsed: SearchQuery.Parsed, text: String, splitHouse: Boolean): Query {
        val req = ArrayList<String>()
        val opt = ArrayList<String>()
        val soft = ArrayList<String>()
        val kinds = HashSet<Venue.Kind>()
        var wantsStreet = false
        for (raw in if (splitHouse) parsed.words else parsed.all) {
            for (w in words(raw)) {
                val k = KIND_WORDS[w]
                when {
                    k != null -> { kinds.add(k); opt.add(w) }
                    w in STREET_WORDS -> { wantsStreet = true; opt.add(w) }
                    w in SOFT_WORDS -> soft.add(w)
                    else -> req.add(w)
                }
            }
        }
        if (req.isEmpty()) req.addAll(soft) else opt.addAll(soft)
        return Query(
            required = req,
            optional = opt,
            kinds = kinds,
            wantsStreet = wantsStreet,
            house = if (splitHouse) parsed.house else null,
            typing = parsed.typing,
            initials = INITIAL_REGEX.containsMatchIn(text),
        )
    }

    private fun candidates(query: Query): Map<Int, Candidate> {
        val found = intersect(query)
        if (found.isNotEmpty() || query.required.size <= 1) return found
        val last = query.required.last()
        val shortBeforeHouse = query.house != null && last.length <= 2
        if (!shortBeforeHouse && STREET_WORDS.any { it.startsWith(last) }) {
            return intersect(
                query.copy(
                    required = query.required.dropLast(1),
                    optional = query.optional + last,
                    wantsStreet = true,
                ),
            )
        }
        return emptyMap()
    }

    private fun intersect(query: Query): Map<Int, Candidate> {
        if (query.required.isEmpty()) return emptyMap()
        val perWord = ArrayList<Map<Int, Float>>(query.required.size)
        query.required.forEachIndexed { pos, word ->
            val m = matchWord(word, typing = pos == query.required.lastIndex && query.typing, initial = query.initials)
            if (m.isEmpty()) return emptyMap()
            perWord.add(m)
        }
        val optNameSets = query.optional.map { w ->
            val set = HashSet<Int>()
            for (tid in prefixRange(w.toByteArray(Charsets.UTF_8))) {
                for (nid in postings[tid]) set.add(nid)
            }
            tokenIDs[w]?.let { tid -> for (nid in postings[tid]) set.add(nid) }
            set
        }
        val order = perWord.indices.sortedBy { perWord[it].size }
        val best = HashMap<Int, Candidate>()
        for ((nid, first) in perWord[order[0]]) {
            var sum = first
            var weakest = first
            var all = true
            for (k in 1 until order.size) {
                val st = perWord[order[k]][nid]
                if (st == null) { all = false; break }
                sum += st
                weakest = min(weakest, st)
            }
            if (!all) continue
            val n = names[nid]
            val weak = weakest < STRONG_MATCH
            val optHits = optNameSets.count { nid in it }
            val field = when {
                n.old -> SearchRank.Field.OLD
                n.primary -> SearchRank.Field.PRIMARY
                else -> SearchRank.Field.ALIAS
            }
            val score = SearchRank.textScore(sum.toDouble() / perWord.size, field, n.core - query.required.size, optHits)
            val cand = Candidate(score, weak, if (n.old && !weak) n.text else null)
            val cur = best[n.doc]
            if (cur == null || cand.betterThan(cur)) best[n.doc] = cand
        }
        return best
    }

    private fun matchWord(word: String, typing: Boolean, initial: Boolean): Map<Int, Float> {
        val out = HashMap<Int, Float>()
        fun mark(tid: Int, strength: Float) {
            if (strength < 1.0f && streetToken[tid]) return
            for (nid in postings[tid]) {
                val prev = out[nid]
                if (prev == null || strength > prev) out[nid] = strength
            }
        }
        val bytes = word.toByteArray(Charsets.UTF_8)
        tokenIDs[word]?.let { mark(it, 1.0f) }
        if (bytes.size >= 2 || word.firstOrNull()?.isDigit() == true || initial) {
            for (tid in prefixRange(bytes)) {
                if (tokens[tid].size != bytes.size) mark(tid, STRONG_MATCH)
            }
        }
        if (bytes.size >= 5 && bytes.last() in ENDINGS) {
            val stem = String(bytes, 0, bytes.size - 1, Charsets.UTF_8)
            tokenIDs[stem]?.let { mark(it, STRONG_MATCH) }
        }
        if (word.firstOrNull()?.isDigit() == true) return out
        val edits = if (bytes.size < 6) 0 else 2
        if (edits > 0) {
            for (tid in fuzzyCandidates(bytes, edits, typing)) {
                val target = tokens[tid]
                var dist = osa(bytes, target, edits)
                if (typing && dist > 0) dist = min(dist, prefixOsa(bytes, target, edits))
                if (dist in 1..edits) mark(tid, min(0.85f, 1.0f - dist.toFloat() / bytes.size))
            }
        } else if (bytes.size >= 3) {
            for (tid in fuzzyCandidates(bytes, 2, typing)) {
                val target = tokens[tid]
                if (target.contentEquals(bytes)) continue
                var sim = SearchRank.jaroWinkler(bytes, target)
                if (typing && target.size > bytes.size) {
                    sim = max(sim, SearchRank.jaroWinkler(bytes, target.copyOf(bytes.size)))
                }
                if (sim >= AppConfig.SEARCH_SHORT_WORD_JARO_WINKLER) mark(tid, min(0.85f, sim.toFloat() - 0.1f))
            }
        }
        return out
    }

    private fun prefixRange(prefix: ByteArray): List<Int> {
        var lo = 0
        var hi = sortedTokens.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (compareBytes(tokens[sortedTokens[mid]], prefix) < 0) lo = mid + 1 else hi = mid
        }
        val out = ArrayList<Int>()
        var idx = lo
        while (idx < sortedTokens.size && startsWithBytes(tokens[sortedTokens[idx]], prefix)) {
            out.add(sortedTokens[idx++])
        }
        return out
    }

    private fun fuzzyCandidates(word: ByteArray, edits: Int, typing: Boolean): List<Int> {
        val grams = trigramsOf(word).toHashSet()
        if (grams.isEmpty()) return emptyList()
        val counts = HashMap<Int, Int>()
        for (g in grams) {
            val list = trigrams[g] ?: continue
            for (tid in list) counts[tid] = (counts[tid] ?: 0) + 1
        }
        val need = max(1, grams.size - 3 * edits)
        val out = ArrayList<Int>()
        for ((tid, shared) in counts) {
            if (shared < need) continue
            val len = tokens[tid].size
            if (if (typing) len + edits >= word.size else abs(len - word.size) <= edits) out.add(tid)
        }
        return out
    }

    companion object {
        private const val STRONG_MATCH = 0.9f
        private val INITIAL_REGEX = Regex("""(^|[\s.])\p{L}\.""")
        private val ENDINGS = setOf('a'.code.toByte(), 'u'.code.toByte(), 'e'.code.toByte())
        private val APOSTROPHES = setOf('\'', '\u2018', '\u2019', '\u02BB', '\u02BC', '`', '\u00B4', '\u02B9')
        val SOFT_WORDS: Set<String> = listOf("ташкент", "toshkent", "tashkent", "dam", "uy").mapTo(HashSet()) { fold(it) }
        val STREET_WORDS: Set<String> = (AddressBook.NOISE - SOFT_WORDS) +
            listOf("ulitsasi", "avenue", "prospekt", "prospekti", "shassesi", "berk", "atish", "tor", "kuchasi", "proezd", "bulvar", "bulvari").map { fold(it) }
        private val KIND_WORDS: Map<String, Venue.Kind> = buildMap {
            for ((k, ws) in VenueBook.foldedKindWords) {
                for (w in ws) putIfAbsent(w, k)
            }
        }

        fun fold(text: String, uzbekU: Boolean = true): String {
            val prep = StringBuilder(text.length)
            var prev: Char? = null
            for (ch in text.lowercase(Locale.ROOT)) {
                if (ch in APOSTROPHES && prev != null) {
                    if (prev == 'о') { prep.setCharAt(prep.length - 1, 'ў'); prev = null; continue }
                    if (prev == 'г') { prep.setCharAt(prep.length - 1, 'ғ'); prev = null; continue }
                }
                prep.append(ch)
                prev = ch
            }
            var res = AddressBook.fold(prep.toString(), uzbekU)
            if ("dj" in res) res = res.replace("dj", "j")
            if ("kh" in res) res = res.replace("kh", "h")
            return res
        }

        fun words(text: String, uzbekU: Boolean = true): List<String> =
            fold(text, uzbekU).split(' ').filter { it.isNotEmpty() }

        private fun variants(text: String): List<List<String>> {
            val out = ArrayList<List<String>>(3)
            val first = words(text, true)
            out.add(first)
            val plainO = words(text, false)
            if (plainO != first) out.add(plainO)
            if ('ё' in text || 'Ё' in text) {
                val plainE = words(text.replace('ё', 'е').replace('Ё', 'Е'), true)
                if (plainE !in out) out.add(plainE)
            }
            return out
        }

        fun sameStreet(left: String, right: String): Boolean =
            left == right || streetBase(left) == streetBase(right)

        fun streetBase(name: String): String =
            fold(name).split(' ').filter { it.isNotEmpty() && it !in STREET_WORDS }.joinToString(" ") { w ->
                if (w.length > 4 && w.last() in "aeiouy") w.dropLast(1) else w
            }

        private fun urbanKey(pt: GeoPoint): Long {
            val step = AppConfig.SEARCH_URBAN_CELL_DEGREES
            val r = floor(pt.lat / step).toInt()
            val c = floor(pt.lon / step).toInt()
            return (r.toLong() shl 32) or (c.toLong() and 0xFFFF_FFFFL)
        }

        private fun trigramsOf(word: ByteArray): IntArray {
            val n = word.size + 1
            if (n < 3) return IntArray(0)
            val out = IntArray(n - 2)
            for (i in 0 until out.size) {
                val b0 = if (i == 0) 1 else (word[i - 1].toInt() and 0xFF)
                val b1 = word[i].toInt() and 0xFF
                val b2 = word[i + 1].toInt() and 0xFF
                out[i] = (b0 shl 16) or (b1 shl 8) or b2
            }
            return out
        }

        private fun compareBytes(a: ByteArray, b: ByteArray): Int {
            val n = min(a.size, b.size)
            for (i in 0 until n) {
                val d = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
                if (d != 0) return d
            }
            return a.size - b.size
        }

        private fun startsWithBytes(target: ByteArray, prefix: ByteArray): Boolean {
            if (target.size < prefix.size) return false
            for (i in prefix.indices) if (target[i] != prefix[i]) return false
            return true
        }

        fun osa(a: ByteArray, b: ByteArray, limit: Int): Int {
            if (abs(a.size - b.size) > limit) return limit + 1
            return osaTable(a, b, limit).first
        }

        fun prefixOsa(a: ByteArray, b: ByteArray, limit: Int): Int =
            osaTable(a, b, limit).second

        private fun osaTable(a: ByteArray, b: ByteArray, limit: Int): Pair<Int, Int> {
            val n = a.size
            val m = b.size
            if (n == 0) return m to 0
            if (m == 0) return n to n
            var prev2 = IntArray(m + 1)
            var prev = IntArray(m + 1) { it }
            var cur = IntArray(m + 1)
            for (i in 1..n) {
                cur[0] = i
                var rowMin = i
                for (j in 1..m) {
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    var v = min(min(prev[j] + 1, cur[j - 1] + 1), prev[j - 1] + cost)
                    if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                        v = min(v, prev2[j - 2] + 1)
                    }
                    cur[j] = v
                    if (v < rowMin) rowMin = v
                }
                if (rowMin > limit) return (limit + 1) to (limit + 1)
                val tmp = prev2; prev2 = prev; prev = cur; cur = tmp
            }
            var tail = limit + 1
            if (n <= m) {
                for (j in n..m) if (prev[j] < tail) tail = prev[j]
            } else {
                tail = prev[m]
            }
            return min(prev[m], limit + 1) to min(tail, limit + 1)
        }
    }
}
