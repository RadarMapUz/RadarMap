package uz.radarmap.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.annotation.DrawableRes
import org.maplibre.android.maps.Style
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import uz.radarmap.designsystem.IconPaths
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.CameraType
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Стиль 3D-курсора пользователя на карте (зеркало `CursorStyle.swift`).
 * Все картинки ориентированы носом на север (вверх), поворот по курсу — без поправок.
 */
enum class CursorStyle(
    val key: String,
    val iconName: String,
    @DrawableRes val drawableRes: Int?,
) {
    ARROW("arrow", EngineRuntimeIcons.CURSOR_DEFAULT, null),
    PREMIUM("premium", "radar-cursor-premium", R.drawable.cursor_premium),
    SUV("suv", "radar-cursor-suv", R.drawable.cursor_suv),
    CROSSOVER("crossover", "radar-cursor-crossover", R.drawable.cursor_crossover),
    TAXI("taxi", "radar-cursor-taxi", R.drawable.cursor_taxi),
    SPORT("sport", "radar-cursor-sport", R.drawable.cursor_sport),
    PICKUP("pickup", "radar-cursor-pickup", R.drawable.cursor_pickup),
    MOTO("moto", "radar-cursor-moto", R.drawable.cursor_moto);

    companion object {
        private val legacyMap = mapOf(
            "car" to CROSSOVER,
            "car3D" to CROSSOVER,
            "formula" to SPORT,
            "supercar" to SPORT,
            "rally" to SPORT,
            "spaceship" to ARROW,
        )

        fun fromKey(raw: String?): CursorStyle {
            if (raw.isNullOrBlank()) return ARROW
            return entries.firstOrNull { it.key == raw } ?: legacyMap[raw] ?: ARROW
        }
    }
}

/**
 * Генерация и регистрация runtime-иконок (`radar-*`) в стиле MapLibre (зеркало `CameraMarkerArt`,
 * `PlaceIconArt`, `EnginePlaceIcons` и `EngineMapView` иконок).
 *
 * ВАЖНО: каждому [Bitmap] выставляется `bitmap.density = displayMetrics.densityDpi`,
 * чтобы MapLibre масштабировал иконки по DPI экрана точно 1:1 в dp.
 */
object EngineRuntimeIcons {
    // --- Имена иконок камер ---
    const val CAMERA_STATIONARY = "radar-cam-stationary"
    const val CAMERA_RADAR = CAMERA_STATIONARY
    const val CAMERA_INTELLIGENT = CAMERA_STATIONARY
    const val CAMERA_MOBILE = "radar-cam-mobile"
    const val CAMERA_TRIPOD = "radar-cam-tripod"
    const val CAMERA_DPS = "radar-cam-dps"
    const val CAMERA_ACCIDENT = "radar-cam-accident"
    const val CAMERA_OTHER = "radar-cam-other"

    // --- Имена иконок маршрута, мест и курсора ---
    const val DEST_PIN = "radar-dest-pin"
    const val PARKED_CAR = "radar-parked-car"
    const val ROUTE_ARROW = "radar-route-arrow"
    const val MANEUVER_HEAD = "radar-maneuver-head"
    const val MANEUVER_HEAD_CASING = "radar-maneuver-head-casing"
    const val CNG_GAS = "radar-cng-gas"
    const val CNG_NOGAS = "radar-cng-nogas"
    const val CNG_UNKNOWN = "radar-cng-unknown"
    const val CURSOR_DEFAULT = "radar-cursor-default"
    const val TRAFFIC_LIGHT_DAY = "radar-traffic-light"
    const val TRAFFIC_LIGHT_NIGHT = "radar-traffic-light-n"
    const val POI_FUEL = "radar-poi-fuel"
    const val POI_PARKING = "radar-poi-parking"
    const val POI_DEFAULT = "radar-poi-default"
    const val ROADWORK = "radar-roadwork"
    const val CLOSURE = "radar-closure"
    const val STOP_SIGN = "radar-stop"

    // --- Палитра А «Синий навигатор» (числовые цвета) ---
    private const val COLOR_ACCENT_DAY = 0xFF0B62D0.toInt()
    private const val COLOR_ACCENT_NIGHT = 0xFF5FA2FF.toInt()
    private const val COLOR_DANGER_DAY = 0xFFD93025.toInt()
    private const val COLOR_DANGER_NIGHT = 0xFFFF6B5F.toInt()
    private const val COLOR_WARNING_AMBER = 0xFFFFB020.toInt()
    private const val COLOR_WARNING_DAY = 0xFF9A5800.toInt()
    private const val COLOR_SUCCESS_DAY = 0xFF177A41.toInt()
    private const val COLOR_SUCCESS_NIGHT = 0xFF4CC27A.toInt()
    private const val COLOR_GRAPHITE_DAY = 0xFF3D4652.toInt()
    private const val COLOR_GRAPHITE_CALM_DAY = 0xFF5E6773.toInt()
    private const val COLOR_GRAPHITE_NIGHT = 0xFFE3E7ED.toInt()
    private const val COLOR_GRAPHITE_CALM_NIGHT = 0xFFAEB6C2.toInt()
    private const val COLOR_CALM_NIGHT_FILL = 0xFF2B323B.toInt()
    private const val COLOR_CALM_NIGHT_RIM = 0x6BFFFFFF.toInt()
    private const val COLOR_POST_SLATE = 0xFF46525E.toInt()
    private const val COLOR_DARK_INK = 0xFF14181D.toInt()
    private const val COLOR_WHITE = 0xFFFFFFFF.toInt()
    private const val COLOR_ROUTE_CASING_DAY = 0xFF0A3F8F.toInt()
    private const val COLOR_ROUTE_CASING_NIGHT = 0xFF0E1A33.toInt()

    private const val MAX_ICON_CACHE_ENTRIES = 4
    private const val MAX_CURSOR_CACHE_ENTRIES = 8

    private data class IconCacheKey(val isDark: Boolean, val densityDpi: Int)
    private data class CursorCacheKey(val cursor: CursorStyle, val densityDpi: Int)

    private val iconCacheLock = Any()
    private val iconCache = object : LinkedHashMap<IconCacheKey, HashMap<String, Bitmap>>(6, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<IconCacheKey, HashMap<String, Bitmap>>?): Boolean =
            size > MAX_ICON_CACHE_ENTRIES
    }

    private val cursorCacheLock = Any()
    private val cursorCache = object : LinkedHashMap<CursorCacheKey, Bitmap>(10, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CursorCacheKey, Bitmap>?): Boolean =
            size > MAX_CURSOR_CACHE_ENTRIES
    }

    // --- Размеры холстов (dp) ---
    private const val CAMERA_CALM_DP = 22f
    private const val CAMERA_PATH_DP = 28f
    private const val CAMERA_ALERT_DP = 36f
    private const val DIAMOND_DP = 30f
    private const val DIAMOND_ALERT_DP = 38f
    private const val TRIANGLE_DP = 28f
    private const val TRIANGLE_ALERT_DP = 36f
    private const val SHADOW_PAD_DP = 3.5f
    private const val PLACE_SIDE_DP = 22f
    private const val CURSOR_WIDTH_DP = 44f
    private const val CURSOR_HEIGHT_DP = 60f
    private const val DEFAULT_ZONE_HALF_WIDTH_METERS = 14.0
    private const val DEFAULT_CONE_SEGMENTS = 16
    private const val DEFAULT_CIRCLE_SEGMENTS = 32

    /** Имя зарегистрированной картинки для данного [CameraType] и состояния (обычная / на пути / тревога). */
    fun iconNameFor(
        type: CameraType,
        isAlert: Boolean = false,
        onPath: Boolean = false,
    ): String {
        val base = when (type) {
            CameraType.StationaryCamera -> CAMERA_STATIONARY
            CameraType.StationaryRadar -> CAMERA_RADAR
            CameraType.IntelligentRadar -> CAMERA_INTELLIGENT
            CameraType.MobileRadar -> CAMERA_MOBILE
            CameraType.Tripod -> CAMERA_TRIPOD
            CameraType.DpsPost -> CAMERA_DPS
            CameraType.Accident -> CAMERA_ACCIDENT
            is CameraType.Other -> CAMERA_OTHER
        }
        return when {
            isAlert -> "$base-alert"
            onPath -> "$base-path"
            else -> base
        }
    }

    /** Является ли маркер «булавкой» (якорь `bottom`), а не диском/ромбом/треугольником (`center`). */
    fun usesBottomAnchor(type: CameraType, isAlert: Boolean, onPath: Boolean): Boolean =
        when (type) {
            CameraType.MobileRadar, CameraType.Tripod, CameraType.Accident -> false
            else -> isAlert || onPath
        }

    /** Цвет мелкой точки камеры для дальнего масштаба (`camera-dots`). */
    fun dotColorHex(type: CameraType, isAlert: Boolean, isDark: Boolean): String {
        if (isAlert) return if (isDark) "#FF6B5F" else "#D93025"
        return when (type) {
            CameraType.Accident -> "#D93025"
            CameraType.Tripod, CameraType.MobileRadar -> "#FFB020"
            CameraType.DpsPost -> "#46525E"
            else -> if (isDark) "#AEB6C2" else "#5E6773"
        }
    }

    /**
     * Прогревает кэш runtime-иконок и активного курсора на фоновом потоке,
     * чтобы последующий вызов [registerAll] в `onStyleLoaded` не тратил CPU главного потока.
     */
    fun preloadIcons(
        context: Context,
        isDark: Boolean,
        activeCursor: CursorStyle = CursorStyle.ARROW,
    ) {
        val dm = context.resources.displayMetrics
        getOrBuildIconMap(dm.density, dm.densityDpi, isDark)
        preloadCursor(context, activeCursor)
    }

    /** Прогревает кэш PNG-курсора для заданного [cursorStyle] (безопасно вызывать вне Main-потока). */
    fun preloadCursor(context: Context, cursorStyle: CursorStyle) {
        val resId = cursorStyle.drawableRes ?: return
        val dm = context.resources.displayMetrics
        getOrLoadCursorBitmap(context, cursorStyle, resId, dm.density, dm.densityDpi)
    }

    /**
     * Лениво декодирует и регистрирует в [Style] только выбранный [cursorStyle]
     * (стрелка [CursorStyle.ARROW] уже входит в базовый набор [CURSOR_DEFAULT]).
     */
    fun ensureCursorRegistered(context: Context, style: Style, cursorStyle: CursorStyle) {
        val resId = cursorStyle.drawableRes ?: return
        if (style.getImage(cursorStyle.iconName) != null) return
        val dm = context.resources.displayMetrics
        val bmp = getOrLoadCursorBitmap(context, cursorStyle, resId, dm.density, dm.densityDpi) ?: return
        style.addImage(cursorStyle.iconName, bmp)
    }

    /**
     * Регистрирует набор runtime-иконок `radar-*` и активный курсор в переданном [Style].
     * Безопасен к повторному вызову при перезагрузке стиля день/ночь (использует кэш по `(isDark, densityDpi)`).
     */
    fun registerAll(
        context: Context,
        style: Style,
        isDark: Boolean,
        activeCursor: CursorStyle = CursorStyle.ARROW,
    ) {
        val dm = context.resources.displayMetrics
        val icons = getOrBuildIconMap(dm.density, dm.densityDpi, isDark)
        style.addImages(HashMap(icons))
        ensureCursorRegistered(context, style, activeCursor)
    }

    private fun getOrBuildIconMap(
        density: Float,
        dpi: Int,
        isDark: Boolean,
    ): HashMap<String, Bitmap> {
        val key = IconCacheKey(isDark = isDark, densityDpi = dpi)
        synchronized(iconCacheLock) {
            iconCache[key]?.let { return it }
        }
        val built = buildIconMap(density, dpi, isDark)
        synchronized(iconCacheLock) {
            return iconCache[key] ?: built.also { iconCache[key] = it }
        }
    }

    private fun getOrLoadCursorBitmap(
        context: Context,
        cursorStyle: CursorStyle,
        @DrawableRes resId: Int,
        density: Float,
        dpi: Int,
    ): Bitmap? {
        val key = CursorCacheKey(cursor = cursorStyle, densityDpi = dpi)
        synchronized(cursorCacheLock) {
            cursorCache[key]?.let { return it }
        }
        val loaded = loadCursorBitmap(context, resId, density, dpi) ?: return null
        synchronized(cursorCacheLock) {
            return cursorCache[key] ?: loaded.also { cursorCache[key] = it }
        }
    }

    private fun buildIconMap(
        density: Float,
        dpi: Int,
        isDark: Boolean,
    ): HashMap<String, Bitmap> {
        val daylight = !isDark
        val out = HashMap<String, Bitmap>(32)

        fun put(name: String, bitmap: Bitmap) {
            bitmap.density = dpi
            out[name] = bitmap
        }

        // 1. Все типы камер в 3 состояниях: calm / path / alert (стационарные дедуплицированы)
        registerCameraSet(density, dpi, daylight, ::put)

        // 2. Маршрутные маркеры и стрелки
        put(DEST_PIN, drawFromIconSet("route-flag", daylight, density, dpi, sideDp = 26f))
        put(PARKED_CAR, drawFromIconSet("route-parked", daylight, density, dpi, sideDp = 24f))
        put(ROUTE_ARROW, drawRouteArrow(daylight, density, dpi))
        put(
            MANEUVER_HEAD,
            drawManeuverHead(COLOR_WHITE, sideDp = 36f, density = density, dpi = dpi),
        )
        put(
            MANEUVER_HEAD_CASING,
            drawManeuverHead(
                if (daylight) COLOR_ROUTE_CASING_DAY else COLOR_ROUTE_CASING_NIGHT,
                sideDp = 46f,
                density = density,
                dpi = dpi,
            ),
        )

        // 3. АГНКС (метан)
        put(
            CNG_GAS,
            drawCarrierGlyph(
                carrierKey = "rsquare",
                glyphKey = "cng",
                fillColor = if (daylight) COLOR_SUCCESS_DAY else COLOR_SUCCESS_NIGHT,
                inkColor = if (daylight) COLOR_WHITE else COLOR_DARK_INK,
                rimColor = if (daylight) COLOR_WHITE else COLOR_DARK_INK,
                sideDp = 24f,
                daylight = daylight,
                density = density,
                dpi = dpi,
            ),
        )
        put(
            CNG_NOGAS,
            drawCarrierGlyph(
                carrierKey = "rsquare",
                glyphKey = "cng",
                fillColor = COLOR_GRAPHITE_CALM_DAY,
                inkColor = COLOR_WHITE,
                rimColor = if (daylight) COLOR_WHITE else COLOR_DARK_INK,
                sideDp = 24f,
                daylight = daylight,
                density = density,
                dpi = dpi,
                strikeThrough = true,
            ),
        )
        put(
            CNG_UNKNOWN,
            drawCarrierGlyph(
                carrierKey = "rsquare",
                glyphKey = "cng",
                fillColor = if (daylight) COLOR_WARNING_DAY else COLOR_WARNING_AMBER,
                inkColor = if (daylight) COLOR_WHITE else COLOR_DARK_INK,
                rimColor = if (daylight) COLOR_WHITE else COLOR_DARK_INK,
                sideDp = 24f,
                daylight = daylight,
                density = density,
                dpi = dpi,
            ),
        )

        // 4. Дорожные значки и POI базового стиля
        put(TRAFFIC_LIGHT_DAY, drawTrafficLight(daylight = true, density = density, dpi = dpi))
        put(TRAFFIC_LIGHT_NIGHT, drawTrafficLight(daylight = false, density = density, dpi = dpi))
        put(POI_FUEL, drawFromIconSet("fuel", daylight, density, dpi))
        put(POI_PARKING, drawFromIconSet("parking", daylight, density, dpi))
        put(POI_DEFAULT, drawFromIconSet("information", daylight, density, dpi))
        put(ROADWORK, drawFromIconSet("roadworks", daylight, density, dpi))
        put(CLOSURE, drawFromIconSet("closure", daylight, density, dpi))
        put(STOP_SIGN, drawFromIconSet("stop", daylight, density, dpi))

        // 5. Курсор по умолчанию (3-тоновая синяя стрелка); PNG-курсоры грузятся лениво в ensureCursorRegistered
        put(CURSOR_DEFAULT, drawDefaultCursor(density, dpi))
        return out
    }

    private fun registerCameraSet(
        density: Float,
        dpi: Int,
        daylight: Boolean,
        put: (String, Bitmap) -> Unit,
    ) {
        val alertFill = if (daylight) COLOR_DANGER_DAY else COLOR_DANGER_NIGHT
        val alertInk = if (daylight) COLOR_WHITE else COLOR_DARK_INK
        val calmFill = if (daylight) COLOR_GRAPHITE_CALM_DAY else COLOR_CALM_NIGHT_FILL
        val calmInk = COLOR_WHITE
        val calmRim = if (daylight) COLOR_WHITE else COLOR_CALM_NIGHT_RIM
        val pathFill = if (daylight) COLOR_GRAPHITE_DAY else COLOR_GRAPHITE_NIGHT
        val pathInk = if (daylight) COLOR_WHITE else COLOR_DARK_INK
        val dpsFill = COLOR_POST_SLATE
        val dpsInk = COLOR_WHITE

        // Стационарные камеры / радары / интеллектуальные (единый дедуплицированный растр) + прочие
        val stationarySpecs = listOf(
            CAMERA_STATIONARY to "camera",
            CAMERA_OTHER to "other",
        )
        for ((name, glyph) in stationarySpecs) {
            put(
                name,
                drawCarrierGlyph("disc", glyph, calmFill, calmInk, calmRim, CAMERA_CALM_DP, daylight, density, dpi),
            )
            put(
                "$name-path",
                drawCarrierGlyph("pin", glyph, pathFill, pathInk, COLOR_WHITE, CAMERA_PATH_DP, daylight, density, dpi),
            )
            put(
                "$name-alert",
                drawCarrierGlyph("pin", glyph, alertFill, alertInk, COLOR_WHITE, CAMERA_ALERT_DP, daylight, density, dpi),
            )
        }

        // Пост ДПС — графитово-сизый щит (postSlate, не конфликтует с синим маршрутом)
        put(
            CAMERA_DPS,
            drawCarrierGlyph("disc", "post", dpsFill, dpsInk, calmRim, CAMERA_CALM_DP, daylight, density, dpi),
        )
        put(
            "$CAMERA_DPS-path",
            drawCarrierGlyph("pin", "post", dpsFill, dpsInk, COLOR_WHITE, CAMERA_PATH_DP, daylight, density, dpi),
        )
        put(
            "$CAMERA_DPS-alert",
            drawCarrierGlyph("pin", "post", alertFill, alertInk, COLOR_WHITE, CAMERA_ALERT_DP, daylight, density, dpi),
        )

        // Тренога и передвижной радар — янтарный ромб (внезапные точки всегда заметны)
        val diamondRim = if (daylight) COLOR_DARK_INK else COLOR_WHITE
        val diamondOuter = if (daylight) COLOR_WHITE else null
        for ((name, glyph) in listOf(CAMERA_TRIPOD to "tripod", CAMERA_MOBILE to "mobileRadar")) {
            val normal = drawCarrierGlyph(
                carrierKey = "diamond",
                glyphKey = glyph,
                fillColor = COLOR_WARNING_AMBER,
                inkColor = COLOR_DARK_INK,
                rimColor = diamondRim,
                sideDp = DIAMOND_DP,
                daylight = daylight,
                density = density,
                dpi = dpi,
                outerRimColor = diamondOuter,
            )
            put(name, normal)
            put("$name-path", normal)
            put(
                "$name-alert",
                drawCarrierGlyph(
                    carrierKey = "diamond",
                    glyphKey = glyph,
                    fillColor = alertFill,
                    inkColor = alertInk,
                    rimColor = COLOR_WHITE,
                    sideDp = DIAMOND_ALERT_DP,
                    daylight = daylight,
                    density = density,
                    dpi = dpi,
                ),
            )
        }

        // ДТП — красный треугольник
        val accidentNormal = drawCarrierGlyph(
            carrierKey = "triangle",
            glyphKey = "accident",
            fillColor = COLOR_DANGER_DAY,
            inkColor = COLOR_WHITE,
            rimColor = COLOR_WHITE,
            sideDp = TRIANGLE_DP,
            daylight = daylight,
            density = density,
            dpi = dpi,
        )
        put(CAMERA_ACCIDENT, accidentNormal)
        put("$CAMERA_ACCIDENT-path", accidentNormal)
        put(
            "$CAMERA_ACCIDENT-alert",
            drawCarrierGlyph(
                carrierKey = "triangle",
                glyphKey = "accident",
                fillColor = alertFill,
                inkColor = alertInk,
                rimColor = COLOR_WHITE,
                sideDp = TRIANGLE_ALERT_DP,
                daylight = daylight,
                density = density,
                dpi = dpi,
            ),
        )
    }

    /** Рисует иконку из таблицы `IconPaths.icons` по стилю Б (плашка, кант, мягкая тень). */
    private fun drawFromIconSet(
        iconName: String,
        daylight: Boolean,
        density: Float,
        dpi: Int,
        sideDp: Float = PLACE_SIDE_DP,
    ): Bitmap {
        val spec = IconPaths.icons[iconName]
        val role = spec?.let { IconPaths.roles[it.role] }?.let { if (daylight) it.day else it.night }
        val carrierKey = spec?.carrier ?: "disc"
        val glyphKey = spec?.glyph ?: "other"
        val fill = role?.fill ?: if (daylight) COLOR_GRAPHITE_CALM_DAY else COLOR_GRAPHITE_CALM_NIGHT
        val ink = role?.ink ?: COLOR_WHITE
        val rim = if (daylight) COLOR_WHITE else COLOR_DARK_INK
        val effectiveSide = (sideDp * (spec?.factor ?: 1.0)).toFloat()
        return drawCarrierGlyph(carrierKey, glyphKey, fill, ink, rim, effectiveSide, daylight, density, dpi)
    }

    private fun drawCarrierGlyph(
        carrierKey: String,
        glyphKey: String,
        fillColor: Int,
        inkColor: Int,
        rimColor: Int,
        sideDp: Float,
        daylight: Boolean,
        density: Float,
        dpi: Int,
        outerRimColor: Int? = null,
        dashedRim: Boolean = false,
        strikeThrough: Boolean = false,
    ): Bitmap {
        val carrier = IconPaths.carriers[carrierKey] ?: IconPaths.carriers.getValue("disc")
        // Нормализуем ширину носителя (diamond=30, triangle=28 vs disc/pin=24), чтобы избежать двойного масштабирования
        val refWidth = max(carrier.width.toFloat(), 24f)
        val unit = sideDp / refWidth
        val wDp = carrier.width.toFloat() * unit
        val hDp = carrier.height.toFloat() * unit
        val pad = SHADOW_PAD_DP + if (outerRimColor != null) 1.5f else 0f
        val canvasW = ceil(wDp + 2f * pad)
        val canvasH = ceil(hDp + 2f * pad)

        val bmp = createScaledBitmap(canvasW, canvasH, density, dpi)
        val canvas = Canvas(bmp)
        canvas.scale(density, density)

        val plate = RectF(
            (canvasW - wDp) / 2f,
            if (carrier.anchorBottom) canvasH - hDp - 1.5f else (canvasH - hDp) / 2f,
            (canvasW + wDp) / 2f,
            if (carrier.anchorBottom) canvasH - 1.5f else (canvasH + hDp) / 2f,
        )
        val carrierPath = IconPaths.path(carrier.d, plate, grid = carrier.width)

        // Заливка + мягкая тень под носителем
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = fillColor
            val shadowAlpha = if (daylight) (IconPaths.Plate.SHADOW_ALPHA_DAY * 255).toInt()
            else (IconPaths.Plate.SHADOW_ALPHA_NIGHT * 255).toInt()
            setShadowLayer(
                IconPaths.Plate.SHADOW_BLUR_DAY.toFloat(),
                0f,
                IconPaths.Plate.SHADOW_OFFSET_DAY.toFloat(),
                Color.argb(shadowAlpha, 0, 0, 0),
            )
        }

        val rimWidth = if (daylight) IconPaths.Plate.RIM_WIDTH_DAY.toFloat()
        else IconPaths.Plate.RIM_WIDTH_NIGHT.toFloat()

        // Внешний контрастный ореол (для янтарного ромба днём)
        if (outerRimColor != null) {
            val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = rimWidth * 2f + 1.8f
                strokeJoin = Paint.Join.ROUND
                strokeCap = Paint.Cap.ROUND
                color = outerRimColor
            }
            canvas.drawPath(carrierPath, outerPaint)
        }

        canvas.drawPath(carrierPath, fillPaint)

        // Кант носителя
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = rimWidth
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            color = rimColor
            if (dashedRim) {
                pathEffect = DashPathEffect(floatArrayOf(sideDp * 0.14f, sideDp * 0.09f), 0f)
            }
        }
        canvas.drawPath(carrierPath, rimPaint)

        // Векторный глиф внутри носителя
        val glyphRect = RectF(
            plate.left + carrier.glyphX.toFloat() * unit,
            plate.top + carrier.glyphY.toFloat() * unit,
            plate.left + (carrier.glyphX + carrier.glyphSize).toFloat() * unit,
            plate.top + (carrier.glyphY + carrier.glyphSize).toFloat() * unit,
        )
        val strokeScale = max(glyphRect.width() / 24f, IconPaths.Plate.MIN_LINE.toFloat() / 2f)
        val parts = IconPaths.glyphs[glyphKey].orEmpty()

        val glyphStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = inkColor
        }
        val glyphFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = inkColor
        }

        for (part in parts) {
            if (part.bareOnly) continue
            val path = IconPaths.path(part.d, glyphRect, grid = 24.0)
            if (part.evenOdd) path.fillType = Path.FillType.EVEN_ODD
            when (part.role) {
                IconPaths.Role.STROKE -> {
                    glyphStroke.strokeWidth = part.width.toFloat() * strokeScale
                    canvas.drawPath(path, glyphStroke)
                }
                IconPaths.Role.FILL -> {
                    canvas.drawPath(path, glyphFill)
                }
            }
        }

        if (strikeThrough) {
            val slashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2.0f
                strokeCap = Paint.Cap.ROUND
                color = Color.argb(230, 255, 255, 255)
            }
            canvas.drawLine(
                plate.left + wDp * 0.22f,
                plate.bottom - hDp * 0.22f,
                plate.right - wDp * 0.22f,
                plate.top + hDp * 0.22f,
                slashPaint,
            )
        }

        return bmp
    }

    /** Белый шеврон направления вдоль маршрута, направленный вверх (0° = север). */
    private fun drawRouteArrow(daylight: Boolean, density: Float, dpi: Int): Bitmap {
        val wDp = 16f
        val hDp = 16f
        val bmp = createScaledBitmap(wDp, hDp, density, dpi)
        val canvas = Canvas(bmp)
        canvas.scale(density, density)

        val chevron = Path().apply {
            moveTo(3.5f, 10.8f)
            lineTo(8.0f, 5.2f)
            lineTo(12.5f, 10.8f)
        }

        val casingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4.2f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = if (daylight) COLOR_ROUTE_CASING_DAY else COLOR_ROUTE_CASING_NIGHT
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.2f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = COLOR_WHITE
        }
        canvas.drawPath(chevron, casingPaint)
        canvas.drawPath(chevron, bodyPaint)
        return bmp
    }

    /** Наконечник стрелки манёвра (треугольник носом вверх). */
    private fun drawManeuverHead(fillColor: Int, sideDp: Float, density: Float, dpi: Int): Bitmap {
        val bmp = createScaledBitmap(sideDp, sideDp, density, dpi)
        val canvas = Canvas(bmp)
        canvas.scale(density, density)

        val path = Path().apply {
            moveTo(sideDp * 0.50f, sideDp * 0.08f)
            lineTo(sideDp * 0.90f, sideDp * 0.86f)
            lineTo(sideDp * 0.50f, sideDp * 0.68f)
            lineTo(sideDp * 0.10f, sideDp * 0.86f)
            close()
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = fillColor
        }
        canvas.drawPath(path, paint)
        return bmp
    }

    /** Капсула светофора для векторных слоёв `radar-signal-*`. */
    private fun drawTrafficLight(daylight: Boolean, density: Float, dpi: Int): Bitmap {
        val wDp = 16f
        val hDp = 28f
        val bmp = createScaledBitmap(wDp, hDp, density, dpi)
        val canvas = Canvas(bmp)
        canvas.scale(density, density)

        val body = RectF(2.5f, 2f, wDp - 2.5f, hDp - 2f)
        val radius = body.width() / 2f
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_DARK_INK
            setShadowLayer(2f, 0f, 1f, Color.argb(90, 0, 0, 0))
        }
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.4f
            color = if (daylight) COLOR_WHITE else COLOR_GRAPHITE_NIGHT
        }
        canvas.drawRoundRect(body, radius, radius, fillPaint)
        canvas.drawRoundRect(body, radius, radius, rimPaint)

        val lensR = 2.6f
        val cx = wDp / 2f
        val redPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_DANGER_NIGHT
        }
        val greenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_SUCCESS_NIGHT
        }
        canvas.drawCircle(cx, body.top + body.height() * 0.30f, lensR, redPaint)
        canvas.drawCircle(cx, body.top + body.height() * 0.70f, lensR, greenPaint)
        return bmp
    }

    /** Стрелка «я» по умолчанию: трёхтоновый синий конус носом на север с белым кантом. */
    private fun drawDefaultCursor(density: Float, dpi: Int): Bitmap {
        val wDp = 40f
        val hDp = 46f
        val bmp = createScaledBitmap(wDp, hDp, density, dpi)
        val canvas = Canvas(bmp)
        canvas.scale(density, density)

        val cx = wDp / 2f
        val tipY = 6f
        val baseY = hDp - 7f
        val notchY = hDp - 14f
        val wingHalf = 13f

        val fullCone = Path().apply {
            moveTo(cx, tipY)
            lineTo(cx + wingHalf, baseY)
            lineTo(cx, notchY)
            lineTo(cx - wingHalf, baseY)
            close()
        }
        val leftHalf = Path().apply {
            moveTo(cx, tipY)
            lineTo(cx, notchY)
            lineTo(cx - wingHalf, baseY)
            close()
        }
        val rightHalf = Path().apply {
            moveTo(cx, tipY)
            lineTo(cx + wingHalf, baseY)
            lineTo(cx, notchY)
            close()
        }

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_WHITE
            setShadowLayer(4f, 0f, 2f, Color.argb(110, 0, 0, 0))
        }
        canvas.drawPath(fullCone, shadowPaint)

        val leftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xFF4CA8FF.toInt()
        }
        val rightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_ACCENT_DAY
        }
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.4f
            strokeJoin = Paint.Join.ROUND
            color = COLOR_WHITE
        }
        canvas.drawPath(leftHalf, leftPaint)
        canvas.drawPath(rightHalf, rightPaint)
        canvas.drawPath(fullCone, rimPaint)
        return bmp
    }

    private fun loadCursorBitmap(
        context: Context,
        @DrawableRes resId: Int,
        density: Float,
        dpi: Int,
    ): Bitmap? {
        val raw = BitmapFactory.decodeResource(context.resources, resId) ?: return null
        val targetW = max(1, ceil(CURSOR_WIDTH_DP * density).toInt())
        val targetH = max(1, ceil(CURSOR_HEIGHT_DP * density).toInt())
        val scaled = if (raw.width != targetW || raw.height != targetH) {
            Bitmap.createScaledBitmap(raw, targetW, targetH, true).also {
                if (it !== raw) raw.recycle()
            }
        } else {
            raw
        }
        scaled.density = dpi
        return scaled
    }

    private fun createScaledBitmap(widthDp: Float, heightDp: Float, density: Float, dpi: Int): Bitmap {
        val wPx = max(1, ceil(widthDp * density).toInt())
        val hPx = max(1, ceil(heightDp * density).toInt())
        return Bitmap.createBitmap(wPx, hPx, Bitmap.Config.ARGB_8888).apply {
            this.density = dpi
        }
    }

    // --- Геометрия зон на асфальте (GeoJSON Polygon) ---

    /**
     * Строит GeoJSON-полигон зоны фиксации камеры (80 м полосы подъезда или радарного конуса).
     *
     * - При заданном [bearingDeg] и `coneHalfAngleDeg == null`: прямоугольная полоса длиной
     *   [lengthMeters] и шириной `2 * halfWidthMeters`, уходящая от камеры навстречу движению (`bearingDeg + 180°`).
     * - При заданном [bearingDeg] и [coneHalfAngleDeg]: радарный сектор с вершиной в [center].
     * - При `bearingDeg == null`: круговая зона радиусом `lengthMeters / 2`.
     */
    fun drawPolygonZone(
        center: GeoPoint,
        bearingDeg: Double?,
        lengthMeters: Double = AppConfig.PASS_ZONE_METERS,
        halfWidthMeters: Double = DEFAULT_ZONE_HALF_WIDTH_METERS,
        coneHalfAngleDeg: Double? = null,
    ): Feature {
        if (bearingDeg == null || !bearingDeg.isFinite()) {
            return drawCircleZone(center, radiusMeters = max(halfWidthMeters, lengthMeters * 0.5))
        }
        val approachDir = (bearingDeg + 180.0) % 360.0
        val ring = ArrayList<Point>()

        if (coneHalfAngleDeg != null && coneHalfAngleDeg > 0.0) {
            ring.add(Point.fromLngLat(center.lon, center.lat))
            val startAngle = approachDir - coneHalfAngleDeg
            val sweep = coneHalfAngleDeg * 2.0
            for (i in 0..DEFAULT_CONE_SEGMENTS) {
                val angle = (startAngle + sweep * i / DEFAULT_CONE_SEGMENTS + 360.0) % 360.0
                val p = GeoMath.destination(center, angle, lengthMeters)
                ring.add(Point.fromLngLat(p.lon, p.lat))
            }
            ring.add(ring.first())
        } else {
            val leftBearing = (approachDir - 90.0 + 360.0) % 360.0
            val rightBearing = (approachDir + 90.0) % 360.0
            val farCenter = GeoMath.destination(center, approachDir, lengthMeters)

            val p1 = GeoMath.destination(center, leftBearing, halfWidthMeters)
            val p2 = GeoMath.destination(center, rightBearing, halfWidthMeters)
            val p3 = GeoMath.destination(farCenter, rightBearing, halfWidthMeters)
            val p4 = GeoMath.destination(farCenter, leftBearing, halfWidthMeters)

            ring.add(Point.fromLngLat(p1.lon, p1.lat))
            ring.add(Point.fromLngLat(p2.lon, p2.lat))
            ring.add(Point.fromLngLat(p3.lon, p3.lat))
            ring.add(Point.fromLngLat(p4.lon, p4.lat))
            ring.add(ring.first())
        }

        return Feature.fromGeometry(Polygon.fromLngLats(listOf(ring)))
    }

    /** Круговой GeoJSON-полигон (для зон частых треног / всенаправленных камер). */
    fun drawCircleZone(
        center: GeoPoint,
        radiusMeters: Double,
        segments: Int = DEFAULT_CIRCLE_SEGMENTS,
    ): Feature {
        val count = max(8, segments)
        val ring = ArrayList<Point>(count + 1)
        val dLat = radiusMeters / GeoMath.METERS_PER_DEGREE_LAT
        val cosLat = max(0.01, cos(Math.toRadians(center.lat)))
        val dLon = radiusMeters / (GeoMath.METERS_PER_DEGREE_LAT * cosLat)
        for (i in 0 until count) {
            val theta = 2.0 * Math.PI * i / count
            val lat = center.lat + dLat * cos(theta)
            val lon = center.lon + dLon * sin(theta)
            ring.add(Point.fromLngLat(lon, lat))
        }
        ring.add(ring.first())
        return Feature.fromGeometry(Polygon.fromLngLats(listOf(ring)))
    }
}
