package uz.radarmap.widgets

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.graphics.Color
import androidx.glance.appwidget.updateAll
import androidx.glance.color.ColorProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.AppSettingsState
import uz.radarmap.data.Storage
import uz.radarmap.domain.CameraType
import uz.radarmap.domain.PeriodSummary
import uz.radarmap.location.HeadlessRuntimeProvider
import java.net.URLEncoder
import java.util.Locale

/**
 * Палитра единого языка дизайна (`docs/design_language.md`, §2.4 & §4.11) для виджетов главного экрана.
 * Зеркалит `RadarPalette.Light` и `RadarPalette.Dark` из `:core:designsystem`.
 */
internal object WidgetPalette {
    val surface = ColorProvider(day = Color(0xFFFFFFFF), night = Color(0xFF1F1F1F))
    val background = ColorProvider(day = Color(0xFFF2F1EE), night = Color(0xFF121212))
    val quietFill = ColorProvider(day = Color(0xFFE7E5E0), night = Color(0xFF2B2B2B))
    val divider = ColorProvider(day = Color(0xFFE0DFDA), night = Color(0xFF333333))
    val textPrimary = ColorProvider(day = Color(0xFF1D1D1B), night = Color(0xFFF2F1EE))
    val textSecondary = ColorProvider(day = Color(0xFF5C5B57), night = Color(0xFFAAA9A4))
    val textTertiary = ColorProvider(day = Color(0xFF706F6A), night = Color(0xFF8C8B86))
    val bar = ColorProvider(day = Color(0xFF5C5B57), night = Color(0xFFAAA9A4))
    val accent = ColorProvider(day = Color(0xFF0B62D0), night = Color(0xFF5FA2FF))
    val accentFill = ColorProvider(day = Color(0xFF0B62D0), night = Color(0xFF1E5DC4))
    val action = ColorProvider(day = Color(0xFFFFD43B), night = Color(0xFFFFD43B))
    val onAction = ColorProvider(day = Color(0xFF1C1C1E), night = Color(0xFF1C1C1E))
    val warning = ColorProvider(day = Color(0xFFD97706), night = Color(0xFFFFB020))
    val danger = ColorProvider(day = Color(0xFFC62828), night = Color(0xFFFF7A70))
    val success = ColorProvider(day = Color(0xFF177A41), night = Color(0xFF4CC27A))
    val white = ColorProvider(day = Color(0xFFFFFFFF), night = Color(0xFFFFFFFF))

    /** Пороги балла вождения (≥75 / ≥60 / <60 — единые с `RadarColors.scoreColor`). */
    fun scoreColor(score: Int) = when {
        score >= 75 -> success
        score >= 60 -> warning
        else -> danger
    }

    fun scoreLevelWord(score: Int, uz: Boolean): String = when {
        score >= 90 -> if (uz) "aʼlo" else "отлично"
        score >= 75 -> if (uz) "yaxshi" else "хорошо"
        score >= 60 -> if (uz) "meʼyorda" else "нормально"
        else -> if (uz) "diqqat" else "есть над чем поработать"
    }

    // --- Вариант D «Яркие камеры» (1:1 с Shared/WidgetPalette.swift и CameraEmblem) ---
    const val CAMERA_FILL_RGB: Long = 0xD93025L
    const val POST_FILL_RGB: Long = 0x7A2FB0L
    const val ACCIDENT_FILL_RGB: Long = 0xC62828L
    const val OTHER_FILL_RGB: Long = 0x007C80L
    const val LIVE_ACTIVE_RGB: Long = 0xFFA000L
    const val LIVE_FADED_RGB: Long = 0x3D4652L
    const val LIVE_ACTIVE_INK_RGB: Long = 0x1C1C1EL
    const val WHITE_INK_RGB: Long = 0xFFFFFFL
    const val LIVE_FADED_BARE_RGB: Long = 0xAEB6C2L
    const val POST_BARE_RGB: Long = 0xA06CE0L
    const val ACCIDENT_BARE_RGB: Long = 0xFF7A70L

    /** Заливка значка камеры вне тревоги (`0xRRGGBB`, зеркало `WidgetPalette.cameraFill`). */
    fun cameraFillRgb(typeRaw: String, active: Boolean = false): Long = when (resolveType(typeRaw)) {
        CameraType.StationaryCamera,
        CameraType.StationaryRadar,
        CameraType.IntelligentRadar,
        -> CAMERA_FILL_RGB
        CameraType.DpsPost -> POST_FILL_RGB
        CameraType.Accident -> ACCIDENT_FILL_RGB
        CameraType.Tripod,
        CameraType.MobileRadar,
        -> if (active) LIVE_ACTIVE_RGB else LIVE_FADED_RGB
        is CameraType.Other -> OTHER_FILL_RGB
    }

    /** Глиф без основы на тёмном фоне (`0xRRGGBB`, зеркало `WidgetPalette.cameraBare`). */
    fun cameraBareRgb(typeRaw: String, active: Boolean = false): Long = when (resolveType(typeRaw)) {
        CameraType.StationaryCamera,
        CameraType.StationaryRadar,
        CameraType.IntelligentRadar,
        -> CAMERA_FILL_RGB
        CameraType.DpsPost -> POST_BARE_RGB
        CameraType.Accident -> ACCIDENT_BARE_RGB
        CameraType.Tripod,
        CameraType.MobileRadar,
        -> if (active) LIVE_ACTIVE_RGB else LIVE_FADED_BARE_RGB
        is CameraType.Other -> OTHER_FILL_RGB
    }

    /** Цвет глифа на заливке типа (`0xRRGGBB`, зеркало `WidgetPalette.cameraGlyph`). */
    fun cameraGlyphRgb(typeRaw: String, active: Boolean = false): Long = when (resolveType(typeRaw)) {
        CameraType.Tripod,
        CameraType.MobileRadar,
        -> if (active) LIVE_ACTIVE_INK_RGB else WHITE_INK_RGB
        else -> WHITE_INK_RGB
    }

    /** Конвертирует 24-битный RGB (`0xRRGGBB`) в непрозрачный Compose [Color]. */
    fun colorFromRgb(rgb: Long): Color = Color(0xFF000000L or (rgb and 0x00FFFFFFL))

    private fun resolveType(typeRaw: String): CameraType = when (typeRaw) {
        "camera.fill" -> CameraType.StationaryCamera
        "speedometer" -> CameraType.StationaryRadar
        "sensor.tag.radiowaves.forward.fill" -> CameraType.IntelligentRadar
        "light.beacon.max.fill" -> CameraType.Tripod
        "dot.radiowaves.left.and.right" -> CameraType.MobileRadar
        "shield.lefthalf.filled" -> CameraType.DpsPost
        "exclamationmark.triangle.fill" -> CameraType.Accident
        "mappin" -> CameraType.Other(typeRaw)
        else -> CameraType.fromRaw(typeRaw)
    }
}

/**
 * Словесный вердикт у камер для виджетов (`docs/design_language.md`, §4.11):
 * без денежных сумм — суммы живут только внутри «Итогов».
 */
internal sealed interface WidgetCameraVerdict {
    data object Clean : WidgetCameraVerdict
    data class Over(val count: Int) : WidgetCameraVerdict

    val isClean: Boolean get() = this is Clean

    fun title(uz: Boolean): String = when (this) {
        Clean -> if (uz) "Kameralarda tezlik oshirilmagan" else "Без превышений у камер"
        is Over -> if (uz) "Jarimali oshirishlar: $count" else "Штрафуемых превышений: $count"
    }

    companion object {
        fun of(summary: PeriodSummary): WidgetCameraVerdict? {
            val judged = summary.cleanPasses + summary.overPasses
            return when {
                summary.overPasses > 0 -> Over(summary.overPasses)
                judged > 0 -> Clean
                else -> null
            }
        }
    }
}

/**
 * Единая точка принудительного обновления всех Glance-виджетов RadarMap
 * (вызывается при завершении поездки, смене языка или адресов Дом / Работа).
 */
object RadarWidgets {
    private val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun refreshAll(context: Context) {
        val appContext = context.applicationContext
        refreshScope.launch {
            refreshAllNow(appContext)
        }
    }

    suspend fun refreshAllNow(context: Context) {
        val appContext = context.applicationContext
        runCatching {
            val snapshot = CommuteRefreshWorker.computeCommuteSnapshot(appContext)
            CommuteCache.save(appContext, snapshot)
        }
        runCatching { StartTripWidget().updateAll(appContext) }
        runCatching { RadarCommuteWidget().updateAll(appContext) }
        runCatching { RadarStatsWidget().updateAll(appContext) }
    }
}

internal object WidgetSupport {
    @Volatile
    private var cachedInternalSecret: String? = null

    private fun resolveStorage(context: Context): Storage =
        (context.applicationContext as? HeadlessRuntimeProvider)?.sharedStorage
            ?: Storage(context.applicationContext)

    /** Прогревает кэш внутреннего секрета диплинков без блокировки главного потока. */
    suspend fun primeInternalSecret(context: Context): String? {
        val secret = runCatching { resolveStorage(context).internalLinkSecret() }.getOrNull()
        if (!secret.isNullOrBlank()) {
            cachedInternalSecret = secret
        }
        return secret
    }

    /** Возвращает готовый доверенный Intent синхронно, если секрет уже прогрет в памяти. */
    fun cachedTrustedDeepLinkIntentOrNull(context: Context, host: String): Intent? {
        val secret = cachedInternalSecret?.takeIf { it.isNotBlank() } ?: return null
        return deepLinkIntent(context, host, secret)
    }

    /** Создаёт Intent для открытия внутреннего диплинка `radarmap://<host>` с доверенным токеном. */
    suspend fun trustedDeepLinkIntent(context: Context, host: String): Intent {
        val secret = cachedInternalSecret?.takeIf { it.isNotBlank() } ?: primeInternalSecret(context)
        return deepLinkIntent(context, host, secret)
    }

    fun deepLinkIntent(context: Context, host: String, token: String? = null): Intent {
        val uri = if (!token.isNullOrBlank()) {
            "radarmap://$host?t=${URLEncoder.encode(token, "UTF-8")}"
        } else {
            "radarmap://$host"
        }
        return Intent(Intent.ACTION_VIEW, Uri.parse(uri)).apply {
            setPackage(context.packageName)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
        }
    }

    /** Безопасно читает актуальный снимок `AppSettings` напрямую через `snapshot()` без искусственных задержек. */
    suspend fun loadSettingsSnapshot(context: Context): AppSettingsState {
        val shared = (context.applicationContext as? HeadlessRuntimeProvider)?.sharedSettings
        if (shared != null) {
            return runCatching { shared.snapshot() }.getOrElse { shared.current }
        }
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        return try {
            AppSettings(context.applicationContext, scope).snapshot()
        } catch (_: Exception) {
            AppSettingsState()
        } finally {
            job.cancel()
        }
    }

    fun languageCode(language: AppLanguage): String = when (language) {
        AppLanguage.UZ -> "uz"
        AppLanguage.RU -> "ru"
        AppLanguage.SYSTEM -> {
            if (Locale.getDefault().language.lowercase(Locale.US).startsWith("uz")) "uz" else "ru"
        }
    }
}
