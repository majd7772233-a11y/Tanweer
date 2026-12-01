package com.magd.tanweer.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.magd.tanweer.R
import com.magd.tanweer.ui.theme.AppTypography
import com.magd.tanweer.ui.theme.EmeraldGreen
import com.magd.tanweer.ui.theme.PurpleAccent
import com.magd.tanweer.ui.theme.TextSecondary

/** Keeps the archive scope understandable without permanently consuming vertical space. */
@Composable
fun AcademicArchiveScopeInfo(
    isPersonalView: Boolean,
    modifier: Modifier = Modifier
) {
    var isExpanded by remember(isPersonalView) { mutableStateOf(true) }

    val title = if (isPersonalView) {
        R.string.academic_archive_personal_scope_title
    } else {
        R.string.academic_archive_group_scope_title
    }
    val description = if (isPersonalView) {
        R.string.academic_archive_personal_scope_description
    } else {
        R.string.academic_archive_group_scope_description
    }
    val accent = if (isPersonalView) PurpleAccent else EmeraldGreen

    if (isExpanded) {
        GlassCard(
            modifier = modifier
                .fillMaxWidth()
                .testTag("archive-scope-card")
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(title),
                        modifier = Modifier.weight(1f),
                        style = AppTypography.Badge.copy(color = accent)
                    )
                    IconButton(
                        onClick = { isExpanded = false },
                        modifier = Modifier.testTag("archive-scope-close")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.academic_archive_scope_close),
                            tint = TextSecondary
                        )
                    }
                }
                Text(
                    text = stringResource(description),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("archive-scope-description"),
                    style = AppTypography.Body.copy(color = TextSecondary)
                )
            }
        }
    } else {
        TextButton(
            onClick = { isExpanded = true },
            modifier = modifier
                .fillMaxWidth()
                .testTag("archive-scope-about")
        ) {
            Icon(
                imageVector = Icons.Default.Info,
                contentDescription = null,
                tint = accent
            )
            Text(text = stringResource(R.string.academic_archive_scope_about))
        }
    }
}
