package uz.radarmap.data

import android.content.Context
import android.os.Build
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.PrintWriter
import java.io.Writer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Анонимный отчёт о неперехваченном падении (нулевой сторонний SDK, zero-PII).
 * Хранится локально в `filesDir` не дольше 7 дней и при следующем запуске отправляется
 * на собственный VPS (`/api/metrics`, `kind = "diagnostic"`).
 */
@Serializable
data class CrashReport(
    val appVersion: String,
    val versionCode: Long,
    val sdkInt: Int,
    val manufacturer: String,
    val model: String,
    val abi: String,
    val threadName: String,
    val timestampSec: Long,
    val exceptionClass: String,
    val message: String,
    val stackTrace: String,
)

/**
 * Privacy-first перехватчик неперехваченных исключений:
 * - идемпотентная установка (`AtomicBoolean`), обязательное делегирование предыдущему handler в `finally`;
 * - вычищает координаты, телефоны, email и секретные токены ДО записи на диск;
 * - жёсткий потолок размера (<= 16 КБ UTF-8 JSON) и синхронная атомарная запись без корутин;
 * - автоматическое удаление устаревших отчётов старше 7 дней (`604_800` сек).
 */
object CrashReporter {
    const val PENDING_FILE_NAME: String = "pending_crash.json"
    const val LAST_FILE_NAME: String = "last_crash.json"
    const val MAX_AGE_SECONDS: Long = 604_800L // 7 days
    const val MAX_MESSAGE_CHARS: Int = 300
    const val MAX_STACK_TRACE_CHARS: Int = 12_000
    const val MAX_REPORT_JSON_BYTES: Int = 16 * 1024 // 16 KB
    private const val MAX_RAW_CAPTURE_CHARS: Int = 64 * 1024
    private const val SUMMARY_STACK_FRAMES: Int = 15
    private const val MAX_SUMMARY_CHARS: Int = 1_500

    private val installed = AtomicBoolean(false)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val bearerRegex = Regex("(?i)\\bBearer\\s+[A-Za-z0-9_\\-\\.]{8,}")
    private val secretParamRegex = Regex("(?i)(?<![A-Za-z0-9])(token|secret|key|t)=[A-Za-z0-9_\\-\\.%]{8,}")
    private val secretJsonRegex = Regex("(?i)\"(token|secret|key)\"\\s*:\\s*\"[A-Za-z0-9_\\-\\.]{8,}\"")
    private val emailRegex = Regex("[\\w.%+-]+@[\\w.-]+\\.[A-Za-z]{2,}")
    private val coordRegex = Regex("(?<![A-Za-z0-9_.])-?\\d{1,3}\\.\\d{4,}\\b")
    private val phoneRegex = Regex("(?<![A-Za-z0-9_.])(?:\\(\\d{2,4}\\)[\\- \\t]?|\\+?\\d)[\\d\\- \\t\\(\\)]{6,}\\d(?![A-Za-z0-9_.])")

    /**
     * Удаляет потенциальные персональные и чувствительные данные (токены, email,
     * координаты, номера телефонов) и безопасно обрезает строку до [maxChars].
     */
    @JvmOverloads
    fun sanitize(raw: String, maxChars: Int = MAX_STACK_TRACE_CHARS): String {
        if (raw.isEmpty() || maxChars <= 0) return ""
        var cleaned = raw
        cleaned = bearerRegex.replace(cleaned, "Bearer <redacted>")
        cleaned = secretParamRegex.replace(cleaned) { m -> "${m.groupValues[1]}=<redacted>" }
        cleaned = secretJsonRegex.replace(cleaned) { m -> "\"${m.groupValues[1]}\":\"<redacted>\"" }
        cleaned = emailRegex.replace(cleaned, "<email>")
        cleaned = coordRegex.replace(cleaned, "<coord>")
        cleaned = phoneRegex.replace(cleaned) { m ->
            val v = m.value
            val digits = v.count { it.isDigit() }
            val balancedParens = v.count { it == '(' } == v.count { it == ')' }
            if (digits >= 9 && balancedParens) "<phone>" else v
        }
        return truncateCleanly(cleaned, maxChars)
    }

    /**
     * Идемпотентно устанавливает глобальный `UncaughtExceptionHandler`.
     * Пишет очищенный отчёт синхронно и атомарно в `pending_crash.json` и `last_crash.json`,
     * после чего гарантированно передаёт исключение предыдущему обработчику.
     */
    fun install(context: Context, appVersion: String, versionCode: Long) {
        if (!installed.compareAndSet(false, true)) return
        val appCtx = context.applicationContext ?: context
        val filesDir = runCatching { appCtx.filesDir }.getOrNull()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val dir = filesDir ?: runCatching { appCtx.filesDir }.getOrNull()
                if (dir != null) {
                    captureAndSave(
                        filesDir = dir,
                        appVersion = appVersion,
                        versionCode = versionCode,
                        thread = thread,
                        throwable = throwable,
                    )
                }
            } catch (_: Throwable) {
                // Никогда не мешаем системному завершению процесса при падении
            } finally {
                previous?.uncaughtException(thread, throwable)
            }
        }
    }

    /** Читает ожидающий отправки отчёт; автоматически удаляет и возвращает `null`, если старше 7 дней. */
    fun readPendingCrash(
        context: Context,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
    ): CrashReport? = runCatching {
        val dir = (context.applicationContext ?: context).filesDir ?: return@runCatching null
        readPendingCrash(File(dir, PENDING_FILE_NAME), nowEpochSec)
    }.getOrNull()

    /** Удаляет `pending_crash.json` после успешной отправки на сервер. */
    fun clearPendingCrash(context: Context) {
        runCatching {
            val dir = (context.applicationContext ?: context).filesDir ?: return@runCatching
            clearPendingCrash(File(dir, PENDING_FILE_NAME))
        }
    }

    /** Возвращает `true`, если есть свежий (<= 7 дней) последний отчёт для прикрепления к обратной связи. */
    fun hasLastCrash(
        context: Context,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
    ): Boolean = runCatching {
        val dir = (context.applicationContext ?: context).filesDir ?: return@runCatching false
        hasLastCrash(File(dir, LAST_FILE_NAME), nowEpochSec)
    }.getOrDefault(false)

    /**
     * Возвращает краткую читаемую сводку последнего падения (класс исключения, Android SDK,
     * модель устройства, версия приложения, верхние ~15 кадров стека — без PII) для Feedback.
     */
    fun readLastCrashSummary(
        context: Context,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
    ): String? = runCatching {
        val dir = (context.applicationContext ?: context).filesDir ?: return@runCatching null
        readLastCrashSummary(File(dir, LAST_FILE_NAME), nowEpochSec)
    }.getOrNull()

    /** Удаляет локальную копию последнего падения (`last_crash.json`). */
    fun clearLastCrash(context: Context) {
        runCatching {
            val dir = (context.applicationContext ?: context).filesDir ?: return@runCatching
            clearLastCrash(File(dir, LAST_FILE_NAME))
        }
    }

    // --- Internal File-based overloads for JVM unit tests ---

    internal fun captureAndSave(
        filesDir: File,
        appVersion: String,
        versionCode: Long,
        thread: Thread,
        throwable: Throwable,
        timestampSec: Long = System.currentTimeMillis() / 1000L,
    ): CrashReport {
        val report = buildReport(
            appVersion = appVersion,
            versionCode = versionCode,
            thread = thread,
            throwable = throwable,
            timestampSec = timestampSec,
        )
        saveCrashReport(
            pendingFile = File(filesDir, PENDING_FILE_NAME),
            lastFile = File(filesDir, LAST_FILE_NAME),
            report = report,
        )
        return report
    }

    internal fun buildReport(
        appVersion: String,
        versionCode: Long,
        thread: Thread,
        throwable: Throwable,
        timestampSec: Long = System.currentTimeMillis() / 1000L,
        sdkInt: Int = safeSdkInt(),
        manufacturer: String = safeManufacturer(),
        model: String = safeModel(),
        abi: String = safePrimaryAbi(),
    ): CrashReport {
        val rawStack = captureStackTrace(throwable)
        val rawMessage = throwable.message.orEmpty()
        val rawReport = CrashReport(
            appVersion = sanitize(appVersion, 64),
            versionCode = versionCode,
            sdkInt = sdkInt,
            manufacturer = sanitize(manufacturer, 64),
            model = sanitize(model, 64),
            abi = sanitize(abi, 32),
            threadName = sanitize(thread.name.orEmpty(), 64),
            timestampSec = timestampSec,
            exceptionClass = sanitize(throwable.javaClass.name, 128),
            message = sanitize(rawMessage, MAX_MESSAGE_CHARS),
            stackTrace = sanitize(rawStack, MAX_STACK_TRACE_CHARS),
        )
        return capReportToJsonLimit(rawReport, MAX_REPORT_JSON_BYTES).first
    }

    internal fun encodeCappedJson(
        report: CrashReport,
        maxBytes: Int = MAX_REPORT_JSON_BYTES,
    ): ByteArray = capReportToJsonLimit(report, maxBytes).second

    internal fun saveCrashReport(
        pendingFile: File,
        lastFile: File,
        report: CrashReport,
    ) {
        val bytes = encodeCappedJson(report, MAX_REPORT_JSON_BYTES)
        runCatching { JsonFile.writeAtomic(pendingFile, bytes) }
        runCatching { JsonFile.writeAtomic(lastFile, bytes) }
    }

    internal fun readPendingCrash(
        pendingFile: File,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
    ): CrashReport? = readCrashFile(pendingFile, nowEpochSec)

    internal fun clearPendingCrash(pendingFile: File) {
        runCatching { if (pendingFile.exists()) pendingFile.delete() }
    }

    internal fun hasLastCrash(
        lastFile: File,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
    ): Boolean = readCrashFile(lastFile, nowEpochSec) != null

    internal fun readLastCrashSummary(
        lastFile: File,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
    ): String? {
        val report = readCrashFile(lastFile, nowEpochSec) ?: return null
        return runCatching { formatCrashSummary(report) }.getOrNull()
    }

    internal fun clearLastCrash(lastFile: File) {
        runCatching { if (lastFile.exists()) lastFile.delete() }
    }

    internal fun formatCrashSummary(
        report: CrashReport,
        maxFrames: Int = SUMMARY_STACK_FRAMES,
    ): String {
        val mfg = sanitize(report.manufacturer, 48).trim()
        val mdl = sanitize(report.model, 48).trim()
        val device = when {
            mfg.isNotEmpty() && mdl.isNotEmpty() && !mdl.startsWith(mfg, ignoreCase = true) -> "$mfg $mdl"
            mdl.isNotEmpty() -> mdl
            mfg.isNotEmpty() -> mfg
            else -> "unknown"
        }
        val appVer = sanitize(report.appVersion, 32).trim().ifEmpty { "unknown" }
        val abiPart = sanitize(report.abi, 32).trim()
        val excClass = sanitize(report.exceptionClass, 128).trim().ifEmpty { "UnknownException" }
        val excMsg = sanitize(report.message, 200).trim()
        val thread = sanitize(report.threadName, 48).trim()

        val allLines = sanitize(report.stackTrace, MAX_STACK_TRACE_CHARS)
            .lineSequence()
            .map { it.trimEnd() }
            .filter { it.isNotEmpty() }
            .toList()

        val keptLines = ArrayList<String>(maxFrames + 4)
        var framesCount = 0
        for (line in allLines) {
            val isFrame = line.trimStart().startsWith("at ")
            if (isFrame) {
                if (framesCount >= maxFrames) break
                framesCount++
            }
            keptLines.add(line)
            if (keptLines.size >= maxFrames + 4) break
        }

        val sb = StringBuilder(512)
        sb.append("--- Crash Diagnostic ---\n")
        sb.append("App: ").append(appVer).append(" (").append(report.versionCode).append(")\n")
        sb.append("Android SDK: ").append(report.sdkInt)
        if (abiPart.isNotEmpty()) sb.append(" (").append(abiPart).append(')')
        sb.append('\n')
        sb.append("Device: ").append(device).append('\n')
        if (thread.isNotEmpty()) sb.append("Thread: ").append(thread).append('\n')
        sb.append("Exception: ").append(excClass)
        if (excMsg.isNotEmpty()) sb.append(": ").append(excMsg)
        if (keptLines.isNotEmpty()) {
            sb.append('\n')
            for (line in keptLines) {
                sb.append(line).append('\n')
            }
            val omitted = allLines.size - keptLines.size
            if (omitted > 0) {
                sb.append("... (+").append(omitted).append(" lines)")
            }
        }
        return sanitize(sb.toString().trimEnd(), maxChars = MAX_SUMMARY_CHARS)
    }

    private fun readCrashFile(file: File, nowEpochSec: Long): CrashReport? = runCatching {
        if (!file.isFile) return@runCatching null
        val bytes = JsonFile.readBytesOrNull(file) ?: return@runCatching null
        if (bytes.isEmpty() || bytes.size > MAX_REPORT_JSON_BYTES * 2) {
            runCatching { file.delete() }
            return@runCatching null
        }
        val decoded = try {
            json.decodeFromString(CrashReport.serializer(), bytes.toString(Charsets.UTF_8))
        } catch (_: Exception) {
            runCatching { file.delete() }
            return@runCatching null
        }
        if (decoded.timestampSec <= 0L || (nowEpochSec - decoded.timestampSec) > MAX_AGE_SECONDS) {
            runCatching { file.delete() }
            return@runCatching null
        }
        sanitizeReportFields(decoded)
    }.getOrNull()

    private fun sanitizeReportFields(report: CrashReport): CrashReport = report.copy(
        appVersion = sanitize(report.appVersion, 64),
        manufacturer = sanitize(report.manufacturer, 64),
        model = sanitize(report.model, 64),
        abi = sanitize(report.abi, 32),
        threadName = sanitize(report.threadName, 64),
        exceptionClass = sanitize(report.exceptionClass, 128),
        message = sanitize(report.message, MAX_MESSAGE_CHARS),
        stackTrace = sanitize(report.stackTrace, MAX_STACK_TRACE_CHARS),
    )

    private fun capReportToJsonLimit(
        report: CrashReport,
        maxBytes: Int,
    ): Pair<CrashReport, ByteArray> {
        var current = sanitizeReportFields(report)
        var bytes = json.encodeToString(CrashReport.serializer(), current).toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxBytes) return current to bytes

        var stackLimit = current.stackTrace.length
        while (bytes.size > maxBytes && stackLimit > 0) {
            val excess = bytes.size - maxBytes
            val drop = maxOf(excess, stackLimit / 4).coerceAtLeast(1)
            stackLimit = (stackLimit - drop).coerceAtLeast(0)
            current = current.copy(stackTrace = truncateCleanly(current.stackTrace, stackLimit))
            bytes = json.encodeToString(CrashReport.serializer(), current).toByteArray(Charsets.UTF_8)
        }

        var msgLimit = current.message.length
        while (bytes.size > maxBytes && msgLimit > 0) {
            val excess = bytes.size - maxBytes
            val drop = maxOf(excess, msgLimit / 4).coerceAtLeast(1)
            msgLimit = (msgLimit - drop).coerceAtLeast(0)
            current = current.copy(message = truncateCleanly(current.message, msgLimit))
            bytes = json.encodeToString(CrashReport.serializer(), current).toByteArray(Charsets.UTF_8)
        }

        return current to bytes
    }

    private fun captureStackTrace(throwable: Throwable): String {
        val writer = BoundedStringWriter(MAX_RAW_CAPTURE_CHARS)
        PrintWriter(writer).use { pw ->
            throwable.printStackTrace(pw)
            pw.flush()
        }
        return writer.toString()
    }

    private fun truncateCleanly(text: String, maxChars: Int): String {
        if (maxChars <= 0) return ""
        if (text.length <= maxChars) return text
        val suffix = if (maxChars >= 32) "...<truncated>" else ""
        var cut = (maxChars - suffix.length).coerceAtLeast(0)
        if (cut > 0 && cut < text.length && Character.isHighSurrogate(text[cut - 1])) {
            cut -= 1
        }
        return text.substring(0, cut) + suffix
    }

    private class BoundedStringWriter(private val limit: Int) : Writer() {
        private val sb = StringBuilder(minOf(limit, 4096))

        override fun write(cbuf: CharArray, off: Int, len: Int) {
            val remaining = limit - sb.length
            if (remaining <= 0 || len <= 0) return
            sb.append(cbuf, off, minOf(len, remaining))
        }

        override fun flush() = Unit
        override fun close() = Unit
        override fun toString(): String = sb.toString()
    }

    private fun safeSdkInt(): Int = runCatching { Build.VERSION.SDK_INT }.getOrDefault(0)
    private fun safeManufacturer(): String = runCatching { Build.MANUFACTURER }.getOrNull()?.trim().orEmpty()
    private fun safeModel(): String = runCatching { Build.MODEL }.getOrNull()?.trim().orEmpty()
    private fun safePrimaryAbi(): String =
        runCatching { Build.SUPPORTED_ABIS?.firstOrNull() }.getOrNull()?.trim().orEmpty()
}
