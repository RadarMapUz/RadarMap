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
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSpace
import java.util.Locale

/**
 * Виджет «На работу / Домой»: медианное время в пути и направление,
 * периодически обновляемый через `CommuteRefreshWorker`.
 * Нажатие открывает `radarmap://work` или `radarmap://home`.
 */
class RadarCommuteWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val settingsSnap = WidgetSupport.loadSettingsSnapshot(context)
        val lang = WidgetSupport.languageCode(settingsSnap.language)
        val isUz = RadarFormatting.isUzbek(lang)

        val snapshot = CommuteCache.load(context) ?: CommuteRefreshWorker.computeCommuteSnapshot(context).also {
            CommuteCache.save(context, it)
        }
        val host = if (snapshot.isToWork) "work" else "home"
        val targetIntent = WidgetSupport.trustedDeepLinkIntent(context, host)

        provideContent {
            RadarCommuteWidgetContent(
                snapshot = snapshot,
                lang = lang,
                isUz = isUz,
                onTapAction = actionStartActivity(targetIntent),
            )
        }
    }
}

@Composable
private fun RadarCommuteWidgetContent(
    snapshot: CommuteSnapshot,
    lang: String,
    isUz: Boolean,
    onTapAction: androidx.glance.action.Action,
) {
    val directionTitle = if (snapshot.isToWork) {
        if (isUz) "Ishga" else "На работу"
    } else {
        if (isUz) "Uyga" else "Домой"
    }

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .background(WidgetPalette.surface)
            .cornerRadius(RadarRadius.cornerPanel)
            .clickable(onTapAction)
            .padding(RadarSpace.edge),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = directionTitle,
                style = TextStyle(
                    color = WidgetPalette.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight(),
            )
            Box(
                modifier = GlanceModifier
                    .background(WidgetPalette.accentFill)
                    .cornerRadius(RadarRadius.cornerSmall)
                    .padding(horizontal = RadarSpace.gap, vertical = RadarSpace.tight),
            ) {
                Text(
                    text = if (isUz) "Marshrut" else "Маршрут",
                    style = TextStyle(
                        color = WidgetPalette.white,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
            }
        }

        Spacer(modifier = GlanceModifier.height(RadarSpace.gap))

        if (!snapshot.hasHomeAndWork || snapshot.medianSeconds == null) {
            Text(
                text = if (isUz) "Uy va ishni belgilang" else "Укажите Дом и Работу",
                style = TextStyle(
                    color = WidgetPalette.accent,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 2,
            )
            Spacer(modifier = GlanceModifier.height(RadarSpace.tight))
            Text(
                text = if (isUz) "Yana → Mening joylarim" else "Ещё → Мои места",
                style = TextStyle(
                    color = WidgetPalette.textSecondary,
                    fontSize = 12.sp,
                ),
                maxLines = 1,
            )
        } else {
            val durationStr = RadarFormatting.duration(snapshot.medianSeconds, lang)
            Text(
                text = if (snapshot.sampleCount > 0) durationStr else "~$durationStr",
                style = TextStyle(
                    color = WidgetPalette.textPrimary,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
            )
            Spacer(modifier = GlanceModifier.height(RadarSpace.tight))
            val subtitle = when {
                snapshot.typicalDepartureMinute != null -> {
                    val h = snapshot.typicalDepartureMinute / 60
                    val m = snapshot.typicalDepartureMinute % 60
                    val clock = String.format(Locale.US, "%02d:%02d", h, m)
                    if (isUz) "Odatda $clock da · ${snapshot.sampleCount} safar"
                    else "Обычно в $clock · ${snapshot.sampleCount} поездок"
                }
                else -> {
                    if (isUz) "Taxminiy vaqt · boshlash uchun bosing"
                    else "Оценка времени · нажмите для старта"
                }
            }
            Text(
                text = subtitle,
                style = TextStyle(
                    color = WidgetPalette.textSecondary,
                    fontSize = 12.sp,
                ),
                maxLines = 1,
            )
        }
    }
}

class RadarCommuteWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = RadarCommuteWidget()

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
