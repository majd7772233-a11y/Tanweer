package com.magd.tanweer.util

/** Independent page sets for the current session, local day, book lifetime and auto-scroll. */
enum class ReadingPageVisitSource { HUMAN, AUTO_SCROLL }

data class ReadingPageActivity(
    val sessionHumanPages: Set<Int> = emptySet(),
    val dailyHumanPages: Set<Int> = emptySet(),
    val lifetimeUniquePages: Set<Int> = emptySet(),
    val autoScrolledPages: Set<Int> = emptySet()
)

object ReadingPageActivityPolicy {
    fun recordHumanPage(activity: ReadingPageActivity, pageIndex: Int): ReadingPageActivity {
        if (pageIndex < 0) return activity
        return activity.copy(
            sessionHumanPages = activity.sessionHumanPages + pageIndex,
            dailyHumanPages = activity.dailyHumanPages + pageIndex,
            lifetimeUniquePages = activity.lifetimeUniquePages + pageIndex
        )
    }

    fun recordAutoScrolledPage(activity: ReadingPageActivity, pageIndex: Int): ReadingPageActivity {
        if (pageIndex < 0) return activity
        return activity.copy(autoScrolledPages = activity.autoScrolledPages + pageIndex)
    }

    fun pagesPerHour(sessionHumanPageCount: Int, sessionSeconds: Long): Int {
        if (sessionHumanPageCount <= 0 || sessionSeconds <= 60L) return 0
        return ((sessionHumanPageCount.toDouble() * 3600.0) / sessionSeconds.toDouble())
            .toInt()
            .coerceAtLeast(0)
    }

    fun dailyStorageKey(bookId: String, localDate: String): String =
        "daily_human_unique_pages_${bookId}_${localDate}"

    fun lifetimeStorageKey(userId: String, editionId: String): String {
        val safeUser = userId.trim().ifBlank { "__legacy_unassigned__" }
        return "unique_pages_${safeUser}_${editionId}"
    }

    fun dailyStorageKey(userId: String, editionId: String, localDate: String): String {
        val safeUser = userId.trim().ifBlank { "__legacy_unassigned__" }
        return "daily_human_unique_pages_${safeUser}_${editionId}_${localDate}"
    }

    fun parsePageIndices(raw: String?): Set<Int> = raw
        ?.split(',')
        ?.mapNotNull { it.trim().toIntOrNull()?.takeIf { index -> index >= 0 } }
        ?.toSet()
        .orEmpty()

    fun serializePageIndices(pageIndices: Set<Int>): String =
        pageIndices.filter { it >= 0 }.sorted().joinToString(",")

    private val legacyLifetimePattern = Regex("^unique_pages_(book_[0-9]+_[a-z0-9_]+)$", RegexOption.IGNORE_CASE)
    private val legacyDailyPattern = Regex("^daily_human_unique_pages_(book_[0-9]+_[a-z0-9_]+)_(\\d{4}-\\d{2}-\\d{2})$", RegexOption.IGNORE_CASE)

    data class LegacyPrefsKeyEntry(
        val rawKey: String,
        val legacyBookId: String,
        val localDate: String?
    )

    data class LegacyPrefsMigrationResult(
        val migratedCount: Int,
        val preservedUnmappedCount: Int
    )

    /**
     * Finds legacy unscoped SharedPreferences reading stats keys (`unique_pages_book_...`
     * and `daily_human_unique_pages_book_..._YYYY-MM-DD`) without modifying or claiming them.
     */
    fun findLegacyUnassignedPrefsKeys(
        prefs: android.content.SharedPreferences,
        confirmedLegacyIds: Set<String> = emptySet(),
        ambiguousLegacyIds: Set<String> = emptySet()
    ): List<LegacyPrefsKeyEntry> {
        val knownIds = confirmedLegacyIds + ambiguousLegacyIds
        val out = mutableListOf<LegacyPrefsKeyEntry>()
        for (key in prefs.all.keys) {
            if (key.startsWith("unique_pages___legacy_unassigned__") ||
                key.startsWith("daily_human_unique_pages___legacy_unassigned__")
            ) {
                continue
            }
            val dailyMatch = legacyDailyPattern.matchEntire(key)
            if (dailyMatch != null) {
                val bookId = dailyMatch.groupValues[1]
                val date = dailyMatch.groupValues[2]
                out.add(LegacyPrefsKeyEntry(rawKey = key, legacyBookId = bookId, localDate = date))
                continue
            }
            val lifeMatch = legacyLifetimePattern.matchEntire(key)
            if (lifeMatch != null) {
                val bookId = lifeMatch.groupValues[1]
                out.add(LegacyPrefsKeyEntry(rawKey = key, legacyBookId = bookId, localDate = null))
                continue
            }
            // Fallback match for non-standard known legacy IDs (never matching user-scoped keys).
            if (key.startsWith("unique_pages_")) {
                val candidate = key.removePrefix("unique_pages_")
                if (candidate in knownIds) {
                    out.add(LegacyPrefsKeyEntry(rawKey = key, legacyBookId = candidate, localDate = null))
                }
            } else if (key.startsWith("daily_human_unique_pages_")) {
                val suffix = key.removePrefix("daily_human_unique_pages_")
                val matchedId = knownIds.firstOrNull { id ->
                    suffix.startsWith("${id}_") && Regex("\\d{4}-\\d{2}-\\d{2}").matches(suffix.removePrefix("${id}_"))
                }
                if (matchedId != null) {
                    out.add(
                        LegacyPrefsKeyEntry(
                            rawKey = key,
                            legacyBookId = matchedId,
                            localDate = suffix.removePrefix("${matchedId}_")
                        )
                    )
                }
            }
        }
        return out
    }

    /**
     * Explicitly migrates confirmed legacy SharedPreferences page-stat keys into
     * `(targetUserId, mappedEditionId)` by unioning page sets and committing BEFORE
     * removing the old key. Ambiguous or unmapped keys stay untouched.
     */
    fun migrateLegacyPrefsForUser(
        prefs: android.content.SharedPreferences,
        targetUserId: String,
        confirmedLegacyToEdition: Map<String, String>
    ): LegacyPrefsMigrationResult {
        val safeUser = targetUserId.trim()
        if (safeUser.isEmpty() || safeUser == "__legacy_unassigned__") {
            return LegacyPrefsMigrationResult(0, 0)
        }
        val entries = findLegacyUnassignedPrefsKeys(
            prefs = prefs,
            confirmedLegacyIds = confirmedLegacyToEdition.keys
        )
        var migrated = 0
        var preserved = 0
        val mergedByNewKey = LinkedHashMap<String, MutableSet<Int>>()
        val keysToDelete = mutableListOf<String>()

        for (entry in entries) {
            val targetEditionId = confirmedLegacyToEdition[entry.legacyBookId]?.takeIf { it.isNotBlank() }
            if (targetEditionId == null) {
                preserved++
                continue
            }
            val legacyPages = parsePageIndices(prefs.getString(entry.rawKey, null))
            val newKey = if (entry.localDate != null) {
                dailyStorageKey(safeUser, targetEditionId, entry.localDate)
            } else {
                lifetimeStorageKey(safeUser, targetEditionId)
            }
            val bucket = mergedByNewKey.getOrPut(newKey) {
                parsePageIndices(prefs.getString(newKey, null)).toMutableSet()
            }
            bucket.addAll(legacyPages)
            keysToDelete.add(entry.rawKey)
            migrated++
        }

        if (migrated > 0) {
            val writeEditor = prefs.edit()
            mergedByNewKey.forEach { (newKey, mergedPages) ->
                writeEditor.putString(newKey, serializePageIndices(mergedPages))
            }
            if (writeEditor.commit()) {
                val delEditor = prefs.edit()
                keysToDelete.forEach { delEditor.remove(it) }
                delEditor.commit()
            }
        }
        return LegacyPrefsMigrationResult(migratedCount = migrated, preservedUnmappedCount = preserved)
    }
}
