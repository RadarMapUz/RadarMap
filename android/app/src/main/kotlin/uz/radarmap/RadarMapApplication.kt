package uz.radarmap

import android.app.Application
import uz.radarmap.auto.CarEnvironmentAccess
import uz.radarmap.data.AppSettings
import uz.radarmap.data.CameraStore
import uz.radarmap.data.CrashReporter
import uz.radarmap.data.FineStore
import uz.radarmap.data.Storage
import uz.radarmap.data.TripStore
import uz.radarmap.data.UserPlacesAndCarStore
import uz.radarmap.location.HeadlessRuntimeProvider
import uz.radarmap.location.LocationEngine
import uz.radarmap.location.ReminderWorker
import uz.radarmap.network.CngService
import uz.radarmap.network.HotspotService
import uz.radarmap.network.NetworkMonitor
import uz.radarmap.network.OfflineRegionService
import uz.radarmap.network.SearchIndexStore
import uz.radarmap.network.TileReleaseStore
import uz.radarmap.network.TrafficService
import uz.radarmap.network.WeatherService

class RadarMapApplication : Application(), CarEnvironmentAccess, HeadlessRuntimeProvider {
    lateinit var environment: AppEnvironment
        private set

    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(
            context = this,
            appVersion = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE.toLong(),
        )
        environment = AppEnvironment(this)
        ensureHeadlessStarted()
        ReminderWorker.schedule(this)
    }

    override fun ensureHeadlessStarted() {
        environment.locationEngine.startObserving()
    }

    override val sharedSettings: AppSettings get() = environment.settings
    override val sharedCameraStore: CameraStore get() = environment.cameraStore
    override val sharedUserStore: UserPlacesAndCarStore get() = environment.userStore
    override val sharedFineStore: FineStore get() = environment.fineStore
    override val sharedTripStore: TripStore get() = environment.tripStore
    override val sharedStorage: Storage get() = environment.storage
    override val sharedWeatherService: WeatherService get() = environment.weatherService

    override val locationEngine: LocationEngine get() = environment.locationEngine
    override val cameraStore: CameraStore get() = environment.cameraStore
    override val settings: AppSettings get() = environment.settings
    override val tripStore: TripStore get() = environment.tripStore
    override val searchIndexStore: SearchIndexStore get() = environment.searchIndexStore
    override val tileReleaseStore: TileReleaseStore get() = environment.tileReleaseStore
    override val trafficService: TrafficService get() = environment.trafficService
    override val cngService: CngService get() = environment.cngService
    override val hotspotService: HotspotService get() = environment.hotspotService
    override val offlineRegionService: OfflineRegionService get() = environment.offlineRegionService
    override val networkMonitor: NetworkMonitor get() = environment.networkMonitor
}
