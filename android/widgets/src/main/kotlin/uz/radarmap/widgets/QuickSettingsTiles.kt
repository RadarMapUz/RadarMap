package uz.radarmap.widgets

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import uz.radarmap.data.AppSettings
import uz.radarmap.location.DrivingForegroundService
import uz.radarmap.location.DrivingServiceBridge

private const val REQ_TILE_TRIP = 7001
private const val REQ_TILE_REPORT = 7002
private const val REQ_TILE_HOME = 7003
private const val REQ_TILE_WORK = 7004
private const val SOUND_TILE_PREFS = "radarmap_sound_tile_state"
private const val KEY_TILE_MUTED = "muted"

/**
 * Кросс-версионный запуск диплинка `radarmap://<host>` из плитки быстрых настроек
 * с закрытием шторки (API 26–36: `PendingIntent` на Android 14+ / `Intent` на API < 34).
 */
private fun TileService.openDeepLinkAndCollapse(host: String, requestCode: Int) {
    val intent = WidgetSupport.deepLinkIntent(this, host)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        val pendingIntent = PendingIntent.getActivity(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        runCatching { startActivityAndCollapse(pendingIntent) }
    } else {
        @Suppress("DEPRECATION")
        runCatching { startActivityAndCollapse(intent) }
    }
}

private fun Tile.setSubtitleCompat(subtitle: CharSequence?) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        this.subtitle = subtitle
    }
}

/**
 * 1. Плитка быстрых настроек «Поездка»: старт / стоп активной поездки RadarMap.
 */
class TripTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val running = DrivingServiceBridge.isServiceRunning.value || DrivingServiceBridge.isTripActive()
        if (running) {
            DrivingServiceBridge.emitCommand(DrivingServiceBridge.Command.StopTrip)
            DrivingForegroundService.stop(this)
            updateVisual(active = false)
        } else {
            val started = DrivingForegroundService.start(this, DrivingForegroundService.ACTION_START_TRIP)
            if (started) {
                updateVisual(active = true)
            } else {
                // Если нет разрешения на геолокацию или ОС ограничила FGS — открываем приложение
                openDeepLinkAndCollapse("trip", REQ_TILE_TRIP)
            }
        }
    }

    private fun refreshTile() {
        val running = DrivingServiceBridge.isServiceRunning.value || DrivingServiceBridge.isTripActive()
        updateVisual(active = running)
    }

    private fun updateVisual(active: Boolean) {
        val tile = qsTile ?: return
        tile.label = getString(R.string.tile_trip_label)
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.setSubtitleCompat(
            getString(if (active) R.string.tile_trip_active else R.string.tile_trip_idle),
        )
        tile.updateTile()
    }
}

/**
 * 2. Плитка быстрых настроек «Радар!»: мгновенная отметка мобильного радара
 * в активной поездке либо переход в приложение по `radarmap://report`.
 */
class RadarReportTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        val active = DrivingServiceBridge.isServiceRunning.value || DrivingServiceBridge.isTripActive()
        tile.label = getString(R.string.tile_radar_label)
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.setSubtitleCompat(getString(R.string.tile_radar_subtitle))
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        val running = DrivingServiceBridge.isServiceRunning.value || DrivingServiceBridge.isTripActive()
        if (running) {
            sendBroadcast(
                Intent(this, uz.radarmap.location.DrivingNotificationReceiver::class.java).apply {
                    action = DrivingForegroundService.ACTION_REPORT_RADAR
                },
            )
        } else {
            openDeepLinkAndCollapse("report", REQ_TILE_REPORT)
        }
    }
}

/**
 * 3. Плитка быстрых настроек «Звук»: переключение звука/тишины оповещений.
 */
class SoundTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        val muted = isCurrentlyMuted()
        updateVisual(soundOn = !muted)
    }

    override fun onClick() {
        super.onClick()
        val nextMuted = !isCurrentlyMuted()
        saveMutedMirror(nextMuted)

        val running = DrivingServiceBridge.isServiceRunning.value || DrivingServiceBridge.isTripActive()
        if (running) {
            sendBroadcast(
                Intent(this, uz.radarmap.location.DrivingNotificationReceiver::class.java).apply {
                    action = DrivingForegroundService.ACTION_TOGGLE_SOUND
                },
            )
        } else {
            val appCtx = applicationContext
            val job = SupervisorJob()
            val scope = CoroutineScope(job + Dispatchers.IO)
            scope.launch {
                try {
                    AppSettings(appCtx, scope).setSoundEnabled(!nextMuted)
                } finally {
                    job.cancel()
                }
            }
        }
        updateVisual(soundOn = !nextMuted)
    }

    private fun isCurrentlyMuted(): Boolean {
        val running = DrivingServiceBridge.isServiceRunning.value || DrivingServiceBridge.isTripActive()
        return if (running) {
            DrivingServiceBridge.notificationState.value.isMuted
        } else {
            applicationContext
                .getSharedPreferences(SOUND_TILE_PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_TILE_MUTED, false)
        }
    }

    private fun saveMutedMirror(muted: Boolean) {
        applicationContext
            .getSharedPreferences(SOUND_TILE_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_TILE_MUTED, muted)
            .apply()
    }

    private fun updateVisual(soundOn: Boolean) {
        val tile = qsTile ?: return
        tile.label = getString(R.string.tile_sound_label)
        tile.state = if (soundOn) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.setSubtitleCompat(
            getString(if (soundOn) R.string.tile_sound_on else R.string.tile_sound_off),
        )
        tile.updateTile()
    }
}

/**
 * 4. Плитка быстрых настроек «Домой»: быстрый запуск маршрута домой (`radarmap://home`).
 */
class GoHomeTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        tile.label = getString(R.string.tile_go_home_label)
        tile.state = Tile.STATE_INACTIVE
        tile.setSubtitleCompat(getString(R.string.tile_route_subtitle))
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        openDeepLinkAndCollapse("home", REQ_TILE_HOME)
    }
}

/**
 * 5. Плитка быстрых настроек «На работу»: быстрый запуск маршрута на работу (`radarmap://work`).
 */
class GoWorkTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        tile.label = getString(R.string.tile_go_work_label)
        tile.state = Tile.STATE_INACTIVE
        tile.setSubtitleCompat(getString(R.string.tile_route_subtitle))
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        openDeepLinkAndCollapse("work", REQ_TILE_WORK)
    }
}
