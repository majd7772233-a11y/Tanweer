package com.magd.tanweer.data.notifications

import android.util.Log
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * Receives Firebase Cloud Messaging push events and token rotations.
 * Converts remote data payloads into localized Android notifications with deep links.
 */
class TanweerFirebaseMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d(TAG, "Received refreshed FCM token")
        PushTokenSyncManager.onNewTokenReceived(applicationContext, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val data = message.data
        val title = message.notification?.title?.takeIf { it.isNotBlank() }
            ?: data["title"]?.takeIf { it.isNotBlank() }
            ?: return
        val body = message.notification?.body?.takeIf { it.isNotBlank() }
            ?: data["body"]?.takeIf { it.isNotBlank() }
            .orEmpty()

        val type = data["type"]?.trim().orEmpty()
        val homeworkId = data["homeworkId"]?.trim()?.takeIf { it.isNotEmpty() }
        val groupId = data["groupId"]?.trim()?.takeIf { it.isNotEmpty() }
        val deepLink = data["deepLink"]?.trim()?.takeIf { it.isNotEmpty() }
        val notificationId = data["notificationId"]?.trim()?.takeIf { it.isNotEmpty() }
        val channelId = data["channelId"]?.trim()?.takeIf { it.isNotEmpty() }

        TanweerNotificationManager.showRemotePushNotification(
            context = applicationContext,
            title = title,
            body = body,
            type = type,
            homeworkId = homeworkId,
            groupId = groupId,
            deepLink = deepLink,
            notificationId = notificationId,
            channelIdOverride = channelId
        )
    }

    override fun onDeletedMessages() {
        super.onDeletedMessages()
        Log.w(TAG, "FCM deleted pending messages; marking state for full server resync")
        PushTokenSyncManager.markRemoteMessagesDeletedPendingResync(applicationContext)
    }

    companion object {
        private const val TAG = "TanweerFcmService"
    }
}
