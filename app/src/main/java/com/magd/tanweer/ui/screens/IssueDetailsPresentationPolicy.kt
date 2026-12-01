package com.magd.tanweer.ui.screens

import com.magd.tanweer.data.repository.SyncResult

internal enum class IssueDetailsSyncState {
    LOADING,
    SUCCESS,
    OFFLINE,
    ERROR
}

internal enum class IssueDetailsBodyState {
    LOADING,
    EMPTY,
    OFFLINE,
    ERROR,
    CACHED_COMMENTS
}

internal data class IssueDetailsPresentation(
    val bodyState: IssueDetailsBodyState,
    val showCachedCommentsNotice: Boolean
)

/** Keeps the empty state authoritative: cached rows remain visible until a successful snapshot arrives. */
internal object IssueDetailsPresentationPolicy {
    fun stateFor(result: SyncResult): IssueDetailsSyncState = when (result) {
        is SyncResult.Success -> IssueDetailsSyncState.SUCCESS
        is SyncResult.Offline -> IssueDetailsSyncState.OFFLINE
        is SyncResult.Error -> IssueDetailsSyncState.ERROR
    }

    fun resolve(
        syncState: IssueDetailsSyncState,
        hasVisibleComments: Boolean
    ): IssueDetailsPresentation {
        if (hasVisibleComments) {
            return IssueDetailsPresentation(
                bodyState = IssueDetailsBodyState.CACHED_COMMENTS,
                showCachedCommentsNotice = syncState != IssueDetailsSyncState.SUCCESS
            )
        }

        val bodyState = when (syncState) {
            IssueDetailsSyncState.LOADING -> IssueDetailsBodyState.LOADING
            IssueDetailsSyncState.SUCCESS -> IssueDetailsBodyState.EMPTY
            IssueDetailsSyncState.OFFLINE -> IssueDetailsBodyState.OFFLINE
            IssueDetailsSyncState.ERROR -> IssueDetailsBodyState.ERROR
        }
        return IssueDetailsPresentation(
            bodyState = bodyState,
            showCachedCommentsNotice = false
        )
    }
}
