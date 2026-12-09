package uz.radarmap.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.SyncPlan

/**
 * Исполнитель единого плана сети (`NetScheduler.swift`).
 * Склеивает периодические опросы и фоновые файлы в одно окно HTTP/2, экономя батарею.
 */
class NetScheduler(
    private val scope: CoroutineScope,
    private val situationProvider: () -> SyncPlan.Situation,
) {
    interface JobHandler {
        fun isDue(): Boolean = true
        suspend fun run(): Boolean
    }

    private val handlers = LinkedHashMap<SyncPlan.Job, JobHandler>()
    private val tracks = HashMap<SyncPlan.Job, SyncPlan.Track>()
    private val runMutex = Mutex()
    private var tickerJob: Job? = null

    fun register(job: SyncPlan.Job, handler: JobHandler) {
        handlers[job] = handler
    }

    fun start() {
        if (tickerJob != null) return
        tickerJob = scope.launch {
            while (isActive) {
                val delaySec = runWindow(SyncPlan.Trigger.TICK) ?: AppConfig.NET_SCHEDULER_STEP_SECONDS
                delay((delaySec * 1000.0).toLong().coerceAtLeast(1000L))
            }
        }
    }

    fun stop() {
        tickerJob?.cancel()
        tickerJob = null
    }

    fun triggerAsync(trigger: SyncPlan.Trigger) {
        scope.launch { runWindow(trigger) }
    }

    suspend fun runWindow(trigger: SyncPlan.Trigger): Double? = runMutex.withLock {
        val nowSec = System.currentTimeMillis() / 1000.0
        val forgiven = SyncPlan.forgiven(tracks, trigger)
        tracks.clear()
        tracks.putAll(forgiven)

        val dueRiders = handlers.entries
            .filter { (job, h) -> !job.isDriver && h.isDue() }
            .mapTo(HashSet()) { it.key }

        val situation = situationProvider().copy(
            nowEpochSec = nowSec,
            riderDue = dueRiders,
        )
        val decision = SyncPlan.plan(situation, tracks, trigger)
        if (decision.jobs.isEmpty()) return@withLock decision.nextCheckSeconds

        val toRun = decision.jobs.toMutableList()
        // Пульт (REMOTE_CONFIG) всегда исполняется ПЕРВЫМ, т.к. может отключить остальные службы
        if (toRun.remove(SyncPlan.Job.REMOTE_CONFIG)) {
            executeJob(SyncPlan.Job.REMOTE_CONFIG, nowSec)
        }
        // Перепроверяем disabled после пульта
        val updatedDisabled = situationProvider().disabled
        val remaining = toRun.filter { it !in updatedDisabled }
        if (remaining.isNotEmpty()) {
            coroutineScope {
                remaining.map { job -> async { executeJob(job, nowSec) } }.awaitAll()
            }
        }
        decision.nextCheckSeconds
    }

    private suspend fun executeJob(job: SyncPlan.Job, nowSec: Double) {
        val handler = handlers[job] ?: return
        val ok = try {
            handler.run()
        } catch (_: Exception) {
            false
        }
        val prev = tracks[job] ?: SyncPlan.Track()
        tracks[job] = SyncPlan.Track(
            lastAttemptEpochSec = nowSec,
            failures = if (ok) 0 else prev.failures + 1,
        )
    }
}
