package uz.radarmap.auto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.LruCache
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.core.graphics.drawable.IconCompat
import uz.radarmap.designsystem.IconPaths
import uz.radarmap.domain.CameraType
import uz.radarmap.domain.LaneArrow
import uz.radarmap.domain.LaneHint
import uz.radarmap.domain.ManeuverKind
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Фабрика векторных `CarIcon` в палитре А «Синий навигатор» на базе `IconPaths.glyphs`
 * и собственных векторных контуров (для действий, сетки отметок, манёвров и полос).
 */
object CarIconFactory {
    // Палитра А «Синий навигатор»
    const val COLOR_ACCENT_DAY: Int = 0xFF0B62D0.toInt()
    const val COLOR_ACCENT_NIGHT: Int = 0xFF5FA2FF.toInt()
    const val COLOR_CARD_BLUE_DAY: Int = 0xFF0A4DA6.toInt()
    const val COLOR_CARD_BLUE_NIGHT: Int = 0xFF0E3E85.toInt()
    const val COLOR_DANGER: Int = 0xFFD93025.toInt()
    const val COLOR_WARNING_AMBER: Int = 0xFFFFB020.toInt()
    const val COLOR_SUCCESS: Int = 0xFF177A41.toInt()
    const val COLOR_DARK_INK: Int = 0xFF14181D.toInt()
    const val COLOR_SLATE: Int = 0xFF3D4652.toInt()
    const val COLOR_WHITE: Int = 0xFFFFFFFF.toInt()
    const val COLOR_JAM_BURGUNDY: Int = 0xFF993357.toInt()

    /** Контрастный синий фон карточки `NavigationTemplate` (>= 7:1 к белому). */
    val NAV_CARD_CAR_COLOR: CarColor = CarColor.createCustom(COLOR_CARD_BLUE_DAY, COLOR_CARD_BLUE_NIGHT)

    private const val ACTION_ICON_PX = 96
    private const val GRID_ICON_PX = 128
    private const val MANEUVER_ICON_PX = 128
    private const val LANE_COL_PX = 48
    private const val LANE_HEIGHT_PX = 76
    private const val MAX_CACHE_ENTRIES = 64

    private val bitmapCache = LruCache<String, Bitmap>(MAX_CACHE_ENTRIES)

    // ==================== Иконки из IconPaths.glyphs ====================

    /** Векторная иконка из `IconPaths.glyphs` на цветной скруглённой плашке. */
    fun badgeFromGlyph(
        context: Context,
        glyphKey: String,
        backgroundColor: Int,
        inkColor: Int = COLOR_WHITE,
        sizePx: Int = GRID_ICON_PX,
        circle: Boolean = false,
    ): CarIcon {
        val dpi = context.resources.displayMetrics.densityDpi
        val cacheKey = "badge:$glyphKey:$backgroundColor:$inkColor:$sizePx:$circle:$dpi"
        val bmp = cachedBitmap(cacheKey, sizePx, sizePx, dpi) { canvas, w, h ->
            val pad = w * 0.08f
            val rect = RectF(pad, pad, w - pad, h - pad)
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = backgroundColor
            }
            if (circle) {
                canvas.drawOval(rect, bgPaint)
            } else {
                val radius = rect.width() * 0.24f
                canvas.drawRoundRect(rect, radius, radius, bgPaint)
            }

            val inset = rect.width() * 0.20f
            val glyphRect = RectF(
                rect.left + inset,
                rect.top + inset,
                rect.right - inset,
                rect.bottom - inset,
            )
            drawGlyph(canvas, glyphKey, glyphRect, inkColor)
        }
        return CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
    }

    /** Чистый контурный глиф из `IconPaths.glyphs` без фоновой плашки (для кнопок ActionStrip). */
    fun plainGlyph(
        context: Context,
        glyphKey: String,
        inkColor: Int = COLOR_WHITE,
        sizePx: Int = ACTION_ICON_PX,
    ): CarIcon {
        val dpi = context.resources.displayMetrics.densityDpi
        val cacheKey = "plain:$glyphKey:$inkColor:$sizePx:$dpi"
        val bmp = cachedBitmap(cacheKey, sizePx, sizePx, dpi) { canvas, w, h ->
            val pad = w * 0.14f
            drawGlyph(canvas, glyphKey, RectF(pad, pad, w - pad, h - pad), inkColor)
        }
        return CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
    }

    // ==================== Иконки камер и алертов ====================

    fun cameraAlertIcon(context: Context, type: CameraType): CarIcon {
        val (glyph, bg, ink) = when (type) {
            CameraType.Tripod -> Triple("tripod", COLOR_WARNING_AMBER, COLOR_DARK_INK)
            CameraType.MobileRadar -> Triple("mobileRadar", COLOR_WARNING_AMBER, COLOR_DARK_INK)
            CameraType.DpsPost -> Triple("post", COLOR_ACCENT_DAY, COLOR_WHITE)
            CameraType.Accident -> Triple("accident", COLOR_DANGER, COLOR_WHITE)
            CameraType.StationaryCamera,
            CameraType.StationaryRadar,
            CameraType.IntelligentRadar,
            -> Triple("camera", COLOR_DANGER, COLOR_WHITE)
            is CameraType.Other -> Triple("other", COLOR_DANGER, COLOR_WHITE)
        }
        return badgeFromGlyph(context, glyph, bg, ink, sizePx = GRID_ICON_PX, circle = true)
    }

    fun jamAlertIcon(context: Context): CarIcon =
        badgeFromGlyph(context, "accident", COLOR_JAM_BURGUNDY, COLOR_WHITE, sizePx = GRID_ICON_PX, circle = true)

    fun reportTileIcon(context: Context, reportType: String): CarIcon = when (reportType) {
        "tripod" -> badgeFromGlyph(context, "tripod", COLOR_WARNING_AMBER, COLOR_DARK_INK, GRID_ICON_PX)
        "radar" -> badgeFromGlyph(context, "mobileRadar", COLOR_WARNING_AMBER, COLOR_DARK_INK, GRID_ICON_PX)
        "post" -> badgeFromGlyph(context, "post", COLOR_ACCENT_DAY, COLOR_WHITE, GRID_ICON_PX)
        "accident" -> badgeFromGlyph(context, "accident", COLOR_DANGER, COLOR_WHITE, GRID_ICON_PX)
        else -> badgeFromGlyph(context, "camera", COLOR_ACCENT_DAY, COLOR_WHITE, GRID_ICON_PX)
    }

    // ==================== ActionStrip & MapActionStrip ====================

    fun searchIcon(context: Context, tint: Int = COLOR_WHITE): CarIcon {
        val dpi = context.resources.displayMetrics.densityDpi
        val bmp = cachedBitmap("act:search:$tint:$dpi", ACTION_ICON_PX, ACTION_ICON_PX, dpi) { canvas, w, _ ->
            val p = strokePaint(tint, w * 0.095f)
            canvas.drawCircle(w * 0.43f, w * 0.43f, w * 0.24f, p)
            canvas.drawLine(w * 0.61f, w * 0.61f, w * 0.82f, w * 0.82f, p)
        }
        return CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
    }

    fun radarActionIcon(context: Context): CarIcon =
        badgeFromGlyph(context, "tripod", COLOR_WARNING_AMBER, COLOR_DARK_INK, sizePx = ACTION_ICON_PX, circle = true)

    fun soundIcon(context: Context, muted: Boolean, tint: Int = COLOR_WHITE): CarIcon {
        val dpi = context.resources.displayMetrics.densityDpi
        val bmp = cachedBitmap("act:sound:$muted:$tint:$dpi", ACTION_ICON_PX, ACTION_ICON_PX, dpi) { canvas, w, h ->
            val fill = fillPaint(tint)
            val speaker = Path().apply {
                moveTo(w * 0.16f, h * 0.38f)
                lineTo(w * 0.34f, h * 0.38f)
                lineTo(w * 0.54f, h * 0.20f)
                lineTo(w * 0.54f, h * 0.80f)
                lineTo(w * 0.34f, h * 0.62f)
                lineTo(w * 0.16f, h * 0.62f)
                close()
            }
            canvas.drawPath(speaker, fill)

            val stroke = strokePaint(if (muted) COLOR_DANGER else tint, w * 0.08f)
            if (muted) {
                canvas.drawLine(w * 0.65f, h * 0.35f, w * 0.87f, h * 0.65f, stroke)
                canvas.drawLine(w * 0.87f, h * 0.35f, w * 0.65f, h * 0.65f, stroke)
            } else {
                val r1 = RectF(w * 0.50f, h * 0.34f, w * 0.72f, h * 0.66f)
                val r2 = RectF(w * 0.54f, h * 0.20f, w * 0.86f, h * 0.80f)
                canvas.drawArc(r1, -55f, 110f, false, stroke)
                canvas.drawArc(r2, -55f, 110f, false, stroke)
            }
        }
        return CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
    }

    fun tripToggleIcon(context: Context, active: Boolean): CarIcon {
        val dpi = context.resources.displayMetrics.densityDpi
        val bmp = cachedBitmap("act:trip:$active:$dpi", ACTION_ICON_PX, ACTION_ICON_PX, dpi) { canvas, w, h ->
            if (active) {
                val bg = fillPaint(COLOR_DANGER)
                canvas.drawCircle(w * 0.5f, h * 0.5f, w * 0.42f, bg)
                val sq = RectF(w * 0.33f, h * 0.33f, w * 0.67f, h * 0.67f)
                canvas.drawRoundRect(sq, w * 0.06f, w * 0.06f, fillPaint(COLOR_WHITE))
            } else {
                val bg = fillPaint(COLOR_ACCENT_DAY)
                canvas.drawCircle(w * 0.5f, h * 0.5f, w * 0.42f, bg)
                val play = Path().apply {
                    moveTo(w * 0.39f, h * 0.29f)
                    lineTo(w * 0.72f, h * 0.50f)
                    lineTo(w * 0.39f, h * 0.71f)
                    close()
                }
                canvas.drawPath(play, fillPaint(COLOR_WHITE))
            }
        }
        return CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
    }

    fun panIcon(context: Context, tint: Int = COLOR_WHITE): CarIcon {
        val dpi = context.resources.displayMetrics.densityDpi
        val bmp = cachedBitmap("map:pan:$tint:$dpi", ACTION_ICON_PX, ACTION_ICON_PX, dpi) { canvas, w, h ->
            val p = strokePaint(tint, w * 0.08f)
            val c = w * 0.5f
            val tip = w * 0.14f
            canvas.drawLine(c, tip, c, h - tip, p)
            canvas.drawLine(tip, c, w - tip, c, p)
            // Наконечники в 4 стороны
            val arr = w * 0.11f
            canvas.drawLine(c - arr, tip + arr, c, tip, p)
            canvas.drawLine(c + arr, tip + arr, c, tip, p)
            canvas.drawLine(c - arr, h - tip - arr, c, h - tip, p)
            canvas.drawLine(c + arr, h - tip - arr, c, h - tip, p)
            canvas.drawLine(tip + arr, c - arr, tip, c, p)
            canvas.drawLine(tip + arr, c + arr, tip, c, p)
            canvas.drawLine(w - tip - arr, c - arr, w - tip, c, p)
            canvas.drawLine(w - tip - arr, c + arr, w - tip, c, p)
        }
        return CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
    }

    fun zoomInIcon(context: Context, tint: Int = COLOR_WHITE): CarIcon {
        val dpi = context.resources.displayMetrics.densityDpi
        val bmp = cachedBitmap("map:zoomIn:$tint:$dpi", ACTION_ICON_PX, ACTION_ICON_PX, dpi) { canvas, w, h ->
            val p = strokePaint(tint, w * 0.10f)
            canvas.drawLine(w * 0.5f, h * 0.22f, w * 0.5f, h * 0.78f, p)
            canvas.drawLine(w * 0.22f, h * 0.5f, w * 0.78f, h * 0.5f, p)
        }
        return CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
    }

    fun zoomOutIcon(context: Context, tint: Int = COLOR_WHITE): CarIcon {
        val dpi = context.resources.displayMetrics.densityDpi
        val bmp = cachedBitmap("map:zoomOut:$tint:$dpi", ACTION_ICON_PX, ACTION_ICON_PX, dpi) { canvas, w, h ->
            val p = strokePaint(tint, w * 0.10f)
            canvas.drawLine(w * 0.22f, h * 0.5f, w * 0.78f, h * 0.5f, p)
        }
        return CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
    }

    fun recenterIcon(context: Context, following: Boolean): CarIcon {
        val tint = if (following) COLOR_ACCENT_NIGHT else COLOR_WHITE
        val dpi = context.resources.displayMetrics.densityDpi
        val bmp = cachedBitmap("map:recenter:$following:$dpi", ACTION_ICON_PX, ACTION_ICON_PX, dpi) { canvas, w, h ->
            val p = strokePaint(tint, w * 0.085f)
            val c = w * 0.5f
            val r = w * 0.24f
            canvas.drawCircle(c, c, r, p)
            canvas.drawCircle(c, c, w * 0.07f, fillPaint(tint))
            canvas.drawLine(c, h * 0.12f, c, h * 0.24f, p)
            canvas.drawLine(c, h * 0.76f, c, h * 0.88f, p)
            canvas.drawLine(w * 0.12f, c, w * 0.24f, c, p)
            canvas.drawLine(w * 0.76f, c, w * 0.88f, c, p)
        }
        return CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
    }

    // ==================== Списки мест (Дом / Работа / Недавние) ====================

    fun homeIcon(context: Context): CarIcon {
        val dpi = context.resources.displayMetrics.densityDpi
        val bmp = cachedBitmap("place:home:$dpi", ACTION_ICON_PX, ACTION_ICON_PX, dpi) { canvas, w, h ->
            val bg = RectF(w * 0.08f, h * 0.08f, w * 0.92f, h * 0.92f)
            canvas.drawRoundRect(bg, w * 0.22f, w * 0.22f, fillPaint(COLOR_ACCENT_DAY))
            val p = strokePaint(COLOR_WHITE, w * 0.075f)
            val house = Path().apply {
                moveTo(w * 0.24f, h * 0.48f)
                lineTo(w * 0.50f, h * 0.24f)
                lineTo(w * 0.76f, h * 0.48f)
                moveTo(w * 0.31f, h * 0.46f)
                lineTo(w * 0.31f, h * 0.74f)
                lineTo(w * 0.69f, h * 0.74f)
                lineTo(w * 0.69f, h * 0.46f)
            }
            canvas.drawPath(house, p)
        }
        return CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
    }

    fun workIcon(context: Context): CarIcon {
        val dpi = context.resources.displayMetrics.densityDpi
        val bmp = cachedBitmap("place:work:$dpi", ACTION_ICON_PX, ACTION_ICON_PX, dpi) { canvas, w, h ->
            val bg = RectF(w * 0.08f, h * 0.08f, w * 0.92f, h * 0.92f)
            canvas.drawRoundRect(bg, w * 0.22f, w * 0.22f, fillPaint(COLOR_SLATE))
            val p = strokePaint(COLOR_WHITE, w * 0.072f)
            canvas.drawRoundRect(RectF(w * 0.25f, h * 0.37f, w * 0.75f, h * 0.73f), w * 0.07f, w * 0.07f, p)
            canvas.drawRoundRect(RectF(w * 0.39f, h * 0.25f, w * 0.61f, h * 0.37f), w * 0.04f, w * 0.04f, p)
        }
        return CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
    }

    fun recentIcon(context: Context): CarIcon {
        val dpi = context.resources.displayMetrics.densityDpi
        val bmp = cachedBitmap("place:recent:$dpi", ACTION_ICON_PX, ACTION_ICON_PX, dpi) { canvas, w, h ->
            val bg = RectF(w * 0.08f, h * 0.08f, w * 0.92f, h * 0.92f)
            canvas.drawRoundRect(bg, w * 0.22f, w * 0.22f, fillPaint(COLOR_SLATE))
            val p = strokePaint(COLOR_WHITE, w * 0.075f)
            canvas.drawCircle(w * 0.50f, h * 0.50f, w * 0.24f, p)
            canvas.drawLine(w * 0.50f, h * 0.35f, w * 0.50f, h * 0.51f, p)
            canvas.drawLine(w * 0.50f, h * 0.51f, w * 0.62f, h * 0.58f, p)
        }
        return CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
    }

    // ==================== Манёвры и полосы (RoutingInfo / Step) ====================

    /** Векторная белая стрелка манёвра для `Maneuver.Builder.setIcon(...)`. */
    fun maneuverIcon(context: Context, kind: ManeuverKind, roundaboutExit: Int? = null): CarIcon {
        val dpi = context.resources.displayMetrics.densityDpi
        val exitKey = if (kind == ManeuverKind.ROUNDABOUT) (roundaboutExit ?: 1) else 0
        val bmp = cachedBitmap("maneuver:${kind.name}:$exitKey:$dpi", MANEUVER_ICON_PX, MANEUVER_ICON_PX, dpi) { canvas, w, h ->
            if (kind == ManeuverKind.ARRIVE) {
                val pad = w * 0.14f
                drawGlyph(canvas, "flag", RectF(pad, pad, w - pad, h - pad), COLOR_WHITE)
                return@cachedBitmap
            }

            val stroke = strokePaint(COLOR_WHITE, w * 0.115f)
            val cx = w * 0.50f

            when (kind) {
                ManeuverKind.STRAIGHT -> {
                    canvas.drawLine(cx, h * 0.84f, cx, h * 0.20f, stroke)
                    drawArrowHead(canvas, cx, h * 0.20f, 0f, w * 0.17f, stroke)
                }
                ManeuverKind.LEFT -> {
                    val path = Path().apply {
                        moveTo(w * 0.64f, h * 0.84f)
                        lineTo(w * 0.64f, h * 0.42f)
                        quadTo(w * 0.64f, h * 0.34f, w * 0.54f, h * 0.34f)
                        lineTo(w * 0.22f, h * 0.34f)
                    }
                    canvas.drawPath(path, stroke)
                    drawArrowHead(canvas, w * 0.22f, h * 0.34f, -90f, w * 0.16f, stroke)
                }
                ManeuverKind.RIGHT -> {
                    val path = Path().apply {
                        moveTo(w * 0.36f, h * 0.84f)
                        lineTo(w * 0.36f, h * 0.42f)
                        quadTo(w * 0.36f, h * 0.34f, w * 0.46f, h * 0.34f)
                        lineTo(w * 0.78f, h * 0.34f)
                    }
                    canvas.drawPath(path, stroke)
                    drawArrowHead(canvas, w * 0.78f, h * 0.34f, 90f, w * 0.16f, stroke)
                }
                ManeuverKind.SLIGHT_LEFT -> {
                    val path = Path().apply {
                        moveTo(w * 0.60f, h * 0.84f)
                        lineTo(w * 0.60f, h * 0.54f)
                        lineTo(w * 0.30f, h * 0.24f)
                    }
                    canvas.drawPath(path, stroke)
                    drawArrowHead(canvas, w * 0.30f, h * 0.24f, -45f, w * 0.16f, stroke)
                }
                ManeuverKind.SLIGHT_RIGHT -> {
                    val path = Path().apply {
                        moveTo(w * 0.40f, h * 0.84f)
                        lineTo(w * 0.40f, h * 0.54f)
                        lineTo(w * 0.70f, h * 0.24f)
                    }
                    canvas.drawPath(path, stroke)
                    drawArrowHead(canvas, w * 0.70f, h * 0.24f, 45f, w * 0.16f, stroke)
                }
                ManeuverKind.SHARP_LEFT -> {
                    val path = Path().apply {
                        moveTo(w * 0.68f, h * 0.84f)
                        lineTo(w * 0.68f, h * 0.26f)
                        lineTo(w * 0.24f, h * 0.62f)
                    }
                    canvas.drawPath(path, stroke)
                    drawArrowHead(canvas, w * 0.24f, h * 0.62f, -135f, w * 0.16f, stroke)
                }
                ManeuverKind.SHARP_RIGHT -> {
                    val path = Path().apply {
                        moveTo(w * 0.32f, h * 0.84f)
                        lineTo(w * 0.32f, h * 0.26f)
                        lineTo(w * 0.76f, h * 0.62f)
                    }
                    canvas.drawPath(path, stroke)
                    drawArrowHead(canvas, w * 0.76f, h * 0.62f, 135f, w * 0.16f, stroke)
                }
                ManeuverKind.UTURN -> {
                    val path = Path().apply {
                        moveTo(w * 0.68f, h * 0.84f)
                        lineTo(w * 0.68f, h * 0.38f)
                        arcTo(RectF(w * 0.28f, h * 0.18f, w * 0.68f, h * 0.58f), 0f, -180f, false)
                        lineTo(w * 0.28f, h * 0.72f)
                    }
                    canvas.drawPath(path, stroke)
                    drawArrowHead(canvas, w * 0.28f, h * 0.72f, 180f, w * 0.16f, stroke)
                }
                ManeuverKind.ROUNDABOUT -> {
                    val ringStroke = strokePaint(COLOR_WHITE, w * 0.095f)
                    canvas.drawCircle(cx, h * 0.44f, w * 0.24f, ringStroke)
                    canvas.drawLine(cx, h * 0.86f, cx, h * 0.68f, ringStroke)
                    val label = (roundaboutExit ?: 1).coerceIn(1, 9).toString()
                    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = COLOR_WHITE
                        textSize = h * 0.30f
                        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                        textAlign = Paint.Align.CENTER
                    }
                    val fm = textPaint.fontMetrics
                    val baseline = h * 0.44f - (fm.ascent + fm.descent) * 0.5f
                    canvas.drawText(label, cx, baseline, textPaint)
                }
                ManeuverKind.ARRIVE -> Unit
            }
        }
        return CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
    }

    /**
     * Графика полос для `Step.Builder.setLanesImage(...)` (обязательна в Android Auto при вызове `addLane`).
     * Подсвечивает рекомендуемые полосы чистым белым, остальные — приглушённым белым 38%.
     */
    fun lanesIcon(context: Context, hints: List<LaneHint>): CarIcon {
        val visible = hints.take(8)
        val dpi = context.resources.displayMetrics.densityDpi
        val sig = visible.joinToString("|") { h ->
            (if (h.isValid) "1:" else "0:") + h.arrows.joinToString(",") { it.ordinal.toString() }
        }
        val widthPx = max(LANE_COL_PX, min(384, visible.size * LANE_COL_PX))
        val bmp = cachedBitmap("lanes:$sig:$dpi", widthPx, LANE_HEIGHT_PX, dpi) { canvas, w, h ->
            val colW = w / max(1, visible.size).toFloat()
            val divider = strokePaint(Color.argb(72, 255, 255, 255), 2f)
            val activePaint = strokePaint(COLOR_WHITE, 5.5f)
            val mutedPaint = strokePaint(Color.argb(96, 255, 255, 255), 4.5f)

            visible.forEachIndexed { idx, lane ->
                val x0 = idx * colW
                val cx = x0 + colW * 0.5f
                if (idx > 0) {
                    canvas.drawLine(x0, h * 0.16f, x0, h * 0.84f, divider)
                }
                val paint = if (lane.isValid) activePaint else mutedPaint
                for (arrow in lane.arrows) {
                    drawLaneArrow(canvas, cx, h, colW, arrow, paint)
                }
            }
        }
        return CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
    }

    // ==================== Внутренняя отрисовка ====================

    private fun drawGlyph(canvas: Canvas, glyphKey: String, rect: RectF, inkColor: Int) {
        val parts = IconPaths.glyphs[glyphKey].orEmpty()
        if (parts.isEmpty()) return
        val scale = max(rect.width() / 24f, 1.0f)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = inkColor
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = inkColor
        }
        for (part in parts) {
            if (part.bareOnly) continue
            val path = IconPaths.path(part.d, rect, grid = 24.0)
            if (part.evenOdd) path.fillType = Path.FillType.EVEN_ODD
            when (part.role) {
                IconPaths.Role.STROKE -> {
                    stroke.strokeWidth = max(2f, part.width.toFloat() * scale)
                    canvas.drawPath(path, stroke)
                }
                IconPaths.Role.FILL -> canvas.drawPath(path, fill)
            }
        }
    }

    private fun drawLaneArrow(
        canvas: Canvas,
        cx: Float,
        h: Float,
        colW: Float,
        arrow: LaneArrow,
        paint: Paint,
    ) {
        val bottomY = h * 0.84f
        val midY = h * 0.50f
        val topY = h * 0.22f
        val side = min(colW * 0.34f, h * 0.24f)
        val head = min(colW * 0.18f, 9f)

        when (arrow) {
            LaneArrow.STRAIGHT -> {
                canvas.drawLine(cx, bottomY, cx, topY, paint)
                drawArrowHead(canvas, cx, topY, 0f, head, paint)
            }
            LaneArrow.LEFT -> {
                canvas.drawLine(cx, bottomY, cx, midY, paint)
                canvas.drawLine(cx, midY, cx - side, midY, paint)
                drawArrowHead(canvas, cx - side, midY, -90f, head, paint)
            }
            LaneArrow.RIGHT -> {
                canvas.drawLine(cx, bottomY, cx, midY, paint)
                canvas.drawLine(cx, midY, cx + side, midY, paint)
                drawArrowHead(canvas, cx + side, midY, 90f, head, paint)
            }
            LaneArrow.SLIGHT_LEFT -> {
                canvas.drawLine(cx, bottomY, cx, midY, paint)
                canvas.drawLine(cx, midY, cx - side * 0.85f, topY + 4f, paint)
                drawArrowHead(canvas, cx - side * 0.85f, topY + 4f, -45f, head, paint)
            }
            LaneArrow.SLIGHT_RIGHT -> {
                canvas.drawLine(cx, bottomY, cx, midY, paint)
                canvas.drawLine(cx, midY, cx + side * 0.85f, topY + 4f, paint)
                drawArrowHead(canvas, cx + side * 0.85f, topY + 4f, 45f, head, paint)
            }
            LaneArrow.SHARP_LEFT -> {
                canvas.drawLine(cx, bottomY, cx, topY + 8f, paint)
                canvas.drawLine(cx, topY + 8f, cx - side, midY + 8f, paint)
                drawArrowHead(canvas, cx - side, midY + 8f, -135f, head, paint)
            }
            LaneArrow.SHARP_RIGHT -> {
                canvas.drawLine(cx, bottomY, cx, topY + 8f, paint)
                canvas.drawLine(cx, topY + 8f, cx + side, midY + 8f, paint)
                drawArrowHead(canvas, cx + side, midY + 8f, 135f, head, paint)
            }
            LaneArrow.UTURN -> {
                val path = Path().apply {
                    moveTo(cx + side * 0.45f, bottomY)
                    lineTo(cx + side * 0.45f, topY + side * 0.6f)
                    arcTo(
                        RectF(cx - side * 0.65f, topY, cx + side * 0.45f, topY + side * 1.1f),
                        0f,
                        -180f,
                        false,
                    )
                    lineTo(cx - side * 0.65f, midY + 10f)
                }
                canvas.drawPath(path, paint)
                drawArrowHead(canvas, cx - side * 0.65f, midY + 10f, 180f, head, paint)
            }
        }
    }

    private fun drawArrowHead(
        canvas: Canvas,
        tipX: Float,
        tipY: Float,
        angleDeg: Float,
        size: Float,
        paint: Paint,
    ) {
        canvas.save()
        canvas.translate(tipX, tipY)
        canvas.rotate(angleDeg)
        canvas.drawLine(-size, size, 0f, 0f, paint)
        canvas.drawLine(size, size, 0f, 0f, paint)
        canvas.restore()
    }

    private fun strokePaint(color: Int, width: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = width
        this.color = color
    }

    private fun fillPaint(color: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }

    private fun cachedBitmap(
        key: String,
        widthPx: Int,
        heightPx: Int,
        dpi: Int,
        draw: (Canvas, Float, Float) -> Unit,
    ): Bitmap {
        synchronized(bitmapCache) {
            bitmapCache.get(key)?.takeIf { !it.isRecycled }?.let { return it }
        }
        val w = max(1, ceil(widthPx.toDouble()).toInt())
        val h = max(1, ceil(heightPx.toDouble()).toInt())
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            density = dpi
        }
        draw(Canvas(bmp), w.toFloat(), h.toFloat())
        synchronized(bitmapCache) {
            bitmapCache.put(key, bmp)
        }
        return bmp
    }
}
