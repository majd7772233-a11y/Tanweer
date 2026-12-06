package com.magd.tanweer.ui.screens

import com.magd.tanweer.data.repository.SyncResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IssueDetailsPresentationPolicyTest {
    @Test
    fun mapsEveryRefreshOutcomeToAnExplicitUiState() {
        assertEquals(
            IssueDetailsSyncState.SUCCESS,
            IssueDetailsPresentationPolicy.stateFor(SyncResult.Success(0))
        )
        assertEquals(
            IssueDetailsSyncState.OFFLINE,
            IssueDetailsPresentationPolicy.stateFor(SyncResult.Offline("offline"))
        )
        assertEquals(
            IssueDetailsSyncState.ERROR,
            IssueDetailsPresentationPolicy.stateFor(SyncResult.Error("invalid snapshot"))
        )
    }

    @Test
    fun emptyStateIsShownOnlyAfterASuccessfulSnapshot() {
        assertEquals(
            IssueDetailsBodyState.LOADING,
            IssueDetailsPresentationPolicy.resolve(IssueDetailsSyncState.LOADING, false).bodyState
        )
        assertEquals(
            IssueDetailsBodyState.EMPTY,
            IssueDetailsPresentationPolicy.resolve(IssueDetailsSyncState.SUCCESS, false).bodyState
        )
        assertEquals(
            IssueDetailsBodyState.OFFLINE,
            IssueDetailsPresentationPolicy.resolve(IssueDetailsSyncState.OFFLINE, false).bodyState
        )
        assertEquals(
            IssueDetailsBodyState.ERROR,
            IssueDetailsPresentationPolicy.resolve(IssueDetailsSyncState.ERROR, false).bodyState
        )
        assertFalse(
            IssueDetailsPresentationPolicy.resolve(IssueDetailsSyncState.LOADING, false)
                .showCachedCommentsNotice
        )
    }

    @Test
    fun cachedCommentsRemainVisibleAndAreMarkedWhileRefreshIsNotSuccessful() {
        listOf(
            IssueDetailsSyncState.LOADING,
            IssueDetailsSyncState.OFFLINE,
            IssueDetailsSyncState.ERROR
        ).forEach { state ->
            val presentation = IssueDetailsPresentationPolicy.resolve(state, true)
            assertEquals(IssueDetailsBodyState.CACHED_COMMENTS, presentation.bodyState)
            assertTrue(presentation.showCachedCommentsNotice)
        }
    }

    @Test
    fun successfulRefreshShowsCommentsWithoutTheStaleCacheNotice() {
        val presentation = IssueDetailsPresentationPolicy.resolve(
            IssueDetailsSyncState.SUCCESS,
            hasVisibleComments = true
        )
        assertEquals(IssueDetailsBodyState.CACHED_COMMENTS, presentation.bodyState)
        assertFalse(presentation.showCachedCommentsNotice)
    }
}
