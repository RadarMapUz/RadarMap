package uz.radarmap.domain

/**
 * Единый реестр констант RadarMap (зеркало `RadarMap/Support/AppConfig.swift`).
 * Магические числа в коде запрещены — все параметры живут здесь с пояснением.
 */
object AppConfig {
    // --- Сеть и базовые URL ---
    const val SYNC_BASE_URL: String = "https://radarmap.uz/radarmap"
    const val OSRM_BASE_URL: String = "https://radarmap.uz/radarmap/osrm"
    const val PUBLIC_WEB_URL: String = "https://radarmap.uz/"
    const val FINE_CHECK_URL: String = "https://my.gov.uz/"
    const val PRIVACY_POLICY_URL: String = "https://radarmap.uz/privacy.html"

    /** Корень доверия OTA-данных (Ed25519, 32 raw-байта в стандартном Base64). */
    const val OTA_PUBLIC_KEY_B64: String = "hVUkkufZ7JEFX1RUS9gOYVOpZVYdjywZZW43rUMZYqs="

    /** Пути на сервере (относительно SYNC_BASE_URL). */
    const val CAMERA_OVERRIDES_PATH: String = "overrides.json"
    const val REMOTE_CONFIG_PATH: String = "config.json"
    const val SPEED_LIMITS_INDEX_PATH: String = "speed_limits_index.json"
    const val ROADS_INDEX_V2_PATH: String = "roads_index_v2.json"
    const val ROADS_INDEX_V1_PATH: String = "roads_index.json"
    const val ROUTE_GRAPH_INDEX_PATH: String = "routes/route_graph_index.json"
    const val LANES_INDEX_PATH: String = "lanes/lanes_index.json"
    const val REGIONS_CATALOG_PATH: String = "regions.json"
    const val TILES_ROOT_PATH: String = "tiles_root.json"
    const val HOTSPOTS_PATH: String = "hotspots.json"
    const val TILE_SERVER_PROBE_PATH: String = "version.json"

    // --- Географические границы Узбекистана ---
    const val UZ_MIN_LAT: Double = 37.0
    const val UZ_MAX_LAT: Double = 45.8
    const val UZ_MIN_LON: Double = 55.8
    const val UZ_MAX_LON: Double = 73.3
    val MAP_FALLBACK_CENTER = GeoPoint(41.3111, 69.2797) // Ташкент

    fun isInsideUzbekistan(lat: Double, lon: Double): Boolean =
        lat in UZ_MIN_LAT..UZ_MAX_LAT && lon in UZ_MIN_LON..UZ_MAX_LON

    // --- Безопасность, лимиты файлов и правки ---
    const val OVERRIDE_MAX_HIDDEN_SHARE: Double = 0.05
    const val OVERRIDE_MAX_MOVED_SHARE: Double = 0.03
    const val OVERRIDE_MAX_MOVE_METERS: Double = 500.0
    const val DB_VERSION_MAX_UNSIGNED_JUMP: Int = 20
    const val DB_ACCEPT_UNSIGNED_VERSION: Boolean = true
    const val SPEED_LIMITS_MAX_BYTES: Int = 40_000_000
    const val SPEED_LIMITS_ACCEPT_UNSIGNED: Boolean = true
    const val PLAUSIBLE_SPEED_LIMIT_MIN: Int = 20
    const val PLAUSIBLE_SPEED_LIMIT_MAX: Int = 150
    const val ROUTE_GRAPH_MAX_BYTES: Int = 16_000_000
    const val LANE_OVERLAY_MAX_BYTES: Int = 8_000_000
    const val LANE_OVERLAY_MAX_JUNCTIONS: Int = 50_000
    const val LANE_OVERLAY_DEFAULT_TOLERANCE: Double = 30.0
    const val LANE_OVERLAY_MAX_TOLERANCE: Double = 45.0
    const val LANE_OVERLAY_MAX_LANES: Int = 8
    const val LANE_OVERLAY_MATCH_METERS: Double = 25.0
    const val LANE_OVERLAY_GRID_DEGREES: Double = 0.005
    const val LANE_PROBE_SEARCH_METERS: Double = 250.0
    const val LANE_PROBE_ON_PATH_METERS: Double = 30.0
    const val LANE_APPROACH_MIN_METERS: Double = 15.0
    const val LANE_APPROACH_BEARING_METERS: Double = 30.0
    const val REMOTE_CONFIG_MAX_AGE_SECONDS: Long = 7 * 24 * 3600L
    const val REMOTE_CONFIG_POLL_MIN_SECONDS: Double = 30.0
    const val REMOTE_CONFIG_POLL_MAX_SECONDS: Double = 3600.0

    // --- Оповещения, GPS и геозоны ---
    const val ALERT_RADIUS_METERS: Double = 400.0
    /** На Android доступно 100 геозон (1 слот держим под охранную геозону перенарезки). */
    const val MAX_MONITORED_CAMERA_GEOFENCES: Int = 99
    const val RETILE_DISTANCE_METERS: Double = 1500.0
    const val RETILE_MIN_DISTANCE_METERS: Double = 300.0
    const val TRACKED_CAMERAS_LIMIT: Int = 150
    const val ALERT_LEAD_TIME_SECONDS: Double = 22.0
    const val ALERT_LEAD_TIME_HIGHWAY_SECONDS: Double = 29.0
    const val ALERT_LEAD_RAMP_FROM_KMH: Double = 80.0
    const val ALERT_LEAD_RAMP_TO_KMH: Double = 100.0
    const val MAX_DYNAMIC_RADIUS_METERS: Double = 1500.0
    const val ALERT_EXIT_HYSTERESIS_METERS: Double = 80.0
    val TRACKED_COVERAGE_METERS: Double get() = MAX_DYNAMIC_RADIUS_METERS + ALERT_EXIT_HYSTERESIS_METERS
    const val ALERT_LEVEL_2_SHARE: Double = 0.6
    const val ALERT_LEVEL_3_SHARE: Double = 0.3
    const val ALERT_PASSED_BEHIND_METERS: Double = 40.0
    const val ALERT_PASSED_AHEAD_METERS: Double = 40.0
    const val ALERT_PASSED_CONFIRM_FIXES: Int = 2
    const val ALERT_TRAVERSE_METERS: Double = 90.0
    const val VOICE_MIN_SPEED_KMH: Double = 20.0
    const val VOICE_GROUP_METERS: Double = 150.0

    // --- Адаптивный GPS ---
    const val GPS_PRECISE_APPROACH_METERS: Double = 500.0
    const val GPS_MID_APPROACH_METERS: Double = 1500.0
    const val GPS_IDLE_AFTER_SECONDS: Double = 20.0
    const val GPS_STANDSTILL_SPEED_KMH: Double = 3.0
    const val GPS_STANDSTILL_NEAR_CAMERA_METERS: Double = 150.0

    // --- LocationFilter ---
    const val MAX_HORIZONTAL_ACCURACY_METERS: Double = 65.0
    const val MAX_FIX_AGE_SECONDS: Double = 10.0
    const val COURSE_MAX_ACCURACY_DEGREES: Double = 25.0
    const val DERIVED_COURSE_MIN_METERS: Double = 12.0
    const val DERIVED_COURSE_ACCURACY_FACTOR: Double = 1.0
    const val DERIVED_COURSE_MAX_SECONDS: Double = 5.0
    const val DERIVED_COURSE_ANCHOR_LIMIT: Int = 10
    const val COURSE_HOLD_SECONDS: Double = 2.0
    const val COURSE_REPEAT_MAX_SECONDS: Double = 0.5
    const val COURSE_REPEAT_MOVE_SHARE: Double = 0.5
    const val COURSE_HOLD_MAX_TURN_DEGREES: Double = 45.0
    const val MAX_SPEED_ACCURACY_MPS: Double = 5.0
    const val MAX_PLAUSIBLE_SPEED_MPS: Double = 90.0
    const val MAX_PLAUSIBLE_JUMP_METERS: Double = 100.0
    const val JUMP_CHECK_MAX_SECONDS: Double = 30.0
    const val COURSE_PROOF_MAX_ACCURACY_METERS: Double = 25.0
    const val GPS_STALE_SECONDS: Double = 8.0
    const val STALE_WATCHDOG_MIN_SPEED_KMH: Double = 20.0
    const val STALE_WATCHDOG_SLACK: Double = 2.5
    const val STALE_WATCHDOG_MAX_SECONDS: Double = 30.0

    // --- Гейты и коридор дороги ---
    val MINOR_SNAP_ROAD_CLASSES: Set<String> = setOf("service", "track", "living_street")
    const val DIRECTIONAL_MIN_SPEED_KMH: Double = 10.0
    const val DIRECTION_AHEAD_DEAD_ZONE: Double = 40.0
    const val LANE_WIDTH_METERS: Double = 3.5
    const val ROAD_POSITION_SLACK_METERS: Double = 8.0
    const val CAMERA_DIRECTION_MAX_ANGLE: Double = 100.0
    const val CAMERA_AXIS_MAX_ANGLE: Double = 55.0
    const val ROAD_SHAPE_MIN_TOLERANCE_METERS: Double = 10.0
    const val DIVIDED_ROAD_SPAN_METERS: Double = 60.0
    const val CORRIDOR_NEAR_FIELD_METERS: Double = 150.0
    const val CORRIDOR_MIN_NEAR_METERS: Double = 18.0
    const val CORRIDOR_CITY_METERS: Double = 30.0
    const val CORRIDOR_HIGHWAY_METERS: Double = 55.0
    const val CORRIDOR_FAR_SLOPE: Double = 0.15
    const val CORRIDOR_CITY_MAX_METERS: Double = 90.0
    const val CORRIDOR_HIGHWAY_MAX_METERS: Double = 140.0
    const val CORRIDOR_ACCURACY_BASELINE_METERS: Double = ROAD_SHAPE_MIN_TOLERANCE_METERS
    const val CORRIDOR_ACCURACY_FACTOR: Double = 1.0
    const val CORRIDOR_BEHIND_TOLERANCE_METERS: Double = 30.0
    const val ROUTE_PASSED_TOLERANCE_METERS: Double = 60.0
    const val REAPPROACH_UNPROVEN_METERS: Double = 50.0

    // --- Контекст город/трасса (AlertPolicy) ---
    const val HIGHWAY_LIMIT_KMH: Int = 90
    const val CITY_LIMIT_KMH: Int = 60
    const val HIGHWAY_AVG_SPEED_KMH: Double = 78.0
    const val CITY_AVG_SPEED_KMH: Double = 55.0
    const val CITY_CAMERA_DENSITY: Int = 6
    const val ALERT_CONTEXT_SWITCH_SECONDS: Double = 180.0

    // --- Проезды камер и штрафы ---
    const val ENFORCED_LIMIT_FLOOR_KMH: Int = 60
    const val PASS_ZONE_METERS: Double = 80.0
    const val PASS_TRAVERSE_MAX_METERS: Double = 40.0
    const val PASS_TRAVERSE_NO_PROFILE_METERS: Double = 80.0
    const val PASS_STARTED_PAST_METERS: Double = 10.0
    const val PASS_STARTED_PAST_FIRST_LAG_SECONDS: Double = 2.0
    const val PASS_STARTED_PAST_MAX_LAG_SECONDS: Double = 5.0
    const val PASS_OFF_ROAD_METERS: Double = 35.0
    const val PASS_OFF_ROAD_FACTOR: Double = 2.5
    const val PASS_CROSSING_MIN_ANGLE: Double = 45.0
    const val PASS_CROSSING_SAMPLES: Int = 16
    const val PASS_RELEASE_HYSTERESIS_METERS: Double = 120.0
    const val PASS_AFTER_FROM_METERS: Double = 60.0
    const val PASS_AFTER_TO_METERS: Double = 200.0
    const val PASS_DUPLICATE_METERS: Double = 15.0
    const val PASS_DUPLICATE_SECONDS: Double = 60.0
    const val LIMIT_MINOR_ROAD_PENALTY_METERS: Double = 8.0
    const val LIMIT_SERVICE_ROAD_PENALTY_METERS: Double = 15.0
    const val OVERSPEED_SUSTAIN_SECONDS: Double = 2.5
    const val OVERSPEED_SUSTAIN_NEAR_CAMERA_SECONDS: Double = 1.0
    const val CAMERA_OVERSPEED_WARN_MARGIN_KMH: Double = 2.0

    // --- Стоянка (Standstill) ---
    const val STANDSTILL_ENTER_KMH: Double = 3.5
    const val STANDSTILL_ENTER_SECONDS: Double = 2.0
    const val STANDSTILL_BLIND_ENTER_SECONDS: Double = 5.0
    const val STANDSTILL_EXIT_KMH: Double = 6.0
    const val STANDSTILL_EXIT_METERS: Double = 15.0
    const val STANDSTILL_NOISE_MAX_KMH: Double = 8.0
    const val STANDSTILL_NOISE_NET_METERS: Double = 3.0
    const val STANDSTILL_NOISE_NET_SHARE: Double = 0.4
    const val STANDSTILL_NOISE_STILL_METERS: Double = 1.5
    const val STANDSTILL_EXIT_SIGMAS: Double = 3.0

    // --- Сеть, планировщик, тайлы и краудсорс ---
    const val MOBILE_CAMERA_ID_OFFSET: Long = 2_000_000L
    const val MOBILE_POLL_INTERVAL_SECONDS: Double = 70.0
    const val MOBILE_POLL_HIGHWAY_SECONDS: Double = 40.0
    const val MOBILE_POLL_SLOW_SECONDS: Double = 150.0
    const val MOBILE_POLL_THERMAL_FACTOR: Double = 2.0
    const val NET_WATCH_INTERVAL_SECONDS: Double = 150.0
    const val TRAFFIC_REFRESH_INTERVAL_SECONDS: Double = 150.0
    const val TRAFFIC_QUIET_INTERVAL_SECONDS: Double = 300.0
    const val TRAFFIC_STALE_SECONDS: Double = 600.0
    const val RADIO_JOIN_SLACK_SECONDS: Double = 30.0
    const val NET_SCHEDULER_STEP_SECONDS: Double = 20.0
    const val NET_DRIVER_BACKOFF_MAX_EXPONENT: Int = 3
    const val NET_RIDER_RETRY_BASE_SECONDS: Double = 300.0
    const val NET_RIDER_RETRY_MAX_SECONDS: Double = 3600.0
    const val NET_HEAVY_RETRY_BASE_SECONDS: Double = 3600.0
    const val NET_HEAVY_RETRY_MAX_SECONDS: Double = 86_400.0
    const val SYNC_CHECK_INTERVAL_SECONDS: Double = 86_400.0
    const val OVERRIDES_CHECK_INTERVAL_SECONDS: Double = 3 * 3600.0
    const val TILE_SERVER_FAILURE_THRESHOLD: Int = 4
    const val TILE_SERVER_FAILURE_WINDOW_SECONDS: Double = 30.0
    const val TILE_SERVER_PROBE_SECONDS: Double = 180.0
    const val MAPLIBRE_AMBIENT_CACHE_BYTES: Long = 200L * 1024L * 1024L
    const val ANONYMOUS_ID_ROTATE_SECONDS: Long = 30L * 86_400L

    // --- Маршрутизация OSRM и оффлайн-граф ---
    const val OSRM_ALTERNATIVES: Int = 3
    const val OSRM_ARRIVE_CURB_SIDE: Boolean = true
    const val REROUTE_BEARING_RANGE_DEGREES: Int = 45
    const val REROUTE_BEARING_RADIUS_METERS: Int = 45
    const val MY_ROAD_VIA_BEARING_RANGE: Int = 45
    const val MY_ROAD_VIA_RADIUS_METERS: Int = 60
    const val OFFLINE_UTURN_DEGREES: Double = 160.0
    const val OFFLINE_UTURN_SECONDS: Double = 40.0
    const val OFFLINE_LEFT_TURN_MIN_DEGREES: Double = 40.0
    const val OFFLINE_LEFT_TURN_MAJOR_SECONDS: Double = 35.0
    const val OFFLINE_TURN_BEARING_METERS: Double = 40.0
    const val OFFLINE_ROUTE_SNAP_METERS: Double = 5_000.0

    // --- Поиск ---
    const val SEARCH_IMPORTANCE_CURVE: Double = 4.0
    const val SEARCH_KIND_PREFIX_LETTERS: Int = 4
    const val SEARCH_URBAN_CELL_DEGREES: Double = 0.02
    const val SEARCH_URBAN_CELL_HOUSES: Int = 100
    const val SEARCH_WEIGHT_MATCH: Double = 100.0
    const val SEARCH_WEIGHT_FIELD: Double = 12.0
    const val SEARCH_WEIGHT_EXTRA_WORD: Double = 2.0
    const val SEARCH_WEIGHT_OPTIONAL_WORD: Double = 3.0
    const val SEARCH_WEIGHT_PROXIMITY: Double = 18.0
    const val SEARCH_WEIGHT_TYPE: Double = 8.0
    const val SEARCH_WEIGHT_OWN: Double = 15.0
    const val SEARCH_WEIGHT_HINT: Double = 10.0
    const val SEARCH_WEIGHT_STREET_SIZE: Double = 6.0
    const val SEARCH_STREET_SIZE_HOUSES: Double = 100.0
    const val SEARCH_WEIGHT_IMPORTANCE: Double = 16.0
    const val SEARCH_CROSSING_SINGLE_NAME_PENALTY: Double = 8.0
    const val SEARCH_PROXIMITY_CITY_METERS: Double = 5_000.0
    const val SEARCH_PROXIMITY_OUTSIDE_METERS: Double = 30_000.0
    const val SEARCH_OWN_HALF_LIFE_DAYS: Double = 30.0
    const val SEARCH_OWN_RADIUS_METERS: Double = 150.0
    const val SEARCH_SHORT_WORD_JARO_WINKLER: Double = 0.88
    const val SEARCH_DUPLICATE_METERS: Double = 120.0
    const val SEARCH_DUPLICATE_NAME_SIMILARITY: Double = 0.82
    const val ADDRESS_DUPLICATE_METERS: Double = 35.0
    const val SEARCH_STREET_DUPLICATE_METERS: Double = 600.0
    const val VENUE_ROUTE_CORRIDOR_METERS: Double = 2_000.0

    // --- Поездки, склейка, Итоги ---
    const val TRIP_EXPENSES_SHOWN: Boolean = false // решение владельца 08.12.2026
    const val TRIP_MAX_STEP_METERS: Double = 500.0
    const val TRIP_GAP_MAX_SPEED_MPS: Double = 50.0
    const val TRIP_MERGE_MAX_METERS: Double = 400.0
    const val TRIP_MERGE_SHORT_STOP_SECONDS: Double = 15 * 60.0
    const val TRIP_MERGE_MAX_STOP_SECONDS: Double = 60 * 60.0
    const val TRIP_MERGE_SAVED_PLACE_METERS: Double = 250.0
    const val TRIP_MERGE_MAX_STOPS: Int = 6
    const val TRIP_MERGE_MAX_TOTAL_SECONDS: Double = 12 * 3600.0
    const val PASSENGER_SESSION_MAX_SECONDS: Double = 3 * 3600.0
    const val FINE_EXPIRES_DAYS: Int = 60
    const val STATS_TRIPS_PREVIEW: Int = 5
    const val TRAFFIC_TRIM_METERS: Double = 400.0
    const val TRAFFIC_PRIVACY_RADIUS_METERS: Double = 300.0
    const val TRAFFIC_PIECE_METERS: Double = 1000.0
    const val TRAFFIC_PIECE_JITTER: Double = 0.2

    // --- Тихий фон (QuietAlertGate) ---
    const val QUIET_ALERT_REPEAT_SECONDS: Double = 20 * 60.0
    const val QUIET_ALERT_MOTION_WINDOW_SECONDS: Double = 180.0
    const val QUIET_ALERT_MOTION_LOOKBACK_SECONDS: Double = 6 * 3600.0
    const val QUIET_ALERT_FRESH_FIX_SECONDS: Double = 60.0
    const val QUIET_ALERT_DOPPLER_MAX_ACCURACY: Double = 50.0
    const val QUIET_ALERT_MAX_SPEED_ERROR_KMH: Double = 10.0
    const val QUIET_ALERT_MIN_SPEED_KMH: Double = 20.0
    const val QUIET_ALERT_MAX_SPEED_KMH: Double = 200.0
    const val QUIET_ALERT_MAX_FIX_ACCURACY: Double = 100.0
    const val QUIET_ALERT_FIX_WINDOW_SECONDS: Double = 5 * 60.0
    const val QUIET_ALERT_MIN_DISPLACEMENT_METERS: Double = 400.0
    const val QUIET_ALERT_MIN_FIX_GAP_SECONDS: Double = 10.0
    const val QUIET_ALERT_OUTSIDE_MARGIN_METERS: Double = 100.0
    const val QUIET_ZONE_METERS: Double = 300.0
    const val QUIET_ALERT_EVIDENCE_SECONDS: Double = 10.0
    const val QUIET_ALERT_FIX_BUFFER: Int = 6

    // --- Превышения, удержание ближайшей, смена лимита, пробки впереди ---
    const val MOVEMENT_SEEN_SPEED_KMH: Double = 3.0
    const val OVERSPEED_RUN_SAMPLES: Int = 16
    const val NEAREST_DISPLAY_HOLD_SECONDS: Double = 60.0
    const val NEAREST_DISPLAY_HOLD_MAX_METERS: Double = 1000.0
    const val LIMIT_AHEAD_MIN_METERS: Double = 100.0
    const val LIMIT_AHEAD_MAX_METERS: Double = 400.0
    const val LIMIT_AHEAD_STEP_METERS: Double = 50.0
    const val LIMIT_AHEAD_SNAP_METERS: Double = 12.0
    const val LIMIT_AHEAD_GAP_SECONDS: Double = 60.0
    const val LIMIT_AHEAD_SAME_METERS: Double = 150.0
    const val LIMIT_AHEAD_MIN_SPEED_KMH: Double = 25.0
    const val LIMIT_AHEAD_CHECK_SECONDS: Double = 3.0
    const val LIMIT_BADGE_GONE_METERS: Double = 12.0
    const val LIMIT_BADGE_PASSED_SLACK_METERS: Double = 25.0
    const val JAM_LOOK_AHEAD_METERS: Double = 1500.0
    const val JAM_OWN_EDGE_METERS: Double = 25.0
    const val JAM_GAP_METERS: Double = 150.0
    const val JAM_GAP_SIDE_METERS: Double = 12.0
    const val JAM_MAX_TURN_DEGREES: Double = 45.0
    const val JAM_MIN_LENGTH_METERS: Double = 300.0
    const val JAM_MIN_DELAY_SECONDS: Double = 60.0
    const val JAM_ANNOUNCE_WITHIN_METERS: Double = 1000.0
    const val JAM_ANNOUNCE_GAP_SECONDS: Double = 180.0
    const val JAM_SAME_JAM_SECONDS: Double = 900.0
    const val JAM_SAME_JAM_METERS: Double = 400.0
    const val JAM_CHECK_INTERVAL_SECONDS: Double = 10.0
    const val CAR_JAM_MIN_SECONDS: Double = 4.0

    // --- Ведение, перестроение, прибытие, манёвры ---
    const val GUIDANCE_YIELD_MAX_SECONDS: Double = 30 * 60.0
    const val REROUTE_DEVIATION_METERS: Double = 150.0
    const val OFFLINE_ROUTE_REROUTE_METERS: Double = 3500.0
    const val REROUTE_CONFIRM_TICKS: Int = 3
    const val REROUTE_COOLDOWN_SECONDS: Double = 20.0
    const val REROUTE_DRIFT_METERS: Double = 50.0
    const val REROUTE_DRIFT_TICKS: Int = 4
    const val REROUTE_WRONG_WAY_DEGREES: Double = 120.0
    const val REROUTE_WRONG_WAY_TICKS: Int = 4
    const val REROUTE_WRONG_WAY_BACK_METERS: Double = 30.0
    const val OFF_ROUTE_SIGMA_MIN_METERS: Double = 6.0
    const val OFF_ROUTE_SHIFT_METERS: Double = 40.0
    const val OFF_ROUTE_CLIP: Double = 2.0
    const val OFF_ROUTE_FIX_MAX: Double = 3.0
    const val OFF_ROUTE_ALPHA: Double = 0.01
    const val OFF_ROUTE_BETA: Double = 0.05
    const val OFF_ROUTE_MIN_SPEED_KMH: Double = 20.0
    const val OFF_ROUTE_COURSE_SCALE_DEGREES: Double = 10.0
    const val REROUTE_SWITCH_MIN_GAIN_SECONDS: Double = 60.0
    const val REROUTE_SWITCH_MIN_GAIN_SHARE: Double = 0.05
    const val ARRIVAL_CLOCK_HOLD_SECONDS: Double = 40.0
    const val ARRIVAL_CLOCK_TICK_SECONDS: Double = 30.0
    const val ARRIVAL_CLOCK_CAR_MARGIN_SECONDS: Double = 0.5
    const val ARRIVAL_CLOCK_CAR_SEND_GUARD_SECONDS: Double = 4.0
    const val ARRIVAL_AUTO_FINISH_SECONDS: Double = 90.0
    const val ARRIVAL_AUTO_FINISH_RADIUS_METERS: Double = 150.0
    const val ARRIVAL_AUTO_FINISH_RECHECK_SECONDS: Double = 15.0
    const val MANEUVER_FAR_CALL_METERS: Double = 850.0
    const val MANEUVER_NEAR_CALL_METERS: Double = 280.0
    const val MANEUVER_NOW_CALL_METERS: Double = 45.0
    const val MANEUVER_OBVIOUS_MAX_DEGREES: Double = 25.0
    const val MANEUVER_RIVAL_MARGIN_DEGREES: Double = 35.0
    const val MANEUVER_SLIGHT_MAX_DEGREES: Double = 60.0
    const val MANEUVER_TURN_MAX_DEGREES: Double = 135.0

    // --- Камера поездки (DriveCamera), свежие треноги, зоны камер, раскладка ---
    const val ENGINE_MAP_PITCH_DEGREES: Double = 58.0
    const val DRIVE_FOLLOW_PITCH_DEGREES: Double = 55.0
    const val DRIVE_TIER_FAST_KMH: Double = 50.0
    const val DRIVE_TIER_HIGHWAY_KMH: Double = 80.0
    const val DRIVE_TIER_DOWN_HYSTERESIS_KMH: Double = 10.0
    const val DRIVE_TIER_DWELL_SECONDS: Double = 5.0
    const val DRIVE_TIER_MIN_INTERVAL_SECONDS: Double = 8.0
    const val DRIVE_TIER_ZOOM_PHONE_CITY: Double = 17.0
    const val DRIVE_TIER_ZOOM_PHONE_FAST: Double = 16.8
    const val DRIVE_TIER_ZOOM_PHONE_HIGHWAY: Double = 16.5
    const val DRIVE_TIER_ZOOM_CAR_CITY: Double = 17.0
    const val DRIVE_TIER_ZOOM_CAR_FAST: Double = 16.5
    const val DRIVE_TIER_ZOOM_CAR_HIGHWAY: Double = 16.0
    const val DRIVE_PHONE_FLAT_CITY_MIN_ZOOM: Double = 16.5
    const val DRIVE_PARK_ENTER_KMH: Double = 5.0
    const val DRIVE_PARK_ENTER_SECONDS: Double = 1.0
    const val DRIVE_PARK_EXIT_KMH: Double = 9.0
    const val DRIVE_PARK_EXIT_SECONDS: Double = 0.8
    const val DRIVE_PARK_EXIT_FAST_KMH: Double = 12.0
    const val DRIVE_KEEP_AHEAD_MAX_METERS: Double = 500.0
    const val DRIVE_KEEP_MOVING_CONE_DEGREES: Double = 45.0
    const val DRIVE_KEEP_SWITCH_METERS: Double = 75.0
    const val DRIVE_KEEP_COAST_SECONDS: Double = 3.0
    const val DRIVE_MANEUVER_EXIT_RISE_METERS: Double = 30.0
    const val PHONE_CAR_GAP_POINTS: Double = 12.0
    const val MAP_ME_Y: Double = 0.78
    const val MAP_COLUMN_SLOT_HEIGHT: Double = 56.0
    const val MAP_COLUMN_SPACING: Double = 12.0
    const val TRIP_CAMERA_CHIP_METERS: Double = 600.0
    const val TRIPOD_STALE_MINUTES: Int = 40
    const val TRIPOD_JUST_CONFIRMED_MINUTES: Int = 10
    const val SPEED_RING_APPEAR_SECONDS: Double = 2.0
    const val SPEED_RING_CLEAR_SECONDS: Double = 2.0
    const val SPEED_RING_FADE_SECONDS: Double = 0.25
    const val SPEED_RING_RADIUS_SCALE: Double = 1.6
    const val SPEED_RING_LINE_WIDTH: Double = 2.5
    const val SPEED_RING_CASING_WIDTH: Double = 4.5
    const val SPEED_RING_CASING_ALPHA: Double = 0.55
    const val SPEED_RING_BADGE_CLEARANCE: Double = 6.0
    const val ACCURACY_HALO_THRESHOLD_METERS: Double = 25.0
    const val ACCURACY_HALO_MAX_METERS: Double = 150.0
    const val ACCURACY_HALO_MIN_DP: Double = 24.0
    const val ACCURACY_HALO_MAX_DP: Double = 90.0
    const val ROUTE_HEADING_AHEAD_METERS: Double = 20.0
    const val ROUTE_HEADING_MAX_OFFSET_METERS: Double = 30.0
    const val ROUTE_HEADING_MAX_TURN_DEGREES: Double = 120.0
    const val CAMERA_ZONE_METERS: Double = 80.0
    const val CAMERA_ZONE_PASSED_METERS: Double = 20.0
    const val CAMERA_ZONE_MIN_ZOOM: Double = 15.0
    const val CAMERA_ZONE_MIN_METERS: Double = 25.0
    const val CAMERA_ZONE_MAX_AXIS_DEGREES: Double = 35.0
    const val CAMERA_ZONE_REWRITE_METERS: Double = 3.0
    const val DESTINATION_PREVIOUS_END_RADIUS_METERS: Double = 1000.0
    const val PLACE_AT_RADIUS_METERS: Double = 250.0
    const val TRIP_MENU_PARKED_ENTER_KMH: Double = 15.0
    const val CAR_DESTINATION_OFFER_WINDOW_SECONDS: Double = 300.0
    const val CAR_DESTINATION_OFFER_RETRY_SECONDS: Double = 5.0
    const val CAR_DESTINATION_OFFER_MAX_KMH: Double = 30.0
    const val SIGNAL_NODE_MIN_ZOOM: Double = 15.5
    const val CAR_ME_SHARE: Double = 0.88
    const val CAR_NO_COURSE_ME_SHARE: Double = 0.62
    const val CAR_LOW_CAR_Y: Double = 0.8
    const val DRIVE_KEEP_MIN_ZOOM_TOWN: Double = 15.5
    const val DRIVE_KEEP_MIN_ZOOM_ROAD: Double = 15.0
    const val DRIVE_KEEP_BESIDE_BEHIND_METERS: Double = 15.0
    const val DRIVE_KEEP_BESIDE_ICON_HALF_POINTS: Double = 19.0
    const val DRIVE_KEEP_TOWN_KMH: Double = 30.0
    const val DRIVE_KEEP_ROAD_KMH: Double = 60.0
    const val DRIVE_KEEP_BEHIND_MAX_KMH: Double = 5.0
    const val DRIVE_ZOOM_OUT_LEVELS_PER_SECOND: Double = 1.0 / 8.0
    const val DRIVE_ZOOM_IN_LEVELS_PER_SECOND: Double = 0.4
    const val DRIVE_ZOOM_IN_DEADBAND: Double = 0.3
    const val DRIVE_ZOOM_OUT_DEADBAND: Double = 0.15
    const val DRIVE_ZOOM_IN_DWELL: Double = 3.0
    const val DRIVE_ZOOM_OUT_CONFIRM: Double = 0.75
    const val DRIVE_ZOOM_REVERSAL_LOCK: Double = 8.0
    const val STOP_VIEW_LOOKAHEAD_PHONE: Double = 180.0
    const val STOP_VIEW_LOOKAHEAD_CAR: Double = 140.0
    const val STOP_VIEW_JAM_MAX_METERS: Double = 400.0
    const val STOP_VIEW_JAM_MARGIN_METERS: Double = 50.0
    const val STOP_VIEW_MIN_ZOOM_PHONE: Double = 16.3
    const val STOP_VIEW_MIN_ZOOM_CAR: Double = 16.0
    const val STOP_VIEW_MANEUVER_METERS: Double = 250.0
    const val MARKER_MAX_LEAD_SECONDS: Double = 2.0
    const val MARKER_PATH_TURN_DEGREES: Double = 35.0
    const val ROUTE_CUT_WINDOW_METERS: Double = 256.0
    const val ROUTE_CUT_WINDOW_RESERVE_METERS: Double = 110.0
    const val ROUTE_CUT_WINDOW_BEHIND_METERS: Double = 6.0
    const val ROUTE_CUT_MAX_DEVIATION_METERS: Double = 25.0
    const val ROUTE_CUT_LEAD_SLACK_METERS: Double = 5.0
    const val ROUTE_ARROW_SPACING_METERS: Double = 15.0
    const val CORRIDOR_LONG_ROUTE_METERS: Double = 100_000.0
    const val CORRIDOR_REGION_BUFFER_METERS: Double = 3_000.0
    const val CORRIDOR_SAMPLE_METERS: Double = 1_000.0
    const val CORRIDOR_VENUE_METERS: Double = 2_000.0

    // --- Штрафы, склейка, теплокарта, вопросы на ходу ---
    const val FINE_MATCH_WINDOW_SECONDS: Double = 600.0
    const val FINE_MATCH_PLACE_METERS: Double = 300.0
    const val FINE_MATCH_SPEED_ABOVE_KMH: Double = 20.0
    const val FINE_MATCH_SPEED_BELOW_KMH: Double = 8.0
    const val FINE_MATCH_PLACE_SIMILARITY: Double = 0.5
    const val FINE_PAYMENT_DAYS: Int = 30
    const val FINE_DISCOUNT_DAYS: Int = 15
    const val FINE_DISCOUNT_SHARE: Double = 0.5
    const val FINE_REMINDER_LEAD_DAYS: Int = 3
    const val FINE_REMINDER_HOUR: Int = 10
    const val TRIP_MERGE_LATE_START_SPEED_MPS: Double = 15.0
    const val TRIP_MERGE_LATE_START_MAX_METERS: Double = 1500.0
    const val HEAT_CELL_METERS: Double = 20.0
    const val ROAD_PROMPT_MIN_RETURN_SECONDS: Double = 5.0
    const val COMMUTE_PLACE_RADIUS_METERS: Double = 400.0
    const val COMMUTE_MIN_TRIPS: Int = 3
    const val COMMUTE_WINDOW_DAYS: Int = 30

    // --- Отметка водителя: выбор типа, «Отменить», сдвиг по треку и отказ «рано» (429, 10.12) ---
    const val REPORT_SNAP_MAX_METERS: Double = 40.0
    const val REPORT_MAX_FIX_ACCURACY_METERS: Double = MAX_HORIZONTAL_ACCURACY_METERS
    const val REPORT_MAX_FIX_AGE_SECONDS: Double = 15.0
    const val REPORT_MAX_FIX_AGE_CONTINUOUS_SECONDS: Double = 10 * 60.0
    const val REPORT_CANCEL_WINDOW_SECONDS: Double = 10 * 60.0
    const val REPORT_CHOOSE_SECONDS: Double = 3.0
    const val REPORT_CHOOSE_RESUME_SECONDS: Double = 1.5
    const val REPORT_UNDO_SECONDS: Double = 8.0
    const val REPORT_UNDO_RESUME_SECONDS: Double = 5.0
    const val REPORT_FAILURE_NOTICE_SECONDS: Double = 5.0
    const val REPORT_GRID_IDLE_SECONDS: Double = 10.0
    const val REPORT_NO_FIX_WAIT_SECONDS: Double = 3.0
    const val REPORT_REMOTE_FIX_WAIT_SECONDS: Double = 6.0
    const val REPORT_REACTION_SECONDS: Double = 3.5
    const val REPORT_SIRI_EXTRA_SECONDS: Double = 3.0
    const val REPORT_TRACK_SECONDS: Double = 15.0
    const val REPORT_MAX_BACK_METERS: Double = 150.0
    const val REPORT_QUEUED_CANCEL_WAIT_SECONDS: Double = 15.0
    const val REPORT_TOO_SOON_FALLBACK_SECONDS: Double = 125.0
    const val REPORT_TOO_SOON_MARGIN_SECONDS: Double = 3.0
    const val REPORT_TOO_SOON_RETRY_MIN_SECONDS: Double = 5.0
    const val REPORT_TOO_SOON_MAX_ATTEMPTS: Int = 4
}
