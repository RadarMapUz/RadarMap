package uz.radarmap.feature.onboarding

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/**
 * Помощник по обходу агрессивного убийства фоновых сервисов на OEM-прошивках,
 * популярных в Узбекистане (Xiaomi MIUI/HyperOS, Samsung OneUI, Honor/Huawei, Oppo/Realme, Vivo).
 */
object OemBatteryGuide {

    enum class Vendor { XIAOMI, SAMSUNG, HUAWEI_HONOR, OPPO_REALME, VIVO, GENERIC }

    fun detectVendor(): Vendor {
        val m = Build.MANUFACTURER.lowercase()
        return when {
            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") -> Vendor.XIAOMI
            m.contains("samsung") -> Vendor.SAMSUNG
            m.contains("huawei") || m.contains("honor") -> Vendor.HUAWEI_HONOR
            m.contains("oppo") || m.contains("realme") || m.contains("oneplus") -> Vendor.OPPO_REALME
            m.contains("vivo") || m.contains("iqoo") -> Vendor.VIVO
            else -> Vendor.GENERIC
        }
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    /**
     * Открывает системный экран настроек оптимизации батареи (Play-compliant:
     * через `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`), с безопасным откатом
     * к экрану сведений о приложении.
     */
    fun openBatterySettings(context: Context): Boolean {
        val batteryIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { context.startActivity(batteryIntent) }.isSuccess) return true
        return openAppDetailsSettings(context)
    }

    fun openAppDetailsSettings(context: Context): Boolean {
        val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(fallback) }.isSuccess
    }

    /**
     * Пробует напрямую запустить экран автозапуска/батареи производителя (без предварительной
     * фильтрации через `resolveActivity`, которая на Android 11–16 часто возвращает `null` из-за
     * package visibility), затем откатывается к `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`
     * и `ACTION_APPLICATION_DETAILS_SETTINGS`.
     */
    fun openVendorAutostartOrAppSettings(context: Context): Boolean {
        val candidates = when (detectVendor()) {
            Vendor.XIAOMI -> listOf(
                ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
                ComponentName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"),
            )
            Vendor.SAMSUNG -> listOf(
                ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
                ComponentName("com.samsung.android.sm", "com.samsung.android.sm.ui.battery.BatteryActivity"),
            )
            Vendor.HUAWEI_HONOR -> listOf(
                ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            )
            Vendor.OPPO_REALME -> listOf(
                ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
                ComponentName("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"),
            )
            Vendor.VIVO -> listOf(
                ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
                ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            )
            Vendor.GENERIC -> emptyList()
        }

        for (cn in candidates) {
            val intent = Intent().setComponent(cn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(intent) }.isSuccess) return true
        }
        return openBatterySettings(context)
    }

    fun vendorHint(uz: Boolean): String = when (detectVendor()) {
        Vendor.XIAOMI -> if (uz) {
            "Xiaomi/Redmi/POCO: «Avtoishga tushirish»ni yoqing va batareya rejimini «Cheklovlarsiz» qiling."
        } else {
            "Xiaomi/Redmi/POCO: включите «Автозапуск» и выберите «Без ограничений» в контроле активности."
        }
        Vendor.SAMSUNG -> if (uz) {
            "Samsung: RadarMap’ni «Cheklanmagan» batareya rejimiga qo‘ying, uyqu rejimidan chiqaring."
        } else {
            "Samsung: выберите «Не ограничено» в разделе Батарея и исключите RadarMap из спящих приложений."
        }
        Vendor.HUAWEI_HONOR -> if (uz) {
            "Honor/Huawei: «Ilovalarni ishga tushirish»da qo‘lda boshqarish va fonda ishlashga ruxsat bering."
        } else {
            "Honor/Huawei: в «Запуске приложений» переключите на ручное управление и разрешите фоновую работу."
        }
        Vendor.OPPO_REALME, Vendor.VIVO -> if (uz) {
            "Orqa fonda ishlash va avtoishga tushirishga ruxsat bering, shunda kameralar ekran o‘chiq bo‘lganda ham ogohlantiradi."
        } else {
            "Разрешите автозапуск и работу в фоне, чтобы предупреждения о камерах работали при выключенном экране."
        }
        Vendor.GENERIC -> if (uz) {
            "Batareya tejamkorligidan istisno qiling — shunda fondagi GPS va kamera signallari uzilmaydi."
        } else {
            "Исключите RadarMap из оптимизации батареи, чтобы GPS и оповещения о камерах не прерывались в фоне."
        }
    }
}
