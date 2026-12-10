package uz.radarmap.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * Тип отметки водителя (зеркало `ReportKind` в `MobileCameraService.swift`).
 */
enum class ReportKind(val wire: String) {
    RADAR("radar"),
    TRIPOD("tripod"),
    POST("post"),
    ACCIDENT("accident"),
    CLOSURE("closure"),
    ROADWORK("roadwork");

    val isRoadEvent: Boolean
        get() = this == CLOSURE || this == ROADWORK

    val cameraType: CameraType
        get() = when (this) {
            RADAR -> CameraType.MobileRadar
            TRIPOD -> CameraType.Tripod
            POST -> CameraType.DpsPost
            ACCIDENT -> CameraType.Accident
            CLOSURE -> CameraType.Other("Перекрыто")
            ROADWORK -> CameraType.Other("Ремонт")
        }

    companion object {
        /** Что предлагает выбор на ходу: тренога (по умолчанию), пост ДПС, ДТП. */
        val CHOSEN_ON_THE_GO: List<ReportKind> = listOf(TRIPOD, POST, ACCIDENT)

        /** Типы камер для ручной постановки на карте. */
        val OFFERED: List<ReportKind> = listOf(RADAR, TRIPOD, POST, ACCIDENT)

        /** Дорожные события (отдельный список `/api/road`). */
        val ROAD_OFFERED: List<ReportKind> = listOf(CLOSURE, ROADWORK)

        fun fromWire(raw: String?): ReportKind? = entries.firstOrNull { it.wire == raw }
    }
}

/**
 * Защита от дублей, грубых координат и отметок «с дивана» (зеркало `ReportGuard.swift`).
 */
object ReportGuard {
    const val DUPLICATE_WINDOW_SECONDS: Double = 180.0
    const val DUPLICATE_RADIUS_METERS: Double = 400.0
    const val MIN_SPEED_KMH: Double = 3.0

    data class Sent(
        val kind: ReportKind,
        val latitude: Double,
        val longitude: Double,
        val atSec: Double,
        val serverId: Int? = null,
    ) {
        val coordinate: GeoPoint get() = GeoPoint(latitude, longitude)
    }

    enum class Refusal {
        NO_POSITION,
        DUPLICATE,
        NOT_DRIVING,
    }

    enum class Placement {
        BLIND,
        DELIBERATE,
    }

    data class Fix(
        val isCoarse: Boolean,
        val isSignalStale: Boolean,
        val accuracy: Double,
        val ageSec: Double?,
        val isContinuous: Boolean,
    )

    fun isTrusted(fix: Fix): Boolean {
        if (fix.isCoarse || fix.isSignalStale) return false
        val age = fix.ageSec ?: return false
        if (!age.isFinite() || age < 0.0) return false
        if (!fix.accuracy.isFinite() || fix.accuracy > AppConfig.REPORT_MAX_FIX_ACCURACY_METERS) return false
        val maxAge = if (fix.isContinuous) {
            AppConfig.REPORT_MAX_FIX_AGE_CONTINUOUS_SECONDS
        } else {
            AppConfig.REPORT_MAX_FIX_AGE_SECONDS
        }
        return age <= maxAge
    }

    fun check(
        kind: ReportKind,
        coordinate: GeoPoint?,
        speedKmh: Double,
        isTripActive: Boolean,
        placement: Placement = Placement.BLIND,
        fix: Fix?,
        lastSent: Sent?,
        nowSec: Double,
    ): Refusal? {
        if (coordinate == null || !coordinate.isValid || (coordinate.lat == 0.0 && coordinate.lon == 0.0)) {
            return Refusal.NO_POSITION
        }
        if (placement == Placement.BLIND && (fix == null || !isTrusted(fix))) {
            return Refusal.NO_POSITION
        }
        if (placement == Placement.BLIND && !isTripActive && speedKmh < MIN_SPEED_KMH) {
            return Refusal.NOT_DRIVING
        }
        if (lastSent != null &&
            lastSent.kind == kind &&
            (nowSec - lastSent.atSec) < DUPLICATE_WINDOW_SECONDS &&
            GeoMath.fastDistance(coordinate.lat, coordinate.lon, lastSent.latitude, lastSent.longitude) < DUPLICATE_RADIUS_METERS
        ) {
            return Refusal.DUPLICATE
        }
        return null
    }

    /** Досылка из очереди не подменяет последнюю живую отметку. */
    fun lastAfterDelivery(current: Sent?, delivered: Sent, isLive: Boolean): Sent? =
        if (isLive) delivered else current
}

/**
 * Посадка отметки на ось проезжей части и отступ назад на время реакции
 * (зеркало `ReportPlacement.swift`).
 */
object ReportPlacement {
    const val REACTION_SECONDS: Double = 2.0
    const val MAX_BACKDATE_METERS: Double = 120.0
    const val MIN_BACKDATE_SPEED_KMH: Double = 20.0
    const val MAX_AXIS_ANGLE: Double = 55.0
    const val MAX_ONE_WAY_ANGLE: Double = 90.0
    const val LEVEL_TIE_METERS: Double = 3.0

    data class Placement(
        val coordinate: GeoPoint,
        val roadClass: RoadClass,
    )

    fun backdated(
        coordinate: GeoPoint,
        course: Double,
        speedKmh: Double,
        seconds: Double = REACTION_SECONDS,
    ): GeoPoint {
        if (course < 0.0 || speedKmh < MIN_BACKDATE_SPEED_KMH || seconds <= 0.0) return coordinate
        val meters = min(MAX_BACKDATE_METERS, (speedKmh / 3.6) * seconds)
        val back = (course + 180.0) % 360.0
        return GeoMath.destination(coordinate, back, meters)
    }

    fun snapped(
        coordinate: GeoPoint,
        course: Double,
        roads: List<RoadLine>,
        maxMeters: Double = AppConfig.REPORT_SNAP_MAX_METERS,
    ): Placement? {
        var bestDist = Double.POSITIVE_INFINITY
        var bestPoint: GeoPoint? = null
        var bestKind = RoadClass.UNKNOWN
        var bestAlong = false
        var bestGround = false

        for (road in roads) {
            if (!road.kind.isVehicleRoad || road.points.size < 2) continue
            for (i in 0 until road.points.size - 1) {
                val a = road.points[i]
                val b = road.points[i + 1]
                val bearing = GeoMath.bearing(a, b)
                if (road.isOneWay && course >= 0.0 && GeoMath.angleDifference(course, bearing) > MAX_ONE_WAY_ANGLE) {
                    continue
                }
                val pt = nearestPoint(coordinate, a, b)
                val dist = GeoMath.fastDistance(coordinate.lat, coordinate.lon, pt.lat, pt.lon)
                if (dist > maxMeters) continue
                val along = course >= 0.0 && GeoMath.axisDifference(course, bearing % 180.0) <= MAX_AXIS_ANGLE
                val ground = road.level == 0

                val better = if (bestPoint == null) {
                    true
                } else if (along != bestAlong) {
                    along
                } else if (abs(dist - bestDist) <= LEVEL_TIE_METERS && ground != bestGround) {
                    ground
                } else {
                    dist < bestDist
                }
                if (better) {
                    bestDist = dist
                    bestPoint = pt
                    bestKind = road.kind
                    bestAlong = along
                    bestGround = ground
                }
            }
        }
        return bestPoint?.let { Placement(it, bestKind) }
    }

    private fun nearestPoint(p: GeoPoint, a: GeoPoint, b: GeoPoint): GeoPoint {
        val scale = cos(p.lat * PI / 180.0)
        val ax = a.lon * scale
        val ay = a.lat
        val bx = b.lon * scale
        val by = b.lat
        val px = p.lon * scale
        val py = p.lat
        val dx = bx - ax
        val dy = by - ay
        val length = dx * dx + dy * dy
        if (length <= 0.0) return a
        val t = (((px - ax) * dx + (py - ay) * dy) / length).coerceIn(0.0, 1.0)
        return GeoPoint(ay + t * dy, (ax + t * dx) / scale)
    }
}

/** Отметка, ждущая связи или конца паузы `too_soon` (зеркало `PendingReport`). */
@Serializable
data class PendingReport(
    val kind: String,
    val lat: Double,
    val lon: Double,
    val cls: String = "",
    @SerialName("at") val atSec: Double,
    val course: Double? = null,
    val tooSoonAnswers: Int? = null,
)

/** Политика очереди отложенных отметок (зеркало `ReportQueue` в `ReportPlacement.swift`). */
object ReportQueue {
    const val LIMIT: Int = 3

    data class Split(
        val send: List<PendingReport>,
        val expired: List<PendingReport>,
    )

    fun maxAge(kind: String): Double =
        if (kind == ReportKind.ACCIDENT.wire) 20.0 * 60.0 else 45.0 * 60.0

    fun enqueued(item: PendingReport, queue: List<PendingReport>): List<PendingReport> {
        val isRepeat = queue.any { existing ->
            existing.kind == item.kind &&
                (item.atSec - existing.atSec) < ReportGuard.DUPLICATE_WINDOW_SECONDS &&
                GeoMath.fastDistance(existing.lat, existing.lon, item.lat, item.lon) < ReportGuard.DUPLICATE_RADIUS_METERS
        }
        if (isRepeat) return queue
        val combined = queue + item
        return if (combined.size <= LIMIT) combined else combined.takeLast(LIMIT)
    }

    /** Пора ли досылать отметки: очередь не пуста и срок `too_soon` вышел. */
    fun isDue(count: Int, notBeforeSec: Double?, nowSec: Double): Boolean =
        count > 0 && (notBeforeSec == null || nowSec >= notBeforeSec)

    fun split(queue: List<PendingReport>, nowSec: Double): Split {
        val send = ArrayList<PendingReport>(queue.size)
        val expired = ArrayList<PendingReport>()
        for (item in queue) {
            if ((nowSec - item.atSec) > maxAge(item.kind)) {
                expired.add(item)
            } else {
                send.add(item)
            }
        }
        return Split(send, expired)
    }
}

/**
 * Кольцевой буфер недавних фиксов для сдвига отметки по собственному треку
 * на время реакции (зеркало `ReportTrack.swift`).
 */
class ReportTrack(
    val seconds: Double = AppConfig.REPORT_TRACK_SECONDS,
) {
    data class Point(
        val latitude: Double,
        val longitude: Double,
        val atSec: Double,
    ) {
        val coordinate: GeoPoint get() = GeoPoint(latitude, longitude)
    }

    data class Origin(
        val latitude: Double,
        val longitude: Double,
        val course: Double,
    ) {
        val coordinate: GeoPoint get() = GeoPoint(latitude, longitude)
    }

    private val _points = ArrayList<Point>()
    val points: List<Point> get() = _points.toList()

    fun append(coordinate: GeoPoint, atSec: Double) {
        if (!coordinate.isValid) return
        val last = _points.lastOrNull()
        if (last != null && atSec <= last.atSec) return
        _points.add(Point(coordinate.lat, coordinate.lon, atSec))
        val cutoff = atSec - seconds
        while (_points.isNotEmpty() && _points.first().atSec < cutoff) {
            _points.removeAt(0)
        }
    }

    fun clear() {
        _points.clear()
    }

    companion object {
        const val MIN_BEARING_LEG_METERS: Double = 3.0

        fun position(
            points: List<Point>,
            touchSec: Double,
            reactionSec: Double,
            maxMeters: Double = AppConfig.REPORT_MAX_BACK_METERS,
        ): GeoPoint? = placed(points, touchSec, reactionSec, maxMeters)?.coordinate

        fun placed(
            points: List<Point>,
            touchSec: Double,
            reactionSec: Double,
            maxMeters: Double = AppConfig.REPORT_MAX_BACK_METERS,
        ): Origin? {
            val newest = points.lastOrNull() ?: return null
            val target = touchSec - reactionSec
            if (target >= newest.atSec) {
                val course = if (points.size >= 2) bearing(points[points.size - 2], newest) else -1.0
                return Origin(newest.latitude, newest.longitude, course)
            }
            var walked = 0.0
            var index = points.size - 1
            while (index > 0) {
                val later = points[index]
                val earlier = points[index - 1]
                val leg = GeoMath.fastDistance(later.latitude, later.longitude, earlier.latitude, earlier.longitude)
                val course = bearing(earlier, later)
                if (target >= earlier.atSec) {
                    val span = later.atSec - earlier.atSec
                    val share = if (span > 0.0) (later.atSec - target) / span else 0.0
                    val back = min(leg * share, max(0.0, maxMeters - walked))
                    val pt = interpolatePoint(later, earlier, back, leg)
                    return Origin(pt.lat, pt.lon, course)
                }
                if (walked + leg >= maxMeters) {
                    val pt = interpolatePoint(later, earlier, maxMeters - walked, leg)
                    return Origin(pt.lat, pt.lon, course)
                }
                walked += leg
                index -= 1
            }
            val course = if (points.size >= 2) bearing(points[0], points[1]) else -1.0
            return Origin(points[0].latitude, points[0].longitude, course)
        }

        fun origin(
            points: List<Point>,
            touchSec: Double,
            reactionSec: Double,
            coordinate: GeoPoint,
            course: Double,
            speedKmh: Double,
            maxMeters: Double = AppConfig.REPORT_MAX_BACK_METERS,
        ): Origin {
            placed(points, touchSec, reactionSec, maxMeters)?.let { return it }
            if (course < 0.0 || speedKmh < ReportPlacement.MIN_BACKDATE_SPEED_KMH || reactionSec <= 0.0) {
                return Origin(coordinate.lat, coordinate.lon, course)
            }
            val meters = min(maxMeters, (speedKmh / 3.6) * reactionSec)
            val back = (course + 180.0) % 360.0
            val pt = GeoMath.destination(coordinate, back, meters)
            return Origin(pt.lat, pt.lon, course)
        }

        private fun bearing(a: Point, b: Point): Double {
            if (GeoMath.fastDistance(a.latitude, a.longitude, b.latitude, b.longitude) < MIN_BEARING_LEG_METERS) {
                return -1.0
            }
            return GeoMath.bearing(a.coordinate, b.coordinate)
        }

        private fun interpolatePoint(from: Point, toward: Point, meters: Double, leg: Double): GeoPoint {
            if (leg <= 0.0) return from.coordinate
            val t = (meters / leg).coerceIn(0.0, 1.0)
            return GeoPoint(
                lat = from.latitude + (toward.latitude - from.latitude) * t,
                lon = from.longitude + (toward.longitude - from.longitude) * t,
            )
        }
    }
}

/**
 * Черновик отметки водителя — от первого касания до конца окна «Отменить»
 * (1:1 порт `RadarMap/Models/ReportDraft.swift`, включая правки 10.12:
 * выбор типа поверх окна камеры телефона и машины, пауза/возобновление часов
 * выбора и «Отменить», подпись очереди `waitsForPause`).
 *
 * Чистый автомат без часов внутри: текущее время всегда приходит параметром.
 */
class ReportDraft {

    enum class Source(val wire: String) {
        /** Кнопка «Отметить» в панели поездки на телефоне. */
        PHONE("phone"),
        /** Кнопка «Отметить» на экране оповещения о камере на телефоне. */
        PHONE_ALERT("phoneAlert"),
        /** Кнопка «Отметить» на экране карты Android Auto. */
        CAR_MAP("carMap"),
        /** Кнопка «Отметить» на карточке оповещения о камере в Android Auto. */
        CAR_ALERT("carAlert"),
        WATCH("watch"),
        LIVE_ACTIVITY("liveActivity"),
        SIRI("siri");

        /**
         * Показывает ли вход выбор типа (Тренога / Пост ДПС / ДТП / ✕).
         * С 10.12 выбор показывается и на окне оповещения о камере (`PHONE_ALERT`, `CAR_ALERT`):
         * мгновенная тренога у стационарной камеры читалась как «подтверждаю камеру».
         */
        val offersChoice: Boolean
            get() = when (this) {
                PHONE, PHONE_ALERT, CAR_MAP, CAR_ALERT -> true
                WATCH, LIVE_ACTIVITY, SIRI -> false
            }

        /** Черновик начат на экране машины — оповещение телефона его часы не останавливает. */
        val isCar: Boolean
            get() = this == CAR_MAP || this == CAR_ALERT

        /** Секунды от «увидел» до касания. */
        val reactionSeconds: Double
            get() = when (this) {
                SIRI -> AppConfig.REPORT_REACTION_SECONDS + AppConfig.REPORT_SIRI_EXTRA_SECONDS
                else -> AppConfig.REPORT_REACTION_SECONDS
            }

        /** Сколько ждать годного GPS-фикса, если его нет в момент касания. */
        val fixWaitSeconds: Double
            get() = when (this) {
                WATCH, LIVE_ACTIVITY, SIRI -> AppConfig.REPORT_REMOTE_FIX_WAIT_SECONDS
                else -> AppConfig.REPORT_NO_FIX_WAIT_SECONDS
            }
    }

    /** Снимок мгновения касания: всё, что уйдёт на сервер, берётся отсюда. */
    data class Touch(
        val latitude: Double,
        val longitude: Double,
        val speedKmh: Double,
        val course: Double,
        val isTripActive: Boolean,
        val fix: ReportGuard.Fix?,
        val atSec: Double,
        val source: Source,
    ) {
        val coordinate: GeoPoint get() = GeoPoint(latitude, longitude)
    }

    /** Что сделает молчание до конца отсчёта. */
    enum class Silence {
        /** Обычный выбор: молчание отправляет треногу. */
        TRIPOD,
        /** Сетка без треноги: молчание ничего не отправляет. */
        NOTHING,
    }

    /** Открытый выбор типа с дедлайном и политикой молчания. */
    data class Choosing(
        val touch: Touch,
        val deadlineSec: Double,
        val silence: Silence,
    )

    /** Ушедшая (или поставленная в очередь) отметка и её окно «Отменить». */
    data class Sent(
        val kind: ReportKind,
        val serverId: Int?,
        val queued: Boolean,
        val waitsForPause: Boolean = false,
        val touchedAtSec: Double,
        val undoUntilSec: Double,
    ) {
        val canUndo: Boolean get() = serverId != null || queued
    }

    sealed interface Phase {
        data object Idle : Phase
        data class Choosing(val value: ReportDraft.Choosing) : Phase
        data class Sending(val touch: Touch, val kind: ReportKind) : Phase
        data class Sent(val value: ReportDraft.Sent) : Phase
    }

    sealed interface Effect {
        data object None : Effect
        data object Busy : Effect
        data class Refused(val refusal: ReportGuard.Refusal) : Effect
        data class Choose(val deadlineSec: Double) : Effect
        data class Send(val touch: Touch, val kind: ReportKind) : Effect
        data object Cancelled : Effect
    }

    data class Snapshot(
        val phase: Phase,
        val serial: Int,
        val pausedLeftSec: Double?,
        val origin: Source?,
    )

    var phase: Phase = Phase.Idle
        private set(value) {
            val prevStage = stage(field)
            field = value
            if (prevStage != stage(value)) {
                pausedLeftSec = null
            }
        }

    var serial: Int = 0
        private set

    var pausedLeftSec: Double? = null
        private set

    var origin: Source? = null
        private set

    val isInFlight: Boolean get() = phase is Phase.Sending
    val isPaused: Boolean get() = pausedLeftSec != null
    val choosing: Choosing? get() = (phase as? Phase.Choosing)?.value
    val sent: Sent? get() = (phase as? Phase.Sent)?.value

    fun snapshot(): Snapshot = Snapshot(
        phase = phase,
        serial = serial,
        pausedLeftSec = pausedLeftSec,
        origin = origin,
    )

    /**
     * Касание «Отметить».
     * - При активной отправке возвращает [Effect.Busy].
     * - При открытом выборе («тап-тап» вслепую) отправляет [DEFAULT_KIND] по ПЕРВОЙ точке.
     * - При [Phase.Idle] или [Phase.Sent]: отказ [refusal] не трогает прежнюю отметку и её «Отменить»;
     *   иначе открывает выбор (если [showsChoice]) с дедлайном от `max(touch.atSec, shownAtSec)`
     *   либо отправляет [DEFAULT_KIND] сразу.
     */
    fun tap(
        touch: Touch,
        refusal: ReportGuard.Refusal?,
        showsChoice: Boolean,
        shownAtSec: Double? = null,
        chooseSeconds: Double = AppConfig.REPORT_CHOOSE_SECONDS,
    ): Effect = when (val cur = phase) {
        is Phase.Sending -> Effect.Busy
        is Phase.Choosing -> {
            val first = cur.value.touch
            phase = Phase.Sending(first, DEFAULT_KIND)
            Effect.Send(first, DEFAULT_KIND)
        }
        Phase.Idle, is Phase.Sent -> {
            if (refusal != null) {
                Effect.Refused(refusal)
            } else {
                serial += 1
                origin = touch.source
                if (!showsChoice) {
                    phase = Phase.Sending(touch, DEFAULT_KIND)
                    Effect.Send(touch, DEFAULT_KIND)
                } else {
                    val base = max(touch.atSec, shownAtSec ?: touch.atSec)
                    val deadline = base + chooseSeconds
                    phase = Phase.Choosing(Choosing(touch, deadline, Silence.TRIPOD))
                    pausedLeftSec = null
                    Effect.Choose(deadline)
                }
            }
        }
    }

    /** Тип выбран в открытом окне выбора. */
    fun choose(kind: ReportKind): Effect {
        val cur = phase as? Phase.Choosing ?: return Effect.None
        phase = Phase.Sending(cur.value.touch, kind)
        return Effect.Send(cur.value.touch, kind)
    }

    /** Тип назван напрямую (голосом, с карты, из шторки): закрывает открытый выбор первой точкой. */
    fun explicit(
        kind: ReportKind,
        touch: Touch,
        refusal: ReportGuard.Refusal?,
    ): Effect = when (val cur = phase) {
        is Phase.Sending -> Effect.Busy
        is Phase.Choosing -> {
            val first = cur.value.touch
            phase = Phase.Sending(first, kind)
            Effect.Send(first, kind)
        }
        Phase.Idle, is Phase.Sent -> {
            if (refusal != null) {
                Effect.Refused(refusal)
            } else {
                serial += 1
                origin = touch.source
                phase = Phase.Sending(touch, kind)
                Effect.Send(touch, kind)
            }
        }
    }

    /** Нажатие «✕» до отправки: ничего не отправляется. */
    fun cancel(): Effect {
        if (phase !is Phase.Choosing) return Effect.None
        phase = Phase.Idle
        return Effect.Cancelled
    }

    /** Отсчёт переведён в режим сетки: молчание до [untilSec] ничего не отправит. */
    fun hold(untilSec: Double) {
        val cur = phase as? Phase.Choosing ?: return
        phase = Phase.Choosing(cur.value.copy(deadlineSec = untilSec, silence = Silence.NOTHING))
        pausedLeftSec = null
    }

    /**
     * Экран телефона занят оповещением о камере: срок выбора или окно «Отменить» встают на паузу.
     * Черновик, начатый в машине (`CAR_MAP` / `CAR_ALERT`), телефон не останавливает.
     */
    fun pause(nowSec: Double): Boolean {
        if (pausedLeftSec != null || origin?.isCar == true) return false
        when (val cur = phase) {
            is Phase.Choosing -> {
                pausedLeftSec = max(0.0, cur.value.deadlineSec - nowSec)
            }
            is Phase.Sent -> {
                if (nowSec >= cur.value.undoUntilSec) return false
                pausedLeftSec = cur.value.undoUntilSec - nowSec
            }
            else -> return false
        }
        return true
    }

    /**
     * Экран освободился: выбор возвращается с остатком не меньше [minimumSec],
     * окно «Отменить» — не меньше [undoMinimumSec]. `null` — возвращать нечего.
     */
    fun resume(
        nowSec: Double,
        minimumSec: Double = AppConfig.REPORT_CHOOSE_RESUME_SECONDS,
        undoMinimumSec: Double = AppConfig.REPORT_UNDO_RESUME_SECONDS,
    ): Double? {
        val left = pausedLeftSec ?: return null
        pausedLeftSec = null
        return when (val cur = phase) {
            is Phase.Choosing -> {
                val deadline = nowSec + max(left, minimumSec)
                phase = Phase.Choosing(cur.value.copy(deadlineSec = deadline))
                deadline
            }
            is Phase.Sent -> {
                val undoUntil = nowSec + max(left, undoMinimumSec)
                phase = Phase.Sent(cur.value.copy(undoUntilSec = undoUntil))
                undoUntil
            }
            else -> null
        }
    }

    /** Такт часов: истёк ли срок выбора. Под паузой выбор не истекает. */
    fun expire(nowSec: Double): Effect {
        if (pausedLeftSec != null) return Effect.None
        val cur = phase as? Phase.Choosing ?: return Effect.None
        if (nowSec < cur.value.deadlineSec) return Effect.None
        return when (cur.value.silence) {
            Silence.TRIPOD -> {
                phase = Phase.Sending(cur.value.touch, DEFAULT_KIND)
                Effect.Send(cur.value.touch, DEFAULT_KIND)
            }
            Silence.NOTHING -> {
                phase = Phase.Idle
                Effect.Cancelled
            }
        }
    }

    /** Ответ сервера или очереди на отправку. */
    fun finished(
        delivered: Boolean,
        serverId: Int?,
        queued: Boolean,
        waitsForPause: Boolean = false,
        nowSec: Double,
        undoSeconds: Double = AppConfig.REPORT_UNDO_SECONDS,
    ) {
        val cur = phase as? Phase.Sending ?: return
        if (!delivered) {
            phase = Phase.Idle
            return
        }
        phase = Phase.Sent(
            Sent(
                kind = cur.kind,
                serverId = serverId,
                queued = queued,
                waitsForPause = waitsForPause,
                touchedAtSec = cur.touch.atSec,
                undoUntilSec = nowSec + undoSeconds,
            ),
        )
    }

    /** Закрыть окно «Отменить» по истечении срока. Под паузой не закрывается. */
    fun closeUndo(nowSec: Double): Boolean {
        if (pausedLeftSec != null) return false
        val cur = phase as? Phase.Sent ?: return false
        if (nowSec < cur.value.undoUntilSec) return false
        phase = Phase.Idle
        return true
    }

    /** Пользователь нажал «Отменить». */
    fun undone() {
        if (phase !is Phase.Sent) return
        phase = Phase.Idle
    }

    /** Сколько секунд осталось у окна «Отменить». */
    fun undoRemaining(nowSec: Double): Double {
        val cur = sent ?: return 0.0
        return max(0.0, cur.undoUntilSec - nowSec)
    }

    companion object {
        val DEFAULT_KIND: ReportKind = ReportKind.TRIPOD

        private fun stage(phase: Phase): Int = when (phase) {
            Phase.Idle -> 0
            is Phase.Choosing -> 1
            is Phase.Sending -> 2
            is Phase.Sent -> 3
        }
    }
}

/** Единые тексты отметок для телефона, Android Auto и голоса (RU/UZ, зеркало `ReportWords`). */
object ReportWords {
    fun sentDetail(sent: ReportDraft.Sent, lang: VoiceLanguage = VoiceLanguage.RU): String = when {
        sent.waitsForPause -> if (lang == VoiceLanguage.UZ) "Bir-ikki daqiqadan soʻng yuboriladi" else "Уйдёт через пару минут"
        sent.queued -> if (lang == VoiceLanguage.UZ) "Aloqa tiklanganda yuboriladi" else "Уйдёт, когда появится связь"
        else -> if (lang == VoiceLanguage.UZ) "Boshqa haydovchilar koʻradi" else "Увидят другие водители"
    }

    fun title(kind: ReportKind, lang: VoiceLanguage = VoiceLanguage.RU): String = when (lang) {
        VoiceLanguage.RU -> when (kind) {
            ReportKind.RADAR -> "Радар"
            ReportKind.TRIPOD -> "Тренога"
            ReportKind.POST -> "Пост ДПС"
            ReportKind.ACCIDENT -> "ДТП"
            ReportKind.CLOSURE -> "Перекрыто"
            ReportKind.ROADWORK -> "Ремонт"
        }
        VoiceLanguage.UZ -> when (kind) {
            ReportKind.RADAR -> "Radar"
            ReportKind.TRIPOD -> "Uch oyoq"
            ReportKind.POST -> "YPX posti"
            ReportKind.ACCIDENT -> "YTH"
            ReportKind.CLOSURE -> "Yopiq"
            ReportKind.ROADWORK -> "Taʼmir"
        }
    }

    fun marked(kind: ReportKind, lang: VoiceLanguage = VoiceLanguage.RU): String = when (lang) {
        VoiceLanguage.RU -> when (kind) {
            ReportKind.RADAR -> "Радар отмечен"
            ReportKind.TRIPOD -> "Тренога отмечена"
            ReportKind.POST -> "Пост ДПС отмечен"
            ReportKind.ACCIDENT -> "ДТП отмечено"
            ReportKind.CLOSURE, ReportKind.ROADWORK -> "Отмечено"
        }
        VoiceLanguage.UZ -> when (kind) {
            ReportKind.RADAR -> "Radar belgilandi"
            ReportKind.TRIPOD -> "Uch oyoq belgilandi"
            ReportKind.POST -> "YPX posti belgilandi"
            ReportKind.ACCIDENT -> "YTH belgilandi"
            ReportKind.CLOSURE, ReportKind.ROADWORK -> "Belgilandi"
        }
    }

    fun sending(kind: ReportKind, lang: VoiceLanguage = VoiceLanguage.RU): String =
        if (lang == VoiceLanguage.UZ) "${title(kind, lang)} — yuborilmoqda…" else "${title(kind, lang)} — отправляю…"

    fun choosePrompt(lang: VoiceLanguage = VoiceLanguage.RU): String =
        if (lang == VoiceLanguage.UZ) "Nimani belgilaymiz?" else "Что отметить?"

    fun choosePromptShort(lang: VoiceLanguage = VoiceLanguage.RU): String =
        if (lang == VoiceLanguage.UZ) "Belgilash?" else "Отметить?"

    fun notMarked(lang: VoiceLanguage = VoiceLanguage.RU): String =
        if (lang == VoiceLanguage.UZ) "Belgilanmadi" else "Не отмечено"
}
