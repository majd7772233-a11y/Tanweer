package com.magd.tanweer.data.model

import androidx.annotation.StringRes
import com.magd.tanweer.R
import com.magd.tanweer.util.AppLocaleManager
import com.squareup.moshi.JsonClass

/**
 * Tanweer Platform Unified Role Management Core
 * Source of truth for all user ranks and roles across the platform.
 */
enum class Role(
    val level: Int,
    @StringRes val displayNameRes: Int,
    private val defaultDisplayNameAr: String,
    val badgeIcon: String,
    @StringRes val descriptionRes: Int,
    private val defaultDescriptionAr: String
) {
    STUDENT(
        level = 1,
        displayNameRes = R.string.role_student_name,
        defaultDisplayNameAr = "طالب",
        badgeIcon = "👤",
        descriptionRes = R.string.role_student_desc,
        defaultDescriptionAr = "عضو مساهم في الشعبة، يستطيع رفع الدروس وطرح الأسئلة وإضافة الواجبات والاختبارات والمشاركة في بناء الجدول."
    ),
    MODERATOR(
        level = 2,
        displayNameRes = R.string.role_moderator_name,
        defaultDisplayNameAr = "مشرف / مسؤول",
        badgeIcon = "🛡️",
        descriptionRes = R.string.role_moderator_desc,
        defaultDescriptionAr = "مسؤول الشعبة، يملك صلاحيات مراجعة المحتوى والجدول والواجبات وإدارة الأعضاء."
    ),
    TEACHER(
        level = 3,
        displayNameRes = R.string.role_teacher_name,
        defaultDisplayNameAr = "أستاذ",
        badgeIcon = "🎓",
        descriptionRes = R.string.role_teacher_desc,
        defaultDescriptionAr = "معلم معتمد، يملك صلاحية اعتماد وتثبيت المحتوى والجدول وتوجيه الشعبة."
    ),
    ADMIN(
        level = 4,
        displayNameRes = R.string.role_admin_name,
        defaultDisplayNameAr = "مدير المدرسة",
        badgeIcon = "👑",
        descriptionRes = R.string.role_admin_desc,
        defaultDescriptionAr = "مدير المدرسة، يملك كامل الصلاحيات الإدارية للمدرسة وتعيين المشرفين والأساتذة."
    );

    val displayNameAr: String
        get() = AppLocaleManager.str(displayNameRes, defaultDisplayNameAr)

    val descriptionAr: String
        get() = AppLocaleManager.str(descriptionRes, defaultDescriptionAr)

    companion object {
        fun fromString(roleStr: String?): Role {
            if (roleStr.isNullOrBlank()) return STUDENT
            return when (roleStr.trim().uppercase()) {
                "ADMIN", "ADMINISTRATOR", "OWNER" -> ADMIN
                "TEACHER", "VERIFIED_TEACHER" -> TEACHER
                "MODERATOR" -> MODERATOR
                "STUDENT", "MEMBER" -> STUDENT
                else -> STUDENT
            }
        }
    }
}

enum class RoleScope {
    GLOBAL,
    GROUP,
    SUBJECT
}

@JsonClass(generateAdapter = true)
data class RoleRequestItem(
    val id: String,
    val requestedRole: String,
    val groupId: String? = null,
    val reason: String? = null,
    val status: String = "PENDING",
    val reviewNotes: String? = null,
    val reviewedAt: Long? = null,
    val createdAt: Long = 0L
)

@JsonClass(generateAdapter = true)
data class SubmitRoleUpgradeRequest(
    val requestedRole: String,
    val reason: String,
    val groupId: String? = null
)

@JsonClass(generateAdapter = true)
data class SubmitRoleUpgradeResponse(
    val success: Boolean,
    val requestId: String? = null,
    val status: String? = null,
    val targetRole: String? = null,
    val targetRoleNameAr: String? = null,
    val whatsappNumber: String? = null,
    val whatsappUrl: String? = null,
    val message: String? = null
)

@JsonClass(generateAdapter = true)
data class RedeemRoleCodeRequest(
    val code: String,
    val requestId: String? = null
)

@JsonClass(generateAdapter = true)
data class RedeemRoleCodeResponse(
    val success: Boolean,
    val message: String? = null,
    val newRole: String? = null,
    val newRoleNameAr: String? = null
)

@JsonClass(generateAdapter = true)
data class MyRoleRequestsResponse(
    val success: Boolean,
    val whatsappNumber: String? = null,
    val requests: List<RoleRequestItem> = emptyList(),
    val message: String? = null
)
