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
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import uz.radarmap.designsystem.RadarFormatting

/**
 * Компактный 2×1 виджет быстрого старта поездки:
 * большая жёлтая кнопка «Поехать» (`radarmap://trip`) + кнопка «Радар!» (`radarmap://report`).
 */
class StartTripWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val settingsSnap = WidgetSupport.loadSettingsSnapshot(context)
        val lang = WidgetSupport.languageCode(settingsSnap.language)
        val isUz = RadarFormatting.isUzbek(lang)

        val tripIntent = WidgetSupport.trustedDeepLinkIntent(context, "trip")
        val reportIntent = WidgetSupport.trustedDeepLinkIntent(context, "report")

        provideContent {
            StartTripWidgetContent(
                isUz = isUz,
                onStartTrip = actionStartActivity(tripIntent),
                onReportRadar = actionStartActivity(reportIntent),
            )
        }
    }
}

@Composable
private fun StartTripWidgetContent(
    isUz: Boolean,
    onStartTrip: androidx.glance.action.Action,
    onReportRadar: androidx.glance.action.Action,
) {
    Row(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .background(WidgetPalette.surface)
            .cornerRadius(20.dp)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Главная жёлтая CTA-кнопка «Поехать» (Палитра А)
        Box(
            modifier = GlanceModifier
                .defaultWeight()
                .fillMaxHeight()
                .background(WidgetPalette.action)
                .cornerRadius(14.dp)
                .clickable(onStartTrip)
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (isUz) "Ketdik" else "Поехать",
                style = TextStyle(
                    color = WidgetPalette.onAction,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                ),
                maxLines = 1,
            )
        }

        Spacer(modifier = GlanceModifier.width(8.dp))

        // Кнопка мгновенной отметки радара «Радар!»
        Box(
            modifier = GlanceModifier
                .defaultWeight()
                .fillMaxHeight()
                .background(WidgetPalette.dangerFill)
                .cornerRadius(14.dp)
                .clickable(onReportRadar)
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (isUz) "Radar!" else "Радар!",
                style = TextStyle(
                    color = WidgetPalette.white,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                ),
                maxLines = 1,
            )
        }
    }
}

class StartTripWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = StartTripWidget()
}
