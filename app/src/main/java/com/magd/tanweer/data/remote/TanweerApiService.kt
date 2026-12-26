package com.magd.tanweer.data.remote

import com.magd.tanweer.util.isTanweerApiOrigin
import com.magd.tanweer.util.buildApiSessionHeaders

import com.magd.tanweer.BuildConfig
import com.magd.tanweer.data.model.*
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.Interceptor
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.ResponseBody
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.*
import java.util.concurrent.TimeUnit

@JsonClass(generateAdapter = true)
data class RegisterRequest(
    val phoneNumber: String,
    val password: String,
    val fullName: String,
    val gradeId: Int,
    val sectionId: String,
    val email: String? = null,
    val deviceId: String? = null,
    val platform: String = "Android",
    val appVersion: String = BuildConfig.VERSION_NAME
)

@JsonClass(generateAdapter = true)
data class LoginRequest(
    val phoneNumber: String,
    val password: String,
    val deviceId: String? = null,
    val platform: String = "Android",
    val appVersion: String = BuildConfig.VERSION_NAME
)

@JsonClass(generateAdapter = true)
data class RecoveryLoginRequest(
    val recoveryCode: String,
    val deviceId: String? = null,
    val platform: String = "Android",
    val appVersion: String = BuildConfig.VERSION_NAME
)

@JsonClass(generateAdapter = true)
data class UpdateProfileRequest(
    val fullName: String? = null,
    val gradeId: Int? = null,
    val sectionId: String? = null
)

@JsonClass(generateAdapter = true)
data class UpdateLanguageRequest(
    val language: String
)

@JsonClass(generateAdapter = true)
data class ToggleCompletionRequest(
    val isCompleted: Boolean? = null
)

@JsonClass(generateAdapter = true)
data class GroupsResponse(
    val success: Boolean,
    val myGroups: List<GroupItem> = emptyList(),
    val discoverGroups: List<GroupItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class ScheduleResponse(
    val success: Boolean,
    val slots: List<ScheduleSlot> = emptyList()
)

@JsonClass(generateAdapter = true)
data class CreateScheduleSlotRequest(
    val dayOfWeek: Int,
    val slotOrder: Int,
    val subjectId: String,
    val subjectName: String,
    val subjectIcon: String,
    val colorHex: String? = null,
    val startTime: String? = null,
    val endTime: String? = null
)

@JsonClass(generateAdapter = true)
data class ScheduleProposalRequest(
    val groupId: String,
    val dayOfWeek: Int,
    val slotOrder: Int,
    val oldSubjectId: String?,
    val newSubjectId: String,
    val reason: String
)

@JsonClass(generateAdapter = true)
data class CalendarOverviewResponse(
    val success: Boolean,
    val contentsByDate: List<DateCountItem> = emptyList(),
    val exams: List<ExamItem> = emptyList(),
    val events: List<SchoolEventItem> = emptyList(),
    val homeworks: List<HomeworkItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class DateCountItem(
    val date: String,
    val count: Int
)

@JsonClass(generateAdapter = true)
data class DayDetailResponse(
    val success: Boolean,
    val date: String,
    val contents: List<ContentItem> = emptyList(),
    val homeworks: List<HomeworkItem> = emptyList(),
    val exams: List<ExamItem> = emptyList(),
    val events: List<SchoolEventItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class CreateContentRequest(
    val id: String? = null,
    val groupId: String,
    val studyDate: String,
    val subjectId: String,
    val type: String = "LESSON",
    val title: String,
    val description: String? = null,
    val media: List<MediaItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class CreateHomeworkRequest(
    val id: String? = null,
    val groupId: String,
    val studyDate: String,
    val dueDate: String,
    val subjectId: String,
    val title: String,
    val details: String? = null,
    val pageNumbers: String? = null,
    val questionNumbers: String? = null,
    val taskType: String = "HOMEWORK",
    val mediaUrls: List<String> = emptyList(),
    val isOfficial: Boolean = false
)

@JsonClass(generateAdapter = true)
data class CreateExamRequest(
    val id: String? = null,
    val groupId: String,
    val examDate: String,
    val subjectId: String,
    val title: String,
    val requiredChapters: String? = null,
    val notes: String? = null,
    val examType: String = "MONTHLY",
    val isOfficial: Boolean = false
)

@JsonClass(generateAdapter = true)
data class ToggleExamCompletionResponse(
    val success: Boolean,
    val isCompleted: Boolean,
    val message: String? = null
)

@JsonClass(generateAdapter = true)
data class CreateEventRequest(
    val id: String? = null,
    val groupId: String,
    val eventDate: String,
    val timeStr: String? = null,
    val title: String,
    val description: String? = null,
    val category: String = "ACTIVITY",
    val location: String? = null
)

@JsonClass(generateAdapter = true)
data class UpdateContentRequest(
    val title: String? = null,
    val description: String? = null,
    val type: String? = null
)

@JsonClass(generateAdapter = true)
data class UpdateHomeworkRequest(
    val dueDate: String? = null,
    val title: String? = null,
    val details: String? = null,
    val pageNumbers: String? = null,
    val questionNumbers: String? = null,
    val isOfficial: Boolean? = null
)

@JsonClass(generateAdapter = true)
data class UpdateExamRequest(
    val examDate: String? = null,
    val subjectId: String? = null,
    val title: String? = null,
    val requiredChapters: String? = null,
    val notes: String? = null,
    val isOfficial: Boolean? = null,
    val examType: String? = null
)

@JsonClass(generateAdapter = true)
data class UpdateEventRequest(
    val eventDate: String? = null,
    val timeStr: String? = null,
    val title: String? = null,
    val description: String? = null,
    val category: String? = null,
    val location: String? = null,
    val isOfficial: Boolean? = null
)

@JsonClass(generateAdapter = true)
data class HomeworksResponse(
    val success: Boolean,
    val homeworks: List<HomeworkItem> = emptyList(),
    val totalCount: Int? = null
)

@JsonClass(generateAdapter = true)
data class ExamsResponse(
    val success: Boolean,
    val exams: List<ExamItem> = emptyList(),
    val totalCount: Int? = null
)

@JsonClass(generateAdapter = true)
data class EventsResponse(
    val success: Boolean,
    val events: List<SchoolEventItem> = emptyList(),
    val totalCount: Int? = null
)

@JsonClass(generateAdapter = true)
data class IssuesResponse(
    val success: Boolean,
    val issues: List<IssueItem> = emptyList(),
    val totalCount: Int? = null
)

@JsonClass(generateAdapter = true)
data class IssueDetailResponse(
    val success: Boolean,
    val issue: IssueItem,
    val comments: List<IssueCommentItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class CreateIssueRequest(
    val id: String? = null,
    val groupId: String,
    val subjectId: String? = null,
    val homeworkId: String? = null,
    val examId: String? = null,
    val title: String,
    val description: String? = null
)

@JsonClass(generateAdapter = true)
data class AddCommentRequest(
    val id: String? = null,
    val comment: String
)

@JsonClass(generateAdapter = true)
data class PostMessageRequest(
    val id: String? = null,
    val text: String,
    val replyToMessageId: String? = null,
    val mentionUserIds: List<String> = emptyList()
)

@JsonClass(generateAdapter = true)
data class EditGroupMessageRequest(val text: String)

@JsonClass(generateAdapter = true)
data class SetChatReactionRequest(val emoji: String, val active: Boolean)

@JsonClass(generateAdapter = true)
data class UpdateChatSettingsRequest(
    val readReceiptsEnabled: Boolean? = null,
    val notificationsEnabled: Boolean? = null,
    val quietHoursEnabled: Boolean? = null,
    val quietHoursStartMinute: Int? = null,
    val quietHoursEndMinute: Int? = null,
    val timeZone: String? = null
)

@JsonClass(generateAdapter = true)
data class ChatSettingsResponse(
    val success: Boolean = false,
    val settingsConfigured: Boolean = false,
    val readReceiptsEnabled: Boolean = true,
    val notificationsEnabled: Boolean = true,
    val quietHoursEnabled: Boolean = false,
    val quietHoursStartMinute: Int = 1320,
    val quietHoursEndMinute: Int = 420,
    val timeZone: String = "UTC",
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class GroupMessageEditItem(
    val id: String,
    val previousText: String,
    val updatedText: String,
    val editedAt: Long,
    val actorId: String,
    val actorName: String
)

@JsonClass(generateAdapter = true)
data class SetChatMessagePinRequest(val pinned: Boolean)

@JsonClass(generateAdapter = true)
data class SetChatMessagePinResponse(
    val success: Boolean = false,
    val isPinned: Boolean = false,
    val unchanged: Boolean = false,
    val pinnedAt: Long? = null,
    val error: ApiError? = null
)
@JsonClass(generateAdapter = true)
data class GroupMessagePinsResponse(
    val success: Boolean = false,
    val groupId: String = "",
    val count: Int = 0,
    val maxPins: Int = 5,
    val pins: List<ChatMessageItem> = emptyList()
)
@JsonClass(generateAdapter = true)
data class GroupMessageEditsResponse(
    val success: Boolean = false,
    val messageId: String = "",
    val edits: List<GroupMessageEditItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class SubmitCorrectionRequest(
    val fieldName: String,
    val originalValue: String,
    val proposedValue: String,
    val reason: String? = null
)

@JsonClass(generateAdapter = true)
data class ChatMessagesResponse(
    val success: Boolean,
    val messages: List<ChatMessageItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class GroupChatSearchCursor(
    val beforeTimestamp: Long,
    val beforeId: String
)

@JsonClass(generateAdapter = true)
data class GroupChatSearchResponse(
    val success: Boolean = false,
    val groupId: String = "",
    val query: String = "",
    val results: List<ChatMessageItem> = emptyList(),
    val nextCursor: GroupChatSearchCursor? = null
)
@JsonClass(generateAdapter = true)
data class GroupChatAttachmentResponse(
    val success: Boolean = false,
    val duplicate: Boolean = false,
    val message: ChatMessageItem? = null,
    val error: ApiError? = null
)
/** HTTP acknowledgement returned after the Worker persists a group chat message. */
@JsonClass(generateAdapter = true)
data class PostGroupMessageResponse(
    val success: Boolean = false,
    val message: ChatMessageItem? = null,
    val error: ApiError? = null
) {
    fun confirmsMessage(expectedId: String, expectedGroupId: String, expectedText: String): Boolean =
        success && message?.let { ack ->
            ack.id == expectedId &&
                ack.groupId == expectedGroupId &&
                ack.text == expectedText.trim() &&
                ack.status in setOf("SENT", "SENT_TO_SERVER", "DELIVERED_TO_ALL", "READ_BY_ALL")
        } == true
}

@JsonClass(generateAdapter = true)
data class DeleteGroupMessageResponse(
    val success: Boolean = false,
    val groupId: String? = null,
    val messageId: String? = null,
    val deletedAt: Long? = null,
    val message: String? = null,
    val error: ApiError? = null
) {
    fun confirmsDeletion(expectedMessageId: String, expectedGroupId: String): Boolean =
        success && messageId == expectedMessageId && groupId == expectedGroupId
}

@JsonClass(generateAdapter = true)
data class ContentsResponse(
    val success: Boolean = true,
    val contents: List<ContentItem> = emptyList(),
    val totalCount: Int = 0
)

@JsonClass(generateAdapter = true)
data class BooksResponse(
    val success: Boolean,
    val books: List<BookItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class SystemVersionResponse(
    val success: Boolean = true,
    val currentVersion: String,
    val versionCode: Int,
    val minSupportedVersion: String? = null,
    val minSupportedVersionCode: Int = 1,
    val isUpdateRequired: Boolean = false,
    val releaseDate: String? = null,
    val changelog: List<String> = emptyList(),
    val downloadUrl: String? = null,
    val sha256: String? = null,
    val dataGeneration: String? = null
)

@JsonClass(generateAdapter = true)
data class GenericResponse(
    val success: Boolean,
    val message: String? = null,
    val status: String? = null,
    val isCompleted: Boolean? = null,
    val isDuplicate: Boolean? = null,
    val contentId: String? = null,
    val homeworkId: String? = null,
    val examId: String? = null,
    val eventId: String? = null,
    val issueId: String? = null,
    val commentId: String? = null,
    val isTeacherAnswer: Boolean? = null,
    val id: String? = null,
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class UploadMediaResponse(
    val success: Boolean,
    val id: String? = null,
    val url: String? = null,
    val relativeUrl: String? = null,
    val fileSize: Int? = null,
    val mimeType: String? = null,
    val checksum: String? = null,
    val message: String? = null,
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class ProfileResponse(
    val success: Boolean,
    val message: String? = null,
    val user: User? = null
)

@JsonClass(generateAdapter = true)
data class RegisteredDevice(
    val deviceId: String,
    val platform: String = "Android",
    val appVersion: String = "",
    val lastSeen: Long = 0L,
    val connectedAt: Long = 0L,
    val isCurrent: Boolean = false
)

@JsonClass(generateAdapter = true)
data class RegisteredDevicesResponse(
    val success: Boolean,
    val maxActiveDevices: Int = 3,
    val activeDevicesCount: Int = 0,
    val devices: List<RegisteredDevice> = emptyList(),
    val message: String? = null,
    val error: ApiError? = null
)

interface TanweerApiService {

    @POST("api/v1/auth/register")
    suspend fun register(
        @Body req: RegisterRequest,
        @Header("Idempotency-Key") idempotencyKey: String? = null
    ): Response<AuthResponse>

    @POST("api/v1/auth/login")
    suspend fun login(@Body req: LoginRequest): Response<AuthResponse>

    @POST("api/v1/auth/recovery-login")
    suspend fun loginWithRecoveryCode(@Body req: RecoveryLoginRequest): Response<AuthResponse>

    @GET("api/v1/auth/devices")
    suspend fun getRegisteredDevices(): Response<RegisteredDevicesResponse>

    @DELETE("api/v1/auth/devices/{deviceId}")
    suspend fun revokeRegisteredDevice(@Path("deviceId") deviceId: String): Response<GenericResponse>

    @POST("api/v1/auth/logout")
    suspend fun logoutCurrentDevice(): Response<GenericResponse>

    @GET("api/v1/me")
    suspend fun getProfile(): Response<ProfileResponse>

    @POST("api/v1/profile")
    suspend fun updateProfile(@Body req: UpdateProfileRequest): Response<ProfileResponse>

    @PATCH("api/v1/me/language")
    suspend fun updateMyLanguage(@Body req: UpdateLanguageRequest): Response<GenericResponse>

    @POST("api/v1/profile-change-requests")
    suspend fun submitProfileChangeRequest(
        @Body req: com.magd.tanweer.data.model.ProfileChangeRequestBody
    ): Response<com.magd.tanweer.data.model.ProfileChangeSubmitResponse>

    @GET("api/v1/profile-change-requests/my")
    suspend fun getMyProfileChangeRequests(): Response<com.magd.tanweer.data.model.ProfileChangeRequestsResponse>

    @GET("api/v1/profile-change-requests/inbox")
    suspend fun getProfileChangeInbox(): Response<com.magd.tanweer.data.model.ProfileChangeRequestsResponse>

    @POST("api/v1/profile-change-requests/{id}/decision")
    suspend fun decideProfileChangeRequest(
        @Path("id") requestId: String,
        @Body req: com.magd.tanweer.data.model.ProfileChangeDecisionRequest
    ): Response<GenericResponse>

    @POST("api/v1/bug-reports")
    suspend fun createBugReport(
        @Body req: com.magd.tanweer.data.model.CreateBugReportRequest
    ): Response<com.magd.tanweer.data.model.BugReportSubmitResponse>

    @GET("api/v1/bug-reports/my")
    suspend fun getMyBugReports(): Response<com.magd.tanweer.data.model.BugReportsResponse>

    @POST("api/v1/me/recovery-code")
    suspend fun generateMyRecoveryCode(): Response<RecoveryCodeResponse>

    @GET("api/v1/notifications")
    suspend fun getMyNotifications(@Query("archived") archived: Boolean = false): Response<NotificationsResponse>

    @POST("api/v1/notifications/{id}/read")
    suspend fun markMyNotificationRead(@Path("id") notificationId: String): Response<NotificationMutationResponse>

    @POST("api/v1/notifications/{id}/archive")
    suspend fun archiveMyNotification(@Path("id") notificationId: String): Response<NotificationMutationResponse>

    @POST("api/v1/notifications/{id}/restore")
    suspend fun restoreMyNotification(@Path("id") notificationId: String): Response<NotificationMutationResponse>

    @GET("api/v1/groups")
    suspend fun getGroups(): Response<GroupsResponse>

    @POST("api/v1/groups/{id}/join-request")
    suspend fun joinGroupRequest(
        @Path("id") groupId: String,
        @Body req: com.magd.tanweer.data.model.JoinGroupBody = com.magd.tanweer.data.model.JoinGroupBody()
    ): Response<GenericResponse>

    @POST("api/v1/groups/{id}/leave")
    suspend fun leaveGroup(@Path("id") groupId: String): Response<GenericResponse>

    @POST("api/v1/groups")
    suspend fun createPublicGroup(
        @Body req: com.magd.tanweer.data.model.CreateGroupRequest
    ): Response<GenericResponse>

    @GET("api/v1/groups/{id}/messages")
    suspend fun getGroupMessages(@Path("id") groupId: String): Response<ChatMessagesResponse>

    @GET("api/v1/groups/{groupId}/messages/search")
    suspend fun searchGroupChatMessages(
        @Path("groupId") groupId: String,
        @Query("q") query: String,
        @Query("senderId") senderId: String? = null,
        @Query("from") from: Long? = null,
        @Query("to") to: Long? = null,
        @Query("beforeTimestamp") beforeTimestamp: Long? = null,
        @Query("beforeId") beforeId: String? = null,
        @Query("limit") limit: Int = 25
    ): Response<GroupChatSearchResponse>
    @GET("api/v1/groups/{groupId}/topics")
    suspend fun getGroupChatTopics(@Path("groupId") groupId: String): Response<GroupChatTopicsResponse>

    @POST("api/v1/groups/{groupId}/topics")
    suspend fun createGroupChatTopic(
        @Path("groupId") groupId: String,
        @Body request: CreateGroupChatTopicRequest
    ): Response<CreateGroupChatTopicResponse>

    @GET("api/v1/groups/{groupId}/topics/{topicId}/messages")
    suspend fun getGroupChatTopicMessages(
        @Path("groupId") groupId: String,
        @Path("topicId") topicId: String
    ): Response<GroupChatTopicMessagesResponse>

    @POST("api/v1/groups/{groupId}/topics/{topicId}/messages")
    suspend fun postGroupChatTopicMessage(
        @Path("groupId") groupId: String,
        @Path("topicId") topicId: String,
        @Body request: PostMessageRequest
    ): Response<PostGroupMessageResponse>

    @POST("api/v1/groups/{groupId}/topics/{topicId}/close")
    suspend fun closeGroupChatTopic(
        @Path("groupId") groupId: String,
        @Path("topicId") topicId: String
    ): Response<GenericResponse>

    @GET("api/v1/groups/{groupId}/polls")
    suspend fun getGroupChatPolls(@Path("groupId") groupId: String): Response<GroupChatPollsResponse>

    @POST("api/v1/groups/{groupId}/polls")
    suspend fun createGroupChatPoll(
        @Path("groupId") groupId: String,
        @Body request: CreateGroupChatPollRequest
    ): Response<CreateGroupChatPollResponse>

    @POST("api/v1/groups/{groupId}/polls/{pollId}/vote")
    suspend fun voteGroupChatPoll(
        @Path("groupId") groupId: String,
        @Path("pollId") pollId: String,
        @Body request: VoteGroupChatPollRequest
    ): Response<GenericResponse>

    @POST("api/v1/groups/{groupId}/polls/{pollId}/close")
    suspend fun closeGroupChatPoll(
        @Path("groupId") groupId: String,
        @Path("pollId") pollId: String
    ): Response<GenericResponse>

    @POST("api/v1/groups/{id}/messages")
    suspend fun postGroupMessage(
        @Path("id") groupId: String,
        @Body req: PostMessageRequest
    ): Response<PostGroupMessageResponse>

    @Multipart
    @POST("api/v1/groups/{id}/attachments")
    suspend fun uploadGroupChatAttachment(
        @Path("id") groupId: String,
        @Part file: MultipartBody.Part,
        @Part("clientNonce") clientNonce: RequestBody,
        @Part("durationMs") durationMs: RequestBody? = null
    ): Response<GroupChatAttachmentResponse>

    @GET("api/v1/groups/{groupId}/attachments/{attachmentId}")
    suspend fun downloadGroupChatAttachment(
        @Path("groupId") groupId: String,
        @Path("attachmentId") attachmentId: String
    ): Response<ResponseBody>
    @DELETE("api/v1/groups/{groupId}/messages/{messageId}")
    suspend fun deleteGroupMessage(
        @Path("groupId") groupId: String,
        @Path("messageId") messageId: String
    ): Response<DeleteGroupMessageResponse>
    @PATCH("api/v1/groups/{groupId}/messages/{messageId}")
    suspend fun editGroupMessage(
        @Path("groupId") groupId: String,
        @Path("messageId") messageId: String,
        @Body request: EditGroupMessageRequest
    ): Response<GenericResponse>

    @POST("api/v1/groups/{groupId}/messages/{messageId}/reactions")
    suspend fun toggleGroupMessageReaction(
        @Path("groupId") groupId: String,
        @Path("messageId") messageId: String,
        @Body request: SetChatReactionRequest
    ): Response<GenericResponse>

    @GET("api/v1/groups/{groupId}/messages/pins")
    suspend fun getGroupMessagePins(
        @Path("groupId") groupId: String
    ): Response<GroupMessagePinsResponse>
    @POST("api/v1/groups/{groupId}/messages/{messageId}/pin")
    suspend fun setGroupMessagePin(
        @Path("groupId") groupId: String,
        @Path("messageId") messageId: String,
        @Body request: SetChatMessagePinRequest
    ): Response<SetChatMessagePinResponse>
    @GET("api/v1/groups/{groupId}/messages/{messageId}/edits")
    suspend fun getGroupMessageEdits(
        @Path("groupId") groupId: String,
        @Path("messageId") messageId: String
    ): Response<GroupMessageEditsResponse>

    // Private one-to-one messaging is intentionally independent from group chat.
    @GET("api/v1/chat/private/contacts")
    suspend fun getPrivateChatContacts(): Response<PrivateChatContactsResponse>

    @GET("api/v1/chat/private/search")
    suspend fun searchPrivateMessages(
        @Query("q") query: String,
        @Query("conversationId") conversationId: String? = null
    ): Response<PrivateChatSearchResponse>

    @GET("api/v1/chat/private/conversations")
    suspend fun getPrivateConversations(
        @Query("archived") archived: Boolean = false
    ): Response<PrivateConversationsResponse>

    @POST("api/v1/chat/private/conversations")
    suspend fun createPrivateConversation(
        @Body request: CreatePrivateConversationRequest
    ): Response<CreatePrivateConversationResponse>

    @GET("api/v1/chat/private/conversations/{conversationId}/messages")
    suspend fun getPrivateMessages(
        @Path("conversationId") conversationId: String
    ): Response<PrivateChatMessagesResponse>

    @POST("api/v1/chat/private/conversations/{conversationId}/messages")
    suspend fun sendPrivateMessage(
        @Path("conversationId") conversationId: String,
        @Body request: SendPrivateMessageRequest
    ): Response<SendPrivateMessageResponse>

    @Multipart
    @POST("api/v1/chat/private/conversations/{conversationId}/attachments")
    suspend fun uploadPrivateChatAttachment(
        @Path("conversationId") conversationId: String,
        @Part file: MultipartBody.Part,
        @Part("clientNonce") clientNonce: RequestBody
    ): Response<SendPrivateMessageResponse>

    @GET("api/v1/chat/private/attachments/{attachmentId}")
    suspend fun downloadPrivateChatAttachment(
        @Path("attachmentId") attachmentId: String
    ): Response<ResponseBody>

    @DELETE("api/v1/chat/private/attachments/{attachmentId}")
    suspend fun deletePrivateChatAttachment(
        @Path("attachmentId") attachmentId: String
    ): Response<PrivateChatAttachmentDeleteResponse>

    @POST("api/v1/chat/private/conversations/{conversationId}/read")
    suspend fun markPrivateConversationRead(
        @Path("conversationId") conversationId: String
    ): Response<MarkPrivateConversationReadResponse>

    @POST("api/v1/chat/private/conversations/{conversationId}/unread")
    suspend fun markPrivateConversationUnread(
        @Path("conversationId") conversationId: String
    ): Response<PrivateChatUnreadResponse>

    @POST("api/v1/chat/private/messages/{messageId}/delivered")
    suspend fun markPrivateMessageDelivered(
        @Path("messageId") messageId: String
    ): Response<GenericResponse>

    @PATCH("api/v1/chat/private/conversations/{conversationId}/settings")
    suspend fun updatePrivateConversationSettings(
        @Path("conversationId") conversationId: String,
        @Body request: UpdatePrivateConversationSettingsRequest
    ): Response<PrivateConversationSettingsResponse>

    @POST("api/v1/chat/private/users/{targetUserId}/block")
    suspend fun blockPrivateUser(
        @Path("targetUserId") targetUserId: String
    ): Response<GenericResponse>

    @HTTP(method = "DELETE", path = "api/v1/chat/private/users/{targetUserId}/block", hasBody = false)
    suspend fun unblockPrivateUser(
        @Path("targetUserId") targetUserId: String
    ): Response<GenericResponse>

    @POST("api/v1/chat/private/messages/{messageId}/report")
    suspend fun reportPrivateMessage(
        @Path("messageId") messageId: String,
        @Body request: ReportPrivateMessageRequest
    ): Response<PrivateMessageReportResponse>

    @GET("api/v1/chat/settings")
    suspend fun getChatSettings(): Response<ChatSettingsResponse>

    @PATCH("api/v1/chat/settings")
    suspend fun updateChatSettings(@Body request: UpdateChatSettingsRequest): Response<ChatSettingsResponse>

    @GET("api/v1/schedule/{groupId}")
    suspend fun getSchedule(@Path("groupId") groupId: String): Response<com.magd.tanweer.data.model.ScheduleResponse>

    @POST("api/v1/schedule/{groupId}/slots")
    suspend fun createScheduleSlot(
        @Path("groupId") groupId: String,
        @Body req: CreateScheduleSlotRequest
    ): Response<GenericResponse>

    @POST("api/v1/schedule/{groupId}/batch")
    suspend fun saveScheduleBatch(
        @Path("groupId") groupId: String,
        @Body req: com.magd.tanweer.data.model.BatchScheduleRequest
    ): Response<GenericResponse>

    @DELETE("api/v1/schedule/{groupId}/slots/{dayOfWeek}/{slotOrder}")
    suspend fun deleteScheduleSlot(
        @Path("groupId") groupId: String,
        @Path("dayOfWeek") dayOfWeek: Int,
        @Path("slotOrder") slotOrder: Int
    ): Response<GenericResponse>

    @GET("api/v1/schedule/{groupId}/proposals")
    suspend fun getScheduleProposals(@Path("groupId") groupId: String): Response<com.magd.tanweer.data.model.ScheduleProposalsResponse>

    @POST("api/v1/schedule/proposals")
    suspend fun proposeScheduleChange(@Body req: ScheduleProposalRequest): Response<GenericResponse>

    @POST("api/v1/schedule/proposals/{proposalId}/vote")
    suspend fun voteScheduleProposal(
        @Path("proposalId") proposalId: String,
        @Body req: com.magd.tanweer.data.model.VoteProposalRequest
    ): Response<GenericResponse>

    @POST("api/v1/schedule/proposals/{proposalId}/approve")
    suspend fun approveScheduleProposal(@Path("proposalId") proposalId: String): Response<GenericResponse>

    @POST("api/v1/schedule/proposals/{proposalId}/reject")
    suspend fun rejectScheduleProposal(@Path("proposalId") proposalId: String): Response<GenericResponse>

    @GET("api/v1/schedule/{groupId}/versions")
    suspend fun getScheduleVersions(@Path("groupId") groupId: String): Response<com.magd.tanweer.data.model.ScheduleVersionsResponse>

    @GET("api/v1/groups/{groupId}/members")
    suspend fun getGroupMembers(@Path("groupId") groupId: String): Response<com.magd.tanweer.data.model.GroupMembersResponse>

    @PATCH("api/v1/groups/{groupId}/metadata")
    suspend fun updateGroupMetadata(
        @Path("groupId") groupId: String,
        @Body request: UpdateGroupMetadataRequest
    ): Response<GenericResponse>

    @POST("api/v1/groups/{groupId}/members/{userId}/role")
    suspend fun updateGroupMemberRole(
        @Path("groupId") groupId: String,
        @Path("userId") userId: String,
        @Body req: com.magd.tanweer.data.model.UpdateMemberRoleRequest
    ): Response<GenericResponse>

    @POST("api/v1/groups/{groupId}/members/{userId}/remove")
    suspend fun removeGroupMember(
        @Path("groupId") groupId: String,
        @Path("userId") userId: String
    ): Response<GenericResponse>

    @POST("api/v1/groups/{groupId}/members/{userId}/ban")
    suspend fun banGroupMember(
        @Path("groupId") groupId: String,
        @Path("userId") userId: String
    ): Response<GenericResponse>

    @POST("api/v1/groups/{groupId}/requests/{userId}/approve")
    suspend fun approveGroupJoinRequest(
        @Path("groupId") groupId: String,
        @Path("userId") userId: String
    ): Response<GenericResponse>

    @POST("api/v1/groups/{groupId}/requests/{userId}/reject")
    suspend fun rejectGroupJoinRequest(
        @Path("groupId") groupId: String,
        @Path("userId") userId: String
    ): Response<GenericResponse>

    @POST("api/v1/role-requests")
    suspend fun submitRoleRequest(@Body req: com.magd.tanweer.data.model.SubmitRoleUpgradeRequest): Response<com.magd.tanweer.data.model.SubmitRoleUpgradeResponse>

    @GET("api/v1/role-requests/my")
    suspend fun getMyRoleRequests(): Response<com.magd.tanweer.data.model.MyRoleRequestsResponse>

    @POST("api/v1/role-requests/redeem")
    suspend fun redeemRoleCode(@Body req: com.magd.tanweer.data.model.RedeemRoleCodeRequest): Response<com.magd.tanweer.data.model.RedeemRoleCodeResponse>

    @GET("api/v1/calendar")
    suspend fun getCalendar(
        @Query("groupId") groupId: String,
        @Query("month") month: String
    ): Response<CalendarOverviewResponse>

    @GET("api/v1/day/{date}")
    suspend fun getDayDetail(
        @Path("date") date: String,
        @Query("groupId") groupId: String
    ): Response<DayDetailResponse>

    @Multipart
    @POST("api/v1/media/upload")
    suspend fun uploadMedia(
        @Part file: MultipartBody.Part
    ): Response<UploadMediaResponse>

    @GET("api/v1/contents")
    suspend fun getContents(
        @Query("groupId") groupId: String
    ): Response<ContentsResponse>

    @GET("api/v1/contents/archive")
    suspend fun getAcademicArchive(): Response<ContentsResponse>

    @POST("api/v1/content")
    suspend fun createContent(@Body req: CreateContentRequest): Response<GenericResponse>

    @PATCH("api/v1/content/{id}")
    suspend fun updateContent(
        @Path("id") contentId: String,
        @Body req: UpdateContentRequest
    ): Response<GenericResponse>

    @DELETE("api/v1/content/{id}")
    suspend fun deleteContent(@Path("id") contentId: String): Response<GenericResponse>

    @POST("api/v1/content/{id}/useful")
    suspend fun voteUseful(@Path("id") contentId: String): Response<GenericResponse>

    @POST("api/v1/content/{id}/corrections")
    suspend fun submitCorrection(
        @Path("id") contentId: String,
        @Body req: SubmitCorrectionRequest
    ): Response<GenericResponse>

    @GET("api/v1/groups/{groupId}/corrections")
    suspend fun getGroupCorrections(
        @Path("groupId") groupId: String
    ): Response<com.magd.tanweer.data.model.GroupCorrectionsResponse>

    @POST("api/v1/corrections/{id}/approve")
    suspend fun approveCorrection(
        @Path("id") correctionId: String
    ): Response<GenericResponse>

    @POST("api/v1/corrections/{id}/reject")
    suspend fun rejectCorrection(
        @Path("id") correctionId: String
    ): Response<GenericResponse>

    @GET("api/v1/groups/{groupId}/decisions")
    suspend fun getCommunityDecisions(
        @Path("groupId") groupId: String
    ): Response<com.magd.tanweer.data.model.CommunityDecisionsResponse>

    @POST("api/v1/decisions/{id}/vote")
    suspend fun voteCommunityDecision(
        @Path("id") decisionId: String,
        @Body req: com.magd.tanweer.data.model.VoteDecisionRequest
    ): Response<GenericResponse>

    @GET("api/v1/attendance/me")
    suspend fun getMyAttendanceStatus(): Response<MyAttendanceStatusResponse>

    @POST("api/v1/attendance/check-in")
    suspend fun checkInAttendance(): Response<AttendanceActionResponse>

    @GET("api/v1/attendance/groups")
    suspend fun getAttendanceGroups(): Response<AttendanceGroupsResponse>

    @PATCH("api/v1/attendance/groups/{groupId}/settings")
    suspend fun updateAttendanceSetting(
        @Path("groupId") groupId: String,
        @Body request: AttendanceGroupSettingRequest
    ): Response<GenericResponse>

    @GET("api/v1/attendance/groups/{groupId}/roster")
    suspend fun getAttendanceRoster(
        @Path("groupId") groupId: String,
        @Query("from") fromDate: String,
        @Query("to") toDate: String
    ): Response<AttendanceRosterResponse>

    @PATCH("api/v1/attendance/groups/{groupId}/students/{studentId}/{attendanceDate}")
    suspend fun correctAttendanceRecord(
        @Path("groupId") groupId: String,
        @Path("studentId") studentId: String,
        @Path("attendanceDate") attendanceDate: String,
        @Body request: AttendanceCorrectionRequest
    ): Response<AttendanceActionResponse>
    @GET("api/v1/dashboards/teacher")
    suspend fun getTeacherDashboard(): Response<com.magd.tanweer.data.model.TeacherDashboardResponse>

    @GET("api/v1/dashboards/moderator")
    suspend fun getModeratorDashboard(): Response<com.magd.tanweer.data.model.ModeratorDashboardResponse>

    @GET("api/v1/dashboards/admin")
    suspend fun getAdminDashboard(): Response<com.magd.tanweer.data.model.AdminDashboardResponse>

    @PATCH("api/v1/admin/users/{userId}/status")
    suspend fun updateSchoolStudentStatus(
        @Path("userId") userId: String,
        @Body req: com.magd.tanweer.data.model.UpdateStudentStatusRequest
    ): Response<GenericResponse>

    @DELETE("api/v1/admin/students/{userId}/class-membership")
    suspend fun removeSchoolStudentFromClass(@Path("userId") userId: String): Response<GenericResponse>

    @GET("api/v1/admin/teacher-assignments/meta")
    suspend fun getAdminTeacherAssignmentsMeta(): Response<com.magd.tanweer.data.model.AdminTeacherAssignmentsMetaResponse>

    @GET("api/v1/admin/teacher-assignments")
    suspend fun getAdminTeacherAssignments(
        @Query("groupId") groupId: String? = null,
        @Query("teacherId") teacherId: String? = null
    ): Response<com.magd.tanweer.data.model.AdminTeacherAssignmentsListResponse>

    @POST("api/v1/admin/teacher-assignments")
    suspend fun createAdminTeacherAssignment(
        @Body req: com.magd.tanweer.data.model.CreateTeacherAssignmentRequest
    ): Response<com.magd.tanweer.data.model.TeacherAssignmentMutationResponse>

    @DELETE("api/v1/admin/teacher-assignments/{id}")
    suspend fun deleteAdminTeacherAssignment(
        @Path("id") assignmentId: String
    ): Response<com.magd.tanweer.data.model.TeacherAssignmentMutationResponse>

    @GET("api/v1/admin/teacher-assignments/audit-report")
    suspend fun getTeacherAssignmentsAuditReport(): Response<com.magd.tanweer.data.model.TeacherAssignmentsAuditReportResponse>

    @GET("api/v1/homeworks")
    suspend fun getHomeworks(@Query("groupId") groupId: String): Response<HomeworksResponse>

    @POST("api/v1/homeworks")
    suspend fun createHomework(@Body req: CreateHomeworkRequest): Response<GenericResponse>

    @PATCH("api/v1/homeworks/{id}")
    suspend fun updateHomework(
        @Path("id") homeworkId: String,
        @Body req: UpdateHomeworkRequest
    ): Response<GenericResponse>

    @DELETE("api/v1/homeworks/{id}")
    suspend fun deleteHomework(@Path("id") homeworkId: String): Response<GenericResponse>

    @POST("api/v1/homeworks/{id}/toggle")
    suspend fun toggleHomework(
        @Path("id") id: String,
        @Body req: ToggleCompletionRequest? = null
    ): Response<GenericResponse>

    // ==================== HOMEWORK SYSTEM V2 ENDPOINTS ====================

    @GET("api/v1/teacher/homeworks")
    suspend fun getTeacherHomeworksV2(
        @Query("groupId") groupId: String? = null,
        @Query("subjectId") subjectId: String? = null,
        @Query("status") status: String? = null
    ): Response<com.magd.tanweer.data.model.TeacherHomeworksResponse>

    @POST("api/v1/homeworks/v2")
    suspend fun createHomeworkV2(
        @Body req: com.magd.tanweer.data.model.HomeworkCreateV2WireRequest
    ): Response<com.magd.tanweer.data.model.HomeworkV2MutationResponse>

    @GET("api/v1/homeworks/v2/{id}/teacher")
    suspend fun getTeacherHomeworkDetailV2(
        @Path("id") homeworkId: String
    ): Response<com.magd.tanweer.data.model.TeacherHomeworkDetailResponse>

    @PATCH("api/v1/homeworks/v2/{id}")
    suspend fun updateHomeworkV2(
        @Path("id") homeworkId: String,
        @Body req: com.magd.tanweer.data.model.HomeworkUpdateV2WireRequest
    ): Response<com.magd.tanweer.data.model.HomeworkV2MutationResponse>

    @POST("api/v1/homeworks/v2/{id}/draft-version")
    suspend fun stageDraftVersionV2(
        @Path("id") homeworkId: String,
        @Body req: com.magd.tanweer.data.model.HomeworkUpdateV2WireRequest
    ): Response<com.magd.tanweer.data.model.HomeworkV2MutationResponse>

    @GET("api/v1/homeworks/v2/{id}/draft-version/preview")
    suspend fun previewDraftVersionV2(
        @Path("id") homeworkId: String
    ): Response<com.magd.tanweer.data.model.DraftVersionPreviewResponse>

    @POST("api/v1/homeworks/v2/{id}/draft-version/publish")
    suspend fun publishDraftVersionV2(
        @Path("id") homeworkId: String,
        @Body req: com.magd.tanweer.data.model.PublishHomeworkV2Request = com.magd.tanweer.data.model.PublishHomeworkV2Request(),
        @Header("Idempotency-Key") idempotencyKey: String? = null
    ): Response<com.magd.tanweer.data.model.HomeworkV2MutationResponse>

    @GET("api/v1/homeworks/v2/{id}/versions")
    suspend fun getHomeworkVersionsV2(
        @Path("id") homeworkId: String
    ): Response<com.magd.tanweer.data.model.HomeworkVersionsResponse>

    @DELETE("api/v1/homeworks/v2/{id}")
    suspend fun deleteHomeworkV2(
        @Path("id") homeworkId: String
    ): Response<GenericResponse>

    @POST("api/v1/homeworks/v2/{id}/publish")
    suspend fun publishHomeworkV2(
        @Path("id") homeworkId: String,
        @Body req: com.magd.tanweer.data.model.PublishHomeworkV2Request = com.magd.tanweer.data.model.PublishHomeworkV2Request(),
        @Header("Idempotency-Key") idempotencyKey: String? = null
    ): Response<com.magd.tanweer.data.model.HomeworkV2MutationResponse>

    @POST("api/v1/homeworks/v2/{id}/schedule")
    suspend fun scheduleHomeworkV2(
        @Path("id") homeworkId: String,
        @Body req: com.magd.tanweer.data.model.ScheduleHomeworkRequest
    ): Response<com.magd.tanweer.data.model.HomeworkV2MutationResponse>

    @POST("api/v1/homeworks/v2/{id}/cancel-schedule")
    suspend fun cancelHomeworkScheduleV2(
        @Path("id") homeworkId: String
    ): Response<com.magd.tanweer.data.model.HomeworkV2MutationResponse>

    @POST("api/v1/homeworks/v2/{id}/close")
    suspend fun closeHomeworkV2(
        @Path("id") homeworkId: String
    ): Response<com.magd.tanweer.data.model.HomeworkV2MutationResponse>

    @POST("api/v1/homeworks/v2/{id}/archive")
    suspend fun archiveHomeworkV2(
        @Path("id") homeworkId: String
    ): Response<com.magd.tanweer.data.model.HomeworkV2MutationResponse>

    @POST("api/v1/homeworks/v2/{id}/remind")
    suspend fun remindHomeworkV2(
        @Path("id") homeworkId: String
    ): Response<com.magd.tanweer.data.model.HomeworkV2MutationResponse>

    @GET("api/v1/homeworks/v2/{id}/submissions")
    suspend fun getHomeworkSubmissionsRosterV2(
        @Path("id") homeworkId: String,
        @Query("status") status: String? = null,
        @Query("q") query: String? = null,
        @Query("page") page: Int = 1,
        @Query("pageSize") pageSize: Int = 20
    ): Response<com.magd.tanweer.data.model.HomeworkSubmissionsRosterResponse>

    @GET("api/v1/homeworks/v2/{id}/submissions/{studentId}")
    suspend fun getStudentSubmissionDetailV2(
        @Path("id") homeworkId: String,
        @Path("studentId") studentId: String
    ): Response<com.magd.tanweer.data.model.StudentSubmissionDetailResponse>

    @POST("api/v1/homeworks/v2/{id}/submissions/{studentId}/review")
    suspend fun reviewStudentSubmissionV2(
        @Path("id") homeworkId: String,
        @Path("studentId") studentId: String,
        @Body req: com.magd.tanweer.data.model.ReviewStudentSubmissionRequest
    ): Response<com.magd.tanweer.data.model.ReviewStudentSubmissionResponse>

    @GET("api/v1/homeworks/v2/student")
    suspend fun getStudentHomeworksV2(
        @Query("groupId") groupId: String? = null,
        @Query("subjectId") subjectId: String? = null,
        @Query("status") status: String? = null,
        @Query("q") query: String? = null
    ): Response<com.magd.tanweer.data.model.StudentHomeworksV2Response>

    @GET("api/v1/homeworks/v2/{id}/student")
    suspend fun getStudentHomeworkDetailV2(
        @Path("id") homeworkId: String
    ): Response<com.magd.tanweer.data.model.StudentHomeworkDetailV2Response>

    @POST("api/v1/homeworks/v2/{id}/attempts/start")
    suspend fun startOrResumeAttemptV2(
        @Path("id") homeworkId: String
    ): Response<com.magd.tanweer.data.model.AttemptStartV2Response>

    @POST("api/v1/homeworks/v2/{id}/attempts/{attemptId}/draft")
    suspend fun saveAttemptDraftV2(
        @Path("id") homeworkId: String,
        @Path("attemptId") attemptId: String,
        @Body req: com.magd.tanweer.data.model.SaveAttemptDraftRequest
    ): Response<GenericResponse>

    @POST("api/v1/homeworks/v2/{id}/attempts/{attemptId}/submit")
    suspend fun submitAttemptV2(
        @Path("id") homeworkId: String,
        @Path("attemptId") attemptId: String,
        @Body req: com.magd.tanweer.data.model.SubmitAttemptV2Request,
        @Header("Idempotency-Key") idempotencyKey: String? = null
    ): Response<com.magd.tanweer.data.model.SubmitAttemptV2Response>

    @POST("api/v1/homeworks/v2/{id}/submissions")
    suspend fun submitHandwrittenNotebookV2(
        @Path("id") homeworkId: String,
        @Body req: com.magd.tanweer.data.model.SubmitHandwrittenNotebookRequest,
        @Header("Idempotency-Key") idempotencyKey: String? = null
    ): Response<com.magd.tanweer.data.model.SubmitHandwrittenNotebookResponse>

    // ==================== ANALYTICS, GRADING POLICIES, LESSON PROGRESS & PUSH TOKEN ====================

    @GET("api/v1/teacher/grading-policies")
    suspend fun getGradingPolicies(
        @Query("groupId") groupId: String? = null
    ): Response<com.magd.tanweer.data.model.GradingPoliciesResponse>

    @POST("api/v1/teacher/grading-policies")
    suspend fun createGradingPolicy(
        @Body req: com.magd.tanweer.data.model.UpsertGradingPolicyRequest
    ): Response<com.magd.tanweer.data.model.UpsertGradingPolicyResponse>

    @PUT("api/v1/teacher/grading-policies/{id}")
    suspend fun updateGradingPolicy(
        @Path("id") policyId: String,
        @Body req: com.magd.tanweer.data.model.UpsertGradingPolicyRequest
    ): Response<com.magd.tanweer.data.model.UpsertGradingPolicyResponse>

    @GET("api/v1/teacher/reports/overview")
    suspend fun getTeacherReportsOverview(
        @Query("groupId") groupId: String? = null,
        @Query("subjectId") subjectId: String? = null,
        @Query("homeworkId") homeworkId: String? = null,
        @Query("from") fromDate: String? = null,
        @Query("to") toDate: String? = null
    ): Response<com.magd.tanweer.data.model.TeacherReportsOverviewResponse>

    @GET("api/v1/teacher/reports/homeworks/{id}")
    suspend fun getTeacherHomeworkAnalytics(
        @Path("id") homeworkId: String
    ): Response<com.magd.tanweer.data.model.HomeworkAnalyticsDetailResponse>

    @GET("api/v1/teacher/reports/students-table")
    suspend fun getTeacherStudentsTable(
        @Query("groupId") groupId: String? = null,
        @Query("subjectId") subjectId: String? = null,
        @Query("status") status: String? = null,
        @Query("gradeTier") gradeTier: String? = null,
        @Query("q") query: String? = null,
        @Query("sortBy") sortBy: String = "averagePercentage",
        @Query("sortDir") sortDir: String = "desc",
        @Query("page") page: Int = 1,
        @Query("pageSize") pageSize: Int = 10
    ): Response<com.magd.tanweer.data.model.TeacherStudentsTableResponse>

    @POST("api/v1/contents/{id}/pages/{pageId}/open")
    suspend fun openLessonPage(
        @Path("id") contentId: String,
        @Path("pageId") pageId: String
    ): Response<com.magd.tanweer.data.model.LessonPageOpenResponse>

    @POST("api/v1/contents/{id}/pages/{pageId}/view")
    suspend fun recordLessonPageView(
        @Path("id") contentId: String,
        @Path("pageId") pageId: String,
        @Body req: com.magd.tanweer.data.model.LessonPageViewRequest
    ): Response<com.magd.tanweer.data.model.LessonProgressResponse>

    @POST("api/v1/contents/{id}/progress")
    suspend fun recordStudentContentProgress(
        @Path("id") contentId: String,
        @Body req: com.magd.tanweer.data.model.LessonProgressRequest
    ): Response<com.magd.tanweer.data.model.LessonProgressResponse>

    @GET("api/v1/contents/progress")
    suspend fun getMyContentProgress(
        @Query("groupId") groupId: String? = null
    ): Response<com.magd.tanweer.data.model.MyContentProgressResponse>

    @POST("api/v1/devices/push-token")
    suspend fun registerDevicePushToken(
        @Body req: com.magd.tanweer.data.model.RegisterPushTokenRequest
    ): Response<com.magd.tanweer.data.model.RegisterPushTokenResponse>

    @GET("api/v1/me/notification-preferences")
    suspend fun getMyNotificationPreferences(): Response<com.magd.tanweer.data.model.NotificationPreferencesResponse>

    @PATCH("api/v1/me/notification-preferences")
    suspend fun updateMyNotificationPreferences(
        @Body req: com.magd.tanweer.data.model.UpdateNotificationPreferencesRequest
    ): Response<com.magd.tanweer.data.model.NotificationPreferencesResponse>

    @GET("api/v1/system/version")
    suspend fun getSystemVersion(): Response<SystemVersionResponse>

    @GET("api/v1/exams")
    suspend fun getExams(@Query("groupId") groupId: String): Response<ExamsResponse>

    @POST("api/v1/exams")
    suspend fun createExam(@Body req: CreateExamRequest): Response<GenericResponse>

    @PATCH("api/v1/exams/{id}")
    suspend fun updateExam(
        @Path("id") examId: String,
        @Body req: UpdateExamRequest
    ): Response<GenericResponse>

    @DELETE("api/v1/exams/{id}")
    suspend fun deleteExam(@Path("id") id: String): Response<GenericResponse>

    @POST("api/v1/exams/{id}/toggle-completion")
    suspend fun toggleExamCompletion(
        @Path("id") id: String,
        @Body req: ToggleCompletionRequest? = null
    ): Response<ToggleExamCompletionResponse>

    @GET("api/v1/events")
    suspend fun getEvents(@Query("groupId") groupId: String): Response<EventsResponse>

    @POST("api/v1/events/{eventId}/dismiss")
    suspend fun dismissSchoolAnnouncement(@Path("eventId") eventId: String): Response<GenericResponse>

    @POST("api/v1/events")
    suspend fun createEvent(@Body req: CreateEventRequest): Response<GenericResponse>

    @PATCH("api/v1/events/{id}")
    suspend fun updateEvent(
        @Path("id") eventId: String,
        @Body req: UpdateEventRequest
    ): Response<GenericResponse>

    @DELETE("api/v1/events/{id}")
    suspend fun deleteEvent(@Path("id") eventId: String): Response<GenericResponse>

    @GET("api/v1/issues")
    suspend fun getIssues(@Query("groupId") groupId: String): Response<IssuesResponse>

    @GET("api/v1/issues/{id}")
    suspend fun getIssueDetails(@Path("id") id: String): Response<IssueDetailResponse>

    @DELETE("api/v1/issues/{id}")
    suspend fun deleteIssue(@Path("id") id: String): Response<GenericResponse>

    @POST("api/v1/issues")
    suspend fun createIssue(@Body req: CreateIssueRequest): Response<GenericResponse>

    @POST("api/v1/issues/{id}/comments")
    suspend fun addIssueComment(
        @Path("id") issueId: String,
        @Body req: AddCommentRequest
    ): Response<GenericResponse>

    @POST("api/v1/issues/{id}/best-answer/{commentId}")
    suspend fun markBestAnswer(
        @Path("id") issueId: String,
        @Path("commentId") commentId: String
    ): Response<GenericResponse>

    @GET("api/v1/books")
    suspend fun getBooks(@Query("gradeId") gradeId: Int): Response<BooksResponse>

    // ---------- TanBoard Integrated Whiteboard ----------
    @GET("api/v1/tanboard/boards")
    suspend fun listTanBoards(
        @Query("groupId") groupId: String? = null
    ): Response<com.magd.tanweer.data.tanboard.TanBoardListResponse>

    @POST("api/v1/tanboard/boards")
    suspend fun createTanBoard(
        @Body req: com.magd.tanweer.data.tanboard.TanBoardCreateRequest
    ): Response<com.magd.tanweer.data.tanboard.TanBoardDetailResponse>

    @GET("api/v1/tanboard/boards/{boardId}")
    suspend fun getTanBoard(
        @Path("boardId") boardId: String
    ): Response<com.magd.tanweer.data.tanboard.TanBoardDetailResponse>

    @PATCH("api/v1/tanboard/boards/{boardId}")
    suspend fun updateTanBoard(
        @Path("boardId") boardId: String,
        @Body req: com.magd.tanweer.data.tanboard.TanBoardUpdateRequest
    ): Response<com.magd.tanweer.data.tanboard.TanBoardDetailResponse>

    @DELETE("api/v1/tanboard/boards/{boardId}")
    suspend fun deleteTanBoard(
        @Path("boardId") boardId: String
    ): Response<GenericResponse>

    @POST("api/v1/tanboard/boards/{boardId}/share")
    suspend fun createTanBoardShareSession(
        @Path("boardId") boardId: String,
        @Body req: com.magd.tanweer.data.tanboard.TanBoardCreateShareRequest
    ): Response<com.magd.tanweer.data.tanboard.TanBoardShareResponse>

    @POST("api/v1/tanboard/gateway/register")
    suspend fun registerTanBoardGatewayRoom(
        @Body req: com.magd.tanweer.data.tanboard.TanBoardRegisterGatewayRequest
    ): Response<com.magd.tanweer.data.tanboard.TanBoardShareResponse>

    @GET("api/v1/tanboard/rooms/active")
    suspend fun listActiveTanBoardRooms(): Response<com.magd.tanweer.data.tanboard.TanBoardActiveRoomsResponse>

    @GET("api/v1/tanboard/groups/{groupId}/sessions")
    suspend fun listGroupTanBoardSessions(
        @Path("groupId") groupId: String
    ): Response<com.magd.tanweer.data.tanboard.TanBoardGroupSessionsResponse>

    @GET("api/v1/tanboard/sessions/{sessionId}")
    suspend fun getTanBoardShareSession(
        @Path("sessionId") sessionId: String
    ): Response<com.magd.tanweer.data.tanboard.TanBoardSessionDetailResponse>

    @POST("api/v1/tanboard/sessions/{sessionId}/join")
    suspend fun joinTanBoardShareSession(
        @Path("sessionId") sessionId: String
    ): Response<com.magd.tanweer.data.tanboard.TanBoardShareResponse>

    @PATCH("api/v1/tanboard/sessions/{sessionId}/mode")
    suspend fun updateTanBoardShareSessionMode(
        @Path("sessionId") sessionId: String,
        @Body req: com.magd.tanweer.data.tanboard.TanBoardShareModeRequest
    ): Response<com.magd.tanweer.data.tanboard.TanBoardShareResponse>

    @POST("api/v1/tanboard/sessions/{sessionId}/close")
    suspend fun closeTanBoardShareSession(
        @Path("sessionId") sessionId: String
    ): Response<com.magd.tanweer.data.tanboard.TanBoardShareResponse>

    @POST("api/v1/tanboard/sessions/{sessionId}/ops")
    suspend fun postTanBoardSessionOps(
        @Path("sessionId") sessionId: String,
        @Body req: com.magd.tanweer.data.tanboard.TanBoardPostOpsRequest
    ): Response<com.magd.tanweer.data.tanboard.TanBoardPostOpsResponse>

    @GET("api/v1/tanboard/sessions/{sessionId}/ops")
    suspend fun getTanBoardSessionOps(
        @Path("sessionId") sessionId: String,
        @Query("afterSeq") afterSeq: Int = 0
    ): Response<com.magd.tanweer.data.tanboard.TanBoardOpsResponse>

    @GET("api/v1/teacher/assignments")
    suspend fun getMyTeacherAssignments(): Response<com.magd.tanweer.data.model.AdminTeacherAssignmentsListResponse>
}

// GitHub API interface for fetching official curriculum books directly from GitHub Releases / catalog.json
interface GitHubApiService {
    @GET("repos/majd7772233-a11y/tanweer-books/releases")
    suspend fun getReleases(): Response<List<GitHubRelease>>

    @GET("repos/majd7772233-a11y/tanweer-books/releases/latest")
    suspend fun getBooksLatestRelease(): Response<GitHubRelease>

    @GET("repos/majd7772233-a11y/tanweer/releases/latest")
    suspend fun getAppLatestRelease(): Response<GitHubRelease>

    @GET
    suspend fun getCatalog(
        @Url url: String = "https://raw.githubusercontent.com/majd7772233-a11y/tanweer-books/main/catalog.json"
    ): Response<BooksCatalogResponse>

    @GET
    suspend fun getCatalogV2Raw(
        @Url url: String = com.magd.tanweer.data.model.CatalogV2ParserAndValidator.CATALOG_V2_URL,
        @Header("If-None-Match") ifNoneMatch: String? = null,
        @Header("If-Modified-Since") ifModifiedSince: String? = null,
        @Header("Accept") accept: String = "application/json"
    ): Response<ResponseBody>
}

object NetworkModule {
    private val BASE_URL = BuildConfig.API_BASE_URL
    private const val GITHUB_BASE_URL = "https://api.github.com/"
    @Volatile private var authToken: String? = null
    @Volatile private var installationDeviceId: String? = null

    val deviceId: String
        get() = installationDeviceId.orEmpty()

    fun setDeviceId(deviceId: String?) {
        installationDeviceId = deviceId?.trim()?.takeIf { it.length in 8..128 }
    }

    fun setAuthToken(token: String?) {
        authToken = token?.trim()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Returns the active session token used by the API auth interceptor.
     * Media downloads outside Retrofit must use this same source of truth.
     */
    fun currentAuthToken(): String? = authToken

    val apiBaseUrl: String
        get() = BASE_URL

    /**
     * Resolves a server-returned relative URL against the selected build flavor.
     * Absolute HTTP(S) URLs (for example, external media hosts) remain untouched.
     */
    fun resolveApiUrl(url: String): String {
        val trimmed = url.trim()
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }

        return "${BASE_URL.trimEnd('/')}/${trimmed.trimStart('/')}"
    }

    /**
     * Builds a WebSocket URL from the same API origin used by Retrofit.
     */
    fun resolveWebSocketUrl(path: String): String {
        val websocketBaseUrl = when {
            BASE_URL.startsWith("https://", ignoreCase = true) ->
                "wss://${BASE_URL.substringAfter("://")}"
            BASE_URL.startsWith("http://", ignoreCase = true) ->
                "ws://${BASE_URL.substringAfter("://")}"
            else -> throw IllegalStateException("Unsupported API base URL scheme")
        }

        return "${websocketBaseUrl.trimEnd('/')}/${path.trimStart('/')}"
    }

    val moshi: Moshi = Moshi.Builder()
        .add(KotlinJsonAdapterFactory())
        .build()

    var onSessionExpired: (() -> Unit)? = null

    private val authInterceptor = Interceptor { chain ->
        val original = chain.request()
        val isApiRequest = isTanweerApiOrigin(original.url.toString(), BASE_URL)
        val sessionHeaders = buildApiSessionHeaders(
            remoteUrl = original.url.toString(),
            apiBaseUrl = BASE_URL,
            authToken = authToken,
            deviceId = installationDeviceId,
            appVersion = BuildConfig.VERSION_NAME,
            appVersionCode = BuildConfig.VERSION_CODE.toString()
        )
        val builder = original.newBuilder()
            .removeHeader("Authorization")
            .removeHeader("X-Device-Id")
            .removeHeader("X-App-Version")
            .removeHeader("X-App-Version-Code")
        sessionHeaders.forEach { (name, value) -> builder.header(name, value) }
        val response = chain.proceed(builder.build())
        if (isApiRequest && response.code == 401 && !original.url.encodedPath.contains("/auth/")) {
            onSessionExpired?.invoke()
        }
        response
    }

    private val githubInterceptor = Interceptor { chain ->
        val original = chain.request()
        val builder = original.newBuilder()
            .addHeader("User-Agent", "Tanweer-Android-App")
            .addHeader("Accept", "application/vnd.github.v3+json")
        chain.proceed(builder.build())
    }

    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(authInterceptor)
        .addInterceptor(HttpLoggingInterceptor().apply {
            level = HttpLoggingInterceptor.Level.BASIC
        })
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    val apiService: TanweerApiService by lazy {
        Retrofit.Builder()
            .baseUrl(BASE_URL)
            .client(okHttpClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(TanweerApiService::class.java)
    }

    val gitHubApiService: GitHubApiService by lazy {
        val githubClient = OkHttpClient.Builder()
            .addInterceptor(githubInterceptor)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()

        Retrofit.Builder()
            .baseUrl(GITHUB_BASE_URL)
            .client(githubClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(GitHubApiService::class.java)
    }
}
