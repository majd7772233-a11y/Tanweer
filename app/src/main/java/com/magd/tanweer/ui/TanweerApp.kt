package com.magd.tanweer.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.magd.tanweer.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.data.model.Role
import com.magd.tanweer.data.model.SyncState
import com.magd.tanweer.data.model.getRoleEnum
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.screens.*
import com.magd.tanweer.ui.screens.pdf.PdfReaderScreen
import com.magd.tanweer.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TanweerApp(
    viewModel: TanweerViewModel
) {
    val context = LocalContext.current
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val currentTab by viewModel.currentTab.collectAsStateWithLifecycle()
    val subScreen by viewModel.subScreen.collectAsStateWithLifecycle()
    val activeReadingBook by viewModel.activeReadingBook.collectAsStateWithLifecycle()
    val activeReadingInitialPage by viewModel.activeReadingInitialPage.collectAsStateWithLifecycle()
    val isUploadModalOpen by viewModel.isUploadModalOpen.collectAsStateWithLifecycle()
    val uploadInitialSubjectId by viewModel.uploadInitialSubjectId.collectAsStateWithLifecycle()
    val isHomeworkComposerOpen by viewModel.isHomeworkComposerOpen.collectAsStateWithLifecycle()
    val composerEditingHomeworkId by viewModel.composerEditingHomeworkId.collectAsStateWithLifecycle()
    val composerDraftId by viewModel.composerDraftId.collectAsStateWithLifecycle()
    val initialHomeworkDueDate by viewModel.initialHomeworkDueDate.collectAsStateWithLifecycle()
    val recoveryCodeDialog by viewModel.recoveryCodeDialog.collectAsStateWithLifecycle()
    val isCheckingAuth by viewModel.isCheckingAuth.collectAsStateWithLifecycle()
    val sectionContentsSyncState by viewModel.sectionContentsSyncState.collectAsStateWithLifecycle()
    val homeSyncState by viewModel.homeSyncState.collectAsStateWithLifecycle()
    val scheduleSyncState by viewModel.scheduleSyncState.collectAsStateWithLifecycle()
    val homeworkSyncState by viewModel.homeworkSyncState.collectAsStateWithLifecycle()
    val examsSyncState by viewModel.examsSyncState.collectAsStateWithLifecycle()
    val calendarSyncState by viewModel.calendarSyncState.collectAsStateWithLifecycle()
    val issuesSyncState by viewModel.issuesSyncState.collectAsStateWithLifecycle()
    val eventsSyncState by viewModel.eventsSyncState.collectAsStateWithLifecycle()
    val librarySyncState by viewModel.librarySyncState.collectAsStateWithLifecycle()
    val groupsSyncState by viewModel.groupsSyncState.collectAsStateWithLifecycle()
    val academicArchiveSyncState by viewModel.academicArchiveSyncState.collectAsStateWithLifecycle()
    val navigationStateHolder = rememberSaveableStateHolder()

    val syncStatesForCurrentDestination: List<SyncState>? = when (subScreen) {
        SubScreen.NONE -> when (currentTab) {
            NavigationTab.TODAY -> listOf(homeSyncState, scheduleSyncState, homeworkSyncState, examsSyncState, eventsSyncState)
            NavigationTab.CALENDAR -> listOf(calendarSyncState, eventsSyncState)
            NavigationTab.HOMEWORK -> listOf(homeworkSyncState)
            NavigationTab.EXAMS -> listOf(examsSyncState)
            NavigationTab.ISSUES -> listOf(issuesSyncState)
            NavigationTab.MORE -> listOf(groupsSyncState, eventsSyncState)
        }
        SubScreen.EXTRA_SECTIONS_HUB -> listOf(groupsSyncState, eventsSyncState)
        SubScreen.GROUPS -> listOf(groupsSyncState)
        SubScreen.LIBRARY, SubScreen.STORAGE_MANAGER -> listOf(librarySyncState)
        SubScreen.SCHEDULE -> listOf(scheduleSyncState)
        SubScreen.TIMELINE -> listOf(sectionContentsSyncState, homeworkSyncState, examsSyncState)
        SubScreen.SUBJECT_KNOWLEDGE_BASE -> listOf(sectionContentsSyncState, homeworkSyncState, examsSyncState, issuesSyncState)
        SubScreen.ACADEMIC_HISTORY -> listOf(academicArchiveSyncState)
        SubScreen.EVENTS -> listOf(eventsSyncState)
        SubScreen.WHAT_DID_I_MISS -> listOf(sectionContentsSyncState, homeworkSyncState, examsSyncState, eventsSyncState, scheduleSyncState)
        // Search combines chat and book caches with several streams and has no authoritative aggregate yet.
        else -> null
    }
    val activeSyncState = syncStatesForCurrentDestination?.let(::aggregateSyncStates)

    val refreshCurrentSync: () -> Unit = {
        when (subScreen) {
            SubScreen.NONE -> when (currentTab) {
                NavigationTab.TODAY -> {
                    viewModel.refreshHome()
                    viewModel.refreshSchedule()
                    viewModel.refreshHomeworks()
                    viewModel.refreshExams()
                    viewModel.refreshEvents()
                }
                NavigationTab.CALENDAR -> {
                    viewModel.refreshCalendar()
                    viewModel.refreshEvents()
                }
                NavigationTab.HOMEWORK -> viewModel.refreshHomeworks()
                NavigationTab.EXAMS -> viewModel.refreshExams()
                NavigationTab.ISSUES -> viewModel.refreshIssues()
                NavigationTab.MORE -> {
                    viewModel.refreshGroups()
                    viewModel.refreshEvents()
                }
            }
            SubScreen.EXTRA_SECTIONS_HUB -> {
                viewModel.refreshGroups()
                viewModel.refreshEvents()
            }
            SubScreen.GROUPS -> viewModel.refreshGroups()
            SubScreen.PRIVATE_CHATS -> viewModel.refreshPrivateConversations()
            SubScreen.LIBRARY, SubScreen.STORAGE_MANAGER -> viewModel.refreshBooks()
            SubScreen.SCHEDULE -> viewModel.refreshSchedule()
            SubScreen.TIMELINE -> {
                viewModel.refreshSectionContents()
                viewModel.refreshHomeworks()
                viewModel.refreshExams()
            }
            SubScreen.SUBJECT_KNOWLEDGE_BASE -> {
                viewModel.refreshSectionContents()
                viewModel.refreshHomeworks()
                viewModel.refreshExams()
                viewModel.refreshIssues()
            }
            SubScreen.ACADEMIC_HISTORY -> viewModel.syncAcademicArchive(isRefresh = true)
            SubScreen.EVENTS -> viewModel.refreshEvents()
            SubScreen.WHAT_DID_I_MISS -> {
                viewModel.refreshSectionContents()
                viewModel.refreshHomeworks()
                viewModel.refreshExams()
                viewModel.refreshEvents()
                viewModel.refreshSchedule()
            }
            else -> Unit
        }
    }

    if (isCheckingAuth) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MidnightBackground),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(
                            Brush.linearGradient(listOf(CyanAccent, ElectricBlue, PurpleAccent))
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "📚",
                        fontSize = tanweerTextSize(34f)
                    )
                }
                Text(
                    text = stringResource(R.string.shell_splash_name),
                    fontSize = tanweerTextSize(22f),
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary
                )
                CircularProgressIndicator(
                    color = CyanAccent,
                    modifier = Modifier.size(24.dp),
                    strokeWidth = 2.dp
                )
            }
        }
    } else if (currentUser == null) {
        AuthScreen(viewModel = viewModel)
    } else {
        Scaffold(
            topBar = {
                activeSyncState?.takeUnless { it is SyncState.Idle }?.let { state ->
                    SyncStatusBar(
                        syncState = state,
                        onRefresh = refreshCurrentSync,
                        onOpenConnectionHelp = {
                            val retryTarget = if (subScreen == SubScreen.NONE) {
                                "sync_tab_${currentTab.name.lowercase()}"
                            } else {
                                "sync_subscreen_${subScreen.name.lowercase()}"
                            }
                            viewModel.openConnectionHelp(
                                operationName = retryTarget,
                                retryAction = refreshCurrentSync
                            )
                        },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            },
            bottomBar = {
                if (subScreen != SubScreen.PDF_VIEWER && subScreen != SubScreen.TANBOARD) {
                    GlassBottomNavigationBar(
                        currentTab = currentTab,
                        subScreen = subScreen,
                        onSelectTab = { tab ->
                            viewModel.triggerHaptic(com.magd.tanweer.util.TanweerHapticManager.HapticType.CLICK)
                            if (tab == NavigationTab.MORE) {
                                if (subScreen == SubScreen.EXTRA_SECTIONS_HUB) {
                                    viewModel.setSubScreen(SubScreen.NONE)
                                } else {
                                    viewModel.setSubScreen(SubScreen.EXTRA_SECTIONS_HUB)
                                }
                            } else {
                                // setTab() already returns to the root and refreshes the
                                // selected tab; avoid syncing the previous tab first.
                                viewModel.setTab(tab)
                            }
                        }
                    )
                }
            },
            floatingActionButton = {
                if (subScreen == SubScreen.NONE && currentTab == NavigationTab.TODAY) {
                    FloatingActionButton(
                        onClick = {
                            viewModel.triggerHaptic(com.magd.tanweer.util.TanweerHapticManager.HapticType.CLICK)
                            viewModel.openUploadDialog()
                        },
                        containerColor = CyanAccent,
                        contentColor = TextOnAccent,
                        shape = CircleShape,
                        modifier = Modifier
                            .size(56.dp)
                            .border(2.dp, CyanGlow, CircleShape)
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = stringResource(R.string.shell_fab_add_cd),
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
            },
            containerColor = MidnightBackground,
            contentWindowInsets = WindowInsets.safeDrawing
        ) { paddingValues ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (subScreen == SubScreen.PDF_VIEWER) Modifier else Modifier.padding(paddingValues)
                    )
                    .background(MidnightBackground)
            ) {
                if (subScreen == SubScreen.PDF_VIEWER && activeReadingBook != null) {
                    PdfReaderScreen(
                        book = activeReadingBook!!,
                        initialPageIndex = activeReadingInitialPage,
                        onBack = { viewModel.closePdfReader() }
                    )
                } else if (subScreen == SubScreen.TANBOARD) {
                    com.magd.tanweer.ui.screens.tanboard.TanBoardScreen(
                        viewModel = viewModel,
                        onBack = { viewModel.navigateBack() }
                    )
                } else if (subScreen != SubScreen.NONE) {
                    BackHandler {
                        viewModel.navigateBack()
                    }
                    Column(modifier = Modifier.fillMaxSize()) {
                        // SubScreen Top Header with Back Button (omitted if on Hub itself)
                        if (subScreen != SubScreen.EXTRA_SECTIONS_HUB) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = {
                                        viewModel.triggerHaptic(com.magd.tanweer.util.TanweerHapticManager.HapticType.CLICK)
                                        viewModel.navigateBack()
                                    },
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(GlassSurface)
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = stringResource(R.string.shell_back_cd),
                                        tint = CyanAccent
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = when (subScreen) {
                                        SubScreen.PRIVATE_CHATS -> context.getString(R.string.private_chats_title)
                                        SubScreen.GROUPS -> context.getString(R.string.shell_title_groups)
                                        SubScreen.LIBRARY -> context.getString(R.string.shell_title_library)
                                        SubScreen.SCHEDULE -> context.getString(R.string.shell_title_schedule)
                                        SubScreen.TIMELINE -> context.getString(R.string.shell_title_timeline)
                                        SubScreen.PROFILE -> context.getString(R.string.shell_title_profile)
                                        SubScreen.BUG_REPORT -> context.getString(R.string.bug_report_title)
                                        SubScreen.ATTENDANCE -> context.getString(R.string.attendance_title)
                                        SubScreen.NOTIFICATIONS -> context.getString(R.string.notifications_title)
                                        SubScreen.SETTINGS -> context.getString(R.string.shell_title_settings)
                                        SubScreen.ABOUT -> context.getString(R.string.about_title)
                                        SubScreen.PRIVACY -> context.getString(R.string.privacy_title)
                                        SubScreen.WHAT_DID_I_MISS -> context.getString(R.string.shell_title_what_did_i_miss)
                                        SubScreen.SEARCH -> context.getString(R.string.shell_title_search)
                                        SubScreen.SUBJECT_KNOWLEDGE_BASE -> context.getString(R.string.shell_title_knowledge_base)
                                        SubScreen.ACADEMIC_HISTORY -> context.getString(R.string.shell_title_academic_history)
                                        SubScreen.TEACHER_DASHBOARD -> context.getString(R.string.shell_title_teacher_dashboard)
                                        SubScreen.MODERATOR_DASHBOARD -> context.getString(R.string.shell_title_moderator_dashboard)
                                        SubScreen.ADMIN_DASHBOARD -> context.getString(R.string.shell_title_admin_dashboard)
                                        SubScreen.COMMUNITY_DECISIONS -> context.getString(R.string.shell_title_community_decisions)
                                        SubScreen.EVENTS -> context.getString(R.string.shell_title_events)
                                        SubScreen.VERSION_CHECK -> context.getString(R.string.shell_title_version_check)
                                        SubScreen.STORAGE_MANAGER -> context.getString(R.string.shell_title_storage_manager)
                                        SubScreen.SIMULATIONS -> context.getString(R.string.shell_title_simulations)
                                        SubScreen.CONNECTION_HELP -> context.getString(R.string.conn_help_title)
                                        else -> ""
                                    },
                                    fontSize = tanweerTextSize(17f),
                                    fontWeight = FontWeight.Bold,
                                    color = TextPrimary
                                )
                            }
                        }

                        navigationStateHolder.SaveableStateProvider(key = "subscreen-${subScreen.name}") {
                            when (subScreen) {
                                SubScreen.EXTRA_SECTIONS_HUB -> ExtraSectionsHubScreen(viewModel = viewModel)
                                SubScreen.PRIVATE_CHATS -> PrivateChatsScreen(viewModel = viewModel)
                                SubScreen.GROUPS -> GroupsScreen(viewModel = viewModel)
                                SubScreen.LIBRARY, SubScreen.STORAGE_MANAGER -> LibraryScreen(viewModel = viewModel)
                                SubScreen.SCHEDULE -> ScheduleScreen(viewModel = viewModel)
                                SubScreen.TIMELINE -> SubjectTimelineScreen(viewModel = viewModel)
                                SubScreen.PROFILE -> ProfileScreen(viewModel = viewModel)
                                SubScreen.BUG_REPORT -> BugReportScreen(viewModel = viewModel)
                                SubScreen.ATTENDANCE -> AttendanceScreen(viewModel = viewModel)
                                SubScreen.NOTIFICATIONS -> NotificationsScreen(viewModel = viewModel)
                                SubScreen.SETTINGS -> SettingsScreen(viewModel = viewModel)
                                SubScreen.ABOUT -> AboutScreen(viewModel = viewModel)
                                SubScreen.PRIVACY -> PrivacyScreen(viewModel = viewModel)
                                SubScreen.WHAT_DID_I_MISS -> WhatDidIMissScreen(viewModel = viewModel)
                                SubScreen.SEARCH -> SearchScreen(viewModel = viewModel)
                                SubScreen.SUBJECT_KNOWLEDGE_BASE -> ClassKnowledgeBaseScreen(viewModel = viewModel)
                                SubScreen.ACADEMIC_HISTORY -> AcademicHistoryScreen(viewModel = viewModel)
                                SubScreen.TEACHER_DASHBOARD -> TeacherDashboardScreen(viewModel = viewModel)
                                SubScreen.MODERATOR_DASHBOARD -> ModeratorDashboardScreen(viewModel = viewModel)
                                SubScreen.ADMIN_DASHBOARD -> AdminDashboardScreen(viewModel = viewModel)
                                SubScreen.COMMUNITY_DECISIONS -> CommunityDecisionsScreen(viewModel = viewModel)
                                SubScreen.EVENTS -> EventsScreen(viewModel = viewModel)
                                SubScreen.VERSION_CHECK -> VersionCheckScreen(viewModel = viewModel)
                                SubScreen.SIMULATIONS -> SimulationsScreen()
                                SubScreen.CONNECTION_HELP -> ConnectionHelpScreen(viewModel = viewModel)
                                else -> HomeScreen(viewModel = viewModel)
                            }
                        }
                    }
                } else {
                    navigationStateHolder.SaveableStateProvider(key = "tab-${currentTab.name}") {
                        when (currentTab) {
                            NavigationTab.TODAY -> HomeScreen(viewModel = viewModel)
                            NavigationTab.CALENDAR -> CalendarScreen(viewModel = viewModel)
                            NavigationTab.HOMEWORK -> HomeworkScreen(viewModel = viewModel)
                            NavigationTab.EXAMS -> ExamsScreen(viewModel = viewModel)
                            NavigationTab.ISSUES -> IssuesScreen(viewModel = viewModel)
                            NavigationTab.MORE -> HomeScreen(viewModel = viewModel)
                        }
                    }
                }

                // Upload Lesson Dialog
                if (isUploadModalOpen) {
                    UploadLessonDialog(
                        viewModel = viewModel,
                        initialSubjectId = uploadInitialSubjectId,
                        onDismiss = { viewModel.closeUploadDialog() }
                    )
                }

                // Unified Homework v2 Composer Overlay
                if (isHomeworkComposerOpen && HomeworkOwnershipPolicy.canCreateHomework(currentUser)) {
                    androidx.compose.ui.window.Dialog(
                        onDismissRequest = { viewModel.closeHomeworkComposer() },
                        properties = androidx.compose.ui.window.DialogProperties(
                            usePlatformDefaultWidth = false,
                            decorFitsSystemWindows = false
                        )
                    ) {
                        com.magd.tanweer.ui.screens.homework.HomeworkComposerScreen(
                            viewModel = viewModel,
                            editHomeworkId = composerEditingHomeworkId,
                            draftId = composerDraftId,
                            initialDueDate = initialHomeworkDueDate,
                            onDismiss = { savedOrPublished ->
                                viewModel.closeHomeworkComposer()
                                if (savedOrPublished) {
                                    viewModel.loadTeacherDashboard()
                                }
                            }
                        )
                    }
                }

                // Recovery Code Dialog for Fresh Registration
                if (recoveryCodeDialog != null) {
                    val codeToCopy = recoveryCodeDialog!!
                    AlertDialog(
                        onDismissRequest = { viewModel.dismissRecoveryDialog() },
                        title = {
                            Text(
                                text = stringResource(R.string.recovery_dialog_title),
                                color = WarmAmber,
                                fontWeight = FontWeight.Bold,
                                fontSize = tanweerTextSize(17f)
                            )
                        },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    text = stringResource(R.string.recovery_dialog_body),
                                    fontSize = tanweerTextSize(13f),
                                    color = TextSecondary
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(MidnightSurface)
                                        .border(1.dp, WarmAmber, RoundedCornerShape(12.dp))
                                        .padding(14.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = codeToCopy,
                                        fontSize = tanweerTextSize(17f),
                                        fontWeight = FontWeight.Black,
                                        color = WarmAmber,
                                        textAlign = TextAlign.Center
                                    )
                                }

                                GlassOutlinedButton(
                                    text = stringResource(R.string.recovery_copy_cta),
                                    icon = Icons.Default.ContentCopy,
                                    borderColor = WarmAmber,
                                    textColor = WarmAmber,
                                    onClick = {
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        val clip = ClipData.newPlainText("Tanweer Secret Code", codeToCopy)
                                        clipboard.setPrimaryClip(clip)
                                        Toast.makeText(context, context.getString(R.string.recovery_copied_toast), Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier.fillMaxWidth().height(42.dp)
                                )
                            }
                        },
                        confirmButton = {
                            GlassButton(
                                text = stringResource(R.string.recovery_done_cta),
                                color = WarmAmber,
                                textColor = TextOnAccent,
                                onClick = { viewModel.dismissRecoveryDialog() }
                            )
                        },
                        containerColor = MidnightSurface,
                        shape = RoundedCornerShape(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun GlassBottomNavigationBar(
    currentTab: NavigationTab,
    subScreen: SubScreen,
    onSelectTab: (NavigationTab) -> Unit
) {
    val isSubScreenActive = (subScreen != SubScreen.NONE)

    // Compute dynamic label & icon for the 6th tab (clean text and icon without emojis)
    val (moreLabel, moreIcon) = when (subScreen) {
        SubScreen.LIBRARY -> stringResource(R.string.nav_more_library) to Icons.Default.LocalLibrary
        SubScreen.COMMUNITY_DECISIONS -> stringResource(R.string.nav_more_decisions) to Icons.Default.HowToVote
        SubScreen.EVENTS -> stringResource(R.string.nav_more_events) to Icons.Default.Event
        SubScreen.GROUPS -> stringResource(R.string.nav_more_groups) to Icons.Default.Groups
        SubScreen.PRIVATE_CHATS -> stringResource(R.string.nav_more_private_chats) to Icons.Default.Chat
        SubScreen.SCHEDULE -> stringResource(R.string.nav_more_schedule) to Icons.Default.Schedule
        SubScreen.TIMELINE -> stringResource(R.string.nav_more_timeline) to Icons.Default.Timeline
        SubScreen.WHAT_DID_I_MISS -> stringResource(R.string.nav_more_what_missed) to Icons.Default.WorkHistory
        SubScreen.SEARCH -> stringResource(R.string.nav_more_search) to Icons.Default.Search
        SubScreen.TEACHER_DASHBOARD -> stringResource(R.string.nav_more_teacher) to Icons.Default.School
        SubScreen.MODERATOR_DASHBOARD -> stringResource(R.string.nav_more_moderator) to Icons.Default.Shield
        SubScreen.ADMIN_DASHBOARD -> stringResource(R.string.nav_more_admin) to Icons.Default.AdminPanelSettings
        SubScreen.PROFILE -> stringResource(R.string.nav_more_profile) to Icons.Default.Person
        SubScreen.BUG_REPORT -> stringResource(R.string.bug_report_nav_label) to Icons.Default.BugReport
        SubScreen.NOTIFICATIONS -> stringResource(R.string.nav_more_notifications) to Icons.Default.Notifications
        SubScreen.SETTINGS -> stringResource(R.string.nav_more_settings) to Icons.Default.Settings
        SubScreen.ABOUT -> stringResource(R.string.about_title) to Icons.Default.Info
        SubScreen.PRIVACY -> stringResource(R.string.privacy_title) to Icons.Default.Policy
        SubScreen.ACADEMIC_HISTORY -> stringResource(R.string.nav_more_archive) to Icons.Default.Archive
        SubScreen.SUBJECT_KNOWLEDGE_BASE -> stringResource(R.string.nav_more_subject) to Icons.Default.MenuBook
        SubScreen.VERSION_CHECK -> stringResource(R.string.nav_more_updates) to Icons.Default.SystemUpdate
        SubScreen.STORAGE_MANAGER -> stringResource(R.string.nav_more_storage) to Icons.Default.SdCard
        SubScreen.SIMULATIONS -> stringResource(R.string.nav_more_simulations) to Icons.Default.Science
        SubScreen.TANBOARD -> stringResource(R.string.tanboard_nav_label) to Icons.Default.Draw
        SubScreen.CONNECTION_HELP -> stringResource(R.string.conn_help_nav_label) to Icons.Default.NetworkCheck
        SubScreen.EXTRA_SECTIONS_HUB, SubScreen.NONE, SubScreen.PDF_VIEWER -> stringResource(R.string.nav_tab_sections) to Icons.Default.DashboardCustomize
        else -> stringResource(R.string.nav_tab_sections) to Icons.Default.DashboardCustomize
    }

    NavigationBar(
        containerColor = MidnightSurface.copy(alpha = 0.95f),
        contentColor = TextPrimary,
        tonalElevation = 8.dp,
        windowInsets = WindowInsets.navigationBars,
        modifier = Modifier
            .fillMaxWidth()
            .border(BorderStroke(0.5.dp, GlassBorder))
    ) {
        val staticNavItems = listOf(
            Triple(NavigationTab.TODAY, stringResource(R.string.nav_tab_today), Icons.Default.Today),
            Triple(NavigationTab.CALENDAR, stringResource(R.string.nav_tab_calendar), Icons.Default.CalendarMonth),
            Triple(NavigationTab.HOMEWORK, stringResource(R.string.nav_tab_homework), Icons.Default.Assignment),
            Triple(NavigationTab.EXAMS, stringResource(R.string.nav_tab_exams), Icons.Default.Science),
            Triple(NavigationTab.ISSUES, stringResource(R.string.nav_tab_issues), Icons.Default.HelpOutline)
        )

        staticNavItems.forEach { (tab, label, icon) ->
            val isSelected = !isSubScreenActive && (currentTab == tab)
            NavigationBarItem(
                selected = isSelected,
                onClick = { onSelectTab(tab) },
                icon = {
                    Icon(
                        imageVector = icon,
                        contentDescription = label,
                        modifier = Modifier.size(22.dp)
                    )
                },
                label = {
                    Text(
                        text = label,
                        fontSize = tanweerTextSize(11f),
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                    )
                },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = TextOnAccent,
                    selectedTextColor = CyanAccent,
                    indicatorColor = CyanAccent,
                    unselectedIconColor = TextSecondary,
                    unselectedTextColor = TextMuted
                ),
                alwaysShowLabel = true
            )
        }

        // 6th Dynamic Morphing Tab with Slick Animation
        val isMoreSelected = isSubScreenActive
        NavigationBarItem(
            selected = isMoreSelected,
            onClick = { onSelectTab(NavigationTab.MORE) },
            icon = {
                AnimatedContent(
                    targetState = moreIcon,
                    transitionSpec = {
                        (fadeIn(animationSpec = tween(220, delayMillis = 50)) +
                            scaleIn(initialScale = 0.8f, animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy)))
                            .togetherWith(fadeOut(animationSpec = tween(150)) + scaleOut(targetScale = 0.8f))
                    },
                    label = "DynamicNavIcon"
                ) { targetIcon ->
                    Icon(
                        imageVector = targetIcon,
                        contentDescription = moreLabel,
                        modifier = Modifier.size(22.dp)
                    )
                }
            },
            label = {
                AnimatedContent(
                    targetState = moreLabel,
                    transitionSpec = {
                        fadeIn(animationSpec = tween(200)).togetherWith(fadeOut(animationSpec = tween(150)))
                    },
                    label = "DynamicNavLabel"
                ) { targetLabel ->
                    Text(
                        text = targetLabel,
                        fontSize = tanweerTextSize(10f),
                        fontWeight = if (isMoreSelected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            },
            colors = NavigationBarItemDefaults.colors(
                selectedIconColor = TextOnAccent,
                selectedTextColor = if (subScreen == SubScreen.EXTRA_SECTIONS_HUB) CyanAccent else WarmAmber,
                indicatorColor = if (subScreen == SubScreen.EXTRA_SECTIONS_HUB) CyanAccent else WarmAmber,
                unselectedIconColor = TextSecondary,
                unselectedTextColor = TextMuted
            ),
            alwaysShowLabel = true
        )
    }
}
