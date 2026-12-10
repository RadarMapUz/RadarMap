package uz.radarmap

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import uz.radarmap.designsystem.RadarMapTheme
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSpace
import uz.radarmap.designsystem.RadarTheme
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.widgets.CommuteRefreshWorker

class MainActivity : AppCompatActivity() {

    private val pendingDeepLink = MutableStateFlow<String?>(null)
    private lateinit var playUpdateController: PlayUpdateController

    private val appEnv: AppEnvironment
        get() = (application as RadarMapApplication).environment

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        playUpdateController = PlayUpdateController(this).also { it.register() }
        captureDeepLink(intent)
        lifecycleScope.launch(Dispatchers.IO) {
            CommuteRefreshWorker.scheduleIfWidgetInstalled(applicationContext)
        }

        setContent {
            val env = appEnv
            val uri by pendingDeepLink.collectAsStateWithLifecycle()
            val isTripActive by remember(env) {
                env.locationEngine.tripState.map { it.isActive }.distinctUntilChanged()
            }.collectAsStateWithLifecycle(initialValue = env.locationEngine.tripState.value.isActive)
            val keepScreenOn by remember(env) {
                env.settings.state.map { it.keepScreenOn }.distinctUntilChanged()
            }.collectAsStateWithLifecycle(initialValue = env.settings.current.keepScreenOn)
            val appLanguage by remember(env) {
                env.settings.state.map { it.language }.distinctUntilChanged()
            }.collectAsStateWithLifecycle(initialValue = env.settings.current.language)
            val updateRequired by remember(env) {
                env.remoteConfigService.config.map { it.requiresUpdate(BuildConfig.VERSION_NAME) }.distinctUntilChanged()
            }.collectAsStateWithLifecycle(initialValue = false)
            val isUpdateDownloaded by playUpdateController.isUpdateDownloaded.collectAsStateWithLifecycle()
            var carHandoffShowing by remember { mutableStateOf(false) }
            var daylightMode by remember { mutableStateOf(false) }

            LaunchedEffect(updateRequired, isTripActive) {
                playUpdateController.checkForUpdate(
                    forceImmediate = updateRequired,
                    isTripActive = isTripActive,
                )
            }

            LaunchedEffect(daylightMode, carHandoffShowing) {
                val useLightBars = daylightMode && !carHandoffShowing
                if (useLightBars) {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
                        navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
                    )
                } else {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
                        navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
                    )
                }
            }

            LaunchedEffect(isTripActive, keepScreenOn, carHandoffShowing) {
                if (isTripActive && keepScreenOn && !carHandoffShowing) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            Box(modifier = Modifier.fillMaxSize()) {
                RootScreen(
                    env = env,
                    pendingDeepLinkUri = uri,
                    onDeepLinkConsumed = { pendingDeepLink.value = null },
                    onCarHandoffShowingChanged = { carHandoffShowing = it },
                    onDaylightChanged = { daylightMode = it },
                )

                if (isUpdateDownloaded && !isTripActive && !carHandoffShowing) {
                    val isUz = resolveIsUz(appLanguage)
                    RadarMapTheme(daylight = daylightMode) {
                        val colors = RadarTheme.colors
                        Surface(
                            color = colors.surface,
                            shape = RoundedCornerShape(RadarRadius.cornerPanel),
                            border = androidx.compose.foundation.BorderStroke(1.dp, colors.edgeOverMap),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset)
                                .fillMaxWidth(),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(
                                    start = RadarSpace.edge,
                                    end = RadarSpace.gap,
                                    top = RadarSpace.gap,
                                    bottom = RadarSpace.gap,
                                ),
                            ) {
                                Text(
                                    text = if (isUz) "Yangilanish yuklandi" else "Обновление готово",
                                    style = RadarTypography.body,
                                    color = colors.textPrimary,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = { playUpdateController.completeUpdate() }) {
                                    Text(
                                        text = if (isUz) "Yangilash" else "Обновить",
                                        style = RadarTypography.bodyMedium,
                                        color = colors.accent,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureDeepLink(intent)
    }

    override fun onStart() {
        super.onStart()
        appEnv.onForegroundChanged(true)
    }

    override fun onResume() {
        super.onResume()
        playUpdateController.onResumeCheck()
    }

    override fun onStop() {
        super.onStop()
        appEnv.onForegroundChanged(false)
    }

    override fun onDestroy() {
        playUpdateController.unregister()
        super.onDestroy()
    }

    private fun captureDeepLink(intent: Intent?) {
        val data = intent?.dataString ?: return
        if (data.startsWith("radarmap://", ignoreCase = true)) {
            pendingDeepLink.value = data
        }
    }
}
