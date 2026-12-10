package uz.radarmap.widgets

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import uz.radarmap.data.TripStore
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSpace
import uz.radarmap.domain.CalendarBounds
import uz.radarmap.domain.DayBar
import uz.radarmap.domain.PeriodSummary
import uz.radarmap.domain.StatsPeriod
import uz.radarmap.domain.TripHistory
import uz.radarmap.location.HeadlessRuntimeProvider
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

private data class WeekWidgetSnapshot(
    val summary: PeriodSummary = PeriodSummary(),
    val bars: List<DayBar> = emptyList(),
    val todayIndex: Int = 0,
    val rangeLabel: String = "",
)

/**
 * Миниатюрные «Итоги» недели (`radarmap://stats`, `docs/design_language.md` §4.11):
 * - пробег `38sp Bold` + единица `15sp Bold` + время в движении (`movingDuration`);
 * - словесный вердикт у камер без денежных сумм (суммы живут только внутри «Итогов»);
 * - компактные 7-дневные столбики в графите и акценте; не более 4 блоков в крупном размере.
 */
class RadarStatsWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Responsive(
        setOf(SMALL_SIZE, MEDIUM_SIZE, LARGE_SIZE),
    )

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val settingsSnap = WidgetSupport.loadSettingsSnapshot(context)
        val lang = WidgetSupport.languageCode(settingsSnap.language)
        val isUz = RadarFormatting.isUzbek(lang)
        val statsIntent = WidgetSupport.trustedDeepLinkIntent(context, "stats")

        val snap = loadWeekSnapshot(context, lang)

        provideContent {
            RadarStatsWidgetContent(
                snapshot = snap,
                lang = lang,
                isUz = isUz,
                onTapAction = actionStartActivity(statsIntent),
            )
        }
    }

    private suspend fun loadWeekSnapshot(context: Context, lang: String): WeekWidgetSnapshot {
        val appCtx = context.applicationContext
        val runtime = appCtx as? HeadlessRuntimeProvider
        val tempJob = if (runtime == null) SupervisorJob() else null
        val tempScope = tempJob?.let { CoroutineScope(it + Dispatchers.IO) }
        return try {
            val store = runtime?.sharedTripStore ?: TripStore(appCtx, tempScope!!)
            store.loadInitial()
            val zone = ZoneId.systemDefault()
            val nowSec = System.currentTimeMillis() / 1000.0
            val interval = StatsPeriod.WEEK.interval(nowSec, zone)
            val summary = TripHistory.summary(
                days = store.days.value,
                history = store.history.value,
                period = StatsPeriod.WEEK,
                anchorEpochSec = nowSec,
                nowEpochSec = nowSec,
                zone = zone,
            )
            val bars = TripHistory.dailyBars(store.days.value, interval, zone)
            val todayDate = LocalDate.now(zone)
            val todayIdx = bars.indexOfFirst { CalendarBounds.localDate(it.dayEpochSec, zone) == todayDate }
                .takeIf { it >= 0 }
                ?: (todayDate.dayOfWeek.value - 1).coerceIn(0, 6)
            val startDate = CalendarBounds.localDate(interval.startEpochSec, zone)
            val endDate = CalendarBounds.localDate(interval.endEpochSec, zone).minusDays(1)
            WeekWidgetSnapshot(
                summary = summary,
                bars = bars,
                todayIndex = todayIdx,
                rangeLabel = formatWeekRange(startDate, endDate, lang),
            )
        } catch (_: Exception) {
            WeekWidgetSnapshot()
        } finally {
            tempJob?.cancel()
        }
    }

    companion object {
        private val SMALL_SIZE = DpSize(180.dp, 90.dp)
        private val MEDIUM_SIZE = DpSize(250.dp, 110.dp)
        private val LARGE_SIZE = DpSize(250.dp, 210.dp)
    }
}

@Composable
private fun RadarStatsWidgetContent(
    snapshot: WeekWidgetSnapshot,
    lang: String,
    isUz: Boolean,
    onTapAction: Action,
) {
    val size = LocalSize.current
    val summary = snapshot.summary
    val verdict = WidgetCameraVerdict.of(summary)
    val (distNum, distUnit) = if (summary.isEmpty) {
        "0" to (if (isUz) "km" else "км")
    } else {
        RadarFormatting.distanceParts(summary.distance, lang)
    }

    val isLarge = size.height >= 190.dp
    val isCompactWidth = size.width < 230.dp && !isLarge

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .background(WidgetPalette.surface)
            .cornerRadius(RadarRadius.cornerPanel)
            .clickable(onTapAction)
            .padding(RadarSpace.edge),
        verticalAlignment = if (isLarge) Alignment.Top else Alignment.CenterVertically,
    ) {
        when {
            isLarge -> LargeStatsContent(
                snapshot = snapshot,
                distNum = distNum,
                distUnit = distUnit,
                verdict = verdict,
                lang = lang,
                isUz = isUz,
            )

            isCompactWidth -> SmallStatsContent(
                summary = summary,
                distNum = distNum,
                distUnit = distUnit,
                verdict = verdict,
                isUz = isUz,
            )

            else -> MediumStatsContent(
                snapshot = snapshot,
                distNum = distNum,
                distUnit = distUnit,
                verdict = verdict,
                lang = lang,
                isUz = isUz,
            )
        }
    }
}

@Composable
private fun SmallStatsContent(
    summary: PeriodSummary,
    distNum: String,
    distUnit: String,
    verdict: WidgetCameraVerdict?,
    isUz: Boolean,
) {
    Text(
        text = if (isUz) "Hafta" else "Неделя",
        style = TextStyle(
            color = WidgetPalette.textSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
        ),
        maxLines = 1,
    )
    Spacer(modifier = GlanceModifier.height(RadarSpace.tight))
    HeroDistanceRow(
        num = distNum,
        unit = distUnit,
        large = distNum.length <= 4,
    )
    Spacer(modifier = GlanceModifier.height(RadarSpace.tight))
    VerdictOrEmptyText(summary = summary, verdict = verdict, isUz = isUz)
}

@Composable
private fun MediumStatsContent(
    snapshot: WeekWidgetSnapshot,
    distNum: String,
    distUnit: String,
    verdict: WidgetCameraVerdict?,
    lang: String,
    isUz: Boolean,
) {
    val summary = snapshot.summary
    Row(
        modifier = GlanceModifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = GlanceModifier.defaultWeight()) {
            Text(
                text = if (isUz) "Hafta" else "Неделя",
                style = TextStyle(
                    color = WidgetPalette.textSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
            )
            HeroDistanceRow(num = distNum, unit = distUnit, large = true)
            if (!summary.isEmpty) {
                Text(
                    text = formatWidgetFacts(summary, lang, isUz),
                    style = TextStyle(
                        color = WidgetPalette.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Normal,
                    ),
                    maxLines = 1,
                )
            }
            Spacer(modifier = GlanceModifier.height(RadarSpace.tight))
            VerdictOrEmptyText(summary = summary, verdict = verdict, isUz = isUz)
        }
        if (snapshot.bars.isNotEmpty()) {
            Spacer(modifier = GlanceModifier.width(RadarSpace.inset))
            WidgetWeekBars(
                bars = snapshot.bars,
                todayIndex = snapshot.todayIndex,
                isUz = isUz,
                maxBarHeightDp = 44,
                modifier = GlanceModifier.width(116.dp),
            )
        }
    }
}

@Composable
private fun LargeStatsContent(
    snapshot: WeekWidgetSnapshot,
    distNum: String,
    distUnit: String,
    verdict: WidgetCameraVerdict?,
    lang: String,
    isUz: Boolean,
) {
    val summary = snapshot.summary

    // Блок 1: Заголовок «Итоги · Неделя» + даты периода
    Row(
        modifier = GlanceModifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (isUz) "Natijalar · Hafta" else "Итоги · Неделя",
            style = TextStyle(
                color = WidgetPalette.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
            modifier = GlanceModifier.defaultWeight(),
        )
        if (snapshot.rangeLabel.isNotBlank()) {
            Text(
                text = snapshot.rangeLabel,
                style = TextStyle(
                    color = WidgetPalette.textSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Normal,
                ),
                maxLines = 1,
            )
        }
    }

    Spacer(modifier = GlanceModifier.height(RadarSpace.inset))

    // Блок 2: Герой пробега 38sp Bold + факты (`movingDuration`) + словесный вердикт (без денег)
    Column(modifier = GlanceModifier.fillMaxWidth()) {
        HeroDistanceRow(num = distNum, unit = distUnit, large = true)
        if (!summary.isEmpty) {
            Text(
                text = formatWidgetFacts(summary, lang, isUz),
                style = TextStyle(
                    color = WidgetPalette.textSecondary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Normal,
                ),
                maxLines = 1,
            )
        }
        Spacer(modifier = GlanceModifier.height(RadarSpace.tight))
        VerdictOrEmptyText(summary = summary, verdict = verdict, isUz = isUz)
    }

    Spacer(modifier = GlanceModifier.height(RadarSpace.edge))

    // Блок 3: Компактный 7-дневный график (графит + акцент сегодняшнего дня)
    if (snapshot.bars.isNotEmpty()) {
        WidgetWeekBars(
            bars = snapshot.bars,
            todayIndex = snapshot.todayIndex,
            isUz = isUz,
            maxBarHeightDp = 56,
            modifier = GlanceModifier.fillMaxWidth(),
        )
        Spacer(modifier = GlanceModifier.height(RadarSpace.edge))
    }

    // Блок 4: Краткая сводка у камер и балл (без денег и без колец)
    val judged = summary.cleanPasses + summary.overPasses
    val rating = summary.rating
    if (judged > 0 || rating != null) {
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .background(WidgetPalette.quietFill)
                .cornerRadius(RadarRadius.cornerInner)
                .padding(horizontal = RadarSpace.inset, vertical = RadarSpace.gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val leftText = if (judged > 0) {
                if (isUz) {
                    "Limit ichida: ${summary.cleanPasses} / $judged"
                } else {
                    "В лимите: ${summary.cleanPasses} из $judged"
                }
            } else {
                if (isUz) "Kameralarsiz" else "Без камер"
            }
            Text(
                text = leftText,
                style = TextStyle(
                    color = WidgetPalette.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight(),
            )
            if (rating != null) {
                Spacer(modifier = GlanceModifier.width(RadarSpace.gap))
                Text(
                    text = "$rating · ${WidgetPalette.scoreLevelWord(rating, isUz)}",
                    style = TextStyle(
                        color = WidgetPalette.scoreColor(rating),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun HeroDistanceRow(
    num: String,
    unit: String,
    large: Boolean,
) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(
            text = num,
            style = TextStyle(
                color = WidgetPalette.textPrimary,
                fontSize = if (large) 38.sp else 30.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
        )
        Spacer(modifier = GlanceModifier.width(RadarSpace.tight))
        Text(
            text = unit,
            style = TextStyle(
                color = WidgetPalette.textSecondary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
            modifier = GlanceModifier.padding(bottom = RadarSpace.tight),
        )
    }
}

@Composable
private fun VerdictOrEmptyText(
    summary: PeriodSummary,
    verdict: WidgetCameraVerdict?,
    isUz: Boolean,
) {
    val text = when {
        verdict != null -> verdict.title(isUz)
        summary.isEmpty -> if (isUz) "Safarlar hali yoʻq" else "Поездок пока нет"
        else -> if (isUz) "Kameralar qayd etilmagan" else "Камеры не встречались"
    }
    val color = when {
        verdict == null -> WidgetPalette.textSecondary
        verdict.isClean -> WidgetPalette.success
        else -> WidgetPalette.danger
    }
    Text(
        text = text,
        style = TextStyle(
            color = color,
            fontSize = 12.sp,
            fontWeight = if (verdict != null) FontWeight.Bold else FontWeight.Normal,
        ),
        maxLines = 1,
    )
}

@Composable
private fun WidgetWeekBars(
    bars: List<DayBar>,
    todayIndex: Int,
    isUz: Boolean,
    maxBarHeightDp: Int,
    modifier: GlanceModifier = GlanceModifier,
) {
    val labels = if (isUz) {
        listOf("Du", "Se", "Ch", "Pa", "Ju", "Sh", "Ya")
    } else {
        listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
    }
    val maxKm = bars.maxOfOrNull { it.km }?.coerceAtLeast(1.0) ?: 1.0

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.Bottom,
    ) {
        bars.take(7).forEachIndexed { idx, bar ->
            val isToday = idx == todayIndex
            val isFuture = idx > todayIndex
            val driven = bar.km > 0.0
            val barColor = if (isToday) WidgetPalette.accent else WidgetPalette.bar

            Column(
                modifier = GlanceModifier.defaultWeight(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = GlanceModifier
                        .fillMaxWidth()
                        .height(maxBarHeightDp.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    if (driven) {
                        val ratio = (bar.km / maxKm).coerceIn(0.0, 1.0)
                        val barH = (8 + (ratio * (maxBarHeightDp - 8)).roundToInt()).dp
                        Box(
                            modifier = GlanceModifier
                                .width(12.dp)
                                .height(barH)
                                .background(barColor)
                                .cornerRadius(RadarRadius.cornerSmall),
                        ) {}
                    } else if (!isFuture) {
                        Text(
                            text = "—",
                            style = TextStyle(
                                color = WidgetPalette.textTertiary,
                                fontSize = 12.sp,
                                textAlign = TextAlign.Center,
                            ),
                            maxLines = 1,
                        )
                    }
                }
                Spacer(modifier = GlanceModifier.height(RadarSpace.tight))
                Text(
                    text = labels.getOrElse(idx) { "" },
                    style = TextStyle(
                        color = if (isToday) WidgetPalette.textPrimary else WidgetPalette.textTertiary,
                        fontSize = 12.sp,
                        fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                        textAlign = TextAlign.Center,
                    ),
                    maxLines = 1,
                )
                Box(
                    modifier = GlanceModifier.height(RadarSpace.tight),
                    contentAlignment = Alignment.Center,
                ) {
                    if (bar.overPasses > 0) {
                        Box(
                            modifier = GlanceModifier
                                .size(RadarSpace.tight)
                                .background(WidgetPalette.danger)
                                .cornerRadius(RadarRadius.cornerSmall),
                        ) {}
                    }
                }
            }
        }
    }
}

private fun formatWidgetFacts(summary: PeriodSummary, lang: String, isUz: Boolean): String {
    val dur = RadarFormatting.duration(summary.movingDuration, lang)
    val tripsWord = formatWidgetTrips(summary.trips, isUz)
    return "$dur · $tripsWord"
}

private fun formatWidgetTrips(count: Int, isUz: Boolean): String {
    if (isUz) return "$count safar"
    val mod100 = count % 100
    val mod10 = count % 10
    val word = when {
        mod100 in 11..14 -> "поездок"
        mod10 == 1 -> "поездка"
        mod10 in 2..4 -> "поездки"
        else -> "поездок"
    }
    return "$count $word"
}

private fun formatWeekRange(start: LocalDate, end: LocalDate, lang: String): String {
    val locale = RadarFormatting.decimalLocale(lang)
    val monthFmt = DateTimeFormatter.ofPattern("d MMM", locale)
    return if (start.month == end.month) {
        "${start.dayOfMonth}–${end.format(monthFmt)}"
    } else {
        "${start.format(monthFmt)} – ${end.format(monthFmt)}"
    }
}

class RadarStatsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = RadarStatsWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        val appContext = context.applicationContext
        receiverScope.launch {
            CommuteRefreshWorker.schedule(appContext)
            CommuteRefreshWorker.refreshNow(appContext)
        }
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        val appContext = context.applicationContext
        receiverScope.launch {
            CommuteRefreshWorker.scheduleIfWidgetInstalled(appContext)
        }
    }

    companion object {
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
