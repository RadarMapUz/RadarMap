package uz.radarmap.designsystem

import android.graphics.RectF
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uz.radarmap.domain.CameraType

/**
 * Рендер любого глифа из `IconPaths.glyphs` напрямую в Compose Canvas (сетка 24×24).
 */
@Composable
fun RadarGlyphIcon(
    glyph: String,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
) {
    val parts = IconPaths.glyphs[glyph] ?: IconPaths.glyphs["camera"] ?: emptyList()
    Canvas(modifier = modifier.size(size)) {
        val rect = RectF(0f, 0f, this.size.width, this.size.height)
        val scale = this.size.width / 24f
        for (part in parts) {
            if (part.bareOnly) continue
            val composePath = IconPaths.path(part.d, rect, 24.0).asComposePath().apply {
                fillType = if (part.evenOdd) PathFillType.EvenOdd else PathFillType.NonZero
            }
            if (part.role == IconPaths.Role.FILL) {
                drawPath(composePath, color = tint, style = Fill)
            } else {
                drawPath(
                    path = composePath,
                    color = tint,
                    style = Stroke(
                        width = (part.width.toFloat() * scale).coerceAtLeast(1.5f),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )
            }
        }
    }
}

/** Монетка камеры в палитре А (красная для стационарных/мобильных камер, янтарная для ДТП/поста). */
@Composable
fun CameraCoinIcon(
    type: CameraType,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
) {
    val colors = LocalRadarColors.current
    val bg = when (type) {
        CameraType.Accident -> colors.warning
        CameraType.DpsPost -> colors.accent
        else -> colors.danger
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(bg)
            .border(1.5.dp, Color.White.copy(alpha = 0.85f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        RadarGlyphIcon(
            glyph = RadarFormatting.cameraGlyphName(type),
            tint = Color.White,
            size = size * 0.56f,
        )
    }
}

/** Дорожный знак ограничения скорости (белый круг + красная кайма + табличная цифра). */
@Composable
fun SpeedLimitSign(
    limitKmh: Int,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    isAssumed: Boolean = false,
) {
    val ringWidth = (size.value * 0.11f).dp.coerceAtLeast(3.5.dp)
    val fontSize = (size.value * 0.42f).sp
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(Color.White)
            .border(
                width = ringWidth,
                color = if (isAssumed) Color(0xFFD96B6B) else Color(0xFFD32F2F),
                shape = CircleShape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = limitKmh.toString(),
            color = Color(0xFF141414),
            fontSize = fontSize,
            fontWeight = FontWeight.ExtraBold,
            style = RadarTypography.metric.copy(fontSize = fontSize, lineHeight = fontSize),
            maxLines = 1,
        )
    }
}

/** Главная жёлтая CTA-кнопка палитры А (единственный жёлтый элемент на экране). */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = LocalRadarColors.current
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .defaultMinSize(minHeight = 52.dp),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.action,
            contentColor = colors.onAction,
            disabledContainerColor = colors.quietFill,
            disabledContentColor = colors.textTertiary,
        ),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Text(
            text = text,
            style = RadarTypography.bodyMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Вторичная синяя кнопка действия. */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
) {
    val colors = LocalRadarColors.current
    val bg = if (destructive) colors.danger else colors.accentFill
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.defaultMinSize(minHeight = 48.dp),
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = bg,
            contentColor = Color.White,
            disabledContainerColor = colors.quietFill,
            disabledContentColor = colors.textTertiary,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(text = text, style = RadarTypography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Спокойная кнопка (нейтральная подложка, 48dp минимум). */
@Composable
fun QuietButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    textColor: Color? = null,
) {
    val colors = LocalRadarColors.current
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.defaultMinSize(minHeight = 48.dp),
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.quietFill,
            contentColor = textColor ?: colors.textPrimary,
            disabledContainerColor = colors.quietFill,
            disabledContentColor = colors.textTertiary,
        ),
        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(text = text, style = RadarTypography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Круглая кнопка управления картой (строгий тап-таргет 48dp+). */
@Composable
fun CircleActionButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color? = null,
    contentColor: Color? = null,
    size: Dp = 48.dp,
    content: @Composable () -> Unit,
) {
    val colors = LocalRadarColors.current
    Surface(
        onClick = onClick,
        modifier = modifier.size(size),
        shape = CircleShape,
        color = containerColor ?: colors.surface,
        contentColor = contentColor ?: colors.textPrimary,
        border = BorderStroke(1.dp, colors.hairline),
        shadowElevation = 3.dp,
    ) {
        Box(contentAlignment = Alignment.Center) {
            content()
        }
    }
}

/** Сплошная панель Палитры А (без блюра и градиентов, с тонкой каймой). */
@Composable
fun SolidPanel(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    containerColor: Color? = null,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalRadarColors.current
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(cornerRadius),
        color = containerColor ?: colors.surface,
        border = BorderStroke(1.dp, colors.hairline),
        shadowElevation = 4.dp,
    ) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}

@Composable
fun SheetHeader(
    title: String,
    subtitle: String? = null,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = RadarTypography.headline,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = RadarTypography.caption,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        CircleActionButton(
            onClick = onClose,
            containerColor = colors.quietFill,
            size = 40.dp,
        ) {
            Text("✕", color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
    }
}

@Composable
fun StatusBanner(
    text: String,
    modifier: Modifier = Modifier,
    accentColor: Color? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    val colors = LocalRadarColors.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = accentColor ?: colors.alertSurface,
        shadowElevation = 3.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = text,
                style = RadarTypography.body,
                color = Color.White,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = actionLabel,
                    style = RadarTypography.bodyMedium,
                    color = colors.action,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onAction)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
            if (onDismiss != null) {
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "✕",
                    color = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(onClick = onDismiss)
                        .padding(8.dp),
                )
            }
        }
    }
}

@Composable
fun RoadPromptCard(
    title: String,
    subtitle: String? = null,
    progress: Float? = null,
    primaryLabel: String,
    onPrimary: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    SolidPanel(modifier = modifier.fillMaxWidth(), cornerRadius = 18.dp) {
        Text(text = title, style = RadarTypography.headline, color = colors.textPrimary)
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(text = subtitle, style = RadarTypography.body, color = colors.textSecondary)
        }
        if (progress != null) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = colors.accent,
                trackColor = colors.quietFill,
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            if (secondaryLabel != null && onSecondary != null) {
                QuietButton(text = secondaryLabel, onClick = onSecondary, modifier = Modifier.weight(1f))
            }
            SecondaryButton(text = primaryLabel, onClick = onPrimary, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
fun ChoiceChipPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Surface(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = 40.dp),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) colors.accentFill else colors.quietFill,
        border = if (selected) null else BorderStroke(1.dp, colors.hairline),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = RadarTypography.bodyMedium,
                color = if (selected) Color.White else colors.textPrimary,
                maxLines = 1,
            )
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
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = RadarTypography.bodyMedium, color = colors.textPrimary)
            if (!subtitle.isNullOrBlank()) {
                Text(text = subtitle, style = RadarTypography.caption, color = colors.textSecondary)
            }
        }
        if (!trailingValue.isNullOrBlank()) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = trailingValue,
                style = RadarTypography.body,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(6.dp))
        Text("›", fontSize = 20.sp, color = colors.textTertiary)
    }
}

@Composable
fun SettingsToggleRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = RadarTypography.bodyMedium, color = colors.textPrimary)
            if (!subtitle.isNullOrBlank()) {
                Text(text = subtitle, style = RadarTypography.caption, color = colors.textSecondary)
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = colors.accentFill,
            ),
        )
    }
}

@Composable
fun MetricTile(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    valueColor: Color? = null,
) {
    val colors = LocalRadarColors.current
    SolidPanel(modifier = modifier, cornerRadius = 16.dp, contentPadding = PaddingValues(14.dp)) {
        Text(
            text = value,
            style = RadarTypography.title,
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
