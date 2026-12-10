package uz.radarmap.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import uz.radarmap.domain.Camera
import uz.radarmap.domain.EnergyEntry
import uz.radarmap.domain.FamilyRecipient
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.LifetimeStats
import uz.radarmap.domain.MaintenanceItem
import uz.radarmap.domain.ParkedCar
import uz.radarmap.domain.PassedCamera
import uz.radarmap.domain.ReceivedFine
import uz.radarmap.domain.TripBackup
import uz.radarmap.domain.TripBackupMerge
import uz.radarmap.domain.TripDay
import uz.radarmap.domain.TripDayBook
import uz.radarmap.domain.TripHistory
import uz.radarmap.domain.TripMerge
import uz.radarmap.domain.TripRecord
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

private val storeJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

/**
 * Поштучное чтение JSON-массива: одна битая запись не уничтожает весь файл пользователя
 * (зеркало `LossyArray` из iOS RadarMap).
 */
private fun <T> decodeLossyList(bytes: ByteArray, elementSerializer: KSerializer<T>): List<T> {
    val text = bytes.toString(Charsets.UTF_8)
    val fast = runCatching { storeJson.decodeFromString(ListSerializer(elementSerializer), text) }.getOrNull()
    if (fast != null) return fast

    val root = runCatching { storeJson.parseToJsonElement(text) as? JsonArray }.getOrNull() ?: return emptyList()
    val out = ArrayList<T>(root.size)
    for (item in root) {
        runCatching { storeJson.decodeFromJsonElement(elementSerializer, item) }.getOrNull()?.let { out.add(it) }
    }
    return out
}

/**
 * Локальное хранилище поездок, постоянных дневных сводок, пожизненных счётчиков и точки парковки.
 *
 * Инвариант: `trip_days.json` обновляется ТОЛЬКО хирургически (`TripDayBook.folded` / `unfolded` /
 * `replaced`) и НИКОГДА не пересобирается из обрезанной 30-дневной истории поездок.
 */
class TripStore internal constructor(
    baseDir: File,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val appContext: Context? = null,
) {
    constructor(
        context: Context,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    ) : this(context.applicationContext.filesDir, scope, context.applicationContext)

    private val mutex = Mutex()

    private val tripsDir = File(baseDir, "trips")
    private val daysFile = File(baseDir, "trip_days.json")
    private val lifetimeFile = File(baseDir, "lifetime_stats.json")
    private val parkedCarFile = File(baseDir, "parked_car.json")

    private val _history = MutableStateFlow<List<TripRecord>>(emptyList())
    val history: StateFlow<List<TripRecord>> = _history.asStateFlow()

    private val _days = MutableStateFlow<List<TripDay>>(emptyList())
    val days: StateFlow<List<TripDay>> = _days.asStateFlow()

    private val _lifetime = MutableStateFlow(LifetimeStats())
    val lifetime: StateFlow<LifetimeStats> = _lifetime.asStateFlow()

    private val _parkedCar = MutableStateFlow<ParkedCar?>(null)
    val parkedCar: StateFlow<ParkedCar?> = _parkedCar.asStateFlow()

    private val _isLoaded = MutableStateFlow(false)
    val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()

    private var loaded = false

    init {
        scope.launch { loadInitial() }
    }

    suspend fun loadInitial() = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
        }
    }

    suspend fun recordTrip(
        trip: TripRecord,
        nowEpochSec: Double = System.currentTimeMillis() / 1000.0,
        endedManually: Boolean = false,
        stopNearSavedPlace: Boolean = false,
        stopAtDestination: Boolean = false,
        stopId: String = UUID.randomUUID().toString(),
        zone: ZoneId = ZoneId.systemDefault(),
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val existing = _history.value
            if (existing.any { it.id == trip.id }) return@withLock

            val mergeTarget = existing.firstOrNull()?.takeIf { last ->
                TripMerge.shouldMerge(
                    previous = last,
                    next = trip,
                    endedManually = endedManually,
                    stopNearSavedPlace = stopNearSavedPlace,
                    stopAtDestination = stopAtDestination,
                    zone = zone,
                )
            }

            val (nextHistory, nextDays, nextLifetime) = if (mergeTarget != null) {
                val merged = TripMerge.merged(mergeTarget, trip, stopId)
                val mergedHistory = TripHistory.pruned(
                    listOf(merged) + existing.filterNot { it.id == mergeTarget.id },
                    nowEpochSec,
                )
                val mergedDays = if (TripDayBook.rowKey(mergeTarget, _days.value, zone) != null) {
                    TripDayBook.replaced(
                        olds = listOf(mergeTarget),
                        news = listOf(merged),
                        inDays = _days.value,
                        zone = zone,
                    )
                } else {
                    TripDayBook.folded(trip, _days.value, zone)
                }
                val mergedLifetime = _lifetime.value.recordingContinuation(trip)
                Triple(mergedHistory, mergedDays, mergedLifetime)
            } else {
                Triple(
                    TripHistory.pruned(listOf(trip) + existing, nowEpochSec),
                    TripDayBook.folded(trip, _days.value, zone),
                    _lifetime.value.recording(trip),
                )
            }

            persistMonthlyHistoryLocked(nextHistory)
            persistDaysLocked(nextDays)
            persistLifetimeLocked(nextLifetime)

            _history.value = nextHistory
            _days.value = nextDays
            _lifetime.value = nextLifetime
            LocalAutoBackup.notifySystemBackup(appContext)
        }
    }

    suspend fun deleteTrip(tripId: Double) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val current = _history.value
            val target = current.firstOrNull { it.id == tripId } ?: return@withLock
            val nextHistory = current.filterNot { it.id == tripId }
            val nextDays = TripDayBook.unfolded(target, _days.value)

            persistMonthlyHistoryLocked(nextHistory)
            persistDaysLocked(nextDays)

            _history.value = nextHistory
            _days.value = nextDays
            LocalAutoBackup.notifySystemBackup(appContext)
        }
    }

    suspend fun mergeTrips(
        olderId: Double,
        newerId: Double,
        stopId: String = UUID.randomUUID().toString(),
    ): TripRecord? = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            if (olderId == newerId) return@withLock null
            val current = _history.value
            val first = current.firstOrNull { it.id == olderId } ?: return@withLock null
            val second = current.firstOrNull { it.id == newerId } ?: return@withLock null
            val (older, newer) = if (first.startedAtEpochSec <= second.startedAtEpochSec) {
                first to second
            } else {
                second to first
            }

            val merged = TripMerge.merged(older, newer, stopId)
            val nextHistory = (current.filterNot { it.id == older.id || it.id == newer.id } + merged)
                .sortedByDescending { it.startedAtEpochSec }
            val nextDays = TripDayBook.replaced(
                olds = listOf(older, newer),
                news = listOf(merged),
                inDays = _days.value,
            )

            persistMonthlyHistoryLocked(nextHistory)
            persistDaysLocked(nextDays)

            _history.value = nextHistory
            _days.value = nextDays
            LocalAutoBackup.notifySystemBackup(appContext)
            merged
        }
    }

    suspend fun setFineOutcome(
        tripId: Double,
        passId: String,
        outcome: PassedCamera.FineOutcome,
        receiptId: String? = null,
        amount: Double? = null,
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val current = _history.value
            val oldTrip = current.firstOrNull { it.id == tripId } ?: return@withLock
            val nextHistory = TripHistory.settingFineOutcome(
                history = current,
                tripId = tripId,
                passId = passId,
                outcome = outcome,
                receiptId = receiptId,
                amount = amount,
            )
            val newTrip = nextHistory.firstOrNull { it.id == tripId } ?: return@withLock
            if (oldTrip == newTrip) return@withLock

            val nextDays = TripDayBook.replaced(
                olds = listOf(oldTrip),
                news = listOf(newTrip),
                inDays = _days.value,
            )

            persistMonthlyHistoryLocked(nextHistory)
            persistDaysLocked(nextDays)

            _history.value = nextHistory
            _days.value = nextDays
            LocalAutoBackup.notifySystemBackup(appContext)
        }
    }

    suspend fun updateAfterSpeed(passId: String, speedAfterKmh: Double) = withContext(Dispatchers.IO) {
        if (!speedAfterKmh.isFinite() || speedAfterKmh < 0.0) return@withContext
        mutex.withLock {
            ensureLoadedLocked()
            val current = _history.value
            var changed = false
            val nextHistory = current.map { trip ->
                if (trip.passed.none { it.id == passId }) return@map trip
                changed = true
                trip.copy(
                    passed = trip.passed.map { pass ->
                        if (pass.id == passId) pass.copy(speedAfterKmh = speedAfterKmh) else pass
                    },
                )
            }
            if (!changed) return@withLock
            persistMonthlyHistoryLocked(nextHistory)
            _history.value = nextHistory
        }
    }

    suspend fun exportBackup(
        appVersion: String,
        customCameras: List<Camera> = emptyList(),
        hiddenIds: Set<Int> = emptySet(),
    ): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val backup = TripBackup(
                app = TripBackup.MARKER,
                schema = TripBackup.CURRENT_SCHEMA,
                createdAt = System.currentTimeMillis() / 1000.0,
                appVersion = appVersion,
                history = _history.value,
                days = _days.value,
                lifetime = _lifetime.value,
                customCameras = customCameras,
                hiddenCameraIds = hiddenIds.sorted(),
            )
            backup.toIosCompatibleJson(storeJson)
        }
    }

    suspend fun importBackupJson(
        json: String,
        customCameras: List<Camera> = emptyList(),
        hiddenIds: Set<Int> = emptySet(),
    ): TripBackupMerge.Result? = withContext(Dispatchers.IO) {
        val backup = runCatching { TripBackup.fromJson(json, storeJson) }.getOrNull()
            ?: return@withContext null
        if (!backup.isReadable) return@withContext null

        mutex.withLock {
            ensureLoadedLocked()
            val merged = TripBackupMerge.merge(
                backup = backup,
                history = _history.value,
                days = _days.value,
                lifetime = _lifetime.value,
                customCameras = customCameras,
                hiddenCameraIds = hiddenIds,
            )
            persistMonthlyHistoryLocked(merged.history)
            persistDaysLocked(merged.days)
            persistLifetimeLocked(merged.lifetime)

            _history.value = merged.history
            _days.value = merged.days
            _lifetime.value = merged.lifetime
            LocalAutoBackup.notifySystemBackup(appContext)
            merged
        }
    }

    suspend fun setParkedCar(car: ParkedCar?) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            if (car == null) {
                if (parkedCarFile.exists()) parkedCarFile.delete()
            } else {
                val bytes = storeJson.encodeToString(ParkedCar.serializer(), car).toByteArray(Charsets.UTF_8)
                JsonFile.writeAtomic(parkedCarFile, bytes)
            }
            _parkedCar.value = car
        }
    }

    suspend fun eraseAll() = withContext(Dispatchers.IO) {
        mutex.withLock {
            tripsDir.listFiles()?.forEach { it.delete() }
            if (daysFile.exists()) daysFile.delete()
            if (lifetimeFile.exists()) lifetimeFile.delete()
            if (parkedCarFile.exists()) parkedCarFile.delete()

            _history.value = emptyList()
            _days.value = emptyList()
            _lifetime.value = LifetimeStats()
            _parkedCar.value = null
            loaded = true
            _isLoaded.value = true
        }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        val loadedTrips = readMonthlyHistoryLocked()
        val nowSec = System.currentTimeMillis() / 1000.0
        val prunedTrips = TripHistory.pruned(loadedTrips, nowSec)

        val loadedDays = JsonFile.readBytesOrNull(daysFile)
            ?.let { decodeLossyList(it, TripDay.serializer()).sortedByDescending { d -> d.dayEpochSec } }
            ?: if (loadedTrips.isNotEmpty()) TripDayBook.rebuilt(loadedTrips) else emptyList()

        val loadedLifetime = JsonFile.readBytesOrNull(lifetimeFile)
            ?.let { runCatching { storeJson.decodeFromString(LifetimeStats.serializer(), it.toString(Charsets.UTF_8)) }.getOrNull() }
            ?: LifetimeStats()

        val loadedParked = JsonFile.readBytesOrNull(parkedCarFile)
            ?.let { runCatching { storeJson.decodeFromString(ParkedCar.serializer(), it.toString(Charsets.UTF_8)) }.getOrNull() }

        _history.value = prunedTrips
        _days.value = loadedDays
        _lifetime.value = loadedLifetime
        _parkedCar.value = loadedParked
        loaded = true
        _isLoaded.value = true
    }

    private fun readMonthlyHistoryLocked(): List<TripRecord> {
        if (!tripsDir.isDirectory) return emptyList()
        val files = tripsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()
        val byId = LinkedHashMap<Double, TripRecord>()
        for (file in files.sortedByDescending { it.name }) {
            val bytes = JsonFile.readBytesOrNull(file) ?: continue
            for (rec in decodeLossyList(bytes, TripRecord.serializer())) {
                byId.putIfAbsent(rec.id, rec)
            }
        }
        return byId.values.sortedByDescending { it.startedAtEpochSec }
    }

    private fun persistMonthlyHistoryLocked(records: List<TripRecord>) {
        if (!tripsDir.exists()) tripsDir.mkdirs()
        val byMonth = records.groupBy { monthFileName(it.startedAtEpochSec) }
        val activeNames = HashSet<String>(byMonth.size)
        for ((fileName, monthRecords) in byMonth) {
            activeNames.add(fileName)
            val bytes = storeJson.encodeToString(
                ListSerializer(TripRecord.serializer()),
                monthRecords.sortedByDescending { it.startedAtEpochSec },
            ).toByteArray(Charsets.UTF_8)
            JsonFile.writeAtomic(File(tripsDir, fileName), bytes)
        }
        tripsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }?.forEach { file ->
            if (file.name !in activeNames) file.delete()
        }
    }

    private fun persistDaysLocked(days: List<TripDay>) {
        val bytes = storeJson.encodeToString(ListSerializer(TripDay.serializer()), days).toByteArray(Charsets.UTF_8)
        JsonFile.writeAtomic(daysFile, bytes)
    }

    private fun persistLifetimeLocked(stats: LifetimeStats) {
        val bytes = storeJson.encodeToString(LifetimeStats.serializer(), stats).toByteArray(Charsets.UTF_8)
        JsonFile.writeAtomic(lifetimeFile, bytes)
    }

    companion object {
        private val monthFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM", Locale.US)

        fun monthFileName(epochSec: Double, zone: ZoneId = ZoneId.systemDefault()): String {
            val ym = Instant.ofEpochSecond(epochSec.toLong()).atZone(zone).format(monthFormatter)
            return "$ym.json"
        }
    }
}

/**
 * Локальное хранилище пришедших штрафов (`filesDir/received_fines.json`).
 * Никогда не отправляется в сеть и не хранит госномер.
 */
class FineStore(
    context: Context,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private val file = File(appContext.filesDir, "received_fines.json")

    private val _fines = MutableStateFlow<List<ReceivedFine>>(emptyList())
    val fines: StateFlow<List<ReceivedFine>> = _fines.asStateFlow()

    private var loaded = false

    init {
        scope.launch { loadInitial() }
    }

    suspend fun loadInitial() = withContext(Dispatchers.IO) {
        mutex.withLock { ensureLoadedLocked() }
    }

    fun fineById(id: String): ReceivedFine? = _fines.value.firstOrNull { it.id == id }

    suspend fun addOrUpdate(fine: ReceivedFine) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val next = (_fines.value.filterNot { it.id == fine.id } + fine)
                .sortedByDescending { it.violationAtEpochSec ?: it.addedAtEpochSec }
            persistLocked(next)
            _fines.value = next
        }
    }

    suspend fun markPaid(
        id: String,
        nowEpochSec: Double = System.currentTimeMillis() / 1000.0,
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            var changed = false
            val next = _fines.value.map { fine ->
                if (fine.id != id) {
                    fine
                } else {
                    changed = true
                    fine.copy(paidAtEpochSec = nowEpochSec, reminderAtEpochSec = null)
                }
            }
            if (!changed) return@withLock
            persistLocked(next)
            _fines.value = next
        }
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val next = _fines.value.filterNot { it.id == id }
            if (next.size == _fines.value.size) return@withLock
            persistLocked(next)
            _fines.value = next
        }
    }

    suspend fun eraseAll() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (file.exists()) file.delete()
            _fines.value = emptyList()
            loaded = true
        }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        val disk = JsonFile.readBytesOrNull(file)
            ?.let { decodeLossyList(it, ReceivedFine.serializer()) }
            ?.sortedByDescending { it.violationAtEpochSec ?: it.addedAtEpochSec }
            ?: emptyList()
        _fines.value = disk
        loaded = true
    }

    private fun persistLocked(items: List<ReceivedFine>) {
        val bytes = storeJson.encodeToString(ListSerializer(ReceivedFine.serializer()), items).toByteArray(Charsets.UTF_8)
        JsonFile.writeAtomic(file, bytes)
    }
}

/**
 * Локальное хранилище сохранённых мест (`uz.radarmap.domain.SavedPlace`),
 * журнала заправок/зарядок (`EnergyEntry`), регламента ТО (`MaintenanceItem`),
 * близких для отправки ETA (`FamilyRecipient`) и недавних поисковых запросов.
 */
class UserPlacesAndCarStore(
    context: Context,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val appContext = context.applicationContext
    private val mutex = Mutex()

    private val placesFile = File(appContext.filesDir, "saved_places.json")
    private val energyFile = File(appContext.filesDir, "energy_journal.json")
    private val maintenanceFile = File(appContext.filesDir, "maintenance.json")
    private val familyFile = File(appContext.filesDir, "family.json")
    private val recentSearchesFile = File(appContext.filesDir, "recent_searches.json")

    private val _places = MutableStateFlow<List<uz.radarmap.domain.SavedPlace>>(emptyList())
    val places: StateFlow<List<uz.radarmap.domain.SavedPlace>> = _places.asStateFlow()

    private val _energyEntries = MutableStateFlow<List<EnergyEntry>>(emptyList())
    val energyEntries: StateFlow<List<EnergyEntry>> = _energyEntries.asStateFlow()

    private val _maintenanceItems = MutableStateFlow<List<MaintenanceItem>>(emptyList())
    val maintenanceItems: StateFlow<List<MaintenanceItem>> = _maintenanceItems.asStateFlow()

    private val _familyRecipients = MutableStateFlow<List<FamilyRecipient>>(emptyList())
    val familyRecipients: StateFlow<List<FamilyRecipient>> = _familyRecipients.asStateFlow()

    private val _recentSearches = MutableStateFlow<List<String>>(emptyList())
    val recentSearches: StateFlow<List<String>> = _recentSearches.asStateFlow()

    val home: uz.radarmap.domain.SavedPlace?
        get() = _places.value.firstOrNull { it.kind == KIND_HOME }

    val work: uz.radarmap.domain.SavedPlace?
        get() = _places.value.firstOrNull { it.kind == KIND_WORK }

    val favorites: List<uz.radarmap.domain.SavedPlace>
        get() = _places.value.filter { it.kind == KIND_FAVORITE }

    fun quietZones(): List<GeoPoint> = listOfNotNull(home?.coordinate, work?.coordinate)

    private var loaded = false

    init {
        scope.launch { loadInitial() }
    }

    suspend fun loadInitial() = withContext(Dispatchers.IO) {
        mutex.withLock { ensureLoadedLocked() }
    }

    // --- Места (Дом / Работа / Избранное) ---

    suspend fun addOrUpdatePlace(place: uz.radarmap.domain.SavedPlace) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val cleaned = _places.value.filterNot { existing ->
                existing.id == place.id ||
                    (place.kind == KIND_HOME && existing.kind == KIND_HOME) ||
                    (place.kind == KIND_WORK && existing.kind == KIND_WORK)
            }
            val next = cleaned + place
            persistListLocked(placesFile, uz.radarmap.domain.SavedPlace.serializer(), next)
            _places.value = next
        }
    }

    suspend fun setHome(place: uz.radarmap.domain.SavedPlace?) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val without = _places.value.filterNot { it.kind == KIND_HOME || (place != null && it.id == place.id) }
            val next = if (place == null) without else listOf(place.copy(kind = KIND_HOME)) + without
            persistListLocked(placesFile, uz.radarmap.domain.SavedPlace.serializer(), next)
            _places.value = next
        }
    }

    suspend fun setWork(place: uz.radarmap.domain.SavedPlace?) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val without = _places.value.filterNot { it.kind == KIND_WORK || (place != null && it.id == place.id) }
            val next = if (place == null) without else without + place.copy(kind = KIND_WORK)
            persistListLocked(placesFile, uz.radarmap.domain.SavedPlace.serializer(), next)
            _places.value = next
        }
    }

    suspend fun removePlace(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val next = _places.value.filterNot { it.id == id }
            if (next.size == _places.value.size) return@withLock
            persistListLocked(placesFile, uz.radarmap.domain.SavedPlace.serializer(), next)
            _places.value = next
        }
    }

    // --- Журнал заправок / зарядок ---

    suspend fun addOrUpdateEnergy(entry: EnergyEntry) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val next = (_energyEntries.value.filterNot { it.id == entry.id } + entry)
                .sortedByDescending { it.dateEpochSec }
            persistListLocked(energyFile, EnergyEntry.serializer(), next)
            _energyEntries.value = next
        }
    }

    suspend fun removeEnergy(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val next = _energyEntries.value.filterNot { it.id == id }
            if (next.size == _energyEntries.value.size) return@withLock
            persistListLocked(energyFile, EnergyEntry.serializer(), next)
            _energyEntries.value = next
        }
    }

    // --- Регламент ТО ---

    suspend fun addOrUpdateMaintenance(item: MaintenanceItem) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val existing = _maintenanceItems.value
            val idx = existing.indexOfFirst { it.id == item.id }
            val next = if (idx >= 0) {
                existing.toMutableList().apply { set(idx, item) }
            } else {
                existing + item
            }
            persistListLocked(maintenanceFile, MaintenanceItem.serializer(), next)
            _maintenanceItems.value = next
        }
    }

    suspend fun removeMaintenance(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val next = _maintenanceItems.value.filterNot { it.id == id }
            if (next.size == _maintenanceItems.value.size) return@withLock
            persistListLocked(maintenanceFile, MaintenanceItem.serializer(), next)
            _maintenanceItems.value = next
        }
    }

    // --- Семья (получатели ETA) ---

    suspend fun addOrUpdateFamily(recipient: FamilyRecipient) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val existing = _familyRecipients.value
            val idx = existing.indexOfFirst { it.id == recipient.id }
            val next = if (idx >= 0) {
                existing.toMutableList().apply { set(idx, recipient) }
            } else {
                existing + recipient
            }
            persistListLocked(familyFile, FamilyRecipient.serializer(), next)
            _familyRecipients.value = next
        }
    }

    suspend fun removeFamily(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val next = _familyRecipients.value.filterNot { it.id == id }
            if (next.size == _familyRecipients.value.size) return@withLock
            persistListLocked(familyFile, FamilyRecipient.serializer(), next)
            _familyRecipients.value = next
        }
    }

    // --- Недавние запросы поиска ---

    suspend fun addRecentSearch(query: String) = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty()) return@withContext
        mutex.withLock {
            ensureLoadedLocked()
            val next = (listOf(clean) + _recentSearches.value.filterNot { it.equals(clean, ignoreCase = true) })
                .take(MAX_RECENT_SEARCHES)
            persistListLocked(recentSearchesFile, String.serializer(), next)
            _recentSearches.value = next
        }
    }

    suspend fun removeRecentSearch(query: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val next = _recentSearches.value.filterNot { it.equals(query.trim(), ignoreCase = true) }
            if (next.size == _recentSearches.value.size) return@withLock
            persistListLocked(recentSearchesFile, String.serializer(), next)
            _recentSearches.value = next
        }
    }

    suspend fun clearRecentSearches() = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            if (recentSearchesFile.exists()) recentSearchesFile.delete()
            _recentSearches.value = emptyList()
        }
    }

    suspend fun eraseAll() = withContext(Dispatchers.IO) {
        mutex.withLock {
            listOf(placesFile, energyFile, maintenanceFile, familyFile, recentSearchesFile)
                .forEach { if (it.exists()) it.delete() }
            _places.value = emptyList()
            _energyEntries.value = emptyList()
            _maintenanceItems.value = emptyList()
            _familyRecipients.value = emptyList()
            _recentSearches.value = emptyList()
            loaded = true
        }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        _places.value = JsonFile.readBytesOrNull(placesFile)
            ?.let { decodeLossyList(it, uz.radarmap.domain.SavedPlace.serializer()) } ?: emptyList()
        _energyEntries.value = JsonFile.readBytesOrNull(energyFile)
            ?.let { decodeLossyList(it, EnergyEntry.serializer()).sortedByDescending { e -> e.dateEpochSec } } ?: emptyList()
        _maintenanceItems.value = JsonFile.readBytesOrNull(maintenanceFile)
            ?.let { decodeLossyList(it, MaintenanceItem.serializer()) } ?: emptyList()
        _familyRecipients.value = JsonFile.readBytesOrNull(familyFile)
            ?.let { decodeLossyList(it, FamilyRecipient.serializer()) } ?: emptyList()
        _recentSearches.value = JsonFile.readBytesOrNull(recentSearchesFile)
            ?.let { decodeLossyList(it, String.serializer()).take(MAX_RECENT_SEARCHES) } ?: emptyList()
        loaded = true
    }

    private fun <T> persistListLocked(file: File, serializer: KSerializer<T>, list: List<T>) {
        val bytes = storeJson.encodeToString(ListSerializer(serializer), list).toByteArray(Charsets.UTF_8)
        JsonFile.writeAtomic(file, bytes)
    }

    companion object {
        const val KIND_HOME = "home"
        const val KIND_WORK = "work"
        const val KIND_FAVORITE = "favorite"
        private const val MAX_RECENT_SEARCHES = 20
    }
}
