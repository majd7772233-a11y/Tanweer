package com.magd.tanweer.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.R
import com.magd.tanweer.data.model.ProfileChangeRequestItem
import com.magd.tanweer.data.model.SchoolHierarchy
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.GlassButton
import com.magd.tanweer.ui.components.GlassCard
import com.magd.tanweer.ui.theme.CyanAccent
import com.magd.tanweer.ui.theme.EmeraldGreen
import com.magd.tanweer.ui.theme.GlassSurface
import com.magd.tanweer.ui.theme.RubyRed
import com.magd.tanweer.ui.theme.TextMuted
import com.magd.tanweer.ui.theme.TextPrimary
import com.magd.tanweer.ui.theme.TextSecondary
import com.magd.tanweer.ui.theme.WarmAmber

@Composable
fun ProfileChangeInboxSection(viewModel: TanweerViewModel) {
    val context = LocalContext.current
    val requests by viewModel.profileChangeInbox.collectAsStateWithLifecycle()
    val loading by viewModel.isProfileChangeRequestsLoading.collectAsStateWithLifecycle()
    val error by viewModel.profileChangeRequestsError.collectAsStateWithLifecycle()
    var rejectingRequest by remember { mutableStateOf<ProfileChangeRequestItem?>(null) }
    var rejectionReason by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        viewModel.loadProfileChangeInbox()
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    stringResource(R.string.profile_change_inbox),
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    stringResource(R.string.profile_change_teacher_review),
                    color = TextSecondary
                )
                if (loading && requests.isEmpty()) {
                    CircularProgressIndicator(color = CyanAccent)
                } else if (!error.isNullOrBlank() && requests.isEmpty()) {
                    Text(error ?: "", color = RubyRed)
                    TextButton(onClick = { viewModel.loadProfileChangeInbox() }) {
                        Text(stringResource(R.string.common_refresh))
                    }
                } else if (requests.isEmpty()) {
                    Text(
                        stringResource(R.string.profile_change_no_pending),
                        color = TextMuted
                    )
                }
            }
        }

        requests.forEach { item ->
            ProfileChangeInboxCard(
                request = item,
                onApprove = {
                    viewModel.decideProfileChangeRequest(item.id, "APPROVE", null) { success, message ->
                        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                        if (success) viewModel.loadProfileChangeInbox()
                    }
                },
                onReject = {
                    rejectionReason = ""
                    rejectingRequest = item
                }
            )
        }
    }

    rejectingRequest?.let { request ->
        AlertDialog(
            onDismissRequest = { rejectingRequest = null },
            title = { Text(stringResource(R.string.profile_change_reject), color = RubyRed) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.profile_change_reject_reason), color = TextSecondary)
                    OutlinedTextField(
                        value = rejectionReason,
                        onValueChange = { if (it.length <= 500) rejectionReason = it },
                        placeholder = { Text(stringResource(R.string.profile_change_reject_reason_hint)) },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                GlassButton(
                    text = stringResource(R.string.profile_change_reject),
                    enabled = rejectionReason.trim().length >= 5,
                    onClick = {
                        viewModel.decideProfileChangeRequest(
                            request.id,
                            "REJECT",
                            rejectionReason.trim()
                        ) { success, message ->
                            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                            if (success) {
                                rejectingRequest = null
                                rejectionReason = ""
                                viewModel.loadProfileChangeInbox()
                            }
                        }
                    }
                )
            },
            dismissButton = {
                TextButton(onClick = { rejectingRequest = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

@Composable
private fun ProfileChangeInboxCard(
    request: ProfileChangeRequestItem,
    onApprove: () -> Unit,
    onReject: () -> Unit
) {
    val proposed = request.proposedValues
    val current = request.currentValues
    val isTransfer = request.requestType == "ACADEMIC_TRANSFER"
    val requestedName = proposed["fullName"]?.toString()
    val requestedGrade = proposed["gradeId"]?.toString()
    val requestedSection = proposed["sectionId"]?.toString()

    GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                request.requesterName ?: request.requesterId,
                color = TextPrimary,
                fontWeight = FontWeight.Bold
            )
            if (!request.requesterPhone.isNullOrBlank()) {
                Text(request.requesterPhone.orEmpty(), color = TextMuted)
            }
            Text(
                stringResource(
                    if (isTransfer) R.string.profile_change_request_transfer
                    else R.string.profile_change_request_personal
                ),
                color = if (isTransfer) WarmAmber else CyanAccent,
                fontWeight = FontWeight.SemiBold
            )
            Text(stringResource(R.string.profile_change_current_values), color = TextSecondary)
            val currentName = current["fullName"]?.toString().orEmpty()
            val currentGrade = current["gradeId"]?.toString().orEmpty()
            val currentSection = current["sectionId"]?.toString().orEmpty()
            Text(
                listOfNotNull(
                    currentName.takeIf { it.isNotBlank() },
                    currentGrade.takeIf { it.isNotBlank() }?.let { grade ->
                        grade.toIntOrNull()?.let(SchoolHierarchy::getGradeName)
                            ?: stringResource(R.string.profile_change_grade_numbered, grade)
                    },
                    currentSection.takeIf { it.isNotBlank() }?.let { sec ->
                        stringResource(R.string.profile_change_section_numbered, SchoolHierarchy.getSectionArabicName(sec))
                    }
                ).joinToString(" • "),
                color = TextMuted
            )
            Text(stringResource(R.string.profile_change_proposed_values), color = TextSecondary)
            Text(
                listOfNotNull(
                    requestedName,
                    requestedGrade?.let { grade ->
                        grade.toIntOrNull()?.let(SchoolHierarchy::getGradeName)
                            ?: stringResource(R.string.profile_change_grade_numbered, grade)
                    },
                    requestedSection?.let { sec ->
                        stringResource(R.string.profile_change_section_numbered, SchoolHierarchy.getSectionArabicName(sec))
                    }
                ).joinToString(" • "),
                color = TextPrimary
            )
            Text(stringResource(R.string.profile_change_reason), color = TextSecondary)
            Text(request.reason, color = TextPrimary)
            if (!request.escalationReason.isNullOrBlank()) {
                Text(
                    stringResource(R.string.profile_change_escalated),
                    color = WarmAmber
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GlassButton(
                    text = stringResource(R.string.profile_change_approve),
                    onClick = onApprove,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = onReject,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.profile_change_reject), color = RubyRed)
                }
            }
        }
    }
}
