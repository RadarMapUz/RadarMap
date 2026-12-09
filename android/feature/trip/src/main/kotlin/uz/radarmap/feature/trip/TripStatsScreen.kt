package uz.radarmap.feature.trip

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.android.play.core.review.ReviewManagerFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.TripStore
import uz.radarmap.data.UserPlacesAndCarStore
import uz.radarmap.designsystem.ChoiceChipPill
import uz.radarmap.designsystem.CircleActionButton
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.MetricTile
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarGlyphIcon
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.SolidPanel
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.CalendarBounds
import uz.radarmap.domain.Camera
import uz.radarmap.domain.CommuteStats
import uz.radarmap.domain.DayBar
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.LifetimeStats
import uz.radarmap.domain.PassVerdict
import uz.radarmap.domain.PassedCamera
import uz.radarmap.domain.PeriodSummary
import uz.radarmap.domain.StatsPeriod
import uz.radarmap.domain.TripHistory
import uz.radarmap.domain.TripMerge
import uz.radarmap.domain.TripRecord
import uz.radarmap.map.RadarMapController
import uz.radarmap.map.RadarMapView
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val REVIEW_PREFS_NAME = "radarmap_review_prompt"
private const val REVIEW_KEY_ASKED_VERSION = "asked_version"
private const val REVIEW_MIN_CLEAN_TRIPS = 3
private const val MERGE_LATE_START_FALLBACK_SEC = 60.0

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

/** Внутренний стек экранов раздела «Итоги». */
sealed interface TripDestination {
    data object Overview : TripDestination
    data class TripDetail(val tripId: Double) : TripDestination
    data class PassDetail(val tripId: Double, val passId: String) : TripDestination
    data object RatingDetail : TripDestination
    data object CommuteDetail : TripDestination
    data object EnergyJournal : TripDestination
    data class PeriodMap(val focusTripId: Double? = null, val focusPassId: String? = null) : TripDestination
}

/**
 * Главный экран раздела «Итоги» (статистика по периодам, график, инсайты, дорога на работу,
 * достижения, список поездок, карта периода, журнал заправок, экспорт и шеринг).
 */
@Composable
fun TripStatsScreen(
    tripStore: TripStore,
    userStore: UserPlacesAndCarStore,
    settings: AppSettings,
    onOpenFines: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val colors = LocalRadarColors.current
    val scope = rememberCoroutineScope()

    val history by tripStore.history.collectAsState()
    val days by tripStore.days.collectAsState()
    val lifetime by tripStore.lifetime.collectAsState()
    val savedPlaces by userStore.places.collectAsState()
    val appState by settings.state.collectAsState()

    val langCode = remember(appState.language) { resolveLanguageCode(appState.language) }
    val uz = RadarFormatting.isUzbek(langCode)
    val zone = ZoneId.systemDefault()

    // Стек внутренней навигации
    val backStack = remember { mutableStateListOf<TripDestination>(TripDestination.Overview) }
    val currentDest = backStack.lastOrNull() ?: TripDestination.Overview
    fun push(dest: TripDestination) {
        backStack.add(dest)
    }
    fun pop() {
        if (backStack.size > 1) backStack.removeAt(backStack.lastIndex) else onClose()
    }

    // Состояние выбранного периода и фильтра по дню
    var period by remember { mutableStateOf(StatsPeriod.WEEK) }
    var anchorEpochSec by remember { mutableDoubleStateOf(System.currentTimeMillis() / 1000.0) }
    var selectedDayEpochSec by remember { mutableStateOf<Double?>(null) }

    // Модальные листы шеринга и экспорта
    var shareSubject by remember { mutableStateOf<ShareCardSubject?>(null) }
    var showExportDialog by remember { mutableStateOf(false) }

    val nowEpochSec = remember(history.size, days.size) { System.currentTimeMillis() / 1000.0 }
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
    val displayedTrips = remember(periodTrips, selectedDayEpochSec) {
        val filterDay = selectedDayEpochSec
        if (filterDay == null) {
            periodTrips
        } else {
            periodTrips.filter { CalendarBounds.isSameDay(it.startedAtEpochSec, filterDay, zone) }
        }
    }
    val chartBars = remember(days, periodTrips, period, interval) {
        if (period == StatsPeriod.DAY) {
            buildHourlyBars(periodTrips, interval.startEpochSec, zone)
        } else {
            TripHistory.dailyBars(days, interval, zone)
        }
    }

    // Дом и Работа (проверяем оба хранилища)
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

    // Мягкий запрос оценки Play Store после серии чистых поездок
    LaunchedEffect(history.size) {
        ReviewPromptHelper.maybeRequestReviewForHistory(context.findActivity(), history)
    }

    when (val dest = currentDest) {
        TripDestination.Overview -> {
            TripOverviewContent(
                period = period,
                anchorEpochSec = anchorEpochSec,
                nowEpochSec = nowEpochSec,
                periodTitle = periodTitle,
                summary = summary,
                chartBars = chartBars,
                selectedDayEpochSec = selectedDayEpochSec,
                displayedTrips = displayedTrips,
                lifetime = lifetime,
                commuteToWork = commuteToWork,
                commuteToHome = commuteToHome,
                hasHomeAndWork = homePoint != null && workPoint != null,
                carLogEnabled = appState.carLogEnabled,
                langCode = langCode,
                onSelectPeriod = { next ->
                    period = next
                    selectedDayEpochSec = null
                },
                onShiftPeriod = { step ->
                    anchorEpochSec = period.shifted(anchorEpochSec, step, zone)
                    selectedDayEpochSec = null
                },
                onToggleDayFilter = { dayEpoch ->
                    if (period != StatsPeriod.DAY) {
                        selectedDayEpochSec = if (selectedDayEpochSec != null && CalendarBounds.isSameDay(selectedDayEpochSec!!, dayEpoch, zone)) {
                            null
                        } else {
                            dayEpoch
                        }
                    }
                },
                onClearDayFilter = { selectedDayEpochSec = null },
                onOpenFines = onOpenFines,
                onOpenRatingDetail = { push(TripDestination.RatingDetail) },
                onOpenCommuteDetail = { push(TripDestination.CommuteDetail) },
                onOpenEnergyJournal = { push(TripDestination.EnergyJournal) },
                onOpenPeriodMap = { push(TripDestination.PeriodMap()) },
                onOpenShare = {
                    val sampleTrack = periodTrips.firstOrNull { it.hasTrack }
                        ?.trackPoints?.map { GeoPoint(it.lat, it.lon) }.orEmpty()
                    shareSubject = ShareCardSubject.Period(
                        periodTitle = periodTitle,
                        summary = summary,
                        sampleTrack = sampleTrack,
                    )
                },
                onOpenExport = { showExportDialog = true },
                onOpenTrip = { trip -> push(TripDestination.TripDetail(trip.id)) },
                onMergeTrips = { older, newer ->
                    scope.launch { tripStore.mergeTrips(older.id, newer.id) }
                },
                onDeleteTrip = { trip ->
                    scope.launch { tripStore.deleteTrip(trip.id) }
                },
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

        TripDestination.CommuteDetail -> {
            CommuteDetailView(
                history = history,
                home = homePoint,
                work = workPoint,
                langCode = langCode,
                onBack = ::pop,
                onOpenTrip = { trip -> push(TripDestination.TripDetail(trip.id)) },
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
                    if (uz) "Davr xaritasi · $periodTitle" else "Карта периода · $periodTitle"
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

@Composable
private fun TripOverviewContent(
    period: StatsPeriod,
    anchorEpochSec: Double,
    nowEpochSec: Double,
    periodTitle: String,
    summary: PeriodSummary,
    chartBars: List<DayBar>,
    selectedDayEpochSec: Double?,
    displayedTrips: List<TripRecord>,
    lifetime: LifetimeStats,
    commuteToWork: CommuteStats.CommuteSummary?,
    commuteToHome: CommuteStats.CommuteSummary?,
    hasHomeAndWork: Boolean,
    carLogEnabled: Boolean,
    langCode: String,
    onSelectPeriod: (StatsPeriod) -> Unit,
    onShiftPeriod: (Int) -> Unit,
    onToggleDayFilter: (Double) -> Unit,
    onClearDayFilter: () -> Unit,
    onOpenFines: () -> Unit,
    onOpenRatingDetail: () -> Unit,
    onOpenCommuteDetail: () -> Unit,
    onOpenEnergyJournal: () -> Unit,
    onOpenPeriodMap: () -> Unit,
    onOpenShare: () -> Unit,
    onOpenExport: () -> Unit,
    onOpenTrip: (TripRecord) -> Unit,
    onMergeTrips: (TripRecord, TripRecord) -> Unit,
    onDeleteTrip: (TripRecord) -> Unit,
    onClose: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val speedUnit = RadarFormatting.speedUnit(langCode)
    val canForward = remember(period, anchorEpochSec, nowEpochSec) {
        period.canGoForward(anchorEpochSec, nowEpochSec)
    }

    var tripPendingDelete by remember { mutableStateOf<TripRecord?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .navigationBarsPadding(),
    ) {
        // Шапка экрана
        Surface(
            color = colors.surface,
            border = BorderStroke(0.5.dp, colors.hairline),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (uz) "Yakunlar" else "Итоги",
                        style = RadarTypography.title,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = periodTitle,
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                    )
                }
                CircleActionButton(
                    onClick = onClose,
                    containerColor = colors.quietFill,
                    size = 48.dp,
                ) {
                    Text("✕", color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Переключатель периода + стрелки назад/вперёд
            item(key = "period_controls") {
                SolidPanel(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PeriodChip(
                            label = if (uz) "Kun" else "День",
                            selected = period == StatsPeriod.DAY,
                            onClick = { onSelectPeriod(StatsPeriod.DAY) },
                            modifier = Modifier.weight(1f),
                        )
                        PeriodChip(
                            label = if (uz) "Hafta" else "Неделя",
                            selected = period == StatsPeriod.WEEK,
                            onClick = { onSelectPeriod(StatsPeriod.WEEK) },
                            modifier = Modifier.weight(1f),
                        )
                        PeriodChip(
                            label = if (uz) "Oy" else "Месяц",
                            selected = period == StatsPeriod.MONTH,
                            onClick = { onSelectPeriod(StatsPeriod.MONTH) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircleActionButton(
                            onClick = { onShiftPeriod(-1) },
                            containerColor = colors.quietFill,
                            size = 48.dp,
                        ) {
                            Text("‹", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = colors.textPrimary)
                        }
                        Text(
                            text = periodTitle,
                            style = RadarTypography.bodyMedium,
                            color = colors.textPrimary,
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 8.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        CircleActionButton(
                            onClick = { if (canForward) onShiftPeriod(1) },
                            containerColor = colors.quietFill,
                            size = 48.dp,
                        ) {
                            Text(
                                text = "›",
                                fontSize = 24.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (canForward) colors.textPrimary else colors.textTertiary.copy(alpha = 0.4f),
                            )
                        }
                    }
                }
            }

            // Быстрые кнопки действий
            item(key = "quick_actions") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        QuickActionButton(
                            label = if (uz) "Davr xaritasi" else "Карта периода",
                            glyph = "flag",
                            onClick = onOpenPeriodMap,
                            modifier = Modifier.weight(1f),
                        )
                        QuickActionButton(
                            label = if (uz) "Ulashish" else "Поделиться",
                            glyph = "star",
                            enabled = !summary.isEmpty,
                            onClick = onOpenShare,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        QuickActionButton(
                            label = if (uz) "Eksport CSV/GPX" else "Экспорт CSV/GPX",
                            glyph = "info",
                            enabled = !summary.isEmpty || displayedTrips.isNotEmpty(),
                            onClick = onOpenExport,
                            modifier = Modifier.weight(1f),
                        )
                        if (carLogEnabled) {
                            QuickActionButton(
                                label = if (uz) "Yonilgʻi jurnali" else "Журнал заправок",
                                glyph = "fuel",
                                onClick = onOpenEnergyJournal,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            // Герой-карточка периода
            item(key = "hero_summary") {
                HeroSummaryCard(
                    summary = summary,
                    langCode = langCode,
                    onTapRating = onOpenRatingDetail,
                    onTapFines = onOpenFines,
                )
            }

            // Интерактивный график столбцов по дням/часам
            if (chartBars.isNotEmpty() && chartBars.any { it.km > 0.0 }) {
                item(key = "bars_chart") {
                    ItogiBarsChart(
                        bars = chartBars,
                        period = period,
                        selectedDayEpochSec = selectedDayEpochSec,
                        langCode = langCode,
                        onSelectBar = onToggleDayFilter,
                    )
                }
            }

            // Инсайты и зона риска
            if (!summary.isEmpty) {
                item(key = "insights_risk") {
                    InsightsAndRiskCard(
                        summary = summary,
                        langCode = langCode,
                        speedUnit = speedUnit,
                    )
                }
            }

            // Карточка «Дорога на работу / домой»
            if (hasHomeAndWork) {
                item(key = "commute_card") {
                    CommuteSummaryOverviewCard(
                        toWork = commuteToWork,
                        toHome = commuteToHome,
                        langCode = langCode,
                        onClick = onOpenCommuteDetail,
                    )
                }
            }

            // Список поездок выбранного периода / отфильтрованного дня
            item(key = "trips_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (selectedDayEpochSec != null) {
                            val dayStr = RadarFormatting.shortDate(selectedDayEpochSec, langCode)
                            if (uz) "$dayStr safarlari (${displayedTrips.size})" else "Поездки за $dayStr (${displayedTrips.size})"
                        } else {
                            if (uz) "Davr safarlari (${displayedTrips.size})" else "Поездки периода (${displayedTrips.size})"
                        },
                        style = RadarTypography.headline,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    if (selectedDayEpochSec != null) {
                        ChoiceChipPill(
                            label = if (uz) "Barchasi ✕" else "Сбросить ✕",
                            selected = true,
                            onClick = onClearDayFilter,
                        )
                    }
                }
            }

            if (displayedTrips.isEmpty()) {
                item(key = "trips_empty") {
                    SolidPanel(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = if (uz) "Bu davrda safarlar yoʻq" else "Поездок за этот период нет",
                            style = RadarTypography.bodyMedium,
                            color = colors.textPrimary,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = if (uz) {
                                "Yoʻlga chiqqaningizda RadarMap safarni avtomatik yozib boradi."
                            } else {
                                "Когда вы поедете с RadarMap, здесь появятся треки, балл и статистика по камерам."
                            },
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                        )
                    }
                }
            } else {
                item(key = "trips_list") {
                    SolidPanel(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        displayedTrips.forEachIndexed { idx, trip ->
                            if (idx > 0) {
                                val prevNewer = displayedTrips[idx - 1]
                                if (canMergeAdjacentTrips(older = trip, newer = prevNewer)) {
                                    MergeAdjacentBanner(
                                        gapSeconds = max(0.0, prevNewer.startedAtEpochSec - trip.endedAtEpochSec),
                                        langCode = langCode,
                                        onMerge = { onMergeTrips(trip, prevNewer) },
                                    )
                                } else {
                                    HorizontalDivider(
                                        color = colors.hairline,
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                    )
                                }
                            }
                            TripListItemRow(
                                trip = trip,
                                langCode = langCode,
                                onClick = { onOpenTrip(trip) },
                                onRequestDelete = { tripPendingDelete = trip },
                            )
                        }
                    }
                }
            }

            // Пожизненная статистика и достижения
            item(key = "lifetime_block") {
                LifetimeAndAchievementsCard(
                    lifetime = lifetime,
                    langCode = langCode,
                )
            }
        }
    }

    tripPendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { tripPendingDelete = null },
            title = {
                Text(
                    text = if (uz) "Safarni oʻchirish?" else "Удалить поездку?",
                    style = RadarTypography.headline,
                )
            },
            text = {
                Text(
                    text = "${RadarFormatting.fullDateTime(target.startedAtEpochSec, langCode)} · ${RadarFormatting.distance(target.distanceMeters, langCode)}",
                    style = RadarTypography.body,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteTrip(target)
                        tripPendingDelete = null
                    },
                ) {
                    Text(
                        text = if (uz) "Oʻchirish" else "Удалить",
                        color = colors.danger,
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { tripPendingDelete = null }) {
                    Text(text = if (uz) "Bekor" else "Отмена")
                }
            },
        )
    }
}

@Composable
private fun PeriodChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ChoiceChipPill(
        label = label,
        selected = selected,
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = 48.dp),
    )
}

@Composable
private fun QuickActionButton(
    label: String,
    glyph: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = LocalRadarColors.current
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.defaultMinSize(minHeight = 48.dp),
        shape = RoundedCornerShape(14.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.hairline),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            RadarGlyphIcon(
                glyph = glyph,
                tint = if (enabled) colors.accent else colors.textTertiary,
                size = 18.dp,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = label,
                style = RadarTypography.bodyMedium,
                color = if (enabled) colors.textPrimary else colors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun HeroSummaryCard(
    summary: PeriodSummary,
    langCode: String,
    onTapRating: () -> Unit,
    onTapFines: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val cleanPctText = summary.cleanShare?.let { "${(it * 100.0).roundToInt()}%" } ?: "—"

    SolidPanel(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (uz) "Bosib oʻtilgan masofa" else "Пробег за период",
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
                Text(
                    text = RadarFormatting.distance(summary.distance, langCode),
                    style = RadarTypography.speedHud,
                    color = colors.textPrimary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (uz) {
                        "${summary.trips} safar · ${RadarFormatting.duration(summary.movingDuration, langCode)} yoʻlda"
                    } else {
                        "Поездок: ${summary.trips} · ${RadarFormatting.duration(summary.movingDuration, langCode)} за рулём"
                    },
                    style = RadarTypography.body,
                    color = colors.textSecondary,
                )
            }

            // Кольцо рейтинга (0–100 + дельта)
            summary.rating?.let { r ->
                Spacer(Modifier.width(12.dp))
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(onClick = onTapRating)
                        .padding(6.dp),
                ) {
                    RatingRingBadge(rating = r, size = 70.dp)
                    summary.ratingDelta?.let { delta ->
                        if (delta != 0) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = RadarFormatting.signed(delta),
                                style = RadarTypography.caption,
                                color = if (delta > 0) colors.success else colors.danger,
                            )
                        }
                    }
                    Text(
                        text = if (uz) "reyting ›" else "рейтинг ›",
                        style = RadarTypography.caption,
                        color = colors.accent,
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        HorizontalDivider(color = colors.hairline)
        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MetricTile(
                value = cleanPctText,
                label = if (uz) "Toza kameralar (${summary.cleanPasses})" else "В лимите (${summary.cleanPasses})",
                valueColor = if (summary.overPasses == 0 && summary.cleanPasses > 0) colors.success else colors.textPrimary,
                modifier = Modifier.weight(1f),
            )
            MetricTile(
                value = summary.cameras.toString(),
                label = if (uz) "Jami kameralar" else "Проездов камер",
                valueColor = if (summary.overPasses > 0) colors.danger else colors.textPrimary,
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(Modifier.height(10.dp))

        // Блок возможных и оплаченных штрафов — тап открывает экран Штрафов
        Surface(
            onClick = onTapFines,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 56.dp),
            shape = RoundedCornerShape(14.dp),
            color = if (summary.fineRisk > 0.0) colors.danger.copy(alpha = 0.10f) else colors.quietFill,
            border = BorderStroke(1.dp, if (summary.fineRisk > 0.0) colors.danger.copy(alpha = 0.35f) else colors.hairline),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (uz) "Ehtimoliy jarimalar" else "Возможные штрафы",
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                    )
                    Text(
                        text = if (summary.fineRisk > 0.0) {
                            "≈ ${RadarFormatting.money(summary.fineRisk, langCode)}"
                        } else {
                            if (uz) "Xavf yoʻq" else "Без риска штрафов"
                        },
                        style = RadarTypography.headline,
                        color = if (summary.fineRisk > 0.0) colors.danger else colors.success,
                    )
                    if (summary.finesPaid > 0.0) {
                        Text(
                            text = if (uz) {
                                "Kelgan jarimalar: ${RadarFormatting.money(summary.finesPaid, langCode)}"
                            } else {
                                "Пришедшие штрафы: ${RadarFormatting.money(summary.finesPaid, langCode)}"
                            },
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                        )
                    }
                }
                Text(
                    text = if (uz) "Jarimalar ›" else "Штрафы ›",
                    style = RadarTypography.bodyMedium,
                    color = colors.accent,
                )
            }
        }
    }
}

/**
 * Интерактивный график столбцов на Compose Canvas (`ItogiBarsChart`):
 * сине-зелёные столбцы для чистых дней, красная верхушка/метка для дней с превышениями,
 * пунктирная линия среднего пробега, тап фильтрует список поездок на выбранный день.
 */
@Composable
fun ItogiBarsChart(
    bars: List<DayBar>,
    period: StatsPeriod,
    selectedDayEpochSec: Double?,
    langCode: String,
    onSelectBar: (Double) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val density = LocalDensity.current
    val uz = RadarFormatting.isUzbek(langCode)
    val zone = ZoneId.systemDefault()

    val maxKm = remember(bars) { max(1.0, bars.maxOfOrNull { it.km } ?: 1.0) }
    val activeBars = remember(bars) { bars.filter { it.km > 0.0 } }
    val avgKm = remember(activeBars, period) {
        if (period != StatsPeriod.DAY && activeBars.size >= 2) {
            activeBars.sumOf { it.km } / activeBars.size.toDouble()
        } else null
    }
    val hasAnySelection = selectedDayEpochSec != null && period != StatsPeriod.DAY

    val axisTextPx = with(density) { 10.sp.toPx() }
    val axisPaint = remember(colors.textTertiary, axisTextPx) {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.argb(
                (colors.textTertiary.alpha * 255).toInt(),
                (colors.textTertiary.red * 255).toInt(),
                (colors.textTertiary.green * 255).toInt(),
                (colors.textTertiary.blue * 255).toInt(),
            )
            textSize = axisTextPx
            textAlign = android.graphics.Paint.Align.CENTER
        }
    }
    val valuePaint = remember(colors.textSecondary, axisTextPx) {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.argb(
                (colors.textSecondary.alpha * 255).toInt(),
                (colors.textSecondary.red * 255).toInt(),
                (colors.textSecondary.green * 255).toInt(),
                (colors.textSecondary.blue * 255).toInt(),
            )
            textSize = axisTextPx
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }
    }

    val peakIdx = remember(bars) { bars.indices.maxByOrNull { bars[it].km } }

    SolidPanel(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = when (period) {
                    StatsPeriod.DAY -> if (uz) "Soatlar boʻyicha, km" else "По часам, км"
                    StatsPeriod.WEEK, StatsPeriod.MONTH -> if (uz) "Kunlar boʻyicha masofa" else "Километры по дням"
                },
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f),
            )
            if (avgKm != null) {
                Text(
                    text = if (uz) {
                        "oʻrtacha ${RadarFormatting.formatDecimal(avgKm, 1, langCode)} km"
                    } else {
                        "в среднем ${RadarFormatting.formatDecimal(avgKm, 1, langCode)} км"
                    },
                    style = RadarTypography.caption,
                    color = colors.textTertiary,
                )
            }
        }
        if (period != StatsPeriod.DAY) {
            Text(
                text = if (uz) "Kunni filtrlash uchun ustunga bosing" else "Нажмите на столбик, чтобы отфильтровать поездки дня",
                style = RadarTypography.caption,
                color = colors.textSecondary,
            )
        }
        Spacer(Modifier.height(10.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(152.dp)
                .pointerInput(bars, period) {
                    if (period == StatsPeriod.DAY || bars.isEmpty()) return@pointerInput
                    detectTapGestures { offset ->
                        val colW = size.width.toFloat() / bars.size.toFloat()
                        val idx = (offset.x / colW).toInt().coerceIn(0, bars.lastIndex)
                        val tapped = bars[idx]
                        if (tapped.trips > 0 || tapped.km > 0.0) {
                            onSelectBar(tapped.dayEpochSec)
                        }
                    }
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                if (bars.isEmpty()) return@Canvas
                val topPad = 24.dp.toPx()
                val bottomPad = 22.dp.toPx()
                val plotH = (size.height - topPad - bottomPad).coerceAtLeast(1f)
                val count = bars.size
                val slotW = size.width / count.toFloat()
                val gap = if (count <= 7) 10.dp.toPx() else 2.5.dp.toPx()
                val barW = (slotW - gap).coerceAtLeast(3.dp.toPx())
                val cornerPx = if (count <= 7) 6.dp.toPx() else 2.dp.toPx()

                // Пунктир среднего пробега
                if (avgKm != null) {
                    val avgY = topPad + plotH - ((avgKm / maxKm).toFloat() * plotH)
                    drawLine(
                        color = colors.textTertiary.copy(alpha = 0.5f),
                        start = Offset(0f, avgY),
                        end = Offset(size.width, avgY),
                        strokeWidth = 1.2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f),
                    )
                }

                for (i in bars.indices) {
                    val bar = bars[i]
                    val cx = slotW * i + slotW * 0.5f
                    val left = cx - barW * 0.5f
                    val isSelected = selectedDayEpochSec != null &&
                        period != StatsPeriod.DAY &&
                        CalendarBounds.isSameDay(bar.dayEpochSec, selectedDayEpochSec, zone)

                    if (bar.km > 0.0) {
                        val barH = max(5.dp.toPx(), ((bar.km / maxKm).toFloat() * plotH))
                        val top = topPad + plotH - barH

                        val baseColor = when {
                            isSelected -> colors.accent
                            bar.overPasses == 0 && bar.edgePasses == 0 -> colors.success.copy(alpha = if (hasAnySelection) 0.35f else 0.85f)
                            else -> colors.accent.copy(alpha = if (hasAnySelection) 0.35f else 0.85f)
                        }

                        drawRoundRect(
                            color = baseColor,
                            topLeft = Offset(left, top),
                            size = Size(barW, barH),
                            cornerRadius = CornerRadius(cornerPx, cornerPx),
                        )

                        // Красная верхушка на днях с превышениями
                        if (bar.overPasses > 0) {
                            val tipH = min(barH, 7.dp.toPx())
                            drawRoundRect(
                                color = colors.danger,
                                topLeft = Offset(left, top),
                                size = Size(barW, tipH),
                                cornerRadius = CornerRadius(cornerPx, cornerPx),
                            )
                            drawCircle(
                                color = colors.danger,
                                radius = 3.2.dp.toPx(),
                                center = Offset(cx, top - 6.dp.toPx()),
                            )
                        } else if (bar.edgePasses > 0) {
                            drawCircle(
                                color = colors.warning,
                                radius = 3.2.dp.toPx(),
                                center = Offset(cx, top - 6.dp.toPx()),
                                style = Stroke(width = 1.5.dp.toPx()),
                            )
                        }

                        // Подпись километров над столбиком (неделя / выбранный / максимум месяца)
                        val showVal = when (period) {
                            StatsPeriod.WEEK -> true
                            StatsPeriod.MONTH -> isSelected || i == peakIdx
                            StatsPeriod.DAY -> i == peakIdx
                        }
                        if (showVal) {
                            val valLabel = if (bar.km >= 10.0) {
                                bar.km.roundToInt().toString()
                            } else {
                                RadarFormatting.formatDecimal(bar.km, 1, langCode)
                            }
                            drawContext.canvas.nativeCanvas.drawText(
                                valLabel,
                                cx,
                                (top - if (bar.overPasses > 0 || bar.edgePasses > 0) 12.dp.toPx() else 5.dp.toPx()).coerceAtLeast(axisTextPx),
                                valuePaint,
                            )
                        }
                    } else {
                        // Небольшая базовая метка пустого дня
                        drawRoundRect(
                            color = colors.hairline,
                            topLeft = Offset(left, topPad + plotH - 2.dp.toPx()),
                            size = Size(barW, 2.dp.toPx()),
                            cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx()),
                        )
                    }

                    // Ось X
                    val axisLabel = when (period) {
                        StatsPeriod.WEEK -> {
                            val ld = CalendarBounds.localDate(bar.dayEpochSec, zone)
                            ld.dayOfWeek.getDisplayName(TextStyle.SHORT, RadarFormatting.decimalLocale(langCode))
                                .replaceFirstChar { it.uppercaseChar() }
                        }
                        StatsPeriod.MONTH -> {
                            if (i % 6 == 0 || i == bars.lastIndex) {
                                CalendarBounds.localDate(bar.dayEpochSec, zone).dayOfMonth.toString()
                            } else ""
                        }
                        StatsPeriod.DAY -> {
                            if (i % 6 == 0 || i == 23) String.format(Locale.US, "%02d", i) else ""
                        }
                    }
                    if (axisLabel.isNotEmpty()) {
                        drawContext.canvas.nativeCanvas.drawText(
                            axisLabel,
                            cx,
                            size.height - 4.dp.toPx(),
                            axisPaint,
                        )
                    }
                }
            }
        }

        // Легенда
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChartLegendDot(color = colors.success, label = if (uz) "Toza kun" else "Чистый день")
            ChartLegendDot(color = colors.danger, label = if (uz) "Oshirish" else "Превышение")
            ChartLegendDot(color = colors.warning, label = if (uz) "Chegarada" else "На грани", hollow = true)
        }
    }
}

@Composable
private fun ChartLegendDot(color: Color, label: String, hollow: Boolean = false) {
    val colors = LocalRadarColors.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(modifier = Modifier.size(9.dp)) {
            if (hollow) {
                drawCircle(color = color, style = Stroke(width = 1.8.dp.toPx()))
            } else {
                drawCircle(color = color)
            }
        }
        Spacer(Modifier.width(5.dp))
        Text(text = label, style = RadarTypography.caption, color = colors.textSecondary)
    }
}

@Composable
private fun InsightsAndRiskCard(
    summary: PeriodSummary,
    langCode: String,
    speedUnit: String,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)

    SolidPanel(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = if (uz) "Tahlil va xavf zonasi" else "Инсайты и зона риска",
            style = RadarTypography.headline,
            color = colors.textPrimary,
        )
        Spacer(Modifier.height(10.dp))

        if (!summary.topOverLocation.isNullOrBlank() && summary.topOverCount > 0) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = colors.danger.copy(alpha = 0.10f),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = if (uz) "Eng koʻp tezlik oshirilgan joy" else "Частая зона риска",
                        style = RadarTypography.caption,
                        color = colors.danger,
                    )
                    Text(
                        text = "${summary.topOverLocation} · ${summary.topOverCount}×",
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        summary.peakBlock?.let { peak ->
            val pct = (peak.share * 100.0).roundToInt()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (uz) "Xavfli soatlar" else "Часы риска",
                    style = RadarTypography.body,
                    color = colors.textSecondary,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${peak.title} ($pct%)",
                    style = RadarTypography.bodyMedium,
                    color = colors.warning,
                )
            }
            Spacer(Modifier.height(6.dp))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MetricTile(
                value = summary.activeDays.toString(),
                label = if (uz) "Faol kunlar" else "Активных дней",
                modifier = Modifier.weight(1f),
            )
            MetricTile(
                value = "${summary.averageSpeedKmh.roundToInt()} $speedUnit",
                label = if (uz) "Oʻrtacha tezlik" else "Средняя",
                modifier = Modifier.weight(1f),
            )
            MetricTile(
                value = "${summary.maxSpeedKmh.roundToInt()} $speedUnit",
                label = if (uz) "Maksimum" else "Максимум",
                modifier = Modifier.weight(1f),
            )
        }

        val jam = summary.jamSeconds
        if (jam != null && jam >= 60.0) {
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (uz) "Tirbandlikda yoʻqotilgan vaqt" else "Время в пробках",
                    style = RadarTypography.body,
                    color = colors.textSecondary,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = RadarFormatting.duration(jam, langCode),
                    style = RadarTypography.bodyMedium,
                    color = colors.warning,
                )
            }
        }
    }
}

@Composable
private fun CommuteSummaryOverviewCard(
    toWork: CommuteStats.CommuteSummary?,
    toHome: CommuteStats.CommuteSummary?,
    langCode: String,
    onClick: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)

    SolidPanel(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (uz) "Uy ↔ Ish yoʻli" else "Дорога на работу и домой",
                style = RadarTypography.headline,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f),
            )
            Text("›", fontSize = 22.sp, color = colors.textTertiary)
        }
        Spacer(Modifier.height(8.dp))
        if (toWork == null && toHome == null) {
            Text(
                text = if (uz) {
                    "Kamida ${AppConfig.COMMUTE_MIN_TRIPS} ta safardan soʻng odatiy yoʻl vaqti koʻrinadi."
                } else {
                    "Соберём обычное время после ${AppConfig.COMMUTE_MIN_TRIPS} поездок между домом и работой."
                },
                style = RadarTypography.caption,
                color = colors.textSecondary,
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MetricTile(
                    value = toWork?.let { RadarFormatting.duration(it.medianSeconds, langCode) } ?: "—",
                    label = if (uz) "Ishga" else "На работу",
                    valueColor = colors.accent,
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    value = toHome?.let { RadarFormatting.duration(it.medianSeconds, langCode) } ?: "—",
                    label = if (uz) "Uyga" else "Домой",
                    valueColor = colors.accent,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

private data class TripAchievement(
    val id: String,
    val title: String,
    val subtitle: String,
    val progress: Float,
    val earned: Boolean,
)

private fun buildAchievements(stats: LifetimeStats, langCode: String): List<TripAchievement> {
    val uz = RadarFormatting.isUzbek(langCode)
    val totalKm = stats.distanceMeters / 1000.0
    fun badge(id: String, titleRu: String, titleUz: String, current: Double, target: Double, unitRu: String, unitUz: String): TripAchievement {
        val frac = (current / target).toFloat().coerceIn(0f, 1f)
        val curText = RadarFormatting.formatInt(current.toLong(), langCode)
        val tgtText = RadarFormatting.formatInt(target.toLong(), langCode)
        return TripAchievement(
            id = id,
            title = if (uz) titleUz else titleRu,
            subtitle = "$curText / $tgtText ${if (uz) unitUz else unitRu}",
            progress = frac,
            earned = current >= target,
        )
    }
    return listOf(
        badge("km_100", "Первые 100 км", "Ilk 100 km", totalKm, 100.0, "км", "km"),
        badge("km_1000", "Тысяча километров", "Ming kilometr", totalKm, 1000.0, "км", "km"),
        badge("km_5000", "Большой пробег · 5 000 км", "Katta masofa · 5 000 km", totalKm, 5000.0, "км", "km"),
        badge("streak_5", "Серия 5 чистых поездок", "5 ta toza safar seriyasi", stats.bestStreak.toDouble(), 5.0, "поездок", "safar"),
        badge("streak_20", "Мастер лимита · 20 подряд", "Meʼyor ustasi · 20 ketma-ket", stats.bestStreak.toDouble(), 20.0, "поездок", "safar"),
        badge("cam_50", "50 камер в лимите", "50 ta kamera meʼyorda", stats.camerasInLimit.toDouble(), 50.0, "камер", "kamera"),
        badge("cam_200", "200 камер без штрафа", "200 ta kamera jarimasiz", stats.camerasInLimit.toDouble(), 200.0, "камер", "kamera"),
    )
}

@Composable
private fun LifetimeAndAchievementsCard(
    lifetime: LifetimeStats,
    langCode: String,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val achievements = remember(lifetime, langCode) { buildAchievements(lifetime, langCode) }
    val earned = remember(achievements) { achievements.filter { it.earned } }
    val upcoming = remember(achievements) { achievements.filterNot { it.earned }.take(3) }

    SolidPanel(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = if (uz) "Barcha vaqt yakunlari" else "За всё время",
            style = RadarTypography.headline,
            color = colors.textPrimary,
        )
        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MetricTile(
                value = RadarFormatting.distance(lifetime.distanceMeters, langCode),
                label = if (uz) "Jami masofa" else "Всего пробег",
                modifier = Modifier.weight(1f),
            )
            MetricTile(
                value = lifetime.trips.toString(),
                label = if (uz) "Safarlar" else "Поездок",
                modifier = Modifier.weight(0.75f),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MetricTile(
                value = "${lifetime.camerasInLimit} / ${lifetime.camerasPassed}",
                label = if (uz) "Kameralar meʼyorda" else "Камер в лимите",
                valueColor = colors.success,
                modifier = Modifier.weight(1f),
            )
            MetricTile(
                value = lifetime.bestStreak.toString(),
                label = if (uz) "Eng uzun seriya" else "Лучшая серия",
                valueColor = colors.accent,
                modifier = Modifier.weight(1f),
            )
        }

        if (lifetime.savedFinesSum > 0.0) {
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (uz) "Tejalgan jarimalar" else "Сэкономлено на штрафах",
                    style = RadarTypography.body,
                    color = colors.textSecondary,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "≈ ${RadarFormatting.money(lifetime.savedFinesSum, langCode)}",
                    style = RadarTypography.bodyMedium,
                    color = colors.success,
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        HorizontalDivider(color = colors.hairline)
        Spacer(Modifier.height(12.dp))

        Text(
            text = if (uz) {
                "Yutuqlar · ${earned.size} / ${achievements.size}"
            } else {
                "Достижения · получено ${earned.size} из ${achievements.size}"
            },
            style = RadarTypography.bodyMedium,
            color = colors.textPrimary,
        )
        Spacer(Modifier.height(8.dp))

        if (earned.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                earned.forEach { item ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.success.copy(alpha = 0.12f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadarGlyphIcon(glyph = "star", tint = colors.success, size = 18.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = item.title, style = RadarTypography.bodyMedium, color = colors.textPrimary)
                                Text(text = item.subtitle, style = RadarTypography.caption, color = colors.textSecondary)
                            }
                            Text("✓", color = colors.success, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        if (upcoming.isNotEmpty()) {
            Text(
                text = if (uz) "Oldinda" else "Впереди",
                style = RadarTypography.caption,
                color = colors.textSecondary,
            )
            Spacer(Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                upcoming.forEach { item ->
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = item.title,
                                style = RadarTypography.bodyMedium,
                                color = colors.textPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${(item.progress * 100f).roundToInt()}%",
                                style = RadarTypography.caption,
                                color = colors.accent,
                            )
                        }
                        Text(text = item.subtitle, style = RadarTypography.caption, color = colors.textSecondary)
                        Spacer(Modifier.height(4.dp))
                        LinearProgressIndicator(
                            progress = { item.progress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = colors.accent,
                            trackColor = colors.quietFill,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TripListItemRow(
    trip: TripRecord,
    langCode: String,
    onClick: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)

    val (verdictLabel, verdictColor) = when (val v = trip.verdict) {
        is TripRecord.Verdict.Risk -> "≈ ${RadarFormatting.money(v.sum, langCode)}" to colors.danger
        is TripRecord.Verdict.Overspeed -> (if (uz) "Oshirish: ${v.count}" else "Превышений: ${v.count}") to colors.danger
        is TripRecord.Verdict.Edge -> (if (uz) "Chegarada: ${v.count}" else "На грани: ${v.count}") to colors.warning
        TripRecord.Verdict.Clean -> (if (uz) "Toza" else "В лимите") to colors.success
        TripRecord.Verdict.UnknownLimits -> (if (uz) "${trip.camerasPassed} kamera" else "Камер: ${trip.camerasPassed}") to colors.textSecondary
        TripRecord.Verdict.NoCameras -> (if (uz) "Kamerasiz" else "Без камер") to colors.textTertiary
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 68.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Пилюля балла
        val scoreInt = trip.score?.roundToInt()
        val scoreTint = if (scoreInt != null) ratingColor(scoreInt, colors) else colors.textTertiary
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = scoreTint.copy(alpha = 0.15f),
            modifier = Modifier.size(44.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = scoreInt?.toString() ?: "—",
                    style = RadarTypography.bodyMedium,
                    color = scoreTint,
                )
            }
        }

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "${RadarFormatting.distance(trip.distanceMeters, langCode)} · ${RadarFormatting.duration(trip.movingDuration, langCode)}",
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${RadarFormatting.shortDate(trip.startedAtEpochSec, langCode)}, ${RadarFormatting.clockTime(trip.startedAtEpochSec)} → ${RadarFormatting.clockTime(trip.endedAtEpochSec)}",
                style = RadarTypography.caption,
                color = colors.textSecondary,
                maxLines = 1,
            )
            Text(
                text = verdictLabel,
                style = RadarTypography.caption,
                color = verdictColor,
                maxLines = 1,
            )
        }

        Spacer(Modifier.width(6.dp))
        CircleActionButton(
            onClick = onRequestDelete,
            containerColor = colors.quietFill,
            size = 40.dp,
        ) {
            Text("✕", fontSize = 13.sp, color = colors.textSecondary)
        }
    }
}

@Composable
private fun MergeAdjacentBanner(
    gapSeconds: Double,
    langCode: String,
    onMerge: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.accent.copy(alpha = 0.08f))
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (uz) {
                "Orada toʻxtash: ${RadarFormatting.duration(gapSeconds, langCode)}"
            } else {
                "Стоянка между поездками: ${RadarFormatting.duration(gapSeconds, langCode)}"
            },
            style = RadarTypography.caption,
            color = colors.textSecondary,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        ChoiceChipPill(
            label = if (uz) "Birlashtirish" else "Объединить",
            selected = true,
            onClick = onMerge,
        )
    }
}

/** Разбор рейтинга периода: как формируется балл и какие поездки его снизили. */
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
    val sortedByLowestScore = remember(trips) {
        trips.sortedBy { it.score ?: 101.0 }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        TripTopBar(
            title = if (uz) "Haydash reytingi" else "Разбор рейтинга",
            subtitle = periodTitle,
            onBack = onBack,
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "rating_hero") {
                SolidPanel(modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        summary.rating?.let { RatingRingBadge(rating = it, size = 84.dp, strokeWidth = 7.dp) }
                        Spacer(Modifier.width(16.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (uz) "Davr reytingi" else "Рейтинг периода",
                                style = RadarTypography.headline,
                                color = colors.textPrimary,
                            )
                            summary.ratingDelta?.let { d ->
                                Text(
                                    text = if (uz) {
                                        "Oldingi davrga nisbatan: ${RadarFormatting.signed(d)}"
                                    } else {
                                        "К прошлому периоду: ${RadarFormatting.signed(d)}"
                                    },
                                    style = RadarTypography.body,
                                    color = if (d >= 0) colors.success else colors.danger,
                                )
                            }
                            Spacer(Modifier.height(4.dp))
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
                item(key = "trips_by_score_hdr") {
                    Text(
                        text = if (uz) "Safarlar (eng past ball yuqorida)" else "Поездки по баллу (снизу вверх)",
                        style = RadarTypography.headline,
                        color = colors.textPrimary,
                    )
                }
                item(key = "trips_by_score") {
                    SolidPanel(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        sortedByLowestScore.forEachIndexed { idx, trip ->
                            if (idx > 0) {
                                HorizontalDivider(
                                    color = colors.hairline,
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                            }
                            val s = trip.score?.roundToInt()
                            val tint = s?.let { ratingColor(it, colors) } ?: colors.textSecondary
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 60.dp)
                                    .clickable { onOpenTrip(trip) }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = RadarFormatting.fullDateTime(trip.startedAtEpochSec, langCode),
                                        style = RadarTypography.bodyMedium,
                                        color = colors.textPrimary,
                                    )
                                    Text(
                                        text = "${RadarFormatting.distance(trip.distanceMeters, langCode)} · ${if (uz) "kameralar" else "камер"} ${trip.camerasPassed}",
                                        style = RadarTypography.caption,
                                        color = colors.textSecondary,
                                    )
                                }
                                Text(
                                    text = s?.toString() ?: "—",
                                    style = RadarTypography.title,
                                    color = tint,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("›", fontSize = 20.sp, color = colors.textTertiary)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Интерактивная карта трека / периода на базе MapLibre (`RadarMapView` + `RadarMapController`).
 */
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
        TripTopBar(
            title = title,
            subtitle = if (uz) {
                "${trips.size} safar · ${mapCameras.size} kamera"
            } else {
                "Поездок: ${trips.size} · камер: ${mapCameras.size}"
            },
            onBack = onBack,
        )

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

            // Нижняя сводка карты
            SolidPanel(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(16.dp),
                cornerRadius = 18.dp,
            ) {
                val overCount = allPasses.count { it.verdict == PassVerdict.OVER }
                val cleanCount = allPasses.count { it.verdict == PassVerdict.CLEAN }
                Text(
                    text = focusPass?.let {
                        "${it.location.ifBlank { RadarFormatting.cameraTypeTitle(it.kind, langCode) }} · ${it.speedKmh.roundToInt()} ${RadarFormatting.speedUnit(langCode)}"
                    } ?: if (uz) {
                        "Jami kameralar: ${allPasses.size} · Toza: $cleanCount · Oshirish: $overCount"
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

// --- Вспомогательные функции ---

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

private fun buildHourlyBars(
    trips: List<TripRecord>,
    dayStartEpochSec: Double,
    zone: ZoneId,
): List<DayBar> {
    val kmByHour = DoubleArray(24)
    val tripsByHour = IntArray(24)
    val overByHour = IntArray(24)
    val edgeByHour = IntArray(24)
    for (rec in trips) {
        val h = CalendarBounds.hourOfDay(rec.startedAtEpochSec, zone)
        kmByHour[h] += rec.distanceMeters / 1000.0
        tripsByHour[h] += 1
        for (p in rec.passed) {
            val ph = CalendarBounds.hourOfDay(p.dateEpochSec, zone)
            when (p.verdict) {
                PassVerdict.OVER -> overByHour[ph] += 1
                PassVerdict.EDGE -> edgeByHour[ph] += 1
                else -> Unit
            }
        }
    }
    return (0 until 24).map { h ->
        DayBar(
            dayEpochSec = dayStartEpochSec + h * 3600.0,
            km = kmByHour[h],
            trips = tripsByHour[h],
            overPasses = overByHour[h],
            edgePasses = edgeByHour[h],
        )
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
    val dist = if (older.endCoordinate != null && newer.startCoordinate != null) {
        GeoMath.fastDistance(older.endCoordinate!!, newer.startCoordinate!!)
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

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
