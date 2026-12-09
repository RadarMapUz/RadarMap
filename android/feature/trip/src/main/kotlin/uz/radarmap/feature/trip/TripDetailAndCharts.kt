package uz.radarmap.feature.trip

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.launch
import uz.radarmap.data.AppSettings
import uz.radarmap.data.TripStore
import uz.radarmap.data.UserPlacesAndCarStore
import uz.radarmap.data.VehicleEnergy
import uz.radarmap.designsystem.CameraCoinIcon
import uz.radarmap.designsystem.ChoiceChipPill
import uz.radarmap.designsystem.CircleActionButton
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.MetricTile
import uz.radarmap.designsystem.PrimaryButton
import uz.radarmap.designsystem.QuietButton
import uz.radarmap.designsystem.RadarColors
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarGlyphIcon
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.SecondaryButton
import uz.radarmap.designsystem.SheetHeader
import uz.radarmap.designsystem.SolidPanel
import uz.radarmap.designsystem.SpeedLimitSign
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.CommuteStats
import uz.radarmap.domain.EnergyEntry
import uz.radarmap.domain.FineSchedule
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.PassVerdict
import uz.radarmap.domain.PassedCamera
import uz.radarmap.domain.TrackPoint
import uz.radarmap.domain.TripHistory
import uz.radarmap.domain.TripRecord
import uz.radarmap.domain.TripStop
import uz.radarmap.map.EngineMapSnapshot
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val RATING_GOOD_THRESHOLD = 85
private const val RATING_WARN_THRESHOLD = 65
private const val HARSH_SPEED_DELTA_KMH = 30.0
private const val PASS_MINI_MAP_RADIUS_METERS = 450.0
private const val ENERGY_CONSUMPTION_MIN_KM = 50.0
private val SPEED_REF_LINES_KMH = listOf(60, 70, 100)

internal fun ratingColor(rating: Int, colors: RadarColors): Color = when {
    rating >= RATING_GOOD_THRESHOLD -> colors.success
    rating >= RATING_WARN_THRESHOLD -> colors.warning
    else -> colors.danger
}

internal fun passVerdictColor(verdict: PassVerdict, colors: RadarColors): Color = when (verdict) {
    PassVerdict.CLEAN -> colors.success
    PassVerdict.EDGE -> colors.warning
    PassVerdict.OVER -> colors.danger
    PassVerdict.UNKNOWN -> colors.textSecondary
}

/** Верхняя панель экранов раздела «Итоги» с 48dp кнопками «Назад» и опциональным действием справа. */
@Composable
internal fun TripTopBar(
    title: String,
    subtitle: String? = null,
    onBack: () -> Unit,
    trailingAction: (@Composable () -> Unit)? = null,
) {
    val colors = LocalRadarColors.current
    Surface(
        color = colors.surface,
        border = BorderStroke(0.5.dp, colors.hairline),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircleActionButton(
                onClick = onBack,
                containerColor = colors.quietFill,
                size = 48.dp,
            ) {
                Text(
                    text = "‹",
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = RadarTypography.headline,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailingAction != null) {
                Spacer(Modifier.width(8.dp))
                trailingAction()
            }
        }
    }
}

/** Кольцо рейтинга вождения 0–100 в Compose Canvas. */
@Composable
internal fun RatingRingBadge(
    rating: Int,
    modifier: Modifier = Modifier,
    size: Dp = 74.dp,
    strokeWidth: Dp = 6.dp,
) {
    val colors = LocalRadarColors.current
    val ringColor = ratingColor(rating, colors)
    val trackColor = colors.quietFill
    val clamped = rating.coerceIn(0, 100)

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = strokeWidth.toPx()
            val inset = strokePx * 0.5f
            val arcSize = Size(this.size.width - strokePx, this.size.height - strokePx)
            drawArc(
                color = trackColor,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
            drawArc(
                color = ringColor,
                startAngle = -90f,
                sweepAngle = (clamped / 100f) * 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
        }
        Text(
            text = clamped.toString(),
            style = RadarTypography.title,
            color = ringColor,
            maxLines = 1,
        )
    }
}

/**
 * Детали одной поездки: сводка, разбор балла, оффлайн-снимок трека (`EngineMapSnapshot`),
 * интерактивный профиль скорости (`SpeedProfileChart`), камеры, остановки, шеринг и экспорт.
 */
@Composable
fun TripDetailView(
    trip: TripRecord,
    langCode: String,
    onBack: () -> Unit,
    onOpenPass: (PassedCamera) -> Unit,
    onOpenFullMap: () -> Unit,
    onShareTrip: (Bitmap?) -> Unit,
    onExportGpx: () -> Unit,
    onExportCsv: () -> Unit,
    onDeleteTrip: () -> Unit,
) {
    val context = LocalContext.current
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val speedUnit = RadarFormatting.speedUnit(langCode)

    var snapshotBitmap by remember(trip.id) { mutableStateOf<Bitmap?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }

    val trackCoords = remember(trip.id, trip.track) {
        trip.trackPoints.map { GeoPoint(it.lat, it.lon) }
    }
    val passMarkers = remember(trip.id, trip.passed) {
        trip.passed.mapNotNull { it.coordinate }
    }

    LaunchedEffect(trip.id, colors.isDaylight, langCode) {
        if (trackCoords.size >= 2) {
            snapshotBitmap = runCatching {
                EngineMapSnapshot.captureTrip(
                    context = context,
                    routeTrack = trackCoords,
                    widthPx = 960,
                    heightPx = 460,
                    isDark = !colors.isDaylight,
                    labelLanguage = langCode,
                    markers = passMarkers,
                )
            }.getOrNull()
        }
    }

    val tally = remember(trip.passed) { trip.cameraTally }
    val riskSum = remember(trip.passed) { TripHistory.fineRisk(trip.passed) }
    val harshChanges = remember(trip.track) {
        val pts = trip.trackPoints
        var count = 0
        for (i in 1 until pts.size) {
            if (abs(pts[i].speedKmh - pts[i - 1].speedKmh) > HARSH_SPEED_DELTA_KMH) count++
        }
        count
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        TripTopBar(
            title = if (uz) "Safar tafsilotlari" else "Детали поездки",
            subtitle = RadarFormatting.fullDateTime(trip.startedAtEpochSec, langCode),
            onBack = onBack,
            trailingAction = {
                QuietButton(
                    text = if (uz) "Ulashish" else "Поделиться",
                    onClick = { onShareTrip(snapshotBitmap) },
                    textColor = colors.accent,
                )
            },
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Превью карты трека (EngineMapSnapshot + фоллбэк силуэта трека)
            if (trackCoords.size >= 2 || passMarkers.isNotEmpty()) {
                item(key = "map_preview") {
                    SolidPanel(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenFullMap),
                        cornerRadius = 20.dp,
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(196.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(if (colors.isDaylight) Color(0xFFE7EEF6) else Color(0xFF18202C)),
                        ) {
                            val bmp = snapshotBitmap
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = if (uz) "Safar xaritasi" else "Карта трека поездки",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                TrackSilhouetteCanvas(
                                    points = trip.trackPoints,
                                    passes = trip.passed,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }

                            Surface(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(12.dp),
                                shape = RoundedCornerShape(12.dp),
                                color = colors.surface.copy(alpha = 0.92f),
                                border = BorderStroke(1.dp, colors.hairline),
                            ) {
                                Text(
                                    text = if (uz) "Xaritani ochish ↗" else "Открыть карту ↗",
                                    style = RadarTypography.caption,
                                    color = colors.accent,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Главная карточка метрик поездки
            item(key = "hero") {
                SolidPanel(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = RadarFormatting.distance(trip.distanceMeters, langCode),
                                style = RadarTypography.speedHud,
                                color = colors.textPrimary,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "${RadarFormatting.clockTime(trip.startedAtEpochSec)} → ${RadarFormatting.clockTime(trip.endedAtEpochSec)} · ${RadarFormatting.duration(trip.movingDuration, langCode)}",
                                style = RadarTypography.body,
                                color = colors.textSecondary,
                            )
                            if (trip.stoppedDuration >= 60.0) {
                                Text(
                                    text = if (uz) {
                                        "Toʻxtashlar: ${RadarFormatting.duration(trip.stoppedDuration, langCode)}"
                                    } else {
                                        "Остановки: ${RadarFormatting.duration(trip.stoppedDuration, langCode)}"
                                    },
                                    style = RadarTypography.caption,
                                    color = colors.textTertiary,
                                )
                            }
                        }
                        trip.score?.roundToInt()?.let { s ->
                            Spacer(Modifier.width(12.dp))
                            RatingRingBadge(rating = s)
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
                            value = "${trip.averageSpeedKmh.roundToInt()} $speedUnit",
                            label = if (uz) "Oʻrtacha" else "Средняя",
                            modifier = Modifier.weight(1f),
                        )
                        MetricTile(
                            value = "${trip.maxSpeedKmh.roundToInt()} $speedUnit",
                            label = if (uz) "Maksimum" else "Максимум",
                            modifier = Modifier.weight(1f),
                        )
                        MetricTile(
                            value = trip.camerasPassed.toString(),
                            label = if (uz) "Kameralar" else "Камер",
                            valueColor = if (tally.over > 0) colors.danger else colors.textPrimary,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    val jamSec = trip.jamSeconds
                    if ((jamSec != null && jamSec >= 60.0) || trip.batteryDropPercent != null) {
                        Spacer(Modifier.height(10.dp))
                        val extras = buildList {
                            if (jamSec != null && jamSec >= 60.0) {
                                add(
                                    if (uz) "Tirbandlikda: ${RadarFormatting.duration(jamSec, langCode)}"
                                    else "В пробках: ${RadarFormatting.duration(jamSec, langCode)}",
                                )
                            }
                            trip.batteryDropPercent?.let { drop ->
                                add(
                                    if (uz) "Batareya: −$drop%" else "Заряд батареи: −$drop%",
                                )
                            }
                        }
                        Text(
                            text = extras.joinToString(" · "),
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                        )
                    }
                }
            }

            // Разбор рейтинга поездки
            if (trip.score != null) {
                item(key = "score_breakdown") {
                    SolidPanel(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = if (uz) "Reyting tarkibi" else "Разбор балла",
                            style = RadarTypography.headline,
                            color = colors.textPrimary,
                        )
                        Spacer(Modifier.height(10.dp))
                        BreakdownRow(
                            label = if (uz) "Meʼyorda oʻtilgan kameralar" else "Камеры в лимите",
                            value = tally.clean.toString(),
                            valueColor = colors.success,
                        )
                        BreakdownRow(
                            label = if (uz) "Chegarada (+2…5 km/s)" else "На грани (+2…5 км/ч)",
                            value = tally.edge.toString(),
                            valueColor = if (tally.edge > 0) colors.warning else colors.textSecondary,
                        )
                        BreakdownRow(
                            label = if (uz) "Jarimali oshirishlar" else "Штрафуемые превышения",
                            value = tally.over.toString(),
                            valueColor = if (tally.over > 0) colors.danger else colors.textSecondary,
                        )
                        BreakdownRow(
                            label = if (uz) "Keskin tezlik oʻzgarishi" else "Резкие скачки скорости",
                            value = harshChanges.toString(),
                            valueColor = if (harshChanges > 0) colors.warning else colors.textSecondary,
                        )
                        if (riskSum > 0.0) {
                            Spacer(Modifier.height(8.dp))
                            HorizontalDivider(color = colors.hairline)
                            Spacer(Modifier.height(8.dp))
                            BreakdownRow(
                                label = if (uz) "Ehtimoliy jarima xavfi" else "Возможные штрафы",
                                value = "≈ ${RadarFormatting.money(riskSum, langCode)}",
                                valueColor = colors.danger,
                            )
                        }
                    }
                }
            }

            // Профиль скорости (интерактивный Canvas с 60/70/100 и красными зонами)
            if (trip.trackPoints.size >= 4) {
                item(key = "speed_profile") {
                    SpeedProfileChart(
                        trip = trip,
                        langCode = langCode,
                    )
                }
            }

            // Пройденные камеры
            if (trip.passed.isNotEmpty()) {
                item(key = "cameras_header") {
                    Text(
                        text = if (uz) {
                            "Oʻtilgan kameralar (${trip.passed.size})"
                        } else {
                            "Пройденные камеры (${trip.passed.size})"
                        },
                        style = RadarTypography.headline,
                        color = colors.textPrimary,
                    )
                }
                item(key = "cameras_panel") {
                    SolidPanel(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        trip.passed.forEachIndexed { idx, pass ->
                            if (idx > 0) {
                                HorizontalDivider(
                                    color = colors.hairline,
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                            }
                            PassedCameraRow(
                                pass = pass,
                                langCode = langCode,
                                onClick = { onOpenPass(pass) },
                            )
                        }
                    }
                }
            }

            // Остановки
            val stops = trip.stops.orEmpty()
            if (stops.isNotEmpty()) {
                item(key = "stops_header") {
                    Text(
                        text = if (uz) "Toʻxtashlar (${stops.size})" else "Остановки (${stops.size})",
                        style = RadarTypography.headline,
                        color = colors.textPrimary,
                    )
                }
                item(key = "stops_panel") {
                    SolidPanel(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        stops.forEachIndexed { idx, stop ->
                            if (idx > 0) {
                                HorizontalDivider(
                                    color = colors.hairline,
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                            }
                            TripStopRow(stop = stop, langCode = langCode)
                        }
                    }
                }
            }

            // Кнопки экспорта и удаления
            item(key = "actions") {
                SolidPanel(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = if (uz) "Eksport va amallar" else "Экспорт и действия",
                        style = RadarTypography.bodyMedium,
                        color = colors.textSecondary,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SecondaryButton(
                            text = "GPX",
                            onClick = onExportGpx,
                            modifier = Modifier.weight(1f),
                        )
                        SecondaryButton(
                            text = "CSV",
                            onClick = onExportCsv,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    PrimaryButton(
                        text = if (uz) "Kartochkani ulashish" else "Поделиться карточкой",
                        onClick = { onShareTrip(snapshotBitmap) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    QuietButton(
                        text = if (uz) "Safarni oʻchirish" else "Удалить поездку",
                        onClick = { confirmDelete = true },
                        textColor = colors.danger,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = {
                Text(
                    text = if (uz) "Safarni oʻchirish?" else "Удалить поездку?",
                    style = RadarTypography.headline,
                )
            },
            text = {
                Text(
                    text = if (uz) {
                        "Safar va uning davr yakunlaridagi ulushi oʻchiriladi."
                    } else {
                        "Поездка будет удалена из истории и пересчитана в дневных итогах."
                    },
                    style = RadarTypography.body,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        onDeleteTrip()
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
                TextButton(onClick = { confirmDelete = false }) {
                    Text(text = if (uz) "Bekor" else "Отмена")
                }
            },
        )
    }
}

@Composable
private fun BreakdownRow(label: String, value: String, valueColor: Color) {
    val colors = LocalRadarColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = RadarTypography.body,
            color = colors.textSecondary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = RadarTypography.bodyMedium,
            color = valueColor,
        )
    }
}

@Composable
private fun PassedCameraRow(
    pass: PassedCamera,
    langCode: String,
    onClick: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val speedColor = passVerdictColor(pass.verdict, colors)
    val fine = pass.limitKmh?.let { FineSchedule.fine(pass.speedKmh - it.toDouble()) } ?: 0.0

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 64.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CameraCoinIcon(type = pass.kind, size = 36.dp)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = pass.location.ifBlank { RadarFormatting.cameraTypeTitle(pass.kind, langCode) },
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = RadarFormatting.clockTime(pass.dateEpochSec),
                style = RadarTypography.caption,
                color = colors.textTertiary,
            )
        }
        pass.limitKmh?.let { lim ->
            Spacer(Modifier.width(8.dp))
            SpeedLimitSign(limitKmh = lim, size = 30.dp, isAssumed = pass.limitAssumed == true)
        }
        Spacer(Modifier.width(10.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = "${pass.speedKmh.roundToInt()} ${RadarFormatting.speedUnit(langCode)}",
                style = RadarTypography.bodyMedium,
                color = speedColor,
                maxLines = 1,
            )
            if (fine > 0.0 && pass.limitIsCertain) {
                val fineText = when (pass.fineOutcome) {
                    PassedCamera.FineOutcome.PENDING -> "≈ ${RadarFormatting.money(fine, langCode)}"
                    PassedCamera.FineOutcome.PAID -> if (uz) "keldi" else "пришёл"
                    PassedCamera.FineOutcome.DISMISSED -> if (uz) "kelmadi" else "не пришёл"
                }
                val fineTint = when (pass.fineOutcome) {
                    PassedCamera.FineOutcome.PENDING -> colors.danger
                    PassedCamera.FineOutcome.PAID -> colors.warning
                    PassedCamera.FineOutcome.DISMISSED -> colors.textTertiary
                }
                Text(
                    text = fineText,
                    style = RadarTypography.caption,
                    color = fineTint,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.width(6.dp))
        Text(text = "›", fontSize = 20.sp, color = colors.textTertiary)
    }
}

@Composable
private fun TripStopRow(stop: TripStop, langCode: String) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(colors.quietFill),
            contentAlignment = Alignment.Center,
        ) {
            RadarGlyphIcon(glyph = "stop", tint = colors.textSecondary, size = 18.dp)
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stop.title?.takeIf { it.isNotBlank() } ?: (if (uz) "Toʻxtash" else "Остановка"),
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${RadarFormatting.clockTime(stop.fromEpochSec)} – ${RadarFormatting.clockTime(stop.toEpochSec)}",
                style = RadarTypography.caption,
                color = colors.textSecondary,
            )
        }
        Text(
            text = RadarFormatting.duration(stop.duration, langCode),
            style = RadarTypography.bodyMedium,
            color = colors.textPrimary,
        )
    }
}

/** Силуэт GPS-трека на Compose Canvas (фоллбэк до загрузки снимка карты). */
@Composable
internal fun TrackSilhouetteCanvas(
    points: List<TrackPoint>,
    passes: List<PassedCamera>,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Canvas(modifier = modifier) {
        if (points.size < 2) return@Canvas
        var minLat = Double.POSITIVE_INFINITY
        var maxLat = Double.NEGATIVE_INFINITY
        var minLon = Double.POSITIVE_INFINITY
        var maxLon = Double.NEGATIVE_INFINITY
        for (p in points) {
            if (p.lat < minLat) minLat = p.lat
            if (p.lat > maxLat) maxLat = p.lat
            if (p.lon < minLon) minLon = p.lon
            if (p.lon > maxLon) maxLon = p.lon
        }
        val midLat = (minLat + maxLat) * 0.5
        val lonScale = cos(Math.toRadians(midLat))
        val spanLat = max(maxLat - minLat, 1e-5)
        val spanLon = max((maxLon - minLon) * lonScale, 1e-5)
        val pad = min(size.width, size.height) * 0.14f
        val scale = min((size.width - pad * 2f) / spanLon, (size.height - pad * 2f) / spanLat)

        fun project(lat: Double, lon: Double): Offset {
            val x = size.width * 0.5f + (((lon - (minLon + maxLon) * 0.5) * lonScale) * scale).toFloat()
            val y = size.height * 0.5f - ((lat - midLat) * scale).toFloat()
            return Offset(x, y)
        }

        val path = Path()
        val first = project(points.first().lat, points.first().lon)
        path.moveTo(first.x, first.y)
        for (i in 1 until points.size) {
            val pt = project(points[i].lat, points[i].lon)
            path.lineTo(pt.x, pt.y)
        }
        drawPath(
            path = path,
            color = colors.accent,
            style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )

        val last = project(points.last().lat, points.last().lon)
        drawCircle(color = Color.White, radius = 6.dp.toPx(), center = first)
        drawCircle(color = colors.success, radius = 4.dp.toPx(), center = first)
        drawCircle(color = Color.White, radius = 6.dp.toPx(), center = last)
        drawCircle(color = colors.accent, radius = 4.dp.toPx(), center = last)

        for (pass in passes) {
            val lat = pass.lat ?: continue
            val lon = pass.lon ?: continue
            val pt = project(lat, lon)
            drawCircle(color = Color.White, radius = 5.5.dp.toPx(), center = pt)
            drawCircle(color = passVerdictColor(pass.verdict, colors), radius = 4.dp.toPx(), center = pt)
        }
    }
}

private data class SpeedSample(
    val km: Double,
    val speedKmh: Double,
    val isOverspeed: Boolean,
)

private data class ProfilePassDot(
    val km: Double,
    val speedKmh: Double,
    val verdict: PassVerdict,
)

/**
 * Интерактивный график профиля скорости поездки на Compose Canvas:
 * - Линии ориентиров 60 / 70 / 100 км/ч
 * - Красные участки превышений (выше локального лимита камеры или порога > 100 км/ч)
 * - Протяжка/тап пальцем показывает точную скорость (км/ч) и отметку пути (км).
 */
@Composable
fun SpeedProfileChart(
    trip: TripRecord,
    langCode: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val density = LocalDensity.current
    val uz = RadarFormatting.isUzbek(langCode)
    val speedUnit = RadarFormatting.speedUnit(langCode)

    val (samples, passDots) = remember(trip.id, trip.track, trip.passed) {
        val pts = trip.trackPoints
        if (pts.size < 2) {
            emptyList<SpeedSample>() to emptyList<ProfilePassDot>()
        } else {
            // Привязываем камеры к ближайшему индексу трека, чтобы подсветить реальные зоны превышений
            val overspeedIndices = HashSet<Int>()
            val dots = ArrayList<ProfilePassDot>()
            val cumMeters = DoubleArray(pts.size)
            for (i in 1 until pts.size) {
                cumMeters[i] = cumMeters[i - 1] + GeoMath.fastDistance(
                    pts[i - 1].lat,
                    pts[i - 1].lon,
                    pts[i].lat,
                    pts[i].lon,
                )
            }
            for (pass in trip.passed) {
                val lat = pass.lat ?: continue
                val lon = pass.lon ?: continue
                var bestIdx = 0
                var bestDist = Double.POSITIVE_INFINITY
                for (i in pts.indices) {
                    val d = GeoMath.fastDistance(lat, lon, pts[i].lat, pts[i].lon)
                    if (d < bestDist) {
                        bestDist = d
                        bestIdx = i
                    }
                }
                dots.add(ProfilePassDot(cumMeters[bestIdx] / 1000.0, pts[bestIdx].speedKmh, pass.verdict))
                if (pass.verdict == PassVerdict.OVER) {
                    for (k in max(0, bestIdx - 2)..min(pts.lastIndex, bestIdx + 2)) {
                        overspeedIndices.add(k)
                    }
                }
            }
            val builtSamples = pts.indices.map { i ->
                val sp = pts[i].speedKmh
                val over = i in overspeedIndices || sp > (AppConfig.HIGHWAY_LIMIT_KMH + FineSchedule.TOLERANCE_KMH + 10.0)
                SpeedSample(km = cumMeters[i] / 1000.0, speedKmh = sp, isOverspeed = over)
            }
            builtSamples to dots
        }
    }

    if (samples.size < 2) return

    var selectedIndex by remember(trip.id) { mutableStateOf<Int?>(null) }
    val totalKm = max(0.1, samples.last().km)
    val maxSpeed = max(110.0, (samples.maxOfOrNull { it.speedKmh } ?: 60.0) * 1.15)
    val selectedSample = selectedIndex?.let { samples.getOrNull(it) }

    val labelTextSizePx = with(density) { 10.sp.toPx() }
    val labelPaint = remember(colors.textTertiary, labelTextSizePx) {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.argb(
                (colors.textTertiary.alpha * 255).toInt(),
                (colors.textTertiary.red * 255).toInt(),
                (colors.textTertiary.green * 255).toInt(),
                (colors.textTertiary.blue * 255).toInt(),
            )
            textSize = labelTextSizePx
            textAlign = android.graphics.Paint.Align.RIGHT
        }
    }

    SolidPanel(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (uz) "Yoʻl boʻylab tezlik" else "Скорость по маршруту",
                    style = RadarTypography.headline,
                    color = colors.textPrimary,
                )
                Text(
                    text = if (selectedSample != null) {
                        "${selectedSample.speedKmh.roundToInt()} $speedUnit · ${RadarFormatting.formatDecimal(selectedSample.km, 1, langCode)} ${if (uz) "km" else "км"}"
                    } else {
                        if (uz) "Tekshirish uchun grafik boʻylab barmoq yurgizing" else "Нажмите или проведите по графику для точной скорости"
                    },
                    style = RadarTypography.caption,
                    color = if (selectedSample != null) colors.accent else colors.textSecondary,
                )
            }
            if (selectedSample != null) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (selectedSample.isOverspeed) colors.danger.copy(alpha = 0.16f) else colors.accent.copy(alpha = 0.14f),
                ) {
                    Text(
                        text = "${selectedSample.speedKmh.roundToInt()} $speedUnit",
                        style = RadarTypography.bodyMedium,
                        color = if (selectedSample.isOverspeed) colors.danger else colors.accent,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(176.dp)
                .pointerInput(samples) {
                    detectTapGestures { offset ->
                        val chartW = (size.width - 36.dp.toPx()).coerceAtLeast(1f)
                        val frac = (offset.x / chartW).coerceIn(0f, 1f)
                        val targetKm = frac * totalKm
                        val idx = samples.indices.minByOrNull { abs(samples[it].km - targetKm) }
                        selectedIndex = if (selectedIndex == idx) null else idx
                    }
                }
                .pointerInput(samples) {
                    detectHorizontalDragGestures(
                        onDragEnd = {},
                        onHorizontalDrag = { change, _ ->
                            val chartW = (size.width - 36.dp.toPx()).coerceAtLeast(1f)
                            val frac = (change.position.x / chartW).coerceIn(0f, 1f)
                            val targetKm = frac * totalKm
                            selectedIndex = samples.indices.minByOrNull { abs(samples[it].km - targetKm) }
                        },
                    )
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val rightLabelPad = 36.dp.toPx()
                val topPad = 10.dp.toPx()
                val bottomPad = 18.dp.toPx()
                val plotW = (size.width - rightLabelPad).coerceAtLeast(1f)
                val plotH = (size.height - topPad - bottomPad).coerceAtLeast(1f)

                fun xForKm(km: Double): Float = ((km / totalKm) * plotW).toFloat().coerceIn(0f, plotW)
                fun yForSpeed(sp: Double): Float =
                    topPad + plotH - ((sp / maxSpeed) * plotH).toFloat().coerceIn(0f, plotH)

                val dashEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)

                // Линии ориентиров 60 / 70 / 100 км/ч
                for (ref in SPEED_REF_LINES_KMH) {
                    if (ref <= maxSpeed) {
                        val y = yForSpeed(ref.toDouble())
                        drawLine(
                            color = colors.hairline,
                            start = Offset(0f, y),
                            end = Offset(plotW, y),
                            strokeWidth = 1.dp.toPx(),
                            pathEffect = dashEffect,
                        )
                        drawContext.canvas.nativeCanvas.drawText(
                            ref.toString(),
                            size.width - 2.dp.toPx(),
                            y + labelTextSizePx * 0.35f,
                            labelPaint,
                        )
                    }
                }

                // Область под кривой
                val areaPath = Path().apply {
                    moveTo(xForKm(samples.first().km), topPad + plotH)
                    for (s in samples) {
                        lineTo(xForKm(s.km), yForSpeed(s.speedKmh))
                    }
                    lineTo(xForKm(samples.last().km), topPad + plotH)
                    close()
                }
                drawPath(path = areaPath, color = colors.accent.copy(alpha = 0.14f))

                // Сегменты линии: синие в норме, красные на участках превышений
                val strokePx = 2.5.dp.toPx()
                for (i in 1 until samples.size) {
                    val a = samples[i - 1]
                    val b = samples[i]
                    val isRed = a.isOverspeed || b.isOverspeed
                    val ax = xForKm(a.km)
                    val ay = yForSpeed(a.speedKmh)
                    val bx = xForKm(b.km)
                    val by = yForSpeed(b.speedKmh)
                    if (isRed) {
                        val redArea = Path().apply {
                            moveTo(ax, topPad + plotH)
                            lineTo(ax, ay)
                            lineTo(bx, by)
                            lineTo(bx, topPad + plotH)
                            close()
                        }
                        drawPath(redArea, color = colors.danger.copy(alpha = 0.18f))
                    }
                    drawLine(
                        color = if (isRed) colors.danger else colors.accent,
                        start = Offset(ax, ay),
                        end = Offset(bx, by),
                        strokeWidth = strokePx,
                        cap = StrokeCap.Round,
                    )
                }

                // Точки проездов камер
                for (dot in passDots) {
                    val cx = xForKm(dot.km)
                    val cy = yForSpeed(dot.speedKmh)
                    val tint = passVerdictColor(dot.verdict, colors)
                    if (dot.verdict == PassVerdict.OVER) {
                        drawCircle(color = colors.surface, radius = 6.dp.toPx(), center = Offset(cx, cy))
                        drawCircle(color = tint, radius = 4.5.dp.toPx(), center = Offset(cx, cy))
                    } else {
                        drawCircle(color = colors.surface, radius = 5.dp.toPx(), center = Offset(cx, cy))
                        drawCircle(
                            color = tint,
                            radius = 4.dp.toPx(),
                            center = Offset(cx, cy),
                            style = Stroke(width = 2.dp.toPx()),
                        )
                    }
                }

                // Инспекционная линейка
                selectedSample?.let { sel ->
                    val sx = xForKm(sel.km)
                    val sy = yForSpeed(sel.speedKmh)
                    drawLine(
                        color = colors.textPrimary.copy(alpha = 0.65f),
                        start = Offset(sx, topPad),
                        end = Offset(sx, topPad + plotH),
                        strokeWidth = 1.5.dp.toPx(),
                        pathEffect = dashEffect,
                    )
                    drawCircle(color = colors.surface, radius = 7.dp.toPx(), center = Offset(sx, sy))
                    drawCircle(
                        color = if (sel.isOverspeed) colors.danger else colors.accent,
                        radius = 5.dp.toPx(),
                        center = Offset(sx, sy),
                    )
                }
            }
        }

        // Подпись оси X + легенда
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(text = "0 ${if (uz) "km" else "км"}", style = RadarTypography.caption, color = colors.textTertiary)
            Text(
                text = "${RadarFormatting.formatDecimal(totalKm * 0.5, 1, langCode)} ${if (uz) "km" else "км"}",
                style = RadarTypography.caption,
                color = colors.textTertiary,
            )
            Text(
                text = "${RadarFormatting.formatDecimal(totalKm, 1, langCode)} ${if (uz) "km" else "км"}",
                style = RadarTypography.caption,
                color = colors.textTertiary,
            )
        }
    }
}

/**
 * Детали проезда конкретной камеры: знак ограничения, честная пометка о поле/оценке лимита,
 * глубина торможения и переключение исхода штрафа («Ожидается / Штраф пришёл / Не пришёл»).
 */
@Composable
fun PassDetailView(
    pass: PassedCamera,
    trip: TripRecord,
    tripStore: TripStore,
    langCode: String,
    onBack: () -> Unit,
    onOpenFullMap: () -> Unit,
    onOpenFines: () -> Unit,
) {
    val context = LocalContext.current
    val colors = LocalRadarColors.current
    val scope = rememberCoroutineScope()
    val uz = RadarFormatting.isUzbek(langCode)
    val speedUnit = RadarFormatting.speedUnit(langCode)

    // Живая версия проезда из хранилища — отметка штрафа обновляется мгновенно
    val history by tripStore.history.collectAsState()
    val livePass = remember(history, trip.id, pass.id) {
        history.firstOrNull { it.id == trip.id }?.passed?.firstOrNull { it.id == pass.id } ?: pass
    }

    var miniMapBitmap by remember(livePass.id) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(livePass.id, colors.isDaylight, langCode) {
        val camCoord = livePass.coordinate
        if (camCoord != null) {
            val nearTrack = trip.trackPoints
                .filter { GeoMath.fastDistance(it.lat, it.lon, camCoord.lat, camCoord.lon) <= PASS_MINI_MAP_RADIUS_METERS }
                .map { GeoPoint(it.lat, it.lon) }
            val trackToUse = if (nearTrack.size >= 2) nearTrack else trip.trackPoints.map { GeoPoint(it.lat, it.lon) }
            miniMapBitmap = runCatching {
                EngineMapSnapshot.captureTrip(
                    context = context,
                    routeTrack = trackToUse.ifEmpty { listOf(camCoord) },
                    widthPx = 900,
                    heightPx = 380,
                    isDark = !colors.isDaylight,
                    labelLanguage = langCode,
                    markers = listOf(camCoord),
                )
            }.getOrNull()
        }
    }

    val over = livePass.overLimitKmh
    val estimatedFine = over?.let { FineSchedule.fine(it) } ?: 0.0
    val brvTier = over?.let { FineSchedule.brvMultiplier(it) } ?: 0
    val speedColor = passVerdictColor(livePass.verdict, colors)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        TripTopBar(
            title = if (uz) "Kamera oʻtishi" else "Проезд камеры",
            subtitle = RadarFormatting.fullDateTime(livePass.dateEpochSec, langCode),
            onBack = onBack,
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Заголовок камеры
            SolidPanel(modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CameraCoinIcon(type = livePass.kind, size = 48.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = livePass.location.ifBlank { RadarFormatting.cameraTypeTitle(livePass.kind, langCode) },
                            style = RadarTypography.headline,
                            color = colors.textPrimary,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = RadarFormatting.cameraTypeTitle(livePass.kind, langCode),
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                        )
                    }
                }
            }

            if (livePass.silent == true) {
                SolidPanel(
                    modifier = Modifier.fillMaxWidth(),
                    containerColor = colors.warning.copy(alpha = 0.14f),
                ) {
                    Text(
                        text = if (uz) {
                            "Ilova bu kamera haqida ogohlantirmagan"
                        } else {
                            "Приложение промолчало об этой камере"
                        },
                        style = RadarTypography.bodyMedium,
                        color = colors.warning,
                    )
                }
            }

            // Мини-карта вокруг камеры
            if (livePass.coordinate != null) {
                SolidPanel(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenFullMap),
                    contentPadding = PaddingValues(0.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(164.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(if (colors.isDaylight) Color(0xFFE7EEF6) else Color(0xFF18202C)),
                    ) {
                        val bmp = miniMapBitmap
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            TrackSilhouetteCanvas(
                                points = trip.trackPoints,
                                passes = listOf(livePass),
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Surface(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(10.dp),
                            shape = RoundedCornerShape(10.dp),
                            color = colors.surface.copy(alpha = 0.92f),
                        ) {
                            Text(
                                text = if (uz) "Xaritada koʻrish ↗" else "Открыть на карте ↗",
                                style = RadarTypography.caption,
                                color = colors.accent,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }

            // Карточка скорости и лимита
            SolidPanel(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (uz) "Oʻtish tezligi" else "Скорость проезда",
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                        )
                        Text(
                            text = "${livePass.speedKmh.roundToInt()} $speedUnit",
                            style = RadarTypography.alertHero,
                            color = speedColor,
                        )
                        if (over != null) {
                            val deltaInt = over.roundToInt()
                            val deltaLabel = when {
                                deltaInt > 0 -> "+$deltaInt $speedUnit"
                                deltaInt == 0 -> if (uz) "Meʼyorda" else "Точно в лимите"
                                else -> "${RadarFormatting.signed(deltaInt)} $speedUnit"
                            }
                            Text(
                                text = deltaLabel,
                                style = RadarTypography.bodyMedium,
                                color = speedColor,
                            )
                        }
                    }
                    livePass.limitKmh?.let { lim ->
                        SpeedLimitSign(
                            limitKmh = lim,
                            size = 64.dp,
                            isAssumed = livePass.limitAssumed == true,
                        )
                    }
                }

                // Честные пояснения по лимиту
                if (livePass.limitWasFloored) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = if (uz) {
                            "Yoʻl cheklovi ${livePass.roadLimitKmh} km/s, lekin Qoidalarga koʻra kameralar ${AppConfig.ENFORCED_LIMIT_FLOOR_KMH} km/s dan pastda jarima solmaydi."
                        } else {
                            "Лимит дороги — ${livePass.roadLimitKmh} км/ч, но по правилам фиксации камеры не штрафуют ниже ${AppConfig.ENFORCED_LIMIT_FLOOR_KMH} км/ч."
                        },
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                    )
                }
                if (livePass.limitAssumed == true) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = if (uz) {
                            "Cheklov yoʻl toifasiga koʻra taxmin qilingan — ehtimoliy jarima summasi hisoblanmaydi."
                        } else {
                            "Лимит оценён по классу дороги (не подтверждён знаком) — возможный штраф по нему не начисляется."
                        },
                        style = RadarTypography.caption,
                        color = colors.warning,
                    )
                }

                // Глубина торможения после камеры
                val afterSpeed = livePass.speedAfterKmh
                val brakeDelta = livePass.brakeDepthKmh
                if (afterSpeed != null && brakeDelta != null) {
                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(color = colors.hairline)
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (uz) "Kameradan keyingi tezlik" else "Скорость после камеры",
                                style = RadarTypography.bodyMedium,
                                color = colors.textPrimary,
                            )
                            Text(
                                text = if (brakeDelta < -3.0) {
                                    if (uz) "Tormozlash chuqurligi" else "Сбросили скорость после фиксации"
                                } else {
                                    if (uz) "Barqaror tezlikda oʻtildi" else "Проехали ровным темпом"
                                },
                                style = RadarTypography.caption,
                                color = colors.textSecondary,
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = "${afterSpeed.roundToInt()} $speedUnit",
                                style = RadarTypography.bodyMedium,
                                color = colors.textPrimary,
                            )
                            Text(
                                text = "${RadarFormatting.signed(brakeDelta.roundToInt())} $speedUnit",
                                style = RadarTypography.caption,
                                color = if (brakeDelta < -5.0) colors.accent else colors.textSecondary,
                            )
                        }
                    }
                }
            }

            // Блок судьбы штрафа
            if (estimatedFine > 0.0 && livePass.limitIsCertain) {
                SolidPanel(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (uz) "Ehtimoliy jarima ($brvTier BHM)" else "Возможный штраф ($brvTier БРВ)",
                                style = RadarTypography.bodyMedium,
                                color = colors.textSecondary,
                            )
                            Text(
                                text = livePass.paidAmount?.let { RadarFormatting.money(it, langCode) }
                                    ?: "≈ ${RadarFormatting.money(estimatedFine, langCode)}",
                                style = RadarTypography.metric,
                                color = when (livePass.fineOutcome) {
                                    PassedCamera.FineOutcome.PENDING -> colors.danger
                                    PassedCamera.FineOutcome.PAID -> colors.warning
                                    PassedCamera.FineOutcome.DISMISSED -> colors.textTertiary
                                },
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))

                    if (livePass.fineReceiptId != null) {
                        Text(
                            text = if (uz) {
                                "Qaror «Jarimalar» boʻlimida saqlangan va ushbu oʻtishga bogʻlangan."
                            } else {
                                "Постановление внесено и связано с этим проездом в разделе «Штрафы»."
                            },
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                        )
                        Spacer(Modifier.height(10.dp))
                        SecondaryButton(
                            text = if (uz) "Jarimalarni ochish" else "Открыть «Штрафы»",
                            onClick = onOpenFines,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Text(
                            text = if (uz) "Jarima holati" else "Исход штрафа",
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ChoiceChipPill(
                                label = if (uz) "Kutilmoqda" else "Ожидается",
                                selected = livePass.fineOutcome == PassedCamera.FineOutcome.PENDING,
                                onClick = {
                                    scope.launch {
                                        tripStore.setFineOutcome(
                                            tripId = trip.id,
                                            passId = livePass.id,
                                            outcome = PassedCamera.FineOutcome.PENDING,
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp),
                            )
                            ChoiceChipPill(
                                label = if (uz) "Keldi" else "Пришёл",
                                selected = livePass.fineOutcome == PassedCamera.FineOutcome.PAID,
                                onClick = {
                                    scope.launch {
                                        tripStore.setFineOutcome(
                                            tripId = trip.id,
                                            passId = livePass.id,
                                            outcome = PassedCamera.FineOutcome.PAID,
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp),
                            )
                            ChoiceChipPill(
                                label = if (uz) "Kelmadi" else "Не пришёл",
                                selected = livePass.fineOutcome == PassedCamera.FineOutcome.DISMISSED,
                                onClick = {
                                    scope.launch {
                                        tripStore.setFineOutcome(
                                            tripId = trip.id,
                                            passId = livePass.id,
                                            outcome = PassedCamera.FineOutcome.DISMISSED,
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Журнал заправок и зарядок (`EnergyEntry`): траты за месяц, средний расход по одометру,
 * список записей по месяцам и форма добавления/редактирования.
 */
@Composable
fun EnergyJournalView(
    userStore: UserPlacesAndCarStore,
    settings: AppSettings,
    langCode: String,
    onBack: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val scope = rememberCoroutineScope()
    val uz = RadarFormatting.isUzbek(langCode)

    val entries by userStore.energyEntries.collectAsState()
    val appState by settings.state.collectAsState()

    var editingEntry by remember { mutableStateOf<EnergyEntry?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }

    val zone = ZoneId.systemDefault()
    val currentMonth = remember { YearMonth.now(zone) }
    val monthEntries = remember(entries, currentMonth) {
        entries.filter {
            YearMonth.from(Instant.ofEpochSecond(it.dateEpochSec.toLong()).atZone(zone)) == currentMonth
        }
    }
    val monthSpend = remember(monthEntries) { monthEntries.sumOf { it.totalSum } }
    val monthVolume = remember(monthEntries) { monthEntries.sumOf { it.volume } }

    // Средний расход на 100 км по парам записей с указанным пробегом
    val avgConsumption = remember(entries) {
        val byKind = entries.filter { it.odometerKm != null && it.volume > 0.0 }
            .groupBy { it.energyKind }
        byKind.entries.mapNotNull { (kind, list) ->
            val sorted = list.sortedBy { it.odometerKm }
            if (sorted.size < 2) return@mapNotNull null
            val distKm = (sorted.last().odometerKm ?: 0.0) - (sorted.first().odometerKm ?: 0.0)
            if (distKm < ENERGY_CONSUMPTION_MIN_KM) return@mapNotNull null
            val volUsed = sorted.drop(1).sumOf { it.volume }
            if (volUsed <= 0.0) return@mapNotNull null
            Triple(kind, volUsed / distKm * 100.0, distKm)
        }
    }

    val groupedByMonth = remember(entries) {
        entries.groupBy {
            YearMonth.from(Instant.ofEpochSecond(it.dateEpochSec.toLong()).atZone(zone))
        }.entries.sortedByDescending { it.key }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        TripTopBar(
            title = if (uz) "Yonilgʻi va quvvat jurnali" else "Журнал заправок",
            subtitle = if (uz) "${entries.size} ta yozuv" else "${entries.size} записей",
            onBack = onBack,
            trailingAction = {
                SecondaryButton(
                    text = if (uz) "+ Yozish" else "+ Записать",
                    onClick = {
                        editingEntry = null
                        showAddDialog = true
                    },
                )
            },
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "summary") {
                SolidPanel(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = if (uz) "Shu oydagi xarajatlar" else "Расходы за этот месяц",
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = RadarFormatting.money(monthSpend, langCode),
                        style = RadarTypography.metric,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = if (uz) {
                            "${monthEntries.size} ta yozuv · jami ${RadarFormatting.formatDecimal(monthVolume, 1, langCode)}"
                        } else {
                            "Записей: ${monthEntries.size} · объём ${RadarFormatting.formatDecimal(monthVolume, 1, langCode)}"
                        },
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                    )

                    if (avgConsumption.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        HorizontalDivider(color = colors.hairline)
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = if (uz) "Haqiqiy oʻrtacha sarf" else "Средний расход по одометру",
                            style = RadarTypography.bodyMedium,
                            color = colors.textPrimary,
                        )
                        Spacer(Modifier.height(6.dp))
                        for ((kind, per100, distKm) in avgConsumption) {
                            val unit = energyUnit(kind, uz)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "${energyKindTitle(kind, uz)} (${distKm.roundToInt()} ${if (uz) "km" else "км"})",
                                    style = RadarTypography.body,
                                    color = colors.textSecondary,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "${RadarFormatting.formatDecimal(per100, 1, langCode)} $unit/100",
                                    style = RadarTypography.bodyMedium,
                                    color = colors.accent,
                                )
                            }
                        }
                    }
                }
            }

            if (entries.isEmpty()) {
                item(key = "empty") {
                    SolidPanel(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = if (uz) "Yozuvlar hali yoʻq" else "Записей пока нет",
                            style = RadarTypography.headline,
                            color = colors.textPrimary,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = if (uz) {
                                "Yonilgʻi quyish yoki quvvatlashni yozib boring — oylik xarajat va 100 km ga oʻrtacha sarf hisoblanadi."
                            } else {
                                "Добавьте две заправки или зарядки с пробегом — появится средний расход и учёт трат по месяцам."
                            },
                            style = RadarTypography.body,
                            color = colors.textSecondary,
                        )
                        Spacer(Modifier.height(14.dp))
                        PrimaryButton(
                            text = if (uz) "Birinchi yozuvni qoʻshish" else "Добавить запись",
                            onClick = {
                                editingEntry = null
                                showAddDialog = true
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            } else {
                groupedByMonth.forEach { (ym, monthList) ->
                    val monthTitle = ym.atDay(1).format(
                        DateTimeFormatter.ofPattern("LLLL yyyy", RadarFormatting.decimalLocale(langCode)),
                    ).replaceFirstChar { it.uppercaseChar() }
                    val mSum = monthList.sumOf { it.totalSum }
                    item(key = "mh_$ym") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = monthTitle,
                                style = RadarTypography.bodyMedium,
                                color = colors.textSecondary,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = RadarFormatting.money(mSum, langCode),
                                style = RadarTypography.bodyMedium,
                                color = colors.textPrimary,
                            )
                        }
                    }
                    item(key = "ml_$ym") {
                        SolidPanel(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(0.dp),
                        ) {
                            monthList.forEachIndexed { idx, entry ->
                                if (idx > 0) {
                                    HorizontalDivider(
                                        color = colors.hairline,
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                    )
                                }
                                EnergyEntryRow(
                                    entry = entry,
                                    langCode = langCode,
                                    onClick = {
                                        editingEntry = entry
                                        showAddDialog = true
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        EnergyEntryEditorDialog(
            initial = editingEntry,
            defaultEnergy = appState.vehicleEnergy,
            langCode = langCode,
            onDismiss = { showAddDialog = false },
            onSave = { entry ->
                scope.launch { userStore.addOrUpdateEnergy(entry) }
                showAddDialog = false
            },
            onDelete = editingEntry?.let { target ->
                {
                    scope.launch { userStore.removeEnergy(target.id) }
                    showAddDialog = false
                }
            },
        )
    }
}

@Composable
private fun EnergyEntryRow(
    entry: EnergyEntry,
    langCode: String,
    onClick: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val glyph = when (entry.energyKind) {
        "methane" -> "cng"
        "propane" -> "lpg"
        "electric" -> "charging"
        else -> "fuel"
    }
    val tint = if (entry.energyKind == "electric") colors.accent else colors.warning

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 64.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(tint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            RadarGlyphIcon(glyph = glyph, tint = tint, size = 20.dp)
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = energyKindTitle(entry.energyKind, uz),
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
            )
            val details = buildList {
                add(RadarFormatting.fullDateTime(entry.dateEpochSec, langCode))
                add("${RadarFormatting.formatDecimal(entry.volume, 1, langCode)} ${energyUnit(entry.energyKind, uz)}")
                entry.odometerKm?.let { add("${it.roundToInt()} ${if (uz) "km" else "км"}") }
                entry.stationName?.takeIf { it.isNotBlank() }?.let { add(it) }
            }
            Text(
                text = details.joinToString(" · "),
                style = RadarTypography.caption,
                color = colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = RadarFormatting.money(entry.totalSum, langCode),
            style = RadarTypography.bodyMedium,
            color = colors.textPrimary,
        )
    }
}

@Composable
private fun EnergyEntryEditorDialog(
    initial: EnergyEntry?,
    defaultEnergy: VehicleEnergy,
    langCode: String,
    onDismiss: () -> Unit,
    onSave: (EnergyEntry) -> Unit,
    onDelete: (() -> Unit)?,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)

    val defaultKind = initial?.energyKind ?: when (defaultEnergy) {
        VehicleEnergy.CNG -> "methane"
        VehicleEnergy.LPG -> "propane"
        VehicleEnergy.ELECTRIC -> "electric"
        else -> "gasoline"
    }

    var kind by remember(initial?.id) { mutableStateOf(defaultKind) }
    var volumeText by remember(initial?.id) {
        mutableStateOf(
            initial?.volume?.let { RadarFormatting.formatDecimal(it, 1, langCode).replace('\u00A0', ' ').trim() } ?: "",
        )
    }
    var totalText by remember(initial?.id) { mutableStateOf(initial?.totalSum?.roundToInt()?.toString() ?: "") }
    var odometerText by remember(initial?.id) { mutableStateOf(initial?.odometerKm?.roundToInt()?.toString() ?: "") }
    var stationText by remember(initial?.id) { mutableStateOf(initial?.stationName.orEmpty()) }

    val parsedVolume = volumeText.replace(',', '.').replace(" ", "").toDoubleOrNull()
    val parsedSum = totalText.filter { it.isDigit() }.toDoubleOrNull()
    val canSave = parsedVolume != null && parsedVolume > 0.0 && parsedSum != null && parsedSum >= 0.0

    Dialog(onDismissRequest = onDismiss) {
        SolidPanel(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 22.dp,
            contentPadding = PaddingValues(18.dp),
        ) {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                SheetHeader(
                    title = if (initial == null) {
                        if (uz) "Yangi yozuv" else "Новая запись"
                    } else {
                        if (uz) "Yozuvni tahrirlash" else "Редактировать запись"
                    },
                    onClose = onDismiss,
                )

                val kinds = listOf("gasoline", "methane", "propane", "electric")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    kinds.take(2).forEach { k ->
                        ChoiceChipPill(
                            label = energyKindTitle(k, uz),
                            selected = kind == k,
                            onClick = { kind = k },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 44.dp),
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    kinds.drop(2).forEach { k ->
                        ChoiceChipPill(
                            label = energyKindTitle(k, uz),
                            selected = kind == k,
                            onClick = { kind = k },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 44.dp),
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))

                OutlinedTextField(
                    value = volumeText,
                    onValueChange = { volumeText = it },
                    label = { Text("${if (uz) "Hajm" else "Объём"} (${energyUnit(kind, uz)})") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = totalText,
                    onValueChange = { totalText = it.filter { ch -> ch.isDigit() || ch == ' ' } },
                    label = { Text(if (uz) "Summa (soʻm)" else "Сумма (сум)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = odometerText,
                    onValueChange = { odometerText = it.filter { ch -> ch.isDigit() } },
                    label = { Text(if (uz) "Odometr, km (ixtiyoriy)" else "Пробег, км (необязательно)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = stationText,
                    onValueChange = { stationText = it },
                    label = { Text(if (uz) "Shoxobcha nomi (ixtiyoriy)" else "АЗС / станция (необязательно)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(16.dp))
                PrimaryButton(
                    text = if (uz) "Saqlash" else "Сохранить",
                    enabled = canSave,
                    onClick = {
                        val vol = parsedVolume ?: return@PrimaryButton
                        val sum = parsedSum ?: return@PrimaryButton
                        val odo = odometerText.filter { it.isDigit() }.toDoubleOrNull()
                        val entry = EnergyEntry(
                            id = initial?.id ?: UUID.randomUUID().toString(),
                            dateEpochSec = initial?.dateEpochSec ?: (System.currentTimeMillis() / 1000.0),
                            energyKind = kind,
                            volume = vol,
                            totalSum = sum,
                            odometerKm = odo,
                            stationName = stationText.trim().takeIf { it.isNotEmpty() },
                        )
                        onSave(entry)
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (onDelete != null) {
                    Spacer(Modifier.height(8.dp))
                    QuietButton(
                        text = if (uz) "Yozuvni oʻchirish" else "Удалить запись",
                        onClick = onDelete,
                        textColor = colors.danger,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

private fun energyKindTitle(kind: String, uz: Boolean): String = when (kind) {
    "methane" -> if (uz) "Metan" else "Метан"
    "propane" -> if (uz) "Propan" else "Пропан"
    "electric" -> if (uz) "Quvvatlash" else "Зарядка"
    else -> if (uz) "Benzin" else "Бензин"
}

private fun energyUnit(kind: String, uz: Boolean): String = when (kind) {
    "methane" -> if (uz) "m³" else "м³"
    "electric" -> if (uz) "kVt·s" else "кВт·ч"
    else -> if (uz) "l" else "л"
}

/**
 * Детали дороги «На работу / Домой»: медиана времени в пути, типичное время выезда,
 * количество поездок и список последних маршрутов с отклонением от обычного.
 */
@Composable
fun CommuteDetailView(
    history: List<TripRecord>,
    home: GeoPoint?,
    work: GeoPoint?,
    langCode: String,
    onBack: () -> Unit,
    onOpenTrip: (TripRecord) -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)

    val toWork = remember(history, home, work) {
        if (home != null && work != null) CommuteStats.summarize(history, home, work, toWork = true) else null
    }
    val toHome = remember(history, home, work) {
        if (home != null && work != null) CommuteStats.summarize(history, home, work, toWork = false) else null
    }

    val matchingTrips = remember(history, home, work) {
        if (home == null || work == null) {
            emptyList()
        } else {
            history.mapNotNull { rec ->
                if (rec.work == true) return@mapNotNull null
                val s = rec.startCoordinate ?: return@mapNotNull null
                val e = rec.endCoordinate ?: return@mapNotNull null
                val isToWork = GeoMath.fastDistance(s.lat, s.lon, home.lat, home.lon) <= AppConfig.COMMUTE_PLACE_RADIUS_METERS &&
                    GeoMath.fastDistance(e.lat, e.lon, work.lat, work.lon) <= AppConfig.COMMUTE_PLACE_RADIUS_METERS
                val isToHome = GeoMath.fastDistance(s.lat, s.lon, work.lat, work.lon) <= AppConfig.COMMUTE_PLACE_RADIUS_METERS &&
                    GeoMath.fastDistance(e.lat, e.lon, home.lat, home.lon) <= AppConfig.COMMUTE_PLACE_RADIUS_METERS
                when {
                    isToWork -> rec to true
                    isToHome -> rec to false
                    else -> null
                }
            }.take(20)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        TripTopBar(
            title = if (uz) "Uy ↔ Ish yoʻli" else "Дорога на работу и домой",
            onBack = onBack,
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (home == null || work == null) {
                item(key = "no_places") {
                    SolidPanel(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = if (uz) "Uy va Ish manzillari kiritilmagan" else "Дом и Работа не указаны",
                            style = RadarTypography.headline,
                            color = colors.textPrimary,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = if (uz) {
                                "Sozlamalar yoki qidiruvda «Uy» va «Ish» nuqtalarini saqlang — har kungi yoʻl vaqti avtomatik hisoblanadi."
                            } else {
                                "Сохраните адреса «Дом» и «Работа» — статистика ежедневной дороги соберётся автоматически на телефоне."
                            },
                            style = RadarTypography.body,
                            color = colors.textSecondary,
                        )
                    }
                }
            } else {
                item(key = "to_work_card") {
                    CommuteDirectionCard(
                        title = if (uz) "Ishga yoʻl" else "На работу",
                        summary = toWork,
                        langCode = langCode,
                    )
                }
                item(key = "to_home_card") {
                    CommuteDirectionCard(
                        title = if (uz) "Uyga yoʻl" else "Домой",
                        summary = toHome,
                        langCode = langCode,
                    )
                }

                if (matchingTrips.isNotEmpty()) {
                    item(key = "recent_header") {
                        Text(
                            text = if (uz) "Oxirgi safarlar" else "Последние поездки",
                            style = RadarTypography.headline,
                            color = colors.textPrimary,
                        )
                    }
                    item(key = "recent_panel") {
                        SolidPanel(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(0.dp),
                        ) {
                            matchingTrips.forEachIndexed { idx, (rec, isToWork) ->
                                if (idx > 0) {
                                    HorizontalDivider(
                                        color = colors.hairline,
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                    )
                                }
                                val median = if (isToWork) toWork?.medianSeconds else toHome?.medianSeconds
                                val deltaMin = median?.let { ((rec.movingDuration - it) / 60.0).roundToInt() }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 60.dp)
                                        .clickable { onOpenTrip(rec) }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${if (isToWork) (if (uz) "Ishga" else "На работу") else (if (uz) "Uyga" else "Домой")} · ${RadarFormatting.shortDate(rec.startedAtEpochSec, langCode)}",
                                            style = RadarTypography.bodyMedium,
                                            color = colors.textPrimary,
                                        )
                                        Text(
                                            text = "${RadarFormatting.clockTime(rec.startedAtEpochSec)} → ${RadarFormatting.clockTime(rec.endedAtEpochSec)}",
                                            style = RadarTypography.caption,
                                            color = colors.textSecondary,
                                        )
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(
                                            text = RadarFormatting.duration(rec.movingDuration, langCode),
                                            style = RadarTypography.bodyMedium,
                                            color = colors.textPrimary,
                                        )
                                        if (deltaMin != null && deltaMin != 0) {
                                            Text(
                                                text = "${RadarFormatting.signed(deltaMin)} ${if (uz) "daq" else "мин"}",
                                                style = RadarTypography.caption,
                                                color = if (deltaMin > 0) colors.warning else colors.success,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "privacy_note") {
                    Text(
                        text = if (uz) {
                            "Faqat telefoningizdagi safarlar asosida hisoblanadi. Uy va ish manzillari tashqariga yuborilmaydi."
                        } else {
                            "Считается локально на телефоне по вашим поездкам между домом и работой. Наружу эти данные не уходят."
                        },
                        style = RadarTypography.caption,
                        color = colors.textTertiary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CommuteDirectionCard(
    title: String,
    summary: CommuteStats.CommuteSummary?,
    langCode: String,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)

    SolidPanel(modifier = Modifier.fillMaxWidth()) {
        Text(text = title, style = RadarTypography.headline, color = colors.textPrimary)
        Spacer(Modifier.height(8.dp))
        if (summary == null) {
            Text(
                text = if (uz) {
                    "Kamida ${AppConfig.COMMUTE_MIN_TRIPS} ta safardan soʻng odatiy vaqt hisoblanadi."
                } else {
                    "Появится после ${AppConfig.COMMUTE_MIN_TRIPS} поездок по этому направлению."
                },
                style = RadarTypography.body,
                color = colors.textSecondary,
            )
        } else {
            val depH = summary.typicalDepartureMinute / 60
            val depM = summary.typicalDepartureMinute % 60
            val depClock = String.format(Locale.US, "%02d:%02d", depH, depM)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MetricTile(
                    value = RadarFormatting.duration(summary.medianSeconds, langCode),
                    label = if (uz) "Odatiy vaqt" else "Медиана в пути",
                    valueColor = colors.accent,
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    value = depClock,
                    label = if (uz) "Odatiy chiqish" else "Обычный выезд",
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    value = summary.sampleCount.toString(),
                    label = if (uz) "Safarlar" else "Поездок",
                    modifier = Modifier.weight(0.75f),
                )
            }
        }
    }
}
