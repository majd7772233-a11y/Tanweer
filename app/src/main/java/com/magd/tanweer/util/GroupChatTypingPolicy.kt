package com.magd.tanweer.util

object GroupChatTypingPolicy {
    const val SEND_REFRESH_INTERVAL_MS = 2_500L
    const val LOCAL_IDLE_STOP_AFTER_MS = 4_500L
    const val LOCAL_IDLE_RECHECK_DELAY_MS = 5_000L
    const val REMOTE_INDICATOR_TTL_MS = 7_000L

    fun shouldSendStart(nowElapsedMs: Long, lastSentElapsedMs: Long): Boolean =
        lastSentElapsedMs <= 0L || nowElapsedMs - lastSentElapsedMs >= SEND_REFRESH_INTERVAL_MS

    fun shouldStopAfterIdle(nowElapsedMs: Long, lastInputElapsedMs: Long): Boolean =
        nowElapsedMs - lastInputElapsedMs >= LOCAL_IDLE_STOP_AFTER_MS
}