package uz.radarmap.map

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.all
import org.maplibre.android.style.expressions.Expression.coalesce
import org.maplibre.android.style.expressions.Expression.concat
import org.maplibre.android.style.expressions.Expression.eq
import org.maplibre.android.style.expressions.Expression.geometryType
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.gt
import org.maplibre.android.style.expressions.Expression.gte
import org.maplibre.android.style.expressions.Expression.has
import org.maplibre.android.style.expressions.Expression.interpolate
import org.maplibre.android.style.expressions.Expression.linear
import org.maplibre.android.style.expressions.Expression.literal
import org.maplibre.android.style.expressions.Expression.match
import org.maplibre.android.style.expressions.Expression.neq
import org.maplibre.android.style.expressions.Expression.not
import org.maplibre.android.style.expressions.Expression.step
import org.maplibre.android.style.expressions.Expression.stop
import org.maplibre.android.style.expressions.Expression.switchCase
import org.maplibre.android.style.expressions.Expression.zoom
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.FeatureCollection
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.RouteCut
import uz.radarmap.domain.TileRelease
import java.io.File
import java.io.FileOutputStream

/** Единые идентификаторы всех живых источников и слоёв MapLibre RadarMap. */
object MapIds {
    // --- Живые GeoJSON-источники ---
    const val SRC_TRAFFIC_USUAL = "traffic-usual-src"
    const val SRC_TRAFFIC_LIVE = "traffic-live-src"
    const val SRC_CAMERA_ZONE = "camera-zone-src"
    const val SRC_TRIPOD_ZONE = "tripod-zone-src"
    const val SRC_ROUTE_PASSED = "route-passed-src"
    const val SRC_ROUTE_ALT = "route-alt-src"
    const val SRC_ROUTE_REMAIN = "route-remain-src"
    const val SRC_ROUTE_NEAR = "route-near-src"
    const val SRC_ROUTE_TRAFFIC = "route-traffic-src"
    const val SRC_ROUTE_CAMERA_ZONES = "route-camera-zones-src"
    const val SRC_ROUTE_ARROWS = "route-arrows-src"
    const val SRC_MANEUVER_ARROW = "maneuver-arrow-src"
    const val SRC_CAMERAS = "cameras-src"
    const val SRC_CAMERAS_CLUSTER = "radarmap-cameras-cluster"
    const val SRC_CNG = "cng-src"
    const val SRC_POI = "poi-src"
    const val SRC_DESTINATION = "destination-src"
    const val SRC_PARKED_CAR = "parked-car-src"
    const val SRC_USER_PUCK = "user-puck-src"

    // --- Слои трафика ---
    const val LAYER_TRAFFIC_USUAL_CASE = "traffic-usual-case"
    const val LAYER_TRAFFIC_USUAL_LINE = "traffic-usual-line"
    const val LAYER_TRAFFIC_LIVE_CASE = "traffic-live-case"
    const val LAYER_TRAFFIC_LIVE_LINE = "traffic-live-line"

    // --- Слои зон камер и треног ---
    const val LAYER_CAMERA_ZONE_FILL = "camera-zone-fill"
    const val LAYER_CAMERA_ZONE_LINE = "camera-zone-line"
    const val LAYER_TRIPOD_ZONE_FILL = "tripod-zone-fill"
    const val LAYER_TRIPOD_ZONE_LINE = "tripod-zone-line"

    // --- Слои маршрута ---
    const val LAYER_ROUTE_PASSED = "route-passed-line"
    const val LAYER_ROUTE_ALT_CASE = "route-alt-case"
    const val LAYER_ROUTE_ALT_LINE = "route-alt-line"
    const val LAYER_ROUTE_REMAIN_GLOW = "route-remain-glow"
    const val LAYER_ROUTE_REMAIN_CASE = "route-remain-case"
    const val LAYER_ROUTE_REMAIN_LINE = "route-remain-line"
    const val LAYER_ROUTE_NEAR_GLOW = "route-near-glow"
    const val LAYER_ROUTE_NEAR_CASE = "route-near-case"
    const val LAYER_ROUTE_NEAR_LINE = "route-near-line"
    const val LAYER_ROUTE_TRAFFIC = "route-traffic-line"
    const val LAYER_ROUTE_ZONE_OTHER = "route-zone-other"
    const val LAYER_ROUTE_ZONE_TARGET = "route-zone-target"
    const val LAYER_ROUTE_ARROWS = "route-arrows-symbol"
    const val LAYER_MANEUVER_CASE = "maneuver-arrow-case"
    const val LAYER_MANEUVER_BODY = "maneuver-arrow-body"
    const val LAYER_MANEUVER_HEAD_CASE = "maneuver-arrow-head-case"
    const val LAYER_MANEUVER_HEAD = "maneuver-arrow-head"

    // --- Слои маркеров (над подписями карты) ---
    const val LAYER_CNG = "cng-symbols"
    const val LAYER_POI = "poi-symbols"
    const val LAYER_CAMERA_HALO = "camera-halo"
    const val LAYER_CAMERA_HALO_PIN = "camera-halo-pin"
    const val LAYER_CAMERA_CLUSTERS = "radarmap-camera-clusters"
    const val LAYER_CAMERA_CLUSTER_COUNT = "radarmap-camera-cluster-count"
    const val LAYER_CAMERA_UNCLUSTERED_DOTS = "radarmap-camera-unclustered-dots"
    const val LAYER_CAMERA_DOTS = "camera-dots"
    const val LAYER_CAMERA_BADGES_CALM = "camera-badges-calm"
    const val LAYER_CAMERA_ICONS = "camera-icons"
    const val LAYER_CAMERA_BADGES = "camera-badges"
    const val LAYER_CAMERA_LIMIT_LABEL = "radarmap-camera-limit-label"
    const val LAYER_DESTINATION = "destination-symbol"
    const val LAYER_PARKED_CAR = "parked-car-symbol"
    const val LAYER_USER_HALO = "user-accuracy-halo"
    const val LAYER_USER_PUCK = "user-puck-symbol"

    // --- Пороги масштабов камер (кластеры < 13.5, точки 13.5..14.5, полные иконки >= 14.5) ---
    const val CAMERA_CLUSTER_SEAM_ZOOM = 13.5f

    // --- Якорные слои базового стиля OMT ---
    const val BASE_BUILDING_3D = "building-3d"
    const val BASE_BUILDING_FLAT = "building-flat"
}

/**
 * Сборщик JSON-стиля MapLibre и инсталлятор живых источников/слоёв RadarMap
 * (зеркало `EngineModernStyle.swift` и `EngineMapStyle.swift`).
 */
object EngineModernStyle {
    private const val TAG = "EngineModernStyle"
    private const val STYLE_LIGHT_ASSET = "MapStyle/map_style_light.json"
    private const val STYLE_DARK_ASSET = "MapStyle/map_style_dark.json"
    private const val SEED_ASSET_PATH = "MapSeed/omt_seed.pmtiles"
    private const val SEED_TARGET_DIR = "map_seed"
    private const val SEED_TARGET_NAME = "omt_seed.pmtiles"
    private const val SEED_SOURCE_ID = "seed"
    private const val SEED_MAX_ZOOM = 16.5
    private const val MAX_STYLE_CACHE = 8

    private val seedLock = Any()
    private val styleCacheLock = Any()
    private val styleCache = object : LinkedHashMap<String, String>(12, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MAX_STYLE_CACHE
    }

    private val seedGroundIds = setOf(
        "landcover-wood",
        "landcover-grass",
        "landcover-grass-park",
        "water",
        "waterway-river",
        "waterway-stream-canal",
    )

    private val seedRoadIds = setOf(
        "highway-motorway",
        "highway-trunk",
        "highway-primary",
        "highway-secondary-tertiary",
        "highway-minor",
    )

    // --- Палитра маршрута и трафика (единый источник, зеркало RouteColors / TrafficPalette) ---
    internal object RoutePalette {
        const val BODY_DAY = "#0B62D0"
        const val BODY_NIGHT = "#709DFF"
        const val CASING_DAY = "#0A3F8F"
        const val CASING_NIGHT = "#0E1A33"
        const val TRAVELED_DAY = "#9AA6B8"
        const val TRAVELED_NIGHT = "#7A869C"
        const val ALT_BODY_DAY = "#93B4EA"
        const val ALT_BODY_NIGHT = "#98ACD2"
        const val ALT_CASING_DAY = "#46679F"
        const val ALT_CASING_NIGHT = "#0E1A33"
        const val GLOW_OPACITY_DAY = 0.28f
        const val GLOW_OPACITY_NIGHT = 0.55f
        const val GLOW_BLUR = 9.0f

        // Трафик «Сигнал»
        const val TRAFFIC_FREE_DAY = "#7BAC89"
        const val TRAFFIC_FREE_NIGHT = "#8ED3A0"
        const val TRAFFIC_SLOW_DAY = "#BB731E"
        const val TRAFFIC_SLOW_NIGHT = "#FCBE62"
        const val TRAFFIC_JAM_DAY = "#993357"
        const val TRAFFIC_JAM_NIGHT = "#D86691"
        const val TRAFFIC_STAND_DAY = "#562353"
        const val TRAFFIC_STAND_NIGHT = "#B06AAD"
        const val TRAFFIC_USUAL_FREE_DAY = "#B6D1BE"
        const val TRAFFIC_USUAL_FREE_NIGHT = "#648C73"
        const val TRAFFIC_USUAL_SLOW_DAY = "#DAB283"
        const val TRAFFIC_USUAL_SLOW_NIGHT = "#A08051"
        const val TRAFFIC_USUAL_JAM_DAY = "#C78FA3"
        const val TRAFFIC_USUAL_JAM_NIGHT = "#8C4F6A"
        const val TRAFFIC_USUAL_STAND_DAY = "#A286A0"
        const val TRAFFIC_USUAL_STAND_NIGHT = "#765279"
        const val TRAFFIC_CASING_DAY = "#1A1D24"
        const val TRAFFIC_CASING_NIGHT = "#0B0D12"

        const val ZONE_CAMERA_DAY = "#D93025"
        const val ZONE_CAMERA_NIGHT = "#FF5A4E"
        const val ZONE_TRIPOD = "#FFB020"
    }

    /**
     * Однократно распаковывает `assets/MapSeed/omt_seed.pmtiles` во внутреннее хранилище
     * (`filesDir/map_seed/omt_seed.pmtiles`), чтобы MapLibre читал `pmtiles://file://...`.
     */
    fun ensureSeedPmtilesExtracted(context: Context): File {
        val dir = File(context.applicationContext.filesDir, SEED_TARGET_DIR)
        val target = File(dir, SEED_TARGET_NAME)
        if (target.isFile && target.length() > 0L) return target

        synchronized(seedLock) {
            if (target.isFile && target.length() > 0L) return target
            if (!dir.exists()) dir.mkdirs()
            val tmp = File(dir, "$SEED_TARGET_NAME.tmp")
            context.applicationContext.assets.open(SEED_ASSET_PATH).use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                    }
                    output.fd.sync()
                }
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            return target
        }
    }

    /**
     * Собирает готовый JSON-стиль MapLibre из вшитого шаблона `map_style_light.json` / `map_style_dark.json`.
     *
     * - Заменяет `{{BASE}}` на [baseUrl].
     * - Локализует подписи (`"name:ru"` -> `"name:uz"` / `"name:latin"`).
     * - При наличии проверенного [release] (и `!useSeedOnly`) подключает подписанные тайлы `/v/<N>/...`
     *   и подкладывает локальный `omt_seed.pmtiles` на слой под сетевую основу.
     * - В оффлайне / без релиза переключает `openmaptiles` целиком на `pmtiles://file://...`
     *   и удаляет недоступный сетевой источник `radar`, чтобы карта мгновенно рисовалась без ошибок.
     */
    fun buildStyleJson(
        context: Context,
        isDark: Boolean,
        labelLanguage: String = "ru",
        baseUrl: String = AppConfig.SYNC_BASE_URL,
        release: TileRelease? = null,
        useSeedOnly: Boolean = false,
        offlineOmtFile: File? = null,
        offlineMvtFile: File? = null,
        showHouses: Boolean = true,
        showBuildings3d: Boolean = true,
        showPlaces: Boolean = true,
        driving: Boolean = false,
        isOffline: Boolean = false,
    ): String {
        val normalizedLang = normalizeLanguage(labelLanguage)
        val rootUrl = TileRelease.trimSlash(baseUrl)
        val cacheKey = buildString {
            append(isDark).append('|')
            append(normalizedLang).append('|')
            append(rootUrl).append('|')
            append(release?.version ?: -1).append('|')
            append(useSeedOnly).append('|')
            append(offlineOmtFile?.absolutePath ?: "-").append('|')
            append(offlineMvtFile?.absolutePath ?: "-").append('|')
            append(showHouses).append('|')
            append(showBuildings3d).append('|')
            append(showPlaces).append('|')
            append(driving).append('|')
            append(isOffline)
        }
        synchronized(styleCacheLock) {
            styleCache[cacheKey]?.let { return it }
        }

        val assetPath = if (isDark) STYLE_DARK_ASSET else STYLE_LIGHT_ASSET
        var raw = context.applicationContext.assets.open(assetPath).bufferedReader(Charsets.UTF_8).use {
            it.readText()
        }
        raw = raw.replace("{{BASE}}", rootUrl)
        if (normalizedLang != "ru") {
            raw = raw.replace("\"name:ru\"", "\"name:$normalizedLang\"")
        }

        val styleObj = JSONObject(raw)
        styleObj.remove("center")
        styleObj.remove("zoom")
        styleObj.remove("bearing")
        styleObj.remove("pitch")
        if (isOffline) {
            // В явном оффлайне снимаем удалённый sprite, чтобы MapLibre не блокировал onStyleLoaded
            // при холодном кэше (все ключевые иконки регистрируются в EngineRuntimeIcons.registerAll).
            // Поле glyphs оставляем: оно обязательно для text-field и позволяет читать кэш шрифтов.
            styleObj.remove("sprite")
        }

        val seedFile = try {
            ensureSeedPmtilesExtracted(context)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to extract omt_seed.pmtiles", e)
            null
        }

        val sources = styleObj.optJSONObject("sources") ?: JSONObject().also { styleObj.put("sources", it) }
        val omtTemplate = release?.tilesTemplate(rootUrl, "omt")
        val mvtTemplate = release?.tilesTemplate(rootUrl, "mvt")
        val demTemplate = release?.tilesTemplate(rootUrl, "dem")
        var removeRadarSource = false
        var removeReliefSource = false
        var attachSeedUnderlay = false

        when {
            offlineOmtFile != null -> {
                sources.optJSONObject("openmaptiles")?.apply {
                    remove("tiles")
                    remove("minzoom")
                    remove("maxzoom")
                    put("url", pmtilesUri(offlineOmtFile))
                }
                if (offlineMvtFile != null) {
                    sources.optJSONObject("radar")?.apply {
                        remove("tiles")
                        remove("minzoom")
                        remove("maxzoom")
                        put("url", pmtilesUri(offlineMvtFile))
                    }
                } else {
                    sources.remove("radar")
                    removeRadarSource = true
                }
                sources.remove("relief")
                removeReliefSource = true
            }
            !useSeedOnly && omtTemplate != null -> {
                sources.optJSONObject("openmaptiles")?.put("tiles", JSONArray().put(omtTemplate))
                if (mvtTemplate != null) {
                    sources.optJSONObject("radar")?.put("tiles", JSONArray().put(mvtTemplate))
                } else {
                    sources.remove("radar")
                    removeRadarSource = true
                }
                if (demTemplate != null) {
                    sources.optJSONObject("relief")?.put("tiles", JSONArray().put(demTemplate))
                } else {
                    sources.remove("relief")
                    removeReliefSource = true
                }
                if (seedFile != null) {
                    sources.put(
                        SEED_SOURCE_ID,
                        JSONObject().apply {
                            put("type", "vector")
                            put("url", pmtilesUri(seedFile))
                        },
                    )
                    attachSeedUnderlay = true
                }
            }
            else -> {
                // Оффлайн или релиз тайлов ещё не проверен — рисуем из вшитого omt_seed.pmtiles.
                if (seedFile != null) {
                    sources.optJSONObject("openmaptiles")?.apply {
                        remove("tiles")
                        remove("minzoom")
                        remove("maxzoom")
                        put("url", pmtilesUri(seedFile))
                    }
                }
                sources.remove("radar")
                removeRadarSource = true
                sources.remove("relief")
                removeReliefSource = true
            }
        }

        val rawLayers = styleObj.optJSONArray("layers") ?: JSONArray()
        val filteredLayers = ArrayList<JSONObject>(rawLayers.length() + 20)
        val roadCasingColors = HashMap<String, Any>()

        for (i in 0 until rawLayers.length()) {
            val layer = rawLayers.optJSONObject(i) ?: continue
            val id = layer.optString("id")
            val src = layer.optString("source")
            val sourceLayer = layer.optString("source-layer")

            if (removeRadarSource && src == "radar") continue
            if (removeReliefSource && src == "relief") continue
            if (!showHouses && (sourceLayer == "building" || sourceLayer == "houses")) continue
            if (!showBuildings3d && id == MapIds.BASE_BUILDING_3D) continue
            if (!showPlaces && id.startsWith("poi-level")) continue
            if (driving && isHiddenWhileDriving(id)) continue

            // Запоминаем цвет каймы для дневного seed-слоя дорог
            if (id.endsWith("-casing")) {
                layer.optJSONObject("paint")?.opt("line-color")?.let { color ->
                    roadCasingColors[id.removeSuffix("-casing")] = color
                }
            }

            rewriteOwnIcons(layer, isDark)
            bumpPoiLevelMinZoom(layer)
            filteredLayers.add(layer)
        }

        if (attachSeedUnderlay) {
            insertSeedLayers(filteredLayers, isDark, roadCasingColors)
        }

        val outLayers = JSONArray()
        for (l in filteredLayers) outLayers.put(l)
        styleObj.put("layers", outLayers)

        val json = styleObj.toString()
        synchronized(styleCacheLock) {
            styleCache[cacheKey] = json
        }
        return json
    }

    /**
     * Добавляет все живые GeoJSON-источники и слои RadarMap поверх загруженного [Style].
     *
     * Порядок стека:
     * 1. Базовая карта (дороги, здания)
     * 2. Зоны камер и треног -> пробки -> маршрут (passed, alt, remain, near с `lineMetrics=true`, traffic, arrows, maneuver)
     * 3. Подписи улиц и районов базового стиля
     * 4. Маркеры (CNG, POI, камеры с ореолом/точками/иконками, цель, припаркованное авто, курсор пользователя)
     */
    fun setupLiveSourcesAndLayers(
        style: Style,
        isDark: Boolean,
        showBuildings3d: Boolean = true,
    ) {
        val daylight = !isDark
        val emptyFc = FeatureCollection.fromFeatures(emptyList())

        fun ensureGeoJsonSource(id: String, options: GeoJsonOptions? = null) {
            if (style.getSource(id) != null) return
            val src = if (options != null) {
                GeoJsonSource(id, emptyFc, options)
            } else {
                GeoJsonSource(id, emptyFc)
            }
            style.addSource(src)
        }

        // 1. Живые GeoJSON-источники
        ensureGeoJsonSource(MapIds.SRC_TRAFFIC_USUAL)
        ensureGeoJsonSource(MapIds.SRC_TRAFFIC_LIVE)
        ensureGeoJsonSource(MapIds.SRC_CAMERA_ZONE)
        ensureGeoJsonSource(MapIds.SRC_TRIPOD_ZONE)
        ensureGeoJsonSource(MapIds.SRC_ROUTE_PASSED)
        ensureGeoJsonSource(MapIds.SRC_ROUTE_ALT)
        ensureGeoJsonSource(MapIds.SRC_ROUTE_REMAIN)
        ensureGeoJsonSource(MapIds.SRC_ROUTE_NEAR, GeoJsonOptions().withLineMetrics(true))
        ensureGeoJsonSource(MapIds.SRC_ROUTE_TRAFFIC)
        ensureGeoJsonSource(MapIds.SRC_ROUTE_CAMERA_ZONES)
        ensureGeoJsonSource(MapIds.SRC_ROUTE_ARROWS)
        ensureGeoJsonSource(MapIds.SRC_MANEUVER_ARROW)
        ensureGeoJsonSource(MapIds.SRC_CAMERAS)
        ensureGeoJsonSource(
            MapIds.SRC_CAMERAS_CLUSTER,
            GeoJsonOptions()
                .withCluster(true)
                .withClusterRadius(42)
                .withClusterMaxZoom(13),
        )
        ensureGeoJsonSource(MapIds.SRC_CNG)
        ensureGeoJsonSource(MapIds.SRC_POI)
        ensureGeoJsonSource(MapIds.SRC_DESTINATION)
        ensureGeoJsonSource(MapIds.SRC_PARKED_CAR)
        ensureGeoJsonSource(MapIds.SRC_USER_PUCK)

        // Видимость 3D-зданий и плоских контуров в уже загруженном стиле
        style.getLayer(MapIds.BASE_BUILDING_3D)?.setProperties(
            PropertyFactory.visibility(if (showBuildings3d) Property.VISIBLE else Property.NONE),
        )
        style.getLayer(MapIds.BASE_BUILDING_FLAT)?.setProperties(
            PropertyFactory.visibility(if (showBuildings3d) Property.NONE else Property.VISIBLE),
        )

        // Якорь: первый символьный слой подписей базовой карты (маршрут и пробки ложатся ПОД подписи)
        val labelAnchorId = findFirstBaseLabelLayerId(style)

        fun addBelowLabels(layer: Layer) {
            if (style.getLayer(layer.id) != null) return
            if (labelAnchorId != null) {
                style.addLayerBelow(layer, labelAnchorId)
            } else {
                style.addLayer(layer)
            }
        }

        fun addOnTop(layer: Layer) {
            if (style.getLayer(layer.id) != null) return
            style.addLayer(layer)
        }

        // 2. Зоны камер и треног (под маршрутом)
        val camZoneColor = if (daylight) RoutePalette.ZONE_CAMERA_DAY else RoutePalette.ZONE_CAMERA_NIGHT
        addBelowLabels(
            FillLayer(MapIds.LAYER_TRIPOD_ZONE_FILL, MapIds.SRC_TRIPOD_ZONE).apply {
                minZoom = 13f
                setProperties(
                    PropertyFactory.fillColor(RoutePalette.ZONE_TRIPOD),
                    PropertyFactory.fillOpacity(if (daylight) 0.14f else 0.18f),
                )
            },
        )
        addBelowLabels(
            LineLayer(MapIds.LAYER_TRIPOD_ZONE_LINE, MapIds.SRC_TRIPOD_ZONE).apply {
                minZoom = 13f
                setProperties(
                    PropertyFactory.lineColor(RoutePalette.ZONE_TRIPOD),
                    PropertyFactory.lineOpacity(0.55f),
                    PropertyFactory.lineWidth(1.5f),
                    PropertyFactory.lineDasharray(arrayOf(3f, 3f)),
                )
            },
        )
        addBelowLabels(
            FillLayer(MapIds.LAYER_CAMERA_ZONE_FILL, MapIds.SRC_CAMERA_ZONE).apply {
                minZoom = AppConfig.CAMERA_ZONE_MIN_ZOOM.toFloat()
                setProperties(
                    PropertyFactory.visibility(Property.NONE),
                    PropertyFactory.fillColor(camZoneColor),
                    PropertyFactory.fillOpacity(0f),
                )
            },
        )
        addBelowLabels(
            LineLayer(MapIds.LAYER_CAMERA_ZONE_LINE, MapIds.SRC_CAMERA_ZONE).apply {
                minZoom = AppConfig.CAMERA_ZONE_MIN_ZOOM.toFloat()
                setProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_BUTT),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(camZoneColor),
                    PropertyFactory.lineOpacity(0.9f),
                    PropertyFactory.lineDasharray(arrayOf(2.5f, 1.5f)),
                    PropertyFactory.lineWidth(
                        interpolate(linear(), zoom(), stop(15, 2.0f), stop(17, 3.0f), stop(20, 4.5f)),
                    ),
                )
            },
        )

        // 3. Пробки (обычные и живые) — под линией маршрута
        val trafficCasingColor = if (daylight) RoutePalette.TRAFFIC_CASING_DAY else RoutePalette.TRAFFIC_CASING_NIGHT
        val trafficCasingOpacity = if (daylight) 0.35f else 0.80f
        addBelowLabels(
            LineLayer(MapIds.LAYER_TRAFFIC_USUAL_CASE, MapIds.SRC_TRAFFIC_USUAL).apply {
                setProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(trafficCasingColor),
                    PropertyFactory.lineOpacity(trafficCasingOpacity * 0.4f),
                    PropertyFactory.lineWidth(trafficWidthExpr(extra = 1.0, scale = 0.7)),
                    PropertyFactory.lineOffset(trafficWidthExpr(extra = 0.0, scale = 0.75)),
                )
            },
        )
        addBelowLabels(
            LineLayer(MapIds.LAYER_TRAFFIC_USUAL_LINE, MapIds.SRC_TRAFFIC_USUAL).apply {
                setProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(trafficColorExpr(daylight = daylight, isUsual = true)),
                    PropertyFactory.lineWidth(trafficWidthExpr(extra = 0.0, scale = 0.7)),
                    PropertyFactory.lineOffset(trafficWidthExpr(extra = 0.0, scale = 0.75)),
                )
            },
        )
        addBelowLabels(
            LineLayer(MapIds.LAYER_TRAFFIC_LIVE_CASE, MapIds.SRC_TRAFFIC_LIVE).apply {
                setProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(trafficCasingColor),
                    PropertyFactory.lineOpacity(trafficCasingOpacity),
                    PropertyFactory.lineWidth(trafficWidthExpr(extra = 1.2, scale = 1.0)),
                    PropertyFactory.lineOffset(trafficWidthExpr(extra = 0.0, scale = 0.75)),
                )
            },
        )
        addBelowLabels(
            LineLayer(MapIds.LAYER_TRAFFIC_LIVE_LINE, MapIds.SRC_TRAFFIC_LIVE).apply {
                setProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(trafficColorExpr(daylight = daylight, isUsual = false)),
                    PropertyFactory.lineWidth(trafficWidthExpr(extra = 0.0, scale = 1.0)),
                    PropertyFactory.lineOffset(trafficWidthExpr(extra = 0.0, scale = 0.75)),
                )
            },
        )

        // 4. Альтернативные маршруты
        addBelowLabels(
            LineLayer(MapIds.LAYER_ROUTE_ALT_CASE, MapIds.SRC_ROUTE_ALT).apply {
                setProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(if (daylight) RoutePalette.ALT_CASING_DAY else RoutePalette.ALT_CASING_NIGHT),
                    PropertyFactory.lineWidth(routeWidthExpr(extra = 2.5, share = 0.85)),
                )
            },
        )
        addBelowLabels(
            LineLayer(MapIds.LAYER_ROUTE_ALT_LINE, MapIds.SRC_ROUTE_ALT).apply {
                setProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(if (daylight) RoutePalette.ALT_BODY_DAY else RoutePalette.ALT_BODY_NIGHT),
                    PropertyFactory.lineWidth(routeWidthExpr(extra = 0.0, share = 0.85)),
                )
            },
        )

        // 5. Активный маршрут: пройденное -> свечение -> кайма -> тело -> окно (near) -> пробки -> зоны камер -> стрелки
        val routeBodyColor = if (daylight) RoutePalette.BODY_DAY else RoutePalette.BODY_NIGHT
        val routeCasingColor = if (daylight) RoutePalette.CASING_DAY else RoutePalette.CASING_NIGHT
        val routeTraveledColor = if (daylight) RoutePalette.TRAVELED_DAY else RoutePalette.TRAVELED_NIGHT
        val glowOpacity = if (daylight) RoutePalette.GLOW_OPACITY_DAY else RoutePalette.GLOW_OPACITY_NIGHT

        addBelowLabels(
            LineLayer(MapIds.LAYER_ROUTE_PASSED, MapIds.SRC_ROUTE_PASSED).apply {
                setProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(routeTraveledColor),
                    PropertyFactory.lineWidth(routeWidthExpr(extra = 0.0)),
                    PropertyFactory.lineOpacity(0.85f),
                )
            },
        )
        addBelowLabels(
            LineLayer(MapIds.LAYER_ROUTE_REMAIN_GLOW, MapIds.SRC_ROUTE_REMAIN).apply {
                setProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(routeBodyColor),
                    PropertyFactory.lineWidth(routeWidthExpr(extra = 16.0)),
                    PropertyFactory.lineBlur(RoutePalette.GLOW_BLUR),
                    PropertyFactory.lineOpacity(glowOpacity),
                )
            },
        )
        addBelowLabels(
            LineLayer(MapIds.LAYER_ROUTE_NEAR_GLOW, MapIds.SRC_ROUTE_NEAR).apply {
                setProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(routeBodyColor),
                    PropertyFactory.lineWidth(routeWidthExpr(extra = 16.0)),
                    PropertyFactory.lineBlur(RoutePalette.GLOW_BLUR),
                    PropertyFactory.lineOpacity(glowOpacity),
                )
            },
        )
        addBelowLabels(
            LineLayer(MapIds.LAYER_ROUTE_REMAIN_CASE, MapIds.SRC_ROUTE_REMAIN).apply {
                setProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(routeCasingColor),
                    PropertyFactory.lineWidth(routeWidthExpr(extra = 3.0)),
                )
            },
        )
        addBelowLabels(
            LineLayer(MapIds.LAYER_ROUTE_NEAR_CASE, MapIds.SRC_ROUTE_NEAR).apply {
                setProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(routeCasingColor),
                    PropertyFactory.lineWidth(routeWidthExpr(extra = 3.0)),
                )
            },
        )
        addBelowLabels(
            LineLayer(MapIds.LAYER_ROUTE_REMAIN_LINE, MapIds.SRC_ROUTE_REMAIN).apply {
                setProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(routeBodyColor),
                    PropertyFactory.lineWidth(routeWidthExpr(extra = 0.0)),
                )
            },
        )
        addBelowLabels(
            LineLayer(MapIds.LAYER_ROUTE_NEAR_LINE, MapIds.SRC_ROUTE_NEAR).apply {
                setProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(routeBodyColor),
                    PropertyFactory.lineWidth(routeWidthExpr(extra = 0.0)),
                )
            },
        )
        addBelowLabels(
            LineLayer(MapIds.LAYER_ROUTE_TRAFFIC, MapIds.SRC_ROUTE_TRAFFIC).apply {
                setProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(routeTrafficColorExpr(daylight)),
                    PropertyFactory.lineWidth(routeWidthExpr(extra = 0.0)),
                )
            },
        )
        // Зоны замера камер на линии маршрута (feat/route-zone-1210): НАД телом/пробками маршрута, ПОД стрелками
        addBelowLabels(
            LineLayer(MapIds.LAYER_ROUTE_ZONE_OTHER, MapIds.SRC_ROUTE_CAMERA_ZONES).apply {
                minZoom = AppConfig.CAMERA_ZONE_MIN_ZOOM.toFloat()
                setFilter(eq(get("t"), literal(0)))
                setProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_BUTT),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(camZoneColor),
                    PropertyFactory.lineWidth(routeWidthExpr(extra = 0.0, share = 0.4)),
                    PropertyFactory.lineOpacity(1.0f),
                )
            },
        )
        addBelowLabels(
            LineLayer(MapIds.LAYER_ROUTE_ZONE_TARGET, MapIds.SRC_ROUTE_CAMERA_ZONES).apply {
                minZoom = AppConfig.CAMERA_ZONE_MIN_ZOOM.toFloat()
                setFilter(eq(get("t"), literal(1)))
                setProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_BUTT),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(camZoneColor),
                    PropertyFactory.lineWidth(routeWidthExpr(extra = 0.0, share = 0.6)),
                    PropertyFactory.lineOpacity(1.0f),
                )
            },
        )
        addBelowLabels(
            SymbolLayer(MapIds.LAYER_ROUTE_ARROWS, MapIds.SRC_ROUTE_ARROWS).apply {
                minZoom = 13f
                setFilter(gte(get("a"), 0))
                setProperties(
                    PropertyFactory.iconImage(EngineRuntimeIcons.ROUTE_ARROW),
                    PropertyFactory.iconRotate(get("b")),
                    PropertyFactory.iconSize(
                        interpolate(
                            linear(),
                            zoom(),
                            stop(13, 0.5f),
                            stop(15, 0.65f),
                            stop(17, 0.9f),
                            stop(19, 1.2f),
                            stop(20, 1.4f),
                        ),
                    ),
                    PropertyFactory.iconOpacity(routeArrowOpacityExpr()),
                    PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                    PropertyFactory.iconPadding(0f),
                )
            },
        )

        // Стрелка ближайшего манёвра на асфальте
        val lineOnlyFilter = eq(geometryType(), literal("LineString"))
        val pointOnlyFilter = eq(geometryType(), literal("Point"))
        addBelowLabels(
            LineLayer(MapIds.LAYER_MANEUVER_CASE, MapIds.SRC_MANEUVER_ARROW).apply {
                setFilter(lineOnlyFilter)
                setProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(routeCasingColor),
                    PropertyFactory.lineWidth(maneuverWidthExpr(extra = 3.0)),
                )
            },
        )
        addBelowLabels(
            LineLayer(MapIds.LAYER_MANEUVER_BODY, MapIds.SRC_MANEUVER_ARROW).apply {
                setFilter(lineOnlyFilter)
                setProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor("#FFFFFF"),
                    PropertyFactory.lineWidth(maneuverWidthExpr(extra = 0.0)),
                )
            },
        )
        addBelowLabels(
            SymbolLayer(MapIds.LAYER_MANEUVER_HEAD_CASE, MapIds.SRC_MANEUVER_ARROW).apply {
                setFilter(pointOnlyFilter)
                setProperties(
                    PropertyFactory.iconImage(EngineRuntimeIcons.MANEUVER_HEAD_CASING),
                    PropertyFactory.iconRotate(get("b")),
                    PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                    PropertyFactory.iconSize(maneuverHeadSizeExpr()),
                )
            },
        )
        addBelowLabels(
            SymbolLayer(MapIds.LAYER_MANEUVER_HEAD, MapIds.SRC_MANEUVER_ARROW).apply {
                setFilter(pointOnlyFilter)
                setProperties(
                    PropertyFactory.iconImage(EngineRuntimeIcons.MANEUVER_HEAD),
                    PropertyFactory.iconRotate(get("b")),
                    PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                    PropertyFactory.iconSize(maneuverHeadSizeExpr()),
                )
            },
        )

        // 6. Маркеры (НАД подписями улиц и зданий)
        addOnTop(
            SymbolLayer(MapIds.LAYER_CNG, MapIds.SRC_CNG).apply {
                minZoom = 11.5f
                setProperties(
                    PropertyFactory.iconImage(get("icon")),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(false),
                    PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
                    PropertyFactory.iconOpacity(
                        switchCase(eq(get("confirmed"), literal(true)), literal(1.0f), literal(0.65f)),
                    ),
                )
            },
        )
        addOnTop(
            SymbolLayer(MapIds.LAYER_POI, MapIds.SRC_POI).apply {
                minZoom = 12f
                setProperties(
                    PropertyFactory.iconImage(coalesce(get("icon"), literal(EngineRuntimeIcons.POI_DEFAULT))),
                    PropertyFactory.iconAllowOverlap(false),
                    PropertyFactory.iconIgnorePlacement(false),
                    PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
                )
            },
        )

        // Ореолы тревожной камеры: центрированный (ромб/треугольник/диск) и сдвинутый к голове булавки (anchor=bottom)
        val haloColor = "#D93025"
        val haloRadius = interpolate(linear(), zoom(), stop(17.0f, 26f), stop(18.5f, 30f))
        val anchorExpr = coalesce(get("anchor"), literal(Property.ICON_ANCHOR_CENTER))
        addOnTop(
            CircleLayer(MapIds.LAYER_CAMERA_HALO, MapIds.SRC_CAMERAS).apply {
                setFilter(
                    all(
                        eq(get("alert"), literal(true)),
                        neq(anchorExpr, literal(Property.ICON_ANCHOR_BOTTOM)),
                    ),
                )
                setProperties(
                    PropertyFactory.circleRadius(haloRadius),
                    PropertyFactory.circleColor(haloColor),
                    PropertyFactory.circleOpacity(0.30f),
                    PropertyFactory.circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_VIEWPORT),
                    PropertyFactory.circleTranslate(arrayOf(0f, 0f)),
                    PropertyFactory.circleTranslateAnchor(Property.CIRCLE_TRANSLATE_ANCHOR_VIEWPORT),
                )
            },
        )
        addOnTop(
            CircleLayer(MapIds.LAYER_CAMERA_HALO_PIN, MapIds.SRC_CAMERAS).apply {
                setFilter(
                    all(
                        eq(get("alert"), literal(true)),
                        eq(anchorExpr, literal(Property.ICON_ANCHOR_BOTTOM)),
                    ),
                )
                setProperties(
                    PropertyFactory.circleRadius(haloRadius),
                    PropertyFactory.circleColor(haloColor),
                    PropertyFactory.circleOpacity(0.30f),
                    PropertyFactory.circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_VIEWPORT),
                    PropertyFactory.circleTranslate(arrayOf(0f, -24f)),
                    PropertyFactory.circleTranslateAnchor(Property.CIRCLE_TRANSLATE_ANCHOR_VIEWPORT),
                )
            },
        )

        // Кластеры камер и одиночные точки на дальнем обзоре (< z13.5)
        addOnTop(
            CircleLayer(MapIds.LAYER_CAMERA_UNCLUSTERED_DOTS, MapIds.SRC_CAMERAS_CLUSTER).apply {
                maxZoom = MapIds.CAMERA_CLUSTER_SEAM_ZOOM
                setFilter(not(has("point_count")))
                setProperties(
                    PropertyFactory.circleRadius(
                        interpolate(linear(), zoom(), stop(8, 3.0f), stop(11, 4.5f), stop(13.5f, 5.5f)),
                    ),
                    PropertyFactory.circleColor(
                        coalesce(get("color"), literal("#D93025")),
                    ),
                    PropertyFactory.circleStrokeWidth(1.5f),
                    PropertyFactory.circleStrokeColor("#FFFFFF"),
                    PropertyFactory.circleOpacity(
                        switchCase(eq(get("dimmed"), literal(true)), literal(0.45f), literal(0.96f)),
                    ),
                    PropertyFactory.circleStrokeOpacity(
                        switchCase(eq(get("dimmed"), literal(true)), literal(0.45f), literal(1.0f)),
                    ),
                )
            },
        )
        addOnTop(
            CircleLayer(MapIds.LAYER_CAMERA_CLUSTERS, MapIds.SRC_CAMERAS_CLUSTER).apply {
                maxZoom = MapIds.CAMERA_CLUSTER_SEAM_ZOOM
                setFilter(has("point_count"))
                setProperties(
                    PropertyFactory.circleColor("#D93025"),
                    PropertyFactory.circleStrokeWidth(2f),
                    PropertyFactory.circleStrokeColor("#FFFFFF"),
                    PropertyFactory.circleRadius(
                        step(
                            get("point_count"),
                            literal(12f),
                            stop(10, 15f),
                            stop(50, 18f),
                        ),
                    ),
                    PropertyFactory.circleOpacity(0.96f),
                    PropertyFactory.circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_VIEWPORT),
                )
            },
        )
        addOnTop(
            SymbolLayer(MapIds.LAYER_CAMERA_CLUSTER_COUNT, MapIds.SRC_CAMERAS_CLUSTER).apply {
                maxZoom = MapIds.CAMERA_CLUSTER_SEAM_ZOOM
                setFilter(has("point_count"))
                setProperties(
                    PropertyFactory.textField(get("point_count_abbreviated")),
                    PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
                    PropertyFactory.textSize(12f),
                    PropertyFactory.textColor("#FFFFFF"),
                    PropertyFactory.textAllowOverlap(true),
                    PropertyFactory.textIgnorePlacement(true),
                    PropertyFactory.textPitchAlignment(Property.TEXT_PITCH_ALIGNMENT_VIEWPORT),
                    PropertyFactory.textRotationAlignment(Property.TEXT_ROTATION_ALIGNMENT_VIEWPORT),
                )
            },
        )

        // Точки камер на промежуточном масштабе (z13.5..z14.5, вариант D «Яркие камеры»)
        addOnTop(
            CircleLayer(MapIds.LAYER_CAMERA_DOTS, MapIds.SRC_CAMERAS).apply {
                minZoom = MapIds.CAMERA_CLUSTER_SEAM_ZOOM
                maxZoom = CAMERA_SEAM_ZOOM
                setProperties(
                    PropertyFactory.circleRadius(
                        interpolate(linear(), zoom(), stop(13.5f, 5.5f), stop(14.5f, 6.5f)),
                    ),
                    PropertyFactory.circleColor(
                        coalesce(get("color"), literal("#D93025")),
                    ),
                    PropertyFactory.circleStrokeWidth(1.5f),
                    PropertyFactory.circleStrokeColor("#FFFFFF"),
                    PropertyFactory.circleOpacity(
                        switchCase(eq(get("dimmed"), literal(true)), literal(0.45f), literal(0.96f)),
                    ),
                    PropertyFactory.circleStrokeOpacity(
                        switchCase(eq(get("dimmed"), literal(true)), literal(0.45f), literal(1.0f)),
                    ),
                )
            },
        )

        val cameraIconSizeExpr = interpolate(linear(), zoom(), stop(17.0f, 1.0f), stop(18.5f, 1.15f))
        val badgeOffsetExpr = cameraBadgeOffsetExpr()

        // Нижние пометки (под значками камер): только спокойные знакомые зелёные «✓»
        addOnTop(
            SymbolLayer(MapIds.LAYER_CAMERA_BADGES_CALM, MapIds.SRC_CAMERAS).apply {
                minZoom = CAMERA_SEAM_ZOOM
                setFilter(
                    all(
                        neq(coalesce(get("badge"), literal("")), literal("")),
                        eq(get("badgeCalm"), literal(true)),
                    ),
                )
                setProperties(
                    PropertyFactory.iconImage(get("badge")),
                    PropertyFactory.iconSize(cameraIconSizeExpr),
                    PropertyFactory.iconOffset(badgeOffsetExpr),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                    PropertyFactory.symbolSortKey(coalesce(get("sort"), literal(0))),
                    PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
                    PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
                )
            },
        )

        // Иконки камер (с z14.5, всегда видны — iconAllowOverlap = true, занимают место в collision index)
        addOnTop(
            SymbolLayer(MapIds.LAYER_CAMERA_ICONS, MapIds.SRC_CAMERAS).apply {
                minZoom = CAMERA_SEAM_ZOOM
                setProperties(
                    PropertyFactory.iconImage(get("icon")),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(false),
                    PropertyFactory.iconAnchor(coalesce(get("anchor"), literal(Property.ICON_ANCHOR_CENTER))),
                    PropertyFactory.symbolSortKey(coalesce(get("sort"), literal(0))),
                    PropertyFactory.iconSize(cameraIconSizeExpr),
                    PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
                    PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
                    PropertyFactory.iconOpacity(
                        switchCase(
                            eq(get("dimmed"), literal(true)),
                            literal(0.42f),
                            eq(get("ghost"), literal(true)),
                            literal(0.85f),
                            literal(1.0f),
                        ),
                    ),
                )
            },
        )

        // Верхние пометки (над значками камер): неподтверждённые «?» и «✓» на пути / в тревоге
        addOnTop(
            SymbolLayer(MapIds.LAYER_CAMERA_BADGES, MapIds.SRC_CAMERAS).apply {
                minZoom = CAMERA_SEAM_ZOOM
                setFilter(
                    all(
                        neq(coalesce(get("badge"), literal("")), literal("")),
                        neq(get("badgeCalm"), literal(true)),
                    ),
                )
                setProperties(
                    PropertyFactory.iconImage(get("badge")),
                    PropertyFactory.iconSize(cameraIconSizeExpr),
                    PropertyFactory.iconOffset(badgeOffsetExpr),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                    PropertyFactory.symbolSortKey(coalesce(get("sort"), literal(0))),
                    PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
                    PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
                )
            },
        )

        // Подпись лимита скорости у приближающейся тревожной камеры (например: 60, 70, 100)
        addOnTop(
            SymbolLayer(MapIds.LAYER_CAMERA_LIMIT_LABEL, MapIds.SRC_CAMERAS).apply {
                minZoom = CAMERA_SEAM_ZOOM
                setFilter(
                    all(
                        eq(get("alert"), literal(true)),
                        gt(get("limit"), literal(0)),
                    ),
                )
                setProperties(
                    PropertyFactory.textField(
                        concat(Expression.toString(get("limit")), literal("")),
                    ),
                    PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
                    PropertyFactory.textSize(13f),
                    PropertyFactory.textColor("#FFFFFF"),
                    PropertyFactory.textHaloColor("#C62828"),
                    PropertyFactory.textHaloWidth(2.5f),
                    PropertyFactory.textOffset(arrayOf(0f, 1.55f)),
                    PropertyFactory.textAllowOverlap(true),
                    PropertyFactory.textIgnorePlacement(true),
                    PropertyFactory.textPitchAlignment(Property.TEXT_PITCH_ALIGNMENT_VIEWPORT),
                    PropertyFactory.textRotationAlignment(Property.TEXT_ROTATION_ALIGNMENT_VIEWPORT),
                )
            },
        )

        // Флаг цели и припаркованная машина
        addOnTop(
            SymbolLayer(MapIds.LAYER_DESTINATION, MapIds.SRC_DESTINATION).apply {
                setProperties(
                    PropertyFactory.iconImage(EngineRuntimeIcons.DEST_PIN),
                    PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                    PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
                )
            },
        )
        addOnTop(
            SymbolLayer(MapIds.LAYER_PARKED_CAR, MapIds.SRC_PARKED_CAR).apply {
                setProperties(
                    PropertyFactory.iconImage(EngineRuntimeIcons.PARKED_CAR),
                    PropertyFactory.iconAnchor(Property.ICON_ANCHOR_CENTER),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                    PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
                )
            },
        )

        // Позиция пользователя: ореол точности GPS + 3D-курсор / стрелка
        addOnTop(
            CircleLayer(MapIds.LAYER_USER_HALO, MapIds.SRC_USER_PUCK).apply {
                setFilter(all(gte(get("accuracyPx"), 6)))
                setProperties(
                    PropertyFactory.circleRadius(get("accuracyPx")),
                    PropertyFactory.circleColor(if (daylight) "#0B62D0" else "#5FA2FF"),
                    PropertyFactory.circleOpacity(0.14f),
                    PropertyFactory.circleStrokeWidth(1.2f),
                    PropertyFactory.circleStrokeColor(if (daylight) "#0B62D0" else "#5FA2FF"),
                    PropertyFactory.circleStrokeOpacity(0.35f),
                    PropertyFactory.circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_MAP),
                )
            },
        )
        addOnTop(
            SymbolLayer(MapIds.LAYER_USER_PUCK, MapIds.SRC_USER_PUCK).apply {
                setProperties(
                    PropertyFactory.iconImage(coalesce(get("icon"), literal(EngineRuntimeIcons.CURSOR_DEFAULT))),
                    PropertyFactory.iconRotate(coalesce(get("bearing"), literal(0))),
                    PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                    PropertyFactory.iconAnchor(Property.ICON_ANCHOR_CENTER),
                )
            },
        )
    }

    // --- Вспомогательные функции сборки стиля и выражений ---

    internal fun trafficColorExpr(daylight: Boolean, isUsual: Boolean): Expression = when {
        isUsual && daylight -> match(
            get("level"),
            literal(RoutePalette.TRAFFIC_USUAL_FREE_DAY),
            stop(1, RoutePalette.TRAFFIC_USUAL_FREE_DAY),
            stop(2, RoutePalette.TRAFFIC_USUAL_SLOW_DAY),
            stop(3, RoutePalette.TRAFFIC_USUAL_JAM_DAY),
            stop(4, RoutePalette.TRAFFIC_USUAL_STAND_DAY),
        )
        isUsual && !daylight -> match(
            get("level"),
            literal(RoutePalette.TRAFFIC_USUAL_FREE_NIGHT),
            stop(1, RoutePalette.TRAFFIC_USUAL_FREE_NIGHT),
            stop(2, RoutePalette.TRAFFIC_USUAL_SLOW_NIGHT),
            stop(3, RoutePalette.TRAFFIC_USUAL_JAM_NIGHT),
            stop(4, RoutePalette.TRAFFIC_USUAL_STAND_NIGHT),
        )
        daylight -> match(
            get("level"),
            literal(RoutePalette.TRAFFIC_FREE_DAY),
            stop(1, RoutePalette.TRAFFIC_FREE_DAY),
            stop(2, RoutePalette.TRAFFIC_SLOW_DAY),
            stop(3, RoutePalette.TRAFFIC_JAM_DAY),
            stop(4, RoutePalette.TRAFFIC_STAND_DAY),
        )
        else -> match(
            get("level"),
            literal(RoutePalette.TRAFFIC_FREE_NIGHT),
            stop(1, RoutePalette.TRAFFIC_FREE_NIGHT),
            stop(2, RoutePalette.TRAFFIC_SLOW_NIGHT),
            stop(3, RoutePalette.TRAFFIC_JAM_NIGHT),
            stop(4, RoutePalette.TRAFFIC_STAND_NIGHT),
        )
    }

    internal fun routeTrafficColorExpr(daylight: Boolean): Expression = match(
        get("level"),
        literal(if (daylight) RoutePalette.TRAFFIC_SLOW_DAY else RoutePalette.TRAFFIC_SLOW_NIGHT),
        stop(2, if (daylight) RoutePalette.TRAFFIC_SLOW_DAY else RoutePalette.TRAFFIC_SLOW_NIGHT),
        stop(3, if (daylight) RoutePalette.TRAFFIC_JAM_DAY else RoutePalette.TRAFFIC_JAM_NIGHT),
        stop(4, if (daylight) RoutePalette.TRAFFIC_STAND_DAY else RoutePalette.TRAFFIC_STAND_NIGHT),
    )

    private fun routeArrowOpacityExpr(): Expression {
        val maxRank = RouteCut.ARROW_MAX_RANK
        val zooms = RouteCut.ARROW_RANK_ZOOMS
        val stops = Array(zooms.size) { k ->
            stop(
                zooms[k],
                switchCase(gte(get("r"), maxRank - k - 1), literal(1.0f), literal(0.0f)),
            )
        }
        return step(
            zoom(),
            switchCase(gte(get("r"), maxRank), literal(1.0f), literal(0.0f)),
            *stops,
        )
    }

    internal fun routeWidthExpr(extra: Double, share: Double = 1.0): Expression = interpolate(
        linear(),
        zoom(),
        stop(11, (6.0 * share + extra).toFloat()),
        stop(15, (7.0 * share + extra).toFloat()),
        stop(17, (11.0 * share + extra).toFloat()),
        stop(19, (16.0 * share + extra).toFloat()),
        stop(20, (19.0 * share + extra).toFloat()),
    )

    private fun trafficWidthExpr(extra: Double, scale: Double): Expression = interpolate(
        linear(),
        zoom(),
        stop(11, (1.5 * scale + extra).toFloat()),
        stop(13, (2.6 * scale + extra).toFloat()),
        stop(15, (4.4 * scale + extra).toFloat()),
        stop(17, (6.4 * scale + extra).toFloat()),
        stop(19, (8.6 * scale + extra).toFloat()),
    )

    private fun maneuverWidthExpr(extra: Double): Expression = interpolate(
        Expression.exponential(1.6f),
        zoom(),
        stop(14, (3.0 + extra).toFloat()),
        stop(16, (5.0 + extra).toFloat()),
        stop(18, (9.0 + extra).toFloat()),
        stop(20, (16.0 + extra).toFloat()),
    )

    private fun maneuverHeadSizeExpr(): Expression = interpolate(
        Expression.exponential(1.6f),
        zoom(),
        stop(14, 0.30f),
        stop(16, 0.50f),
        stop(18, 0.90f),
        stop(20, 1.50f),
    )

    private fun findFirstBaseLabelLayerId(style: Style): String? {
        for (layer in style.layers) {
            if (layer is SymbolLayer && !layer.id.startsWith("radar-signal")) {
                return layer.id
            }
        }
        return null
    }

    private fun isHiddenWhileDriving(id: String): Boolean =
        id.startsWith("poi-level") || id == "housenumber" || id == "highway-name-path"

    private const val CAMERA_SEAM_ZOOM = 14.5f

    private fun cameraBadgeOffsetExpr(): Expression = Expression.raw(
        """
        [
          "match", ["coalesce", ["get", "place"], ""],
          "pin-calm", ["literal", [11.0, -11.0]],
          "pin-path", ["literal", [11.8, -32.8]],
          "pin-alert", ["literal", [15.1, -42.1]],
          "diamond-calm", ["literal", [12.6, -12.6]],
          "diamond-path", ["literal", [12.6, -12.6]],
          "diamond-alert", ["literal", [16.0, -16.0]],
          "triangle-calm", ["literal", [10.1, -10.1]],
          "triangle-path", ["literal", [11.8, -11.8]],
          "triangle-alert", ["literal", [15.1, -15.1]],
          ["literal", [9.0, -9.0]]
        ]
        """.trimIndent(),
    )

    private fun bumpPoiLevelMinZoom(layer: JSONObject) {
        val base = when (layer.optString("id")) {
            "poi-level-1" -> 14
            "poi-level-2" -> 15
            "poi-level-3" -> 16
            else -> return
        }
        val raised = (base + 1).toDouble()
        val current = if (layer.has("minzoom")) layer.optDouble("minzoom", 0.0) else 0.0
        layer.put("minzoom", maxOf(current, raised))
    }

    private fun rewriteOwnIcons(layer: JSONObject, isDark: Boolean) {
        val layout = layer.optJSONObject("layout") ?: return
        val id = layer.optString("id")
        when {
            layout.optString("icon-image") == "traffic-light" ||
                id == "radar-signal-icon" ||
                id == "radar-signal-node" -> {
                layout.put(
                    "icon-image",
                    if (isDark) EngineRuntimeIcons.TRAFFIC_LIGHT_NIGHT else EngineRuntimeIcons.TRAFFIC_LIGHT_DAY,
                )
                layout.put(
                    "icon-size",
                    JSONArray("""["interpolate",["linear"],["zoom"],16,1.0,18,1.2]"""),
                )
                layout.put("icon-allow-overlap", false)
                layout.put("icon-ignore-placement", false)
                if (id == "radar-signal-node") {
                    layer.put("minzoom", AppConfig.SIGNAL_NODE_MIN_ZOOM)
                    layout.put("icon-anchor", "bottom-left")
                    layout.put("icon-offset", JSONArray().put(18).put(-6))
                }
            }
            id == "radar-poi-fuel" -> {
                layout.put("icon-image", EngineRuntimeIcons.POI_FUEL)
            }
            id == "radar-poi-parking" -> {
                layout.remove("text-field")
                layout.remove("text-font")
                layout.remove("text-size")
                layout.put("icon-image", EngineRuntimeIcons.POI_PARKING)
                layout.put("icon-allow-overlap", false)
            }
        }
    }

    private fun insertSeedLayers(
        layers: MutableList<JSONObject>,
        isDark: Boolean,
        roadCasingColors: Map<String, Any>,
    ) {
        val seeds = ArrayList<JSONObject>()
        for (layer in layers) {
            val id = layer.optString("id")
            if (layer.optString("source") != "openmaptiles") continue
            if (id !in seedGroundIds && id !in seedRoadIds) continue

            val copy = JSONObject(layer.toString())
            copy.put("id", "seed-$id")
            copy.put("source", SEED_SOURCE_ID)
            val existingMax = if (copy.has("maxzoom")) copy.optDouble("maxzoom", SEED_MAX_ZOOM) else SEED_MAX_ZOOM
            copy.put("maxzoom", minOf(existingMax, SEED_MAX_ZOOM))

            if (!isDark && id in seedRoadIds) {
                roadCasingColors[id]?.let { casingColor ->
                    copy.optJSONObject("paint")?.put("line-color", casingColor)
                }
            }
            seeds.add(copy)
        }
        val bgIdx = layers.indexOfFirst { it.optString("id") == "background" }
        val insertAt = if (bgIdx >= 0) bgIdx + 1 else 0
        layers.addAll(insertAt, seeds)
    }

    private fun normalizeLanguage(lang: String): String = when (lang.trim().lowercase()) {
        "uz", "uz-latn", "uz_latn" -> "uz"
        "latin", "en" -> "latin"
        else -> "ru"
    }

    private fun pmtilesUri(file: File): String = "pmtiles://file://${file.absolutePath}"
}
