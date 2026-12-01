package com.magd.tanweer.util

import com.magd.tanweer.data.model.ContentItem
import java.util.Locale

/** A group of lessons documented for a subject that is not scheduled today. */
data class ExtraLessonGroup(
    val key: String,
    val subjectId: String?,
    val subjectName: String,
    val subjectIcon: String,
    val lessons: List<ContentItem>
)

/**
 * Keeps the home screen's schedule progress independent from lessons contributed
 * outside the published schedule. IDs are the only safe deduplication identity.
 */
object HomeLessonSectionsPolicy {
    fun uniqueByContentId(contents: List<ContentItem>): List<ContentItem> {
        val seen = HashSet<String>()
        return contents.filter { item ->
            val id = item.id.trim()
            if (id.isEmpty()) {
                // Preserve malformed legacy rows rather than accidentally hiding them.
                true
            } else {
                seen.add(id)
            }
        }
    }

    fun extraLessons(
        scheduledSubjectIds: Set<String>,
        contents: List<ContentItem>
    ): List<ExtraLessonGroup> {
        val scheduled = scheduledSubjectIds.asSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .toSet()

        val groups = LinkedHashMap<String, MutableList<ContentItem>>()
        uniqueByContentId(contents).forEach { content ->
            val subjectId = content.subjectId.trim()
            if (subjectId.isNotEmpty() && subjectId in scheduled) return@forEach

            val normalizedName = content.subjectName.trim()
                .lowercase(Locale.ROOT)
                .replace(Regex("\\s+"), " ")
            val key = when {
                subjectId.isNotEmpty() -> "subject:$subjectId"
                normalizedName.isNotEmpty() -> "name:$normalizedName"
                else -> "subject:unknown"
            }
            groups.getOrPut(key) { mutableListOf() }.add(content)
        }

        return groups.map { (key, lessons) ->
            val first = lessons.first()
            ExtraLessonGroup(
                key = key,
                subjectId = first.subjectId.trim().takeIf(String::isNotEmpty),
                subjectName = first.subjectName.trim(),
                subjectIcon = first.subjectIcon.trim().takeIf(String::isNotEmpty) ?: "\uD83D\uDCDA",
                lessons = lessons.sortedByDescending(ContentItem::createdAt)
            )
        }.sortedByDescending { group -> group.lessons.maxOfOrNull(ContentItem::createdAt) ?: 0L }
    }
}
