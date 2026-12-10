package uz.radarmap

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import uz.radarmap.data.AppLanguage
import uz.radarmap.designsystem.CameraCoinIcon
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarGlyphIcon
import uz.radarmap.designsystem.RadarMapTheme
import uz.radarmap.designsystem.RadarSpace
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.SecondaryButton
import uz.radarmap.designsystem.SolidPanel
import uz.radarmap.domain.NavigationFlow

/**
 * Экран телефона, пока подключён Android Auto (зеркало `CarPlayHandoffView.swift`):
 * чисто чёрный OLED-фон, не рендерит вторую карту, экономит батарею и не греет телефон.
 * Все пер-тиковые поля (прибытие, камера, дистанция) изолированы в листовых Composable.
 */
@Composable
fun CarHandoffView(
    env: AppEnvironment,
    onShowPhoneMap: () -> Unit,
) {
    val settings by env.settings.state.collectAsStateWithLifecycle()
    val isTripActive by remember(env) {
        env.locationEngine.tripState.map { it.isActive }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = env.locationEngine.tripState.value.isActive)
    val isGuiding by remember(env) {
        env.locationEngine.routeState.map { it.phase == NavigationFlow.Phase.GUIDING }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = env.locationEngine.routeState.value.phase == NavigationFlow.Phase.GUIDING,
    )
    val isUz = settings.language == AppLanguage.UZ
    val lang = if (isUz) "uz" else "ru"

    // Всегда тёмная тема на чистом чёрном OLED-фоне
    RadarMapTheme(daylight = false) {
        val colors = LocalRadarColors.current
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = RadarSpace.section, vertical = RadarSpace.edge),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 360.dp),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(RadarSpace.inset))

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(RadarSpace.edge),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                    ) {
                        RadarGlyphIcon(glyph = "car", tint = colors.accent, size = 30.dp)
                        Column {
                            Text(
                                text = if (isUz) "Android Auto’da harakat" else "Едем в Android Auto",
                                style = RadarTypography.title,
                                color = colors.textPrimary,
                            )
                            Spacer(Modifier.height(RadarSpace.tight))
                            Text(
                                text = if (isUz) {
                                    "Xarita va ogohlantirishlar — mashina ekranida. Telefon dam olmoqda va qizimaydi."
                                } else {
                                    "Карта и предупреждения — на экране машины.\nТелефон отдыхает и не греется."
                                },
                                style = RadarTypography.body,
                                color = colors.textSecondary,
                            )
                        }
                    }

                    SolidPanel(modifier = Modifier.fillMaxWidth()) {
                        if (isTripActive) {
                            if (isGuiding) {
                                HandoffArrivalLeaf(env = env, lang = lang, isUz = isUz)
                                HorizontalDivider(
                                    modifier = Modifier.padding(vertical = RadarSpace.gap),
                                    color = colors.hairline,
                                )
                            }
                            HandoffCameraLeaf(env = env, lang = lang, isUz = isUz)
                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = RadarSpace.gap),
                                color = colors.hairline,
                            )
                            HandoffTripProgressLeaf(env = env, lang = lang, isUz = isUz)
                        } else {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                            ) {
                                RadarGlyphIcon(glyph = "car", tint = colors.accent, size = 22.dp)
                                Text(
                                    text = if (settings.usesMotion) {
                                        if (isUz) "Harakat boshlanganda safar o‘zi yoqiladi"
                                        else "Поездка начнётся сама, когда тронетесь"
                                    } else {
                                        if (isUz) "Mashina ekranidan safarni boshlang"
                                        else "Начните поездку кнопкой на экране машины"
                                    },
                                    style = RadarTypography.body,
                                    color = colors.textPrimary,
                                )
                            }
                        }
                    }
                }

                SecondaryButton(
                    text = if (isUz) "Telefonda xaritani ochish" else "Открыть карту на телефоне",
                    onClick = onShowPhoneMap,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun HandoffArrivalLeaf(env: AppEnvironment, lang: String, isUz: Boolean) {
    val colors = LocalRadarColors.current
    val route by env.locationEngine.routeState.collectAsStateWithLifecycle()
    val arrival = route.arrivalEpochSec
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            val dest = route.destinationLabel?.takeIf { it.isNotBlank() }
            Text(
                text = if (dest != null) {
                    if (isUz) "Yetib borish · $dest" else "Прибытие · $dest"
                } else {
                    if (isUz) "Yetib borish" else "Прибытие"
                },
                style = RadarTypography.caption,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = arrival?.let { RadarFormatting.clockTime(it) } ?: "—:—",
                style = RadarTypography.metric,
                color = colors.textPrimary,
            )
        }
        Spacer(Modifier.width(RadarSpace.gap))
        Text(
            text = "${RadarFormatting.duration(route.remainingSeconds, lang)} · ${RadarFormatting.distance(route.remainingMeters, lang)}",
            style = RadarTypography.bodyMedium,
            color = colors.textSecondary,
        )
    }
}

@Composable
private fun HandoffCameraLeaf(env: AppEnvironment, lang: String, isUz: Boolean) {
    val colors = LocalRadarColors.current
    val alert by env.locationEngine.alertState.collectAsStateWithLifecycle()
    val liveLookRevision by env.cameraStore.liveLookRevision.collectAsStateWithLifecycle()
    val cam = alert.displayCamera
    val dist = alert.distanceMeters
    if (cam != null && dist.isFinite() && dist <= 1200.0) {
        val isLiveActive = remember(cam, liveLookRevision) { cam.isActiveLiveMark() }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
        ) {
            CameraCoinIcon(
                type = cam.kind,
                size = 36.dp,
                alert = alert.isApproaching,
                dashedRim = cam.isUnconfirmedLiveMark,
                active = isLiveActive,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${RadarFormatting.cameraTypeTitle(cam.kind, lang)} · ${RadarFormatting.distance(dist, lang)}",
                    style = RadarTypography.bodyMedium,
                    color = if (alert.isApproaching) colors.danger else colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (isUz) "Ovoz oldindan ogohlantiradi" else "Голос предупредит заранее",
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
            }
        }
    } else {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
        ) {
            RadarGlyphIcon(glyph = "shield", tint = colors.success, size = 24.dp)
            Text(
                text = if (isUz) "Yaqin atrofda kameralar yo‘q" else "Камер рядом нет",
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
            )
        }
    }
}

@Composable
private fun HandoffTripProgressLeaf(env: AppEnvironment, lang: String, isUz: Boolean) {
    val colors = LocalRadarColors.current
    val trip by env.locationEngine.tripState.collectAsStateWithLifecycle()
    val startedAtSec = trip.startedAtSec
    var nowEpochSec by remember(startedAtSec) {
        mutableDoubleStateOf(System.currentTimeMillis() / 1000.0)
    }
    LaunchedEffect(startedAtSec) {
        if (startedAtSec == null) return@LaunchedEffect
        while (true) {
            delay(1_000L)
            nowEpochSec = System.currentTimeMillis() / 1000.0
        }
    }
    val elapsed = startedAtSec?.let { (nowEpochSec - it).coerceAtLeast(0.0) } ?: 0.0
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
    ) {
        Text(
            text = if (isUz) "Yo‘lda:" else "В пути:",
            style = RadarTypography.bodyMedium,
            color = colors.textSecondary,
        )
        Text(
            text = RadarFormatting.duration(elapsed, lang),
            style = RadarTypography.bodyMedium,
            fontWeight = FontWeight.Bold,
            color = colors.textPrimary,
        )
        Text("·", color = colors.textTertiary)
        Text(
            text = RadarFormatting.distance(trip.distanceMeters, lang),
            style = RadarTypography.bodyMedium,
            color = colors.textPrimary,
        )
    }
}
