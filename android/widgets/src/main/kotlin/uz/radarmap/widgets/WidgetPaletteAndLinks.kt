package uz.radarmap.widgets

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.graphics.Color
import androidx.glance.color.ColorProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.AppSettingsState
import uz.radarmap.data.Storage
import java.util.Locale

/**
 * Палитра А «Синий навигатор» для всех виджетов главного экрана (день/ночь).
 * Зеркалит `RadarPalette.Light` и `RadarPalette.Dark` из `:core:designsystem`.
 */
internal object WidgetPalette {
    val surface = ColorProvider(day = Color(0xFFFFFFFF), night = Color(0xFF1F1F1F))
    val background = ColorProvider(day = Color(0xFFF2F1EE), night = Color(0xFF121212))
    val quietFill = ColorProvider(day = Color(0xFFE7E5E0), night = Color(0xFF2B2B2B))
    val textPrimary = ColorProvider(day = Color(0xFF1D1D1B), night = Color(0xFFF2F1EE))
    val textSecondary = ColorProvider(day = Color(0xFF5C5B57), night = Color(0xFFAAA9A4))
    val accent = ColorProvider(day = Color(0xFF0B62D0), night = Color(0xFF5FA2FF))
    val accentFill = ColorProvider(day = Color(0xFF0B62D0), night = Color(0xFF1E5DC4))
    val action = ColorProvider(day = Color(0xFFFFD43B), night = Color(0xFFFFD43B))
    val onAction = ColorProvider(day = Color(0xFF1C1C1E), night = Color(0xFF1C1C1E))
    val danger = ColorProvider(day = Color(0xFFC62828), night = Color(0xFFFF7A70))
    val dangerFill = ColorProvider(day = Color(0xFFC62828), night = Color(0xFFD93025))
    val success = ColorProvider(day = Color(0xFF177A41), night = Color(0xFF4CC27A))
    val white = ColorProvider(day = Color(0xFFFFFFFF), night = Color(0xFFFFFFFF))
}

internal object WidgetSupport {
    private const val SETTINGS_SETTLE_MS = 25L

    /** Создаёт Intent для открытия внутреннего диплинка `radarmap://<host>` с доверенным токеном. */
    suspend fun trustedDeepLinkIntent(context: Context, host: String): Intent {
        val secret = runCatching { Storage(context.applicationContext).internalLinkSecret() }.getOrNull()
        return deepLinkIntent(context, host, secret)
    }

    fun deepLinkIntent(context: Context, host: String, token: String? = null): Intent {
        val uri = if (!token.isNullOrBlank()) {
            "radarmap://$host?t=$token"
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

    /** Безопасно читает снимок `AppSettings` без утечки фоновых корутин. */
    suspend fun loadSettingsSnapshot(context: Context): AppSettingsState {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        return try {
            val settings = AppSettings(context.applicationContext, scope)
            // Барьер гарантирует, что DataStore завершил начальное чтение с диска
            settings.update { /* no-op */ }
            delay(SETTINGS_SETTLE_MS)
            settings.current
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
