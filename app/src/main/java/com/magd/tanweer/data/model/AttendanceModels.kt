package com.magd.tanweer.data.model

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class MyAttendanceStatusResponse(
    val success: Boolean = false,
    val enabled: Boolean = false,
    val reason: String? = null,
    val groupId: String? = null,
    val groupName: String? = null,
    val attendanceDate: String? = null,
    val status: String? = null,
    val checkedInAt: Long? = null,
    val opensAt: Long? = null,
    val closesAt: Long? = null,
    val timezone: String = "Asia/Aden",
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class AttendanceActionResponse(
    val success: Boolean = false,
    val created: Boolean = false,
    val alreadyRecorded: Boolean = false,
    val enabled: Boolean = false,
    val groupId: String? = null,
    val attendanceDate: String? = null,
    val status: String? = null,
    val checkedInAt: Long? = null,
    val closesAt: Long? = null,
    val timezone: String = "Asia/Aden",
    val record: AttendanceRecord? = null,
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class AttendanceGroupsResponse(
    val success: Boolean = false,
    val groups: List<AttendanceGroup> = emptyList(),
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class AttendanceGroup(
    val groupId: String,
    val groupName: String,
    val gradeId: Int,
    val sectionId: String,
    val enabled: Boolean = false,
    val timezone: String = "Asia/Aden",
    val assignedSubjectCount: Int = 0
)

@JsonClass(generateAdapter = true)
data class AttendanceGroupSettingRequest(
    val enabled: Boolean
)

@JsonClass(generateAdapter = true)
data class AttendanceRosterResponse(
    val success: Boolean = false,
    val group: AttendanceRosterGroup? = null,
    val fromDate: String = "",
    val toDate: String = "",
    val dates: List<String> = emptyList(),
    val students: List<AttendanceStudentRow> = emptyList(),
    val dailySummary: List<AttendanceDaySummary> = emptyList(),
    val summary: AttendanceSummary = AttendanceSummary(),
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class AttendanceRosterGroup(
    val groupId: String,
    val groupName: String,
    val gradeId: Int,
    val sectionId: String,
    val enabled: Boolean,
    val timezone: String = "Asia/Aden"
)

@JsonClass(generateAdapter = true)
data class AttendanceStudentRow(
    val userId: String,
    val fullName: String,
    val role: String = "STUDENT",
    val records: List<AttendanceCell> = emptyList()
)

@JsonClass(generateAdapter = true)
data class AttendanceCell(
    val date: String,
    val status: String,
    val recordId: String? = null,
    val checkedInAt: Long? = null,
    val source: String? = null,
    val updatedAt: Long? = null
)

@JsonClass(generateAdapter = true)
data class AttendanceDaySummary(
    val date: String,
    val presentCount: Int = 0,
    val absentCount: Int = 0,
    val excusedCount: Int = 0,
    val notRecordedCount: Int = 0,
    val notEnabledCount: Int = 0,
    val attendanceRate: Int? = null
)

@JsonClass(generateAdapter = true)
data class AttendanceSummary(
    val presentCount: Int = 0,
    val absentCount: Int = 0,
    val excusedCount: Int = 0,
    val notRecordedCount: Int = 0,
    val notEnabledCount: Int = 0,
    val studentCount: Int = 0,
    val dayCount: Int = 0,
    val attendanceRate: Int? = null
)

@JsonClass(generateAdapter = true)
data class AttendanceRecord(
    val id: String? = null,
    val status: String = "",
    val checkedInAt: Long? = null,
    val source: String? = null,
    val updatedAt: Long? = null
)

@JsonClass(generateAdapter = true)
data class AttendanceCorrectionRequest(
    val status: String,
    val reason: String
)
