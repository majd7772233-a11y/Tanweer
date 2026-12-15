import { Env, UserContext } from '../env';
import { validateArabicFullName } from '../lib/validation';
import { errorResponse, jsonResponse } from '../lib/response';
import { Role, normalizeRole, sanitizePublicRole } from '../lib/roles';

export async function handleGetProfile(user: UserContext, env: Env): Promise<Response> {
  const contributions = await env.DB.prepare(
    `SELECT 
       (SELECT COUNT(*) FROM contents WHERE created_by = ?) as lessons_count,
       (SELECT COUNT(*) FROM homeworks WHERE created_by = ?) as homeworks_count,
       (SELECT COUNT(*) FROM issues WHERE created_by = ?) as issues_count,
       (SELECT COUNT(*) FROM content_media cm JOIN contents c ON cm.content_id = c.id WHERE c.created_by = ?) as photos_count`
  ).bind(user.userId, user.userId, user.userId, user.userId).first<{
    lessons_count: number;
    homeworks_count: number;
    issues_count: number;
    photos_count: number;
  }>();

  const gradeNameMap: Record<number, string> = {
    7: 'الصف السابع',
    8: 'الصف الثامن',
    9: 'الصف التاسع',
    10: 'الأول الثانوي',
    11: 'الثاني الثانوي',
    12: 'الثالث الثانوي',
  };

  let notifyHomework = true;
  let notifyExams = true;
  let notifySchedule = true;
  try {
    const prefRow = await env.DB.prepare(
      `SELECT COALESCE(notify_homework, 1) AS notify_homework,
              COALESCE(notify_exams, 1) AS notify_exams,
              COALESCE(notify_schedule, 1) AS notify_schedule
       FROM users WHERE id = ? LIMIT 1`
    ).bind(user.userId).first<{
      notify_homework?: number;
      notify_exams?: number;
      notify_schedule?: number;
    }>();
    if (prefRow) {
      notifyHomework = Number(prefRow.notify_homework ?? 1) === 1;
      notifyExams = Number(prefRow.notify_exams ?? 1) === 1;
      notifySchedule = Number(prefRow.notify_schedule ?? 1) === 1;
    }
  } catch {
    // Allow legacy schema queries without preference columns during rolling migration
  }

  return jsonResponse({
    success: true,
    user: {
      id: user.userId,
      fullName: user.fullName,
      phoneNumber: user.phoneNumber,
      gradeId: normalizeRole(user.role) === Role.ADMIN ? null : user.gradeId,
      gradeName: normalizeRole(user.role) === Role.ADMIN ? 'الإدارة المدرسية' : (gradeNameMap[user.gradeId] || `الصف ${user.gradeId}`),
      sectionId: normalizeRole(user.role) === Role.ADMIN ? null : user.sectionId,
      role: sanitizePublicRole(user.role),
      defaultGroupId: normalizeRole(user.role) === Role.ADMIN ? '' : `class_${user.gradeId}_${user.sectionId}`,
      stats: {
        lessonsCount: contributions?.lessons_count || 0,
        homeworksCount: contributions?.homeworks_count || 0,
        issuesCount: contributions?.issues_count || 0,
        photosCount: contributions?.photos_count || 0,
      },
      notificationPreferences: {
        notifyHomework,
        notifyExams,
        notifySchedule,
      },
    },

  });
}

export async function handleUpdateProfile(user: UserContext, request: Request, env: Env): Promise<Response> {
  let body: { fullName?: unknown; gradeId?: unknown; sectionId?: unknown; [key: string]: unknown };
  try {
    body = await request.json() as typeof body;
  } catch {
    return errorResponse('INVALID_REQUEST_BODY', 'محتوى الطلب غير صالح أو غير مكتمل.');
  }

  // Academic scope is never mutable through the legacy self-profile endpoint.
  // Student/Moderator name changes must use the review workflow; Teacher/Admin name edits remain direct.
  if (body.gradeId != null || body.sectionId != null) {
    return errorResponse(
      'PROFILE_CHANGE_REQUEST_REQUIRED',
      'تغيير الصف أو الشعبة يتطلب إرسال طلب تعديل بيانات للمراجعة والاعتماد.',
      403
    );
  }

  const role = normalizeRole(user.role);
  if (body.fullName !== undefined && body.fullName !== null &&
      role !== Role.TEACHER && role !== Role.ADMIN) {
    return errorResponse(
      'PROFILE_CHANGE_REQUEST_REQUIRED',
      'تعديل الاسم لهذا الحساب يتطلب تقديم طلب ومراجعته قبل الاعتماد.',
      403
    );
  }

  const newFullName = typeof body.fullName === 'string'
    ? body.fullName.trim().replace(/\s+/g, ' ')
    : user.fullName;

  if (body.fullName !== undefined && body.fullName !== null) {
    const validation = validateArabicFullName(newFullName);
    if (!validation.isValid) {
      return errorResponse('INVALID_NAME', validation.error || 'الاسم الثلاثي غير صالح.', 422);
    }
  }

  const now = Date.now();
  try {
    const result = await env.DB.prepare(
      'UPDATE users SET full_name = ?, updated_at = ? WHERE id = ?'
    ).bind(newFullName, now, user.userId).run();
    if (result.meta?.changes !== 1) {
      return errorResponse('PROFILE_UPDATE_NOT_CONFIRMED', 'لم يتم تأكيد حفظ بيانات الملف الشخصي.', 409);
    }
  } catch (error) {
    console.error('Failed to update personal profile:', error);
    return errorResponse('PROFILE_UPDATE_FAILED', 'تعذر تحديث بيانات الملف الشخصي حالياً.', 503);
  }

  const gradeNameMap: Record<number, string> = {
    7: 'الصف السابع',
    8: 'الصف الثامن',
    9: 'الصف التاسع',
    10: 'الأول الثانوي',
    11: 'الثاني الثانوي',
    12: 'الثالث الثانوي'
  };

  return jsonResponse({
    success: true,
    message: 'تم تحديث الاسم بنجاح.',
    user: {
      id: user.userId,
      fullName: newFullName,
      phoneNumber: user.phoneNumber,
      gradeId: role === Role.ADMIN ? null : user.gradeId,
      gradeName: role === Role.ADMIN ? 'الإدارة المدرسية' : (gradeNameMap[user.gradeId] || 'الصف ' + user.gradeId),
      sectionId: role === Role.ADMIN ? null : user.sectionId,
      role: sanitizePublicRole(user.role),
      defaultGroupId: role === Role.ADMIN ? '' : 'class_' + user.gradeId + '_' + user.sectionId,
    },
  });
}
/**
 * Resolve the highest active school role for one account, across its global role and
 * all active group memberships. This mirrors the ranking used by the admin directory.
 */
async function getEffectiveSchoolRoleRank(targetUserId: string, env: Env): Promise<number | null> {
  const result = await env.DB.prepare(
    `SELECT MAX(CASE
        WHEN UPPER(u.role) IN ('ADMIN', 'ADMINISTRATOR') THEN 4
        WHEN UPPER(u.role) IN ('TEACHER', 'VERIFIED_TEACHER') THEN 3
        WHEN UPPER(u.role) = 'MODERATOR' THEN 2
        WHEN UPPER(gm.role) IN ('ADMIN', 'ADMINISTRATOR') THEN 4
        WHEN UPPER(gm.role) IN ('TEACHER', 'VERIFIED_TEACHER') THEN 3
        WHEN UPPER(gm.role) = 'MODERATOR' THEN 2
        ELSE 1
      END) AS role_rank
     FROM users u
     LEFT JOIN group_members gm ON gm.user_id = u.id AND gm.status = 'ACTIVE'
     WHERE u.id = ?
     GROUP BY u.id`
  ).bind(targetUserId).first<{ role_rank: number }>();
  return result ? Number(result.role_rank) : null;
}
/**
 * School admins may freeze or reactivate student accounts. Staff, admins, and the
 * concealed system owner are deliberately outside this lower-privilege operation.
 */
export async function handleUpdateSchoolStudentStatus(
  targetUserId: string,
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  if (normalizeRole(user.role) !== Role.ADMIN) {
    return errorResponse('FORBIDDEN', 'تغيير حالة الحسابات متاح لمدير المدرسة فقط', 403);
  }
  if (!targetUserId || targetUserId === user.userId) {
    return errorResponse('INVALID_ACTION', 'لا يمكنك تغيير حالة حسابك من هذه اللوحة', 400);
  }

  let requestedStatus = '';
  try {
    const body = await request.json() as { status?: unknown };
    requestedStatus = typeof body.status === 'string' ? body.status.trim().toUpperCase() : '';
  } catch {
    return errorResponse('INVALID_INPUT', 'صيغة طلب تغيير الحالة غير صالحة', 400);
  }
  if (requestedStatus !== 'ACTIVE' && requestedStatus !== 'DISABLED') {
    return errorResponse('INVALID_STATUS', 'الحالات المسموحة هي ACTIVE أو DISABLED فقط', 400);
  }

  const target = await env.DB.prepare(
    "SELECT id, role, COALESCE(status, 'ACTIVE') AS status FROM users WHERE id = ?"
  ).bind(targetUserId).first<{ id: string; role: string; status: string }>();
  if (!target) return errorResponse('USER_NOT_FOUND', 'الطالب غير موجود', 404);
  const effectiveRoleRank = await getEffectiveSchoolRoleRank(targetUserId, env);
  if (effectiveRoleRank !== 1) {
    return errorResponse('ROLE_PROTECTED', 'لا يمكن إيقاف حساب يملك رتبة معلم أو مشرف أو مدير في أي مجموعة', 403);
  }

  if (target.status.toUpperCase() === requestedStatus) {
    return jsonResponse({ success: true, status: requestedStatus, message: 'الحساب بالفعل على الحالة المطلوبة' });
  }

  const update = await env.DB.prepare(
    `UPDATE users SET status = ?, updated_at = ?
     WHERE id = ?
       AND UPPER(role) NOT IN ('ADMIN', 'ADMINISTRATOR', 'SYSTEM_OWNER', 'OWNER', 'TEACHER', 'VERIFIED_TEACHER', 'MODERATOR')
       AND NOT EXISTS (
         SELECT 1 FROM group_members gm
         WHERE gm.user_id = users.id AND gm.status = 'ACTIVE'
           AND UPPER(gm.role) IN ('ADMIN', 'ADMINISTRATOR', 'TEACHER', 'VERIFIED_TEACHER', 'MODERATOR')
       )`
  ).bind(requestedStatus, Date.now(), targetUserId).run();
  if (update.meta?.changes !== 1) {
    return errorResponse('USER_STATE_CHANGED', 'تغيرت حالة الحساب قبل إتمام العملية. حدّث لوحة الإدارة وحاول مجدداً.', 409);
  }

  if (requestedStatus === 'DISABLED') {
    // Existing bearer tokens are backed by server sessions; revoke them immediately.
    await env.DB.prepare('DELETE FROM sessions WHERE user_id = ?').bind(targetUserId).run();
  }

  return jsonResponse({
    success: true,
    status: requestedStatus,
    message: requestedStatus === 'DISABLED'
      ? 'تم إيقاف حساب الطالب وإنهاء جلساته. لن يستطيع الدخول حتى إعادة تفعيله.'
      : 'تم تفعيل حساب الطالب. سيحتاج إلى تسجيل الدخول من جديد.',
  });
}

/**
 * Removes a student from the class that matches their current grade and section.
 * Their account, contributions, messages, and academic history are not deleted.
 */
export async function handleRemoveSchoolStudentFromClass(
  targetUserId: string,
  user: UserContext,
  env: Env
): Promise<Response> {
  if (normalizeRole(user.role) !== Role.ADMIN) {
    return errorResponse('FORBIDDEN', 'فصل الطلاب من الشعب متاح لمدير المدرسة فقط', 403);
  }
  if (!targetUserId || targetUserId === user.userId) {
    return errorResponse('INVALID_ACTION', 'لا يمكنك فصل حسابك من هذه اللوحة', 400);
  }

  const target = await env.DB.prepare(
    'SELECT id, role, grade_id, section_id FROM users WHERE id = ?'
  ).bind(targetUserId).first<{ id: string; role: string; grade_id: number; section_id: string }>();
  if (!target) return errorResponse('USER_NOT_FOUND', 'الطالب غير موجود', 404);
  const effectiveRoleRank = await getEffectiveSchoolRoleRank(targetUserId, env);
  if (effectiveRoleRank !== 1) {
    return errorResponse('ROLE_PROTECTED', 'لا يمكن فصل حساب يملك رتبة معلم أو مشرف أو مدير في أي مجموعة', 403);
  }

  const groupId = `class_${target.grade_id}_${target.section_id}`;
  const removal = await env.DB.prepare(
    "DELETE FROM group_members WHERE group_id = ? AND user_id = ? AND status = 'ACTIVE' AND UPPER(role) IN ('STUDENT', 'MEMBER')"
  ).bind(groupId, targetUserId).run();
  if (removal.meta?.changes !== 1) {
    return errorResponse('CLASS_MEMBERSHIP_NOT_FOUND', 'لم نعثر على عضوية نشطة لهذا الطالب في شعبته الحالية', 404);
  }

  return jsonResponse({
    success: true,
    groupId,
    message: 'تم فصل الطالب من شعبته. بقي حسابه وسجله الأكاديمي ومساهماته محفوظة.',
  });
}

export async function handleUpdateMyLanguage(
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  let body: { language?: unknown } = {};
  try {
    body = await request.json() as typeof body;
  } catch {
    return errorResponse('INVALID_INPUT', 'صيغة طلب تحديث اللغة غير صالحة.');
  }

  const rawLang = typeof body.language === 'string' ? body.language.trim().toLowerCase() : '';
  if (rawLang !== 'ar' && rawLang !== 'en') {
    return errorResponse('INVALID_LANGUAGE', 'اللغة المدعومة هي ar أو en فقط.', 422);
  }

  const now = Date.now();
  await env.DB.prepare(
    `UPDATE users SET preferred_language = ?, updated_at = ? WHERE id = ?`
  ).bind(rawLang, now, user.userId).run();

  if (user.deviceId) {
    await env.DB.prepare(
      `UPDATE devices SET language = ?, last_seen = ? WHERE user_id = ? AND device_id = ?`
    ).bind(rawLang, now, user.userId, user.deviceId).run();
  }

  return jsonResponse({
    success: true,
    language: rawLang,
    message: rawLang === 'en' ? 'Language preference saved.' : 'تم حفظ تفضيل اللغة بنجاح.',
  });
}

export async function handleGetNotificationPreferences(
  user: UserContext,
  env: Env
): Promise<Response> {
  const row = await env.DB.prepare(
    `SELECT COALESCE(notify_homework, 1) AS notify_homework,
            COALESCE(notify_exams, 1) AS notify_exams,
            COALESCE(notify_schedule, 1) AS notify_schedule
     FROM users WHERE id = ? LIMIT 1`
  ).bind(user.userId).first<{
    notify_homework: number;
    notify_exams: number;
    notify_schedule: number;
  }>();

  if (!row) {
    return errorResponse('USER_NOT_FOUND', 'تعذر العثور على المستخدم.', 404);
  }

  return jsonResponse({
    success: true,
    preferences: {
      notifyHomework: Number(row.notify_homework ?? 1) === 1,
      notifyExams: Number(row.notify_exams ?? 1) === 1,
      notifySchedule: Number(row.notify_schedule ?? 1) === 1,
    },
  });
}

export async function handleUpdateNotificationPreferences(
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  let body: { notifyHomework?: unknown; notifyExams?: unknown; notifySchedule?: unknown } = {};
  try {
    body = await request.json() as typeof body;
  } catch {
    return errorResponse('INVALID_INPUT', 'صيغة طلب تحديث تفضيلات الإشعارات غير صالحة.', 400);
  }

  const hasHomework = typeof body.notifyHomework === 'boolean';
  const hasExams = typeof body.notifyExams === 'boolean';
  const hasSchedule = typeof body.notifySchedule === 'boolean';
  if (!hasHomework && !hasExams && !hasSchedule) {
    return errorResponse('INVALID_PREFERENCES', 'يجب تحديد خيار واحد على الأقل لتفضيلات الإشعارات.', 422);
  }

  const current = await env.DB.prepare(
    `SELECT COALESCE(notify_homework, 1) AS notify_homework,
            COALESCE(notify_exams, 1) AS notify_exams,
            COALESCE(notify_schedule, 1) AS notify_schedule
     FROM users WHERE id = ? LIMIT 1`
  ).bind(user.userId).first<{
    notify_homework: number;
    notify_exams: number;
    notify_schedule: number;
  }>();

  if (!current) {
    return errorResponse('USER_NOT_FOUND', 'تعذر العثور على المستخدم.', 404);
  }

  const notifyHomework = hasHomework ? Boolean(body.notifyHomework) : Number(current.notify_homework ?? 1) === 1;
  const notifyExams = hasExams ? Boolean(body.notifyExams) : Number(current.notify_exams ?? 1) === 1;
  const notifySchedule = hasSchedule ? Boolean(body.notifySchedule) : Number(current.notify_schedule ?? 1) === 1;
  const now = Date.now();

  const res = await env.DB.prepare(
    `UPDATE users
     SET notify_homework = ?, notify_exams = ?, notify_schedule = ?, updated_at = ?
     WHERE id = ?`
  ).bind(
    notifyHomework ? 1 : 0,
    notifyExams ? 1 : 0,
    notifySchedule ? 1 : 0,
    now,
    user.userId
  ).run();

  if (res.meta && typeof res.meta.changes === 'number' && res.meta.changes !== 1) {
    return errorResponse('PREFERENCES_UPDATE_FAILED', 'لم يؤكد الخادم حفظ تفضيلات الإشعارات.', 503);
  }

  return jsonResponse({
    success: true,
    preferences: {
      notifyHomework,
      notifyExams,
      notifySchedule,
    },
    message: 'تم حفظ تفضيلات الإشعارات على الخادم بنجاح.',
  });
}
