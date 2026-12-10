package uz.radarmap.feature.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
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
import uz.radarmap.designsystem.InlineNavBar
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSegmentedControl
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RowDivider
import uz.radarmap.designsystem.RowGroup
import uz.radarmap.designsystem.RowItem

/**
 * Единый каркас подстраницы Настроек (31D, 1:1 с `.settingsPage(...)` в iOS):
 * фон `colors.background`, системные отступы status/navigation bar, встроенная шапка `InlineNavBar`
 * без круглых кнопок с тенью, прокручиваемый список секций с шагом `16dp`.
 */
@Composable
internal fun SettingsSubPageScaffold(
    title: String,
    onBack: () -> Unit,
    backLabel: String? = null,
    trailingLabel: String? = null,
    trailingEnabled: Boolean = true,
    onTrailing: (() -> Unit)? = null,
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
        InlineNavBar(
            title = title,
            onBack = onBack,
            backLabel = backLabel,
            trailingLabel = trailingLabel,
            trailingEnabled = trailingEnabled,
            onTrailing = onTrailing,
        )
        HorizontalDivider(
            thickness = 0.75.dp,
            color = colors.stroke,
            modifier = Modifier.graphicsLayer { alpha = dividerAlpha },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .imePadding()
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            content()
            Spacer(Modifier.height(24.dp))
        }
    }
}

/**
 * Секция формы 1:1 с iOS `Section { ... } header: { FormHeader(...) } footer: { FormFooter(...) }`:
 * заголовок в обычном регистре, чистая карточка `RowGroup(showBorder = false)` без тени и внешней рамки,
 * подпись в `textTertiary`.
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
        RowGroup(showBorder = false, content = content)
        if (!footer.isNullOrBlank()) {
            FormFooter(text = footer)
        }
    }
}

/**
 * Строка выбора с галочкой справа 1:1 с `SettingsChoiceRow` (`SettingsView.swift`).
 * Использует векторный `"check"` (без Unicode `✓`).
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
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) {
            IconBadge(
                icon = icon,
                tint = colors.textSecondary,
                size = 30.dp,
                tone = iconTone,
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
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
                    style = RadarTypography.caption,
                    color = colors.textTertiary,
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
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = RadarTypography.body,
                color = colors.textPrimary,
            )
            if (!caption.isNullOrBlank()) {
                Text(
                    text = caption,
                    style = RadarTypography.caption,
                    color = colors.textTertiary,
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
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) {
            if (iconTone != null) {
                IconTile(icon = icon, tone = iconTone, size = 30.dp)
            } else {
                RadarUiIcon(name = icon, tint = fg, size = 18.dp)
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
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
                    style = RadarTypography.caption,
                    color = colors.textTertiary,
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
 */
@Composable
internal fun SettingsDangerRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: String? = null,
    enabled: Boolean = true,
) {
    SettingsActionRow(
        title = title,
        onClick = onClick,
        modifier = modifier,
        icon = icon,
        iconTone = if (icon != null) IconTone.CAMERA else null,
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
 * Безрамочное однострочное поле с подписью слева и значением справа
 * 1:1 с `LabeledContent { TextField(...) .multilineTextAlignment(.trailing) } label: { Text(...) }`.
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
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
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
 * Безрамочное однострочное поле на всю ширину внутри `RowGroup` (например, имя близкого).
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
            .padding(horizontal = 16.dp, vertical = 12.dp),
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
 * Раскрывающийся блок «Как это работает» ВНУТРИ `RowGroup` (без вложенной карточки и двойной рамки),
 * 1:1 с `SettingsExplainer` внутри `Section` в iOS.
 */
@Composable
internal fun SettingsInlineExplainer(
    title: String,
    bullets: List<String>,
    modifier: Modifier = Modifier,
    initiallyExpanded: Boolean = false,
) {
    val colors = LocalRadarColors.current
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 450f),
        label = "inlineExplainerChevron",
    )
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .clickable(role = Role.Button) { expanded = !expanded }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            RadarUiIcon(name = "questionCircle", tint = colors.accent, size = 18.dp)
            Text(
                text = title,
                style = RadarTypography.body,
                color = colors.accent,
                modifier = Modifier.weight(1f),
            )
            RadarUiIcon(
                name = "chevronDown",
                tint = colors.accent,
                size = 13.dp,
                modifier = Modifier.graphicsLayer { rotationZ = chevronRotation },
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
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

/**
 * Предупреждение о выключенных системных уведомлениях 1:1 с `NotificationsOffNote`.
 */
@Composable
internal fun NotificationsOffNoteRow(
    isUz: Boolean,
    onOpenSettings: () -> Unit,
) {
    val colors = LocalRadarColors.current
    RowDivider(insetStart = 16.dp)
    RowItem(
        icon = "bell",
        iconTint = colors.warning,
        iconTone = IconTone.MONEY,
        title = if (isUz) "Bildirishnomalar tizimda oʻchirilgan" else "Уведомления выключены в системе",
        subtitle = if (isUz) "Android sozlamalarini ochish" else "Открыть настройки Android",
        titleRegular = true,
        showChevron = true,
        onClick = onOpenSettings,
    )
}

/**
 * Аккуратный системный диалог подтверждения в палитре 31D (светлая/тёмная тема).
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
