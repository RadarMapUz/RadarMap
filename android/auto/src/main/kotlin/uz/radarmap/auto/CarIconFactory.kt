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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.IconCompat
import uz.radarmap.data.VoiceMode
import uz.radarmap.designsystem.IconPaths
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.RadarPalette
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.cornerTile
import uz.radarmap.designsystem.drawCameraSignGlyph
import uz.radarmap.domain.CameraType
import uz.radarmap.domain.LaneArrow
import uz.radarmap.domain.LaneHint
import uz.radarmap.domain.ManeuverKind
import uz.radarmap.domain.ReportKind
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Фабрика векторных `CarIcon` в палитре А «Синий навигатор» на базе `IconPaths.glyphs`
 * и собственных векторных контуров (для действий, сетки отметок, манёвров и полос).
 */
object CarIconFactory {
    // Палитра Stage 0 (`RadarPalette` Light/Dark, §2.4 — без теней, стекла и неона)
    const val COLOR_ACCENT_DAY: Int = 0xFF0B62D0.toInt()
    const val COLOR_ACCENT_NIGHT: Int = 0xFF5FA2FF.toInt()
    const val COLOR_CARD_BLUE_DAY: Int = 0xFF0B62D0.toInt()
    const val COLOR_CARD_BLUE_NIGHT: Int = 0xFF1E5DC4.toInt()
    const val COLOR_SURFACE_DAY: Int = 0xFFFFFFFF.toInt()
    const val COLOR_SURFACE_NIGHT: Int = 0xFF1F1F1F.toInt()
    const val COLOR_TEXT_PRIMARY_DAY: Int = 0xFF1D1D1B.toInt()
    const val COLOR_TEXT_PRIMARY_NIGHT: Int = 0xFFF2F1EE.toInt()
    const val COLOR_TEXT_SECONDARY_DAY: Int = 0xFF5C5B57.toInt()
    const val COLOR_TEXT_SECONDARY_NIGHT: Int = 0xFFAAA9A4.toInt()
    const val COLOR_EDGE_OVER_MAP_DAY: Int = 0x2E000000
    const val COLOR_EDGE_OVER_MAP_NIGHT: Int = 0x24FFFFFF
    const val COLOR_DANGER: Int = 0xFFD93025.toInt()
    const val COLOR_DANGER_FILL_DAY: Int = 0xFFC62828.toInt()
    const val COLOR_DANGER_FILL_NIGHT: Int = 0xFFD0362C.toInt()
    const val COLOR_SIGN_RED: Int = 0xFFD90D1A.toInt()
    const val COLOR_ACTION: Int = 0xFFFFD43B.toInt()
    const val COLOR_ON_ACTION: Int = 0xFF1C1C1E.toInt()
    const val COLOR_ACCIDENT: Int = 0xFFC62828.toInt()
    const val COLOR_DPS_PURPLE: Int = 0xFF7A2FB0.toInt()
    const val COLOR_OTHER_TEAL: Int = 0xFF007C80.toInt()
    const val COLOR_FRESH_AMBER: Int = 0xFFFFA000.toInt()
    const val COLOR_WARNING_DAY: Int = 0xFF9A5800.toInt()
    const val COLOR_WARNING_AMBER: Int = 0xFFFFB020.toInt()
    const val COLOR_SUCCESS: Int = 0xFF177A41.toInt()
    const val COLOR_DARK_INK: Int = 0xFF14181D.toInt()
    const val COLOR_FRESH_INK: Int = 0xFF1C1C1E.toInt()
    const val COLOR_SLATE: Int = 0xFF3D4652.toInt()
    const val COLOR_FADED_NIGHT: Int = 0xFFAEB6C2.toInt()
    const val COLOR_WHITE: Int = 0xFFFFFFFF.toInt()
    const val COLOR_JAM_BURGUNDY: Int = 0xFF993357.toInt()

    /** Контрастный синий фон карточки `NavigationTemplate` (`accentFill` Light/Dark, >= 7:1 к белому). */
    val NAV_CARD_CAR_COLOR: CarColor = CarColor.createCustom(
        RadarPalette.Light.accentFill.toArgb(),
        RadarPalette.Dark.accentFill.toArgb(),
    )

    private const val ACTION_ICON_PX = 96
    private const val GRID_ICON_PX = 128
    private const val MANEUVER_ICON_PX = 128
    private const val LANE_COL_PX = 48
    private const val LANE_HEIGHT_PX = 76
    private const val MAX_CACHE_ENTRIES = 128

    private val bitmapCache = LruCache<String, Bitmap>(MAX_CACHE_ENTRIES)

    // ==================== Иконки из IconPaths.glyphs ====================

    /**
     * Тонированная плитка значка стиля D для строк списков Android Auto (1:1 с `IconTone` / `cornerTile`):
     * сплошная Day/Night подложка [IconTone.fill], скруглённый квадрат `cornerTile(sizeDp)`
     * и насыщенный глиф [IconTone.glyph] размером `0.46 * size`.
     */
    fun movingTileBitmap(
        context: Context,
        iconName: String,
        tone: IconTone,
        isDark: Boolean,
        sizeDp: Int = 40,
    ): Bitmap {
        val dm = context.resources.displayMetrics
        val density = max(1f, dm.density)
        val dpi = dm.densityDpi
        val sidePx = max(1, (sizeDp * density).roundToInt())
        val cacheKey = "tileD:$iconName:${tone.name}:$isDark:$sizeDp:$dpi"
        return cachedBitmap(cacheKey, sidePx, sidePx, dpi) { canvas, w, h ->
            val cornerPx = cornerTile(sizeDp.dp).value * density
            val plateRect = RectF(0f, 0f, w, h)
            canvas.drawRoundRect(plateRect, cornerPx, cornerPx, fillPaint(tone.fill(isDark).toArgb()))

            val glyphSide = min(w, h) * 0.46f
            val gx = (w - glyphSide) * 0.5f
            val gy = (h - glyphSide) * 0.5f
            val glyphRect = RectF(gx, gy, gx + glyphSide, gy + glyphSide)
            drawTileGlyph(canvas, iconName, glyphRect, tone.glyph(isDark).toArgb(), density)
        }
    }

    /** `CarIcon`-обёртка над [movingTileBitmap] для строк `Row` в Android Auto. */
    fun movingTileIcon(
        context: Context,
        iconName: String,
        tone: IconTone,
        isDark: Boolean,
        sizeDp: Int = 40,
    ): CarIcon = CarIcon.Builder(
        IconCompat.createWithBitmap(movingTileBitmap(context, iconName, tone, isDark, sizeDp)),
    ).build()

    /** Векторная иконка из `IconPaths.glyphs` на цветной скруглённой плашке. */
    fun badgeFromGlyph(
        context: Context,
        glyphKey: String,
        backgroundColor: Int,
        inkColor: Int = COLOR_WHITE,
        sizePx: Int = GRID_ICON_PX,
        circle: Boolean = false,
        rimColor: Int? = null,
        rimWidthRatio: Float = 0.08f,
    ): CarIcon {
        val dm = context.resources.displayMetrics
        val dpi = dm.densityDpi
        val density = max(1f, dm.density)
        val cacheKey = "badge:$glyphKey:$backgroundColor:$inkColor:$sizePx:$circle:${rimColor ?: 0}:$rimWidthRatio:$dpi"
        val bmp = cachedBitmap(cacheKey, sizePx, sizePx, dpi) { canvas, w, h ->
            val pad = w * 0.08f
            val rect = RectF(pad, pad, w - pad, h - pad)
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = backgroundColor
            }
            if (circle) {
                canvas.drawOval(rect, bgPaint)
                if (rimColor != null) {
                    val rimW = max(2f, rect.width() * rimWidthRatio)
                    val rimRect = RectF(
                        rect.left + rimW * 0.5f,
                        rect.top + rimW * 0.5f,
                        rect.right - rimW * 0.5f,
                        rect.bottom - rimW * 0.5f,
                    )
                    canvas.drawOval(rimRect, strokePaint(rimColor, rimW))
                }
            } else {
                val rectDp = (rect.width() / density).dp
                val radius = min(rect.width() * 0.5f, cornerTile(rectDp).value * density)
                canvas.drawRoundRect(rect, radius, radius, bgPaint)
                if (rimColor != null) {
                    val rimW = max(1f * density, rect.width() * rimWidthRatio)
                    val rimRect = RectF(
                        rect.left + rimW * 0.5f,
                        rect.top + rimW * 0.5f,
                        rect.right - rimW * 0.5f,
                        rect.bottom - rimW * 0.5f,
                    )
                    canvas.drawRoundRect(rimRect, radius, radius, strokePaint(rimColor, rimW))
                }
            }

            val inset = rect.width() * 0.22f
            val glyphRect = RectF(
                rect.left + inset,
                rect.top + inset,
                rect.right - inset,
                rect.bottom - inset,
            )
            drawGlyph(canvas, glyphKey, glyphRect, inkColor, density)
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
        val dm = context.resources.displayMetrics
        val dpi = dm.densityDpi
        val density = max(1f, dm.density)
        val cacheKey = "plain:$glyphKey:$inkColor:$sizePx:$dpi"
        val bmp = cachedBitmap(cacheKey, sizePx, sizePx, dpi) { canvas, w, h ->
            val pad = w * 0.14f
            drawGlyph(canvas, glyphKey, RectF(pad, pad, w - pad, h - pad), inkColor, density)
        }
        return CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
    }

    // ==================== Иконки камер и алертов (Вариант D Bright Cameras) ====================

    fun cameraAlertIcon(
        context: Context,
        type: CameraType,
        alert: Boolean = true,
        active: Boolean = true,
        isDark: Boolean = false,
    ): CarIcon {
        val glyph = when (type) {
            CameraType.Tripod -> "tripod"
            CameraType.MobileRadar -> "mobileRadar"
            CameraType.DpsPost -> "post"
            CameraType.Accident -> "accident"
            CameraType.StationaryCamera,
            CameraType.StationaryRadar,
            CameraType.IntelligentRadar,
            -> "camera"
            is CameraType.Other -> "other"
        }
        if (alert) {
            val bg = if (type is CameraType.Accident) COLOR_ACCIDENT else COLOR_DANGER
            return badgeFromGlyph(
                context = context,
                glyphKey = glyph,
                backgroundColor = bg,
                inkColor = COLOR_WHITE,
                sizePx = GRID_ICON_PX,
                circle = true,
                rimColor = COLOR_WHITE,
                rimWidthRatio = 0.12f,
            )
        }
        val (bg, ink, rim) = when (type) {
            CameraType.StationaryCamera,
            CameraType.StationaryRadar,
            CameraType.IntelligentRadar,
            -> Triple(COLOR_DANGER, COLOR_WHITE, COLOR_WHITE)
            CameraType.DpsPost -> Triple(COLOR_DPS_PURPLE, COLOR_WHITE, COLOR_WHITE)
            CameraType.Accident -> Triple(COLOR_ACCIDENT, COLOR_WHITE, COLOR_WHITE)
            is CameraType.Other -> Triple(COLOR_OTHER_TEAL, COLOR_WHITE, COLOR_WHITE)
            CameraType.Tripod,
            CameraType.MobileRadar,
            -> if (active) {
                Triple(COLOR_FRESH_AMBER, COLOR_FRESH_INK, if (isDark) COLOR_WHITE else COLOR_FRESH_INK)
            } else if (isDark) {
                Triple(COLOR_FADED_NIGHT, COLOR_DARK_INK, COLOR_WHITE)
            } else {
                Triple(COLOR_SLATE, COLOR_WHITE, COLOR_WHITE)
            }
        }
        return badgeFromGlyph(
            context = context,
            glyphKey = glyph,
            backgroundColor = bg,
            inkColor = ink,
            sizePx = GRID_ICON_PX,
            circle = true,
            rimColor = rim,
            rimWidthRatio = 0.08f,
        )
    }

    fun jamAlertIcon(context: Context): CarIcon =
        badgeFromGlyph(context, "accident", COLOR_JAM_BURGUNDY, COLOR_WHITE, sizePx = GRID_ICON_PX, circle = true)

    fun reportTileIcon(context: Context, kind: ReportKind): CarIcon = when (kind) {
        ReportKind.TRIPOD -> badgeFromGlyph(
            context, "tripod", COLOR_FRESH_AMBER, COLOR_FRESH_INK, GRID_ICON_PX,
            circle = true, rimColor = COLOR_FRESH_INK, rimWidthRatio = 0.06f,
        )
        ReportKind.RADAR -> badgeFromGlyph(
            context, "mobileRadar", COLOR_FRESH_AMBER, COLOR_FRESH_INK, GRID_ICON_PX,
            circle = true, rimColor = COLOR_FRESH_INK, rimWidthRatio = 0.06f,
        )
        ReportKind.POST -> badgeFromGlyph(
            context, "post", COLOR_DPS_PURPLE, COLOR_WHITE, GRID_ICON_PX,
            circle = true, rimColor = COLOR_WHITE, rimWidthRatio = 0.06f,
        )
        ReportKind.ACCIDENT -> badgeFromGlyph(
            context, "accident", COLOR_ACCIDENT, COLOR_WHITE, GRID_ICON_PX,
            circle = true, rimColor = COLOR_WHITE, rimWidthRatio = 0.06f,
        )
        ReportKind.ROADWORK, ReportKind.CLOSURE -> badgeFromGlyph(
            context, "other", COLOR_OTHER_TEAL, COLOR_WHITE, GRID_ICON_PX,
            circle = true, rimColor = COLOR_WHITE, rimWidthRatio = 0.06f,
        )
    }

    fun reportTileIcon(context: Context, reportType: String): CarIcon =
        ReportKind.fromWire(reportType)?.let { reportTileIcon(context, it) }
            ?: badgeFromGlyph(
                context, "other", COLOR_OTHER_TEAL, COLOR_WHITE, GRID_ICON_PX,
                circle = true, rimColor = COLOR_WHITE, rimWidthRatio = 0.06f,
            )

    fun noticeIcon(context: Context): CarIcon = badgeFromGlyph(
        context = context,
        glyphKey = "accident",
        backgroundColor = COLOR_WARNING_AMBER,
        inkColor = COLOR_ON_ACTION,
        sizePx = GRID_ICON_PX,
        circle = true,
    )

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

    /** Главная кнопка «Радар!» — жёлтый `action` (`#FFD43B`) с тёмным глифом `onAction` (`#1C1C1E`, §2.4). */
    fun radarActionIcon(context: Context): CarIcon = badgeFromGlyph(
        context = context,
        glyphKey = "tripod",
        backgroundColor = COLOR_ACTION,
        inkColor = COLOR_ON_ACTION,
        sizePx = ACTION_ICON_PX,
        circle = true,
    )

    fun soundIcon(context: Context, muted: Boolean, tint: Int = COLOR_WHITE): CarIcon =
        soundIcon(
            context = context,
            voiceMode = if (muted) VoiceMode.OFF else VoiceMode.ALWAYS,
            beepEnabled = !muted,
            muted = muted,
            tint = tint,
        )

    /**
     * 4-состояний значок звука (зеркало `CarPlaySoundChoice`):
     * - без звука (`muted` или `OFF && !beep`): динамик + красный крестик;
     * - без голоса / только сигнал (`OFF && beep`): перечёркнутый колокольчик (`bellSlash`);
     * - при превышении (`SMART`): динамик + 1 дуга волны;
     * - обо всех (`ALWAYS`): динамик + 2 дуги волн.
     */
    fun soundIcon(
        context: Context,
        voiceMode: VoiceMode,
        beepEnabled: Boolean,
        muted: Boolean,
        tint: Int = COLOR_WHITE,
    ): CarIcon {
        val stateKey = when {
            muted || (voiceMode == VoiceMode.OFF && !beepEnabled) -> "silent"
            voiceMode == VoiceMode.OFF -> "beepOnly"
            voiceMode == VoiceMode.SMART -> "smart"
            else -> "all"
        }
        val dpi = context.resources.displayMetrics.densityDpi
        val bmp = cachedBitmap("act:sound4:$stateKey:$tint:$dpi", ACTION_ICON_PX, ACTION_ICON_PX, dpi) { canvas, w, h ->
            if (stateKey == "beepOnly") {
                val p = strokePaint(tint, w * 0.082f)
                val bell = Path().apply {
                    moveTo(w * 0.26f, h * 0.69f)
                    lineTo(w * 0.74f, h * 0.69f)
                    lineTo(w * 0.69f, h * 0.58f)
                    lineTo(w * 0.69f, h * 0.43f)
                    cubicTo(w * 0.69f, h * 0.30f, w * 0.61f, h * 0.22f, w * 0.50f, h * 0.22f)
                    cubicTo(w * 0.39f, h * 0.22f, w * 0.31f, h * 0.30f, w * 0.31f, h * 0.43f)
                    lineTo(w * 0.31f, h * 0.58f)
                    close()
                }
                canvas.drawPath(bell, p)
                canvas.drawArc(RectF(w * 0.41f, h * 0.70f, w * 0.59f, h * 0.83f), 0f, 180f, false, p)
                canvas.drawLine(w * 0.19f, h * 0.81f, w * 0.81f, h * 0.19f, p)
                return@cachedBitmap
            }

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

            val stroke = strokePaint(if (stateKey == "silent") COLOR_WARNING_AMBER else tint, w * 0.08f)
            when (stateKey) {
                "silent" -> {
                    canvas.drawLine(w * 0.65f, h * 0.35f, w * 0.87f, h * 0.65f, stroke)
                    canvas.drawLine(w * 0.87f, h * 0.35f, w * 0.65f, h * 0.65f, stroke)
                }
                "smart" -> {
                    val r1 = RectF(w * 0.50f, h * 0.34f, w * 0.74f, h * 0.66f)
                    canvas.drawArc(r1, -55f, 110f, false, stroke)
                }
                else -> {
                    val r1 = RectF(w * 0.50f, h * 0.34f, w * 0.72f, h * 0.66f)
                    val r2 = RectF(w * 0.54f, h * 0.20f, w * 0.86f, h * 0.80f)
                    canvas.drawArc(r1, -55f, 110f, false, stroke)
                    canvas.drawArc(r2, -55f, 110f, false, stroke)
                }
            }
        }
        return CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
    }

    fun tripToggleIcon(context: Context, active: Boolean): CarIcon {
        val dm = context.resources.displayMetrics
        val dpi = dm.densityDpi
        val density = max(1f, dm.density)
        val bmp = cachedBitmap("act:trip:$active:$dpi", ACTION_ICON_PX, ACTION_ICON_PX, dpi) { canvas, w, h ->
            if (active) {
                val bg = fillPaint(COLOR_DANGER_FILL_DAY)
                canvas.drawCircle(w * 0.5f, h * 0.5f, w * 0.42f, bg)
                val sq = RectF(w * 0.33f, h * 0.33f, w * 0.67f, h * 0.67f)
                val cornerPx = min(sq.width() * 0.25f, RadarRadius.cornerSmall.value * density * 0.5f)
                canvas.drawRoundRect(sq, cornerPx, cornerPx, fillPaint(COLOR_WHITE))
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

    // ==================== Списки мест (Дом / Работа / Недавние — Stage 0 IconTone) ====================

    fun homeIcon(context: Context, isDark: Boolean = false): CarIcon =
        movingTileIcon(context, "home", IconTone.ofHome(), isDark)

    fun workIcon(context: Context, isDark: Boolean = false): CarIcon =
        movingTileIcon(context, "work", IconTone.ofWork(), isDark)

    fun recentIcon(context: Context, isDark: Boolean = false): CarIcon =
        movingTileIcon(context, "clock", IconTone.NEUTRAL, isDark)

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

    private fun drawTileGlyph(
        canvas: Canvas,
        iconName: String,
        rect: RectF,
        inkColor: Int,
        density: Float,
    ) {
        val w = rect.width()
        val h = rect.height()
        val sw = max(2f, w * 0.105f)
        when (iconName) {
            "camera", "camera.fill", "radar", "intelligent" -> {
                drawCameraSignGlyph(canvas, rect.left, rect.top, min(w, h), inkColor, density)
            }
            "home", "house" -> {
                val p = strokePaint(inkColor, sw)
                val house = Path().apply {
                    moveTo(rect.left + w * 0.08f, rect.top + h * 0.48f)
                    lineTo(rect.left + w * 0.50f, rect.top + h * 0.12f)
                    lineTo(rect.left + w * 0.92f, rect.top + h * 0.48f)
                    moveTo(rect.left + w * 0.20f, rect.top + h * 0.44f)
                    lineTo(rect.left + w * 0.20f, rect.top + h * 0.88f)
                    lineTo(rect.left + w * 0.80f, rect.top + h * 0.88f)
                    lineTo(rect.left + w * 0.80f, rect.top + h * 0.44f)
                }
                canvas.drawPath(house, p)
            }
            "work", "briefcase" -> {
                val p = strokePaint(inkColor, sw)
                canvas.drawRoundRect(
                    RectF(rect.left + w * 0.08f, rect.top + h * 0.32f, rect.right - w * 0.08f, rect.bottom - h * 0.12f),
                    w * 0.12f, w * 0.12f, p,
                )
                canvas.drawRoundRect(
                    RectF(rect.left + w * 0.32f, rect.top + h * 0.14f, rect.right - w * 0.32f, rect.top + h * 0.32f),
                    w * 0.07f, w * 0.07f, p,
                )
            }
            "search", "magnifyingglass" -> {
                val p = strokePaint(inkColor, sw)
                canvas.drawCircle(rect.left + w * 0.42f, rect.top + h * 0.42f, w * 0.30f, p)
                canvas.drawLine(rect.left + w * 0.65f, rect.top + h * 0.65f, rect.left + w * 0.90f, rect.top + h * 0.90f, p)
            }
            "clock", "recent", "history" -> {
                val p = strokePaint(inkColor, sw)
                canvas.drawCircle(rect.centerX(), rect.centerY(), w * 0.40f, p)
                canvas.drawLine(rect.centerX(), rect.top + h * 0.26f, rect.centerX(), rect.centerY(), p)
                canvas.drawLine(rect.centerX(), rect.centerY(), rect.left + w * 0.70f, rect.top + h * 0.62f, p)
            }
            "pin", "mappin" -> {
                val p = strokePaint(inkColor, sw)
                val pin = Path().apply {
                    moveTo(rect.centerX(), rect.top + h * 0.92f)
                    cubicTo(rect.centerX(), rect.top + h * 0.92f, rect.left + w * 0.82f, rect.top + h * 0.58f, rect.left + w * 0.82f, rect.top + h * 0.38f)
                    cubicTo(rect.left + w * 0.82f, rect.top + h * 0.20f, rect.left + w * 0.68f, rect.top + h * 0.08f, rect.centerX(), rect.top + h * 0.08f)
                    cubicTo(rect.left + w * 0.32f, rect.top + h * 0.08f, rect.left + w * 0.18f, rect.top + h * 0.20f, rect.left + w * 0.18f, rect.top + h * 0.38f)
                    cubicTo(rect.left + w * 0.18f, rect.top + h * 0.58f, rect.centerX(), rect.top + h * 0.92f, rect.centerX(), rect.top + h * 0.92f)
                }
                canvas.drawPath(pin, p)
                canvas.drawCircle(rect.centerX(), rect.top + h * 0.38f, w * 0.11f, fillPaint(inkColor))
            }
            else -> {
                if (IconPaths.glyphs.containsKey(iconName)) {
                    drawGlyph(canvas, iconName, rect, inkColor, density)
                } else {
                    drawGlyph(canvas, "other", rect, inkColor, density)
                }
            }
        }
    }

    private fun drawGlyph(
        canvas: Canvas,
        glyphKey: String,
        rect: RectF,
        inkColor: Int,
        density: Float = 1f,
    ) {
        if (glyphKey == "camera" || glyphKey == "camera.fill" || glyphKey == "radar" || glyphKey == "intelligent") {
            drawCameraSignGlyph(canvas, rect.left, rect.top, min(rect.width(), rect.height()), inkColor, density)
            return
        }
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
