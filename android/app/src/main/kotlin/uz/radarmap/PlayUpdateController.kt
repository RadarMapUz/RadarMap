package uz.radarmap

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Безопасная обёртка Google Play In-App Updates (`IMMEDIATE` / `FLEXIBLE`).
 *
 * - Никогда не прерывает активную поездку (кроме принудительного `minVersion`).
 * - Полностью безопасна на sideload APK и устройствах Huawei без Google Play (все вызовы в `runCatching`).
 * - Ограничивает гибкий запрос обновления не чаще раза в 72 часа, чтобы не надоедать водителю.
 */
class PlayUpdateController(
    private val activity: ComponentActivity,
) {
    private val appContext: Context = activity.applicationContext
    private val manager: AppUpdateManager? = runCatching { AppUpdateManagerFactory.create(appContext) }.getOrNull()
    private val prefs by lazy { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    private val _isUpdateDownloaded = MutableStateFlow(false)
    val isUpdateDownloaded: StateFlow<Boolean> = _isUpdateDownloaded.asStateFlow()

    private var launcher: ActivityResultLauncher<IntentSenderRequest>? = null
    private var checkedThisSession: Boolean = false

    private val installListener = InstallStateUpdatedListener { state ->
        if (state.installStatus() == InstallStatus.DOWNLOADED) {
            _isUpdateDownloaded.value = true
        }
    }

    fun register() {
        launcher = activity.registerForActivityResult(
            ActivityResultContracts.StartIntentSenderForResult(),
        ) { /* результат обработается через InstallStateUpdatedListener / onResume */ }
        runCatching { manager?.registerListener(installListener) }
    }

    fun unregister() {
        runCatching { manager?.unregisterListener(installListener) }
    }

    fun checkForUpdate(forceImmediate: Boolean, isTripActive: Boolean) {
        val mgr = manager ?: return
        val activeLauncher = launcher ?: return
        if (!forceImmediate && (isTripActive || checkedThisSession)) return
        checkedThisSession = true

        runCatching {
            mgr.appUpdateInfo.addOnSuccessListener { info ->
                handleUpdateInfo(
                    mgr = mgr,
                    launcher = activeLauncher,
                    info = info,
                    forceImmediate = forceImmediate,
                    isTripActive = isTripActive,
                )
            }
        }
    }

    fun onResumeCheck() {
        val mgr = manager ?: return
        val activeLauncher = launcher ?: return
        runCatching {
            mgr.appUpdateInfo.addOnSuccessListener { info ->
                if (info.installStatus() == InstallStatus.DOWNLOADED) {
                    _isUpdateDownloaded.value = true
                } else if (info.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS) {
                    runCatching {
                        mgr.startUpdateFlowForResult(
                            info,
                            activeLauncher,
                            AppUpdateOptions.newBuilder(AppUpdateType.IMMEDIATE).build(),
                        )
                    }
                }
            }
        }
    }

    fun completeUpdate() {
        runCatching { manager?.completeUpdate() }
    }

    private fun handleUpdateInfo(
        mgr: AppUpdateManager,
        launcher: ActivityResultLauncher<IntentSenderRequest>,
        info: AppUpdateInfo,
        forceImmediate: Boolean,
        isTripActive: Boolean,
    ) {
        if (info.installStatus() == InstallStatus.DOWNLOADED) {
            _isUpdateDownloaded.value = true
            return
        }
        if (info.updateAvailability() != UpdateAvailability.UPDATE_AVAILABLE) return

        val nowMs = System.currentTimeMillis()
        val lastPromptMs = prefs.getLong(KEY_LAST_PROMPT_MS, 0L)
        val decision = decideUpdateFlow(
            forceImmediate = forceImmediate,
            isTripActive = isTripActive,
            immediateAllowed = info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE),
            flexibleAllowed = info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE),
            lastPromptEpochMs = lastPromptMs,
            nowEpochMs = nowMs,
        ) ?: return

        prefs.edit().putLong(KEY_LAST_PROMPT_MS, nowMs).apply()
        runCatching {
            mgr.startUpdateFlowForResult(
                info,
                launcher,
                AppUpdateOptions.newBuilder(decision).build(),
            )
        }
    }

    companion object {
        private const val PREFS_NAME = "radarmap_play_update"
        private const val KEY_LAST_PROMPT_MS = "last_flexible_prompt_ms"
        const val FLEXIBLE_COOLDOWN_MS: Long = 72L * 3_600L * 1_000L

        internal fun decideUpdateFlow(
            forceImmediate: Boolean,
            isTripActive: Boolean,
            immediateAllowed: Boolean,
            flexibleAllowed: Boolean,
            lastPromptEpochMs: Long,
            nowEpochMs: Long,
        ): Int? {
            if (forceImmediate) {
                return when {
                    immediateAllowed -> AppUpdateType.IMMEDIATE
                    flexibleAllowed -> AppUpdateType.FLEXIBLE
                    else -> null
                }
            }
            if (isTripActive) return null
            if (!flexibleAllowed) return null
            val elapsed = nowEpochMs - lastPromptEpochMs
            if (lastPromptEpochMs > 0L && elapsed in 0 until FLEXIBLE_COOLDOWN_MS) return null
            return AppUpdateType.FLEXIBLE
        }
    }
}
