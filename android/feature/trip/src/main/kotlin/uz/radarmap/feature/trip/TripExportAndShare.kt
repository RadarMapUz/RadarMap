package uz.radarmap.feature.trip

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uz.radarmap.designsystem.IconBadge
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.PrimaryButton
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarSegmentedControl
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.SheetHeader
import uz.radarmap.designsystem.SolidPanel
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.PeriodSummary
import uz.radarmap.domain.TripHistory
import uz.radarmap.domain.TripRecord
import uz.radarmap.map.EngineMapSnapshot
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Экспорт поездок и итогов периода в GPX 1.1, CSV (RFC 4180) и A4 PDF (`PdfDocument`),
 * с безопасной отправкой через `FileProvider` (`${packageName}.fileprovider`).
 */
object TripExporter {
    private const val EXPORTS_DIR = "exports"
    private const val STALE_EXPORT_AGE_MS = 24L * 3600L * 1000L
    private const val PDF_PAGE_WIDTH = 595
    private const val PDF_PAGE_HEIGHT = 842
    private const val PDF_MARGIN = 40f

    private val isoUtcFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).withZone(ZoneId.of("UTC"))
    private val localStampFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)
    private val fileStampFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.US)
    private val fileDateFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)

    fun exportsDir(context: Context): File {
        val dir = File(context.cacheDir, EXPORTS_DIR)
        if (!dir.exists()) dir.mkdirs()
        cleanupStaleExports(dir)
        return dir
    }

    private fun cleanupStaleExports(dir: File) {
        val cutoff = System.currentTimeMillis() - STALE_EXPORT_AGE_MS
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) {
                runCatching { file.delete() }
            }
        }
    }

    /** Генерирует GPX 1.1 XML для одной поездки (трек + путевые точки пройденных камер). */
    fun buildGpx(trip: TripRecord, zone: ZoneId = ZoneId.systemDefault()): String {
        val startIso = isoUtcFormatter.format(Instant.ofEpochSecond(trip.startedAtEpochSec.toLong()))
        val nameStamp = Instant.ofEpochSecond(trip.startedAtEpochSec.toLong()).atZone(zone)
            .format(localStampFormatter)
        val pts = trip.trackPoints
        val stepSec = if (pts.size > 1) trip.duration / (pts.size - 1).toDouble() else 0.0

        return buildString(max(1024, pts.size * 96)) {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<gpx version=\"1.1\" creator=\"RadarMap Android\" ")
            append("xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
            append("  <metadata>\n")
            append("    <name>RadarMap ").append(escapeXml(nameStamp)).append("</name>\n")
            append("    <time>").append(startIso).append("</time>\n")
            append("  </metadata>\n")
            for (pass in trip.passed) {
                val lat = pass.lat ?: continue
                val lon = pass.lon ?: continue
                val title = pass.location.ifBlank { pass.typeRaw }
                val desc = buildString {
                    append(pass.speedKmh.roundToInt()).append(" km/h")
                    pass.limitKmh?.let { append(" / limit ").append(it).append(" km/h") }
                }
                append("  <wpt lat=\"").append(String.format(Locale.US, "%.6f", lat))
                append("\" lon=\"").append(String.format(Locale.US, "%.6f", lon)).append("\">\n")
                append("    <time>").append(isoUtcFormatter.format(Instant.ofEpochSecond(pass.dateEpochSec.toLong()))).append("</time>\n")
                append("    <name>").append(escapeXml(title)).append("</name>\n")
                append("    <desc>").append(escapeXml(desc)).append("</desc>\n")
                append("  </wpt>\n")
            }
            append("  <trk>\n")
            append("    <name>Trip ").append(escapeXml(nameStamp)).append("</name>\n")
            append("    <trkseg>\n")
            if (pts.isNotEmpty()) {
                for (i in pts.indices) {
                    val pt = pts[i]
                    val tSec = (trip.startedAtEpochSec + stepSec * i).toLong()
                    append("      <trkpt lat=\"").append(String.format(Locale.US, "%.6f", pt.lat))
                    append("\" lon=\"").append(String.format(Locale.US, "%.6f", pt.lon)).append("\">\n")
                    append("        <time>").append(isoUtcFormatter.format(Instant.ofEpochSecond(tSec))).append("</time>\n")
                    append("        <extensions><speed_kmh>")
                    append(String.format(Locale.US, "%.1f", pt.speedKmh))
                    append("</speed_kmh></extensions>\n")
                    append("      </trkpt>\n")
                }
            } else {
                listOfNotNull(trip.startCoordinate, trip.endCoordinate).forEachIndexed { idx, coord ->
                    val tSec = if (idx == 0) trip.startedAtEpochSec.toLong() else trip.endedAtEpochSec.toLong()
                    append("      <trkpt lat=\"").append(String.format(Locale.US, "%.6f", coord.lat))
                    append("\" lon=\"").append(String.format(Locale.US, "%.6f", coord.lon)).append("\">\n")
                    append("        <time>").append(isoUtcFormatter.format(Instant.ofEpochSecond(tSec))).append("</time>\n")
                    append("      </trkpt>\n")
                }
            }
            append("    </trkseg>\n")
            append("  </trk>\n")
            append("</gpx>\n")
        }
    }

    /** Генерирует RFC 4180 CSV-сводку поездок с защитой от инъекции формул. */
    fun buildCsv(trips: List<TripRecord>, zone: ZoneId = ZoneId.systemDefault()): String {
        val header = listOf(
            "trip_id",
            "start",
            "end",
            "distance_km",
            "moving_minutes",
            "max_speed_kmh",
            "score",
            "camera_passes",
            "fine_risk_uzs",
            "work",
        )
        val rows = ArrayList<String>(trips.size + 1)
        rows.add(csvLine(header))
        for (trip in trips.sortedBy { it.startedAtEpochSec }) {
            val startStr = Instant.ofEpochSecond(trip.startedAtEpochSec.toLong()).atZone(zone)
                .format(localStampFormatter)
            val endStr = Instant.ofEpochSecond(trip.endedAtEpochSec.toLong()).atZone(zone)
                .format(localStampFormatter)
            rows.add(
                csvLine(
                    listOf(
                        String.format(Locale.US, "%.0f", trip.id),
                        startStr,
                        endStr,
                        String.format(Locale.US, "%.2f", trip.distanceMeters / 1000.0),
                        String.format(Locale.US, "%.1f", trip.movingDuration / 60.0),
                        String.format(Locale.US, "%.0f", trip.maxSpeedKmh),
                        trip.score?.roundToInt()?.toString() ?: "",
                        trip.camerasPassed.toString(),
                        String.format(Locale.US, "%.0f", TripHistory.fineRisk(trip.passed)),
                        if (trip.work == true) "1" else "0",
                    ),
                ),
            )
        }
        return rows.joinToString("\r\n") + "\r\n"
    }

    fun exportTripGpx(context: Context, trip: TripRecord, zone: ZoneId = ZoneId.systemDefault()): File {
        val stamp = Instant.ofEpochSecond(trip.startedAtEpochSec.toLong()).atZone(zone)
            .format(fileStampFormatter)
        val file = File(exportsDir(context), "RadarMap-trip-$stamp.gpx")
        file.writeText(buildGpx(trip, zone), Charsets.UTF_8)
        return file
    }

    fun exportTripsCsv(
        context: Context,
        trips: List<TripRecord>,
        fileSuffix: String = "",
        zone: ZoneId = ZoneId.systemDefault(),
    ): File {
        val stamp = Instant.now().atZone(zone).format(fileDateFormatter)
        val safeSuffix = fileSuffix.replace(Regex("[^A-Za-z0-9_-]"), "")
        val name = if (safeSuffix.isNotEmpty()) {
            "RadarMap-trips-$safeSuffix-$stamp.csv"
        } else {
            "RadarMap-trips-$stamp.csv"
        }
        val file = File(exportsDir(context), name)
        file.writeText(buildCsv(trips, zone), Charsets.UTF_8)
        return file
    }

    /** Генерирует печатный A4 PDF-отчёт периода средствами Android `PdfDocument`. */
    fun exportPeriodPdf(
        context: Context,
        periodTitle: String,
        summary: PeriodSummary,
        trips: List<TripRecord>,
        langCode: String,
        zone: ZoneId = ZoneId.systemDefault(),
    ): File {
        val uz = RadarFormatting.isUzbek(langCode)
        val stamp = Instant.now().atZone(zone).format(fileDateFormatter)
        val file = File(exportsDir(context), "RadarMap-report-$stamp.pdf")

        val pdf = PdfDocument()
        try {
            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#1D1D1B")
                textSize = 20f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#5C5B57")
                textSize = 12f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            }
            val sectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#0B62D0")
                textSize = 13f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#1D1D1B")
                textSize = 11f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            }
            val tableHeaderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#5C5B57")
                textSize = 9.5f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val rowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#1D1D1B")
                textSize = 9.5f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            }
            val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#6A6964")
                textSize = 9f
            }
            val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#D5D4D0")
                strokeWidth = 0.8f
            }

            var pageNum = 1
            var page = pdf.startPage(PdfDocument.PageInfo.Builder(PDF_PAGE_WIDTH, PDF_PAGE_HEIGHT, pageNum).create())
            var canvas = page.canvas
            var y = PDF_MARGIN
            val contentWidth = PDF_PAGE_WIDTH - PDF_MARGIN * 2f

            fun startNewPage() {
                pdf.finishPage(page)
                pageNum++
                page = pdf.startPage(PdfDocument.PageInfo.Builder(PDF_PAGE_WIDTH, PDF_PAGE_HEIGHT, pageNum).create())
                canvas = page.canvas
                y = PDF_MARGIN
            }

            fun ensureSpace(needed: Float) {
                if (y + needed > PDF_PAGE_HEIGHT - PDF_MARGIN - 24f) {
                    startNewPage()
                }
            }

            // Шапка отчёта
            canvas.drawText(
                if (uz) "RadarMap · Safarlar hisoboti" else "RadarMap · Отчёт по поездкам",
                PDF_MARGIN,
                y + 18f,
                titlePaint,
            )
            y += 28f
            canvas.drawText(periodTitle, PDF_MARGIN, y + 12f, subtitlePaint)
            y += 22f
            canvas.drawLine(PDF_MARGIN, y, PDF_PAGE_WIDTH - PDF_MARGIN, y, linePaint)
            y += 18f

            // Итоги периода
            canvas.drawText(
                if (uz) "Davr yakunlari" else "Итоги периода",
                PDF_MARGIN,
                y + 12f,
                sectionPaint,
            )
            y += 22f

            val totalsLines = buildList {
                add(
                    if (uz) {
                        "Masofa: ${RadarFormatting.distance(summary.distance, langCode)} · Safarlar: ${summary.trips} · Harakatda: ${RadarFormatting.duration(summary.movingDuration, langCode)}"
                    } else {
                        "Пробег: ${RadarFormatting.distance(summary.distance, langCode)} · Поездок: ${summary.trips} · За рулём: ${RadarFormatting.duration(summary.movingDuration, langCode)}"
                    },
                )
                summary.rating?.let { r ->
                    val cleanPct = summary.cleanShare?.let { "${(it * 100.0).roundToInt()}%" } ?: "—"
                    add(
                        if (uz) {
                            "Haydash reytingi: $r / 100 · Kameralar: ${summary.cameras} (toza: $cleanPct)"
                        } else {
                            "Рейтинг вождения: $r / 100 · Проездов камер: ${summary.cameras} (в лимите: $cleanPct)"
                        },
                    )
                }
                val riskStr = if (summary.fineRisk > 0.0) {
                    "≈ ${RadarFormatting.money(summary.fineRisk, langCode)}"
                } else {
                    if (uz) "yoʻq" else "нет"
                }
                val paidStr = if (summary.finesPaid > 0.0) {
                    RadarFormatting.money(summary.finesPaid, langCode)
                } else {
                    if (uz) "yoʻq" else "нет"
                }
                add(
                    if (uz) {
                        "Ehtimoliy jarima xavfi: $riskStr · Kelgan jarimalar: $paidStr"
                    } else {
                        "Возможные штрафы: $riskStr · Подтверждённые штрафы: $paidStr"
                    },
                )
                if (summary.maxSpeedKmh > 0.0) {
                    add(
                        if (uz) {
                            "Oʻrtacha tezlik: ${summary.averageSpeedKmh.roundToInt()} km/s · Maksimum: ${summary.maxSpeedKmh.roundToInt()} km/s"
                        } else {
                            "Средняя скорость: ${summary.averageSpeedKmh.roundToInt()} км/ч · Максимум: ${summary.maxSpeedKmh.roundToInt()} км/ч"
                        },
                    )
                }
            }

            for (line in totalsLines) {
                canvas.drawText(line, PDF_MARGIN, y + 11f, bodyPaint)
                y += 17f
            }
            y += 14f

            // Таблица поездок
            if (trips.isNotEmpty()) {
                val colStarts = floatArrayOf(
                    PDF_MARGIN,
                    PDF_MARGIN + contentWidth * 0.28f,
                    PDF_MARGIN + contentWidth * 0.44f,
                    PDF_MARGIN + contentWidth * 0.60f,
                    PDF_MARGIN + contentWidth * 0.72f,
                    PDF_MARGIN + contentWidth * 0.84f,
                )
                val headers = if (uz) {
                    listOf("Sana va vaqt", "Masofa", "Vaqt", "Reyting", "Kameralar", "Xavf")
                } else {
                    listOf("Дата и время", "Пробег", "Время", "Балл", "Камеры", "Риск")
                }

                fun drawTableHeader() {
                    canvas.drawText(
                        if (uz) "Safarlar (${trips.size})" else "Поездки (${trips.size})",
                        PDF_MARGIN,
                        y + 12f,
                        sectionPaint,
                    )
                    y += 22f
                    headers.forEachIndexed { idx, h ->
                        canvas.drawText(h, colStarts[idx], y + 9f, tableHeaderPaint)
                    }
                    y += 14f
                    canvas.drawLine(PDF_MARGIN, y, PDF_PAGE_WIDTH - PDF_MARGIN, y, linePaint)
                    y += 10f
                }

                ensureSpace(64f)
                drawTableHeader()

                for (trip in trips.sortedByDescending { it.startedAtEpochSec }) {
                    if (y + 18f > PDF_PAGE_HEIGHT - PDF_MARGIN - 24f) {
                        startNewPage()
                        drawTableHeader()
                    }
                    val dateCell = RadarFormatting.fullDateTime(trip.startedAtEpochSec, langCode, zone)
                    val distCell = RadarFormatting.distance(trip.distanceMeters, langCode)
                    val durCell = RadarFormatting.duration(trip.movingDuration, langCode)
                    val scoreCell = trip.score?.roundToInt()?.toString() ?: "—"
                    val camCell = trip.camerasPassed.toString()
                    val risk = TripHistory.fineRisk(trip.passed)
                    val riskCell = if (risk > 0.0) "≈ ${RadarFormatting.formatInt(risk.toLong(), langCode)}" else "0"

                    val cells = listOf(dateCell, distCell, durCell, scoreCell, camCell, riskCell)
                    cells.forEachIndexed { idx, txt ->
                        canvas.drawText(txt, colStarts[idx], y + 10f, rowPaint)
                    }
                    y += 16f
                }
            }

            // Подвал
            ensureSpace(28f)
            val footerY = PDF_PAGE_HEIGHT - PDF_MARGIN
            canvas.drawLine(PDF_MARGIN, footerY - 14f, PDF_PAGE_WIDTH - PDF_MARGIN, footerY - 14f, linePaint)
            canvas.drawText(
                "RadarMap · ${AppConfig.PUBLIC_WEB_URL} · $stamp",
                PDF_MARGIN,
                footerY,
                footerPaint,
            )

            pdf.finishPage(page)
            FileOutputStream(file).use { out -> pdf.writeTo(out) }
        } finally {
            pdf.close()
        }
        return file
    }

    /** Безопасно открывает системный диалог «Поделиться» через `FileProvider`. */
    fun shareFile(context: Context, file: File, mimeType: String, chooserTitle: String) {
        runCatching {
            val authority = "${context.packageName}.fileprovider"
            val uri = FileProvider.getUriForFile(context, authority, file)
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(sendIntent, chooserTitle).apply {
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        }
    }

    private fun csvLine(fields: List<String>): String = fields.joinToString(",") { escapeCsv(it) }

    private fun escapeCsv(raw: String): String {
        var value = raw
        if (value.isNotEmpty() && value[0] in charArrayOf('=', '+', '-', '@', '\t', '\r') && value.toDoubleOrNull() == null) {
            value = "'$value"
        }
        val needsQuotes = value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        return if (needsQuotes) "\"${value.replace("\"", "\"\"")}\"" else value
    }

    private fun escapeXml(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}

/** Форматы шеринг-карточки (4:5 лента и 9:16 сторис). */
enum class ShareAspect(val widthPx: Int, val heightPx: Int) {
    FEED_4_5(1080, 1350),
    STORY_9_16(1080, 1920),
}

sealed interface ShareCardSubject {
    data class Period(
        val periodTitle: String,
        val summary: PeriodSummary,
        val mapSnapshot: Bitmap? = null,
        val sampleTrack: List<GeoPoint> = emptyList(),
    ) : ShareCardSubject

    data class Trip(
        val trip: TripRecord,
        val mapSnapshot: Bitmap? = null,
    ) : ShareCardSubject
}

/**
 * Рендерер высокочётких PNG-карточек (1080×1350 и 1080×1920) в тёмной Палитре А
 * с рейтингом, главными показателями и QR-кодом ZXing на `AppConfig.PUBLIC_WEB_URL`.
 */
object ShareCardRenderer {
    private const val COLOR_BG = 0xFF121212.toInt()
    private const val COLOR_SURFACE = 0xFF1F1F1F.toInt()
    private const val COLOR_TILE = 0xFF242424.toInt()
    private const val COLOR_BORDER = 0x29FFFFFF
    private const val COLOR_TEXT_PRIMARY = 0xFFF2F1EE.toInt()
    private const val COLOR_TEXT_SECONDARY = 0xFFAAA9A4.toInt()
    private const val COLOR_TEXT_TERTIARY = 0xFF8C8B86.toInt()
    private const val COLOR_ACCENT = 0xFF5FA2FF.toInt()
    private const val COLOR_SUCCESS = 0xFF4CC27A.toInt()
    private const val COLOR_WARNING = 0xFFFFB020.toInt()
    private const val COLOR_DANGER = 0xFFFF7A70.toInt()
    private const val QR_SIDE_PX = 136
    private const val QR_PAD_PX = 10

    fun render(subject: ShareCardSubject, aspect: ShareAspect, langCode: String): Bitmap {
        val w = aspect.widthPx
        val h = aspect.heightPx
        val isStory = aspect == ShareAspect.STORY_9_16
        val uz = RadarFormatting.isUzbek(langCode)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(COLOR_BG)

        val pad = 56f
        val innerW = w - pad * 2f

        // Шапка: бренд + период/дата
        val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_PRIMARY
            textSize = 46f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_ACCENT
            style = Paint.Style.FILL
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_SECONDARY
            textSize = 28f
            textAlign = Paint.Align.RIGHT
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }

        val headerY = if (isStory) 110f else 84f
        canvas.drawCircle(pad + 14f, headerY - 14f, 12f, dotPaint)
        canvas.drawText("RadarMap", pad + 40f, headerY, brandPaint)

        val subtitle = when (subject) {
            is ShareCardSubject.Period -> subject.periodTitle
            is ShareCardSubject.Trip -> RadarFormatting.fullDateTime(subject.trip.startedAtEpochSec, langCode)
        }
        canvas.drawText(subtitle, w - pad, headerY - 4f, subPaint)

        // Визуальный блок карты / трека
        val mapTop = headerY + 34f
        val mapHeight = if (isStory) 620f else 420f
        val mapRect = RectF(pad, mapTop, w - pad, mapTop + mapHeight)
        val mapBitmap = when (subject) {
            is ShareCardSubject.Period -> subject.mapSnapshot
            is ShareCardSubject.Trip -> subject.mapSnapshot
        }
        val trackPoints = when (subject) {
            is ShareCardSubject.Period -> subject.sampleTrack
            is ShareCardSubject.Trip -> subject.trip.trackPoints.map { GeoPoint(it.lat, it.lon) }
        }
        drawMapFrame(canvas, mapRect, mapBitmap, trackPoints, uz)

        // Герой-блок: дистанция + кольцо рейтинга
        val heroTop = mapRect.bottom + (if (isStory) 56f else 40f)
        val ratingValue: Int?
        val distanceText: String
        val verdictText: String
        val verdictColor: Int
        val tiles: List<Triple<String, String, Int>>

        when (subject) {
            is ShareCardSubject.Period -> {
                val s = subject.summary
                ratingValue = s.rating
                distanceText = RadarFormatting.distance(s.distance, langCode)
                val cleanPct = s.cleanShare?.let { "${(it * 100.0).roundToInt()}%" } ?: "—"
                when {
                    s.overPasses > 0 -> {
                        verdictText = if (uz) {
                            "Jarima xavfi bilan oʻtishlar: ${s.overPasses}"
                        } else {
                            "Штрафуемых превышений: ${s.overPasses}"
                        }
                        verdictColor = COLOR_DANGER
                    }
                    s.edgePasses > 0 -> {
                        verdictText = if (uz) {
                            "Chegarada oʻtilgan kameralar: ${s.edgePasses}"
                        } else {
                            "На грани у камер: ${s.edgePasses}"
                        }
                        verdictColor = COLOR_WARNING
                    }
                    s.cleanPasses > 0 -> {
                        verdictText = if (uz) {
                            "Barcha kameralar meʼyorda"
                        } else {
                            "Ни одного превышения у камер"
                        }
                        verdictColor = COLOR_SUCCESS
                    }
                    else -> {
                        verdictText = if (uz) "Davr yakunlari" else "Итоги периода"
                        verdictColor = COLOR_ACCENT
                    }
                }
                tiles = listOf(
                    Triple(s.trips.toString(), if (uz) "safarlar" else "поездок", COLOR_ACCENT),
                    Triple(cleanPct, if (uz) "toza kameralar" else "камер в лимите", COLOR_SUCCESS),
                    Triple(RadarFormatting.duration(s.movingDuration, langCode), if (uz) "yoʻlda" else "за рулём", COLOR_TEXT_PRIMARY),
                )
            }
            is ShareCardSubject.Trip -> {
                val t = subject.trip
                ratingValue = t.score?.roundToInt()
                distanceText = RadarFormatting.distance(t.distanceMeters, langCode)
                val tally = t.cameraTally
                val cleanPct = if (tally.judged > 0) "${(tally.clean * 100.0 / tally.judged).roundToInt()}%" else "—"
                when (val v = t.verdict) {
                    is TripRecord.Verdict.Risk -> {
                        verdictText = if (uz) {
                            "Xavf ≈ ${RadarFormatting.money(v.sum, langCode)}"
                        } else {
                            "Возможный штраф ≈ ${RadarFormatting.money(v.sum, langCode)}"
                        }
                        verdictColor = COLOR_DANGER
                    }
                    is TripRecord.Verdict.Overspeed -> {
                        verdictText = if (uz) {
                            "Tezlik oshirish: ${v.count}"
                        } else {
                            "Превышений у камер: ${v.count}"
                        }
                        verdictColor = COLOR_DANGER
                    }
                    is TripRecord.Verdict.Edge -> {
                        verdictText = if (uz) {
                            "Chegarada: ${v.count}"
                        } else {
                            "На грани у камер: ${v.count}"
                        }
                        verdictColor = COLOR_WARNING
                    }
                    TripRecord.Verdict.Clean -> {
                        verdictText = if (uz) "Jarimasiz safar" else "Без штрафуемых превышений"
                        verdictColor = COLOR_SUCCESS
                    }
                    TripRecord.Verdict.UnknownLimits, TripRecord.Verdict.NoCameras -> {
                        verdictText = if (uz) "Safar yakunlandi" else "Поездка завершена"
                        verdictColor = COLOR_ACCENT
                    }
                }
                tiles = listOf(
                    Triple(RadarFormatting.duration(t.movingDuration, langCode), if (uz) "yoʻlda" else "в пути", COLOR_ACCENT),
                    Triple("${t.camerasPassed}", if (uz) "kameralar" else "камер", COLOR_DANGER),
                    Triple(cleanPct, if (uz) "meʼyorda" else "в лимите", COLOR_SUCCESS),
                )
            }
        }

        val heroNumberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_PRIMARY
            textSize = 96f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            fontFeatureSettings = "tnum"
        }
        val heroLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_SECONDARY
            textSize = 28f
        }
        canvas.drawText(if (uz) "Bosib oʻtilgan masofa" else "Пробег", pad, heroTop + 26f, heroLabelPaint)
        canvas.drawText(distanceText, pad, heroTop + 126f, heroNumberPaint)

        // Кольцо рейтинга справа
        if (ratingValue != null) {
            drawRatingRingOnCanvas(
                canvas = canvas,
                cx = w - pad - 88f,
                cy = heroTop + 76f,
                radius = 78f,
                rating = ratingValue,
                uz = uz,
            )
        }

        // Вердикт-пилюля
        val chipTop = heroTop + 168f
        drawVerdictChip(canvas, pad, chipTop, verdictText, verdictColor)

        // Три плитки метрик
        val tilesTop = chipTop + (if (isStory) 118f else 90f)
        val tileGap = 20f
        val tileW = (innerW - tileGap * 2f) / 3f
        val tileH = if (isStory) 204f else 176f
        tiles.forEachIndexed { idx, (value, label, tint) ->
            val left = pad + idx * (tileW + tileGap)
            drawMetricTile(
                canvas = canvas,
                rect = RectF(left, tilesTop, left + tileW, tilesTop + tileH),
                value = value,
                label = label,
                accentColor = tint,
            )
        }

        // Подвал с QR-кодом (в сторис поднимаем выше нижнего интерфейса соцсети)
        val footerBottomMargin = if (isStory) 190f else 56f
        val footerHeight = QR_SIDE_PX + 28f
        val footerTop = h - footerBottomMargin - footerHeight
        drawInstallFooter(
            canvas = canvas,
            left = pad,
            top = footerTop,
            width = innerW,
            height = footerHeight,
            uz = uz,
        )

        return bitmap
    }

    /** Генерирует чёткий чёрно-белый QR-код ZXing с уровнем коррекции M (15%). */
    fun generateQrBitmap(content: String, sizePx: Int = QR_SIDE_PX): Bitmap? = runCatching {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 1,
            EncodeHintType.CHARACTER_SET to "UTF-8",
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val pixels = IntArray(sizePx * sizePx)
        for (y in 0 until sizePx) {
            val rowOffset = y * sizePx
            for (x in 0 until sizePx) {
                pixels[rowOffset + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
            }
        }
        Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
        }
    }.getOrNull()

    fun savePng(context: Context, bitmap: Bitmap, filePrefix: String = "RadarMap-share"): File {
        val stamp = Instant.now().epochSecond
        val file = File(TripExporter.exportsDir(context), "$filePrefix-$stamp.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        return file
    }

    private fun drawMapFrame(
        canvas: Canvas,
        rect: RectF,
        mapBitmap: Bitmap?,
        trackPoints: List<GeoPoint>,
        uz: Boolean,
    ) {
        val radius = 32f
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_SURFACE }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_BORDER
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        canvas.drawRoundRect(rect, radius, radius, bgPaint)

        val clipPath = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(clipPath)
        if (mapBitmap != null) {
            val src = centerCropRect(mapBitmap.width, mapBitmap.height, rect.width(), rect.height())
            val dst = Rect(rect.left.toInt(), rect.top.toInt(), rect.right.toInt(), rect.bottom.toInt())
            canvas.drawBitmap(mapBitmap, src, dst, Paint(Paint.FILTER_BITMAP_FLAG))
        } else if (trackPoints.size >= 2) {
            drawTrackSilhouetteOnCanvas(canvas, rect, trackPoints)
        } else {
            val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = COLOR_TEXT_TERTIARY
                textSize = 30f
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(
                if (uz) "Oʻzbekiston kameralar xaritasi" else "Карта камер и навигатор Узбекистана",
                rect.centerX(),
                rect.centerY() + 10f,
                emptyPaint,
            )
        }
        canvas.restore()
        canvas.drawRoundRect(rect, radius, radius, borderPaint)
    }

    private fun drawTrackSilhouetteOnCanvas(canvas: Canvas, rect: RectF, points: List<GeoPoint>) {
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
        if (!minLat.isFinite()) return

        val midLat = (minLat + maxLat) * 0.5
        val lonScale = cos(Math.toRadians(midLat))
        val spanLat = max(maxLat - minLat, 1e-5)
        val spanLon = max((maxLon - minLon) * lonScale, 1e-5)
        val pad = min(rect.width(), rect.height()) * 0.16f
        val scale = min((rect.width() - pad * 2f) / spanLon, (rect.height() - pad * 2f) / spanLat)

        fun px(p: GeoPoint): Pair<Float, Float> {
            val x = rect.centerX() + (((p.lon - (minLon + maxLon) * 0.5) * lonScale) * scale).toFloat()
            val y = rect.centerY() - ((p.lat - midLat) * scale).toFloat()
            return x to y
        }

        val path = Path()
        val (sx, sy) = px(points.first())
        path.moveTo(sx, sy)
        for (i in 1 until points.size) {
            val (x, y) = px(points[i])
            path.lineTo(x, y)
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_ACCENT
            style = Paint.Style.STROKE
            strokeWidth = 9f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawPath(path, strokePaint)

        val dotWhite = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        val dotStart = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_SUCCESS }
        val dotEnd = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_ACCENT }
        canvas.drawCircle(sx, sy, 13f, dotWhite)
        canvas.drawCircle(sx, sy, 9f, dotStart)
        val (ex, ey) = px(points.last())
        canvas.drawCircle(ex, ey, 13f, dotWhite)
        canvas.drawCircle(ex, ey, 9f, dotEnd)
    }

    private fun drawRatingRingOnCanvas(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        rating: Int,
        uz: Boolean,
    ) {
        val ringColor = when {
            rating >= 85 -> COLOR_SUCCESS
            rating >= 65 -> COLOR_WARNING
            else -> COLOR_DANGER
        }
        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x26FFFFFF
            style = Paint.Style.STROKE
            strokeWidth = 14f
        }
        val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ringColor
            style = Paint.Style.STROKE
            strokeWidth = 14f
            strokeCap = Paint.Cap.ROUND
        }
        val oval = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
        canvas.drawArc(oval, 0f, 360f, false, trackPaint)
        val sweep = (rating.coerceIn(0, 100) / 100f) * 360f
        canvas.drawArc(oval, -90f, sweep, false, arcPaint)

        val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_PRIMARY
            textSize = 54f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            fontFeatureSettings = "tnum"
        }
        val capPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_SECONDARY
            textSize = 20f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(rating.toString(), cx, cy + 12f, numPaint)
        canvas.drawText(if (uz) "reyting" else "рейтинг", cx, cy + 40f, capPaint)
    }

    private fun drawVerdictChip(canvas: Canvas, left: Float, top: Float, text: String, color: Int) {
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = 30f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val textWidth = textPaint.measureText(text)
        val chipH = 62f
        val chipW = min(968f, textWidth + 72f)
        val rect = RectF(left, top, left + chipW, top + chipH)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = COLOR_TILE
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = (color and 0x00FFFFFF) or 0x55000000
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        canvas.drawRoundRect(rect, 31f, 31f, bgPaint)
        canvas.drawRoundRect(rect, 31f, 31f, borderPaint)

        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        canvas.drawCircle(left + 28f, rect.centerY(), 8f, dotPaint)
        canvas.drawText(text, left + 48f, rect.centerY() + 10f, textPaint)
    }

    private fun drawMetricTile(
        canvas: Canvas,
        rect: RectF,
        value: String,
        label: String,
        accentColor: Int,
    ) {
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_TILE }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_BORDER
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        canvas.drawRoundRect(rect, 28f, 28f, bgPaint)
        canvas.drawRoundRect(rect, 28f, 28f, borderPaint)

        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentColor }
        canvas.drawRoundRect(
            RectF(rect.left + 26f, rect.top + 24f, rect.left + 68f, rect.top + 32f),
            4f,
            4f,
            barPaint,
        )

        val valPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_PRIMARY
            textSize = 44f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            fontFeatureSettings = "tnum"
        }
        // Поджимаем шрифт, если строка длинная (например «2 ч 15 мин»)
        while (valPaint.measureText(value) > rect.width() - 48f && valPaint.textSize > 26f) {
            valPaint.textSize -= 2f
        }
        val lblPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_SECONDARY
            textSize = 24f
        }
        canvas.drawText(value, rect.left + 26f, rect.bottom - 62f, valPaint)
        canvas.drawText(label, rect.left + 26f, rect.bottom - 24f, lblPaint)
    }

    private fun drawInstallFooter(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        uz: Boolean,
    ) {
        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_BORDER
            strokeWidth = 2f
        }
        canvas.drawLine(left, top, left + width, top, dividerPaint)

        val host = AppConfig.PUBLIC_WEB_URL
            .removePrefix("https://")
            .removePrefix("http://")
            .trimEnd('/')
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_PRIMARY
            textSize = 30f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val descPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_SECONDARY
            textSize = 24f
        }
        val midY = top + height * 0.56f
        canvas.drawText("RadarMap · $host", left, midY - 10f, titlePaint)
        canvas.drawText(
            if (uz) "Oʻzbekiston kameralar xaritasi va navigatori" else "Карта камер и навигатор Узбекистана",
            left,
            midY + 28f,
            descPaint,
        )

        // Белая плитка с QR-кодом справа
        val qrOuter = (QR_SIDE_PX + QR_PAD_PX * 2).toFloat()
        val qrRect = RectF(
            left + width - qrOuter,
            top + (height - qrOuter) * 0.5f + 8f,
            left + width,
            top + (height - qrOuter) * 0.5f + 8f + qrOuter,
        )
        val whitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        canvas.drawRoundRect(qrRect, 18f, 18f, whitePaint)
        generateQrBitmap(AppConfig.PUBLIC_WEB_URL, QR_SIDE_PX)?.let { qr ->
            val dst = Rect(
                (qrRect.left + QR_PAD_PX).toInt(),
                (qrRect.top + QR_PAD_PX).toInt(),
                (qrRect.right - QR_PAD_PX).toInt(),
                (qrRect.bottom - QR_PAD_PX).toInt(),
            )
            // Без фильтрации — острые квадратные модули QR!
            canvas.drawBitmap(qr, null, dst, Paint().apply { isFilterBitmap = false })
        }
    }

    private fun centerCropRect(srcW: Int, srcH: Int, dstW: Float, dstH: Float): Rect {
        val srcAspect = srcW.toFloat() / max(1, srcH).toFloat()
        val dstAspect = dstW / max(1f, dstH)
        return if (srcAspect > dstAspect) {
            val cropW = (srcH * dstAspect).roundToInt().coerceIn(1, srcW)
            val dx = (srcW - cropW) / 2
            Rect(dx, 0, dx + cropW, srcH)
        } else {
            val cropH = (srcW / dstAspect).roundToInt().coerceIn(1, srcH)
            val dy = (srcH - cropH) / 2
            Rect(0, dy, srcW, dy + cropH)
        }
    }
}

/**
 * Лист предпросмотра шеринг-карточки с переключателем 4:5 / 9:16 и кнопкой «Поделиться».
 */
@Composable
fun SharePreviewSheet(
    subject: ShareCardSubject,
    langCode: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val colors = LocalRadarColors.current
    val scope = rememberCoroutineScope()
    val uz = RadarFormatting.isUzbek(langCode)

    var aspect by remember { mutableStateOf(ShareAspect.FEED_4_5) }
    var mapBitmap by remember(subject) {
        mutableStateOf(
            when (subject) {
                is ShareCardSubject.Period -> subject.mapSnapshot
                is ShareCardSubject.Trip -> subject.mapSnapshot
            },
        )
    }
    var renderedBitmap by remember { mutableStateOf<Bitmap?>(null) }

    // Пробуем получить оффлайн-снимок карты, если ещё не передан
    LaunchedEffect(subject) {
        if (mapBitmap == null) {
            val track = when (subject) {
                is ShareCardSubject.Period -> subject.sampleTrack
                is ShareCardSubject.Trip -> subject.trip.trackPoints.map { GeoPoint(it.lat, it.lon) }
            }
            val markers = when (subject) {
                is ShareCardSubject.Period -> emptyList()
                is ShareCardSubject.Trip -> subject.trip.passed.mapNotNull { it.coordinate }
            }
            if (track.size >= 2) {
                mapBitmap = runCatching {
                    EngineMapSnapshot.captureTrip(
                        context = context,
                        routeTrack = track,
                        widthPx = 968,
                        heightPx = 560,
                        isDark = true,
                        labelLanguage = langCode,
                        markers = markers,
                    )
                }.getOrNull()
            }
        }
    }

    LaunchedEffect(subject, aspect, mapBitmap, langCode) {
        val enriched = when (subject) {
            is ShareCardSubject.Period -> subject.copy(mapSnapshot = mapBitmap)
            is ShareCardSubject.Trip -> subject.copy(mapSnapshot = mapBitmap)
        }
        renderedBitmap = withContext(Dispatchers.Default) {
            ShareCardRenderer.render(enriched, aspect, langCode)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background),
            color = colors.background,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
            ) {
                SheetHeader(
                    title = if (uz) "Ulashish kartochkasi" else "Карточка для соцсетей",
                    subtitle = if (uz) "4:5 lenta yoki 9:16 storis" else "Формат 4:5 для ленты или 9:16 для сторис",
                    onClose = onDismiss,
                )

                RadarSegmentedControl(
                    options = listOf(
                        if (uz) "4:5 · Lenta" else "4:5 · Лента",
                        if (uz) "9:16 · Storis" else "9:16 · Сторис",
                    ),
                    selectedIndex = if (aspect == ShareAspect.FEED_4_5) 0 else 1,
                    onSelect = { idx ->
                        aspect = if (idx == 0) ShareAspect.FEED_4_5 else ShareAspect.STORY_9_16
                    },
                )

                Spacer(Modifier.height(14.dp))

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = renderedBitmap
                    if (bmp != null) {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            border = BorderStroke(1.dp, colors.hairline),
                            shadowElevation = 6.dp,
                            modifier = Modifier
                                .fillMaxWidth(if (aspect == ShareAspect.STORY_9_16) 0.72f else 0.94f)
                                .aspectRatio(aspect.widthPx.toFloat() / aspect.heightPx.toFloat()),
                        ) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = if (uz) "Ulashish kartochkasi" else "Карточка поездки",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(20.dp)),
                            )
                        }
                    } else {
                        CircularProgressIndicator(color = colors.accent)
                    }
                }

                Spacer(Modifier.height(14.dp))

                PrimaryButton(
                    text = if (uz) "Ulashish (PNG)" else "Поделиться (PNG)",
                    enabled = renderedBitmap != null,
                    onClick = {
                        val bmp = renderedBitmap ?: return@PrimaryButton
                        scope.launch {
                            val file = withContext(Dispatchers.IO) {
                                ShareCardRenderer.savePng(context, bmp)
                            }
                            TripExporter.shareFile(
                                context = context,
                                file = file,
                                mimeType = "image/png",
                                chooserTitle = if (uz) "RadarMap kartochkasini ulashish" else "Поделиться карточкой RadarMap",
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/**
 * Диалог выбора формата экспорта периода (CSV / PDF / GPX последней поездки).
 */
@Composable
fun PeriodExportDialog(
    periodTitle: String,
    summary: PeriodSummary,
    trips: List<TripRecord>,
    langCode: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val colors = LocalRadarColors.current
    val scope = rememberCoroutineScope()
    val uz = RadarFormatting.isUzbek(langCode)
    val zone = remember { ZoneId.systemDefault() }
    val latestWithTrack = remember(trips) { trips.firstOrNull { it.hasTrack } }

    Dialog(onDismissRequest = onDismiss) {
        SolidPanel(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 22.dp,
            contentPadding = PaddingValues(18.dp),
        ) {
            SheetHeader(
                title = if (uz) "Maʼlumotlarni eksport qilish" else "Экспорт данных",
                subtitle = periodTitle,
                onClose = onDismiss,
            )

            Text(
                text = if (uz) {
                    "Fayllar qurilmada yaratiladi va faqat siz tanlagan ilovaga yuboriladi."
                } else {
                    "Файлы собираются локально на телефоне и отправляются только туда, куда вы укажете."
                },
                style = RadarTypography.caption,
                color = colors.textSecondary,
            )

            Spacer(Modifier.height(14.dp))

            ExportOptionRow(
                title = "PDF · ${if (uz) "Davr hisoboti (A4)" else "Отчёт периода (A4)"}",
                subtitle = if (uz) "Yakunlar va safarlar jadvali" else "Итоги и таблица поездок для печати",
                icon = "doc",
                iconTone = IconTone.SYSTEM,
                onClick = {
                    scope.launch {
                        val file = withContext(Dispatchers.IO) {
                            TripExporter.exportPeriodPdf(context, periodTitle, summary, trips, langCode)
                        }
                        TripExporter.shareFile(
                            context = context,
                            file = file,
                            mimeType = "application/pdf",
                            chooserTitle = if (uz) "PDF hisobotni ulashish" else "Поделиться PDF-отчётом",
                        )
                        onDismiss()
                    }
                },
            )

            Spacer(Modifier.height(8.dp))

            ExportOptionRow(
                title = "CSV · ${if (uz) "Safarlar jadvali" else "Таблица поездок"}",
                subtitle = if (uz) "${trips.size} ta safar (Excel / Numbers)" else "${trips.size} поездок (Excel / Google Таблицы)",
                icon = "archive",
                iconTone = IconTone.SYSTEM,
                enabled = trips.isNotEmpty(),
                onClick = {
                    scope.launch {
                        val file = withContext(Dispatchers.IO) {
                            TripExporter.exportTripsCsv(context, trips)
                        }
                        TripExporter.shareFile(
                            context = context,
                            file = file,
                            mimeType = "text/csv",
                            chooserTitle = if (uz) "CSV faylni ulashish" else "Поделиться CSV",
                        )
                        onDismiss()
                    }
                },
            )

            if (latestWithTrack != null) {
                Spacer(Modifier.height(8.dp))
                ExportOptionRow(
                    title = "GPX · ${if (uz) "Oxirgi safar treki" else "Трек последней поездки"}",
                    subtitle = RadarFormatting.fullDateTime(latestWithTrack.startedAtEpochSec, langCode, zone),
                    icon = "routeOverview",
                    iconTone = IconTone.ROUTE,
                    onClick = {
                        scope.launch {
                            val file = withContext(Dispatchers.IO) {
                                TripExporter.exportTripGpx(context, latestWithTrack)
                            }
                            TripExporter.shareFile(
                                context = context,
                                file = file,
                                mimeType = "application/gpx+xml",
                                chooserTitle = if (uz) "GPX trekni ulashish" else "Поделиться GPX-треком",
                            )
                            onDismiss()
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun ExportOptionRow(
    title: String,
    subtitle: String,
    icon: String,
    iconTone: IconTone,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = LocalRadarColors.current
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp),
        shape = RoundedCornerShape(14.dp),
        color = colors.quietFill,
        border = BorderStroke(1.dp, colors.hairline),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBadge(
                icon = icon,
                tint = if (enabled) colors.textSecondary else colors.textTertiary,
                size = 30.dp,
                tone = if (enabled) iconTone else null,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = RadarTypography.bodyMedium,
                    color = if (enabled) colors.textPrimary else colors.textTertiary,
                )
                Text(
                    text = subtitle,
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                )
            }
            Spacer(Modifier.width(8.dp))
            RadarUiIcon(
                name = "chevronRight",
                tint = colors.textTertiary,
                size = 13.dp,
                strokeScale = 1.2f,
            )
        }
    }
}
