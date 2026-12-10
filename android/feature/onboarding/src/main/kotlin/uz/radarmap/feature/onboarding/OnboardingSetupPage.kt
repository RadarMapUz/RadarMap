package uz.radarmap.feature.onboarding

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import uz.radarmap.data.TripStartMode
import uz.radarmap.data.VoiceMode
import uz.radarmap.designsystem.FormNote
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.RadarFormatting
import uz.radarmap.designsystem.RadarGlyphIcon
import uz.radarmap.designsystem.RadarMapTheme
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSpace
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RowDivider
import uz.radarmap.designsystem.RowGroup
import uz.radarmap.designsystem.RowMetrics
import uz.radarmap.designsystem.SecondaryButton
import uz.radarmap.designsystem.SpeedLimitSign
import uz.radarmap.designsystem.StatCard
import uz.radarmap.domain.CameraType

private enum class OnboardingTripStartOption {
    ITSELF,
    BUTTON,
}

/**
 * Третий экран знакомства (1:1 с `OnboardingSetup.swift`):
 * «Настроим под вас» → 3-строчный выбор «Голос о камерах» + живое превью фразы с волной
 * + `SecondaryButton("Показать пример оповещения")` → 2-строчный выбор «Начало поездки»
 * → опциональная заметка `FormNote` о фоновой геопозиции.
 */
@Composable
internal fun OnboardingSetupPage(
    isUz: Boolean,
    playing: Boolean,
    voiceMode: VoiceMode,
    tripStartMode: TripStartMode,
    hasFineLocation: Boolean,
    hasBackgroundLocation: Boolean,
    onVoiceMode: (VoiceMode) -> Unit,
    onTripStartMode: (TripStartMode) -> Unit,
    onPlayVoiceSample: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val reduceMotion = remember(context) { isReducedMotionEnabled(context) }

    var showAlertSample by remember { mutableStateOf(false) }
    var entered by remember { mutableStateOf(false) }

    LaunchedEffect(playing) {
        if (playing) entered = true
    }

    val startOption = if (tripStartMode == TripStartMode.MANUAL) {
        OnboardingTripStartOption.BUTTON
    } else {
        OnboardingTripStartOption.ITSELF
    }

    val voiceOptions = remember { listOf(VoiceMode.SMART, VoiceMode.ALWAYS, VoiceMode.OFF) }
    val tripOptions = remember { listOf(OnboardingTripStartOption.ITSELF, OnboardingTripStartOption.BUTTON) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.edge),
        verticalArrangement = Arrangement.spacedBy(RadarSpace.section),
    ) {
        // Заголовок + подзаголовок
        Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.tight)) {
            Text(
                text = if (isUz) "Sizga moslaymiz" else "Настроим под вас",
                style = RadarTypography.title,
                color = colors.textPrimary,
            )
            Text(
                text = if (isUz) "Sozlamalarda oʻzgartirish mumkin" else "Поменять можно в Настройках",
                style = RadarTypography.body,
                color = colors.textSecondary,
            )
        }

        // Блок 1: Голос о камерах
        EntranceBlock(index = 0, shown = entered || reduceMotion, reduceMotion = reduceMotion) {
            Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                Text(
                    text = if (isUz) "Kameralar haqida ovoz" else "Голос о камерах",
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                )

                OnboardingChoiceList(
                    options = voiceOptions,
                    selected = voiceMode,
                    title = { mode -> voiceModeTitle(mode, isUz) },
                    note = { mode -> voiceModeNote(mode, isUz) },
                    onPick = onVoiceMode,
                )

                OnboardingVoicePreview(
                    mode = voiceMode,
                    isUz = isUz,
                    playing = playing,
                    onClick = onPlayVoiceSample,
                )

                SecondaryButton(
                    text = if (isUz) "Ogohlantirish namunasini koʻrsatish" else "Показать пример оповещения",
                    icon = "playRect",
                    onClick = { showAlertSample = true },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // Блок 2: Начало поездки (2 варианта: «Само» / «Кнопкой»)
        EntranceBlock(index = 1, shown = entered || reduceMotion, reduceMotion = reduceMotion) {
            Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.gap)) {
                Text(
                    text = if (isUz) "Safar boshlanishi" else "Начало поездки",
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                )

                OnboardingChoiceList(
                    options = tripOptions,
                    selected = startOption,
                    title = { option ->
                        when (option) {
                            OnboardingTripStartOption.ITSELF -> if (isUz) "Oʻzi" else "Само"
                            OnboardingTripStartOption.BUTTON -> if (isUz) "Tugma bilan" else "Кнопкой"
                        }
                    },
                    note = { option ->
                        when (option) {
                            OnboardingTripStartOption.ITSELF -> if (isUz) {
                                "Oʻz mashinangizda oʻzi boshlanadi, begona mashinada soʻraydi"
                            } else {
                                "В своей машине начнётся сама, в чужой спросит"
                            }
                            OnboardingTripStartOption.BUTTON -> if (isUz) {
                                "Faqat xaritadagi tugmani bosganingizda"
                            } else {
                                "Только когда нажмёте кнопку на карте"
                            }
                        }
                    },
                    onPick = { option ->
                        val nextMode = if (option == OnboardingTripStartOption.ITSELF) {
                            TripStartMode.SMART
                        } else {
                            TripStartMode.MANUAL
                        }
                        onTripStartMode(nextMode)
                    },
                )
            }
        }

        // Если нет фоновой геопозиции (или геопозиции вовсе) — спокойное напоминание + «Настройки»
        if (!hasFineLocation || !hasBackgroundLocation) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
            ) {
                FormNote(
                    text = if (hasFineLocation) {
                        if (isUz) "«Doim»siz fonda kameralar haqida aytilmaydi"
                        else "Без «Всегда» в фоне камеры молчат"
                    } else {
                        if (isUz) "Joylashuvsiz kameralar haqida ogohlantirish boʻlmaydi"
                        else "Без геопозиции камер не будет"
                    },
                    icon = "warningTriangle",
                    iconTint = colors.warning,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .defaultMinSize(minHeight = RadarRadius.controlSize)
                        .clip(RoundedCornerShape(RadarRadius.cornerSmall))
                        .clickable(role = Role.Button, onClick = onOpenSettings)
                        .padding(horizontal = RadarSpace.gap, vertical = RadarSpace.gap),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (isUz) "Sozlamalar" else "Настройки",
                        style = RadarTypography.bodyMedium,
                        color = colors.accent,
                        maxLines = 1,
                    )
                }
            }
        }
    }

    if (showAlertSample) {
        AlertSampleDialog(
            isUz = isUz,
            onPlayVoiceSample = onPlayVoiceSample,
            onDismiss = { showAlertSample = false },
        )
    }
}

@Composable
private fun EntranceBlock(
    index: Int,
    shown: Boolean,
    reduceMotion: Boolean,
    content: @Composable () -> Unit,
) {
    val delayMs = 80 + index * 90
    val alpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(durationMillis = if (reduceMotion) 0 else 400, delayMillis = if (reduceMotion) 0 else delayMs),
        label = "setupAlpha$index",
    )
    val offsetY by animateDpAsState(
        targetValue = if (shown || reduceMotion) 0.dp else 12.dp,
        animationSpec = tween(durationMillis = if (reduceMotion) 0 else 400, delayMillis = if (reduceMotion) 0 else delayMs),
        label = "setupOffset$index",
    )
    Box(
        modifier = Modifier
            .alpha(alpha)
            .offset(y = offsetY),
    ) {
        content()
    }
}

/**
 * Список выбора 2–3 вариантов внутри `RowGroup` (1:1 с `OnboardingChoiceList` из `OnboardingSetup.swift`):
 * `15sp SemiBold` заголовок + `12sp Regular textSecondary` описание + галка `check` (`accent`) справа.
 */
@Composable
private fun <T> OnboardingChoiceList(
    options: List<T>,
    selected: T,
    title: (T) -> String,
    note: (T) -> String,
    onPick: (T) -> Unit,
) {
    val colors = LocalRadarColors.current
    RowGroup {
        options.forEachIndexed { index, option ->
            if (index > 0) {
                RowDivider(insetStart = RowMetrics.horizontal)
            }
            val isOn = option == selected
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = RadarRadius.controlSize)
                    .clickable(role = Role.RadioButton) { onPick(option) }
                    .semantics { this.selected = isOn }
                    .padding(horizontal = RowMetrics.horizontal, vertical = RadarSpace.gap),
                horizontalArrangement = Arrangement.spacedBy(RowMetrics.gap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                ) {
                    Text(
                        text = title(option),
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = note(option),
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                    )
                }
                RadarUiIcon(
                    name = "check",
                    tint = colors.accent,
                    size = 16.dp,
                    strokeScale = 1.25f,
                    modifier = Modifier.alpha(if (isOn) 1f else 0f),
                )
            }
        }
    }
}

/**
 * Живая карточка превью фразы выбранного режима голоса (1:1 с `OnboardingVoicePreview`).
 * Нажатие проигрывает голосовой образец через `onPlayVoiceSample`.
 */
@Composable
private fun OnboardingVoicePreview(
    mode: VoiceMode,
    isUz: Boolean,
    playing: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val phrase = voicePreviewPhrase(mode, isUz)
    StatCard(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(RadarRadius.cornerPanel))
            .clickable(role = Role.Button, onClick = onClick),
        cornerRadius = RadarRadius.cornerPanel,
        contentPadding = PaddingValues(horizontal = RadarSpace.edge, vertical = RadarSpace.inset),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 36.dp),
            horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(26.dp),
                contentAlignment = Alignment.Center,
            ) {
                RadarUiIcon(
                    name = if (mode == VoiceMode.OFF) "speakerOff" else "speakerOn",
                    tint = if (mode == VoiceMode.OFF) colors.textSecondary else colors.accent,
                    size = 20.dp,
                )
            }
            AnimatedContent(
                targetState = phrase,
                modifier = Modifier.weight(1f),
                transitionSpec = {
                    (fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 4 }) togetherWith
                        (fadeOut(tween(180)) + slideOutVertically(tween(180)) { -it / 4 })
                },
                label = "voicePreviewPhrase",
            ) { targetPhrase ->
                Text(
                    text = targetPhrase,
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (mode != VoiceMode.OFF) {
                OnboardingVoiceBars(playing = playing)
            }
        }
    }
}

private fun voiceModeTitle(mode: VoiceMode, isUz: Boolean): String = when (mode) {
    VoiceMode.SMART -> if (isUz) "Oshirganda" else "При превышении"
    VoiceMode.ALWAYS -> if (isUz) "Hammasi haqida" else "Обо всех"
    VoiceMode.OFF -> if (isUz) "Ovozsiz" else "Без голоса"
}

private fun voiceModeNote(mode: VoiceMode, isUz: Boolean): String = when (mode) {
    VoiceMode.SMART -> if (isUz) {
        "Shaharda chegarada yursangiz jim turadi. Tezlik oshganda, kutilmagan radar haqida va trassada aytadi"
    } else {
        "В городе молчит, пока едете в лимите. Скажет при превышении, о внезапном радаре и на трассе"
    }
    VoiceMode.ALWAYS -> if (isUz) {
        "Har bir kamera haqida, shaharda qisqa"
    } else {
        "О каждой камере, в городе коротко"
    }
    VoiceMode.OFF -> if (isUz) {
        "Soʻzsiz: kamerani panel koʻrsatadi, tebranish ogohlantiradi"
    } else {
        "Без слов: камеру покажет панель, предупредит вибрация"
    }
}

private fun voicePreviewPhrase(mode: VoiceMode, isUz: Boolean): String = when (mode) {
    VoiceMode.SMART -> if (isUz) {
        "«Kamera, 300 metr. Tezligingiz 72, cheklov 60»"
    } else {
        "«Камера, 300 метров. Ваша скорость 72, лимит 60»"
    }
    VoiceMode.ALWAYS -> if (isUz) {
        "«Kamera, 300 metr»"
    } else {
        "«Камера, 300 метров»"
    }
    VoiceMode.OFF -> if (isUz) {
        "Faqat panel va tebranish"
    } else {
        "Только панель и вибрация"
    }
}

/**
 * Полноэкранный тёмный пример оповещения о камере (1:1 с `AlertSampleView.swift` + `ApproachAlertView.swift`).
 * Без жёлтых кнопок: главное на экране — расстояние `300 м`, 8 делений, скорость `52` и знак `60`.
 * Проигрывает голос при показе и закрывается через 6 с или кнопкой «Закрыть».
 */
@Composable
private fun AlertSampleDialog(
    isUz: Boolean,
    onPlayVoiceSample: () -> Unit,
    onDismiss: () -> Unit,
) {
    val langCode = if (isUz) "uz" else "ru"

    LaunchedEffect(Unit) {
        onPlayVoiceSample()
        delay(6_000L)
        onDismiss()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val view = LocalView.current
        val context = LocalContext.current
        DisposableEffect(view) {
            val dialogWindow = (view.parent as? DialogWindowProvider)?.window
            val activityWindow = findOnboardingActivityWindow(context)
            val dialogController = dialogWindow?.let { WindowInsetsControllerCompat(it, it.decorView) }
            val activityController = if (activityWindow != null && activityWindow !== dialogWindow) {
                WindowInsetsControllerCompat(activityWindow, activityWindow.decorView)
            } else {
                null
            }
            val prevDialogLight = dialogController?.isAppearanceLightStatusBars
            val prevActivityLight = activityController?.isAppearanceLightStatusBars
            dialogController?.isAppearanceLightStatusBars = false
            activityController?.isAppearanceLightStatusBars = false
            onDispose {
                if (dialogController != null && prevDialogLight != null) {
                    dialogController.isAppearanceLightStatusBars = prevDialogLight
                }
                if (activityController != null && prevActivityLight != null) {
                    activityController.isAppearanceLightStatusBars = prevActivityLight
                }
            }
        }
        RadarMapTheme(daylight = false) {
            val colors = LocalRadarColors.current
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.alertSurface)
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = RadarSpace.section)
                        .padding(top = RadarSpace.inset, bottom = RadarSpace.edge),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Плашка «Пример»
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.quietFill)
                            .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.gap),
                    ) {
                        Text(
                            text = if (isUz) "Misol" else "Пример",
                            style = RadarTypography.bodyBoldNumeral,
                            color = colors.textPrimary,
                        )
                    }

                    Spacer(Modifier.height(RadarSpace.inset))

                    // Шапка типа камеры (44dp квадрат цвета тревоги + название)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(RadarRadius.cornerInner))
                                .background(colors.cameraEmblem.alertRed),
                            contentAlignment = Alignment.Center,
                        ) {
                            RadarGlyphIcon(
                                glyph = "camera",
                                tint = Color.White,
                                size = 22.dp,
                            )
                        }
                        Text(
                            text = RadarFormatting.cameraTypeTitle(CameraType.StationaryCamera, langCode),
                            style = RadarTypography.headline,
                            color = colors.textPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Spacer(Modifier.weight(1f))

                    // Главное число: 300 м + подпись «до камеры · ↑ прямо»
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                        ) {
                            Text(
                                text = "300",
                                style = RadarTypography.alertMega,
                                color = colors.textPrimary,
                                maxLines = 1,
                                modifier = Modifier.alignByBaseline(),
                            )
                            Text(
                                text = if (isUz) "m" else "м",
                                style = RadarTypography.titleNumeral,
                                color = colors.textSecondary,
                                maxLines = 1,
                                modifier = Modifier.alignByBaseline(),
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                        ) {
                            Text(
                                text = if (isUz) "kameragacha" else "до камеры",
                                style = RadarTypography.bodyMedium,
                                color = colors.textSecondary,
                            )
                            Text(
                                text = "·",
                                style = RadarTypography.bodyMedium,
                                color = colors.textSecondary,
                            )
                            RadarUiIcon(
                                name = "locationNorth",
                                tint = colors.textSecondary,
                                size = 13.dp,
                                modifier = Modifier.rotate(12f),
                            )
                            Text(
                                text = if (isUz) "toʻgʻrida" else "прямо",
                                style = RadarTypography.bodyMedium,
                                color = colors.textSecondary,
                            )
                        }
                    }

                    Spacer(Modifier.weight(1f))

                    // 8 делений приближения (300 из 500 м → 4 зажжены красным)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                    ) {
                        for (index in 0 until 8) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(6.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (index < 4) colors.cameraEmblem.alertRed else colors.edgeControl,
                                    ),
                            )
                        }
                    }

                    Spacer(Modifier.height(RadarSpace.section))

                    // Знак 60 и скорость 52 («ваша скорость»)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
                    ) {
                        SpeedLimitSign(limitKmh = 60, size = 64.dp)
                        Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                            Text(
                                text = "52",
                                style = RadarTypography.speedHud,
                                color = colors.textPrimary,
                                maxLines = 1,
                            )
                            Text(
                                text = if (isUz) "sizning tezligingiz" else "ваша скорость",
                                style = RadarTypography.captionSemibold,
                                color = colors.textSecondary,
                                maxLines = 1,
                            )
                        }
                    }

                    Spacer(Modifier.weight(1f))

                    // Тихая кнопка «Закрыть»
                    Surface(
                        onClick = onDismiss,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp),
                        shape = RoundedCornerShape(RadarRadius.cornerInner),
                        color = colors.quietFill,
                        contentColor = colors.textPrimary,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = RadarSpace.inset),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (isUz) "Yopish" else "Закрыть",
                                style = RadarTypography.bodyMedium,
                                color = colors.textPrimary,
                            )
                        }
                    }
                }
            }
        }
    }
}

private tailrec fun findOnboardingActivityWindow(context: Context?): Window? = when (context) {
    is Activity -> context.window
    is ContextWrapper -> findOnboardingActivityWindow(context.baseContext)
    else -> null
}
