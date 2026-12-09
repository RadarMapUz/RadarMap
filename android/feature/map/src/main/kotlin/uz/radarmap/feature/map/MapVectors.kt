package uz.radarmap.feature.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uz.radarmap.domain.LaneArrow
import uz.radarmap.domain.ManeuverKind
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Набор векторных иконок карты на Compose Canvas (сетка 24×24).
 * Исключает зависимость от `material-icons-extended` и гарантирует чёткость на любом DPI.
 */

@Composable
internal fun ManeuverArrowIcon(
    kind: ManeuverKind,
    roundaboutExit: Int?,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
) {
    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val stroke = Stroke(
                width = w * 0.115f,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            )
            when (kind) {
                ManeuverKind.STRAIGHT -> drawStraightArrow(w, h, tint, stroke)
                ManeuverKind.LEFT -> drawTurnArrow(w, h, tint, stroke, left = true)
                ManeuverKind.RIGHT -> drawTurnArrow(w, h, tint, stroke, left = false)
                ManeuverKind.SLIGHT_LEFT -> drawSlightArrow(w, h, tint, stroke, left = true)
                ManeuverKind.SLIGHT_RIGHT -> drawSlightArrow(w, h, tint, stroke, left = false)
                ManeuverKind.SHARP_LEFT -> drawSharpArrow(w, h, tint, stroke, left = true)
                ManeuverKind.SHARP_RIGHT -> drawSharpArrow(w, h, tint, stroke, left = false)
                ManeuverKind.UTURN -> drawUturnArrow(w, h, tint, stroke)
                ManeuverKind.ROUNDABOUT -> drawRoundaboutIcon(w, h, tint, stroke)
                ManeuverKind.ARRIVE -> drawArriveFlag(w, h, tint, stroke)
            }
        }
        if (kind == ManeuverKind.ROUNDABOUT && roundaboutExit != null && roundaboutExit > 0) {
            Text(
                text = roundaboutExit.toString(),
                color = tint,
                fontSize = (size.value * 0.34f).sp,
                fontWeight = FontWeight.Black,
            )
        }
    }
}

private fun DrawScope.drawStraightArrow(w: Float, h: Float, tint: Color, stroke: Stroke) {
    val p = Path().apply {
        moveTo(w * 0.50f, h * 0.84f)
        lineTo(w * 0.50f, h * 0.20f)
        moveTo(w * 0.28f, h * 0.42f)
        lineTo(w * 0.50f, h * 0.18f)
        lineTo(w * 0.72f, h * 0.42f)
    }
    drawPath(p, color = tint, style = stroke)
}

private fun DrawScope.drawTurnArrow(w: Float, h: Float, tint: Color, stroke: Stroke, left: Boolean) {
    val startX = if (left) w * 0.66f else w * 0.34f
    val tipX = if (left) w * 0.20f else w * 0.80f
    val headBackX = if (left) w * 0.38f else w * 0.62f
    val cornerY = h * 0.38f
    val p = Path().apply {
        moveTo(startX, h * 0.84f)
        lineTo(startX, cornerY + h * 0.08f)
        quadraticTo(startX, cornerY, startX + (if (left) -w * 0.10f else w * 0.10f), cornerY)
        lineTo(tipX, cornerY)
        moveTo(headBackX, cornerY - h * 0.18f)
        lineTo(tipX, cornerY)
        lineTo(headBackX, cornerY + h * 0.18f)
    }
    drawPath(p, color = tint, style = stroke)
}

private fun DrawScope.drawSlightArrow(w: Float, h: Float, tint: Color, stroke: Stroke, left: Boolean) {
    val startX = if (left) w * 0.62f else w * 0.38f
    val tipX = if (left) w * 0.26f else w * 0.74f
    val wing1X = if (left) w * 0.26f else w * 0.74f
    val wing2X = if (left) w * 0.50f else w * 0.50f
    val p = Path().apply {
        moveTo(startX, h * 0.84f)
        lineTo(startX, h * 0.56f)
        lineTo(tipX, h * 0.22f)
        moveTo(wing1X, h * 0.44f)
        lineTo(tipX, h * 0.22f)
        lineTo(wing2X, h * 0.22f)
    }
    drawPath(p, color = tint, style = stroke)
}

private fun DrawScope.drawSharpArrow(w: Float, h: Float, tint: Color, stroke: Stroke, left: Boolean) {
    val startX = if (left) w * 0.68f else w * 0.32f
    val tipX = if (left) w * 0.24f else w * 0.76f
    val p = Path().apply {
        moveTo(startX, h * 0.84f)
        lineTo(startX, h * 0.30f)
        quadraticTo(startX, h * 0.18f, (startX + tipX) * 0.5f, h * 0.28f)
        lineTo(tipX, h * 0.62f)
        moveTo(tipX, h * 0.38f)
        lineTo(tipX, h * 0.62f)
        lineTo(if (left) tipX + w * 0.22f else tipX - w * 0.22f, h * 0.56f)
    }
    drawPath(p, color = tint, style = stroke)
}

private fun DrawScope.drawUturnArrow(w: Float, h: Float, tint: Color, stroke: Stroke) {
    val p = Path().apply {
        moveTo(w * 0.68f, h * 0.84f)
        lineTo(w * 0.68f, h * 0.36f)
        arcTo(
            rect = Rect(w * 0.28f, h * 0.16f, w * 0.68f, h * 0.56f),
            startAngleDegrees = 0f,
            sweepAngleDegrees = -180f,
            forceMoveTo = false,
        )
        lineTo(w * 0.28f, h * 0.72f)
        moveTo(w * 0.14f, h * 0.56f)
        lineTo(w * 0.28f, h * 0.72f)
        lineTo(w * 0.42f, h * 0.56f)
    }
    drawPath(p, color = tint, style = stroke)
}

private fun DrawScope.drawRoundaboutIcon(w: Float, h: Float, tint: Color, stroke: Stroke) {
    val radius = w * 0.27f
    drawCircle(
        color = tint,
        radius = radius,
        center = Offset(w * 0.50f, h * 0.48f),
        style = Stroke(width = w * 0.095f),
    )
    drawLine(
        color = tint,
        start = Offset(w * 0.50f, h * 0.86f),
        end = Offset(w * 0.50f, h * 0.75f),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round,
    )
}

private fun DrawScope.drawArriveFlag(w: Float, h: Float, tint: Color, stroke: Stroke) {
    val p = Path().apply {
        moveTo(w * 0.28f, h * 0.84f)
        lineTo(w * 0.28f, h * 0.18f)
        lineTo(w * 0.76f, h * 0.24f)
        lineTo(w * 0.76f, h * 0.54f)
        lineTo(w * 0.28f, h * 0.50f)
    }
    drawPath(p, color = tint, style = stroke)
}

/** Стрелка(и) одной полосы движения для [LaneRowView]. */
@Composable
internal fun LaneArrowCanvas(
    arrows: List<LaneArrow>,
    isValid: Boolean,
    activeColor: Color,
    inactiveColor: Color,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
) {
    val color = if (isValid) activeColor else inactiveColor
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = Stroke(
            width = w * 0.11f,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )
        for (arrow in arrows) {
            when (arrow) {
                LaneArrow.STRAIGHT -> drawStraightArrow(w, h, color, stroke)
                LaneArrow.LEFT -> drawTurnArrow(w, h, color, stroke, left = true)
                LaneArrow.RIGHT -> drawTurnArrow(w, h, color, stroke, left = false)
                LaneArrow.SLIGHT_LEFT -> drawSlightArrow(w, h, color, stroke, left = true)
                LaneArrow.SLIGHT_RIGHT -> drawSlightArrow(w, h, color, stroke, left = false)
                LaneArrow.SHARP_LEFT -> drawSharpArrow(w, h, color, stroke, left = true)
                LaneArrow.SHARP_RIGHT -> drawSharpArrow(w, h, color, stroke, left = false)
                LaneArrow.UTURN -> drawUturnArrow(w, h, color, stroke)
            }
        }
    }
}

/** Поворотная стрелка направления (относительный азимут камеры или припаркованной машины). */
@Composable
internal fun DirectionArrowIcon(
    angleDegrees: Float,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        rotate(degrees = angleDegrees) {
            val cone = Path().apply {
                moveTo(w * 0.50f, h * 0.12f)
                lineTo(w * 0.84f, h * 0.84f)
                lineTo(w * 0.50f, h * 0.68f)
                lineTo(w * 0.16f, h * 0.84f)
                close()
            }
            drawPath(cone, color = tint)
        }
    }
}

@Composable
internal fun LayersIcon(tint: Color, modifier: Modifier = Modifier, size: Dp = 22.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = Stroke(width = w * 0.085f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val topDiamond = Path().apply {
            moveTo(w * 0.50f, h * 0.14f)
            lineTo(w * 0.86f, h * 0.34f)
            lineTo(w * 0.50f, h * 0.54f)
            lineTo(w * 0.14f, h * 0.34f)
            close()
        }
        val midChevron = Path().apply {
            moveTo(w * 0.14f, h * 0.52f)
            lineTo(w * 0.50f, h * 0.72f)
            lineTo(w * 0.86f, h * 0.52f)
        }
        val lowChevron = Path().apply {
            moveTo(w * 0.14f, h * 0.68f)
            lineTo(w * 0.50f, h * 0.88f)
            lineTo(w * 0.86f, h * 0.68f)
        }
        drawPath(topDiamond, color = tint, style = stroke)
        drawPath(midChevron, color = tint, style = stroke)
        drawPath(lowChevron, color = tint, style = stroke)
    }
}

@Composable
internal fun SoundIcon(muted: Boolean, tint: Color, modifier: Modifier = Modifier, size: Dp = 22.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = Stroke(width = w * 0.085f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val body = Path().apply {
            moveTo(w * 0.16f, h * 0.40f)
            lineTo(w * 0.34f, h * 0.40f)
            lineTo(w * 0.54f, h * 0.22f)
            lineTo(w * 0.54f, h * 0.78f)
            lineTo(w * 0.34f, h * 0.60f)
            lineTo(w * 0.16f, h * 0.60f)
            close()
        }
        drawPath(body, color = tint, style = stroke)
        if (muted) {
            drawLine(tint, Offset(w * 0.68f, h * 0.36f), Offset(w * 0.88f, h * 0.64f), stroke.width, StrokeCap.Round)
            drawLine(tint, Offset(w * 0.88f, h * 0.36f), Offset(w * 0.68f, h * 0.64f), stroke.width, StrokeCap.Round)
        } else {
            drawArc(
                color = tint,
                startAngle = -42f,
                sweepAngle = 84f,
                useCenter = false,
                topLeft = Offset(w * 0.50f, h * 0.34f),
                size = Size(w * 0.24f, h * 0.32f),
                style = stroke,
            )
            drawArc(
                color = tint,
                startAngle = -45f,
                sweepAngle = 90f,
                useCenter = false,
                topLeft = Offset(w * 0.54f, h * 0.22f),
                size = Size(w * 0.34f, h * 0.56f),
                style = stroke,
            )
        }
    }
}

@Composable
internal fun RecenterIcon(tint: Color, modifier: Modifier = Modifier, size: Dp = 22.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = Stroke(width = w * 0.085f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val p = Path().apply {
            moveTo(w * 0.84f, h * 0.16f)
            lineTo(w * 0.16f, h * 0.48f)
            lineTo(w * 0.48f, h * 0.54f)
            lineTo(w * 0.54f, h * 0.84f)
            close()
        }
        drawPath(p, color = tint, style = stroke)
    }
}

@Composable
internal fun SearchIcon(tint: Color, modifier: Modifier = Modifier, size: Dp = 20.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val strokeW = w * 0.10f
        drawCircle(
            color = tint,
            radius = w * 0.28f,
            center = Offset(w * 0.44f, h * 0.44f),
            style = Stroke(width = strokeW),
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.65f, h * 0.65f),
            end = Offset(w * 0.86f, h * 0.86f),
            strokeWidth = strokeW,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
internal fun HomeIcon(tint: Color, modifier: Modifier = Modifier, size: Dp = 18.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = Stroke(width = w * 0.095f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val p = Path().apply {
            moveTo(w * 0.14f, h * 0.48f)
            lineTo(w * 0.50f, h * 0.18f)
            lineTo(w * 0.86f, h * 0.48f)
            moveTo(w * 0.24f, h * 0.46f)
            lineTo(w * 0.24f, h * 0.84f)
            lineTo(w * 0.76f, h * 0.84f)
            lineTo(w * 0.76f, h * 0.46f)
        }
        drawPath(p, color = tint, style = stroke)
    }
}

@Composable
internal fun WorkIcon(tint: Color, modifier: Modifier = Modifier, size: Dp = 18.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.14f, h * 0.34f),
            size = Size(w * 0.72f, h * 0.50f),
            cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
            style = stroke,
        )
        val handle = Path().apply {
            moveTo(w * 0.36f, h * 0.34f)
            lineTo(w * 0.36f, h * 0.22f)
            lineTo(w * 0.64f, h * 0.22f)
            lineTo(w * 0.64f, h * 0.34f)
        }
        drawPath(handle, color = tint, style = stroke)
    }
}

@Composable
internal fun StatsIcon(tint: Color, modifier: Modifier = Modifier, size: Dp = 20.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val barW = w * 0.16f
        val r = CornerRadius(w * 0.05f, w * 0.05f)
        drawRoundRect(tint, Offset(w * 0.16f, h * 0.52f), Size(barW, h * 0.32f), r)
        drawRoundRect(tint, Offset(w * 0.42f, h * 0.24f), Size(barW, h * 0.60f), r)
        drawRoundRect(tint, Offset(w * 0.68f, h * 0.38f), Size(barW, h * 0.46f), r)
    }
}

@Composable
internal fun FinesIcon(tint: Color, modifier: Modifier = Modifier, size: Dp = 20.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.20f, h * 0.14f),
            size = Size(w * 0.60f, h * 0.72f),
            cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
            style = stroke,
        )
        drawLine(tint, Offset(w * 0.34f, h * 0.38f), Offset(w * 0.66f, h * 0.38f), stroke.width, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.34f, h * 0.56f), Offset(w * 0.60f, h * 0.56f), stroke.width, StrokeCap.Round)
    }
}

@Composable
internal fun SettingsIcon(tint: Color, modifier: Modifier = Modifier, size: Dp = 20.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val cx = w * 0.50f
        val cy = h * 0.50f
        val strokeW = w * 0.09f
        drawCircle(tint, radius = w * 0.16f, center = Offset(cx, cy), style = Stroke(width = strokeW))
        drawCircle(tint, radius = w * 0.31f, center = Offset(cx, cy), style = Stroke(width = strokeW * 0.75f))
        for (i in 0 until 8) {
            val rad = Math.toRadians(i * 45.0)
            val x1 = cx + (w * 0.31f * cos(rad)).toFloat()
            val y1 = cy + (h * 0.31f * sin(rad)).toFloat()
            val x2 = cx + (w * 0.42f * cos(rad)).toFloat()
            val y2 = cy + (h * 0.42f * sin(rad)).toFloat()
            drawLine(tint, Offset(x1, y1), Offset(x2, y2), strokeW, StrokeCap.Round)
        }
    }
}

@Composable
internal fun MenuDotsIcon(tint: Color, modifier: Modifier = Modifier, size: Dp = 20.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val cy = this.size.height * 0.5f
        val r = w * 0.095f
        drawCircle(tint, r, Offset(w * 0.22f, cy))
        drawCircle(tint, r, Offset(w * 0.50f, cy))
        drawCircle(tint, r, Offset(w * 0.78f, cy))
    }
}

@Composable
internal fun StopSquareIcon(tint: Color, modifier: Modifier = Modifier, size: Dp = 18.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.22f, h * 0.22f),
            size = Size(w * 0.56f, h * 0.56f),
            cornerRadius = CornerRadius(w * 0.14f, w * 0.14f),
        )
    }
}

@Composable
internal fun RouteIcon(tint: Color, modifier: Modifier = Modifier, size: Dp = 18.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = Stroke(width = w * 0.10f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawCircle(tint, w * 0.10f, Offset(w * 0.26f, h * 0.76f))
        drawCircle(tint, w * 0.10f, Offset(w * 0.74f, h * 0.24f))
        val p = Path().apply {
            moveTo(w * 0.26f, h * 0.66f)
            lineTo(w * 0.26f, h * 0.40f)
            quadraticTo(w * 0.26f, h * 0.24f, w * 0.44f, h * 0.24f)
            lineTo(w * 0.64f, h * 0.24f)
        }
        drawPath(p, color = tint, style = stroke)
    }
}

/** Текстовое обозначение азимута (0..360°) на RU / UZ. */
internal fun formatCompassHeading(degrees: Int, isUz: Boolean): String {
    val norm = ((degrees % 360) + 360) % 360
    val idx = ((norm + 22.5) / 45.0).toInt() % 8
    val ru = arrayOf("С", "СВ", "В", "ЮВ", "Ю", "ЮЗ", "З", "СЗ")
    val uz = arrayOf("Sh", "Sh-Shq", "Shq", "J-Shq", "J", "J-Gʻ", "Gʻ", "Sh-Gʻ")
    return "${if (isUz) uz[idx] else ru[idx]} (${norm}°)"
}

/** Чёткое текстовое описание манёвра для RU / UZ. */
internal fun maneuverTitle(kind: ManeuverKind, roundaboutExit: Int?, isUz: Boolean): String =
    if (isUz) {
        when (kind) {
            ManeuverKind.STRAIGHT -> "Toʻgʻriga yuring"
            ManeuverKind.LEFT -> "Chapga buriling"
            ManeuverKind.RIGHT -> "Oʻngga buriling"
            ManeuverKind.SLIGHT_LEFT -> "Biroz chaproqqa"
            ManeuverKind.SLIGHT_RIGHT -> "Biroz oʻngroqqa"
            ManeuverKind.SHARP_LEFT -> "Keskin chapga"
            ManeuverKind.SHARP_RIGHT -> "Keskin oʻngga"
            ManeuverKind.UTURN -> "Qayrilib oling"
            ManeuverKind.ROUNDABOUT -> if (roundaboutExit != null && roundaboutExit > 0) {
                "Aylanada $roundaboutExit-chiqish"
            } else {
                "Aylana yoʻl"
            }
            ManeuverKind.ARRIVE -> "Manzilga yetdingiz"
        }
    } else {
        when (kind) {
            ManeuverKind.STRAIGHT -> "Прямо"
            ManeuverKind.LEFT -> "Поверните налево"
            ManeuverKind.RIGHT -> "Поверните направо"
            ManeuverKind.SLIGHT_LEFT -> "Плавно левее"
            ManeuverKind.SLIGHT_RIGHT -> "Плавно правее"
            ManeuverKind.SHARP_LEFT -> "Круто налево"
            ManeuverKind.SHARP_RIGHT -> "Круто направо"
            ManeuverKind.UTURN -> "Разворот"
            ManeuverKind.ROUNDABOUT -> if (roundaboutExit != null && roundaboutExit > 0) {
                "На кольце $roundaboutExit-й съезд"
            } else {
                "Круговое движение"
            }
            ManeuverKind.ARRIVE -> "Вы на месте"
        }
    }

/** Форматирование расстояния с разделением на число и единицу для крупного счётчика тревоги. */
internal fun splitDistanceParts(meters: Double, langCode: String): Pair<String, String> {
    val formatted = uz.radarmap.designsystem.RadarFormatting.distance(meters, langCode)
    val nbspIdx = formatted.lastIndexOf('\u00A0')
    return if (nbspIdx > 0) {
        formatted.substring(0, nbspIdx) to formatted.substring(nbspIdx + 1)
    } else {
        formatted to ""
    }
}

/** Расчёт количества горящих делений прогресс-шкалы приближения к камере (1..segments). */
internal fun approachLitSegments(distanceMeters: Double, radiusMeters: Double, count: Int): Int {
    val safeRadius = radiusMeters.coerceAtLeast(1.0)
    val share = (1.0 - distanceMeters / safeRadius).coerceIn(0.0, 1.0)
    return (share * count).roundToInt().coerceIn(1, count)
}
