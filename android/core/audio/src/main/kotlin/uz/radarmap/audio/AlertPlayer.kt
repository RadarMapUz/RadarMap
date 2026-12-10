package uz.radarmap.audio

import android.content.Context
import android.media.AudioAttributes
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

/**
 * Единый координатор звука, записанной узбекской речи (`SegmentPlayer`), системного TTS
 * (`ru-RU` / `uz` / `tr-TR` + `UzbekSpeech`) и тактильной отдачи (зеркало `AlertPlayer.swift`).
 *
 * Гарантии:
 * - взаимное исключение в одной корутинной очереди (запись и TTS никогда не звучат хором),
 * - `AudioFocusRequest` (`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`, `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE`)
 *   с задержкой отпускания 0.4 с (чтобы Bluetooth-магнитола не щёлкала между подряд идущими сигналами),
 * - тишина во время звонка (`MODE_IN_CALL` / `MODE_IN_COMMUNICATION` / `MODE_RINGTONE`)
 *   и при активном голосовом ассистенте/диктовке (`activeRecordingConfigurations`),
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

    private val focusRequest: AudioFocusRequest =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(navAudioAttributes)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener { /* краткая подсказка — без длительной паузы */ }
            .build()

    private val focusLock = Any()
    private var hasAudioFocus = false
    private var releaseFocusJob: Job? = null

    // Ленивая инициализация SoundPool для сигналов L1/L2/L3 (не блокирует Application.onCreate).
    @Volatile
    private var soundPool: SoundPool? = null

    @Volatile
    private var alertSoundId: Int = 0

    @Volatile
    private var alertSoundLoaded: Boolean = false

    private val soundPoolInitStarted = AtomicBoolean(false)
    private val soundPoolReady = CompletableDeferred<Boolean>()

    private val beepEndsAtMs = AtomicLong(0L)
    private var beepJob: Job? = null

    // Отложенная инициализация TextToSpeech (стартует при начале поездки или первом запросе речи)
    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ttsReady: Boolean = false

    @Volatile
    private var hasNativeUzbekTts: Boolean = false

    private val ttsInitStarted = AtomicBoolean(false)
    private val ttsReadyDeferred = CompletableDeferred<Boolean>()
    private val warmedUpPackKey = AtomicReference<String?>(null)

    private val ttsCompletions = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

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

        // Проверка безопасности: диктовка/ассистент — молчим полностью; звонок — пропускаем речь.
        if (isVoiceAssistantOrRecordingActive()) return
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
        if (isVoiceAssistantOrRecordingActive()) return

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
            ensureSoundPoolLoaded()
            if (!alertSoundLoaded) {
                withTimeoutOrNull(SOUND_LOAD_WAIT_MS) { soundPoolReady.await() }
            }
            val pool = soundPool ?: return@launch
            val soundId = alertSoundId
            if (!alertSoundLoaded || soundId == 0) return@launch
            acquireFocus()
            val totalDurationMs = BEEP_SINGLE_DURATION_MS + (clamped - 1) * gapMs
            beepEndsAtMs.set(SystemClock.elapsedRealtime() + totalDurationMs)
            try {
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

    /** Освобождает `SoundPool`, `TextToSpeech`, `AudioTrack` и отпускает аудиофокус. */
    fun release() {
        if (!released.compareAndSet(false, true)) return
        soundPoolReady.complete(false)
        ttsReadyDeferred.complete(false)
        beepJob?.cancel()
        stopActiveSpeechOnly()
        segmentPlayer.clearCache()
        runCatching { soundPool?.release() }
        soundPool = null
        alertSoundLoaded = false
        runCatching { tts?.shutdown() }
        tts = null
        ttsReady = false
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
        if (isVoiceAssistantOrRecordingActive() || isPhoneCallActive()) return

        isSpeakingNow = true
        currentUrgent = req.urgent
        acquireFocus()

        try {
            // Дожидаемся короткого сигнала сирены, чтобы первое слово записанного голоса не ложилось на бип.
            val waitMs = (beepEndsAtMs.get() - SystemClock.elapsedRealtime()).coerceIn(0L, MAX_BEEP_WAIT_MS)
            if (waitMs > 0L) delay(waitMs)

            // Сторож 15 с: гарантирует, что ни один сбой кодека/TTS не повесит очередь навсегда.
            val completed = withTimeoutOrNull(WATCHDOG_TIMEOUT_MS) {
                val playedRecorded = tryPlayRecorded(req)
                if (!playedRecorded && req.fallbackText.isNotEmpty()) {
                    speakWithTts(req.fallbackText, req.language)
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

    private suspend fun tryPlayRecorded(req: SpeechRequest): Boolean {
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
        return segmentPlayer.play(segments, pack, currentVolume)
    }

    private suspend fun speakWithTts(text: String, language: VoiceLanguage) {
        ensureTtsInitialized()
        if (!ttsReady) {
            withTimeoutOrNull(TTS_INIT_WAIT_MS) { ttsReadyDeferred.await() }
        }
        val engine = tts ?: return
        if (!ttsReady) return

        val (locale, spokenText) = when (language) {
            VoiceLanguage.RU -> LOCALE_RU to text
            VoiceLanguage.UZ -> {
                if (hasNativeUzbekTts) {
                    LOCALE_UZ to text
                } else {
                    LOCALE_TR to UzbekSpeech.spoken(text)
                }
            }
        }

        val utteranceId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<Unit>()
        ttsCompletions[utteranceId] = deferred

        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, currentVolume)
            putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId)
        }

        val queuedOk = runCatching {
            engine.language = locale
            engine.speak(spokenText, TextToSpeech.QUEUE_FLUSH, params, utteranceId) == TextToSpeech.SUCCESS
        }.getOrDefault(false)

        if (!queuedOk) {
            ttsCompletions.remove(utteranceId)
            return
        }

        try {
            deferred.await()
        } finally {
            ttsCompletions.remove(utteranceId)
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
                        runCatching { engine.setAudioAttributes(navAudioAttributes) }
                        val uzAvail = runCatching { engine.isLanguageAvailable(LOCALE_UZ) }
                            .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
                        val uzBaseAvail = runCatching {
                            engine.isLanguageAvailable(Locale.Builder().setLanguage("uz").build())
                        }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
                        hasNativeUzbekTts = uzAvail >= TextToSpeech.LANG_AVAILABLE ||
                            uzBaseAvail >= TextToSpeech.LANG_AVAILABLE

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
        when (audioManager.mode) {
            AudioManager.MODE_IN_CALL,
            AudioManager.MODE_IN_COMMUNICATION,
            AudioManager.MODE_RINGTONE,
            -> true
            else -> false
        }
    }.getOrDefault(false)

    private fun isVoiceAssistantOrRecordingActive(): Boolean = runCatching {
        audioManager.activeRecordingConfigurations.isNotEmpty()
    }.getOrDefault(false)

    private fun acquireFocus() {
        synchronized(focusLock) {
            releaseFocusJob?.cancel()
            releaseFocusJob = null
            if (!hasAudioFocus) {
                val res = runCatching { audioManager.requestAudioFocus(focusRequest) }
                    .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
                hasAudioFocus = (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            }
        }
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
            if (hasAudioFocus) {
                runCatching { audioManager.abandonAudioFocusRequest(focusRequest) }
                hasAudioFocus = false
            }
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

        private val LOCALE_RU: Locale = Locale.Builder().setLanguage("ru").setRegion("RU").build()
        private val LOCALE_UZ: Locale = Locale.Builder().setLanguage("uz").setRegion("UZ").build()
        private val LOCALE_TR: Locale = Locale.Builder().setLanguage("tr").setRegion("TR").build()
    }
}
