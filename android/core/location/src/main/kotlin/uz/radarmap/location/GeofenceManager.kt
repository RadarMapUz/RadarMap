package uz.radarmap.location

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import uz.radarmap.data.AppSettings
import uz.radarmap.data.BackgroundAlertMode
import uz.radarmap.data.CameraStore
import uz.radarmap.data.JsonFile
import uz.radarmap.data.Storage
import uz.radarmap.data.TripStartMode
import uz.radarmap.data.UserPlacesAndCarStore
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CameraType
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.GeofencePlan
import uz.radarmap.domain.LocationFilter
import uz.radarmap.domain.QuietAlertGate
import uz.radarmap.location.HybridLocationProvider.Companion.toDomainFix
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Локальное хранилище скользящего журнала активности (`ActivityTransition`), последних GPS-фиксов
 * и времени последних фоновых уведомлений для `QuietAlertGate`.
 */
class MotionLogStore(context: Context) {
    private val appContext = context.applicationContext
    private val motionFile = File(appContext.filesDir, "motion_log.json")
    private val fixesFile = File(appContext.filesDir, "quiet_recent_fixes.json")
    private val alertsFile = File(appContext.filesDir, "quiet_alert_log.json")

    // Иерархия блокировок: writeLock -> lock (никогда наоборот).
    private val lock = Any()
    private val writeLock = Any()

    private val fixesBuffer = ArrayDeque<LocationFilter.Fix>(AppConfig.QUIET_ALERT_FIX_BUFFER + 1)
    @Volatile
    private var fixesHydratedFromDisk = false
    private var fixesDirty = false
    private var fixFlushInFlight = false
    private var lastFixFlushElapsedMs = 0L
    private var lastFlushedFix: LocationFilter.Fix? = null

    fun recordMotion(
        sample: QuietAlertGate.MotionSample,
        nowSec: Double = System.currentTimeMillis() / 1000.0,
    ) = synchronized(writeLock) {
        val cutoff = nowSec - AppConfig.QUIET_ALERT_MOTION_LOOKBACK_SECONDS
        val existing = readMotionLocked().filter { it.startSec >= cutoff }
        val updated = (existing + sample).sortedBy { it.startSec }.takeLast(MAX_MOTION_SAMPLES)
        val arr = buildJsonArray {
            for (s in updated) {
                add(
                    buildJsonObject {
                        put("t", s.startSec)
                        put("auto", s.automotive)
                        put("walk", s.walking)
                        put("run", s.running)
                        put("cycle", s.cycling)
                        put("still", s.stationary)
                        put("conf", s.confident)
                    },
                )
            }
        }
        runCatching { writeAtomicNoSync(motionFile, arr.toString().toByteArray(Charsets.UTF_8)) }
    }

    fun loadMotionSamples(
        nowSec: Double = System.currentTimeMillis() / 1000.0,
    ): List<QuietAlertGate.MotionSample> = synchronized(writeLock) {
        val cutoff = nowSec - AppConfig.QUIET_ALERT_MOTION_LOOKBACK_SECONDS
        readMotionLocked().filter { it.startSec >= cutoff }
    }

    /**
     * Записывает GPS-фикс в кольцевой in-memory `ArrayDeque` и сбрасывает на диск
     * на `Dispatchers.IO` не чаще чем раз в 15 с или при смещении ≥ 50 м (без `fsync()`).
     */
    fun recordFix(fix: LocationFilter.Fix) {
        var shouldDispatchFlush = false
        synchronized(lock) {
            fixesBuffer.addLast(fix)
            while (fixesBuffer.size > AppConfig.QUIET_ALERT_FIX_BUFFER) {
                fixesBuffer.removeFirst()
            }
            fixesDirty = true

            val nowMs = SystemClock.elapsedRealtime()
            val prevFlushed = lastFlushedFix
            val elapsedDue = lastFixFlushElapsedMs == 0L ||
                (nowMs - lastFixFlushElapsedMs) >= FIX_FLUSH_INTERVAL_MS
            val distanceDue = prevFlushed != null &&
                GeoMath.fastDistance(prevFlushed.lat, prevFlushed.lon, fix.lat, fix.lon) >= FIX_FLUSH_DISTANCE_METERS
            if ((elapsedDue || distanceDue) && !fixFlushInFlight) {
                fixFlushInFlight = true
                shouldDispatchFlush = true
            }
        }
        if (shouldDispatchFlush) {
            ioScope.launch {
                flushFixesSyncInternal()
            }
        }
    }

    /** Асинхронно сбрасывает накопленный буфер фиксов на диск (`Dispatchers.IO`). */
    fun flush() {
        val shouldDispatch = synchronized(lock) {
            if (fixesDirty && !fixFlushInFlight) {
                fixFlushInFlight = true
                true
            } else {
                false
            }
        }
        if (shouldDispatch) {
            ioScope.launch {
                flushFixesSyncInternal()
            }
        }
    }

    /** Синхронный сброс на диск (вызывать только на `Dispatchers.IO`, например из `BroadcastReceiver.goAsync`). */
    internal fun flushSync() {
        flushFixesSyncInternal()
    }

    fun loadRecentFixes(): List<LocationFilter.Fix> {
        if (!fixesHydratedFromDisk) {
            val disk = synchronized(writeLock) { readFixesFromDisk() }
            synchronized(lock) {
                if (!fixesHydratedFromDisk) {
                    if (disk.isNotEmpty()) {
                        val merged = (disk + fixesBuffer)
                            .distinctBy { it.timestampSec }
                            .sortedBy { it.timestampSec }
                            .takeLast(AppConfig.QUIET_ALERT_FIX_BUFFER)
                        fixesBuffer.clear()
                        fixesBuffer.addAll(merged)
                    }
                    fixesHydratedFromDisk = true
                }
                return fixesBuffer.toList()
            }
        }
        return synchronized(lock) { fixesBuffer.toList() }
    }

    fun lastAlertAt(
        cameraId: Int,
        nowSec: Double = System.currentTimeMillis() / 1000.0,
    ): Double? = synchronized(writeLock) {
        QuietAlertGate.pruned(readAlertsLocked(), nowSec)[cameraId]
    }

    fun recordAlert(
        cameraId: Int,
        nowSec: Double = System.currentTimeMillis() / 1000.0,
    ) = synchronized(writeLock) {
        val next = QuietAlertGate.pruned(readAlertsLocked(), nowSec).toMutableMap()
        next[cameraId] = nowSec
        val obj = buildJsonObject {
            for ((id, ts) in next) {
                put(id.toString(), ts)
            }
        }
        runCatching { writeAtomicNoSync(alertsFile, obj.toString().toByteArray(Charsets.UTF_8)) }
    }

    private fun flushFixesSyncInternal() = synchronized(writeLock) {
        val existingOnDisk = if (!fixesHydratedFromDisk) readFixesFromDisk() else null
        val snapshot: List<LocationFilter.Fix>? = synchronized(lock) {
            if (!fixesHydratedFromDisk) {
                if (!existingOnDisk.isNullOrEmpty()) {
                    val merged = (existingOnDisk + fixesBuffer)
                        .distinctBy { it.timestampSec }
                        .sortedBy { it.timestampSec }
                        .takeLast(AppConfig.QUIET_ALERT_FIX_BUFFER)
                    fixesBuffer.clear()
                    fixesBuffer.addAll(merged)
                }
                fixesHydratedFromDisk = true
            }
            fixFlushInFlight = false
            if (!fixesDirty || fixesBuffer.isEmpty()) {
                null
            } else {
                fixesDirty = false
                lastFixFlushElapsedMs = SystemClock.elapsedRealtime()
                lastFlushedFix = fixesBuffer.lastOrNull()
                fixesBuffer.toList()
            }
        }
        if (snapshot != null) {
            val arr = encodeFixes(snapshot)
            runCatching { writeAtomicNoSync(fixesFile, arr.toString().toByteArray(Charsets.UTF_8)) }
        }
    }

    private fun encodeFixes(fixes: List<LocationFilter.Fix>): JsonArray = buildJsonArray {
        for (f in fixes) {
            add(
                buildJsonObject {
                    put("lat", f.lat)
                    put("lon", f.lon)
                    put("acc", f.horizontalAccuracy)
                    put("spd", f.speed)
                    put("sacc", f.speedAccuracy)
                    put("crs", f.course)
                    put("cacc", f.courseAccuracy)
                    put("ts", f.timestampSec)
                },
            )
        }
    }

    private fun readMotionLocked(): List<QuietAlertGate.MotionSample> {
        val bytes = JsonFile.readBytesOrNull(motionFile) ?: return emptyList()
        val arr = runCatching { Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonArray }
            .getOrNull() ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val t = (o["t"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
            QuietAlertGate.MotionSample(
                startSec = t,
                automotive = (o["auto"] as? JsonPrimitive)?.booleanOrNull ?: false,
                walking = (o["walk"] as? JsonPrimitive)?.booleanOrNull ?: false,
                running = (o["run"] as? JsonPrimitive)?.booleanOrNull ?: false,
                cycling = (o["cycle"] as? JsonPrimitive)?.booleanOrNull ?: false,
                stationary = (o["still"] as? JsonPrimitive)?.booleanOrNull ?: false,
                confident = (o["conf"] as? JsonPrimitive)?.booleanOrNull ?: true,
            )
        }
    }

    private fun readFixesFromDisk(): List<LocationFilter.Fix> {
        val bytes = JsonFile.readBytesOrNull(fixesFile) ?: return emptyList()
        val arr = runCatching { Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonArray }
            .getOrNull() ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val lat = (o["lat"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
            val lon = (o["lon"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
            val acc = (o["acc"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
            val ts = (o["ts"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
            LocationFilter.Fix(
                lat = lat,
                lon = lon,
                horizontalAccuracy = acc,
                speed = (o["spd"] as? JsonPrimitive)?.doubleOrNull ?: -1.0,
                speedAccuracy = (o["sacc"] as? JsonPrimitive)?.doubleOrNull ?: -1.0,
                course = (o["crs"] as? JsonPrimitive)?.doubleOrNull ?: -1.0,
                courseAccuracy = (o["cacc"] as? JsonPrimitive)?.doubleOrNull ?: -1.0,
                timestampSec = ts,
            )
        }
    }

    private fun readAlertsLocked(): Map<Int, Double> {
        val bytes = JsonFile.readBytesOrNull(alertsFile) ?: return emptyMap()
        val obj = runCatching { Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject }
            .getOrNull() ?: return emptyMap()
        val out = HashMap<Int, Double>(obj.size)
        for ((k, v) in obj) {
            val id = k.toIntOrNull() ?: continue
            val ts = (v as? JsonPrimitive)?.doubleOrNull ?: continue
            out[id] = ts
        }
        return out
    }

    /** Атомарная запись через временный файл + `renameTo` без тяжёлого `fsync()`/`fd.sync()`. */
    private fun writeAtomicNoSync(target: File, bytes: ByteArray) {
        val parent = target.parentFile ?: return
        if (!parent.exists()) parent.mkdirs()
        val tmp = File(parent, "${target.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(bytes)
            }
            if (!tmp.renameTo(target)) {
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.delete()
                }
            }
        } catch (_: Throwable) {
            tmp.delete()
        }
    }

    companion object {
        private const val MAX_MOTION_SAMPLES = 256
        private const val FIX_FLUSH_INTERVAL_MS = 15_000L
        private const val FIX_FLUSH_DISTANCE_METERS = 50.0
        private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

/**
 * Менеджер фоновых геозон (до `AppConfig.MAX_MONITORED_CAMERA_GEOFENCES` = 99 камер +
 * 1 охранная геозона выхода для перенарезки).
 *
 * На устройствах без Google Play Services аккуратно ничего не делает (no-op).
 */
class GeofenceManager(context: Context) {
    private val appContext = context.applicationContext
    private val plan = GeofencePlan()
    private val prefs by lazy {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    val isSupported: Boolean by lazy {
        HybridLocationProvider.checkGmsAvailable(appContext)
    }

    fun hasGeofencePermissions(): Boolean =
        HybridLocationProvider.hasFineLocationPermission(appContext) &&
            HybridLocationProvider.hasBackgroundLocationPermission(appContext)

    /**
     * Обновляет набор геозон вокруг [center], только если изменился состав камер или радиус
     * (`GeofencePlan.needsRearm`).
     */
    suspend fun syncGeofences(
        center: GeoPoint,
        cameras: List<Camera>,
        radiusMeters: Double = AppConfig.ALERT_RADIUS_METERS,
    ): Boolean = withContext(Dispatchers.IO) {
        if (!isSupported || !hasGeofencePermissions()) return@withContext false

        val clampedRadius = max(MIN_GEOFENCE_RADIUS_METERS, radiusMeters)
        val selected = cameras
            .map { cam -> cam to GeoMath.fastDistance(center.lat, center.lon, cam.lat, cam.lon) }
            .sortedBy { it.second }
            .take(AppConfig.MAX_MONITORED_CAMERA_GEOFENCES)
            .map { it.first }

        if (selected.isEmpty()) {
            removeAll()
            return@withContext true
        }

        if (!plan.needsRearm(selected, clampedRadius)) {
            return@withContext true
        }

        val geofences = ArrayList<Geofence>(selected.size + 1)
        for (cam in selected) {
            geofences.add(
                Geofence.Builder()
                    .setRequestId("$CAMERA_GEOFENCE_PREFIX${cam.id}")
                    .setCircularRegion(cam.lat, cam.lon, clampedRadius.toFloat())
                    .setExpirationDuration(Geofence.NEVER_EXPIRE)
                    .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER)
                    .build(),
            )
        }

        // Охранная геозона выхода — срабатывает, когда водитель уехал из окна 99 камер.
        val farthest = selected.maxOf { GeoMath.fastDistance(center.lat, center.lon, it.lat, it.lon) }
        val retileRadius = (farthest * 0.5)
            .coerceIn(AppConfig.RETILE_MIN_DISTANCE_METERS, AppConfig.RETILE_DISTANCE_METERS)
        geofences.add(
            Geofence.Builder()
                .setRequestId(RETILE_GEOFENCE_ID)
                .setCircularRegion(center.lat, center.lon, retileRadius.toFloat())
                .setExpirationDuration(Geofence.NEVER_EXPIRE)
                .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_EXIT)
                .build(),
        )

        val request = GeofencingRequest.Builder()
            .setInitialTrigger(0) // Не штормим уведомлениями при постановке на парковке.
            .addGeofences(geofences)
            .build()

        val client = LocationServices.getGeofencingClient(appContext)
        val pendingIntent = geofencePendingIntent(appContext)

        awaitTaskBoolean { cb ->
            try {
                client.removeGeofences(pendingIntent)
                    .addOnCompleteListener { cb(true) }
            } catch (_: SecurityException) {
                cb(false)
            } catch (_: Throwable) {
                cb(false)
            }
        }

        val added = awaitTaskBoolean { cb ->
            try {
                client.addGeofences(request, pendingIntent)
                    .addOnSuccessListener { cb(true) }
                    .addOnFailureListener { cb(false) }
                    .addOnCanceledListener { cb(false) }
            } catch (_: SecurityException) {
                cb(false)
            } catch (_: Throwable) {
                cb(false)
            }
        }

        if (added) {
            plan.arm(selected, clampedRadius)
            saveLastCenter(center, clampedRadius)
        }
        added
    }

    suspend fun clearAll() = removeAll()

    suspend fun removeAll() = withContext(Dispatchers.IO) {
        plan.disarm()
        if (!isSupported) return@withContext
        val client = LocationServices.getGeofencingClient(appContext)
        val pendingIntent = geofencePendingIntent(appContext)
        awaitTaskBoolean { cb ->
            try {
                client.removeGeofences(pendingIntent)
                    .addOnCompleteListener { cb(true) }
            } catch (_: Throwable) {
                cb(false)
            }
        }
    }

    fun lastSavedCenter(): Pair<GeoPoint, Double>? {
        if (!prefs.contains(KEY_LAST_LAT) || !prefs.contains(KEY_LAST_LON)) return null
        val lat = Double.fromBits(prefs.getLong(KEY_LAST_LAT, 0L))
        val lon = Double.fromBits(prefs.getLong(KEY_LAST_LON, 0L))
        val rad = Double.fromBits(prefs.getLong(KEY_LAST_RADIUS, AppConfig.ALERT_RADIUS_METERS.toRawBits()))
        val pt = GeoPoint(lat, lon)
        return if (pt.isValid) pt to rad else null
    }

    private fun saveLastCenter(center: GeoPoint, radiusMeters: Double) {
        prefs.edit()
            .putLong(KEY_LAST_LAT, center.lat.toRawBits())
            .putLong(KEY_LAST_LON, center.lon.toRawBits())
            .putLong(KEY_LAST_RADIUS, radiusMeters.toRawBits())
            .apply()
    }

    private suspend fun awaitTaskBoolean(starter: ((Boolean) -> Unit) -> Unit): Boolean =
        suspendCancellableCoroutine { cont ->
            starter { ok ->
                if (cont.isActive) cont.resume(ok)
            }
        }

    companion object {
        const val CAMERA_GEOFENCE_PREFIX = "cam_"
        const val RETILE_GEOFENCE_ID = "radarmap_retile_exit"
        private const val MIN_GEOFENCE_RADIUS_METERS = 100.0
        private const val PREFS_NAME = "radarmap_geofences_meta"
        private const val KEY_LAST_LAT = "last_lat"
        private const val KEY_LAST_LON = "last_lon"
        private const val KEY_LAST_RADIUS = "last_radius"
        private const val GEOFENCE_REQ_CODE = 4201

        fun geofencePendingIntent(context: Context): PendingIntent {
            val intent = Intent(context.applicationContext, GeofenceBroadcastReceiver::class.java)
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            return PendingIntent.getBroadcast(context.applicationContext, GEOFENCE_REQ_CODE, intent, flags)
        }
    }
}

/** Приёмник событий входа в геозоны камер и выхода из охранной геозоны перенарезки. */
class GeofenceBroadcastReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        val event = runCatching { GeofencingEvent.fromIntent(intent) }.getOrNull() ?: return
        if (event.hasError()) return

        val transition = event.geofenceTransition
        val triggering = event.triggeringGeofences.orEmpty()
        if (triggering.isEmpty()) return

        val pending = goAsync()
        val appContext = context.applicationContext
        val loc = event.triggeringLocation
        receiverScope.launch {
            try {
                if (loc != null) {
                    val motionStore = MotionLogStore(appContext)
                    motionStore.recordFix(loc.toDomainFix())
                    motionStore.flushSync()
                }

                val cameraIds = ArrayList<Int>()
                var needsRetile = false
                for (gf in triggering) {
                    val id = gf.requestId
                    if (id == GeofenceManager.RETILE_GEOFENCE_ID && transition == Geofence.GEOFENCE_TRANSITION_EXIT) {
                        needsRetile = true
                    } else if (id.startsWith(GeofenceManager.CAMERA_GEOFENCE_PREFIX) &&
                        transition == Geofence.GEOFENCE_TRANSITION_ENTER
                    ) {
                        id.removePrefix(GeofenceManager.CAMERA_GEOFENCE_PREFIX).toIntOrNull()?.let { cameraIds.add(it) }
                    }
                }

                val workManager = runCatching { WorkManager.getInstance(appContext) }.getOrNull() ?: return@launch

                if (cameraIds.isNotEmpty()) {
                    val data = workDataOf(
                        QuietAlertWorker.KEY_ACTION to QuietAlertWorker.ACTION_CAMERA_ENTER,
                        QuietAlertWorker.KEY_CAMERA_IDS to cameraIds.toIntArray(),
                        QuietAlertWorker.KEY_LAT to (loc?.latitude ?: Double.NaN),
                        QuietAlertWorker.KEY_LON to (loc?.longitude ?: Double.NaN),
                    )
                    val req = OneTimeWorkRequestBuilder<QuietAlertWorker>()
                        .setInputData(data)
                        .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                        .build()
                    workManager.enqueue(req)
                }

                if (needsRetile) {
                    val data = workDataOf(
                        QuietAlertWorker.KEY_ACTION to QuietAlertWorker.ACTION_REARM,
                        QuietAlertWorker.KEY_LAT to (loc?.latitude ?: Double.NaN),
                        QuietAlertWorker.KEY_LON to (loc?.longitude ?: Double.NaN),
                    )
                    val req = OneTimeWorkRequestBuilder<QuietAlertWorker>()
                        .setInputData(data)
                        .build()
                    workManager.enqueue(req)
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

/**
 * Экспедированный `CoroutineWorker` тихого фона:
 * - оценивает `QuietAlertGate.decide(...)` по сохранённому `MotionLogStore`, последним GPS-фиксам,
 *   тихим зонам (Дом/Работа) и статусу CarLink перед показом уведомления,
 * - перенарезает 99 геозон при выходе за охранную границу и после перезагрузки телефона.
 */
class QuietAlertWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notifier = NotificationController(applicationContext)
        val notification = notifier.buildBackgroundWorkNotification()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ForegroundInfo(
                NotificationController.ID_BACKGROUND_WORK,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE,
            )
        } else {
            ForegroundInfo(NotificationController.ID_BACKGROUND_WORK, notification)
        }
    }

    override suspend fun doWork(): Result {
        val action = inputData.getString(KEY_ACTION) ?: return Result.success()
        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        return try {
            when (action) {
                ACTION_REARM -> handleRearm(workerScope)
                ACTION_CAMERA_ENTER -> handleCameraEnter(workerScope)
                else -> Unit
            }
            Result.success()
        } catch (_: Exception) {
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
        } finally {
            workerScope.cancel()
        }
    }

    private suspend fun handleRearm(workerScope: CoroutineScope) {
        val runtime = applicationContext as? HeadlessRuntimeProvider
        val settings = runtime?.sharedSettings ?: AppSettings(applicationContext, workerScope)
        val currentSettings = settings.snapshot()

        val geofenceManager = GeofenceManager(applicationContext)
        if (currentSettings.backgroundAlertMode == BackgroundAlertMode.OFF) {
            geofenceManager.clearAll()
            return
        }
        if (!geofenceManager.isSupported || !geofenceManager.hasGeofencePermissions()) return

        val lat = inputData.getDouble(KEY_LAT, Double.NaN)
        val lon = inputData.getDouble(KEY_LON, Double.NaN)
        val saved = geofenceManager.lastSavedCenter()
        val center = when {
            lat.isFinite() && lon.isFinite() -> GeoPoint(lat, lon)
            else -> HybridLocationProvider(applicationContext).lastKnownFix()?.coordinate ?: saved?.first
        } ?: return

        val radius = saved?.second ?: AppConfig.ALERT_RADIUS_METERS
        val storage = runtime?.sharedStorage ?: Storage(applicationContext)
        val cameraStore = runtime?.sharedCameraStore ?: CameraStore(applicationContext, storage)
        if (!cameraStore.isLoaded.value) {
            cameraStore.loadInitial()
        }
        val nearest = cameraStore.nearestCameras(center, AppConfig.MAX_MONITORED_CAMERA_GEOFENCES)
        geofenceManager.syncGeofences(center, nearest, radius)
    }

    private suspend fun handleCameraEnter(workerScope: CoroutineScope) {
        // Если активная поездка уже идёт — голос и экран обрабатывает LocationEngine.
        if (DrivingServiceBridge.isTripActive()) return

        val runtime = applicationContext as? HeadlessRuntimeProvider
        val settings = runtime?.sharedSettings ?: AppSettings(applicationContext, workerScope)
        val currentSettings = settings.snapshot()

        if (currentSettings.backgroundAlertMode == BackgroundAlertMode.OFF) return

        val cameraIds = inputData.getIntArray(KEY_CAMERA_IDS) ?: return
        if (cameraIds.isEmpty()) return

        val storage = runtime?.sharedStorage ?: Storage(applicationContext)
        val cameraStore = runtime?.sharedCameraStore ?: CameraStore(applicationContext, storage)
        if (!cameraStore.isLoaded.value) {
            cameraStore.loadInitial()
        }
        val byId = cameraStore.cameras.value.associateBy { it.id }

        val placesStore = runtime?.sharedUserStore ?: UserPlacesAndCarStore(applicationContext, workerScope)
        placesStore.loadInitial()
        val quietZones = buildList {
            addAll(placesStore.quietZones())
            currentSettings.homePlace?.coordinate?.let { add(it) }
            currentSettings.workPlace?.coordinate?.let { add(it) }
        }

        val motionStore = MotionLogStore(applicationContext)
        val nowSec = System.currentTimeMillis() / 1000.0
        val motion = QuietAlertGate.motion(motionStore.loadMotionSamples(nowSec), nowSec)
        val fixes = motionStore.loadRecentFixes()
        val requiresCarLink = currentSettings.tripStartMode == TripStartMode.CAR_ONLY
        val carLinked = CarLinkStateCache.isLinked(applicationContext)
        val notifier = NotificationController(applicationContext)

        val trigLat = inputData.getDouble(KEY_LAT, Double.NaN)
        val trigLon = inputData.getDouble(KEY_LON, Double.NaN)
        val trigCoord = if (trigLat.isFinite() && trigLon.isFinite()) GeoPoint(trigLat, trigLon) else fixes.lastOrNull()?.coordinate

        for (camId in cameraIds) {
            val cam = byId[camId] ?: continue
            if (currentSettings.backgroundAlertMode == BackgroundAlertMode.RADARS_ONLY && !isRadarKind(cam.kind)) {
                continue
            }

            val situation = QuietAlertGate.Situation(
                nowSec = nowSec,
                cameraLat = cam.lat,
                cameraLon = cam.lon,
                radius = AppConfig.ALERT_RADIUS_METERS,
                fixes = fixes,
                motion = motion,
                quietZones = quietZones,
                lastNotifiedAtSec = motionStore.lastAlertAt(cam.id, nowSec),
                requiresCarLink = requiresCarLink,
                carLinked = carLinked,
            )

            if (QuietAlertGate.decide(situation) is QuietAlertGate.Decision.Notify) {
                motionStore.recordAlert(cam.id, nowSec)
                val dist = trigCoord?.let { GeoMath.fastDistance(it.lat, it.lon, cam.lat, cam.lon) }
                    ?: AppConfig.ALERT_RADIUS_METERS
                notifier.showCameraApproaching(
                    camera = cam,
                    distanceMeters = dist.roundToInt(),
                    limitKmh = null,
                    quietMode = true,
                    lockScreenPrivate = currentSettings.lockScreenPrivate,
                )
            }
        }
    }

    private fun isRadarKind(kind: CameraType): Boolean = when (kind) {
        CameraType.StationaryRadar,
        CameraType.IntelligentRadar,
        CameraType.MobileRadar,
        CameraType.Tripod,
        -> true
        else -> false
    }

    companion object {
        const val KEY_ACTION = "action"
        const val KEY_CAMERA_IDS = "camera_ids"
        const val KEY_LAT = "lat"
        const val KEY_LON = "lon"

        const val ACTION_CAMERA_ENTER = "camera_enter"
        const val ACTION_REARM = "rearm"
        private const val MAX_RETRY_ATTEMPTS = 3
    }
}

/** Перепостановка геозон и датчика движения после перезагрузки телефона или обновления приложения. */
class BootAndPackageReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return

        val appContext = context.applicationContext
        val req = OneTimeWorkRequestBuilder<QuietAlertWorker>()
            .setInputData(workDataOf(QuietAlertWorker.KEY_ACTION to QuietAlertWorker.ACTION_REARM))
            .build()
        runCatching { WorkManager.getInstance(appContext).enqueue(req) }

        val modeName = CarLinkStateCache.tripStartModeName(appContext)
        val usesMotion = modeName == null ||
            modeName == TripStartMode.AUTO.name ||
            modeName == TripStartMode.SMART.name
        if (usesMotion) {
            runCatching { MotionActivityService(appContext).start() }
        }
        ReminderWorker.schedule(appContext)
    }
}
