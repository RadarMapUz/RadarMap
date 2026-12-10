package uz.radarmap.audio

import android.content.Context
import android.content.res.AssetFileDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import uz.radarmap.crypto.OtaSignature
import uz.radarmap.data.VoiceGender
import uz.radarmap.domain.SegmentId
import uz.radarmap.domain.VoiceLanguage
import java.io.File
import java.util.Collections

/** Метаданные одного аудиосегмента в `manifest.json` голосового пакета. */
data class VoiceSegmentMeta(
    val id: SegmentId,
    val fileName: String,
    val durationSec: Double,
    val sha256Hex: String,
)

/** Разобранный `manifest.json` пакета записанного голоса (зеркало `VoicePackManifest` из iOS). */
data class VoicePackManifest(
    val format: Int,
    val language: VoiceLanguage,
    val placeholder: Boolean,
    val sampleRate: Int,
    val channels: Int,
    val bitrate: Int,
    val voiceDescription: String,
    val segments: Map<SegmentId, VoiceSegmentMeta>,
)

/** Источник хранения голосового пакета: встроенные `assets/Voice/...` или скачанная папка в `filesDir/voice_packs/`. */
sealed interface VoicePackSource {
    data class Asset(val assetFolder: String) : VoicePackSource
    data class Disk(val directory: File) : VoicePackSource
}

/** Загруженный голосовой пакет с проверенным наличием файлов сегментов. */
data class VoicePack(
    val id: String,
    val source: VoicePackSource,
    val manifest: VoicePackManifest,
    val availableSegments: Set<SegmentId>,
) {
    val language: VoiceLanguage get() = manifest.language

    fun meta(id: SegmentId): VoiceSegmentMeta? = manifest.segments[id]

    fun hasAll(ids: List<SegmentId>): Boolean =
        ids.any { !it.isPause } && ids.all { it.isPause || it in availableSegments }

    fun totalDurationSec(
        ids: List<SegmentId>,
        commaPauseSec: Double = SegmentPlayer.PAUSE_COMMA_SECONDS,
        stopPauseSec: Double = SegmentPlayer.PAUSE_STOP_SECONDS,
    ): Double = ids.sumOf { id ->
        when (id) {
            SegmentId.COMMA -> commaPauseSec
            SegmentId.STOP -> stopPauseSec
            else -> manifest.segments[id]?.durationSec ?: 0.0
        }
    }
}

/** Открытый дескриптор аудиосегмента (asset FD или файл на диске). */
sealed interface SegmentSource {
    val expectedSha256: String

    data class AssetFd(
        val afd: AssetFileDescriptor,
        override val expectedSha256: String,
        val assetPath: String,
    ) : SegmentSource

    data class DiskFile(
        val file: File,
        override val expectedSha256: String,
    ) : SegmentSource
}

/**
 * Менеджер пакетов записанного голоса (зеркало `VoicePack.swift`):
 * - читает встроенные `assets/Voice/voice-uz-female/manifest.json` и `voice-uz-male/manifest.json`,
 * - подхватывает любые догруженные пакеты из `filesDir/voice_packs/`,
 * - проверяет целостность SHA-256 и открывает `AssetFileDescriptor` / `File` для любого `SegmentId`.
 */
class VoicePackManager private constructor(
    private val appContext: Context?,
    private val downloadedRoot: File,
    private val assetLister: (String) -> List<String>?,
    private val assetOpener: (String) -> ByteArray?,
) {
    constructor(context: Context) : this(
        appContext = context.applicationContext,
        downloadedRoot = File(context.applicationContext.filesDir, DOWNLOADED_VOICE_DIR),
        assetLister = { path ->
            try {
                context.applicationContext.assets.list(path)?.toList()
            } catch (_: Exception) {
                null
            }
        },
        assetOpener = { path ->
            try {
                context.applicationContext.assets.open(path).use { it.readBytes() }
            } catch (_: Exception) {
                null
            }
        },
    )

    internal constructor(
        downloadedRoot: File,
        assetLister: (String) -> List<String>? = { null },
        assetOpener: (String) -> ByteArray? = { null },
    ) : this(
        appContext = null,
        downloadedRoot = downloadedRoot,
        assetLister = assetLister,
        assetOpener = assetOpener,
    )

    @Volatile
    private var packCache: Map<String, VoicePack> = emptyMap()
    private val cacheWriteLock = Any()

    private val _packs = MutableStateFlow<Map<String, VoicePack>>(emptyMap())
    val packs: StateFlow<Map<String, VoicePack>> = _packs.asStateFlow()

    private val _isReady = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    /** Загружает манифесты всех встроенных и скачанных голосовых пакетов на `Dispatchers.IO`. */
    suspend fun loadPacks(): Map<String, VoicePack> = withContext(Dispatchers.IO) {
        val loaded = LinkedHashMap<String, VoicePack>()

        // 1. Встроенные пакеты в assets/Voice/
        val bundledDirs = assetLister(ASSETS_VOICE_ROOT)
            .orEmpty()
            .ifEmpty { BUNDLED_PACK_IDS }

        for (packId in bundledDirs) {
            loadAssetPack(packId)?.let { loaded[packId] = it }
        }

        // 2. Скачанные пакеты в filesDir/voice_packs/ (переопределяют/дополняют встроенные)
        if (downloadedRoot.isDirectory) {
            downloadedRoot.listFiles { f -> f.isDirectory }?.forEach { dir ->
                loadDiskPack(dir.name, dir)?.let { loaded[it.id] = it }
            }
        }

        val snapshot = Collections.unmodifiableMap(LinkedHashMap(loaded))
        synchronized(cacheWriteLock) {
            packCache = snapshot
            _packs.value = snapshot
            _isReady.value = true
        }
        snapshot
    }

    fun isPackReady(packId: String): Boolean = pack(packId)?.availableSegments?.isNotEmpty() == true

    fun availablePackIds(language: VoiceLanguage): List<String> =
        packCache.values.filter { it.language == language }.map { it.id }.sorted()

    /**
     * Возвращает `true`, если для [language] доступен хотя бы один записанный голосовой пакет
     * (загруженный в кэш либо присутствующий среди встроенных/скачанных до завершения `loadPacks()`).
     */
    fun hasPackForLanguage(language: VoiceLanguage): Boolean {
        val snapshot = packCache
        val ready = _isReady.value
        val bundled = if (ready) {
            emptyList()
        } else {
            assetLister(ASSETS_VOICE_ROOT).orEmpty().ifEmpty { BUNDLED_PACK_IDS }
        }
        val downloaded = if (ready || !downloadedRoot.isDirectory) {
            emptyList()
        } else {
            runCatching {
                downloadedRoot.listFiles { f -> f.isDirectory }?.map { it.name }.orEmpty()
            }.getOrDefault(emptyList())
        }
        return hasPackForLanguage(
            language = language,
            loadedPacks = snapshot,
            bundledPackIds = bundled,
            downloadedPackIds = downloaded,
        )
    }

    fun pack(packId: String): VoicePack? {
        if (packId.isBlank()) return null
        packCache[packId]?.let { return it }
        val loaded = loadDiskPack(packId, File(downloadedRoot, packId)) ?: loadAssetPack(packId)
        if (loaded != null) {
            synchronized(cacheWriteLock) {
                val updated = LinkedHashMap(packCache)
                updated[packId] = loaded
                val snapshot = Collections.unmodifiableMap(updated)
                packCache = snapshot
                _packs.value = snapshot
            }
        }
        return loaded
    }

    fun resolvePack(
        language: VoiceLanguage,
        preferredPackId: String? = null,
        gender: VoiceGender = VoiceGender.FEMALE,
    ): VoicePack? {
        if (!preferredPackId.isNullOrBlank()) {
            val direct = pack(preferredPackId)
            if (direct != null && direct.language == language) return direct
        }
        val primaryId = defaultPackId(language, gender)
        pack(primaryId)?.takeIf { it.language == language }?.let { return it }

        val otherGender = if (gender == VoiceGender.FEMALE) VoiceGender.MALE else VoiceGender.FEMALE
        val fallbackId = defaultPackId(language, otherGender)
        pack(fallbackId)?.takeIf { it.language == language }?.let { return it }

        return packCache.values.firstOrNull { it.language == language }
    }

    /** Открывает `AssetFileDescriptor` или `File` для сегмента (для прямой передачи в `MediaExtractor`). */
    fun openSegment(pack: VoicePack, segmentId: SegmentId): SegmentSource? {
        if (segmentId.isPause || segmentId !in pack.availableSegments) return null
        val meta = pack.meta(segmentId) ?: return null
        return when (val src = pack.source) {
            is VoicePackSource.Asset -> {
                val assetPath = "${src.assetFolder}/${meta.fileName}"
                val afd = runCatching { appContext?.assets?.openFd(assetPath) }.getOrNull() ?: return null
                SegmentSource.AssetFd(afd, meta.sha256Hex, assetPath)
            }
            is VoicePackSource.Disk -> {
                val file = File(src.directory, meta.fileName)
                if (!file.isFile) return null
                SegmentSource.DiskFile(file, meta.sha256Hex)
            }
        }
    }

    /** Читает сырые байты сегмента (работает для сжатых/несжатых assets и файлов на диске). */
    fun readSegmentBytes(pack: VoicePack, segmentId: SegmentId): ByteArray? {
        if (segmentId.isPause || segmentId !in pack.availableSegments) return null
        val meta = pack.meta(segmentId) ?: return null
        return when (val src = pack.source) {
            is VoicePackSource.Asset -> assetOpener("${src.assetFolder}/${meta.fileName}")
            is VoicePackSource.Disk -> runCatching {
                val file = File(src.directory, meta.fileName)
                if (file.isFile) file.readBytes() else null
            }.getOrNull()
        }
    }

    /** Проверяет SHA-256 сегмента (fail-closed: несовпадение → false). */
    fun verifySegmentSha256(bytes: ByteArray, expectedHex: String): Boolean {
        if (expectedHex.length != SHA256_HEX_LENGTH) return false
        return OtaSignature.sha256Hex(bytes).equals(expectedHex, ignoreCase = true)
    }

    /** Полная проверка SHA-256 всех сегментов пакета; возвращает множество битых ID. */
    suspend fun verifyPackIntegrity(packId: String): Set<SegmentId> = withContext(Dispatchers.IO) {
        val p = pack(packId) ?: return@withContext emptySet()
        val corrupt = HashSet<SegmentId>()
        for (id in p.availableSegments) {
            val meta = p.meta(id)
            val bytes = readSegmentBytes(p, id)
            if (meta == null || bytes == null || !verifySegmentSha256(bytes, meta.sha256Hex)) {
                corrupt.add(id)
            }
        }
        if (corrupt.isNotEmpty()) {
            val cleaned = p.copy(availableSegments = p.availableSegments - corrupt)
            synchronized(cacheWriteLock) {
                val updated = LinkedHashMap(packCache)
                updated[packId] = cleaned
                val snapshot = Collections.unmodifiableMap(updated)
                packCache = snapshot
                _packs.value = snapshot
            }
        }
        corrupt
    }

    private fun loadAssetPack(packId: String): VoicePack? {
        if (!isSafePackId(packId)) return null
        val folder = "$ASSETS_VOICE_ROOT/$packId"
        val manifestBytes = assetOpener("$folder/$MANIFEST_FILE") ?: return null

        val manifest = parseManifest(manifestBytes) ?: return null
        val presentFiles = assetLister(folder)?.toSet().orEmpty()
        val available = manifest.segments.values
            .filter { it.fileName in presentFiles }
            .map { it.id }
            .toSet()
        if (available.isEmpty()) return null
        return VoicePack(
            id = packId,
            source = VoicePackSource.Asset(folder),
            manifest = manifest,
            availableSegments = available,
        )
    }

    private fun loadDiskPack(packId: String, directory: File): VoicePack? {
        if (!isSafePackId(packId) || !directory.isDirectory) return null
        val manifestFile = File(directory, MANIFEST_FILE)
        if (!manifestFile.isFile) return null
        val manifestBytes = runCatching { manifestFile.readBytes() }.getOrNull() ?: return null
        val manifest = parseManifest(manifestBytes) ?: return null

        val available = manifest.segments.values
            .filter { File(directory, it.fileName).isFile }
            .map { it.id }
            .toSet()
        if (available.isEmpty()) return null
        return VoicePack(
            id = packId,
            source = VoicePackSource.Disk(directory),
            manifest = manifest,
            availableSegments = available,
        )
    }

    companion object {
        const val PACK_UZ_FEMALE = "voice-uz-female"
        const val PACK_UZ_MALE = "voice-uz-male"
        const val ASSETS_VOICE_ROOT = "Voice"
        const val DOWNLOADED_VOICE_DIR = "voice_packs"
        private const val MANIFEST_FILE = "manifest.json"
        private const val SUPPORTED_FORMAT = 1
        private const val MIN_SAMPLE_RATE = 8_000
        private const val SHA256_HEX_LENGTH = 64

        val BUNDLED_PACK_IDS: List<String> = listOf(PACK_UZ_FEMALE, PACK_UZ_MALE)

        fun packPrefix(language: VoiceLanguage): String = "voice-${language.code}-"

        fun defaultPackId(language: VoiceLanguage, gender: VoiceGender): String =
            "${packPrefix(language)}${gender.name.lowercase()}"

        fun hasPackForLanguage(
            language: VoiceLanguage,
            loadedPacks: Map<String, VoicePack>,
            bundledPackIds: Collection<String> = BUNDLED_PACK_IDS,
            downloadedPackIds: Collection<String> = emptyList(),
        ): Boolean {
            val prefix = packPrefix(language)
            if (loadedPacks.values.any { pack ->
                    pack.availableSegments.isNotEmpty() &&
                        (pack.language == language || pack.id.startsWith(prefix))
                }
            ) {
                return true
            }
            return bundledPackIds.any { it.startsWith(prefix) } ||
                downloadedPackIds.any { it.startsWith(prefix) }
        }

        private fun isSafePackId(id: String): Boolean =
            id.isNotEmpty() && !id.contains('/') && !id.contains('\\') && !id.contains("..")

        private fun isSafeFileName(file: String): Boolean =
            file.isNotEmpty() && !file.contains('/') && !file.contains('\\') && !file.contains("..")

        internal fun parseManifest(bytes: ByteArray): VoicePackManifest? {
            val root = runCatching {
                Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject
            }.getOrNull() ?: return null

            val format = (root["format"] as? JsonPrimitive)?.intOrNull ?: return null
            if (format != SUPPORTED_FORMAT) return null

            val langRaw = (root["language"] as? JsonPrimitive)?.contentOrNull ?: return null
            val language = VoiceLanguage.entries.firstOrNull { it.code == langRaw } ?: return null

            val placeholder = (root["placeholder"] as? JsonPrimitive)?.booleanOrNull ?: false
            if (placeholder) return null

            val sampleRate = (root["sampleRate"] as? JsonPrimitive)?.intOrNull ?: return null
            val channels = (root["channels"] as? JsonPrimitive)?.intOrNull ?: return null
            if (channels !in 1..2 || sampleRate < MIN_SAMPLE_RATE) return null

            val bitrate = (root["bitrate"] as? JsonPrimitive)?.intOrNull ?: 0
            val voice = (root["voice"] as? JsonPrimitive)?.contentOrNull.orEmpty()

            val rawSegs = root["segments"] as? JsonObject ?: return null
            val segments = LinkedHashMap<SegmentId, VoiceSegmentMeta>(rawSegs.size)
            for ((key, element) in rawSegs) {
                val segId = SegmentId(key)
                if (!segId.isValidFileName) continue
                val obj = element as? JsonObject ?: continue
                val file = (obj["file"] as? JsonPrimitive)?.contentOrNull ?: continue
                if (!isSafeFileName(file)) continue
                val duration = (obj["duration"] as? JsonPrimitive)?.doubleOrNull ?: continue
                val sha = (obj["sha256"] as? JsonPrimitive)?.contentOrNull?.lowercase() ?: continue
                if (sha.length != SHA256_HEX_LENGTH) continue
                segments[segId] = VoiceSegmentMeta(
                    id = segId,
                    fileName = file,
                    durationSec = duration.coerceAtLeast(0.0),
                    sha256Hex = sha,
                )
            }
            if (segments.isEmpty()) return null
            return VoicePackManifest(
                format = format,
                language = language,
                placeholder = placeholder,
                sampleRate = sampleRate,
                channels = channels,
                bitrate = bitrate,
                voiceDescription = voice,
                segments = segments,
            )
        }
    }
}
