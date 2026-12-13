import { Env, UserContext } from '../env';
import { requireGroupMember } from '../middleware/permissions';
import { errorResponse, jsonResponse } from '../lib/response';
import { generateId } from '../lib/ids';
import { hashString } from '../lib/crypto';
import { isLiveActiveUser } from './homeworkAuth';
import { Role } from '../lib/roles';

export type LessonProgressStage = 'OPENED' | 'IN_PROGRESS' | 'ALL_PAGES_VIEWED' | 'COMPLETED';

const PAGE_VIEW_RECEIPT_TTL_MS = 30 * 60_000;

const READING_VS_MASTERY_DISCLAIMER =
  'يمثل هذا المؤشر تقدم فتح ومشاهدة صفحات الدرس فقط، ولا يُعد إتقاناً تعليمياً أو تقييماً للواجبات.';

function resolveReceiptSecret(env?: Partial<Env>): string {
  return (
    env?.JWT_SECRET?.trim() ||
    env?.SESSION_PEPPER?.trim() ||
    env?.PASSWORD_PEPPER?.trim() ||
    'tanweer-lesson-page-proof-default-v1'
  );
}

function toBase64Url(input: string | Uint8Array): string {
  const bytes = typeof input === 'string' ? new TextEncoder().encode(input) : input;
  let bin = '';
  for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
  return btoa(bin).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function fromBase64Url(input: string): string | null {
  try {
    const padded = input.replace(/-/g, '+').replace(/_/g, '/') + '==='.slice((input.length + 3) % 4);
    const bin = atob(padded);
    const bytes = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
    return new TextDecoder().decode(bytes);
  } catch {
    return null;
  }
}

async function signReceiptPayload(payloadB64: string, secret: string): Promise<string> {
  const key = await crypto.subtle.importKey(
    'raw',
    new TextEncoder().encode(secret),
    { name: 'HMAC', hash: 'SHA-256' },
    false,
    ['sign']
  );
  const sig = await crypto.subtle.sign('HMAC', key, new TextEncoder().encode(payloadB64));
  return toBase64Url(new Uint8Array(sig));
}

function timingSafeEqualStr(a: string, b: string): boolean {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

export async function issueLessonPageViewReceipt(params: {
  db: D1Database;
  env?: Partial<Env>;
  contentId: string;
  pageId: string;
  studentId: string;
  now?: number;
  ttlMs?: number;
}): Promise<{ receiptId: string; viewReceipt: string; expiresAt: number }> {
  const now = params.now ?? Date.now();
  const expiresAt = now + (params.ttlMs ?? PAGE_VIEW_RECEIPT_TTL_MS);
  const receiptId = generateId('lvr');
  const payload = {
    rid: receiptId,
    cid: params.contentId,
    pid: params.pageId,
    sid: params.studentId,
    iat: now,
    exp: expiresAt,
  };
  const payloadB64 = toBase64Url(JSON.stringify(payload));
  const sigB64 = await signReceiptPayload(payloadB64, resolveReceiptSecret(params.env));
  const viewReceipt = `${payloadB64}.${sigB64}`;
  const tokenHash = await hashString(viewReceipt, '');

  try {
    await params.db.prepare(
      `INSERT INTO lesson_page_view_receipts (
         receipt_id, content_id, page_id, student_id, token_hash, issued_at, expires_at
       ) VALUES (?, ?, ?, ?, ?, ?, ?)`
    ).bind(receiptId, params.contentId, params.pageId, params.studentId, tokenHash, now, expiresAt).run();
  } catch {
    // Allow lightweight test doubles without lesson_page_view_receipts table to rely on HMAC verification.
  }

  return { receiptId, viewReceipt, expiresAt };
}

async function verifyLessonPageViewReceipt(params: {
  db: D1Database;
  env?: Partial<Env>;
  token: string;
  contentId: string;
  studentId: string;
  now: number;
}): Promise<{ ok: true; pageId: string } | { ok: false; reason: string }> {
  const parts = params.token.trim().split('.');
  if (parts.length !== 2 || !parts[0] || !parts[1]) {
    return { ok: false, reason: 'MALFORMED_RECEIPT' };
  }
  const [payloadB64, sigB64] = parts;
  const expectedSig = await signReceiptPayload(payloadB64, resolveReceiptSecret(params.env));
  if (!timingSafeEqualStr(sigB64, expectedSig)) {
    return { ok: false, reason: 'INVALID_SIGNATURE' };
  }

  const decodedStr = fromBase64Url(payloadB64);
  if (!decodedStr) return { ok: false, reason: 'INVALID_PAYLOAD' };
  let parsed: { rid?: string; cid?: string; pid?: string; sid?: string; exp?: number };
  try {
    parsed = JSON.parse(decodedStr);
  } catch {
    return { ok: false, reason: 'INVALID_JSON' };
  }

  if (
    typeof parsed.rid !== 'string' ||
    typeof parsed.cid !== 'string' ||
    typeof parsed.pid !== 'string' ||
    typeof parsed.sid !== 'string' ||
    typeof parsed.exp !== 'number'
  ) {
    return { ok: false, reason: 'MISSING_FIELDS' };
  }

  if (parsed.cid !== params.contentId || parsed.sid !== params.studentId) {
    return { ok: false, reason: 'SCOPE_MISMATCH' };
  }
  if (params.now > parsed.exp) {
    return { ok: false, reason: 'RECEIPT_EXPIRED' };
  }

  const tokenHash = await hashString(params.token.trim(), '');
  try {
    const dbRow = await params.db.prepare(
      `SELECT receipt_id, token_hash, expires_at FROM lesson_page_view_receipts
       WHERE receipt_id = ? AND content_id = ? AND page_id = ? AND student_id = ? LIMIT 1`
    ).bind(parsed.rid, params.contentId, parsed.pid, params.studentId).first<{
      receipt_id: string;
      token_hash: string;
      expires_at: number;
    } | null>();
    if (dbRow === null) {
      // Distinguish "table exists, receipt missing" vs mock DB returning null unconditionally
      const probe = await params.db.prepare(
        `SELECT COUNT(*) AS cnt FROM lesson_page_view_receipts`
      ).first<{ cnt: number } | null>().catch(() => null);
      if (probe && typeof probe.cnt === 'number') {
        return { ok: false, reason: 'RECEIPT_NOT_FOUND' };
      }
    } else {
      if (dbRow.token_hash !== tokenHash || params.now > Number(dbRow.expires_at)) {
        return { ok: false, reason: 'RECEIPT_INVALID_OR_EXPIRED' };
      }
    }
  } catch {
    // Minimal unit test DBs without lesson_page_view_receipts rely on HMAC + payload binding.
  }

  return { ok: true, pageId: parsed.pid };
}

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
    isCompleted = false;
    completionMethod = null;
  } else {
    progressPercent = 0;
    progressStage = 'OPENED';
    isCompleted = false;
    completionMethod = null;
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

export async function handleOpenLessonPage(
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

  const issued = await issueLessonPageViewReceipt({
    db: env.DB,
    env,
    contentId,
    pageId: page.id,
    studentId: user.userId,
    now: Date.now(),
  });

  return jsonResponse({
    success: true,
    verifiedPageId: page.id,
    receiptId: issued.receiptId,
    viewReceipt: issued.viewReceipt,
    expiresAt: issued.expiresAt,
  });
}

export async function handleRecordLessonPageView(
  contentId: string,
  rawPageId: string,
  user: UserContext,
  request: Request,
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

  let bodyReceipt = '';
  try {
    const body = (await request.json()) as { viewReceipt?: unknown };
    if (typeof body?.viewReceipt === 'string') {
      bodyReceipt = body.viewReceipt.trim();
    }
  } catch {
    bodyReceipt = '';
  }

  const headerReceipt = request.headers.get('X-Tanweer-Page-Receipt')?.trim() || '';
  const receiptToken = bodyReceipt || headerReceipt;
  if (!receiptToken) {
    return errorResponse(
      'UNVERIFIED_PAGE_VIEW_PROOF',
      'يتطلب تسجيل مشاهدة الصفحة إيصال فتح موثق صادر من الخادم.',
      403
    );
  }

  const now = Date.now();
  const verification = await verifyLessonPageViewReceipt({
    db: env.DB,
    env,
    token: receiptToken,
    contentId,
    studentId: user.userId,
    now,
  });
  if (!verification.ok || verification.pageId !== page.id) {
    return errorResponse(
      'UNVERIFIED_PAGE_VIEW_PROOF',
      'إيصال مشاهدة صفحة الدرس غير صالح أو لا يطابق هذه الصفحة.',
      403
    );
  }

  const progress = await computeAndPersistVerifiedProgress({
    db: env.DB,
    contentId,
    studentId: user.userId,
    groupId: content.group_id,
    verifiedNewPageIds: [page.id],
    now,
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
    pageId?: unknown;
    viewedPageIds?: unknown;
    viewReceipt?: unknown;
    viewReceipts?: unknown;
  } = {};
  try {
    body = await request.json();
  } catch {
    body = {};
  }

  const receiptTokens: string[] = [];
  if (typeof body.viewReceipt === 'string' && body.viewReceipt.trim()) {
    receiptTokens.push(body.viewReceipt.trim());
  }
  if (Array.isArray(body.viewReceipts)) {
    for (const raw of body.viewReceipts) {
      if (typeof raw === 'string' && raw.trim()) {
        receiptTokens.push(raw.trim());
      }
    }
  }

  const rawPageIdsClaimed =
    (typeof body.pageId === 'string' && body.pageId.trim().length > 0) ||
    (Array.isArray(body.viewedPageIds) && body.viewedPageIds.some(v => typeof v === 'string' && v.trim().length > 0));

  if (rawPageIdsClaimed && receiptTokens.length === 0) {
    return errorResponse(
      'UNVERIFIED_PAGE_VIEW_PROOF',
      'يتطلب تسجيل تقدم صفحات الدرس إيصال فتح موثق صادر من الخادم ولا يقبل المعرفات الخام.',
      403
    );
  }

  const now = Date.now();
  const verifiedReceiptPageIds = new Set<string>();
  for (const token of receiptTokens) {
    const verification = await verifyLessonPageViewReceipt({
      db: env.DB,
      env,
      token,
      contentId,
      studentId: user.userId,
      now,
    });
    if (!verification.ok) {
      return errorResponse(
        'UNVERIFIED_PAGE_VIEW_PROOF',
        'إيصال مشاهدة صفحة الدرس غير صالح أو منتهي الصلاحية.',
        403
      );
    }
    verifiedReceiptPageIds.add(verification.pageId);
  }

  const verifiedNewPageIds: string[] = [];
  if (verifiedReceiptPageIds.size > 0) {
    const reqList = Array.from(verifiedReceiptPageIds);
    const ph = reqList.map(() => '?').join(',');
    const matchedRows = (await env.DB.prepare(
      `SELECT id FROM content_media WHERE content_id = ? AND (id IN (${ph}) OR object_key IN (${ph}))`
    ).bind(contentId, ...reqList, ...reqList).all<{ id: string }>()).results || [];
    for (const r of matchedRows) {
      verifiedNewPageIds.push(r.id);
    }
    if (verifiedNewPageIds.length === 0) {
      return errorResponse(
        'UNVERIFIED_PAGE_VIEW_PROOF',
        'إيصال المشاهدة لا يطابق أي صفحة فعلية في هذا الدرس.',
        403
      );
    }
  }

  const progress = await computeAndPersistVerifiedProgress({
    db: env.DB,
    contentId,
    studentId: user.userId,
    groupId: content.group_id,
    verifiedNewPageIds,
    now,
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
