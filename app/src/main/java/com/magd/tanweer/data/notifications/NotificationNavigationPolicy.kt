package com.magd.tanweer.data.notifications

import android.content.Intent
import android.net.Uri
import java.util.Locale

/**
 * The only navigation targets accepted from locally generated reminder notifications
 * and push notification deep links.
 * Values are deliberately allow-listed; arbitrary extras or paths must never select a screen.
 */
internal enum class NotificationDestination(val extraValue: String) {
    HOMEWORK("HOMEWORK"),
    EXAMS("EXAMS"),
    SCHEDULE("SCHEDULE"),
    VERSION_CHECK("VERSION_CHECK"),
    CHAT("CHAT"),
    ISSUES("ISSUES");

    companion object {
        fun parse(value: String?): NotificationDestination? {
            val normalized = value?.trim()?.uppercase(Locale.ROOT) ?: return null
            return values().firstOrNull { it.extraValue == normalized }
        }
    }
}

internal data class NotificationLaunchTarget(
    val destination: NotificationDestination,
    val homeworkId: String? = null,
    val groupId: String? = null
)

/**
 * Holds a cold-start notification target until the first ViewModel is constructed.
 * Consume is one-shot so Activity recreation cannot replay an old notification.
 */
internal object NotificationLaunchStore {
    @Volatile
    private var pendingTarget: NotificationLaunchTarget? = null

    @Synchronized
    fun stage(value: String?) {
        pendingTarget = NotificationDestination.parse(value)?.let {
            NotificationLaunchTarget(destination = it)
        }
    }

    @Synchronized
    fun stageTarget(target: NotificationLaunchTarget?) {
        pendingTarget = target
    }

    @Synchronized
    fun stageIntent(intent: Intent?) {
        pendingTarget = NotificationNavigationPolicy.parseTargetFromIntent(intent)
    }

    @Synchronized
    fun consume(): NotificationDestination? = consumeTarget()?.destination

    @Synchronized
    fun consumeTarget(): NotificationLaunchTarget? {
        val target = pendingTarget
        pendingTarget = null
        return target
    }
}

internal object NotificationNavigationPolicy {
    /**
     * Reuse the existing task/activity rather than clearing the task and relaunching
     * the full application from the notification shade.
     */
    fun activityLaunchFlags(): Int =
        Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_CLEAR_TOP or
            Intent.FLAG_ACTIVITY_SINGLE_TOP

    fun mayOpenAfterValidation(
        profileSyncSucceeded: Boolean,
        membershipsSyncSucceeded: Boolean,
        sameSession: Boolean
    ): Boolean = profileSyncSucceeded && membershipsSyncSucceeded && sameSession

    internal fun isSafeEntityId(raw: String?): Boolean {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty() || value.length > 128) return false
        if (value.contains("..") || value.contains('/') || value.contains('\\')) return false
        return value.all { ch ->
            ch.isLetterOrDigit() || ch == '_' || ch == '-' || ch == ':' || ch == '.'
        }
    }

    internal fun isSafeDeepLinkUri(uri: Uri?): Boolean {
        if (uri == null) return false
        if (!uri.scheme.equals("tanweer", ignoreCase = true)) return false
        val host = uri.host?.trim()?.lowercase(Locale.ROOT) ?: return false
        if (host != "homework") return false
        val rawPath = uri.encodedPath.orEmpty()
        if (rawPath.contains("..") || rawPath.contains('\\')) return false
        val segments = uri.pathSegments.orEmpty()
        if (segments.size > 1) return false
        val hwSegment = segments.firstOrNull()?.trim()
        if (!hwSegment.isNullOrEmpty() && !isSafeEntityId(hwSegment)) return false
        val qGroup = uri.getQueryParameter("groupId")?.trim()
        if (!qGroup.isNullOrEmpty() && !isSafeEntityId(qGroup)) return false
        return true
    }

    internal fun parseTargetFromIntent(intent: Intent?): NotificationLaunchTarget? {
        if (intent == null) return null

        val rawExtraHw = intent.getStringExtra(TanweerNotificationManager.EXTRA_HOMEWORK_ID)
            ?: intent.getStringExtra("homeworkId")
        val rawExtraGroup = intent.getStringExtra(TanweerNotificationManager.EXTRA_GROUP_ID)
            ?: intent.getStringExtra("groupId")
        val safeExtraHw = rawExtraHw?.trim()?.takeIf { isSafeEntityId(it) }
        val safeExtraGroup = rawExtraGroup?.trim()?.takeIf { isSafeEntityId(it) }

        val rawDeepLinkExtra = intent.getStringExtra("deepLink")?.trim()?.takeIf { it.isNotEmpty() }
        val uri: Uri? = intent.data ?: rawDeepLinkExtra?.let {
            runCatching { Uri.parse(it) }.getOrNull() ?: return null
        }

        if (uri != null) {
            if (!isSafeDeepLinkUri(uri)) {
                return null
            }
            val segments = uri.pathSegments.orEmpty()
            val uriGroupId = uri.getQueryParameter("groupId")?.trim()?.takeIf { isSafeEntityId(it) } ?: safeExtraGroup
            val rawHwSegment = segments.firstOrNull()?.trim()
            val hwId = when {
                rawHwSegment.isNullOrEmpty() -> safeExtraHw
                isSafeEntityId(rawHwSegment) -> rawHwSegment
                else -> return null
            }
            return NotificationLaunchTarget(
                destination = NotificationDestination.HOMEWORK,
                homeworkId = hwId,
                groupId = uriGroupId
            )
        }

        val explicitDestination = NotificationDestination.parse(
            intent.getStringExtra(TanweerNotificationManager.EXTRA_NAVIGATE_TO)
                ?: intent.getStringExtra("navigateTo")
        )
        if (explicitDestination != null) {
            return NotificationLaunchTarget(
                destination = explicitDestination,
                homeworkId = if (explicitDestination == NotificationDestination.HOMEWORK) safeExtraHw else null,
                groupId = safeExtraGroup
            )
        }

        val pushType = intent.getStringExtra("type")?.trim()?.uppercase(Locale.ROOT)
        if (!pushType.isNullOrEmpty()) {
            val mappedDestination = when {
                pushType.startsWith("HOMEWORK") || pushType.contains("SUBMISSION") || pushType.contains("NOTEBOOK") || pushType.contains("GRAD") ->
                    NotificationDestination.HOMEWORK
                pushType.startsWith("EXAM") -> NotificationDestination.EXAMS
                pushType.startsWith("SCHEDULE") -> NotificationDestination.SCHEDULE
                pushType.startsWith("CHAT") -> NotificationDestination.CHAT
                else -> null
            }
            if (mappedDestination != null) {
                return NotificationLaunchTarget(
                    destination = mappedDestination,
                    homeworkId = if (mappedDestination == NotificationDestination.HOMEWORK) safeExtraHw else null,
                    groupId = safeExtraGroup
                )
            }
        }

        if (safeExtraHw != null) {
            return NotificationLaunchTarget(
                destination = NotificationDestination.HOMEWORK,
                homeworkId = safeExtraHw,
                groupId = safeExtraGroup
            )
        }

        return null
    }
}
