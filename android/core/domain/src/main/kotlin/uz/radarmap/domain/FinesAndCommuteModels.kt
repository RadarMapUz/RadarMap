package uz.radarmap.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.tan

/**
 * Пришедшие штрафы, SMS-парсер (`FineTextParser`), сверка с проездами (`FineMatch`),
 * сроки оплаты (`FineDeadline`), NOAA восход/закат (`Sun`), дорога на работу (`Commute`),
 * журнал заправок/зарядок и ТО (`CarModels`).
 */
enum class FineSourceKind(val wire: String) {
    MANUAL("manual"),
    PASTED("pasted");

    companion object {
        fun fromWire(raw: String?): FineSourceKind = entries.firstOrNull { it.wire == raw } ?: MANUAL
    }
}

@Serializable
data class FineLink(
    @SerialName("tripID") val tripId: Double? = null,
    @SerialName("passID") val passId: String? = null,
    val dayEpochSec: Double? = null,
    val riskMoved: Double? = null,
    val paidAdded: Double? = null,
) {
    sealed class Kind {
        data class Pass(val tripId: Double, val passId: String) : Kind()
        data class Day(val dayEpochSec: Double) : Kind()
        data object Unknown : Kind()
    }

    val kind: Kind
        get() = when {
            tripId != null && passId != null -> Kind.Pass(tripId, passId)
            dayEpochSec != null -> Kind.Day(dayEpochSec)
            else -> Kind.Unknown
        }
}

@Serializable
data class ReceivedFine(
    val id: String,
    @SerialName("addedAt") val addedAtEpochSec: Double,
    @SerialName("violationAt") val violationAtEpochSec: Double? = null,
    val timeKnown: Boolean? = null,
    val place: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val speedKmh: Int? = null,
    val limitKmh: Int? = null,
    val amount: Double? = null,
    val resolution: String? = null,
    @SerialName("issuedAt") val issuedAtEpochSec: Double? = null,
    @SerialName("dueAt") val dueAtEpochSec: Double? = null,
    @SerialName("paidAt") val paidAtEpochSec: Double? = null,
    val source: String? = null,
    val link: FineLink? = null,
    @SerialName("reminderAt") val reminderAtEpochSec: Double? = null,
) {
    val sourceKind: FineSourceKind get() = FineSourceKind.fromWire(source)
    val isPaid: Boolean get() = paidAtEpochSec != null
    val coordinate: GeoPoint? get() = if (lat != null && lon != null) GeoPoint(lat, lon) else null
    val matchQuery: FineMatch.Query?
        get() = violationAtEpochSec?.let {
            FineMatch.Query(it, timeKnown == true, place, lat, lon, speedKmh)
        }
}

object FineDeadline {
    data class Terms(
        val dueDate: LocalDate,
        val dueIsOfficial: Boolean,
        val discountUntil: LocalDate?,
        val discountedAmount: Double?,
    )

    sealed class Status {
        data object Paid : Status()
        data class Discount(val until: LocalDate) : Status()
        data class Due(val until: LocalDate) : Status()
        data class Overdue(val since: LocalDate) : Status()
        data object Unknown : Status()
    }

    fun terms(fine: ReceivedFine, zone: ZoneId = ZoneId.systemDefault()): Terms? {
        val base = (fine.issuedAtEpochSec ?: fine.violationAtEpochSec)?.let { CalendarBounds.localDate(it, zone) }
        val official = fine.dueAtEpochSec?.let { CalendarBounds.localDate(it, zone) }
        val due = official ?: base?.plusDays(AppConfig.FINE_PAYMENT_DAYS.toLong()) ?: return null
        val discountUntil = if (base != null && AppConfig.FINE_DISCOUNT_DAYS > 0 && AppConfig.FINE_DISCOUNT_SHARE > 0.0) {
            base.plusDays(AppConfig.FINE_DISCOUNT_DAYS.toLong()).takeIf { it.isBefore(due) }
        } else null
        val discounted = if (discountUntil != null) {
            fine.amount?.let { round(it * (1.0 - AppConfig.FINE_DISCOUNT_SHARE)) }
        } else null
        return Terms(due, official != null, discountUntil, discounted)
    }

    fun status(fine: ReceivedFine, nowEpochSec: Double, zone: ZoneId = ZoneId.systemDefault()): Status {
        if (fine.isPaid) return Status.Paid
        val t = terms(fine, zone) ?: return Status.Unknown
        val today = CalendarBounds.localDate(nowEpochSec, zone)
        if (t.discountUntil != null && !today.isAfter(t.discountUntil)) return Status.Discount(t.discountUntil)
        if (!today.isAfter(t.dueDate)) return Status.Due(t.dueDate)
        return Status.Overdue(t.dueDate)
    }
}

data class FineDraft(
    var looksLikeFine: Boolean = false,
    var date: Field<Day>? = null,
    var time: Field<Clock>? = null,
    var issued: Field<Day>? = null,
    var due: Field<Day>? = null,
    var speedKmh: Field<Int>? = null,
    var limitKmh: Field<Int>? = null,
    var amount: Field<Double>? = null,
    var resolution: Field<String>? = null,
    var place: Field<String>? = null,
) {
    data class Field<T>(val value: T, val sure: Boolean)
    data class Day(val year: Int, val month: Int, val day: Int) {
        fun toLocalDate(): LocalDate = LocalDate.of(year, month, day)
    }
    data class Clock(val hour: Int, val minute: Int)
}

object FineTextParser {
    private val fineSignal = Regex(
        "штраф|jarima|жарима|постановлени|qaror|қарор|нарушени|qoidabuzarlik|қоидабузарлик|" +
            "huquqbuzarlik|ҳуқуқбузарлик|пдд|yhxb|йҳхб|гибдд|губдд|превышени|скорост|tezlik|тезлик|" +
            "радар|radar|фото.?видео|foto.?video|бхм|bhm|брв|km/soat|км/соат|км/ч|km/h",
        RegexOption.IGNORE_CASE,
    )
    private val plates = Regex(
        "(?<![\\p{L}\\d])\\d{2}\\s?(?:[A-ZА-Я]\\s?\\d{3}\\s?[A-ZА-Я]{2}|\\d{3}\\s?(?!СУМ|СЎМ|SUM|UZS)[A-ZА-Я]{3})(?![\\p{L}\\d])",
    )
    private val numericDate = Regex("(?<![\\d.])(\\d{1,2})[./-](\\d{1,2})[./-](\\d{4}|\\d{2})(?![\\d])")
    private val isoDate = Regex("(?<![\\d.])(\\d{4})-(\\d{2})-(\\d{2})(?![\\d])")
    private val wordDate = Regex("(?<!\\d)(\\d{1,2})\\s*[-–]?\\s*([\\p{L}]{3,10})\\s+(\\d{4})(?!\\d)", RegexOption.IGNORE_CASE)
    private val clockPattern = Regex("(?<![\\d:])([01]?\\d|2[0-3]):([0-5]\\d)(?::[0-5]\\d)?(?![\\d:])")
    private val speedPattern = Regex("(?<![\\d.,])(\\d{2,3})\\s*(?:км\\s*/\\s*ч(?:ас)?|км\\s*/\\s*соат|km\\s*/\\s*h|km\\s*/\\s*soat|kmh)(?![\\p{L}])", RegexOption.IGNORE_CASE)
    private val limitBefore = Regex("огранич|разреш|допуст|ruxsat|рухсат|cheklov|чеклов|лимит|limit|belgilangan|белгиланган", RegexOption.IGNORE_CASE)
    private val excessBefore = Regex("(?:превышени|превысил)[^\\d]{0,30}\\sна\\s*$", RegexOption.IGNORE_CASE)
    private val excessAfter = Regex("^\\s*(?:ga|га)?\\s*(?:ortiq|ортиқ|oshirgan|оширган)", RegexOption.IGNORE_CASE)
    private val speedBefore = Regex("скорост|tezlik|тезлик|двигал|harakatlan|ҳаракатлан|фактическ|oshirgan|оширган", RegexOption.IGNORE_CASE)
    private val moneyPattern = Regex("(?<![\\d.,])(\\d{1,3}(?:[ .,'’]\\d{3})+|\\d{4,10})(?:[.,]\\d{1,2})?\\s*(?:сум|сўм|so[ʻʼ'‘’`´]?m|sum(?!m)|uzs)(?![\\p{L}])", RegexOption.IGNORE_CASE)
    private val labeledNumber = Regex("(?:сумм\\w*(?:\\s+штраф\\w*)?|jarima\\s+miqdori|жарима\\s+миқдори|к\\s+оплате|to[ʻʼ'‘’`´]?lov\\s+summasi|тўлов\\s+суммаси)\\s*[:\\-—]?\\s*(\\d{1,3}(?:[ .,'’]\\d{3})+|\\d{4,10})(?![\\d])", RegexOption.IGNORE_CASE)
    private val amountLabel = Regex("сумм|штраф|jarima|жарима|miqdor|миқдор|к\\s+оплате|итого|to[ʻʼ'‘’`´]?lov|тўлов", RegexOption.IGNORE_CASE)
    private val discountBefore = Regex("скидк|льгот|chegirma|чегирма|%", RegexOption.IGNORE_CASE)
    private val brvPattern = Regex("(?<![\\d])(\\d{1,2})\\s*(?:брв|bhm|бхм)(?![\\p{L}])", RegexOption.IGNORE_CASE)
    private val resolutionLabeled = Regex("(?:постановлени\\w*|qaror\\w*|қарор\\w*|протокол\\w*|bayonnoma\\w*|баённома\\w*|уин|uin)\\s*(?:серии\\s*)?(?:№|n[º°o]?\\.?|номер|raqami|рақами|#)?\\s*[:\\-]?\\s*([A-ZА-ЯЁa-zа-яё]{0,4}[\\s-]?\\d[\\d\\s-]{3,24}\\d)(?![\\d])", RegexOption.IGNORE_CASE)
    private val resolutionNumbered = Regex("(?:№|N[º°o]?\\.)\\s*([A-ZА-ЯЁ0-9][A-ZА-ЯЁ0-9\\-/]{4,30})")
    private val dueBefore = Regex("срок\\w*\\s+(?:уплат|оплат)|(?:оплат|уплат)\\w*(?:\\s+\\S+)?\\s+до\\s*:?\\s*$|\\bдо\\s*:?\\s*$|muddat|муддат", RegexOption.IGNORE_CASE)
    private val dueAfter = Regex("^\\s*(?:й\\.|y\\.|yil\\w*|йил\\w*)?\\s*(?:gacha|гача)", RegexOption.IGNORE_CASE)
    private val issuedBefore = Regex("(?:№|n[º°o]?\\.|постановлени\\w*|qaror\\w*|қарор\\w*)[^\\n]{0,30}\\s(?:от|dan|дан)\\s*$|дата\\s+постановлени|вынесен|qaror\\s+sanasi|қарор\\s+санаси", RegexOption.IGNORE_CASE)
    private val violationBefore = Regex("нарушени|зафиксир|sodir|содир|qayd|қайд|aniqlan|аниқлан|время|vaqt|вақт", RegexOption.IGNORE_CASE)
    private val placeLabel = Regex("(?:по\\s+адресу|адрес\\w*|место\\s+(?:нарушени|совершени)\\w*|manzil\\w*|манзил\\w*|sodir\\s+etilgan\\s+joy\\w*|содир\\s+этилган\\s+жой\\w*)\\s*[:\\-—]?\\s*([^\\n;!]{3,120})", RegexOption.IGNORE_CASE)

    private val monthStems = listOf(
        listOf("январ", "yanvar"), listOf("феврал", "fevral"), listOf("март", "mart"),
        listOf("апрел", "aprel"), listOf("мая", "май", "may"), listOf("июн", "iyun"),
        listOf("июл", "iyul"), listOf("август", "avgust"), listOf("сентябр", "sentabr", "sentyabr"),
        listOf("октябр", "oktabr", "oktyabr"), listOf("ноябр", "noyabr"), listOf("декабр", "dekabr"),
    )

    fun parse(text: String): FineDraft {
        val draft = FineDraft()
        val source = text
            .replace('\u00A0', ' ')
            .replace('\u202F', ' ')
            .replace('\u2009', ' ')
            .replace('\u2007', ' ')
        if (!fineSignal.containsMatchIn(source)) return draft
        draft.looksLikeFine = true

        val buf = StringBuilder(source)
        for (m in plates.findAll(buf.toString()).toList()) mask(buf, m.range)

        parseDates(buf, draft)
        parseSpeeds(buf, draft)
        parseAmounts(buf, draft)
        parseResolution(buf, draft)
        placeLabel.find(buf.toString())?.let { m ->
            val cleaned = m.groupValues[1].trim(' ', ',', '.', '-', '—')
            if (cleaned.any { it.isLetter() }) draft.place = FineDraft.Field(cleaned.take(120), true)
        }
        return draft
    }

    private enum class DateRole { DUE, ISSUED, VIOLATION, PLAIN }
    private data class FoundDate(val range: IntRange, val day: FineDraft.Day, val role: DateRole, var clock: FineDraft.Clock? = null)

    private fun parseDates(buf: StringBuilder, draft: FineDraft) {
        val str = buf.toString()
        val dates = ArrayList<FoundDate>()
        for (m in numericDate.findAll(str)) {
            val d = validDay(m.groupValues[1].toIntOrNull() ?: 0, m.groupValues[2].toIntOrNull() ?: 0, m.groupValues[3].toIntOrNull() ?: 0) ?: continue
            dates.add(FoundDate(m.range, d, dateRole(m.range, str)))
        }
        for (m in isoDate.findAll(str)) {
            val d = validDay(m.groupValues[3].toIntOrNull() ?: 0, m.groupValues[2].toIntOrNull() ?: 0, m.groupValues[1].toIntOrNull() ?: 0) ?: continue
            dates.add(FoundDate(m.range, d, dateRole(m.range, str)))
        }
        for (m in wordDate.findAll(str)) {
            val mw = m.groupValues[2].lowercase()
            val monthIdx = monthStems.indexOfFirst { stems -> stems.any { mw.startsWith(it) } }
            if (monthIdx < 0) continue
            val d = validDay(m.groupValues[1].toIntOrNull() ?: 0, monthIdx + 1, m.groupValues[3].toIntOrNull() ?: 0) ?: continue
            dates.add(FoundDate(m.range, d, dateRole(m.range, str)))
        }
        dates.sortBy { it.range.first }
        for (fd in dates) mask(buf, fd.range)

        val looseClocks = ArrayList<FineDraft.Clock>()
        for (m in clockPattern.findAll(buf.toString()).toList()) {
            val clock = FineDraft.Clock(m.groupValues[1].toInt(), m.groupValues[2].toInt())
            val nearest = dates.minByOrNull { rangeGap(it.range, m.range) }
            if (nearest != null && rangeGap(nearest.range, m.range) <= 25 && nearest.clock == null) {
                nearest.clock = clock
            } else {
                looseClocks.add(clock)
            }
            mask(buf, m.range)
        }

        val labeled = dates.filter { it.role == DateRole.VIOLATION }
        val plain = dates.filter { it.role == DateRole.PLAIN }
        var chosen: FoundDate? = null
        var sure = false
        if (labeled.isNotEmpty()) {
            chosen = labeled.first()
            sure = labeled.size == 1
        } else if (plain.isNotEmpty()) {
            val timed = plain.filter { it.clock != null }
            if (timed.size == 1) {
                chosen = timed.first()
                sure = true
            } else {
                chosen = timed.firstOrNull() ?: plain.first()
                sure = false
            }
        }
        if (chosen != null) {
            draft.date = FineDraft.Field(chosen.day, sure)
            chosen.clock?.let { draft.time = FineDraft.Field(it, sure) }
        }
        if (draft.time == null && looseClocks.size == 1 && (chosen != null || dates.isEmpty())) {
            draft.time = FineDraft.Field(looseClocks.first(), false)
        }
        dates.filter { it.role == DateRole.ISSUED }.let { list ->
            if (list.isNotEmpty()) draft.issued = FineDraft.Field(list.first().day, list.size == 1)
        }
        dates.filter { it.role == DateRole.DUE }.let { list ->
            if (list.isNotEmpty()) draft.due = FineDraft.Field(list.first().day, list.size == 1)
        }
    }

    private fun parseSpeeds(buf: StringBuilder, draft: FineDraft) {
        val speeds = ArrayList<Int>()
        val limits = ArrayList<Int>()
        val excess = ArrayList<Int>()
        val plain = ArrayList<Int>()
        val str = buf.toString()
        for (m in speedPattern.findAll(str).toList()) {
            val v = m.groupValues[1].toIntOrNull() ?: continue
            if (v !in 5..300) continue
            val before = ctxBefore(m.range, str, 30)
            val after = ctxAfter(m.range, str, 12)
            when {
                excessBefore.containsMatchIn(before) || excessAfter.containsMatchIn(after) -> excess.add(v)
                limitBefore.containsMatchIn(before) -> limits.add(v)
                speedBefore.containsMatchIn(before) -> speeds.add(v)
                else -> plain.add(v)
            }
            mask(buf, m.range)
        }
        if (speeds.isNotEmpty()) draft.speedKmh = FineDraft.Field(speeds.first(), speeds.size == 1)
        if (limits.isNotEmpty()) draft.limitKmh = FineDraft.Field(limits.first(), limits.size == 1)
        if (draft.speedKmh == null && plain.size == 1 && draft.limitKmh?.value != plain[0]) {
            draft.speedKmh = FineDraft.Field(plain[0], false)
        } else if (draft.speedKmh == null && draft.limitKmh == null && plain.size == 2) {
            val hi = plain.max()
            val lo = plain.min()
            if (hi > lo) {
                draft.speedKmh = FineDraft.Field(hi, false)
                draft.limitKmh = FineDraft.Field(lo, false)
            }
        }
        if (draft.speedKmh == null && excess.size == 1 && draft.limitKmh != null) {
            draft.speedKmh = FineDraft.Field(draft.limitKmh!!.value + excess[0], false)
        }
    }

    private fun parseAmounts(buf: StringBuilder, draft: FineDraft) {
        val labeled = ArrayList<Double>()
        val plain = ArrayList<Double>()
        var estimated: Double? = null
        val str = buf.toString()
        for (m in moneyPattern.findAll(str).toList()) {
            val v = digitsNumber(m.groupValues[1])
            if (v != null && v in 10_000.0..200_000_000.0) {
                val before = ctxBefore(m.range, str, 30)
                if (!discountBefore.containsMatchIn(before)) {
                    if (amountLabel.containsMatchIn(before)) labeled.add(v) else plain.add(v)
                }
            }
            mask(buf, m.range)
        }
        for (m in labeledNumber.findAll(buf.toString()).toList()) {
            val v = digitsNumber(m.groupValues[1])
            if (v != null && v in 10_000.0..200_000_000.0) {
                labeled.add(v)
                m.groups[1]?.range?.let { mask(buf, it) }
            }
        }
        for (m in brvPattern.findAll(buf.toString()).toList()) {
            val c = m.groupValues[1].toIntOrNull()
            if (c != null && c in 1..50) {
                estimated = c * FineSchedule.BRV
                mask(buf, m.range)
            }
        }
        when {
            labeled.isNotEmpty() -> draft.amount = FineDraft.Field(labeled.first(), labeled.toSet().size == 1)
            plain.isNotEmpty() -> draft.amount = FineDraft.Field(plain.max(), plain.toSet().size == 1)
            estimated != null -> draft.amount = FineDraft.Field(estimated, false)
        }
    }

    private fun parseResolution(buf: StringBuilder, draft: FineDraft) {
        val str = buf.toString()
        for ((rx, sure) in listOf(resolutionLabeled to true, resolutionNumbered to false)) {
            for (m in rx.findAll(str)) {
                val value = m.groupValues[1].trim().replace(Regex("\\s+"), " ").trim(' ', '-', '/', '.')
                if (value.count { it.isDigit() } >= 5) {
                    draft.resolution = FineDraft.Field(value, sure)
                    m.groups[1]?.range?.let { mask(buf, it) }
                    return
                }
            }
        }
    }

    private fun validDay(day: Int, month: Int, year: Int): FineDraft.Day? {
        val y = if (year < 100) 2000 + year else year
        if (y !in 2000..2099 || month !in 1..12 || day < 1) return null
        return try {
            LocalDate.of(y, month, day)
            FineDraft.Day(y, month, day)
        } catch (_: Exception) {
            null
        }
    }

    private fun dateRole(range: IntRange, str: String): DateRole {
        val before = ctxBefore(range, str, 40)
        val after = ctxAfter(range, str, 16)
        return when {
            dueBefore.containsMatchIn(before) || dueAfter.containsMatchIn(after) -> DateRole.DUE
            issuedBefore.containsMatchIn(before) -> DateRole.ISSUED
            violationBefore.containsMatchIn(before) -> DateRole.VIOLATION
            else -> DateRole.PLAIN
        }
    }

    private fun digitsNumber(raw: String): Double? {
        val d = raw.filter { it.isDigit() }
        return if (d.isEmpty() || d.length > 10) null else d.toDoubleOrNull()
    }

    private fun mask(buf: StringBuilder, range: IntRange) {
        for (i in range.first..min(range.last, buf.lastIndex)) buf.setCharAt(i, ' ')
    }

    private fun ctxBefore(range: IntRange, str: String, len: Int): String {
        val start = max(0, range.first - len)
        var chunk = str.substring(start, range.first)
        for (sep in listOf("\n", ";", "!", ". ")) {
            val cut = chunk.lastIndexOf(sep)
            if (cut >= 0) chunk = chunk.substring(cut + sep.length)
        }
        return chunk.lowercase()
    }

    private fun ctxAfter(range: IntRange, str: String, len: Int): String {
        val start = min(str.length, range.last + 1)
        val end = min(str.length, start + len)
        return str.substring(start, end).lowercase()
    }

    private fun rangeGap(a: IntRange, b: IntRange): Int = when {
        b.first > a.last -> b.first - a.last - 1
        a.first > b.last -> a.first - b.last - 1
        else -> 0
    }
}

object FinePlace {
    private val noise: Set<String> = listOf(
        "улица", "улицы", "проспект", "проспекта", "переулок", "шоссе", "массив", "мкр", "квартал",
        "дом", "район", "района", "область", "области", "город", "пересечение", "перекресток",
        "перекрёсток", "площадь", "напротив", "возле", "рядом", "около", "адрес", "адресу", "место",
        "ko‘chasi", "ko‘chalari", "ko‘chasida", "prospekti", "massivi", "mavzesi", "mahallasi",
        "kesishmasi", "chorraha", "tumani", "tuman", "shahri", "shahar", "viloyati", "oldi",
        "oldida", "qarshisi", "yonida", "bilan", "uy", "manzil", "km", "joy", "va",
    ).flatMap { AddressBook.fold(it).split(' ') }.filter { it.isNotEmpty() }.toSet()

    fun tokens(text: String): List<String> {
        val seen = LinkedHashSet<String>()
        for (w in AddressBook.fold(text).split(' ')) {
            if (w.isEmpty() || w in noise) continue
            val minLen = if (w.all { it.isDigit() }) 2 else 3
            if (w.length >= minLen) seen.add(w)
        }
        return seen.toList()
    }

    fun similarity(a: String, b: String): Double {
        val left = tokens(a)
        val right = tokens(b)
        if (left.isEmpty() || right.isEmpty()) return 0.0
        val (small, large) = if (left.size <= right.size) left to right else right to left
        val matched = small.filter { t -> large.any { same(t, it) } }
        if (matched.none { tok -> tok.any { it.isLetter() } }) return 0.0
        return matched.size.toDouble() / small.size.toDouble()
    }

    private fun same(a: String, b: String): Boolean {
        if (a == b) return true
        if (a.all { it.isDigit() } || b.all { it.isDigit() }) return false
        val (short, long) = if (a.length <= b.length) a to b else b to a
        if (short.length >= 4 && long.startsWith(short)) return true
        var pref = 0
        while (pref < short.length && a[pref] == b[pref]) pref++
        return pref >= 5
    }
}

object FineMatch {
    data class Query(
        val atEpochSec: Double,
        val timeKnown: Boolean,
        val place: String? = null,
        val lat: Double? = null,
        val lon: Double? = null,
        val speedKmh: Int? = null,
    )

    enum class Agreement { AGREES, UNKNOWN, DISAGREES }

    data class Candidate(
        val tripId: Double,
        val passId: String,
        val timeDelta: Double,
        val place: Agreement,
        val speed: Agreement,
    ) {
        val support: Int get() = (if (place == Agreement.AGREES) 1 else 0) + (if (speed == Agreement.AGREES) 1 else 0)
    }

    sealed class Result {
        data class Matched(val candidate: Candidate) : Result()
        data class Choose(val candidates: List<Candidate>) : Result()
        data class Day(val dayEpochSec: Double) : Result()
        data object None : Result()
    }

    fun match(
        query: Query,
        history: List<TripRecord>,
        days: List<TripDay>,
        taken: Set<String> = emptySet(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): Result {
        val found = candidates(query, history, taken, zone)
        if (found.isEmpty()) {
            val day = CalendarBounds.startOfDayEpochSec(query.atEpochSec, zone)
            return if (orphanOverPasses(day, history, days, zone) > 0) Result.Day(day) else Result.None
        }
        val best = found.maxOf { it.support }
        val leaders = found.filter { it.support == best }
        return if (best > 0 && leaders.size == 1) Result.Matched(leaders.first()) else Result.Choose(found)
    }

    fun candidates(
        query: Query,
        history: List<TripRecord>,
        taken: Set<String> = emptySet(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<Candidate> {
        val out = ArrayList<Candidate>()
        for (rec in history) {
            if (!inWindow(query, rec.startedAtEpochSec, rec.endedAtEpochSec, zone)) continue
            for (p in rec.passed) {
                if (p.id in taken) continue
                if (!inWindow(query, p.dateEpochSec, p.dateEpochSec, zone)) continue
                val place = placeAgreement(query, p)
                val speed = speedAgreement(query.speedKmh, p.speedKmh)
                if (place == Agreement.DISAGREES || speed == Agreement.DISAGREES) continue
                out.add(Candidate(rec.id, p.id, p.dateEpochSec - query.atEpochSec, place, speed))
            }
        }
        return out.sortedBy { abs(it.timeDelta) }
    }

    private fun inWindow(query: Query, start: Double, end: Double, zone: ZoneId): Boolean {
        if (query.timeKnown) {
            val w = AppConfig.FINE_MATCH_WINDOW_SECONDS
            return (start - query.atEpochSec) <= w && (query.atEpochSec - end) <= w
        }
        val day = CalendarBounds.startOfDayEpochSec(query.atEpochSec, zone)
        val next = day + 86_400.0
        return start < next && end >= day
    }

    fun placeAgreement(query: Query, pass: PassedCamera): Agreement {
        if (query.lat != null && query.lon != null && pass.lat != null && pass.lon != null) {
            val d = GeoMath.fastDistance(query.lat, query.lon, pass.lat, pass.lon)
            return if (d <= AppConfig.FINE_MATCH_PLACE_METERS) Agreement.AGREES else Agreement.DISAGREES
        }
        if (query.place != null && pass.location.isNotEmpty() &&
            FinePlace.similarity(query.place, pass.location) >= AppConfig.FINE_MATCH_PLACE_SIMILARITY
        ) return Agreement.AGREES
        return Agreement.UNKNOWN
    }

    fun speedAgreement(fineSpeed: Int?, passSpeed: Double): Agreement {
        val fs = fineSpeed ?: return Agreement.UNKNOWN
        val delta = fs.toDouble() - passSpeed
        return if (delta <= AppConfig.FINE_MATCH_SPEED_ABOVE_KMH && delta >= -AppConfig.FINE_MATCH_SPEED_BELOW_KMH) {
            Agreement.AGREES
        } else Agreement.DISAGREES
    }

    fun orphanOverPasses(dayEpochSec: Double, history: List<TripRecord>, days: List<TripDay>, zone: ZoneId): Int {
        val row = days.firstOrNull { it.dayEpochSec == dayEpochSec } ?: return 0
        val kept = history.filter { CalendarBounds.startOfDayEpochSec(it.startedAtEpochSec, zone) == dayEpochSec }
            .sumOf { rec ->
                rec.passed.count { p ->
                    val lim = p.limitKmh ?: return@count false
                    FineSchedule.fine(p.speedKmh - lim.toDouble()) > 0.0
                }
            }
        return max(0, row.overPasses - kept)
    }
}

/** Локальный расчёт восхода и заката по алгоритму NOAA (`Sun.swift`, точность ~2 мин). */
object Sun {
    private const val ZENITH_DEGREES = 90.833

    fun isDaytime(coordinate: GeoPoint?, nowEpochSec: Double, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        fun fallback(): Boolean = CalendarBounds.hourOfDay(nowEpochSec, zone) in 6..18
        if (coordinate == null) return fallback()
        val sunrise = lastEvent(true, coordinate, nowEpochSec, zone) ?: return fallback()
        val sunset = lastEvent(false, coordinate, nowEpochSec, zone) ?: return fallback()
        return sunrise > sunset
    }

    private fun lastEvent(rising: Boolean, coord: GeoPoint, nowEpochSec: Double, zone: ZoneId): Double? {
        val near = event(rising, coord, nowEpochSec, zone) ?: return null
        return listOf(near - 86_400.0, near, near + 86_400.0).filter { it <= nowEpochSec }.maxOrNull()
    }

    fun daylight(coord: GeoPoint, dateEpochSec: Double, zone: ZoneId = ZoneId.systemDefault()): Pair<Double, Double>? {
        val sr = event(true, coord, dateEpochSec, zone) ?: return null
        val ss = event(false, coord, dateEpochSec, zone) ?: return null
        return sr to ss
    }

    private fun event(rising: Boolean, coord: GeoPoint, dateEpochSec: Double, zone: ZoneId): Double? {
        val zdt = Instant.ofEpochSecond(dateEpochSec.toLong()).atZone(zone)
        val dayOfYear = zdt.dayOfYear.toDouble()
        fun rad(d: Double) = d * PI / 180.0
        fun deg(r: Double) = r * 180.0 / PI
        fun norm(v: Double, top: Double): Double {
            val m = v % top
            return if (m < 0.0) m + top else m
        }

        val lngHour = coord.lon / 15.0
        val t = if (rising) dayOfYear + (6.0 - lngHour) / 24.0 else dayOfYear + (18.0 - lngHour) / 24.0
        val meanAnomaly = 0.9856 * t - 3.289
        val trueLon = norm(meanAnomaly + 1.916 * sin(rad(meanAnomaly)) + 0.020 * sin(rad(2.0 * meanAnomaly)) + 282.634, 360.0)

        var ra = norm(deg(atan(0.91764 * tan(rad(trueLon)))), 360.0)
        ra += (floor(trueLon / 90.0) - floor(ra / 90.0)) * 90.0
        ra /= 15.0

        val sinDec = 0.39782 * sin(rad(trueLon))
        val cosDec = cos(asin(sinDec))
        val cosHour = (cos(rad(ZENITH_DEGREES)) - sinDec * sin(rad(coord.lat))) / (cosDec * cos(rad(coord.lat)))
        if (cosHour < -1.0 || cosHour > 1.0) return null

        val hourAngle = (if (rising) 360.0 - deg(acos(cosHour)) else deg(acos(cosHour))) / 15.0
        val localMean = hourAngle + ra - 0.06571 * t - 6.622
        val utHours = norm(localMean - lngHour, 24.0)

        val utcDate = Instant.ofEpochSecond(dateEpochSec.toLong()).atZone(ZoneOffset.UTC).toLocalDate()
        val midnightUtc = utcDate.atStartOfDay(ZoneOffset.UTC).toEpochSecond().toDouble()
        val candidate = midnightUtc + utHours * 3600.0
        return listOf(candidate - 86_400.0, candidate, candidate + 86_400.0)
            .minByOrNull { abs(it - dateEpochSec) }
    }
}

@Serializable
data class SavedPlace(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val lat: Double,
    val lon: Double,
    val kind: String = "favorite", // "home" | "work" | "favorite"
) {
    val coordinate: GeoPoint get() = GeoPoint(lat, lon)
}

@Serializable
data class ParkedCar(
    val lat: Double,
    val lon: Double,
    val parkedAtEpochSec: Double,
    val address: String? = null,
) {
    val coordinate: GeoPoint get() = GeoPoint(lat, lon)
}

@Serializable
data class EnergyEntry(
    val id: String,
    val dateEpochSec: Double,
    val energyKind: String, // "gasoline" | "methane" | "propane" | "electric"
    val volume: Double,     // л, м³ или кВт·ч
    val totalSum: Double,
    val odometerKm: Double? = null,
    val stationName: String? = null,
)

@Serializable
data class MaintenanceItem(
    val id: String,
    val title: String,
    val intervalKm: Int? = null,
    val intervalDays: Int? = null,
    val lastDoneKm: Double? = null,
    val lastDoneEpochSec: Double? = null,
) {
    fun remainingKm(currentOdometerKm: Double): Double? {
        val iv = intervalKm ?: return null
        val last = lastDoneKm ?: return null
        return (last + iv) - currentOdometerKm
    }
}

object CommuteStats {
    data class CommuteSummary(
        val direction: String, // "to_work" | "to_home"
        val medianSeconds: Double,
        val sampleCount: Int,
        val typicalDepartureMinute: Int,
    )

    fun summarize(
        history: List<TripRecord>,
        home: GeoPoint,
        work: GeoPoint,
        toWork: Boolean,
        zone: ZoneId = ZoneId.systemDefault(),
    ): CommuteSummary? {
        val from = if (toWork) home else work
        val to = if (toWork) work else home
        val matching = history.filter { rec ->
            if (rec.work == true) return@filter false
            val s = rec.startCoordinate ?: return@filter false
            val e = rec.endCoordinate ?: return@filter false
            GeoMath.fastDistance(s.lat, s.lon, from.lat, from.lon) <= AppConfig.COMMUTE_PLACE_RADIUS_METERS &&
                GeoMath.fastDistance(e.lat, e.lon, to.lat, to.lon) <= AppConfig.COMMUTE_PLACE_RADIUS_METERS
        }
        if (matching.size < AppConfig.COMMUTE_MIN_TRIPS) return null
        val durations = matching.map { it.movingDuration }.sorted()
        val median = durations[durations.size / 2]
        val depMinutes = matching.map {
            val zdt = Instant.ofEpochSecond(it.startedAtEpochSec.toLong()).atZone(zone)
            zdt.hour * 60 + zdt.minute
        }.sorted()
        return CommuteSummary(
            direction = if (toWork) "to_work" else "to_home",
            medianSeconds = median,
            sampleCount = matching.size,
            typicalDepartureMinute = depMinutes[depMinutes.size / 2],
        )
    }
}
