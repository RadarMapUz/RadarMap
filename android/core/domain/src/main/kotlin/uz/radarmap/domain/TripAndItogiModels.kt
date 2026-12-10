package uz.radarmap.domain

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNames
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Шкала штрафов РУз (КоАО ст. 128-3), рейтинг вождения, пожизненная статистика,
 * поездки, дневные агрегаты (`TripDayBook`), сводки периодов (`PeriodSummary`),
 * склейка (`TripMerge`) и JSON-бэкап (`TripBackup` — 1:1 совместимый с iOS).
 */
object FineSchedule {
    /** Базовая расчётная величина (БРВ), сум. */
    const val BRV: Double = 440_000.0

    /** Нештрафуемый допуск по КоАО РУз, км/ч. */
    const val TOLERANCE_KMH: Double = 5.0

    /** Сумма штрафа в сумах по превышению `overKmh = speed - limit`. */
    fun fine(overKmh: Double): Double {
        if (!overKmh.isFinite() || overKmh <= TOLERANCE_KMH) return 0.0
        return when {
            overKmh <= 20.0 -> 1.0 * BRV
            overKmh <= 40.0 -> 5.0 * BRV
            else -> 9.0 * BRV
        }
    }

    /** Ступень штрафа в БРВ (0, 1, 5, 9). */
    fun brvMultiplier(overKmh: Double): Int {
        if (!overKmh.isFinite() || overKmh <= TOLERANCE_KMH) return 0
        return when {
            overKmh <= 20.0 -> 1
            overKmh <= 40.0 -> 5
            else -> 9
        }
    }
}

enum class PassVerdict { CLEAN, EDGE, OVER, UNKNOWN }

object DrivingScore {
    data class Pass(val speedKmh: Double, val limitKmh: Int?)

    /**
     * Рейтинг поездки 0–100 (зеркало `DrivingScore.swift`).
     * Учитывает штрафуемые превышения, проезды «на грани» (+2..+5 км/ч) и плавность трека.
     */
    fun tripScore(passes: List<Pass>, trackSpeeds: List<Double> = emptyList()): Double {
        var score = 100.0
        for (p in passes) {
            val limit = p.limitKmh ?: continue
            val over = p.speedKmh - limit.toDouble()
            when {
                over > 40.0 -> score -= 35.0
                over > 20.0 -> score -= 22.0
                over > FineSchedule.TOLERANCE_KMH -> score -= 12.0
                over > AppConfig.CAMERA_OVERSPEED_WARN_MARGIN_KMH -> score -= 3.0
            }
        }
        // Небольшой штраф за резкие скачки скорости на треке (плавность)
        if (trackSpeeds.size >= 4) {
            var harsh = 0
            for (i in 1 until trackSpeeds.size) {
                val delta = kotlin.math.abs(trackSpeeds[i] - trackSpeeds[i - 1])
                if (delta > 30.0) harsh++
            }
            score -= min(10.0, harsh * 1.5)
        }
        return score.coerceIn(0.0, 100.0)
    }

    fun verdict(speedKmh: Double, limitKmh: Int?): PassVerdict {
        val lim = limitKmh ?: return PassVerdict.UNKNOWN
        val over = speedKmh - lim.toDouble()
        return when {
            over > FineSchedule.TOLERANCE_KMH -> PassVerdict.OVER
            over > AppConfig.CAMERA_OVERSPEED_WARN_MARGIN_KMH -> PassVerdict.EDGE
            else -> PassVerdict.CLEAN
        }
    }
}

@Serializable
data class LifetimeStats(
    val trips: Int = 0,
    val distanceMeters: Double = 0.0,
    val camerasPassed: Int = 0,
    val camerasInLimit: Int = 0,
    val savedFinesSum: Double = 0.0,
    val riskFinesSum: Double = 0.0,
    val cleanStreak: Int = 0,
    val bestStreak: Int = 0,
) {
    val isEmpty: Boolean
        get() = trips == 0 && distanceMeters == 0.0 && camerasPassed == 0

    fun recording(trip: TripRecord): LifetimeStats {
        var inLimit = 0
        var saved = 0.0
        var risk = 0.0
        for (p in trip.passed) {
            val lim = p.limitKmh ?: continue
            val fine = FineSchedule.fine(p.speedKmh - lim)
            if (fine > 0.0) {
                if (p.limitIsCertain && p.countsTowardFines) risk += fine
            } else {
                inLimit++
                if (p.limitIsCertain) saved += FineSchedule.BRV * 0.25
            }
        }
        val nextStreak = if (trip.isClean) cleanStreak + 1 else 0
        return copy(
            trips = trips + 1,
            distanceMeters = distanceMeters + trip.distanceMeters,
            camerasPassed = camerasPassed + trip.camerasPassed,
            camerasInLimit = camerasInLimit + inLimit,
            savedFinesSum = savedFinesSum + saved,
            riskFinesSum = riskFinesSum + risk,
            cleanStreak = nextStreak,
            bestStreak = max(bestStreak, nextStreak),
        )
    }

    /** Учёт продолжения уже записанной поездки после автосклейки остановки (без двойного счёта поездки). */
    fun recordingContinuation(leg: TripRecord): LifetimeStats {
        var inLimit = 0
        var saved = 0.0
        var risk = 0.0
        for (p in leg.passed) {
            val lim = p.limitKmh ?: continue
            val fine = FineSchedule.fine(p.speedKmh - lim)
            if (fine > 0.0) {
                if (p.limitIsCertain && p.countsTowardFines) risk += fine
            } else {
                inLimit++
                if (p.limitIsCertain) saved += FineSchedule.BRV * 0.25
            }
        }
        val nextStreak = if (leg.isClean) cleanStreak else 0
        return copy(
            distanceMeters = distanceMeters + leg.distanceMeters,
            camerasPassed = camerasPassed + leg.camerasPassed,
            camerasInLimit = camerasInLimit + inLimit,
            savedFinesSum = savedFinesSum + saved,
            riskFinesSum = riskFinesSum + risk,
            cleanStreak = nextStreak,
            bestStreak = max(bestStreak, nextStreak),
        )
    }
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class TripJam(
    @SerialName("at")
    @JsonNames("startSec")
    val startSec: Double = 0.0,
    val seconds: Double = 0.0,
    val lat: Double? = null,
    val lon: Double? = null,
)

@Serializable
data class OverLimitTally(
    val knownMeters: Double = 0.0,
    val overMeters: Double = 0.0,
) {
    operator fun plus(other: OverLimitTally) = OverLimitTally(
        knownMeters = knownMeters + other.knownMeters,
        overMeters = overMeters + other.overMeters,
    )

    val share: Double?
        get() = if (knownMeters >= 1000.0) (overMeters / knownMeters).coerceIn(0.0, 1.0) else null
}

@Serializable
data class PassedCamera(
    val id: String,
    @SerialName("cameraID") val cameraId: Int,
    val typeRaw: String,
    val location: String,
    val speedKmh: Double,
    @SerialName("date") val dateEpochSec: Double,
    val lat: Double? = null,
    val lon: Double? = null,
    val limitKmh: Int? = null,
    val roadLimitKmh: Int? = null,
    val limitAssumed: Boolean? = null,
    val courseDegrees: Double? = null,
    val speedAfterKmh: Double? = null,
    val fineDismissed: Boolean? = null,
    val finePaid: Boolean? = null,
    @SerialName("fineReceiptID") val fineReceiptId: String? = null,
    val fineAmount: Double? = null,
    val silent: Boolean? = null,
) {
    val kind: CameraType get() = CameraType.fromRaw(typeRaw)
    val coordinate: GeoPoint? get() = if (lat != null && lon != null) GeoPoint(lat, lon) else null
    val overLimitKmh: Double? get() = limitKmh?.let { speedKmh - it.toDouble() }
    val limitIsCertain: Boolean get() = limitKmh != null && limitAssumed != true
    val limitWasFloored: Boolean get() = roadLimitKmh != null && limitKmh != null && roadLimitKmh < limitKmh
    val brakeDepthKmh: Double? get() = speedAfterKmh?.let { it - speedKmh }
    val verdict: PassVerdict get() = DrivingScore.verdict(speedKmh, limitKmh)

    enum class FineOutcome { PENDING, PAID, DISMISSED }

    val fineOutcome: FineOutcome
        get() = when {
            finePaid == true -> FineOutcome.PAID
            fineDismissed == true -> FineOutcome.DISMISSED
            else -> FineOutcome.PENDING
        }

    val countsTowardFines: Boolean get() = fineOutcome == FineOutcome.PENDING

    val paidAmount: Double?
        get() {
            if (finePaid != true) return null
            if (fineAmount != null) return fineAmount
            val lim = limitKmh ?: return null
            if (!limitIsCertain) return null
            val f = FineSchedule.fine(speedKmh - lim.toDouble())
            return if (f > 0.0) f else null
        }
}

@Serializable
data class TripStop(
    val id: String,
    val lat: Double,
    val lon: Double,
    @SerialName("from") val fromEpochSec: Double,
    @SerialName("to") val toEpochSec: Double,
    val title: String? = null,
) {
    val duration: Double get() = max(0.0, toEpochSec - fromEpochSec)
    val coordinate: GeoPoint get() = GeoPoint(lat, lon)
}

data class TrackPoint(val lat: Double, val lon: Double, val speedKmh: Double)

data class CameraTally(val judged: Int, val clean: Int, val edge: Int, val over: Int)

@Serializable
data class TripRecord(
    val id: Double,
    @SerialName("startedAt") val startedAtEpochSec: Double,
    @SerialName("endedAt") val endedAtEpochSec: Double,
    val distanceMeters: Double,
    val maxSpeedKmh: Double,
    val passed: List<PassedCamera> = emptyList(),
    val endLat: Double? = null,
    val endLon: Double? = null,
    /** Плоский массив `[lat, lon, speed, ...]` (1:1 с iOS). */
    val track: List<Double>? = null,
    val score: Double? = null,
    val stops: List<TripStop>? = null,
    val endedManually: Boolean? = null,
    val batteryDropPercent: Int? = null,
    val startLat: Double? = null,
    val startLon: Double? = null,
    val work: Boolean? = null,
    val endedAtDestination: Boolean? = null,
    val jams: List<TripJam>? = null,
    val overLimit: OverLimitTally? = null,
) {
    val camerasPassed: Int get() = passed.size
    val jamSeconds: Double? get() = jams?.sumOf { it.seconds }
    val duration: Double get() = max(0.0, endedAtEpochSec - startedAtEpochSec)
    val stoppedDuration: Double get() = stops?.sumOf { it.duration } ?: 0.0
    val movingDuration: Double get() = max(0.0, duration - stoppedDuration)
    val averageSpeedKmh: Double get() = if (movingDuration > 0.0) distanceMeters / movingDuration * 3.6 else 0.0
    val hasTrack: Boolean get() = (track?.size ?: 0) >= 6

    val trackPoints: List<TrackPoint>
        get() {
            val t = track ?: return emptyList()
            if (t.size < 6) return emptyList()
            val out = ArrayList<TrackPoint>(t.size / 3)
            var i = 0
            while (i + 2 < t.size) {
                out.add(TrackPoint(t[i], t[i + 1], t[i + 2]))
                i += 3
            }
            return out
        }

    val startCoordinate: GeoPoint?
        get() {
            if (startLat != null && startLon != null) return GeoPoint(startLat, startLon)
            val first = trackPoints.firstOrNull() ?: return null
            return GeoPoint(first.lat, first.lon)
        }

    val endCoordinate: GeoPoint?
        get() = if (endLat != null && endLon != null) GeoPoint(endLat, endLon) else null

    val isClean: Boolean
        get() = passed.all { p ->
            val lim = p.limitKmh ?: return@all true
            FineSchedule.fine(p.speedKmh - lim.toDouble()) == 0.0
        }

    val cameraTally: CameraTally
        get() {
            var judged = 0
            var clean = 0
            var edge = 0
            var over = 0
            for (p in passed) {
                when (p.verdict) {
                    PassVerdict.CLEAN -> { judged++; clean++ }
                    PassVerdict.EDGE -> { judged++; edge++ }
                    PassVerdict.OVER -> { judged++; over++ }
                    PassVerdict.UNKNOWN -> Unit
                }
            }
            return CameraTally(judged, clean, edge, over)
        }

    sealed class Verdict {
        data class Risk(val sum: Double) : Verdict()
        data class Overspeed(val count: Int) : Verdict()
        data class Edge(val count: Int) : Verdict()
        data object Clean : Verdict()
        data object UnknownLimits : Verdict()
        data object NoCameras : Verdict()
    }

    val verdict: Verdict
        get() {
            val risk = TripHistory.fineRisk(passed)
            if (risk > 0.0) return Verdict.Risk(risk)
            val t = cameraTally
            if (t.over > 0) return Verdict.Overspeed(t.over)
            if (t.edge > 0) return Verdict.Edge(t.edge)
            if (t.judged > 0) return Verdict.Clean
            return if (passed.isEmpty()) Verdict.NoCameras else Verdict.UnknownLimits
        }
}

@Serializable
data class TripDay(
    /** Начало календарного дня в секундах с эпохи (UTC timestamp локальной полуночи). */
    @SerialName("day") val dayEpochSec: Double,
    val trips: Int = 0,
    val distanceMeters: Double = 0.0,
    val movingDuration: Double = 0.0,
    val cameraPasses: Int = 0,
    val cleanPasses: Int = 0,
    val overPasses: Int = 0,
    val edgePasses: Int? = null,
    val fineRisk: Double = 0.0,
    val finePaid: Double? = null,
    val maxSpeedKmh: Double = 0.0,
    val scoreSum: Double = 0.0,
    val scoreWeight: Double = 0.0,
    val overByHour: List<Int> = List(24) { 0 },
    val jamSeconds: Double? = null,
    val limitKnownMeters: Double? = null,
    val overLimitMeters: Double? = null,
) {
    val rating: Int?
        get() = if (scoreWeight > 0.0) round(scoreSum / scoreWeight).toInt() else null
}

/** Полуинтервал времени `[startEpochSec, endEpochSec)`. */
data class EpochInterval(val startEpochSec: Double, val endEpochSec: Double) {
    fun containsHalfOpen(epochSec: Double): Boolean = epochSec >= startEpochSec && epochSec < endEpochSec
}

object CalendarBounds {
    fun startOfDayEpochSec(epochSec: Double, zone: ZoneId = ZoneId.systemDefault()): Double {
        val ld = Instant.ofEpochSecond(epochSec.toLong()).atZone(zone).toLocalDate()
        return ld.atStartOfDay(zone).toEpochSecond().toDouble()
    }

    fun hourOfDay(epochSec: Double, zone: ZoneId = ZoneId.systemDefault()): Int =
        Instant.ofEpochSecond(epochSec.toLong()).atZone(zone).hour.coerceIn(0, 23)

    fun isSameDay(aEpochSec: Double, bEpochSec: Double, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val la = Instant.ofEpochSecond(aEpochSec.toLong()).atZone(zone).toLocalDate()
        val lb = Instant.ofEpochSecond(bEpochSec.toLong()).atZone(zone).toLocalDate()
        return la == lb
    }

    fun localDate(epochSec: Double, zone: ZoneId = ZoneId.systemDefault()): LocalDate =
        Instant.ofEpochSecond(epochSec.toLong()).atZone(zone).toLocalDate()

    fun dateToEpochSec(date: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Double =
        date.atStartOfDay(zone).toEpochSecond().toDouble()
}

object TripDayBook {
    fun folded(
        record: TripRecord,
        into: List<TripDay>,
        zone: ZoneId = ZoneId.systemDefault(),
        fixedKeyEpochSec: Double? = null,
    ): List<TripDay> {
        val key = fixedKeyEpochSec ?: CalendarBounds.startOfDayEpochSec(record.startedAtEpochSec, zone)
        val existing = into.firstOrNull { it.dayEpochSec == key } ?: TripDay(dayEpochSec = key)
        val countsEdge = existing.trips == 0 || existing.edgePasses != null
        var edge = if (countsEdge) (existing.edgePasses ?: 0) else null

        var trips = existing.trips + 1
        var dist = existing.distanceMeters + record.distanceMeters
        var moving = existing.movingDuration + record.movingDuration
        var camPasses = existing.cameraPasses + record.camerasPassed
        var maxSpd = max(existing.maxSpeedKmh, record.maxSpeedKmh)
        var sSum = existing.scoreSum
        var sWeight = existing.scoreWeight
        if (record.score != null) {
            val w = max(record.distanceMeters, 500.0)
            sSum += record.score * w
            sWeight += w
        }
        var jam = existing.jamSeconds
        if (record.jamSeconds != null) jam = (jam ?: 0.0) + record.jamSeconds!!
        var limKnown = existing.limitKnownMeters
        var ovLim = existing.overLimitMeters
        if (record.overLimit != null) {
            limKnown = (limKnown ?: 0.0) + record.overLimit.knownMeters
            ovLim = (ovLim ?: 0.0) + record.overLimit.overMeters
        }
        var clean = existing.cleanPasses
        var over = existing.overPasses
        var fineRisk = existing.fineRisk
        var finePaid = existing.finePaid
        val hours = existing.overByHour.toMutableList()
        while (hours.size < 24) hours.add(0)

        for (p in record.passed) {
            p.paidAmount?.let { finePaid = (finePaid ?: 0.0) + it }
            val lim = p.limitKmh ?: continue
            val fine = FineSchedule.fine(p.speedKmh - lim.toDouble())
            if (fine > 0.0) {
                over++
                if (p.limitIsCertain && p.countsTowardFines) fineRisk += fine
                val h = CalendarBounds.hourOfDay(p.dateEpochSec, zone)
                hours[h] = hours[h] + 1
            } else {
                clean++
                if (countsEdge && p.verdict == PassVerdict.EDGE) edge = (edge ?: 0) + 1
            }
        }

        val updated = TripDay(
            dayEpochSec = key,
            trips = trips,
            distanceMeters = dist,
            movingDuration = moving,
            cameraPasses = camPasses,
            cleanPasses = clean,
            overPasses = over,
            edgePasses = edge,
            fineRisk = fineRisk,
            finePaid = finePaid,
            maxSpeedKmh = maxSpd,
            scoreSum = sSum,
            scoreWeight = sWeight,
            overByHour = hours,
            jamSeconds = jam,
            limitKnownMeters = limKnown,
            overLimitMeters = ovLim,
        )
        return (into.filter { it.dayEpochSec != key } + updated).sortedByDescending { it.dayEpochSec }
    }

    fun rowKey(record: TripRecord, days: List<TripDay>, zone: ZoneId = ZoneId.systemDefault()): Double? {
        val key = CalendarBounds.startOfDayEpochSec(record.startedAtEpochSec, zone)
        if (days.any { it.dayEpochSec == key }) return key
        return days.filter { it.dayEpochSec <= record.startedAtEpochSec && (record.startedAtEpochSec - it.dayEpochSec) < 26 * 3600.0 }
            .maxByOrNull { it.dayEpochSec }?.dayEpochSec
    }

    fun unfolded(record: TripRecord, from: List<TripDay>, zone: ZoneId = ZoneId.systemDefault()): List<TripDay> {
        val key = rowKey(record, from, zone) ?: return from
        val existing = from.firstOrNull { it.dayEpochSec == key } ?: return from

        val trips = max(0, existing.trips - 1)
        if (trips == 0) return from.filter { it.dayEpochSec != key }.sortedByDescending { it.dayEpochSec }

        var dist = max(0.0, existing.distanceMeters - record.distanceMeters)
        var moving = max(0.0, existing.movingDuration - record.movingDuration)
        var camPasses = max(0, existing.cameraPasses - record.camerasPassed)
        var sSum = existing.scoreSum
        var sWeight = existing.scoreWeight
        if (record.score != null) {
            val w = max(record.distanceMeters, 500.0)
            sSum = max(0.0, sSum - record.score * w)
            sWeight = max(0.0, sWeight - w)
        }
        var jam = existing.jamSeconds
        if (record.jamSeconds != null && jam != null) jam = max(0.0, jam - record.jamSeconds!!)
        var limKnown = existing.limitKnownMeters
        var ovLim = existing.overLimitMeters
        if (record.overLimit != null) {
            if (limKnown != null) limKnown = max(0.0, limKnown - record.overLimit.knownMeters)
            if (ovLim != null) ovLim = max(0.0, ovLim - record.overLimit.overMeters)
        }
        var clean = existing.cleanPasses
        var over = existing.overPasses
        var edge = existing.edgePasses
        var fineRisk = existing.fineRisk
        var finePaid = existing.finePaid
        val hours = existing.overByHour.toMutableList()
        while (hours.size < 24) hours.add(0)

        for (p in record.passed) {
            p.paidAmount?.let { finePaid = max(0.0, (finePaid ?: 0.0) - it) }
            val lim = p.limitKmh ?: continue
            val fine = FineSchedule.fine(p.speedKmh - lim.toDouble())
            if (fine > 0.0) {
                over = max(0, over - 1)
                if (p.limitIsCertain && p.countsTowardFines) fineRisk = max(0.0, fineRisk - fine)
                val h = CalendarBounds.hourOfDay(p.dateEpochSec, zone)
                hours[h] = max(0, hours[h] - 1)
            } else {
                clean = max(0, clean - 1)
                if (p.verdict == PassVerdict.EDGE && edge != null) edge = max(0, edge - 1)
            }
        }

        val updated = existing.copy(
            trips = trips,
            distanceMeters = dist,
            movingDuration = moving,
            cameraPasses = camPasses,
            cleanPasses = clean,
            overPasses = over,
            edgePasses = edge,
            fineRisk = fineRisk,
            finePaid = finePaid,
            scoreSum = sSum,
            scoreWeight = sWeight,
            overByHour = hours,
            jamSeconds = jam,
            limitKnownMeters = limKnown,
            overLimitMeters = ovLim,
        )
        return (from.filter { it.dayEpochSec != key } + updated).sortedByDescending { it.dayEpochSec }
    }

    fun replaced(
        olds: List<TripRecord>,
        news: List<TripRecord>,
        inDays: List<TripDay>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<TripDay> {
        val first = olds.firstOrNull() ?: return inDays
        val key = rowKey(first, inDays, zone) ?: return inDays
        var res = inDays
        for (old in olds) res = unfolded(old, res, zone)
        for (n in news) res = folded(n, res, zone, fixedKeyEpochSec = key)
        return res
    }

    fun rebuilt(fromHistory: List<TripRecord>, zone: ZoneId = ZoneId.systemDefault()): List<TripDay> {
        var days = emptyList<TripDay>()
        for (rec in fromHistory.reversed()) {
            days = folded(rec, days, zone)
        }
        return days
    }

    /** Полуинтервал `[start, end)` — предотвращает двойной учёт полуночных границ. */
    fun daysIn(days: List<TripDay>, interval: EpochInterval): List<TripDay> =
        days.filter { interval.containsHalfOpen(it.dayEpochSec) }

    fun summary(days: List<TripDay>, interval: EpochInterval): PeriodSummary {
        var trips = 0
        var dist = 0.0
        var moving = 0.0
        var cameras = 0
        var clean = 0
        var over = 0
        var edge = 0
        var fineRisk = 0.0
        var finesPaid = 0.0
        var maxSpd = 0.0
        var sSum = 0.0
        var sWeight = 0.0
        val overByHour = IntArray(24)
        var jam: Double? = null
        var limKnown = 0.0
        var ovLim = 0.0
        var busiestDay: Double? = null
        var busiestKm = 0.0
        var activeDays = 0

        for (d in daysIn(days, interval)) {
            trips += d.trips
            dist += d.distanceMeters
            moving += d.movingDuration
            cameras += d.cameraPasses
            clean += d.cleanPasses
            over += d.overPasses
            edge += d.edgePasses ?: 0
            fineRisk += d.fineRisk
            finesPaid += d.finePaid ?: 0.0
            maxSpd = max(maxSpd, d.maxSpeedKmh)
            sSum += d.scoreSum
            sWeight += d.scoreWeight
            for (h in 0 until min(24, d.overByHour.size)) overByHour[h] += d.overByHour[h]
            if (d.jamSeconds != null) jam = (jam ?: 0.0) + d.jamSeconds
            limKnown += d.limitKnownMeters ?: 0.0
            ovLim += d.overLimitMeters ?: 0.0
            if (d.distanceMeters > busiestKm) {
                busiestKm = d.distanceMeters
                busiestDay = d.dayEpochSec
            }
            if (d.trips > 0) activeDays++
        }
        return PeriodSummary(
            trips = trips,
            distance = dist,
            movingDuration = moving,
            cameras = cameras,
            cleanPasses = clean,
            overPasses = over,
            edgePasses = edge,
            maxSpeedKmh = maxSpd,
            rating = if (sWeight > 0.0) round(sSum / sWeight).toInt() else null,
            fineRisk = fineRisk,
            finesPaid = finesPaid,
            busiestDayEpochSec = busiestDay,
            busiestDayKm = busiestKm / 1000.0,
            activeDays = activeDays,
            overByHour = overByHour.toList(),
            jamSeconds = jam,
            limitKnownMeters = limKnown,
            overLimitMeters = ovLim,
        )
    }
}

enum class StatsPeriod {
    DAY, WEEK, MONTH;

    fun interval(anchorEpochSec: Double, zone: ZoneId = ZoneId.systemDefault()): EpochInterval {
        val d = CalendarBounds.localDate(anchorEpochSec, zone)
        return when (this) {
            DAY -> EpochInterval(
                CalendarBounds.dateToEpochSec(d, zone),
                CalendarBounds.dateToEpochSec(d.plusDays(1), zone),
            )
            WEEK -> {
                val start = d.with(WeekFields.ISO.dayOfWeek(), 1)
                EpochInterval(
                    CalendarBounds.dateToEpochSec(start, zone),
                    CalendarBounds.dateToEpochSec(start.plusWeeks(1), zone),
                )
            }
            MONTH -> {
                val start = d.withDayOfMonth(1)
                EpochInterval(
                    CalendarBounds.dateToEpochSec(start, zone),
                    CalendarBounds.dateToEpochSec(start.plusMonths(1), zone),
                )
            }
        }
    }

    fun shifted(anchorEpochSec: Double, steps: Int, zone: ZoneId = ZoneId.systemDefault()): Double {
        val d = CalendarBounds.localDate(anchorEpochSec, zone)
        val next = when (this) {
            DAY -> d.plusDays(steps.toLong())
            WEEK -> d.plusWeeks(steps.toLong())
            MONTH -> d.plusMonths(steps.toLong())
        }
        return CalendarBounds.dateToEpochSec(next, zone)
    }

    fun previousInterval(anchorEpochSec: Double, zone: ZoneId = ZoneId.systemDefault()): EpochInterval =
        interval(shifted(anchorEpochSec, -1, zone), zone)

    fun canGoForward(anchorEpochSec: Double, nowEpochSec: Double, zone: ZoneId = ZoneId.systemDefault()): Boolean =
        interval(anchorEpochSec, zone).endEpochSec < interval(nowEpochSec, zone).endEpochSec
}

data class PeakBlock(val index: Int, val count: Int, val share: Double) {
    val title: String get() = String.format(Locale.US, "%02d:00–%02d:00", index * 4, (index * 4 + 4) % 24)
}

data class PeriodSummary(
    val trips: Int = 0,
    val distance: Double = 0.0,
    val movingDuration: Double = 0.0,
    val cameras: Int = 0,
    val cleanPasses: Int = 0,
    val overPasses: Int = 0,
    val edgePasses: Int = 0,
    val maxSpeedKmh: Double = 0.0,
    val rating: Int? = null,
    val fineRisk: Double = 0.0,
    val finesPaid: Double = 0.0,
    val topOverLocation: String? = null,
    val topOverCount: Int = 0,
    val busiestDayEpochSec: Double? = null,
    val busiestDayKm: Double = 0.0,
    val activeDays: Int = 0,
    val previousDistance: Double = 0.0,
    val previousOverPasses: Int = 0,
    val previousRating: Int? = null,
    val overByHour: List<Int> = List(24) { 0 },
    val periodComplete: Boolean = false,
    val jamSeconds: Double? = null,
    val limitKnownMeters: Double = 0.0,
    val overLimitMeters: Double = 0.0,
) {
    val isEmpty: Boolean get() = trips == 0
    val averageSpeedKmh: Double get() = if (movingDuration > 0.0) distance / movingDuration * 3.6 else 0.0
    val cleanShare: Double? get() {
        val total = cleanPasses + overPasses
        return if (total > 0) cleanPasses.toDouble() / total.toDouble() else null
    }
    val ratingDelta: Int? get() = if (rating != null && previousRating != null) rating - previousRating else null
    val overByBlock: List<Int>
        get() = (0 until 6).map { b -> (0 until 4).sumOf { overByHour.getOrElse(b * 4 + it) { 0 } } }
    val peakBlock: PeakBlock?
        get() {
            val blocks = overByBlock
            val top = blocks.withIndex().maxByOrNull { it.value } ?: return null
            if (top.value <= 0) return null
            val total = blocks.sum()
            return PeakBlock(top.index, top.value, if (total > 0) top.value.toDouble() / total else 0.0)
        }
}

data class DayBar(
    val dayEpochSec: Double,
    val km: Double = 0.0,
    val commuteKm: Double = 0.0,
    val trips: Int = 0,
    val overPasses: Int = 0,
    val edgePasses: Int = 0,
)

data class PassMarker(
    val cameraId: Int,
    val lat: Double,
    val lon: Double,
    val location: String,
    val times: Int,
    val overTimes: Int,
    val maxSpeedKmh: Double,
    val limitKmh: Int?,
    val edgeTimes: Int,
)

object TripHistory {
    fun fineRisk(passed: List<PassedCamera>): Double =
        passed.sumOf { p ->
            val lim = p.limitKmh ?: return@sumOf 0.0
            if (!p.limitIsCertain || !p.countsTowardFines) return@sumOf 0.0
            FineSchedule.fine(p.speedKmh - lim.toDouble())
        }

    fun records(
        history: List<TripRecord>,
        period: StatsPeriod,
        anchorEpochSec: Double,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<TripRecord> {
        val interval = period.interval(anchorEpochSec, zone)
        return history.filter { interval.containsHalfOpen(it.startedAtEpochSec) }
    }

    fun summary(
        days: List<TripDay>,
        history: List<TripRecord>,
        period: StatsPeriod,
        anchorEpochSec: Double,
        nowEpochSec: Double,
        zone: ZoneId = ZoneId.systemDefault(),
    ): PeriodSummary {
        val interval = period.interval(anchorEpochSec, zone)
        var res = TripDayBook.summary(days, interval).copy(periodComplete = interval.endEpochSec <= nowEpochSec)
        if (res.isEmpty) return res

        val window = records(history, period, anchorEpochSec, zone)
        val overByLoc = HashMap<String, Int>()
        for (rec in window) {
            for (p in rec.passed) {
                val lim = p.limitKmh ?: continue
                if (p.location.isEmpty()) continue
                if (FineSchedule.fine(p.speedKmh - lim.toDouble()) > 0.0) {
                    overByLoc[p.location] = (overByLoc[p.location] ?: 0) + 1
                }
            }
        }
        val top = overByLoc.entries.maxWithOrNull(compareBy<Map.Entry<String, Int>> { it.value }.thenByDescending { it.key })
        val prev = TripDayBook.summary(days, period.previousInterval(anchorEpochSec, zone))
        return res.copy(
            topOverLocation = top?.key,
            topOverCount = top?.value ?: 0,
            previousDistance = prev.distance,
            previousOverPasses = prev.overPasses,
            previousRating = prev.rating,
        )
    }

    fun dailyBars(
        days: List<TripDay>,
        interval: EpochInterval,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<DayBar> {
        val byDay = days.associateBy { it.dayEpochSec }
        val out = ArrayList<DayBar>()
        var cursor = CalendarBounds.localDate(interval.startEpochSec, zone)
        val endDate = CalendarBounds.localDate(interval.endEpochSec, zone)
        while (cursor.isBefore(endDate)) {
            val epoch = CalendarBounds.dateToEpochSec(cursor, zone)
            val d = byDay[epoch]
            out.add(
                DayBar(
                    dayEpochSec = epoch,
                    km = (d?.distanceMeters ?: 0.0) / 1000.0,
                    trips = d?.trips ?: 0,
                    overPasses = d?.overPasses ?: 0,
                    edgePasses = d?.edgePasses ?: 0,
                ),
            )
            cursor = cursor.plusDays(1)
        }
        return out
    }

    fun settingFineOutcome(
        history: List<TripRecord>,
        tripId: Double,
        passId: String,
        outcome: PassedCamera.FineOutcome,
        receiptId: String? = null,
        amount: Double? = null,
    ): List<TripRecord> = history.map { rec ->
        if (rec.id != tripId) return@map rec
        rec.copy(
            passed = rec.passed.map { p ->
                if (p.id != passId) p else p.copy(
                    finePaid = if (outcome == PassedCamera.FineOutcome.PAID) true else null,
                    fineDismissed = if (outcome == PassedCamera.FineOutcome.DISMISSED) true else null,
                    fineReceiptId = if (outcome == PassedCamera.FineOutcome.PAID) receiptId else null,
                    fineAmount = if (outcome == PassedCamera.FineOutcome.PAID) amount else null,
                )
            },
        )
    }

    /** Политика хранения: треки — 7 дней; полные записи — 30 дней / 50 шт. Дни хранятся вечно. */
    fun pruned(history: List<TripRecord>, nowEpochSec: Double): List<TripRecord> {
        val trackCutoff = nowEpochSec - 7.0 * 86_400.0
        val recordCutoff = nowEpochSec - 30.0 * 86_400.0
        return history
            .sortedByDescending { it.startedAtEpochSec }
            .filter { it.startedAtEpochSec >= recordCutoff }
            .take(50)
            .map { rec ->
                if (rec.startedAtEpochSec < trackCutoff && rec.track != null) rec.copy(track = null) else rec
            }
    }
}

object TripMerge {
    data class Context(
        val stopDuration: Double,
        val metersFromPreviousEnd: Double,
        val endedManually: Boolean,
        val stopNearSavedPlace: Boolean,
        val crossesDay: Boolean,
        val existingStops: Int,
        val previousDuration: Double,
        val lateStartSeconds: Double = 0.0,
        val stopAtDestination: Boolean = false,
    )

    fun shouldMerge(ctx: Context): Boolean {
        if (ctx.endedManually) return false
        val reach = AppConfig.TRIP_MERGE_MAX_METERS +
            min(max(0.0, ctx.lateStartSeconds) * AppConfig.TRIP_MERGE_LATE_START_SPEED_MPS, AppConfig.TRIP_MERGE_LATE_START_MAX_METERS)
        if (ctx.metersFromPreviousEnd > reach) return false
        if (ctx.crossesDay) return false
        if (ctx.existingStops >= AppConfig.TRIP_MERGE_MAX_STOPS) return false
        if (ctx.previousDuration + ctx.stopDuration > AppConfig.TRIP_MERGE_MAX_TOTAL_SECONDS) return false
        if (ctx.stopDuration <= AppConfig.TRIP_MERGE_SHORT_STOP_SECONDS) return true
        if (ctx.stopDuration > AppConfig.TRIP_MERGE_MAX_STOP_SECONDS) return false
        return !(ctx.stopNearSavedPlace || ctx.stopAtDestination)
    }

    fun isNearSavedPlace(coordinate: GeoPoint, places: List<GeoPoint>): Boolean =
        places.any { GeoMath.fastDistance(coordinate.lat, coordinate.lon, it.lat, it.lon) <= AppConfig.TRIP_MERGE_SAVED_PLACE_METERS }

    fun shouldMerge(
        previous: TripRecord,
        next: TripRecord,
        endedManually: Boolean = false,
        stopNearSavedPlace: Boolean = false,
        stopAtDestination: Boolean = false,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        val gap = next.startedAtEpochSec - previous.endedAtEpochSec
        if (!gap.isFinite() || gap < 0.0) return false
        val crossesDay = !CalendarBounds.isSameDay(previous.endedAtEpochSec, next.startedAtEpochSec, zone)
        val prevEnd = previous.endCoordinate ?: previous.trackPoints.lastOrNull()?.let { GeoPoint(it.lat, it.lon) }
        val nextStart = next.startCoordinate
        val meters = if (prevEnd != null && nextStart != null) {
            GeoMath.fastDistance(prevEnd.lat, prevEnd.lon, nextStart.lat, nextStart.lon)
        } else {
            Double.POSITIVE_INFINITY
        }
        return shouldMerge(
            Context(
                stopDuration = gap,
                metersFromPreviousEnd = meters,
                endedManually = (previous.endedManually == true) || endedManually,
                stopNearSavedPlace = stopNearSavedPlace,
                crossesDay = crossesDay,
                existingStops = (previous.stops?.size ?: 0) + (next.stops?.size ?: 0),
                previousDuration = previous.duration,
                stopAtDestination = (previous.endedAtDestination == true) || stopAtDestination,
            ),
        )
    }

    fun merged(
        previous: TripRecord,
        next: TripRecord,
        stopId: String = UUID.randomUUID().toString(),
    ): TripRecord {
        val gapStop = TripStop(
            id = stopId,
            lat = previous.endLat ?: previous.trackPoints.lastOrNull()?.lat ?: 0.0,
            lon = previous.endLon ?: previous.trackPoints.lastOrNull()?.lon ?: 0.0,
            fromEpochSec = previous.endedAtEpochSec,
            toEpochSec = next.startedAtEpochSec,
        )
        val combinedTrackPts = previous.trackPoints + next.trackPoints
        val combinedPasses = previous.passed + next.passed
        val flatTrack = if (combinedTrackPts.size >= 2) {
            combinedTrackPts.flatMap { listOf(it.lat, it.lon, it.speedKmh) }
        } else null
        return TripRecord(
            id = previous.id,
            startedAtEpochSec = previous.startedAtEpochSec,
            endedAtEpochSec = next.endedAtEpochSec,
            distanceMeters = previous.distanceMeters + next.distanceMeters,
            maxSpeedKmh = max(previous.maxSpeedKmh, next.maxSpeedKmh),
            passed = combinedPasses,
            endLat = next.endLat ?: next.trackPoints.lastOrNull()?.lat,
            endLon = next.endLon ?: next.trackPoints.lastOrNull()?.lon,
            track = flatTrack,
            score = DrivingScore.tripScore(
                passes = combinedPasses.map { DrivingScore.Pass(it.speedKmh, it.limitKmh) },
                trackSpeeds = combinedTrackPts.map { it.speedKmh },
            ),
            stops = (previous.stops ?: emptyList()) + gapStop + (next.stops ?: emptyList()),
            endedManually = next.endedManually,
            batteryDropPercent = if (previous.batteryDropPercent != null && next.batteryDropPercent != null) {
                previous.batteryDropPercent + next.batteryDropPercent
            } else null,
            startLat = previous.startCoordinate?.lat,
            startLon = previous.startCoordinate?.lon,
            work = if (previous.work == true || next.work == true) true else null,
            endedAtDestination = next.endedAtDestination,
            jams = if (previous.jams != null && next.jams != null) previous.jams + next.jams else null,
            overLimit = if (previous.overLimit != null && next.overLimit != null) previous.overLimit + next.overLimit else null,
        )
    }
}

/**
 * 1:1 совместимый с iOS формат JSON-копии (`TripBackup.swift`).
 * Слияние никогда не стирает существующие поездки, дни или счётчики.
 */
@Serializable
data class TripBackup(
    val app: String = MARKER,
    val schema: Int = CURRENT_SCHEMA,
    val createdAt: Double = 0.0,
    val appVersion: String = "",
    val history: List<TripRecord> = emptyList(),
    val days: List<TripDay> = emptyList(),
    val lifetime: LifetimeStats = LifetimeStats(),
    val customCameras: List<Camera> = emptyList(),
    @SerialName("hiddenCameraIDs") val hiddenCameraIds: List<Int> = emptyList(),
) {
    val isReadable: Boolean get() = app == MARKER && schema <= CURRENT_SCHEMA
    val isEmpty: Boolean
        get() = history.isEmpty() && days.isEmpty() && lifetime.isEmpty &&
            customCameras.isEmpty() && hiddenCameraIds.isEmpty()

    /**
     * Нормализует временные метки из Apple 2001 epoch (iOS Foundation `Date`) в Unix 1970 epoch.
     * Для уже нормализованных Unix-меток (`>= 2008`) операция идемпотентна.
     */
    fun normalizedToUnixEpoch(): TripBackup = copy(
        createdAt = normalizeToUnixEpoch(createdAt),
        history = history.map { rec ->
            rec.copy(
                id = normalizeToUnixEpoch(rec.id),
                startedAtEpochSec = normalizeToUnixEpoch(rec.startedAtEpochSec),
                endedAtEpochSec = normalizeToUnixEpoch(rec.endedAtEpochSec),
                passed = rec.passed.map { pass ->
                    pass.copy(dateEpochSec = normalizeToUnixEpoch(pass.dateEpochSec))
                },
                stops = rec.stops?.map { stop ->
                    stop.copy(
                        fromEpochSec = normalizeToUnixEpoch(stop.fromEpochSec),
                        toEpochSec = normalizeToUnixEpoch(stop.toEpochSec),
                    )
                },
                jams = rec.jams?.map { jam ->
                    jam.copy(startSec = normalizeToUnixEpoch(jam.startSec))
                },
            )
        },
        days = days.map { d ->
            d.copy(dayEpochSec = normalizeToUnixEpoch(d.dayEpochSec))
        },
    )

    /**
     * Преобразует копию в формат, 1:1 совместимый с iOS `JSONDecoder`:
     * все `Date`-поля переводятся в Apple 2001 epoch (`Unix - 978_307_200.0`),
     * `TripRecord.id` остаётся Unix epoch (`timeIntervalSince1970`),
     * а `TripJam` гарантированно содержит непустые `at, lat, lon, seconds`.
     */
    fun toIosCompatible(): TripBackup = copy(
        createdAt = toAppleEpoch(createdAt),
        history = history.map { rec ->
            rec.copy(
                id = normalizeToUnixEpoch(rec.id),
                startedAtEpochSec = toAppleEpoch(rec.startedAtEpochSec),
                endedAtEpochSec = toAppleEpoch(rec.endedAtEpochSec),
                passed = rec.passed.map { pass ->
                    pass.copy(dateEpochSec = toAppleEpoch(pass.dateEpochSec))
                },
                stops = rec.stops?.map { stop ->
                    stop.copy(
                        fromEpochSec = toAppleEpoch(stop.fromEpochSec),
                        toEpochSec = toAppleEpoch(stop.toEpochSec),
                    )
                },
                jams = rec.jams?.map { jam ->
                    jam.copy(
                        startSec = toAppleEpoch(jam.startSec),
                        lat = jam.lat ?: 0.0,
                        lon = jam.lon ?: 0.0,
                    )
                },
            )
        },
        days = days.map { d ->
            d.copy(dayEpochSec = toAppleEpoch(d.dayEpochSec))
        },
    )

    /** Сериализует копию в JSON, совместимый с iOS RadarMap. */
    fun toIosCompatibleJson(json: Json = backupJson): String =
        json.encodeToString(serializer(), toIosCompatible())

    companion object {
        const val MARKER: String = "radarmap.backup"
        const val CURRENT_SCHEMA: Int = 1

        /** Разница между Apple Reference Date (2001-01-01T00:00:00Z) и Unix Epoch (1970-01-01T00:00:00Z). */
        const val APPLE_EPOCH_OFFSET_SEC: Double = 978_307_200.0

        /**
         * Порог автоопределения эпохи: положительные значения меньше `1_200_000_000.0` (2008 год в Unix)
         * трактуются как Apple 2001 epoch (охватывает 2001–2039 годы на iOS).
         */
        const val APPLE_EPOCH_THRESHOLD_SEC: Double = 1_200_000_000.0

        private val backupJson: Json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            encodeDefaults = true
        }

        fun normalizeToUnixEpoch(timestampSec: Double): Double =
            if (timestampSec.isFinite() && timestampSec > 0.0 && timestampSec < APPLE_EPOCH_THRESHOLD_SEC) {
                timestampSec + APPLE_EPOCH_OFFSET_SEC
            } else {
                timestampSec
            }

        fun toAppleEpoch(timestampSec: Double): Double =
            if (timestampSec.isFinite() && timestampSec >= APPLE_EPOCH_THRESHOLD_SEC) {
                timestampSec - APPLE_EPOCH_OFFSET_SEC
            } else {
                timestampSec
            }

        /**
         * Декодирует JSON-копию (как iOS с Apple 2001 epoch и `TripJam.at`,
         * так и legacy Android с Unix epoch и `TripJam.startSec`) с нормализацией дат в Unix epoch.
         */
        fun fromJson(raw: String, json: Json = backupJson): TripBackup =
            json.decodeFromString(serializer(), raw).normalizedToUnixEpoch()
    }
}

object TripBackupMerge {
    data class Result(
        val history: List<TripRecord>,
        val days: List<TripDay>,
        val lifetime: LifetimeStats,
        val customCameras: List<Camera>,
        val hiddenCameraIds: Set<Int>,
        val addedTrips: Int,
        val addedDays: Int,
    )

    fun merge(
        backup: TripBackup,
        history: List<TripRecord>,
        days: List<TripDay>,
        lifetime: LifetimeStats,
        customCameras: List<Camera>,
        hiddenCameraIds: Set<Int>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Result {
        val normalized = backup.normalizedToUnixEpoch()
        val byId = HashMap<Double, TripRecord>()
        for (r in normalized.history) byId[r.id] = r
        for (r in history) byId[r.id] = r // локальные новее
        val mergedHistory = byId.values.sortedByDescending { it.startedAtEpochSec }

        val byDay = HashMap<Double, TripDay>()
        for (d in normalized.days) byDay[d.dayEpochSec] = d
        for (d in days) {
            val existing = byDay[d.dayEpochSec]
            if (existing != null && existing.trips > d.trips) continue
            byDay[d.dayEpochSec] = d
        }
        val grouped = mergedHistory.groupBy { CalendarBounds.startOfDayEpochSec(it.startedAtEpochSec, zone) }
        for (key in byDay.keys.toList()) {
            val recs = grouped[key] ?: continue
            val rebuilt = TripDayBook.rebuilt(recs, zone).firstOrNull() ?: continue
            if (rebuilt.trips >= (byDay[key]?.trips ?: 0)) byDay[key] = rebuilt
        }
        val mergedDays = byDay.values.sortedByDescending { it.dayEpochSec }

        val mergedCams = HashMap<Int, Camera>()
        for (c in normalized.customCameras) mergedCams[c.id] = c
        for (c in customCameras) mergedCams[c.id] = c

        return Result(
            history = mergedHistory,
            days = mergedDays,
            lifetime = maxed(lifetime, normalized.lifetime),
            customCameras = mergedCams.values.sortedBy { it.id },
            hiddenCameraIds = hiddenCameraIds + normalized.hiddenCameraIds,
            addedTrips = max(0, mergedHistory.size - history.size),
            addedDays = max(0, mergedDays.size - days.size),
        )
    }

    fun maxed(a: LifetimeStats, b: LifetimeStats) = LifetimeStats(
        trips = max(a.trips, b.trips),
        distanceMeters = max(a.distanceMeters, b.distanceMeters),
        camerasPassed = max(a.camerasPassed, b.camerasPassed),
        camerasInLimit = max(a.camerasInLimit, b.camerasInLimit),
        savedFinesSum = max(a.savedFinesSum, b.savedFinesSum),
        riskFinesSum = max(a.riskFinesSum, b.riskFinesSum),
        cleanStreak = max(a.cleanStreak, b.cleanStreak),
        bestStreak = max(a.bestStreak, b.bestStreak),
    )
}
