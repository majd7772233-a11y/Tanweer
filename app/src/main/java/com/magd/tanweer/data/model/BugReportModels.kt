package com.magd.tanweer.data.model

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class BugReportMetadata(
    val appVersion: String,
    val buildNumber: String,
    val manufacturer: String,
    val model: String,
    val androidVersion: String,
    val locale: String,
    val screenName: String,
    val occurredAt: Long
)

@JsonClass(generateAdapter = true)
data class CreateBugReportRequest(
    val clientRequestId: String,
    val category: String,
    val title: String,
    val description: String,
    val reproductionSteps: String? = null,
    val metadata: BugReportMetadata,
    val mediaId: String? = null
)

@JsonClass(generateAdapter = true)
data class BugReportAttachment(
    val id: String,
    val mediaId: String,
    val mimeType: String = "image/jpeg",
    val fileSize: Long = 0L,
    val url: String
)

@JsonClass(generateAdapter = true)
data class BugReportItem(
    val id: String,
    val category: String,
    val title: String,
    val description: String,
    val reproductionSteps: String? = null,
    val metadata: BugReportMetadata? = null,
    val status: String = "NEW",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val resolvedAt: Long? = null,
    val attachments: List<BugReportAttachment> = emptyList()
)

@JsonClass(generateAdapter = true)
data class BugReportsResponse(
    val success: Boolean,
    val reports: List<BugReportItem> = emptyList(),
    val message: String? = null,
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class BugReportCreateResult(
    val id: String,
    val category: String? = null,
    val title: String? = null,
    val status: String = "NEW",
    val createdAt: Long = 0L,
    val attachments: List<Map<String, String>> = emptyList()
)

@JsonClass(generateAdapter = true)
data class BugReportSubmitResponse(
    val success: Boolean,
    val duplicate: Boolean = false,
    val report: BugReportCreateResult? = null,
    val message: String? = null,
    val error: ApiError? = null
)
