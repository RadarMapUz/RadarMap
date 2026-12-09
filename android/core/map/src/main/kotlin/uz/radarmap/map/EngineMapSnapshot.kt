package uz.radarmap.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.snapshotter.MapSnapshot
import org.maplibre.android.snapshotter.MapSnapshotter
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.TileRelease
import kotlin.coroutines.resume
import kotlin.math.max

/**
 * Оффлайн-генератор снимков карты на базе [MapSnapshotter] и встроенного `omt_seed.pmtiles`
 * (зеркало `EngineMapSnapshot.swift`) для карточек «Поделиться поездкой» и истории периодов.
 */
object EngineMapSnapshot {
    private const val TAG = "EngineMapSnapshot"
    private const val MIN_BOUNDS_SPAN_DEG = 0.005
    private const val DEFAULT_PADDING_FACTOR = 0.18

    private const val ROUTE_COLOR_DAY = 0xFF0B62D0.toInt()
    private const val ROUTE_COLOR_NIGHT = 0xFF66A3FF.toInt()
    private const val ROUTE_CASING_DAY = 0xFF0A3F8F.toInt()
    private const val ROUTE_CASING_NIGHT = 0xFF0E1A33.toInt()
    private const val START_DOT_COLOR = 0xFF177A41.toInt()
    private const val END_DOT_COLOR = 0xFF0B62D0.toInt()

    /**
     * Рендерит оффлайн-снимок области [southWest]..[northEast] размером [widthPx]×[heightPx].
     *
     * Если передан [routeTrack] (≥ 2 точек), рисует поверх снимка трек поездки в палитре А
     * с отметками старта и финиша. Возвращает `null`, если рендер не удался.
     */
    suspend fun capture(
        context: Context,
        southWest: GeoPoint,
        northEast: GeoPoint,
        widthPx: Int,
        heightPx: Int,
        isDark: Boolean = false,
        labelLanguage: String = "ru",
        release: TileRelease? = null,
        useOfflineSeedOnly: Boolean = true,
        routeTrack: List<GeoPoint> = emptyList(),
        markers: List<GeoPoint> = emptyList(),
    ): Bitmap? {
        if (widthPx <= 0 || heightPx <= 0) return null
        val appCtx = context.applicationContext

        // Распаковка seed PMTiles и сборка стиля — на Dispatchers.IO
        val styleJson = withContext(Dispatchers.IO) {
            EngineModernStyle.ensureSeedPmtilesExtracted(appCtx)
            EngineModernStyle.buildStyleJson(
                context = appCtx,
                isDark = isDark,
                labelLanguage = labelLanguage,
                release = release,
                useSeedOnly = useOfflineSeedOnly,
                showHouses = true,
                showBuildings3d = false,
                showPlaces = false,
                driving = true,
            )
        }

        val pixelRatio = appCtx.resources.displayMetrics.density.coerceIn(1f, 3f)
        val bounds = LatLngBounds.Builder()
            .include(LatLng(southWest.lat, southWest.lon))
            .include(LatLng(northEast.lat, northEast.lon))
            .build()

        // MapSnapshotter обязан создаваться и запускаться на главном потоке
        return withContext(Dispatchers.Main.immediate) {
            if (!MapLibre.hasInstance()) {
                MapLibre.getInstance(appCtx)
            }
            EngineTileGuard.configureCacheOnce(appCtx)

            val options = MapSnapshotter.Options(
                max(1, (widthPx / pixelRatio).toInt()),
                max(1, (heightPx / pixelRatio).toInt()),
            )
                .withPixelRatio(pixelRatio)
                .withStyleJson(styleJson)
                .withRegion(bounds)
                .withLogo(false)

            val snapshotter = MapSnapshotter(appCtx, options)
            suspendCancellableCoroutine { cont ->
                cont.invokeOnCancellation {
                    snapshotter.cancel()
                }
                snapshotter.start(
                    object : MapSnapshotter.SnapshotReadyCallback {
                        override fun onSnapshotReady(snapshot: MapSnapshot) {
                            if (!cont.isActive) return
                            val rendered = renderOverlaysOnCopy(
                                snapshot = snapshot,
                                isDark = isDark,
                                pixelRatio = pixelRatio,
                                routeTrack = routeTrack,
                                markers = markers,
                            )
                            cont.resume(rendered)
                        }
                    },
                    object : MapSnapshotter.ErrorHandler {
                        override fun onError(error: String) {
                            Log.w(TAG, "MapSnapshotter error: $error")
                            if (cont.isActive) cont.resume(null)
                        }
                    },
                )
            }
        }
    }

    /** Удобная перегрузка для рендера снимка поездки по треку (границы вычисляются автоматически). */
    suspend fun captureTrip(
        context: Context,
        routeTrack: List<GeoPoint>,
        widthPx: Int,
        heightPx: Int,
        isDark: Boolean = false,
        labelLanguage: String = "ru",
        release: TileRelease? = null,
        useOfflineSeedOnly: Boolean = true,
        markers: List<GeoPoint> = emptyList(),
    ): Bitmap? {
        val valid = routeTrack.filter { it.isValid }
        if (valid.isEmpty()) return null
        val (sw, ne) = boundsForPoints(valid + markers.filter { it.isValid })
        return capture(
            context = context,
            southWest = sw,
            northEast = ne,
            widthPx = widthPx,
            heightPx = heightPx,
            isDark = isDark,
            labelLanguage = labelLanguage,
            release = release,
            useOfflineSeedOnly = useOfflineSeedOnly,
            routeTrack = valid,
            markers = markers,
        )
    }

    /** Вычисляет SW / NE границы с отступами вокруг набора точек. */
    fun boundsForPoints(
        points: List<GeoPoint>,
        paddingFactor: Double = DEFAULT_PADDING_FACTOR,
        minSpanDeg: Double = MIN_BOUNDS_SPAN_DEG,
    ): Pair<GeoPoint, GeoPoint> {
        var minLat = Double.POSITIVE_INFINITY
        var maxLat = Double.NEGATIVE_INFINITY
        var minLon = Double.POSITIVE_INFINITY
        var maxLon = Double.NEGATIVE_INFINITY
        for (p in points) {
            if (!p.isValid) continue
            if (p.lat < minLat) minLat = p.lat
            if (p.lat > maxLat) maxLat = p.lat
            if (p.lon < minLon) minLon = p.lon
            if (p.lon > maxLon) maxLon = p.lon
        }
        if (!minLat.isFinite()) {
            val c = uz.radarmap.domain.AppConfig.MAP_FALLBACK_CENTER
            return GeoPoint(c.lat - minSpanDeg, c.lon - minSpanDeg) to
                GeoPoint(c.lat + minSpanDeg, c.lon + minSpanDeg)
        }
        val latSpan = max(maxLat - minLat, minSpanDeg)
        val lonSpan = max(maxLon - minLon, minSpanDeg)
        val padLat = latSpan * paddingFactor
        val padLon = lonSpan * paddingFactor
        return GeoPoint(
            (minLat - padLat).coerceIn(-85.0, 85.0),
            (minLon - padLon).coerceIn(-180.0, 180.0),
        ) to GeoPoint(
            (maxLat + padLat).coerceIn(-85.0, 85.0),
            (maxLon + padLon).coerceIn(-180.0, 180.0),
        )
    }

    private fun renderOverlaysOnCopy(
        snapshot: MapSnapshot,
        isDark: Boolean,
        pixelRatio: Float,
        routeTrack: List<GeoPoint>,
        markers: List<GeoPoint>,
    ): Bitmap {
        val base = snapshot.bitmap
        val out = base.copy(Bitmap.Config.ARGB_8888, true) ?: return base
        if (routeTrack.size < 2 && markers.isEmpty()) return out

        val canvas = Canvas(out)

        if (routeTrack.size >= 2) {
            val screenPts = ArrayList<PointF>(routeTrack.size)
            for (p in routeTrack) {
                if (!p.isValid) continue
                screenPts.add(snapshot.pixelForLatLng(LatLng(p.lat, p.lon)))
            }
            if (screenPts.size >= 2) {
                val path = Path().apply {
                    moveTo(screenPts[0].x, screenPts[0].y)
                    for (i in 1 until screenPts.size) {
                        lineTo(screenPts[i].x, screenPts[i].y)
                    }
                }
                val casingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    strokeWidth = 6.5f * pixelRatio
                    color = if (isDark) ROUTE_CASING_NIGHT else ROUTE_CASING_DAY
                }
                val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    strokeWidth = 4.0f * pixelRatio
                    color = if (isDark) ROUTE_COLOR_NIGHT else ROUTE_COLOR_DAY
                }
                canvas.drawPath(path, casingPaint)
                canvas.drawPath(path, bodyPaint)

                drawDot(canvas, screenPts.first(), START_DOT_COLOR, 5.0f * pixelRatio, pixelRatio)
                drawDot(canvas, screenPts.last(), END_DOT_COLOR, 5.5f * pixelRatio, pixelRatio)
            }
        }

        for (m in markers) {
            if (!m.isValid) continue
            val pt = snapshot.pixelForLatLng(LatLng(m.lat, m.lon))
            drawDot(canvas, pt, 0xFFD93025.toInt(), 4.5f * pixelRatio, pixelRatio)
        }

        return out
    }

    private fun drawDot(canvas: Canvas, pt: PointF, fillColor: Int, radiusPx: Float, pixelRatio: Float) {
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = fillColor
        }
        canvas.drawCircle(pt.x, pt.y, radiusPx + 1.6f * pixelRatio, rimPaint)
        canvas.drawCircle(pt.x, pt.y, radiusPx, fillPaint)
    }
}
