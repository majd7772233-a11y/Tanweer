import { Env, UserContext } from '../env';
import { generateId } from '../lib/ids';
import { requireGroupMember } from '../middleware/permissions';
import { errorResponse, jsonResponse } from '../lib/response';
import { isLiveActiveUser } from './homeworkAuth';
import { Role } from '../lib/roles';

export async function handleRecordStudentContentProgress(
  contentId: string,
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const liveUser = await isLiveActiveUser(user.userId, env.DB);
  if (!liveUser.ok) {
    return errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403);
  }

  if (liveUser.role !== Role.STUDENT) {
    return errorResponse('FORBIDDEN_STUDENT_ONLY', 'تتبع إنجاز الدروس متاح للطلاب فقط.', 403);
  }

  const content = await env.DB.prepare(
    `SELECT c.id, c.group_id,
            (SELECT COUNT(*) FROM content_media cm WHERE cm.content_id = c.id) AS total_pages
     FROM contents c
     WHERE c.id = ? LIMIT 1`
  ).bind(contentId).first<{ id: string; group_id: string; total_pages: number }>();

  if (!content) {
    return errorResponse('CONTENT_NOT_FOUND', 'الدرس غير موجود', 404);
  }

  const memberCheck = await requireGroupMember(user, content.group_id, env.DB);
  if (memberCheck) return memberCheck;

  let body: {
    viewedPagesCount?: number;
    totalPagesCount?: number;
    progressPercent?: number;
    explicitComplete?: boolean;
  } = {};
  try {
    body = await request.json();
  } catch {
    body = {};
  }

  const now = Date.now();
  const totalPages = Math.max(0, Number(content.total_pages ?? 0));
  const requestedViewedPages = Number(body.viewedPagesCount ?? 0);
  const viewedPages = Number.isFinite(requestedViewedPages) ? Math.max(0, Math.min(totalPages, Math.floor(requestedViewedPages))) : 0;

  const existing = await env.DB.prepare(
    `SELECT first_viewed_at, progress_percent, viewed_pages_count, is_completed, completed_at, completion_method
     FROM student_content_progress
     WHERE content_id = ? AND student_id = ? LIMIT 1`
  ).bind(contentId, user.userId).first<{
    first_viewed_at: number;
    progress_percent: number;
    viewed_pages_count: number;
    is_completed: number;
    completed_at: number | null;
    completion_method: string | null;
  }>();

  let computedPercent = typeof body.progressPercent === 'number' && Number.isFinite(body.progressPercent)
    ? Math.max(0, Math.min(100, body.progressPercent))
    : totalPages > 0
      ? Math.round((viewedPages / totalPages) * 100)
      : 10;

  // Monotonic progress guard
  const nextViewedPages = Math.max(existing?.viewed_pages_count || 0, viewedPages);
  computedPercent = Math.max(existing?.progress_percent || 0, computedPercent);

  const completedViaPages = totalPages > 0 && nextViewedPages >= totalPages;
  const isExplicit = body.explicitComplete === true;
  const shouldComplete = (existing?.is_completed === 1) || completedViaPages || isExplicit;
  const completionMethod = existing?.completion_method
    || (isExplicit ? 'EXPLICIT_COMPLETE' : completedViaPages ? 'AUTO_PAGES' : null);

  if (shouldComplete) {
    computedPercent = 100;
  }

  const firstViewedAt = existing?.first_viewed_at || now;
  const completedAt = shouldComplete ? (existing?.completed_at || now) : null;

  await env.DB.prepare(
    `INSERT INTO student_content_progress (
       content_id, student_id, group_id, first_viewed_at, last_viewed_at,
       progress_percent, viewed_pages_count, total_pages_count,
       is_completed, completed_at, completion_method, updated_at
     ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(content_id, student_id) DO UPDATE SET
       last_viewed_at = excluded.last_viewed_at,
       progress_percent = MAX(student_content_progress.progress_percent, excluded.progress_percent),
       viewed_pages_count = MAX(student_content_progress.viewed_pages_count, excluded.viewed_pages_count),
       total_pages_count = excluded.total_pages_count,
       is_completed = CASE WHEN student_content_progress.is_completed = 1 THEN 1 ELSE excluded.is_completed END,
       completed_at = COALESCE(student_content_progress.completed_at, excluded.completed_at),
       completion_method = COALESCE(student_content_progress.completion_method, excluded.completion_method),
       updated_at = excluded.updated_at`
  ).bind(
    contentId,
    user.userId,
    content.group_id,
    firstViewedAt,
    now,
    computedPercent,
    nextViewedPages,
    totalPages,
    shouldComplete ? 1 : 0,
    completedAt,
    completionMethod,
    now
  ).run();

  if (!existing) {
    // Increment global counter once on first individual open without confusing per-student analytics
    await env.DB.prepare(
      `UPDATE contents SET views_count = COALESCE(views_count, 0) + 1 WHERE id = ?`
    ).bind(contentId).run();
  }

  return jsonResponse({
    success: true,
    progress: {
      contentId,
      groupId: content.group_id,
      firstViewedAt,
      lastViewedAt: now,
      progressPercent: computedPercent,
      viewedPagesCount: nextViewedPages,
      totalPagesCount: totalPages,
      isCompleted: shouldComplete,
      completedAt,
      completionMethod,
    },
  });
}

export async function handleGetMyContentProgress(
  groupId: string,
  user: UserContext,
  env: Env
): Promise<Response> {
  const liveUser = await isLiveActiveUser(user.userId, env.DB);
  if (!liveUser.ok) return errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403);
  if (liveUser.role !== Role.STUDENT) return errorResponse('FORBIDDEN_STUDENT_ONLY', 'تتبع إنجاز الدروس متاح للطلاب فقط.', 403);
  const memberCheck = await requireGroupMember(user, groupId, env.DB);
  if (memberCheck) return memberCheck;

  const rows = await env.DB.prepare(
    `SELECT content_id, group_id, first_viewed_at, last_viewed_at, progress_percent,
            viewed_pages_count, total_pages_count, is_completed, completed_at, completion_method
     FROM student_content_progress
     WHERE group_id = ? AND student_id = ?`
  ).bind(groupId, user.userId).all<{
    content_id: string;
    group_id: string;
    first_viewed_at: number;
    last_viewed_at: number;
    progress_percent: number;
    viewed_pages_count: number;
    total_pages_count: number;
    is_completed: number;
    completed_at: number | null;
    completion_method: string | null;
  }>();

  return jsonResponse({
    success: true,
    items: (rows.results || []).map(row => ({
      contentId: row.content_id,
      groupId: row.group_id,
      firstViewedAt: row.first_viewed_at,
      lastViewedAt: row.last_viewed_at,
      progressPercent: Number(row.progress_percent || 0),
      viewedPagesCount: Number(row.viewed_pages_count || 0),
      totalPagesCount: Number(row.total_pages_count || 0),
      isCompleted: row.is_completed === 1,
      completedAt: row.completed_at ?? null,
      completionMethod: row.completion_method ?? null,
    })),
  });
}
