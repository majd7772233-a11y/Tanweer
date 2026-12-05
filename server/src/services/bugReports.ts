import { Env, UserContext } from '../env';
import { generateId } from '../lib/ids';
import { errorResponse, jsonResponse } from '../lib/response';

const BUG_CATEGORIES = new Set(['CRASH', 'UI', 'PERFORMANCE', 'DATA_SYNC', 'LOGIN', 'OTHER']);
const BUG_STATUSES = new Set(['NEW', 'TRIAGED', 'INVESTIGATING', 'NEEDS_INFO', 'FIXED', 'VERIFIED', 'CLOSED', 'DUPLICATE']);
const BUG_SEVERITIES = new Set(['LOW', 'NORMAL', 'HIGH', 'CRITICAL']);
const MAX_REPORTS_PER_HOUR = 5;

type SafeMetadata = {
  appVersion?: string;
  buildNumber?: string;
  manufacturer?: string;
  model?: string;
  androidVersion?: string;
  locale?: string;
  screenName?: string;
  occurredAt?: number;
};

function validText(value: unknown, min: number, max: number): value is string {
  return typeof value === 'string' && value.trim().length >= min && value.trim().length <= max;
}

function sanitizeMetadata(value: unknown): SafeMetadata | null {
  if (value === undefined || value === null) return {};
  if (typeof value !== 'object' || Array.isArray(value)) return null;
  const input = value as Record<string, unknown>;
  const allowed = new Set([
    'appVersion', 'buildNumber', 'manufacturer', 'model',
    'androidVersion', 'locale', 'screenName', 'occurredAt',
  ]);
  if (Object.keys(input).some(key => !allowed.has(key))) return null;

  const limits: Record<string, number> = {
    appVersion: 40,
    buildNumber: 30,
    manufacturer: 50,
    model: 80,
    androidVersion: 30,
    locale: 20,
    screenName: 80,
  };
  const output: SafeMetadata = {};
  for (const [key, limit] of Object.entries(limits)) {
    const raw = input[key];
    if (raw === undefined || raw === null || raw === '') continue;
    if (!validText(raw, 1, limit)) return null;
    (output as Record<string, unknown>)[key] = raw.trim();
  }
  if (input.occurredAt !== undefined && input.occurredAt !== null) {
    if (typeof input.occurredAt !== 'number' || !Number.isFinite(input.occurredAt) ||
        input.occurredAt < 0 || input.occurredAt > Date.now() + 86_400_000) return null;
    output.occurredAt = Math.trunc(input.occurredAt);
  }
  return output;
}

function mapBugReport(row: any, attachments: any[] = [], includeOwnerFields = false) {
  return {
    id: row.id,
    category: row.category,
    title: row.title,
    description: row.description,
    reproductionSteps: row.reproduction_steps,
    metadata: parseMetadata(row.safe_metadata_json),
    status: row.status,
    severity: includeOwnerFields ? row.severity : undefined,
    ownerNotes: includeOwnerFields ? row.owner_notes : undefined,
    assignedTo: includeOwnerFields ? row.assigned_to : undefined,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
    resolvedAt: row.resolved_at,
    reporter: includeOwnerFields ? {
      id: row.reporter_id,
      fullName: row.reporter_name || '',
      phoneNumber: row.reporter_phone || '',
      role: row.reporter_role || '',
      gradeId: row.grade_id ?? null,
      sectionId: row.section_id || '',
    } : undefined,
    attachments: attachments.map(item => ({
      id: item.id,
      mediaId: item.media_id,
      mimeType: item.mime_type || 'image/jpeg',
      fileSize: item.file_size || 0,
      url: includeOwnerFields
        ? '/api/dashboard/media/' + item.media_id
        : '/api/v1/media/' + item.media_id,
    })),
  };
}

function parseMetadata(value: string): SafeMetadata {
  try {
    const parsed = JSON.parse(value);
    return parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed as SafeMetadata : {};
  } catch {
    return {};
  }
}

async function getAttachments(env: Env, reportId: string): Promise<any[]> {
  const result = await env.DB.prepare(
    'SELECT a.id, a.media_id, m.mime_type, m.file_size FROM bug_report_attachments a JOIN media_blobs m ON m.id = a.media_id WHERE a.report_id = ? ORDER BY a.created_at'
  ).bind(reportId).all();
  return result.results || [];
}

export async function handleCreateBugReport(
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  let body: {
    clientRequestId?: unknown;
    category?: unknown;
    title?: unknown;
    description?: unknown;
    reproductionSteps?: unknown;
    metadata?: unknown;
    mediaId?: unknown;
  };
  try {
    body = await request.json() as typeof body;
  } catch {
    return errorResponse('INVALID_REQUEST_BODY', 'بيانات البلاغ غير صالحة.');
  }

  if (!validText(body.clientRequestId, 8, 120)) {
    return errorResponse('INVALID_CLIENT_REQUEST_ID', 'معرّف إرسال البلاغ غير صالح.', 422);
  }
  const clientRequestId = body.clientRequestId.trim();

  // Idempotency lookup must happen before rate limiting so a retry never creates duplicates.
  const existing = await env.DB.prepare(
    'SELECT id, status, created_at FROM bug_reports WHERE reporter_id = ? AND client_request_id = ? LIMIT 1'
  ).bind(user.userId, clientRequestId).first<{ id: string; status: string; created_at: number }>();
  if (existing) {
    return jsonResponse({
      success: true,
      duplicate: true,
      report: { id: existing.id, status: existing.status, createdAt: existing.created_at },
      message: 'سبق استقبال هذا البلاغ؛ لم يتم إنشاء نسخة مكررة.',
    });
  }

  const category = typeof body.category === 'string' ? body.category.toUpperCase() : '';
  if (!BUG_CATEGORIES.has(category)) {
    return errorResponse('INVALID_BUG_CATEGORY', 'نوع البلاغ غير مدعوم.', 422);
  }
  if (!validText(body.title, 5, 120)) {
    return errorResponse('INVALID_BUG_TITLE', 'عنوان البلاغ يجب أن يكون بين 5 و120 حرفاً.', 422);
  }
  if (!validText(body.description, 15, 4000)) {
    return errorResponse('INVALID_BUG_DESCRIPTION', 'وصف البلاغ يجب أن يكون بين 15 و4000 حرف.', 422);
  }
  if (body.reproductionSteps !== undefined && body.reproductionSteps !== null &&
      !validText(body.reproductionSteps, 1, 2000)) {
    return errorResponse('INVALID_REPRODUCTION_STEPS', 'خطوات إعادة المشكلة طويلة أو غير صالحة.', 422);
  }
  const metadata = sanitizeMetadata(body.metadata);
  if (!metadata) {
    return errorResponse('INVALID_BUG_METADATA', 'بيانات الجهاز المرفقة غير صالحة أو تتضمن حقولاً غير مسموح بها.', 422);
  }

  let media: { id: string; uploaded_by: string | null; mime_type: string; file_size: number } | null = null;
  if (body.mediaId !== undefined && body.mediaId !== null && body.mediaId !== '') {
    if (!validText(body.mediaId, 6, 160) || !/^[A-Za-z0-9_-]+$/.test(body.mediaId)) {
      return errorResponse('INVALID_BUG_ATTACHMENT', 'معرّف صورة البلاغ غير صالح.', 422);
    }
    media = await env.DB.prepare(
      'SELECT id, uploaded_by, mime_type, file_size FROM media_blobs WHERE id = ? LIMIT 1'
    ).bind(body.mediaId).first<{ id: string; uploaded_by: string | null; mime_type: string; file_size: number }>();
    if (!media) return errorResponse('BUG_ATTACHMENT_NOT_FOUND', 'صورة البلاغ غير موجودة.', 404);
    if (media.uploaded_by !== user.userId) {
      return errorResponse('BUG_ATTACHMENT_NOT_OWNED', 'لا يمكنك إرفاق صورة لم ترفعها أنت.', 403);
    }
    if (!media.mime_type.startsWith('image/') || media.file_size > 1_800_000) {
      return errorResponse('BUG_ATTACHMENT_NOT_ALLOWED', 'المرفق يجب أن يكون صورة مدعومة لا تتجاوز 1.8 ميجابايت.', 422);
    }
  }

  const now = Date.now();
  const rateRow = await env.DB.prepare(
    'SELECT COUNT(*) AS total FROM bug_reports WHERE reporter_id = ? AND created_at >= ?'
  ).bind(user.userId, now - 60 * 60 * 1000).first<{ total: number }>();
  if ((rateRow?.total || 0) >= MAX_REPORTS_PER_HOUR) {
    return errorResponse('BUG_REPORT_RATE_LIMITED', 'وصلت إلى الحد المؤقت لإرسال البلاغات. حاول لاحقاً.', 429);
  }

  const reportId = generateId('bug');
  const statements: D1PreparedStatement[] = [
    env.DB.prepare(
      "INSERT INTO bug_reports (id, reporter_id, client_request_id, category, title, description, reproduction_steps, safe_metadata_json, status, severity, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'NEW', 'NORMAL', ?, ?)"
    ).bind(
      reportId, user.userId, clientRequestId, category,
      body.title.trim(), body.description.trim(),
      typeof body.reproductionSteps === 'string' ? body.reproductionSteps.trim() : null,
      JSON.stringify(metadata), now, now
    ),
  ];
  if (media) {
    statements.push(env.DB.prepare(
      'INSERT INTO bug_report_attachments (id, report_id, media_id, uploaded_by, created_at) VALUES (?, ?, ?, ?, ?)'
    ).bind(generateId('bga'), reportId, media.id, user.userId, now));
  }

  try {
    const results = await env.DB.batch(statements);
    if (results[0]?.meta?.changes !== 1) {
      return errorResponse('BUG_REPORT_NOT_SAVED', 'لم يؤكد الخادم حفظ البلاغ.', 503);
    }
  } catch (error) {
    // The unique key may win a race between concurrent retries from the same reporter.
    const raced = await env.DB.prepare(
      'SELECT id, status, created_at FROM bug_reports WHERE reporter_id = ? AND client_request_id = ? LIMIT 1'
    ).bind(user.userId, clientRequestId).first<{ id: string; status: string; created_at: number }>();
    if (raced) {
      return jsonResponse({
        success: true,
        duplicate: true,
        report: { id: raced.id, status: raced.status, createdAt: raced.created_at },
      });
    }
    console.error('Failed to create bug report:', error);
    return errorResponse('BUG_REPORT_NOT_SAVED', 'تعذر حفظ البلاغ حالياً. أعد المحاولة.', 503);
  }

  return jsonResponse({
    success: true,
    duplicate: false,
    report: {
      id: reportId,
      category,
      title: body.title.trim(),
      status: 'NEW',
      createdAt: now,
      attachments: media ? [{ mediaId: media.id }] : [],
    },
    message: 'تم استلام بلاغك بنجاح.',
  }, 201);
}

export async function handleGetMyBugReports(
  user: UserContext,
  env: Env
): Promise<Response> {
  try {
    const rows = await env.DB.prepare(
      'SELECT * FROM bug_reports WHERE reporter_id = ? ORDER BY created_at DESC LIMIT 100'
    ).bind(user.userId).all<any>();
    const assignees = await env.DB.prepare(
      "SELECT id, full_name, UPPER(role) AS role FROM users WHERE UPPER(role) IN ('ADMIN', 'ADMINISTRATOR', 'TEACHER', 'VERIFIED_TEACHER') AND COALESCE(status, 'ACTIVE') = 'ACTIVE' ORDER BY full_name COLLATE NOCASE, id"
    ).all<{ id: string; full_name: string; role: string }>();
    const reports = await Promise.all((rows.results || []).map(async row => {
      const attachments = await getAttachments(env, row.id);
      return mapBugReport(row, attachments, false);
    }));
    return jsonResponse({ success: true, reports });
  } catch (error) {
    console.error('Failed to load personal bug reports:', error);
    return errorResponse('BUG_REPORTS_UNAVAILABLE', 'تعذر تحميل بلاغاتك حالياً.', 503);
  }
}



const OWNER_BUG_STATUSES = new Set([
  'NEW', 'TRIAGED', 'INVESTIGATING', 'NEEDS_INFO', 'FIXED', 'VERIFIED', 'CLOSED', 'DUPLICATE',
]);
const OWNER_BUG_SEVERITIES = new Set(['LOW', 'NORMAL', 'HIGH', 'CRITICAL']);

export async function handleGetOwnerBugReports(
  request: Request,
  env: Env
): Promise<Response> {
  const url = new URL(request.url);
  const status = (url.searchParams.get('status') || 'ALL').toUpperCase();
  const query = (url.searchParams.get('q') || '').trim().slice(0, 120);
  const parsedLimit = Number.parseInt(url.searchParams.get('limit') || '50', 10);
  const parsedOffset = Number.parseInt(url.searchParams.get('offset') || '0', 10);
  const limit = Number.isFinite(parsedLimit) ? Math.max(1, Math.min(parsedLimit, 100)) : 50;
  const offset = Number.isFinite(parsedOffset) ? Math.max(0, parsedOffset) : 0;

  if (status !== 'ALL' && !OWNER_BUG_STATUSES.has(status)) {
    return errorResponse('INVALID_BUG_REPORT_FILTER', 'مرشح حالة البلاغ غير صالح.', 422);
  }
  let where = ' WHERE 1 = 1';
  const params: unknown[] = [];
  if (status !== 'ALL') {
    where += ' AND br.status = ?';
    params.push(status);
  }
  if (query) {
    const term = '%' + query + '%';
    where += ' AND (br.id = ? OR br.title LIKE ? OR br.description LIKE ? OR u.full_name LIKE ? OR u.phone_number LIKE ?)';
    params.push(query, term, term, term, term);
  }

  try {
    const count = await env.DB.prepare(
      'SELECT COUNT(*) AS total FROM bug_reports br JOIN users u ON u.id = br.reporter_id' + where
    ).bind(...params).first<{ total: number }>();
    const rows = await env.DB.prepare(
      'SELECT br.*, u.full_name AS reporter_name, u.phone_number AS reporter_phone, u.role AS reporter_role, u.grade_id, u.section_id, a.full_name AS assignee_name FROM bug_reports br JOIN users u ON u.id = br.reporter_id LEFT JOIN users a ON a.id = br.assigned_to' +
      where +
      ' ORDER BY CASE br.severity WHEN "CRITICAL" THEN 0 WHEN "HIGH" THEN 1 WHEN "NORMAL" THEN 2 ELSE 3 END, br.created_at DESC LIMIT ? OFFSET ?'
    ).bind(...params, limit, offset).all<any>();

    const assignees = await env.DB.prepare(
      "SELECT id, full_name, UPPER(role) AS role FROM users WHERE UPPER(role) IN ('ADMIN', 'ADMINISTRATOR', 'TEACHER', 'VERIFIED_TEACHER') AND COALESCE(status, 'ACTIVE') = 'ACTIVE' ORDER BY full_name COLLATE NOCASE, id"
    ).all<{ id: string; full_name: string; role: string }>();
    const reports = await Promise.all((rows.results || []).map(async row => {
      const attachments = await getAttachments(env, row.id);
      return {
        ...mapBugReport(row, attachments, true),
        assignedToName: row.assignee_name || '',
      };
    }));
    return jsonResponse({
      success: true,
      reports,
      assignees: (assignees.results || []).map(person => ({ id: person.id, fullName: person.full_name, role: person.role })),
      totalCount: count?.total || 0,
      limit,
      offset,
    });
  } catch (error) {
    console.error('Failed to load owner bug reports:', error);
    return errorResponse('BUG_REPORTS_UNAVAILABLE', 'تعذر تحميل بلاغات الأعطال.', 503);
  }
}

export async function handleUpdateOwnerBugReport(
  reportId: string,
  ownerId: string,
  request: Request,
  env: Env
): Promise<Response> {
  let body: {
    status?: unknown;
    severity?: unknown;
    ownerNotes?: unknown;
    assignedTo?: unknown;
  };
  try {
    body = await request.json() as typeof body;
  } catch {
    return errorResponse('INVALID_REQUEST_BODY', 'بيانات تحديث البلاغ غير صالحة.');
  }

  const current = await env.DB.prepare(
    'SELECT id, reporter_id, status, severity, owner_notes, assigned_to, updated_at FROM bug_reports WHERE id = ? LIMIT 1'
  ).bind(reportId).first<any>();
  if (!current) return errorResponse('BUG_REPORT_NOT_FOUND', 'بلاغ العطل غير موجود.', 404);

  const nextStatus = body.status === undefined ? current.status :
    (typeof body.status === 'string' ? body.status.toUpperCase() : '');
  const nextSeverity = body.severity === undefined ? current.severity :
    (typeof body.severity === 'string' ? body.severity.toUpperCase() : '');
  if (!OWNER_BUG_STATUSES.has(nextStatus)) {
    return errorResponse('INVALID_BUG_REPORT_STATUS', 'حالة البلاغ غير مدعومة.', 422);
  }
  if (!OWNER_BUG_SEVERITIES.has(nextSeverity)) {
    return errorResponse('INVALID_BUG_REPORT_SEVERITY', 'درجة الخطورة غير مدعومة.', 422);
  }
  if (body.ownerNotes !== undefined && body.ownerNotes !== null &&
      (typeof body.ownerNotes !== 'string' || body.ownerNotes.length > 2500)) {
    return errorResponse('INVALID_OWNER_NOTES', 'الملاحظات الداخلية تتجاوز الحد المسموح.', 422);
  }
  const nextNotes = body.ownerNotes === undefined
    ? (current.owner_notes || '')
    : (typeof body.ownerNotes === 'string' ? body.ownerNotes.trim() : '');

  let nextAssignee: string | null = current.assigned_to || null;
  if (body.assignedTo !== undefined) {
    if (body.assignedTo === null || body.assignedTo === '') {
      nextAssignee = null;
    } else if (typeof body.assignedTo === 'string' && body.assignedTo.length <= 160) {
      const assignee = await env.DB.prepare(
        "SELECT id FROM users WHERE id = ? AND UPPER(role) IN ('ADMIN', 'ADMINISTRATOR', 'TEACHER', 'VERIFIED_TEACHER') AND COALESCE(status, 'ACTIVE') = 'ACTIVE' LIMIT 1"
      ).bind(body.assignedTo).first<{ id: string }>();
      if (!assignee) return errorResponse('INVALID_BUG_REPORT_ASSIGNEE', 'المستخدم المحدد غير نشط أو لا يمكن تكليفه بمتابعة البلاغ.', 422);
      nextAssignee = assignee.id;
    } else {
      return errorResponse('INVALID_BUG_REPORT_ASSIGNEE', 'معرّف مسؤول المتابعة غير صالح.', 422);
    }
  }

  const now = Date.now();
  const resolved = ['FIXED', 'VERIFIED', 'CLOSED', 'DUPLICATE'].includes(nextStatus);
  const statusMessages: Record<string, string> = {
    NEW: 'تم استلام بلاغك.',
    TRIAGED: 'تمت مراجعة بلاغك الأولية.',
    INVESTIGATING: 'يجري التحقيق في البلاغ.',
    NEEDS_INFO: 'نحتاج إلى معلومات إضافية حول البلاغ.',
    FIXED: 'تم تسجيل إصلاح للمشكلة.',
    VERIFIED: 'تم التحقق من إصلاح المشكلة.',
    CLOSED: 'أُغلق البلاغ.',
    DUPLICATE: 'تم ربط البلاغ بتقرير آخر مكرر.',
  };

  const statements: D1PreparedStatement[] = [
    env.DB.prepare(
      'UPDATE bug_reports SET status = ?, severity = ?, owner_notes = ?, assigned_to = ?, updated_at = ?, resolved_at = ? WHERE id = ? AND updated_at = ?'
    ).bind(nextStatus, nextSeverity, nextNotes || null, nextAssignee, now, resolved ? now : null, reportId, current.updated_at),
    env.DB.prepare(
      "INSERT INTO role_audit_log (id, action, actor_id, actor_role, target_user_id, details, created_at) SELECT ?, 'UPDATE_BUG_REPORT', ?, 'SYSTEM_OWNER', ?, ?, ? WHERE changes() = 1"
    ).bind(generateId('audit'), ownerId, current.reporter_id, JSON.stringify({
      reportId,
      previousStatus: current.status,
      status: nextStatus,
      severity: nextSeverity,
      assignedTo: nextAssignee,
    }), now),
  ];

  if (nextStatus !== current.status) {
    statements.push(env.DB.prepare(
      "INSERT INTO user_notifications (id, user_id, type, title, body, related_id, created_at) SELECT ?, ?, 'BUG_REPORT_UPDATE', 'تحديث على بلاغ العطل', ?, ?, ? WHERE EXISTS (SELECT 1 FROM bug_reports WHERE id = ? AND updated_at = ?)"
    ).bind(generateId('ntf'), current.reporter_id, statusMessages[nextStatus], reportId, now, reportId, now));
  }

  try {
    const result = await env.DB.batch(statements);
    if (result[0]?.meta?.changes !== 1) {
      return errorResponse('BUG_REPORT_CHANGED', 'تغير البلاغ أثناء التحديث؛ أعد تحميل القائمة ثم حاول مجدداً.', 409);
    }
  } catch (error) {
    console.error('Failed to update owner bug report:', error);
    return errorResponse('BUG_REPORT_UPDATE_FAILED', 'تعذر تحديث البلاغ حالياً.', 503);
  }

  return jsonResponse({
    success: true,
    report: {
      id: reportId,
      status: nextStatus,
      severity: nextSeverity,
      assignedTo: nextAssignee,
      updatedAt: now,
    },
    message: 'تم تحديث البلاغ.',
  });
}
