package com.magd.tanweer.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupChatTypingPolicyTest {
    @Test fun sendsTheFirstTypingSignalImmediately() {
        assertTrue(GroupChatTypingPolicy.shouldSendStart(10_000L, 0L))
    }

    @Test fun refreshesTypingAtTheConfiguredBoundaryOnly() {
        assertFalse(GroupChatTypingPolicy.shouldSendStart(12_499L, 10_000L))
        assertTrue(GroupChatTypingPolicy.shouldSendStart(12_500L, 10_000L))
    }

    @Test fun stopsOnlyAfterTheIdleThreshold() {
        assertFalse(GroupChatTypingPolicy.shouldStopAfterIdle(14_499L, 10_000L))
        assertTrue(GroupChatTypingPolicy.shouldStopAfterIdle(14_500L, 10_000L))
    }

    @Test fun remoteIndicatorsUseASevenSecondSafetyExpiry() {
        assertTrue(GroupChatTypingPolicy.REMOTE_INDICATOR_TTL_MS >= 6_500L)
        assertTrue(GroupChatTypingPolicy.REMOTE_INDICATOR_TTL_MS < 8_000L)
    }
}