package com.magd.tanweer.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IssueOwnershipPolicyTest {
    @Test
    fun onlyTheExactAuthenticatedAuthorIdIsTheOwner() {
        assertTrue(IssueOwnershipPolicy.isOwner("user-1", "user-1"))
        assertFalse(IssueOwnershipPolicy.isOwner("user-1", "user-2"))
    }

    @Test
    fun ownershipDecisionHasNoDisplayNameInput() {
        // Display names are intentionally absent from this policy's inputs.
        assertFalse(IssueOwnershipPolicy.isOwner("account-101", "account-202"))
    }

    @Test
    fun missingOrBlankIdentityNeverGrantsOwnership() {
        assertFalse(IssueOwnershipPolicy.isOwner(null, "user-1"))
        assertFalse(IssueOwnershipPolicy.isOwner("", "user-1"))
        assertFalse(IssueOwnershipPolicy.isOwner("   ", "user-1"))
        assertFalse(IssueOwnershipPolicy.isOwner("user-1", null))
        assertFalse(IssueOwnershipPolicy.isOwner("user-1", ""))
        assertFalse(IssueOwnershipPolicy.isOwner("user-1", "   "))
    }

    @Test
    fun opaqueIdsAreComparedExactlyRatherThanTrimmedOrNormalized() {
        assertFalse(IssueOwnershipPolicy.isOwner(" user-1 ", "user-1"))
        assertFalse(IssueOwnershipPolicy.isOwner("USER-1", "user-1"))
    }
}
