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

/**
 * Радиус скругления плитки значка (`IconTone.swift` / `docs/design_language.md`, §2.2):
 * строго из трёх радиусов: `cornerInner` (`12.dp`) для плиток `>= 44.dp`, иначе `cornerSmall` (`8.dp`).
 */
fun cornerTile(side: Dp): Dp =
    if (side >= 44.dp) RadarRadius.cornerInner else RadarRadius.cornerSmall

/**
 * Тон плитки значка (`docs/design_language.md`, §3; 1:1 с Stage 0 `IconTone.swift`):
 * цветная плитка — только у четырёх смысловых групп:
 * - место по виду (Дом — [BLUE], Работа — [AMBER], заведения — [ofVenueKind]);
 * - топливо по виду (бензин — [BLUE], метан — [TEAL], пропан — [AMBER], ток — [GREEN]);
 * - камера (монета типа; «Добавить камеру» — [RED]);
 * - «требует внимания» ([RadarTheme.attentionTone] = [AMBER], просрочено — [RED]).
 *
 * Всё остальное (корень Настроек, «Итоги» и т.п.) — [NEUTRAL].
 * Тон задаётся только явно; выбор цвета по имени символа запрещён.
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
    /** Нейтральная плитка по умолчанию: тихая подложка (`quietFill`) и глиф `textSecondary`. */
    NEUTRAL(
        fillLight = Color(0xFFF2F2F2),
        fillDark = Color(0xFF313131),
        glyphLight = Color(0xFF5C5B57),
        glyphDark = Color(0xFFAAA9A4),
        inkLight = Color(0xFF5C5B57),
        inkDark = Color(0xFFAAA9A4),
    ),

    /** Дом, бензин, транспорт. */
    BLUE(
        fillLight = Color(0xFFDBECFF),
        fillDark = Color(0xFF183557),
        glyphLight = Color(0xFF0163D7),
        glyphDark = Color(0xFF5C9EFF),
        inkLight = Color(0xFF0163D7),
        inkDark = Color(0xFF5C9EFF),
    ),

    /** Метан. */
    TEAL(
        fillLight = Color(0xFFDDF5FF),
        fillDark = Color(0xFF184956),
        glyphLight = Color(0xFF0274A1),
        glyphDark = Color(0xFF0FC0F3),
        inkLight = Color(0xFF0274A1),
        inkDark = Color(0xFF0FC0F3),
    ),

    /** Электричество (топливо), здоровье. */
    GREEN(
        fillLight = Color(0xFFDBFBE8),
        fillDark = Color(0xFF18502E),
        glyphLight = Color(0xFF037F31),
        glyphDark = Color(0xFF33D05F),
        inkLight = Color(0xFF037F31),
        inkDark = Color(0xFF4CCD69),
    ),

    /** Работа, пропан, еда и покупки; «требует внимания». */
    AMBER(
        fillLight = Color(0xFFFFEDDC),
        fillDark = Color(0xFF573418),
        glyphLight = Color(0xFFAC5304),
        glyphDark = Color(0xFFFF8745),
        inkLight = Color(0xFFAC5304),
        inkDark = Color(0xFFFF8745),
    ),

    /** Камера, «Добавить камеру», просрочено. */
    RED(
        fillLight = Color(0xFFFFDCDF),
        fillDark = Color(0xFF56181F),
        glyphLight = Color(0xFFCC0316),
        glyphDark = Color(0xFFFE6358),
        inkLight = Color(0xFFC62828),
        inkDark = Color(0xFFFF7A70),
    );

    /** Подложка плитки для текущей темы (сплошной цвет для Android Auto и проверок контраста). */
    fun fill(isDark: Boolean): Color = if (isDark) fillDark else fillLight

    /** Глиф на своей подложке для текущей темы (`>= 4.5:1`). */
    fun glyph(isDark: Boolean): Color = if (isDark) glyphDark else glyphLight

    /** Цвет глифа без плитки (чип дока, капсула, `IconBadgeStyle.GLYPH`). */
    fun ink(isDark: Boolean): Color = if (isDark) inkDark else inkLight

    /** Дневной глиф в любой теме — на белой плитке выбранного `ChoiceChip`. */
    val glyphOnWhite: Color get() = glyphLight

    companion object {
        /** Тон сохранённого слота «Дом» — синий (`PlaceSlot.home.tone`). */
        fun ofHome(): IconTone = BLUE

        /** Тон сохранённого слота «Работа» — янтарь (`PlaceSlot.work.tone`). */
        fun ofWork(): IconTone = AMBER

        /**
         * Тон по виду топлива машины (1:1 с `VehicleEnergy.tone`):
         * бензин -> [BLUE], метан -> [TEAL], пропан -> [AMBER], электричество -> [GREEN].
         */
        fun ofFuel(energyKey: String): IconTone = when (energyKey.trim().lowercase()) {
            "cng", "methane", "metan" -> TEAL
            "lpg", "propane", "propan" -> AMBER
            "electric", "ev", "charging", "hybrid", "phev" -> GREEN
            "petrol", "fuel", "gasoline", "benzin", "hev", "diesel" -> BLUE
            else -> BLUE
        }

        /**
         * Тон по виду места «Рядом» (1:1 с `Venue.Kind.tone`; НИКОГДА не [RED]).
         * Принимает как `camelCase` (`"carWash"`), так и `ENUM_NAME` (`"CAR_WASH"`).
         */
        fun ofVenueKind(kindKey: String): IconTone =
            when (kindKey.trim().lowercase().replace("_", "").replace("-", "")) {
                "fuel", "parking", "metro", "station", "airport", "hotel" -> BLUE
                "cng", "methane" -> TEAL
                "lpg", "propane", "food", "cafe", "market", "bazaar", "atm", "supermarket", "mall" -> AMBER
                "charging", "pharmacy", "hospital" -> GREEN
                "carwash", "carrepair", "tyres", "place", "university", "government" -> NEUTRAL
                else -> NEUTRAL
            }

        /** Типобезопасная перегрузка по [Venue.Kind] (1:1 с `Venue.Kind.tone`; НИКОГДА не [RED]). */
        fun ofVenueKind(kind: Venue.Kind): IconTone = when (kind) {
            Venue.Kind.FUEL,
            Venue.Kind.PARKING,
            Venue.Kind.METRO,
            Venue.Kind.STATION,
            Venue.Kind.AIRPORT,
            Venue.Kind.HOTEL,
            -> BLUE
            Venue.Kind.CNG -> TEAL
            Venue.Kind.LPG,
            Venue.Kind.FOOD,
            Venue.Kind.MARKET,
            Venue.Kind.ATM,
            Venue.Kind.SUPERMARKET,
            Venue.Kind.MALL,
            -> AMBER
            Venue.Kind.CHARGING,
            Venue.Kind.PHARMACY,
            Venue.Kind.HOSPITAL,
            -> GREEN
            Venue.Kind.CAR_WASH,
            Venue.Kind.CAR_REPAIR,
            Venue.Kind.TYRES,
            Venue.Kind.PLACE,
            Venue.Kind.UNIVERSITY,
            Venue.Kind.GOVERNMENT,
            -> NEUTRAL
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
 * Тонированная плитка значка стиля D (1:1 с `IconTile` в `IconTone.swift`):
 * скруглённый квадрат (`cornerSmall` = 8 dp, для >= 44 dp — `cornerInner` = 12 dp), БЕЗ тени.
 * Для [IconTone.NEUTRAL] использует `colors.quietFill`; при `onAccent = true` (выбранный `ChoiceChip`)
 * использует белую подложку `colors.onAccentFill` и дневной глиф `tone.glyphOnWhite` в обеих темах.
 */
@Composable
fun IconTile(
    icon: String,
    tone: IconTone,
    modifier: Modifier = Modifier,
    size: Dp = RowMetrics.badge,
    onAccent: Boolean = false,
) {
    val colors = LocalRadarColors.current
    val isDark = !colors.isDaylight
    val fill = when {
        onAccent -> colors.onAccentFill
        tone == IconTone.NEUTRAL -> colors.quietFill
        else -> tone.fill(isDark)
    }
    val glyphTint = if (onAccent) tone.glyphOnWhite else tone.glyph(isDark)
    val radius = if (size >= 44.dp) RadarRadius.cornerInner else RadarRadius.cornerSmall
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(radius))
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
