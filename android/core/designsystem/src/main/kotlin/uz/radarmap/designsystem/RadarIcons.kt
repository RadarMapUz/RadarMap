package uz.radarmap.designsystem

import android.graphics.Matrix
import android.graphics.RectF
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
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
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private data class NormalizedGlyphPart(
    val nativePath: android.graphics.Path,
    val role: IconPaths.Role,
    val width: Float,
    val evenOdd: Boolean,
)

private val unitRect24 = RectF(0f, 0f, 24f, 24f)
private val parsedGlyphCache = ConcurrentHashMap<String, List<NormalizedGlyphPart>>()

private fun getParsedGlyphParts(glyph: String): List<NormalizedGlyphPart>? {
    parsedGlyphCache[glyph]?.let { return it }
    val rawParts = IconPaths.glyphs[glyph] ?: return null
    val parsed = rawParts.mapNotNull { part ->
        if (part.bareOnly) return@mapNotNull null
        NormalizedGlyphPart(
            nativePath = IconPaths.path(part.d, unitRect24, 24.0),
            role = part.role,
            width = part.width.toFloat(),
            evenOdd = part.evenOdd,
        )
    }
    parsedGlyphCache.putIfAbsent(glyph, parsed)
    return parsed
}

private val CAMERA_SIGN_NAMES = setOf("camera", "camera.fill", "radar", "intelligent")

/**
 * Пиктограмма дорожного знака 6.21 / 8.23 «Фотовидеофиксация» (1:1 с `CameraGlyph.swift`, вариант А)
 * на нативном `android.graphics.Canvas` для маркеров карты (`EngineRuntimeIcons`) и Android Auto (`CarIconFactory`).
 */
fun drawCameraSignGlyph(
    canvas: android.graphics.Canvas,
    left: Float,
    top: Float,
    sidePx: Float,
    colorInt: Int,
    density: Float,
) {
    if (sidePx <= 0f) return
    val safeDensity = if (density > 0f) density else 1f
    val sideDp = sidePx / safeDensity
    val s = sidePx / 24f
    val w = maxOf(2.2f, 1.5f * 24f / maxOf(sideDp, 1f))

    val strokePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = colorInt
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = w * s
        strokeCap = android.graphics.Paint.Cap.ROUND
        strokeJoin = android.graphics.Paint.Join.ROUND
    }
    val fillPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = colorInt
        style = android.graphics.Paint.Style.FILL
    }

    // 1. Корпус (2.4, 7.4, 19.2 × 13.2), скругление 2.4
    val bodyRect = RectF(
        left + 2.4f * s,
        top + 7.4f * s,
        left + 21.6f * s,
        top + 20.6f * s,
    )
    canvas.drawRoundRect(bodyRect, 2.4f * s, 2.4f * s, strokePaint)

    // 2. Видоискатель сверху (8.2..14.8, верх = 7.4 - w - 0.9, скругление 1.4)
    val vfTop = 7.4f - w - 0.9f
    val corner = 1.4f
    val viewfinder = android.graphics.Path().apply {
        moveTo(left + 8.2f * s, top + 7.4f * s)
        lineTo(left + 8.2f * s, top + (vfTop + corner) * s)
        quadTo(left + 8.2f * s, top + vfTop * s, left + (8.2f + corner) * s, top + vfTop * s)
        lineTo(left + (14.8f - corner) * s, top + vfTop * s)
        quadTo(left + 14.8f * s, top + vfTop * s, left + 14.8f * s, top + (vfTop + corner) * s)
        lineTo(left + 14.8f * s, top + 7.4f * s)
    }
    canvas.drawPath(viewfinder, strokePaint)

    // 3. Объектив: кольцо + зрачок (только при pupil >= 0.6)
    val lensGrid = 13.2f / 2f - w - 1.0f
    val cx = left + 12.0f * s
    val cy = top + 14.0f * s
    if (lensGrid > 0.2f) {
        canvas.drawCircle(cx, cy, lensGrid * s, strokePaint)
    }
    val pupilGrid = minOf(1.2f, lensGrid - w / 2f - 1.0f)
    if (pupilGrid >= 0.6f) {
        canvas.drawCircle(cx, cy, pupilGrid * s, fillPaint)
    }

    // 4. Вспышка (18.0, 11.0), радиус 0.95
    canvas.drawCircle(left + 18.0f * s, top + 11.0f * s, 0.95f * s, fillPaint)
}

/**
 * Пиктограмма дорожного знака 6.21 / 8.23 «Фотовидеофиксация» в Compose с `Modifier.drawWithCache`
 * (ноль аллокаций `Path`/`Stroke` на кадре).
 */
@Composable
private fun CameraSignGlyphIcon(
    tint: Color,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    Spacer(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val sidePx = minOf(this.size.width, this.size.height)
                val sideDp = if (density > 0f) sidePx / density else sidePx
                val s = sidePx / 24f
                val w = maxOf(2.2f, 1.5f * 24f / maxOf(sideDp, 1f))

                val bodyTopLeft = Offset(2.4f * s, 7.4f * s)
                val bodySize = Size(19.2f * s, 13.2f * s)
                val bodyCorner = CornerRadius(2.4f * s, 2.4f * s)

                val vfTop = 7.4f - w - 0.9f
                val corner = 1.4f
                val viewfinderPath = Path().apply {
                    moveTo(8.2f * s, 7.4f * s)
                    lineTo(8.2f * s, (vfTop + corner) * s)
                    quadraticTo(8.2f * s, vfTop * s, (8.2f + corner) * s, vfTop * s)
                    lineTo((14.8f - corner) * s, vfTop * s)
                    quadraticTo(14.8f * s, vfTop * s, 14.8f * s, (vfTop + corner) * s)
                    lineTo(14.8f * s, 7.4f * s)
                }

                val lensGrid = 13.2f / 2f - w - 1.0f
                val lensCenter = Offset(12.0f * s, 14.0f * s)
                val lensRadius = lensGrid * s
                val pupilGrid = minOf(1.2f, lensGrid - w / 2f - 1.0f)
                val pupilRadius = if (pupilGrid >= 0.6f) pupilGrid * s else 0f
                val flashCenter = Offset(18.0f * s, 11.0f * s)
                val flashRadius = 0.95f * s

                val stroke = Stroke(
                    width = w * s,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )

                onDrawBehind {
                    if (sidePx <= 0f) return@onDrawBehind
                    drawRoundRect(
                        color = tint,
                        topLeft = bodyTopLeft,
                        size = bodySize,
                        cornerRadius = bodyCorner,
                        style = stroke,
                    )
                    drawPath(viewfinderPath, color = tint, style = stroke)
                    if (lensGrid > 0.2f) {
                        drawCircle(
                            color = tint,
                            radius = lensRadius,
                            center = lensCenter,
                            style = stroke,
                        )
                    }
                    if (pupilRadius > 0f) {
                        drawCircle(
                            color = tint,
                            radius = pupilRadius,
                            center = lensCenter,
                            style = Fill,
                        )
                    }
                    drawCircle(
                        color = tint,
                        radius = flashRadius,
                        center = flashCenter,
                        style = Fill,
                    )
                }
            },
    )
}

/**
 * Рендер любого глифа из `IconPaths.glyphs` с однократным парсингом SVG и кэшированием путей
 * в `Modifier.drawWithCache` (ноль аллокаций на кадре!).
 * Для стационарных камер (`"camera"`, `"camera.fill"`, `"radar"`, `"intelligent"`) рисует
 * пиктограмму дорожного знака 6.21 / 8.23 «Фотовидеофиксация».
 */
@Composable
fun RadarGlyphIcon(
    glyph: String,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
) {
    if (glyph in CAMERA_SIGN_NAMES) {
        CameraSignGlyphIcon(tint = tint, size = size, modifier = modifier)
        return
    }
    val parsedParts = getParsedGlyphParts(glyph)
    if (parsedParts != null) {
        Spacer(
            modifier = modifier
                .size(size)
                .drawWithCache {
                    val scale = this.size.width / 24f
                    val minStrokePx = (1.5f * (size.value / 14f).coerceIn(0.75f, 1f)).dp.toPx()
                    val matrix = Matrix().apply { setScale(scale, scale) }
                    val scaledPaths = parsedParts.map { part ->
                        val scaledNative = android.graphics.Path(part.nativePath).apply { transform(matrix) }
                        scaledNative.asComposePath().apply {
                            fillType = if (part.evenOdd) PathFillType.EvenOdd else PathFillType.NonZero
                        }
                    }
                    val styles = parsedParts.map { part ->
                        if (part.role == IconPaths.Role.FILL) {
                            Fill
                        } else {
                            Stroke(
                                width = (part.width * scale * 1.1f).coerceAtLeast(minStrokePx),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round,
                            )
                        }
                    }
                    onDrawBehind {
                        for (i in scaledPaths.indices) {
                            drawPath(scaledPaths[i], color = tint, style = styles[i])
                        }
                    }
                },
        )
    } else {
        RadarUiIcon(name = glyph, tint = tint, size = size, modifier = modifier)
    }
}

/**
 * Единая библиотека векторных UI-иконок 24×24 (аналоги SF Symbols без Unicode `✕/›/‹`)
 * с кэшированием `Stroke` и путей в `Modifier.drawWithCache`.
 */
@Composable
fun RadarUiIcon(
    name: String,
    tint: Color,
    size: Dp = 20.dp,
    modifier: Modifier = Modifier,
    strokeScale: Float = 1f,
) {
    if (name in CAMERA_SIGN_NAMES) {
        CameraSignGlyphIcon(tint = tint, size = size, modifier = modifier)
        return
    }
    val hasDirect = name in DIRECT_UI_ICONS
    if (!hasDirect && IconPaths.glyphs.containsKey(name)) {
        RadarGlyphIcon(glyph = name, tint = tint, size = size, modifier = modifier)
        return
    }
    Spacer(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val s = minOf(this.size.width, this.size.height) / 24f
                val sw = (2.1f * s * strokeScale).coerceAtLeast(1.4.dp.toPx())
                val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
                val innerWhiteStroke = Stroke(
                    width = (2.15f * s).coerceAtLeast(1.4.dp.toPx()),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )
                val cachedPaths = buildUiIconPaths(name, s)
                onDrawBehind {
                    drawUiIconCached(name, tint, s, stroke, innerWhiteStroke, cachedPaths)
                }
            },
    )
}

private val DIRECT_UI_ICONS = setOf(
    "xmark", "chevronRight", "chevronLeft", "chevronDown", "chevronUp",
    "ellipsis", "search", "plus", "minus", "check", "checkCircle", "checkSeal",
    "play", "stop", "speakerOn", "speakerOff", "location", "locationFill",
    "locationNorth", "routeOverview", "routeArrow", "home", "work",
    "chart", "layers", "settings", "bell", "bellBadge", "bellSlash", "shieldCheck",
    "lockShield", "doc", "creditCard", "calendar", "clock", "person2",
    "sparkles", "globe", "questionCircle", "infoCircle", "handRaised",
    "trash", "pencil", "share", "download", "arrowUp", "arrowUpRight",
    "warningTriangle", "exclamationCircle", "lightbulb", "target", "trophy",
    "archive", "gauge", "pauseCircle", "map", "scope", "seatbelt",
    "steeringWheel", "undo", "copy", "paste", "reportTriangle", "pin",
    "circle", "menu", "eye", "eyeSlash", "playRect", "plusViewfinder",
)

private fun buildUiIconPaths(name: String, s: Float): List<Path> = when (name) {
    "chevronRight" -> listOf(
        Path().apply { moveTo(9f * s, 5.5f * s); lineTo(15.5f * s, 12f * s); lineTo(9f * s, 18.5f * s) },
    )
    "chevronLeft" -> listOf(
        Path().apply { moveTo(15f * s, 5.5f * s); lineTo(8.5f * s, 12f * s); lineTo(15f * s, 18.5f * s) },
    )
    "chevronDown" -> listOf(
        Path().apply { moveTo(5.5f * s, 9f * s); lineTo(12f * s, 15.5f * s); lineTo(18.5f * s, 9f * s) },
    )
    "chevronUp" -> listOf(
        Path().apply { moveTo(5.5f * s, 15f * s); lineTo(12f * s, 8.5f * s); lineTo(18.5f * s, 15f * s) },
    )
    "check" -> listOf(
        Path().apply { moveTo(5f * s, 12.5f * s); lineTo(10f * s, 17.5f * s); lineTo(19f * s, 7f * s) },
    )
    "checkCircle", "checkSeal" -> listOf(
        Path().apply { moveTo(7.8f * s, 12.2f * s); lineTo(10.8f * s, 15.2f * s); lineTo(16.4f * s, 9.2f * s) },
    )
    "play" -> listOf(
        Path().apply { moveTo(7.5f * s, 5.2f * s); lineTo(19.2f * s, 12f * s); lineTo(7.5f * s, 18.8f * s); close() },
    )
    "playRect" -> listOf(
        Path().apply { moveTo(10f * s, 9f * s); lineTo(15.8f * s, 12f * s); lineTo(10f * s, 15f * s); close() },
    )
    "speakerOn", "speakerOff" -> listOf(
        Path().apply {
            moveTo(4f * s, 9.5f * s); lineTo(8f * s, 9.5f * s); lineTo(13f * s, 5.2f * s)
            lineTo(13f * s, 18.8f * s); lineTo(8f * s, 14.5f * s); lineTo(4f * s, 14.5f * s); close()
        },
    )
    "location" -> listOf(
        Path().apply { moveTo(20f * s, 4f * s); lineTo(11.5f * s, 20.5f * s); lineTo(10.3f * s, 13.7f * s); lineTo(3.5f * s, 12.5f * s); close() },
    )
    "locationFill" -> listOf(
        Path().apply { moveTo(20.2f * s, 3.8f * s); lineTo(11.5f * s, 20.8f * s); lineTo(10.2f * s, 13.8f * s); lineTo(3.2f * s, 12.5f * s); close() },
    )
    "locationNorth" -> listOf(
        Path().apply { moveTo(12f * s, 3.5f * s); lineTo(18.5f * s, 19.5f * s); lineTo(12f * s, 15.8f * s); lineTo(5.5f * s, 19.5f * s); close() },
    )
    "routeOverview" -> listOf(
        Path().apply {
            moveTo(8.5f * s, 6f * s); lineTo(14.5f * s, 6f * s)
            cubicTo(17.5f * s, 6f * s, 17.5f * s, 12f * s, 12f * s, 12f * s)
            cubicTo(6.5f * s, 12f * s, 6.5f * s, 18f * s, 9.5f * s, 18f * s)
            lineTo(15.5f * s, 18f * s)
        },
    )
    "routeArrow" -> listOf(
        Path().apply { moveTo(9.2f * s, 16.5f * s); lineTo(9.2f * s, 11.4f * s); lineTo(15.2f * s, 11.4f * s) },
        Path().apply { moveTo(13.2f * s, 8.6f * s); lineTo(16.4f * s, 11.4f * s); lineTo(13.2f * s, 14.2f * s) },
    )
    "home" -> listOf(
        Path().apply { moveTo(3.5f * s, 11.5f * s); lineTo(12f * s, 4.2f * s); lineTo(20.5f * s, 11.5f * s) },
        Path().apply { moveTo(6f * s, 10.2f * s); lineTo(6f * s, 19.2f * s); lineTo(18f * s, 19.2f * s); lineTo(18f * s, 10.2f * s) },
    )
    "work" -> listOf(
        Path().apply { moveTo(9f * s, 8f * s); lineTo(9f * s, 5.8f * s); lineTo(15f * s, 5.8f * s); lineTo(15f * s, 8f * s) },
    )
    "layers" -> listOf(
        Path().apply { moveTo(12f * s, 4.2f * s); lineTo(20f * s, 8.8f * s); lineTo(12f * s, 13.4f * s); lineTo(4f * s, 8.8f * s); close() },
        Path().apply { moveTo(4f * s, 13.2f * s); lineTo(12f * s, 17.6f * s); lineTo(20f * s, 13.2f * s) },
        Path().apply { moveTo(4f * s, 17f * s); lineTo(12f * s, 21f * s); lineTo(20f * s, 17f * s) },
    )
    "bell", "bellBadge", "bellSlash" -> listOf(
        Path().apply {
            moveTo(6.2f * s, 16.5f * s); lineTo(17.8f * s, 16.5f * s); lineTo(16.6f * s, 14f * s); lineTo(16.6f * s, 10.2f * s)
            cubicTo(16.6f * s, 7.2f * s, 14.6f * s, 5.2f * s, 12f * s, 5.2f * s)
            cubicTo(9.4f * s, 5.2f * s, 7.4f * s, 7.2f * s, 7.4f * s, 10.2f * s)
            lineTo(7.4f * s, 14f * s); close()
        },
    )
    "shieldCheck" -> listOf(
        shieldPath(s),
        Path().apply { moveTo(8.8f * s, 12.2f * s); lineTo(11.1f * s, 14.5f * s); lineTo(15.5f * s, 9.8f * s) },
    )
    "lockShield" -> listOf(shieldPath(s))
    "doc" -> listOf(
        Path().apply { moveTo(6.5f * s, 4f * s); lineTo(14.5f * s, 4f * s); lineTo(18f * s, 7.5f * s); lineTo(18f * s, 20f * s); lineTo(6.5f * s, 20f * s); close() },
    )
    "sparkles" -> listOf(star4Path(10.5f, 12.5f, 6.2f, s), star4Path(17.5f, 6.5f, 3.2f, s))
    "questionCircle" -> listOf(
        Path().apply {
            moveTo(9.5f * s, 9.5f * s)
            cubicTo(9.5f * s, 7.2f * s, 14.5f * s, 7.2f * s, 14.5f * s, 9.8f * s)
            cubicTo(14.5f * s, 11.6f * s, 12f * s, 11.8f * s, 12f * s, 13.8f * s)
        },
    )
    "trash" -> listOf(
        Path().apply { moveTo(6.8f * s, 7f * s); lineTo(7.8f * s, 19.5f * s); lineTo(16.2f * s, 19.5f * s); lineTo(17.2f * s, 7f * s) },
    )
    "pencil" -> listOf(
        Path().apply { moveTo(15.5f * s, 4.8f * s); lineTo(19.2f * s, 8.5f * s); lineTo(8.5f * s, 19.2f * s); lineTo(4.5f * s, 19.5f * s); lineTo(4.8f * s, 15.5f * s); close() },
    )
    "share" -> listOf(
        Path().apply { moveTo(8.5f * s, 7.5f * s); lineTo(12f * s, 4f * s); lineTo(15.5f * s, 7.5f * s) },
        Path().apply { moveTo(6f * s, 11.5f * s); lineTo(6f * s, 19.5f * s); lineTo(18f * s, 19.5f * s); lineTo(18f * s, 11.5f * s) },
    )
    "download" -> listOf(
        Path().apply { moveTo(8.8f * s, 12.8f * s); lineTo(12f * s, 16f * s); lineTo(15.2f * s, 12.8f * s) },
    )
    "arrowUp" -> listOf(
        Path().apply { moveTo(7.5f * s, 10f * s); lineTo(12f * s, 5.2f * s); lineTo(16.5f * s, 10f * s) },
    )
    "arrowUpRight" -> listOf(
        Path().apply { moveTo(9.5f * s, 6.5f * s); lineTo(17.5f * s, 6.5f * s); lineTo(17.5f * s, 14.5f * s) },
    )
    "warningTriangle", "reportTriangle" -> listOf(
        Path().apply { moveTo(12f * s, 4f * s); lineTo(20.5f * s, 19f * s); lineTo(3.5f * s, 19f * s); close() },
    )
    "trophy" -> listOf(
        Path().apply {
            moveTo(7f * s, 5f * s); lineTo(17f * s, 5f * s)
            cubicTo(17f * s, 12f * s, 14.8f * s, 14.5f * s, 12f * s, 14.5f * s)
            cubicTo(9.2f * s, 14.5f * s, 7f * s, 12f * s, 7f * s, 5f * s)
        },
    )
    "map" -> listOf(
        Path().apply {
            moveTo(3.5f * s, 6.5f * s); lineTo(9f * s, 4.5f * s); lineTo(15f * s, 6.8f * s); lineTo(20.5f * s, 4.8f * s)
            lineTo(20.5f * s, 17.5f * s); lineTo(15f * s, 19.5f * s); lineTo(9f * s, 17.2f * s); lineTo(3.5f * s, 19.2f * s); close()
        },
    )
    "undo" -> listOf(
        Path().apply {
            moveTo(7f * s, 9f * s); lineTo(14.5f * s, 9f * s)
            cubicTo(18.8f * s, 9f * s, 18.8f * s, 17.2f * s, 14.5f * s, 17.2f * s); lineTo(8.5f * s, 17.2f * s)
        },
        Path().apply { moveTo(9.8f * s, 5.8f * s); lineTo(6.2f * s, 9f * s); lineTo(9.8f * s, 12.2f * s) },
    )
    "copy", "paste" -> listOf(
        Path().apply { moveTo(15f * s, 7.5f * s); lineTo(15f * s, 4.5f * s); lineTo(5f * s, 4.5f * s); lineTo(5f * s, 16.5f * s); lineTo(8.5f * s, 16.5f * s) },
    )
    "eye", "eyeSlash" -> listOf(
        Path().apply {
            moveTo(3.5f * s, 12f * s)
            cubicTo(7f * s, 6.5f * s, 17f * s, 6.5f * s, 20.5f * s, 12f * s)
            cubicTo(17f * s, 17.5f * s, 7f * s, 17.5f * s, 3.5f * s, 12f * s)
        },
    )
    "plusViewfinder" -> listOf(
        Path().apply {
            // Верхний левый угол
            moveTo(4.2f * s, 8.6f * s)
            lineTo(4.2f * s, 6.4f * s)
            quadraticTo(4.2f * s, 4.2f * s, 6.4f * s, 4.2f * s)
            lineTo(8.6f * s, 4.2f * s)
            // Верхний правый угол
            moveTo(15.4f * s, 4.2f * s)
            lineTo(17.6f * s, 4.2f * s)
            quadraticTo(19.8f * s, 4.2f * s, 19.8f * s, 6.4f * s)
            lineTo(19.8f * s, 8.6f * s)
            // Нижний правый угол
            moveTo(19.8f * s, 15.4f * s)
            lineTo(19.8f * s, 17.6f * s)
            quadraticTo(19.8f * s, 19.8f * s, 17.6f * s, 19.8f * s)
            lineTo(15.4f * s, 19.8f * s)
            // Нижний левый угол
            moveTo(8.6f * s, 19.8f * s)
            lineTo(6.4f * s, 19.8f * s)
            quadraticTo(4.2f * s, 19.8f * s, 4.2f * s, 17.6f * s)
            lineTo(4.2f * s, 15.4f * s)
        },
    )
    "pin" -> listOf(
        Path().apply {
            moveTo(12f * s, 21f * s)
            cubicTo(12f * s, 21f * s, 18f * s, 14.5f * s, 18f * s, 10f * s)
            cubicTo(18f * s, 6.5f * s, 15.3f * s, 4f * s, 12f * s, 4f * s)
            cubicTo(8.7f * s, 4f * s, 6f * s, 6.5f * s, 6f * s, 10f * s)
            cubicTo(6f * s, 14.5f * s, 12f * s, 21f * s, 12f * s, 21f * s)
        },
    )
    else -> emptyList()
}

private fun shieldPath(s: Float) = Path().apply {
    moveTo(12f * s, 3.6f * s)
    lineTo(19f * s, 6.4f * s)
    lineTo(19f * s, 12.2f * s)
    cubicTo(19f * s, 16.8f * s, 15.8f * s, 19.6f * s, 12f * s, 21f * s)
    cubicTo(8.2f * s, 19.6f * s, 5f * s, 16.8f * s, 5f * s, 12.2f * s)
    lineTo(5f * s, 6.4f * s)
    close()
}

private fun star4Path(cx: Float, cy: Float, r: Float, s: Float) = Path().apply {
    moveTo(cx * s, (cy - r) * s)
    quadraticTo(cx * s, cy * s, (cx + r) * s, cy * s)
    quadraticTo(cx * s, cy * s, cx * s, (cy + r) * s)
    quadraticTo(cx * s, cy * s, (cx - r) * s, cy * s)
    quadraticTo(cx * s, cy * s, cx * s, (cy - r) * s)
    close()
}

private fun DrawScope.drawUiIconCached(
    name: String,
    color: Color,
    s: Float,
    stroke: Stroke,
    whiteStroke: Stroke,
    paths: List<Path>,
) {
    fun p(x: Float, y: Float) = Offset(x * s, y * s)
    when (name) {
        "xmark" -> {
            drawLine(color, p(6f, 6f), p(18f, 18f), stroke.width, StrokeCap.Round)
            drawLine(color, p(18f, 6f), p(6f, 18f), stroke.width, StrokeCap.Round)
        }
        "chevronRight", "chevronLeft", "chevronDown", "chevronUp", "check", "location", "pencil" -> {
            drawPath(paths[0], color, style = stroke)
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
        "minus" -> drawLine(color, p(5f, 12f), p(19f, 12f), stroke.width, StrokeCap.Round)
        "circle" -> drawCircle(color, 8.5f * s, p(12f, 12f), style = stroke)
        "checkCircle", "checkSeal" -> {
            drawCircle(color, 9.2f * s, p(12f, 12f), style = Fill)
            drawPath(paths[0], Color.White, style = whiteStroke)
        }
        "play", "locationFill", "locationNorth" -> drawPath(paths[0], color, style = Fill)
        "playRect" -> {
            drawRoundRect(color, topLeft = p(3f, 5.5f), size = Size(18f * s, 13f * s), cornerRadius = CornerRadius(3.5f * s), style = stroke)
            drawPath(paths[0], color, style = Fill)
        }
        "stop" -> drawRoundRect(color, topLeft = p(6.5f, 6.5f), size = Size(11f * s, 11f * s), cornerRadius = CornerRadius(2.4f * s))
        "speakerOn" -> {
            drawPath(paths[0], color, style = Fill)
            drawArc(color, -40f, 80f, false, topLeft = p(13.5f, 7.5f), size = Size(4.8f * s, 9f * s), style = stroke)
            drawArc(color, -45f, 90f, false, topLeft = p(14.5f, 4.8f), size = Size(7f * s, 14.4f * s), style = stroke)
        }
        "speakerOff" -> {
            drawPath(paths[0], color, style = Fill)
            drawLine(color, p(16f, 9f), p(21f, 15f), stroke.width, StrokeCap.Round)
            drawLine(color, p(21f, 9f), p(16f, 15f), stroke.width, StrokeCap.Round)
        }
        "routeOverview" -> {
            drawCircle(color, 2.2f * s, p(6f, 6f), style = stroke)
            drawCircle(color, 2.2f * s, p(18f, 18f), style = Fill)
            drawPath(paths[0], color, style = stroke)
        }
        "routeArrow" -> {
            drawCircle(color, 10f * s, p(12f, 12f), style = Fill)
            drawPath(paths[0], Color.White, style = whiteStroke)
            drawPath(paths[1], Color.White, style = whiteStroke)
        }
        "home" -> {
            drawPath(paths[0], color, style = stroke)
            drawPath(paths[1], color, style = stroke)
        }
        "work" -> {
            drawRoundRect(color, topLeft = p(3.5f, 8f), size = Size(17f * s, 11.5f * s), cornerRadius = CornerRadius(2.5f * s), style = stroke)
            drawPath(paths[0], color, style = stroke)
        }
        "chart" -> {
            drawRoundRect(color, topLeft = p(4f, 13f), size = Size(4f * s, 7f * s), cornerRadius = CornerRadius(1.2f * s))
            drawRoundRect(color, topLeft = p(10f, 9f), size = Size(4f * s, 11f * s), cornerRadius = CornerRadius(1.2f * s))
            drawRoundRect(color, topLeft = p(16f, 5f), size = Size(4f * s, 15f * s), cornerRadius = CornerRadius(1.2f * s))
        }
        "layers" -> {
            drawPath(paths[0], color, style = stroke)
            drawPath(paths[1], color, style = stroke)
            drawPath(paths[2], color, style = stroke)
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
        "bell", "bellBadge", "bellSlash" -> {
            drawPath(paths[0], color, style = stroke)
            drawArc(color, 0f, 180f, false, topLeft = p(9.8f, 16.8f), size = Size(4.4f * s, 3.2f * s), style = stroke)
            if (name == "bellBadge") drawCircle(color, 2.4f * s, p(17.6f, 6.2f))
            if (name == "bellSlash") drawLine(color, p(4.5f, 19.5f), p(19.5f, 4.5f), stroke.width, StrokeCap.Round)
        }
        "shieldCheck" -> {
            drawPath(paths[0], color, style = stroke)
            drawPath(paths[1], color, style = stroke)
        }
        "lockShield" -> {
            drawPath(paths[0], color, style = stroke)
            drawRoundRect(color, topLeft = p(9.5f, 11.4f), size = Size(5f * s, 4.2f * s), cornerRadius = CornerRadius(1.2f * s))
            drawArc(color, 180f, 180f, false, topLeft = p(10.3f, 8.8f), size = Size(3.4f * s, 3.4f * s), style = stroke)
        }
        "doc" -> {
            drawPath(paths[0], color, style = stroke)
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
            drawPath(paths[0], color, style = Fill)
            drawPath(paths[1], color, style = Fill)
        }
        "globe" -> {
            drawCircle(color, 8.5f * s, p(12f, 12f), style = stroke)
            drawLine(color, p(3.8f, 12f), p(20.2f, 12f), stroke.width * 0.85f)
            drawOval(color, topLeft = p(8f, 3.6f), size = Size(8f * s, 16.8f * s), style = stroke)
        }
        "questionCircle" -> {
            drawCircle(color, 8.6f * s, p(12f, 12f), style = stroke)
            drawPath(paths[0], color, style = stroke)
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
            drawPath(paths[0], color, style = stroke)
        }
        "share" -> {
            drawLine(color, p(12f, 14f), p(12f, 4.2f), stroke.width, StrokeCap.Round)
            drawPath(paths[0], color, style = stroke)
            drawPath(paths[1], color, style = stroke)
        }
        "download" -> {
            drawCircle(color, 9.2f * s, p(12f, 12f), style = Fill)
            drawLine(Color.White, p(12f, 7.5f), p(12f, 15.5f), whiteStroke.width, StrokeCap.Round)
            drawPath(paths[0], Color.White, style = whiteStroke)
        }
        "arrowUp" -> {
            drawLine(color, p(12f, 18.5f), p(12f, 5.5f), stroke.width, StrokeCap.Round)
            drawPath(paths[0], color, style = stroke)
        }
        "arrowUpRight" -> {
            drawLine(color, p(6.5f, 17.5f), p(17.5f, 6.5f), stroke.width, StrokeCap.Round)
            drawPath(paths[0], color, style = stroke)
        }
        "warningTriangle", "reportTriangle" -> {
            drawPath(paths[0], color, style = stroke)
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
            drawPath(paths[0], color, style = stroke)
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
            drawPath(paths[0], color, style = stroke)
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
            drawPath(paths[0], color, style = stroke)
            drawPath(paths[1], color, style = stroke)
        }
        "copy", "paste" -> {
            drawRoundRect(color, topLeft = p(8.5f, 7.5f), size = Size(10.5f * s, 12.5f * s), cornerRadius = CornerRadius(2f * s), style = stroke)
            drawPath(paths[0], color, style = stroke)
        }
        "eye" -> {
            drawPath(paths[0], color, style = stroke)
            drawCircle(color, 2.8f * s, p(12f, 12f), style = Fill)
        }
        "eyeSlash" -> {
            drawPath(paths[0], color, style = stroke)
            drawLine(color, p(5f, 19f), p(19f, 5f), stroke.width, StrokeCap.Round)
        }
        "plusViewfinder" -> {
            drawPath(paths[0], color, style = stroke)
            drawLine(color, p(12f, 8.4f), p(12f, 15.6f), stroke.width, StrokeCap.Round)
            drawLine(color, p(8.4f, 12f), p(15.6f, 12f), stroke.width, StrokeCap.Round)
        }
        "pin" -> {
            drawPath(paths[0], color, style = stroke)
            drawCircle(color, 2.2f * s, p(12f, 10f), style = Fill)
        }
        else -> drawCircle(color, 6f * s, p(12f, 12f), style = stroke)
    }
}

/**
 * 3D-стрелка положения водителя `MeCursor` (зеркало `MeCursor.swift`) с `drawWithCache` (ноль аллокаций на кадре).
 */
@Composable
fun MeCursorCanvas(
    modifier: Modifier = Modifier,
    width: Dp = 36.dp,
    height: Dp = 44.dp,
) {
    Spacer(
        modifier = modifier
            .size(width, height)
            .drawWithCache {
                val w = size.width
                val h = size.height
                val base = Path().apply {
                    moveTo(w * 0.50f, h * 0.12f)
                    lineTo(w * 0.88f, h * 0.84f)
                    lineTo(w * 0.50f, h * 0.70f)
                    lineTo(w * 0.12f, h * 0.84f)
                    close()
                }
                val top = Path().apply {
                    moveTo(w * 0.50f, h * 0.06f)
                    lineTo(w * 0.86f, h * 0.78f)
                    lineTo(w * 0.50f, h * 0.64f)
                    lineTo(w * 0.14f, h * 0.78f)
                    close()
                }
                val topBrush = Brush.verticalGradient(
                    colors = listOf(Color(0xFF6BC7FF), Color(0xFF2985F5)),
                    startY = h * 0.06f,
                    endY = h * 0.78f,
                )
                val outlineStroke = Stroke(
                    width = (w * 0.065f).coerceAtLeast(1.8.dp.toPx()),
                    join = StrokeJoin.Round,
                )
                val sheenWidth = (w * 0.04f).coerceAtLeast(1.dp.toPx())
                onDrawBehind {
                    drawOval(
                        color = Color(0x3D000000),
                        topLeft = Offset(w * 0.16f, h * 0.72f),
                        size = Size(w * 0.68f, h * 0.24f),
                    )
                    drawPath(base, color = Color(0xFF144DAD))
                    drawPath(top, brush = topBrush)
                    drawPath(top, color = Color.White, style = outlineStroke)
                    drawLine(
                        color = Color.White.copy(alpha = 0.45f),
                        start = Offset(w * 0.50f, h * 0.12f),
                        end = Offset(w * 0.50f, h * 0.60f),
                        strokeWidth = sheenWidth,
                        cap = StrokeCap.Round,
                    )
                }
            },
    )
}
