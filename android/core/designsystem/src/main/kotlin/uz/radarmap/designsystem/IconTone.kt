package uz.radarmap.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import uz.radarmap.domain.CameraType
import uz.radarmap.domain.Venue
import kotlin.math.round

/**
 * Радиус скругления плитки значка (`Theme.cornerTile`, стиль D):
 * `22dp -> 6dp`, `26dp -> 7dp`, `30dp -> 8dp`, `36dp -> 10dp`, `44dp -> 12dp`.
 */
fun cornerTile(side: Dp): Dp = round(side.value * 0.27f).dp

/**
 * Семь семантических тонов плиток значков — стиль D «Тонированные» (1:1 с `IconTone.swift`).
 * Только сплошные hex-цвета без alpha-наложений: мягкая подложка группы и насыщенный глиф
 * того же тона (`>= 4.5:1` в обеих темах).
 */
@Immutable
enum class IconTone(
    val fillLight: Color,
    val fillDark: Color,
    val glyphLight: Color,
    val glyphDark: Color,
    val inkLight: Color,
    val inkDark: Color,
) {
    /** Маршрут, места, связь: Дом, поиск, адрес, «Поделиться прибытием», погода, помощь. */
    ROUTE(
        fillLight = Color(0xFFDBECFF),
        fillDark = Color(0xFF183557),
        glyphLight = Color(0xFF0163D7),
        glyphDark = Color(0xFF5C9EFF),
        inkLight = Color(0xFF0163D7),
        inkDark = Color(0xFF5C9EFF),
    ),

    /** Карта: слои, тема, офлайн-карты, пробки как слой, метан. */
    MAP(
        fillLight = Color(0xFFDDF5FF),
        fillDark = Color(0xFF184956),
        glyphLight = Color(0xFF0274A1),
        glyphDark = Color(0xFF0FC0F3),
        inkLight = Color(0xFF0274A1),
        inkDark = Color(0xFF0FC0F3),
    ),

    /** Поездка и её итоги: старт, история, «Итоги», машина, рейтинг, зарядка, аптека. */
    TRIP(
        fillLight = Color(0xFFDBFBE8),
        fillDark = Color(0xFF18502E),
        glyphLight = Color(0xFF037F31),
        glyphDark = Color(0xFF33D05F),
        inkLight = Color(0xFF037F31),
        inkDark = Color(0xFF4CCD69),
    ),

    /** Работа и деньги: Работа, штрафы, расходы, избранное, еда, пропан, внимание. */
    MONEY(
        fillLight = Color(0xFFFFEDDC),
        fillDark = Color(0xFF573418),
        glyphLight = Color(0xFFAC5304),
        glyphDark = Color(0xFFFF8745),
        inkLight = Color(0xFFAC5304),
        inkDark = Color(0xFFFF8745),
    ),

    /** Голос, звук, уведомления. */
    SOUND(
        fillLight = Color(0xFFFFDCEF),
        fillDark = Color(0xFF57183B),
        glyphLight = Color(0xFFC6026D),
        glyphDark = Color(0xFFFD60A1),
        inkLight = Color(0xFFC6026D),
        inkDark = Color(0xFFF569A1),
    ),

    /** Система и сведения: настройки, язык, разрешения, авто-услуги, о приложении. */
    SYSTEM(
        fillLight = Color(0xFFEFEFF0),
        fillDark = Color(0xFF3B3B3C),
        glyphLight = Color(0xFF6A6B72),
        glyphDark = Color(0xFFA5A6AE),
        inkLight = Color(0xFF6A6B72),
        inkDark = Color(0xFFA5A6AE),
    ),

    /** Только камеры и опасное действие (удалить, скрыть камеру). */
    CAMERA(
        fillLight = Color(0xFFFFDCDF),
        fillDark = Color(0xFF56181F),
        glyphLight = Color(0xFFCC0316),
        glyphDark = Color(0xFFFE6358),
        inkLight = Color(0xFFC62828),
        inkDark = Color(0xFFFF7A70),
    );

    /** Подложка плитки для текущей темы. */
    fun fill(isDark: Boolean): Color = if (isDark) fillDark else fillLight

    /** Глиф на своей подложке для текущей темы. */
    fun glyph(isDark: Boolean): Color = if (isDark) glyphDark else glyphLight

    /** Цвет глифа без плитки (чип дока, капсула, `IconBadgeStyle.GLYPH`). */
    fun ink(isDark: Boolean): Color = if (isDark) inkDark else inkLight

    companion object {
        private val exactSymbols: Map<String, IconTone> = mapOf(
            // Камеры и необратимое удаление
            "trash" to CAMERA,
            "trash.fill" to CAMERA,
            "reporttriangle" to CAMERA,
            "plusviewfinder" to CAMERA,
            "plus.viewfinder" to CAMERA,
            "camera.metering.unknown" to CAMERA,
            // Система (перехватываем раньше подстрок car/shield/location)
            "carwash" to SYSTEM,
            "car_wash" to SYSTEM,
            "tyres" to SYSTEM,
            "university" to SYSTEM,
            "government" to SYSTEM,
            "shieldcheck" to SYSTEM,
            "lockshield" to SYSTEM,
            "checkmark.shield.fill" to SYSTEM,
            "lock.shield.fill" to SYSTEM,
            "settings" to SYSTEM,
            "globe" to SYSTEM,
            "handraised" to SYSTEM,
            "infocircle" to SYSTEM,
            "info" to SYSTEM,
            "archive" to SYSTEM,
            "eyeslash" to SYSTEM,
            "eye.slash" to SYSTEM,
            "eye" to SYSTEM,
            // Деньги и обслуживание (ключ carRepair — гаечный ключ ТО)
            "carrepair" to MONEY,
            "car_repair" to MONEY,
            "star" to MONEY,
            "star.fill" to MONEY,
            "lightbulb" to MONEY,
            "lightbulb.fill" to MONEY,
            "lpg" to MONEY,
            "cafe" to MONEY,
            "atm" to MONEY,
            "market" to MONEY,
            "bazaar" to MONEY,
            "supermarket" to MONEY,
            "mall" to MONEY,
            // Карта и офлайн-загрузки
            "cng" to MAP,
            "download" to MAP,
            "arrow.down.circle.fill" to MAP,
            "arrow.down.app.fill" to MAP,
            "locationnorth" to MAP,
            "location.north.line.fill" to MAP,
            // Поездка (перехватываем waveform.path.ecg раньше waveform -> SOUND)
            "waveform.path.ecg" to TRIP,
            "smoothness" to TRIP,
            "steeringwheel" to TRIP,
            "seatbelt" to TRIP,
            "checkseal" to TRIP,
            "checkmark.seal.fill" to TRIP,
            "target" to TRIP,
            // Маршрут и погода
            "questioncircle" to ROUTE,
            "question" to ROUTE,
            "questionmark.circle" to ROUTE,
            "questionmark.circle.fill" to ROUTE,
            "ice" to ROUTE,
            "frost" to ROUTE,
            "rain" to ROUTE,
            "wind" to ROUTE,
            "cloud" to ROUTE,
            "fog" to ROUTE,
            "heat" to ROUTE,
            "dust" to ROUTE,
            "thunder" to ROUTE,
            "scope" to ROUTE,
            "flag" to ROUTE,
        )

        /**
         * Порядок подстрок важен (1:1 с `IconTone.swift`):
         * - `mappin` содержит `map` -> `ROUTE` раньше `MAP`;
         * - `creditcard` и `cart` содержат `car` -> `MONEY` раньше `TRIP`.
         */
        private val symbolParts: List<Pair<String, IconTone>> = listOf(
            // CAMERA
            "camera" to CAMERA,
            "viewfinder" to CAMERA,
            "radar" to CAMERA,
            "tripod" to CAMERA,
            // SOUND
            "speaker" to SOUND,
            "bell" to SOUND,
            "megaphone" to SOUND,
            "waveform" to SOUND,
            "mic" to SOUND,
            "volume" to SOUND,
            "sound" to SOUND,
            "music" to SOUND,
            // ROUTE (раньше MAP из-за mappin)
            "house" to ROUTE,
            "home" to ROUTE,
            "mappin" to ROUTE,
            "pin" to ROUTE,
            "location" to ROUTE,
            "search" to ROUTE,
            "magnifyingglass" to ROUTE,
            "mail" to ROUTE,
            "envelope" to ROUTE,
            "person" to ROUTE,
            "share" to ROUTE,
            "sun" to ROUTE,
            "snow" to ROUTE,
            "weather" to ROUTE,
            "help" to ROUTE,
            "question" to ROUTE,
            "route" to ROUTE,
            "compass" to ROUTE,
            "parking" to ROUTE,
            "metro" to ROUTE,
            "train" to ROUTE,
            "plane" to ROUTE,
            "airport" to ROUTE,
            "hotel" to ROUTE,
            "safari" to ROUTE,
            "link" to ROUTE,
            "flag" to ROUTE,
            "scope" to ROUTE,
            "tram" to ROUTE,
            "thermometer" to ROUTE,
            "cloud" to ROUTE,
            // MAP
            "map" to MAP,
            "layers" to MAP,
            "moon" to MAP,
            "offline" to MAP,
            "traffic" to MAP,
            "building" to MAP,
            "road" to MAP,
            // MONEY (раньше TRIP из-за creditcard/cart)
            "doc" to MONEY,
            "fine" to MONEY,
            "banknote" to MONEY,
            "creditcard" to MONEY,
            "briefcase" to MONEY,
            "work" to MONEY,
            "wrench" to MONEY,
            "maintenance" to MONEY,
            "star" to MONEY,
            "favorite" to MONEY,
            "bookmark" to MONEY,
            "cart" to MONEY,
            "bag" to MONEY,
            "basket" to MONEY,
            "food" to MONEY,
            "utensils" to MONEY,
            "coffee" to MONEY,
            "cafe" to MONEY,
            "warning" to MONEY,
            "attention" to MONEY,
            "exclamation" to MONEY,
            "lightbulb" to MONEY,
            "scalemass" to MONEY,
            // TRIP
            "car" to TRIP,
            "play" to TRIP,
            "bolt" to TRIP,
            "charge" to TRIP,
            "charging" to TRIP,
            "fuel" to TRIP,
            "gauge" to TRIP,
            "speedometer" to TRIP,
            "clock" to TRIP,
            "history" to TRIP,
            "calendar" to TRIP,
            "hourglass" to TRIP,
            "chart" to TRIP,
            "stats" to TRIP,
            "trophy" to TRIP,
            "sparkles" to TRIP,
            "flame" to TRIP,
            "pharmacy" to TRIP,
            "hospital" to TRIP,
            "steering" to TRIP,
            "leaf" to TRIP,
            "seal" to TRIP,
            "target" to TRIP,
            "infinity" to TRIP,
            "powerplug" to TRIP,
        )

        /** Тон по имени иконки (`RadarUiIcon` / `IconPaths` / SF Symbol); не узнан -> `SYSTEM`. */
        fun ofSymbol(symbol: String): IconTone {
            val lower = symbol.trim().lowercase()
            exactSymbols[lower]?.let { return it }
            for ((part, tone) in symbolParts) {
                if (lower.contains(part)) return tone
            }
            return SYSTEM
        }

        /**
         * Тон по виду топлива машины (1:1 с `VehicleEnergy.tone`):
         * petrol/fuel/hev -> `ROUTE`, cng/methane -> `MAP`, lpg/propane -> `MONEY`, electric/ev/charging/hybrid -> `TRIP`.
         */
        fun ofFuel(energyKey: String): IconTone = when (energyKey.trim().lowercase()) {
            "cng", "methane", "metan" -> MAP
            "lpg", "propane", "propan" -> MONEY
            "electric", "ev", "charging", "hybrid", "phev" -> TRIP
            "petrol", "fuel", "gasoline", "benzin", "hev", "diesel" -> ROUTE
            else -> ROUTE
        }

        /**
         * Тон по виду места «Рядом» (1:1 с `Venue.Kind.tone`; НИКОГДА не `CAMERA`).
         * Принимает как `camelCase` (`"carWash"`), так и `ENUM_NAME` (`"CAR_WASH"`).
         */
        fun ofVenueKind(kindKey: String): IconTone =
            when (kindKey.trim().lowercase().replace("_", "").replace("-", "")) {
                "fuel", "parking", "metro", "station", "airport", "hotel" -> ROUTE
                "cng", "methane" -> MAP
                "lpg", "propane", "food", "cafe", "market", "bazaar", "atm", "supermarket", "mall" -> MONEY
                "charging", "pharmacy", "hospital" -> TRIP
                "carwash", "carrepair", "tyres", "place", "university", "government" -> SYSTEM
                else -> SYSTEM
            }

        /** Типобезопасная перегрузка по [Venue.Kind] (1:1 с `Venue.Kind.tone`; НИКОГДА не `CAMERA`). */
        fun ofVenueKind(kind: Venue.Kind): IconTone = when (kind) {
            Venue.Kind.FUEL,
            Venue.Kind.PARKING,
            Venue.Kind.METRO,
            Venue.Kind.STATION,
            Venue.Kind.AIRPORT,
            Venue.Kind.HOTEL,
            -> ROUTE
            Venue.Kind.CNG -> MAP
            Venue.Kind.LPG,
            Venue.Kind.FOOD,
            Venue.Kind.MARKET,
            Venue.Kind.ATM,
            Venue.Kind.SUPERMARKET,
            Venue.Kind.MALL,
            -> MONEY
            Venue.Kind.CHARGING,
            Venue.Kind.PHARMACY,
            Venue.Kind.HOSPITAL,
            -> TRIP
            Venue.Kind.CAR_WASH,
            Venue.Kind.CAR_REPAIR,
            Venue.Kind.TYRES,
            Venue.Kind.PLACE,
            Venue.Kind.UNIVERSITY,
            Venue.Kind.GOVERNMENT,
            -> SYSTEM
        }

        /**
         * Тон по семантическому цвету `tint` (1:1 с `IconTone.of(tint:symbol:)`):
         * `danger` / `dangerFill` делегирует в [ofSymbol] — срочность передаёт текст/тег,
         * красную плитку получают только камеры и необратимые действия.
         */
        fun ofTint(tint: Color, symbol: String, colors: RadarColors): IconTone? = when (tint) {
            colors.accent, colors.accentFill -> ROUTE
            colors.warning, colors.warningMark -> MONEY
            colors.success, colors.successFill -> TRIP
            colors.danger, colors.dangerFill -> ofSymbol(symbol)
            else -> null
        }
    }
}

/** Облик [IconBadge]: авто-плитка/монетка стиля D или прежний цветной глиф на тихом круге. */
enum class IconBadgeStyle {
    AUTO,
    GLYPH,
}

/**
 * Распознавание символа монетки камеры для [IconBadge] (1:1 с `IconTone.cameraLook`).
 * При `allowGenericOther = false` общие `pin`/`mappin`/`other` и `speedometer` не считаются камерами.
 */
internal fun cameraTypeForSymbol(symbol: String, allowGenericOther: Boolean): CameraType? = when (symbol) {
    "camera", "camera.fill", "radar", "intelligent", "sensor.tag.radiowaves.forward.fill" ->
        CameraType.StationaryCamera
    "tripod", "light.beacon.max.fill" ->
        CameraType.Tripod
    "mobile", "mobileRadar", "dot.radiowaves.left.and.right" ->
        CameraType.MobileRadar
    "post", "shield.lefthalf.filled" ->
        CameraType.DpsPost
    "accident" ->
        CameraType.Accident
    "speedometer" ->
        if (allowGenericOther) CameraType.StationaryCamera else null
    "exclamationmark.triangle.fill" ->
        if (allowGenericOther) CameraType.Accident else null
    "other", "pin", "mappin" ->
        if (allowGenericOther) CameraType.Other("") else null
    else -> null
}

/**
 * Тонированная плитка значка стиля D (1:1 с `IconTile.swift`):
 * скруглённый квадрат `cornerTile(size)`, БЕЗ круга, БЕЗ тени и БЕЗ размытия.
 * При `onAccent = true` (внутри выбранного `ChoiceChip`) использует белую подложку
 * `colors.onAccentFill` и дневной глиф `tone.glyphLight` в обеих темах.
 */
@Composable
fun IconTile(
    icon: String,
    tone: IconTone,
    modifier: Modifier = Modifier,
    size: Dp = 30.dp,
    onAccent: Boolean = false,
) {
    val colors = LocalRadarColors.current
    val isDark = !colors.isDaylight
    val fill = if (onAccent) colors.onAccentFill else tone.fill(isDark)
    val glyphTint = if (onAccent) tone.glyphLight else tone.glyph(isDark)
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(cornerTile(size)))
            .background(fill),
        contentAlignment = Alignment.Center,
    ) {
        RadarUiIcon(
            name = icon,
            tint = glyphTint,
            size = size * 0.50f,
            strokeScale = 1.15f,
        )
    }
}
