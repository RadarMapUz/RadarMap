package uz.radarmap.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** Контекст движения «город или трасса» (из `AlertPolicy.Context`). */
enum class AlertContext { CITY, HIGHWAY }

/** Тип устройства фиксации (зеркало `CameraType` в `Camera.swift`). */
sealed class CameraType {
    data object StationaryCamera : CameraType()
    data object StationaryRadar : CameraType()
    data object IntelligentRadar : CameraType()
    data object MobileRadar : CameraType()
    data object Tripod : CameraType()
    data object DpsPost : CameraType()
    data object Accident : CameraType()
    data class Other(val raw: String) : CameraType()

    val sourceString: String
        get() = when (this) {
            StationaryCamera -> "Стационар камера"
            StationaryRadar -> "Стационар радар"
            IntelligentRadar -> "Интеллектуал + радар"
            MobileRadar -> "Передвижной радар"
            Tripod -> "Тренога"
            DpsPost -> "Пост ДПС"
            Accident -> "ДТП"
            is Other -> raw
        }

    /** Измеряет ли скорость (попадает в проезды, рейтинг и возможные штрафы). */
    val recordsPasses: Boolean
        get() = this !is DpsPost && this !is Accident

    /** Внезапная краудсорсинговая точка (никогда не глушится, расширенный коридор). */
    val isSudden: Boolean
        get() = this is MobileRadar || this is Tripod || this is Accident

    /** Отметка водителей на ромбе: тренога или передвижной радар (янтарь пока свежая, графит когда погасла). */
    val isLiveMark: Boolean
        get() = this is Tripod || this is MobileRadar

    val symbolName: String
        get() = when (this) {
            StationaryCamera -> "camera.fill"
            StationaryRadar -> "speedometer"
            IntelligentRadar -> "sensor.tag.radiowaves.forward.fill"
            MobileRadar -> "dot.radiowaves.left.and.right"
            Tripod -> "light.beacon.max.fill"
            DpsPost -> "shield.lefthalf.filled"
            Accident -> "exclamationmark.triangle.fill"
            is Other -> "mappin"
        }

    companion object {
        fun fromRaw(raw: String): CameraType = when (raw) {
            "Стационар камера", "Statsionar kamera" -> StationaryCamera
            "Стационар радар", "Statsionar radar" -> StationaryRadar
            "Интеллектуал + радар", "Intellektual + radar" -> IntelligentRadar
            "Передвижной радар", "radar" -> MobileRadar
            "Тренога", "tripod" -> Tripod
            "Пост ДПС", "post" -> DpsPost
            "ДТП", "accident" -> Accident
            else -> Other(raw)
        }
    }
}

@Serializable
data class TripodFreshnessInfo(
    val confirmedEpochSec: Long? = null,
    val createdEpochSec: Long? = null,
    val trust: Int? = null,
    val doubted: Int = 0,
    val confirmed: Boolean = true,
)

/**
 * Свежесть и доверие отметки водителей (зеркало `TripodFreshness.swift`):
 * - Активна (`isActive`): пока не прошло 40 мин с последнего «Стоит» (или создания) и `doubted == 0`.
 * - Неподтверждённая (`isUnconfirmed`): строго по флагу `confirmed` сервера, не по `trust`.
 * - Таймер погасания (`fadesAt` / `nextFade`): единый дедлайн перекраски без нового ответа сервера.
 */
object TripodFreshness {
    const val STALE_SECONDS: Long = AppConfig.TRIPOD_STALE_MINUTES * 60L

    fun lastEvent(info: TripodFreshnessInfo): Long? =
        info.confirmedEpochSec?.takeIf { it > 0L } ?: info.createdEpochSec?.takeIf { it > 0L }

    fun isActive(info: TripodFreshnessInfo, nowEpochSec: Long): Boolean {
        val last = lastEvent(info)
        if (info.trust == null || last == null) return info.confirmed
        return info.doubted == 0 && nowEpochSec < last + STALE_SECONDS
    }

    fun isUnconfirmed(info: TripodFreshnessInfo): Boolean = !info.confirmed

    fun fadesAt(info: TripodFreshnessInfo): Long? {
        if (info.trust == null || info.doubted != 0) return null
        return lastEvent(info)?.let { it + STALE_SECONDS }
    }

    fun nextFade(infos: Iterable<TripodFreshnessInfo>, nowEpochSec: Long): Long? {
        var earliest: Long? = null
        for (info in infos) {
            val t = fadesAt(info) ?: continue
            if (t > nowEpochSec && (earliest == null || t < earliest)) {
                earliest = t
            }
        }
        return earliest
    }
}

/** Камера видеофиксации / радар / краудсорсинговая точка (зеркало `Camera` в `Camera.swift`). */
@Serializable
data class Camera(
    val id: Int,
    val region: String = "",
    val city: String = "",
    val location: String = "",
    val lat: Double,
    val lon: Double,
    val type: String,
    val violations: List<String>? = null,
    val needsReview: Boolean? = null,
    val axis: Int? = null,
    val dir: Int? = null,
    val lanes: Int? = null,
    val cls: String? = null,
    val road: List<Int>? = null,
    val split: Boolean? = null,
    val twin: Boolean? = null,
    val speedLimit: Int? = null,
    val mobileConfirmed: Boolean? = null,
    @Transient val mobileExpiresEpochSec: Long? = null,
    @Transient val mobileFresh: TripodFreshnessInfo? = null,
) {
    val coordinate: GeoPoint get() = GeoPoint(lat, lon)
    val kind: CameraType get() = CameraType.fromRaw(type)
    val roadClass: RoadClass get() = RoadClass.fromOsm(cls)
    val effectiveViolations: List<String> get() = violations ?: defaultViolations(type)

    val displayTitle: String
        get() = when {
            location.isNotEmpty() -> location
            city.isNotEmpty() -> city
            else -> region
        }

    val subtitle: String
        get() = listOf(city, region).filter { it.isNotEmpty() }.joinToString(", ")

    val isApproximate: Boolean get() = needsReview == true
    val isUnconfirmedMobile: Boolean get() = mobileConfirmed == false

    /** Свежая живая отметка водителей (тренога / передвижной радар -> янтарь, затем графит). */
    fun isActiveLiveMark(nowEpochSec: Long = System.currentTimeMillis() / 1000L): Boolean {
        if (!kind.isLiveMark || mobileConfirmed == null) return false
        val f = mobileFresh
        return if (f != null) TripodFreshness.isActive(f, nowEpochSec) else mobileConfirmed
    }

    /** Неподтверждённая живая отметка водителей (пунктир и «?»; доверие, не свежесть). */
    val isUnconfirmedLiveMark: Boolean get() = kind.isLiveMark && mobileConfirmed == false

    fun isExpiredMobile(nowEpochSec: Long): Boolean =
        mobileExpiresEpochSec != null && mobileExpiresEpochSec <= nowEpochSec

    val hasTrustedRoadProfile: Boolean get() = roadClass.isVehicleRoad

    val profileMayMute: Boolean
        get() = hasTrustedRoadProfile &&
            (cls == null || cls !in AppConfig.MINOR_SNAP_ROAD_CLASSES) &&
            needsReview != true

    val sidesAreProven: Boolean
        get() {
            if (!profileMayMute) return false
            if (twin == true) return true
            return split == false
        }

    val allowsDirectionGate: Boolean get() = dir != null && sidesAreProven
    val markerDirection: Int? get() = if (allowsDirectionGate) dir else null

    /** Перенос координаты сбрасывает дорожный профиль, т.к. он был снят в старой точке. */
    fun moved(lat: Double, lon: Double): Camera = Camera(
        id = id,
        region = region,
        city = city,
        location = location,
        lat = lat,
        lon = lon,
        type = type,
        violations = violations,
        needsReview = needsReview,
    )

    fun withoutTwin(): Camera = copy(twin = null)

    fun retyped(newType: String): Camera = copy(
        type = newType,
        violations = defaultViolations(newType),
    )

    companion object {
        val STANDARD_VIOLATIONS = listOf(
            "йўл белгилари",
            "хавфсизлик камаридан фойдаланиш",
            "тезликни ошириш",
            "қизил чироқда бўйсунмасдан ўтиш",
            "қарама қарши йўналишда ҳаракатланиш",
            "тўхташ қоидаларини бузиш",
            "тўхтаб туриш қоидаларини бузиш",
            "қизил чироқда тўхташ чизиғини босиб кириш",
        )
        val RADAR_VIOLATIONS = listOf("тезликни ошириш")

        fun defaultViolations(rawType: String): List<String> = when (CameraType.fromRaw(rawType)) {
            CameraType.StationaryCamera, CameraType.IntelligentRadar -> STANDARD_VIOLATIONS
            CameraType.StationaryRadar, CameraType.MobileRadar, CameraType.Tripod -> RADAR_VIOLATIONS
            CameraType.DpsPost, CameraType.Accident, is CameraType.Other -> emptyList()
        }
    }
}

/** Пол фиксации ПДД РУз: ниже 60 км/ч камеры не штрафуют (`EnforcedLimit`). */
object EnforcedLimit {
    fun applied(roadLimitKmh: Int?): Int? =
        roadLimitKmh?.let { maxOf(it, AppConfig.ENFORCED_LIMIT_FLOOR_KMH) }
}

// --- Правки модератора (overrides.json) ---

@Serializable
data class CameraOverride(
    val id: Int,
    val op: Operation,
    val lat: Double? = null,
    val lon: Double? = null,
    val type: String? = null,
) {
    @Serializable
    enum class Operation {
        @SerialName("hide") HIDE,
        @SerialName("move") MOVE,
        @SerialName("retype") RETYPE,
    }
}

@Serializable
data class CameraOverrides(
    val version: Int = 0,
    val updatedAt: String? = null,
    val items: List<CameraOverride> = emptyList(),
) {
    companion object {
        val EMPTY = CameraOverrides()
    }
}

object CameraOverrideEngine {
    data class Result(
        val cameras: List<Camera>,
        val hidden: Int = 0,
        val moved: Int = 0,
        val retyped: Int = 0,
        val rejected: Int = 0,
    )

    fun isNotOlder(fresh: CameraOverrides, current: CameraOverrides): Boolean =
        fresh.version >= current.version

    /** Предохранитель от массового скрытия/переноса базы (правило 20). */
    fun isSane(overrides: CameraOverrides, baseCount: Int): Boolean {
        if (baseCount <= 0) return false
        val hides = overrides.items.count { it.op == CameraOverride.Operation.HIDE }
        val moves = overrides.items.count { it.op == CameraOverride.Operation.MOVE }
        val base = baseCount.toDouble()
        return (hides + moves) <= base * AppConfig.OVERRIDE_MAX_HIDDEN_SHARE &&
            moves <= base * AppConfig.OVERRIDE_MAX_MOVED_SHARE
    }

    fun apply(overrides: CameraOverrides, cameras: List<Camera>): Result {
        if (overrides.items.isEmpty()) return Result(cameras)
        val byId = HashMap<Int, CameraOverride>(overrides.items.size)
        for (item in overrides.items) byId[item.id] = item

        val out = ArrayList<Camera>(cameras.size)
        var hidden = 0
        var moved = 0
        var retyped = 0
        var rejected = 0

        for (cam in cameras) {
            val ov = byId[cam.id]
            if (ov == null) {
                out.add(cam)
                continue
            }
            when (ov.op) {
                CameraOverride.Operation.HIDE -> hidden++
                CameraOverride.Operation.MOVE -> {
                    val lat = ov.lat
                    val lon = ov.lon
                    if (lat == null || lon == null || !isPlausibleMove(cam, lat, lon)) {
                        rejected++
                        out.add(cam)
                    } else {
                        out.add(cam.moved(lat, lon))
                        moved++
                    }
                }
                CameraOverride.Operation.RETYPE -> {
                    val t = ov.type
                    if (t.isNullOrEmpty()) {
                        rejected++
                        out.add(cam)
                    } else {
                        out.add(cam.retyped(t))
                        retyped++
                    }
                }
            }
        }
        return Result(out, hidden, moved, retyped, rejected)
    }

    private fun isPlausibleMove(camera: Camera, lat: Double, lon: Double): Boolean {
        if (!AppConfig.isInsideUzbekistan(lat, lon)) return false
        return GeoMath.fastDistance(camera.lat, camera.lon, lat, lon) <= AppConfig.OVERRIDE_MAX_MOVE_METERS
    }
}
