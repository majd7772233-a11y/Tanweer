import { Env, UserContext } from '../env';
import { requireGroupMember } from '../middleware/permissions';
import { errorResponse, jsonResponse } from '../lib/response';
import { isLiveActiveUser } from './homeworkAuth';
import { Role } from '../lib/roles';

export type LessonProgressStage = 'OPENED' | 'IN_PROGRESS' | 'ALL_PAGES_VIEWED' | 'COMPLETED';

const READING_VS_MASTERY_DISCLAIMER =
  'يمثل هذا المؤشر تقدم فتح ومشاهدة صفحات الدرس فقط، ولا يُعد إتقاناً تعليمياً أو تقييماً للواجبات.';

async function computeAndPersistVerifiedProgress(params: {
  db: D1Database;
  contentId: string;
  studentId: string;
  groupId: string;
  verifiedNewPageIds: string[];
  now: number;
}): Promise<{
  contentId: string;
  groupId: string;
  firstViewedAt: number;
  lastViewedAt: number;
  progressPercent: number;
  viewedPagesCount: number;
  totalPagesCount: number;
  isCompleted: boolean;
  completedAt: number | null;
  completionMethod: string | null;
  progressStage: LessonProgressStage;
  completionPolicy: string;
  lastVerifiedPageId: string | null;
  verifiedPageIds: string[];
  disclaimer: string;
}> {
  const { db, contentId, studentId, groupId, verifiedNewPageIds, now } = params;

  const existing = await db.prepare(
    `SELECT first_viewed_at, last_verified_page_id, is_completed, completed_at, completion_method
     FROM student_content_progress
     WHERE content_id = ? AND student_id = ? LIMIT 1`
  ).bind(contentId, studentId).first<{
    first_viewed_at: number;
    last_verified_page_id?: string | null;
    is_completed: number;
    completed_at: number | null;
    completion_method: string | null;
  }>();

  for (const pageId of verifiedNewPageIds) {
    await db.prepare(
      `INSERT INTO student_content_page_views (
         content_id, student_id, page_id, group_id, first_viewed_at, last_viewed_at, view_count
       ) VALUES (?, ?, ?, ?, ?, ?, 1)
       ON CONFLICT(content_id, student_id, page_id) DO UPDATE SET
         last_viewed_at = excluded.last_viewed_at,
         view_count = student_content_page_views.view_count + 1`
    ).bind(contentId, studentId, pageId, groupId, now, now).run();
  }

  const totalRow = await db.prepare(
    `SELECT COUNT(*) AS cnt FROM content_media WHERE content_id = ?`
  ).bind(contentId).first<{ cnt: number }>();
  const totalPages = Math.max(0, Number(totalRow?.cnt ?? 0));

  const viewedRows = (await db.prepare(
    `SELECT DISTINCT spv.page_id
     FROM student_content_page_views spv
     JOIN content_media cm ON cm.content_id = spv.content_id AND cm.id = spv.page_id
     WHERE spv.content_id = ? AND spv.student_id = ?`
  ).bind(contentId, studentId).all<{ page_id: string }>()).results || [];

  const verifiedPageIds = viewedRows.map(r => r.page_id);
  const viewedPages = verifiedPageIds.length;
  const lastVerifiedPageId =
    verifiedNewPageIds[verifiedNewPageIds.length - 1] ?? existing?.last_verified_page_id ?? null;

  let progressPercent = 0;
  let progressStage: LessonProgressStage = 'OPENED';
  let isCompleted = false;
  let completionMethod: string | null = existing?.completion_method ?? null;
  let completionPolicy = 'SERVER_VERIFIED_PAGES';

  if (totalPages === 0) {
    progressPercent = 0;
    progressStage = 'OPENED';
    isCompleted = false;
    completionPolicy = 'READING_ONLY_NO_PAGES';
    completionMethod = null;
  } else if (viewedPages >= totalPages) {
    progressPercent = 100;
    progressStage = 'COMPLETED';
    isCompleted = true;
    completionMethod = 'SERVER_VERIFIED_ALL_PAGES';
  } else if (viewedPages > 0) {
    progressPercent = Math.max(1, Math.min(99, Math.round((viewedPages / totalPages) * 100)));
    progressStage = 'IN_PROGRESS';
    isCompleted = existing?.is_completed === 1;
    if (isCompleted) {
      progressPercent = 100;
      progressStage = 'COMPLETED';
    }
  } else {
    progressPercent = 0;
    progressStage = 'OPENED';
    isCompleted = false;
  }

  const firstViewedAt = existing?.first_viewed_at || now;
  const completedAt = isCompleted ? (existing?.completed_at || now) : null;

  await db.prepare(
    `INSERT INTO student_content_progress (
       content_id, student_id, group_id, first_viewed_at, last_viewed_at,
       progress_percent, viewed_pages_count, total_pages_count,
       is_completed, completed_at, completion_method,
       progress_stage, completion_policy, last_verified_page_id, updated_at
     ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(content_id, student_id) DO UPDATE SET
       last_viewed_at = excluded.last_viewed_at,
       progress_percent = excluded.progress_percent,
       viewed_pages_count = excluded.viewed_pages_count,
       total_pages_count = excluded.total_pages_count,
       is_completed = excluded.is_completed,
       completed_at = COALESCE(student_content_progress.completed_at, excluded.completed_at),
       completion_method = excluded.completion_method,
       progress_stage = excluded.progress_stage,
       completion_policy = excluded.completion_policy,
       last_verified_page_id = COALESCE(excluded.last_verified_page_id, student_content_progress.last_verified_page_id),
       updated_at = excluded.updated_at`
  ).bind(
    contentId,
    studentId,
    groupId,
    firstViewedAt,
    now,
    progressPercent,
    viewedPages,
    totalPages,
    isCompleted ? 1 : 0,
    completedAt,
    completionMethod,
    progressStage,
    completionPolicy,
    lastVerifiedPageId,
    now
  ).run();

  if (!existing) {
    await db.prepare(
      `UPDATE contents SET views_count = COALESCE(views_count, 0) + 1 WHERE id = ?`
    ).bind(contentId).run();
  }

  return {
    contentId,
    groupId,
    firstViewedAt,
    lastViewedAt: now,
    progressPercent,
    viewedPagesCount: viewedPages,
    totalPagesCount: totalPages,
    isCompleted,
    completedAt,
    completionMethod,
    progressStage,
    completionPolicy,
    lastVerifiedPageId,
    verifiedPageIds,
    disclaimer: READING_VS_MASTERY_DISCLAIMER,
  };
}

export async function handleRecordLessonPageView(
  contentId: string,
  rawPageId: string,
  user: UserContext,
  env: Env
): Promise<Response> {
  const liveUser = await isLiveActiveUser(user.userId, env.DB);
  if (!liveUser.ok) {
    return errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403);
  }
  if (liveUser.role !== Role.STUDENT) {
    return errorResponse('FORBIDDEN_STUDENT_ONLY', 'تتبع مشاهدة صفحات الدرس متاح للطلاب فقط.', 403);
  }

  const content = await env.DB.prepare(
    `SELECT id, group_id, status FROM contents WHERE id = ? LIMIT 1`
  ).bind(contentId).first<{ id: string; group_id: string; status: string }>();
  if (!content) {
    return errorResponse('CONTENT_NOT_FOUND', 'الدرس غير موجود', 404);
  }
  if ((content.status || '').toUpperCase() === 'ARCHIVED') {
    return errorResponse('CONTENT_ARCHIVED', 'هذا الدرس مؤرشف حالياً.', 403);
  }

  const memberCheck = await requireGroupMember(user, content.group_id, env.DB);
  if (memberCheck) return memberCheck;

  const pageId = rawPageId.trim();
  if (!pageId) {
    return errorResponse('INVALID_PAGE_ID', 'معرّف الصفحة غير صالح.', 400);
  }

  const page = await env.DB.prepare(
    `SELECT id FROM content_media WHERE content_id = ? AND (id = ? OR object_key = ?) LIMIT 1`
  ).bind(contentId, pageId, pageId).first<{ id: string }>();
  if (!page) {
    return errorResponse('CONTENT_PAGE_NOT_FOUND', 'الصفحة المحددة لا تنتمي إلى هذا الدرس.', 404);
  }

  const progress = await computeAndPersistVerifiedProgress({
    db: env.DB,
    contentId,
    studentId: user.userId,
    groupId: content.group_id,
    verifiedNewPageIds: [page.id],
    now: Date.now(),
  });

  return jsonResponse({
    success: true,
    verifiedPageId: page.id,
    progress,
  });
}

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
    `SELECT id, group_id, status FROM contents WHERE id = ? LIMIT 1`
  ).bind(contentId).first<{ id: string; group_id: string; status: string }>();

  if (!content) {
    return errorResponse('CONTENT_NOT_FOUND', 'الدرس غير موجود', 404);
  }

  const memberCheck = await requireGroupMember(user, content.group_id, env.DB);
  if (memberCheck) return memberCheck;

  let body: {
    pageId?: string;
    viewedPageIds?: string[];
  } = {};
  try {
    body = await request.json();
  } catch {
    body = {};
  }

  // Strictly resolve ONLY server-verified page IDs belonging to this content_id.
  // Any client-supplied progressPercent, explicitComplete, markCompleted, or viewedPagesCount is IGNORED.
  const requestedIds = new Set<string>();
  if (typeof body.pageId === 'string' && body.pageId.trim()) {
    requestedIds.add(body.pageId.trim());
  }
  if (Array.isArray(body.viewedPageIds)) {
    for (const raw of body.viewedPageIds) {
      const cleaned = typeof raw === 'string' ? raw.trim() : '';
      if (cleaned) requestedIds.add(cleaned);
    }
  }

  const verifiedNewPageIds: string[] = [];
  if (requestedIds.size > 0) {
    const reqList = Array.from(requestedIds);
    const ph = reqList.map(() => '?').join(',');
    const matchedRows = (await env.DB.prepare(
      `SELECT id FROM content_media WHERE content_id = ? AND (id IN (${ph}) OR object_key IN (${ph}))`
    ).bind(contentId, ...reqList, ...reqList).all<{ id: string }>()).results || [];
    for (const r of matchedRows) {
      verifiedNewPageIds.push(r.id);
    }
  }

  const progress = await computeAndPersistVerifiedProgress({
    db: env.DB,
    contentId,
    studentId: user.userId,
    groupId: content.group_id,
    verifiedNewPageIds,
    now: Date.now(),
  });

  return jsonResponse({
    success: true,
    progress,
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
    `SELECT p.content_id, p.group_id, p.first_viewed_at, p.last_viewed_at,
            p.progress_percent, p.viewed_pages_count, p.total_pages_count,
            p.is_completed, p.completed_at, p.completion_method,
            p.progress_stage, p.completion_policy, p.last_verified_page_id
     FROM student_content_progress p
     WHERE p.group_id = ? AND p.student_id = ?`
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
    progress_stage?: string | null;
    completion_policy?: string | null;
    last_verified_page_id?: string | null;
  }>();

  const pageViewRows = (await env.DB.prepare(
    `SELECT content_id, page_id FROM student_content_page_views WHERE group_id = ? AND student_id = ?`
  ).bind(groupId, user.userId).all<{ content_id: string; page_id: string }>()).results || [];

  const pageIdsByContent = new Map<string, string[]>();
  for (const pv of pageViewRows) {
    const arr = pageIdsByContent.get(pv.content_id) || [];
    arr.push(pv.page_id);
    pageIdsByContent.set(pv.content_id, arr);
  }

  return jsonResponse({
    success: true,
    disclaimer: READING_VS_MASTERY_DISCLAIMER,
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
      progressStage: row.progress_stage || (row.is_completed === 1 ? 'COMPLETED' : 'OPENED'),
      completionPolicy: row.completion_policy || 'SERVER_VERIFIED_PAGES',
      lastVerifiedPageId: row.last_verified_page_id ?? null,
      verifiedPageIds: pageIdsByContent.get(row.content_id) || [],
    })),
  });
}
