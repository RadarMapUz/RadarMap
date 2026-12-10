package uz.radarmap.designsystem

import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Рендер любого глифа из сгенерированного `IconPaths.glyphs` (сетка 24×24, `minLine = 1.5dp`).
 */
@Composable
fun RadarGlyphIcon(
    glyph: String,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
) {
    val parts = IconPaths.glyphs[glyph]
    if (parts != null) {
        Canvas(modifier = modifier.size(size)) {
            val rect = RectF(0f, 0f, this.size.width, this.size.height)
            val scale = this.size.width / 24f
            val minStrokePx = 1.5.dp.toPx()
            for (part in parts) {
                if (part.bareOnly) continue
                val composePath = IconPaths.path(part.d, rect, 24.0).asComposePath().apply {
                    fillType = if (part.evenOdd) PathFillType.EvenOdd else PathFillType.NonZero
                }
                if (part.role == IconPaths.Role.FILL) {
                    drawPath(composePath, color = tint, style = Fill)
                } else {
                    drawPath(
                        path = composePath,
                        color = tint,
                        style = Stroke(
                            width = (part.width.toFloat() * scale * 1.1f).coerceAtLeast(minStrokePx),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                        ),
                    )
                }
            }
        }
    } else {
        RadarUiIcon(name = glyph, tint = tint, size = size, modifier = modifier)
    }
}

/**
 * Единая библиотека векторных UI-иконок 24×24 (аналоги SF Symbols без тяжёлых шрифтов и без Unicode-символов `✕/›/‹`).
 * Сначала ищет UI-иконку, затем падает обратно в `IconPaths.glyphs`.
 */
@Composable
fun RadarUiIcon(
    name: String,
    tint: Color,
    size: Dp = 20.dp,
    modifier: Modifier = Modifier,
    strokeScale: Float = 1f,
) {
    val hasDirect = name in DIRECT_UI_ICONS
    if (!hasDirect && IconPaths.glyphs.containsKey(name)) {
        RadarGlyphIcon(glyph = name, tint = tint, size = size, modifier = modifier)
        return
    }
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val s = minOf(w, h) / 24f
        val sw = (2.1f * s * strokeScale).coerceAtLeast(1.4.dp.toPx())
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawUiIcon(name, tint, s, stroke)
    }
}

private val DIRECT_UI_ICONS = setOf(
    "xmark", "chevronRight", "chevronLeft", "chevronDown", "chevronUp",
    "ellipsis", "search", "plus", "minus", "check", "checkCircle", "checkSeal",
    "play", "stop", "speakerOn", "speakerOff", "location", "locationFill",
    "locationNorth", "routeOverview", "routeArrow", "home", "work",
    "chart", "layers", "settings", "bell", "bellBadge", "shieldCheck",
    "lockShield", "doc", "creditCard", "calendar", "clock", "person2",
    "sparkles", "globe", "questionCircle", "infoCircle", "handRaised",
    "trash", "pencil", "share", "download", "arrowUp", "arrowUpRight",
    "warningTriangle", "exclamationCircle", "lightbulb", "target", "trophy",
    "archive", "gauge", "pauseCircle", "map", "scope", "seatbelt",
    "steeringWheel", "undo", "copy", "paste", "reportTriangle", "pin",
    "circle", "menu", "eyeSlash", "playRect",
)

private fun DrawScope.drawUiIcon(name: String, color: Color, s: Float, stroke: Stroke) {
    fun p(x: Float, y: Float) = Offset(x * s, y * s)
    when (name) {
        "xmark" -> {
            drawLine(color, p(6f, 6f), p(18f, 18f), stroke.width, StrokeCap.Round)
            drawLine(color, p(18f, 6f), p(6f, 18f), stroke.width, StrokeCap.Round)
        }
        "chevronRight" -> {
            val path = Path().apply { moveTo(9f * s, 5.5f * s); lineTo(15.5f * s, 12f * s); lineTo(9f * s, 18.5f * s) }
            drawPath(path, color, style = stroke)
        }
        "chevronLeft" -> {
            val path = Path().apply { moveTo(15f * s, 5.5f * s); lineTo(8.5f * s, 12f * s); lineTo(15f * s, 18.5f * s) }
            drawPath(path, color, style = stroke)
        }
        "chevronDown" -> {
            val path = Path().apply { moveTo(5.5f * s, 9f * s); lineTo(12f * s, 15.5f * s); lineTo(18.5f * s, 9f * s) }
            drawPath(path, color, style = stroke)
        }
        "chevronUp" -> {
            val path = Path().apply { moveTo(5.5f * s, 15f * s); lineTo(12f * s, 8.5f * s); lineTo(18.5f * s, 15f * s) }
            drawPath(path, color, style = stroke)
        }
        "ellipsis" -> {
            val r = 1.9f * s
            drawCircle(color, r, p(5.5f, 12f))
            drawCircle(color, r, p(12f, 12f))
            drawCircle(color, r, p(18.5f, 12f))
        }
        "search" -> {
            drawCircle(color, 6.2f * s, p(10.5f, 10.5f), style = stroke)
            drawLine(color, p(15.2f, 15.2f), p(20f, 20f), stroke.width, StrokeCap.Round)
        }
        "plus" -> {
            drawLine(color, p(12f, 5f), p(12f, 19f), stroke.width, StrokeCap.Round)
            drawLine(color, p(5f, 12f), p(19f, 12f), stroke.width, StrokeCap.Round)
        }
        "minus" -> {
            drawLine(color, p(5f, 12f), p(19f, 12f), stroke.width, StrokeCap.Round)
        }
        "check" -> {
            val path = Path().apply {
                moveTo(5f * s, 12.5f * s)
                lineTo(10f * s, 17.5f * s)
                lineTo(19f * s, 7f * s)
            }
            drawPath(path, color, style = stroke)
        }
        "circle" -> {
            drawCircle(color, 8.5f * s, p(12f, 12f), style = stroke)
        }
        "checkCircle", "checkSeal" -> {
            drawCircle(color, 9.2f * s, p(12f, 12f), style = Fill)
            val tick = Path().apply {
                moveTo(7.8f * s, 12.2f * s)
                lineTo(10.8f * s, 15.2f * s)
                lineTo(16.4f * s, 9.2f * s)
            }
            drawPath(tick, Color.White, style = Stroke(width = (2.2f * s).coerceAtLeast(1.5.dp.toPx()), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        "play" -> {
            val path = Path().apply {
                moveTo(7.5f * s, 5.2f * s)
                lineTo(19.2f * s, 12f * s)
                lineTo(7.5f * s, 18.8f * s)
                close()
            }
            drawPath(path, color, style = Fill)
        }
        "playRect" -> {
            drawRoundRect(color, topLeft = p(3f, 5.5f), size = Size(18f * s, 13f * s), cornerRadius = CornerRadius(3.5f * s), style = stroke)
            val tri = Path().apply {
                moveTo(10f * s, 9f * s)
                lineTo(15.8f * s, 12f * s)
                lineTo(10f * s, 15f * s)
                close()
            }
            drawPath(tri, color, style = Fill)
        }
        "stop" -> {
            drawRoundRect(color, topLeft = p(6.5f, 6.5f), size = Size(11f * s, 11f * s), cornerRadius = CornerRadius(2.4f * s))
        }
        "speakerOn" -> {
            val body = Path().apply {
                moveTo(4f * s, 9.5f * s)
                lineTo(8f * s, 9.5f * s)
                lineTo(13f * s, 5.2f * s)
                lineTo(13f * s, 18.8f * s)
                lineTo(8f * s, 14.5f * s)
                lineTo(4f * s, 14.5f * s)
                close()
            }
            drawPath(body, color, style = Fill)
            drawArc(color, -40f, 80f, false, topLeft = p(13.5f, 7.5f), size = Size(4.8f * s, 9f * s), style = stroke)
            drawArc(color, -45f, 90f, false, topLeft = p(14.5f, 4.8f), size = Size(7f * s, 14.4f * s), style = stroke)
        }
        "speakerOff" -> {
            val body = Path().apply {
                moveTo(4f * s, 9.5f * s)
                lineTo(8f * s, 9.5f * s)
                lineTo(13f * s, 5.2f * s)
                lineTo(13f * s, 18.8f * s)
                lineTo(8f * s, 14.5f * s)
                lineTo(4f * s, 14.5f * s)
                close()
            }
            drawPath(body, color, style = Fill)
            drawLine(color, p(16f, 9f), p(21f, 15f), stroke.width, StrokeCap.Round)
            drawLine(color, p(21f, 9f), p(16f, 15f), stroke.width, StrokeCap.Round)
        }
        "location" -> {
            val path = Path().apply {
                moveTo(20f * s, 4f * s)
                lineTo(11.5f * s, 20.5f * s)
                lineTo(10.3f * s, 13.7f * s)
                lineTo(3.5f * s, 12.5f * s)
                close()
            }
            drawPath(path, color, style = stroke)
        }
        "locationFill" -> {
            val path = Path().apply {
                moveTo(20.2f * s, 3.8f * s)
                lineTo(11.5f * s, 20.8f * s)
                lineTo(10.2f * s, 13.8f * s)
                lineTo(3.2f * s, 12.5f * s)
                close()
            }
            drawPath(path, color, style = Fill)
        }
        "locationNorth" -> {
            val path = Path().apply {
                moveTo(12f * s, 3.5f * s)
                lineTo(18.5f * s, 19.5f * s)
                lineTo(12f * s, 15.8f * s)
                lineTo(5.5f * s, 19.5f * s)
                close()
            }
            drawPath(path, color, style = Fill)
        }
        "routeOverview" -> {
            drawCircle(color, 2.2f * s, p(6f, 6f), style = stroke)
            drawCircle(color, 2.2f * s, p(18f, 18f), style = Fill)
            val curve = Path().apply {
                moveTo(8.5f * s, 6f * s)
                lineTo(14.5f * s, 6f * s)
                cubicTo(17.5f * s, 6f * s, 17.5f * s, 12f * s, 12f * s, 12f * s)
                cubicTo(6.5f * s, 12f * s, 6.5f * s, 18f * s, 9.5f * s, 18f * s)
                lineTo(15.5f * s, 18f * s)
            }
            drawPath(curve, color, style = stroke)
        }
        "routeArrow" -> {
            drawCircle(color, 10f * s, p(12f, 12f), style = Fill)
            val arrow = Path().apply {
                moveTo(9.2f * s, 16.5f * s)
                lineTo(9.2f * s, 11.4f * s)
                lineTo(15.2f * s, 11.4f * s)
            }
            drawPath(arrow, Color.White, style = Stroke(width = (2.1f * s).coerceAtLeast(1.4.dp.toPx()), cap = StrokeCap.Round, join = StrokeJoin.Round))
            val head = Path().apply {
                moveTo(13.2f * s, 8.6f * s)
                lineTo(16.4f * s, 11.4f * s)
                lineTo(13.2f * s, 14.2f * s)
            }
            drawPath(head, Color.White, style = Stroke(width = (2.1f * s).coerceAtLeast(1.4.dp.toPx()), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        "home" -> {
            val roof = Path().apply {
                moveTo(3.5f * s, 11.5f * s)
                lineTo(12f * s, 4.2f * s)
                lineTo(20.5f * s, 11.5f * s)
            }
            drawPath(roof, color, style = stroke)
            val body = Path().apply {
                moveTo(6f * s, 10.2f * s)
                lineTo(6f * s, 19.2f * s)
                lineTo(18f * s, 19.2f * s)
                lineTo(18f * s, 10.2f * s)
            }
            drawPath(body, color, style = stroke)
        }
        "work" -> {
            drawRoundRect(color, topLeft = p(3.5f, 8f), size = Size(17f * s, 11.5f * s), cornerRadius = CornerRadius(2.5f * s), style = stroke)
            val handle = Path().apply {
                moveTo(9f * s, 8f * s)
                lineTo(9f * s, 5.8f * s)
                lineTo(15f * s, 5.8f * s)
                lineTo(15f * s, 8f * s)
            }
            drawPath(handle, color, style = stroke)
        }
        "chart" -> {
            drawRoundRect(color, topLeft = p(4f, 13f), size = Size(4f * s, 7f * s), cornerRadius = CornerRadius(1.2f * s))
            drawRoundRect(color, topLeft = p(10f, 9f), size = Size(4f * s, 11f * s), cornerRadius = CornerRadius(1.2f * s))
            drawRoundRect(color, topLeft = p(16f, 5f), size = Size(4f * s, 15f * s), cornerRadius = CornerRadius(1.2f * s))
        }
        "layers" -> {
            val top = Path().apply {
                moveTo(12f * s, 4.2f * s); lineTo(20f * s, 8.8f * s); lineTo(12f * s, 13.4f * s); lineTo(4f * s, 8.8f * s); close()
            }
            drawPath(top, color, style = stroke)
            val mid = Path().apply {
                moveTo(4f * s, 13.2f * s); lineTo(12f * s, 17.6f * s); lineTo(20f * s, 13.2f * s)
            }
            drawPath(mid, color, style = stroke)
            val bot = Path().apply {
                moveTo(4f * s, 17f * s); lineTo(12f * s, 21f * s); lineTo(20f * s, 17f * s)
            }
            drawPath(bot, color, style = stroke)
        }
        "settings" -> {
            drawCircle(color, 3.3f * s, p(12f, 12f), style = stroke)
            drawCircle(color, 7.6f * s, p(12f, 12f), style = stroke)
            for (i in 0 until 8) {
                val a = i * PI / 4.0
                drawLine(
                    color,
                    Offset((12f + 7.6f * cos(a).toFloat()) * s, (12f + 7.6f * sin(a).toFloat()) * s),
                    Offset((12f + 10f * cos(a).toFloat()) * s, (12f + 10f * sin(a).toFloat()) * s),
                    stroke.width,
                    StrokeCap.Round,
                )
            }
        }
        "bell", "bellBadge" -> {
            val bell = Path().apply {
                moveTo(6.2f * s, 16.5f * s)
                lineTo(17.8f * s, 16.5f * s)
                lineTo(16.6f * s, 14f * s)
                lineTo(16.6f * s, 10.2f * s)
                cubicTo(16.6f * s, 7.2f * s, 14.6f * s, 5.2f * s, 12f * s, 5.2f * s)
                cubicTo(9.4f * s, 5.2f * s, 7.4f * s, 7.2f * s, 7.4f * s, 10.2f * s)
                lineTo(7.4f * s, 14f * s)
                close()
            }
            drawPath(bell, color, style = stroke)
            drawArc(color, 0f, 180f, false, topLeft = p(9.8f, 16.8f), size = Size(4.4f * s, 3.2f * s), style = stroke)
            if (name == "bellBadge") {
                drawCircle(color, 2.4f * s, p(17.6f, 6.2f))
            }
        }
        "shieldCheck", "lockShield" -> {
            val sh = Path().apply {
                moveTo(12f * s, 3.6f * s)
                lineTo(19f * s, 6.4f * s)
                lineTo(19f * s, 12.2f * s)
                cubicTo(19f * s, 16.8f * s, 15.8f * s, 19.6f * s, 12f * s, 21f * s)
                cubicTo(8.2f * s, 19.6f * s, 5f * s, 16.8f * s, 5f * s, 12.2f * s)
                lineTo(5f * s, 6.4f * s)
                close()
            }
            drawPath(sh, color, style = stroke)
            if (name == "shieldCheck") {
                val tick = Path().apply {
                    moveTo(8.8f * s, 12.2f * s); lineTo(11.1f * s, 14.5f * s); lineTo(15.5f * s, 9.8f * s)
                }
                drawPath(tick, color, style = stroke)
            } else {
                drawRoundRect(color, topLeft = p(9.5f, 11.4f), size = Size(5f * s, 4.2f * s), cornerRadius = CornerRadius(1.2f * s))
                drawArc(color, 180f, 180f, false, topLeft = p(10.3f, 8.8f), size = Size(3.4f * s, 3.4f * s), style = stroke)
            }
        }
        "doc" -> {
            val d = Path().apply {
                moveTo(6.5f * s, 4f * s); lineTo(14.5f * s, 4f * s); lineTo(18f * s, 7.5f * s)
                lineTo(18f * s, 20f * s); lineTo(6.5f * s, 20f * s); close()
            }
            drawPath(d, color, style = stroke)
            drawLine(color, p(9.5f, 11.5f), p(15f, 11.5f), stroke.width * 0.85f, StrokeCap.Round)
            drawLine(color, p(9.5f, 15.2f), p(14f, 15.2f), stroke.width * 0.85f, StrokeCap.Round)
        }
        "creditCard" -> {
            drawRoundRect(color, topLeft = p(3.5f, 6f), size = Size(17f * s, 12f * s), cornerRadius = CornerRadius(2.4f * s), style = stroke)
            drawLine(color, p(3.5f, 10.2f), p(20.5f, 10.2f), stroke.width, StrokeCap.Butt)
            drawLine(color, p(6.5f, 14.6f), p(10.5f, 14.6f), stroke.width * 0.9f, StrokeCap.Round)
        }
        "calendar" -> {
            drawRoundRect(color, topLeft = p(4f, 5.5f), size = Size(16f * s, 14.5f * s), cornerRadius = CornerRadius(2.4f * s), style = stroke)
            drawLine(color, p(4f, 10f), p(20f, 10f), stroke.width * 0.85f, StrokeCap.Butt)
            drawLine(color, p(8.5f, 3.6f), p(8.5f, 7f), stroke.width, StrokeCap.Round)
            drawLine(color, p(15.5f, 3.6f), p(15.5f, 7f), stroke.width, StrokeCap.Round)
        }
        "clock" -> {
            drawCircle(color, 8.4f * s, p(12f, 12f), style = stroke)
            drawLine(color, p(12f, 7.5f), p(12f, 12f), stroke.width, StrokeCap.Round)
            drawLine(color, p(12f, 12f), p(15.5f, 14f), stroke.width, StrokeCap.Round)
        }
        "person2" -> {
            drawCircle(color, 3f * s, p(9f, 8.2f), style = stroke)
            drawArc(color, 180f, 180f, false, topLeft = p(3.8f, 13.5f), size = Size(10.4f * s, 8f * s), style = stroke)
            drawCircle(color, 2.5f * s, p(16.2f, 9f), style = stroke)
            drawArc(color, 200f, 160f, false, topLeft = p(12.2f, 14f), size = Size(8.2f * s, 7f * s), style = stroke)
        }
        "sparkles" -> {
            fun star4(cx: Float, cy: Float, r: Float) {
                val path = Path().apply {
                    moveTo(cx * s, (cy - r) * s)
                    quadraticTo(cx * s, cy * s, (cx + r) * s, cy * s)
                    quadraticTo(cx * s, cy * s, cx * s, (cy + r) * s)
                    quadraticTo(cx * s, cy * s, (cx - r) * s, cy * s)
                    quadraticTo(cx * s, cy * s, cx * s, (cy - r) * s)
                    close()
                }
                drawPath(path, color, style = Fill)
            }
            star4(10.5f, 12.5f, 6.2f)
            star4(17.5f, 6.5f, 3.2f)
        }
        "globe" -> {
            drawCircle(color, 8.5f * s, p(12f, 12f), style = stroke)
            drawLine(color, p(3.8f, 12f), p(20.2f, 12f), stroke.width * 0.85f)
            drawOval(color, topLeft = p(8f, 3.6f), size = Size(8f * s, 16.8f * s), style = stroke)
        }
        "questionCircle" -> {
            drawCircle(color, 8.6f * s, p(12f, 12f), style = stroke)
            val q = Path().apply {
                moveTo(9.5f * s, 9.5f * s)
                cubicTo(9.5f * s, 7.2f * s, 14.5f * s, 7.2f * s, 14.5f * s, 9.8f * s)
                cubicTo(14.5f * s, 11.6f * s, 12f * s, 11.8f * s, 12f * s, 13.8f * s)
            }
            drawPath(q, color, style = stroke)
            drawCircle(color, 1.2f * s, p(12f, 16.8f))
        }
        "infoCircle" -> {
            drawCircle(color, 8.6f * s, p(12f, 12f), style = stroke)
            drawCircle(color, 1.2f * s, p(12f, 8f))
            drawLine(color, p(12f, 11f), p(12f, 16.5f), stroke.width, StrokeCap.Round)
        }
        "handRaised" -> {
            drawRoundRect(color, topLeft = p(6.5f, 10.5f), size = Size(11f * s, 9.5f * s), cornerRadius = CornerRadius(4.2f * s), style = stroke)
            drawLine(color, p(8.2f, 10.5f), p(8.2f, 6.2f), stroke.width, StrokeCap.Round)
            drawLine(color, p(11.4f, 10.5f), p(11.4f, 4.8f), stroke.width, StrokeCap.Round)
            drawLine(color, p(14.6f, 10.5f), p(14.6f, 6f), stroke.width, StrokeCap.Round)
        }
        "trash" -> {
            drawLine(color, p(4.5f, 7f), p(19.5f, 7f), stroke.width, StrokeCap.Round)
            drawLine(color, p(9.5f, 4.5f), p(14.5f, 4.5f), stroke.width, StrokeCap.Round)
            val bin = Path().apply {
                moveTo(6.8f * s, 7f * s); lineTo(7.8f * s, 19.5f * s); lineTo(16.2f * s, 19.5f * s); lineTo(17.2f * s, 7f * s)
            }
            drawPath(bin, color, style = stroke)
        }
        "pencil" -> {
            val pen = Path().apply {
                moveTo(15.5f * s, 4.8f * s); lineTo(19.2f * s, 8.5f * s)
                lineTo(8.5f * s, 19.2f * s); lineTo(4.5f * s, 19.5f * s); lineTo(4.8f * s, 15.5f * s); close()
            }
            drawPath(pen, color, style = stroke)
        }
        "share" -> {
            drawLine(color, p(12f, 14f), p(12f, 4.2f), stroke.width, StrokeCap.Round)
            val head = Path().apply { moveTo(8.5f * s, 7.5f * s); lineTo(12f * s, 4f * s); lineTo(15.5f * s, 7.5f * s) }
            drawPath(head, color, style = stroke)
            val tray = Path().apply {
                moveTo(6f * s, 11.5f * s); lineTo(6f * s, 19.5f * s); lineTo(18f * s, 19.5f * s); lineTo(18f * s, 11.5f * s)
            }
            drawPath(tray, color, style = stroke)
        }
        "download" -> {
            drawCircle(color, 9.2f * s, p(12f, 12f), style = Fill)
            val whiteStroke = Stroke(width = (2.1f * s).coerceAtLeast(1.4.dp.toPx()), cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawLine(Color.White, p(12f, 7.5f), p(12f, 15.5f), whiteStroke.width, StrokeCap.Round)
            val head = Path().apply { moveTo(8.8f * s, 12.8f * s); lineTo(12f * s, 16f * s); lineTo(15.2f * s, 12.8f * s) }
            drawPath(head, Color.White, style = whiteStroke)
        }
        "arrowUp" -> {
            drawLine(color, p(12f, 18.5f), p(12f, 5.5f), stroke.width, StrokeCap.Round)
            val head = Path().apply { moveTo(7.5f * s, 10f * s); lineTo(12f * s, 5.2f * s); lineTo(16.5f * s, 10f * s) }
            drawPath(head, color, style = stroke)
        }
        "arrowUpRight" -> {
            drawLine(color, p(6.5f, 17.5f), p(17.5f, 6.5f), stroke.width, StrokeCap.Round)
            val head = Path().apply { moveTo(9.5f * s, 6.5f * s); lineTo(17.5f * s, 6.5f * s); lineTo(17.5f * s, 14.5f * s) }
            drawPath(head, color, style = stroke)
        }
        "warningTriangle", "reportTriangle" -> {
            val tri = Path().apply {
                moveTo(12f * s, 4f * s)
                lineTo(20.5f * s, 19f * s)
                lineTo(3.5f * s, 19f * s)
                close()
            }
            drawPath(tri, color, style = stroke)
            drawLine(color, p(12f, 9.5f), p(12f, 13.8f), stroke.width, StrokeCap.Round)
            drawCircle(color, 1.2f * s, p(12f, 16.4f))
        }
        "exclamationCircle" -> {
            drawCircle(color, 8.6f * s, p(12f, 12f), style = stroke)
            drawLine(color, p(12f, 7.6f), p(12f, 13.2f), stroke.width, StrokeCap.Round)
            drawCircle(color, 1.2f * s, p(12f, 16.2f))
        }
        "lightbulb" -> {
            drawCircle(color, 5.2f * s, p(12f, 9.8f), style = stroke)
            drawLine(color, p(9.5f, 17.2f), p(14.5f, 17.2f), stroke.width, StrokeCap.Round)
            drawLine(color, p(10.4f, 19.6f), p(13.6f, 19.6f), stroke.width, StrokeCap.Round)
        }
        "target" -> {
            drawCircle(color, 8.4f * s, p(12f, 12f), style = stroke)
            drawCircle(color, 4.6f * s, p(12f, 12f), style = stroke)
            drawCircle(color, 1.6f * s, p(12f, 12f), style = Fill)
        }
        "trophy" -> {
            val cup = Path().apply {
                moveTo(7f * s, 5f * s); lineTo(17f * s, 5f * s)
                cubicTo(17f * s, 12f * s, 14.8f * s, 14.5f * s, 12f * s, 14.5f * s)
                cubicTo(9.2f * s, 14.5f * s, 7f * s, 12f * s, 7f * s, 5f * s)
            }
            drawPath(cup, color, style = stroke)
            drawLine(color, p(12f, 14.5f), p(12f, 18.8f), stroke.width, StrokeCap.Round)
            drawLine(color, p(8.5f, 19f), p(15.5f, 19f), stroke.width, StrokeCap.Round)
        }
        "archive" -> {
            drawRoundRect(color, topLeft = p(3.5f, 5f), size = Size(17f * s, 4.2f * s), cornerRadius = CornerRadius(1.2f * s), style = stroke)
            drawRoundRect(color, topLeft = p(5f, 9.2f), size = Size(14f * s, 10.2f * s), cornerRadius = CornerRadius(1.6f * s), style = stroke)
            drawLine(color, p(9.5f, 13.5f), p(14.5f, 13.5f), stroke.width, StrokeCap.Round)
        }
        "gauge" -> {
            drawArc(color, 145f, 250f, false, topLeft = p(4f, 4.5f), size = Size(16f * s, 16f * s), style = stroke)
            drawLine(color, p(12f, 13f), p(16.2f, 8.8f), stroke.width, StrokeCap.Round)
            drawCircle(color, 1.6f * s, p(12f, 13f))
        }
        "pauseCircle" -> {
            drawCircle(color, 8.4f * s, p(12f, 12f), style = stroke)
            drawLine(color, p(10f, 8.8f), p(10f, 15.2f), stroke.width, StrokeCap.Round)
            drawLine(color, p(14f, 8.8f), p(14f, 15.2f), stroke.width, StrokeCap.Round)
        }
        "map" -> {
            val m = Path().apply {
                moveTo(3.5f * s, 6.5f * s); lineTo(9f * s, 4.5f * s); lineTo(15f * s, 6.8f * s); lineTo(20.5f * s, 4.8f * s)
                lineTo(20.5f * s, 17.5f * s); lineTo(15f * s, 19.5f * s); lineTo(9f * s, 17.2f * s); lineTo(3.5f * s, 19.2f * s); close()
            }
            drawPath(m, color, style = stroke)
            drawLine(color, p(9f, 4.8f), p(9f, 17f), stroke.width * 0.85f)
            drawLine(color, p(15f, 7f), p(15f, 19.2f), stroke.width * 0.85f)
        }
        "scope" -> {
            drawCircle(color, 6.4f * s, p(12f, 12f), style = stroke)
            drawLine(color, p(12f, 3.2f), p(12f, 6.5f), stroke.width, StrokeCap.Round)
            drawLine(color, p(12f, 17.5f), p(12f, 20.8f), stroke.width, StrokeCap.Round)
            drawLine(color, p(3.2f, 12f), p(6.5f, 12f), stroke.width, StrokeCap.Round)
            drawLine(color, p(17.5f, 12f), p(20.8f, 12f), stroke.width, StrokeCap.Round)
        }
        "seatbelt", "steeringWheel" -> {
            drawCircle(color, 8.4f * s, p(12f, 12f), style = stroke)
            drawCircle(color, 2.1f * s, p(12f, 12f), style = stroke)
            drawLine(color, p(4.2f, 12f), p(9.9f, 12f), stroke.width)
            drawLine(color, p(14.1f, 12f), p(19.8f, 12f), stroke.width)
            drawLine(color, p(12f, 14.1f), p(12f, 20.2f), stroke.width)
        }
        "undo" -> {
            val arc = Path().apply {
                moveTo(7f * s, 9f * s)
                lineTo(14.5f * s, 9f * s)
                cubicTo(18.8f * s, 9f * s, 18.8f * s, 17.2f * s, 14.5f * s, 17.2f * s)
                lineTo(8.5f * s, 17.2f * s)
            }
            drawPath(arc, color, style = stroke)
            val head = Path().apply { moveTo(9.8f * s, 5.8f * s); lineTo(6.2f * s, 9f * s); lineTo(9.8f * s, 12.2f * s) }
            drawPath(head, color, style = stroke)
        }
        "copy", "paste" -> {
            drawRoundRect(color, topLeft = p(8.5f, 7.5f), size = Size(10.5f * s, 12.5f * s), cornerRadius = CornerRadius(2f * s), style = stroke)
            val back = Path().apply {
                moveTo(15f * s, 7.5f * s); lineTo(15f * s, 4.5f * s); lineTo(5f * s, 4.5f * s); lineTo(5f * s, 16.5f * s); lineTo(8.5f * s, 16.5f * s)
            }
            drawPath(back, color, style = stroke)
        }
        "eyeSlash" -> {
            val eye = Path().apply {
                moveTo(3.5f * s, 12f * s)
                cubicTo(7f * s, 6.5f * s, 17f * s, 6.5f * s, 20.5f * s, 12f * s)
                cubicTo(17f * s, 17.5f * s, 7f * s, 17.5f * s, 3.5f * s, 12f * s)
            }
            drawPath(eye, color, style = stroke)
            drawLine(color, p(5f, 19f), p(19f, 5f), stroke.width, StrokeCap.Round)
        }
        "pin" -> {
            val pin = Path().apply {
                moveTo(12f * s, 21f * s)
                cubicTo(12f * s, 21f * s, 18f * s, 14.5f * s, 18f * s, 10f * s)
                cubicTo(18f * s, 6.5f * s, 15.3f * s, 4f * s, 12f * s, 4f * s)
                cubicTo(8.7f * s, 4f * s, 6f * s, 6.5f * s, 6f * s, 10f * s)
                cubicTo(6f * s, 14.5f * s, 12f * s, 21f * s, 12f * s, 21f * s)
            }
            drawPath(pin, color, style = stroke)
            drawCircle(color, 2.2f * s, p(12f, 10f), style = Fill)
        }
        else -> {
            drawCircle(color, 6f * s, p(12f, 12f), style = stroke)
        }
    }
}

/**
 * 3D-стрелка положения водителя `MeCursor` (зеркало `RadarMap/Features/Map/MeCursor.swift` + `MapPalette`).
 * Используется в дорожной сцене онбординга и в `CursorStylePicker`.
 */
@Composable
fun MeCursorCanvas(
    modifier: Modifier = Modifier,
    width: Dp = 36.dp,
    height: Dp = 44.dp,
) {
    Canvas(modifier = modifier.size(width, height)) {
        val w = size.width
        val h = size.height
        // Мягкая тень на асфальте
        drawOval(
            color = Color(0x3D000000),
            topLeft = Offset(w * 0.16f, h * 0.72f),
            size = Size(w * 0.68f, h * 0.24f),
        )
        // Нижняя объёмная грань
        val base = Path().apply {
            moveTo(w * 0.50f, h * 0.12f)
            lineTo(w * 0.88f, h * 0.84f)
            lineTo(w * 0.50f, h * 0.70f)
            lineTo(w * 0.12f, h * 0.84f)
            close()
        }
        drawPath(base, color = Color(0xFF144DAD))

        // Верхняя грань с градиентом голубой -> синий
        val top = Path().apply {
            moveTo(w * 0.50f, h * 0.06f)
            lineTo(w * 0.86f, h * 0.78f)
            lineTo(w * 0.50f, h * 0.64f)
            lineTo(w * 0.14f, h * 0.78f)
            close()
        }
        drawPath(
            path = top,
            brush = Brush.verticalGradient(
                colors = listOf(Color(0xFF6BC7FF), Color(0xFF2985F5)),
                startY = h * 0.06f,
                endY = h * 0.78f,
            ),
        )
        // Белая окантовка и центральный блик
        drawPath(
            path = top,
            color = Color.White,
            style = Stroke(width = (w * 0.065f).coerceAtLeast(1.8.dp.toPx()), join = StrokeJoin.Round),
        )
        drawLine(
            color = Color.White.copy(alpha = 0.45f),
            start = Offset(w * 0.50f, h * 0.12f),
            end = Offset(w * 0.50f, h * 0.60f),
            strokeWidth = (w * 0.04f).coerceAtLeast(1.dp.toPx()),
            cap = StrokeCap.Round,
        )
    }
}
