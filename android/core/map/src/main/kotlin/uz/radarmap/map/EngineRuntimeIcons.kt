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
import android.graphics.Typeface
import androidx.annotation.DrawableRes
import org.maplibre.android.maps.Style
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import uz.radarmap.designsystem.IconPaths
import uz.radarmap.designsystem.drawCameraSignGlyph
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
    // --- Имена иконок камер (вариант D «Яркие камеры» + свежие/погасшие/призраки) ---
    const val CAMERA_STATIONARY = "radar-cam-stationary"
    const val CAMERA_RADAR = CAMERA_STATIONARY
    const val CAMERA_INTELLIGENT = CAMERA_STATIONARY
    const val CAMERA_MOBILE = "radar-cam-mobile"
    const val CAMERA_MOBILE_FRESH = "radar-cam-mobile-fresh"
    const val CAMERA_TRIPOD = "radar-cam-tripod"
    const val CAMERA_TRIPOD_FRESH = "radar-cam-tripod-fresh"
    const val CAMERA_DPS = "radar-cam-dps"
    const val CAMERA_ACCIDENT = "radar-cam-accident"
    const val CAMERA_OTHER = "radar-cam-other"
    const val BADGE_GHOST = "radar-badge-ghost"
    const val BADGE_OWN = "radar-badge-own"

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

    // --- Палитра А «Синий навигатор» и вариант D «Яркие камеры» (числовые цвета) ---
    private const val COLOR_ACCENT_DAY = 0xFF0B62D0.toInt()
    private const val COLOR_ACCENT_NIGHT = 0xFF5FA2FF.toInt()
    private const val COLOR_DANGER_DAY = 0xFFD93025.toInt()
    private const val COLOR_DANGER_NIGHT = 0xFFFF5A4E.toInt()
    private const val COLOR_CAMERA_RED = 0xFFD93025.toInt()
    private const val COLOR_POST_PURPLE = 0xFF7A2FB0.toInt()
    private const val COLOR_ACCIDENT_RED = 0xFFC62828.toInt()
    private const val COLOR_OTHER_TEAL = 0xFF007C80.toInt()
    private const val COLOR_LIVE_AMBER = 0xFFFFA000.toInt()
    private const val COLOR_LIVE_INK = 0xFF1C1C1E.toInt()
    private const val COLOR_WARNING_AMBER = 0xFFFFB020.toInt()
    private const val COLOR_WARNING_DAY = 0xFF9A5800.toInt()
    private const val COLOR_SUCCESS_DAY = 0xFF177A41.toInt()
    private const val COLOR_SUCCESS_NIGHT = 0xFF4CC27A.toInt()
    private const val COLOR_GRAPHITE_DAY = 0xFF3D4652.toInt()
    private const val COLOR_GRAPHITE_CALM_DAY = 0xFF5E6773.toInt()
    private const val COLOR_GRAPHITE_NIGHT = 0xFFE3E7ED.toInt()
    private const val COLOR_GRAPHITE_CALM_NIGHT = 0xFFAEB6C2.toInt()
    private const val COLOR_POST_SLATE = 0xFF46525E.toInt()
    private const val COLOR_DARK_INK = 0xFF14181D.toInt()
    private const val COLOR_WHITE = 0xFFFFFFFF.toInt()
    private const val COLOR_ROUTE_CASING_DAY = 0xFF0A3F8F.toInt()
    private const val COLOR_ROUTE_CASING_NIGHT = 0xFF0E1A33.toInt()
    private const val COLOR_SIGNAL_BODY = 0xFF2B323B.toInt()
    private const val COLOR_SIGNAL_VISOR = 0xFF4A535F.toInt()
    private const val COLOR_SIGNAL_STOP = 0xFFFF7A70.toInt()
    private const val COLOR_SIGNAL_CAUTION = 0xFFFFB020.toInt()
    private const val COLOR_SIGNAL_GO = 0xFF4CC27A.toInt()
    private const val COLOR_SIGNAL_NIGHT_RIM = 0xFFE3E7ED.toInt()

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
    private const val TRIANGLE_CALM_DP = 24f
    private const val TRIANGLE_DP = 28f
    private const val TRIANGLE_ALERT_DP = 36f
    private const val ALERT_RIM_SHARE = 0.14f
    private const val SHADOW_PAD_DP = 3.5f
    private const val PLACE_SIDE_DP = 22f
    private const val CURSOR_WIDTH_DP = 44f
    private const val CURSOR_HEIGHT_DP = 60f
    private const val DEFAULT_ZONE_HALF_WIDTH_METERS = 14.0
    private const val DEFAULT_CONE_SEGMENTS = 16
    private const val DEFAULT_CIRCLE_SEGMENTS = 32

    /** Имя зарегистрированной картинки для данного [CameraType] и состояния (обычная / на пути / тревога / свежая / призрак). */
    fun iconNameFor(
        type: CameraType,
        isAlert: Boolean = false,
        onPath: Boolean = false,
        active: Boolean = false,
        ghost: Boolean = false,
    ): String {
        if (type.isLiveMark) {
            val base = if (type is CameraType.Tripod) CAMERA_TRIPOD else CAMERA_MOBILE
            if (isAlert) return "$base-alert"
            val freshBase = if (active) {
                if (type is CameraType.Tripod) CAMERA_TRIPOD_FRESH else CAMERA_MOBILE_FRESH
            } else {
                base
            }
            return if (ghost) "$freshBase-ghost" else freshBase
        }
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

    /** Цвет мелкой точки камеры для дальнего масштаба (`camera-dots`, вариант D «Яркие камеры»). */
    fun dotColorHex(
        type: CameraType,
        active: Boolean = false,
        isDark: Boolean = false,
        isAlert: Boolean = false,
    ): String {
        if (isAlert) return if (type is CameraType.Accident) "#C62828" else "#D93025"
        return when (type) {
            CameraType.StationaryCamera,
            CameraType.StationaryRadar,
            CameraType.IntelligentRadar,
            -> "#D93025"
            CameraType.DpsPost -> "#7A2FB0"
            CameraType.Accident -> "#C62828"
            CameraType.Tripod,
            CameraType.MobileRadar,
            -> if (active) "#FFA000" else if (isDark) "#AEB6C2" else "#3D4652"
            is CameraType.Other -> "#007C80"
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
        val alertRimPin = CAMERA_ALERT_DP * ALERT_RIM_SHARE
        val alertRimDiamond = DIAMOND_ALERT_DP * ALERT_RIM_SHARE
        val alertRimTriangle = TRIANGLE_ALERT_DP * ALERT_RIM_SHARE

        // 1. Стационарная камера / радар / интеллектуальная — яркий красный #D93025, белый глиф знака 6.21/8.23 и белый кант
        put(
            CAMERA_STATIONARY,
            drawCarrierGlyph("disc", "camera", COLOR_CAMERA_RED, COLOR_WHITE, COLOR_WHITE, CAMERA_CALM_DP, daylight, density, dpi),
        )
        put(
            "$CAMERA_STATIONARY-path",
            drawCarrierGlyph("pin", "camera", COLOR_CAMERA_RED, COLOR_WHITE, COLOR_WHITE, CAMERA_PATH_DP, daylight, density, dpi),
        )
        put(
            "$CAMERA_STATIONARY-alert",
            drawCarrierGlyph(
                "pin",
                "camera",
                COLOR_CAMERA_RED,
                COLOR_WHITE,
                COLOR_WHITE,
                CAMERA_ALERT_DP,
                daylight,
                density,
                dpi,
                rimWidthOverrideDp = alertRimPin,
            ),
        )

        // 2. Пост ДПС — фиолетовый #7A2FB0 (в тревоге красный #D93025), белый глиф и белый кант
        put(
            CAMERA_DPS,
            drawCarrierGlyph("disc", "post", COLOR_POST_PURPLE, COLOR_WHITE, COLOR_WHITE, CAMERA_CALM_DP, daylight, density, dpi),
        )
        put(
            "$CAMERA_DPS-path",
            drawCarrierGlyph("pin", "post", COLOR_POST_PURPLE, COLOR_WHITE, COLOR_WHITE, CAMERA_PATH_DP, daylight, density, dpi),
        )
        put(
            "$CAMERA_DPS-alert",
            drawCarrierGlyph(
                "pin",
                "post",
                COLOR_CAMERA_RED,
                COLOR_WHITE,
                COLOR_WHITE,
                CAMERA_ALERT_DP,
                daylight,
                density,
                dpi,
                rimWidthOverrideDp = alertRimPin,
            ),
        )

        // 3. Прочее — бирюзовый #007C80 (в тревоге красный #D93025), белый глиф и белый кант
        put(
            CAMERA_OTHER,
            drawCarrierGlyph("disc", "other", COLOR_OTHER_TEAL, COLOR_WHITE, COLOR_WHITE, CAMERA_CALM_DP, daylight, density, dpi),
        )
        put(
            "$CAMERA_OTHER-path",
            drawCarrierGlyph("pin", "other", COLOR_OTHER_TEAL, COLOR_WHITE, COLOR_WHITE, CAMERA_PATH_DP, daylight, density, dpi),
        )
        put(
            "$CAMERA_OTHER-alert",
            drawCarrierGlyph(
                "pin",
                "other",
                COLOR_CAMERA_RED,
                COLOR_WHITE,
                COLOR_WHITE,
                CAMERA_ALERT_DP,
                daylight,
                density,
                dpi,
                rimWidthOverrideDp = alertRimPin,
            ),
        )

        // 4. Тренога и передвижной радар — ромб:
        //    свежая (#FFA000 + #1C1C1E глиф + #1C1C1E/#FFFFFF кант),
        //    погасшая (#3D4652 день / #AEB6C2 ночь),
        //    призрак (двухцветный пунктир: сплошной белый + пунктир #1C1C1E),
        //    тревога (#D93025 + белый глиф + толстый белый кант 0.14*side).
        val freshRim = if (daylight) COLOR_LIVE_INK else COLOR_WHITE
        val freshOuter = if (daylight) COLOR_WHITE else null
        val fadedFill = if (daylight) COLOR_GRAPHITE_DAY else COLOR_GRAPHITE_CALM_NIGHT
        val fadedInk = if (daylight) COLOR_WHITE else COLOR_DARK_INK

        val livePairs = listOf(
            Triple(CAMERA_TRIPOD, CAMERA_TRIPOD_FRESH, "tripod"),
            Triple(CAMERA_MOBILE, CAMERA_MOBILE_FRESH, "mobileRadar"),
        )
        for ((fadedName, freshName, glyph) in livePairs) {
            val fadedSolid = drawCarrierGlyph(
                carrierKey = "diamond",
                glyphKey = glyph,
                fillColor = fadedFill,
                inkColor = fadedInk,
                rimColor = COLOR_WHITE,
                sideDp = DIAMOND_DP,
                daylight = daylight,
                density = density,
                dpi = dpi,
            )
            put(fadedName, fadedSolid)
            put("$fadedName-path", fadedSolid)
            put(
                "$fadedName-ghost",
                drawCarrierGlyph(
                    carrierKey = "diamond",
                    glyphKey = glyph,
                    fillColor = fadedFill,
                    inkColor = fadedInk,
                    rimColor = COLOR_LIVE_INK,
                    sideDp = DIAMOND_DP,
                    daylight = daylight,
                    density = density,
                    dpi = dpi,
                    dashedRim = true,
                    dashedAltRimColor = COLOR_WHITE,
                ),
            )
            val freshSolid = drawCarrierGlyph(
                carrierKey = "diamond",
                glyphKey = glyph,
                fillColor = COLOR_LIVE_AMBER,
                inkColor = COLOR_LIVE_INK,
                rimColor = freshRim,
                sideDp = DIAMOND_DP,
                daylight = daylight,
                density = density,
                dpi = dpi,
                outerRimColor = freshOuter,
            )
            put(freshName, freshSolid)
            put("$freshName-path", freshSolid)
            put(
                "$freshName-ghost",
                drawCarrierGlyph(
                    carrierKey = "diamond",
                    glyphKey = glyph,
                    fillColor = COLOR_LIVE_AMBER,
                    inkColor = COLOR_LIVE_INK,
                    rimColor = COLOR_LIVE_INK,
                    sideDp = DIAMOND_DP,
                    daylight = daylight,
                    density = density,
                    dpi = dpi,
                    dashedRim = true,
                    dashedAltRimColor = COLOR_WHITE,
                ),
            )
            put(
                "$fadedName-alert",
                drawCarrierGlyph(
                    carrierKey = "diamond",
                    glyphKey = glyph,
                    fillColor = COLOR_CAMERA_RED,
                    inkColor = COLOR_WHITE,
                    rimColor = COLOR_WHITE,
                    sideDp = DIAMOND_ALERT_DP,
                    daylight = daylight,
                    density = density,
                    dpi = dpi,
                    rimWidthOverrideDp = alertRimDiamond,
                ),
            )
        }

        // 5. ДТП — красный треугольник #C62828
        put(
            CAMERA_ACCIDENT,
            drawCarrierGlyph("triangle", "accident", COLOR_ACCIDENT_RED, COLOR_WHITE, COLOR_WHITE, TRIANGLE_CALM_DP, daylight, density, dpi),
        )
        put(
            "$CAMERA_ACCIDENT-path",
            drawCarrierGlyph("triangle", "accident", COLOR_ACCIDENT_RED, COLOR_WHITE, COLOR_WHITE, TRIANGLE_DP, daylight, density, dpi),
        )
        put(
            "$CAMERA_ACCIDENT-alert",
            drawCarrierGlyph(
                carrierKey = "triangle",
                glyphKey = "accident",
                fillColor = COLOR_ACCIDENT_RED,
                inkColor = COLOR_WHITE,
                rimColor = COLOR_WHITE,
                sideDp = TRIANGLE_ALERT_DP,
                daylight = daylight,
                density = density,
                dpi = dpi,
                rimWidthOverrideDp = alertRimTriangle,
            ),
        )

        // 6. Пометки поверх значка: «?» для неподтверждённых и зелёная «✓» для знакомых камер
        put(BADGE_GHOST, drawBadgeIcon(fillColor = COLOR_POST_SLATE, isQuestion = true, density = density, dpi = dpi))
        put(BADGE_OWN, drawBadgeIcon(fillColor = COLOR_SUCCESS_DAY, isQuestion = false, density = density, dpi = dpi))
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
        dashedAltRimColor: Int? = null,
        rimWidthOverrideDp: Float? = null,
        strikeThrough: Boolean = false,
    ): Bitmap {
        val carrier = IconPaths.carriers[carrierKey] ?: IconPaths.carriers.getValue("disc")
        // Нормализуем ширину носителя (diamond=30, triangle=28 vs disc/pin=24), чтобы избежать двойного масштабирования
        val refWidth = max(carrier.width.toFloat(), 24f)
        val unit = sideDp / refWidth
        val wDp = carrier.width.toFloat() * unit
        val hDp = carrier.height.toFloat() * unit
        val rimWidth = rimWidthOverrideDp
            ?: if (daylight) IconPaths.Plate.RIM_WIDTH_DAY.toFloat() else IconPaths.Plate.RIM_WIDTH_NIGHT.toFloat()
        val pad = SHADOW_PAD_DP + rimWidth * 0.5f + if (outerRimColor != null) 1.5f else 0f
        val canvasW = ceil(wDp + 2f * pad)
        val canvasH = ceil(hDp + 2f * pad)

        val bmp = createScaledBitmap(canvasW, canvasH, density, dpi)
        val canvas = Canvas(bmp)
        canvas.scale(density, density)

        val plate = RectF(
            (canvasW - wDp) / 2f,
            if (carrier.anchorBottom) canvasH - hDp - max(1.5f, rimWidth * 0.55f) else (canvasH - hDp) / 2f,
            (canvasW + wDp) / 2f,
            if (carrier.anchorBottom) canvasH - max(1.5f, rimWidth * 0.55f) else (canvasH + hDp) / 2f,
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

        // Внешний контрастный ореол (для свежей янтарной отметки днём)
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

        // Кант носителя (для призрака — двухцветный пунктир: сплошная подложка + пунктир сверху)
        if (dashedRim && dashedAltRimColor != null) {
            val altRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = max(1.8f, sideDp * 0.07f)
                strokeJoin = Paint.Join.ROUND
                strokeCap = Paint.Cap.ROUND
                color = dashedAltRimColor
            }
            canvas.drawPath(carrierPath, altRimPaint)
        }
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = if (dashedRim) max(1.8f, sideDp * 0.07f) else rimWidth
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            color = rimColor
            if (dashedRim) {
                pathEffect = DashPathEffect(floatArrayOf(sideDp * 0.14f, sideDp * 0.09f), 0f)
            }
        }
        canvas.drawPath(carrierPath, rimPaint)

        // Векторный глиф внутри носителя (для стационарных камер — дорожный знак 6.21/8.23)
        val glyphRect = RectF(
            plate.left + carrier.glyphX.toFloat() * unit,
            plate.top + carrier.glyphY.toFloat() * unit,
            plate.left + (carrier.glyphX + carrier.glyphSize).toFloat() * unit,
            plate.top + (carrier.glyphY + carrier.glyphSize).toFloat() * unit,
        )
        if (glyphKey == "camera") {
            canvas.save()
            canvas.scale(1f / density, 1f / density)
            drawCameraSignGlyph(
                canvas = canvas,
                left = glyphRect.left * density,
                top = glyphRect.top * density,
                sidePx = glyphRect.width() * density,
                colorInt = inkColor,
                density = density,
            )
            canvas.restore()
        } else {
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

    /** Малая пометка 16×16 dp поверх значка камеры: «?» (#46525E) или галочка «✓» (#177A41). */
    private fun drawBadgeIcon(
        fillColor: Int,
        isQuestion: Boolean,
        density: Float,
        dpi: Int,
    ): Bitmap {
        val sideDp = 16f
        val bmp = createScaledBitmap(sideDp, sideDp, density, dpi)
        val canvas = Canvas(bmp)
        canvas.scale(density, density)

        val whitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_WHITE
        }
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = fillColor
        }
        canvas.drawCircle(8f, 8f, 7.25f, whitePaint)
        canvas.drawCircle(8f, 8f, 5.75f, bgPaint)

        if (isQuestion) {
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = COLOR_WHITE
                textSize = 10f
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val fm = textPaint.fontMetrics
            val baseline = 8f - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText("?", 8f, baseline, textPaint)
        } else {
            val checkPath = Path().apply {
                moveTo(4.8f, 8.2f)
                lineTo(7.0f, 10.4f)
                lineTo(11.3f, 5.8f)
            }
            val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.9f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                color = COLOR_WHITE
            }
            canvas.drawPath(checkPath, checkPaint)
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

    /**
     * Трёхламповый светофор 14×30 dp с козырьками (1:1 с `trafficLightIcon`, feat/glyph-signal-1209):
     * корпус `#2B323B`, скруглённый прямоугольник `(1.0, 1.2, 12.0 × 27.6)` r=4.0, кант `1.4 dp`,
     * три огня Ø `6.0 dp` (`#FF7A70`, `#FFB020`, `#4CC27A`) с козырьками `#4A535F` (`200°..340°`).
     */
    private fun drawTrafficLight(daylight: Boolean, density: Float, dpi: Int): Bitmap {
        val wDp = 14f
        val hDp = 30f
        val bmp = createScaledBitmap(wDp, hDp, density, dpi)
        val canvas = Canvas(bmp)
        canvas.scale(density, density)

        val housing = RectF(1.0f, 1.2f, 13.0f, 28.8f)
        val cornerR = 4.0f
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_SIGNAL_BODY
        }
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.4f
            color = if (daylight) COLOR_WHITE else COLOR_SIGNAL_NIGHT_RIM
        }
        canvas.drawRoundRect(housing, cornerR, cornerR, fillPaint)
        canvas.drawRoundRect(housing, cornerR, cornerR, rimPaint)

        val visorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.3f
            strokeCap = Paint.Cap.ROUND
            color = COLOR_SIGNAL_VISOR
        }
        val lampPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        val cx = 7.0f
        val lampR = 3.0f
        val visorR = 4.05f
        val lamps = listOf(
            6.9f to COLOR_SIGNAL_STOP,
            15.0f to COLOR_SIGNAL_CAUTION,
            23.1f to COLOR_SIGNAL_GO,
        )
        val visorRect = RectF()
        for ((cy, lampColor) in lamps) {
            visorRect.set(cx - visorR, cy - visorR, cx + visorR, cy + visorR)
            canvas.drawArc(visorRect, 200f, 140f, false, visorPaint)
            lampPaint.color = lampColor
            canvas.drawCircle(cx, cy, lampR, lampPaint)
        }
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
