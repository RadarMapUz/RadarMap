package uz.radarmap.network

import android.content.Context
import android.os.Build
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import uz.radarmap.crypto.OtaSignature
import uz.radarmap.crypto.SignedPayloadVerifier
import uz.radarmap.data.CameraStore
import uz.radarmap.data.CrashReport
import uz.radarmap.data.CrashReporter
import uz.radarmap.data.JsonFile
import uz.radarmap.data.Storage
import uz.radarmap.domain.AddressBook
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CngStationDto
import uz.radarmap.domain.CngStationsResponse
import uz.radarmap.domain.DbRelease
import uz.radarmap.domain.DbVersionDecision
import uz.radarmap.domain.DbVersionManifest
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.LaneOverlay
import uz.radarmap.domain.LanesManifest
import uz.radarmap.domain.LimitIndex
import uz.radarmap.domain.LimitsManifest
import uz.radarmap.domain.LimitsTrust
import uz.radarmap.domain.MobileReportsResponse
import uz.radarmap.domain.OfflineLandmarks
import uz.radarmap.domain.OfflineRouteGraph
import uz.radarmap.domain.PendingReport
import uz.radarmap.domain.RegionCatalog
import uz.radarmap.domain.RemoteConfig
import uz.radarmap.domain.ReportGuard
import uz.radarmap.domain.ReportKind
import uz.radarmap.domain.ReportQueue
import uz.radarmap.domain.ReportRateLimit
import uz.radarmap.domain.ReportSubmitResponse
import uz.radarmap.domain.ReportWords
import uz.radarmap.domain.RoadEvent
import uz.radarmap.domain.RoadTiles
import uz.radarmap.domain.RoadTilesIndex
import uz.radarmap.domain.RoadWeatherFeed
import uz.radarmap.domain.RouteGraphManifest
import uz.radarmap.domain.SearchIndex
import uz.radarmap.domain.TrafficEdge
import uz.radarmap.domain.TrafficSnapshot
import uz.radarmap.domain.TripodFreshness
import uz.radarmap.domain.TripodHotspot
import uz.radarmap.domain.TripodHotspotsFile
import uz.radarmap.domain.VenueBook
import uz.radarmap.domain.VoiceEvent
import uz.radarmap.domain.VoiceLanguage
import uz.radarmap.domain.VoiceText
import uz.radarmap.domain.VoteResponse
import uz.radarmap.domain.WeatherTodayFeed
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.max
import kotlin.math.round
import kotlin.math.roundToInt

/** Пульт управления (`config.json`, Ed25519 fail-closed, правило 19 и 20). */
class RemoteConfigService(
    context: Context,
    private val storage: Storage,
    private val api: ApiClient,
) {
    private val cacheFile = File(context.applicationContext.filesDir, "remote_config_envelope.json")
    private val _config = MutableStateFlow(RemoteConfig.DEFAULT)
    val config: StateFlow<RemoteConfig> = _config.asStateFlow()

    suspend fun loadCached() = withContext(Dispatchers.IO) {
        val bytes = JsonFile.readBytesOrNull(cacheFile) ?: return@withContext
        val verified = SignedPayloadVerifier.verifiedOrNull(bytes, RemoteConfig.serializer()) ?: return@withContext
        val last = storage.get(Storage.Keys.REMOTE_CONFIG_LAST_CHECK) ?: 0L
        val age = (System.currentTimeMillis() / 1000L) - last
        if (age in 0 until AppConfig.REMOTE_CONFIG_MAX_AGE_SECONDS) {
            _config.value = verified
        }
    }

    suspend fun refreshIfDue(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis() / 1000L
        val last = storage.get(Storage.Keys.REMOTE_CONFIG_LAST_CHECK) ?: 0L
        if (!force && now - last < 6 * 3600L) return@withContext true
        try {
            val bytes = api.getBytes(AppConfig.REMOTE_CONFIG_PATH)
            val verified = SignedPayloadVerifier.verifiedOrNull(bytes, RemoteConfig.serializer()) ?: return@withContext false
            JsonFile.writeAtomic(cacheFile, bytes)
            storage.set(Storage.Keys.REMOTE_CONFIG_LAST_CHECK, now)
            _config.value = verified
            true
        } catch (_: Exception) {
            false
        }
    }
}

/** OTA-обновление базы камер (`version.json` + `cameras.json`) и правок модератора (`overrides.json`). */
class RemoteSyncService(
    private val cameraStore: CameraStore,
    private val storage: Storage,
    private val api: ApiClient,
) {
    sealed interface SyncState {
        data object Idle : SyncState
        data object Checking : SyncState
        data object Downloading : SyncState
        data object UpToDate : SyncState
        data class Updated(val count: Int) : SyncState
        data class Failed(val reason: String) : SyncState
    }

    private val _state = MutableStateFlow<SyncState>(SyncState.Idle)
    val state: StateFlow<SyncState> = _state.asStateFlow()

    suspend fun checkOverridesIfDue(force: Boolean = false): Boolean {
        val now = System.currentTimeMillis() / 1000L
        val last = storage.get(Storage.Keys.OVERRIDES_CHECK) ?: 0L
        if (!force && now - last < AppConfig.OVERRIDES_CHECK_INTERVAL_SECONDS) return true
        return try {
            val bytes = api.getBytes(AppConfig.CAMERA_OVERRIDES_PATH)
            val applied = cameraStore.applyOverridesEnvelope(bytes)
            if (applied) storage.set(Storage.Keys.OVERRIDES_CHECK, now)
            applied
        } catch (_: Exception) {
            false
        }
    }

    suspend fun checkDatabase(force: Boolean = false): Boolean {
        val now = System.currentTimeMillis() / 1000L
        val last = storage.get(Storage.Keys.LAST_SYNC_CHECK) ?: 0L
        if (!force && now - last < AppConfig.SYNC_CHECK_INTERVAL_SECONDS) return true
        _state.value = SyncState.Checking
        return try {
            val manifest = api.get("version.json", DbVersionManifest.serializer())
            val verifiedRelease = manifest.release?.let { env ->
                when (val r = SignedPayloadVerifier.verifyEnvelope(env, DbRelease.serializer())) {
                    is uz.radarmap.domain.SignedVerifyResult.Success -> r.value
                    is uz.radarmap.domain.SignedVerifyResult.Failure -> null
                }
            }
            val signedSeen = storage.getOrDefault(Storage.Keys.DB_RELEASE_SIGNED_SEEN, false)
            when (
                val decision = DbVersionDecision.decide(
                    manifestVersion = manifest.version,
                    manifestSha = manifest.sha256,
                    releasePresent = manifest.release != null,
                    verifiedRelease = verifiedRelease,
                    signedSeen = signedSeen,
                    currentVersion = cameraStore.dbVersion.value,
                )
            ) {
                DbVersionDecision.UpToDate -> {
                    storage.set(Storage.Keys.LAST_SYNC_CHECK, now)
                    _state.value = SyncState.UpToDate
                    true
                }
                is DbVersionDecision.Refuse -> {
                    storage.set(Storage.Keys.LAST_SYNC_CHECK, now)
                    _state.value = SyncState.Failed(decision.reason)
                    false
                }
                is DbVersionDecision.Download -> {
                    _state.value = SyncState.Downloading
                    val payload = api.withTimeouts(30, 60).getBytes("cameras.json")
                    val expectedSha = decision.sha256?.lowercase()
                    if (expectedSha != null && OtaSignature.sha256Hex(payload) != expectedSha) {
                        _state.value = SyncState.Failed("sha256 mismatch")
                        return false
                    }
                    val sig = manifest.sig
                    if (sig.isNullOrEmpty() || !OtaSignature.isValid(payload, sig)) {
                        _state.value = SyncState.Failed("Ed25519 signature invalid")
                        return false
                    }
                    val count = cameraStore.applyRemoteDatabase(payload, decision.version)
                    if (verifiedRelease != null) storage.set(Storage.Keys.DB_RELEASE_SIGNED_SEEN, true)
                    storage.set(Storage.Keys.LAST_SYNC_CHECK, now)
                    _state.value = SyncState.Updated(count)
                    true
                }
            }
        } catch (e: Exception) {
            _state.value = SyncState.Failed(e.message ?: "network error")
            false
        }
    }
}

/** Краудсорсинг: `/api/mobile`, `/api/road`, `/api/report`, `/api/report/cancel`, `/api/vote`. */
class MobileCameraService(
    private val cameraStore: CameraStore,
    private val storage: Storage,
    private val api: ApiClient,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    /** Исход одного POST `/api/report` (зеркало `MobileCameraService.ReportResult`). */
    sealed interface ReportResult {
        data class Created(val id: Int) : ReportResult
        data class Confirmed(val id: Int) : ReportResult
        data class Amended(val id: Int) : ReportResult
        /** Своя отметка уже стоит здесь — сервер ничего не записал. */
        data class Mine(val id: Int) : ReportResult
        data class Failed(val failure: Failure) : ReportResult

        val isFailure: Boolean get() = this is Failed

        val serverId: Int?
            get() = when (this) {
                is Created -> id
                is Confirmed -> id
                is Amended -> id
                is Mine -> id
                is Failed -> null
            }

        sealed interface Failure {
            data object Offline : Failure
            data class RateLimited(val reason: ReportRateLimit.Reason) : Failure
            data object Refused : Failure
            data object ServerBroken : Failure
            data object Disabled : Failure
            data object BadAnswer : Failure
            data object TooLate : Failure

            /** Стоит ли класть в очередь: только сеть, 5xx и `too_soon` (ReportRateLimit). */
            val isWorthRetrying: Boolean
                get() = when (this) {
                    Offline, ServerBroken -> true
                    is RateLimited -> reason == ReportRateLimit.Reason.TOO_SOON
                    Refused, Disabled, BadAnswer, TooLate -> false
                }

            fun voicePhrase(): VoiceEvent.Phrase? = when (this) {
                Offline -> VoiceEvent.Phrase.OFFLINE
                is RateLimited -> VoiceText.rateLimitPhrase(reason)
                Refused -> VoiceEvent.Phrase.REPORT_REFUSED
                ServerBroken -> VoiceEvent.Phrase.SERVER_DOWN
                Disabled -> VoiceEvent.Phrase.REPORTS_DISABLED
                BadAnswer -> VoiceEvent.Phrase.BAD_ANSWER
                TooLate -> null
            }

            fun spoken(lang: VoiceLanguage = VoiceLanguage.RU): String =
                voicePhrase()?.let { VoiceText.phrase(it, lang) }
                    ?: if (lang == VoiceLanguage.UZ) "Endi oʻzgartirib boʻlmaydi" else "Уже нельзя изменить"
        }
    }

    /** Итог отметки водителя с учётом защиты от дублей и очереди (зеркало `QuickOutcome`). */
    sealed interface QuickOutcome {
        data class Sent(val result: ReportResult) : QuickOutcome
        data class Refused(val refusal: ReportGuard.Refusal) : QuickOutcome
        data class Queued(val failure: ReportResult.Failure) : QuickOutcome

        val isSuccess: Boolean
            get() = when (this) {
                is Queued -> true
                is Sent -> !result.isFailure
                is Refused -> false
            }

        val pointExists: Boolean
            get() = (this is Refused && refusal == ReportGuard.Refusal.DUPLICATE) || isSuccess

        fun voicePhrase(): VoiceEvent.Phrase? = when (this) {
            is Sent -> when (val r = result) {
                is ReportResult.Created -> VoiceEvent.Phrase.REPORT_ACCEPTED
                is ReportResult.Confirmed -> VoiceEvent.Phrase.REPORT_CONFIRMED
                is ReportResult.Amended -> VoiceEvent.Phrase.REPORT_AMENDED
                is ReportResult.Mine -> VoiceEvent.Phrase.REPORT_DUPLICATE
                is ReportResult.Failed -> r.failure.voicePhrase()
            }
            is Refused -> when (refusal) {
                ReportGuard.Refusal.DUPLICATE -> VoiceEvent.Phrase.REPORT_DUPLICATE
                ReportGuard.Refusal.NO_POSITION -> VoiceEvent.Phrase.REPORT_NO_POSITION
                ReportGuard.Refusal.NOT_DRIVING -> VoiceEvent.Phrase.REPORT_NOT_DRIVING
            }
            is Queued -> when (failure) {
                ReportResult.Failure.ServerBroken -> VoiceEvent.Phrase.REPORT_QUEUED_SERVER
                is ReportResult.Failure.RateLimited -> VoiceEvent.Phrase.REPORT_TOO_SOON_QUEUED
                else -> VoiceEvent.Phrase.REPORT_QUEUED_OFFLINE
            }
        }

        fun spoken(lang: VoiceLanguage = VoiceLanguage.RU): String = when (this) {
            is Sent -> if (result is ReportResult.Failed) {
                result.failure.spoken(lang)
            } else {
                voicePhrase()?.let { VoiceText.phrase(it, lang) }.orEmpty()
            }
            is Refused, is Queued -> voicePhrase()?.let { VoiceText.phrase(it, lang) }.orEmpty()
        }

        fun spoken(kind: ReportKind, lang: VoiceLanguage = VoiceLanguage.RU): String =
            if (this is Sent && result is ReportResult.Created) {
                ReportWords.marked(kind, lang)
            } else {
                spoken(lang)
            }
    }

    private data class SendOutcome(
        val result: ReportResult,
        val refusal: ReportRateLimit.Refusal? = null,
    )

    private data class OwnReport(
        val id: Int,
        val atSec: Double,
    )

    private val _roadEvents = MutableStateFlow<List<RoadEvent>>(emptyList())
    val roadEvents: StateFlow<List<RoadEvent>> = _roadEvents.asStateFlow()

    private val _pendingCount = MutableStateFlow(0)
    val pendingCount: StateFlow<Int> = _pendingCount.asStateFlow()

    private val _undeliveredCount = MutableStateFlow(0)
    val undeliveredCount: StateFlow<Int> = _undeliveredCount.asStateFlow()

    /** Проверка наличия сети (подключается из `AppEnvironment`). */
    @Volatile
    var isOnlineProvider: () -> Boolean = { true }

    /** Выключатель краудсорса с пульта (`RemoteConfig.areMobileReportsEnabled`). */
    @Volatile
    var isEnabledProvider: () -> Boolean = { true }

    val isEnabled: Boolean get() = isEnabledProvider()

    /** Вызывается при погасании свежей отметки водителей по 40-минутному таймеру (без нового ответа сервера). */
    @Volatile
    var onLiveMarksFaded: (() -> Unit)? = null

    /** Вызывается, когда отметка реально принята сервером (живая или из очереди). */
    @Volatile
    var onReportSent: (() -> Unit)? = null

    /** Вызывается, когда обещанная отложенная отметка протухла или окончательно отвергнута сервером. */
    @Volatile
    var onReportsUndelivered: ((Int) -> Unit)? = null

    @Volatile
    var lastSent: ReportGuard.Sent? = null
        private set

    @Volatile
    var lastSentId: Int? = null
        private set

    private val fadeLock = Any()
    private var fadeJob: Job? = null
    @Volatile
    private var lastMobileCameras: List<Camera> = emptyList()

    private val queueMutex = Mutex()
    private var queueLoaded = false
    private val pending = mutableListOf<PendingReport>()
    private val ownReports = mutableListOf<OwnReport>()
    @Volatile
    private var queueNotBeforeSec: Double? = null
    @Volatile
    private var flushingAtSec: Double? = null
    private var isFlushing = false
    private var isReporting = false
    private var retryTimerJob: Job? = null

    /** Загружает сохранённую очередь отложенных отметок и восстанавливает таймер `too_soon`. */
    suspend fun loadQueue() {
        queueMutex.withLock {
            ensureQueueLoadedLocked()
            val notBefore = queueNotBeforeSec
            if (pending.isNotEmpty() && notBefore != null) {
                scheduleQueueRetryLocked(notBefore)
            }
        }
    }

    /** Есть ли отметки в очереди, чей срок `too_soon` уже вышел. */
    fun isQueueDue(nowSec: Double = System.currentTimeMillis() / 1000.0): Boolean =
        isEnabled && ReportQueue.isDue(_pendingCount.value, queueNotBeforeSec, nowSec)

    suspend fun acknowledgeUndelivered() {
        queueMutex.withLock {
            if (_undeliveredCount.value != 0) {
                _undeliveredCount.value = 0
                storage.set(KEY_UNDELIVERED_REPORTS, 0)
            }
        }
    }

    suspend fun poll(): Boolean {
        val okMobile = pollMobile()
        val okRoad = pollRoad()
        if (isQueueDue()) {
            scope.launch { flushPending() }
        }
        return okMobile || okRoad
    }

    fun cancelFadeTimer() {
        synchronized(fadeLock) {
            fadeJob?.cancel()
            fadeJob = null
        }
    }

    private suspend fun pollMobile(): Boolean = try {
        val etag = storage.get(Storage.Keys.ETAG_MOBILE)
        val res = api.getIfChanged("api/mobile", MobileReportsResponse.serializer(), etag)
        if (res != null) {
            res.serverEpochSec?.let { storage.recordServerDate(it) }
            res.etag?.let { storage.set(Storage.Keys.ETAG_MOBILE, it) }
            val skew = storage.serverClockSkewSec()
            val cams = res.value.reports.map { it.toCamera(skew) }
            cameraStore.setMobileCameras(cams)
            scheduleFade(cams)
        }
        true
    } catch (_: Exception) {
        false
    }

    private fun scheduleFade(cams: List<Camera>) {
        synchronized(fadeLock) {
            lastMobileCameras = cams
            fadeJob?.cancel()
            fadeJob = null
            val nowSec = System.currentTimeMillis() / 1000L
            val infos = cams.mapNotNull { it.mobileFresh }
            val nextFade = TripodFreshness.nextFade(infos, nowSec) ?: return
            val delayMs = maxOf(0L, (nextFade - nowSec) * 1000L) + FADE_TIMER_SLACK_MS
            fadeJob = scope.launch {
                delay(delayMs)
                cameraStore.liveMarksFaded()
                onLiveMarksFaded?.invoke()
                scheduleFade(lastMobileCameras)
            }
        }
    }

    private suspend fun pollRoad(): Boolean = try {
        val etag = storage.get(Storage.Keys.ETAG_ROAD)
        val res = api.getIfChanged("api/road", MobileReportsResponse.serializer(), etag)
        if (res != null) {
            res.serverEpochSec?.let { storage.recordServerDate(it) }
            res.etag?.let { storage.set(Storage.Keys.ETAG_ROAD, it) }
            val skew = storage.serverClockSkewSec()
            _roadEvents.value = res.value.reports.map { dto ->
                RoadEvent(
                    id = dto.id,
                    lat = dto.lat,
                    lon = dto.lon,
                    type = dto.type,
                    confirmed = dto.confirmed,
                    confirmers = dto.confirmers,
                    course = dto.course,
                    expiresEpochSec = if (dto.expires > 0L) dto.expires - skew else 0L,
                )
            }
        }
        true
    } catch (_: Exception) {
        false
    }

    /**
     * Единая дверь отправки отметки водителя (зеркало `MobileCameraService.quickReport`):
     * проверяет `ReportGuard`, разбирает HTTP 429 через [ReportRateLimit.refusal],
     * при `too_soon` / офлайне / 5xx ставит в очередь с исходным [touchedAtSec] (`age` сохраняется!)
     * и планирует автоматический повтор по `retry_after`.
     */
    suspend fun quickReport(
        kind: ReportKind,
        coordinate: GeoPoint?,
        speedKmh: Double,
        isTripActive: Boolean,
        placement: ReportGuard.Placement = ReportGuard.Placement.BLIND,
        fix: ReportGuard.Fix?,
        course: Double = -1.0,
        roadClassOsm: String = "",
        touchedAtSec: Double = System.currentTimeMillis() / 1000.0,
        nowSec: Double = System.currentTimeMillis() / 1000.0,
    ): QuickOutcome {
        val reserved = queueMutex.withLock {
            ensureQueueLoadedLocked()
            if (isReporting) return QuickOutcome.Refused(ReportGuard.Refusal.DUPLICATE)
            val guardRefusal = ReportGuard.check(
                kind = kind,
                coordinate = coordinate,
                speedKmh = speedKmh,
                isTripActive = isTripActive,
                placement = placement,
                fix = fix,
                lastSent = lastSent,
                nowSec = nowSec,
            )
            if (guardRefusal != null) return QuickOutcome.Refused(guardRefusal)
            if (coordinate == null) return QuickOutcome.Refused(ReportGuard.Refusal.NO_POSITION)
            isReporting = true
            true
        }
        if (!reserved || coordinate == null) return QuickOutcome.Refused(ReportGuard.Refusal.NO_POSITION)

        return try {
            if (!isEnabled) return QuickOutcome.Sent(ReportResult.Failed(ReportResult.Failure.Disabled))
            val item = PendingReport(
                kind = kind.wire,
                lat = coordinate.lat,
                lon = coordinate.lon,
                cls = roadClassOsm,
                atSec = touchedAtSec,
                course = course.takeIf { it.isFinite() && it >= 0.0 },
            )
            val outcome = sendRaw(item, live = true, nowSec = nowSec)
            val queued = queueMutex.withLock {
                handleSendOutcomeLocked(item, outcome, live = true, nowSec = nowSec)
                pending.any { it.atSec == touchedAtSec }
            }
            if (outcome.result is ReportResult.Failed && outcome.result.failure.isWorthRetrying && queued) {
                QuickOutcome.Queued(outcome.result.failure)
            } else {
                if (outcome.result is ReportResult.Created || outcome.result is ReportResult.Confirmed) {
                    onReportSent?.invoke()
                }
                QuickOutcome.Sent(outcome.result)
            }
        } finally {
            queueMutex.withLock { isReporting = false }
        }
    }

    /**
     * Дослать накопленные отметки из очереди (вызывается на возврате сети,
     * такте `SyncPlan.Job.REPORTS` и по таймеру `retry_after` после `too_soon`).
     * Исходный `item.atSec` не сдвигается — `age` всегда честный от касания.
     */
    suspend fun flushPending(nowSecProvider: () -> Double = { System.currentTimeMillis() / 1000.0 }): Boolean {
        val started = queueMutex.withLock {
            ensureQueueLoadedLocked()
            if (!isEnabled || pending.isEmpty() || !isOnlineProvider() || isFlushing) return true
            isFlushing = true
            true
        }
        if (!started) return true

        var allOk = true
        try {
            queueMutex.withLock { dropExpiredPendingLocked(nowSecProvider(), notify = true) }
            while (true) {
                val nowSec = nowSecProvider()
                val item = queueMutex.withLock {
                    if (!isEnabled || !isOnlineProvider()) return@withLock null
                    if (!ReportQueue.isDue(pending.size, queueNotBeforeSec, nowSec)) return@withLock null
                    val first = pending.firstOrNull() ?: return@withLock null
                    flushingAtSec = first.atSec
                    first
                } ?: break

                val outcome = sendRaw(item, live = false, nowSec = nowSec)
                var shouldBreak = false
                var shouldReturnFalse = false
                var deliveredNotify = false
                var shouldPoll = false
                var undeliveredNotify = 0

                queueMutex.withLock {
                    flushingAtSec = null
                    when (val res = outcome.result) {
                        is ReportResult.Failed -> {
                            val why = res.failure
                            if (why is ReportResult.Failure.RateLimited) {
                                val nextAnswers = (item.tooSoonAnswers ?: 0) + 1
                                val rescheduled = outcome.refusal != null &&
                                    noteRateLimitedLocked(item, outcome.refusal, nextAnswers, nowSec)
                                if (rescheduled) {
                                    shouldBreak = true
                                } else {
                                    undeliveredNotify = 1
                                    noteUndeliveredLocked(1)
                                    removePendingItemLocked(item)
                                }
                            } else if (why.isWorthRetrying) {
                                allOk = false
                                shouldReturnFalse = true
                            } else {
                                undeliveredNotify = 1
                                noteUndeliveredLocked(1)
                                removePendingItemLocked(item)
                            }
                        }
                        else -> {
                            clearQueueNotBeforeLocked()
                            recordDeliveredLocked(item, res, live = false)
                            shouldPoll = true
                            if (res is ReportResult.Created || res is ReportResult.Confirmed) {
                                deliveredNotify = true
                            }
                            removePendingItemLocked(item)
                        }
                    }
                }

                if (undeliveredNotify > 0) onReportsUndelivered?.invoke(undeliveredNotify)
                if (deliveredNotify) onReportSent?.invoke()
                if (shouldPoll) scope.launch { poll() }
                if (shouldReturnFalse) return false
                if (shouldBreak) break
            }
            return allOk
        } finally {
            queueMutex.withLock {
                flushingAtSec = null
                isFlushing = false
            }
        }
    }

    /**
     * Отменить отметку из очереди по моменту касания [touchedAtSec] (зеркало `cancelQueued`):
     * - если ждёт в очереди — снимает локально без сети;
     * - если досылка прямо сейчас в полёте — ждёт завершения до `REPORT_QUEUED_CANCEL_WAIT_SECONDS`;
     * - если уже ушла на сервер — отзывает по её `serverId`.
     */
    suspend fun cancelQueued(touchedAtSec: Double): ReportResult.Failure? {
        var waited = 0.0
        while (flushingAtSec == touchedAtSec && waited < AppConfig.REPORT_QUEUED_CANCEL_WAIT_SECONDS) {
            delay(200L)
            waited += 0.2
        }
        val ownId: Int? = queueMutex.withLock {
            ensureQueueLoadedLocked()
            if (flushingAtSec != touchedAtSec && pending.any { it.atSec == touchedAtSec }) {
                pending.removeAll { it.atSec == touchedAtSec }
                persistPendingLocked()
                if (pending.isEmpty()) clearQueueNotBeforeLocked()
                if (lastSent?.atSec == touchedAtSec) lastSent = null
                return null
            }
            ownReports.lastOrNull { it.atSec == touchedAtSec }?.id
        }
        return if (ownId != null) cancelReportDetailed(ownId) else ReportResult.Failure.TooLate
    }

    /** Серверный id последней своей отметки, если окно отзыва (10 мин) ещё открыто. */
    fun cancellableReportId(nowSec: Double = System.currentTimeMillis() / 1000.0): Int? {
        val id = lastSentId ?: return null
        val sent = lastSent ?: return null
        if ((nowSec - sent.atSec) > AppConfig.REPORT_CANCEL_WINDOW_SECONDS) return null
        return id
    }

    /** Отзыв своей отметки на сервере с точной причиной ошибки (`null` — успех). */
    suspend fun cancelReportDetailed(id: Int): ReportResult.Failure? {
        if (!isEnabled) return ReportResult.Failure.Disabled
        return try {
            val device = storage.anonymousId(Storage.AnonScope.MOBILE)
            val body = buildJsonObject {
                put("id", id)
                put("device", device)
            }.toString()
            val raw = api.postRaw("api/report/cancel", body)
            if (raw.statusCode !in 200..299) return failureForStatus(raw.statusCode, raw.bytes)
            queueMutex.withLock {
                ownReports.removeAll { it.id == id }
                if (lastSentId == id) {
                    lastSentId = null
                    lastSent = null
                }
            }
            scope.launch { poll() }
            null
        } catch (_: Exception) {
            ReportResult.Failure.Offline
        }
    }

    /**
     * Прямая отправка отметки (обратная совместимость для вызовов с карты/прицела).
     * При 429 `too_soon` или отсутствии сети (если `amendId == null`) также ставит в очередь с `retry_after`.
     */
    suspend fun submitReport(
        lat: Double,
        lon: Double,
        type: String,
        courseDeg: Double? = null,
        roadClassOsm: String? = null,
        amendId: Int? = null,
    ): ReportSubmitResponse? {
        if (!isEnabled) return null
        if (amendId != null) {
            return try {
                val device = storage.anonymousId(Storage.AnonScope.MOBILE)
                val body = buildJsonObject {
                    put("lat", lat)
                    put("lon", lon)
                    put("device", device)
                    put("type", type)
                    if (courseDeg != null && courseDeg >= 0.0) put("course", courseDeg)
                    if (!roadClassOsm.isNullOrEmpty()) put("cls", roadClassOsm)
                    put("amend_id", amendId)
                }.toString()
                api.postJson("api/report", body, ReportSubmitResponse.serializer())
            } catch (_: Exception) {
                null
            }
        }
        val nowSec = System.currentTimeMillis() / 1000.0
        val item = PendingReport(
            kind = type,
            lat = lat,
            lon = lon,
            cls = roadClassOsm.orEmpty(),
            atSec = nowSec,
            course = courseDeg?.takeIf { it.isFinite() && it >= 0.0 },
        )
        val outcome = sendRaw(item, live = true, nowSec = nowSec)
        queueMutex.withLock {
            ensureQueueLoadedLocked()
            handleSendOutcomeLocked(item, outcome, live = true, nowSec = nowSec)
        }
        return when (val r = outcome.result) {
            is ReportResult.Created -> ReportSubmitResponse(id = r.id)
            is ReportResult.Confirmed -> ReportSubmitResponse(id = r.id, merged = true)
            is ReportResult.Amended -> ReportSubmitResponse(id = r.id, amended = true)
            is ReportResult.Mine -> ReportSubmitResponse(id = r.id, own = true)
            is ReportResult.Failed -> null
        }
    }

    suspend fun cancelReport(id: Int): Boolean = cancelReportDetailed(id) == null

    private suspend fun sendRaw(item: PendingReport, live: Boolean, nowSec: Double): SendOutcome {
        return try {
            val device = storage.anonymousId(Storage.AnonScope.MOBILE)
            val age = nowSec - item.atSec
            val body = buildJsonObject {
                put("lat", item.lat)
                put("lon", item.lon)
                put("device", device)
                put("type", item.kind)
                put("fresh", true)
                if (age >= (if (live) 30.0 else 1.0)) put("age", age.toInt())
                if (item.cls.isNotEmpty()) put("cls", item.cls)
                item.course?.takeIf { it.isFinite() && it >= 0.0 }?.let {
                    put("course", round(it * 10.0) / 10.0)
                }
            }.toString()
            val raw = api.postRaw("api/report", body)
            if (raw.statusCode == 429) {
                val refusal = ReportRateLimit.refusal(raw.bytes)
                return SendOutcome(
                    result = ReportResult.Failed(ReportResult.Failure.RateLimited(refusal.reason)),
                    refusal = refusal,
                )
            }
            if (raw.statusCode !in 200..299) {
                return SendOutcome(ReportResult.Failed(failureForStatus(raw.statusCode, raw.bytes)))
            }
            val resp = try {
                api.json.decodeFromString(ReportSubmitResponse.serializer(), raw.bytes.toString(Charsets.UTF_8))
            } catch (_: Exception) {
                return SendOutcome(ReportResult.Failed(ReportResult.Failure.BadAnswer))
            }
            val result = when {
                resp.amended -> ReportResult.Amended(resp.id)
                resp.own -> ReportResult.Mine(resp.id)
                resp.merged -> ReportResult.Confirmed(resp.id)
                else -> ReportResult.Created(resp.id)
            }
            SendOutcome(result)
        } catch (_: Exception) {
            SendOutcome(ReportResult.Failed(ReportResult.Failure.Offline))
        }
    }

    private suspend fun handleSendOutcomeLocked(
        item: PendingReport,
        outcome: SendOutcome,
        live: Boolean,
        nowSec: Double,
    ) {
        when (val res = outcome.result) {
            is ReportResult.Failed -> {
                if (live && res.failure.isWorthRetrying && ReportQueue.split(listOf(item), nowSec).expired.isEmpty()) {
                    val updated = ReportQueue.enqueued(item, pending)
                    pending.clear()
                    pending.addAll(updated)
                    if (outcome.refusal != null) {
                        noteRateLimitedLocked(item, outcome.refusal, answers = 1, nowSec = nowSec)
                    } else {
                        persistPendingLocked()
                    }
                }
            }
            else -> {
                recordDeliveredLocked(item, res, live = live)
                scope.launch { poll() }
            }
        }
    }

    private fun recordDeliveredLocked(item: PendingReport, result: ReportResult, live: Boolean) {
        val kind = ReportKind.fromWire(item.kind) ?: ReportKind.RADAR
        val id = result.serverId ?: return
        val delivered = ReportGuard.Sent(
            kind = kind,
            latitude = item.lat,
            longitude = item.lon,
            atSec = item.atSec,
            serverId = id,
        )
        lastSent = ReportGuard.lastAfterDelivery(lastSent, delivered, isLive = live)
        if (live) lastSentId = id
        if (result is ReportResult.Created && ownReports.none { it.id == id }) {
            ownReports.add(OwnReport(id = id, atSec = item.atSec))
            if (ownReports.size > MAX_OWN_REPORTS) ownReports.removeAt(0)
        }
    }

    private suspend fun noteRateLimitedLocked(
        item: PendingReport,
        refusal: ReportRateLimit.Refusal,
        answers: Int,
        nowSec: Double,
    ): Boolean {
        val retryAt = ReportRateLimit.retryAt(refusal, answers = answers, nowSec = nowSec) ?: return false
        val index = pending.indexOfFirst { it.atSec == item.atSec && it.kind == item.kind }
        if (index < 0) return false
        pending[index] = pending[index].copy(tooSoonAnswers = answers)
        queueNotBeforeSec = retryAt
        persistPendingLocked()
        storage.set(KEY_REPORT_QUEUE_NOT_BEFORE, retryAt)
        scheduleQueueRetryLocked(retryAt)
        return true
    }

    private suspend fun dropExpiredPendingLocked(nowSec: Double, notify: Boolean) {
        val split = ReportQueue.split(pending, nowSec)
        if (split.expired.isEmpty()) return
        pending.clear()
        pending.addAll(split.send)
        persistPendingLocked()
        if (pending.isEmpty()) clearQueueNotBeforeLocked()
        noteUndeliveredLocked(split.expired.size)
        if (notify) {
            val count = split.expired.size
            scope.launch { onReportsUndelivered?.invoke(count) }
        }
    }

    private suspend fun removePendingItemLocked(item: PendingReport) {
        val idx = pending.indexOfFirst { it.atSec == item.atSec && it.kind == item.kind }
        if (idx >= 0) pending.removeAt(idx)
        persistPendingLocked()
        if (pending.isEmpty()) clearQueueNotBeforeLocked()
    }

    private suspend fun clearQueueNotBeforeLocked() {
        queueNotBeforeSec = null
        retryTimerJob?.cancel()
        retryTimerJob = null
        storage.remove(KEY_REPORT_QUEUE_NOT_BEFORE)
    }

    private fun scheduleQueueRetryLocked(retryAtSec: Double) {
        retryTimerJob?.cancel()
        val delayMs = max(1_000L, ((retryAtSec - System.currentTimeMillis() / 1000.0) * 1000.0).toLong() + 250L)
        retryTimerJob = scope.launch {
            delay(delayMs)
            flushPending()
        }
    }

    private suspend fun noteUndeliveredLocked(count: Int) {
        val next = _undeliveredCount.value + count
        _undeliveredCount.value = next
        storage.set(KEY_UNDELIVERED_REPORTS, next)
    }

    private suspend fun ensureQueueLoadedLocked() {
        if (queueLoaded) return
        queueLoaded = true
        val raw = storage.get(KEY_PENDING_REPORTS)
        if (!raw.isNullOrBlank()) {
            val decoded = runCatching {
                api.json.decodeFromString(ListSerializer(PendingReport.serializer()), raw)
            }.getOrDefault(emptyList())
            pending.clear()
            pending.addAll(decoded)
        }
        queueNotBeforeSec = storage.get(KEY_REPORT_QUEUE_NOT_BEFORE)
        _pendingCount.value = pending.size
        _undeliveredCount.value = storage.getOrDefault(KEY_UNDELIVERED_REPORTS, 0)
    }

    private suspend fun persistPendingLocked() {
        _pendingCount.value = pending.size
        val encoded = api.json.encodeToString(ListSerializer(PendingReport.serializer()), pending)
        storage.set(KEY_PENDING_REPORTS, encoded)
    }

    private fun failureForStatus(code: Int, body: ByteArray): ReportResult.Failure = when (code) {
        429 -> ReportResult.Failure.RateLimited(ReportRateLimit.refusal(body).reason)
        401, 403 -> ReportResult.Failure.Refused
        409 -> ReportResult.Failure.TooLate
        in 500..599 -> ReportResult.Failure.ServerBroken
        else -> ReportResult.Failure.BadAnswer
    }

    suspend fun vote(id: Int, value: Int, kind: String = "pass", courseDeg: Double? = null): VoteResponse? = try {
        val device = storage.anonymousId(Storage.AnonScope.MOBILE)
        val body = buildJsonObject {
            put("id", id)
            put("device", device)
            put("value", value)
            put("kind", kind)
            if (courseDeg != null && courseDeg >= 0.0) put("course", courseDeg)
        }.toString()
        api.postJson("api/vote", body, VoteResponse.serializer())
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val FADE_TIMER_SLACK_MS = 500L
        private const val MAX_OWN_REPORTS = 200
        private val KEY_PENDING_REPORTS = stringPreferencesKey("pending_reports")
        private val KEY_REPORT_QUEUE_NOT_BEFORE = doublePreferencesKey("report_queue_not_before")
        private val KEY_UNDELIVERED_REPORTS = intPreferencesKey("undelivered_reports")
    }
}

/** АГНКС / Метан (`/api/cng`). */
class CngService(
    private val storage: Storage,
    private val api: ApiClient,
) {
    private val _stations = MutableStateFlow<List<CngStationDto>>(emptyList())
    val stations: StateFlow<List<CngStationDto>> = _stations.asStateFlow()

    suspend fun poll(): Boolean = try {
        val etag = storage.get(Storage.Keys.ETAG_CNG)
        val res = api.getIfChanged("api/cng", CngStationsResponse.serializer(), etag)
        if (res != null) {
            res.etag?.let { storage.set(Storage.Keys.ETAG_CNG, it) }
            _stations.value = res.value.stations
        }
        true
    } catch (_: Exception) {
        false
    }

    suspend fun reportStatus(lat: Double, lon: Double, kind: String): Boolean {
        val device = storage.anonymousId(Storage.AnonScope.MOBILE)
        val body = buildJsonObject {
            put("lat", lat)
            put("lon", lon)
            put("kind", kind)
            put("device", device)
        }.toString()
        return api.postOutcome("api/cng", body) == ApiClient.PostOutcome.ACCEPTED
    }
}

/** Живые пробки (`traffic/now2.json` с фолбэком на `traffic/now.json`) и анонимные трек-пробы (`POST /api/traffic`). */
class TrafficService(
    private val storage: Storage,
    private val api: ApiClient,
) {
    private val _snapshot = MutableStateFlow<TrafficSnapshot?>(null)
    val snapshot: StateFlow<TrafficSnapshot?> = _snapshot.asStateFlow()

    /**
     * Живые рёбра пробок для раскраски линии маршрута (`level >= 2`, без обычного/профильного трафика).
     * Устаревший снимок старше [AppConfig.TRAFFIC_STALE_SECONDS] не используется.
     */
    fun liveEdgesForRoute(nowEpochSec: Long = System.currentTimeMillis() / 1000L): List<TrafficEdge> {
        val snap = _snapshot.value ?: return emptyList()
        if (snap.generatedEpochSec > 0L && (nowEpochSec - snap.generatedEpochSec) > AppConfig.TRAFFIC_STALE_SECONDS) {
            return emptyList()
        }
        return snap.edges.filter { it.level >= 2 }
    }

    suspend fun refresh(): Boolean = withContext(Dispatchers.IO) {
        try {
            val etag = storage.get(Storage.Keys.ETAG_TRAFFIC)
            val res = try {
                api.getRawIfChanged("traffic/now2.json", etag)
            } catch (e: ApiClient.HttpStatusException) {
                if (e.statusCode == 404) api.getRawIfChanged("traffic/now.json", etag) else throw e
            }
            if (res != null) {
                res.etag?.let { storage.set(Storage.Keys.ETAG_TRAFFIC, it) }
                decodeTraffic(res.bytes)?.let { _snapshot.value = it }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Отправка анонимных кусков трека БЕЗ device ID (`POST api/traffic`). */
    suspend fun sendProbes(pieces: List<List<DoubleArray>>): Boolean {
        if (pieces.isEmpty()) return true
        val body = buildJsonObject {
            put("v", 1)
            put(
                "pieces",
                buildJsonArray {
                    for (piece in pieces.take(12)) {
                        add(
                            buildJsonObject {
                                put(
                                    "p",
                                    buildJsonArray {
                                        for (pt in piece.take(120)) {
                                            add(
                                                buildJsonArray {
                                                    add(JsonPrimitive(pt[0]))
                                                    add(JsonPrimitive(pt[1]))
                                                    add(JsonPrimitive(pt[2].toInt()))
                                                    add(JsonPrimitive(pt[3].toInt()))
                                                },
                                            )
                                        }
                                    },
                                )
                            },
                        )
                    }
                },
            )
        }.toString()
        return api.postOutcome("api/traffic", body) == ApiClient.PostOutcome.ACCEPTED
    }

    companion object {
        fun decodeTraffic(bytes: ByteArray): TrafficSnapshot? {
            val root = try {
                Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: return null
            val gen = (root["generated"] as? JsonPrimitive)?.longOrNull ?: 0L
            val v = (root["v"] as? JsonPrimitive)?.intOrNull ?: 1
            val edges = ArrayList<TrafficEdge>()
            if (v == 2) {
                val chains = root["chains"] as? JsonArray ?: return null
                for (el in chains) {
                    val c = el as? JsonArray ?: continue
                    if (c.size < 7) continue
                    var lat = (c[0] as? JsonPrimitive)?.intOrNull ?: continue
                    var lon = (c[1] as? JsonPrimitive)?.intOrNull ?: continue
                    var i = 2
                    while (i + 4 < c.size) {
                        val dLat = (c[i] as? JsonPrimitive)?.intOrNull ?: break
                        val dLon = (c[i + 1] as? JsonPrimitive)?.intOrNull ?: break
                        val level = (c[i + 2] as? JsonPrimitive)?.intOrNull ?: break
                        val kmh = (c[i + 3] as? JsonPrimitive)?.doubleOrNull ?: break
                        val model = (c[i + 4] as? JsonPrimitive)?.doubleOrNull ?: break
                        val nLat = lat + dLat
                        val nLon = lon + dLon
                        edges.add(TrafficEdge(lat / 1e5, lon / 1e5, nLat / 1e5, nLon / 1e5, level, kmh, model))
                        lat = nLat
                        lon = nLon
                        i += 5
                    }
                }
            } else {
                val rawEdges = root["edges"] as? JsonArray ?: return null
                for (el in rawEdges) {
                    val e = el as? JsonArray ?: continue
                    if (e.size < 7) continue
                    val lat1 = (e[0] as? JsonPrimitive)?.doubleOrNull ?: continue
                    val lon1 = (e[1] as? JsonPrimitive)?.doubleOrNull ?: continue
                    val lat2 = (e[2] as? JsonPrimitive)?.doubleOrNull ?: continue
                    val lon2 = (e[3] as? JsonPrimitive)?.doubleOrNull ?: continue
                    val level = (e[4] as? JsonPrimitive)?.intOrNull ?: continue
                    val kmh = (e[5] as? JsonPrimitive)?.doubleOrNull ?: continue
                    val model = (e[6] as? JsonPrimitive)?.doubleOrNull ?: continue
                    edges.add(TrafficEdge(lat1, lon1, lat2, lon2, level, kmh, model))
                }
            }
            return TrafficSnapshot(gen, edges)
        }
    }
}

/** Погода на перевалах (`weather/roads.json`) и погода дня (`weather/today.json`). */
class WeatherService(
    private val storage: Storage,
    private val api: ApiClient,
) {
    private val _roadWeather = MutableStateFlow<RoadWeatherFeed?>(null)
    val roadWeather: StateFlow<RoadWeatherFeed?> = _roadWeather.asStateFlow()

    private val _weatherToday = MutableStateFlow<WeatherTodayFeed?>(null)
    val weatherToday: StateFlow<WeatherTodayFeed?> = _weatherToday.asStateFlow()

    suspend fun refreshRoadWeather(): Boolean = try {
        val etag = storage.get(Storage.Keys.ETAG_ROAD_WEATHER)
        val res = api.getIfChanged("weather/roads.json", RoadWeatherFeed.serializer(), etag)
        if (res != null) {
            res.etag?.let { storage.set(Storage.Keys.ETAG_ROAD_WEATHER, it) }
            _roadWeather.value = res.value
        }
        true
    } catch (_: Exception) {
        false
    }

    suspend fun refreshWeatherToday(): Boolean = try {
        val etag = storage.get(Storage.Keys.ETAG_WEATHER_TODAY)
        val res = api.getIfChanged("weather/today.json", WeatherTodayFeed.serializer(), etag)
        if (res != null) {
            res.etag?.let { storage.set(Storage.Keys.ETAG_WEATHER_TODAY, it) }
            _weatherToday.value = res.value
        }
        true
    } catch (_: Exception) {
        false
    }
}

/** Подписанные очаги треног (`hotspots.json`). */
class HotspotService(
    context: Context,
    private val storage: Storage,
    private val api: ApiClient,
) {
    private val cacheFile = File(context.applicationContext.noBackupFilesDir, "hotspots_envelope.json")
    private val _spots = MutableStateFlow<List<TripodHotspot>>(emptyList())
    val spots: StateFlow<List<TripodHotspot>> = _spots.asStateFlow()

    suspend fun loadCached() = withContext(Dispatchers.IO) {
        val bytes = JsonFile.readBytesOrNull(cacheFile) ?: return@withContext
        SignedPayloadVerifier.verifiedOrNull(bytes, TripodHotspotsFile.serializer())?.let {
            _spots.value = it.spots
        }
    }

    suspend fun refreshIfDue(): Boolean = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis() / 1000L
        val last = storage.get(Storage.Keys.HOTSPOTS_LAST_CHECK) ?: 0L
        if (now - last < 7 * 86_400L && _spots.value.isNotEmpty()) return@withContext true
        try {
            val bytes = api.getBytes(AppConfig.HOTSPOTS_PATH)
            val parsed = SignedPayloadVerifier.verifiedOrNull(bytes, TripodHotspotsFile.serializer()) ?: return@withContext false
            JsonFile.writeAtomic(cacheFile, bytes)
            storage.set(Storage.Keys.HOTSPOTS_LAST_CHECK, now)
            _spots.value = parsed.spots
            true
        } catch (_: Exception) {
            false
        }
    }
}

/** Подписанные лимиты скорости (`speed_limits_index.json` + SHA-256 файла + храповик). */
class SpeedLimitSyncService(
    context: Context,
    private val storage: Storage,
    private val api: ApiClient,
) {
    private val appContext = context.applicationContext
    private val dir: File by lazy {
        File(appContext.noBackupFilesDir, "SpeedLimits").apply { mkdirs() }
    }
    private val indexFile: File by lazy { File(dir, "speed_limits_index.json") }
    private val dataFile: File by lazy { File(dir, "speed_limits.json") }

    private val _limitIndex = MutableStateFlow<LimitIndex?>(null)
    val limitIndex: StateFlow<LimitIndex?> = _limitIndex.asStateFlow()

    suspend fun loadCached() = withContext(Dispatchers.IO) {
        val idxBytes = JsonFile.readBytesOrNull(indexFile) ?: return@withContext
        val manifest = SignedPayloadVerifier.verifiedOrNull(idxBytes, LimitsManifest.serializer()) ?: return@withContext
        if (manifest.schemaProblem() != null) return@withContext
        val fileSpec = manifest.preferredFile() ?: return@withContext
        val dataBytes = JsonFile.readBytesOrNull(dataFile) ?: return@withContext
        if (dataBytes.size != fileSpec.bytes || OtaSignature.sha256Hex(dataBytes) != fileSpec.sha256) return@withContext
        storage.set(Storage.Keys.SPEED_LIMITS_SIGNED_SEEN, true)
        LimitIndex.build(dataBytes)?.let { _limitIndex.value = it }
    }

    suspend fun refreshIfDue(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis() / 1000L
        val last = storage.get(Storage.Keys.SPEED_LIMITS_LAST_CHECK) ?: 0L
        if (!force && _limitIndex.value != null && now - last < 7 * 86_400L) return@withContext true

        val idxBytes = try {
            api.withTimeouts(30, 60).getBytes(AppConfig.SPEED_LIMITS_INDEX_PATH)
        } catch (_: Exception) {
            null
        }
        val state = when {
            idxBytes == null -> LimitsTrust.IndexState.Absent
            else -> {
                val manifest = SignedPayloadVerifier.verifiedOrNull(idxBytes, LimitsManifest.serializer())
                when {
                    manifest == null -> LimitsTrust.IndexState.Invalid("signature")
                    manifest.schemaProblem() != null -> LimitsTrust.IndexState.Invalid(manifest.schemaProblem()!!)
                    else -> LimitsTrust.IndexState.Valid(manifest)
                }
            }
        }
        val ratchet = storage.getOrDefault(Storage.Keys.SPEED_LIMITS_SIGNED_SEEN, false)
        val lastVer = storage.get(Storage.Keys.SPEED_LIMITS_SIGNED_VERSION)
        when (val decision = LimitsTrust.decide(state, ratchet, lastVer)) {
            is LimitsTrust.Decision.UseSigned -> {
                val manifest = decision.manifest
                val fileSpec = manifest.preferredFile() ?: return@withContext false
                storage.set(Storage.Keys.SPEED_LIMITS_SIGNED_SEEN, true)
                val existing = JsonFile.readBytesOrNull(dataFile)
                val dataBytes = if (existing != null && existing.size == fileSpec.bytes && OtaSignature.sha256Hex(existing) == fileSpec.sha256) {
                    existing
                } else {
                    try {
                        api.withTimeouts(60, 120).getBytes(fileSpec.name)
                    } catch (_: Exception) {
                        return@withContext false
                    }
                }
                if (dataBytes.size != fileSpec.bytes || OtaSignature.sha256Hex(dataBytes) != fileSpec.sha256) {
                    return@withContext false
                }
                val built = LimitIndex.build(dataBytes) ?: return@withContext false
                JsonFile.writeAtomic(dataFile, dataBytes)
                JsonFile.writeAtomic(indexFile, idxBytes!!)
                storage.set(Storage.Keys.SPEED_LIMITS_SIGNED_VERSION, maxOf(manifest.version, lastVer ?: 0L))
                storage.set(Storage.Keys.SPEED_LIMITS_LAST_CHECK, now)
                _limitIndex.value = built
                true
            }
            LimitsTrust.Decision.UseLegacy, LimitsTrust.Decision.KeepVerified -> false
        }
    }
}

/** Подписанный слой полос (`lanes/lanes_index.json`). */
class LaneOverlaySyncService(
    context: Context,
    private val storage: Storage,
    private val api: ApiClient,
) {
    private val appContext = context.applicationContext
    private val dir: File by lazy {
        File(appContext.noBackupFilesDir, "Lanes").apply { mkdirs() }
    }
    private val indexFile: File by lazy { File(dir, "lanes_index.json") }

    private val _overlay = MutableStateFlow<LaneOverlay?>(null)
    val overlay: StateFlow<LaneOverlay?> = _overlay.asStateFlow()

    suspend fun loadCached() = withContext(Dispatchers.IO) {
        val idxBytes = JsonFile.readBytesOrNull(indexFile) ?: return@withContext
        val manifest = SignedPayloadVerifier.verifiedOrNull(idxBytes, LanesManifest.serializer()) ?: return@withContext
        val fileSpec = manifest.usableFile ?: return@withContext
        val dataBytes = JsonFile.readBytesOrNull(File(dir, fileSpec.name)) ?: return@withContext
        if (dataBytes.size != fileSpec.bytes || OtaSignature.sha256Hex(dataBytes) != fileSpec.sha256) return@withContext
        val decoded = LaneOverlay.decode(dataBytes)
        if (decoded is LaneOverlay.DecodeResult.Success) _overlay.value = decoded.overlay
    }

    suspend fun refreshIfDue(): Boolean = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis() / 1000L
        val last = storage.get(Storage.Keys.LANE_OVERLAY_LAST_CHECK) ?: 0L
        if (_overlay.value != null && now - last < 7 * 86_400L) return@withContext true
        try {
            val idxBytes = api.getBytes(AppConfig.LANES_INDEX_PATH)
            val manifest = SignedPayloadVerifier.verifiedOrNull(idxBytes, LanesManifest.serializer()) ?: return@withContext false
            val curVer = storage.get(Storage.Keys.LANE_OVERLAY_VERSION) ?: 0L
            if (manifest.version < curVer) return@withContext false
            val fileSpec = manifest.usableFile ?: return@withContext false
            val dataBytes = api.getBytes("lanes/${fileSpec.name}")
            if (dataBytes.size != fileSpec.bytes || OtaSignature.sha256Hex(dataBytes) != fileSpec.sha256) return@withContext false
            val decoded = LaneOverlay.decode(dataBytes)
            if (decoded !is LaneOverlay.DecodeResult.Success) return@withContext false
            JsonFile.writeAtomic(File(dir, fileSpec.name), dataBytes)
            JsonFile.writeAtomic(indexFile, idxBytes)
            storage.set(Storage.Keys.LANE_OVERLAY_VERSION, manifest.version)
            storage.set(Storage.Keys.LANE_OVERLAY_LAST_CHECK, now)
            _overlay.value = decoded.overlay
            true
        } catch (_: Exception) {
            false
        }
    }
}

/** Подписанный граф оффлайн-маршрутов + ALT-ориентиры (`routes/route_graph_index.json`). */
class OfflineRouteSyncService(
    context: Context,
    private val storage: Storage,
    private val api: ApiClient,
) {
    private val appContext = context.applicationContext
    private val dir: File by lazy {
        File(appContext.noBackupFilesDir, "OfflineRoute").apply { mkdirs() }
    }
    private val indexFile: File by lazy { File(dir, "route_graph_index.json") }

    private val _graph = MutableStateFlow<OfflineRouteGraph?>(null)
    val graph: StateFlow<OfflineRouteGraph?> = _graph.asStateFlow()

    suspend fun loadCached() = withContext(Dispatchers.IO) {
        val idxBytes = JsonFile.readBytesOrNull(indexFile) ?: return@withContext
        val manifest = SignedPayloadVerifier.verifiedOrNull(idxBytes, RouteGraphManifest.serializer()) ?: return@withContext
        val gSpec = manifest.graphFile ?: return@withContext
        val gBytes = JsonFile.readBytesOrNull(File(dir, gSpec.name.substringAfterLast('/'))) ?: return@withContext
        if (gBytes.size != gSpec.bytes || OtaSignature.sha256Hex(gBytes) != gSpec.sha256) return@withContext
        val lines = RoadTiles.decodeTile(gBytes) ?: return@withContext
        val built = OfflineRouteGraph.build(lines)

        manifest.landmarksFile?.let { lmSpec ->
            val lmBytes = JsonFile.readBytesOrNull(File(dir, lmSpec.name.substringAfterLast('/')))
            if (lmBytes != null && lmBytes.size == lmSpec.bytes && OtaSignature.sha256Hex(lmBytes) == lmSpec.sha256) {
                val dec = OfflineLandmarks.decode(lmBytes, built)
                if (dec is OfflineLandmarks.DecodeResult.Success) built.landmarks = dec.landmarks
            }
        }
        _graph.value = built
    }

    suspend fun refreshIfDue(): Boolean = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis() / 1000L
        val last = storage.get(Storage.Keys.ROUTE_GRAPH_LAST_CHECK) ?: 0L
        if (_graph.value != null && now - last < 7 * 86_400L) return@withContext true
        try {
            val idxBytes = api.getBytes(AppConfig.ROUTE_GRAPH_INDEX_PATH)
            val manifest = SignedPayloadVerifier.verifiedOrNull(idxBytes, RouteGraphManifest.serializer()) ?: return@withContext false
            val curVer = storage.get(Storage.Keys.ROUTE_GRAPH_VERSION) ?: 0L
            if (manifest.version < curVer) return@withContext false
            val gSpec = manifest.graphFile ?: return@withContext false
            val gBytes = api.withTimeouts(60, 180).getBytes(gSpec.name)
            if (gBytes.size != gSpec.bytes || OtaSignature.sha256Hex(gBytes) != gSpec.sha256) return@withContext false
            val lines = RoadTiles.decodeTile(gBytes) ?: return@withContext false
            val built = OfflineRouteGraph.build(lines)
            JsonFile.writeAtomic(File(dir, gSpec.name.substringAfterLast('/')), gBytes)

            manifest.landmarksFile?.let { lmSpec ->
                val lmBytes = runCatching { api.withTimeouts(60, 180).getBytes(lmSpec.name) }.getOrNull()
                if (lmBytes != null && lmBytes.size == lmSpec.bytes && OtaSignature.sha256Hex(lmBytes) == lmSpec.sha256) {
                    val dec = OfflineLandmarks.decode(lmBytes, built)
                    if (dec is OfflineLandmarks.DecodeResult.Success) {
                        built.landmarks = dec.landmarks
                        JsonFile.writeAtomic(File(dir, lmSpec.name.substringAfterLast('/')), lmBytes)
                    }
                }
            }
            JsonFile.writeAtomic(indexFile, idxBytes)
            storage.set(Storage.Keys.ROUTE_GRAPH_VERSION, manifest.version)
            storage.set(Storage.Keys.ROUTE_GRAPH_LAST_CHECK, now)
            _graph.value = built
            true
        } catch (_: Exception) {
            false
        }
    }
}

/** Оффлайн-книги поиска (`_a`, `_u`, `_v`, `search_country` из подписанного `roads_index_v2.json`). */
class SearchIndexStore(
    context: Context,
    private val api: ApiClient,
) {
    private val appContext = context.applicationContext
    private val dir: File by lazy {
        File(appContext.noBackupFilesDir, "SearchBooks").apply { mkdirs() }
    }
    private val indexFile: File by lazy { File(dir, "roads_index_v2.json") }

    private var roadsIndex: RoadTilesIndex? = null
    private var loadedCell: String? = null
    private var countryBook: VenueBook? = null

    private val _searchIndex = MutableStateFlow<SearchIndex?>(null)
    val searchIndex: StateFlow<SearchIndex?> = _searchIndex.asStateFlow()

    suspend fun ensureIndexFor(point: GeoPoint) = withContext(Dispatchers.IO) {
        val idx = loadOrFetchRoadsIndex() ?: return@withContext
        val aKey = AddressBook.key(point)
        if (loadedCell == aKey && _searchIndex.value != null) return@withContext

        val uKey = AddressBook.streetsKey(point)
        val vKey = VenueBook.key(point)

        val aBytes = fetchVerifiedTile(idx, aKey)
        val uBytes = fetchVerifiedTile(idx, uKey)
        val vBytes = fetchVerifiedTile(idx, vKey)
        val countryBytes = if (countryBook == null) fetchVerifiedTile(idx, VenueBook.COUNTRY_KEY) else null

        var book = aBytes?.let { AddressBook.decode(it) }
        val extras = uBytes?.let { AddressBook.decodeExtras(it) }
        if (book != null && !extras.isNullOrEmpty()) book = book.adding(extras)

        if (countryBytes != null) countryBook = VenueBook.decode(countryBytes)
        val venues = (vBytes?.let { VenueBook.decode(it) } ?: VenueBook.create(emptyList()))
            .addingCountry(countryBook, vKey)

        if (book != null || venues.venues.isNotEmpty()) {
            _searchIndex.value = SearchIndex(book, venues)
            loadedCell = aKey
        }
    }

    private suspend fun loadOrFetchRoadsIndex(): RoadTilesIndex? {
        roadsIndex?.let { return it }
        JsonFile.readBytesOrNull(indexFile)?.let { bytes ->
            SignedPayloadVerifier.verifiedOrNull(bytes, RoadTilesIndex.serializer())?.let {
                roadsIndex = it
                return it
            }
        }
        return try {
            val bytes = api.getBytes(AppConfig.ROADS_INDEX_V2_PATH)
            val parsed = SignedPayloadVerifier.verifiedOrNull(bytes, RoadTilesIndex.serializer()) ?: return null
            JsonFile.writeAtomic(indexFile, bytes)
            roadsIndex = parsed
            parsed
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun fetchVerifiedTile(index: RoadTilesIndex, key: String): ByteArray? {
        val meta = index.tiles[key] ?: return null
        val fileName = RoadTiles.fileName(key, index.version)
        val disk = File(dir, fileName)
        JsonFile.readBytesOrNull(disk)?.let { bytes ->
            if (bytes.size == meta.bytes && OtaSignature.sha256Hex(bytes) == meta.sha256) return bytes
        }
        return try {
            val bytes = api.getBytes("roads/$fileName")
            if (bytes.size != meta.bytes || OtaSignature.sha256Hex(bytes) != meta.sha256) return null
            JsonFile.writeAtomic(disk, bytes)
            bytes
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Онлайн-допоиск мест через наш VPS (`GET api/search`, ADR-3).
     * Работает на любых Android-устройствах (включая Huawei/без Google Play Services).
     */
    @kotlinx.serialization.Serializable
    data class OnlineSearchHit(
        val title: String,
        val kind: Int = 0,
        val lat: Double,
        val lon: Double,
        @kotlinx.serialization.SerialName("dist_m") val distMeters: Int? = null,
    )

    @kotlinx.serialization.Serializable
    private data class OnlineSearchResponse(
        val results: List<OnlineSearchHit> = emptyList(),
    )

    suspend fun searchOnline(
        query: String,
        near: GeoPoint? = null,
        limit: Int = 8,
    ): List<OnlineSearchHit> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@withContext emptyList()
        val encQ = java.net.URLEncoder.encode(trimmed, "UTF-8")
        val coords = if (near != null) "&lat=${near.lat}&lon=${near.lon}" else ""
        try {
            api.get(
                "api/search?q=$encQ$coords&limit=${limit.coerceIn(1, 15)}",
                OnlineSearchResponse.serializer(),
            ).results
        } catch (_: Exception) {
            emptyList()
        }
    }
}

/** Оффлайн-регионы PMTiles (`regions.json` + потоковая SHA-256 проверка). */
class OfflineRegionService(
    context: Context,
    private val api: ApiClient,
) {
    private val appContext = context.applicationContext
    private val dir: File by lazy {
        File(appContext.noBackupFilesDir, "OfflineMaps").apply { mkdirs() }
    }
    private val catalogFile: File by lazy { File(dir, "regions_envelope.json") }

    private val _catalog = MutableStateFlow<RegionCatalog?>(null)
    val catalog: StateFlow<RegionCatalog?> = _catalog.asStateFlow()

    private val _downloadProgress = MutableStateFlow<Map<String, Double>>(emptyMap())
    val downloadProgress: StateFlow<Map<String, Double>> = _downloadProgress.asStateFlow()

    private val _downloadedRegionIds = MutableStateFlow<Set<String>>(emptySet())
    val downloadedRegionIds: StateFlow<Set<String>> = _downloadedRegionIds.asStateFlow()

    @Volatile
    private var downloadedFilesCache: Map<String, Pair<File, File?>> = emptyMap()

    private fun refreshDownloadedIds(catalog: RegionCatalog? = _catalog.value) {
        val cat = catalog ?: run {
            downloadedFilesCache = emptyMap()
            _downloadedRegionIds.value = emptySet()
            return
        }
        val ver = cat.version
        val downloaded = HashSet<String>(cat.regions.size)
        val filesMap = LinkedHashMap<String, Pair<File, File?>>(cat.regions.size)
        for (region in cat.regions) {
            val pair = localPmtilesFiles(region, ver)
            if (pair != null) {
                downloaded.add(region.id)
                filesMap[region.id] = pair.first to pair.second
            }
        }
        downloadedFilesCache = filesMap
        _downloadedRegionIds.value = downloaded
    }

    suspend fun loadCatalog(forceRefresh: Boolean = false): RegionCatalog? = withContext(Dispatchers.IO) {
        if (!forceRefresh) {
            _catalog.value?.let {
                refreshDownloadedIds(it)
                return@withContext it
            }
            JsonFile.readBytesOrNull(catalogFile)?.let { bytes ->
                SignedPayloadVerifier.verifiedOrNull(bytes, RegionCatalog.serializer())?.let {
                    _catalog.value = it
                    refreshDownloadedIds(it)
                    return@withContext it
                }
            }
        }
        try {
            val bytes = api.getBytes(AppConfig.REGIONS_CATALOG_PATH)
            val parsed = SignedPayloadVerifier.verifiedOrNull(bytes, RegionCatalog.serializer())
                ?: return@withContext _catalog.value.also { refreshDownloadedIds(it) }
            JsonFile.writeAtomic(catalogFile, bytes)
            _catalog.value = parsed
            refreshDownloadedIds(parsed)
            parsed
        } catch (_: Exception) {
            _catalog.value.also { refreshDownloadedIds(it) }
        }
    }

    fun localPmtilesFiles(region: RegionCatalog.Region, version: Long): Pair<File, File>? {
        val omt = region.files["omt"] ?: return null
        val mvt = region.files["mvt"] ?: return null
        val omtFile = File(dir, "$version-${omt.file}")
        val mvtFile = File(dir, "$version-${mvt.file}")
        return if (omtFile.isFile && mvtFile.isFile) omtFile to mvtFile else null
    }

    /**
     * Неблокирующий поиск локальных PMTiles (`omt` и опционально `mvt`) для координаты [coord].
     * Читает in-memory кэш без `stat()`-вызовов на главном потоке.
     * - При заданной [coord]: возвращает файлы только если точка лежит внутри скачанного региона.
     * - При `coord == null`: пробует регион центра по умолчанию ([AppConfig.MAP_FALLBACK_CENTER]),
     *   иначе первый скачанный регион.
     */
    fun localPmtilesFiles(coord: GeoPoint?): Pair<File, File?>? {
        val cat = _catalog.value ?: return null
        val cache = downloadedFilesCache
        if (cache.isEmpty()) return null
        if (coord != null && coord.isValid) {
            val region = cat.regionContaining(coord) ?: return null
            return cache[region.id]
        }
        cat.regionContaining(AppConfig.MAP_FALLBACK_CENTER)?.let { fallback ->
            cache[fallback.id]?.let { return it }
        }
        return cache.values.firstOrNull()
    }

    fun isRegionDownloaded(region: RegionCatalog.Region, version: Long): Boolean =
        localPmtilesFiles(region, version) != null

    suspend fun downloadRegion(region: RegionCatalog.Region, version: Long): Boolean = withContext(Dispatchers.IO) {
        val omt = region.files["omt"] ?: return@withContext false
        val mvt = region.files["mvt"] ?: return@withContext false
        val longApi = api.withTimeouts(60, 1800)
        val total = (omt.bytes + mvt.bytes).coerceAtLeast(1L).toDouble()
        try {
            val pairs = listOf(omt to 0.0, mvt to omt.bytes.toDouble())
            for ((spec, offset) in pairs) {
                val target = File(dir, "$version-${spec.file}")
                if (target.isFile && target.length() == spec.bytes) continue
                val tmp = File(dir, "$version-${spec.file}.part")
                longApi.downloadToFile("regions/$version/${spec.file}", tmp) { frac ->
                    val overall = (offset + frac * spec.bytes) / total
                    _downloadProgress.value = _downloadProgress.value + (region.id to overall.coerceIn(0.0, 1.0))
                }
                if (tmp.length() != spec.bytes || JsonFile.sha256HexStream(tmp) != spec.sha256) {
                    tmp.delete()
                    return@withContext false
                }
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.delete()
                    return@withContext false
                }
            }
            true
        } catch (_: Exception) {
            false
        } finally {
            _downloadProgress.value = _downloadProgress.value - region.id
            val cat = _catalog.value
            if (cat != null) {
                refreshDownloadedIds(cat)
            } else {
                localPmtilesFiles(region, version)?.let { pair ->
                    downloadedFilesCache = downloadedFilesCache + (region.id to (pair.first to pair.second))
                    _downloadedRegionIds.value = _downloadedRegionIds.value + region.id
                }
            }
        }
    }

    fun deleteRegion(region: RegionCatalog.Region, version: Long) {
        region.files.values.forEach { spec -> File(dir, "$version-${spec.file}").delete() }
        if (_catalog.value != null) {
            refreshDownloadedIds()
        } else {
            downloadedFilesCache = downloadedFilesCache - region.id
            _downloadedRegionIds.value = _downloadedRegionIds.value - region.id
        }
    }
}

/** ETA-шаринг, обратная связь и анонимная дневная статистика. */
class TelemetryAndShareService private constructor(
    private val storage: Storage?,
    private val api: ApiClient,
    private val anonIdProvider: suspend (Storage.AnonScope) -> String,
) {
    constructor(storage: Storage, api: ApiClient) : this(
        storage = storage,
        api = api,
        anonIdProvider = { scope -> storage.anonymousId(scope) },
    )

    internal constructor(
        api: ApiClient,
        anonIdProvider: suspend (Storage.AnonScope) -> String,
    ) : this(
        storage = null,
        api = api,
        anonIdProvider = anonIdProvider,
    )

    private val _familySharingActive = MutableStateFlow(false)
    val familySharingActive: StateFlow<Boolean> = _familySharingActive.asStateFlow()

    private val _familyPausedThisTrip = MutableStateFlow(false)
    val familyPausedThisTrip: StateFlow<Boolean> = _familyPausedThisTrip.asStateFlow()

    private val _isHeadingHome = MutableStateFlow(false)
    val isHeadingHome: StateFlow<Boolean> = _isHeadingHome.asStateFlow()

    /** Обновить флаг активности семейной трансляции (вызывается из `AppEnvironment`). */
    fun setFamilySharingActive(active: Boolean) {
        _familySharingActive.value = active && !_familyPausedThisTrip.value
    }

    /** Пауза семейной трансляции на текущую поездку (один тап из меню «…»). */
    fun pauseFamilySharing() {
        _familyPausedThisTrip.value = true
        _familySharingActive.value = false
    }

    /** Снять паузу текущей поездки (вызывается при старте новой поездки). */
    fun resetTripFamilyPause() {
        _familyPausedThisTrip.value = false
        _isHeadingHome.value = false
    }

    /** Водитель нажал «Еду домой» в текущей поездке. */
    fun markGoingHome() {
        _isHeadingHome.value = true
    }

    suspend fun pushEta(
        writeKey: String,
        publicToken: String,
        etaEpochSec: Long?,
        leftMeters: Int,
        status: String,
        driverName: String?,
        goingHome: Boolean,
        revoke: Boolean = false,
    ): Boolean {
        val body = buildEtaPayload(
            writeKey = writeKey.takeIf { it.isNotBlank() },
            publicToken = publicToken.takeIf { it.isNotBlank() },
            etaEpochSec = etaEpochSec,
            leftMeters = leftMeters,
            status = status,
            driverName = driverName,
            goingHome = goingHome,
            revoke = revoke,
        )
        return api.postOutcome("api/eta", body) == ApiClient.PostOutcome.ACCEPTED
    }

    /**
     * Отправка обновления живого ETA на `/radarmap/api/eta` для планировщика [SyncPlan.Job.ETA_SHARE].
     * Возвращает `true`, если сервер принял обновление (2xx).
     */
    suspend fun pushEta(
        token: String,
        etaEpochSec: Long?,
        remainingKm: Double,
        driverName: String? = null,
        active: Boolean = true,
        revoke: Boolean = false,
        writeKey: String? = null,
        goingHome: Boolean = false,
        arrived: Boolean = false,
    ): Boolean {
        val status = when {
            revoke -> "ended"
            arrived -> "arrived"
            active -> "driving"
            else -> "ended"
        }
        val leftMeters = (remainingKm * 1000.0)
            .takeIf { it.isFinite() }
            ?.roundToInt()
            ?.coerceIn(0, MAX_ETA_LEFT_METERS)
            ?: 0
        val body = buildEtaPayload(
            writeKey = writeKey?.takeIf { it.isNotBlank() },
            publicToken = token.takeIf { it.isNotBlank() },
            etaEpochSec = etaEpochSec,
            leftMeters = leftMeters,
            status = status,
            driverName = driverName,
            goingHome = goingHome,
            revoke = revoke,
        )
        return api.postOutcome("api/eta", body) == ApiClient.PostOutcome.ACCEPTED
    }

    /**
     * Анонимная суточная статистика (`POST api/stat`, отдельный 30-дневный UUID из [Storage.AnonScope.METRICS]).
     * Никаких координат или персональных полей — только разрешённые сервером счётчики и версии.
     */
    suspend fun sendUsageStat(
        event: String,
        payload: Map<String, Any?> = emptyMap(),
    ): Boolean {
        val device = anonIdProvider(Storage.AnonScope.METRICS)
        if (device.isBlank()) return false
        val body = buildUsageStatPayload(
            device = device,
            event = event,
            payload = payload,
        )
        return api.postOutcome("api/stat", body) == ApiClient.PostOutcome.ACCEPTED
    }

    /**
     * Анонимная диагностика падений (`POST api/metrics`, `kind = "diagnostic"`).
     * Использует 30-дневный анонимный UUID из [Storage.AnonScope.METRICS] и гарантирует отсутствие PII/координат.
     */
    suspend fun sendCrashDiagnostic(report: CrashReport): Boolean {
        val device = anonIdProvider(Storage.AnonScope.METRICS)
        if (device.isBlank()) return false
        val body = buildCrashDiagnosticBody(deviceId = device, report = report)
        return api.postOutcome("api/metrics", body) == ApiClient.PostOutcome.ACCEPTED
    }

    suspend fun probeEtaBot(): String? {
        val res = runCatching { api.getRaw("api/eta/AAAAAAAAAAAAAAAAAAAAAA", extractHeader = "X-Eta-Bot") }.getOrNull()
        val bot = res?.headerValue?.takeIf { it.length in 5..32 }
        if (bot != null) storage?.set(Storage.Keys.ETA_BOT_USERNAME, bot)
        storage?.set(Storage.Keys.ETA_PROBE_AT, System.currentTimeMillis() / 1000L)
        return bot ?: storage?.get(Storage.Keys.ETA_BOT_USERNAME)
    }

    suspend fun sendFeedback(message: String, contact: String?, appVersion: String): Boolean {
        val device = anonIdProvider(Storage.AnonScope.FEEDBACK)
        val body = buildJsonObject {
            put("message", message.take(2000))
            if (!contact.isNullOrBlank()) put("contact", contact.take(200))
            put("app_version", appVersion.take(32))
            put("device", device)
        }.toString()
        return api.postOutcome("api/feedback", body) == ApiClient.PostOutcome.ACCEPTED
    }

    suspend fun reportCameraIssue(cameraId: Int, reason: String, lat: Double, lon: Double, dbVersion: Int): Boolean {
        val device = anonIdProvider(Storage.AnonScope.FEEDBACK)
        val body = buildJsonObject {
            put("camera_id", cameraId)
            put("reason", reason)
            put("lat", lat)
            put("lon", lon)
            put("db_version", dbVersion)
            put("device", device)
        }.toString()
        return api.postOutcome("api/camera_report", body) == ApiClient.PostOutcome.ACCEPTED
    }

    companion object {
        private const val MAX_ETA_LEFT_METERS = 2_000_000
        private const val MAX_ETA_NAME_LEN = 32
        private const val MAX_STAT_COUNT = 100_000
        private const val MAX_STAT_KM = 20_000.0
        private const val MAX_STAT_MAP_ENTRIES = 20
        private const val MAX_STAT_KEY_LEN = 24
        private val VALID_ETA_STATUSES = setOf("driving", "arrived", "ended")
        private val DAY_REGEX = Regex("^\\d{4}-\\d{2}-\\d{2}$")
        private val VALID_LOCATION_AUTH = setOf(
            "", "always", "whenInUse", "denied", "restricted", "notDetermined", "unknown",
        )
        private val QUALITY_COUNTER_FIELDS = listOf(
            "limitSource", "maneuvers", "tripsDropped", "alertRecall",
            "memoryWarnings", "voiced", "androidAuto",
        )
        private val DATA_VERSION_KEYS = setOf(
            "cameras", "limits", "roads", "mvt", "overrides", "hotspots",
        )

        internal fun buildEtaPayload(
            writeKey: String?,
            publicToken: String?,
            etaEpochSec: Long?,
            leftMeters: Int,
            status: String,
            driverName: String?,
            goingHome: Boolean,
            revoke: Boolean = false,
        ): String {
            val normalizedStatus = when {
                revoke -> "ended"
                status in VALID_ETA_STATUSES -> status
                else -> "ended"
            }
            val cleanName = driverName
                ?.map { ch -> if (ch.isISOControl()) ' ' else ch }
                ?.joinToString("")
                ?.trim()
                ?.replace(Regex("\\s+"), " ")
                ?.take(MAX_ETA_NAME_LEN)
                ?.takeIf { it.isNotEmpty() }

            return buildJsonObject {
                if (!writeKey.isNullOrBlank()) put("key", writeKey.trim())
                if (!publicToken.isNullOrBlank()) put("token", publicToken.trim())
                if (etaEpochSec != null) put("eta", etaEpochSec)
                put("left_m", leftMeters.coerceIn(0, MAX_ETA_LEFT_METERS))
                put("status", normalizedStatus)
                if (cleanName != null) put("name", cleanName)
                if (goingHome) put("home", true)
                if (revoke) put("revoke", true)
            }.toString()
        }

        internal fun buildUsageStatPayload(
            device: String,
            event: String,
            payload: Map<String, Any?> = emptyMap(),
            todayUtc: String = LocalDate.now(ZoneOffset.UTC).toString(),
        ): String {
            val day = (payload["day"] as? String)?.trim()?.takeIf { DAY_REGEX.matches(it) } ?: todayUtc
            val app = (payload["app"] as? String)?.trim()?.take(16).orEmpty()
            val osVersion = (payload["os"] as? String)?.trim()?.take(16)
                ?: safeAndroidOsVersion()
            val model = (payload["model"] as? String)?.trim()?.take(32)
                ?: safeDeviceModel()
            val locationAuth = (payload["location_auth"] as? String)?.trim()
                ?.takeIf { it in VALID_LOCATION_AUTH }
                ?: ""

            val screens = LinkedHashMap<String, Int>()
            (payload["screens"] as? Map<*, *>)?.forEach { (k, v) ->
                if (screens.size < MAX_STAT_MAP_ENTRIES) {
                    val key = k?.toString()?.trim()?.take(MAX_STAT_KEY_LEN).orEmpty()
                    if (key.isNotEmpty()) {
                        screens[key] = clampCount(v)
                    }
                }
            }
            val cleanEvent = event.trim().take(MAX_STAT_KEY_LEN)
            if (cleanEvent.isNotEmpty() && cleanEvent != "daily_summary") {
                val cur = screens[cleanEvent] ?: 0
                if (cleanEvent in screens || screens.size < MAX_STAT_MAP_ENTRIES) {
                    screens[cleanEvent] = (cur + 1).coerceAtMost(MAX_STAT_COUNT)
                }
            }

            return buildJsonObject {
                put("device", device.trim().take(64))
                put("day", day)
                put("platform", "android")
                if (app.isNotEmpty()) put("app", app)
                if (osVersion.isNotEmpty()) put("os", osVersion)
                if (model.isNotEmpty()) put("model", model)
                if (locationAuth.isNotEmpty()) put("location_auth", locationAuth)
                (payload["onboarded"] as? Boolean)?.let { put("onboarded", it) }
                payload["trips"]?.let { put("trips", clampCount(it)) }
                payload["alerts"]?.let { put("alerts", clampCount(it)) }
                payload["passes"]?.let { put("passes", clampCount(it)) }
                payload["reports"]?.let { put("reports", clampCount(it)) }
                payload["km"]?.let { rawKm ->
                    val km = (rawKm as? Number)?.toDouble()
                    if (km != null && km.isFinite() && km in 0.0..MAX_STAT_KM) {
                        put("km", km)
                    }
                }
                if (screens.isNotEmpty()) {
                    put("screens", buildJsonObject {
                        screens.forEach { (k, v) -> put(k, v) }
                    })
                }
                for (field in QUALITY_COUNTER_FIELDS) {
                    val map = payload[field] as? Map<*, *> ?: continue
                    val cleaned = sanitizeCounterMap(map, allowedKeys = null)
                    if (cleaned.isNotEmpty()) {
                        put(field, buildJsonObject {
                            cleaned.forEach { (k, v) -> put(k, v) }
                        })
                    }
                }
                (payload["dataVersions"] as? Map<*, *>)?.let { rawVersions ->
                    val cleaned = sanitizeCounterMap(rawVersions, allowedKeys = DATA_VERSION_KEYS, maxVal = Int.MAX_VALUE)
                    if (cleaned.isNotEmpty()) {
                        put("dataVersions", buildJsonObject {
                            cleaned.forEach { (k, v) -> put(k, v) }
                        })
                    }
                }
            }.toString()
        }

        internal fun buildCrashDiagnosticBody(
            deviceId: String,
            report: CrashReport,
        ): String = buildJsonObject {
            put("device", deviceId.trim().take(64))
            put("kind", "diagnostic")
            put("payload", buildJsonObject {
                put("type", "android_crash")
                put("app", CrashReporter.sanitize(report.appVersion, 64).trim())
                put("code", report.versionCode)
                put("sdk", report.sdkInt)
                put("manufacturer", CrashReporter.sanitize(report.manufacturer, 64).trim())
                put("model", CrashReporter.sanitize(report.model, 64).trim())
                put("abi", CrashReporter.sanitize(report.abi, 32).trim())
                put("thread", CrashReporter.sanitize(report.threadName, 64).trim())
                put("at", report.timestampSec)
                put("exception", CrashReporter.sanitize(report.exceptionClass, 128).trim())
                put("message", CrashReporter.sanitize(report.message, CrashReporter.MAX_MESSAGE_CHARS))
                put("stack", CrashReporter.sanitize(report.stackTrace, CrashReporter.MAX_STACK_TRACE_CHARS))
            })
        }.toString()

        private fun clampCount(value: Any?, maxVal: Int = MAX_STAT_COUNT): Int = when (value) {
            is Int -> value.coerceIn(0, maxVal)
            is Long -> value.coerceIn(0L, maxVal.toLong()).toInt()
            is Number -> value.toDouble().takeIf { it.isFinite() }?.toInt()?.coerceIn(0, maxVal) ?: 0
            else -> 0
        }

        private fun sanitizeCounterMap(
            raw: Map<*, *>,
            allowedKeys: Set<String>?,
            maxVal: Int = MAX_STAT_COUNT,
        ): Map<String, Int> {
            val out = LinkedHashMap<String, Int>()
            for ((k, v) in raw) {
                if (out.size >= MAX_STAT_MAP_ENTRIES) break
                val key = k?.toString()?.trim()?.take(MAX_STAT_KEY_LEN).orEmpty()
                if (key.isEmpty()) continue
                if (allowedKeys != null && key !in allowedKeys) continue
                out[key] = clampCount(v, maxVal)
            }
            return out
        }

        private fun safeAndroidOsVersion(): String =
            runCatching { Build.VERSION.RELEASE }.getOrNull()?.trim()?.take(16).orEmpty()

        private fun safeDeviceModel(): String =
            runCatching {
                val mfg = Build.MANUFACTURER?.trim().orEmpty()
                val mdl = Build.MODEL?.trim().orEmpty()
                if (mfg.isNotEmpty() && !mdl.startsWith(mfg, ignoreCase = true)) "$mfg $mdl".trim() else mdl
            }.getOrNull()?.take(32).orEmpty()
    }
}
