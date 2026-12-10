package uz.radarmap.domain

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

// --- RemoteConfig (config.json) ---

@Serializable
data class RemoteConfig(
    val minVersion: String? = null,
    val message: Message? = null,
    val mobilePollInterval: Double? = null,
    val trafficPollInterval: Double? = null,
    val features: Features? = null,
) {
    @Serializable
    data class Message(
        val title: String,
        val body: String? = null,
        val until: Double? = null,
    )

    @Serializable
    data class Features(
        val routing: Boolean? = null,
        val mobileReports: Boolean? = null,
        val metrics: Boolean? = null,
        val traffic: Boolean? = null,
        val etaShare: Boolean? = null,
        val roadWeather: Boolean? = null,
        val laneOverlay: Boolean? = null,
        val weatherToday: Boolean? = null,
    )

    val isRoutingEnabled: Boolean get() = features?.routing ?: true
    val areMobileReportsEnabled: Boolean get() = features?.mobileReports ?: true
    val areMetricsEnabled: Boolean get() = features?.metrics ?: true
    val isTrafficEnabled: Boolean get() = features?.traffic ?: true
    val isEtaShareEnabled: Boolean get() = features?.etaShare ?: true
    val isRoadWeatherEnabled: Boolean get() = features?.roadWeather ?: true
    val isLaneOverlayEnabled: Boolean get() = features?.laneOverlay ?: true
    val isWeatherTodayEnabled: Boolean get() = features?.weatherToday ?: true

    val pollInterval: Double
        get() {
            val v = mobilePollInterval ?: return AppConfig.MOBILE_POLL_INTERVAL_SECONDS
            return if (v in AppConfig.REMOTE_CONFIG_POLL_MIN_SECONDS..AppConfig.REMOTE_CONFIG_POLL_MAX_SECONDS) {
                v
            } else {
                AppConfig.MOBILE_POLL_INTERVAL_SECONDS
            }
        }

    val trafficInterval: Double?
        get() {
            val v = trafficPollInterval ?: return null
            return if (v in AppConfig.REMOTE_CONFIG_POLL_MIN_SECONDS..AppConfig.REMOTE_CONFIG_POLL_MAX_SECONDS) v else null
        }

    fun activeMessage(nowEpochSec: Double): Message? {
        val m = message ?: return null
        if (m.until != null && nowEpochSec > m.until) return null
        return m
    }

    fun requiresUpdate(currentVersion: String): Boolean {
        val min = minVersion ?: return false
        return compareVersions(currentVersion, min) < 0
    }

    companion object {
        val DEFAULT = RemoteConfig()

        fun compareVersions(lhs: String, rhs: String): Int {
            val l = lhs.split('.').map { it.toIntOrNull() ?: 0 }
            val r = rhs.split('.').map { it.toIntOrNull() ?: 0 }
            val n = maxOf(l.size, r.size)
            for (i in 0 until n) {
                val a = l.getOrElse(i) { 0 }
                val b = r.getOrElse(i) { 0 }
                if (a != b) return if (a < b) -1 else 1
            }
            return 0
        }
    }
}

// --- Camera DB Manifest (version.json) ---

@Serializable
data class DbRelease(
    val version: Int,
    val sha256: String,
    val count: Int,
)

@Serializable
data class DbVersionManifest(
    val version: Int,
    val count: Int,
    val updatedAt: String? = null,
    val sig: String? = null,
    val sha256: String? = null,
    val release: SignedEnvelope? = null,
)

sealed interface DbVersionDecision {
    data class Download(val version: Int, val sha256: String?) : DbVersionDecision
    data object UpToDate : DbVersionDecision
    data class Refuse(val reason: String) : DbVersionDecision

    companion object {
        fun decide(
            manifestVersion: Int,
            manifestSha: String?,
            releasePresent: Boolean,
            verifiedRelease: DbRelease?,
            signedSeen: Boolean,
            currentVersion: Int,
            acceptUnsigned: Boolean = AppConfig.DB_ACCEPT_UNSIGNED_VERSION,
        ): DbVersionDecision {
            if (releasePresent) {
                val rel = verifiedRelease ?: return Refuse("подписанная версия не прошла проверку")
                return if (rel.version > currentVersion) Download(rel.version, rel.sha256) else UpToDate
            }
            if (signedSeen || !acceptUnsigned) return Refuse("манифест без подписанной версии")
            if (manifestVersion <= currentVersion) return UpToDate
            if (manifestVersion > currentVersion + AppConfig.DB_VERSION_MAX_UNSIGNED_JUMP) {
                return Refuse("скачок версии без подписи: v$currentVersion -> v$manifestVersion")
            }
            return Download(manifestVersion, manifestSha)
        }
    }
}

// --- TileRelease (tiles_root.json) ---

@Serializable
data class TileRelease(
    val version: Long,
    val bucketZoom: Int,
    val sets: Map<String, TileSet>,
) {
    @Serializable
    data class TileSet(
        val path: String,
        val ext: String,
        val buckets: Map<String, String>,
    )

    data class TileRef(
        val version: Long,
        val set: String,
        val z: Int,
        val x: Int,
        val y: Int,
    ) {
        val key: String get() = "$z/$x/$y"
    }

    fun tileAtPath(path: String): TileRef? {
        val tile = parsePath(path) ?: return null
        val spec = sets[tile.set] ?: return null
        if (tile.version != version) return null
        val ext = path.substringAfterLast('.', "")
        if (ext != spec.ext) return null
        return tile
    }

    fun bucketDigest(tile: TileRef): Pair<String, String>? {
        val spec = sets[tile.set] ?: return null
        val name = bucketName(tile.z, tile.x, tile.y, bucketZoom)
        val digest = spec.buckets[name] ?: return null
        return name to digest
    }

    fun bucketUrl(baseUrl: String, set: String, bucketName: String): String =
        "${trimSlash(baseUrl)}/v/$version/idx/$set/$bucketName.bin"

    fun tilesTemplate(baseUrl: String, set: String): String? {
        val spec = sets[set] ?: return null
        return "${trimSlash(baseUrl)}/v/$version/${spec.path}/{z}/{x}/{y}.${spec.ext}"
    }

    companion object {
        const val LOW_BUCKET = "low"

        fun bucketName(z: Int, x: Int, y: Int, bucketZoom: Int): String {
            if (z < bucketZoom) return LOW_BUCKET
            val shift = z - bucketZoom
            return "${x shr shift}_${y shr shift}"
        }

        /** Разбирает `.../v/<N>/<set>/<z>/<x>/<y>.<ext>` из URL path. */
        fun parsePath(rawPath: String): TileRef? {
            val clean = rawPath.substringBefore('?')
            val parts = clean.split('/').filter { it.isNotEmpty() }
            val vIdx = parts.lastIndexOf("v")
            if (vIdx < 0 || parts.size - vIdx != 6) return null
            val ver = parts[vIdx + 1].toLongOrNull() ?: return null
            val set = parts[vIdx + 2]
            val z = parts[vIdx + 3].toIntOrNull() ?: return null
            val x = parts[vIdx + 4].toIntOrNull() ?: return null
            val last = parts[vIdx + 5]
            val dot = last.indexOf('.')
            if (dot <= 0) return null
            val y = last.substring(0, dot).toIntOrNull() ?: return null
            if (z !in 0..24) return null
            val maxCoord = 1 shl z
            if (x < 0 || y < 0 || x >= maxCoord || y >= maxCoord) return null
            return TileRef(ver, set, z, x, y)
        }

        fun trimSlash(baseUrl: String): String =
            if (baseUrl.endsWith("/")) baseUrl.dropLast(1) else baseUrl
    }
}

// --- LimitsManifest & LimitsTrust (speed_limits_index.json) ---

@Serializable
data class LimitsManifest(
    val format: Int,
    val version: Long,
    val files: List<FileEntry>,
) {
    @Serializable
    data class FileEntry(
        val format: Int,
        val name: String,
        val sha256: String,
        val bytes: Int,
    )

    fun preferredFile(knownFormats: Set<Int> = KNOWN_DATA_FORMATS): FileEntry? =
        files.filter { it.format in knownFormats }.maxByOrNull { it.format }

    fun schemaProblem(): String? {
        if (format != INDEX_FORMAT) return "формат индекса $format"
        if (version <= 0) return "версия $version"
        val file = preferredFile() ?: return "нет файла понятного формата"
        if (!isSafeRelativeName(file.name)) return "недопустимое имя «${file.name}»"
        if (!isLowerSha256Hex(file.sha256)) return "sha256 не 64 строчных hex"
        if (file.bytes !in 1..AppConfig.SPEED_LIMITS_MAX_BYTES) return "размер ${file.bytes}"
        return null
    }

    companion object {
        const val INDEX_FORMAT = 1
        val KNOWN_DATA_FORMATS = setOf(1, 2)

        fun isSafeRelativeName(name: String): Boolean {
            if (name.isEmpty() || name.length > 200) return false
            return name.split('/').all { part ->
                part.isNotEmpty() && part != "." && part != ".." &&
                    part.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '.' || it == '_' || it == '-' }
            }
        }

        fun isLowerSha256Hex(s: String): Boolean =
            s.length == 64 && s.all { it in '0'..'9' || it in 'a'..'f' }
    }
}

object LimitsTrust {
    sealed interface IndexState {
        data object Absent : IndexState
        data class Invalid(val reason: String) : IndexState
        data class Valid(val manifest: LimitsManifest) : IndexState
    }

    sealed interface Decision {
        data class UseSigned(val manifest: LimitsManifest) : Decision
        data object UseLegacy : Decision
        data object KeepVerified : Decision
    }

    fun decide(
        signedIndex: IndexState,
        ratchetSet: Boolean,
        lastSignedVersion: Long? = null,
        acceptUnsigned: Boolean = AppConfig.SPEED_LIMITS_ACCEPT_UNSIGNED,
    ): Decision {
        if (signedIndex is IndexState.Valid) {
            if (lastSignedVersion != null && signedIndex.manifest.version < lastSignedVersion) {
                return Decision.KeepVerified
            }
            return Decision.UseSigned(signedIndex.manifest)
        }
        return if (!ratchetSet && acceptUnsigned) Decision.UseLegacy else Decision.KeepVerified
    }
}

// --- LanesManifest (lanes/lanes_index.json) ---

@Serializable
data class LanesManifest(
    val format: Int,
    val version: Long,
    val files: List<FileEntry>,
) {
    @Serializable
    data class FileEntry(
        val format: Int,
        val name: String,
        val sha256: String,
        val bytes: Int,
    )

    val usableFile: FileEntry?
        get() {
            if (format != INDEX_FORMAT || version <= 0) return null
            val f = files.firstOrNull { it.format == DATA_FORMAT } ?: return null
            if (!f.name.startsWith(FILE_PREFIX) || f.name.contains('/')) return null
            if (!LimitsManifest.isSafeRelativeName(f.name)) return null
            if (!LimitsManifest.isLowerSha256Hex(f.sha256)) return null
            if (f.bytes !in 1..AppConfig.LANE_OVERLAY_MAX_BYTES) return null
            return f
        }

    companion object {
        const val INDEX_FORMAT = 1
        const val DATA_FORMAT = 1
        const val FILE_PREFIX = "lanes."
    }
}

// --- RouteGraphManifest (routes/route_graph_index.json) ---

@Serializable
data class RouteGraphManifest(
    val format: Int,
    val version: Long,
    val files: List<FileEntry>,
) {
    @Serializable
    data class FileEntry(
        val format: Int,
        val name: String,
        val sha256: String,
        val bytes: Int,
    )

    val graphFile: FileEntry?
        get() = validFile(FORMAT_GRAPH)

    val landmarksFile: FileEntry?
        get() = validFile(FORMAT_ALT)

    private fun validFile(fmt: Int): FileEntry? {
        if (format != 1 || version <= 0) return null
        val f = files.firstOrNull { it.format == fmt } ?: return null
        if (!LimitsManifest.isSafeRelativeName(f.name)) return null
        if (!LimitsManifest.isLowerSha256Hex(f.sha256)) return null
        if (f.bytes !in 1..AppConfig.ROUTE_GRAPH_MAX_BYTES) return null
        return f
    }

    companion object {
        const val FORMAT_GRAPH = 1
        const val FORMAT_ALT = 2
    }
}

// --- RoadTilesIndex (roads_index_v2.json) ---

@Serializable
data class RoadTilesIndex(
    val version: Int,
    val tileDegrees: Double,
    val tiles: Map<String, TileMeta>,
) {
    @Serializable
    data class TileMeta(
        val sha256: String,
        val bytes: Int,
    )
}

// --- RegionCatalog (regions.json) ---

@Serializable
data class RegionCatalog(
    val version: Long,
    val cellZoom: Int,
    val regions: List<Region>,
) {
    @Serializable
    data class FileEntry(
        val file: String,
        val bytes: Long,
        val sha256: String,
    )

    @Serializable
    data class Region(
        val id: String,
        val name: Map<String, String>,
        val bbox: List<Double>,
        val cells: Int,
        val rows: List<List<Int>>,
        val files: Map<String, FileEntry>,
    ) {
        fun title(language: String): String =
            name[language] ?: name["ru"] ?: name.values.firstOrNull() ?: id

        val totalBytes: Long get() = files.values.sumOf { it.bytes }

        fun contains(cellX: Int, cellY: Int): Boolean =
            rows.any { row -> row.size == 3 && row[0] == cellY && cellX in row[1]..row[2] }

        fun searchCellCenters(cellZoom: Int): List<GeoPoint> {
            val n = (1 shl cellZoom).toDouble()
            val step = 0.5
            fun latOf(y: Int): Double = atan(sinh(PI * (1.0 - 2.0 * y / n))) * 180.0 / PI
            fun lonOf(x: Int): Double = x / n * 360.0 - 180.0
            val seen = HashSet<Long>()
            val centers = ArrayList<GeoPoint>()
            for (row in rows) {
                if (row.size != 3) continue
                val rMin = floor((latOf(row[0] + 1) + 90.0) / step).toInt()
                val rMax = floor((latOf(row[0]) + 90.0) / step).toInt()
                val cMin = floor((lonOf(row[1]) + 180.0) / step).toInt()
                val cMax = floor((lonOf(row[2] + 1) + 180.0) / step).toInt()
                for (r in rMin..rMax) {
                    for (c in cMin..cMax) {
                        val key = (r.toLong() shl 32) or (c.toLong() and 0xFFFF_FFFFL)
                        if (seen.add(key)) {
                            centers.add(GeoPoint((r + 0.5) * step - 90.0, (c + 0.5) * step - 180.0))
                        }
                    }
                }
            }
            return centers
        }
    }

    fun regionContaining(point: GeoPoint): Region? {
        val (cx, cy) = cellOf(point, cellZoom)
        return regions.firstOrNull { it.contains(cx, cy) }
    }

    val totalBytes: Long get() = regions.sumOf { it.totalBytes }

    companion object {
        fun cellOf(point: GeoPoint, zoom: Int): Pair<Int, Int> {
            val n = (1 shl zoom).toDouble()
            val latRad = point.lat.coerceIn(-85.0511, 85.0511) * PI / 180.0
            val x = floor((point.lon + 180.0) / 360.0 * n).toInt()
            val y = floor((1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n).toInt()
            return x to y
        }
    }
}
