import { Env, UserContext } from '../env';
import { requireGroupMember } from '../middleware/permissions';
import { errorResponse, jsonResponse } from '../lib/response';
import { generateId } from '../lib/ids';
import { hashString } from '../lib/crypto';
import { isLiveActiveUser } from './homeworkAuth';
import { Role } from '../lib/roles';

export type LessonProgressStage = 'OPENED' | 'IN_PROGRESS' | 'ALL_PAGES_VIEWED' | 'COMPLETED';

const PAGE_VIEW_RECEIPT_TTL_MS = 30 * 60_000;

const LESSON_PROGRESS_PROOF_VERSION = 2;

const READING_VS_MASTERY_DISCLAIMER =
  'يمثل هذا المؤشر توثيق جلب وفتح ملفات صفحات الدرس من الخادم فقط، ولا يُعد إثباتاً للقراءة الفعلية أو الإتقان التعليمي أو تقييماً للواجبات.';

function resolveReceiptSecret(env?: Partial<Env>): string {
  const secret = env?.LESSON_PROGRESS_RECEIPT_SECRET?.trim() || '';
  if (!secret) {
    throw new Error('LESSON_PROGRESS_RECEIPT_SECRET_MISSING');
  }
  return secret;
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
  const secret = resolveReceiptSecret(params.env);
  const sigB64 = await signReceiptPayload(payloadB64, secret);
  const viewReceipt = `${payloadB64}.${sigB64}`;
  const tokenHash = await hashString(viewReceipt, '');

  const insertResult = await params.db.prepare(
    `INSERT INTO lesson_page_view_receipts (
       receipt_id, content_id, page_id, student_id, token_hash, issued_at, expires_at, consumed_at
     ) VALUES (?, ?, ?, ?, ?, ?, ?, NULL)`
  ).bind(receiptId, params.contentId, params.pageId, params.studentId, tokenHash, now, expiresAt).run();

  if (insertResult.meta && typeof insertResult.meta.changes === 'number' && insertResult.meta.changes !== 1) {
    throw new Error('LESSON_PAGE_VIEW_RECEIPT_PERSIST_FAILED');
  }

  return { receiptId, viewReceipt, expiresAt };
}

function extractInternalMediaIdFromUrl(value: string): string | null {
  try {
    const parsed = new URL(value, 'https://tanweer.invalid');
    const match = parsed.pathname.match(/^\/api\/v1\/media\/([A-Za-z0-9_-]+)(?:\.[A-Za-z0-9]+)?\/?$/);
    return match ? match[1] : null;
  } catch {
    return null;
  }
}

/**
 * Issues a single-use page-view receipt ONLY after media authorization and blob
 * lookup have succeeded in handleGetMedia for an active student viewing a non-archived lesson.
 */
export async function issueMediaPageReceiptIfApplicable(params: {
  db: D1Database;
  env: Env;
  userId: string;
  mediaId: string;
  requestedContentId?: string | null;
  now?: number;
}): Promise<{ receiptId: string; viewReceipt: string; expiresAt: number; contentId: string; pageId: string } | null> {
  const liveUser = await isLiveActiveUser(params.userId, params.db);
  if (!liveUser.ok || liveUser.role !== Role.STUDENT) {
    return null;
  }

  const candidateRows = (await params.db.prepare(
    `SELECT cm.id AS page_id, cm.content_id, cm.object_key, cm.url, c.group_id, c.status
     FROM content_media cm
     JOIN contents c ON c.id = cm.content_id
     WHERE cm.id = ? OR cm.object_key = ? OR cm.url LIKE ?`
  ).bind(params.mediaId, params.mediaId, `%${params.mediaId}%`).all<{
    page_id: string;
    content_id: string;
    object_key: string | null;
    url: string | null;
    group_id: string;
    status: string | null;
  }>()).results || [];

  const reqContentId = params.requestedContentId?.trim() || '';
  const exactMatches = candidateRows.filter(row => {
    if (String(row.status || 'PUBLISHED').toUpperCase() === 'ARCHIVED') return false;
    if (reqContentId && row.content_id !== reqContentId) return false;
    return (
      row.page_id === params.mediaId ||
      row.object_key === params.mediaId ||
      (!!row.url && extractInternalMediaIdFromUrl(row.url) === params.mediaId)
    );
  });

  if (exactMatches.length === 0) {
    return null;
  }

  let matched: (typeof exactMatches)[number] | null = null;
  for (const candidate of exactMatches) {
    const member = await params.db.prepare(
      `SELECT 1 FROM group_members WHERE group_id = ? AND user_id = ? AND status = 'ACTIVE' LIMIT 1`
    ).bind(candidate.group_id, params.userId).first();
    if (member) {
      matched = candidate;
      break;
    }
  }
  if (!matched) {
    return null;
  }

  const issued = await issueLessonPageViewReceipt({
    db: params.db,
    env: params.env,
    contentId: matched.content_id,
    pageId: matched.page_id,
    studentId: params.userId,
    now: params.now ?? Date.now(),
  });

  return {
    ...issued,
    contentId: matched.content_id,
    pageId: matched.page_id,
  };
}

async function verifyLessonPageViewReceipt(params: {
  db: D1Database;
  env?: Partial<Env>;
  token: string;
  contentId: string;
  studentId: string;
  expectedPageId?: string;
  now: number;
}): Promise<{ ok: true; pageId: string; receiptId: string } | { ok: false; reason: string }> {
  const parts = params.token.trim().split('.');
  if (parts.length !== 2 || !parts[0] || !parts[1]) {
    return { ok: false, reason: 'MALFORMED_RECEIPT' };
  }
  const [payloadB64, sigB64] = parts;
  const secret = resolveReceiptSecret(params.env);
  const expectedSig = await signReceiptPayload(payloadB64, secret);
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
  if (params.expectedPageId && parsed.pid !== params.expectedPageId) {
    return { ok: false, reason: 'PAGE_MISMATCH' };
  }
  if (params.now > parsed.exp) {
    return { ok: false, reason: 'RECEIPT_EXPIRED' };
  }

  const tokenHash = await hashString(params.token.trim(), '');
  const dbRow = await params.db.prepare(
    `SELECT receipt_id, token_hash, expires_at, consumed_at
     FROM lesson_page_view_receipts
     WHERE receipt_id = ? AND content_id = ? AND page_id = ? AND student_id = ?
     LIMIT 1`
  ).bind(parsed.rid, params.contentId, parsed.pid, params.studentId).first<{
    receipt_id: string;
    token_hash: string;
    expires_at: number;
    consumed_at?: number | null;
  } | null>();

  if (!dbRow) {
    return { ok: false, reason: 'RECEIPT_NOT_FOUND' };
  }
  if (dbRow.token_hash !== tokenHash || params.now > Number(dbRow.expires_at)) {
    return { ok: false, reason: 'RECEIPT_INVALID_OR_EXPIRED' };
  }
  if (dbRow.consumed_at != null) {
    return { ok: false, reason: 'RECEIPT_ALREADY_CONSUMED' };
  }

  const consumeRes = await params.db.prepare(
    `UPDATE lesson_page_view_receipts
     SET consumed_at = ?
     WHERE receipt_id = ? AND content_id = ? AND page_id = ? AND student_id = ? AND consumed_at IS NULL`
  ).bind(params.now, parsed.rid, params.contentId, parsed.pid, params.studentId).run();

  if (consumeRes.meta && typeof consumeRes.meta.changes === 'number' && consumeRes.meta.changes !== 1) {
    return { ok: false, reason: 'RECEIPT_ALREADY_CONSUMED' };
  }

  return { ok: true, pageId: parsed.pid, receiptId: parsed.rid };
}

async function computeAndPersistVerifiedProgress(params: {
  db: D1Database;
  contentId: string;
  studentId: string;
  groupId: string;
  verifiedNewPages: Array<{ pageId: string; receiptId: string }>;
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
  const { db, contentId, studentId, groupId, verifiedNewPages, now } = params;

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

  for (const page of verifiedNewPages) {
    await db.prepare(
      `INSERT INTO student_content_page_views (
         content_id, student_id, page_id, group_id, first_viewed_at, last_viewed_at, view_count, receipt_id, proof_version
       ) VALUES (?, ?, ?, ?, ?, ?, 1, ?, ?)
       ON CONFLICT(content_id, student_id, page_id) DO UPDATE SET
         last_viewed_at = excluded.last_viewed_at,
         view_count = student_content_page_views.view_count + 1,
         receipt_id = excluded.receipt_id,
         proof_version = excluded.proof_version`
    ).bind(contentId, studentId, page.pageId, groupId, now, now, page.receiptId, LESSON_PROGRESS_PROOF_VERSION).run();
  }

  const totalRow = await db.prepare(
    `SELECT COUNT(*) AS cnt FROM content_media WHERE content_id = ?`
  ).bind(contentId).first<{ cnt: number }>();
  const totalPages = Math.max(0, Number(totalRow?.cnt ?? 0));

  const viewedRows = (await db.prepare(
    `SELECT DISTINCT spv.page_id
     FROM student_content_page_views spv
     JOIN content_media cm ON cm.content_id = spv.content_id AND cm.id = spv.page_id
     WHERE spv.content_id = ?
       AND spv.student_id = ?
       AND COALESCE(spv.proof_version, 0) >= ?
       AND spv.receipt_id IS NOT NULL`
  ).bind(contentId, studentId, LESSON_PROGRESS_PROOF_VERSION).all<{ page_id: string }>()).results || [];

  const verifiedPageIds = viewedRows.map(r => r.page_id);
  const viewedPages = verifiedPageIds.length;
  const lastVerifiedPageId =
    verifiedNewPages[verifiedNewPages.length - 1]?.pageId ??
    (verifiedPageIds.length > 0 ? existing?.last_verified_page_id ?? verifiedPageIds[verifiedPageIds.length - 1] : null);

  let progressPercent = 0;
  let progressStage: LessonProgressStage = 'OPENED';
  let isCompleted = false;
  let completionMethod: string | null = null;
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
    completionMethod = 'CONTENT_MEDIA_FETCHED';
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
       completed_at = CASE WHEN excluded.is_completed = 1 THEN COALESCE(student_content_progress.completed_at, excluded.completed_at) ELSE NULL END,
       completion_method = excluded.completion_method,
       progress_stage = excluded.progress_stage,
       completion_policy = excluded.completion_policy,
       last_verified_page_id = excluded.last_verified_page_id,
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

  return errorResponse(
    'MEDIA_FETCH_REQUIRED',
    'لم يعد مسار فتح الصفحة يُصدر إيصالاً؛ يجب جلب ملف الوسائط الفعلي للصفحة من الخادم (/api/v1/media/...) للحصول على إيصال موثق.',
    403
  );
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
      'يتطلب تسجيل مشاهدة الصفحة إيصال جلب وسائط موثق صادر من الخادم.',
      403
    );
  }

  const now = Date.now();
  let verification: { ok: true; pageId: string; receiptId: string } | { ok: false; reason: string };
  try {
    verification = await verifyLessonPageViewReceipt({
      db: env.DB,
      env,
      token: receiptToken,
      contentId,
      studentId: user.userId,
      expectedPageId: page.id,
      now,
    });
  } catch (err) {
    const msg = err instanceof Error ? err.message : '';
    if (msg === 'LESSON_PROGRESS_RECEIPT_SECRET_MISSING') {
      return errorResponse(
        'LESSON_PROGRESS_CONFIG_ERROR',
        'خدمة توثيق صفحات الدروس غير مهيأة حالياً لعدم توفر سر التحقق على الخادم.',
        503
      );
    }
    console.error('Lesson page receipt D1 verification failure:', err);
    return errorResponse(
      'LESSON_PROGRESS_VERIFICATION_UNAVAILABLE',
      'تعذر التحقق من إيصال صفحة الدرس في قاعدة البيانات حالياً. حاول مجدداً.',
      503
    );
  }
  if (!verification.ok || verification.pageId !== page.id) {
    return errorResponse(
      'UNVERIFIED_PAGE_VIEW_PROOF',
      'إيصال مشاهدة صفحة الدرس غير صالح أو مستهلك أو لا يطابق هذه الصفحة.',
      403
    );
  }

  const progress = await computeAndPersistVerifiedProgress({
    db: env.DB,
    contentId,
    studentId: user.userId,
    groupId: content.group_id,
    verifiedNewPages: [{ pageId: page.id, receiptId: verification.receiptId }],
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
      'يتطلب تسجيل تقدم صفحات الدرس إيصال جلب وسائط موثق صادر من الخادم ولا يقبل المعرفات الخام.',
      403
    );
  }

  const now = Date.now();
  const verifiedByPageId = new Map<string, string>();
  for (const token of receiptTokens) {
    let verification: { ok: true; pageId: string; receiptId: string } | { ok: false; reason: string };
    try {
      verification = await verifyLessonPageViewReceipt({
        db: env.DB,
        env,
        token,
        contentId,
        studentId: user.userId,
        now,
      });
    } catch (err) {
      const msg = err instanceof Error ? err.message : '';
      if (msg === 'LESSON_PROGRESS_RECEIPT_SECRET_MISSING') {
        return errorResponse(
          'LESSON_PROGRESS_CONFIG_ERROR',
          'خدمة توثيق صفحات الدروس غير مهيأة حالياً لعدم توفر سر التحقق على الخادم.',
          503
        );
      }
      console.error('Lesson progress receipt D1 verification failure:', err);
      return errorResponse(
        'LESSON_PROGRESS_VERIFICATION_UNAVAILABLE',
        'تعذر التحقق من إيصالات صفحة الدرس في قاعدة البيانات حالياً. حاول مجدداً.',
        503
      );
    }
    if (!verification.ok) {
      return errorResponse(
        'UNVERIFIED_PAGE_VIEW_PROOF',
        'إيصال مشاهدة صفحة الدرس غير صالح أو مستهلك أو منتهي الصلاحية.',
        403
      );
    }
    verifiedByPageId.set(verification.pageId, verification.receiptId);
  }

  const verifiedNewPages: Array<{ pageId: string; receiptId: string }> = [];
  if (verifiedByPageId.size > 0) {
    const reqList = Array.from(verifiedByPageId.keys());
    const ph = reqList.map(() => '?').join(',');
    const matchedRows = (await env.DB.prepare(
      `SELECT id FROM content_media WHERE content_id = ? AND (id IN (${ph}) OR object_key IN (${ph}))`
    ).bind(contentId, ...reqList, ...reqList).all<{ id: string }>()).results || [];
    for (const r of matchedRows) {
      const rid = verifiedByPageId.get(r.id);
      if (rid) verifiedNewPages.push({ pageId: r.id, receiptId: rid });
    }
    if (verifiedNewPages.length === 0) {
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
    verifiedNewPages,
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
    `SELECT spv.content_id, spv.page_id
     FROM student_content_page_views spv
     JOIN content_media cm ON cm.content_id = spv.content_id AND cm.id = spv.page_id
     WHERE spv.group_id = ? AND spv.student_id = ?
       AND COALESCE(spv.proof_version, 0) >= ?
       AND spv.receipt_id IS NOT NULL`
  ).bind(groupId, user.userId, LESSON_PROGRESS_PROOF_VERSION).all<{ content_id: string; page_id: string }>()).results || [];

  const pageIdsByContent = new Map<string, string[]>();
  for (const pv of pageViewRows) {
    const arr = pageIdsByContent.get(pv.content_id) || [];
    if (!arr.includes(pv.page_id)) arr.push(pv.page_id);
    pageIdsByContent.set(pv.content_id, arr);
  }

  return jsonResponse({
    success: true,
    disclaimer: READING_VS_MASTERY_DISCLAIMER,
    items: (rows.results || []).map(row => {
      const verifiedPageIds = pageIdsByContent.get(row.content_id) || [];
      const totalPages = Math.max(0, Number(row.total_pages_count || 0));
      const verifiedCount = verifiedPageIds.length;
      const isReadingOnly = totalPages === 0 || row.completion_policy === 'READING_ONLY_NO_PAGES';
      const hasLegacyMismatch = !isReadingOnly && verifiedCount === 0 && (row.is_completed === 1 || Number(row.viewed_pages_count || 0) > 0);
      const effectiveCompleted = !isReadingOnly && totalPages > 0 && verifiedCount >= totalPages && row.is_completed === 1;
      const effectiveProgressPercent = isReadingOnly
        ? 0
        : effectiveCompleted
          ? 100
          : verifiedCount > 0 && totalPages > 0
            ? Math.max(1, Math.min(99, Math.round((verifiedCount / totalPages) * 100)))
            : 0;
      const effectiveStage = isReadingOnly
        ? 'OPENED'
        : effectiveCompleted
          ? 'COMPLETED'
          : verifiedCount > 0
            ? 'IN_PROGRESS'
            : hasLegacyMismatch || row.completion_policy === 'LEGACY_UNVERIFIED_PAGES'
              ? 'LEGACY_UNVERIFIED'
              : (row.progress_stage || 'OPENED');

      return {
        contentId: row.content_id,
        groupId: row.group_id,
        firstViewedAt: row.first_viewed_at,
        lastViewedAt: row.last_viewed_at,
        progressPercent: effectiveProgressPercent,
        viewedPagesCount: isReadingOnly ? 0 : verifiedCount,
        totalPagesCount: totalPages,
        isCompleted: effectiveCompleted,
        completedAt: effectiveCompleted ? (row.completed_at ?? null) : null,
        completionMethod: effectiveCompleted ? (row.completion_method ?? 'CONTENT_MEDIA_FETCHED') : null,
        progressStage: effectiveStage,
        completionPolicy: isReadingOnly
          ? 'READING_ONLY_NO_PAGES'
          : (hasLegacyMismatch || row.completion_policy === 'LEGACY_UNVERIFIED_PAGES')
            ? 'LEGACY_UNVERIFIED_PAGES'
            : 'SERVER_VERIFIED_PAGES',
        lastVerifiedPageId: verifiedCount > 0 ? (row.last_verified_page_id ?? verifiedPageIds[verifiedPageIds.length - 1] ?? null) : null,
        verifiedPageIds,
      };
    }),
  });
}
