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
import com.magd.tanweer.data.model.BookItem
import com.magd.tanweer.data.model.SchoolHierarchy
import com.magd.tanweer.data.model.SyncState
import com.magd.tanweer.data.pdf.PdfBookManager
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.util.LibrarySubjectFilterPolicy
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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

    var selectedGradeId by remember(currentUser?.gradeId) { mutableIntStateOf(currentUser?.gradeId ?: 10) }

    LaunchedEffect(currentUser?.gradeId) {
        currentUser?.gradeId?.let { newGradeId ->
            selectedGradeId = newGradeId
        }
    }
    var searchQuery by remember { mutableStateOf("") }
    var selectedSubjectFilter by remember { mutableStateOf<String?>(null) }
    var includeSubSubjects by remember { mutableStateOf(false) }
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
        // The destination entry hook already fetched the all-grades catalogue. Do not
        // race it with a second grade-scoped request that would replace its coverage marker.
        viewModel.consumeLibraryNavigationRequest(request.requestId)
    }

    // Fetch all books
    val allBooks by viewModel.repository.getAllBooks().collectAsStateWithLifecycle(initialValue = emptyList())

    // Track downloaded books dynamically
    var downloadedBooksMap by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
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

    LaunchedEffect(allBooks, refreshTrigger) {
        withContext(Dispatchers.IO) {
            val map = allBooks.associate { it.id to pdfManager.isBookDownloaded(it.id) }
            val relTag = viewModel.repository.getStoredBooksReleaseTag()
            withContext(Dispatchers.Main) {
                downloadedBooksMap = map
                storedReleaseTag = relTag
            }
        }
    }

    val gradeIds = remember { listOf(7, 8, 9, 10, 11, 12, 6, 5) }

    val distinctAllBooks = remember(allBooks) { allBooks.distinctBy { it.id } }
    val gradeBooks = remember(allBooks, selectedGradeId) {
        allBooks.filter { it.gradeId == selectedGradeId }.distinctBy { it.id }
    }

    val filteredBooks = remember(gradeBooks, searchQuery, selectedSubjectFilter, includeSubSubjects) {
        gradeBooks.filter { book ->
            val matchesSearch = searchQuery.isBlank() ||
                    book.title.contains(searchQuery, ignoreCase = true) ||
                    book.subjectName.contains(searchQuery, ignoreCase = true)
            val matchesSubject = selectedSubjectFilter?.let { selectedId ->
                LibrarySubjectFilterPolicy.matches(
                    bookSubjectId = book.subjectId,
                    selectedSubjectId = selectedId,
                    includeSubSubjects = includeSubSubjects
                )
            } ?: true
            matchesSearch && matchesSubject
        }
    }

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
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(GlassSurface)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.common_refresh), tint = if (isSyncing) TextMuted else TextPrimary, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            // Grade Selector Scrollable Row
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
                            val isCountVerified = librarySyncState is SyncState.Success &&
                                (librarySyncGradeId == 0 || librarySyncGradeId == gid)
                            Box(
                                modifier = Modifier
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

            // Search Bar & Subject Filter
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

        // Storage Management Bottom Sheet
        if (isStorageSheetOpen) {
            val totalBytes = remember(refreshTrigger, allBooks) { pdfManager.getTotalBooksStorageBytes() }
            val downloadedBooks = remember(allBooks, downloadedBooksMap) {
                allBooks.filter { downloadedBooksMap[it.id] == true }
            }
            var confirmDeleteAll by remember { mutableStateOf(false) }
            var bookToDelete by remember { mutableStateOf<BookItem?>(null) }
            var storageSortBy by remember { mutableStateOf("SIZE") } // SIZE, NAME, DATE

            val sortedDownloadedBooks = remember(downloadedBooks, storageSortBy) {
                when (storageSortBy) {
                    "SIZE" -> downloadedBooks.sortedByDescending { pdfManager.getBookFileSize(it.id) }
                    "NAME" -> downloadedBooks.sortedBy { it.title }
                    else -> downloadedBooks
                }
            }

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
                    verticalArrangement = Arrangement.spacedBy(14.dp)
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
                                    text = stringResource(R.string.library_storage_downloaded_count, downloadedBooks.size),
                                    fontSize = tanweerTextSize(11f),
                                    color = TextSecondary
                                )
                            }
                        }

                        if (downloadedBooks.isNotEmpty()) {
                            TextButton(
                                onClick = { confirmDeleteAll = true },
                                colors = ButtonDefaults.textButtonColors(contentColor = RubyRed)
                            ) {
                                Text(stringResource(R.string.library_storage_delete_all_btn), fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    // Total Size Card
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        backgroundColor = GlassSurface,
                        borderColor = CyanAccent.copy(alpha = 0.3f)
                    ) {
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
                    }

                    // Sort Chips
                    if (downloadedBooks.isNotEmpty()) {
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

                    // Downloaded Books List
                    if (sortedDownloadedBooks.isEmpty()) {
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
                                .heightIn(max = 300.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(sortedDownloadedBooks) { b ->
                                val fileSize = pdfManager.getBookFileSize(b.id)
                                GlassCard(
                                    modifier = Modifier.fillMaxWidth(),
                                    backgroundColor = MidnightBackground
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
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
                                                    text = b.title,
                                                    fontSize = tanweerTextSize(13f),
                                                    fontWeight = FontWeight.Bold,
                                                    color = TextPrimary
                                                )
                                                Text(
                                                    text = "${b.subjectName} • ${pdfManager.formatFileSize(fileSize)}",
                                                    fontSize = tanweerTextSize(11f),
                                                    color = TextSecondary
                                                )
                                            }
                                        }

                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            IconButton(
                                                onClick = {
                                                    isStorageSheetOpen = false
                                                    viewModel.openBookInPdfReader(b)
                                                },
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(Icons.Default.MenuBook, contentDescription = stringResource(R.string.library_storage_read_cd), tint = CyanAccent, modifier = Modifier.size(18.dp))
                                            }

                                            IconButton(
                                                onClick = { bookToDelete = b },
                                                modifier = Modifier.size(32.dp)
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

            // Confirm Delete Single Book Dialog
            if (bookToDelete != null) {
                val b = bookToDelete!!
                AlertDialog(
                    onDismissRequest = { bookToDelete = null },
                    title = { Text(stringResource(R.string.library_delete_book_title), fontSize = tanweerTextSize(16f), fontWeight = FontWeight.Bold) },
                    text = { Text(stringResource(R.string.library_delete_book_body, b.title)) },
                    confirmButton = {
                        Button(
                            onClick = {
                                pdfManager.deleteBookFile(b.id)
                                refreshTrigger++
                                bookToDelete = null
                                Toast.makeText(context, context.getString(R.string.library_delete_book_success), Toast.LENGTH_SHORT).show()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = RubyRed)
                        ) {
                            Text(stringResource(R.string.library_delete_book_confirm), color = Color.White)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { bookToDelete = null }) { Text(stringResource(R.string.common_cancel)) }
                    }
                )
            }

            // Confirm Delete All Books Dialog
            if (confirmDeleteAll) {
                AlertDialog(
                    onDismissRequest = { confirmDeleteAll = false },
                    title = { Text(stringResource(R.string.library_delete_all_title), fontSize = tanweerTextSize(16f), fontWeight = FontWeight.Bold) },
                    text = { Text(stringResource(R.string.library_delete_all_body, downloadedBooks.size, pdfManager.formatFileSize(totalBytes))) },
                    confirmButton = {
                        Button(
                            onClick = {
                                val count = pdfManager.deleteAllDownloadedBooks()
                                refreshTrigger++
                                confirmDeleteAll = false
                                Toast.makeText(context, context.getString(R.string.library_delete_all_success, count), Toast.LENGTH_SHORT).show()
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
        if (selectedBookForDetail != null) {
            val book = selectedBookForDetail!!
            val isDownloaded = downloadedBooksMap[book.id] == true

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

                Spacer(modifier = Modifier.height(16.dp))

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
