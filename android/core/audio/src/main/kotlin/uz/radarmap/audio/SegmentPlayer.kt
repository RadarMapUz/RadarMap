package uz.radarmap.audio

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import uz.radarmap.domain.SegmentId
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt

/** Декодированный 16-битный PCM-буфер одного сегмента или склеенной фразы. */
data class PcmBuffer(
    val samples: ShortArray,
    val sampleRate: Int,
    val channelCount: Int,
) {
    val byteSize: Int get() = samples.size * Short.SIZE_BYTES
    val frameCount: Int get() = if (channelCount > 0) samples.size / channelCount else 0
    val durationSec: Double
        get() = if (sampleRate > 0 && channelCount > 0) {
            frameCount.toDouble() / sampleRate.toDouble()
        } else {
            0.0
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PcmBuffer) return false
        return sampleRate == other.sampleRate &&
            channelCount == other.channelCount &&
            samples.contentEquals(other.samples)
    }

    override fun hashCode(): Int {
        var result = samples.contentHashCode()
        result = 31 * result + sampleRate
        result = 31 * result + channelCount
        return result
    }
}

/**
 * Бесшовный плеер склейки записанных узбекских `.m4a` (AAC) сегментов
 * (зеркало `SegmentPlayer.swift`):
 * - параллельно декодирует недостающие сегменты через `MediaExtractor` + `MediaCodec` на `Dispatchers.IO`,
 * - проверяет SHA-256 каждого клипа до декодирования (fail-closed),
 * - кэширует декодированный PCM в 8 МБ `LruCache` с ключом `packId/segmentId`,
 * - применяет 4 мс косинусный fade-in/fade-out по краям сегментов,
 * - вставляет тишину 160 мс (`SegmentId.COMMA`) и 320 мс (`SegmentId.STOP`),
 * - выводит склеенную фразу через один `AudioTrack` (`USAGE_ASSISTANCE_NAVIGATION_GUIDANCE`).
 */
class SegmentPlayer(
    private val packManager: VoicePackManager,
) {
    private val cache = object : LruCache<String, PcmBuffer>(CACHE_BUDGET_BYTES) {
        override fun sizeOf(key: String, value: PcmBuffer): Int = value.byteSize.coerceAtLeast(1)
    }

    private val trackLock = Any()
    private var activeTrack: AudioTrack? = null
    private var activeTrackReleased: Boolean = false
    private val playGeneration = AtomicLong(0L)
    private val cancelledThroughGen = AtomicLong(0L)

    private fun isCancelled(gen: Long): Boolean =
        cancelledThroughGen.get() >= gen || playGeneration.get() != gen

    /** Прогревает аппаратный AAC-декодер на одном коротком сегменте, чтобы первый алерт стартовал без задержки. */
    suspend fun warmUp(pack: VoicePack) = withContext(Dispatchers.IO) {
        val seed = pack.availableSegments.firstOrNull { it.raw == "kind.camera" }
            ?: pack.availableSegments.minOrNull()
            ?: return@withContext
        val key = cacheKey(pack.id, seed)
        if (cache.get(key) != null) return@withContext
        decodeSegment(pack, seed)?.let { cache.put(key, it) }
    }

    /**
     * Подготавливает бесшовный PCM-буфер для [ids].
     * Возвращает `null`, если хотя бы один сегмент отсутствует, битый по SHA-256 или не декодировался:
     * полфразы никогда не звучит — `AlertPlayer` переключит фразу целиком на TTS.
     */
    suspend fun prepare(ids: List<SegmentId>, pack: VoicePack): PcmBuffer? = withContext(Dispatchers.IO) {
        if (ids.none { !it.isPause }) return@withContext null

        val missing = ids.asSequence()
            .filter { !it.isPause }
            .distinct()
            .filter { cache.get(cacheKey(pack.id, it)) == null }
            .toList()

        val decodedNow = HashMap<SegmentId, PcmBuffer>(missing.size)
        if (missing.isNotEmpty()) {
            val results = coroutineScope {
                missing.map { segId ->
                    async(Dispatchers.IO) { segId to decodeSegment(pack, segId) }
                }.awaitAll()
            }
            for ((segId, pcm) in results) {
                if (pcm == null) return@withContext null
                decodedNow[segId] = pcm
                cache.put(cacheKey(pack.id, segId), pcm)
            }
        }

        // Собираем локальный список ссылок (защита от вытеснения из LruCache во время склейки).
        val resolved = ArrayList<PcmBuffer?>(ids.size)
        var targetSampleRate = 0
        var targetChannels = 0

        for (id in ids) {
            if (id.isPause) {
                resolved.add(null)
            } else {
                val buf = decodedNow[id] ?: cache.get(cacheKey(pack.id, id)) ?: return@withContext null
                if (targetSampleRate == 0) {
                    targetSampleRate = buf.sampleRate
                    targetChannels = buf.channelCount
                } else if (buf.sampleRate != targetSampleRate || buf.channelCount != targetChannels) {
                    return@withContext null
                }
                resolved.add(buf)
            }
        }

        if (targetSampleRate <= 0 || targetChannels !in 1..2) return@withContext null

        val commaSamples = (PAUSE_COMMA_SECONDS * targetSampleRate).roundToInt().coerceAtLeast(1) * targetChannels
        val stopSamples = (PAUSE_STOP_SECONDS * targetSampleRate).roundToInt().coerceAtLeast(1) * targetChannels

        var totalSamples = 0
        for (i in ids.indices) {
            totalSamples += when (val id = ids[i]) {
                SegmentId.STOP -> stopSamples
                SegmentId.COMMA -> commaSamples
                else -> if (id.isPause) commaSamples else resolved[i]!!.samples.size
            }
        }
        if (totalSamples <= 0) return@withContext null

        // Массив ShortArray инициализирован нулями — паузы автоматически становятся чистой цифровой тишиной.
        val joined = ShortArray(totalSamples)
        var offset = 0
        for (i in ids.indices) {
            val id = ids[i]
            if (id.isPause) {
                offset += if (id == SegmentId.STOP) stopSamples else commaSamples
            } else {
                val src = resolved[i]!!.samples
                System.arraycopy(src, 0, joined, offset, src.size)
                offset += src.size
            }
        }
        PcmBuffer(joined, targetSampleRate, targetChannels)
    }

    /**
     * Воспроизводит склеенную фразу. Возвращает `true`, если фраза успешно прозвучала
     * (или была прервана по `stop()`), и `false`, если подготовка/воспроизведение не удались
     * (сигнал для `AlertPlayer` проговорить фразу целиком через TTS).
     */
    suspend fun play(
        ids: List<SegmentId>,
        pack: VoicePack,
        volume: Float = 1.0f,
        audioAttributes: AudioAttributes? = null,
        preferredDevice: AudioDeviceInfo? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        val myGen = playGeneration.incrementAndGet()
        val pcm = prepare(ids, pack) ?: return@withContext false
        if (isCancelled(myGen) || !isActive) return@withContext true

        val channelMask = if (pcm.channelCount == 1) {
            AudioFormat.CHANNEL_OUT_MONO
        } else {
            AudioFormat.CHANNEL_OUT_STEREO
        }

        val minBufBytes = AudioTrack.getMinBufferSize(
            pcm.sampleRate,
            channelMask,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufBytes <= 0) return@withContext false

        val bufferBytes = maxOf(minBufBytes * 2, STREAM_BUFFER_MIN_BYTES)
        val attributes = audioAttributes ?: AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val format = AudioFormat.Builder()
            .setSampleRate(pcm.sampleRate)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(channelMask)
            .build()

        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull() ?: return@withContext false

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            return@withContext false
        }

        val installState = synchronized(trackLock) {
            if (isCancelled(myGen) || !isActive) {
                runCatching { track.release() }
                INSTALL_CANCELLED
            } else {
                activeTrack?.let { old ->
                    if (!activeTrackReleased) abortTrackLocked(old)
                }
                activeTrack = track
                activeTrackReleased = false
                if (preferredDevice != null) {
                    runCatching { track.preferredDevice = preferredDevice }
                }
                val started = runCatching {
                    track.setVolume(volume.coerceIn(0f, 1f))
                    track.play()
                }.isSuccess
                if (!started) {
                    activeTrack = null
                    activeTrackReleased = true
                    runCatching { track.release() }
                    INSTALL_FAILED
                } else {
                    INSTALL_OK
                }
            }
        }
        when (installState) {
            INSTALL_CANCELLED -> return@withContext true
            INSTALL_FAILED -> return@withContext false
        }

        // Считаем дедлайн до блокирующего track.write(...), т.к. воспроизведение уже идёт во время write.
        val (expectedEndMs, deadlineMs) = computeDrainDeadlines(
            playbackStartMs = SystemClock.elapsedRealtime(),
            durationSec = pcm.durationSec,
        )

        try {
            val samples = pcm.samples
            var offset = 0
            while (offset < samples.size && !isCancelled(myGen) && isActive) {
                val count = min(WRITE_CHUNK_SHORTS, samples.size - offset)
                val written = track.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
                if (written < 0) return@withContext isCancelled(myGen)
                if (written == 0) {
                    if (isCancelled(myGen) || !isActive) break
                    delay(DRAIN_POLL_MS)
                    continue
                }
                offset += written
            }

            if (!isCancelled(myGen) && isActive) {
                // В MODE_STREAM stop() позволяет доиграть оставшийся в буфере хвост.
                synchronized(trackLock) {
                    if (activeTrack === track && !activeTrackReleased && !isCancelled(myGen)) {
                        runCatching { track.stop() }
                    }
                }
                val totalFrames = pcm.frameCount
                var lastHead = Int.MIN_VALUE
                var lastAdvanceMs = SystemClock.elapsedRealtime()
                var stagnantPolls = 0

                while (!isCancelled(myGen) && isActive) {
                    val now = SystemClock.elapsedRealtime()
                    if (now >= deadlineMs) break

                    val head = synchronized(trackLock) {
                        if (activeTrack === track && !activeTrackReleased) {
                            runCatching { track.playbackHeadPosition }.getOrDefault(totalFrames)
                        } else {
                            totalFrames
                        }
                    }
                    if (head < 0 || head >= totalFrames) break

                    if (head != lastHead) {
                        lastHead = head
                        lastAdvanceMs = now
                        stagnantPolls = 0
                    } else {
                        stagnantPolls++
                        if (shouldBreakDrainOnStall(
                                headPosition = head,
                                stagnantPolls = stagnantPolls,
                                stalledDurationMs = now - lastAdvanceMs,
                                nowMs = now,
                                expectedEndMs = expectedEndMs,
                            )
                        ) {
                            break
                        }
                    }
                    delay(DRAIN_POLL_MS)
                }
            } else {
                synchronized(trackLock) {
                    if (activeTrack === track && !activeTrackReleased) {
                        abortTrackLocked(track)
                    }
                }
            }
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            isCancelled(myGen)
        } finally {
            releaseTrackLocked(track)
        }
    }

    /** Немедленно обрывает воспроизведение текущей записанной фразы. */
    fun stop() {
        val currentGen = playGeneration.get()
        cancelledThroughGen.accumulateAndGet(currentGen, ::maxOf)
        synchronized(trackLock) {
            val track = activeTrack ?: return
            if (!activeTrackReleased) {
                abortTrackLocked(track)
            }
        }
    }

    fun clearCache() {
        cache.evictAll()
    }

    private fun abortTrackLocked(track: AudioTrack) {
        runCatching {
            track.pause()
            track.flush()
            track.stop()
        }
    }

    private fun releaseTrackLocked(track: AudioTrack) {
        synchronized(trackLock) {
            if (activeTrack === track) {
                activeTrack = null
                activeTrackReleased = true
            }
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                    track.stop()
                }
            }
            runCatching { track.release() }
        }
    }

    private suspend fun decodeSegment(pack: VoicePack, id: SegmentId): PcmBuffer? {
        val meta = pack.meta(id) ?: return null
        val bytes = packManager.readSegmentBytes(pack, id) ?: return null
        if (!packManager.verifySegmentSha256(bytes, meta.sha256Hex)) return null

        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(ByteArrayMediaDataSource(bytes))
            var audioTrackIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    trackFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || trackFormat == null) return null

            val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: return null
            var sampleRate = if (trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                pack.manifest.sampleRate
            }
            var channelCount = if (trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                pack.manifest.channels
            }

            extractor.selectTrack(audioTrackIndex)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(trackFormat, null, null, 0)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            val expectedSamples = ((meta.durationSec + 0.25) * sampleRate * channelCount)
                .roundToInt()
                .coerceAtLeast(4096)
            val pcmOut = ShortAccumulator(expectedSamples)

            var inputEos = false
            var outputEos = false
            var stalledLoops = 0

            while (!outputEos) {
                coroutineContext.ensureActive()

                if (!inputEos) {
                    val inIndex = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (inIndex >= 0) {
                        val inBuf = codec.getInputBuffer(inIndex)
                        if (inBuf != null) {
                            val read = extractor.readSampleData(inBuf, 0)
                            if (read < 0) {
                                codec.queueInputBuffer(
                                    inIndex,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputEos = true
                            } else {
                                codec.queueInputBuffer(
                                    inIndex,
                                    0,
                                    read,
                                    extractor.sampleTime.coerceAtLeast(0L),
                                    0,
                                )
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIndex = codec.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
                when {
                    outIndex >= 0 -> {
                        stalledLoops = 0
                        if (bufferInfo.size > 0) {
                            val outBuf = codec.getOutputBuffer(outIndex)
                            if (outBuf != null) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                val shortBuf = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                                pcmOut.append(shortBuf)
                            }
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputEos = true
                        }
                    }
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFmt = codec.outputFormat
                        if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channelCount = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                    outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (inputEos && ++stalledLoops > MAX_EOS_TRY_AGAIN_LOOPS) {
                            break
                        }
                    }
                }
            }

            val samples = pcmOut.toShortArray()
            if (samples.isEmpty() || sampleRate <= 0 || channelCount !in 1..2) return null
            applyEdgeFade(samples, sampleRate, channelCount, EDGE_FADE_SECONDS)
            return PcmBuffer(samples, sampleRate, channelCount)
        } catch (_: Exception) {
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun cacheKey(packId: String, id: SegmentId): String = "$packId/${id.raw}"

    private class ShortAccumulator(initialCapacity: Int) {
        private var data = ShortArray(initialCapacity.coerceAtLeast(1024))
        private var size = 0

        fun append(src: java.nio.ShortBuffer) {
            val count = src.remaining()
            if (count <= 0) return
            val needed = size + count
            if (needed > data.size) {
                var nextCap = data.size * 2
                while (nextCap < needed) nextCap *= 2
                data = data.copyOf(nextCap)
            }
            src.get(data, size, count)
            size += count
        }

        fun toShortArray(): ShortArray = data.copyOf(size)
    }

    private class ByteArrayMediaDataSource(private val bytes: ByteArray) : MediaDataSource() {
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= bytes.size) return -1
            val start = position.toInt()
            val toCopy = min(size, bytes.size - start)
            System.arraycopy(bytes, start, buffer, offset, toCopy)
            return toCopy
        }

        override fun getSize(): Long = bytes.size.toLong()
        override fun close() = Unit
    }

    companion object {
        const val CACHE_BUDGET_BYTES: Int = 8 * 1024 * 1024 // 8 МБ
        const val EDGE_FADE_SECONDS: Double = 0.004          // 4 мс fade-in / fade-out
        const val PAUSE_COMMA_SECONDS: Double = 0.160        // 160 мс пауза на запятой
        const val PAUSE_STOP_SECONDS: Double = 0.320         // 320 мс пауза на точке
        private const val CODEC_TIMEOUT_US: Long = 10_000L
        private const val MAX_EOS_TRY_AGAIN_LOOPS: Int = 150
        private const val STREAM_BUFFER_MIN_BYTES: Int = 8192
        private const val WRITE_CHUNK_SHORTS: Int = 2048
        private const val INSTALL_OK: Int = 0
        private const val INSTALL_CANCELLED: Int = 1
        private const val INSTALL_FAILED: Int = 2
        private const val DRAIN_POLL_MS: Long = 15L
        internal const val DRAIN_GRACE_MS: Long = 500L
        internal const val DRAIN_STALL_TIMEOUT_MS: Long = 250L
        internal const val MAX_STAGNANT_DRAIN_POLLS: Int = 12

        /**
         * Вычисляет ожидаемое время окончания воспроизведения и предельный дедлайн дренажа
         * относительно момента старта [playbackStartMs] (до блокирующего `AudioTrack.write`).
         */
        internal fun computeDrainDeadlines(
            playbackStartMs: Long,
            durationSec: Double,
            graceMs: Long = DRAIN_GRACE_MS,
        ): Pair<Long, Long> {
            val durationMs = (durationSec * 1000.0).toLong().coerceAtLeast(0L)
            val expectedEndMs = playbackStartMs + durationMs
            val deadlineMs = expectedEndMs + graceMs
            return expectedEndMs to deadlineMs
        }

        /**
         * Определяет, зависла ли позиция воспроизведения (`playbackHeadPosition`) на проблемных
         * аудио-HAL (Samsung/MediaTek/Xiaomi), чтобы цикл дренажа не блокировал очередь алертов.
         */
        internal fun shouldBreakDrainOnStall(
            headPosition: Int,
            stagnantPolls: Int,
            stalledDurationMs: Long,
            nowMs: Long,
            expectedEndMs: Long,
        ): Boolean {
            if (headPosition > 0) {
                return stagnantPolls >= MAX_STAGNANT_DRAIN_POLLS ||
                    stalledDurationMs >= DRAIN_STALL_TIMEOUT_MS
            }
            return nowMs >= expectedEndMs &&
                (stagnantPolls >= MAX_STAGNANT_DRAIN_POLLS || stalledDurationMs >= DRAIN_STALL_TIMEOUT_MS)
        }

        /**
         * Косинусное сглаживание краёв (4 мс fade-in / fade-out) для бесшовной стыковки клипов без щелчков.
         */
        internal fun applyEdgeFade(
            samples: ShortArray,
            sampleRate: Int,
            channelCount: Int,
            fadeSeconds: Double = EDGE_FADE_SECONDS,
        ) {
            if (channelCount <= 0 || sampleRate <= 0) return
            val totalFrames = samples.size / channelCount
            val fadeFrames = min(totalFrames / 2, (fadeSeconds * sampleRate).roundToInt())
            if (fadeFrames <= 1) return

            for (frame in 0 until fadeFrames) {
                val gain = 0.5 * (1.0 - cos(PI * frame.toDouble() / fadeFrames.toDouble()))
                val startBase = frame * channelCount
                val endBase = (totalFrames - 1 - frame) * channelCount
                for (ch in 0 until channelCount) {
                    samples[startBase + ch] = (samples[startBase + ch] * gain).roundToInt().toShort()
                    samples[endBase + ch] = (samples[endBase + ch] * gain).roundToInt().toShort()
                }
            }
        }
    }
}
