package uz.radarmap.feature.onboarding

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.TripStartMode
import uz.radarmap.designsystem.IconBadge
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.PrimaryButton
import uz.radarmap.designsystem.QuietButton
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSpace
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RowMetrics
import java.util.Locale

@Composable
fun OnboardingScreen(
    settings: AppSettings,
    onPlayVoiceSample: () -> Unit,
    onComplete: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val state by settings.state.collectAsStateWithLifecycle()
    val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
    val isResumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val pagerState = rememberPagerState(pageCount = { 3 })

    val isUz = when (state.language) {
        AppLanguage.UZ -> true
        AppLanguage.RU -> false
        AppLanguage.SYSTEM -> Locale.getDefault().language.lowercase().startsWith("uz")
    }

    var permissionRefreshTick by remember { mutableIntStateOf(0) }
    var asking by remember { mutableStateOf(false) }
    var skipped by remember { mutableStateOf<Set<OnboardingStep>>(emptySet()) }
    var fineDenied by remember { mutableStateOf(false) }
    var bgAsked by remember { mutableStateOf(false) }
    var notificationsAsked by remember { mutableStateOf(false) }
    var activityAsked by remember { mutableStateOf(false) }
    var bluetoothAsked by remember { mutableStateOf(false) }
    var batteryAsked by remember { mutableStateOf(false) }
    var pendingBatteryReturn by remember { mutableStateOf(false) }
    var permissionUserInteracted by remember { mutableStateOf(false) }
    var didAutoAdvance by remember { mutableStateOf(false) }

    // Обновляем статусы разрешений при каждом возврате из системных Настроек / диалога батареи
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (pendingBatteryReturn) {
                    pendingBatteryReturn = false
                    batteryAsked = true
                }
                permissionRefreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val fineLocationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        asking = false
        permissionUserInteracted = true
        val granted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            fineDenied = true
        }
        permissionRefreshTick++
    }

    val backgroundLocationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        asking = false
        permissionUserInteracted = true
        bgAsked = true
        permissionRefreshTick++
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        asking = false
        permissionUserInteracted = true
        notificationsAsked = true
        permissionRefreshTick++
    }

    val activityRecognitionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        asking = false
        permissionUserInteracted = true
        activityAsked = true
        permissionRefreshTick++
    }

    val bluetoothConnectLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        asking = false
        permissionUserInteracted = true
        bluetoothAsked = true
        permissionRefreshTick++
    }

    val hasFineLocation = remember(permissionRefreshTick) {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
    }
    val hasBgLocation = remember(permissionRefreshTick) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
    }
    val hasNotifications = remember(permissionRefreshTick) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
    }
    val hasActivity = remember(permissionRefreshTick) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACTIVITY_RECOGNITION,
            ) == PackageManager.PERMISSION_GRANTED
    }
    val hasBluetoothConnect = remember(permissionRefreshTick) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT,
            ) == PackageManager.PERMISSION_GRANTED
    }
    val batteryExempt = remember(permissionRefreshTick) {
        OemBatteryGuide.isIgnoringBatteryOptimizations(context)
    }

    val snapshot = remember(
        hasFineLocation,
        hasBgLocation,
        hasNotifications,
        hasActivity,
        hasBluetoothConnect,
        batteryExempt,
        state.usesMotion,
        state.tripStartMode,
    ) {
        PermissionSnapshot(
            hasFineLocation = hasFineLocation,
            hasBackgroundLocation = hasBgLocation,
            hasNotifications = hasNotifications,
            hasActivityRecognition = hasActivity,
            batteryExempt = batteryExempt,
            usesMotion = state.usesMotion,
            hasBluetoothConnect = hasBluetoothConnect,
            usesBluetoothCarLink = state.tripStartMode != TripStartMode.MANUAL,
        )
    }

    val currentStep = remember(
        snapshot,
        skipped,
        fineDenied,
        bgAsked,
        notificationsAsked,
        activityAsked,
        bluetoothAsked,
        batteryAsked,
    ) {
        OnboardingPermissionLogic.currentStep(
            snapshot = snapshot,
            skipped = skipped,
            fineDenied = fineDenied,
            bgAsked = bgAsked,
            notificationsAsked = notificationsAsked,
            activityAsked = activityAsked,
            batteryAsked = batteryAsked,
            bluetoothAsked = bluetoothAsked,
        )
    }

    // Автопереход на экран настройки через 650 мс после завершения мастера разрешений
    LaunchedEffect(currentStep, pagerState.currentPage, permissionUserInteracted) {
        if (
            currentStep == OnboardingStep.Done &&
            pagerState.currentPage == 1 &&
            permissionUserInteracted &&
            !didAutoAdvance
        ) {
            delay(650L)
            if (pagerState.currentPage == 1 && currentStep == OnboardingStep.Done) {
                didAutoAdvance = true
                pagerState.animateScrollToPage(2)
            }
        }
    }

    fun requestStep(step: OnboardingStep) {
        if (asking) return
        permissionUserInteracted = true
        when (step) {
            OnboardingStep.FineLocation -> {
                asking = true
                fineLocationLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                    ),
                )
            }
            OnboardingStep.BackgroundLocation -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    asking = true
                    backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                } else {
                    bgAsked = true
                }
            }
            OnboardingStep.Notifications -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    asking = true
                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    notificationsAsked = true
                }
            }
            OnboardingStep.ActivityRecognition -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    asking = true
                    activityRecognitionLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION)
                } else {
                    activityAsked = true
                }
            }
            OnboardingStep.BluetoothConnect -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    asking = true
                    bluetoothConnectLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                } else {
                    bluetoothAsked = true
                }
            }
            OnboardingStep.BatteryOptimization -> {
                pendingBatteryReturn = true
                val launched = OemBatteryGuide.openBatterySettings(context)
                if (!launched) {
                    pendingBatteryReturn = false
                    batteryAsked = true
                }
            }
            is OnboardingStep.Settings -> {
                openAppSettings(context)
            }
            OnboardingStep.Done -> {
                scope.launch { pagerState.animateScrollToPage(2) }
            }
        }
    }

    fun skipStep(step: OnboardingStep) {
        permissionUserInteracted = true
        val updated = skipped.toMutableSet()
        updated.add(step)
        if (step == OnboardingStep.FineLocation) {
            updated.add(OnboardingStep.BackgroundLocation)
        }
        skipped = updated
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
        ) {
            // Страницы онбординга с чистым обрезанием области прокрутки перед точками
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clipToBounds(),
            ) {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize(),
                ) { page ->
                    when (page) {
                        0 -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .statusBarsPadding(),
                            ) {
                                OnboardingWelcomePage(
                                    isUz = isUz,
                                    playing = isResumed && pagerState.currentPage == 0,
                                )
                            }
                        }

                        1 -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .statusBarsPadding(),
                            ) {
                                AnimatedContent(
                                    targetState = currentStep,
                                    transitionSpec = {
                                        fadeIn(tween(220)) togetherWith fadeOut(tween(180))
                                    },
                                    label = "permissionStepTransition",
                                ) { targetStep ->
                                    OnboardingPermissionStepView(
                                        step = targetStep,
                                        snapshot = snapshot,
                                        isUz = isUz,
                                        onOpenOemGuide = {
                                            permissionUserInteracted = true
                                            OemBatteryGuide.openVendorAutostartOrAppSettings(context)
                                        },
                                    )
                                }
                            }
                        }

                        else -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .statusBarsPadding(),
                            ) {
                                OnboardingSetupPage(
                                    isUz = isUz,
                                    playing = isResumed && pagerState.currentPage == 2,
                                    voiceMode = state.voiceMode,
                                    tripStartMode = state.tripStartMode,
                                    hasFineLocation = hasFineLocation,
                                    hasBackgroundLocation = hasBgLocation,
                                    onVoiceMode = { mode ->
                                        scope.launch { settings.setVoiceMode(mode) }
                                    },
                                    onTripStartMode = { mode ->
                                        scope.launch { settings.setTripStartMode(mode) }
                                    },
                                    onPlayVoiceSample = onPlayVoiceSample,
                                    onOpenSettings = { openAppSettings(context) },
                                )
                            }
                        }
                    }
                }

            }

            // 3 анимированные точки (активная — 22×7dp пилюля цвета accent)
            OnboardingPageDots(
                currentPage = pagerState.currentPage,
                pageCount = 3,
                isUz = isUz,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = RadarSpace.inset, bottom = RadarSpace.edge),
            )

            // Нижняя панель CTA (строго максимум одна жёлтая кнопка на странице)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = RadarSpace.edge)
                    .padding(bottom = RadarSpace.inset),
            ) {
                when (pagerState.currentPage) {
                    0 -> {
                        PrimaryButton(
                            text = if (isUz) "Davom etish" else "Продолжить",
                            trailingIcon = "chevronRight",
                            onClick = { scope.launch { pagerState.animateScrollToPage(1) } },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    1 -> {
                        PermissionBottomActions(
                            step = currentStep,
                            isUz = isUz,
                            asking = asking,
                            onPrimary = { requestStep(currentStep) },
                            onSecondary = { skipStep(currentStep) },
                            onDoneNext = { scope.launch { pagerState.animateScrollToPage(2) } },
                        )
                    }

                    else -> {
                        PrimaryButton(
                            text = if (isUz) "Xaritani ochish" else "Открыть карту",
                            icon = "check",
                            onClick = onComplete,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        // Плавающий переключатель языка RU | UZ — ТОЛЬКО на странице 0
        AnimatedVisibility(
            visible = pagerState.currentPage == 0,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(150)),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = RadarSpace.gap, end = RadarSpace.edge),
        ) {
            LanguageCapsuleSwitch(
                isUz = isUz,
                onSelect = { language ->
                    scope.launch { settings.setLanguage(language) }
                    AppCompatDelegate.setApplicationLocales(
                        LocaleListCompat.forLanguageTags(language.code),
                    )
                },
            )
        }
    }
}

/**
 * Компактная капсула переключения языка `RU | UZ` (1:1 с `OnboardingView.languageSwitch`):
 * фон `quietFill`, отступ `RadarSpace.tight` (4dp), скользящая `surface`-капсула, зоны `44×36.dp`, `captionBold`.
 */
@Composable
private fun LanguageCapsuleSwitch(
    isUz: Boolean,
    onSelect: (AppLanguage) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val slideOffset by animateDpAsState(
        targetValue = if (isUz) 48.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 500f),
        label = "langCapsuleOffset",
    )

    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(colors.quietFill)
            .padding(RadarSpace.tight),
    ) {
        Box(modifier = Modifier.width(92.dp).height(36.dp)) {
            Box(
                modifier = Modifier
                    .offset(x = slideOffset)
                    .size(width = 44.dp, height = 36.dp)
                    .clip(CircleShape)
                    .background(colors.surface),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(RadarSpace.tight),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LanguageSegmentItem(
                    label = "RU",
                    contentDesc = "Русский",
                    active = !isUz,
                    onClick = { onSelect(AppLanguage.RU) },
                )
                LanguageSegmentItem(
                    label = "UZ",
                    contentDesc = "Oʻzbekcha",
                    active = isUz,
                    onClick = { onSelect(AppLanguage.UZ) },
                )
            }
        }
    }
}

@Composable
private fun LanguageSegmentItem(
    label: String,
    contentDesc: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalRadarColors.current
    Box(
        modifier = Modifier
            .size(width = 44.dp, height = 36.dp)
            .clip(CircleShape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics {
                selected = active
                contentDescription = contentDesc
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = RadarTypography.captionBold,
            color = if (active) colors.textPrimary else colors.textSecondary,
            maxLines = 1,
        )
    }
}

/**
 * Экран 0: анимированная дорожная сцена `OnboardingRoadScene` + заголовок + 3 безрамочные строки.
 */
@Composable
private fun OnboardingWelcomePage(
    isUz: Boolean,
    playing: Boolean,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val reduceMotion = remember(context) { isReducedMotionEnabled(context) }
    val compactHeight = LocalConfiguration.current.screenHeightDp < 680
    val sceneHeight = if (compactHeight) 260.dp else 340.dp

    var rowsShown by remember { mutableStateOf(reduceMotion) }
    LaunchedEffect(Unit) {
        if (!reduceMotion) {
            delay(150L)
            rowsShown = true
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = RadarSpace.section),
        horizontalAlignment = Alignment.Start,
    ) {
        Spacer(Modifier.height(RadarRadius.controlSize + RadarSpace.gap))

        OnboardingRoadScene(
            isUz = isUz,
            playing = playing,
            height = sceneHeight,
            modifier = Modifier.padding(horizontal = RadarSpace.edge),
        )

        Spacer(Modifier.height(if (compactHeight) RadarSpace.edge else RadarSpace.section))

        Text(
            text = if (isUz) {
                "Kamera haqida oldindan ogohlantiradi"
            } else {
                "Предупредит о камере заранее"
            },
            style = RadarTypography.title,
            color = colors.textPrimary,
            modifier = Modifier.padding(horizontal = RadarSpace.section),
        )

        Spacer(Modifier.height(RadarSpace.edge))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RadarSpace.section),
            verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
        ) {
            WelcomeFeatureRow(
                index = 0,
                icon = "camera",
                tone = IconTone.NEUTRAL,
                text = if (isUz) {
                    "Kamerani oldindan koʻrsatadi va titraydi"
                } else {
                    "Покажет камеру и дрогнет заранее"
                },
                shown = rowsShown,
                reduceMotion = reduceMotion,
            )
            WelcomeFeatureRow(
                index = 1,
                icon = "speakerOn",
                tone = IconTone.NEUTRAL,
                text = if (isUz) {
                    "Ovoz bilan — tezlik oshganda va kutilmagan radar haqida"
                } else {
                    "Голосом — при превышении и о внезапном радаре"
                },
                shown = rowsShown,
                reduceMotion = reduceMotion,
            )
            WelcomeFeatureRow(
                index = 2,
                icon = "locationFill",
                tone = IconTone.NEUTRAL,
                text = if (isUz) {
                    "Ekran oʻchiq boʻlsa ham — joylashuvga «Doim» ruxsat bersangiz"
                } else {
                    "С погашенным экраном — если дать геопозицию «Всегда»"
                },
                shown = rowsShown,
                reduceMotion = reduceMotion,
            )
        }
    }
}

@Composable
private fun WelcomeFeatureRow(
    index: Int,
    icon: String,
    tone: IconTone,
    text: String,
    shown: Boolean,
    reduceMotion: Boolean,
) {
    val colors = LocalRadarColors.current
    val delayMs = 200 + index * 120
    val alpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (reduceMotion) 0 else 450,
            delayMillis = if (reduceMotion) 0 else delayMs,
        ),
        label = "welcomeRowAlpha$index",
    )
    val offsetY by animateDpAsState(
        targetValue = if (shown || reduceMotion) 0.dp else RadarSpace.inset,
        animationSpec = tween(
            durationMillis = if (reduceMotion) 0 else 450,
            delayMillis = if (reduceMotion) 0 else delayMs,
        ),
        label = "welcomeRowOffset$index",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(alpha)
            .offset(y = offsetY),
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBadge(icon = icon, size = RowMetrics.badge, tone = tone)
        Text(
            text = text,
            style = RadarTypography.body,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun PermissionBottomActions(
    step: OnboardingStep,
    isUz: Boolean,
    asking: Boolean,
    onPrimary: () -> Unit,
    onSecondary: () -> Unit,
    onDoneNext: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
    ) {
        when (step) {
            OnboardingStep.FineLocation,
            OnboardingStep.BackgroundLocation,
            OnboardingStep.Notifications,
            OnboardingStep.ActivityRecognition,
            OnboardingStep.BluetoothConnect,
            OnboardingStep.BatteryOptimization,
            -> {
                PrimaryButton(
                    text = if (isUz) "Davom etish" else "Продолжить",
                    trailingIcon = "chevronRight",
                    enabled = !asking,
                    onClick = onPrimary,
                    modifier = Modifier.fillMaxWidth(),
                )
                QuietButton(
                    text = if (isUz) "Keyinroq" else "Позже",
                    enabled = !asking,
                    onClick = onSecondary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            is OnboardingStep.Settings -> {
                PrimaryButton(
                    text = if (isUz) "Sozlamalarni ochish" else "Открыть Настройки",
                    icon = "settings",
                    onClick = onPrimary,
                    modifier = Modifier.fillMaxWidth(),
                )
                QuietButton(
                    text = when (step.reason) {
                        SettingsReason.WHEN_IN_USE ->
                            if (isUz) "Fonsiz davom etish" else "Продолжить без фона"
                        SettingsReason.DENIED ->
                            if (isUz) "Ogohlantirishlarsiz davom etish" else "Продолжить без оповещений"
                    },
                    onClick = onSecondary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            OnboardingStep.Done -> {
                PrimaryButton(
                    text = if (isUz) "Keyingi" else "Далее",
                    trailingIcon = "chevronRight",
                    onClick = onDoneNext,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun OnboardingPageDots(
    currentPage: Int,
    pageCount: Int,
    isUz: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val accessibilityLabel = if (isUz) {
        "${currentPage + 1}-sahifa, jami $pageCount"
    } else {
        "Страница ${currentPage + 1} из $pageCount"
    }

    Row(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = accessibilityLabel
        },
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (index in 0 until pageCount) {
            val active = index == currentPage
            val width by animateDpAsState(
                targetValue = if (active) 22.dp else 7.dp,
                animationSpec = spring(dampingRatio = 0.8f, stiffness = 450f),
                label = "pageDotWidth$index",
            )
            val color by animateColorAsState(
                targetValue = if (active) colors.accent else colors.stroke,
                animationSpec = tween(220),
                label = "pageDotColor$index",
            )
            Box(
                modifier = Modifier
                    .width(width)
                    .height(7.dp)
                    .clip(CircleShape)
                    .background(color),
            )
        }
    }
}

internal fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", context.packageName, null)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}
