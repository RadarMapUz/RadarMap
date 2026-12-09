package uz.radarmap.feature.onboarding

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import kotlinx.coroutines.launch
import uz.radarmap.data.AppLanguage
import uz.radarmap.data.AppSettings
import uz.radarmap.data.TripStartMode
import uz.radarmap.data.VoiceMode
import uz.radarmap.designsystem.CameraCoinIcon
import uz.radarmap.designsystem.ChoiceChipPill
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.PrimaryButton
import uz.radarmap.designsystem.QuietButton
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.SecondaryButton
import uz.radarmap.designsystem.SolidPanel
import uz.radarmap.designsystem.SpeedLimitSign
import uz.radarmap.domain.CameraType

@Composable
fun OnboardingScreen(
    settings: AppSettings,
    onPlayVoiceSample: () -> Unit,
    onComplete: () -> Unit,
) {
    val colors = LocalRadarColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by settings.state.collectAsState()
    val pagerState = rememberPagerState(pageCount = { 3 })

    val isUz = state.language == AppLanguage.UZ
    var permissionRefreshTick by remember { mutableIntStateOf(0) }

    val fineLocationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { permissionRefreshTick++ }

    val backgroundLocationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { permissionRefreshTick++ }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { permissionRefreshTick++ }

    val activityRecognitionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { permissionRefreshTick++ }

    // Пересчёт статусов разрешений при каждом возврате из системного диалога
    val hasFineLocation = remember(permissionRefreshTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }
    val hasBgLocation = remember(permissionRefreshTick) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
    }
    val hasNotifications = remember(permissionRefreshTick) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
    val hasActivity = remember(permissionRefreshTick) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED
    }
    val batteryExempt = remember(permissionRefreshTick) {
        OemBatteryGuide.isIgnoringBatteryOptimizations(context)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        // Верхний переключатель языка RU / OʻZ
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "RadarMap",
                style = RadarTypography.headline,
                color = colors.accent,
                fontWeight = FontWeight.ExtraBold,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChipPill(
                    label = "Русский",
                    selected = !isUz,
                    onClick = {
                        scope.launch { settings.setLanguage(AppLanguage.RU) }
                        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("ru"))
                    },
                )
                ChoiceChipPill(
                    label = "Oʻzbekcha",
                    selected = isUz,
                    onClick = {
                        scope.launch { settings.setLanguage(AppLanguage.UZ) }
                        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("uz"))
                    },
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        HorizontalPager(
            state = pagerState,
            modifier = Modifier.weight(1f),
        ) { page ->
            when (page) {
                0 -> OnboardingWelcomePage(
                    isUz = isUz,
                    onPlayVoiceSample = onPlayVoiceSample,
                )
                1 -> OnboardingPermissionsPage(
                    isUz = isUz,
                    hasFineLocation = hasFineLocation,
                    hasBgLocation = hasBgLocation,
                    hasNotifications = hasNotifications,
                    hasActivity = hasActivity,
                    batteryExempt = batteryExempt,
                    onRequestFine = {
                        fineLocationLauncher.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION,
                            ),
                        )
                    },
                    onRequestBg = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                        }
                    },
                    onRequestNotifications = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onRequestActivity = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            activityRecognitionLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION)
                        }
                    },
                    onRequestBattery = {
                        runCatching {
                            context.startActivity(OemBatteryGuide.requestIgnoreBatteryOptimizationsIntent(context))
                        }
                        permissionRefreshTick++
                    },
                    onOpenOemGuide = { OemBatteryGuide.openVendorAutostartOrAppSettings(context) },
                )
                else -> OnboardingSetupPage(
                    isUz = isUz,
                    tripStartMode = state.tripStartMode,
                    voiceMode = state.voiceMode,
                    onTripStartMode = { m -> scope.launch { settings.setTripStartMode(m) } },
                    onVoiceMode = { v -> scope.launch { settings.setVoiceMode(v) } },
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        // Индикатор страниц
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(3) { i ->
                Box(
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .size(if (pagerState.currentPage == i) 10.dp else 7.dp)
                        .clip(CircleShape)
                        .background(if (pagerState.currentPage == i) colors.accent else colors.hairline),
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        if (pagerState.currentPage < 2) {
            PrimaryButton(
                text = if (isUz) "Davom etish" else "Продолжить",
                onClick = { scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) } },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            PrimaryButton(
                text = if (isUz) "Boshlash" else "Начать поездки",
                onClick = onComplete,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun OnboardingWelcomePage(
    isUz: Boolean,
    onPlayVoiceSample: () -> Unit,
) {
    val colors = LocalRadarColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CameraCoinIcon(type = CameraType.StationaryRadar, size = 56.dp)
            SpeedLimitSign(limitKmh = 60, size = 56.dp)
            CameraCoinIcon(type = CameraType.Tripod, size = 56.dp)
        }
        Text(
            text = if (isUz) "O‘zbekiston kameralari va ovozli radar-detektor"
            else "Камеры Узбекистана и голосовой радар-детектор",
            style = RadarTypography.title,
            color = colors.textPrimary,
        )
        Text(
            text = if (isUz) {
                "RadarMap barcha statsionar kameralar, radarlar va haydovchilar belgilagan ko‘chma postlar haqida internetsiz ham ogohlantiradi."
            } else {
                "RadarMap заранее предупреждает о стационарных камерах, радарах и треногах водителей по всему Узбекистану — даже без интернета."
            },
            style = RadarTypography.body,
            color = colors.textSecondary,
        )
        SolidPanel(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = if (isUz) "Ovozli ogohlantirish namunasi" else "Пример голосового оповещения",
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (isUz) "«Radar, 300 metr» — jonli o‘zbekcha diktor ovozi"
                else "«Камера, 300 метров» — чёткий голос за рулём",
                style = RadarTypography.caption,
                color = colors.textSecondary,
            )
            Spacer(Modifier.height(10.dp))
            SecondaryButton(
                text = if (isUz) "Ovozni tinglash" else "Прослушать оповещение",
                onClick = onPlayVoiceSample,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        SolidPanel(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = if (isUz) "Maxfiylik kafolati" else "Приватность по умолчанию",
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (isUz) {
                    "Hisob qaydnomasi talab qilinmaydi. Barcha safarlar, jarimalar va manzillar faqat telefoningizda saqlanadi."
                } else {
                    "Без аккаунтов и слежки. Поездки, штрафы, Дом и Работа хранятся только на вашем телефоне."
                },
                style = RadarTypography.caption,
                color = colors.textSecondary,
            )
        }
    }
}

@Composable
private fun OnboardingPermissionsPage(
    isUz: Boolean,
    hasFineLocation: Boolean,
    hasBgLocation: Boolean,
    hasNotifications: Boolean,
    hasActivity: Boolean,
    batteryExempt: Boolean,
    onRequestFine: () -> Unit,
    onRequestBg: () -> Unit,
    onRequestNotifications: () -> Unit,
    onRequestActivity: () -> Unit,
    onRequestBattery: () -> Unit,
    onOpenOemGuide: () -> Unit,
) {
    val colors = LocalRadarColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = if (isUz) "Ishonchli ishlashi uchun ruxsatlar" else "Разрешения для надёжной работы",
            style = RadarTypography.title,
            color = colors.textPrimary,
        )
        PermissionStepCard(
            title = if (isUz) "1. Aniq geolokatsiya (GPS)" else "1. Точная геолокация (GPS)",
            subtitle = if (isUz) "Tezlik va kameralargacha masofani aniqlash uchun."
            else "Для расчёта скорости и расстояния до камер.",
            granted = hasFineLocation,
            buttonLabel = if (isUz) "Ruxsat berish" else "Разрешить",
            doneLabel = if (isUz) "Berilgan" else "Разрешено",
            onAction = onRequestFine,
        )
        PermissionStepCard(
            title = if (isUz) "2. Fonda geolokatsiya («Har doim»)" else "2. Геолокация в фоне («Всегда»)",
            subtitle = if (isUz) "Ekran o‘chiq yoki boshqa ilova ochiq bo‘lganda ham ogohlantiradi."
            else "Чтобы камеры предупреждали с выключенным экраном и в кармане.",
            granted = hasBgLocation,
            buttonLabel = if (isUz) "Yoqish" else "Включить",
            doneLabel = if (isUz) "Yoqilgan" else "Включено",
            enabled = hasFineLocation,
            onAction = onRequestBg,
        )
        PermissionStepCard(
            title = if (isUz) "3. Bildirishnomalar" else "3. Уведомления",
            subtitle = if (isUz) "Safar paneli va kamera signallari uchun."
            else "Для шторки поездки и предупреждений о камерах.",
            granted = hasNotifications,
            buttonLabel = if (isUz) "Ruxsat berish" else "Разрешить",
            doneLabel = if (isUz) "Berilgan" else "Разрешено",
            onAction = onRequestNotifications,
        )
        PermissionStepCard(
            title = if (isUz) "4. Harakatni aniqlash" else "4. Распознавание движения",
            subtitle = if (isUz) "Avtostart va uyda yolg‘on signallarni o‘chirish uchun."
            else "Для автостарта поездки и тишины дома/пешком.",
            granted = hasActivity,
            buttonLabel = if (isUz) "Ruxsat berish" else "Разрешить",
            doneLabel = if (isUz) "Berilgan" else "Разрешено",
            onAction = onRequestActivity,
        )
        SolidPanel(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = if (isUz) "5. Batareya va fonda ishlash" else "5. Батарея и работа в фоне",
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = OemBatteryGuide.vendorHint(isUz),
                style = RadarTypography.caption,
                color = colors.textSecondary,
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!batteryExempt) {
                    SecondaryButton(
                        text = if (isUz) "Cheklovni olish" else "Без ограничений",
                        onClick = onRequestBattery,
                        modifier = Modifier.weight(1f),
                    )
                }
                QuietButton(
                    text = if (isUz) "Sozlamalarni ochish" else "Настройки телефона",
                    onClick = onOpenOemGuide,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun PermissionStepCard(
    title: String,
    subtitle: String,
    granted: Boolean,
    buttonLabel: String,
    doneLabel: String,
    enabled: Boolean = true,
    onAction: () -> Unit,
) {
    val colors = LocalRadarColors.current
    SolidPanel(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = RadarTypography.bodyMedium, color = colors.textPrimary)
                Spacer(Modifier.height(2.dp))
                Text(subtitle, style = RadarTypography.caption, color = colors.textSecondary)
            }
            Spacer(Modifier.width(10.dp))
            if (granted) {
                Text(
                    text = "✓ $doneLabel",
                    style = RadarTypography.bodyMedium,
                    color = colors.success,
                )
            } else {
                SecondaryButton(text = buttonLabel, onClick = onAction, enabled = enabled)
            }
        }
    }
}

@Composable
private fun OnboardingSetupPage(
    isUz: Boolean,
    tripStartMode: TripStartMode,
    voiceMode: VoiceMode,
    onTripStartMode: (TripStartMode) -> Unit,
    onVoiceMode: (VoiceMode) -> Unit,
) {
    val colors = LocalRadarColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = if (isUz) "Safar va ovoz rejimi" else "Как начинать поездку и говорить",
            style = RadarTypography.title,
            color = colors.textPrimary,
        )
        SolidPanel(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = if (isUz) "Safar boshlanishi" else "Старт поездки",
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
            )
            Spacer(Modifier.height(8.dp))
            val modes = listOf(
                TripStartMode.SMART to (if (isUz) "Aqlli (tavsiya)" else "Умный (реком.)"),
                TripStartMode.AUTO to (if (isUz) "Avtomatik" else "Авто"),
                TripStartMode.CAR_ONLY to (if (isUz) "Faqat mashinada" else "Только в машине"),
                TripStartMode.MANUAL to (if (isUz) "Qo‘lda" else "Вручную"),
            )
            modes.chunked(2).forEach { pair ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for ((mode, label) in pair) {
                        ChoiceChipPill(
                            label = label,
                            selected = tripStartMode == mode,
                            onClick = { onTripStartMode(mode) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        SolidPanel(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = if (isUz) "Ovozli ogohlantirish" else "Голосовые оповещения",
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ChoiceChipPill(
                    label = if (isUz) "Aqlli" else "Умно",
                    selected = voiceMode == VoiceMode.SMART,
                    onClick = { onVoiceMode(VoiceMode.SMART) },
                    modifier = Modifier.weight(1f),
                )
                ChoiceChipPill(
                    label = if (isUz) "Barchasi" else "Обо всех",
                    selected = voiceMode == VoiceMode.ALWAYS,
                    onClick = { onVoiceMode(VoiceMode.ALWAYS) },
                    modifier = Modifier.weight(1f),
                )
                ChoiceChipPill(
                    label = if (isUz) "Ovozisiz" else "Молча",
                    selected = voiceMode == VoiceMode.OFF,
                    onClick = { onVoiceMode(VoiceMode.OFF) },
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (isUz) {
                    "«Aqlli» rejimda tezlik oshganda, ko‘chma radarlarda va notanish kameralarda gapiradi."
                } else {
                    "В «Умном» режиме — коротко в городе, срочно при превышении и треногах, тихо на знакомых камерах."
                },
                style = RadarTypography.caption,
                color = colors.textSecondary,
            )
        }
    }
}
