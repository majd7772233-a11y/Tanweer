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

    @Test
    fun `VPN comparison requires strict chronological causal sequence and rejects non-causal combinations`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var nowMs = 1_000_000L
        var vpnEnabled = true
        val monitor = NetworkHealthMonitor(
            context = context,
            snapshotOverride = {
                NetworkEnvironmentSnapshot(
                    isNetworkAvailable = true,
                    hasInternetCapability = true,
                    isValidated = true,
                    transports = if (vpnEnabled) {
                        setOf(NetworkTransportType.WIFI, NetworkTransportType.VPN)
                    } else {
                        setOf(NetworkTransportType.WIFI)
                    },
                    hasVpn = vpnEnabled
                )
            },
            clockMs = { nowMs }
        )

        // 1. Inverse order: API succeeds with VPN first, then direct path fails later -> NEVER claim VPN helped
        nowMs += 1_000L
        monitor.recordPrimaryApiOutcome(succeeded = true, wasNetworkError = false, snapshot = monitor.readCurrentSnapshot())
        nowMs += 1_000L
        vpnEnabled = false
        monitor.recordPrimaryApiOutcome(succeeded = false, wasNetworkError = true, snapshot = monitor.readCurrentSnapshot())
        assertFalse(monitor.currentVpnComparisonEvidence().vpnHelpedPrimaryApi)

        // 2. Direct failure followed by VPN turning ON, but NO primary API call succeeded on VPN -> false
        nowMs += 1_000L
        vpnEnabled = true
        monitor.readCurrentSnapshot()
        val onlyToggled = monitor.currentVpnComparisonEvidence()
        assertTrue(onlyToggled.failedWithoutVpn)
        assertTrue(onlyToggled.routeChangedToVpn)
        assertFalse(onlyToggled.succeededWithVpn)
        assertFalse(onlyToggled.vpnHelpedPrimaryApi)

        // 3. Direct path succeeds later -> clears prior VPN sequence cleanly
        nowMs += 1_000L
        vpnEnabled = false
        monitor.recordPrimaryApiOutcome(succeeded = true, wasNetworkError = false, snapshot = monitor.readCurrentSnapshot())
        val afterDirectSuccess = monitor.currentVpnComparisonEvidence()
        assertFalse(afterDirectSuccess.failedWithoutVpn)
        assertFalse(afterDirectSuccess.vpnHelpedPrimaryApi)

        // 4. Strict causal sequence: direct failure -> VPN activation -> primary API success on VPN -> true
        nowMs += 1_000L
        monitor.recordPrimaryApiOutcome(succeeded = false, wasNetworkError = true, snapshot = monitor.readCurrentSnapshot())
        nowMs += 1_000L
        vpnEnabled = true
        monitor.readCurrentSnapshot()
        nowMs += 1_000L
        monitor.recordPrimaryApiOutcome(succeeded = true, wasNetworkError = false, snapshot = monitor.readCurrentSnapshot())
        val causal = monitor.currentVpnComparisonEvidence()
        assertTrue(causal.failedWithoutVpn)
        assertTrue(causal.routeChangedToVpn)
        assertTrue(causal.succeededWithVpn)
        assertTrue(causal.vpnHelpedPrimaryApi)
    }

    @Test
    fun `NetworkRecoveryCenter persists registration Idempotency-Key across process restarts without plaintext secrets and honors 24h TTL`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val monitor = NetworkHealthMonitor(context) {
            NetworkEnvironmentSnapshot(isNetworkAvailable = true, hasInternetCapability = true, isValidated = true)
        }
        var nowMs = 5_000_000L
        val firstCenter = NetworkRecoveryCenter(
            context = context,
            monitor = monitor,
            diagnosticEngine = NetworkDiagnosticEngine(context, monitor),
            clockMs = { nowMs }
        )
        firstCenter.clearRegisterIdempotencyKey()

        val initialKey = firstCenter.getOrCreateRegisterIdempotencyKey(
            fullName = "أحمد محمد علي",
            phoneE164 = "+967777123456",
            password = "MySecretPassword!99",
            gradeId = 11,
            sectionId = "B"
        )
        assertTrue(firstCenter.hasActivePendingRegistration())

        // Verify SharedPreferences stores ZERO plaintext passwords or PII
        val rawPrefs = context.getSharedPreferences("tanweer_network_recovery_prefs", Context.MODE_PRIVATE).all
        val serializedPrefs = rawPrefs.entries.joinToString("\n") { "${it.key}=${it.value}" }
        assertFalse(serializedPrefs.contains("MySecretPassword!99"))
        assertFalse(serializedPrefs.contains("777123456"))
        assertFalse(serializedPrefs.contains("أحمد"))

        // Simulate app restart with a brand new NetworkRecoveryCenter instance reading disk
        val restartedCenter = NetworkRecoveryCenter(
            context = context,
            monitor = monitor,
            diagnosticEngine = NetworkDiagnosticEngine(context, monitor),
            clockMs = { nowMs + 60_000L }
        )
        val restoredKey = restartedCenter.getOrCreateRegisterIdempotencyKey(
            fullName = "  أحمد   محمد علي ",
            phoneE164 = "+967777123456",
            password = "MySecretPassword!99",
            gradeId = 11,
            sectionId = "b"
        )
        assertEquals(initialKey, restoredKey)

        // Advance past 24h TTL: expired key must be purged and regenerated
        val expiredCenter = NetworkRecoveryCenter(
            context = context,
            monitor = monitor,
            diagnosticEngine = NetworkDiagnosticEngine(context, monitor),
            clockMs = { nowMs + NetworkRecoveryCenter.PENDING_REGISTER_TTL_MS + 1_000L }
        )
        assertFalse(expiredCenter.hasActivePendingRegistration())
        val freshKeyAfterTtl = expiredCenter.getOrCreateRegisterIdempotencyKey(
            fullName = "أحمد محمد علي",
            phoneE164 = "+967777123456",
            password = "MySecretPassword!99",
            gradeId = 11,
            sectionId = "B"
        )
        assertNotEquals(initialKey, freshKeyAfterTtl)
    }
}
