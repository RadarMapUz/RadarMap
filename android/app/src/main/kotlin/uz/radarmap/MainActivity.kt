package uz.radarmap

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import uz.radarmap.widgets.CommuteRefreshWorker

class MainActivity : AppCompatActivity() {

    private val pendingDeepLink = MutableStateFlow<String?>(null)

    private val appEnv: AppEnvironment
        get() = (application as RadarMapApplication).environment

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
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
            var carHandoffShowing by remember { mutableStateOf(false) }
            var daylightMode by remember { mutableStateOf(false) }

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

            RootScreen(
                env = env,
                pendingDeepLinkUri = uri,
                onDeepLinkConsumed = { pendingDeepLink.value = null },
                onCarHandoffShowingChanged = { carHandoffShowing = it },
                onDaylightChanged = { daylightMode = it },
            )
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

    override fun onStop() {
        super.onStop()
        appEnv.onForegroundChanged(false)
    }

    private fun captureDeepLink(intent: Intent?) {
        val data = intent?.dataString ?: return
        if (data.startsWith("radarmap://", ignoreCase = true)) {
            pendingDeepLink.value = data
        }
    }
}
