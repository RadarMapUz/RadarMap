package uz.radarmap.feature.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uz.radarmap.data.VehicleEnergy
import uz.radarmap.data.VoiceMode
import uz.radarmap.domain.CameraDirection
import uz.radarmap.domain.CameraType
import uz.radarmap.domain.LaneArrow
import uz.radarmap.domain.ManeuverKind
import uz.radarmap.domain.TrafficSnapshot
import uz.radarmap.domain.Venue
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Векторные стрелки манёвров и полос на Compose Canvas + чистые доменные помощники HUD
 * (без зависимости от `material-icons-extended` и без Unicode-псевдоиконок).
 */

@Composable
internal fun ManeuverArrowIcon(
    kind: ManeuverKind,
    roundaboutExit: Int?,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
) {
    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val stroke = Stroke(
                width = w * 0.115f,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            )
            when (kind) {
                ManeuverKind.STRAIGHT -> drawStraightArrow(w, h, tint, stroke)
                ManeuverKind.LEFT -> drawTurnArrow(w, h, tint, stroke, left = true)
                ManeuverKind.RIGHT -> drawTurnArrow(w, h, tint, stroke, left = false)
                ManeuverKind.SLIGHT_LEFT -> drawSlightArrow(w, h, tint, stroke, left = true)
                ManeuverKind.SLIGHT_RIGHT -> drawSlightArrow(w, h, tint, stroke, left = false)
                ManeuverKind.SHARP_LEFT -> drawSharpArrow(w, h, tint, stroke, left = true)
                ManeuverKind.SHARP_RIGHT -> drawSharpArrow(w, h, tint, stroke, left = false)
                ManeuverKind.UTURN -> drawUturnArrow(w, h, tint, stroke)
                ManeuverKind.ROUNDABOUT -> drawRoundaboutIcon(w, h, tint, stroke)
                ManeuverKind.ARRIVE -> drawArriveFlag(w, h, tint, stroke)
            }
        }
        if (kind == ManeuverKind.ROUNDABOUT && roundaboutExit != null && roundaboutExit > 0) {
            Text(
                text = roundaboutExit.toString(),
                color = tint,
                fontSize = (size.value * 0.34f).sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

private fun DrawScope.drawStraightArrow(w: Float, h: Float, tint: Color, stroke: Stroke) {
    val p = Path().apply {
        moveTo(w * 0.50f, h * 0.84f)
        lineTo(w * 0.50f, h * 0.20f)
        moveTo(w * 0.28f, h * 0.42f)
        lineTo(w * 0.50f, h * 0.18f)
        lineTo(w * 0.72f, h * 0.42f)
    }
    drawPath(p, color = tint, style = stroke)
}

private fun DrawScope.drawTurnArrow(w: Float, h: Float, tint: Color, stroke: Stroke, left: Boolean) {
    val startX = if (left) w * 0.66f else w * 0.34f
    val tipX = if (left) w * 0.20f else w * 0.80f
    val headBackX = if (left) w * 0.38f else w * 0.62f
    val cornerY = h * 0.38f
    val p = Path().apply {
        moveTo(startX, h * 0.84f)
        lineTo(startX, cornerY + h * 0.08f)
        quadraticTo(startX, cornerY, startX + (if (left) -w * 0.10f else w * 0.10f), cornerY)
        lineTo(tipX, cornerY)
        moveTo(headBackX, cornerY - h * 0.18f)
        lineTo(tipX, cornerY)
        lineTo(headBackX, cornerY + h * 0.18f)
    }
    drawPath(p, color = tint, style = stroke)
}

private fun DrawScope.drawSlightArrow(w: Float, h: Float, tint: Color, stroke: Stroke, left: Boolean) {
    val startX = if (left) w * 0.62f else w * 0.38f
    val tipX = if (left) w * 0.26f else w * 0.74f
    val wing1X = if (left) w * 0.26f else w * 0.74f
    val wing2X = w * 0.50f
    val p = Path().apply {
        moveTo(startX, h * 0.84f)
        lineTo(startX, h * 0.56f)
        lineTo(tipX, h * 0.22f)
        moveTo(wing1X, h * 0.44f)
        lineTo(tipX, h * 0.22f)
        lineTo(wing2X, h * 0.22f)
    }
    drawPath(p, color = tint, style = stroke)
}

private fun DrawScope.drawSharpArrow(w: Float, h: Float, tint: Color, stroke: Stroke, left: Boolean) {
    val startX = if (left) w * 0.68f else w * 0.32f
    val tipX = if (left) w * 0.24f else w * 0.76f
    val p = Path().apply {
        moveTo(startX, h * 0.84f)
        lineTo(startX, h * 0.30f)
        quadraticTo(startX, h * 0.18f, (startX + tipX) * 0.5f, h * 0.28f)
        lineTo(tipX, h * 0.62f)
        moveTo(tipX, h * 0.38f)
        lineTo(tipX, h * 0.62f)
        lineTo(if (left) tipX + w * 0.22f else tipX - w * 0.22f, h * 0.56f)
    }
    drawPath(p, color = tint, style = stroke)
}

private fun DrawScope.drawUturnArrow(w: Float, h: Float, tint: Color, stroke: Stroke) {
    val p = Path().apply {
        moveTo(w * 0.68f, h * 0.84f)
        lineTo(w * 0.68f, h * 0.36f)
        arcTo(
            rect = Rect(w * 0.28f, h * 0.16f, w * 0.68f, h * 0.56f),
            startAngleDegrees = 0f,
            sweepAngleDegrees = -180f,
            forceMoveTo = false,
        )
        lineTo(w * 0.28f, h * 0.72f)
        moveTo(w * 0.14f, h * 0.56f)
        lineTo(w * 0.28f, h * 0.72f)
        lineTo(w * 0.42f, h * 0.56f)
    }
    drawPath(p, color = tint, style = stroke)
}

private fun DrawScope.drawRoundaboutIcon(w: Float, h: Float, tint: Color, stroke: Stroke) {
    val radius = w * 0.27f
    drawCircle(
        color = tint,
        radius = radius,
        center = Offset(w * 0.50f, h * 0.48f),
        style = Stroke(width = w * 0.095f),
    )
    drawLine(
        color = tint,
        start = Offset(w * 0.50f, h * 0.86f),
        end = Offset(w * 0.50f, h * 0.75f),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round,
    )
}

private fun DrawScope.drawArriveFlag(w: Float, h: Float, tint: Color, stroke: Stroke) {
    val p = Path().apply {
        moveTo(w * 0.28f, h * 0.84f)
        lineTo(w * 0.28f, h * 0.18f)
        lineTo(w * 0.76f, h * 0.24f)
        lineTo(w * 0.76f, h * 0.54f)
        lineTo(w * 0.28f, h * 0.50f)
    }
    drawPath(p, color = tint, style = stroke)
}

/** Стрелка(и) одной полосы движения для [LaneRowView] (1:1 с `LaneRowView` внутри синей карточки). */
@Composable
internal fun LaneArrowCanvas(
    arrows: List<LaneArrow>,
    isValid: Boolean,
    activeColor: Color,
    inactiveColor: Color,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
) {
    val color = if (isValid) activeColor else inactiveColor
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = Stroke(
            width = w * if (isValid) 0.13f else 0.095f,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )
        for (arrow in arrows) {
            when (arrow) {
                LaneArrow.STRAIGHT -> drawStraightArrow(w, h, color, stroke)
                LaneArrow.LEFT -> drawTurnArrow(w, h, color, stroke, left = true)
                LaneArrow.RIGHT -> drawTurnArrow(w, h, color, stroke, left = false)
                LaneArrow.SLIGHT_LEFT -> drawSlightArrow(w, h, color, stroke, left = true)
                LaneArrow.SLIGHT_RIGHT -> drawSlightArrow(w, h, color, stroke, left = false)
                LaneArrow.SHARP_LEFT -> drawSharpArrow(w, h, color, stroke, left = true)
                LaneArrow.SHARP_RIGHT -> drawSharpArrow(w, h, color, stroke, left = false)
                LaneArrow.UTURN -> drawUturnArrow(w, h, color, stroke)
            }
        }
    }
}

/** Текстовое обозначение азимута (0..360°) на RU / UZ. */
internal fun formatCompassHeading(degrees: Int, isUz: Boolean): String {
    val norm = ((degrees % 360) + 360) % 360
    val idx = ((norm + 22.5) / 45.0).toInt() % 8
    val ru = arrayOf("С", "СВ", "В", "ЮВ", "Ю", "ЮЗ", "З", "СЗ")
    val uz = arrayOf("Sh", "Sh-Shq", "Shq", "J-Shq", "J", "J-Gʻ", "Gʻ", "Sh-Gʻ")
    return "${if (isUz) uz[idx] else ru[idx]} (${norm}°)"
}

/** Чёткое текстовое описание манёвра для RU / UZ. */
internal fun maneuverTitle(kind: ManeuverKind, roundaboutExit: Int?, isUz: Boolean): String =
    if (isUz) {
        when (kind) {
            ManeuverKind.STRAIGHT -> "Toʻgʻriga"
            ManeuverKind.LEFT -> "Chapga buriling"
            ManeuverKind.RIGHT -> "Oʻngga buriling"
            ManeuverKind.SLIGHT_LEFT -> "Biroz chaproqqa"
            ManeuverKind.SLIGHT_RIGHT -> "Biroz oʻngroqqa"
            ManeuverKind.SHARP_LEFT -> "Keskin chapga"
            ManeuverKind.SHARP_RIGHT -> "Keskin oʻngga"
            ManeuverKind.UTURN -> "Qayrilib oling"
            ManeuverKind.ROUNDABOUT -> if (roundaboutExit != null && roundaboutExit > 0) {
                "Aylanada $roundaboutExit-chiqish"
            } else {
                "Aylana yoʻl"
            }
            ManeuverKind.ARRIVE -> "Manzilga yetdingiz"
        }
    } else {
        when (kind) {
            ManeuverKind.STRAIGHT -> "Прямо"
            ManeuverKind.LEFT -> "Поверните налево"
            ManeuverKind.RIGHT -> "Поверните направо"
            ManeuverKind.SLIGHT_LEFT -> "Плавно левее"
            ManeuverKind.SLIGHT_RIGHT -> "Плавно правее"
            ManeuverKind.SHARP_LEFT -> "Круто налево"
            ManeuverKind.SHARP_RIGHT -> "Круто направо"
            ManeuverKind.UTURN -> "Разворот"
            ManeuverKind.ROUNDABOUT -> if (roundaboutExit != null && roundaboutExit > 0) {
                "На кольце $roundaboutExit-й съезд"
            } else {
                "Круговое движение"
            }
            ManeuverKind.ARRIVE -> "Вы на месте"
        }
    }

/** Подпись под расстоянием на чипе камеры (`SpeedHUDView.caption` / `genitivePhrase`). */
internal fun cameraGenitiveCaption(type: CameraType, isUz: Boolean): String = if (isUz) {
    when (type) {
        CameraType.StationaryCamera -> "kameragacha"
        CameraType.StationaryRadar, CameraType.IntelligentRadar, CameraType.MobileRadar -> "radargacha"
        CameraType.Tripod -> "uchoyoqqacha"
        CameraType.DpsPost -> "YPX postigacha"
        CameraType.Accident -> "YTHgacha"
        is CameraType.Other -> "nuqtagacha"
    }
} else {
    when (type) {
        CameraType.StationaryCamera -> "до камеры"
        CameraType.StationaryRadar, CameraType.IntelligentRadar, CameraType.MobileRadar -> "до радара"
        CameraType.Tripod -> "до треноги"
        CameraType.DpsPost -> "до поста ДПС"
        CameraType.Accident -> "до ДТП"
        is CameraType.Other -> "до камеры"
    }
}

/** Текстовое направление относительно курса (`ApproachAlertView.directionText`). */
internal fun approachDirectionText(relativeBearing: Double, isUz: Boolean): String =
    when (CameraDirection.classify(relativeBearing)) {
        CameraDirection.AHEAD -> if (isUz) "toʻgʻrida" else "прямо"
        CameraDirection.RIGHT -> if (isUz) "oʻngda" else "справа"
        CameraDirection.BEHIND_RIGHT -> if (isUz) "orqa oʻngda" else "сзади справа"
        CameraDirection.BEHIND_LEFT -> if (isUz) "orqa chapda" else "сзади слева"
        CameraDirection.LEFT -> if (isUz) "chapda" else "слева"
    }

/** Расчёт количества горящих делений шкалы приближения 1:1 с iOS `ceil(share * count)`. */
internal fun approachLitSegments(distanceMeters: Double, radiusMeters: Double, count: Int): Int {
    val safeRadius = radiusMeters.coerceAtLeast(1.0)
    val share = (1.0 - distanceMeters / safeRadius).coerceIn(0.0, 1.0)
    return ceil(share * count).toInt().coerceIn(1, count)
}

/** Склонение количества камер («3 камеры», «5 камер», «0 камер» / UZ «3 kamera»). */
internal fun camerasCountLabel(count: Int, isUz: Boolean): String {
    if (isUz) return "$count\u00A0kamera"
    val mod100 = count % 100
    val mod10 = count % 10
    val word = when {
        mod100 in 11..14 -> "камер"
        mod10 == 1 -> "камера"
        mod10 in 2..4 -> "камеры"
        else -> "камер"
    }
    return "$count\u00A0$word"
}

/** Городской балл пробок (1..10 и уровень цвета 1..4) по снимку `TrafficSnapshot`. */
internal data class CityTrafficScore(
    val value: Int,
    val level: Int,
)

internal fun computeCityTrafficScore(snapshot: TrafficSnapshot?): CityTrafficScore? {
    val edges = snapshot?.edges ?: return null
    if (edges.size < 4) return null
    var sumRatio = 0.0
    var count = 0
    for (e in edges) {
        if (e.modelKmh > 1.0 && e.speedKmh >= 0.0) {
            sumRatio += (e.speedKmh / e.modelKmh).coerceIn(0.0, 1.0)
            count++
        }
    }
    if (count == 0) return null
    val avgRatio = sumRatio / count
    val slowdown = (1.0 - avgRatio).coerceIn(0.0, 1.0)
    val score = (1 + (slowdown * 9.0).roundToInt()).coerceIn(1, 10)
    val level = when {
        score <= 3 -> 1
        score <= 6 -> 2
        score <= 8 -> 3
        else -> 4
    }
    return CityTrafficScore(value = score, level = level)
}

/** Подписи режима голоса для `QuickTogglesBar` (единый язык, §4.7 / §6.5). */
internal fun voiceModeTitle(mode: VoiceMode, isUz: Boolean): String = when (mode) {
    VoiceMode.ALWAYS -> if (isUz) "Barchasi haqida" else "Обо всех"
    VoiceMode.SMART -> if (isUz) "Tezlik oshganda" else "При превышении"
    VoiceMode.OFF -> if (isUz) "Ovozsiz" else "Без голоса"
}

internal fun voiceModeDetail(mode: VoiceMode, isUz: Boolean): String = when (mode) {
    VoiceMode.ALWAYS -> if (isUz) {
        "Yoʻldagi har bir kamera va radar haqida ovoz bilan ogohlantiradi."
    } else {
        "Предупреждает голосом о каждой камере и радаре на пути."
    }
    VoiceMode.SMART -> if (isUz) {
        "Tezlik oshganda, uchoyoq va notanish kameralarda ovoz bilan ogohlantiradi."
    } else {
        "Предупредит при превышении, о треноге и в новых местах. Знакомые — без голоса."
    }
    VoiceMode.OFF -> if (isUz) {
        "Ovoz oʻchirilgan. Kameralar ekranda va signal bilan koʻrsatiladi."
    } else {
        "Голос выключен. Камеры останутся на экране и сигналом."
    }
}

/** Название и иконка ближайшей заправки/зарядки по типу автомобиля (`VehicleEnergy`). */
internal fun nearbyStopMenuLabelAndIcon(energy: VehicleEnergy, isUz: Boolean): Pair<String, String> = when (energy) {
    VehicleEnergy.CNG -> (if (isUz) "Yaqin metan" else "Метан рядом") to "cng"
    VehicleEnergy.LPG -> (if (isUz) "Yaqin propan" else "Пропан рядом") to "lpg"
    VehicleEnergy.ELECTRIC -> (if (isUz) "Yaqin quvvatlash" else "Зарядка рядом") to "charging"
    else -> (if (isUz) "Yaqin AYOQSH" else "АЗС рядом") to "fuel"
}

/** Имя глифа `IconPaths` для вида заведения (`Venue.Kind`). */
internal fun venueKindGlyph(kind: Venue.Kind): String = when (kind) {
    Venue.Kind.FUEL -> "fuel"
    Venue.Kind.CNG -> "cng"
    Venue.Kind.LPG -> "lpg"
    Venue.Kind.CHARGING -> "charging"
    Venue.Kind.HOTEL -> "hotel"
    Venue.Kind.FOOD -> "food"
    Venue.Kind.PARKING -> "parking"
    Venue.Kind.CAR_WASH -> "carWash"
    Venue.Kind.CAR_REPAIR -> "carRepair"
    Venue.Kind.TYRES -> "tyres"
    Venue.Kind.PHARMACY -> "pharmacy"
    Venue.Kind.HOSPITAL -> "hospital"
    Venue.Kind.ATM -> "atm"
    Venue.Kind.SUPERMARKET -> "supermarket"
    Venue.Kind.MALL -> "mall"
    Venue.Kind.MARKET -> "bazaar"
    Venue.Kind.METRO -> "metro"
    Venue.Kind.STATION -> "train"
    Venue.Kind.AIRPORT -> "plane"
    Venue.Kind.UNIVERSITY -> "university"
    Venue.Kind.GOVERNMENT -> "bank"
    Venue.Kind.PLACE -> "pin"
}

/** Локализованное название категории заведения (RU / UZ). */
internal fun venueKindTitle(kind: Venue.Kind, isUz: Boolean): String = if (isUz) {
    when (kind) {
        Venue.Kind.FUEL -> "AYOQSH"
        Venue.Kind.CNG -> "Metan"
        Venue.Kind.LPG -> "Propan"
        Venue.Kind.CHARGING -> "Quvvatlash"
        Venue.Kind.HOTEL -> "Mehmonxona"
        Venue.Kind.FOOD -> "Kafe"
        Venue.Kind.PARKING -> "Avtoturargoh"
        Venue.Kind.CAR_WASH -> "Avtomoyka"
        Venue.Kind.CAR_REPAIR -> "Avtoservis"
        Venue.Kind.TYRES -> "Shinomontaj"
        Venue.Kind.PHARMACY -> "Dorixona"
        Venue.Kind.HOSPITAL -> "Shifoxona"
        Venue.Kind.ATM -> "Bankomat"
        Venue.Kind.SUPERMARKET -> "Supermarket"
        Venue.Kind.MALL -> "Savdo markazi"
        Venue.Kind.MARKET -> "Bozor"
        Venue.Kind.METRO -> "Metro"
        Venue.Kind.STATION -> "Vokzal"
        Venue.Kind.AIRPORT -> "Aeroport"
        Venue.Kind.UNIVERSITY -> "Universitet"
        Venue.Kind.GOVERNMENT -> "Idora"
        Venue.Kind.PLACE -> "Joy"
    }
} else {
    when (kind) {
        Venue.Kind.FUEL -> "АЗС"
        Venue.Kind.CNG -> "Метан"
        Venue.Kind.LPG -> "Пропан"
        Venue.Kind.CHARGING -> "Зарядка"
        Venue.Kind.HOTEL -> "Гостиница"
        Venue.Kind.FOOD -> "Кафе"
        Venue.Kind.PARKING -> "Парковка"
        Venue.Kind.CAR_WASH -> "Автомойка"
        Venue.Kind.CAR_REPAIR -> "Автосервис"
        Venue.Kind.TYRES -> "Шиномонтаж"
        Venue.Kind.PHARMACY -> "Аптека"
        Venue.Kind.HOSPITAL -> "Больница"
        Venue.Kind.ATM -> "Банкомат"
        Venue.Kind.SUPERMARKET -> "Супермаркет"
        Venue.Kind.MALL -> "ТЦ"
        Venue.Kind.MARKET -> "Рынок"
        Venue.Kind.METRO -> "Метро"
        Venue.Kind.STATION -> "Вокзал"
        Venue.Kind.AIRPORT -> "Аэропорт"
        Venue.Kind.UNIVERSITY -> "Вуз"
        Venue.Kind.GOVERNMENT -> "Ведомство"
        Venue.Kind.PLACE -> "Место"
    }
}
