package com.magd.tanweer.ui.components

import com.magd.tanweer.data.model.SyncState

/**
 * An empty-state message is truthful only after a successful snapshot has been received.
 */
fun shouldShowConfirmedEmptyState(
    hasSnapshot: Boolean,
    isLoading: Boolean,
    errorMessage: String?,
): Boolean = hasSnapshot && !isLoading && errorMessage.isNullOrBlank()

/** Empty-list claims require a successful, validated server snapshot. */
fun hasAuthoritativeSnapshot(syncState: SyncState): Boolean =
    syncState is SyncState.Success


/** A full-catalogue request owns the Library grade strip while loading or after success. */
fun isFullGradeCatalogScopeActive(syncedGradeId: Int?, syncState: SyncState): Boolean =
    syncedGradeId == 0 && (syncState.isBusy() || hasAuthoritativeSnapshot(syncState))

/** An empty catalogue is confirmed only for the exact grade whose sync succeeded. */
fun shouldShowConfirmedGradeEmptyState(
    selectedGradeId: Int,
    syncedGradeId: Int?,
    bookCount: Int,
    syncState: SyncState,
): Boolean = bookCount == 0 &&
    (selectedGradeId == syncedGradeId || syncedGradeId == 0) &&
    hasAuthoritativeSnapshot(syncState)

/**
 * Empty schedule cells can be edited by staff, during an explicitly server-confirmed
 * initial setup, or after a schedule snapshot has been received. A local Flow's initial
 * emptyList() is not permission evidence.
 */
fun shouldAllowEmptyScheduleSlotEditing(
    isStaffWithDirectEdit: Boolean,
    serverConfirmsInitialSetup: Boolean,
    hasScheduleSnapshot: Boolean,
): Boolean = isStaffWithDirectEdit || serverConfirmsInitialSetup || hasScheduleSnapshot


/**
 * A successful sync from a different group must never authorize an empty state for
 * the currently selected group.
 */
fun syncStateForScope(
    syncState: SyncState,
    syncedScopeId: String?,
    requestedScopeId: String
): SyncState = if (requestedScopeId.isNotBlank() && syncedScopeId == requestedScopeId) {
    syncState
} else {
    SyncState.Idle
}

/** A server snapshot is usable only for the group currently displayed by the screen. */
fun isSnapshotForScope(snapshotScopeId: String?, requestedScopeId: String): Boolean =
    requestedScopeId.isNotBlank() && snapshotScopeId == requestedScopeId

/** A grade snapshot is valid for its exact grade or a successful full-catalogue snapshot (grade 0). */
fun hasAuthoritativeGradeSnapshot(
    selectedGradeId: Int?,
    syncedGradeId: Int?,
    syncState: SyncState
): Boolean = selectedGradeId != null &&
    (selectedGradeId == syncedGradeId || syncedGradeId == 0) &&
    hasAuthoritativeSnapshot(syncState)

/** Hide retained rows until the current requested group has its own confirmed snapshot. */
fun <T> itemsForSnapshotScope(
    items: List<T>,
    snapshotScopeId: String?,
    requestedScopeId: String,
): List<T> = if (isSnapshotForScope(snapshotScopeId, requestedScopeId)) items else emptyList()


/** A selected-day snapshot is valid only for the exact group and date being displayed. */
fun syncStateForDayScope(
    syncState: SyncState,
    snapshotGroupId: String?,
    snapshotDate: String?,
    requestedGroupId: String,
    requestedDate: String,
): SyncState = if (
    requestedGroupId.isNotBlank() &&
    requestedDate.isNotBlank() &&
    snapshotGroupId == requestedGroupId &&
    snapshotDate == requestedDate
) syncState else SyncState.Idle

/** An empty calendar day needs both a validated month and a validated day-detail snapshot. */
fun shouldShowConfirmedCalendarEmpty(
    hasMonthlySnapshot: Boolean,
    hasDayDetailsSnapshot: Boolean,
): Boolean = hasMonthlySnapshot && hasDayDetailsSnapshot


/** A successful calendar response is authoritative only for the displayed month. */
fun hasAuthoritativeCalendarMonthSnapshot(
    syncState: SyncState,
    syncedMonth: String?,
    requestedMonth: String,
): Boolean = requestedMonth.isNotBlank() &&
    syncedMonth == requestedMonth &&
    hasAuthoritativeSnapshot(syncState)

/** Displays zero only when a validated snapshot actually supplied that value. */
fun formatVerifiedCount(value: Int?, hasVerifiedSnapshot: Boolean): String =
    if (hasVerifiedSnapshot && value != null && value >= 0) value.toString() else "—"

/**
 * Search spans several independent Room sources. An offline snapshot from one source
 * must not imply that the whole search index is complete while another source is idle.
 */
fun aggregateRequiredSyncStates(states: List<SyncState>): SyncState {
    val aggregate = aggregateSyncStates(states)
    return if (
        aggregate is SyncState.OfflineCached &&
        states.any { it !is SyncState.Success && it !is SyncState.OfflineCached }
    ) {
        SyncState.Idle
    } else {
        aggregate
    }
}

/** A search result set is confirmed empty only after a successful snapshot for its scope. */
fun shouldShowConfirmedNoSearchResults(
    query: String,
    resultCount: Int,
    syncState: SyncState,
): Boolean = query.isNotBlank() && resultCount == 0 && hasAuthoritativeSnapshot(syncState)
