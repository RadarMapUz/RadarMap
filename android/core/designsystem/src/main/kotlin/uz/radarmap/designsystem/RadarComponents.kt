package uz.radarmap.designsystem

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import uz.radarmap.domain.CameraType
import kotlin.math.max

// ==================== Монетки камер и знак лимита (вариант D «Яркие камеры») ====================

private const val SQRT_2 = 1.4142135f

/**
 * Монетка камеры 1:1 с `CameraIcon.swift` / `CameraGlyph.swift` (вариант D «Яркие камеры»):
 * - Единый layout-размер `size × size` для круга и ромба (ромб с размахом `1.2×size` выступает на `0.1×size`, не ломая строки!).
 * - Для круга и ромба со сплошным кантом сперва заливается внешний контур цвета `rim`, затем внутренний фон `bg` (ноль бахромы по краю).
 * - Для треноги и передвижного радара: `active = true` — янтарный ромб `#FFA000` с тёмным глифом и тёмным кантом `#1C1C1E`; `active = false` — графит `#3D4652` с белым глифом и белым кантом; `alert = true` — красный `#D93025`.
 */
@Composable
fun CameraCoinIcon(
    type: CameraType,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    alert: Boolean = false,
    dashedRim: Boolean = false,
    @Suppress("UNUSED_PARAMETER") shadow: Boolean = false,
    active: Boolean = false,
    fillOverride: Color? = null,
    inkOverride: Color? = null,
    rimOverride: Color? = null,
) {
    val isLiveDiamond = CameraEmblem.isLiveMark(type)
    val bg = fillOverride ?: CameraEmblem.fill(type, alert = alert, active = active)
    val ink = inkOverride ?: CameraEmblem.ink(type, alert = alert, active = active)
    val rim = rimOverride ?: CameraEmblem.rim(type, alert = alert, active = active)

    if (isLiveDiamond) {
        Box(
            modifier = modifier.size(size),
            contentAlignment = Alignment.Center,
        ) {
            Spacer(
                modifier = Modifier
                    .size(size)
                    .drawWithCache {
                        val sidePx = this.size.minDimension
                        val span = sidePx * 1.2f
                        val outerSide = span / SQRT_2
                        val rimW = (sidePx * 0.06f).coerceAtLeast(1.6.dp.toPx())
                        val outerCorner = sidePx * 0.14f
                        val outerTopLeft = Offset(
                            (this.size.width - outerSide) / 2f,
                            (this.size.height - outerSide) / 2f,
                        )
                        val outerSize = Size(outerSide, outerSide)
                        val outerRadius = CornerRadius(outerCorner, outerCorner)

                        val innerSide = (outerSide - 2f * rimW).coerceAtLeast(0f)
                        val innerCorner = (outerCorner - rimW * 0.4f).coerceAtLeast(1f)
                        val innerTopLeft = Offset(
                            (this.size.width - innerSide) / 2f,
                            (this.size.height - innerSide) / 2f,
                        )
                        val innerSize = Size(innerSide, innerSide)
                        val innerRadius = CornerRadius(innerCorner, innerCorner)

                        val midSide = (outerSide - rimW).coerceAtLeast(0f)
                        val midTopLeft = Offset(
                            (this.size.width - midSide) / 2f,
                            (this.size.height - midSide) / 2f,
                        )
                        val midSize = Size(midSide, midSide)
                        val dashEffect = if (dashedRim) {
                            PathEffect.dashPathEffect(floatArrayOf(sidePx * 0.14f, sidePx * 0.09f))
                        } else null
                        val dashedStroke = if (dashEffect != null) {
                            Stroke(width = rimW, join = StrokeJoin.Round, pathEffect = dashEffect)
                        } else null

                        onDrawBehind {
                            rotate(45f) {
                                if (dashedStroke != null) {
                                    drawRoundRect(
                                        color = bg,
                                        topLeft = outerTopLeft,
                                        size = outerSize,
                                        cornerRadius = outerRadius,
                                    )
                                    drawRoundRect(
                                        color = rim,
                                        topLeft = midTopLeft,
                                        size = midSize,
                                        cornerRadius = outerRadius,
                                        style = dashedStroke,
                                    )
                                } else {
                                    drawRoundRect(
                                        color = rim,
                                        topLeft = outerTopLeft,
                                        size = outerSize,
                                        cornerRadius = outerRadius,
                                    )
                                    drawRoundRect(
                                        color = bg,
                                        topLeft = innerTopLeft,
                                        size = innerSize,
                                        cornerRadius = innerRadius,
                                    )
                                }
                            }
                        }
                    },
            )
            RadarGlyphIcon(
                glyph = RadarFormatting.cameraGlyphName(type),
                tint = ink,
                size = size * 0.68f,
            )
        }
    } else {
        Box(
            modifier = modifier.size(size),
            contentAlignment = Alignment.Center,
        ) {
            Spacer(
                modifier = Modifier
                    .size(size)
                    .drawWithCache {
                        val sidePx = this.size.minDimension
                        val r = sidePx / 2f
                        val strokeW = (sidePx * 0.08f).coerceAtLeast(2.dp.toPx())
                        val dashEffect = if (dashedRim) {
                            PathEffect.dashPathEffect(floatArrayOf(sidePx * 0.12f, sidePx * 0.09f))
                        } else null
                        val dashedStroke = if (dashEffect != null) Stroke(width = strokeW, pathEffect = dashEffect) else null
                        onDrawBehind {
                            if (dashedStroke != null) {
                                drawCircle(color = bg, radius = r)
                                drawCircle(color = rim, radius = (r - strokeW / 2f).coerceAtLeast(0f), style = dashedStroke)
                            } else {
                                // Сплошной внешний диск цвета канта -> внутренний фон (ноль тёмной бахромы по контуру)
                                drawCircle(color = rim, radius = r)
                                drawCircle(color = bg, radius = (r - strokeW).coerceAtLeast(0f))
                            }
                        }
                    },
            )
            RadarGlyphIcon(
                glyph = RadarFormatting.cameraGlyphName(type),
                tint = ink,
                size = size * 0.60f,
            )
        }
    }
}

/**
 * Дорожный знак ограничения скорости 1:1 с `SpeedLimitSign.swift`:
 * - Цифра масштабируется от физического диаметра знака (`toSp()` через `LocalDensity`), поэтому не вылезает
 *   за красное кольцо даже при системном `fontScale = 1.3×+`.
 * - Минимальная толщина кольца `1.8.dp`, `drawWithCache` без аллокаций на кадре.
 */
@Composable
fun SpeedLimitSign(
    limitKmh: Int,
    modifier: Modifier = Modifier,
    size: Dp = 42.dp,
    isAssumed: Boolean = false,
    @Suppress("UNUSED_PARAMETER") glow: Boolean = false,
) {
    val colors = LocalRadarColors.current
    val density = LocalDensity.current
    val baseScale = if (limitKmh >= 100) 0.31f else 0.38f
    val fontSize = with(density) { (size * baseScale * (if (isAssumed) 0.82f else 1f)).toSp() }
    val label = if (isAssumed) "≈$limitKmh" else limitKmh.toString()

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        Spacer(
            modifier = Modifier
                .size(size)
                .drawWithCache {
                    val d = this.size.minDimension
                    val ringPx = (d * 0.107f).coerceAtLeast(1.8.dp.toPx())
                    val dashEffect = if (isAssumed) {
                        val dash = d * 0.14f
                        PathEffect.dashPathEffect(floatArrayOf(dash, dash))
                    } else null
                    val ringStroke = Stroke(width = ringPx, pathEffect = dashEffect)
                    onDrawBehind {
                        drawCircle(color = Color.White, radius = d / 2f)
                        drawCircle(color = colors.signRed, radius = d / 2f - ringPx / 2f, style = ringStroke)
                    }
                },
        )
        Text(
            text = label,
            color = Color.Black,
            fontSize = fontSize,
            lineHeight = fontSize,
            fontWeight = FontWeight.Bold,
            style = RadarTypography.metric.copy(fontSize = fontSize, lineHeight = fontSize),
            maxLines = 1,
            softWrap = false,
        )
    }
}

// ==================== Кнопки 31D (иерархия, хаптик, отклик и защита от обрезки UZ) ====================

/** Главная жёлтая CTA-кнопка палитры А (`PrimaryButton`). */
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
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.97f else 1f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 500f),
        label = "primaryScale",
    )
    val bg = tint ?: colors.action
    val fg = if (tint != null) Color.White else colors.onAction
    val textStyle = if (text.length > 24) RadarTypography.bodyMedium else RadarTypography.headline

    Surface(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onClick()
        },
        enabled = enabled,
        interactionSource = interaction,
        modifier = modifier
            .scale(scale)
            .alpha(if (enabled) 1f else 0.45f)
            .defaultMinSize(minHeight = 52.dp),
        shape = RoundedCornerShape(RadarRadius.cornerInner),
        color = bg,
        contentColor = fg,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.edge),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                RadarUiIcon(name = icon, tint = fg, size = 19.dp)
                Spacer(Modifier.width(RadarSpace.gap))
            }
            Text(
                text = text,
                style = textStyle,
                color = fg,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (trailingIcon != null) {
                Spacer(Modifier.width(RadarSpace.gap))
                RadarUiIcon(name = trailingIcon, tint = fg, size = 18.dp)
            }
        }
    }
}

/**
 * Вторичная кнопка 1:1 с `Components.swift`:
 * поверхность `Theme.surface` + рамка `1dp stroke` + синий текст `Theme.accent` (`danger` если `destructive`).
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
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.96f else 1f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 500f),
        label = "secondaryScale",
    )
    val fg = if (destructive) colors.danger else colors.accent
    val textStyle = if (text.length > 22) RadarTypography.bodyMedium else RadarTypography.headline

    Surface(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
        enabled = enabled,
        interactionSource = interaction,
        modifier = modifier
            .scale(scale)
            .alpha(if (enabled) 1f else 0.45f)
            .defaultMinSize(minHeight = 52.dp),
        shape = RoundedCornerShape(RadarRadius.cornerInner),
        color = colors.surface,
        contentColor = fg,
        border = BorderStroke(1.dp, colors.stroke),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.edge),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                RadarUiIcon(name = icon, tint = fg, size = 18.dp)
                Spacer(Modifier.width(RadarSpace.gap))
            }
            Text(
                text = text,
                style = textStyle,
                color = fg,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Спокойная полноширинная кнопка 1:1 с `QuietButton`. */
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
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.96f else 1f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 500f),
        label = "quietScale",
    )
    val fg = textColor ?: if (destructive) colors.danger else colors.textPrimary
    val textStyle = if (text.length > 22) RadarTypography.bodyMedium else RadarTypography.headline

    Surface(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
        enabled = enabled,
        interactionSource = interaction,
        modifier = modifier
            .scale(scale)
            .alpha(if (enabled) 1f else 0.45f)
            .defaultMinSize(minHeight = 52.dp),
        shape = RoundedCornerShape(RadarRadius.cornerInner),
        color = colors.quietFill,
        contentColor = fg,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.edge),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                RadarUiIcon(name = icon, tint = fg, size = 18.dp)
                Spacer(Modifier.width(RadarSpace.gap))
            }
            Text(
                text = text,
                style = textStyle,
                color = fg,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

enum class PillButtonStyle { ACCENT, QUIET, DESTRUCTIVE }

/** Кнопка действия внутри карточек, строк и баннеров 1:1 с `PillButton` (`cornerInner`, 44 dp). */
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
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.95f else 1f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 520f),
        label = "pillScale",
    )
    val fg = when (style) {
        PillButtonStyle.ACCENT -> colors.accent
        PillButtonStyle.QUIET -> colors.textPrimary
        PillButtonStyle.DESTRUCTIVE -> colors.danger
    }
    Surface(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
        enabled = enabled,
        interactionSource = interaction,
        modifier = modifier
            .scale(scale)
            .alpha(if (enabled) 1f else 0.45f)
            .defaultMinSize(minHeight = RadarRadius.controlSize),
        shape = RoundedCornerShape(RadarRadius.cornerInner),
        color = colors.quietFill,
        contentColor = fg,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = RadarSpace.edge, vertical = RadarSpace.gap),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                RadarUiIcon(name = icon, tint = fg, size = 15.dp)
                Spacer(Modifier.width(RadarSpace.gap))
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

/** Плоская кнопка закрытия 1:1 с `CloseButton` (`30dp` круг в области `44×44dp`). */
@Composable
fun CloseButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.90f else 1f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 550f),
        label = "closeScale",
    )
    Box(
        modifier = modifier
            .size(RadarRadius.controlSize)
            .scale(scale)
            .clip(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            ),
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
 * Круглая кнопка управления поверх карты 1:1 с `CircleControl`:
 * сплошная поверхность `surface` и кромка 1 dp `edgeOverMap`, БЕЗ тени (`docs/design_language.md`, §1.3).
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
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 520f),
        label = "circleScale",
    )

    Surface(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
        interactionSource = interaction,
        modifier = modifier
            .scale(scale)
            .size(size),
        shape = CircleShape,
        color = containerColor ?: colors.surface,
        contentColor = contentColor ?: colors.textPrimary,
        border = BorderStroke(borderWidth, borderColor ?: colors.edgeOverMap),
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

// ==================== Поверхности: StatCard (edgePanel) и MapSurface / MapChip (edgeOverMap) ====================

/** Контентная карточка в листах 1:1 с `.statCard()` (`cornerPanel` 20 dp, кромка `edgePanel` 1 dp, НОЛЬ тени). */
@Composable
fun StatCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = RadarRadius.cornerPanel,
    containerColor: Color? = null,
    showBorder: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(RadarSpace.edge),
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
 * Плавающая панель поверх карты 1:1 с `.mapSurface()`:
 * сплошная поверхность `surface`, радиус `cornerPanel` (20 dp), кромка 1 dp `edgeOverMap`, НОЛЬ тени.
 */
@Composable
fun MapSurface(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = RadarRadius.cornerPanel,
    containerColor: Color? = null,
    borderColor: Color? = null,
    contentPadding: PaddingValues = PaddingValues(RadarSpace.inset),
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalRadarColors.current
    val shape = RoundedCornerShape(cornerRadius)
    Surface(
        modifier = modifier,
        shape = shape,
        color = containerColor ?: colors.surface,
        border = BorderStroke(1.dp, borderColor ?: colors.edgeOverMap),
    ) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}

/**
 * Капсульный чип поверх карты 1:1 с `MapChip.swift`:
 * `surface` + кромка 1 dp `edgeOverMap`, высота 44 dp (нажимаемый) или 36 dp (справочный), БЕЗ тени.
 */
@Composable
fun MapChip(
    title: String,
    modifier: Modifier = Modifier,
    caption: String? = null,
    glyphIcon: String? = null,
    glyphBackground: Color? = null,
    glyphTint: Color? = null,
    onClick: (() -> Unit)? = null,
) {
    val colors = LocalRadarColors.current
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && onClick != null) 0.96f else 1f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 520f),
        label = "mapChipScale",
    )
    val shape = RoundedCornerShape(50)
    val hasGlyph = glyphIcon != null
    val chipModifier = modifier
        .scale(scale)
        .defaultMinSize(minHeight = if (onClick != null) RadarRadius.controlSize else 36.dp)

    val rowContent: @Composable () -> Unit = {
        Row(
            modifier = Modifier.padding(
                start = if (hasGlyph) RadarSpace.gap else RadarSpace.inset,
                end = RadarSpace.inset,
                top = RadarSpace.tight,
                bottom = RadarSpace.tight,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
        ) {
            if (glyphIcon != null) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(glyphBackground ?: colors.accentFill),
                    contentAlignment = Alignment.Center,
                ) {
                    RadarUiIcon(
                        name = glyphIcon,
                        tint = glyphTint ?: colors.onAccentFill,
                        size = 14.dp,
                        strokeScale = 1.15f,
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                Text(
                    text = title,
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!caption.isNullOrBlank()) {
                    Text(
                        text = caption,
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    if (onClick != null) {
        Surface(
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
            interactionSource = interaction,
            modifier = chipModifier,
            shape = shape,
            color = colors.surface,
            contentColor = colors.textPrimary,
            border = BorderStroke(1.dp, colors.edgeOverMap),
            content = rowContent,
        )
    } else {
        Surface(
            modifier = chipModifier,
            shape = shape,
            color = colors.surface,
            contentColor = colors.textPrimary,
            border = BorderStroke(1.dp, colors.edgeOverMap),
            content = rowContent,
        )
    }
}

@Composable
fun SolidPanel(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = RadarRadius.cornerPanel,
    containerColor: Color? = null,
    contentPadding: PaddingValues = PaddingValues(RadarSpace.edge),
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
 * Знак-иконка строки 1:1 с `IconBadge` / `IconTone.look` (единый язык дизайна, §3):
 * 1. `IconBadgeStyle.GLYPH`: цветной глиф на тихом круге `quietFill`.
 * 2. Явный `tone`: для [IconTone.RED] + символа камеры -> `CameraCoinIcon`, иначе `IconTile`.
 * 3. Незаданное (`tint == textTertiary`): тихий круг `quietFill` + глиф `textTertiary`.
 * 4. Символы монеток камер -> `CameraCoinIcon`.
 * 5. Без явного `tone` -> нейтральная плитка `IconTile(icon, IconTone.NEUTRAL, size)` (без радуги по символу/цвету).
 */
@Composable
fun IconBadge(
    icon: String,
    tint: Color? = null,
    size: Dp = RowMetrics.badge,
    modifier: Modifier = Modifier,
    tone: IconTone? = null,
    cameraActive: Boolean = false,
    style: IconBadgeStyle = IconBadgeStyle.AUTO,
) {
    val colors = LocalRadarColors.current
    val isDark = !colors.isDaylight

    if (style == IconBadgeStyle.GLYPH) {
        val glyphTint = tint ?: tone?.ink(isDark) ?: colors.textSecondary
        val cameraType = cameraTypeForSymbol(icon, allowGenericOther = tone == IconTone.RED)
        Box(
            modifier = modifier
                .size(size)
                .clip(CircleShape)
                .background(colors.quietFill),
            contentAlignment = Alignment.Center,
        ) {
            if (cameraType != null) {
                RadarGlyphIcon(
                    glyph = RadarFormatting.cameraGlyphName(cameraType),
                    tint = glyphTint,
                    size = size * 0.56f,
                )
            } else {
                RadarUiIcon(
                    name = icon,
                    tint = glyphTint,
                    size = size * 0.44f,
                    strokeScale = 1.15f,
                )
            }
        }
        return
    }

    if (tone != null) {
        if (tone == IconTone.RED) {
            val cameraType = cameraTypeForSymbol(icon, allowGenericOther = true)
            if (cameraType != null) {
                CameraCoinIcon(
                    type = cameraType,
                    modifier = modifier,
                    size = size,
                    active = cameraActive,
                )
                return
            }
        }
        IconTile(icon = icon, tone = tone, modifier = modifier, size = size)
        return
    }

    if (tint == colors.textTertiary) {
        Box(
            modifier = modifier
                .size(size)
                .clip(CircleShape)
                .background(colors.quietFill),
            contentAlignment = Alignment.Center,
        ) {
            RadarUiIcon(
                name = icon,
                tint = colors.textTertiary,
                size = size * 0.44f,
                strokeScale = 1.15f,
            )
        }
        return
    }

    val discCamera = cameraTypeForSymbol(icon, allowGenericOther = false)
    if (discCamera != null) {
        CameraCoinIcon(
            type = discCamera,
            modifier = modifier,
            size = size,
            active = cameraActive,
        )
        return
    }

    IconTile(icon = icon, tone = IconTone.NEUTRAL, modifier = modifier, size = size)
}

/** Неинтерактивный тег статуса 1:1 с `StatusTag` (`cornerSmall` 8 dp, `quietFill`). */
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
            .clip(RoundedCornerShape(RadarRadius.cornerSmall))
            .background(colors.quietFill)
            .padding(horizontal = RadarSpace.gap, vertical = RadarSpace.tight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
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

/** Капсульный чип выбора 1:1 с `ChoiceChip` (без рамки, хаптик, отклик, опциональная мини-плитка `IconTile` 22dp). */
@Composable
fun ChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: String? = null,
    tone: IconTone? = null,
) {
    val colors = LocalRadarColors.current
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.95f else 1f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 520f),
        label = "chipScale",
    )
    val fg = if (selected) colors.onAccentFill else colors.textPrimary
    val hasTile = tone != null && icon != null
    val capsule = RoundedCornerShape(50)
    Box(
        modifier = modifier
            .scale(scale)
            .defaultMinSize(minHeight = RadarRadius.controlSize)
            .clip(capsule)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .defaultMinSize(minHeight = 36.dp)
                .clip(capsule)
                .background(if (selected) colors.accentFill else colors.quietFill)
                .padding(
                    start = if (hasTile) RadarSpace.gap else RadarSpace.inset,
                    end = RadarSpace.inset,
                    top = RadarSpace.tight,
                    bottom = RadarSpace.tight,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (hasTile) RadarSpace.gap else RadarSpace.tight),
        ) {
            if (icon != null && tone != null) {
                IconTile(icon = icon, tone = tone, size = 22.dp, onAccent = selected)
            } else if (icon != null) {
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

@Composable
fun ChoiceChipPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: String? = null,
    tone: IconTone? = null,
) = ChoiceChip(label = label, selected = selected, onClick = onClick, modifier = modifier, icon = icon, tone = tone)

/**
 * Компактная навигационная панель 1:1 с iOS `NavigationStack` (`.inline`).
 * Использует кастомный `Layout`: сначала измеряет левую и правую зоны, затем центрирует `title`,
 * если он свободно помещается, иначе аккуратно размещает его ровно между кнопками (НОЛЬ наложений на 360dp!).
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
    val haptic = LocalHapticFeedback.current
    // Если заголовок длинный (>16 симв.) — сокращаем кнопку назад до шеврона, как делает iOS NavigationBar
    val effectiveBackLabel = if (title.length > 16) null else backLabel

    Layout(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RadarRadius.controlSize)
            .padding(horizontal = RadarSpace.gap, vertical = RadarSpace.tight),
        content = {
            // Slot 0: Leading
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) {
                    Row(
                        modifier = Modifier
                            .defaultMinSize(minWidth = RadarRadius.controlSize, minHeight = RadarRadius.controlSize)
                            .clip(RoundedCornerShape(RadarRadius.cornerSmall))
                            .clickable(role = Role.Button) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onBack()
                            }
                            .padding(horizontal = RadarSpace.gap, vertical = RadarSpace.gap),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                    ) {
                        RadarUiIcon(name = "chevronLeft", tint = colors.accent, size = 18.dp, strokeScale = 1.2f)
                        if (!effectiveBackLabel.isNullOrBlank()) {
                            Text(
                                text = effectiveBackLabel,
                                style = RadarTypography.body,
                                color = colors.accent,
                                maxLines = 1,
                            )
                        }
                    }
                } else if (leadingLabel != null && onLeading != null) {
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = RadarRadius.controlSize, minHeight = RadarRadius.controlSize)
                            .clip(RoundedCornerShape(RadarRadius.cornerSmall))
                            .clickable(role = Role.Button) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onLeading()
                            }
                            .padding(horizontal = RadarSpace.inset, vertical = RadarSpace.gap),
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

            // Slot 1: Trailing
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
            ) {
                trailingContent?.invoke()
                if (trailingLabel != null && onTrailing != null) {
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = RadarRadius.controlSize, minHeight = RadarRadius.controlSize)
                            .clip(RoundedCornerShape(RadarRadius.cornerSmall))
                            .clickable(enabled = trailingEnabled, role = Role.Button) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onTrailing()
                            }
                            .padding(horizontal = RadarSpace.inset, vertical = RadarSpace.gap),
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

            // Slot 2: Title
            Text(
                text = title,
                style = RadarTypography.navTitle,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
    ) { measurables, constraints ->
        val totalW = constraints.maxWidth
        val gapPx = RadarSpace.gap.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val leadingPlaceable = measurables[0].measure(loose)
        val trailingPlaceable = measurables[1].measure(loose)

        val leftUsed = if (leadingPlaceable.width > 0) leadingPlaceable.width + gapPx else 0
        val rightUsed = if (trailingPlaceable.width > 0) trailingPlaceable.width + gapPx else 0
        val availableBetween = (totalW - leftUsed - rightUsed).coerceAtLeast(0)

        val titlePlaceable = measurables[2].measure(
            Constraints(minWidth = 0, maxWidth = availableBetween, minHeight = 0, maxHeight = constraints.maxHeight),
        )

        val height = max(
            RadarRadius.controlSize.roundToPx(),
            max(leadingPlaceable.height, max(trailingPlaceable.height, titlePlaceable.height)),
        )

        layout(totalW, height) {
            leadingPlaceable.placeRelative(0, (height - leadingPlaceable.height) / 2)
            trailingPlaceable.placeRelative(totalW - trailingPlaceable.width, (height - trailingPlaceable.height) / 2)

            val idealCenterX = (totalW - titlePlaceable.width) / 2
            val titleX = idealCenterX.coerceIn(leftUsed, (totalW - rightUsed - titlePlaceable.width).coerceAtLeast(leftUsed))
            titlePlaceable.placeRelative(titleX, (height - titlePlaceable.height) / 2)
        }
    }
}

/**
 * Единая шапка всех листов 1:1 с Stage 0 `SheetHeader.swift`:
 * заголовок `24 sp Bold`, необязательная подпись `15 sp Regular`,
 * необязательная 44 dp кнопка «Назад», справа аксессуар и «Готово» / `CloseButton` (44 dp).
 */
@Composable
fun SheetHeader(
    title: String,
    subtitle: String? = null,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    doneLabel: String? = null,
    accessory: (@Composable () -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(bottom = RadarSpace.gap),
) {
    val colors = LocalRadarColors.current
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(contentPadding),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
    ) {
        if (onBack != null) {
            Box(
                modifier = Modifier
                    .size(RadarRadius.controlSize)
                    .clip(CircleShape)
                    .clickable(role = Role.Button) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onBack()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(colors.quietFill),
                    contentAlignment = Alignment.Center,
                ) {
                    RadarUiIcon(name = "chevronLeft", tint = colors.textPrimary, size = 14.dp, strokeScale = 1.2f)
                }
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(top = RadarSpace.tight),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
        ) {
            Text(
                text = title,
                style = RadarTypography.title,
                color = colors.textPrimary,
                maxLines = 2,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = RadarTypography.body,
                    color = colors.textSecondary,
                    maxLines = 2,
                )
            }
        }
        accessory?.invoke()
        if (doneLabel != null) {
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = RadarRadius.controlSize, minHeight = RadarRadius.controlSize)
                    .clip(RoundedCornerShape(RadarRadius.cornerInner))
                    .clickable(role = Role.Button) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClose()
                    }
                    .padding(horizontal = RadarSpace.inset, vertical = RadarSpace.gap),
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
 * Поле поиска под `SheetHeader` (1:1 с `SheetSearchField.swift`):
 * радиус `cornerInner` (12 dp), кромка `edgePanel` 1 dp, мишень касания `48 dp`,
 * автофокус при открытии и 48 dp кнопка очистки.
 */
@Composable
fun SheetSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    autoFocus: Boolean = false,
    focusRequester: FocusRequester = remember { FocusRequester() },
    clearContentDescription: String? = null,
    onSearch: (() -> Unit)? = null,
) {
    val colors = LocalRadarColors.current
    val haptic = LocalHapticFeedback.current
    val keyboard = LocalSoftwareKeyboardController.current
    val shape = RoundedCornerShape(RadarRadius.cornerInner)

    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            runCatching { focusRequester.requestFocus() }
            keyboard?.show()
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                runCatching { focusRequester.requestFocus() }
                keyboard?.show()
            },
        shape = shape,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.edgePanel),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .padding(
                    start = RadarSpace.inset,
                    end = if (query.isEmpty()) RadarSpace.inset else 0.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
        ) {
            RadarUiIcon(
                name = "search",
                tint = colors.textSecondary,
                size = 16.dp,
                strokeScale = 1.15f,
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = RadarSpace.inset),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = RadarTypography.headline,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = RadarTypography.headline.copy(color = colors.textPrimary),
                    cursorBrush = SolidColor(colors.accent),
                    keyboardOptions = KeyboardOptions(
                        imeAction = ImeAction.Search,
                        autoCorrectEnabled = false,
                    ),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            onSearch?.invoke()
                            keyboard?.hide()
                        },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                )
            }
            if (query.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .then(
                            if (clearContentDescription != null) {
                                Modifier.semantics { contentDescription = clearContentDescription }
                            } else Modifier,
                        )
                        .clickable(role = Role.Button) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onQueryChange("")
                            runCatching { focusRequester.requestFocus() }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(colors.quietFill),
                        contentAlignment = Alignment.Center,
                    ) {
                        RadarUiIcon(name = "xmark", tint = colors.textTertiary, size = 12.dp, strokeScale = 1.25f)
                    }
                }
            }
        }
    }
}

/**
 * Сегментированный переключатель 1:1 с iOS `.pickerStyle(.segmented)` (без теней):
 * трек `cornerInner` (12 dp), активная пилюля `cornerSmall` (8 dp) с кромкой `edgePanel` 1 dp.
 */
@Composable
fun RadarSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (options.isEmpty()) return
    val colors = LocalRadarColors.current
    val haptic = LocalHapticFeedback.current
    val safeIndex = selectedIndex.coerceIn(0, options.lastIndex)
    val trackColor = if (colors.isDaylight) Color(0xFFE9E9EC) else Color(0xFF141414)
    val thumbColor = if (colors.isDaylight) colors.surface else Color(0xFF333336)
    val thumbBorder = BorderStroke(1.dp, colors.edgePanel)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(RadarRadius.cornerInner))
            .background(trackColor)
            .padding(RadarSpace.tight),
    ) {
        val segWidth = maxWidth / options.size
        val thumbOffset by animateDpAsState(
            targetValue = segWidth * safeIndex,
            animationSpec = spring(dampingRatio = 0.82f, stiffness = 460f),
            label = "segmentSlide",
        )
        val thumbShape = RoundedCornerShape(RadarRadius.cornerSmall)

        // Скользящая подложка активного сегмента (без тени — отделяется кромкой 1 dp)
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .width(segWidth)
                .height(36.dp)
                .clip(thumbShape)
                .background(thumbColor)
                .border(thumbBorder, thumbShape),
        )

        Row(modifier = Modifier.fillMaxWidth()) {
            options.forEachIndexed { idx, label ->
                val selected = idx == safeIndex
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .clip(thumbShape)
                        .clickable(enabled = enabled, role = Role.Tab) {
                            if (idx != safeIndex) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(idx)
                            }
                        }
                        .padding(horizontal = RadarSpace.tight),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = if (selected) RadarTypography.captionSemibold else RadarTypography.caption,
                        color = if (selected) colors.textPrimary else colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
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
        modifier = modifier.padding(
            start = RadarSpace.tight,
            end = RadarSpace.tight,
            top = RadarSpace.gap,
            bottom = RadarSpace.gap,
        ),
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
        modifier = modifier.padding(
            start = RadarSpace.tight,
            end = RadarSpace.tight,
            top = RadarSpace.gap,
        ),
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
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
    ) {
        if (icon != null) {
            RadarUiIcon(
                name = icon,
                tint = iconTint ?: colors.textSecondary,
                size = 14.dp,
            )
        }
        Text(
            text = text,
            style = RadarTypography.caption,
            color = if (icon != null) colors.textSecondary else colors.textTertiary,
        )
    }
}

/** Единая сгруппированная карточка списка 1:1 с `RowGroup` / `ActionRowGroup` (без тени, `cornerPanel` 20 dp). */
@Composable
fun RowGroup(
    modifier: Modifier = Modifier,
    showBorder: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    StatCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.cornerPanel,
        showBorder = showBorder,
        contentPadding = PaddingValues(0.dp),
        content = content,
    )
}

/** Тонкий делитель внутри [RowGroup]: по умолчанию отступ `58dp` (16 + 30 IconBadge + 12 gap). */
@Composable
fun RowDivider(
    insetStart: Dp = RowMetrics.dividerLeading,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    HorizontalDivider(
        modifier = modifier.padding(start = insetStart),
        thickness = 1.dp,
        color = colors.stroke,
    )
}

/** Универсальная строка 1:1 с `RowContent`. */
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
    iconTone: IconTone? = null,
    cameraActive: Boolean = false,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RadarRadius.controlSize)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = RowMetrics.horizontal, vertical = RowMetrics.vertical),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RowMetrics.gap),
    ) {
        when {
            leadingContent != null -> leadingContent()
            icon != null -> IconBadge(
                icon = icon,
                tint = iconTint ?: colors.textSecondary,
                size = RowMetrics.badge,
                tone = iconTone,
                cameraActive = cameraActive,
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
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
    iconTone: IconTone? = null,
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
        iconTone = if (attention) (iconTone ?: RadarTheme.attentionTone) else iconTone,
    )
}

/**
 * Переключатель в Настройках с чётким контрастом OFF-состояния в светлой и тёмной теме + хаптик.
 */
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
    iconTone: IconTone? = null,
) {
    val colors = LocalRadarColors.current
    val haptic = LocalHapticFeedback.current
    val uncheckedTrack = if (colors.isDaylight) Color(0xFFDCE0E5) else Color(0xFF39393D)
    val uncheckedBorder = if (colors.isDaylight) Color(0x1F000000) else Color(0x29FFFFFF)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .defaultMinSize(minHeight = 52.dp)
            .clickable(enabled = enabled) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(!checked)
            }
            .padding(horizontal = RowMetrics.horizontal, vertical = RowMetrics.vertical),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RowMetrics.gap),
    ) {
        if (icon != null) {
            IconBadge(
                icon = icon,
                tint = iconTint ?: colors.textSecondary,
                size = RowMetrics.badge,
                tone = iconTone,
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(RadarSpace.tight)) {
            Text(text = title, style = RadarTypography.body, color = colors.textPrimary)
            if (!subtitle.isNullOrBlank()) {
                Text(text = subtitle, style = RadarTypography.caption, color = colors.textTertiary)
            }
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(it)
            },
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = colors.accentFill,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = uncheckedTrack,
                uncheckedBorderColor = uncheckedBorder,
            ),
        )
    }
}

/** Пустое состояние 1:1 с `EmptyState`. */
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
    iconTone: IconTone? = null,
) {
    val colors = LocalRadarColors.current
    val body: @Composable ColumnScope.() -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(RadarSpace.inset),
        ) {
            IconBadge(
                icon = icon,
                tint = iconTint ?: colors.textSecondary,
                size = RadarRadius.controlSize,
                tone = iconTone,
            )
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
                Spacer(Modifier.height(RadarSpace.tight))
                SecondaryButton(
                    text = actionTitle,
                    onClick = onAction,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
    if (inCard) {
        StatCard(
            modifier = modifier.fillMaxWidth(),
            cornerRadius = RadarRadius.cornerPanel,
            contentPadding = PaddingValues(RadarSpace.section),
            content = body,
        )
    } else {
        Column(modifier = modifier.fillMaxWidth().padding(RadarSpace.section), content = body)
    }
}

/** Плавающий статусный баннер 1:1 с `StatusBanner.swift` (`cornerPanel` 20 dp, кромка `edgeOverMap` 1 dp). */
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
        cornerRadius = RadarRadius.cornerPanel,
        containerColor = colors.surface,
        borderColor = colors.edgeOverMap,
        contentPadding = PaddingValues(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
        ) {
            RadarUiIcon(
                name = icon,
                tint = tint,
                size = 20.dp,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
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
                    Spacer(Modifier.height(RadarSpace.tight))
                    PillButton(text = actionLabel, onClick = onAction, style = PillButtonStyle.ACCENT)
                }
            }
            if (onDismiss != null) {
                CloseButton(onClick = onDismiss)
            }
        }
    }
}

/** Сворачиваемый блок «Как это работает» 1:1 с `SettingsExplainer` + плавный поворот шеврона. */
@Composable
fun SettingsExplainer(
    title: String,
    bullets: List<String>,
    modifier: Modifier = Modifier,
    initiallyExpanded: Boolean = false,
) {
    val colors = LocalRadarColors.current
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    val chevronRot by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 450f),
        label = "explainerChevron",
    )
    StatCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.cornerPanel,
        contentPadding = PaddingValues(0.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .clickable { expanded = !expanded }
                .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
        ) {
            RadarUiIcon(name = "questionCircle", tint = colors.accent, size = 18.dp)
            Text(
                text = title,
                style = RadarTypography.body,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f),
            )
            RadarUiIcon(
                name = "chevronDown",
                tint = colors.textTertiary,
                size = 13.dp,
                modifier = Modifier.rotate(chevronRot),
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = RadarSpace.edge, end = RadarSpace.edge, bottom = RadarSpace.edge),
                verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
            ) {
                HorizontalDivider(thickness = 1.dp, color = colors.stroke)
                Spacer(Modifier.height(RadarSpace.tight))
                bullets.forEach { line ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = RadarSpace.gap)
                                .size(RadarSpace.tight)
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

/** Тонкая полоса прогресса (`MeterBar`, радиус `cornerSmall` 8 dp). */
@Composable
fun MeterBar(
    progress: Float,
    modifier: Modifier = Modifier,
    fillColor: Color? = null,
    height: Dp = 6.dp,
) {
    val colors = LocalRadarColors.current
    val clamped = progress.coerceIn(0f, 1f)
    val barShape = RoundedCornerShape(RadarRadius.cornerSmall)
    Box(
        modifier = modifier
            .height(height)
            .clip(barShape)
            .background(colors.quietFill),
    ) {
        if (clamped > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(clamped)
                    .fillMaxHeight()
                    .clip(barShape)
                    .background(fillColor ?: colors.accent),
            )
        }
    }
}

/**
 * Кольцо рейтинга вождения 1:1 с `RatingRing`:
 * нейтральный трек `stroke @ 70%`, плавная анимация заполнения дуги (`650ms`) и `drawWithCache`.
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
    val trackColor = colors.stroke.copy(alpha = 0.70f)
    val sweepAnim = remember { Animatable(0f) }

    LaunchedEffect(clamped) {
        sweepAnim.animateTo(
            targetValue = clamped / 100f,
            animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
        )
    }

    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val sw = strokeWidth.toPx()
                    val inset = sw / 2f
                    val arcTopLeft = Offset(inset, inset)
                    val arcSize = Size(this.size.width - sw, this.size.height - sw)
                    val ringStroke = Stroke(width = sw, cap = StrokeCap.Round)
                    onDrawBehind {
                        drawArc(
                            color = trackColor,
                            startAngle = 0f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = arcTopLeft,
                            size = arcSize,
                            style = ringStroke,
                        )
                        val sweep = 360f * sweepAnim.value
                        if (sweep > 0.1f) {
                            drawArc(
                                color = arcColor,
                                startAngle = -90f,
                                sweepAngle = sweep,
                                useCenter = false,
                                topLeft = arcTopLeft,
                                size = arcSize,
                                style = ringStroke,
                            )
                        }
                    }
                },
        )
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
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Дорожный промпт 1:1 с `RoadPromptCard.swift` (`cornerPanel` 20 dp, кромка `edgeOverMap`, кнопки `cornerInner` 12 dp). */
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
    val haptic = LocalHapticFeedback.current
    MapSurface(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.cornerPanel,
        borderColor = colors.edgeOverMap,
        contentPadding = PaddingValues(RadarSpace.inset),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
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
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(RadarSpace.tight)) {
                Text(text = title, style = RadarTypography.headlineNumeral, color = colors.textPrimary)
                if (!subtitle.isNullOrBlank()) {
                    Text(text = subtitle, style = RadarTypography.caption, color = colors.textSecondary)
                }
            }
        }
        Spacer(Modifier.height(RadarSpace.inset))
        Row(horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap), modifier = Modifier.fillMaxWidth()) {
            if (secondaryLabel != null && onSecondary != null) {
                Surface(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSecondary()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 56.dp),
                    shape = RoundedCornerShape(RadarRadius.cornerInner),
                    color = colors.quietFill,
                    border = BorderStroke(1.dp, colors.stroke),
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = RadarSpace.inset)) {
                        Text(text = secondaryLabel, style = RadarTypography.bodyBoldNumeral, color = colors.textPrimary, maxLines = 2)
                    }
                }
            }
            Surface(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onPrimary()
                },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 56.dp),
                shape = RoundedCornerShape(RadarRadius.cornerInner),
                color = colors.accentFill,
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = RadarSpace.inset)) {
                    Text(text = primaryLabel, style = RadarTypography.bodyBoldNumeral, color = colors.onAccentFill, maxLines = 2)
                }
            }
        }
        if (!countdownText.isNullOrBlank()) {
            Spacer(Modifier.height(RadarSpace.gap))
            Text(
                text = countdownText,
                style = RadarTypography.caption,
                color = colors.textTertiary,
            )
        }
    }
}

/** Элемент карточки метрик [MetricsCard] (1:1 с `MetricsCard.Item`). */
data class MetricCardItem(
    val value: String,
    val label: String,
    val icon: String? = null,
    val tone: IconTone = IconTone.NEUTRAL,
)

/**
 * Карточка метрик поездки 1:1 с `MetricsCard.swift`:
 * две колонки в одной карточке `cornerPanel` (20 dp) с кромкой `edgePanel` 1 dp, без тени.
 */
@Composable
fun MetricsCard(
    items: List<MetricCardItem>,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val colors = LocalRadarColors.current
    val rows = items.chunked(2)
    StatCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = RadarRadius.cornerPanel,
        contentPadding = PaddingValues(RadarSpace.edge),
    ) {
        rows.forEachIndexed { rowIdx, pair ->
            if (rowIdx > 0) {
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = RadarSpace.inset),
                    thickness = 1.dp,
                    color = colors.stroke,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                verticalAlignment = Alignment.Top,
            ) {
                MetricCardCell(item = pair[0], modifier = Modifier.weight(1f))
                if (pair.size > 1) {
                    MetricCardCell(item = pair[1], modifier = Modifier.weight(1f))
                } else {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun MetricCardCell(
    item: MetricCardItem,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
    ) {
        if (item.icon != null) {
            IconTile(icon = item.icon, tone = item.tone, size = RowMetrics.badge)
        }
        Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.tight)) {
            Text(
                text = item.value,
                style = RadarTypography.headlineNumeral,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = item.label,
                style = RadarTypography.caption,
                color = colors.textSecondary,
                maxLines = 2,
            )
        }
    }
}

/**
 * Каркас карточки для шеринга 1:1 с `ShareCardShell.swift` и `docs/design_language.md`, §4.9:
 * всегда тёмная ровная поверхность `background` без градиентов, неона и теней;
 * радиус `cornerPanel` (20 dp), кромка `edgePanel` 1 dp, сетка 8 pt.
 */
@Composable
fun ShareCardShell(
    subtitle: String,
    modifier: Modifier = Modifier,
    footerCaption: String = "RadarMap · radarmap.uz",
    content: @Composable ColumnScope.() -> Unit,
) {
    RadarMapTheme(daylight = false) {
        val colors = LocalRadarColors.current
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(RadarRadius.cornerPanel),
            color = colors.background,
            border = BorderStroke(1.dp, colors.edgePanel),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(RadarSpace.section),
                verticalArrangement = Arrangement.spacedBy(RadarSpace.edge),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                ) {
                    Text(
                        text = "RadarMap",
                        style = RadarTypography.title,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = subtitle,
                        style = RadarTypography.bodyMedium,
                        color = colors.textSecondary,
                    )
                }
                content()
                HorizontalDivider(thickness = 1.dp, color = colors.stroke)
                Text(
                    text = footerCaption,
                    style = RadarTypography.captionSemibold,
                    color = colors.textTertiary,
                )
            }
        }
    }
}

/** Совместимая компактная плитка метрики без тени (`cornerPanel` 20 dp, `inset` 12 dp). */
@Composable
fun MetricTile(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    valueColor: Color? = null,
) {
    val colors = LocalRadarColors.current
    StatCard(
        modifier = modifier,
        cornerRadius = RadarRadius.cornerPanel,
        contentPadding = PaddingValues(RadarSpace.inset),
    ) {
        Text(
            text = value,
            style = RadarTypography.titleNumeral,
            color = valueColor ?: colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(RadarSpace.tight))
        Text(
            text = label,
            style = RadarTypography.caption,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
