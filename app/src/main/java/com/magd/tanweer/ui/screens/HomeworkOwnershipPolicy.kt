package com.magd.tanweer.ui.screens

import com.magd.tanweer.data.model.Permission
import com.magd.tanweer.data.model.Role
import com.magd.tanweer.data.model.User
import com.magd.tanweer.data.model.getRoleEnum
import com.magd.tanweer.data.model.hasPermission

object HomeworkOwnershipPolicy {
    private fun isConfirmed(syncStatus: String?): Boolean =
        syncStatus.equals("SYNCED", ignoreCase = true)

    private fun isOwner(createdBy: String?, currentUserId: String?): Boolean {
        val ownerId = createdBy?.trim().orEmpty()
        val userId = currentUserId?.trim().orEmpty()
        return ownerId.isNotEmpty() && userId.isNotEmpty() && ownerId == userId
    }

    fun canCreateHomework(user: User?, groupRole: String? = null): Boolean {
        if (user == null) return false
        val role = user.getRoleEnum()
        if (role == Role.STUDENT || role == Role.MODERATOR) return false
        return user.hasPermission(Permission.CREATE_HOMEWORK, groupRole = groupRole)
    }

    fun canManageV2Homework(
        user: User?,
        createdBy: String?,
        syncStatus: String? = "SYNCED",
        groupRole: String? = null
    ): Boolean {
        if (!canCreateHomework(user, groupRole)) return false
        val role = user?.getRoleEnum() ?: return false
        if (role == Role.ADMIN) return true
        return isConfirmed(syncStatus) && isOwner(createdBy, user.id)
    }

    fun canEdit(
        createdBy: String?,
        syncStatus: String?,
        currentUserId: String?,
        canEditOthers: Boolean = false
    ): Boolean = isConfirmed(syncStatus) && (isOwner(createdBy, currentUserId) || canEditOthers)

    fun canDelete(
        createdBy: String?,
        syncStatus: String?,
        currentUserId: String?,
        canDeleteOthers: Boolean = false
    ): Boolean = isConfirmed(syncStatus) && (isOwner(createdBy, currentUserId) || canDeleteOthers)
}
