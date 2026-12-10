package uz.radarmap.widgets

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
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
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import uz.radarmap.data.TripStore
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.domain.PeriodSummary
import uz.radarmap.domain.StatsPeriod
import uz.radarmap.domain.TripHistory

private const val GOOD_RATING_THRESHOLD = 85

/**
 * Виджет недельных итогов вождения (`radarmap://stats`):
 * пробег, рейтинг 0–100, чистые проезды камер и риск штрафов.
 */
class RadarStatsWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val settingsSnap = WidgetSupport.loadSettingsSnapshot(context)
        val lang = WidgetSupport.languageCode(settingsSnap.language)
        val isUz = RadarFormatting.isUzbek(lang)
        val statsIntent = WidgetSupport.trustedDeepLinkIntent(context, "stats")

        val summary = loadWeekSummary(context)

        provideContent {
            RadarStatsWidgetContent(
                summary = summary,
                lang = lang,
                isUz = isUz,
                onTapAction = actionStartActivity(statsIntent),
            )
        }
    }

    private suspend fun loadWeekSummary(context: Context): PeriodSummary {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        return try {
            val store = TripStore(context.applicationContext, scope)
            store.loadInitial()
            val nowSec = System.currentTimeMillis() / 1000.0
            TripHistory.summary(
                days = store.days.value,
                history = store.history.value,
                period = StatsPeriod.WEEK,
                anchorEpochSec = nowSec,
                nowEpochSec = nowSec,
            )
        } catch (_: Exception) {
            PeriodSummary()
        } finally {
            job.cancel()
        }
    }
}

@Composable
private fun RadarStatsWidgetContent(
    summary: PeriodSummary,
    lang: String,
    isUz: Boolean,
    onTapAction: androidx.glance.action.Action,
) {
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .background(WidgetPalette.surface)
            .cornerRadius(20.dp)
            .clickable(onTapAction)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Заголовок + бейдж рейтинга
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = GlanceModifier.defaultWeight()) {
                Text(
                    text = "RadarMap",
                    style = TextStyle(
                        color = WidgetPalette.accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
                Text(
                    text = if (isUz) "Haftalik natija" else "Итоги недели",
                    style = TextStyle(
                        color = WidgetPalette.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
            }
            val ratingVal = summary.rating
            val ratingText = ratingVal?.toString() ?: "—"
            val ratingColor = when {
                ratingVal == null -> WidgetPalette.quietFill
                ratingVal >= GOOD_RATING_THRESHOLD -> WidgetPalette.success
                else -> WidgetPalette.accentFill
            }
            Box(
                modifier = GlanceModifier
                    .background(ratingColor)
                    .cornerRadius(12.dp)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = ratingText,
                    style = TextStyle(
                        color = if (ratingVal == null) WidgetPalette.textSecondary else WidgetPalette.white,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
            }
        }

        Spacer(modifier = GlanceModifier.height(10.dp))

        // Основные метрики недели
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatsMetricColumn(
                value = if (summary.isEmpty) {
                    if (isUz) "0 km" else "0 км"
                } else {
                    RadarFormatting.distance(summary.distance, lang)
                },
                label = if (isUz) "Masofa" else "Пробег",
                valueColor = WidgetPalette.textPrimary,
                modifier = GlanceModifier.defaultWeight(),
            )
            Spacer(modifier = GlanceModifier.width(8.dp))
            StatsMetricColumn(
                value = summary.cleanPasses.toString(),
                label = if (isUz) "Toza kameralar" else "Чистых камер",
                valueColor = WidgetPalette.success,
                modifier = GlanceModifier.defaultWeight(),
            )
            Spacer(modifier = GlanceModifier.width(8.dp))
            val hasRisk = summary.fineRisk > 0.0
            StatsMetricColumn(
                value = if (hasRisk) RadarFormatting.money(summary.fineRisk, lang) else "0",
                label = if (hasRisk) {
                    if (isUz) "Jarima xavfi" else "Риск штрафа"
                } else {
                    if (isUz) "Jarimasiz" else "Без штрафов"
                },
                valueColor = if (hasRisk) WidgetPalette.danger else WidgetPalette.success,
                modifier = GlanceModifier.defaultWeight(),
            )
        }
    }
}

@Composable
private fun StatsMetricColumn(
    value: String,
    label: String,
    valueColor: androidx.glance.unit.ColorProvider,
    modifier: GlanceModifier = GlanceModifier,
) {
    Column(
        modifier = modifier
            .background(WidgetPalette.quietFill)
            .cornerRadius(12.dp)
            .padding(horizontal = 8.dp, vertical = 7.dp),
    ) {
        Text(
            text = value,
            style = TextStyle(
                color = valueColor,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
        )
        Text(
            text = label,
            style = TextStyle(
                color = WidgetPalette.textSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Normal,
            ),
            maxLines = 1,
        )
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
