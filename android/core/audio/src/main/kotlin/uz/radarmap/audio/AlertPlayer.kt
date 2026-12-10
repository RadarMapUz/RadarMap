package uz.radarmap.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.SoundPool
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.AppSettingsState
import uz.radarmap.data.AudioOutputRoute
import uz.radarmap.data.VoiceGender
import uz.radarmap.data.VoiceMode
import uz.radarmap.domain.UzbekSpeech
import uz.radarmap.domain.VoiceComposer
import uz.radarmap.domain.VoiceEvent
import uz.radarmap.domain.VoiceLanguage
import uz.radarmap.domain.VoiceText
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Режим звуковых оповещений (звук + голос / только тон / только голос / без звука). */
enum class SoundMode {
    ALL,
    BEEP_ONLY,
    VOICE_ONLY,
    SILENT;

    val allowsBeep: Boolean get() = this == ALL || this == BEEP_ONLY
    val allowsVoice: Boolean get() = this == ALL || this == VOICE_ONLY

    companion object {
        fun fromSettings(s: AppSettingsState): SoundMode {
            if (!s.soundEnabled || s.muteUntilTripEnd) return SILENT
            val beep = s.beepEnabled
            val voice = s.voiceMode != VoiceMode.OFF
            return when {
                beep && voice -> ALL
                beep -> BEEP_ONLY
                voice -> VOICE_ONLY
                else -> SILENT
            }
        }
    }
}

/** Результат подбора локали системного TTS с учётом реально доступных языковых пакетов. */
data class TtsLocaleChoice(
    val locale: Locale?,
    val useTurkishTranslit: Boolean = false,
)

/**
 * Единый координатор звука, записанной узбекской речи (`SegmentPlayer`), системного TTS
 * (`ru-RU` / `uz` / `tr-TR` + `UzbekSpeech`) и тактильной отдачи (зеркало `AlertPlayer.swift`).
 *
 * Гарантии:
 * - взаимное исключение в одной корутинной очереди (запись и TTS никогда не звучат хором),
 * - маршрутизация вывода по [AudioOutputRoute] (`AUTO`, `BLUETOOTH_HFP` через SCO/HFP для FM-магнитол,
 *   `PHONE_SPEAKER` через встроенный динамик телефона),
 * - `AudioFocusRequest` с задержкой отпускания 0.4 с (чтобы Bluetooth-магнитола не щёлкала между подряд идущими сигналами),
 * - тишина только во время реального звонка (`MODE_IN_CALL` / `MODE_RINGTONE` / сторонний `MODE_IN_COMMUNICATION`),
 *   без заглушения при фоновой записи видеорегистратора,
 * - 15-секундный сторож очереди, исключающий вечный deadlock при зависании TTS/аудиотракта.
 */
class AlertPlayer(
    context: Context,
    private val settings: AppSettings? = null,
    val voicePackManager: VoicePackManager = VoicePackManager(context),
    externalScope: CoroutineScope? = null,
) {
    private val appContext = context.applicationContext
    private val ownsScope = externalScope == null
    private val scope = externalScope ?: CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val segmentPlayer = SegmentPlayer(voicePackManager)

    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val navAudioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val sonificationAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    private val hfpAudioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val hfpSonificationAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    private val navFocusRequest: AudioFocusRequest =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(navAudioAttributes)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener { /* краткая подсказка — без длительной паузы */ }
            .build()

    private val hfpFocusRequest: AudioFocusRequest =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(hfpAudioAttributes)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener { /* краткая HFP-подсказка поверх FM-радио */ }
            .build()

    private val focusLock = Any()
    private var hasAudioFocus = false
    private var activeFocusRequest: AudioFocusRequest? = null
    private var releaseFocusJob: Job? = null

    @Volatile
    private var ownScoRoutingActive = false

    @Volatile
    private var activePreferredDevice: AudioDeviceInfo? = null

    private var appliedRoute: AudioOutputRoute = AudioOutputRoute.AUTO
    private var routeSessionActive = false
    private var communicationDeviceActive = false
    private var legacyScoActive = false
    private var legacySpeakerphoneActive = false
    private var previousSpeakerphoneOn = false
    private var savedAudioMode: Int? = null

    // Ленивая инициализация SoundPool для сигналов L1/L2/L3 (не блокирует Application.onCreate).
    @Volatile
    private var soundPool: SoundPool? = null

    @Volatile
    private var alertSoundId: Int = 0

    @Volatile
    private var alertSoundLoaded: Boolean = false

    private val soundPoolInitStarted = AtomicBoolean(false)
    private val soundPoolReady = CompletableDeferred<Boolean>()

    // Отдельный ленивый SoundPool с USAGE_VOICE_COMMUNICATION для сигналов поверх Bluetooth HFP.
    @Volatile
    private var hfpSoundPool: SoundPool? = null

    @Volatile
    private var hfpAlertSoundId: Int = 0

    @Volatile
    private var hfpAlertSoundLoaded: Boolean = false

    private val hfpSoundPoolInitStarted = AtomicBoolean(false)
    private val hfpSoundPoolReady = CompletableDeferred<Boolean>()

    private val beepEndsAtMs = AtomicLong(0L)
    private var beepJob: Job? = null

    // Отложенная инициализация TextToSpeech (стартует при начале поездки или первом запросе речи)
    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ttsReady: Boolean = false

    @Volatile
    private var lastTtsAttributes: AudioAttributes? = null

    private val ttsInitStarted = AtomicBoolean(false)
    private val ttsReadyDeferred = CompletableDeferred<Boolean>()
    private val warmedUpPackKey = AtomicReference<String?>(null)

    private val ttsCompletions = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    private data class FocusAcquireResult(
        val focusGranted: Boolean,
        val hfpActive: Boolean,
        val scoJustActivated: Boolean,
    )

    // Однополосная очередь речи
    private data class SpeechRequest(
        val event: VoiceEvent?,
        val fallbackText: String,
        val language: VoiceLanguage,
        val urgent: Boolean,
        val voicePackId: String,
    )

    private val queueMutex = Mutex()
    private val pendingQueue = ArrayDeque<SpeechRequest>()
    private val wakeSignal = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    private var isSpeakingNow = false

    @Volatile
    private var currentUrgent = false

    private val released = AtomicBoolean(false)
    private val lastSampleAtMs = AtomicLong(0L)

    /** Явное переопределение режима звука; при `null` используется `AppSettings`. */
    @Volatile
    var soundModeOverride: SoundMode? = null

    val effectiveSoundMode: SoundMode
        get() = soundModeOverride ?: settings?.current?.let(SoundMode::fromSettings) ?: SoundMode.ALL

    private val currentVolume: Float
        get() = (settings?.current?.voiceVolume ?: 1.0f).coerceIn(0f, 1f)

    private val isHapticsEnabled: Boolean
        get() = settings?.current?.hapticsEnabled ?: true

    private val isRecordedVoiceEnabled: Boolean
        get() = settings?.current?.recordedVoiceEnabled ?: true

    private val currentVoiceGender: VoiceGender
        get() = settings?.current?.voiceGender ?: VoiceGender.FEMALE

    private val currentOutputRoute: AudioOutputRoute
        get() = settings?.current?.audioOutputRoute ?: AudioOutputRoute.AUTO

    /**
     * Возвращает `true`, если системная громкость активного аудиопотока
     * (`STREAM_VOICE_CALL` для Bluetooth HFP, `STREAM_MUSIC` для остальных режимов) равна `0`.
     */
    fun isOutputVolumeMuted(): Boolean = runCatching {
        val stream = activeVolumeStream(currentOutputRoute)
        audioManager.getStreamVolume(stream) <= 0
    }.getOrDefault(false)

    init {
        // Не инициализируем TTS/MediaCodec/SoundPool в Application.onCreate —
        // прогрев запускается лениво при старте поездки (warmUp) или первом оповещении.
        scope.launch(Dispatchers.Default) {
            runSpeechLoop()
        }
    }

    /**
     * Прогревает голосовой тракт и короткий тон при начале активной поездки:
     * только если звук включён и только для текущего выбранного языка.
     */
    fun warmUp(language: VoiceLanguage? = null) {
        if (released.get()) return
        val mode = effectiveSoundMode
        if (mode == SoundMode.SILENT) return

        if (mode.allowsBeep) {
            ensureSoundPoolLoaded()
            if (currentOutputRoute == AudioOutputRoute.BLUETOOTH_HFP) {
                ensureHfpSoundPoolLoaded()
            }
        }
        if (!mode.allowsVoice) return

        val targetLang = language ?: resolveCurrentLanguage()
        scope.launch(Dispatchers.IO) {
            if (released.get() || !effectiveSoundMode.allowsVoice) return@launch
            if (isRecordedVoiceEnabled) {
                if (!voicePackManager.isReady.value) {
                    voicePackManager.loadPacks()
                }
                val pack = voicePackManager.resolvePack(targetLang, gender = currentVoiceGender)
                if (pack != null) {
                    val key = "${pack.id}:${targetLang.code}"
                    if (warmedUpPackKey.getAndSet(key) != key) {
                        segmentPlayer.warmUp(pack)
                    }
                }
            }
            ensureTtsInitialized()
        }
    }

    /**
     * Поставить фразу в единую очередь речи.
     *
     * Для узбекского (или при наличии загруженного пакета) сначала пробует склейку записанных
     * `.m4a`-сегментов через `SegmentPlayer`; если событие не собирается или нет сегмента —
     * фраза целиком уходит системному TTS (`ru-RU`, нативный `uz` либо `tr-TR` + `UzbekSpeech.spoken`).
     */
    fun speak(
        event: VoiceEvent?,
        fallbackText: String,
        language: VoiceLanguage,
        urgent: Boolean = false,
        voicePackId: String = "",
    ) {
        if (released.get()) return
        val mode = effectiveSoundMode
        if (!mode.allowsVoice) return
        if (fallbackText.isBlank() && event == null) return

        // Проверка безопасности: во время реального звонка пропускаем речь (срочный L1-бип допустим).
        // Фоновая запись видеорегистратора (`activeRecordingConfigurations`) НЕ должна глушить алерты.
        if (isPhoneCallActive()) {
            if (urgent && mode.allowsBeep) beep(level = 1)
            return
        }

        val req = SpeechRequest(
            event = event,
            fallbackText = fallbackText.trim(),
            language = language,
            urgent = urgent,
            voicePackId = voicePackId,
        )

        scope.launch(Dispatchers.Default) {
            queueMutex.withLock {
                if (urgent) {
                    // Срочное предупреждение вытесняет устаревшие несрочные фразы.
                    pendingQueue.removeAll { !it.urgent }
                    pendingQueue.addFirst(req)
                    if (isSpeakingNow && !currentUrgent) {
                        stopActiveSpeechOnly()
                    }
                } else {
                    while (pendingQueue.size >= MAX_QUEUED_UTTERANCES) {
                        val dropped = pendingQueue.firstOrNull { !it.urgent }
                        if (dropped != null) pendingQueue.remove(dropped) else break
                    }
                    pendingQueue.addLast(req)
                }
            }
            wakeSignal.trySend(Unit)
        }
    }

    /**
     * Произнести готовую фразу [VoiceEvent.Phrase] (включая 5 новых клипов отказа 429) —
     * записанным узбекским пакетом либо системным TTS с текстом из [VoiceText].
     */
    fun speakPhrase(
        phrase: VoiceEvent.Phrase,
        language: VoiceLanguage? = null,
        urgent: Boolean = false,
        voicePackId: String = "",
    ) {
        val lang = language ?: resolveCurrentLanguage()
        val packId = voicePackId.ifBlank {
            VoicePackManager.defaultPackId(lang, currentVoiceGender)
        }
        speak(
            event = VoiceEvent.PhraseEvent(phrase),
            fallbackText = VoiceText.phrase(phrase, lang),
            language = lang,
            urgent = urgent,
            voicePackId = packId,
        )
    }

    /**
     * Короткий сигнал предупреждения через предзагруженный `SoundPool` (`R.raw.alert`):
     * - L1: 1 сигнал,
     * - L2: 2 сигнала,
     * - L3: 3 срочных сигнала.
     */
    fun beep(level: Int) {
        if (released.get()) return
        if (!effectiveSoundMode.allowsBeep) return

        val clamped = level.coerceIn(1, 3)
        val gapMs = when (clamped) {
            1 -> 0L
            2 -> BEEP_GAP_L2_MS
            else -> BEEP_GAP_L3_MS
        }
        val rate = if (clamped >= 3) BEEP_URGENT_RATE else 1.0f
        val vol = currentVolume

        beepJob?.cancel()
        beepJob = scope.launch(Dispatchers.Default) {
            val acquire = acquireFocusAndRoute()
            try {
                val (pool, soundId) = resolveBeepSound(useHfpPool = acquire.hfpActive)
                    ?: return@launch
                if (acquire.scoJustActivated) {
                    delay(HFP_SCO_WARMUP_MS)
                }
                val totalDurationMs = BEEP_SINGLE_DURATION_MS + (clamped - 1) * gapMs
                beepEndsAtMs.set(SystemClock.elapsedRealtime() + totalDurationMs)
                for (i in 0 until clamped) {
                    if (i > 0) delay(gapMs)
                    pool.play(soundId, vol, vol, 1, 0, rate)
                }
                delay(BEEP_SINGLE_DURATION_MS)
            } finally {
                scheduleReleaseFocus()
            }
        }
    }

    /**
     * Тактильный отклик по уровням приближения (1 — мягкий одиночный, 2 — двойной, 3 — резкий тройной).
     * Использует `VibratorManager` (API 31+) с фолбэком на `Vibrator` (API 26–30).
     */
    fun vibrate(level: Int) {
        if (released.get() || !isHapticsEnabled) return
        val vibrator = resolveVibrator() ?: return
        if (!vibrator.hasVibrator()) return

        val clamped = level.coerceIn(1, 3)
        val (timings, amplitudes) = when (clamped) {
            1 -> longArrayOf(0L, 45L) to intArrayOf(0, 130)
            2 -> longArrayOf(0L, 55L, 90L, 55L) to intArrayOf(0, 190, 0, 190)
            else -> longArrayOf(0L, 65L, 70L, 65L, 70L, 80L) to intArrayOf(0, 255, 0, 255, 0, 255)
        }

        runCatching {
            val effect = if (vibrator.hasAmplitudeControl()) {
                VibrationEffect.createWaveform(timings, amplitudes, -1)
            } else {
                VibrationEffect.createWaveform(timings, -1)
            }
            vibrator.vibrate(effect)
        }
    }

    /** Пример оповещения для экрана настроек (защита от повторного нажатия 2 с). */
    fun playSample(
        language: VoiceLanguage,
        voicePackId: String = "",
    ) {
        if (released.get()) return
        val now = SystemClock.elapsedRealtime()
        val prev = lastSampleAtMs.get()
        if (now - prev < SAMPLE_REPEAT_GUARD_MS) return
        if (!lastSampleAtMs.compareAndSet(prev, now)) return

        val mode = effectiveSoundMode
        if (mode.allowsBeep) beep(level = 1)
        if (mode.allowsVoice) {
            val event = VoiceEvent.Camera(
                VoiceEvent.CameraCall(
                    kind = VoiceEvent.Kind.STATIONARY_CAMERA,
                    form = VoiceEvent.CameraForm.Brief,
                    meters = SAMPLE_DISTANCE_METERS,
                ),
            )
            val text = when (language) {
                VoiceLanguage.RU -> "Камера, 300 метров"
                VoiceLanguage.UZ -> "Kamera, 300 metr"
            }
            speak(
                event = event,
                fallbackText = text,
                language = language,
                urgent = false,
                voicePackId = voicePackId,
            )
        }
    }

    /** Немедленно обрывает текущую речь/сигнал и очищает очередь (например, кнопка «Без звука»). */
    fun hush() {
        beepJob?.cancel()
        beepEndsAtMs.set(0L)
        stopActiveSpeechOnly()
        scope.launch(Dispatchers.Default) {
            queueMutex.withLock { pendingQueue.clear() }
            scheduleReleaseFocus()
        }
    }

    /** Освобождает `SoundPool`, `TextToSpeech`, `AudioTrack`, сбрасывает маршрут и отпускает аудиофокус. */
    fun release() {
        if (!released.compareAndSet(false, true)) return
        soundPoolReady.complete(false)
        hfpSoundPoolReady.complete(false)
        ttsReadyDeferred.complete(false)
        beepJob?.cancel()
        stopActiveSpeechOnly()
        segmentPlayer.clearCache()
        runCatching { soundPool?.release() }
        soundPool = null
        alertSoundLoaded = false
        runCatching { hfpSoundPool?.release() }
        hfpSoundPool = null
        hfpAlertSoundLoaded = false
        runCatching { tts?.shutdown() }
        tts = null
        ttsReady = false
        lastTtsAttributes = null
        abandonFocusNow()
        if (ownsScope) {
            scope.cancel()
        }
    }

    private suspend fun runSpeechLoop() {
        for (signal in wakeSignal) {
            @Suppress("UNUSED_EXPRESSION")
            signal
            while (!released.get()) {
                val next = queueMutex.withLock { pendingQueue.removeFirstOrNull() } ?: break
                processSpeechRequest(next)
            }
        }
    }

    private suspend fun processSpeechRequest(req: SpeechRequest) {
        if (released.get() || !effectiveSoundMode.allowsVoice) return
        if (isPhoneCallActive()) return

        isSpeakingNow = true
        currentUrgent = req.urgent
        val acquire = acquireFocusAndRoute()

        try {
            if (acquire.scoJustActivated) {
                delay(HFP_SCO_WARMUP_MS)
            }

            // Дожидаемся короткого сигнала сирены, чтобы первое слово записанного голоса не ложилось на бип.
            val waitMs = (beepEndsAtMs.get() - SystemClock.elapsedRealtime()).coerceIn(0L, MAX_BEEP_WAIT_MS)
            if (waitMs > 0L) delay(waitMs)

            val speechAttrs = if (acquire.hfpActive) hfpAudioAttributes else navAudioAttributes
            val preferredDevice = activePreferredDevice

            // Сторож 15 с: гарантирует, что ни один сбой кодека/TTS не повесит очередь навсегда.
            val completed = withTimeoutOrNull(WATCHDOG_TIMEOUT_MS) {
                val playedRecorded = tryPlayRecorded(req, speechAttrs, preferredDevice)
                if (!playedRecorded && req.fallbackText.isNotEmpty()) {
                    speakWithTts(
                        text = req.fallbackText,
                        language = req.language,
                        audioAttributes = speechAttrs,
                        useVoiceCommStream = acquire.hfpActive,
                    )
                }
                true
            }
            if (completed == null) {
                stopActiveSpeechOnly()
            }
        } finally {
            isSpeakingNow = false
            currentUrgent = false
            scheduleReleaseFocus()
        }
    }

    private suspend fun tryPlayRecorded(
        req: SpeechRequest,
        audioAttributes: AudioAttributes,
        preferredDevice: AudioDeviceInfo?,
    ): Boolean {
        if (!isRecordedVoiceEnabled) return false
        val event = req.event ?: return false
        val segments = VoiceComposer.segments(event, req.language) ?: return false
        if (segments.none { !it.isPause }) return false

        if (!voicePackManager.isReady.value) {
            voicePackManager.loadPacks()
        }
        val pack = voicePackManager.resolvePack(
            language = req.language,
            preferredPackId = req.voicePackId.takeIf { it.isNotBlank() },
            gender = currentVoiceGender,
        ) ?: return false

        if (!pack.hasAll(segments)) return false
        return segmentPlayer.play(
            ids = segments,
            pack = pack,
            volume = currentVolume,
            audioAttributes = audioAttributes,
            preferredDevice = preferredDevice,
        )
    }

    private suspend fun speakWithTts(
        text: String,
        language: VoiceLanguage,
        audioAttributes: AudioAttributes = navAudioAttributes,
        useVoiceCommStream: Boolean = false,
    ): Boolean {
        ensureTtsInitialized()
        if (!ttsReady) {
            withTimeoutOrNull(TTS_INIT_WAIT_MS) { ttsReadyDeferred.await() }
        }
        val engine = tts ?: return false
        if (!ttsReady) return false

        val choice = chooseTtsLocale(language) { loc ->
            runCatching { engine.isLanguageAvailable(loc) }
                .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        }
        val locale = choice.locale ?: return false
        val spokenText = if (choice.useTurkishTranslit) {
            UzbekSpeech.spoken(text)
        } else {
            text
        }

        val utteranceId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<Unit>()
        ttsCompletions[utteranceId] = deferred

        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, currentVolume)
            putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId)
            if (useVoiceCommStream) {
                putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_VOICE_CALL)
            }
        }

        val queuedOk = runCatching {
            if (lastTtsAttributes !== audioAttributes) {
                engine.setAudioAttributes(audioAttributes)
                lastTtsAttributes = audioAttributes
            }
            val langResult = engine.setLanguage(locale)
            if (langResult < TextToSpeech.LANG_AVAILABLE) {
                false
            } else {
                engine.speak(spokenText, TextToSpeech.QUEUE_FLUSH, params, utteranceId) == TextToSpeech.SUCCESS
            }
        }.getOrDefault(false)

        if (!queuedOk) {
            ttsCompletions.remove(utteranceId)
            return false
        }

        try {
            deferred.await()
        } finally {
            ttsCompletions.remove(utteranceId)
        }
        return true
    }

    private suspend fun resolveBeepSound(useHfpPool: Boolean): Pair<SoundPool, Int>? {
        if (useHfpPool) {
            ensureHfpSoundPoolLoaded()
            if (!hfpAlertSoundLoaded) {
                withTimeoutOrNull(SOUND_LOAD_WAIT_MS) { hfpSoundPoolReady.await() }
            }
            val hp = hfpSoundPool
            val hid = hfpAlertSoundId
            if (hp != null && hfpAlertSoundLoaded && hid != 0) {
                return hp to hid
            }
        }
        ensureSoundPoolLoaded()
        if (!alertSoundLoaded) {
            withTimeoutOrNull(SOUND_LOAD_WAIT_MS) { soundPoolReady.await() }
        }
        val pool = soundPool ?: return null
        val soundId = alertSoundId
        if (!alertSoundLoaded || soundId == 0) return null
        return pool to soundId
    }

    private fun ensureHfpSoundPoolLoaded() {
        if (released.get()) return
        if (!hfpSoundPoolInitStarted.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            if (released.get()) {
                hfpSoundPoolReady.complete(false)
                return@launch
            }
            val created = runCatching {
                SoundPool.Builder()
                    .setMaxStreams(2)
                    .setAudioAttributes(hfpSonificationAttributes)
                    .build()
            }.getOrNull()
            if (created == null) {
                hfpSoundPoolReady.complete(false)
                return@launch
            }
            created.setOnLoadCompleteListener { _, sampleId, status ->
                if (status == 0 && sampleId != 0) {
                    hfpAlertSoundId = sampleId
                    hfpAlertSoundLoaded = true
                    hfpSoundPoolReady.complete(true)
                } else {
                    hfpSoundPoolReady.complete(false)
                }
            }
            hfpSoundPool = created
            val loadedId = runCatching { created.load(appContext, R.raw.alert, 1) }.getOrDefault(0)
            if (loadedId != 0) {
                hfpAlertSoundId = loadedId
            } else {
                hfpSoundPoolReady.complete(false)
            }
        }
    }

    private fun ensureSoundPoolLoaded() {
        if (released.get()) return
        if (!soundPoolInitStarted.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            if (released.get()) {
                soundPoolReady.complete(false)
                return@launch
            }
            val created = runCatching {
                SoundPool.Builder()
                    .setMaxStreams(2)
                    .setAudioAttributes(sonificationAttributes)
                    .build()
            }.getOrNull()
            if (created == null) {
                soundPoolReady.complete(false)
                return@launch
            }
            created.setOnLoadCompleteListener { _, sampleId, status ->
                if (status == 0 && sampleId != 0) {
                    alertSoundId = sampleId
                    alertSoundLoaded = true
                    soundPoolReady.complete(true)
                } else {
                    soundPoolReady.complete(false)
                }
            }
            soundPool = created
            val loadedId = runCatching { created.load(appContext, R.raw.alert, 1) }.getOrDefault(0)
            if (loadedId != 0) {
                alertSoundId = loadedId
            } else {
                soundPoolReady.complete(false)
            }
        }
    }

    private fun ensureTtsInitialized() {
        if (released.get()) return
        if (!ttsInitStarted.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            initTtsAsync()
        }
    }

    private fun resolveCurrentLanguage(): VoiceLanguage = when (settings?.current?.language) {
        AppLanguage.RU -> VoiceLanguage.RU
        AppLanguage.UZ -> VoiceLanguage.UZ
        AppLanguage.SYSTEM, null -> if (Locale.getDefault().language.startsWith("uz", ignoreCase = true)) {
            VoiceLanguage.UZ
        } else {
            VoiceLanguage.RU
        }
    }

    private fun initTtsAsync() {
        if (released.get()) {
            ttsReadyDeferred.complete(false)
            return
        }
        val started = runCatching {
            val engineDeferred = CompletableDeferred<TextToSpeech>()
            val created = TextToSpeech(appContext) { status ->
                scope.launch(Dispatchers.IO) {
                    val engine = engineDeferred.await()
                    if (released.get()) {
                        runCatching { engine.shutdown() }
                        ttsReadyDeferred.complete(false)
                        return@launch
                    }
                    if (status == TextToSpeech.SUCCESS) {
                        runCatching {
                            engine.setAudioAttributes(navAudioAttributes)
                            lastTtsAttributes = navAudioAttributes
                        }

                        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) = Unit
                            override fun onDone(utteranceId: String?) {
                                utteranceId?.let { ttsCompletions.remove(it)?.complete(Unit) }
                            }

                            @Deprecated("Deprecated in Java")
                            override fun onError(utteranceId: String?) {
                                utteranceId?.let { ttsCompletions.remove(it)?.complete(Unit) }
                            }

                            override fun onError(utteranceId: String?, errorCode: Int) {
                                utteranceId?.let { ttsCompletions.remove(it)?.complete(Unit) }
                            }

                            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                                utteranceId?.let { ttsCompletions.remove(it)?.complete(Unit) }
                            }
                        })
                        tts = engine
                        ttsReady = true
                        ttsReadyDeferred.complete(true)
                    } else {
                        runCatching { engine.shutdown() }
                        ttsReadyDeferred.complete(false)
                    }
                }
            }
            engineDeferred.complete(created)
            true
        }.getOrDefault(false)
        if (!started) {
            ttsReadyDeferred.complete(false)
        }
    }

    private fun stopActiveSpeechOnly() {
        segmentPlayer.stop()
        runCatching { tts?.stop() }
        for ((id, def) in ttsCompletions.entries.toList()) {
            ttsCompletions.remove(id)
            def.complete(Unit)
        }
    }

    private fun isPhoneCallActive(): Boolean = runCatching {
        shouldSuppressForCall(audioManager.mode, ownScoRoutingActive)
    }.getOrDefault(false)

    private fun acquireFocusAndRoute(): FocusAcquireResult {
        val requestedRoute = currentOutputRoute
        return synchronized(focusLock) {
            releaseFocusJob?.cancel()
            releaseFocusJob = null

            // Если пользователь сменил маршрут вывода, пока держался фокус — пересобираем сессию.
            if (routeSessionActive && appliedRoute != requestedRoute) {
                teardownFocusAndRouteLocked()
            }

            val (hfpActive, scoJustActivated) = applyAudioRouteLocked(requestedRoute)
            val req = if (hfpActive) hfpFocusRequest else navFocusRequest

            if (hasAudioFocus && activeFocusRequest !== req) {
                activeFocusRequest?.let { old -> runCatching { audioManager.abandonAudioFocusRequest(old) } }
                hasAudioFocus = false
                activeFocusRequest = null
            }

            if (!hasAudioFocus) {
                val res = runCatching { audioManager.requestAudioFocus(req) }
                    .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
                if (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                    hasAudioFocus = true
                    activeFocusRequest = req
                } else {
                    hasAudioFocus = false
                    activeFocusRequest = null
                }
            }

            FocusAcquireResult(
                focusGranted = hasAudioFocus,
                hfpActive = hfpActive,
                scoJustActivated = scoJustActivated,
            )
        }
    }

    private fun applyAudioRouteLocked(route: AudioOutputRoute): Pair<Boolean, Boolean> {
        val currentMode = runCatching { audioManager.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        if (shouldSuppressForCall(currentMode, ownScoRoutingActive)) {
            return false to false
        }

        if (routeSessionActive && appliedRoute == route) {
            return (route == AudioOutputRoute.BLUETOOTH_HFP && ownScoRoutingActive) to false
        }

        return when (route) {
            AudioOutputRoute.AUTO -> {
                appliedRoute = AudioOutputRoute.AUTO
                routeSessionActive = true
                activePreferredDevice = null
                false to false
            }
            AudioOutputRoute.BLUETOOTH_HFP -> activateBluetoothHfpLocked(currentMode)
            AudioOutputRoute.PHONE_SPEAKER -> activatePhoneSpeakerLocked()
        }
    }

    private fun activateBluetoothHfpLocked(currentMode: Int): Pair<Boolean, Boolean> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val scoDevice = runCatching {
                audioManager.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                }
            }.getOrNull()
            if (scoDevice == null) {
                appliedRoute = AudioOutputRoute.BLUETOOTH_HFP
                routeSessionActive = true
                activePreferredDevice = null
                return false to false
            }
            if (savedAudioMode == null) {
                savedAudioMode = currentMode
            }
            ownScoRoutingActive = true
            val routed = runCatching {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                audioManager.setCommunicationDevice(scoDevice)
            }.getOrDefault(false)
            if (routed) {
                communicationDeviceActive = true
                activePreferredDevice = scoDevice
                appliedRoute = AudioOutputRoute.BLUETOOTH_HFP
                routeSessionActive = true
                return true to true
            }
            runCatching { audioManager.clearCommunicationDevice() }
            restoreSavedAudioModeLocked()
            ownScoRoutingActive = false
            activePreferredDevice = null
            appliedRoute = AudioOutputRoute.BLUETOOTH_HFP
            routeSessionActive = true
            return false to false
        } else {
            val scoDevice = runCatching {
                audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                }
            }.getOrNull()
            val scoAvailable = scoDevice != null && runCatching {
                audioManager.isBluetoothScoAvailableOffCall
            }.getOrDefault(false)
            if (!scoAvailable) {
                appliedRoute = AudioOutputRoute.BLUETOOTH_HFP
                routeSessionActive = true
                activePreferredDevice = null
                return false to false
            }
            if (savedAudioMode == null) {
                savedAudioMode = currentMode
            }
            ownScoRoutingActive = true
            val routed = runCatching {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                @Suppress("DEPRECATION")
                audioManager.startBluetoothSco()
                @Suppress("DEPRECATION")
                audioManager.isBluetoothScoOn = true
                true
            }.getOrDefault(false)
            if (routed) {
                legacyScoActive = true
                activePreferredDevice = scoDevice
                appliedRoute = AudioOutputRoute.BLUETOOTH_HFP
                routeSessionActive = true
                return true to true
            }
            runCatching {
                @Suppress("DEPRECATION")
                audioManager.isBluetoothScoOn = false
                @Suppress("DEPRECATION")
                audioManager.stopBluetoothSco()
            }
            restoreSavedAudioModeLocked()
            ownScoRoutingActive = false
            activePreferredDevice = null
            appliedRoute = AudioOutputRoute.BLUETOOTH_HFP
            routeSessionActive = true
            return false to false
        }
    }

    private fun activatePhoneSpeakerLocked(): Pair<Boolean, Boolean> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val speaker = runCatching {
                audioManager.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                } ?: audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                }
            }.getOrNull()
            if (speaker != null) {
                communicationDeviceActive = runCatching {
                    audioManager.setCommunicationDevice(speaker)
                }.getOrDefault(false)
            }
            activePreferredDevice = speaker
        } else {
            val speaker = runCatching {
                audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                }
            }.getOrNull()
            runCatching {
                @Suppress("DEPRECATION")
                previousSpeakerphoneOn = audioManager.isSpeakerphoneOn
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = true
                legacySpeakerphoneActive = true
            }
            activePreferredDevice = speaker
        }
        appliedRoute = AudioOutputRoute.PHONE_SPEAKER
        routeSessionActive = true
        return false to false
    }

    private fun restoreSavedAudioModeLocked() {
        val prevMode = savedAudioMode ?: return
        val nowMode = runCatching { audioManager.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        if (nowMode == AudioManager.MODE_IN_COMMUNICATION) {
            runCatching { audioManager.mode = prevMode }
        }
        savedAudioMode = null
    }

    private fun teardownFocusAndRouteLocked() {
        if (hasAudioFocus) {
            activeFocusRequest?.let { req ->
                runCatching { audioManager.abandonAudioFocusRequest(req) }
            }
            hasAudioFocus = false
            activeFocusRequest = null
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && communicationDeviceActive) {
            runCatching { audioManager.clearCommunicationDevice() }
            communicationDeviceActive = false
        }
        if (legacyScoActive) {
            runCatching {
                @Suppress("DEPRECATION")
                audioManager.isBluetoothScoOn = false
                @Suppress("DEPRECATION")
                audioManager.stopBluetoothSco()
            }
            legacyScoActive = false
        }
        if (legacySpeakerphoneActive) {
            runCatching {
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = previousSpeakerphoneOn
            }
            legacySpeakerphoneActive = false
        }
        restoreSavedAudioModeLocked()
        ownScoRoutingActive = false
        activePreferredDevice = null
        appliedRoute = AudioOutputRoute.AUTO
        routeSessionActive = false
    }

    private fun scheduleReleaseFocus() {
        synchronized(focusLock) {
            releaseFocusJob?.cancel()
            releaseFocusJob = scope.launch(Dispatchers.Default) {
                delay(AUDIO_FOCUS_RELEASE_DELAY_MS)
                val beepActive = SystemClock.elapsedRealtime() < beepEndsAtMs.get()
                val hasPending = queueMutex.withLock { pendingQueue.isNotEmpty() }
                if (!isSpeakingNow && !beepActive && !hasPending) {
                    abandonFocusNow()
                }
            }
        }
    }

    private fun abandonFocusNow() {
        synchronized(focusLock) {
            releaseFocusJob?.cancel()
            releaseFocusJob = null
            teardownFocusAndRouteLocked()
        }
    }

    private fun resolveVibrator(): Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        appContext.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    companion object {
        const val AUDIO_FOCUS_RELEASE_DELAY_MS: Long = 400L // 0.4 с для BT-магнитол
        const val WATCHDOG_TIMEOUT_MS: Long = 15_000L       // 15 с сторож очереди речи
        private const val MAX_QUEUED_UTTERANCES: Int = 6
        private const val BEEP_SINGLE_DURATION_MS: Long = 160L
        private const val BEEP_GAP_L2_MS: Long = 180L
        private const val BEEP_GAP_L3_MS: Long = 140L
        private const val BEEP_URGENT_RATE: Float = 1.08f
        private const val MAX_BEEP_WAIT_MS: Long = 600L
        private const val SAMPLE_REPEAT_GUARD_MS: Long = 2_000L
        private const val SAMPLE_DISTANCE_METERS: Int = 300
        private const val SOUND_LOAD_WAIT_MS: Long = 500L
        private const val TTS_INIT_WAIT_MS: Long = 3_000L
        private const val HFP_SCO_WARMUP_MS: Long = 250L

        internal val LOCALE_RU: Locale = Locale.Builder().setLanguage("ru").setRegion("RU").build()
        internal val LOCALE_RU_BASE: Locale = Locale.Builder().setLanguage("ru").build()
        internal val LOCALE_UZ: Locale = Locale.Builder().setLanguage("uz").setRegion("UZ").build()
        internal val LOCALE_UZ_BASE: Locale = Locale.Builder().setLanguage("uz").build()
        internal val LOCALE_TR: Locale = Locale.Builder().setLanguage("tr").setRegion("TR").build()
        internal val LOCALE_TR_BASE: Locale = Locale.Builder().setLanguage("tr").build()

        /**
         * Определяет, следует ли подавлять голосовое оповещение из-за активного звонка.
         *
         * Фоновая запись видеорегистратора (`activeRecordingConfigurations`) НЕ учитывается;
         * собственный HFP/SCO-канал (`ownScoActive = true`) не подавляет собственные оповещения.
         */
        fun shouldSuppressForCall(audioMode: Int, ownScoActive: Boolean): Boolean = when (audioMode) {
            AudioManager.MODE_IN_CALL,
            AudioManager.MODE_RINGTONE,
            -> true
            AudioManager.MODE_IN_COMMUNICATION -> !ownScoActive
            else -> false
        }

        /** Системный аудиопоток для проверки нулевой громкости в UI. */
        internal fun activeVolumeStream(route: AudioOutputRoute): Int = when (route) {
            AudioOutputRoute.BLUETOOTH_HFP -> AudioManager.STREAM_VOICE_CALL
            AudioOutputRoute.AUTO, AudioOutputRoute.PHONE_SPEAKER -> AudioManager.STREAM_MUSIC
        }

        /**
         * Подбирает фактически доступную локаль TTS без слепого переключения на `tr-TR` или искажённый английский.
         */
        fun chooseTtsLocale(
            language: VoiceLanguage,
            availability: (Locale) -> Int,
        ): TtsLocaleChoice = chooseTtsLocale(
            language = language,
            defaultLocale = Locale.getDefault(),
            availability = availability,
        )

        internal fun chooseTtsLocale(
            language: VoiceLanguage,
            defaultLocale: Locale,
            availability: (Locale) -> Int,
        ): TtsLocaleChoice {
            fun isAvailable(locale: Locale): Boolean =
                runCatching { availability(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED) >=
                    TextToSpeech.LANG_AVAILABLE

            return when (language) {
                VoiceLanguage.RU -> when {
                    isAvailable(LOCALE_RU) -> TtsLocaleChoice(LOCALE_RU, useTurkishTranslit = false)
                    isAvailable(LOCALE_RU_BASE) -> TtsLocaleChoice(LOCALE_RU_BASE, useTurkishTranslit = false)
                    else -> TtsLocaleChoice(null, useTurkishTranslit = false)
                }
                VoiceLanguage.UZ -> when {
                    isAvailable(LOCALE_UZ) -> TtsLocaleChoice(LOCALE_UZ, useTurkishTranslit = false)
                    isAvailable(LOCALE_UZ_BASE) -> TtsLocaleChoice(LOCALE_UZ_BASE, useTurkishTranslit = false)
                    isAvailable(LOCALE_TR) -> TtsLocaleChoice(LOCALE_TR, useTurkishTranslit = true)
                    isAvailable(LOCALE_TR_BASE) -> TtsLocaleChoice(LOCALE_TR_BASE, useTurkishTranslit = true)
                    isAvailable(LOCALE_RU) -> TtsLocaleChoice(LOCALE_RU, useTurkishTranslit = false)
                    isAvailable(LOCALE_RU_BASE) -> TtsLocaleChoice(LOCALE_RU_BASE, useTurkishTranslit = false)
                    !defaultLocale.language.equals("en", ignoreCase = true) && isAvailable(defaultLocale) ->
                        TtsLocaleChoice(defaultLocale, useTurkishTranslit = false)
                    else -> TtsLocaleChoice(null, useTurkishTranslit = false)
                }
            }
        }
    }
}
