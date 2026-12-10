package uz.radarmap.feature.trip

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.play.core.review.ReviewManagerFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.FineStore
import uz.radarmap.data.TripStartMode
import uz.radarmap.data.TripStore
import uz.radarmap.data.UserPlacesAndCarStore
import uz.radarmap.designsystem.EmptyState
import uz.radarmap.designsystem.GroupTitle
import uz.radarmap.designsystem.IconBadge
import uz.radarmap.designsystem.IconTile
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.InlineNavBar
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.MapSurface
import uz.radarmap.designsystem.MeterBar
import uz.radarmap.designsystem.PillButton
import uz.radarmap.designsystem.PillButtonStyle
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarGlyphIcon
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSegmentedControl
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RatingRing
import uz.radarmap.designsystem.RowDivider
import uz.radarmap.designsystem.RowGroup
import uz.radarmap.designsystem.RowItem
import uz.radarmap.designsystem.StatCard
import uz.radarmap.designsystem.StatusLevel
import uz.radarmap.designsystem.StatusTag
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.CalendarBounds
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CommuteStats
import uz.radarmap.domain.DayBar
import uz.radarmap.domain.EpochInterval
import uz.radarmap.domain.FineDeadline
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.LifetimeStats
import uz.radarmap.domain.PassVerdict
import uz.radarmap.domain.PeriodSummary
import uz.radarmap.domain.ReceivedFine
import uz.radarmap.domain.StatsPeriod
import uz.radarmap.domain.TripDay
import uz.radarmap.domain.TripDayBook
import uz.radarmap.domain.TripHistory
import uz.radarmap.domain.TripMerge
import uz.radarmap.domain.TripRecord
import uz.radarmap.map.RadarMapController
import uz.radarmap.map.RadarMapView
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private const val REVIEW_PREFS_NAME = "radarmap_review_prompt"
private const val REVIEW_KEY_ASKED_VERSION = "asked_version"
private const val REVIEW_MIN_CLEAN_TRIPS = 3
private const val MERGE_LATE_START_FALLBACK_SEC = 60.0
private const val ITOGI_RECENT_TRIPS = 3
private const val ITOGI_ACHIEVEMENTS_AHEAD = 2

/**
 * Помощник запроса оценки Google Play In-App Review.
 * Безопасно обёрнут в `try/catch` для устройств без GMS (Huawei, AOSP).
 */
object ReviewPromptHelper {
    fun maybeRequestReview(activity: Activity?) {
        if (activity == null || activity.isFinishing || activity.isDestroyed) return
        try {
            val prefs = activity.getSharedPreferences(REVIEW_PREFS_NAME, Context.MODE_PRIVATE)
            val version = runCatching {
                @Suppress("DEPRECATION")
                activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: "1"
            }.getOrDefault("1")
            if (prefs.getString(REVIEW_KEY_ASKED_VERSION, null) == version) return

            val manager = ReviewManagerFactory.create(activity)
            manager.requestReviewFlow().addOnCompleteListener { task ->
                if (!task.isSuccessful) return@addOnCompleteListener
                if (activity.isFinishing || activity.isDestroyed) return@addOnCompleteListener
                val reviewInfo = task.result ?: return@addOnCompleteListener
                prefs.edit().putString(REVIEW_KEY_ASKED_VERSION, version).apply()
                runCatching { manager.launchReviewFlow(activity, reviewInfo) }
            }
        } catch (_: Throwable) {
            // Устройство без Google Play Services — тихо пропускаем.
        }
    }

    /** Запрашивает оценку только на позитивном опыте: свежая поездка чистая и таких ≥ 3. */
    fun maybeRequestReviewForHistory(activity: Activity?, history: List<TripRecord>) {
        val latest = history.firstOrNull() ?: return
        if (!latest.isClean) return
        if (history.count { it.isClean } < REVIEW_MIN_CLEAN_TRIPS) return
        maybeRequestReview(activity)
    }
}

private enum class ItogiSegment { WEEK, MONTH, LIFETIME }

/** Внутренний стек экранов раздела «Итоги». */
sealed interface TripDestination {
    data object Overview : TripDestination
    data object TripsList : TripDestination
    data object ArchiveTrips : TripDestination
    data object Calendar : TripDestination
    data class RoadHabit(val isJams: Boolean) : TripDestination
    data class TripDetail(val tripId: Double) : TripDestination
    data class PassDetail(val tripId: Double, val passId: String) : TripDestination
    data object RatingDetail : TripDestination
    data class CommuteDetail(val toWork: Boolean? = null) : TripDestination
    data object EnergyJournal : TripDestination
    data class PeriodMap(val focusTripId: Double? = null, val focusPassId: String? = null) : TripDestination
}

/**
 * Главный экран раздела «Итоги» 1:1 с iOS RadarMap («Строгий навигатор» 31D):
 * - `InlineNavBar` («Итоги» + Share/Export + «Готово»), закреплённый сегмент «Неделя / Месяц / Всё время» и синяя дата-календарь;
 * - единая карточка `ItogiPeriodHero` (пробег 38sp, график `ItogiBarsChart`, миниатюра «Карта проездов»);
 * - группы «Как ездили», «Деньги», «Дорога», «Поездки недели/месяца» (макс 3 + «Все N поездок»);
 * - вкладка «Всё время» (герой, рекорд, архив по месяцам, полученные достижения и «Впереди» с `MeterBar`).
 */
@Composable
fun TripStatsScreen(
    tripStore: TripStore,
    userStore: UserPlacesAndCarStore,
    settings: AppSettings,
    onOpenFines: () -> Unit,
    onClose: () -> Unit,
    fineStore: FineStore? = null,
    onRepeatRoute: ((GeoPoint, String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val history by tripStore.history.collectAsStateWithLifecycle()
    val days by tripStore.days.collectAsStateWithLifecycle()
    val lifetime by tripStore.lifetime.collectAsStateWithLifecycle()
    val savedPlaces by userStore.places.collectAsStateWithLifecycle()
    val appState by settings.state.collectAsStateWithLifecycle()
    val emptyFinesState = remember { mutableStateOf(emptyList<ReceivedFine>()) }
    val receivedFines by if (fineStore != null) {
        fineStore.fines.collectAsStateWithLifecycle()
    } else {
        emptyFinesState
    }

    val langCode = remember(appState.language) { resolveLanguageCode(appState.language) }
    val uz = RadarFormatting.isUzbek(langCode)
    val zone = remember { ZoneId.systemDefault() }

    val backStack = remember { mutableStateListOf<TripDestination>(TripDestination.Overview) }
    val currentDest = backStack.lastOrNull() ?: TripDestination.Overview
    fun push(dest: TripDestination) {
        backStack.add(dest)
    }
    fun pop() {
        if (backStack.size > 1) backStack.removeAt(backStack.lastIndex) else onClose()
    }

    BackHandler(enabled = backStack.size > 1) { pop() }

    var segment by remember { mutableStateOf(ItogiSegment.WEEK) }
    val period = if (segment == ItogiSegment.MONTH) StatsPeriod.MONTH else StatsPeriod.WEEK
    var anchorEpochSec by remember { mutableDoubleStateOf(System.currentTimeMillis() / 1000.0) }
    var autoShifted by remember { mutableStateOf(false) }
    var didAutoShiftInit by remember { mutableStateOf(false) }
    var selectedDayEpochSec by remember { mutableStateOf<Double?>(null) }

    var shareSubject by remember { mutableStateOf<ShareCardSubject?>(null) }
    var showExportDialog by remember { mutableStateOf(false) }
    var mergeSuggestionDismissedId by remember { mutableStateOf<Double?>(null) }

    val nowEpochSec = remember(history.size, days.size) { System.currentTimeMillis() / 1000.0 }

    // Понедельник утром текущая неделя пуста — мягко сдвигаемся на последнюю неделю с поездками
    LaunchedEffect(days.size) {
        if (!didAutoShiftInit && days.isNotEmpty()) {
            didAutoShiftInit = true
            val curInterval = StatsPeriod.WEEK.interval(nowEpochSec, zone)
            val curSummary = TripDayBook.summary(days, curInterval)
            if (curSummary.isEmpty) {
                val latestDay = days.filter { it.trips > 0 }.maxByOrNull { it.dayEpochSec }
                if (latestDay != null) {
                    anchorEpochSec = latestDay.dayEpochSec
                    autoShifted = true
                }
            }
        }
    }

    val interval = remember(period, anchorEpochSec) { period.interval(anchorEpochSec, zone) }
    val periodTitle = remember(period, anchorEpochSec, langCode) {
        formatPeriodRangeTitle(period, anchorEpochSec, langCode, zone)
    }
    val summary = remember(days, history, period, anchorEpochSec, nowEpochSec) {
        TripHistory.summary(days, history, period, anchorEpochSec, nowEpochSec, zone)
    }
    val periodTrips = remember(history, period, anchorEpochSec) {
        TripHistory.records(history, period, anchorEpochSec, zone)
    }
    val chartBars = remember(days, interval) {
        TripHistory.dailyBars(days, interval, zone)
    }
    val firstDrivenDayEpochSec = remember(days) {
        days.filter { it.trips > 0 }.minOfOrNull { it.dayEpochSec }
    }
    val isFirstRun = remember(history, lifetime, days) {
        history.isEmpty() && lifetime.isEmpty && days.none { it.trips > 0 }
    }

    val homePoint = remember(savedPlaces, appState.homePlace) {
        savedPlaces.firstOrNull { it.kind == UserPlacesAndCarStore.KIND_HOME }?.coordinate
            ?: appState.homePlace?.coordinate
    }
    val workPoint = remember(savedPlaces, appState.workPlace) {
        savedPlaces.firstOrNull { it.kind == UserPlacesAndCarStore.KIND_WORK }?.coordinate
            ?: appState.workPlace?.coordinate
    }
    val commuteToWork = remember(history, homePoint, workPoint) {
        if (homePoint != null && workPoint != null) {
            CommuteStats.summarize(history, homePoint, workPoint, toWork = true, zone = zone)
        } else null
    }
    val commuteToHome = remember(history, homePoint, workPoint) {
        if (homePoint != null && workPoint != null) {
            CommuteStats.summarize(history, homePoint, workPoint, toWork = false, zone = zone)
        } else null
    }
    val lastCommuteToWork = remember(history, homePoint, workPoint) {
        if (homePoint != null && workPoint != null) {
            findLatestCommuteTrip(history, homePoint, workPoint, toWork = true)
        } else null
    }
    val lastCommuteToHome = remember(history, homePoint, workPoint) {
        if (homePoint != null && workPoint != null) {
            findLatestCommuteTrip(history, homePoint, workPoint, toWork = false)
        } else null
    }

    LaunchedEffect(history.size) {
        ReviewPromptHelper.maybeRequestReviewForHistory(context.findActivity(), history)
    }

    when (val dest = currentDest) {
        TripDestination.Overview -> {
            TripOverviewContent(
                segment = segment,
                period = period,
                anchorEpochSec = anchorEpochSec,
                nowEpochSec = nowEpochSec,
                autoShifted = autoShifted,
                periodTitle = periodTitle,
                summary = summary,
                days = days,
                history = history,
                periodTrips = periodTrips,
                chartBars = chartBars,
                selectedDayEpochSec = selectedDayEpochSec,
                firstDrivenDayEpochSec = firstDrivenDayEpochSec,
                isFirstRun = isFirstRun,
                tripStartMode = appState.tripStartMode,
                lifetime = lifetime,
                receivedFines = receivedFines,
                commuteToWork = commuteToWork,
                commuteToHome = commuteToHome,
                lastCommuteToWork = lastCommuteToWork,
                lastCommuteToHome = lastCommuteToHome,
                commuteLearningEnabled = appState.commuteLearningEnabled,
                speedLimitsEnabled = appState.speedLimitsEnabled,
                carLogEnabled = appState.carLogEnabled,
                langCode = langCode,
                onSelectSegment = { next ->
                    if (next != segment) {
                        if ((next == ItogiSegment.WEEK && segment == ItogiSegment.MONTH) ||
                            (next == ItogiSegment.MONTH && segment == ItogiSegment.WEEK)
                        ) {
                            autoShifted = false
                        }
                        segment = next
                        selectedDayEpochSec = null
                    }
                },
                onShiftPeriod = { step ->
                    autoShifted = false
                    anchorEpochSec = period.shifted(anchorEpochSec, step, zone)
                    selectedDayEpochSec = null
                },
                onJumpToAnchor = { targetEpoch ->
                    autoShifted = false
                    anchorEpochSec = targetEpoch
                    selectedDayEpochSec = null
                },
                onToggleDayFilter = { dayEpoch ->
                    val currentSel = selectedDayEpochSec
                    selectedDayEpochSec = if (currentSel != null && CalendarBounds.isSameDay(currentSel, dayEpoch, zone)) {
                        null
                    } else {
                        dayEpoch
                    }
                },
                onClearDayFilter = { selectedDayEpochSec = null },
                onOpenCalendar = { push(TripDestination.Calendar) },
                onOpenFines = onOpenFines,
                onOpenRatingDetail = { push(TripDestination.RatingDetail) },
                onOpenRoadHabit = { isJams -> push(TripDestination.RoadHabit(isJams)) },
                onOpenCommuteDetail = { toWork -> push(TripDestination.CommuteDetail(toWork)) },
                onOpenEnergyJournal = { push(TripDestination.EnergyJournal) },
                onOpenPeriodMap = { focusPassId -> push(TripDestination.PeriodMap(focusPassId = focusPassId)) },
                onOpenTripsList = { push(TripDestination.TripsList) },
                onOpenArchive = { push(TripDestination.ArchiveTrips) },
                onOpenTrip = { trip -> push(TripDestination.TripDetail(trip.id)) },
                onOpenShare = {
                    if (segment == ItogiSegment.LIFETIME) {
                        val firstDay = firstDrivenDayEpochSec ?: nowEpochSec
                        val lifeSummary = TripDayBook.summary(days, EpochInterval(firstDay, nowEpochSec + 86_400.0))
                        val lifeTitle = formatSinceDate(firstDay, langCode, zone)
                        shareSubject = ShareCardSubject.Period(
                            periodTitle = lifeTitle,
                            summary = lifeSummary,
                        )
                    } else {
                        val sampleTrack = periodTrips.firstOrNull { it.hasTrack }
                            ?.trackPoints?.map { GeoPoint(it.lat, it.lon) }.orEmpty()
                        shareSubject = ShareCardSubject.Period(
                            periodTitle = periodTitle,
                            summary = summary,
                            sampleTrack = sampleTrack,
                        )
                    }
                },
                onOpenExport = { showExportDialog = true },
                onClose = onClose,
            )
        }

        TripDestination.TripsList -> {
            TripsListPage(
                periodTitle = periodTitle,
                summary = summary,
                trips = periodTrips,
                dismissedMergeId = mergeSuggestionDismissedId,
                langCode = langCode,
                onBack = ::pop,
                onOpenTrip = { trip -> push(TripDestination.TripDetail(trip.id)) },
                onMergeTrips = { older, newer ->
                    scope.launch { tripStore.mergeTrips(older.id, newer.id) }
                },
                onDismissMerge = { newerId -> mergeSuggestionDismissedId = newerId },
            )
        }

        TripDestination.ArchiveTrips -> {
            ArchiveTripsPage(
                history = history,
                days = days,
                home = homePoint,
                work = workPoint,
                langCode = langCode,
                onBack = ::pop,
                onOpenTrip = { trip -> push(TripDestination.TripDetail(trip.id)) },
            )
        }

        TripDestination.Calendar -> {
            ItogiCalendarPage(
                days = days,
                langCode = langCode,
                onPickDay = { pickedEpoch ->
                    autoShifted = false
                    if (segment == ItogiSegment.LIFETIME) segment = ItogiSegment.WEEK
                    val activePeriod = if (segment == ItogiSegment.MONTH) StatsPeriod.MONTH else StatsPeriod.WEEK
                    if (!activePeriod.interval(anchorEpochSec, zone).containsHalfOpen(pickedEpoch)) {
                        anchorEpochSec = pickedEpoch
                    }
                    selectedDayEpochSec = pickedEpoch
                    pop()
                },
                onBack = ::pop,
            )
        }

        is TripDestination.RoadHabit -> {
            RoadHabitPage(
                isJams = dest.isJams,
                periodTitle = periodTitle,
                summary = summary,
                langCode = langCode,
                onBack = ::pop,
            )
        }

        is TripDestination.TripDetail -> {
            val trip = history.firstOrNull { it.id == dest.tripId }
            if (trip == null) {
                LaunchedEffect(Unit) { pop() }
            } else {
                TripDetailView(
                    trip = trip,
                    langCode = langCode,
                    onBack = ::pop,
                    onOpenPass = { pass -> push(TripDestination.PassDetail(trip.id, pass.id)) },
                    onOpenFullMap = { push(TripDestination.PeriodMap(focusTripId = trip.id)) },
                    onShareTrip = { bmp ->
                        shareSubject = ShareCardSubject.Trip(trip = trip, mapSnapshot = bmp)
                    },
                    onExportGpx = {
                        scope.launch {
                            val file = withContext(Dispatchers.IO) {
                                TripExporter.exportTripGpx(context, trip)
                            }
                            TripExporter.shareFile(
                                context = context,
                                file = file,
                                mimeType = "application/gpx+xml",
                                chooserTitle = if (uz) "GPX trekni ulashish" else "Поделиться GPX",
                            )
                        }
                    },
                    onExportCsv = {
                        scope.launch {
                            val file = withContext(Dispatchers.IO) {
                                TripExporter.exportTripsCsv(context, listOf(trip), fileSuffix = "trip")
                            }
                            TripExporter.shareFile(
                                context = context,
                                file = file,
                                mimeType = "text/csv",
                                chooserTitle = if (uz) "CSV faylni ulashish" else "Поделиться CSV",
                            )
                        }
                    },
                    onDeleteTrip = {
                        scope.launch { tripStore.deleteTrip(trip.id) }
                        pop()
                    },
                    onRepeatRoute = onRepeatRoute?.let { cb ->
                        { coord, name ->
                            onClose()
                            cb(coord, name)
                        }
                    },
                )
            }
        }

        is TripDestination.PassDetail -> {
            val trip = history.firstOrNull { it.id == dest.tripId }
            val pass = trip?.passed?.firstOrNull { it.id == dest.passId }
            if (trip == null || pass == null) {
                LaunchedEffect(Unit) { pop() }
            } else {
                PassDetailView(
                    pass = pass,
                    trip = trip,
                    tripStore = tripStore,
                    langCode = langCode,
                    onBack = ::pop,
                    onOpenFullMap = { push(TripDestination.PeriodMap(focusTripId = trip.id, focusPassId = pass.id)) },
                    onOpenFines = onOpenFines,
                )
            }
        }

        TripDestination.RatingDetail -> {
            RatingDetailView(
                periodTitle = periodTitle,
                summary = summary,
                trips = periodTrips,
                langCode = langCode,
                onBack = ::pop,
                onOpenTrip = { trip -> push(TripDestination.TripDetail(trip.id)) },
            )
        }

        is TripDestination.CommuteDetail -> {
            CommuteDetailView(
                history = history,
                home = homePoint,
                work = workPoint,
                langCode = langCode,
                onBack = ::pop,
                onOpenTrip = { trip -> push(TripDestination.TripDetail(trip.id)) },
                initialToWork = dest.toWork,
            )
        }

        TripDestination.EnergyJournal -> {
            EnergyJournalView(
                userStore = userStore,
                settings = settings,
                langCode = langCode,
                onBack = ::pop,
            )
        }

        is TripDestination.PeriodMap -> {
            val mapTrips = remember(dest.focusTripId, history, periodTrips) {
                if (dest.focusTripId != null) {
                    listOfNotNull(history.firstOrNull { it.id == dest.focusTripId })
                } else {
                    periodTrips
                }
            }
            PeriodMapView(
                title = if (dest.focusTripId != null) {
                    if (uz) "Safar xaritasi" else "Карта поездки"
                } else {
                    if (uz) "Oʻtishlar xaritasi" else "Карта проездов"
                },
                trips = mapTrips,
                focusPassId = dest.focusPassId,
                langCode = langCode,
                onBack = ::pop,
            )
        }
    }

    shareSubject?.let { subject ->
        SharePreviewSheet(
            subject = subject,
            langCode = langCode,
            onDismiss = { shareSubject = null },
        )
    }

    if (showExportDialog) {
        PeriodExportDialog(
            periodTitle = periodTitle,
            summary = summary,
            trips = periodTrips,
            langCode = langCode,
            onDismiss = { showExportDialog = false },
        )
    }
}

// ==================== Главный лист «Итоги» ====================

@Composable
private fun TripOverviewContent(
    segment: ItogiSegment,
    period: StatsPeriod,
    anchorEpochSec: Double,
    nowEpochSec: Double,
    autoShifted: Boolean,
    periodTitle: String,
    summary: PeriodSummary,
    days: List<TripDay>,
    history: List<TripRecord>,
    periodTrips: List<TripRecord>,
    chartBars: List<DayBar>,
    selectedDayEpochSec: Double?,
    firstDrivenDayEpochSec: Double?,
    isFirstRun: Boolean,
    tripStartMode: TripStartMode,
    lifetime: LifetimeStats,
    receivedFines: List<ReceivedFine>,
    commuteToWork: CommuteStats.CommuteSummary?,
    commuteToHome: CommuteStats.CommuteSummary?,
    lastCommuteToWork: TripRecord?,
    lastCommuteToHome: TripRecord?,
    commuteLearningEnabled: Boolean,
    speedLimitsEnabled: Boolean,
    carLogEnabled: Boolean,
    langCode: String,
    onSelectSegment: (ItogiSegment) -> Unit,
    onShiftPeriod: (Int) -> Unit,
    onJumpToAnchor: (Double) -> Unit,
    onToggleDayFilter: (Double) -> Unit,
    onClearDayFilter: () -> Unit,
    onOpenCalendar: () -> Unit,
    onOpenFines: () -> Unit,
    onOpenRatingDetail: () -> Unit,
    onOpenRoadHabit: (Boolean) -> Unit,
    onOpenCommuteDetail: (Boolean) -> Unit,
    onOpenEnergyJournal: () -> Unit,
    onOpenPeriodMap: (String?) -> Unit,
    onOpenTripsList: () -> Unit,
    onOpenArchive: () -> Unit,
    onOpenTrip: (TripRecord) -> Unit,
    onOpenShare: () -> Unit,
    onOpenExport: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val zone = remember { ZoneId.systemDefault() }

    val canForward = remember(period, anchorEpochSec, nowEpochSec) {
        period.canGoForward(anchorEpochSec, nowEpochSec, zone)
    }
    val isCurrentWeek = remember(period, anchorEpochSec, nowEpochSec) {
        period == StatsPeriod.WEEK && period.interval(anchorEpochSec, zone).containsHalfOpen(nowEpochSec)
    }

    val selectedDaySummary = remember(selectedDayEpochSec, days) {
        selectedDayEpochSec?.let { d ->
            TripDayBook.summary(days, StatsPeriod.DAY.interval(d, zone))
        }
    }
    val selectedDayTrips = remember(selectedDayEpochSec, periodTrips) {
        val d = selectedDayEpochSec ?: return@remember emptyList()
        periodTrips.filter { CalendarBounds.isSameDay(it.startedAtEpochSec, d, zone) }
    }

    // Пожизненные факты из TripDayBook (совпадают с календарём и «с <дата>»)
    val lifetimeDaysFacts = remember(days, lifetime) {
        val driven = days.filter { it.trips > 0 }
        if (driven.isNotEmpty()) {
            Triple(
                driven.sumOf { it.distanceMeters },
                driven.sumOf { it.movingDuration },
                driven.sumOf { it.trips },
            )
        } else {
            Triple(lifetime.distanceMeters, 0.0, lifetime.trips)
        }
    }

    // Неоплаченные пришедшие штрафы (для блока «Деньги»)
    val unpaidFines = remember(receivedFines) { receivedFines.filterNot { it.isPaid } }
    val unpaidSum = remember(unpaidFines) { unpaidFines.sumOf { it.amount ?: 0.0 } }
    val overdueCount = remember(unpaidFines, nowEpochSec) {
        unpaidFines.count { FineDeadline.status(it, nowEpochSec, zone) is FineDeadline.Status.Overdue }
    }
    val nearestDueDate = remember(unpaidFines, nowEpochSec) {
        unpaidFines.mapNotNull { fine ->
            when (val st = FineDeadline.status(fine, nowEpochSec, zone)) {
                is FineDeadline.Status.Discount -> st.until
                is FineDeadline.Status.Due -> st.until
                else -> null
            }
        }.minOrNull()
    }

    var selectedBadge by remember { mutableStateOf<TripAchievement?>(null) }

    val achievements = remember(lifetime, langCode) { buildAchievements(lifetime, langCode) }
    val earnedAchievements = remember(achievements) { achievements.filter { it.earned } }
    val aheadAchievements = remember(achievements) { achievements.filterNot { it.earned }.take(ITOGI_ACHIEVEMENTS_AHEAD) }
    val nearestDrivenDay = remember(days, anchorEpochSec) {
        days.filter { it.trips > 0 }.minByOrNull { abs(it.dayEpochSec - anchorEpochSec) }
    }
    val recentPeriodTrips = remember(periodTrips) { periodTrips.take(ITOGI_RECENT_TRIPS) }

    val canShare = !isFirstRun && (
        (segment == ItogiSegment.LIFETIME && !lifetime.isEmpty) ||
            (segment != ItogiSegment.LIFETIME && !summary.isEmpty)
        )
    val canExport = !isFirstRun && segment != ItogiSegment.LIFETIME && (!summary.isEmpty || periodTrips.isNotEmpty())

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        // Верхняя закреплённая шапка: InlineNavBar + сегмент + навигатор окна
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.background)
                .statusBarsPadding(),
        ) {
            InlineNavBar(
                title = if (uz) "Yakunlar" else "Итоги",
                trailingLabel = if (uz) "Tayyor" else "Готово",
                onTrailing = onClose,
                trailingContent = {
                    if (canExport) {
                        Box(
                            modifier = Modifier
                                .size(RadarRadius.controlSize)
                                .clip(CircleShape)
                                .clickable(role = Role.Button, onClick = onOpenExport),
                            contentAlignment = Alignment.Center,
                        ) {
                            RadarUiIcon(name = "ellipsis", tint = colors.accent, size = 19.dp)
                        }
                    }
                    if (canShare) {
                        Box(
                            modifier = Modifier
                                .size(RadarRadius.controlSize)
                                .clip(CircleShape)
                                .clickable(role = Role.Button, onClick = onOpenShare),
                            contentAlignment = Alignment.Center,
                        ) {
                            RadarUiIcon(name = "share", tint = colors.accent, size = 19.dp)
                        }
                    }
                },
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RadarSegmentedControl(
                    options = listOf(
                        if (uz) "Hafta" else "Неделя",
                        if (uz) "Oy" else "Месяц",
                        if (uz) "Barcha vaqt" else "Всё время",
                    ),
                    selectedIndex = when (segment) {
                        ItogiSegment.WEEK -> 0
                        ItogiSegment.MONTH -> 1
                        ItogiSegment.LIFETIME -> 2
                    },
                    onSelect = { idx ->
                        onSelectSegment(
                            when (idx) {
                                0 -> ItogiSegment.WEEK
                                1 -> ItogiSegment.MONTH
                                else -> ItogiSegment.LIFETIME
                            },
                        )
                    },
                )

                if (!isFirstRun) {
                    if (segment == ItogiSegment.LIFETIME) {
                        if (firstDrivenDayEpochSec != null) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = RadarRadius.controlSize),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = formatSinceDate(firstDrivenDayEpochSec, langCode, zone),
                                    style = RadarTypography.bodyMedium,
                                    color = colors.textSecondary,
                                )
                            }
                        }
                    } else {
                        if (autoShifted) {
                            Text(
                                text = if (uz) {
                                    "Bu haftada safarlar hali yoʻq — oʻtgan hafta koʻrsatilgan"
                                } else {
                                    "На этой неделе поездок ещё нет — показана прошлая"
                                },
                                style = RadarTypography.captionMedium,
                                color = colors.textSecondary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        // «‹ 30 ноя – 6 дек ▾ ›» — синяя кнопка календаря
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(RadarRadius.controlSize)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button) { onShiftPeriod(-1) },
                                contentAlignment = Alignment.Center,
                            ) {
                                RadarUiIcon(name = "chevronLeft", tint = colors.accent, size = 16.dp, strokeScale = 1.2f)
                            }
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = RadarRadius.controlSize)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(role = Role.Button, onClick = onOpenCalendar)
                                    .padding(horizontal = 8.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = periodTitle,
                                    style = RadarTypography.bodyMedium,
                                    color = colors.accent,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.width(4.dp))
                                RadarUiIcon(name = "chevronDown", tint = colors.accent, size = 12.dp, strokeScale = 1.25f)
                            }
                            Box(
                                modifier = Modifier
                                    .size(RadarRadius.controlSize)
                                    .clip(CircleShape)
                                    .clickable(enabled = canForward, role = Role.Button) { onShiftPeriod(1) },
                                contentAlignment = Alignment.Center,
                            ) {
                                RadarUiIcon(
                                    name = "chevronRight",
                                    tint = if (canForward) colors.accent else colors.textTertiary,
                                    size = 16.dp,
                                    strokeScale = 1.2f,
                                )
                            }
                        }
                    }
                }
            }
            HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
        }

        // Прокручиваемое тело
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (isFirstRun) {
                item(key = "first_run") {
                    val msg = when (tripStartMode) {
                        TripStartMode.AUTO, TripStartMode.SMART -> if (uz) {
                            "Yoʻlga chiqqaningizda safar avtomatik yoziladi"
                        } else {
                            "Поездка запишется сама, когда поедете"
                        }
                        TripStartMode.CAR_ONLY -> if (uz) {
                            "Telefon mashinangizga ulanganda safar avtomatik yoziladi"
                        } else {
                            "Поездка запишется сама, когда телефон подключится к вашей машине."
                        }
                        TripStartMode.MANUAL -> if (uz) {
                            "Xarita pastidagi «Safar» tugmasini bosing — safar yoziladi"
                        } else {
                            "Нажмите «Поездка» внизу карты — поездка запишется"
                        }
                    }
                    EmptyState(
                        icon = "car",
                        iconTone = IconTone.TRIP,
                        title = if (uz) "Bu yerda safarlaringiz paydo boʻladi" else "Здесь появятся ваши поездки",
                        message = msg,
                    )
                }
            } else if (segment == ItogiSegment.LIFETIME) {
                // ==================== Вкладка «Всё время» ====================
                item(key = "lifetime_hero") {
                    val (distMeters, movSec, totalTrips) = lifetimeDaysFacts
                    val (numText, unitText) = RadarFormatting.distanceParts(distMeters, langCode)
                    StatCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = if (uz) "Masofa" else "Пробег",
                                style = RadarTypography.bodyMedium,
                                color = colors.textSecondary,
                            )
                            Row(
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = numText,
                                    style = RadarTypography.speedHud,
                                    color = colors.textPrimary,
                                    modifier = Modifier.alignByBaseline(),
                                )
                                Text(
                                    text = unitText,
                                    style = RadarTypography.headline,
                                    color = colors.textSecondary,
                                    modifier = Modifier.alignByBaseline(),
                                )
                            }
                            Text(
                                text = buildAnnotatedString {
                                    if (movSec > 0.0) {
                                        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = colors.textPrimary)) {
                                            append(RadarFormatting.duration(movSec, langCode))
                                        }
                                        withStyle(SpanStyle(color = colors.textSecondary)) {
                                            append(if (uz) " rulda · " else " за рулём · ")
                                        }
                                    }
                                    withStyle(SpanStyle(color = colors.textSecondary)) {
                                        append(formatTripsCount(totalTrips, uz))
                                    }
                                },
                                style = RadarTypography.body,
                            )
                        }
                    }
                }

                item(key = "lifetime_rows") {
                    RowGroup {
                        if (lifetime.bestStreak > 0) {
                            RowItem(
                                title = if (uz) "Jarimasiz rekord" else "Рекорд без штрафа",
                                icon = "trophy",
                                iconTint = colors.textSecondary,
                                iconTone = IconTone.TRIP,
                                trailingValue = if (uz) {
                                    "${lifetime.bestStreak} safar ketma-ket"
                                } else {
                                    "${formatTripsCount(lifetime.bestStreak, false)} подряд"
                                },
                                showChevron = false,
                            )
                            RowDivider(insetStart = 58.dp)
                        }
                        RowItem(
                            title = if (uz) "Oylar boʻyicha safarlar" else "Поездки по месяцам",
                            icon = "archive",
                            iconTint = colors.textSecondary,
                            iconTone = IconTone.TRIP,
                            trailingValue = history.size.toString(),
                            showChevron = true,
                            onClick = onOpenArchive,
                        )
                    }
                }

                if (earnedAchievements.isNotEmpty()) {
                    item(key = "achievements_earned") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            GroupTitle(
                                text = if (uz) {
                                    "Yutuqlar · olindi ${earnedAchievements.size}"
                                } else {
                                    "Достижения · получено ${earnedAchievements.size}"
                                },
                            )
                            RowGroup {
                                earnedAchievements.forEachIndexed { idx, badge ->
                                    if (idx > 0) RowDivider(insetStart = 58.dp)
                                    RowItem(
                                        title = badge.title,
                                        icon = badge.icon,
                                        iconTint = colors.textSecondary,
                                        iconTone = IconTone.TRIP,
                                        showChevron = true,
                                        onClick = { selectedBadge = badge },
                                    )
                                }
                            }
                        }
                    }
                }

                if (aheadAchievements.isNotEmpty()) {
                    item(key = "achievements_ahead") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            GroupTitle(if (uz) "Oldinda" else "Впереди")
                            RowGroup {
                                aheadAchievements.forEachIndexed { idx, badge ->
                                    if (idx > 0) RowDivider(insetStart = 58.dp)
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(role = Role.Button) { selectedBadge = badge }
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            IconBadge(
                                                icon = badge.icon,
                                                tint = colors.textSecondary,
                                                size = 30.dp,
                                                tone = IconTone.TRIP,
                                            )
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                            ) {
                                                Text(
                                                    text = badge.title,
                                                    style = RadarTypography.bodyMedium,
                                                    color = colors.textPrimary,
                                                )
                                                Text(
                                                    text = badge.subtitle,
                                                    style = RadarTypography.caption,
                                                    color = colors.textTertiary,
                                                )
                                            }
                                            Text(
                                                text = "${(badge.progress * 100f).roundToInt()}\u00A0%",
                                                style = RadarTypography.body,
                                                color = colors.textSecondary,
                                            )
                                            RadarUiIcon(
                                                name = "chevronRight",
                                                tint = colors.textTertiary,
                                                size = 13.dp,
                                                strokeScale = 1.2f,
                                            )
                                        }
                                        MeterBar(
                                            progress = badge.progress,
                                            height = 6.dp,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 42.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (summary.isEmpty) {
                // ==================== Пустой период ====================
                item(key = "empty_period") {
                    EmptyState(
                        icon = "calendar",
                        iconTone = IconTone.TRIP,
                        title = if (uz) "Bu davrda safarlar boʻlmagan" else "В этом периоде поездок не было",
                        message = if (uz) {
                            "Boshqa hafta yoki oyni tanlang — barcha yozuvlar taqvimda saqlanadi."
                        } else {
                            "Выберите другую неделю или месяц — все сохранённые дни доступны в календаре."
                        },
                        actionTitle = nearestDrivenDay?.let { target ->
                            val label = formatPeriodRangeTitle(period, target.dayEpochSec, langCode, zone)
                            if (uz) "Koʻrsatish: $label" else "Показать: $label"
                        },
                        onAction = nearestDrivenDay?.let { target -> { onJumpToAnchor(target.dayEpochSec) } },
                    )
                }
            } else {
                // ==================== 1. Единый ItogiPeriodHero ====================
                item(key = "period_hero") {
                    ItogiPeriodHeroCard(
                        period = period,
                        summary = summary,
                        selectedDayEpochSec = selectedDayEpochSec,
                        selectedDaySummary = selectedDaySummary,
                        bars = chartBars,
                        firstDrivenDayEpochSec = firstDrivenDayEpochSec,
                        nowEpochSec = nowEpochSec,
                        periodTrips = periodTrips,
                        selectedDayTrips = selectedDayTrips,
                        langCode = langCode,
                        onClearDay = onClearDayFilter,
                        onSelectBar = onToggleDayFilter,
                        onOpenJams = { onOpenRoadHabit(true) },
                        onOpenMap = { onOpenPeriodMap(null) },
                    )
                }

                if (selectedDayEpochSec != null) {
                    // Выбран день: «Как ездили в этот день» (деньги) + «Поездки дня»
                    if (selectedDaySummary != null && !selectedDaySummary.isEmpty) {
                        val dayJudged = selectedDaySummary.cleanPasses + selectedDaySummary.overPasses
                        if (dayJudged > 0) {
                            item(key = "day_money") {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    GroupTitle(if (uz) "Shu kuni qanday haydadingiz" else "Как ездили в этот день")
                                    RowGroup {
                                        PossibleMoneyRow(
                                            summary = selectedDaySummary,
                                            langCode = langCode,
                                            onClick = onOpenFines,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item(key = "day_trips") {
                        if (selectedDayTrips.isEmpty()) {
                            Text(
                                text = if (uz) {
                                    "Bu kun uchun toʻliq yozuvlar oʻchirilgan — faqat kun yakunlari qolgan."
                                } else {
                                    "Полные записи за этот день уже удалены — остались дневные итоги."
                                },
                                style = RadarTypography.caption,
                                color = colors.textSecondary,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                        } else {
                            TripsPreviewGroup(
                                title = if (uz) "Kun safarlari" else "Поездки дня",
                                trips = selectedDayTrips,
                                showsAllLink = false,
                                totalCount = selectedDayTrips.size,
                                showClockOnly = true,
                                langCode = langCode,
                                zone = zone,
                                onOpenTrip = onOpenTrip,
                                onOpenAll = onOpenTripsList,
                            )
                        }
                    }
                } else {
                    // ==================== 2. Как ездили ====================
                    item(key = "how_group") {
                        HowYouDroveGroup(
                            period = period,
                            summary = summary,
                            periodTrips = periodTrips,
                            isCurrentWeek = isCurrentWeek,
                            langCode = langCode,
                            onOpenRating = onOpenRatingDetail,
                            onOpenPassCameraOnMap = { passId -> onOpenPeriodMap(passId) },
                        )
                    }

                    // ==================== 3. Деньги ====================
                    val judged = summary.cleanPasses + summary.overPasses
                    val showDuesRow = unpaidFines.isNotEmpty()
                    if (judged > 0 || showDuesRow) {
                        item(key = "money_group") {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                GroupTitle(if (uz) "Pul" else "Деньги")
                                RowGroup {
                                    var hasPrev = false
                                    if (judged > 0) {
                                        PossibleMoneyRow(
                                            summary = summary,
                                            langCode = langCode,
                                            onClick = onOpenFines,
                                        )
                                        hasPrev = true
                                    }
                                    if (showDuesRow) {
                                        if (hasPrev) RowDivider(insetStart = 58.dp)
                                        val duesTitle = if (unpaidSum > 0.0) {
                                            if (uz) {
                                                "Toʻlash kerak ${RadarFormatting.money(unpaidSum, langCode)}"
                                            } else {
                                                "К оплате ${RadarFormatting.money(unpaidSum, langCode)}"
                                            }
                                        } else {
                                            if (uz) "Toʻlanmagan jarima" else "Штраф к оплате"
                                        }
                                        val duesSubtitle = when {
                                            overdueCount > 0 -> if (uz) {
                                                "Toʻlov muddati oʻtgan: $overdueCount"
                                            } else {
                                                "Срок оплаты прошёл: $overdueCount"
                                            }
                                            nearestDueDate != null -> {
                                                val dStr = nearestDueDate.format(
                                                    DateTimeFormatter.ofPattern("d MMM", RadarFormatting.decimalLocale(langCode)),
                                                )
                                                if (uz) "Eng yaqin muddat — $dStr" else "Ближайший срок — $dStr"
                                            }
                                            else -> if (uz) {
                                                "Toʻlanmagan: ${unpaidFines.size}"
                                            } else {
                                                "Не оплачено: ${unpaidFines.size}"
                                            }
                                        }
                                        RowItem(
                                            title = duesTitle,
                                            subtitle = duesSubtitle,
                                            icon = "doc",
                                            iconTint = colors.textSecondary,
                                            iconTone = IconTone.MONEY,
                                            showChevron = true,
                                            onClick = onOpenFines,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // ==================== 4. Дорога ====================
                    val showWorkRow = commuteLearningEnabled && (commuteToWork != null || lastCommuteToWork != null)
                    val showHomeRow = commuteLearningEnabled && (commuteToHome != null || lastCommuteToHome != null)
                    val overLimitShare = if (speedLimitsEnabled && summary.limitKnownMeters >= 1000.0) {
                        (summary.overLimitMeters / summary.limitKnownMeters).coerceIn(0.0, 1.0)
                    } else null
                    val hasRoadRows = showWorkRow || showHomeRow || overLimitShare != null || carLogEnabled

                    if (hasRoadRows) {
                        item(key = "road_group") {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                GroupTitle(if (uz) "Yoʻl" else "Дорога")
                                RowGroup {
                                    var hasPrev = false
                                    if (showWorkRow) {
                                        val durSec = commuteToWork?.medianSeconds ?: lastCommuteToWork?.movingDuration ?: 0.0
                                        RowItem(
                                            title = if (uz) "Ishga" else "На работу",
                                            subtitle = if (commuteToWork != null) {
                                                if (uz) "odatda" else "обычно"
                                            } else {
                                                if (uz) {
                                                    "oxirgi · «odatda» ${AppConfig.COMMUTE_MIN_TRIPS} safardan keyin"
                                                } else {
                                                    "последняя · «обычно» — после ${AppConfig.COMMUTE_MIN_TRIPS} поездок"
                                                }
                                            },
                                            icon = "work",
                                            iconTint = colors.textSecondary,
                                            iconTone = IconTone.MONEY,
                                            trailingValue = RadarFormatting.duration(durSec, langCode),
                                            showChevron = true,
                                            onClick = { onOpenCommuteDetail(true) },
                                        )
                                        hasPrev = true
                                    }
                                    if (showHomeRow) {
                                        if (hasPrev) RowDivider(insetStart = 58.dp)
                                        val durSec = commuteToHome?.medianSeconds ?: lastCommuteToHome?.movingDuration ?: 0.0
                                        RowItem(
                                            title = if (uz) "Uyga" else "Домой",
                                            subtitle = if (commuteToHome != null) {
                                                if (uz) "odatda" else "обычно"
                                            } else {
                                                if (uz) {
                                                    "oxirgi · «odatda» ${AppConfig.COMMUTE_MIN_TRIPS} safardan keyin"
                                                } else {
                                                    "последняя · «обычно» — после ${AppConfig.COMMUTE_MIN_TRIPS} поездок"
                                                }
                                            },
                                            icon = "home",
                                            iconTint = colors.textSecondary,
                                            iconTone = IconTone.ROUTE,
                                            trailingValue = RadarFormatting.duration(durSec, langCode),
                                            showChevron = true,
                                            onClick = { onOpenCommuteDetail(false) },
                                        )
                                        hasPrev = true
                                    }
                                    if (overLimitShare != null) {
                                        if (hasPrev) RowDivider(insetStart = 58.dp)
                                        RowItem(
                                            title = if (uz) "Kamerasiz tezlik" else "Скорость вне камер",
                                            subtitle = if (summary.overLimitMeters < 1.0) {
                                                if (uz) "cheklovi maʼlum butun yoʻl — meʼyorda" else "весь путь с известным лимитом — не выше"
                                            } else {
                                                if (uz) "cheklovdan 10+ km/s yuqori" else "выше лимита на 10+ км/ч"
                                            },
                                            icon = "gauge",
                                            iconTint = colors.textSecondary,
                                            iconTone = IconTone.TRIP,
                                            trailingValue = "${formatPercentShare(overLimitShare, uz)} ${if (uz) "yoʻl" else "пути"}",
                                            showChevron = true,
                                            onClick = { onOpenRoadHabit(false) },
                                        )
                                        hasPrev = true
                                    }
                                    if (carLogEnabled) {
                                        if (hasPrev) RowDivider(insetStart = 58.dp)
                                        RowItem(
                                            title = if (uz) "Yonilgʻi jurnali" else "Журнал заправок",
                                            subtitle = if (uz) "Quyish va quvvatlashlar" else "Заправки и зарядки с ценой и пробегом",
                                            icon = "fuel",
                                            iconTint = colors.textSecondary,
                                            iconTone = IconTone.MONEY,
                                            showChevron = true,
                                            onClick = onOpenEnergyJournal,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // ==================== 5. Поездки недели/месяца (макс 3 + «Все N поездок») ====================
                    if (periodTrips.isNotEmpty()) {
                        item(key = "trips_preview") {
                            val title = if (period == StatsPeriod.MONTH) {
                                if (uz) "Oy safarlari" else "Поездки месяца"
                            } else {
                                if (uz) "Hafta safarlari" else "Поездки недели"
                            }
                            TripsPreviewGroup(
                                title = title,
                                trips = recentPeriodTrips,
                                showsAllLink = true,
                                totalCount = periodTrips.size,
                                showClockOnly = false,
                                langCode = langCode,
                                zone = zone,
                                onOpenTrip = onOpenTrip,
                                onOpenAll = onOpenTripsList,
                            )
                        }
                    }
                }
            }
        }
    }

    selectedBadge?.let { badge ->
        AchievementDetailDialog(
            badge = badge,
            langCode = langCode,
            onDismiss = { selectedBadge = null },
        )
    }
}

// ==================== 1. Единый герой периода (`ItogiPeriodHeroCard`) ====================

@Composable
private fun ItogiPeriodHeroCard(
    period: StatsPeriod,
    summary: PeriodSummary,
    selectedDayEpochSec: Double?,
    selectedDaySummary: PeriodSummary?,
    bars: List<DayBar>,
    firstDrivenDayEpochSec: Double?,
    nowEpochSec: Double,
    periodTrips: List<TripRecord>,
    selectedDayTrips: List<TripRecord>,
    langCode: String,
    onClearDay: () -> Unit,
    onSelectBar: (Double) -> Unit,
    onOpenJams: () -> Unit,
    onOpenMap: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val zone = remember { ZoneId.systemDefault() }

    val shownMeters = selectedDaySummary?.distance ?: summary.distance
    val shownMoving = selectedDaySummary?.movingDuration ?: summary.movingDuration
    val shownTrips = selectedDaySummary?.trips ?: summary.trips
    val (numText, unitText) = RadarFormatting.distanceParts(shownMeters, langCode)

    val comparisonText = remember(summary, period, langCode) {
        if (summary.previousDistance <= 0.0 || summary.distance <= 0.0) return@remember null
        val diff = summary.distance - summary.previousDistance
        val pct = ((diff / summary.previousDistance) * 100.0).roundToInt()
        val versus = if (period == StatsPeriod.MONTH) {
            if (uz) "oʻtgan oyga nisbatan" else "к прошлому месяцу"
        } else {
            if (uz) "oʻtgan haftaga nisbatan" else "к прошлой неделе"
        }
        if (abs(pct) in 3..250) {
            "${RadarFormatting.signed(pct)}\u00A0% $versus"
        } else {
            val sign = if (diff >= 0.0) "+" else "−"
            "$sign${RadarFormatting.distance(abs(diff), langCode)} $versus"
        }
    }

    val hasMapContent = periodTrips.any { it.hasTrack || it.passed.isNotEmpty() }
    val passesCount = selectedDaySummary?.cameras ?: summary.cameras
    val jamSeconds = summary.jamSeconds

    StatCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.medium,
        contentPadding = PaddingValues(16.dp),
    ) {
        // Заголовок «Пробег» + синий чип выбранного дня
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 28.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = if (uz) "Masofa" else "Пробег",
                style = RadarTypography.bodyMedium,
                color = colors.textSecondary,
                modifier = Modifier.weight(1f),
            )
            if (selectedDayEpochSec != null) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(colors.accentFill)
                        .clickable(role = Role.Button, onClick = onClearDay)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = formatShortWeekdayDate(selectedDayEpochSec, langCode, zone),
                        style = RadarTypography.captionSemibold,
                        color = colors.onAccentFill,
                    )
                    RadarUiIcon(name = "xmark", tint = colors.onAccentFill, size = 10.dp, strokeScale = 1.3f)
                }
            }
        }

        Spacer(Modifier.height(4.dp))

        // Разделённая цифра 38sp Heavy + 19sp SemiBold единица
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = numText,
                style = RadarTypography.speedHud,
                color = if (selectedDayEpochSec == null) colors.textPrimary else colors.accent,
                modifier = Modifier.alignByBaseline(),
            )
            Text(
                text = unitText,
                style = RadarTypography.headline,
                color = colors.textSecondary,
                modifier = Modifier.alignByBaseline(),
            )
        }

        Spacer(Modifier.height(4.dp))

        // «8 ч 30 мин за рулём · 14 поездок»
        Text(
            text = buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = colors.textPrimary)) {
                    append(RadarFormatting.duration(shownMoving, langCode))
                }
                withStyle(SpanStyle(color = colors.textSecondary)) {
                    append(if (uz) " rulda · " else " за рулём · ")
                    append(formatTripsCount(shownTrips, uz))
                }
            },
            style = RadarTypography.body,
        )

        if (selectedDayEpochSec != null) {
            Spacer(Modifier.height(2.dp))
            val totalStr = RadarFormatting.distance(summary.distance, langCode)
            Text(
                text = if (period == StatsPeriod.MONTH) {
                    if (uz) "oylik $totalStr dan" else "из $totalStr за месяц"
                } else {
                    if (uz) "haftalik $totalStr dan" else "из $totalStr за неделю"
                },
                style = RadarTypography.caption,
                color = colors.textTertiary,
            )
        } else {
            if (jamSeconds != null && jamSeconds >= 60.0) {
                Row(
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button, onClick = onOpenJams)
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = if (uz) {
                            "shundan ${RadarFormatting.duration(jamSeconds, langCode)} tirbandlikda"
                        } else {
                            "из них ${RadarFormatting.duration(jamSeconds, langCode)} в пробках"
                        },
                        style = RadarTypography.captionSemibold,
                        color = colors.accent,
                    )
                    RadarUiIcon(name = "chevronRight", tint = colors.accent, size = 11.dp, strokeScale = 1.3f)
                }
            }
            if (comparisonText != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = comparisonText,
                    style = RadarTypography.caption,
                    color = colors.textTertiary,
                )
            }
        }

        // График столбцов ВНУТРИ той же карточки
        if (bars.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            ItogiBarsChart(
                bars = bars,
                period = period,
                selectedDayEpochSec = selectedDayEpochSec,
                firstDrivenDayEpochSec = firstDrivenDayEpochSec,
                nowEpochSec = nowEpochSec,
                langCode = langCode,
                onSelectBar = onSelectBar,
            )
        }

        // Строка «Карта проездов» с 56×56 миниатюрой ВНУТРИ той же карточки
        if (hasMapContent) {
            Spacer(Modifier.height(14.dp))
            HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
            val thumbShape = RoundedCornerShape(RadarRadius.small)
            val mapTripsToDraw = if (selectedDayEpochSec != null && selectedDayTrips.isNotEmpty()) {
                selectedDayTrips
            } else {
                periodTrips
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClick = onOpenMap)
                    .padding(top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(thumbShape)
                        .background(if (colors.isDaylight) Color(0xFFE7EEF6) else Color(0xFF18202C))
                        .border(1.dp, colors.stroke, thumbShape),
                    contentAlignment = Alignment.Center,
                ) {
                    val sampleTrip = remember(mapTripsToDraw) {
                        mapTripsToDraw.maxByOrNull { it.trackPoints.size }
                    }
                    val thinnedSamplePoints = remember(sampleTrip?.id, sampleTrip?.track) {
                        sampleTrip?.takeIf { it.hasTrack }?.let { thinTrackPoints(it.trackPoints, 60) }.orEmpty()
                    }
                    if (sampleTrip != null && thinnedSamplePoints.size >= 2) {
                        TrackSilhouetteCanvas(
                            points = thinnedSamplePoints,
                            passes = sampleTrip.passed,
                            lineWidth = 2.dp,
                            endpointSize = 5.dp,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        IconTile(icon = "map", tone = IconTone.MAP, size = 36.dp)
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = if (uz) "Oʻtishlar xaritasi" else "Карта проездов",
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = if (passesCount > 0) {
                            formatPassesCount(passesCount, uz)
                        } else {
                            if (uz) "Yoʻlda kameralar boʻlmagan" else "Камер по пути не было"
                        },
                        style = RadarTypography.caption,
                        color = colors.textTertiary,
                    )
                }
                RadarUiIcon(name = "chevronRight", tint = colors.textTertiary, size = 13.dp, strokeScale = 1.2f)
            }
        }
    }
}

// ==================== График столбцов (`ItogiBarsChart`) ====================

/**
 * Столбчатый график 1:1 с iOS `ItogiBarsChart.swift`:
 * - нейтрально-серые столбцы (`colors.chart.bar`), приглушённые при выборе (`barMuted`), синий (`colors.accent`) ТОЛЬКО у выбранного дня;
 * - без зелёных столбцов и без красных шапок;
 * - красная точка (`5.dp`) при `overPasses > 0`, полое красное кольцо (`6.dp`) при `edgePasses > 0`;
 * - пунктир среднего дня и условная легенда только по присутствующим маркерам.
 */
private data class PreparedDayBar(
    val dayEpochSec: Double,
    val date: LocalDate,
    val km: Double,
    val trips: Int,
    val overPasses: Int,
    val edgePasses: Int,
    val isFuture: Boolean,
    val isToday: Boolean,
    val kmLabel: String,
    val weekdayLabel: String,
    val dayOfMonthLabel: String,
)

@Composable
fun ItogiBarsChart(
    bars: List<DayBar>,
    period: StatsPeriod,
    selectedDayEpochSec: Double?,
    langCode: String,
    onSelectBar: (Double) -> Unit,
    modifier: Modifier = Modifier,
    firstDrivenDayEpochSec: Double? = null,
    nowEpochSec: Double = System.currentTimeMillis() / 1000.0,
) {
    val colors = LocalRadarColors.current
    val density = LocalDensity.current
    val uz = RadarFormatting.isUzbek(langCode)
    val zone = remember { ZoneId.systemDefault() }
    val today = remember(nowEpochSec, zone) { CalendarBounds.localDate(nowEpochSec, zone) }
    val firstDrivenDate = remember(firstDrivenDayEpochSec, zone) {
        firstDrivenDayEpochSec?.let { CalendarBounds.localDate(it, zone) }
    }

    val isWeek = period == StatsPeriod.WEEK
    val isMonth = period == StatsPeriod.MONTH

    val preparedBars = remember(bars, today, firstDrivenDate, langCode, zone) {
        val locale = RadarFormatting.decimalLocale(langCode)
        bars.map { bar ->
            val barDate = CalendarBounds.localDate(bar.dayEpochSec, zone)
            val isFuture = barDate.isAfter(today) ||
                (bar.km <= 0.0 && firstDrivenDate != null && barDate.isBefore(firstDrivenDate))
            PreparedDayBar(
                dayEpochSec = bar.dayEpochSec,
                date = barDate,
                km = bar.km,
                trips = bar.trips,
                overPasses = bar.overPasses,
                edgePasses = bar.edgePasses,
                isFuture = isFuture,
                isToday = barDate == today,
                kmLabel = if (!isFuture && bar.km > 0.0) formatBarKm(bar.km, langCode) else "",
                weekdayLabel = barDate.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
                    .replaceFirstChar { it.uppercaseChar() },
                dayOfMonthLabel = barDate.dayOfMonth.toString(),
            )
        }
    }

    val peakKm = remember(preparedBars) { max(0.1, preparedBars.maxOfOrNull { it.km } ?: 0.1) }
    val peakIdx = remember(preparedBars, isMonth) {
        if (!isMonth) null else preparedBars.indices.maxByOrNull { preparedBars[it].km }?.takeIf { preparedBars[it].km > 0.0 }
    }

    // Средний день — по прошедшим дням периода (>= 2 дней с поездками)
    val averageKm = remember(preparedBars, today) {
        val past = preparedBars.filter { !it.date.isAfter(today) }
        if (past.count { it.km > 0.0 } >= 2) {
            past.sumOf { it.km } / past.size.toDouble()
        } else null
    }
    val averageLabel = remember(averageKm, langCode) {
        val avg = averageKm ?: return@remember null
        val (num, unit) = RadarFormatting.kilometersParts(avg * 1000.0, langCode)
        if (uz) "oʻrt. $num\u00A0$unit/kun" else "ср. $num\u00A0$unit/день"
    }

    val selectedDate = remember(selectedDayEpochSec, zone) {
        selectedDayEpochSec?.let { CalendarBounds.localDate(it, zone) }
    }
    val selectedBarIndex = remember(preparedBars, selectedDate) {
        if (selectedDate == null) -1 else preparedBars.indexOfFirst { it.date == selectedDate }
    }

    val anySelected = selectedDayEpochSec != null
    val latestSelectedDate by rememberUpdatedState(selectedDate)
    val latestOnSelectBar by rememberUpdatedState(onSelectBar)

    val valueTextPx = with(density) { 11.sp.toPx() }
    val xAxisTextPx = with(density) { 12.sp.toPx() }
    val dashPx = with(density) { 4.dp.toPx() }
    val avgDashEffect = remember(dashPx) {
        PathEffect.dashPathEffect(floatArrayOf(dashPx, dashPx), 0f)
    }
    val ringStrokeWidthPx = with(density) { 1.2.dp.toPx() }
    val ringStroke = remember(ringStrokeWidthPx) { Stroke(width = ringStrokeWidthPx) }

    val valuePaintPrimary = remember(colors.textPrimary, valueTextPx) {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = androidColorInt(colors.textPrimary)
            textSize = valueTextPx
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }
    }
    val valuePaintSecondary = remember(colors.textSecondary, valueTextPx) {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = androidColorInt(colors.textSecondary)
            textSize = valueTextPx
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }
    }
    val valuePaintTertiary = remember(colors.textTertiary, valueTextPx) {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = androidColorInt(colors.textTertiary)
            textSize = valueTextPx
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }
    }
    val xAxisPaint = remember(colors.textTertiary, xAxisTextPx) {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = androidColorInt(colors.textTertiary)
            textSize = xAxisTextPx
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }
    }

    val legendItems = remember(preparedBars, peakIdx, peakKm, isMonth, colors, langCode) {
        val hasOver = preparedBars.any { it.overPasses > 0 }
        val hasEdge = preparedBars.any { it.overPasses == 0 && it.edgePasses > 0 }
        val showPeakLegend = isMonth && peakIdx != null
        buildList {
            if (hasOver) {
                add(
                    ChartLegendItem.Dot(
                        colors.chart.over,
                        if (isMonth) {
                            if (uz) "jarimali oshirish" else "штрафуемое превышение"
                        } else {
                            if (uz) "kamerada jarimali oshirish" else "штрафуемое превышение у камеры"
                        },
                    ),
                )
            }
            if (hasEdge) {
                add(
                    ChartLegendItem.Ring(
                        colors.chart.over,
                        if (uz) "chegarada: +2…5 km/s, jarima yoʻq" else "на грани: +2…5 км/ч, штрафа нет",
                    ),
                )
            }
            if (showPeakLegend) {
                add(
                    ChartLegendItem.Rule(
                        colors.chart.grid,
                        if (uz) {
                            "yuqori chiziq — oy maksimumi, ${RadarFormatting.distance(peakKm * 1000.0, langCode)}"
                        } else {
                            "линия сверху — максимум месяца, ${RadarFormatting.distance(peakKm * 1000.0, langCode)}"
                        },
                    ),
                )
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // Заголовок графика + компактный образец пунктира среднего дня (помещается в 1 строку на 360dp)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = if (uz) "Kunlar boʻyicha kilometrlar" else "Километры по дням",
                style = RadarTypography.captionSemibold,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (averageLabel != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Canvas(modifier = Modifier.size(width = 14.dp, height = 2.dp)) {
                        drawLine(
                            color = colors.textTertiary,
                            start = Offset(0f, size.height * 0.5f),
                            end = Offset(size.width, size.height * 0.5f),
                            strokeWidth = 1.5.dp.toPx(),
                            pathEffect = avgDashEffect,
                        )
                    }
                    Text(
                        text = averageLabel,
                        style = RadarTypography.captionSemibold,
                        color = colors.textTertiary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        // Поле столбцов (barMax = 72dp + 22dp зона цифр сверху + 22dp ось X для месяца)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (isWeek) 94.dp else 116.dp)
                .pointerInput(preparedBars, today) {
                    if (preparedBars.isEmpty()) return@pointerInput
                    detectTapGestures { offset ->
                        val idx = ((offset.x / size.width.toFloat()) * preparedBars.size)
                            .toInt()
                            .coerceIn(0, preparedBars.lastIndex)
                        val bar = preparedBars[idx]
                        if (bar.trips > 0 && !bar.date.isAfter(today)) {
                            latestOnSelectBar(bar.dayEpochSec)
                        }
                    }
                }
                .pointerInput(preparedBars, isMonth, today) {
                    if (!isMonth || preparedBars.isEmpty()) return@pointerInput
                    detectHorizontalDragGestures { change, _ ->
                        val idx = ((change.position.x / size.width.toFloat()) * preparedBars.size)
                            .toInt()
                            .coerceIn(0, preparedBars.lastIndex)
                        val bar = preparedBars[idx]
                        val already = latestSelectedDate == bar.date
                        if (bar.trips > 0 && !bar.date.isAfter(today) && !already) {
                            latestOnSelectBar(bar.dayEpochSec)
                        }
                    }
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                if (preparedBars.isEmpty()) return@Canvas
                val xAxisZonePx = if (isWeek) 0f else 22.dp.toPx()
                val barsBottomY = size.height - xAxisZonePx
                val barMaxPx = 72.dp.toPx()
                val topZonePx = barsBottomY - barMaxPx
                val count = preparedBars.size
                val slotW = size.width / count.toFloat()
                val gapPx = if (isWeek) 8.dp.toPx() else 3.dp.toPx()
                val barW = (slotW - gapPx).coerceAtLeast(2.5.dp.toPx())
                val cornerPx = if (isWeek) 5.dp.toPx() else 2.dp.toPx()
                val minBarHPx = 4.dp.toPx()
                val markR = 2.5.dp.toPx() // 5dp диаметр для over
                val ringR = 3.dp.toPx()   // 6dp диаметр для edge
                val dotGap = 3.dp.toPx()
                val labelGap = 5.dp.toPx()
                val dotOffset = 6.dp.toPx()

                // Линия максимума месяца
                if (isMonth && peakIdx != null) {
                    drawLine(
                        color = colors.chart.grid,
                        start = Offset(0f, topZonePx),
                        end = Offset(size.width, topZonePx),
                        strokeWidth = 1.dp.toPx(),
                    )
                }

                // Пунктир среднего дня
                if (averageKm != null) {
                    val avgY = barsBottomY - ((averageKm / peakKm).toFloat() * barMaxPx).coerceIn(0f, barMaxPx)
                    drawLine(
                        color = colors.textTertiary,
                        start = Offset(0f, avgY),
                        end = Offset(size.width, avgY),
                        strokeWidth = 1.5.dp.toPx(),
                        pathEffect = avgDashEffect,
                    )
                }

                for (i in preparedBars.indices) {
                    val bar = preparedBars[i]
                    val cx = slotW * i + slotW * 0.5f
                    val left = cx - barW * 0.5f
                    val isSelected = i == selectedBarIndex

                    if (!bar.isFuture && bar.km > 0.0) {
                        val barH = max(minBarHPx, ((bar.km / peakKm).toFloat() * barMaxPx))
                        val barTop = barsBottomY - barH

                        val barColor = when {
                            isSelected -> colors.accent
                            anySelected -> colors.chart.barMuted
                            else -> colors.chart.bar
                        }
                        drawRoundRect(
                            color = barColor,
                            topLeft = Offset(left, barTop),
                            size = Size(barW, barH),
                            cornerRadius = CornerRadius(cornerPx, cornerPx),
                        )

                        val showValue = isWeek || isSelected || i == peakIdx

                        if (showValue) {
                            val label = bar.kmLabel
                            val paint = when {
                                isSelected -> valuePaintPrimary
                                anySelected -> valuePaintTertiary
                                else -> valuePaintSecondary
                            }
                            val textY = (barTop - labelGap).coerceAtLeast(valueTextPx)
                            val textW = paint.measureText(label)
                            val halfTextW = textW * 0.5f
                            val hasMarkOnWeek = isWeek && (bar.overPasses > 0 || bar.edgePasses > 0)
                            if (hasMarkOnWeek) {
                                val dotD = if (bar.overPasses > 0) markR * 2f else ringR * 2f
                                val totalW = dotD + dotGap + textW
                                val startX = (cx - totalW * 0.5f).coerceIn(0f, (size.width - totalW).coerceAtLeast(0f))
                                val dotCy = textY - valueTextPx * 0.35f
                                if (bar.overPasses > 0) {
                                    drawCircle(
                                        color = colors.chart.over,
                                        radius = markR,
                                        center = Offset(startX + markR, dotCy),
                                    )
                                } else {
                                    drawCircle(
                                        color = colors.chart.over,
                                        radius = ringR,
                                        center = Offset(startX + ringR, dotCy),
                                        style = ringStroke,
                                    )
                                }
                                drawContext.canvas.nativeCanvas.drawText(
                                    label,
                                    startX + dotD + dotGap + halfTextW,
                                    textY,
                                    paint,
                                )
                            } else {
                                val clampedX = cx.coerceIn(halfTextW, (size.width - halfTextW).coerceAtLeast(halfTextW))
                                drawContext.canvas.nativeCanvas.drawText(label, clampedX, textY, paint)
                            }
                        } else if (bar.overPasses > 0) {
                            drawCircle(
                                color = colors.chart.over,
                                radius = markR,
                                center = Offset(cx, (barTop - dotOffset).coerceAtLeast(markR)),
                            )
                        } else if (bar.edgePasses > 0) {
                            drawCircle(
                                color = colors.chart.over,
                                radius = ringR,
                                center = Offset(cx, (barTop - dotOffset).coerceAtLeast(ringR)),
                                style = ringStroke,
                            )
                        }
                    } else if (!bar.isFuture && isWeek) {
                        // Прошедший пустой день недели — тихое тире «—»
                        drawContext.canvas.nativeCanvas.drawText(
                            "—",
                            cx,
                            barsBottomY - 4.dp.toPx(),
                            valuePaintTertiary,
                        )
                    }
                }

                // Ось X для месяца рисуем прямо в Canvas с безопасным зажимом в [halfW, width - halfW]
                if (!isWeek) {
                    val labelY = barsBottomY + 6.dp.toPx() + xAxisTextPx * 0.85f
                    val minGapPx = 6.dp.toPx()
                    var lastDrawnRight = Float.NEGATIVE_INFINITY
                    for (i in preparedBars.indices) {
                        if (i % 7 != 0) continue
                        val lbl = preparedBars[i].dayOfMonthLabel
                        val halfW = xAxisPaint.measureText(lbl) * 0.5f
                        val cx = slotW * i + slotW * 0.5f
                        val x = cx.coerceIn(halfW, (size.width - halfW).coerceAtLeast(halfW))
                        if (x - halfW >= lastDrawnRight + minGapPx) {
                            drawContext.canvas.nativeCanvas.drawText(lbl, x, labelY, xAxisPaint)
                            lastDrawnRight = x + halfW
                        }
                    }
                    val lastIdx = preparedBars.lastIndex
                    if (lastIdx > 0 && lastIdx % 7 != 0) {
                        val lbl = preparedBars[lastIdx].dayOfMonthLabel
                        val halfW = xAxisPaint.measureText(lbl) * 0.5f
                        val cx = slotW * lastIdx + slotW * 0.5f
                        val x = cx.coerceIn(halfW, (size.width - halfW).coerceAtLeast(halfW))
                        if (x - halfW >= lastDrawnRight + minGapPx) {
                            drawContext.canvas.nativeCanvas.drawText(lbl, x, labelY, xAxisPaint)
                        }
                    }
                }
            }
        }

        // Ось X для недели (7 коротких названий дней недели)
        if (isWeek) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                preparedBars.forEach { bar ->
                    Text(
                        text = bar.weekdayLabel,
                        style = if (bar.isToday) RadarTypography.captionBold else RadarTypography.captionSemibold,
                        color = when {
                            bar.isToday -> colors.textPrimary
                            bar.isFuture -> colors.textTertiary.copy(alpha = 0.45f)
                            else -> colors.textTertiary
                        },
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                    )
                }
            }
        }

        // Условная компактная легенда
        if (legendItems.isNotEmpty()) {
            ChartLegendRow(
                items = legendItems,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

// ==================== 2. Группа «Как ездили» ====================

@Composable
private fun HowYouDroveGroup(
    period: StatsPeriod,
    summary: PeriodSummary,
    periodTrips: List<TripRecord>,
    isCurrentWeek: Boolean,
    langCode: String,
    onOpenRating: () -> Unit,
    onOpenPassCameraOnMap: (String?) -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)

    val allPasses = remember(periodTrips) { periodTrips.flatMap { it.passed } }
    val silentPasses = remember(allPasses) { allPasses.filter { it.silent == true } }
    val warnedCount = allPasses.size - silentPasses.size
    val topOverLoc = summary.topOverLocation?.takeIf { it.isNotBlank() && summary.topOverCount > 0 }
    val topOverPass = remember(topOverLoc, allPasses) {
        if (topOverLoc == null) null else allPasses.firstOrNull { it.location == topOverLoc && it.verdict == PassVerdict.OVER }
    }
    val topOverTotalAtLoc = remember(topOverLoc, allPasses) {
        if (topOverLoc == null) 0 else allPasses.count { it.location == topOverLoc }
    }

    val ratingVal = summary.rating
    val ratingDeltaVal = summary.ratingDelta
    val ratingTitle = if (period == StatsPeriod.MONTH) {
        if (uz) "Oy reytingi" else "Рейтинг месяца"
    } else {
        if (uz) "Hafta reytingi" else "Рейтинг недели"
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        GroupTitle(if (uz) "Qanday haydadingiz" else "Как ездили")
        RowGroup {
            // Строка рейтинга (пороги 75/60 через colors.scoreColor)
            if (ratingVal != null) {
                val rColor = colors.scoreColor(ratingVal)
                val deltaLine = if (ratingDeltaVal != null && ratingDeltaVal != 0) {
                    val cmp = if (period == StatsPeriod.MONTH) {
                        if (uz) "oʻtgan oyga" else "к прошлому месяцу"
                    } else {
                        if (uz) "oʻtgan haftaga" else "к прошлой неделе"
                    }
                    "\n${RadarFormatting.signed(ratingDeltaVal)} $cmp"
                } else ""
                val subtitle = if (ratingVal >= 100) {
                    if (uz) "Ball yechilmadi — shunday davom eting$deltaLine" else "Ничего не сняли — так держать$deltaLine"
                } else {
                    val lost = 100 - ratingVal
                    if (uz) {
                        "$lost ball yechilgan · meʼyorda ${summary.cleanPasses}, oshirish ${summary.overPasses}$deltaLine"
                    } else {
                        "Сняли $lost: в лимите ${summary.cleanPasses}, превышений ${summary.overPasses}$deltaLine"
                    }
                }
                RowItem(
                    title = "$ratingTitle · ${ratingTierTitle(ratingVal, uz)}",
                    subtitle = subtitle,
                    icon = "gauge",
                    iconTint = colors.textSecondary,
                    iconTone = IconTone.TRIP,
                    trailingValue = ratingVal.toString(),
                    trailingValueColor = rColor,
                    trailingValueBold = true,
                    showChevron = true,
                    onClick = onOpenRating,
                )
            } else {
                // Рейтинга ещё нет — тихий нейтральный круг (`textTertiary`, без `iconTone`), чтобы не читался зелёным хорошим баллом.
                RowItem(
                    title = ratingTitle,
                    subtitle = if (uz) "bir nechta safardan keyin paydo boʻladi" else "появится после нескольких поездок",
                    icon = "gauge",
                    iconTint = colors.textTertiary,
                    iconTone = null,
                    trailingValue = "—",
                    trailingValueColor = colors.textTertiary,
                    showChevron = false,
                )
            }

            // Строка «Предупреждения»
            if (allPasses.isNotEmpty()) {
                RowDivider(insetStart = 58.dp)
                val warnSubtitle = if (silentPasses.isNotEmpty()) {
                    if (uz) "ogohlantirishsiz: ${silentPasses.size}" else "без предупреждения: ${silentPasses.size}"
                } else {
                    if (uz) "har bir kamera haqida oldindan aytdik" else "о каждой камере сказали заранее"
                }
                RowItem(
                    title = if (uz) "Ogohlantirishlar" else "Предупреждения",
                    subtitle = warnSubtitle,
                    icon = "bell",
                    iconTint = colors.textSecondary,
                    iconTone = IconTone.SOUND,
                    trailingValue = if (uz) "$warnedCount / ${allPasses.size}" else "$warnedCount из ${allPasses.size}",
                    showChevron = false,
                )
            }

            // Строка совета у проблемной камеры
            if (topOverLoc != null) {
                RowDivider(insetStart = 58.dp)
                val shortLoc = topOverLoc.substringBefore(",").take(36)
                val topLimit = topOverPass?.limitKmh
                val insightTitle = if (topLimit != null) {
                    if (uz) "«$shortLoc» da $topLimit saqlang" else "Держите $topLimit у «$shortLoc»"
                } else {
                    if (uz) "«$shortLoc» da sekinlashing" else "Сбавьте у «$shortLoc»"
                }
                val totalAt = max(summary.topOverCount, topOverTotalAtLoc)
                RowItem(
                    title = insightTitle,
                    subtitle = if (uz) {
                        "$totalAt oʻtishdan ${summary.topOverCount} tasi cheklovdan yuqori"
                    } else {
                        "${summary.topOverCount} из $totalAt проездов выше лимита"
                    },
                    icon = "lightbulb",
                    iconTint = colors.textSecondary,
                    iconTone = IconTone.MONEY,
                    showChevron = true,
                    onClick = { onOpenPassCameraOnMap(topOverPass?.id) },
                )
            }

            // Строка цели недели (только на текущей неделе!)
            if (isCurrentWeek) {
                RowDivider(insetStart = 58.dp)
                val (goalCaption, goalStatus) = when {
                    summary.cameras == 0 -> {
                        (if (uz) "Bu haftada kameralardan hali oʻtilmadi" else "На этой неделе у камер ещё не проезжали") to null
                    }
                    summary.overPasses > 0 -> {
                        (if (uz) {
                            "Buzildi: ${summary.overPasses} oshirish. Keyingi haftadan yangi urinish"
                        } else {
                            "Сорвана: ${summary.overPasses} превышений. Новая попытка со следующей недели"
                        }) to (if (uz) "buzildi" else "сорвана")
                    }
                    summary.edgePasses > 0 -> {
                        (if (uz) {
                            "Hozircha jarimali oshirishsiz: ${summary.cleanPasses} oʻtish, chegarada bor"
                        } else {
                            "Пока без штрафуемых превышений: ${summary.cleanPasses} проездов, есть на грани"
                        }) to null
                    }
                    else -> {
                        (if (uz) {
                            "Hozircha oshirishsiz: ${summary.cleanPasses} oʻtish"
                        } else {
                            "Пока без превышений: ${summary.cleanPasses} проездов"
                        }) to null
                    }
                }
                RowItem(
                    title = if (uz) "Maqsad: oshirishsiz hafta" else "Цель: неделя без превышений",
                    subtitle = goalCaption,
                    icon = "target",
                    iconTint = colors.textSecondary,
                    iconTone = IconTone.TRIP,
                    trailingValue = goalStatus,
                    trailingValueColor = colors.textSecondary,
                    showChevron = false,
                )
            }
        }
    }
}

// ==================== 3. Строка «Могут прийти» в группе «Деньги» ====================

@Composable
private fun PossibleMoneyRow(
    summary: PeriodSummary,
    langCode: String,
    onClick: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val judged = summary.cleanPasses + summary.overPasses
    val over = summary.overPasses

    when {
        over > 0 && summary.fineRisk > 0.0 -> {
            RowItem(
                title = if (uz) "$over ta jarima kelishi mumkin" else "Могут прийти ${finesWordRu(over)}",
                subtitle = "≈\u00A0${RadarFormatting.money(summary.fineRisk, langCode)} · " + if (uz) {
                    "taxmin: $judged oʻtishdan $over tasi · qaror emas"
                } else {
                    "оценка: $over из $judged проездов · не постановления"
                },
                icon = "doc",
                iconTint = colors.textSecondary,
                iconTone = IconTone.MONEY,
                showChevron = true,
                onClick = onClick,
            )
        }
        over > 0 -> {
            RowItem(
                title = if (uz) "Davr jarimalari belgilangan" else "Штрафы периода отмечены",
                subtitle = if (uz) "$judged oʻtishdan $over oshirish" else "$over из $judged проездов",
                icon = "doc",
                iconTint = colors.textSecondary,
                iconTone = IconTone.MONEY,
                showChevron = true,
                onClick = onClick,
            )
        }
        summary.edgePasses > 0 -> {
            RowItem(
                title = if (uz) "Jarimali oshirishlar yoʻq" else "Штрафуемых превышений нет",
                subtitle = if (uz) {
                    "chegarada: $judged oʻtishdan ${summary.edgePasses} tasi — jarima yoʻq, ball yechilgan"
                } else {
                    "на грани: ${summary.edgePasses} из $judged проездов — штрафа обычно нет, балл снят"
                },
                icon = "exclamationCircle",
                iconTint = colors.warning,
                iconTone = IconTone.MONEY,
                showChevron = true,
                onClick = onClick,
            )
        }
        else -> {
            RowItem(
                title = if (uz) "Jarimali oshirishlar yoʻq" else "Штрафуемых превышений нет",
                subtitle = if (uz) {
                    "Hozircha oshirishsiz: $judged oʻtish"
                } else {
                    "Пока без превышений: $judged проездов"
                },
                icon = "checkCircle",
                iconTint = colors.success,
                iconTone = IconTone.TRIP,
                showChevron = true,
                onClick = onClick,
            )
        }
    }
}

// ==================== 5. Поездки и `TripListRow` ====================

@Composable
private fun TripsPreviewGroup(
    title: String,
    trips: List<TripRecord>,
    showsAllLink: Boolean,
    totalCount: Int,
    showClockOnly: Boolean,
    langCode: String,
    zone: ZoneId,
    onOpenTrip: (TripRecord) -> Unit,
    onOpenAll: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        GroupTitle(title)
        RowGroup {
            trips.forEachIndexed { idx, trip ->
                if (idx > 0) {
                    RowDivider(insetStart = 70.dp)
                }
                TripListRow(
                    trip = trip,
                    title = if (showClockOnly) {
                        RadarFormatting.clockTime(trip.startedAtEpochSec, zone)
                    } else {
                        RadarFormatting.fullDateTime(trip.startedAtEpochSec, langCode, zone)
                    },
                    langCode = langCode,
                    onClick = { onOpenTrip(trip) },
                )
            }
            if (showsAllLink) {
                RowDivider(insetStart = 0.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = RadarRadius.controlSize)
                        .clickable(role = Role.Button, onClick = onOpenAll)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (uz) {
                            "Barcha $totalCount safar"
                        } else {
                            "Все ${formatTripsCount(totalCount, false)}"
                        },
                        style = RadarTypography.bodyMedium,
                        color = colors.accent,
                        modifier = Modifier.weight(1f),
                    )
                    RadarUiIcon(name = "chevronRight", tint = colors.textTertiary, size = 13.dp, strokeScale = 1.2f)
                }
            }
        }
    }
}

/**
 * Строка поездки 1:1 с iOS `TripListRow`:
 * - слева `44×44` скруглённый (`12.dp`) силуэт трека Canvas (или иконка `car`, если трека нет);
 * - заголовок, пробег/время, самая дорогая камера (если сняла балл), остановки;
 * - справа обычный текст балла `"92"` / `"балл"` (БЕЗ цветного квадрата и БЕЗ кнопки `✕`!) + шеврон.
 */
@Composable
internal fun TripListRow(
    trip: TripRecord,
    title: String,
    langCode: String,
    onClick: () -> Unit,
    finishTag: String? = null,
    finishIcon: String? = null,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val scoreInt = trip.score?.roundToInt()
    val stops = trip.stops.orEmpty()

    val worstPenalty = remember(trip.passed, langCode) {
        var worstPts = 0
        var worstPlace = ""
        var worstEdge = false
        for (p in trip.passed) {
            val pts = passPenaltyPoints(p)
            if (pts > worstPts) {
                worstPts = pts
                worstPlace = p.location.ifBlank { RadarFormatting.cameraTypeTitle(p.kind, langCode) }
                worstEdge = p.verdict == PassVerdict.EDGE
            }
        }
        if (worstPts > 0) Triple(worstPts, worstPlace, worstEdge) else null
    }

    val factsLine = buildString {
        append(RadarFormatting.distance(trip.distanceMeters, langCode))
        append(" · ")
        append(RadarFormatting.duration(trip.movingDuration, langCode))
        append(if (uz) " rulda" else " за рулём")
        if (!trip.hasTrack) {
            append(if (uz) " · treksiz" else " · без трека")
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 64.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 44×44 мини-силуэт трека (или car icon)
        val thinnedPoints = remember(trip.id, trip.track) {
            if (trip.hasTrack) thinTrackPoints(trip.trackPoints, 60) else emptyList()
        }
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(RadarRadius.small))
                .background(colors.background.copy(alpha = 0.6f)),
            contentAlignment = Alignment.Center,
        ) {
            if (thinnedPoints.size >= 2) {
                TrackSilhouetteCanvas(
                    points = thinnedPoints,
                    lineWidth = 2.dp,
                    endpointSize = 6.dp,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                RadarGlyphIcon(glyph = "car", tint = colors.textTertiary, size = 18.dp)
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = title,
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (finishTag != null && finishIcon != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        RadarUiIcon(name = finishIcon, tint = colors.textSecondary, size = 11.dp)
                        Text(
                            text = finishTag,
                            style = RadarTypography.captionSemibold,
                            color = colors.textSecondary,
                            maxLines = 1,
                        )
                    }
                }
            }
            Text(
                text = factsLine,
                style = RadarTypography.caption,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (worstPenalty != null) {
                val (pts, place, isEdge) = worstPenalty
                Text(
                    text = if (uz) "balldan −$pts · $place" else "−$pts к баллу · $place",
                    style = RadarTypography.captionMedium,
                    color = if (isEdge) colors.warning else colors.danger,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (stops.isNotEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    RadarUiIcon(name = "pauseCircle", tint = colors.textTertiary, size = 12.dp)
                    Text(
                        text = if (uz) "Yoʻlda toʻxtashlar: ${stops.size}" else "Остановок в пути: ${stops.size}",
                        style = RadarTypography.captionMedium,
                        color = colors.textTertiary,
                    )
                }
            }
        }

        if (scoreInt != null) {
            Column(
                modifier = Modifier.defaultMinSize(minWidth = 38.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = scoreInt.toString(),
                    style = RadarTypography.bodyBoldNumeral,
                    color = colors.scoreColor(scoreInt),
                    maxLines = 1,
                )
                Text(
                    text = if (uz) "ball" else "балл",
                    style = RadarTypography.caption,
                    color = colors.textTertiary,
                    maxLines = 1,
                )
            }
        }

        RadarUiIcon(name = "chevronRight", tint = colors.textTertiary, size = 13.dp, strokeScale = 1.2f)
    }
}

// ==================== Полный список поездок окна (`TripsListPage`) ====================

@Composable
private fun TripGroupedCardItem(
    index: Int,
    count: Int,
    dividerInsetStart: Dp = 70.dp,
    bottomSpacing: Dp = 16.dp,
    content: @Composable () -> Unit,
) {
    val colors = LocalRadarColors.current
    val corner = 14.dp
    val shape = when {
        count <= 1 -> RoundedCornerShape(corner)
        index == 0 -> RoundedCornerShape(topStart = corner, topEnd = corner)
        index == count - 1 -> RoundedCornerShape(bottomStart = corner, bottomEnd = corner)
        else -> RectangleShape
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = if (index == count - 1) bottomSpacing else 0.dp)
            .clip(shape)
            .background(colors.surface),
    ) {
        if (index > 0) {
            RowDivider(insetStart = dividerInsetStart)
        }
        content()
    }
}

@Composable
private fun TripsListPage(
    periodTitle: String,
    summary: PeriodSummary,
    trips: List<TripRecord>,
    dismissedMergeId: Double?,
    langCode: String,
    onBack: () -> Unit,
    onOpenTrip: (TripRecord) -> Unit,
    onMergeTrips: (older: TripRecord, newer: TripRecord) -> Unit,
    onDismissMerge: (Double) -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val zone = remember { ZoneId.systemDefault() }

    // Предложение склеить две последние соседние поездки
    val mergePair = remember(trips, dismissedMergeId, zone) {
        if (trips.size < 2) return@remember null
        val newer = trips[0]
        val older = trips[1]
        if (dismissedMergeId == newer.id) return@remember null
        if (canMergeAdjacentTrips(older, newer, zone)) older to newer else null
    }

    val dayGroups = remember(trips, zone) {
        trips.groupBy { CalendarBounds.localDate(it.startedAtEpochSec, zone) }
            .entries
            .sortedByDescending { it.key }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.background)
                .statusBarsPadding(),
        ) {
            InlineNavBar(
                title = if (uz) "Safarlar" else "Поездки",
                onBack = onBack,
            )
            HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(16.dp),
        ) {
            item(key = "caption") {
                Text(
                    text = "$periodTitle · ${formatTripsCount(summary.trips, uz)} · ${RadarFormatting.distance(summary.distance, langCode)}",
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 16.dp),
                )
            }

            if (mergePair != null) {
                val (older, newer) = mergePair
                val gapSec = max(0.0, newer.startedAtEpochSec - older.endedAtEpochSec)
                item(key = "merge_card") {
                    StatCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 16.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            IconBadge(
                                icon = "routeOverview",
                                tint = colors.textSecondary,
                                size = 30.dp,
                                tone = IconTone.TRIP,
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = if (uz) "Bu bitta safarga oʻxshaydi" else "Похоже, это одна поездка",
                                    style = RadarTypography.bodyBoldNumeral,
                                    color = colors.textPrimary,
                                )
                                Text(
                                    text = if (uz) {
                                        "${RadarFormatting.clockTime(older.startedAtEpochSec, zone)} va ${RadarFormatting.clockTime(newer.startedAtEpochSec, zone)} orasida ${RadarFormatting.duration(gapSec, langCode)} toʻxtash"
                                    } else {
                                        "${RadarFormatting.clockTime(older.startedAtEpochSec, zone)} и ${RadarFormatting.clockTime(newer.startedAtEpochSec, zone)} разделяет стоянка ${RadarFormatting.duration(gapSec, langCode)}"
                                    },
                                    style = RadarTypography.body,
                                    color = colors.textSecondary,
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PillButton(
                                text = if (uz) "Birlashtirish" else "Объединить",
                                onClick = { onMergeTrips(older, newer) },
                                style = PillButtonStyle.ACCENT,
                                modifier = Modifier.weight(1f),
                            )
                            PillButton(
                                text = if (uz) "Alohida safar" else "Это разные",
                                onClick = { onDismissMerge(newer.id) },
                                style = PillButtonStyle.QUIET,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            dayGroups.forEach { (date, recs) ->
                item(key = "day_header_$date") {
                    GroupTitle(
                        text = formatDayGroupHeader(date, langCode, zone),
                        modifier = Modifier.padding(bottom = 2.dp),
                    )
                }
                itemsIndexed(
                    items = recs,
                    key = { index, rec -> "day_${date}_trip_${rec.id}_$index" },
                ) { idx, rec ->
                    TripGroupedCardItem(
                        index = idx,
                        count = recs.size,
                        dividerInsetStart = 70.dp,
                        bottomSpacing = 16.dp,
                    ) {
                        TripListRow(
                            trip = rec,
                            title = RadarFormatting.clockTime(rec.startedAtEpochSec, zone),
                            langCode = langCode,
                            onClick = { onOpenTrip(rec) },
                        )
                    }
                }
            }
        }
    }
}

// ==================== Поездки по месяцам (`ArchiveTripsPage`) ====================

@Composable
private fun ArchiveTripsPage(
    history: List<TripRecord>,
    days: List<TripDay>,
    home: GeoPoint?,
    work: GeoPoint?,
    langCode: String,
    onBack: () -> Unit,
    onOpenTrip: (TripRecord) -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val zone = remember { ZoneId.systemDefault() }
    var onlyFined by remember { mutableStateOf(false) }

    val filtered = remember(history, onlyFined) {
        if (!onlyFined) history else history.filter { it.cameraTally.over > 0 }
    }
    val byMonth = remember(filtered) {
        filtered.groupBy { YearMonth.from(CalendarBounds.localDate(it.startedAtEpochSec, zone)) }
            .entries
            .sortedByDescending { it.key }
    }
    val monthMeters = remember(byMonth, days) {
        byMonth.associate { (ym, _) ->
            val startEpoch = CalendarBounds.dateToEpochSec(ym.atDay(1), zone)
            val endEpoch = CalendarBounds.dateToEpochSec(ym.plusMonths(1).atDay(1), zone)
            ym to TripDayBook.summary(days, EpochInterval(startEpoch, endEpoch)).distance
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.background)
                .statusBarsPadding(),
        ) {
            InlineNavBar(
                title = if (uz) "Safarlar" else "Поездки",
                onBack = onBack,
            )
            HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(16.dp),
        ) {
            if (history.isEmpty()) {
                item(key = "archive_empty") {
                    EmptyState(
                        icon = "car",
                        iconTone = IconTone.TRIP,
                        title = if (uz) "Safarlar hali yoʻq" else "Поездок пока нет",
                        message = if (uz) {
                            "Birinchi safaringiz tugashi bilan bu yerda koʻrinadi."
                        } else {
                            "Первая появится здесь сразу после того, как вы доедете."
                        },
                    )
                }
            } else {
                item(key = "archive_filter") {
                    Box(modifier = Modifier.padding(bottom = 12.dp)) {
                        RadarSegmentedControl(
                            options = listOf(
                                if (uz) "Barchasi" else "Все",
                                if (uz) "Oshirish bilan" else "С превышениями",
                            ),
                            selectedIndex = if (onlyFined) 1 else 0,
                            onSelect = { onlyFined = it == 1 },
                        )
                    }
                }

                if (byMonth.isEmpty() && onlyFined) {
                    item(key = "archive_none_fined") {
                        Text(
                            text = if (uz) {
                                "Saqlangan safarlar orasida tezlik oshirish boʻlmagan"
                            } else {
                                "Поездок с превышениями среди сохранённых нет"
                            },
                            style = RadarTypography.body,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(top = 8.dp, start = 4.dp),
                        )
                    }
                }

                byMonth.forEach { (ym, recs) ->
                    val monthTitle = ym.atDay(1)
                        .format(DateTimeFormatter.ofPattern("LLLL yyyy", RadarFormatting.decimalLocale(langCode)))
                        .replaceFirstChar { it.uppercaseChar() }
                    val dist = monthMeters[ym] ?: 0.0
                    item(key = "am_hdr_$ym") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            Text(
                                text = monthTitle,
                                style = RadarTypography.bodyMedium,
                                color = colors.textPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = RadarFormatting.distance(dist, langCode),
                                style = RadarTypography.body,
                                color = colors.textSecondary,
                            )
                        }
                    }
                    itemsIndexed(
                        items = recs,
                        key = { index, rec -> "am_${ym}_trip_${rec.id}_$index" },
                    ) { idx, rec ->
                        val endCoord = rec.endCoordinate
                        val finishPair = when {
                            endCoord != null && home != null &&
                                GeoMath.fastDistance(endCoord.lat, endCoord.lon, home.lat, home.lon) <= AppConfig.COMMUTE_PLACE_RADIUS_METERS ->
                                (if (uz) "Uy" else "Дом") to "home"
                            endCoord != null && work != null &&
                                GeoMath.fastDistance(endCoord.lat, endCoord.lon, work.lat, work.lon) <= AppConfig.COMMUTE_PLACE_RADIUS_METERS ->
                                (if (uz) "Ish" else "Работа") to "work"
                            else -> null
                        }
                        TripGroupedCardItem(
                            index = idx,
                            count = recs.size,
                            dividerInsetStart = 70.dp,
                            bottomSpacing = 12.dp,
                        ) {
                            TripListRow(
                                trip = rec,
                                title = RadarFormatting.fullDateTime(rec.startedAtEpochSec, langCode, zone),
                                langCode = langCode,
                                finishTag = finishPair?.first,
                                finishIcon = finishPair?.second,
                                onClick = { onOpenTrip(rec) },
                            )
                        }
                    }
                }

                if (byMonth.isNotEmpty()) {
                    item(key = "archive_note") {
                        Text(
                            text = if (uz) {
                                "Treklar bir hafta saqlanadi, yakunlar — muddatsiz"
                            } else {
                                "Треки хранятся неделю, итоги — без срока"
                            },
                            style = RadarTypography.caption,
                            color = colors.textTertiary,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

// ==================== Достижения ====================

private data class TripAchievement(
    val id: String,
    val icon: String,
    val title: String,
    val detail: String,
    val subtitle: String,
    val progress: Float,
    val earned: Boolean,
)

private fun buildAchievements(stats: LifetimeStats, langCode: String): List<TripAchievement> {
    val uz = RadarFormatting.isUzbek(langCode)
    val totalKm = stats.distanceMeters / 1000.0
    fun badge(
        id: String,
        icon: String,
        titleRu: String,
        titleUz: String,
        detailRu: String,
        detailUz: String,
        current: Double,
        target: Double,
        unitRu: String,
        unitUz: String,
    ): TripAchievement {
        val frac = (current / target).toFloat().coerceIn(0f, 1f)
        val curText = RadarFormatting.formatInt(current.toLong(), langCode)
        val tgtText = RadarFormatting.formatInt(target.toLong(), langCode)
        return TripAchievement(
            id = id,
            icon = icon,
            title = if (uz) titleUz else titleRu,
            detail = if (uz) detailUz else detailRu,
            subtitle = if (uz) "$curText / $tgtText $unitUz" else "$curText из $tgtText $unitRu",
            progress = frac,
            earned = current >= target,
        )
    }
    return listOf(
        badge(
            "km_100", "routeOverview", "Первые 100 км", "Ilk 100 km",
            "Проехать 100 км с RadarMap", "RadarMap bilan 100 km bosib oʻtish",
            totalKm, 100.0, "км", "km",
        ),
        badge(
            "km_1000", "routeOverview", "Тысяча километров", "Ming kilometr",
            "Набрать 1 000 км пробега", "1 000 km masofa yigʻish",
            totalKm, 1000.0, "км", "km",
        ),
        badge(
            "km_5000", "routeOverview", "5 000 км за рулём", "5 000 km yoʻlda",
            "Большой пробег в поездках", "Safarlarda katta masofa",
            totalKm, 5000.0, "км", "km",
        ),
        badge(
            "streak_5", "trophy", "5 чистых поездок подряд", "5 ta toza safar ketma-ket",
            "Пять поездок без штрафуемых превышений", "Jarimali oshirishsiz beshta safar",
            stats.bestStreak.toDouble(), 5.0, "поездок", "safar",
        ),
        badge(
            "streak_20", "trophy", "20 поездок без штрафа", "20 ta jarimasiz safar",
            "Двадцать чистых поездок подряд", "Ketma-ket yigirmata toza safar",
            stats.bestStreak.toDouble(), 20.0, "поездок", "safar",
        ),
        badge(
            "cam_50", "shieldCheck", "50 камер в лимите", "50 ta kamera meʼyorda",
            "Пройти 50 камер без превышения", "50 ta kameradan oshirishsiz oʻtish",
            stats.camerasInLimit.toDouble(), 50.0, "камер", "kamera",
        ),
        badge(
            "cam_200", "shieldCheck", "200 камер без штрафа", "200 ta kamera jarimasiz",
            "Пройти 200 камер в лимите", "200 ta kameradan meʼyorda oʻtish",
            stats.camerasInLimit.toDouble(), 200.0, "камер", "kamera",
        ),
    )
}

@Composable
private fun AchievementDetailDialog(
    badge: TripAchievement,
    langCode: String,
    onDismiss: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    Dialog(onDismissRequest = onDismiss) {
        StatCard(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = RadarRadius.panel,
            contentPadding = PaddingValues(20.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IconBadge(
                    icon = badge.icon,
                    tint = colors.textSecondary,
                    size = 56.dp,
                    tone = IconTone.TRIP,
                )
                Text(
                    text = badge.title,
                    style = RadarTypography.headline,
                    color = colors.textPrimary,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = badge.detail,
                    style = RadarTypography.body,
                    color = colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
                if (badge.earned) {
                    StatusTag(
                        text = if (uz) "Olindi" else "Получено",
                        level = StatusLevel.NORMAL,
                    )
                } else {
                    MeterBar(
                        progress = badge.progress,
                        height = 6.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                    )
                    Text(
                        text = "${badge.subtitle} · ${(badge.progress * 100f).roundToInt()}\u00A0%",
                        style = RadarTypography.bodyMedium,
                        color = colors.textSecondary,
                    )
                }
                Spacer(Modifier.height(4.dp))
                PillButton(
                    text = if (uz) "Tayyor" else "Готово",
                    onClick = onDismiss,
                    style = PillButtonStyle.ACCENT,
                )
            }
        }
    }
}

// ==================== Разбор рейтинга (`RatingDetailView`) ====================

@Composable
private fun RatingDetailView(
    periodTitle: String,
    summary: PeriodSummary,
    trips: List<TripRecord>,
    langCode: String,
    onBack: () -> Unit,
    onOpenTrip: (TripRecord) -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val zone = remember { ZoneId.systemDefault() }
    val sortedByLowestScore = remember(trips) { trips.sortedBy { it.score ?: 101.0 } }
    val ratingVal = summary.rating
    val deltaVal = summary.ratingDelta

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.background)
                .statusBarsPadding(),
        ) {
            InlineNavBar(
                title = if (uz) "Reyting tahlili" else "Разбор рейтинга",
                onBack = onBack,
            )
            HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(16.dp),
        ) {
            item(key = "rating_hero") {
                StatCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 16.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        if (ratingVal != null) {
                            RatingRing(score = ratingVal, size = 76.dp, strokeWidth = 6.dp)
                        } else {
                            // Рейтинга ещё нет — тихий нейтральный круг, чтобы не читался зелёным хорошим баллом.
                            IconBadge(
                                icon = "gauge",
                                tint = colors.textTertiary,
                                size = 76.dp,
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = periodTitle,
                                style = RadarTypography.caption,
                                color = colors.textSecondary,
                            )
                            if (ratingVal != null) {
                                Text(
                                    text = ratingTierTitle(ratingVal, uz),
                                    style = RadarTypography.headline,
                                    color = colors.scoreColor(ratingVal),
                                )
                            }
                            if (deltaVal != null && deltaVal != 0) {
                                Text(
                                    text = if (uz) {
                                        "Oldingi davrga nisbatan: ${RadarFormatting.signed(deltaVal)}"
                                    } else {
                                        "К прошлому периоду: ${RadarFormatting.signed(deltaVal)}"
                                    },
                                    style = RadarTypography.captionSemibold,
                                    color = if (deltaVal > 0) colors.success else colors.danger,
                                )
                            }
                            Text(
                                text = if (uz) {
                                    "Meʼyorda: ${summary.cleanPasses} · Chegarada: ${summary.edgePasses} · Oshirish: ${summary.overPasses}"
                                } else {
                                    "В лимите: ${summary.cleanPasses} · На грани: ${summary.edgePasses} · Превышений: ${summary.overPasses}"
                                },
                                style = RadarTypography.caption,
                                color = colors.textSecondary,
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = if (uz) {
                            "Reyting har bir safar masofasiga mutanosib hisoblanadi. Jarimalar boʻlimidagi belgilar reytingga taʼsir qilmaydi."
                        } else {
                            "Рейтинг взвешен по километражу каждой поездки и зависит только от скорости у камер и плавности езды."
                        },
                        style = RadarTypography.caption,
                        color = colors.textTertiary,
                    )
                }
            }

            if (sortedByLowestScore.isNotEmpty()) {
                item(key = "trips_by_score_header") {
                    GroupTitle(
                        text = if (uz) "Safarlar (eng past ball yuqorida)" else "Поездки по баллу",
                        modifier = Modifier.padding(bottom = 2.dp),
                    )
                }
                itemsIndexed(
                    items = sortedByLowestScore,
                    key = { index, trip -> "score_trip_${trip.id}_$index" },
                ) { idx, trip ->
                    TripGroupedCardItem(
                        index = idx,
                        count = sortedByLowestScore.size,
                        dividerInsetStart = 70.dp,
                        bottomSpacing = 16.dp,
                    ) {
                        TripListRow(
                            trip = trip,
                            title = RadarFormatting.fullDateTime(trip.startedAtEpochSec, langCode, zone),
                            langCode = langCode,
                            onClick = { onOpenTrip(trip) },
                        )
                    }
                }
            }
        }
    }
}

// ==================== Интерактивная карта проездов (`PeriodMapView`) ====================

@Composable
private fun PeriodMapView(
    title: String,
    trips: List<TripRecord>,
    focusPassId: String?,
    langCode: String,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val controller = remember { RadarMapController() }

    val allPasses = remember(trips) { trips.flatMap { it.passed } }
    val primaryTrack = remember(trips) {
        trips.maxByOrNull { it.trackPoints.size }?.trackPoints?.map { GeoPoint(it.lat, it.lon) }.orEmpty()
    }
    val mapCameras = remember(allPasses) {
        allPasses.mapNotNull { p ->
            val lat = p.lat ?: return@mapNotNull null
            val lon = p.lon ?: return@mapNotNull null
            Camera(
                id = p.cameraId,
                location = p.location,
                lat = lat,
                lon = lon,
                type = p.typeRaw,
            )
        }.distinctBy { it.id }
    }
    val cameraLimits = remember(allPasses) {
        allPasses.mapNotNull { p -> p.limitKmh?.let { p.cameraId to it } }.toMap()
    }
    val focusPass = remember(allPasses, focusPassId) {
        focusPassId?.let { id -> allPasses.firstOrNull { it.id == id } }
    }
    val fitPoints = remember(primaryTrack, mapCameras, focusPass) {
        val focusCoord = focusPass?.coordinate
        if (focusCoord != null) {
            listOf(focusCoord)
        } else {
            (primaryTrack + mapCameras.map { it.coordinate }).ifEmpty { listOf(AppConfig.MAP_FALLBACK_CENTER) }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.background)
                .statusBarsPadding(),
        ) {
            InlineNavBar(
                title = title,
                onBack = onBack,
            )
            HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            RadarMapView(
                controller = controller,
                modifier = Modifier.fillMaxSize(),
                initialCenter = fitPoints.firstOrNull() ?: AppConfig.MAP_FALLBACK_CENTER,
                initialZoom = 13.0,
                isDark = !colors.isDaylight,
                drive3d = false,
                showCompassRing = false,
                showHorizonHaze = false,
                onMapReady = { ctrl ->
                    ctrl.setStyleConfig(isDark = !colors.isDaylight, labelLanguage = langCode)
                    if (primaryTrack.size >= 2) {
                        ctrl.setActiveRoute(coords = primaryTrack)
                    }
                    ctrl.setCameras(
                        cameras = mapCameras,
                        alertCameraId = focusPass?.cameraId,
                        cameraLimits = cameraLimits,
                    )
                    ctrl.fitBounds(
                        points = fitPoints,
                        paddingLeft = 64,
                        paddingTop = 96,
                        paddingRight = 64,
                        paddingBottom = 160,
                    )
                },
            )

            // Плавающая панель поверх карты — строго MapSurface (24dp + panelShadow)
            MapSurface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(16.dp),
            ) {
                val overCount = allPasses.count { it.verdict == PassVerdict.OVER }
                val cleanCount = allPasses.count { it.verdict == PassVerdict.CLEAN }
                Text(
                    text = focusPass?.let {
                        "${it.location.ifBlank { RadarFormatting.cameraTypeTitle(it.kind, langCode) }} · ${it.speedKmh.roundToInt()} ${RadarFormatting.speedUnit(langCode)}"
                    } ?: if (uz) {
                        "Jami kameralar: ${allPasses.size} · Meʼyorda: $cleanCount · Oshirish: $overCount"
                    } else {
                        "Проездов камер: ${allPasses.size} · В лимите: $cleanCount · Превышений: $overCount"
                    },
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                )
            }
        }
    }
}

// ==================== Вспомогательные функции ====================

internal fun resolveLanguageCode(language: AppLanguage): String = when (language) {
    AppLanguage.RU -> "ru"
    AppLanguage.UZ -> "uz"
    AppLanguage.SYSTEM -> if (Locale.getDefault().language.lowercase().startsWith("uz")) "uz" else "ru"
}

private fun formatPeriodRangeTitle(
    period: StatsPeriod,
    anchorEpochSec: Double,
    langCode: String,
    zone: ZoneId,
): String {
    val locale = RadarFormatting.decimalLocale(langCode)
    val interval = period.interval(anchorEpochSec, zone)
    val startDate = CalendarBounds.localDate(interval.startEpochSec, zone)
    val endInclusive = CalendarBounds.localDate(interval.endEpochSec, zone).minusDays(1)
    return when (period) {
        StatsPeriod.DAY -> startDate.format(DateTimeFormatter.ofPattern("d MMMM yyyy", locale))
        StatsPeriod.WEEK -> {
            if (startDate.month == endInclusive.month) {
                "${startDate.dayOfMonth}–${endInclusive.format(DateTimeFormatter.ofPattern("d MMM", locale))}"
            } else {
                val fmt = DateTimeFormatter.ofPattern("d MMM", locale)
                "${startDate.format(fmt)} – ${endInclusive.format(fmt)}"
            }
        }
        StatsPeriod.MONTH -> startDate.format(DateTimeFormatter.ofPattern("LLLL yyyy", locale))
            .replaceFirstChar { it.uppercaseChar() }
    }
}

private fun formatSinceDate(epochSec: Double, langCode: String, zone: ZoneId): String {
    val uz = RadarFormatting.isUzbek(langCode)
    val date = CalendarBounds.localDate(epochSec, zone)
    val formatted = date.format(DateTimeFormatter.ofPattern("d MMMM yyyy", RadarFormatting.decimalLocale(langCode)))
    return if (uz) "$formatted dan" else "с $formatted"
}

private fun formatShortWeekdayDate(epochSec: Double, langCode: String, zone: ZoneId): String {
    val date = CalendarBounds.localDate(epochSec, zone)
    return date.format(DateTimeFormatter.ofPattern("EEE, d MMM", RadarFormatting.decimalLocale(langCode)))
        .replaceFirstChar { it.uppercaseChar() }
}

private fun formatDayGroupHeader(date: LocalDate, langCode: String, zone: ZoneId): String {
    val uz = RadarFormatting.isUzbek(langCode)
    val today = LocalDate.now(zone)
    val fullDate = date.format(DateTimeFormatter.ofPattern("d MMMM", RadarFormatting.decimalLocale(langCode)))
    return when (date) {
        today -> "${if (uz) "Bugun" else "Сегодня"}, $fullDate"
        today.minusDays(1) -> "${if (uz) "Kecha" else "Вчера"}, $fullDate"
        else -> {
            val wk = date.dayOfWeek.getDisplayName(TextStyle.SHORT, RadarFormatting.decimalLocale(langCode))
                .replaceFirstChar { it.uppercaseChar() }
            "$wk, $fullDate"
        }
    }
}

private fun formatTripsCount(count: Int, uz: Boolean): String {
    if (uz) return "$count\u00A0safar"
    val mod100 = count % 100
    val mod10 = count % 10
    val word = when {
        mod100 in 11..14 -> "поездок"
        mod10 == 1 -> "поездка"
        mod10 in 2..4 -> "поездки"
        else -> "поездок"
    }
    return "$count\u00A0$word"
}

private fun formatPassesCount(count: Int, uz: Boolean): String {
    if (uz) return "$count\u00A0ta kamera oʻtishi"
    val mod100 = count % 100
    val mod10 = count % 10
    val word = when {
        mod100 in 11..14 -> "проездов камер"
        mod10 == 1 -> "проезд камеры"
        mod10 in 2..4 -> "проезда камер"
        else -> "проездов камер"
    }
    return "$count\u00A0$word"
}

private fun finesWordRu(count: Int): String {
    val mod100 = count % 100
    val mod10 = count % 10
    val word = when {
        mod100 in 11..14 -> "штрафов"
        mod10 == 1 -> "штраф"
        mod10 in 2..4 -> "штрафа"
        else -> "штрафов"
    }
    return "$count\u00A0$word"
}

private fun findLatestCommuteTrip(
    history: List<TripRecord>,
    home: GeoPoint,
    work: GeoPoint,
    toWork: Boolean,
): TripRecord? {
    val from = if (toWork) home else work
    val to = if (toWork) work else home
    return history.firstOrNull { rec ->
        if (rec.work == true) return@firstOrNull false
        val s = rec.startCoordinate ?: return@firstOrNull false
        val e = rec.endCoordinate ?: return@firstOrNull false
        GeoMath.fastDistance(s.lat, s.lon, from.lat, from.lon) <= AppConfig.COMMUTE_PLACE_RADIUS_METERS &&
            GeoMath.fastDistance(e.lat, e.lon, to.lat, to.lon) <= AppConfig.COMMUTE_PLACE_RADIUS_METERS
    }
}

private fun canMergeAdjacentTrips(
    older: TripRecord,
    newer: TripRecord,
    zone: ZoneId = ZoneId.systemDefault(),
): Boolean {
    if (!CalendarBounds.isSameDay(older.startedAtEpochSec, newer.startedAtEpochSec, zone)) return false
    val gap = newer.startedAtEpochSec - older.endedAtEpochSec
    if (gap < 0.0 || gap > AppConfig.TRIP_MERGE_MAX_STOP_SECONDS) return false
    val olderEnd = older.endCoordinate
    val newerStart = newer.startCoordinate
    val dist = if (olderEnd != null && newerStart != null) {
        GeoMath.fastDistance(olderEnd, newerStart)
    } else 0.0
    val ctx = TripMerge.Context(
        stopDuration = gap,
        metersFromPreviousEnd = dist,
        endedManually = false,
        stopNearSavedPlace = false,
        crossesDay = false,
        existingStops = (older.stops?.size ?: 0) + (newer.stops?.size ?: 0),
        previousDuration = older.duration,
        lateStartSeconds = MERGE_LATE_START_FALLBACK_SEC,
        stopAtDestination = false,
    )
    return TripMerge.shouldMerge(ctx)
}

private fun androidColorInt(color: Color): Int = android.graphics.Color.argb(
    (color.alpha * 255).roundToInt().coerceIn(0, 255),
    (color.red * 255).roundToInt().coerceIn(0, 255),
    (color.green * 255).roundToInt().coerceIn(0, 255),
    (color.blue * 255).roundToInt().coerceIn(0, 255),
)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
