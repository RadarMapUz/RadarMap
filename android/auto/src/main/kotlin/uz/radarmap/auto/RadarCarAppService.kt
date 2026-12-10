package uz.radarmap.auto

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.net.Uri
import android.util.Log
import androidx.car.app.AppManager
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.SearchIndex

/**
 * Точка входа Android Auto (`androidx.car.app.CarAppService`, категория `NAVIGATION`).
 */
class RadarCarAppService : CarAppService() {

    override fun createHostValidator(): HostValidator {
        val isDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        return if (isDebuggable) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build()
        }
    }

    override fun onCreateSession(): Session = RadarCarSession()
}

/**
 * Сессия Android Auto: связывает жизненный цикл подключения с [CarSessionBridge],
 * регистрирует [CarSurfaceRenderer] в [AppManager] и открывает корневой [CarNavigationScreen].
 */
class RadarCarSession : Session() {

    private var initialized: Boolean = false
    private var env: CarEnvironmentAccess? = null
    private var surfaceRenderer: CarSurfaceRenderer? = null

    private val sessionLifecycleObserver = object : DefaultLifecycleObserver {
        override fun onCreate(owner: LifecycleOwner) {
            ensureInitialized()
        }

        override fun onDestroy(owner: LifecycleOwner) {
            runCatching {
                carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
            }
            CarSessionBridge.setCarConnected(false)
            surfaceRenderer = null
            env = null
            initialized = false
        }
    }

    init {
        lifecycle.addObserver(sessionLifecycleObserver)
    }

    override fun onCreateScreen(intent: Intent): Screen {
        ensureInitialized()
        val renderer = surfaceRenderer
            ?: CarSurfaceRenderer(carContext, lifecycle, env).also { surfaceRenderer = it }
        handleNavigationIntent(intent)
        return CarNavigationScreen(carContext, renderer, env)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        ensureInitialized()
        handleNavigationIntent(intent)
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        super.onCarConfigurationChanged(newConfiguration)
        CarThemeSource.signal(carContext.isDarkMode)
        surfaceRenderer?.onCarConfigurationChanged()
    }

    private fun ensureInitialized() {
        if (initialized) return
        initialized = true
        CarThemeSource.connect(carContext.isDarkMode)
        CarSessionBridge.setCarConnected(true)

        val resolvedEnv = CarSessionBridge.resolveEnvironment(carContext)
        env = resolvedEnv
        if (resolvedEnv == null) {
            Log.w(TAG, "Application does not implement CarEnvironmentAccess; running in standalone fallback mode")
        } else {
            resolvedEnv.locationEngine.startObserving()
        }

        val renderer = CarSurfaceRenderer(carContext, lifecycle, resolvedEnv)
        surfaceRenderer = renderer
        lifecycle.addObserver(renderer)
        runCatching {
            carContext.getCarService(AppManager::class.java).setSurfaceCallback(renderer)
        }.onFailure { err ->
            Log.e(TAG, "Failed to register CarSurfaceRenderer with AppManager", err)
        }
    }

    /** Обрабатывает голосовые/системные `geo:`-намерения навигации от Android Auto / Google Assistant. */
    private fun handleNavigationIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action
        val data: Uri = intent.data ?: return
        if (action != CarContext.ACTION_NAVIGATE && action != Intent.ACTION_VIEW) return
        if (!data.scheme.equals("geo", ignoreCase = true)) return

        val e = env ?: return
        val ssp = data.schemeSpecificPart.orEmpty()
        val coordsPart = ssp.substringBefore('?')
        val queryPart = ssp.substringAfter('?', "")
        val queryLabel = extractQueryParam(queryPart, "q")

        val parts = coordsPart.split(',')
        if (parts.size >= 2) {
            val lat = parts[0].trim().toDoubleOrNull()
            val lon = parts[1].trim().toDoubleOrNull()
            if (lat != null && lon != null && (lat != 0.0 || lon != 0.0)) {
                val pt = GeoPoint(lat, lon)
                if (pt.isValid) {
                    e.locationEngine.buildRoute(pt, label = queryLabel)
                    return
                }
            }
        }

        if (!queryLabel.isNullOrBlank()) {
            lifecycle.coroutineScope.launch(Dispatchers.Default) {
                val near = e.locationEngine.telemetry.value.coordinate ?: AppConfig.MAP_FALLBACK_CENTER
                e.searchIndexStore.ensureIndexFor(near)
                val idx = e.searchIndexStore.searchIndex.value ?: return@launch
                val ans = idx.search(queryLabel, near = near, streetLimit = 1, venueLimit = 1)
                when (val first = ans.rows.firstOrNull()) {
                    is SearchIndex.Row.Addr -> e.locationEngine.buildRoute(first.address.point, label = first.address.title)
                    is SearchIndex.Row.Place -> e.locationEngine.buildRoute(first.venue.point, label = first.venue.name)
                    null -> Unit
                }
            }
        }
    }

    private fun extractQueryParam(queryString: String, key: String): String? {
        if (queryString.isEmpty()) return null
        for (pair in queryString.split('&')) {
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            if (pair.substring(0, idx) == key) {
                return Uri.decode(pair.substring(idx + 1)).takeIf { it.isNotBlank() }
            }
        }
        return null
    }

    companion object {
        private const val TAG = "RadarCarSession"
    }
}
