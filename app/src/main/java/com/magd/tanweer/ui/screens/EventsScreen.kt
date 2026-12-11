package com.magd.tanweer.ui.screens

import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.R
import com.magd.tanweer.data.model.SchoolEventItem
import com.magd.tanweer.ui.SubScreen
import com.magd.tanweer.ui.GroupSyncSource
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.theme.*

@Composable
fun EventsScreen(
    viewModel: TanweerViewModel
) {
    val context = LocalContext.current
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val selectedGroupId by viewModel.selectedGroupId.collectAsStateWithLifecycle()
    val activeGroupId = selectedGroupId.ifEmpty { currentUser?.defaultGroupId ?: "" }
    val groupSyncScopeIds by viewModel.groupSyncScopeIds.collectAsStateWithLifecycle()

    val events by viewModel.repository.getEvents(activeGroupId)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val eventsSyncState by viewModel.eventsSyncState.collectAsStateWithLifecycle()
    val scopedEventsSyncState = syncStateForScope(eventsSyncState, groupSyncScopeIds[GroupSyncSource.EVENTS], activeGroupId)
    val hasEventsSnapshot = events.isNotEmpty() || hasAuthoritativeSnapshot(scopedEventsSyncState)

    val todayStr = remember { TanweerViewModel.getTodayDateString() }

    var selectedCategory by remember { mutableStateOf("ALL") }
    val isAddEventModalOpenFromVm by viewModel.isAddEventModalOpen.collectAsStateWithLifecycle()
    val initialEventDateFromVm by viewModel.initialEventDate.collectAsStateWithLifecycle()
    var isLocalAddDialog by rememberSaveable { mutableStateOf(false) }
    val showAddDialog = isLocalAddDialog || isAddEventModalOpenFromVm
    var selectedEvent by remember { mutableStateOf<SchoolEventItem?>(null) }
    var editingEvent by remember { mutableStateOf<SchoolEventItem?>(null) }
    var deletingEvent by remember { mutableStateOf<SchoolEventItem?>(null) }
    var isEventMutationInProgress by remember { mutableStateOf(false) }
    var activeTab by remember { mutableIntStateOf(0) } // 0 = قادمة, 1 = أرشيف سابقة

    val categories = listOf(
        "ALL" to stringResource(R.string.event_cat_all),
        "ACTIVITY" to stringResource(R.string.event_cat_activity),
        "CELEBRATION" to stringResource(R.string.event_cat_celebration),
        "HOLIDAY" to stringResource(R.string.event_cat_holiday),
        "WORKSHOP" to stringResource(R.string.event_cat_workshop),
        "ANNOUNCEMENT" to stringResource(R.string.event_cat_announcement),
        "GENERAL" to stringResource(R.string.event_cat_general)
    )

    val filteredEvents = remember(events, selectedCategory, activeTab) {
        events.filter { ev ->
            val matchCategory = if (selectedCategory == "ALL") true else ev.category.equals(selectedCategory, ignoreCase = true)
            val isUpcomingOrToday = ev.eventDate >= todayStr
            val matchTab = if (activeTab == 0) isUpcomingOrToday else !isUpcomingOrToday
            matchCategory && matchTab
        }.sortedWith(
            if (activeTab == 0) compareBy { it.eventDate }
            else compareByDescending { it.eventDate }
        )
    }

    Scaffold(
        floatingActionButton = {
            FloatingActionButton(
                onClick = { isLocalAddDialog = true },
                containerColor = PurpleAccent,
                contentColor = TextOnAccent,
                shape = CircleShape,
                modifier = Modifier
                    .size(56.dp)
                    .border(2.dp, PurpleAccent.copy(alpha = 0.6f), CircleShape)
            ) {
                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.event_fab_add_cd), modifier = Modifier.size(28.dp))
            }
        },
        containerColor = MidnightBackground
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 12.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.event_header_title),
                            fontSize = tanweerTextSize(18f),
                            fontWeight = FontWeight.Black,
                            color = CyanAccent
                        )
                        Text(
                            text = stringResource(R.string.event_header_subtitle),
                            fontSize = tanweerTextSize(11f),
                            color = TextSecondary
                        )
                    }

                    GlassButton(
                        text = stringResource(R.string.event_add_btn),
                        icon = Icons.Default.Add,
                        onClick = { isLocalAddDialog = true },
                        modifier = Modifier.height(36.dp)
                    )
                }
            }

            // Tabs: Upcoming vs Past
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(GlassSurface)
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (activeTab == 0) PurpleAccent.copy(alpha = 0.25f) else Color.Transparent)
                            .border(1.dp, if (activeTab == 0) PurpleAccent else Color.Transparent, RoundedCornerShape(10.dp))
                            .clickable { activeTab = 0 }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (hasEventsSnapshot) stringResource(R.string.event_tab_upcoming_count, events.count { it.eventDate >= todayStr }) else stringResource(R.string.event_tab_upcoming),
                            fontSize = tanweerTextSize(12f),
                            fontWeight = if (activeTab == 0) FontWeight.Bold else FontWeight.Normal,
                            color = if (activeTab == 0) PurpleAccent else TextSecondary
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (activeTab == 1) CyanAccent.copy(alpha = 0.25f) else Color.Transparent)
                            .border(1.dp, if (activeTab == 1) CyanAccent else Color.Transparent, RoundedCornerShape(10.dp))
                            .clickable { activeTab = 1 }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (hasEventsSnapshot) stringResource(R.string.event_tab_archive_count, events.count { it.eventDate < todayStr }) else stringResource(R.string.event_tab_archive),
                            fontSize = tanweerTextSize(12f),
                            fontWeight = if (activeTab == 1) FontWeight.Bold else FontWeight.Normal,
                            color = if (activeTab == 1) CyanAccent else TextSecondary
                        )
                    }
                }
            }

            // Category Filter Pills
            item {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(categories) { (catId, catLabel) ->
                        val isSelected = catId == selectedCategory
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isSelected) PurpleAccent.copy(alpha = 0.2f) else MidnightSurface)
                                .border(
                                    1.dp,
                                    if (isSelected) PurpleAccent else GlassBorderSubtle,
                                    RoundedCornerShape(12.dp)
                                )
                                .clickable { selectedCategory = catId }
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = catLabel,
                                fontSize = tanweerTextSize(12f),
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                color = if (isSelected) PurpleAccent else TextSecondary
                            )
                        }
                    }
                }
            }

            // Events List or Empty State
            if (filteredEvents.isEmpty()) {
                item {
                    if (hasEventsSnapshot) {
                        EmptyStateGlass(
                            title = if (events.isEmpty()) {
                                if (activeTab == 0) stringResource(R.string.event_empty_upcoming_title) else stringResource(R.string.event_empty_past_title)
                            } else {
                                stringResource(R.string.event_empty_filtered_title)
                            },
                            subtitle = stringResource(R.string.event_empty_subtitle),
                            icon = "🎪",
                            actionButtonText = if (events.isEmpty()) stringResource(R.string.event_empty_add_cta) else stringResource(R.string.event_empty_show_all_cta),
                            onActionClick = {
                                if (events.isEmpty()) isLocalAddDialog = true
                                else {
                                    selectedCategory = "ALL"
                                    activeTab = 0
                                }
                            }
                        )
                    } else {
                        PendingSyncEmptyState(dataLabel = stringResource(R.string.event_pending_label), syncState = scopedEventsSyncState)
                    }
                }
            } else {
                items(filteredEvents, key = { it.id }) { event ->
                    val isToday = event.eventDate == todayStr

                    GlassCard(
                        modifier = Modifier.fillMaxWidth().clickable { selectedEvent = event },
                        borderColor = if (isToday) EmeraldGreen else PurpleAccent.copy(alpha = 0.4f),
                        backgroundColor = GlassSurface
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = when (event.category.uppercase()) {
                                            "ACTIVITY" -> "🏆"
                                            "CELEBRATION" -> "🎉"
                                            "HOLIDAY" -> "🏖️"
                                            "WORKSHOP" -> "💡"
                                            "ANNOUNCEMENT" -> "📢"
                                            else -> "📌"
                                        },
                                        fontSize = tanweerTextSize(20f)
                                    )
                                    Text(
                                        text = event.title,
                                        fontSize = tanweerTextSize(15f),
                                        fontWeight = FontWeight.Bold,
                                        color = TextPrimary,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                GlassMetadataBlock(
                                    badges = {
                                        GlassPill(
                                            text = if (isToday) stringResource(R.string.event_today_badge) else localizedEventCategoryLabel(event.category),
                                            color = if (isToday) EmeraldGreen else PurpleAccent,
                                            bgColor = if (isToday) EmeraldGreen.copy(alpha = 0.15f) else PurpleAccent.copy(alpha = 0.15f)
                                        )
                                    },
                                    supportingContent = {
                                        Text(
                                            text = stringResource(R.string.event_date_prefix, event.eventDate) +
                                                (event.timeStr?.let { " • " + it } ?: ""),
                                            fontSize = tanweerTextSize(12f),
                                            color = if (isToday) EmeraldGreen else CyanAccent,
                                            fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                )
                            }

                            if (event.isOfficial || event.category.equals("ANNOUNCEMENT", ignoreCase = true)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    GlassPill(
                                        text = stringResource(R.string.event_issued_by, event.sourceName ?: stringResource(R.string.event_school_admin_name)),
                                        color = WarmAmber,
                                        bgColor = AmberGlow
                                    )
                                    Text(
                                        text = stringResource(R.string.event_official_mark),
                                        fontSize = tanweerTextSize(10f),
                                        fontWeight = FontWeight.Bold,
                                        color = EmeraldGreen
                                    )
                                }
                            }

                            if (!event.description.isNullOrBlank()) {
                                Text(
                                    text = event.description,
                                    fontSize = tanweerTextSize(13f),
                                    color = TextSecondary,
                                    lineHeight = tanweerLineHeight(18f)
                                )
                            }

                            if (!event.location.isNullOrBlank()) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Place,
                                        contentDescription = stringResource(R.string.event_place_cd),
                                        tint = WarmAmber,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.event_place_label, event.location),
                                        fontSize = tanweerTextSize(11f),
                                        color = WarmAmber
                                    )
                                }
                            }

                            Text(
                                text = stringResource(R.string.event_open_details_hint),
                                fontSize = tanweerTextSize(10f),
                                color = CyanAccent.copy(alpha = 0.75f)
                            )
                        }
                    }
                }
            }
        }
    }

    // Add Event Dialog
    if (showAddDialog) {
        var title by rememberSaveable { mutableStateOf("") }
        var category by rememberSaveable { mutableStateOf("ACTIVITY") }
        var eventDate by rememberSaveable {
            mutableStateOf(initialEventDateFromVm ?: todayStr)
        }
        var timeStr by rememberSaveable { mutableStateOf("") }
        var location by rememberSaveable { mutableStateOf("") }
        var description by rememberSaveable { mutableStateOf("") }
        var isSavingEvent by remember { mutableStateOf(false) }

        val dismissDialog = {
            if (!isSavingEvent) {
                isLocalAddDialog = false
                viewModel.closeAddEventDialog()
            }
        }

        KeyboardAwareFormDialog(
            onDismissRequest = dismissDialog,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false
            )
        ) {
            GlassCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.92f)
                    .padding(8.dp),
                borderColor = PurpleAccent,
                backgroundColor = MidnightSurface
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    KeyboardAwareFormScrollColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.event_add_dialog_title),
                            fontSize = tanweerTextSize(16f),
                            fontWeight = FontWeight.Bold,
                            color = CyanAccent
                        )

                        OutlinedTextField(
                            value = title,
                            onValueChange = { title = it },
                            label = { Text(stringResource(R.string.event_title_label), fontSize = tanweerTextSize(12f)) },
                            placeholder = { Text(stringResource(R.string.event_add_title_placeholder), fontSize = tanweerTextSize(12f)) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            singleLine = true
                        )

                        Column {
                            Text(stringResource(R.string.event_add_category_label), fontSize = tanweerTextSize(11f), color = TextSecondary)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(
                                    "ACTIVITY" to stringResource(R.string.event_cat_short_activity),
                                    "CELEBRATION" to stringResource(R.string.event_cat_short_celebration),
                                    "HOLIDAY" to stringResource(R.string.event_cat_short_holiday),
                                    "WORKSHOP" to stringResource(R.string.event_cat_short_workshop)
                                ).forEach { (catKey, catName) ->
                                    val isCat = category == catKey
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (isCat) PurpleAccent.copy(alpha = 0.3f) else GlassSurface)
                                            .border(1.dp, if (isCat) PurpleAccent else GlassBorderSubtle, RoundedCornerShape(8.dp))
                                            .clickable { category = catKey }
                                            .padding(vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = catName,
                                            fontSize = tanweerTextSize(11f),
                                            fontWeight = if (isCat) FontWeight.Bold else FontWeight.Normal,
                                            color = if (isCat) PurpleAccent else TextSecondary
                                        )
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = eventDate,
                                onValueChange = { eventDate = it },
                                label = { Text(stringResource(R.string.event_date_label), fontSize = tanweerTextSize(11f)) },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                singleLine = true
                            )

                            OutlinedTextField(
                                value = timeStr,
                                onValueChange = { timeStr = it },
                                label = { Text(stringResource(R.string.event_time_label), fontSize = tanweerTextSize(11f)) },
                                placeholder = { Text(stringResource(R.string.event_add_time_placeholder), fontSize = tanweerTextSize(11f)) },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                singleLine = true
                            )
                        }

                        OutlinedTextField(
                            value = location,
                            onValueChange = { location = it },
                            label = { Text(stringResource(R.string.event_add_location_label), fontSize = tanweerTextSize(12f)) },
                            placeholder = { Text(stringResource(R.string.event_add_location_placeholder), fontSize = tanweerTextSize(12f)) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            singleLine = true
                        )

                        OutlinedTextField(
                            value = description,
                            onValueChange = { description = it },
                            label = { Text(stringResource(R.string.event_add_description_label), fontSize = tanweerTextSize(12f)) },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 2,
                            maxLines = 4,
                            shape = RoundedCornerShape(12.dp)
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            enabled = !isSavingEvent,
                            onClick = dismissDialog
                        ) {
                            Text(stringResource(R.string.common_cancel), color = TextSecondary)
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            enabled = title.isNotBlank() && eventDate.isNotBlank() && !isSavingEvent,
                            onClick = {
                                if (title.isBlank() || eventDate.isBlank() || isSavingEvent) {
                                    Toast.makeText(context, context.getString(R.string.event_required_fields), Toast.LENGTH_SHORT).show()
                                    return@Button
                                }
                                isSavingEvent = true
                                viewModel.addEvent(
                                    title = title.trim(),
                                    description = description.trim().ifBlank { null },
                                    category = category,
                                    eventDate = eventDate.trim(),
                                    timeStr = timeStr.trim().ifBlank { null },
                                    location = location.trim().ifBlank { null },
                                    onResult = { res ->
                                        res.fold(
                                            onSuccess = { addRes ->
                                                isSavingEvent = false
                                                Toast.makeText(context, addRes.message, Toast.LENGTH_SHORT).show()
                                                dismissDialog()
                                            },
                                            onFailure = { error ->
                                                isSavingEvent = false
                                                val err = error.message ?: context.getString(R.string.event_add_save_error_default)
                                                Toast.makeText(context, context.getString(R.string.event_add_save_failed, err), Toast.LENGTH_LONG).show()
                                            }
                                        )
                                    }
                                )
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = PurpleAccent),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                if (isSavingEvent) stringResource(R.string.event_publishing) else stringResource(R.string.event_publish_cta),
                                color = TextOnAccent,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
    selectedEvent?.let { event ->
        EventDetailsDialog(
            event = event,
            canEdit = EventOwnershipPolicy.canEdit(event, currentUser?.id.orEmpty(), currentUser?.role.orEmpty()),
            canDelete = EventOwnershipPolicy.canDelete(event, currentUser?.id.orEmpty(), currentUser?.role.orEmpty()),
            onDismiss = { selectedEvent = null },
            onEdit = {
                selectedEvent = null
                editingEvent = event
            },
            onDelete = {
                selectedEvent = null
                deletingEvent = event
            }
        )
    }
    editingEvent?.let { event ->
        EventEditDialog(
            event = event,
            isSaving = isEventMutationInProgress,
            onDismiss = { if (!isEventMutationInProgress) editingEvent = null },
            onSave = { eventDate, timeStr, title, description, location ->
                isEventMutationInProgress = true
                viewModel.updateEvent(
                    eventId = event.id,
                    previousEventDate = event.eventDate,
                    eventDate = eventDate,
                    timeStr = timeStr,
                    title = title,
                    description = description,
                    location = location
                ) { result ->
                    isEventMutationInProgress = false
                    result.fold(
                        onSuccess = {
                            editingEvent = null
                            Toast.makeText(context, context.getString(R.string.event_updated_success), Toast.LENGTH_SHORT).show()
                        },
                        onFailure = { error ->
                            val detail = error.message ?: context.getString(R.string.event_update_failed)
                            Toast.makeText(context, "${context.getString(R.string.event_update_failed)}: $detail", Toast.LENGTH_LONG).show()
                        }
                    )
                }
            }
        )
    }
    deletingEvent?.let { event ->
        AlertDialog(
            onDismissRequest = { if (!isEventMutationInProgress) deletingEvent = null },
            title = { Text(stringResource(R.string.event_delete_confirm_title)) },
            text = { Text(stringResource(R.string.event_delete_confirm_message)) },
            confirmButton = {
                TextButton(
                    enabled = !isEventMutationInProgress,
                    onClick = {
                        isEventMutationInProgress = true
                        viewModel.deleteEvent(event.id, event.eventDate) { result ->
                            isEventMutationInProgress = false
                            result.fold(
                                onSuccess = {
                                    deletingEvent = null
                                    Toast.makeText(context, context.getString(R.string.event_deleted_success), Toast.LENGTH_SHORT).show()
                                },
                                onFailure = { error ->
                                    val detail = error.message ?: context.getString(R.string.event_delete_failed)
                                    Toast.makeText(context, "${context.getString(R.string.event_delete_failed)}: $detail", Toast.LENGTH_LONG).show()
                                }
                            )
                        }
                    }
                ) {
                    Text(stringResource(R.string.event_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isEventMutationInProgress,
                    onClick = { deletingEvent = null }
                ) {
                    Text(stringResource(R.string.event_close))
                }
            }
        )
    }
}
@Composable
private fun EventDetailsDialog(
    event: SchoolEventItem,
    canEdit: Boolean,
    canDelete: Boolean,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        GlassCard(
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            borderColor = PurpleAccent,
            backgroundColor = MidnightSurface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 580.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.event_details_title),
                    fontSize = tanweerTextSize(16f),
                    fontWeight = FontWeight.Bold,
                    color = CyanAccent
                )
                Text(
                    text = event.title,
                    fontSize = tanweerTextSize(18f),
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary
                )
                EventDetailLine(stringResource(R.string.event_details_category), localizedEventCategoryLabel(event.category))
                EventDetailLine(stringResource(R.string.event_details_date), event.eventDate)
                event.timeStr?.takeIf { it.isNotBlank() }?.let {
                    EventDetailLine(stringResource(R.string.event_details_time), it)
                }
                event.location?.takeIf { it.isNotBlank() }?.let {
                    EventDetailLine(stringResource(R.string.event_details_location), it)
                }
                event.description?.takeIf { it.isNotBlank() }?.let {
                    EventDetailLine(stringResource(R.string.event_details_description), it)
                }
                if (event.isOfficial || event.category.equals("ANNOUNCEMENT", ignoreCase = true)) {
                    GlassPill(
                        text = "${event.sourceName ?: stringResource(R.string.event_school_admin_name)} • ${stringResource(R.string.event_official_mark)}",
                        color = WarmAmber,
                        bgColor = AmberGlow
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.event_close), color = TextSecondary)
                    }
                    if (canEdit) {
                        TextButton(onClick = onEdit) {
                            Text(stringResource(R.string.event_edit), color = CyanAccent)
                        }
                    }
                    if (canDelete) {
                        TextButton(onClick = onDelete) {
                            Text(stringResource(R.string.event_delete), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EventDetailLine(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, fontSize = tanweerTextSize(11f), color = CyanAccent, fontWeight = FontWeight.SemiBold)
        Text(value, fontSize = tanweerTextSize(13f), color = TextPrimary, lineHeight = tanweerLineHeight(19f))
    }
}

@Composable
private fun EventEditDialog(
    event: SchoolEventItem,
    isSaving: Boolean,
    onDismiss: () -> Unit,
    onSave: (eventDate: String, timeStr: String?, title: String, description: String?, location: String?) -> Unit
) {
    val context = LocalContext.current
    var title by remember(event.id) { mutableStateOf(event.title) }
    var eventDate by remember(event.id) { mutableStateOf(event.eventDate) }
    var timeStr by remember(event.id) { mutableStateOf(event.timeStr.orEmpty()) }
    var description by remember(event.id) { mutableStateOf(event.description.orEmpty()) }
    var location by remember(event.id) { mutableStateOf(event.location.orEmpty()) }

    Dialog(onDismissRequest = { if (!isSaving) onDismiss() }) {
        GlassCard(
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            borderColor = PurpleAccent,
            backgroundColor = MidnightSurface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 620.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.event_edit_title),
                    fontSize = tanweerTextSize(16f),
                    fontWeight = FontWeight.Bold,
                    color = CyanAccent
                )
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.event_title_label)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = eventDate,
                    onValueChange = { eventDate = it },
                    label = { Text(stringResource(R.string.event_date_label)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = timeStr,
                    onValueChange = { timeStr = it },
                    label = { Text(stringResource(R.string.event_time_label)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = location,
                    onValueChange = { location = it },
                    label = { Text(stringResource(R.string.event_location_label)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text(stringResource(R.string.event_description_label)) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 5
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(enabled = !isSaving, onClick = onDismiss) {
                        Text(stringResource(R.string.event_close), color = TextSecondary)
                    }
                    Button(
                        enabled = !isSaving,
                        onClick = {
                            if (title.isBlank() || eventDate.isBlank()) {
                                Toast.makeText(context, context.getString(R.string.event_required_fields), Toast.LENGTH_SHORT).show()
                                return@Button
                            }
                            onSave(
                                eventDate.trim(),
                                timeStr.trim().ifBlank { null },
                                title.trim(),
                                description.trim().ifBlank { null },
                                location.trim().ifBlank { null }
                            )
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = PurpleAccent),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(stringResource(R.string.event_save_changes), color = TextOnAccent, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
