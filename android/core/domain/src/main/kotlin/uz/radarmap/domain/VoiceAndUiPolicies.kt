package uz.radarmap.domain

import kotlin.math.abs
import kotlin.math.max

/**
 * События голоса, композитор записанных сегментов (`VoiceComposer` RU/UZ),
 * транслитерация `UzbekSpeech` (числительные + tr-TR фонетика),
 * очереди UI-плашек (`MapTopQueue`, `RoadPromptPolicy`, `MapBottomSlot`)
 * и разбор `radarmap://` deep-ссылок.
 */
enum class VoiceLanguage(val code: String) { RU("ru"), UZ("uz") }

@JvmInline
value class SegmentId(val raw: String) : Comparable<SegmentId> {
    override fun compareTo(other: SegmentId): Int = raw.compareTo(other.raw)
    val isPause: Boolean get() = raw.startsWith("_pause.")
    val isValidFileName: Boolean
        get() = raw.isNotEmpty() && !isPause && raw.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '_' }

    companion object {
        val COMMA = SegmentId("_pause.comma")
        val STOP = SegmentId("_pause.stop")
    }
}

sealed class VoiceEvent {
    data class Camera(val call: CameraCall) : VoiceEvent()
    data class CameraName(val kind: Kind) : VoiceEvent()
    data class Maneuver(val call: ManeuverCall) : VoiceEvent()
    data class LimitAhead(val limit: Int, val meters: Int) : VoiceEvent()
    data class Jam(val meters: Int, val delaySeconds: Int) : VoiceEvent()
    data class Detour(val savingSeconds: Int) : VoiceEvent()
    data class Hotspot(val peak: Peak?) : VoiceEvent()
    data class PhraseEvent(val phrase: Phrase) : VoiceEvent()

    enum class Kind {
        STATIONARY_CAMERA, STATIONARY_RADAR, INTELLIGENT_RADAR,
        MOBILE_RADAR, TRIPOD, DPS_POST, ACCIDENT;

        companion object {
            fun fromCameraType(type: CameraType): Kind? = when (type) {
                CameraType.StationaryCamera -> STATIONARY_CAMERA
                CameraType.StationaryRadar -> STATIONARY_RADAR
                CameraType.IntelligentRadar -> INTELLIGENT_RADAR
                CameraType.MobileRadar -> MOBILE_RADAR
                CameraType.Tripod -> TRIPOD
                CameraType.DpsPost -> DPS_POST
                CameraType.Accident -> ACCIDENT
                is CameraType.Other -> null
            }
        }
    }

    enum class Side { AHEAD, AHEAD_LEFT, AHEAD_RIGHT }

    sealed class CameraForm {
        data object Group : CameraForm()
        data object Brief : CameraForm()
        data object OnRoute : CameraForm()
        data class Full(val side: Side) : CameraForm()
    }

    sealed class CameraTail {
        data object None : CameraTail()
        data class Limit(val limit: Int) : CameraTail()
        data class Speed(val speed: Int) : CameraTail()
        data class SpeedAndLimit(val speed: Int, val limit: Int) : CameraTail()
    }

    sealed class Freshness {
        data object None : Freshness()
        data object JustConfirmed : Freshness()
        data class Unconfirmed(val minutes: Int) : Freshness()
    }

    data class CameraCall(
        val kind: Kind,
        val form: CameraForm,
        val meters: Int,
        val fromDrivers: Boolean = false,
        val tail: CameraTail = CameraTail.None,
        val freshness: Freshness = Freshness.None,
    )

    sealed class Action {
        data object TurnLeft : Action()
        data object TurnRight : Action()
        data object SlightLeft : Action()
        data object SlightRight : Action()
        data object SharpLeft : Action()
        data object SharpRight : Action()
        data object Uturn : Action()
        data object KeepLeft : Action()
        data object KeepRight : Action()
        data object Merge : Action()
        data object OnRamp : Action()
        data object OffRamp : Action()
        data object Arrived : Action()
        data class Roundabout(val exit: Int) : Action()
    }

    enum class LaneRun {
        LEFT_ONE, LEFT_TWO, LEFT_THREE, LEFT_MANY,
        RIGHT_ONE, RIGHT_TWO, RIGHT_THREE, RIGHT_MANY,
        ALL_BUT_RIGHT, ALL_BUT_LEFT, MIDDLE_ONE, MIDDLE_MANY,
    }

    enum class LaneEdge { LEFT, FAR_LEFT, RIGHT, KEEP_LEFT, KEEP_RIGHT }

    data class ManeuverCall(
        val action: Action,
        val meters: Int? = null,
        val lanes: LaneRun? = null,
        val edge: LaneEdge? = null,
    )

    enum class Peak(val wire: String) { NIGHT("night"), MORNING("morning"), DAY("day"), EVENING("evening") }

    enum class Phrase {
        OVERSPEED, REROUTED, ARRIVED, ROAD_CLOSURE, ROAD_CLOSURE_FROM_DRIVERS, ROADWORK,
        REPORT_ACCEPTED, REPORT_CONFIRMED, REPORT_AMENDED, REPORT_DUPLICATE,
        REPORT_NO_POSITION, REPORT_NOT_DRIVING, REPORT_QUEUED_OFFLINE, REPORT_QUEUED_SERVER,
        OFFLINE, TOO_OFTEN, REPORT_REFUSED, SERVER_DOWN, REPORTS_DISABLED, BAD_ANSWER,
        REPORT_TOO_SOON, REPORT_TOO_SOON_QUEUED, REPORT_TOO_MANY_ACTIVE, REPORT_DAILY_CAP, REPORT_IP_CAP,
        THANKS, REPORT_REMOVED, NOT_SENT, CLOSURE, ROADWORK_SHORT,
        ROUTE_NO_POSITION, ROUTE_FAILED, TRIP_STARTED, TRIP_ENDED, ROUTE_FINISHED, SAMPLE,
    }
}

object VoiceDistance {
    enum class Form { PLAIN, AFTER, ABOUT }

    val STEPS = intArrayOf(50, 100, 150, 200, 250, 300, 350, 400, 500, 600, 700, 800, 900, 1000, 1500)
    const val MAX_RELATIVE_ERROR = 0.25

    fun step(meters: Int): Int? {
        if (meters <= 0) return null
        val best = STEPS.minByOrNull { abs(it - meters) } ?: return null
        return if (abs(best - meters).toDouble() <= meters.toDouble() * MAX_RELATIVE_ERROR) best else null
    }

    fun segment(meters: Int, form: Form): SegmentId? {
        val s = step(meters) ?: return null
        return when (form) {
            Form.PLAIN -> SegmentId("dist.$s")
            Form.AFTER -> SegmentId("dist.$s.after")
            Form.ABOUT -> SegmentId("dist.$s.about")
        }
    }
}

object VoiceDuration {
    fun split(seconds: Int): Pair<Int, Int>? {
        if (seconds < 0) return null
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        return if (h > 0 || m > 0) h to m else null
    }
}

object VoiceComposer {
    const val MAX_NUMBER = 299
    const val MAX_ROUNDABOUT_EXIT = 6

    fun segments(event: VoiceEvent, language: VoiceLanguage): List<SegmentId>? = when (language) {
        VoiceLanguage.UZ -> composeUzbek(event)
        VoiceLanguage.RU -> composeRussian(event)
    }

    fun kind(kind: VoiceEvent.Kind): SegmentId = SegmentId(
        when (kind) {
            VoiceEvent.Kind.STATIONARY_CAMERA -> "kind.stationary_camera"
            VoiceEvent.Kind.STATIONARY_RADAR -> "kind.stationary_radar"
            VoiceEvent.Kind.INTELLIGENT_RADAR -> "kind.intelligent_radar"
            VoiceEvent.Kind.MOBILE_RADAR -> "kind.mobile_radar"
            VoiceEvent.Kind.TRIPOD -> "kind.tripod"
            VoiceEvent.Kind.DPS_POST -> "kind.dps_post"
            VoiceEvent.Kind.ACCIDENT -> "kind.accident"
        },
    )

    fun shortKind(kind: VoiceEvent.Kind): SegmentId = when (kind) {
        VoiceEvent.Kind.STATIONARY_CAMERA, VoiceEvent.Kind.INTELLIGENT_RADAR -> SegmentId("kind.camera")
        VoiceEvent.Kind.STATIONARY_RADAR -> SegmentId("kind.radar")
        else -> kind(kind)
    }

    fun uzbekKind(kind: VoiceEvent.Kind): SegmentId = when (kind) {
        VoiceEvent.Kind.STATIONARY_CAMERA -> SegmentId("kind.camera")
        VoiceEvent.Kind.STATIONARY_RADAR, VoiceEvent.Kind.INTELLIGENT_RADAR -> SegmentId("kind.radar")
        else -> kind(kind)
    }

    fun side(side: VoiceEvent.Side): SegmentId = SegmentId(
        when (side) {
            VoiceEvent.Side.AHEAD -> "side.ahead"
            VoiceEvent.Side.AHEAD_LEFT -> "side.ahead_left"
            VoiceEvent.Side.AHEAD_RIGHT -> "side.ahead_right"
        },
    )

    fun action(action: VoiceEvent.Action): List<SegmentId>? = when (action) {
        VoiceEvent.Action.TurnLeft -> listOf(SegmentId("man.turn_left"))
        VoiceEvent.Action.TurnRight -> listOf(SegmentId("man.turn_right"))
        VoiceEvent.Action.SlightLeft -> listOf(SegmentId("man.slight_left"))
        VoiceEvent.Action.SlightRight -> listOf(SegmentId("man.slight_right"))
        VoiceEvent.Action.SharpLeft -> listOf(SegmentId("man.sharp_left"))
        VoiceEvent.Action.SharpRight -> listOf(SegmentId("man.sharp_right"))
        VoiceEvent.Action.Uturn -> listOf(SegmentId("man.uturn"))
        VoiceEvent.Action.KeepLeft -> listOf(SegmentId("man.keep_left"))
        VoiceEvent.Action.KeepRight -> listOf(SegmentId("man.keep_right"))
        VoiceEvent.Action.Merge -> listOf(SegmentId("man.merge"))
        VoiceEvent.Action.OnRamp -> listOf(SegmentId("man.on_ramp"))
        VoiceEvent.Action.OffRamp -> listOf(SegmentId("man.off_ramp"))
        VoiceEvent.Action.Arrived -> listOf(SegmentId("man.arrived"))
        is VoiceEvent.Action.Roundabout -> {
            if (action.exit !in 1..MAX_ROUNDABOUT_EXIT) null
            else listOf(SegmentId("man.roundabout"), SegmentId("man.exit.${action.exit}"))
        }
    }

    private fun lane(run: VoiceEvent.LaneRun): SegmentId = SegmentId("lane." + run.name.lowercase())

    private fun edge(edge: VoiceEvent.LaneEdge): SegmentId = SegmentId(
        when (edge) {
            VoiceEvent.LaneEdge.LEFT -> "lane.edge_left"
            VoiceEvent.LaneEdge.FAR_LEFT -> "lane.edge_far_left"
            VoiceEvent.LaneEdge.RIGHT -> "lane.edge_right"
            VoiceEvent.LaneEdge.KEEP_LEFT -> "man.keep_left"
            VoiceEvent.LaneEdge.KEEP_RIGHT -> "man.keep_right"
        },
    )

    private fun phrase(p: VoiceEvent.Phrase, closureMark: SegmentId): List<SegmentId>? = when (p) {
        VoiceEvent.Phrase.OVERSPEED -> listOf(SegmentId("p.overspeed"))
        VoiceEvent.Phrase.REROUTED -> listOf(SegmentId("p.rerouted"))
        VoiceEvent.Phrase.ARRIVED -> listOf(SegmentId("p.arrived"))
        VoiceEvent.Phrase.ROAD_CLOSURE -> listOf(SegmentId("p.road_closure"))
        VoiceEvent.Phrase.ROAD_CLOSURE_FROM_DRIVERS -> listOf(SegmentId("w.drivers_mark"), SegmentId.COMMA, closureMark)
        VoiceEvent.Phrase.ROADWORK -> listOf(SegmentId("p.roadwork"))
        VoiceEvent.Phrase.REPORT_ACCEPTED -> listOf(SegmentId("p.report_accepted"))
        VoiceEvent.Phrase.REPORT_CONFIRMED -> listOf(SegmentId("p.report_confirmed"))
        VoiceEvent.Phrase.REPORT_AMENDED -> listOf(SegmentId("p.report_amended"))
        VoiceEvent.Phrase.REPORT_DUPLICATE -> listOf(SegmentId("p.report_duplicate"))
        VoiceEvent.Phrase.REPORT_NO_POSITION -> listOf(SegmentId("p.report_no_position"))
        VoiceEvent.Phrase.REPORT_NOT_DRIVING -> listOf(SegmentId("p.report_not_driving"))
        VoiceEvent.Phrase.REPORT_QUEUED_OFFLINE -> listOf(SegmentId("p.offline"), SegmentId.COMMA, SegmentId("w.send_later"))
        VoiceEvent.Phrase.REPORT_QUEUED_SERVER -> listOf(SegmentId("p.server_down"), SegmentId.COMMA, SegmentId("w.send_later"))
        VoiceEvent.Phrase.OFFLINE -> listOf(SegmentId("p.offline"))
        VoiceEvent.Phrase.TOO_OFTEN -> listOf(SegmentId("p.too_often"))
        VoiceEvent.Phrase.REPORT_TOO_SOON -> listOf(SegmentId("p.report_too_soon"))
        VoiceEvent.Phrase.REPORT_TOO_SOON_QUEUED -> listOf(SegmentId("p.report_too_soon_queued"))
        VoiceEvent.Phrase.REPORT_TOO_MANY_ACTIVE -> listOf(SegmentId("p.report_too_many_active"))
        VoiceEvent.Phrase.REPORT_DAILY_CAP -> listOf(SegmentId("p.report_daily_cap"))
        VoiceEvent.Phrase.REPORT_IP_CAP -> listOf(SegmentId("p.report_ip_cap"))
        VoiceEvent.Phrase.REPORT_REFUSED -> listOf(SegmentId("p.report_refused"))
        VoiceEvent.Phrase.SERVER_DOWN -> listOf(SegmentId("p.server_down"))
        VoiceEvent.Phrase.REPORTS_DISABLED -> listOf(SegmentId("p.reports_disabled"))
        VoiceEvent.Phrase.BAD_ANSWER -> listOf(SegmentId("p.bad_answer"))
        VoiceEvent.Phrase.THANKS -> listOf(SegmentId("p.thanks"))
        VoiceEvent.Phrase.REPORT_REMOVED -> listOf(SegmentId("p.report_removed"))
        VoiceEvent.Phrase.NOT_SENT -> listOf(SegmentId("w.not_sent"), SegmentId.COMMA, SegmentId("p.offline"))
        VoiceEvent.Phrase.CLOSURE -> listOf(SegmentId("p.closure"))
        VoiceEvent.Phrase.ROADWORK_SHORT -> listOf(SegmentId("p.roadwork_short"))
        VoiceEvent.Phrase.ROUTE_NO_POSITION -> listOf(SegmentId("p.route_no_position"))
        VoiceEvent.Phrase.ROUTE_FAILED -> listOf(SegmentId("p.route_failed"))
        VoiceEvent.Phrase.TRIP_STARTED -> listOf(SegmentId("p.trip_started"))
        VoiceEvent.Phrase.TRIP_ENDED -> listOf(SegmentId("p.trip_ended"))
        VoiceEvent.Phrase.ROUTE_FINISHED -> listOf(SegmentId("p.route_finished"))
        VoiceEvent.Phrase.SAMPLE -> {
            val d = VoiceDistance.segment(300, VoiceDistance.Form.PLAIN) ?: return null
            listOf(SegmentId("kind.camera"), SegmentId.COMMA, d)
        }
    }

    private fun composeCamera(
        call: VoiceEvent.CameraCall,
        number: (Int) -> List<SegmentId>?,
        kindFn: (VoiceEvent.Kind) -> SegmentId,
        shortFn: (VoiceEvent.Kind) -> SegmentId,
    ): List<SegmentId>? {
        if (call.freshness != VoiceEvent.Freshness.None && call.form != VoiceEvent.CameraForm.Group) return null
        val out = ArrayList<SegmentId>()
        if (call.fromDrivers && call.form != VoiceEvent.CameraForm.Group) {
            out.add(SegmentId("w.drivers_mark"))
            out.add(SegmentId.COMMA)
        }
        when (val f = call.form) {
            VoiceEvent.CameraForm.Group -> {
                val d = VoiceDistance.segment(call.meters, VoiceDistance.Form.PLAIN) ?: return null
                out.addAll(listOf(SegmentId("w.cameras_ahead"), SegmentId.COMMA, d))
            }
            VoiceEvent.CameraForm.Brief -> {
                val d = VoiceDistance.segment(call.meters, VoiceDistance.Form.PLAIN) ?: return null
                out.addAll(listOf(shortFn(call.kind), SegmentId.COMMA, d))
            }
            VoiceEvent.CameraForm.OnRoute -> {
                val d = VoiceDistance.segment(call.meters, VoiceDistance.Form.AFTER) ?: return null
                out.addAll(listOf(SegmentId("w.on_route"), kindFn(call.kind), d))
            }
            is VoiceEvent.CameraForm.Full -> {
                val d = VoiceDistance.segment(call.meters, VoiceDistance.Form.PLAIN) ?: return null
                out.addAll(listOf(kindFn(call.kind), side(f.side), SegmentId.COMMA, d))
            }
        }
        when (val t = call.tail) {
            VoiceEvent.CameraTail.None -> Unit
            is VoiceEvent.CameraTail.Limit -> {
                val v = number(t.limit) ?: return null
                out.add(SegmentId.COMMA); out.add(SegmentId("w.here")); out.addAll(v)
            }
            is VoiceEvent.CameraTail.Speed -> {
                val v = number(t.speed) ?: return null
                out.add(SegmentId.STOP); out.add(SegmentId("w.your_speed")); out.addAll(v)
            }
            is VoiceEvent.CameraTail.SpeedAndLimit -> {
                val s = number(t.speed) ?: return null
                val l = number(t.limit) ?: return null
                out.add(SegmentId.STOP); out.add(SegmentId("w.your_speed")); out.addAll(s)
                out.add(SegmentId.COMMA); out.add(SegmentId("w.limit")); out.addAll(l)
            }
        }
        return out
    }

    private fun composeManeuver(call: VoiceEvent.ManeuverCall): List<SegmentId>? {
        val cmd = action(call.action) ?: return null
        val out = ArrayList<SegmentId>()
        if (call.meters != null) {
            val d = VoiceDistance.segment(call.meters, VoiceDistance.Form.AFTER) ?: return null
            out.add(d); out.add(SegmentId.COMMA)
        }
        out.addAll(cmd)
        if (call.lanes != null) {
            out.add(SegmentId.STOP); out.add(lane(call.lanes))
        } else if (call.edge != null) {
            out.add(SegmentId.STOP); out.add(edge(call.edge))
        }
        return out
    }

    private fun composeUzbek(event: VoiceEvent): List<SegmentId>? = when (event) {
        is VoiceEvent.Camera -> composeCamera(event.call, ::uzbekNumber, ::uzbekKind, ::uzbekKind)
        is VoiceEvent.CameraName -> listOf(uzbekKind(event.kind))
        is VoiceEvent.Maneuver -> composeManeuver(event.call)
        is VoiceEvent.LimitAhead -> {
            val d = VoiceDistance.segment(event.meters, VoiceDistance.Form.AFTER) ?: return null
            val v = uzbekNumber(event.limit) ?: return null
            listOf(d, SegmentId("w.speed_limit")) + v
        }
        is VoiceEvent.Jam -> {
            val d = VoiceDistance.segment(event.meters, VoiceDistance.Form.PLAIN) ?: return null
            val t = uzbekDuration(event.delaySeconds) ?: return null
            listOf(SegmentId("w.jam_ahead"), SegmentId.COMMA, SegmentId("w.about"), d, SegmentId.COMMA, SegmentId("w.plus")) + t
        }
        is VoiceEvent.Detour -> {
            val t = uzbekDuration(event.savingSeconds) ?: return null
            listOf(SegmentId("w.jam_ahead"), SegmentId.STOP) + t + listOf(SegmentId("w.faster_way"))
        }
        is VoiceEvent.Hotspot -> if (event.peak == null) listOf(SegmentId("p.tripod_often"))
        else listOf(SegmentId("p.tripod_often"), SegmentId.COMMA, SegmentId("peak.${event.peak.wire}"))
        is VoiceEvent.PhraseEvent -> phrase(event.phrase, SegmentId("p.road_closure"))
    }

    fun uzbekNumber(value: Int): List<SegmentId>? {
        if (value !in 1..MAX_NUMBER) return null
        val out = ArrayList<SegmentId>()
        var rest = value
        if (rest >= 100) { out.add(SegmentId("num.${rest / 100 * 100}")); rest %= 100 }
        if (rest >= 10) { out.add(SegmentId("num.${rest / 10 * 10}")); rest %= 10 }
        if (rest > 0) out.add(SegmentId("num.$rest"))
        return out
    }

    private fun uzbekDuration(seconds: Int): List<SegmentId>? {
        val (h, m) = VoiceDuration.split(seconds) ?: return null
        val out = ArrayList<SegmentId>()
        if (h > 0) { out.addAll(uzbekNumber(h) ?: return null); out.add(SegmentId("unit.hour")) }
        if (m > 0) { out.addAll(uzbekNumber(m) ?: return null); out.add(SegmentId("unit.minute")) }
        return out
    }

    private fun composeRussian(event: VoiceEvent): List<SegmentId>? = when (event) {
        is VoiceEvent.Camera -> composeCamera(event.call, { russianNumber(it) }, ::kind, ::shortKind)
        is VoiceEvent.CameraName -> listOf(kind(event.kind))
        is VoiceEvent.Maneuver -> composeManeuver(event.call)
        is VoiceEvent.LimitAhead -> {
            val d = VoiceDistance.segment(event.meters, VoiceDistance.Form.AFTER) ?: return null
            val v = russianNumber(event.limit) ?: return null
            listOf(SegmentId("w.speed_limit")) + v + listOf(d)
        }
        is VoiceEvent.Jam -> {
            val d = VoiceDistance.segment(event.meters, VoiceDistance.Form.ABOUT) ?: return null
            val t = russianDuration(event.delaySeconds, accusative = false) ?: return null
            listOf(SegmentId("w.jam_ahead"), SegmentId.COMMA, d, SegmentId.COMMA, SegmentId("w.plus")) + t
        }
        is VoiceEvent.Detour -> {
            val t = russianDuration(event.savingSeconds, accusative = true) ?: return null
            listOf(SegmentId("w.jam_ahead"), SegmentId.STOP, SegmentId("w.faster_way")) + t
        }
        is VoiceEvent.Hotspot -> if (event.peak == null) listOf(SegmentId("p.tripod_often"))
        else listOf(SegmentId("p.tripod_often"), SegmentId.COMMA, SegmentId("peak.${event.peak.wire}"))
        is VoiceEvent.PhraseEvent -> phrase(event.phrase, SegmentId("p.road_closure_mark"))
    }

    fun russianNumber(value: Int, feminine: Boolean = false, accusative: Boolean = false): List<SegmentId>? {
        if (value !in 1..MAX_NUMBER) return null
        val out = ArrayList<SegmentId>()
        var rest = value
        if (rest >= 100) { out.add(SegmentId("num.${rest / 100 * 100}")); rest %= 100 }
        if (rest >= 20) { out.add(SegmentId("num.${rest / 10 * 10}")); rest %= 10 }
        if (rest >= 10) { out.add(SegmentId("num.$rest")); rest = 0 }
        if (rest > 0) {
            val id = when {
                rest == 1 && feminine && accusative -> "num.1.f.acc"
                rest == 1 && feminine -> "num.1.f"
                rest == 2 && feminine -> "num.2.f"
                else -> "num.$rest"
            }
            out.add(SegmentId(id))
        }
        return out
    }

    private fun russianPlural(value: Int): Int {
        val m10 = value % 10
        val m100 = value % 100
        return when {
            m10 == 1 && m100 != 11 -> 0 // one
            m10 in 2..4 && m100 !in 12..14 -> 1 // few
            else -> 2 // many
        }
    }

    private fun russianDuration(seconds: Int, accusative: Boolean): List<SegmentId>? {
        val (h, m) = VoiceDuration.split(seconds) ?: return null
        val out = ArrayList<SegmentId>()
        if (h > 0) {
            out.addAll(russianNumber(h) ?: return null)
            out.add(SegmentId(when (russianPlural(h)) { 0 -> "unit.hour.one"; 1 -> "unit.hour.few"; else -> "unit.hour.many" }))
        }
        if (m > 0) {
            out.addAll(russianNumber(m, feminine = true, accusative = accusative) ?: return null)
            out.add(
                SegmentId(
                    when (russianPlural(m)) {
                        0 -> if (accusative) "unit.minute.one.acc" else "unit.minute.one"
                        1 -> "unit.minute.few"
                        else -> "unit.minute.many"
                    },
                ),
            )
        }
        return out
    }
}

/**
 * Локализованные тексты фраз голоса RU и UZ (зеркало `VoiceText.swift` и `docs/voice_phrases_uz.md`).
 * Используются для TTS-фолбэка, баннеров отказа и сверки записанных сегментов.
 */
object VoiceText {
    fun phrase(phrase: VoiceEvent.Phrase, language: VoiceLanguage): String = when (language) {
        VoiceLanguage.RU -> when (phrase) {
            VoiceEvent.Phrase.OVERSPEED -> "Превышение скорости"
            VoiceEvent.Phrase.REROUTED -> "Маршрут перестроен"
            VoiceEvent.Phrase.ARRIVED -> "Вы прибыли"
            VoiceEvent.Phrase.ROAD_CLOSURE -> "Впереди перекрытие дороги"
            VoiceEvent.Phrase.ROAD_CLOSURE_FROM_DRIVERS -> "Отметка водителей: впереди перекрытие"
            VoiceEvent.Phrase.ROADWORK -> "Впереди ремонт дороги"
            VoiceEvent.Phrase.REPORT_ACCEPTED -> "Принято, спасибо"
            VoiceEvent.Phrase.REPORT_CONFIRMED -> "Подтвердили, спасибо"
            VoiceEvent.Phrase.REPORT_AMENDED -> "Тип уточнён"
            VoiceEvent.Phrase.REPORT_DUPLICATE -> "Уже отметили здесь"
            VoiceEvent.Phrase.REPORT_NO_POSITION -> "Ждём спутники"
            VoiceEvent.Phrase.REPORT_NOT_DRIVING -> "Отметка ставится в движении"
            VoiceEvent.Phrase.REPORT_QUEUED_OFFLINE -> "Нет связи, отправлю позже"
            VoiceEvent.Phrase.REPORT_QUEUED_SERVER -> "Сервер не отвечает, отправлю позже"
            VoiceEvent.Phrase.OFFLINE -> "Нет связи"
            VoiceEvent.Phrase.TOO_OFTEN -> "Слишком часто, подождите минуту"
            VoiceEvent.Phrase.REPORT_TOO_SOON -> "Только что отмечали, подождите пару минут"
            VoiceEvent.Phrase.REPORT_TOO_SOON_QUEUED -> "Только что отмечали — отправлю через пару минут"
            VoiceEvent.Phrase.REPORT_TOO_MANY_ACTIVE -> "Ваших отметок на карте уже много"
            VoiceEvent.Phrase.REPORT_DAILY_CAP -> "На сегодня лимит отметок исчерпан"
            VoiceEvent.Phrase.REPORT_IP_CAP -> "С этой сети слишком много отметок"
            VoiceEvent.Phrase.REPORT_REFUSED -> "Сервер отклонил отметку"
            VoiceEvent.Phrase.SERVER_DOWN -> "Сервер не отвечает"
            VoiceEvent.Phrase.REPORTS_DISABLED -> "Отметки сейчас выключены"
            VoiceEvent.Phrase.BAD_ANSWER -> "Странный ответ сервера"
            VoiceEvent.Phrase.THANKS -> "Спасибо!"
            VoiceEvent.Phrase.REPORT_REMOVED -> "Отметка убрана"
            VoiceEvent.Phrase.NOT_SENT -> "Не отправилось, нет связи"
            VoiceEvent.Phrase.CLOSURE -> "Перекрыто"
            VoiceEvent.Phrase.ROADWORK_SHORT -> "Ремонт"
            VoiceEvent.Phrase.ROUTE_NO_POSITION -> "Не вижу точного положения — маршрут пока не построить"
            VoiceEvent.Phrase.ROUTE_FAILED -> "Маршрут не построился"
            VoiceEvent.Phrase.TRIP_STARTED -> "Поездка началась — слежу за камерами"
            VoiceEvent.Phrase.TRIP_ENDED -> "Поездка завершена"
            VoiceEvent.Phrase.ROUTE_FINISHED -> "Маршрут завершён"
            VoiceEvent.Phrase.SAMPLE -> "Камера, триста метров"
        }
        VoiceLanguage.UZ -> when (phrase) {
            VoiceEvent.Phrase.OVERSPEED -> "Tezlik oshirildi"
            VoiceEvent.Phrase.REROUTED -> "Marshrut qayta qurildi"
            VoiceEvent.Phrase.ARRIVED -> "Siz yetib keldingiz"
            VoiceEvent.Phrase.ROAD_CLOSURE -> "Oldinda yoʻl yopiq"
            VoiceEvent.Phrase.ROAD_CLOSURE_FROM_DRIVERS -> "Haydovchilar belgisi: oldinda yoʻl yopiq"
            VoiceEvent.Phrase.ROADWORK -> "Oldinda yoʻl taʼmirlanmoqda"
            VoiceEvent.Phrase.REPORT_ACCEPTED -> "Qabul qilindi, rahmat"
            VoiceEvent.Phrase.REPORT_CONFIRMED -> "Tasdiqlandi, rahmat"
            VoiceEvent.Phrase.REPORT_AMENDED -> "Turi aniqlashtirildi"
            VoiceEvent.Phrase.REPORT_DUPLICATE -> "Bu yerda allaqachon belgilangan"
            VoiceEvent.Phrase.REPORT_NO_POSITION -> "Sunʼiy yoʻldoshlarni kutmoqdamiz"
            VoiceEvent.Phrase.REPORT_NOT_DRIVING -> "Belgi harakat paytida qoʻyiladi"
            VoiceEvent.Phrase.REPORT_QUEUED_OFFLINE -> "Aloqa yoʻq, keyinroq yuboraman"
            VoiceEvent.Phrase.REPORT_QUEUED_SERVER -> "Server javob bermayapti, keyinroq yuboraman"
            VoiceEvent.Phrase.OFFLINE -> "Aloqa yoʻq"
            VoiceEvent.Phrase.TOO_OFTEN -> "Juda tez-tez, bir daqiqa kuting"
            VoiceEvent.Phrase.REPORT_TOO_SOON -> "Hozirgina belgilangan, bir-ikki daqiqa kuting"
            VoiceEvent.Phrase.REPORT_TOO_SOON_QUEUED -> "Hozirgina belgilangan — bir-ikki daqiqadan soʻng yuboraman"
            VoiceEvent.Phrase.REPORT_TOO_MANY_ACTIVE -> "Xaritada belgilaringiz allaqachon koʻp"
            VoiceEvent.Phrase.REPORT_DAILY_CAP -> "Bugungi belgilar limiti tugadi"
            VoiceEvent.Phrase.REPORT_IP_CAP -> "Bu tarmoqdan belgilar juda koʻp"
            VoiceEvent.Phrase.REPORT_REFUSED -> "Server belgini rad etdi"
            VoiceEvent.Phrase.SERVER_DOWN -> "Server javob bermayapti"
            VoiceEvent.Phrase.REPORTS_DISABLED -> "Belgilar hozir oʻchirilgan"
            VoiceEvent.Phrase.BAD_ANSWER -> "Serverdan gʻalati javob"
            VoiceEvent.Phrase.THANKS -> "Rahmat!"
            VoiceEvent.Phrase.REPORT_REMOVED -> "Belgi olib tashlandi"
            VoiceEvent.Phrase.NOT_SENT -> "Yuborilmadi, aloqa yoʻq"
            VoiceEvent.Phrase.CLOSURE -> "Yopiq"
            VoiceEvent.Phrase.ROADWORK_SHORT -> "Taʼmir"
            VoiceEvent.Phrase.ROUTE_NO_POSITION -> "Aniq joylashuv yoʻq — hozircha yoʻnalish tuzib boʻlmaydi"
            VoiceEvent.Phrase.ROUTE_FAILED -> "Yoʻnalish tuzilmadi"
            VoiceEvent.Phrase.TRIP_STARTED -> "Safar boshlandi — kameralarni kuzatyapman"
            VoiceEvent.Phrase.TRIP_ENDED -> "Safar yakunlandi"
            VoiceEvent.Phrase.ROUTE_FINISHED -> "Marshrut yakunlandi"
            VoiceEvent.Phrase.SAMPLE -> "Kamera, uch yuz metr"
        }
    }

    /** Фраза для причины 429 (`ReportRateLimit.Reason`). */
    fun rateLimitPhrase(reason: ReportRateLimit.Reason): VoiceEvent.Phrase = when (reason) {
        ReportRateLimit.Reason.TOO_SOON -> VoiceEvent.Phrase.REPORT_TOO_SOON
        ReportRateLimit.Reason.TOO_MANY_ACTIVE -> VoiceEvent.Phrase.REPORT_TOO_MANY_ACTIVE
        ReportRateLimit.Reason.DAILY_CAP -> VoiceEvent.Phrase.REPORT_DAILY_CAP
        ReportRateLimit.Reason.IP_CAP -> VoiceEvent.Phrase.REPORT_IP_CAP
        ReportRateLimit.Reason.OTHER -> VoiceEvent.Phrase.TOO_OFTEN
    }
}

/**
 * Сценарий записанных сегментов диктора (зеркало `VoiceScript.swift` для фраз `p.*`).
 */
object VoiceScript {
    val russianPhrases: Map<SegmentId, String> = mapOf(
        SegmentId("p.overspeed") to "Превышение скорости",
        SegmentId("p.rerouted") to "Маршрут перестроен",
        SegmentId("p.arrived") to "Вы прибыли",
        SegmentId("p.road_closure") to "Впереди перекрытие дороги",
        SegmentId("p.road_closure_mark") to "впереди перекрытие",
        SegmentId("p.roadwork") to "Впереди ремонт дороги",
        SegmentId("p.tripod_often") to "Здесь часто ставят треногу",
        SegmentId("p.report_accepted") to "Принято, спасибо",
        SegmentId("p.report_confirmed") to "Подтвердили, спасибо",
        SegmentId("p.report_amended") to "Тип уточнён",
        SegmentId("p.report_duplicate") to "Уже отметили здесь",
        SegmentId("p.report_no_position") to "Ждём спутники",
        SegmentId("p.report_not_driving") to "Отметка ставится в движении",
        SegmentId("p.offline") to "Нет связи",
        SegmentId("p.too_often") to "Слишком часто, подождите минуту",
        SegmentId("p.report_too_soon") to "Только что отмечали, подождите пару минут",
        SegmentId("p.report_too_soon_queued") to "Только что отмечали — отправлю через пару минут",
        SegmentId("p.report_too_many_active") to "Ваших отметок на карте уже много",
        SegmentId("p.report_daily_cap") to "На сегодня лимит отметок исчерпан",
        SegmentId("p.report_ip_cap") to "С этой сети слишком много отметок",
        SegmentId("p.report_refused") to "Сервер отклонил отметку",
        SegmentId("p.server_down") to "Сервер не отвечает",
        SegmentId("p.reports_disabled") to "Отметки сейчас выключены",
        SegmentId("p.bad_answer") to "Странный ответ сервера",
        SegmentId("p.thanks") to "Спасибо!",
        SegmentId("p.report_removed") to "Отметка убрана",
        SegmentId("p.closure") to "Перекрыто",
        SegmentId("p.roadwork_short") to "Ремонт",
        SegmentId("p.route_no_position") to "Не вижу точного положения — маршрут пока не построить",
        SegmentId("p.route_failed") to "Маршрут не построился",
        SegmentId("p.trip_started") to "Поездка началась — слежу за камерами",
        SegmentId("p.trip_ended") to "Поездка завершена",
        SegmentId("p.route_finished") to "Маршрут завершён",
    )

    val uzbekPhrases: Map<SegmentId, String> = mapOf(
        SegmentId("p.overspeed") to "Tezlik oshirildi",
        SegmentId("p.rerouted") to "Marshrut qayta qurildi",
        SegmentId("p.arrived") to "Siz yetib keldingiz",
        SegmentId("p.road_closure") to "Oldinda yoʻl yopiq",
        SegmentId("p.roadwork") to "Oldinda yoʻl taʼmirlanmoqda",
        SegmentId("p.tripod_often") to "Bu yerda tez-tez uchoyoq qoʻyiladi",
        SegmentId("p.report_accepted") to "Qabul qilindi, rahmat",
        SegmentId("p.report_confirmed") to "Tasdiqlandi, rahmat",
        SegmentId("p.report_amended") to "Turi aniqlashtirildi",
        SegmentId("p.report_duplicate") to "Bu yerda allaqachon belgilangan",
        SegmentId("p.report_no_position") to "Sunʼiy yoʻldoshlarni kutmoqdamiz",
        SegmentId("p.report_not_driving") to "Belgi harakat paytida qoʻyiladi",
        SegmentId("p.offline") to "Aloqa yoʻq",
        SegmentId("p.too_often") to "Juda tez-tez, bir daqiqa kuting",
        SegmentId("p.report_too_soon") to "Hozirgina belgilangan, bir-ikki daqiqa kuting",
        SegmentId("p.report_too_soon_queued") to "Hozirgina belgilangan — bir-ikki daqiqadan soʻng yuboraman",
        SegmentId("p.report_too_many_active") to "Xaritada belgilaringiz allaqachon koʻp",
        SegmentId("p.report_daily_cap") to "Bugungi belgilar limiti tugadi",
        SegmentId("p.report_ip_cap") to "Bu tarmoqdan belgilar juda koʻp",
        SegmentId("p.report_refused") to "Server belgini rad etdi",
        SegmentId("p.server_down") to "Server javob bermayapti",
        SegmentId("p.reports_disabled") to "Belgilar hozir oʻchirilgan",
        SegmentId("p.bad_answer") to "Serverdan gʻalati javob",
        SegmentId("p.thanks") to "Rahmat!",
        SegmentId("p.report_removed") to "Belgi olib tashlandi",
        SegmentId("p.closure") to "Yopiq",
        SegmentId("p.roadwork_short") to "Taʼmir",
        SegmentId("p.route_no_position") to "Aniq joylashuv yoʻq — hozircha yoʻnalish tuzib boʻlmaydi",
        SegmentId("p.route_failed") to "Yoʻnalish tuzilmadi",
        SegmentId("p.trip_started") to "Safar boshlandi — kameralarni kuzatyapman",
        SegmentId("p.trip_ended") to "Safar yakunlandi",
        SegmentId("p.route_finished") to "Marshrut yakunlandi",
    )

    fun phraseText(id: SegmentId, language: VoiceLanguage): String? = when (language) {
        VoiceLanguage.RU -> russianPhrases[id]
        VoiceLanguage.UZ -> uzbekPhrases[id]
    }
}

/** Фонетическая подготовка узбекского текста под турецкий TTS `tr-TR` (`UzbekSpeech.swift`). */
object UzbekSpeech {
    const val FALLBACK_VOICE_LANGUAGE = "tr-TR"
    private val ones = arrayOf("nol", "bir", "ikki", "uch", "to‘rt", "besh", "olti", "yetti", "sakkiz", "to‘qqiz")
    private val tens = arrayOf("", "o‘n", "yigirma", "o‘ttiz", "qirq", "ellik", "oltmish", "yetmish", "sakson", "to‘qson")
    private val replacements = listOf(
        "o‘" to "ö", "o'" to "ö", "oʻ" to "ö", "oʼ" to "ö",
        "g‘" to "g", "g'" to "g", "gʻ" to "g", "gʼ" to "g",
        "sh" to "ş", "ch" to "ç", "Sh" to "Ş", "Ch" to "Ç",
        "x" to "h", "X" to "H",
        "q" to "k", "Q" to "K",
        "j" to "c", "J" to "C",
        "ʼ" to "", "’" to "",
    )

    fun spoken(text: String): String = transliterate(spellingOutNumbers(text))

    fun numeral(value: Int): String {
        if (value < 0 || value >= 10_000) return value.toString()
        val parts = ArrayList<String>(4)
        var rest = value
        if (rest >= 1000) {
            val th = rest / 1000
            parts.add(if (th == 1) "ming" else "${ones[th]} ming")
            rest %= 1000
        }
        if (rest >= 100) {
            val h = rest / 100
            parts.add(if (h == 1) "yuz" else "${ones[h]} yuz")
            rest %= 100
        }
        if (rest >= 10) {
            parts.add(tens[rest / 10])
            rest %= 10
        }
        if (rest > 0 || parts.isEmpty()) parts.add(ones[rest])
        return parts.joinToString(" ")
    }

    fun spellingOutNumbers(text: String): String {
        val sb = StringBuilder(text.length + 16)
        val digits = StringBuilder()
        for (ch in text) {
            if (ch.isDigit()) {
                digits.append(ch)
            } else {
                if (digits.isNotEmpty()) {
                    val s = digits.toString()
                    sb.append(s.toIntOrNull()?.let(::numeral) ?: s)
                    digits.clear()
                }
                sb.append(ch)
            }
        }
        if (digits.isNotEmpty()) {
            val s = digits.toString()
            sb.append(s.toIntOrNull()?.let(::numeral) ?: s)
        }
        return sb.toString()
    }

    fun transliterate(text: String): String {
        var r = text
        for ((from, to) in replacements) r = r.replace(from, to)
        return r
    }
}

// --- Политики интерфейса карты ---

enum class MapMode { IDLE, DRIVING, NAVIGATING }

object MapTopQueue {
    enum class Item {
        UPDATE, ACCESS, CAMERAS_FAILED, OFFLINE, SERVER_DOWN,
        ACCESS_ALWAYS, ANNOUNCEMENT, NOTIFICATIONS, ICE_TODAY,
        OVERHEATED, SAVING_BATTERY, NO_LIMITS, HINT,
    }

    val IN_TRIP: Set<Item> = setOf(
        Item.ACCESS, Item.CAMERAS_FAILED, Item.OFFLINE,
        Item.SERVER_DOWN, Item.SAVING_BATTERY, Item.HINT,
    )

    fun pick(wanted: Set<Item>, inTrip: Boolean): Item? {
        val allowed = if (inTrip) wanted.intersect(IN_TRIP) else wanted
        return allowed.minByOrNull { it.ordinal }
    }
}

object RoadPromptPolicy {
    enum class Comeback { OWN_WINDOW, IF_TIME_LEFT, NEXT_STOP, ALWAYS }

    enum class Kind(val comeback: Comeback) {
        NEW_CAMERAS(Comeback.ALWAYS),
        CORRIDOR(Comeback.ALWAYS),
        LATE(Comeback.NEXT_STOP),
        ROAD_WEATHER(Comeback.IF_TIME_LEFT),
        PASS_QUESTION(Comeback.IF_TIME_LEFT),
        DETOUR(Comeback.IF_TIME_LEFT),
        MUTE_NOTICE(Comeback.IF_TIME_LEFT),
        OWN_TOUCH(Comeback.OWN_WINDOW),
    }

    data class Candidate(
        val kind: Kind,
        val id: String,
        val remainingSec: Double? = null,
        val preempted: Boolean = false,
    )

    data class Outcome(val shown: Candidate? = null, val expired: List<String> = emptyList())

    fun decide(
        candidates: List<Candidate>,
        covered: Boolean,
        standing: Boolean,
        floor: Kind? = null,
        minReturn: Double = AppConfig.ROAD_PROMPT_MIN_RETURN_SECONDS,
    ): Outcome {
        val expired = ArrayList<String>()
        val eligible = ArrayList<Candidate>()
        for (c in candidates) {
            val verdict = when {
                c.kind.comeback == Comeback.OWN_WINDOW -> {
                    when {
                        c.remainingSec != null && c.remainingSec <= 0.0 -> 0 // wait
                        !c.preempted -> 1 // show
                        (c.remainingSec ?: 0.0) >= minReturn -> 1
                        else -> 0
                    }
                }
                c.remainingSec != null && c.remainingSec <= 0.0 -> -1 // expire
                !c.preempted -> 1
                c.kind.comeback == Comeback.ALWAYS -> 1
                c.kind.comeback == Comeback.IF_TIME_LEFT -> if ((c.remainingSec ?: Double.POSITIVE_INFINITY) >= minReturn) 1 else -1
                c.kind.comeback == Comeback.NEXT_STOP -> {
                    if (c.remainingSec != null && c.remainingSec < minReturn) -1 else if (standing) 1 else 0
                }
                else -> 0
            }
            when (verdict) {
                1 -> if (floor == null || c.kind.ordinal >= floor.ordinal) eligible.add(c)
                -1 -> expired.add(c.id)
            }
        }
        val shown = if (covered) null else eligible.maxByOrNull { it.kind.ordinal }
        return Outcome(shown, expired)
    }
}

class RoadPromptClock {
    var shownBefore: Double = 0.0
        private set
    var visibleSinceSec: Double? = null
        private set
    var preempted: Boolean = false
        private set

    fun show(atSec: Double) {
        if (visibleSinceSec == null) visibleSinceSec = atSec
    }

    fun hide(atSec: Double) {
        val since = visibleSinceSec ?: return
        shownBefore += max(0.0, atSec - since)
        visibleSinceSec = null
        preempted = true
    }

    fun remaining(totalSec: Double, atSec: Double): Double {
        val shown = shownBefore + (visibleSinceSec?.let { max(0.0, atSec - it) } ?: 0.0)
        return max(0.0, totalSec - shown)
    }
}

/** Разбор диплинков `radarmap://` с проверкой доверия (внутренний токен vs внешний URL). */
sealed class DeepLink {
    data class OpenPlace(val lat: Double, val lon: Double, val label: String? = null) : DeepLink()
    data class RouteTo(val lat: Double, val lon: Double, val label: String? = null) : DeepLink()
    data object GoHome : DeepLink()
    data object GoWork : DeepLink()
    data object StartTrip : DeepLink()
    data object StopTrip : DeepLink()
    data object ReportRadar : DeepLink()
    data object ToggleSound : DeepLink()
    data object OpenStats : DeepLink()
    data object OpenFines : DeepLink()

    data class Parsed(val link: DeepLink, val isTrustedInternal: Boolean)

    companion object {
        fun parse(uriString: String, internalSecret: String?): Parsed? {
            if (!uriString.startsWith("radarmap://", ignoreCase = true)) return null
            val body = uriString.substringAfter("://")
            val host = body.substringBefore('?').substringBefore('/').lowercase()
            val queryStr = body.substringAfter('?', "")
            val params = queryStr.split('&').mapNotNull { kv ->
                val idx = kv.indexOf('=')
                if (idx <= 0) null else kv.substring(0, idx) to java.net.URLDecoder.decode(kv.substring(idx + 1), "UTF-8")
            }.toMap()
            val token = params["t"]
            val trusted = internalSecret != null && token != null && token == internalSecret

            val link: DeepLink = when (host) {
                "home" -> GoHome
                "work" -> GoWork
                "trip" -> if (params["action"] == "stop") StopTrip else StartTrip
                "report" -> ReportRadar
                "sound" -> ToggleSound
                "stats", "itogi" -> OpenStats
                "fines" -> OpenFines
                "route", "place" -> {
                    val lat = params["lat"]?.toDoubleOrNull() ?: return null
                    val lon = params["lon"]?.toDoubleOrNull() ?: return null
                    if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
                    val label = params["q"]?.take(80)
                    if (host == "route") RouteTo(lat, lon, label) else OpenPlace(lat, lon, label)
                }
                else -> return null
            }
            return Parsed(link, trusted)
        }
    }
}
