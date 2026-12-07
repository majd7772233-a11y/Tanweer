package com.magd.tanweer.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.R
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.GlassCard
import com.magd.tanweer.ui.components.NetworkDiagnosticCard
import com.magd.tanweer.ui.theme.CyanAccent
import com.magd.tanweer.ui.theme.CyanGlow
import com.magd.tanweer.ui.theme.GlassBorder
import com.magd.tanweer.ui.theme.GlassSurface
import com.magd.tanweer.ui.theme.MidnightBackground
import com.magd.tanweer.ui.theme.TextPrimary
import com.magd.tanweer.ui.theme.TextSecondary
import com.magd.tanweer.ui.theme.tanweerLineHeight
import com.magd.tanweer.ui.theme.tanweerTextSize

@Composable
fun ConnectionHelpScreen(
    viewModel: TanweerViewModel,
    modifier: Modifier = Modifier
) {
    val environment by viewModel.networkEnvironment.collectAsStateWithLifecycle()
    val report by viewModel.latestDiagnosticReport.collectAsStateWithLifecycle()
    val isRunning by viewModel.isRunningDiagnostic.collectAsStateWithLifecycle()
    val recoveryReadyNotice by viewModel.recoveryReadyNotice.collectAsStateWithLifecycle()
    val canRetryOperation by viewModel.canRetryConnectionOperation.collectAsStateWithLifecycle()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .testTag("connection_help_screen")
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter)
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 10.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                ConnectionHelpHeroCard()
            }
            item {
                NetworkDiagnosticCard(
                    report = report,
                    environment = environment,
                    isRunning = isRunning,
                    recoveryReadyNotice = recoveryReadyNotice,
                    onRunCheck = {
                        viewModel.runConnectionDiagnosis(
                            operationName = "connection_help_manual",
                            includeRetryOperationAction = canRetryOperation
                        )
                    },
                    onRetryOperation = if (canRetryOperation) {
                        { viewModel.retryConnectionOperation() }
                    } else {
                        null
                    },
                    onDismissRecoveryNotice = { viewModel.dismissRecoveryReadyNotice() }
                )
            }
        }
    }
}

@Composable
fun ConnectionHelpOverlay(
    viewModel: TanweerViewModel,
    retrySafeNoticeRes: Int?,
    onRetryAuthOperation: (() -> Unit)?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val environment by viewModel.networkEnvironment.collectAsStateWithLifecycle()
    val report by viewModel.latestDiagnosticReport.collectAsStateWithLifecycle()
    val isRunning by viewModel.isRunningDiagnostic.collectAsStateWithLifecycle()
    val recoveryReadyNotice by viewModel.recoveryReadyNotice.collectAsStateWithLifecycle()

    BackHandler {
        onDismiss()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MidnightBackground.copy(alpha = 0.96f))
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("auth_connection_help_overlay")
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter)
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(CyanGlow)
                                .border(1.dp, CyanAccent.copy(alpha = 0.4f), RoundedCornerShape(12.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.NetworkCheck,
                                contentDescription = null,
                                tint = CyanAccent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Text(
                            text = stringResource(R.string.conn_help_title),
                            color = TextPrimary,
                            fontSize = tanweerTextSize(18f),
                            fontWeight = FontWeight.Bold
                        )
                    }

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(CircleShape)
                            .background(GlassSurface)
                            .border(1.dp, GlassBorder, CircleShape)
                            .testTag("auth_connection_help_close_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.conn_help_close),
                            tint = TextPrimary
                        )
                    }
                }
            }

            item {
                ConnectionHelpHeroCard()
            }

            item {
                NetworkDiagnosticCard(
                    report = report,
                    environment = environment,
                    isRunning = isRunning,
                    recoveryReadyNotice = recoveryReadyNotice,
                    retrySafeNoticeRes = retrySafeNoticeRes,
                    onRunCheck = {
                        viewModel.runConnectionDiagnosis(
                            operationName = "auth_connection_help_retest",
                            includeRetryOperationAction = onRetryAuthOperation != null
                        )
                    },
                    onRetryOperation = onRetryAuthOperation?.let { retry ->
                        {
                            onDismiss()
                            retry()
                        }
                    },
                    onDismissRecoveryNotice = { viewModel.dismissRecoveryReadyNotice() }
                )
            }
        }
    }
}

@Composable
private fun ConnectionHelpHeroCard() {
    GlassCard(
        backgroundColor = GlassSurface,
        borderColor = GlassBorder,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(CyanGlow)
                    .border(1.dp, CyanAccent.copy(alpha = 0.4f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.NetworkCheck,
                    contentDescription = null,
                    tint = CyanAccent,
                    modifier = Modifier.size(24.dp)
                )
            }
            Spacer(modifier = Modifier.width(2.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(R.string.conn_help_title),
                    color = TextPrimary,
                    fontSize = tanweerTextSize(15f),
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = stringResource(R.string.conn_help_subtitle),
                    color = TextSecondary,
                    fontSize = tanweerTextSize(12f),
                    lineHeight = tanweerLineHeight(17f)
                )
            }
        }
    }
}
