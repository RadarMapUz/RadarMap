package uz.radarmap.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import uz.radarmap.domain.AppConfig
import java.util.UUID

private val Context.radarStorageDataStore: DataStore<Preferences> by preferencesDataStore(name = "radarmap_storage")

/**
 * Типизированное системное хранилище (зеркало `RadarMap/Support/Storage.swift`).
 * Хранит ратчеты подписей, ETag, сдвиг часов сервера, 30-дневные анонимные UUID, даты синка.
 */
class Storage(context: Context) {
    private val ds = context.applicationContext.radarStorageDataStore

    object Keys {
        val DB_VERSION = intPreferencesKey("db_version")
        val DB_RELEASE_SIGNED_SEEN = booleanPreferencesKey("db_release_signed_seen")
        val REJECTED_DB = stringPreferencesKey("rejected_db")
        val LAST_SYNC_CHECK = longPreferencesKey("last_sync_check")
        val OVERRIDES_CHECK = longPreferencesKey("overrides_check")
        val OVERRIDES_VERSION = intPreferencesKey("overrides_version")

        val SPEED_LIMITS_SIGNED_SEEN = booleanPreferencesKey("speed_limits_signed_seen")
        val SPEED_LIMITS_SIGNED_VERSION = longPreferencesKey("speed_limits_signed_version_v2")
        val SPEED_LIMITS_LAST_CHECK = longPreferencesKey("speed_limits_last_check")

        val LANE_OVERLAY_VERSION = longPreferencesKey("lane_overlay_version_v2")
        val LANE_OVERLAY_LAST_CHECK = longPreferencesKey("lane_overlay_last_check")

        val ROUTE_GRAPH_VERSION = longPreferencesKey("route_graph_version_v2")
        val ROUTE_GRAPH_LAST_CHECK = longPreferencesKey("route_graph_last_check")

        val ROADS_INDEX_LAST_CHECK = longPreferencesKey("roads_index_last_check")
        val TILE_RELEASE_VERSION = longPreferencesKey("tile_release_version_v2")
        val TILE_RELEASE_LAST_CHECK = longPreferencesKey("tile_release_last_check")

        val REMOTE_CONFIG_LAST_CHECK = longPreferencesKey("remote_config_last_check")
        val HOTSPOTS_LAST_CHECK = longPreferencesKey("hotspots_last_check")

        val SERVER_CLOCK_SKEW_SEC = doublePreferencesKey("server_clock_skew_sec")
        val ETAG_MOBILE = stringPreferencesKey("etag_mobile")
        val ETAG_ROAD = stringPreferencesKey("etag_road")
        val ETAG_CNG = stringPreferencesKey("etag_cng")
        val ETAG_TRAFFIC = stringPreferencesKey("etag_traffic")
        val ETAG_ROAD_WEATHER = stringPreferencesKey("etag_road_weather")
        val ETAG_WEATHER_TODAY = stringPreferencesKey("etag_weather_today")

        val ETA_BOT_USERNAME = stringPreferencesKey("eta_bot_username")
        val ETA_PROBE_AT = longPreferencesKey("eta_probe_at")

        val HAS_COMPLETED_ONBOARDING = booleanPreferencesKey("has_completed_onboarding")
        val WHATS_NEW_EDITION = intPreferencesKey("whats_new_edition")
        val PASSENGER_SESSION_UNTIL = longPreferencesKey("passenger_session_until")
        val INTERNAL_LINK_SECRET = stringPreferencesKey("internal_link_secret")
        val CLEAN_TRIPS_FOR_REVIEW = intPreferencesKey("clean_trips_for_review")
        val REVIEW_PROMPTED_VERSION = stringPreferencesKey("review_prompted_version")
        val LEARNED_CAR_AUDIO_NAMES = stringSetPreferencesKey("learned_car_audio_names")
        val AUTO_BACKUP_MEDIA_URI = stringPreferencesKey("auto_backup_media_uri")
    }

    enum class AnonScope(val idKey: Preferences.Key<String>, val rotatedKey: Preferences.Key<Long>) {
        MOBILE(stringPreferencesKey("anon_mobile_id"), longPreferencesKey("anon_mobile_rot")),
        FEEDBACK(stringPreferencesKey("anon_feedback_id"), longPreferencesKey("anon_feedback_rot")),
        METRICS(stringPreferencesKey("anon_metrics_id"), longPreferencesKey("anon_metrics_rot")),
    }

    suspend fun <T> get(key: Preferences.Key<T>): T? = ds.data.map { it[key] }.first()

    suspend fun <T> getOrDefault(key: Preferences.Key<T>, default: T): T =
        ds.data.map { it[key] ?: default }.first()

    suspend fun <T> set(key: Preferences.Key<T>, value: T) {
        ds.edit { it[key] = value }
    }

    suspend fun <T> remove(key: Preferences.Key<T>) {
        ds.edit { it.remove(key) }
    }

    /** Три изолированных анонимных UUID с авторотацией каждые 30 дней (`Storage.anonymousID`). */
    suspend fun anonymousId(scope: AnonScope, nowEpochSec: Long = System.currentTimeMillis() / 1000L): String {
        val prefs = ds.data.first()
        val current = prefs[scope.idKey]
        val rotatedAt = prefs[scope.rotatedKey] ?: 0L
        if (!current.isNullOrEmpty() && (nowEpochSec - rotatedAt) in 0 until AppConfig.ANONYMOUS_ID_ROTATE_SECONDS) {
            return current
        }
        val fresh = UUID.randomUUID().toString().lowercase()
        ds.edit {
            it[scope.idKey] = fresh
            it[scope.rotatedKey] = nowEpochSec
        }
        return fresh
    }

    /** 122-битный токен для защиты внутренних `radarmap://` deep-ссылок (`TripLink`). */
    suspend fun internalLinkSecret(): String {
        val existing = get(Keys.INTERNAL_LINK_SECRET)
        if (!existing.isNullOrEmpty()) return existing
        val fresh = UUID.randomUUID().toString()
        set(Keys.INTERNAL_LINK_SECRET, fresh)
        return fresh
    }

    /** Сглаживание сдвига часов сервера по HTTP `Date` (принимается в диапазоне 5с..24ч). */
    suspend fun recordServerDate(serverEpochSec: Long, nowEpochSec: Long = System.currentTimeMillis() / 1000L) {
        val rawSkew = (serverEpochSec - nowEpochSec).toDouble()
        if (kotlin.math.abs(rawSkew) < 5.0 || kotlin.math.abs(rawSkew) > 86_400.0) return
        val prev = get(Keys.SERVER_CLOCK_SKEW_SEC)
        val smoothed = if (prev == null) rawSkew else prev * 0.7 + rawSkew * 0.3
        set(Keys.SERVER_CLOCK_SKEW_SEC, smoothed)
    }

    suspend fun serverClockSkewSec(): Long = (get(Keys.SERVER_CLOCK_SKEW_SEC) ?: 0.0).toLong()
}
