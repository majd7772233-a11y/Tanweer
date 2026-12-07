package com.magd.tanweer.ui.screens

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.magd.tanweer.R
import com.magd.tanweer.data.network.DiagnosticAction
import com.magd.tanweer.data.network.DiagnosticActionType
import com.magd.tanweer.data.network.DiagnosticConfidence
import com.magd.tanweer.data.network.DiagnosticStage
import com.magd.tanweer.data.network.DnsProbeStatus
import com.magd.tanweer.data.network.HostProbeOutcome
import com.magd.tanweer.data.network.HttpsProbeStatus
import com.magd.tanweer.data.network.NetworkDiagnosticReport
import com.magd.tanweer.data.network.NetworkEnvironmentSnapshot
import com.magd.tanweer.data.network.NetworkFailureCategory
import com.magd.tanweer.data.network.NetworkTransportType
import com.magd.tanweer.data.network.ProbeTargetRole
import com.magd.tanweer.data.network.RecoveryReadyNotice
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.NetworkDiagnosticCard
import com.magd.tanweer.ui.theme.TanweerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AuthScreenStateRetentionTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `AuthScreen retains typed inputs in ViewModel and opens and closes Connection Help overlay safely`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val viewModel = TanweerViewModel(app)

        viewModel.updateAuthMode(AuthMode.REGISTER)
        viewModel.updateAuthFullName("سالم أحمد صالح")
        viewModel.updateAuthPhoneDigits("777123456")
        viewModel.updateAuthPassword("Tanweer#2026")
        viewModel.updateAuthGrade(11)
        viewModel.updateAuthSection("B")

        composeRule.setContent {
            TanweerTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    AuthScreen(viewModel = viewModel)
                }
            }
        }

        composeRule.onNodeWithTag("auth_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("register_fullname_input").performScrollTo().assertTextContains("سالم أحمد صالح")
        composeRule.onNodeWithTag("auth_footer_connection_help_btn").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("auth_footer_connection_help_btn").performClick()
        composeRule.onNodeWithTag("auth_connection_help_overlay").assertIsDisplayed()
        assertTrue(viewModel.authUiState.value.isConnectionHelpOpen)

        composeRule.onNodeWithTag("auth_connection_help_close_btn").performClick()
        assertFalse(viewModel.authUiState.value.isConnectionHelpOpen)

        // All typed inputs remain untouched after overlay toggle
        assertEquals("سالم أحمد صالح", viewModel.authUiState.value.fullName)
        assertEquals("777123456", viewModel.authUiState.value.rawPhoneDigits)
        assertEquals("Tanweer#2026", viewModel.authUiState.value.password)
    }

    @Test
    fun `NetworkDiagnosticCard shows Level 1 clarity, recovery banner, and expands Level 2 technical probes`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val report = NetworkDiagnosticReport(
            operationName = "auth_register",
            environment = NetworkEnvironmentSnapshot(
                isNetworkAvailable = true,
                hasInternetCapability = true,
                isValidated = true,
                transports = setOf(NetworkTransportType.WIFI)
            ),
            category = NetworkFailureCategory.ISP_OR_PATH_RESTRICTION,
            stage = DiagnosticStage.TCP_OR_PROXY,
            confidence = DiagnosticConfidence.CONFIRMED,
            hostProbes = listOf(
                HostProbeOutcome(
                    host = "tanweer.magd.workers.dev",
                    role = ProbeTargetRole.PRIMARY_API,
                    url = "https://tanweer.magd.workers.dev/api/v1/health",
                    dnsStatus = DnsProbeStatus.SUCCESS,
                    resolvedAddressCount = 2,
                    dnsLatencyMs = 18,
                    httpsStatus = HttpsProbeStatus.CONNECT_FAILED,
                    errorClassName = "ConnectException"
                ),
                HostProbeOutcome(
                    host = "tanweer-simulations.magd.workers.dev",
                    role = ProbeTargetRole.SECONDARY_INFRA,
                    url = "https://tanweer-simulations.magd.workers.dev/catalog.json",
                    dnsStatus = DnsProbeStatus.SUCCESS,
                    resolvedAddressCount = 2,
                    dnsLatencyMs = 20,
                    httpsStatus = HttpsProbeStatus.SUCCESS_2XX,
                    httpCode = 200,
                    httpsLatencyMs = 70
                ),
                HostProbeOutcome(
                    host = "api.github.com",
                    role = ProbeTargetRole.EXTERNAL_INDEPENDENT,
                    url = "https://api.github.com/",
                    dnsStatus = DnsProbeStatus.SUCCESS,
                    resolvedAddressCount = 1,
                    dnsLatencyMs = 22,
                    httpsStatus = HttpsProbeStatus.SUCCESS_2XX,
                    httpCode = 200,
                    httpsLatencyMs = 85
                )
            ),
            actions = listOf(
                DiagnosticAction(DiagnosticActionType.OPEN_NETWORK_SETTINGS, isPrimary = true),
                DiagnosticAction(DiagnosticActionType.RETEST_CONNECTION),
                DiagnosticAction(DiagnosticActionType.COPY_DIAGNOSTIC_REPORT)
            ),
            isHealthy = false,
            summaryTitleRes = R.string.conn_help_summary_isp_restriction,
            causeExplanationRes = R.string.conn_help_cause_isp_restriction,
            sanitizedReportText = "Category: ISP_OR_PATH_RESTRICTION"
        )
        val recoveryNotice = RecoveryReadyNotice(messageRes = R.string.conn_help_recovered_ready)
        var retried = false

        composeRule.setContent {
            TanweerTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        NetworkDiagnosticCard(
                            report = report,
                            environment = report.environment,
                            isRunning = false,
                            recoveryReadyNotice = recoveryNotice,
                            retrySafeNoticeRes = R.string.conn_help_retry_auth_safe_notice,
                            onRunCheck = {},
                            onRetryOperation = { retried = true }
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("diag_recovery_ready_banner").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("diag_retry_safe_notice").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("diag_level1_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("diag_level2_details").assertDoesNotExist()

        composeRule.onNodeWithTag("diag_toggle_tech_btn").performScrollTo().performClick()
        composeRule.onNodeWithTag("diag_level2_details").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("diag_tech_copy_report_btn").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("diag_recovery_retry_btn").performScrollTo().performClick()
        assertTrue(retried)
    }
}
