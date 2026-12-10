package uz.radarmap.domain

/**
 * Чистые правила распознавания автомобильного Bluetooth-аудио (`CarLinkPolicy`):
 * - фильтрует наушники и гарнитуры, чтобы они никогда не запоминались как магнитола;
 * - признаёт машину по явно выбранным пользователем устройствам, по классу
 *   `AUDIO_VIDEO_CAR_AUDIO` или по ранее выученному имени (если это не наушники).
 */
object CarLinkPolicy {

    private val HEADPHONE_KEYWORDS = listOf(
        "airpods",
        "beats",
        "buds",
        "headphone",
        "headset",
        "earphone",
        "earbud",
        "наушник",
        "quietcomfort",
        "soundcore",
        "freebuds",
        "jabra",
        "wh-1000",
        "wf-1000",
        "powerbeats",
        "pixel buds",
        "nothing ear",
        "marshall",
        "jbl tune",
        "jbl live",
        "galaxy buds",
        "redmi buds",
        "xiaomi buds",
        "mi true",
        "airdots",
        "pods",
    )

    /** Возвращает `true`, если имя Bluetooth-устройства похоже на наушники или гарнитуру. */
    fun looksLikeHeadphones(name: String): Boolean {
        val normalized = name.trim().lowercase()
        if (normalized.isEmpty()) return false
        return HEADPHONE_KEYWORDS.any { keyword -> normalized.contains(keyword) }
    }

    /**
     * Определяет, является ли подключённое Bluetooth-устройство распознанным автомобилем:
     * 1. Явно настроено пользователем по MAC-адресу ([configuredIds]) или имени ([configuredNames]);
     * 2. Имеет системный класс `AUDIO_VIDEO_CAR_AUDIO` ([isCarAudioClass]);
     * 3. Имя устройства ранее выучено ([learnedNames]) и НЕ похоже на наушники.
     */
    fun isRecognizedCar(
        deviceAddress: String?,
        deviceName: String?,
        isCarAudioClass: Boolean,
        configuredIds: Set<String>,
        configuredNames: Set<String>,
        learnedNames: Set<String>,
    ): Boolean {
        val cleanAddress = deviceAddress?.trim()?.takeIf { it.isNotEmpty() }
        val cleanName = deviceName?.trim()?.takeIf { it.isNotEmpty() }

        if (cleanAddress != null && configuredIds.any { it.trim().equals(cleanAddress, ignoreCase = true) }) {
            return true
        }
        if (cleanName != null && configuredNames.any { it.trim().equals(cleanName, ignoreCase = true) }) {
            return true
        }
        if (isCarAudioClass) {
            return true
        }
        if (cleanName != null &&
            !looksLikeHeadphones(cleanName) &&
            learnedNames.any { it.trim().equals(cleanName, ignoreCase = true) }
        ) {
            return true
        }
        return false
    }
}

/**
 * Доменная политика автостарта и автостопа поездки без Bluetooth / Android Auto и с ними.
 */
object AutoStartPolicy {

    enum class Mode { AUTO, SMART, CAR_ONLY, MANUAL }

    sealed interface Decision {
        data object Ignore : Decision
        data object StartImmediately : Decision
        data object StartWithPassengerOption : Decision
        data class CountdownThenAutoStart(val delaySeconds: Int = DEFAULT_CONFIRM_SECONDS) : Decision
        data object AskOnly : Decision
    }

    const val DEFAULT_CONFIRM_SECONDS: Int = 15
    const val SPEED_TRIGGER_KMH: Double = 22.0
    const val SPEED_SUSTAIN_SECONDS: Double = 8.0
    const val SPEED_MIN_DISPLACEMENT_METERS: Double = 50.0
    const val SPEED_MAX_ACCURACY_METERS: Double = 45.0
    const val SPEED_CONFIRM_CONTINUE_KMH: Double = 12.0
    const val PASSENGER_SESSION_SECONDS: Double = 2 * 3600.0
    const val AUTO_STOP_WALKING_SECONDS: Double = 45.0
    const val AUTO_STOP_STATIONARY_SECONDS: Double = 5 * 60.0

    /**
     * Выбирает действие при обнаружении движения в автомобиле (ActivityRecognition или GPS-скорость).
     */
    fun evaluateMotionStart(
        mode: Mode,
        recognizedCar: Boolean,
        isPassenger: Boolean,
        ownCarConfigured: Boolean,
    ): Decision {
        if (isPassenger) return Decision.Ignore

        return when (mode) {
            Mode.MANUAL, Mode.CAR_ONLY -> Decision.Ignore
            Mode.SMART -> when {
                recognizedCar -> Decision.StartImmediately
                !ownCarConfigured -> Decision.CountdownThenAutoStart(DEFAULT_CONFIRM_SECONDS)
                else -> Decision.AskOnly
            }
            Mode.AUTO -> when {
                recognizedCar -> Decision.StartImmediately
                !ownCarConfigured -> Decision.StartWithPassengerOption
                else -> Decision.CountdownThenAutoStart(DEFAULT_CONFIRM_SECONDS)
            }
        }
    }

    /**
     * Проверяет по завершении 15-секундного отсчёта, нужно ли запускать поездку.
     * Если пользователь отметил «Я пассажир» или идёт пешком — отменяем.
     */
    fun shouldCommitAfterCountdown(
        inVehicle: Boolean,
        walking: Boolean,
        recentSpeedKmh: Double,
        isPassenger: Boolean,
    ): Boolean {
        if (isPassenger || walking) return false
        return inVehicle || (recentSpeedKmh.isFinite() && recentSpeedKmh >= SPEED_CONFIRM_CONTINUE_KMH)
    }
}

/**
 * Чистый stateful-детектор автостарта по устойчивой GPS-скорости (работает даже без GMS /
 * ActivityRecognition и без Bluetooth-магнитолы).
 *
 * Срабатывает однократно (`true`), когда подряд:
 * - скорость `>= 22.0 км/ч` в течение `>= 8.0 с`,
 * - принято `>= 3` качественных фиксов с точностью `<= 45.0 м`,
 * - реальное смещение от начала разгона `>= 50.0 м`.
 *
 * Сбрасывается при снижении скорости `< 12.0 км/ч`, разрыве между фиксами `> 10.0 с`
 * или явном вызове [reset].
 */
class SpeedAutoStartDetector {
    private var runStartLat: Double = Double.NaN
    private var runStartLon: Double = Double.NaN
    private var runStartSec: Double? = null
    private var lastFixSec: Double? = null
    private var qualifyingFixCount: Int = 0
    private var hasFiredInCurrentRun: Boolean = false

    fun update(
        lat: Double,
        lon: Double,
        speedKmh: Double,
        accuracyMeters: Double,
        timestampSec: Double,
    ): Boolean {
        if (!lat.isFinite() ||
            !lon.isFinite() ||
            !speedKmh.isFinite() ||
            !accuracyMeters.isFinite() ||
            !timestampSec.isFinite()
        ) {
            return false
        }

        val prevSec = lastFixSec
        if (prevSec != null) {
            val dt = timestampSec - prevSec
            if (dt < 0.0) return false
            if (dt > MAX_GAP_SECONDS) {
                reset()
            }
        }

        if (accuracyMeters <= 0.0 || accuracyMeters > AutoStartPolicy.SPEED_MAX_ACCURACY_METERS) {
            return false
        }

        if (speedKmh < AutoStartPolicy.SPEED_CONFIRM_CONTINUE_KMH) {
            reset()
            return false
        }

        val startSec = runStartSec
        if (startSec == null) {
            if (speedKmh < AutoStartPolicy.SPEED_TRIGGER_KMH) {
                return false
            }
            runStartLat = lat
            runStartLon = lon
            runStartSec = timestampSec
            lastFixSec = timestampSec
            qualifyingFixCount = 1
            hasFiredInCurrentRun = false
            return false
        }

        lastFixSec = timestampSec
        if (speedKmh < AutoStartPolicy.SPEED_TRIGGER_KMH) {
            return false
        }

        qualifyingFixCount += 1
        if (hasFiredInCurrentRun) return false

        val elapsedSec = timestampSec - startSec
        val displacementMeters = GeoMath.fastDistance(runStartLat, runStartLon, lat, lon)
        if (qualifyingFixCount >= MIN_FIX_COUNT &&
            elapsedSec >= AutoStartPolicy.SPEED_SUSTAIN_SECONDS &&
            displacementMeters >= AutoStartPolicy.SPEED_MIN_DISPLACEMENT_METERS
        ) {
            hasFiredInCurrentRun = true
            return true
        }
        return false
    }

    fun reset() {
        runStartLat = Double.NaN
        runStartLon = Double.NaN
        runStartSec = null
        lastFixSec = null
        qualifyingFixCount = 0
        hasFiredInCurrentRun = false
    }

    companion object {
        const val MIN_FIX_COUNT: Int = 3
        const val MAX_GAP_SECONDS: Double = 10.0
    }
}
