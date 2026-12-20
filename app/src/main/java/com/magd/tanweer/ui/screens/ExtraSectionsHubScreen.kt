package com.magd.tanweer.ui.screens

import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.data.model.Role
import com.magd.tanweer.data.model.getRoleEnum
import com.magd.tanweer.R
import com.magd.tanweer.ui.SubScreen
import com.magd.tanweer.ui.RoleCenterAccess
import com.magd.tanweer.ui.roleCenterAccess
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.GlassButton
import com.magd.tanweer.ui.components.GlassCard
import com.magd.tanweer.ui.components.GlassFilterChip
import com.magd.tanweer.ui.components.HorizontalFilterStrip
import com.magd.tanweer.ui.components.GlassPill
import com.magd.tanweer.ui.theme.*

@Composable
fun ExtraSectionsHubScreen(
    viewModel: TanweerViewModel
) {
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val userRole = currentUser?.getRoleEnum() ?: Role.STUDENT
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategoryFilter by remember { mutableStateOf("ALL") }

    val categories = listOf(
        "ALL" to stringResource(R.string.hub_cat_all),
        "ACADEMIC" to stringResource(R.string.hub_cat_academic),
        "COMMUNITY" to stringResource(R.string.hub_cat_community),
        "ROLES" to stringResource(R.string.hub_cat_roles),
        "SETTINGS" to stringResource(R.string.hub_cat_settings)
    )

    val matchesHubSearch: (String) -> Boolean = { searchableText ->
        ExtraSectionsHubSearchPolicy.matches(searchQuery, searchableText)
    }
    val showLibraryCard = matchesHubSearch(
        stringResource(R.string.hub_card_library_title) + " " +
            stringResource(R.string.hub_card_library_subtitle) +
            " مكتبة الكتب المناهج pdf دراسية تحميل تخزين curriculum books library pdf storage"
    )
    val showSimulationsCard = matchesHubSearch(
        stringResource(R.string.simulations_hub_title) + " " +
            stringResource(R.string.simulations_hub_description) +
            " PhET simulations interactive lab physics chemistry mathematics biology المحاكاة التفاعلية تجارب مختبر"
    )
    val showTanBoardCard = matchesHubSearch(
        stringResource(R.string.tanboard_title) + " " +
            stringResource(R.string.tanboard_hub_subtitle) +
            " سبورة تفاعلية رسم رياضيات pdf ألعاب غرف TanBoard whiteboard drawing"
    )
    val showCatchUpCard = matchesHubSearch(
        stringResource(R.string.hub_card_catchup_title) + " " +
            stringResource(R.string.hub_card_catchup_subtitle) +
            " ماذا فاتني غياب واجبات دروس سابقة استدراك catch up absence summary"
    )
    val showScheduleCard = matchesHubSearch(
        stringResource(R.string.hub_card_schedule_title) + " " +
            stringResource(R.string.hub_card_schedule_subtitle) +
            " جدول حصص أسبوعي مواعيد مقترحات weekly class schedule timetable"
    )
    val showTimelineCard = matchesHubSearch(
        stringResource(R.string.hub_card_timeline_title) + " " +
            stringResource(R.string.hub_card_timeline_subtitle) +
            " رحلة المادة خط زمني دروس مستودع معرفة subject journey timeline roadmap"
    )
    val showArchiveCard = matchesHubSearch(
        stringResource(R.string.hub_card_archive_title) + " " +
            stringResource(R.string.hub_card_archive_subtitle) +
            " أرشيف أكاديمي سجل سنوي سنوات سابقة academic archive past years"
    )
    val showAcademicSection = (selectedCategoryFilter == "ALL" || selectedCategoryFilter == "ACADEMIC") &&
        (showLibraryCard || showSimulationsCard || showTanBoardCard || showCatchUpCard || showScheduleCard || showTimelineCard || showArchiveCard)

    val showDecisionsCard = matchesHubSearch(
        stringResource(R.string.hub_card_decisions_title) + " " +
            stringResource(R.string.hub_card_decisions_subtitle) +
            " قرارات تصويت جماعي حوكمة ديمقراطية نصاب community decisions governance voting"
    )
    val showGroupsCard = matchesHubSearch(
        stringResource(R.string.hub_card_groups_title) + " " +
            stringResource(R.string.hub_card_groups_subtitle) +
            " مجموعات شعب دردشة حية صف أعضاء groups sections clubs live chat"
    )
    val showPrivateChatsCard = matchesHubSearch(
        stringResource(R.string.private_chats_title) + " " +
            stringResource(R.string.private_chats_subtitle) +
            " private chats direct messages one-to-one private messaging محادثات خاصة رسائل"
    )
    val showEventsCard = matchesHubSearch(
        stringResource(R.string.hub_card_events_title) + " " +
            stringResource(R.string.hub_card_events_subtitle) +
            " فعاليات انشطة مسابقات مناسبات اجازات احداث school events activities holidays"
    )
    val showGlobalSearchCard = matchesHubSearch(
        stringResource(R.string.hub_card_search_title) + " " +
            stringResource(R.string.hub_card_search_subtitle) +
            " بحث شامل دروس واجبات كتب وسائط global search engine"
    )
    val showCommunitySection = (selectedCategoryFilter == "ALL" || selectedCategoryFilter == "COMMUNITY") &&
        (showDecisionsCard || showGroupsCard || showPrivateChatsCard || showEventsCard || showGlobalSearchCard)

    val roleCenterAvailability = roleCenterAccess(userRole, selectedCategoryFilter)
    val showTeacherRoleCard = roleCenterAvailability == RoleCenterAccess.AVAILABLE &&
        userRole == Role.TEACHER &&
        matchesHubSearch(
            stringResource(R.string.hub_card_teacher_title) + " " +
                stringResource(R.string.hub_card_teacher_subtitle) +
                " مركز التعليم للأستاذ المعتمد إدارة الواجبات الرسمية الاختبارات الدورية الإجابات النموذجية teacher dashboard"
        )
    val showModeratorRoleCard = roleCenterAvailability == RoleCenterAccess.AVAILABLE &&
        userRole == Role.MODERATOR &&
        matchesHubSearch(
            stringResource(R.string.hub_card_moderator_title) + " " +
                stringResource(R.string.hub_card_moderator_subtitle) +
                " مركز إشراف الشعبة والتدقيق تقارير المحادثة التصحيحات مقترحات الطلاب moderator center"
        )
    val showAdminRoleCard = roleCenterAvailability == RoleCenterAccess.AVAILABLE &&
        userRole == Role.ADMIN &&
        matchesHubSearch(
            stringResource(R.string.hub_card_admin_title) + " " +
                stringResource(R.string.hub_card_admin_subtitle) +
                " لوحة مدير المدرسة والنظام إدارة الشعب كادر المعلمين سجلات التدقيق admin dashboard"
        )
    val showAvailableRoleCenterSection = showTeacherRoleCard || showModeratorRoleCard || showAdminRoleCard
    val showLockedRoleCenterCard = roleCenterAvailability == RoleCenterAccess.LOCKED &&
        matchesHubSearch(
            stringResource(R.string.hub_section_role_locked) +
                " مراكز الإدارة والرتب مسؤول شعبة أستاذ معتمد مدير المدرسة role centers"
        )

    val showProfileCard = matchesHubSearch(
        stringResource(R.string.hub_card_profile_title) + " " +
            stringResource(R.string.hub_card_profile_subtitle) +
            " ملف شخصي مساهمات رتبة أوسمة ترقية حساب profile badges"
    )
    val showVersionCard = matchesHubSearch(
        stringResource(R.string.hub_card_version_title) + " " +
            stringResource(R.string.hub_card_version_subtitle) +
            " تحديثات إصدار فحص النسخة ترقية changelog version updates"
    )
    val showSettingsCard = matchesHubSearch(
        stringResource(R.string.hub_card_settings_title) + " " +
            stringResource(R.string.hub_card_settings_subtitle) +
            " إعدادات حجم الخط سمة مظهر مزامنة إشعارات لغة settings language theme"
    )
    val showSettingsSection = (selectedCategoryFilter == "ALL" || selectedCategoryFilter == "SETTINGS") &&
        (showProfileCard || showVersionCard || showSettingsCard)

    val hasSearchResults = showAcademicSection || showCommunitySection ||
        showAvailableRoleCenterSection || showLockedRoleCenterCard || showSettingsSection

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 48.dp)
    ) {
        // Hero Header Banner
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(
                                MidnightSurface,
                                CyanAccent.copy(alpha = 0.12f),
                                ElectricBlue.copy(alpha = 0.25f)
                            )
                        )
                    )
                    .border(1.dp, CyanGlow.copy(alpha = 0.4f), RoundedCornerShape(20.dp))
                    .padding(18.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(CyanGlow.copy(alpha = 0.3f))
                                .border(1.5.dp, CyanAccent, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("✨", fontSize = tanweerTextSize(22f))
                        }
                        Column {
                            Text(
                                text = stringResource(R.string.hub_hero_title),
                                fontSize = tanweerTextSize(18f),
                                fontWeight = FontWeight.Black,
                                color = CyanAccent
                            )
                            Text(
                                text = stringResource(R.string.hub_hero_subtitle),
                                fontSize = tanweerTextSize(12f),
                                color = TextSecondary
                            )
                        }
                    }

                    // Search inside sections
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = {
                            Text(
                                stringResource(R.string.hub_search_placeholder),
                                fontSize = tanweerTextSize(12f),
                                color = TextMuted
                            )
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Default.Search,
                                contentDescription = stringResource(R.string.hub_search_cd),
                                tint = CyanAccent
                            )
                        },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(
                                        Icons.Default.Clear,
                                        contentDescription = stringResource(R.string.hub_clear_cd),
                                        tint = TextSecondary
                                    )
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CyanAccent,
                            unfocusedBorderColor = GlassBorder,
                            focusedContainerColor = MidnightSurface.copy(alpha = 0.8f),
                            unfocusedContainerColor = MidnightSurface.copy(alpha = 0.6f),
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        ),
                        singleLine = true
                    )

                    // Quick Category Filter Row with an explicit continuation cue.
                    HubCategoryFilterRow(
                        categories = categories,
                        selectedCategoryFilter = selectedCategoryFilter,
                        onCategorySelected = { selectedCategoryFilter = it },
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
        }

        if (searchQuery.isNotBlank() && !hasSearchResults) {
            item {
                HubSearchEmptyState(onClear = { searchQuery = "" })
            }
        }

        // Section 1: Academic & Learning Hub
        if (showAcademicSection) {
            item {
                HubCategoryHeader(title = stringResource(R.string.hub_section_academic), color = CyanAccent)
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (showLibraryCard) {
                        HubActionCard(
                            title = stringResource(R.string.hub_card_library_title),
                            subtitle = stringResource(R.string.hub_card_library_subtitle),
                            badge = stringResource(R.string.hub_card_library_badge),
                            badgeColor = CyanAccent,
                            icon = Icons.Default.LocalLibrary,
                            accentColor = CyanAccent,
                            onClick = { viewModel.setSubScreen(SubScreen.LIBRARY) }
                        )
                    }

                    if (showSimulationsCard) {
                        HubActionCard(
                            title = stringResource(R.string.simulations_hub_title),
                            subtitle = stringResource(R.string.simulations_hub_description),
                            badge = stringResource(R.string.simulations_hub_badge),
                            badgeColor = PurpleAccent,
                            icon = Icons.Default.Science,
                            accentColor = PurpleAccent,
                            onClick = { viewModel.setSubScreen(SubScreen.SIMULATIONS) }
                        )
                    }

                    if (showTanBoardCard) {
                        HubActionCard(
                            title = stringResource(R.string.tanboard_title),
                            subtitle = stringResource(R.string.tanboard_hub_subtitle),
                            badge = stringResource(R.string.tanboard_hub_badge),
                            badgeColor = EmeraldGreen,
                            icon = Icons.Default.Draw,
                            accentColor = EmeraldGreen,
                            onClick = { viewModel.setSubScreen(SubScreen.TANBOARD) }
                        )
                    }

                    if (showCatchUpCard) {
                        HubActionCard(
                            title = stringResource(R.string.hub_card_catchup_title),
                            subtitle = stringResource(R.string.hub_card_catchup_subtitle),
                            badge = stringResource(R.string.hub_card_catchup_badge),
                            badgeColor = WarmAmber,
                            icon = Icons.Default.WorkHistory,
                            accentColor = WarmAmber,
                            onClick = { viewModel.setSubScreen(SubScreen.WHAT_DID_I_MISS) }
                        )
                    }

                    if (showScheduleCard) {
                        HubActionCard(
                            title = stringResource(R.string.hub_card_schedule_title),
                            subtitle = stringResource(R.string.hub_card_schedule_subtitle),
                            badge = stringResource(R.string.hub_card_schedule_badge),
                            badgeColor = EmeraldGreen,
                            icon = Icons.Default.Schedule,
                            accentColor = EmeraldGreen,
                            onClick = { viewModel.setSubScreen(SubScreen.SCHEDULE) }
                        )
                    }

                    if (showTimelineCard) {
                        HubActionCard(
                            title = stringResource(R.string.hub_card_timeline_title),
                            subtitle = stringResource(R.string.hub_card_timeline_subtitle),
                            badge = stringResource(R.string.hub_card_timeline_badge),
                            badgeColor = PurpleAccent,
                            icon = Icons.Default.Timeline,
                            accentColor = PurpleAccent,
                            onClick = { viewModel.setSubScreen(SubScreen.TIMELINE) }
                        )
                    }

                    if (showArchiveCard) {
                        HubActionCard(
                            title = stringResource(R.string.hub_card_archive_title),
                            subtitle = stringResource(R.string.hub_card_archive_subtitle),
                            badge = stringResource(R.string.hub_card_archive_badge),
                            badgeColor = TextSecondary,
                            icon = Icons.Default.Archive,
                            accentColor = TextSecondary,
                            onClick = { viewModel.setSubScreen(SubScreen.ACADEMIC_HISTORY) }
                        )
                    }
                }
            }
        }

        // Section 2: Community & Governance
        if (showCommunitySection) {
            item {
                HubCategoryHeader(title = stringResource(R.string.hub_section_community), color = EmeraldGreen)
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (showDecisionsCard) {
                        HubActionCard(
                            title = stringResource(R.string.hub_card_decisions_title),
                            subtitle = stringResource(R.string.hub_card_decisions_subtitle),
                            badge = stringResource(R.string.hub_card_decisions_badge),
                            badgeColor = EmeraldGreen,
                            icon = Icons.Default.HowToVote,
                            accentColor = EmeraldGreen,
                            onClick = { viewModel.setSubScreen(SubScreen.COMMUNITY_DECISIONS) }
                        )
                    }

                    if (showPrivateChatsCard) {
                        HubActionCard(
                            title = stringResource(R.string.private_chats_title),
                            subtitle = stringResource(R.string.private_chats_subtitle),
                            badge = stringResource(R.string.private_chats_hub_badge),
                            badgeColor = PurpleAccent,
                            icon = Icons.Default.Chat,
                            accentColor = PurpleAccent,
                            onClick = { viewModel.setSubScreen(SubScreen.PRIVATE_CHATS) }
                        )
                    }

                    if (showGroupsCard) {
                        HubActionCard(
                            title = stringResource(R.string.hub_card_groups_title),
                            subtitle = stringResource(R.string.hub_card_groups_subtitle),
                            badge = stringResource(R.string.hub_card_groups_badge),
                            badgeColor = CyanAccent,
                            icon = Icons.Default.Groups,
                            accentColor = CyanAccent,
                            onClick = { viewModel.setSubScreen(SubScreen.GROUPS) }
                        )
                    }

                    if (showEventsCard) {
                        HubActionCard(
                            title = stringResource(R.string.hub_card_events_title),
                            subtitle = stringResource(R.string.hub_card_events_subtitle),
                            badge = stringResource(R.string.hub_card_events_badge),
                            badgeColor = PurpleAccent,
                            icon = Icons.Default.Event,
                            accentColor = PurpleAccent,
                            onClick = { viewModel.setSubScreen(SubScreen.EVENTS) }
                        )
                    }

                    if (showGlobalSearchCard) {
                        HubActionCard(
                            title = stringResource(R.string.hub_card_search_title),
                            subtitle = stringResource(R.string.hub_card_search_subtitle),
                            badge = stringResource(R.string.hub_card_search_badge),
                            badgeColor = CyanAccent,
                            icon = Icons.Default.Search,
                            accentColor = CyanAccent,
                            onClick = { viewModel.setSubScreen(SubScreen.SEARCH) }
                        )
                    }
                }
            }
        }

        // Section 3: Current Role Center Only
        if (showAvailableRoleCenterSection) {
            item {
                HubCategoryHeader(title = stringResource(R.string.hub_section_role_active), color = WarmAmber)
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (showTeacherRoleCard) {
                        HubActionCard(
                            title = stringResource(R.string.hub_card_teacher_title),
                            subtitle = stringResource(R.string.hub_card_teacher_subtitle),
                            badge = stringResource(R.string.hub_card_teacher_badge),
                            badgeColor = PurpleAccent,
                            icon = Icons.Default.School,
                            accentColor = PurpleAccent,
                            onClick = { viewModel.setSubScreen(SubScreen.TEACHER_DASHBOARD) }
                        )
                    }

                    if (showModeratorRoleCard) {
                        HubActionCard(
                            title = stringResource(R.string.hub_card_moderator_title),
                            subtitle = stringResource(R.string.hub_card_moderator_subtitle),
                            badge = stringResource(R.string.hub_card_moderator_badge),
                            badgeColor = WarmAmber,
                            icon = Icons.Default.Shield,
                            accentColor = WarmAmber,
                            onClick = { viewModel.setSubScreen(SubScreen.MODERATOR_DASHBOARD) }
                        )
                    }

                    if (showAdminRoleCard) {
                        HubActionCard(
                            title = stringResource(R.string.hub_card_admin_title),
                            subtitle = stringResource(R.string.hub_card_admin_subtitle),
                            badge = stringResource(R.string.hub_card_admin_badge),
                            badgeColor = RubyRed,
                            icon = Icons.Default.AdminPanelSettings,
                            accentColor = RubyRed,
                            onClick = { viewModel.setSubScreen(SubScreen.ADMIN_DASHBOARD) }
                        )
                    }
                }
            }
        }

        if (showLockedRoleCenterCard) {
            item {
                HubCategoryHeader(title = stringResource(R.string.hub_section_role_locked), color = WarmAmber)
            }
            item {
                LockedRoleCenterCard(
                    onOpenProfile = { viewModel.setSubScreen(SubScreen.PROFILE) }
                )
            }
        }

        // Section 4: Account & System Updates
        if (showSettingsSection) {
            item {
                HubCategoryHeader(title = stringResource(R.string.hub_section_settings), color = TextSecondary)
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (showProfileCard) {
                        HubActionCard(
                            title = stringResource(R.string.hub_card_profile_title),
                            subtitle = stringResource(R.string.hub_card_profile_subtitle),
                            badge = stringResource(R.string.hub_card_profile_badge),
                            badgeColor = CyanAccent,
                            icon = Icons.Default.Person,
                            accentColor = CyanAccent,
                            onClick = { viewModel.setSubScreen(SubScreen.PROFILE) }
                        )
                    }

                    if (showVersionCard) {
                        HubActionCard(
                            title = stringResource(R.string.hub_card_version_title),
                            subtitle = stringResource(R.string.hub_card_version_subtitle),
                            badge = stringResource(R.string.hub_card_version_badge, com.magd.tanweer.BuildConfig.VERSION_NAME),
                            badgeColor = EmeraldGreen,
                            icon = Icons.Default.SystemUpdate,
                            accentColor = EmeraldGreen,
                            onClick = { viewModel.setSubScreen(SubScreen.VERSION_CHECK) }
                        )
                    }

                    if (showSettingsCard) {
                        HubActionCard(
                            title = stringResource(R.string.hub_card_settings_title),
                            subtitle = stringResource(R.string.hub_card_settings_subtitle),
                            badge = stringResource(R.string.hub_card_settings_badge),
                            badgeColor = TextSecondary,
                            icon = Icons.Default.Settings,
                            accentColor = TextSecondary,
                            onClick = { viewModel.setSubScreen(SubScreen.SETTINGS) }
                        )
                    }
                }
            }
        }
    }
}


@Composable
internal fun HubSearchEmptyState(
    onClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    GlassCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("hub_search_empty_state"),
        backgroundColor = GlassSurface
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.hub_search_no_results_title),
                fontSize = tanweerTextSize(14f),
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
                textAlign = TextAlign.Center
            )
            Text(
                text = stringResource(R.string.hub_search_no_results_description),
                fontSize = tanweerTextSize(12f),
                color = TextSecondary,
                textAlign = TextAlign.Center
            )
            GlassButton(
                text = stringResource(R.string.hub_search_clear_action),
                icon = Icons.Default.Clear,
                onClick = onClear,
                modifier = Modifier.fillMaxWidth().testTag("hub_search_clear_action")
            )
        }
    }
}

@Composable
internal fun HubCategoryFilterRow(
    categories: List<Pair<String, String>>,
    selectedCategoryFilter: String,
    onCategorySelected: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()

    Column(modifier = modifier.fillMaxWidth()) {
        HorizontalFilterStrip(
            state = listState,
            edgeColor = MidnightSurface,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("hub_category_filter_row"),
            contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
            itemSpacing = 6.dp
        ) {
            items(items = categories, key = { it.first }) { (categoryKey, categoryLabel) ->
                val isSelected = selectedCategoryFilter == categoryKey
                GlassFilterChip(
                    selected = isSelected,
                    onClick = { onCategorySelected(categoryKey) },
                    modifier = Modifier.testTag("hub_category_chip_$categoryKey"),
                    containerColor = MidnightSurface.copy(alpha = 0.65f),
                    selectedContainerColor = CyanAccent,
                    labelColor = TextSecondary,
                    selectedLabelColor = TextOnAccent
                ) {
                    Text(
                        text = categoryLabel,
                        fontSize = tanweerTextSize(11f),
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
        }

        // The hub always contains multiple categories; keep the swipe cue visible
        // from the first frame instead of depending on post-measure scroll flags.
        if (categories.size > 1) {
            Text(
                text = stringResource(R.string.hub_category_scroll_hint),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("hub_category_scroll_hint"),
                textAlign = TextAlign.End,
                fontSize = tanweerTextSize(10f),
                color = TextMuted
            )
        }
    }
}

@Composable
internal fun LockedRoleCenterCard(
    onOpenProfile: () -> Unit,
    modifier: Modifier = Modifier
) {
    GlassCard(
        modifier = modifier.fillMaxWidth(),
        backgroundColor = MidnightSurface.copy(alpha = 0.88f),
        borderColor = WarmAmber.copy(alpha = 0.48f)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(WarmAmber.copy(alpha = 0.14f))
                        .border(1.dp, WarmAmber.copy(alpha = 0.38f), RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = WarmAmber,
                        modifier = Modifier.size(21.dp)
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = stringResource(R.string.hub_role_center_locked_title),
                        fontSize = tanweerTextSize(13f),
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary
                    )
                    GlassPill(
                        text = stringResource(R.string.hub_role_center_required_badge),
                        color = WarmAmber,
                        bgColor = WarmAmber.copy(alpha = 0.14f)
                    )
                }
            }

            Text(
                text = stringResource(R.string.hub_role_center_locked_description),
                fontSize = tanweerTextSize(11f),
                color = TextSecondary,
                lineHeight = tanweerLineHeight(16f)
            )

            GlassButton(
                text = stringResource(R.string.hub_role_center_request_upgrade),
                onClick = onOpenProfile,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("hub_role_locked_upgrade_button"),
                color = WarmAmber,
                textColor = TextOnAccent,
                icon = Icons.Default.Person
            )
        }
    }
}

@Composable
private fun HubCategoryHeader(title: String, color: Color) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .width(4.dp)
                .height(18.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(color)
        )
        Text(
            text = title,
            fontSize = tanweerTextSize(15f),
            fontWeight = FontWeight.Bold,
            color = color
        )
    }
}

/**
 * Compact, full-surface action card for the services hub.
 *
 * GlassCard already contributes 16dp of inner padding. Keep the content free of a
 * second padding layer so cards remain short while retaining a comfortable target.
 */
@Composable
internal fun HubActionCard(
    title: String,
    subtitle: String,
    badge: String,
    badgeColor: Color,
    icon: ImageVector,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    GlassCard(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 80.dp)
            .clickable(
                role = androidx.compose.ui.semantics.Role.Button,
                onClick = onClick
            ),
        backgroundColor = MidnightSurface.copy(alpha = 0.85f),
        borderColor = accentColor.copy(alpha = 0.25f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(accentColor.copy(alpha = 0.15f))
                    .border(1.dp, accentColor.copy(alpha = 0.4f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(19.dp)
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = title,
                        modifier = Modifier.weight(1f),
                        fontSize = tanweerTextSize(13f),
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    GlassPill(
                        text = badge,
                        color = badgeColor,
                        bgColor = badgeColor.copy(alpha = 0.15f),
                        modifier = Modifier.padding(start = 2.dp)
                    )
                }

                Text(
                    text = subtitle,
                    fontSize = tanweerTextSize(11f),
                    color = TextSecondary,
                    lineHeight = tanweerLineHeight(15f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Icon(
                imageVector = Icons.Default.ChevronLeft,
                contentDescription = null,
                tint = CyanAccent,
                modifier = Modifier.size(17.dp)
            )
        }
    }
}
