package com.magd.tanweer.ui.screens

import android.widget.Toast
import androidx.annotation.StringRes
import com.magd.tanweer.R
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.data.local.LEGACY_UNASSIGNED_USER_ID
import com.magd.tanweer.data.model.BookItem
import com.magd.tanweer.data.model.SchoolHierarchy
import com.magd.tanweer.data.model.SyncState
import com.magd.tanweer.data.pdf.PdfBookManager
import com.magd.tanweer.data.repository.TanweerRepository
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.util.BookCatalogResolver
import com.magd.tanweer.util.LibrarySubjectFilterPolicy
import com.magd.tanweer.util.SubjectNormalizer
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.testTag

private enum class LibrarySortOption(@StringRes val labelRes: Int) {
    TITLE(R.string.library_sort_title),
    SUBJECT(R.string.library_sort_subject),
    GRADE(R.string.library_sort_grade),
    EDITION(R.string.library_sort_edition),
    RECENT(R.string.library_sort_recent)
}

enum class LibraryViewMode(@StringRes val titleRes: Int, val icon: String, @StringRes val descRes: Int) {
    WOODEN_SHELF(R.string.library_mode_wooden_title, "🪵", R.string.library_mode_wooden_desc),
    CARDS_3D(R.string.library_mode_cards_title, "✨", R.string.library_mode_cards_desc),
    LIST_VIEW(R.string.library_mode_list_title, "📋", R.string.library_mode_list_desc),
    SCATTERED_DESK(R.string.library_mode_desk_title, "📐", R.string.library_mode_desk_desc),
    COVER_FLOW(R.string.library_mode_coverflow_title, "🎞️", R.string.library_mode_coverflow_desc)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    viewModel: TanweerViewModel
) {
    val context = LocalContext.current
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val isSyncing by viewModel.isSyncingBooks.collectAsStateWithLifecycle()
    val librarySyncState by viewModel.librarySyncState.collectAsStateWithLifecycle()
    val librarySyncGradeId by viewModel.librarySyncGradeId.collectAsStateWithLifecycle()
    val isFullCatalogScopeActive = isFullGradeCatalogScopeActive(librarySyncGradeId, librarySyncState)
    val libraryNavigationRequest by viewModel.libraryNavigationRequest.collectAsStateWithLifecycle()
    val pdfManager = remember { PdfBookManager(context) }

    val scope = rememberCoroutineScope()
    val activeUserId = currentUser?.id?.takeIf { it.isNotBlank() } ?: LEGACY_UNASSIGNED_USER_ID
    var selectedGradeId by remember(currentUser?.gradeId) { mutableIntStateOf(currentUser?.gradeId ?: 10) }

    LaunchedEffect(currentUser?.gradeId) {
        currentUser?.gradeId?.let { newGradeId ->
            selectedGradeId = newGradeId
        }
    }
    var searchQuery by remember { mutableStateOf("") }
    var selectedSubjectFilter by remember { mutableStateOf<String?>(null) }
    var includeSubSubjects by remember { mutableStateOf(false) }
    var selectedTrackFilter by remember { mutableStateOf("ALL") }
    var selectedEditionFilter by remember { mutableStateOf("ALL") }
    var filterDownloadedOnly by remember { mutableStateOf(false) }
    var filterFavoritesOnly by remember { mutableStateOf(false) }
    var filterRecentOnly by remember { mutableStateOf(false) }
    var selectedSortOption by remember { mutableStateOf(LibrarySortOption.SUBJECT) }
    var offlineBannerDismissed by remember { mutableStateOf(false) }
    var legacyUnassignedCount by remember { mutableIntStateOf(0) }
    var legacyRecoverySnapshot by remember { mutableStateOf<TanweerRepository.LegacyRecoverySnapshot?>(null) }
    var isLegacyRecoverySheetOpen by remember { mutableStateOf(false) }
    // DEFAULT VIEW MODE IS WOODEN BOOKSHELF AS REQUESTED
    var currentViewMode by remember { mutableStateOf(LibraryViewMode.WOODEN_SHELF) }
    var isViewModeSheetOpen by remember { mutableStateOf(false) }
    var isStorageSheetOpen by remember { mutableStateOf(false) }
    var selectedBookForDetail by remember { mutableStateOf<BookItem?>(null) }

    LaunchedEffect(libraryNavigationRequest?.requestId) {
        val request = libraryNavigationRequest ?: return@LaunchedEffect
        selectedGradeId = request.gradeId
        searchQuery = ""
        selectedSubjectFilter = request.subjectId?.let(LibrarySubjectFilterPolicy::canonicalSubjectId)
        includeSubSubjects = false
        selectedTrackFilter = "ALL"
        selectedEditionFilter = "ALL"
        filterDownloadedOnly = false
        filterFavoritesOnly = false
        filterRecentOnly = false
        // The destination entry hook already fetched the all-grades catalogue. Do not
        // race it with a second grade-scoped request that would replace its coverage marker.
        viewModel.consumeLibraryNavigationRequest(request.requestId)
    }

    // Fetch one display card per Book Family scoped to active user preferences
    val allBooks by remember(viewModel, activeUserId) {
        viewModel.observeLibraryBookFamilies(activeUserId)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val readingStates by remember(viewModel, activeUserId) {
        viewModel.observeReadingStatesForUser(activeUserId)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    // Track downloaded books dynamically (including alternate editions)
    var downloadedBooksMap by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var downloadedFamilyIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var storageItems by remember { mutableStateOf<List<TanweerRepository.StorageManagerItem>>(emptyList()) }
    var refreshTrigger by remember { mutableIntStateOf(0) }
    var storedReleaseTag by remember { mutableStateOf<String?>(null) }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                refreshTrigger++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(allBooks, refreshTrigger, activeUserId) {
        withContext(Dispatchers.IO) {
            val realStorageItems = viewModel.repository.getStorageManagerItems(activeUserId)
            val realEditionIds = realStorageItems.map { it.editionId }.toSet()
            val realFamilyIds = realStorageItems.map { it.bookFamilyId }.toSet()
            val map = allBooks.associate { book ->
                val isSelectedOnDisk = book.id in realEditionIds || pdfManager.isBookDownloaded(book.id)
                book.id to isSelectedOnDisk
            }
            val diskFamilyIds = allBooks
                .filter { map[it.id] == true || it.anyFamilyEditionDownloaded }
                .map { it.bookFamilyId.ifBlank { it.id } }
                .toSet()
            val relTag = viewModel.repository.getStoredBooksReleaseTag()
            val recoverySnap = if (activeUserId != LEGACY_UNASSIGNED_USER_ID) {
                viewModel.repository.loadLegacyRecoverySnapshot(activeUserId)
            } else null
            withContext(Dispatchers.Main) {
                storageItems = realStorageItems
                downloadedBooksMap = map
                downloadedFamilyIds = realFamilyIds + diskFamilyIds
                storedReleaseTag = relTag
                legacyRecoverySnapshot = recoverySnap
                legacyUnassignedCount = recoverySnap?.totalUnassignedCount ?: 0
            }
        }
    }

    val gradeIds = remember(allBooks) {
        val availableFromCatalog = allBooks.map { it.gradeId }.distinct()
        (SchoolHierarchy.curriculumGradeIds + availableFromCatalog)
            .distinct()
            .sorted()
    }

    val distinctAllBooks = remember(allBooks) { allBooks.distinctBy { it.bookFamilyId.ifBlank { it.id } } }
    val gradeBooks = remember(allBooks, selectedGradeId) {
        allBooks.filter { it.gradeId == selectedGradeId }.distinctBy { it.bookFamilyId.ifBlank { it.id } }
    }

    val availableTracks = remember(gradeBooks) {
        gradeBooks.map { SubjectNormalizer.normalizeTrack(it.track) }.distinct()
    }
    val hasMultipleTracks = availableTracks.size > 1

    val filteredBooks = remember(
        gradeBooks,
        searchQuery,
        selectedSubjectFilter,
        includeSubSubjects,
        selectedTrackFilter,
        selectedEditionFilter,
        filterDownloadedOnly,
        filterFavoritesOnly,
        filterRecentOnly,
        selectedSortOption,
        downloadedBooksMap,
        downloadedFamilyIds
    ) {
        val q = searchQuery.trim()
        val matched = gradeBooks.filter { book ->
            val gradeName = SchoolHierarchy.getGradeName(book.gradeId)
            val matchesSearch = q.isBlank() ||
                book.title.contains(q, ignoreCase = true) ||
                book.originalTitle.contains(q, ignoreCase = true) ||
                (book.originalFileName?.contains(q, ignoreCase = true) == true) ||
                book.subjectName.contains(q, ignoreCase = true) ||
                book.track.contains(q, ignoreCase = true) ||
                SubjectNormalizer.trackDisplayName(book.track).contains(q, ignoreCase = true) ||
                book.editionLabel.contains(q, ignoreCase = true) ||
                (book.publicationYear?.toString()?.contains(q) == true) ||
                gradeName.contains(q, ignoreCase = true)
            val matchesSubject = selectedSubjectFilter?.let { selectedId ->
                LibrarySubjectFilterPolicy.matches(
                    bookSubjectId = book.subjectId,
                    selectedSubjectId = selectedId,
                    includeSubSubjects = includeSubSubjects
                )
            } ?: true
            val matchesTrack = selectedTrackFilter == "ALL" ||
                SubjectNormalizer.normalizeTrack(book.track) == selectedTrackFilter
            val matchesEdition = when (selectedEditionFilter) {
                "2017" -> 2017 in book.availableEditionYears || book.publicationYear == 2017 || book.editionLabel.contains("2017")
                "2014" -> 2014 in book.availableEditionYears || book.publicationYear == 2014 || book.editionLabel.contains("2014")
                else -> true
            }
            val familyKey = book.bookFamilyId.ifBlank { book.id }
            val matchesDownloaded = !filterDownloadedOnly ||
                book.anyFamilyEditionDownloaded ||
                (downloadedBooksMap[book.id] == true) ||
                (familyKey in downloadedFamilyIds)
            val matchesFavorite = !filterFavoritesOnly || book.isFavorite
            val matchesRecent = !filterRecentOnly || book.lastOpenedAt > 0L
            matchesSearch && matchesSubject && matchesTrack && matchesEdition &&
                matchesDownloaded && matchesFavorite && matchesRecent
        }
        when (selectedSortOption) {
            LibrarySortOption.TITLE -> matched.sortedBy { it.title }
            LibrarySortOption.SUBJECT -> matched.sortedWith(compareBy({ it.subjectName }, { it.partNumber ?: 0 }, { it.title }))
            LibrarySortOption.GRADE -> matched.sortedWith(compareBy({ it.gradeId }, { it.subjectName }, { it.title }))
            LibrarySortOption.EDITION -> matched.sortedWith(compareByDescending<BookItem> { it.publicationYear ?: 0 }.thenBy { it.title })
            LibrarySortOption.RECENT -> matched.sortedWith(compareByDescending<BookItem> { it.lastOpenedAt }.thenBy { it.title })
        }
    }

    val hasActiveFilter = searchQuery.isNotBlank() ||
        selectedSubjectFilter != null ||
        selectedTrackFilter != "ALL" ||
        selectedEditionFilter != "ALL" ||
        filterDownloadedOnly ||
        filterFavoritesOnly ||
        filterRecentOnly

    val distinctSubjects = remember(gradeBooks) {
        gradeBooks
            .groupBy { LibrarySubjectFilterPolicy.canonicalSubjectId(it.subjectId) }
            .map { (subjectId, books) -> subjectId to books.first().subjectName }
    }
    val availableSubjectIds = remember(gradeBooks) { gradeBooks.map { it.subjectId } }
    val availableSubSubjectBookCount = remember(gradeBooks, selectedSubjectFilter) {
        selectedSubjectFilter?.let {
            LibrarySubjectFilterPolicy.countAvailableSubSubjectBooks(it, availableSubjectIds)
        } ?: 0
    }

    val startedBooksCount = remember(readingStates) { readingStates.size }
    val totalPagesReadCount = remember(readingStates) { readingStates.sumOf { it.uniquePagesCount.coerceAtLeast(0) } }
    val totalStudyMinutes = remember(readingStates) { (readingStates.sumOf { it.totalStudySeconds } / 60L).toInt() }
    val totalOfflineCount = remember(storageItems, downloadedBooksMap) {
        storageItems.map { it.editionId }.toSet().union(downloadedBooksMap.filterValues { it }.keys).size
    }
    val gradeOfflineCount = remember(gradeBooks, downloadedBooksMap, downloadedFamilyIds) {
        gradeBooks.count { book ->
            val familyKey = book.bookFamilyId.ifBlank { book.id }
            book.anyFamilyEditionDownloaded || downloadedBooksMap[book.id] == true || familyKey in downloadedFamilyIds
        }
    }

    val currentGradeName = SchoolHierarchy.getGradeName(selectedGradeId)
    val hasConfirmedEmptyGrade = shouldShowConfirmedGradeEmptyState(
        selectedGradeId = selectedGradeId,
        syncedGradeId = librarySyncGradeId,
        bookCount = gradeBooks.size,
        syncState = librarySyncState,
    )
    val selectedGradeSyncState = if (librarySyncGradeId == selectedGradeId || librarySyncGradeId == 0) librarySyncState else SyncState.Idle

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 16.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header with Compact Mode Switcher Icon Button
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.library_header_title),
                            fontSize = tanweerTextSize(19f),
                            fontWeight = FontWeight.Black,
                            color = CyanAccent
                        )
                        Text(
                            text = stringResource(R.string.library_header_summary, gradeBooks.size, currentGradeName, distinctAllBooks.size),
                            fontSize = tanweerTextSize(11f),
                            color = TextSecondary,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                        if (!storedReleaseTag.isNullOrBlank()) {
                            Text(
                                text = stringResource(R.string.library_release_tag, storedReleaseTag.orEmpty()),
                                fontSize = tanweerTextSize(10f),
                                color = CyanAccent.copy(alpha = 0.85f),
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        // Storage Management Button
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(GlassSurface)
                                .border(1.dp, GlassBorderSubtle, RoundedCornerShape(12.dp))
                                .clickable { isStorageSheetOpen = true }
                                .padding(horizontal = 9.dp, vertical = 7.dp)
                                .testTag("library_storage_button")
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(text = "💾", fontSize = tanweerTextSize(13f))
                                Text(
                                    text = stringResource(R.string.library_storage_btn),
                                    fontSize = tanweerTextSize(11f),
                                    color = TextPrimary
                                )
                            }
                        }

                        // Compact View Mode Selector Button (Saves screen real estate)
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(CyanGlow)
                                .border(1.dp, CyanAccent, RoundedCornerShape(12.dp))
                                .clickable { isViewModeSheetOpen = true }
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                                .testTag("library_view_mode_button")
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(text = currentViewMode.icon, fontSize = tanweerTextSize(14f))
                                Text(
                                    text = stringResource(currentViewMode.titleRes),
                                    fontSize = tanweerTextSize(11f),
                                    fontWeight = FontWeight.Bold,
                                    color = CyanAccent
                                )
                                Icon(Icons.Default.Tune, contentDescription = stringResource(R.string.library_change_mode_cd), tint = CyanAccent, modifier = Modifier.size(14.dp))
                            }
                        }

                        // Refresh/Sync Button
                        IconButton(
                            onClick = {
                                viewModel.syncBooks(0, isRefresh = true) { _, msg ->
                                    refreshTrigger++
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            },
                            enabled = !isSyncing,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(CircleShape)
                                .background(GlassSurface)
                                .testTag("library_sync_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.common_refresh), tint = if (isSyncing) TextMuted else TextPrimary, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }

            // Legacy Unassigned Reading Records Claim Card (all 5 tables + prefs + archive access)
            val hasArchivedLegacy = legacyRecoverySnapshot?.archivedGroups?.isNotEmpty() == true
            if ((legacyUnassignedCount > 0 || hasArchivedLegacy) && activeUserId != LEGACY_UNASSIGNED_USER_ID) {
                val snapshot = legacyRecoverySnapshot
                val canAutoClaim = (snapshot?.confirmedCount ?: 0) > 0 || (snapshot?.confirmedPrefsKeysCount ?: 0) > 0
                item {
                    GlassCard(
                        modifier = Modifier.fillMaxWidth().testTag("library_legacy_recovery_card"),
                        backgroundColor = WarmAmber.copy(alpha = 0.12f),
                        borderColor = WarmAmber.copy(alpha = 0.5f)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(Icons.Default.History, contentDescription = null, tint = WarmAmber)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.library_legacy_claim_title),
                                        fontSize = tanweerTextSize(12f),
                                        fontWeight = FontWeight.Bold,
                                        color = WarmAmber
                                    )
                                    Text(
                                        text = if (legacyUnassignedCount > 0) {
                                            stringResource(R.string.library_legacy_claim_body, legacyUnassignedCount)
                                        } else {
                                            stringResource(R.string.library_legacy_archived_section, snapshot?.archivedGroups?.size ?: 0)
                                        },
                                        fontSize = tanweerTextSize(11f),
                                        color = TextSecondary
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TextButton(
                                    onClick = { isLegacyRecoverySheetOpen = true },
                                    modifier = Modifier.minimumInteractiveComponentSize().testTag("library_review_legacy_button")
                                ) {
                                    Text(
                                        text = stringResource(R.string.library_legacy_review_btn),
                                        fontSize = tanweerTextSize(11f),
                                        fontWeight = FontWeight.Bold,
                                        color = CyanAccent
                                    )
                                }
                                if (canAutoClaim) {
                                    TextButton(
                                        onClick = {
                                            viewModel.claimLegacyReadingRecordsDetailedForUser(activeUserId) { outcome ->
                                                legacyUnassignedCount = outcome.remainingCount
                                                refreshTrigger++
                                                if (!outcome.isSuccess) {
                                                    Toast.makeText(
                                                        context,
                                                        context.getString(R.string.library_legacy_claim_failed_toast),
                                                        Toast.LENGTH_LONG
                                                    ).show()
                                                    isLegacyRecoverySheetOpen = true
                                                } else if (outcome.remainingCount > 0) {
                                                    isLegacyRecoverySheetOpen = true
                                                }
                                            }
                                        },
                                        modifier = Modifier.minimumInteractiveComponentSize().testTag("library_claim_legacy_button")
                                    ) {
                                        Text(
                                            text = stringResource(R.string.library_legacy_claim_btn),
                                            fontSize = tanweerTextSize(11f),
                                            fontWeight = FontWeight.Bold,
                                            color = WarmAmber
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Compact Real Reading Stats Summary Card
            if (startedBooksCount > 0 || totalOfflineCount > 0) {
                item {
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        backgroundColor = GlassSurface,
                        borderColor = CyanAccent.copy(alpha = 0.25f)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Default.AutoStories, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(18.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.library_stats_title),
                                    fontSize = tanweerTextSize(11f),
                                    fontWeight = FontWeight.Bold,
                                    color = CyanAccent
                                )
                                Text(
                                    text = stringResource(
                                        R.string.library_stats_summary,
                                        startedBooksCount,
                                        totalPagesReadCount,
                                        totalStudyMinutes,
                                        totalOfflineCount
                                    ),
                                    fontSize = tanweerTextSize(11f),
                                    color = TextSecondary
                                )
                            }
                        }
                    }
                }
            }

            // Grade Selector Scrollable Row (KG + Grades 1..12 dynamic)
            item {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.library_grade_selector_label),
                        fontSize = tanweerTextSize(12f),
                        color = TextSecondary,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(gradeIds) { gid ->
                            val gName = SchoolHierarchy.getGradeName(gid)
                            val isSelected = gid == selectedGradeId
                            val count = allBooks.count { it.gradeId == gid }
                            val isCountVerified = (librarySyncState is SyncState.Success &&
                                (librarySyncGradeId == 0 || librarySyncGradeId == gid)) || count > 0
                            Box(
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (isSelected) CyanGlow else MidnightSurface)
                                    .border(
                                        1.dp,
                                        if (isSelected) CyanAccent else GlassBorderSubtle,
                                        RoundedCornerShape(14.dp)
                                    )
                                    .clickable {
                                        if (selectedGradeId != gid) {
                                            selectedGradeId = gid
                                            selectedSubjectFilter = null
                                            includeSubSubjects = false
                                            selectedTrackFilter = "ALL"
                                            if (!isFullCatalogScopeActive) {
                                                viewModel.syncBooks(
                                                    gradeId = gid,
                                                    onResult = { success, message ->
                                                        if (!success) Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                                                    }
                                                )
                                            }
                                        }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = gName,
                                        fontSize = tanweerTextSize(12f),
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isSelected) CyanAccent else TextPrimary
                                    )
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(if (isSelected) CyanAccent else GlassSurfaceLight)
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = if (isCountVerified) count.toString() else "—",
                                            fontSize = tanweerTextSize(10f),
                                            fontWeight = FontWeight.Bold,
                                            color = if (isSelected) TextOnAccent else TextSecondary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Optional non-intrusive offline suggestion banner (manual only, never auto-downloads)
            if (!offlineBannerDismissed && gradeBooks.isNotEmpty() && gradeOfflineCount == 0) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(EmeraldGreen.copy(alpha = 0.08f))
                            .border(1.dp, EmeraldGreen.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null, tint = EmeraldGreen, modifier = Modifier.size(18.dp))
                        Text(
                            text = stringResource(R.string.library_offline_suggest),
                            fontSize = tanweerTextSize(11f),
                            color = TextSecondary,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { offlineBannerDismissed = true },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.common_cancel), tint = TextMuted, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            // Search Bar, Track/Edition/Status Filters & Sorting
            if (gradeBooks.isNotEmpty()) {
                item {
                    GlassTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = stringResource(R.string.library_search_label, currentGradeName),
                        placeholder = stringResource(R.string.library_search_placeholder),
                        leadingIcon = Icons.Default.Search
                    )
                }

                // Track, Edition, Status & Sort Row
                item {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        item {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(CyanGlow)
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.library_results_count, filteredBooks.size),
                                    fontSize = tanweerTextSize(11f),
                                    fontWeight = FontWeight.Bold,
                                    color = CyanAccent
                                )
                            }
                        }

                        if (hasMultipleTracks) {
                            items(listOf("ALL", "SCIENTIFIC", "LITERARY", "GENERAL")) { track ->
                                if (track == "ALL" || track in availableTracks) {
                                    val labelRes = when (track) {
                                        "SCIENTIFIC" -> R.string.library_track_scientific
                                        "LITERARY" -> R.string.library_track_literary
                                        "GENERAL" -> R.string.library_track_general
                                        else -> R.string.library_track_all
                                    }
                                    FilterChip(
                                        selected = selectedTrackFilter == track,
                                        onClick = { selectedTrackFilter = track },
                                        label = { Text(stringResource(labelRes), fontSize = tanweerTextSize(11f)) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = PurpleAccent,
                                            selectedLabelColor = Color.White
                                        )
                                    )
                                }
                            }
                        }

                        items(listOf("ALL" to R.string.library_edition_all, "2017" to R.string.library_edition_2017, "2014" to R.string.library_edition_2014)) { (key, res) ->
                            FilterChip(
                                selected = selectedEditionFilter == key,
                                onClick = { selectedEditionFilter = key },
                                label = { Text(stringResource(res), fontSize = tanweerTextSize(11f)) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = WarmAmber,
                                    selectedLabelColor = TextOnAccent
                                )
                            )
                        }

                        item {
                            FilterChip(
                                selected = filterDownloadedOnly,
                                onClick = { filterDownloadedOnly = !filterDownloadedOnly },
                                label = { Text(stringResource(R.string.library_filter_downloaded), fontSize = tanweerTextSize(11f)) }
                            )
                        }
                        item {
                            FilterChip(
                                selected = filterFavoritesOnly,
                                onClick = { filterFavoritesOnly = !filterFavoritesOnly },
                                label = { Text(stringResource(R.string.library_filter_favorites), fontSize = tanweerTextSize(11f)) }
                            )
                        }
                        item {
                            FilterChip(
                                selected = filterRecentOnly,
                                onClick = { filterRecentOnly = !filterRecentOnly },
                                label = { Text(stringResource(R.string.library_filter_recent), fontSize = tanweerTextSize(11f)) }
                            )
                        }

                        items(LibrarySortOption.entries) { option ->
                            FilterChip(
                                selected = selectedSortOption == option,
                                onClick = { selectedSortOption = option },
                                label = { Text(stringResource(option.labelRes), fontSize = tanweerTextSize(11f)) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = EmeraldGreen,
                                    selectedLabelColor = TextOnAccent
                                )
                            )
                        }

                        if (hasActiveFilter) {
                            item {
                                TextButton(onClick = {
                                    searchQuery = ""
                                    selectedSubjectFilter = null
                                    includeSubSubjects = false
                                    selectedTrackFilter = "ALL"
                                    selectedEditionFilter = "ALL"
                                    filterDownloadedOnly = false
                                    filterFavoritesOnly = false
                                    filterRecentOnly = false
                                }) {
                                    Text(stringResource(R.string.library_filter_clear), color = RubyRed, fontSize = tanweerTextSize(11f))
                                }
                            }
                        }
                    }
                }

                if (distinctSubjects.size > 1) {
                    item {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            item {
                                FilterChip(
                                    selected = selectedSubjectFilter == null,
                                    onClick = {
                                        selectedSubjectFilter = null
                                        includeSubSubjects = false
                                    },
                                    label = { Text(stringResource(R.string.library_all_subjects_chip, gradeBooks.size)) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = CyanAccent,
                                        selectedLabelColor = TextOnAccent
                                    )
                                )
                            }
                            items(distinctSubjects) { (subId, subName) ->
                                val count = gradeBooks.count {
                                    LibrarySubjectFilterPolicy.matches(it.subjectId, subId)
                                }
                                FilterChip(
                                    selected = selectedSubjectFilter == subId,
                                    onClick = {
                                        selectedSubjectFilter = if (selectedSubjectFilter == subId) null else subId
                                        includeSubSubjects = false
                                    },
                                    label = { Text("$subName ($count)") },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = CyanAccent,
                                        selectedLabelColor = TextOnAccent
                                    )
                                )
                            }
                        }
                    }
                }

                if (selectedSubjectFilter != null && availableSubSubjectBookCount > 0) {
                    item {
                        FilterChip(
                            selected = includeSubSubjects,
                            onClick = { includeSubSubjects = !includeSubSubjects },
                            label = {
                                Text(
                                    stringResource(
                                        R.string.library_include_subsubjects,
                                        availableSubSubjectBookCount
                                    )
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = CyanAccent,
                                selectedLabelColor = TextOnAccent
                            )
                        )
                    }
                }
            }

            // Syncing Indicator (only when no cached books are available yet)
            if (isSyncing && gradeBooks.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = CyanAccent)
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = stringResource(R.string.library_syncing_github),
                                fontSize = tanweerTextSize(13f),
                                color = TextSecondary
                            )
                        }
                    }
                }
            }
            // Empty catalogue claims require a successful snapshot for this exact grade.
            else if (gradeBooks.isEmpty() && !hasConfirmedEmptyGrade) {
                item {
                    PendingSyncEmptyState(
                        dataLabel = stringResource(R.string.library_pending_data_label, currentGradeName),
                        syncState = selectedGradeSyncState
                    )
                }
            }
            // Confirmed empty state for the selected grade
            else if (gradeBooks.isEmpty()) {
                item {
                    EmptyGradeBooksView(
                        gradeName = currentGradeName,
                        onSyncClick = {
                            viewModel.syncBooks(0, isRefresh = true) { _, msg ->
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                }
            }
            // A subject/search filter may be narrower than a non-empty grade catalogue.
            else if (filteredBooks.isEmpty()) {
                item {
                    GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.library_no_matching_books),
                                color = TextSecondary,
                                fontSize = tanweerTextSize(13f),
                                textAlign = TextAlign.Center
                            )
                            TextButton(onClick = {
                                selectedSubjectFilter = null
                                includeSubSubjects = false
                                searchQuery = ""
                            }) {
                                Text(stringResource(R.string.library_show_all_books), color = CyanAccent)
                            }
                        }
                    }
                }
            }
            // Render Books based on Current View Mode (Default: Wooden Shelf)
            else {
                when (currentViewMode) {
                    LibraryViewMode.WOODEN_SHELF -> {
                        item {
                            WoodenBookshelfView(
                                books = filteredBooks,
                                downloadedMap = downloadedBooksMap,
                                onSelectBook = { book ->
                                    selectedBookForDetail = book
                                },
                                onOpenBook = { book ->
                                    viewModel.openBookInPdfReader(book)
                                }
                            )
                        }
                    }

                    LibraryViewMode.CARDS_3D -> {
                        items(filteredBooks, key = { it.id }) { book ->
                            Canvas3DBookCard(
                                book = book,
                                isDownloaded = downloadedBooksMap[book.id] == true,
                                onDownload = {
                                    viewModel.openBookInPdfReader(book)
                                }
                            )
                        }
                    }

                    LibraryViewMode.LIST_VIEW -> {
                        items(filteredBooks, key = { it.id }) { book ->
                            ListViewBookItem(
                                book = book,
                                isDownloaded = downloadedBooksMap[book.id] == true,
                                onOpen = { viewModel.openBookInPdfReader(book) }
                            )
                        }
                    }

                    LibraryViewMode.SCATTERED_DESK -> {
                        item {
                            ScatteredDeskView(
                                books = filteredBooks,
                                downloadedMap = downloadedBooksMap,
                                onSelectBook = { book ->
                                    selectedBookForDetail = book
                                },
                                onOpenBook = { book ->
                                    viewModel.openBookInPdfReader(book)
                                }
                            )
                        }
                    }

                    LibraryViewMode.COVER_FLOW -> {
                        item {
                            CoverFlow3DView(
                                books = filteredBooks,
                                downloadedMap = downloadedBooksMap,
                                onOpenBook = { book ->
                                    viewModel.openBookInPdfReader(book)
                                }
                            )
                        }
                    }
                }
            }
        }

        // View Mode Selector Bottom Sheet (Clean & Elegant)
        if (isViewModeSheetOpen) {
            ModalBottomSheet(
                onDismissRequest = { isViewModeSheetOpen = false },
                containerColor = MidnightSurface,
                dragHandle = { BottomSheetDefaults.DragHandle(color = CyanAccent) }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.library_view_mode_sheet_title),
                        fontSize = tanweerTextSize(16f),
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    LibraryViewMode.values().forEach { mode ->
                        val isSelected = currentViewMode == mode
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (isSelected) CyanGlow else GlassSurface)
                                .border(
                                    1.dp,
                                    if (isSelected) CyanAccent else GlassBorderSubtle,
                                    RoundedCornerShape(14.dp)
                                )
                                .clickable {
                                    currentViewMode = mode
                                    isViewModeSheetOpen = false
                                }
                                .padding(14.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(text = mode.icon, fontSize = tanweerTextSize(24f))
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column {
                                        Text(
                                            text = stringResource(mode.titleRes),
                                            fontSize = tanweerTextSize(14f),
                                            fontWeight = FontWeight.Bold,
                                            color = if (isSelected) CyanAccent else TextPrimary
                                        )
                                        Text(
                                            text = stringResource(mode.descRes),
                                            fontSize = tanweerTextSize(11f),
                                            color = TextSecondary,
                                            maxLines = 2
                                        )
                                    }
                                }

                                if (isSelected) {
                                    Icon(Icons.Default.CheckCircle, contentDescription = stringResource(R.string.library_selected_cd), tint = CyanAccent, modifier = Modifier.size(20.dp))
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }

        // Storage Management Bottom Sheet (lists every real downloaded edition, including alternates)
        if (isStorageSheetOpen) {
            val storageStats = remember(refreshTrigger, storageItems) { pdfManager.getStorageStats() }
            val totalBytes = storageItems.sumOf { it.sizeBytes }.takeIf { it > 0L } ?: storageStats.totalUsedBytes
            var confirmDeleteAll by remember { mutableStateOf(false) }
            var itemToDelete by remember { mutableStateOf<TanweerRepository.StorageManagerItem?>(null) }
            var storageSortBy by remember { mutableStateOf("SIZE") }
            var wifiOnlyEnabled by remember { mutableStateOf(pdfManager.isWifiOnlyEnabled()) }
            var cellularAllowed by remember { mutableStateOf(pdfManager.isCellularAllowed()) }

            val sortedStorageItems = remember(storageItems, storageSortBy) {
                when (storageSortBy) {
                    "SIZE" -> storageItems.sortedByDescending { it.sizeBytes }
                    "NAME" -> storageItems.sortedBy { it.title }
                    else -> storageItems
                }
            }
            var classifiedUnlinked by remember {
                mutableStateOf<List<com.magd.tanweer.data.pdf.PdfBookManager.ClassifiedDiskFile>>(emptyList())
            }
            var confirmDiscardCorruptBackups by remember { mutableStateOf(false) }
            var confirmDiscardStalePartials by remember { mutableStateOf(false) }
            var stalePartialFiles by remember { mutableStateOf<List<java.io.File>>(emptyList()) }
            LaunchedEffect(isStorageSheetOpen, refreshTrigger, storageItems) {
                if (isStorageSheetOpen) {
                    val loaded = withContext(Dispatchers.IO) {
                        val tracked = viewModel.repository.getTrackedDownloadedPaths()
                        pdfManager.classifyUnlinkedBookFiles(tracked) to pdfManager.listStaleResumablePartials()
                    }
                    classifiedUnlinked = loaded.first
                    stalePartialFiles = loaded.second
                }
            }
            val orphanFiles = remember(classifiedUnlinked) {
                classifiedUnlinked.filter {
                    it.category == com.magd.tanweer.data.pdf.PdfBookManager.DiskFileCategory.ORPHAN_COMPLETED_PDF
                }.map { it.file }
            }
            val resumableOrActiveFiles = remember(classifiedUnlinked) {
                classifiedUnlinked.filter {
                    it.category == com.magd.tanweer.data.pdf.PdfBookManager.DiskFileCategory.ACTIVE_DOWNLOAD ||
                        it.category == com.magd.tanweer.data.pdf.PdfBookManager.DiskFileCategory.RESUMABLE_PARTIAL
                }.map { it.file }
            }
            val corruptBackupFiles = remember(classifiedUnlinked) {
                classifiedUnlinked.filter {
                    it.category == com.magd.tanweer.data.pdf.PdfBookManager.DiskFileCategory.CORRUPT_BACKUP
                }.map { it.file }
            }
            val orphanTotalBytes = remember(orphanFiles) { orphanFiles.sumOf { it.length() } }
            val corruptBackupBytes = remember(corruptBackupFiles) { corruptBackupFiles.sumOf { it.length() } }
            val stalePartialBytes = remember(stalePartialFiles) { stalePartialFiles.sumOf { it.length() } }

            ModalBottomSheet(
                onDismissRequest = { isStorageSheetOpen = false },
                containerColor = MidnightSurface,
                dragHandle = { BottomSheetDefaults.DragHandle(color = CyanAccent) }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp)
                        .padding(bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Sheet Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("💾", fontSize = tanweerTextSize(22f))
                            Column {
                                Text(
                                    text = stringResource(R.string.library_storage_sheet_title),
                                    fontSize = tanweerTextSize(16f),
                                    fontWeight = FontWeight.Bold,
                                    color = TextPrimary
                                )
                                Text(
                                    text = stringResource(R.string.library_storage_downloaded_count, storageItems.size),
                                    fontSize = tanweerTextSize(11f),
                                    color = TextSecondary
                                )
                            }
                        }

                        if (storageItems.isNotEmpty()) {
                            TextButton(
                                onClick = { confirmDeleteAll = true },
                                colors = ButtonDefaults.textButtonColors(contentColor = RubyRed),
                                modifier = Modifier.minimumInteractiveComponentSize().testTag("library_storage_delete_all_button")
                            ) {
                                Text(stringResource(R.string.library_storage_delete_all_btn), fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    // Total Size & Device Free Space Card
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        backgroundColor = GlassSurface,
                        borderColor = CyanAccent.copy(alpha = 0.3f)
                    ) {
                        Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text(stringResource(R.string.library_storage_total_label), fontSize = tanweerTextSize(12f), color = TextSecondary)
                                    Text(
                                        text = pdfManager.formatFileSize(totalBytes),
                                        fontSize = tanweerTextSize(20f),
                                        fontWeight = FontWeight.Black,
                                        color = CyanAccent
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(CyanGlow)
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = stringResource(if (totalBytes > 0) R.string.library_storage_safe_pill else R.string.library_storage_none_pill),
                                        fontSize = tanweerTextSize(11f),
                                        color = CyanAccent,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            Text(
                                text = stringResource(R.string.library_storage_free_space, pdfManager.formatFileSize(storageStats.freeDeviceBytes)),
                                fontSize = tanweerTextSize(11f),
                                color = TextSecondary
                            )
                        }
                    }

                    // Network Download Policy Controls (Wi-Fi-only default + explicit cellular override)
                    GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightBackground) {
                        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.library_storage_wifi_only),
                                    fontSize = tanweerTextSize(12f),
                                    color = TextPrimary,
                                    modifier = Modifier.weight(1f)
                                )
                                Switch(
                                    checked = wifiOnlyEnabled,
                                    onCheckedChange = {
                                        wifiOnlyEnabled = it
                                        pdfManager.setWifiOnlyEnabled(it)
                                    }
                                )
                            }
                            if (wifiOnlyEnabled) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = stringResource(R.string.library_storage_allow_cellular),
                                        fontSize = tanweerTextSize(12f),
                                        color = TextSecondary,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Switch(
                                        checked = cellularAllowed,
                                        onCheckedChange = {
                                            cellularAllowed = it
                                            pdfManager.setCellularAllowed(it)
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // Orphaned Disk Files Cleanup Card (verified abandoned completed PDFs ONLY)
                    if (orphanFiles.isNotEmpty()) {
                        GlassCard(
                            modifier = Modifier.fillMaxWidth().testTag("storage_orphans_card"),
                            backgroundColor = MidnightBackground,
                            borderColor = WarmAmber.copy(alpha = 0.45f)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = stringResource(R.string.library_storage_orphans_title, orphanFiles.size),
                                        fontSize = tanweerTextSize(12f),
                                        fontWeight = FontWeight.Bold,
                                        color = WarmAmber
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.library_storage_orphans_desc,
                                            pdfManager.formatFileSize(orphanTotalBytes)
                                        ),
                                        fontSize = tanweerTextSize(10f),
                                        color = TextSecondary
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            val report = withContext(Dispatchers.IO) {
                                                val tracked = viewModel.repository.getTrackedDownloadedPaths()
                                                val trackedCanonical = tracked.mapNotNull {
                                                    it.trim().takeIf { p -> p.isNotEmpty() }?.let { p ->
                                                        runCatching { java.io.File(p).canonicalPath }.getOrElse { p }
                                                    }
                                                }.toSet()
                                                pdfManager.deleteOrphanedBookFilesDetailed(
                                                    trackedPaths = tracked,
                                                    includeCorruptBackups = false,
                                                    isPathProtectedNow = { file ->
                                                        val canonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
                                                        canonical in trackedCanonical
                                                    }
                                                )
                                            }
                                            refreshTrigger++
                                            val msg = if (report.failedFiles > 0) {
                                                context.getString(
                                                    R.string.library_storage_orphans_cleanup_report_partial,
                                                    report.deletedFiles,
                                                    report.keptFiles,
                                                    report.failedFiles
                                                )
                                            } else {
                                                context.getString(
                                                    R.string.library_storage_orphans_cleanup_report,
                                                    report.deletedFiles,
                                                    report.keptFiles,
                                                    pdfManager.formatFileSize(report.reclaimedBytes)
                                                )
                                            }
                                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                        }
                                    },
                                    modifier = Modifier.minimumInteractiveComponentSize().testTag("storage_orphans_cleanup_button")
                                ) {
                                    Text(
                                        text = stringResource(R.string.library_storage_orphans_cleanup_btn),
                                        fontSize = tanweerTextSize(11f),
                                        color = WarmAmber,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }

                    // Protected files summary (active/resumable partials & preserved corrupt backups)
                    if (resumableOrActiveFiles.isNotEmpty() || corruptBackupFiles.isNotEmpty()) {
                        GlassCard(
                            modifier = Modifier.fillMaxWidth().testTag("storage_protected_files_card"),
                            backgroundColor = MidnightBackground,
                            borderColor = CyanAccent.copy(alpha = 0.3f)
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (resumableOrActiveFiles.isNotEmpty()) {
                                    Text(
                                        text = stringResource(
                                            R.string.library_storage_protected_partials,
                                            resumableOrActiveFiles.size
                                        ),
                                        fontSize = tanweerTextSize(11f),
                                        color = CyanAccent,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                                if (stalePartialFiles.isNotEmpty()) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = stringResource(
                                                R.string.library_storage_stale_partials,
                                                stalePartialFiles.size,
                                                pdfManager.formatFileSize(stalePartialBytes)
                                            ),
                                            fontSize = tanweerTextSize(11f),
                                            color = WarmAmber,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(
                                            onClick = { confirmDiscardStalePartials = true },
                                            colors = ButtonDefaults.textButtonColors(contentColor = WarmAmber),
                                            modifier = Modifier.minimumInteractiveComponentSize().testTag("storage_discard_stale_partials_button")
                                        ) {
                                            Text(
                                                text = stringResource(R.string.library_storage_discard_stale_partials_btn),
                                                fontSize = tanweerTextSize(11f),
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                                if (corruptBackupFiles.isNotEmpty()) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = stringResource(
                                                R.string.library_storage_protected_corrupt_backups,
                                                corruptBackupFiles.size,
                                                pdfManager.formatFileSize(corruptBackupBytes)
                                            ),
                                            fontSize = tanweerTextSize(11f),
                                            color = TextSecondary,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(
                                            onClick = { confirmDiscardCorruptBackups = true },
                                            colors = ButtonDefaults.textButtonColors(contentColor = RubyRed),
                                            modifier = Modifier.minimumInteractiveComponentSize().testTag("storage_discard_corrupt_backups_button")
                                        ) {
                                            Text(
                                                text = stringResource(R.string.library_storage_discard_corrupt_btn),
                                                fontSize = tanweerTextSize(11f),
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (confirmDiscardCorruptBackups) {
                        AlertDialog(
                            onDismissRequest = { confirmDiscardCorruptBackups = false },
                            title = { Text(stringResource(R.string.library_storage_discard_corrupt_title)) },
                            text = {
                                Text(
                                    stringResource(
                                        R.string.library_storage_discard_corrupt_body,
                                        corruptBackupFiles.size,
                                        pdfManager.formatFileSize(corruptBackupBytes)
                                    )
                                )
                            },
                            confirmButton = {
                                Button(
                                    onClick = {
                                        confirmDiscardCorruptBackups = false
                                        scope.launch {
                                            val report = withContext(Dispatchers.IO) {
                                                val tracked = viewModel.repository.getTrackedDownloadedPaths()
                                                pdfManager.deleteOrphanedBookFilesDetailed(
                                                    trackedPaths = tracked,
                                                    includeCorruptBackups = true
                                                )
                                            }
                                            refreshTrigger++
                                            val msg = if (report.failedFiles > 0) {
                                                context.getString(
                                                    R.string.library_storage_orphans_cleanup_report_partial,
                                                    report.deletedFiles,
                                                    report.keptFiles,
                                                    report.failedFiles
                                                )
                                            } else {
                                                context.getString(
                                                    R.string.library_storage_orphans_cleanup_report,
                                                    report.deletedFiles,
                                                    report.keptFiles,
                                                    pdfManager.formatFileSize(report.reclaimedBytes)
                                                )
                                            }
                                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = RubyRed),
                                    modifier = Modifier.testTag("storage_discard_corrupt_confirm_button")
                                ) {
                                    Text(stringResource(R.string.library_storage_discard_corrupt_confirm_btn))
                                }
                            },
                            dismissButton = {
                                OutlinedButton(onClick = { confirmDiscardCorruptBackups = false }) {
                                    Text(stringResource(R.string.common_cancel))
                                }
                            }
                        )
                    }

                    if (confirmDiscardStalePartials) {
                        AlertDialog(
                            onDismissRequest = { confirmDiscardStalePartials = false },
                            title = { Text(stringResource(R.string.library_storage_discard_stale_partials_title)) },
                            text = {
                                Text(
                                    stringResource(
                                        R.string.library_storage_discard_stale_partials_body,
                                        stalePartialFiles.size,
                                        pdfManager.formatFileSize(stalePartialBytes)
                                    )
                                )
                            },
                            confirmButton = {
                                Button(
                                    onClick = {
                                        confirmDiscardStalePartials = false
                                        scope.launch {
                                            val report = withContext(Dispatchers.IO) {
                                                val tracked = viewModel.repository.getTrackedDownloadedPaths()
                                                val trackedCanonical = tracked.mapNotNull { raw ->
                                                    raw.trim().takeIf { it.isNotEmpty() }?.let {
                                                        runCatching { java.io.File(it).canonicalPath }.getOrElse { it }
                                                    }
                                                }.toSet()
                                                pdfManager.deleteStalePartialDownloadsDetailed(
                                                    trackedPaths = tracked,
                                                    isPathProtectedNow = { file ->
                                                        val canonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
                                                        canonical in trackedCanonical
                                                    }
                                                )
                                            }
                                            refreshTrigger++
                                            val msg = if (report.failedFiles > 0) {
                                                context.getString(
                                                    R.string.library_storage_orphans_cleanup_report_partial,
                                                    report.deletedFiles,
                                                    report.keptFiles,
                                                    report.failedFiles
                                                )
                                            } else {
                                                context.getString(
                                                    R.string.library_storage_orphans_cleanup_report,
                                                    report.deletedFiles,
                                                    report.keptFiles,
                                                    pdfManager.formatFileSize(report.reclaimedBytes)
                                                )
                                            }
                                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = WarmAmber),
                                    modifier = Modifier.testTag("storage_discard_stale_partials_confirm_button")
                                ) {
                                    Text(stringResource(R.string.library_storage_discard_stale_partials_confirm_btn))
                                }
                            },
                            dismissButton = {
                                OutlinedButton(onClick = { confirmDiscardStalePartials = false }) {
                                    Text(stringResource(R.string.common_cancel))
                                }
                            }
                        )
                    }

                    // Sort Chips
                    if (storageItems.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(stringResource(R.string.library_storage_sort_label), fontSize = tanweerTextSize(11f), color = TextSecondary)
                            FilterChip(
                                selected = storageSortBy == "SIZE",
                                onClick = { storageSortBy = "SIZE" },
                                label = { Text(stringResource(R.string.library_storage_sort_size), fontSize = tanweerTextSize(11f)) }
                            )
                            FilterChip(
                                selected = storageSortBy == "NAME",
                                onClick = { storageSortBy = "NAME" },
                                label = { Text(stringResource(R.string.library_storage_sort_name), fontSize = tanweerTextSize(11f)) }
                            )
                        }
                    }

                    // Downloaded Editions List (includes alternate editions)
                    if (sortedStorageItems.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(R.string.library_storage_empty_msg),
                                fontSize = tanweerTextSize(13f),
                                color = TextSecondary
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 280.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(sortedStorageItems, key = { it.editionId }) { item ->
                                val edBadge = item.editionLabel.ifBlank { item.publicationYear?.toString().orEmpty() }
                                GlassCard(
                                    modifier = Modifier.fillMaxWidth().testTag("storage_item_${item.editionId}"),
                                    backgroundColor = MidnightBackground
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            Text("📕", fontSize = tanweerTextSize(20f))
                                            Column {
                                                Text(
                                                    text = item.title,
                                                    fontSize = tanweerTextSize(13f),
                                                    fontWeight = FontWeight.Bold,
                                                    color = TextPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = listOfNotNull(
                                                        item.subjectName.takeIf { it.isNotBlank() },
                                                        edBadge.takeIf { it.isNotBlank() },
                                                        pdfManager.formatFileSize(item.sizeBytes)
                                                    ).joinToString(" • "),
                                                    fontSize = tanweerTextSize(11f),
                                                    color = TextSecondary
                                                )
                                                if (item.isAlternateEdition) {
                                                    Text(
                                                        text = stringResource(R.string.library_storage_alternate_edition_badge),
                                                        fontSize = tanweerTextSize(10f),
                                                        color = WarmAmber,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                }
                                                when (item.status) {
                                                    TanweerRepository.StorageItemStatus.MISSING_FILE -> Text(
                                                        text = stringResource(R.string.library_storage_status_missing),
                                                        fontSize = tanweerTextSize(10f),
                                                        color = RubyRed,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                    TanweerRepository.StorageItemStatus.CORRUPT -> Text(
                                                        text = stringResource(R.string.library_storage_status_corrupt),
                                                        fontSize = tanweerTextSize(10f),
                                                        color = RubyRed,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                    TanweerRepository.StorageItemStatus.OK -> Unit
                                                }
                                            }
                                        }

                                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                            IconButton(
                                                onClick = {
                                                    viewModel.toggleBookPinOffline(activeUserId, item.editionId) {
                                                        refreshTrigger++
                                                    }
                                                },
                                                modifier = Modifier.minimumInteractiveComponentSize()
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.PushPin,
                                                    contentDescription = stringResource(if (item.isPinnedOffline) R.string.library_unpin_offline else R.string.library_pin_offline),
                                                    tint = if (item.isPinnedOffline) EmeraldGreen else TextMuted,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }

                                            IconButton(
                                                onClick = {
                                                    isStorageSheetOpen = false
                                                    viewModel.openBookInPdfReader(item.bookItem)
                                                },
                                                modifier = Modifier.minimumInteractiveComponentSize()
                                            ) {
                                                Icon(Icons.Default.MenuBook, contentDescription = stringResource(R.string.library_storage_read_cd), tint = CyanAccent, modifier = Modifier.size(18.dp))
                                            }

                                            IconButton(
                                                onClick = { itemToDelete = item },
                                                modifier = Modifier.minimumInteractiveComponentSize().testTag("storage_delete_${item.editionId}")
                                            ) {
                                                Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.library_storage_delete_cd), tint = RubyRed, modifier = Modifier.size(18.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Confirm Delete Single Edition Dialog (notes, bookmarks & progress preserved)
            if (itemToDelete != null) {
                val target = itemToDelete!!
                AlertDialog(
                    onDismissRequest = { itemToDelete = null },
                    title = { Text(stringResource(R.string.library_delete_book_title), fontSize = tanweerTextSize(16f), fontWeight = FontWeight.Bold) },
                    text = { Text(stringResource(R.string.library_delete_confirm_body, target.title)) },
                    confirmButton = {
                        Button(
                            onClick = {
                                scope.launch {
                                    val result = viewModel.repository.deleteDownloadedEditionAndFileDetailed(target.editionId) { edId, trackedPath ->
                                        pdfManager.deleteBookFileDetailed(edId, trackedPath)
                                    }
                                    refreshTrigger++
                                    itemToDelete = null
                                    val msg = when (result.status) {
                                        com.magd.tanweer.data.pdf.PdfBookManager.FileDeleteStatus.DELETED ->
                                            context.getString(R.string.library_delete_book_success)
                                        com.magd.tanweer.data.pdf.PdfBookManager.FileDeleteStatus.MISSING_ALREADY ->
                                            context.getString(R.string.library_storage_delete_missing_cleaned)
                                        com.magd.tanweer.data.pdf.PdfBookManager.FileDeleteStatus.FAILED ->
                                            context.getString(R.string.library_storage_delete_failed)
                                    }
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = RubyRed)
                        ) {
                            Text(stringResource(R.string.library_delete_book_confirm), color = Color.White)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { itemToDelete = null }) { Text(stringResource(R.string.common_cancel)) }
                    }
                )
            }

            // Confirm Delete All Editions Dialog
            if (confirmDeleteAll) {
                AlertDialog(
                    onDismissRequest = { confirmDeleteAll = false },
                    title = { Text(stringResource(R.string.library_delete_all_title), fontSize = tanweerTextSize(16f), fontWeight = FontWeight.Bold) },
                    text = { Text(stringResource(R.string.library_delete_all_body, storageItems.size, pdfManager.formatFileSize(totalBytes))) },
                    confirmButton = {
                        Button(
                            onClick = {
                                scope.launch {
                                    val result = viewModel.repository.deleteAllDownloadedEditionsAndFilesDetailed { edId, trackedPath ->
                                        pdfManager.deleteBookFileDetailed(edId, trackedPath)
                                    }
                                    refreshTrigger++
                                    confirmDeleteAll = false
                                    val msg = if (result.failedFiles > 0) {
                                        context.getString(
                                            R.string.library_storage_delete_all_partial,
                                            result.deletedFiles,
                                            result.missingAlready,
                                            result.failedFiles
                                        )
                                    } else {
                                        context.getString(R.string.library_delete_all_success, result.deletedFiles + result.missingAlready)
                                    }
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = RubyRed)
                        ) {
                            Text(stringResource(R.string.library_delete_all_confirm), color = Color.White)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmDeleteAll = false }) { Text(stringResource(R.string.common_cancel)) }
                    }
                )
            }
        }

        // Legacy Data Recovery Review Sheet (ambiguous resolution + accessible archive)
        if (isLegacyRecoverySheetOpen && activeUserId != LEGACY_UNASSIGNED_USER_ID) {
            val snapshot = legacyRecoverySnapshot
            ModalBottomSheet(
                onDismissRequest = { isLegacyRecoverySheetOpen = false },
                containerColor = MidnightSurface,
                dragHandle = { BottomSheetDefaults.DragHandle(color = WarmAmber) }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp)
                        .padding(bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.library_legacy_sheet_title),
                        fontSize = tanweerTextSize(16f),
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary
                    )
                    Text(
                        text = stringResource(R.string.library_legacy_sheet_subtitle),
                        fontSize = tanweerTextSize(11f),
                        color = TextSecondary
                    )

                    if (snapshot == null || (snapshot.totalUnassignedCount == 0 && snapshot.archivedGroups.isEmpty())) {
                        Text(
                            text = stringResource(R.string.library_legacy_empty_resolved),
                            fontSize = tanweerTextSize(12f),
                            color = EmeraldGreen
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (snapshot.confirmedCount > 0 || snapshot.confirmedPrefsKeysCount > 0) {
                                item {
                                    GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
                                        Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            if (snapshot.confirmedCount > 0) {
                                                Text(
                                                    text = stringResource(R.string.library_legacy_confirmed_section, snapshot.confirmedCount),
                                                    fontSize = tanweerTextSize(12f),
                                                    fontWeight = FontWeight.Bold,
                                                    color = EmeraldGreen
                                                )
                                            }
                                            if (snapshot.confirmedPrefsKeysCount > 0) {
                                                Text(
                                                    text = stringResource(R.string.library_legacy_prefs_notice, snapshot.confirmedPrefsKeysCount),
                                                    fontSize = tanweerTextSize(11f),
                                                    color = TextSecondary
                                                )
                                            }
                                            TextButton(
                                                onClick = {
                                                    viewModel.claimLegacyReadingRecordsDetailedForUser(activeUserId) { outcome ->
                                                        legacyUnassignedCount = outcome.remainingCount
                                                        refreshTrigger++
                                                        if (!outcome.isSuccess) {
                                                            Toast.makeText(
                                                                context,
                                                                context.getString(R.string.library_legacy_claim_failed_toast),
                                                                Toast.LENGTH_LONG
                                                            ).show()
                                                        }
                                                    }
                                                },
                                                modifier = Modifier.minimumInteractiveComponentSize().align(Alignment.End)
                                            ) {
                                                Text(stringResource(R.string.library_legacy_claim_btn), color = EmeraldGreen, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }

                            if (snapshot.ambiguousGroups.isNotEmpty()) {
                                item {
                                    Text(
                                        text = stringResource(R.string.library_legacy_ambiguous_section, snapshot.ambiguousGroups.size),
                                        fontSize = tanweerTextSize(12f),
                                        fontWeight = FontWeight.Bold,
                                        color = WarmAmber
                                    )
                                }
                                items(snapshot.ambiguousGroups, key = { "amb_${it.legacyBookId}" }) { group ->
                                    LegacyGroupCard(
                                        group = group,
                                        showArchiveButton = true,
                                        onAssignEdition = { chosenEditionId ->
                                            scope.launch {
                                                val ok = viewModel.repository.resolveLegacyBookToEdition(activeUserId, group.legacyBookId, chosenEditionId)
                                                refreshTrigger++
                                                val toastRes = if (ok) R.string.library_legacy_assigned_toast else R.string.library_legacy_assign_failed_toast
                                                Toast.makeText(context, context.getString(toastRes), Toast.LENGTH_LONG).show()
                                            }
                                        },
                                        onKeepArchived = {
                                            scope.launch {
                                                val ok = viewModel.repository.keepLegacyBookInArchive(activeUserId, group.legacyBookId)
                                                refreshTrigger++
                                                val toastRes = if (ok) R.string.library_legacy_archived_toast else R.string.library_legacy_archive_failed_toast
                                                Toast.makeText(context, context.getString(toastRes), Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    )
                                }
                            }

                            if (snapshot.archivedGroups.isNotEmpty()) {
                                item {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = stringResource(R.string.library_legacy_archived_section, snapshot.archivedGroups.size),
                                            fontSize = tanweerTextSize(12f),
                                            fontWeight = FontWeight.Bold,
                                            color = CyanAccent
                                        )
                                        if (snapshot.archivedPrefsKeysCount > 0) {
                                            Text(
                                                text = stringResource(R.string.library_legacy_archived_prefs_section_note, snapshot.archivedPrefsKeysCount),
                                                fontSize = tanweerTextSize(10f),
                                                color = TextSecondary
                                            )
                                        }
                                    }
                                }
                                items(snapshot.archivedGroups, key = { "arch_${it.legacyBookId}" }) { group ->
                                    LegacyGroupCard(
                                        group = group,
                                        showArchiveButton = false,
                                        onAssignEdition = { chosenEditionId ->
                                            scope.launch {
                                                val ok = viewModel.repository.resolveLegacyBookToEdition(activeUserId, group.legacyBookId, chosenEditionId)
                                                refreshTrigger++
                                                val toastRes = if (ok) R.string.library_legacy_assigned_toast else R.string.library_legacy_assign_failed_toast
                                                Toast.makeText(context, context.getString(toastRes), Toast.LENGTH_LONG).show()
                                            }
                                        },
                                        onKeepArchived = {}
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        if (selectedBookForDetail != null) {
            val book = selectedBookForDetail!!
            val familyId = book.bookFamilyId.ifBlank { book.id }
            val familyEditions by remember(viewModel, familyId) {
                viewModel.observeEditionsForFamily(familyId)
            }.collectAsStateWithLifecycle(initialValue = emptyList())
            val isDownloaded = downloadedBooksMap[book.id] == true
            var confirmDeleteSingleDetail by remember(book.id) { mutableStateOf(false) }

            BookDetailsModal(
                onDismissRequest = { selectedBookForDetail = null },
                dismissContentDescription = stringResource(R.string.library_book_details_dismiss)
            ) {
                Canvas3DBookCard(
                    book = book,
                    isDownloaded = isDownloaded,
                    onDownload = {
                        selectedBookForDetail = null
                        viewModel.openBookInPdfReader(book)
                    }
                )

                // Quick Favorite & Pin-Offline Actions
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = {
                            viewModel.toggleBookFavorite(activeUserId, book.id)
                            selectedBookForDetail = book.copy(isFavorite = !book.isFavorite)
                        },
                        modifier = Modifier.weight(1f).testTag("book_details_favorite_button")
                    ) {
                        Icon(
                            imageVector = if (book.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                            contentDescription = null,
                            tint = if (book.isFavorite) RubyRed else TextSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(if (book.isFavorite) R.string.library_favorite_remove else R.string.library_favorite_add),
                            fontSize = tanweerTextSize(11f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            viewModel.toggleBookPinOffline(activeUserId, book.id) { pinned ->
                                selectedBookForDetail = book.copy(isPinnedOffline = pinned)
                            }
                        },
                        modifier = Modifier.weight(1f).testTag("book_details_pin_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.PushPin,
                            contentDescription = null,
                            tint = if (book.isPinnedOffline) EmeraldGreen else TextSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(if (book.isPinnedOffline) R.string.library_unpin_offline else R.string.library_pin_offline),
                            fontSize = tanweerTextSize(11f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Metadata details (track, pages, source, needs_review, original filename)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(GlassSurface)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val trackName = SubjectNormalizer.trackDisplayName(book.track)
                    Text(
                        text = listOfNotNull(
                            SchoolHierarchy.getGradeName(book.gradeId),
                            trackName.takeIf { it.isNotBlank() },
                            book.pageCount.takeIf { it > 0 }?.let { "$it ص" }
                        ).joinToString(" • "),
                        fontSize = tanweerTextSize(11f),
                        color = CyanAccent,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = stringResource(R.string.library_same_curriculum_note, book.curriculumName),
                        fontSize = tanweerTextSize(10f),
                        color = TextSecondary
                    )
                    when (book.volumeKind) {
                        "combined_full_copy" -> Text(
                            text = stringResource(R.string.library_volume_combined_full),
                            fontSize = tanweerTextSize(11f),
                            fontWeight = FontWeight.Bold,
                            color = EmeraldGreen
                        )
                        "unsegmented_complete" -> Text(
                            text = stringResource(R.string.library_volume_unsegmented),
                            fontSize = tanweerTextSize(11f),
                            fontWeight = FontWeight.Medium,
                            color = WarmAmber
                        )
                    }
                    when (book.anomalyTreatment) {
                        "inferred_part_1" -> Text(
                            text = stringResource(R.string.library_anomaly_inferred_part_1),
                            fontSize = tanweerTextSize(10f),
                            color = WarmAmber,
                            fontWeight = FontWeight.Medium
                        )
                        "unsegmented_complete_with_part_1_only" -> Text(
                            text = stringResource(R.string.library_anomaly_unsegmented_with_p1),
                            fontSize = tanweerTextSize(10f),
                            color = WarmAmber,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    if (!book.ageRangeYears.isNullOrBlank()) {
                        Text(
                            text = stringResource(R.string.library_age_range_label, book.ageRangeYears.orEmpty()),
                            fontSize = tanweerTextSize(11f),
                            color = TextSecondary
                        )
                    }
                    if (!book.sourceNote.isNullOrBlank()) {
                        Text(
                            text = stringResource(R.string.library_source_note_label, book.sourceNote.orEmpty()),
                            fontSize = tanweerTextSize(10f),
                            color = TextSecondary
                        )
                    }
                    if (!book.partDetectionNote.isNullOrBlank()) {
                        Text(
                            text = stringResource(R.string.library_part_detection_note_label, book.partDetectionNote.orEmpty()),
                            fontSize = tanweerTextSize(10f),
                            color = TextSecondary
                        )
                    }
                    if (!book.sourceName.isNullOrBlank()) {
                        Text(
                            text = stringResource(R.string.library_source_label, book.sourceName.orEmpty()),
                            fontSize = tanweerTextSize(11f),
                            color = TextSecondary
                        )
                    }
                    if (book.needsReview) {
                        Text(
                            text = stringResource(R.string.library_needs_review_badge),
                            fontSize = tanweerTextSize(11f),
                            fontWeight = FontWeight.Bold,
                            color = WarmAmber
                        )
                        if (!book.originalFileName.isNullOrBlank()) {
                            Text(
                                text = stringResource(R.string.library_original_name_label, book.originalFileName.orEmpty()),
                                fontSize = tanweerTextSize(10f),
                                color = TextMuted
                            )
                        }
                    }
                }

                // Alternate edition already downloaded notice (never opens the wrong edition file automatically)
                if (!isDownloaded && book.alternateEditionDownloaded && !book.alternateDownloadedEditionLabel.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(CyanGlow)
                            .border(1.dp, CyanAccent.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.DownloadDone, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(18.dp))
                        Text(
                            text = stringResource(R.string.library_alternate_edition_downloaded, book.alternateDownloadedEditionLabel.orEmpty()),
                            fontSize = tanweerTextSize(11f),
                            color = CyanAccent,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                // Non-destructive newer edition notice (never auto-switches)
                if (book.hasNewerEdition) {
                    val newerLabel = familyEditions.maxByOrNull { it.publicationYear ?: 0 }?.editionLabel ?: "2017"
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(WarmAmber.copy(alpha = 0.14f))
                            .border(1.dp, WarmAmber.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.NewReleases, contentDescription = null, tint = WarmAmber, modifier = Modifier.size(18.dp))
                        Text(
                            text = stringResource(R.string.library_newer_edition_available, newerLabel),
                            fontSize = tanweerTextSize(11f),
                            color = WarmAmber,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                // Edition Switcher (when the family has 2+ editions)
                if (familyEditions.size > 1) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.library_edition_switch_title),
                            fontSize = tanweerTextSize(12f),
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary
                        )
                        familyEditions.forEach { ed ->
                            val isSelectedEd = ed.editionId == book.id
                            val isEdDownloaded = pdfManager.isBookDownloaded(ed.editionId)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (isSelectedEd) CyanGlow else MidnightBackground)
                                    .border(1.dp, if (isSelectedEd) CyanAccent else GlassBorderSubtle, RoundedCornerShape(12.dp))
                                    .clickable {
                                        viewModel.setUserPreferredEdition(activeUserId, familyId, ed.editionId)
                                        val altDownloaded = familyEditions.firstOrNull { candidate ->
                                            candidate.editionId != ed.editionId && pdfManager.isBookDownloaded(candidate.editionId)
                                        }
                                        val snapshotMeta = com.magd.tanweer.data.model.CatalogV2MetadataStore.getForSnapshot(
                                            ed.snapshotId,
                                            context
                                        )
                                        val projected = BookCatalogResolver.projectEditionWithMetadata(
                                            edition = ed,
                                            familyEditions = familyEditions,
                                            snapshotMeta = snapshotMeta,
                                            isDownloadedOffline = isEdDownloaded,
                                            alternateDownloadedEditionId = altDownloaded?.editionId,
                                            alternateDownloadedEditionLabel = altDownloaded?.editionLabel
                                        )
                                        selectedBookForDetail = projected
                                        scope.launch(Dispatchers.IO) {
                                            val flag = viewModel.repository.getUserBookFlagSync(activeUserId, ed.editionId)
                                            val dl = viewModel.repository.getDownloadedEditionFileSync(ed.editionId)
                                            val reallyDownloaded = viewModel.repository.isLocalEditionFilePresent(dl) || isEdDownloaded
                                            val freshMeta = com.magd.tanweer.data.model.CatalogV2MetadataStore.getForSnapshot(
                                                ed.snapshotId,
                                                context
                                            )
                                            val refreshed = BookCatalogResolver.projectEditionWithMetadata(
                                                edition = ed,
                                                familyEditions = familyEditions,
                                                snapshotMeta = freshMeta,
                                                isDownloadedOffline = reallyDownloaded,
                                                alternateDownloadedEditionId = altDownloaded?.editionId,
                                                alternateDownloadedEditionLabel = altDownloaded?.editionLabel,
                                                userFlag = flag,
                                                downloadedFile = dl
                                            )
                                            withContext(Dispatchers.Main) {
                                                if (selectedBookForDetail?.id == ed.editionId) {
                                                    selectedBookForDetail = refreshed
                                                }
                                            }
                                        }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                val hasDuplicateLabels = familyEditions.count {
                                    it.editionLabel.ifBlank { it.publicationYear?.toString().orEmpty() } ==
                                        ed.editionLabel.ifBlank { ed.publicationYear?.toString().orEmpty() }
                                } > 1
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = ed.editionLabel.ifBlank { ed.publicationYear?.toString().orEmpty() },
                                        fontSize = tanweerTextSize(12f),
                                        fontWeight = FontWeight.Bold,
                                        color = if (isSelectedEd) CyanAccent else TextPrimary
                                    )
                                    if (hasDuplicateLabels) {
                                        val disambiguator = when {
                                            ed.partNumber != null && ed.partNumber > 0 -> stringResource(R.string.book_part_numbered, ed.partNumber)
                                            !ed.originalFileName.isNullOrBlank() -> ed.originalFileName.orEmpty().removeSuffix(".pdf")
                                            else -> ed.title
                                        }
                                        Text(
                                            text = disambiguator,
                                            fontSize = tanweerTextSize(10f),
                                            color = TextSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (ed.isDefault) {
                                            Text(
                                                text = stringResource(R.string.library_edition_default_badge),
                                                fontSize = tanweerTextSize(10f),
                                                color = EmeraldGreen
                                            )
                                        }
                                        if (isEdDownloaded) {
                                            Text(
                                                text = stringResource(R.string.library_offline_ready_badge),
                                                fontSize = tanweerTextSize(10f),
                                                color = CyanAccent
                                            )
                                        }
                                    }
                                }
                                if (isSelectedEd) {
                                    Icon(Icons.Default.CheckCircle, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                GlassButton(
                    text = stringResource(if (isDownloaded) R.string.library_open_read_btn else R.string.library_download_read_btn),
                    icon = if (isDownloaded) Icons.Default.MenuBook else Icons.Default.CloudDownload,
                    color = if (isDownloaded) EmeraldGreen else CyanAccent,
                    textColor = TextOnAccent,
                    onClick = {
                        selectedBookForDetail = null
                        viewModel.openBookInPdfReader(book)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "book_details_open_button"
                )

                if (isDownloaded) {
                    TextButton(
                        onClick = { confirmDeleteSingleDetail = true },
                        modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp)
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null, tint = RubyRed, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.library_delete_book_confirm), color = RubyRed, fontSize = tanweerTextSize(12f))
                    }
                }
            }

            if (confirmDeleteSingleDetail) {
                AlertDialog(
                    onDismissRequest = { confirmDeleteSingleDetail = false },
                    title = { Text(stringResource(R.string.library_delete_book_title), fontSize = tanweerTextSize(16f), fontWeight = FontWeight.Bold) },
                    text = { Text(stringResource(R.string.library_delete_confirm_body, book.title)) },
                    confirmButton = {
                        Button(
                            onClick = {
                                scope.launch {
                                    val result = viewModel.repository.deleteDownloadedEditionAndFileDetailed(book.id) { edId, trackedPath ->
                                        pdfManager.deleteBookFileDetailed(edId, trackedPath)
                                    }
                                    refreshTrigger++
                                    confirmDeleteSingleDetail = false
                                    val msg = when (result.status) {
                                        com.magd.tanweer.data.pdf.PdfBookManager.FileDeleteStatus.DELETED ->
                                            context.getString(R.string.library_delete_book_success)
                                        com.magd.tanweer.data.pdf.PdfBookManager.FileDeleteStatus.MISSING_ALREADY ->
                                            context.getString(R.string.library_storage_delete_missing_cleaned)
                                        com.magd.tanweer.data.pdf.PdfBookManager.FileDeleteStatus.FAILED ->
                                            context.getString(R.string.library_storage_delete_failed)
                                    }
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = RubyRed)
                        ) {
                            Text(stringResource(R.string.library_delete_book_confirm), color = Color.White)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmDeleteSingleDetail = false }) { Text(stringResource(R.string.common_cancel)) }
                    }
                )
            }
        }
    }
}

// -------------------------------------------------------------
// 1. LIST VIEW MODE
// -------------------------------------------------------------
@Composable
fun ListViewBookItem(
    book: BookItem,
    isDownloaded: Boolean,
    onOpen: () -> Unit
) {
    val (primaryColor) = remember(book.subjectId) { getBookThemeColors(book.subjectId) }

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpen() },
        backgroundColor = MidnightSurface
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(primaryColor.copy(alpha = 0.2f))
                    .border(1.dp, primaryColor.copy(alpha = 0.5f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Text(text = book.subjectIcon.ifEmpty { "📕" }, fontSize = tanweerTextSize(24f))
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = book.title,
                    fontSize = tanweerTextSize(14f),
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 4.dp)
                ) {
                    Text(text = book.subjectName, fontSize = tanweerTextSize(12f), color = primaryColor)
                    Text(text = "•", fontSize = tanweerTextSize(12f), color = TextMuted)
                    Text(
                        text = if (isDownloaded) stringResource(R.string.library_offline_downloaded_pill) else stringResource(R.string.library_size_mb, book.fileSizeMb.toString()),
                        fontSize = tanweerTextSize(11f),
                        color = if (isDownloaded) EmeraldGreen else TextSecondary,
                        fontWeight = if (isDownloaded) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }

            GlassButton(
                text = stringResource(if (isDownloaded) R.string.library_btn_open else R.string.library_btn_download),
                color = if (isDownloaded) EmeraldGreen else primaryColor,
                textColor = TextOnAccent,
                onClick = onOpen,
                size = GlassButtonSize.COMPACT
            )
        }
    }
}

// -------------------------------------------------------------
// 2. REALISTIC WOODEN BOOKSHELF VIEW
// -------------------------------------------------------------
@Composable
fun WoodenBookshelfView(
    books: List<BookItem>,
    downloadedMap: Map<String, Boolean>,
    onSelectBook: (BookItem) -> Unit,
    onOpenBook: (BookItem) -> Unit
) {
    var selectedBookId by remember { mutableStateOf<String?>(null) }
    val chunkedBooks = remember(books) { books.chunked(6) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF140F0A))
            .border(2.dp, Color(0xFF422C1A), RoundedCornerShape(16.dp))
            .padding(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        chunkedBooks.forEach { shelfBooks ->
            Column(modifier = Modifier.fillMaxWidth()) {
                // Books on shelf
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(shelfBooks, key = { it.id }) { book ->
                        val isSelected = selectedBookId == book.id
                        CanvasBookshelfSpine(
                            book = book,
                            isDownloaded = downloadedMap[book.id] == true,
                            isSelected = isSelected,
                            onClick = {
                                selectedBookId = book.id
                                onSelectBook(book)
                            }
                        )
                    }
                }

                // Realistic Oak Shelf Plank (Canvas)
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(18.dp)
                ) {
                    val w = size.width
                    val h = size.height

                    // Top shelf surface with wood grain highlight
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color(0xFF8D5B33),
                                Color(0xFF5C381E),
                                Color(0xFF331E10)
                            )
                        ),
                        size = androidx.compose.ui.geometry.Size(w, h - 4f)
                    )

                    // Front shelf edge highlight
                    drawLine(
                        color = Color(0xFFA67145),
                        start = androidx.compose.ui.geometry.Offset(0f, 1f),
                        end = androidx.compose.ui.geometry.Offset(w, 1f),
                        strokeWidth = 2f
                    )

                    // Bottom cast shadow
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(Color(0x99000000), Color.Transparent)
                        ),
                        topLeft = androidx.compose.ui.geometry.Offset(0f, h - 4f),
                        size = androidx.compose.ui.geometry.Size(w, 4f)
                    )
                }
            }
        }
    }
}

// -------------------------------------------------------------
// 3. SCATTERED DESK VIEW
// -------------------------------------------------------------
@Composable
fun ScatteredDeskView(
    books: List<BookItem>,
    downloadedMap: Map<String, Boolean>,
    onSelectBook: (BookItem) -> Unit,
    onOpenBook: (BookItem) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xFF131822))
            .border(1.dp, GlassBorderSubtle, RoundedCornerShape(20.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = stringResource(R.string.library_desk_hint),
            fontSize = tanweerTextSize(12f),
            color = TextSecondary,
            fontWeight = FontWeight.Medium
        )

        books.chunked(2).forEach { pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                pair.forEachIndexed { idx, book ->
                    val angle = if (idx % 2 == 0) -4f else 4f
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .rotate(angle)
                            .clickable { onSelectBook(book) }
                    ) {
                        Canvas3DBookCard(
                            book = book,
                            isDownloaded = downloadedMap[book.id] == true,
                            onDownload = { onOpenBook(book) }
                        )
                    }
                }
                if (pair.size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

// -------------------------------------------------------------
// 4. 3D COVER FLOW VIEW
// -------------------------------------------------------------
@Composable
fun CoverFlow3DView(
    books: List<BookItem>,
    downloadedMap: Map<String, Boolean>,
    onOpenBook: (BookItem) -> Unit
) {
    var activeIndex by remember { mutableIntStateOf(0) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MidnightSurface)
            .border(1.dp, CyanGlow, RoundedCornerShape(20.dp))
            .padding(vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (books.isNotEmpty()) {
            val currentBook = books[activeIndex.coerceIn(0, books.size - 1)]

            // Center Spotlight Book
            Canvas3DBookCard(
                book = currentBook,
                isDownloaded = downloadedMap[currentBook.id] == true,
                onDownload = { onOpenBook(currentBook) },
                modifier = Modifier.width(300.dp)
            )

            Spacer(modifier = Modifier.height(16.dp))

            // Navigation Stepper
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                IconButton(
                    onClick = { if (activeIndex > 0) activeIndex-- },
                    enabled = activeIndex > 0
                ) {
                    Icon(Icons.Default.ChevronRight, contentDescription = stringResource(R.string.library_coverflow_prev_cd), tint = CyanAccent)
                }

                Text(
                    text = "${activeIndex + 1} / ${books.size}",
                    fontSize = tanweerTextSize(13f),
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary
                )

                IconButton(
                    onClick = { if (activeIndex < books.size - 1) activeIndex++ },
                    enabled = activeIndex < books.size - 1
                ) {
                    Icon(Icons.Default.ChevronLeft, contentDescription = stringResource(R.string.library_coverflow_next_cd), tint = CyanAccent)
                }
            }
        }
    }
}

@Composable
fun EmptyGradeBooksView(
    gradeName: String,
    onSyncClick: () -> Unit
) {
    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 16.dp),
        backgroundColor = GlassSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 20.dp, horizontal = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(90.dp)
                    .clip(CircleShape)
                    .background(AmberGlow)
                    .border(1.5.dp, WarmAmber, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(text = "📖", fontSize = tanweerTextSize(42f))
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = stringResource(R.string.library_empty_grade_title, gradeName),
                fontSize = tanweerTextSize(16f),
                fontWeight = FontWeight.Bold,
                color = WarmAmber,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(14.dp))

            GlassButton(
                text = stringResource(R.string.library_empty_grade_sync_btn),
                icon = Icons.Default.Refresh,
                color = WarmAmber,
                textColor = TextOnAccent,
                onClick = onSyncClick
            )
        }
    }
}

@Composable
private fun LegacyGroupCard(
    group: TanweerRepository.LegacyBookRecordGroup,
    showArchiveButton: Boolean,
    onAssignEdition: (String) -> Unit,
    onKeepArchived: () -> Unit
) {
    GlassCard(
        modifier = Modifier.fillMaxWidth().testTag("legacy_group_${group.legacyBookId}"),
        backgroundColor = MidnightBackground,
        borderColor = if (showArchiveButton) WarmAmber.copy(alpha = 0.4f) else CyanAccent.copy(alpha = 0.35f)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = group.legacyBookId,
                    fontSize = tanweerTextSize(12f),
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                if (group.isPrefsOnly) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(CyanGlow)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.library_legacy_prefs_only_badge),
                            fontSize = tanweerTextSize(9f),
                            color = CyanAccent,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
            if (!group.isPrefsOnly) {
                Text(
                    text = stringResource(
                        R.string.library_legacy_counts_summary,
                        group.readingStatesCount,
                        group.bookmarksCount,
                        group.notesCount,
                        group.vocabularyCount,
                        group.drawingsCount
                    ),
                    fontSize = tanweerTextSize(10f),
                    color = TextSecondary
                )
            }
            group.sampleNotes.forEach { sample ->
                Text(
                    text = "• $sample",
                    fontSize = tanweerTextSize(10f),
                    color = TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (group.linkedPrefsKeysCount > 0) {
                Text(
                    text = stringResource(R.string.library_legacy_archived_prefs_count, group.linkedPrefsKeysCount),
                    fontSize = tanweerTextSize(10f),
                    color = CyanAccent,
                    fontWeight = FontWeight.Medium
                )
            }
            if (group.lifetimePages.isNotEmpty()) {
                val preview = group.lifetimePages.sorted().take(12).joinToString(", ") +
                    if (group.lifetimePages.size > 12) "…" else ""
                Text(
                    text = stringResource(
                        R.string.library_legacy_lifetime_pages_preview,
                        group.lifetimePages.size,
                        preview
                    ),
                    fontSize = tanweerTextSize(10f),
                    color = TextSecondary
                )
            }
            group.dailyPagesByDate.entries.take(3).forEach { (date, pages) ->
                val preview = pages.sorted().take(10).joinToString(", ") +
                    if (pages.size > 10) "…" else ""
                Text(
                    text = stringResource(
                        R.string.library_legacy_daily_pages_preview,
                        date,
                        pages.size,
                        preview
                    ),
                    fontSize = tanweerTextSize(10f),
                    color = TextMuted
                )
            }
            if (group.candidateEditions.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.library_legacy_choose_edition_hint),
                    fontSize = tanweerTextSize(10f),
                    color = CyanAccent,
                    fontWeight = FontWeight.Medium
                )
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(group.candidateEditions, key = { it.editionId }) { ed ->
                        val edLabel = ed.editionLabel.ifBlank { ed.publicationYear?.toString().orEmpty() }
                        val chipLabel = listOfNotNull(
                            ed.title.take(22),
                            edLabel.takeIf { it.isNotBlank() }
                        ).joinToString(" • ")
                        FilterChip(
                            selected = false,
                            onClick = { onAssignEdition(ed.editionId) },
                            label = {
                                Text(
                                    text = chipLabel,
                                    fontSize = tanweerTextSize(10f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        )
                    }
                }
            } else {
                Text(
                    text = stringResource(R.string.library_legacy_no_reliable_candidate),
                    fontSize = tanweerTextSize(10f),
                    color = WarmAmber,
                    fontWeight = FontWeight.Medium
                )
            }
            if (showArchiveButton) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(
                        onClick = onKeepArchived,
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("legacy_archive_btn_${group.legacyBookId}")
                    ) {
                        Text(
                            text = stringResource(R.string.library_legacy_keep_archived_btn),
                            fontSize = tanweerTextSize(11f),
                            color = WarmAmber,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

