import { Env, UserContext } from '../env';
import { generateId } from '../lib/ids';
import { errorResponse, jsonResponse } from '../lib/response';
import { Role, normalizeRole } from '../lib/roles';
import { isLiveActiveUser } from './homeworkAuth';

async function requireAdminActor(
  user: UserContext,
  db: D1Database
): Promise<{ ok: true; actorRole: Role } | { ok: false; response: Response }> {
  const live = await isLiveActiveUser(user.userId, db);
  if (!live.ok) {
    return { ok: false, response: errorResponse('ACCOUNT_DISABLED', 'حسابك غير نشط حالياً.', 403) };
  }
  if (live.role !== Role.ADMIN && live.role !== Role.SYSTEM_OWNER) {
    return {
      ok: false,
      response: errorResponse('FORBIDDEN_ADMIN_ONLY', 'إدارة إسنادات المعلمين متاحة للإدارة فقط.', 403),
    };
  }
  return { ok: true, actorRole: live.role };
}

export async function handleGetAdminTeacherAssignmentsMeta(
  user: UserContext,
  env: Env
): Promise<Response> {
  const guard = await requireAdminActor(user, env.DB);
  if (!guard.ok) return guard.response;

  const [teachersRes, groupsRes, subjectsRes] = await Promise.all([
    env.DB.prepare(
      `SELECT id, full_name, phone_number, role, COALESCE(status, 'ACTIVE') AS status
       FROM users
       WHERE COALESCE(status, 'ACTIVE') = 'ACTIVE'
         AND UPPER(role) IN ('TEACHER', 'VERIFIED_TEACHER')
       ORDER BY full_name COLLATE NOCASE ASC`
    ).all<any>(),
    env.DB.prepare(
      `SELECT id, name, type
       FROM groups
       ORDER BY name COLLATE NOCASE ASC`
    ).all<any>(),
    env.DB.prepare(
      `SELECT id, name_ar, COALESCE(icon, '📚') AS icon, COALESCE(color_hex, '#00E5FF') AS color_hex
       FROM subjects
       ORDER BY name_ar COLLATE NOCASE ASC`
    ).all<any>(),
  ]);

  return jsonResponse({
    success: true,
    teachers: (teachersRes.results || []).map(t => ({
      id: t.id,
      fullName: t.full_name,
      phoneNumber: t.phone_number,
      role: t.role,
    })),
    groups: (groupsRes.results || []).map(g => ({
      id: g.id,
      name: g.name,
      type: g.type,
    })),
    subjects: (subjectsRes.results || []).map(s => ({
      id: s.id,
      nameAr: s.name_ar,
      icon: s.icon,
      colorHex: s.color_hex,
    })),
  });
}

export async function handleListAdminTeacherAssignments(
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const guard = await requireAdminActor(user, env.DB);
  if (!guard.ok) return guard.response;

  const url = new URL(request.url);
  const teacherIdFilter = url.searchParams.get('teacherId')?.trim() || '';
  const groupIdFilter = url.searchParams.get('groupId')?.trim() || '';
  const subjectIdFilter = url.searchParams.get('subjectId')?.trim().toLowerCase() || '';

  let sql = `
    SELECT ta.id, ta.teacher_id, ta.group_id, ta.subject_id, ta.assigned_by, ta.created_at,
           u.full_name AS teacher_name, u.phone_number AS teacher_phone,
           COALESCE(u.status, 'ACTIVE') AS teacher_status, u.role AS teacher_role,
           COALESCE(g.name, ta.group_id) AS group_name,
           COALESCE(s.name_ar, ta.subject_id) AS subject_name,
           COALESCE(s.icon, '📚') AS subject_icon,
           COALESCE(s.color_hex, '#00E5FF') AS color_hex,
           CASE WHEN EXISTS (
             SELECT 1 FROM group_members gm
             WHERE gm.group_id = ta.group_id AND gm.user_id = ta.teacher_id AND gm.status = 'ACTIVE'
           ) THEN 1 ELSE 0 END AS has_active_membership
    FROM teacher_assignments ta
    JOIN users u ON u.id = ta.teacher_id
    LEFT JOIN groups g ON g.id = ta.group_id
    LEFT JOIN subjects s ON LOWER(s.id) = LOWER(ta.subject_id)
    WHERE 1=1
  `;
  const binds: unknown[] = [];
  if (teacherIdFilter) {
    sql += ` AND ta.teacher_id = ?`;
    binds.push(teacherIdFilter);
  }
  if (groupIdFilter) {
    sql += ` AND ta.group_id = ?`;
    binds.push(groupIdFilter);
  }
  if (subjectIdFilter) {
    sql += ` AND LOWER(ta.subject_id) = ?`;
    binds.push(subjectIdFilter);
  }
  sql += ` ORDER BY u.full_name COLLATE NOCASE ASC, g.name COLLATE NOCASE ASC, s.name_ar COLLATE NOCASE ASC`;

  const rows = (await env.DB.prepare(sql).bind(...binds).all<any>()).results || [];
  return jsonResponse({
    success: true,
    assignments: rows.map(r => ({
      id: r.id,
      teacherId: r.teacher_id,
      teacherName: r.teacher_name,
      teacherPhone: r.teacher_phone ?? '',
      teacherStatus: r.teacher_status,
      groupId: r.group_id,
      groupName: r.group_name,
      subjectId: r.subject_id,
      subjectName: r.subject_name,
      subjectIcon: r.subject_icon,
      colorHex: r.color_hex,
      assignedBy: r.assigned_by ?? null,
      createdAt: Number(r.created_at),
      hasActiveMembership: r.has_active_membership === 1,
    })),
  });
}

export async function handleCreateAdminTeacherAssignment(
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const guard = await requireAdminActor(user, env.DB);
  if (!guard.ok) return guard.response;

  let body: {
    teacherId?: string;
    groupId?: string;
    subjectId?: string;
    reason?: string;
  } = {};
  try {
    body = await request.json();
  } catch {
    return errorResponse('INVALID_INPUT', 'صيغة طلب إسناد المعلم غير صالحة.');
  }

  const teacherId = body.teacherId?.trim() || '';
  const groupId = body.groupId?.trim() || '';
  const requestedSubjectId = body.subjectId?.trim() || '';
  const reason = body.reason?.trim() || null;

  if (!teacherId || !groupId || !requestedSubjectId) {
    return errorResponse('INVALID_INPUT', 'يرجى تحديد المعلم والشعبة والمادة.', 422);
  }

  const teacher = await env.DB.prepare(
    `SELECT id, full_name, role, COALESCE(status, 'ACTIVE') AS status
     FROM users WHERE id = ? LIMIT 1`
  ).bind(teacherId).first<{ id: string; full_name: string; role: string; status: string }>();

  if (!teacher) {
    return errorResponse('TEACHER_NOT_FOUND', 'حساب المعلم المحدد غير موجود.', 404);
  }
  if ((teacher.status || 'ACTIVE').toUpperCase() !== 'ACTIVE') {
    return errorResponse('TEACHER_DISABLED', 'لا يمكن إسناد شعب أو مواد لحساب غير نشط.', 422);
  }
  if (normalizeRole(teacher.role) !== Role.TEACHER) {
    return errorResponse('INVALID_TEACHER_ROLE', 'لا يمكن إسناد تدريس لمستخدم لا يحمل رتبة معلم معتمد.', 422);
  }

  const group = await env.DB.prepare(
    `SELECT id, name FROM groups WHERE id = ? LIMIT 1`
  ).bind(groupId).first<{ id: string; name: string }>();
  if (!group) {
    return errorResponse('GROUP_NOT_FOUND', 'الشعبة المحددة غير موجودة.', 404);
  }

  const subject = await env.DB.prepare(
    `SELECT id, name_ar FROM subjects WHERE id = ? OR LOWER(id) = LOWER(?) LIMIT 1`
  ).bind(requestedSubjectId, requestedSubjectId).first<{ id: string; name_ar: string }>();
  if (!subject) {
    return errorResponse('SUBJECT_NOT_FOUND', 'المادة الدراسية المحددة غير موجودة في دليل المواد.', 422);
  }

  const duplicate = await env.DB.prepare(
    `SELECT id FROM teacher_assignments
     WHERE teacher_id = ? AND group_id = ? AND LOWER(subject_id) = LOWER(?)
     LIMIT 1`
  ).bind(teacherId, groupId, subject.id).first<{ id: string }>();
  if (duplicate) {
    return errorResponse('DUPLICATE_TEACHER_ASSIGNMENT', 'هذا المعلم مسند بالفعل لهذه المادة في هذه الشعبة.', 409);
  }

  const now = Date.now();
  const assignmentId = generateId('ta');
  const stmts: D1PreparedStatement[] = [
    env.DB.prepare(
      `INSERT INTO teacher_assignments (id, teacher_id, group_id, subject_id, assigned_by, created_at, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, ?)`
    ).bind(assignmentId, teacherId, groupId, subject.id, user.userId, now, now),
    env.DB.prepare(
      `INSERT INTO group_members (group_id, user_id, role, status, joined_at)
       VALUES (?, ?, 'VERIFIED_TEACHER', 'ACTIVE', ?)
       ON CONFLICT(group_id, user_id) DO UPDATE SET
         status = 'ACTIVE',
         role = CASE WHEN UPPER(group_members.role) IN ('ADMIN', 'ADMINISTRATOR') THEN group_members.role ELSE 'VERIFIED_TEACHER' END`
    ).bind(groupId, teacherId, now),
    env.DB.prepare(
      `INSERT INTO teacher_assignment_audit_log (
         id, assignment_id, action, teacher_id, group_id, subject_id,
         actor_id, actor_role, reason, details_json, created_at
       ) VALUES (?, ?, 'ASSIGN_TEACHER_SUBJECT', ?, ?, ?, ?, ?, ?, ?, ?)`
    ).bind(
      generateId('taa'),
      assignmentId,
      teacherId,
      groupId,
      subject.id,
      user.userId,
      guard.actorRole,
      reason,
      JSON.stringify({ teacherName: teacher.full_name, groupName: group.name, subjectName: subject.name_ar }),
      now
    ),
  ];

  if (typeof env.DB.batch === 'function') {
    await env.DB.batch(stmts);
  } else {
    for (const s of stmts) await s.run();
  }

  try {
    await env.DB.prepare(
      `INSERT INTO role_audit_log (id, action, actor_id, actor_role, target_user_id, details, created_at)
       VALUES (?, 'ASSIGN_TEACHER_SUBJECT', ?, ?, ?, ?, ?)`
    ).bind(
      generateId('audit'),
      user.userId,
      guard.actorRole,
      teacherId,
      JSON.stringify({ assignmentId, groupId, subjectId: subject.id, reason }),
      now
    ).run();
  } catch {}

  return jsonResponse({
    success: true,
    assignment: {
      id: assignmentId,
      teacherId,
      teacherName: teacher.full_name,
      groupId,
      groupName: group.name,
      subjectId: subject.id,
      subjectName: subject.name_ar,
      createdAt: now,
    },
    message: `تم إسناد ${subject.name_ar} (${group.name}) للمعلم ${teacher.full_name} بنجاح.`,
  }, 201);
}

export async function handleDeleteAdminTeacherAssignment(
  assignmentId: string,
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  const guard = await requireAdminActor(user, env.DB);
  if (!guard.ok) return guard.response;

  const existing = await env.DB.prepare(
    `SELECT id, teacher_id, group_id, subject_id FROM teacher_assignments WHERE id = ? LIMIT 1`
  ).bind(assignmentId).first<{ id: string; teacher_id: string; group_id: string; subject_id: string }>();

  if (!existing) {
    return errorResponse('ASSIGNMENT_NOT_FOUND', 'سجل الإسناد المطلوب غير موجود.', 404);
  }

  let reason: string | null = null;
  try {
    const body = (await request.json()) as { reason?: string };
    if (body?.reason) reason = String(body.reason).trim() || null;
  } catch {}

  const now = Date.now();
  const stmts: D1PreparedStatement[] = [
    env.DB.prepare(`DELETE FROM teacher_assignments WHERE id = ?`).bind(assignmentId),
    env.DB.prepare(
      `INSERT INTO teacher_assignment_audit_log (
         id, assignment_id, action, teacher_id, group_id, subject_id,
         actor_id, actor_role, reason, details_json, created_at
       ) VALUES (?, ?, 'REVOKE_TEACHER_SUBJECT', ?, ?, ?, ?, ?, ?, ?, ?)`
    ).bind(
      generateId('taa'),
      assignmentId,
      existing.teacher_id,
      existing.group_id,
      existing.subject_id,
      user.userId,
      guard.actorRole,
      reason,
      JSON.stringify({ revokedAt: now }),
      now
    ),
  ];

  if (typeof env.DB.batch === 'function') {
    await env.DB.batch(stmts);
  } else {
    for (const s of stmts) await s.run();
  }

  let removedGroupMembership = false;
  try {
    const remainingRow = await env.DB.prepare(
      `SELECT COUNT(*) AS cnt FROM teacher_assignments WHERE teacher_id = ? AND group_id = ?`
    ).bind(existing.teacher_id, existing.group_id).first<{ cnt: number }>();

    if (Number(remainingRow?.cnt ?? 0) === 0) {
      const removed = await env.DB.prepare(
        `DELETE FROM group_members
         WHERE group_id = ? AND user_id = ? AND UPPER(role) IN ('VERIFIED_TEACHER', 'TEACHER')`
      ).bind(existing.group_id, existing.teacher_id).run();
      removedGroupMembership = Number(removed.meta?.changes ?? 0) > 0;
    }
  } catch {}

  try {
    await env.DB.prepare(
      `INSERT INTO role_audit_log (id, action, actor_id, actor_role, target_user_id, details, created_at)
       VALUES (?, 'REVOKE_TEACHER_SUBJECT', ?, ?, ?, ?, ?)`
    ).bind(
      generateId('audit'),
      user.userId,
      guard.actorRole,
      existing.teacher_id,
      JSON.stringify({ assignmentId, groupId: existing.group_id, subjectId: existing.subject_id, removedGroupMembership, reason }),
      now
    ).run();
  } catch {}

  return jsonResponse({
    success: true,
    revokedAssignmentId: assignmentId,
    removedGroupMembership,
    message: 'تم إلغاء إسناد المعلم وسحب صلاحية هذه المادة/الشعبة فوراً.',
  });
}

export async function handleGetTeacherAssignmentsAuditReport(
  user: UserContext,
  env: Env
): Promise<Response> {
  const guard = await requireAdminActor(user, env.DB);
  if (!guard.ok) return guard.response;

  const [unassignedTeachers, missingMemberships, uncoveredScheduleSubjects, recentAuditLogs] = await Promise.all([
    env.DB.prepare(
      `SELECT u.id, u.full_name, u.phone_number
       FROM users u
       WHERE COALESCE(u.status, 'ACTIVE') = 'ACTIVE'
         AND UPPER(u.role) IN ('TEACHER', 'VERIFIED_TEACHER')
         AND NOT EXISTS (SELECT 1 FROM teacher_assignments ta WHERE ta.teacher_id = u.id)
       ORDER BY u.full_name COLLATE NOCASE ASC`
    ).all<any>(),
    env.DB.prepare(
      `SELECT ta.id AS assignment_id, ta.teacher_id, u.full_name AS teacher_name,
              ta.group_id, COALESCE(g.name, ta.group_id) AS group_name,
              ta.subject_id, COALESCE(s.name_ar, ta.subject_id) AS subject_name
       FROM teacher_assignments ta
       JOIN users u ON u.id = ta.teacher_id
       LEFT JOIN groups g ON g.id = ta.group_id
       LEFT JOIN subjects s ON LOWER(s.id) = LOWER(ta.subject_id)
       WHERE NOT EXISTS (
         SELECT 1 FROM group_members gm
         WHERE gm.group_id = ta.group_id AND gm.user_id = ta.teacher_id AND gm.status = 'ACTIVE'
       )`
    ).all<any>(),
    env.DB.prepare(
      `SELECT DISTINCT sv.group_id, COALESCE(g.name, sv.group_id) AS group_name,
              ss.subject_id, COALESCE(s.name_ar, ss.subject_id) AS subject_name
       FROM schedule_slots ss
       JOIN schedule_versions sv ON sv.id = ss.version_id AND sv.is_active = 1
       LEFT JOIN groups g ON g.id = sv.group_id
       LEFT JOIN subjects s ON LOWER(s.id) = LOWER(ss.subject_id)
       WHERE NOT EXISTS (
         SELECT 1 FROM teacher_assignments ta
         JOIN users u ON u.id = ta.teacher_id AND COALESCE(u.status, 'ACTIVE') = 'ACTIVE'
         WHERE ta.group_id = sv.group_id AND LOWER(ta.subject_id) = LOWER(ss.subject_id)
       )
       ORDER BY group_name COLLATE NOCASE ASC, subject_name COLLATE NOCASE ASC`
    ).all<any>(),
    env.DB.prepare(
      `SELECT l.id, l.assignment_id, l.action, l.teacher_id,
              COALESCE(tu.full_name, l.teacher_id) AS teacher_name,
              l.group_id, l.subject_id, l.actor_id,
              COALESCE(au.full_name, l.actor_id) AS actor_name,
              l.actor_role, l.reason, l.created_at
       FROM teacher_assignment_audit_log l
       LEFT JOIN users tu ON tu.id = l.teacher_id
       LEFT JOIN users au ON au.id = l.actor_id
       ORDER BY l.created_at DESC
       LIMIT 30`
    ).all<any>().catch(() => ({ results: [] })),
  ]);

  return jsonResponse({
    success: true,
    auditReport: {
      unassignedTeachers: (unassignedTeachers.results || []).map(r => ({
        teacherId: r.id,
        fullName: r.full_name,
        phoneNumber: r.phone_number,
      })),
      assignmentsMissingMembership: (missingMemberships.results || []).map(r => ({
        assignmentId: r.assignment_id,
        teacherId: r.teacher_id,
        teacherName: r.teacher_name,
        groupId: r.group_id,
        groupName: r.group_name,
        subjectId: r.subject_id,
        subjectName: r.subject_name,
      })),
      uncoveredSubjectsInActiveSchedules: (uncoveredScheduleSubjects.results || []).map(r => ({
        groupId: r.group_id,
        groupName: r.group_name,
        subjectId: r.subject_id,
        subjectName: r.subject_name,
      })),
      recentAuditLogs: (recentAuditLogs.results || []).map(r => ({
        id: r.id,
        assignmentId: r.assignment_id,
        action: r.action,
        teacherId: r.teacher_id,
        teacherName: r.teacher_name,
        groupId: r.group_id,
        subjectId: r.subject_id,
        actorId: r.actor_id,
        actorName: r.actor_name,
        actorRole: r.actor_role,
        reason: r.reason ?? null,
        createdAt: Number(r.created_at),
      })),
    },
  });
}
