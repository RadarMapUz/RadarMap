package uz.radarmap.designsystem

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uz.radarmap.domain.CameraType

// ==================== Монетки камер и знак лимита (вариант C) ====================

/**
 * Монетка камеры 1:1 с `CameraIcon.swift` (вариант C, задачи 90/93):
 * - Спокойные стационарные камеры — графитовый круг (`#3D4652` / `#2B323B`), красный (`#D93025`) ТОЛЬКО при `alert = true`.
 * - Тренога и передвижной радар — янтарный скруглённый ромб (`1.2×`, `#FFB020`, тёмный глиф `#1C1C1E`, авто-ободок).
 * - Пост ДПС — шиферный `#46525E`; ДТП — красный `#C62828`; прочее — `#556070`.
 */
@Composable
fun CameraCoinIcon(
    type: CameraType,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    alert: Boolean = false,
    dashedRim: Boolean = false,
    shadow: Boolean = false,
) {
    val colors = LocalRadarColors.current
    val emb = colors.cameraEmblem
    val isLiveDiamond = type is CameraType.Tripod || type is CameraType.MobileRadar

    if (isLiveDiamond) {
        val boxSide = size * 1.2f
        val bg = if (alert) emb.alertRed else emb.liveAmber
        val ink = if (alert) Color.White else emb.liveInk
        val rim = if (alert) Color.White else emb.liveRim
        Box(
            modifier = modifier.size(boxSide),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(boxSide)) {
                val sidePx = size.toPx()
                val rectSide = sidePx * 0.80f
                val rimW = (sidePx * 0.06f).coerceAtLeast(1.6.dp.toPx())
                val corner = sidePx * 0.14f
                val topLeft = Offset((this.size.width - rectSide) / 2f, (this.size.height - rectSide) / 2f)
                val dashEffect = if (dashedRim) {
                    PathEffect.dashPathEffect(floatArrayOf(sidePx * 0.12f, sidePx * 0.09f))
                } else null
                rotate(45f) {
                    if (shadow) {
                        drawRoundRect(
                            color = Color(0x4D000000),
                            topLeft = topLeft + Offset(0f, 1.5.dp.toPx()),
                            size = Size(rectSide, rectSide),
                            cornerRadius = CornerRadius(corner, corner),
                        )
                    }
                    drawRoundRect(
                        color = bg,
                        topLeft = topLeft,
                        size = Size(rectSide, rectSide),
                        cornerRadius = CornerRadius(corner, corner),
                    )
                    drawRoundRect(
                        color = rim,
                        topLeft = topLeft,
                        size = Size(rectSide, rectSide),
                        cornerRadius = CornerRadius(corner, corner),
                        style = Stroke(width = rimW, pathEffect = dashEffect),
                    )
                }
            }
            RadarGlyphIcon(
                glyph = RadarFormatting.cameraGlyphName(type),
                tint = ink,
                size = size * 0.62f,
            )
        }
    } else {
        val bg = when {
            alert -> emb.alertRed
            type is CameraType.DpsPost -> emb.postSlate
            type is CameraType.Accident -> emb.accidentRed
            type is CameraType.Other -> emb.otherSlate
            else -> emb.calmCircle
        }
        val rimW = (size.value * 0.08f).dp.coerceAtLeast(2.dp)
        Box(
            modifier = modifier
                .size(size)
                .then(if (shadow) Modifier.shadow(3.dp, CircleShape, ambientColor = Color(0x4D000000), spotColor = Color(0x4D000000)) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(size)) {
                val r = this.size.minDimension / 2f
                val strokeW = rimW.toPx()
                val dashEffect = if (dashedRim) {
                    PathEffect.dashPathEffect(floatArrayOf(this.size.minDimension * 0.12f, this.size.minDimension * 0.09f))
                } else null
                drawCircle(color = bg, radius = r)
                drawCircle(
                    color = Color.White,
                    radius = r - strokeW / 2f,
                    style = Stroke(width = strokeW, pathEffect = dashEffect),
                )
            }
            RadarGlyphIcon(
                glyph = RadarFormatting.cameraGlyphName(type),
                tint = Color.White,
                size = size * 0.58f,
            )
        }
    }
}

/**
 * Дорожный знак ограничения скорости 1:1 с `SpeedLimitSign.swift`:
 * - Белый круг, красное кольцо `#D90D1A` толщиной `0.107 * d`.
 * - При `isAssumed = true` — **пунктирное красное кольцо** (`dash = 0.14 * d`), префикс `"≈"` и масштаб текста `0.82×`.
 * - Для трёхзначных лимитов (`≥ 100`) шрифт сжимается (`0.31 * d` против `0.38 * d`).
 */
@Composable
fun SpeedLimitSign(
    limitKmh: Int,
    modifier: Modifier = Modifier,
    size: Dp = 42.dp,
    isAssumed: Boolean = false,
    glow: Boolean = false,
) {
    val colors = LocalRadarColors.current
    val baseScale = if (limitKmh >= 100) 0.31f else 0.38f
    val fontSize = (size.value * baseScale * (if (isAssumed) 0.82f else 1f)).sp
    val label = if (isAssumed) "≈$limitKmh" else limitKmh.toString()

    Box(
        modifier = modifier
            .size(size)
            .then(
                if (glow) {
                    Modifier.shadow(3.dp, CircleShape, ambientColor = Color(0x40000000), spotColor = Color(0x40000000))
                } else Modifier,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(size)) {
            val d = this.size.minDimension
            val ringPx = (d * 0.107f).coerceAtLeast(2.4.dp.toPx())
            val dashEffect = if (isAssumed) {
                val dash = d * 0.14f
                PathEffect.dashPathEffect(floatArrayOf(dash, dash))
            } else null
            drawCircle(color = Color.White, radius = d / 2f)
            drawCircle(
                color = colors.signRed,
                radius = d / 2f - ringPx / 2f,
                style = Stroke(width = ringPx, pathEffect = dashEffect),
            )
        }
        Text(
            text = label,
            color = Color.Black,
            fontSize = fontSize,
            lineHeight = fontSize,
            fontWeight = FontWeight.Black,
            style = RadarTypography.metric.copy(fontSize = fontSize, lineHeight = fontSize),
            maxLines = 1,
            softWrap = false,
        )
    }
}

// ==================== Кнопки 31D (иерархия Primary / Secondary / Quiet / Pill / Close) ====================

/**
 * Главная жёлтая CTA-кнопка палитры А (`PrimaryButton` из `Components.swift`):
 * жёлтый `#FFD43B`, угольный текст `#1C1C1E`, `19sp SemiBold`, `vertical 16dp`, `radius 16dp`,
 * пружинный отклик `0.97`, неактивная — `alpha 0.45`.
 */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: String? = null,
    trailingIcon: String? = null,
    tint: Color? = null,
) {
    val colors = LocalRadarColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.97f else 1f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 500f),
        label = "primaryScale",
    )
    val bg = tint ?: colors.action
    val fg = if (tint != null) Color.White else colors.onAction

    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        modifier = modifier
            .scale(scale)
            .alpha(if (enabled) 1f else 0.45f)
            .defaultMinSize(minHeight = 54.dp),
        shape = RoundedCornerShape(RadarRadius.medium),
        color = bg,
        contentColor = fg,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                RadarUiIcon(name = icon, tint = fg, size = 19.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = text,
                style = RadarTypography.headline,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (trailingIcon != null) {
                Spacer(Modifier.width(6.dp))
                RadarUiIcon(name = trailingIcon, tint = fg, size = 18.dp)
            }
        }
    }
}

/**
 * Вторичная кнопка 1:1 с `Components.swift`:
 * **поверхность `Theme.surface` + рамка `1dp stroke` + синий текст `Theme.accent`** (`danger` если `destructive`),
 * `19sp SemiBold`, `vertical 16dp`, `radius 16dp` (НИКОГДА не заливается сплошным синим!).
 */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    icon: String? = null,
) {
    val colors = LocalRadarColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.95f else 1f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 500f),
        label = "secondaryScale",
    )
    val fg = if (destructive) colors.danger else colors.accent

    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        modifier = modifier
            .scale(scale)
            .alpha(if (enabled) 1f else 0.45f)
            .defaultMinSize(minHeight = 54.dp),
        shape = RoundedCornerShape(RadarRadius.medium),
        color = colors.surface,
        contentColor = fg,
        border = BorderStroke(1.dp, colors.stroke),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                RadarUiIcon(name = icon, tint = fg, size = 19.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = text,
                style = RadarTypography.headline,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Спокойная полноширинная кнопка 1:1 с `QuietButton`:
 * нейтральная заливка `quietFill`, `19sp SemiBold`, `vertical 16dp`, `radius 16dp`.
 */
@Composable
fun QuietButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    textColor: Color? = null,
    destructive: Boolean = false,
    icon: String? = null,
) {
    val colors = LocalRadarColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.96f else 1f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 500f),
        label = "quietScale",
    )
    val fg = textColor ?: if (destructive) colors.danger else colors.textPrimary

    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        modifier = modifier
            .scale(scale)
            .alpha(if (enabled) 1f else 0.45f)
            .defaultMinSize(minHeight = 52.dp),
        shape = RoundedCornerShape(RadarRadius.medium),
        color = colors.quietFill,
        contentColor = fg,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                RadarUiIcon(name = icon, tint = fg, size = 19.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = text,
                style = RadarTypography.headline,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

enum class PillButtonStyle { ACCENT, QUIET, DESTRUCTIVE }

/**
 * Капсульная кнопка действия внутри строк и баннеров 1:1 с `PillButton` (`Controls.swift`):
 * `Capsule`, `quietFill`, `minHeight 44dp`, `horizontal 14dp`, `15sp SemiBold`.
 */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: PillButtonStyle = PillButtonStyle.ACCENT,
    icon: String? = null,
    enabled: Boolean = true,
) {
    val colors = LocalRadarColors.current
    val fg = when (style) {
        PillButtonStyle.ACCENT -> colors.accent
        PillButtonStyle.QUIET -> colors.textPrimary
        PillButtonStyle.DESTRUCTIVE -> colors.danger
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .alpha(if (enabled) 1f else 0.45f)
            .defaultMinSize(minHeight = RadarRadius.controlSize),
        shape = CircleShape,
        color = colors.quietFill,
        contentColor = fg,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                RadarUiIcon(name = icon, tint = fg, size = 15.dp)
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = text,
                style = RadarTypography.bodyMedium,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Кнопка закрытия 1:1 с `CloseButton` (`Controls.swift`):
 * плоский `30dp` круг `quietFill` с векторным `xmark` (`12dp`, `textSecondary`), область нажатия `44×44dp`, БЕЗ тени и рамки.
 */
@Composable
fun CloseButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Box(
        modifier = modifier
            .size(RadarRadius.controlSize)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(colors.quietFill),
            contentAlignment = Alignment.Center,
        ) {
            RadarUiIcon(name = "xmark", tint = colors.textSecondary, size = 12.dp, strokeScale = 1.25f)
        }
    }
}

/**
 * Круглая кнопка управления поверх карты 1:1 с `CircleControl` (`Controls.swift`):
 * `44×44dp`, `Theme.surface`, рамка `1dp edgeControl`, мягкая тень `#000000 18%`.
 */
@Composable
fun CircleControl(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color? = null,
    contentColor: Color? = null,
    borderColor: Color? = null,
    borderWidth: Dp = 1.dp,
    size: Dp = RadarRadius.controlSize,
    content: @Composable () -> Unit,
) {
    val colors = LocalRadarColors.current
    Surface(
        onClick = onClick,
        modifier = modifier
            .size(size)
            .shadow(
                elevation = 5.dp,
                shape = CircleShape,
                ambientColor = Color(0x2E000000),
                spotColor = Color(0x2E000000),
            ),
        shape = CircleShape,
        color = containerColor ?: colors.surface,
        contentColor = contentColor ?: colors.textPrimary,
        border = BorderStroke(borderWidth, borderColor ?: colors.edgeControl),
    ) {
        Box(contentAlignment = Alignment.Center) {
            content()
        }
    }
}

/** Совместимый алиас на `CircleControl`. */
@Composable
fun CircleActionButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color? = null,
    contentColor: Color? = null,
    size: Dp = RadarRadius.controlSize,
    content: @Composable () -> Unit,
) {
    CircleControl(
        onClick = onClick,
        modifier = modifier,
        containerColor = containerColor,
        contentColor = contentColor,
        size = size,
        content = content,
    )
}

// ==================== Поверхности: StatCard (без тени) vs MapSurface (с тенью) ====================

/**
 * Контентная карточка 1:1 с `.statCard(padding: 16, radius: 16)`:
 * `Theme.surface`, тонкая обводка `1dp edgePanel`, **НОЛЬ тени**.
 */
@Composable
fun StatCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = RadarRadius.medium,
    containerColor: Color? = null,
    showBorder: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalRadarColors.current
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(cornerRadius),
        color = containerColor ?: colors.surface,
        border = if (showBorder) BorderStroke(1.dp, colors.edgePanel) else null,
    ) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}

/**
 * Плавающая панель поверх живой карты 1:1 с `.mapSurface()` / `.liftedBackground()`:
 * сплошная `Theme.surface`, `radius 24dp`, обводка `1dp edgePanel`, тень `panelShadow`.
 */
@Composable
fun MapSurface(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = RadarRadius.panel,
    containerColor: Color? = null,
    borderColor: Color? = null,
    contentPadding: PaddingValues = PaddingValues(14.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalRadarColors.current
    val shape = RoundedCornerShape(cornerRadius)
    Surface(
        modifier = modifier.shadow(
            elevation = 8.dp,
            shape = shape,
            ambientColor = colors.panelShadow,
            spotColor = colors.panelShadow,
        ),
        shape = shape,
        color = containerColor ?: colors.surface,
        border = BorderStroke(1.dp, borderColor ?: colors.edgePanel),
    ) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}

/**
 * Контентная панель без тени (обновлена под 31D: `radius 16dp`, без drop shadow).
 * Для плавающих поверх карты панелей используйте [MapSurface].
 */
@Composable
fun SolidPanel(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = RadarRadius.medium,
    containerColor: Color? = null,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    StatCard(
        modifier = modifier,
        cornerRadius = cornerRadius,
        containerColor = containerColor,
        contentPadding = contentPadding,
        content = content,
    )
}

// ==================== Бейджи, чипы, статусы, шапки, сегменты ====================

/**
 * Круглый нейтральный бейдж иконки 1:1 с `IconBadge` (`Components.swift`):
 * ВСЕГДА нейтральная подложка `quietFill` (без пастельных цветных кругов!), цвет только на самой иконке.
 */
@Composable
fun IconBadge(
    icon: String,
    tint: Color? = null,
    size: Dp = 30.dp,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(colors.quietFill),
        contentAlignment = Alignment.Center,
    ) {
        RadarUiIcon(
            name = icon,
            tint = tint ?: colors.textSecondary,
            size = size * 0.48f,
        )
    }
}

/**
 * Неинтерактивный тег статуса 1:1 с `StatusTag` (`Controls.swift`):
 * нейтральная капсула `quietFill` (без цветной заливки и без рамки), цвет и иконка по уровню важности.
 */
@Composable
fun StatusTag(
    text: String,
    level: StatusLevel = StatusLevel.NEUTRAL,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val ink = colors.roleColor(level)
    val icon = when (level) {
        StatusLevel.ATTENTION -> "exclamationCircle"
        StatusLevel.ALARM -> "warningTriangle"
        else -> null
    }
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(colors.quietFill)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (icon != null) {
            RadarUiIcon(name = icon, tint = ink, size = 12.dp)
        }
        Text(
            text = text,
            style = RadarTypography.captionSemibold,
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Капсульный чип выбора 1:1 с `ChoiceChip` (`Controls.swift`):
 * полная капсула `CircleShape`, БЕЗ рамки, опциональная иконка слева, `minHeight 36dp` в области `44dp`.
 */
@Composable
fun ChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: String? = null,
) {
    val colors = LocalRadarColors.current
    val fg = if (selected) colors.onAccentFill else colors.textPrimary
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = RadarRadius.controlSize)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .defaultMinSize(minHeight = 36.dp)
                .clip(CircleShape)
                .background(if (selected) colors.accentFill else colors.quietFill)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (icon != null) {
                RadarUiIcon(name = icon, tint = fg, size = 15.dp)
            }
            Text(
                text = label,
                style = RadarTypography.bodyMedium,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Совместимый алиас на [ChoiceChip] (капсульный, без рамки). */
@Composable
fun ChoiceChipPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: String? = null,
) = ChoiceChip(label = label, selected = selected, onClick = onClick, modifier = modifier, icon = icon)

/**
 * Компактная верхняя навигационная панель листов 1:1 с iOS `NavigationStack` (`.inline`):
 * центрированный заголовок `17sp SemiBold`, слева «Назад» или «Отмена», справа «Готово» / «Сохранить» или иконки.
 */
@Composable
fun InlineNavBar(
    title: String,
    modifier: Modifier = Modifier,
    leadingLabel: String? = null,
    onLeading: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    backLabel: String? = null,
    trailingLabel: String? = null,
    trailingEnabled: Boolean = true,
    onTrailing: (() -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    val colors = LocalRadarColors.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 50.dp)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        // Левая кнопка («Назад» или текстовая «Отмена»)
        Row(
            modifier = Modifier.align(Alignment.CenterStart),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                Row(
                    modifier = Modifier
                        .defaultMinSize(minHeight = RadarRadius.controlSize)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button, onClick = onBack)
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    RadarUiIcon(name = "chevronLeft", tint = colors.accent, size = 18.dp, strokeScale = 1.2f)
                    if (!backLabel.isNullOrBlank()) {
                        Text(
                            text = backLabel,
                            style = RadarTypography.body,
                            color = colors.accent,
                            maxLines = 1,
                        )
                    }
                }
            } else if (leadingLabel != null && onLeading != null) {
                Box(
                    modifier = Modifier
                        .defaultMinSize(minHeight = RadarRadius.controlSize)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button, onClick = onLeading)
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = leadingLabel,
                        style = RadarTypography.body,
                        color = colors.accent,
                        maxLines = 1,
                    )
                }
            }
        }

        // Заголовок по центру
        Text(
            text = title,
            style = RadarTypography.navTitle,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 88.dp),
        )

        // Правая зона («Готово» / «Сохранить» / кастомные кнопки)
        Row(
            modifier = Modifier.align(Alignment.CenterEnd),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            trailingContent?.invoke()
            if (trailingLabel != null && onTrailing != null) {
                Box(
                    modifier = Modifier
                        .defaultMinSize(minHeight = RadarRadius.controlSize)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = trailingEnabled, role = Role.Button, onClick = onTrailing)
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = trailingLabel,
                        style = RadarTypography.bodyMedium,
                        color = if (trailingEnabled) colors.accent else colors.textTertiary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Шапка коротких штор (`SheetHeader.swift`):
 * `24sp Bold` заголовок, `15sp Regular` подзаголовок, выравнивание по верху, справа [CloseButton] или `"Готово"`.
 */
@Composable
fun SheetHeader(
    title: String,
    subtitle: String? = null,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    doneLabel: String? = null,
    accessory: (@Composable () -> Unit)? = null,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = RadarTypography.title,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = RadarTypography.body,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        accessory?.invoke()
        if (doneLabel != null) {
            Box(
                modifier = Modifier
                    .defaultMinSize(minHeight = RadarRadius.controlSize)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button, onClick = onClose)
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = doneLabel,
                    style = RadarTypography.bodyMedium,
                    color = colors.accent,
                )
            }
        } else {
            CloseButton(onClick = onClose)
        }
    }
}

/**
 * Сегментированный переключатель 1:1 с iOS `.pickerStyle(.segmented)`:
 * единый трек `quietFill` (`radius 10dp`, `padding 3dp`), активная ячейка — `Theme.surface` с мягкой тенью.
 */
@Composable
fun RadarSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.quietFill)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEachIndexed { idx, label ->
            val selected = idx == selectedIndex
            val itemShape = RoundedCornerShape(8.dp)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 32.dp)
                    .then(
                        if (selected) {
                            Modifier
                                .shadow(2.dp, itemShape, ambientColor = Color(0x1F000000), spotColor = Color(0x1F000000))
                                .clip(itemShape)
                                .background(colors.surface)
                        } else {
                            Modifier.clip(itemShape)
                        },
                    )
                    .clickable(enabled = enabled, role = Role.Tab) { onSelect(idx) }
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = if (selected) RadarTypography.captionSemibold else RadarTypography.captionMedium,
                    fontSize = 13.sp,
                    color = if (selected) colors.textPrimary else colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

// ==================== Сгруппированные списки, заголовки, формы, пустые состояния ====================

/** Заголовок секции 1:1 с `GroupTitle` / `FormHeader`: `12sp SemiBold textSecondary`, обычный регистр (НЕ CAPS!). */
@Composable
fun GroupTitle(
    text: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Text(
        text = text,
        style = RadarTypography.captionSemibold,
        color = colors.textSecondary,
        modifier = modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 6.dp),
    )
}

@Composable
fun FormHeader(text: String, modifier: Modifier = Modifier) = GroupTitle(text, modifier)

/** Подпись под секцией формы (`FormFooter`: `12sp Regular textTertiary`). */
@Composable
fun FormFooter(
    text: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Text(
        text = text,
        style = RadarTypography.caption,
        color = colors.textTertiary,
        modifier = modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp),
    )
}

/** Заметка внутри формы/экрана (`FormNote`). */
@Composable
fun FormNote(
    text: String,
    modifier: Modifier = Modifier,
    icon: String? = null,
    iconTint: Color? = null,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (icon != null) {
            RadarUiIcon(
                name = icon,
                tint = iconTint ?: colors.textSecondary,
                size = 14.dp,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
        Text(
            text = text,
            style = RadarTypography.caption,
            color = if (icon != null) colors.textSecondary else colors.textTertiary,
        )
    }
}

/** Единая сгруппированная карточка списка 1:1 с `RowGroup` / `ActionRowGroup` (без тени, `radius 16dp`). */
@Composable
fun RowGroup(
    modifier: Modifier = Modifier,
    showBorder: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    StatCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.medium,
        showBorder = showBorder,
        contentPadding = PaddingValues(0.dp),
        content = content,
    )
}

/** Тонкий делитель внутри [RowGroup]: по умолчанию отступ `58dp` (16 + 30 IconBadge + 12 gap). */
@Composable
fun RowDivider(
    insetStart: Dp = 58.dp,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    HorizontalDivider(
        modifier = modifier.padding(start = insetStart),
        thickness = 0.75.dp,
        color = colors.stroke,
    )
}

/**
 * Универсальная строка 1:1 с `RowContent` (`ListRows.swift`):
 * `IconBadge(30dp)` + заголовок (`15sp`) + опциональная подпись (`12sp textTertiary`) + правое значение + векторный шеврон.
 */
@Composable
fun RowItem(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: String? = null,
    iconTint: Color? = null,
    trailingValue: String? = null,
    trailingValueColor: Color? = null,
    trailingValueBold: Boolean = false,
    showChevron: Boolean = true,
    titleRegular: Boolean = false,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RadarRadius.controlSize)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when {
            leadingContent != null -> leadingContent()
            icon != null -> IconBadge(icon = icon, tint = iconTint ?: colors.textSecondary, size = 30.dp)
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = if (titleRegular) RadarTypography.body else RadarTypography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = RadarTypography.caption,
                    color = colors.textTertiary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!trailingValue.isNullOrBlank()) {
            Text(
                text = trailingValue,
                style = if (trailingValueBold) RadarTypography.bodyBoldNumeral else RadarTypography.body,
                color = trailingValueColor ?: if (trailingValueBold) colors.textPrimary else colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        trailingContent?.invoke()
        if (showChevron) {
            RadarUiIcon(name = "chevronRight", tint = colors.textTertiary, size = 13.dp, strokeScale = 1.2f)
        }
    }
}

/** Совместимая строка Настроек с опциональным `IconBadge(30dp)` и векторным шевроном. */
@Composable
fun SettingsRow(
    title: String,
    subtitle: String? = null,
    trailingValue: String? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: String? = null,
    iconTint: Color? = null,
    attention: Boolean = false,
    showChevron: Boolean = true,
    titleRegular: Boolean = false,
) {
    val colors = LocalRadarColors.current
    RowItem(
        title = title,
        subtitle = subtitle,
        icon = icon,
        iconTint = if (attention) colors.warning else iconTint,
        trailingValue = trailingValue,
        trailingValueColor = if (attention) colors.warning else colors.textSecondary,
        showChevron = showChevron,
        titleRegular = titleRegular,
        onClick = onClick,
        modifier = modifier,
    )
}

@Composable
fun SettingsToggleRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    icon: String? = null,
    iconTint: Color? = null,
    enabled: Boolean = true,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .defaultMinSize(minHeight = 52.dp)
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) {
            IconBadge(icon = icon, tint = iconTint ?: colors.textSecondary, size = 30.dp)
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text = title, style = RadarTypography.body, color = colors.textPrimary)
            if (!subtitle.isNullOrBlank()) {
                Text(text = subtitle, style = RadarTypography.caption, color = colors.textTertiary)
            }
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = colors.accentFill,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = colors.quietFill,
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

/**
 * Пустое состояние 1:1 с `EmptyState` (`ListRows.swift`):
 * центрированный `IconBadge(44dp)` + заголовок `15sp SemiBold` + текст `15sp Regular` + опциональная `SecondaryButton`.
 */
@Composable
fun EmptyState(
    icon: String,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    iconTint: Color? = null,
    actionTitle: String? = null,
    onAction: (() -> Unit)? = null,
    inCard: Boolean = true,
) {
    val colors = LocalRadarColors.current
    val body: @Composable ColumnScope.() -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            IconBadge(icon = icon, tint = iconTint ?: colors.textSecondary, size = 44.dp)
            Text(
                text = title,
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
                textAlign = TextAlign.Center,
            )
            Text(
                text = message,
                style = RadarTypography.body,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
            )
            if (actionTitle != null && onAction != null) {
                Spacer(Modifier.height(4.dp))
                SecondaryButton(
                    text = actionTitle,
                    onClick = onAction,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
    if (inCard) {
        StatCard(modifier = modifier.fillMaxWidth(), contentPadding = PaddingValues(24.dp), content = body)
    } else {
        Column(modifier = modifier.fillMaxWidth().padding(24.dp), content = body)
    }
}

/**
 * Плавающий статусный баннер 1:1 с `StatusBanner.swift`:
 * карточка `Theme.surface` (`radius 24dp`, тень `panelShadow`, тонкая цветная рамка `tint @ 35%`),
 * цветная иконка слева, заголовок `15sp SemiBold` + детали `12sp`, `PillButton` и `CloseButton`.
 */
@Composable
fun StatusBanner(
    text: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    icon: String = "infoCircle",
    accentColor: Color? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    val colors = LocalRadarColors.current
    val tint = accentColor ?: colors.accent
    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.panel,
        containerColor = colors.surface,
        borderColor = tint.copy(alpha = 0.35f),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RadarUiIcon(
                name = icon,
                tint = tint,
                size = 20.dp,
                modifier = Modifier.padding(top = 1.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = text,
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!detail.isNullOrBlank()) {
                    Text(
                        text = detail,
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (actionLabel != null && onAction != null) {
                    Spacer(Modifier.height(2.dp))
                    PillButton(text = actionLabel, onClick = onAction, style = PillButtonStyle.ACCENT)
                }
            }
            if (onDismiss != null) {
                CloseButton(onClick = onDismiss)
            }
        }
    }
}

/** Сворачиваемый блок «Как это работает» 1:1 с `SettingsExplainer`. */
@Composable
fun SettingsExplainer(
    title: String,
    bullets: List<String>,
    modifier: Modifier = Modifier,
    initiallyExpanded: Boolean = false,
) {
    val colors = LocalRadarColors.current
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    StatCard(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(0.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .clickable { expanded = !expanded }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            RadarUiIcon(name = "questionCircle", tint = colors.accent, size = 18.dp)
            Text(
                text = title,
                style = RadarTypography.body,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f),
            )
            RadarUiIcon(
                name = if (expanded) "chevronUp" else "chevronDown",
                tint = colors.textTertiary,
                size = 13.dp,
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HorizontalDivider(thickness = 0.75.dp, color = colors.stroke)
                Spacer(Modifier.height(2.dp))
                bullets.forEach { line ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 7.dp)
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(colors.textTertiary),
                        )
                        Text(
                            text = line,
                            style = RadarTypography.body,
                            color = colors.textSecondary,
                        )
                    }
                }
            }
        }
    }
}

/** Тонкая капсула прогресса `6dp` (`MeterBar`). */
@Composable
fun MeterBar(
    progress: Float,
    modifier: Modifier = Modifier,
    fillColor: Color? = null,
    height: Dp = 6.dp,
) {
    val colors = LocalRadarColors.current
    val clamped = progress.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .height(height)
            .clip(CircleShape)
            .background(colors.quietFill),
    ) {
        if (clamped > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(clamped)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(fillColor ?: colors.accent),
            )
        }
    }
}

/**
 * Кольцо рейтинга вождения 1:1 с `RatingRing`:
 * трек `20%`, цвет дуги по порогам `≥75 / ≥60 / <60`, число внутри — нейтральный `textPrimary`!
 */
@Composable
fun RatingRing(
    score: Int,
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
    strokeWidth: Dp = 5.dp,
    caption: String? = null,
) {
    val colors = LocalRadarColors.current
    val clamped = score.coerceIn(0, 100)
    val arcColor = colors.scoreMarkColor(clamped)

    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(size)) {
            val sw = strokeWidth.toPx()
            val inset = sw / 2f
            val arcSize = Size(this.size.width - sw, this.size.height - sw)
            drawArc(
                color = arcColor.copy(alpha = 0.20f),
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = sw, cap = StrokeCap.Round),
            )
            drawArc(
                color = arcColor,
                startAngle = -90f,
                sweepAngle = 360f * (clamped / 100f),
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = sw, cap = StrokeCap.Round),
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = clamped.toString(),
                style = if (size >= 76.dp) RadarTypography.metric else RadarTypography.headlineNumeral,
                color = colors.textPrimary,
                maxLines = 1,
            )
            if (!caption.isNullOrBlank()) {
                Text(
                    text = caption,
                    style = RadarTypography.captionMedium,
                    color = colors.textSecondary,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Дорожный промпт 1:1 с `RoadPromptCard.swift` (БЕЗ LinearProgressIndicator — только текстовый отсчёт).
 */
@Composable
fun RoadPromptCard(
    title: String,
    subtitle: String? = null,
    countdownText: String? = null,
    primaryLabel: String,
    onPrimary: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    leadingIcon: String? = null,
    leadingIconBg: Color? = null,
    leadingIconTint: Color? = null,
) {
    val colors = LocalRadarColors.current
    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.panel,
        contentPadding = PaddingValues(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (leadingIcon != null) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(leadingIconBg ?: colors.quietFill),
                    contentAlignment = Alignment.Center,
                ) {
                    RadarUiIcon(
                        name = leadingIcon,
                        tint = leadingIconTint ?: colors.textPrimary,
                        size = 20.dp,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(text = title, style = RadarTypography.headlineNumeral, color = colors.textPrimary)
                if (!subtitle.isNullOrBlank()) {
                    Text(text = subtitle, style = RadarTypography.captionMedium, color = colors.textSecondary)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            if (secondaryLabel != null && onSecondary != null) {
                Surface(
                    onClick = onSecondary,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 52.dp),
                    shape = RoundedCornerShape(RadarRadius.control),
                    color = colors.quietFill,
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 12.dp)) {
                        Text(text = secondaryLabel, style = RadarTypography.bodyBoldNumeral, color = colors.textPrimary, maxLines = 1)
                    }
                }
            }
            Surface(
                onClick = onPrimary,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 52.dp),
                shape = RoundedCornerShape(RadarRadius.control),
                color = colors.accentFill,
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 12.dp)) {
                    Text(text = primaryLabel, style = RadarTypography.bodyBoldNumeral, color = colors.onAccentFill, maxLines = 1)
                }
            }
        }
        if (!countdownText.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = countdownText,
                style = RadarTypography.captionMedium,
                color = colors.textTertiary,
            )
        }
    }
}

/** Совместимая компактная плитка метрики без тени (31D). */
@Composable
fun MetricTile(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    valueColor: Color? = null,
) {
    val colors = LocalRadarColors.current
    StatCard(modifier = modifier, cornerRadius = RadarRadius.medium, contentPadding = PaddingValues(14.dp)) {
        Text(
            text = value,
            style = RadarTypography.titleNumeral,
            color = valueColor ?: colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            style = RadarTypography.caption,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
