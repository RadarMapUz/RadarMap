package uz.radarmap.feature.onboarding

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingPermissionLogicTest {

    @Test
    fun bluetoothConnectStepIncludedOnlyOnApi31PlusWhenCarLinkEnabled() {
        val api31 = PermissionSnapshot(
            hasFineLocation = true,
            hasBackgroundLocation = true,
            hasNotifications = true,
            hasActivityRecognition = true,
            batteryExempt = true,
            sdkInt = Build.VERSION_CODES.S,
            usesMotion = true,
            hasBluetoothConnect = false,
            usesBluetoothCarLink = true,
        )
        assertTrue(OnboardingStep.BluetoothConnect in OnboardingPermissionLogic.applicableSteps(api31))
        assertEquals(
            OnboardingStep.BluetoothConnect,
            OnboardingPermissionLogic.currentStep(
                snapshot = api31,
                skipped = emptySet(),
                fineDenied = false,
                bgAsked = false,
                notificationsAsked = false,
                activityAsked = false,
                batteryAsked = false,
                bluetoothAsked = false,
            ),
        )

        val api30 = api31.copy(sdkInt = Build.VERSION_CODES.R)
        assertFalse(OnboardingStep.BluetoothConnect in OnboardingPermissionLogic.applicableSteps(api30))

        val manualMode = api31.copy(usesBluetoothCarLink = false)
        assertFalse(OnboardingStep.BluetoothConnect in OnboardingPermissionLogic.applicableSteps(manualMode))
    }

    @Test
    fun skippingOrDenyingBluetoothNeverBlocksOnboardingCompletion() {
        val snap = PermissionSnapshot(
            hasFineLocation = true,
            hasBackgroundLocation = true,
            hasNotifications = true,
            hasActivityRecognition = true,
            batteryExempt = true,
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            usesMotion = true,
            hasBluetoothConnect = false,
            usesBluetoothCarLink = true,
        )

        val afterSkip = OnboardingPermissionLogic.currentStep(
            snapshot = snap,
            skipped = setOf(OnboardingStep.BluetoothConnect),
            fineDenied = false,
            bgAsked = false,
            notificationsAsked = false,
            activityAsked = false,
            batteryAsked = false,
            bluetoothAsked = false,
        )
        assertEquals(OnboardingStep.Done, afterSkip)

        val afterAskDenied = OnboardingPermissionLogic.currentStep(
            snapshot = snap,
            skipped = emptySet(),
            fineDenied = false,
            bgAsked = false,
            notificationsAsked = false,
            activityAsked = false,
            batteryAsked = false,
            bluetoothAsked = true,
        )
        assertEquals(OnboardingStep.Done, afterAskDenied)

        val summary = OnboardingPermissionLogic.buildSummary(snap, isUz = false)
        assertTrue(summary.any { it.title == "Bluetooth" && !it.granted })
    }
}
