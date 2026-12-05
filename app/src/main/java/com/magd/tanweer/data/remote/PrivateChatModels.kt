package com.magd.tanweer.data.remote

import com.magd.tanweer.data.model.ApiError
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class PrivateChatContactsResponse(
    val success: Boolean = false,
    val contacts: List<PrivateChatContact> = emptyList(),
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class PrivateChatContact(
    @param:Json(name = "user_id") val userId: String,
    @param:Json(name = "full_name") val fullName: String,
    @param:Json(name = "grade_id") val gradeId: Int? = null,
    @param:Json(name = "section_id") val sectionId: String? = null
)

@JsonClass(generateAdapter = true)
data class CreatePrivateConversationRequest(val targetUserId: String)

@JsonClass(generateAdapter = true)
data class PrivateConversationIdentity(val id: String)

@JsonClass(generateAdapter = true)
data class CreatePrivateConversationResponse(
    val success: Boolean = false,
    val conversation: PrivateConversationIdentity? = null,
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class PrivateConversationsResponse(
    val success: Boolean = false,
    val conversations: List<PrivateConversationItem> = emptyList(),
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class PrivateConversationItem(
    val id: String,
    @param:Json(name = "peer_user_id") val peerUserId: String,
    @param:Json(name = "peer_name") val peerName: String,
    @param:Json(name = "last_message") val lastMessage: String? = null,
    @param:Json(name = "last_message_at") val lastMessageAt: Long? = null,
    @param:Json(name = "unread_count") val unreadCount: Int = 0,
    @param:Json(name = "muted_until") val mutedUntil: Long? = null,
    @param:Json(name = "archived_at") val archivedAt: Long? = null,
    @param:Json(name = "notifications_enabled") val notificationsEnabled: Int = 1,
    @param:Json(name = "blocked_by_me") val blockedByMe: Int = 0,
    @param:Json(name = "blocked_by_peer") val blockedByPeer: Int = 0,
    @param:Json(name = "created_at") val createdAt: Long? = null,
    @param:Json(name = "updated_at") val updatedAt: Long? = null
)

@JsonClass(generateAdapter = true)
data class PrivateChatMessagesResponse(
    val success: Boolean = false,
    val messages: List<PrivateChatMessageItem> = emptyList(),
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class PrivateChatMessageItem(
    val id: String,
    @param:Json(name = "conversation_id") val conversationId: String,
    @param:Json(name = "sender_id") val senderId: String,
    val body: String,
    @param:Json(name = "client_nonce") val clientNonce: String,
    @param:Json(name = "created_at") val createdAt: Long,
    @param:Json(name = "edited_at") val editedAt: Long? = null,
    @param:Json(name = "deleted_at") val deletedAt: Long? = null,
    @param:Json(name = "delivered_at") val deliveredAt: Long? = null,
    @param:Json(name = "read_at") val readAt: Long? = null,
    @param:Json(name = "attachment_id") val attachmentId: String? = null,
    @param:Json(name = "attachment_file_name") val attachmentFileName: String? = null,
    @param:Json(name = "attachment_mime_type") val attachmentMimeType: String? = null,
    @param:Json(name = "attachment_file_size") val attachmentFileSize: Long? = null
)

@JsonClass(generateAdapter = true)
data class PrivateChatSearchResponse(
    val success: Boolean = false,
    val results: List<PrivateChatSearchResult> = emptyList()
)

@JsonClass(generateAdapter = true)
data class PrivateChatSearchResult(
    val id: String,
    @param:Json(name = "conversation_id") val conversationId: String,
    @param:Json(name = "sender_id") val senderId: String,
    val body: String,
    @param:Json(name = "created_at") val createdAt: Long,
    @param:Json(name = "peer_name") val peerName: String
)

@JsonClass(generateAdapter = true)
data class PrivateChatAttachmentDeleteResponse(
    val success: Boolean = false,
    val deleted: Boolean = false,
    val messageId: String? = null,
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class PrivateChatUnreadResponse(
    val success: Boolean = false,
    val markedUnread: Boolean = false,
    val updatedReceipts: Int = 0
)

@JsonClass(generateAdapter = true)
data class SendPrivateMessageRequest(val text: String, val clientNonce: String)

@JsonClass(generateAdapter = true)
data class SendPrivateMessageResponse(
    val success: Boolean = false,
    val message: PrivateChatMessageItem? = null,
    val duplicate: Boolean = false,
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class MarkPrivateConversationReadResponse(
    val success: Boolean = false,
    val readAt: Long? = null,
    val updatedReceipts: Int = 0,
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class UpdatePrivateConversationSettingsRequest(
    val mutedUntil: Long? = null,
    val clearMute: Boolean? = null,
    val archived: Boolean? = null,
    val notificationsEnabled: Boolean? = null
)

@JsonClass(generateAdapter = true)
data class PrivateConversationSettingsResponse(
    val success: Boolean = false,
    val settings: PrivateConversationSettings? = null,
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class PrivateConversationSettings(
    val mutedUntil: Long? = null,
    val archivedAt: Long? = null,
    val notificationsEnabled: Boolean = true
)

@JsonClass(generateAdapter = true)
data class ReportPrivateMessageRequest(
    val reasonCode: String,
    val details: String? = null
)

@JsonClass(generateAdapter = true)
data class PrivateMessageReportResponse(
    val success: Boolean = false,
    val reportId: String? = null,
    val duplicate: Boolean = false,
    val error: ApiError? = null
)
