/**
 * Tanweer Control Center (Owner Dashboard & Management Core)
 * Unified Administrative Engine & Cloudflare Worker Dashboard
 * URL: /dashboard (relative to the current Worker origin)
 */

import { Env } from '../env';
import { errorResponse, jsonResponse } from '../lib/response';
import { getCurrentAcademicYearId } from '../lib/school';
import { Role, normalizeRole, ROLE_METADATA } from '../lib/roles';
import { generateId } from '../lib/ids';
import { hashString, hashPassword, generateRandomToken, generateRecoveryCode, encryptSensitivePayload } from '../lib/crypto';
import { buildRecoveryCodeRotationStatements } from './notifications';
import { isValidIsoDate } from '../lib/validation';
import { applyDecisionExecution } from './governance';
import { cleanupOrphanMedia } from './media';

const OWNER_COOKIE_NAME = 'tanweer_owner_token';

/**
 * Ensures the owner_sessions table exists in D1.
 */
async function ensureOwnerSessionsTable(db: D1Database): Promise<void> {
  try {
    await db.prepare(`
      CREATE TABLE IF NOT EXISTS owner_sessions (
        id TEXT PRIMARY KEY,
        token_hash TEXT NOT NULL,
        expires_at INTEGER NOT NULL,
        created_at INTEGER NOT NULL,
        revoked INTEGER DEFAULT 0
      )
    `).run();
  } catch (e) {
    // If already exists or mock doesn't support schema creation, silently proceed
  }
  try {
    await db.prepare(`ALTER TABLE contents ADD COLUMN is_pinned INTEGER NOT NULL DEFAULT 0`).run();
  } catch (e) {
    // Column already exists or mock doesn't support ALTER TABLE
  }
}

/**
 * Extracts and verifies the owner authentication session from cookie or header.
 * The session is completely independent from Android client sessions.
 * Server verifies random session tokens against server-side expiration and revocation.
 * Returns unauthorized if TANWEER_OWNER_SECRET is unconfigured (no fallback defaults).
 */
export async function verifyOwnerAuth(request: Request, env: Env): Promise<{ isOwner: boolean; ownerId: string }> {
  const secretKey = env.TANWEER_OWNER_SECRET;
  if (!secretKey || !secretKey.trim()) {
    // If TANWEER_OWNER_SECRET is not configured in production, dashboard access is strictly disabled
    return { isOwner: false, ownerId: '' };
  }

  // 1. Direct Secret Header check (for API / automated operations).
  // This path validates the configured owner secret directly without creating a session.
  const headerSecret = request.headers.get('X-Owner-Secret');
  if (headerSecret && headerSecret === secretKey) {
    return { isOwner: true, ownerId: 'SYSTEM_OWNER' };
  }

  // 2. Cookie or Bearer Token check
  let token: string | null = null;
  const authHeader = request.headers.get('Authorization');
  if (authHeader && authHeader.startsWith('Bearer ')) {
    token = authHeader.substring(7).trim();
  } else {
    const cookieHeader = request.headers.get('Cookie');
    if (cookieHeader) {
      const match = cookieHeader.match(/(?:^|;\s*)tanweer_owner_token=([^;]+)/);
      if (match) {
        token = decodeURIComponent(match[1]).trim();
      }
    }
  }

  if (!token) {
    return { isOwner: false, ownerId: '' };
  }

  const pepper = env.SESSION_PEPPER || env.PASSWORD_PEPPER;
  if (!pepper) {
    return { isOwner: false, ownerId: '' };
  }

  const tokenHash = await hashString(token, pepper);

  // 3. Server-side session verification: check validity, expiration, and revocation in database
  try {
    const session = await env.DB.prepare(
      `SELECT id, expires_at, revoked FROM owner_sessions WHERE token_hash = ?`
    ).bind(tokenHash).first<{ id: string; expires_at: number; revoked: number }>();

    if (session) {
      // Rejection rule: explicit logout revocation
      if (session.revoked === 1) {
        return { isOwner: false, ownerId: '' };
      }
      // Rejection rule: server-side expiration check
      if (Date.now() > session.expires_at) {
        return { isOwner: false, ownerId: '' };
      }
      return { isOwner: true, ownerId: 'SYSTEM_OWNER' };
    }
  } catch (e) {
    // If table query fails, reject unauthorized
  }

  return { isOwner: false, ownerId: '' };
}

/**
 * Audit log recording helper.
 */
export async function logRoleAudit(
  db: D1Database,
  action: string,
  actorId: string,
  actorRole: string,
  targetUserId: string | null,
  details: string,
  ipAddress: string | null = null
): Promise<void> {
  try {
    const id = generateId('audit');
    await db.prepare(
      `INSERT INTO role_audit_log (id, action, actor_id, actor_role, target_user_id, details, ip_address, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?)`
    ).bind(id, action, actorId, actorRole, targetUserId, details, ipAddress, Date.now()).run();
  } catch (e) {
    console.error('Failed to write audit log:', e);
  }
}

/**
 * Handles Owner Login via secret key.
 */
export async function handleOwnerLogin(request: Request, env: Env): Promise<Response> {
  const secretKey = env.TANWEER_OWNER_SECRET;
  if (!secretKey || !secretKey.trim()) {
    return errorResponse('CONFIGURATION_ERROR', 'لوحة التحكم معطلة: مفتاح المالك TANWEER_OWNER_SECRET غير مهيأ في متغيرات البيئة', 500);
  }

  const pepper = env.SESSION_PEPPER || env.PASSWORD_PEPPER;
  if (!pepper) {
    return errorResponse('CONFIGURATION_ERROR', 'جلسات لوحة المالك معطلة: مفتاح الجلسات السري غير مهيأ في الخادم', 500);
  }

  let secret = '';
  const contentType = request.headers.get('Content-Type') || '';

  if (contentType.includes('application/json')) {
    const body = await request.json() as { secret?: string };
    secret = body.secret || '';
  } else if (contentType.includes('application/x-www-form-urlencoded')) {
    const formData = await request.formData();
    secret = formData.get('secret')?.toString() || '';
  }

  if (!secret || secret !== secretKey) {
    return jsonResponse({ success: false, message: 'مفتاح مالك المنظومة السري غير صحيح' }, 401);
  }

  await ensureOwnerSessionsTable(env.DB);

  // Generate unique, non-deterministic random session token
  const token = `owner_${generateRandomToken()}_${Date.now()}`;
  const tokenHash = await hashString(token, pepper);
  const sessionId = generateId('osess');
  const now = Date.now();
  const sessionLifetimeMs = 24 * 3600 * 1000; // 24 hours verified server-side
  const expiresAt = now + sessionLifetimeMs;

  try {
    await env.DB.prepare(`
      INSERT INTO owner_sessions (id, token_hash, expires_at, created_at, revoked)
      VALUES (?, ?, ?, ?, 0)
    `).bind(sessionId, tokenHash, expiresAt, now).run();
  } catch (e) {
    console.error('Failed to store owner session in DB:', e);
    return errorResponse('DATABASE_ERROR', 'فشل إنشاء وحفظ جلسة المالك في قاعدة البيانات', 500);
  }

  await logRoleAudit(
    env.DB,
    'OWNER_LOGIN_SUCCESS',
    'SYSTEM_OWNER',
    'SYSTEM_OWNER',
    null,
    'تسجيل دخول ناجح لمالك النظام في غرفة التحكم وإنشاء جلسة آمنة',
    request.headers.get('CF-Connecting-IP') || 'local'
  );

  const cookieHeader = `${OWNER_COOKIE_NAME}=${encodeURIComponent(token)}; Path=/; HttpOnly; Secure; SameSite=Lax; Max-Age=86400`;

  return new Response(JSON.stringify({
    success: true,
    token,
    expiresAt,
    message: 'تم التحقق من هوية المالك بنجاح'
  }), {
    status: 200,
    headers: {
      'Content-Type': 'application/json',
      'Set-Cookie': cookieHeader,
    },
  });
}

/**
 * Handles Owner Logout and server-side session revocation.
 */
export async function handleOwnerLogout(request?: Request, env?: Env): Promise<Response> {
  const cookieHeader = `${OWNER_COOKIE_NAME}=; Path=/; HttpOnly; Secure; SameSite=Lax; Max-Age=0`;

  const failure = (code: string, message: string) => new Response(JSON.stringify({
    success: false,
    error: { code, message },
  }), {
    status: 500,
    headers: {
      'Content-Type': 'application/json; charset=utf-8',
      'Set-Cookie': cookieHeader,
    },
  });

  if (request && env) {
    let token: string | null = null;
    const authHeader = request.headers.get('Authorization');
    if (authHeader && authHeader.startsWith('Bearer ')) {
      token = authHeader.substring(7).trim();
    } else {
      const cookie = request.headers.get('Cookie');
      if (cookie) {
        const match = cookie.match(/(?:^|;\s*)tanweer_owner_token=([^;]+)/);
        if (match) token = decodeURIComponent(match[1]).trim();
      }
    }

    if (token) {
      const pepper = env.SESSION_PEPPER || env.PASSWORD_PEPPER;
      if (!pepper) {
        return failure('CONFIG_ERROR', 'تعذر إبطال جلسة المالك لأن مفتاح الجلسات السري غير مهيأ في الخادم');
      }

      try {
        const tokenHash = await hashString(token, pepper);
        const revoke = await env.DB.prepare(
          `UPDATE owner_sessions SET revoked = 1 WHERE token_hash = ?`
        ).bind(tokenHash).run();

        // A missing or already-revoked token is also a completed logout.
        await logRoleAudit(
          env.DB,
          'OWNER_LOGOUT',
          'SYSTEM_OWNER',
          'SYSTEM_OWNER',
          null,
          'تم تسجيل خروج مالك النظام وإبطال رمز الجلسة في الخادم'
        );
      } catch (error) {
        console.error('Failed to revoke owner session in DB:', error);
        return failure('LOGOUT_FAILED', 'تعذر إبطال جلسة المالك في قاعدة البيانات. لم يتم تأكيد تسجيل الخروج.');
      }
    }
  }

  return new Response(JSON.stringify({ success: true, message: 'تم تسجيل الخروج وإبطال الجلسة بنجاح' }), {
    status: 200,
    headers: {
      'Content-Type': 'application/json',
      'Set-Cookie': cookieHeader,
    },
  });
}

/**
 * Returns platform overview statistics across all 18 sections.
 */
export async function handleGetDashboardStats(env: Env): Promise<Response> {
  try {
    const [
      usersTotal,
      studentsCount,
      moderatorsCount,
      teachersCount,
      adminsCount,
      disabledUsersCount,
      groupsTotal,
      pendingRequests,
      totalRequests,
      contentsTotal,
      homeworksTotal,
      examsTotal,
      eventsTotal,
      schedulesTotal,
      proposalsTotal,
      issuesTotal,
      messagesTotal,
      mediaTotal,
      deletionRequestsTotal,
      activeSessionsTotal,
      auditLogsTotal
    ] = await Promise.all([
      env.DB.prepare(`SELECT COUNT(*) as count FROM users WHERE role != 'SYSTEM_OWNER'`).first<{ count: number }>(),
      env.DB.prepare(`SELECT COUNT(*) as count FROM users WHERE role = 'STUDENT' OR role = 'MEMBER'`).first<{ count: number }>(),
      env.DB.prepare(`SELECT COUNT(*) as count FROM users WHERE role = 'MODERATOR'`).first<{ count: number }>(),
      env.DB.prepare(`SELECT COUNT(*) as count FROM users WHERE role = 'TEACHER' OR role = 'VERIFIED_TEACHER'`).first<{ count: number }>(),
      env.DB.prepare(`SELECT COUNT(*) as count FROM users WHERE role = 'ADMIN'`).first<{ count: number }>(),
      env.DB.prepare(`SELECT COUNT(*) as count FROM users WHERE role != 'SYSTEM_OWNER' AND status = 'DISABLED'`).first<{ count: number }>().catch(() => ({ count: 0 })),
      env.DB.prepare(`SELECT COUNT(*) as count FROM groups`).first<{ count: number }>(),
      env.DB.prepare(`SELECT COUNT(*) as count FROM role_requests WHERE status = 'PENDING'`).first<{ count: number }>().catch(() => ({ count: 0 })),
      env.DB.prepare(`SELECT COUNT(*) as count FROM role_requests`).first<{ count: number }>().catch(() => ({ count: 0 })),
      env.DB.prepare(`SELECT COUNT(*) as count FROM contents`).first<{ count: number }>(),
      env.DB.prepare(`SELECT COUNT(*) as count FROM homeworks`).first<{ count: number }>(),
      env.DB.prepare(`SELECT COUNT(*) as count FROM exams`).first<{ count: number }>(),
      env.DB.prepare(`SELECT COUNT(*) as count FROM events`).first<{ count: number }>().catch(() => ({ count: 0 })),
      env.DB.prepare(`SELECT COUNT(*) as count FROM schedule_slots`).first<{ count: number }>().catch(() => ({ count: 0 })),
      env.DB.prepare(`SELECT COUNT(*) as count FROM schedule_proposals WHERE status = 'PENDING'`).first<{ count: number }>().catch(() => ({ count: 0 })),
      env.DB.prepare(`SELECT COUNT(*) as count FROM issues`).first<{ count: number }>(),
      env.DB.prepare(`SELECT COUNT(*) as count FROM chat_messages`).first<{ count: number }>().catch(() => ({ count: 0 })),
      env.DB.prepare(`SELECT COUNT(*) as count FROM content_media`).first<{ count: number }>().catch(() => ({ count: 0 })),
      env.DB.prepare(`SELECT COUNT(*) as count FROM deletion_requests`).first<{ count: number }>().catch(() => ({ count: 0 })),
      env.DB.prepare(`SELECT COUNT(*) as count FROM sessions WHERE expires_at > ?`).bind(Date.now()).first<{ count: number }>().catch(() => ({ count: 0 })),
      env.DB.prepare(`SELECT COUNT(*) as count FROM role_audit_log`).first<{ count: number }>().catch(() => ({ count: 0 }))
    ]);

    return jsonResponse({
      success: true,
      stats: {
        users: {
          total: usersTotal?.count || 0,
          students: studentsCount?.count || 0,
          moderators: moderatorsCount?.count || 0,
          teachers: teachersCount?.count || 0,
          admins: adminsCount?.count || 0,
          disabled: disabledUsersCount?.count || 0,
        },
        teachers: teachersCount?.count || 0,
        moderators: moderatorsCount?.count || 0,
        administrators: adminsCount?.count || 0,
        groups: groupsTotal?.count || 0,
        roleRequests: {
          total: totalRequests?.count || 0,
          pending: pendingRequests?.count || 0,
        },
        content: contentsTotal?.count || 0,
        homework: homeworksTotal?.count || 0,
        exams: examsTotal?.count || 0,
        events: eventsTotal?.count || 0,
        schedules: {
          slots: schedulesTotal?.count || 0,
          pendingProposals: proposalsTotal?.count || 0,
        },
        issues: issuesTotal?.count || 0,
        chat: messagesTotal?.count || 0,
        media: mediaTotal?.count || 0,
        votes: deletionRequestsTotal?.count || 0,
        security: {
          activeSessions: activeSessionsTotal?.count || 0,
        },
        auditLog: auditLogsTotal?.count || 0,
        system: {
          environment: env.ENVIRONMENT || 'production',
          workerRegion: 'Cloudflare Edge',
          dbStatus: 'D1 Connected',
          timestamp: Date.now(),
        },
      },
    });
  } catch (err: any) {
    return errorResponse('STATS_ERROR', err?.message || 'فشل جلب إحصائيات المنظومة', 500);
  }
}

/**
 * Returns filtered list of users with search and pagination.
 */
export async function handleGetDashboardUsers(request: Request, env: Env): Promise<Response> {
  const url = new URL(request.url);
  const search = url.searchParams.get('q')?.trim() || '';
  const roleFilter = url.searchParams.get('role')?.toUpperCase() || '';
  const statusFilter = url.searchParams.get('status')?.toUpperCase() || '';
  const limit = Math.min(parseInt(url.searchParams.get('limit') || '50'), 100);
  const offset = Math.max(parseInt(url.searchParams.get('offset') || '0'), 0);

  let whereClause = ` WHERE role != 'SYSTEM_OWNER'`;
  const binds: any[] = [];

  if (search) {
    whereClause += ` AND (full_name LIKE ? OR phone_number LIKE ?)`;
    binds.push(`%${search}%`, `%${search}%`);
  }

  if (roleFilter && roleFilter !== 'ALL') {
    if (roleFilter === 'STUDENT') {
      whereClause += ` AND (role = 'STUDENT' OR role = 'MEMBER')`;
    } else if (roleFilter === 'TEACHER') {
      whereClause += ` AND (role = 'TEACHER' OR role = 'VERIFIED_TEACHER')`;
    } else {
      whereClause += ` AND role = ?`;
      binds.push(roleFilter);
    }
  }

  if (statusFilter && statusFilter !== 'ALL') {
    whereClause += ` AND COALESCE(status, 'ACTIVE') = ?`;
    binds.push(statusFilter);
  }

  const countQuery = `SELECT COUNT(*) as total FROM users` + whereClause;
  const countRow = await env.DB.prepare(countQuery).bind(...binds).first<{ total: number }>();
  const totalCount = countRow?.total || 0;

  const dataQuery = `SELECT id, phone_number, full_name, grade_id, section_id, role, COALESCE(status, 'ACTIVE') as status, last_seen, created_at FROM users` + whereClause + ` ORDER BY created_at DESC LIMIT ? OFFSET ?`;
  const dataBinds = [...binds, limit, offset];

  const results = await env.DB.prepare(dataQuery).bind(...dataBinds).all();

  const users = (results.results || []).map((u: any) => ({
    id: u.id,
    phoneNumber: u.phone_number,
    fullName: u.full_name,
    gradeId: u.grade_id,
    sectionId: u.section_id,
    role: normalizeRole(u.role),
    status: u.status || 'ACTIVE',
    lastSeen: u.last_seen,
    createdAt: u.created_at,
  }));

  return jsonResponse({
    success: true,
    users,
    totalCount,
    count: users.length,
    offset,
    limit,
  });
}

export type AdminClassRestorePoint = {
  grade_id: number;
  section_id: string;
};

export type ResolvedAdminClassAssignment = {
  gradeId: number;
  sectionId: string;
  restoreSavedMemberships: boolean;
};

export function resolveAdminClassAssignment(
  restorePoint: AdminClassRestorePoint | null,
  requestedGradeId: unknown,
  requestedSectionId: unknown
): { assignment: ResolvedAdminClassAssignment } | { error: 'INVALID_CLASS_ASSIGNMENT' | 'ADMIN_CLASS_RESTORE_UNAVAILABLE' } {
  const hasRequestedGrade = requestedGradeId !== undefined;
  const hasRequestedSection = requestedSectionId !== undefined;
  const hasExplicitAssignment = hasRequestedGrade || hasRequestedSection;

  if (hasExplicitAssignment && (
    typeof requestedGradeId !== 'number' ||
    !Number.isInteger(requestedGradeId) ||
    requestedGradeId <= 0 ||
    typeof requestedSectionId !== 'string' ||
    !requestedSectionId.trim()
  )) {
    return { error: 'INVALID_CLASS_ASSIGNMENT' };
  }

  const hasValidRestorePoint = !!restorePoint &&
    Number.isInteger(restorePoint.grade_id) &&
    restorePoint.grade_id > 0 &&
    typeof restorePoint.section_id === 'string' &&
    !!restorePoint.section_id.trim();

  const gradeId = hasExplicitAssignment
    ? requestedGradeId as number
    : (hasValidRestorePoint ? restorePoint!.grade_id : 0);
  const sectionId = hasExplicitAssignment
    ? (requestedSectionId as string).trim().toUpperCase()
    : (hasValidRestorePoint ? restorePoint!.section_id.trim().toUpperCase() : '');

  if (!Number.isInteger(gradeId) || gradeId <= 0 || !sectionId) {
    return { error: 'ADMIN_CLASS_RESTORE_UNAVAILABLE' };
  }

  return {
    assignment: {
      gradeId,
      sectionId,
      restoreSavedMemberships: !hasExplicitAssignment ||
        (!!hasValidRestorePoint &&
          gradeId === restorePoint!.grade_id &&
          sectionId === restorePoint!.section_id.trim().toUpperCase()),
    },
  };
}
async function ensureAdminAcademicClassGroup(
  db: D1Database,
  gradeId: number,
  sectionId: string,
  now: number
): Promise<string | null> {
  const scope = await db.prepare(
    "SELECT g.name_ar AS grade_name, s.name_ar AS section_name FROM grades g JOIN sections s ON s.grade_id = g.id WHERE g.id = ? AND UPPER(s.section_id) = UPPER(?)"
  ).bind(gradeId, sectionId).first<{ grade_name: string; section_name: string }>();
  if (!scope) return null;

  const groupId = "class_" + gradeId + "_" + sectionId;
  const academicYearId = await getCurrentAcademicYearId(db);
  const groupName = scope.grade_name + " — شعبة (" + scope.section_name + ")";
  await db.batch([
    db.prepare(
      "INSERT OR IGNORE INTO groups (id, name, type, description, academic_year_id, created_at) VALUES (?, ?, 'CLASS', ?, ?, ?)"
    ).bind(groupId, groupName, "المجموعة الدراسية الرسمية لـ " + groupName, academicYearId, now),
    db.prepare(
      "INSERT OR IGNORE INTO group_sections (group_id, grade_id, section_id) VALUES (?, ?, ?)"
    ).bind(groupId, gradeId, sectionId),
  ]);
  return groupId;
}
/**
 * Updates a user's role and logs the audit event.
 */
export async function handleChangeUserRole(
  userId: string,
  actorId: string,
  request: Request,
  env: Env
): Promise<Response> {
  const body = await request.json() as { newRole?: string; reason?: string; gradeId?: number; sectionId?: string };
  if (!body.newRole) {
    return errorResponse('INVALID_INPUT', 'يرجى تحديد الرتبة الجديدة');
  }

  const newRole = normalizeRole(body.newRole);
  if (newRole === Role.SYSTEM_OWNER) {
    return errorResponse('FORBIDDEN', 'لا يمكن تعيين رتبة مالك المنظومة (SYSTEM_OWNER) عبر لوحة التحكم. المالك فريد ويتم تكوينه حصراً في متغيرات البيئة.', 403);
  }

  const user = await env.DB.prepare(`SELECT id, full_name, role, grade_id, section_id FROM users WHERE id = ?`).bind(userId).first<{
    id: string;
    full_name: string;
    role: string;
    grade_id: number;
    section_id: string;
    status: string;
  }>();

  if (!user) {
    return errorResponse('USER_NOT_FOUND', 'المستخدم غير موجود', 404);
  }

  const oldRole = normalizeRole(user.role);
  const now = Date.now();

  const bodyWithScope = body as { newRole?: string; reason?: string; scope?: string; groupId?: string; gradeId?: number; sectionId?: string };
  if (bodyWithScope.groupId || bodyWithScope.scope === 'GROUP') {
    // Group-scoped role update
    if (bodyWithScope.groupId) {
      await env.DB.prepare(
        `UPDATE group_members SET role = ? WHERE group_id = ? AND user_id = ?`
      ).bind(newRole, bodyWithScope.groupId, userId).run();
    }
  } else {
    // Global role update.
    if (newRole === Role.ADMIN) {
      // A school ADMIN must have a valid academic scope saved for later restoration.
      if (oldRole !== Role.ADMIN) {
        const validClassScope = await env.DB.prepare(
          "SELECT 1 AS valid FROM grades g JOIN sections s ON s.grade_id = g.id WHERE g.id = ? AND UPPER(s.section_id) = UPPER(?)"
        ).bind(user.grade_id, user.section_id).first<{ valid: number }>();

        if (!validClassScope) {
          return errorResponse(
            'ADMIN_PROMOTION_REQUIRES_CLASS_ASSIGNMENT',
            'تعذر ترقية الحساب إلى مدير المدرسة لأنه لا يملك صفاً وشعبة أكاديميين صالحين لحفظهما واستعادتهما لاحقاً.',
            409
          );
        }

        await env.DB.batch([
          env.DB.prepare(
            "INSERT OR IGNORE INTO admin_role_restore_points (user_id, grade_id, section_id, saved_at) SELECT id, grade_id, section_id, ? FROM users WHERE id = ?"
          ).bind(now, userId),
          env.DB.prepare(
            "INSERT OR IGNORE INTO admin_class_membership_restore_points (user_id, group_id, role, status, joined_at) SELECT gm.user_id, gm.group_id, gm.role, gm.status, gm.joined_at FROM group_members gm JOIN groups g ON g.id = gm.group_id WHERE gm.user_id = ? AND UPPER(g.type) = 'CLASS'"
          ).bind(userId),
          env.DB.prepare(
            "UPDATE users SET role = ?, grade_id = 0, section_id = '', updated_at = ? WHERE id = ?"
          ).bind(newRole, now, userId),
          env.DB.prepare(
            "DELETE FROM group_members WHERE user_id = ? AND group_id IN (SELECT id FROM groups WHERE UPPER(type) = 'CLASS')"
          ).bind(userId),
        ]);
      } else {
        // Existing administrators remain detached; do not overwrite their restore point.
        await env.DB.batch([
          env.DB.prepare(
            "UPDATE users SET role = ?, grade_id = 0, section_id = '', updated_at = ? WHERE id = ?"
          ).bind(newRole, now, userId),
          env.DB.prepare(
            "DELETE FROM group_members WHERE user_id = ? AND group_id IN (SELECT id FROM groups WHERE UPPER(type) = 'CLASS')"
          ).bind(userId),
        ]);
      }
    } else {
      // Restore a previous class assignment before an ADMIN becomes an academic role.
      if (oldRole === Role.ADMIN) {
        const restorePoint = await env.DB.prepare(
          "SELECT grade_id, section_id FROM admin_role_restore_points WHERE user_id = ?"
        ).bind(userId).first<{ grade_id: number; section_id: string }>();

        const resolvedAssignment = resolveAdminClassAssignment(
          restorePoint,
          bodyWithScope.gradeId,
          bodyWithScope.sectionId
        );
        if ('error' in resolvedAssignment) {
          if (resolvedAssignment.error === 'INVALID_CLASS_ASSIGNMENT') {
            return errorResponse(
              'INVALID_CLASS_ASSIGNMENT',
              'يجب إرسال رقم الصف ورمز الشعبة معاً وبقيم صحيحة.',
              400
            );
          }
          return errorResponse(
            'ADMIN_CLASS_RESTORE_UNAVAILABLE',
            'لا يوجد إسناد صف وشعبة محفوظ لهذا المدير. حدّد صفاً وشعبة صالحين في طلب تغيير الدور.',
            409
          );
        }

        const targetGradeId = resolvedAssignment.assignment.gradeId;
        const targetSectionId = resolvedAssignment.assignment.sectionId;
        const shouldRestoreSavedMemberships = resolvedAssignment.assignment.restoreSavedMemberships;
        const targetGroupId = await ensureAdminAcademicClassGroup(
          env.DB,
          targetGradeId,
          targetSectionId,
          now
        );
        if (!targetGroupId) {
          return errorResponse(
            'INVALID_CLASS_ASSIGNMENT',
            'الصف أو الشعبة المحددة غير موجودة في الهيكل الدراسي.',
            400
          );
        }


        const savedMembershipCount = shouldRestoreSavedMemberships
          ? await env.DB.prepare(
              "SELECT COUNT(*) AS total FROM admin_class_membership_restore_points WHERE user_id = ?"
            ).bind(userId).first<{ total: number }>()
          : null;

        const restoreStatements = [
          env.DB.prepare(
            "UPDATE users SET role = ?, grade_id = ?, section_id = ?, updated_at = ? WHERE id = ?"
          ).bind(newRole, targetGradeId, targetSectionId, now, userId),
        ];

        if (shouldRestoreSavedMemberships) {
          restoreStatements.push(
            env.DB.prepare(
              "INSERT OR REPLACE INTO group_members (group_id, user_id, role, status, joined_at) SELECT group_id, user_id, role, status, joined_at FROM admin_class_membership_restore_points WHERE user_id = ?"
            ).bind(userId)
          );
        } else {
          restoreStatements.push(
            env.DB.prepare(
              "DELETE FROM group_members WHERE user_id = ? AND group_id IN (SELECT id FROM groups WHERE UPPER(type) = 'CLASS')"
            ).bind(userId)
          );
        }

        if (!savedMembershipCount || (savedMembershipCount.total ?? 0) === 0) {
          restoreStatements.push(
            env.DB.prepare(
              "INSERT OR REPLACE INTO group_members (group_id, user_id, role, status, joined_at) VALUES (?, ?, ?, 'ACTIVE', ?)"
            ).bind(targetGroupId, userId, newRole, now)
          );
        }

        restoreStatements.push(
          env.DB.prepare(
            "DELETE FROM admin_class_membership_restore_points WHERE user_id = ?"
          ).bind(userId),
          env.DB.prepare(
            "DELETE FROM admin_role_restore_points WHERE user_id = ?"
          ).bind(userId)
        );

        await env.DB.batch(restoreStatements);
      } else {
        await env.DB.prepare(
          "UPDATE users SET role = ?, updated_at = ? WHERE id = ?"
        ).bind(newRole, now, userId).run();
      }

      if (newRole === Role.STUDENT) {
        // Complete downgrade: clean up all elevated group roles across all groups.
        await env.DB.prepare(
          "UPDATE group_members SET role = ? WHERE user_id = ?"
        ).bind(Role.STUDENT, userId).run();
      } else if (newRole === Role.MODERATOR) {
        // Downgrade any higher teacher/admin group roles.
        await env.DB.prepare(
          "UPDATE group_members SET role = ? WHERE user_id = ? AND (role = 'TEACHER' OR role = 'ADMIN' OR role = 'VERIFIED_TEACHER')"
        ).bind(Role.MODERATOR, userId).run();
      } else if (newRole === Role.TEACHER) {
        await env.DB.prepare(
          "UPDATE group_members SET role = ? WHERE user_id = ?"
        ).bind(newRole, userId).run();
      }
    }
  }
  await logRoleAudit(
    env.DB,
    'CHANGE_USER_ROLE',
    actorId,
    'SYSTEM_OWNER',
    userId,
    `تغيير رتبة المستخدم ${user.full_name} من ${ROLE_METADATA[oldRole].nameAr} إلى ${ROLE_METADATA[newRole].nameAr}${bodyWithScope.groupId ? ` في المجموعة (${bodyWithScope.groupId})` : ' (عام)'}. السبب: ${body.reason || 'إجراء إداري'}`,
    request.headers.get('CF-Connecting-IP')
  );

  return jsonResponse({
    success: true,
    message: `تم ترقية وتحديث رتبة ${user.full_name} إلى ${ROLE_METADATA[newRole].nameAr} بنجاح`,
    user: {
      id: userId,
      role: newRole,
      scope: bodyWithScope.groupId ? 'GROUP' : 'GLOBAL',
      groupId: bodyWithScope.groupId || null,
    },
  });
}

/**
 * Freezes / Disables a user account.
 */
export async function handleDisableUser(
  userId: string,
  actorId: string,
  request: Request,
  env: Env
): Promise<Response> {
  const user = await env.DB.prepare(`SELECT id, full_name FROM users WHERE id = ?`).bind(userId).first<{ id: string; full_name: string }>();
  if (!user) {
    return errorResponse('USER_NOT_FOUND', 'المستخدم غير موجود', 404);
  }

  await env.DB.prepare(`UPDATE users SET status = 'DISABLED', updated_at = ? WHERE id = ?`).bind(Date.now(), userId).run();
  await env.DB.prepare(`DELETE FROM sessions WHERE user_id = ?`).bind(userId).run();

  await logRoleAudit(
    env.DB,
    'DISABLE_USER',
    actorId,
    'SYSTEM_OWNER',
    userId,
    `تم تجميد حساب المستخدم ${user.full_name} وإبطال كافة جلساته النشطة`,
    request.headers.get('CF-Connecting-IP')
  );

  return jsonResponse({
    success: true,
    message: `تم تجميد حساب ${user.full_name} وإخراجه من المنظومة بنجاح`,
  });
}

/**
 * Unfreezes / Enables a user account.
 */
export async function handleEnableUser(
  userId: string,
  actorId: string,
  request: Request,
  env: Env
): Promise<Response> {
  const user = await env.DB.prepare(`SELECT id, full_name FROM users WHERE id = ?`).bind(userId).first<{ id: string; full_name: string }>();
  if (!user) {
    return errorResponse('USER_NOT_FOUND', 'المستخدم غير موجود', 404);
  }

  await env.DB.prepare(`UPDATE users SET status = 'ACTIVE', updated_at = ? WHERE id = ?`).bind(Date.now(), userId).run();

  await logRoleAudit(
    env.DB,
    'ENABLE_USER',
    actorId,
    'SYSTEM_OWNER',
    userId,
    `تم إلغاء تجميد حساب المستخدم ${user.full_name} وإعادته للعمل`,
    request.headers.get('CF-Connecting-IP')
  );

  return jsonResponse({
    success: true,
    message: `تم تنشيط وإلغاء تجميد حساب ${user.full_name} بنجاح`,
  });
}

/**
 * Revokes all active sessions for a user (Force Logout).
 */
export async function handleRevokeUserSessions(
  userId: string,
  actorId: string,
  request: Request,
  env: Env
): Promise<Response> {
  const user = await env.DB.prepare(`SELECT id, full_name FROM users WHERE id = ?`).bind(userId).first<{ id: string; full_name: string }>();
  if (!user) {
    return errorResponse('USER_NOT_FOUND', 'المستخدم غير موجود', 404);
  }

  let sessionId: string | null = null;
  try {
    const body = await request.json() as { sessionId?: string };
    if (body.sessionId) sessionId = body.sessionId;
  } catch {}

  if (sessionId) {
    await env.DB.prepare(`DELETE FROM sessions WHERE id = ? AND user_id = ?`).bind(sessionId, userId).run();
  } else {
    await env.DB.prepare(`DELETE FROM sessions WHERE user_id = ?`).bind(userId).run();
  }

  await logRoleAudit(
    env.DB,
    'REVOKE_USER_SESSIONS',
    actorId,
    'SYSTEM_OWNER',
    userId,
    sessionId ? `تم إنهاء الجلسة (${sessionId}) للمستخدم ${user.full_name}` : `تم إنهاء وإلغاء جميع الجلسات النشطة للمستخدم ${user.full_name}`,
    request.headers.get('CF-Connecting-IP')
  );

  return jsonResponse({
    success: true,
    message: sessionId ? `تم إنهاء الجلسة المحددة بنجاح` : `تم إبطال جميع جلسات ${user.full_name} بنجاح وإخراجه من التطبيق فورياً`,
  });
}

/**
 * God Mode: rotates a user's permanent recovery code and delivers it only through
 * the user's encrypted, account-scoped in-app notification. Temporary passwords
 * remain a separate, expiring, single-use credential.
 */
/**
 * Revokes a user's permanent recovery credential without issuing a replacement.
 * The historical schema marks recovery_code_hash NOT NULL, so a random non-hash marker
 * is stored; future reissue always replaces it with a real keyed hash.
 */
export async function handleRevokeUserRecoveryCode(
  userId: string,
  actorId: string,
  request: Request,
  env: Env
): Promise<Response> {
  const user = await env.DB.prepare(
    `SELECT id, full_name, role FROM users WHERE id = ?`
  ).bind(userId).first<{ id: string; full_name: string; role: string }>();

  if (!user) return errorResponse('USER_NOT_FOUND', 'المستخدم غير موجود', 404);
  if (normalizeRole(user.role) === Role.SYSTEM_OWNER) {
    return errorResponse('FORBIDDEN', 'لا يمكن إلغاء رمز استرداد مالك المنظومة من هذا المسار', 403);
  }
  if (typeof env.DB.batch !== 'function') {
    return errorResponse('RECOVERY_REVOCATION_UNAVAILABLE', 'قاعدة البيانات لا تدعم الإلغاء الآمن بصورة ذرية حالياً', 503);
  }

  const now = Date.now();
  const revokedMarker = `REVOKED_${generateRandomToken()}`;
  const statements = [
    env.DB.prepare(`UPDATE users SET recovery_code_hash = ?, updated_at = ? WHERE id = ?`)
      .bind(revokedMarker, now, userId),
    env.DB.prepare(`UPDATE user_recovery_tokens SET revoked = 1
      WHERE user_id = ? AND type = 'RECOVERY_CODE' AND revoked = 0`).bind(userId),
    env.DB.prepare(`DELETE FROM user_notifications WHERE user_id = ? AND type = 'RECOVERY_CODE_RESET'`).bind(userId),
  ];

  try {
    const results = await env.DB.batch(statements);
    if (results.length !== statements.length || results[0]?.meta?.changes !== 1) {
      return errorResponse('RECOVERY_REVOCATION_FAILED', 'تعذر إلغاء رمز الاسترداد بصورة مكتملة', 500);
    }
  } catch (error) {
    console.error('Failed to revoke permanent recovery code:', error);
    return errorResponse('RECOVERY_REVOCATION_FAILED', 'تعذر إلغاء رمز الاسترداد حالياً. لم يتم تأكيد العملية.', 503);
  }

  await logRoleAudit(
    env.DB,
    'REVOKE_RECOVERY_CODE',
    actorId,
    'SYSTEM_OWNER',
    userId,
    `تم إلغاء رمز الاسترداد الدائم للمستخدم ${user.full_name}`,
    request.headers.get('CF-Connecting-IP')
  );

  return jsonResponse({
    success: true,
    revoked: true,
    message: 'تم إلغاء رمز الاسترداد. لن يعمل الرمز السابق، ويمكن إصدار رمز بديل لاحقاً.',
  });
}

export async function handleReissueUserCredentials(
  userId: string,
  actorId: string,
  request: Request,
  env: Env
): Promise<Response> {
  const user = await env.DB.prepare(`SELECT id, full_name, phone_number, role, COALESCE(status, 'ACTIVE') AS status FROM users WHERE id = ?`).bind(userId).first<{
    id: string;
    full_name: string;
    phone_number: string;
    role: string;
    status: string;
  }>();

  if (!user) {
    return errorResponse('USER_NOT_FOUND', 'المستخدم غير موجود', 404);
  }

  if (normalizeRole(user.role) === Role.SYSTEM_OWNER) {
    return errorResponse('FORBIDDEN', 'لا يمكن إعادة تعيين بيانات اعتماد مالك المنظومة من هذا المسار', 403);
  }
  if (user.status !== 'ACTIVE') {
    return errorResponse('ACCOUNT_NOT_ACTIVE', 'لا يمكن إصدار بيانات استرداد لحساب غير نشط. أعد تفعيل الحساب أولاً.', 409);
  }

  let body: {
    type?: 'RECOVERY_CODE' | 'TEMP_PASSWORD';
    expiresInHours?: number;
    revokeExistingSessions?: boolean;
  } = {};
  try {
    body = await request.json();
  } catch {}

  const credentialType = body.type === 'TEMP_PASSWORD' ? 'TEMP_PASSWORD' : 'RECOVERY_CODE';
  const expiresInHours = Math.max(1, Math.min(Number(body.expiresInHours) || 24, 72));
  const revokeExistingSessions = credentialType === 'RECOVERY_CODE'
    ? body.revokeExistingSessions === true
    : body.revokeExistingSessions !== false;

  const pepper = env.SESSION_PEPPER || env.PASSWORD_PEPPER;
  if (!pepper) {
    return errorResponse('CONFIG_ERROR', 'مفتاح إصدار بيانات الاعتماد غير مهيأ في الخادم', 500);
  }
  const now = Date.now();
  const expiresAt = now + expiresInHours * 3600 * 1000;

  let plainSecret = '';
  let cleanSecret = '';
  let tokenHash = '';

  if (credentialType === 'RECOVERY_CODE') {
    plainSecret = generateRecoveryCode();
    cleanSecret = plainSecret.replace(/[\s\-]/g, '').toUpperCase();
    tokenHash = await hashString(cleanSecret, pepper);
  } else {
    // TA-21: Generate standard temporary password and compute real PBKDF2 hash
    plainSecret = 'Tmp#' + generateRandomToken().slice(0, 8).toUpperCase();
    cleanSecret = plainSecret;
    const { hash: pbkdf2Hash } = await hashPassword(cleanSecret, pepper);
    tokenHash = pbkdf2Hash;
  }

  const tokenId = generateId('rec_tok');

  // Ensure recovery tokens table exists
  try {
    await env.DB.prepare(`
      CREATE TABLE IF NOT EXISTS user_recovery_tokens (
        id TEXT PRIMARY KEY,
        user_id TEXT NOT NULL,
        token_hash TEXT NOT NULL,
        type TEXT NOT NULL DEFAULT 'RECOVERY_CODE',
        max_uses INTEGER NOT NULL DEFAULT 1,
        uses_count INTEGER NOT NULL DEFAULT 0,
        expires_at INTEGER NOT NULL,
        revoked INTEGER NOT NULL DEFAULT 0,
        created_by TEXT NOT NULL,
        created_at INTEGER NOT NULL,
        used_at INTEGER,
        FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE
      )
    `).run();
  } catch {}

  if (credentialType === 'RECOVERY_CODE') {
    if (typeof env.DB.batch !== 'function') {
      return errorResponse('RECOVERY_ROTATION_UNAVAILABLE', 'قاعدة البيانات لا تدعم تسليم رمز الاسترداد بصورة ذرية وآمنة حالياً', 503);
    }
    const encryptedPayload = await encryptSensitivePayload(JSON.stringify({ recoveryCode: plainSecret }), pepper);
    const statements = buildRecoveryCodeRotationStatements(env.DB, userId, tokenId, tokenHash, encryptedPayload, actorId, now);
    if (revokeExistingSessions) statements.push(env.DB.prepare(`DELETE FROM sessions WHERE user_id = ?`).bind(userId));
    try {
      const results = await env.DB.batch(statements);
      if (results.length !== statements.length || results[0]?.meta?.changes !== 1 ||
          results[3]?.meta?.changes !== 1 || results[4]?.meta?.changes !== 1) {
        return errorResponse('RECOVERY_ROTATION_FAILED', 'تعذر حفظ رمز الاسترداد ورسالة التسليم بصورة مكتملة', 500);
      }
    } catch (error) {
      console.error('Failed to issue and privately deliver a recovery code:', error);
      return errorResponse('RECOVERY_ROTATION_FAILED', 'تعذر إصدار رمز الاسترداد وتسليمه حالياً. لم يتم تأكيد العملية.', 503);
    }
  } else {
    // Temporary passwords remain short-lived and single-use.
    await env.DB.prepare(`UPDATE user_recovery_tokens SET revoked = 1
      WHERE user_id = ? AND type = 'TEMP_PASSWORD' AND revoked = 0`).bind(userId).run();
    await env.DB.prepare(`INSERT INTO user_recovery_tokens
      (id, user_id, token_hash, type, max_uses, uses_count, expires_at, revoked, created_by, created_at)
      VALUES (?, ?, ?, 'TEMP_PASSWORD', 1, 0, ?, 0, ?, ?)`)
      .bind(tokenId, userId, tokenHash, expiresAt, actorId, now).run();
    await env.DB.prepare(`UPDATE users SET password_hash = ?, updated_at = ? WHERE id = ?`)
      .bind(tokenHash, now, userId).run();
    if (revokeExistingSessions) await env.DB.prepare(`DELETE FROM sessions WHERE user_id = ?`).bind(userId).run();
  }

  await logRoleAudit(
    env.DB,
    'REISSUE_USER_CREDENTIALS',
    actorId,
    'SYSTEM_OWNER',
    userId,
    credentialType === 'RECOVERY_CODE'
      ? `تم تدوير رمز الاسترداد الدائم للمستخدم ${user.full_name} وتسليم نسخة مشفرة إلى صندوق إشعارات حسابه${revokeExistingSessions ? ' مع إنهاء جلساته الحالية' : ''}`
      : `تم إصدار كلمة مرور مؤقتة للمستخدم ${user.full_name} صالحة لمرة واحدة لمدة (${expiresInHours}) ساعة${revokeExistingSessions ? ' مع إنهاء كافة جلساته السابقة' : ''}`,
    request.headers.get('CF-Connecting-IP')
  );

  if (credentialType === 'RECOVERY_CODE') {
    return jsonResponse({
      success: true, credentialType, delivery: 'PRIVATE_IN_APP_NOTIFICATION', sessionsRevoked: revokeExistingSessions,
      message: 'تم إصدار رمز استرداد دائم وتسليم نسخة مشفرة إلى إشعارات حساب المستخدم. سيظهر له داخل التطبيق عند تسجيل الدخول.',
    });
  }
  return jsonResponse({
    success: true, credentialType, temporarySecret: plainSecret, expiresAt, expiresInHours,
    singleUse: true, sessionsRevoked: revokeExistingSessions,
    message: `تم إصدار كلمة مرور مؤقتة بنجاح. يمكن استخدامها لمرة واحدة فقط خلال ${expiresInHours} ساعة.`,
  });
}

/**
 * God Mode: Unified User Detail Center (Point 32).
 * Returns identity, memberships, sessions/devices, academic activity counts, audit logs, and credential status.
 */
export async function handleGetDashboardUserDetail(userId: string, env: Env): Promise<Response> {
  const user = await env.DB.prepare(`
    SELECT id, phone_number, full_name, grade_id, section_id, email, role,
           COALESCE(status, 'ACTIVE') as status, last_seen, created_at, updated_at
    FROM users
    WHERE id = ?
  `).bind(userId).first<any>();

  if (!user) {
    return errorResponse('USER_NOT_FOUND', 'المستخدم غير موجود', 404);
  }

  // 1. Memberships
  const memberships = await env.DB.prepare(`
    SELECT gm.group_id, gm.role, gm.joined_at, g.name as group_name, g.type as group_type
    FROM group_members gm
    JOIN groups g ON gm.group_id = g.id
    WHERE gm.user_id = ?
    ORDER BY gm.joined_at DESC
  `).bind(userId).all<any>();

  // 2. Active Sessions & Devices
  const sessions = await env.DB.prepare(`
    SELECT s.id as session_id, s.device_id, s.expires_at, s.created_at,
           d.platform, d.app_version, d.last_seen as device_last_seen
    FROM sessions s
    LEFT JOIN devices d ON s.device_id = d.device_id AND s.user_id = d.user_id
    WHERE s.user_id = ?
    ORDER BY s.created_at DESC
  `).bind(userId).all<any>();

  // 3. Academic Activity Counts
  const [lessonsRow, hwCreatedRow, hwCompletedRow, examsRow, issuesRow, commentsRow] = await Promise.all([
    env.DB.prepare(`SELECT COUNT(*) as count FROM contents WHERE created_by = ?`).bind(userId).first<{ count: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as count FROM homeworks WHERE created_by = ?`).bind(userId).first<{ count: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as count FROM homework_completions WHERE user_id = ?`).bind(userId).first<{ count: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as count FROM exams WHERE created_by = ?`).bind(userId).first<{ count: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as count FROM issues WHERE created_by = ?`).bind(userId).first<{ count: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as count FROM issue_comments WHERE user_id = ?`).bind(userId).first<{ count: number }>(),
  ]);

  // 4. Role Audit Logs related to this user
  const auditLogs = await env.DB.prepare(`
    SELECT id, action, actor_id, actor_role, details, ip_address, created_at
    FROM role_audit_log
    WHERE target_user_id = ? OR actor_id = ?
    ORDER BY created_at DESC
    LIMIT 30
  `).bind(userId, userId).all<any>();

  const mappedMemberships = (memberships.results || []).map((m: any) => ({
    ...m,
    group_id: m.group_id,
    group_name: m.group_name,
    group_type: m.group_type,
    role: m.role,
    role_in_group: m.role,
    joined_at: m.joined_at,
  }));

  const mappedSessions = (sessions.results || []).map((s: any) => ({
    ...s,
    id: s.session_id,
    session_id: s.session_id,
    device_id: s.device_id,
    device_info: `${s.platform || ''} ${s.app_version || ''}`.trim() || s.device_id || 'تطبيق تنوير',
    ip_address: s.ip_address || '-',
    platform: s.platform,
    app_version: s.app_version,
    created_at: s.created_at,
    expires_at: s.expires_at,
    device_last_seen: s.device_last_seen,
  }));

  const unifiedActivity = {
    contents: lessonsRow?.count || 0,
    homeworks: (hwCreatedRow?.count || 0) + (hwCompletedRow?.count || 0),
    exams: examsRow?.count || 0,
    chatMessages: commentsRow?.count || 0,
    issues: issuesRow?.count || 0,
    lessonsCount: lessonsRow?.count || 0,
    homeworksCreatedCount: hwCreatedRow?.count || 0,
    homeworksCompletedCount: hwCompletedRow?.count || 0,
    examsCreatedCount: examsRow?.count || 0,
    issuesCount: issuesRow?.count || 0,
    commentsCount: commentsRow?.count || 0,
  };

  return jsonResponse({
    success: true,
    user: {
      id: user.id,
      phoneNumber: user.phone_number,
      fullName: user.full_name,
      gradeId: user.grade_id,
      sectionId: user.section_id,
      email: user.email,
      role: normalizeRole(user.role),
      status: user.status,
      lastSeen: user.last_seen,
      lastActiveAt: user.last_seen,
      createdAt: user.created_at,
      updatedAt: user.updated_at,
    },
    memberships: mappedMemberships,
    sessions: mappedSessions,
    activity: unifiedActivity,
    activities: unifiedActivity,
    auditLogs: auditLogs.results || [],
  });
}

/**
 * Returns role upgrade requests.
 */
export async function handleGetRoleRequests(request: Request, env: Env): Promise<Response> {
  const url = new URL(request.url);
  const status = url.searchParams.get('status') || 'ALL';

  let query = `
    SELECT rr.id, rr.user_id, rr.requested_role, rr.group_id, rr.reason, rr.status,
           rr.reviewed_by, rr.review_notes, rr.reviewed_at, rr.created_at,
           u.full_name, u.phone_number, u.grade_id, u.section_id, u.role as current_role
    FROM role_requests rr
    JOIN users u ON rr.user_id = u.id
  `;

  if (status !== 'ALL') {
    query += ` WHERE rr.status = ? ORDER BY rr.created_at DESC`;
    const rows = await env.DB.prepare(query).bind(status).all();
    return jsonResponse({ success: true, requests: rows.results || [] });
  } else {
    query += ` ORDER BY rr.created_at DESC`;
    const rows = await env.DB.prepare(query).all();
    return jsonResponse({ success: true, requests: rows.results || [] });
  }
}

/**
 * Approves a role request.
 */
export async function handleApproveRoleRequest(
  requestId: string,
  actorId: string,
  request: Request,
  env: Env
): Promise<Response> {
  const req = await env.DB.prepare(
    `SELECT rr.*, u.full_name, u.phone_number FROM role_requests rr JOIN users u ON rr.user_id = u.id WHERE rr.id = ?`
  ).bind(requestId).first<{
    id: string;
    user_id: string;
    requested_role: string;
    group_id?: string;
    status: string;
    full_name: string;
    phone_number: string;
  }>();

  if (!req) {
    return errorResponse('REQUEST_NOT_FOUND', 'طلب الترقية غير موجود', 404);
  }

  if (req.status !== 'PENDING') {
    return errorResponse('ALREADY_REVIEWED', 'تم البت في هذا الطلب مسبقاً');
  }

  const pepper = env.SESSION_PEPPER || env.PASSWORD_PEPPER;
  if (!pepper) {
    return errorResponse('CONFIG_ERROR', 'مفتاح التحقق السري غير مهيأ في الخادم', 500);
  }

  const targetRole = normalizeRole(req.requested_role);
  if (targetRole !== Role.MODERATOR && targetRole !== Role.TEACHER) {
    return errorResponse('INVALID_ROLE', 'الرتبة المطلوبة غير مسموح بتفعيلها عبر رمز التحقق', 400);
  }

  const now = Date.now();
  const expiresAt = now + 24 * 60 * 60 * 1000; // 24 hours

  // Generate 8-digit cryptographically secure verification code: XXXX-XXXX (e.g. 7391-8426)
  const randomBuffer = new Uint32Array(2);
  crypto.getRandomValues(randomBuffer);
  const part1 = (1000 + (randomBuffer[0] % 9000)).toString();
  const part2 = (1000 + (randomBuffer[1] % 9000)).toString();
  const codeDisplay = `${part1}-${part2}`;
  const codeRaw = `${part1}${part2}`;
  const codeHash = await hashString(codeRaw, pepper);
  const codeId = generateId('code');

  // Claim the pending request first. Concurrent approvals cannot both issue a code.
  const claim = await env.DB.prepare(
    `UPDATE role_requests
     SET status = 'APPROVED', reviewed_by = ?, review_notes = ?, reviewed_at = ?
     WHERE id = ? AND status = 'PENDING'`
  ).bind(actorId, 'تم اعتماد الطلب وجارٍ إصدار رمز تفعيل مشفر', now, requestId).run();

  if (claim.meta?.changes !== 1) {
    return errorResponse('ALREADY_REVIEWED', 'تم البت في هذا الطلب مسبقاً');
  }

  // Insert verification code record storing only code_hash (no plain text in DB).
  // Restore PENDING if the insert fails so the request can be safely retried.
  try {
    await env.DB.prepare(
      `INSERT INTO role_verification_codes (id, request_id, user_id, role, code_hash, code_display, attempts, max_attempts, expires_at, created_at)
       VALUES (?, ?, ?, ?, ?, NULL, 0, 5, ?, ?)`
    ).bind(
      codeId,
      requestId,
      req.user_id,
      targetRole,
      codeHash,
      expiresAt,
      now
    ).run();
  } catch (error) {
    try {
      await env.DB.prepare(
        `UPDATE role_requests
         SET status = 'PENDING', reviewed_by = NULL, review_notes = NULL, reviewed_at = NULL
         WHERE id = ? AND status = 'APPROVED' AND reviewed_by = ?
           AND NOT EXISTS (SELECT 1 FROM role_verification_codes WHERE request_id = ?)`
      ).bind(requestId, actorId, requestId).run();
    } catch (rollbackError) {
      console.error('Failed to restore role request after code issuance error:', rollbackError);
    }
    console.error('Failed to issue role verification code:', error);
    return errorResponse('ROLE_CODE_CREATION_FAILED', 'تعذر إصدار رمز التفعيل حالياً. بقي الطلب متاحاً لإعادة المحاولة.', 500);
  }

  await env.DB.prepare(
    `UPDATE role_requests
     SET review_notes = ?
     WHERE id = ? AND status = 'APPROVED' AND reviewed_by = ?`
  ).bind('تم اعتماد الطلب وتوليد رمز تفعيل مشفر بنجاح', requestId, actorId).run();

  await logRoleAudit(
    env.DB,
    'GENERATE_ROLE_CODE',
    actorId,
    'SYSTEM_OWNER',
    req.user_id,
    `تم اعتماد طلب الترقية لـ ${req.full_name} إلى ${ROLE_METADATA[targetRole].nameAr} وتوليد رمز التفعيل (صالح 24 ساعة)`,
    request.headers.get('CF-Connecting-IP')
  );

  return jsonResponse({
    success: true,
    message: `تم اعتماد الطلب وتوليد رمز التفعيل بنجاح`,
    code: codeDisplay,
    expiresAt,
    targetRole: ROLE_METADATA[targetRole].nameAr,
    applicantName: req.full_name,
    applicantPhone: req.phone_number,
  });
}

/**
 * Rejects a role request.
 */
export async function handleRejectRoleRequest(
  requestId: string,
  actorId: string,
  request: Request,
  env: Env
): Promise<Response> {
  const body = await request.json() as { reason?: string };
  const req = await env.DB.prepare(
    `SELECT rr.*, u.full_name FROM role_requests rr JOIN users u ON rr.user_id = u.id WHERE rr.id = ?`
  ).bind(requestId).first<{
    id: string;
    user_id: string;
    full_name: string;
    status: string;
  }>();

  if (!req) {
    return errorResponse('REQUEST_NOT_FOUND', 'طلب الترقية غير موجود', 404);
  }

  if (req.status !== 'PENDING') {
    return errorResponse('ALREADY_REVIEWED', 'تم البت في هذا الطلب مسبقاً');
  }

  const now = Date.now();
  const rejection = await env.DB.prepare(
    `UPDATE role_requests
     SET status = 'REJECTED', reviewed_by = ?, review_notes = ?, reviewed_at = ?
     WHERE id = ? AND status = 'PENDING'`
  ).bind(actorId, body.reason?.trim() || 'لم يستوفِ الشروط المطلوبة', now, requestId).run();

  if (rejection.meta?.changes !== 1) {
    return errorResponse('ALREADY_REVIEWED', 'تم البت في هذا الطلب مسبقاً');
  }

  // Revoke any orphaned, still-unused code linked to this request.
  await env.DB.prepare(
    `UPDATE role_verification_codes SET used_at = ?
     WHERE request_id = ? AND used_at IS NULL`
  ).bind(now, requestId).run();

  await logRoleAudit(
    env.DB,
    'REJECT_ROLE_REQUEST',
    actorId,
    'SYSTEM_OWNER',
    req.user_id,
    `تم رفض طلب الترقية لـ ${req.full_name}. السبب: ${body.reason || 'لم يستوفِ الشروط'}`,
    request.headers.get('CF-Connecting-IP')
  );

  return jsonResponse({
    success: true,
    message: `تم رفض الطلب بنجاح وتسجيل السبب`,
  });
}

/**
 * Returns roles metadata, definitions, permission matrices, and active counts (عرض الرتب).
 */
export async function handleGetDashboardRoles(env: Env): Promise<Response> {
  try {
    const counts = await env.DB.prepare(
      `SELECT role, COUNT(*) as count FROM users WHERE role != 'SYSTEM_OWNER' GROUP BY role`
    ).all<{ role: string; count: number }>();

    const countsMap: Record<string, number> = {};
    for (const row of counts.results || []) {
      const normalized = normalizeRole(row.role);
      countsMap[normalized] = (countsMap[normalized] || 0) + row.count;
    }

    const roles = Object.values(Role).map(role => ({
      ...ROLE_METADATA[role],
      userCount: countsMap[role] || 0,
    }));

    return jsonResponse({
      success: true,
      roles,
    });
  } catch (err: any) {
    return errorResponse('ROLES_ERROR', err?.message || 'فشل جلب قائمة الرتب', 500);
  }
}

/**
 * Returns groups overview.
 */
export async function handleGetDashboardGroups(env: Env): Promise<Response> {
  const rows = await env.DB.prepare(
    `SELECT g.id, g.name, g.type, g.description, g.academic_year_id, g.created_at,
            (SELECT COUNT(*) FROM group_members WHERE group_id = g.id AND status = 'ACTIVE') as member_count
     FROM groups g
     ORDER BY g.created_at DESC`
  ).all();

  return jsonResponse({
    success: true,
    groups: rows.results || [],
  });
}

/**
 * Returns administrative audit logs with totalCount.
 */
export async function handleGetAuditLogs(request: Request, env: Env): Promise<Response> {
  const url = new URL(request.url);
  const search = url.searchParams.get('q') || '';
  const limit = Math.min(parseInt(url.searchParams.get('limit') || '50'), 100);
  const offset = Math.max(parseInt(url.searchParams.get('offset') || '0'), 0);

  let whereClause = '';
  const filterBinds: any[] = [];
  if (search) {
    whereClause = ` WHERE action LIKE ? OR actor_id LIKE ? OR details LIKE ? OR target_user_id LIKE ?`;
    filterBinds.push(`%${search}%`, `%${search}%`, `%${search}%`, `%${search}%`);
  }

  const countRow = await env.DB.prepare(
    `SELECT COUNT(*) as total FROM role_audit_log ${whereClause}`
  ).bind(...filterBinds).first<{ total: number }>();
  const totalCount = countRow?.total || 0;

  const rows = await env.DB.prepare(
    `SELECT id, action, actor_id, actor_role, target_user_id, details, ip_address, created_at
     FROM role_audit_log
     ${whereClause}
     ORDER BY created_at DESC
     LIMIT ? OFFSET ?`
  ).bind(...filterBinds, limit, offset).all();

  return jsonResponse({
    success: true,
    logs: rows.results || [],
    totalCount,
    count: rows.results?.length || 0,
    offset,
    limit,
  });
}

/**
 * God Mode: Returns all lessons / content items across the platform with pagination and totalCount (Point 30 & 31).
 */
export async function handleGetDashboardContents(request: Request, env: Env): Promise<Response> {
  const url = new URL(request.url);
  const search = url.searchParams.get('q') || '';
  const limit = Math.min(parseInt(url.searchParams.get('limit') || '50'), 500);
  const offset = Math.max(parseInt(url.searchParams.get('offset') || '0'), 0);

  let whereClause = '';
  const filterBinds: any[] = [];
  if (search) {
    whereClause = ` WHERE c.title LIKE ? OR u.full_name LIKE ? OR c.description LIKE ?`;
    filterBinds.push(`%${search}%`, `%${search}%`, `%${search}%`);
  }

  const countRow = await env.DB.prepare(
    `SELECT COUNT(*) as total FROM contents c LEFT JOIN users u ON c.created_by = u.id ${whereClause}`
  ).bind(...filterBinds).first<{ total: number }>();
  const totalCount = countRow?.total || 0;

  const query = `
    SELECT c.id, c.group_id, c.study_date, c.subject_id, c.created_by, c.title, c.description, c.type,
           c.views_count, c.useful_count, c.is_pinned, c.created_at,
           u.full_name as author_name, g.name as group_name,
           (SELECT COUNT(*) FROM content_media WHERE content_id = c.id) as media_count
    FROM contents c
    LEFT JOIN users u ON c.created_by = u.id
    LEFT JOIN groups g ON c.group_id = g.id
    ${whereClause}
    ORDER BY c.created_at DESC
    LIMIT ? OFFSET ?
  `;
  const binds = [...filterBinds, limit, offset];

  const rows = await env.DB.prepare(query).bind(...binds).all();
  return jsonResponse({
    success: true,
    contents: rows.results || [],
    totalCount,
    count: rows.results?.length || 0,
    offset,
    limit,
  });
}

/**
 * God Mode: Returns full academic details of a single lesson with attachments (Point 30).
 */
export async function handleGetDashboardContentDetail(contentId: string, env: Env): Promise<Response> {
  const content = await env.DB.prepare(`
    SELECT c.*, u.full_name as author_name, u.phone_number as author_phone,
           g.name as group_name, COALESCE(s.name_ar, s.id) as subject_name
    FROM contents c
    LEFT JOIN users u ON c.created_by = u.id
    LEFT JOIN groups g ON c.group_id = g.id
    LEFT JOIN subjects s ON c.subject_id = s.id
    WHERE c.id = ?
  `).bind(contentId).first<any>();

  if (!content) {
    return errorResponse('CONTENT_NOT_FOUND', 'الدرس غير موجود', 404);
  }

  const mediaRows = await env.DB.prepare(`
    SELECT id, page_order, object_key, url, mime_type, file_size, checksum, is_primary, created_at
    FROM content_media
    WHERE content_id = ?
    ORDER BY page_order ASC
  `).bind(contentId).all<any>();

  const mediaList = (mediaRows.results || []).map((m: any) => {
    // Older content_media rows may have an empty object_key while url stores
    // the media_blobs ID in the legacy public media route.
    let linkedMediaId = String(m.object_key || '').trim();
    if (!linkedMediaId && m.url) {
      try {
        const mediaPath = new URL(String(m.url), 'https://tanweer.invalid').pathname;
        const pathSegments = mediaPath.split('/').filter(Boolean);
        const isInternalMediaRoute = pathSegments.length >= 4
          && pathSegments[pathSegments.length - 4] === 'api'
          && pathSegments[pathSegments.length - 2] === 'media'
          && (pathSegments[pathSegments.length - 3] === 'v1' || pathSegments[pathSegments.length - 3] === 'dashboard');
        if (isInternalMediaRoute) {
          linkedMediaId = decodeURIComponent(pathSegments[pathSegments.length - 1]);
        }
      } catch {
        // Keep the original URL below when it is not a recognized internal media route.
      }
    }

    return {
      id: m.id,
      pageOrder: m.page_order,
      objectKey: linkedMediaId || m.object_key,
      url: m.url,
      previewUrl: linkedMediaId
        ? `/api/dashboard/media/${encodeURIComponent(linkedMediaId)}`
        : (m.url || ''),
      mimeType: m.mime_type,
      fileSize: m.file_size,
      isPrimary: m.is_primary === 1,
    };
  });

  return jsonResponse({
    success: true,
    content: {
      id: content.id,
      groupId: content.group_id,
      group_id: content.group_id,
      groupName: content.group_name,
      group_name: content.group_name,
      studyDate: content.study_date,
      study_date: content.study_date,
      subjectId: content.subject_id,
      subject_id: content.subject_id,
      subjectName: content.subject_name || content.subject_id,
      subject_name: content.subject_name || content.subject_id,
      type: content.type,
      title: content.title,
      description: content.description,
      createdBy: content.created_by,
      created_by: content.created_by,
      authorName: content.author_name,
      author_name: content.author_name,
      authorPhone: content.author_phone,
      author_phone: content.author_phone,
      status: content.status,
      version: content.version,
      viewsCount: content.views_count,
      views_count: content.views_count,
      view_count: content.views_count,
      usefulCount: content.useful_count,
      useful_count: content.useful_count,
      likes_count: content.useful_count,
      isPinned: content.is_pinned === 1,
      createdAt: content.created_at,
      created_at: content.created_at,
      updatedAt: content.updated_at,
      updated_at: content.updated_at,
      media: mediaList,
    },
    media: mediaList,
  });
}

/**
 * God Mode: Serves media blob preview with owner authentication (Point 30, 33, TA-17).
 * Private, no-store cache policy to protect authenticated internal school media.
 */
export async function handleGetDashboardMedia(mediaKey: string, env: Env): Promise<Response> {
  const cleanId = mediaKey.split('.')[0].trim();
  const row = await env.DB.prepare(`
    SELECT mime_type, data FROM media_blobs WHERE id = ? LIMIT 1
  `).bind(cleanId).first<{ mime_type: string; data: ArrayBuffer | number[] | Uint8Array }>();

  if (!row || !row.data) {
    return errorResponse('NOT_FOUND', 'ملف الوسائط غير موجود', 404);
  }

  let bodyData: BodyInit;
  if (row.data instanceof ArrayBuffer) {
    bodyData = row.data;
  } else if (Array.isArray(row.data)) {
    bodyData = new Uint8Array(row.data);
  } else {
    bodyData = row.data as Uint8Array;
  }

  return new Response(bodyData, {
    status: 200,
    headers: {
      'Content-Type': row.mime_type || 'image/jpeg',
      'Cache-Control': 'private, no-store, no-cache, must-revalidate',
      'Pragma': 'no-cache',
    },
  });
}

/**
 * God Mode: Force deletes content.
 */
export async function handleDeleteDashboardContent(contentId: string, actorId: string, env: Env): Promise<Response> {
  const candidates: string[] = [];
  try {
    const mediaRows = await env.DB.prepare(
      `SELECT object_key, url FROM content_media WHERE content_id = ?`
    ).bind(contentId).all<{ object_key: string; url: string }>();
    for (const r of mediaRows.results || []) {
      if (r.object_key) candidates.push(r.object_key);
      if (r.url) {
        const match = r.url.match(/([a-zA-Z0-9_\-]+)$/);
        if (match) candidates.push(match[1].replace(/\.[a-zA-Z0-9]+$/, ''));
      }
    }
  } catch {}

  await env.DB.prepare(`DELETE FROM contents WHERE id = ?`).bind(contentId).run();
  await env.DB.prepare(`DELETE FROM content_media WHERE content_id = ?`).bind(contentId).run();
  await env.DB.prepare(`DELETE FROM content_corrections WHERE content_id = ?`).bind(contentId).run();

  await cleanupOrphanMedia(env.DB, candidates);

  await logRoleAudit(env.DB, 'OWNER_DELETE_CONTENT', actorId, 'SYSTEM_OWNER', null, `حذف إداري شامل للدرس (${contentId}) من لوحة المالك`);
  return jsonResponse({ success: true, message: 'تم حذف الدرس وتنظيف وسائطه بنجاح' });
}

/**
 * God Mode: Safe cleanup of orphan media blobs across database.
 */
export async function handleCleanupDashboardMedia(actorId: string, env: Env): Promise<Response> {
  const count = await cleanupOrphanMedia(env.DB);
  await logRoleAudit(env.DB, 'OWNER_CLEANUP_MEDIA', actorId, 'SYSTEM_OWNER', null, `تنظيف الوسائط اليتيمة: تم حذف (${count}) صورة غير مستخدمة بأمان`);
  return jsonResponse({ success: true, cleanedCount: count, message: `تم تنظيف (${count}) صورة يتيمة بنجاح دون المساس بالصور المشتركة` });
}

/**
 * God Mode: Toggles pinned state of content.
 */
export async function handleTogglePinDashboardContent(contentId: string, actorId: string, env: Env): Promise<Response> {
  const c = await env.DB.prepare(`SELECT is_pinned FROM contents WHERE id = ?`).bind(contentId).first<{ is_pinned: number }>();
  if (!c) return errorResponse('NOT_FOUND', 'الدرس غير موجود', 404);
  const newPinned = c.is_pinned ? 0 : 1;
  await env.DB.prepare(`UPDATE contents SET is_pinned = ? WHERE id = ?`).bind(newPinned, contentId).run();
  await logRoleAudit(env.DB, 'OWNER_PIN_CONTENT', actorId, 'SYSTEM_OWNER', null, `تعديل تثبيت الدرس (${contentId}) إلى: ${newPinned}`);
  return jsonResponse({ success: true, isPinned: newPinned });
}

/**
 * God Mode: Returns all homeworks across groups with pagination and totalCount (Point 31).
 */
export async function handleGetDashboardHomeworks(request: Request, env: Env): Promise<Response> {
  const url = new URL(request.url);
  const search = url.searchParams.get('q') || '';
  const limit = Math.min(parseInt(url.searchParams.get('limit') || '50'), 500);
  const offset = Math.max(parseInt(url.searchParams.get('offset') || '0'), 0);

  let whereClause = '';
  const filterBinds: any[] = [];
  if (search) {
    whereClause = ` WHERE h.title LIKE ? OR h.details LIKE ? OR u.full_name LIKE ?`;
    filterBinds.push(`%${search}%`, `%${search}%`, `%${search}%`);
  }

  const countRow = await env.DB.prepare(
    `SELECT COUNT(*) as total FROM homeworks h LEFT JOIN users u ON h.created_by = u.id ${whereClause}`
  ).bind(...filterBinds).first<{ total: number }>();
  const totalCount = countRow?.total || 0;

  const rows = await env.DB.prepare(`
    SELECT h.*, u.full_name as author_name, g.name as group_name
    FROM homeworks h
    LEFT JOIN users u ON h.created_by = u.id
    LEFT JOIN groups g ON h.group_id = g.id
    ${whereClause}
    ORDER BY h.created_at DESC LIMIT ? OFFSET ?
  `).bind(...filterBinds, limit, offset).all();

  return jsonResponse({
    success: true,
    homeworks: rows.results || [],
    totalCount,
    count: rows.results?.length || 0,
    offset,
    limit,
  });
}

/**
 * God Mode: Deletes a homework.
 */
export async function handleDeleteDashboardHomework(hwId: string, actorId: string, env: Env): Promise<Response> {
  await env.DB.prepare(`DELETE FROM homeworks WHERE id = ?`).bind(hwId).run();
  await env.DB.prepare(`DELETE FROM homework_completions WHERE homework_id = ?`).bind(hwId).run();
  try {
    await env.DB.prepare(`DELETE FROM homework_media WHERE homework_id = ?`).bind(hwId).run();
  } catch (e) {}
  await logRoleAudit(env.DB, 'OWNER_DELETE_HOMEWORK', actorId, 'SYSTEM_OWNER', null, `حذف الواجب (${hwId}) من لوحة المالك`);
  return jsonResponse({ success: true, message: 'تم حذف الواجب بنجاح' });
}

/**
 * God Mode: Returns homework details and attached images/media (D-06).
 */
export async function handleGetDashboardHomeworkDetail(homeworkId: string, env: Env): Promise<Response> {
  const hw = await env.DB.prepare(`
    SELECT h.*, u.full_name as author_name, u.phone_number as author_phone,
           g.name as group_name, COALESCE(s.name_ar, s.id) as subject_name
    FROM homeworks h
    LEFT JOIN users u ON h.created_by = u.id
    LEFT JOIN groups g ON h.group_id = g.id
    LEFT JOIN subjects s ON h.subject_id = s.id
    WHERE h.id = ?
  `).bind(homeworkId).first<any>();

  if (!hw) {
    return errorResponse('HOMEWORK_NOT_FOUND', 'الواجب المدرسي غير موجود', 404);
  }

  let mediaList: any[] = [];
  try {
    const mediaRows = await env.DB.prepare(`
      SELECT id, media_id, url, page_order, created_at
      FROM homework_media
      WHERE homework_id = ?
      ORDER BY page_order ASC
    `).bind(homeworkId).all<any>();

    mediaList = (mediaRows.results || []).map((m: any) => ({
      id: m.id,
      mediaId: m.media_id,
      url: m.url,
      previewUrl: `/api/dashboard/media/${m.media_id || m.id}`,
      pageOrder: m.page_order,
      createdAt: m.created_at,
    }));
  } catch (e) {
    // If homework_media table doesn't exist
  }

  return jsonResponse({
    success: true,
    homework: {
      ...hw,
      media: mediaList,
    },
    media: mediaList,
  });
}

/**
 * God Mode: Returns all exams across groups with pagination and totalCount (Point 31, D-05).
 */
export async function handleGetDashboardExams(request: Request, env: Env): Promise<Response> {
  const url = new URL(request.url);
  const search = url.searchParams.get('q') || '';
  const limit = Math.min(parseInt(url.searchParams.get('limit') || '50'), 500);
  const offset = Math.max(parseInt(url.searchParams.get('offset') || '0'), 0);

  let whereClause = '';
  const filterBinds: any[] = [];
  if (search) {
    whereClause = ` WHERE e.title LIKE ? OR e.required_chapters LIKE ? OR e.notes LIKE ? OR u.full_name LIKE ?`;
    filterBinds.push(`%${search}%`, `%${search}%`, `%${search}%`, `%${search}%`);
  }

  const countRow = await env.DB.prepare(
    `SELECT COUNT(*) as total FROM exams e LEFT JOIN users u ON e.created_by = u.id ${whereClause}`
  ).bind(...filterBinds).first<{ total: number }>();
  const totalCount = countRow?.total || 0;

  const rows = await env.DB.prepare(`
    SELECT e.*, u.full_name as author_name, g.name as group_name, COALESCE(s.name_ar, s.id) as subject_name
    FROM exams e
    LEFT JOIN users u ON e.created_by = u.id
    LEFT JOIN groups g ON e.group_id = g.id
    LEFT JOIN subjects s ON e.subject_id = s.id
    ${whereClause}
    ORDER BY e.created_at DESC LIMIT ? OFFSET ?
  `).bind(...filterBinds, limit, offset).all();

  return jsonResponse({
    success: true,
    exams: rows.results || [],
    totalCount,
    count: rows.results?.length || 0,
    offset,
    limit,
  });
}

/**
 * God Mode: Deletes an exam.
 */
export async function handleDeleteDashboardExam(examId: string, actorId: string, env: Env): Promise<Response> {
  await env.DB.prepare(`DELETE FROM exams WHERE id = ?`).bind(examId).run();
  await logRoleAudit(env.DB, 'OWNER_DELETE_EXAM', actorId, 'SYSTEM_OWNER', null, `حذف الاختبار (${examId}) من لوحة المالك`);
  return jsonResponse({ success: true, message: 'تم حذف الاختبار بنجاح' });
}

/**
 * God Mode: Returns all events across groups with pagination and totalCount (Point 31).
 */
export async function handleGetDashboardEvents(request: Request, env: Env): Promise<Response> {
  const url = new URL(request.url);
  const search = url.searchParams.get('q') || '';
  const limit = Math.min(parseInt(url.searchParams.get('limit') || '50'), 500);
  const offset = Math.max(parseInt(url.searchParams.get('offset') || '0'), 0);

  let whereClause = '';
  const filterBinds: any[] = [];
  if (search) {
    whereClause = ` WHERE ev.title LIKE ? OR ev.description LIKE ? OR u.full_name LIKE ?`;
    filterBinds.push(`%${search}%`, `%${search}%`, `%${search}%`);
  }

  const countRow = await env.DB.prepare(
    `SELECT COUNT(*) as total FROM events ev LEFT JOIN users u ON ev.created_by = u.id ${whereClause}`
  ).bind(...filterBinds).first<{ total: number }>();
  const totalCount = countRow?.total || 0;

  const rows = await env.DB.prepare(`
    SELECT ev.*, u.full_name as author_name, g.name as group_name
    FROM events ev
    LEFT JOIN users u ON ev.created_by = u.id
    LEFT JOIN groups g ON ev.group_id = g.id
    ${whereClause}
    ORDER BY ev.created_at DESC LIMIT ? OFFSET ?
  `).bind(...filterBinds, limit, offset).all();

  return jsonResponse({
    success: true,
    events: rows.results || [],
    totalCount,
    count: rows.results?.length || 0,
    offset,
    limit,
  });
}

/**
 * God Mode: Deletes an event.
 */
export async function handleDeleteDashboardEvent(eventId: string, actorId: string, env: Env): Promise<Response> {
  await env.DB.prepare(`DELETE FROM events WHERE id = ?`).bind(eventId).run();
  await logRoleAudit(env.DB, 'OWNER_DELETE_EVENT', actorId, 'SYSTEM_OWNER', null, `حذف الفعالية (${eventId}) من لوحة المالك`);
  return jsonResponse({ success: true, message: 'تم حذف الفعالية بنجاح' });
}

/**
 * God Mode: Returns all issues / Q&A with pagination and totalCount (Point 31).
 */
export async function handleGetDashboardIssues(request: Request, env: Env): Promise<Response> {
  const url = new URL(request.url);
  const search = url.searchParams.get('q') || '';
  const limit = Math.min(parseInt(url.searchParams.get('limit') || '50'), 500);
  const offset = Math.max(parseInt(url.searchParams.get('offset') || '0'), 0);

  let whereClause = '';
  const filterBinds: any[] = [];
  if (search) {
    whereClause = ` WHERE i.title LIKE ? OR i.description LIKE ? OR u.full_name LIKE ?`;
    filterBinds.push(`%${search}%`, `%${search}%`, `%${search}%`);
  }

  const countRow = await env.DB.prepare(
    `SELECT COUNT(*) as total FROM issues i LEFT JOIN users u ON i.created_by = u.id ${whereClause}`
  ).bind(...filterBinds).first<{ total: number }>();
  const totalCount = countRow?.total || 0;

  const rows = await env.DB.prepare(`
    SELECT i.*, u.full_name as author_name, g.name as group_name,
           (SELECT COUNT(*) FROM issue_comments WHERE issue_id = i.id) as comments_count
    FROM issues i
    LEFT JOIN users u ON i.created_by = u.id
    LEFT JOIN groups g ON i.group_id = g.id
    ${whereClause}
    ORDER BY i.created_at DESC LIMIT ? OFFSET ?
  `).bind(...filterBinds, limit, offset).all();

  return jsonResponse({
    success: true,
    issues: rows.results || [],
    totalCount,
    count: rows.results?.length || 0,
    offset,
    limit,
  });
}

/**
 * God Mode: Deletes an issue and its comments.
 */
export async function handleDeleteDashboardIssue(issueId: string, actorId: string, env: Env): Promise<Response> {
  await env.DB.prepare(`DELETE FROM issues WHERE id = ?`).bind(issueId).run();
  await env.DB.prepare(`DELETE FROM issue_comments WHERE issue_id = ?`).bind(issueId).run();
  await logRoleAudit(env.DB, 'OWNER_DELETE_ISSUE', actorId, 'SYSTEM_OWNER', null, `حذف السؤال (${issueId}) من لوحة المالك`);
  return jsonResponse({ success: true, message: 'تم حذف السؤال بنجاح' });
}

/**
 * God Mode: Returns active schedules across groups.
 */
export async function handleGetDashboardSchedules(env: Env, request?: Request): Promise<Response> {
  const url = request ? new URL(request.url) : null;
  const groupId = url?.searchParams.get('groupId') || '';

  const whereClause = groupId ? 'WHERE sv.is_active = 1 AND sv.group_id = ?' : 'WHERE sv.is_active = 1';
  const binds = groupId ? [groupId] : [];

  const rows = await env.DB.prepare(`
    SELECT sv.id, sv.group_id, sv.version_number, sv.valid_from, sv.is_active, sv.created_at, sv.created_by,
           g.name as group_name, u.full_name as author_name,
           (SELECT COUNT(*) FROM schedule_slots WHERE version_id = sv.id) as slots_count
    FROM schedule_versions sv
    LEFT JOIN groups g ON sv.group_id = g.id
    LEFT JOIN users u ON sv.created_by = u.id
    ${whereClause}
    ORDER BY sv.group_id ASC
  `).bind(...binds).all<any>();

  let slots: any[] = [];
  if (groupId && rows.results && rows.results.length > 0) {
    const versionId = rows.results[0].id;
    const slotRows = await env.DB.prepare(`
      SELECT ss.*, COALESCE(s.name_ar, s.id) as subject_name, s.color_hex, s.icon
      FROM schedule_slots ss
      LEFT JOIN subjects s ON ss.subject_id = s.id
      WHERE ss.version_id = ?
      ORDER BY ss.day_of_week ASC, ss.slot_order ASC
    `).bind(versionId).all();
    slots = slotRows.results || [];
  }

  return jsonResponse({ success: true, schedules: rows.results || [], slots });
}

/**
 * God Mode: Resets / purges a schedule for a group.
 */
export async function handleResetDashboardSchedule(groupId: string, actorId: string, env: Env): Promise<Response> {
  const versions = await env.DB.prepare(`SELECT id FROM schedule_versions WHERE group_id = ?`).bind(groupId).all<{ id: string }>();
  for (const v of versions.results || []) {
    await env.DB.prepare(`DELETE FROM schedule_slots WHERE version_id = ?`).bind(v.id).run();
  }
  await env.DB.prepare(`DELETE FROM schedule_versions WHERE group_id = ?`).bind(groupId).run();
  await env.DB.prepare(`DELETE FROM schedule_proposals WHERE group_id = ?`).bind(groupId).run();
  await logRoleAudit(env.DB, 'OWNER_RESET_SCHEDULE', actorId, 'SYSTEM_OWNER', null, `تصفير وإعادة تعيين جدول المجموعة (${groupId}) بالكامل`);
  return jsonResponse({ success: true, message: 'تمت إعادة تعيين جدول الشعبة بنجاح' });
}

/**
 * God Mode: Returns community decisions across groups.
 */
export async function handleGetDashboardDecisions(env: Env): Promise<Response> {
  const rows = await env.DB.prepare(`
    SELECT cd.*, g.name as group_name, COALESCE(u.full_name, cd.requester_name) as creator_name
    FROM community_decisions cd
    LEFT JOIN groups g ON cd.group_id = g.id
    LEFT JOIN users u ON cd.requested_by = u.id
    ORDER BY cd.created_at DESC LIMIT 100
  `).all();
  return jsonResponse({ success: true, decisions: rows.results || [] });
}

/**
 * God Mode: Force applies a community decision.
 */
export async function handleApplyDashboardDecision(decisionId: string, actorId: string, env: Env): Promise<Response> {
  const decision = await env.DB.prepare(
    `SELECT * FROM community_decisions WHERE id = ?`
  ).bind(decisionId).first<{
    id: string;
    group_id: string;
    request_type: string;
    target_id: string;
    status: string;
  }>();

  if (!decision) {
    return errorResponse('DECISION_NOT_FOUND', 'القرار الجماعي غير موجود', 404);
  }

  if (decision.status !== 'PENDING') {
    return errorResponse('DECISION_ALREADY_RESOLVED', `لا يمكن تطبيق هذا القرار لأنه محسوم مسبقاً بحالة (${decision.status})`, 400);
  }

  const result = await applyDecisionExecution(
    decisionId,
    decision.request_type,
    decision.target_id,
    decision.group_id,
    actorId,
    env
  );

  if (!result.success) {
    return errorResponse('EXECUTION_FAILED', result.message || 'فشل تطبيق القرار البرمجي في قاعدة البيانات', 500);
  }

  await logRoleAudit(
    env.DB,
    'OWNER_APPLY_DECISION',
    actorId,
    'SYSTEM_OWNER',
    null,
    `تنفيذ وتطبيق القرار الجماعي (${decisionId} - ${decision.request_type}) يدوياً وبأثر فوري من لوحة المالك`
  );

  return jsonResponse({
    success: true,
    message: result.message || 'تم تطبيق القرار وتنفيذ أثره الفعلي على قاعدة البيانات بنجاح ✅',
  });
}

/**
 * God Mode: Force rejects a community decision.
 */
export async function handleRejectDashboardDecision(decisionId: string, actorId: string, env: Env): Promise<Response> {
  const decision = await env.DB.prepare(
    `SELECT * FROM community_decisions WHERE id = ?`
  ).bind(decisionId).first<{ id: string; status: string; request_type: string }>();

  if (!decision) {
    return errorResponse('DECISION_NOT_FOUND', 'القرار الجماعي غير موجود', 404);
  }

  if (decision.status !== 'PENDING') {
    return errorResponse('DECISION_ALREADY_RESOLVED', `لا يمكن رفض هذا القرار لأنه محسوم مسبقاً بحالة (${decision.status})`, 400);
  }

  const now = Date.now();
  await env.DB.prepare(`UPDATE community_decisions SET status = 'REJECTED', applied_at = ?, applied_by = ? WHERE id = ?`).bind(now, actorId, decisionId).run();
  await logRoleAudit(env.DB, 'OWNER_REJECT_DECISION', actorId, 'SYSTEM_OWNER', null, `رفض وإغلاق القرار الجماعي (${decisionId}) يدوياً من لوحة المالك`);
  return jsonResponse({ success: true, message: 'تم رفض وإغلاق القرار بنجاح ❌' });
}

/**
 * God Mode: Returns recent chat messages across all groups with pagination and totalCount (Point 31, D-03).
 */
export async function handleGetDashboardChatMessages(request: Request, env: Env): Promise<Response> {
  const url = new URL(request.url);
  const search = url.searchParams.get('q') || '';
  const groupId = url.searchParams.get('groupId') || '';
  const limit = Math.min(parseInt(url.searchParams.get('limit') || '50'), 500);
  const offset = Math.max(parseInt(url.searchParams.get('offset') || '0'), 0);
  const order = url.searchParams.get('order')?.toUpperCase() === 'DESC' ? 'DESC' : 'ASC';

  const whereConditions: string[] = [];
  const filterBinds: any[] = [];

  if (groupId) {
    whereConditions.push('cm.group_id = ?');
    filterBinds.push(groupId);
  }
  if (search) {
    whereConditions.push('(cm.text LIKE ? OR cm.sender_name LIKE ? OR u.full_name LIKE ?)');
    filterBinds.push(`%${search}%`, `%${search}%`, `%${search}%`);
  }

  const whereClause = whereConditions.length > 0 ? ` WHERE ${whereConditions.join(' AND ')}` : '';

  const countRow = await env.DB.prepare(
    `SELECT COUNT(*) as total FROM chat_messages cm LEFT JOIN users u ON cm.sender_id = u.id ${whereClause}`
  ).bind(...filterBinds).first<{ total: number }>();
  const totalCount = countRow?.total || 0;

  const rows = await env.DB.prepare(`
    SELECT cm.id, cm.group_id, cm.sender_id, cm.sender_id as user_id,
           cm.text as content, cm.text as message, cm.text,
           cm.sender_name, cm.sender_grade_section,
           cm.timestamp as created_at, cm.timestamp,
           COALESCE(u.full_name, cm.sender_name) as full_name,
           COALESCE(u.full_name, cm.sender_name) as user_name,
           u.phone_number, u.role, g.name as group_name
    FROM chat_messages cm
    LEFT JOIN users u ON cm.sender_id = u.id
    LEFT JOIN groups g ON cm.group_id = g.id
    ${whereClause}
    ORDER BY cm.timestamp ${order} LIMIT ? OFFSET ?
  `).bind(...filterBinds, limit, offset).all();

  return jsonResponse({
    success: true,
    messages: rows.results || [],
    totalCount,
    count: rows.results?.length || 0,
    offset,
    limit,
    groupId: groupId || null,
  });
}

/**
 * God Mode: Deletes a chat message.
 */
export async function handleDeleteDashboardChatMessage(msgId: string, actorId: string, env: Env): Promise<Response> {
  await env.DB.prepare(`DELETE FROM chat_messages WHERE id = ?`).bind(msgId).run();
  await logRoleAudit(env.DB, 'OWNER_DELETE_CHAT_MSG', actorId, 'SYSTEM_OWNER', null, `حذف رسالة الشات (${msgId}) من لوحة المالك`);
  return jsonResponse({ success: true, message: 'تم حذف الرسالة بنجاح' });
}

/**
 * God Mode: Returns content corrections.
 */
export async function handleGetDashboardCorrections(env: Env): Promise<Response> {
  const rows = await env.DB.prepare(`
    SELECT cc.*, c.title as content_title, u.full_name as author_name, g.name as group_name
    FROM content_corrections cc
    LEFT JOIN contents c ON cc.content_id = c.id
    LEFT JOIN users u ON cc.user_id = u.id
    LEFT JOIN groups g ON cc.group_id = g.id
    ORDER BY cc.created_at DESC LIMIT 100
  `).all();
  return jsonResponse({ success: true, corrections: rows.results || [] });
}

/**
 * Phase 1: Preview Purge Statistics (Point 34, TA-15, D-01).
 * Supports both (request, actorId, env) for API calls with secret validation
 * and (actorId, env) for test suite compatibility.
 */
export async function handlePreviewPurge(
  requestOrActorId: Request | string,
  actorIdOrEnv: string | Env,
  maybeEnv?: Env
): Promise<Response> {
  let request: Request | null = null;
  let actorId = 'SYSTEM_OWNER';
  let env: Env;

  if (typeof requestOrActorId === 'string') {
    actorId = requestOrActorId;
    env = actorIdOrEnv as Env;
  } else {
    request = requestOrActorId;
    actorId = actorIdOrEnv as string;
    env = maybeEnv!;
  }

  // When called via HTTP request, strictly enforce owner secret verification (D-01)
  if (request) {
    let secret = '';
    try {
      const cloned = request.clone();
      const body = await cloned.json() as { secret?: string };
      secret = (body.secret || '').trim();
    } catch {}

    const ownerSecret = env.TANWEER_OWNER_SECRET;
    if (!ownerSecret || !secret || secret !== ownerSecret) {
      return errorResponse('INVALID_SECRET', 'مفتاح مالك المنظومة السري غير صحيح، تم إلغاء المعاينة فوراً', 403);
    }
  }

  const [
    contents, contentMedia, usefulVotes, userBookmarks, userNotes, votes,
    deletionRequests, correctionRequests, contentCorrections,
    homeworks, homeworkMedia, homeworkCompletions,
    exams, examCompletions,
    events,
    issues, issueComments,
    chatMessages, mediaBlobs,
    scheduleSlots, scheduleVersions, scheduleProposals, scheduleProposalVotes,
    communityDecisions, communityVotes,
    roleVerificationTokens, roleVerificationCodes, roleRequests, teacherAssignments,
    sessions, devices,
    nonOwnerGroupMembers, nonOwnerUsers,
    ownerUsers, ownerMemberships, systemSettingsCount
  ] = await Promise.all([
    env.DB.prepare(`SELECT COUNT(*) as c FROM contents`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM content_media`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM content_useful_votes`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM user_bookmarks`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM user_notes`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM votes`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM deletion_requests`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM correction_requests`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM content_corrections`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM homeworks`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM homework_media`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM homework_completions`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM exams`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM exam_completions`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM events`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM issues`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM issue_comments`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM chat_messages`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM media_blobs`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM schedule_slots`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM schedule_versions`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM schedule_proposals`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM schedule_proposal_votes`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM community_decisions`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM community_votes`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM role_verification_tokens`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM role_verification_codes`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM role_requests`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM teacher_assignments`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM sessions`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM devices`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM group_members WHERE user_id NOT IN (SELECT id FROM users WHERE role = 'SYSTEM_OWNER')`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM users WHERE role != 'SYSTEM_OWNER'`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM users WHERE role = 'SYSTEM_OWNER'`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM group_members WHERE user_id IN (SELECT id FROM users WHERE role = 'SYSTEM_OWNER')`).first<{ c: number }>(),
    env.DB.prepare(`SELECT COUNT(*) as c FROM system_settings`).first<{ c: number }>(),
  ]);

  const counts: Record<string, number> = {
    contents: contents?.c || 0,
    contentMedia: contentMedia?.c || 0,
    contentUsefulVotes: usefulVotes?.c || 0,
    userBookmarks: userBookmarks?.c || 0,
    userNotes: userNotes?.c || 0,
    votes: votes?.c || 0,
    deletionRequests: deletionRequests?.c || 0,
    correctionRequests: correctionRequests?.c || 0,
    contentCorrections: contentCorrections?.c || 0,
    homeworks: homeworks?.c || 0,
    homeworkMedia: homeworkMedia?.c || 0,
    homeworkCompletions: homeworkCompletions?.c || 0,
    exams: exams?.c || 0,
    examCompletions: examCompletions?.c || 0,
    events: events?.c || 0,
    issues: issues?.c || 0,
    issueComments: issueComments?.c || 0,
    chatMessages: chatMessages?.c || 0,
    mediaBlobs: mediaBlobs?.c || 0,
    scheduleSlots: scheduleSlots?.c || 0,
    scheduleVersions: scheduleVersions?.c || 0,
    scheduleProposals: scheduleProposals?.c || 0,
    scheduleProposalVotes: scheduleProposalVotes?.c || 0,
    communityDecisions: communityDecisions?.c || 0,
    communityVotes: communityVotes?.c || 0,
    roleVerificationTokens: roleVerificationTokens?.c || 0,
    roleVerificationCodes: roleVerificationCodes?.c || 0,
    roleRequests: roleRequests?.c || 0,
    teacherAssignments: teacherAssignments?.c || 0,
    sessions: sessions?.c || 0,
    devices: devices?.c || 0,
    nonOwnerUsers: nonOwnerUsers?.c || 0,
    nonOwnerGroupMembers: nonOwnerGroupMembers?.c || 0,
  };

  const fullyPurgedTables = [
    { table: 'contents', count: contents?.c || 0 },
    { table: 'content_media', count: contentMedia?.c || 0 },
    { table: 'content_useful_votes', count: usefulVotes?.c || 0 },
    { table: 'user_bookmarks', count: userBookmarks?.c || 0 },
    { table: 'user_notes', count: userNotes?.c || 0 },
    { table: 'votes', count: votes?.c || 0 },
    { table: 'deletion_requests', count: deletionRequests?.c || 0 },
    { table: 'correction_requests', count: correctionRequests?.c || 0 },
    { table: 'content_corrections', count: contentCorrections?.c || 0 },
    { table: 'homeworks', count: homeworks?.c || 0 },
    { table: 'homework_media', count: homeworkMedia?.c || 0 },
    { table: 'homework_completions', count: homeworkCompletions?.c || 0 },
    { table: 'exams', count: exams?.c || 0 },
    { table: 'exam_completions', count: examCompletions?.c || 0 },
    { table: 'events', count: events?.c || 0 },
    { table: 'issues', count: issues?.c || 0 },
    { table: 'issue_comments', count: issueComments?.c || 0 },
    { table: 'chat_messages', count: chatMessages?.c || 0 },
    { table: 'media_blobs', count: mediaBlobs?.c || 0 },
    { table: 'schedule_slots', count: scheduleSlots?.c || 0 },
    { table: 'schedule_versions', count: scheduleVersions?.c || 0 },
    { table: 'schedule_proposals', count: scheduleProposals?.c || 0 },
    { table: 'schedule_proposal_votes', count: scheduleProposalVotes?.c || 0 },
    { table: 'community_decisions', count: communityDecisions?.c || 0 },
    { table: 'community_votes', count: communityVotes?.c || 0 },
    { table: 'role_verification_tokens', count: roleVerificationTokens?.c || 0 },
    { table: 'role_verification_codes', count: roleVerificationCodes?.c || 0 },
    { table: 'role_requests', count: roleRequests?.c || 0 },
    { table: 'teacher_assignments', count: teacherAssignments?.c || 0 },
    { table: 'sessions', count: sessions?.c || 0 },
    { table: 'devices', count: devices?.c || 0 },
  ];

  const partiallyPurgedTables = [
    {
      table: 'users',
      purgedCount: nonOwnerUsers?.c || 0,
      retainedCount: ownerUsers?.c || 0,
      policy: 'حذف جميع المستخدمين والطلاب والمعلمين مع استثناء وحفظ حساب مالك المنظومة (SYSTEM_OWNER) بالكامل'
    },
    {
      table: 'group_members',
      purgedCount: nonOwnerGroupMembers?.c || 0,
      retainedCount: ownerMemberships?.c || 0,
      policy: 'حذف جميع عضويات الشعب والمجموعات مع استثناء وحفظ عضويات مالك المنظومة'
    }
  ];

  const preservedTables = [
    {
      table: 'system_settings',
      action: 'تدوير مفتاح data_generation ذرياً وتحديثه مع الاحتفاظ بتهيئة النظام',
      totalRecords: systemSettingsCount?.c || 0
    }
  ];

  const totalRecords = Object.values(counts).reduce((a, b) => a + b, 0);
  const nextGeneration = `gen_${Date.now()}_candidate`;

  return jsonResponse({
    success: true,
    preview: counts,
    counts,
    fullyPurgedTables,
    partiallyPurgedTables,
    preservedTables,
    totalRecords,
    nextGeneration,
    message: 'تم حصر السجلات الجاهزة للتصفير بدقة وتصنيف نطاق الحذف والاستثناءات. للتأكيد النهائي يلزم إدخال المفتاح السري وكتابة YES صراحة.',
  });
}

/**
 * Phase 2: Execute Complete Data Purge and Rotate data_generation Atomically (Point 34, TA-11, TA-15, TA-22).
 */
export async function handleExecutePurge(request: Request, actorId: string, env: Env): Promise<Response> {
  const body = await request.json() as { secret?: string; confirmationText?: string; confirmation?: string };

  const ownerSecret = env.TANWEER_OWNER_SECRET;
  if (!ownerSecret || body.secret !== ownerSecret) {
    return errorResponse('INVALID_SECRET', 'مفتاح مالك المنظومة السري غير صحيح، تم إلغاء العملية فوراً', 403);
  }

  const confirmation = (body.confirmationText || body.confirmation || '').trim();
  if (confirmation !== 'YES') {
    return errorResponse('CONFIRMATION_REQUIRED', 'يرجى كتابة كلمة "YES" بحروف كبيرة لتأكيد التصفير الكلي النهائي', 400);
  }

  // Pre-generate new data generation id for atomic inclusion in batch
  const newGeneration = `gen_${Date.now()}_${generateId('g')}`;
  const now = Date.now();

  // Atomic cascading execution in sequence including data_generation rotation (TA-11, TA-15, TA-22)
  const purgeStatements = [
    // Content-related auxiliary tables
    env.DB.prepare(`DELETE FROM content_useful_votes`),
    env.DB.prepare(`DELETE FROM user_bookmarks`),
    env.DB.prepare(`DELETE FROM user_notes`),
    env.DB.prepare(`DELETE FROM votes`),
    env.DB.prepare(`DELETE FROM deletion_requests`),
    env.DB.prepare(`DELETE FROM correction_requests`),
    env.DB.prepare(`DELETE FROM content_corrections`),
    env.DB.prepare(`DELETE FROM content_media`),
    env.DB.prepare(`DELETE FROM contents`),
    // Homework-related tables
    env.DB.prepare(`DELETE FROM homework_completions`),
    env.DB.prepare(`DELETE FROM homework_media`),
    env.DB.prepare(`DELETE FROM homeworks`),
    // Exam-related tables
    env.DB.prepare(`DELETE FROM exam_completions`),
    env.DB.prepare(`DELETE FROM exams`),
    // Event-related tables
    env.DB.prepare(`DELETE FROM events`),
    // Issue-related tables
    env.DB.prepare(`DELETE FROM issue_comments`),
    env.DB.prepare(`DELETE FROM issues`),
    // Chat & Media
    env.DB.prepare(`DELETE FROM chat_messages`),
    env.DB.prepare(`DELETE FROM media_blobs`),
    // Schedule & Community Decisions
    env.DB.prepare(`DELETE FROM schedule_slots`),
    env.DB.prepare(`DELETE FROM schedule_proposal_votes`),
    env.DB.prepare(`DELETE FROM schedule_proposals`),
    env.DB.prepare(`DELETE FROM schedule_versions`),
    env.DB.prepare(`DELETE FROM community_votes`),
    env.DB.prepare(`DELETE FROM community_decisions`),
    // Role requests & verification tokens
    env.DB.prepare(`DELETE FROM role_verification_tokens`),
    env.DB.prepare(`DELETE FROM role_verification_codes`),
    env.DB.prepare(`DELETE FROM role_requests`),
    env.DB.prepare(`DELETE FROM teacher_assignments`),
    // Sessions & Devices
    env.DB.prepare(`DELETE FROM sessions`),
    env.DB.prepare(`DELETE FROM devices`),
    // Group memberships & users (partial purge: non-owner users only)
    env.DB.prepare(`DELETE FROM group_members WHERE user_id NOT IN (SELECT id FROM users WHERE role = 'SYSTEM_OWNER')`),
    env.DB.prepare(`DELETE FROM users WHERE role != 'SYSTEM_OWNER'`),
    // TA-11: Atomic rotation of data_generation inside the exact same batch
    env.DB.prepare(`
      INSERT INTO system_settings (key, value, updated_at)
      VALUES ('data_generation', ?, ?)
      ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at
    `).bind(newGeneration, now),
  ];

  if (typeof env.DB.batch === 'function') {
    await env.DB.batch(purgeStatements);
  } else {
    for (const stmt of purgeStatements) {
      await stmt.run();
    }
  }

  await logRoleAudit(
    env.DB,
    'SYSTEM_PURGE_EXECUTED',
    actorId,
    'SYSTEM_OWNER',
    null,
    `تم تنفيذ التصفير الكلي والشامل لمنظومة تنوير وتدوير جيل البيانات إلى (${newGeneration}) ذرياً`
  );

  const fullyPurged = [
    'content_useful_votes', 'user_bookmarks', 'user_notes', 'votes',
    'deletion_requests', 'correction_requests', 'content_corrections',
    'content_media', 'contents', 'homework_completions', 'homework_media',
    'homeworks', 'exam_completions', 'exams', 'events', 'issue_comments',
    'issues', 'chat_messages', 'media_blobs', 'schedule_slots',
    'schedule_proposal_votes', 'schedule_proposals', 'schedule_versions',
    'community_votes', 'community_decisions', 'role_verification_tokens',
    'role_verification_codes', 'role_requests', 'teacher_assignments',
    'sessions', 'devices'
  ];

  const partiallyPurged = [
    { table: 'users', criteria: 'حذف جميع المستخدمين والطلاب والمعلمين مع استثناء وحفظ حساب مالك المنظومة (SYSTEM_OWNER) بالكامل' },
    { table: 'group_members', criteria: 'حذف جميع عضويات الشعب والمجموعات مع استثناء وحفظ عضويات مالك المنظومة' }
  ];

  const preserved = [
    { table: 'system_settings', action: 'تدوير مفتاح data_generation إلى الجيل الجديد ذرياً والاحتفاظ بإعدادات النظام الأخرى' }
  ];

  return jsonResponse({
    success: true,
    message: 'تم تصفير المنظومة وتدوير جيل البيانات بنجاح 🔄. تم إفراغ الجداول المحددة بالكامل وتصفية المستخدمين غير المالكين وتدوير الجيل ذرياً.',
    newGeneration,
    tablesPurged: fullyPurged, // For backward compatibility
    fullyPurgedTables: fullyPurged,
    partiallyPurgedTables: partiallyPurged,
    preservedTables: preserved,
    summary: {
      fullyPurgedCount: fullyPurged.length,
      partiallyPurgedCount: partiallyPurged.length,
      preservedCount: preserved.length,
    }
  });
}

/**
 * God Mode: Holidays management (Point 35).
 */
export async function handleDashboardGetHolidays(env: Env): Promise<Response> {
  const rows = await env.DB.prepare(`
    SELECT e.*, u.full_name as author_name, g.name as group_name
    FROM events e
    LEFT JOIN users u ON e.created_by = u.id
    LEFT JOIN groups g ON e.group_id = g.id
    WHERE e.category = 'HOLIDAY'
    ORDER BY e.event_date DESC
  `).all();
  return jsonResponse({ success: true, holidays: rows.results || [] });
}

export async function handleDashboardCreateHoliday(
  request: Request,
  actorId: string,
  env: Env
): Promise<Response> {
  const body = await request.json() as {
    title?: string;
    eventDate?: string;
    date?: string;
    description?: string;
    reason?: string;
    isSchoolWide?: boolean;
    groupId?: string;
  };

  const title = (body.title || '').trim();
  const eventDate = (body.eventDate || body.date || '').trim();
  const description = (body.description || body.reason || '').trim();

  if (!title || !eventDate) {
    return errorResponse('INVALID_INPUT', 'يرجى إدخال اسم الإجازة وتاريخها');
  }

  // TA-27: Strict ISO date validation for holiday creation from dashboard
  if (!isValidIsoDate(eventDate)) {
    return errorResponse('INVALID_INPUT', 'تاريخ الإجازة غير صالح، يرجى إدخال تاريخ تقويمي صحيح بصيغة YYYY-MM-DD');
  }

  if (!description) {
    return errorResponse('INVALID_INPUT', 'يرجى توضيح سبب الإجازة المدرسية في حقل الوصف');
  }

  const isSchoolWide = body.isSchoolWide ?? (body.groupId === 'all' || !body.groupId);
  const groupId = (isSchoolWide || body.groupId === 'all' || !body.groupId) ? 'all' : body.groupId;
  const id = generateId('evt');

  await env.DB.prepare(`
    INSERT INTO events (id, group_id, event_date, time_str, title, description, category, location, is_official, created_by, created_at)
    VALUES (?, ?, ?, null, ?, ?, 'HOLIDAY', null, 1, ?, ?)
  `).bind(
    id,
    groupId,
    eventDate,
    title,
    description,
    actorId,
    Date.now()
  ).run();

  await logRoleAudit(
    env.DB,
    'CREATE_OFFICIAL_HOLIDAY',
    actorId,
    'SYSTEM_OWNER',
    null,
    `تسجيل إجازة مدرسية رسمية: (${title}) بتاريخ (${eventDate}) - النطاق: ${groupId}`
  );

  return jsonResponse({
    success: true,
    message: 'تم تسجيل الإجازة المدرسية المعتمدة بنجاح 🌴',
    id,
    eventId: id,
    event: {
      id,
      title,
      eventDate,
      description,
      groupId,
      isSchoolWide,
    }
  });
}

export async function handleDashboardDeleteHoliday(
  holidayId: string,
  actorId: string,
  env: Env
): Promise<Response> {
  await env.DB.prepare(`DELETE FROM events WHERE id = ? AND category = 'HOLIDAY'`).bind(holidayId).run();
  await logRoleAudit(
    env.DB,
    'DELETE_OFFICIAL_HOLIDAY',
    actorId,
    'SYSTEM_OWNER',
    null,
    `إلغاء الإجازة المدرسية (${holidayId})`
  );
  return jsonResponse({ success: true, message: 'تم حذف الإجازة المدرسية بنجاح' });
}

/**
 * God Mode: Direct SQL console executor for the Owner.
 */
export async function handleExecuteSql(request: Request, actorId: string, env: Env): Promise<Response> {
  const body = await request.json() as { query?: string };
  if (!body.query || !body.query.trim()) {
    return errorResponse('INVALID_INPUT', 'يرجى كتابة استعلام SQL للتنفيذ');
  }

  const query = body.query.trim();

  try {
    const isSelect = /^SELECT\s+/i.test(query) || /^PRAGMA\s+/i.test(query);
    if (isSelect) {
      const results = await env.DB.prepare(query).all();
      return jsonResponse({
        success: true,
        type: 'SELECT',
        rowCount: results.results?.length || 0,
        data: results.results || [],
      });
    } else {
      const res = await env.DB.prepare(query).run();
      await logRoleAudit(env.DB, 'OWNER_SQL_EXECUTE', actorId, 'SYSTEM_OWNER', null, `تنفيذ استعلام SQL مباشر: ${query.slice(0, 100)}`);
      return jsonResponse({
        success: true,
        type: 'MUTATION',
        meta: res.meta,
        message: 'تم تنفيذ الاستعلام بنجاح',
      });
    }
  } catch (err: any) {
    return jsonResponse({
      success: false,
      error: err.message || 'خطأ أثناء تنفيذ استعلام SQL',
    }, 400);
  }
}

/**
 * Renders the Owner Login HTML page.
 */
export function renderLoginHtml(errorMessage?: string): Response {
  const html = `<!DOCTYPE html>
<html lang="ar" dir="rtl">
<head>
  <meta charset="UTF-8">
  <meta name="viewport" content="width=device-width, initial-scale=1.0">
  <title>🔐 دخول مالك المنظومة | TANWEER CONTROL CENTER</title>
  <link rel="preconnect" href="https://fonts.googleapis.com">
  <link rel="preconnect" href="https://fonts.gstatic.com" crossorigin>
  <link href="https://fonts.googleapis.com/css2?family=Cairo:wght@400;600;700;800;900&display=swap" rel="stylesheet">
  <style>
    :root {
      --bg: #070B14;
      --card-bg: rgba(14, 23, 42, 0.85);
      --border: rgba(0, 229, 255, 0.25);
      --cyan: #00E5FF;
      --cyan-glow: rgba(0, 229, 255, 0.15);
      --text-pri: #F8FAFC;
      --text-sec: #94A3B8;
      --error: #EF4444;
    }
    * { box-sizing: border-box; margin: 0; padding: 0; font-family: 'Cairo', system-ui, sans-serif; }
    body {
      background: var(--bg);
      color: var(--text-pri);
      min-height: 100vh;
      display: flex;
      align-items: center;
      justify-content: center;
      padding: 1.5rem;
      background-image: 
        radial-gradient(circle at 10% 20%, rgba(0, 229, 255, 0.08) 0%, transparent 40%),
        radial-gradient(circle at 90% 80%, rgba(16, 185, 129, 0.08) 0%, transparent 40%);
    }
    .login-card {
      width: 100%;
      max-width: 440px;
      background: var(--card-bg);
      backdrop-filter: blur(16px);
      border: 1px solid var(--border);
      border-radius: 20px;
      padding: 2.5rem;
      box-shadow: 0 20px 50px rgba(0, 0, 0, 0.6), 0 0 40px var(--cyan-glow);
      text-align: center;
    }
    .badge-icon {
      font-size: 3rem;
      margin-bottom: 1rem;
      display: inline-block;
      animation: pulse 3s infinite ease-in-out;
    }
    @keyframes pulse {
      0%, 100% { transform: scale(1); }
      50% { transform: scale(1.06); }
    }
    h1 { font-size: 1.5rem; font-weight: 800; color: var(--cyan); margin-bottom: 0.5rem; }
    p { font-size: 0.9rem; color: var(--text-sec); margin-bottom: 2rem; }
    .input-group { text-align: right; margin-bottom: 1.5rem; }
    label { display: block; font-size: 0.85rem; font-weight: 600; margin-bottom: 0.5rem; color: var(--text-pri); }
    input[type="password"] {
      width: 100%;
      background: rgba(3, 7, 18, 0.6);
      border: 1px solid rgba(255, 255, 255, 0.15);
      border-radius: 12px;
      padding: 0.85rem 1rem;
      color: white;
      font-size: 1rem;
      direction: ltr;
      text-align: center;
      letter-spacing: 2px;
      transition: all 0.2s;
    }
    input[type="password"]:focus {
      outline: none;
      border-color: var(--cyan);
      box-shadow: 0 0 15px var(--cyan-glow);
    }
    .submit-btn {
      width: 100%;
      background: linear-gradient(135deg, #00E5FF 0%, #2979FF 100%);
      color: #070B14;
      border: none;
      border-radius: 12px;
      padding: 0.9rem;
      font-size: 1rem;
      font-weight: 800;
      cursor: pointer;
      transition: all 0.2s;
    }
    .submit-btn:hover {
      opacity: 0.92;
      transform: translateY(-1px);
      box-shadow: 0 5px 20px rgba(0, 229, 255, 0.4);
    }
    .error-msg {
      background: rgba(239, 68, 68, 0.15);
      border: 1px solid var(--error);
      color: #FCA5A5;
      padding: 0.75rem;
      border-radius: 10px;
      font-size: 0.85rem;
      margin-bottom: 1.5rem;
      display: none;
    }
  </style>
</head>
<body>
  <div class="login-card">
    <div class="badge-icon">🔐</div>
    <h1>TANWEER CONTROL CENTER</h1>
    <p>غرفة التحكم المركزية لمالك المنظومة (Cloudflare Edge)</p>

    <div class="error-msg" id="errorDiv"></div>

    <form id="loginForm">
      <div class="input-group">
        <label for="secret">مفتاح مالك النظام السري (TANWEER_OWNER_SECRET)</label>
        <input type="password" id="secret" name="secret" placeholder="••••••••••••••••" required autofocus autocomplete="current-password">
      </div>

      <button type="submit" class="submit-btn" id="submitBtn">تحقق والدخول إلى غرفة التحكم ✨</button>
    </form>
  </div>

  <script>
    const form = document.getElementById('loginForm');
    const errorDiv = document.getElementById('errorDiv');
    const submitBtn = document.getElementById('submitBtn');

    form.addEventListener('submit', async (e) => {
      e.preventDefault();
      const secret = document.getElementById('secret').value;
      if (!secret) return;

      submitBtn.disabled = true;
      submitBtn.textContent = 'جاري التحقق...';
      errorDiv.style.display = 'none';

      try {
        const res = await fetch('/api/dashboard/login', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ secret })
        });
        const data = await res.json();
        if (res.ok && data?.success === true) {
          window.location.href = '/dashboard';
        } else {
          errorDiv.textContent = data.message || 'مفتاح المالك السري غير صحيح';
          errorDiv.style.display = 'block';
          submitBtn.disabled = false;
          submitBtn.textContent = 'تحقق والدخول إلى غرفة التحكم ✨';
        }
      } catch (err) {
        errorDiv.textContent = 'حدث خطأ في الاتصال بالخادم';
        errorDiv.style.display = 'block';
        submitBtn.disabled = false;
        submitBtn.textContent = 'تحقق والدخول إلى غرفة التحكم ✨';
      }
    });
  </script>
</body>
</html>`;

  return new Response(html, {
    status: 200,
    headers: {
      'Content-Type': 'text/html; charset=utf-8',
      'Content-Security-Policy': "default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; font-src https://fonts.gstatic.com data:; img-src 'self' data: https: blob:; connect-src 'self'; object-src 'none'; base-uri 'self';",
      'X-Content-Type-Options': 'nosniff',
      'X-Frame-Options': 'DENY',
    },
  });
}

/**
 * Renders the Full-featured Single Page Dashboard HTML.
 * Includes all 18 sections requested by Tanweer Control Center specifications.
 */
export function renderDashboardHtml(): Response {
  const html = `<!DOCTYPE html>
<html lang="ar" dir="rtl">
<head>
  <meta charset="UTF-8">
  <meta name="viewport" content="width=device-width, initial-scale=1.0">
  <title>✨ TANWEER CONTROL CENTER | لوحة تحكم المنظومة</title>
  <link rel="preconnect" href="https://fonts.googleapis.com">
  <link rel="preconnect" href="https://fonts.gstatic.com" crossorigin>
  <link href="https://fonts.googleapis.com/css2?family=Cairo:wght@400;600;700;800;900&display=swap" rel="stylesheet">
  <style>
    :root {
      --bg: #070B14;
      --sidebar-bg: #0B1120;
      --card-bg: rgba(15, 23, 42, 0.7);
      --card-hover: rgba(30, 41, 59, 0.7);
      --border: rgba(255, 255, 255, 0.08);
      --border-accent: rgba(0, 229, 255, 0.3);
      --cyan: #00E5FF;
      --cyan-glow: rgba(0, 229, 255, 0.15);
      --emerald: #10B981;
      --amber: #F59E0B;
      --ruby: #EF4444;
      --purple: #A855F7;
      --text-pri: #F8FAFC;
      --text-sec: #94A3B8;
      --text-muted: #64748B;
    }
    * { box-sizing: border-box; margin: 0; padding: 0; font-family: 'Cairo', system-ui, sans-serif; }
    body {
      background: var(--bg);
      color: var(--text-pri);
      display: flex;
      min-height: 100vh;
      overflow-x: hidden;
    }
    /* Sidebar */
    .sidebar {
      width: 290px;
      background: var(--sidebar-bg);
      border-left: 1px solid var(--border);
      display: flex;
      flex-direction: column;
      flex-shrink: 0;
      position: sticky;
      top: 0;
      height: 100vh;
      z-index: 10;
    }
    .brand {
      padding: 1.5rem 1.25rem;
      border-bottom: 1px solid var(--border);
      display: flex;
      align-items: center;
      gap: 0.75rem;
    }
    .brand-icon {
      font-size: 1.8rem;
      background: var(--cyan-glow);
      width: 44px;
      height: 44px;
      display: flex;
      align-items: center;
      justify-content: center;
      border-radius: 12px;
      border: 1px solid var(--border-accent);
    }
    .brand-title { font-size: 1.05rem; font-weight: 800; color: var(--cyan); }
    .brand-sub { font-size: 0.75rem; color: var(--text-sec); }
    .nav-links {
      padding: 0.75rem;
      display: flex;
      flex-direction: column;
      gap: 0.25rem;
      flex: 1;
      overflow-y: auto;
    }
    .nav-item {
      appearance: none;
      -webkit-appearance: none;
      width: 100%;
      border: 1px solid transparent;
      background: transparent;
      text-align: right;
      font-family: inherit;
      display: flex;
      align-items: center;
      gap: 0.75rem;
      padding: 0.65rem 0.9rem;
      border-radius: 10px;
      color: var(--text-sec);
      cursor: pointer;
      font-weight: 600;
      font-size: 0.85rem;
      transition: all 0.2s;
    }
    .nav-item:focus-visible,
    .menu-toggle-btn:focus-visible,
    .action-btn:focus-visible {
      outline: 2px solid var(--cyan);
      outline-offset: 2px;
    }
    .nav-item:hover {
      background: rgba(255, 255, 255, 0.04);
      color: var(--text-pri);
    }
    .nav-item.active {
      background: var(--cyan-glow);
      color: var(--cyan);
      border: 1px solid var(--border-accent);
    }
    .nav-badge {
      margin-right: auto;
      background: var(--ruby);
      color: white;
      font-size: 0.7rem;
      padding: 2px 7px;
      border-radius: 99px;
      font-weight: 800;
    }
    .owner-info {
      padding: 1.25rem;
      border-top: 1px solid var(--border);
      display: flex;
      align-items: center;
      justify-content: space-between;
    }
    .logout-btn {
      background: rgba(239, 68, 68, 0.15);
      border: 1px solid rgba(239, 68, 68, 0.3);
      color: var(--ruby);
      padding: 0.4rem 0.8rem;
      border-radius: 8px;
      font-size: 0.8rem;
      font-weight: 700;
      cursor: pointer;
      transition: all 0.2s;
    }
    .logout-btn:hover { background: var(--ruby); color: white; }

    /* Main Content */
    .main-content {
      flex: 1;
      display: flex;
      flex-direction: column;
      height: 100vh;
      overflow-y: auto;
    }
    .top-bar {
      padding: 1.25rem 2rem;
      border-bottom: 1px solid var(--border);
      display: flex;
      align-items: center;
      justify-content: space-between;
      background: rgba(7, 11, 20, 0.8);
      backdrop-filter: blur(12px);
      position: sticky;
      top: 0;
      z-index: 5;
    }
    .page-title { font-size: 1.35rem; font-weight: 800; }
    .page-body { padding: 1.75rem 2rem; }

    /* Stats Grid */
    .stats-grid {
      display: grid;
      grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
      gap: 1rem;
      margin-bottom: 1.75rem;
    }
    .stat-card {
      background: var(--card-bg);
      border: 1px solid var(--border);
      border-radius: 14px;
      padding: 1.2rem;
      position: relative;
      overflow: hidden;
    }
    .stat-card::after {
      content: '';
      position: absolute;
      top: 0; right: 0; width: 4px; height: 100%;
      background: var(--cyan);
    }
    .stat-card.teachers::after { background: var(--purple); }
    .stat-card.moderators::after { background: var(--amber); }
    .stat-card.requests::after { background: var(--ruby); }
    .stat-card.groups::after { background: var(--emerald); }
    .stat-card.security::after { background: #3B82F6; }

    .stat-num { font-size: 1.8rem; font-weight: 900; margin-bottom: 0.2rem; }
    .stat-label { font-size: 0.8rem; color: var(--text-sec); font-weight: 600; }

    /* Tables & Cards */
    .section-card {
      background: var(--card-bg);
      border: 1px solid var(--border);
      border-radius: 16px;
      padding: 1.5rem;
      margin-bottom: 1.75rem;
    }
    .section-header {
      display: flex;
      align-items: center;
      justify-content: space-between;
      margin-bottom: 1.25rem;
      flex-wrap: wrap;
      gap: 0.75rem;
    }
    .filter-bar {
      display: flex;
      align-items: center;
      gap: 0.6rem;
      flex-wrap: wrap;
    }
    .search-input {
      background: rgba(3, 7, 18, 0.6);
      border: 1px solid var(--border);
      border-radius: 10px;
      padding: 0.5rem 1rem;
      color: white;
      font-size: 0.85rem;
      min-width: 200px;
    }
    .search-input:focus { outline: none; border-color: var(--cyan); }
    .role-select {
      background: rgba(3, 7, 18, 0.6);
      border: 1px solid var(--border);
      border-radius: 10px;
      padding: 0.5rem 0.75rem;
      color: white;
      font-size: 0.85rem;
    }
    table {
      width: 100%;
      border-collapse: collapse;
      text-align: right;
      font-size: 0.85rem;
    }
    th {
      padding: 0.75rem 1rem;
      background: rgba(255, 255, 255, 0.02);
      color: var(--text-sec);
      border-bottom: 1px solid var(--border);
      font-weight: 700;
    }
    td {
      padding: 0.85rem 1rem;
      border-bottom: 1px solid rgba(255, 255, 255, 0.04);
      vertical-align: middle;
    }
    tr:hover td { background: rgba(255, 255, 255, 0.02); }
    .badge {
      display: inline-flex;
      align-items: center;
      gap: 0.3rem;
      padding: 0.25rem 0.6rem;
      border-radius: 8px;
      font-size: 0.75rem;
      font-weight: 700;
    }
    .badge.student { background: rgba(148, 163, 184, 0.15); color: #CBD5E1; }
    .badge.moderator { background: rgba(245, 158, 11, 0.15); color: var(--amber); }
    .badge.teacher { background: rgba(168, 85, 247, 0.15); color: var(--purple); }
    .badge.admin { background: rgba(0, 229, 255, 0.15); color: var(--cyan); }
    .badge.owner { background: rgba(239, 68, 68, 0.2); color: var(--ruby); }
    .badge.pending { background: rgba(245, 158, 11, 0.2); color: var(--amber); }
    .badge.approved { background: rgba(16, 185, 129, 0.2); color: var(--emerald); }
    .badge.rejected { background: rgba(239, 68, 68, 0.2); color: var(--ruby); }
    .badge.active { background: rgba(16, 185, 129, 0.2); color: var(--emerald); }
    .badge.disabled { background: rgba(239, 68, 68, 0.2); color: var(--ruby); }

    .action-btn {
      padding: 0.35rem 0.65rem;
      border-radius: 8px;
      border: 1px solid var(--border);
      background: rgba(255, 255, 255, 0.05);
      color: white;
      font-size: 0.75rem;
      font-weight: 700;
      cursor: pointer;
      transition: all 0.15s;
    }
    .action-btn:hover { background: var(--cyan-glow); border-color: var(--cyan); color: var(--cyan); }
    .action-btn.approve { background: rgba(16, 185, 129, 0.15); color: var(--emerald); border-color: rgba(16, 185, 129, 0.3); }
    .action-btn.approve:hover { background: var(--emerald); color: black; }
    .action-btn.reject { background: rgba(239, 68, 68, 0.15); color: var(--ruby); border-color: rgba(239, 68, 68, 0.3); }
    .action-btn.reject:hover { background: var(--ruby); color: white; }
    .action-btn.freeze { background: rgba(239, 68, 68, 0.1); color: var(--ruby); border-color: rgba(239, 68, 68, 0.25); }
    .action-btn.freeze:hover { background: var(--ruby); color: white; }
    .action-btn.unfreeze { background: rgba(16, 185, 129, 0.1); color: var(--emerald); border-color: rgba(16, 185, 129, 0.25); }
    .action-btn.unfreeze:hover { background: var(--emerald); color: black; }

    /* Modal */
    .modal-overlay {
      position: fixed;
      top: 0; left: 0; right: 0; bottom: 0;
      background: rgba(0, 0, 0, 0.75);
      backdrop-filter: blur(8px);
      display: none;
      align-items: center;
      justify-content: center;
      z-index: 100;
      padding: 1rem;
    }
    .modal-card {
      background: var(--sidebar-bg);
      border: 1px solid var(--border-accent);
      border-radius: 20px;
      width: 100%;
      max-width: 480px;
      padding: 2rem;
      box-shadow: 0 25px 50px -12px rgba(0, 0, 0, 0.7);
    }
    .modal-title { font-size: 1.25rem; font-weight: 800; color: var(--cyan); margin-bottom: 0.5rem; }
    .modal-sub { font-size: 0.85rem; color: var(--text-sec); margin-bottom: 1.5rem; }
    .form-group { margin-bottom: 1.25rem; }
    .form-group label { display: block; font-size: 0.85rem; font-weight: 600; margin-bottom: 0.5rem; }
    .form-control {
      width: 100%;
      background: rgba(3, 7, 18, 0.6);
      border: 1px solid var(--border);
      border-radius: 10px;
      padding: 0.75rem;
      color: white;
      font-size: 0.9rem;
    }
    .menu-toggle-btn {
      display: none;
      background: var(--cyan-glow);
      border: 1px solid var(--border-accent);
      color: var(--cyan);
      font-size: 1.2rem;
      padding: 0.4rem 0.75rem;
      border-radius: 8px;
      cursor: pointer;
    }
    @media (max-width: 900px) {
      body {
        flex-direction: column;
      }
      .sidebar {
        width: 100%;
        height: auto;
        position: sticky;
        top: 0;
        z-index: 20;
        border-left: none;
        border-bottom: 1px solid var(--border);
      }
      .brand {
        padding: 0.85rem 1.25rem;
        justify-content: space-between;
      }
      .menu-toggle-btn {
        display: block;
      }
      .nav-links {
        display: none;
        max-height: 55vh;
        overflow-y: auto;
      }
      .nav-links.mobile-open {
        display: flex;
      }
      .owner-info {
        display: none;
      }
      .owner-info.mobile-open {
        display: flex;
      }
      .main-content {
        height: auto;
        overflow-y: visible;
      }
      .top-bar {
        padding: 1rem;
      }
      .page-body {
        padding: 1rem;
      }
      .stats-grid {
        grid-template-columns: repeat(2, 1fr);
      }
    }
    @media (max-width: 500px) {
      .stats-grid {
        grid-template-columns: 1fr;
      }
    }
    .toast {
      position: fixed;
      bottom: 2rem;
      left: 2rem;
      background: #0F172A;
      border: 1px solid var(--cyan);
      color: white;
      padding: 0.9rem 1.5rem;
      border-radius: 12px;
      font-weight: 700;
      box-shadow: 0 10px 30px rgba(0, 0, 0, 0.5);
      display: none;
      z-index: 1000;
    }
  </style>
</head>
<body>
  <!-- Sidebar -->
  <aside class="sidebar">
    <div class="brand">
      <div style="display:flex; align-items:center; gap:0.75rem;">
        <div class="brand-icon">✨</div>
        <div>
          <div class="brand-title">TANWEER CONTROL</div>
          <div class="brand-sub">غرفة التحكم المركزية (God Mode)</div>
        </div>
      </div>
      <button type="button" class="menu-toggle-btn" aria-label="فتح قائمة التنقل" aria-controls="dashboardNav" aria-expanded="false" onclick="toggleMobileMenu()">☰</button>
    </div>

    <nav class="nav-links" id="dashboardNav">
      <button type="button" class="nav-item active" data-tab="overview" aria-controls="tab-overview" aria-current="page" onclick="switchTab('overview')">
        <span>📊</span> <span>نظرة عامة والمنظومة</span>
      </button>
      <button type="button" class="nav-item" data-tab="users" aria-controls="tab-users" onclick="switchTab('users')">
        <span>👥</span> <span>Users (المستخدمون)</span>
      </button>
      <button type="button" class="nav-item" data-tab="roles" aria-controls="tab-roles" onclick="switchTab('roles')">
        <span>👑</span> <span>Roles (عرض الرتب)</span>
      </button>
      <button type="button" class="nav-item" data-tab="requests" aria-controls="tab-requests" onclick="switchTab('requests')">
        <span>📋</span> <span>Role Requests (طلبات الترقية)</span>
        <span class="nav-badge" id="requestsBadge" style="display:none;">0</span>
      </button>
      <button type="button" class="nav-item" data-tab="contents" aria-controls="tab-contents" onclick="switchTab('contents')">
        <span>📚</span> <span>Lessons & Content (الدروس)</span>
      </button>
      <button type="button" class="nav-item" data-tab="homeworks" aria-controls="tab-homeworks" onclick="switchTab('homeworks')">
        <span>📝</span> <span>Homework & Exams (الواجبات)</span>
      </button>
      <button type="button" class="nav-item" data-tab="events" aria-controls="tab-events" onclick="switchTab('events')">
        <span>🎪</span> <span>Events (الفعاليات المدرسية)</span>
      </button>
      <button type="button" class="nav-item" data-tab="holidays" aria-controls="tab-holidays" onclick="switchTab('holidays')">
        <span>🌴</span> <span>Holidays (الإجازات المعتمدة)</span>
      </button>
      <button type="button" class="nav-item" data-tab="issues" aria-controls="tab-issues" onclick="switchTab('issues')">
        <span>❓</span> <span>Issues & Q&A (الاستفسارات)</span>
      </button>
      <button type="button" class="nav-item" data-tab="bug-reports" aria-controls="tab-bug-reports" onclick="switchTab('bug-reports')">
        <span>🧯</span> <span>بلاغات التطبيق</span>
      </button>
      <button type="button" class="nav-item" data-tab="schedules" aria-controls="tab-schedules" onclick="switchTab('schedules')">
        <span>📅</span> <span>Schedules (جداول الحصص)</span>
      </button>
      <button type="button" class="nav-item" data-tab="decisions" aria-controls="tab-decisions" onclick="switchTab('decisions')">
        <span>🗳️</span> <span>Governance & Votes (القرارات)</span>
      </button>
      <button type="button" class="nav-item" data-tab="chat" aria-controls="tab-chat" onclick="switchTab('chat')">
        <span>💬</span> <span>Live Chat (المحادثات الحية)</span>
      </button>
      <button type="button" class="nav-item" data-tab="corrections" aria-controls="tab-corrections" onclick="switchTab('corrections')">
        <span>✏️</span> <span>Corrections (طلبات التصحيح)</span>
      </button>
      <button type="button" class="nav-item" data-tab="groups" aria-controls="tab-groups" onclick="switchTab('groups')">
        <span>🏫</span> <span>Groups (الشعب والنوادي)</span>
      </button>
      <button type="button" class="nav-item" data-tab="sql" aria-controls="tab-sql" onclick="switchTab('sql')">
        <span>🛠️</span> <span>SQL Studio (استوديو البيانات)</span>
      </button>
      <button type="button" class="nav-item" data-tab="audit" aria-controls="tab-audit" onclick="switchTab('audit')">
        <span>📜</span> <span>Audit Log (سجل العمليات)</span>
      </button>
      <button type="button" class="nav-item" data-tab="system" aria-controls="tab-system" onclick="switchTab('system')">
        <span>⚙️</span> <span>Security & System (الأمان والتصفير)</span>
      </button>
    </nav>

    <div class="owner-info">
      <div>
        <div style="font-weight:800; font-size:0.85rem; color:var(--cyan);">SYSTEM OWNER 👑</div>
        <div style="font-size:0.75rem; color:var(--text-sec);">جلسة مشفرة مستقلة</div>
      </div>
      <button class="logout-btn" onclick="logout()">خروج</button>
    </div>
  </aside>

  <!-- Main Content -->
  <main class="main-content">
    <header class="top-bar">
      <div class="page-title" id="pageTitle">نظرة عامة على المنظومة</div>
      <div>
        <span class="badge owner">🔐 جلسة المالك نشطة (Server Edge)</span>
      </div>
    </header>

    <div class="page-body">
      <!-- Overview Tab: All 18 System Sections -->
      <section id="tab-overview">
        <h3 style="font-size:1rem; font-weight:800; color:var(--cyan); margin-bottom:1rem;">✨ TANWEER CONTROL CENTER — إحصائيات المنظومة الحية</h3>
        <div id="overviewLoadNotice" role="status" aria-live="polite" hidden style="margin:0 0 0.85rem; padding:0.65rem 0.8rem; border:1px solid var(--border); border-radius:10px; font-size:0.82rem;"></div>
        <div id="overviewLoadNotice" role="status" aria-live="polite" hidden style="margin:0 0 0.85rem; padding:0.65rem 0.8rem; border:1px solid var(--border); border-radius:10px; font-size:0.82rem;"></div>
        <div class="stats-grid">
          <div class="stat-card" onclick="switchTab('users')" style="cursor:pointer;">
            <div class="stat-num" id="statUsers" style="color:var(--cyan);">-</div>
            <div class="stat-label">👥 Users (المستخدمون)</div>
          </div>
          <div class="stat-card teachers" onclick="switchTab('teachers')" style="cursor:pointer;">
            <div class="stat-num" id="statTeachers" style="color:var(--purple);">-</div>
            <div class="stat-label">🎓 Teachers (الأساتذة)</div>
          </div>
          <div class="stat-card moderators" onclick="switchTab('moderators')" style="cursor:pointer;">
            <div class="stat-num" id="statModerators" style="color:var(--amber);">-</div>
            <div class="stat-label">🛡️ Moderators (المشرفون)</div>
          </div>
          <div class="stat-card" onclick="switchTab('admins')" style="cursor:pointer;">
            <div class="stat-num" id="statAdmins" style="color:var(--cyan);">-</div>
            <div class="stat-label">👑 Administrators (المدراء)</div>
          </div>
          <div class="stat-card groups" onclick="switchTab('groups')" style="cursor:pointer;">
            <div class="stat-num" id="statGroups" style="color:var(--emerald);">-</div>
            <div class="stat-label">🏫 Groups (الشعب)</div>
          </div>
          <div class="stat-card requests" onclick="switchTab('requests')" style="cursor:pointer;">
            <div class="stat-num" id="statPendingRequests" style="color:var(--ruby);">-</div>
            <div class="stat-label">📋 Role Requests (طلبات الترقية)</div>
          </div>
          <div class="stat-card">
            <div class="stat-num" id="statContents">-</div>
            <div class="stat-label">📚 Content (الدروس والمشاركات)</div>
          </div>
          <div class="stat-card">
            <div class="stat-num" id="statHomeworks">-</div>
            <div class="stat-label">📝 Homework (الواجبات)</div>
          </div>
          <div class="stat-card">
            <div class="stat-num" id="statExams">-</div>
            <div class="stat-label">🔴 Exams (الاختبارات)</div>
          </div>
          <div class="stat-card">
            <div class="stat-num" id="statEvents">-</div>
            <div class="stat-label">🎪 Events (الفعاليات)</div>
          </div>
          <div class="stat-card">
            <div class="stat-num" id="statSchedules">-</div>
            <div class="stat-label">📅 Schedules (حصص الجدول)</div>
          </div>
          <div class="stat-card">
            <div class="stat-num" id="statIssues">-</div>
            <div class="stat-label">❓ Issues (الاستفسارات)</div>
          </div>
          <div class="stat-card">
            <div class="stat-num" id="statChat">-</div>
            <div class="stat-label">💬 Chat (رسائل الشعب)</div>
          </div>
          <div class="stat-card">
            <div class="stat-num" id="statMedia">-</div>
            <div class="stat-label">🖼️ Media (ملفات الوسائط)</div>
          </div>
          <div class="stat-card">
            <div class="stat-num" id="statVotes">-</div>
            <div class="stat-label">🗳️ Votes (طلبات التصويت)</div>
          </div>
          <div class="stat-card security">
            <div class="stat-num" id="statSecurity" style="color:#3B82F6;">-</div>
            <div class="stat-label">🔒 Security (الجلسات النشطة)</div>
          </div>
          <div class="stat-card" onclick="switchTab('audit')" style="cursor:pointer;">
            <div class="stat-num" id="statAudit" style="color:var(--cyan);">-</div>
            <div class="stat-label">📜 Audit Log (سجل العمليات)</div>
          </div>
          <div class="stat-card" onclick="switchTab('system')" style="cursor:pointer;">
            <div class="stat-num" id="statSystem" style="color:var(--emerald);">OK</div>
            <div class="stat-label">⚙️ System (حالة الخادم)</div>
          </div>
        </div>
      </section>

      <!-- Users Tab -->
      <section id="tab-users" style="display:none;">
        <div class="section-card">
          <div class="section-header">
            <h2 style="font-size:1.1rem; font-weight:800;">👥 إدارة المستخدمين والرتب والحسابات</h2>
            <div class="filter-bar">
              <input type="text" class="search-input" id="userSearch" aria-label="بحث المستخدمين بالاسم أو الهاتف" placeholder="بحث بالاسم أو الهاتف..." oninput="debounceUserSearch()">
              <select class="role-select" id="userRoleFilter" aria-label="تصفية المستخدمين حسب الرتبة" onchange="loadUsers()">
                <option value="ALL">جميع الرتب</option>
                <option value="STUDENT">طالب (STUDENT)</option>
                <option value="MODERATOR">مشرف (MODERATOR)</option>
                <option value="TEACHER">أستاذ (TEACHER)</option>
                <option value="ADMIN">مدير (ADMIN)</option>
              </select>
              <select class="role-select" id="userStatusFilter" aria-label="تصفية المستخدمين حسب حالة الحساب" onchange="loadUsers()">
                <option value="ALL">جميع الحالات</option>
                <option value="ACTIVE">نشط (ACTIVE)</option>
                <option value="DISABLED">مجمّد (DISABLED)</option>
              </select>
            </div>
          </div>

          <div style="overflow-x:auto;">
            <table>
              <thead>
                <tr>
                  <th>الاسم الكامل</th>
                  <th>رقم الهاتف</th>
                  <th>الصف / الشعبة</th>
                  <th>الرتبة</th>
                  <th>الحالة</th>
                  <th>تاريخ الانضمام</th>
                  <th>الإجراءات الإدارية المستقلة</th>
                </tr>
              </thead>
              <tbody id="usersTableBody">
                <tr><td colspan="7" style="text-align:center; color:var(--text-sec);">جاري جلب البيانات...</td></tr>
              </tbody>
            </table>
          </div>
          <div id="usersPagination" style="display:flex; justify-content:space-between; align-items:center; margin-top:1rem; padding-top:0.75rem; border-top:1px solid var(--border);"></div>
        </div>
      </section>

      <!-- Roles Tab (عرض الرتب) -->
      <section id="tab-roles" style="display:none;">
        <div class="section-card">
          <div class="section-header">
            <h2 style="font-size:1.1rem; font-weight:800;">👑 هيكل الرتب والصلاحيات المنظومية (Platform Roles)</h2>
            <button class="action-btn" onclick="loadRoles()">تحديث الرتب 🔄</button>
          </div>
          <p style="font-size:0.85rem; color:var(--text-sec); margin-bottom:1.5rem;">
            فلسفة المنظومة: المساهمة مفتوحة لجميع الطلاب والأساتذة (رفع دروس، إضافة واجبات، طرح أسئلة، اقتراح جدول)، وتحدد الرتب مستويات الاعتماد والرقابة والإدارة.
          </p>
          <div id="rolesList" style="display:grid; grid-template-columns: repeat(auto-fit, minmax(280px, 1fr)); gap:1.25rem;">
            <div style="text-align:center; color:var(--text-sec);">جاري جلب مصفوفة الرتب...</div>
          </div>
        </div>
      </section>

      <!-- Teachers Tab -->
      <section id="tab-teachers" style="display:none;">
        <div class="section-card">
          <div class="section-header">
            <h2 style="font-size:1.1rem; font-weight:800;">🎓 هيئة التدريس والأساتذة المعتمدين</h2>
          </div>
          <div style="overflow-x:auto;">
            <table>
              <thead>
                <tr>
                  <th>الأستاذ</th>
                  <th>رقم الهاتف</th>
                  <th>المرحلة</th>
                  <th>الحالة</th>
                  <th>الإجراءات</th>
                </tr>
              </thead>
              <tbody id="teachersTableBody">
                <tr><td colspan="5" style="text-align:center;">جاري جلب قائمة الأساتذة...</td></tr>
              </tbody>
            </table>
          </div>
        </div>
      </section>

      <!-- Moderators Tab -->
      <section id="tab-moderators" style="display:none;">
        <div class="section-card">
          <div class="section-header">
            <h2 style="font-size:1.1rem; font-weight:800;">🛡️ مسؤولو الشعب والمشرفون</h2>
          </div>
          <div style="overflow-x:auto;">
            <table>
              <thead>
                <tr>
                  <th>المشرف</th>
                  <th>رقم الهاتف</th>
                  <th>الشعبة المكلف بها</th>
                  <th>الحالة</th>
                  <th>الإجراءات</th>
                </tr>
              </thead>
              <tbody id="moderatorsTableBody">
                <tr><td colspan="5" style="text-align:center;">جاري جلب قائمة المشرفين...</td></tr>
              </tbody>
            </table>
          </div>
        </div>
      </section>

      <!-- Admins Tab -->
      <section id="tab-admins" style="display:none;">
        <div class="section-card">
          <div class="section-header">
            <h2 style="font-size:1.1rem; font-weight:800;">👑 مدراء النظام (Administrators)</h2>
          </div>
          <div style="overflow-x:auto;">
            <table>
              <thead>
                <tr>
                  <th>المدير</th>
                  <th>رقم الهاتف</th>
                  <th>الصلاحيات</th>
                  <th>الإجراءات</th>
                </tr>
              </thead>
              <tbody id="adminsTableBody">
                <tr><td colspan="4" style="text-align:center;">جاري جلب قائمة المدراء...</td></tr>
              </tbody>
            </table>
          </div>
        </div>
      </section>

      <!-- Role Requests Tab -->
      <section id="tab-requests" style="display:none;">
        <div class="section-card">
          <div class="section-header">
            <h2 style="font-size:1.1rem; font-weight:800;">📋 طلبات ترقية الرتب (Role Requests)</h2>
            <select class="role-select" id="requestStatusFilter" aria-label="تصفية طلبات ترقية الرتب حسب الحالة" onchange="loadRequests()">
              <option value="PENDING">الطلبات المعلقة فقط ⏳</option>
              <option value="ALL">جميع الطلبات</option>
              <option value="APPROVED">المعتمدة ✅</option>
              <option value="REJECTED">المرفوضة ❌</option>
            </select>
          </div>

          <div style="overflow-x:auto;">
            <table>
              <thead>
                <tr>
                  <th>صاحب الطلب</th>
                  <th>رقم الهاتف</th>
                  <th>الرتبة المطلوبة</th>
                  <th>السبب والمبرر</th>
                  <th>الحالة</th>
                  <th>تاريخ التقديم</th>
                  <th>القرار الإداري المستقل</th>
                </tr>
              </thead>
              <tbody id="requestsTableBody">
                <tr><td colspan="7" style="text-align:center; color:var(--text-sec);">جاري جلب الطلبات...</td></tr>
              </tbody>
            </table>
          </div>
        </div>
      </section>

      <!-- Groups Tab -->
      <section id="tab-groups" style="display:none;">
        <div class="section-card">
          <div class="section-header">
            <h2 style="font-size:1.1rem; font-weight:800;">🏫 الشعب والمجموعات الرسمية</h2>
          </div>
          <div style="overflow-x:auto;">
            <table>
              <thead>
                <tr>
                  <th>معرف المجموعة</th>
                  <th>اسم الشعبة</th>
                  <th>النوع</th>
                  <th>عدد الأعضاء</th>
                  <th>العام الدراسي</th>
                </tr>
              </thead>
              <tbody id="groupsTableBody">
                <tr><td colspan="5" style="text-align:center; color:var(--text-sec);">جاري جلب المجموعات...</td></tr>
              </tbody>
            </table>
          </div>
        </div>
      </section>

      <!-- Contents Tab (Point 30, 31, 33, D-02) -->
      <section id="tab-contents" style="display:none;">
        <div class="section-card">
          <div class="section-header">
            <div>
              <h2 style="font-size:1.1rem; font-weight:800;">📚 إدارة الدروس والمحتوى التعليمي (God Mode)</h2>
              <div style="font-size:0.8rem; color:var(--text-sec);">انقر على أي درس لعرض تفاصيله الأكاديمية وصوره بالكامل</div>
            </div>
            <div class="filter-bar">
              <input type="text" class="search-input" id="contentSearchInput" aria-label="بحث الدروس بعنوان الدرس أو الكاتب" placeholder="بحث بعنوان الدرس أو الكاتب..." oninput="debounceContentSearch()">
              <button class="action-btn" onclick="loadContents(0)">تحديث 🔄</button>
            </div>
          </div>
          <div style="overflow-x:auto;">
            <table>
              <thead>
                <tr>
                  <th>عنوان الدرس</th>
                  <th>المادة / الشعبة</th>
                  <th>تاريخ الدرس</th>
                  <th>الكاتب</th>
                  <th>المرفقات</th>
                  <th>المشاهدات</th>
                  <th>التثبيت</th>
                  <th>الإجراءات</th>
                </tr>
              </thead>
              <tbody id="contentsTableBody">
                <tr><td colspan="8" style="text-align:center;">جاري التحميل...</td></tr>
              </tbody>
            </table>
          </div>
          <div id="contentsPagination" style="display:flex; justify-content:space-between; align-items:center; margin-top:1rem; padding-top:0.75rem; border-top:1px solid var(--border);"></div>
        </div>
      </section>

      <!-- Homework & Exams Tab (Point 31, 33, D-05, D-06) -->
      <section id="tab-homeworks" style="display:none;">
        <div class="section-card">
          <div class="section-header">
            <h2 style="font-size:1.1rem; font-weight:800;">📝 إدارة الواجبات المدرسية والاختبارات</h2>
            <div class="filter-bar">
              <input type="text" class="search-input" id="homeworkSearchInput" aria-label="بحث الواجبات بالعنوان أو المادة" placeholder="بحث بالواجب أو المادة..." oninput="debounceHomeworkSearch()">
              <button class="action-btn" onclick="loadHomeworks(0); loadExams(0);">تحديث 🔄</button>
            </div>
          </div>
          <h3 style="font-size:0.95rem; color:var(--cyan); margin:1rem 0 0.5rem;">الواجبات الحالية:</h3>
          <div style="overflow-x:auto; margin-bottom:1rem;">
            <table>
              <thead>
                <tr>
                  <th>عنوان الواجب</th>
                  <th>الشعبة / المادة</th>
                  <th>تاريخ الاستحقاق</th>
                  <th>الكاتب</th>
                  <th>التفاصيل والصور</th>
                  <th>الإجراء</th>
                </tr>
              </thead>
              <tbody id="homeworksTableBody">
                <tr><td colspan="6" style="text-align:center;">جاري التحميل...</td></tr>
              </tbody>
            </table>
          </div>
          <div id="homeworksPagination" style="display:flex; justify-content:space-between; align-items:center; margin-bottom:2rem;"></div>

          <div style="display:flex; justify-content:space-between; align-items:center; margin:1.5rem 0 0.5rem; flex-wrap:wrap; gap:0.5rem;">
            <h3 style="font-size:0.95rem; color:var(--ruby); margin:0;">الاختبارات المجدولة:</h3>
            <div class="filter-bar">
              <input type="text" class="search-input" id="examSearchInput" aria-label="بحث الاختبارات بالاسم أو المقرر" placeholder="بحث بالاختبار أو المقرر..." oninput="debounceExamSearch()" style="width:220px;">
              <button class="action-btn" onclick="loadExams(0)">تحديث 🔄</button>
            </div>
          </div>
          <div style="overflow-x:auto;">
            <table>
              <thead>
                <tr>
                  <th>عنوان الاختبار</th>
                  <th>المادة</th>
                  <th>الشعبة</th>
                  <th>تاريخ الاختبار</th>
                  <th>نوع الاختبار</th>
                  <th>الكاتب</th>
                  <th>الإجراء</th>
                </tr>
              </thead>
              <tbody id="examsTableBody">
                <tr><td colspan="7" style="text-align:center;">جاري التحميل...</td></tr>
              </tbody>
            </table>
          </div>
          <div id="examsPagination" style="display:flex; justify-content:space-between; align-items:center; margin-top:1rem;"></div>
        </div>
      </section>

      <!-- Events Tab (Point 31 & 33) -->
      <section id="tab-events" style="display:none;">
        <div class="section-card">
          <div class="section-header">
            <h2 style="font-size:1.1rem; font-weight:800;">🎪 الفعاليات والأنشطة المدرسية</h2>
            <div class="filter-bar">
              <input type="text" class="search-input" id="eventSearch" aria-label="بحث الفعاليات بالعنوان" placeholder="بحث بعنوان الفعالية..." oninput="debounceEventSearch()">
              <button class="action-btn" onclick="loadEvents(0)">تحديث 🔄</button>
            </div>
          </div>
          <div style="overflow-x:auto;">
            <table>
              <thead>
                <tr>
                  <th>عنوان الفعالية</th>
                  <th>الشعبة / النطاق</th>
                  <th>التاريخ والتوقيت</th>
                  <th>التصنيف</th>
                  <th>المنشئ</th>
                  <th>الاعتماد</th>
                  <th>الإجراء</th>
                </tr>
              </thead>
              <tbody id="eventsTableBody">
                <tr><td colspan="7" style="text-align:center;">جاري التحميل...</td></tr>
              </tbody>
            </table>
          </div>
          <div id="eventsPagination" style="display:flex; justify-content:space-between; align-items:center; margin-top:1rem;"></div>
        </div>
      </section>

      <!-- Holidays Tab (Point 35) -->
      <section id="tab-holidays" style="display:none;">
        <div class="section-card">
          <div class="section-header">
            <div>
              <h2 style="font-size:1.1rem; font-weight:800;">🌴 إدارة الإجازات المدرسية المعتمدة (Holidays)</h2>
              <div style="font-size:0.8rem; color:var(--text-sec);">الإجازات المحددة تظهر تلقائياً في تقويم الطلاب والأساتذة لجميع الشعب أو لشعبة محددة مع بيان السبب</div>
            </div>
            <button class="action-btn approve" onclick="openHolidayModal()">تسجيل إجازة مدرسية رسمية 🌴</button>
          </div>
          <div style="overflow-x:auto;">
            <table>
              <thead>
                <tr>
                  <th>اسم الإجازة</th>
                  <th>تاريخ الإجازة</th>
                  <th>نطاق التطبيق</th>
                  <th>سبب الإجازة (إلزامي)</th>
                  <th>المعتمد</th>
                  <th>الإجراء الإداري</th>
                </tr>
              </thead>
              <tbody id="holidaysTableBody">
                <tr><td colspan="6" style="text-align:center;">جاري التحميل...</td></tr>
              </tbody>
            </table>
          </div>
        </div>
      </section>

      <!-- Issues / Q&A Tab -->
      <section id="tab-issues" style="display:none;">
        <div class="section-card">
          <div class="section-header">
            <h2 style="font-size:1.1rem; font-weight:800;">❓ بنك الأسئلة والاستفسارات (Q&A)</h2>
            <button class="action-btn" onclick="loadIssues(0)">تحديث 🔄</button>
          </div>
          <div style="overflow-x:auto;">
            <table>
              <thead>
                <tr>
                  <th>عنوان السؤال</th>
                  <th>الشعبة</th>
                  <th>السائل</th>
                  <th>الردود</th>
                  <th>الحالة</th>
                  <th>التاريخ</th>
                  <th>الإجراء</th>
                </tr>
              </thead>
              <tbody id="issuesTableBody">
                <tr><td colspan="7" style="text-align:center;">جاري التحميل...</td></tr>
              </tbody>
            </table>
          </div>
          <div id="issuesPagination" style="display:flex; justify-content:space-between; align-items:center; margin-top:1rem;"></div>
        </div>
      </section>

      <!-- Application Bug Reports: separate from academic Q&A Issues -->
      <section id="tab-bug-reports" style="display:none;">
        <div class="section-card">
          <div class="section-header" style="flex-wrap:wrap; gap:0.75rem;">
            <div>
              <h2 style="font-size:1.1rem; font-weight:800;">🧯 بلاغات أعطال التطبيق</h2>
              <div style="font-size:0.8rem; color:var(--text-sec);">بلاغات خاصة يرسلها المستخدمون؛ هذا القسم مستقل عن بنك الأسئلة والاستفسارات الأكاديمية.</div>
            </div>
            <div class="filter-bar" style="flex-wrap:wrap;">
              <select class="search-input" id="bugReportStatusFilter" aria-label="تصفية البلاغات حسب الحالة" onchange="loadOwnerBugReports(0)">
                <option value="ALL">كل الحالات</option>
                <option value="NEW">جديد</option>
                <option value="TRIAGED">تمت المراجعة الأولية</option>
                <option value="INVESTIGATING">قيد التحقيق</option>
                <option value="NEEDS_INFO">بحاجة إلى معلومات</option>
                <option value="FIXED">تم الإصلاح</option>
                <option value="VERIFIED">تم التحقق</option>
                <option value="CLOSED">مغلق</option>
                <option value="DUPLICATE">مكرر</option>
              </select>
              <input class="search-input" id="bugReportSearch" placeholder="ابحث بالعنوان أو المستخدم أو رقم البلاغ" aria-label="البحث في بلاغات التطبيق">
              <button class="action-btn" onclick="loadOwnerBugReports(0)">تحديث 🔄</button>
            </div>
          </div>
          <div id="bugReportsCount" style="font-size:0.8rem; color:var(--text-sec); margin-bottom:0.8rem;"></div>
          <div id="bugReportsList" style="display:grid; gap:1rem;">
            <div class="empty-state">افتح التبويب لتحميل بلاغات الأعطال.</div>
          </div>
          <div id="bugReportsPagination" style="display:flex; justify-content:space-between; align-items:center; margin-top:1rem;"></div>
        </div>
      </section>

      <!-- Schedules Tab (D-04) -->
      <section id="tab-schedules" style="display:none;">
        <div class="section-card">
          <div class="section-header">
            <div>
              <h2 style="font-size:1.1rem; font-weight:800;">📅 الجداول الأسبوعية المعتمدة وتوزيع الحصص</h2>
              <div style="font-size:0.8rem; color:var(--text-sec);">استعراض جداول الشعب بالشبكة الأسبوعية (الحصص والمواد والأوقات) وتصفيرها إدارياً</div>
            </div>
            <div class="filter-bar">
              <select class="search-input" id="scheduleGroupFilter" aria-label="تصفية الجداول حسب الشعبة" onchange="onScheduleGroupFilterChanged(this.value)">
                <option value="">جميع الشعب (نظرة عامة)</option>
              </select>
              <button class="action-btn" onclick="loadSchedules()">تحديث 🔄</button>
            </div>
          </div>

          <h3 style="font-size:0.95rem; color:var(--cyan); margin:1rem 0 0.5rem;">نسخ الجداول الفعالة لكل شعبة:</h3>
          <div style="overflow-x:auto;">
            <table>
              <thead>
                <tr>
                  <th>الشعبة</th>
                  <th>النسخة</th>
                  <th>عدد الحصص</th>
                  <th>المنشئ</th>
                  <th>ساري من</th>
                  <th>الإجراءات</th>
                </tr>
              </thead>
              <tbody id="schedulesTableBody">
                <tr><td colspan="6" style="text-align:center;">جاري التحميل...</td></tr>
              </tbody>
            </table>
          </div>

          <!-- Weekly Schedule Interactive Grid Container (D-04) -->
          <div id="weeklyScheduleGridContainer" style="margin-top:2rem; display:none; background:rgba(0,0,0,0.25); border:1px solid var(--border); border-radius:12px; padding:1.25rem;">
            <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:1rem; flex-wrap:wrap; gap:0.5rem;">
              <h3 id="weeklyGridTitle" style="font-size:1rem; color:var(--emerald); margin:0; font-weight:800;">الجدول الأسبوعي للشعبة</h3>
              <button class="action-btn" onclick="closeWeeklyGrid()" style="padding:0.3rem 0.75rem;">إغلاق الشبكة ✕</button>
            </div>
            <div id="weeklyGridContent" style="overflow-x:auto;">
              <!-- Rendered via JS -->
            </div>
          </div>
        </div>
      </section>

      <!-- Decisions & Governance Tab (D-04) -->
      <section id="tab-decisions" style="display:none;">
        <div class="section-card">
          <div class="section-header">
            <div>
              <h2 style="font-size:1.1rem; font-weight:800;">🗳️ القرارات الجماعية والتصويتات (Governance Engine)</h2>
              <div style="font-size:0.8rem; color:var(--text-sec);">متابعة وتطبيق أو رفض القرارات المرفوعة من الطلاب والشعب إدارياً</div>
            </div>
            <button class="action-btn" onclick="loadDecisions()">تحديث 🔄</button>
          </div>
          <div style="overflow-x:auto;">
            <table>
              <thead>
                <tr>
                  <th>نوع القرار</th>
                  <th>المبرر / الوصف</th>
                  <th>الشعبة</th>
                  <th>الأصوات (موافق / معارض)</th>
                  <th>الحالة</th>
                  <th>مقدم القرار</th>
                  <th>الإجراء الإداري المباشر</th>
                </tr>
              </thead>
              <tbody id="decisionsTableBody">
                <tr><td colspan="7" style="text-align:center;">جاري التحميل...</td></tr>
              </tbody>
            </table>
          </div>
        </div>
      </section>

      <!-- Live Chat Messages Tab (D-03) -->
      <section id="tab-chat" style="display:none;">
        <div class="section-card">
          <div class="section-header">
            <div>
              <h2 style="font-size:1.1rem; font-weight:800;">💬 المحادثات المباشرة للشعب والنوادي</h2>
              <div style="font-size:0.8rem; color:var(--text-sec);">عرض رسائل الشات بتسلسل زمني سليم مع تصفية الشعب والبحث الفوري</div>
            </div>
            <div class="filter-bar" style="display:flex; flex-wrap:wrap; gap:0.5rem;">
              <select class="search-input" id="chatGroupFilter" aria-label="تصفية المحادثات حسب الشعبة أو المجموعة" onchange="loadChatMessages(0)">
                <option value="">جميع الشعب والمجموعات</option>
              </select>
              <select class="search-input" id="chatOrderFilter" aria-label="ترتيب رسائل المحادثة زمنياً" onchange="loadChatMessages(0)" style="width:140px;">
                <option value="ASC">الأقدم أولاً (تسلسل زمني)</option>
                <option value="DESC">الأحدث أولاً</option>
              </select>
              <input type="text" class="search-input" id="chatSearchInput" aria-label="بحث رسائل المحادثة بالنص أو المرسل" placeholder="بحث بنص الرسالة أو المرسل..." oninput="debounceChatSearch()" style="width:200px;">
              <button class="action-btn" onclick="loadChatMessages(0)">تحديث 🔄</button>
            </div>
          </div>
          <div style="overflow-x:auto;">
            <table>
              <thead>
                <tr>
                  <th>المرسل</th>
                  <th>الشعبة</th>
                  <th>الرسالة</th>
                  <th>التوقيت</th>
                  <th>الإجراء</th>
                </tr>
              </thead>
              <tbody id="chatTableBody">
                <tr><td colspan="5" style="text-align:center;">جاري التحميل...</td></tr>
              </tbody>
            </table>
          </div>
          <div id="chatPagination" style="display:flex; justify-content:space-between; align-items:center; margin-top:1rem;"></div>
        </div>
      </section>

      <!-- Corrections Tab -->
      <section id="tab-corrections" style="display:none;">
        <div class="section-card">
          <div class="section-header">
            <h2 style="font-size:1.1rem; font-weight:800;">✏️ طلبات تصحيح المحتوى والدروس</h2>
            <button class="action-btn" onclick="loadCorrections()">تحديث 🔄</button>
          </div>
          <div style="overflow-x:auto;">
            <table>
              <thead>
                <tr>
                  <th>الدرس المستهدف</th>
                  <th>الحقل المصوب</th>
                  <th>القيمة المقترحة</th>
                  <th>المبرر</th>
                  <th>مقدم الطلب</th>
                  <th>الحالة</th>
                </tr>
              </thead>
              <tbody id="correctionsTableBody">
                <tr><td colspan="6" style="text-align:center;">جاري التحميل...</td></tr>
              </tbody>
            </table>
          </div>
        </div>
      </section>

      <!-- SQL Studio Tab -->
      <section id="tab-sql" style="display:none;">
        <div class="section-card">
          <h2 style="font-size:1.1rem; font-weight:800; color:var(--cyan); margin-bottom:0.75rem;">🛠️ استوديو SQL المباشر لقاعدة البيانات (D1 Studio)</h2>
          <p style="font-size:0.85rem; color:var(--text-sec); margin-bottom:1rem;">تنفيذ استعلامات SQL حرة مباشرة على قاعدة بيانات تنوير D1 مع تسجيل رقابي كامل.</p>
          <div style="display:flex; flex-direction:column; gap:0.75rem; margin-bottom:1rem;">
            <label for="sqlQuery" style="font-size:0.82rem; color:var(--text-sec);">استعلام SQL</label>
            <textarea id="sqlQuery" aria-label="استعلام SQL" style="width:100%; height:110px; background:rgba(3,7,18,0.8); border:1px solid var(--border-accent); border-radius:10px; padding:0.75rem; color:#A5F3FC; font-family:monospace; font-size:0.9rem;" placeholder="SELECT * FROM users LIMIT 10;"></textarea>
            <div style="display:flex; gap:0.5rem; justify-content:flex-end;">
              <button class="action-btn" onclick="document.getElementById('sqlQuery').value='SELECT name, tbl_name FROM sqlite_master WHERE type=\\'table\\';'">عرض الجداول 📋</button>
              <button class="action-btn approve" onclick="runSqlConsole()">تنفيذ الاستعلام ⚡</button>
            </div>
          </div>
          <div id="sqlResult" role="region" aria-label="نتائج استعلام SQL" aria-live="polite" aria-atomic="false" tabindex="0" style="background:rgba(0,0,0,0.4); border:1px solid var(--border); border-radius:10px; padding:1rem; font-family:monospace; font-size:0.85rem; max-height:400px; overflow:auto;">
            النتائج ستظهر هنا...
          </div>
        </div>
      </section>

      <!-- Audit Log Tab (Point 31) -->
      <section id="tab-audit" style="display:none;">
        <div class="section-card">
          <div class="section-header">
            <h2 style="font-size:1.1rem; font-weight:800;">📜 سجل العمليات الإدارية والرقابة (Audit Log)</h2>
            <button class="action-btn" onclick="loadAudit(0)">تحديث السجل 🔄</button>
          </div>
          <div style="overflow-x:auto;">
            <table>
              <thead>
                <tr>
                  <th>نوع العملية</th>
                  <th>المنفذ</th>
                  <th>المستهدف</th>
                  <th>التفاصيل والمبرر</th>
                  <th>عنوان IP</th>
                  <th>التوقيت</th>
                </tr>
              </thead>
              <tbody id="auditTableBody">
                <tr><td colspan="6" style="text-align:center; color:var(--text-sec);">جاري جلب السجل...</td></tr>
              </tbody>
            </table>
          </div>
          <div id="auditPagination" style="display:flex; justify-content:space-between; align-items:center; margin-top:1rem;"></div>
        </div>
      </section>

      <!-- System & Security & Two-Phase Purge Tab (Point 34) -->
      <section id="tab-system" style="display:none;">
        <div class="section-card">
          <h2 style="font-size:1.1rem; font-weight:800; margin-bottom:1rem;">⚙️ الأمان والبنية التحتية وتصفير المنظومة</h2>
          <div style="display:grid; grid-template-columns:1fr 1fr; gap:1.25rem; margin-bottom:1.5rem;">
            <div style="background:rgba(255,255,255,0.02); padding:1.25rem; border-radius:12px; border:1px solid var(--border);">
              <h3 style="font-size:0.95rem; color:var(--cyan); margin-bottom:0.75rem;">بيانات الخادم (Cloudflare Workers)</h3>
              <p style="font-size:0.85rem; color:var(--text-sec); margin-bottom:0.4rem;">المسار المعتمد: <code>/dashboard</code> (على عنوان البيئة الحالية)</p>
              <p style="font-size:0.85rem; color:var(--text-sec); margin-bottom:0.4rem;">حالة البيئة: <strong id="sysEnv" style="color:var(--emerald);">-</strong></p>
              <p style="font-size:0.85rem; color:var(--text-sec); margin-bottom:0.4rem;">الموقع الجغرافي: <strong>Cloudflare Edge Network</strong></p>
              <p style="font-size:0.85rem; color:var(--text-sec);">قاعدة البيانات: <strong>Cloudflare D1 (مفعلة ومتصلة)</strong></p>
            </div>
            <div style="background:rgba(255,255,255,0.02); padding:1.25rem; border-radius:12px; border:1px solid var(--border);">
              <h3 style="font-size:0.95rem; color:var(--emerald); margin-bottom:0.75rem;">حماية الجلسة والمفاتيح السرية</h3>
              <p style="font-size:0.85rem; color:var(--text-sec); margin-bottom:0.4rem;">المفتاح السري: <code>TANWEER_OWNER_SECRET</code> (محمي في Cloudflare Secrets)</p>
              <p style="font-size:0.85rem; color:var(--text-sec); margin-bottom:0.4rem;">نوع الجلسة: <strong>HttpOnly Lax Secure Cookie</strong></p>
              <p style="font-size:0.85rem; color:var(--text-sec);">استقلالية الجلسة: <strong>مستقلة تماماً عن جلسات تطبيق الأندرويد</strong></p>
            </div>
          </div>

          <!-- Two-Phase Purge Card (Point 34, D-01) -->
          <div style="background:rgba(239, 68, 68, 0.05); border:1px solid rgba(239, 68, 68, 0.3); border-radius:14px; padding:1.5rem;">
            <div style="display:flex; align-items:center; justify-content:space-between; margin-bottom:0.5rem; flex-wrap:wrap; gap:0.5rem;">
              <div>
                <h3 style="font-size:1.05rem; font-weight:800; color:var(--ruby);">💣 التصفير الكلي لبيانات المنظومة (Two-Phase Data Purge)</h3>
                <p style="font-size:0.85rem; color:var(--text-sec); margin-top:0.25rem;">
                  إجراء أمني معتمد من مرحلتين: مسح كافة السجلات التشغيلية والأكاديمية وحسابات المستخدمين مع تدوير جيل البيانات <code>data_generation</code> لإعادة ضبط تطبيقات الطلاب تلقائياً.
                </p>
              </div>
              <button class="action-btn" onclick="openPurgeModal()" style="background:rgba(239, 68, 68, 0.2); border-color:var(--ruby); color:white; padding:0.6rem 1.25rem; font-weight:700;">
                المرحلة 1: فحص ومعاينة السجلات المتأثرة 🔍
              </button>
            </div>
            <div style="font-size:0.75rem; color:var(--amber);">⚠️ يتطلب هذا الإجراء إدخال مفتاح المالك السري <code>TANWEER_OWNER_SECRET</code> مسبقاً قبل المعاينة ولا يتم تخزينه في المتصفح.</div>
          </div>
        </div>
      </section>
    </div>
  </main>

  <!-- Role Change Modal -->
  <div class="modal-overlay" id="roleModal">
    <div class="modal-card">
      <div class="modal-title">تعديل رتبة المستخدم 👑</div>
      <div class="modal-sub" id="roleModalUser">-</div>

      <div class="form-group">
        <label for="modalNewRole">الرتبة الجديدة المعتمدة</label>
        <select class="form-control" id="modalNewRole" aria-label="الرتبة الجديدة">
          <option value="STUDENT">👤 طالب (STUDENT)</option>
          <option value="MODERATOR">🛡️ مسؤول / مشرف (MODERATOR)</option>
          <option value="TEACHER">🎓 أستاذ معتمد (TEACHER)</option>
          <option value="ADMIN">👑 مدير النظام (ADMIN)</option>
        </select>
      </div>

      <div class="form-group">
        <label for="modalRoleReason">مبرر التعديل (يسجل في سجل الرقابة)</label>
        <input type="text" class="form-control" id="modalRoleReason" aria-label="مبرر التعديل المسجل في سجل الرقابة" placeholder="مثلاً: تكليف بإشراف الشعبة أو معلم المادة">
      </div>

      <div class="modal-actions">
        <button class="action-btn" onclick="closeRoleModal()">إلغاء</button>
        <button class="action-btn approve" onclick="submitRoleChange()">حفظ واعتماد الرتبة</button>
      </div>
    </div>
  </div>

  <!-- Verification Code Modal -->
  <div class="modal-overlay" id="codeModal">
    <div class="modal-card" style="text-align:center;">
      <div style="font-size:2.5rem; margin-bottom:0.5rem;">🎉</div>
      <div class="modal-title" style="font-size:1.3rem;">تم اعتماد الطلب وتوليد رمز التفعيل ✨</div>
      <div class="modal-sub" id="codeModalSub">صالح لمدة 24 ساعة لمرة واحدة فقط</div>

      <div style="background:rgba(0, 229, 255, 0.08); border:2px dashed var(--cyan); border-radius:16px; padding:1.5rem; margin:1.5rem 0;">
        <div style="font-size:0.8rem; color:var(--text-sec); margin-bottom:0.5rem;">رمز التحقق السري (One-Time Activation Code)</div>
        <div style="font-size:2.4rem; font-weight:900; letter-spacing:4px; color:var(--cyan); font-family:monospace;" id="generatedCodeDisplay">----</div>
        <div style="font-size:0.75rem; color:var(--emerald); margin-top:0.5rem;">🔒 مشفر، محمي بعدد 5 محاولات، مرتبط بحساب المتقدم حصراً</div>
      </div>

      <div style="display:flex; gap:0.75rem; justify-content:center; flex-wrap:wrap;">
        <button class="action-btn" onclick="copyGeneratedCode()" style="padding:0.75rem 1.25rem; font-size:0.9rem;">📋 نسخ الرمز</button>
        <a id="whatsappSendBtn" target="_blank" class="action-btn approve" style="padding:0.75rem 1.25rem; font-size:0.9rem; text-decoration:none; display:inline-flex; align-items:center; gap:0.4rem;">💬 إرسال للمتقدم عبر WhatsApp</a>
        <button class="action-btn" onclick="closeCodeModal()" style="padding:0.75rem 1.25rem; font-size:0.9rem;">إغلاق</button>
      </div>
    </div>
  </div>

  <!-- User Detail Modal (Point 32) -->
  <div class="modal-overlay" id="userDetailModal">
    <div class="modal-card" style="max-width:750px; max-height:90vh; overflow-y:auto;">
      <div style="display:flex; justify-content:space-between; align-items:flex-start; margin-bottom:1rem;">
        <div>
          <div class="modal-title" id="udName" style="font-size:1.3rem;">تفاصيل المستخدم الشاملة 👤</div>
          <div class="modal-sub" id="udIdPhone">-</div>
        </div>
        <button class="action-btn" onclick="closeUserDetailModal()" style="font-size:1rem; padding:0.4rem 0.8rem;">✕</button>
      </div>

      <!-- Identity & Status Badges -->
      <div style="display:grid; grid-template-columns:repeat(auto-fit, minmax(140px, 1fr)); gap:0.75rem; margin-bottom:1.25rem;">
        <div style="background:rgba(255,255,255,0.02); padding:0.75rem; border-radius:10px; border:1px solid var(--border);">
          <div style="font-size:0.7rem; color:var(--text-muted);">الرتبة المنظومية</div>
          <div id="udRole" style="font-weight:700; color:var(--cyan); margin-top:0.25rem;">-</div>
        </div>
        <div style="background:rgba(255,255,255,0.02); padding:0.75rem; border-radius:10px; border:1px solid var(--border);">
          <div style="font-size:0.7rem; color:var(--text-muted);">حالة الحساب</div>
          <div id="udStatus" style="font-weight:700; margin-top:0.25rem;">-</div>
        </div>
        <div style="background:rgba(255,255,255,0.02); padding:0.75rem; border-radius:10px; border:1px solid var(--border);">
          <div style="font-size:0.7rem; color:var(--text-muted);">تاريخ الإنشاء</div>
          <div id="udCreatedAt" style="font-weight:700; color:var(--text-sec); margin-top:0.25rem;">-</div>
        </div>
        <div style="background:rgba(255,255,255,0.02); padding:0.75rem; border-radius:10px; border:1px solid var(--border);">
          <div style="font-size:0.7rem; color:var(--text-muted);">آخر نشاط</div>
          <div id="udLastActive" style="font-weight:700; color:var(--text-sec); margin-top:0.25rem;">-</div>
        </div>
      </div>

      <!-- Academic Activities Summary -->
      <div style="margin-bottom:1.25rem;">
        <h4 style="font-size:0.9rem; color:var(--cyan); margin-bottom:0.5rem;">📊 النشاط الأكاديمي والتفاعلي</h4>
        <div style="display:grid; grid-template-columns:repeat(4, 1fr); gap:0.5rem; text-align:center;">
          <div style="background:rgba(0,229,255,0.05); padding:0.6rem; border-radius:8px; border:1px solid var(--border);">
            <div style="font-size:1.1rem; font-weight:800; color:var(--cyan);" id="udCountContents">0</div>
            <div style="font-size:0.7rem; color:var(--text-sec);">دروس منشورة</div>
          </div>
          <div style="background:rgba(255,183,77,0.05); padding:0.6rem; border-radius:8px; border:1px solid var(--border);">
            <div style="font-size:1.1rem; font-weight:800; color:var(--amber);" id="udCountHomeworks">0</div>
            <div style="font-size:0.7rem; color:var(--text-sec);">واجبات مسندة</div>
          </div>
          <div style="background:rgba(239,83,80,0.05); padding:0.6rem; border-radius:8px; border:1px solid var(--border);">
            <div style="font-size:1.1rem; font-weight:800; color:var(--ruby);" id="udCountExams">0</div>
            <div style="font-size:0.7rem; color:var(--text-sec);">اختبارات</div>
          </div>
          <div style="background:rgba(0,230,118,0.05); padding:0.6rem; border-radius:8px; border:1px solid var(--border);">
            <div style="font-size:1.1rem; font-weight:800; color:var(--emerald);" id="udCountChat">0</div>
            <div style="font-size:0.7rem; color:var(--text-sec);">رسائل نقاش</div>
          </div>
        </div>
      </div>

      <!-- Group Memberships -->
      <div style="margin-bottom:1.25rem;">
        <h4 style="font-size:0.9rem; color:var(--cyan); margin-bottom:0.5rem;">🏫 الشعب والمجموعات المسجلة</h4>
        <div id="udGroupsList" style="font-size:0.85rem; color:var(--text-sec); display:flex; gap:0.5rem; flex-wrap:wrap;">-</div>
      </div>

      <!-- Active Sessions & Devices -->
      <div style="margin-bottom:1.25rem;">
        <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:0.5rem;">
          <h4 style="font-size:0.9rem; color:var(--cyan); margin:0;">📱 الجلسات والأجهزة النشطة</h4>
          <button class="action-btn reject" onclick="revokeUserAllSessionsFromModal()" style="font-size:0.75rem; padding:0.3rem 0.6rem;">إنهاء كل الجلسات 🚪</button>
        </div>
        <div class="table-container" style="max-height:180px; overflow-y:auto;">
          <table>
            <thead>
              <tr>
                <th>المعرف</th>
                <th>عنوان IP</th>
                <th>الجهاز / المتصفح</th>
                <th>تاريخ الجلسة</th>
                <th>إجراء</th>
              </tr>
            </thead>
            <tbody id="udSessionsTableBody">
              <tr><td colspan="5" style="text-align:center;">جاري الفحص...</td></tr>
            </tbody>
          </table>
        </div>
      </div>

      <!-- Role Audit Logs -->
      <div>
        <h4 style="font-size:0.9rem; color:var(--cyan); margin-bottom:0.5rem;">📜 تاريخ التعديلات والترقيات في الرقابة</h4>
        <div class="table-container" style="max-height:160px; overflow-y:auto;">
          <table>
            <thead>
              <tr>
                <th>العملية</th>
                <th>المنفذ</th>
                <th>التفاصيل</th>
                <th>التاريخ</th>
              </tr>
            </thead>
            <tbody id="udAuditTableBody">
              <tr><td colspan="4" style="text-align:center;">جاري الجلب...</td></tr>
            </tbody>
          </table>
        </div>
      </div>

      <!-- Credentials & Recovery Management (TA-16) -->
      <div style="margin-top:1.25rem; padding:1rem; border-radius:10px; background:rgba(0, 229, 255, 0.03); border:1px solid rgba(0, 229, 255, 0.2);">
        <h4 style="font-size:0.9rem; color:var(--cyan); margin:0 0 0.5rem 0;">🔑 إدارة بيانات الدخول ورمز الاسترداد البديل</h4>
        <div style="font-size:0.8rem; color:var(--text-sec); margin-bottom:0.75rem;">
          يمكن لمالك المنظومة إصدار رمز استرداد دائم جديد. تُحفظ بصمة للتحقق ونسخة مشفرة للتسليم الخاص داخل إشعارات حساب المستخدم، ولا يظهر الرمز في لوحة الإدارة.
        </div>
        <div style="display:flex; align-items:center; gap:0.75rem; flex-wrap:wrap; margin-bottom:0.5rem;">
          <label style="font-size:0.8rem; color:var(--text-sec); display:flex; align-items:center; gap:0.4rem; cursor:pointer;">
            <input type="checkbox" id="udReissueRevokeSessions" style="cursor:pointer;">
            إبطال الجلسات الحالية النشطة فوراً لضمان الأمان
          </label>
          <button class="action-btn" onclick="reissueUserCredentialsFromModal()" style="background:var(--cyan); color:#000; font-weight:700; padding:0.4rem 0.8rem; font-size:0.8rem;">
            ⚡ إصدار رمز استرداد جديد
          </button>
          <button class="action-btn reject" onclick="revokeUserRecoveryCodeFromModal()" style="padding:0.4rem 0.8rem; font-size:0.8rem;">
            إلغاء رمز الاسترداد الحالي
          </button>
        </div>
        <div id="udReissueResult" style="display:none; margin-top:0.5rem; padding:0.75rem; border-radius:8px; background:rgba(0,0,0,0.5); border:1px solid var(--border);"></div>
      </div>

      <div class="modal-actions" style="margin-top:1.25rem;">
        <button class="action-btn" onclick="closeUserDetailModal()">إغلاق</button>
      </div>
    </div>
  </div>

  <!-- Content Detail Modal (Point 30) -->
  <div class="modal-overlay" id="contentDetailModal">
    <div class="modal-card" style="max-width:700px; max-height:90vh; overflow-y:auto;">
      <div style="display:flex; justify-content:space-between; align-items:flex-start; margin-bottom:1rem;">
        <div>
          <div class="modal-title" id="cdTitle" style="font-size:1.3rem;">تفاصيل الدرس ومرفقاته 📖</div>
          <div class="modal-sub" id="cdSubjectGroup">-</div>
        </div>
        <button class="action-btn" onclick="closeContentDetailModal()" style="font-size:1rem; padding:0.4rem 0.8rem;">✕</button>
      </div>

      <div style="display:grid; grid-template-columns:repeat(3, 1fr); gap:0.5rem; margin-bottom:1rem; font-size:0.8rem;">
        <div style="background:rgba(255,255,255,0.02); padding:0.6rem; border-radius:8px; border:1px solid var(--border);">
          <div style="color:var(--text-muted);">تاريخ الدرس (Study Date)</div>
          <div id="cdStudyDate" style="color:var(--cyan); font-weight:700; margin-top:0.2rem;">-</div>
        </div>
        <div style="background:rgba(255,255,255,0.02); padding:0.6rem; border-radius:8px; border:1px solid var(--border);">
          <div style="color:var(--text-muted);">الكاتب / الأستاذ</div>
          <div id="cdAuthor" style="color:var(--text-pri); font-weight:700; margin-top:0.2rem;">-</div>
        </div>
        <div style="background:rgba(255,255,255,0.02); padding:0.6rem; border-radius:8px; border:1px solid var(--border);">
          <div style="color:var(--text-muted);">التفاعل</div>
          <div id="cdMetrics" style="color:var(--emerald); font-weight:700; margin-top:0.2rem;">-</div>
        </div>
      </div>

      <div style="margin-bottom:1.25rem;">
        <h4 style="font-size:0.85rem; color:var(--text-muted); margin-bottom:0.4rem;">المحتوى والشرح:</h4>
        <div id="cdDescription" style="background:rgba(0,0,0,0.3); border:1px solid var(--border); border-radius:10px; padding:1rem; font-size:0.9rem; line-height:1.6; white-space:pre-wrap; max-height:220px; overflow-y:auto;">-</div>
      </div>

      <div>
        <h4 style="font-size:0.85rem; color:var(--cyan); margin-bottom:0.6rem;">🖼️ الصور والمرفقات المرتبطة بالدرس (<span id="cdMediaCount">0</span>):</h4>
        <div id="cdMediaGrid" style="display:grid; grid-template-columns:repeat(auto-fill, minmax(130px, 1fr)); gap:0.75rem;">
          <div style="color:var(--text-muted); font-size:0.8rem; grid-column:1/-1;">لا توجد مرفقات صورية</div>
        </div>
      </div>

      <div class="modal-actions" style="margin-top:1.5rem;">
        <button class="action-btn" onclick="closeContentDetailModal()">إغلاق</button>
      </div>
    </div>
  </div>

  <!-- Homework Detail Modal (D-06) -->
  <div class="modal-overlay" id="homeworkDetailModal">
    <div class="modal-card" style="max-width:720px; max-height:90vh; overflow-y:auto;">
      <div style="display:flex; justify-content:space-between; align-items:flex-start; margin-bottom:1rem;">
        <div>
          <div class="modal-title" id="hdTitle" style="font-size:1.3rem;">تفاصيل الواجب المدرسي ومرفقاته 📝</div>
          <div class="modal-sub" id="hdSubjectGroup">-</div>
        </div>
        <button class="action-btn" onclick="closeHomeworkDetailModal()" style="font-size:1rem; padding:0.4rem 0.8rem;">✕</button>
      </div>

      <div style="display:grid; grid-template-columns:repeat(auto-fit, minmax(130px, 1fr)); gap:0.5rem; margin-bottom:1rem; font-size:0.8rem;">
        <div style="background:rgba(255,255,255,0.02); padding:0.6rem; border-radius:8px; border:1px solid var(--border);">
          <div style="color:var(--text-muted);">تاريخ الدرس</div>
          <div id="hdStudyDate" style="color:var(--cyan); font-weight:700; margin-top:0.2rem;">-</div>
        </div>
        <div style="background:rgba(255,255,255,0.02); padding:0.6rem; border-radius:8px; border:1px solid var(--border);">
          <div style="color:var(--text-muted);">تاريخ الاستحقاق</div>
          <div id="hdDueDate" style="color:var(--amber); font-weight:700; margin-top:0.2rem;">-</div>
        </div>
        <div style="background:rgba(255,255,255,0.02); padding:0.6rem; border-radius:8px; border:1px solid var(--border);">
          <div style="color:var(--text-muted);">نوع المهمة</div>
          <div id="hdTaskType" style="color:var(--emerald); font-weight:700; margin-top:0.2rem;">-</div>
        </div>
        <div style="background:rgba(255,255,255,0.02); padding:0.6rem; border-radius:8px; border:1px solid var(--border);">
          <div style="color:var(--text-muted);">الكاتب / الأستاذ</div>
          <div id="hdAuthor" style="color:var(--text-pri); font-weight:700; margin-top:0.2rem;">-</div>
        </div>
      </div>

      <div style="display:grid; grid-template-columns:1fr 1fr; gap:0.5rem; margin-bottom:1rem; font-size:0.8rem;">
        <div style="background:rgba(255,255,255,0.02); padding:0.6rem; border-radius:8px; border:1px solid var(--border);">
          <div style="color:var(--text-muted);">أرقام الصفحات المطلوبة:</div>
          <div id="hdPages" style="color:var(--text-pri); font-weight:700; margin-top:0.2rem;">-</div>
        </div>
        <div style="background:rgba(255,255,255,0.02); padding:0.6rem; border-radius:8px; border:1px solid var(--border);">
          <div style="color:var(--text-muted);">أرقام الأسئلة / التمارين:</div>
          <div id="hdQuestions" style="color:var(--text-pri); font-weight:700; margin-top:0.2rem;">-</div>
        </div>
      </div>

      <div style="margin-bottom:1.25rem;">
        <h4 style="font-size:0.85rem; color:var(--text-muted); margin-bottom:0.4rem;">تفاصيل وتعليمات الواجب:</h4>
        <div id="hdDetails" style="background:rgba(0,0,0,0.3); border:1px solid var(--border); border-radius:10px; padding:1rem; font-size:0.9rem; line-height:1.6; white-space:pre-wrap; max-height:200px; overflow-y:auto;">-</div>
      </div>

      <div>
        <h4 style="font-size:0.85rem; color:var(--cyan); margin-bottom:0.6rem;">🖼️ الصور والمرفقات (<span id="hdMediaCount">0</span>):</h4>
        <div id="hdMediaGrid" style="display:grid; grid-template-columns:repeat(auto-fill, minmax(130px, 1fr)); gap:0.75rem;">
          <div style="color:var(--text-muted); font-size:0.8rem; grid-column:1/-1;">لا توجد صور مرفقة</div>
        </div>
      </div>

      <div class="modal-actions" style="margin-top:1.5rem; display:flex; justify-content:space-between;">
        <button id="hdDeleteBtn" class="action-btn reject" style="font-size:0.85rem;">حذف الواجب 🗑️</button>
        <button class="action-btn" onclick="closeHomeworkDetailModal()">إغلاق</button>
      </div>
    </div>
  </div>

  <!-- Dedicated System Purge Modal (D-01) -->
  <div class="modal-overlay" id="purgeModal" style="z-index:9990;">
    <div class="modal-card" style="max-width:780px; max-height:92vh; overflow-y:auto; border-color:rgba(239, 68, 68, 0.4); box-shadow:0 10px 40px rgba(239, 68, 68, 0.2);">
      <div style="display:flex; justify-content:space-between; align-items:flex-start; margin-bottom:1rem;">
        <div>
          <div class="modal-title" style="font-size:1.3rem; color:var(--ruby);">💣 تصفير المنظومة وتدوير جيل البيانات (Two-Phase Purge)</div>
          <div class="modal-sub">إجراء استثنائي لمسح البيانات التشغيلية وإعادة ضبط أجهزة الطلاب تلقائياً</div>
        </div>
        <button class="action-btn" onclick="closePurgeModal()" style="font-size:1rem; padding:0.4rem 0.8rem;">✕</button>
      </div>

      <!-- Stage 1: Secret Verification -->
      <div id="purgeStage1Section" style="background:rgba(255,255,255,0.02); border:1px solid var(--border); border-radius:12px; padding:1.25rem; margin-bottom:1.25rem;">
        <div style="display:flex; align-items:center; gap:0.5rem; margin-bottom:0.75rem;">
          <span style="background:var(--ruby); color:white; border-radius:50%; width:24px; height:24px; display:inline-flex; align-items:center; justify-content:center; font-size:0.8rem; font-weight:800;">1</span>
          <h4 style="font-size:0.95rem; color:var(--text-pri); font-weight:700; margin:0;">المرحلة الأولى: إدخال المفتاح السري المعتمد للمالك</h4>
        </div>
        <p style="font-size:0.82rem; color:var(--text-sec); margin-bottom:1rem;">
          لحماية المنظومة من التصفير العرضي، لن يتم فحص أو معاينة الجداول حتى يتم التحقق من صحة مفتاح المالك السري أولاً. (لا يتم حفظ المفتاح في التخزين المحلي).
        </p>
        <div style="display:flex; gap:0.75rem; flex-wrap:wrap;">
          <input type="password" id="purgeStage1Secret" aria-label="مفتاح مالك النظام للتحقق من التصفير" class="form-control" placeholder="أدخل TANWEER_OWNER_SECRET" style="flex:1; min-width:240px;">
          <button id="purgeStage1Btn" class="action-btn approve" onclick="submitPurgeStage1()" style="padding:0.6rem 1.25rem;">
            التحقق وفحص السجلات المتأثرة 🔍
          </button>
        </div>
        <div id="purgeStage1Error" style="color:var(--ruby); font-size:0.85rem; margin-top:0.75rem; display:none;"></div>
      </div>

      <!-- Stage 2: Preview & Execution (Rendered after secret verified) -->
      <div id="purgeStage2Section" style="display:none;">
        <div style="background:rgba(0, 229, 255, 0.05); border:1px solid rgba(0, 229, 255, 0.2); border-radius:12px; padding:1.25rem; margin-bottom:1.25rem;">
          <div style="display:flex; align-items:center; gap:0.5rem; margin-bottom:0.75rem;">
            <span style="background:var(--emerald); color:white; border-radius:50%; width:24px; height:24px; display:inline-flex; align-items:center; justify-content:center; font-size:0.8rem; font-weight:800;">✓</span>
            <h4 style="font-size:0.95rem; color:var(--emerald); font-weight:700; margin:0;">تم التحقق من هوية المالك بنجاح — معاينة نطاق الحذف والتصفير</h4>
          </div>

          <div style="display:grid; grid-template-columns:repeat(auto-fit, minmax(180px, 1fr)); gap:0.75rem; margin-bottom:1rem;">
            <div style="background:rgba(0,0,0,0.3); padding:0.75rem; border-radius:8px; border:1px solid var(--border);">
              <div style="font-size:0.75rem; color:var(--text-muted);">إجمالي السجلات المستهدفة</div>
              <div id="purgeTotalRecordsDisplay" style="font-size:1.4rem; font-weight:900; color:var(--ruby); margin-top:0.25rem;">0</div>
            </div>
            <div style="background:rgba(0,0,0,0.3); padding:0.75rem; border-radius:8px; border:1px solid var(--border);">
              <div style="font-size:0.75rem; color:var(--text-muted);">الجيل الجديد المقترح</div>
              <div id="purgeNextGenDisplay" style="font-size:0.9rem; font-weight:700; color:var(--cyan); margin-top:0.4rem; font-family:monospace;">-</div>
            </div>
          </div>

          <div style="margin-bottom:1rem;">
            <div style="font-size:0.85rem; font-weight:700; color:var(--text-pri); margin-bottom:0.5rem;">جداول يتم مسحها بالكامل (31 جدول):</div>
            <div id="purgeFullyPurgedGrid" style="display:grid; grid-template-columns:repeat(auto-fill, minmax(140px, 1fr)); gap:0.4rem; max-height:160px; overflow-y:auto; padding:0.5rem; background:rgba(0,0,0,0.2); border-radius:8px;"></div>
          </div>

          <div style="margin-bottom:1rem;">
            <div style="font-size:0.85rem; font-weight:700; color:var(--amber); margin-bottom:0.5rem;">جداول يتم مسحها جزئياً مع استثناء وحفظ حساب وعضويات المالك:</div>
            <div id="purgePartiallyPurgedBox" style="font-size:0.8rem; color:var(--text-sec); background:rgba(0,0,0,0.2); padding:0.6rem; border-radius:8px;"></div>
          </div>

          <div>
            <div style="font-size:0.85rem; font-weight:700; color:var(--emerald); margin-bottom:0.5rem;">جداول محفوظة:</div>
            <div id="purgePreservedBox" style="font-size:0.8rem; color:var(--text-sec); background:rgba(0,0,0,0.2); padding:0.6rem; border-radius:8px;"></div>
          </div>
        </div>

        <!-- Phase 2: Confirmation & Execution -->
        <div style="background:rgba(239, 68, 68, 0.08); border:1px solid rgba(239, 68, 68, 0.4); border-radius:12px; padding:1.25rem;">
          <div style="display:flex; align-items:center; gap:0.5rem; margin-bottom:0.75rem;">
            <span style="background:var(--ruby); color:white; border-radius:50%; width:24px; height:24px; display:inline-flex; align-items:center; justify-content:center; font-size:0.8rem; font-weight:800;">2</span>
            <h4 style="font-size:0.95rem; color:var(--ruby); font-weight:800; margin:0;">المرحلة الثانية: تأكيد التنفيذ الفعلي النهائي</h4>
          </div>
          <p style="font-size:0.82rem; color:var(--text-sec); margin-bottom:1rem;">
            اكتب كلمة <strong>YES</strong> بحروف كبيرة للتأكيد والبدء الفوري في تفريغ الجداول وتدوير <code>data_generation</code>:
          </p>
          <div style="display:flex; gap:0.75rem; flex-wrap:wrap; align-items:center;">
            <input type="text" id="purgeConfirmYesInput" aria-label="اكتب YES لتأكيد التصفير الشامل" class="form-control" placeholder="اكتب YES للتأكيد" style="max-width:200px; text-align:center; font-weight:900; letter-spacing:2px; color:var(--ruby);" oninput="checkPurgeConfirmMatch()">
            <button id="executePurgeFinalBtn" class="action-btn reject" onclick="executePurgeFinal()" disabled style="padding:0.75rem 1.5rem; font-weight:800; opacity:0.5; cursor:not-allowed;">
              تنفيذ التصفير الشامل وتدوير الجيل فورياً 💣
            </button>
          </div>
        </div>
      </div>

      <div class="modal-actions" style="margin-top:1.5rem;">
        <button class="action-btn" onclick="closePurgeModal()">إغلاق وإلغاء</button>
      </div>
    </div>
  </div>

  <!-- Media Lightbox Modal -->
  <div class="modal-overlay" id="mediaLightboxModal" style="z-index:9999;" onclick="closeMediaLightbox()">
    <div style="position:relative; max-width:90vw; max-height:90vh; text-align:center;" onclick="event.stopPropagation()">
      <button class="action-btn" onclick="closeMediaLightbox()" style="position:absolute; top:-40px; right:0; background:rgba(0,0,0,0.8); border:none; color:white; font-size:1.2rem; padding:0.3rem 0.8rem; border-radius:50%;">✕</button>
      <img id="lightboxImg" src="" alt="مرفق الدرس" style="max-width:100%; max-height:85vh; border-radius:12px; box-shadow:0 10px 40px rgba(0,0,0,0.8); border:1px solid var(--border);">
    </div>
  </div>

  <!-- Create Holiday Modal (Point 35) -->
  <div class="modal-overlay" id="holidayModal">
    <div class="modal-card">
      <div class="modal-title">إعلان إجازة مدرسية رسمية 🌴</div>
      <div class="modal-sub">يتم تثبيت الإجازة في التقويم الدراسي والشعب المحددة</div>

      <div class="form-group">
        <label for="holidayTitle">عنوان الإجازة (مثال: إجازة عيد الاستقلال / إجازة رسمية)</label>
        <input type="text" class="form-control" id="holidayTitle" placeholder="مثلاً: إجازة نهاية الأسبوع الرسمية">
      </div>

      <div class="form-group">
        <label for="holidayDate">تاريخ الإجازة (YYYY-MM-DD)</label>
        <input type="date" class="form-control" id="holidayDate">
      </div>

      <div class="form-group">
        <label for="holidayGroupId">نطاق الإجازة</label>
        <select class="form-control" id="holidayGroupId">
          <option value="all">🏫 كامل المدرسة (جميع الشعب والمراحل)</option>
        </select>
      </div>

      <div class="form-group">
        <label for="holidayReason">السبب والمبرر الإداري الرسمي (إلزامي) ⚠️</label>
        <textarea class="form-control" id="holidayReason" rows="2" placeholder="اكتب سبب ومبرر اعتماد الإجازة لتوثيقها بالسجلات..."></textarea>
      </div>

      <div class="modal-actions">
        <button class="action-btn" onclick="closeHolidayModal()">إلغاء</button>
        <button class="action-btn approve" onclick="submitCreateHoliday()">اعتماد وتثبيت الإجازة 🌴</button>
      </div>
    </div>
  </div>

  <div class="toast" id="toast"></div>

  <script>
    function escapeHtml(str) {
      if (str === null || str === undefined) return '';
      return String(str)
        .replace(/&/g, '&amp;')
        .replace(/</g, '&lt;')
        .replace(/>/g, '&gt;')
        .replace(/"/g, '&quot;')
        .replace(/'/g, '&#39;');
    }

    let activeUserId = '';
    let searchTimeout = null;

    // Pagination state across dashboard entities (Point 31)
    const pagination = {
      users: { offset: 0, limit: 15 },
      contents: { offset: 0, limit: 15 },
      homeworks: { offset: 0, limit: 15 },
      exams: { offset: 0, limit: 15 },
      events: { offset: 0, limit: 15 },
      issues: { offset: 0, limit: 15 },
      chat: { offset: 0, limit: 20 },
      audit: { offset: 0, limit: 20 }
    };

    function showToast(msg) {
      const t = document.getElementById('toast');
      t.textContent = msg;
      t.style.display = 'block';
      setTimeout(() => { t.style.display = 'none'; }, 3000);
    }

    function renderPaginationControls(containerId, offset, limit, count, totalCount, onPageFnName) {
      const container = document.getElementById(containerId);
      if (!container) return;
      if (totalCount === undefined || totalCount === null) totalCount = count;
      const start = totalCount === 0 ? 0 : offset + 1;
      const end = Math.min(offset + count, totalCount);

      const hasPrev = offset > 0;
      const prevOffset = Math.max(0, offset - limit);
      const hasNext = offset + limit < totalCount;
      const nextOffset = offset + limit;

      container.innerHTML = \`
        <div style="font-size:0.85rem; color:var(--text-sec);">
          عرض <strong>\${start}</strong> - <strong>\${end}</strong> من إجمالي <strong style="color:var(--cyan);">\${totalCount}</strong> سجل
        </div>
        <div style="display:flex; gap:0.5rem;">
          <button class="action-btn" \${!hasPrev ? 'disabled style="opacity:0.4; cursor:not-allowed;"' : ''} onclick="\${onPageFnName}(\${prevOffset})">السابق ◀</button>
          <button class="action-btn" \${!hasNext ? 'disabled style="opacity:0.4; cursor:not-allowed;"' : ''} onclick="\${onPageFnName}(\${nextOffset})">التالي ▶</button>
        </div>
      \`;
    }

    function switchTab(tabId) {
      document.querySelectorAll('.nav-item').forEach(el => {
        el.classList.remove('active');
        el.removeAttribute('aria-current');
      });
      const activeNav = Array.from(document.querySelectorAll('.nav-item')).find(el => el.dataset.tab === tabId);
      if (activeNav) {
        activeNav.classList.add('active');
        activeNav.setAttribute('aria-current', 'page');
      }

      const tabs = [
        'overview', 'users', 'roles', 'teachers', 'moderators', 'admins', 'groups', 
        'requests', 'academic', 'contents', 'homeworks', 'exams', 'events', 'holidays',
        'issues', 'bug-reports', 'schedules', 'decisions', 'chat', 'corrections', 'sql', 'audit', 'system'
      ];
      tabs.forEach(t => {
        const el = document.getElementById('tab-' + t);
        if (el) el.style.display = t === tabId ? 'block' : 'none';
      });

      const titles = {
        overview: 'نظرة عامة على المنظومة',
        users: 'إدارة المستخدمين والحسابات والرتب',
        roles: 'هيكل الرتب والصلاحيات المنظومية (Roles)',
        teachers: 'هيئة التدريس والمعلمون المعتمدون',
        moderators: 'مسؤولو الشعب والمشرفون',
        admins: 'مدراء النظام',
        groups: 'الشعب والمجموعات الرسمية',
        requests: 'طلبات ترقية الرتب (Role Requests)',
        academic: 'النشاط الأكاديمي والمحتوى',
        contents: 'سجل الدروس المنهجية والمرفقات',
        homeworks: 'سجل الواجبات المدرسية والاختبارات',
        exams: 'سجل الاختبارات والتقييمات',
        events: 'الأحداث والمناسبات المدرسية',
        holidays: 'إدارة الإجازات المدرسية الرسمية',
        issues: 'بنك الأسئلة والاستفسارات الأكاديمية',
        'bug-reports': 'بلاغات أعطال التطبيق ومتابعتها',
        schedules: 'الجداول المعتمدة وتوزيع الحصص',
        decisions: 'القرارات الجماعية والتصويتات (Governance)',
        chat: 'رسائل نقاش الشعب والساحات',
        corrections: 'طلبات تصحيح المحتوى والدروس',
        sql: 'استوديو SQL المباشر لقاعدة البيانات (D1 Studio)',
        audit: 'سجل الرقابة والعمليات الإدارية',
        system: 'إعدادات النظام وتصفير البيانات'
      };
      document.getElementById('pageTitle').textContent = titles[tabId] || 'غرفة التحكم';

      const mobileNav = document.getElementById('dashboardNav');
      const ownerInfo = document.querySelector('.owner-info');
      if (mobileNav?.classList.contains('mobile-open')) {
        mobileNav.classList.remove('mobile-open');
        ownerInfo?.classList.remove('mobile-open');
      }

      if (tabId === 'overview') loadStats();
      if (tabId === 'users') loadUsers(0);
      if (tabId === 'roles') loadRoles();
      if (tabId === 'teachers') loadTeachers();
      if (tabId === 'moderators') loadModerators();
      if (tabId === 'admins') loadAdmins();
      if (tabId === 'requests') loadRequests();
      if (tabId === 'groups') loadGroups();
      if (tabId === 'contents') loadContents(0);
      if (tabId === 'homeworks') { loadHomeworks(0); loadExams(0); }
      if (tabId === 'exams') loadExams(0);
      if (tabId === 'events') loadEvents(0);
      if (tabId === 'holidays') loadHolidays();
      if (tabId === 'issues') loadIssues(0);
      if (tabId === 'bug-reports') loadOwnerBugReports(0);
      if (tabId === 'schedules') loadSchedules();
      if (tabId === 'decisions') loadDecisions();
      if (tabId === 'chat') { loadGroupsForChat(); loadChatMessages(0); }
      if (tabId === 'corrections') loadCorrections();
      if (tabId === 'sql') document.getElementById('sqlQuery')?.focus();
      if (tabId === 'audit') loadAudit(0);
    }

    function dashboardResponseMessage(data, fallback) {
      const rawError = data?.error;
      const errorMessage = typeof rawError === 'string' ? rawError : (typeof rawError?.message === 'string' ? rawError.message : '');
      const serverMessage = typeof data?.message === 'string' ? data.message : '';
      return (errorMessage || serverMessage || fallback || 'تعذر إكمال الطلب').trim();
    }

    function dashboardMutationSucceeded(response, data) {
      return response?.ok === true && data?.success === true;
    }

    function dashboardMutationFailureMessage(response, data, fallback) {
      if (response?.ok !== true && data?.success === true) return 'لم يؤكد الخادم نجاح العملية عبر HTTP؛ تحقق قبل إعادة المحاولة.';
      return dashboardResponseMessage(data, fallback);
    }

    function renderDashboardTableError(tbody, colspan, data, fallback, retryAction) {
      if (!tbody) return;
      const message = escapeHtml(dashboardResponseMessage(data, fallback));
      const retry = typeof retryAction === 'string' && /^[A-Za-z][A-Za-z0-9_]*$/.test(retryAction)
        ? '<button type="button" class="action-btn" style="margin-inline-start:0.5rem;" onclick="' + retryAction + '()">إعادة المحاولة</button>'
        : '';
      tbody.innerHTML = '<tr><td colspan="' + String(colspan) + '" role="alert" style="text-align:center; color:var(--ruby); padding:1rem;">' + message + retry + '</td></tr>';
    }

    function renderDashboardTableEmpty(tbody, colspan, message) {
      if (!tbody) return;
      tbody.innerHTML = '<tr><td colspan="' + String(colspan) + '" role="status" style="text-align:center; color:var(--text-sec); padding:1rem;">' + escapeHtml(message) + '</td></tr>';
    }

    function renderDashboardPanelError(container, data, fallback, retryAction) {
      if (!container) return;
      const message = escapeHtml(dashboardResponseMessage(data, fallback));
      const retry = typeof retryAction === 'string' && /^[A-Za-z][A-Za-z0-9_]*$/.test(retryAction)
        ? '<button type="button" class="action-btn" style="margin-inline-start:0.5rem;" onclick="' + retryAction + '()">إعادة المحاولة</button>'
        : '';
      container.innerHTML = '<div role="alert" style="text-align:center; color:var(--ruby); grid-column:1/-1; padding:1rem;">' + message + retry + '</div>';
    }

    function renderDashboardPanelEmpty(container, message) {
      if (!container) return;
      container.innerHTML = '<div role="status" style="text-align:center; color:var(--text-sec); grid-column:1/-1; padding:1rem;">' + escapeHtml(message) + '</div>';
    }

    function setDashboardSelectError(select, message) {
      if (!select) return;
      select.innerHTML = '<option value="">' + escapeHtml(message) + '</option>';
      select.setAttribute('aria-invalid', 'true');
      select.title = message;
    }

    function clearDashboardSelectError(select) {
      if (!select) return;
      select.removeAttribute('aria-invalid');
      select.removeAttribute('title');
    }

    function showOverviewLoadNotice(message, isError = false) {
      const notice = document.getElementById('overviewLoadNotice');
      if (!notice) return;
      notice.textContent = message || '';
      notice.hidden = !message;
      notice.style.color = isError ? 'var(--ruby)' : 'var(--text-sec)';
      notice.setAttribute('role', isError ? 'alert' : 'status');
    }

    function dashboardCountText(value) {
      if (value === null || value === undefined || value === '') return '—';
      const number = Number(value);
      return Number.isFinite(number) && number >= 0 ? String(value) : '—';
    }

    async function loadStats() {
      showOverviewLoadNotice('جارٍ التحقق من إحصاءات المنظومة...');
      try {
        const res = await fetch('/api/dashboard/stats');
        const data = await res.json();
        const s = data?.stats;
        const counts = [
          s?.users?.total, s?.teachers, s?.moderators, s?.administrators, s?.groups,
          s?.roleRequests?.pending, s?.content, s?.homework, s?.exams, s?.events,
          s?.schedules?.slots, s?.issues, s?.chat, s?.media, s?.votes,
          s?.security?.activeSessions, s?.auditLog
        ];
        const validCounts = counts.every(value => value !== null && value !== undefined && value !== '' &&
          Number.isFinite(Number(value)) && Number(value) >= 0);
        if (!res.ok || data?.success !== true || !s?.system?.environment || !validCounts) {
          showOverviewLoadNotice(dashboardResponseMessage(data, 'تعذر تحديث الإحصاءات؛ الأرقام الظاهرة — إن وُجدت — هي آخر لقطة مؤكدة.'), true);
          return;
        }
        document.getElementById('statUsers').textContent = dashboardCountText(s.users.total);
        document.getElementById('statTeachers').textContent = dashboardCountText(s.teachers);
        document.getElementById('statModerators').textContent = dashboardCountText(s.moderators);
        document.getElementById('statAdmins').textContent = dashboardCountText(s.administrators);
        document.getElementById('statGroups').textContent = dashboardCountText(s.groups);
        document.getElementById('statPendingRequests').textContent = dashboardCountText(s.roleRequests.pending);
        document.getElementById('statContents').textContent = dashboardCountText(s.content);
        document.getElementById('statHomeworks').textContent = dashboardCountText(s.homework);
        document.getElementById('statExams').textContent = dashboardCountText(s.exams);
        document.getElementById('statEvents').textContent = dashboardCountText(s.events);
        document.getElementById('statSchedules').textContent = dashboardCountText(s.schedules.slots);
        document.getElementById('statIssues').textContent = dashboardCountText(s.issues);
        document.getElementById('statChat').textContent = dashboardCountText(s.chat);
        document.getElementById('statMedia').textContent = dashboardCountText(s.media);
        document.getElementById('statVotes').textContent = dashboardCountText(s.votes);
        document.getElementById('statSecurity').textContent = dashboardCountText(s.security.activeSessions);
        document.getElementById('statAudit').textContent = dashboardCountText(s.auditLog);
        document.getElementById('sysEnv').textContent = s.system.environment;
        const badge = document.getElementById('requestsBadge');
        if (badge) {
          badge.textContent = dashboardCountText(s.roleRequests.pending);
          badge.style.display = Number(s.roleRequests.pending) > 0 ? 'inline-block' : 'none';
        }
        showOverviewLoadNotice('');
      } catch (e) {
        showOverviewLoadNotice('تعذر الاتصال بالخادم لتحديث الإحصاءات؛ الأرقام الظاهرة — إن وُجدت — هي آخر لقطة مؤكدة.', true);
        console.error('Owner Dashboard statistics refresh failed', e);
      }
    }

    function toggleMobileMenu() {
      const nav = document.getElementById('dashboardNav');
      const ownerInfo = document.querySelector('.owner-info');
      const menuButton = document.querySelector('.menu-toggle-btn');
      if (!nav) return;

      const isOpen = nav.classList.toggle('mobile-open');
      if (ownerInfo) ownerInfo.classList.toggle('mobile-open', isOpen);
      if (menuButton) {
        menuButton.setAttribute('aria-expanded', String(isOpen));
        menuButton.setAttribute('aria-label', isOpen ? 'إغلاق قائمة التنقل' : 'فتح قائمة التنقل');
      }
    }
    function debounceUserSearch() {
      clearTimeout(searchTimeout);
      searchTimeout = setTimeout(() => loadUsers(0), 300);
    }

    function debounceContentSearch() {
      clearTimeout(searchTimeout);
      searchTimeout = setTimeout(() => loadContents(0), 300);
    }

    function debounceHomeworkSearch() {
      clearTimeout(searchTimeout);
      searchTimeout = setTimeout(() => loadHomeworks(0), 300);
    }

    function debounceExamSearch() {
      clearTimeout(searchTimeout);
      searchTimeout = setTimeout(() => loadExams(0), 300);
    }

    function debounceEventSearch() {
      clearTimeout(searchTimeout);
      searchTimeout = setTimeout(() => loadEvents(0), 300);
    }

    function debounceChatSearch() {
      clearTimeout(searchTimeout);
      searchTimeout = setTimeout(() => loadChatMessages(0), 300);
    }

    async function loadUsers(offset = 0) {
      pagination.users.offset = offset;
      const q = document.getElementById('userSearch')?.value || '';
      const role = document.getElementById('userRoleFilter')?.value || 'ALL';
      const status = document.getElementById('userStatusFilter')?.value || 'ALL';
      const tbody = document.getElementById('usersTableBody');
      tbody.innerHTML = '<tr><td colspan="7" style="text-align:center;">جاري البحث والتحميل...</td></tr>';

      try {
        const url = \`/api/dashboard/users?q=\${encodeURIComponent(q)}&role=\${encodeURIComponent(role)}&status=\${encodeURIComponent(status)}&offset=\${offset}&limit=\${pagination.users.limit}\`;
        const res = await fetch(url);
        const data = await res.json();
        if (!res.ok || data?.success !== true || !Array.isArray(data.users)) {
          renderDashboardTableError(tbody, 7, data, 'تعذر تحميل حسابات المستخدمين', 'loadUsers');
          return;
        }
        if (data.users.length === 0) {
          renderDashboardTableEmpty(tbody, 7, 'لا توجد حسابات مطابقة لعبارة البحث.');
          renderPaginationControls('usersPagination', data.offset ?? offset, data.limit ?? pagination.users.limit, data.count ?? 0, data.totalCount ?? 0, 'loadUsers');
          return;
        }

        renderPaginationControls('usersPagination', data.offset || 0, data.limit || pagination.users.limit, data.count, data.totalCount, 'loadUsers');

        tbody.innerHTML = data.users.map(u => {
          const safeId = escapeHtml(u.id);
          const safeName = escapeHtml(u.fullName);
          const safePhone = escapeHtml(u.phoneNumber);
          const safeGrade = escapeHtml(u.gradeId);
          const safeSection = escapeHtml(u.sectionId);
          const safeRole = escapeHtml(u.role);
          const roleClass = safeRole.toLowerCase();
          const roleName = {
            STUDENT: '👤 طالب',
            MODERATOR: '🛡️ مشرف',
            TEACHER: '🎓 أستاذ',
            ADMIN: '👑 مدير',
            SYSTEM_OWNER: '🔐 مالك'
          }[u.role] || safeRole;

          const isFrozen = u.status === 'DISABLED';
          const statusBadge = isFrozen 
            ? '<span class="badge disabled">❄️ مجمّد</span>'
            : '<span class="badge active">🟢 نشط</span>';

          const freezeBtn = isFrozen
            ? \`<button class="action-btn unfreeze" data-id="\${safeId}" data-name="\${safeName}" onclick="enableUser(this.getAttribute('data-id'), this.getAttribute('data-name'))">تنشيط 🟢</button>\`
            : \`<button class="action-btn freeze" data-id="\${safeId}" data-name="\${safeName}" onclick="disableUser(this.getAttribute('data-id'), this.getAttribute('data-name'))">تجميد ❄️</button>\`;

          return \`<tr>
            <td>
              <strong style="cursor:pointer; color:var(--cyan); text-decoration:underline;" data-id="\${safeId}" onclick="openUserDetailModal(this.getAttribute('data-id'))">\${safeName}</strong>
            </td>
            <td><code style="color:var(--cyan);">\${safePhone}</code></td>
            <td>الصف \${safeGrade} — شعبة (\${safeSection})</td>
            <td><span class="badge \${roleClass}">\${roleName}</span></td>
            <td>\${statusBadge}</td>
            <td>\${new Date(u.createdAt).toLocaleDateString('ar-EG')}</td>
            <td>
              <div style="display:flex; gap:0.4rem; flex-wrap:wrap;">
                <button class="action-btn" data-id="\${safeId}" onclick="openUserDetailModal(this.getAttribute('data-id'))">التفاصيل 👤</button>
                <button class="action-btn" data-id="\${safeId}" data-name="\${safeName}" data-role="\${safeRole}" onclick="openRoleModal(this.getAttribute('data-id'), this.getAttribute('data-name'), this.getAttribute('data-role'))">تعديل الرتبة 👑</button>
                \${freezeBtn}
                <button class="action-btn reject" data-id="\${safeId}" data-name="\${safeName}" onclick="revokeSessions(this.getAttribute('data-id'), this.getAttribute('data-name'))">إنهاء الجلسات 🚪</button>
              </div>
            </td>
          </tr>\`;
        }).join('');
      } catch (e) {
        tbody.innerHTML = '<tr><td colspan="7" style="text-align:center; color:var(--ruby);">فشل جلب المستخدمين</td></tr>';
      }
    }

    // Unified User Detail Center (Point 32)
    async function openUserDetailModal(userId) {
      activeUserId = userId;
      document.getElementById('userDetailModal').style.display = 'flex';
      document.getElementById('udName').textContent = 'جاري التحميل...';
      document.getElementById('udIdPhone').textContent = '';
      const reissueRes = document.getElementById('udReissueResult');
      if (reissueRes) {
        reissueRes.style.display = 'none';
        reissueRes.innerHTML = '';
      }

      try {
        const res = await fetch('/api/dashboard/users/' + userId);
        const data = await res.json();
        if (!res.ok || data?.success !== true) {
          alert(dashboardResponseMessage(data, 'فشل جلب بيانات المستخدم'));
          closeUserDetailModal();
          return;
        }

        const u = data.user;
        document.getElementById('udName').textContent = u.fullName + ' 👤';
        document.getElementById('udIdPhone').textContent = \`المعرف: \${u.id} | هاتف: \${u.phoneNumber || 'لا يوجد'}\`;
        document.getElementById('udRole').textContent = u.role;
        document.getElementById('udStatus').innerHTML = u.status === 'ACTIVE' 
          ? '<span class="badge active">🟢 نشط</span>' 
          : '<span class="badge disabled">❄️ مجمّد</span>';
        document.getElementById('udCreatedAt').textContent = new Date(u.createdAt).toLocaleString('ar-EG');
        const lastActive = u.lastActiveAt || u.lastSeen;
        document.getElementById('udLastActive').textContent = lastActive ? new Date(lastActive).toLocaleString('ar-EG') : 'غير متوفر';

        // Activities
        const acts = data.activities || data.activity || {};
        document.getElementById('udCountContents').textContent = acts.contents || acts.lessonsCount || 0;
        document.getElementById('udCountHomeworks').textContent = acts.homeworks || acts.homeworksCreatedCount || 0;
        document.getElementById('udCountExams').textContent = acts.exams || acts.examsCreatedCount || 0;
        document.getElementById('udCountChat').textContent = acts.chatMessages || acts.commentsCount || 0;

        // Memberships
        const grpContainer = document.getElementById('udGroupsList');
        if (data.memberships && data.memberships.length) {
          grpContainer.innerHTML = data.memberships.map(m => \`
            <span class="badge" style="background:rgba(255,255,255,0.05); border:1px solid var(--border); padding:0.4rem 0.6rem;">
              🏫 \${escapeHtml(m.group_name || m.group_id || 'شعبة')} (\${escapeHtml(m.role_in_group || m.role || 'عضو')})
            </span>
          \`).join('');
        } else {
          grpContainer.innerHTML = '<span style="color:var(--text-muted);">لا توجد شعب منضم إليها</span>';
        }

        // Sessions
        const sBody = document.getElementById('udSessionsTableBody');
        if (data.sessions && data.sessions.length) {
          sBody.innerHTML = data.sessions.map(s => {
            const rawSid = String(s.id || s.session_id || '');
            const safeSid = escapeHtml(rawSid);
            const safeUid = escapeHtml(u.id);
            const displaySid = rawSid ? (rawSid.length > 8 ? escapeHtml(rawSid.substring(0, 8)) + '...' : safeSid) : '-';
            const deviceInfo = s.device_info || s.device_id || s.platform || 'تطبيق تنوير';
            return \`
              <tr>
                <td><code>\${displaySid}</code></td>
                <td><code>\${escapeHtml(s.ip_address || '-')}</code></td>
                <td>\${escapeHtml(deviceInfo)}</td>
                <td>\${s.created_at ? new Date(s.created_at).toLocaleString('ar-EG') : '-'}</td>
                <td>
                  <button class="action-btn reject" style="font-size:0.75rem; padding:0.2rem 0.5rem;" data-uid="\${safeUid}" data-sid="\${safeSid}" onclick="revokeSingleSession(this.getAttribute('data-uid'), this.getAttribute('data-sid'))">طرد ✕</button>
                </td>
              </tr>
            \`;
          }).join('');
        } else {
          sBody.innerHTML = '<tr><td colspan="5" style="text-align:center; color:var(--text-sec);">لا توجد جلسات نشطة حالياً</td></tr>';
        }

        // Audit Logs
        const aBody = document.getElementById('udAuditTableBody');
        if (data.auditLogs && data.auditLogs.length) {
          aBody.innerHTML = data.auditLogs.map(l => \`
            <tr>
              <td><strong style="color:var(--cyan);">\${escapeHtml(l.action)}</strong></td>
              <td>\${escapeHtml(l.actor_id)}</td>
              <td>\${escapeHtml(l.details)}</td>
              <td>\${new Date(l.created_at).toLocaleString('ar-EG')}</td>
            </tr>
          \`).join('');
        } else {
          aBody.innerHTML = '<tr><td colspan="4" style="text-align:center; color:var(--text-muted);">لا توجد حركات إدارية سابقة</td></tr>';
        }

      } catch (e) {
        alert('فشل الاتصال بالخادم لجلب تفاصيل المستخدم');
        closeUserDetailModal();
      }
    }

    function closeUserDetailModal() {
      document.getElementById('userDetailModal').style.display = 'none';
    }

    async function revokeSingleSession(userId, sessionId) {
      if (!confirm('هل تريد إنهاء هذه الجلسة تحديداً وطرد الجهاز؟')) return;
      try {
        const res = await fetch(\`/api/dashboard/users/\${userId}/revoke-sessions\`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ sessionId })
        });
        const data = await res.json();
        if (!dashboardMutationSucceeded(res, data)) {
          alert(dashboardMutationFailureMessage(res, data, 'تعذر إنهاء الجلسة'));
          return;
        }
        showToast(data.message || 'تم إنهاء الجلسة بنجاح');
        openUserDetailModal(userId);
        loadStats();
      } catch (e) {
        alert('حدث خطأ أثناء إنهاء الجلسة');
      }
    }

    async function revokeUserAllSessionsFromModal() {
      if (!confirm('هل تريد بالتأكيد إنهاء جميع جلسات هذا المستخدم وتسجيل خروجه من كافة الأجهزة؟')) return;
      try {
        const res = await fetch(\`/api/dashboard/users/\${activeUserId}/revoke-sessions\`, { method: 'POST' });
        const data = await res.json();
        if (!dashboardMutationSucceeded(res, data)) {
          alert(dashboardMutationFailureMessage(res, data, 'تعذر إنهاء جميع جلسات المستخدم'));
          return;
        }
        showToast(data.message || 'تم إنهاء جميع الجلسات');
        openUserDetailModal(activeUserId);
        loadStats();
      } catch (e) {
        alert('حدث خطأ');
      }
    }

    async function reissueUserCredentialsFromModal() {
      if (!activeUserId) return;
      const revokeExistingSessions = document.getElementById('udReissueRevokeSessions').checked;
      const resContainer = document.getElementById('udReissueResult');
      resContainer.style.display = 'block';
      resContainer.innerHTML = '<div style="color:var(--text-sec); font-size:0.8rem;">جاري إصدار رمز استرداد جديد...</div>';
      try {
        const res = await fetch('/api/dashboard/users/' + encodeURIComponent(activeUserId) + '/reissue-credentials', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ type: 'RECOVERY_CODE', revokeExistingSessions })
        });
        const data = await res.json();
        if (dashboardMutationSucceeded(res, data)) {
          resContainer.innerHTML = '<div style="color:var(--emerald); font-weight:bold; font-size:0.85rem; margin-bottom:0.4rem;">✓ تم إنشاء رمز استرداد دائم بنجاح.</div>' +
            '<div style="color:var(--text-sec); font-size:0.78rem; line-height:1.8;">حُفظت الرسالة التي تحتوي الرمز مشفرة داخل إشعارات حساب المستخدم. لن يظهر الرمز في لوحة الإدارة أو استجابة الخادم؛ يستطيع صاحب الحساب فقط عرضه من ملفه الشخصي بعد تسجيل الدخول.</div>' +
            '<div style="color:var(--amber); font-size:0.75rem; margin-top:0.35rem;">يبقى الرمز صالحاً حتى تغييره من المستخدم أو إلغائه من الإدارة.</div>';
          showToast('تم تسليم رمز الاسترداد إلى إشعارات حساب المستخدم');
          const resRefresh = await fetch('/api/dashboard/users/' + encodeURIComponent(activeUserId));
          const dataRefresh = await resRefresh.json();
          if (resRefresh.ok && dataRefresh?.success === true && Array.isArray(dataRefresh.sessions)) {
            const sBody = document.getElementById('udSessionsTableBody');
            const sessions = dataRefresh.sessions || [];
            if (sessions.length) {
              sBody.innerHTML = sessions.map(s => {
                const sId = escapeHtml(s.id);
                return '<tr>' +
                  '<td><code>' + escapeHtml(s.id.substring(0, 10)) + '...</code></td>' +
                  '<td>' + escapeHtml(s.ip_address) + '</td>' +
                  '<td>' + escapeHtml(s.device_info) + '</td>' +
                  '<td>' + new Date(s.created_at).toLocaleString('ar-EG') + '</td>' +
                  '<td><button class="action-btn reject" data-user="' + escapeHtml(activeUserId) + '" data-session="' + sId + '" onclick="revokeSingleSession(this.getAttribute(\\'data-user\\'), this.getAttribute(\\'data-session\\'))" style="font-size:0.7rem; padding:0.2rem 0.5rem;">طرد</button></td>' +
                  '</tr>';
              }).join('');
            } else {
              sBody.innerHTML = '<tr><td colspan="5" style="text-align:center; color:var(--text-muted);">لا توجد جلسات نشطة حالياً</td></tr>';
            }
          }
        } else {
          resContainer.innerHTML = '<div style="color:var(--ruby); font-size:0.85rem;">' + escapeHtml(dashboardMutationFailureMessage(res, data, 'فشلت عملية إصدار الرمز')) + '</div>';
        }
      } catch (e) {
        resContainer.innerHTML = '<div style="color:var(--ruby); font-size:0.85rem;">حدث خطأ في الاتصال بالخادم</div>';
      }
    }

    async function revokeUserRecoveryCodeFromModal() {
      if (!activeUserId) return;
      if (!confirm('هل تريد إلغاء رمز الاسترداد الحالي لهذا الحساب؟ لن يعمل الرمز بعد ذلك، ولن يتم إنشاء بديل تلقائياً.')) return;
      const resContainer = document.getElementById('udReissueResult');
      resContainer.style.display = 'block';
      resContainer.innerHTML = '<div style="color:var(--text-sec); font-size:0.8rem;">جارٍ إلغاء رمز الاسترداد...</div>';
      try {
        const res = await fetch('/api/dashboard/users/' + encodeURIComponent(activeUserId) + '/revoke-recovery-code', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({})
        });
        const data = await res.json();
        if (dashboardMutationSucceeded(res, data)) {
          resContainer.innerHTML = '<div style="color:var(--amber); font-size:0.85rem; font-weight:bold;">✓ ' + escapeHtml(data.message || 'تم إلغاء رمز الاسترداد') + '</div>';
          showToast('تم إلغاء رمز الاسترداد السابق');
        } else {
          resContainer.innerHTML = '<div style="color:var(--ruby); font-size:0.85rem;">' + escapeHtml(dashboardMutationFailureMessage(res, data, 'فشل إلغاء رمز الاسترداد')) + '</div>';
        }
      } catch (error) {
        resContainer.innerHTML = '<div style="color:var(--ruby); font-size:0.85rem;">حدث خطأ في الاتصال بالخادم</div>';
      }
    }
    async function loadRoles() {
      const container = document.getElementById('rolesList');
      container.innerHTML = '<div style="text-align:center; color:var(--text-sec); grid-column:1/-1;">جاري جلب بيانات الرتب...</div>';
      try {
        const res = await fetch('/api/dashboard/roles');
        const data = await res.json();
        if (!res.ok || data?.success !== true || !Array.isArray(data.roles)) {
          renderDashboardPanelError(container, data, 'تعذر تحميل تعريفات الرتب', 'loadRoles');
          return;
        }
        if (data.roles.length === 0) {
          renderDashboardPanelEmpty(container, 'لم يُرجع الخادم تعريفات للرتب.');
          return;
        }
        container.innerHTML = data.roles.map(r => \`
          <div style="background:var(--card-bg); border:1px solid var(--border); border-radius:14px; padding:1.25rem; display:flex; flex-direction:column; justify-content:space-between;">
            <div>
              <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:0.75rem;">
                <span style="font-size:1.8rem;">\${r.badge}</span>
                <span class="badge \${r.role.toLowerCase()}">المستوى \${r.level}</span>
              </div>
              <h3 style="font-size:1.1rem; font-weight:800; color:var(--cyan); margin-bottom:0.4rem;">\${r.nameAr} (\${r.role})</h3>
              <p style="font-size:0.85rem; color:var(--text-sec); line-height:1.5; margin-bottom:1rem;">\${r.descriptionAr}</p>
            </div>
            <div style="border-top:1px solid var(--border); padding-top:0.75rem; display:flex; justify-content:space-between; align-items:center;">
              <span style="font-size:0.85rem; color:var(--text-muted);">الأعضاء الفعليون: <strong style="color:var(--text-pri); font-size:1rem;">\${r.userCount}</strong></span>
              <button class="action-btn" onclick="filterByRole('\${r.role}')">عرض المستخدمين 👥</button>
            </div>
          </div>
        \`).join('');
      } catch (e) {
        container.innerHTML = '<div style="text-align:center; color:var(--ruby); grid-column:1/-1;">حدث خطأ في الاتصال بالخادم</div>';
      }
    }

    function filterByRole(role) {
      switchTab('users');
      const select = document.getElementById('userRoleFilter');
      if (select) {
        select.value = role;
        loadUsers();
      }
    }

    async function loadTeachers() {
      const tbody = document.getElementById('teachersTableBody');
      try {
        const res = await fetch('/api/dashboard/users?role=TEACHER');
        const data = await res.json();
        if (!res.ok || data?.success !== true || !Array.isArray(data.users)) {
          renderDashboardTableError(tbody, 5, data, 'تعذر تحميل قائمة TEACHER', 'loadTeachers');
          return;
        }
        if (data.users.length === 0) {
          renderDashboardTableEmpty(tbody, 5, 'لا يوجد أساتذة مسجلون حالياً.');
          return;
        }
        tbody.innerHTML = data.users.map(u => {
          const safeId = escapeHtml(u.id);
          const safeName = escapeHtml(u.fullName);
          const safeRole = escapeHtml(u.role);
          return \`<tr>
            <td><strong>\${safeName}</strong></td>
            <td><code>\${escapeHtml(u.phoneNumber)}</code></td>
            <td>الصف \${escapeHtml(u.gradeId)} — شعبة \${escapeHtml(u.sectionId)}</td>
            <td><span class="badge teacher">🎓 أستاذ معتمد</span></td>
            <td>
              <button class="action-btn" data-id="\${safeId}" data-name="\${safeName}" data-role="\${safeRole}" onclick="openRoleModal(this.getAttribute('data-id'), this.getAttribute('data-name'), this.getAttribute('data-role'))">تعديل الرتبة</button>
            </td>
          </tr>\`;
        }).join('');
      } catch (e) {
        tbody.innerHTML = '<tr><td colspan="5" style="text-align:center; color:var(--ruby);">فشل التحميل</td></tr>';
      }
    }

    async function loadModerators() {
      const tbody = document.getElementById('moderatorsTableBody');
      try {
        const res = await fetch('/api/dashboard/users?role=MODERATOR');
        const data = await res.json();
        if (!res.ok || data?.success !== true || !Array.isArray(data.users)) {
          renderDashboardTableError(tbody, 5, data, 'تعذر تحميل قائمة MODERATOR', 'loadModerators');
          return;
        }
        if (data.users.length === 0) {
          renderDashboardTableEmpty(tbody, 5, 'لا يوجد مشرفون مسجلون حالياً.');
          return;
        }
        tbody.innerHTML = data.users.map(u => {
          const safeId = escapeHtml(u.id);
          const safeName = escapeHtml(u.fullName);
          const safeRole = escapeHtml(u.role);
          return \`<tr>
            <td><strong>\${safeName}</strong></td>
            <td><code>\${escapeHtml(u.phoneNumber)}</code></td>
            <td>شعبة \${escapeHtml(u.sectionId)} (الصف \${escapeHtml(u.gradeId)})</td>
            <td><span class="badge moderator">🛡️ مسؤول شعبة</span></td>
            <td>
              <button class="action-btn" data-id="\${safeId}" data-name="\${safeName}" data-role="\${safeRole}" onclick="openRoleModal(this.getAttribute('data-id'), this.getAttribute('data-name'), this.getAttribute('data-role'))">تعديل الرتبة</button>
            </td>
          </tr>\`;
        }).join('');
      } catch (e) {
        tbody.innerHTML = '<tr><td colspan="5" style="text-align:center; color:var(--ruby);">فشل التحميل</td></tr>';
      }
    }

    async function loadAdmins() {
      const tbody = document.getElementById('adminsTableBody');
      try {
        const res = await fetch('/api/dashboard/users?role=ADMIN');
        const data = await res.json();
        if (!res.ok || data?.success !== true || !Array.isArray(data.users)) {
          renderDashboardTableError(tbody, 4, data, 'تعذر تحميل قائمة ADMIN', 'loadAdmins');
          return;
        }
        if (data.users.length === 0) {
          renderDashboardTableEmpty(tbody, 4, 'لا يوجد مديرون إضافيون مسجلون حالياً.');
          return;
        }
        tbody.innerHTML = data.users.map(u => {
          const safeId = escapeHtml(u.id);
          const safeName = escapeHtml(u.fullName);
          const safeRole = escapeHtml(u.role);
          return \`<tr>
            <td><strong>\${safeName}</strong></td>
            <td><code>\${escapeHtml(u.phoneNumber)}</code></td>
            <td><span class="badge admin">👑 كامل الصلاحيات الإدارية</span></td>
            <td>
              <button class="action-btn" data-id="\${safeId}" data-name="\${safeName}" data-role="\${safeRole}" onclick="openRoleModal(this.getAttribute('data-id'), this.getAttribute('data-name'), this.getAttribute('data-role'))">تعديل الرتبة</button>
            </td>
          </tr>\`;
        }).join('');
      } catch (e) {
        tbody.innerHTML = '<tr><td colspan="4" style="text-align:center; color:var(--ruby);">فشل التحميل</td></tr>';
      }
    }

    function openRoleModal(userId, name, currentRole) {
      activeUserId = userId;
      document.getElementById('roleModalUser').textContent = name + ' (الرتبة الحالية: ' + currentRole + ')';
      document.getElementById('modalNewRole').value = currentRole;
      document.getElementById('roleModal').style.display = 'flex';
    }

    function closeRoleModal() {
      document.getElementById('roleModal').style.display = 'none';
    }

    async function submitRoleChange() {
      const newRole = document.getElementById('modalNewRole').value;
      const reason = document.getElementById('modalRoleReason').value;

      try {
        const res = await fetch('/api/dashboard/users/' + activeUserId + '/role', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ newRole, reason })
        });
        const data = await res.json();
        if (dashboardMutationSucceeded(res, data)) {
          closeRoleModal();
          showToast(data.message);
          loadUsers();
          loadStats();
        } else {
          alert(dashboardMutationFailureMessage(res, data, 'فشلت العملية'));
        }
      } catch (e) {
        alert('حدث خطأ');
      }
    }

    async function disableUser(userId, name) {
      if (!confirm('هل أنت متأكد من تجميد حساب ' + name + ' ومنعه من الدخول للمنظومة؟')) return;
      try {
        const res = await fetch('/api/dashboard/users/' + userId + '/disable', { method: 'POST' });
        const data = await res.json();
        if (!dashboardMutationSucceeded(res, data)) {
          alert(dashboardMutationFailureMessage(res, data, 'تعذر تجميد الحساب'));
          return;
        }
        showToast(data.message || 'تم تجميد الحساب بنجاح');
        loadUsers();
        loadStats();
      } catch (e) {
        alert('حدث خطأ أثناء تجميد الحساب');
      }
    }

    async function enableUser(userId, name) {
      try {
        const res = await fetch('/api/dashboard/users/' + userId + '/enable', { method: 'POST' });
        const data = await res.json();
        if (!dashboardMutationSucceeded(res, data)) {
          alert(dashboardMutationFailureMessage(res, data, 'تعذر تنشيط الحساب'));
          return;
        }
        showToast(data.message || 'تم تنشيط الحساب بنجاح');
        loadUsers();
        loadStats();
      } catch (e) {
        alert('حدث خطأ أثناء تنشيط الحساب');
      }
    }

    async function revokeSessions(userId, name) {
      if (!confirm('هل أنت متأكد من رغبتك في إنهاء جميع جلسات ' + name + ' وتسجيل خروجه فورياً؟')) return;
      try {
        const res = await fetch('/api/dashboard/users/' + userId + '/revoke-sessions', { method: 'POST' });
        const data = await res.json();
        if (!dashboardMutationSucceeded(res, data)) {
          alert(dashboardMutationFailureMessage(res, data, 'تعذر إنهاء جلسات المستخدم'));
          return;
        }
        showToast(data.message || 'تم إنهاء الجلسات');
        loadStats();
      } catch (e) {
        alert('حدث خطأ');
      }
    }

    async function loadRequests() {
      const status = document.getElementById('requestStatusFilter').value;
      const tbody = document.getElementById('requestsTableBody');
      tbody.innerHTML = '<tr><td colspan="7" style="text-align:center;">جاري جلب الطلبات...</td></tr>';

      try {
        const res = await fetch('/api/dashboard/role-requests?status=' + status);
        const data = await res.json();
        if (!res.ok || data?.success !== true || !Array.isArray(data.requests)) {
          renderDashboardTableError(tbody, 7, data, 'تعذر تحميل طلبات الترقية', 'loadRequests');
          return;
        }
        if (data.requests.length === 0) {
          renderDashboardTableEmpty(tbody, 7, 'لا توجد طلبات في الحالة المحددة.');
          return;
        }

        tbody.innerHTML = data.requests.map(r => {
          const safeId = escapeHtml(r.id);
          const safeName = escapeHtml(r.full_name);
          const safePhone = escapeHtml(r.phone_number);
          const safeRole = escapeHtml(r.requested_role);
          const safeReason = escapeHtml(r.reason || 'لا يوجد');
          const statusBadge = {
            PENDING: '<span class="badge pending">قيد المراجعة ⏳</span>',
            APPROVED: '<span class="badge approved">معتمد ✅</span>',
            REJECTED: '<span class="badge rejected">مرفوض ❌</span>'
          }[r.status] || escapeHtml(r.status);

          const actionBtns = r.status === 'PENDING' ? \`
            <div style="display:flex; gap:0.4rem;">
              <button class="action-btn approve" data-id="\${safeId}" onclick="approveRequest(this.getAttribute('data-id'))">اعتماد ✅</button>
              <button class="action-btn reject" data-id="\${safeId}" onclick="rejectRequest(this.getAttribute('data-id'))">رفض ❌</button>
            </div>
          \` : '<span style="color:var(--text-muted); font-size:0.75rem;">مكتمل</span>';

          return \`<tr>
            <td><strong>\${safeName}</strong></td>
            <td><code>\${safePhone}</code></td>
            <td><span class="badge teacher">\${safeRole}</span></td>
            <td>\${safeReason}</td>
            <td>\${statusBadge}</td>
            <td>\${new Date(r.created_at).toLocaleDateString('ar-EG')}</td>
            <td>\${actionBtns}</td>
          </tr>\`;
        }).join('');
      } catch (e) {
        tbody.innerHTML = '<tr><td colspan="7" style="text-align:center; color:var(--ruby);">فشل تحميل الطلبات</td></tr>';
      }
    }

    let currentGeneratedCode = '';
    async function approveRequest(id) {
      if (!confirm('هل توافق على اعتماد طلب الترقية وتوليد رمز التحقق (صالح 24 ساعة)؟')) return;
      try {
        const res = await fetch('/api/dashboard/role-requests/' + encodeURIComponent(id) + '/approve', { method: 'POST' });
        const data = await res.json();
        if (dashboardMutationSucceeded(res, data)) {
          currentGeneratedCode = data.code;
          document.getElementById('generatedCodeDisplay').textContent = data.code;
          document.getElementById('codeModalSub').textContent = \`تم اعتماد ترقية \${data.applicantName} إلى \${data.targetRole}\`;
          
          let cleanPhone = (data.applicantPhone || '').replace(/[^0-9]/g, '');
          if (cleanPhone.startsWith('0')) cleanPhone = '967' + cleanPhone.substring(1);
          if (!cleanPhone.startsWith('967') && cleanPhone.length === 9) cleanPhone = '967' + cleanPhone;
          
          const msg = encodeURIComponent(\`مرحباً أستاذ/ة \${data.applicantName}، تم اعتماد ترقيتك إلى رتبة (\${data.targetRole}) في منصة تنوير التعليمية.\n\nرمز التفعيل السري الخاص بك:\n*\${data.code}*\n\nالرمز صالح لمدة 24 ساعة ويستخدم لمرة واحدة فقط داخل التطبيق.\`);
          document.getElementById('whatsappSendBtn').href = \`https://wa.me/\${cleanPhone}?text=\${msg}\`;
          
          document.getElementById('codeModal').style.display = 'flex';
          loadRequests();
          loadStats();
        } else {
          alert(dashboardMutationFailureMessage(res, data, 'فشلت العملية'));
        }
      } catch (e) {
        alert('حدث خطأ');
      }
    }

    function copyGeneratedCode() {
      navigator.clipboard.writeText(currentGeneratedCode);
      showToast('تم نسخ رمز التفعيل للحافظة بنجاح 📋');
    }

    function closeCodeModal() {
      document.getElementById('codeModal').style.display = 'none';
    }

    async function rejectRequest(id) {
      const reason = prompt('سبب الرفض (اختياري):', 'لم يستوفِ الشروط');
      if (reason === null) return;
      try {
        const res = await fetch('/api/dashboard/role-requests/' + encodeURIComponent(id) + '/reject', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ reason })
        });
        const data = await res.json();
        if (!dashboardMutationSucceeded(res, data)) {
          alert(dashboardMutationFailureMessage(res, data, 'تعذر رفض طلب الترقية'));
          return;
        }
        showToast(data.message || 'تم رفض الطلب');
        loadRequests();
        loadStats();
      } catch (e) {
        alert('حدث خطأ');
      }
    }

    async function loadGroups() {
      const tbody = document.getElementById('groupsTableBody');
      tbody.innerHTML = '<tr><td colspan="5" style="text-align:center;">جاري تحميل المجموعات...</td></tr>';
      try {
        const res = await fetch('/api/dashboard/groups');
        const data = await res.json();
        if (!res.ok || data?.success !== true || !Array.isArray(data.groups)) {
          renderDashboardTableError(tbody, 5, data, 'تعذر تحميل المجموعات', 'loadGroups');
          return;
        }
        if (data.groups.length === 0) {
          renderDashboardTableEmpty(tbody, 5, 'لا توجد مجموعات مسجلة في البيانات المعادة من الخادم.');
          return;
        }
        tbody.innerHTML = data.groups.map(g => \`<tr>
          <td><code>\${escapeHtml(g.id)}</code></td>
          <td><strong>\${escapeHtml(g.name)}</strong></td>
          <td><span class="badge admin">\${escapeHtml(g.type)}</span></td>
          <td>\${dashboardCountText(g.member_count)} عضو</td>
          <td>\${escapeHtml(g.academic_year_id)}</td>
        </tr>\`).join('');
      } catch (e) {
        renderDashboardTableError(tbody, 5, null, 'تعذر الاتصال بالخادم لتحميل المجموعات.', 'loadGroups');
      }
    }

    // Lesson Details & Attachments (Point 30)
    async function loadContents(offset = 0) {
      pagination.contents.offset = offset;
      const q = document.getElementById('contentSearchInput')?.value || '';
      const tbody = document.getElementById('contentsTableBody');
      tbody.innerHTML = '<tr><td colspan="8" style="text-align:center;">جاري جلب الدروس...</td></tr>';

      try {
        const res = await fetch(\`/api/dashboard/contents?q=\${encodeURIComponent(q)}&offset=\${offset}&limit=\${pagination.contents.limit}\`);
        const data = await res.json();
        if (!res.ok || data?.success !== true || !Array.isArray(data.contents)) {
          renderDashboardTableError(tbody, 8, data, 'تعذر تحميل الدروس', 'loadContents');
          return;
        }
        if (data.contents.length === 0) {
          renderDashboardTableEmpty(tbody, 8, 'لا توجد دروس مطابقة.');
          renderPaginationControls('contentsPagination', data.offset ?? offset, data.limit ?? pagination.contents.limit, data.count ?? 0, data.totalCount ?? 0, 'loadContents');
          return;
        }

        renderPaginationControls('contentsPagination', data.offset || 0, data.limit || pagination.contents.limit, data.count, data.totalCount, 'loadContents');

        tbody.innerHTML = data.contents.map(c => {
          const safeId = escapeHtml(c.id);
          const safeTitle = escapeHtml(c.title);
          const safeSubject = escapeHtml(c.subject_name || c.subject_id);
          const safeGroup = escapeHtml(c.group_name || c.group_id);
          const safeDate = escapeHtml(c.study_date || '-');
          const safeMediaCount = escapeHtml(c.media_count);
          const safeAuthor = escapeHtml(c.author_name);
          const viewsCount = c.views_count ?? c.view_count ?? 0;
          const isPinned = c.is_pinned === 1 || c.is_pinned === true;

          return \`<tr>
            <td>
              <strong style="cursor:pointer; color:var(--cyan); text-decoration:underline;" data-id="\${safeId}" onclick="openContentDetailModal(this.getAttribute('data-id'))">\${safeTitle}</strong>
            </td>
            <td><span class="badge" style="background:rgba(0,229,255,0.08); border:1px solid var(--border);">\${safeSubject} (\${safeGroup})</span></td>
            <td><code>\${safeDate}</code></td>
            <td>
              <span class="badge" style="background:rgba(255,255,255,0.05);">🖼️ \${safeMediaCount}</span>
            </td>
            <td><code>👁️ \${viewsCount}</code></td>
            <td>\${safeAuthor}</td>
            <td>
              \${isPinned 
                ? \`<button class="action-btn" style="background:rgba(0,229,255,0.2); color:var(--cyan); font-weight:bold; border:1px solid var(--cyan);" onclick="togglePinContent('\${safeId}')">مثبت 📌</button>\`
                : \`<button class="action-btn" style="background:rgba(255,255,255,0.05); color:var(--text-muted);" onclick="togglePinContent('\${safeId}')">تثبيت 📍</button>\`}
            </td>
            <td>
              <button class="action-btn" data-id="\${safeId}" onclick="openContentDetailModal(this.getAttribute('data-id'))">عرض التفاصيل 📖</button>
            </td>
          </tr>\`;
        }).join('');
      } catch (e) {
        tbody.innerHTML = '<tr><td colspan="8" style="text-align:center; color:var(--ruby);">فشل تحميل الدروس</td></tr>';
      }
    }

    async function togglePinContent(contentId) {
      try {
        const res = await fetch('/api/dashboard/contents/' + encodeURIComponent(contentId) + '/pin', { method: 'POST' });
        const data = await res.json();
        if (dashboardMutationSucceeded(res, data)) {
          showToast(data.isPinned ? 'تم تثبيت الدرس بنجاح 📌' : 'تم إلغاء تثبيت الدرس بنجاح');
          loadContents(pagination.contents.offset);
        } else {
          alert(dashboardMutationFailureMessage(res, data, 'فشل تحديث حالة التثبيت'));
        }
      } catch (e) {
        alert('حدث خطأ أثناء الاتصال بالخادم');
      }
    }

    async function openContentDetailModal(contentId) {
      document.getElementById('contentDetailModal').style.display = 'flex';
      document.getElementById('cdTitle').textContent = 'جاري التحميل...';
      document.getElementById('cdSubjectGroup').textContent = '';
      document.getElementById('cdDescription').textContent = '';
      document.getElementById('cdMediaGrid').innerHTML = '<div style="color:var(--text-muted); font-size:0.8rem; grid-column:1/-1;">جاري جلب المرفقات...</div>';

      try {
        const res = await fetch('/api/dashboard/contents/' + encodeURIComponent(contentId));
        const data = await res.json();
        if (!res.ok || data?.success !== true) {
          alert(dashboardResponseMessage(data, 'فشل جلب تفاصيل الدرس'));
          closeContentDetailModal();
          return;
        }

        const c = data.content || {};
        const media = (c.media && c.media.length) ? c.media : (data.media || []);
        const subjectName = c.subjectName || c.subject_name || c.subjectId || c.subject_id || '';
        const groupName = c.groupName || c.group_name || c.groupId || c.group_id || '';
        const studyDate = c.studyDate || c.study_date || 'غير محدد';
        const authorName = c.authorName || c.author_name || '';
        const viewsCount = c.viewsCount ?? c.view_count ?? c.views_count ?? 0;
        const usefulCount = c.usefulCount ?? c.likes_count ?? c.useful_count ?? 0;

        document.getElementById('cdTitle').textContent = (c.title || '') + ' 📖';
        document.getElementById('cdSubjectGroup').textContent = \`المادة: \${subjectName} | الشعبة: \${groupName}\`;
        document.getElementById('cdStudyDate').textContent = studyDate;
        document.getElementById('cdAuthor').textContent = authorName;
        document.getElementById('cdMetrics').textContent = \`👀 \${viewsCount} مشاهدة | ❤️ \${usefulCount} إعجاب\`;
        document.getElementById('cdDescription').textContent = c.description || 'لا يوجد وصف أو شرح تفصيلي مضاف';
        document.getElementById('cdMediaCount').textContent = media.length;

        const grid = document.getElementById('cdMediaGrid');
        if (media.length) {
          grid.innerHTML = media.map(m => {
            const safeUrl = encodeURI(m.previewUrl || m.url || '');
            const safeMime = escapeHtml(m.mimeType || m.mime_type || 'صورة');
            return \`
              <div style="border:1px solid var(--border); border-radius:8px; overflow:hidden; background:rgba(0,0,0,0.4); text-align:center; cursor:pointer;" data-url="\${escapeHtml(safeUrl)}" onclick="openMediaLightbox(this.getAttribute('data-url'))">
                <img src="\${escapeHtml(safeUrl)}" alt="مرفق" style="width:100%; height:90px; object-fit:cover; display:block;">
                <div style="padding:0.3rem; font-size:0.7rem; color:var(--text-muted); text-overflow:ellipsis; overflow:hidden; white-space:nowrap;">
                  \${safeMime}
                </div>
              </div>
            \`;
          }).join('');
        } else {
          grid.innerHTML = '<div style="color:var(--text-muted); font-size:0.8rem; grid-column:1/-1;">لا توجد صور أو مرفقات مرفوعة مع هذا الدرس</div>';
        }
      } catch (e) {
        alert('حدث خطأ أثناء الاتصال بالخادم');
        closeContentDetailModal();
      }
    }

    function closeContentDetailModal() {
      document.getElementById('contentDetailModal').style.display = 'none';
    }

    function openMediaLightbox(url) {
      document.getElementById('lightboxImg').src = url;
      document.getElementById('mediaLightboxModal').style.display = 'flex';
    }

    function closeMediaLightbox() {
      document.getElementById('mediaLightboxModal').style.display = 'none';
    }

    // Homeworks Loader (Point 31 & 33 & D-06)
    async function loadHomeworks(offset = 0) {
      pagination.homeworks.offset = offset;
      const q = document.getElementById('homeworkSearchInput')?.value || '';
      const tbody = document.getElementById('homeworksTableBody');
      tbody.innerHTML = '<tr><td colspan="6" style="text-align:center;">جاري التحميل...</td></tr>';

      try {
        const res = await fetch(\`/api/dashboard/homeworks?q=\${encodeURIComponent(q)}&offset=\${offset}&limit=\${pagination.homeworks.limit}\`);
        const data = await res.json();
        if (!res.ok || data?.success !== true || !Array.isArray(data.homeworks)) {
          renderDashboardTableError(tbody, 6, data, 'تعذر تحميل الواجبات', 'loadHomeworks');
          return;
        }
        if (data.homeworks.length === 0) {
          renderDashboardTableEmpty(tbody, 6, 'لا توجد واجبات مطابقة.');
          renderPaginationControls('homeworksPagination', data.offset ?? offset, data.limit ?? pagination.homeworks.limit, data.count ?? 0, data.totalCount ?? 0, 'loadHomeworks');
          return;
        }

        renderPaginationControls('homeworksPagination', data.offset || 0, data.limit || pagination.homeworks.limit, data.count, data.totalCount, 'loadHomeworks');

        tbody.innerHTML = data.homeworks.map(h => {
          const safeId = escapeHtml(h.id);
          const safeTitle = escapeHtml(h.title);
          const safeSubject = escapeHtml(h.subject_name || h.subject_id);
          const safeGroup = escapeHtml(h.group_name || h.group_id);
          const safeDueDate = escapeHtml(h.due_date || '-');
          const safeAuthor = escapeHtml(h.author_name);

          return \`<tr>
            <td><strong>\${safeTitle}</strong></td>
            <td><span class="badge" style="background:rgba(0,229,255,0.08); border:1px solid var(--border);">\${safeGroup} / \${safeSubject}</span></td>
            <td><code style="color:var(--amber);">\${safeDueDate}</code></td>
            <td>\${safeAuthor}</td>
            <td>
              <button class="action-btn" onclick="openHomeworkDetailModal('\${safeId}')">التفاصيل والصور 📖</button>
            </td>
            <td>
              <button class="action-btn reject" onclick="deleteHomework('\${safeId}', '\${safeTitle}')">حذف ✕</button>
            </td>
          </tr>\`;
        }).join('');
      } catch (e) {
        tbody.innerHTML = '<tr><td colspan="6" style="text-align:center; color:var(--ruby);">فشل تحميل الواجبات</td></tr>';
      }
    }

    async function openHomeworkDetailModal(hwId) {
      const modal = document.getElementById('homeworkDetailModal');
      if (!modal) return;

      const titleElement = document.getElementById('hdTitle');
      const subjectGroupElement = document.getElementById('hdSubjectGroup');
      const studyDateElement = document.getElementById('hdStudyDate');
      const dueDateElement = document.getElementById('hdDueDate');
      const taskTypeElement = document.getElementById('hdTaskType');
      const authorElement = document.getElementById('hdAuthor');
      const pagesElement = document.getElementById('hdPages');
      const questionsElement = document.getElementById('hdQuestions');
      const detailsElement = document.getElementById('hdDetails');
      const mediaCountElement = document.getElementById('hdMediaCount');
      const grid = document.getElementById('hdMediaGrid');
      const deleteButton = document.getElementById('hdDeleteBtn');

      modal.style.display = 'flex';
      if (titleElement) titleElement.textContent = 'جاري تحميل تفاصيل الواجب...';
      if (subjectGroupElement) subjectGroupElement.textContent = '';
      if (studyDateElement) studyDateElement.textContent = '-';
      if (dueDateElement) dueDateElement.textContent = '-';
      if (taskTypeElement) taskTypeElement.textContent = '-';
      if (authorElement) authorElement.textContent = '-';
      if (pagesElement) pagesElement.textContent = '-';
      if (questionsElement) questionsElement.textContent = '-';
      if (detailsElement) detailsElement.textContent = '';
      if (mediaCountElement) mediaCountElement.textContent = '0';
      if (grid) grid.innerHTML = '<div style="color:var(--text-muted); font-size:0.8rem; grid-column:1/-1;">جاري جلب المرفقات...</div>';
      if (deleteButton) { deleteButton.disabled = true; deleteButton.onclick = null; }

      try {
        const res = await fetch('/api/dashboard/homeworks/' + encodeURIComponent(hwId));
        const data = await res.json();
        if (!res.ok || !data.success) {
          const message = data.message || 'فشل جلب تفاصيل الواجب';
          if (titleElement) titleElement.textContent = 'تعذر تحميل تفاصيل الواجب';
          if (detailsElement) detailsElement.textContent = message;
          if (grid) grid.innerHTML = '<div style="color:var(--ruby); font-size:0.8rem; grid-column:1/-1;">' + escapeHtml(message) + '</div>';
          return;
        }

        const hw = data.homework || {};
        const media = Array.isArray(hw.media) ? hw.media : (Array.isArray(data.media) ? data.media : []);
        const subjectName = hw.subject_name || hw.subject_id || '';
        const groupName = hw.group_name || hw.group_id || '';
        const taskType = String(hw.task_type || 'HOMEWORK').toUpperCase();

        if (titleElement) titleElement.textContent = (hw.title || 'واجب دراسي') + ' 📝';
        if (subjectGroupElement) subjectGroupElement.textContent = 'الشعبة: ' + groupName + ' | المادة: ' + subjectName;
        if (studyDateElement) studyDateElement.textContent = hw.study_date || '-';
        if (dueDateElement) dueDateElement.textContent = hw.due_date || '-';
        if (taskTypeElement) taskTypeElement.textContent = taskType === 'TASK' ? 'مهمة دراسية' : 'واجب منزلي';
        if (authorElement) authorElement.textContent = hw.author_name || '-';
        if (pagesElement) pagesElement.textContent = hw.page_numbers || '-';
        if (questionsElement) questionsElement.textContent = hw.question_numbers || '-';
        if (detailsElement) detailsElement.textContent = hw.details || 'لا توجد تعليمات إضافية لهذا الواجب';
        if (mediaCountElement) mediaCountElement.textContent = String(media.length);

        if (grid) {
          if (media.length) {
            grid.innerHTML = media.map(m => {
              const rawUrl = m.previewUrl || m.media_url || m.url || '';
              const safeUrl = escapeHtml(encodeURI(String(rawUrl)));
              const safeMime = escapeHtml(m.mime_type || m.mimeType || 'مرفق');
              return '<div style="border:1px solid var(--border); border-radius:8px; overflow:hidden; background:rgba(0,0,0,0.4); text-align:center; cursor:pointer;" data-url="' + safeUrl + '" onclick="openMediaLightbox(this.dataset.url)">' +
                '<img src="' + safeUrl + '" alt="مرفق الواجب" style="width:100%; height:90px; object-fit:cover; display:block;">' +
                '<div style="padding:0.3rem; font-size:0.7rem; color:var(--text-muted); text-overflow:ellipsis; overflow:hidden; white-space:nowrap;">' + safeMime + '</div>' +
                '</div>';
            }).join('');
          } else {
            grid.innerHTML = '<div style="color:var(--text-muted); font-size:0.8rem; grid-column:1/-1;">لا توجد صور أو مرفقات مرفوعة مع هذا الواجب</div>';
          }
        }

        if (deleteButton && hw.id) {
          deleteButton.disabled = false;
          deleteButton.onclick = () => deleteHomework(hw.id, hw.title || 'الواجب');
        }
      } catch (error) {
        console.error('Failed to load homework details:', error);
        if (titleElement) titleElement.textContent = 'تعذر تحميل تفاصيل الواجب';
        if (detailsElement) detailsElement.textContent = 'حدث خطأ أثناء الاتصال بالخادم. حاول تحديث القائمة ثم إعادة المحاولة.';
        if (grid) grid.innerHTML = '<div style="color:var(--ruby); font-size:0.8rem; grid-column:1/-1;">تعذر تحميل المرفقات</div>';
      }
    }

    function closeHomeworkDetailModal() {
      document.getElementById('homeworkDetailModal').style.display = 'none';
    }

    async function deleteHomework(hwId, title) {
      if (!confirm(\`هل أنت متأكد من حذف الواجب الدراسي (\${title})؟\`)) return;
      try {
        const res = await fetch('/api/dashboard/homeworks/' + encodeURIComponent(hwId), { method: 'DELETE' });
        const data = await res.json();
        if (dashboardMutationSucceeded(res, data)) {
          showToast('تم حذف الواجب بنجاح');
          closeHomeworkDetailModal();
          loadHomeworks(pagination.homeworks.offset);
          loadStats();
        } else {
          alert(dashboardMutationFailureMessage(res, data, 'فشل حذف الواجب'));
        }
      } catch (e) {
        alert('حدث خطأ أثناء الاتصال بالخادم');
      }
    }

    // Exams Loader (Point 31 & 33 & D-05)
    async function loadExams(offset = 0) {
      pagination.exams.offset = offset;
      const q = document.getElementById('examSearchInput')?.value || '';
      const tbody = document.getElementById('examsTableBody');
      tbody.innerHTML = '<tr><td colspan="7" style="text-align:center;">جاري التحميل...</td></tr>';

      try {
        const res = await fetch(\`/api/dashboard/exams?q=\${encodeURIComponent(q)}&offset=\${offset}&limit=\${pagination.exams.limit}\`);
        const data = await res.json();
        if (!res.ok || data?.success !== true || !Array.isArray(data.exams)) {
          renderDashboardTableError(tbody, 7, data, 'تعذر تحميل الاختبارات', 'loadExams');
          return;
        }
        if (data.exams.length === 0) {
          renderDashboardTableEmpty(tbody, 7, 'لا توجد اختبارات مسجلة.');
          renderPaginationControls('examsPagination', data.offset ?? offset, data.limit ?? pagination.exams.limit, data.count ?? 0, data.totalCount ?? 0, 'loadExams');
          return;
        }

        renderPaginationControls('examsPagination', data.offset || 0, data.limit || pagination.exams.limit, data.count, data.totalCount, 'loadExams');

        const examTypeLabels = {
          'MIDTERM': 'منتصف الفصل 📝',
          'FINAL': 'نهائي 🎓',
          'QUIZ': 'قصير ⚡',
          'ORAL': 'شفهي 🗣️',
          'PRACTICAL': 'عملي 🧪'
        };

        tbody.innerHTML = data.exams.map(x => {
          const safeId = escapeHtml(x.id);
          const safeTitle = escapeHtml(x.title);
          const rawType = (x.exam_type || x.type || '').toUpperCase();
          const displayType = examTypeLabels[rawType] || escapeHtml(rawType || 'اختبار');

          return \`<tr>
            <td><strong>\${safeTitle}</strong></td>
            <td>\${escapeHtml(x.subject_name || x.subject_id)}</td>
            <td>\${escapeHtml(x.group_name || x.group_id)}</td>
            <td><code style="color:var(--ruby);">\${escapeHtml(x.exam_date || '-')}</code></td>
            <td><span class="badge" style="background:rgba(255,255,255,0.05);">\${displayType}</span></td>
            <td>\${escapeHtml(x.author_name)}</td>
            <td>
              <button class="action-btn reject" onclick="deleteExam('\${safeId}', '\${safeTitle}')">حذف ✕</button>
            </td>
          </tr>\`;
        }).join('');
      } catch (e) {
        tbody.innerHTML = '<tr><td colspan="7" style="text-align:center; color:var(--ruby);">فشل تحميل الاختبارات</td></tr>';
      }
    }

    async function deleteExam(examId, title) {
      if (!confirm(\`هل أنت متأكد من حذف الاختبار (\${title})؟\`)) return;
      try {
        const res = await fetch('/api/dashboard/exams/' + encodeURIComponent(examId), { method: 'DELETE' });
        const data = await res.json();
        if (dashboardMutationSucceeded(res, data)) {
          showToast('تم حذف الاختبار بنجاح');
          loadExams(pagination.exams.offset);
          loadStats();
        } else {
          alert(dashboardMutationFailureMessage(res, data, 'فشل حذف الاختبار'));
        }
      } catch (e) {
        alert('حدث خطأ أثناء الاتصال بالخادم');
      }
    }

    // Events Loader (Point 31 & 33)
    async function loadEvents(offset = 0) {
      pagination.events.offset = offset;
      const q = document.getElementById('eventSearchInput')?.value || '';
      const tbody = document.getElementById('eventsTableBody');
      tbody.innerHTML = '<tr><td colspan="6" style="text-align:center;">جاري التحميل...</td></tr>';

      try {
        const res = await fetch(\`/api/dashboard/events?q=\${encodeURIComponent(q)}&offset=\${offset}&limit=\${pagination.events.limit}\`);
        const data = await res.json();
        if (!res.ok || data?.success !== true || !Array.isArray(data.events)) {
          renderDashboardTableError(tbody, 6, data, 'تعذر تحميل الفعاليات', 'loadEvents');
          return;
        }
        if (data.events.length === 0) {
          renderDashboardTableEmpty(tbody, 6, 'لا توجد فعاليات مسجلة.');
          renderPaginationControls('eventsPagination', data.offset ?? offset, data.limit ?? pagination.events.limit, data.count ?? 0, data.totalCount ?? 0, 'loadEvents');
          return;
        }

        renderPaginationControls('eventsPagination', data.offset || 0, data.limit || pagination.events.limit, data.count, data.totalCount, 'loadEvents');

        tbody.innerHTML = data.events.map(ev => \`
          <tr>
            <td><strong>\${escapeHtml(ev.title)}</strong></td>
            <td>\${escapeHtml(ev.event_date)}</td>
            <td><span class="badge" style="background:rgba(0,229,255,0.08); border:1px solid var(--border);">\${escapeHtml(ev.category)}</span></td>
            <td>\${ev.group_id === 'all' ? '<span class="badge admin">كامل المدرسة 🏫</span>' : escapeHtml(ev.group_name || ev.group_id)}</td>
            <td>\${escapeHtml(ev.author_name)}</td>
            <td>\${escapeHtml(ev.description || '-')}</td>
          </tr>
        \`).join('');
      } catch (e) {
        tbody.innerHTML = '<tr><td colspan="6" style="text-align:center; color:var(--ruby);">فشل تحميل الفعاليات</td></tr>';
      }
    }

    // Holidays Management (Point 35)
    async function loadHolidays() {
      const tbody = document.getElementById('holidaysTableBody');
      tbody.innerHTML = '<tr><td colspan="6" style="text-align:center;">جاري جلب الإجازات المدرسية...</td></tr>';

      try {
        const res = await fetch('/api/dashboard/holidays');
        const data = await res.json();
        if (!res.ok || data?.success !== true || !Array.isArray(data.holidays)) {
          renderDashboardTableError(tbody, 6, data, 'تعذر تحميل الإجازات المدرسية', 'loadHolidays');
          return;
        }
        if (data.holidays.length === 0) {
          renderDashboardTableEmpty(tbody, 6, 'لا توجد إجازات مدرسية مسجلة حالياً.');
          return;
        }

        tbody.innerHTML = data.holidays.map(h => \`
          <tr>
            <td><strong style="color:var(--emerald);">🌴 \${escapeHtml(h.title)}</strong></td>
            <td><code>\${escapeHtml(h.event_date)}</code></td>
            <td>\${h.group_id === 'all' ? '<span class="badge admin">كامل المدرسة 🏫</span>' : escapeHtml(h.group_name || h.group_id)}</td>
            <td>\${escapeHtml(h.description || '-')}</td>
            <td>\${escapeHtml(h.author_name)}</td>
            <td>
              <button class="action-btn reject" data-id="\${escapeHtml(h.id)}" data-title="\${escapeHtml(h.title)}" onclick="deleteHoliday(this.getAttribute('data-id'), this.getAttribute('data-title'))">حذف الإجازة ✕</button>
            </td>
          </tr>
        \`).join('');
      } catch (e) {
        tbody.innerHTML = '<tr><td colspan="6" style="text-align:center; color:var(--ruby);">فشل تحميل الإجازات</td></tr>';
      }
    }

    async function openHolidayModal() {
      document.getElementById('holidayTitle').value = '';
      document.getElementById('holidayDate').value = new Date().toISOString().split('T')[0];
      document.getElementById('holidayReason').value = '';
      
      const sel = document.getElementById('holidayGroupId');
      sel.innerHTML = '<option value="all">🏫 كامل المدرسة (جميع الشعب والمراحل)</option>';
      try {
        const res = await fetch('/api/dashboard/groups');
        const data = await res.json();
        if (!res.ok || data?.success !== true || !Array.isArray(data.groups)) {
          setDashboardSelectError(sel, dashboardResponseMessage(data, 'تعذر تحميل الشعب؛ يمكنك اختيار كامل المدرسة أو إعادة المحاولة لاحقاً.'));
          sel.insertAdjacentHTML('afterbegin', '<option value="all">🏫 كامل المدرسة (جميع الشعب والمراحل)</option>');
          return;
        }
        clearDashboardSelectError(sel);
        data.groups.forEach(g => {
          sel.innerHTML += \`<option value="\${escapeHtml(g.id)}">شعبة: \${escapeHtml(g.name)}</option>\`;
        });
      } catch (e) {
        setDashboardSelectError(sel, 'تعذر الاتصال بالخادم؛ يمكنك اختيار كامل المدرسة أو إعادة المحاولة لاحقاً.');
        sel.insertAdjacentHTML('afterbegin', '<option value="all">🏫 كامل المدرسة (جميع الشعب والمراحل)</option>');
      }

      document.getElementById('holidayModal').style.display = 'flex';
    }

    function closeHolidayModal() {
      document.getElementById('holidayModal').style.display = 'none';
    }

    async function submitCreateHoliday() {
      const title = document.getElementById('holidayTitle').value.trim();
      const date = document.getElementById('holidayDate').value;
      const groupId = document.getElementById('holidayGroupId').value;
      const reason = document.getElementById('holidayReason').value.trim();

      if (!title) { alert('الرجاء كتابة عنوان الإجازة'); return; }
      if (!date) { alert('الرجاء تحديد تاريخ الإجازة'); return; }
      if (!reason) { alert('السبب والمبرر الإداري إلزامي لاعتماد الإجازة الرسمية'); return; }

      try {
        const res = await fetch('/api/dashboard/holidays', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({
            title,
            date,
            eventDate: date,
            groupId,
            reason,
            description: reason,
            isSchoolWide: groupId === 'all'
          })
        });
        const data = await res.json();
        if (dashboardMutationSucceeded(res, data)) {
          showToast(data.message || 'تم اعتماد وتثبيت الإجازة المدرسية بنجاح 🌴');
          closeHolidayModal();
          loadHolidays();
          loadStats();
        } else {
          alert(dashboardMutationFailureMessage(res, data, 'فشلت عملية إنشاء الإجازة'));
        }
      } catch (e) {
        alert('حدث خطأ أثناء إنشاء الإجازة');
      }
    }

    async function deleteHoliday(id, title) {
      if (!confirm(\`هل أنت متأكد من إلغاء وحذف الإجازة الرسمية (\${title}) من التقويم؟\`)) return;
      try {
        const res = await fetch('/api/dashboard/holidays/' + encodeURIComponent(id), { method: 'DELETE' });
        const data = await res.json();
        if (dashboardMutationSucceeded(res, data)) {
          showToast(data.message || 'تم حذف الإجازة بنجاح');
          loadHolidays();
          loadStats();
        } else {
          alert(dashboardMutationFailureMessage(res, data, 'فشل حذف الإجازة'));
        }
      } catch (e) {
        alert('حدث خطأ');
      }
    }

    // Issues Loader (Point 31 & 33)
    async function loadIssues(offset = 0) {
      pagination.issues.offset = offset;
      const status = document.getElementById('issueStatusFilter')?.value || 'ALL';
      const tbody = document.getElementById('issuesTableBody');
      tbody.innerHTML = '<tr><td colspan="7" style="text-align:center;">جاري جلب البلاغات...</td></tr>';

      try {
        const res = await fetch(\`/api/dashboard/issues?status=\${status}&offset=\${offset}&limit=\${pagination.issues.limit}\`);
        const data = await res.json();
        if (!res.ok || data?.success !== true || !Array.isArray(data.issues)) {
          renderDashboardTableError(tbody, 7, data, 'تعذر تحميل البلاغات', 'loadIssues');
          return;
        }
        if (data.issues.length === 0) {
          renderDashboardTableEmpty(tbody, 7, 'لا توجد بلاغات مسجلة ضمن هذا المرشح.');
          renderPaginationControls('issuesPagination', data.offset ?? offset, data.limit ?? pagination.issues.limit, data.count ?? 0, data.totalCount ?? 0, 'loadIssues');
          return;
        }

        renderPaginationControls('issuesPagination', data.offset || 0, data.limit || pagination.issues.limit, data.count, data.totalCount, 'loadIssues');

        tbody.innerHTML = data.issues.map(iss => \`
          <tr>
            <td><strong>\${escapeHtml(iss.title)}</strong></td>
            <td>\${escapeHtml(iss.description)}</td>
            <td><span class="badge" style="background:rgba(239,83,80,0.1); color:var(--ruby); border:1px solid var(--ruby);">\${escapeHtml(iss.status)}</span></td>
            <td>\${escapeHtml(iss.group_name || iss.group_id)}</td>
            <td>\${escapeHtml(iss.reporter_name)}</td>
            <td>\${escapeHtml(new Date(iss.created_at).toLocaleDateString('ar-EG'))}</td>
            <td>
              <button class="action-btn" data-id="\${escapeHtml(iss.created_by)}" onclick="openUserDetailModal(this.getAttribute('data-id'))">مقدم البلاغ 👤</button>
            </td>
          </tr>
        \`).join('');
      } catch (e) {
        tbody.innerHTML = '<tr><td colspan="7" style="text-align:center; color:var(--ruby);">فشل تحميل البلاغات</td></tr>';
      }
    }


    let ownerBugReportsOffset = 0;
    let ownerBugReportAssignees = [];
    const OWNER_BUG_REPORTS_PAGE_SIZE = 20;

    function bugReportStatusLabel(status) {
      const labels = {
        NEW: 'جديد',
        TRIAGED: 'تمت المراجعة الأولية',
        INVESTIGATING: 'قيد التحقيق',
        NEEDS_INFO: 'بحاجة إلى معلومات',
        FIXED: 'تم الإصلاح',
        VERIFIED: 'تم التحقق',
        CLOSED: 'مغلق',
        DUPLICATE: 'مكرر'
      };
      return labels[status] || status;
    }

    function bugReportCategoryLabel(category) {
      const labels = {
        CRASH: 'انهيار التطبيق',
        UI: 'مشكلة واجهة',
        PERFORMANCE: 'بطء أو أداء',
        DATA_SYNC: 'مزامنة البيانات',
        LOGIN: 'تسجيل الدخول',
        OTHER: 'أخرى'
      };
      return labels[category] || category;
    }

    function bugReportSeverityLabel(severity) {
      const labels = { LOW: 'منخفضة', NORMAL: 'عادية', HIGH: 'مرتفعة', CRITICAL: 'حرجة' };
      return labels[severity] || severity;
    }

    function renderBugReportMetadata(metadata) {
      if (!metadata || typeof metadata !== 'object') return '';
      const fields = [
        ['appVersion', 'إصدار التطبيق'],
        ['buildNumber', 'رقم البناء'],
        ['manufacturer', 'الشركة المصنعة'],
        ['model', 'الجهاز'],
        ['androidVersion', 'Android'],
        ['locale', 'اللغة والمنطقة'],
        ['screenName', 'الشاشة'],
        ['occurredAt', 'وقت حدوث المشكلة']
      ];
      const visible = fields.filter(item => metadata[item[0]] !== undefined && metadata[item[0]] !== null && metadata[item[0]] !== '');
      if (!visible.length) return '<p style="color:var(--text-sec);">لم تُرفق بيانات جهاز.</p>';
      return '<div class="bug-meta-grid">' + visible.map(item => {
        const value = item[0] === 'occurredAt'
          ? new Date(Number(metadata[item[0]])).toLocaleString('ar-YE')
          : metadata[item[0]];
        return '<div><small>' + escapeHtml(item[1]) + '</small><strong>' + escapeHtml(String(value)) + '</strong></div>';
      }).join('') + '</div>';
    }

    function renderOwnerBugReport(report) {
      const card = document.createElement('article');
      card.className = 'section-card';
      card.dataset.bugReportCard = 'true';
      card.dataset.reportId = report.id;
      const created = new Date(report.createdAt).toLocaleString('ar-YE');
      const attachments = Array.isArray(report.attachments) && report.attachments.length
        ? '<div class="bug-attachments">' + report.attachments.map(item =>
            '<a href="' + escapeHtml(item.url) + '" target="_blank" rel="noopener noreferrer">' +
            '<img src="' + escapeHtml(item.url) + '" loading="lazy" alt="صورة مرفقة بالبلاغ">' +
            '<span>فتح الصورة المرفقة</span></a>'
          ).join('') + '</div>'
        : '<p style="color:var(--text-sec);">لا توجد صورة مرفقة.</p>';

      const assigneeOptions = '<option value="">غير مسند</option>' + ownerBugReportAssignees.map(person =>
        '<option value="' + escapeHtml(String(person.id)) + '"' +
          (report.assignedTo === person.id ? ' selected' : '') + '>' +
          escapeHtml(person.fullName || person.id) + ' — ' +
          escapeHtml(person.role === 'VERIFIED_TEACHER' ? 'أستاذ معتمد' : person.role === 'TEACHER' ? 'أستاذ' : 'إدارة') +
        '</option>'
      ).join('');
      card.innerHTML =
        '<div class="section-header" style="align-items:flex-start; gap:0.75rem;">' +
          '<div style="min-width:0; flex:1;">' +
            '<div style="display:flex; flex-wrap:wrap; gap:0.4rem; align-items:center;">' +
              '<span class="badge">' + escapeHtml(bugReportCategoryLabel(report.category)) + '</span>' +
              '<span class="badge">' + escapeHtml(bugReportSeverityLabel(report.severity)) + '</span>' +
              '<span class="badge">' + escapeHtml(bugReportStatusLabel(report.status)) + '</span>' +
            '</div>' +
            '<h3 style="margin:0.65rem 0 0.25rem;">' + escapeHtml(report.title) + '</h3>' +
            '<div style="font-size:0.78rem; color:var(--text-sec);">رقم البلاغ: ' + escapeHtml(report.id) + ' • ' + escapeHtml(created) + '</div>' +
          '</div>' +
        '</div>' +
        '<div class="bug-report-grid">' +
          '<div><small>صاحب البلاغ</small><strong>' + escapeHtml(report.reporter?.fullName || '') + '</strong><span>' + escapeHtml(report.reporter?.phoneNumber || '') + '</span></div>' +
          '<div><small>الدور / الصف / الشعبة</small><strong>' + escapeHtml(report.reporter?.role || '') + '</strong><span>' + escapeHtml(String(report.reporter?.gradeId || '—')) + ' / ' + escapeHtml(report.reporter?.sectionId || '—') + '</span></div>' +
        '</div>' +
        '<div style="margin-top:0.8rem;"><strong>وصف المشكلة</strong><p style="white-space:pre-wrap; overflow-wrap:anywhere;">' + escapeHtml(report.description) + '</p></div>' +
        '<div style="margin-top:0.8rem;"><strong>خطوات إعادة المشكلة</strong><p style="white-space:pre-wrap; overflow-wrap:anywhere;">' + escapeHtml(report.reproductionSteps || 'لم يحدد المستخدم خطوات إعادة المشكلة.') + '</p></div>' +
        '<div style="margin-top:0.8rem;"><strong>بيانات الجهاز المسموح بها</strong>' + renderBugReportMetadata(report.metadata) + '</div>' +
        '<div style="margin-top:0.8rem;"><strong>المرفقات</strong>' + attachments + '</div>' +
        '<div class="bug-report-controls">' +
          '<label>الحالة<select class="search-input" data-bug-status>' +
            ['NEW','TRIAGED','INVESTIGATING','NEEDS_INFO','FIXED','VERIFIED','CLOSED','DUPLICATE'].map(value =>
              '<option value="' + value + '"' + (report.status === value ? ' selected' : '') + '>' + bugReportStatusLabel(value) + '</option>'
            ).join('') +
          '</select></label>' +
          '<label>درجة الخطورة<select class="search-input" data-bug-severity>' +
            ['LOW','NORMAL','HIGH','CRITICAL'].map(value =>
              '<option value="' + value + '"' + (report.severity === value ? ' selected' : '') + '>' + bugReportSeverityLabel(value) + '</option>'
            ).join('') +
          '</select></label>' +
          '<label>مسؤول المتابعة<select class="search-input" data-bug-assignee>' + assigneeOptions + '</select></label>' +
          '<label>ملاحظات داخلية (لا تظهر للمستخدم)<textarea class="search-input" rows="3" maxlength="2500" data-bug-notes placeholder="ملاحظات فريق المتابعة">' + escapeHtml(report.ownerNotes || '') + '</textarea></label>' +
          '<div style="display:flex; justify-content:flex-end; align-items:center; gap:0.6rem;">' +
            '<span style="font-size:0.75rem; color:var(--text-sec);">' + escapeHtml(report.assignedToName || 'غير مسند') + '</span>' +
            '<button type="button" class="action-btn" data-bug-save>حفظ المتابعة</button>' +
          '</div>' +
        '</div>';

      card.querySelector('[data-bug-save]')?.addEventListener('click', () => updateOwnerBugReport(card));
      return card;
    }

    async function loadOwnerBugReports(offset = 0) {
      ownerBugReportsOffset = Math.max(0, offset);
      const list = document.getElementById('bugReportsList');
      const count = document.getElementById('bugReportsCount');
      const paginationEl = document.getElementById('bugReportsPagination');
      if (!list) return;
      list.innerHTML = '<div class="empty-state">جاري تحميل بلاغات التطبيق...</div>';
      const status = document.getElementById('bugReportStatusFilter')?.value || 'ALL';
      const query = document.getElementById('bugReportSearch')?.value || '';
      const params = new URLSearchParams({
        status,
        q: query,
        offset: String(ownerBugReportsOffset),
        limit: String(OWNER_BUG_REPORTS_PAGE_SIZE)
      });
      try {
        const response = await fetch('/api/dashboard/bug-reports?' + params.toString());
        const data = await response.json();
        if (!response.ok || data?.success !== true || !Array.isArray(data.reports)) {
          list.innerHTML = '<div class="empty-state" style="color:var(--ruby);">' + escapeHtml(data?.message || 'تعذر تحميل بلاغات التطبيق.') + '</div>';
          if (count) count.textContent = '';
          if (paginationEl) paginationEl.innerHTML = '';
          return;
        }
        ownerBugReportAssignees = Array.isArray(data.assignees) ? data.assignees : [];
        if (count) count.textContent = 'عدد البلاغات المطابقة: ' + Number(data.totalCount || 0);
        list.innerHTML = '';
        if (data.reports.length === 0) {
          list.innerHTML = '<div class="empty-state">لا توجد بلاغات ضمن المرشح الحالي.</div>';
        } else {
          data.reports.forEach(report => list.appendChild(renderOwnerBugReport(report)));
        }
        renderPaginationControls(
          'bugReportsPagination',
          data.offset || 0,
          data.limit || OWNER_BUG_REPORTS_PAGE_SIZE,
          data.reports.length,
          data.totalCount || 0,
          'loadOwnerBugReports'
        );
      } catch (error) {
        list.innerHTML = '<div class="empty-state" style="color:var(--ruby);">تعذر الاتصال لتحميل البلاغات.</div>';
        if (paginationEl) paginationEl.innerHTML = '';
      }
    }

    async function updateOwnerBugReport(card) {
      const reportId = card?.dataset?.reportId;
      if (!reportId) return;
      const button = card.querySelector('[data-bug-save]');
      if (button) {
        button.disabled = true;
        button.textContent = 'جارٍ الحفظ...';
      }
      const payload = {
        status: card.querySelector('[data-bug-status]')?.value,
        severity: card.querySelector('[data-bug-severity]')?.value,
        ownerNotes: card.querySelector('[data-bug-notes]')?.value || '',
        assignedTo: card.querySelector('[data-bug-assignee]')?.value || null
      };
      try {
        const response = await fetch('/api/dashboard/bug-reports/' + encodeURIComponent(reportId) + '/status', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify(payload)
        });
        const data = await response.json();
        if (!response.ok || data?.success !== true) {
          alert(data?.message || 'تعذر حفظ تحديث البلاغ.');
          return;
        }
        if (typeof showToast === 'function') showToast('تم حفظ تحديث البلاغ');
        await loadOwnerBugReports(ownerBugReportsOffset);
      } catch (error) {
        alert('تعذر الاتصال لحفظ تحديث البلاغ.');
      } finally {
        if (button) {
          button.disabled = false;
          button.textContent = 'حفظ المتابعة';
        }
      }
    }

    // Schedules Management (D-04)
    async function loadSchedules() {
      const tbody = document.getElementById('schedulesTableBody');
      tbody.innerHTML = '<tr><td colspan="4" style="text-align:center;">جاري جلب الجداول الدراسية...</td></tr>';
      
      const groupFilter = document.getElementById('scheduleGroupFilter');
      if (groupFilter && groupFilter.options.length <= 1) {
        try {
          const gRes = await fetch('/api/dashboard/groups');
          const gData = await gRes.json();
          if (!gRes.ok || gData?.success !== true || !Array.isArray(gData.groups)) {
            setDashboardSelectError(groupFilter, dashboardResponseMessage(gData, 'تعذر تحميل قائمة الشعب'));
          } else if (gData.groups.length === 0) {
            groupFilter.innerHTML = '<option value="">لا توجد مجموعات مسجلة</option>';
            clearDashboardSelectError(groupFilter);
          } else {
            clearDashboardSelectError(groupFilter);
            groupFilter.innerHTML = '<option value="">-- جميع الشعب الدراسية --</option>';
            gData.groups.forEach(g => {
              groupFilter.innerHTML += \`<option value="\${escapeHtml(g.id)}">\${escapeHtml(g.name)} (\${escapeHtml(g.grade || '')})</option>\`;
            });
          }
        } catch (e) {
          setDashboardSelectError(groupFilter, 'تعذر الاتصال بالخادم لتحميل الشعب');
        }
      }

      const selectedGroupId = groupFilter?.value || '';
      try {
        const res = await fetch('/api/dashboard/schedules' + (selectedGroupId ? '?groupId=' + encodeURIComponent(selectedGroupId) : ''));
        const data = await res.json();
        if (!res.ok || data?.success !== true || !Array.isArray(data.groups)) {
          renderDashboardTableError(tbody, 4, data, 'تعذر تحميل الجداول الدراسية', 'loadSchedules');
          return;
        }
        if (data.groups.length === 0) {
          renderDashboardTableEmpty(tbody, 4, 'لا توجد جداول مسجلة للمجموعات المحددة.');
          return;
        }

        tbody.innerHTML = data.groups.map(g => {
          const safeId = escapeHtml(g.id);
          const safeName = escapeHtml(g.name);
          const totalSlots = g.totalSlots ?? (Array.isArray(g.slots) ? g.slots.length : null);

          return \`<tr>
            <td><strong>\${safeName}</strong> <span style="font-size:0.75rem; color:var(--text-sec);">(\${escapeHtml(g.grade || '')})</span></td>
            <td><span class="badge" style="background:rgba(0,229,255,0.08); border:1px solid var(--border);">\${dashboardCountText(totalSlots)} حصة مسجلة</span></td>
            <td><code>الأحد - الخميس (7 حصص يومياً)</code></td>
            <td>
              <button class="action-btn" onclick="viewWeeklyGrid('\${safeId}', '\${safeName}')">عرض الجدول الأسبوعي 📅</button>
              <button class="action-btn reject" onclick="resetSchedule('\${safeId}', '\${safeName}')">تصفير الجدول ⚠️</button>
            </td>
          </tr>\`;
        }).join('');
      } catch (e) {
        tbody.innerHTML = '<tr><td colspan="4" style="text-align:center; color:var(--ruby);">فشل تحميل الجداول الدراسية</td></tr>';
      }
    }

    function onScheduleGroupFilterChanged() {
      closeWeeklyGrid();
      loadSchedules();
    }

    async function viewWeeklyGrid(groupId, groupName) {
      const container = document.getElementById('weeklyScheduleGridContainer');
      const titleElem = document.getElementById('weeklyGridGroupTitle');
      const tableBody = document.getElementById('weeklyGridTableBody');
      const renderLoadError = message => {
        if (!tableBody) return;
        const row = document.createElement('tr');
        const cell = document.createElement('td');
        cell.colSpan = 8;
        cell.setAttribute('role', 'alert');
        cell.style.cssText = 'text-align:center; color:var(--ruby); padding:1rem;';
        cell.textContent = message;
        const retry = document.createElement('button');
        retry.type = 'button';
        retry.className = 'action-btn';
        retry.textContent = 'إعادة المحاولة';
        retry.addEventListener('click', () => viewWeeklyGrid(groupId, groupName));
        cell.append(document.createTextNode(' '), retry);
        row.appendChild(cell);
        tableBody.replaceChildren(row);
      };
      if (titleElem) titleElem.textContent = 'الجدول الأسبوعي المعتمد: ' + groupName;
      if (tableBody) tableBody.innerHTML = '<tr><td colspan="8" style="text-align:center;">جاري جلب وتوزيع حصص الأسبوع...</td></tr>';
      container.style.display = 'block';
      container.scrollIntoView({ behavior: 'smooth' });

      try {
        const res = await fetch('/api/dashboard/schedules?groupId=' + encodeURIComponent(groupId));
        const data = await res.json();
        if (!res.ok || data?.success !== true || !Array.isArray(data.slots)) {
          const message = !res.ok && data?.success === true
            ? 'تعذر تأكيد تحميل الجدول من الخادم.'
            : dashboardResponseMessage(data, 'تعذر تحميل الحصص الأسبوعية');
          renderLoadError(message);
          return;
        }
        const slots = data.slots;
        const days = [
          { key: 0, name: 'الأحد' },
          { key: 1, name: 'الإثنين' },
          { key: 2, name: 'الثلاثاء' },
          { key: 3, name: 'الأربعاء' },
          { key: 4, name: 'الخميس' }
        ];

        let rowsHtml = '';
        days.forEach(day => {
          rowsHtml += \`<tr><td><strong>\${day.name}</strong></td>\`;
          for (let slotNum = 1; slotNum <= 7; slotNum++) {
            const slotItem = slots.find(s => Number(s.day_of_week) === day.key && Number(s.slot_number) === slotNum);
            if (slotItem) {
              const subject = escapeHtml(slotItem.subject_name || slotItem.subject_id || 'مادة');
              const color = slotItem.color_hex || 'var(--cyan)';
              const timeStr = (slotItem.start_time && slotItem.end_time) ? \`<div style="font-size:0.65rem; color:var(--text-muted);">\${escapeHtml(slotItem.start_time)}-\${escapeHtml(slotItem.end_time)}</div>\` : '';
              rowsHtml += \`<td><span class="badge" style="background:rgba(255,255,255,0.04); border:1px solid \${escapeHtml(color)}; color:\${escapeHtml(color)};">\${subject}</span>\${timeStr}</td>\`;
            } else {
              rowsHtml += '<td style="color:var(--text-muted); font-size:0.75rem;">-</td>';
            }
          }
          rowsHtml += '</tr>';
        });

        tableBody.innerHTML = rowsHtml;
      } catch (e) {
        renderLoadError('تعذر الاتصال بالخادم لتحميل الحصص الأسبوعية.');
      }
    }

    function closeWeeklyGrid() {
      const container = document.getElementById('weeklyScheduleGridContainer');
      if (container) container.style.display = 'none';
    }

    async function resetSchedule(groupId, groupName) {
      if (!confirm(\`هل أنت متأكد من رغبتك في تصفير وحذف جميع الحصص المجدولة لشعبة (\${groupName})؟\`)) return;
      try {
        const res = await fetch('/api/dashboard/schedules/' + encodeURIComponent(groupId) + '/reset', { method: 'POST' });
        const data = await res.json();
        if (dashboardMutationSucceeded(res, data)) {
          showToast('تم تصفير جدول الشعبة بنجاح ⚠️');
          closeWeeklyGrid();
          loadSchedules();
        } else {
          alert(dashboardMutationFailureMessage(res, data, 'فشل تصفير الجدول'));
        }
      } catch (e) {
        alert('حدث خطأ أثناء الاتصال بالخادم');
      }
    }

    // Decisions & Voting Governance (D-04)
    async function loadDecisions() {
      const tbody = document.getElementById('decisionsTableBody');
      tbody.innerHTML = '<tr><td colspan="7" style="text-align:center;">جاري جلب القرارات والتصويتات...</td></tr>';
      try {
        const res = await fetch('/api/dashboard/decisions');
        const data = await res.json();
        if (!res.ok || data?.success !== true || !Array.isArray(data.decisions)) {
          renderDashboardTableError(tbody, 7, data, 'تعذر تحميل القرارات والتصويتات', 'loadDecisions');
          return;
        }
        if (data.decisions.length === 0) {
          renderDashboardTableEmpty(tbody, 7, 'لا توجد قرارات أو تصويتات مسجلة.');
          return;
        }

        tbody.innerHTML = data.decisions.map(d => {
          const safeId = escapeHtml(d.id);
          const reqType = escapeHtml(d.request_type || d.type || 'قرار');
          const reason = escapeHtml(d.reason || d.description || '-');
          const group = escapeHtml(d.group_name || d.group_id || 'عام');
          const yesVotes = dashboardCountText(d.votes_for ?? d.yes_votes);
          const noVotes = dashboardCountText(d.votes_against ?? d.no_votes);
          const status = (d.status || 'PENDING').toUpperCase();
          const creator = escapeHtml(d.creator_name || d.created_by || '-');

          let statusBadge = \`<span class="badge" style="background:rgba(255,160,0,0.1); color:var(--amber); border:1px solid var(--amber);">\${status}</span>\`;
          if (status === 'APPROVED' || status === 'APPLIED') {
            statusBadge = '<span class="badge" style="background:rgba(0,230,118,0.1); color:var(--emerald); border:1px solid var(--emerald);">معتمد ✅</span>';
          } else if (status === 'REJECTED') {
            statusBadge = '<span class="badge" style="background:rgba(239,83,80,0.1); color:var(--ruby); border:1px solid var(--ruby);">مرفوض ✕</span>';
          }

          const canAction = status === 'PENDING';

          return \`<tr>
            <td><strong style="color:var(--cyan);">\${reqType}</strong></td>
            <td>\${reason}</td>
            <td>\${group}</td>
            <td><span style="color:var(--emerald);">👍 \${yesVotes}</span> / <span style="color:var(--ruby);">👎 \${noVotes}</span></td>
            <td>\${statusBadge}</td>
            <td>\${creator}</td>
            <td>
              \${canAction ? \`
                <button class="action-btn" onclick="applyDecision('\${safeId}')">اعتماد وتطبيق ✅</button>
                <button class="action-btn reject" onclick="rejectDecision('\${safeId}')">رفض ✕</button>
              \` : '<span style="color:var(--text-muted); font-size:0.75rem;">تم البت فيه</span>'}
            </td>
          </tr>\`;
        }).join('');
      } catch (e) {
        tbody.innerHTML = '<tr><td colspan="7" style="text-align:center; color:var(--ruby);">فشل تحميل القرارات</td></tr>';
      }
    }

    async function applyDecision(id) {
      if (!confirm('هل أنت متأكد من اعتماد وتطبيق هذا القرار رسمياً؟')) return;
      try {
        const res = await fetch('/api/dashboard/decisions/' + encodeURIComponent(id) + '/apply', { method: 'POST' });
        const data = await res.json();
        if (dashboardMutationSucceeded(res, data)) {
          showToast('تم اعتماد القرار وتطبيقه بنجاح ✅');
          loadDecisions();
        } else {
          alert(dashboardMutationFailureMessage(res, data, 'فشل تطبيق القرار'));
        }
      } catch (e) {
        alert('حدث خطأ أثناء الاتصال بالخادم');
      }
    }

    async function rejectDecision(id) {
      if (!confirm('هل أنت متأكد من رفض هذا القرار رسمياً؟')) return;
      try {
        const res = await fetch('/api/dashboard/decisions/' + encodeURIComponent(id) + '/reject', { method: 'POST' });
        const data = await res.json();
        if (dashboardMutationSucceeded(res, data)) {
          showToast('تم رفض القرار وإغلاقه');
          loadDecisions();
        } else {
          alert(dashboardMutationFailureMessage(res, data, 'فشل رفض القرار'));
        }
      } catch (e) {
        alert('حدث خطأ أثناء الاتصال بالخادم');
      }
    }

    // Content Corrections (D-04)
    async function loadCorrections() {
      const tbody = document.getElementById('correctionsTableBody');
      tbody.innerHTML = '<tr><td colspan="5" style="text-align:center;">جاري جلب مقترحات التصحيح...</td></tr>';
      try {
        const res = await fetch('/api/dashboard/corrections');
        const data = await res.json();
        if (!res.ok || data?.success !== true || !Array.isArray(data.corrections)) {
          renderDashboardTableError(tbody, 5, data, 'تعذر تحميل مقترحات التصحيح', 'loadCorrections');
          return;
        }
        if (data.corrections.length === 0) {
          renderDashboardTableEmpty(tbody, 5, 'لا توجد مقترحات تصحيح مسجلة.');
          return;
        }

        tbody.innerHTML = data.corrections.map(c => \`<tr>
          <td><strong>\${escapeHtml(c.target_title || c.target_id || '-')}</strong></td>
          <td><span class="badge" style="background:rgba(0,229,255,0.08); border:1px solid var(--border);">\${escapeHtml(c.correction_type || c.target_type || 'محتوى')}</span></td>
          <td>\${escapeHtml(c.suggested_text || c.note || c.correction_text || '-')}</td>
          <td>\${escapeHtml(c.user_name || c.author_name || c.created_by || '-')}</td>
          <td><code>\${escapeHtml(new Date(c.created_at).toLocaleString('ar-EG'))}</code></td>
        </tr>\`).join('');
      } catch (e) {
        tbody.innerHTML = '<tr><td colspan="5" style="text-align:center; color:var(--ruby);">فشل تحميل مقترحات التصحيح</td></tr>';
      }
    }

    // Chat Messages Loader & Filter (Point 31, 33 & D-03)
    async function loadGroupsForChat() {
      const sel = document.getElementById('chatGroupFilter');
      if (!sel || sel.options.length > 1) return;
      try {
        const res = await fetch('/api/dashboard/groups');
        const data = await res.json();
        if (!res.ok || data?.success !== true || !Array.isArray(data.groups)) {
          setDashboardSelectError(sel, dashboardResponseMessage(data, 'تعذر تحميل قائمة الشعب'));
          return;
        }
        clearDashboardSelectError(sel);
        sel.innerHTML = '<option value="">-- جميع الشعب --</option>';
        if (data.groups.length === 0) {
          sel.innerHTML = '<option value="">لا توجد مجموعات مسجلة</option>';
          return;
        }
        data.groups.forEach(g => {
          sel.innerHTML += \`<option value="\${escapeHtml(g.id)}">\${escapeHtml(g.name)}</option>\`;
        });
      } catch (e) {
        setDashboardSelectError(sel, 'تعذر الاتصال بالخادم لتحميل قائمة الشعب');
      }
    }

    async function loadChatMessages(offset = 0) {
      pagination.chat.offset = offset;
      await loadGroupsForChat();
      const q = document.getElementById('chatSearchInput')?.value || '';
      const groupId = document.getElementById('chatGroupFilter')?.value || '';
      const order = document.getElementById('chatOrderFilter')?.value || 'DESC';
      const tbody = document.getElementById('chatTableBody');
      tbody.innerHTML = '<tr><td colspan="5" style="text-align:center;">جاري جلب الرسائل...</td></tr>';

      try {
        const res = await fetch(\`/api/dashboard/chat-messages?q=\${encodeURIComponent(q)}&groupId=\${encodeURIComponent(groupId)}&order=\${encodeURIComponent(order)}&offset=\${offset}&limit=\${pagination.chat.limit}\`);
        const data = await res.json();
        if (!res.ok || data?.success !== true || !Array.isArray(data.messages)) {
          renderDashboardTableError(tbody, 5, data, 'تعذر تحميل رسائل المحادثة', 'loadChatMessages');
          return;
        }
        if (data.messages.length === 0) {
          renderDashboardTableEmpty(tbody, 5, 'لا توجد رسائل مطابقة للبحث أو المجموعة المحددة.');
          renderPaginationControls('chatPagination', data.offset ?? offset, data.limit ?? pagination.chat.limit, data.count ?? 0, data.totalCount ?? 0, 'loadChatMessages');
          return;
        }

        renderPaginationControls('chatPagination', data.offset || 0, data.limit || pagination.chat.limit, data.count, data.totalCount, 'loadChatMessages');

        tbody.innerHTML = data.messages.map(m => {
          const safeId = escapeHtml(m.id);
          const safeUserId = escapeHtml(m.user_id || m.sender_id || '');
          const safeUserName = escapeHtml(m.full_name || m.user_name || m.sender_name || 'طالب');
          const safeGroupName = escapeHtml(m.group_name || m.group_id || '-');
          const safeMessage = escapeHtml(m.message || m.content || m.text || '');
          const safeDate = escapeHtml(new Date(m.created_at || m.timestamp).toLocaleString('ar-EG'));

          return \`<tr>
            <td>
              <strong style="cursor:pointer; color:var(--cyan); text-decoration:underline;" data-id="\${safeUserId}" onclick="openUserDetailModal(this.getAttribute('data-id'))">\${safeUserName}</strong>
            </td>
            <td><span class="badge" style="background:rgba(255,255,255,0.05);">\${safeGroupName}</span></td>
            <td style="max-width:300px; word-break:break-word;">\${safeMessage}</td>
            <td><code>\${safeDate}</code></td>
            <td>
              <button class="action-btn reject" onclick="deleteChatMessage('\${safeId}')">حذف ✕</button>
            </td>
          </tr>\`;
        }).join('');
      } catch (e) {
        tbody.innerHTML = '<tr><td colspan="5" style="text-align:center; color:var(--ruby);">فشل تحميل رسائل النقاش</td></tr>';
      }
    }

    async function deleteChatMessage(msgId) {
      if (!confirm('هل أنت متأكد من حذف هذه الرسالة من النقاش العام؟')) return;
      try {
        const res = await fetch('/api/dashboard/chat-messages/' + encodeURIComponent(msgId), { method: 'DELETE' });
        const data = await res.json();
        if (dashboardMutationSucceeded(res, data)) {
          showToast('تم حذف الرسالة بنجاح');
          loadChatMessages(pagination.chat.offset);
          loadStats();
        } else {
          alert(dashboardMutationFailureMessage(res, data, 'فشل حذف الرسالة'));
        }
      } catch (e) {
        alert('حدث خطأ أثناء الاتصال بالخادم');
      }
    }

    // SQL Studio Runner — consumes the canonical handleExecuteSql response.
    async function runSqlConsole() {
      const query = document.getElementById('sqlQuery')?.value.trim() || '';
      const output = document.getElementById('sqlResult');
      if (!output) return;

      if (!query) {
        output.textContent = 'الرجاء كتابة استعلام SQL أولاً';
        return;
      }

      output.innerHTML = '<div role="status" style="color:var(--text-sec); font-size:0.85rem;">جاري تنفيذ الاستعلام في قاعدة البيانات...</div>';

      try {
        const res = await fetch('/api/dashboard/sql', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ query })
        });
        const data = await res.json();

        if (!res.ok || data?.success !== true) {
          const serverError = typeof data?.error === 'string' ? data.error.trim() : '';
          const serverMessage = typeof data?.message === 'string' ? data.message.trim() : '';
          const message = serverError || serverMessage || 'فشل الاستعلام';
          output.innerHTML = '<div role="alert" style="color:var(--ruby); font-family:monospace; font-size:0.85rem; padding:0.5rem; background:rgba(239,83,80,0.1); border-radius:6px;">خطأ في التنفيذ: ' + escapeHtml(message) + '</div>';
          return;
        }

        if (data.type === 'MUTATION') {
          const rawChanges = data.meta?.changes;
          const changes = Number(rawChanges);
          const changesText = Number.isFinite(changes) && changes >= 0
            ? 'تم التأثير على ' + String(changes) + ' صف.'
            : 'عدد الصفوف المتأثرة غير متاح.';
          const message = typeof data.message === 'string' && data.message.trim()
            ? data.message.trim()
            : 'تم تنفيذ أمر التعديل بنجاح.';
          output.innerHTML = '<div role="status" style="color:var(--emerald); font-family:monospace; font-size:0.85rem; padding:0.5rem; background:rgba(0,230,118,0.1); border-radius:6px;">' + escapeHtml(message) + ' ' + escapeHtml(changesText) + '</div>';
          return;
        }

        if (data.type !== 'SELECT' || !Array.isArray(data.data)) {
          output.innerHTML = '<div role="alert" style="color:var(--ruby); font-family:monospace; font-size:0.85rem; padding:0.5rem;">استجابة الخادم غير متوافقة مع عقد SQL Studio.</div>';
          return;
        }

        const rows = data.data;
        const rowCount = Number.isInteger(data.rowCount) && data.rowCount >= 0 ? data.rowCount : rows.length;
        if (!rows.length) {
          output.innerHTML = '<div role="status" style="color:var(--text-sec); font-size:0.85rem;">تم تنفيذ الاستعلام بنجاح. لا توجد نتائج معادة (' + String(rowCount) + ' صفوف).</div>';
          return;
        }

        const cols = Object.keys(rows[0] || {});
        if (!cols.length) {
          output.innerHTML = '<div role="status" style="color:var(--text-sec); font-size:0.85rem;">أعاد الاستعلام ' + String(rowCount) + ' صفوف دون حقول قابلة للعرض.</div>';
          return;
        }

        let tableHtml = '<div style="margin-bottom:0.4rem; font-size:0.8rem; color:var(--cyan);">عدد السجلات المعادة: ' + String(rowCount) + '</div>';
        tableHtml += '<div style="overflow-x:auto;"><table style="width:100%; border-collapse:collapse; font-size:0.75rem; font-family:monospace;"><thead><tr style="background:rgba(255,255,255,0.05);">';
        cols.forEach(col => {
          tableHtml += '<th scope="col" style="padding:0.4rem 0.6rem; border:1px solid var(--border); text-align:right;">' + escapeHtml(col) + '</th>';
        });
        tableHtml += '</tr></thead><tbody>';
        rows.forEach(row => {
          tableHtml += '<tr>';
          cols.forEach(col => {
            const value = row[col];
            tableHtml += '<td style="padding:0.4rem 0.6rem; border:1px solid var(--border); text-align:right;">' + escapeHtml(value === null || value === undefined ? 'NULL' : String(value)) + '</td>';
          });
          tableHtml += '</tr>';
        });
        tableHtml += '</tbody></table></div>';
        output.innerHTML = tableHtml;
      } catch (error) {
        const message = error && typeof error.message === 'string' && error.message
          ? error.message
          : 'حدث خطأ أثناء الاتصال بالخادم';
        output.innerHTML = '<div role="alert" style="color:var(--ruby); font-size:0.85rem;">حدث خطأ: ' + escapeHtml(message) + '</div>';
      }
    }

    async function loadAudit(offset = 0) {
      pagination.audit.offset = offset;
      const q = document.getElementById('auditSearchInput')?.value || '';
      const tbody = document.getElementById('auditTableBody');
      tbody.innerHTML = '<tr><td colspan="6" style="text-align:center;">جاري التحميل...</td></tr>';

      try {
        const res = await fetch(\`/api/dashboard/audit-logs?q=\${encodeURIComponent(q)}&offset=\${offset}&limit=\${pagination.audit.limit}\`);
        const data = await res.json();
        if (!res.ok || data?.success !== true || !Array.isArray(data.logs)) {
          renderDashboardTableError(tbody, 6, data, 'تعذر تحميل سجل الرقابة', 'loadAudit');
          return;
        }
        if (data.logs.length === 0) {
          renderDashboardTableEmpty(tbody, 6, 'لا توجد سجلات ضمن البحث الحالي.');
          renderPaginationControls('auditPagination', data.offset ?? offset, data.limit ?? pagination.audit.limit, data.count ?? 0, data.totalCount ?? 0, 'loadAudit');
          return;
        }

        renderPaginationControls('auditPagination', data.offset || 0, data.limit || pagination.audit.limit, data.count, data.totalCount, 'loadAudit');

        tbody.innerHTML = data.logs.map(l => \`<tr>
          <td><strong style="color:var(--cyan);">\${escapeHtml(l.action)}</strong></td>
          <td>\${escapeHtml(l.actor_id)} (\${escapeHtml(l.actor_role)})</td>
          <td><code>\${escapeHtml(l.target_user_id || '-')}</code></td>
          <td>\${escapeHtml(l.details)}</td>
          <td><code>\${escapeHtml(l.ip_address || '-')}</code></td>
          <td>\${escapeHtml(new Date(l.created_at).toLocaleString('ar-EG'))}</td>
        </tr>\`).join('');
      } catch (e) {
        tbody.innerHTML = '<tr><td colspan="6" style="text-align:center; color:var(--ruby);">فشل تحميل سجل الرقابة</td></tr>';
      }
    }

    // 2-Phase System Purge Modal & Execution (D-01)
    let currentPurgeSecret = ''; // In-memory only; NEVER written to localStorage/sessionStorage

    function openPurgeModal() {
      currentPurgeSecret = '';
      const secretInput = document.getElementById('purgeStage1Secret');
      if (secretInput) secretInput.value = '';
      const errBox = document.getElementById('purgeStage1Error');
      if (errBox) { errBox.style.display = 'none'; errBox.textContent = ''; }
      const stage1 = document.getElementById('purgeStage1Section');
      if (stage1) stage1.style.display = 'block';
      const stage2 = document.getElementById('purgeStage2Section');
      if (stage2) stage2.style.display = 'none';
      const confirmInput = document.getElementById('purgeConfirmYesInput');
      if (confirmInput) confirmInput.value = '';
      const execBtn = document.getElementById('executePurgeFinalBtn');
      if (execBtn) {
        execBtn.disabled = true;
        execBtn.style.opacity = '0.5';
        execBtn.style.cursor = 'not-allowed';
      }
      document.getElementById('purgeModal').style.display = 'flex';
    }

    function closePurgeModal() {
      currentPurgeSecret = '';
      const secretInput = document.getElementById('purgeStage1Secret');
      if (secretInput) secretInput.value = '';
      const confirmInput = document.getElementById('purgeConfirmYesInput');
      if (confirmInput) confirmInput.value = '';
      document.getElementById('purgeModal').style.display = 'none';
    }

    async function submitPurgeStage1() {
      const secretInput = document.getElementById('purgeStage1Secret');
      const errBox = document.getElementById('purgeStage1Error');
      const secret = (secretInput?.value || '').trim();

      if (!secret) {
        if (errBox) {
          errBox.style.display = 'block';
          errBox.textContent = 'الرمز السري الفائق إلزامي للمتابعة إلى المعاينة.';
        } else {
          alert('الرجاء إدخال الرمز السري الفائق');
        }
        return;
      }

      if (errBox) { errBox.style.display = 'none'; errBox.textContent = ''; }
      const submitBtn = document.getElementById('purgeStage1Btn');
      if (submitBtn) { submitBtn.disabled = true; submitBtn.textContent = 'جاري التحقق من السر وفحص الجداول...'; }

      try {
        const res = await fetch('/api/dashboard/system/purge/preview', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ secret })
        });
        const data = await res.json();

        if (submitBtn) { submitBtn.disabled = false; submitBtn.textContent = 'التحقق والمتابعة للمعاينة 🔒'; }

        if (!dashboardMutationSucceeded(res, data)) {
          currentPurgeSecret = '';
          if (errBox) {
            errBox.style.display = 'block';
            errBox.textContent = data.message || 'فشل التحقق من الرمز السري أو جلب المعاينة';
          } else {
            alert(dashboardMutationFailureMessage(res, data, 'فشل التحقق من الرمز السري'));
          }
          return;
        }

        // Secret verified! Store in memory variable only, wipe DOM input immediately
        currentPurgeSecret = secret;
        if (secretInput) secretInput.value = '';

        // Transition from Stage 1 to Stage 2
        document.getElementById('purgeStage1Section').style.display = 'none';
        document.getElementById('purgeStage2Section').style.display = 'block';

        const counts = data.counts || data.preview || {};
        const fullyPurged = Array.isArray(data.fullyPurgedTables) ? data.fullyPurgedTables : [];
        const partiallyPurged = Array.isArray(data.partiallyPurgedTables) ? data.partiallyPurgedTables : [];
        const preserved = Array.isArray(data.preservedTables) ? data.preservedTables : [];

        document.getElementById('purgeTotalRecordsDisplay').textContent = Number(data.totalRecords || 0).toLocaleString();
        document.getElementById('purgeNextGenDisplay').textContent = data.nextGeneration || '-';

        document.getElementById('purgeFullyPurgedGrid').innerHTML = fullyPurged.map(entry => {
          const table = typeof entry === 'string' ? entry : (entry.table || '');
          const count = typeof entry === 'string' ? (counts[table] ?? 0) : (entry.count ?? counts[table] ?? 0);
          return '<div style="display:flex; justify-content:space-between; gap:0.5rem; padding:0.25rem 0.4rem; background:rgba(255,255,255,0.02); border-radius:4px;">' +
            '<span>' + escapeHtml(table) + '</span>' +
            '<strong style="color:var(--ruby);">' + escapeHtml(String(count)) + '</strong>' +
            '</div>';
        }).join('') || '<div style="color:var(--text-muted);">لا توجد جداول للتصفير.</div>';

        document.getElementById('purgePartiallyPurgedBox').innerHTML = partiallyPurged.map(entry => {
          return '<div style="padding:0.35rem 0; border-bottom:1px solid var(--border);">' +
            '<strong>' + escapeHtml(entry.table || '') + '</strong>' +
            '<div>سيتم حذف: ' + escapeHtml(String(entry.purgedCount ?? 0)) + ' — سيبقى: ' + escapeHtml(String(entry.retainedCount ?? 0)) + '</div>' +
            '<div style="color:var(--text-muted);">' + escapeHtml(entry.policy || '') + '</div>' +
            '</div>';
        }).join('') || '<div style="color:var(--text-muted);">لا توجد جداول ذات تصفير جزئي.</div>';

        document.getElementById('purgePreservedBox').innerHTML = preserved.map(entry => {
          return '<div style="padding:0.35rem 0; border-bottom:1px solid var(--border);">' +
            '<strong>' + escapeHtml(entry.table || '') + '</strong>' +
            '<div>' + escapeHtml(entry.action || '') + '</div>' +
            '<div style="color:var(--text-muted);">السجلات الحالية: ' + escapeHtml(String(entry.totalRecords ?? 0)) + '</div>' +
            '</div>';
        }).join('') || '<div style="color:var(--text-muted);">لا توجد جداول محفوظة.</div>';
      } catch (e) {
        if (submitBtn) { submitBtn.disabled = false; submitBtn.textContent = 'التحقق والمتابعة للمعاينة 🔒'; }
        if (errBox) {
          errBox.style.display = 'block';
          errBox.textContent = 'حدث خطأ في الاتصال بالخادم';
        } else {
          alert('حدث خطأ في الاتصال بالخادم');
        }
      }
    }

    function checkPurgeConfirmMatch() {
      const txt = (document.getElementById('purgeConfirmYesInput')?.value || '').trim();
      const btn = document.getElementById('executePurgeFinalBtn');
      if (!btn) return;
      if (txt === 'YES') {
        btn.disabled = false;
        btn.style.opacity = '1';
        btn.style.cursor = 'pointer';
      } else {
        btn.disabled = true;
        btn.style.opacity = '0.5';
        btn.style.cursor = 'not-allowed';
      }
    }

    async function executePurgeFinal() {
      const confirmation = (document.getElementById('purgeConfirmYesInput')?.value || '').trim();
      if (confirmation !== 'YES' || !currentPurgeSecret) {
        alert('يجب كتابة كلمة YES بالحروف الإنجليزية الكبيرة للتأكيد.');
        return;
      }

      if (!confirm('تحذير نهائي وقاطع:\\nسيتم حذف جميع البيانات والملفات المسجلة وإصدار جيل بيانات جديد...\\nهل أنت متأكد تماماً من التنفيذ؟')) {
        return;
      }

      const execBtn = document.getElementById('executePurgeFinalBtn');
      if (execBtn) { execBtn.disabled = true; execBtn.textContent = 'جاري تصفير قاعدة البيانات وتوليد الجيل الجديد...'; }

      const secretToSend = currentPurgeSecret;

      try {
        const res = await fetch('/api/dashboard/system/purge', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({
            secret: secretToSend,
            confirmation: 'YES',
            confirmationText: 'YES'
          })
        });
        const data = await res.json();
        if (dashboardMutationSucceeded(res, data)) {
          if (typeof data.newGeneration !== 'string' || !data.newGeneration.trim() ||
              !Array.isArray(data.tablesPurged) || data.tablesPurged.length === 0) {
            currentPurgeSecret = '';
            if (execBtn) execBtn.textContent = 'تحقق من الحالة بتحديث الصفحة';
            alert('استجابة الخادم لا تحتوي تأكيداً كاملاً لجيل البيانات والجداول. لا تعاود العملية قبل التحقق من الحالة.');
            return;
          }
          currentPurgeSecret = '';
          const purgedCount = data.tablesPurged.length;
          alert(\`تم تصفير البيانات بنجاح!\nالجيل الجديد: \${data.newGeneration}\nتم تفريغ \${purgedCount} جدولاً.\`);
          closePurgeModal();
          window.location.reload();
        } else {
          const confirmationUncertain = !res.ok && res.status >= 500;
          if (confirmationUncertain) {
            currentPurgeSecret = '';
            if (execBtn) execBtn.textContent = 'تحقق من الحالة بتحديث الصفحة';
            alert('لم يصل تأكيد موثوق لنتيجة العملية. قد يكون الخادم أكملها قبل تعذر إرسال الرد؛ لا تعاود التنفيذ قبل تحديث الصفحة والتحقق من الحالة.');
            return;
          }
          alert(dashboardMutationFailureMessage(res, data, 'فشلت العملية'));
          if (execBtn) { execBtn.disabled = false; execBtn.textContent = 'تأكيد العملية النهائية للنظام'; }
        }
      } catch (e) {
        currentPurgeSecret = '';
        if (execBtn) execBtn.textContent = 'تحقق من الحالة بتحديث الصفحة';
        alert('انقطع الاتصال قبل وصول تأكيد موثوق. قد تكون العملية اكتملت؛ لا تعاود التنفيذ قبل تحديث الصفحة والتحقق من جيل البيانات.');
        // Keep the destructive action disabled until the result is explicitly checked.
      }
    }

    async function logout() {
      await fetch('/api/dashboard/logout', { method: 'POST' });
      window.location.href = '/dashboard/login';
    }

    // Auto-load on page start
    loadStats();
  </script>
</body>
</html>`;

  return new Response(html, {
    status: 200,
    headers: {
      'Content-Type': 'text/html; charset=utf-8',
      'Content-Security-Policy': "default-src 'self' 'unsafe-inline'; img-src 'self' data: https:; script-src 'self' 'unsafe-inline';",
      'X-Content-Type-Options': 'nosniff',
      'X-Frame-Options': 'DENY',
    },
  });
}
