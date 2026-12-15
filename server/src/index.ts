import { Env } from './env';
import { handleApiRoute } from './router';
import { checkRateLimit } from './middleware/rateLimit';
import { errorResponse, jsonResponse } from './lib/response';
import { getUserFromToken } from './middleware/auth';
import { requireGroupMember } from './middleware/permissions';
import { getGroupChatSendPermission } from './services/chat';
import { handleGetOwnerBugReports, handleUpdateOwnerBugReport } from './services/bugReports';
import { publishDueScheduledHomeworks } from './services/homeworkV2Teacher';
import { retryPendingPushDeliveries } from './services/push';
import { generateId } from './lib/ids';
import {
  renderLoginHtml,
  renderDashboardHtml,
  verifyOwnerAuth,
  handleOwnerLogin,
  handleOwnerLogout,
  handleGetDashboardStats,
  handleGetDashboardUsers,
  handleGetDashboardRoles,
  handleChangeUserRole,
  handleDisableUser,
  handleEnableUser,
  handleRevokeUserSessions,
  handleReissueUserCredentials,
  handleRevokeUserRecoveryCode,
  handleGetRoleRequests,
  handleApproveRoleRequest,
  handleRejectRoleRequest,
  handleGetDashboardGroups,
  handleGetAuditLogs,
  handleGetDashboardContents,
  handleDeleteDashboardContent,
  handleTogglePinDashboardContent,
  handleGetDashboardHomeworks,
  handleDeleteDashboardHomework,
  handleGetDashboardExams,
  handleDeleteDashboardExam,
  handleGetDashboardEvents,
  handleDeleteDashboardEvent,
  handleGetDashboardIssues,
  handleDeleteDashboardIssue,
  handleGetDashboardSchedules,
  handleResetDashboardSchedule,
  handleGetDashboardDecisions,
  handleApplyDashboardDecision,
  handleRejectDashboardDecision,
  handleGetDashboardChatMessages,
  handleDeleteDashboardChatMessage,
  handleGetDashboardCorrections,
  handleExecuteSql,
  handleGetDashboardContentDetail,
  handleGetDashboardHomeworkDetail,
  handleGetDashboardMedia,
  handleGetDashboardUserDetail,
  handlePreviewPurge,
  handleExecutePurge,
  handleDashboardGetHolidays,
  handleDashboardCreateHoliday,
  handleDashboardDeleteHoliday,
} from './services/dashboard';
export { GroupChatDO } from './realtime/GroupChatDO';

export default {
  async fetch(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
    // Handle CORS Preflight
    if (request.method === 'OPTIONS') {
      return new Response(null, {
        headers: {
          'Access-Control-Allow-Origin': '*',
          'Access-Control-Allow-Methods': 'GET, POST, PUT, DELETE, PATCH, OPTIONS',
          'Access-Control-Allow-Headers': 'Content-Type, Authorization, X-Device-Id, X-App-Version, Idempotency-Key, X-Tanweer-Page-Receipt',
          'Access-Control-Expose-Headers': 'X-Tanweer-Page-Receipt, X-Tanweer-Receipt-Id, X-Tanweer-Receipt-Expires-At, X-Tanweer-Content-Id, X-Tanweer-Page-Id',
        },
      });
    }

    const url = new URL(request.url);

    // Apply the same per-IP request budget before WebSocket authentication/upgrade.
    // Keeping this ahead of the upgrade path prevents unauthenticated handshake floods
    // from bypassing the Worker-level limiter. Message sends still use the persisted
    // per-user/per-group Durable Object quota in addition to this connection guard.
    const rateLimitError = checkRateLimit(request);
    if (rateLimitError) return rateLimitError;

    // WebSocket upgrade for Group Chat with strict authentication & membership validation
    if (url.pathname.startsWith('/ws/groups/') || url.pathname.startsWith('/wss/groups/')) {
      const groupId = url.pathname.split('/')[3];
      if (!groupId) {
        return errorResponse('INVALID_GROUP', 'معرف المجموعة غير محدد');
      }

      // Check token from Query Parameter (?token=...) or Authorization header
      const token = url.searchParams.get('token') ||
        (request.headers.get('Authorization')?.startsWith('Bearer ') ? request.headers.get('Authorization')!.substring(7) : null);

      if (!token) {
        return errorResponse('UNAUTHORIZED', 'يرجى تقديم رمز الدخول للاتصال بالمحادثة المباشرة', 401);
      }

      try {
        const user = await getUserFromToken(token, env);
        if (!user) {
          return errorResponse('UNAUTHORIZED', 'رمز الدخول غير صالح أو منتهي الصلاحية', 401);
        }

        const memberCheck = await requireGroupMember(user, groupId, env.DB);
        if (memberCheck) {
          return memberCheck;
        }

        const chatPermission = await getGroupChatSendPermission(groupId, user.userId, user.role, env);

        const gradeNameMap: Record<number, string> = {
          7: 'سابع', 8: 'ثامن', 9: 'تاسع', 10: 'أول ثانوي', 11: 'ثاني ثانوي', 12: 'ثالث ثانوي'
        };
        const gradeSection = user.role === 'ADMIN'
          ? 'الإدارة المدرسية'
          : String(gradeNameMap[user.gradeId] || user.gradeId) + ' — ' + user.sectionId;

        // Create new request with verified identity headers injected server-side
        const modifiedHeaders = new Headers(request.headers);
        modifiedHeaders.set('X-User-Id', user.userId);
        modifiedHeaders.set('X-User-Name', encodeURIComponent(user.fullName));
        modifiedHeaders.set('X-User-Grade-Section', encodeURIComponent(gradeSection));
        modifiedHeaders.set('X-User-Role', user.role);
        modifiedHeaders.set('X-Device-Id', user.deviceId || '');
        modifiedHeaders.set('X-Group-Id', groupId);
        modifiedHeaders.set('X-Can-Send', chatPermission.allowed ? '1' : '0');

        const doRequest = new Request(request.url, {
          headers: modifiedHeaders,
        });

        const doId = env.CHAT.idFromName(groupId);
        const doStub = env.CHAT.get(doId);
        return doStub.fetch(doRequest);
      } catch (err: any) {
        return errorResponse('AUTH_ERROR', err?.message || 'خطأ أثناء مصادقة جلسة المحادثة', 500);
      }
    }

    // Owner Dashboard HTML Pages & API Endpoints
    if (url.pathname === '/dashboard/login' && request.method === 'GET') {
      return renderLoginHtml();
    }
    if ((url.pathname === '/dashboard/login' || url.pathname === '/api/dashboard/login') && request.method === 'POST') {
      return handleOwnerLogin(request, env);
    }
    if ((url.pathname === '/dashboard/logout' || url.pathname === '/api/dashboard/logout') && request.method === 'POST') {
      return handleOwnerLogout(request, env);
    }
    if (url.pathname === '/dashboard' || url.pathname === '/dashboard/') {
      const auth = await verifyOwnerAuth(request, env);
      if (!auth.isOwner) {
        return Response.redirect(`${url.origin}/dashboard/login`, 302);
      }
      return renderDashboardHtml();
    }
    if (url.pathname.startsWith('/api/dashboard/')) {
      const auth = await verifyOwnerAuth(request, env);
      if (!auth.isOwner) {
        return errorResponse('UNAUTHORIZED_OWNER', 'صلاحيات مالك المنظومة مطلوبة للوصول إلى لوحة التحكم', 401);
      }
      if (url.pathname === '/api/dashboard/stats' && request.method === 'GET') {
        return handleGetDashboardStats(env);
      }
      if (url.pathname === '/api/dashboard/users' && request.method === 'GET') {
        return handleGetDashboardUsers(request, env);
      }
      if (url.pathname === '/api/dashboard/roles' && request.method === 'GET') {
        return handleGetDashboardRoles(env);
      }
      if (url.pathname.startsWith('/api/dashboard/users/') && url.pathname.endsWith('/role') && request.method === 'POST') {
        const userId = url.pathname.split('/')[4];
        return handleChangeUserRole(userId, auth.ownerId, request, env);
      }
      if (url.pathname.startsWith('/api/dashboard/users/') && url.pathname.endsWith('/disable') && request.method === 'POST') {
        const userId = url.pathname.split('/')[4];
        return handleDisableUser(userId, auth.ownerId, request, env);
      }
      if (url.pathname.startsWith('/api/dashboard/users/') && url.pathname.endsWith('/enable') && request.method === 'POST') {
        const userId = url.pathname.split('/')[4];
        return handleEnableUser(userId, auth.ownerId, request, env);
      }
      if (url.pathname.startsWith('/api/dashboard/users/') && url.pathname.endsWith('/revoke-sessions') && request.method === 'POST') {
        const userId = url.pathname.split('/')[4];
        return handleRevokeUserSessions(userId, auth.ownerId, request, env);
      }
      if (url.pathname.startsWith('/api/dashboard/users/') && url.pathname.endsWith('/revoke-recovery-code') && request.method === 'POST') {
        const userId = url.pathname.split('/')[4];
        return handleRevokeUserRecoveryCode(userId, auth.ownerId, request, env);
      }
      if (url.pathname.startsWith('/api/dashboard/users/') && url.pathname.endsWith('/reissue-credentials') && request.method === 'POST') {
        const userId = url.pathname.split('/')[4];
        return handleReissueUserCredentials(userId, auth.ownerId, request, env);
      }
      if (url.pathname === '/api/dashboard/role-requests' && request.method === 'GET') {
        return handleGetRoleRequests(request, env);
      }
      if (url.pathname.startsWith('/api/dashboard/role-requests/') && url.pathname.endsWith('/approve') && request.method === 'POST') {
        const reqId = url.pathname.split('/')[4];
        return handleApproveRoleRequest(reqId, auth.ownerId, request, env);
      }
      if (url.pathname.startsWith('/api/dashboard/role-requests/') && url.pathname.endsWith('/reject') && request.method === 'POST') {
        const reqId = url.pathname.split('/')[4];
        return handleRejectRoleRequest(reqId, auth.ownerId, request, env);
      }
      if (url.pathname === '/api/dashboard/groups' && request.method === 'GET') {
        return handleGetDashboardGroups(env);
      }
      if (url.pathname === '/api/dashboard/audit-logs' && request.method === 'GET') {
        return handleGetAuditLogs(request, env);
      }
      if (url.pathname === '/api/dashboard/contents' && request.method === 'GET') {
        return handleGetDashboardContents(request, env);
      }
      if (url.pathname.startsWith('/api/dashboard/contents/') && url.pathname.endsWith('/pin') && request.method === 'POST') {
        const contentId = url.pathname.split('/')[4];
        return handleTogglePinDashboardContent(contentId, auth.ownerId, env);
      }
      if (url.pathname.startsWith('/api/dashboard/contents/') && request.method === 'DELETE') {
        const contentId = url.pathname.split('/')[4];
        return handleDeleteDashboardContent(contentId, auth.ownerId, env);
      }
      if (url.pathname === '/api/dashboard/homeworks' && request.method === 'GET') {
        return handleGetDashboardHomeworks(request, env);
      }
      if (url.pathname.startsWith('/api/dashboard/homeworks/') && !url.pathname.includes('/delete') && request.method === 'GET') {
        const hwId = url.pathname.split('/')[4];
        return handleGetDashboardHomeworkDetail(hwId, env);
      }
      if (url.pathname.startsWith('/api/dashboard/homeworks/') && request.method === 'DELETE') {
        const hwId = url.pathname.split('/')[4];
        return handleDeleteDashboardHomework(hwId, auth.ownerId, env);
      }
      if (url.pathname === '/api/dashboard/exams' && request.method === 'GET') {
        return handleGetDashboardExams(request, env);
      }
      if (url.pathname.startsWith('/api/dashboard/exams/') && request.method === 'DELETE') {
        const examId = url.pathname.split('/')[4];
        return handleDeleteDashboardExam(examId, auth.ownerId, env);
      }
      if (url.pathname === '/api/dashboard/events' && request.method === 'GET') {
        return handleGetDashboardEvents(request, env);
      }
      if (url.pathname.startsWith('/api/dashboard/events/') && request.method === 'DELETE') {
        const eventId = url.pathname.split('/')[4];
        return handleDeleteDashboardEvent(eventId, auth.ownerId, env);
      }
      // Owner-only application bug reports; intentionally separate from academic Issues.
      if (url.pathname === '/api/dashboard/bug-reports' && request.method === 'GET') {
        return handleGetOwnerBugReports(request, env);
      }
      if (url.pathname.startsWith('/api/dashboard/bug-reports/') && url.pathname.endsWith('/status') && request.method === 'POST') {
        const reportId = url.pathname.split('/')[4];
        return handleUpdateOwnerBugReport(reportId, auth.ownerId, request, env);
      }
      if (url.pathname === '/api/dashboard/issues' && request.method === 'GET') {
        return handleGetDashboardIssues(request, env);
      }
      if (url.pathname.startsWith('/api/dashboard/issues/') && request.method === 'DELETE') {
        const issueId = url.pathname.split('/')[4];
        return handleDeleteDashboardIssue(issueId, auth.ownerId, env);
      }
      if (url.pathname === '/api/dashboard/schedules' && request.method === 'GET') {
        return handleGetDashboardSchedules(env, request);
      }
      if (url.pathname.startsWith('/api/dashboard/schedules/') && url.pathname.endsWith('/reset') && request.method === 'POST') {
        const groupId = url.pathname.split('/')[4];
        return handleResetDashboardSchedule(groupId, auth.ownerId, env);
      }
      if (url.pathname === '/api/dashboard/decisions' && request.method === 'GET') {
        return handleGetDashboardDecisions(env);
      }
      if (url.pathname.startsWith('/api/dashboard/decisions/') && url.pathname.endsWith('/apply') && request.method === 'POST') {
        const decId = url.pathname.split('/')[4];
        return handleApplyDashboardDecision(decId, auth.ownerId, env);
      }
      if (url.pathname.startsWith('/api/dashboard/decisions/') && url.pathname.endsWith('/reject') && request.method === 'POST') {
        const decId = url.pathname.split('/')[4];
        return handleRejectDashboardDecision(decId, auth.ownerId, env);
      }
      if (url.pathname === '/api/dashboard/chat-messages' && request.method === 'GET') {
        return handleGetDashboardChatMessages(request, env);
      }
      if (url.pathname.startsWith('/api/dashboard/chat-messages/') && request.method === 'DELETE') {
        const msgId = url.pathname.split('/')[4];
        return handleDeleteDashboardChatMessage(msgId, auth.ownerId, env);
      }
      if (url.pathname === '/api/dashboard/corrections' && request.method === 'GET') {
        return handleGetDashboardCorrections(env);
      }
      if (url.pathname.startsWith('/api/dashboard/users/') && !url.pathname.includes('/role') && !url.pathname.includes('/disable') && !url.pathname.includes('/enable') && !url.pathname.includes('/revoke-sessions') && request.method === 'GET') {
        const userId = url.pathname.split('/')[4];
        return handleGetDashboardUserDetail(userId, env);
      }
      if (url.pathname.startsWith('/api/dashboard/contents/') && !url.pathname.endsWith('/pin') && request.method === 'GET') {
        const contentId = url.pathname.split('/')[4];
        return handleGetDashboardContentDetail(contentId, env);
      }
      if (url.pathname.startsWith('/api/dashboard/media/') && request.method === 'GET') {
        const mediaKey = url.pathname.substring('/api/dashboard/media/'.length);
        return handleGetDashboardMedia(mediaKey, env);
      }
      if (url.pathname === '/api/dashboard/system/purge/preview' && request.method === 'POST') {
        return handlePreviewPurge(request, auth.ownerId, env);
      }
      if (url.pathname === '/api/dashboard/system/purge' && request.method === 'POST') {
        return handleExecutePurge(request, auth.ownerId, env);
      }
      if (url.pathname === '/api/dashboard/holidays' && request.method === 'GET') {
        return handleDashboardGetHolidays(env);
      }
      if (url.pathname === '/api/dashboard/holidays' && request.method === 'POST') {
        return handleDashboardCreateHoliday(request, auth.ownerId, env);
      }
      if (url.pathname.startsWith('/api/dashboard/holidays/') && request.method === 'DELETE') {
        const holId = url.pathname.split('/')[4];
        return handleDashboardDeleteHoliday(holId, auth.ownerId, env);
      }
      if (url.pathname === '/api/dashboard/sql' && request.method === 'POST') {
        return handleExecuteSql(request, auth.ownerId, env);
      }
    }

    try {
      return await handleApiRoute(request, env);
    } catch (err: any) {
      console.error('Server error:', err);
      return errorResponse('INTERNAL_SERVER_ERROR', err?.message || 'حدث خطأ في الخادم', 500);
    }
  },

  async scheduled(_controller: ScheduledController, env: Env, ctx: ExecutionContext): Promise<void> {
    ctx.waitUntil(runScheduledCronJobs(env));
  },
};

export async function runScheduledCronJobs(env: Env, now = Date.now()): Promise<{
  homework: { status: 'OK' | 'FAILED'; summary?: Awaited<ReturnType<typeof publishDueScheduledHomeworks>>; error?: string };
  pushRetry: { status: 'OK' | 'FAILED'; summary?: Awaited<ReturnType<typeof retryPendingPushDeliveries>>; error?: string };
}> {
  const [hwResult, pushResult] = await Promise.allSettled([
    publishDueScheduledHomeworks(env),
    retryPendingPushDeliveries(env),
  ]);

  const homeworkOutcome = hwResult.status === 'fulfilled'
    ? { status: 'OK' as const, summary: hwResult.value }
    : {
        status: 'FAILED' as const,
        error: hwResult.reason instanceof Error ? hwResult.reason.message : String(hwResult.reason),
      };

  const pushOutcome = pushResult.status === 'fulfilled'
    ? { status: 'OK' as const, summary: pushResult.value }
    : {
        status: 'FAILED' as const,
        error: pushResult.reason instanceof Error ? pushResult.reason.message : String(pushResult.reason),
      };

  if (homeworkOutcome.status === 'FAILED') {
    console.error('[CRON][publishDueScheduledHomeworks] FAILED:', homeworkOutcome.error);
  } else {
    console.info('[CRON][publishDueScheduledHomeworks] SUMMARY:', JSON.stringify(homeworkOutcome.summary));
  }

  if (pushOutcome.status === 'FAILED') {
    console.error('[CRON][retryPendingPushDeliveries] FAILED:', pushOutcome.error);
  } else {
    console.info('[CRON][retryPendingPushDeliveries] SUMMARY:', JSON.stringify(pushOutcome.summary));
  }

  const persistCronLog = async (jobName: string, status: string, details: unknown, errorMessage: string | null) => {
    try {
      await env.DB.prepare(
        `INSERT INTO cron_execution_log (id, job_name, status, details_json, error_message, executed_at)
         VALUES (?, ?, ?, ?, ?, ?)`
      ).bind(
        generateId('cron'),
        jobName,
        status,
        details == null ? null : JSON.stringify(details),
        errorMessage ? errorMessage.slice(0, 500) : null,
        now
      ).run();
    } catch (logErr) {
      console.error(`[CRON][${jobName}] Failed to write cron_execution_log:`, logErr);
    }
  };

  await Promise.all([
    persistCronLog(
      'publish_due_scheduled_homeworks',
      homeworkOutcome.status,
      homeworkOutcome.summary ?? null,
      homeworkOutcome.error ?? null
    ),
    persistCronLog(
      'retry_pending_push_deliveries',
      pushOutcome.status,
      pushOutcome.summary ?? null,
      pushOutcome.error ?? null
    ),
  ]);

  return { homework: homeworkOutcome, pushRetry: pushOutcome };
}








