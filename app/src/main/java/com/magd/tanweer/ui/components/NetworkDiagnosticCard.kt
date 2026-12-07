package com.magd.tanweer.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.magd.tanweer.R
import com.magd.tanweer.data.network.DiagnosticAction
import com.magd.tanweer.data.network.DiagnosticActionType
import com.magd.tanweer.data.network.DiagnosticConfidence
import com.magd.tanweer.data.network.DiagnosticStage
import com.magd.tanweer.data.network.DnsProbeStatus
import com.magd.tanweer.data.network.HostProbeOutcome
import com.magd.tanweer.data.network.HttpsProbeStatus
import com.magd.tanweer.data.network.NetworkDiagnosticEngine
import com.magd.tanweer.data.network.NetworkDiagnosticReport
import com.magd.tanweer.data.network.NetworkEnvironmentSnapshot
import com.magd.tanweer.data.network.NetworkSettingsNavigator
import com.magd.tanweer.data.network.ProbeTargetRole
import com.magd.tanweer.data.network.RecoveryReadyNotice
import com.magd.tanweer.data.network.SettingsNavigationResult
import com.magd.tanweer.ui.theme.AmberGlow
import com.magd.tanweer.ui.theme.CyanAccent
import com.magd.tanweer.ui.theme.CyanGlow
import com.magd.tanweer.ui.theme.EmeraldGreen
import com.magd.tanweer.ui.theme.GlassBorder
import com.magd.tanweer.ui.theme.GlassBorderSubtle
import com.magd.tanweer.ui.theme.GlassSurface
import com.magd.tanweer.ui.theme.GlassSurfaceLight
import com.magd.tanweer.ui.theme.MidnightSurface
import com.magd.tanweer.ui.theme.RubyRed
import com.magd.tanweer.ui.theme.TextMuted
import com.magd.tanweer.ui.theme.TextOnAccent
import com.magd.tanweer.ui.theme.TextPrimary
import com.magd.tanweer.ui.theme.TextSecondary
import com.magd.tanweer.ui.theme.WarmAmber
import com.magd.tanweer.ui.theme.tanweerLineHeight
import com.magd.tanweer.ui.theme.tanweerTextSize

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NetworkDiagnosticCard(
    report: NetworkDiagnosticReport?,
    environment: NetworkEnvironmentSnapshot,
    isRunning: Boolean,
    recoveryReadyNotice: RecoveryReadyNotice?,
    onRunCheck: () -> Unit,
    modifier: Modifier = Modifier,
    retrySafeNoticeRes: Int? = null,
    onRetryOperation: (() -> Unit)? = null,
    onDismissRecoveryNotice: (() -> Unit)? = null
) {
    val context = LocalContext.current
    var showTechnical by rememberSaveable { mutableStateOf(false) }

    val statusColor = when {
        isRunning -> CyanAccent
        report == null -> CyanAccent
        report.isHealthy -> EmeraldGreen
        report.classifiedError?.isNetworkOrTransportIssue == false -> WarmAmber
        else -> RubyRed
    }

    val statusIcon = when {
        isRunning -> Icons.Default.NetworkCheck
        report?.isHealthy == true -> Icons.Default.CheckCircle
        else -> Icons.Default.Warning
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Recovery-Ready Green Banner
        AnimatedVisibility(
            visible = recoveryReadyNotice != null,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            if (recoveryReadyNotice != null) {
                GlassCard(
                    backgroundColor = EmeraldGreen.copy(alpha = 0.14f),
                    borderColor = EmeraldGreen.copy(alpha = 0.7f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("diag_recovery_ready_banner")
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = stringResource(R.string.conn_help_recovered_ready),
                                tint = EmeraldGreen,
                                modifier = Modifier.size(22.dp)
                            )
                            Text(
                                text = stringResource(recoveryReadyNotice.messageRes),
                                color = TextPrimary,
                                fontSize = tanweerTextSize(13f),
                                lineHeight = tanweerLineHeight(19f),
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (onRetryOperation != null) {
                                GlassButton(
                                    text = stringResource(R.string.conn_help_action_retry),
                                    icon = Icons.Default.Refresh,
                                    color = EmeraldGreen,
                                    textColor = TextOnAccent,
                                    onClick = onRetryOperation,
                                    testTag = "diag_recovery_retry_btn",
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (onDismissRecoveryNotice != null) {
                                GlassOutlinedButton(
                                    text = stringResource(R.string.conn_help_close),
                                    onClick = onDismissRecoveryNotice,
                                    borderColor = EmeraldGreen.copy(alpha = 0.5f),
                                    textColor = EmeraldGreen,
                                    testTag = "diag_recovery_dismiss_btn"
                                )
                            }
                        }
                    }
                }
            }
        }

        // Safe Registration Reassurance Pill (when retrying registration)
        if (retrySafeNoticeRes != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(CyanGlow.copy(alpha = 0.25f))
                    .border(1.dp, CyanAccent.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .testTag("diag_retry_safe_notice"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = CyanAccent,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = stringResource(retrySafeNoticeRes),
                    color = TextPrimary,
                    fontSize = tanweerTextSize(12f),
                    lineHeight = tanweerLineHeight(17f)
                )
            }
        }

        // Level 1 Card: Clear Summary + Cause + Safe Actions
        GlassCard(
            backgroundColor = GlassSurface,
            borderColor = statusColor.copy(alpha = 0.55f),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("diag_level1_card")
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isRunning) {
                        CircularProgressIndicator(
                            color = CyanAccent,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(22.dp)
                        )
                    } else {
                        Icon(
                            imageVector = statusIcon,
                            contentDescription = null,
                            tint = statusColor,
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when {
                                isRunning -> stringResource(R.string.conn_help_running_check)
                                report != null -> stringResource(report.summaryTitleRes)
                                else -> stringResource(R.string.conn_help_title)
                            },
                            color = if (isRunning) CyanAccent else statusColor,
                            fontSize = tanweerTextSize(15f),
                            fontWeight = FontWeight.Bold,
                            lineHeight = tanweerLineHeight(21f)
                        )
                    }

                    val httpCode = report?.classifiedError?.httpCode
                    if (!isRunning && httpCode != null) {
                        GlassPill(
                            text = stringResource(R.string.conn_help_http_badge, httpCode),
                            color = statusColor,
                            bgColor = statusColor.copy(alpha = 0.14f)
                        )
                    }
                }

                Text(
                    text = when {
                        isRunning -> stringResource(R.string.conn_help_subtitle)
                        report != null -> stringResource(report.causeExplanationRes)
                        else -> stringResource(R.string.conn_help_subtitle)
                    },
                    color = TextPrimary,
                    fontSize = tanweerTextSize(13f),
                    lineHeight = tanweerLineHeight(19f)
                )

                val serverMessage = report?.classifiedError?.serverMessage
                if (!isRunning && !serverMessage.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MidnightSurface)
                            .border(1.dp, GlassBorderSubtle, RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = serverMessage,
                            color = TextSecondary,
                            fontSize = tanweerTextSize(12f),
                            lineHeight = tanweerLineHeight(17f)
                        )
                    }
                }

                // Live Network Environment Summary Pills
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.conn_help_network_env_label),
                        color = TextMuted,
                        fontSize = tanweerTextSize(11f),
                        fontWeight = FontWeight.Bold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val env = report?.environment ?: environment
                        GlassPill(
                            text = env.transportLabel(context),
                            color = if (env.isNetworkAvailable) CyanAccent else RubyRed,
                            bgColor = if (env.isNetworkAvailable) CyanGlow else RubyRed.copy(alpha = 0.14f)
                        )
                        if (env.isNetworkAvailable) {
                            GlassPill(
                                text = stringResource(
                                    if (env.isValidated) R.string.conn_help_validated_yes
                                    else R.string.conn_help_validated_no
                                ),
                                color = if (env.isValidated) EmeraldGreen else WarmAmber,
                                bgColor = if (env.isValidated) EmeraldGreen.copy(alpha = 0.14f) else AmberGlow
                            )
                        }
                        if (env.hasVpn) {
                            GlassPill(
                                text = stringResource(R.string.conn_help_vpn_active),
                                color = CyanAccent,
                                bgColor = CyanGlow
                            )
                        }
                        if (env.isPrivateDnsActive == true) {
                            GlassPill(
                                text = stringResource(R.string.conn_help_private_dns_on),
                                color = WarmAmber,
                                bgColor = AmberGlow
                            )
                        }
                        if (env.hasProxy) {
                            GlassPill(
                                text = stringResource(R.string.conn_help_proxy_active),
                                color = WarmAmber,
                                bgColor = AmberGlow
                            )
                        }
                    }
                }

                HorizontalDivider(color = GlassBorderSubtle)

                // Prioritized Safe Actions
                val actions = resolveDisplayActions(report, onRetryOperation)
                val primaryAction = actions.firstOrNull { it.isPrimary } ?: actions.firstOrNull()
                val secondaryActions = actions.filterNot { it == primaryAction }

                if (primaryAction != null) {
                    DiagnosticActionButton(
                        action = primaryAction,
                        isPrimary = true,
                        isRunning = isRunning,
                        report = report,
                        onRunCheck = onRunCheck,
                        onRetryOperation = onRetryOperation,
                        onCopyReport = { copyReportToClipboard(context, report) },
                        onOpenSettings = { handleSettingsAction(context, primaryAction.type) },
                        testTag = "diag_primary_action_btn",
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (secondaryActions.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        secondaryActions.forEach { action ->
                            val tag = when (action.type) {
                                DiagnosticActionType.RETRY_OPERATION -> "diag_retry_btn"
                                DiagnosticActionType.RETEST_CONNECTION -> "diag_retest_btn"
                                DiagnosticActionType.COPY_DIAGNOSTIC_REPORT -> "diag_copy_report_btn"
                                else -> "diag_action_${action.type.name.lowercase()}"
                            }
                            DiagnosticActionButton(
                                action = action,
                                isPrimary = false,
                                isRunning = isRunning,
                                report = report,
                                onRunCheck = onRunCheck,
                                onRetryOperation = onRetryOperation,
                                onCopyReport = { copyReportToClipboard(context, report) },
                                onOpenSettings = { handleSettingsAction(context, action.type) },
                                testTag = tag,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }

        // Level 2 Expandable Technical Details
        GlassCard(
            backgroundColor = MidnightSurface,
            borderColor = GlassBorder,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { showTechnical = !showTechnical }
                        .padding(horizontal = 4.dp, vertical = 8.dp)
                        .testTag("diag_toggle_tech_btn"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Dns,
                            contentDescription = null,
                            tint = CyanAccent,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(
                                if (showTechnical) R.string.conn_help_hide_technical
                                else R.string.conn_help_show_technical
                            ),
                            color = CyanAccent,
                            fontSize = tanweerTextSize(13f),
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Icon(
                        imageVector = if (showTechnical) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = stringResource(
                            if (showTechnical) R.string.conn_help_hide_technical
                            else R.string.conn_help_show_technical
                        ),
                        tint = CyanAccent
                    )
                }

                AnimatedVisibility(
                    visible = showTechnical,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("diag_level2_details")
                    ) {
                        HorizontalDivider(color = GlassBorderSubtle)

                        if (report != null) {
                            TechnicalKeyValueRow(
                                label = stringResource(R.string.conn_help_tech_stage),
                                value = formatStageLabel(report.stage)
                            )
                            TechnicalKeyValueRow(
                                label = stringResource(R.string.conn_help_tech_confidence),
                                value = formatConfidenceLabel(report.confidence)
                            )
                            val exName = report.classifiedError?.exceptionClassName
                            if (!exName.isNullOrBlank()) {
                                TechnicalKeyValueRow(
                                    label = stringResource(R.string.conn_help_tech_exception),
                                    value = exName
                                )
                            }
                            val safePrivateDns = NetworkDiagnosticEngine.summarizePrivateDnsHost(report.environment.privateDnsServerName)
                            if (safePrivateDns != null) {
                                TechnicalKeyValueRow(
                                    label = stringResource(R.string.conn_help_tech_private_dns),
                                    value = if (safePrivateDns == NetworkDiagnosticEngine.REDACTED_CUSTOM_PRIVATE_DNS) {
                                        stringResource(R.string.conn_help_custom_private_dns)
                                    } else {
                                        safePrivateDns
                                    }
                                )
                            }
                            if (report.environment.hasProxy) {
                                val safeProxy = NetworkDiagnosticEngine.summarizeProxySafely(report.environment.proxySummary)
                                val port = safeProxy?.substringAfter(':', "")?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
                                TechnicalKeyValueRow(
                                    label = stringResource(R.string.conn_help_tech_proxy),
                                    value = if (port != null) {
                                        stringResource(R.string.conn_help_configured_proxy_port, port)
                                    } else {
                                        stringResource(R.string.conn_help_configured_proxy)
                                    }
                                )
                            }
                            if (report.vpnComparison?.vpnHelpedPrimaryApi == true) {
                                Text(
                                    text = stringResource(R.string.conn_help_cause_isp_restriction_vpn_helped),
                                    color = EmeraldGreen,
                                    fontSize = tanweerTextSize(12f),
                                    lineHeight = tanweerLineHeight(17f)
                                )
                            }

                            Text(
                                text = stringResource(R.string.conn_help_tech_probes_title),
                                color = TextPrimary,
                                fontSize = tanweerTextSize(13f),
                                fontWeight = FontWeight.Bold
                            )

                            if (report.hostProbes.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.conn_help_tech_no_probes),
                                    color = TextSecondary,
                                    fontSize = tanweerTextSize(12f),
                                    lineHeight = tanweerLineHeight(17f)
                                )
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    report.hostProbes.forEach { probe ->
                                        HostProbeRow(probe = probe)
                                    }
                                }
                            }
                        } else {
                            Text(
                                text = stringResource(R.string.conn_help_tech_no_probes),
                                color = TextSecondary,
                                fontSize = tanweerTextSize(12f)
                            )
                        }

                        // Privacy guarantee note + Copy button inside Level 2
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(GlassSurfaceLight)
                                .border(BorderStroke(1.dp, GlassBorderSubtle), RoundedCornerShape(10.dp))
                                .padding(10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.conn_help_privacy_guarantee),
                                color = TextSecondary,
                                fontSize = tanweerTextSize(11f),
                                lineHeight = tanweerLineHeight(16f)
                            )
                        }

                        if (report != null && report.sanitizedReportText.isNotBlank()) {
                            GlassOutlinedButton(
                                text = stringResource(R.string.conn_help_action_copy_report),
                                icon = Icons.Default.ContentCopy,
                                borderColor = CyanAccent.copy(alpha = 0.6f),
                                textColor = CyanAccent,
                                onClick = { copyReportToClipboard(context, report) },
                                testTag = "diag_tech_copy_report_btn",
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticActionButton(
    action: DiagnosticAction,
    isPrimary: Boolean,
    isRunning: Boolean,
    report: NetworkDiagnosticReport?,
    onRunCheck: () -> Unit,
    onRetryOperation: (() -> Unit)?,
    onCopyReport: () -> Unit,
    onOpenSettings: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier
) {
    val label = stringResource(actionLabelRes(action.type))
    val icon = actionIcon(action.type)
    val enabled = when (action.type) {
        DiagnosticActionType.RETEST_CONNECTION -> !isRunning
        DiagnosticActionType.RETRY_OPERATION -> !isRunning && onRetryOperation != null
        DiagnosticActionType.COPY_DIAGNOSTIC_REPORT -> report != null && report.sanitizedReportText.isNotBlank()
        else -> true
    }
    val onClick: () -> Unit = {
        when (action.type) {
            DiagnosticActionType.RETRY_OPERATION -> onRetryOperation?.invoke() ?: onRunCheck()
            DiagnosticActionType.RETEST_CONNECTION -> onRunCheck()
            DiagnosticActionType.COPY_DIAGNOSTIC_REPORT -> onCopyReport()
            else -> onOpenSettings()
        }
    }

    if (isPrimary) {
        GlassButton(
            text = label,
            icon = icon,
            enabled = enabled,
            color = if (action.type == DiagnosticActionType.RETRY_OPERATION) EmeraldGreen else CyanAccent,
            textColor = TextOnAccent,
            onClick = onClick,
            testTag = testTag,
            modifier = modifier
        )
    } else {
        GlassOutlinedButton(
            text = label,
            icon = icon,
            enabled = enabled,
            borderColor = GlassBorder,
            textColor = TextPrimary,
            onClick = onClick,
            testTag = testTag,
            modifier = modifier
        )
    }
}

@Composable
private fun TechnicalKeyValueRow(
    label: String,
    value: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = TextMuted,
            fontSize = tanweerTextSize(12f)
        )
        Text(
            text = value,
            color = TextPrimary,
            fontSize = tanweerTextSize(12f),
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun HostProbeRow(probe: HostProbeOutcome) {
    val roleLabel = when (probe.role) {
        ProbeTargetRole.PRIMARY_API -> stringResource(R.string.conn_help_probe_role_primary)
        ProbeTargetRole.SECONDARY_INFRA -> stringResource(R.string.conn_help_probe_role_secondary)
        ProbeTargetRole.EXTERNAL_INDEPENDENT -> stringResource(R.string.conn_help_probe_role_external)
    }
    val dnsOk = probe.isDnsOk
    val httpOk = probe.httpsStatus == HttpsProbeStatus.SUCCESS_2XX ||
        probe.httpsStatus == HttpsProbeStatus.AUTH_REQUIRED_401
    val probeColor = when {
        httpOk -> EmeraldGreen
        probe.isHttpStageReached -> WarmAmber
        else -> RubyRed
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(GlassSurfaceLight)
            .border(1.dp, probeColor.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = roleLabel,
                color = TextPrimary,
                fontSize = tanweerTextSize(12f),
                fontWeight = FontWeight.Bold
            )
            Text(
                text = probe.host,
                color = TextMuted,
                fontSize = tanweerTextSize(11f)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            val dnsStatusLabel = when (probe.dnsStatus) {
                DnsProbeStatus.SUCCESS -> stringResource(R.string.conn_help_dns_ok)
                DnsProbeStatus.FAILED_UNKNOWN_HOST -> stringResource(R.string.conn_help_dns_unknown_host)
                DnsProbeStatus.TIMEOUT -> stringResource(R.string.conn_help_status_timeout)
                DnsProbeStatus.UNAVAILABLE -> stringResource(R.string.conn_help_status_unavailable)
                DnsProbeStatus.SKIPPED -> stringResource(R.string.conn_help_status_skipped)
            }
            val dnsLatencySuffix = probe.dnsLatencyMs?.let { " " + stringResource(R.string.conn_help_latency_ms, it) }.orEmpty()
            val dnsSummary = stringResource(R.string.conn_help_probe_dns_line, dnsStatusLabel) + dnsLatencySuffix

            val httpsStatusLabel = when (probe.httpsStatus) {
                HttpsProbeStatus.SUCCESS_2XX -> stringResource(R.string.conn_help_https_http_code, (probe.httpCode ?: 200).toString())
                HttpsProbeStatus.AUTH_REQUIRED_401 -> stringResource(R.string.conn_help_https_http_code, "401")
                HttpsProbeStatus.HTTP_ERROR -> stringResource(R.string.conn_help_https_http_code, probe.httpCode?.toString() ?: "-")
                HttpsProbeStatus.TLS_ERROR -> stringResource(R.string.conn_help_https_tls_error)
                HttpsProbeStatus.TIMEOUT -> stringResource(R.string.conn_help_status_timeout)
                HttpsProbeStatus.CONNECT_FAILED -> stringResource(R.string.conn_help_https_connect_failed)
                HttpsProbeStatus.IO_FAILED -> stringResource(R.string.conn_help_https_io_failed)
                HttpsProbeStatus.SKIPPED -> stringResource(R.string.conn_help_status_skipped)
            }
            val httpsLatencySuffix = probe.httpsLatencyMs?.let { " " + stringResource(R.string.conn_help_latency_ms, it) }.orEmpty()
            val httpsSummary = stringResource(R.string.conn_help_probe_https_line, httpsStatusLabel) + httpsLatencySuffix
            Text(
                text = dnsSummary,
                color = if (dnsOk) EmeraldGreen else RubyRed,
                fontSize = tanweerTextSize(11f),
                fontWeight = FontWeight.Medium
            )
            Text(
                text = httpsSummary,
                color = probeColor,
                fontSize = tanweerTextSize(11f),
                fontWeight = FontWeight.Medium
            )
        }
        if (!probe.errorClassName.isNullOrBlank()) {
            Text(
                text = probe.errorClassName,
                color = TextSecondary,
                fontSize = tanweerTextSize(10f)
            )
        }
    }
}

private fun resolveDisplayActions(
    report: NetworkDiagnosticReport?,
    onRetryOperation: (() -> Unit)?
): List<DiagnosticAction> {
    if (report == null) {
        return buildList {
            add(DiagnosticAction(DiagnosticActionType.RETEST_CONNECTION, isPrimary = true))
            if (onRetryOperation != null) {
                add(DiagnosticAction(DiagnosticActionType.RETRY_OPERATION))
            }
        }
    }
    return report.actions
        .filterNot { it.type == DiagnosticActionType.RETRY_OPERATION && onRetryOperation == null }
        .ifEmpty {
            listOf(DiagnosticAction(DiagnosticActionType.RETEST_CONNECTION, isPrimary = true))
        }
}

private fun actionLabelRes(type: DiagnosticActionType): Int = when (type) {
    DiagnosticActionType.RETRY_OPERATION -> R.string.conn_help_action_retry
    DiagnosticActionType.RETEST_CONNECTION -> R.string.conn_help_action_retest
    DiagnosticActionType.OPEN_CAPTIVE_PORTAL_SIGN_IN -> R.string.conn_help_action_captive_portal
    DiagnosticActionType.OPEN_WIFI_SETTINGS -> R.string.conn_help_action_wifi
    DiagnosticActionType.OPEN_NETWORK_SETTINGS -> R.string.conn_help_action_network
    DiagnosticActionType.OPEN_VPN_SETTINGS -> R.string.conn_help_action_vpn
    DiagnosticActionType.OPEN_PRIVATE_DNS_SETTINGS -> R.string.conn_help_action_private_dns
    DiagnosticActionType.COPY_DIAGNOSTIC_REPORT -> R.string.conn_help_action_copy_report
}

private fun actionIcon(type: DiagnosticActionType): ImageVector = when (type) {
    DiagnosticActionType.RETRY_OPERATION,
    DiagnosticActionType.RETEST_CONNECTION -> Icons.Default.Refresh
    DiagnosticActionType.OPEN_CAPTIVE_PORTAL_SIGN_IN,
    DiagnosticActionType.OPEN_WIFI_SETTINGS -> Icons.Default.Wifi
    DiagnosticActionType.OPEN_NETWORK_SETTINGS -> Icons.Default.Settings
    DiagnosticActionType.OPEN_VPN_SETTINGS -> Icons.Default.VpnLock
    DiagnosticActionType.OPEN_PRIVATE_DNS_SETTINGS -> Icons.Default.Dns
    DiagnosticActionType.COPY_DIAGNOSTIC_REPORT -> Icons.Default.ContentCopy
}

@Composable
private fun formatStageLabel(stage: DiagnosticStage): String = when (stage) {
    DiagnosticStage.LOCAL_NETWORK -> stringResource(R.string.conn_help_stage_local_network)
    DiagnosticStage.CAPTIVE_PORTAL -> stringResource(R.string.conn_help_stage_captive_portal)
    DiagnosticStage.DNS_RESOLUTION -> stringResource(R.string.conn_help_stage_dns_resolution)
    DiagnosticStage.TCP_OR_PROXY -> stringResource(R.string.conn_help_stage_tcp_or_proxy)
    DiagnosticStage.TLS_HANDSHAKE -> stringResource(R.string.conn_help_stage_tls_handshake)
    DiagnosticStage.HTTP_RESPONSE -> stringResource(R.string.conn_help_stage_http_response)
    DiagnosticStage.SERVER_APP -> stringResource(R.string.conn_help_stage_server_app)
    DiagnosticStage.NONE -> stringResource(R.string.conn_help_stage_none)
}

@Composable
private fun formatConfidenceLabel(confidence: DiagnosticConfidence): String = when (confidence) {
    DiagnosticConfidence.CONFIRMED -> stringResource(R.string.conn_help_confidence_confirmed)
    DiagnosticConfidence.HIGH -> stringResource(R.string.conn_help_confidence_high)
    DiagnosticConfidence.MEDIUM -> stringResource(R.string.conn_help_confidence_medium)
    DiagnosticConfidence.LOW -> stringResource(R.string.conn_help_confidence_low)
}

private fun copyReportToClipboard(
    context: Context,
    report: NetworkDiagnosticReport?
) {
    val text = report?.sanitizedReportText.orEmpty()
    if (text.isBlank()) {
        Toast.makeText(context, context.getString(R.string.conn_help_report_copy_failed), Toast.LENGTH_SHORT).show()
        return
    }
    try {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard == null) {
            Toast.makeText(context, context.getString(R.string.conn_help_report_copy_failed), Toast.LENGTH_SHORT).show()
            return
        }
        clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.conn_help_clipboard_label), text))
        Toast.makeText(context, context.getString(R.string.conn_help_report_copied), Toast.LENGTH_SHORT).show()
    } catch (_: Exception) {
        Toast.makeText(context, context.getString(R.string.conn_help_report_copy_failed), Toast.LENGTH_SHORT).show()
    }
}

private fun handleSettingsAction(
    context: Context,
    actionType: DiagnosticActionType
) {
    when (NetworkSettingsNavigator.openForAction(context, actionType)) {
        SettingsNavigationResult.OpenedDirect -> Unit
        is SettingsNavigationResult.OpenedFallback -> {
            Toast.makeText(context, context.getString(R.string.conn_help_settings_fallback), Toast.LENGTH_SHORT).show()
        }
        SettingsNavigationResult.Unavailable -> {
            Toast.makeText(context, context.getString(R.string.conn_help_settings_unavailable), Toast.LENGTH_SHORT).show()
        }
    }
}
