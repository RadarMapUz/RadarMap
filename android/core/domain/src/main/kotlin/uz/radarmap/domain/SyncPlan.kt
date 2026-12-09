package uz.radarmap.domain

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Режим производительности по нагреву/батарее (зеркало `PerformanceMode`). */
enum class PerformanceMode : Comparable<PerformanceMode> {
    FULL, REDUCED, MINIMAL
}

/** Лестница интервалов опроса отметок водителей (`PollSchedule`). */
object PollSchedule {
    fun interval(
        isTripActive: Boolean,
        speedKmh: Double,
        thermal: PerformanceMode,
        remoteBaseline: Double? = null,
    ): Double {
        var base = when {
            !isTripActive -> AppConfig.NET_WATCH_INTERVAL_SECONDS
            speedKmh >= 80.0 -> AppConfig.MOBILE_POLL_HIGHWAY_SECONDS
            speedKmh >= 5.0 -> AppConfig.MOBILE_POLL_INTERVAL_SECONDS
            else -> AppConfig.MOBILE_POLL_SLOW_SECONDS
        }
        if (remoteBaseline != null && remoteBaseline > base) base = remoteBaseline
        if (thermal >= PerformanceMode.REDUCED) base *= AppConfig.MOBILE_POLL_THERMAL_FACTOR
        return base
    }
}

/**
 * Единый планировщик радио-пробуждений (`SyncPlan.swift`, правило 8 `ARCHITECTURE.md`).
 * Драйверы (`MOBILE`, `TRAFFIC`) открывают радио-окно, попутные едут вместе; `REMOTE_CONFIG` всегда первым.
 */
object SyncPlan {
    enum class Job(val isDriver: Boolean = false, val needsAudience: Boolean = false, val isHeavy: Boolean = false) {
        REMOTE_CONFIG,
        MOBILE(isDriver = true),
        TRAFFIC(isDriver = true),
        REPORTS,
        ROAD_WEATHER(needsAudience = true),
        WEATHER_TODAY(needsAudience = true),
        TRAFFIC_PROFILE(needsAudience = true),
        CNG(needsAudience = true),
        OFFLINE_ROUTE(needsAudience = true),
        ETA_SHARE(needsAudience = true),
        CAMERA_DB,
        HOTSPOTS,
        SPEED_LIMITS(isHeavy = true),
        ROADS(isHeavy = true),
        LANE_OVERLAY(isHeavy = true),
        OFFLINE_GRAPH(isHeavy = true),
    }

    enum class Mode { TRIP, WATCHING, IDLE }
    enum class Trigger { TICK, ACTIVATION, ONLINE, TRIP_START, BACKGROUND }

    data class Situation(
        val nowEpochSec: Double,
        val mode: Mode,
        val isOnline: Boolean = true,
        val screenOn: Boolean = false,
        val carConnected: Boolean = false,
        val hasRoute: Boolean = false,
        val speedKmh: Double = 0.0,
        val thermal: PerformanceMode = PerformanceMode.FULL,
        val remotePollInterval: Double? = null,
        val remoteTrafficInterval: Double? = null,
        val disabled: Set<Job> = emptySet(),
        val riderDue: Set<Job> = emptySet(),
    )

    data class Track(
        val lastAttemptEpochSec: Double? = null,
        val failures: Int = 0,
    )

    data class Decision(
        val jobs: List<Job>,
        val nextCheckSeconds: Double?,
    )

    fun interval(job: Job, s: Situation): Double? = when {
        s.mode == Mode.IDLE -> null
        job == Job.MOBILE && s.mode == Mode.TRIP ->
            PollSchedule.interval(true, s.speedKmh, s.thermal, s.remotePollInterval)
        job == Job.MOBILE && s.mode == Mode.WATCHING && s.carConnected -> {
            val ladder = PollSchedule.interval(true, s.speedKmh, s.thermal, s.remotePollInterval)
            val remote = s.remotePollInterval
            if (remote != null && remote < AppConfig.MOBILE_POLL_INTERVAL_SECONDS) {
                val narrowed = if (s.thermal >= PerformanceMode.REDUCED) remote * AppConfig.MOBILE_POLL_THERMAL_FACTOR else remote
                min(ladder, narrowed)
            } else {
                ladder
            }
        }
        job == Job.MOBILE && s.mode == Mode.WATCHING -> {
            val remote = s.remotePollInterval ?: AppConfig.MOBILE_POLL_INTERVAL_SECONDS
            var iv = if (remote > AppConfig.MOBILE_POLL_INTERVAL_SECONDS) remote else min(remote, AppConfig.NET_WATCH_INTERVAL_SECONDS)
            if (s.thermal >= PerformanceMode.REDUCED) iv *= AppConfig.MOBILE_POLL_THERMAL_FACTOR
            iv
        }
        job == Job.TRAFFIC -> {
            val own = if (s.screenOn || s.hasRoute) AppConfig.TRAFFIC_REFRESH_INTERVAL_SECONDS else AppConfig.TRAFFIC_QUIET_INTERVAL_SECONDS
            max(own, s.remoteTrafficInterval ?: 0.0)
        }
        else -> null
    }

    fun joinSlack(intervalSec: Double): Double =
        min(AppConfig.RADIO_JOIN_SLACK_SECONDS, intervalSec / 4.0)

    fun forgiven(tracks: Map<Job, Track>, trigger: Trigger): Map<Job, Track> {
        if (trigger != Trigger.ONLINE && trigger != Trigger.ACTIVATION) return tracks
        return tracks.mapValues { (job, track) ->
            if ((job.isDriver || job == Job.REPORTS) && track.failures > 0) track.copy(failures = 0) else track
        }
    }

    fun driverPause(intervalSec: Double, failures: Int): Double {
        if (failures <= 0) return intervalSec
        return intervalSec * 2.0.pow(min(failures, AppConfig.NET_DRIVER_BACKOFF_MAX_EXPONENT))
    }

    fun riderPause(job: Job, failures: Int): Double {
        if (failures <= 0) return 0.0
        val base = if (job.isHeavy) AppConfig.NET_HEAVY_RETRY_BASE_SECONDS else AppConfig.NET_RIDER_RETRY_BASE_SECONDS
        val cap = if (job.isHeavy) AppConfig.NET_HEAVY_RETRY_MAX_SECONDS else AppConfig.NET_RIDER_RETRY_MAX_SECONDS
        return min(base * 2.0.pow(failures - 1), cap)
    }

    fun plan(s: Situation, tracks: Map<Job, Track>, trigger: Trigger): Decision {
        val wanted = Job.entries.filter { it.isDriver }.mapNotNull { job ->
            if (job in s.disabled) return@mapNotNull null
            val iv = interval(job, s) ?: return@mapNotNull null
            job to iv
        }
        val next = nextCheck(s, wanted, tracks)
        if (!s.isOnline) {
            return Decision(emptyList(), if (s.mode == Mode.IDLE) null else AppConfig.NET_SCHEDULER_STEP_SECONDS)
        }

        fun since(job: Job): Double {
            val at = tracks[job]?.lastAttemptEpochSec ?: return Double.POSITIVE_INFINITY
            return s.nowEpochSec - at
        }
        fun pause(job: Job, iv: Double): Double = driverPause(iv, tracks[job]?.failures ?: 0)

        val strictlyDue = wanted.filter { (j, iv) -> since(j) >= pause(j, iv) }.map { it.first }
        val jobs = ArrayList<Job>()
        for ((job, iv) in wanted) {
            val forced = trigger == Trigger.TRIP_START && job == Job.MOBILE && (tracks[job]?.failures ?: 0) == 0
            if (forced || since(job) >= pause(job, iv) - joinSlack(iv)) jobs.add(job)
        }

        val riders = Job.entries.filter { job ->
            if (job.isDriver || job !in s.riderDue || job in s.disabled) return@filter false
            if (job.needsAudience && s.mode == Mode.IDLE) return@filter false
            if (job.isHeavy && trigger == Trigger.BACKGROUND) return@filter false
            val tr = tracks[job]
            if (tr != null && tr.failures > 0 && tr.lastAttemptEpochSec != null &&
                (s.nowEpochSec - tr.lastAttemptEpochSec) < riderPause(job, tr.failures)
            ) {
                return@filter false
            }
            true
        }

        val opens = when (trigger) {
            Trigger.TICK -> when {
                s.mode == Mode.IDLE -> false
                wanted.isEmpty() -> riders.isNotEmpty()
                else -> strictlyDue.isNotEmpty()
            }
            Trigger.ACTIVATION, Trigger.ONLINE, Trigger.TRIP_START, Trigger.BACKGROUND -> true
        }
        if (!opens) return Decision(emptyList(), next)
        if (trigger == Trigger.TICK && wanted.isNotEmpty() && jobs.isEmpty()) return Decision(emptyList(), next)

        return Decision((jobs + riders).sortedBy { it.ordinal }, next)
    }

    private fun nextCheck(s: Situation, wanted: List<Pair<Job, Double>>, tracks: Map<Job, Track>): Double? {
        if (s.mode == Mode.IDLE) return null
        val step = AppConfig.NET_SCHEDULER_STEP_SECONDS
        val soonest = wanted.minOfOrNull { (job, iv) ->
            val at = tracks[job]?.lastAttemptEpochSec ?: return@minOfOrNull 0.0
            driverPause(iv, tracks[job]?.failures ?: 0) - (s.nowEpochSec - at)
        } ?: return step
        return soonest.coerceIn(1.0, step)
    }
}
