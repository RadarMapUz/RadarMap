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
import uz.radarmap.designsystem.ChoiceChip
import uz.radarmap.designsystem.EmptyState
import uz.radarmap.designsystem.IconBadge
import uz.radarmap.designsystem.IconTile
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.MapSurface
import uz.radarmap.designsystem.MeterBar
import uz.radarmap.designsystem.PillButton
import uz.radarmap.designsystem.PillButtonStyle
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSegmentedControl
import uz.radarmap.designsystem.RadarSpace
import uz.radarmap.designsystem.RadarTheme
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RatingRing
import uz.radarmap.designsystem.RowDivider
import uz.radarmap.designsystem.RowGroup
import uz.radarmap.designsystem.RowItem
import uz.radarmap.designsystem.RowMetrics
import uz.radarmap.designsystem.SheetHeader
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

/**
 * Единый вердикт у камер одной строкой (`Shared/CameraVerdict.swift`, `docs/design_language.md` §4.9–4.10):
 * «Без превышений у камер» (`success`) или «Штрафуемых превышений: N» (`danger`).
 * Денег здесь нет; если камер с известным исходом не было — `null`.
 */
sealed interface CameraVerdict {
    data object Clean : CameraVerdict
    data class Over(val count: Int) : CameraVerdict

    val isClean: Boolean get() = this is Clean
    val icon: String get() = if (isClean) "checkCircle" else "warningTriangle"

    fun title(uz: Boolean): String = when (this) {
        Clean -> if (uz) "Kameralarda tezlik oshirilmagan" else "Без превышений у камер"
        is Over -> if (uz) "Jarimali oshirishlar: $count" else "Штрафуемых превышений: $count"
    }

    companion object {
        fun of(judged: Int, over: Int): CameraVerdict? = when {
            over > 0 -> Over(over)
            judged > 0 -> Clean
            else -> null
        }

        fun of(summary: PeriodSummary): CameraVerdict? =
            of(judged = summary.cleanPasses + summary.overPasses, over = summary.overPasses)

        fun of(trip: TripRecord): CameraVerdict? {
            val tally = trip.cameraTally
            return of(judged = tally.judged, over = tally.over)
        }
    }
}

/** 1-строчный вердикт с глифом (`ItogiVerdictLine` в `ItogiPeriodHero.swift`). */
@Composable
internal fun ItogiVerdictLine(
    verdict: CameraVerdict,
    uz: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val tint = if (verdict.isClean) colors.success else colors.danger
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
    ) {
        RadarUiIcon(name = verdict.icon, tint = tint, size = 16.dp)
        Text(
            text = verdict.title(uz),
            style = RadarTypography.bodyMedium,
            color = colors.textPrimary,
            maxLines = 2,
        )
    }
}

/** Единая запись балла «86 · хорошо» (`ScoreWord` в `ItogiKit.swift`). */
@Composable
internal fun ScoreWord(
    score: Int,
    uz: Boolean,
    modifier: Modifier = Modifier,
    headline: Boolean = false,
) {
    val colors = LocalRadarColors.current
    val baseStyle = if (headline) RadarTypography.headline else RadarTypography.body
    Text(
        text = buildAnnotatedString {
            withStyle(
                SpanStyle(
                    fontWeight = FontWeight.Bold,
                    color = colors.scoreColor(score),
                ),
            ) {
                append(score.toString())
            }
            withStyle(
                SpanStyle(
                    fontWeight = FontWeight.Normal,
                    color = colors.textSecondary,
                ),
            ) {
                append(" · ")
                append(ratingLevelWord(score, uz))
            }
        },
        style = baseStyle.copy(fontFeatureSettings = "tnum"),
        maxLines = 1,
        modifier = modifier,
    )
}

/** Заголовок группы «Итогов» — `19 sp SemiBold` (`docs/design_language.md`, §2.3 & §4.9). */
@Composable
internal fun ItogiSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Text(
        text = title,
        style = RadarTypography.headline,
        color = colors.textPrimary,
        modifier = modifier.padding(top = RadarSpace.gap),
    )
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
    data object AllSections : TripDestination
    data object WorkShifts : TripDestination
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
                state = TripOverviewState(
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
                    workDriverMode = appState.workDriverMode,
                    langCode = langCode,
                ),
                actions = TripOverviewActions(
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
                    onOpenAllSections = { push(TripDestination.AllSections) },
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
                ),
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
                onClose = onClose,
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
                onClose = onClose,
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
                onClose = onClose,
            )
        }

        is TripDestination.RoadHabit -> {
            RoadHabitPage(
                isJams = dest.isJams,
                periodTitle = periodTitle,
                summary = summary,
                langCode = langCode,
                onBack = ::pop,
                onClose = onClose,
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
                    onClose = onClose,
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
                    onClose = onClose,
                    onOpenFullMap = { push(TripDestination.PeriodMap(focusTripId = trip.id, focusPassId = pass.id)) },
                    onOpenFines = onOpenFines,
                )
            }
        }

        TripDestination.RatingDetail -> {
            RatingDetailView(
                periodTitle = periodTitle,
                period = period,
                summary = summary,
                trips = periodTrips,
                langCode = langCode,
                onBack = ::pop,
                onClose = onClose,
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
                onClose = onClose,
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
                onClose = onClose,
            )
        }

        TripDestination.AllSections -> {
            AllSectionsPage(
                workTripsCount = history.count { it.work == true },
                langCode = langCode,
                onBack = ::pop,
                onClose = onClose,
                onOpenShifts = { push(TripDestination.WorkShifts) },
            )
        }

        TripDestination.WorkShifts -> {
            WorkShiftsPage(
                workTrips = history.filter { it.work == true },
                langCode = langCode,
                onBack = ::pop,
                onClose = onClose,
                onOpenTrip = { trip -> push(TripDestination.TripDetail(trip.id)) },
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
                onClose = onClose,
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

private data class TripOverviewState(
    val segment: ItogiSegment,
    val period: StatsPeriod,
    val anchorEpochSec: Double,
    val nowEpochSec: Double,
    val autoShifted: Boolean,
    val periodTitle: String,
    val summary: PeriodSummary,
    val days: List<TripDay>,
    val history: List<TripRecord>,
    val periodTrips: List<TripRecord>,
    val chartBars: List<DayBar>,
    val selectedDayEpochSec: Double?,
    val firstDrivenDayEpochSec: Double?,
    val isFirstRun: Boolean,
    val tripStartMode: TripStartMode,
    val lifetime: LifetimeStats,
    val receivedFines: List<ReceivedFine>,
    val commuteToWork: CommuteStats.CommuteSummary?,
    val commuteToHome: CommuteStats.CommuteSummary?,
    val lastCommuteToWork: TripRecord?,
    val lastCommuteToHome: TripRecord?,
    val commuteLearningEnabled: Boolean,
    val speedLimitsEnabled: Boolean,
    val carLogEnabled: Boolean,
    val workDriverMode: Boolean,
    val langCode: String,
)

private data class TripOverviewActions(
    val onSelectSegment: (ItogiSegment) -> Unit,
    val onShiftPeriod: (Int) -> Unit,
    val onJumpToAnchor: (Double) -> Unit,
    val onToggleDayFilter: (Double) -> Unit,
    val onClearDayFilter: () -> Unit,
    val onOpenCalendar: () -> Unit,
    val onOpenFines: () -> Unit,
    val onOpenRatingDetail: () -> Unit,
    val onOpenRoadHabit: (Boolean) -> Unit,
    val onOpenCommuteDetail: (Boolean) -> Unit,
    val onOpenEnergyJournal: () -> Unit,
    val onOpenAllSections: () -> Unit,
    val onOpenPeriodMap: (String?) -> Unit,
    val onOpenTripsList: () -> Unit,
    val onOpenArchive: () -> Unit,
    val onOpenTrip: (TripRecord) -> Unit,
    val onOpenShare: () -> Unit,
    val onOpenExport: () -> Unit,
    val onClose: () -> Unit,
)

@Composable
private fun TripOverviewContent(
    state: TripOverviewState,
    actions: TripOverviewActions,
) {
    val segment = state.segment
    val period = state.period
    val anchorEpochSec = state.anchorEpochSec
    val nowEpochSec = state.nowEpochSec
    val autoShifted = state.autoShifted
    val periodTitle = state.periodTitle
    val summary = state.summary
    val days = state.days
    val history = state.history
    val periodTrips = state.periodTrips
    val chartBars = state.chartBars
    val selectedDayEpochSec = state.selectedDayEpochSec
    val firstDrivenDayEpochSec = state.firstDrivenDayEpochSec
    val isFirstRun = state.isFirstRun
    val tripStartMode = state.tripStartMode
    val lifetime = state.lifetime
    val receivedFines = state.receivedFines
    val commuteToWork = state.commuteToWork
    val commuteToHome = state.commuteToHome
    val lastCommuteToWork = state.lastCommuteToWork
    val lastCommuteToHome = state.lastCommuteToHome
    val commuteLearningEnabled = state.commuteLearningEnabled
    val speedLimitsEnabled = state.speedLimitsEnabled
    val carLogEnabled = state.carLogEnabled
    val workDriverMode = state.workDriverMode
    val langCode = state.langCode

    val onSelectSegment = actions.onSelectSegment
    val onShiftPeriod = actions.onShiftPeriod
    val onJumpToAnchor = actions.onJumpToAnchor
    val onToggleDayFilter = actions.onToggleDayFilter
    val onClearDayFilter = actions.onClearDayFilter
    val onOpenCalendar = actions.onOpenCalendar
    val onOpenFines = actions.onOpenFines
    val onOpenRatingDetail = actions.onOpenRatingDetail
    val onOpenRoadHabit = actions.onOpenRoadHabit
    val onOpenCommuteDetail = actions.onOpenCommuteDetail
    val onOpenEnergyJournal = actions.onOpenEnergyJournal
    val onOpenAllSections = actions.onOpenAllSections
    val onOpenPeriodMap = actions.onOpenPeriodMap
    val onOpenTripsList = actions.onOpenTripsList
    val onOpenArchive = actions.onOpenArchive
    val onOpenTrip = actions.onOpenTrip
    val onOpenShare = actions.onOpenShare
    val onOpenExport = actions.onOpenExport
    val onClose = actions.onClose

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
        // Верхняя закреплённая шапка: SheetHeader + сегмент «Неделя / Месяц / Всё» + навигатор окна
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.background)
                .statusBarsPadding(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = RadarSpace.edge,
                        end = RadarSpace.edge,
                        top = RadarSpace.edge,
                        bottom = RadarSpace.gap,
                    ),
                verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
            ) {
                SheetHeader(
                    title = if (uz) "Natijalar" else "Итоги",
                    doneLabel = if (uz) "Tayyor" else "Готово",
                    onClose = onClose,
                    contentPadding = PaddingValues(0.dp),
                    accessory = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                        ) {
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
                        }
                    },
                )

                RadarSegmentedControl(
                    options = listOf(
                        if (uz) "Hafta" else "Неделя",
                        if (uz) "Oy" else "Месяц",
                        if (uz) "Barchasi" else "Всё",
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
                                style = RadarTypography.body,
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
                                    .clip(RoundedCornerShape(RadarRadius.cornerInner))
                                    .clickable(role = Role.Button, onClick = onOpenCalendar)
                                    .padding(horizontal = RadarSpace.gap),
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
                                Spacer(Modifier.width(RadarSpace.tight))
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
            HorizontalDivider(thickness = 1.dp, color = colors.stroke)
        }

        // Прокручиваемое тело
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(RadarSpace.edge),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.edge),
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
                        iconTone = IconTone.NEUTRAL,
                        title = if (uz) "Bu yerda safarlaringiz paydo boʻladi" else "Здесь появятся ваши поездки",
                        message = msg,
                    )
                }
            } else if (segment == ItogiSegment.LIFETIME) {
                // ==================== Вкладка «Всё» ====================
                item(key = "lifetime_hero") {
                    val (distMeters, movSec, totalTrips) = lifetimeDaysFacts
                    val (numText, unitText) = RadarFormatting.distanceParts(distMeters, langCode)
                    StatCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = RadarRadius.cornerPanel,
                        contentPadding = PaddingValues(RadarSpace.edge),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.tight)) {
                            Text(
                                text = if (uz) "Probeg" else "Пробег",
                                style = RadarTypography.body,
                                color = colors.textSecondary,
                            )
                            Row(
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                            ) {
                                Text(
                                    text = numText,
                                    style = RadarTypography.alertHero,
                                    color = colors.textPrimary,
                                    modifier = Modifier.alignByBaseline(),
                                )
                                Text(
                                    text = unitText,
                                    style = RadarTypography.bodyMedium,
                                    color = colors.textSecondary,
                                    modifier = Modifier.alignByBaseline(),
                                )
                            }
                            Text(
                                text = buildString {
                                    if (movSec > 0.0) {
                                        append(RadarFormatting.duration(movSec, langCode))
                                        append(if (uz) " rulda · " else " за рулём · ")
                                    }
                                    append(formatTripsCount(totalTrips, uz))
                                },
                                style = RadarTypography.body,
                                color = colors.textSecondary,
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
                                iconTone = IconTone.NEUTRAL,
                                trailingValue = if (uz) {
                                    "${lifetime.bestStreak} safar ketma-ket"
                                } else {
                                    "${formatTripsCount(lifetime.bestStreak, false)} подряд"
                                },
                                showChevron = false,
                            )
                            RowDivider(insetStart = RowMetrics.dividerLeading)
                        }
                        RowItem(
                            title = if (uz) "Oylar boʻyicha safarlar" else "Поездки по месяцам",
                            icon = "archive",
                            iconTone = IconTone.NEUTRAL,
                            trailingValue = history.size.toString(),
                            showChevron = true,
                            onClick = onOpenArchive,
                        )
                    }
                }

                if (earnedAchievements.isNotEmpty()) {
                    item(key = "achievements_earned") {
                        Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                            ItogiSectionHeader(
                                title = if (uz) {
                                    "Yutuqlar · olindi ${earnedAchievements.size}"
                                } else {
                                    "Достижения · получено ${earnedAchievements.size}"
                                },
                            )
                            RowGroup {
                                earnedAchievements.forEachIndexed { idx, badge ->
                                    if (idx > 0) RowDivider(insetStart = RowMetrics.dividerLeading)
                                    RowItem(
                                        title = badge.title,
                                        icon = badge.icon,
                                        iconTone = IconTone.NEUTRAL,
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
                        Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                            ItogiSectionHeader(if (uz) "Oldinda" else "Впереди")
                            RowGroup {
                                aheadAchievements.forEachIndexed { idx, badge ->
                                    if (idx > 0) RowDivider(insetStart = RowMetrics.dividerLeading)
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(role = Role.Button) { selectedBadge = badge }
                                            .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
                                        verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                                        ) {
                                            IconBadge(
                                                icon = badge.icon,
                                                size = RowMetrics.badge,
                                                tone = IconTone.NEUTRAL,
                                            )
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                                            ) {
                                                Text(
                                                    text = badge.title,
                                                    style = RadarTypography.bodyMedium,
                                                    color = colors.textPrimary,
                                                )
                                                Text(
                                                    text = badge.subtitle,
                                                    style = RadarTypography.body,
                                                    color = colors.textSecondary,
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
                                            height = 4.dp,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = RowMetrics.badge + RowMetrics.gap),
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
                        iconTone = IconTone.NEUTRAL,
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
                        onOpenMap = { onOpenPeriodMap(null) },
                    )
                }

                if (selectedDayEpochSec != null) {
                    // Выбран день: «Деньги в этот день» + «Поездки дня»
                    if (selectedDaySummary != null && !selectedDaySummary.isEmpty) {
                        val dayJudged = selectedDaySummary.cleanPasses + selectedDaySummary.overPasses
                        if (dayJudged > 0) {
                            item(key = "day_money") {
                                Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                                    ItogiSectionHeader(if (uz) "Shu kuni pul" else "Деньги в этот день")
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
                                style = RadarTypography.body,
                                color = colors.textSecondary,
                                modifier = Modifier.padding(horizontal = RadarSpace.tight),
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
                            Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                                ItogiSectionHeader(if (uz) "Pul" else "Деньги")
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
                                        if (hasPrev) RowDivider(insetStart = RowMetrics.dividerLeading)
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
                                            iconTone = if (overdueCount > 0) IconTone.RED else RadarTheme.attentionTone,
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
                    val jamSeconds = summary.jamSeconds?.takeIf { it >= 60.0 }
                    val overLimitShare = if (speedLimitsEnabled && summary.limitKnownMeters >= 1000.0) {
                        (summary.overLimitMeters / summary.limitKnownMeters).coerceIn(0.0, 1.0)
                    } else null
                    val hasRoadRows = showWorkRow || showHomeRow || jamSeconds != null || overLimitShare != null || carLogEnabled

                    if (hasRoadRows) {
                        item(key = "road_group") {
                            Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                                ItogiSectionHeader(if (uz) "Yoʻl" else "Дорога")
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
                                            iconTone = IconTone.NEUTRAL,
                                            trailingValue = RadarFormatting.duration(durSec, langCode),
                                            trailingValueBold = true,
                                            showChevron = true,
                                            onClick = { onOpenCommuteDetail(true) },
                                        )
                                        hasPrev = true
                                    }
                                    if (showHomeRow) {
                                        if (hasPrev) RowDivider(insetStart = RowMetrics.dividerLeading)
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
                                            iconTone = IconTone.NEUTRAL,
                                            trailingValue = RadarFormatting.duration(durSec, langCode),
                                            trailingValueBold = true,
                                            showChevron = true,
                                            onClick = { onOpenCommuteDetail(false) },
                                        )
                                        hasPrev = true
                                    }
                                    if (jamSeconds != null) {
                                        if (hasPrev) RowDivider(insetStart = RowMetrics.dividerLeading)
                                        RowItem(
                                            title = if (uz) "Tirbandlikda" else "В пробках",
                                            icon = "clock",
                                            iconTone = IconTone.NEUTRAL,
                                            trailingValue = RadarFormatting.duration(jamSeconds, langCode),
                                            trailingValueBold = true,
                                            showChevron = true,
                                            onClick = { onOpenRoadHabit(true) },
                                        )
                                        hasPrev = true
                                    }
                                    if (overLimitShare != null) {
                                        if (hasPrev) RowDivider(insetStart = RowMetrics.dividerLeading)
                                        RowItem(
                                            title = if (uz) "Kamerasiz tezlik" else "Скорость вне камер",
                                            subtitle = if (summary.overLimitMeters < 1.0) {
                                                null
                                            } else {
                                                if (uz) "cheklovdan 10+ km/s yuqori" else "выше лимита на 10+ км/ч"
                                            },
                                            icon = "gauge",
                                            iconTone = IconTone.NEUTRAL,
                                            trailingValue = "${formatPercentShare(overLimitShare, uz)} ${if (uz) "yoʻl" else "пути"}",
                                            trailingValueBold = true,
                                            showChevron = true,
                                            onClick = { onOpenRoadHabit(false) },
                                        )
                                        hasPrev = true
                                    }
                                    if (carLogEnabled) {
                                        if (hasPrev) RowDivider(insetStart = RowMetrics.dividerLeading)
                                        RowItem(
                                            title = if (uz) "Yonilgʻi jurnali" else "Журнал заправок",
                                            subtitle = if (uz) "Quyish va quvvatlashlar" else "Заправки и зарядки",
                                            icon = "fuel",
                                            iconTone = IconTone.NEUTRAL,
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
                                showsAllLink = periodTrips.size > recentPeriodTrips.size,
                                totalCount = periodTrips.size,
                                showClockOnly = false,
                                langCode = langCode,
                                zone = zone,
                                onOpenTrip = onOpenTrip,
                                onOpenAll = onOpenTripsList,
                            )
                        }
                    }

                    // ==================== 6. Все разделы (Смены и отметки радаров) ====================
                    item(key = "all_sections") {
                        Box(modifier = Modifier.padding(top = RadarSpace.gap)) {
                            RowGroup {
                                RowItem(
                                    title = if (uz) "Barcha boʻlimlar" else "Все разделы",
                                    icon = "ellipsis",
                                    iconTone = IconTone.NEUTRAL,
                                    showChevron = true,
                                    onClick = onOpenAllSections,
                                )
                            }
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
    onOpenMap: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val zone = remember { ZoneId.systemDefault() }

    val activeSummary = selectedDaySummary ?: summary
    val shownMeters = activeSummary.distance
    val shownMoving = activeSummary.movingDuration
    val shownTrips = activeSummary.trips
    val shownVerdict = remember(activeSummary) { CameraVerdict.of(activeSummary) }
    val (numText, unitText) = RadarFormatting.distanceParts(shownMeters, langCode)

    val hasMapContent = periodTrips.any { it.hasTrack || it.passed.isNotEmpty() }
    val passesCount = activeSummary.cameras

    StatCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.cornerPanel,
        contentPadding = PaddingValues(RadarSpace.edge),
    ) {
        // Заголовок «Пробег» (15sp Regular textSecondary) + капсульный чип выбранного дня
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 28.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
        ) {
            Text(
                text = if (uz) "Probeg" else "Пробег",
                style = RadarTypography.body,
                color = colors.textSecondary,
                modifier = Modifier.weight(1f),
            )
            if (selectedDayEpochSec != null) {
                ChoiceChip(
                    label = formatShortWeekdayDate(selectedDayEpochSec, langCode, zone),
                    selected = true,
                    onClick = onClearDay,
                    icon = "xmark",
                )
            }
        }

        Spacer(Modifier.height(RadarSpace.tight))

        // Число-герой 46sp Bold + единица 15sp SemiBold textSecondary
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
        ) {
            Text(
                text = numText,
                style = RadarTypography.alertHero,
                color = if (selectedDayEpochSec == null) colors.textPrimary else colors.accent,
                modifier = Modifier.alignByBaseline(),
            )
            Text(
                text = unitText,
                style = RadarTypography.bodyMedium,
                color = colors.textSecondary,
                modifier = Modifier.alignByBaseline(),
            )
        }

        Spacer(Modifier.height(RadarSpace.tight))

        // «3 ч 10 мин за рулём · 9 поездок» (15sp Regular textSecondary, movingDuration)
        Text(
            text = "${RadarFormatting.duration(shownMoving, langCode)} ${if (uz) "rulda" else "за рулём"} · ${formatTripsCount(shownTrips, uz)}",
            style = RadarTypography.body,
            color = colors.textSecondary,
        )

        // Единый 1-строчный вердикт у камер с глифом
        if (shownVerdict != null) {
            Spacer(Modifier.height(RadarSpace.gap))
            ItogiVerdictLine(verdict = shownVerdict, uz = uz)
        }

        if (selectedDayEpochSec != null) {
            Spacer(Modifier.height(RadarSpace.tight))
            val totalStr = RadarFormatting.distance(summary.distance, langCode)
            Text(
                text = if (period == StatsPeriod.MONTH) {
                    if (uz) "oylik $totalStr dan" else "из $totalStr за месяц"
                } else {
                    if (uz) "haftalik $totalStr dan" else "из $totalStr за неделю"
                },
                style = RadarTypography.body,
                color = colors.textSecondary,
            )
        }

        // График столбцов ВНУТРИ той же карточки
        if (bars.isNotEmpty()) {
            Spacer(Modifier.height(if (bars.any { it.km > 0.0 }) RadarSpace.edge else RadarSpace.inset))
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
            Spacer(Modifier.height(RadarSpace.inset))
            HorizontalDivider(thickness = 1.dp, color = colors.stroke)
            val thumbShape = RoundedCornerShape(RadarRadius.cornerInner)
            val mapTripsToDraw = if (selectedDayEpochSec != null && selectedDayTrips.isNotEmpty()) {
                selectedDayTrips
            } else {
                periodTrips
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClick = onOpenMap)
                    .padding(top = RadarSpace.inset),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(thumbShape)
                        .background(colors.quietFill)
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
                        IconTile(icon = "map", tone = IconTone.NEUTRAL, size = 36.dp)
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                ) {
                    Text(
                        text = if (uz) "Oʻtishlar xaritasi" else "Карта проездов",
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                    )
                    if (passesCount == 0) {
                        Text(
                            text = if (uz) "Yoʻlda kameralar boʻlmagan" else "Камер по пути не было",
                            style = RadarTypography.body,
                            color = colors.textSecondary,
                        )
                    }
                }
                RadarUiIcon(name = "chevronRight", tint = colors.textTertiary, size = 13.dp, strokeScale = 1.2f)
            }
        }
    }
}

// ==================== График столбцов (`ItogiBarsChart`) ====================

/**
 * Столбчатый график 1:1 с Stage 5 `ItogiBarsChart.swift`:
 * - графитовые столбцы (`colors.chart.bar` / `barMuted`), синий (`colors.accent`) ТОЛЬКО у выбранного дня;
 * - радиус столбиков недели — `RadarRadius.cornerSmall` (`8.dp`), пустой прошедший день — «—»;
 * - БЕЗ пунктира среднего, БЕЗ линии максимума, БЕЗ легенды с нулями;
 * - красная точка (`5.dp`) при `overPasses > 0`, полое красное кольцо (`6.dp`) при `edgePasses > 0`.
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

    val maxMeters = remember(preparedBars) {
        (preparedBars.maxOfOrNull { if (it.isFuture) 0.0 else it.km } ?: 0.0) * 1000.0
    }
    val isEmptyChart = maxMeters <= 0.0
    val peakKm = remember(preparedBars) { max(0.1, preparedBars.maxOfOrNull { it.km } ?: 0.1) }

    val selectedDate = remember(selectedDayEpochSec, zone) {
        selectedDayEpochSec?.let { CalendarBounds.localDate(it, zone) }
    }
    val selectedBarIndex = remember(preparedBars, selectedDate) {
        if (selectedDate == null) -1 else preparedBars.indexOfFirst { it.date == selectedDate }
    }

    val anySelected = selectedDayEpochSec != null
    val latestSelectedDate by rememberUpdatedState(selectedDate)
    val latestOnSelectBar by rememberUpdatedState(onSelectBar)

    val valueTextPx = with(density) { 12.sp.toPx() }
    val xAxisTextPx = with(density) { 12.sp.toPx() }
    val ringStrokeWidthPx = with(density) { 1.2.dp.toPx() }
    val ringStroke = remember(ringStrokeWidthPx) { Stroke(width = ringStrokeWidthPx) }

    val valuePaintAccent = remember(colors.accent, valueTextPx) {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = androidColorInt(colors.accent)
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

    // Легенда — только тех точек, что реально присутствуют на графике (без нулей и линий!)
    val legendItems = remember(preparedBars, colors, langCode) {
        val hasOver = preparedBars.any { it.overPasses > 0 }
        val hasEdge = preparedBars.any { it.overPasses == 0 && it.edgePasses > 0 }
        buildList {
            if (hasOver) {
                add(
                    ChartLegendItem.Dot(
                        colors.chart.over,
                        if (uz) "kamerada jarimali oshirish" else "штрафуемое превышение у камеры",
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
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
    ) {
        // Поле столбцов: при пустом периоде (0 м по всем дням) — компактная полоса,
        // иначе barMax = 72dp + 20dp зона подписи/точки сверху (+ 20dp ось X для месяца).
        val chartHeight = when {
            isWeek && isEmptyChart -> 32.dp
            !isWeek && isEmptyChart -> 44.dp
            isWeek -> 92.dp
            else -> 112.dp
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(chartHeight)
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
                val xAxisZonePx = if (isWeek) 0f else 20.dp.toPx()
                val barsBottomY = size.height - xAxisZonePx
                val barMaxPx = 72.dp.toPx()
                val count = preparedBars.size
                val slotW = size.width / count.toFloat()
                val gapPx = if (isWeek) RadarSpace.gap.toPx() else 2.dp.toPx()
                val barW = (slotW - gapPx).coerceAtLeast(2.5.dp.toPx())
                val cornerPx = if (isWeek) RadarRadius.cornerSmall.toPx() else 0f
                val minBarHPx = RadarSpace.tight.toPx()
                val markR = 2.5.dp.toPx()
                val ringR = 3.dp.toPx()
                val labelGap = RadarSpace.tight.toPx()
                val dotOffset = 6.dp.toPx()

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
                        if (cornerPx > 0f) {
                            drawRoundRect(
                                color = barColor,
                                topLeft = Offset(left, barTop),
                                size = Size(barW, barH),
                                cornerRadius = CornerRadius(cornerPx, cornerPx),
                            )
                        } else {
                            drawRect(
                                color = barColor,
                                topLeft = Offset(left, barTop),
                                size = Size(barW, barH),
                            )
                        }

                        if (isSelected) {
                            val label = bar.kmLabel
                            val halfTextW = valuePaintAccent.measureText(label) * 0.5f
                            val textY = (barTop - labelGap).coerceAtLeast(valueTextPx)
                            val clampedX = cx.coerceIn(halfTextW, (size.width - halfTextW).coerceAtLeast(halfTextW))
                            drawContext.canvas.nativeCanvas.drawText(label, clampedX, textY, valuePaintAccent)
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
                            barsBottomY - RadarSpace.tight.toPx(),
                            valuePaintTertiary,
                        )
                    }
                }

                // Ось X для месяца: числа с шагом 7
                if (!isWeek) {
                    val labelY = barsBottomY + RadarSpace.tight.toPx() + xAxisTextPx * 0.85f
                    val minGapPx = RadarSpace.gap.toPx()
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
                }
            }
        }

        // Ось X для недели (7 коротких названий дней недели)
        if (isWeek) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
            ) {
                preparedBars.forEachIndexed { idx, bar ->
                    val chosen = idx == selectedBarIndex
                    Text(
                        text = bar.weekdayLabel,
                        style = if (bar.isToday || chosen) RadarTypography.captionBold else RadarTypography.captionSemibold,
                        color = when {
                            chosen -> colors.accent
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

        // Условная компактная легенда (только по реально присутствующим точкам)
        if (legendItems.isNotEmpty()) {
            ChartLegendRow(
                items = legendItems,
                modifier = Modifier.padding(top = RadarSpace.tight),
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
    val topOverLoc = summary.topOverLocation?.takeIf { it.isNotBlank() && summary.topOverCount > 0 }
    val topOverPass = remember(topOverLoc, allPasses) {
        if (topOverLoc == null) null else allPasses.firstOrNull { it.location == topOverLoc && it.verdict == PassVerdict.OVER }
    }

    val judged = summary.cleanPasses + summary.overPasses
    val inLimit = (judged - summary.overPasses).coerceAtLeast(0)
    val ratingVal = summary.rating
    val ratingTitle = if (period == StatsPeriod.MONTH) {
        if (uz) "Oy reytingi" else "Рейтинг месяца"
    } else {
        if (uz) "Hafta reytingi" else "Рейтинг недели"
    }

    Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
        ItogiSectionHeader(if (uz) "Qanday haydadingiz" else "Как ездили")
        RowGroup {
            var hasPrev = false

            // 1. Число проездов — ЗДЕСЬ И ТОЛЬКО ЗДЕСЬ («37 из 38 в лимите»), монета камеры
            if (judged > 0) {
                RowItem(
                    title = if (uz) "Kameralarda limit ichida" else "У камер в лимите",
                    icon = "camera",
                    iconTone = IconTone.RED,
                    trailingValue = if (uz) "$inLimit / $judged" else "$inLimit из $judged",
                    trailingValueBold = true,
                    showChevron = false,
                )
                hasPrev = true
            }

            // 2. Блок балла: целое число цветом ступени + слово уровня («86 · хорошо»)
            if (hasPrev) RowDivider(insetStart = RowMetrics.dividerLeading)
            if (ratingVal != null) {
                RowItem(
                    title = ratingTitle,
                    icon = "gauge",
                    iconTone = IconTone.NEUTRAL,
                    trailingContent = { ScoreWord(score = ratingVal, uz = uz) },
                    showChevron = true,
                    onClick = onOpenRating,
                )
            } else {
                RowItem(
                    title = ratingTitle,
                    subtitle = if (uz) "bir nechta safardan keyin paydo boʻladi" else "появится после нескольких поездок",
                    icon = "gauge",
                    iconTone = IconTone.NEUTRAL,
                    trailingValue = "—",
                    trailingValueColor = colors.textTertiary,
                    showChevron = false,
                )
            }

            // 3. Предупреждения (без повторения числа проездов)
            if (allPasses.isNotEmpty()) {
                RowDivider(insetStart = RowMetrics.dividerLeading)
                RowItem(
                    title = if (uz) "Ogohlantirishlar" else "Предупреждения",
                    icon = "bell",
                    iconTone = IconTone.NEUTRAL,
                    trailingValue = if (silentPasses.isNotEmpty()) {
                        if (uz) "ogohlantirishsiz: ${silentPasses.size}" else "без предупреждения: ${silentPasses.size}"
                    } else {
                        if (uz) "hammasi haqida oldindan" else "обо всех заранее"
                    },
                    trailingValueColor = if (silentPasses.isNotEmpty()) colors.textPrimary else colors.textSecondary,
                    showChevron = false,
                )
            }

            // 4. Совет у проблемной камеры (нейтральная плитка, без повтора числа проездов)
            if (topOverLoc != null) {
                RowDivider(insetStart = RowMetrics.dividerLeading)
                val shortLoc = topOverLoc.substringBefore(",").take(36)
                val topLimit = topOverPass?.limitKmh
                val insightTitle = if (topLimit != null) {
                    if (uz) "«$shortLoc» da $topLimit saqlang" else "Держите $topLimit у «$shortLoc»"
                } else {
                    if (uz) "«$shortLoc» da sekinlashing" else "Сбавьте у «$shortLoc»"
                }
                RowItem(
                    title = insightTitle,
                    icon = "lightbulb",
                    iconTone = IconTone.NEUTRAL,
                    showChevron = true,
                    onClick = { onOpenPassCameraOnMap(topOverPass?.id) },
                )
            }

            // 5. Цель недели (только на текущей неделе, статус словом справа)
            if (isCurrentWeek) {
                RowDivider(insetStart = RowMetrics.dividerLeading)
                val (goalCaption, goalStatus) = when {
                    summary.cameras == 0 -> {
                        (if (uz) "Bu haftada kameralardan hali oʻtilmadi" else "На этой неделе у камер ещё не проезжали") to null
                    }
                    summary.overPasses > 0 -> null to (if (uz) "buzildi" else "сорвана")
                    else -> null to (if (uz) "hozircha saqlanmoqda" else "пока держится")
                }
                RowItem(
                    title = if (uz) "Maqsad: oshirishsiz hafta" else "Цель: неделя без превышений",
                    subtitle = goalCaption,
                    icon = "target",
                    iconTone = IconTone.NEUTRAL,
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
    val uz = RadarFormatting.isUzbek(langCode)
    val over = summary.overPasses

    if (over > 0 && summary.fineRisk > 0.0) {
        val verbRu = if (abs(over) % 10 == 1 && abs(over) % 100 != 11) "Может прийти" else "Могут прийти"
        RowItem(
            title = if (uz) "$over ta jarima kelishi mumkin" else "$verbRu ${finesWordRu(over)}",
            subtitle = "≈\u00A0${RadarFormatting.money(summary.fineRisk, langCode)}",
            icon = "doc",
            iconTone = RadarTheme.attentionTone,
            showChevron = true,
            onClick = onClick,
        )
    } else {
        RowItem(
            title = if (over > 0) {
                if (uz) "Davr jarimalari belgilangan" else "Штрафы периода отмечены"
            } else {
                if (uz) "Jarima yoʻq" else "Штрафов нет"
            },
            icon = "doc",
            iconTone = IconTone.NEUTRAL,
            showChevron = true,
            onClick = onClick,
        )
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

    Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
        ItogiSectionHeader(title)
        RowGroup {
            trips.forEachIndexed { idx, trip ->
                if (idx > 0) {
                    RowDivider(insetStart = RowMetrics.horizontal)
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
            if (showsAllLink && totalCount > trips.size) {
                RowDivider(insetStart = 0.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = RadarRadius.controlSize)
                        .clickable(role = Role.Button, onClick = onOpenAll)
                        .padding(horizontal = RowMetrics.horizontal, vertical = RowMetrics.vertical),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = pluralTripsAll(totalCount, uz),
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
 * Строка поездки 1:1 с Stage 5 `TripListRow` (`TripHistorySection.swift`):
 * единые метрики `RowMetrics` (`16×12`), заголовок `15sp SemiBold`,
 * факты одной строкой (`15sp Regular textSecondary`, `movingDuration`),
 * справа — единственное целое число балла цветом ступени (без тройных бейджей и без подписи «балл»).
 */
@Composable
internal fun TripListRow(
    trip: TripRecord,
    title: String,
    langCode: String,
    onClick: () -> Unit,
    finishTag: String? = null,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val scoreInt = trip.score?.roundToInt()

    val fullTitle = if (!finishTag.isNullOrBlank()) "$title · $finishTag" else title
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
            .defaultMinSize(minHeight = RadarRadius.controlSize)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = RowMetrics.horizontal, vertical = RowMetrics.vertical),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
        ) {
            Text(
                text = fullTitle,
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = factsLine,
                style = RadarTypography.body,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (scoreInt != null) {
            Text(
                text = scoreInt.toString(),
                style = RadarTypography.bodyBoldNumeral,
                color = colors.scoreColor(scoreInt),
                maxLines = 1,
            )
        }
        RadarUiIcon(name = "chevronRight", tint = colors.textTertiary, size = 13.dp, strokeScale = 1.2f)
    }
}

// ==================== Полный список поездок окна (`TripsListPage`) ====================

@Composable
private fun TripsListPage(
    periodTitle: String,
    summary: PeriodSummary,
    trips: List<TripRecord>,
    dismissedMergeId: Double?,
    langCode: String,
    onBack: () -> Unit,
    onClose: () -> Unit,
    onOpenTrip: (TripRecord) -> Unit,
    onMergeTrips: (older: TripRecord, newer: TripRecord) -> Unit,
    onDismissMerge: (Double) -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val zone = remember { ZoneId.systemDefault() }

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
            SheetHeader(
                title = if (uz) "Safarlar" else "Поездки",
                subtitle = "$periodTitle · ${formatTripsCount(summary.trips, uz)} · ${RadarFormatting.distance(summary.distance, langCode)}",
                onBack = onBack,
                onClose = onClose,
                doneLabel = if (uz) "Tayyor" else "Готово",
                contentPadding = PaddingValues(
                    start = RadarSpace.edge,
                    end = RadarSpace.edge,
                    top = RadarSpace.edge,
                    bottom = RadarSpace.inset,
                ),
            )
            HorizontalDivider(thickness = 1.dp, color = colors.stroke)
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(RadarSpace.edge),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.edge),
        ) {
            if (mergePair != null) {
                val (older, newer) = mergePair
                val gapSec = max(0.0, newer.startedAtEpochSec - older.endedAtEpochSec)
                item(key = "merge_card") {
                    StatCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = RadarRadius.cornerPanel,
                        contentPadding = PaddingValues(RadarSpace.edge),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                        ) {
                            IconBadge(
                                icon = "routeOverview",
                                size = RowMetrics.badge,
                                tone = IconTone.NEUTRAL,
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                            ) {
                                Text(
                                    text = if (uz) "Bu bitta safarga oʻxshaydi" else "Похоже, это одна поездка",
                                    style = RadarTypography.bodyMedium,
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
                        Spacer(Modifier.height(RadarSpace.inset))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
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
                item(key = "day_group_$date") {
                    Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                        ItogiSectionHeader(formatDayGroupHeader(date, langCode, zone))
                        RowGroup {
                            recs.forEachIndexed { idx, rec ->
                                if (idx > 0) RowDivider(insetStart = RowMetrics.horizontal)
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
    onClose: () -> Unit,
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
            SheetHeader(
                title = if (uz) "Safarlar" else "Поездки",
                onBack = onBack,
                onClose = onClose,
                doneLabel = if (uz) "Tayyor" else "Готово",
                contentPadding = PaddingValues(
                    start = RadarSpace.edge,
                    end = RadarSpace.edge,
                    top = RadarSpace.edge,
                    bottom = RadarSpace.inset,
                ),
            )
            HorizontalDivider(thickness = 1.dp, color = colors.stroke)
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(RadarSpace.edge),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.edge),
        ) {
            if (history.isEmpty()) {
                item(key = "archive_empty") {
                    EmptyState(
                        icon = "car",
                        iconTone = IconTone.NEUTRAL,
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
                    RadarSegmentedControl(
                        options = listOf(
                            if (uz) "Barchasi" else "Все",
                            if (uz) "Oshirish bilan" else "С превышениями",
                        ),
                        selectedIndex = if (onlyFined) 1 else 0,
                        onSelect = { onlyFined = it == 1 },
                    )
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
                            modifier = Modifier.padding(top = RadarSpace.gap, start = RadarSpace.tight),
                        )
                    }
                }

                byMonth.forEach { (ym, recs) ->
                    val monthTitle = ym.atDay(1)
                        .format(DateTimeFormatter.ofPattern("LLLL yyyy", RadarFormatting.decimalLocale(langCode)))
                        .replaceFirstChar { it.uppercaseChar() }
                    val dist = monthMeters[ym] ?: 0.0
                    item(key = "am_group_$ym") {
                        Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = RadarSpace.gap),
                                verticalAlignment = Alignment.Bottom,
                            ) {
                                Text(
                                    text = monthTitle,
                                    style = RadarTypography.headline,
                                    color = colors.textPrimary,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = RadarFormatting.distance(dist, langCode),
                                    style = RadarTypography.body,
                                    color = colors.textSecondary,
                                )
                            }
                            RowGroup {
                                recs.forEachIndexed { idx, rec ->
                                    if (idx > 0) RowDivider(insetStart = RowMetrics.horizontal)
                                    val endCoord = rec.endCoordinate
                                    val finishTag = when {
                                        endCoord != null && home != null &&
                                            GeoMath.fastDistance(endCoord.lat, endCoord.lon, home.lat, home.lon) <= AppConfig.COMMUTE_PLACE_RADIUS_METERS ->
                                            if (uz) "Uy" else "Дом"
                                        endCoord != null && work != null &&
                                            GeoMath.fastDistance(endCoord.lat, endCoord.lon, work.lat, work.lon) <= AppConfig.COMMUTE_PLACE_RADIUS_METERS ->
                                            if (uz) "Ish" else "Работа"
                                        else -> null
                                    }
                                    TripListRow(
                                        trip = rec,
                                        title = RadarFormatting.fullDateTime(rec.startedAtEpochSec, langCode, zone),
                                        langCode = langCode,
                                        finishTag = finishTag,
                                        onClick = { onOpenTrip(rec) },
                                    )
                                }
                            }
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
                            style = RadarTypography.captionSemibold,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(horizontal = RadarSpace.tight),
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
            cornerRadius = RadarRadius.cornerPanel,
            contentPadding = PaddingValues(RadarSpace.section),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(RadarSpace.inset),
            ) {
                IconBadge(
                    icon = badge.icon,
                    size = 56.dp,
                    tone = IconTone.NEUTRAL,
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
                        height = 4.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = RadarSpace.edge),
                    )
                    Text(
                        text = "${badge.subtitle} · ${(badge.progress * 100f).roundToInt()}\u00A0%",
                        style = RadarTypography.bodyMedium,
                        color = colors.textSecondary,
                    )
                }
                Spacer(Modifier.height(RadarSpace.tight))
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
    period: StatsPeriod,
    summary: PeriodSummary,
    trips: List<TripRecord>,
    langCode: String,
    onBack: () -> Unit,
    onClose: () -> Unit,
    onOpenTrip: (TripRecord) -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val zone = remember { ZoneId.systemDefault() }
    val sortedByLowestScore = remember(trips) { trips.sortedBy { it.score ?: 101.0 } }
    val ratingVal = summary.rating
    val deltaVal = summary.ratingDelta
    val judged = summary.cleanPasses + summary.overPasses
    val cleanPct = if (judged > 0) ((summary.cleanPasses.toDouble() / judged.toDouble()) * 100.0).roundToInt() else null

    // Единственный блок «А что если» — только здесь, в разборе рейтинга
    val whatIfTip = remember(ratingVal, summary.topOverLocation, trips, period, langCode) {
        val current = ratingVal ?: return@remember null
        if (current >= 95) return@remember null
        val topLoc = summary.topOverLocation?.takeIf { it.isNotBlank() } ?: return@remember null
        val allPasses = trips.flatMap { it.passed }
        val limitAtTop = allPasses.firstOrNull { it.location == topLoc }?.limitKmh
        val estimatedGain = allPasses
            .filter { it.location == topLoc }
            .sumOf { passPenaltyPoints(it) }
            .let { pts ->
                if (trips.isEmpty()) 0 else max(1, (pts.toDouble() / max(1, trips.size)).roundToInt())
            }
        val hypothetical = (current + estimatedGain).coerceAtMost(100)
        if (hypothetical <= current) return@remember null
        val shortLoc = topLoc.substringBefore(",").take(32)
        val title = if (limitAtTop != null) {
            if (uz) "$shortLoc — $limitAtTop dan oshirmaslik" else "$shortLoc — не выше $limitAtTop"
        } else {
            if (uz) "$shortLoc — limit ichida" else "$shortLoc — в лимите"
        }
        val caption = if (period == StatsPeriod.MONTH) {
            if (uz) "butun oy shunday boʻlsa — reyting $hypothetical boʻlardi" else "будь так весь месяц — рейтинг был бы $hypothetical"
        } else {
            if (uz) "butun hafta shunday boʻlsa — reyting $hypothetical boʻlardi" else "будь так всю неделю — рейтинг был бы $hypothetical"
        }
        title to caption
    }

    var showMethod by remember { mutableStateOf(false) }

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
            SheetHeader(
                title = if (uz) "Reyting tahlili" else "Разбор рейтинга",
                subtitle = periodTitle,
                onBack = onBack,
                onClose = onClose,
                doneLabel = if (uz) "Tayyor" else "Готово",
                contentPadding = PaddingValues(
                    start = RadarSpace.edge,
                    end = RadarSpace.edge,
                    top = RadarSpace.edge,
                    bottom = RadarSpace.inset,
                ),
            )
            HorizontalDivider(thickness = 1.dp, color = colors.stroke)
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(RadarSpace.edge),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.edge),
        ) {
            // Кольцо рейтинга — ТОЛЬКО здесь (и на карточке для шеринга)
            item(key = "rating_hero") {
                StatCard(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = RadarRadius.cornerPanel,
                    contentPadding = PaddingValues(RadarSpace.edge),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.edge),
                    ) {
                        if (ratingVal != null) {
                            RatingRing(score = ratingVal, size = 76.dp, strokeWidth = 6.dp)
                        } else {
                            IconBadge(
                                icon = "gauge",
                                size = 76.dp,
                                tone = IconTone.NEUTRAL,
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                        ) {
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
                                    style = RadarTypography.body,
                                    color = if (deltaVal > 0) colors.success else colors.danger,
                                )
                            }
                            if (cleanPct != null) {
                                Text(
                                    text = if (uz) {
                                        "Kameralarda limit ichida: $cleanPct\u00A0%"
                                    } else {
                                        "У камер в лимите: $cleanPct\u00A0%"
                                    },
                                    style = RadarTypography.body,
                                    color = colors.textSecondary,
                                )
                            }
                        }
                    }
                }
            }

            // Единственный блок «А что если» («Как вернуть баллы»)
            if (whatIfTip != null) {
                item(key = "what_if") {
                    Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                        ItogiSectionHeader(if (uz) "Ballarni qanday qaytarish mumkin" else "Как вернуть баллы")
                        RowGroup {
                            RowItem(
                                title = whatIfTip.first,
                                subtitle = whatIfTip.second,
                                icon = "lightbulb",
                                iconTone = IconTone.NEUTRAL,
                                showChevron = false,
                            )
                        }
                    }
                }
            }

            // Поездки по вкладу (одна запись целого балла)
            if (sortedByLowestScore.isNotEmpty()) {
                item(key = "trips_by_score") {
                    Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                        ItogiSectionHeader(
                            if (uz) "Qaysi safarlar pastga tortdi" else "Какие поездки потянули вниз",
                        )
                        RowGroup {
                            sortedByLowestScore.forEachIndexed { idx, trip ->
                                if (idx > 0) RowDivider(insetStart = RowMetrics.horizontal)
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

            // Единственный блок «Как считаем» на весь раздел «Итоги»
            item(key = "how_we_count") {
                RowGroup {
                    RowItem(
                        title = if (uz) "Qanday hisoblaymiz" else "Как считаем",
                        icon = "questionCircle",
                        iconTone = IconTone.NEUTRAL,
                        showChevron = true,
                        onClick = { showMethod = !showMethod },
                    )
                    if (showMethod) {
                        RowDivider(insetStart = RowMetrics.horizontal)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
                            verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                        ) {
                            Text(
                                text = if (uz) {
                                    "Har bir safar 100 balldan boshlanadi. Kameralarda cheklovdan oshish va keskin tezlashish-tormozlanish uchun ball yechiladi. Davr reytingi safarlar masofasiga mutanosib hisoblanadi."
                                } else {
                                    "Каждая поездка начинается со 100 баллов. Баллы снимаются за превышение у камер и резкие разгоны или торможения. Рейтинг периода взвешен по километражу: длинные поездки весят больше."
                                },
                                style = RadarTypography.body,
                                color = colors.textSecondary,
                            )
                            Text(
                                text = if (uz) {
                                    "90–100 · aʼlo · 75–89 · yaxshi · 60–74 · oʻrtacha · 60 dan past · xavfli"
                                } else {
                                    "90–100 · отлично · 75–89 · хорошо · 60–74 · средне · ниже 60 · рискованно"
                                },
                                style = RadarTypography.captionSemibold,
                                color = colors.textTertiary,
                            )
                        }
                    }
                }
            }
        }
    }
}

// ==================== «Все разделы» (Смены и отметки радаров) ====================

@Composable
private fun AllSectionsPage(
    workTripsCount: Int,
    langCode: String,
    onBack: () -> Unit,
    onClose: () -> Unit,
    onOpenShifts: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)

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
            SheetHeader(
                title = if (uz) "Barcha boʻlimlar" else "Все разделы",
                onBack = onBack,
                onClose = onClose,
                doneLabel = if (uz) "Tayyor" else "Готово",
                contentPadding = PaddingValues(
                    start = RadarSpace.edge,
                    end = RadarSpace.edge,
                    top = RadarSpace.edge,
                    bottom = RadarSpace.inset,
                ),
            )
            HorizontalDivider(thickness = 1.dp, color = colors.stroke)
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(RadarSpace.edge),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.edge),
        ) {
            item(key = "sections_group") {
                RowGroup {
                    RowItem(
                        title = if (uz) "Smenalar" else "Смены",
                        subtitle = if (workTripsCount == 0) {
                            if (uz) "Ish rejimida safarlar hali yoʻq" else "Поездок в режиме работы пока нет"
                        } else null,
                        icon = "clock",
                        iconTone = IconTone.NEUTRAL,
                        trailingValue = if (workTripsCount > 0) workTripsCount.toString() else null,
                        trailingValueBold = true,
                        showChevron = true,
                        onClick = onOpenShifts,
                    )
                    RowDivider(insetStart = RowMetrics.dividerLeading)
                    RowItem(
                        title = if (uz) "Radar belgilaringiz" else "Ваши отметки радаров",
                        subtitle = if (uz) {
                            "Xaritadan yuborilgan koʻchma radarlar shu yerda koʻrinadi"
                        } else {
                            "Отметки треног и мобильных радаров за 30 дней"
                        },
                        icon = "reportTriangle",
                        iconTone = IconTone.NEUTRAL,
                        showChevron = false,
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkShiftsPage(
    workTrips: List<TripRecord>,
    langCode: String,
    onBack: () -> Unit,
    onClose: () -> Unit,
    onOpenTrip: (TripRecord) -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val zone = remember { ZoneId.systemDefault() }

    val byDay = remember(workTrips, zone) {
        workTrips.groupBy { CalendarBounds.localDate(it.startedAtEpochSec, zone) }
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
            SheetHeader(
                title = if (uz) "Smenalar" else "Смены",
                onBack = onBack,
                onClose = onClose,
                doneLabel = if (uz) "Tayyor" else "Готово",
                contentPadding = PaddingValues(
                    start = RadarSpace.edge,
                    end = RadarSpace.edge,
                    top = RadarSpace.edge,
                    bottom = RadarSpace.inset,
                ),
            )
            HorizontalDivider(thickness = 1.dp, color = colors.stroke)
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(RadarSpace.edge),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.edge),
        ) {
            if (byDay.isEmpty()) {
                item(key = "shifts_empty") {
                    EmptyState(
                        icon = "clock",
                        iconTone = IconTone.NEUTRAL,
                        title = if (uz) "Smenalar hali yoʻq" else "Смен пока нет",
                        message = if (uz) {
                            "Ish rejimi yoqilganda kunlik smenalar shu yerda yigʻiladi."
                        } else {
                            "Когда включён режим работы, поездки за смену собираются здесь по дням."
                        },
                    )
                }
            } else {
                byDay.forEach { (date, recs) ->
                    val dist = recs.sumOf { it.distanceMeters }
                    val mov = recs.sumOf { it.movingDuration }
                    item(key = "shift_$date") {
                        Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = RadarSpace.gap),
                                verticalAlignment = Alignment.Bottom,
                            ) {
                                Text(
                                    text = formatDayGroupHeader(date, langCode, zone),
                                    style = RadarTypography.headline,
                                    color = colors.textPrimary,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "${RadarFormatting.distance(dist, langCode)} · ${RadarFormatting.duration(mov, langCode)}",
                                    style = RadarTypography.body,
                                    color = colors.textSecondary,
                                )
                            }
                            RowGroup {
                                recs.forEachIndexed { idx, rec ->
                                    if (idx > 0) RowDivider(insetStart = RowMetrics.horizontal)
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
    onClose: () -> Unit,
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
            SheetHeader(
                title = title,
                onBack = onBack,
                onClose = onClose,
                doneLabel = if (uz) "Tayyor" else "Готово",
                contentPadding = PaddingValues(
                    start = RadarSpace.edge,
                    end = RadarSpace.edge,
                    top = RadarSpace.edge,
                    bottom = RadarSpace.inset,
                ),
            )
            HorizontalDivider(thickness = 1.dp, color = colors.stroke)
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

            // Плавающая панель поверх карты — MapSurface (`cornerPanel = 20.dp`, `1dp edgeOverMap`, без тени)
            MapSurface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(RadarSpace.edge),
            ) {
                val overCount = allPasses.count { it.verdict == PassVerdict.OVER }
                val judgedCount = allPasses.count { it.verdict != PassVerdict.UNKNOWN }
                val mapVerdict = CameraVerdict.of(judged = judgedCount, over = overCount)
                if (focusPass != null) {
                    Text(
                        text = "${focusPass.location.ifBlank { RadarFormatting.cameraTypeTitle(focusPass.kind, langCode) }} · ${focusPass.speedKmh.roundToInt()} ${RadarFormatting.speedUnit(langCode)}",
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                    )
                } else if (mapVerdict != null) {
                    ItogiVerdictLine(verdict = mapVerdict, uz = uz)
                } else {
                    Text(
                        text = if (uz) "Yoʻlda kameralar boʻlmagan" else "Камер по пути не было",
                        style = RadarTypography.bodyMedium,
                        color = colors.textSecondary,
                    )
                }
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

internal fun pluralTrips(count: Int, uz: Boolean): String {
    if (uz) return "$count\u00A0safar"
    val n = abs(count)
    val mod100 = n % 100
    val mod10 = n % 10
    val word = when {
        mod100 in 11..14 -> "поездок"
        mod10 == 1 -> "поездка"
        mod10 in 2..4 -> "поездки"
        else -> "поездок"
    }
    return "$count\u00A0$word"
}

internal fun pluralTripsAll(count: Int, uz: Boolean): String {
    if (uz) return "Barcha $count ta safar"
    val n = abs(count)
    val mod100 = n % 100
    val mod10 = n % 10
    val word = when {
        mod100 in 11..14 -> "поездок"
        mod10 == 1 -> "поездку"
        mod10 in 2..4 -> "поездки"
        else -> "поездок"
    }
    return "Все $count\u00A0$word"
}

internal fun pluralTripsDativeRu(count: Int): String {
    val n = abs(count)
    val word = if (n % 10 == 1 && n % 100 != 11) "поездке" else "поездкам"
    return "$count\u00A0$word"
}

internal fun pluralDaysRu(count: Int): String {
    val n = abs(count)
    val mod100 = n % 100
    val mod10 = n % 10
    val word = when {
        mod100 in 11..14 -> "дней"
        mod10 == 1 -> "день"
        mod10 in 2..4 -> "дня"
        else -> "дней"
    }
    return "$count\u00A0$word"
}

internal fun formatTripsCount(count: Int, uz: Boolean): String = pluralTrips(count, uz)

internal fun formatPassesCount(count: Int, uz: Boolean): String {
    if (uz) return "$count\u00A0ta kamera oʻtishi"
    val n = abs(count)
    val mod100 = n % 100
    val mod10 = n % 10
    val word = when {
        mod100 in 11..14 -> "проездов камер"
        mod10 == 1 -> "проезд камеры"
        mod10 in 2..4 -> "проезда камер"
        else -> "проездов камер"
    }
    return "$count\u00A0$word"
}

private fun finesWordRu(count: Int): String {
    val n = abs(count)
    val mod100 = n % 100
    val mod10 = n % 10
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
