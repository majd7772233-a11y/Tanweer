package com.magd.tanweer.util

/**
 * Exact canonical subject matching for the library.
 *
 * Parent/child membership is opt-in and explicit. A parent filter never
 * absorbs a sub-subject merely because its identifier contains the parent ID.
 */
object LibrarySubjectFilterPolicy {
    /** Normalize complete, known aliases only; never infer a subject from a substring. */
    fun canonicalSubjectId(rawSubjectId: String): String =
        SubjectNormalizer.normalizeKey(rawSubjectId)

    fun subSubjectIds(parentSubjectId: String): Set<String> =
        SubjectNormalizer.subSubjectIds(parentSubjectId)

    fun hasAvailableSubSubjects(
        parentSubjectId: String,
        availableSubjectIds: Iterable<String>
    ): Boolean {
        val available = availableSubjectIds.mapTo(mutableSetOf(), ::canonicalSubjectId)
        return subSubjectIds(parentSubjectId).any { it in available }
    }

    fun countAvailableSubSubjectBooks(
        parentSubjectId: String,
        bookSubjectIds: Iterable<String>
    ): Int {
        val childIds = subSubjectIds(parentSubjectId)
        if (childIds.isEmpty()) return 0
        return bookSubjectIds.count { canonicalSubjectId(it) in childIds }
    }

    fun matches(
        bookSubjectId: String,
        selectedSubjectId: String,
        includeSubSubjects: Boolean = false
    ): Boolean {
        val bookId = canonicalSubjectId(bookSubjectId)
        val selectedId = canonicalSubjectId(selectedSubjectId)
        return bookId == selectedId ||
            (includeSubSubjects && bookId in subSubjectIds(selectedId))
    }
}
