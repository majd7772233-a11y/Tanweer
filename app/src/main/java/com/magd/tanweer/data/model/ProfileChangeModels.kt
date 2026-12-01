package com.magd.tanweer.data.model

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class ProfileChangeRequestBody(
    val fullName: String? = null,
    val gradeId: Int? = null,
    val sectionId: String? = null,
    val reason: String
)

@JsonClass(generateAdapter = true)
data class ProfileChangeApproval(
    val stage: String,
    val decision: String,
    val reason: String? = null,
    val createdAt: Long = 0L,
    val approverName: String = ""
)

@JsonClass(generateAdapter = true)
data class ProfileChangeRequestItem(
    val id: String,
    val requesterId: String = "",
    val groupId: String? = null,
    val requestType: String,
    val currentValues: Map<String, Any?> = emptyMap(),
    val proposedValues: Map<String, Any?> = emptyMap(),
    val reason: String,
    val assignedTeacherId: String? = null,
    val escalationReason: String? = null,
    val status: String,
    val finalNote: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val approvals: List<ProfileChangeApproval> = emptyList(),
    val requesterName: String? = null,
    val requesterPhone: String? = null
)

@JsonClass(generateAdapter = true)
data class ProfileChangeRequestsResponse(
    val success: Boolean,
    val requests: List<ProfileChangeRequestItem> = emptyList(),
    val message: String? = null
)

@JsonClass(generateAdapter = true)
data class ProfileChangeSubmitResponse(
    val success: Boolean,
    val request: ProfileChangeSubmitResult? = null,
    val message: String? = null,
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class ProfileChangeSubmitResult(
    val id: String,
    val requestType: String,
    val status: String,
    val escalationReason: String? = null,
    val createdAt: Long = 0L
)

@JsonClass(generateAdapter = true)
data class ProfileChangeDecisionRequest(
    val decision: String,
    val reason: String? = null
)
