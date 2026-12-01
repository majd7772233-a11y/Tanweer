import { Env, UserContext } from '../env';
import { generateId } from '../lib/ids';
import { Role, normalizeRole } from '../lib/roles';
import { errorResponse, jsonResponse } from '../lib/response';

export const ATTENDANCE_TIME_ZONE = 'Asia/Aden';
const MAX_ROSTER_DAYS = 31;

type AttendanceSettingRow = {
  group_id: string; is_enabled: number; timezone: string; updated_at: number;
};
type AttendanceSettingEventRow = { is_enabled: number; changed_at: number };
type AttendanceGroupRow = {
  group_id: string; group_name: string; grade_id: number; section_id: string;
  is_enabled: number; timezone: string; assigned_subject_count?: number;
};
type AttendanceRecordRow = {
  id: string; group_id: string; student_id: string; attendance_date: string;
  status: 'PRESENT' | 'ABSENT' | 'EXCUSED'; checked_in_at: number | null;
  source: 'STUDENT_CHECK_IN' | 'TEACHER_CORRECTION'; updated_by: string | null; updated_at: number;
};
type RosterStudentRow = { id: string; full_name: string; role: string };
export type AttendanceStatus = 'PRESENT' | 'ABSENT' | 'EXCUSED' | 'NOT_RECORDED' | 'NOT_ENABLED';

function isStudentRole(role: string): boolean {
  const normalized = normalizeRole(role);
  return normalized === Role.STUDENT || normalized === Role.MODERATOR;
}
function isManagerRole(role: string): boolean {
  return normalizeRole(role) === Role.ADMIN;
}
function dateParts(timestamp: number, timeZone: string): { year: number; month: number; day: number } {
  const parts = new Intl.DateTimeFormat('en-GB', {
    timeZone, year: 'numeric', month: '2-digit', day: '2-digit',
  }).formatToParts(new Date(timestamp));
  const values = Object.fromEntries(parts.map(part => [part.type, part.value]));
  return { year: Number(values.year), month: Number(values.month), day: Number(values.day) };
}
export function getAttendanceDateKey(timestamp: number, timeZone: string = ATTENDANCE_TIME_ZONE): string {
  const parts = dateParts(timestamp, timeZone);
  return [
    String(parts.year).padStart(4, '0'),
    String(parts.month).padStart(2, '0'),
    String(parts.day).padStart(2, '0'),
  ].join('-');
}
export function isValidAttendanceDate(value: string): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const [year, month, day] = value.split('-').map(Number);
  const date = new Date(Date.UTC(year, month - 1, day));
  return date.getUTCFullYear() === year && date.getUTCMonth() === month - 1 && date.getUTCDate() === day;
}
export function addAttendanceDays(dateKey: string, days: number): string {
  if (!isValidAttendanceDate(dateKey)) throw new Error('INVALID_ATTENDANCE_DATE');
  const [year, month, day] = dateKey.split('-').map(Number);
  const date = new Date(Date.UTC(year, month - 1, day + days));
  return [
    String(date.getUTCFullYear()).padStart(4, '0'),
    String(date.getUTCMonth() + 1).padStart(2, '0'),
    String(date.getUTCDate()).padStart(2, '0'),
  ].join('-');
}
/** Resolves local midnight without assuming a fixed UTC offset. */
export function getAttendanceLocalMidnightEpoch(dateKey: string, timeZone: string = ATTENDANCE_TIME_ZONE): number {
  if (!isValidAttendanceDate(dateKey)) throw new Error('INVALID_ATTENDANCE_DATE');
  const [year, month, day] = dateKey.split('-').map(Number);
  const targetAsUtc = Date.UTC(year, month - 1, day);
  let candidate = targetAsUtc;
  const formatter = new Intl.DateTimeFormat('en-GB', {
    timeZone, year: 'numeric', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23',
  });
  for (let attempt = 0; attempt < 4; attempt++) {
    const parts = Object.fromEntries(formatter.formatToParts(new Date(candidate)).map(part => [part.type, part.value]));
    const representedAsUtc = Date.UTC(
      Number(parts.year), Number(parts.month) - 1, Number(parts.day),
      Number(parts.hour), Number(parts.minute), Number(parts.second)
    );
    const delta = targetAsUtc - representedAsUtc;
    candidate += delta;
    if (delta === 0) return candidate;
  }
  return candidate;
}
export function getAttendanceDayWindow(dateKey: string, timeZone: string = ATTENDANCE_TIME_ZONE): { opensAt: number; closesAt: number } {
  return {
    opensAt: getAttendanceLocalMidnightEpoch(dateKey, timeZone),
    closesAt: getAttendanceLocalMidnightEpoch(addAttendanceDays(dateKey, 1), timeZone),
  };
}
function isEnabledAt(timestamp: number, events: AttendanceSettingEventRow[]): boolean {
  let enabled = false;
  for (const event of events) {
    if (event.changed_at > timestamp) break;
    enabled = Number(event.is_enabled) === 1;
  }
  return enabled;
}
function projectedStatus(
  record: AttendanceRecordRow | undefined, dateKey: string, currentDate: string,
  timeZone: string, currentEnabled: boolean, events: AttendanceSettingEventRow[]
): AttendanceStatus {
  if (record) return record.status;
  if (dateKey === currentDate) return currentEnabled ? 'NOT_RECORDED' : 'NOT_ENABLED';
  if (dateKey > currentDate) return 'NOT_RECORDED';
  const cutoff = getAttendanceDayWindow(dateKey, timeZone).closesAt;
  return isEnabledAt(cutoff - 1, events) ? 'ABSENT' : 'NOT_ENABLED';
}
function getDateRange(fromDate: string, toDate: string): string[] {
  if (!isValidAttendanceDate(fromDate) || !isValidAttendanceDate(toDate) || fromDate > toDate) {
    throw new Error('INVALID_ATTENDANCE_DATE_RANGE');
  }
  const dates: string[] = [];
  let cursor = fromDate;
  while (cursor <= toDate && dates.length <= MAX_ROSTER_DAYS) {
    dates.push(cursor);
    cursor = addAttendanceDays(cursor, 1);
  }
  if (dates.length > MAX_ROSTER_DAYS) throw new Error('ATTENDANCE_RANGE_TOO_LARGE');
  return dates;
}

async function resolveStudentClassGroup(user: UserContext, env: Env): Promise<AttendanceGroupRow | null> {
  const rows = await env.DB.prepare(
    'SELECT g.id AS group_id, g.name AS group_name, gs.grade_id, gs.section_id, ' +
    'COALESCE(s.is_enabled, 0) AS is_enabled, COALESCE(s.timezone, \'Asia/Aden\') AS timezone ' +
    'FROM groups g JOIN group_sections gs ON gs.group_id = g.id ' +
    'LEFT JOIN attendance_settings s ON s.group_id = g.id ' +
    'WHERE UPPER(g.type) = \'CLASS\' AND g.academic_year_id = (' +
    'SELECT id FROM academic_years WHERE is_active = 1 ORDER BY start_date DESC LIMIT 1) ' +
    'AND gs.grade_id = ? AND UPPER(gs.section_id) = UPPER(?) ORDER BY g.id'
  ).bind(user.gradeId, user.sectionId).all<AttendanceGroupRow>();
  const candidates = rows.results || [];
  const preferred = user.defaultGroupId?.trim();
  if (preferred) {
    const exact = candidates.find(row => row.group_id === preferred);
    if (exact) return exact;
  }
  return candidates.length === 1 ? candidates[0] : null;
}
async function hasActiveClassMembership(userId: string, groupId: string, env: Env): Promise<boolean> {
  const row = await env.DB.prepare(
    'SELECT 1 AS active FROM group_members gm JOIN users u ON u.id = gm.user_id ' +
    'WHERE gm.group_id = ? AND gm.user_id = ? AND gm.status = \'ACTIVE\' ' +
    'AND COALESCE(u.status, \'ACTIVE\') = \'ACTIVE\' LIMIT 1'
  ).bind(groupId, userId).first<{ active: number }>();
  return !!row;
}
async function getGroupSetting(groupId: string, env: Env): Promise<AttendanceSettingRow | null> {
  return env.DB.prepare(
    'SELECT group_id, is_enabled, timezone, updated_at FROM attendance_settings WHERE group_id = ? LIMIT 1'
  ).bind(groupId).first<AttendanceSettingRow>();
}

async function getAuthorizedClassGroup(groupId: string, user: UserContext, env: Env): Promise<AttendanceGroupRow | null> {
  const group = await env.DB.prepare(
    'SELECT g.id AS group_id, g.name AS group_name, gs.grade_id, gs.section_id, ' +
    'COALESCE(s.is_enabled, 0) AS is_enabled, COALESCE(s.timezone, \'Asia/Aden\') AS timezone ' +
    'FROM groups g JOIN group_sections gs ON gs.group_id = g.id ' +
    'LEFT JOIN attendance_settings s ON s.group_id = g.id ' +
    'WHERE g.id = ? AND UPPER(g.type) = \'CLASS\' AND g.academic_year_id = (' +
    'SELECT id FROM academic_years WHERE is_active = 1 ORDER BY start_date DESC LIMIT 1) ' +
    'ORDER BY gs.grade_id, gs.section_id'
  ).bind(groupId).all<AttendanceGroupRow>();
  const rows = group.results || [];
  if (rows.length !== 1) return null;
  const resolved = rows[0];
  if (isManagerRole(user.role)) return resolved;
  if (normalizeRole(user.role) !== Role.TEACHER) return null;

  const assigned = await env.DB.prepare(
    'SELECT 1 AS assigned FROM teacher_assignments ta ' +
    'JOIN group_members gm ON gm.group_id = ta.group_id AND gm.user_id = ta.teacher_id AND gm.status = \'ACTIVE\' ' +
    'JOIN users teacher ON teacher.id = ta.teacher_id ' +
    'WHERE ta.group_id = ? AND ta.teacher_id = ? ' +
    'AND UPPER(teacher.role) IN (\'TEACHER\', \'VERIFIED_TEACHER\') ' +
    'AND COALESCE(teacher.status, \'ACTIVE\') = \'ACTIVE\' LIMIT 1'
  ).bind(groupId, user.userId).first<{ assigned: number }>();
  return assigned ? resolved : null;
}

async function listAttendanceGroups(user: UserContext, env: Env): Promise<AttendanceGroupRow[]> {
  if (isManagerRole(user.role)) {
    const result = await env.DB.prepare(
      'SELECT g.id AS group_id, g.name AS group_name, gs.grade_id, gs.section_id, ' +
      'COALESCE(s.is_enabled, 0) AS is_enabled, COALESCE(s.timezone, \'Asia/Aden\') AS timezone, ' +
      '0 AS assigned_subject_count FROM groups g ' +
      'JOIN group_sections gs ON gs.group_id = g.id LEFT JOIN attendance_settings s ON s.group_id = g.id ' +
      'WHERE UPPER(g.type) = \'CLASS\' AND g.academic_year_id = (' +
      'SELECT id FROM academic_years WHERE is_active = 1 ORDER BY start_date DESC LIMIT 1) ' +
      'ORDER BY gs.grade_id, gs.section_id, g.name COLLATE NOCASE'
    ).all<AttendanceGroupRow>();
    return result.results || [];
  }
  if (normalizeRole(user.role) !== Role.TEACHER) throw new Error('ATTENDANCE_GROUP_ROLE_NOT_ALLOWED');
  const result = await env.DB.prepare(
    'SELECT g.id AS group_id, g.name AS group_name, gs.grade_id, gs.section_id, ' +
    'COALESCE(s.is_enabled, 0) AS is_enabled, COALESCE(s.timezone, \'Asia/Aden\') AS timezone, ' +
    'COUNT(DISTINCT ta.subject_id) AS assigned_subject_count ' +
    'FROM teacher_assignments ta JOIN groups g ON g.id = ta.group_id AND UPPER(g.type) = \'CLASS\' ' +
    'JOIN group_sections gs ON gs.group_id = g.id ' +
    'JOIN group_members gm ON gm.group_id = g.id AND gm.user_id = ta.teacher_id AND gm.status = \'ACTIVE\' ' +
    'JOIN users teacher ON teacher.id = ta.teacher_id LEFT JOIN attendance_settings s ON s.group_id = g.id ' +
    'WHERE ta.teacher_id = ? AND UPPER(teacher.role) IN (\'TEACHER\', \'VERIFIED_TEACHER\') ' +
    'AND COALESCE(teacher.status, \'ACTIVE\') = \'ACTIVE\' ' +
    'AND g.academic_year_id = (SELECT id FROM academic_years WHERE is_active = 1 ORDER BY start_date DESC LIMIT 1) ' +
    'GROUP BY g.id, g.name, gs.grade_id, gs.section_id, s.is_enabled, s.timezone ' +
    'ORDER BY gs.grade_id, gs.section_id, g.name COLLATE NOCASE'
  ).bind(user.userId).all<AttendanceGroupRow>();
  return result.results || [];
}

export async function handleGetMyAttendanceStatus(user: UserContext, env: Env): Promise<Response> {
  if (!isStudentRole(user.role)) {
    return errorResponse('ATTENDANCE_STUDENT_ONLY', 'هذه الخدمة مخصصة للطالب.', 403);
  }
  try {
    const group = await resolveStudentClassGroup(user, env);
    if (!group) return jsonResponse({ success: true, enabled: false, reason: 'CLASS_GROUP_UNAVAILABLE' });
    if (!(await hasActiveClassMembership(user.userId, group.group_id, env))) {
      return jsonResponse({ success: true, enabled: false, reason: 'CLASS_MEMBERSHIP_INACTIVE' });
    }
    const timezone = group.timezone || ATTENDANCE_TIME_ZONE;
    const now = Date.now();
    const attendanceDate = getAttendanceDateKey(now, timezone);
    const window = getAttendanceDayWindow(attendanceDate, timezone);
    if (Number(group.is_enabled) !== 1) {
      return jsonResponse({
        success: true, enabled: false, groupId: group.group_id, groupName: group.group_name,
        attendanceDate, status: 'DISABLED', timezone, opensAt: window.opensAt, closesAt: window.closesAt,
      });
    }
    const record = await env.DB.prepare(
      'SELECT id, status, checked_in_at FROM attendance_records ' +
      'WHERE group_id = ? AND student_id = ? AND attendance_date = ? LIMIT 1'
    ).bind(group.group_id, user.userId, attendanceDate).first<{
      id: string; status: AttendanceStatus; checked_in_at: number | null;
    }>();
    return jsonResponse({
      success: true, enabled: true, groupId: group.group_id, groupName: group.group_name,
      attendanceDate, status: record?.status || 'NOT_RECORDED',
      checkedInAt: record?.checked_in_at ?? null, closesAt: window.closesAt, timezone,
    });
  } catch (error) {
    console.error('Failed to load current attendance status:', error);
    return errorResponse('ATTENDANCE_STATUS_UNAVAILABLE', 'تعذر تحميل حالة الحضور حالياً.', 503);
  }
}

export async function handleStudentAttendanceCheckIn(user: UserContext, env: Env): Promise<Response> {
  if (!isStudentRole(user.role)) {
    return errorResponse('ATTENDANCE_STUDENT_ONLY', 'هذه الخدمة مخصصة للطالب.', 403);
  }
  try {
    const group = await resolveStudentClassGroup(user, env);
    if (!group) return errorResponse('ATTENDANCE_CLASS_UNAVAILABLE', 'تعذر تحديد شعبة حسابك في العام الدراسي النشط.', 409);
    if (Number(group.is_enabled) !== 1) {
      return errorResponse('ATTENDANCE_DISABLED', 'ميزة الحضور غير مفعلة لهذه الشعبة حالياً.', 403);
    }
    if (!(await hasActiveClassMembership(user.userId, group.group_id, env))) {
      return errorResponse('ATTENDANCE_MEMBERSHIP_REQUIRED', 'يجب أن تكون عضواً نشطاً في الشعبة لتسجيل الحضور.', 403);
    }
    const now = Date.now();
    const timezone = group.timezone || ATTENDANCE_TIME_ZONE;
    const attendanceDate = getAttendanceDateKey(now, timezone);
    const window = getAttendanceDayWindow(attendanceDate, timezone);
    if (now < window.opensAt || now >= window.closesAt) {
      return errorResponse('ATTENDANCE_WINDOW_CLOSED', 'انتهت نافذة تسجيل حضور هذا اليوم.', 409);
    }

    const recordId = generateId('att');
    const results = await env.DB.batch([
      env.DB.prepare(
        'INSERT OR IGNORE INTO attendance_records ' +
        '(id, group_id, student_id, attendance_date, status, checked_in_at, source, updated_by, created_at, updated_at) ' +
        'SELECT ?, g.id, ?, ?, \'PRESENT\', ?, \'STUDENT_CHECK_IN\', ?, ?, ? ' +
        'FROM groups g JOIN group_sections gs ON gs.group_id = g.id AND gs.grade_id = ? AND UPPER(gs.section_id) = UPPER(?) ' +
        'JOIN attendance_settings s ON s.group_id = g.id AND s.is_enabled = 1 ' +
        'JOIN group_members gm ON gm.group_id = g.id AND gm.user_id = ? AND gm.status = \'ACTIVE\' ' +
        'JOIN users student ON student.id = gm.user_id ' +
        'WHERE g.id = ? AND UPPER(g.type) = \'CLASS\' ' +
        'AND g.academic_year_id = (SELECT id FROM academic_years WHERE is_active = 1 ORDER BY start_date DESC LIMIT 1) ' +
        'AND COALESCE(student.status, \'ACTIVE\') = \'ACTIVE\' ' +
        'AND UPPER(student.role) IN (\'STUDENT\', \'MEMBER\', \'MODERATOR\')'
      ).bind(
        recordId, user.userId, attendanceDate, now, user.userId, now, now,
        user.gradeId, user.sectionId, user.userId, group.group_id
      ),
      env.DB.prepare(
        'INSERT INTO user_notifications (id, user_id, type, title, body, encrypted_payload, related_id, created_at) ' +
        'SELECT \'ntf_\' || lower(hex(randomblob(16))), teacher.id, \'ATTENDANCE_CHECKIN\', ' +
        '\'تم تسجيل حضور طالب في الشعبة\', ' +
        '\'سجل \' || student.full_name || \' حضوره في \' || g.name || \' بتاريخ \' || ar.attendance_date, ' +
        'NULL, ar.id, ar.checked_in_at FROM attendance_records ar ' +
        'JOIN groups g ON g.id = ar.group_id JOIN users student ON student.id = ar.student_id ' +
        'JOIN teacher_assignments ta ON ta.group_id = ar.group_id JOIN users teacher ON teacher.id = ta.teacher_id ' +
        'JOIN group_members teacher_member ON teacher_member.group_id = ta.group_id ' +
        'AND teacher_member.user_id = teacher.id AND teacher_member.status = \'ACTIVE\' ' +
        'WHERE ar.id = ? AND ar.status = \'PRESENT\' AND ar.source = \'STUDENT_CHECK_IN\' AND changes() = 1 ' +
        'AND UPPER(teacher.role) IN (\'TEACHER\', \'VERIFIED_TEACHER\') ' +
        'AND COALESCE(teacher.status, \'ACTIVE\') = \'ACTIVE\' ' +
        'GROUP BY teacher.id, student.full_name, g.name, ar.id, ar.attendance_date, ar.checked_in_at'
      ).bind(recordId),
    ]);

    const record = await env.DB.prepare(
      'SELECT id, status, checked_in_at FROM attendance_records ' +
      'WHERE group_id = ? AND student_id = ? AND attendance_date = ? LIMIT 1'
    ).bind(group.group_id, user.userId, attendanceDate).first<{
      id: string; status: AttendanceStatus; checked_in_at: number | null;
    }>();

    if (results[0]?.meta?.changes === 1 && record) {
      return jsonResponse({
        success: true, created: true, enabled: true, groupId: group.group_id, attendanceDate,
        status: record.status, checkedInAt: record.checked_in_at, closesAt: window.closesAt, timezone,
      }, 201);
    }
    if (record) {
      return jsonResponse({
        success: true, created: false, alreadyRecorded: true, enabled: true, groupId: group.group_id,
        attendanceDate, status: record.status, checkedInAt: record.checked_in_at,
        closesAt: window.closesAt, timezone,
      });
    }
    const latestSetting = await getGroupSetting(group.group_id, env);
    if (!latestSetting || latestSetting.is_enabled !== 1) {
      return errorResponse('ATTENDANCE_DISABLED', 'ميزة الحضور غير مفعلة لهذه الشعبة حالياً.', 403);
    }
    return errorResponse('ATTENDANCE_CHECK_IN_NOT_CONFIRMED', 'لم يؤكد الخادم تسجيل الحضور. حاول مرة أخرى.', 503);
  } catch (error) {
    console.error('Failed to register student attendance:', error);
    return errorResponse('ATTENDANCE_CHECK_IN_FAILED', 'تعذر تسجيل الحضور حالياً.', 503);
  }
}


export async function handleGetAttendanceGroups(user: UserContext, env: Env): Promise<Response> {
  try {
    const groups = await listAttendanceGroups(user, env);
    return jsonResponse({
      success: true,
      groups: groups.map(group => ({
        groupId: group.group_id,
        groupName: group.group_name,
        gradeId: group.grade_id,
        sectionId: group.section_id,
        enabled: Number(group.is_enabled) === 1,
        timezone: group.timezone || ATTENDANCE_TIME_ZONE,
        assignedSubjectCount: group.assigned_subject_count ?? 0,
      })),
    });
  } catch (error) {
    if (error instanceof Error && error.message === 'ATTENDANCE_GROUP_ROLE_NOT_ALLOWED') {
      return errorResponse('ATTENDANCE_GROUP_ROLE_NOT_ALLOWED', 'لا تملك صلاحية عرض شعب الحضور.', 403);
    }
    console.error('Failed to list attendance groups:', error);
    return errorResponse('ATTENDANCE_GROUPS_UNAVAILABLE', 'تعذر تحميل شعب الحضور حالياً.', 503);
  }
}

export async function handleUpdateAttendanceSetting(
  groupId: string, user: UserContext, request: Request, env: Env
): Promise<Response> {
  if (!isManagerRole(user.role)) {
    return errorResponse('ATTENDANCE_ADMIN_ONLY', 'تفعيل الحضور وإيقافه من صلاحية مدير المدرسة فقط.', 403);
  }
  let body: { enabled?: unknown };
  try {
    body = await request.json() as typeof body;
  } catch {
    return errorResponse('INVALID_REQUEST_BODY', 'بيانات الإعداد غير صالحة.');
  }
  if (typeof body.enabled !== 'boolean') {
    return errorResponse('INVALID_ATTENDANCE_SETTING', 'اختر تفعيل الحضور أو إيقافه.', 422);
  }

  try {
    const group = await env.DB.prepare(
      'SELECT g.id, g.name FROM groups g WHERE g.id = ? AND UPPER(g.type) = \'CLASS\' ' +
      'AND g.academic_year_id = (SELECT id FROM academic_years WHERE is_active = 1 ORDER BY start_date DESC LIMIT 1) LIMIT 1'
    ).bind(groupId).first<{ id: string; name: string }>();
    if (!group) return errorResponse('ATTENDANCE_GROUP_NOT_FOUND', 'الشعبة غير موجودة في العام الدراسي النشط.', 404);

    const now = Date.now();
    const enabled = body.enabled ? 1 : 0;
    await env.DB.batch([
      env.DB.prepare(
        'INSERT INTO attendance_settings (group_id, is_enabled, timezone, updated_by, created_at, updated_at) ' +
        'VALUES (?, ?, \'Asia/Aden\', ?, ?, ?) ' +
        'ON CONFLICT(group_id) DO UPDATE SET is_enabled = excluded.is_enabled, ' +
        'updated_by = excluded.updated_by, updated_at = excluded.updated_at ' +
        'WHERE attendance_settings.is_enabled != excluded.is_enabled'
      ).bind(groupId, enabled, user.userId, now, now),
      env.DB.prepare(
        'INSERT INTO attendance_setting_events (id, group_id, is_enabled, changed_by, changed_at) ' +
        'SELECT ?, ?, ?, ?, ? WHERE changes() = 1'
      ).bind(generateId('ase'), groupId, enabled, user.userId, now),
      env.DB.prepare(
        'INSERT INTO role_audit_log (id, action, actor_id, actor_role, target_user_id, details, created_at) ' +
        'SELECT ?, \'UPDATE_ATTENDANCE_SETTING\', ?, \'ADMIN\', NULL, ?, ? WHERE changes() = 1'
      ).bind(generateId('audit'), user.userId, JSON.stringify({ groupId, enabled: body.enabled }), now),
    ]);

    const setting = await getGroupSetting(groupId, env);
    return jsonResponse({
      success: true,
      groupId,
      enabled: Number(setting?.is_enabled) === 1,
      timezone: setting?.timezone || ATTENDANCE_TIME_ZONE,
      updatedAt: setting?.updated_at ?? now,
    });
  } catch (error) {
    console.error('Failed to update attendance setting:', error);
    return errorResponse('ATTENDANCE_SETTING_UPDATE_FAILED', 'تعذر حفظ إعداد الحضور حالياً.', 503);
  }
}

export async function handleGetAttendanceRoster(
  groupId: string, user: UserContext, request: Request, env: Env
): Promise<Response> {
  if (!isManagerRole(user.role) && normalizeRole(user.role) !== Role.TEACHER) {
    return errorResponse('ATTENDANCE_ROSTER_ROLE_NOT_ALLOWED', 'سجل الحضور متاح للمعلم المعيّن ومدير المدرسة فقط.', 403);
  }
  try {
    const group = await getAuthorizedClassGroup(groupId, user, env);
    if (!group) return errorResponse('ATTENDANCE_GROUP_FORBIDDEN', 'هذه الشعبة غير موجودة أو ليست ضمن إسنادك الفعلي.', 403);

    const timezone = group.timezone || ATTENDANCE_TIME_ZONE;
    const now = Date.now();
    const today = getAttendanceDateKey(now, timezone);
    const url = new URL(request.url);
    const fromDate = url.searchParams.get('from') || addAttendanceDays(today, -6);
    const toDate = url.searchParams.get('to') || today;
    let dates: string[];
    try {
      dates = getDateRange(fromDate, toDate);
    } catch (error) {
      if (error instanceof Error && error.message === 'ATTENDANCE_RANGE_TOO_LARGE') {
        return errorResponse('ATTENDANCE_RANGE_TOO_LARGE', 'اختر مدة لا تتجاوز 31 يوماً.', 422);
      }
      return errorResponse('INVALID_ATTENDANCE_DATE_RANGE', 'نطاق التواريخ غير صالح.', 422);
    }
    if (toDate > today) return errorResponse('ATTENDANCE_FUTURE_DATE', 'لا يمكن عرض أيام لم تبدأ بعد.', 422);

    const [studentsResult, recordResult, eventsResult] = await Promise.all([
      env.DB.prepare(
        'SELECT u.id, u.full_name, UPPER(u.role) AS role FROM group_members gm ' +
        'JOIN users u ON u.id = gm.user_id WHERE gm.group_id = ? AND gm.status = \'ACTIVE\' ' +
        'AND COALESCE(u.status, \'ACTIVE\') = \'ACTIVE\' ' +
        'AND UPPER(u.role) IN (\'STUDENT\', \'MEMBER\', \'MODERATOR\') ' +
        'ORDER BY u.full_name COLLATE NOCASE, u.id'
      ).bind(groupId).all<RosterStudentRow>(),
      env.DB.prepare(
        'SELECT id, group_id, student_id, attendance_date, status, checked_in_at, source, updated_by, updated_at ' +
        'FROM attendance_records WHERE group_id = ? AND attendance_date >= ? AND attendance_date <= ? ' +
        'ORDER BY attendance_date, student_id'
      ).bind(groupId, fromDate, toDate).all<AttendanceRecordRow>(),
      env.DB.prepare(
        'SELECT is_enabled, changed_at FROM attendance_setting_events WHERE group_id = ? AND changed_at < ? ' +
        'ORDER BY changed_at ASC, rowid ASC'
      ).bind(groupId, getAttendanceDayWindow(toDate, timezone).closesAt).all<AttendanceSettingEventRow>(),
    ]);

    const recordsByKey = new Map<string, AttendanceRecordRow>();
    for (const record of recordResult.results || []) {
      recordsByKey.set(record.student_id + '|' + record.attendance_date, record);
    }
    const settingEvents = eventsResult.results || [];
    const students = (studentsResult.results || []).map(student => ({
      userId: student.id,
      fullName: student.full_name,
      role: student.role,
      records: dates.map(date => {
        const record = recordsByKey.get(student.id + '|' + date);
        return {
          date,
          status: projectedStatus(
            record, date, today, timezone, Number(group.is_enabled) === 1, settingEvents
          ),
          recordId: record?.id ?? null,
          checkedInAt: record?.checked_in_at ?? null,
          source: record?.source ?? null,
          updatedAt: record?.updated_at ?? null,
        };
      }),
    }));

    const dailySummary = dates.map(date => {
      let present = 0;
      let absent = 0;
      let excused = 0;
      let notRecorded = 0;
      let notEnabled = 0;
      for (const student of students) {
        const cell = student.records.find(item => item.date === date);
        if (cell?.status === 'PRESENT') present++;
        else if (cell?.status === 'ABSENT') absent++;
        else if (cell?.status === 'EXCUSED') excused++;
        else if (cell?.status === 'NOT_ENABLED') notEnabled++;
        else notRecorded++;
      }
      const denominator = present + absent;
      return {
        date, presentCount: present, absentCount: absent, excusedCount: excused,
        notRecordedCount: notRecorded, notEnabledCount: notEnabled,
        attendanceRate: denominator > 0 ? Math.round((present / denominator) * 100) : null,
      };
    });
    const summary = dailySummary.reduce((acc, day) => ({
      presentCount: acc.presentCount + day.presentCount,
      absentCount: acc.absentCount + day.absentCount,
      excusedCount: acc.excusedCount + day.excusedCount,
      notRecordedCount: acc.notRecordedCount + day.notRecordedCount,
      notEnabledCount: acc.notEnabledCount + day.notEnabledCount,
    }), { presentCount: 0, absentCount: 0, excusedCount: 0, notRecordedCount: 0, notEnabledCount: 0 });
    const denominator = summary.presentCount + summary.absentCount;

    return jsonResponse({
      success: true,
      group: {
        groupId: group.group_id, groupName: group.group_name,
        gradeId: group.grade_id, sectionId: group.section_id,
        enabled: Number(group.is_enabled) === 1, timezone,
      },
      fromDate, toDate, dates, students, dailySummary,
      summary: {
        ...summary,
        studentCount: students.length,
        dayCount: dates.length,
        attendanceRate: denominator > 0 ? Math.round((summary.presentCount / denominator) * 100) : null,
      },
    });
  } catch (error) {
    console.error('Failed to load attendance roster:', error);
    return errorResponse('ATTENDANCE_ROSTER_UNAVAILABLE', 'تعذر تحميل سجل الحضور حالياً.', 503);
  }
}


export async function handleCorrectAttendanceRecord(
  groupId: string,
  studentId: string,
  attendanceDate: string,
  user: UserContext,
  request: Request,
  env: Env
): Promise<Response> {
  if (!isManagerRole(user.role) && normalizeRole(user.role) !== Role.TEACHER) {
    return errorResponse('ATTENDANCE_CORRECTION_FORBIDDEN', 'لا تملك صلاحية تصحيح سجلات الحضور.', 403);
  }
  if (!isValidAttendanceDate(attendanceDate)) {
    return errorResponse('INVALID_ATTENDANCE_DATE', 'تاريخ سجل الحضور غير صالح.', 422);
  }

  let body: { status?: unknown; reason?: unknown };
  try {
    body = await request.json() as typeof body;
  } catch {
    return errorResponse('INVALID_REQUEST_BODY', 'بيانات التصحيح غير صالحة.');
  }
  const allowedStatuses = new Set(['PRESENT', 'ABSENT', 'EXCUSED']);
  if (typeof body.status !== 'string' || !allowedStatuses.has(body.status)) {
    return errorResponse('INVALID_ATTENDANCE_STATUS', 'الحالة المطلوبة غير مدعومة.', 422);
  }
  if (typeof body.reason !== 'string' || body.reason.trim().length < 5 || body.reason.trim().length > 500) {
    return errorResponse('ATTENDANCE_CORRECTION_REASON_REQUIRED', 'اكتب سبب التصحيح بين 5 و500 حرف.', 422);
  }

  try {
    const group = await getAuthorizedClassGroup(groupId, user, env);
    if (!group) {
      return errorResponse('ATTENDANCE_GROUP_FORBIDDEN', 'هذه الشعبة غير موجودة أو ليست ضمن إسنادك الفعلي.', 403);
    }

    const timezone = group.timezone || ATTENDANCE_TIME_ZONE;
    const now = Date.now();
    const today = getAttendanceDateKey(now, timezone);
    if (attendanceDate > today || addAttendanceDays(attendanceDate, 31) < today) {
      return errorResponse('ATTENDANCE_CORRECTION_DATE_OUT_OF_RANGE', 'يمكن تصحيح سجل خلال آخر 31 يوماً فقط.', 422);
    }
    if (
      body.status === 'ABSENT' &&
      attendanceDate === today &&
      now < getAttendanceDayWindow(today, timezone).closesAt
    ) {
      return errorResponse(
        'ATTENDANCE_CUTOFF_NOT_REACHED',
        'لا يمكن اعتماد الغياب قبل إغلاق نافذة الحضور عند منتصف الليل.',
        409
      );
    }
    if (body.status === 'ABSENT' && attendanceDate < today) {
      const cutoff = getAttendanceDayWindow(attendanceDate, timezone).closesAt;
      const events = await env.DB.prepare(
        'SELECT is_enabled, changed_at FROM attendance_setting_events ' +
        'WHERE group_id = ? AND changed_at < ? ORDER BY changed_at ASC, rowid ASC'
      ).bind(groupId, cutoff).all<AttendanceSettingEventRow>();
      if (!isEnabledAt(cutoff - 1, events.results || [])) {
        return errorResponse(
          'ATTENDANCE_DISABLED_FOR_DATE',
          'لا يمكن تسجيل الغياب في يوم كانت فيه ميزة الحضور متوقفة.',
          409
        );
      }
    }

    const student = await env.DB.prepare(
      'SELECT u.id FROM group_members gm JOIN users u ON u.id = gm.user_id ' +
      'WHERE gm.group_id = ? AND gm.user_id = ? AND gm.status = \'ACTIVE\' ' +
      'AND COALESCE(u.status, \'ACTIVE\') = \'ACTIVE\' ' +
      'AND UPPER(u.role) IN (\'STUDENT\', \'MEMBER\', \'MODERATOR\') LIMIT 1'
    ).bind(groupId, studentId).first<{ id: string }>();
    if (!student) return errorResponse('ATTENDANCE_STUDENT_NOT_FOUND', 'الطالب غير موجود في الشعبة النشطة.', 404);

   const recordId = generateId('att');
    const status = body.status;
    const reason = body.reason.trim();
    const result = await env.DB.batch([
      env.DB.prepare(
        'INSERT INTO attendance_records ' +
        '(id, group_id, student_id, attendance_date, status, checked_in_at, source, updated_by, created_at, updated_at) ' +
        'SELECT ?, ?, ?, ?, ?, ?, \'TEACHER_CORRECTION\', ?, ?, ? ' +
        'FROM group_members gm JOIN users u ON u.id = gm.user_id ' +
        'WHERE gm.group_id = ? AND gm.user_id = ? AND gm.status = \'ACTIVE\' ' +
        'AND COALESCE(u.status, \'ACTIVE\') = \'ACTIVE\' ' +
        'AND UPPER(u.role) IN (\'STUDENT\', \'MEMBER\', \'MODERATOR\') ' +
        'ON CONFLICT(group_id, student_id, attendance_date) DO UPDATE SET ' +
        'status = excluded.status, checked_in_at = excluded.checked_in_at, ' +
        'source = \'TEACHER_CORRECTION\', updated_by = excluded.updated_by, updated_at = excluded.updated_at'
      ).bind(
        recordId, groupId, studentId, attendanceDate, status,
        status === 'PRESENT' ? now : null,
        user.userId, now, now, groupId, studentId
      ),
      env.DB.prepare(
        'INSERT INTO role_audit_log (id, action, actor_id, actor_role, target_user_id, details, created_at) ' +
        'SELECT ?, \'CORRECT_ATTENDANCE_RECORD\', ?, ?, ?, ?, ? WHERE changes() = 1'
      ).bind(
        generateId('audit'), user.userId, normalizeRole(user.role), studentId,
        JSON.stringify({ groupId, attendanceDate, status, reason }), now
      ),
    ]);

    if (result[0]?.meta?.changes !== 1) {
      return errorResponse('ATTENDANCE_CORRECTION_NOT_APPLIED', 'لم يؤكد الخادم حفظ التصحيح.', 409);
    }
    const updated = await env.DB.prepare(
      'SELECT id, status, checked_in_at, source, updated_at FROM attendance_records ' +
      'WHERE group_id = ? AND student_id = ? AND attendance_date = ? LIMIT 1'
    ).bind(groupId, studentId, attendanceDate).first();
    return jsonResponse({ success: true, record: updated });
  } catch (error) {
    console.error('Failed to correct attendance record:', error);
    return errorResponse('ATTENDANCE_CORRECTION_FAILED', 'تعذر تصحيح سجل الحضور حالياً.', 503);
  }
}
