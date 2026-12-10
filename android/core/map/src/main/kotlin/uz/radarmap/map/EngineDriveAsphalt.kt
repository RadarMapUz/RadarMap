package uz.radarmap.map

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.PropertyValue
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.TransitionOptions
import org.maplibre.android.style.light.Position
import java.util.concurrent.ConcurrentHashMap

/**
 * Типизированный мутатор стиля карты для режима поездки и «Вождения 3D»
 * (зеркало `EngineDriveAsphalt.swift` + `DriveAsphalt.swift` + `Drive3D.swift`).
 *
 * Накладывает JSON-разницы (`map_drive_*.json`, `map_drive3d_*.json`, `map_car_*.json`)
 * прямо на живые слои [Style] через `when (layer)` и [Expression.raw] без перезагрузки стиля,
 * запоминает исходные [PropertyValue] и возвращает их при выходе из режима.
 */
class EngineDriveAsphalt {

    private data class PropertyOverride(
        val layerId: String,
        val property: String,
        val rawValue: Any,
    )

    private data class ParsedDiff(
        val overrides: List<PropertyOverride>,
        val lightIntensity: Float? = null,
        val lightPosition: Triple<Float, Float, Float>? = null,
    )

    private data class SavedProperty(
        val layerId: String,
        val property: String,
        val value: PropertyValue<*>,
    )

    private var appliedResources: List<String> = emptyList()
    private val savedOriginals = ArrayList<SavedProperty>()
    private var originalLightIntensity: Float? = null
    private var originalLightPosition: Position? = null
    private val hiddenInDrive3d = ArrayList<String>()
    private var lastRoutePaintKey: Triple<Boolean, Float, Boolean>? = null
    private var freshStyle: Boolean = true

    /** Сбрасывает накопленное состояние после полной перезагрузки [Style]. */
    fun styleLoaded() {
        freshStyle = true
        appliedResources = emptyList()
        savedOriginals.clear()
        originalLightIntensity = null
        originalLightPosition = null
        hiddenInDrive3d.clear()
        lastRoutePaintKey = null
    }

    /**
     * Обновляет режим асфальта поездки / 3D на живом [Style].
     *
     * @param active включён ли режим поездки.
     * @param isDark тёмная тема карты.
     * @param drive3d «Вождение 3D» (`map_drive3d_*`) вместо стандартного `map_drive_*`.
     * @param carMode стиль экрана автомобиля (`map_car_*` / `map_car_lanes`).
     */
    fun update(
        context: Context,
        style: Style,
        active: Boolean,
        isDark: Boolean,
        drive3d: Boolean = false,
        carMode: Boolean = false,
        onRoutePaletteChanged: ((routeDaylight: Boolean) -> Unit)? = null,
    ) {
        val daylight = !isDark
        val threeD = active && drive3d
        val wantedResources = wantedAssets(active, isDark, drive3d, carMode)

        val transitionMs = if (freshStyle) 0L else TRANSITION_DURATION_MS
        freshStyle = false

        if (wantedResources != appliedResources) {
            restore(style)
            appliedResources = wantedResources
            for (asset in wantedResources) {
                val diff = loadDiff(context, asset)
                applyDiff(diff, transitionMs, style)
            }
            applyDrive3dLayerVisibility(threeD, style)
        }

        // В стандартном режиме поездки днём асфальт становится тёмным — линия и пробки
        // берут ночную палитру; в 3D днём асфальт светло-серый — линия остаётся дневной без glow.
        val routeDaylight = when {
            threeD -> daylight
            active -> false
            else -> daylight
        }
        val glowOpacity = when {
            threeD -> 0f
            routeDaylight -> EngineModernStyle.RoutePalette.GLOW_OPACITY_DAY
            else -> EngineModernStyle.RoutePalette.GLOW_OPACITY_NIGHT
        }
        val paintKey = Triple(routeDaylight, glowOpacity, threeD)
        if (lastRoutePaintKey != paintKey) {
            lastRoutePaintKey = paintKey
            paintRouteAndTraffic(style, routeDaylight, glowOpacity)
            onRoutePaletteChanged?.invoke(routeDaylight)
        }
    }

    /** Возвращает все изменённые свойства слоёв, видимость и свет к исходному состоянию стиля. */
    fun restore(style: Style) {
        for (i in savedOriginals.lastIndex downTo 0) {
            val saved = savedOriginals[i]
            val layer = style.getLayer(saved.layerId) ?: continue
            restoreProperty(layer, saved.property, saved.value)
        }
        savedOriginals.clear()

        if (hiddenInDrive3d.isNotEmpty()) {
            for (id in hiddenInDrive3d) {
                style.getLayer(id)?.setProperties(PropertyFactory.visibility(Property.VISIBLE))
            }
            hiddenInDrive3d.clear()
        }

        val light = style.light
        if (light != null && (originalLightIntensity != null || originalLightPosition != null)) {
            originalLightIntensity?.let { light.intensity = it }
            originalLightPosition?.let { light.position = it }
            originalLightIntensity = null
            originalLightPosition = null
        }

        appliedResources = emptyList()
    }

    private fun applyDiff(diff: ParsedDiff, transitionMs: Long, style: Style) {
        val transition = TransitionOptions(transitionMs, 0L)
        for (item in diff.overrides) {
            val layer = style.getLayer(item.layerId) ?: continue
            applyLayerOverride(layer, item.property, item.rawValue, transition)
        }

        val light = style.light
        if (light != null && (diff.lightIntensity != null || diff.lightPosition != null)) {
            diff.lightIntensity?.let { intensity ->
                if (originalLightIntensity == null) originalLightIntensity = light.intensity
                light.intensityTransition = transition
                light.intensity = intensity
            }
            diff.lightPosition?.let { (r, a, p) ->
                if (originalLightPosition == null) originalLightPosition = light.position
                light.positionTransition = transition
                light.position = Position.fromPosition(r, a, p)
            }
        }
    }

    private fun applyLayerOverride(
        layer: Layer,
        property: String,
        rawValue: Any,
        transition: TransitionOptions,
    ) {
        when (layer) {
            is BackgroundLayer -> {
                if (property == "background-color") {
                    saveOriginal(layer.id, property, layer.backgroundColor)
                    layer.backgroundColorTransition = transition
                    val pv = colorProperty(
                        rawValue,
                        { PropertyFactory.backgroundColor(it) },
                        { PropertyFactory.backgroundColor(it) },
                    )
                    if (pv != null) layer.setProperties(pv)
                }
            }
            is FillLayer -> {
                when (property) {
                    "fill-color" -> {
                        saveOriginal(layer.id, property, layer.fillColor)
                        layer.fillColorTransition = transition
                        val pv = colorProperty(
                            rawValue,
                            { PropertyFactory.fillColor(it) },
                            { PropertyFactory.fillColor(it) },
                        )
                        if (pv != null) layer.setProperties(pv)
                    }
                    "fill-outline-color" -> {
                        saveOriginal(layer.id, property, layer.fillOutlineColor)
                        layer.fillOutlineColorTransition = transition
                        val pv = colorProperty(
                            rawValue,
                            { PropertyFactory.fillOutlineColor(it) },
                            { PropertyFactory.fillOutlineColor(it) },
                        )
                        if (pv != null) layer.setProperties(pv)
                    }
                    "fill-opacity" -> {
                        saveOriginal(layer.id, property, layer.fillOpacity)
                        layer.fillOpacityTransition = transition
                        val pv = floatProperty(
                            rawValue,
                            { PropertyFactory.fillOpacity(it) },
                            { PropertyFactory.fillOpacity(it) },
                        )
                        if (pv != null) layer.setProperties(pv)
                    }
                }
            }
            is FillExtrusionLayer -> {
                when (property) {
                    "fill-extrusion-color" -> {
                        saveOriginal(layer.id, property, layer.fillExtrusionColor)
                        layer.fillExtrusionColorTransition = transition
                        val pv = colorProperty(
                            rawValue,
                            { PropertyFactory.fillExtrusionColor(it) },
                            { PropertyFactory.fillExtrusionColor(it) },
                        )
                        if (pv != null) layer.setProperties(pv)
                    }
                    "fill-extrusion-height" -> {
                        saveOriginal(layer.id, property, layer.fillExtrusionHeight)
                        layer.fillExtrusionHeightTransition = transition
                        val pv = floatProperty(
                            rawValue,
                            { PropertyFactory.fillExtrusionHeight(it) },
                            { PropertyFactory.fillExtrusionHeight(it) },
                        )
                        if (pv != null) layer.setProperties(pv)
                    }
                    "fill-extrusion-opacity" -> {
                        saveOriginal(layer.id, property, layer.fillExtrusionOpacity)
                        layer.fillExtrusionOpacityTransition = transition
                        val pv = floatProperty(
                            rawValue,
                            { PropertyFactory.fillExtrusionOpacity(it) },
                            { PropertyFactory.fillExtrusionOpacity(it) },
                        )
                        if (pv != null) layer.setProperties(pv)
                    }
                }
            }
            is LineLayer -> {
                when (property) {
                    "line-color" -> {
                        saveOriginal(layer.id, property, layer.lineColor)
                        layer.lineColorTransition = transition
                        val pv = colorProperty(
                            rawValue,
                            { PropertyFactory.lineColor(it) },
                            { PropertyFactory.lineColor(it) },
                        )
                        if (pv != null) layer.setProperties(pv)
                    }
                    "line-opacity" -> {
                        saveOriginal(layer.id, property, layer.lineOpacity)
                        layer.lineOpacityTransition = transition
                        val pv = floatProperty(
                            rawValue,
                            { PropertyFactory.lineOpacity(it) },
                            { PropertyFactory.lineOpacity(it) },
                        )
                        if (pv != null) layer.setProperties(pv)
                    }
                    "line-width" -> {
                        saveOriginal(layer.id, property, layer.lineWidth)
                        layer.lineWidthTransition = transition
                        val pv = floatProperty(
                            rawValue,
                            { PropertyFactory.lineWidth(it) },
                            { PropertyFactory.lineWidth(it) },
                        )
                        if (pv != null) layer.setProperties(pv)
                    }
                    "line-dasharray" -> {
                        saveOriginal(layer.id, property, layer.lineDasharray)
                        val pv = dashArrayProperty(rawValue)
                        if (pv != null) layer.setProperties(pv)
                    }
                }
            }
            is SymbolLayer -> {
                when (property) {
                    "text-color" -> {
                        saveOriginal(layer.id, property, layer.textColor)
                        layer.textColorTransition = transition
                        val pv = colorProperty(
                            rawValue,
                            { PropertyFactory.textColor(it) },
                            { PropertyFactory.textColor(it) },
                        )
                        if (pv != null) layer.setProperties(pv)
                    }
                    "text-halo-color" -> {
                        saveOriginal(layer.id, property, layer.textHaloColor)
                        layer.textHaloColorTransition = transition
                        val pv = colorProperty(
                            rawValue,
                            { PropertyFactory.textHaloColor(it) },
                            { PropertyFactory.textHaloColor(it) },
                        )
                        if (pv != null) layer.setProperties(pv)
                    }
                    "icon-color" -> {
                        saveOriginal(layer.id, property, layer.iconColor)
                        layer.iconColorTransition = transition
                        val pv = colorProperty(
                            rawValue,
                            { PropertyFactory.iconColor(it) },
                            { PropertyFactory.iconColor(it) },
                        )
                        if (pv != null) layer.setProperties(pv)
                    }
                    "icon-opacity" -> {
                        saveOriginal(layer.id, property, layer.iconOpacity)
                        layer.iconOpacityTransition = transition
                        val pv = floatProperty(
                            rawValue,
                            { PropertyFactory.iconOpacity(it) },
                            { PropertyFactory.iconOpacity(it) },
                        )
                        if (pv != null) layer.setProperties(pv)
                    }
                }
            }
            is CircleLayer -> {
                if (property == "circle-color") {
                    saveOriginal(layer.id, property, layer.circleColor)
                    layer.circleColorTransition = transition
                    val pv = colorProperty(
                        rawValue,
                        { PropertyFactory.circleColor(it) },
                        { PropertyFactory.circleColor(it) },
                    )
                    if (pv != null) layer.setProperties(pv)
                }
            }
        }
    }

    private fun saveOriginal(layerId: String, property: String, current: PropertyValue<*>) {
        if (!current.isNull) {
            savedOriginals.add(SavedProperty(layerId, property, current))
        }
    }

    private fun restoreProperty(layer: Layer, property: String, saved: PropertyValue<*>) {
        if (saved.isNull) return
        val expr = if (saved.isExpression) saved.expression else null
        val raw = if (saved.isValue) saved.value else null
        val restored: PropertyValue<*>? = when (property) {
            "background-color" -> expr?.let { PropertyFactory.backgroundColor(it) }
                ?: (raw as? String)?.let { PropertyFactory.backgroundColor(it) }
            "fill-color" -> expr?.let { PropertyFactory.fillColor(it) }
                ?: (raw as? String)?.let { PropertyFactory.fillColor(it) }
            "fill-outline-color" -> expr?.let { PropertyFactory.fillOutlineColor(it) }
                ?: (raw as? String)?.let { PropertyFactory.fillOutlineColor(it) }
            "fill-opacity" -> expr?.let { PropertyFactory.fillOpacity(it) }
                ?: (raw as? Number)?.let { PropertyFactory.fillOpacity(it.toFloat()) }
            "fill-extrusion-color" -> expr?.let { PropertyFactory.fillExtrusionColor(it) }
                ?: (raw as? String)?.let { PropertyFactory.fillExtrusionColor(it) }
            "fill-extrusion-height" -> expr?.let { PropertyFactory.fillExtrusionHeight(it) }
                ?: (raw as? Number)?.let { PropertyFactory.fillExtrusionHeight(it.toFloat()) }
            "fill-extrusion-opacity" -> expr?.let { PropertyFactory.fillExtrusionOpacity(it) }
                ?: (raw as? Number)?.let { PropertyFactory.fillExtrusionOpacity(it.toFloat()) }
            "line-color" -> expr?.let { PropertyFactory.lineColor(it) }
                ?: (raw as? String)?.let { PropertyFactory.lineColor(it) }
            "line-opacity" -> expr?.let { PropertyFactory.lineOpacity(it) }
                ?: (raw as? Number)?.let { PropertyFactory.lineOpacity(it.toFloat()) }
            "line-width" -> expr?.let { PropertyFactory.lineWidth(it) }
                ?: (raw as? Number)?.let { PropertyFactory.lineWidth(it.toFloat()) }
            "line-dasharray" -> expr?.let { PropertyFactory.lineDasharray(it) }
                ?: (raw as? Array<*>)?.mapNotNull { (it as? Number)?.toFloat() }?.toTypedArray()
                    ?.let { PropertyFactory.lineDasharray(it) }
            "text-color" -> expr?.let { PropertyFactory.textColor(it) }
                ?: (raw as? String)?.let { PropertyFactory.textColor(it) }
            "text-halo-color" -> expr?.let { PropertyFactory.textHaloColor(it) }
                ?: (raw as? String)?.let { PropertyFactory.textHaloColor(it) }
            "icon-color" -> expr?.let { PropertyFactory.iconColor(it) }
                ?: (raw as? String)?.let { PropertyFactory.iconColor(it) }
            "icon-opacity" -> expr?.let { PropertyFactory.iconOpacity(it) }
                ?: (raw as? Number)?.let { PropertyFactory.iconOpacity(it.toFloat()) }
            "circle-color" -> expr?.let { PropertyFactory.circleColor(it) }
                ?: (raw as? String)?.let { PropertyFactory.circleColor(it) }
            else -> null
        }
        if (restored != null) {
            layer.setProperties(restored)
        }
    }

    private fun applyDrive3dLayerVisibility(threeD: Boolean, style: Style) {
        if (!threeD) return
        for (layerId in DRIVE3D_HIDDEN_DECOR_LAYERS) {
            val layer = style.getLayer(layerId) ?: continue
            layer.setProperties(PropertyFactory.visibility(Property.NONE))
            hiddenInDrive3d.add(layerId)
        }
    }

    private fun paintRouteAndTraffic(style: Style, routeDaylight: Boolean, glowOpacity: Float) {
        val body = if (routeDaylight) EngineModernStyle.RoutePalette.BODY_DAY else EngineModernStyle.RoutePalette.BODY_NIGHT
        val casing = if (routeDaylight) EngineModernStyle.RoutePalette.CASING_DAY else EngineModernStyle.RoutePalette.CASING_NIGHT
        val traveled = if (routeDaylight) EngineModernStyle.RoutePalette.TRAVELED_DAY else EngineModernStyle.RoutePalette.TRAVELED_NIGHT
        val zoneRed = if (routeDaylight) EngineModernStyle.RoutePalette.ZONE_CAMERA_DAY else EngineModernStyle.RoutePalette.ZONE_CAMERA_NIGHT

        style.getLayerAs<LineLayer>(MapIds.LAYER_ROUTE_PASSED)?.setProperties(PropertyFactory.lineColor(traveled))
        style.getLayerAs<LineLayer>(MapIds.LAYER_ROUTE_REMAIN_CASE)?.setProperties(PropertyFactory.lineColor(casing))
        style.getLayerAs<LineLayer>(MapIds.LAYER_ROUTE_REMAIN_LINE)?.setProperties(PropertyFactory.lineColor(body))
        style.getLayerAs<LineLayer>(MapIds.LAYER_ROUTE_REMAIN_GLOW)?.setProperties(
            PropertyFactory.lineColor(body),
            PropertyFactory.lineOpacity(glowOpacity),
        )
        style.getLayerAs<LineLayer>(MapIds.LAYER_ROUTE_NEAR_GLOW)?.setProperties(
            PropertyFactory.lineColor(body),
            PropertyFactory.lineOpacity(glowOpacity),
        )
        style.getLayerAs<LineLayer>(MapIds.LAYER_ROUTE_NEAR_CASE)?.setProperties(
            PropertyFactory.lineColor(casing),
        )
        style.getLayerAs<LineLayer>(MapIds.LAYER_ROUTE_NEAR_LINE)?.setProperties(
            PropertyFactory.lineColor(body),
        )
        style.getLayerAs<LineLayer>(MapIds.LAYER_ROUTE_TRAFFIC)?.setProperties(
            PropertyFactory.lineColor(EngineModernStyle.routeTrafficColorExpr(routeDaylight)),
        )
        style.getLayerAs<LineLayer>(MapIds.LAYER_ROUTE_ZONE_OTHER)?.setProperties(
            PropertyFactory.lineColor(zoneRed),
        )
        style.getLayerAs<LineLayer>(MapIds.LAYER_ROUTE_ZONE_TARGET)?.setProperties(
            PropertyFactory.lineColor(zoneRed),
        )
        style.getLayerAs<LineLayer>(MapIds.LAYER_CAMERA_ZONE_LINE)?.setProperties(
            PropertyFactory.lineColor(zoneRed),
        )
        style.getLayerAs<LineLayer>(MapIds.LAYER_MANEUVER_CASE)?.setProperties(
            PropertyFactory.lineColor(casing),
        )
        style.getLayerAs<LineLayer>(MapIds.LAYER_TRAFFIC_LIVE_LINE)?.setProperties(
            PropertyFactory.lineColor(EngineModernStyle.trafficColorExpr(routeDaylight, isUsual = false)),
        )
        style.getLayerAs<LineLayer>(MapIds.LAYER_TRAFFIC_USUAL_LINE)?.setProperties(
            PropertyFactory.lineColor(EngineModernStyle.trafficColorExpr(routeDaylight, isUsual = true)),
        )
    }

    private fun colorProperty(
        rawValue: Any,
        fromString: (String) -> PropertyValue<*>,
        fromExpr: (Expression) -> PropertyValue<*>,
    ): PropertyValue<*>? = when (rawValue) {
        is String -> fromString(rawValue)
        is JSONArray -> runCatching { Expression.raw(rawValue.toString()) }.getOrNull()?.let(fromExpr)
        else -> null
    }

    private fun floatProperty(
        rawValue: Any,
        fromFloat: (Float) -> PropertyValue<*>,
        fromExpr: (Expression) -> PropertyValue<*>,
    ): PropertyValue<*>? = when (rawValue) {
        is Number -> fromFloat(rawValue.toFloat())
        is JSONArray -> runCatching { Expression.raw(rawValue.toString()) }.getOrNull()?.let(fromExpr)
        else -> null
    }

    private fun dashArrayProperty(rawValue: Any): PropertyValue<*>? {
        val arr = rawValue as? JSONArray ?: return null
        if (arr.length() == 0) return null
        val allNumbers = (0 until arr.length()).all { arr.opt(it) is Number }
        return if (allNumbers) {
            val floats = Array(arr.length()) { idx -> (arr.opt(idx) as Number).toFloat() }
            PropertyFactory.lineDasharray(floats)
        } else {
            runCatching { Expression.raw(arr.toString()) }.getOrNull()?.let { PropertyFactory.lineDasharray(it) }
        }
    }

    companion object {
        private const val TAG = "EngineDriveAsphalt"
        private const val TRANSITION_DURATION_MS = 600L

        const val ASSET_DRIVE_LIGHT = "MapStyle/map_drive_light.json"
        const val ASSET_DRIVE_DARK = "MapStyle/map_drive_dark.json"
        const val ASSET_DRIVE3D_LIGHT = "MapStyle/map_drive3d_light.json"
        const val ASSET_DRIVE3D_DARK = "MapStyle/map_drive3d_dark.json"
        const val ASSET_CAR_LIGHT = "MapStyle/map_car_light.json"
        const val ASSET_CAR_DARK = "MapStyle/map_car_dark.json"
        const val ASSET_CAR_LANES = "MapStyle/map_car_lanes.json"

        private val DRIVE3D_HIDDEN_DECOR_LAYERS = listOf(
            "radar-roads-gutter",
            "radar-asphalt-grain",
            "radar-trunk-glow",
            "radar-island-hatch",
            "railway-transit-hatching",
            "railway-service-hatching",
            "railway-hatching",
            "radar-oneway",
            "trees",
            "radar-tree-shadow",
            "radar-tree",
            "radar-tree-light",
            "radar-tree-3d",
            "radar-barrier-3d",
        )

        private val diffCache = ConcurrentHashMap<String, ParsedDiff>()

        /** Возвращает список JSON-ассетов разницы для указанной конфигурации вождения. */
        fun wantedAssets(
            active: Boolean,
            isDark: Boolean,
            drive3d: Boolean = false,
            carMode: Boolean = false,
        ): List<String> {
            val daylight = !isDark
            val threeD = active && drive3d
            return when {
                !active -> emptyList()
                threeD -> buildList {
                    add(if (daylight) ASSET_DRIVE3D_LIGHT else ASSET_DRIVE3D_DARK)
                    if (carMode) add(ASSET_CAR_LANES)
                }
                carMode -> listOf(if (daylight) ASSET_CAR_LIGHT else ASSET_CAR_DARK)
                else -> listOf(if (daylight) ASSET_DRIVE_LIGHT else ASSET_DRIVE_DARK)
            }
        }

        /** Проверяет, находятся ли все нужные JSON-разницы уже в потокобезопасном кэше. */
        fun areDiffsCached(
            active: Boolean,
            isDark: Boolean,
            drive3d: Boolean = false,
            carMode: Boolean = false,
        ): Boolean = wantedAssets(active, isDark, drive3d, carMode).all { diffCache.containsKey(it) }

        /** Прогревает кэш JSON-разниц для конкретной конфигурации (вызывать на `Dispatchers.IO`). */
        fun preloadForConfig(
            context: Context,
            active: Boolean,
            isDark: Boolean,
            drive3d: Boolean = false,
            carMode: Boolean = false,
        ) {
            for (asset in wantedAssets(active, isDark, drive3d, carMode)) {
                loadDiff(context, asset)
            }
        }

        /** Прогревает кэш JSON-разниц для темы карты (вызывать на `Dispatchers.IO` при загрузке стиля). */
        fun preloadForTheme(
            context: Context,
            isDark: Boolean,
            carMode: Boolean = false,
        ) {
            val daylight = !isDark
            loadDiff(context, if (daylight) ASSET_DRIVE_LIGHT else ASSET_DRIVE_DARK)
            loadDiff(context, if (daylight) ASSET_DRIVE3D_LIGHT else ASSET_DRIVE3D_DARK)
            if (carMode) {
                loadDiff(context, if (daylight) ASSET_CAR_LIGHT else ASSET_CAR_DARK)
                loadDiff(context, ASSET_CAR_LANES)
            }
        }

        private fun loadDiff(context: Context, assetPath: String): ParsedDiff {
            diffCache[assetPath]?.let { return it }
            val parsed = try {
                val raw = context.applicationContext.assets.open(assetPath).bufferedReader(Charsets.UTF_8).use {
                    it.readText()
                }
                parseDiffJson(raw)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to read drive diff asset $assetPath", e)
                ParsedDiff(emptyList())
            }
            return diffCache.putIfAbsent(assetPath, parsed) ?: parsed
        }

        private fun parseDiffJson(rawJson: String): ParsedDiff {
            val root = JSONObject(rawJson)
            val overrides = ArrayList<PropertyOverride>()
            val layers = root.optJSONObject("layers")
            if (layers != null) {
                val layerKeys = layers.keys()
                while (layerKeys.hasNext()) {
                    val layerId = layerKeys.next()
                    val props = layers.optJSONObject(layerId) ?: continue
                    val propKeys = props.keys()
                    while (propKeys.hasNext()) {
                        val prop = propKeys.next()
                        val value = props.opt(prop) ?: continue
                        overrides.add(PropertyOverride(layerId, prop, value))
                    }
                }
            }

            var lightIntensity: Float? = null
            var lightPosition: Triple<Float, Float, Float>? = null
            val lightObj = root.optJSONObject("light")
            if (lightObj != null) {
                if (lightObj.has("intensity")) {
                    lightIntensity = lightObj.optDouble("intensity").toFloat()
                }
                val posArr = lightObj.optJSONArray("position")
                if (posArr != null && posArr.length() == 3) {
                    lightPosition = Triple(
                        posArr.optDouble(0).toFloat(),
                        posArr.optDouble(1).toFloat(),
                        posArr.optDouble(2).toFloat(),
                    )
                }
            }
            return ParsedDiff(overrides, lightIntensity, lightPosition)
        }
    }
}
