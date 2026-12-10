package uz.radarmap.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.HandlerThread
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import uz.radarmap.domain.GpsTiers
import uz.radarmap.domain.LocationFilter
import kotlin.coroutines.resume
import kotlin.math.max

/**
 * Единый интерфейс поставщика GPS-фиксов для `LocationEngine`.
 */
interface LocationProvider {
    val fixes: Flow<LocationFilter.Fix>
    val isGmsAvailable: Boolean

    fun start(request: GpsTiers.Request)
    fun updateRequest(request: GpsTiers.Request)
    fun stop()
    suspend fun lastKnownFix(): LocationFilter.Fix?
}

/**
 * Двухрежимный поставщик геолокации:
 * 1) `FusedLocationProviderClient` при наличии Google Play Services,
 * 2) автоматический фолбэк на системный `android.location.LocationManager` (`GPS_PROVIDER` +
 *    `NETWORK_PROVIDER`) для устройств Huawei/Honor без GMS и Android-магнитол.
 *
 * Все коллбэки доставляются на выделенный `HandlerThread`, не блокируя главный поток.
 */
class HybridLocationProvider(
    context: Context,
) : LocationProvider {
    private val appContext = context.applicationContext
    private val locationManager = appContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private val _fixes = MutableSharedFlow<LocationFilter.Fix>(
        replay = 1,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val fixes: Flow<LocationFilter.Fix> = _fixes.asSharedFlow()

    private val hasGms: Boolean by lazy { checkGmsAvailable(appContext) }

    override val isGmsAvailable: Boolean
        get() = hasGms

    private val lock = Any()
    private var handlerThread: HandlerThread? = null
    private var fusedClient: FusedLocationProviderClient? = null
    private var usingFused = false
    private var isStarted = false
    private var currentRequest: GpsTiers.Request? = null

    @Volatile
    private var lastGpsFixElapsedMs: Long = 0L

    private val fusedCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            for (loc in result.locations) {
                emitLocation(loc)
            }
        }
    }

    private val gpsListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            lastGpsFixElapsedMs = SystemClock.elapsedRealtime()
            emitLocation(location)
        }

        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    private val networkListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            // Пока свежий GPS-фикс приходит (≤ 5 с), сетевые скачки не подмешиваем.
            val gpsAgeMs = SystemClock.elapsedRealtime() - lastGpsFixElapsedMs
            if (lastGpsFixElapsedMs > 0L && gpsAgeMs < GPS_PRIORITY_WINDOW_MS) return
            emitLocation(location)
        }

        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    override fun start(request: GpsTiers.Request) {
        synchronized(lock) {
            if (!hasAnyLocationPermission(appContext)) return
            currentRequest = request
            if (isStarted) {
                applyRequestLocked(request)
                return
            }
            isStarted = true
            ensureThreadLocked()
            applyRequestLocked(request)
        }
    }

    override fun updateRequest(request: GpsTiers.Request) {
        synchronized(lock) {
            if (currentRequest == request && isStarted) return
            currentRequest = request
            if (!isStarted || !hasAnyLocationPermission(appContext)) return
            applyRequestLocked(request)
        }
    }

    override fun stop() {
        synchronized(lock) {
            if (!isStarted) return
            isStarted = false
            detachCurrentLocked()
            handlerThread?.quitSafely()
            handlerThread = null
        }
    }

    override suspend fun lastKnownFix(): LocationFilter.Fix? {
        if (!hasAnyLocationPermission(appContext)) return null
        if (isGmsAvailable) {
            val gmsLoc = lastFusedLocationOrNull()
            if (gmsLoc != null) return gmsLoc.toDomainFix()
        }
        return lastPlatformLocationOrNull()?.toDomainFix()
    }

    private fun ensureThreadLocked(): HandlerThread {
        val existing = handlerThread
        if (existing != null && existing.isAlive) return existing
        return HandlerThread("RadarMap-Location").apply { start() }.also { handlerThread = it }
    }

    private fun applyRequestLocked(request: GpsTiers.Request) {
        detachCurrentLocked()
        val looper = ensureThreadLocked().looper
        if (isGmsAvailable && tryStartFusedLocked(request, looper)) {
            usingFused = true
        } else {
            usingFused = false
            startPlatformManagerLocked(request, looper)
        }
    }

    private fun tryStartFusedLocked(request: GpsTiers.Request, looper: android.os.Looper): Boolean {
        return try {
            val client = fusedClient ?: LocationServices.getFusedLocationProviderClient(appContext).also {
                fusedClient = it
            }
            val gmsRequest = buildFusedRequest(request)
            client.requestLocationUpdates(gmsRequest, fusedCallback, looper)
                .addOnFailureListener {
                    // Если GMS отказал в рантайме (например, Play Services заморожены), падаем на LocationManager.
                    synchronized(lock) {
                        if (isStarted && usingFused) {
                            usingFused = false
                            val req = currentRequest ?: request
                            val fallbackLooper = ensureThreadLocked().looper
                            startPlatformManagerLocked(req, fallbackLooper)
                        }
                    }
                }
            true
        } catch (_: SecurityException) {
            false
        } catch (_: Throwable) {
            false
        }
    }

    private fun startPlatformManagerLocked(request: GpsTiers.Request, looper: android.os.Looper) {
        val minTimeMs = request.intervalMs.coerceAtLeast(MIN_INTERVAL_MS)
        val minDistanceM = request.distanceFilterMeters.toFloat().coerceAtLeast(0f)
        val providers = runCatching { locationManager.allProviders }.getOrNull().orEmpty()

        if (LocationManager.GPS_PROVIDER in providers) {
            try {
                locationManager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    minTimeMs,
                    minDistanceM,
                    gpsListener,
                    looper,
                )
            } catch (_: SecurityException) {
                // Разрешение отозвано между проверкой и вызовом.
            } catch (_: IllegalArgumentException) {
                // Провайдер недоступен на устройстве.
            }
        }

        if (LocationManager.NETWORK_PROVIDER in providers) {
            val netInterval = maxOf(minTimeMs, NETWORK_MIN_INTERVAL_MS)
            try {
                locationManager.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER,
                    netInterval,
                    minDistanceM,
                    networkListener,
                    looper,
                )
            } catch (_: SecurityException) {
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    private fun detachCurrentLocked() {
        if (usingFused) {
            runCatching { fusedClient?.removeLocationUpdates(fusedCallback) }
        }
        runCatching { locationManager.removeUpdates(gpsListener) }
        runCatching { locationManager.removeUpdates(networkListener) }
    }

    private fun emitLocation(location: Location) {
        _fixes.tryEmit(location.toDomainFix())
    }

    private suspend fun lastFusedLocationOrNull(): Location? = suspendCancellableCoroutine { cont ->
        try {
            val client = fusedClient ?: LocationServices.getFusedLocationProviderClient(appContext).also {
                fusedClient = it
            }
            client.lastLocation
                .addOnSuccessListener { loc -> if (cont.isActive) cont.resume(loc) }
                .addOnFailureListener { if (cont.isActive) cont.resume(null) }
                .addOnCanceledListener { if (cont.isActive) cont.resume(null) }
        } catch (_: SecurityException) {
            if (cont.isActive) cont.resume(null)
        } catch (_: Throwable) {
            if (cont.isActive) cont.resume(null)
        }
    }

    private fun lastPlatformLocationOrNull(): Location? {
        val candidates = ArrayList<Location>(2)
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try {
                locationManager.getLastKnownLocation(provider)?.let { candidates.add(it) }
            } catch (_: SecurityException) {
            } catch (_: IllegalArgumentException) {
            }
        }
        return candidates.maxByOrNull { it.time }
    }

    companion object {
        private const val MIN_INTERVAL_MS: Long = 500L
        private const val NETWORK_MIN_INTERVAL_MS: Long = 3_000L
        private const val GPS_PRIORITY_WINDOW_MS: Long = 5_000L

        fun hasFineLocationPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED

        fun hasAnyLocationPermission(context: Context): Boolean =
            hasFineLocationPermission(context) ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED

        fun hasBackgroundLocationPermission(context: Context): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                true
            }

        fun checkGmsAvailable(context: Context): Boolean = try {
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
        } catch (_: Throwable) {
            false
        }

        fun buildFusedRequest(request: GpsTiers.Request): LocationRequest {
            val priority = when (request.accuracy) {
                GpsTiers.Accuracy.BEST -> Priority.PRIORITY_HIGH_ACCURACY
                GpsTiers.Accuracy.TEN_METERS -> Priority.PRIORITY_HIGH_ACCURACY
                GpsTiers.Accuracy.HUNDRED_METERS -> Priority.PRIORITY_BALANCED_POWER_ACCURACY
            }
            val minUpdateMs = when (request.accuracy) {
                GpsTiers.Accuracy.BEST -> (request.intervalMs / 2L).coerceAtLeast(MIN_INTERVAL_MS)
                else -> request.intervalMs.coerceAtLeast(MIN_INTERVAL_MS)
            }
            return LocationRequest.Builder(priority, request.intervalMs.coerceAtLeast(MIN_INTERVAL_MS))
                .setMinUpdateIntervalMillis(minUpdateMs)
                .setMinUpdateDistanceMeters(request.distanceFilterMeters.toFloat().coerceAtLeast(0f))
                .setWaitForAccurateLocation(false)
                .build()
        }

        fun Location.toDomainFix(): LocationFilter.Fix {
            val nowEpochSec = System.currentTimeMillis() / 1000.0
            val fixTimestampSec = if (elapsedRealtimeNanos > 0L) {
                val ageSec = max(0.0, (SystemClock.elapsedRealtimeNanos() - elapsedRealtimeNanos) / 1e9)
                nowEpochSec - ageSec
            } else if (time > 0L) {
                time / 1000.0
            } else {
                nowEpochSec
            }
            return LocationFilter.Fix(
                lat = latitude,
                lon = longitude,
                horizontalAccuracy = if (hasAccuracy()) accuracy.toDouble() else -1.0,
                speed = if (hasSpeed()) speed.toDouble() else -1.0,
                speedAccuracy = if (hasSpeedAccuracy()) speedAccuracyMetersPerSecond.toDouble() else -1.0,
                course = if (hasBearing()) bearing.toDouble() else -1.0,
                courseAccuracy = if (hasBearingAccuracy()) bearingAccuracyDegrees.toDouble() else -1.0,
                timestampSec = fixTimestampSec,
            )
        }
    }
}
