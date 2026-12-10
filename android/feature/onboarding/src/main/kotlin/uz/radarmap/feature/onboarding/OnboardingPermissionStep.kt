package uz.radarmap.feature.onboarding

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import uz.radarmap.designsystem.IconBadge
import uz.radarmap.designsystem.IconTone
import uz.radarmap.designsystem.LocalRadarColors
import uz.radarmap.designsystem.RadarRadius
import uz.radarmap.designsystem.RadarSpace
import uz.radarmap.designsystem.RadarTheme
import uz.radarmap.designsystem.RadarTypography
import uz.radarmap.designsystem.RadarUiIcon
import uz.radarmap.designsystem.RowDivider
import uz.radarmap.designsystem.RowGroup
import uz.radarmap.designsystem.RowItem
import uz.radarmap.designsystem.RowMetrics
import java.util.Locale

internal enum class SettingsReason {
    WHEN_IN_USE,
    DENIED,
}

internal sealed interface OnboardingStep {
    data object FineLocation : OnboardingStep
    data object BackgroundLocation : OnboardingStep
    data object Notifications : OnboardingStep
    data object ActivityRecognition : OnboardingStep
    data object BluetoothConnect : OnboardingStep
    data object BatteryOptimization : OnboardingStep
    data class Settings(val reason: SettingsReason) : OnboardingStep
    data object Done : OnboardingStep
}

internal data class PermissionSnapshot(
    val hasFineLocation: Boolean,
    val hasBackgroundLocation: Boolean,
    val hasNotifications: Boolean,
    val hasActivityRecognition: Boolean,
    val batteryExempt: Boolean,
    val sdkInt: Int = Build.VERSION.SDK_INT,
    val usesMotion: Boolean = true,
    val hasBluetoothConnect: Boolean = true,
    val usesBluetoothCarLink: Boolean = true,
) {
    val backgroundRelevant: Boolean get() = sdkInt >= Build.VERSION_CODES.Q
    val notificationsRelevant: Boolean get() = sdkInt >= Build.VERSION_CODES.TIRAMISU
    val activityRelevant: Boolean get() = sdkInt >= Build.VERSION_CODES.Q && usesMotion
    val bluetoothRelevant: Boolean get() = sdkInt >= Build.VERSION_CODES.S && usesBluetoothCarLink
}

internal data class PermissionSummaryItem(
    val icon: String,
    val tone: IconTone,
    val title: String,
    val granted: Boolean,
)

internal object OnboardingPermissionLogic {

    fun applicableSteps(snapshot: PermissionSnapshot): List<OnboardingStep> = buildList {
        add(OnboardingStep.FineLocation)
        if (snapshot.backgroundRelevant) add(OnboardingStep.BackgroundLocation)
        if (snapshot.notificationsRelevant) add(OnboardingStep.Notifications)
        if (snapshot.activityRelevant) add(OnboardingStep.ActivityRecognition)
        if (snapshot.bluetoothRelevant) add(OnboardingStep.BluetoothConnect)
        add(OnboardingStep.BatteryOptimization)
    }

    fun stepNumber(step: OnboardingStep, snapshot: PermissionSnapshot): Pair<Int, Int>? {
        val steps = applicableSteps(snapshot)
        val idx = steps.indexOf(step)
        return if (idx >= 0) (idx + 1) to steps.size else null
    }

    /**
     * Выбирает один текущий шаг мастера разрешений, автоматически пропуская уже выданные.
     */
    fun currentStep(
        snapshot: PermissionSnapshot,
        skipped: Set<OnboardingStep>,
        fineDenied: Boolean,
        bgAsked: Boolean,
        notificationsAsked: Boolean,
        activityAsked: Boolean,
        batteryAsked: Boolean,
        bluetoothAsked: Boolean = false,
    ): OnboardingStep {
        if (!snapshot.hasFineLocation) {
            if (fineDenied) {
                val settingsDenied = OnboardingStep.Settings(SettingsReason.DENIED)
                if (settingsDenied !in skipped) return settingsDenied
            } else if (OnboardingStep.FineLocation !in skipped) {
                return OnboardingStep.FineLocation
            }
        }

        if (snapshot.backgroundRelevant && snapshot.hasFineLocation && !snapshot.hasBackgroundLocation) {
            if (bgAsked) {
                val settingsWhenInUse = OnboardingStep.Settings(SettingsReason.WHEN_IN_USE)
                if (settingsWhenInUse !in skipped) return settingsWhenInUse
            } else if (
                OnboardingStep.BackgroundLocation !in skipped &&
                OnboardingStep.FineLocation !in skipped
            ) {
                return OnboardingStep.BackgroundLocation
            }
        }

        if (
            snapshot.notificationsRelevant &&
            !snapshot.hasNotifications &&
            !notificationsAsked &&
            OnboardingStep.Notifications !in skipped
        ) {
            return OnboardingStep.Notifications
        }

        if (
            snapshot.activityRelevant &&
            !snapshot.hasActivityRecognition &&
            !activityAsked &&
            OnboardingStep.ActivityRecognition !in skipped
        ) {
            return OnboardingStep.ActivityRecognition
        }

        if (
            snapshot.bluetoothRelevant &&
            !snapshot.hasBluetoothConnect &&
            !bluetoothAsked &&
            OnboardingStep.BluetoothConnect !in skipped
        ) {
            return OnboardingStep.BluetoothConnect
        }

        if (
            !snapshot.batteryExempt &&
            !batteryAsked &&
            OnboardingStep.BatteryOptimization !in skipped
        ) {
            return OnboardingStep.BatteryOptimization
        }

        return OnboardingStep.Done
    }

    fun buildSummary(snapshot: PermissionSnapshot, isUz: Boolean): List<PermissionSummaryItem> = buildList {
        add(
            PermissionSummaryItem(
                icon = "locationFill",
                tone = IconTone.NEUTRAL,
                title = if (isUz) "Joylashuv «Doim»" else "Геопозиция «Всегда»",
                granted = snapshot.hasFineLocation && snapshot.hasBackgroundLocation,
            ),
        )
        add(
            PermissionSummaryItem(
                icon = "bellBadge",
                tone = IconTone.NEUTRAL,
                title = if (isUz) "Bildirishnomalar" else "Уведомления",
                granted = snapshot.hasNotifications,
            ),
        )
        if (snapshot.activityRelevant) {
            add(
                PermissionSummaryItem(
                    icon = "steeringWheel",
                    tone = IconTone.NEUTRAL,
                    title = if (isUz) "Harakat" else "Движение",
                    granted = snapshot.hasActivityRecognition,
                ),
            )
        }
        if (snapshot.bluetoothRelevant) {
            add(
                PermissionSummaryItem(
                    icon = "car",
                    tone = IconTone.NEUTRAL,
                    title = "Bluetooth",
                    granted = snapshot.hasBluetoothConnect,
                ),
            )
        }
        add(
            PermissionSummaryItem(
                icon = "shieldCheck",
                tone = IconTone.NEUTRAL,
                title = if (isUz) "Fonda ishlash" else "Работа в фоне",
                granted = snapshot.batteryExempt,
            ),
        )
    }
}

/**
 * Слова системных окон Android — на языке устройства (RU / UZ / EN),
 * чтобы макет окна совпадал с тем, что покажет система.
 */
internal data class SystemDialogWords(
    val locationTitle: String,
    val preciseLabel: String,
    val locationButtons: List<String>,
    val locationPick: Int,
    val alwaysTitle: String,
    val alwaysButtons: List<String>,
    val alwaysPick: Int,
    val notificationsTitle: String,
    val activityTitle: String,
    val bluetoothTitle: String,
    val batteryTitle: String,
    val batteryButtons: List<String>,
    val pairButtons: List<String>,
    val settingsApp: String,
    val settingsPermissions: String,
    val settingsLocation: String,
    val settingsAlways: String,
    val settingsPrecise: String,
    val onWord: String,
) {
    val whileUsing: String get() = locationButtons[locationPick]
    val allowAllTheTime: String get() = alwaysButtons[alwaysPick]
    val allowWord: String get() = pairButtons[1]

    companion object {
        fun forSystemLocale(appName: String = "RadarMap"): SystemDialogWords {
            val lang = Locale.getDefault().language.lowercase()
            return when {
                lang.startsWith("ru") -> russian(appName)
                lang.startsWith("uz") -> uzbek(appName)
                else -> english(appName)
            }
        }

        private fun russian(app: String) = SystemDialogWords(
            locationTitle = "Разрешить приложению «$app» доступ к данным о местоположении?",
            preciseLabel = "Точное: вкл.",
            locationButtons = listOf(
                "При использовании приложения",
                "Только в этот раз",
                "Запретить",
            ),
            locationPick = 0,
            alwaysTitle = "Доступ «$app» к местоположению",
            alwaysButtons = listOf(
                "Разрешать в любом режиме",
                "Только при использовании",
                "Запретить",
            ),
            alwaysPick = 0,
            notificationsTitle = "Разрешить приложению «$app» отправлять вам уведомления?",
            activityTitle = "Разрешить приложению «$app» доступ к данным о физической активности?",
            bluetoothTitle = "Разрешить приложению «$app» находить и подключаться к устройствам поблизости?",
            batteryTitle = "Оптимизация батареи для «$app»",
            batteryButtons = listOf("Без ограничений", "Оптимизация"),
            pairButtons = listOf("Запретить", "Разрешить"),
            settingsApp = "Настройки → Приложения → $app",
            settingsPermissions = "Разрешения → Местоположение",
            settingsLocation = "Местоположение",
            settingsAlways = "Разрешать в любом режиме",
            settingsPrecise = "Точное местоположение",
            onWord = "вкл.",
        )

        private fun uzbek(app: String) = SystemDialogWords(
            locationTitle = "«$app» ilovasiga joylashuv maʼlumotlaridan foydalanishga ruxsat berilsinmi?",
            preciseLabel = "Aniq: yoqilgan",
            locationButtons = listOf(
                "Ilovadan foydalanayotganda",
                "Faqat bu safar",
                "Ruxsat bermaslik",
            ),
            locationPick = 0,
            alwaysTitle = "«$app» uchun joylashuvga ruxsat",
            alwaysButtons = listOf(
                "Har doim ruxsat berish",
                "Faqat foydalanganda",
                "Ruxsat bermaslik",
            ),
            alwaysPick = 0,
            notificationsTitle = "«$app» ilovasiga bildirishnomalar yuborishga ruxsat berilsinmi?",
            activityTitle = "«$app» ilovasiga jismoniy faollikni aniqlashga ruxsat berilsinmi?",
            bluetoothTitle = "«$app» ilovasiga yaqin atrofdagi qurilmalarni topish va ulanishga ruxsat berilsinmi?",
            batteryTitle = "«$app» uchun batareya sozlamalari",
            batteryButtons = listOf("Cheklovlarsiz", "Tejamkorlik"),
            pairButtons = listOf("Ruxsat bermaslik", "Ruxsat berish"),
            settingsApp = "Sozlamalar → Ilovalar → $app",
            settingsPermissions = "Ruxsatlar → Joylashuv",
            settingsLocation = "Joylashuv",
            settingsAlways = "Har doim ruxsat berish",
            settingsPrecise = "Aniq joylashuv",
            onWord = "yoqilgan",
        )

        private fun english(app: String) = SystemDialogWords(
            locationTitle = "Allow $app to access this device’s location?",
            preciseLabel = "Precise: On",
            locationButtons = listOf(
                "While using the app",
                "Only this time",
                "Don’t allow",
            ),
            locationPick = 0,
            alwaysTitle = "Location access for $app",
            alwaysButtons = listOf(
                "Allow all the time",
                "Allow only while using the app",
                "Don’t allow",
            ),
            alwaysPick = 0,
            notificationsTitle = "Allow $app to send you notifications?",
            activityTitle = "Allow $app to access your physical activity?",
            bluetoothTitle = "Allow $app to find, connect to, and determine the relative position of nearby devices?",
            batteryTitle = "Battery optimization for $app",
            batteryButtons = listOf("Unrestricted", "Optimized"),
            pairButtons = listOf("Don’t allow", "Allow"),
            settingsApp = "Settings → Apps → $app",
            settingsPermissions = "Permissions → Location",
            settingsLocation = "Location",
            settingsAlways = "Allow all the time",
            settingsPrecise = "Use precise location",
            onWord = "On",
        )
    }
}

/**
 * Один шаг мастера разрешений (1:1 с `OnboardingPermissionStep.swift`):
 * «Шаг X из Y» → заголовок → короткое пояснение → макет системного окна или путь в Настройках → итог.
 */
@Composable
internal fun OnboardingPermissionStepView(
    step: OnboardingStep,
    snapshot: PermissionSnapshot,
    isUz: Boolean,
    onOpenOemGuide: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    val words = remember { SystemDialogWords.forSystemLocale() }
    val stepNumber = remember(step, snapshot) { OnboardingPermissionLogic.stepNumber(step, snapshot) }
    val vendor = remember { OemBatteryGuide.detectVendor() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = RadarSpace.edge, vertical = RadarSpace.section),
        horizontalAlignment = Alignment.Start,
    ) {
        if (stepNumber != null) {
            val (idx, total) = stepNumber
            Text(
                text = if (isUz) "$idx-qadam, jami $total" else "Шаг $idx из $total",
                style = RadarTypography.captionSemibold,
                color = colors.textSecondary,
                modifier = Modifier.padding(bottom = RadarSpace.tight),
            )
        }

        Text(
            text = stepTitle(step, isUz),
            style = RadarTypography.title,
            color = colors.textPrimary,
            modifier = Modifier.padding(bottom = RadarSpace.gap),
        )

        Text(
            text = stepLead(step, words, isUz),
            style = RadarTypography.body,
            color = colors.textSecondary,
            modifier = Modifier.padding(bottom = RadarSpace.inset),
        )

        when (step) {
            OnboardingStep.FineLocation -> {
                PreciseLocationNote(preciseLabel = words.preciseLabel, isUz = isUz)
                Spacer(Modifier.height(RadarSpace.inset))
                DialogMockupBlock(isUz = isUz) {
                    SystemDialogPicture(
                        title = words.locationTitle,
                        preciseLabel = words.preciseLabel,
                        buttons = words.locationButtons,
                        pickedIndex = words.locationPick,
                        horizontal = false,
                    )
                }
                Spacer(Modifier.height(RadarSpace.inset))
                PrivacyLockNote(isUz = isUz)
            }

            OnboardingStep.BackgroundLocation -> {
                DialogMockupBlock(isUz = isUz) {
                    SystemDialogPicture(
                        title = words.alwaysTitle,
                        message = if (isUz) {
                            "Ilova yopiq yoki ishlatilmayotgan paytda ham kameralar haqida ogohlantirish uchun"
                        } else {
                            "Чтобы предупреждать о камерах, даже когда приложение закрыто или не используется"
                        },
                        buttons = words.alwaysButtons,
                        pickedIndex = words.alwaysPick,
                        horizontal = false,
                    )
                }
                Spacer(Modifier.height(RadarSpace.inset))
                PrivacyLockNote(isUz = isUz)
            }

            OnboardingStep.Notifications -> {
                DialogMockupBlock(isUz = isUz) {
                    SystemDialogPicture(
                        title = words.notificationsTitle,
                        buttons = words.pairButtons,
                        pickedIndex = 1,
                        horizontal = true,
                    )
                }
            }

            OnboardingStep.ActivityRecognition -> {
                DialogMockupBlock(isUz = isUz) {
                    SystemDialogPicture(
                        title = words.activityTitle,
                        message = if (isUz) {
                            "Mashinaga oʻtirganingizda safarni avtomatik boshlash uchun"
                        } else {
                            "Чтобы автоматически начинать поездку в машине и не срабатывать пешком"
                        },
                        buttons = words.pairButtons,
                        pickedIndex = 1,
                        horizontal = true,
                    )
                }
            }

            OnboardingStep.BluetoothConnect -> {
                DialogMockupBlock(isUz = isUz) {
                    SystemDialogPicture(
                        title = words.bluetoothTitle,
                        message = if (isUz) {
                            "Mashina magnitolasiga ulanganda safarni avtomatik boshlash uchun (ixtiyoriy)"
                        } else {
                            "Чтобы узнавать магнитолу вашей машины для автостарта (необязательно)"
                        },
                        buttons = words.pairButtons,
                        pickedIndex = 1,
                        horizontal = true,
                    )
                }
            }

            OnboardingStep.BatteryOptimization -> {
                DialogMockupBlock(isUz = isUz) {
                    SystemDialogPicture(
                        title = words.batteryTitle,
                        buttons = words.batteryButtons,
                        pickedIndex = 0,
                        horizontal = false,
                    )
                }
                if (vendor != OemBatteryGuide.Vendor.GENERIC) {
                    Spacer(Modifier.height(RadarSpace.inset))
                    RowGroup {
                        RowItem(
                            title = if (isUz) "Avtoishga tushirish va batareya" else "Автозапуск и батарея",
                            subtitle = vendorDisplayName(vendor),
                            icon = "settings",
                            iconTone = IconTone.NEUTRAL,
                            showChevron = true,
                            onClick = onOpenOemGuide,
                        )
                    }
                }
            }

            is OnboardingStep.Settings -> {
                SettingsPathCard(reason = step.reason, words = words, isUz = isUz)
            }

            OnboardingStep.Done -> {
                val summary = remember(snapshot, isUz) {
                    OnboardingPermissionLogic.buildSummary(snapshot, isUz)
                }
                PermissionSummaryCard(items = summary, isUz = isUz)
            }
        }
    }
}

private fun stepTitle(step: OnboardingStep, isUz: Boolean): String = when (step) {
    OnboardingStep.FineLocation ->
        if (isUz) "Qayerdasiz — oldindagi kameralarni koʻrish uchun"
        else "Где вы — чтобы видеть камеры впереди"
    OnboardingStep.BackgroundLocation ->
        if (isUz) "Ekran oʻchiq boʻlganda ogohlantirish uchun"
        else "Чтобы предупреждать с погашенным экраном"
    OnboardingStep.Notifications ->
        if (isUz) "Safar boshlanmaganda kamera signali"
        else "Сигнал о камере, когда поездка не идёт"
    OnboardingStep.ActivityRecognition ->
        if (isUz) "Safar oʻzi boshlanishi uchun"
        else "Чтобы поездка начиналась сама"
    OnboardingStep.BluetoothConnect ->
        if (isUz) "Mashinangizni Bluetooth orqali tanish uchun"
        else "Чтобы узнавать вашу машину по Bluetooth"
    OnboardingStep.BatteryOptimization ->
        if (isUz) "Fonda ishlash uzilib qolmasligi uchun"
        else "Чтобы экран и фон не засыпали"
    is OnboardingStep.Settings -> when (step.reason) {
        SettingsReason.WHEN_IN_USE ->
            if (isUz) "Ekran oʻchiq boʻlsa, kameralar haqida aytilmaydi"
            else "С погашенным экраном камеры будут молчать"
        SettingsReason.DENIED ->
            if (isUz) "Joylashuvsiz kameralar haqida ogohlantirish boʻlmaydi"
            else "Без геопозиции камер не будет"
    }
    OnboardingStep.Done ->
        if (isUz) "Ruxsatlar tayyor" else "Разрешения готовы"
}

private fun stepLead(step: OnboardingStep, words: SystemDialogWords, isUz: Boolean): String = when (step) {
    OnboardingStep.FineLocation ->
        if (isUz) "Hozir Android soʻraydi. «${words.whileUsing}» ni tanlang."
        else "Сейчас Android спросит. Выберите «${words.whileUsing}»."
    OnboardingStep.BackgroundLocation ->
        if (isUz) {
            "RadarMap fonda tezlik kameralari haqida ogohlantirish uchun ilova yopiq yoki ishlatilmayotgan paytda ham joylashuv maʼlumotlarini yigʻadi. Android sozlamalarni ochadi — «${words.allowAllTheTime}» ni tanlang."
        } else {
            "RadarMap собирает данные о местоположении, даже когда приложение закрыто или не используется, чтобы предупреждать о камерах в фоне. Android откроет настройки — выберите «${words.allowAllTheTime}»."
        }
    OnboardingStep.Notifications, OnboardingStep.ActivityRecognition ->
        if (isUz) "Hozir Android soʻraydi. «${words.allowWord}» ni tanlang."
        else "Сейчас Android спросит. Выберите «${words.allowWord}»."
    OnboardingStep.BluetoothConnect ->
        if (isUz) {
            "Ixtiyoriy: faqat mashina magnitolasi orqali avtostart uchun. «${words.allowWord}» ni tanlang yoki oʻtkazib yuboring."
        } else {
            "Необязательно: нужно только для автостарта по Bluetooth-магнитоле. Выберите «${words.allowWord}» или пропустите."
        }
    OnboardingStep.BatteryOptimization ->
        OemBatteryGuide.vendorHint(isUz)
    is OnboardingStep.Settings -> when (step.reason) {
        SettingsReason.WHEN_IN_USE ->
            if (isUz) "«Doim»siz choʻntakda va fonda ogohlantirish boʻlmaydi. Faqat Sozlamalarda yoqish mumkin."
            else "Без «Всегда» в кармане и в фоне предупреждений нет. Включить можно в Настройках."
        SettingsReason.DENIED ->
            if (isUz) "Ilova qayerdaligingizni bilmaydi va ogohlantira olmaydi. Sozlamalarda yoqish mumkin."
            else "Приложение не знает, где вы, и не может предупредить. Включить можно в Настройках."
    }
    OnboardingStep.Done ->
        if (isUz) "Sozlamalarda oʻzgartirish mumkin." else "Поменять можно в Настройках."
}

private fun vendorDisplayName(vendor: OemBatteryGuide.Vendor): String = when (vendor) {
    OemBatteryGuide.Vendor.XIAOMI -> "Xiaomi / Redmi / POCO"
    OemBatteryGuide.Vendor.SAMSUNG -> "Samsung One UI"
    OemBatteryGuide.Vendor.HUAWEI_HONOR -> "Honor / Huawei"
    OemBatteryGuide.Vendor.OPPO_REALME -> "OPPO / Realme / OnePlus"
    OemBatteryGuide.Vendor.VIVO -> "Vivo / iQOO"
    OemBatteryGuide.Vendor.GENERIC -> "Android"
}

@Composable
private fun PreciseLocationNote(
    preciseLabel: String,
    isUz: Boolean,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.inset),
        verticalAlignment = Alignment.Top,
    ) {
        IconBadge(icon = "scope", size = RowMetrics.badge, tone = RadarTheme.attentionTone)
        Column(verticalArrangement = Arrangement.spacedBy(RadarSpace.tight)) {
            Text(
                text = if (isUz) "«$preciseLabel» belgisiga tegmang" else "Плашку «$preciseLabel» не трогайте",
                style = RadarTypography.bodyMedium,
                color = colors.textPrimary,
            )
            Text(
                text = if (isUz) {
                    "Usiz aniqlik — kilometrlab, oldindagi kamerani aniqlab boʻlmaydi"
                } else {
                    "Без неё точность — километры, и камеру впереди не определить"
                },
                style = RadarTypography.caption,
                color = colors.textSecondary,
            )
        }
    }
}

@Composable
private fun PrivacyLockNote(isUz: Boolean) {
    val colors = LocalRadarColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap),
    ) {
        RadarUiIcon(
            name = "lockShield",
            tint = colors.textSecondary,
            size = 15.dp,
        )
        Text(
            text = if (isUz) {
                "Tarix, uy va ish faqat telefoningizda qoladi"
            } else {
                "История, дом и работа остаются только на телефоне"
            },
            style = RadarTypography.caption,
            color = colors.textSecondary,
        )
    }
}

@Composable
private fun DialogMockupBlock(
    isUz: Boolean,
    content: @Composable () -> Unit,
) {
    val colors = LocalRadarColors.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
    ) {
        content()
        Text(
            text = if (isUz) "Android oynasi — tizim tilida chiqadi" else "Окно Android — на языке системы",
            style = RadarTypography.caption,
            color = colors.textTertiary,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Макет системного окна разрешений (1:1 с `SystemDialogPicture` из `OnboardingPermissionStep.swift`):
 * `widthIn(max = 290.dp)`, `surface`, `cornerPanel` (20dp), рамка `1dp edgeOverMap` без теней,
 * нужная кнопка подсвечена `accent @ 12%` + bold + стрелка.
 */
@Composable
internal fun SystemDialogPicture(
    title: String,
    buttons: List<String>,
    pickedIndex: Int,
    modifier: Modifier = Modifier,
    message: String? = null,
    preciseLabel: String? = null,
    horizontal: Boolean = false,
) {
    val colors = LocalRadarColors.current
    val shape = RoundedCornerShape(RadarRadius.cornerPanel)
    val accessibilitySummary = remember(title, buttons) {
        (listOf(title) + buttons).joinToString(". ")
    }

    Surface(
        modifier = modifier
            .widthIn(max = 290.dp)
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = accessibilitySummary },
        shape = shape,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.edgeOverMap),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(RadarSpace.inset),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(RadarSpace.tight),
            ) {
                Text(
                    text = title,
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    textAlign = TextAlign.Center,
                )
                if (!message.isNullOrBlank()) {
                    Text(
                        text = message,
                        style = RadarTypography.caption,
                        color = colors.textSecondary,
                        textAlign = TextAlign.Center,
                        maxLines = 3,
                    )
                }
                if (!preciseLabel.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                            .clip(RoundedCornerShape(RadarRadius.cornerInner))
                            .background(colors.scene.grass),
                    ) {
                        RadarUiIcon(
                            name = "locationFill",
                            tint = colors.accent,
                            size = 18.dp,
                            modifier = Modifier.align(Alignment.Center),
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(RadarSpace.tight)
                                .clip(RoundedCornerShape(RadarRadius.cornerSmall))
                                .background(colors.surface)
                                .padding(horizontal = RadarSpace.gap, vertical = RadarSpace.tight),
                        ) {
                            Text(
                                text = preciseLabel,
                                style = RadarTypography.captionSemibold,
                                color = colors.textPrimary,
                            )
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.stroke)

            if (horizontal) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min),
                ) {
                    buttons.forEachIndexed { index, label ->
                        if (index > 0) {
                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .fillMaxHeight()
                                    .background(colors.stroke),
                            )
                        }
                        SystemDialogMockButton(
                            label = label,
                            picked = index == pickedIndex,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxWidth()) {
                    buttons.forEachIndexed { index, label ->
                        if (index > 0) {
                            HorizontalDivider(thickness = 1.dp, color = colors.stroke)
                        }
                        SystemDialogMockButton(
                            label = label,
                            picked = index == pickedIndex,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SystemDialogMockButton(
    label: String,
    picked: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRadarColors.current
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = 40.dp)
            .background(if (picked) colors.accent.copy(alpha = 0.12f) else Color.Transparent)
            .padding(horizontal = RadarSpace.gap, vertical = RadarSpace.gap),
        horizontalArrangement = Arrangement.spacedBy(RadarSpace.gap, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = if (picked) {
                RadarTypography.bodyMedium.copy(fontWeight = FontWeight.Bold)
            } else {
                RadarTypography.body
            },
            color = colors.accent,
            textAlign = TextAlign.Center,
        )
        if (picked) {
            LeftPointerArrow(tint = colors.accent, size = 14.dp)
        }
    }
}

/** Векторная стрелка влево для подсветки нужной кнопки в `SystemDialogPicture` (без Unicode). */
@Composable
private fun LeftPointerArrow(
    tint: Color,
    size: Dp = 14.dp,
) {
    Canvas(modifier = Modifier.size(size)) {
        val s = this.size.minDimension / 24f
        val sw = (2.4f * s).coerceAtLeast(1.5.dp.toPx())
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawLine(
            color = tint,
            start = Offset(19f * s, 12f * s),
            end = Offset(6f * s, 12f * s),
            strokeWidth = sw,
            cap = StrokeCap.Round,
        )
        val head = Path().apply {
            moveTo(11f * s, 7f * s)
            lineTo(5.8f * s, 12f * s)
            lineTo(11f * s, 17f * s)
        }
        drawPath(path = head, color = tint, style = stroke)
    }
}

@Composable
private fun SettingsPathCard(
    reason: SettingsReason,
    words: SystemDialogWords,
    isUz: Boolean,
) {
    val colors = LocalRadarColors.current
    val lines = remember(reason, words) {
        when (reason) {
            SettingsReason.WHEN_IN_USE -> listOf(
                words.settingsApp,
                words.settingsPermissions,
                words.settingsAlways,
                "${words.settingsPrecise} — ${words.onWord}",
            )
            SettingsReason.DENIED -> listOf(
                words.settingsApp,
                "${words.settingsPermissions} → ${words.settingsAlways}",
                "${words.settingsPrecise} — ${words.onWord}",
            )
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(RadarSpace.gap),
    ) {
        RowGroup {
            lines.forEachIndexed { index, line ->
                if (index > 0) {
                    RowDivider(insetStart = RowMetrics.dividerLeading)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = RadarRadius.controlSize)
                        .padding(horizontal = RowMetrics.horizontal, vertical = RadarSpace.inset),
                    horizontalArrangement = Arrangement.spacedBy(RowMetrics.gap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(RowMetrics.badge)
                            .clip(CircleShape)
                            .background(colors.quietFill),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = (index + 1).toString(),
                            style = RadarTypography.bodyBoldNumeral,
                            color = colors.accent,
                        )
                    }
                    Text(
                        text = line,
                        style = RadarTypography.bodyMedium,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        Text(
            text = if (isUz) {
                "Ilova sahifasi Sozlamalarda darhol ochiladi, u yerdagi soʻzlar tizimniki"
            } else {
                "Страница приложения в Настройках открывается сразу, слова там системные"
            },
            style = RadarTypography.caption,
            color = colors.textSecondary,
        )
    }
}

@Composable
private fun PermissionSummaryCard(
    items: List<PermissionSummaryItem>,
    isUz: Boolean,
) {
    val colors = LocalRadarColors.current
    RowGroup {
        items.forEachIndexed { index, item ->
            if (index > 0) {
                RowDivider(insetStart = RowMetrics.dividerLeading)
            }
            val statusLabel = if (item.granted) {
                if (isUz) "Ruxsat berilgan" else "Разрешено"
            } else {
                if (isUz) "Ruxsat berilmagan" else "Не разрешено"
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = RadarRadius.controlSize)
                    .padding(horizontal = RowMetrics.horizontal, vertical = RadarSpace.inset)
                    .semantics(mergeDescendants = true) {
                        contentDescription = "${item.title}: $statusLabel"
                    },
                horizontalArrangement = Arrangement.spacedBy(RowMetrics.gap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconBadge(icon = item.icon, size = RowMetrics.badge, tone = item.tone)
                Text(
                    text = item.title,
                    style = RadarTypography.bodyMedium,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                if (item.granted) {
                    RadarUiIcon(
                        name = "checkCircle",
                        tint = colors.success,
                        size = 20.dp,
                    )
                } else {
                    MinusCircleIcon(
                        tint = colors.textTertiary,
                        size = 20.dp,
                    )
                }
            }
        }
    }
}

/** Векторная иконка `minus.circle` для невыданного разрешения в сводке (без Unicode). */
@Composable
private fun MinusCircleIcon(
    tint: Color,
    size: Dp = 20.dp,
) {
    Canvas(modifier = Modifier.size(size)) {
        val s = this.size.minDimension / 24f
        val sw = (2.0f * s).coerceAtLeast(1.4.dp.toPx())
        drawCircle(
            color = tint,
            radius = 8.6f * s,
            center = Offset(12f * s, 12f * s),
            style = Stroke(width = sw),
        )
        drawLine(
            color = tint,
            start = Offset(8f * s, 12f * s),
            end = Offset(16f * s, 12f * s),
            strokeWidth = sw,
            cap = StrokeCap.Round,
        )
    }
}
