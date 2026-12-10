package uz.radarmap.feature.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import uz.radarmap.designsystem.FormFooter
import uz.radarmap.designsystem.FormHeader
import uz.radarmap.designsystem.IconBadge
import uz.radarmap.designsystem.IconTile
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSegmentedControl
import uz.radarmap.designsystem.RadarSpace
import uz.radarmap.designsystem.RadarTheme
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RowDivider
import uz.radarmap.designsystem.RowGroup
import uz.radarmap.designsystem.RowItem
import uz.radarmap.designsystem.RowMetrics
import uz.radarmap.designsystem.SheetHeader
import kotlin.math.max

/**
 * Единый каркас подстраницы Настроек (единый язык дизайна, §4.7):
 * - Шапка `SheetHeader` (`24sp Bold` + кнопка «Назад» + «Закрыть»/«Готово»);
 * - Сгруппированные секции `RowGroup` (`cornerPanel = 20dp`, `1dp edgePanel`, шаг секций `24dp`, ноль теней).
 */
@Composable
internal fun SettingsSubPageScaffold(
    title: String,
    onBack: () -> Unit,
    onClose: () -> Unit = onBack,
    doneLabel: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalRadarColors.current
    val scrollState = rememberScrollState()
    val isScrolled by remember { derivedStateOf { scrollState.value > 0 } }
    val dividerAlpha by animateFloatAsState(
        targetValue = if (isScrolled) 1f else 0f,
        label = "subPageNavDividerAlpha",
    )
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        SheetHeader(
            title = title,
            onBack = onBack,
            doneLabel = doneLabel,
            onClose = onClose,
            contentPadding = PaddingValues(
                start = RadarSpace.gap,
                end = RadarSpace.gap,
                top = RadarSpace.edge,
                bottom = RadarSpace.gap,
            ),
        )
        HorizontalDivider(
            thickness = 1.dp,
            color = colors.stroke,
            modifier = Modifier.graphicsLayer { alpha = dividerAlpha },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .imePadding()
                .verticalScroll(scrollState)
                .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.gap),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.section),
        ) {
            content()
            Spacer(Modifier.height(RadarSpace.section))
        }
    }
}

/**
 * Однострочная корневая строка настроек с приоритетом заголовка (как SwiftUI `layoutPriority(1)`):
 * короткий заголовок («Камеры и звук», «Поездка», «Карта и тема» и т.п.) всегда остаётся на 1 строке
 * и никогда не сжимается в две строки из-за правого значения.
 */
@Composable
internal fun SettingsSingleLineRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailingValue: String? = null,
    icon: String? = null,
    iconTint: Color? = null,
    attention: Boolean = false,
    showChevron: Boolean = true,
    iconTone: IconTone? = null,
) {
    val colors = LocalRadarColors.current
    val resolvedIconTint = if (attention) colors.warning else (iconTint ?: colors.textSecondary)
    val resolvedTone = if (attention) (iconTone ?: RadarTheme.attentionTone) else iconTone
    val resolvedTrailingColor = if (attention) colors.warning else colors.textSecondary

    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RadarRadius.controlSize)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = RowMetrics.horizontal, vertical = RowMetrics.vertical),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RowMetrics.gap),
    ) {
        if (icon != null) {
            IconBadge(
                icon = icon,
                tint = resolvedIconTint,
                size = RowMetrics.badge,
                tone = resolvedTone,
            )
        }
        if (trailingValue.isNullOrBlank()) {
            Text(
                text = title,
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        } else {
            Layout(
                modifier = Modifier.weight(1f),
                content = {
                    Text(
                        text = title,
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = trailingValue,
                        style = RadarTypography.body,
                        color = resolvedTrailingColor,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            ) { measurables, constraints ->
                val gapPx = RowMetrics.gap.roundToPx()
                val titlePlaceable = measurables[0].measure(
                    constraints.copy(minWidth = 0, minHeight = 0),
                )
                val trailingMaxWidth = (constraints.maxWidth - titlePlaceable.width - gapPx).coerceAtLeast(0)
                val trailingPlaceable = measurables[1].measure(
                    constraints.copy(minWidth = 0, maxWidth = trailingMaxWidth, minHeight = 0),
                )
                val width = constraints.maxWidth
                val height = max(titlePlaceable.height, trailingPlaceable.height)
                layout(width, height) {
                    titlePlaceable.placeRelative(0, (height - titlePlaceable.height) / 2)
                    if (trailingPlaceable.width > 0) {
                        trailingPlaceable.placeRelative(
                            width - trailingPlaceable.width,
                            (height - trailingPlaceable.height) / 2,
                        )
                    }
                }
            }
        }
        if (showChevron) {
            RadarUiIcon(name = "chevronRight", tint = colors.textTertiary, size = 13.dp, strokeScale = 1.2f)
        }
    }
}

/**
 * Секция формы 1:1 с `Section { ... } header: { FormHeader(...) } footer: { FormFooter(...) }`:
 * карточка `RowGroup` (`cornerPanel = 20dp`, кромка `1dp edgePanel`, ноль теней).
 */
@Composable
internal fun SettingsSection(
    modifier: Modifier = Modifier,
    header: String? = null,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (!header.isNullOrBlank()) {
            FormHeader(text = header)
        }
        RowGroup(showBorder = true, content = content)
        if (!footer.isNullOrBlank()) {
            FormFooter(text = footer)
        }
    }
}

/**
 * Строка выбора с галочкой справа 1:1 с `SettingsChoiceRow` (`SettingsView.swift`).
 */
@Composable
internal fun SettingsChoiceRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    caption: String? = null,
    icon: String? = null,
    iconTone: IconTone? = null,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RadarRadius.controlSize)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
    ) {
        if (icon != null) {
            IconBadge(
                icon = icon,
                tint = colors.textSecondary,
                size = RowMetrics.badge,
                tone = iconTone,
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
        ) {
            Text(
                text = title,
                style = RadarTypography.body,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!caption.isNullOrBlank()) {
                Text(
                    text = caption,
                    style = RadarTypography.body,
                    color = colors.textSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            RadarUiIcon(
                name = "check",
                tint = colors.accent,
                size = 16.dp,
                strokeScale = 1.25f,
            )
        } else {
            Spacer(Modifier.size(16.dp))
        }
    }
}

/**
 * Строка с заголовком и сегментированным переключателем `RadarSegmentedControl`
 * 1:1 с `SettingsSegment` (`SettingsView.swift`).
 */
@Composable
internal fun SettingsSegmentRow(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    caption: String? = null,
    enabled: Boolean = true,
) {
    val colors = LocalRadarColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
        verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.tight)) {
            Text(
                text = title,
                style = RadarTypography.body,
                color = colors.textPrimary,
            )
            if (!caption.isNullOrBlank()) {
                Text(
                    text = caption,
                    style = RadarTypography.body,
                    color = colors.textSecondary,
                )
            }
        }
        RadarSegmentedControl(
            options = options,
            selectedIndex = selectedIndex.coerceIn(0, (options.size - 1).coerceAtLeast(0)),
            onSelect = onSelect,
            enabled = enabled,
        )
    }
}

/**
 * Простая строка-действие внутри `RowGroup` 1:1 с `Button(...)` внутри iOS `Form`.
 */
@Composable
internal fun SettingsActionRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: String? = null,
    iconTone: IconTone? = null,
    textColor: Color? = null,
    enabled: Boolean = true,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    val colors = LocalRadarColors.current
    val fg = textColor ?: colors.accent
    Row(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .defaultMinSize(minHeight = 48.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
    ) {
        if (icon != null) {
            if (iconTone != null) {
                IconTile(icon = icon, tone = iconTone, size = RowMetrics.badge)
            } else {
                RadarUiIcon(name = icon, tint = fg, size = 18.dp)
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
        ) {
            Text(
                text = title,
                style = RadarTypography.body,
                color = fg,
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
        trailingContent?.invoke()
    }
}

/**
 * Красная строка необратимого действия 1:1 с `SettingsDangerRow` (`SettingsView.swift`).
 * Без красной плитки (единый язык дизайна, §2.4).
 */
@Composable
internal fun SettingsDangerRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    SettingsActionRow(
        title = title,
        onClick = onClick,
        modifier = modifier,
        icon = null,
        iconTone = null,
        textColor = LocalRadarColors.current.danger,
        enabled = enabled,
    )
}

/**
 * Строка внешней ссылки 1:1 с `SettingsExternalRow`: стрелка `arrowUpRight` вместо шеврона.
 */
@Composable
internal fun SettingsExternalRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    caption: String? = null,
    icon: String? = null,
    iconTone: IconTone? = null,
) {
    val colors = LocalRadarColors.current
    RowItem(
        title = title,
        subtitle = caption,
        icon = icon,
        iconTint = colors.textSecondary,
        iconTone = iconTone,
        titleRegular = icon == null,
        showChevron = false,
        trailingContent = {
            RadarUiIcon(
                name = "arrowUpRight",
                tint = colors.textTertiary,
                size = 13.dp,
                strokeScale = 1.2f,
            )
        },
        onClick = onClick,
        modifier = modifier,
    )
}

/**
 * Строка-факт «название — значение» без шеврона 1:1 с `LabeledContent(title, value)`.
 */
@Composable
internal fun SettingsInfoRow(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
    icon: String? = null,
    iconTint: Color? = null,
    iconTone: IconTone? = null,
    valueColor: Color? = null,
    subtitle: String? = null,
) {
    RowItem(
        title = title,
        subtitle = subtitle,
        icon = icon,
        iconTint = iconTint,
        iconTone = iconTone,
        trailingValue = value,
        trailingValueColor = valueColor,
        showChevron = false,
        titleRegular = true,
        modifier = modifier,
    )
}

/**
 * Безрамочное однострочное поле с подписью слева и значением справа.
 */
@Composable
internal fun SettingsLabeledInputRow(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
    ) {
        Text(
            text = label,
            style = RadarTypography.body,
            color = colors.textPrimary,
        )
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterEnd,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = RadarTypography.body,
                    color = colors.textTertiary,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = RadarTypography.body.copy(
                    color = colors.textPrimary,
                    textAlign = TextAlign.End,
                ),
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * Безрамочное однострочное поле на всю ширину внутри `RowGroup`.
 */
@Composable
internal fun SettingsPlainInputRow(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    val colors = LocalRadarColors.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            Text(
                text = placeholder,
                style = RadarTypography.body,
                color = colors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = RadarTypography.body.copy(color = colors.textPrimary),
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions = keyboardOptions,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Предупреждение о выключенных системных уведомлениях 1:1 с `NotificationsOffNote`.
 */
@Composable
internal fun NotificationsOffNoteRow(
    isUz: Boolean,
    onOpenSettings: () -> Unit,
) {
    val colors = LocalRadarColors.current
    RowDivider(insetStart = RadarSpace.edge)
    RowItem(
        icon = "bellSlash",
        iconTint = colors.warning,
        iconTone = RadarTheme.attentionTone,
        title = if (isUz) "Bildirishnomalar tizimda oʻchirilgan" else "Уведомления выключены в системе",
        subtitle = if (isUz) "Android sozlamalarini ochish" else "Открыть настройки Android",
        titleRegular = true,
        showChevron = true,
        onClick = onOpenSettings,
    )
}

/**
 * Аккуратный системный диалог подтверждения в единой палитре.
 */
@Composable
internal fun SettingsConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    cancelLabel: String,
    destructive: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalRadarColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = {
            Text(
                text = title,
                style = RadarTypography.headline,
                color = colors.textPrimary,
            )
        },
        text = {
            Text(
                text = message,
                style = RadarTypography.body,
                color = colors.textSecondary,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = confirmLabel,
                    style = RadarTypography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (destructive) colors.danger else colors.accent,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = cancelLabel,
                    style = RadarTypography.body,
                    color = colors.textSecondary,
                )
            }
        },
    )
}

internal fun openExternalUrl(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}
