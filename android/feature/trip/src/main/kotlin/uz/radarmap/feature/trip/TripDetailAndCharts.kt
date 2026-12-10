package uz.radarmap.feature.trip

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import uz.radarmap.data.AppSettings
import uz.radarmap.data.TripStore
import uz.radarmap.data.UserPlacesAndCarStore
import uz.radarmap.data.VehicleEnergy
import uz.radarmap.designsystem.CameraCoinIcon
import uz.radarmap.designsystem.ChoiceChip
import uz.radarmap.designsystem.EmptyState
import uz.radarmap.designsystem.FormHeader
import uz.radarmap.designsystem.IconBadge
import uz.radarmap.designsystem.IconTile
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.PillButton
import uz.radarmap.designsystem.PillButtonStyle
import uz.radarmap.designsystem.RadarColors
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSegmentedControl
import uz.radarmap.designsystem.RadarSpace
import uz.radarmap.designsystem.RadarTheme
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RowDivider
import uz.radarmap.designsystem.RowGroup
import uz.radarmap.designsystem.RowItem
import uz.radarmap.designsystem.RowMetrics
import uz.radarmap.designsystem.SecondaryButton
import uz.radarmap.designsystem.SheetHeader
import uz.radarmap.designsystem.SpeedLimitSign
import uz.radarmap.designsystem.StatCard
import uz.radarmap.designsystem.StatusLevel
import uz.radarmap.designsystem.StatusTag
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.CalendarBounds
import uz.radarmap.domain.EnergyEntry
import uz.radarmap.domain.FineSchedule
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.PassVerdict
import uz.radarmap.domain.PassedCamera
import uz.radarmap.domain.PeriodSummary
import uz.radarmap.domain.TrackPoint
import uz.radarmap.domain.TripDay
import uz.radarmap.domain.TripHistory
import uz.radarmap.domain.TripRecord
import uz.radarmap.domain.TripStop
import uz.radarmap.map.EngineMapSnapshot
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val HARSH_SPEED_DELTA_KMH = 30.0
private const val PASS_MINI_MAP_RADIUS_METERS = 450.0
private const val ENERGY_CONSUMPTION_MIN_KM = 50.0

// ==================== Общие хелперы шкалы 75/60 и легенд ====================

internal fun ratingTierTitle(rating: Int, uz: Boolean): String = when {
    rating >= 90 -> if (uz) "Aʼlo" else "Отлично"
    rating >= 75 -> if (uz) "Yaxshi" else "Хорошо"
    rating >= 60 -> if (uz) "Oʻrtacha" else "Средне"
    else -> if (uz) "Xavfli" else "Рискованно"
}

internal fun ratingLevelWord(rating: Int, uz: Boolean): String = when {
    rating >= 90 -> if (uz) "aʼlo" else "отлично"
    rating >= 75 -> if (uz) "yaxshi" else "хорошо"
    rating >= 60 -> if (uz) "oʻrtacha" else "средне"
    else -> if (uz) "xavfli" else "рискованно"
}

internal fun passVerdictColor(verdict: PassVerdict, colors: RadarColors): Color = when (verdict) {
    PassVerdict.CLEAN -> colors.success
    PassVerdict.EDGE -> colors.warning
    PassVerdict.OVER -> colors.danger
    PassVerdict.UNKNOWN -> colors.textSecondary
}

internal fun passVerdictMarkColor(verdict: PassVerdict, colors: RadarColors): Color = when (verdict) {
    PassVerdict.CLEAN -> colors.success
    PassVerdict.EDGE -> colors.warningMark
    PassVerdict.OVER -> colors.danger
    PassVerdict.UNKNOWN -> colors.textTertiary
}

internal fun passPenaltyPoints(pass: PassedCamera): Int {
    val lim = pass.limitKmh ?: return 0
    val over = pass.speedKmh - lim.toDouble()
    return when {
        over > 40.0 -> 35
        over > 20.0 -> 22
        over > FineSchedule.TOLERANCE_KMH -> 12
        over > AppConfig.CAMERA_OVERSPEED_WARN_MARGIN_KMH -> 3
        else -> 0
    }
}

internal fun formatBarKm(km: Double, langCode: String): String {
    val whole = km >= 10.0 || abs(km - km.roundToInt()) < 0.05
    return if (whole) km.roundToInt().toString() else RadarFormatting.formatDecimal(km, 1, langCode)
}

internal sealed interface ChartLegendItem {
    val label: String

    data class Dot(val color: Color, override val label: String) : ChartLegendItem
    data class Ring(val color: Color, override val label: String) : ChartLegendItem
    data class Rule(val color: Color, override val label: String) : ChartLegendItem
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChartLegendRow(
    items: List<ChartLegendItem>,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val colors = LocalRadarColors.current
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
        verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
    ) {
        items.forEach { item ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
            ) {
                when (item) {
                    is ChartLegendItem.Dot -> {
                        Canvas(modifier = Modifier.size(6.dp)) {
                            drawCircle(color = item.color)
                        }
                    }
                    is ChartLegendItem.Ring -> {
                        Canvas(modifier = Modifier.size(7.dp)) {
                            drawCircle(color = item.color, style = Stroke(width = 1.4.dp.toPx()))
                        }
                    }
                    is ChartLegendItem.Rule -> {
                        Canvas(modifier = Modifier.size(width = 12.dp, height = 2.dp)) {
                            drawLine(
                                color = item.color,
                                start = Offset(0f, size.height * 0.5f),
                                end = Offset(size.width, size.height * 0.5f),
                                strokeWidth = 1.5.dp.toPx(),
                            )
                        }
                    }
                }
                Text(
                    text = item.label,
                    style = RadarTypography.caption,
                    color = colors.textTertiary,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Силуэт GPS-трека 1:1 с iOS `TrackCanvas`: синяя линия маршрута, старт/финиш точками с окантовкой. */
@Composable
internal fun TrackSilhouetteCanvas(
    points: List<TrackPoint>,
    passes: List<PassedCamera> = emptyList(),
    modifier: Modifier = Modifier,
    lineWidth: Dp = 3.dp,
    endpointSize: Dp = 9.dp,
) {
    val colors = LocalRadarColors.current
    Spacer(
        modifier = modifier.drawWithCache {
            if (points.size < 2) {
                return@drawWithCache onDrawBehind {}
            }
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
            val midLon = (minLon + maxLon) * 0.5
            val lonScale = cos(Math.toRadians(midLat))
            val spanLat = max(maxLat - minLat, 1e-5)
            val spanLon = max((maxLon - minLon) * lonScale, 1e-5)
            val pad = min(size.width, size.height) * 0.14f
            val scale = min((size.width - pad * 2f) / spanLon, (size.height - pad * 2f) / spanLat)

            fun project(lat: Double, lon: Double): Offset {
                val x = size.width * 0.5f + (((lon - midLon) * lonScale) * scale).toFloat()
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
            val last = project(points.last().lat, points.last().lon)
            val lineStroke = Stroke(width = lineWidth.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            val d = endpointSize.toPx()
            val r = d * 0.5f
            val rimStroke = Stroke(width = max(1.5.dp.toPx(), d * 0.2f))
            val passRadius = 4.dp.toPx()
            val passRimStroke = Stroke(width = 1.4.dp.toPx())
            val passRimColor = colors.onAccentFill.copy(alpha = 0.85f)
            val projectedPasses = passes.mapNotNull { pass ->
                val lat = pass.lat ?: return@mapNotNull null
                val lon = pass.lon ?: return@mapNotNull null
                project(lat, lon) to passVerdictMarkColor(pass.verdict, colors)
            }

            onDrawBehind {
                drawPath(
                    path = path,
                    color = colors.accent,
                    style = lineStroke,
                )
                // Старт: белый с синим кольцом
                drawCircle(color = colors.onAccentFill, radius = r, center = first)
                drawCircle(color = colors.accent, radius = r, center = first, style = rimStroke)
                // Финиш: синий с белым кольцом
                drawCircle(color = colors.accent, radius = r, center = last)
                drawCircle(color = colors.onAccentFill, radius = r, center = last, style = rimStroke)

                for ((pt, tint) in projectedPasses) {
                    drawCircle(color = tint, radius = passRadius, center = pt)
                    drawCircle(color = passRimColor, radius = passRadius, center = pt, style = passRimStroke)
                }
            }
        },
    )
}

internal fun thinTrackPoints(points: List<TrackPoint>, limit: Int = 80): List<TrackPoint> {
    if (points.size <= limit || limit < 2) return points
    val step = (points.size - 1).toDouble() / (limit - 1).toDouble()
    return List(limit) { i -> points[(i * step).roundToInt().coerceIn(0, points.lastIndex)] }
}

// ==================== 1. Детали поездки (`TripDetailView`) ====================

/**
 * Детали одной поездки 1:1 с iOS `TripDetailContent`:
 * - `InlineNavBar` с датой/временем, кнопками Share и GPX/CSV/Удалить в тулбаре (без нижней карточки экспорта);
 * - незаключённый в карточку `factsHeader` прямо на фоне экрана;
 * - 220dp скруглённый (24dp) снимок карты + легенда проездов;
 * - `scoreCard` с `RatingRing(56.dp)` (нейтральная цифра внутри, пороги 75/60) и формулой;
 * - единый `RowGroup` камер, чистый синий `SpeedProfileChart` и секция остановок.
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
    onRepeatRoute: ((GeoPoint, String) -> Unit)? = null,
    onClose: () -> Unit = onBack,
) {
    val context = LocalContext.current
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val zone = remember { ZoneId.systemDefault() }

    var snapshotBitmap by remember(trip.id) { mutableStateOf<Bitmap?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }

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
                    heightPx = 520,
                    isDark = !colors.isDaylight,
                    labelLanguage = langCode,
                    markers = passMarkers,
                )
            }.getOrNull()
        }
    }

    val tally = remember(trip.passed) { trip.cameraTally }
    val riskSum = remember(trip.passed) { TripHistory.fineRisk(trip.passed) }
    val paidSum = remember(trip.passed) {
        trip.passed.mapNotNull { if (it.fineOutcome == PassedCamera.FineOutcome.PAID) it.paidAmount else null }.sum()
    }
    val harshChanges = remember(trip.track) {
        val pts = trip.trackPoints
        var count = 0
        for (i in 1 until pts.size) {
            if (abs(pts[i].speedKmh - pts[i - 1].speedKmh) > HARSH_SPEED_DELTA_KMH) count++
        }
        count
    }
    val harshPenalty = min(10.0, harshChanges * 1.5).roundToInt()

    val scoreInt = trip.score?.roundToInt()
    val passesReversed = remember(trip.passed) { trip.passed.reversed() }
    val finedCount = remember(trip.passed) {
        trip.passed.count { p ->
            val lim = p.limitKmh ?: return@count false
            p.limitIsCertain && FineSchedule.fine(p.speedKmh - lim.toDouble()) > 0.0
        }
    }
    val endCoord = trip.endCoordinate
    val stops = trip.stops.orEmpty()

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
                title = RadarFormatting.fullDateTime(trip.startedAtEpochSec, langCode, zone),
                onBack = onBack,
                onClose = onClose,
                doneLabel = if (uz) "Tayyor" else "Готово",
                contentPadding = PaddingValues(
                    start = RadarSpace.edge,
                    end = RadarSpace.edge,
                    top = RadarSpace.edge,
                    bottom = RadarSpace.inset,
                ),
                accessory = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(RadarRadius.controlSize)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) { onShareTrip(snapshotBitmap) },
                            contentAlignment = Alignment.Center,
                        ) {
                            RadarUiIcon(name = "share", tint = colors.accent, size = 19.dp)
                        }
                        Box {
                            Box(
                                modifier = Modifier
                                    .size(RadarRadius.controlSize)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button) { menuOpen = true },
                                contentAlignment = Alignment.Center,
                            ) {
                                RadarUiIcon(name = "ellipsis", tint = colors.accent, size = 19.dp)
                            }
                            DropdownMenu(
                                expanded = menuOpen,
                                onDismissRequest = { menuOpen = false },
                                containerColor = colors.surface,
                            ) {
                                if (trip.hasTrack) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = if (uz) "GPX trek" else "Трек GPX",
                                                style = RadarTypography.body,
                                                color = colors.textPrimary,
                                            )
                                        },
                                        onClick = {
                                            menuOpen = false
                                            onExportGpx()
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = if (uz) "CSV jadval" else "Выгрузить CSV",
                                            style = RadarTypography.body,
                                            color = colors.textPrimary,
                                        )
                                    },
                                    onClick = {
                                        menuOpen = false
                                        onExportCsv()
                                    },
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = if (uz) "Safarni oʻchirish" else "Удалить поездку",
                                            style = RadarTypography.body,
                                            color = colors.danger,
                                        )
                                    },
                                    onClick = {
                                        menuOpen = false
                                        confirmDelete = true
                                    },
                                )
                            }
                        }
                    }
                },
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
            // 1. Unboxed factsHeader прямо на фоне экрана
            item(key = "facts_header") {
                val (numText, unitText) = RadarFormatting.distanceParts(trip.distanceMeters, langCode)
                val tailParts = buildList {
                    if (trip.stoppedDuration >= 60.0) {
                        add(
                            if (uz) {
                                "toʻxtash ${RadarFormatting.duration(trip.stoppedDuration, langCode)}"
                            } else {
                                "стоянка ${RadarFormatting.duration(trip.stoppedDuration, langCode)}"
                            },
                        )
                    }
                    val drop = trip.batteryDropPercent
                    if (drop != null) {
                        add(if (uz) "quvvat −$drop %" else "заряда −$drop %")
                    }
                }
                val tail = if (tailParts.isEmpty()) "" else " · " + tailParts.joinToString(" · ")

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = RadarSpace.tight),
                    verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                ) {
                    Text(
                        text = "${RadarFormatting.clockTime(trip.startedAtEpochSec, zone)} → ${RadarFormatting.clockTime(trip.endedAtEpochSec, zone)}",
                        style = RadarTypography.body,
                        color = colors.textSecondary,
                    )
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                    ) {
                        Text(
                            text = numText,
                            style = RadarTypography.speedHud,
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
                        text = buildAnnotatedString {
                            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = colors.textPrimary)) {
                                append(RadarFormatting.duration(trip.movingDuration, langCode))
                            }
                            withStyle(SpanStyle(color = colors.textSecondary)) {
                                append(if (uz) " rulda$tail" else " за рулём$tail")
                            }
                        },
                        style = RadarTypography.body,
                    )
                }
            }

            // 2. Карта трека (`cornerPanel = 20.dp`, `1dp edgePanel`) + легенда без нулей
            item(key = "map_section") {
                if (trackCoords.size >= 2) {
                    val mapShape = RoundedCornerShape(RadarRadius.cornerPanel)
                    Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(220.dp)
                                .clip(mapShape)
                                .background(if (colors.isDaylight) Color(0xFFE7EEF6) else Color(0xFF18202C))
                                .border(1.dp, colors.edgePanel, mapShape)
                                .clickable(role = Role.Button, onClick = onOpenFullMap),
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
                        }

                        if (trip.passed.isNotEmpty()) {
                            val unknownCount = max(0, trip.passed.size - tally.judged)
                            val legendItems = buildList {
                                if (tally.over > 0) {
                                    add(
                                        ChartLegendItem.Dot(
                                            colors.danger,
                                            if (uz) "oshirish ${tally.over}" else "превышение ${tally.over}",
                                        ),
                                    )
                                }
                                if (tally.edge > 0) {
                                    add(
                                        ChartLegendItem.Dot(
                                            colors.warningMark,
                                            if (uz) "chegarada ${tally.edge}" else "на грани ${tally.edge}",
                                        ),
                                    )
                                }
                                if (tally.clean > 0) {
                                    add(
                                        ChartLegendItem.Dot(
                                            colors.success,
                                            if (uz) "meʼyorda ${tally.clean}" else "в лимите ${tally.clean}",
                                        ),
                                    )
                                }
                                if (unknownCount > 0) {
                                    add(
                                        ChartLegendItem.Dot(
                                            colors.textTertiary,
                                            if (uz) "cheklov nomaʼlum $unknownCount" else "лимит неизвестен $unknownCount",
                                        ),
                                    )
                                }
                            }
                            ChartLegendRow(
                                items = legendItems,
                                modifier = Modifier.padding(horizontal = RadarSpace.tight),
                            )
                        }
                    }
                } else {
                    RowGroup {
                        RowItem(
                            title = if (uz) "Trek bir hafta saqlanadi" else "Трек хранится неделю",
                            subtitle = if (uz) {
                                "xarita va tezlik grafigi oʻchirilgan, ball va kameralar qoladi"
                            } else {
                                "карта и скорость по маршруту удалены, балл и проезды остаются"
                            },
                            icon = "routeOverview",
                            iconTone = IconTone.NEUTRAL,
                            showChevron = false,
                        )
                    }
                }
            }

            // 3. Балл поездки одной записью («86 · хорошо», кольцо — только в разборе и на шеринге!)
            if (scoreInt != null) {
                item(key = "score_card") {
                    val passPenalties = remember(trip.passed) {
                        trip.passed.map { passPenaltyPoints(it) }.filter { it > 0 }
                    }
                    val allPenalties = buildList {
                        addAll(passPenalties)
                        if (harshPenalty > 0) add(harshPenalty)
                    }
                    val formulaText = remember(allPenalties, scoreInt) {
                        if (allPenalties.isEmpty()) return@remember null
                        val sumPen = allPenalties.sum()
                        if ((100 - sumPen).coerceIn(0, 100) != scoreInt) return@remember null
                        "100" + allPenalties.joinToString("") { " − $it" } + " = $scoreInt"
                    }

                    StatCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = RadarRadius.cornerPanel,
                        contentPadding = PaddingValues(RadarSpace.edge),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                        ) {
                            Text(
                                text = if (uz) "Safar bali" else "Балл поездки",
                                style = RadarTypography.headline,
                                color = colors.textPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            ScoreWord(score = scoreInt, uz = uz, headline = true)
                        }

                        if (harshPenalty > 0) {
                            Spacer(Modifier.height(RadarSpace.inset))
                            HorizontalDivider(thickness = 1.dp, color = colors.stroke)
                            Spacer(Modifier.height(RadarSpace.inset))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                            ) {
                                IconBadge(
                                    icon = "gauge",
                                    size = RowMetrics.badge,
                                    tone = IconTone.NEUTRAL,
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                                ) {
                                    Text(
                                        text = if (uz) "Keskin tezlik oʻzgarishi" else "Резкая езда",
                                        style = RadarTypography.bodyMedium,
                                        color = colors.textPrimary,
                                    )
                                    Text(
                                        text = if (uz) {
                                            "$harshChanges marta keskin tezlashish yoki tormoz"
                                        } else {
                                            "резких скачков скорости: $harshChanges"
                                        },
                                        style = RadarTypography.body,
                                        color = colors.textSecondary,
                                    )
                                }
                                Text(
                                    text = "−$harshPenalty",
                                    style = RadarTypography.bodyBoldNumeral,
                                    color = colors.textPrimary,
                                )
                            }
                        }

                        if (formulaText != null) {
                            Spacer(Modifier.height(RadarSpace.inset))
                            HorizontalDivider(thickness = 1.dp, color = colors.stroke)
                            Spacer(Modifier.height(RadarSpace.inset))
                            Text(
                                text = formulaText,
                                style = RadarTypography.body.copy(fontFeatureSettings = "tnum"),
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
            }

            // 4. Деньги (одной строкой, без повторения «не постановления»)
            if (riskSum > 0.0 || paidSum > 0.0) {
                item(key = "money_row") {
                    RowGroup {
                        if (riskSum > 0.0) {
                            RowItem(
                                title = if (uz) {
                                    "Jarima kelishi mumkin ≈ ${RadarFormatting.money(riskSum, langCode)}"
                                } else {
                                    "Штраф может прийти ≈ ${RadarFormatting.money(riskSum, langCode)}"
                                },
                                icon = "doc",
                                iconTone = RadarTheme.attentionTone,
                                showChevron = false,
                            )
                        } else {
                            RowItem(
                                title = if (uz) {
                                    "Jarima keldi · ${RadarFormatting.money(paidSum, langCode)}"
                                } else {
                                    "Штраф пришёл · ${RadarFormatting.money(paidSum, langCode)}"
                                },
                                subtitle = if (uz) "qaror «Jarimalar» boʻlimida" else "постановление — в «Штрафах»",
                                icon = "doc",
                                iconTone = IconTone.NEUTRAL,
                                showChevron = false,
                            )
                        }
                    }
                }
            }

            // 5. «Повторить маршрут»
            if (onRepeatRoute != null && endCoord != null && trip.hasTrack) {
                item(key = "repeat_btn") {
                    PillButton(
                        text = if (uz) "Yoʻnalishni takrorlash" else "Повторить маршрут",
                        icon = "routeArrow",
                        style = PillButtonStyle.ACCENT,
                        onClick = {
                            onRepeatRoute(endCoord, if (uz) "Oldingi safardek" else "Как в прошлый раз")
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // 6. Камеры единым RowGroup
            if (passesReversed.isNotEmpty()) {
                item(key = "passes_section") {
                    Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                        ItogiSectionHeader(
                            title = if (uz) {
                                "Kameralar · ${passesReversed.size}"
                            } else {
                                "Камеры · ${passesReversed.size}"
                            },
                        )
                        RowGroup {
                            passesReversed.forEachIndexed { idx, pass ->
                                if (idx > 0) {
                                    RowDivider(insetStart = RowMetrics.dividerLeading)
                                }
                                PassedCameraRow(
                                    pass = pass,
                                    pointsLost = passPenaltyPoints(pass).takeIf { it > 0 },
                                    showsRisk = finedCount > 1,
                                    langCode = langCode,
                                    zone = zone,
                                    onClick = { onOpenPass(pass) },
                                )
                            }
                        }
                    }
                }
            }

            // 7. Профиль скорости
            if (trip.trackPoints.size >= 4) {
                item(key = "speed_profile") {
                    SpeedProfileChart(
                        trip = trip,
                        langCode = langCode,
                    )
                }
            }

            // 8. Остановки единым RowGroup
            if (stops.isNotEmpty()) {
                item(key = "stops_section") {
                    Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                        ItogiSectionHeader(
                            title = if (uz) "Toʻxtashlar · ${stops.size}" else "Остановки · ${stops.size}",
                        )
                        RowGroup {
                            stops.forEachIndexed { idx, stop ->
                                if (idx > 0) {
                                    RowDivider(insetStart = RowMetrics.dividerLeading)
                                }
                                TripStopRow(stop = stop, langCode = langCode, zone = zone)
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = colors.surface,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = {
                Text(
                    text = if (uz) "Safarni oʻchirish?" else "Удалить поездку?",
                    style = RadarTypography.headline,
                )
            },
            text = {
                Text(
                    text = if (uz) {
                        "Trek, kamera oʻtishlari va kun yakunlari qaytarib boʻlmas tarzda oʻchiriladi."
                    } else {
                        "Трек, проезды камер и дневные итоги удалятся без возврата."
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
                    Text(
                        text = if (uz) "Bekor" else "Отмена",
                        color = colors.textSecondary,
                    )
                }
            },
        )
    }
}

@Composable
private fun PassedCameraRow(
    pass: PassedCamera,
    pointsLost: Int?,
    showsRisk: Boolean,
    langCode: String,
    zone: ZoneId,
    onClick: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val speedColor = passVerdictColor(pass.verdict, colors)
    val lim = pass.limitKmh
    val fine = if (lim != null) FineSchedule.fine(pass.speedKmh - lim.toDouble()) else 0.0
    val unit = RadarFormatting.speedUnit(langCode)
    val clock = RadarFormatting.clockTime(pass.dateEpochSec, zone)

    val timeLine = if (pointsLost != null) {
        val ptsText = if (uz) "balldan −$pointsLost" else "−$pointsLost к баллу"
        "$clock · $ptsText"
    } else {
        clock
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = RowMetrics.horizontal, vertical = RowMetrics.vertical),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
    ) {
        CameraCoinIcon(
            type = pass.kind,
            size = RowMetrics.badge,
            alert = pass.verdict == PassVerdict.OVER,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
        ) {
            Text(
                text = pass.location.ifBlank { RadarFormatting.cameraTypeTitle(pass.kind, langCode) },
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = timeLine,
                style = RadarTypography.body,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (fine > 0.0 && (showsRisk || pass.fineOutcome != PassedCamera.FineOutcome.PENDING)) {
                val (fineText, fineTint) = when (pass.fineOutcome) {
                    PassedCamera.FineOutcome.PENDING -> (if (uz) "jarima ≈ " else "штраф ≈ ") +
                        RadarFormatting.money(fine, langCode) to colors.danger
                    PassedCamera.FineOutcome.PAID -> (if (uz) "jarima keldi" else "штраф пришёл") to colors.warning
                    PassedCamera.FineOutcome.DISMISSED -> (if (uz) "jarima kelmadi" else "штраф не пришёл") to colors.textTertiary
                }
                Text(
                    text = fineText,
                    style = RadarTypography.captionSemibold,
                    color = fineTint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (lim != null) {
            SpeedLimitSign(limitKmh = lim, size = 26.dp, isAssumed = pass.limitAssumed == true)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
        ) {
            val glyph = when (pass.verdict) {
                PassVerdict.OVER -> "warningTriangle"
                PassVerdict.EDGE -> "exclamationCircle"
                else -> null
            }
            if (glyph != null) {
                RadarUiIcon(name = glyph, tint = speedColor, size = 12.dp)
            }
            Text(
                text = "${pass.speedKmh.roundToInt()}\u00A0$unit",
                style = RadarTypography.bodyBoldNumeral,
                color = speedColor,
                maxLines = 1,
            )
        }
        RadarUiIcon(name = "chevronRight", tint = colors.textTertiary, size = 13.dp, strokeScale = 1.2f)
    }
}

@Composable
private fun TripStopRow(stop: TripStop, langCode: String, zone: ZoneId) {
    val uz = RadarFormatting.isUzbek(langCode)
    val stopTitle = stop.title?.takeIf { it.isNotBlank() } ?: (if (uz) "Toʻxtash" else "Остановка")
    RowItem(
        title = stopTitle,
        subtitle = "${RadarFormatting.clockTime(stop.fromEpochSec, zone)} – ${RadarFormatting.clockTime(stop.toEpochSec, zone)}",
        icon = "pauseCircle",
        iconTone = IconTone.NEUTRAL,
        trailingValue = RadarFormatting.duration(stop.duration, langCode),
        trailingValueBold = true,
        showChevron = false,
    )
}

// ==================== 2. Профиль скорости (`SpeedProfileChart`) ====================

private data class SpeedSample(
    val km: Double,
    val speedKmh: Double,
)

private data class ProfilePassMark(
    val km: Double,
    val speedKmh: Double,
    val verdict: PassVerdict,
)

/**
 * Интерактивный график профиля скорости 1:1 с iOS `SpeedProfileChart.swift`:
 * - единая синяя линия (`colors.accent`, `2.dp`) + мягкая синяя заливка (`12%`) — без красных отрезков и фиксированных 60/70/100 линий;
 * - полые зелёные/янтарные кольца проездов камер + залитые красные точки превышений;
 * - интерактивная вертикальная пунктирная линейка и компактная выноска при касании/протяжке.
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
    val kmUnit = if (uz) "km" else "км"

    val (samples, passMarks) = remember(trip.id, trip.track, trip.passed) {
        val pts = trip.trackPoints
        if (pts.size < 2) {
            emptyList<SpeedSample>() to emptyList<ProfilePassMark>()
        } else {
            val cumMeters = DoubleArray(pts.size)
            for (i in 1 until pts.size) {
                cumMeters[i] = cumMeters[i - 1] + GeoMath.fastDistance(
                    pts[i - 1].lat,
                    pts[i - 1].lon,
                    pts[i].lat,
                    pts[i].lon,
                )
            }
            val builtSamples = pts.indices.map { i ->
                SpeedSample(km = cumMeters[i] / 1000.0, speedKmh = pts[i].speedKmh)
            }
            val marks = trip.passed.mapNotNull { pass ->
                val lat = pass.lat ?: return@mapNotNull null
                val lon = pass.lon ?: return@mapNotNull null
                var bestIdx = 0
                var bestDist = Double.POSITIVE_INFINITY
                for (i in pts.indices) {
                    val d = GeoMath.fastDistance(lat, lon, pts[i].lat, pts[i].lon)
                    if (d < bestDist) {
                        bestDist = d
                        bestIdx = i
                    }
                }
                ProfilePassMark(
                    km = builtSamples[bestIdx].km,
                    speedKmh = builtSamples[bestIdx].speedKmh,
                    verdict = pass.verdict,
                )
            }
            builtSamples to marks
        }
    }

    if (samples.size < 4) return

    var selectedIndex by remember(trip.id) { mutableStateOf<Int?>(null) }
    val totalKm = max(0.1, samples.last().km)
    val topSpeed = samples.maxOfOrNull { it.speedKmh } ?: 60.0
    val yDomainMax = max(topSpeed * 1.25, 20.0)
    val selectedSample = selectedIndex?.let { samples.getOrNull(it) }

    val yTicks = remember(yDomainMax) {
        val step = (ceil((yDomainMax / 2.0) / 10.0) * 10.0).coerceAtLeast(10.0)
        listOf(0.0, step, step * 2.0).filter { it <= yDomainMax * 1.02 }
    }
    val yTickLabels = remember(yTicks, speedUnit) {
        yTicks.map { "${it.roundToInt()} $speedUnit" }
    }

    val axisTextPx = with(density) { 11.sp.toPx() }
    val axisPaint = remember(colors.textTertiary, axisTextPx) {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.argb(
                (colors.textTertiary.alpha * 255).toInt(),
                (colors.textTertiary.red * 255).toInt(),
                (colors.textTertiary.green * 255).toInt(),
                (colors.textTertiary.blue * 255).toInt(),
            )
            textSize = axisTextPx
            textAlign = android.graphics.Paint.Align.RIGHT
        }
    }
    val rightLabelPadPx = remember(yTickLabels, axisPaint, density) {
        val widest = yTickLabels.maxOfOrNull { axisPaint.measureText(it) } ?: 0f
        widest + with(density) { 8.dp.toPx() }
    }
    val rightLabelPadDp = with(density) { rightLabelPadPx.toDp() }

    StatCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.cornerPanel,
        contentPadding = PaddingValues(RadarSpace.edge),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
            ) {
                Text(
                    text = if (uz) "Yoʻl boʻylab tezlik" else "Скорость по маршруту",
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                )
                Text(
                    text = if (uz) {
                        "oʻrtacha ${trip.averageSpeedKmh.roundToInt()} $speedUnit · maksimum ${trip.maxSpeedKmh.roundToInt()} $speedUnit"
                    } else {
                        "средняя ${trip.averageSpeedKmh.roundToInt()} $speedUnit · максимум ${trip.maxSpeedKmh.roundToInt()} $speedUnit"
                    },
                    style = RadarTypography.body,
                    color = colors.textSecondary,
                )
            }

            // Выноска при касании / подсказка
            if (selectedSample != null) {
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(RadarRadius.cornerSmall))
                        .background(colors.quietFill)
                        .padding(horizontal = RadarSpace.inset, vertical = RadarSpace.tight),
                    horizontalAlignment = Alignment.End,
                ) {
                    Text(
                        text = "${selectedSample.speedKmh.roundToInt()}\u00A0$speedUnit",
                        style = RadarTypography.bodyBoldNumeral,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = "${RadarFormatting.formatDecimal(selectedSample.km, 1, langCode)}\u00A0$kmUnit",
                        style = RadarTypography.captionSemibold,
                        color = colors.textSecondary,
                    )
                }
            } else {
                Text(
                    text = if (uz) "barmoq yurgizing" else "проведите",
                    style = RadarTypography.captionSemibold,
                    color = colors.textTertiary,
                )
            }
        }

        Spacer(Modifier.height(RadarSpace.inset))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(160.dp)
                .pointerInput(samples, rightLabelPadPx, totalKm) {
                    detectTapGestures { offset ->
                        val chartW = (size.width - rightLabelPadPx).coerceAtLeast(1f)
                        val frac = (offset.x / chartW).coerceIn(0f, 1f)
                        val targetKm = frac * totalKm
                        val idx = nearestSampleIndexByKm(samples, targetKm)
                        selectedIndex = if (selectedIndex == idx) null else idx
                    }
                }
                .pointerInput(samples, rightLabelPadPx, totalKm) {
                    detectHorizontalDragGestures(
                        onHorizontalDrag = { change, _ ->
                            val chartW = (size.width - rightLabelPadPx).coerceAtLeast(1f)
                            val frac = (change.position.x / chartW).coerceIn(0f, 1f)
                            val targetKm = frac * totalKm
                            selectedIndex = nearestSampleIndexByKm(samples, targetKm)
                        },
                    )
                },
        ) {
            SpeedProfileBaseLayer(
                samples = samples,
                passMarks = passMarks,
                yTicks = yTicks,
                yTickLabels = yTickLabels,
                rightLabelPadPx = rightLabelPadPx,
                totalKm = totalKm,
                yDomainMax = yDomainMax,
                axisTextPx = axisTextPx,
                axisPaint = axisPaint,
                colors = colors,
                modifier = Modifier.fillMaxSize(),
            )
            SpeedProfileCursorLayer(
                selectedSample = selectedSample,
                rightLabelPadPx = rightLabelPadPx,
                totalKm = totalKm,
                yDomainMax = yDomainMax,
                colors = colors,
                modifier = Modifier.fillMaxSize(),
            )
        }

        Spacer(Modifier.height(RadarSpace.gap))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = rightLabelPadDp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(text = "0 $kmUnit", style = RadarTypography.captionSemibold, color = colors.textTertiary)
            if (totalKm >= 1.5) {
                Text(
                    text = "${(totalKm * 0.5).roundToInt()} $kmUnit",
                    style = RadarTypography.captionSemibold,
                    color = colors.textTertiary,
                )
            }
            Text(
                text = "${formatBarKm(totalKm, langCode)} $kmUnit",
                style = RadarTypography.captionSemibold,
                color = colors.textTertiary,
            )
        }

        if (passMarks.isNotEmpty()) {
            val speedLegend = buildList {
                if (passMarks.any { it.verdict == PassVerdict.CLEAN }) {
                    add(ChartLegendItem.Ring(colors.success, if (uz) "meʼyorda" else "в лимите"))
                }
                if (passMarks.any { it.verdict == PassVerdict.EDGE }) {
                    add(ChartLegendItem.Ring(colors.warningMark, if (uz) "chegarada" else "на грани"))
                }
                if (passMarks.any { it.verdict == PassVerdict.OVER }) {
                    add(ChartLegendItem.Dot(colors.danger, if (uz) "oshirish" else "превышение"))
                }
            }
            if (speedLegend.isNotEmpty()) {
                Spacer(Modifier.height(RadarSpace.inset))
                ChartLegendRow(items = speedLegend)
            }
        }
    }
}

private fun nearestSampleIndexByKm(samples: List<SpeedSample>, targetKm: Double): Int {
    if (samples.size <= 1) return 0
    if (targetKm <= samples.first().km) return 0
    if (targetKm >= samples.last().km) return samples.lastIndex
    var lo = 0
    var hi = samples.lastIndex
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        val midKm = samples[mid].km
        when {
            midKm < targetKm -> lo = mid + 1
            midKm > targetKm -> hi = mid - 1
            else -> return mid
        }
    }
    val lowIdx = hi.coerceIn(0, samples.lastIndex)
    val highIdx = lo.coerceIn(0, samples.lastIndex)
    return if (abs(samples[lowIdx].km - targetKm) <= abs(samples[highIdx].km - targetKm)) lowIdx else highIdx
}

@Composable
private fun SpeedProfileBaseLayer(
    samples: List<SpeedSample>,
    passMarks: List<ProfilePassMark>,
    yTicks: List<Double>,
    yTickLabels: List<String>,
    rightLabelPadPx: Float,
    totalKm: Double,
    yDomainMax: Double,
    axisTextPx: Float,
    axisPaint: android.graphics.Paint,
    colors: RadarColors,
    modifier: Modifier = Modifier,
) {
    Spacer(
        modifier = modifier.drawWithCache {
            val topPad = 8.dp.toPx()
            val bottomPad = 6.dp.toPx()
            val plotW = (size.width - rightLabelPadPx).coerceAtLeast(1f)
            val plotH = (size.height - topPad - bottomPad).coerceAtLeast(1f)

            fun xForKm(km: Double): Float = ((km / totalKm) * plotW).toFloat().coerceIn(0f, plotW)
            fun yForSpeed(sp: Double): Float =
                topPad + plotH - ((sp / yDomainMax) * plotH).toFloat().coerceIn(0f, plotH)

            val tickPositions = yTicks.mapIndexed { idx, tick ->
                val y = yForSpeed(tick)
                Triple(y, (y + axisTextPx * 0.35f).coerceIn(axisTextPx, size.height), yTickLabels.getOrElse(idx) { "" })
            }

            val areaPath = Path().apply {
                moveTo(xForKm(samples.first().km), topPad + plotH)
                for (s in samples) {
                    lineTo(xForKm(s.km), yForSpeed(s.speedKmh))
                }
                lineTo(xForKm(samples.last().km), topPad + plotH)
                close()
            }
            val linePath = Path().apply {
                moveTo(xForKm(samples.first().km), yForSpeed(samples.first().speedKmh))
                for (i in 1 until samples.size) {
                    lineTo(xForKm(samples[i].km), yForSpeed(samples[i].speedKmh))
                }
            }
            val gridStrokeW = 0.5.dp.toPx()
            val areaColor = colors.accent.copy(alpha = 0.12f)
            val lineStroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            val outerR = 5.dp.toPx()
            val overHaloR = outerR + 1.5.dp.toPx()
            val ringR = outerR - 1.dp.toPx()
            val ringStroke = Stroke(width = 2.4.dp.toPx())
            val projectedMarks = passMarks.map { mark ->
                Triple(
                    Offset(xForKm(mark.km), yForSpeed(mark.speedKmh)),
                    passVerdictMarkColor(mark.verdict, colors),
                    mark.verdict == PassVerdict.OVER,
                )
            }

            onDrawBehind {
                for ((y, textY, label) in tickPositions) {
                    drawLine(
                        color = colors.chart.grid,
                        start = Offset(0f, y),
                        end = Offset(plotW, y),
                        strokeWidth = gridStrokeW,
                    )
                    drawContext.canvas.nativeCanvas.drawText(label, size.width, textY, axisPaint)
                }

                drawPath(path = areaPath, color = areaColor)
                drawPath(path = linePath, color = colors.accent, style = lineStroke)

                for ((center, tint, isOver) in projectedMarks) {
                    if (isOver) {
                        drawCircle(color = colors.surface, radius = overHaloR, center = center)
                        drawCircle(color = tint, radius = outerR, center = center)
                    } else {
                        drawCircle(color = colors.surface, radius = outerR, center = center)
                        drawCircle(color = tint, radius = ringR, center = center, style = ringStroke)
                    }
                }
            }
        },
    )
}

@Composable
private fun SpeedProfileCursorLayer(
    selectedSample: SpeedSample?,
    rightLabelPadPx: Float,
    totalKm: Double,
    yDomainMax: Double,
    colors: RadarColors,
    modifier: Modifier = Modifier,
) {
    Spacer(
        modifier = modifier.drawWithCache {
            val topPad = 8.dp.toPx()
            val bottomPad = 6.dp.toPx()
            val plotW = (size.width - rightLabelPadPx).coerceAtLeast(1f)
            val plotH = (size.height - topPad - bottomPad).coerceAtLeast(1f)
            val dashPx = 4.dp.toPx()
            val dashEffect = PathEffect.dashPathEffect(floatArrayOf(dashPx, dashPx), 0f)
            val lineW = 1.dp.toPx()
            val outerR = 6.dp.toPx()
            val innerR = 4.dp.toPx()

            onDrawBehind {
                val sel = selectedSample ?: return@onDrawBehind
                val sx = ((sel.km / totalKm) * plotW).toFloat().coerceIn(0f, plotW)
                val sy = topPad + plotH - ((sel.speedKmh / yDomainMax) * plotH).toFloat().coerceIn(0f, plotH)
                drawLine(
                    color = colors.textTertiary,
                    start = Offset(sx, topPad),
                    end = Offset(sx, topPad + plotH),
                    strokeWidth = lineW,
                    pathEffect = dashEffect,
                )
                drawCircle(color = colors.surface, radius = outerR, center = Offset(sx, sy))
                drawCircle(color = colors.accent, radius = innerR, center = Offset(sx, sy))
            }
        },
    )
}

// ==================== 3. Детали проезда камеры (`PassDetailView`) ====================

@Composable
fun PassDetailView(
    pass: PassedCamera,
    trip: TripRecord,
    tripStore: TripStore,
    langCode: String,
    onBack: () -> Unit,
    onOpenFullMap: () -> Unit,
    onOpenFines: () -> Unit,
    onClose: () -> Unit = onBack,
) {
    val context = LocalContext.current
    val colors = LocalRadarColors.current
    val scope = rememberCoroutineScope()
    val uz = RadarFormatting.isUzbek(langCode)
    val speedUnit = RadarFormatting.speedUnit(langCode)
    val zone = remember { ZoneId.systemDefault() }

    val history by tripStore.history.collectAsStateWithLifecycle()
    val livePass = remember(history, trip.id, pass.id) {
        history.firstOrNull { it.id == trip.id }?.passed?.firstOrNull { it.id == pass.id } ?: pass
    }

    var miniMapBitmap by remember(livePass.id) { mutableStateOf<Bitmap?>(null) }
    val camCoord = livePass.coordinate

    LaunchedEffect(livePass.id, colors.isDaylight, langCode) {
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

    val lim = livePass.limitKmh
    val over = livePass.overLimitKmh
    val estimatedFine = over?.let { FineSchedule.fine(it) } ?: 0.0
    val speedColor = passVerdictColor(livePass.verdict, colors)
    val afterSpeed = livePass.speedAfterKmh
    val brakeDelta = livePass.brakeDepthKmh
    val paidAmount = livePass.paidAmount
    val receiptId = livePass.fineReceiptId
    val pointsLost = passPenaltyPoints(livePass)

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
                title = if (uz) "Kamera oʻtishi" else "Проезд камеры",
                onBack = onBack,
                onClose = onClose,
                contentPadding = PaddingValues(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
            )
            HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(RadarSpace.edge),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.edge),
        ) {
            if (livePass.silent == true) {
                RowGroup {
                    RowItem(
                        title = if (uz) "Ilova bu kamera haqida ogohlantirmagan" else "Приложение промолчало об этой камере",
                        icon = "bell",
                        iconTint = colors.warning,
                        iconTone = RadarTheme.attentionTone,
                        showChevron = false,
                    )
                }
            }

            if (camCoord != null) {
                val shape = RoundedCornerShape(RadarRadius.cornerPanel)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(176.dp)
                        .clip(shape)
                        .background(if (colors.isDaylight) Color(0xFFE7EEF6) else Color(0xFF18202C))
                        .border(1.dp, colors.edgePanel, shape)
                        .clickable(role = Role.Button, onClick = onOpenFullMap),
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
                }
            }

            // Карточка-ответ: адрес, скорость, тег превышения, знак лимита
            StatCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CameraCoinIcon(
                        type = livePass.kind,
                        size = 36.dp,
                        alert = livePass.verdict == PassVerdict.OVER,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = livePass.location.ifBlank { RadarFormatting.cameraTypeTitle(livePass.kind, langCode) },
                            style = RadarTypography.bodyMedium,
                            color = colors.textPrimary,
                        )
                        Text(
                            text = "${RadarFormatting.cameraTypeTitle(livePass.kind, langCode)} · ${RadarFormatting.fullDateTime(livePass.dateEpochSec, langCode, zone)}",
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                        )
                    }
                }

                Spacer(Modifier.height(RadarSpace.inset))
                HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
                Spacer(Modifier.height(RadarSpace.inset))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                        ) {
                            Text(
                                text = livePass.speedKmh.roundToInt().toString(),
                                style = RadarTypography.alertHero,
                                color = speedColor,
                                maxLines = 1,
                                modifier = Modifier.alignByBaseline(),
                            )
                            Text(
                                text = speedUnit,
                                style = RadarTypography.bodyMedium,
                                color = colors.textSecondary,
                                maxLines = 1,
                                modifier = Modifier.alignByBaseline(),
                            )
                        }
                        if (over != null) {
                            val deltaInt = over.roundToInt()
                            val level = when (livePass.verdict) {
                                PassVerdict.OVER -> StatusLevel.ALARM
                                PassVerdict.EDGE -> StatusLevel.ATTENTION
                                PassVerdict.CLEAN -> StatusLevel.NORMAL
                                PassVerdict.UNKNOWN -> StatusLevel.NEUTRAL
                            }
                            val deltaLabel = when {
                                deltaInt > 0 -> "+$deltaInt\u00A0$speedUnit"
                                deltaInt == 0 -> if (uz) "Meʼyorda" else "Точно в лимите"
                                else -> "${RadarFormatting.signed(deltaInt)}\u00A0$speedUnit"
                            }
                            StatusTag(text = deltaLabel, level = level)
                        }
                    }
                    if (lim != null) {
                        SpeedLimitSign(
                            limitKmh = lim,
                            size = 56.dp,
                            isAssumed = livePass.limitAssumed == true,
                        )
                    }
                }

                if (livePass.limitWasFloored) {
                    Spacer(Modifier.height(RadarSpace.gap))
                    Text(
                        text = if (uz) {
                            "Yoʻl cheklovi ${livePass.roadLimitKmh} km/s, lekin qoidalarga koʻra kameralar ${AppConfig.ENFORCED_LIMIT_FLOOR_KMH} km/s dan pastda jarima solmaydi."
                        } else {
                            "Лимит дороги — ${livePass.roadLimitKmh} км/ч, но камеры не штрафуют ниже ${AppConfig.ENFORCED_LIMIT_FLOOR_KMH} км/ч."
                        },
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                    )
                }
                if (livePass.limitAssumed == true) {
                    Spacer(Modifier.height(RadarSpace.gap))
                    Text(
                        text = if (uz) {
                            "Cheklov yoʻl toifasiga koʻra taxmin qilingan — ehtimoliy jarima summasi hisoblanmaydi."
                        } else {
                            "Лимит оценён по классу дороги — возможный штраф по нему не начисляется."
                        },
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                    )
                }
            }

            // «Чего стоило» — одна группа
            if (pointsLost > 0 || (estimatedFine > 0.0 && livePass.limitIsCertain) || (afterSpeed != null && brakeDelta != null)) {
                Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                    ItogiSectionHeader(if (uz) "Nima qimmatga tushdi" else "Чего стоило")
                    RowGroup {
                        var hasPrev = false
                        if (pointsLost > 0) {
                            RowItem(
                                title = if (uz) "Safar bali" else "Балл поездки",
                                icon = "gauge",
                                iconTone = IconTone.NEUTRAL,
                                trailingValue = "−$pointsLost",
                                trailingValueBold = true,
                                trailingValueColor = speedColor,
                                showChevron = false,
                            )
                            hasPrev = true
                        }
                        if (afterSpeed != null && brakeDelta != null) {
                            if (hasPrev) RowDivider(insetStart = RowMetrics.dividerLeading)
                            RowItem(
                                title = if (uz) "Kameradan keyingi tezlik" else "Скорость после камеры",
                                subtitle = if (brakeDelta < -3.0) {
                                    if (uz) "Qayd etishdan keyin sekinlashdingiz" else "Сбросили скорость после фиксации"
                                } else {
                                    if (uz) "Bir tekis tezlikda oʻtildi" else "Проехали ровным темпом"
                                },
                                icon = "gauge",
                                iconTone = IconTone.NEUTRAL,
                                trailingValue = "${afterSpeed.roundToInt()} $speedUnit (${RadarFormatting.signed(brakeDelta.roundToInt())})",
                                showChevron = false,
                            )
                            hasPrev = true
                        }
                        if (estimatedFine > 0.0 && livePass.limitIsCertain) {
                            if (hasPrev) RowDivider(insetStart = RowMetrics.dividerLeading)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
                                verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                                ) {
                                    IconBadge(
                                        icon = "doc",
                                        tint = colors.textSecondary,
                                        size = RowMetrics.badge,
                                        tone = if (livePass.fineOutcome == PassedCamera.FineOutcome.PENDING) {
                                            RadarTheme.attentionTone
                                        } else {
                                            IconTone.NEUTRAL
                                        },
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (uz) "Taxminiy jarima" else "Оценка штрафа",
                                            style = RadarTypography.bodyMedium,
                                            color = colors.textPrimary,
                                        )
                                        Text(
                                            text = if (paidAmount != null) {
                                                RadarFormatting.money(paidAmount, langCode)
                                            } else {
                                                "≈\u00A0${RadarFormatting.money(estimatedFine, langCode)}"
                                            },
                                            style = RadarTypography.bodyBoldNumeral,
                                            color = when (livePass.fineOutcome) {
                                                PassedCamera.FineOutcome.PENDING -> colors.danger
                                                PassedCamera.FineOutcome.PAID -> colors.textPrimary
                                                PassedCamera.FineOutcome.DISMISSED -> colors.textTertiary
                                            },
                                        )
                                    }
                                }
                                val contentIndent = RowMetrics.badge + RowMetrics.gap
                                if (receiptId != null) {
                                    Text(
                                        text = if (uz) {
                                            "Qaror «Jarimalar» boʻlimida saqlangan."
                                        } else {
                                            "Постановление внесено — во вкладке «Пришли»."
                                        },
                                        style = RadarTypography.caption,
                                        color = colors.textSecondary,
                                        modifier = Modifier.padding(start = contentIndent),
                                    )
                                    Box(modifier = Modifier.padding(start = contentIndent)) {
                                        PillButton(
                                            text = if (uz) "Jarimalarni ochish" else "Открыть «Штрафы»",
                                            onClick = onOpenFines,
                                            style = PillButtonStyle.ACCENT,
                                        )
                                    }
                                } else {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = contentIndent),
                                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                                    ) {
                                        if (livePass.fineOutcome == PassedCamera.FineOutcome.PENDING) {
                                            PillButton(
                                                text = if (uz) "Keldi" else "Пришёл",
                                                onClick = {
                                                    scope.launch {
                                                        tripStore.setFineOutcome(
                                                            tripId = trip.id,
                                                            passId = livePass.id,
                                                            outcome = PassedCamera.FineOutcome.PAID,
                                                        )
                                                    }
                                                },
                                                style = PillButtonStyle.ACCENT,
                                                modifier = Modifier.weight(1f),
                                            )
                                            PillButton(
                                                text = if (uz) "Kelmadi" else "Не пришёл",
                                                onClick = {
                                                    scope.launch {
                                                        tripStore.setFineOutcome(
                                                            tripId = trip.id,
                                                            passId = livePass.id,
                                                            outcome = PassedCamera.FineOutcome.DISMISSED,
                                                        )
                                                    }
                                                },
                                                style = PillButtonStyle.QUIET,
                                                modifier = Modifier.weight(1f),
                                            )
                                        } else {
                                            PillButton(
                                                text = if (uz) "Qaytarish" else "Вернуть",
                                                onClick = {
                                                    scope.launch {
                                                        tripStore.setFineOutcome(
                                                            tripId = trip.id,
                                                            passId = livePass.id,
                                                            outcome = PassedCamera.FineOutcome.PENDING,
                                                        )
                                                    }
                                                },
                                                style = PillButtonStyle.QUIET,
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
    }
}

// ==================== 4. «Дорога на работу / домой» (`CommuteDetailView` + `CommuteCard`) ====================

private enum class CommuteVerdict { USUAL, FASTER, SLOWER }

private data class CommuteBestWindow(
    val startMinute: Int,
    val medianSeconds: Double,
    val tripsCount: Int,
)

private data class CommuteAnalysis(
    val toWork: Boolean,
    val trips: List<TripRecord>,
    val usualSeconds: Double?,
    val iqrRange: ClosedFloatingPointRange<Double>?,
    val usualDepartureMinute: Int?,
    val lastTrip: TripRecord?,
    val shownDeltaMin: Int?,
    val verdict: CommuteVerdict,
    val bestWindow: CommuteBestWindow?,
)

private fun analyzeCommute(
    history: List<TripRecord>,
    home: GeoPoint,
    work: GeoPoint,
    toWork: Boolean,
    nowEpochSec: Double,
    zone: ZoneId = ZoneId.systemDefault(),
): CommuteAnalysis {
    val from = if (toWork) home else work
    val to = if (toWork) work else home
    val cutoff = nowEpochSec - AppConfig.COMMUTE_WINDOW_DAYS * 86_400.0
    val matching = history
        .filter { rec ->
            if (rec.work == true) return@filter false
            if (rec.startedAtEpochSec < cutoff) return@filter false
            val s = rec.startCoordinate ?: return@filter false
            val e = rec.endCoordinate ?: return@filter false
            GeoMath.fastDistance(s.lat, s.lon, from.lat, from.lon) <= AppConfig.COMMUTE_PLACE_RADIUS_METERS &&
                GeoMath.fastDistance(e.lat, e.lon, to.lat, to.lon) <= AppConfig.COMMUTE_PLACE_RADIUS_METERS
        }
        .sortedByDescending { it.startedAtEpochSec }

    val last = matching.firstOrNull()
    if (matching.size < AppConfig.COMMUTE_MIN_TRIPS) {
        return CommuteAnalysis(
            toWork = toWork,
            trips = matching,
            usualSeconds = null,
            iqrRange = null,
            usualDepartureMinute = null,
            lastTrip = last,
            shownDeltaMin = null,
            verdict = CommuteVerdict.USUAL,
            bestWindow = null,
        )
    }

    val sortedDurs = matching.map { it.movingDuration }.sorted()
    val median = sortedDurs[sortedDurs.size / 2]
    val q1 = sortedDurs[sortedDurs.size / 4]
    val q3 = sortedDurs[(sortedDurs.size * 3) / 4]
    val iqr = if (sortedDurs.size >= 4 && q3 > q1 + 30.0) q1..q3 else null

    val depMinutes = matching.map { rec ->
        val zdt = Instant.ofEpochSecond(rec.startedAtEpochSec.toLong()).atZone(zone)
        zdt.hour * 60 + zdt.minute
    }.sorted()
    val usualDep = depMinutes[depMinutes.size / 2]

    val lastDur = last?.movingDuration ?: median
    val shownDelta = (lastDur / 60.0).roundToInt() - (median / 60.0).roundToInt()
    val verdict = commuteVerdict(lastDur, median, iqr)

    // Лучшее 30-минутное окно выезда (2+ поездки, экономия >= 5 мин, быстрее обычного >= 2/3)
    val byBucket = matching.groupBy { rec ->
        val zdt = Instant.ofEpochSecond(rec.startedAtEpochSec.toLong()).atZone(zone)
        ((zdt.hour * 60 + zdt.minute) / 30) * 30
    }
    val bestWindow = byBucket.entries
        .mapNotNull { (bucketMin, list) ->
            if (list.size < 2) return@mapNotNull null
            val bucketDurs = list.map { it.movingDuration }.sorted()
            val bucketMedian = bucketDurs[bucketDurs.size / 2]
            val savingMin = (median / 60.0).roundToInt() - (bucketMedian / 60.0).roundToInt()
            val fasterCount = list.count { it.movingDuration < median }
            if (savingMin >= 5 && fasterCount * 3 >= list.size * 2) {
                CommuteBestWindow(bucketMin, bucketMedian, list.size)
            } else null
        }
        .minByOrNull { it.medianSeconds }

    return CommuteAnalysis(
        toWork = toWork,
        trips = matching,
        usualSeconds = median,
        iqrRange = iqr,
        usualDepartureMinute = usualDep,
        lastTrip = last,
        shownDeltaMin = shownDelta,
        verdict = verdict,
        bestWindow = bestWindow,
    )
}

private fun commuteVerdict(
    durationSec: Double,
    usualSec: Double?,
    iqr: ClosedFloatingPointRange<Double>?,
): CommuteVerdict {
    if (usualSec == null || iqr == null) return CommuteVerdict.USUAL
    return when {
        durationSec > iqr.endInclusive -> CommuteVerdict.SLOWER
        durationSec < iqr.start -> CommuteVerdict.FASTER
        else -> CommuteVerdict.USUAL
    }
}

private fun commuteVerdictTint(verdict: CommuteVerdict, confident: Boolean, colors: RadarColors): Color {
    if (!confident) return colors.textSecondary
    return when (verdict) {
        CommuteVerdict.SLOWER -> colors.warning
        CommuteVerdict.FASTER -> colors.success
        CommuteVerdict.USUAL -> colors.textSecondary
    }
}

/**
 * Детали дороги «На работу / Домой» 1:1 с iOS `CommuteDetailSheet` + `CommuteCard`:
 * - «Обычно» 30sp Heavy медиана, межквартильный размах (IQR), сравнение последней поездки;
 * - блок совета о времени выезда на `colors.quietFill`;
 * - список последних поездок с отклонением от медианы (цвет только за пределами IQR).
 */
@Composable
fun CommuteDetailView(
    history: List<TripRecord>,
    home: GeoPoint?,
    work: GeoPoint?,
    langCode: String,
    onBack: () -> Unit,
    onOpenTrip: (TripRecord) -> Unit,
    initialToWork: Boolean? = null,
    onClose: () -> Unit = onBack,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val zone = remember { ZoneId.systemDefault() }
    val nowEpochSec = remember(history.size) { System.currentTimeMillis() / 1000.0 }

    var showToWork by remember(initialToWork) { mutableStateOf(initialToWork ?: true) }

    val activeAnalysis = remember(history, home, work, showToWork, nowEpochSec) {
        if (home != null && work != null) {
            analyzeCommute(history, home, work, toWork = showToWork, nowEpochSec = nowEpochSec, zone = zone)
        } else null
    }

    val navTitle = when (initialToWork) {
        true -> if (uz) "Ishga yoʻl" else "На работу"
        false -> if (uz) "Uyga yoʻl" else "Домой"
        null -> if (showToWork) (if (uz) "Ishga yoʻl" else "На работу") else (if (uz) "Uyga yoʻl" else "Домой")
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
                title = navTitle,
                onBack = onBack,
                onClose = onClose,
                contentPadding = PaddingValues(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
            )
            HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(RadarSpace.edge),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.edge),
        ) {
            if (home == null || work == null) {
                item(key = "no_places") {
                    EmptyState(
                        icon = "home",
                        iconTone = IconTone.NEUTRAL,
                        title = if (uz) "Uy va Ish manzillari kiritilmagan" else "Дом и Работа не указаны",
                        message = if (uz) {
                            "Sozlamalar yoki qidiruvda «Uy» va «Ish» nuqtalarini saqlang — har kungi yoʻl vaqti avtomatik hisoblanadi."
                        } else {
                            "Сохраните «Дом» и «Работа» — статистика ежедневной дороги соберётся сама на телефоне."
                        },
                    )
                }
            } else {
                if (initialToWork == null) {
                    item(key = "direction_segment") {
                        RadarSegmentedControl(
                            options = listOf(
                                if (uz) "Ishga" else "На работу",
                                if (uz) "Uyga" else "Домой",
                            ),
                            selectedIndex = if (showToWork) 0 else 1,
                            onSelect = { showToWork = it == 0 },
                        )
                    }
                }

                if (activeAnalysis != null) {
                    item(key = "commute_card") {
                        CommuteCard(
                            analysis = activeAnalysis,
                            langCode = langCode,
                        )
                    }

                    if (activeAnalysis.trips.isNotEmpty()) {
                        item(key = "recent_trips") {
                            StatCard(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = if (uz) "Oxirgi safarlar" else "Последние поездки",
                                    style = RadarTypography.headline,
                                    color = colors.textPrimary,
                                )
                                Spacer(Modifier.height(RadarSpace.gap))
                                val shown = activeAnalysis.trips.take(15)
                                shown.forEachIndexed { idx, rec ->
                                    if (idx > 0) {
                                        RowDivider(insetStart = 0.dp)
                                    }
                                    val verdict = commuteVerdict(
                                        rec.movingDuration,
                                        activeAnalysis.usualSeconds,
                                        activeAnalysis.iqrRange,
                                    )
                                    val deltaMin = activeAnalysis.usualSeconds?.let { usual ->
                                        (rec.movingDuration / 60.0).roundToInt() - (usual / 60.0).roundToInt()
                                    }
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(role = Role.Button) { onOpenTrip(rec) }
                                            .padding(vertical = RadarSpace.inset),
                                        verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = formatCommuteDay(rec.startedAtEpochSec, langCode, zone),
                                                    style = RadarTypography.bodyMedium,
                                                    color = colors.textPrimary,
                                                )
                                                Text(
                                                    text = "${RadarFormatting.clockTime(rec.startedAtEpochSec, zone)} → ${RadarFormatting.clockTime(rec.endedAtEpochSec, zone)}",
                                                    style = RadarTypography.caption,
                                                    color = colors.textTertiary,
                                                )
                                            }
                                            Text(
                                                text = RadarFormatting.duration(rec.movingDuration, langCode),
                                                style = RadarTypography.bodyBoldNumeral,
                                                color = colors.textPrimary,
                                            )
                                        }
                                        if (deltaMin != null) {
                                            val deltaText = when {
                                                deltaMin == 0 -> if (uz) "odatdagidek" else "как обычно"
                                                else -> "${RadarFormatting.signed(deltaMin)}\u00A0${if (uz) "daq" else "мин"}"
                                            }
                                            Text(
                                                text = deltaText,
                                                style = RadarTypography.captionSemibold,
                                                color = commuteVerdictTint(verdict, activeAnalysis.iqrRange != null, colors),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item(key = "privacy_note") {
                        Text(
                            text = if (uz) {
                                "Uy va ish orasidagi safarlaringiz boʻyicha telefonda hisoblanadi. Bu maʼlumotlar tashqariga chiqmaydi."
                            } else {
                                "Считается на телефоне по вашим поездкам между домом и работой. Наружу эти данные не уходят."
                            },
                            style = RadarTypography.caption,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CommuteCard(
    analysis: CommuteAnalysis,
    langCode: String,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val zone = remember { ZoneId.systemDefault() }
    val usual = analysis.usualSeconds
    val last = analysis.lastTrip

    StatCard(modifier = Modifier.fillMaxWidth()) {
        if (usual != null && last != null) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = if (uz) "Odatda" else "Обычно",
                    style = RadarTypography.captionSemibold,
                    color = colors.textSecondary,
                )
                Text(
                    text = RadarFormatting.duration(usual, langCode),
                    style = RadarTypography.metric,
                    color = colors.textPrimary,
                )
                val iqr = analysis.iqrRange
                if (iqr != null) {
                    Text(
                        text = if (uz) {
                            "Safarlarning yarmi — ${RadarFormatting.duration(iqr.start, langCode)} dan ${RadarFormatting.duration(iqr.endInclusive, langCode)} gacha"
                        } else {
                            "Половина поездок — от ${RadarFormatting.duration(iqr.start, langCode)} до ${RadarFormatting.duration(iqr.endInclusive, langCode)}"
                        },
                        style = RadarTypography.body,
                        color = colors.textPrimary,
                    )
                }
                val depMin = analysis.usualDepartureMinute
                val sampleLine = if (depMin != null) {
                    val clock = String.format(Locale.US, "%02d:%02d", depMin / 60, depMin % 60)
                    if (uz) {
                        "${AppConfig.COMMUTE_WINDOW_DAYS} kundagi ${analysis.trips.size} safar boʻyicha, chiqish taxminan $clock"
                    } else {
                        "По ${analysis.trips.size} поездкам за ${AppConfig.COMMUTE_WINDOW_DAYS} дней, выезд около $clock"
                    }
                } else {
                    if (uz) {
                        "${AppConfig.COMMUTE_WINDOW_DAYS} kundagi ${analysis.trips.size} safar boʻyicha"
                    } else {
                        "По ${analysis.trips.size} поездкам за ${AppConfig.COMMUTE_WINDOW_DAYS} дней"
                    }
                }
                Text(
                    text = sampleLine,
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
            }

            Spacer(Modifier.height(RadarSpace.inset))
            HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
            Spacer(Modifier.height(RadarSpace.inset))

            // Последняя поездка против обычного
            val delta = analysis.shownDeltaMin ?: 0
            val minUnit = if (uz) "daq" else "мин"
            val verdictPhrase = when (analysis.verdict) {
                CommuteVerdict.SLOWER -> if (uz) {
                    "odatdagidan ${abs(delta)}\u00A0$minUnit uzoqroq"
                } else {
                    "на ${abs(delta)}\u00A0$minUnit дольше обычного"
                }
                CommuteVerdict.FASTER -> if (uz) {
                    "odatdagidan ${abs(delta)}\u00A0$minUnit tezroq"
                } else {
                    "на ${abs(delta)}\u00A0$minUnit быстрее обычного"
                }
                CommuteVerdict.USUAL -> {
                    if (analysis.iqrRange != null && delta != 0) {
                        val signed = "${RadarFormatting.signed(delta)}\u00A0$minUnit"
                        if (uz) "$signed — odatiy oraliqda" else "$signed — в пределах обычного"
                    } else {
                        if (uz) "odatdagidek" else "как обычно"
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                ) {
                    Text(
                        text = "${formatCommuteDay(last.startedAtEpochSec, langCode, zone)} · ${RadarFormatting.clockTime(last.startedAtEpochSec, zone)} → ${RadarFormatting.clockTime(last.endedAtEpochSec, zone)}",
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                    )
                    Text(
                        text = verdictPhrase,
                        style = RadarTypography.bodyMedium,
                        color = commuteVerdictTint(analysis.verdict, analysis.iqrRange != null, colors),
                    )
                }
                Text(
                    text = RadarFormatting.duration(last.movingDuration, langCode),
                    style = RadarTypography.titleNumeral,
                    color = colors.textPrimary,
                )
            }

            // Лучшее окно выезда — спокойным текстом через разделитель (без плитки-лампочки)
            val best = analysis.bestWindow
            if (best != null) {
                Spacer(Modifier.height(RadarSpace.inset))
                HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
                Spacer(Modifier.height(RadarSpace.inset))
                val saving = max(1, (usual / 60.0).roundToInt() - (best.medianSeconds / 60.0).roundToInt())
                val startClock = String.format(Locale.US, "%02d:%02d", best.startMinute / 60, best.startMinute % 60)
                val bestDur = RadarFormatting.duration(best.medianSeconds, langCode)
                Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.tight)) {
                    Text(
                        text = if (uz) {
                            "$startClock da chiqish yaxshiroq — odatda $bestDur, $saving\u00A0$minUnit tezroq"
                        } else {
                            "Лучше выезжать в $startClock — обычно $bestDur, на $saving\u00A0$minUnit быстрее"
                        },
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = if (uz) {
                            "Shu vaqtda chiqilgan ${best.tripsCount} safar boʻyicha"
                        } else {
                            "По ${best.tripsCount} поездкам с выездом в это время"
                        },
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                    )
                }
            }
        } else if (last != null) {
            val remaining = max(1, AppConfig.COMMUTE_MIN_TRIPS - analysis.trips.size)
            Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.tight)) {
                Text(
                    text = "${formatCommuteDay(last.startedAtEpochSec, langCode, zone)} · ${RadarFormatting.clockTime(last.startedAtEpochSec, zone)} → ${RadarFormatting.clockTime(last.endedAtEpochSec, zone)}",
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
                Text(
                    text = RadarFormatting.duration(last.movingDuration, langCode),
                    style = RadarTypography.metric,
                    color = colors.textPrimary,
                )
                Text(
                    text = if (uz) {
                        "Yana $remaining safar — va «odatda» koʻrinadi"
                    } else {
                        "Ещё $remaining — и появится «обычно»"
                    },
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
            }
        } else {
            Text(
                text = if (uz) {
                    "Kamida ${AppConfig.COMMUTE_MIN_TRIPS} ta safardan soʻng odatiy yoʻl vaqti paydo boʻladi."
                } else {
                    "Появится после ${AppConfig.COMMUTE_MIN_TRIPS} поездок по этому направлению."
                },
                style = RadarTypography.body,
                color = colors.textSecondary,
            )
        }
    }
}

private fun formatCommuteDay(epochSec: Double, langCode: String, zone: ZoneId): String {
    val uz = RadarFormatting.isUzbek(langCode)
    val date = CalendarBounds.localDate(epochSec, zone)
    val today = LocalDate.now(zone)
    return when (date) {
        today -> if (uz) "Bugun" else "Сегодня"
        today.minusDays(1) -> if (uz) "Kecha" else "Вчера"
        else -> date.format(DateTimeFormatter.ofPattern("EEE, d MMMM", RadarFormatting.decimalLocale(langCode)))
            .replaceFirstChar { it.uppercaseChar() }
    }
}

// ==================== 5. Календарь поездок (`ItogiCalendarPage`) ====================

private data class CalendarDayCell(
    val date: LocalDate,
    val dayEpochSec: Double,
    val km: Double,
    val over: Boolean,
    val edge: Boolean,
    val isFuture: Boolean,
)

private data class CalendarMonthModel(
    val yearMonth: YearMonth,
    val leadingBlanks: Int,
    val cells: List<CalendarDayCell>,
    val totalKm: Double,
)

/**
 * Полноэкранный календарь поездок 1:1 с iOS `ItogiCalendarPage.swift`:
 * - `InlineNavBar` «Календарь»;
 * - закреплённая шапка дней недели (Пн..Вс);
 * - прокручиваемые месяцы с итогом километров, ячейками `дата / км / точка` и рамкой «сегодня»;
 * - тап по дню с поездками выбирает его на главном листе «Итогов».
 */
@Composable
fun ItogiCalendarPage(
    days: List<TripDay>,
    langCode: String,
    onPickDay: (Double) -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit = onBack,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)
    val zone = remember { ZoneId.systemDefault() }
    val today = remember { LocalDate.now(zone) }

    val months = remember(days, today) {
        val byDate = days.associateBy { CalendarBounds.localDate(it.dayEpochSec, zone) }
        val earliestDate = days.filter { it.trips > 0 }
            .minOfOrNull { CalendarBounds.localDate(it.dayEpochSec, zone) }
            ?: today
        val startYm = YearMonth.from(earliestDate)
        val endYm = YearMonth.from(today)
        val built = ArrayList<CalendarMonthModel>()
        var cursor = startYm
        while (!cursor.isAfter(endYm)) {
            val firstDay = cursor.atDay(1)
            val leading = firstDay.dayOfWeek.value - 1 // Пн = 0 .. Вс = 6
            val len = cursor.lengthOfMonth()
            var totalKm = 0.0
            val cells = (1..len).map { d ->
                val ld = cursor.atDay(d)
                val row = byDate[ld]
                val km = (row?.distanceMeters ?: 0.0) / 1000.0
                totalKm += km
                CalendarDayCell(
                    date = ld,
                    dayEpochSec = CalendarBounds.dateToEpochSec(ld, zone),
                    km = km,
                    over = (row?.overPasses ?: 0) > 0,
                    edge = (row?.edgePasses ?: 0) > 0,
                    isFuture = ld.isAfter(today),
                )
            }
            built.add(CalendarMonthModel(cursor, leading, cells, totalKm))
            cursor = cursor.plusMonths(1)
        }
        built
    }

    val listState = rememberLazyListState()
    LaunchedEffect(months.size) {
        if (months.isNotEmpty()) {
            listState.scrollToItem(months.lastIndex)
        }
    }

    val weekdays = if (uz) {
        listOf("Du", "Se", "Ch", "Pa", "Ju", "Sh", "Ya")
    } else {
        listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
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
                title = if (uz) "Taqvim" else "Календарь",
                onBack = onBack,
                onClose = onClose,
                contentPadding = PaddingValues(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
            )
            HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = RadarSpace.inset, vertical = RadarSpace.gap),
            ) {
                weekdays.forEach { w ->
                    Text(
                        text = w,
                        style = RadarTypography.captionSemibold,
                        color = colors.textTertiary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = RadarSpace.inset, vertical = RadarSpace.inset),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.section),
        ) {
            items(months, key = { it.yearMonth.toString() }) { month ->
                CalendarMonthBlock(
                    month = month,
                    today = today,
                    langCode = langCode,
                    onPickDay = onPickDay,
                )
            }
        }

        // Нижняя легенда
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.background)
                .navigationBarsPadding(),
        ) {
            HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (uz) "sana ostida — km" else "под датой — км",
                    style = RadarTypography.captionMedium,
                    color = colors.textSecondary,
                )
                Spacer(Modifier.width(RadarSpace.edge))
                Canvas(modifier = Modifier.size(6.dp)) { drawCircle(color = colors.chart.over) }
                Spacer(Modifier.width(RadarSpace.tight))
                Text(
                    text = if (uz) "oshirish" else "превышение",
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
                Spacer(Modifier.width(RadarSpace.inset))
                Canvas(modifier = Modifier.size(7.dp)) {
                    drawCircle(color = colors.chart.over, style = Stroke(width = 1.4.dp.toPx()))
                }
                Spacer(Modifier.width(RadarSpace.tight))
                Text(
                    text = if (uz) "chegarada" else "на грани",
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun CalendarMonthBlock(
    month: CalendarMonthModel,
    today: LocalDate,
    langCode: String,
    onPickDay: (Double) -> Unit,
) {
    val colors = LocalRadarColors.current
    val title = month.yearMonth.atDay(1)
        .format(DateTimeFormatter.ofPattern("LLLL yyyy", RadarFormatting.decimalLocale(langCode)))
        .replaceFirstChar { it.uppercaseChar() }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RadarSpace.tight),
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(
                text = title,
                style = RadarTypography.headline,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f),
            )
            if (month.totalKm > 0.0) {
                Text(
                    text = RadarFormatting.distance(month.totalKm * 1000.0, langCode),
                    style = RadarTypography.bodyMedium,
                    color = colors.textSecondary,
                )
            }
        }

        val totalSlots = month.leadingBlanks + month.cells.size
        val weeks = (totalSlots + 6) / 7
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (row in 0 until weeks) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (col in 0 until 7) {
                        val slot = row * 7 + col
                        val cellIdx = slot - month.leadingBlanks
                        if (cellIdx in month.cells.indices) {
                            CalendarDayTile(
                                cell = month.cells[cellIdx],
                                isToday = month.cells[cellIdx].date == today,
                                langCode = langCode,
                                onClick = { onPickDay(month.cells[cellIdx].dayEpochSec) },
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarDayTile(
    cell: CalendarDayCell,
    isToday: Boolean,
    langCode: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val driven = cell.km > 0.0
    val shape = RoundedCornerShape(RadarRadius.cornerSmall)

    val kmLabel = when {
        cell.isFuture -> " "
        driven -> formatBarKm(cell.km, langCode)
        else -> "—"
    }

    Column(
        modifier = modifier
            .defaultMinSize(minHeight = 56.dp)
            .clip(shape)
            .then(if (isToday) Modifier.border(1.dp, colors.textSecondary, shape) else Modifier)
            .then(if (driven) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(vertical = RadarSpace.tight, horizontal = RadarSpace.tight),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
    ) {
        Text(
            text = cell.date.dayOfMonth.toString(),
            style = if (isToday) RadarTypography.bodyBoldNumeral else RadarTypography.bodyMediumRegular,
            color = if (cell.isFuture) colors.textTertiary else colors.textPrimary,
            maxLines = 1,
        )
        Text(
            text = kmLabel,
            style = RadarTypography.captionSemibold,
            color = if (driven) colors.textSecondary else colors.textTertiary,
            maxLines = 1,
            overflow = TextOverflow.Clip,
        )
        Box(
            modifier = Modifier.height(RadarSpace.gap),
            contentAlignment = Alignment.Center,
        ) {
            if (cell.over) {
                Canvas(modifier = Modifier.size(6.dp)) { drawCircle(color = colors.chart.over) }
            } else if (cell.edge) {
                Canvas(modifier = Modifier.size(6.dp)) {
                    drawCircle(color = colors.chart.over, style = Stroke(width = 1.2.dp.toPx()))
                }
            }
        }
    }
}

// ==================== 6. Страница «Пробки / Скорость вне камер» (`RoadHabitPage`) ====================

@Composable
internal fun RoadHabitPage(
    isJams: Boolean,
    periodTitle: String,
    summary: PeriodSummary,
    langCode: String,
    onBack: () -> Unit,
    onClose: () -> Unit = onBack,
) {
    val colors = LocalRadarColors.current
    val uz = RadarFormatting.isUzbek(langCode)

    val valueText = if (isJams) {
        RadarFormatting.duration(summary.jamSeconds ?: 0.0, langCode)
    } else {
        val share = if (summary.limitKnownMeters >= 1000.0) {
            (summary.overLimitMeters / summary.limitKnownMeters).coerceIn(0.0, 1.0)
        } else null
        if (share == null) "—" else formatPercentShare(share, uz)
    }

    val captionText = if (isJams) {
        if (uz) {
            "rulda oʻtgan ${RadarFormatting.duration(summary.movingDuration, langCode)} dan tirbandlikda · 10 km/s dan sekin yurish"
        } else {
            "в пробках из ${RadarFormatting.duration(summary.movingDuration, langCode)} за рулём · стояли и ползли медленнее 10 км/ч"
        }
    } else {
        if (uz) {
            "cheklovi maʼlum ${RadarFormatting.distance(summary.limitKnownMeters, langCode)} dan ${RadarFormatting.distance(summary.overLimitMeters, langCode)} · 10+ km/s yuqori"
        } else {
            "${RadarFormatting.distance(summary.overLimitMeters, langCode)} из ${RadarFormatting.distance(summary.limitKnownMeters, langCode)} пути с известным лимитом · заметные превышения от 10 км/ч; путь у камер не входит"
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
                title = if (isJams) {
                    if (uz) "Tirbandliklar" else "Пробки"
                } else {
                    if (uz) "Kamerasiz tezlik" else "Скорость вне камер"
                },
                onBack = onBack,
                onClose = onClose,
                contentPadding = PaddingValues(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
            )
            HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            StatCard(modifier = Modifier.fillMaxWidth()) {
                Text(text = periodTitle, style = RadarTypography.caption, color = colors.textSecondary)
                Spacer(Modifier.height(4.dp))
                Text(text = valueText, style = RadarTypography.metric, color = colors.textPrimary)
                Spacer(Modifier.height(4.dp))
                Text(text = captionText, style = RadarTypography.caption, color = colors.textSecondary)
            }

            Text(
                text = if (isJams) {
                    if (uz) {
                        "Telefoningizdagi treklar boʻyicha hisoblaymiz: ketma-ket uch daqiqa 10 km/s dan sekin — tirbandlik, qisqa svetofor hisoblanmaydi."
                    } else {
                        "Считаем по вашим трекам на телефоне: три минуты подряд медленнее 10 км/ч — пробка, короткий светофор — нет. Заезды по пути не входят."
                    }
                } else {
                    if (uz) {
                        "Bu jarimalar haqida emas: kameralar oldidagi yoʻl bu yerga kirmaydi. OpenStreetMap yoʻl cheklovi maʼlum boʻlganda 10 km/s dan ortiq oshirishlarni hisoblaymiz."
                    } else {
                        "Это не про штрафы: путь у камер сюда не входит, у них своя карточка. Считаем по лимиту дороги из OpenStreetMap, когда он известен, и только заметные превышения — на 10 км/ч и больше. С телефона ничего не уходит."
                    }
                },
                style = RadarTypography.caption,
                color = colors.textSecondary,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

internal fun formatPercentShare(share: Double, uz: Boolean): String {
    val pct = (share * 100.0).roundToInt()
    if (pct == 0 && share > 0.0) return if (uz) "1 % dan kam" else "меньше 1 %"
    return "$pct\u00A0%"
}

// ==================== 7. Журнал заправок и зарядок (`EnergyJournalView`) ====================

@Composable
fun EnergyJournalView(
    userStore: UserPlacesAndCarStore,
    settings: AppSettings,
    langCode: String,
    onBack: () -> Unit,
    onClose: () -> Unit = onBack,
) {
    val colors = LocalRadarColors.current
    val scope = rememberCoroutineScope()
    val uz = RadarFormatting.isUzbek(langCode)

    val entries by userStore.energyEntries.collectAsStateWithLifecycle()
    val appState by settings.state.collectAsStateWithLifecycle()

    var editingEntry by remember { mutableStateOf<EnergyEntry?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }

    val zone = remember { ZoneId.systemDefault() }
    val currentMonth = remember { YearMonth.now(zone) }
    val monthEntries = remember(entries, currentMonth) {
        entries.filter {
            YearMonth.from(Instant.ofEpochSecond(it.dateEpochSec.toLong()).atZone(zone)) == currentMonth
        }
    }
    val monthSpend = remember(monthEntries) { monthEntries.sumOf { it.totalSum } }
    val monthVolume = remember(monthEntries) { monthEntries.sumOf { it.volume } }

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
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.background)
                .statusBarsPadding(),
        ) {
            SheetHeader(
                title = if (uz) "Yonilgʻi jurnali" else "Журнал заправок",
                onBack = onBack,
                onClose = onClose,
                contentPadding = PaddingValues(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
                accessory = {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button) {
                                editingEntry = null
                                showAddDialog = true
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        RadarUiIcon(name = "plus", tint = colors.accent, size = 20.dp)
                    }
                },
            )
            HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(RadarSpace.edge),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.edge),
        ) {
            item(key = "summary") {
                StatCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = if (uz) "Shu oydagi xarajatlar" else "Расходы за этот месяц",
                        style = RadarTypography.captionSemibold,
                        color = colors.textSecondary,
                    )
                    Spacer(Modifier.height(RadarSpace.tight))
                    Text(
                        text = RadarFormatting.money(monthSpend, langCode),
                        style = RadarTypography.metric,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = if (uz) {
                            "${monthEntries.size} ta yozuv · hajm ${RadarFormatting.formatDecimal(monthVolume, 1, langCode)}"
                        } else {
                            "Записей: ${monthEntries.size} · объём ${RadarFormatting.formatDecimal(monthVolume, 1, langCode)}"
                        },
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                    )

                    if (avgConsumption.isNotEmpty()) {
                        Spacer(Modifier.height(RadarSpace.inset))
                        HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
                        Spacer(Modifier.height(RadarSpace.inset))
                        Text(
                            text = if (uz) "Haqiqiy oʻrtacha sarf" else "Средний расход по одометру",
                            style = RadarTypography.captionSemibold,
                            color = colors.textSecondary,
                        )
                        Spacer(Modifier.height(RadarSpace.gap))
                        for ((kind, per100, distKm) in avgConsumption) {
                            val unit = energyUnit(kind, uz)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = RadarSpace.tight),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                            ) {
                                IconTile(
                                    icon = energyKindGlyph(kind),
                                    tone = IconTone.ofFuel(kind),
                                    size = 26.dp,
                                )
                                Text(
                                    text = "${energyKindTitle(kind, uz)} (${distKm.roundToInt()} ${if (uz) "km" else "км"})",
                                    style = RadarTypography.body,
                                    color = colors.textSecondary,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "${RadarFormatting.formatDecimal(per100, 1, langCode)} $unit/100",
                                    style = RadarTypography.bodyBoldNumeral,
                                    color = colors.textPrimary,
                                )
                            }
                        }
                    }
                }
            }

            if (entries.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        icon = "fuel",
                        iconTone = IconTone.NEUTRAL,
                        title = if (uz) "Yozuvlar hali yoʻq" else "Записей пока нет",
                        message = if (uz) {
                            "Yonilgʻi quyish yoki quvvatlashni yozib boring — oylik xarajat va 100 km ga oʻrtacha sarf hisoblanadi."
                        } else {
                            "Добавьте две заправки или зарядки с пробегом — появится средний расход и учёт трат по месяцам."
                        },
                        actionTitle = if (uz) "Yozuv qoʻshish" else "Добавить запись",
                        onAction = {
                            editingEntry = null
                            showAddDialog = true
                        },
                    )
                }
            } else {
                groupedByMonth.forEach { (ym, monthList) ->
                    val monthTitle = ym.atDay(1).format(
                        DateTimeFormatter.ofPattern("LLLL yyyy", RadarFormatting.decimalLocale(langCode)),
                    ).replaceFirstChar { it.uppercaseChar() }
                    val mSum = monthList.sumOf { it.totalSum }
                    item(key = "mg_$ym") {
                        Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = RadarSpace.tight),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = monthTitle,
                                    style = RadarTypography.headline,
                                    color = colors.textPrimary,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = RadarFormatting.money(mSum, langCode),
                                    style = RadarTypography.bodyMedium,
                                    color = colors.textSecondary,
                                )
                            }
                            RowGroup {
                                monthList.forEachIndexed { idx, entry ->
                                    if (idx > 0) RowDivider(insetStart = RowMetrics.dividerLeading)
                                    val glyph = energyKindGlyph(entry.energyKind)
                                    val details = buildList {
                                        add(RadarFormatting.fullDateTime(entry.dateEpochSec, langCode, zone))
                                        add("${RadarFormatting.formatDecimal(entry.volume, 1, langCode)} ${energyUnit(entry.energyKind, uz)}")
                                        val odo = entry.odometerKm
                                        if (odo != null) add("${odo.roundToInt()} ${if (uz) "km" else "км"}")
                                        val st = entry.stationName?.takeIf { it.isNotBlank() }
                                        if (st != null) add(st)
                                    }
                                    RowItem(
                                        title = energyKindTitle(entry.energyKind, uz),
                                        subtitle = details.joinToString(" · "),
                                        icon = glyph,
                                        iconTint = colors.textSecondary,
                                        iconTone = IconTone.ofFuel(entry.energyKind),
                                        trailingValue = RadarFormatting.money(entry.totalSum, langCode),
                                        trailingValueBold = true,
                                        showChevron = true,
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

    fun saveEntry() {
        val vol = parsedVolume ?: return
        val sum = parsedSum ?: return
        val odo = odometerText.filter { it.isDigit() }.toDoubleOrNull()
        onSave(
            EnergyEntry(
                id = initial?.id ?: UUID.randomUUID().toString(),
                dateEpochSec = initial?.dateEpochSec ?: (System.currentTimeMillis() / 1000.0),
                energyKind = kind,
                volume = vol,
                totalSum = sum,
                odometerKm = odo,
                stationName = stationText.trim().takeIf { it.isNotEmpty() },
            ),
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background),
            color = colors.background,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.background),
                ) {
                    SheetHeader(
                        title = if (initial == null) {
                            if (uz) "Yangi yozuv" else "Новая запись"
                        } else {
                            if (uz) "Yozuv" else "Запись"
                        },
                        onClose = onDismiss,
                        contentPadding = PaddingValues(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
                        accessory = {
                            PillButton(
                                text = if (uz) "Saqlash" else "Сохранить",
                                onClick = ::saveEntry,
                                enabled = canSave,
                                style = PillButtonStyle.ACCENT,
                            )
                        },
                    )
                    HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(RadarSpace.edge),
                    verticalArrangement = Arrangement.spacedBy(RadarSpace.edge),
                ) {
                    val kinds = listOf("gasoline", "methane", "propane", "electric")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                    ) {
                        kinds.take(2).forEach { k ->
                            ChoiceChip(
                                label = energyKindTitle(k, uz),
                                selected = kind == k,
                                onClick = { kind = k },
                                icon = energyKindGlyph(k),
                                tone = IconTone.ofFuel(k),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                    ) {
                        kinds.drop(2).forEach { k ->
                            ChoiceChip(
                                label = energyKindTitle(k, uz),
                                selected = kind == k,
                                onClick = { kind = k },
                                icon = energyKindGlyph(k),
                                tone = IconTone.ofFuel(k),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                        ItogiSectionHeader(if (uz) "Koʻrsatkichlar" else "Данные")
                        RowGroup {
                            EnergyInputRow(
                                label = "${if (uz) "Hajm" else "Объём"}, ${energyUnit(kind, uz)}",
                                value = volumeText,
                                placeholder = "0",
                                keyboardType = KeyboardType.Decimal,
                                onValueChange = { volumeText = it },
                            )
                            RowDivider(insetStart = RadarSpace.edge)
                            EnergyInputRow(
                                label = if (uz) "Summa, soʻm" else "Сумма, сум",
                                value = totalText,
                                placeholder = "0",
                                keyboardType = KeyboardType.Number,
                                onValueChange = { totalText = it.filter { ch -> ch.isDigit() } },
                            )
                            RowDivider(insetStart = RadarSpace.edge)
                            EnergyInputRow(
                                label = if (uz) "Odometr, km" else "Пробег, км",
                                value = odometerText,
                                placeholder = if (uz) "ixtiyoriy" else "не указан",
                                keyboardType = KeyboardType.Number,
                                onValueChange = { odometerText = it.filter { ch -> ch.isDigit() } },
                            )
                            RowDivider(insetStart = RadarSpace.edge)
                            EnergyInputRow(
                                label = if (uz) "Shoxobcha" else "АЗС / станция",
                                value = stationText,
                                placeholder = if (uz) "ixtiyoriy" else "не указана",
                                keyboardType = KeyboardType.Text,
                                onValueChange = { stationText = it },
                            )
                        }
                    }

                    if (onDelete != null) {
                        SecondaryButton(
                            text = if (uz) "Yozuvni oʻchirish" else "Удалить запись",
                            onClick = onDelete,
                            destructive = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EnergyInputRow(
    label: String,
    value: String,
    placeholder: String,
    keyboardType: KeyboardType,
    onValueChange: (String) -> Unit,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text = label, style = RadarTypography.body, color = colors.textPrimary)
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = RadarTypography.body,
                    color = colors.textTertiary,
                    textAlign = TextAlign.End,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                textStyle = RadarTypography.body.copy(color = colors.textPrimary, textAlign = TextAlign.End),
                cursorBrush = SolidColor(colors.accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private fun energyKindGlyph(kind: String): String = when (kind) {
    "methane" -> "cng"
    "propane" -> "lpg"
    "electric" -> "charging"
    else -> "fuel"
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
