import { Env, UserContext } from './env';
import { parseScheduleVoteType } from './services/scheduleValidation';
import { authenticateRequest } from './middleware/auth';
import { errorResponse, jsonResponse } from './lib/response';
import { handleLogin, handleRegister, handleLoginWithRecoveryCode } from './services/auth';
import { handleGenerateMyRecoveryCode, handleGetMyNotifications, handleMarkMyNotificationRead, handleArchiveMyNotification, handleRestoreMyNotification } from './services/notifications';
import {
  handleGetGroups,
  handleJoinGroupRequest,
  handleLeaveGroup,
  handleGetGroupMembers,
  handleUpdateGroupMemberRole,
  handleRemoveGroupMember,
  handleApproveGroupJoinRequest,
  handleRejectGroupJoinRequest,
  handleCreatePublicGroup,
  handleUpdateGroupMetadata,
} from './services/groups';
import {
  handleGetSchedule,
  handleCreateScheduleSlot,
  handleSaveScheduleBatch,
  handleDeleteScheduleSlot,
  handleGetScheduleProposals,
  handleProposeScheduleChange,
  handleGetScheduleVersions,
} from './services/schedule';
import { handleGetCalendarOverview, handleGetDayDetail } from './services/calendar';
import { handleCreateContent, handleVoteUseful, handleUpdateContent, handleDeleteContent, handleGetContents, handleGetAcademicArchive } from './services/content';
import { handleCreateHomework, handleGetHomeworks, handleToggleHomeworkCompletion, handleUpdateHomework, handleDeleteHomework } from './services/homework';
import { handleCreateExam, handleGetExams, handleUpdateExam, handleDeleteExam, handleToggleExamCompletion } from './services/exams';
import { handleCreateEvent, handleGetEvents, handleUpdateEvent, handleDeleteEvent, handleDismissSchoolAnnouncement } from './services/events';
import {
  handleAddIssueComment,
  handleCreateIssue,
  handleGetIssueDetails,
  handleGetIssues,
  handleMarkBestAnswer,
  handleDeleteIssue,
  handleDeleteIssueComment,
} from './services/issues';
import { handleRequestDeletion, handleVote } from './services/voting';
import { handleGetBooks } from './services/books';
import {
  handleCreateContentCorrection,
  handleGetGroupCorrections,
  handleApproveCorrection,
  handleRejectCorrection,
  handleGetCommunityDecisions,
  handleCreateCommunityDecision,
  handleVoteCommunityDecision,
  handleGetTeacherDashboardData,
  handleGetModeratorDashboardData,
  handleGetAdminDashboardData,
} from './services/governance';
import { handleGetGroupMessages, handlePostGroupMessage, handleDeleteGroupMessage, handleEditGroupMessage, handleGetGroupMessageEdits, handleToggleGroupMessageReaction, handleGetChatSettings, handleUpdateChatSettings, handleSetGroupMessagePin, handleSearchGroupMessages, handleGetGroupMessagePins } from './services/chat';
import { handleUploadGroupChatAttachment, handleGetGroupChatAttachment } from './services/groupChatAttachments';
import { handleGetGroupChatPolls, handleCreateGroupChatPoll, handleVoteGroupChatPoll, handleCloseGroupChatPoll } from './services/groupChatFeatures';
import { handleGetGroupChatTopics, handleCreateGroupChatTopic, handleGetGroupChatTopicMessages, handleSendGroupChatTopicMessage, handleCloseGroupChatTopic } from './services/groupChatTopics';
import { handleReportPrivateMessage, handleMarkPrivateMessageDelivered, handleListPrivateContacts, handleUploadPrivateChatAttachment, handleGetPrivateChatAttachment, handleDeletePrivateChatAttachment, handleListPrivateConversations, handleCreatePrivateConversation, handleGetPrivateMessages, handleSendPrivateMessage, handleMarkPrivateConversationRead, handleUpdatePrivateConversationSettings, handleBlockPrivateUser, handleUnblockPrivateUser, handleSearchPrivateMessages, handleMarkPrivateConversationUnread } from './services/privateChat';
import { handleGetProfile, handleUpdateProfile, handleUpdateMyLanguage, handleGetNotificationPreferences, handleUpdateNotificationPreferences, handleUpdateSchoolStudentStatus, handleRemoveSchoolStudentFromClass } from './services/users';
import { handleGetMedia, handleUploadMedia } from './services/media';
import { handleGetMyDevices, handleRevokeMyDevice, handleLogoutCurrentDevice, handleUpdatePushToken } from './services/devices';
import { handleCreateRoleRequest, handleGetMyRoleRequests, handleGetRoleMetadata, handleRedeemRoleCode } from './services/roleRequests';
import { handleCreateBugReport, handleGetMyBugReports } from './services/bugReports';
import { handleCreateProfileChangeRequest, handleGetMyProfileChangeRequests, handleGetProfileChangeInbox, handleDecideProfileChangeRequest } from './services/profileRequests';
import { handleGetMyAttendanceStatus, handleStudentAttendanceCheckIn, handleGetAttendanceGroups, handleUpdateAttendanceSetting, handleGetAttendanceRoster, handleCorrectAttendanceRecord } from './services/attendance';
import { handleRecordStudentContentProgress, handleOpenLessonPage, handleRecordLessonPageView, handleGetMyContentProgress } from './services/lessonProgress';
import {
  handleGetTeacherReportsOverview,
  handleGetTeacherHomeworkAnalytics,
  handleGetTeacherStudentsTable,
  handleGetGradingPolicies,
  handleUpsertGradingPolicy,
} from './services/homeworkAnalytics';
import {
  handleGetTeacherAssignments,
  handleGetTeacherHomeworks,
  handleCreateHomeworkV2,
  handleGetTeacherHomeworkDetail,
  handleUpdateHomeworkV2,
  handleCreateOrUpdateDraftVersionV2,
  handlePreviewDraftVersionV2,
  handlePublishDraftVersionV2,
  handleGetHomeworkVersionsV2,
  handlePublishHomeworkV2,
  handleScheduleHomeworkV2,
  handleCancelHomeworkScheduleV2,
  handleTransitionHomeworkStatusV2,
  handleSendHomeworkReminderV2,
  handleDeleteHomeworkV2,
  handleGetHomeworkSubmissionsRoster,
  handleGetStudentHomeworkSubmissionDetail,
  handleReviewStudentSubmission,
} from './services/homeworkV2Teacher';
import {
  handleGetAdminTeacherAssignmentsMeta,
  handleListAdminTeacherAssignments,
  handleCreateAdminTeacherAssignment,
  handleDeleteAdminTeacherAssignment,
  handleGetTeacherAssignmentsAuditReport,
} from './services/teacherAssignments';
import { retryPendingPushDeliveries } from './services/push';
import { Role, normalizeRole } from './lib/roles';
import {
  handleGetStudentHomeworksV2,
  handleGetStudentHomeworkDetailV2,
  handleStartOrResumeAttemptV2,
  handleSaveAttemptDraftV2,
  handleSubmitAttemptV2,
  handleSubmitHandwrittenNotebookV2,
} from './services/homeworkV2Student';
import {
  handleListTanBoards,
  handleCreateTanBoard,
  handleGetTanBoard,
  handleUpdateTanBoard,
  handleDeleteTanBoard,
  handleCreateShareSession,
  handleListGroupShareSessions,
  handleGetShareSession,
  handleJoinShareSession,
  handleUpdateShareSessionMode,
  handleCloseShareSession,
  handlePostSessionOps,
  handleGetSessionOps,
  handleRegisterGatewaySession,
  handleListActiveRoomsForStudent,
} from './services/tanboard';

async function handleUnifiedScheduleProposalVote(
  proposalId: string,
  user: import('./env').UserContext,
  env: Env,
  voteChoice: number
): Promise<Response> {
  const decision = await env.DB.prepare(
    `SELECT cd.id FROM community_decisions cd
     INNER JOIN schedule_proposals sp ON sp.id = cd.target_id AND sp.group_id = cd.group_id
     WHERE sp.id = ? AND cd.request_type IN ('SCHEDULE', 'SCHEDULE_CHANGE')
     ORDER BY CASE WHEN cd.status = 'PENDING' THEN 0 ELSE 1 END, cd.created_at DESC
     LIMIT 1`
  ).bind(proposalId).first<{ id: string }>();
  if (!decision) {
    return errorResponse('DECISION_NOT_FOUND', 'لا يوجد قرار جماعي مرتبط بهذا المقترح. حدّث قائمة القرارات ثم حاول مجدداً.', 404);
  }
  const voteRequest = new Request('https://tanweer.internal/api/v1/decisions/vote', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ voteChoice: voteChoice === 1 ? 1 : 0 }),
  });
  return handleVoteCommunityDecision(decision.id, user, voteRequest, env);
}

function resolveDefaultGroupId(user: UserContext, requestedGroupId: string | null): string | null {
  const requested = requestedGroupId?.trim();
  if (requested) return requested;
  const configuredDefault = user.defaultGroupId?.trim();
  if (configuredDefault) return configuredDefault;
  if (user.role === 'ADMIN' || !user.gradeId || !user.sectionId) return null;
  return 'class_' + user.gradeId + '_' + user.sectionId;
}
export async function handleApiRoute(request: Request, env: Env): Promise<Response> {
  const url = new URL(request.url);
  const path = url.pathname;
  const method = request.method;

  // Public Endpoints
  if (path === '/api/v1/auth/register' && method === 'POST') {
    return handleRegister(request, env);
  }
  if (path === '/api/v1/auth/login' && method === 'POST') {
    return handleLogin(request, env);
  }
  if (path === '/api/v1/auth/recovery-login' && method === 'POST') {
    return handleLoginWithRecoveryCode(request, env);
  }

  // Media Serving with Authentication & Membership Scoping
  if (path.startsWith('/api/v1/media/') && method === 'GET') {
    const mediaId = path.split('/')[4];
    return handleGetMedia(mediaId, request, env);
  }

  // Health check
  if (path === '/api/v1/health' || path === '/health') {
    return jsonResponse({ status: 'ok', app: 'Tanweer', timestamp: Date.now() });
  }

  // System Version & Release Check (Dynamic GitHub Release fetcher with fallback)
  if (path === '/api/v1/system/version' && method === 'GET') {
    // data_generation is a destructive client-side control signal. Never fabricate it.
    let dataGeneration = '';
    try {
      const genRow = await env.DB.prepare('SELECT value FROM system_settings WHERE key = ?').bind('data_generation').first<{ value: string }>();
      dataGeneration = typeof genRow?.value === 'string' ? genRow.value.trim() : '';
      if (!dataGeneration) return errorResponse('SYSTEM_GENERATION_UNAVAILABLE', 'تعذر التحقق من إصدار بيانات المنظومة. حاول مجدداً لاحقاً.', 503);
    } catch {
      return errorResponse('SYSTEM_GENERATION_UNAVAILABLE', 'تعذر التحقق من إصدار بيانات المنظومة. حاول مجدداً لاحقاً.', 503);
    }

    try {
      const ghRes = await fetch('https://api.github.com/repos/majd7772233-a11y/Tanweer/releases/latest', {
        headers: {
          'User-Agent': 'Tanweer-Server/1.0',
          'Accept': 'application/vnd.github.v3+json'
        }
      });
      if (ghRes.ok) {
        const rel = await ghRes.json() as any;
        const tag = rel.tag_name || 'v1.2.0';
        const verName = tag.replace(/^v/i, '');
        const apkAsset = Array.isArray(rel.assets) ? rel.assets.find((a: any) => a.name?.endsWith('.apk')) : null;
        const parts = verName.split('.').map((p: string) => parseInt(p, 10) || 0);
        const calcCode = parts.length === 3 ? parts[0] * 100 + parts[1] * 10 + parts[2] : (parts.length === 2 ? parts[0] * 100 + parts[1] : 120);

        let sha256Hex: string | null = null;
        const shaAsset = Array.isArray(rel.assets)
          ? rel.assets.find((a: any) => a.name?.toLowerCase().includes('sha256') || a.name?.toLowerCase().includes('checksum'))
          : null;
        if (shaAsset && shaAsset.browser_download_url) {
          try {
            const shaRes = await fetch(shaAsset.browser_download_url);
            if (shaRes.ok) {
              const text = await shaRes.text();
              const m = text.match(/\b([a-fA-F0-9]{64})\b/);
              if (m) sha256Hex = m[1].toLowerCase();
            }
          } catch {}
        }
        if (!sha256Hex && rel.body) {
          const bodyMatch = rel.body.match(/\b([a-fA-F0-9]{64})\b/);
          if (bodyMatch) sha256Hex = bodyMatch[1].toLowerCase();
        }


        return jsonResponse({
          currentVersion: verName,
          versionCode: calcCode,
          dataGeneration,
          minSupportedVersion: '1.0.0',
          minSupportedVersionCode: 1,
          isUpdateRequired: false,
          releaseDate: rel.published_at ? rel.published_at.slice(0, 10) : new Date().toISOString().slice(0, 10),
          changelog: rel.body ? rel.body.split('\n').map((l: string) => l.trim().replace(/^[-*•]\s*/, '')).filter((l: string) => l.length > 0) : [],
          downloadUrl: apkAsset ? apkAsset.browser_download_url : (rel.html_url || 'https://github.com/majd7772233-a11y/Tanweer/releases/latest'),
          sha256: sha256Hex,
        });
      }
    } catch (_: any) {}


    return jsonResponse({
      currentVersion: '1.2.0',
      versionCode: 120,
      dataGeneration,
      minSupportedVersion: '1.0.0',
      minSupportedVersionCode: 1,
      isUpdateRequired: false,
      releaseDate: '2026-10-06',
      changelog: [
        '✨ نظام الحوكمة الموحد والتصويت الشامل على القرارات المدرسية',
        '📷 ماسح السبورة الذكي عالي الدقة ومعالجة التباين التلقائي',
        '📚 مكتبة المناهج الذكية مع إدارة متقدمة لتخزين الكتب وحجم الذاكرة',
        '🛡️ محرك الصلاحيات الهرمي وتأمين الرتب المدرسية',
        '🚀 توافق متقدم مع أجهزة Android بدءاً من Android 6.0 (API 23+) وما فوق',
        '⚡ بنية مزامنة متكاملة Offline-First تضمن موثوقية العمل دون انقطاع'
      ],
      downloadUrl: 'https://github.com/majd7772233-a11y/Tanweer/releases/latest',
      sha256: '9f8337ec80c50d3663a8e7e174b5c777a834241e3d366a6a70a0006ee7885b00'
    });
  }

  // Unified Role Metadata (public)
  if (path === '/api/v1/roles/metadata' && method === 'GET') {
    return handleGetRoleMetadata();
  }

  // Authenticated routes
  const { user, error } = await authenticateRequest(request, env);
  if (error || !user) return error!;

  // School Admin: intentionally limited to student accounts and class membership.
  if (path.startsWith('/api/v1/admin/users/') && path.endsWith('/status') && method === 'PATCH') {
    const targetUserId = path.split('/')[5];
    return handleUpdateSchoolStudentStatus(targetUserId, user, request, env);
  }
  if (path.startsWith('/api/v1/admin/students/') && path.endsWith('/class-membership') && method === 'DELETE') {
    const targetUserId = path.split('/')[5];
    return handleRemoveSchoolStudentFromClass(targetUserId, user, env);
  }
  if (path === '/api/v1/admin/teacher-assignments/meta' && method === 'GET') {
    return handleGetAdminTeacherAssignmentsMeta(user, env);
  }
  if (path === '/api/v1/admin/teacher-assignments/audit-report' && method === 'GET') {
    return handleGetTeacherAssignmentsAuditReport(user, env);
  }
  if (path === '/api/v1/admin/teacher-assignments') {
    if (method === 'GET') return handleListAdminTeacherAssignments(user, request, env);
    if (method === 'POST') return handleCreateAdminTeacherAssignment(user, request, env);
  }
  const adminTaMatch = path.match(/^\/api\/v1\/admin\/teacher-assignments\/([^/]+)$/);
  if (adminTaMatch && method === 'DELETE') {
    return handleDeleteAdminTeacherAssignment(decodeURIComponent(adminTaMatch[1]), user, request, env);
  }
  if (path === '/api/v1/admin/push/retry' && method === 'POST') {
    const role = normalizeRole(user.role);
    if (role !== Role.ADMIN && role !== Role.SYSTEM_OWNER) {
      return errorResponse('FORBIDDEN_ADMIN_ONLY', 'صلاحية إعادة محاولة إشعارات الدفع للإدارة فقط.', 403);
    }
    const result = await retryPendingPushDeliveries(env);
    return jsonResponse({ success: true, ...result });
  }
  // Account-owned active device management. These endpoints never use the Owner Dashboard.
  if (path === '/api/v1/auth/devices' && method === 'GET') {
    return handleGetMyDevices(user, env);
  }
  if (path.startsWith('/api/v1/auth/devices/') && method === 'DELETE') {
    const deviceId = decodeURIComponent(path.substring('/api/v1/auth/devices/'.length));
    return handleRevokeMyDevice(deviceId, user, env);
  }
  if (path === '/api/v1/auth/logout' && method === 'POST') {
    return handleLogoutCurrentDevice(user, env);
  }
  if (path === '/api/v1/devices/push-token' && method === 'POST') {
    return handleUpdatePushToken(user, request, env);
  }

  // Role Upgrade Requests
  if (path === '/api/v1/role-requests' && method === 'POST') {
    return handleCreateRoleRequest(user, request, env);
  }
  if (path === '/api/v1/role-requests/my' && method === 'GET') {
    return handleGetMyRoleRequests(user, env);
  }
  if ((path === '/api/v1/role-requests/redeem' || path === '/api/v1/roles/redeem') && method === 'POST') {
    return handleRedeemRoleCode(user, request, env);
  }

  // Profile change requests (separate from role-upgrade requests).
  if (path === '/api/v1/profile-change-requests' && method === 'POST') {
    return handleCreateProfileChangeRequest(user, request, env);
  }
  if (path === '/api/v1/profile-change-requests/my' && method === 'GET') {
    return handleGetMyProfileChangeRequests(user, env);
  }
  if (path === '/api/v1/profile-change-requests/inbox' && method === 'GET') {
    return handleGetProfileChangeInbox(user, env);
  }
  if (path.startsWith('/api/v1/profile-change-requests/') && path.endsWith('/decision') && method === 'POST') {
    const requestId = path.split('/')[4];
    return handleDecideProfileChangeRequest(requestId, user, request, env);
  }

  // User Profile & Language Preference
  if (path === '/api/v1/me/notification-preferences') {
    if (method === 'GET') return handleGetNotificationPreferences(user, env);
    if (method === 'PATCH' || method === 'PUT' || method === 'POST') return handleUpdateNotificationPreferences(user, request, env);
  }
  if (path === '/api/v1/me/language' && (method === 'PATCH' || method === 'PUT' || method === 'POST')) {
    return handleUpdateMyLanguage(user, request, env);
  }
  if ((path === '/api/v1/me' || path === '/api/v1/profile') && method === 'GET') {
    return handleGetProfile(user, env);
  }
  if ((path === '/api/v1/me' || path === '/api/v1/profile') && (method === 'PATCH' || method === 'PUT' || method === 'POST')) {
    return handleUpdateProfile(user, request, env);
  }

  // Private application bug reports (kept separate from academic issues/Q&A).
  if (path === '/api/v1/bug-reports' && method === 'POST') {
    return handleCreateBugReport(user, request, env);
  }
  if (path === '/api/v1/bug-reports/my' && method === 'GET') {
    return handleGetMyBugReports(user, env);
  }

  // Groups
  if (path === '/api/v1/groups' && method === 'GET') {
    return handleGetGroups(user, env);
  }
  if (path === '/api/v1/groups' && method === 'POST') {
    return handleCreatePublicGroup(request, user, env);
  }
  if (path.startsWith('/api/v1/groups/') && path.endsWith('/join-request') && method === 'POST') {
    const groupId = path.split('/')[4];
    return handleJoinGroupRequest(groupId, user, request, env);
  }
  if (path.startsWith('/api/v1/groups/') && path.endsWith('/leave') && (method === 'POST' || method === 'DELETE')) {
    const groupId = path.split('/')[4];
    return handleLeaveGroup(groupId, user, env);
  }
  if (path.startsWith('/api/v1/groups/') && path.endsWith('/members') && method === 'GET') {
    const groupId = path.split('/')[4];
    return handleGetGroupMembers(groupId, user, env);
  }
  if (path.startsWith('/api/v1/groups/') && path.includes('/members/') && path.endsWith('/role') && method === 'POST') {
    const parts = path.split('/');
    const groupId = parts[4];
    const targetUserId = parts[6];
    return handleUpdateGroupMemberRole(groupId, targetUserId, user, request, env);
  }
  if (path.startsWith('/api/v1/groups/') && path.includes('/members/') && (path.endsWith('/remove') || method === 'DELETE')) {
    const parts = path.split('/');
    const groupId = parts[4];
    const targetUserId = parts[6];
    return handleRemoveGroupMember(groupId, targetUserId, false, user, env);
  }
  if (path.startsWith('/api/v1/groups/') && path.includes('/members/') && path.endsWith('/ban') && method === 'POST') {
    const parts = path.split('/');
    const groupId = parts[4];
    const targetUserId = parts[6];
    return handleRemoveGroupMember(groupId, targetUserId, true, user, env);
  }
  if (path.startsWith('/api/v1/groups/') && path.includes('/requests/') && path.endsWith('/approve') && method === 'POST') {
    const parts = path.split('/');
    const groupId = parts[4];
    const targetUserId = parts[6];
    return handleApproveGroupJoinRequest(groupId, targetUserId, user, env);
  }
  if (path.startsWith('/api/v1/groups/') && path.includes('/requests/') && path.endsWith('/reject') && method === 'POST') {
    const parts = path.split('/');
    const groupId = parts[4];
    const targetUserId = parts[6];
    return handleRejectGroupJoinRequest(groupId, targetUserId, user, env);
  }

  // Group metadata updates are manager-only and create structured timeline events.
  if (path.startsWith('/api/v1/groups/') && path.endsWith('/metadata') && method === 'PATCH') {
    const groupId = path.split('/')[4];
    return handleUpdateGroupMetadata(groupId, user, request, env);
  }
  // Bounded shared-group contacts; this is intentionally not an account directory.
  if (path === '/api/v1/chat/private/contacts' && method === 'GET') {
    return handleListPrivateContacts(user, env);
  }
  // Search is scoped by the service to the authenticated user's own conversations.
  if (path === '/api/v1/chat/private/search' && method === 'GET') {
    return handleSearchPrivateMessages(user, request, env);
  }
  // Private one-to-one chat is a separate domain from group chat.
  if (path === '/api/v1/chat/private/conversations') {
    if (method === 'GET') return handleListPrivateConversations(user, request, env);
    if (method === 'POST') return handleCreatePrivateConversation(user, request, env);
  }
  if (path.startsWith('/api/v1/chat/private/conversations/')) {
    const parts = path.split('/');
    const conversationId = decodeURIComponent(parts[6] || '');
    const action = parts[7] || '';
    if (action === 'messages' && method === 'GET') return handleGetPrivateMessages(conversationId, user, env);
    if (action === 'messages' && method === 'POST') return handleSendPrivateMessage(conversationId, user, request, env);
    if (action === 'read' && method === 'POST') return handleMarkPrivateConversationRead(conversationId, user, env);
    if (action === 'unread' && method === 'POST') return handleMarkPrivateConversationUnread(conversationId, user, env);
    if (action === 'settings' && method === 'PATCH') return handleUpdatePrivateConversationSettings(conversationId, user, request, env);
  }
  if (path.startsWith('/api/v1/chat/private/attachments/')) {
    const attachmentId = decodeURIComponent(path.split('/')[6] || '');
    if (method === 'GET') return handleGetPrivateChatAttachment(attachmentId, user, env);
    if (method === 'DELETE') return handleDeletePrivateChatAttachment(attachmentId, user, env);
  }
  if (path.startsWith('/api/v1/chat/private/conversations/') && path.endsWith('/attachments') && method === 'POST') {
    const conversationId = decodeURIComponent(path.split('/')[6] || '');
    return handleUploadPrivateChatAttachment(conversationId, user, request, env);
  }
  if (path.startsWith('/api/v1/chat/private/users/') && path.endsWith('/block')) {
    const targetUserId = decodeURIComponent(path.split('/')[6] || '');
    if (method === 'POST') return handleBlockPrivateUser(targetUserId, user, env);
    if (method === 'DELETE') return handleUnblockPrivateUser(targetUserId, user, env);
  }
  if (path.startsWith('/api/v1/chat/private/messages/') && path.endsWith('/delivered') && method === 'POST') {
    const messageId = decodeURIComponent(path.split('/')[6] || '');
    return handleMarkPrivateMessageDelivered(messageId, user, env);
  }
  if (path.startsWith('/api/v1/chat/private/messages/') && path.endsWith('/report') && method === 'POST') {
    const messageId = decodeURIComponent(path.split('/')[6] || '');
    return handleReportPrivateMessage(messageId, user, request, env);
  }

  // Per-account chat privacy preferences.
  if (path === '/api/v1/chat/settings') {
    if (method === 'GET') return handleGetChatSettings(user, env);
    if (method === 'PATCH') return handleUpdateChatSettings(user, request, env);
  }

  // Group chat attachments are always served through the authenticated group ACL.
  if (path.startsWith('/api/v1/groups/') && path.includes('/attachments')) {
    const parts = path.split('/');
    const groupId = parts[4] || '';
    if (parts.length === 6 && parts[5] === 'attachments' && method === 'POST') {
      return handleUploadGroupChatAttachment(groupId, user, request, env);
    }
    if (parts.length === 7 && parts[5] === 'attachments' && parts[6] && method === 'GET') {
      return handleGetGroupChatAttachment(groupId, decodeURIComponent(parts[6]), user, env);
    }
  }
  const groupTopicsMatch = path.match(/^\/api\/v1\/groups\/([^/]+)\/topics$/);
  if (groupTopicsMatch) {
    const groupId = decodeURIComponent(groupTopicsMatch[1]);
    if (method === 'GET') return handleGetGroupChatTopics(groupId, user, env);
    if (method === 'POST') return handleCreateGroupChatTopic(groupId, user, request, env);
  }
  const groupTopicActionMatch = path.match(/^\/api\/v1\/groups\/([^/]+)\/topics\/([^/]+)(?:\/(messages|close))?$/);
  if (groupTopicActionMatch) {
    const [, rawGroupId, rawTopicId, action] = groupTopicActionMatch;
    const groupId = decodeURIComponent(rawGroupId);
    const topicId = decodeURIComponent(rawTopicId);
    if (action === 'messages' && method === 'GET') return handleGetGroupChatTopicMessages(groupId, topicId, user, env);
    if (action === 'messages' && method === 'POST') return handleSendGroupChatTopicMessage(groupId, topicId, user, request, env);
    if (action === 'close' && method === 'POST') return handleCloseGroupChatTopic(groupId, topicId, user, env);
  }
  const groupPollsMatch = path.match(/^\/api\/v1\/groups\/([^/]+)\/polls$/);
  if (groupPollsMatch) {
    const groupId = decodeURIComponent(groupPollsMatch[1]);
    if (method === 'GET') return handleGetGroupChatPolls(groupId, user, env);
    if (method === 'POST') return handleCreateGroupChatPoll(groupId, user, request, env);
  }
  const groupPollActionMatch = path.match(/^\/api\/v1\/groups\/([^/]+)\/polls\/([^/]+)\/(vote|close)$/);
  if (groupPollActionMatch) {
    const [, groupId, pollId, action] = groupPollActionMatch;
    if (action === 'vote' && method === 'POST') return handleVoteGroupChatPoll(decodeURIComponent(groupId), decodeURIComponent(pollId), user, request, env);
    if (action === 'close' && method === 'POST') return handleCloseGroupChatPoll(decodeURIComponent(groupId), decodeURIComponent(pollId), user, env);
  }
  const groupPinsMatch = path.match(/^\/api\/v1\/groups\/([^/]+)\/messages\/pins$/);
  if (groupPinsMatch && method === 'GET') {
    return handleGetGroupMessagePins(decodeURIComponent(groupPinsMatch[1]), user, env);
  }  // Group search is matched before generic message-ID actions.
  const groupSearchMatch = path.match(/^\/api\/v1\/groups\/([^/]+)\/messages\/search$/);
  if (groupSearchMatch && method === 'GET') {
    return handleSearchGroupMessages(decodeURIComponent(groupSearchMatch[1]), user, request, env);
  }  // Group messages and message-level actions.
  if (path.startsWith('/api/v1/groups/') && path.includes('/messages/')) {
    const parts = path.split('/');
    const groupId = parts[4];
    const messageId = parts[6];
    const action = parts[7] || '';
    if (action === 'reactions' && method === 'POST') return handleToggleGroupMessageReaction(groupId, messageId, user, request, env);
    if (action === 'edits' && method === 'GET') return handleGetGroupMessageEdits(groupId, messageId, user, env);
    if (action === 'pin' && method === 'POST') return handleSetGroupMessagePin(groupId, messageId, user, request, env);
    if (!action && method === 'DELETE') return handleDeleteGroupMessage(groupId, messageId, user, env);
    if (!action && method === 'PATCH') return handleEditGroupMessage(groupId, messageId, user, request, env);
  }
  if (path.startsWith('/api/v1/groups/') && path.endsWith('/messages')) {
    const groupId = path.split('/')[4];
    if (method === 'GET') return handleGetGroupMessages(groupId, user, env);
    if (method === 'POST') return handlePostGroupMessage(groupId, user, request, env);
  }

  // Schedule CRUD & Lifecycle
  if (path.startsWith('/api/v1/schedule/') && path.endsWith('/batch') && method === 'POST') {
    const groupId = path.split('/')[4];
    return handleSaveScheduleBatch(groupId, user, request, env);
  }
  if (path.startsWith('/api/v1/schedule/') && path.endsWith('/slots') && method === 'POST') {
    const groupId = path.split('/')[4];
    return handleCreateScheduleSlot(groupId, user, request, env);
  }
  if (path.startsWith('/api/v1/schedule/') && path.includes('/slots/') && method === 'DELETE') {
    // /api/v1/schedule/{groupId}/slots/{dayOfWeek}/{slotOrder}
    const parts = path.split('/');
    const groupId = parts[4];
    const dayOfWeek = parseInt(parts[6]);
    const slotOrder = parseInt(parts[7]);
    return handleDeleteScheduleSlot(groupId, dayOfWeek, slotOrder, user, env);
  }
  if (path.startsWith('/api/v1/schedule/') && path.endsWith('/proposals') && method === 'GET') {
    const groupId = path.split('/')[4];
    return handleGetScheduleProposals(groupId, user, env);
  }
  if (path.startsWith('/api/v1/schedule/') && path.endsWith('/versions') && method === 'GET') {
    const groupId = path.split('/')[4];
    return handleGetScheduleVersions(groupId, user, env);
  }
  if (path.startsWith('/api/v1/schedule/proposals/') && path.endsWith('/vote') && method === 'POST') {
    const proposalId = path.split('/')[5];
    let body: { voteType?: unknown } | null = null;
    try { body = await request.json() as { voteType?: unknown }; } catch {}
    const voteChoice = parseScheduleVoteType(body?.voteType);
    if (voteChoice === null) return errorResponse('INVALID_VOTE_TYPE', 'نوع التصويت غير صالح؛ استخدم FOR أو AGAINST.', 400);
    return handleUnifiedScheduleProposalVote(proposalId, user, env, voteChoice);
  }
  if (path.startsWith('/api/v1/schedule/proposals/') && path.endsWith('/approve') && method === 'POST') {
    const proposalId = path.split('/')[5];
    return handleUnifiedScheduleProposalVote(proposalId, user, env, 1);
  }
  if (path.startsWith('/api/v1/schedule/proposals/') && path.endsWith('/reject') && method === 'POST') {
    const proposalId = path.split('/')[5];
    return handleUnifiedScheduleProposalVote(proposalId, user, env, 0);
  }
  if ((path === '/api/v1/schedule/proposals' || (path.startsWith('/api/v1/schedule/') && path.endsWith('/proposals'))) && method === 'POST') {
    return handleProposeScheduleChange(user, request, env);
  }
  if (path.startsWith('/api/v1/schedule/') && method === 'GET') {
    const groupId = path.split('/')[4];
    return handleGetSchedule(groupId, user, env);
  }

  // Calendar & Day
  if (path === '/api/v1/calendar' && method === 'GET') {
    const groupId = resolveDefaultGroupId(user, url.searchParams.get('groupId'));
    if (!groupId) return errorResponse('GROUP_REQUIRED', 'حدد المجموعة المدرسية المطلوبة أولاً.', 400);
    const month = url.searchParams.get('month') || '';
    return handleGetCalendarOverview(groupId, month, user, env);
  }
  if (path.startsWith('/api/v1/day/') && method === 'GET') {
    const date = path.split('/')[4];
    const groupId = resolveDefaultGroupId(user, url.searchParams.get('groupId'));
    if (!groupId) return errorResponse('GROUP_REQUIRED', 'حدد المجموعة المدرسية المطلوبة أولاً.', 400);
    return handleGetDayDetail(groupId, date, user, env);
  }

  // Content / Lessons & Media Upload
  if (path === '/api/v1/contents/progress' && method === 'GET') {
    const groupId = resolveDefaultGroupId(user, url.searchParams.get('groupId'));
    if (!groupId) return errorResponse('GROUP_REQUIRED', 'حدد المجموعة المدرسية المطلوبة أولاً.', 400);
    return handleGetMyContentProgress(groupId, user, env);
  }
  const contentPageOpenMatch = path.match(/^\/api\/v1\/contents\/([^/]+)\/pages\/([^/]+)\/open$/);
  if (contentPageOpenMatch && method === 'POST') {
    return handleOpenLessonPage(
      decodeURIComponent(contentPageOpenMatch[1]),
      decodeURIComponent(contentPageOpenMatch[2]),
      user,
      env
    );
  }
  const contentPageViewMatch = path.match(/^\/api\/v1\/contents\/([^/]+)\/pages\/([^/]+)\/view$/);
  if (contentPageViewMatch && method === 'POST') {
    return handleRecordLessonPageView(
      decodeURIComponent(contentPageViewMatch[1]),
      decodeURIComponent(contentPageViewMatch[2]),
      user,
      request,
      env
    );
  }
  const contentProgressMatch = path.match(/^\/api\/v1\/contents\/([^/]+)\/progress$/);
  if (contentProgressMatch && method === 'POST') {
    return handleRecordStudentContentProgress(decodeURIComponent(contentProgressMatch[1]), user, request, env);
  }
  if ((path === '/api/v1/contents/archive' || path === '/api/v1/content/archive') && method === 'GET') {
    return handleGetAcademicArchive(user, env);
  }
  if (path === '/api/v1/contents' && method === 'GET') {
    const groupId = resolveDefaultGroupId(user, url.searchParams.get('groupId'));
    if (!groupId) return errorResponse('GROUP_REQUIRED', 'حدد المجموعة المدرسية المطلوبة أولاً.', 400);
    return handleGetContents(groupId, user, env);
  }
  if (path === '/api/v1/media/upload' && method === 'POST') {
    return handleUploadMedia(user, request, env);
  }
  if (path === '/api/v1/content' && method === 'POST') {
    return handleCreateContent(user, request, env);
  }
  if (path.startsWith('/api/v1/content/') && path.endsWith('/useful') && method === 'POST') {
    const contentId = path.split('/')[4];
    return handleVoteUseful(contentId, user, env);
  }
  if (path.startsWith('/api/v1/content/') && path.endsWith('/corrections') && method === 'POST') {
    const contentId = path.split('/')[4];
    return handleCreateContentCorrection(contentId, user, request, env);
  }
  const contentParts = path.split('/');
  if (path.startsWith('/api/v1/content/') && contentParts.length === 5) {
    const contentId = contentParts[4];
    if (method === 'PUT' || method === 'PATCH' || method === 'POST') {
      return handleUpdateContent(contentId, user, request, env);
    }
    if (method === 'DELETE') {
      return handleDeleteContent(contentId, user, env);
    }
  }

  // Teacher Homework Management & Analytics
  if (path === '/api/v1/teacher/assignments' && method === 'GET') {
    return handleGetTeacherAssignments(user, env);
  }
  if (path === '/api/v1/teacher/homeworks' && method === 'GET') {
    return handleGetTeacherHomeworks(user, request, env);
  }
  if (path === '/api/v1/teacher/reports/overview' && method === 'GET') {
    return handleGetTeacherReportsOverview(user, request, env);
  }
  if (path === '/api/v1/teacher/reports/students-table' && method === 'GET') {
    return handleGetTeacherStudentsTable(user, request, env);
  }
  const teacherHwReportMatch = path.match(/^\/api\/v1\/teacher\/reports\/homeworks\/([^/]+)$/);
  if (teacherHwReportMatch && method === 'GET') {
    return handleGetTeacherHomeworkAnalytics(decodeURIComponent(teacherHwReportMatch[1]), user, env);
  }
  if (path === '/api/v1/teacher/grading-policies') {
    if (method === 'GET') return handleGetGradingPolicies(user, request, env);
    if (method === 'POST') return handleUpsertGradingPolicy(null, user, request, env);
  }
  const gradingPolicyMatch = path.match(/^\/api\/v1\/teacher\/grading-policies\/([^/]+)$/);
  if (gradingPolicyMatch && (method === 'PUT' || method === 'PATCH')) {
    return handleUpsertGradingPolicy(decodeURIComponent(gradingPolicyMatch[1]), user, request, env);
  }

  // Homeworks v2
  if (path === '/api/v1/homeworks/v2/student' && method === 'GET') {
    return handleGetStudentHomeworksV2(user, request, env);
  }
  if (path === '/api/v1/homeworks/v2' && method === 'POST') {
    return handleCreateHomeworkV2(user, request, env);
  }
  const hwV2AttemptMatch = path.match(/^\/api\/v1\/homeworks\/v2\/([^/]+)\/attempts\/([^/]+)\/(draft|submit)$/);
  if (hwV2AttemptMatch) {
    const hwId = decodeURIComponent(hwV2AttemptMatch[1]);
    const attemptId = decodeURIComponent(hwV2AttemptMatch[2]);
    const action = hwV2AttemptMatch[3];
    if (action === 'draft' && (method === 'PUT' || method === 'PATCH' || method === 'POST')) {
      return handleSaveAttemptDraftV2(hwId, attemptId, user, request, env);
    }
    if (action === 'submit' && method === 'POST') {
      return handleSubmitAttemptV2(hwId, attemptId, user, request, env);
    }
  }
  const hwV2StartAttemptMatch = path.match(/^\/api\/v1\/homeworks\/v2\/([^/]+)\/attempts\/start$/);
  if (hwV2StartAttemptMatch && method === 'POST') {
    return handleStartOrResumeAttemptV2(decodeURIComponent(hwV2StartAttemptMatch[1]), user, env);
  }
  const hwV2StudentReviewMatch = path.match(/^\/api\/v1\/homeworks\/v2\/([^/]+)\/submissions\/([^/]+)\/review$/);
  if (hwV2StudentReviewMatch && method === 'POST') {
    return handleReviewStudentSubmission(
      decodeURIComponent(hwV2StudentReviewMatch[1]),
      decodeURIComponent(hwV2StudentReviewMatch[2]),
      user,
      request,
      env
    );
  }
  const hwV2StudentDetailSubMatch = path.match(/^\/api\/v1\/homeworks\/v2\/([^/]+)\/submissions\/([^/]+)$/);
  if (hwV2StudentDetailSubMatch && method === 'GET') {
    return handleGetStudentHomeworkSubmissionDetail(
      decodeURIComponent(hwV2StudentDetailSubMatch[1]),
      decodeURIComponent(hwV2StudentDetailSubMatch[2]),
      user,
      env
    );
  }
  const hwV2SubmissionsMatch = path.match(/^\/api\/v1\/homeworks\/v2\/([^/]+)\/submissions$/);
  if (hwV2SubmissionsMatch) {
    const hwId = decodeURIComponent(hwV2SubmissionsMatch[1]);
    if (method === 'GET') return handleGetHomeworkSubmissionsRoster(hwId, user, request, env);
    if (method === 'POST') return handleSubmitHandwrittenNotebookV2(hwId, user, request, env);
  }
  const hwV2DraftPreviewMatch = path.match(/^\/api\/v1\/homeworks\/v2\/([^/]+)\/draft-version\/preview$/);
  if (hwV2DraftPreviewMatch && method === 'GET') {
    return handlePreviewDraftVersionV2(decodeURIComponent(hwV2DraftPreviewMatch[1]), user, env);
  }
  const hwV2DraftPublishMatch = path.match(/^\/api\/v1\/homeworks\/v2\/([^/]+)\/draft-version\/publish$/);
  if (hwV2DraftPublishMatch && method === 'POST') {
    return handlePublishDraftVersionV2(decodeURIComponent(hwV2DraftPublishMatch[1]), user, request, env);
  }
  const hwV2DraftMatch = path.match(/^\/api\/v1\/homeworks\/v2\/([^/]+)\/draft-version$/);
  if (hwV2DraftMatch && (method === 'POST' || method === 'PUT' || method === 'PATCH')) {
    return handleCreateOrUpdateDraftVersionV2(decodeURIComponent(hwV2DraftMatch[1]), user, request, env);
  }
  const hwV2VersionsMatch = path.match(/^\/api\/v1\/homeworks\/v2\/([^/]+)\/versions$/);
  if (hwV2VersionsMatch && method === 'GET') {
    return handleGetHomeworkVersionsV2(decodeURIComponent(hwV2VersionsMatch[1]), user, env);
  }
  const hwV2ActionMatch = path.match(/^\/api\/v1\/homeworks\/v2\/([^/]+)\/(teacher|student|publish|schedule|cancel-schedule|close|archive|remind)$/);
  if (hwV2ActionMatch) {
    const hwId = decodeURIComponent(hwV2ActionMatch[1]);
    const action = hwV2ActionMatch[2];
    if (action === 'teacher' && method === 'GET') return handleGetTeacherHomeworkDetail(hwId, user, env);
    if (action === 'student' && method === 'GET') return handleGetStudentHomeworkDetailV2(hwId, user, env);
    if (action === 'publish' && method === 'POST') return handlePublishHomeworkV2(hwId, user, env, request);
    if (action === 'schedule' && method === 'POST') return handleScheduleHomeworkV2(hwId, user, request, env);
    if (action === 'cancel-schedule' && method === 'POST') return handleCancelHomeworkScheduleV2(hwId, user, env);
    if (action === 'close' && method === 'POST') return handleTransitionHomeworkStatusV2(hwId, 'CLOSED', user, env);
    if (action === 'archive' && method === 'POST') return handleTransitionHomeworkStatusV2(hwId, 'ARCHIVED', user, env);
    if (action === 'remind' && method === 'POST') return handleSendHomeworkReminderV2(hwId, user, env);
  }
  const hwV2RootMatch = path.match(/^\/api\/v1\/homeworks\/v2\/([^/]+)$/);
  if (hwV2RootMatch) {
    const hwId = decodeURIComponent(hwV2RootMatch[1]);
    if (method === 'PUT' || method === 'PATCH') return handleUpdateHomeworkV2(hwId, user, request, env);
    if (method === 'DELETE') return handleDeleteHomeworkV2(hwId, user, env);
  }

  // Legacy-compatible Homeworks
  if (path === '/api/v1/homeworks' && method === 'GET') {
    const groupId = resolveDefaultGroupId(user, url.searchParams.get('groupId'));
    if (!groupId) return errorResponse('GROUP_REQUIRED', 'حدد المجموعة المدرسية المطلوبة أولاً.', 400);
    return handleGetHomeworks(groupId, user, env);
  }
  if (path === '/api/v1/homeworks' && method === 'POST') {
    return handleCreateHomework(user, request, env);
  }
  if (path.startsWith('/api/v1/homeworks/') && path.endsWith('/toggle') && method === 'POST') {
    const hwId = path.split('/')[4];
    return handleToggleHomeworkCompletion(hwId, user, request, env);
  }
  if (path.startsWith('/api/v1/homeworks/') && !path.endsWith('/toggle')) {
    const hwId = path.split('/')[4];
    if (method === 'PUT' || method === 'PATCH' || method === 'POST') {
      return handleUpdateHomework(hwId, user, request, env);
    }
    if (method === 'DELETE') {
      return handleDeleteHomework(hwId, user, env);
    }
  }

  // Exams
  if (path === '/api/v1/exams' && method === 'GET') {
    const groupId = resolveDefaultGroupId(user, url.searchParams.get('groupId'));
    if (!groupId) return errorResponse('GROUP_REQUIRED', 'حدد المجموعة المدرسية المطلوبة أولاً.', 400);
    return handleGetExams(groupId, user, env);
  }
  if (path === '/api/v1/exams' && method === 'POST') {
    return handleCreateExam(user, request, env);
  }
  if (path.startsWith('/api/v1/exams/')) {
    const parts = path.split('/');
    const examId = parts[4];
    if (parts[5] === 'toggle-completion' && method === 'POST') {
      return handleToggleExamCompletion(examId, user, request, env);
    }
    if (method === 'PUT' || method === 'PATCH') {
      return handleUpdateExam(examId, user, request, env);
    }
    if (method === 'DELETE') {
      return handleDeleteExam(examId, user, env);
    }
    if (method === 'POST') {
      return handleUpdateExam(examId, user, request, env);
    }
  }

  // Events
  if (path === '/api/v1/events' && method === 'GET') {
    const groupId = resolveDefaultGroupId(user, url.searchParams.get('groupId'));
    if (!groupId) return errorResponse('GROUP_REQUIRED', 'حدد المجموعة المدرسية المطلوبة أولاً.', 400);
    return handleGetEvents(groupId, user, env);
  }
  if (path === '/api/v1/events' && method === 'POST') {
    return handleCreateEvent(user, request, env);
  }
  if (path.startsWith('/api/v1/events/') && path.endsWith('/dismiss') && method === 'POST') {
    const eventId = path.split('/')[4];
    return handleDismissSchoolAnnouncement(eventId, user, env);
  }
  if (path.startsWith('/api/v1/events/')) {
    const eventId = path.split('/')[4];
    if (method === 'PUT' || method === 'PATCH' || method === 'POST') {
      return handleUpdateEvent(eventId, user, request, env);
    }
    if (method === 'DELETE') {
      return handleDeleteEvent(eventId, user, env);
    }
  }

  // Issues
  if (path === '/api/v1/issues' && method === 'GET') {
    const groupId = resolveDefaultGroupId(user, url.searchParams.get('groupId'));
    if (!groupId) return errorResponse('GROUP_REQUIRED', 'حدد المجموعة المدرسية المطلوبة أولاً.', 400);
    return handleGetIssues(groupId, user, env);
  }
  if (path === '/api/v1/issues' && method === 'POST') {
    return handleCreateIssue(user, request, env);
  }
  if (path.startsWith('/api/v1/issues/') && path.includes('/comments/') && method === 'DELETE') {
    const parts = path.split('/');
    const issueId = parts[4];
    const commentId = parts[6];
    return handleDeleteIssueComment(issueId, commentId, user, env);
  }
  if (path.startsWith('/api/v1/issues/') && path.endsWith('/comments') && method === 'POST') {
    const issueId = path.split('/')[4];
    return handleAddIssueComment(issueId, user, request, env);
  }
  if (path.startsWith('/api/v1/issues/') && method === 'GET') {
    const issueId = path.split('/')[4];
    return handleGetIssueDetails(issueId, user, env);
  }
  if (path.startsWith('/api/v1/issues/') && method === 'DELETE') {
    const issueId = path.split('/')[4];
    return handleDeleteIssue(issueId, user, env);
  }
  if (path.startsWith('/api/v1/issues/') && path.includes('/best-answer/') && method === 'POST') {
    const issueId = path.split('/')[4];
    const commentId = path.split('/')[6];
    return handleMarkBestAnswer(issueId, commentId, user, env);
  }

  // Voting & Deletions
  if (path === '/api/v1/voting/deletion-request' && method === 'POST') {
    return handleRequestDeletion(user, request, env);
  }
  if (path.startsWith('/api/v1/voting/') && path.endsWith('/vote') && method === 'POST') {
    const reqId = path.split('/')[4];
    return handleVote(reqId, user, request, env);
  }

  // Books
  if (path === '/api/v1/books' && method === 'GET') {
    const gradeIdParameter = url.searchParams.get('gradeId');
    const gradeId = Number(gradeIdParameter ?? (user.role === 'ADMIN' ? '' : user.gradeId.toString()));
    if (!Number.isInteger(gradeId) || gradeId < 7 || gradeId > 12) {
      return errorResponse('GRADE_REQUIRED', 'حدد الصف الدراسي المطلوب أولاً.', 400);
    }
    return handleGetBooks(gradeId, env);
  }

  // Content Corrections
  if (path.startsWith('/api/v1/groups/') && path.endsWith('/corrections') && method === 'GET') {
    const groupId = path.split('/')[4];
    return handleGetGroupCorrections(groupId, user, env);
  }
  if (path.startsWith('/api/v1/corrections/') && path.endsWith('/approve') && method === 'POST') {
    const corrId = path.split('/')[4];
    return handleApproveCorrection(corrId, user, env);
  }
  if (path.startsWith('/api/v1/corrections/') && path.endsWith('/reject') && method === 'POST') {
    const corrId = path.split('/')[4];
    return handleRejectCorrection(corrId, user, env);
  }

  // Community Decisions & Voting Engine
  if (path.startsWith('/api/v1/groups/') && path.endsWith('/decisions')) {
    const groupId = path.split('/')[4];
    if (method === 'GET') {
      return handleGetCommunityDecisions(groupId, user, env);
    }
    if (method === 'POST') {
      return handleCreateCommunityDecision(groupId, user, request, env);
    }
  }
  if (path.startsWith('/api/v1/decisions/') && path.endsWith('/vote') && method === 'POST') {
    const decisionId = path.split('/')[4];
    return handleVoteCommunityDecision(decisionId, user, request, env);
  }

  // Class attendance: the API revalidates role, class membership and teacher assignment.
  if (path === '/api/v1/attendance/me' && method === 'GET') {
    return handleGetMyAttendanceStatus(user, env);
  }
  if (path === '/api/v1/attendance/check-in' && method === 'POST') {
    return handleStudentAttendanceCheckIn(user, env);
  }
  if (path === '/api/v1/attendance/groups' && method === 'GET') {
    return handleGetAttendanceGroups(user, env);
  }
  const attendanceSettingMatch = path.match(/^\/api\/v1\/attendance\/groups\/([^/]+)\/settings$/);
  if (attendanceSettingMatch && method === 'PATCH') {
    return handleUpdateAttendanceSetting(decodeURIComponent(attendanceSettingMatch[1]), user, request, env);
  }
  const attendanceRosterMatch = path.match(/^\/api\/v1\/attendance\/groups\/([^/]+)\/roster$/);
  if (attendanceRosterMatch && method === 'GET') {
    return handleGetAttendanceRoster(decodeURIComponent(attendanceRosterMatch[1]), user, request, env);
  }
  const attendanceCorrectionMatch = path.match(/^\/api\/v1\/attendance\/groups\/([^/]+)\/students\/([^/]+)\/([^/]+)$/);
  if (attendanceCorrectionMatch && method === 'PATCH') {
    return handleCorrectAttendanceRecord(
      decodeURIComponent(attendanceCorrectionMatch[1]),
      decodeURIComponent(attendanceCorrectionMatch[2]),
      decodeURIComponent(attendanceCorrectionMatch[3]),
      user,
      request,
      env
    );
  }
  // Private account notifications and self-service recovery-code rotation.
  const notificationActionMatch = path.match(/^\/api\/v1\/notifications\/([^/]+)\/(read|archive|restore)$/);
  if (notificationActionMatch && method === 'POST') {
    const notificationId = decodeURIComponent(notificationActionMatch[1]);
    const action = notificationActionMatch[2];
    if (action === 'read') return handleMarkMyNotificationRead(user, notificationId, env);
    if (action === 'archive') return handleArchiveMyNotification(user, notificationId, env);
    return handleRestoreMyNotification(user, notificationId, env);
  }
  if (path === '/api/v1/notifications' && method === 'GET') {
    return handleGetMyNotifications(user, env, url.searchParams.get('archived') === 'true');
  }
  if (path === '/api/v1/me/recovery-code' && method === 'POST') {
    return handleGenerateMyRecoveryCode(user, env);
  }

  // In-App Role Dashboards
  if (path === '/api/v1/dashboards/teacher' && method === 'GET') {
    return handleGetTeacherDashboardData(user, env);
  }
  if (path === '/api/v1/dashboards/moderator' && method === 'GET') {
    return handleGetModeratorDashboardData(user, env);
  }
  if (path === '/api/v1/dashboards/admin' && method === 'GET') {
    return handleGetAdminDashboardData(user, env);
  }

  // TanBoard integrated whiteboard: boards, official spahboard-meeting gateway & audit ops log
  if (path === '/api/v1/tanboard/gateway/register' && method === 'POST') {
    return handleRegisterGatewaySession(user, request, env);
  }
  if (path === '/api/v1/tanboard/rooms/active' && method === 'GET') {
    return handleListActiveRoomsForStudent(user, env);
  }
  if (path === '/api/v1/tanboard/boards' && method === 'GET') {
    return handleListTanBoards(user, request, env);
  }
  if (path === '/api/v1/tanboard/boards' && method === 'POST') {
    return handleCreateTanBoard(user, request, env);
  }
  const tanBoardShareMatch = path.match(/^\/api\/v1\/tanboard\/boards\/([^/]+)\/share$/);
  if (tanBoardShareMatch && method === 'POST') {
    return handleCreateShareSession(decodeURIComponent(tanBoardShareMatch[1]), user, request, env);
  }
  const tanBoardMatch = path.match(/^\/api\/v1\/tanboard\/boards\/([^/]+)$/);
  if (tanBoardMatch) {
    const boardId = decodeURIComponent(tanBoardMatch[1]);
    if (method === 'GET') return handleGetTanBoard(boardId, user, env);
    if (method === 'PATCH' || method === 'PUT') return handleUpdateTanBoard(boardId, user, request, env);
    if (method === 'DELETE') return handleDeleteTanBoard(boardId, user, env);
  }
  const tanBoardGroupSessionsMatch = path.match(/^\/api\/v1\/tanboard\/groups\/([^/]+)\/sessions$/);
  if (tanBoardGroupSessionsMatch && method === 'GET') {
    return handleListGroupShareSessions(decodeURIComponent(tanBoardGroupSessionsMatch[1]), user, env);
  }
  const tanBoardSessionJoinMatch = path.match(/^\/api\/v1\/tanboard\/sessions\/([^/]+)\/join$/);
  if (tanBoardSessionJoinMatch && method === 'POST') {
    return handleJoinShareSession(decodeURIComponent(tanBoardSessionJoinMatch[1]), user, env);
  }
  const tanBoardSessionModeMatch = path.match(/^\/api\/v1\/tanboard\/sessions\/([^/]+)\/mode$/);
  if (tanBoardSessionModeMatch && method === 'PATCH') {
    return handleUpdateShareSessionMode(decodeURIComponent(tanBoardSessionModeMatch[1]), user, request, env);
  }
  const tanBoardSessionCloseMatch = path.match(/^\/api\/v1\/tanboard\/sessions\/([^/]+)\/close$/);
  if (tanBoardSessionCloseMatch && method === 'POST') {
    return handleCloseShareSession(decodeURIComponent(tanBoardSessionCloseMatch[1]), user, env);
  }
  const tanBoardSessionOpsMatch = path.match(/^\/api\/v1\/tanboard\/sessions\/([^/]+)\/ops$/);
  if (tanBoardSessionOpsMatch) {
    const sessionId = decodeURIComponent(tanBoardSessionOpsMatch[1]);
    if (method === 'GET') return handleGetSessionOps(sessionId, user, request, env);
    if (method === 'POST') return handlePostSessionOps(sessionId, user, request, env);
  }
  const tanBoardSessionMatch = path.match(/^\/api\/v1\/tanboard\/sessions\/([^/]+)$/);
  if (tanBoardSessionMatch && method === 'GET') {
    return handleGetShareSession(decodeURIComponent(tanBoardSessionMatch[1]), user, env);
  }

  return errorResponse('NOT_FOUND', 'المسار المطلوب غير موجود', 404);
}
