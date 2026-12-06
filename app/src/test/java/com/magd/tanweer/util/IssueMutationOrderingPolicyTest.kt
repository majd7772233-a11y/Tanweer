package com.magd.tanweer.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IssueMutationOrderingPolicyTest {
    @Test
    fun createAndDeleteShareAnIssueKey() {
        assertEquals(
            IssueMutationOrderingPolicy.entityKey("ISSUE_CREATE", "issue-7"),
            IssueMutationOrderingPolicy.entityKey("ISSUE_DELETE", "issue-7")
        )
    }

    @Test
    fun pendingCommentUsesItsParentIssueKey() {
        val commentKey = IssueMutationOrderingPolicy.entityKey(
            "ISSUE_COMMENT_CREATE", "comment-4", "issue-7"
        )
        val deleteKey = IssueMutationOrderingPolicy.entityKey("ISSUE_DELETE", "issue-7")
        assertEquals(deleteKey, commentKey)
    }

    @Test
    fun commentsWithoutAParentCannotBlockUnrelatedIssueOperations() {
        val commentKey = IssueMutationOrderingPolicy.entityKey("ISSUE_COMMENT", "comment-4")
        val deleteKey = IssueMutationOrderingPolicy.entityKey("ISSUE_DELETE", "issue-7")
        assertEquals("ISSUE_COMMENT:comment-4", commentKey)
        assertEquals("ISSUE:issue-7", deleteKey)
    }

    @Test
    fun blankEntityDoesNotCreateAnOrderingKey() {
        assertNull(IssueMutationOrderingPolicy.entityKey("ISSUE_DELETE", ""))
    }
}
