package com.magd.tanweer.data.network

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 28, 34])
class NetworkHealthMonitorAndRecoveryTest {

    @Test
    fun `monitor starts stops and reads snapshot safely across API 23 28 and 34`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val monitor = NetworkHealthMonitor.getInstance(context)

        monitor.startForegroundMonitoring()
        val snapshot = monitor.readCurrentSnapshot()
        assertNotNull(snapshot)
        assertTrue(snapshot.changeGeneration >= 1L)
        monitor.stopForegroundMonitoring()
    }

    @Test
    fun `NetworkRecoveryCenter reuses Idempotency-Key for identical registration payload and regenerates on edit`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val monitor = NetworkHealthMonitor(context) {
            NetworkEnvironmentSnapshot(isNetworkAvailable = true, hasInternetCapability = true, isValidated = true)
        }
        val center = NetworkRecoveryCenter(context, monitor, NetworkDiagnosticEngine(context, monitor))
        center.clearRegisterIdempotencyKey()

        val key1 = center.getOrCreateRegisterIdempotencyKey(
            fullName = "أحمد محمد علي",
            phoneE164 = "+967777123456",
            password = "StrongPassword1!",
            gradeId = 11,
            sectionId = "B"
        )
        val key2 = center.getOrCreateRegisterIdempotencyKey(
            fullName = "  أحمد   محمد علي ",
            phoneE164 = "+967777123456",
            password = "StrongPassword1!",
            gradeId = 11,
            sectionId = "b"
        )
        val key3 = center.getOrCreateRegisterIdempotencyKey(
            fullName = "أحمد محمد علي",
            phoneE164 = "+967779999999",
            password = "StrongPassword1!",
            gradeId = 11,
            sectionId = "B"
        )

        assertEquals(key1, key2)
        assertNotEquals(key1, key3)

        center.clearRegisterIdempotencyKey()
        val keyAfterClear = center.getOrCreateRegisterIdempotencyKey(
            fullName = "أحمد محمد علي",
            phoneE164 = "+967779999999",
            password = "StrongPassword1!",
            gradeId = 11,
            sectionId = "B"
        )
        assertNotEquals(key3, keyAfterClear)
    }

    @Test
    fun `isSafeToAutoRetry allows idempotent operations and blocks non-idempotent mutations`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val monitor = NetworkHealthMonitor(context) {
            NetworkEnvironmentSnapshot(isNetworkAvailable = true, hasInternetCapability = true, isValidated = true)
        }
        val center = NetworkRecoveryCenter(context, monitor, NetworkDiagnosticEngine(context, monitor))
        center.clearRegisterIdempotencyKey()

        val retryableNetworkErr = ClassifiedError(
            category = NetworkFailureCategory.TIMEOUT,
            stage = DiagnosticStage.TCP_OR_PROXY,
            isRetryable = true,
            isNetworkOrTransportIssue = true
        )
        val businessAuthErr = ClassifiedError(
            category = NetworkFailureCategory.HTTP_401_UNAUTHORIZED,
            stage = DiagnosticStage.SERVER_APP,
            httpCode = 401,
            isRetryable = false,
            isNetworkOrTransportIssue = false
        )

        assertTrue(center.isSafeToAutoRetry(OperationSafety.SAFE_IDEMPOTENT_READ, retryableNetworkErr))
        assertTrue(center.isSafeToAutoRetry(OperationSafety.SAFE_AUTH_LOGIN, retryableNetworkErr))
        assertFalse(center.isSafeToAutoRetry(OperationSafety.SAFE_AUTH_LOGIN, businessAuthErr))
        assertFalse(center.isSafeToAutoRetry(OperationSafety.IDEMPOTENT_REGISTER, retryableNetworkErr))
        assertFalse(center.isSafeToAutoRetry(OperationSafety.NON_IDEMPOTENT_MUTATION, retryableNetworkErr))

        center.getOrCreateRegisterIdempotencyKey("أحمد محمد علي", "+967777123456", "Pass123!@", 11, "B")
        assertTrue(center.isSafeToAutoRetry(OperationSafety.IDEMPOTENT_REGISTER, retryableNetworkErr))
    }

    @Test
    fun `NetworkSettingsNavigator falls back gracefully when target activity is missing and returns Unavailable when nothing resolves`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val unavailable = NetworkSettingsNavigator.openVpnSettings(context)
        assertEquals(SettingsNavigationResult.Unavailable, unavailable)

        val shadowPm = Shadows.shadowOf(context.packageManager)
        val wirelessResolve = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = "com.android.settings"
                name = "com.android.settings.WirelessSettings"
            }
        }
        shadowPm.addResolveInfoForIntent(Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS), wirelessResolve)

        val fallback = NetworkSettingsNavigator.openVpnSettings(context)
        assertTrue(fallback is SettingsNavigationResult.OpenedFallback)
    }
}
